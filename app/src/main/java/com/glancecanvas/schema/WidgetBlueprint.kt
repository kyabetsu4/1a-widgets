package com.glancecanvas.schema

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val BlueprintJson: Json = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = false
    encodeDefaults = true
    prettyPrint = true
    isLenient = false
}

@Serializable
data class WidgetBlueprint(
    val id: String = "",
    val name: String,
    val refreshIntervalMinutes: Int = 15,
    val widthDp: Int = 160,
    val heightDp: Int = 160,
    val initialState: Map<String, String> = emptyMap(),
    val dataSources: List<DataSource> = emptyList(),
    val script: String? = null,
    val root: UiNode? = null,
    val onTap: TapAction? = null,
    val html: String? = null,
    /** `null` = use the launcher's native widget radius (`system_app_widget_background_radius`). */
    val cornerRadius: Int? = null
) {
    init {
        require(!script.isNullOrBlank() || root != null || !html.isNullOrBlank()) {
            "WidgetBlueprint must define 'script' (JS), 'root' (UiNode), or 'html'"
        }
    }

    val isJsWidget: Boolean get() = !script.isNullOrBlank()
    val isHtmlWidget: Boolean get() = !isJsWidget && root == null && !html.isNullOrBlank()

    fun effectiveId(): String {
        val raw = id.ifBlank { name }
        return slugify(raw)
    }

    fun normalized(): WidgetBlueprint = copy(id = effectiveId())

    companion object {
        private val nonSlugChars = Regex("[^a-z0-9-]+")
        private val multiHyphen = Regex("-+")

        fun slugify(input: String): String {
            val slug = input.trim()
                .lowercase()
                .replace(' ', '-')
                .replace('_', '-')
                .replace(nonSlugChars, "")
                .replace(multiHyphen, "-")
                .trim('-')
            return slug.ifEmpty { "widget" }
        }
    }
}

@Serializable
sealed class DataSource {
    abstract val key: String

    @Serializable
    @SerialName("device_battery")
    data class DeviceBattery(
        override val key: String
    ) : DataSource()

    @Serializable
    @SerialName("current_time")
    data class CurrentTime(
        override val key: String,
        val pattern: String = "HH:mm"
    ) : DataSource()

    @Serializable
    @SerialName("http_get")
    data class HttpGet(
        override val key: String,
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val jsonPath: String
    ) : DataSource()

    @Serializable
    @SerialName("static_value")
    data class StaticValue(
        override val key: String,
        val value: String
    ) : DataSource()
}

@Serializable
sealed class UiNode {
    @Serializable
    @SerialName("column")
    data class ColumnNode(
        val padding: Int? = null,
        val paddingStart: Int? = null,
        val paddingEnd: Int? = null,
        val paddingTop: Int? = null,
        val paddingBottom: Int? = null,
        val backgroundColor: String? = null,
        val cornerRadius: Int? = null,
        val glass: Boolean? = null,
        val borderColor: String? = null,
        val borderWidth: Float? = null,
        val horizontalAlignment: String? = null,
        val verticalAlignment: String? = null,
        val width: Int? = null,
        val height: Int? = null,
        val weight: Float? = null,
        val fillMaxWidth: Boolean = false,
        val fillMaxHeight: Boolean = false,
        val onTap: TapAction? = null,
        val children: List<UiNode> = emptyList()
    ) : UiNode()

    @Serializable
    @SerialName("row")
    data class RowNode(
        val padding: Int? = null,
        val paddingStart: Int? = null,
        val paddingEnd: Int? = null,
        val paddingTop: Int? = null,
        val paddingBottom: Int? = null,
        val backgroundColor: String? = null,
        val cornerRadius: Int? = null,
        val glass: Boolean? = null,
        val borderColor: String? = null,
        val borderWidth: Float? = null,
        val horizontalAlignment: String? = null,
        val verticalAlignment: String? = null,
        val width: Int? = null,
        val height: Int? = null,
        val weight: Float? = null,
        val fillMaxWidth: Boolean = false,
        val fillMaxHeight: Boolean = false,
        val onTap: TapAction? = null,
        val children: List<UiNode> = emptyList()
    ) : UiNode()

    @Serializable
    @SerialName("box")
    data class BoxNode(
        val padding: Int? = null,
        val paddingStart: Int? = null,
        val paddingEnd: Int? = null,
        val paddingTop: Int? = null,
        val paddingBottom: Int? = null,
        val backgroundColor: String? = null,
        val cornerRadius: Int? = null,
        val glass: Boolean? = null,
        val borderColor: String? = null,
        val borderWidth: Float? = null,
        val contentAlignment: String? = "center",
        val width: Int? = null,
        val height: Int? = null,
        val weight: Float? = null,
        val fillMaxWidth: Boolean = false,
        val fillMaxHeight: Boolean = false,
        val onTap: TapAction? = null,
        val children: List<UiNode> = emptyList()
    ) : UiNode()

    @Serializable
    @SerialName("lazy_column")
    data class LazyColumnNode(
        val padding: Int? = null,
        val backgroundColor: String? = null,
        val cornerRadius: Int? = null,
        val spacing: Int = 8,
        val weight: Float? = null,
        val fillMaxWidth: Boolean = true,
        val fillMaxHeight: Boolean = true,
        val children: List<UiNode> = emptyList()
    ) : UiNode()

    @Serializable
    @SerialName("text")
    data class TextNode(
        val text: String,
        val fontSize: Int = 14,
        val fontWeight: String = "normal",
        val letterSpacing: Float = 0f,
        val color: String = "onSurface",
        val maxLines: Int = 3,
        val textAlign: String? = null,
        val onTap: TapAction? = null
    ) : UiNode()

    @Serializable
    @SerialName("spacer")
    data class SpacerNode(
        val width: Int = 0,
        val height: Int = 0,
        val weight: Float? = null
    ) : UiNode()

    @Serializable
    @SerialName("button")
    data class ButtonNode(
        val label: String,
        val backgroundColor: String = "primaryContainer",
        val textColor: String = "onPrimaryContainer",
        val cornerRadius: Int = 999,
        val fontSize: Int = 13,
        val paddingHorizontal: Int = 14,
        val paddingVertical: Int = 8,
        val weight: Float? = null,
        val onTap: TapAction
    ) : UiNode()

    @Serializable
    @SerialName("checkbox")
    data class CheckboxNode(
        val label: String,
        val stateKey: String,
        val checkedColor: String = "primary",
        val uncheckedColor: String = "surfaceContainerHighest",
        val textColor: String = "onSurface",
        val fontSize: Int = 14
    ) : UiNode()

    @Serializable
    @SerialName("dot_grid")
    data class DotGridNode(
        val total: Int = 15,
        val filled: String = "0",
        val data: List<Int>? = null,
        val columns: Int = 5,
        val activeColor: String = "primary",
        val inactiveColor: String = "surfaceContainerHighest",
        val dotSize: Int = 16,
        val gap: Int = 6,
        val interactiveStatePrefix: String? = null,
        val onTapActionName: String? = null
    ) : UiNode()

    @Serializable
    @SerialName("progress_bar")
    data class ProgressBarNode(
        val progress: String,
        val max: Float = 100f,
        val color: String = "primary",
        val backgroundColor: String = "surfaceContainerHighest",
        val height: Int = 12
    ) : UiNode()

    @Serializable
    @SerialName("badge")
    data class BadgeNode(
        val text: String,
        val backgroundColor: String = "tertiaryContainer",
        val textColor: String = "onTertiaryContainer",
        val cornerRadius: Int = 999,
        val onTap: TapAction? = null
    ) : UiNode()

    @Serializable
    @SerialName("Image")
    data class ImageNode(
        val url: String,
        val width: Int = 40,
        val height: Int = 40,
        val cornerRadius: Int = 12,
        val contentScale: String = "fit",
        val padding: Int? = null,
        val backgroundColor: String? = null,
        val weight: Float? = null,
        val onTap: TapAction? = null
    ) : UiNode()
}

@Serializable
sealed class TapAction {
    @Serializable
    @SerialName("refresh_widget")
    data object RefreshWidget : TapAction()

    @Serializable
    @SerialName("js_action")
    data class JsAction(
        val name: String,
        val payload: String = ""
    ) : TapAction()

    @Serializable
    @SerialName("increment")
    data class Increment(
        val key: String,
        val step: Int = 1,
        val min: Int = 0,
        val max: Int = 999
    ) : TapAction()

    @Serializable
    @SerialName("decrement")
    data class Decrement(
        val key: String,
        val step: Int = 1,
        val min: Int = 0,
        val max: Int = 999
    ) : TapAction()

    @Serializable
    @SerialName("toggle")
    data class Toggle(
        val key: String,
        val onValue: String = "true",
        val offValue: String = "false"
    ) : TapAction()

    @Serializable
    @SerialName("cycle")
    data class Cycle(
        val key: String,
        val values: List<String>
    ) : TapAction()

    @Serializable
    @SerialName("set_state")
    data class SetState(
        val key: String,
        val value: String
    ) : TapAction()

    @Serializable
    @SerialName("http_post")
    data class HttpPost(
        val url: String,
        val body: String = "{}"
    ) : TapAction()

    @Serializable
    @SerialName("open_url")
    data class OpenUrl(
        val url: String
    ) : TapAction()
}

sealed class BlueprintParseResult {
    data class Success(val blueprint: WidgetBlueprint) : BlueprintParseResult()
    data class Error(val message: String) : BlueprintParseResult()
}

object BlueprintParser {
    private val jsCommentNameRegex = Regex("""//\s*@name\s+(.+)""")
    private val jsWidgetNameRegex = Regex("""\bname\s*:\s*["']([^"']+)["']""")
    private val jsRefreshRegex = Regex("""\brefreshMinutes\s*:\s*(\d+)""")

    fun parse(rawInput: String): BlueprintParseResult {
        val cleaned = extractFencedContent(rawInput)
        if (cleaned.isBlank()) {
            return BlueprintParseResult.Error("Empty widget blueprint")
        }

        // JSON blueprint
        if (cleaned.startsWith("{")) {
            return try {
                val blueprint = BlueprintJson.decodeFromString(WidgetBlueprint.serializer(), cleaned)
                    .normalized()
                BlueprintParseResult.Success(blueprint)
            } catch (e: Exception) {
                BlueprintParseResult.Error(e.message ?: e.javaClass.simpleName)
            }
        }

        // Raw JavaScript widget (e.g. `widget = { render(ctx) { ... } }`)
        if (cleaned.contains("widget") && cleaned.contains("render")) {
            val extractedName = jsCommentNameRegex.find(cleaned)?.groupValues?.get(1)?.trim()
                ?: jsWidgetNameRegex.find(cleaned)?.groupValues?.get(1)?.trim()
                ?: "Custom Widget"
            val refresh = jsRefreshRegex.find(cleaned)?.groupValues?.get(1)?.toIntOrNull() ?: 60
            val bp = WidgetBlueprint(
                id = WidgetBlueprint.slugify(extractedName),
                name = extractedName,
                refreshIntervalMinutes = refresh,
                script = cleaned
            ).normalized()
            return BlueprintParseResult.Success(bp)
        }

        return BlueprintParseResult.Error(
            "Expected a JavaScript widget (defining `widget = { render(ctx) { ... } }`) or a JSON WidgetBlueprint."
        )
    }

    fun extractFencedContent(input: String): String {
        val trimmed = input.trim()
        if (trimmed.startsWith("```")) {
            val firstNewline = trimmed.indexOf('\n')
            val lastFence = trimmed.lastIndexOf("```")
            if (firstNewline != -1 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).trim()
            }
        }
        return trimmed
    }
}
