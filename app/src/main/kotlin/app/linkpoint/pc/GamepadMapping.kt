package app.linkpoint.pc

import app.linkpoint.core.input.GameControlButton

/**
 * Gamepad controller mapping visualizer — the Windows bridge mirror of
 * Linkpoint-Android remote main `738b1860` ("feat: add gamepad
 * controller mapping visualizer", 2026-12-03, mirror cycle 123).
 * Android files: `WorldInput.kt` (gamepad model), `ControllerMappingDiagram.kt`
 * (Canvas diagram + preset chips + rebind dialog), `ControlsSettingsScreen.kt`
 * (wiring), `MoreScreens.kt` (entry point), `GamepadVisualMappingTest.kt`
 * (vectors). This file is the pure model half; the Swing diagram lives in
 * [GamepadMappingDiagram.kt]; the Settings wiring + SelfTest hookup are
 * the follow-up in `winui/mirror123-windows-followup.md` (the Windows
 * loop's O2 session owns Main.kt / SelfTest.kt / AppConfig.kt right now
 * — this leg does not touch them).
 *
 * WINDOWS TRANSLATION (never a copy of the Android input values):
 * - Android identifies a physical button by an Android `KeyEvent`
 *   key code (BUTTON_A = 96 …). Those numbers MUST NEVER appear as
 *   Windows input values (the bridge's mirror-78 `g.` table carries
 *   them verbatim for file-format parity only, and is stored, never
 *   actuated). This model identifies a physical button by the
 *   linkpoint-base canonical [GameControlButton] (SOUTH/EAST/WEST/
 *   NORTH/shoulders/D-pad/SELECT/START/sticks — the shared vocabulary
 *   the core already actuates through GameControl, cycle 56) plus a
 *   [PcGamepadButtonId.Trigger] for the two analog triggers.
 * - XInput has no button bits for LT/RT: they are analog bytes
 *   (`bLeftTrigger`/`bRightTrigger`, 0..255). A trigger binding in
 *   this model means "the action fires when that trigger passes
 *   [TRIGGER_PRESS_THRESHOLD]" — the thresholding lives in
 *   [xinputFrameToLiveState]; the actuation lives in
 *   [GameControlBridge.feedFrame] (mirror cycle 126, §4: hold
 *   actions ZOOM_IN/ZOOM_OUT drive a zoom delta from the trigger
 *   magnitude, one-shot actions fire on the rising edge, and a
 *   bound trigger's axis is zeroed in the core feed so the core
 *   never also flies/booms on it).
 * - The presets, the rebind/unbind semantics, the left-stick modes
 *   and the serialization shape are the Android behaviour by meaning:
 *   SL_STANDARD + SL_CAMERA_ORBIT with the same action→button
 *   assignments, `withGamepadButtonMapped` (reassign clears the
 *   previous owner; null unbinds), a custom config matching no
 *   preset, and a preset + left-stick-mode round-trip through the
 *   `v=2` line format (`g2.<ACTION>=<BUTTON-NAME|0>`).
 * - The action set is [PcWorldAction] (WorldInput.kt, mirror 78) —
 *   the same 24 bindable actions, by meaning. No second action enum.
 *
 * LIVE TELEMETRY (Android's `visualMapperActive` + `gamepadLive`):
 * [PcGamepadMapperSession] holds the diagram's live state. While the
 * mapper is active, XInput frames update the pressed set and the
 * last-pressed button and are consumed as telemetry — the world never
 * acts on them (Android's `dispatchKeyDirect` returns false while the
 * mapper is active). Deactivating the mapper clears the live state.
 * The session is fed from [GameControlBridge]'s poll loop by the
 * follow-up wiring; it never polls hardware itself.
 *
 * UNVERIFIED-ON-WINDOWS: no live controller leg has run on a PC —
 * the XInput DLL, the trigger-threshold actuation and the WinUI 3
 * shell rendering are all pending Joe-run proof (see the follow-up
 * doc). Everything here is verified by the pure checks in
 * [PcGamepadMappingChecks] + the diagram checks in
 * GamepadMappingDiagram.kt, run headless from a scratch main.
 */

/** How the physical game controller's left stick horizontal axis behaves. */
enum class PcLeftStickMode(val label: String, val summary: String) {
    SL_STRAFE("Twin-Stick (Move & Strafe)", "Left stick moves & strafes; Right stick rotates camera"),
    SL_TURN("SL Classic (Move & Turn)", "Left stick moves & turns like W/A/S/D; Right stick orbits camera"),
}

/** Visual layout zone on the interactive physical controller diagram. */
enum class PcGamepadZone {
    SHOULDERS,
    DPAD,
    FACE,
    CENTER,
    STICKS,
}

/** Which analog trigger of the pair a trigger binding refers to. */
enum class PcTriggerSide { LEFT, RIGHT }

/**
 * One physical gamepad control, in Windows-native identity.
 * [Canonical] is a core [GameControlButton] (the 14 digital controls:
 * face, shoulders, D-pad, Select/Start, stick clicks). [Trigger] is
 * one analog trigger — XInput reports no button bit for it, so it is
 * a threshold binding, not a bit ([TRIGGER_PRESS_THRESHOLD]).
 */
sealed class PcGamepadButtonId {
    abstract val wireName: String
    abstract val displayLabel: String

    data class Canonical(val button: GameControlButton) : PcGamepadButtonId() {
        override val wireName: String get() = button.name
        override val displayLabel: String get() = when (button) {
            GameControlButton.SOUTH -> "Pad A"
            GameControlButton.EAST -> "Pad B"
            GameControlButton.WEST -> "Pad X"
            GameControlButton.NORTH -> "Pad Y"
            GameControlButton.LEFT_SHOULDER -> "L1 / LB"
            GameControlButton.RIGHT_SHOULDER -> "R1 / RB"
            GameControlButton.LEFT_STICK -> "L3 (Left Stick)"
            GameControlButton.RIGHT_STICK -> "R3 (Right Stick)"
            GameControlButton.START -> "Start / Menu"
            GameControlButton.SELECT -> "Select / View"
            GameControlButton.DPAD_UP -> "D-Pad Up"
            GameControlButton.DPAD_DOWN -> "D-Pad Down"
            GameControlButton.DPAD_LEFT -> "D-Pad Left"
            GameControlButton.DPAD_RIGHT -> "D-Pad Right"
            else -> button.name
        }
    }

    data class Trigger(val side: PcTriggerSide) : PcGamepadButtonId() {
        override val wireName: String get() = if (side == PcTriggerSide.LEFT) "LEFT_TRIGGER" else "RIGHT_TRIGGER"
        override val displayLabel: String get() = if (side == PcTriggerSide.LEFT) "L2 / LT" else "R2 / RT"
    }

    companion object {
        /** Parse a `v=2` wire name, or null for anything unknown (fail-safe: unbound). */
        fun parse(wireName: String): PcGamepadButtonId? = when (wireName) {
            "LEFT_TRIGGER" -> Trigger(PcTriggerSide.LEFT)
            "RIGHT_TRIGGER" -> Trigger(PcTriggerSide.RIGHT)
            else -> runCatching { Canonical(GameControlButton.valueOf(wireName)) }.getOrNull()
        }

        /** Every wire name this format can carry (the Android-code exclusion check). */
        val ALL_WIRE_NAMES: Set<String> =
            GameControlButton.entries.map { it.name }.toSet() + setOf("LEFT_TRIGGER", "RIGHT_TRIGGER")
    }
}

/** The trigger deflection (0..1) at which a trigger counts as pressed for mapping purposes. */
const val TRIGGER_PRESS_THRESHOLD: Float = 0.5f

/** Metadata for a physical game controller button displayed in the visual mapper. */
data class PcGamepadButtonSpec(
    val id: PcGamepadButtonId,
    val shortGlyph: String,
    val fullName: String,
    val zone: PcGamepadZone,
    val secondLifeHint: String,
    /** The XInput `wButtons` bit (XInputButtons.*), or null for the analog triggers. */
    val xinputBit: Int?,
    /** Which analog trigger this is, or null for the digital controls. */
    val xinputTrigger: PcTriggerSide?,
)

/** Ordered physical gamepad buttons rendered in the visual mapper (Android's catalog, by meaning). */
object PcGamepadButtonCatalog {
    val ALL_BUTTONS: List<PcGamepadButtonSpec> = listOf(
        PcGamepadButtonSpec(PcGamepadButtonId.Trigger(PcTriggerSide.LEFT), "LT", "Left Trigger (L2 / LT)", PcGamepadZone.SHOULDERS, "SL Zoom Out", null, PcTriggerSide.LEFT),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.LEFT_SHOULDER), "LB", "Left Bumper (L1 / LB)", PcGamepadZone.SHOULDERS, "SL Voice Mic", XInputButtons.LEFT_SHOULDER, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.RIGHT_SHOULDER), "RB", "Right Bumper (R1 / RB)", PcGamepadZone.SHOULDERS, "SL Mouselook", XInputButtons.RIGHT_SHOULDER, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT), "RT", "Right Trigger (R2 / RT)", PcGamepadZone.SHOULDERS, "SL Zoom In", null, PcTriggerSide.RIGHT),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP), "▲", "D-Pad Up", PcGamepadZone.DPAD, "SL Move Forward", XInputButtons.DPAD_UP, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.DPAD_DOWN), "▼", "D-Pad Down", PcGamepadZone.DPAD, "SL Move Back", XInputButtons.DPAD_DOWN, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT), "◀", "D-Pad Left", PcGamepadZone.DPAD, "SL Turn Left", XInputButtons.DPAD_LEFT, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT), "▶", "D-Pad Right", PcGamepadZone.DPAD, "SL Turn Right", XInputButtons.DPAD_RIGHT, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.NORTH), "Y", "Y / Triangle", PcGamepadZone.FACE, "SL Toggle Fly", XInputButtons.Y, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.WEST), "X", "X / Square", PcGamepadZone.FACE, "SL Interact", XInputButtons.X, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.EAST), "B", "B / Circle", PcGamepadZone.FACE, "SL Crouch / Fly Down", XInputButtons.B, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.SOUTH), "A", "A / Cross", PcGamepadZone.FACE, "SL Jump / Fly Up", XInputButtons.A, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.SELECT), "View", "Select / View", PcGamepadZone.CENTER, "SL Hide HUD", XInputButtons.BACK, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.START), "Menu", "Start / Menu", PcGamepadZone.CENTER, "SL Quick Menu", XInputButtons.START, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.LEFT_STICK), "L3", "Left Stick Click (L3)", PcGamepadZone.STICKS, "SL Always Run", XInputButtons.LEFT_THUMB, null),
        PcGamepadButtonSpec(PcGamepadButtonId.Canonical(GameControlButton.RIGHT_STICK), "R3", "Right Stick Click (R3)", PcGamepadZone.STICKS, "SL Reset Camera", XInputButtons.RIGHT_THUMB, null),
    )

    fun byId(id: PcGamepadButtonId): PcGamepadButtonSpec? = ALL_BUTTONS.firstOrNull { it.id == id }
}

/** Standard physical game controller layout presets aligned with Second Life defaults. */
enum class PcGamepadPreset(
    val label: String,
    val summary: String,
    val bindings: Map<PcWorldAction, PcGamepadButtonId>,
    val leftStickMode: PcLeftStickMode,
) {
    SL_STANDARD(
        label = "SL Standard",
        summary = "Twin-stick movement & camera rotation, A Jump, B Crouch, X Interact, Y Fly, LT/RT Zoom, D-Pad Move",
        bindings = mapOf(
            PcWorldAction.JUMP_FLY_UP to PcGamepadButtonId.Canonical(GameControlButton.SOUTH),
            PcWorldAction.CROUCH_FLY_DOWN to PcGamepadButtonId.Canonical(GameControlButton.EAST),
            PcWorldAction.INTERACT_RETICLE to PcGamepadButtonId.Canonical(GameControlButton.WEST),
            PcWorldAction.TOGGLE_FLY to PcGamepadButtonId.Canonical(GameControlButton.NORTH),
            PcWorldAction.TOGGLE_VOICE_MUTE to PcGamepadButtonId.Canonical(GameControlButton.LEFT_SHOULDER),
            PcWorldAction.TOGGLE_MOUSELOOK to PcGamepadButtonId.Canonical(GameControlButton.RIGHT_SHOULDER),
            PcWorldAction.ZOOM_OUT to PcGamepadButtonId.Trigger(PcTriggerSide.LEFT),
            PcWorldAction.ZOOM_IN to PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT),
            PcWorldAction.TOGGLE_RUN to PcGamepadButtonId.Canonical(GameControlButton.LEFT_STICK),
            PcWorldAction.RESET_CAMERA to PcGamepadButtonId.Canonical(GameControlButton.RIGHT_STICK),
            PcWorldAction.MOVE_FORWARD to PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP),
            PcWorldAction.MOVE_BACKWARD to PcGamepadButtonId.Canonical(GameControlButton.DPAD_DOWN),
            PcWorldAction.TURN_LEFT to PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT),
            PcWorldAction.TURN_RIGHT to PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT),
            PcWorldAction.OPEN_QUICK_MENU to PcGamepadButtonId.Canonical(GameControlButton.START),
            PcWorldAction.TOGGLE_HUD to PcGamepadButtonId.Canonical(GameControlButton.SELECT),
        ),
        leftStickMode = PcLeftStickMode.SL_STRAFE,
    ),
    SL_CAMERA_ORBIT(
        label = "SL Camera & Flycam",
        summary = "Left stick Move & Turn, D-Pad Camera Orbit, LT/RT Zoom, LB Sit/Stand, RB Mouselook, R3 Reset Camera",
        bindings = mapOf(
            PcWorldAction.JUMP_FLY_UP to PcGamepadButtonId.Canonical(GameControlButton.SOUTH),
            PcWorldAction.CROUCH_FLY_DOWN to PcGamepadButtonId.Canonical(GameControlButton.EAST),
            PcWorldAction.INTERACT_RETICLE to PcGamepadButtonId.Canonical(GameControlButton.WEST),
            PcWorldAction.TOGGLE_FLY to PcGamepadButtonId.Canonical(GameControlButton.NORTH),
            PcWorldAction.SIT_OR_STAND to PcGamepadButtonId.Canonical(GameControlButton.LEFT_SHOULDER),
            PcWorldAction.TOGGLE_MOUSELOOK to PcGamepadButtonId.Canonical(GameControlButton.RIGHT_SHOULDER),
            PcWorldAction.ZOOM_OUT to PcGamepadButtonId.Trigger(PcTriggerSide.LEFT),
            PcWorldAction.ZOOM_IN to PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT),
            PcWorldAction.TOGGLE_RUN to PcGamepadButtonId.Canonical(GameControlButton.LEFT_STICK),
            PcWorldAction.RESET_CAMERA to PcGamepadButtonId.Canonical(GameControlButton.RIGHT_STICK),
            PcWorldAction.ORBIT_UP to PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP),
            PcWorldAction.ORBIT_DOWN to PcGamepadButtonId.Canonical(GameControlButton.DPAD_DOWN),
            PcWorldAction.ORBIT_LEFT to PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT),
            PcWorldAction.ORBIT_RIGHT to PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT),
            PcWorldAction.OPEN_QUICK_MENU to PcGamepadButtonId.Canonical(GameControlButton.START),
            PcWorldAction.TOGGLE_HUD to PcGamepadButtonId.Canonical(GameControlButton.SELECT),
        ),
        leftStickMode = PcLeftStickMode.SL_TURN,
    ),
}

/** Live controller button & stick telemetry used by the visual mapper in Settings. */
data class PcGamepadLiveState(
    val pressedButtons: Set<PcGamepadButtonId> = emptySet(),
    val leftStickX: Float = 0f,
    val leftStickY: Float = 0f,
    val rightStickX: Float = 0f,
    val rightStickY: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val lastButton: PcGamepadButtonId? = null,
)

/**
 * One XInput frame → mapper live state. Digital buttons come from
 * [xinputButtonsToCanonical] (GameControl.kt); the triggers count as
 * pressed past [TRIGGER_PRESS_THRESHOLD]; sticks reuse the core's
 * SDL-convention normalisation (stick-up negative). [lastButton] is
 * the newest pressed control in catalog order, or null when nothing
 * is pressed. Pure; covered by [PcGamepadMappingChecks].
 */
fun xinputFrameToLiveState(frame: XInputFrame, previous: PcGamepadLiveState = PcGamepadLiveState()): PcGamepadLiveState {
    val canonical = xinputFrameToCanonical(frame)
    val pressed = HashSet<PcGamepadButtonId>()
    for (button in canonical.buttons) pressed += PcGamepadButtonId.Canonical(button)
    val lt = (frame.leftTrigger / 255f).coerceIn(0f, 1f)
    val rt = (frame.rightTrigger / 255f).coerceIn(0f, 1f)
    if (lt >= TRIGGER_PRESS_THRESHOLD) pressed += PcGamepadButtonId.Trigger(PcTriggerSide.LEFT)
    if (rt >= TRIGGER_PRESS_THRESHOLD) pressed += PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT)
    val last = PcGamepadButtonCatalog.ALL_BUTTONS.firstOrNull { it.id in pressed }?.id
        ?: previous.lastButton?.takeIf { it in pressed }
    return PcGamepadLiveState(
        pressedButtons = pressed,
        leftStickX = canonical.axes[0],
        leftStickY = canonical.axes[1],
        rightStickX = canonical.axes[2],
        rightStickY = canonical.axes[3],
        leftTrigger = lt,
        rightTrigger = rt,
        lastButton = last,
    )
}

/**
 * The editable gamepad mapping: physical-button bindings per world
 * action + the left-stick mode + the enable flag. This is the
 * Windows-native mapping model — it is NOT the mirror-78 `g.` table
 * (Android codes, stored-only, never actuated): this model's wire
 * values are canonical [GameControlButton] names and
 * `LEFT_TRIGGER` / `RIGHT_TRIGGER`, and it is the model the diagram
 * edits and the follow-up wiring persists (AppConfig) and actuates
 * (GameControlBridge / WinUI shell).
 */
data class PcGamepadMappingConfig(
    /** Physical button per action; absent = unbound. */
    val gamepadBindings: Map<PcWorldAction, PcGamepadButtonId> = DEFAULT_GAMEPAD_BUTTONS,
    val leftStickMode: PcLeftStickMode = PcLeftStickMode.SL_STRAFE,
    val gamepadEnabled: Boolean = true,
) {
    /** Find any OTHER action already bound to [buttonId]. */
    fun findGamepadConflict(action: PcWorldAction, buttonId: PcGamepadButtonId): PcWorldAction? =
        gamepadBindings.entries.firstOrNull { (act, id) -> act != action && id == buttonId }?.key

    /** Reverse lookup: which [PcWorldAction] is currently bound to [buttonId], or null. */
    fun actionForGamepadButton(buttonId: PcGamepadButtonId): PcWorldAction? =
        gamepadBindings.entries.firstOrNull { it.value == buttonId }?.key

    /** Which built-in [PcGamepadPreset] exactly matches the current bindings + stick mode, if any. */
    fun matchingGamepadPreset(): PcGamepadPreset? =
        PcGamepadPreset.entries.firstOrNull { preset ->
            leftStickMode == preset.leftStickMode &&
                PcWorldAction.entries.all { act -> gamepadBindings[act] == preset.bindings[act] }
        }

    /** Bind [action] to [buttonId] (null = unbind), clearing any previous owner of the button. */
    fun withGamepadBinding(action: PcWorldAction, buttonId: PcGamepadButtonId?, replaceConflict: Boolean = true): PcGamepadMappingConfig {
        val updated = gamepadBindings.toMutableMap()
        if (buttonId != null && replaceConflict) {
            for ((act, id) in updated.entries.toList()) {
                if (act != action && id == buttonId) updated.remove(act)
            }
        }
        if (buttonId == null) updated.remove(action) else updated[action] = buttonId
        return copy(gamepadBindings = updated)
    }

    /** Bind physical [buttonId] to [newAction], clearing any previous binding on [buttonId]. */
    fun withGamepadButtonMapped(buttonId: PcGamepadButtonId, newAction: PcWorldAction?): PcGamepadMappingConfig {
        val updated = gamepadBindings.toMutableMap()
        for ((act, id) in updated.entries.toList()) {
            if (id == buttonId) updated.remove(act)
        }
        if (newAction != null) updated[newAction] = buttonId
        return copy(gamepadBindings = updated)
    }

    /** Apply a built-in [PcGamepadPreset] (bindings + stick mode); the enable flag is untouched. */
    fun withGamepadPreset(preset: PcGamepadPreset): PcGamepadMappingConfig = copy(
        gamepadBindings = preset.bindings,
        leftStickMode = preset.leftStickMode,
    )

    /** The `v=2` line format — one `g2.` line per action, so the round-trip is exact. */
    fun serialize(): String = buildString {
        appendLine("v=2")
        appendLine("pad=$gamepadEnabled")
        appendLine("leftStickMode=${leftStickMode.name}")
        for (a in PcWorldAction.entries) {
            val id = gamepadBindings[a]
            appendLine("g2.${a.name}=${id?.wireName ?: 0}")
        }
    }

    companion object {
        /** Standard twin-stick gamepad defaults matching Second Life controls (Android SL_STANDARD, by meaning). */
        val DEFAULT_GAMEPAD_BUTTONS: Map<PcWorldAction, PcGamepadButtonId> = PcGamepadPreset.SL_STANDARD.bindings

        val DEFAULT = PcGamepadMappingConfig()

        /** Fail-safe parse: unknown lines ignored, unparseable values keep their defaults. */
        fun parse(raw: String?): PcGamepadMappingConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            var pad = DEFAULT.gamepadEnabled
            var leftStick = DEFAULT.leftStickMode
            val pads = DEFAULT_GAMEPAD_BUTTONS.toMutableMap()

            for (line in raw.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                when {
                    k == "pad" -> pad = v.toBooleanStrictOrNull() ?: pad
                    k == "leftStickMode" -> leftStick = runCatching { PcLeftStickMode.valueOf(v) }.getOrDefault(leftStick)
                    k.startsWith("g2.") -> {
                        val act = runCatching { PcWorldAction.valueOf(k.removePrefix("g2.")) }.getOrNull() ?: continue
                        val id = if (v == "0" || v.isEmpty()) null else PcGamepadButtonId.parse(v)
                        if (id == null) pads.remove(act) else pads[act] = id
                    }
                }
            }
            return PcGamepadMappingConfig(pads, leftStick, pad)
        }
    }
}

/**
 * The mapper's live session (Android's `visualMapperActive` +
 * `gamepadLive`, XInput-shaped): while [mapperActive], frames fed
 * through [noteFrame] update [liveState] and are consumed as
 * telemetry — the world must not act on them. Deactivating clears
 * the live state (Android clears pressedButtons + lastButtonCode).
 * Pure; covered by [PcGamepadMappingChecks].
 */
class PcGamepadMapperSession {
    var mapperActive: Boolean = false
        private set

    var liveState: PcGamepadLiveState = PcGamepadLiveState()
        private set

    fun activate() {
        mapperActive = true
    }

    fun deactivate() {
        mapperActive = false
        liveState = PcGamepadLiveState()
    }

    /**
     * Feed one XInput frame. Returns true when the mapper consumed it
     * as telemetry (mapper active — the world must not act on it),
     * false when the mapper is inactive and the frame is not telemetry.
     */
    fun noteFrame(frame: XInputFrame): Boolean {
        if (!mapperActive) return false
        liveState = xinputFrameToLiveState(frame, liveState)
        return true
    }
}

/** Short labels for the diagram buttons + stick summaries (Android's ControllerMappingLabels, by meaning). */
object PcControllerMappingLabels {
    fun shortActionLabel(action: PcWorldAction?): String = when (action) {
        null -> "Unbound"
        PcWorldAction.MOVE_FORWARD -> "Move Fwd"
        PcWorldAction.MOVE_BACKWARD -> "Move Back"
        PcWorldAction.TURN_LEFT -> "Turn Left"
        PcWorldAction.TURN_RIGHT -> "Turn Right"
        PcWorldAction.STRAFE_LEFT -> "Strafe L"
        PcWorldAction.STRAFE_RIGHT -> "Strafe R"
        PcWorldAction.JUMP_FLY_UP -> "Jump / Up"
        PcWorldAction.CROUCH_FLY_DOWN -> "Crouch / Dn"
        PcWorldAction.TOGGLE_FLY -> "Toggle Fly"
        PcWorldAction.TOGGLE_RUN -> "Always Run"
        PcWorldAction.TOGGLE_MOUSELOOK -> "Mouselook"
        PcWorldAction.RESET_CAMERA -> "Reset Cam"
        PcWorldAction.ZOOM_IN -> "Zoom In"
        PcWorldAction.ZOOM_OUT -> "Zoom Out"
        PcWorldAction.ORBIT_UP -> "Orbit Up"
        PcWorldAction.ORBIT_DOWN -> "Orbit Down"
        PcWorldAction.ORBIT_LEFT -> "Orbit Left"
        PcWorldAction.ORBIT_RIGHT -> "Orbit Right"
        PcWorldAction.INTERACT_RETICLE -> "Interact"
        PcWorldAction.SIT_OR_STAND -> "Sit / Stand"
        PcWorldAction.TOGGLE_VOICE_MUTE -> "Voice Mic"
        PcWorldAction.FOCUS_CHAT -> "Local Chat"
        PcWorldAction.TOGGLE_HUD -> "Hide HUD"
        PcWorldAction.OPEN_QUICK_MENU -> "Quick Menu"
        PcWorldAction.TAKE_SNAPSHOT -> "Snapshot"
    }

    fun leftStickSummary(mode: PcLeftStickMode): String = when (mode) {
        PcLeftStickMode.SL_STRAFE -> "Move & Strafe"
        PcLeftStickMode.SL_TURN -> "Move & Turn"
    }

    fun rightStickSummary(config: PcGamepadMappingConfig): String =
        "Camera Rotate" // The bridge has no look-invert toggles on the mapping itself; invert lives in GameControlSettings.
}

/** Self-check vectors for the mapping model — the Android GamepadVisualMappingTest.kt vectors, translated. */
object PcGamepadMappingChecks {
    data class Check(val name: String, val ok: Boolean, val detail: String = "")

    fun runAll(): List<Check> {
        val out = ArrayList<Check>()
        fun check(name: String, ok: Boolean, detail: String = "") = out.add(Check(name, ok, detail))

        // V-123-1 — SL_STANDARD defaults (Android test 1), by meaning.
        run {
            val cfg = PcGamepadMappingConfig.DEFAULT
            val a = GameControlButton.SOUTH
            val b = GameControlButton.EAST
            val x = GameControlButton.WEST
            val y = GameControlButton.NORTH
            val ok = cfg.matchingGamepadPreset() == PcGamepadPreset.SL_STANDARD &&
                cfg.gamepadBindings[PcWorldAction.JUMP_FLY_UP] == PcGamepadButtonId.Canonical(a) &&
                cfg.gamepadBindings[PcWorldAction.CROUCH_FLY_DOWN] == PcGamepadButtonId.Canonical(b) &&
                cfg.gamepadBindings[PcWorldAction.INTERACT_RETICLE] == PcGamepadButtonId.Canonical(x) &&
                cfg.gamepadBindings[PcWorldAction.TOGGLE_FLY] == PcGamepadButtonId.Canonical(y) &&
                cfg.gamepadBindings[PcWorldAction.TOGGLE_MOUSELOOK] == PcGamepadButtonId.Canonical(GameControlButton.RIGHT_SHOULDER) &&
                cfg.gamepadBindings[PcWorldAction.ZOOM_OUT] == PcGamepadButtonId.Trigger(PcTriggerSide.LEFT) &&
                cfg.gamepadBindings[PcWorldAction.ZOOM_IN] == PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT) &&
                cfg.gamepadBindings[PcWorldAction.RESET_CAMERA] == PcGamepadButtonId.Canonical(GameControlButton.RIGHT_STICK) &&
                cfg.gamepadBindings[PcWorldAction.MOVE_FORWARD] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP) &&
                cfg.gamepadBindings[PcWorldAction.MOVE_BACKWARD] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_DOWN) &&
                cfg.gamepadBindings[PcWorldAction.TURN_LEFT] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT) &&
                cfg.gamepadBindings[PcWorldAction.TURN_RIGHT] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT)
            check("gamepad mapping: SL_STANDARD defaults match Android 738b1860 (A jump, B crouch, X interact, Y fly; R1 mouselook, LT zoom out, RT zoom in, R3 reset camera; D-pad move/turn)", ok)
        }

        // V-123-2 — visual rebind reassigns + unbinds cleanly (Android test 2).
        run {
            val initial = PcGamepadMappingConfig.DEFAULT
            val south = PcGamepadButtonId.Canonical(GameControlButton.SOUTH)
            val north = PcGamepadButtonId.Canonical(GameControlButton.NORTH)
            val rebound = initial.withGamepadButtonMapped(north, PcWorldAction.JUMP_FLY_UP)
            val cleared = rebound.withGamepadButtonMapped(north, null)
            val ok = initial.actionForGamepadButton(south) == PcWorldAction.JUMP_FLY_UP &&
                initial.actionForGamepadButton(north) == PcWorldAction.TOGGLE_FLY &&
                rebound.actionForGamepadButton(north) == PcWorldAction.JUMP_FLY_UP &&
                rebound.gamepadBindings[PcWorldAction.TOGGLE_FLY] == null &&
                rebound.matchingGamepadPreset() == null &&
                cleared.actionForGamepadButton(north) == null &&
                cleared.gamepadBindings[PcWorldAction.JUMP_FLY_UP] == null
            check("gamepad mapping: visual rebind reassigns and unbinds cleanly (Y->Jump clears Toggle Fly; custom matches no preset; unbind clears)", ok)
        }

        // V-123-3 — presets + left-stick mode round-trip through serialization (Android test 3).
        run {
            val flycam = PcGamepadMappingConfig.DEFAULT.withGamepadPreset(PcGamepadPreset.SL_CAMERA_ORBIT)
            val parsed = PcGamepadMappingConfig.parse(flycam.serialize())
            val ok = flycam.matchingGamepadPreset() == PcGamepadPreset.SL_CAMERA_ORBIT &&
                flycam.leftStickMode == PcLeftStickMode.SL_TURN &&
                flycam.gamepadBindings[PcWorldAction.ORBIT_LEFT] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT) &&
                flycam.gamepadBindings[PcWorldAction.ORBIT_RIGHT] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT) &&
                parsed.leftStickMode == PcLeftStickMode.SL_TURN &&
                parsed.matchingGamepadPreset() == PcGamepadPreset.SL_CAMERA_ORBIT &&
                parsed.gamepadBindings[PcWorldAction.ORBIT_UP] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP) &&
                parsed.gamepadBindings[PcWorldAction.SIT_OR_STAND] == PcGamepadButtonId.Canonical(GameControlButton.LEFT_SHOULDER) &&
                PcGamepadMappingConfig.parse(PcGamepadMappingConfig.DEFAULT.serialize()) == PcGamepadMappingConfig.DEFAULT
            check("gamepad mapping: presets and left-stick mode round-trip through serialization (SL_CAMERA_ORBIT, SL_TURN, D-pad orbit, L1 sit/stand)", ok)
        }

        // V-123-4 — catalog covers all 16 physical controls with labels (Android test 4).
        run {
            val ids = PcGamepadButtonCatalog.ALL_BUTTONS.map { it.id }
            val ok = ids.size == 16 && ids.distinct().size == 16 &&
                PcGamepadButtonCatalog.ALL_BUTTONS.all { spec ->
                    spec.shortGlyph.isNotBlank() && spec.fullName.isNotBlank() &&
                        spec.secondLifeHint.isNotBlank() &&
                        PcGamepadButtonCatalog.byId(spec.id) == spec
                } &&
                PcWorldAction.entries.all { PcControllerMappingLabels.shortActionLabel(it).isNotBlank() } &&
                PcControllerMappingLabels.shortActionLabel(null) == "Unbound"
            check("gamepad mapping: catalog covers all 16 physical controls with labels; every action has a short label; null is Unbound", ok)
        }

        // V-123-5 — live telemetry tracks XInput presses while the mapper is active, clears on deactivate (Android test 5).
        run {
            val session = PcGamepadMapperSession()
            val aFrame = XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.A)
            val emptyFrame = XInputFrame(0, 0, 0, 0, 0, 0, 0)
            val inactiveConsumed = session.noteFrame(aFrame)
            session.activate()
            val consumedDown = session.noteFrame(aFrame)
            val downOk = PcGamepadButtonId.Canonical(GameControlButton.SOUTH) in session.liveState.pressedButtons &&
                session.liveState.lastButton == PcGamepadButtonId.Canonical(GameControlButton.SOUTH)
            val consumedUp = session.noteFrame(emptyFrame)
            val upOk = session.liveState.pressedButtons.isEmpty() && session.liveState.lastButton == null
            session.deactivate()
            val clearedOk = session.liveState.pressedButtons.isEmpty() && session.liveState.lastButton == null
            val ok = !inactiveConsumed && consumedDown && downOk && consumedUp && upOk && clearedOk
            check("gamepad mapping: live telemetry tracks XInput presses while the mapper is active and clears on deactivate", ok)
        }

        // V-123-6 — triggers are threshold bindings, not XInput button bits.
        run {
            val lt = PcGamepadButtonCatalog.ALL_BUTTONS.first { it.id == PcGamepadButtonId.Trigger(PcTriggerSide.LEFT) }
            val rt = PcGamepadButtonCatalog.ALL_BUTTONS.first { it.id == PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT) }
            val halfFrame = XInputFrame(0, 0, 0, 0, 200, 0, 0)
            val state = xinputFrameToLiveState(halfFrame)
            val ok = lt.xinputBit == null && rt.xinputBit == null &&
                lt.xinputTrigger == PcTriggerSide.LEFT && rt.xinputTrigger == PcTriggerSide.RIGHT &&
                PcGamepadButtonId.Trigger(PcTriggerSide.LEFT) in state.pressedButtons &&
                state.leftTrigger > TRIGGER_PRESS_THRESHOLD &&
                xinputFrameToLiveState(XInputFrame(0, 0, 0, 0, 100, 0, 0)).pressedButtons.none { it is PcGamepadButtonId.Trigger }
            check("gamepad mapping: LT/RT are trigger-threshold bindings with no XInput button bit (press at 200/255, silent at 100/255)", ok)
        }

        // V-123-7 — serialization is fail-safe.
        run {
            val bad = PcGamepadMappingConfig.parse("v=2\npad=maybe\nleftStickMode=NOPE\ng2.JUMP_FLY_UP=BOGUS\ng2.TOGGLE_FLY=0\nnonsense\n")
            val ok = PcGamepadMappingConfig.parse(null) == PcGamepadMappingConfig.DEFAULT &&
                PcGamepadMappingConfig.parse("") == PcGamepadMappingConfig.DEFAULT &&
                bad.gamepadEnabled && bad.leftStickMode == PcLeftStickMode.SL_STRAFE &&
                bad.gamepadBindings[PcWorldAction.JUMP_FLY_UP] == null &&
                bad.gamepadBindings[PcWorldAction.TOGGLE_FLY] == null &&
                bad.gamepadBindings[PcWorldAction.MOVE_FORWARD] == PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP)
            check("gamepad mapping: serialization is fail-safe (blank is DEFAULT; unknown button unbinds; bad mode keeps default)", ok)
        }

        // V-123-8 — no Android KeyEvent codes anywhere in this model.
        run {
            val ok = PcGamepadMappingConfig.DEFAULT.gamepadBindings.values.all { it.wireName in PcGamepadButtonId.ALL_WIRE_NAMES } &&
                PcGamepadMappingConfig.DEFAULT.serialize().lines().filter { it.startsWith("g2.") }
                    .all { line -> line.substringAfter('=').let { it == "0" || it in PcGamepadButtonId.ALL_WIRE_NAMES } }
            check("gamepad mapping: every wire value is a canonical GameControlButton name, LEFT_TRIGGER, RIGHT_TRIGGER, or 0 — no Android key codes", ok)
        }

        return out
    }
}
