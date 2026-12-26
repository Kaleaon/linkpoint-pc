package app.linkpoint.pc

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.awt.Color
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Editable custom theme token definition matching upstream `EDITABLE_THEME_TOKENS`
 * in `linkpoint-design/docs/react/src/theme/customTheme.js` and Android `CustomTheme.kt`.
 */
data class PcEditableThemeToken(
    val key: String,
    val label: String,
    val optional: Boolean = false,
)

/**
 * Audited foreground/background pair matching upstream `CUSTOM_THEME_CONTRAST_PAIRS`.
 */
data class PcThemeContrastPair(
    val label: String,
    val foregroundKey: String,
    val backgroundKey: String,
)

/**
 * Live contrast warning emitted when a raw or derived token pair falls below WCAG AA (4.5:1).
 */
data class PcThemeContrastWarning(
    val label: String,
    val foregroundKey: String,
    val backgroundKey: String,
    val ratio: Double,
)

/**
 * Quick color swatch matching Android `CustomThemeStudioSection.kt`.
 */
data class PcQuickPickerSwatch(
    val hex: String,
    val name: String,
)

/**
 * Version 1 custom theme payload compatible with upstream `linkpoint-design` and Linkpoint Android.
 * Shell-agnostic pure-Kotlin model suitable for Swing and future WinUI 3 reuse.
 */
data class PcCustomTheme(
    val version: Int = PcCustomThemeCodec.SCHEMA_VERSION,
    val active: Boolean = true,
    val name: String = PcCustomThemeCodec.DEFAULT_THEME_NAME,
    val colors: Map<String, String> = emptyMap(),
)

/**
 * Structured validation failure returned by [PcCustomThemeCodec.validateThemeJson].
 */
sealed interface PcThemeValidationError {
    data object EmptyInput : PcThemeValidationError
    data class FileTooLarge(val sizeKb: Int, val maxKb: Int) : PcThemeValidationError
    data class InvalidJsonSyntax(val detail: String?) : PcThemeValidationError
    data class NonObjectRoot(val actualType: String) : PcThemeValidationError
    data class UnsupportedVersion(
        val version: String,
        val supportedVersion: Int = PcCustomThemeCodec.SCHEMA_VERSION,
    ) : PcThemeValidationError
    data object MissingColorsObject : PcThemeValidationError
    data class MissingRequiredToken(
        val tokenKey: String,
        val label: String,
    ) : PcThemeValidationError
    data class NonStringToken(val tokenKey: String, val actualType: String) : PcThemeValidationError
    data class InvalidHexColor(val tokenKey: String, val rawValue: String) : PcThemeValidationError

    fun formatMessage(): String = when (this) {
        EmptyInput -> "Theme JSON input is empty."
        is FileTooLarge -> "Theme JSON is too large ($sizeKb KB; max $maxKb KB)."
        is InvalidJsonSyntax -> "Invalid JSON syntax: ${detail?.takeIf { it.isNotBlank() } ?: "malformed JSON"}"
        is NonObjectRoot -> "Theme JSON root must be an object (found $actualType)."
        is UnsupportedVersion -> "Unsupported theme version '$version' (expected $supportedVersion)."
        MissingColorsObject -> "Missing required 'colors' object."
        is MissingRequiredToken -> "Missing required color token '$tokenKey' ($label)."
        is NonStringToken -> "Color token '$tokenKey' must be a hex string (found $actualType)."
        is InvalidHexColor -> "Color token '$tokenKey' has invalid hex color '$rawValue' (expected #RGB or #RRGGBB)."
    }
}

/**
 * Diagnostic result returned by [PcCustomThemeCodec.validateThemeJson].
 */
data class PcThemeValidationResult(
    val valid: Boolean,
    val errors: List<PcThemeValidationError>,
    val theme: PcCustomTheme?,
)

/**
 * Pure Kotlin implementation of the upstream Linkpoint v1 custom theme schema,
 * validator (`themeValidator.js`), 34-pair WCAG AA contrast auditor and surface token
 * derivation (`customTheme.js`), base64url share codec, and [PcPaletteDef] merge helper.
 */
object PcCustomThemeCodec {
    const val SCHEMA_VERSION: Int = 1
    const val MAX_THEME_FILE_SIZE: Int = 500 * 1024 // 500 KB
    const val MAX_THEME_NAME_LENGTH: Int = 48
    const val DEFAULT_THEME_NAME: String = "My Linkpoint theme"
    const val CONTRAST_AA_MIN: Double = PcColorContrast.WCAG_AA_TEXT
    const val SHARE_LINK_PREFIX: String = "https://linkpoint.app/?theme="

    private val HEX_REGEX = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
    private val HEX_SHORT_REGEX = Regex("^#[0-9a-fA-F]{3}$")

    private val prettyJson = Json { prettyPrint = true }
    private val compactJson = Json { prettyPrint = false }

    val OPTIONAL_THEME_TOKENS: Set<String> = setOf(
        "onerr",
        "onok",
        "onwarn",
        "muted",
    )

    val EDITABLE_THEME_TOKENS: List<PcEditableThemeToken> = listOf(
        PcEditableThemeToken("pri", "Primary"),
        PcEditableThemeToken("sec", "Secondary"),
        PcEditableThemeToken("sec2", "Accent"),
        PcEditableThemeToken("bg", "Background"),
        PcEditableThemeToken("surf", "Surface"),
        PcEditableThemeToken("surf2", "Elevated Surface"),
        PcEditableThemeToken("ink", "Primary Text"),
        PcEditableThemeToken("ink2", "Secondary Text"),
        PcEditableThemeToken("ok", "Success"),
        PcEditableThemeToken("warn", "Warning"),
        PcEditableThemeToken("err", "Error"),
        PcEditableThemeToken("onerr", "On Error", optional = true),
        PcEditableThemeToken("onok", "On Success", optional = true),
        PcEditableThemeToken("onwarn", "On Warning", optional = true),
        PcEditableThemeToken("muted", "Muted Text", optional = true),
    )

    val QUICK_PICKER_SWATCHES: List<PcQuickPickerSwatch> = listOf(
        PcQuickPickerSwatch("#22FF88", "Neon Green"),
        PcQuickPickerSwatch("#00E477", "Emerald"),
        PcQuickPickerSwatch("#FFBD58", "Amber"),
        PcQuickPickerSwatch("#6EC1FF", "Sky Blue"),
        PcQuickPickerSwatch("#D278FF", "Violet"),
        PcQuickPickerSwatch("#FF6B7A", "Coral Red"),
        PcQuickPickerSwatch("#DFE3E1", "Soft White"),
        PcQuickPickerSwatch("#0A0F0E", "Obsidian"),
    )

    val CUSTOM_THEME_CONTRAST_PAIRS: List<PcThemeContrastPair> = listOf(
        PcThemeContrastPair("Primary text on Background", "ink", "bg"),
        PcThemeContrastPair("Primary text on Surface", "ink", "surf"),
        PcThemeContrastPair("Primary text on Elevated Surface", "ink", "surf2"),
        PcThemeContrastPair("Primary text on Surface Container Low", "ink", "surfaceContainerLow"),
        PcThemeContrastPair("Primary text on Surface Container", "ink", "surfaceContainer"),
        PcThemeContrastPair("Primary text on Surface Container High", "ink", "surfaceContainerHigh"),
        PcThemeContrastPair("Primary text on Primary Container", "ink", "priC"),
        PcThemeContrastPair("Secondary text on Background", "ink2", "bg"),
        PcThemeContrastPair("Secondary text on Surface", "ink2", "surf"),
        PcThemeContrastPair("Secondary text on Elevated Surface", "ink2", "surf2"),
        PcThemeContrastPair("Secondary text on Surface Container Low", "ink2", "surfaceContainerLow"),
        PcThemeContrastPair("Secondary text on Surface Container", "ink2", "surfaceContainer"),
        PcThemeContrastPair("Secondary text on Surface Container High", "ink2", "surfaceContainerHigh"),
        PcThemeContrastPair("Muted text on Background", "muted", "bg"),
        PcThemeContrastPair("Muted text on Surface", "muted", "surf"),
        PcThemeContrastPair("Muted text on Elevated Surface", "muted", "surf2"),
        PcThemeContrastPair("Primary accent on Background", "pri", "bg"),
        PcThemeContrastPair("Primary accent on Surface", "pri", "surf"),
        PcThemeContrastPair("Secondary accent on Background", "sec", "bg"),
        PcThemeContrastPair("Secondary accent on Surface", "sec", "surf"),
        PcThemeContrastPair("Tertiary accent on Background", "sec2", "bg"),
        PcThemeContrastPair("Tertiary accent on Surface", "sec2", "surf"),
        PcThemeContrastPair("Success on Background", "ok", "bg"),
        PcThemeContrastPair("Success on Surface", "ok", "surf"),
        PcThemeContrastPair("Success on Elevated Surface", "ok", "surf2"),
        PcThemeContrastPair("Warning on Background", "warn", "bg"),
        PcThemeContrastPair("Warning on Surface", "warn", "surf"),
        PcThemeContrastPair("Warning on Elevated Surface", "warn", "surf2"),
        PcThemeContrastPair("Error on Background", "err", "bg"),
        PcThemeContrastPair("Error on Surface", "err", "surf"),
        PcThemeContrastPair("Error on Elevated Surface", "err", "surf2"),
        PcThemeContrastPair("On Success on Success", "onok", "ok"),
        PcThemeContrastPair("On Warning on Warning", "onwarn", "warn"),
        PcThemeContrastPair("On Error on Error", "onerr", "err"),
    )

    /** Normalizes a 3-digit or 6-digit hex color (`#RGB` -> `#RRGGBB`, uppercase). */
    fun normalizeHexColor(hex: String): String {
        val trimmed = hex.trim()
        if (HEX_SHORT_REGEX.matches(trimmed)) {
            val r = trimmed[1]
            val g = trimmed[2]
            val b = trimmed[3]
            return "#$r$r$g$g$b$b".uppercase(Locale.US)
        }
        return trimmed.uppercase(Locale.US)
    }

    /** Returns true when [hex] is a valid `#RGB` or `#RRGGBB` color string. */
    fun isValidHexColor(hex: String): Boolean = HEX_REGEX.matches(hex.trim())

    /** Parses a `#RGB` or `#RRGGBB` string into an opaque ARGB [Long] (`0xFFRRGGBB`), or null if invalid. */
    fun parseHexToArgbLong(hex: String): Long? {
        if (!isValidHexColor(hex)) return null
        val normalized = normalizeHexColor(hex)
        val rgb = normalized.substring(1).toLongOrNull(16) ?: return null
        return 0xFF000000L or rgb
    }

    /** Parses a `#RGB` or `#RRGGBB` string into an AWT [Color], or null if invalid. */
    fun parseHexToColor(hex: String): Color? = parseHexToArgbLong(hex)?.let { Color(it.toInt(), true) }

    /** Formats an opaque ARGB [Long] (`0xFFRRGGBB`) as uppercase `#RRGGBB`. */
    fun argbLongToHex(argb: Long): String {
        val rgb = argb and 0xFFFFFFL
        return String.format(Locale.US, "#%06X", rgb)
    }

    /** Formats an AWT [Color] as uppercase `#RRGGBB`. */
    fun colorToHex(color: Color): String =
        String.format(Locale.US, "#%02X%02X%02X", color.red, color.green, color.blue)

    /**
     * Trims and caps a custom theme name to [MAX_THEME_NAME_LENGTH] characters,
     * falling back to [DEFAULT_THEME_NAME] when blank.
     */
    fun normalizeThemeName(raw: String?): String = raw
        ?.trim()
        ?.take(MAX_THEME_NAME_LENGTH)
        ?.ifEmpty { DEFAULT_THEME_NAME }
        ?: DEFAULT_THEME_NAME

    /**
     * Validates a version 1 theme JSON payload matching upstream `validateThemeJson`.
     */
    fun validateThemeJson(
        jsonInput: String?,
        maxBytes: Int = MAX_THEME_FILE_SIZE,
    ): PcThemeValidationResult {
        if (jsonInput.isNullOrEmpty()) {
            return PcThemeValidationResult(
                valid = false,
                errors = listOf(PcThemeValidationError.EmptyInput),
                theme = null,
            )
        }

        val byteLength = maxOf(jsonInput.length, jsonInput.toByteArray(Charsets.UTF_8).size)
        if (byteLength > maxBytes) {
            val sizeKb = (byteLength / 1024.0).roundToInt()
            val maxKb = (maxBytes / 1024.0).roundToInt()
            return PcThemeValidationResult(
                valid = false,
                errors = listOf(PcThemeValidationError.FileTooLarge(sizeKb = sizeKb, maxKb = maxKb)),
                theme = null,
            )
        }

        val parsed = try {
            compactJson.parseToJsonElement(jsonInput)
        } catch (err: SerializationException) {
            return PcThemeValidationResult(
                valid = false,
                errors = listOf(PcThemeValidationError.InvalidJsonSyntax(detail = err.message)),
                theme = null,
            )
        } catch (err: IllegalArgumentException) {
            return PcThemeValidationResult(
                valid = false,
                errors = listOf(PcThemeValidationError.InvalidJsonSyntax(detail = err.message)),
                theme = null,
            )
        }

        if (parsed !is JsonObject) {
            val got = when (parsed) {
                is JsonNull -> "null"
                is JsonArray -> "Array"
                is JsonPrimitive -> if (parsed.isString) "String" else "Primitive"
            }
            return PcThemeValidationResult(
                valid = false,
                errors = listOf(PcThemeValidationError.NonObjectRoot(actualType = got)),
                theme = null,
            )
        }

        val errors = mutableListOf<PcThemeValidationError>()

        if (parsed.containsKey("version")) {
            val versionEl = parsed["version"]
            val isVersionOne = versionEl is JsonPrimitive &&
                !versionEl.isString &&
                (versionEl.longOrNull == SCHEMA_VERSION.toLong() ||
                    versionEl.doubleOrNull == SCHEMA_VERSION.toDouble())
            if (!isVersionOne) {
                val versionText = when (versionEl) {
                    null, is JsonNull -> "null"
                    is JsonPrimitive -> versionEl.content
                    else -> versionEl.toString()
                }
                errors += PcThemeValidationError.UnsupportedVersion(
                    version = versionText,
                    supportedVersion = SCHEMA_VERSION,
                )
            }
        }

        val colorsEl = parsed["colors"]
        if (colorsEl !is JsonObject) {
            errors += PcThemeValidationError.MissingColorsObject
        } else {
            for (token in EDITABLE_THEME_TOKENS) {
                val rawEl = colorsEl[token.key]
                val present = rawEl != null && rawEl !is JsonNull
                if (!present) {
                    if (!token.optional) {
                        errors += PcThemeValidationError.MissingRequiredToken(
                            tokenKey = token.key,
                            label = token.label,
                        )
                    }
                } else if (rawEl !is JsonPrimitive || !rawEl.isString) {
                    val actualType = when (rawEl) {
                        is JsonArray -> "Array"
                        is JsonObject -> "Object"
                        is JsonPrimitive -> "Primitive"
                    }
                    errors += PcThemeValidationError.NonStringToken(
                        tokenKey = token.key,
                        actualType = actualType,
                    )
                } else if (!HEX_REGEX.matches(rawEl.content.trim())) {
                    errors += PcThemeValidationError.InvalidHexColor(
                        tokenKey = token.key,
                        rawValue = rawEl.content,
                    )
                }
            }
        }

        if (errors.isNotEmpty()) {
            return PcThemeValidationResult(
                valid = false,
                errors = errors,
                theme = null,
            )
        }

        val colorsObj = colorsEl as JsonObject
        val normalizedColors = LinkedHashMap<String, String>(EDITABLE_THEME_TOKENS.size)
        for (token in EDITABLE_THEME_TOKENS) {
            val rawEl = colorsObj[token.key]
            if (rawEl is JsonPrimitive && rawEl.isString) {
                normalizedColors[token.key] = normalizeHexColor(rawEl.content)
            }
        }

        val rawNameEl = parsed["name"]
        val rawName = when (rawNameEl) {
            null, is JsonNull -> null
            is JsonPrimitive -> rawNameEl.content
            else -> rawNameEl.toString()
        }
        val themeName = normalizeThemeName(rawName)

        return PcThemeValidationResult(
            valid = true,
            errors = emptyList(),
            theme = PcCustomTheme(
                version = SCHEMA_VERSION,
                active = true,
                name = themeName,
                colors = normalizedColors,
            ),
        )
    }

    /** Serializes [theme] into version 1 JSON compatible with Linkpoint Android & upstream `validateThemeJson`. */
    fun toJsonString(theme: PcCustomTheme, pretty: Boolean = true): String {
        val root = buildJsonObject {
            put("version", SCHEMA_VERSION)
            put("active", theme.active)
            put("name", normalizeThemeName(theme.name))
            put(
                "colors",
                buildJsonObject {
                    for (token in EDITABLE_THEME_TOKENS) {
                        val hex = theme.colors[token.key] ?: continue
                        if (isValidHexColor(hex)) {
                            put(token.key, normalizeHexColor(hex))
                        }
                    }
                },
            )
        }
        val serializer = if (pretty) prettyJson else compactJson
        return serializer.encodeToString(JsonObject.serializer(), root)
    }

    /** Safely parses a persisted JSON string from [AppConfig], returning null if absent or invalid. */
    fun parsePersistedOrNull(rawJson: String?): PcCustomTheme? {
        if (rawJson.isNullOrBlank()) return null
        val result = validateThemeJson(rawJson)
        return if (result.valid) result.theme else null
    }

    /** Encodes [theme] as an unpadded base64url string matching upstream `encodeSharedTheme`. */
    fun encodeSharedTheme(theme: PcCustomTheme): String {
        val compact = toJsonString(theme, pretty = false)
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(compact.toByteArray(Charsets.UTF_8))
    }

    /** Formats a shareable URL containing the base64url encoded theme payload. */
    fun encodeShareLink(theme: PcCustomTheme): String = "$SHARE_LINK_PREFIX${encodeSharedTheme(theme)}"

    /**
     * Decodes a raw base64url payload or a share link (`?theme=...` / `#theme=...`)
     * into a validated [PcCustomTheme], or returns null on any error.
     */
    fun decodeSharedTheme(value: String?): PcCustomTheme? {
        if (value.isNullOrBlank()) return null
        val trimmed = value.trim()
        val token = extractSharePayload(trimmed)
        if (token.isBlank()) return null
        return runCatching {
            val bytes = Base64.getUrlDecoder().decode(token)
            val json = bytes.toString(Charsets.UTF_8)
            val result = validateThemeJson(json)
            if (result.valid) result.theme else null
        }.getOrNull()
    }

    private fun extractSharePayload(input: String): String {
        val queryIndex = input.indexOf("theme=")
        if (queryIndex < 0) return input
        val after = input.substring(queryIndex + "theme=".length)
        return after.substringBefore('&').substringBefore('#').trim()
    }

    /**
     * Resolves all 15 editable token `#RRGGBB` hex values from a base [PcPaletteDef],
     * deriving AA-compliant defaults for optional tokens (`onerr`, `onok`, `onwarn`, `muted`)
     * when not explicitly stored in `palette.c`.
     */
    fun fallbackColorsForPalette(palette: PcPaletteDef): Map<String, String> {
        val bg = Color(palette.c.getValue("bg").toInt(), true)
        val surf = Color(palette.c.getValue("surf").toInt(), true)
        val surf2 = Color((palette.surfaceContainerHigh ?: palette.c.getValue("surf2")).toInt(), true)
        val ink = Color(palette.c.getValue("ink").toInt(), true)
        val ink2 = Color(palette.c.getValue("ink2").toInt(), true)
        val ok = Color(palette.c.getValue("ok").toInt(), true)
        val warn = Color(palette.c.getValue("warn").toInt(), true)
        val err = Color(palette.c.getValue("err").toInt(), true)

        val derivedOnErr = palette.c["onerr"]?.let { Color(it.toInt(), true) }
            ?: PcColorContrast.bestOnColor(
                container = err,
                preferred = if (palette.light) Color.WHITE else bg,
                alternate = ink,
                minRatio = PcColorContrast.WCAG_AA_TEXT,
            )
        val derivedOnOk = palette.c["onok"]?.let { Color(it.toInt(), true) }
            ?: PcColorContrast.bestOnColor(
                container = ok,
                preferred = bg,
                alternate = ink,
                minRatio = PcColorContrast.WCAG_AA_TEXT,
            )
        val derivedOnWarn = palette.c["onwarn"]?.let { Color(it.toInt(), true) }
            ?: PcColorContrast.bestOnColor(
                container = warn,
                preferred = bg,
                alternate = ink,
                minRatio = PcColorContrast.WCAG_AA_TEXT,
            )
        val derivedMuted = palette.c["muted"]?.let { Color(it.toInt(), true) }
            ?: PcColorContrast.ensureMinContrastAgainstAll(
                fg = PcColorContrast.blend(ink2, surf, 0.20f),
                backgrounds = listOf(bg, surf, surf2),
                minRatio = PcColorContrast.WCAG_AA_TEXT,
            )

        val result = LinkedHashMap<String, String>(EDITABLE_THEME_TOKENS.size)
        for (token in EDITABLE_THEME_TOKENS) {
            val hex = when (token.key) {
                "onerr" -> colorToHex(derivedOnErr)
                "onok" -> colorToHex(derivedOnOk)
                "onwarn" -> colorToHex(derivedOnWarn)
                "muted" -> colorToHex(derivedMuted)
                else -> palette.c[token.key]?.let(::argbLongToHex) ?: colorToHex(ink)
            }
            result[token.key] = hex
        }
        return result
    }

    /** Seeds a [PcCustomTheme] from a built-in [PcPaletteDef]. */
    fun themeFromPalette(
        palette: PcPaletteDef,
        name: String = palette.name,
        active: Boolean = false,
    ): PcCustomTheme = PcCustomTheme(
        version = SCHEMA_VERSION,
        active = active,
        name = normalizeThemeName(name),
        colors = fallbackColorsForPalette(palette),
    )

    /**
     * Infers light polarity by comparing foreground [ink] luminance against [surf] and [bg]
     * luminance, falling back to [fallbackLight] when ink/surface polarity is ambiguous or
     * [ink] is unavailable.
     */
    internal fun inferLightPolarity(
        bg: Color,
        surf: Color,
        ink: Color?,
        fallbackLight: Boolean? = null,
    ): Boolean {
        val bgLum = PcColorContrast.relativeLuminance(bg)
        val surfLum = PcColorContrast.relativeLuminance(surf)
        if (ink != null) {
            val inkLum = PcColorContrast.relativeLuminance(ink)
            val darkerThanBoth = inkLum < surfLum && inkLum < bgLum
            val lighterThanBoth = inkLum > surfLum && inkLum > bgLum
            if (darkerThanBoth) return true
            if (lighterThanBoth) return false
            if (fallbackLight != null) return fallbackLight
            val surfaceMidLum = (bgLum + surfLum) / 2.0
            if (inkLum != surfaceMidLum) return inkLum < surfaceMidLum
        }
        return fallbackLight ?: (surfLum >= 0.5)
    }

    /**
     * Derives Material 3 tonal surface container tokens (`surfaceDim` through `surfaceBright`)
     * plus `priC`, `onpriC`, and `outv` from custom theme colors, matching upstream
     * `deriveCustomSurfaceTokens` in `linkpoint-design/docs/react/src/theme/customTheme.js`.
     */
    fun deriveCustomSurfaceTokens(
        colors: Map<String, String>,
        fallbackLight: Boolean? = null,
    ): Map<String, String> {
        val bgHex = colors["bg"]?.takeIf(::isValidHexColor)
            ?: colors["surf"]?.takeIf(::isValidHexColor)
        val surfHex = colors["surf"]?.takeIf(::isValidHexColor) ?: bgHex
        val surf2Hex = colors["surf2"]?.takeIf(::isValidHexColor) ?: surfHex

        if (bgHex == null || surfHex == null || surf2Hex == null) return emptyMap()

        val bg = parseHexToColor(bgHex) ?: return emptyMap()
        val surf = parseHexToColor(surfHex) ?: return emptyMap()
        val surf2 = parseHexToColor(surf2Hex) ?: return emptyMap()
        val pri = colors["pri"]?.let(::parseHexToColor)
        val ink = colors["ink"]?.let(::parseHexToColor)
        val ink2 = colors["ink2"]?.let(::parseHexToColor) ?: ink

        val isLight = inferLightPolarity(bg = bg, surf = surf, ink = ink, fallbackLight = fallbackLight)
        val surfLum = PcColorContrast.relativeLuminance(surf)
        val surf2Lum = PcColorContrast.relativeLuminance(surf2)
        val sameSurface = normalizeHexColor(surfHex) == normalizeHexColor(surf2Hex)

        val surfaceDim: Color
        val surfaceBright: Color
        val surfaceContainerLowest: Color
        val surfaceContainerLow: Color
        val surfaceContainer: Color
        val surfaceContainerHigh: Color
        val surfaceContainerHighest: Color

        if (isLight) {
            val lightAnchor = if (surfLum >= surf2Lum) surf else surf2
            val darkAnchor = if (surfLum >= surf2Lum) surf2 else surf
            surfaceBright = PcColorContrast.blend(lightAnchor, Color.WHITE, 0.35f)
            surfaceContainerLowest = PcColorContrast.blend(lightAnchor, Color.WHITE, 0.5f)
            if (sameSurface) {
                surfaceContainerLow = PcColorContrast.blend(lightAnchor, Color.BLACK, 0.02f)
                surfaceContainer = PcColorContrast.blend(lightAnchor, Color.BLACK, 0.04f)
                surfaceContainerHigh = PcColorContrast.blend(lightAnchor, Color.BLACK, 0.07f)
                surfaceContainerHighest = PcColorContrast.blend(darkAnchor, Color.BLACK, 0.10f)
                surfaceDim = PcColorContrast.blend(darkAnchor, Color.BLACK, 0.12f)
            } else {
                surfaceContainerLow = PcColorContrast.blend(lightAnchor, darkAnchor, 0.18f)
                surfaceContainer = PcColorContrast.blend(lightAnchor, darkAnchor, 0.45f)
                surfaceContainerHigh = PcColorContrast.blend(lightAnchor, darkAnchor, 0.78f)
                surfaceContainerHighest = PcColorContrast.blend(darkAnchor, Color.BLACK, 0.04f)
                surfaceDim = PcColorContrast.blend(darkAnchor, Color.BLACK, 0.08f)
            }
        } else {
            val lowAnchor = if (surfLum <= surf2Lum) surf else surf2
            val highAnchor = if (surfLum <= surf2Lum) surf2 else surf
            surfaceDim = PcColorContrast.blend(bg, Color.BLACK, 0.15f)
            surfaceContainerLowest = PcColorContrast.blend(bg, Color.BLACK, 0.20f)
            if (sameSurface) {
                surfaceContainerLow = PcColorContrast.blend(lowAnchor, Color.WHITE, 0.02f)
                surfaceContainer = PcColorContrast.blend(lowAnchor, Color.WHITE, 0.05f)
                surfaceContainerHigh = PcColorContrast.blend(lowAnchor, Color.WHITE, 0.09f)
                surfaceContainerHighest = PcColorContrast.blend(highAnchor, Color.WHITE, 0.12f)
                surfaceBright = PcColorContrast.blend(highAnchor, Color.WHITE, 0.16f)
            } else {
                surfaceContainerLow = PcColorContrast.blend(lowAnchor, highAnchor, 0.12f)
                surfaceContainer = PcColorContrast.blend(lowAnchor, highAnchor, 0.45f)
                surfaceContainerHigh = PcColorContrast.blend(lowAnchor, highAnchor, 0.82f)
                surfaceContainerHighest = PcColorContrast.blend(highAnchor, Color.WHITE, 0.06f)
                surfaceBright = PcColorContrast.blend(highAnchor, Color.WHITE, 0.12f)
            }
        }

        val derived = LinkedHashMap<String, String>(10)
        derived["surfaceDim"] = colorToHex(surfaceDim)
        derived["surfaceBright"] = colorToHex(surfaceBright)
        derived["surfaceContainerLowest"] = colorToHex(surfaceContainerLowest)
        derived["surfaceContainerLow"] = colorToHex(surfaceContainerLow)
        derived["surfaceContainer"] = colorToHex(surfaceContainer)
        derived["surfaceContainerHigh"] = colorToHex(surfaceContainerHigh)
        derived["surfaceContainerHighest"] = colorToHex(surfaceContainerHighest)

        if (pri != null) {
            val priC = PcColorContrast.blend(surf, pri, if (isLight) 0.16f else 0.22f)
            derived["priC"] = colorToHex(priC)
            val candidates = listOfNotNull(ink, ink2, Color.WHITE, Color.BLACK)
            var bestInk = candidates.first()
            var bestScore = -1.0
            for (candidate in candidates) {
                val score = PcColorContrast.contrastRatio(priC, candidate)
                if (score > bestScore) {
                    bestScore = score
                    bestInk = candidate
                }
            }
            derived["onpriC"] = colorToHex(bestInk)
        }

        if (ink2 != null) {
            derived["outv"] = colorToHex(PcColorContrast.blend(surf, ink2, if (isLight) 0.35f else 0.32f))
        }

        return derived
    }

    /**
     * Audits raw and derived token values across all 34 WCAG AA contrast pairs
     * using [PcColorContrast.contrastRatio]. Returns warnings for every pair below [minRatio].
     */
    fun auditCustomThemeContrast(
        colors: Map<String, String>?,
        fallbackColors: Map<String, String> = emptyMap(),
        minRatio: Double = CONTRAST_AA_MIN,
    ): List<PcThemeContrastWarning> {
        if (colors == null) return emptyList()
        val merged = LinkedHashMap<String, String>(fallbackColors.size + colors.size)
        merged.putAll(fallbackColors)
        merged.putAll(colors)
        val derived = deriveCustomSurfaceTokens(merged)
        val warnings = mutableListOf<PcThemeContrastWarning>()
        for (pair in CUSTOM_THEME_CONTRAST_PAIRS) {
            val fgHex = colors[pair.foregroundKey]
                ?: derived[pair.foregroundKey]
                ?: fallbackColors[pair.foregroundKey]
                ?: continue
            val bgHex = colors[pair.backgroundKey]
                ?: derived[pair.backgroundKey]
                ?: fallbackColors[pair.backgroundKey]
                ?: continue
            val fg = parseHexToColor(fgHex) ?: continue
            val bg = parseHexToColor(bgHex) ?: continue
            val ratio = PcColorContrast.contrastRatio(fg, bg)
            if (ratio < minRatio) {
                warnings += PcThemeContrastWarning(
                    label = pair.label,
                    foregroundKey = pair.foregroundKey,
                    backgroundKey = pair.backgroundKey,
                    ratio = ratio,
                )
            }
        }
        return warnings
    }

    /**
     * Merges active [customTheme] token overrides onto [base] and derives tonal surface
     * containers (`surfaceDim`..`surfaceBright`) plus `priC`, `onpriC`, and `outv`.
     */
    fun mergeWithPalette(
        base: PcPaletteDef,
        customTheme: PcCustomTheme?,
    ): PcPaletteDef {
        if (customTheme == null || !customTheme.active || customTheme.colors.isEmpty()) {
            return base
        }

        val mergedColors = LinkedHashMap<String, Long>(base.c.size + customTheme.colors.size)
        mergedColors.putAll(base.c)
        for ((key, hex) in customTheme.colors) {
            val argb = parseHexToArgbLong(hex) ?: continue
            mergedColors[key] = argb
        }

        val mergedHexColors = LinkedHashMap<String, String>(mergedColors.size)
        for ((key, argb) in mergedColors) {
            mergedHexColors[key] = argbLongToHex(argb)
        }
        val derived = deriveCustomSurfaceTokens(mergedHexColors, fallbackLight = base.light)
        derived["priC"]?.let(::parseHexToArgbLong)?.let { mergedColors["priC"] = it }
        derived["onpriC"]?.let(::parseHexToArgbLong)?.let { mergedColors["onpriC"] = it }
        derived["outv"]?.let(::parseHexToArgbLong)?.let { mergedColors["outv"] = it }

        val mergedBg = mergedColors["bg"]?.let { Color(it.toInt(), true) } ?: Color(base.c.getValue("bg").toInt(), true)
        val mergedSurf = mergedColors["surf"]?.let { Color(it.toInt(), true) } ?: mergedBg
        val mergedInk = mergedColors["ink"]?.let { Color(it.toInt(), true) }
        val effectiveLight = inferLightPolarity(
            bg = mergedBg,
            surf = mergedSurf,
            ink = mergedInk,
            fallbackLight = base.light,
        )

        return PcPaletteDef(
            key = base.key,
            name = normalizeThemeName(customTheme.name),
            light = effectiveLight,
            note = base.note,
            c = mergedColors,
            surfaceDim = derived["surfaceDim"]?.let(::parseHexToArgbLong) ?: base.surfaceDim,
            surfaceContainerLowest = derived["surfaceContainerLowest"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerLowest,
            surfaceContainerLow = derived["surfaceContainerLow"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerLow,
            surfaceContainer = derived["surfaceContainer"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainer,
            surfaceContainerHigh = derived["surfaceContainerHigh"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerHigh,
            surfaceContainerHighest = derived["surfaceContainerHighest"]?.let(::parseHexToArgbLong)
                ?: base.surfaceContainerHighest,
            surfaceBright = derived["surfaceBright"]?.let(::parseHexToArgbLong) ?: base.surfaceBright,
        )
    }

    /** Produces a safe filename slug for JSON export. */
    fun exportFileName(theme: PcCustomTheme): String {
        val slug = normalizeThemeName(theme.name)
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "linkpoint-theme" }
        return "$slug.linkpoint-theme.json"
    }
}
