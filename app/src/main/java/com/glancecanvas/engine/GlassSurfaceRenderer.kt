package com.glancecanvas.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import kotlin.math.roundToInt

/**
 * Generates Binder-safe `ARGB_8888` rounded frosted-glass backdrop bitmaps for Jetpack Glance
 * `RemoteViews` surfaces.
 *
 * Rendering translucent surfaces via an `ARGB_8888` Canvas bitmap inside `ImageProvider` ensures:
 * - True per-pixel alpha compositing over the home-screen wallpaper across all Android launchers.
 * - Anti-aliased rounded corners with transparent exterior (no opaque rectangular bleed).
 * - Optional Apple-style frosted glass specular top sheen and crisp `1dp` inner rim stroke.
 */
object GlassSurfaceRenderer {

    private const val MAX_EDGE_PX = 256
    private const val DEFAULT_RIM_LIGHT_ARGB = 0x66FFFFFF
    private const val DEFAULT_RIM_DARK_ARGB = 0x33FFFFFF
    private const val DEFAULT_GLASS_FILL_LIGHT_ARGB = 0xA8F4F8FA.toInt()
    private const val DEFAULT_GLASS_FILL_DARK_ARGB = 0x9612171E.toInt()

    private val bitmapCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        4 * 1024 // 4 MB budget in KB
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * Determines whether a container (`Surface`, `Box`, `Column`, `Row`) should render using
     * the Canvas-backed translucent/glass bitmap layer instead of a flat Glance `.background(...)`.
     *
     * - Opaque M3 tokens and 6-digit `#RRGGBB` colors return `false` unless `glass == true`
     *   or an explicit `borderColor` is provided.
     * - Translucent `#AARRGGBB` colors automatically enable glass rendering unless `glass == false`.
     */
    fun shouldUseGlassBackdrop(
        backgroundColor: String?,
        glass: Boolean?,
        borderColor: String?
    ): Boolean {
        if (glass == true) return true
        if (!borderColor.isNullOrBlank()) return true
        if (glass == false) return ColorParser.isTranslucent(backgroundColor)
        return ColorParser.isTranslucent(backgroundColor)
    }

    /**
     * Whether the specular sheen + default frosted rim should be drawn on the backdrop.
     * Passing `glass: false` on a translucent `#AARRGGBB` surface keeps true alpha translucency
     * and rounded corners while omitting the frosted sheen and default rim.
     */
    fun shouldDrawGlassSheen(
        backgroundColor: String?,
        glass: Boolean?
    ): Boolean {
        if (glass == true) return true
        if (glass == false) return false
        return ColorParser.isTranslucent(backgroundColor)
    }

    /**
     * Resolves the fill ARGB color for a glass/translucent surface in the given theme mode.
     * If `glass == true` is used with an M3 token (no hex), falls back to a tasteful frosted tint.
     */
    fun resolveFillArgb(
        backgroundColor: String?,
        isDark: Boolean
    ): Int {
        val parsed = ColorParser.parseColorSpec(backgroundColor)
        if (parsed != null) return parsed.forTheme(isDark)
        return if (isDark) DEFAULT_GLASS_FILL_DARK_ARGB else DEFAULT_GLASS_FILL_LIGHT_ARGB
    }

    /**
     * Renders (or retrieves from LRU cache) a crisp, Binder-safe `ARGB_8888` rounded backdrop
     * bitmap with translucent fill, optional top-to-bottom specular sheen, and inner rim stroke.
     */
    fun getOrRenderBackdrop(
        widthDp: Int,
        heightDp: Int,
        cornerRadiusDp: Int,
        fillArgb: Int,
        isDark: Boolean,
        drawGlassSheen: Boolean,
        borderColorArgb: Int? = null,
        borderWidthDp: Float? = null
    ): Bitmap {
        val safeW = widthDp.coerceIn(40, 420)
        val safeH = heightDp.coerceIn(40, 420)
        val safeRadius = cornerRadiusDp.coerceAtLeast(0)
        val effectiveBorderWidth = (borderWidthDp ?: if (drawGlassSheen || borderColorArgb != null) 1f else 0f)
            .coerceIn(0f, 6f)
        val effectiveBorderArgb = borderColorArgb ?: if (drawGlassSheen) {
            if (isDark) DEFAULT_RIM_DARK_ARGB else DEFAULT_RIM_LIGHT_ARGB
        } else {
            0
        }

        val cacheKey = buildString {
            append(safeW).append('x').append(safeH)
            append("_r").append(safeRadius)
            append("_f").append(fillArgb)
            append("_d").append(if (isDark) 1 else 0)
            append("_g").append(if (drawGlassSheen) 1 else 0)
            append("_bc").append(effectiveBorderArgb)
            append("_bw").append((effectiveBorderWidth * 10f).roundToInt())
        }

        bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        // Preserve exact aspect ratio while capping longest edge at 256px for Binder safety
        val longestDp = maxOf(safeW, safeH).toFloat()
        val scale = (MAX_EDGE_PX.toFloat() / longestDp).coerceAtMost(2f)
        val pxW = (safeW * scale).roundToInt().coerceIn(32, MAX_EDGE_PX)
        val pxH = (safeH * scale).roundToInt().coerceIn(32, MAX_EDGE_PX)
        val radiusPx = (safeRadius * scale).coerceAtMost(minOf(pxW, pxH) / 2f)

        val bitmap = Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val fullRect = RectF(0f, 0f, pxW.toFloat(), pxH.toFloat())

        // 1. Translucent base fill clipped to rounded corners
        if (ColorParser.alphaOf(fillArgb) > 0) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = fillArgb
            }
            canvas.drawRoundRect(fullRect, radiusPx, radiusPx, fillPaint)
        }

        // 2. Subtle top-to-bottom specular highlight sheen (Apple-style frosted glass reflection)
        if (drawGlassSheen) {
            val topSheen = if (isDark) 0x2EFFFFFF else 0x55FFFFFF
            val midSheen = if (isDark) 0x0CFFFFFF else 0x18FFFFFF
            val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    pxH * 0.58f,
                    intArrayOf(topSheen, midSheen, 0x00FFFFFF),
                    floatArrayOf(0f, 0.35f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(fullRect, radiusPx, radiusPx, sheenPaint)
        }

        // 3. Crisp 1dp inner rim stroke along the rounded border
        if (effectiveBorderWidth > 0f && ColorParser.alphaOf(effectiveBorderArgb) > 0) {
            val strokePx = (effectiveBorderWidth * scale).coerceAtLeast(1f)
            val halfStroke = strokePx / 2f
            val borderRect = RectF(
                halfStroke,
                halfStroke,
                pxW - halfStroke,
                pxH - halfStroke
            )
            val innerRadius = (radiusPx - halfStroke).coerceAtLeast(0f)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = effectiveBorderArgb
            }
            canvas.drawRoundRect(borderRect, innerRadius, innerRadius, borderPaint)
        }

        bitmapCache.put(cacheKey, bitmap)
        return bitmap
    }
}
