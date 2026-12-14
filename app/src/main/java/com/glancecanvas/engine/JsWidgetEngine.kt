package com.glancecanvas.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.UiNode
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class JsRenderResult {
    data class Success(val root: UiNode, val initialState: Map<String, String>) : JsRenderResult()
    data class Error(val message: String) : JsRenderResult()
}

sealed class JsResponsiveRenderResult {
    data class Success(
        val trees: Map<String, UiNode>,
        val initialState: Map<String, String>
    ) : JsResponsiveRenderResult()

    data class Error(val message: String) : JsResponsiveRenderResult()
}

/**
 * Sandboxed V8 JavaScript widget runtime.
 * Primary engine: AndroidX JavaScriptEngine (isolated off-main-thread V8 process) with automatic
 * dead-sandbox recovery.
 * Fallback engine: Headless WebView.evaluateJavascript (same V8 + Intl engine) whenever the
 * isolated sandbox service cannot bind (e.g. background broadcast receiver or OEM restriction).
 */
object JsWidgetEngine {

    private val sandboxMutex = Mutex()
    private val webViewMutex = Mutex()

    @Volatile
    private var sharedSandbox: JavaScriptSandbox? = null

    private suspend fun getSandbox(context: Context, forceReconnect: Boolean = false): JavaScriptSandbox? {
        if (!JavaScriptSandbox.isSupported()) return null
        if (!forceReconnect) {
            sharedSandbox?.let { return it }
        }
        return sandboxMutex.withLock {
            if (forceReconnect) {
                runCatching { sharedSandbox?.close() }
                sharedSandbox = null
            } else {
                sharedSandbox?.let { return it }
            }
            withTimeoutOrNull(3_000L) {
                runCatching {
                    JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext)
                        .awaitFuture()
                        .also { sharedSandbox = it }
                }.getOrNull()
            }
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
                """.trimIndent().replace(
                    "return JSON.stringify({ root: tree, initialState: initState });\n})();",
                    "__glc_out = JSON.stringify({ root: tree, initialState: initState });\n  return __glc_out;\n})();"
                )
            )
        }

        val rawOutput = evaluateWithFallback(context, fullCode)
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

    /**
     * Evaluates `widget.render(ctx)` for all 3 responsive size buckets (`small`, `wide`, `large`)
     * in a single V8 invocation so Jetpack Glance `SizeMode.Responsive` can hand Android a
     * pre-rendered `RemoteViews(Map<SizeF, RemoteViews>)` for 0ms instant launcher resizing.
     */
    suspend fun renderResponsive(
        context: Context,
        script: String,
        state: Map<String, String>,
        data: Map<String, String>
    ): JsResponsiveRenderResult = withContext(Dispatchers.Default) {
        val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.5f)
        val baseCtxJson = JSONObject().apply {
            put("now", System.currentTimeMillis())
            put("timeZone", TimeZone.getDefault().id)
            put("locale", Locale.getDefault().toLanguageTag())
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
                  const baseCtx = $baseCtxJson;
                  const initState = {};
                  if (widget.initialState && typeof widget.initialState === "object") {
                    for (const [k, v] of Object.entries(widget.initialState)) {
                      initState[k] = String(v);
                    }
                  }
                  const mergedState = Object.assign({}, initState, baseCtx.state);
                  const presets = [
                    { key: "compact", width: 72,  height: 72,  size: "compact" },
                    { key: "strip",   width: 320, height: 68,  size: "strip" },
                    { key: "small",   width: 160, height: 160, size: "small" },
                    { key: "wide",    width: 320, height: 160, size: "wide" },
                    { key: "large",   width: 320, height: 300, size: "large" }
                  ];
                  const trees = {};
                  for (const p of presets) {
                    const ctx = Object.assign({}, baseCtx, {
                      width: p.width,
                      height: p.height,
                      size: p.size,
                      state: Object.assign({}, mergedState)
                    });
                    const tree = widget.render(ctx);
                    if (!tree || typeof tree !== "object" || !tree.type) {
                      throw new Error("widget.render(ctx) must return a UI node (Surface, Column, Row, Box, etc.)");
                    }
                    trees[p.key] = tree;
                  }
                  __glc_out = JSON.stringify({ trees: trees, initialState: initState });
                  return __glc_out;
                })();
                """.trimIndent()
            )
        }

        val rawOutput = evaluateWithFallback(context, fullCode)
        return@withContext rawOutput.fold(
            onSuccess = { jsonStr ->
                runCatching {
                    val envelope = JSONObject(jsonStr)
                    val treesObj = envelope.getJSONObject("trees")
                    val decodedTrees = linkedMapOf<String, UiNode>()
                    val treeKeys = treesObj.keys()
                    while (treeKeys.hasNext()) {
                        val key = treeKeys.next()
                        val nodeJson = treesObj.getJSONObject(key).toString()
                        decodedTrees[key] = BlueprintJson.decodeFromString(UiNode.serializer(), nodeJson)
                    }
                    val initObj = envelope.optJSONObject("initialState")
                    val initMap = mutableMapOf<String, String>()
                    if (initObj != null) {
                        val keys = initObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            initMap[k] = initObj.optString(k, "")
                        }
                    }
                    JsResponsiveRenderResult.Success(decodedTrees, initMap)
                }.getOrElse { err ->
                    JsResponsiveRenderResult.Error("Tree decode error: ${err.message}")
                }
            },
            onFailure = { err ->
                JsResponsiveRenderResult.Error(err.message ?: "JS execution error")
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
                """.trimIndent().replace(
                    "return JSON.stringify(out);\n})();",
                    "__glc_out = JSON.stringify(out);\n  return __glc_out;\n})();"
                )
            )
        }

        val rawOutput = evaluateWithFallback(context, fullCode)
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
        heightDp < 100 && widthDp >= 210 -> "strip"
        widthDp < 110 || heightDp < 100 -> "compact"
        widthDp >= 210 && heightDp >= 210 -> "large"
        widthDp >= 210 -> "wide"
        else -> "small"
    }

    private suspend fun evaluateWithFallback(context: Context, code: String): Result<String> {
        // 1. Primary: AndroidX JavaScriptSandbox (isolated V8)
        val firstSandbox = getSandbox(context, forceReconnect = false)
        if (firstSandbox != null) {
            val firstAttempt = evaluateInIsolate(firstSandbox, code)
            if (firstAttempt.isSuccess) return firstAttempt

            // If the isolate/sandbox died in the background, reconnect once and retry
            val errMsg = firstAttempt.exceptionOrNull()?.message.orEmpty()
            val isJsSyntaxOrRuntimeError = errMsg.contains("Error:", ignoreCase = false) &&
                !errMsg.contains("dead", ignoreCase = true) &&
                !errMsg.contains("closed", ignoreCase = true)
            if (isJsSyntaxOrRuntimeError) {
                return firstAttempt
            }

            val reconnected = getSandbox(context, forceReconnect = true)
            if (reconnected != null) {
                val retryAttempt = evaluateInIsolate(reconnected, code)
                if (retryAttempt.isSuccess) return retryAttempt
            }
        }

        // 2. Fallback: Headless WebView V8 evaluation on Main thread
        return evaluateInWebViewFallback(context, code)
    }

    private suspend fun evaluateInIsolate(
        sandbox: JavaScriptSandbox,
        code: String
    ): Result<String> {
        var isolate: JavaScriptIsolate? = null
        return try {
            isolate = sandbox.createIsolate()
            withTimeoutOrNull(4_000L) {
                runCatching {
                    isolate.evaluateJavaScriptAsync(code).awaitFuture()
                }
            } ?: Result.failure(IllegalStateException("JS isolate timed out"))
        } catch (t: Throwable) {
            sharedSandbox = null
            Result.failure(t)
        } finally {
            runCatching { isolate?.close() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun evaluateInWebViewFallback(
        context: Context,
        code: String
    ): Result<String> = webViewMutex.withLock {
        withContext(Dispatchers.Main) {
            var webView: WebView? = null
            try {
                webView = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                }
                val wrapped = """
                    (function() {
                      try {
                        var __glc_out = "";
                        $code
                        return JSON.stringify({ ok: true, value: String(__glc_out) });
                      } catch (e) {
                        return JSON.stringify({ ok: false, error: String(e && e.message ? e.message : e) });
                      }
                    })();
                """.trimIndent()

                val deferred = CompletableDeferred<String?>()
                webView.evaluateJavascript(wrapped) { raw ->
                    if (!deferred.isCompleted) deferred.complete(raw)
                }

                val rawJson = withTimeoutOrNull(4_000L) { deferred.await() }
                    ?: return@withContext Result.failure(IllegalStateException("JS fallback timed out"))

                if (rawJson == "null") {
                    return@withContext Result.failure(IllegalStateException("JS fallback returned null"))
                }

                val unquoted = Json.decodeFromString<String>(rawJson)
                val envelope = JSONObject(unquoted)
                if (envelope.optBoolean("ok", false)) {
                    Result.success(envelope.getString("value"))
                } else {
                    Result.failure(IllegalStateException(envelope.optString("error", "JS error")))
                }
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                runCatching { webView?.destroy() }
            }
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
