package app.linkpoint.pc

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Movement preferences + virtual touch joystick (mirror cycle 338 —
 * Android a60b1d1c "feat(viewer): add new UI layout packs and movement
 * preferences", remote Linkpoint-Android head d7557524; the theme half
 * of that commit landed as cycle 337, this is the movement half).
 *
 * Android sources, blob-verified against a60b1d1c via the Git Database
 * API this cycle (do not trust the brief alone):
 * - `ui/VirtualTouchJoystick.kt` blob f45ae911 (267 lines, 10,999 B):
 *   TouchJoystickState + VirtualJoystickMath.resolve + the 136dp
 *   composable (testTag "world_touch_joystick", NEUTRAL on dispose
 *   and on release).
 * - `data/SavedAccountProfiles.kt` blob 9863ad16 (96 lines): the two
 *   enums, lines 5–28.
 * - `data/Prefs.kt` blob 10a46f9e (623 lines): keys
 *   "movement_control_style" / "joystick_horizontal_mode" (lines
 *   560–568), defaults via fromKey(null).
 * - `ui/WorldScreen.kt` blob 005e1121 (2,180 lines): the tick-loop
 *   wiring (lines 700–850) — the joystick state merges with the
 *   D-pad buttons and hardware axes on a 16/33 ms tick, turnRate
 *   orbits the camera (`orbit(deltaYaw = turnRate * turnSpeed * dt)`),
 *   the discrete turn direction is `turnRate > 0.2 -> 1` /
 *   `< -0.2 -> -1`, `fast = stick.runDetent` while the stick is
 *   active (else true), and movement dispatches on state change or
 *   every 96 ms while input is held, with `yaw = renderer.yaw`.
 *
 * WINDOWS TRANSLATION (never a copy of the touch code):
 * - The bridge is a Swing desktop app: one mouse pointer, no touch,
 *   no haptics, no Compose. The joystick is a [PcTouchJoystickPanel]
 *   (PcTouchJoystickPanel.kt — a JPanel, 136 px at 96 DPI, Windows
 *   dp ≈ px) driven by mouse drag; the resolver, enums and
 *   persistence keys are verbatim. This file is the pure half only
 *   (no Swing, no AppConfig, no other bridge file) so it compiles
 *   standalone — the panel file holds the Swing half.
 * - The bridge has NO avatar-movement dispatch today: no pc-seed
 *   file calls `ViewerSession.setMovement` (keyboard WASD moves the
 *   ORBIT CAMERA in View3DPanel, it never moves the avatar). This
 *   leg adds the first such call site, through the base's existing
 *   `setMovement(forward, strafe, up, yaw, fly, fast)` — no new wire
 *   protocol, no invented packet. The mapping is Android's, minus
 *   the two parameters the base API does not carry: Android's
 *   `turn` (discrete -1/0/1) and `mouselook` are Android-session
 *   extras; the base takes the heading as an absolute `yaw`, so the
 *   sink integrates turnRate into its own yaw accumulator (seeded
 *   from `session.bodyYawRadians` on engage) and passes that.
 * - Camera coupling is DELIBERATELY looser than Android's: Android
 *   passes `renderer.yaw` (its camera yaw IS the avatar heading),
 *   but the bridge camera is a free orbit camera — coupling the
 *   avatar heading to every mouse orbit would rotate the avatar
 *   whenever the user looks around. So the sink orbits the camera
 *   by the same turn delta (the view follows the turn, as on
 *   Android) while the avatar yaw accumulator tracks only joystick
 *   turns; a mouse orbit moves the camera alone.
 * - The D-pad half is Settings-only this cycle: the bridge has no
 *   on-screen D-pad UI (PcHudControls.dpadStep exists only in the
 *   selftest), so DPAD (the default) hides the joystick panel and
 *   changes nothing — keyboard/camera behaviour as today. The
 *   WinUI 3 shell owns the D-pad UI; the bridge's honest surface is
 *   the joystick + the style choice.
 * - WinUI 3 shell position is SPEC-ONLY this cycle: no WinUI code.
 *   Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Movement control style (Android MovementControlStyle, verbatim). */
enum class PcMovementControlStyle(val label: String, val shortLabel: String) {
    DPAD("D-Pad", "D-Pad"),
    JOYSTICK("Touch Joystick", "Joystick"),
    ;

    companion object {
        /** Case-insensitive; null / unknown -> DPAD (Android fromKey). */
        fun fromKey(raw: String?): PcMovementControlStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DPAD
    }
}

/** Horizontal axis behaviour for the on-screen virtual touch joystick (Android JoystickHorizontalMode, verbatim). */
enum class PcJoystickHorizontalMode(val label: String) {
    TURN("Turn Left / Right"),
    STRAFE("Strafe Left / Right"),
    ;

    companion object {
        /** Case-insensitive; null / unknown -> TURN (Android fromKey). */
        fun fromKey(raw: String?): PcJoystickHorizontalMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: TURN
    }
}

/** Resolved analog & digital movement state produced by [PcTouchJoystickPanel] (Android TouchJoystickState, verbatim). */
data class PcTouchJoystickState(
    val forwardDir: Int = 0,
    val strafeDir: Int = 0,
    val turnRate: Float = 0f,
    val runDetent: Boolean = false,
    val active: Boolean = false,
) {
    companion object {
        val NEUTRAL = PcTouchJoystickState()
    }
}

/** Pure, JVM-testable radial math translating pointer displacement into movement & steering axes (Android VirtualJoystickMath.resolve, verbatim). */
object PcVirtualJoystickMath {
    const val DEFAULT_DEADZONE: Float = 0.18f
    const val DEFAULT_RUN_THRESHOLD: Float = 0.82f

    fun resolve(
        dxPx: Float,
        dyPx: Float,
        maxRadiusPx: Float,
        horizontalMode: PcJoystickHorizontalMode,
        deadzone: Float = DEFAULT_DEADZONE,
        runThreshold: Float = DEFAULT_RUN_THRESHOLD,
    ): Pair<PcTouchJoystickState, Pair<Float, Float>> {
        if (maxRadiusPx <= 0.001f) return PcTouchJoystickState.NEUTRAL to (0f to 0f)
        val dist = hypot(dxPx.toDouble(), dyPx.toDouble()).toFloat()
        val clampedDist = dist.coerceAtMost(maxRadiusPx)
        val scale = if (dist > 0.001f) clampedDist / dist else 0f
        val cx = dxPx * scale
        val cy = dyPx * scale
        val normX = (cx / maxRadiusPx).coerceIn(-1f, 1f)
        // Screen Y increases downward, so up = positive forward.
        val normY = (-cy / maxRadiusPx).coerceIn(-1f, 1f)
        val mag = (clampedDist / maxRadiusPx).coerceIn(0f, 1f)

        if (mag < deadzone) {
            return PcTouchJoystickState.NEUTRAL.copy(active = true) to (normX to normY)
        }

        val forwardDir = when {
            normY >= deadzone -> 1
            normY <= -deadzone -> -1
            else -> 0
        }
        val horizStrength = if (abs(normX) >= deadzone) {
            val shaped = ((abs(normX) - deadzone) / (1f - deadzone).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
            if (normX > 0f) -shaped else shaped // positive turn = left (CCW), negative = right (CW)
        } else {
            0f
        }

        val strafeDir = if (horizontalMode == PcJoystickHorizontalMode.STRAFE) {
            when {
                normX <= -deadzone -> 1 // strafe left
                normX >= deadzone -> -1 // strafe right
                else -> 0
            }
        } else {
            0
        }
        val turnRate = if (horizontalMode == PcJoystickHorizontalMode.TURN) horizStrength else 0f
        val runDetent = mag >= runThreshold && (forwardDir != 0 || strafeDir != 0)

        return PcTouchJoystickState(
            forwardDir = forwardDir,
            strafeDir = strafeDir,
            turnRate = turnRate,
            runDetent = runDetent,
            active = true,
        ) to (normX to normY)
    }
}

/**
 * The joystick-to-session mapping (Android WorldScreen tick loop,
 * translated to the base's 6-arg `setMovement` — see the file KDoc).
 */
object PcJoystickMovement {
    /** Turn-rate magnitude that counts as a discrete turn step (Android's `stickTurnDir` 0.2 threshold). */
    const val TURN_DISPATCH_THRESHOLD = 0.2f

    /** Movement re-dispatch interval while input is held (Android's 96 ms `moveRefreshAccumMs`). */
    const val DISPATCH_INTERVAL_MS = 96L

    /**
     * Yaw change (radians) that forces a dispatch while input is held
     * (Android WorldScreen `0.02f` — the with-input threshold).
     */
    const val YAW_DISPATCH_WITH_INPUT_RAD = 0.02f

    /**
     * Yaw change (radians) that forces a dispatch with no input held
     * (Android WorldScreen `0.04f` — the no-input threshold).
     */
    const val YAW_DISPATCH_NO_INPUT_RAD = 0.04f

    /**
     * Hardware nav-key tap pulse length, ms (Android WorldScreen
     * `KEY_TAP_PULSE_MS = 160L` — a tap between frame ticks holds one
     * axis for this long so the step is never lost).
     */
    const val STEP_PULSE_MS = 160L

    /**
     * Camera orbit step for one tap-turn pulse, radians (Android
     * WorldScreen `KEY_TAP_TURN_RAD = 0.08f`).
     */
    const val TURN_PULSE_RAD = 0.08f

    /** Yaw-change test against the input-dependent threshold (Android `yawChanged`). */
    fun yawChanged(lastYaw: Float, curYaw: Float, hasInput: Boolean): Boolean =
        abs(curYaw - lastYaw) > if (hasInput) YAW_DISPATCH_WITH_INPUT_RAD else YAW_DISPATCH_NO_INPUT_RAD

    /**
     * The W1 dispatch decision (Android WorldScreen
     * `shouldDispatchMovement`, verbatim): dispatch on state change,
     * or while input is held when the 96 ms refresh is due or the yaw
     * moved past its threshold, or with no input held when the yaw
     * moved past its threshold while the autopilot is idle.
     * [autoPilotIdle] is always false on Windows — the bridge has no
     * autopilot (base gap B346-2: no `AutoPilotState` in base
     * f251ca87) — so the no-input branch is present, tested, and
     * never fires here; it fires only if an autopilot ever lands.
     */
    fun shouldDispatch(
        stateChanged: Boolean,
        hasInput: Boolean,
        refreshDue: Boolean,
        yawChanged: Boolean,
        autoPilotIdle: Boolean,
    ): Boolean = stateChanged ||
        (hasInput && (refreshDue || yawChanged)) ||
        (!hasInput && yawChanged && autoPilotIdle)

    /** Turn-rate magnitude below which the camera does not orbit (Android's `abs(activeTurnRate) > 0.01f`). */
    const val TURN_ORBIT_THRESHOLD = 0.01f

    /**
     * Default turn speed, rad/s — the same value as
     * `PcInputConfig.DEFAULT.turnSpeedRadPerSec` (the user's live
     * setting feeds the sink in View3DPanel; this is only the
     * fallback for a bare sink). Kept in sync by a selftest check —
     * if the config default ever moves, this constant moves with it.
     */
    const val DEFAULT_TURN_SPEED_RAD_PER_SEC = 2.1f

    /** Discrete turn direction from an analog turn rate (Android `stickTurnDir`). */
    fun turnDir(turnRate: Float): Int = when {
        turnRate > TURN_DISPATCH_THRESHOLD -> 1
        turnRate < -TURN_DISPATCH_THRESHOLD -> -1
        else -> 0
    }

    /** Integrate a turn rate into a heading: yaw += rate * turnSpeed * dt (Android's `orbit(deltaYaw = activeTurnRate * cfg.turnSpeedRadPerSec * dt)`). */
    fun integrateYaw(yaw: Float, turnRate: Float, dtSeconds: Float, turnSpeedRadPerSec: Float): Float =
        yaw + turnRate * turnSpeedRadPerSec * dtSeconds

    /** One `setMovement` call's arguments, as the base API takes them. */
    data class Dispatch(
        val forward: Int,
        val strafe: Int,
        val yaw: Float,
        val fast: Boolean,
        val up: Int = 0,
        val fly: Boolean = false,
    )

    /** A resolved joystick state as a dispatch at heading [yaw] (forward/strafe verbatim, fast = runDetent). */
    fun toDispatch(
        state: PcTouchJoystickState,
        yaw: Float,
        up: Int = 0,
        fly: Boolean = false,
        alwaysRun: Boolean = false,
    ): Dispatch =
        Dispatch(
            forward = state.forwardDir,
            strafe = state.strafeDir,
            yaw = yaw,
            fast = state.runDetent || alwaysRun,
            up = up,
            fly = fly,
        )

    /** NEUTRAL as a dispatch: all motion stops, heading and flight state kept. */
    fun neutralDispatch(yaw: Float, fly: Boolean = false): Dispatch =
        Dispatch(forward = 0, strafe = 0, yaw = yaw, fast = false, up = 0, fly = fly)
}

/**
 * The active step-pulse axes (Android WorldScreen `stepFwd` /
 * `stepStrafe` / `stepTurn` / `stepUp`, one snapshot). A tap pulse
 * holds its axis for [PcJoystickMovement.STEP_PULSE_MS]; a turn pulse
 * also carries its one-shot camera orbit step ([turnOrbitRad] =
 * direction × [PcJoystickMovement.TURN_PULSE_RAD]).
 */
data class PcStepPulseState(
    val forward: Int = 0,
    val strafe: Int = 0,
    val turn: Int = 0,
    val up: Int = 0,
    val turnOrbitRad: Float = 0f,
)

/**
 * W2 step pulses (Android WorldScreen `pulseForwardStep` /
 * `pulseStrafeStep` / `pulseTurnStep` / `pulseVerticalStep`): a rapid
 * hardware nav-key tap (down + up between frame ticks) holds one axis
 * for [PcJoystickMovement.STEP_PULSE_MS] so the step is never lost.
 * Re-pulsing an axis restarts its deadline (Android cancels the old
 * job first); [cancelAll] clears every axis at once (view stop /
 * logout). Pure — the render-loop merge that feeds these axes into
 * the joystick sink is the pending keyboard→avatar mount (see the
 * cycle-346 record): keyboard W/S still moves only the orbit camera
 * on Windows, so no pulse reaches the avatar this cycle.
 */
class PcMovementStepPulses(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var fwd = 0
    private var strafe = 0
    private var turn = 0
    private var up = 0
    private var fwdUntilMs = 0L
    private var strafeUntilMs = 0L
    private var turnUntilMs = 0L
    private var upUntilMs = 0L
    private var turnOrbitRad = 0f

    /** Hold [dir] (±1) on the forward axis for [durationMs] (default the 160 ms tap pulse). */
    fun pulseForward(dir: Int, durationMs: Long = PcJoystickMovement.STEP_PULSE_MS) {
        fwd = dir
        fwdUntilMs = nowMs() + durationMs
    }

    /** Hold [dir] (±1) on the strafe axis for [durationMs] (default the 160 ms tap pulse). */
    fun pulseStrafe(dir: Int, durationMs: Long = PcJoystickMovement.STEP_PULSE_MS) {
        strafe = dir
        strafeUntilMs = nowMs() + durationMs
    }

    /**
     * Hold [dir] (±1) on the turn axis for [durationMs] and record
     * its one-shot camera orbit step ([orbitStepRad], default
     * direction × 0.08 rad — Android's `KEY_TAP_TURN_RAD`).
     */
    fun pulseTurn(
        dir: Int,
        durationMs: Long = PcJoystickMovement.STEP_PULSE_MS,
        orbitStepRad: Float = dir * PcJoystickMovement.TURN_PULSE_RAD,
    ) {
        turn = dir
        turnUntilMs = nowMs() + durationMs
        turnOrbitRad = orbitStepRad
    }

    /** Hold [dir] (±1) on the vertical axis for [durationMs] (default the 160 ms tap pulse). */
    fun pulseVertical(dir: Int, durationMs: Long = PcJoystickMovement.STEP_PULSE_MS) {
        up = dir
        upUntilMs = nowMs() + durationMs
    }

    /** The axes still inside their pulse window at [now] (lapsed axes read 0). */
    fun snapshot(now: Long = nowMs()): PcStepPulseState {
        if (now >= fwdUntilMs) fwd = 0
        if (now >= strafeUntilMs) strafe = 0
        if (now >= turnUntilMs) {
            turn = 0
            turnOrbitRad = 0f
        }
        if (now >= upUntilMs) up = 0
        return PcStepPulseState(forward = fwd, strafe = strafe, turn = turn, up = up, turnOrbitRad = turnOrbitRad)
    }

    /** Clear every axis at once (view stop / logout — Android cancels all four step jobs). */
    fun cancelAll() {
        fwd = 0
        strafe = 0
        turn = 0
        up = 0
        fwdUntilMs = 0L
        strafeUntilMs = 0L
        turnUntilMs = 0L
        upUntilMs = 0L
        turnOrbitRad = 0f
    }
}

/**
 * Stateful joystick-to-session sink (Android WorldScreen's tick-loop
 * merge, minus the D-pad/hardware sources, which the bridge keeps on
 * their existing paths). Fed the latest resolved state once per
 * render-loop frame via [tick]; drives the camera orbit and the
 * `setMovement` dispatch through the callbacks the caller supplies,
 * so the selftest drives it with a recording lambda and no session.
 *
 * Dispatch rule (Android's `shouldDispatchMovement`, cycle 346 — the
 * W1 rework): dispatch when the resolved state changes, or every
 * [PcJoystickMovement.DISPATCH_INTERVAL_MS] while input is held, or
 * when the yaw moved past its threshold (0.02 rad with input held,
 * 0.04 without — the no-input branch also requires the autopilot to
 * be idle, which never holds on Windows: no autopilot exists here).
 * On [release] (pointer up / panel removed / view stopped) exactly
 * one NEUTRAL dispatch goes out and the sink disengages, so a held
 * joystick can never stick.
 */
class PcJoystickMovementSink(
    private val turnSpeedRadPerSec: Float = PcJoystickMovement.DEFAULT_TURN_SPEED_RAD_PER_SEC,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** The avatar heading accumulator (radians, 0 faces east — the base's bodyYaw convention). */
    var yaw: Float = 0f
        private set

    /** True while a joystick press is in flight (a state was fed and not yet released). */
    var engaged: Boolean = false
        private set

    private var lastState: PcTouchJoystickState? = null
    private var lastUp: Int = 0
    private var lastFly: Boolean = false
    private var lastAlwaysRun: Boolean = false
    private var lastDispatchMs: Long = 0L

    /** The heading at the last dispatch (Android's `lastYaw`) — the yaw-change arm of the W1 rule. */
    private var lastYaw: Float = 0f

    /**
     * Feed the latest resolved state for this frame. [bodyYaw] seeds
     * the heading accumulator on engage (the session's current
     * bodyYaw — movement turns FROM where the avatar faces, it
     * never snaps it to zero). [up] (-1/0/+1) and [fly] come from
     * keyboard input alongside optional joystick state. [onOrbitCamera]
     * receives the yaw delta to apply to the view camera; [onDispatch]
     * receives each `setMovement` call to make.
     */
    fun tick(
        state: PcTouchJoystickState,
        dtSeconds: Float,
        bodyYaw: Float,
        onOrbitCamera: (Float) -> Unit,
        onDispatch: (PcJoystickMovement.Dispatch) -> Unit,
        up: Int = 0,
        fly: Boolean = false,
        alwaysRun: Boolean = false,
    ) {
        val flyChanged = fly != lastFly
        val hasVertical = up != 0
        if (!state.active && !hasVertical) {
            if (engaged) {
                lastFly = fly
                lastUp = 0
                lastAlwaysRun = alwaysRun
                release(fly, onDispatch)
            } else if (flyChanged) {
                yaw = bodyYaw
                lastFly = fly
                lastUp = 0
                lastAlwaysRun = alwaysRun
                lastDispatchMs = nowMs()
                lastYaw = yaw
                onDispatch(PcJoystickMovement.neutralDispatch(yaw, fly = fly))
            }
            return
        }
        if (!engaged) {
            engaged = true
            yaw = bodyYaw
            lastState = null
            lastUp = 0
            lastDispatchMs = 0L
            lastYaw = bodyYaw
        }
        if (abs(state.turnRate) > PcJoystickMovement.TURN_ORBIT_THRESHOLD) {
            val deltaYaw = state.turnRate * turnSpeedRadPerSec * dtSeconds
            yaw = PcJoystickMovement.integrateYaw(yaw, state.turnRate, dtSeconds, turnSpeedRadPerSec)
            onOrbitCamera(deltaYaw)
        }
        val hasInput = state.forwardDir != 0 || state.strafeDir != 0 || hasVertical ||
            PcJoystickMovement.turnDir(state.turnRate) != 0
        val now = nowMs()
        val stateChanged = state != lastState || up != lastUp || fly != lastFly || alwaysRun != lastAlwaysRun
        val refreshDue = hasInput && (lastDispatchMs == 0L || now - lastDispatchMs >= PcJoystickMovement.DISPATCH_INTERVAL_MS)
        val yawChanged = PcJoystickMovement.yawChanged(lastYaw, yaw, hasInput)
        // W1 (cycle 346): the no-input yaw branch needs the autopilot
        // idle — always false on Windows (no autopilot; base gap
        // B346-2) — so it is carried as the literal `false` here,
        // never a faked idle.
        if (PcJoystickMovement.shouldDispatch(stateChanged, hasInput, refreshDue, yawChanged, autoPilotIdle = false)) {
            lastState = state
            lastUp = up
            lastFly = fly
            lastAlwaysRun = alwaysRun
            lastDispatchMs = now
            lastYaw = yaw
            onDispatch(PcJoystickMovement.toDispatch(state, yaw, up = up, fly = fly, alwaysRun = alwaysRun))
        }
    }

    /** End the press: one NEUTRAL dispatch, then disengage. No-op when not engaged. */
    fun release(onDispatch: (PcJoystickMovement.Dispatch) -> Unit) = release(lastFly, onDispatch)

    /** End the press with an explicit [fly] flag: one NEUTRAL dispatch, then disengage. No-op when not engaged. */
    fun release(fly: Boolean, onDispatch: (PcJoystickMovement.Dispatch) -> Unit) {
        if (!engaged) return
        engaged = false
        lastState = null
        lastUp = 0
        lastFly = fly
        lastDispatchMs = 0L
        onDispatch(PcJoystickMovement.neutralDispatch(yaw, fly = fly))
    }
}

