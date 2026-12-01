package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlin.math.abs
import kotlin.math.max

/**
 * HUD support for the bridge app (HUD contract, Joe's Dec 1, 2026
 * directive — Linkpoint HUDs behave the way Lumiya's do; see
 * HUD-CONTRACT.md in the Linkpoint goal's hidden_files). This file is
 * the pure half: point decode, display state, linkset bounds + fit
 * math, touch conversion, the world/HUD separation filter, and the
 * grab/degrab send against a pick result. No GL and no Swing here —
 * the selftest exercises everything except the send directly.
 *
 * WIRED vs STUBBED (honest split, HUD-PC-SPEC §5):
 *  - WIRED: separation, display state, fit math, the renderer's
 *    overlay pass, the "Show HUD Attachments" gate, hit-test-before-
 *    drag routing in View3DPanel, touch conversion, and the
 *    ObjectGrab/ObjectDeGrab send ([sendHudTouch]).
 *  - STUBBED: the ray-vs-face intersection itself ([HudPicker.pick]
 *    returns null). The bridge has per-face geometry but no CPU-side
 *    triangle picker, and a touch without a real FaceIndex + ST is a
 *    contract violation — so until a picker lands, no touch is ever
 *    sent. Never fabricate a FaceIndex/ST here.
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
    data class HudFit(val scaleYZ: Float, val translate: Vec3) {
        /** A linkset-local point under the fit, still in SL axes (before the §4 screen map). */
        fun apply(p: Vec3): Vec3 = Vec3(
            p.x + translate.x,
            (p.y + translate.y) * scaleYZ,
            (p.z + translate.z) * scaleYZ,
        )

        /** A linkset-local point mapped to screen/NDC space: SL (x, y, z) → screen (−y, z, −x). */
        fun toScreen(p: Vec3): Vec3 {
            val f = apply(p)
            return Vec3(-f.y, f.z, -f.x)
        }

        /**
         * The full model matrix (linkset-local → NDC) for the overlay
         * pass: AxisMap · Scale(1, s, s) · Translate, matching [apply]
         * + [toScreen] exactly (and Android's HudLayout.fitMatrix).
         */
        fun modelMatrix(): Mat4 {
            val s = scaleYZ
            val t = translate
            val m = Mat4()
            // Columns are the images of the basis vectors under
            // (x, y, z) → (−s·(y + ty), s·(z + tz), −(x + tx)).
            m.m[0] = 0f; m.m[1] = 0f; m.m[2] = -1f; m.m[3] = 0f // e_x → (0, 0, −1)
            m.m[4] = -s; m.m[5] = 0f; m.m[6] = 0f; m.m[7] = 0f // e_y → (−s, 0, 0)
            m.m[8] = 0f; m.m[9] = s; m.m[10] = 0f; m.m[11] = 0f // e_z → (0, s, 0)
            m.m[12] = -s * t.y; m.m[13] = s * t.z; m.m[14] = -t.x; m.m[15] = 1f
            return m
        }
    }

    /** Compute the §5 fit of [bounds] under [state]'s pan/zoom. */
    fun fit(bounds: HudBounds, state: HudDisplayState): HudFit {
        val size = bounds.size
        val s = if (size > 0.001f) state.scale / size else 1f
        return HudFit(
            scaleYZ = s,
            translate = Vec3(
                -bounds.min.x,
                -bounds.centreY + state.offsetX,
                -bounds.centreZ + state.offsetY,
            ),
        )
    }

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
     * (u, v, 0), STCoord = (s, t, 0), Normal/Binormal zero, GrabOffset
     * zero — as ObjectGrab (Low 117) then ObjectDeGrab (Low 119), via
     * the base session's touch verb (which builds exactly that pair).
     * The picked object is recorded on [state] (the bridge has no
     * inspector UI yet; contract §6 allows recording the selection in
     * session state, stated plainly).
     */
    fun sendHudTouch(
        session: ViewerSession, state: HudDisplayState, pick: HudPickResult,
        point: AttachmentPoint, viewportW: Int, touchX: Int, touchY: Int,
    ) {
        val (hx, hy) = hudTouch(point, viewportW, touchX, touchY)
        val surface = Messages.GrabSurfaceInfo(
            uvCoord = floatArrayOf(pick.u, pick.v, 0f),
            stCoord = floatArrayOf(pick.s, pick.t, 0f),
            faceIndex = pick.faceIndex,
            position = floatArrayOf(0f, hx, hy),
            normal = floatArrayOf(0f, 0f, 0f),
            binormal = floatArrayOf(0f, 0f, 0f),
        )
        session.touchObject(pick.localId, surface)
        state.lastTouchedLocalId = pick.localId
    }
}

/**
 * The one displayed HUD (contract §3): a linkset root local id, the
 * user's pan offsets (local units) and zoom scale. Selecting a HUD
 * resets pan to 0 and scale to 1.0; zoom clamps to [0.4, 1.9];
 * detaching the displayed HUD clears the selection.
 */
class HudDisplayState {
    var selectedRootLocalId: Long? = null
        private set
    var offsetX: Float = 0f
    var offsetY: Float = 0f
    var scale: Float = 1f
        private set

    /** The last object a HUD touch was sent to (no inspector UI yet — see Hud.sendHudTouch). */
    var lastTouchedLocalId: Long? = null

    fun select(rootLocalId: Long) {
        selectedRootLocalId = rootLocalId
        offsetX = 0f
        offsetY = 0f
        scale = 1f
    }

    fun clear() {
        selectedRootLocalId = null
        offsetX = 0f
        offsetY = 0f
        scale = 1f
    }

    fun setScale(s: Float) {
        scale = clampScale(s)
    }

    fun pan(dx: Float, dy: Float) {
        offsetX += dx
        offsetY += dy
    }

    companion object {
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 1.9f
        fun clampScale(s: Float): Float = s.coerceIn(MIN_SCALE, MAX_SCALE)
    }
}

/**
 * A real per-face HUD pick (contract §6): the picked prim's local id,
 * its FaceIndex, and the hit's UV + TE-transformed ST coordinates.
 * A touch is only ever sent from one of these — never fabricated.
 */
data class HudPickResult(
    val localId: Long,
    val faceIndex: Int,
    val u: Float,
    val v: Float,
    val s: Float,
    val t: Float,
)

/**
 * STUB — the ray-vs-face intersection does not exist yet (HUD-PC-SPEC
 * §5). The bridge has per-face geometry (SceneRenderer.primFaces /
 * GpuFace.faceIndex) but no CPU-side triangle picker anywhere. The
 * first real implementation should ray-pick the fitted HUD linkset's
 * prim boxes/faces in HUD space for box-path prims, computing
 * FaceIndex + UV from the hit face and ST via the prim's TextureEntry
 * TE transform; mesh/sculpt HUD prims return "no pick" until a mesh
 * picker exists. Until then [pick] returns null and NO touch is ever
 * sent — the View3DPanel hit-test hook treats null as a miss and the
 * press falls through to orbit/drag untouched.
 */
object HudPicker {
    fun pick(
        members: List<SimObject>, bounds: Hud.HudBounds, fit: Hud.HudFit,
        viewportW: Int, viewportH: Int, touchX: Int, touchY: Int,
    ): HudPickResult? = null
}
