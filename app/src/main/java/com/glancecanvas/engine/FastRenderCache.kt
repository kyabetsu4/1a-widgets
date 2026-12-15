package com.glancecanvas.engine

import android.graphics.Bitmap
import androidx.glance.GlanceId
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint
import java.util.concurrent.ConcurrentHashMap

/**
 * Pre-rendered widget snapshot produced during an interactive tap (`ActionCallback.onAction`)
 * so `DynamicCanvasWidget.provideGlance` can render immediately without re-running V8 or
 * hitting DataStore / network on the critical path.
 */
data class FastRenderSnapshot(
    val widgetId: String,
    val blueprint: WidgetBlueprint,
    val jsTrees: Map<String, UiNode>,
    val resolvedData: Map<String, String>,
    val preloadedImages: Map<String, Bitmap>,
    val createdAtMs: Long = System.currentTimeMillis()
)

object FastRenderCache {
    private const val MAX_AGE_MS = 15_000L
    private val byGlanceId = ConcurrentHashMap<String, FastRenderSnapshot>()

    fun put(glanceId: GlanceId, snapshot: FastRenderSnapshot) {
        byGlanceId[glanceId.toString()] = snapshot
    }

    fun consume(glanceId: GlanceId): FastRenderSnapshot? {
        val snap = byGlanceId.remove(glanceId.toString()) ?: return null
        if (System.currentTimeMillis() - snap.createdAtMs > MAX_AGE_MS) {
            return null
        }
        return snap
    }

    fun clear() {
        byGlanceId.clear()
    }
}
