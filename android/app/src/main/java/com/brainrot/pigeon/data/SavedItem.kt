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
    val error: String? = null,
)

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
 * [archiveState] إحدى queued / downloading / storing / ready / failed،
 * و[archiveProgress] من 0 إلى 100، و[downloadUrl] رابط الملف المخزّن.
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
    val remoteUrl: String? = null,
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
    fun isIngestReady(): Boolean =
        registered &&
            scheduleSynced &&
            archiveState == "ready" &&
            !downloadUrl.isNullOrBlank()
}
