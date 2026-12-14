package com.glancecanvas.sync

import android.content.Context
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.worker.WidgetSyncWorker
import com.google.firebase.FirebaseApp
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.net.URLEncoder
import kotlin.coroutines.resume

object FirebaseBlueprintSync {

    const val WIDGETS_ROOT_PATH = "glancecanvas/widgets"

    fun widgetPath(widgetId: String): String =
        "$WIDGETS_ROOT_PATH/${WidgetBlueprint.slugify(widgetId)}"

    fun isFirebaseInitialized(context: Context): Boolean {
        return runCatching { FirebaseApp.getApps(context.applicationContext).isNotEmpty() }
            .getOrDefault(false)
    }

    suspend fun fetchFcmToken(context: Context): String? {
        if (!isFirebaseInitialized(context)) return null
        val token = runCatching {
            suspendCancellableCoroutine<String?> { cont ->
                FirebaseMessaging.getInstance().token
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }.getOrNull()

        if (!token.isNullOrBlank()) {
            BlueprintStore.saveFcmToken(context, token)
        }
        return token ?: BlueprintStore.getFcmToken(context)
    }

    suspend fun pushWidget(context: Context, widgetId: String, rawJson: String): Boolean =
        withContext(Dispatchers.IO) {
            val dbUrl = BlueprintStore.getFirebaseDbUrl(context).trim().trimEnd('/')
            if (dbUrl.isBlank()) return@withContext false

            val authToken = BlueprintStore.getFirebaseAuthToken(context).trim()
            val endpoint = buildRestEndpoint(dbUrl, widgetPath(widgetId), authToken)

            runCatching {
                val mediaType = "application/json; charset=utf-8".toMediaType()
                val request = Request.Builder()
                    .url(endpoint)
                    .put(rawJson.toRequestBody(mediaType))
                    .build()
                BindingResolver.httpClient.newCall(request).execute().use { response ->
                    response.isSuccessful
                }
            }.getOrDefault(false)
        }

    suspend fun deleteWidget(context: Context, widgetId: String): Boolean =
        withContext(Dispatchers.IO) {
            val dbUrl = BlueprintStore.getFirebaseDbUrl(context).trim().trimEnd('/')
            if (dbUrl.isBlank()) return@withContext false

            val authToken = BlueprintStore.getFirebaseAuthToken(context).trim()
            val endpoint = buildRestEndpoint(dbUrl, widgetPath(widgetId), authToken)

            runCatching {
                val request = Request.Builder().url(endpoint).delete().build()
                BindingResolver.httpClient.newCall(request).execute().use { response ->
                    response.isSuccessful
                }
            }.getOrDefault(false)
        }

    suspend fun fetchWidget(context: Context, widgetId: String): String? =
        withContext(Dispatchers.IO) {
            val dbUrl = BlueprintStore.getFirebaseDbUrl(context).trim().trimEnd('/')
            if (dbUrl.isBlank()) return@withContext null

            val authToken = BlueprintStore.getFirebaseAuthToken(context).trim()
            val endpoint = buildRestEndpoint(dbUrl, widgetPath(widgetId), authToken)

            runCatching {
                val request = Request.Builder().url(endpoint).get().build()
                BindingResolver.httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string()?.trim() ?: return@use null
                    if (body.isEmpty() || body == "null") return@use null
                    unwrapFirebaseJsonPayload(body)
                }
            }.getOrNull()
        }

    /**
     * Pulls a single widget by [widgetId] from Firebase, validates and saves it to the local repo,
     * pre-fetches ImageNode bitmaps, schedules WorkManager, and refreshes home-screen widgets.
     */
    suspend fun pullAndApplyWidget(
        context: Context,
        widgetId: String,
        fallbackJson: String? = null
    ): Boolean {
        val slug = WidgetBlueprint.slugify(widgetId)
        val rawJson = fetchWidget(context, slug) ?: fallbackJson ?: return false
        return applyRemoteWidgetJson(context, slug, rawJson)
    }

    /**
     * Pulls the entire widget repo from /glancecanvas/widgets.json, saves all valid blueprints,
     * pre-fetches images, schedules periodic syncs, and updates all placed widgets.
     */
    suspend fun pullAllWidgets(context: Context): Int = withContext(Dispatchers.IO) {
        val dbUrl = BlueprintStore.getFirebaseDbUrl(context).trim().trimEnd('/')
        if (dbUrl.isBlank()) return@withContext 0

        val authToken = BlueprintStore.getFirebaseAuthToken(context).trim()
        val endpoint = buildRestEndpoint(dbUrl, WIDGETS_ROOT_PATH, authToken)

        val body = runCatching {
            val request = Request.Builder().url(endpoint).get().build()
            BindingResolver.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()?.trim()
            }
        }.getOrNull() ?: return@withContext 0

        if (body.isEmpty() || body == "null") return@withContext 0

        var syncedCount = 0
        runCatching {
            val rootObj = JSONObject(body)
            val keys = rootObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val rawValue = rootObj.opt(key) ?: continue
                val jsonString = when (rawValue) {
                    is JSONObject -> rawValue.toString()
                    is String -> unwrapFirebaseJsonPayload(rawValue)
                    else -> continue
                }
                if (applyRemoteWidgetJson(context, key, jsonString, refreshWidgets = false)) {
                    syncedCount++
                }
            }
        }

        if (syncedCount > 0) {
            WidgetSyncWorker.syncAllWidgetsNow(context)
        }
        syncedCount
    }

    /**
     * Attaches a live Firebase Realtime Database ValueEventListener to /glancecanvas/widgets
     * while MainActivity is in the foreground so any new or updated widget appears immediately.
     */
    fun observeLibraryForeground(
        context: Context,
        dbUrl: String,
        onLibrarySnapshot: (Map<String, String>) -> Unit
    ): Closeable {
        val cleanUrl = dbUrl.trim().trimEnd('/')
        if (cleanUrl.isBlank() || !isFirebaseInitialized(context)) {
            return Closeable { }
        }

        return runCatching {
            val ref = FirebaseDatabase.getInstance(cleanUrl).getReference(WIDGETS_ROOT_PATH)
            val listener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val widgets = mutableMapOf<String, String>()
                    for (child in snapshot.children) {
                        val key = child.key ?: continue
                        val value = child.value ?: continue
                        val jsonString = snapshotValueToJsonString(value) ?: continue
                        widgets[WidgetBlueprint.slugify(key)] = jsonString
                    }
                    if (widgets.isNotEmpty()) {
                        onLibrarySnapshot(widgets)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    // Local DataStore remains intact on transient cancellation.
                }
            }
            ref.addValueEventListener(listener)
            Closeable { ref.removeEventListener(listener) }
        }.getOrDefault(Closeable { })
    }

    private suspend fun applyRemoteWidgetJson(
        context: Context,
        fallbackId: String,
        rawJson: String,
        refreshWidgets: Boolean = true
    ): Boolean {
        return when (val parsed = BlueprintParser.parse(rawJson)) {
            is BlueprintParseResult.Success -> {
                val targetId = parsed.blueprint.id.ifBlank { WidgetBlueprint.slugify(fallbackId) }
                val normalized = parsed.blueprint.copy(id = WidgetBlueprint.slugify(targetId))
                val canonical = BlueprintJson.encodeToString(WidgetBlueprint.serializer(), normalized)
                BlueprintStore.saveWidgetJson(context, normalized.id, canonical)
                WidgetSyncWorker.schedulePeriodicSync(
                    context,
                    normalized.id,
                    normalized.refreshIntervalMinutes
                )
                if (refreshWidgets) {
                    WidgetSyncWorker.syncWidgetNow(context, normalized.id)
                }
                true
            }

            is BlueprintParseResult.Error -> false
        }
    }

    private fun buildRestEndpoint(dbUrl: String, path: String, authToken: String): String {
        val base = "$dbUrl/$path.json"
        if (authToken.isBlank()) return base
        val encoded = URLEncoder.encode(authToken, "UTF-8")
        return "$base?auth=$encoded"
    }

    internal fun unwrapFirebaseJsonPayload(body: String): String {
        val trimmed = body.trim()
        return if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            runCatching { Json.decodeFromString<String>(trimmed) }.getOrDefault(trimmed)
        } else {
            trimmed
        }
    }

    private fun snapshotValueToJsonString(value: Any): String? {
        return when (value) {
            is String -> value.trim().takeIf { it.isNotEmpty() }
            is Map<*, *> -> runCatching { mapToJsonObject(value).toString() }.getOrNull()
            else -> null
        }
    }

    private fun mapToJsonObject(map: Map<*, *>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) {
            val key = k?.toString() ?: continue
            obj.put(key, toJsonValue(v))
        }
        return obj
    }

    private fun listToJsonArray(list: List<*>): JSONArray {
        val arr = JSONArray()
        for (item in list) {
            arr.put(toJsonValue(item))
        }
        return arr
    }

    private fun toJsonValue(value: Any?): Any? {
        return when (value) {
            null -> JSONObject.NULL
            is Map<*, *> -> mapToJsonObject(value)
            is List<*> -> listToJsonArray(value)
            else -> value
        }
    }
}
