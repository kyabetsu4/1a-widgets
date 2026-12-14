package com.glancecanvas

import com.glancecanvas.engine.BindingResolver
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
    fun firebasePayloadUnwrapper_handlesBothJsonObjectsAndEncodedStrings() {
        val rawObj = """{"id":"btc","name":"BTC"}"""
        val encodedStr = "\"{\\\"id\\\":\\\"btc\\\",\\\"name\\\":\\\"BTC\\\"}\""
        assertEquals(rawObj, FirebaseBlueprintSync.unwrapFirebaseJsonPayload(rawObj))
        assertEquals(rawObj, FirebaseBlueprintSync.unwrapFirebaseJsonPayload(encodedStr))
    }
}
