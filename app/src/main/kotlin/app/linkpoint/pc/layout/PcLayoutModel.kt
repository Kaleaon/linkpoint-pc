// O1 layout-model core — pure-Kotlin dock / panel-registry / per-pack
// geometry model (desktop-overhaul-scope.md §4 item 1; spec:
// hidden_files/o1-layout-model-spec.md). No java.awt, no Swing, no
// Android imports — pure data + pure functions over immutable state, so
// the SelfTest vectors (runO1LayoutModelChecks) run without a window.
// The WinUI 3 shell adopts the same model later; the Swing adapter (O2)
// translates LpLayoutState into components.
//
// CORRECTION (Session 360, implementation): the spec §9 V-O1-1 threshold
// (default-state unobstructed fraction >= 0.85 on 1920x1080) is NOT
// attainable with the spec's own §4.2 default-open set + §5.2 geometry —
// toolbar (1920x56) + chat bar (1920x120) alone cover 16.3% of the
// viewport, and Friends + Radar at 320 dp each bring the default to
// 44.2% covered (fraction 0.558). The model computes the fraction
// exactly per §2 (union area, chrome counted); V-O1-1 asserts the true
// measured value and records the 0.85 shortfall as an open decision
// (G-O1-2: the 85% number is mobile-stated; Joe/design own the desktop
// number). Nothing here fudges the geometry to hit the threshold.
package app.linkpoint.pc.layout

import app.linkpoint.pc.PcLayoutPacks
import app.linkpoint.pc.PcPalettes
import app.linkpoint.pc.pcStr

/** Dock slots (spec §3.1). BASE is the 3D world only; HIDDEN is a real slot. */
enum class LpDockSlot {
    TOP, BOTTOM, LEFT, RIGHT, FLOATING, HIDDEN, BASE,
}

/** The session window's content area. The shell supplies dp-converted
 *  size (the model is density-agnostic); width/height < 1 clamp to 1. */
data class LpViewport(val widthPx: Int, val heightPx: Int) {
    val width: Int get() = widthPx.coerceAtLeast(1)
    val height: Int get() = heightPx.coerceAtLeast(1)
}

/** A viewport-relative rectangle in dp. */
data class LpRect(val xDp: Int, val yDp: Int, val widthDp: Int, val heightDp: Int)

/** Viewport class (spec §3.2): WIDE >= 720 dp, NARROW below. */
enum class LpViewportClass { WIDE, NARROW }

/** Top-level session panel categories shared across tabbed mode, JMenuBar,
 *  command palette, and the docked PANELS launcher. */
enum class LpPanelCategory(val displayName: String) {
    WORLD("World"),
    COMMUNICATION("Communication"),
    PEOPLE("People"),
    AVATAR("Avatar"),
    BUILD("Build"),
    SYSTEM("System"),
}

/** Viewer-mode visibility for a cataloged session panel. */
enum class LpPanelModeVisibility {
    ALL,
    EXTENDED_ONLY,
}

/** Shared session panel catalog entry: stable ID, display title, category,
 *  and mode visibility across both tabbed and docked window modes. */
data class LpPanelCatalogEntry(
    val id: String,
    val title: String,
    val category: LpPanelCategory,
    val visibility: LpPanelModeVisibility = LpPanelModeVisibility.ALL,
    val tabbed: Boolean = true,
    val docked: Boolean = true,
) {
    fun isVisibleInMode(extendedMode: Boolean): Boolean =
        visibility == LpPanelModeVisibility.ALL || extendedMode
}

/** One registry entry (spec §4.1). */
data class LpPanelDef(
    val id: String,
    val code: String?,
    val title: String,
    val defaultSlot: LpDockSlot,
    val allowedSlots: Set<LpDockSlot>,
    val defaultOpen: Boolean,
    val minWidthDp: Int,
    val minHeightDp: Int,
    val canFloat: Boolean,
    val canClose: Boolean,
    val canMinimise: Boolean,
    val bridgeExtra: Boolean,
    val defaultFloatingWidthDp: Int? = null,
    val defaultFloatingHeightDp: Int? = null,
)

/** Per-panel state. prevSlot/prevFloatRectDp remember where a closed
 *  panel lived so reopening restores it (V-O1-3); they are null while
 *  the panel is open. minimised collapses the panel to its slot's
 *  48-dp header strip (spec §8 note). */
data class LpPanelState(
    val open: Boolean,
    val slot: LpDockSlot,
    val widthDp: Int,
    val heightDp: Int,
    val floatRectDp: LpRect?,
    val stackIndex: Int,
    val minimised: Boolean = false,
    val prevSlot: LpDockSlot? = null,
    val prevFloatRectDp: LpRect? = null,
)

/** Whole-layout state. Zen never mutates panels: when zen is true the
 *  dock state is intact but hidden, so toggling Zen twice round-trips
 *  to the identical state by construction (V-O1-9). */
data class LpLayoutState(
    val packKey: String,
    val paletteKey: String,
    val zen: Boolean,
    val panels: Map<String, LpPanelState>,
    val viewport: LpViewport,
)

/** Per-pack geometry record (spec §5.1). minMetadataDp is the terminal
 *  pack's 12-unit metadata floor; 0 for the other packs. */
data class LpPackGeometry(
    val packKey: String,
    val dockRailWidthDp: Int,
    val dockBarHeightDp: Int,
    val chatBarHeightDp: Int,
    val toolbarHeightDp: Int,
    val minimapSizeDp: Int,
    val panelGapDp: Int,
    val floatingDefaultWidthDp: Int,
    val floatingDefaultHeightDp: Int,
    val sideDockMinWidthDp: Int,
    val sideDockMaxWidthDp: Int,
    val zenHidesChrome: Boolean,
    val minMetadataDp: Int = 0,
)

/**
 * O1 layout model. Holds the registry + per-pack geometry and exposes
 * the pure functions of spec §8. Every function returns a new state;
 * the model holds no mutable layout state of its own.
 */
object LpLayoutModel {

    /** The >=85% unobstructed budget (spec D-O1-1). It constrains the
     *  DEFAULT layout, never the user (D-O1-2); see the file header for
     *  why the current default does not meet it. */
    const val MIN_UNOBSTRUCTED_FRACTION = 0.85f

    /** Minimum interaction target (spec §2): 48 dp of clickable chrome. */
    const val HEADER_STRIP_DP = 48

    /** Narrow-viewport breakpoint (spec §3.2): below 720 dp is NARROW. */
    const val NARROW_BREAKPOINT_DP = 720

    /** Minimum world width the narrow rule protects (implementation
     *  decision, Session 360): when the two side-dock minima plus this
     *  exceed the viewport width, the RIGHT dock's panels move to
     *  FLOATING rather than clipping content (spec §3.2). */
    const val MIN_WORLD_WIDTH_DP = 240

    /** Cascade step for floating rects created by the narrow rule, so
     *  overflowed panels do not land exactly on top of each other. */
    const val FLOAT_CASCADE_DP = 24

    /** Per-panel default floating bounds for the categorized Settings panel. */
    const val SETTINGS_DEFAULT_FLOATING_WIDTH_DP = 720
    const val SETTINGS_DEFAULT_FLOATING_HEIGHT_DP = 540

    // ---- Registry (spec §4.2 — the 22 design screens) ----

    private fun sideDef(
        id: String, code: String, title: String, defaultSlot: LpDockSlot,
        defaultOpen: Boolean, allowed: Set<LpDockSlot> = setOf(
            LpDockSlot.LEFT, LpDockSlot.RIGHT, LpDockSlot.FLOATING, LpDockSlot.HIDDEN,
        ),
        defaultFloatingWidthDp: Int? = null,
        defaultFloatingHeightDp: Int? = null,
    ) = LpPanelDef(
        id = id, code = code, title = title, defaultSlot = defaultSlot,
        allowedSlots = allowed, defaultOpen = defaultOpen,
        minWidthDp = 0, minHeightDp = 0, canFloat = true, canClose = true,
        canMinimise = true, bridgeExtra = false,
        defaultFloatingWidthDp = defaultFloatingWidthDp,
        defaultFloatingHeightDp = defaultFloatingHeightDp,
    )

    private fun extraDef(id: String, title: String) = LpPanelDef(
        id = id, code = null, title = title, defaultSlot = LpDockSlot.FLOATING,
        allowedSlots = setOf(
            LpDockSlot.LEFT, LpDockSlot.RIGHT, LpDockSlot.FLOATING, LpDockSlot.HIDDEN,
        ),
        defaultOpen = false, minWidthDp = 0, minHeightDp = 0, canFloat = true,
        canClose = true, canMinimise = true, bridgeExtra = true,
    )

    /** The single source of which panels exist (spec §4). WORLD_3D is
     *  the only BASE entry (D-O1-3); LOGIN is not registered (D-O1-4);
     *  NEARBY is an alias view of RADAR, not a panel (spec §4.3). */
    val REGISTRY: List<LpPanelDef> = listOf(
        LpPanelDef(
            id = "world_3d", code = "1010", title = pcStr("pc.ui.s_3d_view"),
            defaultSlot = LpDockSlot.BASE, allowedSlots = setOf(LpDockSlot.BASE),
            defaultOpen = true, minWidthDp = 0, minHeightDp = 0,
            canFloat = false, canClose = false, canMinimise = false,
            bridgeExtra = false,
        ),
        sideDef("radar", "1020", "RADAR", LpDockSlot.RIGHT, true),
        sideDef("map", "1030", "MAP", LpDockSlot.RIGHT, false),
        sideDef("teleport", "1040", "TELEPORT", LpDockSlot.FLOATING, false),
        sideDef("parcel", "1050", "PARCEL", LpDockSlot.FLOATING, false),
        sideDef("objects", "1060", "OBJECTS", LpDockSlot.RIGHT, false),
        LpPanelDef(
            id = "chat", code = "2010", title = pcStr("pc.ui.chat"),
            defaultSlot = LpDockSlot.BOTTOM,
            allowedSlots = setOf(
                LpDockSlot.BOTTOM, LpDockSlot.LEFT, LpDockSlot.RIGHT,
                LpDockSlot.FLOATING, LpDockSlot.HIDDEN,
            ),
            defaultOpen = true, minWidthDp = 0, minHeightDp = 0,
            canFloat = true, canClose = false, canMinimise = true,
            bridgeExtra = false,
        ),
        sideDef("friends", "2020", "FRIENDS", LpDockSlot.LEFT, true),
        sideDef("groups", "2030", "GROUPS", LpDockSlot.LEFT, false),
        sideDef("notices", "2040", "NOTICES", LpDockSlot.LEFT, false),
        // Pass 2 (O4): default FLOATING, not HIDDEN — HIDDEN as a
        // default slot made openPanel a no-op (it restores
        // prevSlot ?: defaultSlot), so the panel could never be
        // raised from the launcher. FLOATING is in its allowed set.
        sideDef("mute_list", "2050", "MUTE LIST", LpDockSlot.FLOATING, false),
        sideDef("inventory", "3010", "INVENTORY", LpDockSlot.RIGHT, false),
        sideDef("outfits", "3020", "OUTFITS", LpDockSlot.RIGHT, false),
        sideDef("profile", "3030", "PROFILE", LpDockSlot.FLOATING, false),
        sideDef("transactions", "3040", "TRANSACTIONS", LpDockSlot.FLOATING, false),
        sideDef("search", "4020", "SEARCH", LpDockSlot.FLOATING, false),
        sideDef(
            "settings", "4030", "SETTINGS", LpDockSlot.FLOATING, false,
            defaultFloatingWidthDp = SETTINGS_DEFAULT_FLOATING_WIDTH_DP,
            defaultFloatingHeightDp = SETTINGS_DEFAULT_FLOATING_HEIGHT_DP,
        ),
        // Pass 3 (O4 new-code panels): default FLOATING, not HIDDEN —
        // same reasoning as mute_list in pass 2: a HIDDEN default made
        // openPanel a no-op, so these panels could never be raised
        // from the PANELS launcher once their builders landed.
        sideDef("cache", "5010", "CACHE", LpDockSlot.FLOATING, false),
        sideDef("diagnostics", "5020", "DIAGNOSTICS", LpDockSlot.FLOATING, false),
        sideDef("offline_grid", "5030", "OFFLINE GRID", LpDockSlot.FLOATING, false),
        sideDef("grid_console", "5040", "GRID CONSOLE", LpDockSlot.FLOATING, false),
        // Bridge extras (spec §4.3): no design screen, code stays null.
        extraDef("area_search", "AREA SEARCH"),
        extraDef("blacklist", "BLACKLIST"),
        extraDef("animation_override", "ANIMATION OVERRIDE"),
        extraDef("poser", "POSER"),
        extraDef("photo_tools", "PHOTO TOOLS"),
        extraDef("material_editor", "MATERIAL EDITOR"),
        extraDef("automation", "AUTOMATION"),
        extraDef("text_mode", "TEXT MODE"),
        extraDef("camera", "CAMERA"),
        extraDef("voice", "VOICE"),
        extraDef("offers", "OFFERS"),
        // Pass 3 registry decision (was: asset_upload had a builder
        // but NO registry entry, so it could never migrate — the
        // registry was pinned at 32 by V-O1-4). Resolution: register
        // it as bridge extra #12 (entry 33), codeless like every
        // extra; V-O1-10's pin is updated to match, with this note as
        // the spec record. No design screen is claimed for it.
        extraDef("asset_upload", "ASSET UPLOAD"),
        // Panel registry migration: register chat_logs, ao_client, and
        // quick_prefs as codeless bridge extras (entries 34-36) with
        // FLOATING default slot and defaultOpen = false so docked-mode
        // launcher and 3D toolbar chips can raise them.
        extraDef("chat_logs", "CHAT LOGS"),
        extraDef("ao_client", "AO"),
        extraDef("quick_prefs", "QUICK-PREFS"),
        extraDef("snapshot", "SNAPSHOT"),
        extraDef("body_shape", "BODY SHAPE STUDIO"),
        extraDef("animation_explorer", "ANIMATION EXPLORER"),
        extraDef("gestures", "GESTURES"),
        extraDef("avatar_health", "AVATAR HEALTH"),
        extraDef("recent_people", "RECENT PEOPLE"),
        extraDef("calendar", "CALENDAR"),
    )

    /** Catalog-only bridge extras not in REGISTRY. Since chat_logs, ao_client,
     *  and quick_prefs were promoted into REGISTRY (entries 34-36), this list
     *  is currently empty to avoid duplicate panel definitions in ALL_PANEL_DEFS. */
    val CATALOG_EXTRA_DEFS: List<LpPanelDef> = emptyList()

    /** All dockable panel definitions: REGISTRY plus any catalog-only extras. */
    val ALL_PANEL_DEFS: List<LpPanelDef> = REGISTRY + CATALOG_EXTRA_DEFS

    /** Shared session panel catalog: single source of truth for stable ID,
     *  display title, category, and Basic/Extended mode visibility across
     *  tabbed categories, JMenuBar, command palette, and docked launcher. */
    val PANEL_CATALOG: List<LpPanelCatalogEntry> = listOf(
        // World
        LpPanelCatalogEntry("world_3d", "3D view", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("radar", "Nearby", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("map", "Map", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("teleport", "Teleport", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("parcel", "Parcel", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("objects", "Objects", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("search", "Search", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("area_search", "Area search", LpPanelCategory.WORLD, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("camera", "Camera", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("snapshot", "Snapshot", LpPanelCategory.WORLD),
        LpPanelCatalogEntry("photo_tools", "Photo tools", LpPanelCategory.WORLD, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("calendar", "Calendar", LpPanelCategory.WORLD),
        // Communication
        LpPanelCatalogEntry("chat", "Local chat", LpPanelCategory.COMMUNICATION),
        LpPanelCatalogEntry("chat.im", "Messages", LpPanelCategory.COMMUNICATION),
        LpPanelCatalogEntry("chat_logs", "Chat Logs", LpPanelCategory.COMMUNICATION),
        LpPanelCatalogEntry("voice", "Voice", LpPanelCategory.COMMUNICATION),
        LpPanelCatalogEntry("offers", "Offers", LpPanelCategory.COMMUNICATION),
        LpPanelCatalogEntry("notices", "Notices", LpPanelCategory.COMMUNICATION),
        // People
        LpPanelCatalogEntry("friends", "Friends", LpPanelCategory.PEOPLE),
        LpPanelCatalogEntry("groups", "Groups", LpPanelCategory.PEOPLE),
        LpPanelCatalogEntry("profile", "Profile", LpPanelCategory.PEOPLE),
        LpPanelCatalogEntry("recent_people", "Recent People", LpPanelCategory.PEOPLE),
        LpPanelCatalogEntry("mute_list", "Mute", LpPanelCategory.PEOPLE),
        LpPanelCatalogEntry("transactions", "Transactions", LpPanelCategory.PEOPLE),
        // Avatar
        LpPanelCatalogEntry("inventory", "Inventory", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("outfits", "Outfits", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("avatar_health", "Avatar Health", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("body_shape", "Body Shape Studio", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("animation_explorer", "Animation Explorer", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("gestures", "Gestures", LpPanelCategory.AVATAR),
        LpPanelCatalogEntry("animation_override", "Animation override", LpPanelCategory.AVATAR, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("ao_client", "AO — client-side", LpPanelCategory.AVATAR, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("poser", "Poser", LpPanelCategory.AVATAR, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("quick_prefs", "Quick-Prefs", LpPanelCategory.AVATAR),
        // Build
        LpPanelCatalogEntry("material_editor", "Material editor", LpPanelCategory.BUILD, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("asset_upload", "Asset Upload", LpPanelCategory.BUILD, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("blacklist", "Blacklist", LpPanelCategory.BUILD, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("automation", "Automation", LpPanelCategory.BUILD, LpPanelModeVisibility.EXTENDED_ONLY),
        // System
        LpPanelCatalogEntry("settings", "Settings", LpPanelCategory.SYSTEM),
        LpPanelCatalogEntry("cache", "Cache", LpPanelCategory.SYSTEM, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("diagnostics", "Diagnostics", LpPanelCategory.SYSTEM, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("offline_grid", "Offline Grid", LpPanelCategory.SYSTEM, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("grid_console", "Grid Console", LpPanelCategory.SYSTEM, LpPanelModeVisibility.EXTENDED_ONLY),
        LpPanelCatalogEntry("text_mode", "Text mode", LpPanelCategory.SYSTEM, LpPanelModeVisibility.EXTENDED_ONLY),
    )

    /** Catalog lookup by panel id. */
    fun catalogEntry(id: String): LpPanelCatalogEntry? =
        PANEL_CATALOG.firstOrNull { it.id == id }

    /** Catalog entries visible in the requested viewer mode (Basic hides EXTENDED_ONLY). */
    fun catalogForMode(extendedMode: Boolean): List<LpPanelCatalogEntry> =
        PANEL_CATALOG.filter { it.isVisibleInMode(extendedMode) }

    /** Catalog entries grouped by category in canonical category order. */
    fun catalogByCategory(extendedMode: Boolean): Map<LpPanelCategory, List<LpPanelCatalogEntry>> =
        LpPanelCategory.entries.associateWith { category ->
            PANEL_CATALOG.filter { it.category == category && it.isVisibleInMode(extendedMode) }
        }

    /** Registry lookup by id (checks O1 REGISTRY and catalog-only extras). */
    fun def(id: String): LpPanelDef? = ALL_PANEL_DEFS.firstOrNull { it.id == id }

    // ---- Per-pack geometry (spec §5.2) ----
    // [S] lcars rail 76 / gap 4 (standards contract); [R] the rest are
    // reasoned defaults awaiting Joe's eye on his PC (O2 visual proof).

    val GEOMETRY: Map<String, LpPackGeometry> = mapOf(
        "polished" to LpPackGeometry(
            packKey = "polished", dockRailWidthDp = 320, dockBarHeightDp = 56,
            chatBarHeightDp = 120, toolbarHeightDp = 56, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "terminal" to LpPackGeometry(
            packKey = "terminal", dockRailWidthDp = 300, dockBarHeightDp = 48,
            chatBarHeightDp = 140, toolbarHeightDp = 48, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
            minMetadataDp = 12,
        ),
        "lcars" to LpPackGeometry(
            packKey = "lcars", dockRailWidthDp = 76, dockBarHeightDp = 48,
            chatBarHeightDp = 120, toolbarHeightDp = 48, minimapSizeDp = 192,
            panelGapDp = 4, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "metro" to LpPackGeometry(
            packKey = "metro", dockRailWidthDp = 320, dockBarHeightDp = 64,
            chatBarHeightDp = 120, toolbarHeightDp = 64, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "rule_rail" to LpPackGeometry(
            packKey = "rule_rail", dockRailWidthDp = 280, dockBarHeightDp = 56,
            chatBarHeightDp = 110, toolbarHeightDp = 56, minimapSizeDp = 192,
            panelGapDp = 6, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "press" to LpPackGeometry(
            packKey = "press", dockRailWidthDp = 300, dockBarHeightDp = 56,
            chatBarHeightDp = 110, toolbarHeightDp = 56, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "orbital" to LpPackGeometry(
            packKey = "orbital", dockRailWidthDp = 312, dockBarHeightDp = 52,
            chatBarHeightDp = 116, toolbarHeightDp = 52, minimapSizeDp = 192,
            panelGapDp = 10, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "compact" to LpPackGeometry(
            packKey = "compact", dockRailWidthDp = 264, dockBarHeightDp = 42,
            chatBarHeightDp = 104, toolbarHeightDp = 42, minimapSizeDp = 168,
            panelGapDp = 4, floatingDefaultWidthDp = 440, floatingDefaultHeightDp = 330,
            sideDockMinWidthDp = 220, sideDockMaxWidthDp = 420, zenHidesChrome = true,
        ),
        "pipboy" to LpPackGeometry(
            packKey = "pipboy", dockRailWidthDp = 296, dockBarHeightDp = 48,
            chatBarHeightDp = 132, toolbarHeightDp = 48, minimapSizeDp = 184,
            panelGapDp = 6, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
            minMetadataDp = 12,
        ),
        "stargate" to LpPackGeometry(
            packKey = "stargate", dockRailWidthDp = 304, dockBarHeightDp = 52,
            chatBarHeightDp = 124, toolbarHeightDp = 52, minimapSizeDp = 192,
            panelGapDp = 6, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "liquid_glass" to LpPackGeometry(
            packKey = "liquid_glass", dockRailWidthDp = 328, dockBarHeightDp = 60,
            chatBarHeightDp = 124, toolbarHeightDp = 58, minimapSizeDp = 196,
            panelGapDp = 10, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "m3_expressive" to LpPackGeometry(
            packKey = "m3_expressive", dockRailWidthDp = 324, dockBarHeightDp = 60,
            chatBarHeightDp = 124, toolbarHeightDp = 58, minimapSizeDp = 192,
            panelGapDp = 10, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "winamp" to LpPackGeometry(
            packKey = "winamp", dockRailWidthDp = 272, dockBarHeightDp = 44,
            chatBarHeightDp = 116, toolbarHeightDp = 44, minimapSizeDp = 176,
            panelGapDp = 4, floatingDefaultWidthDp = 460, floatingDefaultHeightDp = 340,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 460, zenHidesChrome = true,
            minMetadataDp = 12,
        ),
        "win95" to LpPackGeometry(
            packKey = "win95", dockRailWidthDp = 288, dockBarHeightDp = 44,
            chatBarHeightDp = 118, toolbarHeightDp = 44, minimapSizeDp = 180,
            panelGapDp = 4, floatingDefaultWidthDp = 460, floatingDefaultHeightDp = 350,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 460, zenHidesChrome = true,
        ),
        "frutiger_aero" to LpPackGeometry(
            packKey = "frutiger_aero", dockRailWidthDp = 320, dockBarHeightDp = 58,
            chatBarHeightDp = 122, toolbarHeightDp = 56, minimapSizeDp = 196,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "psp_xmb" to LpPackGeometry(
            packKey = "psp_xmb", dockRailWidthDp = 292, dockBarHeightDp = 50,
            chatBarHeightDp = 114, toolbarHeightDp = 50, minimapSizeDp = 184,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "mac_aqua" to LpPackGeometry(
            packKey = "mac_aqua", dockRailWidthDp = 316, dockBarHeightDp = 54,
            chatBarHeightDp = 120, toolbarHeightDp = 54, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "swiss" to LpPackGeometry(
            packKey = "swiss", dockRailWidthDp = 280, dockBarHeightDp = 52,
            chatBarHeightDp = 116, toolbarHeightDp = 52, minimapSizeDp = 192,
            panelGapDp = 12, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "brutalist" to LpPackGeometry(
            packKey = "brutalist", dockRailWidthDp = 288, dockBarHeightDp = 48,
            chatBarHeightDp = 124, toolbarHeightDp = 48, minimapSizeDp = 184,
            panelGapDp = 4, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
            minMetadataDp = 12,
        ),
        "skeuomorph" to LpPackGeometry(
            packKey = "skeuomorph", dockRailWidthDp = 312, dockBarHeightDp = 56,
            chatBarHeightDp = 120, toolbarHeightDp = 56, minimapSizeDp = 192,
            panelGapDp = 8, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
        ),
        "cyberpunk" to LpPackGeometry(
            packKey = "cyberpunk", dockRailWidthDp = 296, dockBarHeightDp = 50,
            chatBarHeightDp = 128, toolbarHeightDp = 50, minimapSizeDp = 192,
            panelGapDp = 4, floatingDefaultWidthDp = 480, floatingDefaultHeightDp = 360,
            sideDockMinWidthDp = 240, sideDockMaxWidthDp = 480, zenHidesChrome = true,
            minMetadataDp = 12,
        ),
    )

    /** Geometry for a pack key (normalizing canonical aliases); unknown keys resolve to the polished
     *  default (D-O1-10/D-O1-11 — the model never throws on a pack). */
    fun geometryFor(packKey: String): LpPackGeometry {
        val canonical = PcLayoutPacks.resolveKey(packKey) ?: packKey
        return GEOMETRY[canonical] ?: GEOMETRY[PcLayoutPacks.DEFAULT.key]!!
    }

    /** Resolved pack key for a possibly-unknown key (D-O1-10). */
    fun resolvedPackKey(packKey: String): String =
        PcLayoutPacks.byKey(packKey).key

    /** Resolved palette key (V-O1-2): a known key or canonical alias is adopted; an
     *  unknown key leaves the current palette unchanged — palette is
     *  orthogonal to layout, the loader never clobbers it. */
    fun resolvedPaletteKey(paletteKey: String?, currentPaletteKey: String): String =
        PcPalettes.resolveKey(paletteKey) ?: currentPaletteKey

    // ---- Viewport ----

    fun viewportClass(viewport: LpViewport): LpViewportClass =
        if (viewport.width >= NARROW_BREAKPOINT_DP) LpViewportClass.WIDE
        else LpViewportClass.NARROW

    // ---- State construction ----

    /** Fresh default state for a pack (D-O1-8/D-O1-10: unknown pack key
     *  falls back to polished). Applies the narrow rule when the
     *  viewport is NARROW. */
    fun defaultState(packKey: String, viewport: LpViewport): LpLayoutState {
        val key = resolvedPackKey(packKey)
        val geometry = geometryFor(key)
        val panels = REGISTRY.associate { panelDef ->
            val state = defaultPanelState(panelDef, geometry, viewport)
            panelDef.id to state
        }
        val state = LpLayoutState(
            packKey = key, paletteKey = "ink", zen = false,
            panels = panels, viewport = viewport,
        )
        return applyNarrowRule(state)
    }

    private fun defaultPanelState(
        panelDef: LpPanelDef, geometry: LpPackGeometry, viewport: LpViewport,
    ): LpPanelState {
        if (panelDef.id == "world_3d") {
            return LpPanelState(
                open = true, slot = LpDockSlot.BASE, widthDp = 0, heightDp = 0,
                floatRectDp = null, stackIndex = 0,
            )
        }
        val rawSize = defaultSizeFor(panelDef, geometry)
        val size = if (panelDef.defaultSlot == LpDockSlot.FLOATING) {
            rawSize.first.coerceIn(0, viewport.width.coerceAtLeast(1)) to
                rawSize.second.coerceIn(0, viewport.height.coerceAtLeast(1))
        } else {
            rawSize
        }
        // Canonical closed representation (V-O1-6): a closed panel's
        // slot is HIDDEN and it carries no float rect — the same shape
        // closePanel produces — so the persistence round-trip is exact.
        // Its default slot lives in the def for reopening.
        val rect = if (panelDef.defaultOpen && panelDef.defaultSlot == LpDockSlot.FLOATING) {
            centredFloatRect(size.first, size.second, viewport)
        } else {
            null
        }
        return LpPanelState(
            open = panelDef.defaultOpen,
            slot = if (panelDef.defaultOpen) panelDef.defaultSlot else LpDockSlot.HIDDEN,
            widthDp = size.first, heightDp = size.second,
            floatRectDp = rect, stackIndex = 0,
        )
    }

    /** Dock width for a side slot under a pack, clamped to the pack's
     *  min/max (the lcars 76-dp frame rail clamps up to the 240-dp
     *  minimum — stored widths always equal rendered widths). */
    fun sideDockWidth(geometry: LpPackGeometry): Int =
        geometry.dockRailWidthDp.coerceIn(
            geometry.sideDockMinWidthDp, geometry.sideDockMaxWidthDp,
        )

    /** Default floating (width, height) in dp for [panelDef] under [geometry]:
     *  honours the panel's per-panel default bounds when set, falling back to
     *  the pack's floating default size. */
    fun defaultFloatingSizeFor(panelDef: LpPanelDef, geometry: LpPackGeometry): Pair<Int, Int> =
        (panelDef.defaultFloatingWidthDp ?: geometry.floatingDefaultWidthDp) to
            (panelDef.defaultFloatingHeightDp ?: geometry.floatingDefaultHeightDp)

    /** Default centred floating rect for [panelDef] under [geometry], clamped
     *  to [viewport]. */
    fun defaultFloatingRectFor(
        panelDef: LpPanelDef,
        geometry: LpPackGeometry,
        viewport: LpViewport,
    ): LpRect {
        val (w, h) = defaultFloatingSizeFor(panelDef, geometry)
        return centredFloatRect(w, h, viewport)
    }

    /** Default (width, height) for a panel in a slot under a pack:
     *  side docks take the pack rail width, the chat bar its height,
     *  floating panels the panel's or pack's floating default size. */
    fun defaultSizeFor(panelDef: LpPanelDef, geometry: LpPackGeometry): Pair<Int, Int> =
        when (panelDef.defaultSlot) {
            LpDockSlot.LEFT, LpDockSlot.RIGHT ->
                sideDockWidth(geometry) to 0
            LpDockSlot.BOTTOM ->
                0 to geometry.chatBarHeightDp
            LpDockSlot.TOP ->
                0 to geometry.dockBarHeightDp
            LpDockSlot.FLOATING ->
                defaultFloatingSizeFor(panelDef, geometry)
            else -> 0 to 0
        }

    private fun centredFloatRect(widthDp: Int, heightDp: Int, viewport: LpViewport): LpRect {
        val w = widthDp.coerceAtMost(viewport.width)
        val h = heightDp.coerceAtMost(viewport.height)
        return LpRect(
            xDp = ((viewport.width - w) / 2).coerceAtLeast(0),
            yDp = ((viewport.height - h) / 2).coerceAtLeast(0),
            widthDp = w, heightDp = h,
        )
    }

    /** Clamp a floating rect fully inside the viewport; a rect larger
     *  than the viewport shrinks to it (V-O1-13). */
    fun clampFloatRect(rect: LpRect, viewport: LpViewport): LpRect {
        val w = rect.widthDp.coerceIn(1, viewport.width)
        val h = rect.heightDp.coerceIn(1, viewport.height)
        return LpRect(
            xDp = rect.xDp.coerceIn(0, (viewport.width - w).coerceAtLeast(0)),
            yDp = rect.yDp.coerceIn(0, (viewport.height - h).coerceAtLeast(0)),
            widthDp = w, heightDp = h,
        )
    }

    // ---- Panel operations (all return a new state) ----

    /** Open a panel: a HIDDEN panel restores its previous slot and
     *  floating rect (V-O1-3); an already-open panel is unchanged. */
    fun openPanel(state: LpLayoutState, id: String): LpLayoutState {
        val panelDef = def(id) ?: return state
        val current = state.panels[id] ?: defaultPanelState(panelDef, state.geometry(), state.viewport)
        if (current.open) return state
        val slot = current.prevSlot ?: panelDef.defaultSlot
        val rect = if (slot == LpDockSlot.FLOATING) {
            current.prevFloatRectDp
                ?: defaultFloatingRectFor(panelDef, state.geometry(), state.viewport)
        } else {
            null
        }
        val size = if (slot == LpDockSlot.FLOATING && rect != null) {
            rect.widthDp to rect.heightDp
        } else {
            defaultSizeFor(panelDef.copy(defaultSlot = slot), state.geometry())
        }
        return state.copy(
            panels = state.panels + (id to current.copy(
                open = true, slot = slot, widthDp = size.first,
                heightDp = size.second, floatRectDp = rect,
                prevSlot = null, prevFloatRectDp = null,
            )),
        )
    }

    /** Close a panel: moves it to HIDDEN, keeps its placement for
     *  reopen (V-O1-3). Permanent chrome (canClose == false) and
     *  WORLD_3D never close. */
    fun closePanel(state: LpLayoutState, id: String): LpLayoutState {
        val panelDef = def(id) ?: return state
        val current = state.panels[id] ?: return state
        if (!panelDef.canClose || !current.open) return state
        return state.copy(
            panels = state.panels + (id to current.copy(
                open = false, slot = LpDockSlot.HIDDEN,
                floatRectDp = null,
                prevSlot = current.slot, prevFloatRectDp = current.floatRectDp,
            )),
        )
    }

    /** Minimise: collapses to the slot's 48-dp header strip; the panel
     *  stays open and un-minimise restores the full size (V-O1-5). */
    fun minimisePanel(state: LpLayoutState, id: String): LpLayoutState {
        val panelDef = def(id) ?: return state
        val current = state.panels[id] ?: return state
        if (!panelDef.canMinimise || !current.open || current.minimised) return state
        return state.copy(
            panels = state.panels + (id to current.copy(minimised = true)),
        )
    }

    /** Un-minimise: restores the full size. */
    fun unminimisePanel(state: LpLayoutState, id: String): LpLayoutState {
        val current = state.panels[id] ?: return state
        if (!current.minimised) return state
        return state.copy(
            panels = state.panels + (id to current.copy(minimised = false)),
        )
    }

    /** Move a panel to a slot. A slot outside the panel's allowed set
     *  (including reserved TOP/BOTTOM for non-chat panels and BASE for
     *  anything but WORLD_3D) falls back to the panel's default slot —
     *  the model records the correction by using the default, never
     *  silently accepting the request (spec §3.1). WORLD_3D never moves. */
    fun movePanel(
        state: LpLayoutState, id: String, slot: LpDockSlot, stackIndex: Int,
    ): LpLayoutState {
        val panelDef = def(id) ?: return state
        val current = state.panels[id] ?: defaultPanelState(panelDef, state.geometry(), state.viewport)
        if (panelDef.id == "world_3d") return state
        val target = if (slot in panelDef.allowedSlots) slot else panelDef.defaultSlot
        val size = defaultSizeFor(panelDef.copy(defaultSlot = target), state.geometry())
        val rect = if (target == LpDockSlot.FLOATING) {
            current.floatRectDp?.let { clampFloatRect(it, state.viewport) }
                ?: centredFloatRect(size.first, size.second, state.viewport)
        } else {
            null
        }
        return state.copy(
            panels = state.panels + (id to current.copy(
                open = true, slot = target, widthDp = size.first,
                heightDp = size.second, floatRectDp = rect,
                stackIndex = stackIndex.coerceAtLeast(0),
                prevSlot = null, prevFloatRectDp = null,
            )),
        )
    }

    /** Float a panel at a rect (clamped to the viewport, V-O1-13). */
    fun floatPanel(state: LpLayoutState, id: String, rect: LpRect): LpLayoutState {
        val panelDef = def(id) ?: return state
        val current = state.panels[id] ?: defaultPanelState(panelDef, state.geometry(), state.viewport)
        if (!panelDef.canFloat || panelDef.id == "world_3d") return state
        val clamped = clampFloatRect(rect, state.viewport)
        return state.copy(
            panels = state.panels + (id to current.copy(
                open = true, slot = LpDockSlot.FLOATING,
                widthDp = clamped.widthDp, heightDp = clamped.heightDp,
                floatRectDp = clamped, prevSlot = null, prevFloatRectDp = null,
            )),
        )
    }

    /** Dock a panel: its floating rect is discarded on docking, never
     *  reused stale (V-O1-4). */
    fun dockPanel(state: LpLayoutState, id: String, slot: LpDockSlot): LpLayoutState {
        val panelDef = def(id) ?: return state
        if (panelDef.id == "world_3d") return state
        val target = if (slot in panelDef.allowedSlots && slot != LpDockSlot.FLOATING) {
            slot
        } else {
            panelDef.defaultSlot
        }
        val size = defaultSizeFor(panelDef.copy(defaultSlot = target), state.geometry())
        val current = state.panels[id] ?: defaultPanelState(panelDef, state.geometry(), state.viewport)
        return state.copy(
            panels = state.panels + (id to current.copy(
                open = true, slot = target, widthDp = size.first,
                heightDp = size.second, floatRectDp = null,
                prevSlot = null, prevFloatRectDp = null,
            )),
        )
    }

    /** Pack switch (D-O1-8): open panels stay open, floating rects are
     *  re-clamped, dock sizes re-derive from the new pack. Pack switch
     *  never closes a panel and never resets dock state. */
    fun applyPack(state: LpLayoutState, packKey: String): LpLayoutState {
        val key = resolvedPackKey(packKey)
        if (key == state.packKey) return state
        val geometry = geometryFor(key)
        val panels = state.panels.mapValues { (id, panelState) ->
            val panelDef = def(id) ?: return@mapValues panelState
            if (panelState.slot == LpDockSlot.FLOATING && panelState.floatRectDp != null) {
                val rect = clampFloatRect(panelState.floatRectDp, state.viewport)
                panelState.copy(
                    widthDp = rect.widthDp, heightDp = rect.heightDp,
                    floatRectDp = rect,
                )
            } else if (panelState.slot == LpDockSlot.LEFT || panelState.slot == LpDockSlot.RIGHT) {
                panelState.copy(widthDp = sideDockWidth(geometry))
            } else if (panelState.slot == LpDockSlot.BOTTOM) {
                panelState.copy(heightDp = geometry.chatBarHeightDp)
            } else {
                panelState
            }
        }
        return state.copy(packKey = key, panels = applyNarrowRulePanels(panels, state.viewport, geometry))
    }

    /** Zen toggle (spec §6): flips the flag only — the dock state is
     *  never mutated, so Zen off restores the exact pre-Zen state. */
    fun setZen(state: LpLayoutState, on: Boolean): LpLayoutState =
        if (state.zen == on) state else state.copy(zen = on)

    /** Panels actually visible right now: none in Zen, else every open
     *  panel except WORLD_3D (the base layer). */
    fun visiblePanels(state: LpLayoutState): List<LpPanelDef> {
        if (state.zen) return emptyList()
        return ALL_PANEL_DEFS.filter { panelDef ->
            panelDef.id != "world_3d" && (state.panels[panelDef.id]?.open == true)
        }
    }

    // ---- Geometry: rects + unobstructed fraction (spec §2) ----

    private fun LpLayoutState.geometry(): LpPackGeometry = geometryFor(packKey)

    /** Dock width for a side slot under the current pack, clamped to
     *  the pack's min/max. */
    fun dockWidth(state: LpLayoutState): Int =
        state.geometry().dockRailWidthDp.coerceIn(
            state.geometry().sideDockMinWidthDp,
            state.geometry().sideDockMaxWidthDp,
        )

    /** The on-screen rectangle of one visible panel, or null when it
     *  occupies no area (hidden, base layer, or Zen). Stacked side-dock
     *  panels split the available height equally after minimised
     *  panels take their 48-dp strips. */
    fun panelRect(state: LpLayoutState, panelDef: LpPanelDef): LpRect? {
        if (state.zen) return null
        val panelState = state.panels[panelDef.id] ?: return null
        if (!panelState.open) return null
        val geometry = state.geometry()
        val vp = state.viewport
        val topH = geometry.toolbarHeightDp
        val bottomH = geometry.chatBarHeightDp
        return when (panelState.slot) {
            LpDockSlot.BASE, LpDockSlot.HIDDEN -> null
            LpDockSlot.TOP -> LpRect(0, 0, vp.width, geometry.dockBarHeightDp)
            LpDockSlot.BOTTOM -> LpRect(
                0, vp.height - bottomH, vp.width,
                if (panelState.minimised) HEADER_STRIP_DP else bottomH,
            )
            LpDockSlot.LEFT, LpDockSlot.RIGHT -> {
                val width = dockWidth(state)
                val x = if (panelState.slot == LpDockSlot.LEFT) 0 else vp.width - width
                val siblings = sideStack(state, panelState.slot)
                val availH = (vp.height - topH - bottomH).coerceAtLeast(0)
                val minimisedCount = siblings.count { state.panels[it.id]?.minimised == true }
                val fullCount = (siblings.size - minimisedCount).coerceAtLeast(1)
                val fullH = ((availH - minimisedCount * HEADER_STRIP_DP) / fullCount)
                    .coerceAtLeast(HEADER_STRIP_DP)
                val y = if (panelState.minimised) {
                    topH + siblings.filter { state.panels[it.id]?.minimised == true }
                        .indexOf(panelDef) * HEADER_STRIP_DP
                } else {
                    val fullBefore = siblings.filter { state.panels[it.id]?.minimised == false }
                        .indexOf(panelDef)
                    topH + minimisedCount * HEADER_STRIP_DP + fullBefore * fullH
                }
                val h = if (panelState.minimised) HEADER_STRIP_DP else fullH
                LpRect(x, y, width, h)
            }
            LpDockSlot.FLOATING -> {
                val rect = panelState.floatRectDp
                    ?: centredFloatRect(panelState.widthDp, panelState.heightDp, vp)
                if (panelState.minimised) rect.copy(heightDp = HEADER_STRIP_DP) else rect
            }
        }
    }

    /** Open panels in a side dock, in stack order. */
    private fun sideStack(state: LpLayoutState, slot: LpDockSlot): List<LpPanelDef> =
        ALL_PANEL_DEFS.filter { panelDef ->
            val panelState = state.panels[panelDef.id]
            panelState != null && panelState.open && panelState.slot == slot
        }.sortedBy { state.panels[it.id]?.stackIndex ?: 0 }

    /** Reserved chrome rects (spec §2): the toolbar strip and the
     *  minimap corner always count as covered area. */
    fun chromeRects(state: LpLayoutState): List<LpRect> {
        if (state.zen) return emptyList()
        val geometry = state.geometry()
        val vp = state.viewport
        val minimap = geometry.minimapSizeDp
        return listOf(
            LpRect(0, 0, vp.width, geometry.toolbarHeightDp),
            LpRect(
                (vp.width - minimap).coerceAtLeast(0),
                (vp.height - geometry.chatBarHeightDp - minimap).coerceAtLeast(0),
                minimap, minimap,
            ),
        )
    }

    /** Exact union area of axis-aligned rects (x-slab sweep). */
    fun unionArea(rects: List<LpRect>): Long {
        if (rects.isEmpty()) return 0L
        val xs = rects.flatMap { listOf(it.xDp, it.xDp + it.widthDp) }
            .distinct().sorted()
        var area = 0L
        for (i in 0 until xs.size - 1) {
            val x0 = xs[i]
            val x1 = xs[i + 1]
            if (x1 <= x0) continue
            val slabWidth = (x1 - x0).toLong()
            val spans = rects.filter { it.xDp <= x0 && it.xDp + it.widthDp >= x1 }
                .map { it.yDp to it.yDp + it.heightDp }
                .sortedBy { it.first }
            var coveredY = 0L
            var curStart = Int.MIN_VALUE
            var curEnd = Int.MIN_VALUE
            for ((y0, y1) in spans) {
                if (y0 > curEnd) {
                    if (curEnd > Int.MIN_VALUE) coveredY += (curEnd - curStart).toLong()
                    curStart = y0
                    curEnd = y1
                } else if (y1 > curEnd) {
                    curEnd = y1
                }
            }
            if (curEnd > Int.MIN_VALUE) coveredY += (curEnd - curStart).toLong()
            area += slabWidth * coveredY
        }
        return area
    }

    /** Unobstructed fraction (spec §2): 1 minus the union area of all
     *  visible docked + floating panels and reserved chrome, clipped
     *  to the viewport, over the viewport area. 1.0 in Zen (the toggle
     *  itself is excluded as chrome below the measurement threshold,
     *  spec §6) and for a zero-size viewport. */
    fun unobstructedFraction(state: LpLayoutState): Float {
        if (state.zen) return 1.0f
        val vp = state.viewport
        val total = vp.width.toLong() * vp.height.toLong()
        if (total <= 0L) return 1.0f
        val rects = chromeRects(state) +
            ALL_PANEL_DEFS.mapNotNull { panelRect(state, it) }
        val covered = unionArea(rects).coerceAtMost(total)
        return 1.0f - covered.toFloat() / total.toFloat()
    }

    // ---- Narrow rule (spec §3.2) ----

    /** Narrow-viewport pass: side docks collapse to their minimum and
     *  panels that no longer fit move to FLOATING rather than clipping
     *  (spec §3.2). The trigger is the world floor: when both dock
     *  minima plus MIN_WORLD_WIDTH_DP exceed the viewport width, the
     *  RIGHT dock's panels float (LEFT keeps the people panels). */
    fun applyNarrowRule(state: LpLayoutState): LpLayoutState {
        if (viewportClass(state.viewport) == LpViewportClass.WIDE) return state
        val geometry = state.geometry()
        val dockW = geometry.sideDockMinWidthDp
        var panels = state.panels.mapValues { (id, panelState) ->
            val panelDef = def(id) ?: return@mapValues panelState
            if ((panelState.slot == LpDockSlot.LEFT || panelState.slot == LpDockSlot.RIGHT) &&
                panelState.open && panelDef.id != "world_3d"
            ) {
                panelState.copy(widthDp = dockW)
            } else {
                panelState
            }
        }
        val needsFloat =
            dockW + dockW + MIN_WORLD_WIDTH_DP > state.viewport.width
        if (needsFloat) {
            var cascade = 0
            panels = panels.mapValues { (id, panelState) ->
                val panelDef = def(id) ?: return@mapValues panelState
                if (panelState.slot == LpDockSlot.RIGHT && panelState.open &&
                    panelDef.id != "world_3d"
                ) {
                    val rect = defaultFloatingRectFor(
                        panelDef, geometry, state.viewport,
                    ).let {
                        it.copy(
                            xDp = (it.xDp + cascade * FLOAT_CASCADE_DP)
                                .coerceAtMost((state.viewport.width - it.widthDp).coerceAtLeast(0)),
                            yDp = (it.yDp + cascade * FLOAT_CASCADE_DP)
                                .coerceAtMost((state.viewport.height - it.heightDp).coerceAtLeast(0)),
                        )
                    }
                    cascade++
                    panelState.copy(
                        slot = LpDockSlot.FLOATING, floatRectDp = rect,
                        widthDp = rect.widthDp, heightDp = rect.heightDp,
                    )
                } else {
                    panelState
                }
            }
        }
        return state.copy(panels = panels)
    }

    private fun applyNarrowRulePanels(
        panels: Map<String, LpPanelState>, viewport: LpViewport, geometry: LpPackGeometry,
    ): Map<String, LpPanelState> {
        if (viewport.width >= NARROW_BREAKPOINT_DP) return panels
        val dockW = geometry.sideDockMinWidthDp
        var out = panels.mapValues { (id, panelState) ->
            if ((panelState.slot == LpDockSlot.LEFT || panelState.slot == LpDockSlot.RIGHT) &&
                panelState.open && id != "world_3d"
            ) {
                panelState.copy(widthDp = dockW)
            } else {
                panelState
            }
        }
        if (dockW + dockW + MIN_WORLD_WIDTH_DP > viewport.width) {
            var cascade = 0
            out = out.mapValues { (id, panelState) ->
                if (panelState.slot == LpDockSlot.RIGHT && panelState.open && id != "world_3d") {
                    val panelDef = def(id)
                    val rect = (if (panelDef != null) {
                        defaultFloatingRectFor(panelDef, geometry, viewport)
                    } else {
                        centredFloatRect(
                            geometry.floatingDefaultWidthDp,
                            geometry.floatingDefaultHeightDp, viewport,
                        )
                    }).let {
                        it.copy(
                            xDp = (it.xDp + cascade * FLOAT_CASCADE_DP)
                                .coerceAtMost((viewport.width - it.widthDp).coerceAtLeast(0)),
                            yDp = (it.yDp + cascade * FLOAT_CASCADE_DP)
                                .coerceAtMost((viewport.height - it.heightDp).coerceAtLeast(0)),
                        )
                    }
                    cascade++
                    panelState.copy(
                        slot = LpDockSlot.FLOATING, floatRectDp = rect,
                        widthDp = rect.widthDp, heightDp = rect.heightDp,
                    )
                } else {
                    panelState
                }
            }
        }
        return out
    }

    // ---- Validation (spec §8) ----

    /** Definition errors; empty = valid. Catches duplicate ids, a
     *  default slot outside the panel's allowed set, a panel claiming
     *  BASE other than WORLD_3D, a panel claiming TOP/BOTTOM other than
     *  CHAT (BOTTOM), and a missing geometry record for a pack key. */
    fun validate(state: LpLayoutState): List<String> {
        val errors = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (panelDef in REGISTRY) {
            if (!seen.add(panelDef.id)) errors += "duplicate panel id ${panelDef.id}"
            if (panelDef.defaultSlot !in panelDef.allowedSlots) {
                errors += "panel ${panelDef.id} default slot ${panelDef.defaultSlot} not in allowed slots"
            }
            if (panelDef.defaultSlot == LpDockSlot.BASE && panelDef.id != "world_3d") {
                errors += "panel ${panelDef.id} claims BASE (only WORLD_3D may)"
            }
            if ((panelDef.defaultSlot == LpDockSlot.TOP ||
                    panelDef.defaultSlot == LpDockSlot.BOTTOM) && panelDef.id != "chat"
            ) {
                errors += "panel ${panelDef.id} claims reserved slot ${panelDef.defaultSlot} (only CHAT may claim BOTTOM)"
            }
        }
        for (panelDef in REGISTRY) {
            if (panelDef.id == "world_3d") continue
            if (LpDockSlot.BASE in panelDef.allowedSlots) {
                errors += "panel ${panelDef.id} allows BASE"
            }
        }
        if (geometryFor(state.packKey).packKey != resolvedPackKey(state.packKey)) {
            errors += "no geometry for pack ${state.packKey}"
        }
        return errors
    }

    // ---- Persistence (spec §7) ----
    // Keys are namespaced per pack: layout.pack.<key>.panel.<id>.*.
    // O1-implementation extensions of the §7 schema (needed for a true
    // round-trip, V-O1-6): layout.panel.<id>.minimised,
    // layout.panel.<id>.prevSlot, layout.panel.<id>.prevFloatXdp /
    // .prevFloatYdp / .prevFloatWidthDp / .prevFloatHeightDp.

    fun toProperties(state: LpLayoutState): Map<String, String> {
        val out = mutableMapOf<String, String>()
        out["layout.schemaVersion"] = "1"
        out["layout.packKey"] = state.packKey
        out["layout.paletteKey"] = state.paletteKey
        out["layout.zen"] = state.zen.toString()
        // O7 D-O7-8: the viewport the state was saved at, so a load
        // never crushes a wide-monitor layout with the 880x560
        // placeholder (PcDockedSessionWindow.loadLayoutState reads
        // these back as the load viewport). Additive keys, schema
        // stays v1 — files written before O7 carry neither and load
        // exactly as today (fail-open).
        out["layout.viewportWidthDp"] = state.viewport.width.toString()
        out["layout.viewportHeightDp"] = state.viewport.height.toString()
        for ((id, panelState) in state.panels) {
            val prefix = "layout.pack.${state.packKey}.panel.$id"
            out["$prefix.open"] = panelState.open.toString()
            out["$prefix.slot"] = panelState.slot.name
            out["$prefix.widthDp"] = panelState.widthDp.toString()
            out["$prefix.heightDp"] = panelState.heightDp.toString()
            out["$prefix.stackIndex"] = panelState.stackIndex.toString()
            out["$prefix.minimised"] = panelState.minimised.toString()
            panelState.floatRectDp?.let { rect ->
                out["$prefix.floatXdp"] = rect.xDp.toString()
                out["$prefix.floatYdp"] = rect.yDp.toString()
                out["$prefix.floatWidthDp"] = rect.widthDp.toString()
                out["$prefix.floatHeightDp"] = rect.heightDp.toString()
            }
            panelState.prevSlot?.let { out["$prefix.prevSlot"] = it.name }
            panelState.prevFloatRectDp?.let { rect ->
                out["$prefix.prevFloatXdp"] = rect.xDp.toString()
                out["$prefix.prevFloatYdp"] = rect.yDp.toString()
                out["$prefix.prevFloatWidthDp"] = rect.widthDp.toString()
                out["$prefix.prevFloatHeightDp"] = rect.heightDp.toString()
            }
        }
        return out
    }

    /** Fail-open load (D-O1-9): a missing key takes the panel/pack
     *  default; an unknown panel id is dropped; an unknown slot falls
     *  back to the panel's default slot; an out-of-range size clamps
     *  to the pack's min/max; a corrupt file — or a schemaVersion newer
     *  than the code understands — loads whole-layout defaults.
     *  Loading never throws to the caller. */
    fun fromProperties(
        map: Map<String, String>, viewport: LpViewport,
        currentPaletteKey: String = "ink",
    ): LpLayoutState {
        return try {
            fromPropertiesOrDefaults(map, viewport, currentPaletteKey)
        } catch (_: Exception) {
            defaultState(PcLayoutPacks.DEFAULT.key, viewport)
        }
    }

    /** O5: load the NAMED pack's namespaced keys from a map that may
     *  hold several packs (the layout file after the O5 merge-save).
     *  Unlike [fromProperties] this never reads `layout.packKey` from
     *  the map — the caller names the pack, so a switch into lcars
     *  loads lcars' stored panels, not whatever pack was saved last
     *  (the pre-O5 loader read the file's top-level packKey and the
     *  pre-O5 save overwrote the file with one pack, so per-pack
     *  memory did not exist — D-O5-3 was unimplementable until this
     *  function + the merged save landed). Unknown key -> polished;
     *  schemaVersion > 1 -> the named pack's defaults; never throws. */
    fun fromPropertiesForPack(
        map: Map<String, String>, packKey: String, viewport: LpViewport,
        currentPaletteKey: String = "ink",
    ): LpLayoutState {
        return try {
            fromPropertiesOrDefaults(map, viewport, currentPaletteKey, packKeyOverride = packKey)
        } catch (_: Exception) {
            defaultState(resolvedPackKey(packKey), viewport)
        }
    }

    private fun fromPropertiesOrDefaults(
        map: Map<String, String>, viewport: LpViewport, currentPaletteKey: String,
        packKeyOverride: String? = null,
    ): LpLayoutState {
        val version = map["layout.schemaVersion"]?.toIntOrNull() ?: 1
        // O5: the forced pack resolves first, so the > 1 fallback is
        // that pack's defaults (not polished's) when a pack is named.
        val packKey = packKeyOverride?.let { resolvedPackKey(it) }
            ?: resolvedPackKey(map["layout.packKey"] ?: PcLayoutPacks.DEFAULT.key)
        if (version > 1) return defaultState(packKey, viewport)
        val paletteKey = resolvedPaletteKey(map["layout.paletteKey"], currentPaletteKey)
        val zen = map["layout.zen"]?.toBooleanStrictOrNull() ?: false
        val geometry = geometryFor(packKey)
        val panels = mutableMapOf<String, LpPanelState>()
        fun loadPanel(panelDef: LpPanelDef): LpPanelState {
            val prefix = "layout.pack.$packKey.panel.${panelDef.id}"
            val default = defaultPanelState(panelDef, geometry, viewport)
            if (panelDef.id == "world_3d") {
                return default
            }
            val open = map["$prefix.open"]?.toBooleanStrictOrNull() ?: default.open
            val slotRaw = map["$prefix.slot"]
            val slot = slotRaw?.let {
                runCatching { LpDockSlot.valueOf(it) }.getOrNull()
            } ?: panelDef.defaultSlot
            val slotOk = if (slot in panelDef.allowedSlots) slot else panelDef.defaultSlot
            val width = (map["$prefix.widthDp"]?.toIntOrNull() ?: default.widthDp)
                .coerceIn(0, viewport.width.coerceAtLeast(1))
            val height = (map["$prefix.heightDp"]?.toIntOrNull() ?: default.heightDp)
                .coerceIn(0, viewport.height.coerceAtLeast(1))
            val stackIndex = (map["$prefix.stackIndex"]?.toIntOrNull() ?: 0)
                .coerceAtLeast(0)
            val minimised = map["$prefix.minimised"]?.toBooleanStrictOrNull() ?: false
            // A closed panel carries no float rect (O1 V-O1-6 canonical
            // closed representation): without the open gate, a closed
            // panel whose def floats would load a centred rect the
            // default state does not have, breaking the persistence
            // round-trip (V-O2-9 garbage case).
            val floatRect = if (open && slotOk == LpDockSlot.FLOATING) {
                val fx = map["$prefix.floatXdp"]?.toIntOrNull()
                val fy = map["$prefix.floatYdp"]?.toIntOrNull()
                val fw = map["$prefix.floatWidthDp"]?.toIntOrNull()
                val fh = map["$prefix.floatHeightDp"]?.toIntOrNull()
                if (fx != null && fy != null && fw != null && fh != null) {
                    clampFloatRect(LpRect(fx, fy, fw, fh), viewport)
                } else {
                    defaultFloatingRectFor(panelDef, geometry, viewport)
                }
            } else {
                null
            }
            val prevSlot = map["$prefix.prevSlot"]?.let {
                runCatching { LpDockSlot.valueOf(it) }.getOrNull()
            }
            val prevFloat = run {
                val fx = map["$prefix.prevFloatXdp"]?.toIntOrNull()
                val fy = map["$prefix.prevFloatYdp"]?.toIntOrNull()
                val fw = map["$prefix.prevFloatWidthDp"]?.toIntOrNull()
                val fh = map["$prefix.prevFloatHeightDp"]?.toIntOrNull()
                if (fx != null && fy != null && fw != null && fh != null) {
                    LpRect(fx, fy, fw, fh)
                } else {
                    null
                }
            }
            return LpPanelState(
                open = open, slot = if (open) slotOk else LpDockSlot.HIDDEN,
                widthDp = width, heightDp = height, floatRectDp = floatRect,
                stackIndex = stackIndex, minimised = minimised,
                prevSlot = if (open) null else prevSlot,
                prevFloatRectDp = if (open) null else prevFloat,
            )
        }
        for (panelDef in REGISTRY) {
            panels[panelDef.id] = loadPanel(panelDef)
        }
        for (panelDef in CATALOG_EXTRA_DEFS) {
            val prefix = "layout.pack.$packKey.panel.${panelDef.id}."
            if (map.keys.any { it.startsWith(prefix) }) {
                panels[panelDef.id] = loadPanel(panelDef)
            }
        }
        val state = LpLayoutState(
            packKey = packKey, paletteKey = paletteKey, zen = zen,
            panels = panels, viewport = viewport,
        )
        return applyNarrowRule(state)
    }
}
