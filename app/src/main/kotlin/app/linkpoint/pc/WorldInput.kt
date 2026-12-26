package app.linkpoint.pc

import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import java.awt.event.KeyEvent
import java.io.File
import kotlin.math.abs
import kotlin.math.sign

/**
 * World HUD accessibility + input focus — the Windows bridge mirror
 * of Linkpoint-Android remote main `8c719052` (Merge PR #17,
 * 2026-12-02): "add accessible WorldSurfaceView, single-pointer
 * HUD/world controls, and viewport-scoped key handling". Four Android
 * files, all modified: `WorldInput.kt`, `ControlsSettingsScreen.kt`,
 * `WorldScreen.kt`, `HudRenderer.kt`.
 *
 * This file is the pure half: the bindable-action model + key chords +
 * the `v=1` config format, the viewport-scoped input controller, the
 * single-pointer mouse router, the accessible world-surface model
 * (status text, HUD-control focus order, virtual HUD-prim nodes), and
 * the per-account controls store. No Swing here except the AWT key
 * codes — the selftest exercises everything except the live wiring.
 *
 * WINDOWS TRANSLATION (never a copy of the touch code):
 * - Android has one touch pointer per finger and routes by which
 *   surface owns the touch; Windows has ONE mouse pointer, so the
 *   rule is which surface owns the press: a press that hits the
 *   displayed HUD is captured by the HUD ([PcPointerRouter]), a press
 *   elsewhere starts a world drag (left/middle = orbit, right or
 *   Shift+left = pan), and capture/release is explicit — while the
 *   HUD owns the press, motion never starts a drag. The View3DPanel
 *   already had this shape ad hoc (`dragButton == 0` means
 *   HUD-consumed); the router makes it a named, tested rule.
 * - Android keys are `KeyEvent` key codes; Windows keys are AWT
 *   `VK_*` codes. The defaults are the same Standard Second Life
 *   Viewer keys by meaning (WASD + arrows, E/PgUp fly up, F fly,
 *   Ctrl+R run, M mouselook, Esc reset camera, Ctrl+=/Ctrl+- zoom,
 *   Alt+arrows orbit, Space interact, Ctrl+Shift+S sit/stand, Alt+V
 *   voice mute, Enter focus chat, Ctrl+Alt+H hide HUD, Ctrl+F quick
 *   menu) — the numbers differ, the behaviour does not.
 * - Android's gamepad table (`g.` lines) is carried verbatim in the
 *   config format for round-trip parity, but the bridge ACTUATES the
 *   gamepad through GameControl (U-55, XInput) — not through this
 *   table. The `gamepadEnabled` flag here gates the table only.
 * - Android's viewport focus is Compose focus on `WorldSurfaceView`;
 *   the bridge equivalent is AWT focus on the 3D canvas — losing it
 *   clears held keys ([PcWorldInputController.viewportFocused]).
 *   View3DPanel wires the focus listener + the router; the live key
 *   path still drives movement from its `pressedKeys` set, and the
 *   controller's `dispatchKeyDirect` is the verified model the WinUI
 *   shell wires to its own key path (see
 *   `winui/mirror78-windows-followup.md`).
 * - Android's TalkBack virtual nodes become [PcHudA11yNode]s here:
 *   the same label rules (name + hover text + link number) and the
 *   same 36 px minimum target, projected through the bridge's own
 *   [Hud] fit math. The bridge has no screen-reader host for them
 *   (Swing exposes no UIA tree) — they are the data the WinUI 3
 *   shell renders as UIA elements, and the bridge's honest surface
 *   today is the status text + the pinned focus order.
 *   CORRECTION (mirror78-android-spec.md, Trap T1): the Android
 *   implementation is inconsistent — HUD nodes 36 raw px, scene
 *   nodes 48 px, Compose controls 48 dp — and 36 px on a 3× screen
 *   is ~12 dp, far below any floor. The platform-neutral rule is
 *   ONE minimum target of ≥48 dp, applied identically to HUD and
 *   world nodes. Windows dp ≈ px at 96 DPI, so this file uses
 *   [PcWorldSurfaceA11y.MIN_TARGET_PX] = 48 for both kinds.
 * - Node IDs are collision-free (Trap T2): Android masks localId to
 *   28 bits (`0x1000_0000 | id & 0x0FFF_FFFF` for HUD,
 *   `0x2000_0000 | …` for scene), so two objects sharing low 28
 *   bits would collide. This file tags the FULL 32-bit localId
 *   ([PcVirtualNodeId]) — HUD `0x1_0000_0000 | id`, scene
 *   `0x2_0000_0000 | id` — so a HUD node and a world node for the
 *   same object can never collide.
 * - Scene (world-object) nodes are a bounded set (S4): at most 20
 *   targets within 64 m, root objects + avatars only, re-selected
 *   at most every 1 s, with node bounds cached ≤750 ms
 *   ([PcNodeCache]). Unnamed unscripted prims are fallback fill
 *   only. Projection through the live camera is the renderer's job;
 *   [PcWorldSurfaceA11y.selectSceneTargets] owns the pure
 *   selection + labelling half.
 * - Activation never silently no-ops (S6): a HUD activation
 *   ray-picks at node centre and falls back to face 0 / centre UV;
 *   a world activation falls back to a synthetic pick that opens
 *   the action sheet. The bridge CANNOT send the HUD fallback
 *   today — it needs a real FaceIndex + ST from [HudPicker], which
 *   is stubbed — so [PcWorldSurfaceA11y.resolveHudActivation]
 *   models the decision ([PcHudActivation]) and withholds the
 *   send, honestly, instead of fabricating coordinates.
 * - The D-pad is a step + hold control, NOT a full replacement for
 *   the old touch pad (Trap T3): touch strafe is gone on Android
 *   (`strafe = hwStrafe` only) and this mirror does not pretend
 *   otherwise — strafe stays keyboard/hardware-only, recorded as
 *   a known gap in [PcHudControls].
 * - HUD/world disambiguation is by STATE, not region (S9): while a
 *   HUD is displayed, surface gestures address the HUD (tap = HUD
 *   touch, drag = HUD pan, pinch = HUD scale); otherwise they
 *   address the world. The bridge keeps a visible HUD-hide
 *   affordance for this (Trap T4): the "Show HUD Attachments"
 *   switch — without it users would be trapped behind their HUD.
 *
 * Honest limits, stated here so a later edit does not silently claim
 * them:
 * - NO live rebind UI in the bridge this cycle: the config model +
 *   store + capture logic are landed and selftest-verified, but the
 *   Settings tab has no Controls section yet (its `srow` numbering
 *   makes that a bigger edit) — the WinUI shell builds the full
 *   Controls screen from the follow-up spec, and the Swing section
 *   is a follow-up.
 * - NO a11y activation send: [PcWorldSurfaceA11y] computes the touch
 *   position for a virtual-prim activation, but sending still needs
 *   a real FaceIndex + ST from [HudPicker] — which is stubbed — so
 *   no touch is ever sent from an a11y node (the HUD contract §6
 *   rule: never fabricate a FaceIndex/ST). The fallback decision is
 *   modelled ([PcHudActivation.FallbackPending], face 0 / centre
 *   UV) so the WinUI shell sends it once its picker exists.
 * - `viewportFocused` defaults to FALSE (Trap T7): Android defaults
 *   it true, so world keys are live before the first focus event.
 *   The bridge prefers "unfocused until the viewport affirmatively
 *   gains focus" — the canvas focus listener sets it on focus gain.
 * - Bare Tab / Shift+Tab can never be bound to a world action
 *   (Trap T13): [PcInputConfig.withKeyBinding] refuses traversal
 *   chords, so Tab stays the guaranteed focus exit; Shift+Tab
 *   always passes through even if a Tab binding arrives in a
 *   hand-edited config file.
 * - The Android trunk does NOT compile at its head (PR #10's merge
 *   left duplicate `names`/`requestedNames` in ViewerSession.kt) —
 *   this mirror reads the PR #17 files at merge `8c719052` ONLY.
 *   The full 7-file parity spec + vectors are in
 *   `mirror78-android-spec.md` (Android goal hidden_files); this
 *   file implements spec S1–S18 as far as the bridge honestly can.
 * Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Logical action categories for the Controls settings screen (Android WorldInput.kt verbatim). */
enum class PcActionCategory(val label: String) {
    MOVEMENT("Movement"),
    CAMERA("Camera"),
    INTERACTION("Interaction"),
    INTERFACE("Interface"),
}

/** Every bindable 3D world action in Linkpoint (Android WorldAction verbatim, by meaning). */
enum class PcWorldAction(
    val label: String,
    val category: PcActionCategory,
    val isHold: Boolean = false,
) {
    MOVE_FORWARD("Move Forward", PcActionCategory.MOVEMENT, isHold = true),
    MOVE_BACKWARD("Move Backward", PcActionCategory.MOVEMENT, isHold = true),
    TURN_LEFT("Turn Left", PcActionCategory.MOVEMENT, isHold = true),
    TURN_RIGHT("Turn Right", PcActionCategory.MOVEMENT, isHold = true),
    STRAFE_LEFT("Strafe Left", PcActionCategory.MOVEMENT, isHold = true),
    STRAFE_RIGHT("Strafe Right", PcActionCategory.MOVEMENT, isHold = true),
    JUMP_FLY_UP("Jump / Fly Up", PcActionCategory.MOVEMENT, isHold = true),
    CROUCH_FLY_DOWN("Crouch / Fly Down", PcActionCategory.MOVEMENT, isHold = true),
    TOGGLE_FLY("Toggle Fly", PcActionCategory.MOVEMENT),
    TOGGLE_RUN("Toggle Always Run", PcActionCategory.MOVEMENT),

    TOGGLE_MOUSELOOK("Toggle Mouselook", PcActionCategory.CAMERA),
    RESET_CAMERA("Reset Camera", PcActionCategory.CAMERA),
    ZOOM_IN("Zoom In", PcActionCategory.CAMERA, isHold = true),
    ZOOM_OUT("Zoom Out", PcActionCategory.CAMERA, isHold = true),
    ORBIT_UP("Orbit Camera Up", PcActionCategory.CAMERA, isHold = true),
    ORBIT_DOWN("Orbit Camera Down", PcActionCategory.CAMERA, isHold = true),
    ORBIT_LEFT("Orbit Camera Left", PcActionCategory.CAMERA, isHold = true),
    ORBIT_RIGHT("Orbit Camera Right", PcActionCategory.CAMERA, isHold = true),

    INTERACT_RETICLE("Touch / Interact Target", PcActionCategory.INTERACTION),
    SIT_OR_STAND("Sit / Stand", PcActionCategory.INTERACTION),
    TOGGLE_VOICE_MUTE("Toggle Voice Mic", PcActionCategory.INTERACTION),

    FOCUS_CHAT("Focus Local Chat", PcActionCategory.INTERFACE),
    TOGGLE_HUD("Hide / Show HUD", PcActionCategory.INTERFACE),
    OPEN_QUICK_MENU("Open Quick Menu", PcActionCategory.INTERFACE),
    TAKE_SNAPSHOT("Take Snapshot", PcActionCategory.INTERFACE),
}

/** A keyboard chord: an AWT `VK_*` code + modifier flags (Android KeyChord, VK codes in place of Android codes). */
data class PcKeyChord(
    val keyCode: Int,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
) {
    fun matches(eventKeyCode: Int, isShift: Boolean, isCtrl: Boolean, isAlt: Boolean): Boolean =
        keyCode == eventKeyCode && shift == isShift && ctrl == isCtrl && alt == isAlt

    fun displayLabel(): String {
        val parts = ArrayList<String>(4)
        if (ctrl) parts += "Ctrl"
        if (alt) parts += "Alt"
        if (shift) parts += "Shift"
        parts += keyCodeLabel(keyCode)
        return parts.joinToString("+")
    }

    /**
     * True for the focus-traversal chords (Trap T13): bare Tab and
     * Shift+Tab move keyboard focus on Windows and must never be
     * bound to a world action — Tab is the guaranteed focus exit.
     * [PcInputConfig.withKeyBinding] refuses these outright.
     */
    val isTraversalKey: Boolean get() =
        keyCode == KeyEvent.VK_TAB && !ctrl && !alt

    /** `vk:shift:ctrl:alt` — the same wire shape as Android's KeyChord.serialize(). */
    fun serialize(): String = "$keyCode:${if (shift) 1 else 0}:${if (ctrl) 1 else 0}:${if (alt) 1 else 0}"

    companion object {
        fun parse(raw: String): PcKeyChord? {
            val parts = raw.split(':')
            if (parts.size != 4) return null
            val code = parts[0].toIntOrNull() ?: return null
            return PcKeyChord(
                keyCode = code,
                shift = parts[1] == "1",
                ctrl = parts[2] == "1",
                alt = parts[3] == "1",
            )
        }

        /** AWT's own key text ("W", "Up", "Page Up", "Escape", "Space", "Enter", "Tab", "Equals", "Minus"). */
        fun keyCodeLabel(code: Int): String =
            runCatching { KeyEvent.getKeyText(code) }.getOrDefault("VK_$code")

        /**
         * The spoken label for an Android `KeyEvent` gamepad button
         * code (the `g.` table's numbers — BUTTON_A = 96 …). AWT's
         * key text must never label these: AWT reads 96 as
         * NumPad-0. Only the codes the default table uses are named;
         * anything else reads as "Pad <code>".
         */
        fun gamepadButtonLabel(code: Int): String = when (code) {
            96 -> "Pad A"
            97 -> "Pad B"
            99 -> "Pad X"
            100 -> "Pad Y"
            102 -> "L1 / LB"
            103 -> "R1 / RB"
            104 -> "L2 / LT"
            105 -> "R2 / RT"
            106 -> "L3"
            107 -> "R3"
            108 -> "Start"
            109 -> "Select"
            19 -> "Up"
            20 -> "Down"
            21 -> "Left"
            22 -> "Right"
            else -> "Pad $code"
        }
    }
}

/**
 * Full editable keyboard configuration (Android InputConfig, keyboard
 * half + scalars verbatim; the gamepad table is carried for format
 * parity — see the file KDoc — and is NOT actuated by this file).
 * Defaults match the Standard Second Life Viewer keyboard controls,
 * translated to AWT `VK_*` codes by key meaning.
 */
data class PcInputConfig(
    /** Primary + optional secondary keyboard chords per action. */
    val keyBindings: Map<PcWorldAction, List<PcKeyChord>> = DEFAULT_SL_KEYS,
    /** Gamepad button code per action, Android `KeyEvent` button codes (0 = unbound) — stored, not actuated here. */
    val gamepadBindings: Map<PcWorldAction, Int> = DEFAULT_GAMEPAD_BUTTONS,
    val stickDeadzone: Float = 0.15f,
    val lookSensitivity: Float = 1.0f,
    val turnSpeedRadPerSec: Float = 2.1f,
    val invertLookY: Boolean = false,
    val invertLookX: Boolean = false,
    val keyboardEnabled: Boolean = true,
    val gamepadEnabled: Boolean = true,
) {
    /** Find any OTHER action already bound to [chord]. */
    fun findKeyConflict(action: PcWorldAction, chord: PcKeyChord): PcWorldAction? =
        keyBindings.entries.firstOrNull { (act, chords) -> act != action && chords.any { it == chord } }?.key

    /** Find any OTHER action already bound to gamepad [buttonCode]. */
    fun findGamepadConflict(action: PcWorldAction, buttonCode: Int): PcWorldAction? {
        if (buttonCode == 0) return null
        return gamepadBindings.entries.firstOrNull { (act, code) -> act != action && code == buttonCode }?.key
    }

    /** Return updated config with [action] bound to [chord] at [slot] (0 = primary, 1 = secondary).
     * A focus-traversal chord (bare Tab / Shift+Tab, Trap T13) is refused outright — the config
     * is returned unchanged, so Tab can never become a world action through the rebind path. */
    fun withKeyBinding(action: PcWorldAction, chord: PcKeyChord?, slot: Int = 0, replaceConflict: Boolean = true): PcInputConfig {
        if (chord != null && chord.isTraversalKey) return this
        val updated = keyBindings.toMutableMap()
        if (chord != null && replaceConflict) {
            for ((act, list) in updated.entries.toList()) {
                if (act != action && list.any { it == chord }) {
                    updated[act] = list.filterNot { it == chord }
                }
            }
        }
        val cur = (updated[action] ?: emptyList()).toMutableList()
        if (chord == null) {
            if (slot in cur.indices) cur.removeAt(slot)
        } else {
            while (cur.size <= slot) cur.add(chord)
            cur[slot] = chord
            val dedup = cur.distinct()
            cur.clear(); cur.addAll(dedup)
        }
        updated[action] = cur
        return copy(keyBindings = updated)
    }

    fun withGamepadBinding(action: PcWorldAction, buttonCode: Int, replaceConflict: Boolean = true): PcInputConfig {
        val updated = gamepadBindings.toMutableMap()
        if (buttonCode != 0 && replaceConflict) {
            for ((act, code) in updated.entries.toList()) {
                if (act != action && code == buttonCode) updated[act] = 0
            }
        }
        updated[action] = buttonCode
        return copy(gamepadBindings = updated)
    }

    /** The `v=1` line format, byte-compatible in shape with Android's InputConfig.serialize(). */
    fun serialize(): String = buildString {
        appendLine("v=1")
        appendLine("deadzone=$stickDeadzone")
        appendLine("sensitivity=$lookSensitivity")
        appendLine("turnSpeed=$turnSpeedRadPerSec")
        appendLine("invertY=$invertLookY")
        appendLine("invertX=$invertLookX")
        appendLine("kb=$keyboardEnabled")
        appendLine("pad=$gamepadEnabled")
        for (a in PcWorldAction.entries) {
            val chords = keyBindings[a].orEmpty().joinToString(",") { it.serialize() }
            appendLine("k.${a.name}=$chords")
            val gp = gamepadBindings[a] ?: 0
            appendLine("g.${a.name}=$gp")
        }
    }

    companion object {
        /** Standard Second Life desktop viewer keyboard defaults, as AWT `VK_*` codes. */
        val DEFAULT_SL_KEYS: Map<PcWorldAction, List<PcKeyChord>> = mapOf(
            PcWorldAction.MOVE_FORWARD to listOf(PcKeyChord(KeyEvent.VK_W), PcKeyChord(KeyEvent.VK_UP)),
            PcWorldAction.MOVE_BACKWARD to listOf(PcKeyChord(KeyEvent.VK_S), PcKeyChord(KeyEvent.VK_DOWN)),
            PcWorldAction.TURN_LEFT to listOf(PcKeyChord(KeyEvent.VK_A), PcKeyChord(KeyEvent.VK_LEFT)),
            PcWorldAction.TURN_RIGHT to listOf(PcKeyChord(KeyEvent.VK_D), PcKeyChord(KeyEvent.VK_RIGHT)),
            PcWorldAction.STRAFE_LEFT to listOf(
                PcKeyChord(KeyEvent.VK_A, shift = true),
                PcKeyChord(KeyEvent.VK_LEFT, shift = true),
            ),
            PcWorldAction.STRAFE_RIGHT to listOf(
                PcKeyChord(KeyEvent.VK_D, shift = true),
                PcKeyChord(KeyEvent.VK_RIGHT, shift = true),
            ),
            PcWorldAction.JUMP_FLY_UP to listOf(PcKeyChord(KeyEvent.VK_E), PcKeyChord(KeyEvent.VK_PAGE_UP)),
            PcWorldAction.CROUCH_FLY_DOWN to listOf(PcKeyChord(KeyEvent.VK_C), PcKeyChord(KeyEvent.VK_PAGE_DOWN)),
            PcWorldAction.TOGGLE_FLY to listOf(PcKeyChord(KeyEvent.VK_F), PcKeyChord(KeyEvent.VK_HOME)),
            PcWorldAction.TOGGLE_RUN to listOf(PcKeyChord(KeyEvent.VK_R, ctrl = true)),
            PcWorldAction.TOGGLE_MOUSELOOK to listOf(PcKeyChord(KeyEvent.VK_M)),
            PcWorldAction.RESET_CAMERA to listOf(PcKeyChord(KeyEvent.VK_ESCAPE)),
            PcWorldAction.ZOOM_IN to listOf(PcKeyChord(KeyEvent.VK_EQUALS, ctrl = true)),
            PcWorldAction.ZOOM_OUT to listOf(PcKeyChord(KeyEvent.VK_MINUS, ctrl = true)),
            PcWorldAction.ORBIT_UP to listOf(PcKeyChord(KeyEvent.VK_UP, alt = true)),
            PcWorldAction.ORBIT_DOWN to listOf(PcKeyChord(KeyEvent.VK_DOWN, alt = true)),
            PcWorldAction.ORBIT_LEFT to listOf(PcKeyChord(KeyEvent.VK_LEFT, alt = true)),
            PcWorldAction.ORBIT_RIGHT to listOf(PcKeyChord(KeyEvent.VK_RIGHT, alt = true)),
            PcWorldAction.INTERACT_RETICLE to listOf(PcKeyChord(KeyEvent.VK_SPACE)),
            PcWorldAction.SIT_OR_STAND to listOf(PcKeyChord(KeyEvent.VK_S, shift = true, alt = true)),
            PcWorldAction.TOGGLE_VOICE_MUTE to listOf(PcKeyChord(KeyEvent.VK_V, alt = true)),
            PcWorldAction.FOCUS_CHAT to listOf(PcKeyChord(KeyEvent.VK_ENTER)),
            PcWorldAction.TOGGLE_HUD to listOf(PcKeyChord(KeyEvent.VK_H, ctrl = true, alt = true)),
            PcWorldAction.OPEN_QUICK_MENU to listOf(PcKeyChord(KeyEvent.VK_F, ctrl = true)),
            PcWorldAction.TAKE_SNAPSHOT to listOf(PcKeyChord(KeyEvent.VK_S, shift = true, ctrl = true)),
        )

        /**
         * Standard twin-stick gamepad button bindings, Android
         * `KeyEvent` button codes carried verbatim (BUTTON_A = 96 …
         * BUTTON_MODE = 113) so a config file round-trips against the
         * Android format. Stored only — GameControl (U-55) actuates.
         * Every action is present (0 = unbound) because the wire
         * format writes one `g.` line per action; a sparse default
         * would grow on parse and break the exact round-trip.
         */
        val DEFAULT_GAMEPAD_BUTTONS: Map<PcWorldAction, Int> = mapOf(
            PcWorldAction.MOVE_FORWARD to 0,
            PcWorldAction.MOVE_BACKWARD to 0,
            PcWorldAction.TURN_LEFT to 0,
            PcWorldAction.TURN_RIGHT to 0,
            PcWorldAction.STRAFE_LEFT to 0,
            PcWorldAction.STRAFE_RIGHT to 0,
            PcWorldAction.JUMP_FLY_UP to 96, // BUTTON_A
            PcWorldAction.CROUCH_FLY_DOWN to 97, // BUTTON_B
            PcWorldAction.TOGGLE_FLY to 100, // BUTTON_Y
            PcWorldAction.TOGGLE_RUN to 106, // BUTTON_THUMBL
            PcWorldAction.TOGGLE_MOUSELOOK to 103, // BUTTON_R1
            PcWorldAction.RESET_CAMERA to 107, // BUTTON_THUMBR
            PcWorldAction.ZOOM_IN to 0,
            PcWorldAction.ZOOM_OUT to 0,
            PcWorldAction.ORBIT_UP to 0,
            PcWorldAction.ORBIT_DOWN to 0,
            PcWorldAction.ORBIT_LEFT to 0,
            PcWorldAction.ORBIT_RIGHT to 0,
            PcWorldAction.INTERACT_RETICLE to 99, // BUTTON_X
            PcWorldAction.SIT_OR_STAND to 20, // DPAD_DOWN
            PcWorldAction.TOGGLE_VOICE_MUTE to 102, // BUTTON_L1
            PcWorldAction.FOCUS_CHAT to 0,
            PcWorldAction.TOGGLE_HUD to 109, // BUTTON_SELECT
            PcWorldAction.OPEN_QUICK_MENU to 108, // BUTTON_START
            PcWorldAction.TAKE_SNAPSHOT to 0,
        )

        val DEFAULT = PcInputConfig()

        /**
         * Resolve an action name from a config line, honouring the
         * O7 D-O7-3 rename alias: old `TOGGLE_ZEN_HUD` lines (written
         * before the rename, `k.` or `g.`) bind `TOGGLE_HUD`, so old
         * files keep working; serialisation writes the new name.
         * Unknown names still resolve to null (fail-safe skip).
         */
        private fun resolveWorldAction(name: String): PcWorldAction? =
            if (name == "TOGGLE_ZEN_HUD") PcWorldAction.TOGGLE_HUD
            else runCatching { PcWorldAction.valueOf(name) }.getOrNull()

        /** Fail-safe parse: unknown lines ignored, unparseable values keep their defaults (the AccessibilitySettings pattern). */
        fun parse(raw: String?): PcInputConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            var deadzone = DEFAULT.stickDeadzone
            var sensitivity = DEFAULT.lookSensitivity
            var turnSpeed = DEFAULT.turnSpeedRadPerSec
            var invertY = DEFAULT.invertLookY
            var invertX = DEFAULT.invertLookX
            var kb = DEFAULT.keyboardEnabled
            var pad = DEFAULT.gamepadEnabled
            val keys = DEFAULT_SL_KEYS.toMutableMap()
            val pads = DEFAULT_GAMEPAD_BUTTONS.toMutableMap()
            val explicitKeyActions = HashSet<PcWorldAction>()

            for (line in raw.lineSequence()) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                when {
                    k == "deadzone" -> deadzone = v.toFloatOrNull()?.coerceIn(0.02f, 0.5f) ?: deadzone
                    k == "sensitivity" -> sensitivity = v.toFloatOrNull()?.coerceIn(0.2f, 3.0f) ?: sensitivity
                    k == "turnSpeed" -> turnSpeed = v.toFloatOrNull()?.coerceIn(0.5f, 5.0f) ?: turnSpeed
                    k == "invertY" -> invertY = v.toBooleanStrictOrNull() ?: invertY
                    k == "invertX" -> invertX = v.toBooleanStrictOrNull() ?: invertX
                    k == "kb" -> kb = v.toBooleanStrictOrNull() ?: kb
                    k == "pad" -> pad = v.toBooleanStrictOrNull() ?: pad
                    k.startsWith("k.") -> {
                        val act = resolveWorldAction(k.removePrefix("k.")) ?: continue
                        explicitKeyActions += act
                        keys[act] = if (v.isEmpty()) emptyList() else v.split(',').mapNotNull { PcKeyChord.parse(it) }
                    }
                    k.startsWith("g.") -> {
                        val act = resolveWorldAction(k.removePrefix("g.")) ?: continue
                        pads[act] = v.toIntOrNull() ?: 0
                    }
                }
            }
            // Preserve existing custom/legacy keybind files: if an older file explicitly
            // bound a chord (e.g. legacy k.SIT_OR_STAND=Ctrl+Shift+S) and did not contain
            // a newer action (e.g. k.TAKE_SNAPSHOT), drop colliding default chords from
            // the absent action so the user's saved binding stays intact until reset.
            if (explicitKeyActions.isNotEmpty()) {
                val claimedByFile = explicitKeyActions.flatMapTo(HashSet()) { keys[it].orEmpty() }
                for (act in PcWorldAction.entries) {
                    if (act !in explicitKeyActions) {
                        val defaults = keys[act].orEmpty()
                        val filtered = defaults.filterNot { it in claimedByFile }
                        if (filtered.size != defaults.size) {
                            keys[act] = filtered
                        }
                    }
                }
            }
            return PcInputConfig(keys, pads, deadzone, sensitivity, turnSpeed, invertY, invertX, kb, pad)
        }

        /** Apply radial deadzone + quadratic smoothing to a raw [-1, 1] analog stick axis (Android shapeAxis verbatim). */
        fun shapeAxis(raw: Float, deadzone: Float): Float {
            val a = abs(raw)
            if (a <= deadzone) return 0f
            val norm = ((a - deadzone) / (1f - deadzone).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            return sign(raw) * norm * norm
        }
    }
}

/** Per-frame continuous input axes sampled by the 3D world loop (Android InputAxesState, minus the gamepad sticks — GameControl owns those). */
data class PcInputAxesState(
    val moveForward: Float = 0f,
    val moveStrafe: Float = 0f,
    val moveUp: Float = 0f,
    val turnYaw: Float = 0f,
    val lookYaw: Float = 0f,
    val lookPitch: Float = 0f,
    val zoomDelta: Float = 0f,
) {
    val hasMotion: Boolean
        get() = abs(moveForward) > 0.01f || abs(moveStrafe) > 0.01f ||
            abs(moveUp) > 0.01f || abs(turnYaw) > 0.01f ||
            abs(lookYaw) > 0.01f || abs(lookPitch) > 0.01f || abs(zoomDelta) > 0.01f
}

/** Captured input event used when the user is rebinding a control in Settings (Android CapturedInput). */
sealed class PcCapturedInput {
    data class Keyboard(val chord: PcKeyChord) : PcCapturedInput()
    data class Gamepad(val buttonCode: Int) : PcCapturedInput()
}

/**
 * Viewport-scoped keyboard dispatcher for the 3D world view (Android
 * WorldInputController, Swing-shaped: plain vars + an [onAction]
 * callback instead of coroutine flows, so the selftest drives it
 * directly and View3DPanel calls it from the AWT thread).
 *
 * THE FOUR GATES (Android, verbatim): a key reaches the world only
 * while the 3D view is active ([worldActive]) AND no text field has
 * focus ([textInputFocused] — prevents WASD from moving the avatar
 * while typing in chat) AND the 3D viewport itself holds keyboard
 * focus ([viewportFocused] — not a HUD button, drawer, or app
 * navigation control) AND no overlay/drawer/modal is open
 * ([overlayOpen]). Losing ANY gate clears held axes at once — a key
 * held across a focus loss never sticks.
 *
 * WHAT STAYS GLOBAL (Android has no global keys; Windows does):
 * app-level shortcuts owned by the session window (its menu
 * accelerators and the login/logout keys) are NOT routed through
 * this controller and are unaffected by the gates — only world
 * actions are scoped. The one exception is Shift+Tab, which always
 * escapes the viewport even if bare Tab was explicitly bound.
 */
class PcWorldInputController(initialConfig: PcInputConfig = PcInputConfig.DEFAULT) {
    companion object {
        /** Tap-pulse queue depth (Android `movementPulses` extraBufferCapacity 32). */
        const val MOVEMENT_PULSE_BUFFER = 32
    }

    var config: PcInputConfig = initialConfig
        private set

    /** Continuous axes from the currently held actions. */
    var axes: PcInputAxesState = PcInputAxesState()
        private set

    /** One-shot discrete actions (Toggle Fly, Toggle Mouselook, Interact, Reset Camera, …). */
    var onAction: ((PcWorldAction) -> Unit)? = null

    /** True while the 3D world view is active and eligible for keyboard input. */
    @Volatile private var _worldActive: Boolean = false
    var worldActive: Boolean
        get() = _worldActive
        set(value) {
            val prev = _worldActive
            _worldActive = value
            if (prev && !value) clearHeld()
        }

    /** True while any text field / chat input is focused; prevents WASD from moving while typing. */
    @Volatile private var _textInputFocused: Boolean = false
    var textInputFocused: Boolean
        get() = _textInputFocused
        set(value) {
            val prev = _textInputFocused
            _textInputFocused = value
            if (!prev && value) clearHeld()
        }

    /**
     * True while the 3D viewport (the canvas) holds keyboard focus
     * rather than a HUD control or app navigation control. Losing
     * viewport focus clears held axes. View3DPanel sets this from its
     * canvas focus listener. Defaults FALSE (Trap T7): the viewport
     * must affirmatively gain focus before world keys go live — the
     * Android default of true would let a stray keypress move the
     * avatar before the first focus event.
     */
    @Volatile private var _viewportFocused: Boolean = false
    var viewportFocused: Boolean
        get() = _viewportFocused
        set(value) {
            val prev = _viewportFocused
            _viewportFocused = value
            if (prev && !value) clearHeld()
        }

    /** True while any overlay, drawer, or modal dialog is open over the world view. */
    @Volatile private var _overlayOpen: Boolean = false
    var overlayOpen: Boolean
        get() = _overlayOpen
        set(value) {
            val prev = _overlayOpen
            _overlayOpen = value
            if (!prev && value) clearHeld()
        }

    /** Optional live listener set by the Controls screen while waiting for the user to press a key. */
    @Volatile var captureListener: ((PcCapturedInput) -> Unit)? = null

    /** Optional callback invoked when Escape cancels key-rebind capture without overwriting bindings. */
    @Volatile var captureCancelListener: (() -> Unit)? = null

    /** True while keyboard focus sits on a button inside the rebind dialog (e.g. "Clear Binding" or "Cancel"). */
    @Volatile var captureDialogButtonFocused: Boolean = false

    private val heldActions = HashSet<PcWorldAction>()

    /**
     * Hardware nav-key tap pulses (Android WorldInput
     * `movementPulses`, `MutableSharedFlow` with buffer 32 — mirror
     * cycle 346, W2): the first key-down of a holdable action emits
     * one pulse, so a rapid tap (down + up between frame ticks)
     * still produces a crisp step instead of vanishing. AWT has no
     * repeat flag, so the live key path derives it from the pressed
     * set (View3DPanel) and passes it in — a held key's auto-repeat
     * never re-pulses; the hold moves via the 96 ms dispatch loop.
     * The queue drops new pulses when full (Android `tryEmit`
     * semantics); [clearHeld] drops queued pulses too, so a tap
     * whose key-up arrived while unfocused never steps later (a
     * deliberate divergence from Android's flow, which keeps them —
     * here every gate loss clears held state, pulses included).
     * No consumer drains the queue yet: the render-loop merge that
     * feeds pulses into the avatar dispatch is the pending
     * keyboard→avatar mount (cycle-346 record) — keyboard W/S still
     * moves only the orbit camera on Windows.
     */
    private val movementPulseQueue = ArrayDeque<PcWorldAction>()

    /** Pulses waiting to be drained (0 when the queue is empty). */
    val movementPulseCount: Int get() = movementPulseQueue.size

    /** Take the oldest queued pulse, or null when the queue is empty. */
    fun pollMovementPulse(): PcWorldAction? = movementPulseQueue.removeFirstOrNull()

    /** Take every queued pulse in emission order, oldest first. */
    fun drainMovementPulses(): List<PcWorldAction> {
        val out = movementPulseQueue.toList()
        movementPulseQueue.clear()
        return out
    }

    private fun emitMovementPulse(action: PcWorldAction) {
        if (movementPulseQueue.size < MOVEMENT_PULSE_BUFFER) movementPulseQueue.addLast(action)
    }

    fun updateConfig(newConfig: PcInputConfig) {
        config = newConfig
        heldActions.clear()
        movementPulseQueue.clear()
        recomputeAxes()
    }

    /**
     * Pure-Kotlin dispatch used by unit tests and by the WinUI-shell
     * spec; shares exact logic with the live key path. Returns true
     * when the key was consumed as a world action.
     */
    fun dispatchKeyDirect(
        keyCode: Int,
        down: Boolean,
        shift: Boolean = false,
        ctrl: Boolean = false,
        alt: Boolean = false,
        repeat: Boolean = false,
    ): Boolean = handleKeyEvent(keyCode, down, repeat, shift, ctrl, alt)

    private fun handleKeyEvent(
        keyCode: Int,
        down: Boolean,
        repeat: Boolean,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean,
    ): Boolean {
        // Live rebind capture mode in Settings takes priority, while exempting Esc and Tab.
        val capture = captureListener
        if (capture != null) {
            if (isModifierOnly(keyCode)) return false
            if (keyCode == KeyEvent.VK_ESCAPE) {
                if (down && !repeat) {
                    val cancel = captureCancelListener
                    if (cancel != null) {
                        captureListener = null
                        cancel()
                        return true
                    }
                }
                return false
            }
            if (keyCode == KeyEvent.VK_TAB) {
                // Allow Tab / Shift+Tab to move focus between "Clear Binding", "Cancel", etc.
                return false
            }
            if (captureDialogButtonFocused && isDialogActivationKey(keyCode)) {
                // Let Enter / Space activate the focused dialog button ("Clear Binding" / "Cancel").
                return false
            }
            if (down && !repeat) {
                capture(PcCapturedInput.Keyboard(PcKeyChord(keyCode, shift, ctrl, alt)))
                return true
            }
            return !down
        }

        if (!_worldActive || _textInputFocused || _overlayOpen) return false
        if (!_viewportFocused) return false

        val cfg = config
        if (!cfg.keyboardEnabled) return false

        // Always allow Shift+Tab to leave the 3D viewport even if bare Tab was explicitly bound.
        if (keyCode == KeyEvent.VK_TAB && shift && !ctrl && !alt) return false

        val matchedAction = resolveKeyboardAction(cfg, keyCode, shift, ctrl, alt)
        if (matchedAction == null) {
            // W2 companion fix (Android WorldInput): if modifiers
            // changed while a holdable key was down (e.g. Shift
            // released before Arrow/A/D), still release any held
            // action bound to this physical key so movement never
            // gets stuck — even when the released chord matches
            // nothing at all.
            if (!down && releaseAllHoldingKey(cfg, keyCode)) return true
            return false
        }

        when {
            down -> {
                if (matchedAction.isHold) {
                    // W2: the first down of a holdable action emits
                    // one tap pulse (a rapid tap between frame ticks
                    // still steps); auto-repeat never re-pulses.
                    val newlyPressed = heldActions.add(matchedAction)
                    if (newlyPressed && !repeat) emitMovementPulse(matchedAction)
                    recomputeAxes()
                } else if (!repeat) {
                    onAction?.invoke(matchedAction)
                }
            }
            else -> {
                if (matchedAction.isHold) {
                    // W2 companion fix: releaseAllHoldingKey now
                    // reports whether it freed anything (Android
                    // returns Bool); recompute only when this key
                    // itself removed nothing extra — the release
                    // helper recomputes when it changes anything.
                    val removed = heldActions.remove(matchedAction)
                    val releasedOthers = releaseAllHoldingKey(cfg, keyCode)
                    if (removed && !releasedOthers) recomputeAxes()
                } else {
                    // Release any other hold action sharing this physical key when modifiers changed.
                    releaseAllHoldingKey(cfg, keyCode)
                }
            }
        }
        return true
    }

    fun clearHeld() {
        heldActions.clear()
        // W2: queued tap pulses die with the held state — a tap
        // whose key-up arrived while unfocused never steps later.
        movementPulseQueue.clear()
        recomputeAxes()
    }

    private fun releaseAllHoldingKey(cfg: PcInputConfig, keyCode: Int): Boolean {
        var changed = false
        for (act in heldActions.toList()) {
            if (cfg.keyBindings[act]?.any { it.keyCode == keyCode } == true) {
                heldActions.remove(act)
                changed = true
            }
        }
        if (changed) recomputeAxes()
        return changed
    }

    private fun resolveKeyboardAction(
        cfg: PcInputConfig,
        keyCode: Int,
        shift: Boolean,
        ctrl: Boolean,
        alt: Boolean,
    ): PcWorldAction? {
        // Prefer exact chord match with modifiers first (so Shift+A matches STRAFE_LEFT before A matches TURN_LEFT).
        for ((action, chords) in cfg.keyBindings) {
            if (chords.any { it.matches(keyCode, shift, ctrl, alt) }) return action
        }
        return null
    }

    private fun recomputeAxes() {
        val cfg = config
        var fwd = 0f
        var strafe = 0f
        var up = 0f
        var turn = 0f
        var lookYaw = 0f
        var lookPitch = 0f
        var zoom = 0f

        if (PcWorldAction.MOVE_FORWARD in heldActions) fwd += 1f
        if (PcWorldAction.MOVE_BACKWARD in heldActions) fwd -= 1f
        if (PcWorldAction.STRAFE_LEFT in heldActions) strafe += 1f
        if (PcWorldAction.STRAFE_RIGHT in heldActions) strafe -= 1f
        if (PcWorldAction.TURN_LEFT in heldActions) turn += 1f
        if (PcWorldAction.TURN_RIGHT in heldActions) turn -= 1f
        if (PcWorldAction.JUMP_FLY_UP in heldActions) up += 1f
        if (PcWorldAction.CROUCH_FLY_DOWN in heldActions) up -= 1f
        if (PcWorldAction.ORBIT_LEFT in heldActions) lookYaw -= 1f * cfg.lookSensitivity
        if (PcWorldAction.ORBIT_RIGHT in heldActions) lookYaw += 1f * cfg.lookSensitivity
        if (PcWorldAction.ORBIT_UP in heldActions) lookPitch += 1f * cfg.lookSensitivity
        if (PcWorldAction.ORBIT_DOWN in heldActions) lookPitch -= 1f * cfg.lookSensitivity
        if (PcWorldAction.ZOOM_IN in heldActions) zoom += 1f
        if (PcWorldAction.ZOOM_OUT in heldActions) zoom -= 1f

        axes = PcInputAxesState(
            moveForward = fwd.coerceIn(-1f, 1f),
            moveStrafe = strafe.coerceIn(-1f, 1f),
            moveUp = up.coerceIn(-1f, 1f),
            turnYaw = turn.coerceIn(-1f, 1f),
            lookYaw = lookYaw.coerceIn(-3f, 3f),
            lookPitch = lookPitch.coerceIn(-3f, 3f),
            zoomDelta = zoom.coerceIn(-1f, 1f),
        )
    }

    private fun isDialogActivationKey(code: Int): Boolean = code in setOf(
        KeyEvent.VK_ENTER,
        KeyEvent.VK_SPACE,
    )

    private fun isModifierOnly(code: Int): Boolean = code in setOf(
        KeyEvent.VK_SHIFT,
        KeyEvent.VK_CONTROL,
        KeyEvent.VK_ALT,
        KeyEvent.VK_META,
    )
}

// ---- Single-pointer mouse split -----------------------------------------

/**
 * Which surface owns the one mouse pointer (Android's single-pointer
 * rule, translated: the mouse has one pointer, so ownership is decided
 * at press time and held until release — never re-decided mid-drag).
 */
enum class PcPointerOwner {
    /** No press in flight; motion is unowned. */
    NONE,

    /** The press hit the displayed HUD — the HUD owns the pointer until release; motion never starts a drag. */
    HUD,

    /** The press started a world drag — left/middle button orbits the camera. */
    WORLD_DRAG,

    /** The press started a world pan — right button, Shift+left, or Ctrl+Alt+Shift+left. */
    WORLD_PAN,

    /** The press started an Alt+left-click focus orbit around the clicked world point. */
    WORLD_ALT_ORBIT,
}

/**
 * The tap rule (spec S10, portable numbers): a press counts as a tap
 * when the pointer lifts with Manhattan travel ≤ [TAP_SLOP_PX] AND
 * the press lasted < [TAP_MAX_MS] — or any duration when assistive
 * touch exploration is active (the duration limit is waived, the
 * slop test is NOT — Trap T6). A tap is never reported as "handled"
 * just because the click fired (Trap T5): the handled signal is the
 * routing result (HUD touch sent / world pick opened), never the
 * tap event itself.
 */
object PcTapRule {
    /** Tap slop, px Manhattan (Android `TAP_SLOP_PX = 24`). */
    const val TAP_SLOP_PX = 24

    /** Tap duration limit, ms (Android `TAP_MAX_MS = 500`). */
    const val TAP_MAX_MS = 500L

    fun isTap(manhattanPx: Int, durationMs: Long, explorationActive: Boolean = false): Boolean =
        manhattanPx <= TAP_SLOP_PX && (explorationActive || durationMs < TAP_MAX_MS)
}

/**
 * The single-pointer mouse router (Android WorldScreen's
 * single-pointer HUD/world split + WorldRenderer.Touch, mouse-shaped).
 * The View3DPanel already had this shape ad hoc (`dragButton == 0` =
 * HUD-consumed); this makes it a named, tested rule with explicit
 * capture/release:
 *
 * - Disambiguation is by STATE, not region (S9): while a HUD is
 *   displayed ([hudShown]), a left press addresses the HUD — tap =
 *   HUD touch, drag = HUD pan — and the world is unreachable until
 *   the HUD is hidden (the "Show HUD Attachments" switch, Trap T4).
 *   Without a HUD, a left press orbits and a right (or Shift+left)
 *   press pans.
 * - A second pointer never starts a second action on Android (it
 *   only feeds the pinch ratio); the mouse has one pointer, so the
 *   rule is simply: the owner is decided once at press time and held
 *   until release — never re-decided mid-drag.
 * - [press] decides the owner once, [dragDelta] reports motion for
 *   any owned press (HUD pan included), [release] clears the owner
 *   and reports whether the press was a tap under [PcTapRule].
 * AWT button numbers: 1 = left, 2 = middle, 3 = right.
 */
class PcPointerRouter {
    var owner: PcPointerOwner = PcPointerOwner.NONE
        private set

    /** True when the press just released was a left/HUD tap under [PcTapRule], not a drag. */
    var lastReleaseWasTap: Boolean = false
        private set

    /** True when the press just released was a right-click tap (not a right-drag pan) under [PcTapRule]. */
    var lastReleaseWasRightTap: Boolean = false
        private set

    private var lastPressButton: Int = 0
    private var anchorX: Int = 0
    private var anchorY: Int = 0
    private var lastX: Int = 0
    private var lastY: Int = 0
    private var pressMs: Long = 0L
    private var maxManhattan: Int = 0

    /**
     * Decide the owner for a press at [x], [y]. [hudHit] is true when
     * the press hit a visible HUD face (the renderer's CPU ray picker);
     * [hudShown] is true when at least one HUD is visible; [hudEditMode]
     * is true when the user has enabled HUD layout/pan edit mode.
     * Left-clicks capture [PcPointerOwner.HUD] only when [hudHit] is true
     * or when [hudShown] && [hudEditMode]; clicking empty viewport space
     * while HUDs are visible falls through to world orbit.
     * [shiftDown] turns a left press into a pan; [ctrlDown] + [altDown] +
     * [shiftDown] pans; [altDown] + left starts a focus orbit
     * ([PcPointerOwner.WORLD_ALT_ORBIT]).
     */
    fun press(
        button: Int,
        hudHit: Boolean,
        hudShown: Boolean,
        shiftDown: Boolean,
        x: Int = 0,
        y: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
        altDown: Boolean = false,
        ctrlDown: Boolean = false,
        hudEditMode: Boolean = false,
    ): PcPointerOwner {
        lastPressButton = button
        anchorX = x; anchorY = y; lastX = x; lastY = y
        pressMs = nowMs
        maxManhattan = 0
        lastReleaseWasTap = false
        lastReleaseWasRightTap = false
        owner = when {
            button == 1 && (hudHit || (hudShown && hudEditMode)) -> PcPointerOwner.HUD
            button == 1 && ctrlDown && altDown && shiftDown -> PcPointerOwner.WORLD_PAN
            button == 1 && altDown -> PcPointerOwner.WORLD_ALT_ORBIT
            button == 3 -> PcPointerOwner.WORLD_PAN
            button == 1 && shiftDown -> PcPointerOwner.WORLD_PAN
            button == 1 || button == 2 -> PcPointerOwner.WORLD_DRAG
            else -> PcPointerOwner.NONE
        }
        return owner
    }

    /**
     * The (dx, dy) since the last motion event while any owner holds
     * the pointer (HUD pan included), or null when no press owns it.
     * A HUD-owned press keeps its anchor fresh but never orbits.
     */
    fun dragDelta(x: Int, y: Int): Pair<Int, Int>? {
        if (owner == PcPointerOwner.NONE) {
            lastX = x; lastY = y
            return null
        }
        val dx = x - lastX
        val dy = y - lastY
        lastX = x; lastY = y
        val manhattan = abs(x - anchorX) + abs(y - anchorY)
        if (manhattan > maxManhattan) maxManhattan = manhattan
        return dx to dy
    }

    /**
     * Release the pointer (mouse capture released). Returns the owner
     * the press had; [lastReleaseWasTap] reports the S10 tap rule
     * for that press.
     */
    fun release(nowMs: Long = System.currentTimeMillis(), explorationActive: Boolean = false): PcPointerOwner {
        val prev = owner
        val isTapGesture = PcTapRule.isTap(maxManhattan, nowMs - pressMs, explorationActive)
        lastReleaseWasTap = (prev == PcPointerOwner.WORLD_DRAG || prev == PcPointerOwner.HUD) && isTapGesture
        lastReleaseWasRightTap = (prev == PcPointerOwner.WORLD_PAN && lastPressButton == 3) && isTapGesture
        owner = PcPointerOwner.NONE
        return prev
    }

    /** True while a world drag, pan, or Alt+orbit is in flight (HUD ownership is not a camera drag). */
    fun ownsDrag(): Boolean =
        owner == PcPointerOwner.WORLD_DRAG ||
            owner == PcPointerOwner.WORLD_PAN ||
            owner == PcPointerOwner.WORLD_ALT_ORBIT

    /** True while the current owner pans (right button, Shift+left, or Ctrl+Alt+Shift+left); false for orbit drags. */
    val isPan: Boolean get() = owner == PcPointerOwner.WORLD_PAN

    /** True while the current owner is an Alt+left-click focus orbit. */
    val isAltOrbit: Boolean get() = owner == PcPointerOwner.WORLD_ALT_ORBIT
}

/**
 * Collision-free virtual-node IDs (Trap T2 — spec S2): Android tags
 * the localId into 28 bits (`0x1000_0000 | id & 0x0FFF_FFFF` HUD,
 * `0x2000_0000 | …` scene), so two objects sharing low 28 bits
 * would collide. SL localIds are 32-bit, so this file tags the FULL
 * 32-bit id in the high word instead: HUD `0x1_0000_0000 | id`,
 * scene `0x2_0000_0000 | id`. A HUD node and a world node for the
 * same object can never collide, and neither can two different
 * objects (within the 32-bit localId space).
 */
object PcVirtualNodeId {
    fun hudVirtualId(localId: Long): Long = 0x1_0000_0000L or (localId and 0xFFFF_FFFFL)
    fun sceneVirtualId(localId: Long): Long = 0x2_0000_0000L or (localId and 0xFFFF_FFFFL)
}

/**
 * The portable single-pointer control numbers (spec §2/§6-T12 —
 * identical on every platform): D-pad tap = 350 ms step nudge,
 * turn step 0.28 rad, camera zoom step 1.4 m; HUD scale step 0.15
 * clamped [0.4, 1.9]; HUD pan clamped ±1.5 view units.
 *
 * KNOWN GAP (Trap T3): the old touch pad offered strafe; the new
 * D-pad offers turn instead, and strafe is hardware/keyboard-only
 * (`strafe = hwStrafe` on Android). The D-pad is NOT a full
 * replacement for the pad — touch-only users cannot strafe. The
 * bridge keeps keyboard strafe (Shift+A/D) and records the gap
 * here rather than presenting the D-pad as complete.
 */
object PcHudControls {
    /** D-pad / fly tap = a 350 ms step pulse, then stop. */
    const val STEP_NUDGE_MS = 350L

    /** One D-pad turn tap orbits this far, radians. */
    const val STEP_TURN_RAD = 0.28f

    /**
     * A D-pad press held this long or longer is a sustained hold, not
     * a tap (Android WorldScreen `DPAD_HOLD_THRESHOLD_MS = 220L`):
     * the hold already moves via the dispatch loop, so the button's
     * tap-step must not fire as well. Windows has no on-screen D-pad
     * in the bridge (DPAD is Settings-only; the WinUI 3 shell owns
     * the D-pad UI) — this is the shell's tap-vs-hold rule, kept
     * here next to the step numbers so both surfaces share it.
     */
    const val DPAD_HOLD_THRESHOLD_MS = 220L

    /**
     * True when a D-pad press lasting [pressDurationMs] must NOT fire
     * its tap-step (Android `DirectionalPadButton.onClick`: suppress
     * when the press lasted ≥ [DPAD_HOLD_THRESHOLD_MS]).
     */
    fun shouldSuppressStepClick(pressDurationMs: Long): Boolean =
        pressDurationMs >= DPAD_HOLD_THRESHOLD_MS

    /** One zoom-button tap moves the camera this far, metres. */
    const val CAMERA_ZOOM_STEP_METERS = 1.4f

    /** One HUD-scale-button tap scales by this much. */
    const val HUD_SCALE_STEP = 0.15f

    /** HUD scale clamp (Android `HUD_SCALE_MIN/MAX`), also [HudDisplayState]'s clamp. */
    const val HUD_SCALE_MIN = 0.4f
    const val HUD_SCALE_MAX = 1.9f

    /** HUD pan clamp, view units (Android `HUD_OFFSET_MAX = 1.5`). */
    const val HUD_OFFSET_MAX = 1.5f

    /** One HUD-scale step, clamped [0.4, 1.9]. */
    fun hudScaleStep(scale: Float, up: Boolean): Float =
        (scale + if (up) HUD_SCALE_STEP else -HUD_SCALE_STEP).coerceIn(HUD_SCALE_MIN, HUD_SCALE_MAX)

    /**
     * The HUD pan offset after dragging [deltaPx] on a viewport
     * [viewHeightPx] tall (Android: offset -= delta / (height/2)),
     * clamped to ±[HUD_OFFSET_MAX].
     */
    fun hudPanOffset(current: Float, deltaPx: Int, viewHeightPx: Int): Float =
        (current - deltaPx / (viewHeightPx / 2f).coerceAtLeast(1f)).coerceIn(-HUD_OFFSET_MAX, HUD_OFFSET_MAX)

    /** One D-pad step: forward/back cancel, left/right cancel; turn is a single [STEP_TURN_RAD] orbit step. */
    data class DpadStep(val forward: Float, val turnRad: Float)

    fun dpadStep(forwardHeld: Boolean, backHeld: Boolean, leftHeld: Boolean, rightHeld: Boolean): DpadStep {
        val fwd = (if (forwardHeld) 1f else 0f) - (if (backHeld) 1f else 0f)
        val turn = (if (rightHeld) 1f else 0f) - (if (leftHeld) 1f else 0f)
        return DpadStep(fwd, turn * STEP_TURN_RAD)
    }
}

/**
 * The virtual-node freshness cache (spec S7, Trap T11): node bounds
 * are cached at most [NODE_CACHE_TTL_MS] and any HUD select / scale /
 * reset — AND any HUD drag-pan — invalidates them. Android
 * invalidates only on select/scale/reset, so a drag-pan leaves
 * TalkBack bounds stale; this cache invalidates on every HUD
 * transform change, pan included.
 */
class PcNodeCache {
    private var builtAtMs: Long? = null

    /** True when cached nodes built at [builtMs] are still fresh at [nowMs]. */
    fun isFresh(nowMs: Long, builtMs: Long?): Boolean =
        builtMs != null && nowMs - builtMs < NODE_CACHE_TTL_MS

    /** Mark the cache built now. */
    fun markBuilt(nowMs: Long) {
        builtAtMs = nowMs
    }

    /** Invalidate — call on any HUD transform change, including drag-pan. */
    fun invalidate() {
        builtAtMs = null
    }

    fun isFreshNow(nowMs: Long): Boolean = isFresh(nowMs, builtAtMs)

    companion object {
        /** Node cache lifetime, ms (Android `NODE_CACHE_TTL_MS = 750`). */
        const val NODE_CACHE_TTL_MS = 750L
    }
}

/** The outcome of resolving a HUD-prim accessibility activation (spec S6 — the decision, not the send). */
sealed class PcHudActivation {
    /** A real pick exists: send this touch (FaceIndex + UV + ST from the pick). */
    data class Touch(val pick: HudPickResult) : PcHudActivation()

    /**
     * No pick exists (geometry still streaming, or the centre is
     * hollow): Android falls back to face 0 / centre UV and still
     * sends. The bridge WITHHOLDS the send — the ST coordinates
     * need a real face texture transform from [HudPicker], which is
     * stubbed — and reports the intended fallback instead, so the
     * WinUI shell (with a real picker) can send it. Never a silent
     * no-op: the caller must surface this, not swallow it.
     */
    data class FallbackPending(val localId: Long, val faceIndex: Int = 0, val u: Float = 0.5f, val v: Float = 0.5f) : PcHudActivation()

    /** No HUD prim exists at this id — nothing to activate. */
    data object NoTarget : PcHudActivation()
}

/** One HUD control in the world's Tab order (kind STATUS is announced, never focused). */
data class PcHudControl(val id: String, val label: String, val kind: PcHudControlKind)

enum class PcHudControlKind { BUTTON, STATUS }

/**
 * The accessible world surface (Android WorldSurfaceView + the
 * WorldScreen live region + HudRenderer.virtualNodes, Windows-shaped).
 *
 * What the bridge can honestly expose TODAY:
 * - [worldStatusText]: the telemetry strip as plain text — the
 *   screen-reader / status-bar line for the world view (Android's
 *   two-line strip, text form).
 * - [hudControlFocusOrder]: the pinned Tab order of the HUD controls
 *   (Android's visual order: status strip, zoom, HUD scale, fly,
 *   toggles, D-pad). Swing buttons are natively Tab-focusable and
 *   Enter/Space-activatable; this list pins the ORDER the WinUI 3
 *   shell implements with UIA Tab navigation.
 * - [virtualNodes]: the worn HUD linkset's prims as labelled,
 *   bounded nodes (Android's TalkBack virtual nodes, same label
 *   rules + the same 36 px minimum target), projected through the
 *   bridge's own [Hud] fit math. The bridge has no screen-reader
 *   host for them — they are the data the WinUI 3 shell renders as
 *   UIA elements (see `winui/mirror78-windows-followup.md`).
 * - [virtualPrimTouchPosition]: the HUD touch position for an a11y
 *   activation. It does NOT send a touch — that still needs a real
 *   FaceIndex + ST from [HudPicker], which is stubbed (HUD
 *   contract §6: never fabricate a FaceIndex/ST).
 */
object PcWorldSurfaceA11y {
    /**
     * Minimum target for a virtual node, px (Trap T1 — ONE floor of
     * ≥48 dp for HUD and world nodes alike; Windows dp ≈ px at 96
     * DPI, so 48 px here. Android's 36 px HUD floor is NOT copied:
     * on a 3× screen it is ~12 dp, far below any accessibility
     * floor).
     */
    const val MIN_TARGET_PX = 48

    /**
     * The world view's status line as plain text (Android's telemetry
     * strip: objects drawn/region, culled, fps, VRAM, avatars,
     * attachments, particles, sun shadows, pending meshes/textures).
     */
    fun worldStatusText(
        objectsDrawn: Int,
        objectsInRegion: Int,
        culled: Int,
        fps: Int,
        vramUsedMb: Int,
        avatars: Int,
        attachments: Int,
        particles: Int,
        sunShadowsActive: Boolean,
        meshesPending: Int,
        texturesPending: Int,
    ): String {
        val cullSuffix = if (culled > 0) " ($culled culled)" else ""
        val attachSuffix = if (attachments > 0) " · $attachments att" else ""
        val shadowSuffix = if (sunShadowsActive) " · CSM" else ""
        val first = "$objectsDrawn/$objectsInRegion objs$cullSuffix · $fps fps · ${vramUsedMb}MB"
        val second = "$avatars avatars$attachSuffix · $particles ptcl$shadowSuffix"
        val pending = if (meshesPending > 0 || texturesPending > 0) {
            "loading: $meshesPending meshes, $texturesPending textures"
        } else null
        return listOfNotNull(first, second, pending).joinToString("\n")
    }

    /**
     * The pinned Tab order of the HUD controls (Android WorldScreen
     * visual order: status strip, Zen toggle, D-pad, bottom-end zoom /
     * HUD scale / fly). The status strip is STATUS (announced, never
     * focused); everything else is a BUTTON (Enter/Space activates).
     */
    fun hudControlFocusOrder(): List<PcHudControl> = listOf(
        PcHudControl("world_status", "World status", PcHudControlKind.STATUS),
        PcHudControl("toggle_zen", "Enter Zen 3D mode", PcHudControlKind.BUTTON),
        PcHudControl("dpad_up", "Up", PcHudControlKind.BUTTON),
        PcHudControl("dpad_left", "Left", PcHudControlKind.BUTTON),
        PcHudControl("dpad_right", "Right", PcHudControlKind.BUTTON),
        PcHudControl("dpad_down", "Down", PcHudControlKind.BUTTON),
        PcHudControl("zoom_out", "Zoom out", PcHudControlKind.BUTTON),
        PcHudControl("zoom_in", "Zoom in", PcHudControlKind.BUTTON),
        PcHudControl("hud_scale_down", "Decrease HUD scale", PcHudControlKind.BUTTON),
        PcHudControl("hud_scale_up", "Increase HUD scale", PcHudControlKind.BUTTON),
        PcHudControl("hud_scale_reset", "Reset HUD scale and position", PcHudControlKind.BUTTON),
        PcHudControl("fly_up", "Fly up", PcHudControlKind.BUTTON),
        PcHudControl("fly_down", "Fly down", PcHudControlKind.BUTTON),
        PcHudControl("toggle_fly", "Toggle fly", PcHudControlKind.BUTTON),
        PcHudControl("toggle_hud", "Hide / Show HUD", PcHudControlKind.BUTTON),
    )

    /**
     * The a11y label for one HUD prim (Android HudRenderer.virtualNodes
     * label rules verbatim): name + hover text when both exist and
     * differ, else whichever exists, else "<root> Button"; suffixed
     * with "(<root>, Link N)" in a multi-prim linkset, "(Link 1)"
     * when a lone prim has neither name nor hover text, "(HUD)"
     * otherwise. [hoverText] is the prim's first non-blank text line,
     * truncated to 64 chars (Android takes the same slice).
     */
    fun hudA11yLabel(
        knownName: String?,
        hoverText: String?,
        linkNumber: Int,
        linkCount: Int,
        rootLabel: String,
    ): String {
        val hover = hoverText?.lineSequence()?.map { it.trim() }
            ?.firstOrNull { it.isNotEmpty() }?.take(64)
        val base = buildString {
            when {
                knownName != null && hover != null && !knownName.equals(hover, ignoreCase = true) -> {
                    append(knownName).append(": ").append(hover)
                }
                knownName != null -> append(knownName)
                hover != null -> append(hover)
                else -> append(rootLabel).append(" Button")
            }
            if (linkCount > 1) {
                append(" (").append(rootLabel).append(", Link ").append(linkNumber).append(')')
            } else if (knownName == null && hover == null) {
                append(" (Link 1)")
            } else {
                append(" (HUD)")
            }
        }
        return base
    }

    /**
     * Project the worn HUD linkset's prims into 2D screen nodes for
     * screen-reader exploration (Android HudRenderer.virtualNodes,
     * through the bridge's [Hud] fit math: linkset-local corners →
     * [Hud.HudFit.toScreen] → pixel rects). Nodes are sorted by
     * (top / 24, left, -priority) like Android's; off-screen prims
     * are skipped; rects smaller than [MIN_TARGET_PX] are expanded
     * around their centre. [nameOf] resolves a prim's full id to its
     * known name (the session's name cache); the root label falls
     * back to "HUD <attach point>" then "HUD".
     */
    fun virtualNodes(
        members: List<SimObject>,
        rootLocalId: Long,
        bounds: Hud.HudBounds,
        fit: Hud.HudFit,
        viewWidth: Int,
        viewHeight: Int,
        nameOf: (app.linkpoint.base.Uuid) -> String? = { null },
        transforms: Map<Long, Pair<Vec3, app.linkpoint.core.scene.Quat>>? = null,
    ): List<PcHudA11yNode> {
        if (viewWidth <= 0 || viewHeight <= 0 || members.isEmpty()) return emptyList()
        val root = members.firstOrNull { it.localId == rootLocalId } ?: return emptyList()
        val resolvedTransforms = transforms ?: Hud.linksetTransforms(members)
        val aspect = (viewWidth.toFloat() / viewHeight.coerceAtLeast(1)).coerceAtLeast(0.1f)
        val rootLabel = root.fullId?.let { nameOf(it) }?.trim()?.takeIf { it.isNotEmpty() }
            ?: AttachmentPoint.fromId(Hud.decodeAttachPoint(root.state))?.let { "HUD ${it.name}" }
            ?: "HUD"
        val out = ArrayList<PcHudA11yNode>(members.size)
        for ((idx, obj) in members.withIndex()) {
            val (pos, rot) = resolvedTransforms[obj.localId] ?: continue
            var minPx = Float.MAX_VALUE
            var maxPx = -Float.MAX_VALUE
            var minPy = Float.MAX_VALUE
            var maxPy = -Float.MAX_VALUE
            var frontZ = -Float.MAX_VALUE
            val hx = abs(obj.scale.x) / 2f
            val hy = abs(obj.scale.y) / 2f
            val hz = abs(obj.scale.z) / 2f
            for (sx in floatArrayOf(-hx, hx)) for (sy in floatArrayOf(-hy, hy)) for (sz in floatArrayOf(-hz, hz)) {
                val local = pos + rot.rotate(Vec3(sx, sy, sz))
                val screen = fit.toScreen(local)
                val px = ((screen.x / aspect) + 1f) * 0.5f * viewWidth
                val py = (1f - screen.y) * 0.5f * viewHeight
                if (px < minPx) minPx = px
                if (px > maxPx) maxPx = px
                if (py < minPy) minPy = py
                if (py > maxPy) maxPy = py
                if (screen.z > frontZ) frontZ = screen.z
            }
            if (maxPx < 0f || minPx > viewWidth.toFloat() || maxPy < 0f || minPy > viewHeight.toFloat()) continue
            val cx = ((minPx + maxPx) * 0.5f).coerceIn(0f, viewWidth.toFloat())
            val cy = ((minPy + maxPy) * 0.5f).coerceIn(0f, viewHeight.toFloat())
            var left = minPx.toInt().coerceIn(0, viewWidth - 1)
            var right = maxPx.toInt().coerceIn(left + 1, viewWidth)
            var top = minPy.toInt().coerceIn(0, viewHeight - 1)
            var bottom = maxPy.toInt().coerceIn(top + 1, viewHeight)
            val minTarget = minOf(MIN_TARGET_PX, viewWidth, viewHeight).coerceAtLeast(1)
            if (right - left < minTarget) {
                val half = minTarget / 2
                left = (cx.toInt() - half).coerceIn(0, (viewWidth - minTarget).coerceAtLeast(0))
                right = (left + minTarget).coerceAtMost(viewWidth)
            }
            if (bottom - top < minTarget) {
                val half = minTarget / 2
                top = (cy.toInt() - half).coerceIn(0, (viewHeight - minTarget).coerceAtLeast(0))
                bottom = (top + minTarget).coerceAtMost(viewHeight)
            }
            val knownName = obj.fullId?.let { nameOf(it) }?.trim()?.takeIf { it.isNotEmpty() }
            val label = hudA11yLabel(knownName, obj.text, idx + 1, members.size, rootLabel)
            val priority = (if (idx > 0) 10f else 0f) + frontZ
            out += PcHudA11yNode(
                label = label,
                left = left, top = top, right = right, bottom = bottom,
                localId = obj.localId,
                virtualId = PcVirtualNodeId.hudVirtualId(obj.localId),
                centerXPx = cx, centerYPx = cy,
                hitPriority = priority,
            )
        }
        out.sortWith(compareBy({ it.top / 24 }, { it.left }, { -it.hitPriority }))
        return out
    }

    /**
     * Project 2D screen-reader nodes for ALL visible HUD layers (back-to-front),
     * matching Android `SharedHudPassCoordinator.virtualNodes`: front layers
     * receive higher `hitPriority` (`orderIndex * 20f`) so overlapping controls
     * sort front-most first.
     */
    fun hudA11yNodes(
        layersBackToFront: List<HudPicker.HudPickLayer>,
        viewWidth: Int,
        viewHeight: Int,
        nameOf: (app.linkpoint.base.Uuid) -> String? = { null },
    ): List<PcHudA11yNode> {
        if (layersBackToFront.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return emptyList()
        val out = ArrayList<PcHudA11yNode>()
        for ((orderIndex, layer) in layersBackToFront.withIndex()) {
            val layerNodes = virtualNodes(
                members = layer.members,
                rootLocalId = layer.rootLocalId,
                bounds = layer.bounds,
                fit = layer.fit,
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                nameOf = nameOf,
                transforms = layer.transforms,
            )
            val priorityBoost = orderIndex * 20f
            for (node in layerNodes) {
                out += if (priorityBoost != 0f) node.copy(hitPriority = node.hitPriority + priorityBoost) else node
            }
        }
        out.sortWith(compareBy({ it.top / 24 }, { it.left }, { -it.hitPriority }))
        return out
    }

    /**
     * The HUD touch position for an a11y activation of [localId] at
     * its node's centre (Android
     * HudRenderer.activateVirtualPrim's fallback: centre UV when no
     * pick exists). Returns the (hx, hy) pair for
     * [Hud.sendHudTouch] — it does NOT send anything itself, because
     * the send needs a real FaceIndex + ST from [HudPicker].
     */
    fun virtualPrimTouchPosition(
        point: AttachmentPoint,
        centerX: Int,
        centerY: Int,
        viewWidth: Int,
    ): Pair<Float, Float> = Hud.hudTouch(point, viewWidth, centerX, centerY)

    /**
     * Resolve a HUD-prim a11y activation (spec S6): with a real pick,
     * the touch sends from the pick; without one, the decision is
     * the face-0 / centre-UV fallback — reported as
     * [PcHudActivation.FallbackPending], never sent silently and
     * never silently dropped. A [localId] with no HUD prim at all
     * resolves to [PcHudActivation.NoTarget].
     */
    fun resolveHudActivation(
        localId: Long,
        members: List<SimObject>,
        pick: HudPickResult?,
    ): PcHudActivation {
        if (members.none { it.localId == localId }) return PcHudActivation.NoTarget
        if (pick != null) return PcHudActivation.Touch(pick)
        return PcHudActivation.FallbackPending(localId)
    }

    /**
     * Resolve a screen-reader HUD activation across all visible HUD layers
     * by running real CPU ray picking ([HudPicker.pick]) at `(centerX, centerY)`.
     * Preserves full linkset parent-chain transforms while filtering hits to
     * [localId]. Returns [PcHudActivation.Touch] when the ray hits a valid face,
     * [PcHudActivation.FallbackPending] when the target prim exists but geometry
     * is still streaming or hollow at centre, and [PcHudActivation.NoTarget]
     * when [localId] is not in any visible HUD layer.
     */
    fun resolveHudActivation(
        localId: Long,
        layersBackToFront: List<HudPicker.HudPickLayer>,
        centerX: Int,
        centerY: Int,
        viewWidth: Int,
        viewHeight: Int,
        facesFor: (SimObject) -> List<MeshFace>? = { HudPicker.defaultFacesFor(it) },
    ): PcHudActivation {
        val ownerLayer = layersBackToFront.asReversed().firstOrNull { layer ->
            layer.members.any { it.localId == localId }
        } ?: return PcHudActivation.NoTarget
        val pick = HudPicker.pick(
            members = ownerLayer.members,
            bounds = ownerLayer.bounds,
            fit = ownerLayer.fit,
            viewportW = viewWidth,
            viewportH = viewHeight,
            touchX = centerX,
            touchY = centerY,
            facesFor = facesFor,
            targetLocalId = localId,
            transforms = ownerLayer.transforms,
            primAabbs = ownerLayer.primAabbs,
        )
        return resolveHudActivation(localId, ownerLayer.members, pick)
    }

    /**
     * The scene-node label (spec S4): avatar — `"<name>, Resident,
     * <d> meters"` (fallback `"Resident #<localId>"`); object —
     * `"<name[: hoverText]>, Interactive object|Object, <d>
     * meters"` (hover text truncated to 48 chars; "Interactive
     * object" when scripted, named, or hover-texted, else "Object";
     * unnamed object → `"Object #<id>, Object, <d> meters"`).
     * Distances print with one decimal, as Android formats them.
     */
    fun sceneNodeLabel(target: PcSceneTarget): String {
        val d = "%.1f".format(target.distanceM)
        if (target.isAvatar) {
            val name = target.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Resident #${target.localId}"
            return "$name, Resident, $d meters"
        }
        val hover = target.hoverText?.lineSequence()?.map { it.trim() }
            ?.firstOrNull { it.isNotEmpty() }?.take(48)
        val name = target.name?.trim()?.takeIf { it.isNotEmpty() }
        val role = if (target.scripted || name != null || hover != null) "Interactive object" else "Object"
        val head = when {
            name != null && hover != null && !name.equals(hover, ignoreCase = true) -> "$name: $hover"
            hover != null -> hover
            name != null -> name
            else -> "Object #${target.localId}"
        }
        return "$head, $role, $d meters"
    }

    /**
     * The bounded scene-node set (spec S4): at most
     * [MAX_VIRTUAL_SCENE_NODES] targets within
     * [MAX_A11Y_SCENE_DISTANCE_M], root objects + avatars only
     * (self excluded, attachments excluded, off-screen excluded).
     * Prioritised when scripted, named, or hover-texted; unnamed
     * unscripted prims fill only up to the cap. Rects smaller than
     * [MIN_TARGET_PX] expand around their centre (the T1 single
     * floor), clamped inside the view. Ordering: HUD nodes first,
     * then scene nodes — the caller concatenates in that order;
     * scene nodes sort by distance, nearest first.
     */
    fun selectSceneTargets(
        candidates: List<PcSceneTarget>,
        viewWidth: Int,
        viewHeight: Int,
    ): List<PcSceneA11yNode> {
        val eligible = candidates.filter {
            it.isRoot && !it.isSelf && it.distanceM <= MAX_A11Y_SCENE_DISTANCE_M && it.screenRect != null
        }
        val prioritised = eligible.filter { it.scripted || !it.name.isNullOrBlank() || !it.hoverText.isNullOrBlank() }
        val fallback = eligible.filter { !it.scripted && it.name.isNullOrBlank() && it.hoverText.isNullOrBlank() }
        val picked = (prioritised.sortedBy { it.distanceM } + fallback.sortedBy { it.distanceM })
            .take(MAX_VIRTUAL_SCENE_NODES)
        return picked.map { t ->
            val r = t.screenRect!!
            val cx = (r[0] + r[2]) / 2
            val cy = (r[1] + r[3]) / 2
            var left = r[0]; var right = r[2]; var top = r[1]; var bottom = r[3]
            if (right - left < MIN_TARGET_PX) {
                val half = MIN_TARGET_PX / 2
                left = (cx - half).coerceIn(0, (viewWidth - MIN_TARGET_PX).coerceAtLeast(0))
                right = (left + MIN_TARGET_PX).coerceAtMost(viewWidth)
            }
            if (bottom - top < MIN_TARGET_PX) {
                val half = MIN_TARGET_PX / 2
                top = (cy - half).coerceIn(0, (viewHeight - MIN_TARGET_PX).coerceAtLeast(0))
                bottom = (top + MIN_TARGET_PX).coerceAtMost(viewHeight)
            }
            val role = if (t.isAvatar) "Resident" else {
                val hover = t.hoverText?.trim()?.takeIf { it.isNotEmpty() }
                if (t.scripted || !t.name.isNullOrBlank() || hover != null) "Interactive object" else "Object"
            }
            PcSceneA11yNode(
                label = sceneNodeLabel(t),
                left = left, top = top, right = right, bottom = bottom,
                localId = t.localId,
                virtualId = PcVirtualNodeId.sceneVirtualId(t.localId),
                distanceM = t.distanceM,
                roleDescription = role,
            )
        }
    }

    /** True when the scene targets should be re-selected (spec S4: at most every 1 s). */
    fun shouldReselectSceneTargets(lastSelectMs: Long?, nowMs: Long): Boolean =
        lastSelectMs == null || nowMs - lastSelectMs >= SCENE_RESELECT_INTERVAL_MS

    /**
     * The spoken binding-row label (spec S16): `"<Action label>,
     * Primary Key: <label>"` — the format the settings screen
     * exposes for each rebind row (same for Alternate Key and
     * Controller Button). "Unbound" when the slot is empty.
     * Gamepad codes are Android `KeyEvent` button codes, labelled
     * by [PcKeyChord.gamepadButtonLabel] — never by AWT key text,
     * which would read them as numpad keys.
     */
    fun bindingRowLabel(action: PcWorldAction, slot: String, chord: PcKeyChord?, gamepadCode: Int = 0): String {
        val bound = when {
            chord != null -> chord.displayLabel()
            gamepadCode != 0 -> PcKeyChord.gamepadButtonLabel(gamepadCode)
            else -> "Unbound"
        }
        return "${action.label}, $slot: $bound"
    }

    /** Scene-node cap (Android `MAX_VIRTUAL_SCENE_NODES = 20`). */
    const val MAX_VIRTUAL_SCENE_NODES = 20

    /** Scene-node range, metres (Android `MAX_A11Y_SCENE_DISTANCE = 64 m`). */
    const val MAX_A11Y_SCENE_DISTANCE_M = 64f

    /** Scene-target re-selection interval, ms (Android `A11Y_SYNC_INTERVAL_NS = 1 s`). */
    const val SCENE_RESELECT_INTERVAL_MS = 1000L
}

/** One worn HUD prim as a screen-reader node (Android VirtualWorldNode, bridge-shaped). */
data class PcHudA11yNode(
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val localId: Long,
    val virtualId: Long,
    val centerXPx: Float,
    val centerYPx: Float,
    val hitPriority: Float,
    val roleDescription: String = "HUD button",
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** One candidate world object for the bounded scene-node set (spec S4). [screenRect] is the already-projected pixel rect — projection through the live camera is the renderer's job; this file owns selection + labelling. */
data class PcSceneTarget(
    val localId: Long,
    val isAvatar: Boolean,
    /** True for the agent's own avatar — always excluded. */
    val isSelf: Boolean,
    /** Only root objects (parentId == 0) are eligible. */
    val isRoot: Boolean,
    val name: String?,
    val hoverText: String?,
    /** The simulator's scripted flag (FLAG_OBJECT_SCRIPTED = 0x4). */
    val scripted: Boolean,
    val distanceM: Float,
    /** Projected pixel rect (left, top, right, bottom), or null when the object is off-screen / behind the camera. */
    val screenRect: IntArray?,
)

/** One world object as a screen-reader node (Android scene virtual node, bridge-shaped). */
data class PcSceneA11yNode(
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val localId: Long,
    val virtualId: Long,
    val distanceM: Float,
    val roleDescription: String,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

// ---- Per-account controls store -----------------------------------------

/**
 * The shell's per-account controls settings file, next to the app
 * (the AccessibilityStore / Omnifilter precedent: a file next to the
 * app; the WinUI 3 shell pins the executable-relative `Controls\`
 * subdirectory beside `LinkpointWinUI.exe` per
 * `docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`).
 * The file carries the `v=1` config text under
 * the `# linkpoint-controls-settings v1` header; a missing or
 * unreadable file fails safe to [PcInputConfig.DEFAULT], and a bad
 * file never throws — [PcInputConfig.parse] ignores bad lines.
 */
object PcControlsStore {
    const val FORMAT_HEADER = "# linkpoint-controls-settings v1"
    const val FILE_PREFIX = "controls-"
    const val FILE_SUFFIX = ".txt"

    fun settingsFile(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, FILE_PREFIX + accountSlug(gridKey, username) + FILE_SUFFIX)

    fun readText(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): String? =
        AtomicFiles.readTextOrNull(settingsFile(gridKey, username, dir))

    /** Missing or unreadable settings fail safe to the defaults. No file is created by a load. */
    fun loadSettings(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): PcInputConfig {
        val text = readText(gridKey, username, dir) ?: return PcInputConfig.DEFAULT
        return PcInputConfig.parse(text)
    }

    fun saveSettings(config: PcInputConfig, gridKey: String, username: String, dir: File = AtomicFiles.appDir()) {
        AtomicFiles.writeText(
            settingsFile(gridKey, username, dir),
            FORMAT_HEADER + "\n" + config.serialize(),
        )
    }
}

/**
 * The per-row capability keys for this cycle's surface (the
 * AccessibilitySettings `ACCESSIBILITY_CAPABILITIES` pattern).
 * `true` = the row is live in this bridge, `false` = disabled or
 * not yet built — the WinUI shell reads this map until the claim
 * freezes the C-ABI names.
 */
val CONTROLS_CAPABILITIES: Map<String, Boolean> = mapOf(
    "controls_keyboard_bindings_model" to true,
    "controls_keyboard_rebind_ui" to false, // model + store landed; no Swing Controls section yet (follow-up)
    "controls_viewport_focus_gates" to true,
    "controls_pointer_split" to true,
    "controls_hud_a11y_nodes" to true, // model only — the bridge has no screen-reader host; WinUI renders them as UIA
    "controls_hud_a11y_activate" to true, // live CPU ray picker via HudPicker.pick across all visible HUDs
    "controls_gamepad_table" to true, // stored for format parity; actuated via GameControl (U-55), not this table
)
