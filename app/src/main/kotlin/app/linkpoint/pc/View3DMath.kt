package app.linkpoint.pc

import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Pure 3D maths for the Milestone-3 view: column-major 4x4 matrices in the
 * OpenGL layout, an orbit camera, and terrain mesh construction from the
 * core's heightfield. No GL and no network here — the selftest exercises
 * these functions directly.
 *
 * World axes are Second Life's own: x east, y north, z up, in metres. The
 * view matrix is built with those axes, so scene data needs no conversion.
 */
class Mat4(val m: FloatArray = FloatArray(16)) {
    operator fun times(o: Mat4): Mat4 {
        val r = FloatArray(16)
        for (col in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += m[k * 4 + row] * o.m[col * 4 + k]
            r[col * 4 + row] = s
        }
        return Mat4(r)
    }

    /** Transform a point (w = 1, no perspective divide). */
    fun transform(v: Vec3): Vec3 = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z + m[12],
        m[1] * v.x + m[5] * v.y + m[9] * v.z + m[13],
        m[2] * v.x + m[6] * v.y + m[10] * v.z + m[14],
    )

    /** Transform a direction (w = 0). */
    fun transformDir(v: Vec3): Vec3 = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z,
        m[1] * v.x + m[5] * v.y + m[9] * v.z,
        m[2] * v.x + m[6] * v.y + m[10] * v.z,
    )

    /** Transform a homogeneous point (x, y, z, w) with perspective divide; returns null when w is near zero. */
    fun transformProjective(x: Float, y: Float, z: Float, w: Float = 1f): Vec3? {
        val rx = m[0] * x + m[4] * y + m[8] * z + m[12] * w
        val ry = m[1] * x + m[5] * y + m[9] * z + m[13] * w
        val rz = m[2] * x + m[6] * y + m[10] * z + m[14] * w
        val rw = m[3] * x + m[7] * y + m[11] * z + m[15] * w
        if (kotlin.math.abs(rw) < 1e-12f || !rw.isFinite()) return null
        return Vec3(rx / rw, ry / rw, rz / rw)
    }

    /** Full 4x4 matrix inverse (cofactor expansion); returns null if singular. */
    fun inverse(): Mat4? {
        val a00 = m[0]; val a01 = m[1]; val a02 = m[2]; val a03 = m[3]
        val a10 = m[4]; val a11 = m[5]; val a12 = m[6]; val a13 = m[7]
        val a20 = m[8]; val a21 = m[9]; val a22 = m[10]; val a23 = m[11]
        val a30 = m[12]; val a31 = m[13]; val a32 = m[14]; val a33 = m[15]

        val b00 = a00 * a11 - a01 * a10
        val b01 = a00 * a12 - a02 * a10
        val b02 = a00 * a13 - a03 * a10
        val b03 = a01 * a12 - a02 * a11
        val b04 = a01 * a13 - a03 * a11
        val b05 = a02 * a13 - a03 * a12
        val b06 = a20 * a31 - a21 * a30
        val b07 = a20 * a32 - a22 * a30
        val b08 = a20 * a33 - a23 * a30
        val b09 = a21 * a32 - a22 * a31
        val b10 = a21 * a33 - a23 * a31
        val b11 = a22 * a33 - a23 * a32

        val det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06
        if (kotlin.math.abs(det) < 1e-12f || !det.isFinite()) return null
        val invDet = 1f / det

        val out = FloatArray(16)
        out[0] = (a11 * b11 - a12 * b10 + a13 * b09) * invDet
        out[1] = (-a01 * b11 + a02 * b10 - a03 * b09) * invDet
        out[2] = (a31 * b05 - a32 * b04 + a33 * b03) * invDet
        out[3] = (-a21 * b05 + a22 * b04 - a23 * b03) * invDet
        out[4] = (-a10 * b11 + a12 * b08 - a13 * b07) * invDet
        out[5] = (a00 * b11 - a02 * b08 + a03 * b07) * invDet
        out[6] = (-a30 * b05 + a32 * b02 - a33 * b01) * invDet
        out[7] = (a20 * b05 - a22 * b02 + a23 * b01) * invDet
        out[8] = (a10 * b10 - a11 * b08 + a13 * b06) * invDet
        out[9] = (-a00 * b10 + a01 * b08 - a03 * b06) * invDet
        out[10] = (a30 * b04 - a31 * b02 + a33 * b00) * invDet
        out[11] = (-a20 * b04 + a21 * b02 - a23 * b00) * invDet
        out[12] = (-a10 * b09 + a11 * b07 - a12 * b06) * invDet
        out[13] = (a00 * b09 - a01 * b07 + a02 * b06) * invDet
        out[14] = (-a30 * b03 + a31 * b01 - a32 * b00) * invDet
        out[15] = (a20 * b03 - a21 * b01 + a22 * b00) * invDet
        return Mat4(out)
    }

    companion object {
        fun identity(): Mat4 {
            val r = Mat4()
            r.m[0] = 1f; r.m[5] = 1f; r.m[10] = 1f; r.m[15] = 1f
            return r
        }

        fun translation(v: Vec3): Mat4 {
            val r = identity()
            r.m[12] = v.x; r.m[13] = v.y; r.m[14] = v.z
            return r
        }

        fun scaling(v: Vec3): Mat4 {
            val r = Mat4()
            r.m[0] = v.x; r.m[5] = v.y; r.m[10] = v.z; r.m[15] = 1f
            return r
        }

        /** Rotation matrix for a unit quaternion, v' = R v with the core's [Quat] convention. */
        fun rotation(q: Quat): Mat4 {
            val x = q.x; val y = q.y; val z = q.z; val w = q.w
            val r = identity()
            // Row-major R stored column-major: m[col*4+row] = R[row][col].
            r.m[0] = 1f - 2f * (y * y + z * z); r.m[4] = 2f * (x * y - z * w);     r.m[8] = 2f * (x * z + y * w)
            r.m[1] = 2f * (x * y + z * w);     r.m[5] = 1f - 2f * (x * x + z * z); r.m[9] = 2f * (y * z - x * w)
            r.m[2] = 2f * (x * z - y * w);     r.m[6] = 2f * (y * z + x * w);     r.m[10] = 1f - 2f * (x * x + y * y)
            return r
        }

        /** Model matrix placing unit-space geometry: translate ∘ rotate ∘ scale. */
        fun model(pos: Vec3, rot: Quat, scale: Vec3): Mat4 {
            val out = FloatArray(16)
            writeModel(pos, rot, scale, out)
            return Mat4(out)
        }

        /**
         * Write `translate(pos) ∘ rotate(rot) ∘ scale(scale)` directly into [out]
         * (column-major `FloatArray(16)`) with zero heap allocations.
         */
        fun writeModel(pos: Vec3, rot: Quat, scale: Vec3, out: FloatArray) {
            writeModel(pos.x, pos.y, pos.z, rot, scale.x, scale.y, scale.z, out)
        }

        /**
         * Scalar overload of [writeModel] writing `translate(px, py, pz) ∘ rotate(rot) ∘ scale(sx, sy, sz)`
         * directly into [out] (`FloatArray(16)`) with zero heap allocations.
         */
        fun writeModel(
            px: Float, py: Float, pz: Float,
            rot: Quat,
            sx: Float, sy: Float, sz: Float,
            out: FloatArray,
        ) {
            val x = rot.x; val y = rot.y; val z = rot.z; val w = rot.w
            val xx = x * x; val yy = y * y; val zz = z * z
            val xy = x * y; val xz = x * z; val yz = y * z
            val xw = x * w; val yw = y * w; val zw = z * w
            out[0] = (1f - 2f * (yy + zz)) * sx
            out[1] = (2f * (xy + zw)) * sx
            out[2] = (2f * (xz - yw)) * sx
            out[3] = 0f
            out[4] = (2f * (xy - zw)) * sy
            out[5] = (1f - 2f * (xx + zz)) * sy
            out[6] = (2f * (yz + xw)) * sy
            out[7] = 0f
            out[8] = (2f * (xz + yw)) * sz
            out[9] = (2f * (yz - xw)) * sz
            out[10] = (1f - 2f * (xx + yy)) * sz
            out[11] = 0f
            out[12] = px
            out[13] = py
            out[14] = pz
            out[15] = 1f
        }

        /**
         * Multiply two column-major 4x4 matrices [a] * [b] directly into [out] (`FloatArray(16)`).
         * [out] must not alias [a] or [b].
         */
        fun writeMultiply(a: FloatArray, b: FloatArray, out: FloatArray) {
            for (col in 0 until 4) {
                val c4 = col * 4
                val b0 = b[c4]; val b1 = b[c4 + 1]; val b2 = b[c4 + 2]; val b3 = b[c4 + 3]
                out[c4]     = a[0] * b0 + a[4] * b1 + a[8]  * b2 + a[12] * b3
                out[c4 + 1] = a[1] * b0 + a[5] * b1 + a[9]  * b2 + a[13] * b3
                out[c4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
                out[c4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
            }
        }

        /** OpenGL perspective projection (right-handed, camera looks down -z in view space). */
        fun perspective(fovYRad: Float, aspect: Float, near: Float, far: Float): Mat4 {
            val f = 1f / tan(fovYRad / 2f)
            val r = Mat4()
            r.m[0] = f / aspect
            r.m[5] = f
            r.m[10] = (far + near) / (near - far)
            r.m[11] = -1f
            r.m[14] = 2f * far * near / (near - far)
            return r
        }

        /** View matrix looking from [eye] towards [center] with the given world up. */
        fun lookAt(eye: Vec3, center: Vec3, up: Vec3): Mat4 {
            val f = (center - eye).normalized()
            val rgt = f.cross(up).normalized()
            val u = rgt.cross(f)
            val r = identity()
            r.m[0] = rgt.x; r.m[4] = rgt.y; r.m[8] = rgt.z;  r.m[12] = -rgt.dot(eye)
            r.m[1] = u.x;   r.m[5] = u.y;   r.m[9] = u.z;   r.m[13] = -u.dot(eye)
            r.m[2] = -f.x;  r.m[6] = -f.y;  r.m[10] = -f.z; r.m[14] = f.dot(eye)
            return r
        }

        /**
         * The inverse-transpose of [model]'s upper 3x3, for transforming normals under
         * non-uniform scale. Falls back to the plain rotation part when the 3x3 is singular.
         */
        fun normalMatrix(model: Mat4): FloatArray {
            val out = FloatArray(9)
            writeNormalMatrix(model.m, out)
            return out
        }

        /**
         * In-place normal matrix writer: writes the inverse-transpose of [model]'s upper 3x3
         * directly into [out] (`FloatArray(9)`, column-major) with zero heap allocations.
         */
        fun writeNormalMatrix(model: Mat4, out: FloatArray) {
            writeNormalMatrix(model.m, out)
        }

        /**
         * In-place normal matrix writer operating directly on a column-major 4x4 [model] array
         * (`FloatArray(16)`) and writing into [out] (`FloatArray(9)`) with zero heap allocations.
         */
        fun writeNormalMatrix(model: FloatArray, out: FloatArray) {
            val m00 = model[0]; val m10 = model[1]; val m20 = model[2]
            val m01 = model[4]; val m11 = model[5]; val m21 = model[6]
            val m02 = model[8]; val m12 = model[9]; val m22 = model[10]
            val det = m00 * (m11 * m22 - m12 * m21) - m01 * (m10 * m22 - m12 * m20) + m02 * (m10 * m21 - m11 * m20)
            if (kotlin.math.abs(det) < 1e-12f) {
                out[0] = m00; out[1] = m10; out[2] = m20
                out[3] = m01; out[4] = m11; out[5] = m21
                out[6] = m02; out[7] = m12; out[8] = m22
                return
            }
            val inv = 1f / det
            out[0] = (m11 * m22 - m12 * m21) * inv
            out[1] = (m02 * m21 - m01 * m22) * inv
            out[2] = (m01 * m12 - m02 * m11) * inv
            out[3] = (m12 * m20 - m10 * m22) * inv
            out[4] = (m00 * m22 - m02 * m20) * inv
            out[5] = (m02 * m10 - m00 * m12) * inv
            out[6] = (m10 * m21 - m11 * m20) * inv
            out[7] = (m01 * m20 - m00 * m21) * inv
            out[8] = (m00 * m11 - m01 * m10) * inv
        }
    }
}

/**
 * Six-plane view frustum extracted from a column-major OpenGL `proj * view`
 * matrix using the Gribb-Hartmann method. Reusable across frames with zero
 * allocations.
 *
 * Each plane `(a, b, c, d)` is normalized so `a*x + b*y + c*z + d` is the
 * signed distance from the plane (positive inside the frustum).
 */
class ViewFrustum {
    /** Six normalized planes stored as `(a, b, c, d)` × 6: left, right, bottom, top, near, far. */
    val planes: FloatArray = FloatArray(24)

    fun extractFromViewProj(vp: Mat4) = extractFromViewProj(vp.m)

    fun extractFromViewProj(m: FloatArray) {
        // Row r of column-major matrix m is (m[r], m[4 + r], m[8 + r], m[12 + r]).
        val r0x = m[0]; val r0y = m[4]; val r0z = m[8];  val r0w = m[12]
        val r1x = m[1]; val r1y = m[5]; val r1z = m[9];  val r1w = m[13]
        val r2x = m[2]; val r2y = m[6]; val r2z = m[10]; val r2w = m[14]
        val r3x = m[3]; val r3y = m[7]; val r3z = m[11]; val r3w = m[15]

        setPlane(0, r3x + r0x, r3y + r0y, r3z + r0z, r3w + r0w) // Left
        setPlane(1, r3x - r0x, r3y - r0y, r3z - r0z, r3w - r0w) // Right
        setPlane(2, r3x + r1x, r3y + r1y, r3z + r1z, r3w + r1w) // Bottom
        setPlane(3, r3x - r1x, r3y - r1y, r3z - r1z, r3w - r1w) // Top
        setPlane(4, r3x + r2x, r3y + r2y, r3z + r2z, r3w + r2w) // Near
        setPlane(5, r3x - r2x, r3y - r2y, r3z - r2z, r3w - r2w) // Far
    }

    private fun setPlane(index: Int, a: Float, b: Float, c: Float, d: Float) {
        val len = sqrt(a * a + b * b + c * c)
        val inv = if (len > 1e-12f) 1f / len else 1f
        val base = index * 4
        planes[base] = a * inv
        planes[base + 1] = b * inv
        planes[base + 2] = c * inv
        planes[base + 3] = d * inv
    }

    /** True if the sphere centered at `(cx, cy, cz)` with [radius] is at least partially inside the frustum. */
    fun intersectsSphere(cx: Float, cy: Float, cz: Float, radius: Float): Boolean {
        val negR = -radius
        var i = 0
        while (i < 24) {
            val dist = planes[i] * cx + planes[i + 1] * cy + planes[i + 2] * cz + planes[i + 3]
            if (dist < negR) return false
            i += 4
        }
        return true
    }

    /** True if the axis-aligned bounding box `[minX..maxX, minY..maxY, minZ..maxZ]` intersects the frustum. */
    fun intersectsAabb(
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
    ): Boolean {
        var i = 0
        while (i < 24) {
            val a = planes[i]
            val b = planes[i + 1]
            val c = planes[i + 2]
            val d = planes[i + 3]
            val px = if (a >= 0f) maxX else minX
            val py = if (b >= 0f) maxY else minY
            val pz = if (c >= 0f) maxZ else minZ
            if (a * px + b * py + c * pz + d < 0f) return false
            i += 4
        }
        return true
    }
}

/**
 * An orbit camera over the region: drag orbits, the wheel zooms, WASD moves
 * the target across the ground. Angles in radians; [yaw] = 0 puts the camera
 * south of the target looking north, SL's +y.
 */
class OrbitCamera {
    var target: Vec3 = Vec3(128f, 128f, 25f)
    var yaw: Float = 0f
    var pitch: Float = 0.45f
    var distance: Float = 35f
    var minDistanceLimit: Float?
        get() = rlvaMinDistance
        set(value) { rlvaMinDistance = value }

    var maxDistanceLimit: Float?
        get() = rlvaMaxDistance
        set(value) { rlvaMaxDistance = value }

    fun effectiveMaxDistance(
        defaultMax: Float = if (disableCameraConstraints) UNLOCKED_MAX_DISTANCE else DEFAULT_MAX_DISTANCE,
    ): Float =
        rlvaMaxDistance?.coerceIn(0f, defaultMax) ?: defaultMax

    fun effectiveMinDistance(
        defaultMin: Float = if (disableCameraConstraints) UNLOCKED_MIN_DISTANCE else DEFAULT_MIN_DISTANCE,
        defaultMax: Float = if (disableCameraConstraints) UNLOCKED_MAX_DISTANCE else DEFAULT_MAX_DISTANCE,
    ): Float {
        val hi = effectiveMaxDistance(defaultMax)
        val lo = rlvaMinDistance?.coerceIn(0f, defaultMax) ?: defaultMin
        return min(lo, hi)
    }

    fun clampDistance() {
        distance = effectiveDistance(distance)
    }

    fun applyDistanceLimits(minMeters: Float?, maxMeters: Float?) {
        rlvaMinDistance = minMeters
        rlvaMaxDistance = maxMeters
        clampDistance()
    }

    /**
     * True while in first-person Mouselook mode: [eye] sits directly at
     * [target] (the avatar head) and [viewMatrix] looks forward along
     * `(yaw, pitch)` with pitch clamped to `[-1.42, 1.42]` via
     * [pcCameraClampPitch].
     */
    var mouselook: Boolean = false

    /**
     * When true, expands orbit distance, pitch, and target limits and bypasses
     * simulator [constraintPlane]. Active RLVa distance limits ([rlvaMinDistance] /
     * [rlvaMaxDistance]) are ALWAYS enforced regardless of this flag.
     */
    var disableCameraConstraints: Boolean = false

    /** Optional active RLVa `@camdistmin` / `@camdistmax` bounds (always enforced). */
    var rlvaMinDistance: Float? = null
    var rlvaMaxDistance: Float? = null

    /**
     * Optional simulator camera collide plane `(nx, ny, nz, d)` where valid eye
     * positions satisfy `nx*x + ny*y + nz*z + d >= 0`. Enforced unless
     * [disableCameraConstraints] is true.
     */
    var constraintPlane: FloatArray? = null

    fun effectiveDistance(requested: Float): Float {
        val base = if (disableCameraConstraints) {
            requested.coerceIn(UNLOCKED_MIN_DISTANCE, UNLOCKED_MAX_DISTANCE)
        } else {
            requested.coerceIn(DEFAULT_MIN_DISTANCE, DEFAULT_MAX_DISTANCE)
        }
        val minLim = rlvaMinDistance
        val maxLim = rlvaMaxDistance
        if (minLim == null && maxLim == null) return base
        val hi = maxLim?.coerceAtLeast(0f) ?: Float.POSITIVE_INFINITY
        val lo = (minLim?.coerceAtLeast(0f) ?: 0f).coerceAtMost(hi)
        return base.coerceIn(lo, hi)
    }

    fun effectivePitch(requested: Float): Float = when {
        mouselook -> pcCameraClampPitch(PcCameraMode.MOUSELOOK, requested)
        disableCameraConstraints -> requested.coerceIn(UNLOCKED_MIN_PITCH, UNLOCKED_MAX_PITCH)
        else -> requested.coerceIn(DEFAULT_MIN_PITCH, DEFAULT_MAX_PITCH)
    }

    fun clampTarget(v: Vec3): Vec3 = if (disableCameraConstraints) {
        Vec3(
            v.x.coerceIn(UNLOCKED_MIN_XY, UNLOCKED_MAX_XY),
            v.y.coerceIn(UNLOCKED_MIN_XY, UNLOCKED_MAX_XY),
            v.z.coerceIn(UNLOCKED_MIN_Z, UNLOCKED_MAX_Z),
        )
    } else {
        Vec3(
            v.x.coerceIn(DEFAULT_MIN_XY, DEFAULT_MAX_XY),
            v.y.coerceIn(DEFAULT_MIN_XY, DEFAULT_MAX_XY),
            v.z.coerceIn(DEFAULT_MIN_Z, DEFAULT_MAX_Z),
        )
    }

    fun applyConstraintPlane(eyePos: Vec3): Vec3 {
        if (disableCameraConstraints) return eyePos
        val p = constraintPlane ?: return eyePos
        if (p.size < 4) return eyePos
        val nx = p[0]; val ny = p[1]; val nz = p[2]; val d = p[3]
        val n2 = nx * nx + ny * ny + nz * nz
        if (n2 < 1e-8f) return eyePos
        val signedDist = nx * eyePos.x + ny * eyePos.y + nz * eyePos.z + d
        if (signedDist >= 0f) return eyePos
        val push = -signedDist / n2
        return Vec3(eyePos.x + nx * push, eyePos.y + ny * push, eyePos.z + nz * push)
    }

    fun eye(): Vec3 {
        if (mouselook) return target
        val d = effectiveDistance(distance)
        val cp = cos(pitch)
        val raw = Vec3(
            target.x + d * cp * sin(yaw),
            target.y - d * cp * cos(yaw),
            target.z + d * sin(pitch),
        )
        return applyConstraintPlane(raw)
    }

    /** Unit look direction in Mouselook mode (yaw = 0 looks +Y north, pitch < 0 looks up, pitch > 0 looks down). */
    fun mouselookForward(): Vec3 {
        val cp = cos(pitch)
        return Vec3(
            -sin(yaw) * cp,
            cos(yaw) * cp,
            -sin(pitch),
        )
    }

    /** World focus point (in Mouselook, 1 m ahead of the eye; otherwise [target]). */
    fun focusPoint(): Vec3 = if (mouselook) target + mouselookForward() else target

    fun viewMatrix(): Mat4 =
        if (mouselook) Mat4.lookAt(target, target + mouselookForward(), Vec3(0f, 0f, 1f))
        else Mat4.lookAt(eye(), target, Vec3(0f, 0f, 1f))

    /** Ground-plane forward (from camera towards target), normalised. */
    fun forward2d(): Vec3 = Vec3(-sin(yaw), cos(yaw), 0f)

    /** Ground-plane right of the view direction. */
    fun right2d(): Vec3 = Vec3(cos(yaw), sin(yaw), 0f)

    fun orbit(dYaw: Float, dPitch: Float) {
        yaw += dYaw
        pitch = effectivePitch(pitch + dPitch)
    }

    /** Orbit with mode-aware pitch clamping from [PcCameraRigCoupling]. */
    fun orbit(dYaw: Float, dPitch: Float, mode: PcCameraMode) {
        yaw = pcCameraWrapAngle(yaw + dYaw)
        pitch = if (disableCameraConstraints && mode != PcCameraMode.MOUSELOOK) {
            (pitch + dPitch).coerceIn(UNLOCKED_MIN_PITCH, UNLOCKED_MAX_PITCH)
        } else {
            pcCameraClampPitch(mode, pitch + dPitch)
        }
    }

    fun zoomBy(factor: Float) {
        distance = effectiveDistance(distance * factor)
    }

    /**
     * Point the orbit camera so its eye sits at [eye] looking at [target]
     * (U-61 live-camera drive): distance / pitch / yaw are derived from
     * the eye–target vector, the inverse of [eye]. Respects both
     * [disableCameraConstraints] and active RLVa distance bounds.
     */
    fun lookFrom(eye: Vec3, target: Vec3) {
        val offset = eye - target
        val d = offset.length()
        if (d < 1e-6f) return
        this.target = target
        distance = effectiveDistance(d)
        pitch = effectivePitch(asin((offset.z / d).coerceIn(-1f, 1f)))
        yaw = atan2(offset.x, -offset.y)
    }

    /** Move the target; amounts in metres along view-forward, view-right and world-up. */
    fun move(forward: Float, right: Float, up: Float) {
        val f = forward2d(); val r = right2d()
        target = clampTarget(
            Vec3(
                target.x + f.x * forward + r.x * right,
                target.y + f.y * forward + r.y * right,
                target.z + up,
            ),
        )
    }

    companion object {
        const val DEFAULT_MIN_DISTANCE: Float = 1.5f
        const val DEFAULT_MAX_DISTANCE: Float = 500f
        const val DEFAULT_MIN_PITCH: Float = 0.02f
        const val DEFAULT_MAX_PITCH: Float = 1.52f
        const val DEFAULT_MIN_XY: Float = -80f
        const val DEFAULT_MAX_XY: Float = 336f
        const val DEFAULT_MIN_Z: Float = 0f
        const val DEFAULT_MAX_Z: Float = 400f

        const val UNLOCKED_MIN_DISTANCE: Float = 0.25f
        const val UNLOCKED_MAX_DISTANCE: Float = 4096f
        const val UNLOCKED_MIN_PITCH: Float = -1.55f
        const val UNLOCKED_MAX_PITCH: Float = 1.55f
        const val UNLOCKED_MIN_XY: Float = -2048f
        const val UNLOCKED_MAX_XY: Float = 2304f
        const val UNLOCKED_MIN_Z: Float = -512f
        const val UNLOCKED_MAX_Z: Float = 4096f
    }
}

/** CPU geometry for the terrain surface, built from the core's 256x256 heightfield. */
object TerrainMeshBuilder {
    class Mesh(
        val positions: FloatArray,
        val normals: FloatArray,
        /** Terrain composition value 0..3 per vertex (0 when unknown). */
        val comps: FloatArray,
        val indices: IntArray,
    ) {
        val vertexCount: Int get() = positions.size / 3
    }

    /**
     * Build a grid mesh sampling [heights] (row-major, [size] x [size], one sample
     * per metre) every [stride] samples. Normals come from central differences of
     * the full-resolution field. [composition], when given, is the same layout as
     * [heights] with values 0..3.
     */
    fun build(heights: FloatArray, size: Int, stride: Int, composition: FloatArray?): Mesh {
        val coords = ArrayList<Int>()
        var c = 0
        while (c < size) { coords += c; c += stride }
        if (coords.last() != size - 1) coords += size - 1
        val n = coords.size
        val positions = FloatArray(n * n * 3)
        val normals = FloatArray(n * n * 3)
        val comps = FloatArray(n * n)
        fun h(x: Int, y: Int): Float = heights[y.coerceIn(0, size - 1) * size + x.coerceIn(0, size - 1)]
        var v = 0
        for (j in 0 until n) {
            val y = coords[j]
            for (i in 0 until n) {
                val x = coords[i]
                positions[v * 3] = x.toFloat()
                positions[v * 3 + 1] = y.toFloat()
                positions[v * 3 + 2] = h(x, y)
                // Samples are one metre apart, so the gradient is in metres per metre.
                val dhdx = (h(x + 1, y) - h(x - 1, y)) / 2f
                val dhdy = (h(x, y + 1) - h(x, y - 1)) / 2f
                val inv = 1f / sqrt(dhdx * dhdx + dhdy * dhdy + 1f)
                normals[v * 3] = -dhdx * inv
                normals[v * 3 + 1] = -dhdy * inv
                normals[v * 3 + 2] = inv
                comps[v] = composition?.get(y * size + x) ?: 0f
                v++
            }
        }
        val indices = IntArray((n - 1) * (n - 1) * 6)
        var k = 0
        for (j in 0 until n - 1) for (i in 0 until n - 1) {
            val a = j * n + i; val b = a + 1; val d = a + n; val e = d + 1
            indices[k++] = a; indices[k++] = b; indices[k++] = d
            indices[k++] = b; indices[k++] = e; indices[k++] = d
        }
        return Mesh(positions, normals, comps, indices)
    }
}

/** Smallest enclosing numbers used by the renderer's object cap. */
fun distanceSq(a: Vec3, b: Vec3): Float {
    val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
    return dx * dx + dy * dy + dz * dz
}

/** Clamp helper kept here so the renderer and the selftest share it. */
fun clampF(v: Float, lo: Float, hi: Float): Float = max(lo, min(hi, v))
