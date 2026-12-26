package app.linkpoint.pc

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.SkyState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Reflections cubemap source — Windows bridge port (mirror cycle 93,
 * Android tree 993924d9, design §6 W-3).
 *
 * Port of Linkpoint-Android `core/env/DynamicCubemap.kt` (blob
 * 8cf2fe1c, 12,818 B): renders the resolved sky into a cubemap, so the
 * reflections and the background follow the day cycle together. Pure
 * Kotlin, no GL imports — the app side ([PcReflectionsManager]) uploads
 * the packed faces and owns the GL texture id.
 *
 * FORMAT — R11F_G11F_B10F, the format cmgen writes and Filament's
 * IndirectLight expects for reflections. One 32-bit word per texel: R in
 * bits 0..10 (11 bits), G in 11..21 (11 bits), B in 22..31 (10 bits); each
 * channel is an unsigned float with a 5-bit exponent (bias 15) and a 6-bit
 * (R/G) or 5-bit (B) mantissa, no sign bit, no subnormals — values below
 * the smallest normal flush to zero, values above the largest finite clamp
 * to it.
 *
 * FACE MAPPING — the OpenGL cubemap convention (the same one cmgen's
 * output is built for): face order +X -X +Y -Y +Z -Z, and for texel (u, v)
 * with sc = 2u-1, tc = 2v-1 the direction is +X (1, -tc, -sc),
 * -X (-1, -tc, sc), +Y (sc, 1, tc), -Y (sc, -1, -tc), +Z (sc, -tc, 1),
 * -Z (-sc, -tc, -1). Texel row 0 is the t = 0 row. Which row a device
 * shows at the top of a face is the V-flip question the trunk left
 * device-pending — the mapping is pinned in the tests exactly as written
 * here, so a device check that finds it flipped changes one sign, not
 * the structure.
 *
 * MIP CHAIN — level 0 is rendered from the sky function; each higher level
 * is the 2x2 box average of its parent in linear float space, then packed.
 * This is a box-filtered approximation of cmgen's roughness convolution,
 * not a GGX prefilter: the chain gets smoother with roughness the way a
 * reflections map must, but the per-level blur is not the GGX lobe a cmgen
 * run would produce. A cmgen-quality convolution is a later refinement;
 * the structure — one texture, levels as roughness — is the load-bearing
 * part, and it is what the first lit material needs.
 *
 * COST — 6 faces x 64 x 64 texels at level 0 (~25k sky evaluations, each
 * two pow calls) plus ~8k for the mip chain; the manager rebuilds only
 * when the fingerprint moves, at most once per second, so this is
 * negligible next to a frame.
 *
 * Bridge translation (see mirror93-windows-spec.md §2):
 * - D93-2 SKY FUNCTION: the trunk calls `DynamicSH.skyRadiance` and then
 *   linearises (`srgbToLinear`) — the trunk sky function returns sRGB
 *   values. The bridge has NO DynamicSH (base-seed is pre-E-6) and its own
 *   CPU sky function, `Env.atmosphereColor(sky, state, dir)`, is ALREADY
 *   pre-tonemap radiance in the same domain the lit program tone-maps
 *   (`toneMapSky` on both paths). So the bridge stores the radiance
 *   directly with NO `srgbToLinear` step. The radiance function is a
 *   parameter (`radiance`, defaulting to `Env.atmosphereColor`) so tests can
 *   pin generation against a controlled function.
 * - The trunk's `DynamicSH` fingerprint, `iblIntensity` and
 *   `reflectionProbeAmbiance` do not exist in the bridge — the manager's
 *   fingerprint is over the sky + state fields instead (D93-3).
 *
 * WinUI 3 position: the native shell generates from the same sky function
 * through the Filament `ReflectionsManager` (C93-2, spec-only); this file
 * is its parity reference. UNVERIFIED-ON-WINDOWS until Joe runs it.
 */
object PcDynamicCubemap {
    /** Faces in Filament Texture.CubemapFace / KTX1 order: +X -X +Y -Y +Z -Z. */
    const val FACE_COUNT = 6
    const val FACE_POS_X = 0
    const val FACE_NEG_X = 1
    const val FACE_POS_Y = 2
    const val FACE_NEG_Y = 3
    const val FACE_POS_Z = 4
    const val FACE_NEG_Z = 5

    /** Level-0 edge length in texels (64x64 per face, 7 levels down to 1x1). */
    const val BASE_SIZE = 64

    /**
     * One generated cubemap: linear float RGB per texel per level (packed on demand into
     * R11F_G11F_B10F by [faceBuffer]). Levels are [levels] deep, level 0 is [size]x[size].
     */
    class Cubemap(val size: Int, val levels: Int, private val data: Array<Array<FloatArray>>) {
        /** Edge length of [level] in texels. */
        fun levelSize(level: Int): Int = size shr level

        /** Bytes of one face at [level] (4 bytes per texel). */
        fun faceBytes(level: Int): Int {
            val s = levelSize(level)
            return s * s * 4
        }

        /** Total bytes of all faces at all levels. */
        fun totalBytes(): Int {
            var total = 0
            for (level in 0 until levels) total += FACE_COUNT * faceBytes(level)
            return total
        }

        /**
         * The packed R11F_G11F_B10F bytes of one face at one level, as a fresh direct
         * buffer in native byte order (the GL upload shape: one glTexImage2D per face).
         * A fresh buffer per call — the caller owns it.
         */
        fun faceBuffer(level: Int, face: Int): ByteBuffer {
            val s = levelSize(level)
            val src = data[level][face]
            val buf = ByteBuffer.allocateDirect(s * s * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until s * s) buf.putInt(packPixel(src[i * 3], src[i * 3 + 1], src[i * 3 + 2]))
            buf.flip()
            return buf
        }

        /**
         * Byte offsets of the 6 faces within [levelBuffer].
         */
        fun faceOffsets(level: Int): IntArray {
            val stride = faceBytes(level)
            return IntArray(FACE_COUNT) { it * stride }
        }

        /**
         * All 6 faces at [level] packed contiguously (+X -X +Y -Y +Z -Z) in a fresh direct
         * buffer in native byte order, matching [faceOffsets].
         */
        fun levelBuffer(level: Int): ByteBuffer {
            val s = levelSize(level)
            val texels = s * s
            val buf = ByteBuffer.allocateDirect(FACE_COUNT * texels * 4).order(ByteOrder.nativeOrder())
            for (face in 0 until FACE_COUNT) {
                val src = data[level][face]
                for (i in 0 until texels) buf.putInt(packPixel(src[i * 3], src[i * 3 + 1], src[i * 3 + 2]))
            }
            buf.flip()
            return buf
        }

        /** The packed word of one texel (for tests; the packed form is the stored form). */
        fun packedTexel(level: Int, face: Int, x: Int, y: Int): Int {
            val src = data[level][face]
            val i = (y * levelSize(level) + x) * 3
            return packPixel(src[i], src[i + 1], src[i + 2])
        }

        /** One texel unpacked back to linear float RGB (for tests). */
        fun unpackTexel(level: Int, face: Int, x: Int, y: Int): FloatArray =
            unpackPixel(packedTexel(level, face, x, y))

        /** The sky direction a texel looks in (for tests and for the sun-glow pin). */
        fun texelDirection(face: Int, x: Int, y: Int): DoubleArray {
            val s = levelSize(0)
            return faceDirection(face, (x + 0.5) / s, (y + 0.5) / s)
        }
    }

    /**
     * Reusable off-heap staging buffer holding all 6 level-0 faces packed
     * contiguously as R11F_G11F_B10F 32-bit native-order words (+X -X +Y -Y +Z -Z).
     *
     * Face [face] occupies bytes `[face * faceBytes, (face + 1) * faceBytes)`
     * inside [buffer]. [faceView] returns a pre-sliced direct view over [buffer]
     * with position=0 and limit=[faceBytes], avoiding per-upload allocations.
     */
    class Level0CubemapBuffer(val size: Int = BASE_SIZE) {
        init {
            require(size >= 1 && size and (size - 1) == 0) {
                "cubemap size must be a power of two >= 1, got $size"
            }
        }

        /** Bytes of one level-0 face (4 bytes per R11F_G11F_B10F texel). */
        val faceBytes: Int = size * size * 4

        /** Total bytes of all 6 level-0 faces. */
        val totalBytes: Int = FACE_COUNT * faceBytes

        /** Single contiguous off-heap direct buffer in native byte order. */
        val buffer: ByteBuffer = ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder())

        /** Pre-sliced per-face direct views over [buffer] — zero allocations per upload. */
        private val faceSlices: Array<ByteBuffer> = Array(FACE_COUNT) { face ->
            buffer.position(face * faceBytes)
            buffer.limit((face + 1) * faceBytes)
            buffer.slice().order(ByteOrder.nativeOrder())
        }.also {
            buffer.clear()
        }

        /**
         * Returns a reusable direct ByteBuffer view of [face] positioned at 0
         * with limit [faceBytes], ready for `GL11.glTexImage2D`.
         */
        fun faceView(face: Int): ByteBuffer {
            val slice = faceSlices[face]
            slice.position(0)
            slice.limit(faceBytes)
            return slice
        }
    }

    /**
     * Writes the normalized sky direction for texel (u, v) on [face] (OpenGL
     * cubemap convention) into [out] (length >= 3) without allocating any
     * `DoubleArray`.
     */
    fun faceDirectionInto(face: Int, u: Double, v: Double, out: DoubleArray): DoubleArray {
        val sc = 2.0 * u - 1.0
        val tc = 2.0 * v - 1.0
        val dx: Double
        val dy: Double
        val dz: Double
        when (face) {
            FACE_POS_X -> { dx = 1.0; dy = -tc; dz = -sc }
            FACE_NEG_X -> { dx = -1.0; dy = -tc; dz = sc }
            FACE_POS_Y -> { dx = sc; dy = 1.0; dz = tc }
            FACE_NEG_Y -> { dx = sc; dy = -1.0; dz = -tc }
            FACE_POS_Z -> { dx = sc; dy = -tc; dz = 1.0 }
            else -> { dx = -sc; dy = -tc; dz = -1.0 } // FACE_NEG_Z
        }
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        out[0] = dx / len
        out[1] = dy / len
        out[2] = dz / len
        return out
    }

    /** Sky direction for texel (u, v) on [face], OpenGL cubemap convention (see header). */
    fun faceDirection(face: Int, u: Double, v: Double): DoubleArray =
        faceDirectionInto(face, u, v, DoubleArray(3))

    /**
     * Evaluates only level-0 (6 faces x [Level0CubemapBuffer.size] x [Level0CubemapBuffer.size])
     * of the resolved sky into [target], packing each texel directly as a native-order
     * R11F_G11F_B10F 32-bit word. Reuses [dirScratch] (length >= 3) so zero `DoubleArray`
     * objects are allocated inside [faceDirectionInto], and skips CPU mip-chain box
     * filtering (the GPU generates mipmaps via `GL30.glGenerateMipmap`).
     */
    fun generateLevel0Packed(
        sky: Sky,
        state: SkyState,
        target: Level0CubemapBuffer,
        dirScratch: DoubleArray = DoubleArray(3),
        radiance: (DoubleArray) -> DoubleArray = { dir -> Env.atmosphereColor(sky, state, dir) },
    ): Level0CubemapBuffer {
        val size = target.size
        val buf = target.buffer
        buf.clear()
        for (face in 0 until FACE_COUNT) {
            for (y in 0 until size) {
                val v = (y + 0.5) / size
                for (x in 0 until size) {
                    val u = (x + 0.5) / size
                    faceDirectionInto(face, u, v, dirScratch)
                    val r = radiance(dirScratch)
                    buf.putInt(packPixel(r[0].toFloat(), r[1].toFloat(), r[2].toFloat()))
                }
            }
        }
        buf.flip()
        return target
    }

    /**
     * Renders the resolved sky into a cubemap. [size] is the level-0 edge (power of two,
     * 64 by default); [levels] follows as log2(size) + 1. [radiance] is the sky function:
     * linear pre-tonemap RGB for a world-space direction — the bridge default is
     * [Env.atmosphereColor], the same function the lit program tone-maps (D93-2).
     * Never throws for a usable sky/state (the sky function never throws; a
     * non-power-of-two size is rejected).
     */
    /** Mip levels for a cubemap of edge [size] (`log2(size) + 1`; 7 for the 64px default) — the probe-mip max level is `levelsFor() - 1` (design §6, PBR glint). */
    fun levelsFor(size: Int = BASE_SIZE): Int {
        require(size >= 1 && size and (size - 1) == 0) { "cubemap size must be a power of two >= 1, got $size" }
        return 31 - Integer.numberOfLeadingZeros(size) + 1
    }

    fun generate(
        sky: Sky,
        state: SkyState,
        size: Int = BASE_SIZE,
        radiance: (DoubleArray) -> DoubleArray = { dir -> Env.atmosphereColor(sky, state, dir) },
    ): Cubemap {
        require(size >= 1 && size and (size - 1) == 0) { "cubemap size must be a power of two >= 1, got $size" }
        val levels = levelsFor(size)
        val data = Array(levels) { level ->
            val s = size shr level
            Array(FACE_COUNT) { FloatArray(s * s * 3) }
        }
        // Level 0: the sky function (already linear pre-tonemap radiance — D93-2).
        val dirScratch = DoubleArray(3)
        for (face in 0 until FACE_COUNT) {
            val dst = data[0][face]
            for (y in 0 until size) {
                val v = (y + 0.5) / size
                for (x in 0 until size) {
                    faceDirectionInto(face, (x + 0.5) / size, v, dirScratch)
                    val r = radiance(dirScratch)
                    val i = (y * size + x) * 3
                    dst[i] = r[0].toFloat()
                    dst[i + 1] = r[1].toFloat()
                    dst[i + 2] = r[2].toFloat()
                }
            }
        }
        // Mip chain: 2x2 box average of the parent, in linear space.
        for (level in 1 until levels) {
            val parentSize = size shr (level - 1)
            val s = size shr level
            for (face in 0 until FACE_COUNT) {
                val parent = data[level - 1][face]
                val dst = data[level][face]
                for (y in 0 until s) {
                    for (x in 0 until s) {
                        val di = (y * s + x) * 3
                        for (c in 0 until 3) {
                            val a = parent[((2 * y) * parentSize + 2 * x) * 3 + c]
                            val b = parent[((2 * y) * parentSize + 2 * x + 1) * 3 + c]
                            val cc = parent[((2 * y + 1) * parentSize + 2 * x) * 3 + c]
                            val d = parent[((2 * y + 1) * parentSize + 2 * x + 1) * 3 + c]
                            dst[di + c] = (a + b + cc + d) * 0.25f
                        }
                    }
                }
            }
        }
        return Cubemap(size, levels, data)
    }

    // ---- R11F_G11F_B10F packing (exposed for the tests) -------------------------------------

    /**
     * Packs one linear channel into its R11F/G11F/B10F field: 5-bit exponent (bias 15)
     * in the high bits, [mantissaBits] mantissa bits below it. Zero, negative and NaN
     * pack to zero; infinities and over-range values clamp to the largest finite field.
     */
    fun packChannel(value: Float, mantissaBits: Int): Int {
        if (!(value > 0f)) return 0
        if (value.isInfinite()) return maxField(mantissaBits)
        val bits = value.toRawBits()
        var exp = ((bits ushr 23) and 0xFF) - 127
        val mantissa = bits and 0x7FFFFF
        val shift = 23 - mantissaBits
        var m = (mantissa + (1 shl (shift - 1))) shr shift
        if (m == (1 shl mantissaBits)) {
            m = 0
            exp++
        }
        val expField = exp + 15
        if (expField <= 0) return 0
        if (expField >= 31) return maxField(mantissaBits)
        return (expField shl mantissaBits) or m
    }

    /** Largest finite field for [mantissaBits] mantissa bits (exponent 30, mantissa all 1s). */
    fun maxField(mantissaBits: Int): Int = (30 shl mantissaBits) or ((1 shl mantissaBits) - 1)

    /** Packs linear RGB into one R11F_G11F_B10F word: R low, G middle, B high. */
    fun packPixel(r: Float, g: Float, b: Float): Int {
        val rf = packChannel(r, 6)
        val gf = packChannel(g, 6)
        val bf = packChannel(b, 5)
        return rf or (gf shl 11) or (bf shl 22)
    }

    /** Unpacks one channel field back to a linear float (test support). */
    fun unpackChannel(field: Int, mantissaBits: Int): Float {
        val expField = field ushr mantissaBits
        if (expField == 0) return 0f
        val m = field and ((1 shl mantissaBits) - 1)
        val mantissa = 1.0 + m.toDouble() / (1 shl mantissaBits)
        return (mantissa * 2.0.pow(expField - 15)).toFloat()
    }

    /** Unpacks one R11F_G11F_B10F word back to linear float RGB (test support). */
    fun unpackPixel(packed: Int): FloatArray {
        val r = unpackChannel(packed and 0x7FF, 6)
        val g = unpackChannel((packed ushr 11) and 0x7FF, 6)
        val b = unpackChannel((packed ushr 22) and 0x3FF, 5)
        return floatArrayOf(r, g, b)
    }
}
