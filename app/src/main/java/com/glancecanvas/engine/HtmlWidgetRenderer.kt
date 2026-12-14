package com.glancecanvas.engine

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.toArgb
import com.glancecanvas.schema.WidgetBlueprint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object HtmlWidgetRenderer {

    private const val MAX_RENDER_PIXELS = 900_000

    /**
     * Renders an HTML/CSS/SVG blueprint off-screen into a crisp software ARGB_8888 Bitmap and
     * persists it in [ImageCache] so Glance widgets and the repo gallery can display it instantly.
     */
    suspend fun renderToCache(
        context: Context,
        widgetId: String,
        blueprint: WidgetBlueprint,
        data: Map<String, String>
    ): Bitmap? {
        val rawHtml = blueprint.html ?: return null
        val resolvedHtml = BindingResolver.resolveTokens(rawHtml, data)
        val cssVars = buildMaterialYouCssVariables(context)
        val fullDocument = wrapHtmlDocument(resolvedHtml, cssVars, blueprint.widthDp, blueprint.heightDp)

        val (widthPx, heightPx) = computeRenderSizePx(
            context = context,
            widthDp = blueprint.widthDp,
            heightDp = blueprint.heightDp
        )

        val bitmap = renderHtmlOnMainThread(context, fullDocument, widthPx, heightPx)
        if (bitmap != null) {
            ImageCache.saveRenderedWidgetBitmap(context, widgetId, bitmap)
        }
        return bitmap
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun renderHtmlOnMainThread(
        context: Context,
        htmlDocument: String,
        widthPx: Int,
        heightPx: Int
    ): Bitmap? = withContext(Dispatchers.Main) {
        val appContext = context.applicationContext
        var webView: WebView? = null
        try {
            webView = WebView(appContext).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    loadsImagesAutomatically = true
                    blockNetworkImage = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
            }

            val pageFinished = CompletableDeferred<Unit>()
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!pageFinished.isCompleted) pageFinished.complete(Unit)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true && !pageFinished.isCompleted) {
                        pageFinished.complete(Unit)
                    }
                }
            }

            val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
            webView.measure(widthSpec, heightSpec)
            webView.layout(0, 0, widthPx, heightPx)

            webView.loadDataWithBaseURL(
                "https://glancecanvas.local/",
                htmlDocument,
                "text/html",
                "UTF-8",
                null
            )

            withTimeoutOrNull(6_000L) {
                pageFinished.await()
            }
            // Allow CSS layout, SVG paint, and inline JS animations/charts to settle.
            delay(220L)

            webView.measure(widthSpec, heightSpec)
            webView.layout(0, 0, widthPx, heightPx)

            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            webView.draw(canvas)
            bitmap
        } catch (_: Throwable) {
            null
        } finally {
            runCatching {
                webView?.stopLoading()
                webView?.destroy()
            }
        }
    }

    internal fun computeRenderSizePx(
        context: Context,
        widthDp: Int,
        heightDp: Int
    ): Pair<Int, Int> {
        val safeW = widthDp.coerceIn(80, 640)
        val safeH = heightDp.coerceIn(60, 640)
        val density = context.resources.displayMetrics.density.coerceIn(2f, 3f)

        var pxW = (safeW * density).toInt()
        var pxH = (safeH * density).toInt()

        val total = pxW.toLong() * pxH.toLong()
        if (total > MAX_RENDER_PIXELS) {
            val factor = kotlin.math.sqrt(MAX_RENDER_PIXELS.toDouble() / total.toDouble())
            pxW = (pxW * factor).toInt().coerceAtLeast(120)
            pxH = (pxH * factor).toInt().coerceAtLeast(90)
        }
        return pxW to pxH
    }

    internal fun wrapHtmlDocument(
        bodyOrDoc: String,
        cssVarsBlock: String,
        widthDp: Int,
        heightDp: Int
    ): String {
        val trimmed = bodyOrDoc.trim()
        val baseStyle = """
            <style>
            $cssVarsBlock
            *, *::before, *::after { box-sizing: border-box; }
            html, body {
              width: ${widthDp}px;
              height: ${heightDp}px;
              margin: 0;
              padding: 0;
              overflow: hidden;
              background: transparent;
              -webkit-font-smoothing: antialiased;
            }
            </style>
        """.trimIndent()

        val viewportMeta =
            """<meta name="viewport" content="width=${widthDp}, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">"""

        val lower = trimmed.lowercase()
        return if (lower.contains("<html") || lower.contains("<!doctype")) {
            val headIdx = lower.indexOf("<head>")
            if (headIdx != -1) {
                trimmed.substring(0, headIdx + 6) + "\n$viewportMeta\n$baseStyle\n" + trimmed.substring(headIdx + 6)
            } else {
                "$viewportMeta\n$baseStyle\n$trimmed"
            }
        } else {
            """
            <!DOCTYPE html>
            <html>
            <head>
            <meta charset="utf-8">
            $viewportMeta
            $baseStyle
            </head>
            <body>
            $trimmed
            </body>
            </html>
            """.trimIndent()
        }
    }

    private fun buildMaterialYouCssVariables(context: Context): String {
        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val scheme = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            isDark -> darkColorScheme()
            else -> lightColorScheme()
        }

        fun hex(color: androidx.compose.ui.graphics.Color): String {
            val rgb = color.toArgb() and 0x00FFFFFF
            return String.format("#%06X", rgb)
        }

        return """
            :root {
              --m3-primary: ${hex(scheme.primary)};
              --m3-on-primary: ${hex(scheme.onPrimary)};
              --m3-primary-container: ${hex(scheme.primaryContainer)};
              --m3-on-primary-container: ${hex(scheme.onPrimaryContainer)};
              --m3-secondary: ${hex(scheme.secondary)};
              --m3-on-secondary: ${hex(scheme.onSecondary)};
              --m3-secondary-container: ${hex(scheme.secondaryContainer)};
              --m3-on-secondary-container: ${hex(scheme.onSecondaryContainer)};
              --m3-tertiary: ${hex(scheme.tertiary)};
              --m3-on-tertiary: ${hex(scheme.onTertiary)};
              --m3-tertiary-container: ${hex(scheme.tertiaryContainer)};
              --m3-on-tertiary-container: ${hex(scheme.onTertiaryContainer)};
              --m3-surface: ${hex(scheme.surface)};
              --m3-surface-container-low: ${hex(scheme.surfaceContainerLow)};
              --m3-surface-container: ${hex(scheme.surfaceContainer)};
              --m3-surface-container-high: ${hex(scheme.surfaceContainerHigh)};
              --m3-surface-container-highest: ${hex(scheme.surfaceContainerHighest)};
              --m3-on-surface: ${hex(scheme.onSurface)};
              --m3-on-surface-variant: ${hex(scheme.onSurfaceVariant)};
              --m3-outline: ${hex(scheme.outline)};
            }
        """.trimIndent()
    }
}
