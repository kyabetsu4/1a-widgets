package com.glancecanvas.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.glance.GlanceId
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.widget.DynamicCanvasWidget
import com.glancecanvas.worker.WidgetSyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Shared executor for all interactive [TapAction]s. Used both by home-screen Glance widgets
 * ([BlueprintTapAction]) and by the live interactive preview inside the app.
 *
 * Interactive taps execute directly in-process (never via WorkManager), collapse `onAction` +
 * responsive `render` into a single warm V8 round-trip, keep network/Firebase I/O off the
 * critical path, and update only the tapped [GlanceId].
 */
object TapActionExecutor {

    private const val PERF_TAG = "GlanceCanvasPerf"

    suspend fun execute(
        context: Context,
        widgetId: String,
        action: TapAction,
        glanceId: GlanceId? = null
    ) {
        val totalStart = System.currentTimeMillis()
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

                when (
                    val res = JsWidgetEngine.runActionAndRenderResponsive(
                        context = context,
                        script = script,
                        currentState = initialState + currentState,
                        data = cachedData,
                        actionName = action.name,
                        actionPayload = action.payload
                    )
                ) {
                    is JsActionRenderResult.Success -> {
                        val persistStart = System.currentTimeMillis()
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
                        if (glanceId != null) {
                            FastRenderCache.put(
                                glanceId,
                                FastRenderSnapshot(
                                    widgetId = widgetId,
                                    blueprint = bp,
                                    jsTrees = res.trees,
                                    resolvedData = mergedData,
                                    preloadedImages = cachedImages
                                )
                            )
                        }
                        val persistMs = System.currentTimeMillis() - persistStart

                        val updateStart = System.currentTimeMillis()
                        DynamicCanvasWidget.fastUpdate(context, glanceId)
                        val glanceUpdateMs = System.currentTimeMillis() - updateStart
                        val totalMs = System.currentTimeMillis() - totalStart

                        logPerf(
                            widgetId = widgetId,
                            actionLabel = "JsAction(${action.name})",
                            sandboxMs = res.sandboxMs,
                            evalMs = res.evalMs,
                            persistMs = persistMs,
                            glanceUpdateMs = glanceUpdateMs,
                            totalMs = totalMs
                        )

                        // Fetch any newly introduced uncached sprites asynchronously AFTER UI update
                        prefetchMissingImagesAsync(
                            context = context.applicationContext,
                            roots = res.trees.values.toList(),
                            data = mergedData,
                            glanceId = glanceId
                        )
                    }

                    is JsActionRenderResult.Error -> {
                        logPerf(
                            widgetId = widgetId,
                            actionLabel = "JsActionError(${action.name})",
                            sandboxMs = 0L,
                            evalMs = 0L,
                            persistMs = 0L,
                            glanceUpdateMs = 0L,
                            totalMs = System.currentTimeMillis() - totalStart
                        )
                    }
                }
            }

            is TapAction.Increment -> {
                mutateStateAndFastUpdate(
                    context = context,
                    widgetId = widgetId,
                    blueprint = parsedBlueprint,
                    glanceId = glanceId,
                    actionLabel = "Increment(${action.key})",
                    totalStart = totalStart
                ) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current + action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
            }

            is TapAction.Decrement -> {
                mutateStateAndFastUpdate(
                    context = context,
                    widgetId = widgetId,
                    blueprint = parsedBlueprint,
                    glanceId = glanceId,
                    actionLabel = "Decrement(${action.key})",
                    totalStart = totalStart
                ) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current - action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
            }

            is TapAction.Toggle -> {
                mutateStateAndFastUpdate(
                    context = context,
                    widgetId = widgetId,
                    blueprint = parsedBlueprint,
                    glanceId = glanceId,
                    actionLabel = "Toggle(${action.key})",
                    totalStart = totalStart
                ) { state ->
                    val current = state[action.key] ?: initialState[action.key] ?: action.offValue
                    state[action.key] = if (current == action.onValue) action.offValue else action.onValue
                }
            }

            is TapAction.Cycle -> {
                if (action.values.isEmpty()) return
                mutateStateAndFastUpdate(
                    context = context,
                    widgetId = widgetId,
                    blueprint = parsedBlueprint,
                    glanceId = glanceId,
                    actionLabel = "Cycle(${action.key})",
                    totalStart = totalStart
                ) { state ->
                    val current = state[action.key] ?: initialState[action.key]
                    val idx = action.values.indexOf(current)
                    val nextIdx = if (idx == -1) 0 else (idx + 1) % action.values.size
                    state[action.key] = action.values[nextIdx]
                }
            }

            is TapAction.SetState -> {
                mutateStateAndFastUpdate(
                    context = context,
                    widgetId = widgetId,
                    blueprint = parsedBlueprint,
                    glanceId = glanceId,
                    actionLabel = "SetState(${action.key})",
                    totalStart = totalStart
                ) { state ->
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
     * Shared fast path for native state-mutating actions (`Checkbox` Toggle, Increment,
     * Decrement, Cycle, SetState): persists state, pre-renders JS trees in one warm V8 call
     * (so derived totals/progress bars update immediately), caches the snapshot, and updates
     * only the tapped [glanceId].
     */
    private suspend fun mutateStateAndFastUpdate(
        context: Context,
        widgetId: String,
        blueprint: WidgetBlueprint?,
        glanceId: GlanceId?,
        actionLabel: String,
        totalStart: Long,
        mutate: (MutableMap<String, String>) -> Unit
    ) {
        val persistStart = System.currentTimeMillis()
        var updatedState: Map<String, String> = emptyMap()
        BlueprintStore.updateWidgetState(context, widgetId) { state ->
            mutate(state)
            updatedState = state.toMap()
        }
        val persistMs = System.currentTimeMillis() - persistStart

        var sandboxMs = 0L
        var evalMs = 0L

        if (blueprint != null && glanceId != null) {
            val cachedData = BlueprintStore.getCachedData(context, widgetId)
            val mergedData = blueprint.initialState + cachedData + updatedState

            if (blueprint.isJsWidget && !blueprint.script.isNullOrBlank()) {
                val renderRes = JsWidgetEngine.renderResponsive(
                    context = context,
                    script = blueprint.script,
                    state = blueprint.initialState + updatedState,
                    data = cachedData
                )
                if (renderRes is JsResponsiveRenderResult.Success) {
                    sandboxMs = renderRes.sandboxMs
                    evalMs = renderRes.evalMs
                    val cachedImages = ImageCache.getCachedBitmapsForTrees(
                        context = context,
                        roots = renderRes.trees.values,
                        data = mergedData
                    )
                    FastRenderCache.put(
                        glanceId,
                        FastRenderSnapshot(
                            widgetId = widgetId,
                            blueprint = blueprint,
                            jsTrees = renderRes.trees,
                            resolvedData = mergedData,
                            preloadedImages = cachedImages
                        )
                    )
                    prefetchMissingImagesAsync(
                        context = context.applicationContext,
                        roots = renderRes.trees.values.toList(),
                        data = mergedData,
                        glanceId = glanceId
                    )
                }
            } else if (blueprint.root != null) {
                val cachedImages = ImageCache.getCachedBitmapsForTrees(
                    context = context,
                    roots = listOf(blueprint.root),
                    data = mergedData
                )
                FastRenderCache.put(
                    glanceId,
                    FastRenderSnapshot(
                        widgetId = widgetId,
                        blueprint = blueprint,
                        jsTrees = emptyMap(),
                        resolvedData = mergedData,
                        preloadedImages = cachedImages
                    )
                )
            }
        }

        val updateStart = System.currentTimeMillis()
        DynamicCanvasWidget.fastUpdate(context, glanceId)
        val glanceUpdateMs = System.currentTimeMillis() - updateStart
        val totalMs = System.currentTimeMillis() - totalStart

        logPerf(
            widgetId = widgetId,
            actionLabel = actionLabel,
            sandboxMs = sandboxMs,
            evalMs = evalMs,
            persistMs = persistMs,
            glanceUpdateMs = glanceUpdateMs,
            totalMs = totalMs
        )
    }

    private fun prefetchMissingImagesAsync(
        context: Context,
        roots: List<UiNode>,
        data: Map<String, String>,
        glanceId: GlanceId?
    ) {
        val missing = ImageCache.findUncachedImageUrls(context, roots, data)
        if (missing.isEmpty()) return
        CoroutineScope(Dispatchers.IO).launch {
            val fetched = ImageCache.prefetchAll(context, roots, data)
            if (fetched.isNotEmpty()) {
                DynamicCanvasWidget.fastUpdate(context, glanceId)
            }
        }
    }

    private fun logPerf(
        widgetId: String,
        actionLabel: String,
        sandboxMs: Long,
        evalMs: Long,
        persistMs: Long,
        glanceUpdateMs: Long,
        totalMs: Long
    ) {
        runCatching {
            Log.d(
                PERF_TAG,
                "tap widget=$widgetId action=$actionLabel sandboxMs=$sandboxMs evalMs=$evalMs persistMs=$persistMs glanceUpdateMs=$glanceUpdateMs totalMs=$totalMs"
            )
        }
    }
}
