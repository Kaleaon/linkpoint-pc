package app.linkpoint.pc

import app.linkpoint.core.scene.CameraMode
import kotlin.math.abs

/**
 * Unified keyboard + tap-pulse + touch-joystick locomotion coordinator
 * (pure Kotlin — no Swing, no OpenGL, covered directly by `--selftest`).
 *
 * Merges:
 * 1. Continuous held keyboard axes ([PcInputAxesState]) from [PcWorldInputController],
 * 2. 160 ms discrete tap pulses ([PcMovementStepPulses]) drained from
 *    [PcWorldInputController.drainMovementPulses],
 * 3. On-screen virtual touch joystick state ([PcTouchJoystickState]), and
 * 4. Live flight state, always-run toggle, and Cam-cluster fly Up/Down overrides.
 */
data class PcMergedMovementInput(
    val joystickState: PcTouchJoystickState,
    val upDir: Int,
    val fly: Boolean,
    val alwaysRun: Boolean,
    val turnOrbitPulseRad: Float,
)

/**
 * Thread-safe pure coordinator shared between EDT input listeners and the
 * 3D render loop in [View3DPanel].
 */
class PcUnifiedLocomotionCoordinator(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val stepPulses = PcMovementStepPulses(nowMs)
    private var turnOrbitPulseConsumed: Boolean = true

    @Volatile var isFlying: Boolean = false
        private set

    @Volatile var alwaysRun: Boolean = false
        private set

    @Volatile var flyVerticalOverride: Int = 0

    fun toggleFly(): Boolean {
        val next = !isFlying
        isFlying = next
        if (!next) flyVerticalOverride = 0
        return next
    }

    fun setFlying(flying: Boolean) {
        isFlying = flying
        if (!flying) flyVerticalOverride = 0
    }

    fun toggleAlwaysRun(): Boolean {
        val next = !alwaysRun
        alwaysRun = next
        return next
    }

    fun pulseVerticalStep(dir: Int) {
        synchronized(lock) {
            stepPulses.pulseVertical(dir.coerceIn(-1, 1))
        }
    }

    /**
     * Feed drained tap pulses from [PcWorldInputController.drainMovementPulses]
     * into [PcMovementStepPulses] so sub-frame key taps emit a 160 ms step.
     */
    fun drainPulses(pulses: List<PcWorldAction>) {
        if (pulses.isEmpty()) return
        synchronized(lock) {
            for (action in pulses) {
                when (action) {
                    PcWorldAction.MOVE_FORWARD -> stepPulses.pulseForward(1)
                    PcWorldAction.MOVE_BACKWARD -> stepPulses.pulseForward(-1)
                    PcWorldAction.STRAFE_LEFT -> stepPulses.pulseStrafe(1)
                    PcWorldAction.STRAFE_RIGHT -> stepPulses.pulseStrafe(-1)
                    PcWorldAction.TURN_LEFT -> {
                        stepPulses.pulseTurn(1)
                        turnOrbitPulseConsumed = false
                    }
                    PcWorldAction.TURN_RIGHT -> {
                        stepPulses.pulseTurn(-1)
                        turnOrbitPulseConsumed = false
                    }
                    PcWorldAction.JUMP_FLY_UP -> stepPulses.pulseVertical(1)
                    PcWorldAction.CROUCH_FLY_DOWN -> stepPulses.pulseVertical(-1)
                    else -> Unit
                }
            }
        }
    }

    /** Cancel all active step pulses and vertical overrides (called on focus loss / view stop). */
    fun cancelAll() {
        synchronized(lock) {
            stepPulses.cancelAll()
            turnOrbitPulseConsumed = true
        }
        flyVerticalOverride = 0
    }

    /**
     * Merge held keyboard [axes], active 160 ms tap pulses, and virtual
     * [joystick] state into a single frame input for [PcJoystickMovementSink].
     */
    fun mergeInputs(
        axes: PcInputAxesState,
        joystick: PcTouchJoystickState,
        now: Long = nowMs(),
    ): PcMergedMovementInput {
        val pulse: PcStepPulseState
        val orbitPulseRad: Float
        synchronized(lock) {
            pulse = stepPulses.snapshot(now)
            orbitPulseRad = if (!turnOrbitPulseConsumed && pulse.turnOrbitRad != 0f) {
                turnOrbitPulseConsumed = true
                pulse.turnOrbitRad
            } else {
                0f
            }
        }

        val kbForward = axisToDir(axes.moveForward)
        val kbStrafe = axisToDir(axes.moveStrafe)
        val kbUp = axisToDir(axes.moveUp)
        val kbTurn = if (abs(axes.turnYaw) > 0.05f) axes.turnYaw.coerceIn(-1f, 1f) else 0f

        val forwardDir = when {
            kbForward != 0 -> kbForward
            pulse.forward != 0 -> pulse.forward
            else -> joystick.forwardDir
        }
        val strafeDir = when {
            kbStrafe != 0 -> kbStrafe
            pulse.strafe != 0 -> pulse.strafe
            else -> joystick.strafeDir
        }
        val upDir = when {
            kbUp != 0 -> kbUp
            pulse.up != 0 -> pulse.up
            else -> flyVerticalOverride.coerceIn(-1, 1)
        }
        val turnRate = when {
            kbTurn != 0f -> kbTurn
            pulse.turn != 0 -> pulse.turn.toFloat()
            else -> joystick.turnRate
        }
        val runDetent = joystick.runDetent || (alwaysRun && (forwardDir != 0 || strafeDir != 0))
        val active = joystick.active ||
            forwardDir != 0 ||
            strafeDir != 0 ||
            upDir != 0 ||
            abs(turnRate) > PcJoystickMovement.TURN_ORBIT_THRESHOLD

        return PcMergedMovementInput(
            joystickState = PcTouchJoystickState(
                forwardDir = forwardDir,
                strafeDir = strafeDir,
                turnRate = turnRate,
                runDetent = runDetent,
                active = active,
            ),
            upDir = upDir,
            fly = isFlying,
            alwaysRun = alwaysRun,
            turnOrbitPulseRad = orbitPulseRad,
        )
    }

    private fun axisToDir(value: Float): Int = when {
        value > 0.1f -> 1
        value < -0.1f -> -1
        else -> 0
    }
}

/** Map [PcCameraMode] (rig coupling mode) to core [CameraMode]. */
fun PcCameraMode.toCoreCameraMode(): CameraMode = when (this) {
    PcCameraMode.ORBIT -> CameraMode.ThirdPerson
    PcCameraMode.MOUSELOOK -> CameraMode.Mouselook
    PcCameraMode.FREE_PAN -> CameraMode.Flycam
    PcCameraMode.FOCUS -> CameraMode.Orbit
}

/** Map core [CameraMode] to [PcCameraMode] (rig coupling mode). */
fun CameraMode.toPcCameraMode(): PcCameraMode = when (this) {
    CameraMode.ThirdPerson -> PcCameraMode.ORBIT
    CameraMode.Mouselook -> PcCameraMode.MOUSELOOK
    CameraMode.Flycam -> PcCameraMode.FREE_PAN
    CameraMode.Orbit -> PcCameraMode.FOCUS
}
