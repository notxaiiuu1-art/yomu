package app.yomu.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.yomu.Yomu
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Minimal image pipeline: download through the source's own client (so referer, cookies and
 * Cloudflare clearance apply), cache on disk, decode down-sampled to the size shown.
 */
object Images {

    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private val coverLimit = Semaphore(6)
    private val pageLimit = Semaphore(4)

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private val coverDir by lazy { File(Yomu.app.cacheDir, "covers").apply { mkdirs() } }
    /**
     * "pages2": the old cache named files only by chapter link + page number, so comics whose
     * chapters share a link (e.g. "chapter-1") could show each other's pages. It is deleted.
     */
    val pageDir by lazy {
        File(Yomu.app.cacheDir, "pages").takeIf { it.exists() }?.let { old -> runCatching { old.deleteRecursively() } }
        File(Yomu.app.cacheDir, "pages2").apply { mkdirs() }
    }

    /**
     * Cache name for a page. Besides the chapter and page number it includes the page's own
     * address, which is different for every image, so two comics can never share a file.
     * (page.url is used first because imageUrl may only be filled in later.)
     */
    private fun pageKey(source: HttpSource, chapterUrl: String, page: Page): String =
        md5("${source.id}|$chapterUrl|${page.index}|${page.url.ifEmpty { page.imageUrl.orEmpty() }}")

    suspend fun cover(url: String, source: Source?, targetWidth: Int): Bitmap? {
        val key = "c|$url|$targetWidth"
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            coverLimit.withPermit {
                val file = File(coverDir, md5(url))
                if (!file.exists() || file.length() == 0L) {
                    val http = source as? HttpSource
                    val client = http?.client ?: Yomu.network.client
                    val request = if (http != null) GET(url, http.headers) else GET(url)
                    client.newCall(request).awaitSuccess().use { response ->
                        val tmp = File(coverDir, file.name + ".tmp")
                        tmp.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                        tmp.renameTo(file)
                    }
                }
                decode(file, targetWidth, 4096)?.also { memory.put(key, it) }
            }
        }
    }

    /** Makes sure the image for [page] is on disk and returns the file. */
    suspend fun pageFile(source: HttpSource, chapterUrl: String, page: Page): File = withContext(Dispatchers.IO) {
        // Downloaded chapters are read straight from their folder.
        if (page.url.startsWith(Downloads.LOCAL_PREFIX)) return@withContext File(page.url.removePrefix(Downloads.LOCAL_PREFIX))
        val file = File(pageDir, pageKey(source, chapterUrl, page))
        if (file.exists() && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis()) // recently used = kept longest
            return@withContext file
        }
        pageLimit.withPermit {
            if (file.exists() && file.length() > 0) return@withPermit
            if (page.imageUrl.isNullOrEmpty()) page.imageUrl = source.getImageUrl(page)
            source.getImage(page).use { response ->
                // Own temp file per download, so two downloads of the same page can't mix.
                val tmp = File.createTempFile(file.name, ".tmp", pageDir)
                try {
                    tmp.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                    tmp.renameTo(file)
                } finally {
                    if (tmp.exists()) tmp.delete() // only left over if the download failed
                }
            }
        }
        file
    }

    suspend fun pageBitmap(file: File, targetWidth: Int): Bitmap? {
        val key = "p|${file.name}|$targetWidth"
        memory.get(key)?.let { return it }
        return withContext(Dispatchers.Default) {
            decode(file, targetWidth, 12_000)?.also { memory.put(key, it) }
        }
    }

    /**
     * Decodes [file] so it is about [targetWidth] wide and never taller than [maxHeight]
     * (very long webtoon strips would otherwise exceed what the GPU can draw).
     */
    private fun decode(file: File, targetWidth: Int, maxHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
        val scale = targetWidth.toFloat() / (bounds.outWidth / sample)
        while ((bounds.outHeight / sample) * minOf(scale, 1f) > maxHeight * 1.5f) sample *= 2

        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null

        // Fine-scale to the exact width, capped by the height limit.
        val ratio = minOf(targetWidth.toFloat() / decoded.width, maxHeight.toFloat() / decoded.height, 1f)
        if (ratio >= 0.99f) return decoded
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * ratio).toInt().coerceAtLeast(1),
            (decoded.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /**
     * The cover's most striking colour (saturated, not too dark or light), or null for grey
     * covers. Toned so white or black text stays readable on it.
     */
    fun accentColor(bitmap: Bitmap): Int? {
        val small = Bitmap.createScaledBitmap(bitmap, 24, 36, true)
        val hsv = FloatArray(3)
        var weight = 0.0
        var sx = 0.0
        var sy = 0.0
        var sat = 0.0
        var value = 0.0
        for (y in 0 until small.height) for (x in 0 until small.width) {
            android.graphics.Color.colorToHSV(small.getPixel(x, y), hsv)
            if (hsv[2] < 0.2f || hsv[1] < 0.25f) continue
            val w = (hsv[1] * hsv[2]).toDouble().let { it * it }
            // Hue is an angle: average it as a direction.
            val rad = Math.toRadians(hsv[0].toDouble())
            sx += kotlin.math.cos(rad) * w
            sy += kotlin.math.sin(rad) * w
            sat += hsv[1] * w
            value += hsv[2] * w
            weight += w
        }
        if (small !== bitmap) small.recycle()
        if (weight < 1.0) return null
        val hue = ((Math.toDegrees(kotlin.math.atan2(sy, sx)) + 360) % 360).toFloat()
        val s = (sat / weight).toFloat().coerceIn(0.45f, 0.85f)
        val v = (value / weight).toFloat().coerceIn(0.45f, 0.8f)
        return android.graphics.Color.HSVToColor(floatArrayOf(hue, s, v))
    }

    fun clearPageCache() {
        pageDir.listFiles()?.forEach { it.delete() }
    }

    fun pageCacheBytes(): Long = pageDir.listFiles()?.sumOf { it.length() } ?: 0L

    /**
     * Keeps the caches under their limits by deleting the least recently used files.
     * Page cache: the limit from the settings; covers: 150 MB.
     */
    fun trimCaches() {
        trim(pageDir, Yomu.prefs.pageCacheMb.get().toLong() * 1024 * 1024)
        trim(coverDir, 150L * 1024 * 1024)
    }

    private fun trim(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }
}
