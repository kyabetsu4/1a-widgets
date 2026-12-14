package com.glancecanvas.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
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
import com.glancecanvas.schema.WidgetBlueprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DynamicCanvasWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        BlueprintStore.ensureSeeded(context)

        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        }.getOrDefault(-1)

        val (actualWidthDp, actualHeightDp) = readWidgetSizeDp(context, appWidgetId)

        val glancePrefs: Preferences? = runCatching {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        }.getOrNull()

        val allWidgets = BlueprintStore.getAllWidgets(context)
        val glanceBoundId = glancePrefs?.get(KEY_WIDGET_ID)?.takeIf { it.isNotBlank() }
        val storeBoundId = if (appWidgetId != -1) {
            BlueprintStore.getWidgetIdForInstance(context, appWidgetId)
        } else {
            null
        }
        val boundId = glanceBoundId ?: storeBoundId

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
                is JsRenderResult.Success -> {
                    ImageCache.prefetchAll(context, res.root, resolvedData)
                    jsTree = res.root
                }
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
            val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                @Suppress("DEPRECATION")
                val sizes = opts.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                if (!sizes.isNullOrEmpty()) {
                    val chosen = if (isLandscape) {
                        sizes.maxByOrNull { it.width } ?: sizes.first()
                    } else {
                        sizes.maxByOrNull { it.height } ?: sizes.first()
                    }
                    return chosen.width.toInt().coerceAtLeast(110) to chosen.height.toInt().coerceAtLeast(80)
                }
            }

            // Portrait uses (MIN_WIDTH, MAX_HEIGHT); landscape uses (MAX_WIDTH, MIN_HEIGHT).
            val w = if (isLandscape) {
                opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 160)
            } else {
                opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160)
            }
            val h = if (isLandscape) {
                opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160)
            } else {
                opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 160)
            }
            w.coerceAtLeast(110) to h.coerceAtLeast(80)
        }.getOrDefault(160 to 160)
    }

    companion object {
        val KEY_WIDGET_ID = stringPreferencesKey("bound_widget_id")
        val KEY_REVISION = longPreferencesKey("render_revision")

        /**
         * Persists the selected widget ID in BOTH Glance's per-instance state and [BlueprintStore],
         * then directly updates that specific [GlanceId] so newly placed widgets always render
         * the exact widget the user picked.
         */
        suspend fun bindAndUpdate(context: Context, appWidgetId: Int, widgetId: String) {
            val slug = WidgetBlueprint.slugify(widgetId)
            BlueprintStore.bindInstanceToWidget(context, appWidgetId, slug)

            val manager = GlanceAppWidgetManager(context)
            val glanceId = runCatching { manager.getGlanceIdBy(appWidgetId) }.getOrNull()
            if (glanceId != null) {
                updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                    prefs.toMutablePreferences().apply {
                        this[KEY_WIDGET_ID] = slug
                        this[KEY_REVISION] = System.currentTimeMillis()
                    }
                }
                DynamicCanvasWidget().update(context, glanceId)
            } else {
                DynamicCanvasWidget().updateAll(context)
            }
        }

        /**
         * Forces all active home-screen widget instances to re-run [provideGlance] with fresh state.
         */
        suspend fun refreshAllInstances(context: Context) {
            val manager = GlanceAppWidgetManager(context)
            val ids = runCatching { manager.getGlanceIds(DynamicCanvasWidget::class.java) }
                .getOrDefault(emptyList())
            val now = System.currentTimeMillis()
            for (gid in ids) {
                runCatching {
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, gid) { prefs ->
                        prefs.toMutablePreferences().apply {
                            this[KEY_REVISION] = now
                        }
                    }
                    DynamicCanvasWidget().update(context, gid)
                }
            }
        }
    }
}

class GlanceCanvasWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DynamicCanvasWidget()

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val manager = GlanceAppWidgetManager(context)
                val glanceId = runCatching { manager.getGlanceIdBy(appWidgetId) }.getOrNull()
                if (glanceId != null) {
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                        prefs.toMutablePreferences().apply {
                            this[DynamicCanvasWidget.KEY_REVISION] = System.currentTimeMillis()
                        }
                    }
                    DynamicCanvasWidget().update(context, glanceId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        CoroutineScope(Dispatchers.IO).launch {
            BlueprintStore.removeInstanceBindings(context, appWidgetIds)
        }
    }
}
