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
        fun model(pos: Vec3, rot: Quat, scale: Vec3): Mat4 =
            translation(pos) * rotation(rot) * scaling(scale)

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
            val a = model.m
            val m00 = a[0]; val m10 = a[1]; val m20 = a[2]
            val m01 = a[4]; val m11 = a[5]; val m21 = a[6]
            val m02 = a[8]; val m12 = a[9]; val m22 = a[10]
            val det = m00 * (m11 * m22 - m12 * m21) - m01 * (m10 * m22 - m12 * m20) + m02 * (m10 * m21 - m11 * m20)
            if (kotlin.math.abs(det) < 1e-12f) {
                return floatArrayOf(m00, m10, m20, m01, m11, m21, m02, m12, m22)
            }
            val inv = 1f / det
            // Inverse of the 3x3 (row-major entries), then transposed on store.
            val i00 = (m11 * m22 - m12 * m21) * inv; val i01 = (m02 * m21 - m01 * m22) * inv; val i02 = (m01 * m12 - m02 * m11) * inv
            val i10 = (m12 * m20 - m10 * m22) * inv; val i11 = (m00 * m22 - m02 * m20) * inv; val i12 = (m02 * m10 - m00 * m12) * inv
            val i20 = (m10 * m21 - m11 * m20) * inv; val i21 = (m01 * m20 - m00 * m21) * inv; val i22 = (m00 * m11 - m01 * m10) * inv
            // Column-major 3x3 of the transpose of the inverse.
            return floatArrayOf(i00, i01, i02, i10, i11, i12, i20, i21, i22)
        }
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
    var minDistanceLimit: Float? = null
    var maxDistanceLimit: Float? = null

    fun effectiveMaxDistance(defaultMax: Float = 500f): Float =
        maxDistanceLimit?.coerceIn(0f, defaultMax) ?: defaultMax

    fun effectiveMinDistance(defaultMin: Float = 1.5f, defaultMax: Float = 500f): Float {
        val hi = effectiveMaxDistance(defaultMax)
        val lo = minDistanceLimit?.coerceIn(0f, defaultMax) ?: defaultMin
        return min(lo, hi)
    }

    fun clampDistance(defaultMin: Float = 1.5f, defaultMax: Float = 500f) {
        distance = distance.coerceIn(effectiveMinDistance(defaultMin, defaultMax), effectiveMaxDistance(defaultMax))
    }

    fun applyDistanceLimits(minMeters: Float?, maxMeters: Float?) {
        minDistanceLimit = minMeters
        maxDistanceLimit = maxMeters
        clampDistance()
    }

    fun eye(): Vec3 {
        val cp = cos(pitch)
        return Vec3(
            target.x + distance * cp * sin(yaw),
            target.y - distance * cp * cos(yaw),
            target.z + distance * sin(pitch),
        )
    }

    fun viewMatrix(): Mat4 = Mat4.lookAt(eye(), target, Vec3(0f, 0f, 1f))

    /** Ground-plane forward (from camera towards target), normalised. */
    fun forward2d(): Vec3 = Vec3(-sin(yaw), cos(yaw), 0f)

    /** Ground-plane right of the view direction. */
    fun right2d(): Vec3 = Vec3(cos(yaw), sin(yaw), 0f)

    fun orbit(dYaw: Float, dPitch: Float) {
        yaw += dYaw
        pitch = (pitch + dPitch).coerceIn(0.02f, 1.52f)
    }

    fun zoomBy(factor: Float) {
        distance = (distance * factor).coerceIn(effectiveMinDistance(), effectiveMaxDistance())
    }

    /**
     * Point the orbit camera so its eye sits at [eye] looking at [target]
     * (U-61 live-camera drive): distance / pitch / yaw are derived from
     * the eye–target vector, the inverse of [eye]. The pitch and distance
     * clamps are the same ones [orbit] / [zoomBy] enforce ([0.02, 1.52]
     * rad, [1.5, 500] m or active RLVa bounds), so a preset whose eye sits
     * level with its focus (pitch 0, e.g. Front View) lands at the 0.02
     * floor instead of a degenerate flat view; a zero-length vector leaves
     * the camera alone. Pure — the selftest checks the eye()/target
     * round-trip directly.
     */
    fun lookFrom(eye: Vec3, target: Vec3) {
        val offset = eye - target
        val d = offset.length()
        if (d < 1e-6f) return
        this.target = target
        distance = d.coerceIn(effectiveMinDistance(), effectiveMaxDistance())
        pitch = asin((offset.z / d).coerceIn(-1f, 1f)).coerceIn(0.02f, 1.52f)
        yaw = atan2(offset.x, -offset.y)
    }

    /** Move the target; amounts in metres along view-forward, view-right and world-up. */
    fun move(forward: Float, right: Float, up: Float) {
        val f = forward2d(); val r = right2d()
        target = Vec3(
            (target.x + f.x * forward + r.x * right).coerceIn(-80f, 336f),
            (target.y + f.y * forward + r.y * right).coerceIn(-80f, 336f),
            (target.z + up).coerceIn(0f, 400f),
        )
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
