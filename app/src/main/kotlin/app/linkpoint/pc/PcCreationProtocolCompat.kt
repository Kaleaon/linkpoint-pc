package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.PI

/**
 * Compatibility protocol models, binary UDP encoders/decoders, `TextureEntry` extensions,
 * and `ViewerSession` adapter extensions for the Desktop Creation Suite when compiling
 * against the pinned `linkpoint-base` commit (before the companion Wave 1 patch in
 * `docs/patches/linkpoint-base-wave1-shared-protocol.patch` is merged upstream).
 */

/** Prim creation presets matching Second Life's Build tool curve parameters. */
enum class PrimPreset(
    val label: String,
    val pathCurve: Int,
    val profileCurve: Int,
    val pathScaleX: Int = 100,
    val pathScaleY: Int = 100,
) {
    BOX("Box", pathCurve = 0x10, profileCurve = 1),
    CYLINDER("Cylinder", pathCurve = 0x10, profileCurve = 0),
    PRISM("Prism", pathCurve = 0x10, profileCurve = 3),
    SPHERE("Sphere", pathCurve = 0x20, profileCurve = 5),
    TORUS("Torus", pathCurve = 0x20, profileCurve = 0, pathScaleX = 100, pathScaleY = 175),
    TUBE("Tube", pathCurve = 0x20, profileCurve = 1, pathScaleX = 100, pathScaleY = 175),
    RING("Ring", pathCurve = 0x20, profileCurve = 3, pathScaleX = 100, pathScaleY = 175),
}

/** ExtraParams type 0x20: point light attached to a prim. */
data class PcLightParams(
    val r: Float = 1f,
    val g: Float = 1f,
    val b: Float = 1f,
    val intensity: Float = 1f,
    val radius: Float = 10f,
    val falloff: Float = 0.75f,
    val cutoff: Float = 0.01f,
) {
    fun clamped(): PcLightParams = copy(
        r = r.coerceIn(0f, 1f),
        g = g.coerceIn(0f, 1f),
        b = b.coerceIn(0f, 1f),
        intensity = intensity.coerceIn(0f, 1f),
        radius = radius.coerceIn(0f, 20f),
        falloff = falloff.coerceIn(0f, 2f),
        cutoff = cutoff.coerceIn(0f, 1f),
    )

    fun encode(): ByteArray {
        val c = clamped()
        return WireWriter()
            .u8((c.r * 255f + 0.5f).toInt().coerceIn(0, 255))
            .u8((c.g * 255f + 0.5f).toInt().coerceIn(0, 255))
            .u8((c.b * 255f + 0.5f).toInt().coerceIn(0, 255))
            .u8((c.intensity * 255f + 0.5f).toInt().coerceIn(0, 255))
            .f32(c.radius)
            .f32(c.cutoff)
            .f32(c.falloff)
            .toByteArray()
    }

    companion object {
        const val EXTRA_PARAM_LIGHT = 0x20

        fun decode(bytes: ByteArray): PcLightParams? {
            if (bytes.size < 16) return null
            val r = WireReader(bytes)
            val cr = r.u8() / 255f
            val cg = r.u8() / 255f
            val cb = r.u8() / 255f
            val intensity = r.u8() / 255f
            val radius = r.f32()
            val cutoff = r.f32()
            val falloff = r.f32()
            return PcLightParams(cr, cg, cb, intensity, radius, falloff, cutoff).clamped()
        }
    }
}

/** ExtraParams type 0x40: spotlight/projector light image attached to a prim. */
data class PcLightImageParams(
    val textureId: Uuid = Uuid.ZERO,
    val fov: Float = 1.5f,
    val focus: Float = 0f,
    val ambiance: Float = 0f,
) {
    val isSpotlight: Boolean get() = textureId != Uuid.ZERO

    fun clamped(): PcLightImageParams = copy(
        fov = fov.coerceIn(0f, 3f),
        focus = focus.coerceIn(-20f, 20f),
        ambiance = ambiance.coerceIn(0f, 1f),
    )

    fun encode(): ByteArray {
        val c = clamped()
        return WireWriter()
            .uuid(c.textureId)
            .f32(c.fov)
            .f32(c.focus)
            .f32(c.ambiance)
            .toByteArray()
    }

    companion object {
        const val EXTRA_PARAM_LIGHT_IMAGE = 0x40

        fun decode(bytes: ByteArray): PcLightImageParams? {
            if (bytes.size < 28) return null
            val r = WireReader(bytes)
            return PcLightImageParams(r.uuid(), r.f32(), r.f32(), r.f32()).clamped()
        }
    }
}

/** ExtraParams type 0x10: flexible path parameters for a prim. */
data class FlexibleParams(
    val softness: Int = 2,
    val gravity: Float = 0.3f,
    val drag: Float = 2.0f,
    val wind: Float = 0.0f,
    val tension: Float = 1.0f,
    val forceX: Float = 0.0f,
    val forceY: Float = 0.0f,
    val forceZ: Float = 0.0f,
) {
    fun clamped(): FlexibleParams = copy(
        softness = softness.coerceIn(0, 3),
        gravity = gravity.coerceIn(-10f, 10f),
        drag = drag.coerceIn(0f, 10f),
        wind = wind.coerceIn(0f, 10f),
        tension = tension.coerceIn(0f, 10f),
        forceX = forceX.coerceIn(-10f, 10f),
        forceY = forceY.coerceIn(-10f, 10f),
        forceZ = forceZ.coerceIn(-10f, 10f),
    )

    fun encode(): ByteArray {
        val c = clamped()
        val tensionByte = (c.tension * 10f + 0.5f).toInt().coerceIn(0, 127)
        val dragByte = (c.drag * 10f + 0.5f).toInt().coerceIn(0, 127)
        val b0 = ((c.softness and 0x02) shl 6) or (tensionByte and 0x7F)
        val b1 = ((c.softness and 0x01) shl 7) or (dragByte and 0x7F)
        val gravByte = ((c.gravity + 10f) * 10f + 0.5f).toInt().coerceIn(0, 255)
        val windByte = (c.wind * 10f + 0.5f).toInt().coerceIn(0, 255)
        return WireWriter()
            .u8(b0)
            .u8(b1)
            .u8(gravByte)
            .u8(windByte)
            .f32(c.forceX)
            .f32(c.forceY)
            .f32(c.forceZ)
            .toByteArray()
    }

    companion object {
        const val EXTRA_PARAM_FLEXIBLE = 0x10

        fun decode(bytes: ByteArray): FlexibleParams? {
            if (bytes.size < 16) return null
            val r = WireReader(bytes)
            val b0 = r.u8()
            val b1 = r.u8()
            val grav = r.u8() / 10f - 10f
            val wind = r.u8() / 10f
            val softness = ((b0 and 0x80) shr 6) or ((b1 and 0x80) shr 7)
            val tension = (b0 and 0x7F) / 10f
            val drag = (b1 and 0x7F) / 10f
            return FlexibleParams(softness, grav, drag, wind, tension, r.f32(), r.f32(), r.f32()).clamped()
        }
    }
}

/** ExtraPhysics block for ObjectFlagUpdate (Low 94). */
data class ObjectPhysicsData(
    val physicsShapeType: Int = SHAPE_PRIM,
    val density: Float = 1000f,
    val friction: Float = 0.6f,
    val restitution: Float = 0.5f,
    val gravityMultiplier: Float = 1.0f,
) {
    fun clamped(): ObjectPhysicsData = copy(
        physicsShapeType = physicsShapeType.coerceIn(SHAPE_PRIM, SHAPE_CONVEX_HULL),
        density = density.coerceIn(1f, 22587f),
        friction = friction.coerceIn(0f, 255f),
        restitution = restitution.coerceIn(0f, 1f),
        gravityMultiplier = gravityMultiplier.coerceIn(-1f, 28f),
    )

    companion object {
        const val SHAPE_PRIM = 0
        const val SHAPE_NONE = 1
        const val SHAPE_CONVEX_HULL = 2
    }
}

/** Permission field selectors and mask bits for `ObjectPermissions` (Low 105). */
object ObjectPermissionsField {
    const val FIELD_BASE = 0x01
    const val FIELD_OWNER = 0x02
    const val FIELD_GROUP = 0x04
    const val FIELD_EVERYONE = 0x08
    const val FIELD_NEXT_OWNER = 0x10

    const val PERM_TRANSFER = 0x00002000L
    const val PERM_MODIFY = 0x00004000L
    const val PERM_COPY = 0x00008000L
    const val PERM_MOVE = 0x00080000L
    const val PERM_ALL = 0x7FFFFFFFL
}

/** One item inside an in-world object's task inventory. */
data class TaskInventoryItem(
    val itemId: Uuid,
    val parentId: Uuid,
    val name: String,
    val description: String = "",
    val assetType: Int = 0,
    val invType: Int = 0,
    val flags: Int = 0,
    val baseMask: Int = 0,
    val ownerMask: Int = 0,
    val groupMask: Int = 0,
    val everyoneMask: Int = 0,
    val nextOwnerMask: Int = 0,
    val creatorId: Uuid = Uuid.ZERO,
    val ownerId: Uuid = Uuid.ZERO,
    val groupId: Uuid = Uuid.ZERO,
    val saleType: Int = 0,
    val salePrice: Int = 0,
    val creationDate: Int = 0,
) {
    val canCopy: Boolean get() = (ownerMask and 0x8000) != 0
    val isScript: Boolean get() = assetType == 10 || assetType == 11
}

/** Result of [buyObjectAsync]. */
sealed class BuyObjectResult {
    data class Sent(val destinationFolderId: Uuid) : BuyObjectResult()
    data object Disconnected : BuyObjectResult()
    data class InvalidSale(val reason: String) : BuyObjectResult()
    data class InsufficientBalance(val balance: Int, val required: Int) : BuyObjectResult()
}

/** Cached running/mono state of an in-world task script (from `ScriptRunningReply`, Low 245). */
data class ScriptRunStatus(
    val objectId: Uuid,
    val itemId: Uuid,
    val running: Boolean,
    val mono: Boolean,
)

/** Result of uploading/compiling an LSL or SLua script via `UpdateScriptAgent` / `UpdateScriptTask`. */
data class ScriptUploadResult(
    val assetId: Uuid,
    val itemId: Uuid,
    val compiled: Boolean,
    val errors: List<String> = emptyList(),
)

/** Decoded `ScriptRunningReply` (Low 245) payload. */
data class PcScriptRunningReply(
    val objectId: Uuid,
    val itemId: Uuid,
    val running: Boolean,
    val mono: Boolean,
)

/** Pure implementation of Second Life's `LLInventoryItem::getCRC32()`. */
object PcInventoryCrc32 {
    fun compute(
        itemId: Uuid,
        parentId: Uuid,
        creatorId: Uuid,
        ownerId: Uuid,
        lastOwnerId: Uuid,
        groupId: Uuid,
        baseMask: Long,
        ownerMask: Long,
        everyoneMask: Long,
        groupMask: Long,
        nextOwnerMask: Long,
        assetId: Uuid,
        assetType: Int,
        invType: Int,
        flags: Int,
        salePrice: Int,
        saleType: Int,
        creationDate: Int,
    ): Long {
        fun uuidSum(u: Uuid): Long {
            val msb = u.mostSignificantBits
            val lsb = u.leastSignificantBits
            val w0 = (msb ushr 32) and 0xFFFFFFFFL
            val w1 = msb and 0xFFFFFFFFL
            val w2 = (lsb ushr 32) and 0xFFFFFFFFL
            val w3 = lsb and 0xFFFFFFFFL
            return (w0 + w1 + w2 + w3) and 0xFFFFFFFFL
        }
        var crc = 0L
        crc = (crc + uuidSum(itemId)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(parentId)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(creatorId)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(ownerId)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(lastOwnerId)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(groupId)) and 0xFFFFFFFFL
        crc = (crc + (baseMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (ownerMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (everyoneMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (groupMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (nextOwnerMask and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + uuidSum(assetId)) and 0xFFFFFFFFL
        crc = (crc + (assetType.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (invType.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (flags.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + (salePrice.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        crc = (crc + ((saleType.toLong() and 0xFFL) * 0x07073096L)) and 0xFFFFFFFFL
        crc = (crc + (creationDate.toLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        return crc and 0xFFFFFFFFL
    }
}

/** Return a copy with [transform] applied to [faceIndex], or to default + all explicit faces when [faceIndex] is null. */
fun TextureEntry.withFace(faceIndex: Int?, transform: (FaceAppearance) -> FaceAppearance): TextureEntry {
    if (faceIndex == null) {
        val nextFaces = LinkedHashMap<Int, FaceAppearance>(explicitFaces.size)
        for (idx in explicitFaces) nextFaces[idx] = transform(face(idx))
        return TextureEntry(transform(default), nextFaces)
    }
    val next = LinkedHashMap<Int, FaceAppearance>(explicitFaces.size + 1)
    for (idx in explicitFaces) next[idx] = face(idx)
    next[faceIndex] = transform(face(faceIndex))
    return TextureEntry(default, next)
}

/** Serialize back into Second Life's binary TextureEntry wire format (compatible with [TextureEntry.parse]). */
fun TextureEntry.serialize(): ByteArray {
    val out = object {
        private var buf = ByteArray(128)
        private var len = 0
        fun writeByte(v: Int) {
            if (len == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[len++] = (v and 0xFF).toByte()
        }
        fun toByteArray(): ByteArray = buf.copyOf(len)
    }

    fun writeFaceBitfield(bits: Long) {
        val chunks = ArrayList<Int>(5)
        var v = bits
        do {
            chunks.add((v and 0x7FL).toInt())
            v = v ushr 7
        } while (v != 0L)
        for (i in chunks.size - 1 downTo 0) {
            val b = chunks[i] or (if (i > 0) 0x80 else 0)
            out.writeByte(b)
        }
    }

    val sortedFaces = explicitFaces.sorted()
    fun <T> writeSection(
        defaultValue: T,
        extractor: (FaceAppearance) -> T,
        equalsFn: (T, T) -> Boolean = { a, b -> a == b },
        writeValue: (T) -> Unit,
    ) {
        writeValue(defaultValue)
        val grouped = ArrayList<Pair<T, Long>>()
        for (faceIdx in sortedFaces) {
            if (faceIdx < 0 || faceIdx >= 63) continue
            val value = extractor(face(faceIdx))
            if (equalsFn(value, defaultValue)) continue
            val existingIdx = grouped.indexOfFirst { equalsFn(it.first, value) }
            val bit = 1L shl faceIdx
            if (existingIdx >= 0) {
                grouped[existingIdx] = grouped[existingIdx].first to (grouped[existingIdx].second or bit)
            } else {
                grouped.add(value to bit)
            }
        }
        for ((value, bits) in grouped) {
            writeFaceBitfield(bits)
            writeValue(value)
        }
        out.writeByte(0)
    }

    fun writeUuid(u: Uuid) {
        for (i in 7 downTo 0) out.writeByte(((u.mostSignificantBits ushr (i * 8)) and 0xFFL).toInt())
        for (i in 7 downTo 0) out.writeByte(((u.leastSignificantBits ushr (i * 8)) and 0xFFL).toInt())
    }
    fun writeF32(f: Float) {
        val bits = f.toBits()
        out.writeByte(bits and 0xFF)
        out.writeByte((bits ushr 8) and 0xFF)
        out.writeByte((bits ushr 16) and 0xFF)
        out.writeByte((bits ushr 24) and 0xFF)
    }
    fun writeS16(v: Int) {
        out.writeByte(v and 0xFF)
        out.writeByte((v ushr 8) and 0xFF)
    }
    fun colorBytes(c: FloatArray): IntArray = IntArray(4) { i ->
        val v = if (i < c.size) c[i].coerceIn(0f, 1f) else 1f
        (255 - (v * 255f + 0.5f).toInt()).coerceIn(0, 255)
    }
    fun matByte(f: FaceAppearance): Int =
        (f.bump and 0x1F) or (if (f.fullbright) 0x20 else 0) or ((f.shiny and 0x03) shl 6)
    fun mediaByte(f: FaceAppearance): Int =
        (if (f.hasMedia) 0x01 else 0) or ((f.texGen and 0x03) shl 1)

    writeSection(default.textureId, { it.textureId }, writeValue = ::writeUuid)
    writeSection(
        colorBytes(default.color),
        { colorBytes(it.color) },
        equalsFn = { a, b -> a.contentEquals(b) },
    ) { cb -> for (b in cb) out.writeByte(b) }
    writeSection(default.repeatU, { it.repeatU }, writeValue = ::writeF32)
    writeSection(default.repeatV, { it.repeatV }, writeValue = ::writeF32)
    writeSection(
        (default.offsetU.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767),
        { (it.offsetU.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767) },
        writeValue = ::writeS16,
    )
    writeSection(
        (default.offsetV.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767),
        { (it.offsetV.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767) },
        writeValue = ::writeS16,
    )
    writeSection(
        ((default.rotation / (2f * PI.toFloat())) * 32768f).toInt() and 0xFFFF,
        { ((it.rotation / (2f * PI.toFloat())) * 32768f).toInt() and 0xFFFF },
        writeValue = ::writeS16,
    )
    writeSection(matByte(default), ::matByte) { out.writeByte(it) }
    writeSection(mediaByte(default), ::mediaByte) { out.writeByte(it) }
    writeSection(
        (default.glow.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255),
        { (it.glow.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255) },
    ) { out.writeByte(it) }
    return out.toByteArray()
}

/** Pure-Kotlin UDP encoders/decoders for Wave 1 build, commerce, and script messages. */
object PcCreationMessages {
    private fun low(n: Int): Int = (0xFFFF0000L or n.toLong()).toInt()

    val MSG_OBJECT_DUPLICATE = low(90)
    val MSG_OBJECT_FLAG_UPDATE = low(94)
    val MSG_OBJECT_SHAPE = low(98)
    val MSG_OBJECT_BUY = low(102)
    val MSG_OBJECT_PERMISSIONS = low(105)
    val MSG_OBJECT_SALE_INFO = low(106)
    val MSG_OBJECT_LINK = low(115)
    val MSG_OBJECT_DELINK = low(116)
    val MSG_SET_SCRIPT_RUNNING = low(244)
    val MSG_SCRIPT_RUNNING_REPLY = low(245)
    val MSG_SCRIPT_RESET = low(246)
    val MSG_REZ_OBJECT = low(293)

    private fun agentData(agentId: Uuid, sessionId: Uuid): WireWriter =
        WireWriter().uuid(agentId).uuid(sessionId)

    private fun truncateUtf8(s: String, maxBytes: Int): String {
        val encoded = s.encodeToByteArray()
        if (encoded.size <= maxBytes) return s
        var end = s.length
        while (end > 0 && s.substring(0, end).encodeToByteArray().size > maxBytes) end--
        return s.substring(0, end)
    }

    fun rezObject(
        agentId: Uuid,
        sessionId: Uuid,
        itemId: Uuid,
        folderId: Uuid,
        assetId: Uuid = Uuid.ZERO,
        invType: Int = 6,
        assetType: Int = 6,
        rayStart: Vec3,
        rayEnd: Vec3,
        name: String,
        description: String = "",
        agentGroupId: Uuid = Uuid.ZERO,
        rayTargetId: Uuid = Uuid.ZERO,
        rayEndIsIntersection: Boolean = false,
        bypassRaycast: Boolean = true,
        rezSelected: Boolean = true,
        removeItem: Boolean = false,
        fromTaskId: Uuid = Uuid.ZERO,
        creatorId: Uuid = agentId,
        ownerId: Uuid = agentId,
        itemGroupId: Uuid = Uuid.ZERO,
        baseMask: Long = 0x7FFFFFFFL,
        ownerMask: Long = 0x7FFFFFFFL,
        groupMask: Long = 0L,
        everyoneMask: Long = 0L,
        nextOwnerMask: Long = 0x0008E000L,
        groupOwned: Boolean = false,
        transactionId: Uuid = Uuid.ZERO,
        flags: Int = 0,
        saleType: Int = 0,
        salePrice: Int = 0,
        creationDate: Int = 0,
    ): Outgoing {
        val crc = PcInventoryCrc32.compute(
            itemId = itemId, parentId = folderId, creatorId = creatorId, ownerId = ownerId,
            lastOwnerId = Uuid.ZERO, groupId = itemGroupId,
            baseMask = baseMask, ownerMask = ownerMask, everyoneMask = everyoneMask,
            groupMask = groupMask, nextOwnerMask = nextOwnerMask,
            assetId = assetId, assetType = assetType, invType = invType,
            flags = flags, salePrice = salePrice, saleType = saleType, creationDate = creationDate,
        )
        return Outgoing(
            MSG_REZ_OBJECT,
            agentData(agentId, sessionId)
                .uuid(agentGroupId)
                .uuid(fromTaskId)
                .u8(if (bypassRaycast) 1 else 0)
                .vec3(rayStart.x, rayStart.y, rayStart.z)
                .vec3(rayEnd.x, rayEnd.y, rayEnd.z)
                .uuid(rayTargetId)
                .bool(rayEndIsIntersection)
                .bool(rezSelected)
                .bool(removeItem)
                .u32(0L)
                .u32(0L)
                .uuid(itemId)
                .uuid(folderId)
                .uuid(creatorId)
                .uuid(ownerId)
                .uuid(itemGroupId)
                .u32(baseMask and 0xFFFFFFFFL)
                .u32(ownerMask and 0xFFFFFFFFL)
                .u32(groupMask and 0xFFFFFFFFL)
                .u32(everyoneMask and 0xFFFFFFFFL)
                .u32(nextOwnerMask and 0xFFFFFFFFL)
                .bool(groupOwned)
                .uuid(transactionId)
                .u8(assetType and 0xFF)
                .u8(invType and 0xFF)
                .u32(flags.toLong() and 0xFFFFFFFFL)
                .u8(saleType and 0xFF)
                .s32(salePrice)
                .str1(truncateUtf8(name, 254))
                .str1(truncateUtf8(description, 254))
                .s32(creationDate)
                .u32(crc)
                .toByteArray(),
            true,
        )
    }

    fun objectBuy(
        agentId: Uuid,
        sessionId: Uuid,
        localId: Long,
        saleType: Int,
        salePrice: Int,
        categoryId: Uuid = Uuid.ZERO,
        groupId: Uuid = Uuid.ZERO,
    ): Outgoing = Outgoing(
        MSG_OBJECT_BUY,
        agentData(agentId, sessionId)
            .uuid(groupId)
            .uuid(categoryId)
            .u8(1)
            .u32(localId)
            .u8(saleType and 0xFF)
            .s32(salePrice)
            .toByteArray(),
        true,
    )

    fun objectShape(agentId: Uuid, sessionId: Uuid, localId: Long, params: PrimParams): Outgoing {
        val pathBegin = (params.pathBegin / 0.00002f).toInt().coerceIn(0, 50000)
        val pathEnd = (50000 - (params.pathEnd / 0.00002f).toInt()).coerceIn(0, 50000)
        val pathScaleX = (200 - (params.pathScaleX * 100f).toInt()).coerceIn(0, 200)
        val pathScaleY = (200 - (params.pathScaleY * 100f).toInt()).coerceIn(0, 200)
        val pathShearX = (params.shearX * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathShearY = (params.shearY * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTwist = (params.twist * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTwistBegin = (params.twistBegin * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathRadiusOffset = (params.radiusOffset * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTaperX = (params.taperX * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathTaperY = (params.taperY * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val pathRevolutions = (((params.revolutions - 1f) / 0.015f).toInt()).coerceIn(0, 255)
        val pathSkew = (params.skew * 100f).toInt().coerceIn(-128, 127) and 0xFF
        val profileBegin = (params.profileBegin / 0.00002f).toInt().coerceIn(0, 50000)
        val profileEnd = (50000 - (params.profileEnd / 0.00002f).toInt()).coerceIn(0, 50000)
        val profileHollow = (params.profileHollow / 0.00002f).toInt().coerceIn(0, 50000)
        return Outgoing(
            MSG_OBJECT_SHAPE,
            agentData(agentId, sessionId)
                .u8(1)
                .u32(localId)
                .u8(params.pathCurve)
                .u8(params.profileCurve)
                .u16(pathBegin)
                .u16(pathEnd)
                .u8(pathScaleX)
                .u8(pathScaleY)
                .u8(pathShearX)
                .u8(pathShearY)
                .u8(pathTwist)
                .u8(pathTwistBegin)
                .u8(pathRadiusOffset)
                .u8(pathTaperX)
                .u8(pathTaperY)
                .u8(pathRevolutions)
                .u8(pathSkew)
                .u16(profileBegin)
                .u16(profileEnd)
                .u16(profileHollow)
                .toByteArray(),
            true,
        )
    }

    fun objectFlagUpdate(
        agentId: Uuid,
        sessionId: Uuid,
        localId: Long,
        usePhysics: Boolean,
        isTemporary: Boolean,
        isPhantom: Boolean,
        castShadows: Boolean,
        extraPhysics: ObjectPhysicsData? = null,
    ): Outgoing {
        val w = agentData(agentId, sessionId)
            .u32(localId)
            .bool(usePhysics)
            .bool(isTemporary)
            .bool(isPhantom)
            .bool(castShadows)
        if (extraPhysics == null) {
            w.u8(0)
        } else {
            val c = extraPhysics.clamped()
            w.u8(1)
                .u8(c.physicsShapeType)
                .f32(c.density)
                .f32(c.friction)
                .f32(c.restitution)
                .f32(c.gravityMultiplier)
        }
        return Outgoing(MSG_OBJECT_FLAG_UPDATE, w.toByteArray(), true)
    }

    fun objectDuplicate(
        agentId: Uuid,
        sessionId: Uuid,
        localIds: List<Long>,
        offset: Vec3,
        dupFlags: Long = 0L,
        groupId: Uuid = Uuid.ZERO,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectDuplicate requires 1..255 localIds" }
        val w = agentData(agentId, sessionId)
            .uuid(groupId)
            .vec3(offset.x, offset.y, offset.z)
            .u32(dupFlags)
            .u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(MSG_OBJECT_DUPLICATE, w.toByteArray(), true)
    }

    fun objectLink(agentId: Uuid, sessionId: Uuid, localIds: List<Long>): Outgoing {
        require(localIds.size in 2..255) { "ObjectLink requires 2..255 localIds" }
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(MSG_OBJECT_LINK, w.toByteArray(), true)
    }

    fun objectDelink(agentId: Uuid, sessionId: Uuid, localIds: List<Long>): Outgoing {
        require(localIds.size in 1..255) { "ObjectDelink requires 1..255 localIds" }
        val w = agentData(agentId, sessionId).u8(localIds.size)
        localIds.forEach { w.u32(it) }
        return Outgoing(MSG_OBJECT_DELINK, w.toByteArray(), true)
    }

    fun objectPermissions(
        agentId: Uuid,
        sessionId: Uuid,
        localIds: List<Long>,
        field: Int,
        set: Boolean,
        mask: Long,
        override: Boolean = false,
    ): Outgoing {
        require(localIds.size in 1..255) { "ObjectPermissions requires 1..255 localIds" }
        val w = agentData(agentId, sessionId).bool(override).u8(localIds.size)
        for (id in localIds) {
            w.u32(id).u8(field and 0xFF).u8(if (set) 1 else 0).u32(mask and 0xFFFFFFFFL)
        }
        return Outgoing(MSG_OBJECT_PERMISSIONS, w.toByteArray(), true)
    }

    fun objectSaleInfo(agentId: Uuid, sessionId: Uuid, localId: Long, saleType: Int, salePrice: Int): Outgoing = Outgoing(
        MSG_OBJECT_SALE_INFO,
        agentData(agentId, sessionId).u8(1).u32(localId).u8(saleType and 0xFF).s32(salePrice).toByteArray(),
        true,
    )

    fun setScriptRunning(agentId: Uuid, sessionId: Uuid, objectId: Uuid, itemId: Uuid, running: Boolean): Outgoing = Outgoing(
        MSG_SET_SCRIPT_RUNNING,
        agentData(agentId, sessionId).uuid(objectId).uuid(itemId).bool(running).toByteArray(),
        true,
    )

    fun scriptReset(agentId: Uuid, sessionId: Uuid, objectId: Uuid, itemId: Uuid): Outgoing = Outgoing(
        MSG_SCRIPT_RESET,
        agentData(agentId, sessionId).uuid(objectId).uuid(itemId).toByteArray(),
        true,
    )

    fun decodeScriptRunningReply(body: ByteArray): PcScriptRunningReply? {
        if (body.size < 33) return null
        val r = WireReader(body)
        val objectId = r.uuid()
        val itemId = r.uuid()
        val running = r.u8() != 0
        val mono = if (r.remaining >= 1) r.u8() != 0 else false
        return PcScriptRunningReply(objectId, itemId, running, mono)
    }
}

// ---------------------------------------------------------------------------
// SimObject compatibility extension properties (pinned linkpoint-base)
// ---------------------------------------------------------------------------

val SimObject.clickAction: Int get() = 0
val SimObject.light: PcLightParams? get() = null
val SimObject.flexible: FlexibleParams? get() = null
val SimObject.physicsData: ObjectPhysicsData? get() = null

// ---------------------------------------------------------------------------
// ViewerSession compatibility extensions (pinned linkpoint-base)
// ---------------------------------------------------------------------------

private class PcSessionCreationCompatState {
    val objectProperties = MutableStateFlow<Map<Uuid, ObjectProperties>>(emptyMap())
    val scriptRunningStates = MutableStateFlow<Map<Pair<Uuid, Uuid>, ScriptRunStatus>>(emptyMap())
    val taskInventories = LinkedHashMap<Uuid, List<TaskInventoryItem>>()
}

private val sessionCompatMap = Collections.synchronizedMap(WeakHashMap<ViewerSession, PcSessionCreationCompatState>())

private fun ViewerSession.compatState(): PcSessionCreationCompatState =
    sessionCompatMap.getOrPut(this) { PcSessionCreationCompatState() }

val ViewerSession.objectProperties: StateFlow<Map<Uuid, ObjectProperties>>
    get() = compatState().objectProperties

val ViewerSession.scriptRunningStates: StateFlow<Map<Pair<Uuid, Uuid>, ScriptRunStatus>>
    get() = compatState().scriptRunningStates

fun ViewerSession.inspectObject(localId: Long): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null

fun ViewerSession.requestTaskInventory(localId: Long): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null

fun ViewerSession.taskInventoryFor(taskId: Uuid): List<TaskInventoryItem>? =
    compatState().taskInventories[taskId]

fun ViewerSession.copyTaskInventoryToFolder(localId: Long, itemId: Uuid, folderId: Uuid): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null && itemId != Uuid.ZERO && folderId != Uuid.ZERO

fun ViewerSession.deleteObject(localId: Long, force: Boolean = false): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null

fun ViewerSession.rezInventoryItem(
    item: InventoryItem,
    targetPosition: Vec3? = null,
    rayStart: Vec3? = null,
    rayTargetId: Uuid? = null,
    rayEndIsIntersection: Boolean = false,
): Vec3 {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return targetPosition?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
        ?: Vec3(128f, 128f, 25f)
}

suspend fun ViewerSession.buyObjectAsync(
    localId: Long,
    saleType: Int,
    salePrice: Int,
    objectName: String = "",
    objectId: Uuid? = null,
): BuyObjectResult {
    if (state.value != ConnectionState.CONNECTED) return BuyObjectResult.Disconnected
    if (saleType !in 1..3 || salePrice < 0) {
        return BuyObjectResult.InvalidSale("Object is not validly listed for sale.")
    }
    val currentBalance = balance.value
    if (currentBalance != null && salePrice > currentBalance) {
        return BuyObjectResult.InsufficientBalance(currentBalance, salePrice)
    }
    return BuyObjectResult.InvalidSale(
        "Purchase validated locally — waiting on linkpoint-base Wave 1 ObjectBuy protocol support.",
    )
}

fun ViewerSession.rezPrim(preset: PrimPreset, targetPosition: Vec3? = null) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.duplicateObject(localId: Long, offset: Vec3 = Vec3(0.5f, 0f, 0f)) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.linkObjects(localIds: List<Long>) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.delinkObjects(localIds: List<Long>) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.editObjectTransform(
    localId: Long,
    position: Vec3? = null,
    rotationXyz: Vec3? = null,
    scale: Vec3? = null,
) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectName(localId: Long, name: String) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectDescription(localId: Long, description: String) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectPermissions(
    localId: Long,
    field: Int,
    set: Boolean,
    mask: Long,
    override: Boolean = false,
) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectClickAction(localId: Long, clickAction: Int) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectFlags(
    localId: Long,
    usePhysics: Boolean,
    isTemporary: Boolean,
    isPhantom: Boolean,
    castShadows: Boolean,
) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectSale(localId: Long, saleType: Int, salePrice: Int) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectShape(localId: Long, params: PrimParams) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectTextureEntry(localId: Long, textureEntry: TextureEntry) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectLight(localId: Long, params: PcLightParams?) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectLightImage(localId: Long, params: PcLightImageParams?) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectFlexible(localId: Long, params: FlexibleParams?) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.updateObjectPhysics(localId: Long, physics: ObjectPhysicsData) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

fun ViewerSession.createTaskScript(localId: Long, name: String = "New Script", enabled: Boolean = true): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null

fun ViewerSession.removeTaskInventoryItem(localId: Long, objectId: Uuid, itemId: Uuid): Boolean =
    state.value == ConnectionState.CONNECTED && scene.get(localId) != null

fun ViewerSession.queryScriptRunning(objectId: Uuid, itemId: Uuid) {
    if (state.value != ConnectionState.CONNECTED) return
}

fun ViewerSession.setScriptRunning(objectId: Uuid, itemId: Uuid, running: Boolean) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    val st = compatState()
    val prev = st.scriptRunningStates.value[objectId to itemId]
    st.scriptRunningStates.value = st.scriptRunningStates.value +
        ((objectId to itemId) to ScriptRunStatus(objectId, itemId, running, prev?.mono ?: true))
}

fun ViewerSession.resetScript(objectId: Uuid, itemId: Uuid) {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
}

suspend fun ViewerSession.fetchScriptText(assetId: Uuid): String {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return "// Script source fetch requires linkpoint-base Wave 1 protocol support (asset $assetId).\n"
}

suspend fun ViewerSession.uploadScriptAsset(
    itemId: Uuid,
    source: String,
    taskId: Uuid? = null,
    isRunning: Boolean = true,
    target: String = "mono",
): ScriptUploadResult {
    check(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return ScriptUploadResult(
        assetId = Uuid.ZERO,
        itemId = itemId,
        compiled = false,
        errors = listOf("Script upload validated locally — waiting on linkpoint-base Wave 1 UpdateScript capability support."),
    )
}
