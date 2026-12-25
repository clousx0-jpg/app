package com.brainrot.pigeon.data

import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * موعد نشر ريل على إنستغرام من سيرفرات Cloudflare.
 *
 * [at] هو الوقت الفعلي (epoch millis) بتوقيت الجزائر، و[state] يكتبه الـWorker:
 * scheduled / creating / publishing / published / failed.
 */
@Serializable
data class PublishSchedule(
    val at: Long = 0L,
    val timezone: String = ScheduleSlots.TIMEZONE,
    val state: String = ScheduleSlots.STATE_SCHEDULED,
    val error: String? = null,
    val attempts: Int = 0,
    val containerId: String? = null,
    val mediaId: String? = null,
    val publishedAt: Long = 0L,
    val stageAt: Long = 0L,
    val cleanupAt: Long = 0L,
    val manualPublish: Boolean = false,
    val publishSource: String? = null,
    val cleanupError: String? = null,
    val cleanupActive: Boolean = false,
    val cleanupR2Deleted: Boolean = false,
    val cleanupRecordsPresent: Boolean = true,
)

/** الريل نُشر فعلاً على إنستغرام: يُحذف من القائمة بعدها. */
val PublishSchedule.isPublished: Boolean
    get() = state == ScheduleSlots.STATE_PUBLISHED || publishedAt > 0L

/**
 * الريل يخرج إلى إنستغرام الآن على الخادم. هذه حالة حقيقية من الـWorker،
 * لا استنتاج من التطبيق لأن العدّاد وصل صفراً.
 */
val PublishSchedule.isPublishing: Boolean
    get() = state == ScheduleSlots.STATE_PUBLISHING ||
        state == ScheduleSlots.STATE_VERIFYING ||
        state == ScheduleSlots.STATE_CLEANING

/** الريل وصل حالة نهائية لا يعيدها الخادم تلقائياً. */
val PublishSchedule.isFinal: Boolean
    get() = state == ScheduleSlots.STATE_PUBLISHED ||
        state == ScheduleSlots.STATE_FAILED ||
        state == ScheduleSlots.STATE_UNVERIFIED

/** يمكن تغيير موعده أو ترتيبه: ليس قيد النشر ولم يُنشر ولم يُعلَّق تأكيده. */
val PublishSchedule.canEditSchedule: Boolean
    get() = at > 0L && !isPublishing && !isPublished &&
        state != ScheduleSlots.STATE_UNVERIFIED

/**
 * يمكن "النشر الآن": نفس شروط الخادم في `_publish_now` — ليس قيد النشر،
 * ولم يُنشر من قبل، ولم يكن آخر نشر له غير مؤكد.
 */
val PublishSchedule.canPublishNow: Boolean
    get() = canEditSchedule

/** خطة الموعد التي تظهر في نافذة المشاركة. */
sealed interface SchedulePlan {
    /** لا يوجد أي ريل مجدول بعد: المستخدم يختار الوقت ثم التاريخ. */
    data object Manual : SchedulePlan

    /** يوجد ريل سابق: نحسب الموعد التالي تلقائياً. */
    data class Auto(val at: Long) : SchedulePlan
}

/**
 * قواعد الجدولة الثابتة: 19:00 بتوقيت الجزائر، وريل واحد كل يوم
 * (أي النشر في اليوم التالي لآخر ريل). الاختبارات في ScheduleSlotsTest.
 */
object ScheduleSlots {

    const val TIMEZONE = "Africa/Algiers"
    const val PUBLISH_HOUR = 19
    const val PUBLISH_MINUTE = 0

    /** يوم واحد بين كل ريل وآخر: ريل كل يوم في نفس الساعة. */
    const val DAYS_BETWEEN = 1

    const val STATE_SCHEDULED = "scheduled"
    const val STATE_CREATING = "creating"
    const val STATE_PREPARING = "preparing"
    const val STATE_PREPARED = "prepared"
    const val STATE_PUBLISHING = "publishing"
    const val STATE_VERIFYING = "verifying"
    const val STATE_CLEANING = "cleaning"
    const val STATE_PUBLISHED = "published"
    const val STATE_UNVERIFIED = "unverified"
    const val STATE_FAILED = "failed"

    /** أدنى مهلة قبل الموعد: نفس حد الخادم (30 ثانية) حتى لا يُرفض الطلب. */
    const val MIN_LEAD_MS = 30_000L

    private val zone: ZoneId = ZoneId.of(TIMEZONE)

    private val fullFormat =
        DateTimeFormatter.ofPattern("EEE, d MMM yyyy · h:mm a", Locale.ENGLISH)
    private val shortFormat =
        DateTimeFormatter.ofPattern("d MMM · h:mm a", Locale.ENGLISH)
    private val dateFormat =
        DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
    // الوقت يظهر بنظام 12 ساعة مع AM/PM: 7:00 PM و 7:00 AM.
    private val timeFormat =
        DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    fun at(date: LocalDate, hour: Int, minute: Int): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), zone)
            .toInstant()
            .toEpochMilli()

    /** موعد صالح للإرسال للخادم: مستقبل بمهلة 30 ثانية على الأقل. */
    fun isValidFuture(at: Long, now: Long = System.currentTimeMillis()): Boolean =
        at > now + MIN_LEAD_MS

    fun dateOf(epochMillis: Long): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

    fun timeOf(epochMillis: Long): LocalTime =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalTime()

    /**
     * الموعد التالي بعد [lastAt]: اليوم التالي مباشرةً الساعة 19:00 بتوقيت
     * الجزائر (ريل كل يوم). لو كان الموعد المحسوب في الماضي (التطبيق ما فتح
     * من مدة) نتقدّم بخطوات يومية حتى موعد مستقبلي.
     */
    fun nextAfter(lastAt: Long, now: Long = System.currentTimeMillis()): Long {
        var date = dateOf(lastAt).plusDays(DAYS_BETWEEN.toLong())
        var candidate = at(date, PUBLISH_HOUR, PUBLISH_MINUTE)
        while (candidate <= now) {
            date = date.plusDays(DAYS_BETWEEN.toLong())
            candidate = at(date, PUBLISH_HOUR, PUBLISH_MINUTE)
        }
        return candidate
    }

    fun formatFull(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(zone).format(fullFormat)

    fun formatShort(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(zone).format(shortFormat)

    fun formatDate(date: LocalDate): String = date.format(dateFormat)

    /** "7:00 PM" لساعة 24 داخلية (19, 0) مثلًا. */
    fun formatTime(hour24: Int, minute: Int): String =
        LocalTime.of(hour24.coerceIn(0, 23), minute.coerceIn(0, 59)).format(timeFormat)

    /**
     * عدّاد تنازلي مختصر لموعد النشر: أكبر وحدتين فقط حتى يبقى مقروءاً داخل
     * خانة صغيرة — "1y 2mo"، "3mo 5d"، "2w 4d"، "5d 3h"، ثم "5:12:33"
     * للساعات والدقائق والثواني.
     */
    fun formatCountdown(remainingMs: Long): String {
        val seconds = remainingMs.coerceAtLeast(0L) / 1_000L
        if (seconds <= 0L) return "0s"

        val minute = 60L
        val hour = 60L * minute
        val day = 24L * hour
        val month = 30L * day
        val year = 365L * day

        val years = seconds / year
        val months = (seconds % year) / month
        if (years > 0L) return if (months > 0L) "${years}y ${months}mo" else "${years}y"

        val totalMonths = seconds / month
        if (totalMonths > 0L) {
            val days = (seconds % month) / day
            return if (days > 0L) "${totalMonths}mo ${days}d" else "${totalMonths}mo"
        }

        val days = seconds / day
        if (days > 0L) {
            val weeks = days / 7L
            val rest = days % 7L
            if (weeks > 0L) return if (rest > 0L) "${weeks}w ${rest}d" else "${weeks}w"
            val hours = (seconds % day) / hour
            return if (hours > 0L) "${days}d ${hours}h" else "${days}d"
        }

        val hours = seconds / hour
        val minutes = (seconds % hour) / minute
        val secs = seconds % minute
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, secs)
        }
    }
}

/**
 * يحوّل عناصر مشاركة واحدة إلى عناصر مواعيدها محددة بالترتيب:
 * أول ريل يأخذ الموعد المختار، وكل ريل بعده يأخذ الموعد التالي تلقائياً.
 * الملفات المحلية (بلا رابط) تبقى بلا موعد لأن Cloudflare لا يستطيع نشرها.
 */
object SchedulePlanner {

    fun assign(
        items: List<SavedItem>,
        firstAt: Long,
        now: Long = System.currentTimeMillis(),
    ): List<SavedItem> {
        var last: Long? = null

        return items.map { item ->
            if (!SchedulePolicy.canSchedule(item)) {
                item
            } else {
                val at = last?.let { ScheduleSlots.nextAfter(it, now) } ?: firstAt
                last = at
                item.copy(schedule = PublishSchedule(at = at))
            }
        }
    }

    /**
     * تاريخ البداية للاختيار اليدوي: اليوم إذا كان الوقت المختار ما زال
     * مستقبلاً، وإلا غداً.
     */
    fun defaultManualDate(
        hour: Int,
        minute: Int,
        now: Long = System.currentTimeMillis(),
    ): LocalDate {
        val today = ScheduleSlots.dateOf(now)
        return if (ScheduleSlots.isValidFuture(ScheduleSlots.at(today, hour, minute), now)) {
            today
        } else {
            today.plusDays(1)
        }
    }
}

/**
 * روابط الريلز القابلة للأرشفة والجدولة. نستخدم نفس القواعد هنا وفي الـWorker
 * حتى ما نطلب أرشفة بروفايل إنستغرام أو رابط صوت.
 */
object SchedulePolicy {

    // نفس قواعد الـWorker: ريل/ريلز/TV فقط، وكود من 5 إلى 40 خانة.
    // بوستات /p/ والبروفايلات والأصوات تُرفض من واجهة المشاركة قبل هنا.
    private val instagramPost =
        Regex("""^/(?:reel|reels|tv)/([A-Za-z0-9_-]{5,40})""")

    // نفس المضيفات المقبولة في `_instagram_code` و`_tiktok_link` بالـWorker،
    // فلا يُحفظ رابط يقبله التطبيق ثم يرفضه الخادم.
    private val instagramHosts = setOf(
        "instagram.com",
        "www.instagram.com",
        "m.instagram.com",
        "instagr.am",
        "www.instagr.am",
    )
    private val tiktokHosts = setOf(
        "tiktok.com",
        "www.tiktok.com",
        "m.tiktok.com",
        "vt.tiktok.com",
        "vm.tiktok.com",
    )

    fun canSchedule(item: SavedItem): Boolean = canScheduleUrl(item.url)

    fun canScheduleUrl(link: String?): Boolean {
        if (link.isNullOrBlank()) return false

        val uri = runCatching { URI(link) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        val path = uri.path.orEmpty()

        if (host in instagramHosts) {
            val code = instagramPost.find(path)?.groupValues?.getOrNull(1) ?: return false
            return !code.equals("audio", ignoreCase = true)
        }

        if (host in tiktokHosts) {
            if (host.startsWith("vm.") || host.startsWith("vt.")) return true
            if (path.startsWith("/t/")) return true
            if (path.contains("/video/")) return true
            return Regex("""^/v/\d{6,30}""").containsMatchIn(path)
        }

        return false
    }
}

/**
 * يدمج حالتين لنفس الريل بدون فقدان معلومات التنظيف الحية. لقطة الخادم أغنى
 * أثناء النشر/التنظيف؛ Firebase قد يصل متأخراً لكنه يبقى مصدراً رسمياً للحالة.
 *
 * دالة واحدة يستخدمها المستودع والبث الحيّ معاً، حتى لا تختلف النتيجة بين
 * القائمة المخزّنة والقائمة المعروضة.
 */
/** تقدّم حالة النشر: لا نسمح لنسخة أقدم أن تُرجع الخانة إلى حالة سابقة. */
private fun scheduleRank(state: String): Int = when (state) {
    ScheduleSlots.STATE_CREATING -> 1
    ScheduleSlots.STATE_PREPARING -> 2
    ScheduleSlots.STATE_PREPARED -> 3
    ScheduleSlots.STATE_PUBLISHING -> 4
    ScheduleSlots.STATE_VERIFYING -> 5
    ScheduleSlots.STATE_FAILED -> 5
    ScheduleSlots.STATE_UNVERIFIED -> 5
    ScheduleSlots.STATE_CLEANING -> 6
    ScheduleSlots.STATE_PUBLISHED -> 7
    else -> 0
}

/** آخر لحظة تقدّم في السجل: الأحدث يعني نسخة أحدث من الخادم. */
private fun scheduleStamp(schedule: PublishSchedule): Long =
    maxOf(schedule.stageAt, schedule.cleanupAt, schedule.publishedAt)

private fun isRich(schedule: PublishSchedule): Boolean =
    schedule.stageAt > 0L || schedule.cleanupAt > 0L || schedule.cleanupActive ||
        schedule.cleanupR2Deleted || !schedule.cleanupRecordsPresent ||
        !schedule.cleanupError.isNullOrBlank()

fun mergeSchedules(incoming: PublishSchedule?, existing: PublishSchedule?): PublishSchedule? {
    if (existing == null) return incoming
    if (incoming == null) return existing
    // نسخة الخادم الدورية قد تصل متأخرة عن البث الحيّ من Firebase؛ لا نسمح
    // لها بإرجاع الحالة (مثلاً من publishing إلى scheduled) أو مسح العدّاد.
    val incomingStamp = scheduleStamp(incoming)
    val existingStamp = scheduleStamp(existing)
    val preferIncoming = when {
        incomingStamp != existingStamp -> incomingStamp > existingStamp
        incoming.state != existing.state -> {
            val incomingRank = scheduleRank(incoming.state)
            val existingRank = scheduleRank(existing.state)
            incomingRank > existingRank ||
                (incomingRank == existingRank && (isRich(incoming) || !isRich(existing)))
        }
        else -> isRich(incoming) || !isRich(existing)
    }
    val base = if (preferIncoming) incoming else existing
    val other = if (preferIncoming) existing else incoming
    // كل الحقول الحيّة تأتي من النسخة الأحدث كما هي. لا نعيد خطأً قديماً ولا
    // حاوية أو دليل نشر مسحها الخادم عند إعادة الجدولة؛ نملأ فقط ما هو غائب
    // تماماً في النسخة الأحدث.
    return base.copy(
        at = if (base.at > 0L) base.at else other.at,
        timezone = base.timezone.ifBlank { other.timezone },
    )
}
