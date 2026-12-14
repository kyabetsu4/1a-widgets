package com.glancecanvas.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.engine.GlanceInterpreter
import com.glancecanvas.engine.HtmlWidgetRenderer
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.engine.JsRenderResult
import com.glancecanvas.engine.JsWidgetEngine
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.DataSource
import com.glancecanvas.schema.DefaultBlueprints
import com.glancecanvas.schema.UiNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DynamicCanvasWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        BlueprintStore.ensureSeeded(context)

        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        }.getOrDefault(-1)

        val (actualWidthDp, actualHeightDp) = readWidgetSizeDp(context, appWidgetId)

        val allWidgets = BlueprintStore.getAllWidgets(context)
        val boundId = if (appWidgetId != -1) {
            BlueprintStore.getWidgetIdForInstance(context, appWidgetId)
        } else {
            null
        }

        val resolvedWidgetId = when {
            boundId != null && allWidgets.containsKey(boundId) -> boundId
            allWidgets.isNotEmpty() -> allWidgets.keys.first()
            else -> DefaultBlueprints.DEFAULT_WIDGET_ID
        }

        val rawJson = allWidgets[resolvedWidgetId]
        val cachedData = BlueprintStore.getCachedData(context, resolvedWidgetId)
        val widgetState = BlueprintStore.getWidgetState(context, resolvedWidgetId)

        val parseResult = if (rawJson.isNullOrBlank()) {
            BlueprintParseResult.Success(DefaultBlueprints.expressiveSample(resolvedWidgetId))
        } else {
            BlueprintParser.parse(rawJson)
        }

        val resolvedData = when (parseResult) {
            is BlueprintParseResult.Success -> {
                val baseBindings = if (cachedData.isEmpty() && parseResult.blueprint.dataSources.isNotEmpty()) {
                    val localSources = parseResult.blueprint.dataSources.filterNot {
                        it is DataSource.HttpGet
                    }
                    BindingResolver.resolveAll(context, localSources, cachedData)
                } else {
                    cachedData
                }
                parseResult.blueprint.initialState + baseBindings + widgetState
            }

            is BlueprintParseResult.Error -> emptyMap()
        }

        var jsTree: UiNode? = null
        var jsError: String? = null

        if (parseResult is BlueprintParseResult.Success && parseResult.blueprint.isJsWidget) {
            val bp = parseResult.blueprint
            val w = actualWidthDp.takeIf { it > 0 } ?: bp.widthDp
            val h = actualHeightDp.takeIf { it > 0 } ?: bp.heightDp
            when (
                val res = JsWidgetEngine.render(
                    context = context,
                    script = bp.script!!,
                    widthDp = w,
                    heightDp = h,
                    state = bp.initialState + widgetState,
                    data = cachedData
                )
            ) {
                is JsRenderResult.Success -> jsTree = res.root
                is JsRenderResult.Error -> jsError = res.message
            }
        }

        val renderedBitmap = if (parseResult is BlueprintParseResult.Success && parseResult.blueprint.isHtmlWidget) {
            ImageCache.getRenderedWidgetBitmap(context, resolvedWidgetId)
                ?: HtmlWidgetRenderer.renderToCache(
                    context = context,
                    widgetId = resolvedWidgetId,
                    blueprint = parseResult.blueprint,
                    data = resolvedData
                )
        } else {
            null
        }

        provideContent {
            GlanceTheme {
                when (parseResult) {
                    is BlueprintParseResult.Success -> {
                        val bp = parseResult.blueprint
                        when {
                            jsError != null -> {
                                GlanceInterpreter.ErrorFallbackCard(
                                    widgetId = resolvedWidgetId,
                                    errorMessage = jsError!!
                                )
                            }

                            jsTree != null -> {
                                GlanceInterpreter.RenderRoot(
                                    widgetId = resolvedWidgetId,
                                    root = jsTree,
                                    data = resolvedData,
                                    onTap = bp.onTap
                                )
                            }

                            bp.isHtmlWidget -> {
                                GlanceInterpreter.RenderHtmlBitmap(
                                    widgetId = resolvedWidgetId,
                                    name = bp.name,
                                    bitmap = renderedBitmap,
                                    cornerRadius = bp.cornerRadius,
                                    onTap = bp.onTap
                                )
                            }

                            bp.root != null -> {
                                GlanceInterpreter.RenderRoot(
                                    widgetId = resolvedWidgetId,
                                    root = bp.root,
                                    data = resolvedData,
                                    onTap = bp.onTap
                                )
                            }
                        }
                    }

                    is BlueprintParseResult.Error -> {
                        GlanceInterpreter.ErrorFallbackCard(
                            widgetId = resolvedWidgetId,
                            errorMessage = parseResult.message
                        )
                    }
                }
            }
        }
    }

    private fun readWidgetSizeDp(context: Context, appWidgetId: Int): Pair<Int, Int> {
        if (appWidgetId == -1) return 160 to 160
        return runCatching {
            val opts = AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
            val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160)
            val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160)
            w.coerceAtLeast(110) to h.coerceAtLeast(80)
        }.getOrDefault(160 to 160)
    }
}

class GlanceCanvasWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DynamicCanvasWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        CoroutineScope(Dispatchers.IO).launch {
            BlueprintStore.removeInstanceBindings(context, appWidgetIds)
        }
    }
}
