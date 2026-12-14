package com.glancecanvas.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.glance.appwidget.updateAll
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.TapAction
import com.glancecanvas.widget.DynamicCanvasWidget
import com.glancecanvas.worker.WidgetSyncWorker

/**
 * Shared executor for all interactive [TapAction]s. Used both by home-screen Glance widgets
 * ([BlueprintTapAction]) and by the live interactive preview inside the app.
 */
object TapActionExecutor {

    suspend fun execute(
        context: Context,
        widgetId: String,
        action: TapAction
    ) {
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
                val script = parsedBlueprint?.script ?: return
                val currentState = BlueprintStore.getWidgetState(context, widgetId)
                val cachedData = BlueprintStore.getCachedData(context, widgetId)
                val nextState = JsWidgetEngine.runAction(
                    context = context,
                    script = script,
                    currentState = currentState,
                    data = cachedData,
                    actionName = action.name,
                    actionPayload = action.payload
                )
                if (nextState != null) {
                    BlueprintStore.updateWidgetState(context, widgetId) { state ->
                        state.clear()
                        state.putAll(nextState)
                    }
                    DynamicCanvasWidget.refreshAllInstances(context)
                }
            }

            is TapAction.Increment -> {
                BlueprintStore.updateWidgetState(context, widgetId) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current + action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
                DynamicCanvasWidget.refreshAllInstances(context)
            }

            is TapAction.Decrement -> {
                BlueprintStore.updateWidgetState(context, widgetId) { state ->
                    val current = (state[action.key] ?: initialState[action.key])?.toIntOrNull() ?: 0
                    val next = (current - action.step).coerceIn(action.min, action.max)
                    state[action.key] = next.toString()
                }
                DynamicCanvasWidget.refreshAllInstances(context)
            }

            is TapAction.Toggle -> {
                BlueprintStore.updateWidgetState(context, widgetId) { state ->
                    val current = state[action.key] ?: initialState[action.key] ?: action.offValue
                    state[action.key] = if (current == action.onValue) action.offValue else action.onValue
                }
                DynamicCanvasWidget.refreshAllInstances(context)
            }

            is TapAction.Cycle -> {
                if (action.values.isEmpty()) return
                BlueprintStore.updateWidgetState(context, widgetId) { state ->
                    val current = state[action.key] ?: initialState[action.key]
                    val idx = action.values.indexOf(current)
                    val nextIdx = if (idx == -1) 0 else (idx + 1) % action.values.size
                    state[action.key] = action.values[nextIdx]
                }
                DynamicCanvasWidget.refreshAllInstances(context)
            }

            is TapAction.SetState -> {
                BlueprintStore.updateWidgetState(context, widgetId) { state ->
                    state[action.key] = action.value
                }
                DynamicCanvasWidget.refreshAllInstances(context)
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
}
