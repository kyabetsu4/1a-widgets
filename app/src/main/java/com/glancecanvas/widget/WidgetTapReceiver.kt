package com.glancecanvas.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.glancecanvas.engine.TapActionExecutor
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.TapAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives home-screen widget taps directly (no Glance `ActionCallbackBroadcastReceiver`, no
 * WorkManager) and runs them on a background coroutine kept alive with [goAsync].
 *
 * Every tap intent carries the concrete `appWidgetId` of the instance that rendered it, in both
 * the extras and a unique data URI. The data URI matters: `GlanceRemoteViews` composes with a
 * placeholder widget id, so without it two same-size instances would share one `PendingIntent`
 * and `FLAG_UPDATE_CURRENT` would let one widget's buttons fire the other's actions.
 */
class WidgetTapReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TAP) return
        val receivedAt = android.os.SystemClock.elapsedRealtime()

        val data = intent.data
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            data?.getQueryParameter(QUERY_APP_WIDGET_ID)?.toIntOrNull()
                ?: AppWidgetManager.INVALID_APPWIDGET_ID
        )
        val widgetId = intent.getStringExtra(EXTRA_WIDGET_ID)
            ?: data?.getQueryParameter(QUERY_WIDGET_ID)
            ?: return
        val actionJson = intent.getStringExtra(EXTRA_ACTION_JSON)
            ?: data?.getQueryParameter(QUERY_ACTION)
            ?: return
        val action = runCatching {
            BlueprintJson.decodeFromString(TapAction.serializer(), actionJson)
        }.getOrNull() ?: return

        val pendingResult = goAsync()
        scope.launch {
            try {
                TapActionExecutor.execute(
                    context = context.applicationContext,
                    widgetId = widgetId,
                    action = action,
                    appWidgetId = appWidgetId,
                    tapStartMs = receivedAt
                )
            } catch (t: Throwable) {
                Log.w("GlanceCanvasPerf", "tap failed widget=$widgetId", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TAP = "com.glancecanvas.ACTION_WIDGET_TAP"
        private const val EXTRA_WIDGET_ID = "com.glancecanvas.extra.TAP_WIDGET_ID"
        private const val EXTRA_ACTION_JSON = "com.glancecanvas.extra.TAP_ACTION_JSON"
        private const val URI_SCHEME = "glancecanvas-tap"
        private const val QUERY_APP_WIDGET_ID = "appWidgetId"
        private const val QUERY_WIDGET_ID = "widget"
        private const val QUERY_ACTION = "action"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun createIntent(
            context: Context,
            appWidgetId: Int,
            widgetId: String,
            action: TapAction
        ): Intent {
            val actionJson = BlueprintJson.encodeToString(TapAction.serializer(), action)
            val uniqueUri = Uri.Builder()
                .scheme(URI_SCHEME)
                .authority("tap")
                .appendQueryParameter(QUERY_APP_WIDGET_ID, appWidgetId.toString())
                .appendQueryParameter(QUERY_WIDGET_ID, widgetId)
                .appendQueryParameter(QUERY_ACTION, actionJson)
                .build()
            return Intent(context, WidgetTapReceiver::class.java)
                .setAction(ACTION_TAP)
                .setData(uniqueUri)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .putExtra(EXTRA_WIDGET_ID, widgetId)
                .putExtra(EXTRA_ACTION_JSON, actionJson)
        }
    }
}
