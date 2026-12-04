package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.env.Water
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Killer Frost water prims — Windows bridge port (mirror cycle 85).
 *
 * Port of Linkpoint-Android `core/scene/WaterPrim.kt` (d24b2cb3: marker
 * detection + description parser, 23 tests) and
 * `core/scene/WaterPrimRender.kt` (0fb524a8: render decision, 13 tests;
 * 7e523fd1: draw half — surfaceFootprint + any-sculpt gate, 4 tests;
 * b8e4fb27: side walls — wallGeometry + wallAlpha, 5 tests;
 * dedb0723: displacer cuts — displacerCut + cutsForLevel, 7 tests),
 * studio-plan/water-prims-format.md §4; design NEW-VERSION-DESIGN.md §6
 * water bullets. Pure resolver + store + tracker: no rendering here.
 *
 * Marker: hover text trimmed == exactly one U+2800. Description tokens win
 * over the region/parcel EEP water; colour/clarity always come from face 0.
 * The renderer consumes [WaterPrimRender.Plan.Water]: hide the marked prim's
 * own faces, draw water on the surface faces at [Plan.Water.waterLevel], and
 * for an untortured yaw-only box the plan records the finite-box bounds,
 * and the side walls ARE built (mirror cycle 88: [wallGeometry] + the wall
 * loop in [SceneRenderer.drawWaterPrims]) — drawn with the lit program as
 * the prim's own side faces, since water.mat flattens z on Android and
 * the bridge lit program has no water material either. The prim stays in
 * the scene graph for picking.
 *
 * Bridge divergences from Android (see mirror85-windows-spec.md §3):
 * D-W1 base Water has no normalMap — fallback is the design §6 default
 * 822ded49-9a6c-f61c-cb89-6df54f42cdf4. D-W2 base Uuid, not java.util.UUID.
 * D-W3 TextureEntry.face(i) is non-null in base. D-W4 local WaterRgb type.
 *
 * Landing notes (session 291, 2026-12-02, remote pc head 521fad12 at
 * landing; base snapshot 9ab9dd4):
 * - T85 ANSWERED: `SimObject.text` IS the hover-text channel — the
 *   ObjectUpdate decoder reads the update's text field straight into it
 *   (base ObjectDecoder.kt:67, :89/:197). `ObjectProperties.description`
 *   lives in `ObjectProperties` (base ObjectProperties.kt:34), kept in the
 *   session's public `propertiesStore` (ViewerSession.kt:673) — the feed
 *   reads the description from there, never from `SimObject`.
 * - Tracker fetch WIRED: base `ViewerSession.requestObjectProperties(ids)`
 *   (:2085) is public and sends one RequestObjectPropertiesFamily per
 *   object with dedup + an in-flight cap; View3DPanel wires the
 *   `waterPrimFetch` callback to `scope.launch {
 *   session.requestObjectProperties(listOf(id)) }`. The plan is computed in
 *   `SceneRenderer.refreshItems` when the description has landed in
 *   `propertiesStore` (marked + described + no plan cached yet).
 * - D-W5 feed detail is 16 — the detail `SceneRenderer` itself builds prim
 *   meshes at (SceneRenderer.kt:1643), so the plan matches what the
 *   renderer draws. Vectors verify the V4/V5 goldens at detail 24
 *   (Android parity), detail 8 (SelfTest precedent) and detail 16 (feed).
 * - The unused `Env` / `PrimVolume` imports from the spec's §4.1 draft are
 *   dropped (vectors live in SelfTest.kt, which imports them itself).
 * - Draw half (mirror cycle 87, Android 7e523fd1 — spec in
 *   mirror87-windows-spec.md): the sculpt gate widens from MESH-only to
 *   ANY sculpt (`obj.sculpt != null`); NEW `surfaceFootprint` (the surface
 *   faces' triangles in world XY at z = 0); the stale "finite water box
 *   with side walls" header line is corrected — the draw half draws the
 *   flat footprint only, side walls are NOT built (commit message: not
 *   done by design).
 * - Side walls (mirror cycle 88, Android b8e4fb27 — spec in
 *   mirror88-windows-spec.md): NEW `wallGeometry` (four vertical walls
 *   from the mesh's local bounds, bottom to water level, outward normals,
 *   0..1 UVs) + `ResolvedWaterParams.wallAlpha` (face-0 alpha); non-finite
 *   plans, pitched boxes and cylinders get no walls; degenerate walls
 *   skipped.
 * - Displacer cuts (mirror cycle 89, Android dedb0723 — spec in
 *   mirror89-windows-spec.md): NEW `displacerCut` (world AABB
 *   footprint + Z range per displacer) + `cutsForLevel` (straddling
 *   cuts for one level, largest first, capped at MAX_DISPLACERS = 4)
 *   + `DisplacerCutGeometry`; REGION takes REGION/BOTH, PRIMS takes
 *   PRIMS/BOTH; the wake band (1 m) and slope (0.15 at k = 10) are a
 *   trunk choice with no spec source.
 * - Underwater variant (mirror cycle 92, Android 84017d51 — spec in
 *   mirror92-windows-spec.md): NEW `isEyeInsideVolume` (ray parity +
 *   below the level, verbatim port of :core) + `isUnderwaterEffect`
 *   (the `U0` opt-out; absent `U` leaves the effect on). The flag is
 *   evaluated per frame in `SceneRenderer.drawWaterPrims` from the
 *   plan-time mesh (D92-3) — bridge plans are cached indefinitely, so
 *   a plan-time flag would go stale as the camera moves.
 * - S/W/O renderer keys (mirror cycle 94, Android 1e424b26 — spec in
 *   mirror94-windows-spec.md): NEW `PcWaterPrimWind` (bridge-local
 *   port of :core `WaterPrimWind` — S scales uTime, O rotates the wave
 *   directions in world frame after the prim yaw, W scales their scroll
 *   rate). The footprint loop in `SceneRenderer.drawWaterPrims`
 *   resolves it per sync with the live item rotation and sets uTime
 *   from `scaledTime`; the resolved directions are stored per prim in
 *   `waterPrimWind` — the bridge lit program has no `uWaveDir`
 *   consumer yet (C94-1), so W/O change nothing on screen until the
 *   lit-program chunk lands.
 *
 * - Mesh/sculpt prim supply (mirror cycle 106, Android 3b0b7c70 — spec in
 *   mirror106-windows-spec.md): the sculpt guard in [planFor] is gone —
 *   a sculpt-map or mesh prim now plans from the triangulated asset
 *   supply ([PcWaterPrimMesh.triangulated] of the fetched faces, fed by
 *   the renderer's [cpuFacesForPick] equivalent), so its per-face surface
 *   test works per triangle; while the asset is still downloading the
 *   prim is planned on a later sync, never on the parametric fallback.
 *   Only the finite-box rule stays parametric (`obj.sculpt == null`):
 *   a mesh/sculpt prim's default params would false-positive as an
 *   untortured box. Sculpt/mesh displacers resolve through the same
 *   supply (bounds-based).
 *
 * WinUI 3 position: the native shell has no water rendering home yet — this
 * bridge piece is the parity reference. No second implementation built.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC; no Filament entity
 * exists for a water prim yet, so nothing on screen changes from this file
 * alone. The underwater variant (mirror cycle 92, Android 84017d51) IS
 * decided here — [isEyeInsideVolume] (ray parity + below the level) +
 * [isUnderwaterEffect] (the `U0` opt-out) — and consumed per frame by
 * [SceneRenderer.drawWaterPrims]; the material-instance swap itself is the
 * bridge's per-prim `uWaterUnderwater` flip (D92-1).
 */

/** Face-0 water colour (bridge-local name; base has no Rgb type). */
data class WaterRgb(val r: Float, val g: Float, val b: Float)

object WaterPrim {
    /** BRAILLE PATTERN BLANK — the marker, exactly one of these as the hover text. */
    const val MARKER: Char = '\u2800'

    const val MIN_CLARITY: Float = 0.05f

    /** The default water normal map (design §6, LLSettingsWater). D-W1 fallback. */
    val DEFAULT_NORMAL_MAP: Uuid = Uuid.fromString("822ded49-9a6c-f61c-cb89-6df54f42cdf4")

    /** True when [hoverText], trimmed, is exactly one U+2800 marker (spec §1). */
    fun isWaterMarker(hoverText: String?): Boolean {
        if (hoverText == null) return false
        val t = hoverText.trim()
        return t.length == 1 && t[0] == MARKER
    }

    /** Water colour = face 0 colour; clarity = face 0 alpha (spec §2). Lower alpha means clearer water. */
    fun clarityFromFaceAlpha(alpha: Float): Float =
        max((25f - 25f * alpha.coerceIn(0f, 1f)) / 2f, MIN_CLARITY)

    /** SL fog is `0.98^(distance*density)`; density from clarity (spec §2). */
    fun fogDensityFromClarity(clarity: Float): Float =
        (-1.0 / (clarity.coerceAtLeast(MIN_CLARITY).toDouble() * ln(0.98))).toFloat()

    /** The surface is the faces whose normal points up in the prim's local frame (spec §4). */
    fun isSurfaceFace(scaledNormalZ: Float): Boolean = scaledNormalZ > 0.5f

    /** Face 0 RGB, or white when the object has no texture entry yet. */
    fun faceZeroRgb(entry: TextureEntry?): WaterRgb {
        val c = entry?.face(0)?.color
        return WaterRgb(c?.getOrNull(0) ?: 1f, c?.getOrNull(1) ?: 1f, c?.getOrNull(2) ?: 1f)
    }

    /** Face 0 alpha, or 1 (opaque — murkiest) when the object has no texture entry yet. */
    fun faceZeroAlpha(entry: TextureEntry?): Float = entry?.face(0)?.color?.getOrNull(3) ?: 1f

    /** Clarity straight from a live texture entry (face 0 alpha). */
    fun clarityFromEntry(entry: TextureEntry?): Float = clarityFromFaceAlpha(faceZeroAlpha(entry))

    /**
     * Parse a water-prim description (spec §3): space-separated tokens, each a
     * one-letter key followed directly by its value (no `=`, no space between
     * them); vectors comma-separated with no spaces; numbers use period
     * decimals. Unknown tokens and bad values are ignored; values are clamped
     * to the spec's ranges; a setting left out is null, meaning "follow the
     * region's or parcel's EEP water". Old keys `c`/`f`/`t`/`q` were removed —
     * colour and clarity now come from face 0 — and are ignored as unknown.
     * An empty description means plain water (all nulls, not a displacer).
     * Later tokens win over earlier ones for the same key.
     */
    fun parseDescription(description: String): WaterPrimSettings {
        var s = WaterPrimSettings()
        if (description.isBlank()) return s
        for (token in description.trim().split(Regex("\\s+"))) {
            if (token.isEmpty()) continue
            if (token == "d") { s = s.copy(isDisplacer = true); continue }
            val key = token[0]
            val value = token.substring(1)
            if (value.isEmpty()) continue
            when (key) {
                'x' -> when (value) {
                    "r" -> s = s.copy(displacerCut = DisplacerCut.REGION)
                    "p" -> s = s.copy(displacerCut = DisplacerCut.PRIMS)
                    "rp" -> s = s.copy(displacerCut = DisplacerCut.BOTH)
                    "0" -> s = s.copy(displacerCut = DisplacerCut.NONE)
                }
                'k' -> parseFloat(value)?.let { s = s.copy(wakeStrength = it.coerceIn(0f, 10f)) }
                'u' -> parseFloat(value)?.let { s = s.copy(underwaterFogModifier = it.coerceIn(0f, 20f)) }
                'n' -> parseVec3(value)?.let { s = s.copy(waveletNormalScale = it.map { v -> v.coerceIn(0f, 10f) }.toFloatArray()) }
                'w' -> parseVec2(value)?.let { s = s.copy(largeWaveDirection = it.map { v -> v.coerceIn(-20f, 20f) }.toFloatArray()) }
                'v' -> parseVec2(value)?.let { s = s.copy(smallWaveDirection = it.map { v -> v.coerceIn(-20f, 20f) }.toFloatArray()) }
                'r' -> parseVec2(value)?.let { s = s.copy(fresnel = it.map { v -> v.coerceIn(0f, 1f) }.toFloatArray()) }
                'a' -> parseFloat(value)?.let { s = s.copy(refractionAbove = it.coerceIn(0f, 3f)) }
                'b' -> parseFloat(value)?.let { s = s.copy(refractionBelow = it.coerceIn(0f, 3f)) }
                'l' -> parseFloat(value)?.let { s = s.copy(blurMultiplier = it.coerceIn(-0.5f, 0.5f)) }
                'm' -> parseUuid(value)?.let { s = s.copy(normalMapId = it) }
                'R' -> when (value) {
                    "i" -> s = s.copy(refractionMode = RefractionMode.IOR)
                    "s" -> s = s.copy(refractionMode = RefractionMode.SIMPLE)
                }
                'D' -> parseFloat(value)?.let { s = s.copy(refractionDepth = it.coerceIn(0.1f, 50f)) }
                'P' -> parseFloat(value)?.let { s = s.copy(dispersion = it.coerceIn(0f, 1f)) }
                'W' -> parseFloat(value)?.let { s = s.copy(windSpeed = it.coerceIn(0.1f, 50f)) }
                'O' -> parseFloat(value)?.let { s = s.copy(windRotation = ((it % 360f) + 360f) % 360f) }
                'T' -> parseFloat(value)?.let { s = s.copy(turbulence = it.coerceIn(0f, 1f)) }
                'S' -> parseFloat(value)?.let { s = s.copy(timeScale = it.coerceIn(0f, 4f)) }
                'C' -> parseFloat(value)?.let { s = s.copy(caustics = it.coerceIn(0f, 10f)) }
                'V' -> parseBool01(value)?.let { s = s.copy(volumetricLighting = it) }
                'Y' -> parseBool01(value)?.let { s = s.copy(dynamicWaves = it) }
                'U' -> parseBool01(value)?.let { s = s.copy(underwaterEffect = it) }
                // Unknown keys (including the removed c/f/t/q) are ignored.
            }
        }
        return s
    }

    private fun parseFloat(value: String): Float? = value.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun parseVec2(value: String): List<Float>? {
        val parts = value.split(",")
        if (parts.size != 2) return null
        return parts.map { parseFloat(it) ?: return null }
    }

    private fun parseVec3(value: String): List<Float>? {
        val parts = value.split(",")
        if (parts.size != 3) return null
        return parts.map { parseFloat(it) ?: return null }
    }

    private fun parseBool01(value: String): Boolean? = when (value) {
        "0" -> false
        "1" -> true
        else -> null
    }

    private fun parseUuid(value: String): Uuid? = try {
        Uuid.fromString(value).takeIf { it != Uuid.ZERO }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** What a displacer cuts: region water (`r`), water prims (`p`), both (`rp`, default), or neither (`0`). */
enum class DisplacerCut { REGION, PRIMS, BOTH, NONE }

/** Refraction mode (`R`): IOR (`i`) or simple (`s`). */
enum class RefractionMode { IOR, SIMPLE }

/**
 * Parsed water-prim description settings (spec §3). Every nullable field is
 * "left out" — the renderer falls back to the region's or parcel's EEP water
 * for it. [isDisplacer] / [displacerCut] are never null: `d` marks a displacer
 * (not water) and `x` defaults to [DisplacerCut.BOTH].
 */
data class WaterPrimSettings(
    val isDisplacer: Boolean = false,
    val displacerCut: DisplacerCut = DisplacerCut.BOTH,
    val wakeStrength: Float? = null,
    val underwaterFogModifier: Float? = null,
    val waveletNormalScale: FloatArray? = null,
    val largeWaveDirection: FloatArray? = null,
    val smallWaveDirection: FloatArray? = null,
    val fresnel: FloatArray? = null,
    val refractionAbove: Float? = null,
    val refractionBelow: Float? = null,
    val blurMultiplier: Float? = null,
    val normalMapId: Uuid? = null,
    val refractionMode: RefractionMode? = null,
    val refractionDepth: Float? = null,
    val dispersion: Float? = null,
    val windSpeed: Float? = null,
    val windRotation: Float? = null,
    val turbulence: Float? = null,
    val timeScale: Float? = null,
    val caustics: Float? = null,
    val volumetricLighting: Boolean? = null,
    val dynamicWaves: Boolean? = null,
    val underwaterEffect: Boolean? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (other !is WaterPrimSettings) return false
        return isDisplacer == other.isDisplacer && displacerCut == other.displacerCut &&
            wakeStrength == other.wakeStrength && underwaterFogModifier == other.underwaterFogModifier &&
            floatArrayEquals(waveletNormalScale, other.waveletNormalScale) &&
            floatArrayEquals(largeWaveDirection, other.largeWaveDirection) &&
            floatArrayEquals(smallWaveDirection, other.smallWaveDirection) &&
            floatArrayEquals(fresnel, other.fresnel) &&
            refractionAbove == other.refractionAbove && refractionBelow == other.refractionBelow &&
            blurMultiplier == other.blurMultiplier && normalMapId == other.normalMapId &&
            refractionMode == other.refractionMode && refractionDepth == other.refractionDepth &&
            dispersion == other.dispersion && windSpeed == other.windSpeed &&
            windRotation == other.windRotation && turbulence == other.turbulence &&
            timeScale == other.timeScale && caustics == other.caustics &&
            volumetricLighting == other.volumetricLighting && dynamicWaves == other.dynamicWaves &&
            underwaterEffect == other.underwaterEffect
    }

    override fun hashCode(): Int {
        var h = isDisplacer.hashCode() * 31 + displacerCut.hashCode()
        h = h * 31 + (wakeStrength?.hashCode() ?: 0)
        h = h * 31 + (underwaterFogModifier?.hashCode() ?: 0)
        h = h * 31 + (waveletNormalScale?.contentHashCode() ?: 0)
        h = h * 31 + (largeWaveDirection?.contentHashCode() ?: 0)
        h = h * 31 + (smallWaveDirection?.contentHashCode() ?: 0)
        h = h * 31 + (fresnel?.contentHashCode() ?: 0)
        h = h * 31 + (refractionAbove?.hashCode() ?: 0)
        h = h * 31 + (refractionBelow?.hashCode() ?: 0)
        h = h * 31 + (blurMultiplier?.hashCode() ?: 0)
        h = h * 31 + (normalMapId?.hashCode() ?: 0)
        h = h * 31 + (refractionMode?.hashCode() ?: 0)
        h = h * 31 + (refractionDepth?.hashCode() ?: 0)
        h = h * 31 + (dispersion?.hashCode() ?: 0)
        h = h * 31 + (windSpeed?.hashCode() ?: 0)
        h = h * 31 + (windRotation?.hashCode() ?: 0)
        h = h * 31 + (turbulence?.hashCode() ?: 0)
        h = h * 31 + (timeScale?.hashCode() ?: 0)
        h = h * 31 + (caustics?.hashCode() ?: 0)
        h = h * 31 + (volumetricLighting?.hashCode() ?: 0)
        h = h * 31 + (dynamicWaves?.hashCode() ?: 0)
        h = h * 31 + (underwaterEffect?.hashCode() ?: 0)
        return h
    }
}

private fun floatArrayEquals(a: FloatArray?, b: FloatArray?): Boolean =
    if (a == null || b == null) a == null && b == null else a.contentEquals(b)

/**
 * Which marked prims still need their description fetched (spec §1: viewers
 * only re-read the description when the marker appears). Pure state — the
 * session owns the network send. [note] fires [Event.Fetch] once per marker
 * appearance; the session calls [markFetched] when the
 * `RequestObjectPropertiesFamily` actually goes out, so a batch bound leaves
 * the fetch pending for the next batch instead of dropping it. Clearing the
 * marker fires [Event.Clear] so the settings drop; a later re-appearance
 * fetches again.
 */
class WaterPrimTracker {
    sealed interface Event {
        data class Fetch(val objectId: Uuid) : Event
        data class Clear(val objectId: Uuid) : Event
        data object None : Event
    }

    private val marked = HashSet<Uuid>()

    fun note(objectId: Uuid?, isMarker: Boolean, isInWorld: Boolean): Event {
        val id = objectId ?: return Event.None
        val markedNow = isMarker && isInWorld
        return if (markedNow) {
            if (id in marked) Event.None else Event.Fetch(id)
        } else {
            if (marked.remove(id)) Event.Clear(id) else Event.None
        }
    }

    /** The fetch for [objectId] went out — later batches must not re-offer it. */
    fun markFetched(objectId: Uuid) {
        marked.add(objectId)
    }

    fun isMarked(objectId: Uuid): Boolean = marked.contains(objectId)

    /** Drop tracked ids for objects that left the region. */
    fun prune(knownIds: Set<Uuid>) {
        marked.retainAll(knownIds)
    }

    fun clear() {
        marked.clear()
    }

    val markedCount: Int get() = marked.size
}

object WaterPrimRender {

    sealed interface Plan {
        /** Not a water prim (unmarked, or no surface faces). */
        data object NotWater : Plan

        /** A displacer, not water: it cuts region water / water prims. */
        data class Displacer(val cut: DisplacerCut, val wakeStrength: Float?) : Plan

        data class Water(
            val objectId: Uuid?,
            /** Face indices whose scaled normal z > 0.5 (local frame) — SL face
             * numbers for parametric prims, per-triangle ids for the
             * triangulated mesh/sculpt supply (the caller resolves the
             * asset first; a mesh whose asset has not arrived yet is
             * planned on a later sync, not here). */
            val surfaceFaceIndices: List<Int>,
            /** World Z of the top of the surface faces. */
            val waterLevel: Float,
            val params: ResolvedWaterParams,
            /** Untortured box rotated only around the vertical axis. */
            val isFiniteBox: Boolean,
            /** World-space AABB (minX, minY, minZ, maxX, maxY, maxZ); only for a finite box. */
            val boxBounds: FloatArray?,
            /** The prim flexes; the level is from the undeformed mesh until the flexi deform lands. */
            val isFlexible: Boolean,
        ) : Plan
    }

    /**
     * Effective water parameters for one prim: the description tokens win
     * where present, everything else falls back to the region/parcel EEP
     * water. Colour and clarity always come from face 0 (spec §2). The
     * renderer-specific keys S/W/O are consumed by the bridge per sync
     * via [PcWaterPrimWind] (time scale on uTime, wind speed/rotation on
     * the wave directions) and, since mirror cycle 95, by the lit
     * program's `uWaveDir` uniforms + normal-map scroll; T is consumed
     * by the lit program since mirror cycle 96, as `uTurbulence` (the
     * (1+T) small-wave boost in the normal-mapped path, D96-1 — the
     * fallback has no analytic slope to scale, D96-3); Y is consumed by
     * the lit program since mirror cycle 105, as `uDynamicWaves` (the
     * wave-time gate in both paths — the scroll time and the analytic
     * phase, D105-1; Y = 0 freezes the wave field, the wake still reads
     * raw uTime); C is consumed by the lit program since mirror cycle
     * 109, as `uCaustics` (the surface-caustic shimmer on the refracted
     * colour, from the wave-field normal, D109-1); V is consumed by the
     * lit program since mirror cycle 111, as `uVolumetric` (the
     * sun-direction brightening of the underwater fog in `waterFog()`,
     * D111-1 — the surface itself does not consume V). R/D/P/a/b are
     * resolved by [PcWaterRefraction] into the refraction plan the
     * screen-sample pass consumes — since mirror cycle 117 the
     * pass scaffold exists ([PcRefractionPass]: the water layer, the
     * second-view draw set and the half-res target shape, owned by
     * `SceneRenderer`), and since mirror cycle 118 the lit program
     * samples the pass texture with the resolved offset (SIMPLE: wave
     * normal; IOR: Snell-refracted ray), fogged toward the analytic
     * tint by the resolved depth D, with the per-channel dispersion
     * spread P — under the `uUseRefraction` gate, which stays 0 until
     * the GL half creates a real target (see the lit-program comment
     * for the trunk choices).
     */
    data class ResolvedWaterParams(
        val colour: WaterRgb,
        /** Face 0 alpha (spec §2): the wall colour's alpha — the plain prim's own side faces, as other viewers see them. */
        val wallAlpha: Float,
        val clarity: Float,
        val fogDensity: Float,
        val fogModifier: Float,
        val waveletNormalScale: FloatArray,
        val largeWaveDirection: FloatArray,
        val smallWaveDirection: FloatArray,
        val fresnelScale: Float,
        val fresnelOffset: Float,
        val refractionAbove: Float,
        val refractionBelow: Float,
        val blurMultiplier: Float,
        val normalMapId: Uuid,
        val refractionMode: RefractionMode?,
        val refractionDepth: Float?,
        val dispersion: Float?,
        val windSpeed: Float?,
        val windRotation: Float?,
        val turbulence: Float?,
        val timeScale: Float?,
        val caustics: Float?,
        val volumetricLighting: Boolean?,
        val dynamicWaves: Boolean?,
        val underwaterEffect: Boolean?,
    )

    private const val EPS = 1e-4f

    /**
     * The render plan for a marked prim. [worldPosition]/[worldRotation]
     * are the prim's region-space transform — for a root prim they are the
     * object's own position/rotation; for a child prim the caller must
     * resolve the linkset chain first, because the object fields are
     * parent-relative. Mesh/sculpt prims reach here with the triangulated
     * supply (the caller hands in [PcWaterPrimMesh.triangulated] of the
     * fetched faces), so the surface math below applies to them exactly
     * as to parametric prims. Only the finite-box rule stays parametric:
     * a mesh/sculpt prim's params are defaults, which would false-positive
     * as an untortured box, and its shape is the asset, not the parametric
     * volume.
     */
    fun planFor(
        obj: SimObject,
        settings: WaterPrimSettings,
        mesh: PrimMesh,
        eep: Water,
        worldPosition: Vec3 = obj.position,
        worldRotation: Quat = obj.rotation,
    ): Plan {
        if (settings.isDisplacer) return Plan.Displacer(settings.displacerCut, settings.wakeStrength)
        val surface = surfaceFaceIndices(mesh, obj.scale)
        if (surface.isEmpty()) return Plan.NotWater
        val level = waterLevel(mesh, surface, obj.scale, worldPosition, worldRotation)
        val finiteBox = obj.sculpt == null && isUntorturedBox(obj.params) && isYawOnly(worldRotation)
        val bounds = if (finiteBox) worldBounds(mesh, obj.scale, worldPosition, worldRotation) else null
        return Plan.Water(
            objectId = obj.fullId,
            surfaceFaceIndices = surface,
            waterLevel = level,
            params = resolveParams(settings, eep, obj.textures),
            isFiniteBox = finiteBox,
            boxBounds = bounds,
            isFlexible = obj.hasFlexible,
        )
    }

    /** Untortured box: square profile (low nibble 1, no hole), line path, everything else at default. */
    fun isUntorturedBox(p: PrimParams): Boolean =
        p.pathCurve == 0x10 && p.profileCurve == 1 &&
            p.pathBegin == 0f && p.pathEnd == 1f &&
            p.pathScaleX == 1f && p.pathScaleY == 1f &&
            p.shearX == 0f && p.shearY == 0f &&
            p.twist == 0f && p.twistBegin == 0f &&
            p.radiusOffset == 0f &&
            p.taperX == 0f && p.taperY == 0f &&
            p.revolutions == 1f && p.skew == 0f &&
            p.profileBegin == 0f && p.profileEnd == 1f && p.profileHollow == 0f

    /** True when the rotation is about the vertical (Z) axis only. */
    fun isYawOnly(q: Quat): Boolean = abs(q.x) < EPS && abs(q.y) < EPS

    /** Face indices whose scaled (inverse-transpose) mean normal has z > 0.5. */
    fun surfaceFaceIndices(mesh: PrimMesh, scale: Vec3): List<Int> {
        val out = ArrayList<Int>()
        for (face in mesh.faces) {
            val n = meanNormal(face) ?: continue
            val scaled = scaledNormal(n, scale)
            if (WaterPrim.isSurfaceFace(scaled.z)) out.add(face.faceIndex)
        }
        return out
    }

    /** Max world Z over the vertices of the given faces. */
    fun waterLevel(
        mesh: PrimMesh,
        surfaceFaces: List<Int>,
        scale: Vec3,
        worldPosition: Vec3,
        worldRotation: Quat,
    ): Float {
        val wanted = surfaceFaces.toSet()
        var top = Float.NEGATIVE_INFINITY
        for (face in mesh.faces) {
            if (face.faceIndex !in wanted) continue
            for (i in 0 until face.vertexCount) {
                val local = Vec3(face.positions[i * 3], face.positions[i * 3 + 1], face.positions[i * 3 + 2])
                val world = worldPosition + worldRotation.rotate(scaled(local, scale))
                if (world.z > top) top = world.z
            }
        }
        return top
    }

    /** World-space XY footprint of the water surface, as a de-indexed triangle soup at z = 0. */
    data class SurfaceGeometry(val positions: FloatArray, val indexCount: Int)

    /**
     * The surface faces' triangles in world space, projected to the XY plane
     * at z = 0: water.mat's vertex stage lifts every vertex to
     * [Plan.Water.waterLevel], so the mesh carries world XY only and the
     * entity transform stays identity (the region water quad works the same
     * way). A tilted top face projects to its footprint — the water surface
     * is flat at the plan's level by the spec's rule, whatever the prim's
     * tilt; overlapping projected triangles blend like the region water's
     * single quad. Empty indices fall back to the face's vertex order.
     *
     * Bridge note (D-W8): the bridge lit vertex shader does NOT lift z —
     * the lift is the caller's model translation (SceneRenderer draws the
     * footprint with uModel = translation(0, 0, waterLevel)). The z = 0
     * contract of the positions is kept verbatim.
     */
    fun surfaceFootprint(
        plan: Plan.Water,
        mesh: PrimMesh,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
    ): SurfaceGeometry {
        val wanted = plan.surfaceFaceIndices.toSet()
        val positions = ArrayList<Float>()
        for (face in mesh.faces) {
            if (face.faceIndex !in wanted) continue
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            for (vi in idx) {
                val local = Vec3(face.positions[vi * 3], face.positions[vi * 3 + 1], face.positions[vi * 3 + 2])
                val world = worldPosition + worldRotation.rotate(scaled(local, scale))
                positions += world.x; positions += world.y; positions += 0f
            }
        }
        val out = positions.toFloatArray()
        return SurfaceGeometry(out, out.size / 3)
    }

    /** The four side walls of a finite water box, as a de-indexed triangle soup in world space. */
    data class WallGeometry(
        val positions: FloatArray,
        val normals: FloatArray,
        val uvs: FloatArray,
        val indexCount: Int,
    )

    /**
     * The side walls of a finite water box (spec §4: "visible side walls"):
     * the four vertical faces of the box, from its bottom to the water
     * level, in world space. Only [Plan.Water.isFiniteBox] plans have walls
     * — any other shape returns an empty geometry (indexCount 0).
     *
     * The walls are built from the mesh's local bounds, NOT the plan's
     * world AABB: a yaw-rotated box's AABB is wider than the box itself, so
     * AABB walls would float outside the prim. Each wall is two triangles
     * (6 vertices, 24 total); the top edge sits at the plan's water level
     * and the bottom edge at the box's world-space bottom; uvs run 0..1
     * across each wall and 0 at the bottom to 1 at the top.
     *
     * Normals point outward from the box centre, so the lighting stays
     * right under a mirrored (negative-scale) box too. Walls whose width
     * or height is ~0 are skipped — they are invisible anyway — and a box
     * whose bottom is at or above its water level (a mirrored box) has no
     * walls at all.
     *
     * Bridge note: `mesh.bounds()` is the same (minX,minY,minZ,maxX,maxY,
     * maxZ) shape here (base PrimMesh.bounds) — the port is verbatim
     * apart from this KDoc line. The plan's `boxBounds` (world AABB) is
     * deliberately NOT used here (T88-1).
     */
    fun wallGeometry(
        plan: Plan.Water,
        mesh: PrimMesh,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
    ): WallGeometry {
        if (!plan.isFiniteBox) return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        val b = mesh.bounds() ?: return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        val topZ = plan.waterLevel
        val bottomZ = worldPosition.z + b[2] * scale.z
        if (bottomZ >= topZ) return WallGeometry(FloatArray(0), FloatArray(0), FloatArray(0), 0)
        // Footprint corners in world space (yaw-only rotation leaves z
        // alone, so the corners are computed at local z = 0 and take their
        // z from bottomZ/topZ): (minX,minY), (maxX,minY), (maxX,maxY),
        // (minX,maxY).
        val footprint = Array(4) { i ->
            val lx = if (i == 0 || i == 3) b[0] else b[3]
            val ly = if (i == 0 || i == 1) b[1] else b[4]
            val w = worldPosition + worldRotation.rotate(Vec3(lx * scale.x, ly * scale.y, 0f))
            Vec3(w.x, w.y, 0f)
        }
        val cx = footprint.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = footprint.sumOf { it.y.toDouble() }.toFloat() / 4f
        // Walls as (from, to) footprint pairs for the bottom edge, ordered
        // so the quad is CCW seen from outside: y=min (fp0→fp1), y=max
        // (fp2→fp3), x=max (fp1→fp2), x=min (fp3→fp0). Each wall's four
        // vertices are (from,bottom), (to,bottom), (to,top), (from,top).
        val walls = arrayOf(0 to 1, 2 to 3, 1 to 2, 3 to 0)
        val positions = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val uvs = ArrayList<Float>()
        for ((from, to) in walls) {
            val c0 = footprint[from]; val c1 = footprint[to]
            // Skip a degenerate wall (zero width): it has no visible area
            // and its outward normal would be undefined.
            val wdx = c1.x - c0.x; val wdy = c1.y - c0.y
            if (wdx * wdx + wdy * wdy < 1e-12f) continue
            val midX = (c0.x + c1.x) / 2f
            val midY = (c0.y + c1.y) / 2f
            var nx = midX - cx; var ny = midY - cy
            val len = sqrt(nx * nx + ny * ny)
            if (len < 1e-6f) continue
            nx /= len; ny /= len
            // (bottom-left, bottom-right, top-right, top-left) as
            // (bl, br, tr, tl); triangles (bl, br, tr) + (bl, tr, tl).
            val verts = arrayOf(
                Triple(c0.x, c0.y, bottomZ), Triple(c1.x, c1.y, bottomZ),
                Triple(c1.x, c1.y, topZ), Triple(c0.x, c0.y, topZ),
            )
            val vertUvs = arrayOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)
            for (vi in intArrayOf(0, 1, 2, 0, 2, 3)) {
                val v = verts[vi]
                positions += v.first; positions += v.second; positions += v.third
                normals += nx; normals += ny; normals += 0f
                uvs += vertUvs[vi].first; uvs += vertUvs[vi].second
            }
        }
        val pos = positions.toFloatArray()
        return WallGeometry(pos, normals.toFloatArray(), uvs.toFloatArray(), pos.size / 3)
    }

    /**
     * Best-effort "camera inside" test (spec §4, mirror cycle 92, Android
     * 84017d51 — verbatim port of :core `WaterPrimRender.isEyeInsideVolume`):
     * is the eye inside this prim's water volume — inside the closed mesh
     * (ray parity) and below the water level? The ray is cast from the eye
     * along one fixed tilted direction and the triangle crossings counted
     * (Möller–Trumbore); an odd count means inside. The tilt keeps the ray
     * off the axis-aligned face planes and away from shared edges, where a
     * ray through an edge would count twice and flip the parity — the spec
     * marks the whole test best-effort, and a hollow prim's core correctly
     * reads as outside (the ray crosses the inner wall and the outer wall).
     * The eye at or above the level is never inside, whatever the mesh
     * says — the water only fills up to the level.
     */
    fun isEyeInsideVolume(
        mesh: PrimMesh,
        eye: Vec3,
        waterLevel: Float,
        worldPosition: Vec3,
        worldRotation: Quat,
        scale: Vec3,
    ): Boolean {
        if (eye.z >= waterLevel) return false
        val dir = Vec3(1f, 0.317f, 0.113f).normalized()
        var crossings = 0
        for (face in mesh.faces) {
            val idx = if (face.indices.isNotEmpty()) face.indices else IntArray(face.vertexCount) { it }
            var i = 0
            while (i + 2 < idx.size) {
                val a = worldVertex(face, idx[i], scale, worldPosition, worldRotation)
                val b = worldVertex(face, idx[i + 1], scale, worldPosition, worldRotation)
                val c = worldVertex(face, idx[i + 2], scale, worldPosition, worldRotation)
                if (rayHitsTriangle(eye, dir, a, b, c)) crossings++
                i += 3
            }
        }
        return crossings % 2 == 1
    }

    /** Möller–Trumbore: does the ray from [origin] along [dir] hit the triangle [a]/[b]/[c] ahead of the origin? */
    private fun rayHitsTriangle(origin: Vec3, dir: Vec3, a: Vec3, b: Vec3, c: Vec3): Boolean {
        val e1 = b - a
        val e2 = c - a
        val p = dir.cross(e2)
        val det = e1.dot(p)
        if (abs(det) < 1e-8f) return false
        val invDet = 1f / det
        val t = origin - a
        val u = t.dot(p) * invDet
        if (u < 0f || u > 1f) return false
        val q = t.cross(e1)
        val v = dir.dot(q) * invDet
        if (v < 0f || u + v > 1f) return false
        return e2.dot(q) * invDet > 1e-4f
    }

    /** One mesh vertex in world space (local → scaled → rotated → translated). */
    private fun worldVertex(face: MeshFace, vi: Int, scale: Vec3, worldPosition: Vec3, worldRotation: Quat): Vec3 {
        val local = Vec3(face.positions[vi * 3], face.positions[vi * 3 + 1], face.positions[vi * 3 + 2])
        return worldPosition + worldRotation.rotate(scaled(local, scale))
    }

    /**
     * The effective underwater state for one plan (mirror cycle 92 — the
     * trunk's `WaterPrimRenderer.isUnderwaterEffect`, adapted: the bridge
     * plan carries its params): the eye is inside the prim's water volume,
     * unless the description sets `U0` (spec §3, underwater effect off for
     * this prim). An absent `U` leaves the effect on — the region/parcel
     * EEP water has no such toggle to fall back to.
     */
    fun isUnderwaterEffect(plan: Plan.Water, eyeInside: Boolean): Boolean =
        eyeInside && plan.params.underwaterEffect != false

    /** World-space AABB of the mesh: the 8 corners of the local bounds, scaled, rotated, translated. */
    fun worldBounds(mesh: PrimMesh, scale: Vec3, worldPosition: Vec3, worldRotation: Quat): FloatArray? {
        val b = mesh.bounds() ?: return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (cx in 0..1) for (cy in 0..1) for (cz in 0..1) {
            val local = Vec3(
                if (cx == 0) b[0] else b[3],
                if (cy == 0) b[1] else b[4],
                if (cz == 0) b[2] else b[5],
            )
            val w = worldPosition + worldRotation.rotate(scaled(local, scale))
            if (w.x < minX) minX = w.x; if (w.y < minY) minY = w.y; if (w.z < minZ) minZ = w.z
            if (w.x > maxX) maxX = w.x; if (w.y > maxY) maxY = w.y; if (w.z > maxZ) maxZ = w.z
        }
        return floatArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
    }

    /** Water.mat carries this many displacer slots (uDisplacerRect0..3, §3 `d`/`x`/`k`). */
    const val MAX_DISPLACERS = 4

    /**
     * One displacer cut, resolved to world space: the prim's world-space XY
     * footprint as an AABB (minX, minY, maxX, maxY), its world Z range, what
     * it cuts, and its wake strength (spec §3, `d`/`x`/`k`).
     *
     * The footprint is the world AABB of the prim's mesh bounds — for a
     * yaw-rotated box that is wider than the box itself, so the cut covers a
     * slightly larger rectangle than the prim (same caveat as
     * [Plan.Water.boxBounds]; the walls in [wallGeometry] are built from the
     * true corners instead). The cut applies to a water surface at level L
     * only when the prim's Z range straddles L (zMin < L < zMax): a hull
     * sitting in the water cuts it, a prim floating above it or sunk below
     * it does not. The displacer prim's own faces stay drawn — it is a
     * normal prim, not water — and it stays pickable.
     */
    data class DisplacerCutGeometry(
        val rect: FloatArray, // minX, minY, maxX, maxY (world XY)
        val zMin: Float,
        val zMax: Float,
        val cut: DisplacerCut,
        /** Wake strength `k` (spec §3, 0..10); 0 when the description has no `k`. */
        val wakeStrength: Float,
    )

    /** World-space cut geometry for a displacer prim, or null when the prim has no usable bounds. */
    fun displacerCut(
        obj: SimObject,
        settings: WaterPrimSettings,
        mesh: PrimMesh,
        worldPosition: Vec3 = obj.position,
        worldRotation: Quat = obj.rotation,
        scale: Vec3 = obj.scale,
    ): DisplacerCutGeometry? {
        val b = worldBounds(mesh, scale, worldPosition, worldRotation) ?: return null
        return DisplacerCutGeometry(
            rect = floatArrayOf(b[0], b[1], b[3], b[4]),
            zMin = b[2], zMax = b[5],
            cut = settings.displacerCut,
            wakeStrength = settings.wakeStrength ?: 0f,
        )
    }

    /**
     * The displacers that cut the water surface at [waterLevel], most
     * significant first (largest footprint area), capped at [max]
     * ([MAX_DISPLACERS] — the water.mat uniform slots). [want] is the water
     * kind: REGION takes cuts of REGION/BOTH, PRIMS takes PRIMS/BOTH (BOTH
     * and NONE are not valid `want` values and match nothing). A displacer
     * counts only when its Z range straddles the level.
     */
    fun cutsForLevel(
        cuts: List<DisplacerCutGeometry>,
        waterLevel: Float,
        want: DisplacerCut,
        max: Int = MAX_DISPLACERS,
    ): List<DisplacerCutGeometry> =
        cuts.filter { c ->
            (want == DisplacerCut.REGION && (c.cut == DisplacerCut.REGION || c.cut == DisplacerCut.BOTH)) ||
                (want == DisplacerCut.PRIMS && (c.cut == DisplacerCut.PRIMS || c.cut == DisplacerCut.BOTH))
        }.filter { it.zMin < waterLevel && it.zMax > waterLevel }
            .sortedByDescending { (it.rect[2] - it.rect[0]) * (it.rect[3] - it.rect[1]) }
            .take(max)

    /** Description tokens over EEP water; colour/clarity from face 0 (spec §2–§3). D-W1: base Water has no normalMap — default map used. */
    fun resolveParams(settings: WaterPrimSettings, eep: Water, entry: TextureEntry?): ResolvedWaterParams {
        val clarity = WaterPrim.clarityFromEntry(entry)
        return ResolvedWaterParams(
            colour = WaterPrim.faceZeroRgb(entry),
            wallAlpha = WaterPrim.faceZeroAlpha(entry),
            clarity = clarity,
            fogDensity = WaterPrim.fogDensityFromClarity(clarity),
            fogModifier = settings.underwaterFogModifier ?: eep.fogMod.toFloat(),
            waveletNormalScale = settings.waveletNormalScale ?: eep.normalScale.map { it.toFloat() }.toFloatArray(),
            largeWaveDirection = settings.largeWaveDirection ?: eep.wave1Direction.map { it.toFloat() }.toFloatArray(),
            smallWaveDirection = settings.smallWaveDirection ?: eep.wave2Direction.map { it.toFloat() }.toFloatArray(),
            fresnelScale = settings.fresnel?.getOrNull(0) ?: eep.fresnelScale.toFloat(),
            fresnelOffset = settings.fresnel?.getOrNull(1) ?: eep.fresnelOffset.toFloat(),
            refractionAbove = settings.refractionAbove ?: eep.scaleAbove.toFloat(),
            refractionBelow = settings.refractionBelow ?: eep.scaleBelow.toFloat(),
            blurMultiplier = settings.blurMultiplier ?: eep.blurMultiplier.toFloat(),
            normalMapId = settings.normalMapId ?: WaterPrim.DEFAULT_NORMAL_MAP,
            refractionMode = settings.refractionMode,
            refractionDepth = settings.refractionDepth,
            dispersion = settings.dispersion,
            windSpeed = settings.windSpeed,
            windRotation = settings.windRotation,
            turbulence = settings.turbulence,
            timeScale = settings.timeScale,
            caustics = settings.caustics,
            volumetricLighting = settings.volumetricLighting,
            dynamicWaves = settings.dynamicWaves,
            underwaterEffect = settings.underwaterEffect,
        )
    }

    /** Mean of the face's vertex normals, or null when the face has no vertices. */
    private fun meanNormal(face: MeshFace): Vec3? {
        if (face.vertexCount == 0) return null
        var x = 0f; var y = 0f; var z = 0f
        for (i in 0 until face.vertexCount) {
            x += face.normals[i * 3]; y += face.normals[i * 3 + 1]; z += face.normals[i * 3 + 2]
        }
        return Vec3(x, y, z).normalized()
    }

    /** Inverse-transpose normal transform for a diagonal scale (guarded against a zero axis). */
    private fun scaledNormal(n: Vec3, scale: Vec3): Vec3 {
        val sx = if (abs(scale.x) < 1e-6f) 1e-6f else scale.x
        val sy = if (abs(scale.y) < 1e-6f) 1e-6f else scale.y
        val sz = if (abs(scale.z) < 1e-6f) 1e-6f else scale.z
        return Vec3(n.x / sx, n.y / sy, n.z / sz).normalized()
    }

    private fun scaled(v: Vec3, scale: Vec3): Vec3 = Vec3(v.x * scale.x, v.y * scale.y, v.z * scale.z)
}

/**
 * The shell-side plan cache: one [WaterPrimRender.Plan] per marked prim,
 * keyed by local id — the feed point for `SceneRenderer.drawObjects`.
 * The session feeds it: on object update, `WaterPrim.isWaterMarker(obj.text)`
 * gates entry; on description arrival (`ObjectProperties.description`) the
 * settings parse and [WaterPrimRender.planFor] runs against
 * `PrimVolume.build(obj.params)` and the region EEP water
 * (`Env.DEFAULT_WATER` until the region environment lands per object).
 * Displacers and NotWater plans are cached too (a displacer that stops being
 * one must drop its cut). Prune on region change / object removal.
 * Hide-marked-prim-faces + draw-water-on-surface-faces was built in mirror
 * cycle 87 ([SceneRenderer.drawWaterPrims]); the finite-box side walls
 * were built in mirror cycle 88 ([SceneRenderer.drawWaterPrimWalls]).
 */
class WaterPrimPlanCache {
    private val plans = HashMap<Long, WaterPrimRender.Plan>()

    fun put(localId: Long, plan: WaterPrimRender.Plan) {
        plans[localId] = plan
    }

    fun planFor(localId: Long): WaterPrimRender.Plan? = plans[localId]

    fun waterPlans(): List<WaterPrimRender.Plan.Water> =
        plans.values.filterIsInstance<WaterPrimRender.Plan.Water>()

    fun displacers(): List<WaterPrimRender.Plan.Displacer> =
        plans.values.filterIsInstance<WaterPrimRender.Plan.Displacer>()

    fun remove(localId: Long) {
        plans.remove(localId)
    }

    fun prune(knownLocalIds: Set<Long>) {
        plans.keys.retainAll(knownLocalIds)
    }

    fun clear() {
        plans.clear()
    }

    val size: Int get() = plans.size
}
