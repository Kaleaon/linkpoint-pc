package app.linkpoint.pc

import java.awt.Color
import kotlin.math.max

/**
 * Appearance picker — the R2 piece of Android a60b1d1c
 * ("feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106; remote Linkpoint-Android head d7557524), mirror
 * cycle 350.
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (re-fetched this cycle, SHAs recomputed locally
 * via the git-blobs API + base64-to-bytes):
 * - AppearancePicker.kt blob 5e08c1e3 (954 lines) vs parent
 *   blob 6dcb1fe6 (680 lines) — the +279/-5 delta exactly
 *   (280 "+" lines minus the diff header, 6 "-" minus its header).
 *   a60b1d1c is the newest commit touching the file at d7557524,
 *   so the parent->head diff IS the a60b1d1c delta for this file.
 * - LayoutPacks.kt blob 3d6acd37 (vs parent e019d86a) — the
 *   FEATURED_COMBOS list the new strip consumes (11 combos: 6
 *   NEW in a60b1d1c + 5 classic-app combos in 853f4c00,
 *   mirror cycle 370) + the FeaturedDesignCombo data class.
 * - Palettes.kt blob 7c14e8c3 — the four combo palette keys
 *   (stargate_atlantis, liquid_glass, material_design_dark, lcars_tng)
 *   with their bg/pri/sec tokens — landed locally in mirror cycle 355
 *   (G350-1 closed); their chips now resolve.
 *
 * WHAT a60b1d1c ADDS to AppearancePicker.kt (all of it is in this
 * model — nothing else in the file changes):
 * 1. LiveDesignPreviewCard (NEW): a live card for the active
 *    Layout Pack x Palette — 72x48 selected wireframe, title via
 *    formatTitle (PIP_BOY wraps "[ name - palette ]"), subtitle,
 *    family badge (accent secondary) + a status badge (PIP_BOY:
 *    "CRT ON"/"CRT OFF", accent ok / onSurfaceVariant; otherwise
 *    "Daylight"/"Dark", accent info), border = pack borderWidth
 *    coerced to >= 1dp in primary@0.65, surfaceContainer bg,
 *    shapes.medium corners, and the CRT scanline overlay when
 *    PIP_BOY && crtEffectsEnabled. Inserted at the top of BOTH
 *    appearanceSettingsItems variants (panel column + LazyList
 *    "live_design_preview" item), followed by the featured strip
 *    and a divider before the layout-pack section.
 * 2. FeaturedDesignCombosStrip (NEW): "Featured Design Combos"
 *    section title + a horizontally scrolling row of the eleven
 *    FEATURED_COMBOS chips (6 in a60b1d1c + 5 classic-app in
 *    853f4c00, mirror cycle 370, in Android's 853f4c00 order). Chip shape = buttonShape(current
 *    layout); selected chip (layout AND palette keys both match):
 *    primaryContainer@0.65 bg, 1.5dp primary border, bold label,
 *    onPrimaryContainer fg; unselected: surfaceContainerLow bg,
 *    1dp outlineVariant border, medium label, onSurface fg.
 *    Three 10dp swatches (bg/pri/sec of the combo palette,
 *    extraSmall shape, 0.5dp outline border), min height 48dp.
 *    One tap applies layout + palette together.
 * 3. AppearanceLayoutPackSection: title gains the count
 *    ("Layout Pack (N)"), subtitle now names the colour-preset
 *    count ("any of the M colour presets"), and a CRT switch row
 *    appears — AnimatedVisibility, only when the active pack is
 *    PIP_BOY and a toggle callback exists: surfaceContainerLow
 *    surface, 1dp primary@0.55 border, small shape, title "CRT
 *    scanlines & phosphor vignette", summary "Subtle retro CRT
 *    texture over Pip-Boy chrome", testTag
 *    "appearance_crt_scanlines_switch". Tile taps now also
 *    perform the haptic (no Windows equivalent — not modelled).
 * 4. LayoutWireframePreview: the corner-radius `when` gains the
 *    4-pack branches (LIQUID_GLASS joins ORBITAL_HUD at 10,
 *    M3_EXPRESSIVE gets its own 9, STARGATE_COMMAND joins
 *    COMPACT_DOCK at 3) and four NEW draw arms — PIP_BOY
 *    (notched top CRT tab bar + phosphor scanline screen +
 *    segmented bottom telemetry footer), STARGATE_COMMAND
 *    (7-chevron strip + angular viewport + tactical bottom
 *    dock), LIQUID_GLASS (floating translucent capsule canopy +
 *    floating capsule dock island), M3_EXPRESSIVE (sculpted
 *    rounded viewport + bold oversized pill indicator in the
 *    bottom NavigationBar). The eight pre-existing arms are
 *    transcribed verbatim from the parent blob (regression-pinned
 *    by the checks, not re-derived).
 *
 * Mirror cycle 370 (Android 853f4c00, 2.0.5 landing) adds:
 * 5. FEATURED_COMBOS gains the 5 classic-app combos AND is
 *    reordered to Android's 853f4c00 list order (liquid_glass_light
 *    first; metro_zune_hd omitted — its `metro_zune` palette is
 *    not in this tree, so that combo stays unported); the live
 *    card gains a GLASS ON / GLASS OFF badge for glass-capable
 *    non-PipBoy packs (accent info when on, onSurfaceVariant
 *    when off); the layout-pack section gains a glass switch
 *    row (visible when the pack supports glass and a toggle
 *    callback exists). The 5 new wireframe arms are NOT
 *    modelled — their Compose arms use drawCircle / drawPath
 *    and the PcWireframeOp model has only Rect / RoundRect /
 *    Line (gap, see winui/mirror370-windows-followup.md).
 *
 * DEPENDS ON R1 (cycle 349): the card + strip call
 * SettingsThemeStyle.formatTitle / buttonShape / badgeShape
 * (PcSettingsThemeStyle) and the PresetGroupHeaderStrip markers;
 * the live card's family badge reuses [PcSettingsThemeStyle]
 * .accentBadgeStyle.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The wireframe becomes data: [PcWireframeOp] elements
 *   (rect / round-rect / line) in canvas px at a given size,
 *   with colour ROLES resolved by [wireframeColors]. The WinUI 3
 *   shell draws them; the bridge's AppearancePanel paints the
 *   same elements with Graphics2D (follow-up, G348-3 family).
 *   Geometry is evaluated at the requested size, so the card
 *   (72x48) and the tile (48x32) share one table — the checks
 *   pin exact coordinates at both sizes.
 * - Colour-role mapping (Android Material ColorScheme ->
 *   PcThemeColors): background -> bg, surface -> surf2 (the
 *   bridge has no surfaceVariant token — surf2 is the closest
 *   elevated surface; same collapse family as G348-2),
 *   surfaceContainer -> surf, surfaceContainerLow -> surf
 *   (G348-2), primary -> pri, secondary -> sec, tertiary ->
 *   sec2 (the same tertiary substitution PcPresetGroupStyle
 *   .accent uses — the bridge has no tertiary token),
 *   outlineVariant -> outv, onSurfaceVariant -> ink2,
 *   Color.Black -> Color.BLACK.
 * - Android `NavChrome` has 17 values; [PcNavChrome] has 15 —
 *   ORBITAL_HUD and COMPACT_DOCK are still unported (gap
 *   G348-1 carried): their wireframe arms (ORBITAL_HUD 10 / 3-op
 *   arm, COMPACT_DOCK 3 / 3-op arm) are unreachable from this
 *   model and gain branches when the packs land. The radius
 *   table below still records their values in the doc so the
 *   merge is mechanical.
 * - The CRT scanline OVERLAY rendering itself is NOT modelled
 *   here — only its visibility (PIP_BOY && enabled). The
 *   overlay composable rides with R5 (DesignPackShells + CRT
 *   riders, cycle 349 decision D348-18).
 * - The CRT toggle STATE (host.crtEffectsEnabled /
 *   setCrtEffectsEnabled on Android) gained its Windows home in
 *   mirror cycle 353 (AppConfig.crtEffectsEnabled, gap G350-4
 *   closed). The glass toggle follows the same pattern: this
 *   file takes glassEffectsEnabled as a parameter and AppConfig
 *   persists it (mirror cycle 370).
 * - FORWARD/BACK: untouched by this cycle — the picker only
 *   selects style (layout/palette/CRT); no key path, no
 *   dispatch path, no input state. W/S + arrows still move
 *   only the orbit camera; avatar forward/back stays
 *   joystick-only. The keyboard->avatar mount is still the open
 *   product decision from cycle 346, NOT made here.
 * - STALE-STICK: the featured-combo tap is a NEW style-change
 *   call site — one tap changes layout AND palette together.
 *   The cycle-346 rule (every style application resets the
 *   joystick/pad to NEUTRAL first) covers it, but the bridge
 *   shell does not yet invoke PcMovementPad.resetState() on any
 *   appearance apply (the reset lives only in the joystick
 *   panel's pointer-release paths) — gap G350-5, for the Swing
 *   application follow-up. The CRT toggle is not a movement
 *   style change and needs no reset. This model holds no
 *   movement state, so it cannot go stale itself.
 * - V-910.1 HELD: the LCARS chat-bar input shape (20/10/20/10)
 *   and feed shape (16/8/8/8) are untouched by this cycle —
 *   the wireframe frame radius for LCARS (8) is a DIFFERENT
 *   table (the wireframe frame, not the chat bar) and must not
 *   be confused with either chat-bar shape. Pinned by a check.
 *
 * This file is the pure half only (no Swing, no AppConfig, no
 * other bridge file) so it compiles standalone. Shell code is
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Colour roles a wireframe element can carry (resolved by [wireframeColors]). */
enum class PcWireframeRole {
    /** The frame fill: background, or pure black for LCARS. */
    FRAME_BG,
    /** The pack accent: primary when selected, secondary when not. */
    ACCENT,
    /** The quiet chrome: outlineVariant. */
    MUTED,
    /** The viewport fill: surfaceVariant (bridge: surf2). */
    SURFACE,
    /** The LCARS lower elbow: tertiary (bridge: sec2). */
    TERTIARY,
    /** Error accent (Mac Aqua red traffic light). */
    ERROR,
    /** Dark scrim fill (Winamp EQ spectrum deck background). */
    SCRIM,
}

/** One draw operation in a layout-pack wireframe preview. */
sealed interface PcWireframeOp {
    val role: PcWireframeRole
    /** Alpha multiplier (1 = opaque; 0.25 / 0.45 / 0.5 on the a60b1d1c arms). */
    val alpha: Float
}

/** A filled rectangle (Android drawRect). */
data class PcWireframeRect(
    override val role: PcWireframeRole,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    override val alpha: Float = 1f,
) : PcWireframeOp

/** A filled rounded rectangle (Android drawRoundRect). */
data class PcWireframeRoundRect(
    override val role: PcWireframeRole,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val cornerRadius: Float,
    override val alpha: Float = 1f,
) : PcWireframeOp

/** A stroked line (Android drawLine). */
data class PcWireframeLine(
    override val role: PcWireframeRole,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val strokeWidth: Float,
    override val alpha: Float = 1f,
) : PcWireframeOp

/** A filled circle (Android drawCircle: Frutiger Aero orb, PSP XMB icons, Mac Aqua traffic lights). */
data class PcWireframeCircle(
    override val role: PcWireframeRole,
    val cx: Float,
    val cy: Float,
    val radius: Float,
    override val alpha: Float = 1f,
) : PcWireframeOp

/** A stroked polyline (Android drawPath: PSP XMB silk wave ribbon). */
data class PcWireframePolyline(
    override val role: PcWireframeRole,
    val points: List<Pair<Float, Float>>,
    val strokeWidth: Float,
    override val alpha: Float = 1f,
) : PcWireframeOp

/** The resolved wireframe colours for one chrome + selection state. */
data class PcWireframeColors(
    val frameBg: Color,
    val accent: Color,
    val muted: Color,
    val surface: Color,
    val tertiary: Color,
    val error: Color = Color(0xBA, 0x1A, 0x1A),
    val scrim: Color = Color.BLACK,
)

/** The resolved live-preview card (Android LiveDesignPreviewCard). */
data class PcLiveDesignPreviewCard(
    /** formatTitle("[ name · palette ]" or "name · palette", layout). */
    val title: String,
    /** The pack subtitle. */
    val subtitle: String,
    /** The family badge text (palette.family().label). */
    val familyBadgeText: String,
    /** The family badge style (accent = secondary). */
    val familyBadge: PcAccentBadgeStyle,
    /** "CRT ON" / "CRT OFF" for PIP_BOY, "Daylight" / "Dark" otherwise. */
    val statusBadgeText: String,
    /** The status badge style (accent ok / ink2 / info). */
    val statusBadge: PcAccentBadgeStyle,
    /** "GLASS ON" / "GLASS OFF" for glass-capable non-PipBoy packs, null otherwise (853f4c00). */
    val glassBadgeText: String?,
    /** The glass badge style (accent info when on, onSurfaceVariant when off), null otherwise. */
    val glassBadge: PcAccentBadgeStyle?,
    /** Border: width = max(pack borderWidth, 1), primary@0.65. */
    val border: PcChromeBorder,
    /** Card bg: surfaceContainer (bridge surf). */
    val background: Color,
    /** Card corner: shapes.medium = the pack's cornerMedium. */
    val cornerRadiusDp: Int,
    /** The wireframe inside the card is always 72x48, selected. */
    val wireframeWidthPx: Int,
    /** The wireframe inside the card is always 72x48, selected. */
    val wireframeHeightPx: Int,
    /** The CRT scanline overlay shows iff PIP_BOY && crtEffectsEnabled. */
    val crtOverlayVisible: Boolean,
    /** True when the active pack is PIP_BOY. */
    val isPipBoy: Boolean,
)

/** One curated layout × palette pairing (Android FeaturedDesignCombo). */
data class PcFeaturedDesignCombo(
    val id: String,
    val label: String,
    val layoutKey: String,
    val paletteKey: String,
)

/** The resolved chip for one featured combo (Android FeaturedDesignCombosStrip). */
data class PcFeaturedComboChip(
    val combo: PcFeaturedDesignCombo,
    /** True when the combo's layout AND palette keys both match the current selection. */
    val selected: Boolean,
    /** Chip shape = buttonShape(current layout). */
    val shape: PcCornerRadii,
    /** Selected: primaryContainer@0.65 (bridge priC); else surfaceContainerLow (bridge surf). */
    val background: Color,
    /** Selected: 1.5dp primary; else 1dp outlineVariant. */
    val border: PcChromeBorder,
    /** formatTitle(combo.label, current layout). */
    val label: String,
    /** Bold when selected, medium otherwise (bridge: bold vs plain). */
    val labelBold: Boolean,
    /** Selected: onPrimaryContainer (bridge onPriC); else onSurface (bridge ink). */
    val labelColor: Color,
    /** The three 10dp swatches: bg / pri / sec of the combo palette. */
    val swatches: List<Color>,
    /** False when the combo's palette key is not in PcPalettes.ALL — always true since cycle 355 landed all six combo palettes (G350-1 closed) and cycle 370 landed the five classic-app keys. */
    val paletteResolved: Boolean,
    /** The resolved combo palette (byKey fallback when unresolved). */
    val palette: PcPaletteDef,
    /** The resolved combo layout (always resolves — all eleven layout keys exist). */
    val layout: PcLayoutPack,
)

/** The CRT switch row inside the layout-pack section. */
data class PcCrtSwitchRow(
    val title: String,
    val summary: String,
    val testTag: String,
    /** surfaceContainerLow (bridge surf). */
    val surface: Color,
    /** 1dp primary@0.55. */
    val border: PcChromeBorder,
    /** The current CRT state. */
    val checked: Boolean,
)

/** The glass switch row (Android AppearanceLayoutPackSection glass row, 853f4c00). */
data class PcGlassSwitchRow(
    val title: String,
    val summary: String,
    val testTag: String,
    /** surfaceContainerLow (bridge surf). */
    val surface: Color,
    /** 1dp primary@0.55. */
    val border: PcChromeBorder,
    /** The current glass state. */
    val checked: Boolean,
)

/** The layout-pack section header + CRT switch + glass switch (Android AppearanceLayoutPackSection). */
data class PcAppearanceLayoutPackSection(
    /** "Layout Pack (N)" — N = PcLayoutPacks.ALL.size. */
    val title: String,
    /** "Structural geometry, framing, typography and navigation chrome — pairs independently with any of the M colour presets." */
    val subtitle: String,
    /** True only for PIP_BOY (the switch itself also needs a toggle callback on the shell side). */
    val crtSwitchVisible: Boolean,
    /** The switch row when visible, null otherwise. */
    val crtSwitch: PcCrtSwitchRow?,
    /** True only for glass-capable packs (the switch itself also needs a toggle callback on the shell side). */
    val glassSwitchVisible: Boolean,
    /** The glass switch row when visible, null otherwise. */
    val glassSwitch: PcGlassSwitchRow?,
)

/** The sections of the appearance settings, in render order. */
enum class PcAppearanceSettingsItem {
    /** The new live preview card (R2). */
    LIVE_DESIGN_PREVIEW,
    /** The new featured-combos strip (R2). */
    FEATURED_DESIGN_COMBOS,
    /** The layout-pack section (pre-existing; R2 adds the count + CRT switch). */
    LAYOUT_PACKS,
    /** The colour-preset groups (pre-existing, cycle 115). */
    COLOUR_PACKS,
}

object PcAppearancePicker {

    /** The live card's wireframe size (Android: 72.dp x 48.dp). */
    const val LIVE_PREVIEW_WIREFRAME_WIDTH_PX = 72
    /** The live card's wireframe size (Android: 72.dp x 48.dp). */
    const val LIVE_PREVIEW_WIREFRAME_HEIGHT_PX = 48

    /** The tile's wireframe size (Android LayoutPackTile: 48.dp x 32.dp). */
    const val TILE_WIREFRAME_WIDTH_PX = 48
    /** The tile's wireframe size (Android LayoutPackTile: 48.dp x 32.dp). */
    const val TILE_WIREFRAME_HEIGHT_PX = 32

    /** Android SettingsThemeStyle.formatTitle: the pack's case rule, per layout. */
    fun formatTitle(raw: String, layout: PcLayoutPack): String =
        if (layout.uppercaseHeaders) raw.uppercase() else raw

    // ---- wireframe preview ----

    /**
     * The frame corner radius (Android LayoutWireframePreview `r`).
     * BOTTOM_DOCK 6; ORBITAL_HUD + LIQUID_GLASS 10 (ORBITAL_HUD
     * has no Windows pack — G348-1); M3_EXPRESSIVE 9; LCARS 8;
     * COMPACT_DOCK + STARGATE_COMMAND 3 (COMPACT_DOCK has no
     * Windows pack — G348-1); TOP_PIVOT + BOTTOM_EDITORIAL 0;
     * everything else 2.
     */
    fun wireframeFrameRadius(chrome: PcNavChrome): Float = when (chrome) {
        PcNavChrome.BOTTOM_DOCK, PcNavChrome.SKEUOMORPH -> 6f
        PcNavChrome.ORBITAL_HUD, PcNavChrome.LIQUID_GLASS -> 10f
        PcNavChrome.M3_EXPRESSIVE -> 9f
        PcNavChrome.LCARS_SPLIT_FRAME -> 8f
        PcNavChrome.COMPACT_DOCK, PcNavChrome.STARGATE_COMMAND -> 3f
        PcNavChrome.TOP_PIVOT,
        PcNavChrome.BOTTOM_EDITORIAL,
        PcNavChrome.SWISS_GRID,
        PcNavChrome.BRUTALIST,
        PcNavChrome.CYBERPUNK,
        -> 0f
        else -> 2f
    }

    /**
     * The resolved wireframe colours. Accent is primary when the
     * preview is selected, secondary when not; frameBg is pure
     * black for LCARS, background otherwise; surface is
     * surfaceVariant (bridge surf2); tertiary is the LCARS elbow
     * token (bridge sec2); error is err; scrim is pure black.
     */
    fun wireframeColors(chrome: PcNavChrome, selected: Boolean, colors: PcThemeColors): PcWireframeColors =
        PcWireframeColors(
            frameBg = if (chrome == PcNavChrome.LCARS_SPLIT_FRAME) Color.BLACK else colors.bg,
            accent = if (selected) colors.pri else colors.sec,
            muted = colors.outv,
            surface = colors.surf2,
            tertiary = colors.sec2,
            error = colors.err,
            scrim = Color.BLACK,
        )

    /** The concrete colour of one wireframe op under [palette]. */
    fun opColor(op: PcWireframeOp, palette: PcWireframeColors): Color {
        val base = when (op.role) {
            PcWireframeRole.FRAME_BG -> palette.frameBg
            PcWireframeRole.ACCENT -> palette.accent
            PcWireframeRole.MUTED -> palette.muted
            PcWireframeRole.SURFACE -> palette.surface
            PcWireframeRole.TERTIARY -> palette.tertiary
            PcWireframeRole.ERROR -> palette.error
            PcWireframeRole.SCRIM -> palette.scrim
        }
        return if (op.alpha >= 1f) base else PcNavChromeGeometry.withAlpha(base, op.alpha)
    }

    /**
     * The wireframe draw operations for one chrome at the given
     * canvas size — the frame fill first, then the chrome's arm.
     * Every coordinate is the Android Canvas arithmetic evaluated
     * at (w, h), verbatim from the d7557524 blob; the eight
     * pre-existing arms are unchanged from the parent blob.
     */
    fun wireframeElements(chrome: PcNavChrome, w: Float, h: Float): List<PcWireframeOp> {
        val ops = mutableListOf<PcWireframeOp>()
        ops += PcWireframeRoundRect(PcWireframeRole.FRAME_BG, 0f, 0f, w, h, wireframeFrameRadius(chrome))
        when (chrome) {
            PcNavChrome.BOTTOM_DOCK -> {
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 3f, w - 6f, h - 13f, 4f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 6f, h - 8f, w - 12f, 5f, 4f)
            }
            PcNavChrome.BOTTOM_TERMINAL -> {
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, 2f, w - 4f, 5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 9f, w - 4f, h - 18f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, h - 7f, w - 4f, 5f)
            }
            PcNavChrome.LCARS_SPLIT_FRAME -> {
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 2f, 2f, w - 4f, 6f, 4f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 2f, 2f, 11f, h * 0.48f, 4f)
                ops += PcWireframeRoundRect(PcWireframeRole.TERTIARY, 2f, h * 0.56f, 11f, h * 0.40f, 4f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 16f, 11f, w - 18f, h - 13f)
            }
            PcNavChrome.TOP_PIVOT -> {
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 3f, w * 0.45f, 4f)
                ops += PcWireframeRect(PcWireframeRole.MUTED, w * 0.52f, 3f, w * 0.35f, 4f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 9f, w * 0.35f, 2f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 13f, w - 4f, h - 15f)
            }
            PcNavChrome.LEFT_RAIL -> {
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 2f, 10f, h - 4f)
                ops += PcWireframeLine(PcWireframeRole.MUTED, 14f, 2f, 14f, h - 2f, 1.5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 16f, 2f, w - 18f, h - 4f)
            }
            PcNavChrome.BOTTOM_EDITORIAL -> {
                ops += PcWireframeLine(PcWireframeRole.ACCENT, 3f, 7f, w - 3f, 7f, 1.5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 3f, 10f, w - 6f, h - 18f)
                ops += PcWireframeLine(PcWireframeRole.ACCENT, 3f, h - 6f, w - 3f, h - 6f, 2f)
            }
            PcNavChrome.PIP_BOY -> {
                // Notched top CRT tab bar + phosphor scanline screen
                // + segmented bottom telemetry footer.
                ops += PcWireframeLine(PcWireframeRole.ACCENT, 2f, 7f, w - 2f, 7f, 1.5f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 4f, 3f, w * 0.28f, 4f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 9f, w - 4f, h - 16f)
                ops += PcWireframeLine(PcWireframeRole.ACCENT, 3f, h * 0.42f, w - 3f, h * 0.42f, 1f, 0.25f)
                ops += PcWireframeLine(PcWireframeRole.ACCENT, 3f, h * 0.58f, w - 3f, h * 0.58f, 1f, 0.25f)
                val segW = (w - 8f) / 3f
                for (i in 0..2) {
                    val role = if (i == 0) PcWireframeRole.ACCENT else PcWireframeRole.MUTED
                    ops += PcWireframeRect(role, 2f + i * (segW + 2f), h - 5f, segW, 3f)
                }
            }
            PcNavChrome.STARGATE_COMMAND -> {
                // 7-chevron strip at top + angular viewport +
                // tactical bottom dock.
                val segW = (w - 10f) / 7f
                for (i in 0..6) {
                    val role = if (i == 2) PcWireframeRole.ACCENT else PcWireframeRole.MUTED
                    ops += PcWireframeRect(role, 2f + i * (segW + 1f), 2f, segW, 3f)
                }
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 7f, w - 4f, h - 14f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, h - 5f, w - 4f, 3f)
            }
            PcNavChrome.LIQUID_GLASS -> {
                // Floating translucent capsule canopy + floating
                // capsule dock island.
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 5f, 2f, w - 10f, 5f, 6f, 0.45f)
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 9f, w - 6f, h - 17f, 6f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 6f, h - 7f, w - 12f, 5f, 8f)
            }
            PcNavChrome.M3_EXPRESSIVE -> {
                // Sculpted rounded viewport + bold oversized pill
                // indicator inside the bottom NavigationBar.
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 2f, 3f, w - 4f, h - 11f, 6f)
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, h - 7f, w - 4f, 5f, 0.5f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, w * 0.16f, h - 6f, w * 0.28f, 3.5f, 4f)
            }
            PcNavChrome.ORBITAL_HUD -> {
                ops += PcWireframeRoundRect(PcWireframeRole.MUTED, 8f, 2f, w - 16f, 3f, 3f)
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 7f, w - 6f, h - 15f, 6f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 9f, h - 6f, w - 18f, 4f, 4f)
            }
            PcNavChrome.COMPACT_DOCK -> {
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, 2f, w - 4f, 3f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 6f, w - 4f, h - 12f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 4f, h - 5f, w - 8f, 3f, 2f)
            }
            PcNavChrome.WINAMP_CLASSIC -> {
                // Beveled dark player deck + glowing LED EQ spectrum + bottom transport keys.
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, 2f, w - 4f, 4f)
                ops += PcWireframeRect(PcWireframeRole.SCRIM, 3f, 7f, w - 6f, h - 15f)
                val barW = (w - 14f) / 6f
                val heights = floatArrayOf(0.55f, 0.85f, 0.65f, 0.95f, 0.50f, 0.72f)
                for (i in 0..5) {
                    val bh = (h - 19f) * heights[i]
                    ops += PcWireframeRect(PcWireframeRole.ACCENT, 5f + i * (barW + 1f), h - 9f - bh, barW, bh)
                }
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, h - 6f, w - 4f, 4f)
            }
            PcNavChrome.WIN95_CLASSIC -> {
                // Classic titlebar + beveled 3D window + bottom Start taskbar.
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 2f, w - 4f, 5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 8f, w - 4f, h - 15f)
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, h - 6f, w - 4f, 5f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 3f, h - 5f, w * 0.26f, 3f)
            }
            PcNavChrome.FRUTIGER_AERO -> {
                // Wet-glass Aurora reflection band + glossy orb bottom taskbar.
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 2f, 2f, w - 4f, 6f, 6f, 0.55f)
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 9f, w - 6f, h - 16f, 5f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 2f, h - 6f, w - 4f, 5f, 4f, 0.45f)
                ops += PcWireframeCircle(PcWireframeRole.ACCENT, 8f, h - 3.5f, 3.2f)
            }
            PcNavChrome.PSP_XMB -> {
                // Flowing sine ribbon backdrop (cubic bezier sampled to 9 points) + horizontal floating icon cross-bar.
                val x0 = 2f; val y0 = h * 0.65f
                val cx1 = w * 0.35f; val cy1 = h * 0.35f
                val cx2 = w * 0.65f; val cy2 = h * 0.85f
                val x3 = w - 2f; val y3 = h * 0.50f
                val pts = (0..8).map { step ->
                    val t = step / 8f
                    val mt = 1f - t
                    val px = mt * mt * mt * x0 + 3f * mt * mt * t * cx1 + 3f * mt * t * t * cx2 + t * t * t * x3
                    val py = mt * mt * mt * y0 + 3f * mt * mt * t * cy1 + 3f * mt * t * t * cy2 + t * t * t * y3
                    px to py
                }
                ops += PcWireframePolyline(PcWireframeRole.ACCENT, pts, 2f, 0.65f)
                for (i in 0..4) {
                    ops += PcWireframeCircle(
                        role = if (i == 2) PcWireframeRole.ACCENT else PcWireframeRole.MUTED,
                        cx = 7f + i * ((w - 14f) / 4f),
                        cy = 9f,
                        radius = if (i == 2) 3.2f else 2f,
                    )
                }
            }
            PcNavChrome.MAC_AQUA -> {
                // Brushed pinstripe header with 3 traffic lights + floating bottom Aqua dock.
                ops += PcWireframeRoundRect(PcWireframeRole.MUTED, 2f, 2f, w - 4f, 6f, 4f, 0.7f)
                ops += PcWireframeCircle(PcWireframeRole.ERROR, 6f, 5f, 1.6f)
                ops += PcWireframeCircle(PcWireframeRole.TERTIARY, 10.5f, 5f, 1.6f)
                ops += PcWireframeCircle(PcWireframeRole.ACCENT, 15f, 5f, 1.6f)
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 10f, w - 6f, h - 17f, 4f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 7f, h - 6f, w - 14f, 4.5f, 4f, 0.7f)
            }
            PcNavChrome.SWISS_GRID -> {
                // International Typographic Style strict left column + crisp hairline grid rules.
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 2f, 11f, h - 4f)
                ops += PcWireframeLine(PcWireframeRole.MUTED, 15f, 2f, 15f, h - 2f, 1f)
                ops += PcWireframeLine(PcWireframeRole.MUTED, 15f, 10f, w - 2f, 10f, 1f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 17f, 12f, w - 19f, h - 14f)
            }
            PcNavChrome.BRUTALIST -> {
                // Raw sharp-edged blocks, heavy 1.5dp divider rule, exposed bottom command bar.
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 2f, w - 4f, 6f)
                ops += PcWireframeLine(PcWireframeRole.MUTED, 2f, 9.5f, w - 2f, 9.5f, 1.5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 2f, 11f, w - 4f, h - 19f)
                ops += PcWireframeRect(PcWireframeRole.MUTED, 2f, h - 6.5f, w - 4f, 4.5f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 3f, h - 5.5f, w * 0.32f, 2.5f)
            }
            PcNavChrome.SKEUOMORPH -> {
                // Tactile soft-rounded top chrome, recessed viewport, and filled segmented dock.
                ops += PcWireframeRoundRect(PcWireframeRole.MUTED, 2f, 2f, w - 4f, 6f, 4f, 0.8f)
                ops += PcWireframeRoundRect(PcWireframeRole.SURFACE, 3f, 10f, w - 6f, h - 18f, 5f)
                ops += PcWireframeRoundRect(PcWireframeRole.MUTED, 4f, h - 7f, w - 8f, 5f, 4f, 0.7f)
                ops += PcWireframeRoundRect(PcWireframeRole.ACCENT, 5f, h - 6f, (w - 10f) * 0.42f, 3f, 3f)
            }
            PcNavChrome.CYBERPUNK -> {
                // Left HUD telemetry rail + diagonal chamfer accent + sharp wireframe viewport + status bar.
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 2f, 2f, 9f, h - 4f)
                ops += PcWireframeLine(PcWireframeRole.TERTIARY, 13f, 2f, w - 2f, 2f, 1.5f)
                ops += PcWireframeRect(PcWireframeRole.SURFACE, 13f, 5f, w - 15f, h - 12f)
                ops += PcWireframeRect(PcWireframeRole.MUTED, 13f, h - 5.5f, w - 15f, 3.5f, 0.75f)
                ops += PcWireframeRect(PcWireframeRole.ACCENT, 14f, h - 5f, (w - 17f) * 0.38f, 2.5f)
            }
        }
        return ops
    }

    // ---- live design preview card ----

    /**
     * The live preview card for the active pack × palette.
     * Title is formatTitle("[ name · palette ]" for PIP_BOY,
     * "name · palette" otherwise); the family badge takes the
     * secondary accent; the status badge is "CRT ON"/"CRT OFF"
     * (accent ok when on, onSurfaceVariant when off) for PIP_BOY
     * and "Daylight"/"Dark" (accent info) otherwise; the glass
     * badge is "GLASS ON"/"GLASS OFF" (accent info when on,
     * onSurfaceVariant when off) for glass-capable non-PipBoy
     * packs, null otherwise; the border is the pack borderWidth
     * coerced to >= 1 in primary@0.65; the bg is surfaceContainer
     * and the corner is shapes.medium (the pack's cornerMedium).
     */
    fun liveDesignPreviewCard(
        layout: PcLayoutPack,
        palette: PcPaletteDef,
        colors: PcThemeColors,
        crtEffectsEnabled: Boolean,
        glassEffectsEnabled: Boolean = true,
    ): PcLiveDesignPreviewCard {
        val isPipBoy = layout.navChrome == PcNavChrome.PIP_BOY
        val rawTitle = if (isPipBoy) "[ ${layout.name} · ${palette.name} ]"
        else "${layout.name} · ${palette.name}"
        val statusText: String
        val statusAccent: Color
        if (isPipBoy) {
            statusText = if (crtEffectsEnabled) "CRT ON" else "CRT OFF"
            statusAccent = if (crtEffectsEnabled) colors.ok else colors.ink2
        } else {
            statusText = if (palette.light) "Daylight" else "Dark"
            statusAccent = colors.info
        }
        val glassCapable = layout.navChrome.supportsGlassEffects() && !isPipBoy
        val glassBadgeText = if (!glassCapable) null
        else if (glassEffectsEnabled) "GLASS ON" else "GLASS OFF"
        val glassBadge = if (!glassCapable) null
        else PcSettingsThemeStyle.accentBadgeStyle(
            if (glassEffectsEnabled) colors.info else colors.ink2, colors, layout,
        )
        return PcLiveDesignPreviewCard(
            title = formatTitle(rawTitle, layout),
            subtitle = layout.subtitle,
            familyBadgeText = palette.family().label,
            familyBadge = PcSettingsThemeStyle.accentBadgeStyle(colors.sec, colors, layout),
            statusBadgeText = statusText,
            statusBadge = PcSettingsThemeStyle.accentBadgeStyle(statusAccent, colors, layout),
            glassBadgeText = glassBadgeText,
            glassBadge = glassBadge,
            border = PcChromeBorder(
                max(layout.borderWidth, 1f),
                PcNavChromeGeometry.withAlpha(colors.pri, 0.65f),
                "primary@0.65",
            ),
            background = colors.surf,
            cornerRadiusDp = layout.cornerMedium,
            wireframeWidthPx = LIVE_PREVIEW_WIREFRAME_WIDTH_PX,
            wireframeHeightPx = LIVE_PREVIEW_WIREFRAME_HEIGHT_PX,
            crtOverlayVisible = isPipBoy && crtEffectsEnabled,
            isPipBoy = isPipBoy,
        )
    }

    // ---- featured design combos ----

    /**
     * The curated combos (Android LayoutPacks.FEATURED_COMBOS —
     * order is the Android list order at fe51689d, minus
     * metro_zune_hd, whose `metro_zune` palette is not in this
     * tree). The 6 a60b1d1c combos were reordered by 853f4c00
     * (liquid_glass_light moved first); the 5 classic-app combos
     * sit between mojave_amber and stargate_atlantis, as on
     * Android. All eleven palette keys exist in the local
     * PcPalettes list (the 6 a60b1d1c keys since mirror cycle
     * 355, G350-1 closed; the 5 cycle-370 keys landed this
     * cycle), so every chip resolves.
     */
    val FEATURED_COMBOS: List<PcFeaturedDesignCombo> = listOf(
        PcFeaturedDesignCombo("cyberpunk_vaporwave", "Cyberpunk", "cyberpunk", "vaporwave"),
        PcFeaturedDesignCombo("liquid_glass_light", "Liquid Glass", "liquid_glass", "liquid_glass"),
        PcFeaturedDesignCombo("pipboy_3000", "Pip-Boy 3000", "pipboy", "pipboy_green"),
        PcFeaturedDesignCombo("mojave_amber", "Mojave Amber", "pipboy", "pipboy_amber"),
        PcFeaturedDesignCombo("metro_zune_hd", "Zune Metro", "metro", "metro_zune"),
        PcFeaturedDesignCombo("winamp_classic_combo", "Winamp 2.x", "winamp", "winamp_classic"),
        PcFeaturedDesignCombo("win95_desktop", "Windows 95", "win95", "win95_classic"),
        PcFeaturedDesignCombo("frutiger_aero_glass", "Frutiger Aero", "frutiger_aero", "aero_aurora"),
        PcFeaturedDesignCombo("psp_xmb_wave", "PSP XMB", "psp_xmb", "xmb_wave"),
        PcFeaturedDesignCombo("mac_aqua_gel", "Mac OS Aqua", "mac_aqua", "aqua_pinstripe"),
        PcFeaturedDesignCombo("stargate_atlantis", "Stargate Atlantis", "stargate", "stargate_atlantis"),
        PcFeaturedDesignCombo("m3_expressive_dark", "M3 Expressive", "m3_expressive", "material_design_dark"),
        PcFeaturedDesignCombo("lcars_tng", "LCARS TNG", "lcars", "lcars_tng"),
    )

    fun featuredComboById(id: String): PcFeaturedDesignCombo? =
        FEATURED_COMBOS.firstOrNull { it.id == id }

    /**
     * The resolved chip for one combo. Selected iff the combo's
     * layout AND palette keys both match the current selection.
     * The chip shape and label case come from the CURRENT layout
     * (Android: buttonShape(LocalLinkpointLayout.current)),
     * not the combo's layout. Swatches are the combo palette's
     * bg / pri / sec tokens. Applying a combo changes layout +
     * palette in one tap — the shell must reset the joystick/pad
     * to NEUTRAL first (gap G350-5, cycle-346 rule).
     */
    fun featuredComboChip(
        combo: PcFeaturedDesignCombo,
        currentLayoutKey: String,
        currentPaletteKey: String,
        currentLayout: PcLayoutPack,
        colors: PcThemeColors,
    ): PcFeaturedComboChip {
        val selected = combo.layoutKey == currentLayoutKey && combo.paletteKey == currentPaletteKey
        val palette = PcPalettes.byKey(combo.paletteKey)
        val resolved = PcPalettes.ALL.any { it.key == combo.paletteKey }
        val background = if (selected) PcNavChromeGeometry.withAlpha(colors.priC, 0.65f)
        else PcNavChromeGeometry.surfaceContainerLow(colors)
        val border = if (selected) PcChromeBorder(1.5f, colors.pri, "primary")
        else PcChromeBorder(1f, colors.outv, "outlineVariant")
        return PcFeaturedComboChip(
            combo = combo,
            selected = selected,
            shape = PcSettingsThemeStyle.buttonShape(currentLayout),
            background = background,
            border = border,
            label = formatTitle(combo.label, currentLayout),
            labelBold = selected,
            labelColor = if (selected) colors.onPriC else colors.ink,
            swatches = palette.threeSwatches(),
            paletteResolved = resolved,
            palette = palette,
            layout = PcLayoutPacks.byKey(combo.layoutKey),
        )
    }

    // ---- layout-pack section ----

    /**
     * The layout-pack section header + CRT switch + glass switch.
     * The title carries the pack count and the subtitle the
     * colour-preset count, both computed from the live lists
     * (15 / 43 on this tree; 17 / 56 on Android — ORBITAL +
     * COMPACT and 13 Android palettes are not in this tree yet:
     * 6 D220 packs plus the 7 remote-only keys). The CRT switch
     * row is visible only for PIP_BOY (the shell additionally
     * needs a non-null toggle callback, as on Android); the
     * glass switch row is visible only for glass-capable packs
     * (same callback rule).
     */
    fun appearanceLayoutPackSection(
        layout: PcLayoutPack,
        colors: PcThemeColors,
        crtEffectsEnabled: Boolean,
        glassEffectsEnabled: Boolean = true,
    ): PcAppearanceLayoutPackSection {
        val isPipBoy = layout.navChrome == PcNavChrome.PIP_BOY
        val switch = if (!isPipBoy) null else PcCrtSwitchRow(
            title = pcStr("pc.ui.crt_scanlines_phosphor_vignette"),
            summary = "Subtle retro CRT texture over Pip-Boy chrome",
            testTag = "appearance_crt_scanlines_switch",
            surface = PcNavChromeGeometry.surfaceContainerLow(colors),
            border = PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(colors.pri, 0.55f), "primary@0.55"),
            checked = crtEffectsEnabled,
        )
        val glassCapable = layout.navChrome.supportsGlassEffects()
        val glassSwitch = if (!glassCapable) null else PcGlassSwitchRow(
            title = pcStr("pc.ui.refractive_glass_specular_blur"),
            summary = "Translucent glass chrome on glass-capable packs — WinUI treatment, never an AGSL shader",
            testTag = "appearance_glass_effects_switch",
            surface = PcNavChromeGeometry.surfaceContainerLow(colors),
            border = PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(colors.pri, 0.55f), "primary@0.55"),
            checked = glassEffectsEnabled,
        )
        return PcAppearanceLayoutPackSection(
            title = pcFmt("pc.tpl.layout_pack_count", PcLayoutPacks.ALL.size),
            subtitle = "Structural geometry, framing, typography and navigation chrome — " +
                "pairs independently with any of the ${PcPalettes.ALL.size} colour presets.",
            crtSwitchVisible = isPipBoy,
            crtSwitch = switch,
            glassSwitchVisible = glassCapable,
            glassSwitch = glassSwitch,
        )
    }

    /**
     * The appearance-settings sections in render order (both
     * Android variants put the R2 additions first: the panel
     * column opens with the card + strip + divider, the LazyList
     * opens with the "live_design_preview" item).
     */
    fun appearanceSettingsItemOrder(): List<PcAppearanceSettingsItem> = listOf(
        PcAppearanceSettingsItem.LIVE_DESIGN_PREVIEW,
        PcAppearanceSettingsItem.FEATURED_DESIGN_COMBOS,
        PcAppearanceSettingsItem.LAYOUT_PACKS,
        PcAppearanceSettingsItem.COLOUR_PACKS,
    )
}
