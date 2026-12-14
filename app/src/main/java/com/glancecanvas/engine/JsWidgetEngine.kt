package com.glancecanvas.engine

import android.content.Context
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.UiNode
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class JsRenderResult {
    data class Success(val root: UiNode, val initialState: Map<String, String>) : JsRenderResult()
    data class Error(val message: String) : JsRenderResult()
}

/**
 * Sandboxed V8 JavaScript widget runtime powered by AndroidX JavaScriptEngine.
 * Executes Compose-style JS widgets (`widget = { initialState, render(ctx), onAction(ctx, action) }`)
 * off the main thread and returns a native [UiNode] tree for Jetpack Glance & Compose.
 */
object JsWidgetEngine {

    private val sandboxMutex = Mutex()

    @Volatile
    private var sharedSandbox: JavaScriptSandbox? = null

    private suspend fun getSandbox(context: Context): JavaScriptSandbox? {
        if (!JavaScriptSandbox.isSupported()) return null
        sharedSandbox?.let { return it }
        return sandboxMutex.withLock {
            sharedSandbox?.let { return it }
            runCatching {
                JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext)
                    .awaitFuture()
                    .also { sharedSandbox = it }
            }.getOrNull()
        }
    }

    suspend fun render(
        context: Context,
        script: String,
        widthDp: Int,
        heightDp: Int,
        state: Map<String, String>,
        data: Map<String, String>
    ): JsRenderResult = withContext(Dispatchers.Default) {
        val sandbox = getSandbox(context)
            ?: return@withContext JsRenderResult.Error("AndroidX JavaScriptSandbox is unavailable on this device")

        val sizeClass = classifySize(widthDp, heightDp)
        val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.5f)
        val ctxJson = JSONObject().apply {
            put("now", System.currentTimeMillis())
            put("timeZone", TimeZone.getDefault().id)
            put("locale", Locale.getDefault().toLanguageTag())
            put("width", widthDp)
            put("height", heightDp)
            put("size", sizeClass)
            put("fontScale", fontScale.toDouble())
            put("state", JSONObject(state))
            put("data", JSONObject(data))
        }.toString()

        val fullCode = buildString {
            append(JsRuntimePrelude.CODE)
            append("\n;\n")
            append(script)
            append("\n;\n")
            append(
                """
                (function() {
                  if (!widget || typeof widget.render !== "function") {
                    throw new Error("Widget script must define widget = { render(ctx) { ... } }");
                  }
                  const ctx = $ctxJson;
                  const initState = {};
                  if (widget.initialState && typeof widget.initialState === "object") {
                    for (const [k, v] of Object.entries(widget.initialState)) {
                      initState[k] = String(v);
                    }
                  }
                  ctx.state = Object.assign({}, initState, ctx.state);
                  const tree = widget.render(ctx);
                  if (!tree || typeof tree !== "object" || !tree.type) {
                    throw new Error("widget.render(ctx) must return a UI node (Surface, Column, Row, Box, etc.)");
                  }
                  return JSON.stringify({ root: tree, initialState: initState });
                })();
                """.trimIndent()
            )
        }

        val rawOutput = evaluateInIsolate(sandbox, fullCode)
            ?: return@withContext JsRenderResult.Error("JS widget timed out")

        return@withContext rawOutput.fold(
            onSuccess = { jsonStr ->
                runCatching {
                    val envelope = JSONObject(jsonStr)
                    val rootJson = envelope.getJSONObject("root").toString()
                    val initObj = envelope.optJSONObject("initialState")
                    val initMap = mutableMapOf<String, String>()
                    if (initObj != null) {
                        val keys = initObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            initMap[k] = initObj.optString(k, "")
                        }
                    }
                    val rootNode = BlueprintJson.decodeFromString(UiNode.serializer(), rootJson)
                    JsRenderResult.Success(rootNode, initMap)
                }.getOrElse { err ->
                    JsRenderResult.Error("Tree decode error: ${err.message}")
                }
            },
            onFailure = { err ->
                JsRenderResult.Error(err.message ?: "JS execution error")
            }
        )
    }

    suspend fun runAction(
        context: Context,
        script: String,
        currentState: Map<String, String>,
        data: Map<String, String>,
        actionName: String,
        actionPayload: String
    ): Map<String, String>? = withContext(Dispatchers.Default) {
        val sandbox = getSandbox(context) ?: return@withContext null

        val ctxJson = JSONObject().apply {
            put("now", System.currentTimeMillis())
            put("timeZone", TimeZone.getDefault().id)
            put("locale", Locale.getDefault().toLanguageTag())
            put("state", JSONObject(currentState))
            put("data", JSONObject(data))
        }.toString()

        val actionJson = JSONObject().apply {
            put("name", actionName)
            put("payload", actionPayload)
        }.toString()

        val fullCode = buildString {
            append(JsRuntimePrelude.CODE)
            append("\n;\n")
            append(script)
            append("\n;\n")
            append(
                """
                (function() {
                  const ctx = $ctxJson;
                  const initState = {};
                  if (widget && widget.initialState && typeof widget.initialState === "object") {
                    for (const [k, v] of Object.entries(widget.initialState)) {
                      initState[k] = String(v);
                    }
                  }
                  const merged = Object.assign({}, initState, ctx.state);
                  ctx.state = merged;
                  const act = $actionJson;
                  let next = merged;
                  if (widget && typeof widget.onAction === "function") {
                    const res = widget.onAction(ctx, act);
                    if (res && typeof res === "object") {
                      next = Object.assign({}, merged, res);
                    }
                  }
                  const out = {};
                  for (const [k, v] of Object.entries(next)) {
                    out[k] = String(v);
                  }
                  return JSON.stringify(out);
                })();
                """.trimIndent()
            )
        }

        val rawOutput = evaluateInIsolate(sandbox, fullCode) ?: return@withContext null
        rawOutput.getOrNull()?.let { jsonStr ->
            runCatching {
                val obj = JSONObject(jsonStr)
                val map = mutableMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = obj.optString(k, "")
                }
                map
            }.getOrNull()
        }
    }

    internal fun classifySize(widthDp: Int, heightDp: Int): String = when {
        widthDp >= 240 && heightDp >= 220 -> "large"
        widthDp >= 240 -> "wide"
        else -> "small"
    }

    private suspend fun evaluateInIsolate(
        sandbox: JavaScriptSandbox,
        code: String
    ): Result<String>? {
        var isolate: JavaScriptIsolate? = null
        return try {
            isolate = sandbox.createIsolate()
            withTimeoutOrNull(4_000L) {
                runCatching {
                    isolate.evaluateJavaScriptAsync(code).awaitFuture()
                }
            }
        } catch (t: Throwable) {
            // Reset sandbox if the remote isolate process crashed
            if (t.message?.contains("dead", ignoreCase = true) == true) {
                sharedSandbox = null
            }
            Result.failure(t)
        } finally {
            runCatching { isolate?.close() }
        }
    }

    private suspend fun <T> ListenableFuture<T>.awaitFuture(): T =
        suspendCancellableCoroutine { cont ->
            addListener(
                {
                    try {
                        if (cont.isActive) cont.resume(get())
                    } catch (e: Throwable) {
                        if (cont.isActive) cont.resumeWithException(e.cause ?: e)
                    }
                },
                Runnable::run
            )
            cont.invokeOnCancellation { cancel(true) }
        }
}
