package com.glancecanvas.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.RemoteViews
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.glancecanvas.R
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.engine.FastRenderCache
import com.glancecanvas.engine.HtmlWidgetRenderer
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.engine.JsResponsiveRenderResult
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

    /**
     * Pre-renders all 5 responsive buckets (`compact` 1×1, `strip` 4×1, `small` 2×2, `wide` 4×2,
     * `large` 4×4) into a single Android 12+ `RemoteViews(Map<SizeF, RemoteViews>)` map so the
     * launcher swaps layouts in 0ms as you drag the resize handles—no app wake-up, no V8 cold start.
     */
    override val sizeMode: SizeMode = SizeMode.Responsive(RESPONSIVE_SIZES.toSet())
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(id)
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)

        // Anything pushed directly after this point is newer than what we load below.
        val baseSeq = DirectWidgetPush.currentSeq()

        // Fast path: when a tap had to fall back to a Glance update, the tap handler already
        // evaluated onAction + renderResponsive on the warm V8 isolate. Render that snapshot
        // directly without DataStore/V8/network I/O.
        val fastSnapshot = FastRenderCache.consume(appWidgetId)
        val model = fastSnapshot?.model ?: loadRenderModel(context, id, appWidgetId)
        provideContent {
            LiveDynamicCanvasContent(base = model, baseSeq = baseSeq, appWidgetId = appWidgetId)
        }
    }

    /**
     * Full (non-tap) render: resolves the bound widget, data bindings and state, runs the JS
     * widget once for every responsive size bucket, and preloads images.
     */
    private suspend fun loadRenderModel(
        context: Context,
        id: GlanceId,
        appWidgetId: Int
    ): WidgetRenderModel {
        BlueprintStore.ensureSeeded(context)

        val glancePrefs: Preferences? = runCatching {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        }.getOrNull()

        val allWidgets = BlueprintStore.getAllWidgets(context)
        val glanceBoundId = glancePrefs?.get(KEY_WIDGET_ID)?.takeIf { it.isNotBlank() }
        val storeBoundId = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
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

        if (parseResult is BlueprintParseResult.Error) {
            return WidgetRenderModel(
                widgetId = resolvedWidgetId,
                errorMessage = parseResult.message
            )
        }
        val bp = (parseResult as BlueprintParseResult.Success).blueprint

        val baseBindings = if (cachedData.isEmpty() && bp.dataSources.isNotEmpty()) {
            val localSources = bp.dataSources.filterNot { it is DataSource.HttpGet }
            BindingResolver.resolveAll(context, localSources, cachedData)
        } else {
            cachedData
        }
        val resolvedData = bp.initialState + baseBindings + widgetState

        var jsTrees: Map<String, UiNode> = emptyMap()
        if (bp.isJsWidget) {
            when (
                val res = JsWidgetEngine.renderResponsive(
                    context = context,
                    script = bp.script!!,
                    state = bp.initialState + widgetState,
                    data = cachedData
                )
            ) {
                is JsResponsiveRenderResult.Success -> jsTrees = res.trees
                is JsResponsiveRenderResult.Error -> return WidgetRenderModel(
                    widgetId = resolvedWidgetId,
                    name = bp.name,
                    errorMessage = res.message
                )
            }
        }

        val treesToPrefetch: List<UiNode> = when {
            jsTrees.isNotEmpty() -> jsTrees.values.toList()
            bp.root != null -> listOf(bp.root)
            else -> emptyList()
        }
        val preloadedImages: Map<String, Bitmap> = if (treesToPrefetch.isNotEmpty()) {
            ImageCache.prefetchAll(
                context = context,
                roots = treesToPrefetch,
                data = resolvedData
            )
        } else {
            emptyMap()
        }

        val renderedBitmap = if (bp.isHtmlWidget) {
            ImageCache.getRenderedWidgetBitmap(context, resolvedWidgetId)
                ?: HtmlWidgetRenderer.renderToCache(
                    context = context,
                    widgetId = resolvedWidgetId,
                    blueprint = bp,
                    data = resolvedData
                )
        } else {
            null
        }

        return WidgetRenderModel.fromBlueprint(
            widgetId = resolvedWidgetId,
            blueprint = bp,
            jsTrees = jsTrees,
            data = resolvedData,
            images = preloadedImages
        ).copy(htmlBitmap = renderedBitmap)
    }

    companion object {
        private val SIZE_COMPACT = DpSize(40.dp, 40.dp)
        private val SIZE_STRIP = DpSize(210.dp, 40.dp)
        private val SIZE_SMALL = DpSize(110.dp, 110.dp)
        private val SIZE_WIDE = DpSize(210.dp, 110.dp)
        private val SIZE_LARGE = DpSize(210.dp, 210.dp)

        /** The declared `SizeMode.Responsive` sizes, shared with [DirectWidgetPush]. */
        val RESPONSIVE_SIZES: List<DpSize> =
            listOf(SIZE_COMPACT, SIZE_STRIP, SIZE_SMALL, SIZE_WIDE, SIZE_LARGE)

        val KEY_WIDGET_ID = stringPreferencesKey("bound_widget_id")
        val KEY_REVISION = longPreferencesKey("render_revision")

        const val ACTION_WIDGET_PINNED = "com.glancecanvas.ACTION_WIDGET_PINNED"
        const val EXTRA_WIDGET_ID = "extra_widget_id"

        /**
         * Requests the Android launcher to pin a new home-screen widget pre-bound to [widgetId]
         * at the requested [sizeBucket] ("compact" 1×1, "strip" 4×1, "small" 2×2, "wide" 4×2,
         * or "large" 4×4), with a clean native preview [RemoteViews] so the system pin dialog
         * never fails to inflate.
         */
        fun requestPinToHomeScreen(
            context: Context,
            widgetId: String,
            widgetName: String = widgetId,
            sizeBucket: String = "wide"
        ): Boolean {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            if (!appWidgetManager.isRequestPinAppWidgetSupported) return false

            val slug = WidgetBlueprint.slugify(widgetId)
            val receiverClass = when (sizeBucket.lowercase()) {
                "compact" -> GlanceCanvasWidgetCompactReceiver::class.java
                "strip" -> GlanceCanvasWidgetStripReceiver::class.java
                "small" -> GlanceCanvasWidgetSmallReceiver::class.java
                "large" -> GlanceCanvasWidgetLargeReceiver::class.java
                else -> GlanceCanvasWidgetReceiver::class.java
            }
            val sizeLabel = when (sizeBucket.lowercase()) {
                "compact" -> "1×1"
                "strip" -> "4×1"
                "small" -> "2×2"
                "large" -> "4×4"
                else -> "4×2"
            }

            val provider = ComponentName(context, receiverClass)
            val callbackIntent = Intent(context, receiverClass).apply {
                action = ACTION_WIDGET_PINNED
                putExtra(EXTRA_WIDGET_ID, slug)
            }
            val successCallback = PendingIntent.getBroadcast(
                context,
                (slug + "_" + sizeBucket).hashCode(),
                callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )

            val previewViews = RemoteViews(context.packageName, R.layout.widget_pin_preview).apply {
                setTextViewText(R.id.pin_preview_badge, "1a-widgets • $sizeLabel")
                setTextViewText(R.id.pin_preview_title, widgetName)
                setTextViewText(R.id.pin_preview_subtitle, "Tap Add to place on home screen")
            }
            val extras = Bundle().apply {
                putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, previewViews)
            }

            return runCatching {
                appWidgetManager.requestPinAppWidget(provider, extras, successCallback)
            }.getOrDefault(false)
        }

        /**
         * Persists the selected widget ID in BOTH Glance's per-instance state and [BlueprintStore],
         * then directly updates that specific [GlanceId] so newly placed widgets always render
         * the exact widget the user picked.
         */
        suspend fun bindAndUpdate(context: Context, appWidgetId: Int, widgetId: String) {
            val slug = WidgetBlueprint.slugify(widgetId)
            BlueprintStore.bindInstanceToWidget(context, appWidgetId, slug)
            FastRenderCache.invalidate(appWidgetId)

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
         * Glance-session update for the tapped [glanceId] (avoiding `updateAll` across unrelated
         * home-screen widgets). Falls back to `updateAll` when invoked from in-app preview.
         *
         * Not used on the interactive home-screen tap path, which pushes `RemoteViews` directly
         * via [DirectWidgetPush]; this goes through Glance's `SessionWorker` (WorkManager) and is
         * only the fallback for pre-Android 12, HTML widgets, or a failed direct push.
         */
        suspend fun fastUpdate(context: Context, glanceId: GlanceId?) {
            if (glanceId != null) {
                runCatching {
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                        prefs.toMutablePreferences().apply {
                            this[KEY_REVISION] = System.currentTimeMillis()
                        }
                    }
                    DynamicCanvasWidget().update(context, glanceId)
                }
            } else {
                DynamicCanvasWidget().updateAll(context)
            }
        }

        /**
         * Forces all active home-screen widget instances to re-run [provideGlance] with fresh state.
         */
        suspend fun refreshAllInstances(context: Context) {
            // New data/blueprints supersede any tap snapshot still waiting for provideGlance.
            FastRenderCache.clear()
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

open class GlanceCanvasWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DynamicCanvasWidget()

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DynamicCanvasWidget.ACTION_WIDGET_PINNED) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID
            )
            val widgetId = intent.getStringExtra(DynamicCanvasWidget.EXTRA_WIDGET_ID)
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && !widgetId.isNullOrBlank()) {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        DynamicCanvasWidget.bindAndUpdate(context.applicationContext, appWidgetId, widgetId)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        DirectWidgetPush.forget(appWidgetIds)
        appWidgetIds.forEach { FastRenderCache.invalidate(it) }
        CoroutineScope(Dispatchers.IO).launch {
            BlueprintStore.removeInstanceBindings(context, appWidgetIds)
        }
    }
}

class GlanceCanvasWidgetCompactReceiver : GlanceCanvasWidgetReceiver()
class GlanceCanvasWidgetStripReceiver : GlanceCanvasWidgetReceiver()
class GlanceCanvasWidgetSmallReceiver : GlanceCanvasWidgetReceiver()
class GlanceCanvasWidgetLargeReceiver : GlanceCanvasWidgetReceiver()
