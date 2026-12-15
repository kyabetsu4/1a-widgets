package com.glancecanvas.engine

import android.content.Context
import android.content.res.Resources
import android.os.Build
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The launcher's native widget corner radii, in dp.
 *
 * - [outerDp] = `android.R.dimen.system_app_widget_background_radius` (the widget's own corners).
 * - [innerDp] = `android.R.dimen.system_app_widget_inner_radius` (cards nested inside the default
 *   system padding).
 *
 * Nested shapes are concentric when `r_inner = max(0, r_outer - padding)` (see [concentric]).
 */
data class WidgetRadii(val outerDp: Int, val innerDp: Int) {

    /** `max(0, outer - paddingDp)`: the radius a card needs to sit concentrically inside this widget. */
    fun concentric(paddingDp: Int): Int = concentricRadius(outerDp, paddingDp)

    companion object {
        const val FALLBACK_OUTER_DP = 24
        const val FALLBACK_INNER_DP = 16

        fun concentricRadius(outerDp: Int, paddingDp: Int): Int = max(0, outerDp - paddingDp)

        /** Pure conversion used by [resolve]; `null` px means the system dimension is unavailable. */
        fun fromPx(outerPx: Float?, innerPx: Float?, density: Float): WidgetRadii {
            val d = if (density > 0f) density else 1f
            val outer = outerPx?.let { (it / d).roundToInt() }?.takeIf { it > 0 } ?: FALLBACK_OUTER_DP
            val inner = innerPx?.let { (it / d).roundToInt() }?.takeIf { it > 0 }
                ?: max(0, minOf(FALLBACK_INNER_DP, outer))
            return WidgetRadii(outer, inner)
        }

        /** Resolves the radii on API 31+; falls back to 24dp / 16dp below that. */
        fun resolve(context: Context): WidgetRadii {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return WidgetRadii(FALLBACK_OUTER_DP, FALLBACK_INNER_DP)
            }
            val res = context.resources
            val outerPx = dimenOrNull(res, android.R.dimen.system_app_widget_background_radius)
            val innerPx = dimenOrNull(res, android.R.dimen.system_app_widget_inner_radius)
            return fromPx(outerPx, innerPx, res.displayMetrics.density)
        }

        private fun dimenOrNull(res: Resources, id: Int): Float? =
            try {
                res.getDimension(id)
            } catch (_: Resources.NotFoundException) {
                null
            }
    }
}
