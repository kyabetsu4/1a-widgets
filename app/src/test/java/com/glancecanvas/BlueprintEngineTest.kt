package com.glancecanvas

import com.glancecanvas.engine.BindingResolver
import com.glancecanvas.engine.ColorParser
import com.glancecanvas.engine.GlassSurfaceRenderer
import com.glancecanvas.engine.ImageCache
import com.glancecanvas.engine.JsWidgetEngine
import com.glancecanvas.schema.BlueprintParseResult
import com.glancecanvas.schema.BlueprintParser
import com.glancecanvas.schema.DefaultBlueprints
import com.glancecanvas.schema.TapAction
import com.glancecanvas.schema.UiNode
import com.glancecanvas.schema.WidgetBlueprint
import com.glancecanvas.sync.FirebaseBlueprintSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlueprintEngineTest {

    @Test
    fun defaultPaydayJsWidget_roundTripsCleanly() {
        val raw = DefaultBlueprints.expressiveSampleJson("payday")
        val result = BlueprintParser.parse(raw)
        assertTrue("Expected Success, got $result", result is BlueprintParseResult.Success)
        val blueprint = (result as BlueprintParseResult.Success).blueprint
        assertEquals("payday", blueprint.id)
        assertEquals("Payday", blueprint.name)
        assertTrue(blueprint.isJsWidget)
    }

    @Test
    fun parser_acceptsRawJsWidgetDirectlyWithFences() {
        val raw = """
            ```js
            // @name Focus Timer
            widget = {
              name: "Focus Timer",
              refreshMinutes: 30,
              render(ctx) { return Surface({ color: M3.surfaceContainer }, Text("25:00")); }
            };
            ```
        """.trimIndent()
        val result = BlueprintParser.parse(raw)
        assertTrue("Expected Success, got $result", result is BlueprintParseResult.Success)
        val bp = (result as BlueprintParseResult.Success).blueprint
        assertEquals("focus-timer", bp.id)
        assertEquals("Focus Timer", bp.name)
        assertEquals(30, bp.refreshIntervalMinutes)
        assertTrue(bp.isJsWidget)
    }

    @Test
    fun jsSizeClassifier_mapsDimensionsAccurately() {
        assertEquals("compact", JsWidgetEngine.classifySize(72, 72))
        assertEquals("compact", JsWidgetEngine.classifySize(160, 64))
        assertEquals("compact", JsWidgetEngine.classifySize(72, 160))
        assertEquals("strip", JsWidgetEngine.classifySize(320, 68))
        assertEquals("small", JsWidgetEngine.classifySize(160, 160))
        assertEquals("wide", JsWidgetEngine.classifySize(320, 160))
        assertEquals("large", JsWidgetEngine.classifySize(320, 300))
    }

    @Test
    fun interactiveNodes_deserializeLazyColumnDotsAndJsAction() {
        val json = """
            {
              "id": "habit-card",
              "name": "Habits",
              "root": {
                "type": "column",
                "children": [
                  { "type": "dot_grid", "data": [1, 1, 0, 0], "columns": 4, "onTapActionName": "toggle" },
                  {
                    "type": "lazy_column",
                    "children": [
                      { "type": "checkbox", "label": "Deep work", "stateKey": "done" }
                    ]
                  },
                  {
                    "type": "button",
                    "label": "+",
                    "onTap": { "type": "js_action", "name": "add", "payload": "1" }
                  }
                ]
              }
            }
        """.trimIndent()

        val result = BlueprintParser.parse(json)
        assertTrue("Expected Success, got $result", result is BlueprintParseResult.Success)
        val col = (result as BlueprintParseResult.Success).blueprint.root as UiNode.ColumnNode
        val grid = col.children[0] as UiNode.DotGridNode
        assertEquals(listOf(1, 1, 0, 0), grid.data)
        assertEquals("toggle", grid.onTapActionName)
        assertTrue(col.children[1] is UiNode.LazyColumnNode)
        val btn = col.children[2] as UiNode.ButtonNode
        assertTrue(btn.onTap is TapAction.JsAction)
    }

    @Test
    fun parser_autoSlugifiesIdFromNameWhenOmitted() {
        val json = """
            {
              "name": "Morning Weather & Air!",
              "root": { "type": "text", "text": "Sunny" }
            }
        """.trimIndent()
        val result = BlueprintParser.parse(json)
        assertTrue(result is BlueprintParseResult.Success)
        val blueprint = (result as BlueprintParseResult.Success).blueprint
        assertEquals("morning-weather-air", blueprint.id)
        assertEquals("my-widget", WidgetBlueprint.slugify("  My_Widget!! "))
    }

    @Test
    fun parser_rejectsMalformedJsonGracefully() {
        val result = BlueprintParser.parse("""{ "id": "bad", "unknownField": true }""")
        assertTrue(result is BlueprintParseResult.Error)
    }

    @Test
    fun bindingResolver_replacesTokensAndParsesFloats() {
        val data = mapOf("now" to "14:30", "battery" to "78", "battery_state" to "CHARGING")
        assertEquals("LIVE • CHARGING", BindingResolver.resolveTokens("LIVE • {{battery_state}}", data))
        assertEquals(78f, BindingResolver.resolveFloat("{{battery}}", data), 0.001f)
    }

    @Test
    fun imageNode_deserializesInsideBoxNode() {
        val json = """
            {
              "id": "weather-sprite",
              "name": "Weather Sprite",
              "root": {
                "type": "box",
                "children": [
                  { "type": "Image", "url": "{{icon}}" }
                ]
              }
            }
        """.trimIndent()
        val result = BlueprintParser.parse(json)
        assertTrue(result is BlueprintParseResult.Success)
        val images = ImageCache.collectImageNodes((result as BlueprintParseResult.Success).blueprint.root!!)
        assertEquals(1, images.size)
    }

    @Test
    fun imageCache_collectsImagesRecursivelyIncludingLazyColumn() {
        val spriteIds = listOf(478, 591, 727, 892, 987, 1004, 1021, 1022, 1023, 1024)
        val rows = spriteIds.chunked(2).map { pair ->
            UiNode.RowNode(
                children = pair.map { id ->
                    UiNode.ImageNode(
                        url = "https://raw.githubusercontent.com/PokeAPI/sprites/master/sprites/pokemon/$id.png",
                        width = 36,
                        height = 36,
                        cornerRadius = 0,
                        contentScale = "fit"
                    )
                }
            )
        }
        val root = UiNode.BoxNode(
            children = listOf(
                UiNode.ColumnNode(
                    children = listOf(
                        UiNode.LazyColumnNode(children = rows)
                    )
                )
            )
        )

        val collected = ImageCache.collectImageNodes(root)
        assertEquals(10, collected.size)
        assertTrue(collected.first().url.endsWith("/478.png"))
        assertTrue(collected.last().url.endsWith("/1024.png"))
    }

    @Test
    fun imageCache_downsamplingCapsAt256PxAndNeverUpscalesSprites() {
        // 40dp at 3x density = 120px (< 256px cap)
        assertEquals(120, ImageCache.computeTargetMaxPx(40, 40, 3.0f))
        // 200dp at 3x density = 600px -> capped at 256px for Binder safety
        assertEquals(ImageCache.MAX_BITMAP_EDGE_PX, ImageCache.computeTargetMaxPx(200, 200, 3.0f))
        // 96x96 PokéAPI sprite should never be upscaled
        assertEquals(96 to 96, ImageCache.computeScaledDimensions(96, 96, 256))
        // 1024x512 remote image scales down preserving aspect ratio
        assertEquals(256 to 128, ImageCache.computeScaledDimensions(1024, 512, 256))
        // Power-of-2 inSampleSize for 1024px -> 256px is 4
        assertEquals(4, ImageCache.calculateInSampleSize(1024, 1024, 256))
        assertEquals(1, ImageCache.calculateInSampleSize(96, 96, 256))
    }

    @Test
    fun imageNode_deserializesModifierAndScaleFields() {
        val json = """
            {
              "id": "vgc-pairings",
              "name": "VGC Pairings",
              "root": {
                "type": "Image",
                "url": "https://raw.githubusercontent.com/PokeAPI/sprites/master/sprites/pokemon/478.png",
                "width": 36,
                "height": 36,
                "cornerRadius": 0,
                "contentScale": "crop",
                "padding": 2,
                "backgroundColor": "surfaceContainerHigh",
                "weight": 1.0,
                "onTap": { "type": "js_action", "name": "toggleMode", "payload": "leads" }
              }
            }
        """.trimIndent()
        val result = BlueprintParser.parse(json)
        assertTrue("Expected Success, got $result", result is BlueprintParseResult.Success)
        val img = (result as BlueprintParseResult.Success).blueprint.root as UiNode.ImageNode
        assertEquals(36, img.width)
        assertEquals(36, img.height)
        assertEquals(0, img.cornerRadius)
        assertEquals("crop", img.contentScale)
        assertEquals(2, img.padding)
        assertEquals("surfaceContainerHigh", img.backgroundColor)
        assertEquals(1.0f, img.weight)
        assertTrue(img.onTap is TapAction.JsAction)
    }

    @Test
    fun colorParser_preservesRgbAndArgbAlphaBytes() {
        val opaque = ColorParser.parseHexArgb("#F4F8FA")!!
        assertEquals(0xFF, ColorParser.alphaOf(opaque))
        assertEquals(0xFFF4F8FA.toInt(), opaque)

        val lightGlass = ColorParser.parseHexArgb("#A8F4F8FA")!!
        assertEquals(0xA8, ColorParser.alphaOf(lightGlass))
        assertEquals(0xA8F4F8FA.toInt(), lightGlass)

        val darkGlass = ColorParser.parseHexArgb("#6B12171E")!!
        assertEquals(0x6B, ColorParser.alphaOf(darkGlass))
        assertEquals(0x6B12171E.toInt(), darkGlass)

        val pair = ColorParser.parseColorSpec("#A8F4F8FA|#9612171E")!!
        assertEquals(0xA8, pair.dayAlpha)
        assertEquals(0x96, pair.nightAlpha)
        assertTrue(pair.hasTranslucency)

        assertEquals(0x00000000, ColorParser.parseHexArgb("transparent"))
        assertEquals(null, ColorParser.parseColorSpec("surfaceContainer"))
    }

    @Test
    fun glassSurface_enablesForTranslucentAndHonorsOptOut() {
        // Opaque M3 and 6-digit hex stay on standard flat background path
        assertEquals(false, GlassSurfaceRenderer.shouldUseGlassBackdrop("surfaceContainer", null, null))
        assertEquals(false, GlassSurfaceRenderer.shouldUseGlassBackdrop("#FFFFFF|#12171E", null, null))

        // Translucent #AARRGGBB auto-enables frosted glass
        assertTrue(GlassSurfaceRenderer.shouldUseGlassBackdrop("#A8F4F8FA|#9612171E", null, null))
        assertTrue(GlassSurfaceRenderer.shouldDrawGlassSheen("#A8F4F8FA|#9612171E", null))

        // glass: false opts out of frosted sheen while keeping alpha backdrop
        assertTrue(GlassSurfaceRenderer.shouldUseGlassBackdrop("#A8F4F8FA", false, null))
        assertEquals(false, GlassSurfaceRenderer.shouldDrawGlassSheen("#A8F4F8FA", false))

        // Explicit glass: true enables frosted glass even on M3 tokens
        assertTrue(GlassSurfaceRenderer.shouldUseGlassBackdrop("surfaceContainer", true, null))
        assertTrue(GlassSurfaceRenderer.shouldDrawGlassSheen("surfaceContainer", true))
    }

    @Test
    fun glassSurfaceNode_deserializesGlassAndBorderFields() {
        val json = """
            {
              "id": "frosted-card",
              "name": "Frosted Card",
              "root": {
                "type": "box",
                "backgroundColor": "#A8F4F8FA|#9612171E",
                "cornerRadius": 28,
                "glass": true,
                "borderColor": "#66FFFFFF|#33FFFFFF",
                "borderWidth": 1.5,
                "children": []
              }
            }
        """.trimIndent()
        val result = BlueprintParser.parse(json)
        assertTrue("Expected Success, got $result", result is BlueprintParseResult.Success)
        val box = (result as BlueprintParseResult.Success).blueprint.root as UiNode.BoxNode
        assertEquals(true, box.glass)
        assertEquals("#66FFFFFF|#33FFFFFF", box.borderColor)
        assertEquals(1.5f, box.borderWidth)
    }

    @Test
    fun firebasePayloadUnwrapper_handlesBothJsonObjectsAndEncodedStrings() {
        val rawObj = """{"id":"btc","name":"BTC"}"""
        val encodedStr = "\"{\\\"id\\\":\\\"btc\\\",\\\"name\\\":\\\"BTC\\\"}\""
        assertEquals(rawObj, FirebaseBlueprintSync.unwrapFirebaseJsonPayload(rawObj))
        assertEquals(rawObj, FirebaseBlueprintSync.unwrapFirebaseJsonPayload(encodedStr))
    }
}
