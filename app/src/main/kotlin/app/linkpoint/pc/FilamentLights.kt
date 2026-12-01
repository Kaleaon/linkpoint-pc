package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.Vec3
import kotlin.math.PI

/**
 * Filament light entities (design §6, E-3 renderer remainder — mirror
 * cycle 19).
 *
 * This is the Windows shell-side mirror of the Android trunk's
 * `core/scene/FilamentLights.kt` + `WorldRenderer.syncLights`
 * (Linkpoint-Android remote main 022cacfc, sessions 238/239): the same
 * resolver, the same candela calibration, the same spot cone, the same
 * applied-spec reconcile. Pinned official viewer cf58687
 * (`pipeline.cpp` / `llvovolume.cpp` / `class1/deferred/deferredUtil.glsl`,
 * via the Android spec-capture) and Filament 1.53.4 `LightManager` API
 * (`tools/filament/v1.53.4/.../LightManager.h`).
 *
 * WINUI 3 FILAMENT SHELL — SPEC-ONLY HERE. The bridge app in this repo
 * is a forward-GL JVM renderer; it has no Filament engine, so no light
 * entity is ever created by the bridge. [FilamentLightSync] is the
 * platform-neutral reconcile model the WinUI 3 Filament shell will
 * drive with a real [FilamentLightBackend]; the bridge runs it in
 * spec-only mode (backend null) so the resolver, the cone, the
 * cadence and the applied-spec tracking are all exercised and
 * selftested, and the status line counts the lights the model holds.
 * Nothing here claims a Filament entity exists on Windows until the
 * WinUI 3 shell supplies the backend and Joe runs it on his PC.
 *
 * SHELL-SIDE STAND-IN (same as PunctualLights.kt): the base core
 * decodes no 0x20/0x40 payloads (only `SimObject.hasLight`), so the
 * store is empty on the live grid until the base E-3 port lands and
 * the shell feeds payloads in through [SceneRenderer.ingestLight].
 * With an empty store the resolver returns nothing and the sync
 * holds zero entities — nothing here fakes a light.
 *
 * Traps NOT copied (from the Android landing record + the cycle-5
 * piece): `mCutoff` unused in the deferred spot path (forward
 * hard-codes SpotCutoff 90 + SpotExponent 2); intensity baked into
 * RGB (`getLightLinearColor` = RGB × alpha); ×3.25 in all three
 * deferred PBR shaders, `pbrCalcPointLightOrSpotLight` (×3.0) NOT
 * called by any deferred shader; `DEFERRED_LIGHT_FALLOFF` = 0.5f at
 * `pipeline.cpp:240`; size = radius × 1.5, falloff uniform = stored ×
 * 0.5; 16-per-pass batching is a deferred-G-buffer artefact with no
 * forward analogue — batching IS selection + 256 cap. Fade
 * (`LIGHT_FADE_TIME` = 0.2f, scales colour ONLY in the forward path,
 * deferred gates membership only) is NOT in this chunk — the bridge
 * fader ([NearbyLightFader], mirror cycle 12) already supplies the
 * per-frame visibility this sync multiplies into candela, exactly as
 * the Android trunk does; a future fade chunk owns nothing new here.
 * Projection texture / focus / ambiance ARE in this chunk
 * (mirror cycle 29, [SpotProjector.kt]): the pure resolver, the
 * per-sync residency prefetch, and the bound-projector selection.
 * The material-side `postLighting` term that CONSUMES the bound
 * projector landed in mirror cycle 31 (the lit program's
 * `LIT_FRAGMENT` in SceneRenderer.kt), and so did the Filament
 * spot-entity suppression for the bound projector: the sync excludes
 * it from the spec list the entity sync receives, so the stale sweep
 * destroys any entity it held — keeping the entity AND adding the
 * term would double-count, and suppressing without the term would
 * make textured spots dark. Spot shadows ARE
 * in this chunk (mirror cycle 25, [SpotShadow.kt]): the ≤ 2 winners
 * are selected per sync and the sync rebuilds an entity when it wins
 * or loses a slot — Filament 1.53.4 has no `setCastShadows`, only
 * `Builder.castShadows`.
 */

/** Far clip for the deferred-mode nearby selection (`RenderFarClip`). */
const val LIGHT_FAR_CLIP = 256f

/** Synced-entity cap = `RenderLocalLightCount` default (viewer) — the trunk's batching. */
const val MAX_SYNCED_LIGHTS = LOCAL_LIGHT_COUNT_DEFAULT

/** Filament's silent minimum spot-cone half-angle, 0.5° (`LightManager.h`). */
const val SPOT_CONE_MIN_RAD = 0.00873f

/** Filament's maximum spot-cone half-angle, π/2 (`LightManager.h`). */
const val SPOT_CONE_MAX_RAD = PI.toFloat() / 2f

/**
 * Candela calibration: `filamentIntensityCandela` is chosen so the Filament
 * radiance equals the viewer's PBR radiance at half the influence size
 * (`lightDist = size/2`, `size = radius × 1.5`):
 * viewer = 3.25 × `legacyDistanceAttenuation(0.5, falloff×0.5)` × colour × alpha;
 * Filament = candela / d² × (1 − (d/falloff)⁴)² with d = size/2, falloff = size,
 * so the window is (1 − 0.5⁴)² = 0.87890625 and d² = (0.75×radius)² = 0.5625×radius²;
 * 0.5625 / 0.87890625 = 0.64 exactly. The two reference points (half-size and
 * full radius) agree within ~7%, so the constant is robust; the SHAPES differ
 * (Filament inverse-square + quartic window vs the viewer's legacy ramp), so
 * brightness diverges near the light (Filament hotter as d→0) and at the edge —
 * documented deviation, not a bug.
 */
const val FILAMENT_INTENSITY_CALIBRATION = 0.64f

/** One light as a Filament light entity (world space, linear colour). */
data class FilamentLightSpec(
    val localId: Long,
    val isSpot: Boolean,
    val position: Vec3,
    /** Spot direction (unit, world space); null for point lights. */
    val direction: Vec3?,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Colour alpha = intensity (viewer: no separate intensity field); the projector's linear colour is colorRGB × colorA. */
    val colorA: Float = 1f,
    /** Luminous intensity in candela (Filament `intensityCandela`). */
    val intensityCandela: Float,
    /** Falloff distance = the viewer's discard radius (`radius × 1.5`). */
    val falloff: Float,
    /** Viewer distance-attenuation falloff = stored `LightParams.falloff` × 0.5 (the deferred shader uniform); distinct from [falloff], which is Filament's falloff distance. */
    val lightFalloff: Float = 0f,
    /** Light radius (the `LightParams` radius; the spot-shadow priority uses it). */
    val radius: Float,
    /** Spot cone half-angles in radians; equal (hard edge) for spots, 0 for points. */
    val spotInner: Float,
    val spotOuter: Float,
    /** Projection texture id for the future projector pass; null when none. */
    val projectionTexture: Uuid?,
)

/**
 * Luminous intensity in candela for a [LightParams], calibrated to the viewer
 * at half the influence size (see [FILAMENT_INTENSITY_CALIBRATION]).
 * Colour is NOT included — Filament takes it separately via `.color()`.
 */
fun filamentIntensityCandela(params: LightParams): Float {
    val viewerAtHalf = 3.25f *
        legacyDistanceAttenuation(0.5f, params.falloff * DEFERRED_LIGHT_FALLOFF)
    return viewerAtHalf * FILAMENT_INTENSITY_CALIBRATION *
        params.radius * params.radius * params.intensity
}

/**
 * Spot cone half-angles from a [LightImageParams]: outer = `fov/2` (vertical
 * half-angle; default `fov` π/2 → 45°), inner = outer (hard edge — the
 * viewer's cone test is binary). Both clamped to Filament's documented range
 * [SPOT_CONE_MIN_RAD]..[SPOT_CONE_MAX_RAD]. Null image → the ctor default
 * `fov` π/2 (defensive; a real spot always carries an image block).
 */
fun spotConeAngles(image: LightImageParams?): Pair<Float, Float> {
    val fov = image?.fov ?: (PI.toFloat() / 2f)
    val outer = (fov / 2f).coerceIn(SPOT_CONE_MIN_RAD, SPOT_CONE_MAX_RAD)
    return outer to outer
}

/**
 * Map the (already closest-first) nearby lights to Filament entity specs.
 * Applies the [MAX_SYNCED_LIGHTS] cap first — the viewer caps `mNearbyLights` at
 * `RenderLocalLightCount` before the per-light render skips — then drops the
 * lights the viewer skips at render time: radius ≤ 0 (`renderDeferredLighting`
 * `:8731` skips `s ≤ 0.001`) and effective linear colour × intensity < 0.001
 * (the intensity gate, `calc_light_dist`, plus the colour~0 skip, `:8726`).
 *
 * NOTE the two-stage shape, do not "fix" it: [selectNearbyLights] does NOT
 * exclude a radius-0 light (the forward path keeps it — pinned by the
 * cycle-5 selftest), but this resolver DOES drop it, because the
 * viewer's render-time skip fires after selection. Selection and
 * render-skip are different gates.
 */
fun resolveFilamentLights(nearby: List<NearbyLight>): List<FilamentLightSpec> {
    val out = ArrayList<FilamentLightSpec>(minOf(nearby.size, MAX_SYNCED_LIGHTS))
    for (n in nearby.take(MAX_SYNCED_LIGHTS)) {
        val p = n.params
        if (p.radius <= 0f) continue
        val eff = maxOf(p.colorR, p.colorG, p.colorB) * p.intensity
        if (eff < LIGHT_MIN_INTENSITY) continue
        val spot = n.image?.isSpotlight == true
        val (inner, outer) = if (spot) spotConeAngles(n.image) else 0f to 0f
        out += FilamentLightSpec(
            localId = n.localId,
            isSpot = spot,
            position = n.position,
            direction = if (spot) n.spotDirection.normalized() else null,
            colorR = p.colorR,
            colorG = p.colorG,
            colorB = p.colorB,
            colorA = p.intensity,
            intensityCandela = filamentIntensityCandela(p),
            falloff = lightSize(p.radius, deferred = true),
            lightFalloff = p.falloff * DEFERRED_LIGHT_FALLOFF,
            radius = p.radius,
            spotInner = inner,
            spotOuter = outer,
            projectionTexture = if (spot) n.image?.texture else null,
        )
    }
    return out
}

/**
 * The Filament side of the sync, as the WinUI 3 shell implements it
 * (`LightManager.Builder`, Filament 1.53.4). The sync model calls
 * exactly these operations and nothing else — a backend that does
 * more (e.g. shadows beyond the passed flag) is out of contract.
 *
 * `castShadows` is a parameter, not a suggestion: the sync passes
 * `true` only for the ≤ 2 winning spots of this sync (see
 * [SpotShadow.kt] — gated on shadow detail ≥ 2, selected by
 * projected pixel area) and `false` for everything else, including
 * every point light and the sun (sun shadows are a later chunk).
 * A backend that ignores it and enables shadows elsewhere breaks
 * the contract — the selftest's recording backend pins the flag on
 * every create.
 */
interface FilamentLightBackend {
    /** Create one entity from [spec] at [visibility]; returns an opaque entity handle. Must build with `castShadows(castShadows)` — true only for a winning spot (see the contract above). */
    fun create(spec: FilamentLightSpec, visibility: Float, castShadows: Boolean): Long
    /** Re-issue a moved/changed entity in place (same type — a point↔spot flip never reaches here). */
    fun update(entity: Long, spec: FilamentLightSpec, visibility: Float)
    /** Fade tick only: the spec is unchanged, only the visibility moved. */
    fun setIntensity(entity: Long, intensityCandela: Float)
    /** Destroy one entity (teardown, stale removal, point↔spot flip). */
    fun destroy(entity: Long)
}

/** One [FilamentLightSync.sync] pass, for the status line and the selftest. */
data class FilamentLightSyncResult(
    val created: Int,
    val updated: Int,
    val intensityOnly: Int,
    val destroyed: Int,
    /** Entities held after this pass. */
    val held: Int,
)

/**
 * The entity reconcile, mirroring Android `WorldRenderer.syncLights`:
 * applied-spec tracking by local id — only re-issues what moved.
 * A spec change re-issues position/colour/intensity/falloff (and the
 * spot direction + cone for spots); a visibility-only change
 * re-issues the candela alone (the fade tick); a point↔spot flip
 * destroys + recreates (there is no `LightManager.setType`); a
 * shadow-slot flip destroys + recreates too (there is no
 * `LightManager.setCastShadows` — only `Builder.castShadows`, so
 * winning or losing one of the 2 spot shadow slots rebuilds the
 * entity, tracked in [appliedLightShadow] beside the spec — the
 * Android trunk's `appliedLightShadow` pattern, sessions 241/242);
 * a light that leaves the spec list is destroyed; [teardown]
 * destroys every held entity.
 *
 * [backend] null = spec-only mode (the bridge): the reconcile runs,
 * the counts are real, but no entity is created — the held "handle"
 * is the local id itself as a placeholder, never passed to a backend.
 * A real backend (WinUI 3 Filament shell) supplies entity handles.
 *
 * The sync itself is cadence-agnostic: the caller drives it on the
 * scene-version / 500 ms cadence ([SceneRenderer.syncFilamentLights]).
 * The fade tick is per-frame in the bridge already ([NearbyLightFader]
 * runs every frame); the visibility map this sync receives is the
 * frame's, so a fade still moves the candela within one sync pass.
 * [shadowWinners] is the caller-selected ≤ 2 winning spot localIds
 * ([selectSpotShadowLights]); a point light listed there never wins
 * — the flag is applied only to spots.
 */
class FilamentLightSync(private val backend: FilamentLightBackend? = null) {
    private val entities = HashMap<Long, Long>()
    private val appliedSpecs = HashMap<Long, FilamentLightSpec>()
    private val appliedVisibility = HashMap<Long, Float>()
    private val appliedLightShadow = HashMap<Long, Boolean>()

    /** Entities currently held (0 until the base export lands lights). */
    val lightCount: Int get() = entities.size

    /** The localIds currently holding a spot shadow slot (empty until a winner syncs). */
    fun shadowWinners(): Set<Long> = appliedLightShadow.filterValues { it }.keys.toSet()

    /** Reconcile the held entities against [specs] (closest first). */
    fun sync(
        specs: List<FilamentLightSpec>,
        visibilityById: Map<Long, Float>,
        shadowWinners: Set<Long> = emptySet(),
    ): FilamentLightSyncResult {
        var created = 0
        var updated = 0
        var intensityOnly = 0
        var destroyed = 0
        val keep = HashSet<Long>()
        for (spec in specs) {
            keep += spec.localId
            val visibility = visibilityById[spec.localId] ?: 1f
            // Spots only: the viewer's 2 maps are spot maps only
            // (mShadowSpotLight[2]) — a point id in the winners set
            // never casts.
            val castsShadow = spec.isSpot && spec.localId in shadowWinners
            val existing = entities[spec.localId]
            if (existing == null) {
                val handle = backend?.create(spec, visibility, castsShadow) ?: spec.localId
                entities[spec.localId] = handle
                appliedSpecs[spec.localId] = spec
                appliedVisibility[spec.localId] = visibility
                appliedLightShadow[spec.localId] = castsShadow
                created++
            } else if (appliedSpecs[spec.localId] != spec || appliedLightShadow[spec.localId] != castsShadow) {
                val applied = appliedSpecs[spec.localId]
                if (applied == null || applied.isSpot != spec.isSpot || appliedLightShadow[spec.localId] != castsShadow) {
                    // No LightManager.setType / setCastShadows: a
                    // point↔spot flip or a shadow-slot flip rebuilds
                    // the entity.
                    backend?.destroy(existing)
                    val handle = backend?.create(spec, visibility, castsShadow) ?: spec.localId
                    entities[spec.localId] = handle
                    destroyed++
                    created++
                } else {
                    backend?.update(existing, spec, visibility)
                    updated++
                }
                appliedSpecs[spec.localId] = spec
                appliedVisibility[spec.localId] = visibility
                appliedLightShadow[spec.localId] = castsShadow
            } else if (appliedVisibility[spec.localId] != visibility) {
                // Fade tick only: the spec is unchanged, only the visibility moved.
                backend?.setIntensity(existing, spec.intensityCandela * visibility)
                appliedVisibility[spec.localId] = visibility
                intensityOnly++
            }
        }
        // Collect first: destroying removes from entities, which must
        // not happen while iterating its keys.
        val stale = entities.keys.filter { it !in keep }
        for (localId in stale) {
            backend?.destroy(entities.getValue(localId))
            entities.remove(localId)
            appliedSpecs.remove(localId)
            appliedVisibility.remove(localId)
            appliedLightShadow.remove(localId)
            destroyed++
        }
        return FilamentLightSyncResult(created, updated, intensityOnly, destroyed, entities.size)
    }

    /** Destroy one light immediately (its object was killed — the shell analogue of the viewer's LIGHT-state drop). */
    fun forget(localId: Long) {
        val entity = entities.remove(localId) ?: return
        backend?.destroy(entity)
        appliedSpecs.remove(localId)
        appliedVisibility.remove(localId)
        appliedLightShadow.remove(localId)
    }

    /** Destroy every held entity (logout / region change / renderer teardown). Returns the count destroyed. */
    fun teardown(): Int {
        val count = entities.size
        for (entity in entities.values) backend?.destroy(entity)
        entities.clear()
        appliedSpecs.clear()
        appliedVisibility.clear()
        appliedLightShadow.clear()
        return count
    }
}
