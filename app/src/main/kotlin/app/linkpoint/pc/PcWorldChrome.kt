package app.linkpoint.pc

/**
 * WorldScreen chrome, W5–W9 (mirror cycle 347 — Android a60b1d1c
 * "feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106, remote Linkpoint-Android head d7557524; the dispatch
 * half W1–W4 landed as cycle 346). This is the chrome/mounts half:
 * the compact essentials cockpit, the movement-pad style toggle,
 * the Cam/Hover bottom-end cluster, the drawer mounts, and the
 * chat-bar focus hand-off.
 *
 * Android sources, pinned at d7557524 (WorldScreen.kt blob
 * 005e1121, 2,179 lines; VirtualTouchJoystick.kt blob f45ae911;
 * WorldChatBar + ThemedToolChrome are the 4-new-packs piece and are
 * NOT this rework — only WorldChatBar's onMessageSent belongs to
 * W9 here):
 * - W5: top row is 4 calm essentials — Voice, Quick (mounts the
 *   cycle-344 QuickPrefs drawer), AO (label "AO · <slot shortLabel>",
 *   mounts the cycle-339 WorldAoDrawer), Tools — plus XR
 *   Recenter/Exit and contextual Stand/Beacon pills. Camera / Search
 *   / Photo / Gestures / Quick-Touch / RLVa move into a TOOLS_MENU
 *   drawer ("World Tools", FlowRow, TopStart, top 112 dp, max
 *   380 dp); Inspect 3D moves into it (developerMode only). The
 *   Zen toggle stands alone TopEnd.
 * - W6: BottomStart Box — JOYSTICK style mounts the virtual touch
 *   joystick (136 dp); otherwise the DPad column. A corner toggle
 *   swaps styles, resetting joystick state to NEUTRAL. Pad padding
 *   16 → 12 dp.
 * - W7: Cam/Hover collapse behind a "Cam" toggle (expand; closing
 *   Cam hides the hover popover); zoom ± / hover chip inside the
 *   expanded area; Fly chip + Up/Down only while flying; HUD scale
 *   only when a HUD is worn.
 * - W8: QUICK_PREFS → QuickPrefsDrawer, AO → WorldAoDrawer (both
 *   TopStart, top 112 dp, max 420 dp); TOOLS_MENU → the tools panel.
 * - W9: WorldChatBar gains onMessageSent — on send it clears focus
 *   and calls requestViewportFocus.
 *
 * Constants (WorldScreen.kt tail): STEP_NUDGE_MS 350,
 * STEP_TURN_RAD 0.28, KEY_TAP_PULSE_MS 160, KEY_TAP_TURN_RAD 0.08,
 * DPAD_HOLD_THRESHOLD_MS 220, CAMERA_ZOOM_STEP_METERS 1.4,
 * HUD_SCALE_STEP 0.15. The step constants already live in
 * [PcHudControls] (WorldInput.kt); this file owns only the
 * chrome-half numbers and re-pins the shared ones in the selftest
 * ([PcWorldChrome.CAMERA_ZOOM_STEP_METERS] is kept equal to
 * PcHudControls' by a selftest check — one value, two homes, the
 * check is the sync).
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The bridge is a Swing desktop app with no drawer model — its
 *   panels are tabs (docked: raisePanel; tabbed: select the tab).
 *   A "drawer mount" here is a toolbar chip (or menu entry) that
 *   raises the tab, through the docked registry ids in
 *   [PcWorldDrawerMounts]. The Android geometry (TopStart, top
 *   112 dp, max 420/380 dp) is recorded on each mount as the
 *   contract the WinUI 3 shell implements; the bridge raises the
 *   tab instead of sliding a drawer.
 * - The essentials row lives in the 3D view's toolbar (the bridge
 *   has no top-overlay row): Voice, Quick, AO, Tools, in Android's
 *   order. XR Recenter/Exit are ABSENT — the bridge has no XR
 *   runtime. The Stand pill is ABSENT — the bridge has no seated
 *   source (PcAoHost: isSeated is always false). The Beacon pill is
 *   ABSENT — the bridge has no beacon surface (the word "beacon"
 *   appears only in the minimap's corner-overlay comment). The Zen
 *   toggle already stands alone in the docked header (Main.kt,
 *   "ZEN" button beside DIRECTOR) — verified-already, not re-landed.
 * - The movement pad lives in the toolbar next to the view buttons
 *   (cycle 338), not at BottomStart — the bridge has no bottom
 *   overlay row. The W6 corner toggle is a toolbar button beside
 *   the pad. The DPad column is Settings-only on Windows (the
 *   bridge has no on-screen D-pad UI; the WinUI 3 shell owns it),
 *   so DPAD style hides the pad and changes nothing else.
 * - The W7 bottom-end cluster becomes a collapsible second toolbar
 *   row under the essentials row (the bridge's north region is a
 *   vertical stack): the "Cam" toggle sits in the essentials row
 *   and the expanded strip holds zoom ±, the hover chip, the HUD
 *   scale row, and the (hidden) fly row. Fly chip + Up/Down are
 *   built hidden — the bridge has no fly surface (TOGGLE_FLY has
 *   no bridge movement surface; QuickPrefs Flight is disabled;
 *   dispatch always passes fly=false), so isFlying is always false
 *   here and the row never shows. The hover chip is disabled with
 *   the base-gap reason (no setLocalHoverHeight in base f251ca87).
 * - W9: the chat composer lives in Main (sayField/sayButton);
 *   onMessageSent is Main's send-path hook: on send it clears the
 *   composer focus and calls View3DPanel.requestViewportFocus
 *   (cycle-346 W3 helper). Bridge panels are tabs, not modals, so
 *   the overlay-close call site still belongs to the WinUI 3
 *   shell — there is no close event to hook in the bridge.
 * - FORWARD/BACK: untouched by this cycle — W/S + arrows still
 *   move only the orbit camera; avatar forward/back stays
 *   joystick-only. The keyboard→avatar mount is still the open
 *   product decision from cycle 346, NOT made here.
 *
 * This file is the pure half only (no Swing, no AppConfig, no other
 * bridge file) so it compiles standalone — View3DPanel.kt holds the
 * Swing half. Shell code is UNVERIFIED-ON-WINDOWS until Joe runs
 * it on his PC.
 */

/** One of Android's three WorldScreen drawers (W8 mount targets). */
enum class PcWorldDrawerId(
    /** Android mount geometry: drawers anchor TopStart at this offset. */
    val topOffsetDp: Int,
    /** Android mount geometry: drawer max height (Quick/AO 420 dp, Tools 380 dp). */
    val maxHeightDp: Int,
    /** The bridge docked-panel registry id raised for this drawer, or null when the drawer is a menu, not a panel. */
    val dockedRegistryId: String?,
    /** The tabbed-mode tab title raised for this drawer, or null when the drawer is a menu. */
    val tabTitle: String?,
) {
    QUICK_PREFS(112, 420, "quick_prefs", "Quick-Prefs"),
    AO(112, 420, "ao_client", "AO — client-side"),
    TOOLS_MENU(112, 380, null, null),
}

/** The W8 drawer mounts, as the bridge raises them (see the file KDoc). */
object PcWorldDrawerMounts {
    /** The mount descriptor for [id] — the Android geometry plus the bridge raise target. */
    fun mountFor(id: PcWorldDrawerId): PcWorldDrawerId = id

    /** All three mounts, in Android's W8 order. */
    fun all(): List<PcWorldDrawerId> = PcWorldDrawerId.entries.toList()
}

/** One essentials-cockpit chip (W5), in Android's top-row order. */
enum class PcEssentialChip(val label: String) {
    VOICE("Voice"),
    QUICK("Quick"),
    AO("AO"),
    TOOLS("Tools"),
}

/**
 * Which W5 cockpit pieces exist on Windows (the honest
 * availability table — absent pieces are absent, never faked).
 */
data class PcCockpitAvailability(
    /** Voice chip: raises the Voice tab (registry "voice"). */
    val voice: Boolean = true,
    /** Quick chip: raises the Quick-Prefs tab (cycle 344). */
    val quick: Boolean = true,
    /** AO chip: raises the AO tab (cycle 339), label "AO · <slot>". */
    val ao: Boolean = true,
    /** Tools chip: opens the TOOLS_MENU (this cycle). */
    val tools: Boolean = true,
    /** XR Recenter/Exit: the bridge has no XR runtime. */
    val xrRecenterExit: Boolean = false,
    /** Stand pill: the bridge has no seated source (isSeated is always false). */
    val standPillKnown: Boolean = false,
    /** Beacon pill: the bridge has no beacon surface. */
    val beaconPill: Boolean = false,
    /** Zen toggle: stands alone in the docked header (Main.kt) — verified-already. */
    val zenStandalone: Boolean = true,
) {
    companion object {
        /** The bridge's availability, as shipped this cycle. */
        val WINDOWS = PcCockpitAvailability()
    }

    /** The chips shown in the essentials row, in Android's order. */
    fun visibleEssentials(): List<PcEssentialChip> = buildList {
        if (voice) add(PcEssentialChip.VOICE)
        if (quick) add(PcEssentialChip.QUICK)
        if (ao) add(PcEssentialChip.AO)
        if (tools) add(PcEssentialChip.TOOLS)
    }

    /**
     * The Stand pill shows only when seated AND the seated state is
     * known — on the bridge the state is never known, so it never
     * shows (never a stale pill).
     */
    fun standPillVisible(isSeated: Boolean): Boolean = standPillKnown && isSeated

    /** The Beacon pill never shows on the bridge (no beacon surface). */
    fun beaconPillVisible(): Boolean = beaconPill
}

/**
 * The W7 Cam/Hover bottom-end cluster state (Android's
 * `world_cam_controls_toggle` + AnimatedVisibility expand).
 */
class PcCamClusterState {
    /** True while the Cam toggle has the cluster expanded. */
    var camExpanded: Boolean = false
        private set

    /**
     * True while the hover popover is showing. It lives inside the
     * expanded area, so closing Cam hides it — the toggle enforces
     * that here, not in the panel.
     */
    var hoverPopoverVisible: Boolean = false
        private set

    /** Flip the Cam toggle; closing Cam always hides the hover popover. */
    fun toggleCam() {
        camExpanded = !camExpanded
        if (!camExpanded) hoverPopoverVisible = false
    }

    /** Open the hover popover (only meaningful while expanded). */
    fun showHoverPopover() {
        if (camExpanded) hoverPopoverVisible = true
    }

    /** Hide the hover popover without collapsing Cam. */
    fun hideHoverPopover() {
        hoverPopoverVisible = false
    }

    /**
     * The Fly chip + Up/Down show only while flying (Android W7).
     * The bridge never flies (no fly surface), so this is always
     * false here — the row is built hidden and the rule is tested,
     * not faked.
     */
    fun flyVisible(isFlying: Boolean): Boolean = isFlying

    /** The HUD scale row shows only when a HUD is worn. */
    fun hudScaleVisible(hudWorn: Boolean): Boolean = hudWorn

    companion object {
        /**
         * One zoom-button tap moves the camera this far, metres
         * (Android CAMERA_ZOOM_STEP_METERS = 1.4f — kept equal to
         * PcHudControls.CAMERA_ZOOM_STEP_METERS by a selftest check).
         */
        const val CAMERA_ZOOM_STEP_METERS = 1.4f

        /** OrbitCamera distance clamp, metres (matches zoomBy's [1.5, 500]). */
        const val CAMERA_DISTANCE_MIN_M = 1.5f
        const val CAMERA_DISTANCE_MAX_M = 500f

        /**
         * The camera distance after one zoom tap: in shortens by
         * [CAMERA_ZOOM_STEP_METERS], out lengthens by it, clamped
         * to the orbit camera's [1.5, 500] m range.
         */
        fun zoomStepDistance(distance: Float, zoomIn: Boolean): Float =
            (distance + if (zoomIn) -CAMERA_ZOOM_STEP_METERS else CAMERA_ZOOM_STEP_METERS)
                .coerceIn(CAMERA_DISTANCE_MIN_M, CAMERA_DISTANCE_MAX_M)
    }
}

/**
 * The W6 movement-pad style toggle (Android's corner toggle,
 * `world_movement_style_toggle`, Gamepad/ControlCamera icons).
 */
object PcMovementPad {
    /**
     * Pad padding, px (Android pad padding 16 → 12 dp this rework;
     * Windows dp ≈ px at 96 DPI — the wrap around the joystick
     * panel carries 12 px insets).
     */
    const val PAD_PADDING_PX = 12

    /** The style the corner toggle switches to (DPAD ↔ JOYSTICK). */
    fun nextStyle(current: PcMovementControlStyle): PcMovementControlStyle =
        if (current == PcMovementControlStyle.JOYSTICK) PcMovementControlStyle.DPAD
        else PcMovementControlStyle.JOYSTICK

    /**
     * Whether applying a style change resets the joystick state to
     * NEUTRAL. ALWAYS true — the cycle-346 §10.5 stale-stick fix:
     * Android's corner toggle resets, but its QuickPrefs path did
     * not, so a stick touch active across a JOYSTICK→DPAD flip kept
     * driving. On Windows every style application (corner toggle,
     * QuickPrefs, Settings — and a mode-only change) resets first,
     * in both directions, before the new style applies.
     */
    fun styleChangeResetsJoystick(
        @Suppress("UNUSED_PARAMETER") from: PcMovementControlStyle,
        @Suppress("UNUSED_PARAMETER") to: PcMovementControlStyle,
    ): Boolean = true

    /** The joystick state after a style-change reset: NEUTRAL. */
    fun resetState(): PcTouchJoystickState = PcTouchJoystickState.NEUTRAL
}

/** One TOOLS_MENU entry (W5 — Android's "World Tools" drawer). */
data class PcToolsMenuEntry(
    val id: String,
    val label: String,
    /** The bridge docked-panel registry id raised for this entry, or null when the entry has no panel. */
    val dockedRegistryId: String?,
    /** The tabbed-mode tab title raised for this entry, or null when the entry has no panel. */
    val tabTitle: String?,
    /** False when the entry is shown disabled with [disabledReason]. */
    val enabled: Boolean,
    /** Why a disabled entry is disabled (null when enabled). */
    val disabledReason: String? = null,
    /** True when the entry shows only in developer mode (Android: Inspect 3D). */
    val developerOnly: Boolean = false,
)

/**
 * The W5 TOOLS_MENU contents, Windows-shaped: Camera / Search /
 * Photo / Gestures / Quick-Touch / RLVa / Inspect 3D (developerMode
 * only). Gestures live in the bridge's Text mode tab (the
 * object/landmark/gesture verb UI); Quick-Touch has no bridge
 * surface (the pad style toggle is the corner button + Settings);
 * RLVa has no panel (its gate is a check hook in Omnifilter /
 * Director only); Inspect 3D has no developer mode on Windows yet.
 */
object PcWorldToolsMenu {
    /** The bridge has no developer mode — Inspect 3D is always hidden here. */
    const val DEVELOPER_MODE = false

    fun entries(developerMode: Boolean = DEVELOPER_MODE): List<PcToolsMenuEntry> = buildList {
        add(PcToolsMenuEntry("camera", "Camera", "camera", "Camera", enabled = true))
        add(PcToolsMenuEntry("search", "Search", "search", "Search", enabled = true))
        add(PcToolsMenuEntry("snapshot", "Snapshot", "snapshot", "Snapshot", enabled = true))
        add(PcToolsMenuEntry("photo", "Photo", "photo_tools", "Photo tools", enabled = true))
        add(PcToolsMenuEntry("my_environments", "My Environments", "my_environments", "My Environments", enabled = true))
        add(PcToolsMenuEntry("eep_studio", "EEP Studio", "eep_studio", "EEP Studio", enabled = true))
        add(PcToolsMenuEntry("gestures", "Gestures", "text_mode", "Text mode", enabled = true))
        add(
            PcToolsMenuEntry(
                "quick_touch", "Quick-Touch", null, null, enabled = false,
                disabledReason = "No quick-touch surface on Windows — the pad style toggle is the corner button + Settings Movement.",
            ),
        )
        add(
            PcToolsMenuEntry(
                "rlva", "RLVa", "rlva", "RLVa", enabled = true,
            ),
        )
        if (developerMode) {
            add(
                PcToolsMenuEntry(
                    "inspect_3d", "Inspect 3D", null, null, enabled = true, developerOnly = true,
                ),
            )
        }
    }
}

/**
 * The W9 chat-bar focus contract (Android WorldChatBar
 * `onMessageSent: () -> Unit`): on send, the composer clears its
 * focus FIRST and then the viewport takes focus back — in this
 * order, so a focused composer never swallows the next WASD press
 * and the viewport never steals focus from a live text field. The
 * hook lives in Main.say(); this list pins the order for the
 * selftest. The cycle-346 W3 helper (View3DPanel
 * .requestViewportFocus) is the second step; the overlay-close call
 * site still belongs to the WinUI 3 shell (bridge panels are tabs,
 * not modals).
 */
object PcChatBarFocus {
    /** The onMessageSent steps, in order. */
    val MESSAGE_SENT_FOCUS_STEPS: List<String> = listOf("clearComposerFocus", "requestViewportFocus")
}

/** 3D viewport toolbar shortcut descriptor for the dockable Avatar Health panel. */
object PcWorldAvatarHealthShortcut {
    const val CHIP_ID: String = "world_avatar_health_chip"
    const val PANEL_ID: String = "avatar_health"
    const val LABEL: String = "Avatar Health"
}
