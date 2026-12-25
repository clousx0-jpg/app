package com.brainrot.pigeon.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.brainrot.pigeon.data.ArchiveState
import com.brainrot.pigeon.data.IngestPhase
import com.brainrot.pigeon.data.PublishSchedule
import com.brainrot.pigeon.data.SavedItem
import com.brainrot.pigeon.data.SavedRepository
import com.brainrot.pigeon.data.ScheduleSlots
import com.brainrot.pigeon.data.ServerSchedule
import com.brainrot.pigeon.data.canPublishNow
import com.brainrot.pigeon.data.mergeSchedules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** حالة تحميل ريل واحد على الجهاز. */
data class DownloadUi(
    val percent: Int = 0,
    val running: Boolean = true,
    val done: Boolean = false,
    val error: String? = null,
)

/** العلامة التي تظهر على الخانة قبل اختفائها من الشبكة. */
enum class ReelExitKind { Published, Deleted, CleanupDone }

private data class ExitMark(val item: SavedItem, val kind: ReelExitKind)

/** مدة بقاء علامة النشر/الحذف على الخانة قبل أن تختفي. */
private const val EXIT_HOLD_MS = 1_150L

/** مدة إظهار تأكيد اكتمال التنظيف قبل اختفاء الخانة. */
private const val CLEANUP_EXIT_HOLD_MS = 3_200L

/** مدة بقاء علامة نجاح/فشل الإضافة قبل عودة الخانة لشكلها الطبيعي. */
private const val INGEST_RESULT_HOLD_MS = 1_400L

/** سقف انتظار خطوات الإضافة؛ بعده تُعلن الخانة فاشلة بدل التحميل الأبدي. */
private const val INGEST_TIMEOUT_MS = 180_000L

// العدّ التنازلي وحالة النشر من الخادم وحده: نقرأ لقطة `/schedules` دورياً،
// ونحرّك الساعة المعروضة من نفس نقطة وقت الخادم بين لقطة وأخرى.
// الريلز الثلاثة الأولى (الأقرب للنشر): نقرأ لقطة المواعيد من الخادم كل
// ثانيتين دائماً، فيتحدّث العدّاد وحالتهم لحظياً من ساعة الخادم نفسها.
private const val LIVE_POLL_MS = 2_000L
private const val FIRST_REEL_WINDOW_MS = 120_000L

// إعادة محاولة الأغلفة الناقصة/المنتهية دورياً بدل انتظار إغلاق التطبيق.
private const val THUMBNAIL_RETRY_MS = 30_000L

/** نقطة ساعة الخادم: وقته لحظة القراءة، وما مضى عليه بساعة الجهاز المستقرة. */
private data class ClockAnchor(val serverTime: Long, val elapsed: Long)

private fun ServerSchedule.toSchedule() = PublishSchedule(
    at = at,
    state = state,
    error = error,
    publishedAt = publishedAt,
    mediaId = mediaId,
    stageAt = stageAt,
    cleanupAt = cleanupAt,
    attempts = attempts,
    manualPublish = manualPublish,
    publishSource = publishSource,
    cleanupError = cleanupError,
    cleanupActive = cleanup?.active == true || state == ScheduleSlots.STATE_CLEANING,
    cleanupR2Deleted = cleanup?.r2Deleted == true,
    cleanupRecordsPresent = cleanup?.recordsPresent != false,
)

/**
 * يعرض قائمة الريلز المجدولة؛ المزامنة مع Firebase تحدث عند فتح التطبيق،
 * وتُعاد كل 1.5 ثانية ما دام فيه ريل قيد المعالجة على الخادم.
 */
class SavedViewModel(private val repository: SavedRepository) : ViewModel() {

    /** القائمة الحيّة: الريل المنشور يغادرها فوراً بعد وصول البث الحيّ. */
    private val live: StateFlow<List<SavedItem>> = repository.items.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    /** خانات تظهر عليها علامة خروج مؤقتاً قبل أن تختفي. */
    private val marks = MutableStateFlow<Map<String, ExitMark>>(emptyMap())

    /** مواعيد الخادم وحالاتها كما وصلت في آخر لقطة ناجحة. */
    private val serverSchedules = MutableStateFlow<Map<String, ServerSchedule>>(emptyMap())

    /**
     * مواعيد السحب الجديد قبل أن يؤكدها الخادم: تُطبّق فوراً حتى تستقر الشبكة
     * تحت الإصبع بعد الإفلات، ثم تُمسح بعد قراءة اللقطة التي أكدها الخادم.
     */
    private val pendingTimes = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * ما تعرضه الشبكة: القائمة الحيّة مع إبقاء الريل المعلَّم ظاهراً حتى
     * ينتهي أنيميشن الصح أو الحذف، ومع الموعد والحالة اللذين يقررهما الخادم
     * بدل النسخة المحلية.
     */
    val items: StateFlow<List<SavedItem>> =
        combine(live, marks, serverSchedules, pendingTimes) { current, exits, schedules, pending ->
            val liveIds = current.mapTo(HashSet(current.size)) { it.id }
            val held = exits.values.mapNotNull { mark ->
                mark.item.takeIf { it.id !in liveIds }
            }
            (current + held)
                .map { item ->
                    val fromServer = schedules[item.id]?.takeIf { it.at > 0L }?.toSchedule()
                    val moved = pending[item.id]
                    when {
                        moved != null -> item.copy(
                            schedule = (mergeSchedules(fromServer, item.schedule) ?: PublishSchedule())
                                .copy(at = moved, state = ScheduleSlots.STATE_SCHEDULED),
                        )

                        else -> item.copy(schedule = mergeSchedules(fromServer, item.schedule))
                    }
                }
                // الأقرب موعداً أولاً: نفس ترتيب النشر على الخادم، وغير المجدول آخراً.
                .sortedWith(
                    compareBy<SavedItem>(
                        { it.schedule?.at?.takeIf { at -> at > 0L } ?: Long.MAX_VALUE },
                        { -it.createdAt },
                    ),
                )
        }
            // كل خمس ثوانٍ تصل لقطة جديدة؛ لا نعيد رسم الشبكة إن لم يتغيّر شيء.
            .distinctUntilChanged()
            // الدمج والنسخ والترتيب خارج الخيط الرئيسي فلا يتقطّع السحب عند كل لقطة.
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = emptyList(),
            )

    /** معرّف كل خانة خارجة ونوع علامتها. */
    val exits: StateFlow<Map<String, ReelExitKind>> = marks
        .map { marked -> marked.mapValues { (_, mark) -> mark.kind } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyMap(),
        )

    private val _downloads = MutableStateFlow<Map<String, DownloadUi>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadUi>> = _downloads.asStateFlow()

    /** رسالة فشل حذف ريل (تُعرض مرة واحدة ثم تُمسح). */
    private val _deleteError = MutableStateFlow<String?>(null)
    val deleteError: StateFlow<String?> = _deleteError.asStateFlow()

    /** رسالة فشل تغيير الموعد (تُعرض مرة واحدة ثم تُمسح). */
    private val _scheduleError = MutableStateFlow<String?>(null)
    val scheduleError: StateFlow<String?> = _scheduleError.asStateFlow()

    /** ريلز طُلب نشرها الآن وطلباتها في الطريق: تُعطَّل أزرارها حتى يردّ الخادم. */
    private val _publishingIds = MutableStateFlow<Set<String>>(emptySet())

    /** ريلز طلب حذفها في الطريق: تمنع الضغط المكرّر على زر الحذف. */
    private val deletingIds = mutableSetOf<String>()
    val publishingIds: StateFlow<Set<String>> = _publishingIds.asStateFlow()

    /** آخر نقطة ساعة من الخادم؛ كل العرض يُحسب منها. */
    private val clock = MutableStateFlow(
        ClockAnchor(System.currentTimeMillis(), SystemClock.elapsedRealtime()),
    )

    /** ساعة الخادم المعروضة، تتقدّم كل ثانية من نقطة الخادم نفسها. */
    private val _serverNow = MutableStateFlow(System.currentTimeMillis())
    val serverNow: StateFlow<Long> = _serverNow.asStateFlow()

    init {
        viewModelScope.launch {
            repository.cleanupExits.collect { item ->
                marks.update { it + (item.id to ExitMark(item, ReelExitKind.CleanupDone)) }
                launch {
                    delay(CLEANUP_EXIT_HOLD_MS)
                    marks.update { it - item.id }
                }
            }
        }
        viewModelScope.launch {
            // المزامنة أولاً حتى تصل المواعيد الجديدة بسرعة، ثم جدولة الأغلفة
            // المنتهية في الخلفية (لا تحجب ظهور الشبكة).
            repository.syncFromRemote()
            repository.ensureThumbnails()
        }
        // متابعة حيّة: تغييرات Firebase تصل فوراً وتنعكس على حالة الخانة.
        viewModelScope.launch { repository.observeRemote() }
        // لقطة العدّ التنازلي من الخادم: الوقت المتبقي والحالة لكل ريل.
        viewModelScope.launch {
            while (isActive) {
                refreshSchedules()
                val anchor = clock.value
                val now = anchor.serverTime + (SystemClock.elapsedRealtime() - anchor.elapsed)
                val reels = serverSchedules.value.values
                val soonest = reels
                    .filter { it.at > 0L }
                    .filter {
                        it.state != ScheduleSlots.STATE_PUBLISHED &&
                            it.state != ScheduleSlots.STATE_FAILED &&
                            it.state != ScheduleSlots.STATE_UNVERIFIED
                    }
                    .minOfOrNull { it.at }
                val live = reels.any { schedule ->
                    schedule.state == ScheduleSlots.STATE_CREATING ||
                        schedule.state == ScheduleSlots.STATE_PREPARING ||
                        schedule.state == ScheduleSlots.STATE_PREPARED ||
                        schedule.state == ScheduleSlots.STATE_PUBLISHING ||
                        schedule.state == ScheduleSlots.STATE_VERIFYING ||
                        schedule.state == ScheduleSlots.STATE_CLEANING ||
                        schedule.state == ScheduleSlots.STATE_PUBLISHED
                } || (soonest != null && soonest - now <= FIRST_REEL_WINDOW_MS)
                // ريل قرب موعده أو في طريق النشر/التنظيف: نسحب Firebase أيضاً
                // حتى تظهر حالته وتختفي عند الحذف ولو انقطع البث الحيّ.
                if (live) repository.syncFromRemote()
                delay(LIVE_POLL_MS)
            }
        }
        // ساعة العرض تنطلق من وقت الخادم ولا تتقدّم إلا بساعة الجهاز المستقرة،
        // فلا يهم ضبط ساعة الهاتف ولا يوجد عدّاد ثانٍ يخالف الخادم. تدقّ كل
        // ثانية دائماً حتى يتحدّث عدّاد الريلز الأولى لحظياً.
        viewModelScope.launch {
            while (isActive) {
                val anchor = clock.value
                _serverNow.value =
                    anchor.serverTime + (SystemClock.elapsedRealtime() - anchor.elapsed)
                delay(1_000L)
            }
        }
        pollArchives()
        watchIngestStates()
    }

    /**
     * يحذف الريل من التطبيق ومن Firebase وR2. تظهر علامة السلة الحمراء
     * مباشرة، وتبقى حتى ينتهي الطلب ومدّة الأنيميشن معاً ثم تختفي الخانة.
     * لو فشل الحذف تُرفع العلامة ويبقى الريل في مكانه.
     */
    fun delete(item: SavedItem) {
        if (marks.value.containsKey(item.id) || !deletingIds.add(item.id)) return

        viewModelScope.launch {
            val startedAt = System.currentTimeMillis()
            val error = repository.deleteReel(item).exceptionOrNull()
            if (error != null) {
                deletingIds.remove(item.id)
                _deleteError.value = error.message ?: "delete failed"
                return@launch
            }

            // الخادم أكّد الحذف: الآن تظهر علامة الحذف وتختفي الخانة فعلاً.
            marks.update { it + (item.id to ExitMark(item, ReelExitKind.Deleted)) }
            val remaining = EXIT_HOLD_MS - (System.currentTimeMillis() - startedAt)
            if (remaining > 0L) delay(remaining)
            marks.update { it - item.id }
            deletingIds.remove(item.id)
        }
    }

    fun dismissDeleteError() {
        _deleteError.value = null
    }

    /**
     * تحديث فوري لريل واحد: يعيد قراءة Firebase والخادم (السجل والموعد والحالة
     * والأرشيف والغلاف)، فيظهر كل تغيّر على الخانة بلا انتظار الدورة التالية.
     */
    fun refresh(item: SavedItem) {
        viewModelScope.launch {
            repository.refreshReel(item.id).onFailure { error ->
                _scheduleError.value = error.message ?: "could not refresh the reel"
            }
            refreshSchedules()
        }
    }

    /** يغيّر موعد النشر على الخادم من قائمة الضغطة المطوّلة. */
    fun reschedule(item: SavedItem, at: Long) {
        viewModelScope.launch {
            repository.reschedule(item, at).onFailure { error ->
                _scheduleError.value = error.message ?: "could not change the date"
            }
            // الموعد الجديد والوقت المتبقي يصلان من الخادم بعد الكتابة.
            refreshSchedules()
        }
    }

    /**
     * ترتيب الشبكة بالسحب: المواعيد نفسها تتوزّع على الريلز حسب الترتيب الجديد
     * (سحب ريل 26 نوفمبر فوق ريل 29 يعطي الأول 26 والثاني 29). التطبيق يطبّق
     * التوزيع فوراً حتى لا ترتدّ الخانة، والخادم يكتبه ويؤكده بعدها.
     */
    fun reorder(orderedIds: List<String>) {
        val current = items.value.associateBy { it.id }
        val knownSchedules = serverSchedules.value
        val ids = orderedIds.filter { id ->
            val item = current[id] ?: return@filter false
            if (!item.canReorder()) return@filter false
            // الترتيب يُرسل للخادم، فلازم يكون كل ريل موجوداً في لقطة الخادم
            // وقابلاً لإعادة الجدولة هناك. ريل محلي فقط أو قيد النشر يُستبعد.
            val server = knownSchedules[id] ?: return@filter false
            server.at > 0L &&
                server.state != ScheduleSlots.STATE_PUBLISHING &&
                server.state != ScheduleSlots.STATE_VERIFYING &&
                server.state != ScheduleSlots.STATE_CLEANING &&
                server.state != ScheduleSlots.STATE_PUBLISHED &&
                server.state != ScheduleSlots.STATE_UNVERIFIED &&
                server.state != ScheduleSlots.STATE_FAILED
        }
        if (ids.size < 2) return

        // المواعيد من لقطة الخادم نفسها (لا من النسخة المحلية) حتى يطابق ما
        // سيرتبه الخادم تماماً.
        val times = ids.mapNotNull { id ->
            knownSchedules[id]?.at?.takeIf { it > 0L }
        }.sorted()
        if (times.size != ids.size) return

        val next = ids.mapIndexed { index, id -> id to times[index] }.toMap()
        // لا تغيير فعلي: لا نرسل طلباً بلا داع.
        if (next.all { (id, at) -> current[id]?.schedule?.at == at }) return

        pendingTimes.value = next
        viewModelScope.launch {
            repository.reorder(ids).onFailure { error ->
                _scheduleError.value = error.message ?: "could not reorder the reels"
            }
            // الترتيب النهائي والمواعيد تأتي من الخادم، لا من التطبيق.
            refreshSchedules()
            pendingTimes.value = emptyMap()
        }
    }

    /**
     * ينشر الريل الآن: يطلب من الخادم إلغاء العدّاد ثم يمشي الخادم في خطوات
     * النشر العادية نفسها (نشر، تأكيد، تنظيف). لا نشر ولا حساب وقت هنا.
     *
     * الخادم قد يعيد 202 مع `ok:false` عندما يكون إنستغرام ما زال يعالج الفيديو؛
     * هذا ليس فشلاً نهائياً، لذلك نعرض رسالة الخادم ونترك الحالة الحية من Firebase
     * تتابع النشر والتنظيف على نفس الخانة.
     */
    fun publishNow(item: SavedItem) {
        val slot = item.schedule ?: return
        if (!slot.canPublishNow) return
        if (item.id in _publishingIds.value) return
        _publishingIds.update { it + item.id }

        viewModelScope.launch {
            repository.publishNow(item)
                .onSuccess { status ->
                    if (status.ok) {
                        repository.markPublished(item, status.state.ifBlank { ScheduleSlots.STATE_PUBLISHED })
                    } else if (!status.error.isNullOrBlank()) {
                        // إنستغرام قد يكون ما زال يعالج: نظهر الرسالة لكن نبقي الريل
                        // في الشبكة حتى نرى النشر/التنظيف حيّاً من Firebase.
                        _scheduleError.value = status.error
                    }
                }
                .onFailure { error ->
                    _scheduleError.value = error.message ?: "could not publish now"
                }
            _publishingIds.update { it - item.id }
            // الحالة بعد الطلب تأتي من الخادم/Firebase، لا من التطبيق.
            refreshSchedules()
        }
    }

    fun dismissScheduleError() {
        _scheduleError.value = null
    }

    /**
     * يقرأ لقطة العدّ التنازلي من الخادم ويثبّت ساعة العرض عليها. الفشل لا
     * يمسح آخر لقطة: يبقى العدّاد يتقدّم من آخر نقطة صحيحة حتى تعود الشبكة.
     */
    private suspend fun refreshSchedules() {
        val snapshot = repository.scheduleSnapshot() ?: return
        if (snapshot.serverTime <= 0L) return
        clock.value = ClockAnchor(snapshot.serverTime, SystemClock.elapsedRealtime())
        serverSchedules.value = snapshot.reels
    }

    /** ينزّل الريل من R2 إلى Downloads مع نسبة 0..100 على البطاقة. */
    fun download(item: SavedItem) {
        if (_downloads.value[item.id]?.running == true) return

        _downloads.update { it + (item.id to DownloadUi(percent = 0)) }
        viewModelScope.launch {
            repository.download(item) { percent ->
                _downloads.update { it + (item.id to DownloadUi(percent = percent)) }
            }.onSuccess {
                _downloads.update {
                    it + (item.id to DownloadUi(percent = 100, running = false, done = true))
                }
            }.onFailure { error ->
                _downloads.update {
                    it + (
                        item.id to DownloadUi(
                            running = false,
                            error = error.message ?: "download failed",
                        )
                        )
                }
            }
        }
    }

    fun dismissDownload(id: String) {
        _downloads.update { it - id }
    }

    /** رابط الفيديو المخزّن في Cloudflare لعرضه لمحة داخل التطبيق. */
    fun previewUrl(item: SavedItem): String? = repository.previewUrl(item)

    /**
     * يدير عمر حالة الإضافة: يرقّيها إلى نجاح لحظة اكتمال الخطوات الثلاث فعلياً
     * في Firebase/Cloudflare، ثم يمسحها بعد إظهار العلامة مدة قصيرة فتعود
     * الخانة خانة ريل عادية. الفشل يأتي من المستودع نفسه لا من مؤقت هنا.
     */
    private fun watchIngestStates() {
        viewModelScope.launch {
            val startedAt = mutableMapOf<String, Long>()
            val marked = mutableSetOf<String>()
            val clearing = mutableSetOf<String>()
            live.collect { items ->
                items.forEach { item ->
                    val ingest = item.ingest ?: run {
                        startedAt.remove(item.id)
                        marked.remove(item.id)
                        return@forEach
                    }
                    when (ingest.phase) {
                        IngestPhase.LOADING -> {
                            val since = startedAt.getOrPut(item.id) { System.currentTimeMillis() }
                            val failed = item.archiveState == ArchiveState.FAILED ||
                                System.currentTimeMillis() - since >= INGEST_TIMEOUT_MS
                            when {
                                item.isIngestComplete() && marked.add(item.id) -> launch {
                                    repository.markIngestSuccess(item.id)
                                }

                                failed && marked.add(item.id) -> launch {
                                    repository.markIngestFailed(item.id)
                                }
                            }
                        }

                        IngestPhase.FAILED -> {
                            if (item.isIngestComplete() && marked.add("recover-${item.id}")) {
                                launch { repository.markIngestSuccess(item.id) }
                                return@forEach
                            }
                            if (!clearing.add(item.id)) return@forEach
                            launch {
                                delay(INGEST_RESULT_HOLD_MS)
                                repository.clearIngest(item.id)
                                clearing.remove(item.id)
                                marked.remove(item.id)
                                startedAt.remove(item.id)
                            }
                        }

                        IngestPhase.SUCCESS -> {
                            if (!clearing.add(item.id)) return@forEach
                            launch {
                                delay(INGEST_RESULT_HOLD_MS)
                                repository.clearIngest(item.id)
                                clearing.remove(item.id)
                                marked.remove(item.id)
                                startedAt.remove(item.id)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun pollArchives() {
        viewModelScope.launch {
            var lastThumbsAt = System.currentTimeMillis()
            while (isActive) {
                val processing = live.value.any { it.isProcessing() }
                // نزامن دائماً: الريل المنشور يختفي من القائمة والقاعدة بلا حاجة
                // لإغلاق التطبيق وفتحه من جديد.
                repository.syncFromRemote()
                val now = System.currentTimeMillis()
                if (now - lastThumbsAt >= THUMBNAIL_RETRY_MS) {
                    lastThumbsAt = now
                    // غلاف فشل جلبه وقت الإضافة يُعاد طلبه هنا بدل انتظار
                    // إغلاق التطبيق وفتحه من جديد.
                    repository.ensureThumbnails()
                }
                // احتياط فقط لو انقطع البث الحيّ؛ التحديث اللحظي يأتي منه،
                // فالسحب الدوري أثناء المعالجة يبقى هادئاً ولا يزاحم الشبكة.
                delay(if (processing) 3_000 else 30_000)
            }
        }
    }
}

/** حُفظ الريل فعلاً في Firebase (التسجيل والجدولة)، لا بمؤقت محلي. */
private fun SavedItem.isIngestComplete(): Boolean = isIngestSaved()
