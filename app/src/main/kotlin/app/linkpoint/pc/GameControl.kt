package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.input.GameControl
import app.linkpoint.core.input.GameControlAxis
import app.linkpoint.core.input.GameControlAxisOptions
import app.linkpoint.core.input.GameControlButton
import app.linkpoint.core.input.GameControlMiscAction
import app.linkpoint.core.input.GameControlMode
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.Component
import java.awt.MouseInfo
import java.io.File
import java.util.EnumSet
import javax.swing.SwingUtilities
import javax.swing.Timer as SwingTimer

/**
 * Game controller / joystick support — the Windows bridge adapter (design
 * §14 U-55, mirror cycle 56). The core half landed in linkpoint-base
 * remote main f251ca87 (landing a87bd38f):
 * `app.linkpoint.core.input.GameControl` — the canonical axes/buttons,
 * semantic slots, calibration, trigger fan-out/merge, the default mode
 * mappings verbatim, keyboard translation, `computeServerState` /
 * `computeActions`, run hysteresis, `GameControlEngine`, the region gate —
 * plus the full 32-bit `AgentControl` table (ALWAYS_RUN deleted: it is
 * NUDGE_AT_POS, bit 19), GameControlData High 33 send-only,
 * AgentRequestSit High 6, and the session verbs (`feedGameControlInput`,
 * `setGameControlMode`, cursor position/buttons, sit/stand one-pulse,
 * `requestSitOnObject`). This file is the shell half: it owns the
 * platform adapter and nothing the core owns.
 *
 * XInput mapping (Microsoft XInput.h — the Windows expression of the
 * core's canonical SDL-convention surface):
 * - Buttons: A→SOUTH, B→EAST, X→WEST, Y→NORTH, BACK→SELECT,
 *   GUIDE→HOME, START→START, LEFT_THUMB→LEFT_STICK,
 *   RIGHT_THUMB→RIGHT_STICK, LEFT_SHOULDER→LEFT_SHOULDER,
 *   RIGHT_SHOULDER→RIGHT_SHOULDER, DPAD_*→DPAD_*.
 * - Sticks: sThumbLX→LEFT_X, sThumbLY→LEFT_Y, sThumbRX→RIGHT_X,
 *   sThumbRY→RIGHT_Y, with the Y axes NEGATED — XInput reports stick-up
 *   as positive, the core's SDL convention reports it as negative, so
 *   stick-up must stay forward (core F55.1).
 * - Triggers: bLeftTrigger→LEFT_TRIGGER, bRightTrigger→RIGHT_TRIGGER,
 *   one-sided [0, 255] → [0, 1]. A trigger bound in the active
 *   [PcGamepadMappingConfig] is consumed by the mapping (§4 below) —
 *   its axis is zeroed in the core feed and the mapped action is
 *   driven from the raw magnitude instead — so the core never also
 *   flies/booms on it; an unbound trigger feeds through as before.
 * - Dead zones live in ONE place: the core's per-axis calibration
 *   (`GameControlAxisOptions.calibrate`, default 2048). The adapter does
 *   NOT also apply the XInput thumbstick dead zone (7849) — two dead
 *   zones would stack silently. Sensitivity is the bridge's own scale on
 *   the normalised axes before the feed; inversion is the core's
 *   per-axis multiplier (−1) via the settings' invert mask.
 *
 * Region gate (the task's rule): the bridge feeds controller input only
 * while the session's `gameControlEnabled` is true — the core populates
 * it per region entry with the two-step fetch (seed → SimulatorFeatures
 * cap URL → GET the URL → read `GameControlEnabled`; a seed POST alone
 * returns the URL, not the features). While the gate is closed the poll
 * loop idles and the settings section says so. This is STRICTER than the
 * core, which would still drive local AgentUpdate flags while the gate
 * is closed and only withhold GameControlData — this leg follows the
 * task's gate rule; relaxing it to local-only control is a WinUI-shell
 * decision, recorded in winui/mirror56-windows-followup.md.
 *
 * Misc-bit actions (the core edge-detects them — a bit is set only on
 * the not-pressed → pressed frame, so the bridge acts on presence):
 * - TOGGLE_SIT (WEST/X by default) → sit-on-ground / stand-up toggle
 *   (one-pulse session verbs; the bridge tracks its own sit state,
 *   seeded from `animationOverride.sittingOnPrim` — the core has no
 *   sitting-state flow, so a sit made through another path desyncs the
 *   toggle until the next ground sit/stand; recorded, not hidden).
 * - TOGGLE_MOUSELOOK / TOGGLE_FLYCAM / TOGGLE_MOUSE_CURSOR →
 *   mode switch to that mode, or back to AVATAR when already there.
 * - ESC → AVATAR mode.
 * - TOGGLE_FLY / TOGGLE_SPEAK have no bridge surface (no keyboard
 *   movement surface, no PTT toggle in the bridge) — logged, not
 *   actuated; the WinUI shell owns them.
 * - `requestSitOnObject` is exposed on the bridge but UNWIRED here:
 *   the 3D picker is stubbed (HudPicker returns null), so no picked
 *   object exists to sit on. The WinUI shell wires it to its picker.
 *
 * Cursor mode: the core's CURSOR_PX/PY/NX/NY semantic slots come from
 * `setGameControlCursorPosition` — the shell's on-screen cursor. The
 * bridge feeds the live AWT pointer position over the 3D view while in
 * CURSOR mode. Hardware mouse buttons have no global hook in Swing, so
 * `setGameControlCursorButtons` is NOT fed here — the gamepad's shoulder
 * buttons already carry MOUSE_CLICK_LEFT/RIGHT through the mapping's
 * button set (the core folds those into the semantic buttons itself);
 * the WinUI shell reads the hardware buttons with GetAsyncKeyState.
 *
 * Rumble (the Games extension): XInput vibration is the Windows
 * expression of the core rumble surface — teleport (both motors),
 * IM arrival (right motor tick), collision (left motor). Collision has
 * NO session signal yet (no collision event in ViewerSession), so its
 * toggle is persisted and its trigger exists but has no caller — the
 * WinUI shell wires it when the core gains a collision event.
 *
 * XInput is NOT available on this VM: the native binding is a small
 * JNI DLL whose C source ships at `app/src/main/native/xinput-bridge.c`
 * (build with MSVC `cl.exe /LD`, links xinput.lib — see the file
 * header). Until that DLL is built and sits next to the app, the
 * poller reports unavailable and the adapter idles with a status line
 * — it never throws, never blocks login. UNVERIFIED-ON-WINDOWS until
 * Joe runs it on his PC; no live controller leg is claimed.
 *
 * WINUI 3 POSITION: the native shell has no gamepad home yet — this
 * adapter + the Settings section are the parity reference for it
 * (winui/mirror56-windows-followup.md). No second UI is built here.
 */

/** XInput `wButtons` bits (XInput.h XINPUT_GAMEPAD_*), verbatim. */
object XInputButtons {
    const val DPAD_UP = 0x0001
    const val DPAD_DOWN = 0x0002
    const val DPAD_LEFT = 0x0004
    const val DPAD_RIGHT = 0x0008
    const val START = 0x0010
    const val BACK = 0x0020
    const val LEFT_THUMB = 0x0040
    const val RIGHT_THUMB = 0x0080
    const val LEFT_SHOULDER = 0x0100
    const val RIGHT_SHOULDER = 0x0200
    const val GUIDE = 0x0400
    const val A = 0x1000
    const val B = 0x2000
    const val X = 0x4000
    const val Y = 0x8000
}

/** One raw XInput frame (XINPUT_STATE gamepad, packet number kept for the caller). */
data class XInputFrame(
    val thumbLX: Int,
    val thumbLY: Int,
    val thumbRX: Int,
    val thumbRY: Int,
    val leftTrigger: Int,
    val rightTrigger: Int,
    val buttons: Int,
    val packetNumber: Long = 0,
)

/** Canonical controller input: six normalised axes + pressed canonical buttons (the core's feed shape). */
data class CanonicalGamepadInput(
    val axes: List<Float>,
    val buttons: Set<GameControlButton>,
) {
    init {
        require(axes.size == GameControl.AXIS_COUNT) { "canonical axes must have ${GameControl.AXIS_COUNT} values" }
    }
}

/** Populates [out] with the canonical buttons set in the XInput button word. */
internal fun populateXInputButtonsToCanonical(word: Int, out: MutableSet<GameControlButton>) {
    if (word == 0) return
    if (word and XInputButtons.DPAD_UP != 0) out += GameControlButton.DPAD_UP
    if (word and XInputButtons.DPAD_DOWN != 0) out += GameControlButton.DPAD_DOWN
    if (word and XInputButtons.DPAD_LEFT != 0) out += GameControlButton.DPAD_LEFT
    if (word and XInputButtons.DPAD_RIGHT != 0) out += GameControlButton.DPAD_RIGHT
    if (word and XInputButtons.START != 0) out += GameControlButton.START
    if (word and XInputButtons.BACK != 0) out += GameControlButton.SELECT
    if (word and XInputButtons.LEFT_THUMB != 0) out += GameControlButton.LEFT_STICK
    if (word and XInputButtons.RIGHT_THUMB != 0) out += GameControlButton.RIGHT_STICK
    if (word and XInputButtons.LEFT_SHOULDER != 0) out += GameControlButton.LEFT_SHOULDER
    if (word and XInputButtons.RIGHT_SHOULDER != 0) out += GameControlButton.RIGHT_SHOULDER
    if (word and XInputButtons.GUIDE != 0) out += GameControlButton.HOME
    if (word and XInputButtons.A != 0) out += GameControlButton.SOUTH
    if (word and XInputButtons.B != 0) out += GameControlButton.EAST
    if (word and XInputButtons.X != 0) out += GameControlButton.WEST
    if (word and XInputButtons.Y != 0) out += GameControlButton.NORTH
}

/** The XInput button word → canonical button set (the table in the file KDoc). Pure; covered by --selftest. */
fun xinputButtonsToCanonical(word: Int): Set<GameControlButton> {
    val out = HashSet<GameControlButton>()
    populateXInputButtonsToCanonical(word, out)
    return out
}

/**
 * One XInput frame → canonical input. Sticks are normalised by 32768
 * (XInput full scale) with the Y axes negated into the core's SDL
 * convention (stick-up negative); triggers are one-sided [0, 1]. No
 * dead zone is applied here — the core's per-axis calibration is the
 * only dead zone (see the file KDoc). Pure; covered by --selftest.
 */
fun xinputFrameToCanonical(frame: XInputFrame): CanonicalGamepadInput {
    val axes = listOf(
        (frame.thumbLX / 32768f).coerceIn(-1f, 1f),
        (-frame.thumbLY / 32768f).coerceIn(-1f, 1f),
        (frame.thumbRX / 32768f).coerceIn(-1f, 1f),
        (-frame.thumbRY / 32768f).coerceIn(-1f, 1f),
        (frame.leftTrigger / 255f).coerceIn(0f, 1f),
        (frame.rightTrigger / 255f).coerceIn(0f, 1f),
    )
    return CanonicalGamepadInput(axes, xinputButtonsToCanonical(frame.buttons))
}

/** The bridge's sensitivity scale on the normalised axes (0.5..2.0), clamped to [-1, 1]. Pure; covered by --selftest. */
fun applyGameControlSensitivity(axes: List<Float>, factor: Float): List<Float> =
    axes.map { (it * factor).coerceIn(-1f, 1f) }

/**
 * Parses the stored per-axis dead-zone list ("2048,2048,2048,2048,2048,2048"):
 * six values in canonical-axis order, each clamped to 0..16384; a
 * malformed or missing entry reads as the core default, a short list is
 * padded with the default, a long one truncated. Pure; covered by
 * --selftest.
 */
fun parseGameControlDeadZones(text: String): List<Int> {
    val parts = text.split(",").map { it.trim().toIntOrNull()?.coerceIn(0, GameControl.MAX_DEAD_ZONE) }
    return List(GameControl.AXIS_COUNT) { i -> parts.getOrNull(i) ?: GameControl.DEFAULT_DEAD_ZONE }
}

/** Formats the per-axis dead-zone list for storage. Pure; covered by --selftest. */
fun formatGameControlDeadZones(deadZones: List<Int>): String =
    deadZones.map { it.coerceIn(0, GameControl.MAX_DEAD_ZONE) }.joinToString(",")

/** The mode name a stored string carries, or AVATAR for anything unknown. Pure; covered by --selftest. */
fun gameControlModeFromName(name: String): GameControlMode =
    runCatching { GameControlMode.valueOf(name.trim().uppercase()) }.getOrDefault(GameControlMode.AVATAR)

/** The mode switch a misc-bit set asks for (ESC first, then the three toggles). Pure; covered by --selftest. */
fun modeAfterMiscToggle(current: GameControlMode, miscBits: Int): GameControlMode {
    if (miscBits and GameControlMiscAction.ESCAPE != 0) return GameControlMode.AVATAR
    if (miscBits and GameControlMiscAction.TOGGLE_MOUSELOOK != 0) {
        return if (current == GameControlMode.MOUSELOOK) GameControlMode.AVATAR else GameControlMode.MOUSELOOK
    }
    if (miscBits and GameControlMiscAction.TOGGLE_FLYCAM != 0) {
        return if (current == GameControlMode.FLYCAM) GameControlMode.AVATAR else GameControlMode.FLYCAM
    }
    if (miscBits and GameControlMiscAction.TOGGLE_MOUSE_CURSOR != 0) {
        return if (current == GameControlMode.CURSOR) GameControlMode.AVATAR else GameControlMode.CURSOR
    }
    return current
}

/** Sit or stand for a TOGGLE_SIT edge, from the bridge's tracked sit state. Pure; covered by --selftest. */
enum class SitToggleAction { SIT_ON_GROUND, STAND_UP }

fun sitActionForToggle(sitting: Boolean): SitToggleAction =
    if (sitting) SitToggleAction.STAND_UP else SitToggleAction.SIT_ON_GROUND

/**
 * The per-tick camera zoom factor for a trigger-bound zoom delta
 * (mirror cycle 126, §4): a held trigger at full deflection zooms
 * 3% per 50 ms poll tick (≈1.8×/s), scaled by the deflection, so a
 * half-pressed trigger zooms half as fast. The reciprocal keeps
 * zoom-in and zoom-out symmetric (a full in-tick undoes a full
 * out-tick). Pure; covered by --selftest.
 */
const val TRIGGER_ZOOM_PER_TICK: Float = 0.03f

fun gamepadTriggerZoomFactor(delta: Float): Float {
    val d = delta.coerceIn(-1f, 1f)
    return if (d >= 0f) 1f + TRIGGER_ZOOM_PER_TICK * d else 1f / (1f + TRIGGER_ZOOM_PER_TICK * -d)
}

/**
 * The bridge's gamepad settings (persisted per account in AppConfig —
 * the animesh pattern). Sensitivity is the bridge's pre-feed scale
 * (0.5..2.0, default 1.0); dead zones are the core's per-axis values
 * (default 2048 on all six); the invert mask carries one bit per
 * canonical axis (bit i inverts axis i — the core's multiplier −1);
 * `sendToServer` is the engine's "Send GameControlData to Server"
 * preference (default true); the rumble toggles are per action.
 */
data class GameControlSettings(
    val enabled: Boolean = true,
    val sensitivity: Float = 1.0f,
    val deadZones: List<Int> = List(GameControl.AXIS_COUNT) { GameControl.DEFAULT_DEAD_ZONE },
    val invertMask: Int = 0,
    val sendToServer: Boolean = true,
    val mode: GameControlMode = GameControlMode.AVATAR,
    val rumbleTeleport: Boolean = true,
    val rumbleIm: Boolean = true,
    val rumbleCollision: Boolean = true,
) {
    /** The core's per-axis calibration for these settings (inversion → multiplier −1). */
    fun axisOptions(): List<GameControlAxisOptions> = deadZones.mapIndexed { i, dz ->
        GameControlAxisOptions(
            multiplier = if (invertMask and (1 shl i) != 0) -1 else 1,
            deadZone = dz.coerceIn(0, GameControl.MAX_DEAD_ZONE),
        )
    }

    companion object {
        val DEFAULT = GameControlSettings()
    }
}

/** A gamepad source: poll the current frame (null = no controller / disconnected) and drive vibration (0..65535 per motor). */
interface GamepadPoller {
    val name: String
    val available: Boolean
    fun poll(): XInputFrame?
    fun rumble(leftMotor: Int, rightMotor: Int)
    fun close()
}

/**
 * The XInput poller, over the `linkpoint-xinput` JNI DLL
 * (`app/src/main/native/xinput-bridge.c`). The library load is guarded:
 * until the DLL is built and sits next to the app, [available] is false
 * and every call is a no-op — the adapter idles, it never throws.
 * UNVERIFIED-ON-WINDOWS: no live controller leg has run yet.
 */
class XInputGamepadPoller : GamepadPoller {
    override val name: String = "XInput"
    override val available: Boolean = isNativeAvailable

    private val pollBuffer = IntArray(8)
    private var lastPacket: Long = -1L
    private var lastFrame: XInputFrame? = null

    override fun poll(): XInputFrame? {
        if (!available) return null
        val status = runCatching { pollStateNative(pollBuffer, lastPacket) }.getOrDefault(POLL_DISCONNECTED)
        return when (status) {
            POLL_UNCHANGED -> lastFrame
            POLL_UPDATED -> {
                val packet = pollBuffer[7].toLong() and 0xFFFFFFFFL
                lastPacket = packet
                val frame = XInputFrame(
                    thumbLX = pollBuffer[0], thumbLY = pollBuffer[1],
                    thumbRX = pollBuffer[2], thumbRY = pollBuffer[3],
                    leftTrigger = pollBuffer[4], rightTrigger = pollBuffer[5],
                    buttons = pollBuffer[6],
                    packetNumber = packet,
                )
                lastFrame = frame
                frame
            }
            else -> {
                lastPacket = -1L
                lastFrame = null
                null
            }
        }
    }

    override fun rumble(leftMotor: Int, rightMotor: Int) {
        if (!available) return
        runCatching {
            setVibrationNative(leftMotor.coerceIn(0, 65535), rightMotor.coerceIn(0, 65535))
        }
    }

    override fun close() {
        rumble(0, 0)
        lastPacket = -1L
        lastFrame = null
    }

    /** Invokes both JNI entry points directly without catching UnsatisfiedLinkError (used by --selftest). */
    internal fun verifyNativeEntryPoints() {
        pollStateNative(pollBuffer, -1L)
        setVibrationNative(0, 0)
    }

    /**
     * Polls controller 0 into caller-owned [out] (`[lx, ly, rx, ry, lt, rt, buttons, packet]`).
     * Returns [POLL_DISCONNECTED] (0) when disconnected/unavailable, [POLL_UNCHANGED] (1) when
     * `lastPacket >= 0` and `dwPacketNumber == lastPacket`, or [POLL_UPDATED] (2) when [out]
     * was populated with a fresh packet.
     */
    private external fun pollStateNative(out: IntArray, lastPacket: Long): Int

    /** XInputSetState vibration; returns false when no controller is connected. */
    private external fun setVibrationNative(leftMotor: Int, rightMotor: Int): Boolean

    companion object {
        private const val POLL_DISCONNECTED = 0
        private const val POLL_UNCHANGED = 1
        private const val POLL_UPDATED = 2

        internal const val NATIVE_DLL_NAME = "linkpoint-xinput.dll"

        val isNativeAvailable: Boolean by lazy { loadLibrary() }

        internal fun candidateDllFiles(
            codeSourceLocation: File? = runCatching {
                XInputGamepadPoller::class.java.protectionDomain?.codeSource?.location?.toURI()?.let(::File)
            }.getOrNull(),
            userDir: File? = System.getProperty("user.dir")?.takeIf { it.isNotBlank() }?.let(::File),
        ): List<File> {
            val candidates = ArrayList<File>(3)
            val jarDir = codeSourceLocation?.let { if (it.isDirectory) it else it.parentFile }
            if (jarDir != null) {
                candidates += File(jarDir, NATIVE_DLL_NAME)
            }
            if (userDir != null) {
                candidates += File(File(userDir, "app"), NATIVE_DLL_NAME)
                candidates += File(userDir, NATIVE_DLL_NAME)
            }
            return candidates.distinctBy { candidate ->
                runCatching { candidate.canonicalPath }.getOrElse { candidate.absolutePath }
            }
        }

        private fun loadLibrary(): Boolean {
            if (runCatching { System.loadLibrary("linkpoint-xinput"); true }.getOrDefault(false)) {
                return true
            }
            for (candidate in candidateDllFiles()) {
                if (!candidate.isFile) continue
                if (runCatching { System.load(candidate.absolutePath); true }.getOrDefault(false)) {
                    return true
                }
            }
            return false
        }
    }
}

/**
 * The session-scoped gamepad driver: polls the [GamepadPoller] on a
 * 50 ms Swing timer while the region gate is open, feeds the core, and
 * acts on the core's one-shot misc bits (sit toggle, mode toggles).
 * Created by the session window after login; [stop] on logout / close.
 * All session calls are guarded — a disconnected session, a missing
 * controller, or a missing XInput DLL can never take the session down.
 */
class GameControlBridge(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val cursorComponent: () -> Component? = { null },
    private val onStatus: (String) -> Unit = {},
    private val onGateStatus: (String) -> Unit = {},
    private val pollerFactory: () -> GamepadPoller = { XInputGamepadPoller() },
) {
    companion object {
        /** The poll cadence (20 Hz — the core throttles GameControlData to 45 Hz itself). */
        const val POLL_MS = 50
        const val RUMBLE_TELEPORT_MS = 250
        const val RUMBLE_IM_MS = 150
        const val RUMBLE_COLLISION_MS = 200
    }

    var settings: GameControlSettings = GameControlSettings.DEFAULT
        private set

    /**
     * The active gamepad mapping (mirror cycle 126, §4 — the
     * cycle-123 visual mapper's follow-up). Main.kt pushes the
     * stored config here at login and on every mapping change; the
     * default is the SL_STANDARD preset, so trigger zoom works
     * before the Settings wiring is ever opened. [feedFrame]
     * consults it for the trigger-bound actions (below).
     */
    private val leftTriggerId = PcGamepadButtonId.Trigger(PcTriggerSide.LEFT)
    private val rightTriggerId = PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT)
    private var cachedLeftTriggerAction: PcWorldAction? =
        PcGamepadMappingConfig.DEFAULT.actionForGamepadButton(leftTriggerId)
    private var cachedRightTriggerAction: PcWorldAction? =
        PcGamepadMappingConfig.DEFAULT.actionForGamepadButton(rightTriggerId)

    var mappingConfig: PcGamepadMappingConfig = PcGamepadMappingConfig.DEFAULT
        set(value) {
            field = value
            cachedLeftTriggerAction = value.actionForGamepadButton(leftTriggerId)
            cachedRightTriggerAction = value.actionForGamepadButton(rightTriggerId)
        }

    /**
     * Per-frame poll hook (mirror cycle 126, §1): invoked from
     * [feedFrame] with the raw frame, after the core feed. Main.kt
     * sets it to feed the [PcGamepadMapperSession] while the
     * Settings mapper panel is showing. Null in --selftest.
     */
    var onFrame: ((XInputFrame) -> Unit)? = null

    /**
     * Per-frame signed zoom delta from trigger-bound hold actions
     * (mirror cycle 126, §4): +1 at full right-trigger deflection
     * with ZOOM_IN on RT, −1 at full left-trigger with ZOOM_OUT on
     * LT, scaled by the deflection in between, 0 when no trigger
     * is bound to a zoom action. Main.kt applies it to the 3D
     * camera via [gamepadTriggerZoomFactor]. Null in --selftest.
     */
    var onZoomDelta: ((Float) -> Unit)? = null

    /**
     * Rising-edge one-shot actions bound to a trigger (mirror cycle
     * 126, §4): invoked once when a trigger-bound one-shot action
     * (TOGGLE_FLY, SIT_OR_STAND, …) crosses
     * [TRIGGER_PRESS_THRESHOLD], not again while held. Main.kt
     * dispatches it to the matching session verb. Null in
     * --selftest.
     */
    var onTriggerAction: ((PcWorldAction) -> Unit)? = null

    /** The last signed trigger zoom delta computed by [feedFrame] (0 when no trigger is bound to zoom). */
    var lastTriggerZoomDelta: Float = 0f
        private set

    /** Whether each trigger was past [TRIGGER_PRESS_THRESHOLD] on the previous frame (one-shot edge state). */
    private var prevLeftTriggerPressed: Boolean = false
    private var prevRightTriggerPressed: Boolean = false

    /** Reusable per-tick feed buffers to avoid EDT allocations. */
    private val fedAxesBuffer = MutableList(GameControl.AXIS_COUNT) { 0f }
    private val buttonsBuffer = EnumSet.noneOf(GameControlButton::class.java)

    private val poller: GamepadPoller = pollerFactory()
    private var gateJob: Job? = null
    private var pollTimer: SwingTimer? = null
    private var rumbleTimer: SwingTimer? = null
    private var gateOpen: Boolean = false
    private var wasPresent: Boolean? = null
    private val seenImIds = HashSet<Long>()

    /** Whether the avatar is sitting, as this bridge last left it (seeded from the AO engine at start). */
    var isSitting: Boolean = false
        private set

    /** The region gate, as last observed (false until the first fetch answers). */
    val isGateOpen: Boolean get() = gateOpen

    /** Whether the poll timer is currently running. */
    val isPolling: Boolean get() = pollTimer?.isRunning == true

    /** Whether a controller source is available on this machine. */
    val isPollerAvailable: Boolean get() = poller.available

    /**
     * Applies settings to the bridge and the core engine (per-axis
     * calibration + the send-to-server preference + the mode). The mode
     * change goes through the session verb so a due GameControlData
     * goes out at once.
     */
    fun applySettings(newSettings: GameControlSettings) {
        settings = newSettings
        session.gameControl.axisOptions = newSettings.axisOptions()
        session.gameControl.sendToServer = newSettings.sendToServer
        session.setGameControlMode(newSettings.mode)
    }

    /** Starts the gate observation (and the poll loop when the gate opens). Idempotent. */
    fun start() {
        if (gateJob?.isActive == true) return
        isSitting = session.animationOverride.sittingOnPrim
        if (!poller.available) {
            onStatus("Gamepad support is unavailable on this system.")
        }
        gateJob = scope.launch {
            session.gameControlEnabled.collect { open ->
                gateOpen = open
                if (open) {
                    onGateStatus("Gamepad: region supports game control — controller input live.")
                    startPolling()
                } else {
                    onGateStatus("Gamepad: this region does not advertise GameControlEnabled — controller input paused.")
                    stopPolling()
                }
            }
        }
    }

    /** Stops the poll loop, zeroes any rumble, and drops the gate observation. Idempotent. */
    fun stop() {
        stopPolling()
        gateJob?.cancel()
        gateJob = null
        runCatching { poller.rumble(0, 0) }
        rumbleTimer?.stop()
        rumbleTimer = null
        runCatching { poller.close() }
    }

    internal fun startPolling() {
        if (!poller.available) return
        if (!settings.enabled) return
        if (pollTimer?.isRunning == true) return
        pollTimer = SwingTimer(POLL_MS) { tick() }.apply { start() }
    }

    private fun stopPolling() {
        pollTimer?.stop()
        pollTimer = null
    }

    /**
     * One poll tick: read the controller, feed the core, act on the
     * misc bits, feed the cursor position in CURSOR mode. Called by
     * the poll timer; tests call [feedFrame] directly (the gate stays
     * shut without a region entry, so the tick is a no-op there).
     */
    fun tick() {
        if (!settings.enabled || !gateOpen) return
        val frame = poller.poll()
        if (frame == null) {
            if (wasPresent == true) onStatus("Gamepad disconnected.")
            if (wasPresent == null) onStatus("No XInput controller found — gamepad input paused.")
            wasPresent = false
            return
        }
        if (wasPresent != true) onStatus("XInput controller connected (${poller.name}).")
        wasPresent = true
        feedFrame(frame)
    }

    /**
     * Feeds one controller frame to the core (convert → sensitivity →
     * feed → misc-bit actions → cursor position in CURSOR mode).
     * Public so --selftest can drive it without a live controller.
     *
     * Mirror cycle 126, §4 — the mapping owns the triggers: a
     * trigger bound in [mappingConfig] is consumed by the mapping
     * and its axis is zeroed in the core feed, so the core never
     * also flies/booms on it (D126-1: in AVATAR mode the core binds
     * FLY to the triggers, and in FLYCAM mode BOOM — feeding the
     * axis through as well would make RT zoom AND fly at once with
     * the SL_STANDARD preset, which binds ZOOM_IN to RT). A trigger
     * bound to nothing feeds through exactly as before, so
     * trigger-fly keeps working for an unbound trigger. The mapped
     * action itself is driven from the raw trigger magnitude: a
     * hold action (ZOOM_IN / ZOOM_OUT) reports a signed zoom delta
     * through [onZoomDelta] ([lastTriggerZoomDelta] keeps it); a
     * one-shot action fires [onTriggerAction] once on the rising
     * threshold edge. Any OTHER hold action bound to a trigger
     * (MOVE_FORWARD, ORBIT_*, …) is displayed and persisted but
     * has no analog drive surface in the bridge — it is consumed
     * (the core does not fly on it) and not actuated, recorded
     * here so a later edit does not silently claim it. Digital
     * rebinds are NOT translated here: a button bound in the
     * mapping still feeds the core's default button mapping
     * alongside it — translating those is a separate chunk, not
     * this follow-up's §4 (which is trigger-only).
     */
    fun feedFrame(frame: XInputFrame) {
        val sensitivity = settings.sensitivity
        val ltMagnitude = (frame.leftTrigger / 255f).coerceIn(0f, 1f)
        val rtMagnitude = (frame.rightTrigger / 255f).coerceIn(0f, 1f)
        val ltAction = cachedLeftTriggerAction
        val rtAction = cachedRightTriggerAction
        fedAxesBuffer[0] = ((frame.thumbLX / 32768f).coerceIn(-1f, 1f) * sensitivity).coerceIn(-1f, 1f)
        fedAxesBuffer[1] = ((-frame.thumbLY / 32768f).coerceIn(-1f, 1f) * sensitivity).coerceIn(-1f, 1f)
        fedAxesBuffer[2] = ((frame.thumbRX / 32768f).coerceIn(-1f, 1f) * sensitivity).coerceIn(-1f, 1f)
        fedAxesBuffer[3] = ((-frame.thumbRY / 32768f).coerceIn(-1f, 1f) * sensitivity).coerceIn(-1f, 1f)
        fedAxesBuffer[GameControlAxis.LEFT_TRIGGER.index] =
            if (ltAction != null) 0f else (ltMagnitude * sensitivity).coerceIn(-1f, 1f)
        fedAxesBuffer[GameControlAxis.RIGHT_TRIGGER.index] =
            if (rtAction != null) 0f else (rtMagnitude * sensitivity).coerceIn(-1f, 1f)
        buttonsBuffer.clear()
        populateXInputButtonsToCanonical(frame.buttons, buttonsBuffer)
        session.feedGameControlInput(fedAxesBuffer, buttonsBuffer)
        handleMiscActions(session.gameControlActions.value.miscBits)
        if (session.gameControl.mode == GameControlMode.CURSOR) feedCursorPosition()
        // ---- Trigger-bound actuation (mirror cycle 126, §4) ----
        var zoomDelta = 0f
        if (ltAction == PcWorldAction.ZOOM_IN) zoomDelta += ltMagnitude
        if (ltAction == PcWorldAction.ZOOM_OUT) zoomDelta -= ltMagnitude
        if (rtAction == PcWorldAction.ZOOM_IN) zoomDelta += rtMagnitude
        if (rtAction == PcWorldAction.ZOOM_OUT) zoomDelta -= rtMagnitude
        lastTriggerZoomDelta = zoomDelta
        if (zoomDelta != 0f) onZoomDelta?.invoke(zoomDelta)
        val leftPressed = ltMagnitude >= TRIGGER_PRESS_THRESHOLD
        val rightPressed = rtMagnitude >= TRIGGER_PRESS_THRESHOLD
        if (leftPressed && !prevLeftTriggerPressed && ltAction != null && !ltAction.isHold) {
            onTriggerAction?.invoke(ltAction)
        }
        if (rightPressed && !prevRightTriggerPressed && rtAction != null && !rtAction.isHold) {
            onTriggerAction?.invoke(rtAction)
        }
        prevLeftTriggerPressed = leftPressed
        prevRightTriggerPressed = rightPressed
        onFrame?.invoke(frame)
    }

    /** Acts on the core's one-shot misc bits (see the file KDoc). */
    fun handleMiscActions(miscBits: Int) {
        if (miscBits == 0) return
        if (miscBits and GameControlMiscAction.TOGGLE_SIT != 0) toggleSit()
        val nextMode = modeAfterMiscToggle(session.gameControl.mode, miscBits)
        if (nextMode != session.gameControl.mode) session.setGameControlMode(nextMode)
        if (miscBits and GameControlMiscAction.TOGGLE_FLY != 0) {
            AppLog.info("gamepad: Toggle fly pressed — no bridge movement surface; WinUI owns it")
        }
        if (miscBits and GameControlMiscAction.TOGGLE_SPEAK != 0) {
            AppLog.info("gamepad: Toggle speak pressed — no bridge PTT toggle; WinUI owns it")
        }
    }

    /** The TOGGLE_SIT edge: sit on the ground, or stand when sitting (one-pulse verbs; the core retries a lost packet). */
    fun toggleSit() {
        val action = sitActionForToggle(isSitting)
        val ok = runCatching {
            when (action) {
                SitToggleAction.SIT_ON_GROUND -> session.sitOnGround()
                SitToggleAction.STAND_UP -> session.standUp()
            }
        }.isSuccess
        if (ok) isSitting = !isSitting
    }

    /**
     * Asks to sit on a specific object (AgentRequestSit High 6).
     * EXPOSED but unwired in the bridge: the 3D picker is stubbed, so
     * no picked object exists to sit on — the WinUI shell wires this
     * to its picker (winui/mirror56-windows-followup.md §3).
     */
    fun requestSitOnObject(targetId: Uuid, offset: FloatArray? = null) {
        runCatching { session.requestSitOnObject(targetId, offset) }
    }

    /** Feeds the live AWT pointer position over the 3D view as the CURSOR-mode cursor (best effort; skipped with no 3D view). */
    fun feedCursorPosition() {
        val component = cursorComponent() ?: return
        runCatching {
            val pointer = MouseInfo.getPointerInfo()?.location ?: return@runCatching
            val p = java.awt.Point(pointer)
            SwingUtilities.convertPointFromScreen(p, component)
            session.setGameControlCursorPosition(p.x, p.y, component.width, component.height)
        }
    }

    /**
     * Notes fresh chat entries for the IM-arrival rumble: a new IM
     * entry (kind IM, id not seen before) pulses the right motor.
     * Called from the session window's chat collector.
     */
    fun noteChatEntries(entries: List<ChatEntry>) {
        for (entry in entries) {
            if (entry.kind != ChatKind.IM) continue
            if (!seenImIds.add(entry.id)) continue
            rumbleIm()
        }
    }

    /** Rumble on teleport (both motors). No-op when the toggle is off. */
    fun rumbleTeleport() {
        if (!settings.rumbleTeleport) return
        pulseRumble(32768, 32768, RUMBLE_TELEPORT_MS)
    }

    /** Rumble on IM arrival (right-motor tick). No-op when the toggle is off. */
    fun rumbleIm() {
        if (!settings.rumbleIm) return
        pulseRumble(0, 16384, RUMBLE_IM_MS)
    }

    /**
     * Rumble on collision (left motor). No-op when the toggle is off.
     * NO CALLER YET: ViewerSession exposes no collision event — the
     * WinUI shell wires this when the core gains one.
     */
    fun rumbleCollision() {
        if (!settings.rumbleCollision) return
        pulseRumble(45875, 0, RUMBLE_COLLISION_MS)
    }

    /** One vibration pulse: set the motors, then zero them after [ms]. */
    fun pulseRumble(leftMotor: Int, rightMotor: Int, ms: Int) {
        poller.rumble(leftMotor, rightMotor)
        rumbleTimer?.stop()
        rumbleTimer = SwingTimer(ms) { zeroRumble() }.apply { isRepeats = false; start() }
    }

    /** Zeroes both vibration motors at once. */
    fun zeroRumble() {
        poller.rumble(0, 0)
    }
}
