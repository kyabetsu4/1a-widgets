package com.glancecanvas.engine

import com.glancecanvas.widget.WidgetRenderModel
import java.util.concurrent.ConcurrentHashMap

/**
 * Pre-rendered widget snapshot produced by a tap handler when it has to fall back to a Glance
 * session update (pre-Android 12, HTML widgets, or a failed direct push), so
 * `DynamicCanvasWidget.provideGlance` can render immediately without re-running V8 or hitting
 * DataStore / network on the critical path.
 */
data class FastRenderSnapshot(
    val model: WidgetRenderModel,
    val createdAtMs: Long = System.currentTimeMillis()
)

/** Tap snapshots keyed by the concrete home-screen `appWidgetId`. */
object FastRenderCache {
    private const val MAX_AGE_MS = 15_000L
    private val byAppWidgetId = ConcurrentHashMap<Int, FastRenderSnapshot>()

    fun put(appWidgetId: Int, snapshot: FastRenderSnapshot) {
        byAppWidgetId[appWidgetId] = snapshot
    }

    fun consume(appWidgetId: Int): FastRenderSnapshot? {
        val snap = byAppWidgetId.remove(appWidgetId) ?: return null
        if (System.currentTimeMillis() - snap.createdAtMs > MAX_AGE_MS) {
            return null
        }
        return snap
    }

    fun invalidate(appWidgetId: Int) {
        byAppWidgetId.remove(appWidgetId)
    }

    fun clear() {
        byAppWidgetId.clear()
    }
}
