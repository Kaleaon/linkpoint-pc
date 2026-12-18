package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.FlexibleParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectPermissionsField
import app.linkpoint.core.scene.ObjectPhysicsData
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The seven Build Studio tabs matching Android's `BuildStudioTab`. */
enum class BuildStudioTab(val title: String) {
    CREATE("Create"),
    OBJECT("Object"),
    PERMS("Perms"),
    SHAPE("Shape"),
    TEXTURE("Texture"),
    CONTENTS("Contents"),
    FEATURES("Features"),
}

/** One node in the selectable scene tree (roots with linked children). */
data class PcSceneTreeEntry(
    val localId: Long,
    val fullId: Uuid?,
    val parentId: Long,
    val label: String,
    val isChild: Boolean,
) {
    override fun toString(): String = if (isChild) "  └ $label" else label
}

/** Pure headless-testable helpers for the docked 7-tab Build Studio. */
object BuildStudioLogic {

    /** Second Life click actions (`ObjectClickAction`, Low 95). */
    val CLICK_ACTIONS: List<Pair<Int, String>> = listOf(
        0 to "Touch (default)",
        1 to "Sit on object",
        2 to "Buy object",
        3 to "Pay object",
        4 to "Open",
        5 to "Play media",
        6 to "Open media",
        7 to "Zoom",
        8 to "None (ignore)",
    )

    /** Path curves (`PrimParams.pathCurve`). */
    val PATH_CURVES: List<Pair<Int, String>> = listOf(
        0x10 to "Line",
        0x20 to "Circle",
        0x30 to "Circle 2",
    )

    /** Profile curves (`PrimParams.profileCurve` low nibble). */
    val PROFILE_CURVES: List<Pair<Int, String>> = listOf(
        0 to "Circle",
        1 to "Square",
        2 to "Isosceles Triangle",
        3 to "Equilateral Triangle",
        4 to "Right Triangle",
        5 to "Half Circle",
    )

    /** Build a flat indented scene tree (roots first, linked children beneath each root), filtered by [query]. */
    fun buildSceneTree(
        objects: List<SimObject>,
        properties: Map<Uuid, ObjectProperties>,
        query: String = "",
    ): List<PcSceneTreeEntry> {
        val q = query.trim()
        val nonAvatars = objects.filterNot { it.isAvatar }
        val byParent = nonAvatars.filter { it.parentId != 0L }.groupBy { it.parentId }
        val roots = nonAvatars.filter { it.parentId == 0L }.sortedBy { it.localId }

        fun labelFor(obj: SimObject): String {
            val propName = obj.fullId?.let { properties[it]?.name }?.takeIf { it.isNotBlank() }
            val base = propName ?: "${objectKindLabel(obj.pcode)} #${obj.localId}"
            val p = obj.position
            return "$base (${"%.1f".format(p.x)}, ${"%.1f".format(p.y)}, ${"%.1f".format(p.z)})"
        }

        val out = ArrayList<PcSceneTreeEntry>(nonAvatars.size)
        for (root in roots) {
            val rootLabel = labelFor(root)
            val children = byParent[root.localId].orEmpty().sortedBy { it.localId }
            val matchingChildren = if (q.isEmpty()) {
                children
            } else {
                children.filter { c ->
                    labelFor(c).contains(q, ignoreCase = true) || c.localId.toString().contains(q)
                }
            }
            val rootMatches = q.isEmpty() || rootLabel.contains(q, ignoreCase = true) || root.localId.toString().contains(q)
            if (rootMatches || matchingChildren.isNotEmpty()) {
                out += PcSceneTreeEntry(root.localId, root.fullId, 0L, rootLabel, isChild = false)
                val toShow = if (rootMatches) children else matchingChildren
                for (child in toShow) {
                    out += PcSceneTreeEntry(child.localId, child.fullId, child.parentId, labelFor(child), isChild = true)
                }
            }
        }
        return out
    }

    /** Clamp position to valid region bounds. */
    fun clampPosition(x: Float, y: Float, z: Float): Vec3 =
        Vec3(x.coerceIn(0f, 256f), y.coerceIn(0f, 256f), z.coerceIn(0f, 4096f))

    /** Clamp prim scale to Second Life's 0.01..64 m bounds. */
    fun clampScale(x: Float, y: Float, z: Float): Vec3 =
        Vec3(x.coerceIn(0.01f, 64f), y.coerceIn(0.01f, 64f), z.coerceIn(0.01f, 64f))

    /** Convert XYZ Euler degrees to a unit quaternion packed XYZ vector (`MultipleObjectUpdate` expects w >= 0). */
    fun eulerDegreesToPackedQuat(degX: Float, degY: Float, degZ: Float): Vec3 {
        val rx = degX * (PI.toFloat() / 180f) * 0.5f
        val ry = degY * (PI.toFloat() / 180f) * 0.5f
        val rz = degZ * (PI.toFloat() / 180f) * 0.5f
        val cx = cos(rx); val sx = sin(rx)
        val cy = cos(ry); val sy = sin(ry)
        val cz = cos(rz); val sz = sin(rz)
        var qw = cx * cy * cz + sx * sy * sz
        var qx = sx * cy * cz - cx * sy * sz
        var qy = cx * sy * cz + sx * cy * sz
        var qz = cx * cy * sz - sx * sy * cz
        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (len > 1e-6f) {
            qx /= len; qy /= len; qz /= len; qw /= len
        }
        if (qw < 0f) {
            qx = -qx; qy = -qy; qz = -qz
        }
        return Vec3(qx, qy, qz)
    }

    /** Convert a quaternion to approximate XYZ Euler degrees for UI display. */
    fun quatToEulerDegrees(q: Quat): Vec3 {
        val sinrCosp = 2f * (q.w * q.x + q.y * q.z)
        val cosrCosp = 1f - 2f * (q.x * q.x + q.y * q.y)
        val roll = atan2(sinrCosp, cosrCosp)
        val sinp = (2f * (q.w * q.y - q.z * q.x)).coerceIn(-1f, 1f)
        val pitch = kotlin.math.asin(sinp)
        val sinyCosp = 2f * (q.w * q.z + q.x * q.y)
        val cosyCosp = 1f - 2f * (q.y * q.y + q.z * q.z)
        val yaw = atan2(sinyCosp, cosyCosp)
        val radToDeg = 180f / PI.toFloat()
        return Vec3(roll * radToDeg, pitch * radToDeg, yaw * radToDeg)
    }

    /** Clamp [PrimParams] values to valid SL shape ranges. */
    fun clampShape(params: PrimParams): PrimParams {
        val begin = params.pathBegin.coerceIn(0f, 0.95f)
        val end = params.pathEnd.coerceIn(begin + 0.05f, 1f)
        val pBegin = params.profileBegin.coerceIn(0f, 0.95f)
        val pEnd = params.profileEnd.coerceIn(pBegin + 0.05f, 1f)
        return params.copy(
            pathBegin = begin,
            pathEnd = end,
            profileBegin = pBegin,
            profileEnd = pEnd,
            profileHollow = params.profileHollow.coerceIn(0f, 0.95f),
            twist = params.twist.coerceIn(-1f, 1f),
            twistBegin = params.twistBegin.coerceIn(-1f, 1f),
            taperX = params.taperX.coerceIn(-1f, 1f),
            taperY = params.taperY.coerceIn(-1f, 1f),
            shearX = params.shearX.coerceIn(-0.5f, 0.5f),
            shearY = params.shearY.coerceIn(-0.5f, 0.5f),
            revolutions = params.revolutions.coerceIn(1f, 4f),
            skew = params.skew.coerceIn(-0.95f, 0.95f),
        )
    }

    /** Apply a texture/face edit to an existing or default [TextureEntry]. */
    fun applyTextureEdit(
        current: TextureEntry?,
        faceIndex: Int?,
        textureId: Uuid? = null,
        colorRgba: FloatArray? = null,
        repeatU: Float? = null,
        repeatV: Float? = null,
        offsetU: Float? = null,
        offsetV: Float? = null,
        rotationDeg: Float? = null,
        glow: Float? = null,
        fullbright: Boolean? = null,
        shiny: Int? = null,
        bump: Int? = null,
    ): TextureEntry {
        val base = current ?: TextureEntry(
            default = FaceAppearance(
                textureId = FaceAppearance.BLANK_ID,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            ),
            faces = emptyMap(),
        )
        return base.withFace(faceIndex) { f ->
            f.copy(
                textureId = textureId ?: f.textureId,
                color = colorRgba?.let { c ->
                    floatArrayOf(
                        c.getOrElse(0) { 1f }.coerceIn(0f, 1f),
                        c.getOrElse(1) { 1f }.coerceIn(0f, 1f),
                        c.getOrElse(2) { 1f }.coerceIn(0f, 1f),
                        c.getOrElse(3) { 1f }.coerceIn(0f, 1f),
                    )
                } ?: f.color,
                repeatU = repeatU?.coerceIn(0.01f, 100f) ?: f.repeatU,
                repeatV = repeatV?.coerceIn(0.01f, 100f) ?: f.repeatV,
                offsetU = offsetU?.coerceIn(-1f, 1f) ?: f.offsetU,
                offsetV = offsetV?.coerceIn(-1f, 1f) ?: f.offsetV,
                rotation = rotationDeg?.let { it * (PI.toFloat() / 180f) } ?: f.rotation,
                glow = glow?.coerceIn(0f, 1f) ?: f.glow,
                fullbright = fullbright ?: f.fullbright,
                shiny = shiny?.coerceIn(0, 3) ?: f.shiny,
                bump = bump?.coerceIn(0, 31) ?: f.bump,
            )
        }
    }

    /** Format a permission bitmask as M/C/T summary for the Perms tab. */
    fun formatPermissionSummary(mask: Long): String {
        val parts = ArrayList<String>(3)
        if ((mask and ObjectPermissionsField.PERM_MODIFY) != 0L) parts += "Mod"
        if ((mask and ObjectPermissionsField.PERM_COPY) != 0L) parts += "Copy"
        if ((mask and ObjectPermissionsField.PERM_TRANSFER) != 0L) parts += "Trans"
        return if (parts.isEmpty()) "None" else parts.joinToString(" / ")
    }

    /** Clamp light, flexible, and physics feature models. */
    fun clampLight(params: LightParams): LightParams = params.clamped()
    fun clampFlexible(params: FlexibleParams): FlexibleParams = params.clamped()
    fun clampPhysics(data: ObjectPhysicsData): ObjectPhysicsData = data.clamped()
}
