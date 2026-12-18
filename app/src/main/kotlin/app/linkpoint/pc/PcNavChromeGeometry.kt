package app.linkpoint.pc

import java.awt.Color
import kotlin.math.roundToInt

/**
 * NavChrome geometry — the 4-new-packs piece of Android a60b1d1c
 * (mirror cycle 348; "feat(viewer): add new UI layout packs and
 * movement preferences", v2.0.0.106, remote Linkpoint-Android head
 * d7557524).
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (re-fetched this cycle, SHAs recomputed locally):
 * - ThemedToolChrome.kt blob f86fefbb (891 lines; the brief's "890"
 *   counts the file without its trailing newline) — the +127/-17
 *   delta: panelHeaderColors, ThemedToolPanel shape / container /
 *   border / elevatedChrome, the STARGATE_COMMAND header branch,
 *   the BOTTOM_DOCK+LIQUID_GLASS+M3_EXPRESSIVE merged branch, the
 *   PIP_BOY 2 px accent bar, the M3_EXPRESSIVE 4x22 accent bar +
 *   bold title, hudChipColors, ThemedHudChip shape / bg / border.
 * - WorldChatBar.kt blob dabd1dbf (742 lines) — the geometry `when`
 *   branches only (shape / feedShape / containerColor / border).
 *   WorldChatBar's onMessageSent + focus-clear belonged to W9 and
 *   landed as cycle 347 ([PcChatBarFocus]) — NOT re-mirrored here.
 * - AdaptiveSplitCockpit.kt blob d4f62ae9 (123 lines) — the
 *   headerBg `when` only (the +3/-2 delta).
 * - ThemedSectionTitle: VERIFIED NO-CHANGE for the 4 new packs —
 *   its branches cover only LCARS / ORBITAL / LEFT_RAIL /
 *   BOTTOM_TERMINAL / BOTTOM_EDITORIAL; the new chromes fall
 *   through to the plain title. Pinned by
 *   [PcNavChromeGeometry.sectionTitleMarker].
 *
 * ALREADY COVERED by earlier cycles — not re-mirrored:
 * - Cycle 337: the 4 packs themselves (PcLayoutPack entries +
 *   PcNavChrome values PIP_BOY / STARGATE_COMMAND / LIQUID_GLASS /
 *   M3_EXPRESSIVE in Theme.kt, corner radii + border widths
 *   verified verbatim against Android LayoutPacks.kt this cycle).
 * - Cycles 346–347: the WorldScreen rework W1–W9 (dispatch,
 *   essentials cockpit, pad toggle, Cam/Hover cluster, drawer
 *   mounts, chat-bar onMessageSent) in PcWorldChrome.kt.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The bridge is a Swing desktop app; its panels are tabs
 *   (docked: raisePanel; tabbed: select the tab), not floating
 *   Compose Surfaces — there is no per-panel rounded corner or
 *   border to paint in Swing, and no drawer/sheet model. This
 *   file is the pure geometry + colour contract the WinUI 3 shell
 *   implements (same role as PcWorldChrome.kt's mount geometry):
 *   corner radii in px (Android dp == px at 96 DPI), border
 *   widths in px, container/background colours as real
 *   java.awt.Color values resolved against [PcThemeColors], and
 *   the header-variant + accent-bar contract per chrome.
 * - Colour-role mapping (Android Material ColorScheme ->
 *   PcThemeColors; the bridge has no surfaceContainerLow token):
 *   background -> bg, surface -> surf, surfaceContainer -> surf,
 *   surfaceContainerHigh -> surf2, surfaceContainerLow -> surf
 *   (COLLAPSED — the Low-vs-base container step is a one-step
 *   tonal difference the bridge's 3-token scheme cannot express;
 *   the WinUI 3 shell, which has the full M3 scheme, implements
 *   it exactly; see gap G348-2), onSurface -> ink,
 *   onSurfaceVariant -> ink2, primary -> pri, secondary -> sec,
 *   outlineVariant -> outv, Color.Black -> Color.BLACK.
 *   The collapse is deliberate and recorded, not silent: every
 *   function that reads surfaceContainerLow goes through
 *   [surfaceContainerLow], so the mapping lives in exactly one
 *   place and a future 4-token scheme fixes it everywhere.
 * - Android `NavChrome` has 17 values; [PcNavChrome] has 15 —
 *   ORBITAL_HUD and COMPACT_DOCK packs are still unported
 *   (cycle 337 note). Their Android branches are unreachable
 *   from this model and are recorded as gap G348-1; when those
 *   packs land, each function below gains the two branches.
 * - Mirror cycle 370 (Android 853f4c00, 2.0.5 landing) adds the
 *   5 classic-app chromes' branches below, values verbatim from
 *   ThemedToolChrome.kt / WorldChatBar.kt / AdaptiveSplitCockpit.kt
 *   at fe51689d. The bevel3D / frutigerAeroGloss / silk-wave /
 *   pinstripe / traffic-light surface modifiers have no bridge
 *   equivalent — the geometry tables carry the values, not the
 *   shaders.
 * - FORWARD/BACK: untouched by this cycle — W/S + arrows still
 *   move only the orbit camera; avatar forward/back stays
 *   joystick-only. The keyboard→avatar mount is still the open
 *   product decision from cycle 346, NOT made here.
 * - Stale-stick rule (cycle 346 §10.5): a NavChrome change is a
 *   style change — [PcMovementPad.styleChangeResetsJoystick]
 *   already resets joystick/pad state unconditionally on every
 *   style application, and this cycle adds nothing that moves.
 *
 * This file is the pure half only (no Swing, no AppConfig, no
 * other bridge file) so it compiles standalone. Shell code is
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Corner radii in px, per corner (Android dp == px at 96 DPI). */
data class PcCornerRadii(
    val topStart: Int,
    val topEnd: Int,
    val bottomStart: Int,
    val bottomEnd: Int,
) {
    companion object {
        /** Sharp rectangle (Android RectangleShape). */
        val RECTANGLE = PcCornerRadii(0, 0, 0, 0)

        /** Pill / fully rounded (Android RoundedCornerShape(999.dp)). */
        val PILL = PcCornerRadii(999, 999, 999, 999)

        fun uniform(radius: Int) = PcCornerRadii(radius, radius, radius, radius)
    }
}

/** A panel/chip border: width in px + the resolved colour. */
data class PcChromeBorder(
    /** Border width in px (Android dp; 1.25 / 1.5 / 0.75 are fractional). */
    val widthPx: Float,
    /** The resolved border colour (alpha already applied). */
    val color: Color,
    /** The Android token the colour came from, for the WinUI 3 shell. */
    val role: String,
)

/** Which header layout a panel uses for this chrome (Android ThemedToolPanel `when`). */
enum class PcPanelHeaderVariant {
    /** LCARS elbow spine + top sweep bar (accent fill header). */
    LCARS_SWEEP,
    /** "[ TITLE ]" bracketed monospace header + accent divider. */
    TERMINAL_BRACKET,
    /** Flat 0dp tile, 4px accent top strip, oversized light title. */
    TOP_PIVOT_STRIP,
    /** 3px left accent rule + uppercase tracked header. */
    LEFT_RAIL_RULE,
    /** Serif masthead + double hairline rule. */
    BOTTOM_EDITORIAL_MASTHEAD,
    /** Translucent canopy, glowing orbital dot + tracked title. */
    ORBITAL_CANOPY,
    /** Tight spatial header, maximum canvas visibility. */
    COMPACT_DOCK_TIGHT,
    /** Angular chevron header band with glowing lock segments. */
    STARGATE_CHEVRON,
    /** Rounded elevated card with crisp header. */
    POLISHED_CARD,
    /** Grooved metallic mini titlebar + sunken dark chassis (WINAMP_CLASSIC). */
    WINAMP_TITLEBAR,
    /** Vibrant accent titlebar + classic 3D raised square close button (WIN95_CLASSIC). */
    WIN95_TITLEBAR,
    /** Brushed pinstripe titlebar + left traffic-light orbs (MAC_AQUA; orbs have no bridge equivalent yet). */
    MAC_AQUA_PINSTRIPE,
}

/** Title case a header renders in. */
enum class PcTitleCase { UPPER, LOWER, AS_IS }

/** An accent bar / marker inside a panel header. */
data class PcHeaderAccentBar(
    /** Shape of the marker. */
    val kind: PcAccentBarKind,
    /** Width in px (0 = full width / full height, per [kind]). */
    val widthPx: Int,
    /** Height in px (0 = full height, for a vertical rule). */
    val heightPx: Int,
)

/** Shapes a header accent bar can take. */
enum class PcAccentBarKind {
    /** Full-width bar above the header row (PIP_BOY, 2 px high). */
    TOP_FULL_WIDTH,
    /** Full-width strip above the header row (TOP_PIVOT, 4 px high). */
    TOP_STRIP,
    /** Vertical pill before the title (M3_EXPRESSIVE, 4x22 px). */
    LEADING_PILL,
    /** Small chevron lozenge before the title (STARGATE, 14x6 px). */
    CHEVRON,
    /** Glowing dot before the title (ORBITAL_HUD, 10x10 px). */
    ORBITAL_DOT,
    /** Vertical rule at the panel's left edge (LEFT_RAIL, 3 px wide). */
    LEFT_RULE,
    /** Horizontal bar before the title (WINAMP_CLASSIC, 12x4 px). */
    LEADING_BAR,
    /** Small accent dot before the title (PSP_XMB, 8x8 px). */
    LEADING_DOT,
}

/** The header contract for one chrome: variant + title + accent bar + divider. */
data class PcPanelHeaderChrome(
    val variant: PcPanelHeaderVariant,
    val titleCase: PcTitleCase,
    /** True when the title renders bold (LCARS sweep, STARGATE, M3). */
    val titleBold: Boolean,
    /** Title letter spacing in sp, or null when Android leaves it default. */
    val titleLetterSpacingSp: Float?,
    /** Accent bar / marker, or null when the header has none. */
    val accentBar: PcHeaderAccentBar?,
    /** Header-row background: accent colour at this alpha, or null when the header has no band. */
    val headerBandAccentAlpha: Float?,
    /** Divider under the header: thickness in px, or null when the header has no divider. */
    val dividerThicknessPx: Float?,
    /** Divider colour alpha (accent), or null when the header has no divider. */
    val dividerAccentAlpha: Float?,
)

/** The section-divider marker ThemedSectionTitle draws for this chrome. */
enum class PcSectionTitleMarker {
    /** No marker — plain title (the a60b1d1c packs + FRUTIGER_AERO + MAC_AQUA land here). */
    NONE,
    /** LCARS 18x8 secondary pill before the title. */
    LCARS_PILL,
    /** ORBITAL_HUD 10x10 primary dot before the title. */
    ORBITAL_DOT,
    /** PSP_XMB 8x8 primary dot before the title. */
    PSP_DOT,
    /** WINAMP_CLASSIC 6px primary dot before the title. */
    WINAMP_DOT,
    /** LEFT_RAIL 3x14 primary rule before the title. */
    LEFT_RULE,
    /** BOTTOM_TERMINAL ">" prompt glyph before the title. */
    TERMINAL_PROMPT,
    /** BOTTOM_EDITORIAL hairline divider under the title. */
    EDITORIAL_DIVIDER,
}

/**
 * The NavChrome geometry contract, mirroring Android
 * ThemedToolChrome.kt / WorldChatBar.kt / AdaptiveSplitCockpit.kt
 * at d7557524. Every function is a pure `when` over
 * [PcNavChrome]; the 4 new packs are the branches a60b1d1c added.
 */
object PcNavChromeGeometry {
    /** Alpha helper: Android `Color.copy(alpha = …)`. */
    fun withAlpha(color: Color, alpha: Float): Color =
        Color(color.red, color.green, color.blue, (alpha * 255f).roundToInt().coerceIn(0, 255))

    /**
     * The Android surfaceContainerLow token. The bridge has no
     * low-container token — it collapses to [PcThemeColors.surf]
     * (gap G348-2). One function, so a future 4-token scheme
     * fixes every reader at once.
     */
    fun surfaceContainerLow(colors: PcThemeColors): Color = colors.surf

    /**
     * Android `activeAccentForeground` (ThemedToolChrome.kt):
     * the matched on-colour for the accent slot when it holds
     * 4.5:1 on the accent fill, else the onSurface alternate,
     * else the closest colour that does. [PcTheme.onColorFor] is
     * the matched-slot lookup (Android's preferred branch).
     */
    fun activeAccentForeground(accent: Color, colors: PcThemeColors): Color =
        PcColorContrast.bestOnColor(
            container = withAlpha(accent, 1f),
            preferred = PcTheme.onColorFor(accent, colors),
            alternate = colors.ink,
            minRatio = PcColorContrast.WCAG_AA_TEXT,
        )

    // ---- ThemedToolPanel: panelHeaderColors ----

    /**
     * Android `panelHeaderColors` — (header foreground, header
     * background) for a tool panel. The background is the header
     * band colour; the foreground is the title/icon colour on it
     * at WCAG AA text (4.5:1), enforced by construction.
     */
    fun panelHeaderColors(
        navChrome: PcNavChrome,
        accent: Color,
        colors: PcThemeColors,
    ): Pair<Color, Color> = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME, PcNavChrome.WIN95_CLASSIC -> {
            // 853f4c00: WIN95 joins LCARS — the vibrant accent titlebar.
            val bg = withAlpha(accent, 1f)
            activeAccentForeground(bg, colors) to bg
        }
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK -> {
            val bg = PcColorContrast.blend(colors.bg, accent, 0.14f)
            PcColorContrast.ensureMinContrast(accent, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.WINAMP_CLASSIC -> {
            // 853f4c00: Android blends surfaceContainerHighest; the bridge has no
            // highest-container token, so surf2 stands in (same collapse family as G348-2).
            val bg = PcColorContrast.blend(colors.surf2, accent, 0.12f)
            PcColorContrast.ensureMinContrast(accent, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.STARGATE_COMMAND -> {
            val bg = PcColorContrast.blend(surfaceContainerLow(colors), accent, 0.14f)
            PcColorContrast.ensureMinContrast(accent, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.LIQUID_GLASS, PcNavChrome.FRUTIGER_AERO, PcNavChrome.ORBITAL_HUD -> {
            // Android groups ORBITAL_HUD + LIQUID_GLASS + FRUTIGER_AERO here (0.10
            // blend of surfaceContainerHigh).
            val bg = PcColorContrast.blend(colors.surf2, accent, 0.10f)
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.M3_EXPRESSIVE, PcNavChrome.MAC_AQUA, PcNavChrome.SKEUOMORPH -> {
            // 853f4c00: MAC_AQUA joins M3_EXPRESSIVE on surfaceContainerHigh.
            val bg = colors.surf2
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.PSP_XMB -> {
            // 853f4c00: surfaceContainerLow (collapsed to surf, G348-2).
            val bg = surfaceContainerLow(colors)
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.TOP_PIVOT -> {
            val bg = colors.surf
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.BOTTOM_DOCK -> {
            val bg = colors.surf2
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
        PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.COMPACT_DOCK,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST -> {
            // Android groups LEFT_RAIL + BOTTOM_EDITORIAL + COMPACT_DOCK here (surfaceContainer).
            val bg = colors.surf
            PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT) to bg
        }
    }

    // ---- ThemedToolPanel: header variant ----

    /** Android ThemedToolPanel's per-chrome header layout. */
    fun panelHeaderChrome(navChrome: PcNavChrome): PcPanelHeaderChrome = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.LCARS_SWEEP,
            titleCase = PcTitleCase.UPPER,
            titleBold = true,
            titleLetterSpacingSp = 1.6f,
            accentBar = null,
            headerBandAccentAlpha = 1f,
            dividerThicknessPx = null,
            dividerAccentAlpha = null,
        )
        PcNavChrome.BOTTOM_TERMINAL -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.TERMINAL_BRACKET,
            titleCase = PcTitleCase.UPPER,
            titleBold = false,
            titleLetterSpacingSp = 1.1f,
            accentBar = null,
            headerBandAccentAlpha = 0.14f,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.5f,
        )
        PcNavChrome.PIP_BOY -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.TERMINAL_BRACKET,
            titleCase = PcTitleCase.UPPER,
            titleBold = false,
            titleLetterSpacingSp = 1.1f,
            // a60b1d1c: the 2 px full-width accent bar above the
            // header row is the only PIP_BOY header difference.
            accentBar = PcHeaderAccentBar(PcAccentBarKind.TOP_FULL_WIDTH, widthPx = 0, heightPx = 2),
            headerBandAccentAlpha = 0.14f,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.5f,
        )
        PcNavChrome.TOP_PIVOT -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.TOP_PIVOT_STRIP,
            titleCase = PcTitleCase.LOWER,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.TOP_STRIP, widthPx = 0, heightPx = 4),
            headerBandAccentAlpha = null,
            dividerThicknessPx = null,
            dividerAccentAlpha = null,
        )
        PcNavChrome.LEFT_RAIL -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.LEFT_RAIL_RULE,
            titleCase = PcTitleCase.UPPER,
            titleBold = false,
            titleLetterSpacingSp = 1.4f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEFT_RULE, widthPx = 3, heightPx = 0),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.BOTTOM_EDITORIAL -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.BOTTOM_EDITORIAL_MASTHEAD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1.5f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.STARGATE_COMMAND -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.STARGATE_CHEVRON,
            titleCase = PcTitleCase.UPPER,
            titleBold = true,
            titleLetterSpacingSp = 1.4f,
            // a60b1d1c: 14x6 chevron lozenge before the title.
            accentBar = PcHeaderAccentBar(PcAccentBarKind.CHEVRON, widthPx = 14, heightPx = 6),
            headerBandAccentAlpha = 0.14f,
            dividerThicknessPx = 1.25f,
            dividerAccentAlpha = 0.55f,
        )
        PcNavChrome.BOTTOM_DOCK -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.LIQUID_GLASS -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.M3_EXPRESSIVE -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            // a60b1d1c: bold title + 4x22 leading accent pill.
            titleBold = true,
            titleLetterSpacingSp = null,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEADING_PILL, widthPx = 4, heightPx = 22),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.WINAMP_CLASSIC -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.WINAMP_TITLEBAR,
            titleCase = PcTitleCase.UPPER,
            // 853f4c00: Black-weight title — the bridge has no Black weight,
            // so bold is the closest rendering.
            titleBold = true,
            titleLetterSpacingSp = 1.2f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEADING_BAR, widthPx = 12, heightPx = 4),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.WIN95_CLASSIC -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.WIN95_TITLEBAR,
            titleCase = PcTitleCase.AS_IS,
            titleBold = true,
            titleLetterSpacingSp = null,
            accentBar = null,
            // The whole title row is the accent fill (band alpha 1f, as
            // LCARS); the close button is a 3D raised square (no bridge field).
            headerBandAccentAlpha = 1f,
            dividerThicknessPx = null,
            dividerAccentAlpha = null,
        )
        PcNavChrome.MAC_AQUA -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.MAC_AQUA_PINSTRIPE,
            titleCase = PcTitleCase.AS_IS,
            // 853f4c00: SemiBold title — the bridge has no SemiBold weight,
            // so bold is the closest rendering. The traffic-light orbs have
            // no bridge equivalent (Compose MacAquaTrafficLights); the
            // divider is outlineVariant at 0.65 alpha on Android, carried
            // here as a plain outlineVariant divider.
            titleBold = true,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.FRUTIGER_AERO -> PcPanelHeaderChrome(
            // 853f4c00: joins the polished branch (same values as LIQUID_GLASS).
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.PSP_XMB -> PcPanelHeaderChrome(
            // 853f4c00: polished branch + the 8px accent dot before the title.
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = false,
            titleLetterSpacingSp = null,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEADING_DOT, widthPx = 8, heightPx = 8),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.ORBITAL_HUD -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.UPPER,
            titleBold = false,
            titleLetterSpacingSp = 1.1f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEADING_DOT, widthPx = 10, heightPx = 10),
            headerBandAccentAlpha = 0.10f,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.COMPACT_DOCK -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = true,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = 0.45f,
        )
        PcNavChrome.SWISS_GRID -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.LEFT_RAIL_RULE,
            titleCase = PcTitleCase.UPPER,
            titleBold = true,
            titleLetterSpacingSp = 1.2f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.LEFT_RULE, widthPx = 3, heightPx = 0),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.BRUTALIST -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.TOP_PIVOT_STRIP,
            titleCase = PcTitleCase.UPPER,
            titleBold = true,
            titleLetterSpacingSp = 1.0f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.TOP_STRIP, widthPx = 0, heightPx = 3),
            headerBandAccentAlpha = null,
            dividerThicknessPx = 2f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.SKEUOMORPH -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.POLISHED_CARD,
            titleCase = PcTitleCase.AS_IS,
            titleBold = true,
            titleLetterSpacingSp = null,
            accentBar = null,
            headerBandAccentAlpha = null,
            dividerThicknessPx = 1.5f,
            dividerAccentAlpha = null,
        )
        PcNavChrome.CYBERPUNK -> PcPanelHeaderChrome(
            variant = PcPanelHeaderVariant.TERMINAL_BRACKET,
            titleCase = PcTitleCase.UPPER,
            titleBold = true,
            titleLetterSpacingSp = 1.4f,
            accentBar = PcHeaderAccentBar(PcAccentBarKind.TOP_FULL_WIDTH, widthPx = 0, heightPx = 2),
            headerBandAccentAlpha = 0.14f,
            dividerThicknessPx = 1.5f,
            dividerAccentAlpha = 0.7f,
        )
    }

    // ---- ThemedToolPanel: shape / container / border / elevation ----

    /**
     * Android ThemedToolPanel `shape`. LCARS is asymmetric
     * (24/10/24/10); the 4 new packs: PIP_BOY 2, STARGATE 6,
     * LIQUID_GLASS + M3_EXPRESSIVE cornerLarge. Cycle 370:
     * WINAMP + WIN95 rectangles, FRUTIGER_AERO + MAC_AQUA 14,
     * PSP_XMB 10.
     */
    fun panelShape(navChrome: PcNavChrome, pack: PcLayoutPack): PcCornerRadii = when (navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST -> PcCornerRadii.RECTANGLE
        PcNavChrome.LCARS_SPLIT_FRAME -> PcCornerRadii(24, 10, 24, 10)
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK -> PcCornerRadii.uniform(2)
        PcNavChrome.BOTTOM_EDITORIAL -> PcCornerRadii.uniform(2)
        PcNavChrome.LEFT_RAIL, PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(6)
        PcNavChrome.SKEUOMORPH -> PcCornerRadii.uniform(8)
        PcNavChrome.LIQUID_GLASS, PcNavChrome.M3_EXPRESSIVE, PcNavChrome.ORBITAL_HUD -> PcCornerRadii.uniform(pack.cornerLarge)
        PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA -> PcCornerRadii.uniform(14)
        PcNavChrome.PSP_XMB -> PcCornerRadii.uniform(10)
        PcNavChrome.COMPACT_DOCK -> PcCornerRadii.uniform(pack.cornerMedium)
        PcNavChrome.BOTTOM_DOCK -> PcCornerRadii.uniform(pack.cornerLarge)
    }

    /** Android ThemedToolPanel `containerColor` (alpha applied). */
    fun panelContainerColor(navChrome: PcNavChrome, colors: PcThemeColors): Color = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> withAlpha(Color.BLACK, 0.94f)
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY -> withAlpha(colors.bg, 0.95f)
        PcNavChrome.CYBERPUNK -> withAlpha(colors.bg, 0.94f)
        PcNavChrome.STARGATE_COMMAND -> withAlpha(surfaceContainerLow(colors), 0.95f)
        PcNavChrome.TOP_PIVOT -> withAlpha(colors.surf, 0.97f)
        PcNavChrome.LIQUID_GLASS -> withAlpha(colors.surf2, 0.85f)
        PcNavChrome.ORBITAL_HUD -> withAlpha(colors.surf2, 0.88f)
        PcNavChrome.M3_EXPRESSIVE, PcNavChrome.SKEUOMORPH -> withAlpha(colors.surf2, 0.96f)
        PcNavChrome.BOTTOM_DOCK -> withAlpha(colors.surf2, 0.92f)
        PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.COMPACT_DOCK -> withAlpha(colors.surf, 0.96f)
        PcNavChrome.SWISS_GRID -> withAlpha(colors.surf, 0.98f)
        PcNavChrome.BRUTALIST -> withAlpha(colors.surf, 0.99f)
        // Cycle 370: surfaceContainer collapses to surf (G348-2), so
        // WINAMP / WIN95 / MAC_AQUA read surf; PSP_XMB reads the
        // surfaceContainerLow helper (also surf).
        PcNavChrome.WINAMP_CLASSIC -> withAlpha(colors.surf, 0.96f)
        PcNavChrome.WIN95_CLASSIC -> withAlpha(colors.surf, 0.98f)
        PcNavChrome.FRUTIGER_AERO -> withAlpha(colors.surf2, 0.86f)
        PcNavChrome.PSP_XMB -> withAlpha(surfaceContainerLow(colors), 0.82f)
        PcNavChrome.MAC_AQUA -> withAlpha(colors.surf, 0.96f)
    }

    /** Android ThemedToolPanel `border` (null = no border). */
    fun panelBorder(navChrome: PcNavChrome, colors: PcThemeColors, accent: Color): PcChromeBorder? =
        when (navChrome) {
            PcNavChrome.BOTTOM_TERMINAL ->
                PcChromeBorder(1f, withAlpha(accent, 0.7f), "accent@0.70")
            PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK ->
                PcChromeBorder(1.5f, withAlpha(accent, 0.85f), "accent@0.85")
            PcNavChrome.STARGATE_COMMAND ->
                PcChromeBorder(1.25f, withAlpha(accent, 0.65f), "accent@0.65")
            PcNavChrome.LIQUID_GLASS ->
                PcChromeBorder(1f, withAlpha(colors.ink, 0.24f), "onSurface@0.24")
            PcNavChrome.ORBITAL_HUD ->
                PcChromeBorder(1f, withAlpha(accent, 0.45f), "accent@0.45")
            PcNavChrome.COMPACT_DOCK ->
                PcChromeBorder(0.75f, withAlpha(colors.outv, 0.70f), "outlineVariant@0.70")
            PcNavChrome.M3_EXPRESSIVE ->
                PcChromeBorder(1f, withAlpha(colors.outv, 0.5f), "outlineVariant@0.50")
            PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.SWISS_GRID ->
                PcChromeBorder(1f, withAlpha(colors.outv, 1f), "outlineVariant")
            PcNavChrome.BRUTALIST ->
                PcChromeBorder(2f, withAlpha(colors.ink, 1f), "onSurface")
            PcNavChrome.SKEUOMORPH ->
                PcChromeBorder(1.5f, withAlpha(colors.outv, 0.85f), "outlineVariant@0.85")
            PcNavChrome.BOTTOM_DOCK ->
                PcChromeBorder(1f, withAlpha(colors.outv, 0.55f), "outlineVariant@0.55")
            PcNavChrome.FRUTIGER_AERO ->
                PcChromeBorder(1f, withAlpha(Color.WHITE, 0.42f), "white@0.42")
            PcNavChrome.PSP_XMB ->
                PcChromeBorder(0.75f, withAlpha(accent, 0.36f), "accent@0.36")
            PcNavChrome.MAC_AQUA ->
                PcChromeBorder(1f, withAlpha(colors.outv, 0.75f), "outlineVariant@0.75")
            PcNavChrome.LCARS_SPLIT_FRAME, PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC -> null
        }

    /**
     * Android `elevatedChrome` — tonal 6 dp / shadow 8 dp.
     * Android elevates BOTTOM_DOCK, ORBITAL_HUD, LIQUID_GLASS,
     * M3_EXPRESSIVE, FRUTIGER_AERO, MAC_AQUA, SKEUOMORPH.
     */
    fun panelElevated(navChrome: PcNavChrome): Boolean = when (navChrome) {
        PcNavChrome.BOTTOM_DOCK, PcNavChrome.ORBITAL_HUD, PcNavChrome.LIQUID_GLASS,
        PcNavChrome.M3_EXPRESSIVE, PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA,
        PcNavChrome.SKEUOMORPH -> true
        else -> false
    }

    // ---- ThemedHudChip ----

    /**
     * Android `hudChipColors` — (foreground, opaque reference
     * background) for a HUD chip. Active chips are the accent
     * fill with [activeAccentForeground]; inactive chips are the
     * chrome's quiet surface with the accent (or onSurface) held
     * at WCAG AA text on it.
     */
    fun hudChipColors(
        active: Boolean,
        accent: Color,
        navChrome: PcNavChrome,
        colors: PcThemeColors,
    ): Pair<Color, Color> {
        if (active) {
            val bg = withAlpha(accent, 1f)
            return activeAccentForeground(bg, colors) to bg
        }
        return when (navChrome) {
            PcNavChrome.LCARS_SPLIT_FRAME -> {
                val fg = PcColorContrast.ensureMinContrast(accent, Color.BLACK, PcColorContrast.WCAG_AA_TEXT)
                fg to Color.BLACK
            }
            PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY -> {
                val fg = PcColorContrast.ensureMinContrast(accent, colors.bg, PcColorContrast.WCAG_AA_TEXT)
                fg to colors.bg
            }
            PcNavChrome.STARGATE_COMMAND -> {
                val bg = surfaceContainerLow(colors)
                val fg = PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT)
                fg to bg
            }
            else -> {
                val bg = colors.surf2
                val fg = PcColorContrast.ensureMinContrast(colors.ink, bg, PcColorContrast.WCAG_AA_TEXT)
                fg to bg
            }
        }
    }

    /**
     * Android ThemedHudChip `shape` (999 = pill). No pack
     * parameter: the only pack-driven branch is COMPACT_DOCK
     * (cornerMedium), which has no Windows pack (gap G348-1).
     */
    fun hudChipShape(navChrome: PcNavChrome): PcCornerRadii = when (navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST -> PcCornerRadii.RECTANGLE
        PcNavChrome.LCARS_SPLIT_FRAME,
        PcNavChrome.BOTTOM_DOCK,
        PcNavChrome.ORBITAL_HUD,
        PcNavChrome.LIQUID_GLASS,
        PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.FRUTIGER_AERO,
        PcNavChrome.MAC_AQUA,
        -> PcCornerRadii.PILL
        PcNavChrome.PSP_XMB, PcNavChrome.COMPACT_DOCK -> PcCornerRadii.uniform(10)
        PcNavChrome.SKEUOMORPH -> PcCornerRadii.uniform(6)
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK -> PcCornerRadii.uniform(2)
        PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.STARGATE_COMMAND ->
            PcCornerRadii.uniform(4)
    }

    /** Android ThemedHudChip `bg` (inactive-state surface; active chips use [hudChipColors] baseBg). */
    fun hudChipBackground(
        isActive: Boolean,
        navChrome: PcNavChrome,
        colors: PcThemeColors,
        baseBg: Color,
    ): Color = when {
        isActive -> baseBg
        navChrome == PcNavChrome.LCARS_SPLIT_FRAME -> withAlpha(Color.BLACK, 0.85f)
        navChrome == PcNavChrome.BOTTOM_TERMINAL || navChrome == PcNavChrome.PIP_BOY ->
            withAlpha(colors.bg, 0.88f)
        navChrome == PcNavChrome.STARGATE_COMMAND -> withAlpha(surfaceContainerLow(colors), 0.88f)
        navChrome == PcNavChrome.LIQUID_GLASS -> withAlpha(colors.surf2, 0.78f)
        navChrome == PcNavChrome.ORBITAL_HUD -> withAlpha(colors.surf2, 0.82f)
        // Cycle 370: surfaceContainer collapses to surf (G348-2), so
        // WINAMP / WIN95 read surf; PSP_XMB reads the low helper (also surf).
        navChrome == PcNavChrome.WINAMP_CLASSIC || navChrome == PcNavChrome.WIN95_CLASSIC ->
            withAlpha(colors.surf, 0.94f)
        navChrome == PcNavChrome.FRUTIGER_AERO -> withAlpha(colors.surf2, 0.82f)
        navChrome == PcNavChrome.PSP_XMB -> withAlpha(surfaceContainerLow(colors), 0.78f)
        navChrome == PcNavChrome.MAC_AQUA -> withAlpha(colors.surf2, 0.90f)
        else -> withAlpha(colors.surf2, 0.86f)
    }

    /** Android ThemedHudChip `border` (null = no border, TOP_PIVOT). */
    fun hudChipBorder(
        navChrome: PcNavChrome,
        colors: PcThemeColors,
        accent: Color,
        isActive: Boolean,
    ): PcChromeBorder? = when (navChrome) {
        PcNavChrome.BOTTOM_TERMINAL ->
            PcChromeBorder(1f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK ->
            PcChromeBorder(
                1.5f,
                if (isActive) accent else withAlpha(accent, 0.55f),
                if (isActive) "accent" else "accent@0.55",
            )
        PcNavChrome.STARGATE_COMMAND ->
            PcChromeBorder(1.25f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.LIQUID_GLASS ->
            PcChromeBorder(
                1f,
                if (isActive) accent else withAlpha(colors.ink, 0.22f),
                if (isActive) "accent" else "onSurface@0.22",
            )
        PcNavChrome.ORBITAL_HUD ->
            PcChromeBorder(
                1f,
                if (isActive) accent else withAlpha(accent, 0.45f),
                if (isActive) "accent" else "accent@0.45",
            )
        PcNavChrome.COMPACT_DOCK ->
            PcChromeBorder(0.75f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.M3_EXPRESSIVE ->
            PcChromeBorder(1f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.LCARS_SPLIT_FRAME ->
            PcChromeBorder(1.5f, accent, "accent")
        PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.SWISS_GRID ->
            PcChromeBorder(1f, colors.outv, "outlineVariant")
        PcNavChrome.BRUTALIST ->
            PcChromeBorder(2f, colors.ink, "onSurface")
        PcNavChrome.SKEUOMORPH ->
            PcChromeBorder(1.5f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.BOTTOM_DOCK ->
            PcChromeBorder(1f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.FRUTIGER_AERO ->
            PcChromeBorder(
                1f,
                if (isActive) withAlpha(Color.WHITE, 0.65f) else withAlpha(Color.WHITE, 0.35f),
                if (isActive) "white@0.65" else "white@0.35",
            )
        PcNavChrome.PSP_XMB ->
            PcChromeBorder(
                1f,
                if (isActive) accent else withAlpha(colors.outv, 0.45f),
                if (isActive) "accent" else "outlineVariant@0.45",
            )
        PcNavChrome.MAC_AQUA ->
            PcChromeBorder(1f, if (isActive) accent else colors.outv, if (isActive) "accent" else "outlineVariant")
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC -> null
    }

    /**
     * Android ThemedHudChip label weight: bold when active or
     * LCARS, semi-bold otherwise. (Windows has no SemiBold in
     * java.awt.Font — the WinUI 3 shell renders SemiBold; the
     * bridge renders bold vs plain from this flag.)
     */
    fun hudChipLabelBold(isActive: Boolean, navChrome: PcNavChrome): Boolean =
        isActive || navChrome == PcNavChrome.LCARS_SPLIT_FRAME

    // ---- ThemedSectionTitle ----

    /**
     * Android ThemedSectionTitle's marker. VERIFIED NO-CHANGE in
     * a60b1d1c: none of the 4 new packs adds a branch, so they all
     * return [PcSectionTitleMarker.NONE] — the plain title.
     * Cycle 370 adds branches for 3 of the 5 new packs: PSP_XMB
     * gets the 8x8 primary dot, WINAMP_CLASSIC the 6px primary
     * dot, WIN95_CLASSIC the hairline divider under the title
     * (as BOTTOM_EDITORIAL); FRUTIGER_AERO + MAC_AQUA stay plain.
     */
    fun sectionTitleMarker(navChrome: PcNavChrome): PcSectionTitleMarker = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> PcSectionTitleMarker.LCARS_PILL
        PcNavChrome.ORBITAL_HUD -> PcSectionTitleMarker.ORBITAL_DOT
        PcNavChrome.LEFT_RAIL -> PcSectionTitleMarker.LEFT_RULE
        PcNavChrome.BOTTOM_TERMINAL -> PcSectionTitleMarker.TERMINAL_PROMPT
        PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.WIN95_CLASSIC -> PcSectionTitleMarker.EDITORIAL_DIVIDER
        PcNavChrome.PSP_XMB -> PcSectionTitleMarker.PSP_DOT
        PcNavChrome.WINAMP_CLASSIC -> PcSectionTitleMarker.WINAMP_DOT
        else -> PcSectionTitleMarker.NONE
    }

    // ---- WorldChatBar geometry ----

    /**
     * Android WorldChatBar `shape` (the bar itself). LCARS is
     * asymmetric (20/10/20/10); the 4 new packs: PIP_BOY 2,
     * STARGATE 4, LIQUID_GLASS 999 (pill), M3_EXPRESSIVE
     * cornerLarge. Cycle 370: WINAMP + WIN95 rectangles,
     * FRUTIGER_AERO + MAC_AQUA pills, PSP_XMB 12.
     */
    fun chatBarShape(navChrome: PcNavChrome, pack: PcLayoutPack): PcCornerRadii = when (navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST -> PcCornerRadii.RECTANGLE
        PcNavChrome.LCARS_SPLIT_FRAME -> PcCornerRadii(20, 10, 20, 10)
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.PIP_BOY, PcNavChrome.CYBERPUNK ->
            PcCornerRadii.uniform(2)
        PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.LEFT_RAIL -> PcCornerRadii.uniform(6)
        PcNavChrome.SKEUOMORPH -> PcCornerRadii.uniform(8)
        PcNavChrome.COMPACT_DOCK -> PcCornerRadii.uniform(pack.cornerMedium)
        PcNavChrome.LIQUID_GLASS, PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA, PcNavChrome.ORBITAL_HUD -> PcCornerRadii.PILL
        PcNavChrome.PSP_XMB -> PcCornerRadii.uniform(12)
        PcNavChrome.BOTTOM_DOCK, PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(pack.cornerLarge)
    }

    /** Android WorldChatBar `feedShape` (the collapsible mini-feed above the bar). */
    fun chatBarFeedShape(navChrome: PcNavChrome, pack: PcLayoutPack): PcCornerRadii = when (navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC -> PcCornerRadii.RECTANGLE
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.PIP_BOY ->
            PcCornerRadii.uniform(2)
        PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.LCARS_SPLIT_FRAME -> PcCornerRadii(16, 8, 8, 8)
        PcNavChrome.LIQUID_GLASS -> PcCornerRadii.uniform(24)
        PcNavChrome.ORBITAL_HUD -> PcCornerRadii.uniform(pack.cornerLarge)
        PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(20)
        PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA -> PcCornerRadii.uniform(14)
        PcNavChrome.PSP_XMB -> PcCornerRadii.uniform(10)
        else -> PcCornerRadii.uniform(pack.cornerMedium)
    }

    /** Android WorldChatBar `containerColor` (alpha applied). */
    fun chatBarContainerColor(navChrome: PcNavChrome, colors: PcThemeColors): Color = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> withAlpha(Color.BLACK, 0.88f)
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY -> withAlpha(colors.bg, 0.92f)
        PcNavChrome.STARGATE_COMMAND -> withAlpha(surfaceContainerLow(colors), 0.92f)
        PcNavChrome.LIQUID_GLASS -> withAlpha(colors.surf2, 0.80f)
        PcNavChrome.ORBITAL_HUD -> withAlpha(colors.surf2, 0.84f)
        PcNavChrome.M3_EXPRESSIVE -> withAlpha(colors.surf2, 0.90f)
        // Cycle 370: surfaceContainer collapses to surf (G348-2), so
        // WINAMP / WIN95 / MAC_AQUA read surf; PSP_XMB reads the low
        // helper (also surf).
        PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC -> withAlpha(colors.surf, 0.96f)
        PcNavChrome.FRUTIGER_AERO -> withAlpha(colors.surf2, 0.84f)
        PcNavChrome.PSP_XMB -> withAlpha(surfaceContainerLow(colors), 0.80f)
        PcNavChrome.MAC_AQUA -> withAlpha(colors.surf, 0.94f)
        else -> withAlpha(colors.surf, 0.90f)
    }

    /**
     * Android WorldChatBar `border` — the input-focused state
     * drives the colour (primary when focused, a dimmed token
     * when not); the width is per-chrome. Note the 1.25 px width
     * is new in a60b1d1c for BOTTOM_TERMINAL/PIP_BOY (was 1.0).
     */
    fun chatBarBorder(navChrome: PcNavChrome, colors: PcThemeColors, inputFocused: Boolean): PcChromeBorder =
        when (navChrome) {
            PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY ->
                PcChromeBorder(
                    1.25f,
                    if (inputFocused) colors.pri else withAlpha(colors.pri, 0.65f),
                    if (inputFocused) "primary" else "primary@0.65",
                )
            PcNavChrome.STARGATE_COMMAND ->
                PcChromeBorder(
                    1.25f,
                    if (inputFocused) colors.pri else withAlpha(colors.pri, 0.55f),
                    if (inputFocused) "primary" else "primary@0.55",
                )
            PcNavChrome.LCARS_SPLIT_FRAME ->
                PcChromeBorder(
                    1.5f,
                    if (inputFocused) colors.pri else withAlpha(colors.sec, 0.7f),
                    if (inputFocused) "primary" else "secondary@0.70",
                )
            PcNavChrome.LIQUID_GLASS ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else withAlpha(colors.ink, 0.24f),
                    if (inputFocused) "primary" else "onSurface@0.24",
                )
            PcNavChrome.M3_EXPRESSIVE ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else withAlpha(colors.pri, 0.45f),
                    if (inputFocused) "primary" else "primary@0.45",
                )
            PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC ->
                PcChromeBorder(
                    0.5f,
                    Color(0, 0, 0, 0),
                    "transparent",
                )
            PcNavChrome.FRUTIGER_AERO ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else withAlpha(Color.WHITE, 0.42f),
                    if (inputFocused) "primary" else "white@0.42",
                )
            PcNavChrome.PSP_XMB ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else withAlpha(colors.pri, 0.32f),
                    if (inputFocused) "primary" else "primary@0.32",
                )
            PcNavChrome.MAC_AQUA ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else colors.outv,
                    if (inputFocused) "primary" else "outlineVariant",
                )
            else ->
                PcChromeBorder(
                    1f,
                    if (inputFocused) colors.pri else withAlpha(colors.outv, 0.75f),
                    if (inputFocused) "primary" else "outlineVariant@0.75",
                )
        }

    // ---- AdaptiveSplitCockpit ----

    /**
     * Android AdaptiveSplitCockpitPane `headerBg` (opaque — no
     * alpha). The 4-new-packs delta: PIP_BOY joins
     * BOTTOM_TERMINAL on background; LIQUID_GLASS +
     * M3_EXPRESSIVE join ORBITAL_HUD on surfaceContainerHigh;
     * STARGATE_COMMAND takes surfaceContainerLow. Cycle 370:
     * FRUTIGER_AERO + MAC_AQUA join LIQUID_GLASS +
     * M3_EXPRESSIVE on surfaceContainerHigh; WINAMP_CLASSIC +
     * WIN95_CLASSIC take surfaceContainer (collapsed to surf)
     * and PSP_XMB surfaceContainerLow — both the else branch.
     */
    fun cockpitHeaderBackground(navChrome: PcNavChrome, colors: PcThemeColors): Color = when (navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> colors.surf
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY -> colors.bg
        PcNavChrome.ORBITAL_HUD, PcNavChrome.LIQUID_GLASS, PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA -> colors.surf2
        PcNavChrome.STARGATE_COMMAND -> surfaceContainerLow(colors)
        else -> surfaceContainerLow(colors)
    }
}
