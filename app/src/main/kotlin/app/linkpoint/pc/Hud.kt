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

    /**
     * Linkset bounds (contract §5): matrix-stack walk over the prims —
     * per prim translate by position, multiply rotation (root's own
     * transform included) — transforming each prim's ±scale/2 box
     * corners and accumulating min/max. Null for an empty linkset.
     */
    fun linksetBounds(members: List<SimObject>): HudBounds? {
        if (members.isEmpty()) return null
        val transforms = linksetTransforms(members)
        var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY; var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
        for (o in members) {
            val (pos, rot) = transforms[o.localId] ?: continue
            val hx = abs(o.scale.x) / 2f; val hy = abs(o.scale.y) / 2f; val hz = abs(o.scale.z) / 2f
            for (sx in floatArrayOf(-hx, hx)) for (sy in floatArrayOf(-hy, hy)) for (sz in floatArrayOf(-hz, hz)) {
                val c = pos + rot.rotate(Vec3(sx, sy, sz))
                if (c.x < minX) minX = c.x; if (c.x > maxX) maxX = c.x
                if (c.y < minY) minY = c.y; if (c.y > maxY) maxY = c.y
                if (c.z < minZ) minZ = c.z; if (c.z > maxZ) maxZ = c.z
            }
        }
        if (minX == Float.POSITIVE_INFINITY) return null
        return HudBounds(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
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

    /** One visible HUD layer for multi-HUD front-to-back hit-testing and a11y projection. */
    data class HudPickLayer(
        val rootLocalId: Long,
        val point: AttachmentPoint,
        val members: List<SimObject>,
        val bounds: Hud.HudBounds,
        val fit: Hud.HudFit,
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
    ): HudMultiPickResult? {
        if (layersBackToFront.isEmpty() || viewportW <= 0 || viewportH <= 0) return null
        for (layer in layersBackToFront.asReversed()) {
            val hit = pick(layer.members, layer.bounds, layer.fit, viewportW, viewportH, touchX, touchY, facesFor)
            if (hit != null) return HudMultiPickResult(layer.rootLocalId, layer.point, hit)
        }
        return null
    }

    /**
     * Ray-pick a single HUD linkset at pixel `([touchX], [touchY])`.
     * Uses two-sided Möller-Trumbore intersection over every prim's CPU
     * faces supplied by [facesFor]; the front-most hit (smallest depth
     * along `+x`) wins. When [targetLocalId] is non-null, full linkset
     * transforms are still resolved from [members] (preserving child
     * parent chains), but only the matching prim's triangles are tested.
     * Returns null on miss or when no geometry is ready.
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
    ): HudPickResult? {
        if (members.isEmpty()) return null
        val (origin, dir) = pickRay(bounds, fit, viewportW, viewportH, touchX, touchY) ?: return null
        val transforms = Hud.linksetTransforms(members)
        var best: HudPickResult? = null
        var bestDepth = Float.POSITIVE_INFINITY

        for (prim in members) {
            if (targetLocalId != null && prim.localId != targetLocalId) continue
            val (primPos, primRot) = transforms[prim.localId] ?: continue
            val faces = facesFor(prim) ?: continue
            if (faces.isEmpty()) continue

            val rel = origin - primPos
            val invRot = primRot.inversed()
            val lo = invRot.rotate(rel)
            val ld = invRot.rotate(dir)
            val sx = safeScaleAxis(prim.scale.x)
            val sy = safeScaleAxis(prim.scale.y)
            val sz = safeScaleAxis(prim.scale.z)
            val o = Vec3(lo.x / sx, lo.y / sy, lo.z / sz)
            val d = Vec3(ld.x / sx, ld.y / sy, ld.z / sz)

            for (face in faces) {
                val pos = face.positions
                val uvs = face.uvs
                val idx = face.indices
                var i = 0
                while (i + 2 < idx.size) {
                    val i0 = idx[i]
                    val i1 = idx[i + 1]
                    val i2 = idx[i + 2]
                    val a = i0 * 3
                    val b = i1 * 3
                    val c = i2 * 3
                    if (a >= 0 && b >= 0 && c >= 0 && a + 2 < pos.size && b + 2 < pos.size && c + 2 < pos.size) {
                        val v0 = Vec3(pos[a], pos[a + 1], pos[a + 2])
                        val v1 = Vec3(pos[b], pos[b + 1], pos[b + 2])
                        val v2 = Vec3(pos[c], pos[c + 1], pos[c + 2])
                        val hit = rayTriangle(o, d, v0, v1, v2)
                        if (hit != null) {
                            val (tHit, bu, bv) = hit
                            val local = o + d * tHit
                            val hudPos = primPos + primRot.rotate(Vec3(local.x * sx, local.y * sy, local.z * sz))
                            val depth = hudPos.x - origin.x
                            if (depth < bestDepth) {
                                val w0 = 1f - bu - bv
                                val uv0 = i0 * 2
                                val uv1 = i1 * 2
                                val uv2 = i2 * 2
                                val u: Float
                                val v: Float
                                if (uv0 >= 0 && uv1 >= 0 && uv2 >= 0 &&
                                    uv0 + 1 < uvs.size && uv1 + 1 < uvs.size && uv2 + 1 < uvs.size
                                ) {
                                    u = w0 * uvs[uv0] + bu * uvs[uv1] + bv * uvs[uv2]
                                    v = w0 * uvs[uv0 + 1] + bu * uvs[uv1 + 1] + bv * uvs[uv2 + 1]
                                } else {
                                    u = bu.coerceIn(0f, 1f)
                                    v = bv.coerceIn(0f, 1f)
                                }
                                val (stS, stT) = teTransform(u, v, prim.textures?.face(face.faceIndex))
                                val (localNormal, localBinormal) = computeTriangleSurfaceFrame(
                                    face = face,
                                    i0 = i0, i1 = i1, i2 = i2,
                                    w0 = w0, bu = bu, bv = bv,
                                    sx = sx, sy = sy, sz = sz,
                                )
                                val hudNormal = if (localNormal != Vec3.ZERO) {
                                    normalizeOrZero(primRot.rotate(localNormal))
                                } else Vec3.ZERO
                                val hudBinormal = if (localBinormal != Vec3.ZERO) {
                                    normalizeOrZero(primRot.rotate(localBinormal))
                                } else Vec3.ZERO

                                bestDepth = depth
                                best = HudPickResult(
                                    localId = prim.localId,
                                    faceIndex = face.faceIndex,
                                    u = u,
                                    v = v,
                                    s = stS,
                                    t = stT,
                                    normal = hudNormal,
                                    binormal = hudBinormal,
                                )
                            }
                        }
                    }
                    i += 3
                }
            }
        }
        return best
    }

    private fun safeScaleAxis(s: Float): Float =
        if (!s.isFinite() || abs(s) < 1e-4f) {
            if (s < 0f) -1e-4f else 1e-4f
        } else s

    private fun normalizeOrZero(v: Vec3, eps: Float = 1e-6f): Vec3 {
        val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return if (len > eps) Vec3(v.x / len, v.y / len, v.z / len) else Vec3.ZERO
    }

    /** Two-sided Möller-Trumbore ray-triangle test; returns `(t, barycentricU, barycentricV)` or null. */
    private fun rayTriangle(o: Vec3, d: Vec3, v0: Vec3, v1: Vec3, v2: Vec3): Triple<Float, Float, Float>? {
        val e1 = v1 - v0
        val e2 = v2 - v0
        val p = d.cross(e2)
        val det = e1.dot(p)
        if (abs(det) < 1e-9f) return null
        val invDet = 1f / det
        val tvec = o - v0
        val u = tvec.dot(p) * invDet
        if (u < -1e-6f || u > 1f + 1e-6f) return null
        val q = tvec.cross(e1)
        val v = d.dot(q) * invDet
        if (v < -1e-6f || u + v > 1f + 1e-6f) return null
        val t = e2.dot(q) * invDet
        if (t < 0f) return null
        return Triple(t, u, v)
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
