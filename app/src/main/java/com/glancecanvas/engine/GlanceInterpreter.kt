package com.glancecanvas.engine

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn as GlanceLazyColumn
import androidx.glance.background
import androidx.glance.color.ColorProvider as DayNightColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.glancecanvas.schema.BlueprintJson
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.widget.WidgetTapReceiver

object GlanceInterpreter {

    @Composable
    fun RenderRoot(
        widgetId: String,
        root: UiNode,
        data: Map<String, String>,
        onTap: TapAction?,
        images: Map<String, Bitmap> = emptyMap()
    ) {
        val tapModifier = if (onTap != null) {
            GlanceModifier.clickable(
                widgetTapAction(widgetId, onTap)
            )
        } else {
            GlanceModifier
        }

        // Outermost container: tag as the app-widget background so One UI / Android apply their
        // native continuous-curve mask, and default its radius to the system widget radius.
        val radii = WidgetRadii.resolve(LocalContext.current)
        var rootModifier = GlanceModifier.fillMaxSize().appWidgetBackground()
        if (rootCornerRadius(root) == null) {
            rootModifier = rootModifier.cornerRadius(radii.outerDp.dp)
        }

        RenderNode(
            node = root,
            data = data,
            widgetId = widgetId,
            extraModifier = rootModifier.then(tapModifier),
            images = images
        )
    }

    private fun rootCornerRadius(node: UiNode): Int? = when (node) {
        is UiNode.ColumnNode -> node.cornerRadius
        is UiNode.RowNode -> node.cornerRadius
        is UiNode.BoxNode -> node.cornerRadius
        is UiNode.LazyColumnNode -> node.cornerRadius
        else -> null
    }?.takeIf { it > 0 }

    @Composable
    fun RenderHtmlBitmap(
        widgetId: String,
        name: String,
        bitmap: Bitmap?,
        cornerRadius: Int?,
        onTap: TapAction?
    ) {
        val tapModifier = if (onTap != null) {
            GlanceModifier.clickable(
                widgetTapAction(widgetId, onTap)
            )
        } else {
            GlanceModifier
        }

        val effectiveRadius = cornerRadius ?: WidgetRadii.resolve(LocalContext.current).outerDp
        val baseModifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .let { if (effectiveRadius > 0) it.cornerRadius(effectiveRadius.dp) else it }
            .then(tapModifier)

        if (bitmap != null) {
            Image(
                provider = ImageProvider(bitmap),
                contentDescription = name,
                contentScale = ContentScale.FillBounds,
                modifier = baseModifier
            )
        } else {
            Box(
                modifier = baseModifier
                    .background(GlanceTheme.colors.widgetBackground)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = name,
                    maxLines = 2,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
        }
    }

    @Composable
    fun RenderNode(
        node: UiNode,
        data: Map<String, String>,
        widgetId: String = "widget",
        extraModifier: GlanceModifier = GlanceModifier,
        images: Map<String, Bitmap> = emptyMap()
    ) {
        when (node) {
            is UiNode.ColumnNode -> {
                val useGlass = GlassSurfaceRenderer.shouldUseGlassBackdrop(
                    node.backgroundColor,
                    node.glass,
                    node.borderColor
                )
                var modifier = extraModifier
                if (node.width != null && node.width > 0) modifier = modifier.width(node.width.dp)
                if (node.height != null && node.height > 0) modifier = modifier.height(node.height.dp)
                if (node.fillMaxWidth) modifier = modifier.fillMaxWidth()
                if (node.fillMaxHeight) modifier = modifier.fillMaxHeight()
                if (!useGlass && node.backgroundColor != null) {
                    modifier = modifier.background(resolveColorProvider(node.backgroundColor))
                }
                if (node.cornerRadius != null && node.cornerRadius > 0) {
                    modifier = modifier.cornerRadius(node.cornerRadius.dp)
                }
                if (node.onTap != null) {
                    modifier = modifier.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }

                if (useGlass) {
                    val drawSheen = GlassSurfaceRenderer.shouldDrawGlassSheen(node.backgroundColor, node.glass)
                    val backdrop = buildGlassFillSheen(node.backgroundColor, node.glass)
                    val innerMod = applyPadding(
                        GlanceModifier.fillMaxSize(),
                        node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom
                    )
                    Box(modifier = modifier, contentAlignment = Alignment.TopStart) {
                        Image(
                            provider = ImageProvider(backdrop),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = GlanceModifier.fillMaxSize()
                        )
                        if (drawSheen && (node.cornerRadius ?: 0) > 0) {
                            Image(
                                provider = ImageProvider(GlassSurfaceRenderer.rimDrawableForRadius(node.cornerRadius)),
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = GlanceModifier.fillMaxSize()
                            )
                        }
                        Column(
                            modifier = innerMod,
                            horizontalAlignment = parseHorizontalAlignment(node.horizontalAlignment),
                            verticalAlignment = parseVerticalAlignment(node.verticalAlignment)
                        ) {
                            node.children.forEach { child ->
                                RenderChildInColumn(child = child, data = data, widgetId = widgetId, images = images)
                            }
                        }
                    }
                } else {
                    modifier = applyPadding(modifier, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)
                    Column(
                        modifier = modifier,
                        horizontalAlignment = parseHorizontalAlignment(node.horizontalAlignment),
                        verticalAlignment = parseVerticalAlignment(node.verticalAlignment)
                    ) {
                        node.children.forEach { child ->
                            RenderChildInColumn(child = child, data = data, widgetId = widgetId, images = images)
                        }
                    }
                }
            }

            is UiNode.RowNode -> {
                val useGlass = GlassSurfaceRenderer.shouldUseGlassBackdrop(
                    node.backgroundColor,
                    node.glass,
                    node.borderColor
                )
                var modifier = extraModifier
                if (node.width != null && node.width > 0) modifier = modifier.width(node.width.dp)
                if (node.height != null && node.height > 0) modifier = modifier.height(node.height.dp)
                if (node.fillMaxWidth) modifier = modifier.fillMaxWidth()
                if (node.fillMaxHeight) modifier = modifier.fillMaxHeight()
                if (!useGlass && node.backgroundColor != null) {
                    modifier = modifier.background(resolveColorProvider(node.backgroundColor))
                }
                if (node.cornerRadius != null && node.cornerRadius > 0) {
                    modifier = modifier.cornerRadius(node.cornerRadius.dp)
                }
                if (node.onTap != null) {
                    modifier = modifier.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }

                if (useGlass) {
                    val drawSheen = GlassSurfaceRenderer.shouldDrawGlassSheen(node.backgroundColor, node.glass)
                    val backdrop = buildGlassFillSheen(node.backgroundColor, node.glass)
                    val innerMod = applyPadding(
                        GlanceModifier.fillMaxSize(),
                        node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom
                    )
                    Box(modifier = modifier, contentAlignment = Alignment.TopStart) {
                        Image(
                            provider = ImageProvider(backdrop),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = GlanceModifier.fillMaxSize()
                        )
                        if (drawSheen && (node.cornerRadius ?: 0) > 0) {
                            Image(
                                provider = ImageProvider(GlassSurfaceRenderer.rimDrawableForRadius(node.cornerRadius)),
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = GlanceModifier.fillMaxSize()
                            )
                        }
                        Row(
                            modifier = innerMod,
                            horizontalAlignment = parseHorizontalAlignment(node.horizontalAlignment),
                            verticalAlignment = parseVerticalAlignment(node.verticalAlignment)
                        ) {
                            node.children.forEach { child ->
                                RenderChildInRow(child = child, data = data, widgetId = widgetId, images = images)
                            }
                        }
                    }
                } else {
                    modifier = applyPadding(modifier, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)
                    Row(
                        modifier = modifier,
                        horizontalAlignment = parseHorizontalAlignment(node.horizontalAlignment),
                        verticalAlignment = parseVerticalAlignment(node.verticalAlignment)
                    ) {
                        node.children.forEach { child ->
                            RenderChildInRow(child = child, data = data, widgetId = widgetId, images = images)
                        }
                    }
                }
            }

            is UiNode.BoxNode -> {
                val useGlass = GlassSurfaceRenderer.shouldUseGlassBackdrop(
                    node.backgroundColor,
                    node.glass,
                    node.borderColor
                )
                var modifier = extraModifier
                if (node.width != null && node.width > 0) modifier = modifier.width(node.width.dp)
                if (node.height != null && node.height > 0) modifier = modifier.height(node.height.dp)
                if (node.fillMaxWidth) modifier = modifier.fillMaxWidth()
                if (node.fillMaxHeight) modifier = modifier.fillMaxHeight()
                if (!useGlass && node.backgroundColor != null) {
                    modifier = modifier.background(resolveColorProvider(node.backgroundColor))
                }
                if (node.cornerRadius != null && node.cornerRadius > 0) {
                    modifier = modifier.cornerRadius(node.cornerRadius.dp)
                }
                if (node.onTap != null) {
                    modifier = modifier.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }

                if (useGlass) {
                    val drawSheen = GlassSurfaceRenderer.shouldDrawGlassSheen(node.backgroundColor, node.glass)
                    val backdrop = buildGlassFillSheen(node.backgroundColor, node.glass)
                    val innerMod = applyPadding(
                        GlanceModifier.fillMaxSize(),
                        node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom
                    )
                    Box(modifier = modifier, contentAlignment = Alignment.TopStart) {
                        Image(
                            provider = ImageProvider(backdrop),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = GlanceModifier.fillMaxSize()
                        )
                        if (drawSheen && (node.cornerRadius ?: 0) > 0) {
                            Image(
                                provider = ImageProvider(GlassSurfaceRenderer.rimDrawableForRadius(node.cornerRadius)),
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = GlanceModifier.fillMaxSize()
                            )
                        }
                        Box(
                            modifier = innerMod,
                            contentAlignment = parseBoxAlignment(node.contentAlignment)
                        ) {
                            node.children.forEach { child ->
                                RenderNode(node = child, data = data, widgetId = widgetId, images = images)
                            }
                        }
                    }
                } else {
                    modifier = applyPadding(modifier, node.padding, node.paddingStart, node.paddingEnd, node.paddingTop, node.paddingBottom)
                    Box(
                        modifier = modifier,
                        contentAlignment = parseBoxAlignment(node.contentAlignment)
                    ) {
                        node.children.forEach { child ->
                            RenderNode(node = child, data = data, widgetId = widgetId, images = images)
                        }
                    }
                }
            }

            is UiNode.LazyColumnNode -> {
                var modifier = extraModifier
                if (node.fillMaxWidth) modifier = modifier.fillMaxWidth()
                if (node.fillMaxHeight) modifier = modifier.fillMaxHeight()
                if (node.backgroundColor != null) {
                    modifier = modifier.background(resolveColorProvider(node.backgroundColor))
                }
                if (node.cornerRadius != null && node.cornerRadius > 0) {
                    modifier = modifier.cornerRadius(node.cornerRadius.dp)
                }
                if (node.padding != null && node.padding > 0) {
                    modifier = modifier.padding(node.padding.dp)
                }

                GlanceLazyColumn(modifier = modifier) {
                    items(node.children.size) { index ->
                        Column(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .padding(bottom = if (index < node.children.lastIndex) node.spacing.dp else 0.dp)
                        ) {
                            RenderNode(node = node.children[index], data = data, widgetId = widgetId, images = images)
                        }
                    }
                }
            }

            is UiNode.TextNode -> {
                val resolvedText = BindingResolver.resolveTokens(node.text, data)
                var modifier = extraModifier
                if (node.onTap != null) {
                    modifier = modifier.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }
                Text(
                    text = resolvedText,
                    modifier = modifier,
                    maxLines = node.maxLines.coerceAtLeast(1),
                    style = TextStyle(
                        color = resolveColorProvider(node.color, fallback = GlanceTheme.colors.onSurface),
                        fontSize = node.fontSize.coerceIn(8, 96).sp,
                        fontWeight = parseFontWeight(node.fontWeight),
                        textAlign = parseTextAlign(node.textAlign)
                    )
                )
            }

            is UiNode.SpacerNode -> {
                var modifier = extraModifier
                if (node.width > 0) modifier = modifier.width(node.width.dp)
                if (node.height > 0) modifier = modifier.height(node.height.dp)
                Spacer(modifier = modifier)
            }

            is UiNode.ButtonNode -> {
                val resolvedLabel = BindingResolver.resolveTokens(node.label, data)
                Box(
                    modifier = extraModifier
                        .background(
                            resolveColorProvider(
                                node.backgroundColor,
                                fallback = GlanceTheme.colors.primaryContainer
                            )
                        )
                        .cornerRadius(node.cornerRadius.coerceAtLeast(0).dp)
                        .clickable(
                            widgetTapAction(widgetId, node.onTap)
                        )
                        .padding(
                            horizontal = node.paddingHorizontal.coerceIn(4, 32).dp,
                            vertical = node.paddingVertical.coerceIn(2, 24).dp
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = resolvedLabel,
                        maxLines = 1,
                        style = TextStyle(
                            color = resolveColorProvider(
                                node.textColor,
                                fallback = GlanceTheme.colors.onPrimaryContainer
                            ),
                            fontSize = node.fontSize.coerceIn(10, 28).sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }

            is UiNode.CheckboxNode -> {
                val isChecked = data[node.stateKey].equals("true", ignoreCase = true)
                val resolvedLabel = BindingResolver.resolveTokens(node.label, data)
                val toggleAction = TapAction.Toggle(key = node.stateKey)

                Row(
                    modifier = extraModifier
                        .fillMaxWidth()
                        .cornerRadius(12.dp)
                        .clickable(
                            widgetTapAction(widgetId, toggleAction)
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically
                ) {
                    Box(
                        modifier = GlanceModifier
                            .size(20.dp)
                            .cornerRadius(6.dp)
                            .background(
                                if (isChecked) {
                                    resolveColorProvider(node.checkedColor, GlanceTheme.colors.primary)
                                } else {
                                    resolveColorProvider(node.uncheckedColor, GlanceTheme.colors.surfaceVariant)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isChecked) {
                            Text(
                                text = "✓",
                                maxLines = 1,
                                style = TextStyle(
                                    color = GlanceTheme.colors.onPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                    }
                    Spacer(modifier = GlanceModifier.width(10.dp))
                    Text(
                        text = resolvedLabel,
                        maxLines = 2,
                        style = TextStyle(
                            color = if (isChecked) {
                                GlanceTheme.colors.onSurfaceVariant
                            } else {
                                resolveColorProvider(node.textColor, GlanceTheme.colors.onSurface)
                            },
                            fontSize = node.fontSize.coerceIn(10, 24).sp,
                            fontWeight = if (isChecked) FontWeight.Normal else FontWeight.Medium
                        )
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
                val activeProvider = resolveColorProvider(node.activeColor, GlanceTheme.colors.primary)
                val inactiveProvider = resolveColorProvider(node.inactiveColor, GlanceTheme.colors.secondaryContainer)

                Column(modifier = extraModifier) {
                    for (r in 0 until rows) {
                        if (r > 0) Spacer(modifier = GlanceModifier.height(gap.dp))
                        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                            for (c in 0 until cols) {
                                val index = r * cols + c
                                if (index >= total) break
                                if (c > 0) Spacer(modifier = GlanceModifier.width(gap.dp))

                                val prefix = node.interactiveStatePrefix
                                val isActive = when {
                                    explicitData != null -> explicitData.getOrNull(index) == 1
                                    !prefix.isNullOrBlank() -> data["$prefix$index"].equals("true", ignoreCase = true)
                                    else -> index < filledCount
                                }

                                var dotMod = GlanceModifier
                                    .size(dotSize.dp)
                                    .cornerRadius(999.dp)
                                    .background(if (isActive) activeProvider else inactiveProvider)

                                if (!node.onTapActionName.isNullOrBlank()) {
                                    dotMod = dotMod.clickable(
                                        widgetTapAction(
                                            widgetId,
                                            TapAction.JsAction(node.onTapActionName, index.toString())
                                        )
                                    )
                                } else if (!prefix.isNullOrBlank()) {
                                    dotMod = dotMod.clickable(
                                        widgetTapAction(widgetId, TapAction.Toggle("$prefix$index"))
                                    )
                                }
                                Box(modifier = dotMod) {}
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
                    progress = fraction,
                    modifier = extraModifier
                        .fillMaxWidth()
                        .height(node.height.coerceIn(4, 32).dp)
                        .cornerRadius(999.dp),
                    color = resolveColorProvider(node.color, fallback = GlanceTheme.colors.primary),
                    backgroundColor = resolveColorProvider(
                        node.backgroundColor,
                        fallback = GlanceTheme.colors.surfaceVariant
                    )
                )
            }

            is UiNode.BadgeNode -> {
                val resolvedText = BindingResolver.resolveTokens(node.text, data)
                var badgeMod = extraModifier
                    .background(
                        resolveColorProvider(
                            node.backgroundColor,
                            fallback = GlanceTheme.colors.tertiaryContainer
                        )
                    )
                    .cornerRadius(node.cornerRadius.coerceAtLeast(0).dp)
                if (node.onTap != null) {
                    badgeMod = badgeMod.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }
                Box(
                    modifier = badgeMod.padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = resolvedText,
                        maxLines = 1,
                        style = TextStyle(
                            color = resolveColorProvider(
                                node.textColor,
                                fallback = GlanceTheme.colors.onTertiaryContainer
                            ),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }

            is UiNode.ImageNode -> {
                val context = LocalContext.current
                val resolvedUrl = BindingResolver.resolveTokens(node.url, data).trim()
                val bitmap = images[resolvedUrl]
                    ?: ImageCache.getCachedBitmap(context, resolvedUrl, node.width, node.height)
                var imageModifier = extraModifier.size(
                    width = node.width.coerceIn(8, 320).dp,
                    height = node.height.coerceIn(8, 320).dp
                )
                if (node.backgroundColor != null) {
                    imageModifier = imageModifier.background(resolveColorProvider(node.backgroundColor))
                }
                if (node.cornerRadius > 0) {
                    imageModifier = imageModifier.cornerRadius(node.cornerRadius.dp)
                }
                if (node.padding != null && node.padding > 0) {
                    imageModifier = imageModifier.padding(node.padding.dp)
                }
                if (node.onTap != null) {
                    imageModifier = imageModifier.clickable(
                        widgetTapAction(widgetId, node.onTap)
                    )
                }

                if (bitmap != null) {
                    Image(
                        provider = ImageProvider(bitmap),
                        contentDescription = null,
                        contentScale = parseContentScale(node.contentScale),
                        modifier = imageModifier
                    )
                } else {
                    Box(
                        modifier = imageModifier.background(
                            resolveColorProvider(
                                "surfaceContainerHigh",
                                fallback = GlanceTheme.colors.surfaceVariant
                            )
                        )
                    ) {}
                }
            }
        }
    }

    @Composable
    private fun ColumnScope.RenderChildInColumn(
        child: UiNode,
        data: Map<String, String>,
        widgetId: String,
        images: Map<String, Bitmap>
    ) {
        val mod = if (childWeight(child) != null) GlanceModifier.defaultWeight() else GlanceModifier
        RenderNode(node = child, data = data, widgetId = widgetId, extraModifier = mod, images = images)
    }

    @Composable
    private fun RowScope.RenderChildInRow(
        child: UiNode,
        data: Map<String, String>,
        widgetId: String,
        images: Map<String, Bitmap>
    ) {
        val mod = if (childWeight(child) != null) GlanceModifier.defaultWeight() else GlanceModifier
        RenderNode(node = child, data = data, widgetId = widgetId, extraModifier = mod, images = images)
    }

    private fun childWeight(node: UiNode): Float? = when (node) {
        is UiNode.ColumnNode -> node.weight?.takeIf { it > 0f }
        is UiNode.RowNode -> node.weight?.takeIf { it > 0f }
        is UiNode.BoxNode -> node.weight?.takeIf { it > 0f }
        is UiNode.LazyColumnNode -> node.weight?.takeIf { it > 0f }
        is UiNode.SpacerNode -> node.weight?.takeIf { it > 0f }
        is UiNode.ButtonNode -> node.weight?.takeIf { it > 0f }
        is UiNode.ImageNode -> node.weight?.takeIf { it > 0f }
        else -> null
    }

    private fun applyPadding(
        modifier: GlanceModifier,
        all: Int?,
        start: Int?,
        end: Int?,
        top: Int?,
        bottom: Int?
    ): GlanceModifier {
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
    fun ErrorFallbackCard(widgetId: String, errorMessage: String) {
        val radii = WidgetRadii.resolve(LocalContext.current)
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .background(GlanceTheme.colors.errorContainer)
                .cornerRadius(radii.outerDp.dp)
                .padding(16.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically,
            horizontalAlignment = Alignment.Horizontal.Start
        ) {
            Box(
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.error)
                    .cornerRadius(999.dp)
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${widgetId.uppercase()} • INVALID",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onError,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            Spacer(modifier = GlanceModifier.height(8.dp))
            Text(
                text = errorMessage.take(180),
                maxLines = 4,
                style = TextStyle(
                    color = GlanceTheme.colors.onErrorContainer,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }

    @Composable
    private fun buildGlassFillSheen(
        backgroundColor: String?,
        glass: Boolean?
    ): Bitmap {
        val context = LocalContext.current
        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val fillArgb = GlassSurfaceRenderer.resolveFillArgb(backgroundColor, isDark)
        val drawSheen = GlassSurfaceRenderer.shouldDrawGlassSheen(backgroundColor, glass)
        return GlassSurfaceRenderer.getOrRenderFillSheen(
            fillArgb = fillArgb,
            isDark = isDark,
            drawGlassSheen = drawSheen
        )
    }

    @Composable
    fun resolveColorProvider(
        tokenOrHex: String?,
        fallback: ColorProvider = GlanceTheme.colors.widgetBackground
    ): ColorProvider {
        if (tokenOrHex.isNullOrBlank()) return fallback
        val colors = GlanceTheme.colors
        val normalized = tokenOrHex.trim()

        return when (normalized) {
            "primary" -> colors.primary
            "onPrimary" -> colors.onPrimary
            "primaryContainer" -> colors.primaryContainer
            "onPrimaryContainer" -> colors.onPrimaryContainer
            "secondary" -> colors.secondary
            "onSecondary" -> colors.onSecondary
            "secondaryContainer" -> colors.secondaryContainer
            "onSecondaryContainer" -> colors.onSecondaryContainer
            "tertiary" -> colors.tertiary
            "onTertiary" -> colors.onTertiary
            "tertiaryContainer" -> colors.tertiaryContainer
            "onTertiaryContainer" -> colors.onTertiaryContainer
            "surface" -> colors.surface
            "surfaceContainerLow" -> colors.surface
            "surfaceContainer" -> colors.widgetBackground
            "surfaceContainerHigh" -> colors.surfaceVariant
            "surfaceContainerHighest" -> colors.secondaryContainer
            "surfaceVariant" -> colors.surfaceVariant
            "background" -> colors.background
            "onBackground" -> colors.onBackground
            "onSurface" -> colors.onSurface
            "onSurfaceVariant" -> colors.onSurfaceVariant
            "error" -> colors.error
            "onError" -> colors.onError
            "errorContainer" -> colors.errorContainer
            "onErrorContainer" -> colors.onErrorContainer
            "outline" -> colors.outline
            "inverseSurface" -> colors.inverseSurface
            "inverseOnSurface" -> colors.inverseOnSurface
            "inversePrimary" -> colors.inversePrimary
            else -> {
                val parsed = ColorParser.parseColorSpec(normalized)
                if (parsed != null) {
                    if (parsed.isSingleColor) {
                        ColorProvider(Color(parsed.dayArgb))
                    } else {
                        DayNightColorProvider(
                            day = Color(parsed.dayArgb),
                            night = Color(parsed.nightArgb)
                        )
                    }
                } else {
                    fallback
                }
            }
        }
    }

    private fun parseHorizontalAlignment(value: String?): Alignment.Horizontal =
        when (value?.lowercase()) {
            "center", "centerhorizontally" -> Alignment.Horizontal.CenterHorizontally
            "end", "right" -> Alignment.Horizontal.End
            else -> Alignment.Horizontal.Start
        }

    private fun parseVerticalAlignment(value: String?): Alignment.Vertical =
        when (value?.lowercase()) {
            "center", "centervertically" -> Alignment.Vertical.CenterVertically
            "bottom" -> Alignment.Vertical.Bottom
            else -> Alignment.Vertical.Top
        }

    private fun parseBoxAlignment(value: String?): Alignment =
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

    private fun parseFontWeight(value: String?): FontWeight =
        when (value?.lowercase()) {
            "bold", "extrabold", "semibold", "black" -> FontWeight.Bold
            "medium" -> FontWeight.Medium
            else -> FontWeight.Normal
        }

    private fun parseTextAlign(value: String?): TextAlign =
        when (value?.lowercase()) {
            "center" -> TextAlign.Center
            "end", "right" -> TextAlign.End
            else -> TextAlign.Start
        }

    private fun parseContentScale(value: String?): ContentScale =
        when (value?.lowercase()) {
            "crop", "fill" -> ContentScale.Crop
            "fillbounds", "fill_bounds", "bounds" -> ContentScale.FillBounds
            else -> ContentScale.Fit
        }

    /**
     * Builds the click [Action] for a widget tap.
     *
     * When the composing path knows the concrete `appWidgetId` (always true for home-screen
     * widgets, via [LocalTapAppWidgetId]), taps go straight to [WidgetTapReceiver] with that id
     * baked into a unique intent, so the tap can be answered with a direct `RemoteViews` push.
     * Without an id, the legacy Glance `ActionCallback` route is used.
     */
    @Composable
    private fun widgetTapAction(widgetId: String, action: TapAction): Action {
        val appWidgetId = LocalTapAppWidgetId.current
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            return actionRunCallback<BlueprintTapAction>(tapActionParameters(widgetId, action))
        }
        val context = LocalContext.current
        return actionSendBroadcast(
            WidgetTapReceiver.createIntent(
                context = context,
                appWidgetId = appWidgetId,
                widgetId = widgetId,
                action = action
            )
        )
    }

    private fun tapActionParameters(widgetId: String, action: TapAction): ActionParameters {
        val actionJson = BlueprintJson.encodeToString(TapAction.serializer(), action)
        return actionParametersOf(
            BlueprintTapAction.KEY_WIDGET_ID to widgetId,
            BlueprintTapAction.KEY_ACTION_JSON to actionJson
        )
    }
}

/**
 * The home-screen `appWidgetId` that tap actions in the current composition belong to.
 * Provided by [com.glancecanvas.widget.DynamicCanvasContent].
 */
val LocalTapAppWidgetId = staticCompositionLocalOf { AppWidgetManager.INVALID_APPWIDGET_ID }

class BlueprintTapAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val widgetId = parameters[KEY_WIDGET_ID] ?: return
        val actionJson = parameters[KEY_ACTION_JSON] ?: return
        val action = runCatching {
            BlueprintJson.decodeFromString(TapAction.serializer(), actionJson)
        }.getOrNull() ?: return

        // Legacy route for widgets still showing intents from an older render: resolve the
        // concrete appWidgetId so the tap is still answered with a direct push.
        val appWidgetId = runCatching {
            GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
        TapActionExecutor.execute(
            context = context,
            widgetId = widgetId,
            action = action,
            glanceId = glanceId,
            appWidgetId = appWidgetId
        )
    }

    companion object {
        val KEY_WIDGET_ID = ActionParameters.Key<String>("widget_id")
        val KEY_ACTION_JSON = ActionParameters.Key<String>("action_json")
    }
}
