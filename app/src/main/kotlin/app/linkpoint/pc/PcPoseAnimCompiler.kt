package app.linkpoint.pc

import app.linkpoint.core.scene.AvatarSkeleton
import app.linkpoint.core.scene.JointOverride
import app.linkpoint.core.scene.KeyframeMotion
import app.linkpoint.core.scene.Quat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Standard Second Life hand pose indices (`LLHandMotion` values carried in `.anim` v1.0 header).
 */
enum class PcHandPosePreset(val index: Int, val label: String) {
    SPREAD(0, "Spread"),
    RELAXED(1, "Relaxed"),
    POINT_BOTH(2, "Point Both"),
    FIST(3, "Fist"),
    RELAXED_LEFT(4, "Relaxed Left"),
    POINT_LEFT(5, "Point Left"),
    FIST_LEFT(6, "Fist Left"),
    RELAXED_RIGHT(7, "Relaxed Right"),
    POINT_RIGHT(8, "Point Right"),
    FIST_RIGHT(9, "Fist Right"),
    SALUTE_RIGHT(10, "Salute Right"),
    TYPING(11, "Typing"),
    PEACE_RIGHT(12, "Peace Right"),
}

/**
 * Configuration for compiling a static Poser pose into a Second Life `.anim` v1.0 asset.
 */
data class PcPoseAnimExportOptions(
    val name: String = "Custom Pose",
    val priority: Int = 4,
    val loop: Boolean = true,
    val easeInSeconds: Float = 0.5f,
    val easeOutSeconds: Float = 0.5f,
    val handPose: PcHandPosePreset = PcHandPosePreset.RELAXED,
    val playInWorldAfterUpload: Boolean = false,
    val durationSeconds: Float = 1.0f,
) {
    fun validate(): List<String> {
        val errors = ArrayList<String>()
        if (name.trim().isEmpty()) errors += "Animation name is required."
        if (priority !in 0..6) errors += "Priority must be between 0 and 6."
        if (!easeInSeconds.isFinite() || easeInSeconds < 0f || easeInSeconds > 10f) {
            errors += "Ease-in must be between 0 and 10 seconds."
        }
        if (!easeOutSeconds.isFinite() || easeOutSeconds < 0f || easeOutSeconds > 10f) {
            errors += "Ease-out must be between 0 and 10 seconds."
        }
        if (!durationSeconds.isFinite() || durationSeconds <= 0f || durationSeconds > KeyframeMotion.MAX_ANIM_DURATION) {
            errors += "Duration must be between 0 and ${KeyframeMotion.MAX_ANIM_DURATION} seconds."
        }
        return errors
    }
}

/**
 * Compiles Poser joint overrides into canonical little-endian Second Life `.anim` v1.0
 * binary bytes compatible with `linkpoint-base`'s [KeyframeMotion.decode].
 */
object PcPoseAnimCompiler {
    fun f32ToU16(value: Float, lo: Float, hi: Float): Int {
        val clamped = value.coerceIn(lo, hi)
        val norm = (clamped - lo) / (hi - lo)
        return (norm * 65535f).roundToInt().coerceIn(0, 65535)
    }

    private fun packQuatForAnim(q: Quat): Quat {
        // KeyframeMotion reconstructs w >= 0 via sqrt(1 - x^2 - y^2 - z^2),
        // so negate the quaternion when w < 0 to preserve the same rotation.
        val len = kotlin.math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        val n = if (len > 1e-6f) Quat(q.x / len, q.y / len, q.z / len, q.w / len) else Quat.IDENTITY
        return if (n.w < 0f) Quat(-n.x, -n.y, -n.z, -n.w) else n
    }

    /**
     * Compile [overrides] into `.anim` v1.0 bytes. Unknown joints or `mScreen`/`mRoot` are
     * filtered out; returns null if options are invalid or no valid bone overrides exist.
     */
    fun compile(
        overrides: Map<String, JointOverride>,
        options: PcPoseAnimExportOptions,
    ): ByteArray? {
        if (options.validate().isNotEmpty()) return null
        val validJoints = overrides.entries
            .filter { (name, ov) ->
                name in AvatarSkeleton.BONE_NAMES &&
                    name != "mScreen" &&
                    name != "mRoot" &&
                    !ov.isIdentity
            }
            .sortedBy { it.key }
        if (validJoints.isEmpty() || validJoints.size > KeyframeMotion.MAX_ANIMATED_JOINTS) return null

        val out = ByteArrayOutputStream()
        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeS32(v: Int) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            out.write(buf)
        }
        fun writeF32(v: Float) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()
            out.write(buf)
        }
        fun writeCStr(s: String) {
            out.write(s.encodeToByteArray())
            out.write(0)
        }

        val duration = options.durationSeconds.coerceIn(0.1f, KeyframeMotion.MAX_ANIM_DURATION)
        // Header (LLKeyframeMotion v1.0)
        writeU16(KeyframeMotion.VERSION)
        writeU16(KeyframeMotion.SUBVERSION)
        writeS32(options.priority.coerceIn(0, 6))
        writeF32(duration)
        writeCStr("") // emoteName
        writeF32(0f) // loopIn
        writeF32(if (options.loop) duration else 0f) // loopOut
        writeS32(if (options.loop) 1 else 0)
        writeF32(options.easeInSeconds)
        writeF32(options.easeOutSeconds)
        writeS32(options.handPose.index)
        writeS32(validJoints.size)

        // Per-joint tracks
        for ((jointName, ov) in validJoints) {
            writeCStr(jointName)
            writeS32(options.priority.coerceIn(0, 6))

            // Rotation keys (2 keys spanning 0..duration for a clean static pose)
            if (ov.rotationDelta != Quat.IDENTITY) {
                val packed = packQuatForAnim(ov.rotationDelta)
                val qx = f32ToU16(packed.x, -1f, 1f)
                val qy = f32ToU16(packed.y, -1f, 1f)
                val qz = f32ToU16(packed.z, -1f, 1f)
                writeS32(2)
                writeU16(0)
                writeU16(qx); writeU16(qy); writeU16(qz)
                writeU16(65535)
                writeU16(qx); writeU16(qy); writeU16(qz)
            } else {
                writeS32(0)
            }

            // Position keys
            val pos = ov.positionDelta
            if (pos != null) {
                val lim = KeyframeMotion.MAX_PELVIS_OFFSET
                val px = f32ToU16(pos.x, -lim, lim)
                val py = f32ToU16(pos.y, -lim, lim)
                val pz = f32ToU16(pos.z, -lim, lim)
                writeS32(2)
                writeU16(0)
                writeU16(px); writeU16(py); writeU16(pz)
                writeU16(65535)
                writeU16(px); writeU16(py); writeU16(pz)
            } else {
                writeS32(0)
            }
        }

        // numConstraints = 0
        writeS32(0)
        return out.toByteArray()
    }
}

/** Server fee quote returned in Step 1 before any Linden Dollar upload occurs. */
data class PcPoseUploadQuote(
    val feeLindenDollars: Int,
    val available: Boolean,
    val message: String,
)

/**
 * Two-step pose upload controller enforcing explicit user confirmation of the quoted
 * Linden Dollar fee before uploading. Never auto-spends Linden Dollars.
 */
class PcPosePublishController(
    private val quoteProvider: (PcPoseAnimExportOptions, ByteArray) -> PcPoseUploadQuote,
    private val uploader: (PcPoseAnimExportOptions, ByteArray) -> Result<String>,
) {
    var pendingOptions: PcPoseAnimExportOptions? = null
        private set
    var pendingBytes: ByteArray? = null
        private set
    var currentQuote: PcPoseUploadQuote? = null
        private set

    /** Step 1: compile `.anim` bytes and request a fee quote without uploading. */
    fun requestQuote(overrides: Map<String, JointOverride>, options: PcPoseAnimExportOptions): Result<PcPoseUploadQuote> {
        val errors = options.validate()
        if (errors.isNotEmpty()) return Result.failure(IllegalArgumentException(errors.first()))
        val bytes = PcPoseAnimCompiler.compile(overrides, options)
            ?: return Result.failure(IllegalStateException("Pose has no non-identity bone overrides to export."))
        val quote = quoteProvider(options, bytes)
        pendingOptions = options
        pendingBytes = bytes
        currentQuote = quote
        return Result.success(quote)
    }

    /** Step 2: upload only after a valid quote was fetched AND [userConfirmedFee] is true. */
    fun confirmUpload(userConfirmedFee: Boolean): Result<String> {
        if (!userConfirmedFee) {
            return Result.failure(IllegalStateException("Upload cancelled: explicit Linden Dollar fee confirmation is required."))
        }
        val quote = currentQuote
            ?: return Result.failure(IllegalStateException("Request a fee quote before confirming upload."))
        if (!quote.available) {
            return Result.failure(IllegalStateException(quote.message))
        }
        val opts = pendingOptions ?: return Result.failure(IllegalStateException("No compiled pose pending."))
        val bytes = pendingBytes ?: return Result.failure(IllegalStateException("No compiled .anim bytes pending."))
        return uploader(opts, bytes)
    }

    fun reset() {
        pendingOptions = null
        pendingBytes = null
        currentQuote = null
    }
}
