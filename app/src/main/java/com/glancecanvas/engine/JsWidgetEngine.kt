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
        val initialState: Map<String, String>,
        val sandboxMs: Long = 0L,
        val evalMs: Long = 0L
    ) : JsResponsiveRenderResult()

    data class Error(val message: String) : JsResponsiveRenderResult()
}

sealed class JsActionRenderResult {
    data class Success(
        val nextState: Map<String, String>,
        val trees: Map<String, UiNode>,
        val sandboxMs: Long = 0L,
        val evalMs: Long = 0L
    ) : JsActionRenderResult()

    data class Error(val message: String) : JsActionRenderResult()
}

/**
 * High-performance sandboxed V8 JavaScript widget runtime.
 *
 * Optimizations:
 * - Keeps a process-scoped, Mutex-guarded warm [JavaScriptSandbox] AND warm [JavaScriptIsolate]
 *   with [JsRuntimePrelude.CODE] pre-loaded once (avoiding cold V8 boot + prelude re-parsing on
 *   every interactive tap).
 * - Automatically recovers if the isolated V8 process dies or disconnects.
 * - Collapses `onAction(ctx, act)` + responsive `render(ctx)` into a single V8 round-trip via
 *   [runActionAndRenderResponsive] so home-screen taps avoid double-evaluation.
 * - Falls back to headless `WebView.evaluateJavascript` if the isolated sandbox service cannot bind.
 */
object JsWidgetEngine {

    private val sandboxMutex = Mutex()
    private val isolateMutex = Mutex()
    private val webViewMutex = Mutex()

    @Volatile
    private var sharedSandbox: JavaScriptSandbox? = null

    @Volatile
    private var warmIsolate: JavaScriptIsolate? = null

    private data class EvalOutcome(
        val result: Result<String>,
        val sandboxMs: Long,
        val evalMs: Long
    )

    private suspend fun getSandbox(context: Context, forceReconnect: Boolean = false): JavaScriptSandbox? {
        if (!JavaScriptSandbox.isSupported()) return null
        if (!forceReconnect) {
            sharedSandbox?.let { return it }
        }
        return sandboxMutex.withLock {
            if (forceReconnect) {
                runCatching { warmIsolate?.close() }
                warmIsolate = null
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

    /**
     * Returns a warm [JavaScriptIsolate] with [JsRuntimePrelude.CODE] already parsed and compiled.
     * Must be called while holding [isolateMutex].
     */
    private suspend fun getOrCreateWarmIsolate(
        sandbox: JavaScriptSandbox,
        forceRecreate: Boolean = false
    ): JavaScriptIsolate? {
        if (!forceRecreate) {
            warmIsolate?.let { return it }
        } else {
            runCatching { warmIsolate?.close() }
            warmIsolate = null
        }

        return runCatching {
            val iso = sandbox.createIsolate()
            val preludeOk = withTimeoutOrNull(3_000L) {
                iso.evaluateJavaScriptAsync(JsRuntimePrelude.CODE).awaitFuture()
                true
            } ?: false
            if (!preludeOk) {
                runCatching { iso.close() }
                null
            } else {
                warmIsolate = iso
                iso
            }
        }.getOrNull()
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
        val radii = WidgetRadii.resolve(context)
        val ctxJson = JSONObject().apply {
            put("now", System.currentTimeMillis())
            put("timeZone", TimeZone.getDefault().id)
            put("locale", Locale.getDefault().toLanguageTag())
            put("width", widthDp)
            put("height", heightDp)
            put("size", sizeClass)
            put("fontScale", fontScale.toDouble())
            put("cornerRadius", radii.outerDp)
            put("innerRadius", radii.innerDp)
            put("state", JSONObject(state))
            put("data", JSONObject(data))
        }.toString()

        val bodyCode = """
            (function() {
              var widget = null;
              $script
              ;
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
              __glcSetCtx(ctx);
              const tree = widget.render(ctx);
              if (!tree || typeof tree !== "object" || !tree.type) {
                throw new Error("widget.render(ctx) must return a UI node (Surface, Column, Row, Box, etc.)");
              }
              __glc_out = JSON.stringify({ root: tree, initialState: initState });
              return __glc_out;
            })();
        """.trimIndent()

        val outcome = evaluateWithWarmIsolateOrFallback(context, bodyCode)
        return@withContext outcome.result.fold(
            onSuccess = { jsonStr ->
                runCatching {
                    val envelope = JSONObject(jsonStr)
                    val rootJson = envelope.getJSONObject("root").toString()
                    val initMap = parseStringMap(envelope.optJSONObject("initialState"))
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
     * Evaluates `widget.render(ctx)` for all 5 responsive size buckets (`compact`, `strip`,
     * `small`, `wide`, `large`) in a single warm V8 invocation.
     */
    suspend fun renderResponsive(
        context: Context,
        script: String,
        state: Map<String, String>,
        data: Map<String, String>
    ): JsResponsiveRenderResult = withContext(Dispatchers.Default) {
        val baseCtxJson = buildBaseCtxJson(context, state, data)

        val bodyCode = """
            (function() {
              var widget = null;
              $script
              ;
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
                __glcSetCtx(ctx);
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

        val outcome = evaluateWithWarmIsolateOrFallback(context, bodyCode)
        return@withContext outcome.result.fold(
            onSuccess = { jsonStr ->
                runCatching {
                    val envelope = JSONObject(jsonStr)
                    val decodedTrees = decodeTreesMap(envelope.getJSONObject("trees"))
                    val initMap = parseStringMap(envelope.optJSONObject("initialState"))
                    JsResponsiveRenderResult.Success(
                        trees = decodedTrees,
                        initialState = initMap,
                        sandboxMs = outcome.sandboxMs,
                        evalMs = outcome.evalMs
                    )
                }.getOrElse { err ->
                    JsResponsiveRenderResult.Error("Tree decode error: ${err.message}")
                }
            },
            onFailure = { err ->
                JsResponsiveRenderResult.Error(err.message ?: "JS execution error")
            }
        )
    }

    /**
     * Collapses `widget.onAction(ctx, act)` + state merge + responsive `widget.render(updatedCtx)`
     * into ONE single warm V8 round-trip, eliminating double-evaluation on interactive taps.
     */
    suspend fun runActionAndRenderResponsive(
        context: Context,
        script: String,
        currentState: Map<String, String>,
        data: Map<String, String>,
        actionName: String,
        actionPayload: String
    ): JsActionRenderResult = withContext(Dispatchers.Default) {
        val baseCtxJson = buildBaseCtxJson(context, currentState, data)
        val actionJson = JSONObject().apply {
            put("name", actionName)
            put("payload", actionPayload)
        }.toString()

        val bodyCode = """
            (function() {
              var widget = null;
              $script
              ;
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
              const merged = Object.assign({}, initState, baseCtx.state);
              const actCtx = Object.assign({}, baseCtx, { state: Object.assign({}, merged) });
              const act = $actionJson;
              let next = merged;
              if (typeof widget.onAction === "function") {
                const res = widget.onAction(actCtx, act);
                if (res && typeof res === "object") {
                  next = Object.assign({}, merged, res);
                }
              }
              const nextState = {};
              for (const [k, v] of Object.entries(next)) {
                nextState[k] = String(v);
              }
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
                  state: Object.assign({}, nextState)
                });
                __glcSetCtx(ctx);
                const tree = widget.render(ctx);
                if (!tree || typeof tree !== "object" || !tree.type) {
                  throw new Error("widget.render(ctx) must return a UI node (Surface, Column, Row, Box, etc.)");
                }
                trees[p.key] = tree;
              }
              __glc_out = JSON.stringify({ state: nextState, trees: trees });
              return __glc_out;
            })();
        """.trimIndent()

        val outcome = evaluateWithWarmIsolateOrFallback(context, bodyCode)
        return@withContext outcome.result.fold(
            onSuccess = { jsonStr ->
                runCatching {
                    val envelope = JSONObject(jsonStr)
                    val nextState = parseStringMap(envelope.getJSONObject("state"))
                    val decodedTrees = decodeTreesMap(envelope.getJSONObject("trees"))
                    JsActionRenderResult.Success(
                        nextState = nextState,
                        trees = decodedTrees,
                        sandboxMs = outcome.sandboxMs,
                        evalMs = outcome.evalMs
                    )
                }.getOrElse { err ->
                    JsActionRenderResult.Error("Tree decode error: ${err.message}")
                }
            },
            onFailure = { err ->
                JsActionRenderResult.Error(err.message ?: "JS execution error")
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
        val baseCtxJson = buildBaseCtxJson(context, currentState, data)
        val actionJson = JSONObject().apply {
            put("name", actionName)
            put("payload", actionPayload)
        }.toString()

        val bodyCode = """
            (function() {
              var widget = null;
              $script
              ;
              const ctx = $baseCtxJson;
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
              __glc_out = JSON.stringify(out);
              return __glc_out;
            })();
        """.trimIndent()

        val outcome = evaluateWithWarmIsolateOrFallback(context, bodyCode)
        outcome.result.getOrNull()?.let { jsonStr ->
            runCatching { parseStringMap(JSONObject(jsonStr)) }.getOrNull()
        }
    }

    internal fun classifySize(widthDp: Int, heightDp: Int): String = when {
        heightDp < 100 && widthDp >= 210 -> "strip"
        widthDp < 110 || heightDp < 100 -> "compact"
        widthDp >= 210 && heightDp >= 210 -> "large"
        widthDp >= 210 -> "wide"
        else -> "small"
    }

    private fun buildBaseCtxJson(
        context: Context,
        state: Map<String, String>,
        data: Map<String, String>
    ): String {
        val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.5f)
        val radii = WidgetRadii.resolve(context)
        return JSONObject().apply {
            put("now", System.currentTimeMillis())
            put("timeZone", TimeZone.getDefault().id)
            put("locale", Locale.getDefault().toLanguageTag())
            put("fontScale", fontScale.toDouble())
            put("cornerRadius", radii.outerDp)
            put("innerRadius", radii.innerDp)
            put("state", JSONObject(state))
            put("data", JSONObject(data))
        }.toString()
    }

    private fun decodeTreesMap(treesObj: JSONObject): Map<String, UiNode> {
        val decodedTrees = linkedMapOf<String, UiNode>()
        val treeKeys = treesObj.keys()
        while (treeKeys.hasNext()) {
            val key = treeKeys.next()
            val nodeJson = treesObj.getJSONObject(key).toString()
            decodedTrees[key] = BlueprintJson.decodeFromString(UiNode.serializer(), nodeJson)
        }
        return decodedTrees
    }

    private fun parseStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k, "")
        }
        return map
    }

    private suspend fun evaluateWithWarmIsolateOrFallback(
        context: Context,
        bodyCode: String
    ): EvalOutcome {
        val sandboxStart = System.currentTimeMillis()
        val firstSandbox = getSandbox(context, forceReconnect = false)
        var sandboxMs = System.currentTimeMillis() - sandboxStart

        if (firstSandbox != null) {
            val evalStart = System.currentTimeMillis()
            val firstAttempt = evaluateInWarmIsolate(firstSandbox, bodyCode, forceRecreate = false)
            var evalMs = System.currentTimeMillis() - evalStart
            if (firstAttempt.isSuccess) {
                return EvalOutcome(firstAttempt, sandboxMs, evalMs)
            }

            // If this is a genuine JS user script error (not a dead isolate/sandbox), return immediately
            val errMsg = firstAttempt.exceptionOrNull()?.message.orEmpty()
            val isJsUserError = errMsg.contains("Error:", ignoreCase = false) &&
                !errMsg.contains("dead", ignoreCase = true) &&
                !errMsg.contains("closed", ignoreCase = true) &&
                !errMsg.contains("terminated", ignoreCase = true)
            if (isJsUserError) {
                return EvalOutcome(firstAttempt, sandboxMs, evalMs)
            }

            // Recover dead sandbox / terminated isolate once and retry
            val reconnectStart = System.currentTimeMillis()
            val reconnected = getSandbox(context, forceReconnect = true)
            sandboxMs += System.currentTimeMillis() - reconnectStart
            if (reconnected != null) {
                val retryEvalStart = System.currentTimeMillis()
                val retryAttempt = evaluateInWarmIsolate(reconnected, bodyCode, forceRecreate = true)
                evalMs = System.currentTimeMillis() - retryEvalStart
                if (retryAttempt.isSuccess) {
                    return EvalOutcome(retryAttempt, sandboxMs, evalMs)
                }
            }
        }

        // Fallback: Headless WebView V8 evaluation (with prelude prepended)
        val fallbackStart = System.currentTimeMillis()
        val fullCode = JsRuntimePrelude.CODE + "\n;\n" + bodyCode
        val fallbackResult = evaluateInWebViewFallback(context, fullCode)
        val fallbackEvalMs = System.currentTimeMillis() - fallbackStart
        return EvalOutcome(fallbackResult, sandboxMs, fallbackEvalMs)
    }

    private suspend fun evaluateInWarmIsolate(
        sandbox: JavaScriptSandbox,
        bodyCode: String,
        forceRecreate: Boolean
    ): Result<String> = isolateMutex.withLock {
        val isolate = getOrCreateWarmIsolate(sandbox, forceRecreate = forceRecreate)
            ?: return@withLock Result.failure(IllegalStateException("Failed to initialize warm JS isolate"))

        return@withLock try {
            val wrapped = "var __glc_out = \"\";\n$bodyCode"
            withTimeoutOrNull(4_000L) {
                runCatching {
                    isolate.evaluateJavaScriptAsync(wrapped).awaitFuture()
                }
            } ?: run {
                // Timed-out isolate may be stuck; drop it so next call gets a clean one
                runCatching { isolate.close() }
                warmIsolate = null
                Result.failure(IllegalStateException("JS isolate timed out"))
            }
        } catch (t: Throwable) {
            runCatching { isolate.close() }
            warmIsolate = null
            sharedSandbox = null
            Result.failure(t)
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
