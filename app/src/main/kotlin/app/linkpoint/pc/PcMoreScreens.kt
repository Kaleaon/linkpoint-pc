package app.linkpoint.pc

import java.awt.Color
import kotlin.math.max

/**
 * More hub — the R4 piece of Android a60b1d1c
 * ("feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106; remote Linkpoint-Android head d7557524), mirror
 * cycle 352.
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (verified this cycle via local git: blob SHAs
 * recomputed with git rev-parse — MoreScreens.kt 4af3a131
 * (1,293 lines) vs parent 74613d7b (896 lines); the diff is
 * +431/-34 exactly, 7 hunks):
 * 1. New [PcMoreSection] enum (AVATAR_CREATION / WORLD_SOCIAL /
 *    VIEWER_SYSTEM) + the [PcMoreScreen] enum rework: 17 entries
 *    (same set as the parent, reordered) gain shortTitle,
 *    subtitle, icon and section fields, and 4 become quick tiles
 *    (INVENTORY / OUTFITS / GROUPS / GRID_SEARCH); the other 13
 *    sort into the 3 sections; DEVELOPER_SETTINGS keeps
 *    section = null, i.e. hidden from the hub (gap G352-2).
 * 2. The More hub rewrite: the flat ListItem list becomes a
 *    profile card (44dp avatar box, presence dot, bracketed
 *    PIP_BOY resident title) + a 2-column quick-tiles grid
 *    (minHeight 68dp) + the 3 sectioned lists (56dp rows,
 *    dividers padded 48dp from the start), all carrying the
 *    4-pack shape / surface / border branches below.
 * 3. SettingsScreen wires the CRT toggle into the appearance
 *    panel: `crtEffectsEnabled` + `onToggleCrtEffects =
 *    host::setCrtEffectsEnabled` (see [PcMoreSettingsCrt]).
 *
 * CONSUMES R1 (cycle 349) only: hub spacing is
 * SettingsThemeStyle.listSpacing and quick-tile titles go
 * through SettingsThemeStyle.formatTitle. R2 (AppearancePicker)
 * and R3 (PeopleScreens / RadarScreen) are NOT referenced by
 * this diff — verified by grep, never assumed.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The hub becomes data: enums + resolved style records
 *   (shapes as [PcCornerRadii], colours as resolved
 *   java.awt.Color + px). The WinUI 3 shell draws them; the
 *   bridge renders the same records with Swing via
 *   `PcMoreHubPanel.kt` (resolving gap G352-1). Geometry is
 *   evaluated from the [PcLayoutPack] tables, so the checks pin
 *   exact dp values for all 10 chromes.
 * - Colour-role mapping (Android Material ColorScheme ->
 *   PcThemeColors): background -> bg, surfaceContainer ->
 *   surf, surfaceContainerLow -> surf (G348-2 — the bridge has
 *   no low-container token), surfaceContainerHigh -> surf2
 *   (same collapse), primary -> pri, primaryContainer -> priC,
 *   onPrimaryContainer -> onPriC, secondary -> sec, tertiary
 *   -> sec2 (the same tertiary substitution
 *   PcPresetGroupStyle.accent uses), onSurface -> ink,
 *   onSurfaceVariant -> ink2, outlineVariant -> outv (gap
 *   G352-4 — the M3 card border reads Android `outlineVariant`,
 *   not `outline`; both collapse to outv here), error -> err.
 * - Android `NavChrome` has 17 values; [PcNavChrome] has 15 —
 *   ORBITAL_HUD and COMPACT_DOCK are still unported (gap
 *   G348-1 carried into this file: their shape/surface/border
 *   branches are the Android `else` fall-throughs, and the
 *   ORBITAL_HUD section-title marker is unreachable — gap
 *   G352-5; each function gains the two branches when the
 *   packs land).
 * - The CRT scanline OVERLAY rendering itself is NOT modelled
 *   here — only the SettingsScreen wiring contract (the panel
 *   now receives the live state + toggle action). The overlay
 *   composable rides with R5 (DesignPackShells + CRT riders,
 *   cycle 349 decision D348-18).
 * - The CRT toggle STATE (Android: host.crtEffectsEnabled /
 *   setCrtEffectsEnabled) has no Windows home yet: no AppConfig
 *   key, no PcTheme field (gap G350-4). This file takes
 *   crtEnabled as a parameter and pins [CRT_LOCAL_DEFAULT] =
 *   true — the local the Android code defaults to — so the
 *   model can land now and be fully wired in R5.
 * - FORWARD/BACK: untouched by this cycle — the diff's only
 *   movement-adjacent hit is the CONTROLS subtitle string
 *   ("Movement pad, camera & shortcuts"); no key path, no
 *   dispatch path and no input state exists in this leg. W/S +
 *   arrows still move only the orbit camera; avatar forward/back
 *   stays joystick-only. The keyboard->avatar mount is still
 *   the open product decision from cycle 346, NOT made here.
 *   Keyboard-first on Windows means every hub row is a
 *   focusable button (the shell's job); the model carries the
 *   testTags + min heights the shell needs for that.
 * - STALE-STICK: R4 adds NO layout/palette apply call site —
 *   the hub navigates, it does not restyle. The only new call
 *   site is the CRT toggle wiring (setCrtEffectsEnabled), which
 *   per the cycle-350 ruling needs no pad reset (a CRT toggle
 *   is not a layout/palette change). Gap G350-5 stands
 *   unchanged: no bridge call site invokes
 *   PcMovementPad.resetState() on any appearance apply today
 *   (verified by grep this cycle; Main.kt's appearance-apply
 *   path calls PcTheme.apply with no reset). When the shell
 *   applies a hub-driven style change it must reset the pad to
 *   NEUTRAL first, per the cycle-346 rule.
 * - PRESENCE: the profile card's dot reads the session
 *   presenceConfig on Android; live presence is BLOCKED ON BASE
 *   (no presenceConfig/setPresence — base gap, B346 family),
 *   so on Windows the dot reflects the local PcPresenceConfig
 *   only until base presence lands (gap G352-3).
 *
 * This file is the pure half only (no Swing, no AppConfig, no
 * other bridge file) so it compiles standalone. Shell code is
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** One of the three sections the More hub groups its rows into. */
enum class PcMoreSection(val title: String) {
    AVATAR_CREATION("Avatar & Creation"),
    WORLD_SOCIAL("World & Social"),
    VIEWER_SYSTEM("Viewer & System"),
}

/**
 * One More hub destination (Android MoreScreen, a60b1d1c).
 * [iconKey] is the Android Material icon name (Inventory2,
 * Checkroom, …); the WinUI 3 shell maps it to its own glyph.
 * [shortTitle] defaults to [label] and [subtitle] to "" on
 * Android — the defaults are spelled out here so the table is
 * complete without reading the diff.
 */
enum class PcMoreScreen(
    val label: String,
    val shortTitle: String,
    val subtitle: String,
    val iconKey: String,
    val section: PcMoreSection?,
    val panelId: String,
    val isQuickTile: Boolean = false,
) {
    INVENTORY(
        "Inventory", "Inventory", "Folders, wearables & items",
        "Inventory2", null, "inventory", true,
    ),
    OUTFITS(
        "Outfits, wear & shape", "Outfits", "Looks, attachments & shape",
        "Checkroom", null, "outfits", true,
    ),
    GROUPS(
        "Groups", "Groups", "Notices, roles & tags",
        "Groups", null, "groups", true,
    ),
    GRID_SEARCH(
        "Grid search", "Grid Search", "Places, land, events, groups, people & classifieds",
        "Search", null, "search", true,
    ),
    GESTURES(
        "Gestures", "Gestures", "Trigger animations, sounds & text",
        "RecordVoiceOver", PcMoreSection.AVATAR_CREATION, "gestures",
    ),
    ASSET_UPLOAD(
        "Upload local assets", "Upload local assets", "Import textures, sounds & animations",
        "CloudUpload", PcMoreSection.AVATAR_CREATION, "asset_upload",
    ),
    CONTROLS(
        "Controls & keybindings", "Controls & keybindings", "Movement pad, camera & shortcuts",
        "Gamepad", PcMoreSection.AVATAR_CREATION, "settings",
    ),
    AREA_SEARCH(
        "Area search", "Area search", "Find objects across the region",
        "Radar", PcMoreSection.WORLD_SOCIAL, "area_search",
    ),
    OBJECTS(
        "Nearby objects", "Nearby objects", "Inspect, touch, sit or edit prims",
        "ViewInAr", PcMoreSection.WORLD_SOCIAL, "objects",
    ),
    PARCEL(
        "Land & parcel admin", "Land & parcel admin", "Parcel info, media & access tools",
        "Landscape", PcMoreSection.WORLD_SOCIAL, "parcel",
    ),
    SOUND(
        "Sound, voice & media", "Sound, voice & media", "Audio mix, parcel stream & WebRTC",
        "VolumeUp", PcMoreSection.WORLD_SOCIAL, "voice",
    ),
    CONTACTS(
        "Contacts", "Contacts", "Saved resident notes & links",
        "Contacts", PcMoreSection.WORLD_SOCIAL, "friends",
    ),
    BLOCKED(
        "Blocked & muted", "Blocked & muted", "Manage muted residents & objects",
        "Block", PcMoreSection.WORLD_SOCIAL, "mute_list",
    ),
    CALENDAR(
        "Calendar event (.ics)", "Calendar event (.ics)", "Create & export in-world invites",
        "Event", PcMoreSection.WORLD_SOCIAL, "calendar",
    ),
    SETTINGS(
        "Settings & appearance", "Settings & appearance", "Themes, layout packs & graphics",
        "Settings", PcMoreSection.VIEWER_SYSTEM, "settings",
    ),
    DIAGNOSTICS(
        "Diagnostics & bug reports", "Diagnostics & bug reports", "Connection health, logs & reports",
        "BugReport", PcMoreSection.VIEWER_SYSTEM, "diagnostics",
    ),
    DEVELOPER_SETTINGS(
        "Developer settings", "Developer settings", "",
        "Build", null, "diagnostics",
    ),
    ;

    /** Android testTag: "more_item_<lowercase name>". */
    val testTag: String get() = "more_item_${name.lowercase()}"

    companion object {
        /** The four quick tiles, in hub order. */
        val QUICK_TILES: List<PcMoreScreen> = entries.filter { it.isQuickTile }

        /** The sectioned rows for one section, in hub order. */
        fun itemsFor(section: PcMoreSection): List<PcMoreScreen> =
            entries.filter { it.section == section }
    }
}

/** How the profile card's 44dp avatar box is clipped. */
enum class PcMoreAvatarClip {
    /** PIP_BOY + STARGATE_COMMAND: RoundedCornerShape(4.dp). */
    ROUNDED_4,
    /** Every other chrome: CircleShape. */
    CIRCLE,
}

/** A section title as ThemedSectionTitle renders it. */
data class PcMoreSectionTitle(
    /** The title text, uppercased iff the pack uppercases headers. */
    val text: String,
    /** The leading marker kind ("pill" / "bar" / "chevron-text" / "none"). */
    val markerKind: String,
    /** Marker width in px; 0 when there is no marker. */
    val markerWidthPx: Int,
    /** Marker height in px; 0 when there is no marker. */
    val markerHeightPx: Int,
    /** The marker text for the chevron-text kind (">"); null otherwise. */
    val markerText: String?,
    /** The resolved marker colour; null when there is no marker. */
    val markerColor: Color?,
    /** The resolved title text colour. */
    val textColor: Color,
)

/** The CRT toggle wiring R4 adds to the SettingsScreen appearance panel. */
data class PcMoreSettingsCrt(
    /** The switch row shows iff PIP_BOY && a toggle action was supplied. */
    val visible: Boolean,
    /** The switch state (Android: host.crtEffectsEnabled). */
    val checked: Boolean,
    /** "CRT scanlines & phosphor vignette". */
    val title: String,
    /** "Subtle retro CRT texture over Pip-Boy chrome". */
    val summary: String,
    /** Android testTag: "appearance_crt_scanlines_switch". */
    val testTag: String,
    /** 1dp primary@0.55 border (Android BorderStroke). */
    val border: PcChromeBorder,
    /** surfaceContainerLow, collapsing to surf (G348-2). */
    val surface: Color,
    /** shapes.small = the pack's cornerSmall. */
    val shape: PcCornerRadii,
)

object PcMoreScreens {

    /** The CRT local default: Android's LocalCrtEffectsEnabled (true) until R5 wires the AppConfig key (G350-4). */
    const val CRT_LOCAL_DEFAULT = true

    /** Android testTag for the quick-tiles grid. */
    const val QUICK_TILES_TEST_TAG = "more_quick_tiles"

    /** Android testTag for the profile card. */
    const val PROFILE_TEST_TAG = "more_item_my_profile"

    /** The profile card's supporting line (Android: "My profile · Bio, picks, classifieds & notes"). */
    const val PROFILE_SUBTITLE = "My profile · Bio, picks, classifieds & notes"

    /** Hub content padding (Android PaddingValues(horizontal = 12.dp, vertical = 12.dp)). */
    const val HUB_PADDING_DP = 12

    /** Hub spacing floor (Android: hubSpacing.coerceAtLeast(10.dp)). */
    const val HUB_MIN_SPACING_DP = 10

    /** Profile avatar box size (Android 44.dp). */
    const val PROFILE_AVATAR_SIZE_DP = 44

    /** Profile avatar icon size (Android 28.dp). */
    const val PROFILE_AVATAR_ICON_DP = 28

    /** Profile card horizontal padding (Android 14.dp). */
    const val PROFILE_PADDING_H_DP = 14

    /** Profile card vertical padding (Android 12.dp). */
    const val PROFILE_PADDING_V_DP = 12

    /** Profile card row spacing (Android 12.dp). */
    const val PROFILE_GAP_DP = 12

    /** Presence dot size (Android 8.dp). */
    const val PRESENCE_DOT_DP = 8

    /** Quick-tile minimum height (Android defaultMinSize(minHeight = 68.dp)). */
    const val TILE_MIN_HEIGHT_DP = 68

    /** Quick-tile icon box size (Android 36.dp). */
    const val TILE_ICON_BOX_DP = 36

    /** Quick-tile icon size (Android 20.dp). */
    const val TILE_ICON_DP = 20

    /** Quick-tile horizontal padding (Android 12.dp). */
    const val TILE_PADDING_H_DP = 12

    /** Quick-tile vertical padding (Android 10.dp). */
    const val TILE_PADDING_V_DP = 10

    /** Quick-tile content spacing (Android 10.dp). */
    const val TILE_GAP_DP = 10

    /** Quick-tiles grid row spacing (Android 8.dp). */
    const val TILE_ROW_GAP_DP = 8

    /** Section row minimum height (Android defaultMinSize(minHeight = 56.dp)). */
    const val SECTION_ROW_MIN_HEIGHT_DP = 56

    /** Section row icon size (Android 22.dp). */
    const val SECTION_ICON_DP = 22

    /** Section row chevron size (Android 20.dp). */
    const val SECTION_CHEVRON_DP = 20

    /** Section row horizontal padding (Android 14.dp). */
    const val SECTION_PADDING_H_DP = 14

    /** Section row vertical padding (Android 10.dp). */
    const val SECTION_PADDING_V_DP = 10

    /** Section row content spacing (Android 12.dp). */
    const val SECTION_ROW_GAP_DP = 12

    /** Section divider start padding (Android 48.dp). */
    const val SECTION_DIVIDER_START_DP = 48

    /** Spacing between a section title and its card (Android 6.dp). */
    const val SECTION_LIST_GAP_DP = 6

    // ---- Hub spacing (R1 consumption: SettingsThemeStyle.listSpacing) ----

    /**
     * Vertical spacing between hub blocks (Android: hubSpacing =
     * SettingsThemeStyle.listSpacing(layout), coerced to at least
     * 10.dp). PIP_BOY/TERMINAL 10, STARGATE/LCARS/LEFT_RAIL 12,
     * the rest 14.
     */
    fun hubSpacingDp(layout: PcLayoutPack): Int =
        max(PcSettingsThemeStyle.listSpacingDp(layout), HUB_MIN_SPACING_DP)

    // ---- Card shapes ----

    /**
     * Profile card shape (Android profileShape): PIP_BOY 3,
     * STARGATE_COMMAND 4, LIQUID_GLASS 26, M3_EXPRESSIVE 24,
     * everything else shapes.large = the pack's cornerLarge.
     */
    fun profileShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> PcCornerRadii.uniform(3)
        PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.LIQUID_GLASS -> PcCornerRadii.uniform(26)
        PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(24)
        else -> PcCornerRadii.uniform(layout.cornerLarge)
    }

    /**
     * Quick-tile shape (Android tileShape): PIP_BOY 2,
     * STARGATE_COMMAND 4, LIQUID_GLASS 20, M3_EXPRESSIVE 18,
     * everything else shapes.medium = the pack's cornerMedium.
     */
    fun tileShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> PcCornerRadii.uniform(2)
        PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.LIQUID_GLASS -> PcCornerRadii.uniform(20)
        PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(18)
        else -> PcCornerRadii.uniform(layout.cornerMedium)
    }

    /**
     * Section card shape (Android sectionShape): PIP_BOY 3,
     * STARGATE_COMMAND 4, LIQUID_GLASS 22, M3_EXPRESSIVE 20,
     * everything else shapes.medium = the pack's cornerMedium.
     */
    fun sectionShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> PcCornerRadii.uniform(3)
        PcNavChrome.STARGATE_COMMAND -> PcCornerRadii.uniform(4)
        PcNavChrome.LIQUID_GLASS -> PcCornerRadii.uniform(22)
        PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(20)
        else -> PcCornerRadii.uniform(layout.cornerMedium)
    }

    // ---- Card surfaces ----

    /**
     * Profile card surface (Android profileSurfaceColor):
     * PIP_BOY background, STARGATE_COMMAND surfaceContainer,
     * LIQUID_GLASS surfaceContainerHigh @ 0.78, M3_EXPRESSIVE
     * surfaceContainerHigh, everything else surfaceContainerHigh.
     * surfaceContainer -> surf, surfaceContainerHigh -> surf2
     * (G348-2 collapse).
     */
    fun profileSurfaceColor(colors: PcThemeColors, layout: PcLayoutPack): Color = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> colors.bg
        PcNavChrome.STARGATE_COMMAND -> colors.surf
        PcNavChrome.LIQUID_GLASS -> PcNavChromeGeometry.withAlpha(colors.surf2, 0.78f)
        else -> colors.surf2
    }

    /**
     * Quick-tile surface (Android tileSurfaceColor): PIP_BOY
     * background, STARGATE_COMMAND surfaceContainerLow,
     * LIQUID_GLASS surfaceContainer @ 0.74, M3_EXPRESSIVE
     * surfaceContainer, everything else surfaceContainer.
     * surfaceContainer(Low) -> surf (G348-2 collapse).
     */
    fun tileSurfaceColor(colors: PcThemeColors, layout: PcLayoutPack): Color = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> colors.bg
        PcNavChrome.STARGATE_COMMAND -> colors.surf
        PcNavChrome.LIQUID_GLASS -> PcNavChromeGeometry.withAlpha(colors.surf, 0.74f)
        else -> colors.surf
    }

    /**
     * Section card surface (Android sectionSurfaceColor):
     * PIP_BOY background, STARGATE_COMMAND surfaceContainerLow,
     * LIQUID_GLASS surfaceContainerLow @ 0.72, M3_EXPRESSIVE
     * surfaceContainerLow, everything else surfaceContainerLow.
     * surfaceContainerLow -> surf (G348-2 collapse).
     */
    fun sectionSurfaceColor(colors: PcThemeColors, layout: PcLayoutPack): Color = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> colors.bg
        PcNavChrome.STARGATE_COMMAND -> colors.surf
        PcNavChrome.LIQUID_GLASS -> PcNavChromeGeometry.withAlpha(colors.surf, 0.72f)
        else -> colors.surf
    }

    /**
     * The shared card border (Android cardBorder): PIP_BOY
     * 1.25dp primary @ 0.70, STARGATE_COMMAND 1.25dp primary @
     * 0.48, LIQUID_GLASS 1dp onSurface @ 0.20, M3_EXPRESSIVE 1dp
     * outlineVariant @ 0.70, everything else the pack's
     * borderWidth in outlineVariant — or null when the pack's
     * borderWidth is 0 (LCARS + METRO). outlineVariant -> outv
     * (gap G352-4).
     */
    fun cardBorder(colors: PcThemeColors, layout: PcLayoutPack): PcChromeBorder? = when (layout.navChrome) {
        PcNavChrome.PIP_BOY -> PcChromeBorder(1.25f, PcNavChromeGeometry.withAlpha(colors.pri, 0.70f), "primary@0.70")
        PcNavChrome.STARGATE_COMMAND -> PcChromeBorder(1.25f, PcNavChromeGeometry.withAlpha(colors.pri, 0.48f), "primary@0.48")
        PcNavChrome.LIQUID_GLASS -> PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(colors.ink, 0.20f), "onSurface@0.20")
        PcNavChrome.M3_EXPRESSIVE -> PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(colors.outv, 0.70f), "outlineVariant@0.70")
        else -> if (layout.borderWidth > 0f) PcChromeBorder(layout.borderWidth, colors.outv, "outlineVariant") else null
    }

    // ---- Profile card ----

    /**
     * Profile avatar box clip: PIP_BOY + STARGATE_COMMAND take
     * RoundedCornerShape(4.dp); every other chrome takes
     * CircleShape.
     */
    fun profileAvatarClip(layout: PcLayoutPack): PcMoreAvatarClip = when (layout.navChrome) {
        PcNavChrome.PIP_BOY, PcNavChrome.STARGATE_COMMAND -> PcMoreAvatarClip.ROUNDED_4
        else -> PcMoreAvatarClip.CIRCLE
    }

    /** Profile avatar box background: primaryContainer -> priC. */
    fun profileAvatarBackground(colors: PcThemeColors): Color = colors.priC

    /** Profile avatar icon tint: onPrimaryContainer -> onPriC. */
    fun profileAvatarIconTint(colors: PcThemeColors): Color = colors.onPriC

    /**
     * The resident title: PIP_BOY brackets it and uppercases it
     * ("[ NAME ]"); every other chrome shows the account label
     * as-is.
     */
    fun residentTitle(accountLabel: String, layout: PcLayoutPack): String =
        if (layout.navChrome == PcNavChrome.PIP_BOY) "[ ${accountLabel.uppercase()} ]" else accountLabel

    /** Resident title colour: PIP_BOY primary, otherwise onSurface -> ink. */
    fun residentTitleColor(colors: PcThemeColors, layout: PcLayoutPack): Color =
        if (layout.navChrome == PcNavChrome.PIP_BOY) colors.pri else colors.ink

    /**
     * Presence dot colour: ONLINE primary, AWAY tertiary (-> sec2),
     * BUSY error (-> err).
     */
    fun presenceDotColor(status: PcPresenceStatus, colors: PcThemeColors): Color = when (status) {
        PcPresenceStatus.ONLINE -> colors.pri
        PcPresenceStatus.AWAY -> colors.sec2
        PcPresenceStatus.BUSY -> colors.err
    }

    /** Presence status label, uppercased iff the pack uppercases headers. */
    fun presenceLabel(status: PcPresenceStatus, layout: PcLayoutPack): String =
        if (layout.uppercaseHeaders) status.label.uppercase() else status.label

    /**
     * Profile card chevron tint: PIP_BOY + STARGATE_COMMAND
     * primary, otherwise onSurfaceVariant -> ink2.
     */
    fun profileChevronTint(colors: PcThemeColors, layout: PcLayoutPack): Color = when (layout.navChrome) {
        PcNavChrome.PIP_BOY, PcNavChrome.STARGATE_COMMAND -> colors.pri
        else -> colors.ink2
    }

    // ---- Quick tiles ----

    /** The quick tiles in hub order, chunked into rows of 2 (Android chunked(2)). */
    fun quickTileRows(): List<List<PcMoreScreen>> = PcMoreScreen.QUICK_TILES.chunked(2)

    /**
     * Quick-tile icon box shape: LIQUID_GLASS + M3_EXPRESSIVE
     * take RoundedCornerShape(12.dp); every other chrome takes
     * shapes.small = the pack's cornerSmall.
     */
    fun tileIconBoxShape(layout: PcLayoutPack): PcCornerRadii = when (layout.navChrome) {
        PcNavChrome.LIQUID_GLASS, PcNavChrome.M3_EXPRESSIVE -> PcCornerRadii.uniform(12)
        else -> PcCornerRadii.uniform(layout.cornerSmall)
    }

    /**
     * Quick-tile icon box background: PIP_BOY primary @ 0.16,
     * every other chrome primaryContainer @ 0.72 (-> priC).
     */
    fun tileIconBoxBackground(colors: PcThemeColors, layout: PcLayoutPack): Color =
        if (layout.navChrome == PcNavChrome.PIP_BOY) PcNavChromeGeometry.withAlpha(colors.pri, 0.16f)
        else PcNavChromeGeometry.withAlpha(colors.priC, 0.72f)

    /** Quick-tile icon tint: PIP_BOY primary, otherwise onPrimaryContainer -> onPriC. */
    fun tileIconTint(colors: PcThemeColors, layout: PcLayoutPack): Color =
        if (layout.navChrome == PcNavChrome.PIP_BOY) colors.pri else colors.onPriC

    /**
     * Quick-tile title (Android: SettingsThemeStyle.formatTitle
     * of the tile's shortTitle — the R1 consumption, cycle 349).
     */
    fun tileTitle(tile: PcMoreScreen, layout: PcLayoutPack): String =
        PcAppearancePicker.formatTitle(tile.shortTitle, layout)

    // ---- Sections ----

    /**
     * A section title as ThemedSectionTitle renders it: the text
     * is uppercased iff the pack uppercases headers; the leading
     * marker is LCARS's 18x8 secondary pill, LEFT_RAIL's 3x14
     * primary bar, or BOTTOM_TERMINAL's ">" in primary; the text
     * colour is secondary for LCARS, primary otherwise.
     * ORBITAL_HUD's 10x10 primary pill is unreachable (gap
     * G352-5, G348-1 carried).
     */
    fun sectionTitle(section: PcMoreSection, colors: PcThemeColors, layout: PcLayoutPack): PcMoreSectionTitle {
        val text = if (layout.uppercaseHeaders) section.title.uppercase() else section.title
        return when (layout.navChrome) {
            PcNavChrome.LCARS_SPLIT_FRAME -> PcMoreSectionTitle(
                text, "pill", 18, 8, null, colors.sec, colors.sec,
            )
            PcNavChrome.LEFT_RAIL -> PcMoreSectionTitle(
                text, "bar", 3, 14, null, colors.pri, colors.pri,
            )
            PcNavChrome.BOTTOM_TERMINAL -> PcMoreSectionTitle(
                text, "chevron-text", 0, 0, ">", colors.pri, colors.pri,
            )
            else -> PcMoreSectionTitle(text, "none", 0, 0, null, null, colors.pri)
        }
    }

    /** Section divider colour: outlineVariant @ 0.55 -> outv (G348-2 collapse). */
    fun sectionDividerColor(colors: PcThemeColors): Color =
        PcNavChromeGeometry.withAlpha(colors.outv, 0.55f)

    /** Section row icon tint: primary. */
    fun sectionRowIconTint(colors: PcThemeColors): Color = colors.pri

    /** Section row chevron tint: onSurfaceVariant @ 0.70 -> ink2. */
    fun sectionRowChevronTint(colors: PcThemeColors): Color =
        PcNavChromeGeometry.withAlpha(colors.ink2, 0.70f)

    /** Section row subtitle colour: onSurfaceVariant -> ink2. */
    fun sectionRowSubtitleColor(colors: PcThemeColors): Color = colors.ink2

    // ---- SettingsScreen CRT wiring (R4 hunk 6-7) ----

    /**
     * The CRT toggle wiring R4 adds to the SettingsScreen
     * appearance panel (Android: AppearanceSettingsPanel gains
     * crtEffectsEnabled + onToggleCrtEffects =
     * host::setCrtEffectsEnabled, forwarded to
     * AppearanceLayoutPackSection). The switch row itself shows
     * only for PIP_BOY and only when a toggle action was
     * supplied (AnimatedVisibility: isPipBoy &&
     * onToggleCrtEffects != null); its surface is
     * surfaceContainerLow (-> surf), its border 1dp primary @
     * 0.55, its shape shapes.small (= the pack's cornerSmall).
     * The CRT toggle STATE still has no Windows home (gap
     * G350-4): pass [CRT_LOCAL_DEFAULT] until R5 wires it.
     */
    fun moreSettingsCrt(
        crtEnabled: Boolean,
        toggleProvided: Boolean,
        layout: PcLayoutPack,
        colors: PcThemeColors,
    ): PcMoreSettingsCrt = PcMoreSettingsCrt(
        visible = layout.navChrome == PcNavChrome.PIP_BOY && toggleProvided,
        checked = crtEnabled,
        title = pcStr("pc.ui.crt_scanlines_phosphor_vignette"),
        summary = "Subtle retro CRT texture over Pip-Boy chrome",
        testTag = "appearance_crt_scanlines_switch",
        border = PcChromeBorder(1f, PcNavChromeGeometry.withAlpha(colors.pri, 0.55f), "primary@0.55"),
        surface = colors.surf,
        shape = PcCornerRadii.uniform(layout.cornerSmall),
    )
}
