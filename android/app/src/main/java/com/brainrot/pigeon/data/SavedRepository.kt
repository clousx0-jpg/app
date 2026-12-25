package com.brainrot.pigeon.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val SAVED_ITEMS_KEY = stringPreferencesKey("saved_items_json")
private const val MAX_SAVED_ITEMS = 300
private const val MAX_THUMBNAIL_LOOKUPS = 300
private const val THUMBNAIL_LOOKUPS_PARALLEL = 4
private const val ARCHIVE_TIMEOUT_MS = 210_000L
private const val REQUEST_RETRY_MS = 12_000L
private const val STALL_MS = 25_000L
private const val MAX_ARCHIVE_FAILURES = 3

// عدد المشاركات التي تُرفع في وقت واحد: عدة فيديوهات تُعالج بالتوازي فعلاً،
// لكن بلا موجة طلبات واحدة تُغرق Firebase والأرشفة وتُبطئ الواجهة.
private const val UPLOAD_PARALLELISM = 3

// البث الحيّ يرسل عدة أحداث متتالية لنفس التغيير؛ نُطبّق مزامنة واحدة لكل نافذة.
private const val LIVE_SYNC_DEBOUNCE_MS = 300L

/**
 * مصدر الحقيقة المحلي للريلز (DataStore) مع نسخة على Firebase:
 * الإضافة تُكتب محلياً فوراً ثم تُرفع في الخلفية، وعند كل فتح للتطبيق
 * تُسحب القائمة من Firebase وتُدمج مع المحلي.
 *
 * بعد نجاح الرفع يُطلب من Worker على Cloudflare أرشفة الريل في R2،
 * فتظهر نسبة المعالجة على البطاقة ثم يصير الريل قابلاً للتحميل على الجهاز.
 */
class SavedRepository(
    private val context: Context,
    private val remote: FirebaseReels,
    private val thumbnails: ReelThumbnails,
    private val archive: ReelArchive,
    private val tiktok: TikTokMedia,
    private val scope: CoroutineScope,
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // مزامنة واحدة في المرة: البث الحيّ ودورة التحديث قد يتقاطعان بلا داعٍ.
    private val syncLock = Mutex()

    /**
     * ريلز وصل النشر فيها إلى مرحلة مؤكدة ويجب إبقاؤها ظاهرة حتى يكتمل التنظيف.
     * نتابعها من Firebase/الخادم ولا نحذفها محلياً قبل تأكيد التنظيف.
     */
    private val cleanupWatchIds = mutableSetOf<String>()

    /** معرّفات ظهرت لها علامة خروج مرة واحدة: لا نعيد الأنيميشن كل مزامنة. */
    private val exitedIds = mutableSetOf<String>()

    /**
     * ريلز حُذفت في هذه الجلسة: لا يجوز أن يعيدها للظهور سجل Firebase قديم
     * ولا رفع متأخر لغلاف أو تحديث عابر بعد الحذف.
     */
    private val deletedIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val _cleanupExits = MutableSharedFlow<SavedItem>(extraBufferCapacity = 16)

    /** ريلز اكتمل تنظيفها على الخادم؛ تعرض الشبكة تأكيد التنظيف ثم تختفي. */
    val cleanupExits: SharedFlow<SavedItem> = _cleanupExits.asSharedFlow()

    val items: Flow<List<SavedItem>> = context.savedStore.data.map { prefs ->
        decode(prefs[SAVED_ITEMS_KEY])
    }.flowOn(Dispatchers.Default)

    /**
     * يحفظ مجموعة مشاركات مرة واحدة (نص + ملفات) بنفس ترتيب وصولها.
     *
     * الكتابة صارت واحدة لكل المشاركات: التعديل المتكرر على DataStore كان
     * يقرأ ويفكّ ويشفّر القائمة كلها لكل ريل، فمشاركة أربعة فيديوهات وراء
     * بعضها تعني عملًا رباعياً وتصادماً على نفس الملف. الآن كتابة واحدة،
     * ثم رفع محدود التوازي (ثلاثة في المرة) بدل إغراق الشبكة بكل الطلبات.
     */
    suspend fun addAll(items: List<SavedItem>) {
        if (items.isEmpty()) return

        val ids = items.mapTo(HashSet(items.size)) { it.id }
        // آخر ما وُورِد يبقى في رأس القائمة (ترتيب الوصول من شاشة المشاركة).
        val ordered = items.asReversed()
        // ما يصل هنا قد يصل من مسارات مختلفة؛ نُبعد تكرار المعرّف نفسه.
        val batch = ordered.distinctBy { it.id }

        context.savedStore.edit { prefs ->
            val current = decode(prefs[SAVED_ITEMS_KEY]).filterNot { it.id in ids }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString((batch + current).take(MAX_SAVED_ITEMS))
        }

        // يُسجَّل في Firebase فقط ما يستطيع الـWorker أرشفته فعلاً (ريل إنستغرام
        // أو فيديو تيك توك). رفع رابط آخر كان يرتد بردّ من الخادم فيظهر على
        // الخانة فشل إضافة كاذب، مع أن الرابط محفوظ محلياً بلا مشكلة.
        val uploadable = batch.filter { SchedulePolicy.canScheduleUrl(it.url) }
        if (uploadable.isEmpty()) return

        // الرفع لا يعطّل الواجهة ولا ينتهي بإغلاق شاشة المشاركة.
        scope.launch {
            uploadable.chunked(UPLOAD_PARALLELISM).forEach { group ->
                coroutineScope {
                    group.forEach { item ->
                        launch {
                            register(item)
                            // موعد مضى لا يُرفع أبداً: لو رُفع لعاد الـWorker ونشره مرة ثانية.
                            item.schedule?.future()?.let { pushSchedule(item.id, it.at) }
                        }
                    }
                }
            }
        }
    }

    /**
     * يحدد هل هذه أول مشاركة (اختيار يدوي) أم أن هناك ريلاً مجدولاً سابقاً
     * فنحسب الموعد التالي تلقائياً. يعتمد على Firebase أولاً ثم المحلي.
     */
    suspend fun schedulePlan(): SchedulePlan {
        val local = readLocal()
        val remoteSchedules = remote.fetchSchedules().getOrNull()

        // المواعيد النهائية (نُشر/فشل/غير مؤكد) لا تُحسب: الريل الجديد يبعد
        // يومًا عن آخر ريل ما زال في الطريق إلى النشر، وليس عن ريل قديم فشل.
        val last = buildList {
            local.forEach { item ->
                item.schedule?.takeIf { it.at > 0L && !it.isFinal }?.let { add(it.at) }
            }
            remoteSchedules?.values?.forEach { schedule ->
                if (schedule.at > 0L && !schedule.isFinal) add(schedule.at)
            }
        }.maxOrNull()

        return if (last == null) {
            SchedulePlan.Manual
        } else {
            SchedulePlan.Auto(ScheduleSlots.nextAfter(last))
        }
    }

    suspend fun delete(id: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).filterNot { it.id == id }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    /**
     * حذف ريل مجدول من التطبيق: الخادم يحذف ملف R2 ومعلومات Firebase أولاً،
     * ثم يُمحى محلياً. لو فشل الخادم يبقى العنصر في القائمة مع رسالة الخطأ بدل
     * أن يبقى فيديو في التخزين بلا سجل.
     */
    suspend fun deleteReel(item: SavedItem): Result<Unit> = syncLock.withLock {
        deletedIds += item.id
        var lastError: Throwable? = null

        // محاولات قليلة مع تحقق فعلي من Firebase: لا نقول "انحذف" إلا بعد أن
        // يختفي السجل والموعد من الخادم فعلاً. لو بقي أحدهما نعيد الطلب بدل
        // أن يختفي محلياً ثم تعيده المزامنة.
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(1_200L * attempt)
            val remoteResult = archive.deleteRemote(item.id)
            if (remoteResult.isFailure) {
                lastError = remoteResult.exceptionOrNull()
                val message = lastError?.message.orEmpty()
                // رفض 4xx (مثل "يُنشر الآن") نهائي: لا فائدة من التكرار.
                if (message.startsWith("server HTTP 4")) break
                continue
            }

            val reels = remote.fetchAll().getOrNull()
            val schedules = remote.fetchSchedules().getOrNull()
            val gone = reels != null && reels.none { it.id == item.id } &&
                schedules != null && !schedules.containsKey(item.id)
            if (gone) {
                delete(item.id)
                return@withLock Result.success(Unit)
            }
            lastError = IOException("the reel is still on the server")
        }

        deletedIds -= item.id
        Result.failure(lastError ?: IOException("delete failed"))
    }

    /**
     * يغيّر موعد نشر ريل موجود على الخادم وحده، ثم يحفظ الوقت النهائي محلياً.
     * الخادم يرجّع موعداً مزاحاً إن كان يتداخل مع موعد ريل آخر.
     */
    suspend fun reschedule(item: SavedItem, at: Long): Result<Unit> {
        val saved = archive.setSchedule(item.id, at).getOrElse { return Result.failure(it) }
        saveSchedule(item.id, saved)
        return Result.success(Unit)
    }

    /** ينشر الريل الآن: الخادم يلغي العدّاد ثم يكمل بخطوات النشر العادية. */
    suspend fun publishNow(item: SavedItem): Result<PublishActionStatus> = archive.publishNow(item.id)

    /**
     * بعد رد الخادم بأن النشر نجح: نُبقي الريل ظاهراً في الشبكة لمتابعة التنظيف،
     * ولا نحذفه محلياً الآن. الخروج من الشبكة يحدث فقط بعد تأكيد اكتمال التنظيف.
     */
    suspend fun markPublished(item: SavedItem, state: String = ScheduleSlots.STATE_PUBLISHED) = syncLock.withLock {
        cleanupWatchIds += item.id
        val moment = System.currentTimeMillis()
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { current ->
                if (current.id != item.id) return@map current
                val base = current.schedule ?: item.schedule ?: PublishSchedule()
                val schedule = base.copy(
                    state = state.ifBlank { ScheduleSlots.STATE_PUBLISHED },
                    publishedAt = base.publishedAt.takeIf { it > 0L } ?: moment,
                    cleanupActive = state == ScheduleSlots.STATE_CLEANING || base.cleanupActive,
                )
                current.copy(schedule = schedule)
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    /**
     * ترتيب الشبكة: الخادم يعيد توزيع المواعيد نفسها على الريلز حسب ترتيب
     * [ids]، ثم نحفظ المواعيد التي أكدها محلياً حتى لا تختلف بعد إغلاق التطبيق.
     */
    suspend fun reorder(ids: List<String>): Result<Unit> {
        val times = archive.reorder(ids).getOrElse { return Result.failure(it) }
        if (times.isEmpty()) return Result.success(Unit)

        val moment = System.currentTimeMillis()
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { item ->
                val at = times[item.id] ?: return@map item
                // نفس ما يفعله الخادم عند إعادة الجدولة: مسح آثار أي محاولة
                // نشر سابقة حتى لا يبقى خطأ أو دليل نشر قديم في الواجهة.
                item.copy(
                    schedule = (item.schedule ?: PublishSchedule()).copy(
                        at = at,
                        state = ScheduleSlots.STATE_SCHEDULED,
                        error = null,
                        attempts = 0,
                        containerId = null,
                        mediaId = null,
                        publishedAt = 0L,
                        stageAt = moment,
                        cleanupAt = 0L,
                        manualPublish = false,
                        publishSource = null,
                        cleanupError = null,
                        cleanupActive = false,
                        cleanupR2Deleted = false,
                        cleanupRecordsPresent = true,
                    ),
                )
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
        return Result.success(Unit)
    }

    /**
     * العدّ التنازلي من الخادم: وقت الخادم والوقت المتبقي لكل ريل في طلب واحد.
     * لا حساب لموعد أو لعدّاد داخل التطبيق.
     */
    suspend fun scheduleSnapshot(): ScheduleSnapshot? = archive.scheduleSnapshot()

    /** رابط معاينة الفيديو المخزّن في Cloudflare للعرض داخل التطبيق. */
    fun previewUrl(item: SavedItem): String? = archive.previewUrl(item.id)

    /**
     * يجدّد ريلاً واحداً فوراً: يسحب Firebase من جديد (السجل والموعد وحالة
     * الأرشيف) ثم يقرأ غلافه الحالي ويحفظه إن تغيّر.
     */
    suspend fun refreshReel(id: String): Result<Unit> {
        if (id in deletedIds) return Result.success(Unit)
        val synced = syncFromRemote()
        val item = readLocal().firstOrNull { it.id == id } ?: return synced
        val thumb = thumbnails.thumbnailFor(item.url) ?: return synced
        if (thumb == item.thumbnail) return synced
        // ريل حُذف أثناء القراءة: لا نرفع غلافاً يعيد إنشاء سجله.
        if (id in deletedIds) return synced
        updateThumbnail(id, thumb)
        if (item.registered) remote.upload(item.copy(thumbnail = thumb))
        return synced
    }

    /**
     * الموعد يُكتب على الخادم فقط. نحفظ الموعد الذي أقره الخادم (قد يتغيّر
     * لو كان يتداخل مع موعد ريل آخر) حتى يعرضه العدّاد نفسه.
     */
    private suspend fun pushSchedule(id: String, at: Long) {
        var saved = archive.setSchedule(id, at).getOrNull()
        if (saved == null) {
            // قد يكون الخادم كتب الموعد ثم انقطع الردّ: نتحقق من Firebase
            // أولاً بدل إعلان فشل كاذب والموعد محفوظ فعلاً.
            val existing = remote.fetchSchedules().getOrNull()
                ?.get(id)
                ?.takeIf { it.at > 0L }
            if (existing != null) {
                saveSchedule(id, existing, synced = true)
                return
            }
            delay(1_500L)
            saved = archive.setSchedule(id, at).getOrNull()
        }
        if (saved == null) {
            val existing = remote.fetchSchedules().getOrNull()
                ?.get(id)
                ?.takeIf { it.at > 0L }
            if (existing != null) {
                saveSchedule(id, existing, synced = true)
                return
            }
            markIngestFailed(id)
            return
        }
        saveSchedule(id, saved, synced = true)
    }

    private suspend fun saveSchedule(
        id: String,
        schedule: PublishSchedule,
        synced: Boolean = false,
    ) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { item ->
                if (item.id == id) {
                    item.copy(
                        schedule = schedule,
                        scheduleSynced = item.scheduleSynced || synced,
                    )
                } else {
                    item
                }
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    /**
     * متابعة حيّة: كل تغيير من الـWorker (نشر ناجح، حذف السجل، أرشففة) يُطبّق
     * فوراً بلا انتظار. تُستدعى من الـViewModel وتبقى ما دام التطبيق حياً.
     */
    suspend fun observeRemote() {
        var lastSyncAt = 0L
        remote.streamChanges {
            val now = System.currentTimeMillis()
            if (now - lastSyncAt >= LIVE_SYNC_DEBOUNCE_MS) {
                lastSyncAt = now
                syncFromRemote()
            }
        }
    }

    /**
     * يسحب القائمة من Firebase ويدمجها مع المحلي (سجلات Firebase تتقدّم)،
     * ثم يرفع أي عنصر محلي ما وصل للقاعدة بعد، ويطلب أرشفة ما لم يُؤرشف.
     */
    suspend fun syncFromRemote(): Result<Unit> = syncLock.withLock { syncRemoteOnce() }

    private suspend fun syncRemoteOnce(): Result<Unit> {
        val remoteItems = remote.fetchAll().getOrElse { return Result.failure(it) }
        // المواعيد منفصلة عن سجل الريل حتى لا يمسحها PATCH من التطبيق.
        // فشل قراءة المواعيد لا يعني أنها اختفت: بدونه قد نحسب ريلز
        // منشورة/تنشر الآن "نُظّفت" ونحذفها من الجهاز بالخطأ، فنوقف المزامنة.
        val remoteSchedules = remote.fetchSchedules().getOrElse { return Result.failure(it) }
        val remoteIds = remoteItems.map { it.id }.toSet()
        var pending: List<SavedItem> = emptyList()
        var scheduleRetries: List<SavedItem> = emptyList()
        var toArchive: List<SavedItem> = emptyList()
        val localBefore = readLocal()

        // أي ريل في طور النشر/التنظيف/تم نشره يجب أن يبقى ظاهراً حتى نؤكد التنظيف.
        val activePublishIds = buildSet {
            remoteSchedules.forEach { (id, schedule) ->
                if (schedule.isPublished || schedule.isPublishing) add(id)
            }
            localBefore.forEach { item ->
                val schedule = item.schedule
                if (schedule?.isPublished == true || schedule?.isPublishing == true) add(item.id)
            }
            addAll(cleanupWatchIds)
        }

        // التنظيف مؤكد عندما تختفي سجلات Firebase للريل الذي كنا نتابعه. الـWorker
        // لا يحذف السجلات إلا بعد حذف ملف R2 والتأكد من غيابه.
        val cleanedIds = activePublishIds.filterTo(mutableSetOf()) { id ->
            id !in remoteIds && id !in remoteSchedules.keys
        }

        cleanedIds.forEach { id ->
            cleanupWatchIds -= id
            val localItem = localBefore.firstOrNull { it.id == id } ?: return@forEach
            if (exitedIds.add("cleanup:$id")) {
                val schedule = (localItem.schedule ?: PublishSchedule()).copy(
                    state = ScheduleSlots.STATE_PUBLISHED,
                    cleanupActive = false,
                    cleanupR2Deleted = true,
                    cleanupRecordsPresent = false,
                    cleanupError = null,
                )
                _cleanupExits.tryEmit(localItem.copy(schedule = schedule))
            }
        }

        // ريل محذوف ظهر في نسخة قديمة من Firebase: لا نعيده للشبكة، ونطلب
        // من الخادم حذفه مرة أخرى بهدوء.
        deletedIds.forEach { id ->
            if (id in remoteIds || remoteSchedules.containsKey(id)) {
                scope.launch { archive.deleteRemote(id) }
            }
        }

        val liveRemote = remoteItems.filterNot { it.id in cleanedIds || it.id in deletedIds }

        context.savedStore.edit { prefs ->
            val stored = decode(prefs[SAVED_ITEMS_KEY])
            val local = stored.filterNot { it.id in cleanedIds }
            val localById = local.associateBy { it.id }
            // فقط ما فشل رفعه يُعاد رفعه: السجل الذي رُفع ثم اختفى من الخادم
            // حُذف هناك (بعد النشر أو يدوياً) ولا يجوز أن يعود للحياة، إلا إذا
            // كان في طور نشر/تنظيف نتابعه حتى نعرض تأكيد التنظيف.
            // والروابط التي لا يقبلها الخادم أصلاً لا تُرفع: الرفع كان يردّ برفض
            // فيبقى العنصر "غير مسجّل" ويُعاد رفعه في كل مزامنة بلا نهاية.
            pending = local.filter {
                !it.registered &&
                    SchedulePolicy.canScheduleUrl(it.url) &&
                    it.id !in activePublishIds
            }

            // LinkedHashMap: سجلات Firebase أولاً ثم ما هو محلي فقط.
            val merged = LinkedHashMap<String, SavedItem>()
            liveRemote.forEach { item ->
                val localItem = localById[item.id]
                val schedule = remoteSchedules[item.id] ?: localItem?.schedule
                if (schedule?.isPublished == true || schedule?.isPublishing == true) {
                    cleanupWatchIds += item.id
                }
                merged[item.id] = item.copy(
                    registered = true,
                    schedule = schedule,
                    scheduleSynced = remoteSchedules.containsKey(item.id) || localItem?.scheduleSynced == true,
                    ingest = localItem?.ingest,
                    // لا نمسح غلافاً محلياً موجوداً إذا غاب عن سجل Firebase.
                    thumbnail = item.thumbnail ?: localItem?.thumbnail,
                    archiveState = item.archiveState ?: localItem?.archiveState,
                    archiveProgress = if (item.archiveState != null) {
                        item.archiveProgress
                    } else {
                        localItem?.archiveProgress ?: item.archiveProgress
                    },
                    downloadUrl = item.downloadUrl ?: localItem?.downloadUrl,
                )
            }
            local.forEach { item ->
                if (item.id in cleanedIds || item.id in deletedIds) return@forEach
                val remoteHasSchedule = remoteSchedules.containsKey(item.id)
                val schedule = remoteSchedules[item.id] ?: item.schedule
                val watched = item.id in activePublishIds ||
                    schedule?.isPublished == true ||
                    schedule?.isPublishing == true
                if (watched) cleanupWatchIds += item.id
                // مسجّل في الخادم ثم غاب منه = حُذف بعد النشر/يدوياً: يُمحى من الجهاز،
                // إلا ريلز النشر/التنظيف التي نُبقيها ظاهرة حتى تأكيد التنظيف.
                if (item.registered && item.id !in remoteIds && !watched) return@forEach
                val existing = merged[item.id]
                if (existing == null) {
                    merged[item.id] = item.copy(
                        schedule = schedule,
                        scheduleSynced = item.scheduleSynced || remoteHasSchedule,
                    )
                } else {
                    merged[item.id] = existing.copy(
                        schedule = mergeSchedules(schedule, existing.schedule),
                        scheduleSynced = existing.scheduleSynced || item.scheduleSynced || remoteHasSchedule,
                        ingest = existing.ingest ?: item.ingest,
                        thumbnail = existing.thumbnail ?: item.thumbnail,
                        archiveState = existing.archiveState ?: item.archiveState,
                        archiveProgress = if (existing.archiveState != null) {
                            existing.archiveProgress
                        } else {
                            maxOf(existing.archiveProgress, item.archiveProgress)
                        },
                        downloadUrl = existing.downloadUrl ?: item.downloadUrl,
                    )
                }
            }

            val next = merged.values
                .sortedByDescending { it.createdAt }
                .take(MAX_SAVED_ITEMS)

            // ريل سُجّل في Firebase لكن موعده لم يُكتب (انقطاع أو إغلاق التطبيق
            // بين الخطوتين): نعيد كتابة الموعد في كل مزامنة حتى يُقبل على الخادم.
            scheduleRetries = next.filter {
                it.registered &&
                    !it.scheduleSynced &&
                    it.id !in activePublishIds &&
                    SchedulePolicy.canScheduleUrl(it.url) &&
                    it.schedule?.takeIf { slot -> !slot.isFinal }?.future() != null
            }

            toArchive = next.filter {
                it.registered &&
                    SchedulePolicy.canScheduleUrl(it.url) &&
                    !activePublishIds.contains(it.id) &&
                    (it.archiveState == null || (it.archiveState == ArchiveState.FAILED && it.downloadUrl.isNullOrBlank()))
            }

            // لا نكتب إذا ما تغيّر شيء، حتى لا تُعاد الواجهة كل ثانية.
            // عند تأكيد التنظيف يجب أن نكتب حتى لو كان next مساوياً للقائمة بعد
            // استبعاد cleanedIds، لأن المخزّن المحلي ما زال يحمل العنصر القديم.
            if (cleanedIds.isNotEmpty() || next != stored) {
                prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
            }
        }

        pending.forEach { item ->
            register(item)
            // لا نرفع موعداً مضى: إعادة رفعه بعد الحذف تجعل الـWorker ينشر الريل ثانية.
            item.schedule?.future()?.let { pushSchedule(item.id, it.at) }
        }
        scheduleRetries.forEach { item ->
            item.schedule?.takeIf { !it.isFinal }?.future()?.let { slot ->
                pushSchedule(item.id, slot.at)
            }
        }
        toArchive.forEach { item ->
            scope.launch { archive.request(item, tiktok.resolve(item.url)) }
        }
        // تنظيف Firebase وR2 بعد النشر ملك الـWorker وحده (خطوة cleaning) حتى
        // لا يحذف التطبيق سجلاً في منتصف عملية النشر؛ هنا نزيله من القائمة فقط.
        return Result.success(Unit)
    }

    /** الموعد نفسه إن كان ما زال مستقبلاً، وإلا null. */
    private fun PublishSchedule.future(): PublishSchedule? =
        takeIf { at > System.currentTimeMillis() + 60_000L }

    /**
     * يضمن أن الريل مؤرشف في R2 ثم ينزّله إلى Downloads على الجهاز.
     * [onProgress] من 0 إلى 100 في كل المراحل: معالجة الخادم حتى 85، ثم تحميل
     * الملف من 85 إلى 100.
     */
    suspend fun download(item: SavedItem, onProgress: (Int) -> Unit): Result<String> {
        val archived = awaitArchive(item) { percent ->
            onProgress((percent * 85 / 100).coerceIn(0, 85))
        }.getOrElse { return Result.failure(it) }

        return archive.downloadToDevice(archived) { fraction ->
            onProgress(85 + (fraction * 15f).toInt().coerceIn(0, 15))
        }
    }

    /** ينتظر انتهاء معالجة الريل على الخادم، ويطلب البدء إن لم يبدأ بعد. */
    private suspend fun awaitArchive(
        item: SavedItem,
        onProgress: (Int) -> Unit,
    ): Result<SavedItem> {
        val current = item
        if (current.isArchived()) {
            return Result.success(current)
        }
        if (!archive.configured) {
            return Result.failure(IOException("the archive service is not configured"))
        }

        // رابط CDN النظيف لتيك توك: قد تنتهي صلاحيته؛ نعيد حله عند كل إعادة طلب.
        var media = tiktok.resolve(current.url)

        val deadline = System.currentTimeMillis() + ARCHIVE_TIMEOUT_MS
        var lastRequestAt = 0L
        var lastError: String? = null
        var failures = 0
        var best = 0
        var lastChangeAt = System.currentTimeMillis()
        var lastState = ""

        // الطلب الأول ثم الطلب عند الحاجة فقط: إعادة الطلب بينما المهمة تعمل
        // تُصفّر تقدّم الخادم، وهذا سبب نسبة 8 ثم 2.
        suspend fun requestNow() {
            lastRequestAt = System.currentTimeMillis()
            if (current.url?.contains("tiktok.com") == true) {
                val fresh = tiktok.resolve(current.url)
                if (fresh != null) media = fresh
                else if (media == null) media = tiktok.resolve(current.url)
            }
            archive.request(current, media)?.let { lastError = it }
        }

        requestNow()

        while (System.currentTimeMillis() < deadline) {
            delay(1200)
            val status = remote.fetchArchive(current.id)

            // غابت عقدة الأرشيف (طلب ضاع قبل أن يكتبه الخادم): نعيد الطلب.
            if (status == null) {
                if (System.currentTimeMillis() - lastRequestAt >= REQUEST_RETRY_MS) requestNow()
                continue
            }

            if (status.state != lastState || status.progress > best) {
                lastState = status.state
                lastChangeAt = System.currentTimeMillis()
            }

            // النسبة لا ترجع للخلف أبداً أثناء المحاولة نفسها.
            best = maxOf(best, status.progress.coerceIn(0, 100))
            onProgress(best)

            when (status.state) {
                ArchiveState.READY -> {
                    val archived = current.copy(
                        archiveState = ArchiveState.READY,
                        archiveProgress = 100,
                        downloadUrl = status.url?.takeIf { it.isNotBlank() },
                    )
                    updateArchive(archived)
                    return Result.success(archived)
                }

                ArchiveState.FAILED -> {
                    lastError = status.error ?: lastError
                        ?: "the server could not archive this reel"
                    failures += 1
                    if (failures >= MAX_ARCHIVE_FAILURES) {
                        return Result.failure(IOException(lastError))
                    }
                    requestNow()
                }

                else -> {
                    // مهمة الخلفية على Cloudflare قد تُلغى بصمت بعد ~30 ثانية؛
                    // إذا توقّف التقدّم نعيد الطلب (ومع تيك توك نعيد حل رابط CDN).
                    val stalled = System.currentTimeMillis() - lastChangeAt >= STALL_MS
                    if (stalled && System.currentTimeMillis() - lastRequestAt >= REQUEST_RETRY_MS) {
                        lastChangeAt = System.currentTimeMillis()
                        requestNow()
                    }
                }
            }
        }

        return Result.failure(
            IOException(lastError ?: "the server is still processing this reel"),
        )
    }

    /**
     * يجيب أغلفة الريلز التي لا غلاف لها، ويجدّد الأغلفة المنتهية صلاحيتها
     * (روابط تيك توك الموقّعة تنتهي بعد يوم أو يومين فيردّ الخادم 403).
     * يُحفظ الغلاف الجديد محلياً وفي Firebase معاً حتى يظهر على كل الأجهزة.
     */
    suspend fun ensureThumbnails() {
        val local = readLocal()
        val byId = local.associateBy { it.id }

        // البحث عن الأغلفة يجري بالتوازي بدل سلسلة طويلة، والحفظ يبقى تابعاً
        // لأن DataStore يكتب تعديلاً واحداً في المرة.
        local.asSequence()
            .filter { it.url != null && thumbnails.isExpired(it.thumbnail) }
            .take(MAX_THUMBNAIL_LOOKUPS)
            .map { it.id to it.url }
            .toList()
            .chunked(THUMBNAIL_LOOKUPS_PARALLEL)
            .forEach { group ->
                val found = coroutineScope {
                    group.map { (id, url) ->
                        async { id to thumbnails.thumbnailFor(url) }
                    }.awaitAll()
                }
                found.forEach { (id, thumb) ->
                    if (thumb == null) return@forEach
                    // ريل حُذف بينما كان البحث جارياً: لا نحدّثه ولا نرفعه.
                    if (id in deletedIds) return@forEach
                    updateThumbnail(id, thumb)
                    val item = byId[id] ?: return@forEach
                    if (id in deletedIds) return@forEach
                    // نرفعه إلى Firebase أيضاً، وإلا أعادت المزامنة الرابط المنتهي.
                    remote.upload(item.copy(thumbnail = thumb))
                }
            }
    }

    private suspend fun register(item: SavedItem) {
        val link = item.url ?: return
        val thumb = item.thumbnail ?: thumbnails.thumbnailFor(link)
        if (thumb != null && thumb != item.thumbnail) updateThumbnail(item.id, thumb)

        if (!uploadWithRetry(item.copy(thumbnail = thumb))) {
            // قد يكون الرفع نجح على الخادم وانقطع الردّ: نتحقق من Firebase
            // قبل الحكم بالفشل.
            val exists = remote.fetchAll().getOrNull()?.any { it.id == item.id } == true
            if (!exists) {
                markIngestFailed(item.id)
                return
            }
        }
        markRegistered(item.id)

        // الأرشفة في Cloudflare: ريلز إنستغرام وفيديوهات تيك توك.
        // فشل الطلب هنا قد يكون عابراً؛ الحالة الحقيقية تأتي من Firebase/archiveState.
        if (SchedulePolicy.canScheduleUrl(link)) {
            archive.request(item.copy(thumbnail = thumb), tiktok.resolve(link))
        }
    }

    /** يرفع السجل مع محاولات قصيرة: انقطاع عابر لا يعني أن الريل لم يُحفظ. */
    private suspend fun uploadWithRetry(item: SavedItem): Boolean {
        repeat(3) { attempt ->
            if (remote.upload(item)) return true
            if (attempt < 2) delay(900L * (attempt + 1))
        }
        return false
    }

    private suspend fun markRegistered(id: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id == id) saved.copy(registered = true) else saved
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    /**
     * يعلن فشل الإضافة. لا يقلب الحالة إن كانت الخطوات الفعلية اكتملت، ولا
     * يخزّن تفصيل الخطوة: الواجهة تعرض نجاحاً/فشلاً فقط، والسبب الحقيقي
     * يبقى في حالة الأرشيف القادمة من الخادم.
     */
    suspend fun markIngestFailed(id: String) {
        // لا نعلن الفشل قبل التأكد من Firebase: كثير من الأخطاء انقطاع ردّ بعد
        // أن حُفظ الريل وجُدول فعلاً، فكانت الخانة تعرض علامة فشل كاذبة.
        val remoteItems = remote.fetchAll().getOrNull()
        val remoteSchedules = remote.fetchSchedules().getOrDefault(emptyMap())
        val remoteSaved = remoteItems?.any { it.id == id } == true
        val remoteSchedule = remoteSchedules[id]?.takeIf { it.at > 0L }

        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id != id) return@map saved
                val ingest = saved.ingest ?: return@map saved
                if (ingest.phase != IngestPhase.LOADING) return@map saved

                var updated = saved
                if (remoteSaved && !updated.registered) {
                    updated = updated.copy(registered = true)
                }
                if (remoteSchedule != null) {
                    updated = updated.copy(
                        schedule = mergeSchedules(remoteSchedule, updated.schedule),
                        scheduleSynced = true,
                    )
                }
                // إذا اكتملت الخطوتان الفعليتان فلا فشل: الأرشفة تكمل في الخلفية.
                if (updated.isIngestSaved()) {
                    return@map updated.copy(ingest = ingest.copy(phase = IngestPhase.SUCCESS))
                }
                updated.copy(ingest = ingest.copy(phase = IngestPhase.FAILED))
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    suspend fun markIngestSuccess(id: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id != id) return@map saved
                val ingest = saved.ingest ?: return@map saved
                if (ingest.phase == IngestPhase.SUCCESS) return@map saved
                if (ingest.phase == IngestPhase.LOADING || saved.isIngestSaved()) {
                    saved.copy(ingest = ingest.copy(phase = IngestPhase.SUCCESS))
                } else {
                    saved
                }
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    suspend fun clearIngest(id: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id == id && saved.ingest != null) saved.copy(ingest = null) else saved
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    private suspend fun updateThumbnail(id: String, thumbnail: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id == id) saved.copy(thumbnail = thumbnail) else saved
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    private suspend fun updateArchive(item: SavedItem) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id == item.id) {
                    saved.copy(
                        archiveState = item.archiveState,
                        archiveProgress = item.archiveProgress,
                        downloadUrl = item.downloadUrl,
                    )
                } else {
                    saved
                }
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    private suspend fun readLocal(): List<SavedItem> =
        runCatching { context.savedStore.data.first()[SAVED_ITEMS_KEY] }
            .getOrNull()
            ?.let(::decode)
            .orEmpty()

    private fun decode(raw: String?): List<SavedItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<SavedItem>>(raw) }
            .getOrDefault(emptyList())
    }
}
