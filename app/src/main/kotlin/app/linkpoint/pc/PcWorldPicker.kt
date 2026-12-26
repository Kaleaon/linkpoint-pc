package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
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
 * Uniform 3D spatial grid over [PcPickCandidate] bounding volumes with 3D DDA
 * ray traversal and draw-distance / grid-AABB pre-culling.
 *
 * Objects whose conservative bounding sphere spans more than
 * [MAX_CELLS_PER_OBJECT] cells (e.g., region-wide megaprims) are kept in a
 * separate [oversized] list to prevent cell-insertion blowup while preserving
 * exact hit parity with linear brute-force picking.
 */
class PcPickSpatialGrid private constructor(
    val cellSize: Float,
    private val cells: HashMap<Long, ArrayList<PcPickCandidate>>,
    private val oversized: List<PcPickCandidate>,
    private val minCx: Int,
    private val maxCx: Int,
    private val minCy: Int,
    private val maxCy: Int,
    private val minCz: Int,
    private val maxCz: Int,
    private val gridMinX: Float,
    private val gridMaxX: Float,
    private val gridMinY: Float,
    private val gridMaxY: Float,
    private val gridMinZ: Float,
    private val gridMaxZ: Float,
) {
    /** Number of populated spatial cells in the grid. */
    val cellCount: Int get() = cells.size

    /** Number of oversized candidates stored outside grid cells. */
    val oversizedCount: Int get() = oversized.size

    /**
     * Pick the nearest candidate intersected by [ray] within [maxDistance],
     * traversing only grid cells intersected by the clipped ray segment.
     */
    fun pickNearest(
        ray: PcRay,
        maxDistance: Float,
        filter: ((PcPickCandidate) -> Boolean)? = null,
    ): PcPickHit? {
        if (maxDistance <= 0f || !maxDistance.isFinite()) return null
        var bestDist = maxDistance
        var best: PcPickCandidate? = null

        for (i in 0 until oversized.size) {
            val c = oversized[i]
            if (filter != null && !filter(c)) continue
            val t = PcWorldPicker.rayIntersectsObb(ray, c.center, c.rotation, c.scale, bestDist)
            if (t != null && t < bestDist) {
                bestDist = t
                best = c
            }
        }

        if (cells.isNotEmpty() && bestDist > 0f) {
            val ox = ray.origin.x
            val oy = ray.origin.y
            val oz = ray.origin.z
            val dx = ray.direction.x
            val dy = ray.direction.y
            val dz = ray.direction.z

            var tEnter = 0f
            var tExit = bestDist
            var hitsGrid = true

            if (abs(dx) < SLAB_EPSILON) {
                if (ox < gridMinX || ox > gridMaxX) hitsGrid = false
            } else {
                val invDx = 1f / dx
                var t0 = (gridMinX - ox) * invDx
                var t1 = (gridMaxX - ox) * invDx
                if (t0 > t1) {
                    val tmp = t0
                    t0 = t1
                    t1 = tmp
                }
                if (t0 > tEnter) tEnter = t0
                if (t1 < tExit) tExit = t1
                if (tEnter > tExit) hitsGrid = false
            }

            if (hitsGrid) {
                if (abs(dy) < SLAB_EPSILON) {
                    if (oy < gridMinY || oy > gridMaxY) hitsGrid = false
                } else {
                    val invDy = 1f / dy
                    var t0 = (gridMinY - oy) * invDy
                    var t1 = (gridMaxY - oy) * invDy
                    if (t0 > t1) {
                        val tmp = t0
                        t0 = t1
                        t1 = tmp
                    }
                    if (t0 > tEnter) tEnter = t0
                    if (t1 < tExit) tExit = t1
                    if (tEnter > tExit) hitsGrid = false
                }
            }

            if (hitsGrid) {
                if (abs(dz) < SLAB_EPSILON) {
                    if (oz < gridMinZ || oz > gridMaxZ) hitsGrid = false
                } else {
                    val invDz = 1f / dz
                    var t0 = (gridMinZ - oz) * invDz
                    var t1 = (gridMaxZ - oz) * invDz
                    if (t0 > t1) {
                        val tmp = t0
                        t0 = t1
                        t1 = tmp
                    }
                    if (t0 > tEnter) tEnter = t0
                    if (t1 < tExit) tExit = t1
                    if (tEnter > tExit) hitsGrid = false
                }
            }

            if (hitsGrid) {
                val startX = ox + dx * tEnter
                val startY = oy + dy * tEnter
                val startZ = oz + dz * tEnter

                var cx = floor(startX / cellSize).toInt().coerceIn(minCx, maxCx)
                var cy = floor(startY / cellSize).toInt().coerceIn(minCy, maxCy)
                var cz = floor(startZ / cellSize).toInt().coerceIn(minCz, maxCz)

                val stepX: Int
                var tMaxX: Float
                val tDeltaX: Float
                if (abs(dx) < SLAB_EPSILON) {
                    stepX = 0
                    tMaxX = Float.POSITIVE_INFINITY
                    tDeltaX = Float.POSITIVE_INFINITY
                } else if (dx > 0f) {
                    stepX = 1
                    tMaxX = ((cx + 1) * cellSize - ox) / dx
                    tDeltaX = cellSize / dx
                } else {
                    stepX = -1
                    tMaxX = (cx * cellSize - ox) / dx
                    tDeltaX = -cellSize / dx
                }

                val stepY: Int
                var tMaxY: Float
                val tDeltaY: Float
                if (abs(dy) < SLAB_EPSILON) {
                    stepY = 0
                    tMaxY = Float.POSITIVE_INFINITY
                    tDeltaY = Float.POSITIVE_INFINITY
                } else if (dy > 0f) {
                    stepY = 1
                    tMaxY = ((cy + 1) * cellSize - oy) / dy
                    tDeltaY = cellSize / dy
                } else {
                    stepY = -1
                    tMaxY = (cy * cellSize - oy) / dy
                    tDeltaY = -cellSize / dy
                }

                val stepZ: Int
                var tMaxZ: Float
                val tDeltaZ: Float
                if (abs(dz) < SLAB_EPSILON) {
                    stepZ = 0
                    tMaxZ = Float.POSITIVE_INFINITY
                    tDeltaZ = Float.POSITIVE_INFINITY
                } else if (dz > 0f) {
                    stepZ = 1
                    tMaxZ = ((cz + 1) * cellSize - oz) / dz
                    tDeltaZ = cellSize / dz
                } else {
                    stepZ = -1
                    tMaxZ = (cz * cellSize - oz) / dz
                    tDeltaZ = -cellSize / dz
                }

                val maxSteps = (maxCx - minCx) + (maxCy - minCy) + (maxCz - minCz) + 4
                var steps = 0
                while (steps++ < maxSteps) {
                    val bucket = cells[packCellKey(cx, cy, cz)]
                    if (bucket != null) {
                        for (i in 0 until bucket.size) {
                            val c = bucket[i]
                            if (best != null && best.localId == c.localId) continue
                            if (filter != null && !filter(c)) continue
                            val t = PcWorldPicker.rayIntersectsObb(ray, c.center, c.rotation, c.scale, bestDist)
                            if (t != null && t < bestDist) {
                                bestDist = t
                                best = c
                            }
                        }
                    }

                    val nextT: Float
                    if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                        nextT = tMaxX
                        cx += stepX
                        tMaxX += tDeltaX
                        if (cx < minCx || cx > maxCx) break
                    } else if (tMaxY <= tMaxZ) {
                        nextT = tMaxY
                        cy += stepY
                        tMaxY += tDeltaY
                        if (cy < minCy || cy > maxCy) break
                    } else {
                        nextT = tMaxZ
                        cz += stepZ
                        tMaxZ += tDeltaZ
                        if (cz < minCz || cz > maxCz) break
                    }
                    if (nextT > bestDist || nextT > tExit) break
                }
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

    companion object {
        const val DEFAULT_CELL_SIZE_M = 16f
        private const val MAX_CELLS_PER_OBJECT = 64L
        private const val BOUND_PAD_M = 1e-3f
        private const val SLAB_EPSILON = 1e-8f
        private const val AXIS_BITS = 21
        private const val AXIS_BIAS = 1L shl (AXIS_BITS - 1)
        private const val AXIS_MASK = (1L shl AXIS_BITS) - 1L
        private const val MIN_AXIS_COORD = -(1 shl (AXIS_BITS - 1))
        private const val MAX_AXIS_COORD = (1 shl (AXIS_BITS - 1)) - 1

        internal fun packCellKey(cx: Int, cy: Int, cz: Int): Long {
            val x = (cx.toLong() + AXIS_BIAS) and AXIS_MASK
            val y = (cy.toLong() + AXIS_BIAS) and AXIS_MASK
            val z = (cz.toLong() + AXIS_BIAS) and AXIS_MASK
            return (x shl (AXIS_BITS * 2)) or (y shl AXIS_BITS) or z
        }

        fun build(
            candidates: List<PcPickCandidate>,
            cellSize: Float = DEFAULT_CELL_SIZE_M,
        ): PcPickSpatialGrid {
            val safeCellSize = if (cellSize.isFinite() && cellSize > 0.1f) cellSize else DEFAULT_CELL_SIZE_M
            val invCellSize = 1f / safeCellSize
            val cells = HashMap<Long, ArrayList<PcPickCandidate>>()
            val oversized = ArrayList<PcPickCandidate>()
            var minCx = Int.MAX_VALUE
            var maxCx = Int.MIN_VALUE
            var minCy = Int.MAX_VALUE
            var maxCy = Int.MIN_VALUE
            var minCz = Int.MAX_VALUE
            var maxCz = Int.MIN_VALUE

            for (i in 0 until candidates.size) {
                val c = candidates[i]
                val cxPos = c.center.x
                val cyPos = c.center.y
                val czPos = c.center.z
                if (!cxPos.isFinite() || !cyPos.isFinite() || !czPos.isFinite()) continue
                if (!c.scale.x.isFinite() || !c.scale.y.isFinite() || !c.scale.z.isFinite()) continue

                val hx = max(abs(c.scale.x) * 0.5f, PcWorldPicker.MIN_HALF_EXTENT_M)
                val hy = max(abs(c.scale.y) * 0.5f, PcWorldPicker.MIN_HALF_EXTENT_M)
                val hz = max(abs(c.scale.z) * 0.5f, PcWorldPicker.MIN_HALF_EXTENT_M)
                val radius = sqrt(hx * hx + hy * hy + hz * hz) + BOUND_PAD_M

                val x0 = floor((cxPos - radius) * invCellSize).toInt()
                val x1 = floor((cxPos + radius) * invCellSize).toInt()
                val y0 = floor((cyPos - radius) * invCellSize).toInt()
                val y1 = floor((cyPos + radius) * invCellSize).toInt()
                val z0 = floor((czPos - radius) * invCellSize).toInt()
                val z1 = floor((czPos + radius) * invCellSize).toInt()

                val outOfKeyRange = x0 < MIN_AXIS_COORD || x1 > MAX_AXIS_COORD ||
                    y0 < MIN_AXIS_COORD || y1 > MAX_AXIS_COORD ||
                    z0 < MIN_AXIS_COORD || z1 > MAX_AXIS_COORD
                val spanX = (x1.toLong() - x0.toLong() + 1L)
                val spanY = (y1.toLong() - y0.toLong() + 1L)
                val spanZ = (z1.toLong() - z0.toLong() + 1L)
                if (outOfKeyRange || spanX > MAX_CELLS_PER_OBJECT || spanY > MAX_CELLS_PER_OBJECT ||
                    spanZ > MAX_CELLS_PER_OBJECT || spanX * spanY * spanZ > MAX_CELLS_PER_OBJECT
                ) {
                    oversized.add(c)
                    continue
                }

                if (x0 < minCx) minCx = x0
                if (x1 > maxCx) maxCx = x1
                if (y0 < minCy) minCy = y0
                if (y1 > maxCy) maxCy = y1
                if (z0 < minCz) minCz = z0
                if (z1 > maxCz) maxCz = z1

                for (gx in x0..x1) {
                    for (gy in y0..y1) {
                        for (gz in z0..z1) {
                            cells.getOrPut(packCellKey(gx, gy, gz)) { ArrayList(4) }.add(c)
                        }
                    }
                }
            }

            val hasGrid = cells.isNotEmpty()
            return PcPickSpatialGrid(
                cellSize = safeCellSize,
                cells = cells,
                oversized = oversized,
                minCx = if (hasGrid) minCx else 0,
                maxCx = if (hasGrid) maxCx else 0,
                minCy = if (hasGrid) minCy else 0,
                maxCy = if (hasGrid) maxCy else 0,
                minCz = if (hasGrid) minCz else 0,
                maxCz = if (hasGrid) maxCz else 0,
                gridMinX = if (hasGrid) minCx * safeCellSize else 0f,
                gridMaxX = if (hasGrid) (maxCx + 1) * safeCellSize else 0f,
                gridMinY = if (hasGrid) minCy * safeCellSize else 0f,
                gridMaxY = if (hasGrid) (maxCy + 1) * safeCellSize else 0f,
                gridMinZ = if (hasGrid) minCz * safeCellSize else 0f,
                gridMaxZ = if (hasGrid) (maxCz + 1) * safeCellSize else 0f,
            )
        }
    }
}

/**
 * Pure-Kotlin CPU 3D ray-vs-oriented-bounding-box picker (zero OpenGL
 * framebuffers, zero `glReadPixels`, bounded to visible world objects
 * within draw distance).
 */
object PcWorldPicker {
    /** Minimum half-extent (m) so thin prims remain reliably pickable. */
    const val MIN_HALF_EXTENT_M = 0.05f
    private const val SLAB_EPSILON = 1e-8f

    private class CachedSceneGrid(
        val storeRef: WeakReference<SceneStore>,
        val version: Long,
        val grid: PcPickSpatialGrid,
        val simObjectsByLocalId: HashMap<Long, SimObject>,
    )

    @Volatile
    private var cachedSceneGrid: CachedSceneGrid? = null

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
     * Performs all three slab checks using primitive floats with zero `Pair`
     * allocations. Returns the nearest positive hit distance `t <= maxDistance`,
     * or null.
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

        // X slab (inline primitive floats, zero Pair allocation)
        val dirX = localDir.x
        val origX = localOrigin.x
        if (abs(dirX) < SLAB_EPSILON) {
            if (origX < -hx || origX > hx) return null
        } else {
            val invDx = 1f / dirX
            var t0 = (-hx - origX) * invDx
            var t1 = (hx - origX) * invDx
            if (t0 > t1) {
                val tmp = t0
                t0 = t1
                t1 = tmp
            }
            if (t0 > tMin) tMin = t0
            if (t1 < tMax) tMax = t1
            if (tMin > tMax) return null
        }

        // Y slab (inline primitive floats, zero Pair allocation)
        val dirY = localDir.y
        val origY = localOrigin.y
        if (abs(dirY) < SLAB_EPSILON) {
            if (origY < -hy || origY > hy) return null
        } else {
            val invDy = 1f / dirY
            var t0 = (-hy - origY) * invDy
            var t1 = (hy - origY) * invDy
            if (t0 > t1) {
                val tmp = t0
                t0 = t1
                t1 = tmp
            }
            if (t0 > tMin) tMin = t0
            if (t1 < tMax) tMax = t1
            if (tMin > tMax) return null
        }

        // Z slab (inline primitive floats, zero Pair allocation)
        val dirZ = localDir.z
        val origZ = localOrigin.z
        if (abs(dirZ) < SLAB_EPSILON) {
            if (origZ < -hz || origZ > hz) return null
        } else {
            val invDz = 1f / dirZ
            var t0 = (-hz - origZ) * invDz
            var t1 = (hz - origZ) * invDz
            if (t0 > t1) {
                val tmp = t0
                t0 = t1
                t1 = tmp
            }
            if (t0 > tMin) tMin = t0
            if (t1 < tMax) tMax = t1
            if (tMin > tMax) return null
        }

        return if (tMin >= 0f && tMin <= maxDistance) tMin else null
    }

    /** Build a spatial grid index over [candidates] for fast ray picking. */
    fun buildSpatialGrid(
        candidates: List<PcPickCandidate>,
        cellSize: Float = PcPickSpatialGrid.DEFAULT_CELL_SIZE_M,
    ): PcPickSpatialGrid = PcPickSpatialGrid.build(candidates, cellSize)

    /** Pick the nearest candidate intersected by [ray] within [maxDistance] using [grid]. */
    fun pickNearest(
        ray: PcRay,
        grid: PcPickSpatialGrid,
        maxDistance: Float,
    ): PcPickHit? = grid.pickNearest(ray, maxDistance)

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

    private fun getOrBuildSceneGrid(store: SceneStore): CachedSceneGrid {
        val version = store.version
        val existing = cachedSceneGrid
        if (existing != null && existing.storeRef.get() === store && existing.version == version) {
            return existing
        }
        val snapshot = store.snapshot()
        val candidates = ArrayList<PcPickCandidate>(snapshot.size)
        val byLocalId = HashMap<Long, SimObject>(snapshot.size)
        for (o in snapshot) {
            if (o.pcode == PCode.PARTICLE_SYSTEM || o.pcode == PCode.GRASS) continue
            val wt = store.worldTransform(o) ?: continue
            candidates.add(
                PcPickCandidate(
                    localId = o.localId,
                    fullId = o.fullId,
                    center = wt.first,
                    rotation = wt.second,
                    scale = o.scale,
                ),
            )
            byLocalId[o.localId] = o
        }
        val built = CachedSceneGrid(
            storeRef = WeakReference(store),
            version = version,
            grid = PcPickSpatialGrid.build(candidates),
            simObjectsByLocalId = byLocalId,
        )
        cachedSceneGrid = built
        return built
    }

    /**
     * Pick the nearest visible world object in [session.scene] under AWT canvas
     * coordinates ([screenX], [screenY]) within [drawDistanceMeters]. Uses a
     * version-cached 3D spatial grid with draw-distance pre-culling so rays
     * test only intersected cells while skipping particles, grass, hidden
     * objects, HUD local IDs, and [excludeFullId] (typically the local avatar
     * in Mouselook).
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
        val cached = getOrBuildSceneGrid(session.scene)
        val simObjects = cached.simObjectsByLocalId
        return cached.grid.pickNearest(ray, drawDistanceMeters.coerceAtLeast(1f)) { c ->
            if (c.localId in hudLocalIds) return@pickNearest false
            if (excludeFullId != null && c.fullId == excludeFullId) return@pickNearest false
            val simObj = simObjects[c.localId]
            if (simObj != null && session.isHidden(simObj)) return@pickNearest false
            true
        }
    }
}
