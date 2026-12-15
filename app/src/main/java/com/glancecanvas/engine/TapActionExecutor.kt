package com.glancecanvas.engine

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.widget.DirectWidgetPush
import com.glancecanvas.widget.DynamicCanvasWidget
import com.glancecanvas.widget.WidgetRenderModel
import com.glancecanvas.worker.WidgetSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared executor for all interactive [TapAction]s. Used both by home-screen widgets
 * ([com.glancecanvas.widget.WidgetTapReceiver], plus the legacy [BlueprintTapAction]) and by
 * the live interactive preview inside the app.
 *
 * Home-screen taps never touch WorkManager: `onAction` + responsive `render` run in one warm V8
 * round-trip, state is persisted, and the result is composed in-process with `GlanceRemoteViews`
 * and pushed straight to `AppWidgetManager.updateAppWidget` for the tapped `appWidgetId`
 * ([DirectWidgetPush]). `GlanceAppWidget.update` (which schedules Glance's `SessionWorker`) is
 * only a fallback when a direct push isn't possible.
 *
 * Each tap logs `v8Ms`, `persistMs`, `composeMs`, `ipcUpdateMs` and `totalMs` under
 * `GlanceCanvasPerf` (`adb logcat -s GlanceCanvasPerf`).
 */
object TapActionExecutor {

    private const val PERF_TAG = "GlanceCanvasPerf"

    /** Serializes taps per blueprint so rapid taps can't push out of order or lose state. */
    private val tapLocks = ConcurrentHashMap<String, Mutex>()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun lockFor(widgetId: String): Mutex = tapLocks.getOrPut(widgetId) { Mutex() }

    /**
     * Where a tap's result should go. [appWidgetId] is the concrete home-screen instance; both
     * ids are absent for in-app preview taps.
     */
    private data class TapTarget(val glanceId: GlanceId?, val appWidgetId: Int) {
        val hasAppWidget: Boolean get() = appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        val isHomeScreen: Boolean get() = hasAppWidget || glanceId != null
    }

    private class TapTimings(val startMs: Long) {
        var v8Ms = 0L
        var sandboxMs = 0L
        var evalMs = 0L
        var persistMs = 0L
        var composeMs = 0L
        var ipcUpdateMs = 0L
        var sizes = 0
        var path = "none"
    }

    suspend fun execute(
        context: Context,
        widgetId: String,
        action: TapAction,
        glanceId: GlanceId? = null,
        appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        tapStartMs: Long = SystemClock.elapsedRealtime()
    ) {
        val target = TapTarget(glanceId, appWidgetId)
        if (target.isHomeScreen) {
            lockFor(widgetId).withLock {
                executeLocked(context, widgetId, action, target, tapStartMs)
            }
        } else {
            executeLocked(context, widgetId, action, target, tapStartMs)
        }
    }

    private suspend fun executeLocked(
        context: Context,
        widgetId: String,
        action: TapAction,
        target: TapTarget,
        tapStartMs: Long
    ) {
        val timings = TapTimings(tapStartMs)
        val rawJson = BlueprintStore.getWidgetJson(context, widgetId)
        val parsedBlueprint = rawJson?.let {
            (BlueprintParser.parse(it) as? BlueprintParseResult.Success)?.blueprint
        }
        val initialState = parsedBlueprint?.initialState.orEmpty()

        when (action) {
            is TapAction.RefreshWidget -> {
                WidgetSyncWorker.syncWidgetNow(context, widgetId)
            }

            is TapAction.JsAction -> {
                val bp = parsedBlueprint ?: return
                val script = bp.script ?: return
                val currentState = BlueprintStore.getWidgetState(context, widgetId)
                val cachedData = BlueprintStore.getCachedData(context, widgetId)

                val v8Start = SystemClock.elapsedRealtime()
                val res = JsWidgetEngine.runActionAndRenderResponsive(
                    context = context,
                    script = script,
                    currentState = initialState + currentState,
                    data = cachedData,
                    actionName = action.name,
                    actionPayload = action.payload
                )
                timings.v8Ms = SystemClock.elapsedRealtime() - v8Start

                when (res) {
                    is JsActionRenderResult.Success -> {
                        timings.sandboxMs = res.sandboxMs
                        timings.evalMs = res.evalMs

                        val persistStart = SystemClock.elapsedRealtime()
                        BlueprintStore.updateWidgetState(context, widgetId) { state ->
                            state.clear()
                            state.putAll(res.nextState)
                        }
                        val mergedData = initialState + cachedData + res.nextState
                        val cachedImages = ImageCache.getCachedBitmapsForTrees(
                            context = context,
                            roots = res.trees.values,
                            data = mergedData
                        )
                        val model = WidgetRenderModel.fromBlueprint(
                            widgetId = widgetId,
                            blueprint = bp,
                            jsTrees = res.trees,
                            data = mergedData,
                            images = cachedImages
                        )
                        timings.persistMs = SystemClock.elapsedRealtime() - persistStart

                        publish(context, target, model, timings)
                        logPerf(widgetId, target, "JsAction(${action.name})", timings)

                        // Fetch any newly introduced uncached sprites AFTER the UI update.
                        prefetchMissingImagesAsync(context.applicationContext, widgetId, model, target)
                    }

                    is JsActionRenderResult.Error -> {
                        timings.path = "error"
                        logPerf(widgetId, target, "JsActionError(${action.name})", timings)
                    }
                }
            }

            is TapAction.Increment -> {
                mutateStateAndPush(context, widgetId, parsedBlueprint, target, "Increment(${action.key})", timings) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current + action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
            }

            is TapAction.Decrement -> {
                mutateStateAndPush(context, widgetId, parsedBlueprint, target, "Decrement(${action.key})", timings) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current - action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
            }

            is TapAction.Toggle -> {
                mutateStateAndPush(context, widgetId, parsedBlueprint, target, "Toggle(${action.key})", timings) { state ->
                    val current = state[action.key] ?: initialState[action.key] ?: action.offValue
                    state[action.key] = if (current == action.onValue) action.offValue else action.onValue
                }
            }

            is TapAction.Cycle -> {
                if (action.values.isEmpty()) return
                mutateStateAndPush(context, widgetId, parsedBlueprint, target, "Cycle(${action.key})", timings) { state ->
                    val current = state[action.key] ?: initialState[action.key]
                    val idx = action.values.indexOf(current)
                    val nextIdx = if (idx == -1) 0 else (idx + 1) % action.values.size
                    state[action.key] = action.values[nextIdx]
                }
            }

            is TapAction.SetState -> {
                mutateStateAndPush(context, widgetId, parsedBlueprint, target, "SetState(${action.key})", timings) { state ->
                    state[action.key] = action.value
                }
            }

            is TapAction.HttpPost -> {
                val mergedData = initialState +
                    BlueprintStore.getCachedData(context, widgetId) +
                    BlueprintStore.getWidgetState(context, widgetId)
                val resolvedUrl = BindingResolver.resolveTokens(action.url, mergedData)
                val resolvedBody = BindingResolver.resolveTokens(action.body, mergedData)
                BindingResolver.executeHttpPost(resolvedUrl, resolvedBody)
                WidgetSyncWorker.syncWidgetNow(context, widgetId)
            }

            is TapAction.OpenUrl -> {
                val mergedData = initialState +
                    BlueprintStore.getCachedData(context, widgetId) +
                    BlueprintStore.getWidgetState(context, widgetId)
                val resolvedUrl = BindingResolver.resolveTokens(action.url, mergedData)
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
            }
        }
    }

    /**
     * Shared path for native state-mutating actions (`Checkbox` Toggle, Increment, Decrement,
     * Cycle, SetState): persists state, re-renders JS trees in one warm V8 call (so derived
     * totals/progress bars update immediately), then pushes only the tapped instance.
     */
    private suspend fun mutateStateAndPush(
        context: Context,
        widgetId: String,
        blueprint: WidgetBlueprint?,
        target: TapTarget,
        actionLabel: String,
        timings: TapTimings,
        mutate: (MutableMap<String, String>) -> Unit
    ) {
        val persistStart = SystemClock.elapsedRealtime()
        var updatedState: Map<String, String> = emptyMap()
        BlueprintStore.updateWidgetState(context, widgetId) { state ->
            mutate(state)
            updatedState = state.toMap()
        }
        timings.persistMs = SystemClock.elapsedRealtime() - persistStart

        var model: WidgetRenderModel? = null
        if (blueprint != null && target.isHomeScreen) {
            val cachedData = BlueprintStore.getCachedData(context, widgetId)
            val mergedData = blueprint.initialState + cachedData + updatedState

            if (blueprint.isJsWidget && !blueprint.script.isNullOrBlank()) {
                val v8Start = SystemClock.elapsedRealtime()
                val renderRes = JsWidgetEngine.renderResponsive(
                    context = context,
                    script = blueprint.script,
                    state = blueprint.initialState + updatedState,
                    data = cachedData
                )
                timings.v8Ms = SystemClock.elapsedRealtime() - v8Start
                if (renderRes is JsResponsiveRenderResult.Success) {
                    timings.sandboxMs = renderRes.sandboxMs
                    timings.evalMs = renderRes.evalMs
                    model = WidgetRenderModel.fromBlueprint(
                        widgetId = widgetId,
                        blueprint = blueprint,
                        jsTrees = renderRes.trees,
                        data = mergedData,
                        images = ImageCache.getCachedBitmapsForTrees(
                            context = context,
                            roots = renderRes.trees.values,
                            data = mergedData
                        )
                    )
                }
            } else if (blueprint.root != null) {
                model = WidgetRenderModel.fromBlueprint(
                    widgetId = widgetId,
                    blueprint = blueprint,
                    jsTrees = emptyMap(),
                    data = mergedData,
                    images = ImageCache.getCachedBitmapsForTrees(
                        context = context,
                        roots = listOf(blueprint.root),
                        data = mergedData
                    )
                )
            }
        }

        publish(context, target, model, timings)
        logPerf(widgetId, target, actionLabel, timings)

        if (model != null) {
            prefetchMissingImagesAsync(context.applicationContext, widgetId, model, target)
        }
    }

    /**
     * Delivers a rendered [model] to the tapped instance: a direct `RemoteViews` push when
     * possible, otherwise a Glance session update (seeded with a [FastRenderSnapshot] so
     * `provideGlance` doesn't redo V8 work).
     */
    private suspend fun publish(
        context: Context,
        target: TapTarget,
        model: WidgetRenderModel?,
        timings: TapTimings
    ) {
        if (model != null && target.hasAppWidget) {
            val pushed = DirectWidgetPush.push(context, target.appWidgetId, model)
            if (pushed != null) {
                timings.composeMs = pushed.composeMs
                timings.ipcUpdateMs = pushed.ipcUpdateMs
                timings.sizes = pushed.sizes.size
                timings.path = "direct"
                return
            }
        }

        // Fallback: Glance session update (goes through Glance's SessionWorker / WorkManager).
        if (model != null && model.canPushDirectly && target.hasAppWidget) {
            FastRenderCache.put(target.appWidgetId, FastRenderSnapshot(model))
        }
        val glanceId = target.glanceId ?: resolveGlanceId(context, target.appWidgetId)
        val updateStart = SystemClock.elapsedRealtime()
        DynamicCanvasWidget.fastUpdate(context, glanceId)
        timings.ipcUpdateMs = SystemClock.elapsedRealtime() - updateStart
        timings.path = if (glanceId != null) "glance-session" else "glance-updateAll"
    }

    private fun resolveGlanceId(context: Context, appWidgetId: Int): GlanceId? {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        return runCatching { GlanceAppWidgetManager(context).getGlanceIdBy(appWidgetId) }.getOrNull()
    }

    private fun prefetchMissingImagesAsync(
        context: Context,
        widgetId: String,
        model: WidgetRenderModel,
        target: TapTarget
    ) {
        val roots: List<UiNode> = model.jsTrees.values.toList().ifEmpty { listOfNotNull(model.root) }
        val missing = ImageCache.findUncachedImageUrls(context, roots, model.data)
        if (missing.isEmpty()) return
        backgroundScope.launch {
            val fetched = ImageCache.prefetchAll(context, roots, model.data)
            if (fetched.isEmpty()) return@launch
            if (target.hasAppWidget && DirectWidgetPush.isSupported) {
                lockFor(widgetId).withLock {
                    // Re-push whatever is currently on screen (a newer tap may have landed).
                    val base = DirectWidgetPush.lastPushedModel(target.appWidgetId) ?: model
                    val withImages = base.copy(images = base.images + fetched)
                    if (DirectWidgetPush.push(context, target.appWidgetId, withImages) == null) {
                        DynamicCanvasWidget.fastUpdate(
                            context,
                            target.glanceId ?: resolveGlanceId(context, target.appWidgetId)
                        )
                    }
                }
            } else {
                DynamicCanvasWidget.fastUpdate(context, target.glanceId)
            }
        }
    }

    private fun logPerf(
        widgetId: String,
        target: TapTarget,
        actionLabel: String,
        timings: TapTimings
    ) {
        val totalMs = SystemClock.elapsedRealtime() - timings.startMs
        runCatching {
            Log.d(
                PERF_TAG,
                "tap widget=$widgetId appWidgetId=${target.appWidgetId} action=$actionLabel " +
                    "path=${timings.path} v8Ms=${timings.v8Ms} composeMs=${timings.composeMs} " +
                    "ipcUpdateMs=${timings.ipcUpdateMs} totalMs=$totalMs " +
                    "persistMs=${timings.persistMs} sandboxMs=${timings.sandboxMs} " +
                    "evalMs=${timings.evalMs} sizes=${timings.sizes}"
            )
        }
    }
}
