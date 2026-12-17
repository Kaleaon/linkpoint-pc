package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A 3D world-space ray with unit [direction]. */
data class PcRay(
    val origin: Vec3,
    val direction: Vec3,
)

/** One pickable world object's oriented bounding box in region coordinates. */
data class PcPickCandidate(
    val localId: Long,
    val fullId: Uuid?,
    val center: Vec3,
    val rotation: Quat,
    val scale: Vec3,
)

/** Nearest ray-vs-OBB hit result in region coordinates. */
data class PcPickHit(
    val localId: Long,
    val fullId: Uuid?,
    val distance: Float,
    val hitPoint: Vec3,
    val objectCenter: Vec3,
)

/**
 * Pure-Kotlin CPU 3D ray-vs-oriented-bounding-box picker (zero OpenGL
 * framebuffers, zero `glReadPixels`, bounded to visible world objects
 * within draw distance).
 */
object PcWorldPicker {
    /** Minimum half-extent (m) so thin prims remain reliably pickable. */
    const val MIN_HALF_EXTENT_M = 0.05f

    /**
     * Unproject AWT canvas coordinates ([screenX], [screenY], top-left origin)
     * into a world-space [PcRay] using the inverse of `projection * view`.
     */
    fun screenPointToRay(
        screenX: Float,
        screenY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        view: Mat4,
        projection: Mat4,
    ): PcRay? {
        if (viewportWidth <= 0 || viewportHeight <= 0) return null
        val ndcX = (2f * screenX / viewportWidth.toFloat()) - 1f
        val ndcY = 1f - (2f * screenY / viewportHeight.toFloat())
        val invVp = (projection * view).inverse() ?: return null
        val nearPoint = invVp.transformProjective(ndcX, ndcY, -1f, 1f) ?: return null
        val farPoint = invVp.transformProjective(ndcX, ndcY, 1f, 1f) ?: return null
        val dirVec = farPoint - nearPoint
        val len = dirVec.length()
        if (len < 1e-6f || !len.isFinite()) return null
        return PcRay(
            origin = nearPoint,
            direction = Vec3(dirVec.x / len, dirVec.y / len, dirVec.z / len),
        )
    }

    /**
     * Ray-vs-OBB intersection using the slab method in the object's local
     * frame (oriented by [rotation], centered at [center], sized by [scale]).
     * Returns the nearest positive hit distance `t <= maxDistance`, or null.
     */
    fun rayIntersectsObb(
        ray: PcRay,
        center: Vec3,
        rotation: Quat,
        scale: Vec3,
        maxDistance: Float,
    ): Float? {
        if (maxDistance <= 0f) return null
        val hx = max(abs(scale.x) * 0.5f, MIN_HALF_EXTENT_M)
        val hy = max(abs(scale.y) * 0.5f, MIN_HALF_EXTENT_M)
        val hz = max(abs(scale.z) * 0.5f, MIN_HALF_EXTENT_M)

        // Quick bounding-sphere reject before quaternion rotation.
        val dx = center.x - ray.origin.x
        val dy = center.y - ray.origin.y
        val dz = center.z - ray.origin.z
        val radiusSq = hx * hx + hy * hy + hz * hz
        val radius = sqrt(radiusSq)
        val distSq = dx * dx + dy * dy + dz * dz
        val maxReach = maxDistance + radius
        if (distSq > maxReach * maxReach) return null
        val proj = dx * ray.direction.x + dy * ray.direction.y + dz * ray.direction.z
        if (proj < -radius) return null
        val perpSq = distSq - proj * proj
        if (perpSq > radiusSq) return null

        // Transform ray into object's local space.
        val invRot = rotation.conjugated()
        val localOrigin = invRot.rotate(ray.origin - center)
        val localDir = invRot.rotate(ray.direction)

        var tMin = 0f
        var tMax = maxDistance

        // X slab
        if (!intersectSlab(localOrigin.x, localDir.x, -hx, hx).let { slab ->
                if (slab == null) return null
                tMin = max(tMin, slab.first)
                tMax = min(tMax, slab.second)
                tMin <= tMax
            }
        ) return null

        // Y slab
        if (!intersectSlab(localOrigin.y, localDir.y, -hy, hy).let { slab ->
                if (slab == null) return null
                tMin = max(tMin, slab.first)
                tMax = min(tMax, slab.second)
                tMin <= tMax
            }
        ) return null

        // Z slab
        if (!intersectSlab(localOrigin.z, localDir.z, -hz, hz).let { slab ->
                if (slab == null) return null
                tMin = max(tMin, slab.first)
                tMax = min(tMax, slab.second)
                tMin <= tMax
            }
        ) return null

        return if (tMin >= 0f && tMin <= maxDistance) tMin else null
    }

    private fun intersectSlab(origin: Float, dir: Float, minBound: Float, maxBound: Float): Pair<Float, Float>? {
        if (abs(dir) < 1e-8f) {
            return if (origin < minBound || origin > maxBound) null else Pair(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)
        }
        val invD = 1f / dir
        var t0 = (minBound - origin) * invD
        var t1 = (maxBound - origin) * invD
        if (t0 > t1) {
            val tmp = t0; t0 = t1; t1 = tmp
        }
        return Pair(t0, t1)
    }

    /** Pick the nearest candidate intersected by [ray] within [maxDistance]. */
    fun pickNearest(
        ray: PcRay,
        candidates: List<PcPickCandidate>,
        maxDistance: Float,
    ): PcPickHit? {
        var bestDist = maxDistance
        var best: PcPickCandidate? = null
        for (c in candidates) {
            val t = rayIntersectsObb(ray, c.center, c.rotation, c.scale, bestDist)
            if (t != null && t < bestDist) {
                bestDist = t
                best = c
            }
        }
        val hit = best ?: return null
        val hitPoint = Vec3(
            ray.origin.x + ray.direction.x * bestDist,
            ray.origin.y + ray.direction.y * bestDist,
            ray.origin.z + ray.direction.z * bestDist,
        )
        return PcPickHit(
            localId = hit.localId,
            fullId = hit.fullId,
            distance = bestDist,
            hitPoint = hitPoint,
            objectCenter = hit.center,
        )
    }

    /**
     * Pick the nearest visible world object in [session.scene] under AWT canvas
     * coordinates ([screenX], [screenY]) within [drawDistanceMeters]. Skips
     * particles, grass, hidden objects, HUD local IDs, and [excludeFullId]
     * (typically the local avatar in Mouselook).
     */
    fun pickFromScene(
        session: ViewerSession,
        screenX: Float,
        screenY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        view: Mat4,
        projection: Mat4,
        drawDistanceMeters: Float,
        hudLocalIds: Set<Long> = emptySet(),
        excludeFullId: Uuid? = null,
    ): PcPickHit? {
        val ray = screenPointToRay(screenX, screenY, viewportWidth, viewportHeight, view, projection)
            ?: return null
        val store = session.scene
        val snapshot = store.snapshot()
        val candidates = ArrayList<PcPickCandidate>(snapshot.size)
        for (o in snapshot) {
            if (o.pcode == PCode.PARTICLE_SYSTEM || o.pcode == PCode.GRASS) continue
            if (o.localId in hudLocalIds) continue
            if (excludeFullId != null && o.fullId == excludeFullId) continue
            if (session.isHidden(o)) continue
            val wt = store.worldTransform(o) ?: continue
            candidates += PcPickCandidate(
                localId = o.localId,
                fullId = o.fullId,
                center = wt.first,
                rotation = wt.second,
                scale = o.scale,
            )
        }
        return pickNearest(ray, candidates, drawDistanceMeters.coerceAtLeast(1f))
    }
}
