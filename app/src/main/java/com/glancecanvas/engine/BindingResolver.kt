package com.glancecanvas.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.glancecanvas.schema.DataSource
import com.jayway.jsonpath.JsonPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

object BindingResolver {

    private val tokenRegex = Regex("""\{\{\s*([a-zA-Z0-9_.-]+)\s*\}\}""")

    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    suspend fun resolveAll(
        context: Context,
        dataSources: List<DataSource>,
        previousCache: Map<String, String> = emptyMap()
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val resolved = previousCache.toMutableMap()

        for (source in dataSources) {
            when (source) {
                is DataSource.DeviceBattery -> {
                    val (pct, charging) = readBattery(context)
                    resolved[source.key] = pct.toString()
                    resolved["${source.key}_state"] = if (charging) "CHARGING" else "BATTERY"
                }

                is DataSource.CurrentTime -> {
                    resolved[source.key] = formatCurrentTime(source.pattern)
                }

                is DataSource.StaticValue -> {
                    resolved[source.key] = source.value
                }

                is DataSource.HttpGet -> {
                    val fetched = fetchHttpJsonPath(source)
                    if (fetched != null) {
                        resolved[source.key] = fetched
                    } else if (!resolved.containsKey(source.key)) {
                        resolved[source.key] = "--"
                    }
                }
            }
        }

        resolved
    }

    fun resolveTokens(template: String, data: Map<String, String>): String {
        if (!template.contains("{{")) return template
        return tokenRegex.replace(template) { match ->
            val key = match.groupValues[1]
            data[key] ?: ""
        }
    }

    fun resolveFloat(template: String, data: Map<String, String>): Float {
        val resolved = resolveTokens(template, data).trim().removeSuffix("%")
        return resolved.toFloatOrNull() ?: 0f
    }

    suspend fun executeHttpPost(url: String, body: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val request = Request.Builder()
                .url(url)
                .post(body.toRequestBody(mediaType))
                .build()
            httpClient.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        }.getOrDefault(false)
    }

    private fun readBattery(context: Context): Pair<Int, Boolean> {
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val capacity = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 }

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val fallbackPct = if (level >= 0 && scale > 0) (level * 100) / scale else 0

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = batteryManager?.isCharging == true ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        return (capacity ?: fallbackPct) to isCharging
    }

    private fun formatCurrentTime(pattern: String): String {
        return runCatching {
            LocalDateTime.now().format(DateTimeFormatter.ofPattern(pattern))
        }.getOrElse {
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        }
    }

    private fun fetchHttpJsonPath(source: DataSource.HttpGet): String? {
        return runCatching {
            val requestBuilder = Request.Builder().url(source.url)
            source.headers.forEach { (k, v) -> requestBuilder.addHeader(k, v) }
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                extractJsonPath(body, source.jsonPath)
            }
        }.getOrNull()
    }

    internal fun extractJsonPath(jsonBody: String, jsonPath: String): String? {
        return runCatching {
            val value: Any? = JsonPath.read(jsonBody, jsonPath)
            when (value) {
                null -> null
                is Number -> {
                    val d = value.toDouble()
                    if (d % 1.0 == 0.0) d.toLong().toString() else value.toString()
                }
                else -> value.toString()
            }
        }.getOrNull()
    }
}
