package app.linkpoint.pc

import kotlin.math.PI
import kotlin.math.abs

/**
 * Mirror cycle 415 — CameraRig coupling chunk of Android
 * 96331384cc0617617a6f7446fd00bb86f71b55bb (parent fe51689d):
 * core/scene/CameraRig.kt +313/-25 and the new
 * core CameraRigCouplingTest (+233), read verbatim via the GitHub
 * API this cycle. Constants, labels, thresholds and test vectors
 * below are the trunk's, never invented.
 *
 * Windows translation (mouse + keyboard desktop, multi-window):
 * the trunk's single-finger touch drag becomes a mouse drag in the
 * active viewport with the SAME numeric scales (pan scale, orbit
 * yaw/pitch per pixel) — no Windows-specific rescaling is pinned
 * by the trunk, so none is invented here. Keyboard turn/move keys
 * feed [resolvePcCameraMovementStep] as explicitTurn /
 * hasMovementInput exactly as the trunk's controls do. This is a
 * pure contract/resolver: the WinUI 3 shell owns the live rig
 * state per view and applies these decisions; nothing here reads
 * or writes movement/session state. UNVERIFIED-ON-WINDOWS.
 */

/** Trunk CameraMode, relabelled in 96331384. ORBIT is now "Follow". */
enum class PcCameraMode(val label: String) {
    /** Third-person movement mode locked behind the avatar's head; turning the camera turns the avatar. */
    ORBIT("Follow"),

    /** First-person view from the avatar's head; turning the camera turns the avatar. */
    MOUSELOOK("Mouselook"),

    /** Camera-only orbit around the avatar/focused point; never moves or turns the avatar. */
    FOCUS("Free Orbit"),

    /** Camera-only free pan decoupled from the avatar; dragging pans, avatar untouched. */
    FREE_PAN("Camera Pan"),
    ;

    /** True when turning the camera turns the avatar's facing heading in lockstep. */
    val couplesAvatarHeading: Boolean
        get() = this == ORBIT || this == MOUSELOOK
}

const val PC_CAMERA_MIN_DISTANCE: Float = 1.2f
const val PC_CAMERA_MAX_DISTANCE: Float = 64f
const val PC_CAMERA_DEFAULT_DISTANCE: Float = 7.5f
const val PC_CAMERA_DEFAULT_PITCH: Float = 0.32f

/** Wrap an angle in radians into `(-PI, PI]`; non-finite resolves to 0. */
fun pcCameraWrapAngle(radians: Float): Float {
    if (!radians.isFinite()) return 0f
    val twoPi = (2.0 * PI).toFloat()
    var a = (radians + PI.toFloat()) % twoPi
    if (a < 0f) a += twoPi
    return a - PI.toFloat()
}

/** Deterministic camera snap presets relative to the avatar's facing yaw (trunk values). */
enum class PcCameraSnapPreset(
    val label: String,
    val yawOffsetRad: Float,
    val pitchRad: Float,
    val distanceMeters: Float,
    val decouplesAvatar: Boolean,
) {
    BEHIND("Behind", 0f, PC_CAMERA_DEFAULT_PITCH, PC_CAMERA_DEFAULT_DISTANCE, false),
    SHOULDER("Shoulder", 0.24f, 0.18f, 3.2f, false),
    FRONT("Front", PI.toFloat(), 0.14f, 3.8f, true),
    LEFT("Left", (PI / 2.0).toFloat(), 0.18f, 4.6f, true),
    RIGHT("Right", -(PI / 2.0).toFloat(), 0.18f, 4.6f, true),
    OVERHEAD("Overhead", 0f, 1.15f, 12.0f, false),
}

/** User-saved camera snap angle relative to the avatar's facing heading. */
data class PcCameraSnapAngle(
    val yawOffsetRad: Float,
    val pitchRad: Float,
    val distanceMeters: Float,
    val decouplesAvatar: Boolean,
) {
    fun serialize(): String =
        "$yawOffsetRad|$pitchRad|$distanceMeters|${if (decouplesAvatar) 1 else 0}"

    companion object {
        fun parse(raw: String?): PcCameraSnapAngle? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split('|')
            if (parts.size != 4) return null
            val yawOffset = parts[0].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val pitch = parts[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val dist = parts[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val decouples = when (parts[3]) {
                "1", "true" -> true
                "0", "false" -> false
                else -> return null
            }
            return PcCameraSnapAngle(
                yawOffsetRad = pcCameraWrapAngle(yawOffset),
                pitchRad = pitch.coerceIn(-0.45f, 1.42f),
                distanceMeters = dist.coerceIn(PC_CAMERA_MIN_DISTANCE, PC_CAMERA_MAX_DISTANCE),
                decouplesAvatar = decouples,
            )
        }
    }
}

/** Pure rig state after a snap/reset/mode entry (shell applies it to the active view). */
data class PcCameraSnapState(
    val mode: PcCameraMode,
    val yaw: Float,
    val pitch: Float,
    val distanceMeters: Float,
    val lockedYawOffset: Float,
)

/** Snap to [preset] relative to [avatarYaw]; deterministic, no cumulative drift. */
fun resolvePcCameraSnapPreset(preset: PcCameraSnapPreset, avatarYaw: Float): PcCameraSnapState =
    PcCameraSnapState(
        mode = if (preset.decouplesAvatar) PcCameraMode.FOCUS else PcCameraMode.ORBIT,
        yaw = pcCameraWrapAngle(avatarYaw + preset.yawOffsetRad),
        pitch = preset.pitchRad.coerceIn(-0.45f, 1.42f),
        distanceMeters = preset.distanceMeters.coerceIn(PC_CAMERA_MIN_DISTANCE, PC_CAMERA_MAX_DISTANCE),
        lockedYawOffset = if (preset.decouplesAvatar) 0f else preset.yawOffsetRad,
    )

/** Snap to a user-saved [angle] relative to [avatarYaw]. */
fun resolvePcCameraSnapCustom(angle: PcCameraSnapAngle, avatarYaw: Float): PcCameraSnapState =
    PcCameraSnapState(
        mode = if (angle.decouplesAvatar) PcCameraMode.FOCUS else PcCameraMode.ORBIT,
        yaw = pcCameraWrapAngle(avatarYaw + angle.yawOffsetRad),
        pitch = angle.pitchRad.coerceIn(-0.45f, 1.42f),
        distanceMeters = angle.distanceMeters.coerceIn(PC_CAMERA_MIN_DISTANCE, PC_CAMERA_MAX_DISTANCE),
        lockedYawOffset = if (angle.decouplesAvatar) 0f else pcCameraWrapAngle(angle.yawOffsetRad),
    )

/** Capture the current angle relative to [avatarYaw] for later snap-back. */
fun capturePcCameraSnapAngle(
    mode: PcCameraMode,
    yaw: Float,
    pitch: Float,
    distanceMeters: Float,
    avatarYaw: Float,
): PcCameraSnapAngle = PcCameraSnapAngle(
    yawOffsetRad = pcCameraWrapAngle(yaw - avatarYaw),
    pitchRad = pitch.coerceIn(-0.45f, 1.42f),
    distanceMeters = distanceMeters.coerceIn(PC_CAMERA_MIN_DISTANCE, PC_CAMERA_MAX_DISTANCE),
    decouplesAvatar = !mode.couplesAvatarHeading,
)

/** Reset to the locked-behind-head movement camera (trunk resetToDefault). */
fun resolvePcCameraReset(avatarYaw: Float): PcCameraSnapState = PcCameraSnapState(
    mode = PcCameraMode.ORBIT,
    yaw = pcCameraWrapAngle(avatarYaw),
    pitch = PC_CAMERA_DEFAULT_PITCH,
    distanceMeters = PC_CAMERA_DEFAULT_DISTANCE,
    lockedYawOffset = 0f,
)

/** Trunk cycleMode order: ORBIT -> FOCUS -> FREE_PAN -> MOUSELOOK -> ORBIT. */
fun pcCameraNextMode(mode: PcCameraMode): PcCameraMode = when (mode) {
    PcCameraMode.ORBIT -> PcCameraMode.FOCUS
    PcCameraMode.FOCUS -> PcCameraMode.FREE_PAN
    PcCameraMode.FREE_PAN -> PcCameraMode.MOUSELOOK
    PcCameraMode.MOUSELOOK -> PcCameraMode.ORBIT
}

/** Pitch clamp for orbit input: mouselook reaches -1.42, other modes -0.45; max 1.42. */
fun pcCameraClampPitch(mode: PcCameraMode, pitch: Float): Float =
    pitch.coerceIn(if (mode == PcCameraMode.MOUSELOOK) -1.42f else -0.45f, 1.42f)

/** What one mouse-drag delta does in the active mode (trunk handleTouchDrag scales). */
sealed interface PcCameraDragStep {
    data object None : PcCameraDragStep
    data class Pan(val deltaRight: Float, val deltaUp: Float) : PcCameraDragStep
    data class Orbit(val deltaYaw: Float, val deltaPitch: Float) : PcCameraDragStep
}

fun resolvePcCameraMouseDrag(
    mode: PcCameraMode,
    distanceMeters: Float,
    deltaXPx: Float,
    deltaYPx: Float,
): PcCameraDragStep {
    if (deltaXPx == 0f && deltaYPx == 0f) return PcCameraDragStep.None
    return if (mode == PcCameraMode.FREE_PAN) {
        val panScale = (distanceMeters * 0.0022f).coerceIn(0.006f, 0.09f)
        PcCameraDragStep.Pan(deltaRight = -deltaXPx * panScale, deltaUp = deltaYPx * panScale)
    } else {
        PcCameraDragStep.Orbit(deltaYaw = -deltaXPx * 0.006f, deltaPitch = deltaYPx * 0.004f)
    }
}

/**
 * Avatar target heading: coupled modes follow camera yaw minus
 * [lockedYawOffset]; camera-only modes leave [currentAvatarYaw] untouched.
 */
fun pcCameraAvatarHeading(
    mode: PcCameraMode,
    cameraYaw: Float,
    lockedYawOffset: Float,
    currentAvatarYaw: Float,
): Float =
    if (mode.couplesAvatarHeading) pcCameraWrapAngle(cameraYaw - lockedYawOffset)
    else pcCameraWrapAngle(currentAvatarYaw)

/** Pure decision output: whether/how a frame dispatches avatar movement/turning. */
data class PcCameraMovementStep(
    val shouldDispatch: Boolean,
    val avatarYaw: Float,
    val effectiveTurn: Int,
)

/**
 * Trunk resolveMovementStep, verbatim logic: coupled modes rotate the
 * avatar and emit a +/-1 turn flag while heading changes (threshold
 * 0.02 rad with movement input, else 0.03) so the simulator rotates
 * the body even standing still; camera-only modes never alter
 * avatarYaw and never dispatch without explicit locomotion input.
 * A finished camera-turn pulse dispatches one clean turn=0 settle frame.
 */
fun resolvePcCameraMovementStep(
    mode: PcCameraMode,
    cameraYaw: Float,
    lockedYawOffset: Float,
    currentAvatarYaw: Float,
    lastDispatchedAvatarYaw: Float,
    hasMovementInput: Boolean,
    explicitTurn: Int,
    stateChanged: Boolean,
    moveRefreshDue: Boolean,
    autoPilotIdle: Boolean,
    cameraTurnPulseActive: Boolean,
): PcCameraMovementStep {
    val coupled = mode.couplesAvatarHeading
    val targetAvatarYaw = if (coupled) {
        pcCameraWrapAngle(cameraYaw - lockedYawOffset)
    } else {
        pcCameraWrapAngle(currentAvatarYaw)
    }
    val yawDelta = pcCameraWrapAngle(targetAvatarYaw - lastDispatchedAvatarYaw)
    val yawThreshold = if (hasMovementInput) 0.02f else 0.03f
    val avatarYawChanged = coupled && abs(yawDelta) > yawThreshold

    val effectiveTurn = when {
        explicitTurn != 0 -> explicitTurn
        avatarYawChanged && autoPilotIdle -> if (yawDelta > 0f) 1 else -1
        else -> 0
    }

    val turnSettled = !avatarYawChanged && !hasMovementInput && cameraTurnPulseActive
    val shouldDispatch = stateChanged ||
        (hasMovementInput && (moveRefreshDue || avatarYawChanged)) ||
        (avatarYawChanged && autoPilotIdle) ||
        turnSettled

    return PcCameraMovementStep(
        shouldDispatch = shouldDispatch,
        avatarYaw = targetAvatarYaw,
        effectiveTurn = effectiveTurn,
    )
}
