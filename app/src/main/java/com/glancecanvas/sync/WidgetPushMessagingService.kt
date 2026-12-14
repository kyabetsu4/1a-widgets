package com.glancecanvas.sync

import com.glancecanvas.data.BlueprintStore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Silent FCM push receiver for waking up GlanceCanvas in the background when a widget is pushed
 * to Firebase Realtime Database at /glancecanvas/widgets/<widgetId>.
 *
 * Expected FCM data payload:
 *   { "widgetId": "btc-pulse" } -> pulls /glancecanvas/widgets/btc-pulse and refreshes widgets
 *   { "widgetId": "all" }       -> pulls entire /glancecanvas/widgets repo and refreshes all
 *   Optional inline "json"      -> used as fallback if Realtime DB URL is not configured
 */
class WidgetPushMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        serviceScope.launch {
            BlueprintStore.saveFcmToken(applicationContext, token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val widgetId = (message.data["widgetId"] ?: message.data["id"])?.trim()
        val inlineJson = message.data["json"]

        serviceScope.launch {
            if (widgetId.isNullOrBlank() || widgetId.equals("all", ignoreCase = true)) {
                FirebaseBlueprintSync.pullAllWidgets(applicationContext)
            } else {
                FirebaseBlueprintSync.pullAndApplyWidget(
                    context = applicationContext,
                    widgetId = widgetId,
                    fallbackJson = inlineJson
                )
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
