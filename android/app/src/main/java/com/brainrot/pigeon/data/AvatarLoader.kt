package com.brainrot.pigeon.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * تحميل صورة البروفايل بدون مكتبات صور إضافية.
 * المفتاح هو مسار الصورة فقط، لأن روابط إنستغرام تُوقَّع من جديد مع كل طلب
 * (?oh=...&oe=...)، والمقارنة بالرابط الكامل كانت تسبب أنيميشن وهمي.
 */
class AvatarLoader(
    private val client: OkHttpClient,
    cacheSize: Int = 12,
    // سقف بالبايت بدل عدد الصور: أغلفة الشبكة تُفكّ RGB_565 بحجم مصغّر،
    // والسقف بالعدد كان يسمح بعشرات الصور الثقيلة فترتفع الذاكرة.
    maxBytes: Int = 0,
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
        } catch (error: Throwable) {
            mine.complete(null)
            return null
        } finally {
            inflight.remove(key, mine)
        }
    }

    private fun download(url: String, key: String, targetSize: Int): ImageBitmap? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Referrer-Policy", "no-referrer")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val bytes = response.body?.bytes() ?: throw IOException("empty body")
            val bitmap = decode(bytes, targetSize) ?: throw IOException("decode failed")
            bitmap.asImageBitmap().also { cache.put(key, it) }
        }
    }.getOrNull()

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
}
