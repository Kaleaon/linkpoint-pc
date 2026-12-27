package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HUD support for the bridge app (HUD contract, Joe's Dec 1, 2026
 * directive — Linkpoint HUDs behave the way Lumiya's do; see
 * HUD-CONTRACT.md in the Linkpoint goal's hidden_files). This file is
 * the pure half: point decode, multi-HUD display state, linkset bounds
 * + anchor-aware fit math, CPU ray-vs-triangle picking, touch
 * conversion, the world/HUD separation filter, and the grab/degrab
 * send against a pick result. No GL and no Swing here — the selftest
 * exercises everything except the live network send directly.
 */
object Hud {

    // ---- §1: attach-point decode ------------------------------------

    /**
     * The ObjectUpdate State byte carries the attachment point
     * nibble-swapped: `point = ((state & 0xF0) >> 4) | ((state & 0x0F) << 4)`.
     * Verified pairs: 31 ↔ 0xF1, 35 ↔ 0x32, 38 ↔ 0x62, 55 ↔ 0x73; 0 stays 0.
     * (The base AttachmentStore consumes the State byte on its own path;
     * this decode is the shell-side copy the contract pins, kept so the
     * selftest can hold the pairs down independently.)
     */
    fun decodeAttachPoint(state: Int): Int =
        ((state and 0xF0) shr 4) or ((state and 0x0F) shl 4)

    /** The AttachmentPoint a raw State byte names, or null when malformed. */
    fun pointFromState(state: Int): AttachmentPoint? =
        AttachmentPoint.fromId(decodeAttachPoint(state))

    /**
     * HUD point default positions (contract §1, SL coords: x depth-out,
     * y horizontal with +y = left, z vertical). The base AttachmentPoint
     * table carries no positions, so the eight HUD defaults live here;
     * they feed ONLY the §6 touch conversion — never placement (§4:
     * the attach point does not position the drawn HUD).
     */
    fun hudPointPosition(point: AttachmentPoint): Vec3 = when (point) {
        AttachmentPoint.HudTopRight -> Vec3(0f, -0.5f, 0.5f)
        AttachmentPoint.HudTop -> Vec3(0f, 0f, 0.5f)
        AttachmentPoint.HudTopLeft -> Vec3(0f, 0.5f, 0.5f)
        AttachmentPoint.HudBottomLeft -> Vec3(0f, 0.5f, -0.5f)
        AttachmentPoint.HudBottom -> Vec3(0f, 0f, -0.5f)
        AttachmentPoint.HudBottomRight -> Vec3(0f, -0.5f, -0.5f)
        else -> Vec3.ZERO // HudCenter2 (31) and HudCenter (35) are both (0,0,0)
    }

    // ---- §2: separation filter (pure) --------------------------------

    /**
     * Split a scene snapshot into (world, hud) object lists given the
     * own-agent HUD linkset ROOT local ids (from the base
     * AttachmentStore.hudAttachments(selfId)). An object belongs to the
     * HUD set when its parent chain — itself included — reaches a HUD
     * root; children are linkset members, not independently attached
     * (contract §1). Objects whose chain is broken or loops stay world.
     */
    fun separate(objects: List<SimObject>, hudRootIds: Set<Long>): Pair<List<SimObject>, List<SimObject>> {
        if (hudRootIds.isEmpty()) return objects to emptyList()
        val byId = objects.associateBy { it.localId }
        fun isHud(o: SimObject): Boolean {
            var cur: SimObject? = o
            var depth = 0
            while (cur != null) {
                if (cur.localId in hudRootIds) return true
                cur = if (cur.parentId != 0L) byId[cur.parentId] else null
                if (++depth > 64) return false
            }
            return false
        }
        val world = ArrayList<SimObject>()
        val hud = ArrayList<SimObject>()
        for (o in objects) (if (isHud(o)) hud else world) += o
        return world to hud
    }

    /** The members of one HUD linkset: the root plus everything parented under it. */
    fun linksetMembers(objects: List<SimObject>, rootLocalId: Long): List<SimObject> {
        val byId = objects.associateBy { it.localId }
        if (rootLocalId !in byId) return emptyList()
        fun reachesRoot(o: SimObject): Boolean {
            var cur: SimObject? = o
            var depth = 0
            while (cur != null) {
                if (cur.localId == rootLocalId) return true
                cur = if (cur.parentId != 0L) byId[cur.parentId] else null
                if (++depth > 64) return false
            }
            return false
        }
        return objects.filter { reachesRoot(it) }
    }

    // ---- §3: selection ----------------------------------------------

    /** One worn HUD the user could display: linkset root local id + object name ("" when unknown). */
    data class HudCandidate(val rootLocalId: Long, val name: String)

    /**
     * The selectable HUD list (contract §3): worn HUDs whose name starts
     * with '#' are hidden. Order is the caller's (attachment order).
     */
    fun selectableHuds(candidates: List<HudCandidate>): List<HudCandidate> =
        candidates.filter { !it.name.startsWith("#") }

    /** The auto-selection: exactly one selectable HUD selects itself; otherwise none. */
    fun autoSelect(candidates: List<HudCandidate>): Long? =
        selectableHuds(candidates).singleOrNull()?.rootLocalId

    // ---- §5: bounds + fit --------------------------------------------

    /** Axis-aligned bounds of a fitted linkset, in linkset-local SL coords. */
    data class HudBounds(val min: Vec3, val max: Vec3) {
        val extentY: Float get() = max.y - min.y
        val extentZ: Float get() = max.z - min.z
        val centreY: Float get() = (min.y + max.y) / 2f
        val centreZ: Float get() = (min.z + max.z) / 2f
        /** Contract §5: size = max(extentY, extentZ). */
        val size: Float get() = max(extentY, extentZ)
    }

    /**
     * Each prim's transform within the linkset (position + rotation,
     * root included), resolved by walking parent chains inside
     * [members] and stopping at the linkset root — the same composition
     * SceneStore.worldTransform uses (parent position + parent rotation
     * applied to the child offset; parent scale does NOT propagate),
     * but never escaping into the avatar/world frame.
     */
    fun linksetTransforms(members: List<SimObject>): Map<Long, Pair<Vec3, Quat>> {
        val byId = members.associateBy { it.localId }
        val out = HashMap<Long, Pair<Vec3, Quat>>()
        fun resolve(o: SimObject, depth: Int): Pair<Vec3, Quat> {
            out[o.localId]?.let { return it }
            val parent = if (o.parentId != 0L && depth < 64) byId[o.parentId] else null
            val r = if (parent == null) {
                o.position to o.rotation
            } else {
                val (pp, pr) = resolve(parent, depth + 1)
                (pp + pr.rotate(o.position)) to (pr * o.rotation)
            }
            out[o.localId] = r
            return r
        }
        for (o in members) resolve(o, 0)
        return out
    }

    /** Axis-aligned bounding box of one HUD prim in linkset-local SL coordinates. */
    data class HudPrimAabb(
        val minX: Float,
        val minY: Float,
        val minZ: Float,
        val maxX: Float,
        val maxY: Float,
        val maxZ: Float,
    )

    /** Screen-space bounding rectangle of one HUD layer in viewport pixels. */
    data class HudScreenRect(
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float,
    ) {
        fun contains(x: Int, y: Int, padPx: Float = 1f): Boolean {
            val fx = x.toFloat()
            val fy = y.toFloat()
            return fx >= minX - padPx && fx <= maxX + padPx && fy >= minY - padPx && fy <= maxY + padPx
        }
    }

    /**
     * Linkset bounds (contract §5): matrix-stack walk over the prims —
     * per prim translate by position, multiply rotation (root's own
     * transform included) — computing each prim's rotated half-extents
     * with scalar math and accumulating min/max. Null for an empty linkset.
     */
    fun linksetBounds(members: List<SimObject>): HudBounds? {
        if (members.isEmpty()) return null
        return linksetBounds(members, linksetTransforms(members))
    }

    /**
     * Linkset bounds reusing pre-resolved [transforms] (zero per-corner
     * `Vec3` or `FloatArray` allocations).
     */
    fun linksetBounds(members: List<SimObject>, transforms: Map<Long, Pair<Vec3, Quat>>): HudBounds? {
        if (members.isEmpty()) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (o in members) {
            val transform = transforms[o.localId] ?: continue
            val pos = transform.first
            val rot = transform.second
            val hx = abs(o.scale.x) * 0.5f
            val hy = abs(o.scale.y) * 0.5f
            val hz = abs(o.scale.z) * 0.5f
            val qx = rot.x
            val qy = rot.y
            val qz = rot.z
            val qw = rot.w
            val xx = qx * qx
            val yy = qy * qy
            val zz = qz * qz
            val xy = qx * qy
            val xz = qx * qz
            val yz = qy * qz
            val wx = qw * qx
            val wy = qw * qy
            val wz = qw * qz
            val ex = abs(1f - 2f * (yy + zz)) * hx + abs(2f * (xy - wz)) * hy + abs(2f * (xz + wy)) * hz
            val ey = abs(2f * (xy + wz)) * hx + abs(1f - 2f * (xx + zz)) * hy + abs(2f * (yz - wx)) * hz
            val ez = abs(2f * (xz - wy)) * hx + abs(2f * (yz + wx)) * hy + abs(1f - 2f * (xx + yy)) * hz
            val pMinX = pos.x - ex
            val pMaxX = pos.x + ex
            val pMinY = pos.y - ey
            val pMaxY = pos.y + ey
            val pMinZ = pos.z - ez
            val pMaxZ = pos.z + ez
            if (pMinX < minX) minX = pMinX
            if (pMaxX > maxX) maxX = pMaxX
            if (pMinY < minY) minY = pMinY
            if (pMaxY > maxY) maxY = pMaxY
            if (pMinZ < minZ) minZ = pMinZ
            if (pMaxZ > maxZ) maxZ = pMaxZ
        }
        if (minX == Float.POSITIVE_INFINITY) return null
        return HudBounds(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
    }

    /**
     * Compute per-prim axis-aligned bounding boxes in linkset-local SL
     * coordinates for [members] using pre-resolved [transforms].
     */
    fun linksetPrimAabbs(
        members: List<SimObject>,
        transforms: Map<Long, Pair<Vec3, Quat>>,
    ): Map<Long, HudPrimAabb> {
        if (members.isEmpty()) return emptyMap()
        val out = HashMap<Long, HudPrimAabb>(members.size * 2)
        for (o in members) {
            val transform = transforms[o.localId] ?: continue
            val pos = transform.first
            val rot = transform.second
            val hx = abs(o.scale.x) * 0.5f
            val hy = abs(o.scale.y) * 0.5f
            val hz = abs(o.scale.z) * 0.5f
            val qx = rot.x
            val qy = rot.y
            val qz = rot.z
            val qw = rot.w
            val xx = qx * qx
            val yy = qy * qy
            val zz = qz * qz
            val xy = qx * qy
            val xz = qx * qz
            val yz = qy * qz
            val wx = qw * qx
            val wy = qw * qy
            val wz = qw * qz
            val ex = abs(1f - 2f * (yy + zz)) * hx + abs(2f * (xy - wz)) * hy + abs(2f * (xz + wy)) * hz
            val ey = abs(2f * (xy + wz)) * hx + abs(1f - 2f * (xx + zz)) * hy + abs(2f * (yz - wx)) * hz
            val ez = abs(2f * (xz - wy)) * hx + abs(2f * (yz + wx)) * hy + abs(1f - 2f * (xx + yy)) * hz
            out[o.localId] = HudPrimAabb(
                minX = pos.x - ex,
                minY = pos.y - ey,
                minZ = pos.z - ez,
                maxX = pos.x + ex,
                maxY = pos.y + ey,
                maxZ = pos.z + ez,
            )
        }
        return out
    }

    /** Project [bounds] through [fit] into viewport pixel coordinates. */
    fun layerScreenRect(bounds: HudBounds, fit: HudFit, viewportW: Int, viewportH: Int): HudScreenRect {
        if (viewportW <= 0 || viewportH <= 0) return HudScreenRect(0f, 0f, 0f, 0f)
        val safeAspect = (viewportW.toFloat() / viewportH.toFloat()).coerceAtLeast(0.1f)
        val s = fit.scaleYZ
        val vx0 = -(bounds.max.y + fit.translate.y) * s + fit.anchorViewX
        val vx1 = -(bounds.min.y + fit.translate.y) * s + fit.anchorViewX
        val vy0 = (bounds.min.z + fit.translate.z) * s + fit.anchorViewY
        val vy1 = (bounds.max.z + fit.translate.z) * s + fit.anchorViewY
        val px0 = ((vx0 / safeAspect) + 1f) * 0.5f * viewportW.toFloat()
        val px1 = ((vx1 / safeAspect) + 1f) * 0.5f * viewportW.toFloat()
        val py0 = (1f - vy1) * 0.5f * viewportH.toFloat()
        val py1 = (1f - vy0) * 0.5f * viewportH.toFloat()
        return HudScreenRect(
            minX = min(px0, px1),
            minY = min(py0, py1),
            maxX = max(px0, px1),
            maxY = max(py0, py1),
        )
    }

    /**
     * The §5 fit for one display state: [scaleYZ] is s = userScale / size
     * (1 when size ≤ 0.001), applied to y/z ONLY — x (depth) is never
     * scaled; [translate] is Lumiya's model translate
     * (−minPos.x, −centreY + offsetX, −centreZ + offsetY) — offsetX
     * feeds local Y, offsetY feeds local Z (Lumiya's naming, kept
     * verbatim). Composition order is Lumiya's GL order — scale AFTER
     * translate (glScalef then glTranslatef post-multiply, so the
     * translate is itself scaled): screen = (−s·(y + ty), s·(z + tz),
     * −(x + tx)). This matches the Android reference implementation's
     * HudLayout.fitMatrix exactly (AxisMap · Scale · Translate). At
     * userScale 1 the largest dimension spans exactly 1.0 view units —
     * half the visible height of the ±1 ortho view (Android KDoc,
     * HudTest-verified).
     */
    data class HudFit(
        val scaleYZ: Float,
        val translate: Vec3,
        val anchorViewX: Float = 0f,
        val anchorViewY: Float = 0f,
    ) {
        /** A linkset-local point under the fit, still in SL axes (before the §4 screen map). */
        fun apply(p: Vec3): Vec3 = Vec3(
            p.x + translate.x,
            (p.y + translate.y) * scaleYZ,
            (p.z + translate.z) * scaleYZ,
        )

        /** A linkset-local point mapped to screen/NDC space: SL (x, y, z) → screen (−y + anchorX, z + anchorY, −x). */
        fun toScreen(p: Vec3): Vec3 {
            val f = apply(p)
            return Vec3(-f.y + anchorViewX, f.z + anchorViewY, -f.x)
        }

        /**
         * The full model matrix (linkset-local → view) for the overlay
         * pass: Anchor · AxisMap · Scale(1, s, s) · Translate, matching
         * [apply] + [toScreen] exactly.
         */
        fun modelMatrix(): Mat4 {
            val s = scaleYZ
            val t = translate
            val m = Mat4()
            // Columns are the images of the basis vectors under
            // (x, y, z) → (−s·(y + ty) + anchorViewX, s·(z + tz) + anchorViewY, −(x + tx)).
            m.m[0] = 0f; m.m[1] = 0f; m.m[2] = -1f; m.m[3] = 0f // e_x → (0, 0, −1)
            m.m[4] = -s; m.m[5] = 0f; m.m[6] = 0f; m.m[7] = 0f // e_y → (−s, 0, 0)
            m.m[8] = 0f; m.m[9] = s; m.m[10] = 0f; m.m[11] = 0f // e_z → (0, s, 0)
            m.m[12] = -s * t.y + anchorViewX; m.m[13] = s * t.z + anchorViewY; m.m[14] = -t.x; m.m[15] = 1f
            return m
        }
    }

    /**
     * Compute the §5 fit of [bounds] under [transform], optional [point]
     * anchor at viewport [aspect], and optional linkset [rootOffset]
     * (SL HUD axes: +y left → -viewX, +z up → +viewY).
     */
    fun fit(
        bounds: HudBounds,
        transform: HudLayoutTransform,
        point: AttachmentPoint? = null,
        aspect: Float = 1f,
        rootOffset: Vec3 = Vec3.ZERO,
    ): HudFit {
        val size = bounds.size
        val s = if (size > 0.001f) transform.scale / size else 1f
        val safeAspect = if (aspect.isFinite()) aspect.coerceAtLeast(0.1f) else 1f
        val anchorPos = if (point != null) hudPointPosition(point) else Vec3.ZERO
        val offY = if (rootOffset.y.isFinite()) rootOffset.y else 0f
        val offZ = if (rootOffset.z.isFinite()) rootOffset.z else 0f
        val anchorViewX = -anchorPos.y * safeAspect - offY
        val anchorViewY = anchorPos.z + offZ
        return HudFit(
            scaleYZ = s,
            translate = Vec3(
                -bounds.min.x,
                -bounds.centreY + transform.offsetX,
                -bounds.centreZ + transform.offsetY,
            ),
            anchorViewX = anchorViewX,
            anchorViewY = anchorViewY,
        )
    }

    /** Compute the §5 fit of [bounds] under [state]'s active HUD pan/zoom (centred anchor). */
    fun fit(bounds: HudBounds, state: HudDisplayState): HudFit =
        fit(bounds, state.activeTransform(), point = null, aspect = 1f, rootOffset = Vec3.ZERO)

    /** Orthographic projection for the overlay pass (contract §4): x ∈ [−aspect, aspect], y ∈ [−1, 1], depth ∈ [−1, 1]. */
    fun orthoProjection(aspect: Float): Mat4 {
        val m = Mat4()
        m.m[0] = 1f / aspect
        m.m[5] = 1f
        m.m[10] = -1f
        m.m[15] = 1f
        return m
    }

    // ---- §6: touch conversion -----------------------------------------

    /**
     * Lumiya's handleHUDTouch conversion, quirk kept verbatim:
     * hx = point.y + (viewportW/2 − touchX) / viewportW,
     * hy = point.z + (viewportW/2 − touchY) / viewportW.
     * The viewport WIDTH normalizes BOTH axes — do not "fix" this to
     * height; in portrait this is what keeps the math consistent with
     * the §4 projection.
     */
    fun hudTouch(point: AttachmentPoint, viewportW: Int, touchX: Int, touchY: Int): Pair<Float, Float> {
        val pos = hudPointPosition(point)
        val w = viewportW.toFloat()
        val hx = pos.y + (viewportW / 2 - touchX) / w
        val hy = pos.z + (viewportW / 2 - touchY) / w
        return hx to hy
    }

    /**
     * Send one HUD touch (contract §6): exactly one SurfaceInfo —
     * FaceIndex from the pick, Position = (0, hx, hy), UVCoord =
     * (u, v, 0), STCoord = (s, t, 0), Normal/Binormal from the pick,
     * GrabOffset zero — as ObjectGrab (Low 117) then ObjectDeGrab
     * (Low 119), via the base session's touch verb.
     * Guards against disconnected session state (`IllegalStateException`)
     * so taps after disconnect fail safely. Returns `true` when sent.
     */
    fun sendHudTouch(
        session: ViewerSession, state: HudDisplayState, pick: HudPickResult,
        point: AttachmentPoint, viewportW: Int, touchX: Int, touchY: Int,
    ): Boolean {
        val (hx, hy) = hudTouch(point, viewportW, touchX, touchY)
        val surface = Messages.GrabSurfaceInfo(
            uvCoord = floatArrayOf(pick.u, pick.v, 0f),
            stCoord = floatArrayOf(pick.s, pick.t, 0f),
            faceIndex = pick.faceIndex,
            position = floatArrayOf(0f, hx, hy),
            normal = floatArrayOf(pick.normal.x, pick.normal.y, pick.normal.z),
            binormal = floatArrayOf(pick.binormal.x, pick.binormal.y, pick.binormal.z),
        )
        return try {
            session.touchObject(pick.localId, surface)
            state.lastTouchedLocalId = pick.localId
            true
        } catch (_: IllegalStateException) {
            false
        }
    }
}

/** Per-HUD layout transform (scale factor and pan offsets in local units). */
data class HudLayoutTransform(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * Thread-safe multi-HUD visibility and per-HUD layout transform state,
 * modeled on Linkpoint Android's `MultiHudState`.
 *
 * - Maintains an ordered [visibleHudIds] list (back-to-front draw order;
 *   front-to-back hit-testing order).
 * - Stores independent [HudLayoutTransform] overrides per HUD root local id.
 * - Tracks manual hide overrides so already-worn hidden HUDs stay hidden
 *   across reconciles while newly worn HUDs auto-show (including multiple
 *   HUDs at login) and detached HUDs are pruned automatically.
 * - Tracks [activeEditHudId] and [hudEditMode] for per-HUD layout edits.
 */
class HudDisplayState {
    private val lock = Any()
    private val visible = LinkedHashSet<Long>()
    private val layouts = HashMap<Long, HudLayoutTransform>()
    private val manuallyHiddenIds = HashSet<Long>()
    private var lastWornIds: Set<Long> = emptySet()

    @Volatile var visibleHudIds: List<Long> = emptyList()
        private set

    @Volatile var wornHudIds: List<Long> = emptyList()
        private set

    @Volatile var activeEditHudId: Long? = null
        private set

    @Volatile var hudEditMode: Boolean = false

    @Volatile var stateRevision: Long = 0L
        private set

    /** The last object a HUD touch was sent to. */
    @Volatile var lastTouchedLocalId: Long? = null

    /** The HUD currently targeted for layout edits, or topmost visible HUD, or null. */
    val selectedRootLocalId: Long?
        get() = activeEditHudId ?: visibleHudIds.lastOrNull()

    var offsetX: Float
        get() = activeTransform().offsetX
        set(value) {
            synchronized(lock) {
                val target = resolveTargetLocked(null) ?: return
                val cur = layouts[target] ?: HudLayoutTransform()
                val clamped = if (value.isFinite()) value.coerceIn(-MAX_OFFSET, MAX_OFFSET) else 0f
                if (clamped != cur.offsetX) {
                    layouts[target] = cur.copy(offsetX = clamped)
                    stateRevision++
                }
            }
        }

    var offsetY: Float
        get() = activeTransform().offsetY
        set(value) {
            synchronized(lock) {
                val target = resolveTargetLocked(null) ?: return
                val cur = layouts[target] ?: HudLayoutTransform()
                val clamped = if (value.isFinite()) value.coerceIn(-MAX_OFFSET, MAX_OFFSET) else 0f
                if (clamped != cur.offsetY) {
                    layouts[target] = cur.copy(offsetY = clamped)
                    stateRevision++
                }
            }
        }

    val scale: Float
        get() = activeTransform().scale

    private fun resolveTargetLocked(hudId: Long?): Long? =
        hudId ?: activeEditHudId ?: visible.lastOrNull()

    fun transformFor(id: Long): HudLayoutTransform = synchronized(lock) {
        layouts[id] ?: HudLayoutTransform()
    }

    fun activeTransform(): HudLayoutTransform = synchronized(lock) {
        val target = resolveTargetLocked(null) ?: return HudLayoutTransform()
        layouts[target] ?: HudLayoutTransform()
    }

    fun isVisible(id: Long): Boolean = synchronized(lock) { id in visible }

    fun isManuallyHidden(id: Long): Boolean = synchronized(lock) { id in manuallyHiddenIds }

    /**
     * Reconcile the ordered list of currently worn selectable HUD root IDs:
     * - Detached HUDs (`id !in wornSet`) are pruned from visibility, layouts,
     *   manual-hide overrides, and `activeEditHudId`.
     * - Newly worn HUDs (`id !in lastWornIds`) are auto-shown in deterministic
     *   order unless manually hidden.
     * - Previously worn HUDs that the resident manually hid remain hidden.
     * Returns `true` when visibility or active target changed.
     */
    fun reconcileWornHuds(wornIds: List<Long>): Boolean = synchronized(lock) {
        val orderedWorn = wornIds.distinct()
        val wornSet = orderedWorn.toHashSet()
        var changed = false

        val visIter = visible.iterator()
        while (visIter.hasNext()) {
            if (visIter.next() !in wornSet) {
                visIter.remove()
                changed = true
            }
        }
        val layoutIter = layouts.keys.iterator()
        while (layoutIter.hasNext()) {
            if (layoutIter.next() !in wornSet) {
                layoutIter.remove()
            }
        }
        manuallyHiddenIds.retainAll(wornSet)

        if (activeEditHudId != null && activeEditHudId !in wornSet) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }

        for (id in orderedWorn) {
            if (id !in lastWornIds && id !in manuallyHiddenIds) {
                if (visible.add(id)) {
                    changed = true
                }
            }
        }

        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }

        if (visible.isEmpty() && hudEditMode) {
            hudEditMode = false
        }

        lastWornIds = wornSet
        wornHudIds = orderedWorn
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    fun setVisible(id: Long, show: Boolean): Boolean = synchronized(lock) {
        val changed = if (show) {
            manuallyHiddenIds.remove(id)
            val added = visible.add(id)
            if (activeEditHudId == null) activeEditHudId = id
            added
        } else {
            manuallyHiddenIds.add(id)
            val removed = visible.remove(id)
            if (visible.isEmpty()) hudEditMode = false
            removed
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    fun toggleVisible(id: Long): Boolean = synchronized(lock) {
        setVisible(id, id !in visible)
    }

    fun showAll(wornIds: List<Long>): Boolean = synchronized(lock) {
        var changed = false
        for (id in wornIds) {
            manuallyHiddenIds.remove(id)
            if (visible.add(id)) changed = true
        }
        if (activeEditHudId == null && visible.isNotEmpty()) {
            activeEditHudId = visible.lastOrNull()
            changed = true
        }
        if (changed) {
            visibleHudIds = visible.toList()
            stateRevision++
        }
        changed
    }

    fun hideAll(): Boolean = synchronized(lock) {
        manuallyHiddenIds.addAll(lastWornIds)
        manuallyHiddenIds.addAll(visible)
        hudEditMode = false
        if (visible.isEmpty() && activeEditHudId == null) return false
        visible.clear()
        visibleHudIds = emptyList()
        stateRevision++
        true
    }

    /** Select [id] as the active edit target without changing its visibility. */
    fun selectActiveEditHud(id: Long?) = synchronized(lock) {
        if (activeEditHudId != id) {
            activeEditHudId = id
            stateRevision++
        }
    }

    /** Ensure [id] is visible and select it as the active HUD for layout edits. */
    fun focusForEdit(id: Long) = synchronized(lock) {
        manuallyHiddenIds.remove(id)
        val added = visible.add(id)
        val activeChanged = activeEditHudId != id
        activeEditHudId = id
        if (added) {
            visibleHudIds = visible.toList()
        }
        if (added || activeChanged) {
            stateRevision++
        }
    }

    /** Legacy single-HUD selector: shows [rootLocalId], focuses it, and resets its transform. */
    fun select(rootLocalId: Long) = synchronized(lock) {
        manuallyHiddenIds.remove(rootLocalId)
        visible.add(rootLocalId)
        activeEditHudId = rootLocalId
        layouts[rootLocalId] = HudLayoutTransform()
        visibleHudIds = visible.toList()
        if (rootLocalId !in wornHudIds) {
            wornHudIds = (wornHudIds + rootLocalId).distinct()
            lastWornIds = wornHudIds.toHashSet()
        }
        stateRevision++
    }

    fun clear() = synchronized(lock) {
        visible.clear()
        layouts.clear()
        manuallyHiddenIds.clear()
        lastWornIds = emptySet()
        wornHudIds = emptyList()
        visibleHudIds = emptyList()
        activeEditHudId = null
        hudEditMode = false
        stateRevision++
    }

    fun setScale(s: Float, hudId: Long? = null): Unit = synchronized(lock) {
        val target = resolveTargetLocked(hudId) ?: return
        val cur = layouts[target] ?: HudLayoutTransform()
        val next = clampScale(if (s.isFinite()) s else 1f)
        if (next != cur.scale) {
            layouts[target] = cur.copy(scale = next)
            stateRevision++
        }
    }

    fun adjustScale(delta: Float, hudId: Long? = null): Float? = synchronized(lock) {
        val target = resolveTargetLocked(hudId) ?: return null
        val cur = layouts[target] ?: HudLayoutTransform()
        val next = clampScale(cur.scale + delta)
        if (next != cur.scale) {
            layouts[target] = cur.copy(scale = next)
            stateRevision++
        }
        next
    }

    fun setOffset(offsetX: Float, offsetY: Float, hudId: Long? = null): Unit = synchronized(lock) {
        val target = resolveTargetLocked(hudId) ?: return
        val cur = layouts[target] ?: HudLayoutTransform()
        val nextX = if (offsetX.isFinite()) offsetX.coerceIn(-MAX_OFFSET, MAX_OFFSET) else 0f
        val nextY = if (offsetY.isFinite()) offsetY.coerceIn(-MAX_OFFSET, MAX_OFFSET) else 0f
        if (nextX != cur.offsetX || nextY != cur.offsetY) {
            layouts[target] = cur.copy(offsetX = nextX, offsetY = nextY)
            stateRevision++
        }
    }

    fun pan(dx: Float, dy: Float, hudId: Long? = null): Unit = synchronized(lock) {
        val target = resolveTargetLocked(hudId) ?: return
        val cur = layouts[target] ?: HudLayoutTransform()
        val nextX = (cur.offsetX + dx).coerceIn(-MAX_OFFSET, MAX_OFFSET)
        val nextY = (cur.offsetY + dy).coerceIn(-MAX_OFFSET, MAX_OFFSET)
        if (nextX != cur.offsetX || nextY != cur.offsetY) {
            layouts[target] = cur.copy(offsetX = nextX, offsetY = nextY)
            stateRevision++
        }
    }

    fun resetTransform(hudId: Long? = null): Unit = synchronized(lock) {
        val target = resolveTargetLocked(hudId) ?: return
        val defaultTransform = HudLayoutTransform()
        val prev = layouts[target] ?: defaultTransform
        layouts[target] = defaultTransform
        if (prev != defaultTransform) {
            stateRevision++
        }
    }

    companion object {
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 1.9f
        const val MAX_OFFSET = 1.5f
        fun clampScale(s: Float): Float = s.coerceIn(MIN_SCALE, MAX_SCALE)
    }
}

/**
 * A real per-face HUD pick (contract §6): the picked prim's local id,
 * its FaceIndex, raw barycentric UV, TE-transformed ST coordinates,
 * and HUD-space surface normal and binormal.
 * A touch is only ever sent from one of these — never fabricated.
 */
data class HudPickResult(
    val localId: Long,
    val faceIndex: Int,
    val u: Float,
    val v: Float,
    val s: Float,
    val t: Float,
    val normal: Vec3 = Vec3.ZERO,
    val binormal: Vec3 = Vec3.ZERO,
)

/**
 * Pure CPU ray-vs-triangle picker for HUD linksets, modeled on Linkpoint
 * Android's `HudLayout.pickRay` and `HudLayout.pick` (two-sided
 * Möller-Trumbore). Runs on demand during pointer presses and a11y
 * activations only — never per frame. Never fabricates picks when a ray
 * misses or when a mesh/sculpt asset is still downloading (`facesFor`
 * returns null).
 */
object HudPicker {

    /** One visible HUD layer for multi-HUD front-to-back hit-testing, overlay drawing, and a11y projection. */
    data class HudPickLayer(
        val rootLocalId: Long,
        val point: AttachmentPoint,
        val members: List<SimObject>,
        val bounds: Hud.HudBounds,
        val fit: Hud.HudFit,
        val transforms: Map<Long, Pair<Vec3, Quat>>? = null,
        val hudModel: Mat4? = null,
        val screenRect: Hud.HudScreenRect? = null,
        val primAabbs: Map<Long, Hud.HudPrimAabb>? = null,
    )

    /** Result of hit-testing a stack of visible HUD layers. */
    data class HudMultiPickResult(
        val rootLocalId: Long,
        val point: AttachmentPoint,
        val pick: HudPickResult,
    )

    /**
     * Default CPU face supply for headless/parametric picking: returns
     * `PrimVolume.build(o.params).faces` for parametric prims and `null`
     * for sculpt/mesh prims (which require the renderer's fetched asset
     * cache — never fabricate geometry while downloading).
     */
    fun defaultFacesFor(o: SimObject): List<MeshFace>? {
        if (o.isAvatar || o.pcode != PCode.PRIM) return null
        if (o.sculpt != null) return null
        return PrimVolume.build(o.params).faces
    }

    /**
     * Invert [Hud.orthoProjection] and [Hud.HudFit] analytically to build
     * a pick ray `(origin, dir)` in linkset-local HUD space for pixel
     * `([touchX], [touchY])` in a `([viewportW] x [viewportH])` viewport.
     * Origin sits one unit in front of `bounds.min.x`; direction is `+x`.
     */
    fun pickRay(
        bounds: Hud.HudBounds,
        fit: Hud.HudFit,
        viewportW: Int,
        viewportH: Int,
        touchX: Int,
        touchY: Int,
    ): Pair<Vec3, Vec3>? {
        if (viewportW <= 0 || viewportH <= 0) return null
        val s = fit.scaleYZ
        if (!s.isFinite() || abs(s) < 1e-6f) return null
        val safeAspect = (viewportW.toFloat() / viewportH.toFloat()).coerceAtLeast(0.1f)
        val ndcX = 2f * touchX.toFloat() / viewportW.toFloat() - 1f
        val ndcY = 1f - 2f * touchY.toFloat() / viewportH.toFloat()
        val viewX = ndcX * safeAspect
        val viewY = ndcY
        val y = -(viewX - fit.anchorViewX) / s - fit.translate.y
        val z = (viewY - fit.anchorViewY) / s - fit.translate.z
        return Vec3(bounds.min.x - 1f, y, z) to Vec3(1f, 0f, 0f)
    }

    /**
     * TextureEntry UV → ST transform: rotate about `(0.5, 0.5)`, scale by
     * `repeatU`/`repeatV`, then re-centre and add `offsetU`/`offsetV`.
     */
    fun teTransform(u: Float, v: Float, app: FaceAppearance?): Pair<Float, Float> {
        if (app == null) return u to v
        val cu = u - 0.5f
        val cv = v - 0.5f
        val cs = cos(app.rotation)
        val sn = sin(app.rotation)
        val stS = (cu * cs - cv * sn) * app.repeatU + 0.5f + app.offsetU
        val stT = (cu * sn + cv * cs) * app.repeatV + 0.5f + app.offsetV
        return stS to stT
    }

    /**
     * Hit-test all visible HUD layers in front-to-back order
     * (`layersBackToFront.asReversed()`), returning the first hit.
     */
    fun pickMulti(
        layersBackToFront: List<HudPickLayer>,
        viewportW: Int,
        viewportH: Int,
        touchX: Int,
        touchY: Int,
        facesFor: (SimObject) -> List<MeshFace>? = { defaultFacesFor(it) },
        useScreenRect: Boolean = false,
    ): HudMultiPickResult? {
        if (layersBackToFront.isEmpty() || viewportW <= 0 || viewportH <= 0) return null
        for (layer in layersBackToFront.asReversed()) {
            if (useScreenRect) {
                val rect = layer.screenRect
                if (rect != null && !rect.contains(touchX, touchY)) continue
            }
            val hit = pick(
                members = layer.members,
                bounds = layer.bounds,
                fit = layer.fit,
                viewportW = viewportW,
                viewportH = viewportH,
                touchX = touchX,
                touchY = touchY,
                facesFor = facesFor,
                transforms = layer.transforms,
                primAabbs = layer.primAabbs,
            )
            if (hit != null) return HudMultiPickResult(layer.rootLocalId, layer.point, hit)
        }
        return null
    }

    /**
     * Ray-pick a single HUD linkset at pixel `([touchX], [touchY])`.
     * Performs a 2D linkset bounds check and per-prim slab ray-AABB
     * culling before running two-sided Möller-Trumbore intersection with
     * primitive float arithmetic (zero per-triangle `Vec3` or `Triple`
     * allocations); the front-most hit (smallest depth along `+x`) wins.
     * When [targetLocalId] is non-null, full linkset transforms are still
     * resolved from [members] (preserving child parent chains), but only
     * the matching prim's triangles are tested. Returns null on miss or
     * when no geometry is ready.
     */
    fun pick(
        members: List<SimObject>,
        bounds: Hud.HudBounds,
        fit: Hud.HudFit,
        viewportW: Int,
        viewportH: Int,
        touchX: Int,
        touchY: Int,
        facesFor: (SimObject) -> List<MeshFace>? = { defaultFacesFor(it) },
        targetLocalId: Long? = null,
        transforms: Map<Long, Pair<Vec3, Quat>>? = null,
        primAabbs: Map<Long, Hud.HudPrimAabb>? = null,
    ): HudPickResult? {
        if (members.isEmpty() || viewportW <= 0 || viewportH <= 0) return null
        val fitScale = fit.scaleYZ
        if (!fitScale.isFinite() || abs(fitScale) < 1e-6f) return null
        val safeAspect = (viewportW.toFloat() / viewportH.toFloat()).coerceAtLeast(0.1f)
        val ndcX = 2f * touchX.toFloat() / viewportW.toFloat() - 1f
        val ndcY = 1f - 2f * touchY.toFloat() / viewportH.toFloat()
        val viewX = ndcX * safeAspect
        val viewY = ndcY
        val origX = bounds.min.x - 1f
        val origY = -(viewX - fit.anchorViewX) / fitScale - fit.translate.y
        val origZ = (viewY - fit.anchorViewY) / fitScale - fit.translate.z

        // Fast 2D linkset bounds rejection before resolving transforms or touching any prim.
        val boundsEps = 1e-4f
        if (origY < bounds.min.y - boundsEps || origY > bounds.max.y + boundsEps ||
            origZ < bounds.min.z - boundsEps || origZ > bounds.max.z + boundsEps
        ) {
            return null
        }

        val resolvedTransforms = transforms ?: Hud.linksetTransforms(members)
        var bestDepth = Float.POSITIVE_INFINITY
        var bestPrim: SimObject? = null
        var bestFace: MeshFace? = null
        var bestI0 = 0
        var bestI1 = 0
        var bestI2 = 0
        var bestBu = 0f
        var bestBv = 0f
        var bestSx = 1f
        var bestSy = 1f
        var bestSz = 1f
        var bestRot: Quat? = null

        for (prim in members) {
            if (targetLocalId != null && prim.localId != targetLocalId) continue
            val primTransform = resolvedTransforms[prim.localId] ?: continue
            val primPos = primTransform.first
            val primRot = primTransform.second

            // Per-prim slab ray-AABB test in linkset space (ray direction is +x).
            val cachedAabb = primAabbs?.get(prim.localId)
            val aMinX: Float
            val aMinY: Float
            val aMinZ: Float
            val aMaxX: Float
            val aMaxY: Float
            val aMaxZ: Float
            if (cachedAabb != null) {
                aMinX = cachedAabb.minX
                aMinY = cachedAabb.minY
                aMinZ = cachedAabb.minZ
                aMaxX = cachedAabb.maxX
                aMaxY = cachedAabb.maxY
                aMaxZ = cachedAabb.maxZ
            } else {
                val hx = abs(prim.scale.x) * 0.5f
                val hy = abs(prim.scale.y) * 0.5f
                val hz = abs(prim.scale.z) * 0.5f
                val qx = primRot.x
                val qy = primRot.y
                val qz = primRot.z
                val qw = primRot.w
                val xx = qx * qx
                val yy = qy * qy
                val zz = qz * qz
                val xy = qx * qy
                val xz = qx * qz
                val yz = qy * qz
                val wx = qw * qx
                val wy = qw * qy
                val wz = qw * qz
                val ex = abs(1f - 2f * (yy + zz)) * hx + abs(2f * (xy - wz)) * hy + abs(2f * (xz + wy)) * hz
                val ey = abs(2f * (xy + wz)) * hx + abs(1f - 2f * (xx + zz)) * hy + abs(2f * (yz - wx)) * hz
                val ez = abs(2f * (xz - wy)) * hx + abs(2f * (yz + wx)) * hy + abs(1f - 2f * (xx + yy)) * hz
                aMinX = primPos.x - ex
                aMaxX = primPos.x + ex
                aMinY = primPos.y - ey
                aMaxY = primPos.y + ey
                aMinZ = primPos.z - ez
                aMaxZ = primPos.z + ez
            }
            if (!rayIntersectsAabb(
                    origX = origX, origY = origY, origZ = origZ,
                    dirX = 1f, dirY = 0f, dirZ = 0f,
                    minX = aMinX, minY = aMinY, minZ = aMinZ,
                    maxX = aMaxX, maxY = aMaxY, maxZ = aMaxZ,
                    maxT = bestDepth,
                    eps = boundsEps,
                )
            ) {
                continue
            }

            val faces = facesFor(prim) ?: continue
            if (faces.isEmpty()) continue

            // Transform ray into prim-local unit space using scalar math.
            val rqx = primRot.x
            val rqy = primRot.y
            val rqz = primRot.z
            val rqw = primRot.w
            val normSq = rqx * rqx + rqy * rqy + rqz * rqz + rqw * rqw
            val iqx: Float
            val iqy: Float
            val iqz: Float
            val iqw: Float
            if (normSq > 1e-12f) {
                val invN = 1f / normSq
                iqx = -rqx * invN
                iqy = -rqy * invN
                iqz = -rqz * invN
                iqw = rqw * invN
            } else {
                iqx = 0f
                iqy = 0f
                iqz = 0f
                iqw = 1f
            }

            val relX = origX - primPos.x
            val relY = origY - primPos.y
            val relZ = origZ - primPos.z
            val otx = 2f * (iqy * relZ - iqz * relY)
            val oty = 2f * (iqz * relX - iqx * relZ)
            val otz = 2f * (iqx * relY - iqy * relX)
            val lox = relX + iqw * otx + (iqy * otz - iqz * oty)
            val loy = relY + iqw * oty + (iqz * otx - iqx * otz)
            val loz = relZ + iqw * otz + (iqx * oty - iqy * otx)

            // Rotate dir = (1, 0, 0) by invRot:
            val ldx = 1f - 2f * (iqy * iqy + iqz * iqz)
            val ldy = 2f * (iqx * iqy + iqw * iqz)
            val ldz = 2f * (iqx * iqz - iqw * iqy)

            val sx = safeScaleAxis(prim.scale.x)
            val sy = safeScaleAxis(prim.scale.y)
            val sz = safeScaleAxis(prim.scale.z)
            val invSx = 1f / sx
            val invSy = 1f / sy
            val invSz = 1f / sz
            val ox = lox * invSx
            val oy = loy * invSy
            val oz = loz * invSz
            val dx = ldx * invSx
            val dy = ldy * invSy
            val dz = ldz * invSz

            for (face in faces) {
                val pos = face.positions
                val idx = face.indices
                val posLen = pos.size
                val idxLen = idx.size
                var i = 0
                while (i + 2 < idxLen) {
                    val i0 = idx[i]
                    val i1 = idx[i + 1]
                    val i2 = idx[i + 2]
                    val a = i0 * 3
                    val b = i1 * 3
                    val c = i2 * 3
                    if (a >= 0 && b >= 0 && c >= 0 && a + 2 < posLen && b + 2 < posLen && c + 2 < posLen) {
                        val v0x = pos[a]
                        val v0y = pos[a + 1]
                        val v0z = pos[a + 2]
                        val e1x = pos[b] - v0x
                        val e1y = pos[b + 1] - v0y
                        val e1z = pos[b + 2] - v0z
                        val e2x = pos[c] - v0x
                        val e2y = pos[c + 1] - v0y
                        val e2z = pos[c + 2] - v0z
                        val px = dy * e2z - dz * e2y
                        val py = dz * e2x - dx * e2z
                        val pz = dx * e2y - dy * e2x
                        val det = e1x * px + e1y * py + e1z * pz
                        if (abs(det) >= 1e-9f) {
                            val invDet = 1f / det
                            val tx = ox - v0x
                            val ty = oy - v0y
                            val tz = oz - v0z
                            val bu = (tx * px + ty * py + tz * pz) * invDet
                            if (bu >= -1e-6f && bu <= 1f + 1e-6f) {
                                val qx = ty * e1z - tz * e1y
                                val qy = tz * e1x - tx * e1z
                                val qz = tx * e1y - ty * e1x
                                val bv = (dx * qx + dy * qy + dz * qz) * invDet
                                if (bv >= -1e-6f && bu + bv <= 1f + 1e-6f) {
                                    val tHit = (e2x * qx + e2y * qy + e2z * qz) * invDet
                                    if (tHit >= 0f) {
                                        val lx = (ox + dx * tHit) * sx
                                        val ly = (oy + dy * tHit) * sy
                                        val lz = (oz + dz * tHit) * sz
                                        val rtx = 2f * (rqy * lz - rqz * ly)
                                        val rty = 2f * (rqz * lx - rqx * lz)
                                        val rtz = 2f * (rqx * ly - rqy * lx)
                                        val hudPosX = primPos.x + lx + rqw * rtx + (rqy * rtz - rqz * rty)
                                        val depth = hudPosX - origX
                                        if (depth < bestDepth) {
                                            bestDepth = depth
                                            bestPrim = prim
                                            bestFace = face
                                            bestI0 = i0
                                            bestI1 = i1
                                            bestI2 = i2
                                            bestBu = bu
                                            bestBv = bv
                                            bestSx = sx
                                            bestSy = sy
                                            bestSz = sz
                                            bestRot = primRot
                                        }
                                    }
                                }
                            }
                        }
                    }
                    i += 3
                }
            }
        }

        val hitPrim = bestPrim ?: return null
        val hitFace = bestFace ?: return null
        val hitRot = bestRot ?: return null
        val w0 = 1f - bestBu - bestBv
        val uvs = hitFace.uvs
        val uv0 = bestI0 * 2
        val uv1 = bestI1 * 2
        val uv2 = bestI2 * 2
        val u: Float
        val v: Float
        if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 &&
            uv0 + 1 < uvs.size && uv1 + 1 < uvs.size && uv2 + 1 < uvs.size
        ) {
            u = w0 * uvs[uv0] + bestBu * uvs[uv1] + bestBv * uvs[uv2]
            v = w0 * uvs[uv0 + 1] + bestBu * uvs[uv1 + 1] + bestBv * uvs[uv2 + 1]
        } else {
            u = bestBu.coerceIn(0f, 1f)
            v = bestBv.coerceIn(0f, 1f)
        }
        val (stS, stT) = teTransform(u, v, hitPrim.textures?.face(hitFace.faceIndex))
        val (localNormal, localBinormal) = computeTriangleSurfaceFrame(
            face = hitFace,
            i0 = bestI0, i1 = bestI1, i2 = bestI2,
            w0 = w0, bu = bestBu, bv = bestBv,
            sx = bestSx, sy = bestSy, sz = bestSz,
        )
        val hudNormal = if (localNormal != Vec3.ZERO) {
            normalizeOrZero(hitRot.rotate(localNormal))
        } else Vec3.ZERO
        val hudBinormal = if (localBinormal != Vec3.ZERO) {
            normalizeOrZero(hitRot.rotate(localBinormal))
        } else Vec3.ZERO

        return HudPickResult(
            localId = hitPrim.localId,
            faceIndex = hitFace.faceIndex,
            u = u,
            v = v,
            s = stS,
            t = stT,
            normal = hudNormal,
            binormal = hudBinormal,
        )
    }

    /** Scalar slab ray-AABB intersection test for `t in [0, maxT]`. */
    private fun rayIntersectsAabb(
        origX: Float, origY: Float, origZ: Float,
        dirX: Float, dirY: Float, dirZ: Float,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        maxT: Float,
        eps: Float,
    ): Boolean {
        var tMin = 0f
        var tMax = maxT

        if (abs(dirX) < 1e-9f) {
            if (origX < minX - eps || origX > maxX + eps) return false
        } else {
            val inv = 1f / dirX
            val t0 = (minX - eps - origX) * inv
            val t1 = (maxX + eps - origX) * inv
            val lo = min(t0, t1)
            val hi = max(t0, t1)
            if (lo > tMin) tMin = lo
            if (hi < tMax) tMax = hi
            if (tMax < tMin) return false
        }

        if (abs(dirY) < 1e-9f) {
            if (origY < minY - eps || origY > maxY + eps) return false
        } else {
            val inv = 1f / dirY
            val t0 = (minY - eps - origY) * inv
            val t1 = (maxY + eps - origY) * inv
            val lo = min(t0, t1)
            val hi = max(t0, t1)
            if (lo > tMin) tMin = lo
            if (hi < tMax) tMax = hi
            if (tMax < tMin) return false
        }

        if (abs(dirZ) < 1e-9f) {
            if (origZ < minZ - eps || origZ > maxZ + eps) return false
        } else {
            val inv = 1f / dirZ
            val t0 = (minZ - eps - origZ) * inv
            val t1 = (maxZ + eps - origZ) * inv
            val lo = min(t0, t1)
            val hi = max(t0, t1)
            if (lo > tMin) tMin = lo
            if (hi < tMax) tMax = hi
            if (tMax < tMin) return false
        }

        return tMax >= 0f && tMin <= maxT
    }

    private fun safeScaleAxis(s: Float): Float =
        if (!s.isFinite() || abs(s) < 1e-4f) {
            if (s < 0f) -1e-4f else 1e-4f
        } else s

    private fun normalizeOrZero(v: Vec3, eps: Float = 1e-6f): Vec3 {
        val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return if (len > eps) Vec3(v.x / len, v.y / len, v.z / len) else Vec3.ZERO
    }

    /**
     * Compute unit surface `(normal, binormal)` in scaled local space for triangle
     * `(i0, i1, i2)` with barycentric weights `(w0, bu, bv)` and prim scale `(sx, sy, sz)`.
     */
    private fun computeTriangleSurfaceFrame(
        face: MeshFace,
        i0: Int, i1: Int, i2: Int,
        w0: Float, bu: Float, bv: Float,
        sx: Float, sy: Float, sz: Float,
    ): Pair<Vec3, Vec3> {
        val pos = face.positions
        val a = i0 * 3
        val b = i1 * 3
        val c = i2 * 3
        val e1 = Vec3(
            (pos[b] - pos[a]) * sx,
            (pos[b + 1] - pos[a + 1]) * sy,
            (pos[b + 2] - pos[a + 2]) * sz,
        )
        val e2 = Vec3(
            (pos[c] - pos[a]) * sx,
            (pos[c + 1] - pos[a + 1]) * sy,
            (pos[c + 2] - pos[a + 2]) * sz,
        )

        val norms = face.normals
        val hasVertexNormals = a >= 0 && b >= 0 && c >= 0 &&
            a + 2 < norms.size && b + 2 < norms.size && c + 2 < norms.size
        val interpNormal = if (hasVertexNormals) {
            val nx = (w0 * norms[a] + bu * norms[b] + bv * norms[c]) / sx
            val ny = (w0 * norms[a + 1] + bu * norms[b + 1] + bv * norms[c + 1]) / sy
            val nz = (w0 * norms[a + 2] + bu * norms[b + 2] + bv * norms[c + 2]) / sz
            normalizeOrZero(Vec3(nx, ny, nz))
        } else Vec3.ZERO

        val normal = if (interpNormal != Vec3.ZERO) interpNormal else normalizeOrZero(e1.cross(e2))
        if (normal == Vec3.ZERO) return Vec3.ZERO to Vec3.ZERO

        val uvs = face.uvs
        val uv0 = i0 * 2
        val uv1 = i1 * 2
        val uv2 = i2 * 2
        var binormal = Vec3.ZERO
        if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 &&
            uv0 + 1 < uvs.size && uv1 + 1 < uvs.size && uv2 + 1 < uvs.size
        ) {
            val du1 = uvs[uv1] - uvs[uv0]
            val dv1 = uvs[uv1 + 1] - uvs[uv0 + 1]
            val du2 = uvs[uv2] - uvs[uv0]
            val dv2 = uvs[uv2 + 1] - uvs[uv0 + 1]
            val detUv = du1 * dv2 - du2 * dv1
            if (abs(detUv) > 1e-8f) {
                val invDetUv = 1f / detUv
                val rawB = Vec3(
                    (du1 * e2.x - du2 * e1.x) * invDetUv,
                    (du1 * e2.y - du2 * e1.y) * invDetUv,
                    (du1 * e2.z - du2 * e1.z) * invDetUv,
                )
                val orthoB = rawB - normal * rawB.dot(normal)
                binormal = normalizeOrZero(orthoB)
            }
        }
        if (binormal == Vec3.ZERO) {
            val ref = if (abs(normal.z) < 0.9f) Vec3(0f, 0f, 1f) else Vec3(0f, 1f, 0f)
            binormal = normalizeOrZero(ref - normal * ref.dot(normal))
        }
        return normal to binormal
    }
}
