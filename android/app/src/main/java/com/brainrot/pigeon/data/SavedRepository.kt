package com.brainrot.pigeon.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
private const val MAX_THUMBNAIL_LOOKUPS = 30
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

    private val _publishedExits = MutableSharedFlow<SavedItem>(extraBufferCapacity = 16)
    private val _cleanupExits = MutableSharedFlow<SavedItem>(extraBufferCapacity = 16)

    /**
     * الريلز التي نُشرت للتوّ. تُبثّ قبل حذفها من القائمة حتى تعرض الشبكة
     * علامة الصح وأنيميشن الاختفاء بدل أن تختفي الخانة فجأة.
     */
    val publishedExits: SharedFlow<SavedItem> = _publishedExits.asSharedFlow()

    /** ريلز اكتمل تنظيفها على الخادم؛ تعرض الشبكة تأكيد التنظيف ثم تختفي. */
    val cleanupExits: SharedFlow<SavedItem> = _cleanupExits.asSharedFlow()

    val items: Flow<List<SavedItem>> = context.savedStore.data.map { prefs ->
        decode(prefs[SAVED_ITEMS_KEY])
    }

    suspend fun add(item: SavedItem) {
        context.savedStore.edit { prefs ->
            val current = decode(prefs[SAVED_ITEMS_KEY])
            val next = (listOf(item) + current.filterNot { it.id == item.id })
                .take(MAX_SAVED_ITEMS)
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }

        // الرفع لا يعطّل الواجهة ولا ينتهي بإغلاق شاشة المشاركة.
        if (item.url != null) {
            scope.launch {
                register(item)
                // موعد مضى لا يُرفع أبداً: لو رُفع لعاد الـWorker ونشره مرة ثانية.
                item.schedule?.future()?.let { pushSchedule(item.id, it.at) }
            }
        }
    }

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
        // نفس ترتيب `add` المتكرر: آخر ما وُورِد يبقى في رأس القائمة.
        val ordered = items.asReversed()
        // ما يصل هنا قد يصل من مسارات مختلفة؛ نُبعد تكرار المعرّف نفسه.
        val batch = ordered.distinctBy { it.id }

        context.savedStore.edit { prefs ->
            val current = decode(prefs[SAVED_ITEMS_KEY]).filterNot { it.id in ids }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString((batch + current).take(MAX_SAVED_ITEMS))
        }

        val uploadable = batch.filter { it.url != null }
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

        val last = buildList {
            local.forEach { item -> item.schedule?.at?.takeIf { it > 0L }?.let { add(it) } }
            remoteSchedules?.values?.forEach { schedule ->
                if (schedule.at > 0L) add(schedule.at)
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
    suspend fun deleteReel(item: SavedItem): Result<Unit> {
        val remoteResult = archive.deleteRemote(item.id)
        if (remoteResult.isFailure) return remoteResult
        delete(item.id)
        return Result.success(Unit)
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

        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { item ->
                val at = times[item.id] ?: return@map item
                item.copy(
                    schedule = (item.schedule ?: PublishSchedule()).copy(
                        at = at,
                        state = ScheduleSlots.STATE_SCHEDULED,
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

    /**
     * الموعد يُكتب على الخادم فقط. نحفظ الموعد الذي أقره الخادم (قد يتغيّر
     * لو كان يتداخل مع موعد ريل آخر) حتى يعرضه العدّاد نفسه.
     */
    private suspend fun pushSchedule(id: String, at: Long) {
        val saved = archive.setSchedule(id, at).getOrNull()
        if (saved == null) {
            markIngestFailed(id, "schedule")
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
        val remoteSchedules = remote.fetchSchedules().getOrDefault(emptyMap())
        val remoteIds = remoteItems.map { it.id }.toSet()
        var pending: List<SavedItem> = emptyList()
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

        val liveRemote = remoteItems.filterNot { it.id in cleanedIds }

        context.savedStore.edit { prefs ->
            val stored = decode(prefs[SAVED_ITEMS_KEY])
            val local = stored.filterNot { it.id in cleanedIds }
            val localById = local.associateBy { it.id }
            // فقط ما فشل رفعه يُعاد رفعه: السجل الذي رُفع ثم اختفى من الخادم
            // حُذف هناك (بعد النشر أو يدوياً) ولا يجوز أن يعود للحياة، إلا إذا
            // كان في طور نشر/تنظيف نتابعه حتى نعرض تأكيد التنظيف.
            pending = local.filter { it.url != null && !it.registered && it.id !in activePublishIds }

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
                )
            }
            local.forEach { item ->
                if (item.id in cleanedIds) return@forEach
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
                        schedule = mergeSchedule(existing.schedule, schedule),
                        scheduleSynced = existing.scheduleSynced || item.scheduleSynced || remoteHasSchedule,
                        ingest = existing.ingest ?: item.ingest,
                    )
                }
            }

            val next = merged.values
                .sortedByDescending { it.createdAt }
                .take(MAX_SAVED_ITEMS)

            toArchive = next.filter {
                it.url != null &&
                    it.registered &&
                    isArchivable(it.url) &&
                    !activePublishIds.contains(it.id) &&
                    (it.archiveState == null || (it.archiveState == "failed" && it.downloadUrl.isNullOrBlank()))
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
     * يدمج حالتين لنفس الريل بدون فقدان معلومات التنظيف الحية. لقطة الخادم أغنى
     * أثناء النشر/التنظيف؛ Firebase قد يصل متأخراً لكن يبقى مصدراً رسمياً للحالة.
     */
    private fun mergeSchedule(existing: PublishSchedule?, incoming: PublishSchedule?): PublishSchedule? {
        if (existing == null) return incoming
        if (incoming == null) return existing
        val incomingRich = incoming.stageAt > 0L || incoming.cleanupAt > 0L ||
            incoming.cleanupActive || incoming.cleanupR2Deleted || !incoming.cleanupRecordsPresent ||
            !incoming.cleanupError.isNullOrBlank()
        val existingRich = existing.stageAt > 0L || existing.cleanupAt > 0L ||
            existing.cleanupActive || existing.cleanupR2Deleted || !existing.cleanupRecordsPresent ||
            !existing.cleanupError.isNullOrBlank()
        val preferIncoming = incoming.state != existing.state || incomingRich || !existingRich
        val base = if (preferIncoming) incoming else existing
        val other = if (preferIncoming) existing else incoming
        return base.copy(
            at = if (base.at > 0L) base.at else other.at,
            timezone = base.timezone.ifBlank { other.timezone },
            error = base.error ?: other.error,
            attempts = maxOf(base.attempts, other.attempts),
            containerId = base.containerId ?: other.containerId,
            mediaId = base.mediaId ?: other.mediaId,
            publishedAt = maxOf(base.publishedAt, other.publishedAt),
            stageAt = maxOf(base.stageAt, other.stageAt),
            cleanupAt = maxOf(base.cleanupAt, other.cleanupAt),
            manualPublish = base.manualPublish || other.manualPublish,
            publishSource = base.publishSource ?: other.publishSource,
            cleanupError = base.cleanupError ?: other.cleanupError,
            cleanupActive = base.cleanupActive || other.cleanupActive,
            cleanupR2Deleted = base.cleanupR2Deleted || other.cleanupR2Deleted,
            cleanupRecordsPresent = base.cleanupRecordsPresent && other.cleanupRecordsPresent,
        )
    }

    /**
     * يضمن أن الريل مؤرشف في R2 ثم ينزّله إلى Downloads على الجهاز.
     * [onProgress] من 0 إلى 100: 0..85 معالجة الخادم، 85..100 تحميل الملف.
     */
    suspend fun download(item: SavedItem, onProgress: (Int) -> Unit): Result<String> {
        val archived = awaitArchive(item, onProgress).getOrElse { return Result.failure(it) }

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
        if (current.archiveState == "ready" && !current.downloadUrl.isNullOrBlank()) {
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
            onProgress(best * 85 / 100)

            when (status.state) {
                "ready" -> {
                    val archived = current.copy(
                        archiveState = "ready",
                        archiveProgress = 100,
                        downloadUrl = status.url?.takeIf { it.isNotBlank() },
                    )
                    updateArchive(archived)
                    return Result.success(archived)
                }

                "failed" -> {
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
     * يجيب صور الغلاف للريلز القديمة التي انضافت قبل إضافة الثمبنيل،
     * بحد أقصى 30 محاولة في كل فتح للتطبيق.
     */
    suspend fun ensureThumbnails() {
        val local = readLocal()

        // البحث عن الأغلفة يجري بالتوازي (ثلاثة في المرة) بدل سلسلة طويلة،
        // والحفظ يبقى تابعاً لأن DataStore يكتب تعديلاً واحداً في المرة.
        local.asSequence()
            .filter { it.url != null && it.thumbnail == null }
            .take(MAX_THUMBNAIL_LOOKUPS)
            .map { it.id to it.url }
            .toList()
            .chunked(UPLOAD_PARALLELISM)
            .forEach { group ->
                val found = coroutineScope {
                    group.map { (id, url) ->
                        async { id to thumbnails.thumbnailFor(url) }
                    }.awaitAll()
                }
                found.forEach { (id, thumb) ->
                    if (thumb != null) updateThumbnail(id, thumb)
                }
            }
    }

    private suspend fun register(item: SavedItem) {
        val link = item.url ?: return
        val thumb = item.thumbnail ?: thumbnails.thumbnailFor(link)
        if (thumb != null && thumb != item.thumbnail) updateThumbnail(item.id, thumb)

        if (!remote.upload(item.copy(thumbnail = thumb))) {
            markIngestFailed(item.id, "reel")
            return
        }
        markRegistered(item.id)

        // الأرشفة في Cloudflare: ريلز إنستغرام وفيديوهات تيك توك.
        // فشل الطلب هنا قد يكون عابراً؛ الحالة الحقيقية تأتي من Firebase/archiveState.
        if (isArchivable(link)) {
            archive.request(item.copy(thumbnail = thumb), tiktok.resolve(link))
        }
    }

    private suspend fun markRegistered(id: String) {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id == id) saved.copy(registered = true) else saved
            }
            prefs[SAVED_ITEMS_KEY] = json.encodeToString(next)
        }
    }

    suspend fun markIngestFailed(id: String, @Suppress("UNUSED_PARAMETER") step: String = "unknown") {
        context.savedStore.edit { prefs ->
            val next = decode(prefs[SAVED_ITEMS_KEY]).map { saved ->
                if (saved.id != id) return@map saved
                val ingest = saved.ingest ?: return@map saved
                if (ingest.phase != IngestPhase.LOADING) return@map saved
                // إذا اكتملت الشروط الفعلية، لا نقلب الحالة إلى فشل بسبب خطأ عابر.
                if (saved.isIngestReady()) {
                    return@map saved.copy(ingest = ingest.copy(phase = IngestPhase.SUCCESS, error = null))
                }
                saved.copy(ingest = ingest.copy(phase = IngestPhase.FAILED, error = step))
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
                if (ingest.phase == IngestPhase.LOADING || saved.isIngestReady()) {
                    saved.copy(ingest = ingest.copy(phase = IngestPhase.SUCCESS, error = null))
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

    /**
     * الأرشفة تعمل لريلز إنستغرام وفيديوهات تيك توك فقط (لا بروفايلات تيك توك)،
     * بنفس معرّفات الـWorker.
     */
    private fun isArchivable(link: String?): Boolean {
        if (link == null) return false
        if (link.contains("instagram.com")) return true
        if (!link.contains("tiktok.com")) return false
        return link.contains("/video/") ||
            link.contains("vm.tiktok.com") ||
            link.contains("vt.tiktok.com") ||
            link.contains("/t/")
    }
}
