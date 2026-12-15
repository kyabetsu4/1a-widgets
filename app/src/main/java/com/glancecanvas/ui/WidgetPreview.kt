package com.glancecanvas.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glancecanvas.data.BlueprintStore
import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.engine.ColorParser
import com.glancecanvas.engine.GlassSurfaceRenderer
import com.glancecanvas.engine.HtmlWidgetRenderer
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.engine.JsRenderResult
import com.glancecanvas.engine.JsWidgetEngine
import com.glancecanvas.engine.TapActionExecutor
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint
import kotlinx.coroutines.launch

enum class PreviewSizePreset(val label: String, val bucket: String, val w: Int, val h: Int) {
    COMPACT("1×1", "compact", 72, 72),
    STRIP("4×1", "strip", 320, 68),
    SMALL("2×2", "small", 160, 160),
    WIDE("4×2", "wide", 320, 160),
    LARGE("4×4", "large", 320, 300)
}

/**
 * Renders a crisp, live, INTERACTIVE native preview of any [WidgetBlueprint] inside the app.
 * - JS widgets run live in AndroidX V8 (`JsWidgetEngine`) with a 2×2 / 4×2 / 4×4 responsive switcher.
 * - Native UiNode widgets render directly in Material 3 Compose with working buttons/checkboxes/dots.
 * - Legacy HTML widgets fall back to their cached bitmap.
 */
@Composable
fun WidgetPreviewBox(
    blueprint: WidgetBlueprint,
    refreshKey: Int = 0,
    useCacheId: String? = blueprint.id,
    interactive: Boolean = true,
    onSizePresetChanged: ((PreviewSizePreset) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var preset by remember(blueprint.id) {
        val initial = when {
            blueprint.widthDp >= 240 && blueprint.heightDp >= 220 -> PreviewSizePreset.LARGE
            blueprint.widthDp >= 240 -> PreviewSizePreset.WIDE
            else -> PreviewSizePreset.SMALL
        }
        mutableStateOf(initial)
    }

    LaunchedEffect(preset, onSizePresetChanged) {
        onSizePresetChanged?.invoke(preset)
    }

    val effectiveW = if (blueprint.isJsWidget) preset.w else blueprint.widthDp
    val effectiveH = if (blueprint.isJsWidget) preset.h else blueprint.heightDp
    val aspect = (effectiveW.toFloat() / effectiveH.coerceAtLeast(1).toFloat()).coerceIn(0.65f, 4.8f)
    // Same radius the launcher applies to the real widget (system_app_widget_background_radius).
    val clipRadiusDp = blueprint.cornerRadius?.coerceIn(0, 48)
        ?: com.glancecanvas.engine.WidgetRadii.resolve(context).outerDp
    val clipShape = RoundedCornerShape(clipRadiusDp.dp)

    val persistedState by remember(useCacheId) {
        if (useCacheId != null) BlueprintStore.widgetStateFlow(context, useCacheId)
        else kotlinx.coroutines.flow.flowOf(emptyMap())
    }.collectAsState(initial = emptyMap())

    var localPreviewState by remember(blueprint.id, blueprint.initialState) {
        mutableStateOf(blueprint.initialState)
    }
    var resolvedBindings by remember(useCacheId, refreshKey, blueprint.dataSources) {
        mutableStateOf<Map<String, String>>(emptyMap())
    }

    LaunchedEffect(useCacheId, refreshKey, blueprint.dataSources) {
        val cached = if (useCacheId != null) BlueprintStore.getCachedData(context, useCacheId) else emptyMap()
        resolvedBindings = if (cached.isEmpty() && blueprint.dataSources.isNotEmpty()) {
            val localOnly = blueprint.dataSources.filterNot { it is com.glancecanvas.schema.DataSource.HttpGet }
            BindingResolver.resolveAll(context, localOnly, cached)
        } else {
            cached
        }
    }

    val activeState = remember(blueprint.initialState, persistedState, localPreviewState, useCacheId) {
        if (useCacheId != null) blueprint.initialState + persistedState
        else blueprint.initialState + localPreviewState
    }

    val mergedData = remember(activeState, resolvedBindings) {
        resolvedBindings + activeState
    }

    // Live JS widget evaluation
    var jsRenderedRoot by remember(blueprint.script, effectiveW, effectiveH) { mutableStateOf<UiNode?>(null) }
    var jsError by remember(blueprint.script, effectiveW, effectiveH) { mutableStateOf<String?>(null) }
    var jsLoading by remember(blueprint.script, effectiveW, effectiveH) { mutableStateOf(blueprint.isJsWidget) }

    LaunchedEffect(blueprint.script, effectiveW, effectiveH, activeState, resolvedBindings, refreshKey) {
        val script = blueprint.script ?: return@LaunchedEffect
        jsLoading = true
        when (
            val res = JsWidgetEngine.render(
                context = context,
                script = script,
                widthDp = effectiveW,
                heightDp = effectiveH,
                state = activeState,
                data = resolvedBindings
            )
        ) {
            is JsRenderResult.Success -> {
                ImageCache.prefetchAll(context, res.root, mergedData)
                jsRenderedRoot = res.root
                jsError = null
            }

            is JsRenderResult.Error -> {
                jsError = res.message
            }
        }
        jsLoading = false
    }

    // Pre-fetched remote images shared across size switches and interactive state updates
    // so tapping actions never flickers blank.
    val activeRoot = if (blueprint.isJsWidget) jsRenderedRoot else blueprint.root
    var preloadedImages by remember(blueprint.id) { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }

    LaunchedEffect(activeRoot, mergedData, refreshKey) {
        val root = activeRoot ?: return@LaunchedEffect
        val fetched = ImageCache.prefetchAll(context, root, mergedData)
        if (fetched.isNotEmpty()) {
            preloadedImages = preloadedImages + fetched
        }
    }

    val onAction: (TapAction) -> Unit = { action ->
        if (interactive) {
            if (useCacheId != null) {
                scope.launch {
                    TapActionExecutor.execute(context, useCacheId, action)
                }
            } else {
                scope.launch {
                    if (action is TapAction.JsAction && blueprint.script != null) {
                        val updated = JsWidgetEngine.runAction(
                            context = context,
                            script = blueprint.script,
                            currentState = localPreviewState,
                            data = resolvedBindings,
                            actionName = action.name,
                            actionPayload = action.payload
                        )
                        if (updated != null) localPreviewState = updated
                    } else {
                        localPreviewState = applyLocalPreviewAction(localPreviewState, action)
                    }
                }
            }
        }
    }

    // Legacy HTML bitmap state
    var htmlBitmap by remember(useCacheId, refreshKey, blueprint.html) {
        mutableStateOf<Bitmap?>(
            if (blueprint.isHtmlWidget && useCacheId != null) {
                ImageCache.getRenderedWidgetBitmap(context, useCacheId)
            } else null
        )
    }
    var isRenderingHtml by remember(useCacheId, refreshKey, blueprint.html) { mutableStateOf(false) }

    LaunchedEffect(blueprint.isHtmlWidget, useCacheId, refreshKey, blueprint.html) {
        if (!blueprint.isHtmlWidget) return@LaunchedEffect
        val cached = if (useCacheId != null) ImageCache.getRenderedWidgetBitmap(context, useCacheId) else null
        if (cached != null) {
            htmlBitmap = cached
            return@LaunchedEffect
        }
        isRenderingHtml = true
        val renderId = useCacheId ?: "_live_preview_"
        htmlBitmap = HtmlWidgetRenderer.renderToCache(context, renderId, blueprint, mergedData)
        isRenderingHtml = false
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (blueprint.isJsWidget && interactive) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PreviewSizePreset.entries.forEach { option ->
                    val selected = preset == option
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { preset = option },
                        shape = RoundedCornerShape(999.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                    ) {
                        Text(
                            text = option.label,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surfaceContainerLowest,
                            MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                )
                .padding(10.dp),
            contentAlignment = Alignment.Center
        ) {
            val stageMod = when {
                effectiveW <= 100 -> Modifier.width(104.dp).aspectRatio(aspect)
                effectiveW <= 180 -> Modifier.width(188.dp).aspectRatio(aspect)
                else -> Modifier.fillMaxWidth().aspectRatio(aspect)
            }

            Box(
                modifier = stageMod
                    .clip(clipShape)
                    .background(Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                when {
                    jsError != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = jsError.orEmpty(),
                                maxLines = 4,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }

                    activeRoot != null -> {
                        val rootTap = if (interactive && blueprint.onTap != null) {
                            Modifier.clickable { onAction(blueprint.onTap) }
                        } else {
                            Modifier
                        }
                        RenderComposeNode(
                            node = activeRoot,
                            data = mergedData,
                            onAction = onAction,
                            interactive = interactive,
                            extraModifier = Modifier.fillMaxSize().then(rootTap),
                            images = preloadedImages
                        )
                    }

                    jsLoading || isRenderingHtml -> {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }

                    htmlBitmap != null -> {
                        Image(
                            bitmap = htmlBitmap!!.asImageBitmap(),
                            contentDescription = blueprint.name,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    else -> {
                        Text(
                            text = blueprint.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderComposeNode(
    node: UiNode,
    data: Map<String, String>,
    onAction: (TapAction) -> Unit,
    interactive: Boolean,
    extraModifier: Modifier = Modifier,
    images: Map<String, Bitmap> = emptyMap()
) {
    when (node) {
        is UiNode.ColumnNode -> {
            var mod = extraModifier
            if (node.width != null && node.width > 0) mod = mod.width(node.width.dp)
            if (node.height != null && node.height > 0) mod = mod.height(node.height.dp)
            if (node.fillMaxWidth) mod = mod.fillMaxWidth()
            if (node.fillMaxHeight) mod = mod.fillMaxHeight()
            mod = applyComposeSurfaceStyle(mod, node.backgroundColor, node.cornerRadius, node.glass, node.borderColor, node.borderWidth)
            if (interactive && node.onTap != null) {
                mod = mod.clickable { onAction(node.onTap) }
            }
            mod = applyComposePadding(mod, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)

            Column(
                modifier = mod,
                horizontalAlignment = parseComposeHorizontal(node.horizontalAlignment),
                verticalArrangement = parseComposeVerticalArrangement(node.verticalAlignment)
            ) {
                node.children.forEach { child ->
                    RenderComposeChildInColumn(child, data, onAction, interactive, images)
                }
            }
        }

        is UiNode.RowNode -> {
            var mod = extraModifier
            if (node.width != null && node.width > 0) mod = mod.width(node.width.dp)
            if (node.height != null && node.height > 0) mod = mod.height(node.height.dp)
            if (node.fillMaxWidth) mod = mod.fillMaxWidth()
            if (node.fillMaxHeight) mod = mod.fillMaxHeight()
            mod = applyComposeSurfaceStyle(mod, node.backgroundColor, node.cornerRadius, node.glass, node.borderColor, node.borderWidth)
            if (interactive && node.onTap != null) {
                mod = mod.clickable { onAction(node.onTap) }
            }
            mod = applyComposePadding(mod, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)

            Row(
                modifier = mod,
                horizontalArrangement = parseComposeHorizontalArrangement(node.horizontalAlignment),
                verticalAlignment = parseComposeVertical(node.verticalAlignment)
            ) {
                node.children.forEach { child ->
                    RenderComposeChildInRow(child, data, onAction, interactive, images)
                }
            }
        }

        is UiNode.BoxNode -> {
            var mod = extraModifier
            if (node.width != null && node.width > 0) mod = mod.width(node.width.dp)
            if (node.height != null && node.height > 0) mod = mod.height(node.height.dp)
            if (node.fillMaxWidth) mod = mod.fillMaxWidth()
            if (node.fillMaxHeight) mod = mod.fillMaxHeight()
            mod = applyComposeSurfaceStyle(mod, node.backgroundColor, node.cornerRadius, node.glass, node.borderColor, node.borderWidth)
            if (interactive && node.onTap != null) {
                mod = mod.clickable { onAction(node.onTap) }
            }
            mod = applyComposePadding(mod, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)

            Box(
                modifier = mod,
                contentAlignment = parseComposeBoxAlignment(node.contentAlignment)
            ) {
                node.children.forEach { child ->
                    RenderComposeNode(child, data, onAction, interactive, images = images)
                }
            }
        }

        is UiNode.LazyColumnNode -> {
            var mod = extraModifier
            if (node.fillMaxWidth) mod = mod.fillMaxWidth()
            if (node.fillMaxHeight) mod = mod.fillMaxHeight()
            if (node.cornerRadius != null && node.cornerRadius > 0) {
                mod = mod.clip(RoundedCornerShape(node.cornerRadius.dp))
            }
            if (node.backgroundColor != null) {
                mod = mod.background(resolveComposeColor(node.backgroundColor))
            }
            if (node.padding != null && node.padding > 0) {
                mod = mod.padding(node.padding.dp)
            }

            LazyColumn(
                modifier = mod,
                verticalArrangement = Arrangement.spacedBy(node.spacing.dp)
            ) {
                items(node.children) { child ->
                    RenderComposeNode(child, data, onAction, interactive, images = images)
                }
            }
        }

        is UiNode.TextNode -> {
            val resolved = BindingResolver.resolveTokens(node.text, data)
            var mod = extraModifier
            if (interactive && node.onTap != null) {
                mod = mod.clickable { onAction(node.onTap) }
            }
            Text(
                text = resolved,
                modifier = mod,
                maxLines = node.maxLines.coerceAtLeast(1),
                overflow = TextOverflow.Ellipsis,
                color = resolveComposeColor(node.color, MaterialTheme.colorScheme.onSurface),
                fontSize = node.fontSize.coerceIn(8, 96).sp,
                fontWeight = parseComposeFontWeight(node.fontWeight),
                letterSpacing = node.letterSpacing.sp,
                lineHeight = (node.fontSize.coerceIn(8, 96) * 1.12f).sp,
                textAlign = parseComposeTextAlign(node.textAlign)
            )
        }

        is UiNode.SpacerNode -> {
            var mod = extraModifier
            if (node.width > 0) mod = mod.width(node.width.dp)
            if (node.height > 0) mod = mod.height(node.height.dp)
            Spacer(modifier = mod)
        }

        is UiNode.ButtonNode -> {
            val resolved = BindingResolver.resolveTokens(node.label, data)
            Box(
                modifier = extraModifier
                    .clip(RoundedCornerShape(node.cornerRadius.coerceAtLeast(0).dp))
                    .background(
                        resolveComposeColor(
                            node.backgroundColor,
                            MaterialTheme.colorScheme.primaryContainer
                        )
                    )
                    .let { if (interactive) it.clickable { onAction(node.onTap) } else it }
                    .padding(
                        horizontal = node.paddingHorizontal.coerceIn(4, 32).dp,
                        vertical = node.paddingVertical.coerceIn(2, 24).dp
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = resolved,
                    maxLines = 1,
                    color = resolveComposeColor(
                        node.textColor,
                        MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    fontSize = node.fontSize.coerceIn(10, 28).sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        is UiNode.CheckboxNode -> {
            val isChecked = data[node.stateKey].equals("true", ignoreCase = true)
            val resolved = BindingResolver.resolveTokens(node.label, data)
            Row(
                modifier = extraModifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .let {
                        if (interactive) it.clickable { onAction(TapAction.Toggle(node.stateKey)) }
                        else it
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isChecked) {
                                resolveComposeColor(node.checkedColor, MaterialTheme.colorScheme.primary)
                            } else {
                                resolveComposeColor(node.uncheckedColor, MaterialTheme.colorScheme.surfaceContainerHighest)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isChecked) {
                        Text(
                            text = "✓",
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = resolved,
                    maxLines = 2,
                    color = if (isChecked) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        resolveComposeColor(node.textColor, MaterialTheme.colorScheme.onSurface)
                    },
                    fontSize = node.fontSize.coerceIn(10, 24).sp,
                    fontWeight = if (isChecked) FontWeight.Normal else FontWeight.Medium
                )
            }
        }

        is UiNode.DotGridNode -> {
            val explicitData = node.data
            val total = (explicitData?.size ?: node.total).coerceIn(1, 45)
            val cols = node.columns.coerceIn(1, 10)
            val dotSize = node.dotSize.coerceIn(6, 36)
            val gap = node.gap.coerceIn(2, 16)
            val filledCount = BindingResolver.resolveFloat(node.filled, data).toInt().coerceIn(0, total)
            val rows = (total + cols - 1) / cols
            val activeColor = resolveComposeColor(node.activeColor, MaterialTheme.colorScheme.primary)
            val inactiveColor = resolveComposeColor(node.inactiveColor, MaterialTheme.colorScheme.surfaceContainerHighest)

            Column(modifier = extraModifier, verticalArrangement = Arrangement.spacedBy(gap.dp)) {
                for (r in 0 until rows) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gap.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (c in 0 until cols) {
                            val index = r * cols + c
                            if (index >= total) break
                            val prefix = node.interactiveStatePrefix
                            val isActive = when {
                                explicitData != null -> explicitData.getOrNull(index) == 1
                                !prefix.isNullOrBlank() -> data["$prefix$index"].equals("true", ignoreCase = true)
                                else -> index < filledCount
                            }
                            Box(
                                modifier = Modifier
                                    .size(dotSize.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (isActive) activeColor else inactiveColor)
                                    .let {
                                        when {
                                            interactive && !node.onTapActionName.isNullOrBlank() ->
                                                it.clickable {
                                                    onAction(TapAction.JsAction(node.onTapActionName, index.toString()))
                                                }
                                            interactive && !prefix.isNullOrBlank() ->
                                                it.clickable { onAction(TapAction.Toggle("$prefix$index")) }
                                            else -> it
                                        }
                                    }
                            )
                        }
                    }
                }
            }
        }

        is UiNode.ProgressBarNode -> {
            val rawValue = BindingResolver.resolveFloat(node.progress, data)
            val max = if (node.max <= 0f) 100f else node.max
            val fraction = (rawValue / max).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = extraModifier
                    .fillMaxWidth()
                    .height(node.height.coerceIn(4, 32).dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = resolveComposeColor(node.color, MaterialTheme.colorScheme.primary),
                trackColor = resolveComposeColor(node.backgroundColor, MaterialTheme.colorScheme.surfaceContainerHighest),
                strokeCap = StrokeCap.Round
            )
        }

        is UiNode.BadgeNode -> {
            val resolved = BindingResolver.resolveTokens(node.text, data)
            Box(
                modifier = extraModifier
                    .clip(RoundedCornerShape(node.cornerRadius.coerceAtLeast(0).dp))
                    .background(
                        resolveComposeColor(
                            node.backgroundColor,
                            MaterialTheme.colorScheme.tertiaryContainer
                        )
                    )
                    .let { if (interactive && node.onTap != null) it.clickable { onAction(node.onTap) } else it }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = resolved,
                    maxLines = 1,
                    color = resolveComposeColor(
                        node.textColor,
                        MaterialTheme.colorScheme.onTertiaryContainer
                    ),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        is UiNode.ImageNode -> {
            val context = LocalContext.current
            val resolvedUrl = BindingResolver.resolveTokens(node.url, data).trim()
            val bmp = images[resolvedUrl] ?: remember(resolvedUrl, node.width, node.height) {
                ImageCache.getCachedBitmap(context, resolvedUrl, node.width, node.height)
            }
            var mod = extraModifier
                .size(node.width.coerceIn(8, 320).dp, node.height.coerceIn(8, 320).dp)
            if (node.cornerRadius > 0) {
                mod = mod.clip(RoundedCornerShape(node.cornerRadius.dp))
            }
            if (node.backgroundColor != null) {
                mod = mod.background(resolveComposeColor(node.backgroundColor))
            }
            if (node.padding != null && node.padding > 0) {
                mod = mod.padding(node.padding.dp)
            }
            if (interactive && node.onTap != null) {
                mod = mod.clickable { onAction(node.onTap) }
            }

            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = when (node.contentScale.lowercase()) {
                        "crop", "fill" -> ContentScale.Crop
                        "fillbounds", "fill_bounds", "bounds" -> ContentScale.FillBounds
                        else -> ContentScale.Fit
                    },
                    modifier = mod
                )
            } else {
                Box(modifier = mod.background(MaterialTheme.colorScheme.surfaceContainerHighest))
            }
        }
    }
}

@Composable
private fun ColumnScope.RenderComposeChildInColumn(
    child: UiNode,
    data: Map<String, String>,
    onAction: (TapAction) -> Unit,
    interactive: Boolean,
    images: Map<String, Bitmap>
) {
    val w = composeChildWeight(child)
    val mod = if (w != null) Modifier.weight(w) else Modifier
    RenderComposeNode(child, data, onAction, interactive, mod, images)
}

@Composable
private fun RowScope.RenderComposeChildInRow(
    child: UiNode,
    data: Map<String, String>,
    onAction: (TapAction) -> Unit,
    interactive: Boolean,
    images: Map<String, Bitmap>
) {
    val w = composeChildWeight(child)
    val mod = if (w != null) Modifier.weight(w) else Modifier
    RenderComposeNode(child, data, onAction, interactive, mod, images)
}

private fun composeChildWeight(node: UiNode): Float? = when (node) {
    is UiNode.ColumnNode -> node.weight?.takeIf { it > 0f }
    is UiNode.RowNode -> node.weight?.takeIf { it > 0f }
    is UiNode.BoxNode -> node.weight?.takeIf { it > 0f }
    is UiNode.LazyColumnNode -> node.weight?.takeIf { it > 0f }
    is UiNode.SpacerNode -> node.weight?.takeIf { it > 0f }
    is UiNode.ButtonNode -> node.weight?.takeIf { it > 0f }
    is UiNode.ImageNode -> node.weight?.takeIf { it > 0f }
    else -> null
}

private fun applyComposePadding(
    modifier: Modifier,
    all: Int?,
    start: Int?,
    end: Int?,
    top: Int?,
    bottom: Int?
): Modifier {
    val base = all ?: 0
    val s = start ?: base
    val e = end ?: base
    val t = top ?: base
    val b = bottom ?: base
    return if (s > 0 || e > 0 || t > 0 || b > 0) {
        modifier.padding(start = s.dp, end = e.dp, top = t.dp, bottom = b.dp)
    } else {
        modifier
    }
}

@Composable
private fun applyComposeSurfaceStyle(
    modifier: Modifier,
    backgroundColor: String?,
    cornerRadius: Int?,
    glass: Boolean?,
    borderColor: String?,
    borderWidth: Float?
): Modifier {
    val dark = isSystemInDarkTheme()
    val radius = (cornerRadius ?: 0).coerceAtLeast(0)
    val shape = RoundedCornerShape(radius.dp)
    val useGlass = GlassSurfaceRenderer.shouldUseGlassBackdrop(backgroundColor, glass, borderColor)
    val drawSheen = GlassSurfaceRenderer.shouldDrawGlassSheen(backgroundColor, glass)

    var mod = if (radius > 0) modifier.clip(shape) else modifier

    if (useGlass) {
        val fillColor = Color(GlassSurfaceRenderer.resolveFillArgb(backgroundColor, dark))
        mod = mod.background(fillColor)
        if (drawSheen) {
            val topSheen = if (dark) Color(0x2EFFFFFF) else Color(0x55FFFFFF)
            val midSheen = if (dark) Color(0x0CFFFFFF) else Color(0x18FFFFFF)
            mod = mod.background(
                Brush.verticalGradient(
                    0.0f to topSheen,
                    0.35f to midSheen,
                    0.65f to Color.Transparent
                )
            )
        }
        val effectiveBorderWidth = (borderWidth ?: if (drawSheen || !borderColor.isNullOrBlank()) 1f else 0f)
            .coerceIn(0f, 6f)
        if (effectiveBorderWidth > 0f) {
            val resolvedBorder = ColorParser.parseColorSpec(borderColor)?.let { Color(it.forTheme(dark)) }
                ?: if (drawSheen) {
                    if (dark) Color(0x33FFFFFF) else Color(0x66FFFFFF)
                } else {
                    Color.Transparent
                }
            if (resolvedBorder.alpha > 0f) {
                mod = mod.border(effectiveBorderWidth.dp, resolvedBorder, shape)
            }
        }
    } else if (backgroundColor != null) {
        mod = mod.background(resolveComposeColor(backgroundColor))
    }
    return mod
}

@Composable
private fun resolveComposeColor(
    tokenOrHex: String?,
    fallback: Color = MaterialTheme.colorScheme.surfaceContainer
): Color {
    if (tokenOrHex.isNullOrBlank()) return fallback
    val cs = MaterialTheme.colorScheme
    val trimmed = tokenOrHex.trim()
    val dark = isSystemInDarkTheme()

    ColorParser.parseColorSpec(trimmed)?.let { parsed ->
        return Color(parsed.forTheme(dark))
    }

    return when (trimmed) {
        "primary" -> cs.primary
        "onPrimary" -> cs.onPrimary
        "primaryContainer" -> cs.primaryContainer
        "onPrimaryContainer" -> cs.onPrimaryContainer
        "secondary" -> cs.secondary
        "onSecondary" -> cs.onSecondary
        "secondaryContainer" -> cs.secondaryContainer
        "onSecondaryContainer" -> cs.onSecondaryContainer
        "tertiary" -> cs.tertiary
        "onTertiary" -> cs.onTertiary
        "tertiaryContainer" -> cs.tertiaryContainer
        "onTertiaryContainer" -> cs.onTertiaryContainer
        "surface" -> cs.surface
        "surfaceContainerLow" -> cs.surfaceContainerLow
        "surfaceContainer" -> cs.surfaceContainer
        "surfaceContainerHigh" -> cs.surfaceContainerHigh
        "surfaceContainerHighest" -> cs.surfaceContainerHighest
        "surfaceVariant" -> cs.surfaceVariant
        "background" -> cs.background
        "onBackground" -> cs.onBackground
        "onSurface" -> cs.onSurface
        "onSurfaceVariant" -> cs.onSurfaceVariant
        "error" -> cs.error
        "onError" -> cs.onError
        "errorContainer" -> cs.errorContainer
        "onErrorContainer" -> cs.onErrorContainer
        "outline" -> cs.outline
        "inverseSurface" -> cs.inverseSurface
        "inverseOnSurface" -> cs.inverseOnSurface
        "inversePrimary" -> cs.inversePrimary
        else -> fallback
    }
}

private fun parseComposeHorizontal(value: String?): Alignment.Horizontal =
    when (value?.lowercase()) {
        "center", "centerhorizontally" -> Alignment.CenterHorizontally
        "end", "right" -> Alignment.End
        else -> Alignment.Start
    }

private fun parseComposeVertical(value: String?): Alignment.Vertical =
    when (value?.lowercase()) {
        "center", "centervertically" -> Alignment.CenterVertically
        "bottom" -> Alignment.Bottom
        else -> Alignment.Top
    }

private fun parseComposeVerticalArrangement(value: String?): Arrangement.Vertical =
    when (value?.lowercase()) {
        "center", "centervertically" -> Arrangement.Center
        "bottom" -> Arrangement.Bottom
        else -> Arrangement.Top
    }

private fun parseComposeHorizontalArrangement(value: String?): Arrangement.Horizontal =
    when (value?.lowercase()) {
        "center", "centerhorizontally" -> Arrangement.Center
        "end", "right" -> Arrangement.End
        else -> Arrangement.Start
    }

private fun parseComposeBoxAlignment(value: String?): Alignment =
    when (value?.lowercase()) {
        "topstart" -> Alignment.TopStart
        "topcenter" -> Alignment.TopCenter
        "topend" -> Alignment.TopEnd
        "centerstart" -> Alignment.CenterStart
        "centerend" -> Alignment.CenterEnd
        "bottomstart" -> Alignment.BottomStart
        "bottomcenter" -> Alignment.BottomCenter
        "bottomend" -> Alignment.BottomEnd
        else -> Alignment.Center
    }

private fun parseComposeFontWeight(value: String?): FontWeight =
    when (value?.lowercase()) {
        "bold", "extrabold", "semibold", "black" -> FontWeight.Bold
        "medium" -> FontWeight.Medium
        else -> FontWeight.Normal
    }

private fun parseComposeTextAlign(value: String?): TextAlign =
    when (value?.lowercase()) {
        "center" -> TextAlign.Center
        "end", "right" -> TextAlign.End
        else -> TextAlign.Start
    }

private fun applyLocalPreviewAction(
    current: Map<String, String>,
    action: TapAction
): Map<String, String> {
    val next = current.toMutableMap()
    when (action) {
        is TapAction.Increment -> {
            val v = next[action.key]?.toIntOrNull() ?: 0
            next[action.key] = (v + action.step).coerceIn(action.min, action.max).toString()
        }
        is TapAction.Decrement -> {
            val v = next[action.key]?.toIntOrNull() ?: 0
            next[action.key] = (v - action.step).coerceIn(action.min, action.max).toString()
        }
        is TapAction.Toggle -> {
            val v = next[action.key] ?: action.offValue
            next[action.key] = if (v == action.onValue) action.offValue else action.onValue
        }
        is TapAction.Cycle -> {
            if (action.values.isNotEmpty()) {
                val idx = action.values.indexOf(next[action.key])
                next[action.key] = action.values[if (idx == -1) 0 else (idx + 1) % action.values.size]
            }
        }
        is TapAction.SetState -> next[action.key] = action.value
        else -> Unit
    }
    return next
}
