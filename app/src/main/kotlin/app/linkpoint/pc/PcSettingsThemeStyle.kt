package app.linkpoint.pc

import java.awt.Color

/**
 * Settings theme style — the R1 piece of Android a60b1d1c
 * ("feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106; remote Linkpoint-Android head d7557524), mirror
 * cycle 349.
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (re-fetched this cycle, SHAs recomputed locally):
 * - SettingsThemeStyle.kt blob 28b87d21 (418 lines; the brief's
 *   "419" counts the file with its trailing newline) — the +30/-11
 *   delta (41 lines touched): the 4 new packs join [listSpacing]
 *   (PIP_BOY 10dp, STARGATE_COMMAND 12dp, LIQUID_GLASS +
 *   M3_EXPRESSIVE 14dp), [buttonShape] (PIP_BOY 2dp, STARGATE 4dp,
 *   LIQUID_GLASS + M3_EXPRESSIVE pill), [badgeShape] (same pattern),
 *   and [PresetGroupHeaderStrip] (PIP_BOY "[::]" marker,
 *   STARGATE_COMMAND 14x6 chevron). Verified complete: all 14
 *   occurrences of the 4 new pack names in the file sit in exactly
 *   those 4 functions — there are no other 4-pack branches in it.
 * - SettingsThemeStyleTest.kt blob e2a1a10a (78 lines) — the
 *   Android test this mirrors: listSpacing >= 8 for every layout,
 *   and the badge-contrast loop (accent on a 0.24-blended bg holds
 *   WCAG AA text 4.5:1).
 * - a60b1d1c is the newest commit touching this file at d7557524
 *   (verified via the commits API), so the parent→head diff IS
 *   the a60b1d1c delta for this file.
 *
 * ALREADY COVERED by earlier cycles — not re-mirrored:
 * - Cycle 337: the 4 packs themselves (PcLayoutPack entries +
 *   PcNavChrome values in Theme.kt, corner radii + border widths
 *   verified verbatim against Android LayoutPacks.kt).
 * - Mirror cycle 115: the preset-group half of this same file —
 *   [PcPresetGroupStyle.tagline] is Android's presetGroupTagline
 *   verbatim and [PcPresetGroupStyle.accent] is presetGroupAccent
 *   (with the documented tertiary -> sec2 substitution); the
 *   [PcTheme.headerText] rule is Android's formatTitle.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - Shapes become [PcCornerRadii]: RectangleShape -> RECTANGLE,
 *   RoundedCornerShape(n.dp) -> uniform(n), 999.dp -> PILL.
 *   Android dp == px at 96 DPI, as in PcNavChromeGeometry.
 * - The BOTTOM_DOCK button shape reads the pack's own cornerSmall
 *   (POLISHED 10); the BOTTOM_DOCK *badge* shape is a pill — the
 *   two shapes deliberately differ for that chrome, pinned by a
 *   check below.
 * - The header-strip marker becomes data ([PcPresetGroupMarker]):
 *   the WinUI 3 shell draws it; the bridge's appearance picker
 *   renders the TEXT markers as labels and the shape markers as
 *   coloured boxes. The BOX marker's corner is the pack's badge
 *   radius, so it tracks [badgeShape].
 * - The accent badge ([accentBadgeStyle]) is the direct consumer
 *   of [badgeShape]: bg blends surfaceContainerHigh (bridge surf2
 *   — the same collapse as cycle 348, G348-2) toward the accent
 *   at 0.24, fg is the accent contrast-raised to the 4.5 text
 *   floor on that bg, and the border is 1px accent@0.55 except
 *   TOP_PIVOT, which has none.
 * - Android `NavChrome` has 17 values; [PcNavChrome] has 15 —
 *   ORBITAL_HUD and COMPACT_DOCK packs are still unported
 *   (cycle 337 note, gap G348-1 carried). Their Android branches
 *   (listSpacing 12 / button 8 / badge 6 for COMPACT_DOCK,
 *   listSpacing 12 / button + badge pill for ORBITAL_HUD) are
 *   unreachable from this model and gain branches when the packs
 *   land. PSP_XMB now carries the COMPACT_DOCK 8/6 radii (cycle 370).
 * - FORWARD/BACK: untouched by this cycle — pure style tables,
 *   no key path, no dispatch path, no input state. W/S + arrows
 *   still move only the orbit camera; avatar forward/back stays
 *   joystick-only. The keyboard→avatar mount is still the open
 *   product decision from cycle 346, NOT made here. A style
 *   change resets joystick/pad state unconditionally
 *   (PcMovementPad.styleChangeResetsJoystick, cycle 346 §10.5).
 *
 * This file is the pure half only (no Swing, no AppConfig, no
 * other bridge file) so it compiles standalone. Shell code is
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Which marker the preset-group header strip draws for a chrome. */
enum class PcPresetGroupMarkerKind {
    /** A text marker ("::" / "[::]"). */
    TEXT,
    /** The LCARS 22x10 pill. */
    PILL,
    /** The STARGATE 14x6 chevron box (corner 2). */
    CHEVRON,
    /** The LEFT_RAIL / BOTTOM_EDITORIAL 3x16 vertical bar. */
    BAR,
    /** A 10x10 box clipped to the pack's badge shape. */
    BOX,
}

/** The preset-group header-strip marker for one layout pack. */
data class PcPresetGroupMarker(
    val kind: PcPresetGroupMarkerKind,
    /** Marker width in px (Android dp). */
    val widthDp: Int,
    /** Marker height in px (Android dp). */
    val heightDp: Int,
    /** Corner radius in px for CHEVRON (2) / BOX (the badge radius); 0 otherwise. */
    val cornerDp: Int = 0,
    /** Marker text for TEXT kind ("::" / "[::]"); null otherwise. */
    val text: String? = null,
)

/** The resolved style of one [SettingsAccentBadge]-style badge. */
data class PcAccentBadgeStyle(
    /** bg = blend(surf2, accent, 0.24). */
    val background: Color,
    /** fg = accent contrast-raised to 4.5:1 on [background]. */
    val foreground: Color,
    /** 1px accent@0.55 border; null for TOP_PIVOT. */
    val border: PcChromeBorder?,
)

object PcSettingsThemeStyle {

    /**
     * Vertical spacing between list rows on the Settings screen
     * (Android SettingsThemeStyle.listSpacing, dp).
     * PIP_BOY joins the tight 10dp group; STARGATE_COMMAND joins
     * the 12dp group; LIQUID_GLASS + M3_EXPRESSIVE join the airy
     * 14dp group. Cycle 370: WINAMP_CLASSIC + WIN95_CLASSIC join
     * the tight 10dp group, PSP_XMB joins the 12dp group, and
     * FRUTIGER_AERO + MAC_AQUA join the airy 14dp group.
     */
    fun listSpacingDp(layout: PcLayoutPack): Int = when (layout.navChrome) {
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY,
        PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.BRUTALIST, PcNavChrome.CYBERPUNK -> 10
        PcNavChrome.LCARS_SPLIT_FRAME, PcNavChrome.STARGATE_COMMAND, PcNavChrome.PSP_XMB,
        PcNavChrome.ORBITAL_HUD, PcNavChrome.COMPACT_DOCK, PcNavChrome.SWISS_GRID -> 12
        PcNavChrome.BOTTOM_DOCK, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.TOP_PIVOT,
        PcNavChrome.LIQUID_GLASS, PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.FRUTIGER_AERO, PcNavChrome.MAC_AQUA, PcNavChrome.SKEUOMORPH,
        -> 14
        PcNavChrome.LEFT_RAIL -> 12
    }

    /**
     * Button corner shape (Android SettingsThemeStyle.buttonShape).
     * TOP_PIVOT + WINAMP_CLASSIC + WIN95_CLASSIC + SWISS_GRID + BRUTALIST + CYBERPUNK are sharp rectangles;
     * BOTTOM_DOCK reads the pack's own cornerSmall; PSP_XMB + COMPACT_DOCK are 8; SKEUOMORPH is 10;
     * the rest are fixed radii, LIQUID_GLASS + M3_EXPRESSIVE +
     * FRUTIGER_AERO + MAC_AQUA + ORBITAL_HUD pills.
     */
    fun buttonShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST, PcNavChrome.CYBERPUNK -> PcCornerRadii.RECTANGLE
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.PIP_BOY -> PcCornerRadii.uniform(2)
        PcNavChrome.BOTTOM_EDITORIAL -> PcCornerRadii.uniform(2)
        PcNavChrome.LEFT_RAIL, PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.PSP_XMB, PcNavChrome.COMPACT_DOCK -> PcCornerRadii.uniform(8)
        PcNavChrome.SKEUOMORPH -> PcCornerRadii.uniform(10)
        PcNavChrome.LCARS_SPLIT_FRAME,
        PcNavChrome.ORBITAL_HUD,
        PcNavChrome.LIQUID_GLASS,
        PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.FRUTIGER_AERO,
        PcNavChrome.MAC_AQUA,
        -> PcCornerRadii.PILL
        PcNavChrome.BOTTOM_DOCK -> PcCornerRadii.uniform(layout.cornerSmall)
    }

    /**
     * Badge corner shape (Android SettingsThemeStyle.badgeShape).
     * Same pattern as [buttonShape] except BOTTOM_DOCK is a pill
     * here, not cornerSmall — the one place the two shapes differ.
     * PSP_XMB + COMPACT_DOCK are 6 here (8 for buttons); SKEUOMORPH is 8; FRUTIGER_AERO +
     * MAC_AQUA + ORBITAL_HUD are pills, WINAMP_CLASSIC + WIN95_CLASSIC + SWISS_GRID + BRUTALIST + CYBERPUNK rectangles.
     */
    fun badgeShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.TOP_PIVOT, PcNavChrome.WINAMP_CLASSIC, PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.SWISS_GRID, PcNavChrome.BRUTALIST, PcNavChrome.CYBERPUNK -> PcCornerRadii.RECTANGLE
        PcNavChrome.BOTTOM_TERMINAL, PcNavChrome.BOTTOM_EDITORIAL, PcNavChrome.PIP_BOY -> PcCornerRadii.uniform(2)
        PcNavChrome.LEFT_RAIL, PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.PSP_XMB, PcNavChrome.COMPACT_DOCK -> PcCornerRadii.uniform(6)
        PcNavChrome.SKEUOMORPH -> PcCornerRadii.uniform(8)
        PcNavChrome.LCARS_SPLIT_FRAME,
        PcNavChrome.BOTTOM_DOCK,
        PcNavChrome.ORBITAL_HUD,
        PcNavChrome.LIQUID_GLASS,
        PcNavChrome.M3_EXPRESSIVE,
        PcNavChrome.FRUTIGER_AERO,
        PcNavChrome.MAC_AQUA,
        -> PcCornerRadii.PILL
    }

    /**
     * The preset-group header-strip marker (Android
     * PresetGroupHeaderStrip's navChrome `when`). PIP_BOY shares
     * the BOTTOM_TERMINAL branch but draws "[::]" where the
     * terminal draws "::"; STARGATE_COMMAND gets its own 14x6
     * chevron; every other chrome falls through to the 10x10 box
     * clipped to its badge shape, except LCARS (22x10 pill) and
     * LEFT_RAIL / BOTTOM_EDITORIAL (3x16 bar).
     */
    fun presetGroupHeaderMarker(layout: PcLayoutPack): PcPresetGroupMarker = when (layout.navChrome) {
        PcNavChrome.LCARS_SPLIT_FRAME -> PcPresetGroupMarker(PcPresetGroupMarkerKind.PILL, 22, 10)
        PcNavChrome.BOTTOM_TERMINAL -> PcPresetGroupMarker(PcPresetGroupMarkerKind.TEXT, 0, 0, text = "::")
        PcNavChrome.PIP_BOY -> PcPresetGroupMarker(PcPresetGroupMarkerKind.TEXT, 0, 0, text = "[::]")
        PcNavChrome.STARGATE_COMMAND -> PcPresetGroupMarker(PcPresetGroupMarkerKind.CHEVRON, 14, 6, cornerDp = 2)
        PcNavChrome.LEFT_RAIL, PcNavChrome.BOTTOM_EDITORIAL -> PcPresetGroupMarker(PcPresetGroupMarkerKind.BAR, 3, 16)
        else -> {
            val badge = badgeShape(layout)
            PcPresetGroupMarker(PcPresetGroupMarkerKind.BOX, 10, 10, cornerDp = badge.topStart)
        }
    }

    /**
     * The accent badge style (Android SettingsAccentBadge): bg is
     * the surfaceContainerHigh token blended 0.24 toward the
     * accent, fg is the accent raised to the WCAG AA text floor
     * (4.5:1) on that bg, and the border is 1px accent@0.55 —
     * except TOP_PIVOT, which draws no border. The bridge has no
     * surfaceContainerHigh token, so surf2 stands in (G348-2).
     */
    fun accentBadgeStyle(accent: Color, colors: PcThemeColors, layout: PcLayoutPack): PcAccentBadgeStyle {
        val bg = PcColorContrast.blend(colors.surf2, accent, 0.24f)
        val fg = PcColorContrast.ensureMinContrast(accent, bg, PcColorContrast.WCAG_AA_TEXT)
        val border = if (layout.navChrome == PcNavChrome.TOP_PIVOT) null
        else PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(accent, 0.55f), "accent@0.55")
        return PcAccentBadgeStyle(bg, fg, border)
    }
}
