package com.brainrot.pigeon.data

import kotlinx.serialization.Serializable

/** مرحلة إضافة الريل عبر المشاركة: تحميل حيّ ثم نتيجة مختصرة ثم خانة طبيعية. */
@Serializable
enum class IngestPhase { LOADING, SUCCESS, FAILED }

/**
 * حالة إضافة حيّة تظهر فوق خانة الريل حتى اكتمال تسجيله في Firebase وجدولته
 * وأرشفته في Cloudflare. الخطوات تُحسب من الحالة الفعلية، لا من مؤقتات محلية.
 */
@Serializable
data class IngestState(
    val phase: IngestPhase = IngestPhase.LOADING,
)

/**
 * حالات عقدة `/archive/<id>` في Firebase، كما يكتبها الـWorker وحده:
 * تبدأ queued، تمرّ downloading ثم storing، وتنتهي ready أو failed.
 * كل التطبيق يقرأ منها هذه الثوابت بدل نصوص متفرقة.
 */
object ArchiveState {
    const val QUEUED = "queued"
    const val DOWNLOADING = "downloading"
    const val STORING = "storing"
    const val READY = "ready"
    const val FAILED = "failed"
}

/**
 * عنصر مجدول وصل عن طريق Share Sheet (رابط Reel/TikTok أو ملف وسائط).
 *
 * [registered] يعني أن السجل مرفوع ومحفوظ فعلاً في قائمة Firebase الخاصة
 * بالتطبيق؛ يصير true بعد نجاح الرفع أو بعد سحبه من قاعدة البيانات.
 *
 * [scheduleSynced] يعني أن الموعد كُتب فعلاً في عقدة schedules في Firebase/الخادم،
 * لا فقط أنه محسوب محلياً.
 *
 * حقول الأرشيف يكتبها Worker على Cloudflare بعد ما ينزّل الريل ويخزنه في R2:
 * [archiveState] إحدى قيم [ArchiveState]، و[archiveProgress] من 0 إلى 100،
 * و[downloadUrl] رابط الملف المخزّن.
 */
@Serializable
data class SavedItem(
    val id: String,
    val platform: String,
    val kind: String = "link",
    val url: String? = null,
    val title: String? = null,
    val filePath: String? = null,
    val fileName: String? = null,
    val mimeType: String? = null,
    /** رابط صورة غلاف الريل من إنستغرام (oEmbed). */
    val thumbnail: String? = null,
    val registered: Boolean = false,
    /** الموعد مسجّل فعلاً في Firebase/الخادم (لا يكفي وجوده محلياً). */
    val scheduleSynced: Boolean = false,
    val archiveState: String? = null,
    val archiveProgress: Int = 0,
    val downloadUrl: String? = null,
    /** موعد النشر التلقائي من Cloudflare إلى إنستغرام (null = غير مجدول). */
    val schedule: PublishSchedule? = null,
    /** حالة إضافة حيّة فوق الخانة؛ null يعني خانة ريل طبيعية. */
    val ingest: IngestState? = null,
    val createdAt: Long = 0L,
) {

    /** الملف منزّل ومحفوظ فعلاً في R2 وجاهز للتنزيل على الجهاز. */
    fun isArchived(): Boolean = archiveState == ArchiveState.READY && !downloadUrl.isNullOrBlank()

    /** اكتملت خطوات الإضافة الثلاث فعلياً: تسجيل، جدولة، أرشفة. */
    fun isIngestReady(): Boolean = registered && scheduleSynced && isArchived()

    /**
     * حُفظ الريل فعلاً في Firebase: التسجيل والجدولة تمّا. الأرشفة في Cloudflare
     * تكمل في الخلفية ولا تُعتبر فشلاً في الإضافة.
     */
    fun isIngestSaved(): Boolean = registered && scheduleSynced

    /** الخادم ما زال يعالج الريل: تُعرض نسبة التقدّم على الخانة. */
    fun isProcessing(): Boolean = when (archiveState) {
        ArchiveState.QUEUED, ArchiveState.DOWNLOADING, ArchiveState.STORING -> true
        else -> false
    }

    /** الريل يدخل في السحب وإعادة الترتيب فقط إن كان مجدولاً وليس في طريق النشر. */
    fun canReorder(): Boolean {
        val slot = schedule ?: return false
        return slot.canEditSchedule &&
            slot.at > System.currentTimeMillis() + ScheduleSlots.MIN_LEAD_MS
    }
}
