package com.brainrot.pigeon.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * تحميل صورة البروفايل وأغلفة الشبكة بدون مكتبات صور إضافية.
 * المفتاح هو مسار الصورة فقط، لأن روابط إنستغرام تُوقَّع من جديد مع كل طلب
 * (?oh=...&oe=...)، والمقارنة بالرابط الكامل كانت تسبب أنيميشن وهمي.
 *
 * الصورة تعيش في ثلاث طبقات:
 * 1. الذاكرة [cache]: أول إطار للخانة بلا أي قراءة.
 * 2. القرص [diskDir]: يبقى بعد إغلاق التطبيق، فإعادة الفتح لا تنزّل شيئاً.
 * 3. الشبكة: آخر ملاذ، مرة واحدة لكل صورة.
 */
class AvatarLoader(
    private val client: OkHttpClient,
    cacheSize: Int = 12,
    // سقف بالبايت بدل عدد الصور: أغلفة الشبكة تُفكّ RGB_565 بحجم مصغّر،
    // والسقف بالعدد كان يسمح بعشرات الصور الثقيلة فترتفع الذاكرة.
    maxBytes: Int = 0,
    // مجلد الكاش على القرص يُمرَّر من AppContainer، فلا يحتاج الصنف Context.
    private val diskDir: File? = null,
    // سقف حجم المجلد: عند تجاوزه يُحذف الأقدم استخداماً حتى ثلاثة أرباعه.
    private val diskBudgetBytes: Long = 0L,
) {

    private val cache: LruCache<String, ImageBitmap> = if (maxBytes > 0) {
        object : LruCache<String, ImageBitmap>(maxBytes) {
            // RGB_565 للثمبنيل (بكسلان) و ARGB_8888 للصور الكاملة (أربعة).
            override fun sizeOf(key: String, value: ImageBitmap): Int =
                maxOf(1, value.width * value.height * 2)
        }
    } else {
        LruCache<String, ImageBitmap>(cacheSize)
    }

    // طلب واحد لكل رابط: الخانات المتعددة التي تطلب الصورة نفسها في نفس اللحظة
    // تنتظر التحميل الجاري بدل أن تنزّل وتفكّ نفس الصورة أربع مرات.
    private val inflight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()

    // عدّاد الكتابات: تنظيف المجلد لا يحتاج أن يعمل مع كل صورة.
    private val diskWrites = AtomicInteger()

    // حدّ لعدد الصور التي تُفكّ في اللحظة نفسها. أثناء التمرير تدخل الخانات
    // الشاشة متتابعة، وبلا حدّ تُفكّ عشرات الصور معاً فتتنافس على المعالج
    // وتُسقط الإطارات؛ ثلاث صور تكفي لملء الشاشة بأسرع من العين.
    private val decodeSlots = Semaphore(2)

    fun cacheKey(url: String): String =
        runCatching { Uri.parse(url).path }.getOrNull() ?: url

    private fun keyOf(url: String, targetSize: Int): String =
        if (targetSize > 0) "${cacheKey(url)}@$targetSize" else cacheKey(url)

    /**
     * قراءة فورية من الكاش بلا أي تحميل، تُستخدم لرسم الغلاف في أول إطار
     * عند عودة الخانة إلى الشاشة بعد تمرير بدل إعادة تنزيله من جديد.
     */
    fun peek(url: String?, targetSize: Int = 0): ImageBitmap? {
        if (url.isNullOrBlank()) return null
        return cache.get(keyOf(url, targetSize))
    }

    /**
     * يُبقي في كاش الذاكرة أغلفة الخانات الظاهرة على الشاشة فقط، ويُسقط ما عداها
     * فور خروجها من الشاشة. الملف المحفوظ على القرص لا يُمس، فالخانة التي تعود
     * تُقرأ من القرص بسرعة. الهدف أن تبقى الذاكرة بحجم ما يُرى فقط.
     */
    fun retainOnly(urls: Set<String>, targetSize: Int = 0) {
        val keep = HashSet<String>(urls.size)
        for (url in urls) {
            if (url.isNotBlank()) keep.add(keyOf(url, targetSize))
        }
        for (key in cache.snapshot().keys) {
            if (key !in keep) cache.remove(key)
        }
    }

    /**
     * [targetSize] هو أكبر بعد مطلوب بالبكسل؛ تُفكّ الصورة بحجم مصغّر يناسبه
     * (مثل خانات الشبكة) حتى ما نحمّل صورة كبيرة ونصغّرها كل مرة — أخف على
     * الذاكرة وأسلس عند السحب. القيمة 0 تعني الحجم الكامل.
     */
    suspend fun load(url: String, targetSize: Int = 0): ImageBitmap? {
        if (url.isBlank()) return null

        val key = keyOf(url, targetSize)
        cache.get(key)?.let { return it }

        // المالك الوحيد للطلب هو من ينجح في إدراج المفتاح؛ الباقي ينتظر نتيجته.
        val mine = CompletableDeferred<ImageBitmap?>()
        val running = inflight.putIfAbsent(key, mine)
        if (running != null) return running.await()

        try {
            val loaded = withContext(Dispatchers.IO) { download(url, key, targetSize) }
            mine.complete(loaded)
            return loaded
        } catch (cancel: CancellationException) {
            // الخانة خرجت من الشاشة: نُنهي الطلب بلا نتيجة بدل أن ينتظر
            // المنتظرون إلى الأبد، ثم نُعيد رمي الإلغاء كما يفرضه الـ coroutines.
            mine.complete(null)
            throw cancel
        } catch (error: Throwable) {
            mine.complete(null)
            return null
        } finally {
            inflight.remove(key, mine)
        }
    }

    /** القرص أولاً، ثم الشبكة: الصورة المحفوظة لا تُطلب مرتين على الإطلاق. */
    private suspend fun download(url: String, key: String, targetSize: Int): ImageBitmap? {
        readDisk(key)?.let { bytes ->
            val decoded = decodeSlots.withPermit { decode(bytes, targetSize) }
            if (decoded != null) {
                val image = decoded.asImageBitmap()
                cache.put(key, image)
                return image
            }
            // ملف تالف أو ناقص: نحذفه حتى يُنزَّل من جديد بدل أن يظل يخفق.
            runCatching { diskFile(key)?.delete() }
        }
        return fetch(url, key, targetSize)
    }

    private suspend fun fetch(url: String, key: String, targetSize: Int): ImageBitmap? {
        // التنزيل قابل للإلغاء: لو خرجت الخانة من الشاشة أثناء التنزيل يُلغى
        // طلب الشبكة فوراً بدل أن يكمل في الخلفية بلا فائدة.
        val bytes = downloadBytes(url) ?: return null
        val bitmap = decodeSlots.withPermit { decode(bytes, targetSize) } ?: return null
        writeDisk(key, bytes)
        val image = bitmap.asImageBitmap()
        cache.put(key, image)
        return image
    }

    /** تنزيل بايتات الصورة عبر OkHttp مع إلغاء حقيقي للطلب عند إلغاء المهمة. */
    private suspend fun downloadBytes(url: String): ByteArray? =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder()
                .url(url)
                .header("Referrer-Policy", "no-referrer")
                .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val bytes = try {
                        response.use { result ->
                            if (!result.isSuccessful) throw IOException("HTTP ${result.code}")
                            result.body?.bytes() ?: throw IOException("empty body")
                        }
                    } catch (error: Throwable) {
                        null
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                }
            })
        }

    private fun decode(bytes: ByteArray, targetSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)

        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        if (targetSize > 0) {
            // الثمبنيل لا يحتاج شفافية: نصف الذاكرة يعني نصف عمل جامع القمامة
            // أثناء تمرير الشبكة.
            if (longest > targetSize) {
                val sample = sampleSize(longest, targetSize)
                options.inSampleSize = sample
                val sampled = longest / sample
                // التصغير بمضاعفات الاثنين يترك الصورة أكبر من اللازم (1080 على
                // خانة 360 تُفكّ 540)، فتضيع نصف الكاش على فائض لا يُرى.
                if (sampled > targetSize) {
                    options.inScaled = true
                    options.inDensity = sampled
                    options.inTargetDensity = targetSize
                }
            }
        } else {
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** أكبر inSampleSize يجعل أكبر بعد في الصورة <= [targetSize]. */
    private fun sampleSize(longest: Int, targetSize: Int): Int {
        if (targetSize <= 0 || longest <= 0) return 1
        var sample = 1
        while (longest / (sample * 2) >= targetSize) sample *= 2
        return sample
    }

    // ---- كاش القرص: ملف واحد لكل مفتاح، باسم مشتق من تجزئة المفتاح ----

    private fun diskFile(key: String): File? {
        val dir = diskDir ?: return null
        return File(dir, hash(key))
    }

    private fun hash(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val text = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            text.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return text.toString()
    }

    private fun readDisk(key: String): ByteArray? {
        val file = diskFile(key) ?: return null
        val bytes = runCatching {
            if (file.isFile) file.readBytes() else null
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        // لمس وقت التعديل يجعل الحذف عند الامتلاء يبدأ بالأقدم استخداماً.
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        return bytes
    }

    private fun writeDisk(key: String, bytes: ByteArray) {
        if (diskFile(key) == null || diskBudgetBytes <= 0L) return
        runCatching {
            val file = diskFile(key) ?: return@runCatching
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
        }
        if (diskWrites.incrementAndGet() % 8 == 0) trimDisk()
    }

    /**
     * سقف صارم للمجلد: بدون هذا ينمو كاش القرص مع كل ريل جديد حتى يأكل مساحة
     * الجهاز. عند التجاوز نحذف الأقدم استخداماً حتى ثلاثة أرباع السقف.
     */
    private fun trimDisk() {
        if (diskBudgetBytes <= 0L) return
        runCatching {
            val files = diskDir?.listFiles()?.filter { it.isFile } ?: return@runCatching
            var total = 0L
            for (file in files) total += file.length()
            if (total <= diskBudgetBytes) return@runCatching

            val target = (diskBudgetBytes * 3) / 4
            for (file in files.sortedBy { it.lastModified() }) {
                if (total <= target) break
                val length = file.length()
                if (file.delete()) total -= length
            }
        }
    }

    private companion object {
        val HEX = "0123456789abcdef".toCharArray()
    }
}
