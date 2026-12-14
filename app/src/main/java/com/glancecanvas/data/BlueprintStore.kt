package com.glancecanvas.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.DefaultBlueprints
import com.glancecanvas.schema.WidgetBlueprint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.glanceCanvasDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "glance_canvas_prefs"
)

object BlueprintStore {

    private const val DEFAULT_FIREBASE_DB_URL = ""

    private val mapJson = Json { ignoreUnknownKeys = true }
    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())
    private val nestedStringMapSerializer = MapSerializer(
        String.serializer(),
        MapSerializer(String.serializer(), String.serializer())
    )

    private val widgetLibraryKey = stringPreferencesKey("widget_library_json")
    private val hasSeededKey = booleanPreferencesKey("has_seeded_default")
    private val cachedDataAllKey = stringPreferencesKey("cached_data_all_json")
    private val widgetStateAllKey = stringPreferencesKey("widget_state_all_json")
    private val instanceBindingsKey = stringPreferencesKey("instance_bindings_json")
    private val firebaseDbUrlKey = stringPreferencesKey("firebase_db_url")
    private val firebaseAuthTokenKey = stringPreferencesKey("firebase_auth_token")
    private val fcmTokenKey = stringPreferencesKey("fcm_registration_token")

    /**
     * Seeds the default starter widget once on true first launch so deleted widgets stay deleted.
     */
    suspend fun ensureSeeded(context: Context) {
        val prefs = context.glanceCanvasDataStore.data.first()
        val alreadySeeded = prefs[hasSeededKey] == true
        val current = decodeStringMap(prefs[widgetLibraryKey])
        if (!alreadySeeded && current.isEmpty()) {
            DefaultBlueprints.starterWidgets().forEach { bp ->
                saveWidgetJson(
                    context = context,
                    widgetId = bp.id,
                    rawJson = BlueprintJson.encodeToString(WidgetBlueprint.serializer(), bp)
                )
            }
            context.glanceCanvasDataStore.edit { it[hasSeededKey] = true }
        } else if (!alreadySeeded) {
            context.glanceCanvasDataStore.edit { it[hasSeededKey] = true }
        }
    }

    suspend fun clearAllWidgets(context: Context) {
        context.glanceCanvasDataStore.edit { prefs ->
            prefs[widgetLibraryKey] = "{}"
            prefs[cachedDataAllKey] = "{}"
            prefs[widgetStateAllKey] = "{}"
            prefs[hasSeededKey] = true
        }
    }

    suspend fun saveWidgetJson(context: Context, widgetId: String, rawJson: String) {
        val slug = WidgetBlueprint.slugify(widgetId)
        context.glanceCanvasDataStore.edit { prefs ->
            val current = decodeStringMap(prefs[widgetLibraryKey]).toMutableMap()
            current[slug] = rawJson
            prefs[widgetLibraryKey] = mapJson.encodeToString(stringMapSerializer, current)
        }
    }

    suspend fun deleteWidget(context: Context, widgetId: String) {
        val slug = WidgetBlueprint.slugify(widgetId)
        context.glanceCanvasDataStore.edit { prefs ->
            val current = decodeStringMap(prefs[widgetLibraryKey]).toMutableMap()
            current.remove(slug)
            prefs[widgetLibraryKey] = mapJson.encodeToString(stringMapSerializer, current)

            val caches = decodeNestedMap(prefs[cachedDataAllKey]).toMutableMap()
            caches.remove(slug)
            prefs[cachedDataAllKey] = mapJson.encodeToString(nestedStringMapSerializer, caches)

            val states = decodeNestedMap(prefs[widgetStateAllKey]).toMutableMap()
            states.remove(slug)
            prefs[widgetStateAllKey] = mapJson.encodeToString(nestedStringMapSerializer, states)
        }
    }

    suspend fun getWidgetJson(context: Context, widgetId: String): String? {
        val slug = WidgetBlueprint.slugify(widgetId)
        return getAllWidgets(context)[slug]
    }

    suspend fun getAllWidgets(context: Context): Map<String, String> {
        return decodeStringMap(context.glanceCanvasDataStore.data.first()[widgetLibraryKey])
    }

    fun allWidgetsFlow(context: Context): Flow<Map<String, String>> {
        return context.glanceCanvasDataStore.data.map { prefs ->
            decodeStringMap(prefs[widgetLibraryKey])
        }
    }

    suspend fun saveCachedData(context: Context, widgetId: String, data: Map<String, String>) {
        val slug = WidgetBlueprint.slugify(widgetId)
        context.glanceCanvasDataStore.edit { prefs ->
            val all = decodeNestedMap(prefs[cachedDataAllKey]).toMutableMap()
            all[slug] = data
            prefs[cachedDataAllKey] = mapJson.encodeToString(nestedStringMapSerializer, all)
        }
    }

    suspend fun getCachedData(context: Context, widgetId: String): Map<String, String> {
        val slug = WidgetBlueprint.slugify(widgetId)
        val all = decodeNestedMap(context.glanceCanvasDataStore.data.first()[cachedDataAllKey])
        return all[slug].orEmpty()
    }

    suspend fun getWidgetState(context: Context, widgetId: String): Map<String, String> {
        val slug = WidgetBlueprint.slugify(widgetId)
        val all = decodeNestedMap(context.glanceCanvasDataStore.data.first()[widgetStateAllKey])
        return all[slug].orEmpty()
    }

    fun widgetStateFlow(context: Context, widgetId: String): Flow<Map<String, String>> {
        val slug = WidgetBlueprint.slugify(widgetId)
        return context.glanceCanvasDataStore.data.map { prefs ->
            decodeNestedMap(prefs[widgetStateAllKey])[slug].orEmpty()
        }
    }

    suspend fun updateWidgetState(
        context: Context,
        widgetId: String,
        transform: (MutableMap<String, String>) -> Unit
    ): Map<String, String> {
        val slug = WidgetBlueprint.slugify(widgetId)
        var updated: Map<String, String> = emptyMap()
        context.glanceCanvasDataStore.edit { prefs ->
            val all = decodeNestedMap(prefs[widgetStateAllKey]).toMutableMap()
            val current = all[slug].orEmpty().toMutableMap()
            transform(current)
            all[slug] = current
            updated = current
            prefs[widgetStateAllKey] = mapJson.encodeToString(nestedStringMapSerializer, all)
        }
        return updated
    }

    suspend fun bindInstanceToWidget(context: Context, appWidgetId: Int, widgetId: String) {
        val slug = WidgetBlueprint.slugify(widgetId)
        context.glanceCanvasDataStore.edit { prefs ->
            val bindings = decodeStringMap(prefs[instanceBindingsKey]).toMutableMap()
            bindings[appWidgetId.toString()] = slug
            prefs[instanceBindingsKey] = mapJson.encodeToString(stringMapSerializer, bindings)
        }
    }

    suspend fun getWidgetIdForInstance(context: Context, appWidgetId: Int): String? {
        val bindings = decodeStringMap(context.glanceCanvasDataStore.data.first()[instanceBindingsKey])
        return bindings[appWidgetId.toString()]
    }

    suspend fun removeInstanceBindings(context: Context, appWidgetIds: IntArray) {
        context.glanceCanvasDataStore.edit { prefs ->
            val bindings = decodeStringMap(prefs[instanceBindingsKey]).toMutableMap()
            appWidgetIds.forEach { bindings.remove(it.toString()) }
            prefs[instanceBindingsKey] = mapJson.encodeToString(stringMapSerializer, bindings)
        }
    }

    suspend fun saveFirebaseDbUrl(context: Context, url: String) {
        context.glanceCanvasDataStore.edit { prefs ->
            prefs[firebaseDbUrlKey] = url.trim()
        }
    }

    suspend fun getFirebaseDbUrl(context: Context): String {
        val stored = context.glanceCanvasDataStore.data.first()[firebaseDbUrlKey]
        return stored ?: DEFAULT_FIREBASE_DB_URL
    }

    suspend fun saveFirebaseAuthToken(context: Context, token: String) {
        context.glanceCanvasDataStore.edit { prefs ->
            prefs[firebaseAuthTokenKey] = token.trim()
        }
    }

    suspend fun getFirebaseAuthToken(context: Context): String {
        return context.glanceCanvasDataStore.data.first()[firebaseAuthTokenKey].orEmpty()
    }

    suspend fun saveFcmToken(context: Context, token: String) {
        context.glanceCanvasDataStore.edit { prefs ->
            prefs[fcmTokenKey] = token
        }
    }

    suspend fun getFcmToken(context: Context): String? {
        return context.glanceCanvasDataStore.data.first()[fcmTokenKey]
    }

    private fun decodeStringMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            mapJson.decodeFromString(stringMapSerializer, raw)
        }.getOrDefault(emptyMap())
    }

    private fun decodeNestedMap(raw: String?): Map<String, Map<String, String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            mapJson.decodeFromString(nestedStringMapSerializer, raw)
        }.getOrDefault(emptyMap())
    }
}
