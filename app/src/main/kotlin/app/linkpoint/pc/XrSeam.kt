package app.linkpoint.pc

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.tan

/**
 * The Phase 6 XR spike, step 1 — the XR seam (design §9, session 274,
 * Dec 2, 2026; mirror cycle 71).
 *
 * This mirrors the DESIGN spec (§9), not the Android trunk code: the
 * trunk seam was still in flight / uncommitted when this leg landed,
 * so cycle 72 re-verified this file field-for-field against the landed
 * trunk `core/.../xr/` seam (commit 94a86e5, Dec 2, 2026) and
 * delta-mirrored it: quaternion normalisation in `rotate` (the trunk
 * normalises; a scaled quaternion is not a rotation without it), the
 * `project` helper the trunk ships, the trunk's finite-input guards,
 * and the trunk's `reset()`-from-`ERROR` edge (O-XR-1 closed — see
 * `XrSessionController`). Where §9 pins a value, this file pins the
 * same value; where §9 is silent, this file adds nothing beyond what
 * the trunk seam itself adds.
 *
 * What this step IS: pure per-eye camera math (head pose → per-eye
 * view triples + per-eye projection), the session state machine, and
 * the runtime-probe interface with the honest no-runtime stub. Pure
 * Kotlin, no Android imports, no native code, no OpenXR loader.
 *
 * What this step is NOT (the traps §9 names, none of them copied):
 * no native bridge, no session/swapchain creation, no swapchain images
 * as Filament external render targets, no controller profiles, no
 * in-headset UI — all of that is bridge step 2, still to build and
 * still device-gated. The flat projection is never re-derived here:
 * the flat world keeps its own camera (`WorldRenderer`
 * `setProjection(60.0, aspect, …)`); the rig only ever presents the
 * same world a second way. The IPD split is the flat fallback only —
 * the live path uses the per-eye poses from `xrLocateViews` verbatim
 * (the runtime already applies the wearer's IPD). No Cardboard/GVR
 * anywhere.
 *
 * Pinned facts carried from §9 (not re-decided here): loader Khronos
 * 1.1.65, staged at `~/workspace/tools/openxr/v1.1.65/`
 * (`openxr_loader_for_android-1.1.65.aar`); trunk `minSdk` 26, above
 * the loader AAR's 24; graphics binding Vulkan
 * (`XrGraphicsBindingVulkanKHR`); reference space `LOCAL`. The native
 * session attaches behind [XrSessionController] on a device; the
 * controller owns no native handle. U-33 (§14) advances by the seam
 * only.
 *
 * Windows parameters: the bridge app is the interim form — this seam
 * is the bridge's XR surface. The WinUI 3 native shell gets a spec
 * note only (`winui/mirror71-windows-followup.md`); there is no second
 * implementation here. The shipped probe is the honest no-runtime stub:
 * this machine has no OpenXR runtime and the bridge links no OpenXR
 * SDK, so the probe reports that instead of inventing a runtime.
 * UNVERIFIED-ON-WINDOWS until Joe runs it, like everything in the
 * bridge; the XR half additionally needs a headset + runtime, which
 * no machine here has.
 */

/** A 3-vector in SL world metres, z-up (the trunk orbit-camera convention). */
data class XrVec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: XrVec3) = XrVec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: XrVec3) = XrVec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Double) = XrVec3(x * scale, y * scale, z * scale)
}

/**
 * A unit quaternion `[x, y, z, w]`, the same convention as
 * `Environment.directionFrom`: it rotates +X. Identity orientation
 * looks along +X with up +Z — the trunk orbit camera's convention
 * (`WorldRenderer` yaw 0 = +X, `lookAt` up `(0, 0, 1)`).
 */
data class XrQuat(val x: Double, val y: Double, val z: Double, val w: Double)

/**
 * One eye's view: the exact triple Filament's
 * `Camera.lookAt(eye, target, up)` takes.
 */
data class XrEyeView(val eye: XrVec3, val target: XrVec3, val up: XrVec3)

/**
 * Head pose → per-eye views + per-eye projection (design §9).
 *
 * Per eye: `forward = q·(1,0,0)`, `up = q·(0,0,1)`,
 * `right = q·(0,1,0)`; eye position = head position ± (`IPD`/2)·right
 * (left eye −, right eye +); eye target = eye position + forward.
 */
object XrCameraRig {
    /**
     * Default interpupillary distance, 0.064 m — the trunk fallback
     * ONLY. The live path uses the per-eye poses from `xrLocateViews`
     * verbatim; this exists for the flat fallback and procedural poses.
     */
    const val DEFAULT_IPD_METRES: Double = 0.064

    /**
     * Rotate [v] by the unit quaternion [q] (double precision). [q] is
     * normalised first, exactly like the trunk's `rotateVector`: a
     * non-unit quaternion still rotates correctly, and a zero-norm
     * quaternion is the identity, not a crash (trunk
     * `XrCameraRigTest.nonUnitQuaternionRotatesLikeUnit`).
     */
    fun rotate(q: XrQuat, v: XrVec3): XrVec3 {
        require(
            q.x.isFinite() && q.y.isFinite() && q.z.isFinite() && q.w.isFinite() &&
                v.x.isFinite() && v.y.isFinite() && v.z.isFinite(),
        ) { "non-finite quaternion/vector" }
        val n = kotlin.math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        if (n < 1e-9) return v
        val x = q.x / n; val y = q.y / n; val z = q.z / n; val w = q.w / n
        // t = 2 * (q.xyz × v); v' = v + q.w * t + (q.xyz × t).
        val tx = 2.0 * (y * v.z - z * v.y)
        val ty = 2.0 * (z * v.x - x * v.z)
        val tz = 2.0 * (x * v.y - y * v.x)
        return XrVec3(
            v.x + w * tx + (y * tz - z * ty),
            v.y + w * ty + (z * tx - x * tz),
            v.z + w * tz + (x * ty - y * tx),
        )
    }

    /**
     * Per-eye views from a head pose. Returns `(left, right)`.
     * [ipdMetres] is the fallback split; pass the runtime's per-eye
     * poses instead whenever a session is running.
     */
    fun eyeViews(
        headPosition: XrVec3,
        orientation: XrQuat,
        ipdMetres: Double = DEFAULT_IPD_METRES,
    ): Pair<XrEyeView, XrEyeView> {
        require(ipdMetres.isFinite() && ipdMetres >= 0.0) { "ipdMetres must be finite and >= 0, was $ipdMetres" }
        require(
            headPosition.x.isFinite() && headPosition.y.isFinite() && headPosition.z.isFinite() &&
                orientation.x.isFinite() && orientation.y.isFinite() &&
                orientation.z.isFinite() && orientation.w.isFinite(),
        ) { "non-finite head pose" }
        val forward = rotate(orientation, XrVec3(1.0, 0.0, 0.0))
        val up = rotate(orientation, XrVec3(0.0, 0.0, 1.0))
        val right = rotate(orientation, XrVec3(0.0, 1.0, 0.0))
        val halfIpd = ipdMetres / 2.0
        val leftEye = headPosition - right * halfIpd
        val rightEye = headPosition + right * halfIpd
        return Pair(
            XrEyeView(leftEye, leftEye + forward, up),
            XrEyeView(rightEye, rightEye + forward, up),
        )
    }

    /**
     * Flat mode (no session): both eyes take the orbit camera's
     * eye/target/up, so XR is a second presentation of the one world,
     * never a second world pipeline.
     *
     * Shape note (cycle 72, matching the trunk exactly): the returned
     * pair shares ONE `XrEyeView` instance (`Pair(view, view)` — the
     * trunk's `flatEyeViews` returns `view to view`, XrCameraRig.kt
     * :139-140). The three vectors are values, so the triples are
     * right, but the pair's two sides are the same object — a caller
     * mutating one side's fields (if they were ever made mutable)
     * would mutate the other. Two distinct copies would remove the
     * hazard; the trunk has not fixed it, so this file stays matching
     * and the observation stays open as a trunk follow-up, not a
     * silent divergence.
     */
    fun flatEyeViews(eye: XrVec3, target: XrVec3, up: XrVec3): Pair<XrEyeView, XrEyeView> {
        require(
            eye.x.isFinite() && eye.y.isFinite() && eye.z.isFinite() &&
                target.x.isFinite() && target.y.isFinite() && target.z.isFinite() &&
                up.x.isFinite() && up.y.isFinite() && up.z.isFinite(),
        ) { "non-finite flat camera" }
        val view = XrEyeView(eye, target, up)
        return Pair(view, view)
    }

    /**
     * Per-eye projection from the runtime's per-eye `XrFovf`
     * (angles in radians) plus near/far: the asymmetric-frustum 4×4,
     * row-major `DoubleArray` of 16, OpenGL clip convention (near →
     * NDC z −1, far → +1).
     */
    fun fovToProjection(
        angleLeft: Double,
        angleRight: Double,
        angleUp: Double,
        angleDown: Double,
        near: Double,
        far: Double,
    ): DoubleArray {
        require(
            angleLeft.isFinite() && angleRight.isFinite() &&
                angleUp.isFinite() && angleDown.isFinite(),
        ) { "non-finite FOV" }
        require(near > 0.0 && near.isFinite() && far > near && far.isFinite()) {
            "need 0 < near < far (finite)"
        }
        require(angleLeft < angleRight) { "angleLeft ($angleLeft) must be < angleRight ($angleRight)" }
        require(angleDown < angleUp) { "angleDown ($angleDown) must be < angleUp ($angleUp)" }
        val left = near * tan(angleLeft)
        val right = near * tan(angleRight)
        val bottom = near * tan(angleDown)
        val top = near * tan(angleUp)
        val rl = right - left
        val tb = top - bottom
        val fn = far - near
        return doubleArrayOf(
            2.0 * near / rl, 0.0, (right + left) / rl, 0.0,
            0.0, 2.0 * near / tb, (top + bottom) / tb, 0.0,
            0.0, 0.0, -(far + near) / fn, -2.0 * far * near / fn,
            0.0, 0.0, -1.0, 0.0,
        )
    }

    /**
     * Symmetric helper from vertical FOV (degrees) + aspect. Matches
     * the flat world's 60° vertical (`WorldRenderer`
     * `setProjection(60.0, aspect, …)`); the rig never re-derives the
     * flat projection — this is for procedural / fallback poses only.
     */
    fun symmetricProjection(
        verticalFovDegrees: Double,
        aspect: Double,
        near: Double,
        far: Double,
    ): DoubleArray {
        require(verticalFovDegrees > 0.0 && verticalFovDegrees < 180.0) {
            "verticalFovDegrees must be in (0, 180), was $verticalFovDegrees"
        }
        require(aspect > 0.0) { "aspect must be > 0, was $aspect" }
        val top = near * tan(Math.toRadians(verticalFovDegrees / 2.0))
        val right = top * aspect
        return fovToProjection(
            angleLeft = -kotlin.math.atan(right / near),
            angleRight = kotlin.math.atan(right / near),
            angleUp = kotlin.math.atan(top / near),
            angleDown = -kotlin.math.atan(top / near),
            near = near,
            far = far,
        )
    }

    /**
     * Projects a view-space point through row-major [m] to NDC
     * (divides by w) — the trunk's `project`, added cycle 72 so the
     * bridge can check a frustum the same way the trunk's suite does
     * (near → −1, far → +1, frustum edges → NDC ±1).
     */
    fun project(m: DoubleArray, x: Double, y: Double, z: Double): DoubleArray {
        require(m.size == 16) { "projection matrix must have 16 components" }
        val w = m[12] * x + m[13] * y + m[14] * z + m[15]
        require(w != 0.0 && w.isFinite()) { "projection w is 0" }
        return doubleArrayOf(
            (m[0] * x + m[1] * y + m[2] * z + m[3]) / w,
            (m[4] * x + m[5] * y + m[6] * z + m[7]) / w,
            (m[8] * x + m[9] * y + m[10] * z + m[11]) / w,
        )
    }
}

/**
 * The head-tracking math of the Android step-2 surface (mirror cycle
 * 73, Android `OpenXrSessionManager`, remote main cb2c91d2): the
 * rotation-vector IMU path — recenter, delta-from-base, and the
 * yaw/pitch derivation — as pure functions over [XrQuat], in the
 * same ENU Z-up convention (Android's sensor returns [w, x, y, z];
 * the bridge stores [x, y, z, w]).
 *
 * What the Android file IS: a runtime probe (intent-service query +
 * known-package list: Meta, Android XR, Pico, Monado, Steam Link XR)
 * plus the hardware rotation-vector sensor feeding head-pose
 * rotations into the stereo rig, with recenter and a live
 * yaw/pitch readout. What it is NOT: there is no `xrCreateSession`,
 * no swapchain, no frame loop in it — the native session is still
 * bridge step 2 on every platform, and this object mirrors only the
 * math the Android file actually ships. The Windows translations
 * (probe via the OpenXR loader's instance enumeration, IMU via
 * `Windows.Devices.Sensors` OrientationSensor / SpatialLocator
 * instead of Android's SensorManager) live in the spec note
 * `winui/mirror73-windows-followup.md` — no native code here, no
 * OpenXR SDK linked, no sensor read on this machine.
 *
 * The probe half maps onto the seam that already exists here:
 * Android's `XrRuntimeStatus.openXrDetected` / `runtimeName` is
 * [XrProbeResult.Present] / [XrProbeResult.Absent], and
 * `trackingActive` is [XrSessionState.SESSION_RUNNING] behind
 * [XrSessionController]. The `onHeadPose` delta this object
 * computes is what the controller's caller feeds
 * [XrCameraRig.eyeViews] as the head orientation.
 */
object XrHeadTracker {
    /**
     * The recenter step (Android `recenter()`): the inverse of the
     * current raw pose, so the user's current direction becomes
     * forward. The conjugate of a unit quaternion is its inverse;
     * a scaled raw pose recenters to a scaled identity, which
     * [deltaQuat] normalises away.
     */
    fun recenterQuat(raw: XrQuat): XrQuat = XrQuat(-raw.x, -raw.y, -raw.z, raw.w)

    /** Hamilton product `a * b` (apply `b` first, then `a`). */
    fun multiply(a: XrQuat, b: XrQuat): XrQuat = XrQuat(
        a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
        a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
        a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
        a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
    )

    /**
     * Normalise (Android `normalize`): a zero-norm quaternion is
     * the identity, not a crash — the same edge [XrCameraRig.rotate]
     * carries.
     */
    fun normalize(q: XrQuat): XrQuat {
        require(
            q.x.isFinite() && q.y.isFinite() && q.z.isFinite() && q.w.isFinite(),
        ) { "non-finite quaternion" }
        val n = kotlin.math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        if (n < 1e-9) return XrQuat(0.0, 0.0, 0.0, 1.0)
        return XrQuat(q.x / n, q.y / n, q.z / n, q.w / n)
    }

    /**
     * The live delta (Android `onSensorChanged`: `invBase * raw`,
     * normalised): the head rotation since recenter, the value
     * `onHeadPose` carries.
     */
    fun deltaQuat(baseInverse: XrQuat, raw: XrQuat): XrQuat =
        normalize(multiply(baseInverse, raw))

    /**
     * Yaw/pitch in degrees from a delta quaternion — Android's exact
     * formulas (`onSensorChanged`): yaw about Z (ENU up) from
     * `atan2(2(wz + xy), 1 − 2(y² + z²))`, pitch from
     * `asin(2(wy − zx))`, clamped to `[-1, 1]` before the arcsine.
     * Returns `(yawDeg, pitchDeg)`.
     *
     * Singularity, pinned not hidden: at pitch ±90° (gimbal lock)
     * yaw is mathematically undefined — the `atan2` denominator
     * `1 − 2(y² + z²)` is zero there, and its sign is pure rounding.
     * Android's Float arithmetic rounds it positive (yaw 0);
     * the bridge's Double arithmetic rounds it negative (yaw ±180).
     * Both are the same undefined yaw; callers must not steer on
     * yaw at the poles. Selftest pins pitch 90 and accepts either
     * singular yaw. The pitch check itself uses a 1e-4 tolerance,
     * not 1e-9: `asin` near ±1 amplifies a 1-ulp input error
     * (`2·sin²(π/4)` is 0.9999999999999998, not 1) into ~1.2e-6
     * degrees — deterministic IEEE arithmetic, not flakiness.
     */
    fun yawPitchDeg(delta: XrQuat): Pair<Double, Double> {
        require(
            delta.x.isFinite() && delta.y.isFinite() &&
                delta.z.isFinite() && delta.w.isFinite(),
        ) { "non-finite delta quaternion" }
        val yawRad = atan2(
            2.0 * (delta.w * delta.z + delta.x * delta.y),
            1.0 - 2.0 * (delta.y * delta.y + delta.z * delta.z),
        )
        val sinP = (2.0 * (delta.w * delta.y - delta.z * delta.x)).coerceIn(-1.0, 1.0)
        val pitchRad = asin(sinP)
        return Pair(Math.toDegrees(yawRad), Math.toDegrees(pitchRad))
    }
}

/** The XR session lifecycle (design §9). */
enum class XrSessionState {
    IDLE,
    PROBING,
    READY,
    SESSION_RUNNING,
    SESSION_STOPPED,
    NO_RUNTIME,
    ERROR,
}

/**
 * The session state machine (design §9):
 * `IDLE → PROBING → READY → SESSION_RUNNING → SESSION_STOPPED → IDLE`,
 * with `NO_RUNTIME` as the probe-failure terminal from `PROBING`
 * (`reset` returns to `IDLE`) and `ERROR` reachable from any state on
 * a failed transition. Only the legal edges exist; anything else
 * throws [IllegalStateException]. The controller owns no native handle
 * — the native session (bridge step 2) attaches behind it on a device.
 *
 * ERROR-latch reading, PINNED to the trunk (cycle 72, trunk
 * `XrSession.kt:59-60`): a probe that throws latches `ERROR` with
 * `lastError` instead of propagating; anything else throws
 * `IllegalStateException`. A *failed transition* is a legal
 * transition attempted that fails internally; an illegal call throws
 * per the second sentence. The bridge controller is probe-decoupled
 * (no probe in the constructor, no `runtimeName`/`lastError` latch):
 * `beginProbe` / `probeSucceeded` / `probeFailed` are the manual
 * transitions and `fail()` is the manual latch the native probe path
 * calls when a native probe step throws. The observable edge table is
 * the trunk's.
 *
 * Note (O-XR-1, CLOSED cycle 72): §9's text gives `ERROR` no
 * outgoing edge, but the landed trunk DOES have one — `reset()` from
 * `ERROR` returns to `IDLE` (trunk `XrSession.kt` `reset()` +
 * `XrSessionTest.throwingProbeLatchesErrorInsteadOfPropagating`,
 * which resets from `ERROR` and asserts `IDLE` with `lastError`
 * cleared; the cycle-71 parity table lists the same edge). This
 * controller adopts it: `reset()` is legal from `NO_RUNTIME`,
 * `SESSION_STOPPED` and `ERROR`.
 */
class XrSessionController {
    var state: XrSessionState = XrSessionState.IDLE
        private set

    /** IDLE → PROBING. */
    fun beginProbe() = transition(XrSessionState.IDLE, XrSessionState.PROBING, "beginProbe")

    /** PROBING → READY. */
    fun probeSucceeded() = transition(XrSessionState.PROBING, XrSessionState.READY, "probeSucceeded")

    /** PROBING → NO_RUNTIME (the probe-failure terminal). */
    fun probeFailed() = transition(XrSessionState.PROBING, XrSessionState.NO_RUNTIME, "probeFailed")

    /** READY → SESSION_RUNNING. */
    fun startSession() = transition(XrSessionState.READY, XrSessionState.SESSION_RUNNING, "startSession")

    /** SESSION_RUNNING → SESSION_STOPPED. */
    fun stopSession() = transition(
        XrSessionState.SESSION_RUNNING, XrSessionState.SESSION_STOPPED, "stopSession",
    )

    /**
     * `SESSION_STOPPED → IDLE`, `NO_RUNTIME → IDLE`, `ERROR → IDLE`.
     * The `ERROR` edge is the trunk's recovery edge (adopted cycle 72,
     * O-XR-1 closed): a controller that latched `ERROR` resets to
     * `IDLE` and may probe again. No other state may reset.
     */
    fun reset() {
        when (state) {
            XrSessionState.SESSION_STOPPED, XrSessionState.NO_RUNTIME,
            XrSessionState.ERROR,
            -> state = XrSessionState.IDLE
            else -> throw IllegalStateException("reset is illegal from $state")
        }
    }

    /**
     * Any state → ERROR on a failed transition. Calling [fail] while
     * already in ERROR stays in ERROR (a second failure is not a
     * new illegal edge).
     */
    fun fail() {
        state = XrSessionState.ERROR
    }

    private fun transition(from: XrSessionState, to: XrSessionState, name: String) {
        if (state != from) throw IllegalStateException("$name is illegal from $state (needs $from)")
        state = to
    }
}

/**
 * What `probe()` can report (design §9). [XrProbeResult.Absent.xrResult]
 * is nullable — null means no native probe ran, so no code is invented.
 */
sealed interface XrProbeResult {
    /** A runtime answered the probe. */
    data class Present(val runtimeName: String) : XrProbeResult

    /**
     * No runtime: [reason] is the human line, [xrResult] the native
     * `XrResult` when a native probe ran (null when it did not).
     */
    data class Absent(val reason: String, val xrResult: Int?) : XrProbeResult

    /** The loader itself is missing — no probe could run at all. */
    data class LoaderMissing(val reason: String) : XrProbeResult
}

/** The runtime probe (design §9). */
interface XrRuntimeProbe {
    fun probe(): XrProbeResult
}

/**
 * The shipped stub — the honest degrade. The bridge links no OpenXR
 * SDK and this machine has no runtime, so the probe reports exactly
 * that, the Kotlin form of the oracle's behaviour (XR-NOTES.md: on
 * non-XR devices the probe returns a non-zero `XrResult` and the
 * activity shows "No XR runtime found" with a Back button, never a
 * crash). The real probe is the native bridge's `nativeProbeRuntime`
 * (`xrCreateInstance` → `xrGetSystem` head-mounted-display →
 * `xrGetSystemProperties` → `xrDestroyInstance`).
 */
object NoRuntimeXrProbe : XrRuntimeProbe {
    override fun probe(): XrProbeResult =
        XrProbeResult.Absent("No XR runtime found on this device", null)
}
