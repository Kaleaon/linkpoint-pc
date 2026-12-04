/**
 * Bridge port of the Android trunk's `core/scene/PredictiveTexturePreloader`
 * (Android 6bb511b5, mirror cycle 121) — predictive low-res mip preloading:
 * throttle, motion, telemetry, `selectTargetMipDimension`, `PcFrustumCuller`
 * + `PcCameraPose` (from trunk `CameraRig.kt`). DELETE when linkpoint-base
 * lands its own in commonMain (O-C120-BASE).
 *
 * Trap T-C120-6: `tick()` returns empty when disabled — do not port it as
 * always-on. The disabled path updates telemetry; the throttled path does
 * not. The planner is INJECTED (default: empty) — see the SPEC-ONLY note.
 */
package app.linkpoint.pc

import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Camera pose (trunk `CameraRig.kt` `CameraPose`, same shape). */
data class PcCameraPose(
    val eye: Vec3,
    val center: Vec3,
    val up: Vec3 = Vec3(0f, 0f, 1f),
    val fovYDegrees: Float = 60f,
)

/**
 * Lightweight 6-plane perspective view frustum culler in region space (Z-up).
 *
 * Allows `WorldRenderer` to skip bounding spheres that lie completely outside the camera
 * frustum, cutting GPU draw calls and CPU skinning/flexi updates in crowded regions.
 */
class PcFrustumCuller private constructor(
    private val planes: Array<Plane>,
) {
    /** Plane equation `nx*x + ny*y + nz*z + d >= 0` means inside the frustum. */
    private class Plane(val nx: Float, val ny: Float, val nz: Float, val d: Float) {
        fun signedDistance(p: Vec3): Float = nx * p.x + ny * p.y + nz * p.z + d
    }

    /** True when the sphere `(center, radius)` intersects or lies inside the view frustum. */
    fun intersectsSphere(center: Vec3, radius: Float): Boolean {
        val r = radius.coerceAtLeast(0f)
        for (p in planes) {
            if (p.signedDistance(center) < -r) return false
        }
        return true
    }

    companion object {
        /**
         * Construct the 6 frustum planes directly from a [PcCameraPose], viewport aspect ratio,
         * and near/far clip distances (meters).
         */
        fun fromCamera(
            pose: PcCameraPose,
            aspect: Float,
            near: Float = 0.1f,
            far: Float = 256f,
        ): PcFrustumCuller {
            val fwd = normalize(pose.center - pose.eye)
            val right = normalize(cross(fwd, pose.up))
            val up = normalize(cross(right, fwd))

            val halfV = far * tan(Math.toRadians((pose.fovYDegrees * 0.5).coerceIn(5.0, 85.0))).toFloat()
            val halfH = halfV * aspect.coerceAtLeast(0.2f)
            val frontFar = fwd * far

            val nearCenter = pose.eye + fwd * near
            val farCenter = pose.eye + frontFar

            val nearP = planeFromPointNormal(nearCenter, fwd)
            val farP = planeFromPointNormal(farCenter, Vec3(-fwd.x, -fwd.y, -fwd.z))
            val rightP = planeFromPointNormal(pose.eye, normalize(cross(up, frontFar + right * halfH)))
            val leftP = planeFromPointNormal(pose.eye, normalize(cross(frontFar - right * halfH, up)))
            val topP = planeFromPointNormal(pose.eye, normalize(cross(frontFar + up * halfV, right)))
            val bottomP = planeFromPointNormal(pose.eye, normalize(cross(right, frontFar - up * halfV)))

            return PcFrustumCuller(arrayOf(nearP, farP, leftP, rightP, topP, bottomP))
        }

        private operator fun Vec3.times(s: Float) = Vec3(x * s, y * s, z * s)

        private fun planeFromPointNormal(point: Vec3, normal: Vec3): Plane {
            val n = normalize(normal)
            return Plane(n.x, n.y, n.z, -(n.x * point.x + n.y * point.y + n.z * point.z))
        }

        private fun cross(a: Vec3, b: Vec3) = Vec3(
            a.y * b.z - a.z * b.y,
            a.z * b.x - a.x * b.z,
            a.x * b.y - a.y * b.x,
        )

        private fun normalize(v: Vec3): Vec3 {
            val l = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
            return if (l > 1e-6f) Vec3(v.x / l, v.y / l, v.z / l) else Vec3(1f, 0f, 0f)
        }
    }
}

/** One predictive low-resolution mipmap preload decision produced by [PcPredictiveTexturePreloader]. */
data class PcPredictiveTextureRequest(
    val textureId: UUID,
    val targetMaxDimension: Int,
    val priorityScore: Float,
    val isAvatarAsset: Boolean,
    val inOuterFrustumZone: Boolean,
)

/** Live diagnostics emitted by [PcPredictiveTexturePreloader] for Settings UI and world HUD. */
data class PcPredictivePreloadTelemetry(
    val enabled: Boolean = true,
    val outerZoneObjects: Int = 0,
    val queuedThisPass: Int = 0,
    val totalMipsQueued: Long = 0L,
    val totalMipsDecoded: Long = 0L,
    val totalMipsUpgraded: Long = 0L,
    val lastPassTimestampMs: Long = 0L,
)

data class PcCameraMotion(
    val forward: Vec3,
    val velocity: Vec3,
    val turnDirection: Vec3,
    val speedMetersPerSec: Float,
    val angularTurnDot: Float,
)

/**
 * Predictive texture preloading engine that discovers objects & avatars in the player's
 * immediate outer frustum (expanded peripheral cone + camera velocity/pan look-ahead +
 * close-range 360° proximity halo) and preloads lower-resolution JPEG 2000 mipmaps
 * (32px–128px) BEFORE those objects fully enter the active viewport.
 *
 * When an object subsequently swings into the viewport, its preview mipmap is already decoded
 * and ready for instant textured display while full-resolution promotion completes seamlessly
 * from cached J2K bytes with zero duplicate HTTP downloads.
 */
class PcPredictiveTexturePreloader(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
) {
    private val _telemetry = MutableStateFlow(PcPredictivePreloadTelemetry())
    val telemetry: StateFlow<PcPredictivePreloadTelemetry> = _telemetry.asStateFlow()

    @Volatile var enabled: Boolean = true
        set(value) {
            field = value
            _telemetry.value = _telemetry.value.copy(enabled = value)
        }

    private var lastPassMs: Long = 0L
    private var prevEye: Vec3? = null
    private var prevForward: Vec3? = null
    private var prevPoseMs: Long = 0L
    private var totalMipsQueued: Long = 0L

    /**
     * Input to an injected planner (`tick()`'s `plan` parameter): everything
     * the real `planPreloads` needs, without the `SceneStore` surface it
     * cannot have yet (SPEC-ONLY — see the note below `tick()`). The
     * default planner ignores it and returns an empty list.
     */
    data class PlanInput(
        val pose: PcCameraPose,
        val aspect: Float,
        val viewportFovDegrees: Float,
        val drawDistanceMeters: Float,
        val motion: PcCameraMotion,
        val peekMaterial: (UUID) -> GltfMaterial?,
        val isTextureAlreadyReadyOrQueued: (UUID) -> Boolean,
        val batterySaver: Boolean,
        val maxRequests: Int,
    )

    /**
     * Run a throttled predictive preload pass from the 3D render/sync loop.
     * Returns the list of newly queued predictive mipmap requests (empty when throttled or disabled).
     */
    fun tick(
        pose: PcCameraPose,
        aspect: Float,
        viewportFovDegrees: Float,
        drawDistanceMeters: Float,
        nowMs: Long,
        peekMaterial: (UUID) -> GltfMaterial? = { null },
        isTextureAlreadyReadyOrQueued: (UUID) -> Boolean = { false },
        requestMip: (UUID, Int) -> Boolean,
        decodedMipsCount: () -> Long = { 0L },
        upgradedMipsCount: () -> Long = { 0L },
        batterySaver: Boolean = false,
        maxRequestsPerPass: Int = if (batterySaver) BATTERY_SAVER_MAX_REQUESTS_PER_PASS else DEFAULT_MAX_REQUESTS_PER_PASS,
        plan: (PlanInput) -> Pair<Int, List<PcPredictiveTextureRequest>> = { 0 to emptyList() },
    ): List<PcPredictiveTextureRequest> {
        if (!enabled) {
            _telemetry.value = _telemetry.value.copy(
                enabled = false,
                queuedThisPass = 0,
                totalMipsDecoded = decodedMipsCount(),
                totalMipsUpgraded = upgradedMipsCount(),
            )
            return emptyList()
        }

        val motion = updateCameraMotion(pose, nowMs)
        val significantMove = motion.speedMetersPerSec >= 1.5f || motion.angularTurnDot < 0.992f
        val effectiveInterval = if (significantMove) minIntervalMs / 2L else minIntervalMs
        if (lastPassMs != 0L && nowMs - lastPassMs < effectiveInterval) {
            return emptyList()
        }
        lastPassMs = nowMs

        val (outerCount, planned) = plan(
            PlanInput(
                pose = pose,
                aspect = aspect,
                viewportFovDegrees = viewportFovDegrees,
                drawDistanceMeters = drawDistanceMeters,
                motion = motion,
                peekMaterial = peekMaterial,
                isTextureAlreadyReadyOrQueued = isTextureAlreadyReadyOrQueued,
                batterySaver = batterySaver,
                maxRequests = maxRequestsPerPass,
            ),
        )

        val queued = ArrayList<PcPredictiveTextureRequest>(planned.size)
        for (req in planned) {
            if (requestMip(req.textureId, req.targetMaxDimension)) {
                queued += req
                totalMipsQueued++
            }
        }

        _telemetry.value = PcPredictivePreloadTelemetry(
            enabled = true,
            outerZoneObjects = outerCount,
            queuedThisPass = queued.size,
            totalMipsQueued = totalMipsQueued,
            totalMipsDecoded = decodedMipsCount(),
            totalMipsUpgraded = upgradedMipsCount(),
            lastPassTimestampMs = nowMs,
        )
        return queued
    }

    /** Reset motion history (e.g., on region change or teleport). */
    fun resetMotion() {
        prevEye = null
        prevForward = null
        prevPoseMs = 0L
        lastPassMs = 0L
    }


    private fun updateCameraMotion(pose: PcCameraPose, nowMs: Long): PcCameraMotion {
        val fwd = normalize(pose.center - pose.eye)
        val pe = prevEye
        val pf = prevForward
        val dtSec = if (prevPoseMs > 0L) ((nowMs - prevPoseMs) / 1000f).coerceIn(0.016f, 2.0f) else 0f

        var vel = Vec3.ZERO
        var speed = 0f
        var turnDir = Vec3.ZERO
        var turnDot = 1f

        if (pe != null && pf != null && dtSec > 0f) {
            val dx = pose.eye.x - pe.x
            val dy = pose.eye.y - pe.y
            val dz = pose.eye.z - pe.z
            val distMoved = sqrt(dx * dx + dy * dy + dz * dz)
            // Ignore sudden teleports (> 30m jump in a single interval).
            if (distMoved <= 30f) {
                val rawSpeed = (distMoved / dtSec).coerceAtMost(MAX_PREDICTED_SPEED_MPS)
                if (distMoved > 1e-4f) {
                    val inv = rawSpeed / distMoved
                    vel = Vec3(dx * inv, dy * inv, dz * inv)
                    speed = rawSpeed
                }
            }
            turnDot = (fwd.x * pf.x + fwd.y * pf.y + fwd.z * pf.z).coerceIn(-1f, 1f)
            val tx = fwd.x - pf.x
            val ty = fwd.y - pf.y
            val tz = fwd.z - pf.z
            val tLen = sqrt(tx * tx + ty * ty + tz * tz)
            if (tLen > 0.005f) {
                turnDir = Vec3(tx / tLen, ty / tLen, tz / tLen)
            }
        }

        prevEye = pose.eye
        prevForward = fwd
        prevPoseMs = nowMs
        return PcCameraMotion(fwd, vel, turnDir, speed, turnDot)
    }

    /**
     * SPEC-ONLY (mirror cycle 121, mirror120 spec §3): the real planner
     * (`planPreloads`) needs the trunk's `SceneStore` world transform /
     * `SimObject` / avatar-appearance surface (`AvatarAppearanceResolver`,
     * `AvatarTextureSlots`, `AvatarAppearanceState`) — base commonMain has
     * no `attachmentRoot` / `avatarAppearance` and no resolver, so the
     * planner cannot be ported yet. `tick()` takes the planner as an
     * injected function instead; the default returns an empty list. The
     * scoring table below is the spec for the real planner when base lands
     * the surface (trunk §11.2, Android spec V15/V19 — NOT executed here):
     *
     * - Zones: outer far `min(draw*1.18, draw+36)` (battery `min(draw*1.08,
     *   draw+16)`); near halo 18 m (battery 10 m); outer FOV margin 32°
     *   (battery 18°), capped 142°; pullback 2.5 m; look-ahead 0.65 s
     *   (velocity + turn 0.45 blend), FOV +18° capped 135°.
     * - Avatar pass: self always in-viewport; bounds radius 2.2 m;
     *   predictive iff in-viewport OR near halo OR outer frustum OR
     *   look-ahead frustum. Baked slots preloaded: 6 (HEAD, UPPER, LOWER,
     *   EYES, HAIR, SKIRT) — the background engine uses 11; the two lists
     *   differ deliberately. Attachment textures get baseScore + 2.
     * - World pass: objects already in the viewport are SKIPPED (budget is
     *   for imminent arrivals only). Radius = `0.5 * |scale|`, min 1.0.
     * - Scoring (lower = first): self 0; outer avatar `10 + dist*0.6 -
     *   approachBonus`; in-viewport avatar `40 + dist*0.8`; world `100 +
     *   dist - sizeBonus - approachBonus` where `sizeBonus =
     *   min(radius*2, 12)` and `approachBonus = velocityDot*18` (speed >=
     *   0.4) `+ turnDot*22` (turn < 0.997), each clamped >= 0. Per-texture
     *   dedup keeps the MAX target dim and MIN score. Sorted ascending,
     *   capped at `maxRequestsPerPass` (12 default, 5 battery saver).
     * - Baked-slot constants (trunk `AvatarTextureSlots`): HEAD_BAKED 8,
     *   UPPER_BAKED 9, LOWER_BAKED 10, EYES_BAKED 11, SKIRT_BAKED 12,
     *   HAIR_BAKED 19, LEFTARM_BAKED 20, LEFTLEG_BAKED 21, AUX1_BAKED 22,
     *   AUX2_BAKED 23, AUX3_BAKED 24; `IMG_INVISIBLE`
     *   38b86f85-2575-52a9-a531-23108d8da837, `IMG_DEFAULT_AVATAR`
     *   c228d1cf-4b5d-4ba8-84f4-899a0796aa97.
     */
    companion object {
        const val DEFAULT_MIN_INTERVAL_MS: Long = 240L
        const val DEFAULT_MAX_REQUESTS_PER_PASS: Int = 12
        const val BATTERY_SAVER_MAX_REQUESTS_PER_PASS: Int = 5
        const val OUTER_FOV_MARGIN_DEGREES: Float = 32f
        const val OUTER_RANGE_MULTIPLIER: Float = 1.18f
        const val OUTER_RANGE_EXTRA_METERS: Float = 36f
        const val NEAR_HALO_RADIUS_METERS: Float = 18f
        const val BATTERY_SAVER_NEAR_HALO_METERS: Float = 10f
        const val PERIPHERAL_PULLBACK_METERS: Float = 2.5f
        const val LOOKAHEAD_SECONDS: Float = 0.65f
        const val MAX_PREDICTED_SPEED_MPS: Float = 24f
        const val AVATAR_BOUNDS_RADIUS: Float = 2.2f

        /** Mip target dims (trunk `TextureFetcher` constants, same values). */
        const val MIN_PRELOAD_MIP_DIM: Int = 32
        const val DEFAULT_PRELOAD_MIP_DIM: Int = 64
        const val AVATAR_PRELOAD_MIP_DIM: Int = 128

        // Baked avatar texture slots, trunk `AvatarTextureSlots` values
        // as literals — base commonMain has no `AvatarTextureSlots`
        // surface (only `BakedTextures.TextureIndex`, same numbers):
        // HEAD_BAKED 8, UPPER_BAKED 9, LOWER_BAKED 10, EYES_BAKED 11,
        // HAIR_BAKED 19, SKIRT_BAKED 12. Used by the spec-only planner.
        private val BAKED_SLOTS = intArrayOf(8, 9, 10, 11, 19, 12)

        /**
         * Select the target low-resolution mipmap max dimension (32, 64, or 128 px) for an object
         * entering the immediate predictive frustum.
         */
        fun selectTargetMipDimension(
            distanceMeters: Float,
            radiusMeters: Float,
            isAvatar: Boolean,
            batterySaver: Boolean = false,
        ): Int {
            val raw = when {
                isAvatar -> if (distanceMeters <= 28f) AVATAR_PRELOAD_MIP_DIM else DEFAULT_PRELOAD_MIP_DIM
                distanceMeters <= 24f || (radiusMeters / max(distanceMeters, 1f)) >= 0.14f -> DEFAULT_PRELOAD_MIP_DIM
                else -> MIN_PRELOAD_MIP_DIM
            }
            return if (batterySaver) {
                raw.coerceAtMost(if (isAvatar) DEFAULT_PRELOAD_MIP_DIM else MIN_PRELOAD_MIP_DIM)
            } else {
                raw
            }
        }

        private fun boundingRadius(o: SimObject): Float {
            val sx = abs(o.scale.x)
            val sy = abs(o.scale.y)
            val sz = abs(o.scale.z)
            return (0.5f * sqrt(sx * sx + sy * sy + sz * sz)).coerceAtLeast(1.0f)
        }

        private fun normalize(v: Vec3): Vec3 {
            val l = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
            return if (l > 1e-6f) Vec3(v.x / l, v.y / l, v.z / l) else Vec3(1f, 0f, 0f)
        }
    }
}
