package com.glancecanvas.engine

/**
 * Pure-Kotlin ARGB color parser supporting `#RRGGBB`, `#AARRGGBB`, `#RGB`, `#ARGB`,
 * `rgb(...)`, `rgba(...)`, `transparent`, and GlanceCanvas `light|dark` ColorProvider pairs.
 * Preserves full 8-bit alpha without depending on Android's `Color.parseColor` (making it
 * 100% JVM unit-testable and safe against malformed strings).
 */
data class ParsedColorPair(
    val dayArgb: Int,
    val nightArgb: Int
) {
    val isSingleColor: Boolean get() = dayArgb == nightArgb

    val dayAlpha: Int get() = (dayArgb ushr 24) and 0xFF
    val nightAlpha: Int get() = (nightArgb ushr 24) and 0xFF

    val hasTranslucency: Boolean get() = dayAlpha < 0xFF || nightAlpha < 0xFF

    fun forTheme(isDark: Boolean): Int = if (isDark) nightArgb else dayArgb
}

object ColorParser {

    private val rgbaRegex = Regex(
        """^rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})(?:\s*,\s*([0-9]*\.?[0-9]+))?\s*\)$""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Parses a color string (`#RRGGBB`, `#AARRGGBB`, `#RGB`, `#ARGB`, `rgb(...)`, `rgba(...)`,
     * or `transparent`) into a packed 32-bit ARGB Int with full alpha intact.
     * Returns `null` for M3 semantic tokens (e.g. `surfaceContainer`) or invalid strings.
     */
    fun parseHexArgb(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        if (s.equals("transparent", ignoreCase = true)) return 0x00000000

        if (s.startsWith("#")) {
            val hex = s.substring(1)
            return when (hex.length) {
                6 -> {
                    val rgb = hex.toLongOrNull(16) ?: return null
                    (0xFF000000L or rgb).toInt()
                }
                8 -> {
                    val argb = hex.toLongOrNull(16) ?: return null
                    argb.toInt()
                }
                3 -> {
                    val r = hex.substring(0, 1).toIntOrNull(16) ?: return null
                    val g = hex.substring(1, 2).toIntOrNull(16) ?: return null
                    val b = hex.substring(2, 3).toIntOrNull(16) ?: return null
                    (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
                }
                4 -> {
                    val a = hex.substring(0, 1).toIntOrNull(16) ?: return null
                    val r = hex.substring(1, 2).toIntOrNull(16) ?: return null
                    val g = hex.substring(2, 3).toIntOrNull(16) ?: return null
                    val b = hex.substring(3, 4).toIntOrNull(16) ?: return null
                    ((a * 17) shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
                }
                else -> null
            }
        }

        val match = rgbaRegex.matchEntire(s)
        if (match != null) {
            val r = match.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val g = match.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val b = match.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
            val alphaStr = match.groupValues[4]
            val a = if (alphaStr.isEmpty()) {
                255
            } else {
                val f = alphaStr.toFloatOrNull() ?: return null
                (f.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        return null
    }

    /**
     * Parses a single color or a `light|dark` ColorProvider pair into [ParsedColorPair].
     * Returns `null` for M3 tokens (which should be resolved by Material You / GlanceTheme).
     */
    fun parseColorSpec(tokenOrHex: String?): ParsedColorPair? {
        if (tokenOrHex.isNullOrBlank()) return null
        val trimmed = tokenOrHex.trim()
        if (trimmed.contains("|")) {
            val parts = trimmed.split("|", limit = 2)
            val day = parseHexArgb(parts[0]) ?: return null
            val night = parseHexArgb(parts[1]) ?: return null
            return ParsedColorPair(dayArgb = day, nightArgb = night)
        }
        val single = parseHexArgb(trimmed) ?: return null
        return ParsedColorPair(dayArgb = single, nightArgb = single)
    }

    fun alphaOf(argb: Int): Int = (argb ushr 24) and 0xFF

    fun isTranslucent(tokenOrHex: String?): Boolean =
        parseColorSpec(tokenOrHex)?.hasTranslucency == true
}
