package com.glancecanvas.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import com.glancecanvas.schema.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Disk + memory cached, Binder-safe remote image loader shared by Jetpack Glance widgets
 * and in-app Compose previews. Logs diagnostics under Logcat tag `GlanceImageLoader`.
 */
object ImageCache {

    private const val TAG = "GlanceImageLoader"
    private const val CACHE_DIR_NAME = "widget_images"
    private const val RENDER_DIR_NAME = "widget_renders"
    private const val USER_AGENT = "GlanceCanvas/1.0 (Android; Jetpack Glance)"
    internal const val MAX_BITMAP_EDGE_PX = 256

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L).toInt() / 16).coerceAtLeast(4 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * Walks the full evaluated [UiNode] tree recursively (including Surface/Box, Column, Row,
     * and LazyColumn items), collects every unique HTTP(S) image URL with its largest requested
     * dp dimensions, and fetches/decodes all missing images concurrently on [Dispatchers.IO].
     *
     * Returns a map of resolved URL -> downsampled ARGB_8888 [Bitmap] ready for Glance
     * `ImageProvider(bitmap)` or Compose `asImageBitmap()`.
     */
    suspend fun prefetchAll(
        context: Context,
        root: UiNode,
        data: Map<String, String>
    ): Map<String, Bitmap> = prefetchAll(context, listOf(root), data)

    /**
     * Walks all provided [UiNode] trees recursively (e.g. all responsive size buckets),
     * deduplicates every HTTP(S) image URL with its largest requested dp size, and fetches
     * all missing images concurrently on [Dispatchers.IO].
     */
    suspend fun prefetchAll(
        context: Context,
        roots: Collection<UiNode>,
        data: Map<String, String>
    ): Map<String, Bitmap> = withContext(Dispatchers.IO) {
        if (roots.isEmpty()) return@withContext emptyMap()
        val density = runCatching { context.resources.displayMetrics.density }.getOrDefault(2f)
        val urlTargets = linkedMapOf<String, Int>()

        for (root in roots) {
            for (img in collectImageNodes(root)) {
                val resolvedUrl = BindingResolver.resolveTokens(img.url, data).trim()
                if (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://")) {
                    continue
                }
                val targetPx = computeTargetMaxPx(img.width, img.height, density)
                val prev = urlTargets[resolvedUrl]
                if (prev == null || targetPx > prev) {
                    urlTargets[resolvedUrl] = targetPx
                }
            }
        }

        if (urlTargets.isEmpty()) return@withContext emptyMap()

        val startMs = System.currentTimeMillis()
        val resolvedBitmaps = coroutineScope {
            urlTargets.entries.map { (url, targetPx) ->
                async(Dispatchers.IO) {
                    val bmp = loadOrFetch(context, url, targetPx)
                    if (bmp != null) url to bmp else null
                }
            }.awaitAll().filterNotNull().toMap()
        }

        val elapsedMs = System.currentTimeMillis() - startMs
        logD("Prefetched ${resolvedBitmaps.size}/${urlTargets.size} remote images in ${elapsedMs}ms")
        resolvedBitmaps
    }

    /**
     * Synchronous cache-only lookup (memory LRU -> disk) for all remote images across [roots].
     * Never performs network I/O so interactive tap updates stay off the network critical path.
     */
    fun getCachedBitmapsForTrees(
        context: Context,
        roots: Collection<UiNode>,
        data: Map<String, String>
    ): Map<String, Bitmap> {
        if (roots.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, Bitmap>()
        for (root in roots) {
            for (img in collectImageNodes(root)) {
                val resolvedUrl = BindingResolver.resolveTokens(img.url, data).trim()
                if (resolvedUrl.isEmpty() || result.containsKey(resolvedUrl)) continue
                if (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://")) continue
                val bmp = getCachedBitmap(context, resolvedUrl, img.width, img.height)
                if (bmp != null) {
                    result[resolvedUrl] = bmp
                }
            }
        }
        return result
    }

    /**
     * Returns any HTTP(S) image URLs referenced in [roots] that are not yet present in memory/disk cache.
     */
    fun findUncachedImageUrls(
        context: Context,
        roots: Collection<UiNode>,
        data: Map<String, String>
    ): List<String> {
        if (roots.isEmpty()) return emptyList()
        val missing = linkedSetOf<String>()
        for (root in roots) {
            for (img in collectImageNodes(root)) {
                val resolvedUrl = BindingResolver.resolveTokens(img.url, data).trim()
                if (!resolvedUrl.startsWith("http://") && !resolvedUrl.startsWith("https://")) continue
                if (getCachedBitmap(context, resolvedUrl, img.width, img.height) == null) {
                    missing.add(resolvedUrl)
                }
            }
        }
        return missing.toList()
    }

    /**
     * Synchronous lookup for Glance composition or instant Compose preview rendering.
     * Checks in-memory LRU cache first, then disk cache. Never performs network I/O.
     */
    fun getCachedBitmap(
        context: Context,
        url: String,
        widthDp: Int = 0,
        heightDp: Int = 0
    ): Bitmap? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val hash = hashUrl(trimmed)

        val density = runCatching { context.resources.displayMetrics.density }.getOrDefault(2f)
        val targetPx = if (widthDp > 0 || heightDp > 0) {
            computeTargetMaxPx(widthDp.coerceAtLeast(8), heightDp.coerceAtLeast(8), density)
        } else {
            MAX_BITMAP_EDGE_PX
        }

        val sizedKey = memKey(hash, targetPx)
        memoryCache.get(sizedKey)?.takeIf { !it.isRecycled }?.let { return it }
        if (widthDp <= 0 && heightDp <= 0) {
            memoryCache.get(hash)?.takeIf { !it.isRecycled }?.let { return it }
        }

        val file = cacheFile(context, hash)
        if (!file.exists() || file.length() <= 0L) return null

        val decoded = decodeFileAndDownscale(file, targetPx)
        if (decoded != null) {
            memoryCache.put(sizedKey, decoded)
            memoryCache.put(hash, decoded)
        } else {
            logW("Failed to decode cached disk image for $trimmed; removing corrupt file")
            runCatching { file.delete() }
        }
        return decoded
    }

    fun saveRenderedWidgetBitmap(context: Context, widgetId: String, bitmap: Bitmap) {
        val key = "render_$widgetId"
        memoryCache.put(key, bitmap)
        runCatching {
            val file = renderFile(context, widgetId)
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
        }
    }

    fun getRenderedWidgetBitmap(context: Context, widgetId: String): Bitmap? {
        val key = "render_$widgetId"
        memoryCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        val file = renderFile(context, widgetId)
        if (!file.exists()) return null

        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()

        if (decoded != null) {
            memoryCache.put(key, decoded)
        }
        return decoded
    }

    fun deleteRenderedWidgetBitmap(context: Context, widgetId: String) {
        memoryCache.remove("render_$widgetId")
        runCatching { renderFile(context, widgetId).delete() }
    }

    /**
     * Recursively collects every [UiNode.ImageNode] in the tree, including containers
     * (`Column`, `Row`, `Box`/`Surface`, and `LazyColumn` items).
     */
    internal fun collectImageNodes(node: UiNode): List<UiNode.ImageNode> {
        return when (node) {
            is UiNode.ImageNode -> listOf(node)
            is UiNode.ColumnNode -> node.children.flatMap { collectImageNodes(it) }
            is UiNode.RowNode -> node.children.flatMap { collectImageNodes(it) }
            is UiNode.BoxNode -> node.children.flatMap { collectImageNodes(it) }
            is UiNode.LazyColumnNode -> node.children.flatMap { collectImageNodes(it) }
            else -> emptyList()
        }
    }

    internal fun computeTargetMaxPx(widthDp: Int, heightDp: Int, density: Float): Int {
        val maxDp = maxOf(widthDp, heightDp).coerceIn(8, 320)
        val safeDensity = if (density.isFinite() && density > 0f) density else 2f
        return (maxDp * safeDensity).roundToInt().coerceIn(32, MAX_BITMAP_EDGE_PX)
    }

    internal fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, maxEdgePx: Int): Int {
        var inSampleSize = 1
        val longest = maxOf(srcWidth, srcHeight)
        if (longest > maxEdgePx && maxEdgePx > 0) {
            while ((longest / (inSampleSize * 2)) >= maxEdgePx) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    internal fun computeScaledDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxEdgePx: Int
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxEdgePx <= 0) {
            return srcWidth.coerceAtLeast(1) to srcHeight.coerceAtLeast(1)
        }
        val longest = maxOf(srcWidth, srcHeight)
        if (longest <= maxEdgePx) {
            return srcWidth to srcHeight
        }
        val scale = maxEdgePx.toFloat() / longest.toFloat()
        val dstW = (srcWidth * scale).roundToInt().coerceAtLeast(1)
        val dstH = (srcHeight * scale).roundToInt().coerceAtLeast(1)
        return dstW to dstH
    }

    private fun loadOrFetch(context: Context, url: String, targetMaxPx: Int): Bitmap? {
        val hash = hashUrl(url)
        val sizedKey = memKey(hash, targetMaxPx)

        // 1. In-memory LRU hit
        memoryCache.get(sizedKey)?.takeIf { !it.isRecycled }?.let {
            return it
        }

        // 2. Disk cache hit
        val file = cacheFile(context, hash)
        if (file.exists() && file.length() > 0L) {
            val fromDisk = decodeFileAndDownscale(file, targetMaxPx)
            if (fromDisk != null) {
                memoryCache.put(sizedKey, fromDisk)
                memoryCache.put(hash, fromDisk)
                return fromDisk
            }
            logW("Corrupt disk cache for $url; deleting and re-fetching")
            runCatching { file.delete() }
        }

        // 3. Cache miss -> network fetch via OkHttp
        logD("Cache miss for $url (target=${targetMaxPx}px); fetching over network")
        val bytes = downloadBytes(url) ?: return null

        // Decode once at disk cap (<= 256px, ARGB_8888) for lossless PNG caching
        val diskBitmap = decodeBytesAndDownscale(bytes, MAX_BITMAP_EDGE_PX)
        if (diskBitmap == null) {
            logE("Bitmap decode failed for $url (${bytes.size} bytes)")
            return null
        }

        writeBitmapAtomically(file, diskBitmap)

        val finalBitmap = if (maxOf(diskBitmap.width, diskBitmap.height) > targetMaxPx) {
            val (dstW, dstH) = computeScaledDimensions(diskBitmap.width, diskBitmap.height, targetMaxPx)
            Bitmap.createScaledBitmap(diskBitmap, dstW, dstH, true).also { scaled ->
                if (scaled !== diskBitmap) {
                    diskBitmap.recycle()
                }
            }
        } else {
            diskBitmap
        }

        memoryCache.put(sizedKey, finalBitmap)
        memoryCache.put(hash, finalBitmap)
        logD("Cached $url (${finalBitmap.width}x${finalBitmap.height}px, ${finalBitmap.byteCount / 1024}KB)")
        return finalBitmap
    }

    private fun downloadBytes(url: String): ByteArray? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/*,*/*;q=0.8")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    logW("HTTP ${response.code} (${response.message}) fetching $url")
                    return null
                }
                val body = response.body?.bytes()
                if (body == null || body.isEmpty()) {
                    logW("Empty HTTP body fetching $url (HTTP ${response.code})")
                    return null
                }
                body
            }
        } catch (e: Exception) {
            logE("Network error fetching $url: ${e.javaClass.simpleName}: ${e.message}", e)
            null
        }
    }

    private fun decodeBytesAndDownscale(bytes: ByteArray, maxEdgePx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
            finalizeBitmap(decoded, maxEdgePx)
        }.onFailure { e ->
            logE("Exception decoding image bytes: ${e.message}", e)
        }.getOrNull()
    }

    private fun decodeFileAndDownscale(file: File, maxEdgePx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            finalizeBitmap(decoded, maxEdgePx)
        }.onFailure { e ->
            logE("Exception decoding cached file ${file.name}: ${e.message}", e)
        }.getOrNull()
    }

    private fun finalizeBitmap(decoded: Bitmap, maxEdgePx: Int): Bitmap {
        val argb = if (decoded.config != Bitmap.Config.ARGB_8888) {
            decoded.copy(Bitmap.Config.ARGB_8888, false).also { copied ->
                if (copied !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val longest = maxOf(argb.width, argb.height)
        return if (longest > maxEdgePx) {
            val (dstW, dstH) = computeScaledDimensions(argb.width, argb.height, maxEdgePx)
            Bitmap.createScaledBitmap(argb, dstW, dstH, true).also { scaled ->
                if (scaled !== argb) argb.recycle()
            }
        } else {
            argb
        }
    }

    private fun writeBitmapAtomically(targetFile: File, bitmap: Bitmap) {
        runCatching {
            val dir = targetFile.parentFile
            if (dir != null && !dir.exists()) {
                dir.mkdirs()
            }
            val tmpFile = File(dir, "${targetFile.name}.${Thread.currentThread().id}.tmp")
            FileOutputStream(tmpFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        }.onFailure { e ->
            logW("Failed to write disk cache ${targetFile.name}: ${e.message}")
        }
    }

    private fun memKey(hash: String, targetMaxPx: Int): String = "${hash}_${targetMaxPx}"

    private fun cacheFile(context: Context, hash: String): File {
        val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)
        return File(dir, "$hash.png")
    }

    private fun renderFile(context: Context, widgetId: String): File {
        val dir = File(context.applicationContext.cacheDir, RENDER_DIR_NAME)
        val safeName = hashUrl(widgetId)
        return File(dir, "$safeName.png")
    }

    internal fun hashUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun logD(msg: String) {
        runCatching { Log.d(TAG, msg) }
    }

    private fun logW(msg: String) {
        runCatching { Log.w(TAG, msg) }
    }

    private fun logE(msg: String, tr: Throwable? = null) {
        runCatching {
            if (tr != null) Log.e(TAG, msg, tr) else Log.e(TAG, msg)
        }
    }
}
