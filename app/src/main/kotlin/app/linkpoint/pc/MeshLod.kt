package app.linkpoint.pc

import kotlin.math.round

/**
 * Mesh level-of-detail selection, ported from the official viewer (design §6,
 * session 231 spec-capture, pinned `cf58687`) — bridge-app port of the
 * Android trunk's `core/scene/MeshLod.kt` (sessions 234/235, remote
 * 122e8a05), landed here as mirror cycle 13.
 *
 * The viewer picks the LOD from the apparent angle: `LLVOVolume::calcLOD()`
 * (`llvovolume.cpp:~1525-1670`) computes `tan_angle = (lod_factor*radius)/distance`,
 * rounds it to 0.01 (`ll_round(tan_angle, 0.01f)`), and `getDetailFromTan()`
 * (`LLVolumeLODGroup`, `indra/llmath/llvolumemgr.cpp:328`) maps it through the
 * thresholds `{0.03, 0.06, 0.24, 3.0}` — 0 = lowest for tan ≤ 0.03, 1 ≤ 0.06,
 * 2 ≤ 0.24, else 3 = highest. `RenderVolumeLODFactor` defaults to 1.0
 * (`settings.xml:10285-10294`, clamped ≥ 0.01 in `llappviewer.cpp:570`; the
 * MAX_LOD_FACTOR upper clamp was not pinned, so this port clamps only the
 * lower bound). **No hysteresis**: the same thresholds apply both directions;
 * a level change applies as soon as the detail changes.
 *
 * Deliberately NOT modelled here (all recorded in the design §6 treatment):
 * the viewer's `sDistanceFactor` / `rampDist` squared-scale / `F_PI/3`
 * distance shaping (values unpinned, no trunk camera model yet), the FOV
 * factor (`DEFAULT_FIELD_OF_VIEW / getDefaultFOV()` unless
 * `IgnoreFOVZoomForLODs`), HUD volumes forcing detail 3, and rigged volumes
 * using the avatar's distance + dynamic-box radius. The resolver is the
 * tan/threshold core; callers supply the distance and radius.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile exists
 * in this sandbox; the WinUI 3 Filament mesh-LOD switch is a follow-up,
 * recorded spec-only.
 */
object MeshLod {
    /** `LLVolumeLODGroup::getDetailFromTan()` thresholds (`llvolumemgr.cpp:328`). */
    val DETAIL_THRESHOLDS = floatArrayOf(0.03f, 0.06f, 0.24f, 3.0f)

    /** `RenderVolumeLODFactor` default (`settings.xml:10294`). */
    const val DEFAULT_LOD_FACTOR = 1.0f

    /** Minimum `RenderVolumeLODFactor` (`llappviewer.cpp:570`). */
    const val MIN_LOD_FACTOR = 0.01f

    /** LOD header keys in `LlMesh` order, indexed by viewer detail (0 = lowest). */
    val LOD_NAMES = listOf("lowest_lod", "low_lod", "medium_lod", "high_lod")

    /**
     * The viewer detail (0 = lowest, 3 = highest) for an object [distance]
     * metres from the camera with bounding-sphere [radius] metres, at the
     * given `RenderVolumeLODFactor`. A non-positive or NaN distance means the
     * camera is inside the object: highest detail. A zero radius subtends
     * nothing: lowest detail.
     */
    fun selectDetail(distance: Float, radius: Float, lodFactor: Float = DEFAULT_LOD_FACTOR): Int {
        if (distance <= 0f || distance.isNaN()) return 3
        if (radius <= 0f || radius.isNaN()) return 0
        val factor = maxOf(lodFactor, MIN_LOD_FACTOR)
        // ll_round(tan_angle, 0.01f): round to the nearest hundredth first —
        // the rounding moves the effective boundaries (e.g. tan 0.0345 rounds
        // to 0.03, so detail 0 holds a little past the raw 0.03 threshold).
        val tan = round(factor * radius / distance * 100f) / 100f
        return when {
            tan <= DETAIL_THRESHOLDS[0] -> 0
            tan <= DETAIL_THRESHOLDS[1] -> 1
            tan <= DETAIL_THRESHOLDS[2] -> 2
            else -> 3
        }
    }

    /** The `LlMesh` header key for a viewer [detail] (0 = lowest, 3 = highest). */
    fun lodName(detail: Int): String = LOD_NAMES[detail.coerceIn(0, 3)]

    /** The `LlMesh` header key for an object [distance] metres away. */
    fun selectLodName(distance: Float, radius: Float, lodFactor: Float = DEFAULT_LOD_FACTOR): String =
        lodName(selectDetail(distance, radius, lodFactor))
}
