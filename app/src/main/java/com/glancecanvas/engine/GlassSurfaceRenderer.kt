package com.glancecanvas.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.LruCache
import com.glancecanvas.R

/**
 * Generates ultra-lightweight (`4×16` = 256 B) `ARGB_8888` translucent fill + specular sheen
 * bitmaps for Jetpack Glance `RemoteViews` surfaces.
 *
 * Corner rounding is delegated to Glance's native `.cornerRadius(dp)` outline clipping and
 * Android vector `<shape>` rim drawables (`widget_glass_rim_*.xml`) so corners stay perfectly
 * circular and never stretch or distort across `SizeMode.Responsive` widget sizes.
 */
object GlassSurfaceRenderer {

    private const val STRIP_W = 4
    // Kept tiny: an ImageView's intrinsic size is its bitmap size, which acts as a minimum
    // height for wrap-content glass containers (16px is ~6dp).
    private const val STRIP_H = 16
    private const val DEFAULT_GLASS_FILL_LIGHT_ARGB = 0xA8F4F8FA.toInt()
    private const val DEFAULT_GLASS_FILL_DARK_ARGB = 0x9612171E.toInt()

    private val bitmapCache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        1024 // 1 MB budget in KB (holds ~1000 unique 1KB sheen strips)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * Determines whether a container (`Surface`, `Box`, `Column`, `Row`) should render using
     * the translucent/glass backdrop layer instead of a flat Glance `.background(...)`.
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
     * Whether the specular sheen + vector frosted rim should be drawn on the backdrop.
     * Passing `glass: false` on a translucent `#AARRGGBB` surface keeps true alpha translucency
     * and native rounded corners while omitting the frosted sheen and rim.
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

    private val RIM_RADII_DP = intArrayOf(8, 12, 16, 20, 24, 28, 32)

    /** Nearest available rim radius (dp) for a container corner radius. */
    fun rimRadiusBucket(cornerRadiusDp: Int?): Int {
        val r = (cornerRadiusDp ?: 0).coerceAtLeast(0)
        return RIM_RADII_DP.minByOrNull { kotlin.math.abs(it - r) } ?: 12
    }

    /**
     * Picks the nearest vector `<shape>` rim drawable (`drawable` + `drawable-night`) for
     * crisp, un-stretched `1dp` rounded borders at any widget aspect ratio. Each drawable's
     * stroke is inset by half its width (see the XML) so it stays concentric with the clip.
     */
    fun rimDrawableForRadius(cornerRadiusDp: Int?): Int = when (rimRadiusBucket(cornerRadiusDp)) {
        8 -> R.drawable.widget_glass_rim_8
        12 -> R.drawable.widget_glass_rim_12
        16 -> R.drawable.widget_glass_rim_16
        20 -> R.drawable.widget_glass_rim_20
        24 -> R.drawable.widget_glass_rim_24
        28 -> R.drawable.widget_glass_rim_28
        else -> R.drawable.widget_glass_rim_32
    }

    /**
     * Renders (or retrieves from LRU cache) a `4×16` `ARGB_8888` vertical gradient bitmap
     * containing the translucent base fill plus optional top-to-bottom specular glass sheen.
     * Clipped cleanly by Glance's native `.cornerRadius(dp)` outline with zero corner distortion.
     */
    fun getOrRenderFillSheen(
        fillArgb: Int,
        isDark: Boolean,
        drawGlassSheen: Boolean
    ): Bitmap {
        val cacheKey = "${fillArgb}_${if (isDark) 1 else 0}_${if (drawGlassSheen) 1 else 0}"
        bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        val bitmap = Bitmap.createBitmap(STRIP_W, STRIP_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 1. Translucent base fill
        if (ColorParser.alphaOf(fillArgb) > 0) {
            val fillPaint = Paint().apply {
                style = Paint.Style.FILL
                color = fillArgb
            }
            canvas.drawRect(0f, 0f, STRIP_W.toFloat(), STRIP_H.toFloat(), fillPaint)
        }

        // 2. Subtle top-to-bottom specular highlight sheen
        if (drawGlassSheen) {
            val topSheen = if (isDark) 0x2EFFFFFF else 0x55FFFFFF
            val midSheen = if (isDark) 0x0CFFFFFF else 0x18FFFFFF
            val sheenPaint = Paint().apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    STRIP_H * 0.58f,
                    intArrayOf(topSheen, midSheen, 0x00FFFFFF),
                    floatArrayOf(0f, 0.35f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, STRIP_W.toFloat(), STRIP_H.toFloat(), sheenPaint)
        }

        bitmapCache.put(cacheKey, bitmap)
        return bitmap
    }
}
