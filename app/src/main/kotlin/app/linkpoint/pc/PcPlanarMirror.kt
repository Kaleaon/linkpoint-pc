package app.linkpoint.pc

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL30
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tan

/** Camera pose snapshot used for planar mirror reflection and oblique near-plane clipping. */
data class MirrorCameraPose(
    val eye: Vec3,
    val center: Vec3,
    val up: Vec3 = Vec3(0f, 0f, 1f),
    val exposure: Float = PcGl33Pipeline.DEFAULT_HDR_EXPOSURE,
)

/**
 * Resolved world-space geometry and parameters of a visible Second Life planar mirror prim
 * (modeled on Linkpoint-Android `ResolvedPlanarMirror` in `PlanarMirrorMath.kt:12-28`).
 */
data class ResolvedPlanarMirror(
    val localId: Long,
    /** World-space center point lying on the mirror plane. */
    val planePoint: Vec3,
    /** Unit world-space normal of the mirror plane oriented toward the viewer camera. */
    val planeNormal: Vec3,
    /** World-space prim extents `(sx, sy, sz)`. */
    val scale: Vec3,
    /** Probe near-clip distance in metres. */
    val clipDistance: Float = 0.05f,
    /** Probe ambiance multiplier. */
    val ambiance: Float = 1.0f,
    /** Whether the mirror probe is flagged dynamic. */
    val isDynamic: Boolean = true,
    /** Squared distance from the camera eye to [planePoint]. */
    val distSq: Float = 0f,
)

/**
 * Pure-Kotlin planar mirror reflection math, Eric Lengyel oblique near-plane clipping,
 * active mirror scoping, and synchronized camera exposure (modeled on Linkpoint-Android
 * `PlanarMirrorMath.kt:12-320`).
 */
object PcPlanarMirrorMath {
    /** Maximum offscreen planar mirror render target dimension in pixels. */
    const val MAX_MIRROR_TARGET_SIZE: Int = 512

    private const val MIN_OBLIQUE_PLANE_DISTANCE: Double = 1e-4
    private const val MIN_OBLIQUE_NORMAL_Z: Double = 0.05
    private const val MIN_OBLIQUE_C_DOT_Q: Double = 1e-4

    /**
     * Compute the half-resolution offscreen planar mirror target dimensions, capped at
     * [maxDimension] while preserving the viewport aspect ratio.
     */
    fun resolveMirrorTargetSize(
        viewportWidth: Int,
        viewportHeight: Int,
        maxDimension: Int = MAX_MIRROR_TARGET_SIZE,
    ): Pair<Int, Int> {
        if (viewportWidth <= 0 || viewportHeight <= 0 || maxDimension <= 0) return 0 to 0
        var w = (viewportWidth / 2).coerceAtLeast(1)
        var h = (viewportHeight / 2).coerceAtLeast(1)
        val longest = maxOf(w, h)
        if (longest > maxDimension) {
            val scale = maxDimension.toFloat() / longest.toFloat()
            w = (w * scale).toInt().coerceAtLeast(1)
            h = (h * scale).toInt().coerceAtLeast(1)
        }
        return w to h
    }

    /** Reflect world-space [point] across the plane `([planePoint], [planeNormal])`. */
    fun reflectPoint(point: Vec3, planePoint: Vec3, planeNormal: Vec3): Vec3 {
        val n = planeNormal.normalized()
        val dist = (point - planePoint).dot(n)
        return Vec3(
            point.x - 2f * dist * n.x,
            point.y - 2f * dist * n.y,
            point.z - 2f * dist * n.z,
        )
    }

    /** Reflect direction vector [dir] across the plane with unit [planeNormal]. */
    fun reflectDirection(dir: Vec3, planeNormal: Vec3): Vec3 {
        val n = planeNormal.normalized()
        val d = dir.dot(n)
        return Vec3(
            dir.x - 2f * d * n.x,
            dir.y - 2f * d * n.y,
            dir.z - 2f * d * n.z,
        )
    }

    /**
     * Compute the reflected camera pose across the mirror plane `([planePoint], [planeNormal])`,
     * preserving the main camera's synchronized [MirrorCameraPose.exposure].
     */
    fun reflectCameraPose(
        cameraPose: MirrorCameraPose,
        planePoint: Vec3,
        planeNormal: Vec3,
    ): MirrorCameraPose {
        val n = planeNormal.normalized()
        val reflectedEye = reflectPoint(cameraPose.eye, planePoint, n)
        val reflectedCenter = reflectPoint(cameraPose.center, planePoint, n)
        val rawUp = reflectDirection(cameraPose.up, n)
        val reflectedUp = if (rawUp.length() > 1e-5f) rawUp.normalized() else Vec3(0f, 0f, 1f)
        return cameraPose.copy(
            eye = reflectedEye,
            center = reflectedCenter,
            up = reflectedUp,
            exposure = cameraPose.exposure,
        )
    }

    /** Standard right-handed OpenGL column-major perspective projection matrix (`z_ndc in [-1, 1]`). */
    fun buildPerspectiveProjectionMatrix(
        fovYDegrees: Double,
        aspect: Double,
        near: Double,
        far: Double,
        out: DoubleArray = DoubleArray(16),
    ): DoubleArray {
        val clampedFov = fovYDegrees.coerceIn(10.0, 150.0)
        val clampedAspect = aspect.coerceIn(0.2, 5.0)
        val safeNear = near.coerceAtLeast(1e-4)
        val safeFar = maxOf(far, safeNear + 1.0)
        val f = 1.0 / tan(Math.toRadians(clampedFov * 0.5))
        val nf = 1.0 / (safeNear - safeFar)
        out.fill(0.0)
        out[0] = f / clampedAspect
        out[5] = f
        out[10] = (safeFar + safeNear) * nf
        out[11] = -1.0
        out[14] = 2.0 * safeFar * safeNear * nf
        return out
    }

    /**
     * Build an oblique near-plane OpenGL perspective projection matrix (Eric Lengyel's method)
     * aligning the near clip plane with the mirror plane `([planePoint], [planeNormal])`.
     * Modifies ONLY row 3 (indices `2, 6, 10, 14`), preserving screen-space UV projection.
     * Returns `null` when the mirror plane is behind the reflected eye, grazing, or degenerate.
     */
    fun buildObliqueProjectionMatrix(
        reflectedPose: MirrorCameraPose,
        planePoint: Vec3,
        planeNormal: Vec3,
        standardProjection: DoubleArray,
        out: DoubleArray = DoubleArray(16),
    ): DoubleArray? {
        if (standardProjection.size < 16 || out.size < 16) return null
        val m0 = standardProjection[0]
        val m5 = standardProjection[5]
        val m10 = standardProjection[10]
        val m14 = standardProjection[14]
        if (!m0.isFinite() || !m5.isFinite() || !m10.isFinite() || !m14.isFinite() ||
            abs(m0) < 1e-9 || abs(m5) < 1e-9 || abs(m14) < 1e-9
        ) {
            return null
        }

        var fx = reflectedPose.center.x.toDouble() - reflectedPose.eye.x.toDouble()
        var fy = reflectedPose.center.y.toDouble() - reflectedPose.eye.y.toDouble()
        var fz = reflectedPose.center.z.toDouble() - reflectedPose.eye.z.toDouble()
        val fLen = sqrt(fx * fx + fy * fy + fz * fz)
        if (!fLen.isFinite() || fLen < 1e-6) return null
        fx /= fLen; fy /= fLen; fz /= fLen

        val upX = reflectedPose.up.x.toDouble()
        val upY = reflectedPose.up.y.toDouble()
        val upZ = reflectedPose.up.z.toDouble()
        var sx = fy * upZ - fz * upY
        var sy = fz * upX - fx * upZ
        var sz = fx * upY - fy * upX
        val sLen = sqrt(sx * sx + sy * sy + sz * sz)
        if (!sLen.isFinite() || sLen < 1e-6) return null
        sx /= sLen; sy /= sLen; sz /= sLen

        val ux = sy * fz - sz * fy
        val uy = sz * fx - sx * fz
        val uz = sx * fy - sy * fx

        var nx = planeNormal.x.toDouble()
        var ny = planeNormal.y.toDouble()
        var nz = planeNormal.z.toDouble()
        val nLen = sqrt(nx * nx + ny * ny + nz * nz)
        if (!nLen.isFinite() || nLen < 1e-6) return null
        nx /= nLen; ny /= nLen; nz /= nLen

        val cx = sx * nx + sy * ny + sz * nz
        val cy = ux * nx + uy * ny + uz * nz
        val cz = -(fx * nx + fy * ny + fz * nz)
        val dx = planePoint.x.toDouble() - reflectedPose.eye.x.toDouble()
        val dy = planePoint.y.toDouble() - reflectedPose.eye.y.toDouble()
        val dz = planePoint.z.toDouble() - reflectedPose.eye.z.toDouble()
        val cw = -(nx * dx + ny * dy + nz * dz)

        if (!cw.isFinite() || cw >= -MIN_OBLIQUE_PLANE_DISTANCE) return null
        if (!cz.isFinite() || cz >= -MIN_OBLIQUE_NORMAL_Z) return null

        val qx = sign(cx) / m0
        val qy = sign(cy) / m5
        val qz = -1.0
        val qw = (1.0 + m10) / m14

        val cDotQ = cx * qx + cy * qy + cz * qz + cw * qw
        if (!cDotQ.isFinite() || cDotQ <= MIN_OBLIQUE_C_DOT_Q) return null

        val scale = 2.0 / cDotQ
        if (!scale.isFinite() || scale <= 0.0) return null

        if (out !== standardProjection) {
            standardProjection.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = 16)
        }
        out[2] = scale * cx
        out[6] = scale * cy
        out[10] = scale * cz + 1.0
        out[14] = scale * cw
        if (!out[2].isFinite() || !out[6].isFinite() || !out[10].isFinite() || !out[14].isFinite()) {
            return null
        }
        return out
    }

    /** Convert a column-major 16-double projection array into [Mat4]. */
    fun toMat4(m: DoubleArray): Mat4 = Mat4(FloatArray(16) { i -> m[i].toFloat() })

    /**
     * Derive the unit world-space mirror plane normal from the prim's thinnest local axis,
     * oriented toward [cameraEye].
     */
    fun resolveMirrorPlaneNormal(
        planePoint: Vec3,
        worldRotation: Quat,
        scale: Vec3,
        cameraEye: Vec3,
    ): Vec3 {
        val sx = abs(scale.x)
        val sy = abs(scale.y)
        val sz = abs(scale.z)
        val localNormal = when {
            sx < sy && sx < sz -> Vec3(1f, 0f, 0f)
            sy < sx && sy < sz -> Vec3(0f, 1f, 0f)
            else -> Vec3(0f, 0f, 1f)
        }
        var worldNormal = worldRotation.rotate(localNormal).normalized()
        val toCamera = cameraEye - planePoint
        if (worldNormal.dot(toCamera) < 0f) {
            worldNormal = Vec3(-worldNormal.x, -worldNormal.y, -worldNormal.z)
        }
        return worldNormal
    }

    /**
     * Select the nearest visible planar mirror within [drawDistanceMeters] of [cameraEye],
     * tie-broken by ascending `localId` (active mirror scoping).
     */
    fun selectNearestMirror(
        candidates: List<ResolvedPlanarMirror>,
        cameraEye: Vec3,
        drawDistanceMeters: Float,
    ): ResolvedPlanarMirror? {
        val maxDistSq = drawDistanceMeters * drawDistanceMeters
        var best: ResolvedPlanarMirror? = null
        var bestDistSq = Float.POSITIVE_INFINITY
        var bestLocalId = Long.MAX_VALUE
        for (c in candidates) {
            val dx = c.planePoint.x - cameraEye.x
            val dy = c.planePoint.y - cameraEye.y
            val dz = c.planePoint.z - cameraEye.z
            val d2 = dx * dx + dy * dy + dz * dz
            if (d2 > maxDistSq) continue
            if (d2 < bestDistSq || (d2 == bestDistSq && c.localId < bestLocalId)) {
                bestDistSq = d2
                bestLocalId = c.localId
                best = c.copy(distSq = d2)
            }
        }
        return best
    }
}

/**
 * Offscreen linear HDR planar mirror target (`RGBA16F` + `DEPTH_COMPONENT24`) with
 * synchronized exposure and active mirror scoping. Render-thread only.
 */
class PlanarMirrorTarget {
    var fbo: Int = 0
        private set
    var colorTex: Int = 0
        private set
    var depthRbo: Int = 0
        private set
    var width: Int = 0
        private set
    var height: Int = 0
        private set
    var activeMirrorLocalId: Long = 0L
        private set
    var mirrorViewProj: Mat4 = Mat4.identity()
        private set
    var synchronizedExposure: Float = PcGl33Pipeline.DEFAULT_HDR_EXPOSURE
        private set

    val isReady: Boolean get() = fbo != 0 && colorTex != 0 && width > 0 && height > 0

    fun ensureSize(viewportW: Int, viewportH: Int): Boolean {
        val (tw, th) = PcPlanarMirrorMath.resolveMirrorTargetSize(viewportW, viewportH)
        if (tw <= 0 || th <= 0) return false
        if (fbo != 0 && width == tw && height == th) return true
        destroy()

        val newFbo = GL30.glGenFramebuffers()
        val newTex = GL11.glGenTextures()
        val newRbo = GL30.glGenRenderbuffers()

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, newTex)
        GL11.glTexImage2D(
            GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F,
            tw, th, 0,
            GL11.GL_RGBA, GL30.GL_HALF_FLOAT, null as ByteBuffer?,
        )
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)

        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, newRbo)
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, tw, th)
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0)

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, newFbo)
        GL30.glFramebufferTexture2D(
            GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, newTex, 0,
        )
        GL30.glFramebufferRenderbuffer(
            GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, newRbo,
        )
        val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)

        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(newFbo)
            GL11.glDeleteTextures(newTex)
            GL30.glDeleteRenderbuffers(newRbo)
            return false
        }
        fbo = newFbo
        colorTex = newTex
        depthRbo = newRbo
        width = tw
        height = th
        return true
    }

    fun beginPass(mirrorLocalId: Long, viewProj: Mat4, exposure: Float) {
        activeMirrorLocalId = mirrorLocalId
        mirrorViewProj = viewProj
        synchronizedExposure = exposure
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo)
        GL11.glViewport(0, 0, width, height)
    }

    fun endPass() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
    }

    fun clearActiveMirror() {
        activeMirrorLocalId = 0L
    }

    fun resetOnContextRebuild() {
        fbo = 0; colorTex = 0; depthRbo = 0; width = 0; height = 0; activeMirrorLocalId = 0L
    }

    fun destroy() {
        if (fbo != 0) GL30.glDeleteFramebuffers(fbo)
        if (colorTex != 0) GL11.glDeleteTextures(colorTex)
        if (depthRbo != 0) GL30.glDeleteRenderbuffers(depthRbo)
        resetOnContextRebuild()
    }
}
