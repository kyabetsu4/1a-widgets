package com.glancecanvas.widget

import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import com.glancecanvas.engine.GlanceInterpreter
import com.glancecanvas.engine.JsWidgetEngine
import com.glancecanvas.engine.LocalTapAppWidgetId
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint

/**
 * Everything needed to draw one home-screen widget instance, independent of who composes it.
 *
 * The same model is rendered by [DynamicCanvasWidget.provideGlance] (system-driven updates:
 * boot, resize, periodic sync) and by [DirectWidgetPush] (interactive taps, composed in-process
 * with `GlanceRemoteViews` and pushed straight to `AppWidgetManager`).
 */
data class WidgetRenderModel(
    val widgetId: String,
    val name: String = widgetId,
    /** Responsive JS trees keyed by size bucket (`compact`, `strip`, `small`, `wide`, `large`). */
    val jsTrees: Map<String, UiNode> = emptyMap(),
    /** Declarative native tree for non-JS blueprints. */
    val root: UiNode? = null,
    val onTap: TapAction? = null,
    val data: Map<String, String> = emptyMap(),
    val images: Map<String, Bitmap> = emptyMap(),
    val isHtml: Boolean = false,
    val htmlBitmap: Bitmap? = null,
    val cornerRadius: Int? = null,
    val errorMessage: String? = null
) {
    /** Whether this model can be drawn without Glance's own session (no HTML/WebView bitmap). */
    val canPushDirectly: Boolean
        get() = errorMessage == null && !isHtml && (jsTrees.isNotEmpty() || root != null)

    companion object {
        fun fromBlueprint(
            widgetId: String,
            blueprint: WidgetBlueprint,
            jsTrees: Map<String, UiNode>,
            data: Map<String, String>,
            images: Map<String, Bitmap>
        ): WidgetRenderModel = WidgetRenderModel(
            widgetId = widgetId,
            name = blueprint.name,
            jsTrees = jsTrees,
            root = blueprint.root,
            onTap = blueprint.onTap,
            data = data,
            images = images,
            isHtml = blueprint.isHtmlWidget,
            cornerRadius = blueprint.cornerRadius
        )
    }
}

/**
 * The single Glance UI tree for a widget instance. Picks the JS tree for the current
 * [LocalSize] bucket and tags every tap action with [appWidgetId] so taps can be routed back
 * to the exact home-screen instance, whichever path composed it.
 */
@Composable
fun DynamicCanvasContent(
    model: WidgetRenderModel,
    appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
) {
    val currentSize = LocalSize.current
    val sizeBucket = JsWidgetEngine.classifySize(
        widthDp = currentSize.width.value.toInt(),
        heightDp = currentSize.height.value.toInt()
    )
    val activeJsTree = model.jsTrees[sizeBucket]
        ?: model.jsTrees["small"]
        ?: model.jsTrees.values.firstOrNull()

    CompositionLocalProvider(LocalTapAppWidgetId provides appWidgetId) {
        GlanceTheme {
            when {
                model.errorMessage != null -> {
                    GlanceInterpreter.ErrorFallbackCard(
                        widgetId = model.widgetId,
                        errorMessage = model.errorMessage
                    )
                }

                activeJsTree != null -> {
                    GlanceInterpreter.RenderRoot(
                        widgetId = model.widgetId,
                        root = activeJsTree,
                        data = model.data,
                        onTap = model.onTap,
                        images = model.images
                    )
                }

                model.isHtml -> {
                    GlanceInterpreter.RenderHtmlBitmap(
                        widgetId = model.widgetId,
                        name = model.name,
                        bitmap = model.htmlBitmap,
                        cornerRadius = model.cornerRadius,
                        onTap = model.onTap
                    )
                }

                model.root != null -> {
                    GlanceInterpreter.RenderRoot(
                        widgetId = model.widgetId,
                        root = model.root,
                        data = model.data,
                        onTap = model.onTap,
                        images = model.images
                    )
                }
            }
        }
    }
}

/**
 * [DynamicCanvasContent] for a Glance session: renders [base] (what `provideGlance` loaded) unless
 * a direct tap push newer than [baseSeq] exists for this instance. A Glance session can outlive
 * `provideGlance` by a few seconds and recompose on resize; without this it would redraw the
 * pre-tap tree it captured.
 */
@Composable
fun LiveDynamicCanvasContent(
    base: WidgetRenderModel,
    baseSeq: Long,
    appWidgetId: Int
) {
    val model = if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
        base
    } else {
        val latest by DirectWidgetPush.pushedModels(appWidgetId).collectAsState()
        latest?.takeIf { it.seq > baseSeq }?.model ?: base
    }
    DynamicCanvasContent(model = model, appWidgetId = appWidgetId)
}
