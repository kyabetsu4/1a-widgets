package com.glancecanvas.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.glancecanvas.schema.UiNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object ImageCache {

    private const val CACHE_DIR_NAME = "widget_images"
    private const val RENDER_DIR_NAME = "widget_renders"

    private val memoryCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        ((Runtime.getRuntime().maxMemory() / 1024L).toInt() / 16).coerceAtLeast(4 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    @Volatile
    private var sharedLoader: ImageLoader? = null

    private fun imageLoader(context: Context): ImageLoader {
        return sharedLoader ?: synchronized(this) {
            sharedLoader ?: ImageLoader.Builder(context.applicationContext)
                .allowHardware(false)
                .build()
                .also { sharedLoader = it }
        }
    }

    /**
     * Walks the blueprint tree for all ImageNode entries, resolves {{key}} templates in their URLs,
     * and fetches/caches software Bitmaps to memory + disk so Glance composition never blocks.
     */
    suspend fun prefetchAll(
        context: Context,
        root: UiNode,
        data: Map<String, String>
    ) = withContext(Dispatchers.IO) {
        val urls = collectImageNodes(root)
            .map { BindingResolver.resolveTokens(it.url, data).trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()

        if (urls.isEmpty()) return@withContext

        val loader = imageLoader(context)
        for (url in urls) {
            fetchAndCache(context, loader, url)
        }
    }

    /**
     * Synchronous lookup for Glance composition. Checks in-memory LRU cache first, then disk cache.
     */
    fun getCachedBitmap(context: Context, url: String): Bitmap? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val key = hashUrl(trimmed)

        memoryCache.get(key)?.let { return it }

        val file = cacheFile(context, key)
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
        memoryCache.get(key)?.let { return it }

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

    internal fun collectImageNodes(node: UiNode): List<UiNode.ImageNode> {
        return when (node) {
            is UiNode.ImageNode -> listOf(node)
            is UiNode.ColumnNode -> node.children.flatMap { collectImageNodes(it) }
            is UiNode.RowNode -> node.children.flatMap { collectImageNodes(it) }
            is UiNode.BoxNode -> node.children.flatMap { collectImageNodes(it) }
            else -> emptyList()
        }
    }

    private suspend fun fetchAndCache(context: Context, loader: ImageLoader, url: String) {
        runCatching {
            val request = ImageRequest.Builder(context.applicationContext)
                .data(url)
                .allowHardware(false)
                .build()

            val result = loader.execute(request)
            if (result is SuccessResult) {
                val rawBitmap = result.drawable.toBitmap(config = Bitmap.Config.ARGB_8888)
                val softwareBitmap = if (rawBitmap.config == Bitmap.Config.HARDWARE) {
                    rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    rawBitmap
                }

                val key = hashUrl(url)
                memoryCache.put(key, softwareBitmap)

                val file = cacheFile(context, key)
                file.parentFile?.mkdirs()
                FileOutputStream(file).use { out ->
                    softwareBitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
            }
        }
    }

    private fun cacheFile(context: Context, key: String): File {
        val dir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME)
        return File(dir, "$key.png")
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
}
