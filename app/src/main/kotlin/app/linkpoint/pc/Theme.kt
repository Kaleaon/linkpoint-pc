package app.linkpoint.pc

import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Font
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JRadioButton
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.JTree
import javax.swing.UIManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Theming for the Windows bridge app — Android parity (design §7:
 * Geometry \u22a5 colour).
 *
 * Before this file the bridge had NO theme system at all: the default
 * Swing look-and-feel, two hard-coded chat colours, and a disabled
 * "High contrast theme" checkbox whose note said no Ktheme variant
 * was minted. Android (Linkpoint-Android) has had the full system
 * since the layout-pack landing: 56 Ktheme colour packs \u00d7 17 layout packs at 853f4c00, orthogonal,
 * switchable live from the login screen and the viewer header,
 * persisted, with WCAG contrast enforcement. The bridge carries
 * 50 \u00d7 15 of them (43 local + 7 D220 remote-only keys joined
 * on the Dec 11, 2026 re-chain) (see the cycle-370 note above).
 *
 * Mirror cycle 337 (Android a60b1d1c) added the 10 newest packs and
 * the 4 newest layout packs below; cycle 355 adds the 4 featured-combo
 * palettes (lcars_tng, stargate_atlantis, material_design_dark,
 * liquid_glass). All four already exist on remote pc main with identical
 * values (verified via the GitHub API read of head 9637acf8 this cycle),
 * so on re-chain this local add dedupes against the remote copy — no
 * value conflict. Mirror cycle 370 (Android 853f4c00, 2.0.5 landing)
 * adds the 5 classic-app palettes (winamp_classic, aero_aurora,
 * xmb_wave, win95_classic, aqua_pinstripe) and the 5 classic-app
 * layout packs (WINAMP, WIN95, FRUTIGER_AERO, PSP_XMB, MAC_AQUA)
 * below, plus the supportsGlassEffects() predicate and the
 * glassEffectsEnabled toggle (AppConfig, default true). This tree is pre-D220 (24 base palettes); remote pc
 * main carries 35 (24 + 11: cobalt, gold, lcars_tng, metro_cyan,
 * metro_zune, stargate_atlantis, stargate_sg1, material_design,
 * material_design_dark, liquid_glass, liquid_glass_dark — head 9637acf8),
 * so on re-chain this lands as 50 \u00d7 15 (43 local + the 7 remote-only
 * keys). The six A2 packs (celestial, cyberv, frost, obsidian_copper,
 * parchment, phosphor) and layout packs ORBITAL + COMPACT are still
 * unported.
 *
 * This file ports that system to Swing, token for token:
 *  - [PcPalettes.ALL] is the Android `Palettes.ALL` list verbatim —
 *    same 50 keys here (24 base + 11 D220 + the 10 cycle-337 newcomers
 *    + the 5 cycle-370 classic-app palettes below; cycle-355's 4
 *    deduped against D220), names, light flags, notes and token
 *    values; the 7 remote-only D220 keys joined on re-chain. The 6 A2 packs
 *    (celestial, cyberv, frost, obsidian_copper, parchment, phosphor)
 *    are still unported — 56 on Android, 43 here, 50 on re-chain.
 *  - [PcLayoutPacks.ALL] mirrors Android `LayoutPacks.ALL` — same 15
 *    keys (6 base + PIP_BOY / STARGATE / LIQUID_GLASS / M3_EXPRESSIVE
 *    + the 5 cycle-370 classic-app packs WINAMP / WIN95 / FRUTIGER_AERO
 *    / PSP_XMB / MAC_AQUA), names, subtitles, nav-chrome kinds, corner radii, border
 *    widths (Float — PIP_BOY 1.5 and STARGATE 1.25 are fractional),
 *    void-background flag, header case, font families,
 *    spacing units and header letter spacing. ORBITAL + COMPACT are
 *    not yet ported. Swing has no nav
 *    chrome to restructure (the session window is a tabbed pane),
 *    so the pack drives fonts, spacing, header case and the void
 *    rule here; the nav-chrome kind is carried as data so the WinUI 3
 *    shell translates the same contract later, exactly as the other
 *    bridge panels are parity references for WinUI.
 *  - [PcColorContrast] is Android `ColorContrast` ported from
 *    Compose Color to java.awt.Color, same WCAG 2.1 math.
 *  - [PcTheme.resolve] mirrors Android `buildLinkpointColorScheme` +
 *    `buildLinkpointExtraColors`: the LCARS void rule (pure-black
 *    background, near-black surfaces, light-palette ink swap) and
 *    the same contrast floors (4.5 text, 3.0 chrome).
 *
 * Honest limits: Swing paints some controls through the platform
 * look-and-feel, so a live switch recolours containers, labels,
 * buttons, tabs, lists and text fields — the surfaces [PcTheme.applyTo]
 * walks — and sets UIManager defaults so windows opened afterwards
 * inherit the theme in full. The 3D view (OpenGL canvas) and chat
 * name colours (accessibility-owned, U-74) are NOT recoloured.
 */

class PcPaletteDef(
    val key: String,
    val name: String,
    val light: Boolean,
    val note: String,
    val c: Map<String, Long>,
    val surfaceDim: Long? = null,
    val surfaceContainerLowest: Long? = null,
    val surfaceContainerLow: Long? = null,
    val surfaceContainer: Long? = null,
    val surfaceContainerHigh: Long? = null,
    val surfaceContainerHighest: Long? = null,
    val surfaceBright: Long? = null,
) {
    @Deprecated("Use PcTheme.uiPalette() or typed PcPaletteDef swatch accessors instead")
    internal fun color(token: String): Color = Color(c.getValue(token).toInt(), true)
    fun raw(token: String): Long = c.getValue(token)

    val bgSwatch: Color get() = Color(c.getValue("bg").toInt(), true)
    val surfSwatch: Color get() = Color(c.getValue("surf").toInt(), true)
    val priSwatch: Color get() = Color(c.getValue("pri").toInt(), true)
    val secSwatch: Color get() = Color(c.getValue("sec").toInt(), true)
    val sec2Swatch: Color get() = Color(c.getValue("sec2").toInt(), true)

    fun fiveSwatches(): List<Color> = listOf(bgSwatch, surfSwatch, priSwatch, secSwatch, sec2Swatch)
    fun threeSwatches(): List<Color> = listOf(bgSwatch, priSwatch, secSwatch)
}

object PcPalettes {
    /** All 64 canonical palettes generated from canonical-tokens.json. */
    val ALL: List<PcPaletteDef> = CanonicalPalettes.ALL

    /** Canonical palette keys sourced from linkpoint-design. */
    val CANONICAL_KEYS: Set<String> = CanonicalPalettes.CANONICAL_KEYS

    /** Canonical palette key aliases (60 entries from canonical-tokens.json). */
    val ALIASES: Map<String, String> = CanonicalPalettes.ALIASES

    private val byKeyMap: Map<String, PcPaletteDef> = ALL.associateBy { it.key }
    private val defaultPalette: PcPaletteDef = byKeyMap["ink"] ?: ALL.first()

    /** Resolves a palette key or canonical alias to a registered key, or null if unknown. */
    fun resolveKey(key: String?): String? {
        val raw = key?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val mapped = ALIASES[raw] ?: raw
        return mapped.takeIf { byKeyMap.containsKey(it) }
    }

    fun isCanonical(key: String?): Boolean {
        val resolved = resolveKey(key) ?: return false
        return resolved in CANONICAL_KEYS
    }

    fun byKey(key: String?): PcPaletteDef {
        val resolved = resolveKey(key)
        return (if (resolved != null) byKeyMap[resolved] else null) ?: defaultPalette
    }
}

enum class PcNavChrome {
    BOTTOM_DOCK,
    BOTTOM_TERMINAL,
    LCARS_SPLIT_FRAME,
    TOP_PIVOT,
    LEFT_RAIL,
    BOTTOM_EDITORIAL,
    ORBITAL_HUD,
    COMPACT_DOCK,
    PIP_BOY,
    STARGATE_COMMAND,
    LIQUID_GLASS,
    M3_EXPRESSIVE,
    WINAMP_CLASSIC,
    WIN95_CLASSIC,
    FRUTIGER_AERO,
    PSP_XMB,
    MAC_AQUA,
    SWISS_GRID,
    BRUTALIST,
    SKEUOMORPH,
    CYBERPUNK,
}

/**
 * True when this nav chrome uses frosted backdrop blur, refractive glass, or animated glass atmosphere
 * (Android NavChrome.supportsGlassEffects(), 853f4c00). On Windows the toggle gates the WinUI glass
 * treatment (translucent Acrylic/Mica-style chrome); AGSL shaders are Android-only and are never
 * faked here.
 */
fun PcNavChrome.supportsGlassEffects(): Boolean = this in setOf(
    PcNavChrome.LIQUID_GLASS,
    PcNavChrome.FRUTIGER_AERO,
    PcNavChrome.MAC_AQUA,
    PcNavChrome.ORBITAL_HUD,
    PcNavChrome.BOTTOM_DOCK,
    PcNavChrome.PSP_XMB,
)

data class PcLayoutPack(
    val key: String,
    val name: String,
    val subtitle: String,
    val navChrome: PcNavChrome,
    val cornerSmall: Int,
    val cornerMedium: Int,
    val cornerLarge: Int,
    val borderWidth: Float,
    val useVoidBackground: Boolean,
    val uppercaseHeaders: Boolean,
    val displayFontFamily: String,
    val bodyFontFamily: String,
    val spacingUnit: Int,
    val headerLetterSpacing: Float,
)

object PcLayoutPacks {
    // Generated canonical layout packs from linkpoint-design (21)
    val POLISHED: PcLayoutPack = CanonicalLayoutPacks.POLISHED
    val ORBITAL: PcLayoutPack = CanonicalLayoutPacks.ORBITAL
    val COMPACT: PcLayoutPack = CanonicalLayoutPacks.COMPACT
    val STARGATE: PcLayoutPack = CanonicalLayoutPacks.STARGATE
    val WINAMP: PcLayoutPack = CanonicalLayoutPacks.WINAMP
    val PSP_XMB: PcLayoutPack = CanonicalLayoutPacks.PSP_XMB
    val MAC_AQUA: PcLayoutPack = CanonicalLayoutPacks.MAC_AQUA
    val TERMINAL: PcLayoutPack = CanonicalLayoutPacks.TERMINAL
    val PIP_BOY: PcLayoutPack = CanonicalLayoutPacks.PIP_BOY
    val SWISS: PcLayoutPack = CanonicalLayoutPacks.SWISS
    val BRUTALIST: PcLayoutPack = CanonicalLayoutPacks.BRUTALIST
    val SKEUOMORPH: PcLayoutPack = CanonicalLayoutPacks.SKEUOMORPH
    val LCARS: PcLayoutPack = CanonicalLayoutPacks.LCARS
    val METRO: PcLayoutPack = CanonicalLayoutPacks.METRO
    val FRUTIGER_AERO: PcLayoutPack = CanonicalLayoutPacks.FRUTIGER_AERO
    val RULE_RAIL: PcLayoutPack = CanonicalLayoutPacks.RULE_RAIL
    val PRESS: PcLayoutPack = CanonicalLayoutPacks.PRESS
    val LIQUID_GLASS: PcLayoutPack = CanonicalLayoutPacks.LIQUID_GLASS
    val M3_EXPRESSIVE: PcLayoutPack = CanonicalLayoutPacks.M3_EXPRESSIVE
    val CYBERPUNK: PcLayoutPack = CanonicalLayoutPacks.CYBERPUNK
    val WIN95: PcLayoutPack = CanonicalLayoutPacks.WIN95
    val RETRO_OS: PcLayoutPack = CanonicalLayoutPacks.WIN95

    /** All 21 canonical layout packs from linkpoint-design. */
    val ALL: List<PcLayoutPack> = CanonicalLayoutPacks.ALL
    val DEFAULT: PcLayoutPack = POLISHED

    /** Canonical layout keys sourced from linkpoint-design. */
    val CANONICAL_KEYS: Set<String> = CanonicalLayoutPacks.CANONICAL_KEYS

    /** Canonical layout key aliases (16 entries from canonical-tokens.json). */
    val ALIASES: Map<String, String> = CanonicalLayoutPacks.ALIASES

    private val byKeyMap: Map<String, PcLayoutPack> = ALL.associateBy { it.key }

    /** Resolves a layout key or canonical alias to a registered key, or null if unknown. */
    fun resolveKey(key: String?): String? {
        val raw = key?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val mapped = ALIASES[raw] ?: raw
        return mapped.takeIf { byKeyMap.containsKey(it) }
    }

    fun isCanonical(key: String?): Boolean {
        val resolved = resolveKey(key) ?: return false
        return resolved in CANONICAL_KEYS
    }

    fun byKey(key: String?): PcLayoutPack {
        val resolved = resolveKey(key)
        return (if (resolved != null) byKeyMap[resolved] else null) ?: DEFAULT
    }
}

enum class PcPaletteFamily(val label: String) {
    ALL("All"), TERMINAL_NEON("Terminal & Neon"), CONSOLE_AMBER("Console & Amber"),
    METAL_JEWEL("Metal & Jewel"), DAYLIGHT("Daylight"),
}

/**
 * Palette families per design §7, sourced from the canonical FAMILIES table
 * in canonical-tokens.json for all 64 palettes.
 */
fun PcPaletteDef.family(): PcPaletteFamily = CanonicalPalettes.FAMILIES[key]
    ?: if (light) PcPaletteFamily.DAYLIGHT else PcPaletteFamily.METAL_JEWEL

/**
 * Collapsible preset-group styling — the bridge translation of Android's
 * [SettingsThemeStyle] preset-group half as extended by trunk c3c5a6e0
 * (mirror cycle 115): the four [PcPaletteFamily] preset groups render as
 * expandable sections in the appearance picker, in the trunk's fixed
 * [GROUP_ORDER], each with a descriptive tagline, a per-group accent and
 * colour-preview swatches while minimized.
 *
 * Taglines are the trunk's [SettingsThemeStyle.presetGroupTagline] verbatim.
 * Accents follow the trunk's [SettingsThemeStyle.presetGroupAccent] rule
 * (ALL -> primary, TERMINAL_NEON -> info, CONSOLE_AMBER -> primary,
 * METAL_JEWEL -> tertiary, DAYLIGHT -> secondary) with ONE documented
 * substitution: the bridge has no tertiary token, so METAL_JEWEL takes
 * [PcThemeColors.sec2], the nearest distinct accent token. The four
 * non-ALL groups map to four different token slots (info / pri / sec2 /
 * sec); whether they resolve to distinct colours is palette-dependent —
 * e.g. ink's info, sec2 and bdg tokens are all 0xFF8AD0B0, so
 * TERMINAL_NEON and METAL_JEWEL share an accent colour there, exactly as
 * the trunk's tertiary and info can coincide. No distinctness is claimed.
 */
object PcPresetGroupStyle {
    /** The trunk's PRESET_GROUP_ORDER, verbatim — never alphabetical. */
    val GROUP_ORDER: List<PcPaletteFamily> = listOf(
        PcPaletteFamily.TERMINAL_NEON,
        PcPaletteFamily.CONSOLE_AMBER,
        PcPaletteFamily.METAL_JEWEL,
        PcPaletteFamily.DAYLIGHT,
    )

    fun tagline(family: PcPaletteFamily): String = when (family) {
        PcPaletteFamily.ALL -> "All curated colour packs across every preset group"
        PcPaletteFamily.TERMINAL_NEON -> "High-contrast telemetry, phosphor & neon dark themes"
        PcPaletteFamily.CONSOLE_AMBER -> "LCARS, warm amber, crimson & tactical command palettes"
        PcPaletteFamily.METAL_JEWEL -> "Deep jewel tones paired with gold, silver, bronze & platinum"
        PcPaletteFamily.DAYLIGHT -> "High-legibility paper, aero, civic & glacial light themes"
    }

    fun accent(family: PcPaletteFamily, colors: PcThemeColors): Color = when (family) {
        PcPaletteFamily.ALL -> colors.pri
        PcPaletteFamily.TERMINAL_NEON -> colors.info
        PcPaletteFamily.CONSOLE_AMBER -> colors.pri
        PcPaletteFamily.METAL_JEWEL -> colors.sec2
        PcPaletteFamily.DAYLIGHT -> colors.sec
    }

    /** Palettes in a group, in [PcPalettes.ALL] order — the trunk renders them in list order too. */
    fun palettesIn(family: PcPaletteFamily): List<PcPaletteDef> =
        PcPalettes.ALL.filter { it.family() == family }

    /**
     * Preview swatches for a group's header while it is minimized — the trunk rule
     * (AppearanceColourPackSection previewSwatches): when the group contains the
     * active palette, the active palette's five tokens (bg, surf, pri, sec, sec2);
     * otherwise the first six palettes' primary colours.
     */
    fun previewSwatches(family: PcPaletteFamily, activePalette: PcPaletteDef): List<Color> =
        if (activePalette.family() == family) {
            activePalette.fiveSwatches()
        } else {
            palettesIn(family).take(6).map { it.priSwatch }
        }
}

/** WCAG 2.1 contrast helpers — Android ColorContrast ported to java.awt.Color. */
object PcColorContrast {
    const val WCAG_AA_TEXT = 4.5
    const val WCAG_AA_CHROME = 3.0

    private fun linearize(channel: Float): Double {
        val c = channel.coerceIn(0f, 1f).toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun relativeLuminance(color: Color): Double =
        0.2126 * linearize(color.red / 255f) + 0.7152 * linearize(color.green / 255f) + 0.0722 * linearize(color.blue / 255f)

    fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a); val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun blend(a: Color, b: Color, fraction: Float): Color {
        val f = fraction.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * f).roundToIntSafe()
        return Color(ch(a.red, b.red), ch(a.green, b.green), ch(a.blue, b.blue))
    }

    private fun Int.roundToIntSafe(): Int = coerceIn(0, 255)
    private fun Float.roundToIntSafe(): Int = kotlin.math.round(this).toInt().coerceIn(0, 255)

    private fun lerp(a: Color, b: Color, f: Float): Color = blend(a, b, f)

    fun ensureMinContrast(fg: Color, bg: Color, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(fg, bg) >= minRatio) return fg
        val preferLight = relativeLuminance(bg) < 0.35
        val towardWhite = searchToward(fg, Color.WHITE, bg, minRatio)
        val towardBlack = searchToward(fg, Color.BLACK, bg, minRatio)
        val primary = if (preferLight) towardWhite else towardBlack
        val fallback = if (preferLight) towardBlack else towardWhite
        if (primary != null) return primary
        if (fallback != null) return fallback
        return if (contrastRatio(Color.WHITE, bg) >= contrastRatio(Color.BLACK, bg)) Color.WHITE else Color.BLACK
    }

    fun ensureMinContrastAgainstBoth(fg: Color, bg1: Color, bg2: Color, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(fg, bg1) >= minRatio && contrastRatio(fg, bg2) >= minRatio) return fg
        val avgLum = (relativeLuminance(bg1) + relativeLuminance(bg2)) / 2.0
        val towardWhite = searchTowardBoth(fg, Color.WHITE, bg1, bg2, minRatio)
        val towardBlack = searchTowardBoth(fg, Color.BLACK, bg1, bg2, minRatio)
        val preferLight = avgLum < 0.35
        val primary = if (preferLight) towardWhite else towardBlack
        val fallback = if (preferLight) towardBlack else towardWhite
        if (primary != null) return primary
        if (fallback != null) return fallback
        val whiteMin = min(contrastRatio(Color.WHITE, bg1), contrastRatio(Color.WHITE, bg2))
        val blackMin = min(contrastRatio(Color.BLACK, bg1), contrastRatio(Color.BLACK, bg2))
        return if (whiteMin >= blackMin) Color.WHITE else Color.BLACK
    }

    fun ensureMinContrastAgainstAll(fg: Color, backgrounds: List<Color>, minRatio: Double = WCAG_AA_TEXT): Color {
        if (backgrounds.isEmpty()) return fg
        if (backgrounds.all { contrastRatio(fg, it) >= minRatio }) return fg
        val avgLum = backgrounds.map(::relativeLuminance).average()
        val towardWhite = searchTowardAll(fg, Color.WHITE, backgrounds, minRatio)
        val towardBlack = searchTowardAll(fg, Color.BLACK, backgrounds, minRatio)
        val preferLight = avgLum < 0.35
        val primary = if (preferLight) towardWhite else towardBlack
        val fallback = if (preferLight) towardBlack else towardWhite
        if (primary != null) return primary
        if (fallback != null) return fallback
        val whiteMin = backgrounds.minOf { contrastRatio(Color.WHITE, it) }
        val blackMin = backgrounds.minOf { contrastRatio(Color.BLACK, it) }
        return if (whiteMin >= blackMin) Color.WHITE else Color.BLACK
    }

    fun bestOnColor(container: Color, preferred: Color, alternate: Color? = null, minRatio: Double = WCAG_AA_TEXT): Color {
        if (contrastRatio(preferred, container) >= minRatio) return preferred
        if (alternate != null && contrastRatio(alternate, container) >= minRatio) return alternate
        return ensureMinContrast(preferred, container, minRatio)
    }

    private fun searchToward(fg: Color, target: Color, bg: Color, minRatio: Double): Color? {
        if (contrastRatio(target, bg) < minRatio) return null
        var lo = 0f; var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            if (contrastRatio(lerp(fg, target, mid), bg) >= minRatio) hi = mid else lo = mid
        }
        return lerp(fg, target, hi)
    }

    private fun searchTowardBoth(fg: Color, target: Color, bg1: Color, bg2: Color, minRatio: Double): Color? {
        if (contrastRatio(target, bg1) < minRatio || contrastRatio(target, bg2) < minRatio) return null
        var lo = 0f; var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val c = lerp(fg, target, mid)
            if (contrastRatio(c, bg1) >= minRatio && contrastRatio(c, bg2) >= minRatio) hi = mid else lo = mid
        }
        return lerp(fg, target, hi)
    }

    private fun searchTowardAll(fg: Color, target: Color, backgrounds: List<Color>, minRatio: Double): Color? {
        if (backgrounds.any { contrastRatio(target, it) < minRatio }) return null
        var lo = 0f; var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val c = lerp(fg, target, mid)
            if (backgrounds.all { contrastRatio(c, it) >= minRatio }) hi = mid else lo = mid
        }
        return lerp(fg, target, hi)
    }
}

/**
 * Alpha-compositing and halo-stroke contrast helpers for custom-painted Swing
 * overlays (WCAG 2.2 Techniques G18, G207, and G209). Pure JVM / `java.awt.Color`
 * so headless `SelfTest` sweeps run without a display server.
 */
object PcOverlayContrast {
    /** Porter-Duff SRC_OVER composite of [fg] (using its alpha) over an opaque [bg]. */
    fun compositeOver(fg: Color, bg: Color): Color {
        val alpha = fg.alpha.coerceIn(0, 255)
        if (alpha >= 255) return Color(fg.red, fg.green, fg.blue)
        if (alpha <= 0) return Color(bg.red, bg.green, bg.blue)
        return PcColorContrast.blend(bg, Color(fg.red, fg.green, fg.blue), alpha / 255f)
    }

    /** Contrast ratio of [fg] composited over [bg] against [bg]. */
    fun compositedContrastRatio(fg: Color, bg: Color): Double =
        PcColorContrast.contrastRatio(compositeOver(fg, bg), bg)

    /**
     * Returns [fg] unchanged when its composited contrast over [bg] already meets
     * [minRatio]; otherwise enforces opaque contrast first and raises alpha just
     * enough (binary search in `[fg.alpha, 255]`) to meet [minRatio].
     */
    fun ensureCompositedContrast(
        fg: Color,
        bg: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        if (compositedContrastRatio(fg, bg) >= minRatio) return fg
        val opaque = Color(fg.red, fg.green, fg.blue)
        val safeOpaque = if (PcColorContrast.contrastRatio(opaque, bg) >= minRatio) {
            opaque
        } else {
            PcColorContrast.ensureMinContrast(opaque, bg, minRatio)
        }
        val startAlpha = fg.alpha.coerceIn(0, 255)
        if (startAlpha >= 255) return safeOpaque
        val atStart = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, startAlpha)
        if (compositedContrastRatio(atStart, bg) >= minRatio) return atStart
        var lo = startAlpha
        var hi = 255
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val candidate = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, mid)
            if (compositedContrastRatio(candidate, bg) >= minRatio) hi = mid else lo = mid + 1
        }
        return Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, hi)
    }

    /**
     * Same as [ensureCompositedContrast], but guarantees the composited color meets
     * [minRatio] against both [bg1] and [bg2].
     */
    fun ensureCompositedContrastAgainstBoth(
        fg: Color,
        bg1: Color,
        bg2: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        if (compositedContrastRatio(fg, bg1) >= minRatio && compositedContrastRatio(fg, bg2) >= minRatio) return fg
        val opaque = Color(fg.red, fg.green, fg.blue)
        val safeOpaque = if (
            PcColorContrast.contrastRatio(opaque, bg1) >= minRatio &&
            PcColorContrast.contrastRatio(opaque, bg2) >= minRatio
        ) {
            opaque
        } else {
            PcColorContrast.ensureMinContrastAgainstBoth(opaque, bg1, bg2, minRatio)
        }
        val startAlpha = fg.alpha.coerceIn(0, 255)
        if (startAlpha >= 255) return safeOpaque
        val atStart = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, startAlpha)
        if (compositedContrastRatio(atStart, bg1) >= minRatio && compositedContrastRatio(atStart, bg2) >= minRatio) {
            return atStart
        }
        var lo = startAlpha
        var hi = 255
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val candidate = Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, mid)
            if (
                compositedContrastRatio(candidate, bg1) >= minRatio &&
                compositedContrastRatio(candidate, bg2) >= minRatio
            ) {
                hi = mid
            } else {
                lo = mid + 1
            }
        }
        return Color(safeOpaque.red, safeOpaque.green, safeOpaque.blue, hi)
    }

    /**
     * Resolves a high-contrast halo/outline color (`Color.WHITE` or `Color.BLACK`)
     * for a graphical overlay of color [fg] painted over [bg] (WCAG G209 / G18).
     * Prefers whichever candidate meets [minRatio] against both [fg] and [bg];
     * otherwise selects the candidate with stronger contrast against [fg] so the
     * boundary separates [fg] cleanly.
     */
    fun haloColorFor(
        fg: Color,
        bg: Color,
        minRatio: Double = PcColorContrast.WCAG_AA_CHROME,
    ): Color {
        val whiteFg = PcColorContrast.contrastRatio(Color.WHITE, fg)
        val whiteBg = PcColorContrast.contrastRatio(Color.WHITE, bg)
        val blackFg = PcColorContrast.contrastRatio(Color.BLACK, fg)
        val blackBg = PcColorContrast.contrastRatio(Color.BLACK, bg)
        val whiteBoth = whiteFg >= minRatio && whiteBg >= minRatio
        val blackBoth = blackFg >= minRatio && blackBg >= minRatio
        return when {
            whiteBoth && blackBoth -> if (min(whiteFg, whiteBg) >= min(blackFg, blackBg)) Color.WHITE else Color.BLACK
            whiteBoth -> Color.WHITE
            blackBoth -> Color.BLACK
            whiteFg >= blackFg -> Color.WHITE
            else -> Color.BLACK
        }
    }
}

/**
 * Typed, contrast-checked UI palette facade exposing every resolved [PcThemeColors]
 * slot plus a contrast-enforced [outvChrome] (>= 3.0:1 against both `bg` and `surf`)
 * and semantic aliases for Swing UI callers.
 */
data class PcUiPalette(
    val colors: PcThemeColors,
    val outvChrome: Color,
) {
    val bg: Color get() = colors.bg
    val surf: Color get() = colors.surf
    val surf2: Color get() = colors.surf2
    val ink: Color get() = colors.ink
    val ink2: Color get() = colors.ink2
    val pri: Color get() = colors.pri
    val onPri: Color get() = colors.onPri
    val priC: Color get() = colors.priC
    val onPriC: Color get() = colors.onPriC
    val sec: Color get() = colors.sec
    val onSec: Color get() = colors.onSec
    val sec2: Color get() = colors.sec2
    val onSec2: Color get() = colors.onSec2
    val ok: Color get() = colors.ok
    val onOk: Color get() = colors.onOk
    val warn: Color get() = colors.warn
    val onWarn: Color get() = colors.onWarn
    val info: Color get() = colors.info
    val onInfo: Color get() = colors.onInfo
    val err: Color get() = colors.err
    val onErr: Color get() = colors.onErr
    val outv: Color get() = colors.outv
    val bdg: Color get() = colors.bdg
    val onBdg: Color get() = colors.onBdg
    val sky1: Color get() = colors.sky1
    val sky2: Color get() = colors.sky2
    val gnd: Color get() = colors.gnd
    val gnd2: Color get() = colors.gnd2
    val isLight: Boolean get() = colors.isLight

    // Semantic aliases
    val primaryText: Color get() = colors.ink
    val secondaryText: Color get() = colors.ink2
    val background: Color get() = colors.bg
    val surface: Color get() = colors.surf
    val surfaceElevated: Color get() = colors.surf2
    val primary: Color get() = colors.pri
    val secondary: Color get() = colors.sec
    val accent: Color get() = colors.sec2
    val outline: Color get() = outvChrome
}

/** A palette \u00d7 layout resolved to concrete colours — Android's scheme + extra tokens. */
data class PcThemeColors(
    val bg: Color, val surf: Color, val surf2: Color,
    val ink: Color, val ink2: Color,
    val pri: Color, val onPri: Color, val priC: Color, val onPriC: Color,
    val sec: Color, val onSec: Color, val sec2: Color, val onSec2: Color,
    val ok: Color, val onOk: Color, val warn: Color, val onWarn: Color,
    val info: Color, val onInfo: Color, val err: Color, val onErr: Color,
    val outv: Color, val bdg: Color, val onBdg: Color,
    val sky1: Color, val sky2: Color, val gnd: Color, val gnd2: Color,
    val isLight: Boolean,
)

object PcTheme {
    const val SECONDARY_TEXT_PROPERTY = "linkpoint.secondaryText"

    @Volatile var palette: PcPaletteDef = PcPalettes.byKey("ink")
        private set
    @Volatile var layout: PcLayoutPack = PcLayoutPacks.DEFAULT
        private set
    @Volatile var customTheme: PcCustomTheme? = null
        private set
    @Volatile var colors: PcThemeColors = resolve(palette, layout)
        private set
    @Volatile private var cachedUiPalette: PcUiPalette = resolveUiPalette(colors)

    /** Cached typed UI palette for the active palette × layout (zero per-frame allocation or disk I/O). */
    fun uiPalette(): PcUiPalette = cachedUiPalette

    /** Resolve a typed [PcUiPalette] for an explicit palette × layout pair. */
    fun uiPalette(palette: PcPaletteDef, layout: PcLayoutPack = this.layout): PcUiPalette =
        resolveUiPalette(resolve(palette, layout))

    /** Build a [PcUiPalette] from already-resolved [PcThemeColors]. */
    fun resolveUiPalette(colors: PcThemeColors): PcUiPalette = PcUiPalette(
        colors = colors,
        outvChrome = PcColorContrast.ensureMinContrastAgainstBoth(
            colors.outv,
            colors.bg,
            colors.surf,
            PcColorContrast.WCAG_AA_CHROME,
        ),
    )

    /** Mark and style a [JLabel] as secondary text so [applyTo] preserves `secondaryText` (`ink2`) on live theme switches. */
    fun styleSecondaryLabel(label: JLabel): JLabel = label.apply {
        putClientProperty(SECONDARY_TEXT_PROPERTY, true)
        foreground = cachedUiPalette.secondaryText
    }

    @Suppress("DEPRECATION")
    private fun PcPaletteDef.resolveToken(token: String): Color = color(token)

    fun resolve(palette: PcPaletteDef, layout: PcLayoutPack): PcThemeColors {
        val forceVoid = layout.useVoidBackground
        val effectiveLight = palette.light && !forceVoid
        val bg = if (forceVoid) Color(0x00, 0x00, 0x00) else palette.resolveToken("bg")
        val surf = if (forceVoid) Color(0x0E, 0x0E, 0x14) else palette.resolveToken("surf")
        val surf2 = if (forceVoid) Color(0x1A, 0x1A, 0x24) else palette.resolveToken("surf2")
        val rawInk = if (forceVoid && palette.light) Color(0xF4, 0xF6, 0xFA) else palette.resolveToken("ink")
        val rawInk2 = if (forceVoid && palette.light) Color(0xC2, 0xC9, 0xD6) else palette.resolveToken("ink2")
        val ink = PcColorContrast.ensureMinContrastAgainstBoth(rawInk, bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val ink2 = PcColorContrast.ensureMinContrastAgainstBoth(rawInk2, bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val pri = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("pri"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onPri = PcColorContrast.bestOnColor(pri, palette.resolveToken("onpri"), ink)
        val priC = if (forceVoid && palette.light) PcColorContrast.blend(pri, bg, 0.72f) else palette.resolveToken("priC")
        val onPriC = PcColorContrast.bestOnColor(priC, palette.resolveToken("onpriC"), ink)
        val sec = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("sec"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onSec = PcColorContrast.bestOnColor(sec, palette.resolveToken("onsec"), ink)
        val sec2 = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("sec2"), bg, surf, PcColorContrast.WCAG_AA_CHROME)
        val onSec2 = PcColorContrast.bestOnColor(sec2, bg, ink)
        val err = PcColorContrast.ensureMinContrastAgainstBoth(palette.resolveToken("err"), bg, surf, PcColorContrast.WCAG_AA_TEXT)
        val onErr = PcColorContrast.bestOnColor(err, if (effectiveLight) Color.WHITE else bg, ink)
        // C1 (Android 1440e2c4 parity): status tokens are drawn as text and
        // accents on elevated panel containers (surf2), not only on bg/surf,
        // so they must hold chrome contrast against this third surface too.
        // Worst case before the fix was 1.97:1 (ok, forest × polished).
        fun statusToken(raw: Color): Color = PcColorContrast.ensureMinContrast(
            PcColorContrast.ensureMinContrastAgainstBoth(raw, bg, surf, PcColorContrast.WCAG_AA_CHROME),
            surf2,
            PcColorContrast.WCAG_AA_CHROME,
        )
        val ok = statusToken(palette.resolveToken("ok"))
        val warn = statusToken(palette.resolveToken("warn"))
        val info = statusToken(palette.resolveToken("info"))
        val bdg = statusToken(palette.resolveToken("bdg"))
        val onBdg = PcColorContrast.bestOnColor(bdg, palette.resolveToken("onbdg"), ink)
        val onOk = PcColorContrast.bestOnColor(ok, bg, ink)
        val onWarn = PcColorContrast.bestOnColor(warn, bg, ink)
        val onInfo = PcColorContrast.bestOnColor(info, bg, ink)
        val outv = if (forceVoid) PcColorContrast.blend(pri, surf2, 0.55f) else palette.resolveToken("outv")
        return PcThemeColors(
            bg = bg, surf = surf, surf2 = surf2, ink = ink, ink2 = ink2,
            pri = pri, onPri = onPri, priC = priC, onPriC = onPriC,
            sec = sec, onSec = onSec, sec2 = sec2, onSec2 = onSec2,
            ok = ok, onOk = onOk, warn = warn, onWarn = onWarn,
            info = info, onInfo = onInfo, err = err, onErr = onErr,
            outv = outv, bdg = bdg, onBdg = onBdg,
            sky1 = palette.resolveToken("sky1"), sky2 = palette.resolveToken("sky2"),
            gnd = palette.resolveToken("gnd"), gnd2 = palette.resolveToken("gnd2"),
            isLight = effectiveLight,
        )
    }

    /**
     * The foreground token the theme pairs with [accent] when it is one of
     * the scheme's accent slots (secondary / secondary-2 / error / ok /
     * warn / info / badge). Falls back to onPrimary for the primary slot
     * and any custom accent colour. Android 1440e2c4 parity
     * (ColorScheme.onColorFor): using the matched on-colour keeps panel
     * titles and active HUD-chip labels legible for every palette ×
     * layout combination (onPrimary alone drops below 2.4:1 on some
     * accents). Matched by token value, as in Android — two slots sharing
     * a value share the result, and the primary slot is the else branch.
     */
    fun onColorFor(accent: Color, colors: PcThemeColors = this.colors): Color = when (accent) {
        colors.sec -> colors.onSec
        colors.sec2 -> colors.onSec2
        colors.err -> colors.onErr
        colors.ok -> colors.onOk
        colors.warn -> colors.onWarn
        colors.info -> colors.onInfo
        colors.bdg -> colors.onBdg
        else -> colors.onPri
    }

    /**
     * Text-floor version of a chrome token for message-body text (the
     * bridge's chat styles). The token itself is chrome-enforced at 3.0
     * in [resolve]; body text needs the 4.5 text floor, so the style
     * colour is adjusted against both surfaces the chat pane can sit on.
     * Used by Main.kt's chat AttributeSets (G-T2); the rule is pinned by
     * the Dec-feature pairings check in SelfTest.runThemeChecks.
     */
    fun chatTextColor(token: Color, colors: PcThemeColors = this.colors): Color =
        PcColorContrast.ensureMinContrastAgainstBoth(token, colors.bg, colors.surf, PcColorContrast.WCAG_AA_TEXT)

    fun displayFont(size: Int = 13, bold: Boolean = false): Font =
        Font(layout.displayFontFamily, if (bold) Font.BOLD else Font.PLAIN, size)
            .deriveFont(PcUiFontScale.scaledSize(size.toFloat()))

    fun bodyFont(size: Int = 13, bold: Boolean = false): Font =
        Font(layout.bodyFontFamily, if (bold) Font.BOLD else Font.PLAIN, size)
            .deriveFont(PcUiFontScale.scaledSize(size.toFloat()))

    /** Header text in the pack's case (Android: uppercaseHeaders). */
    fun headerText(text: String): String = if (layout.uppercaseHeaders) text.uppercase() else text

    /**
     * Whether the Windows glass treatment is active for [layout] under the
     * persisted [AppConfig.glassEffectsEnabled] toggle. Mirrors Android's
     * `NavChrome.supportsGlassEffects()` gate on `LocalGlassEffectsEnabled`:
     * the toggle gates the treatment, and only glass-capable packs get it.
     * AGSL shaders are Android-only — this never fakes one; the WinUI 3
     * shell renders the treatment with its own translucent chrome.
     */
    fun glassEffectsActive(layout: PcLayoutPack, glassEffectsEnabled: Boolean): Boolean =
        glassEffectsEnabled && layout.navChrome.supportsGlassEffects()

    /**
     * Select a palette × layout (with optional active [customTheme] overlay),
     * set UIManager defaults for windows opened afterwards, and return the resolved colours.
     */
    fun apply(paletteKey: String?, layoutKey: String?, customTheme: PcCustomTheme? = null): PcThemeColors {
        val basePalette = PcPalettes.byKey(paletteKey)
        val effectiveCustom = customTheme?.takeIf { it.active && it.colors.isNotEmpty() }
        val effectivePalette = PcCustomThemeCodec.mergeWithPalette(basePalette, effectiveCustom)
        this.palette = effectivePalette
        this.layout = PcLayoutPacks.byKey(layoutKey)
        this.customTheme = effectiveCustom
        val c = resolve(effectivePalette, layout)
        colors = c
        cachedUiPalette = resolveUiPalette(c)
        val display = displayFont()
        val body = bodyFont()
        UIManager.put("Panel.background", c.surf)
        UIManager.put("Panel.foreground", c.ink)
        UIManager.put("Label.background", c.surf)
        UIManager.put("Label.foreground", c.ink)
        UIManager.put("Label.font", body)
        UIManager.put("Button.background", c.surf2)
        UIManager.put("Button.foreground", c.ink)
        UIManager.put("Button.font", display)
        UIManager.put("ToggleButton.font", display)
        UIManager.put("CheckBox.background", c.surf)
        UIManager.put("CheckBox.foreground", c.ink)
        UIManager.put("CheckBox.font", body)
        UIManager.put("RadioButton.background", c.surf)
        UIManager.put("RadioButton.foreground", c.ink)
        UIManager.put("RadioButton.font", body)
        UIManager.put("ComboBox.background", c.surf2)
        UIManager.put("ComboBox.foreground", c.ink)
        UIManager.put("ComboBox.font", body)
        UIManager.put("Spinner.font", body)
        UIManager.put("TextField.background", c.bg)
        UIManager.put("TextField.foreground", c.ink)
        UIManager.put("TextField.caretForeground", c.ink)
        UIManager.put("TextField.font", body)
        UIManager.put("FormattedTextField.font", body)
        UIManager.put("PasswordField.background", c.bg)
        UIManager.put("PasswordField.foreground", c.ink)
        UIManager.put("PasswordField.caretForeground", c.ink)
        UIManager.put("PasswordField.font", body)
        UIManager.put("TextArea.background", c.bg)
        UIManager.put("TextArea.foreground", c.ink)
        UIManager.put("TextArea.caretForeground", c.ink)
        UIManager.put("TextArea.font", body)
        UIManager.put("TextPane.background", c.bg)
        UIManager.put("TextPane.foreground", c.ink)
        UIManager.put("TextPane.font", body)
        UIManager.put("EditorPane.font", body)
        UIManager.put("List.background", c.bg)
        UIManager.put("List.foreground", c.ink)
        UIManager.put("List.selectionBackground", c.priC)
        UIManager.put("List.selectionForeground", c.onPriC)
        UIManager.put("List.font", body)
        UIManager.put("Table.background", c.bg)
        UIManager.put("Table.foreground", c.ink)
        UIManager.put("Table.gridColor", c.outv)
        UIManager.put("Table.font", body)
        UIManager.put("TableHeader.font", display)
        UIManager.put("Tree.background", c.bg)
        UIManager.put("Tree.foreground", c.ink)
        UIManager.put("Tree.font", body)
        UIManager.put("TabbedPane.background", c.surf2)
        UIManager.put("TabbedPane.foreground", c.ink)
        UIManager.put("TabbedPane.selected", c.surf)
        UIManager.put("TabbedPane.font", display)
        UIManager.put("ScrollPane.background", c.surf)
        UIManager.put("Viewport.background", c.surf)
        UIManager.put("OptionPane.background", c.surf)
        UIManager.put("OptionPane.foreground", c.ink)
        UIManager.put("OptionPane.messageForeground", c.ink)
        UIManager.put("OptionPane.messageFont", body)
        UIManager.put("OptionPane.buttonFont", display)
        UIManager.put("Menu.background", c.surf)
        UIManager.put("Menu.foreground", c.ink)
        UIManager.put("Menu.font", display)
        UIManager.put("MenuItem.background", c.surf)
        UIManager.put("MenuItem.foreground", c.ink)
        UIManager.put("MenuItem.font", body)
        UIManager.put("ToolTip.background", c.surf2)
        UIManager.put("ToolTip.foreground", c.ink)
        UIManager.put("ToolTip.font", body)
        UIManager.put("Separator.foreground", c.outv)
        UIManager.put("TitledBorder.titleColor", c.pri)
        UIManager.put("TitledBorder.font", display)
        return c
    }

    /** Recolour an already-open window tree in place (live switch) while preserving active text scale. */
    fun applyTo(root: Component) {
        val c = colors
        fun scaledThemeFont(comp: Component, family: String): Font {
            val basePt = PcUiFontScale.baseSizeOf(comp)
            val style = comp.font?.style ?: Font.PLAIN
            val targetPt = PcUiFontScale.scaledSize(basePt)
            return Font(family, style, 13).deriveFont(targetPt)
        }
        fun walk(comp: Component) {
            when (comp) {
                is JTabbedPane -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.displayFontFamily) }
                is JButton -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.displayFontFamily) }
                is JCheckBox -> { comp.background = c.surf; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JRadioButton -> { comp.background = c.surf; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JComboBox<*> -> { comp.background = c.surf2; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily) }
                is JTextField, is JPasswordField, is JTextArea, is JTextPane -> {
                    comp.background = c.bg; comp.foreground = c.ink; comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JList<*> -> {
                    comp.background = c.bg; comp.foreground = c.ink
                    comp.selectionBackground = c.priC; comp.selectionForeground = c.onPriC
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JTable -> {
                    comp.background = c.bg; comp.foreground = c.ink; comp.gridColor = c.outv
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JTree -> {
                    comp.background = c.bg; comp.foreground = c.ink
                    comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JLabel -> {
                    val isSecondary = comp.getClientProperty(SECONDARY_TEXT_PROPERTY) == true
                    comp.foreground = if (isSecondary) cachedUiPalette.secondaryText else c.ink
                    if (comp.font != null) comp.font = scaledThemeFont(comp, layout.bodyFontFamily)
                }
                is JPanel -> { comp.background = c.surf; comp.foreground = c.ink }
                else -> { runCatching { comp.background = c.surf; comp.foreground = c.ink } }
            }
            if (comp is Container) comp.components.forEach(::walk)
        }
        walk(root)
        if (root is Container) {
            root.revalidate()
            root.repaint()
        }
    }
}
