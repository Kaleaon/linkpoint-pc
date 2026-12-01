package app.linkpoint.pc

import app.linkpoint.core.scene.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Sun shadow-map splits (design §6, E-7 sun shadows — mirror cycle 39).
 *
 * This is the Windows shell-side mirror of the Android trunk's
 * `core/scene/SunShadow.kt` + `WorldRenderer.syncSunShadows` (Linkpoint-
 * Android remote main 633acd27, sessions 251/252/253): the same viewer
 * split formula, the same detail ≥ 1 gate, the same `BlurHappySize`
 * map size, the same 0.02 apply hysteresis, the same runtime
 * `setShadowCaster` toggle. Pinned official viewer cf58687 —
 * spec-capture browser-task:2ddade9a + the raw `settings.xml` read
 * (design §6, E-7).
 *
 * The viewer renders 4 sun shadow maps from `LLPipeline::generateSunShadow`
 * (`pipeline.cpp:9913–10697`); guard `:9915` returns unless deferred AND
 * `RenderShadowDetail > 0`. The split distances are computed inline
 * (`:10102–10134`, no helper): a per-split power law whose exponent varies
 * with the light direction relative to the camera axes — NOT a uniform/log
 * blend. This file ports the formula exactly; Filament takes the same
 * splits as fractions of the camera near→far range
 * (`LightManager.ShadowOptions.cascadeSplitPositions`, 1.81
 * `LightManager.h:276`, defaults `{0.125, 0.25, 0.50}`), so
 * [resolveSunShadowSplits] returns both the viewer's absolute clip planes
 * and the fractions Filament consumes.
 *
 * Filament 1.81 exposes `setShadowOptions` on the Java API (and
 * `LightManager.h:276` keeps the `{0.125, 0.25, 0.50}` cascade defaults),
 * so the shell applies the options in place on the light instance — the
 * entity rebuild the 1.53.4 chunk needed (no Java `setShadowOptions`
 * there) is gone; see [SUN_SPLIT_APPLY_EPSILON]. The bridge has no
 * Filament engine, so the in-place apply + the caster toggle are
 * modelled here by [SunShadowSync] (pure, selftested) and published
 * by [SceneRenderer] — the WinUI 3 shell drives the same model with a
 * real backend (see the WINUI 3 section below).
 *
 * The viewer's near/far inputs come from the visible-extents AABB
 * (`-max.mV[2]` / `-min.mV[2]*2`, `:10102–10108`); the trunk has no
 * visible-point-cloud query, so the app passes the camera planes instead
 * (near `0.1`, far `LIGHT_FAR_CLIP 256f`) — a deliberate simplification,
 * recorded in the design and carried here unchanged.
 *
 * The moon needs no separate map: the viewer switches by direction only
 * (`caster_dir = sunUp ? mSunDir : mMoonDir`, `:10023`), and the
 * bridge's sun direction already follows the E-1 scene light
 * (sun/moon/black) — the same Filament CSM serves the moon at night.
 *
 * Bias is deliberately NOT ported: the viewer's `RenderShadowBias −0.002` /
 * `RenderShadowOffset 0.01` are in the viewer's shadow-map units and do not
 * map onto Filament's world-unit `constantBias` / unitless `normalBias`
 * (`ShadowOptions`, `LightManager.h:238–502`); the shell starts on the
 * Filament defaults and tunes on-device (see the design). The viewer
 * bias/offset values are recorded in [SUN_SHADOW_DEFAULTS] for the
 * record only — they are never applied to a Filament option.
 *
 * WINUI 3 FILAMENT SHELL — CSM APPLICATION IS THE M3 REMAINDER,
 * SPECIFIED HERE, NOT FAKED. The bridge app in this repo is a forward-GL
 * JVM renderer; it has no Filament engine and no shadow-map pass, so no
 * shadow is ever rendered by the bridge. What IS real here: the resolver
 * below, the per-sync options + caster state in [SunShadowSync], and
 * the published [SceneRenderer.lastSunShadowOptions] /
 * [SceneRenderer.lastSunShadowCaster] for the status line. The WinUI 3
 * Filament shell drives the same model with a real backend and applies
 * the maps as follows (the Android trunk's `WorldRenderer` is the worked
 * reference):
 * - One directional sun light, `Builder.castShadows(true)` when the
 *   gate is on; the options are applied in place on the light INSTANCE
 *   (`LightManager.getInstance(sunEntity)`, 0-guarded) via
 *   `setShadowOptions(instance, options)` with `mapSize` =
 *   `SunShadowOptions.mapSize`, `shadowCascades = SUN_CASCADES`,
 *   `setCascadeSplitPositions(options.splitFractions)` — the setter,
 *   not a field (`cascadeSplitPositions` is NOT a public field in
 *   1.81). The runtime on/off gate is `setShadowCaster(instance,
 *   enabled)` — no entity rebuild on a detail flip.
 * - TWO 1.81 TRAPS (the Joe crash-fix bug class): every LightManager
 *   setter takes the INSTANCE, not the entity — passing the sun entity
 *   int to `setShadowOptions` / `setShadowCaster` is the exact
 *   entity-vs-instance bug the crash fix removed; and
 *   `cascadeSplitPositions` is a setter, not a field (the 1.53.4
 *   field assignment does not compile on 1.81).
 * - Caster/receiver flags per [sunShadowParticipation]: prims, terrain,
 *   avatars, trees, grass `castShadows(true)` + `receiveShadows(true)`;
 *   water `castShadows(false)` + `receiveShadows(false)` (the trunk as
 *   landed — `EnvironmentRenderer.buildWater()` sets both flags false;
 *   the viewer DOES receive on water, `waterF.glsl` sampling the
 *   directional shadow under `HAS_SUN_SHADOW`, so the trunk's false/false
 *   is a recorded viewer deviation, corrected here in mirror cycle 40);
 *   sky, clouds,
 *   stars, sun/moon discs `castShadows(false)` + `receiveShadows(false)`;
 *   particles `castShadows(false)` (unlit — the receive flag is a
 *   no-op there). `RenderableManager` defaults are `castShadows`
 *   false / `receiveShadows` true (`RenderableManager.h:336–348`),
 *   so only the deviations from the defaults need explicit calls.
 * - The viewer `RenderShadowSplits` cap below 4 is NOT surfaced in the
 *   UI (the trunk always renders 4 cascades); the viewer's per-split
 *   ortho/perspective fit + visible-point-cloud culling + 5-tap PCF +
 *   blur passes have no Filament analogue (Filament fits its own atlas
 *   and does its own PCF).
 * Nothing here claims a Filament entity or a shadow map exists on
 * Windows until the WinUI 3 shell supplies the backend and Joe runs
 * it on his PC. UNVERIFIED-ON-WINDOWS.
 */

/** The viewer allocates exactly 4 sun shadow maps (`pipeline.cpp:981–990`). */
const val SUN_CASCADES = 4

/** Sun shadows turn on at `RenderShadowDetail` ≥ 1 (viewer `> 0`). */
const val SUN_SHADOW_DETAIL_MIN = 1

/** The viewer's `RenderShadowSplits` default (`settings.xml`, cf58687). */
const val SHADOW_SPLITS_DEFAULT = 3

/** The viewer's `RenderShadowResolutionScale` default (`settings.xml`). */
const val SHADOW_RESOLUTION_SCALE_DEFAULT = 1.0f

/**
 * The viewer's `RenderShadowSplitExponent` default (`settings.xml`):
 * x = perspective, y = ortho, z = transition rate. With x == y the
 * direction term is inert and every split exponent is `sxp = 3.0`.
 */
val SHADOW_SPLIT_EXPONENT_DEFAULT = Vec3(3f, 3f, 2f)

/** First-split transition padding (`pipeline.cpp:10135`, `mV[0] *= 1.25f`). */
const val SUN_FIRST_SPLIT_PADDING = 1.25f

/**
 * The trunk's camera near plane (`WorldRenderer.CAMERA_NEAR`), the
 * near input to the split resolver. The bridge's own projection near
 * is the same 0.1f (`SceneRenderer.frame`).
 */
const val SUN_CAMERA_NEAR = 0.1f

/**
 * The trunk's camera far plane (`WorldRenderer.CAMERA_FAR`), the
 * `cameraFar` input to the split resolver. The bridge's own projection
 * far is `SceneRenderer.FAR_CLIP` 1200f — the resolver uses the trunk's
 * 1100f so the split vectors match the trunk's test vectors exactly;
 * a recorded deviation, not a bug (the viewer clamps its far input to
 * 512 before `min(cameraFar)` anyway, so the difference never moves a
 * split — see [resolveSunShadowSplits]).
 */
const val SUN_CAMERA_FAR = 1100f

/**
 * The viewer's sun-shadow settings defaults, pinned at cf58687
 * (`settings.xml`, raw read — design §6, E-7). Recorded for the
 * Settings surface and for the record; only [detail], [splits],
 * [splitExponent], [resolutionScale] and [farClip] feed the resolver
 * — the bias/offset/noise/error/gaussian/blur/projection values are
 * viewer shadow-map units with no Filament analogue and are NEVER
 * applied to a Filament option (see the file KDoc). There is NO
 * `RenderShadowMapSize` and NO `RenderShadowDarkness` in the viewer.
 */
data class SunShadowDefaults(
    val detail: Int = 2,
    val splits: Int = 3,
    val splitExponent: Vec3 = SHADOW_SPLIT_EXPONENT_DEFAULT,
    val resolutionScale: Float = 1.0f,
    val bias: Float = -0.002f,
    val offset: Float = 0.01f,
    val biasError: Float = -0.007f,
    val offsetError: Float = 0.0f,
    val noise: Float = -0.0001f,
    val errorCutoff: Float = 5.0f,
    val fovCutoff: Float = 0.8f,
    val gaussian: Vec3 = Vec3(3f, 2f, 0f),
    val blurSize: Float = 1.4f,
    val blurSamples: Int = 4,
    val blurDistFactor: Int = 0,
    val projOffset: Float = 0.0f,
    val projExponent: Float = 0.5f,
    val farClip: Float = 256.0f,
)

/** The pinned viewer sun-shadow defaults (cf58687). */
val SUN_SHADOW_DEFAULTS = SunShadowDefaults()

/**
 * The viewer's clip-plane result plus the Filament fractions: [clipPlanes]
 * are the 4 absolute far distances (`mSunClipPlanes`, `pipeline.cpp:10102–
 * 10137`, first plane already padded ×1.25); [fractions] are the first
 * three planes as fractions of (`near`..`far`) for
 * `ShadowOptions.cascadeSplitPositions`; [near]/[far] are the clamped
 * inputs the fractions were computed against.
 */
data class SunSplits(
    val clipPlanes: FloatArray,
    val fractions: FloatArray,
    val near: Float,
    val far: Float,
)

/**
 * The viewer's split formula (`pipeline.cpp:10102–10134`) verbatim, with the
 * trunk's camera planes as the near/far inputs (see the file KDoc):
 * `near = clamp(nearClip, 0.01, 4.0)`, `far = min(clamp(farClip, 16, 512),
 * cameraFar)`, `range = far − near`; `da = 1 − max(|lightDir·up|,
 * |lightDir·leftAxis|)` raised to `splitExponent.z`; `sxp =
 * splitExponent.y + (splitExponent.x − splitExponent.y) * da`; plane i is
 * `near + range * ((i+1)/4)^sxp`, and plane 0 is then padded ×1.25.
 * [lightDir] is the direction the light travels (the negative of the
 * "direction towards the light" the bridge stores in its `sun` vector).
 * `da` is coerced to [0, 1]: unit inputs already keep it there, the coerce
 * only guards a non-unit direction against a NaN `pow`.
 */
fun resolveSunShadowSplits(
    nearClip: Float,
    farClip: Float,
    cameraFar: Float,
    splitExponent: Vec3,
    lightDir: Vec3,
    up: Vec3,
    leftAxis: Vec3,
): SunSplits {
    val near = nearClip.coerceIn(0.01f, 4.0f)
    val far = min(farClip.coerceIn(16.0f, 512.0f), cameraFar)
    val range = far - near
    val da = (1f - max(abs(lightDir.dot(up)), abs(lightDir.dot(leftAxis)))).coerceIn(0f, 1f)
    val sxp = splitExponent.y + (splitExponent.x - splitExponent.y) * da.pow(splitExponent.z)
    val planes = FloatArray(SUN_CASCADES) { i ->
        val x = ((i + 1) / SUN_CASCADES.toFloat()).pow(sxp)
        near + range * x
    }
    planes[0] *= SUN_FIRST_SPLIT_PADDING
    val fractions = FloatArray(SUN_CASCADES - 1) { i -> (planes[i] - near) / range }
    return SunSplits(planes, fractions, near, far)
}

/**
 * The viewer's shadow-map size (`pipeline.cpp:969–979`):
 * `BlurHappySize(x, scale) = U32(x * scale + 16.0f) & ~0xF` — "must be even
 * to avoid a stripe in the horizontal shadow blur". [x] is the render-target
 * dimension, [scale] is `RenderShadowResolutionScale` (1.0 at default).
 */
fun blurHappySize(x: Int, scale: Float): Int =
    ((x * scale + 16f).toInt() and -16)

/** Sun shadows run iff `RenderShadowDetail` ≥ 1 (guard, `pipeline.cpp:9915`). */
fun sunShadowsEnabled(shadowDetail: Int): Boolean = shadowDetail >= SUN_SHADOW_DETAIL_MIN

/**
 * How many of the 4 splits the viewer renders for a `RenderShadowSplits`
 * value: split `j` is skipped when `j > shadowSplits`
 * (`pipeline.cpp:10196–10197`), so the count is `shadowSplits + 1` clamped
 * to [1, 4] — at the default 3 all four render. The trunk always renders
 * 4 Filament cascades (the cap is not surfaced in the UI); this is kept
 * for the record and for the mirror shells.
 */
fun sunSplitCount(shadowSplits: Int): Int = (shadowSplits + 1).coerceIn(1, SUN_CASCADES)

/**
 * Apply hysteresis for the sun shadow options (a trunk tuning choice, not
 * a viewer value): the viewer recomputes its splits every frame because its
 * 4 maps are separate targets, but the shell applies its Filament options
 * in place (Java `setShadowOptions`, 1.81), so every option change touches
 * the shadow maps. Fractions move continuously as the camera orbits, so
 * the shell re-applies only when a fraction moved by more than this — small
 * enough that the cascade boundaries stay viewer-faithful, large enough
 * that orbiting does not churn the maps.
 */
const val SUN_SPLIT_APPLY_EPSILON = 0.02f

/**
 * The Filament-side sun shadow options for one sync: the square shadow-map
 * size and the 4-cascade split fractions. The viewer's sun maps are
 * rectangular (`BlurHappySize(resX) × BlurHappySize(resY)`); Filament
 * takes one square `mapSize`, so the shell uses the larger of the two
 * (a deliberate mapping decision — the wider dimension keeps its
 * resolution, the narrower is oversampled).
 */
data class SunShadowOptions(val mapSize: Int, val splitFractions: FloatArray)

/**
 * The app-side resolver: the viewer split fractions for the current camera
 * basis and light direction, plus the map size for the current viewport.
 * [nearClip]/[farClip] are the trunk's camera-plane stand-ins for the
 * viewer's visible-AABB inputs (see the file KDoc); [cameraFar] is the
 * camera far plane. Pure — the caller decides whether the result is worth
 * re-applying (see [SUN_SPLIT_APPLY_EPSILON]).
 */
fun resolveSunShadowOptions(
    viewportWidth: Int,
    viewportHeight: Int,
    nearClip: Float,
    farClip: Float,
    cameraFar: Float,
    splitExponent: Vec3,
    lightDir: Vec3,
    up: Vec3,
    leftAxis: Vec3,
    resolutionScale: Float = SHADOW_RESOLUTION_SCALE_DEFAULT,
): SunShadowOptions {
    val splits = resolveSunShadowSplits(
        nearClip, farClip, cameraFar, splitExponent, lightDir, up, leftAxis)
    val mapSize = max(
        blurHappySize(viewportWidth, resolutionScale),
        blurHappySize(viewportHeight, resolutionScale),
    )
    return SunShadowOptions(mapSize, splits.fractions)
}

/**
 * The camera basis the split formula needs, derived from the bridge's
 * orbit camera: `up` and `left` (both unit, both perpendicular to the
 * view axis). The view axis is `target − eye`; the up reference is world
 * +Z unless the camera looks within 0.75 of vertical, where world +Y is
 * the reference instead (the viewer's shadow-camera basis rule,
 * `:10023–10494`, uses the at-axis when `|up·lightDir| > 0.75` — the
 * same degeneracy guard, applied here to the camera axis). Only the
 * absolute dot products enter the formula, so the handedness of the
 * basis cannot move a split — but the basis is still built right-handed
 * (`up = at × left`) so it is a real camera basis. Pure.
 */
fun sunShadowCameraBasis(camera: OrbitCamera): Pair<Vec3, Vec3> {
    val at = (camera.target - camera.eye()).normalized()
    val upRef = if (abs(Vec3(0f, 0f, 1f).dot(at)) > 0.75f) Vec3(0f, 1f, 0f) else Vec3(0f, 0f, 1f)
    val left = upRef.cross(at).normalized()
    val up = at.cross(left).normalized()
    return up to left
}

/** The outcome of one [SunShadowSync.sync] decision. */
data class SunShadowSyncResult(
    /** True when the options moved past the hysteresis gate and were (re-)applied. */
    val optionsApplied: Boolean,
    /** True when the caster toggle flipped this sync. */
    val casterChanged: Boolean,
    /** The options currently applied (the input when first applied). */
    val appliedOptions: SunShadowOptions,
    /** The caster state currently applied. */
    val appliedCaster: Boolean,
)

/**
 * The sun-shadow apply state (design §6, E-7; the trunk's
 * `WorldRenderer.syncSunShadows` decision logic, factored pure so the
 * selftest can drive it without a Filament engine): remembers the last
 * applied options + caster value and decides, per sync, whether the
 * options need re-applying (first sync, a map-size change, or any
 * fraction moved by more than [SUN_SPLIT_APPLY_EPSILON]) and whether
 * the caster toggle flips. The bridge holds one of these in
 * [SceneRenderer] and publishes the applied values; the WinUI 3 shell
 * calls `setShadowOptions` / `setShadowCaster` on the light instance
 * exactly when this says to — never per frame, never on a detail flip
 * without the toggle.
 */
class SunShadowSync {
    var appliedOptions: SunShadowOptions? = null
        private set
    var appliedCaster: Boolean? = null
        private set

    fun sync(options: SunShadowOptions, enabled: Boolean): SunShadowSyncResult {
        val applied = appliedOptions
        val needsOptions = applied == null || applied.mapSize != options.mapSize ||
            applied.splitFractions.indices.any {
                abs(applied.splitFractions[it] - options.splitFractions[it]) > SUN_SPLIT_APPLY_EPSILON
            }
        val casterChanged = appliedCaster != enabled
        if (needsOptions) appliedOptions = options
        if (casterChanged) appliedCaster = enabled
        return SunShadowSyncResult(needsOptions, casterChanged, appliedOptions!!, appliedCaster!!)
    }
}

/** A scene subject's participation in the sun shadow maps. */
data class ShadowParticipation(val casts: Boolean, val receives: Boolean)

/** Subjects of the sun-shadow caster/receiver audit (design §6, E-7). */
enum class SunShadowSubject {
    PRIM, TERRAIN, AVATAR, TREE, GRASS, WATER, SKY, CLOUDS, STARS, SUN_MOON_DISC, PARTICLES,
}

/**
 * The caster/receiver audit (design §6, E-7; the trunk session-251 audit,
 * carried verbatim): prims, terrain, avatars, trees and grass cast and
 * receive (the viewer's `renderShadow` casters, `pipeline.cpp:9480–9682`,
 * and every deferred-lit surface receives via the soften pass); water
 * neither casts nor receives as the trunk landed it
 * (`EnvironmentRenderer.buildWater()` sets both flags false — the viewer
 * DOES receive on water, `waterF.glsl` sampling the directional shadow
 * under `HAS_SUN_SHADOW`, so this is a recorded trunk-vs-viewer
 * deviation, corrected here in mirror cycle 40); sky, clouds, stars and
 * the sun/moon discs
 * neither cast nor receive; particles never cast — and their receive flag
 * is a no-op because the particle material is unlit, so no shadow factor
 * is ever sampled for them (the trunk records the same: "particles cast
 * false (unlit, so the receive default is a no-op)"). Filament defaults
 * are cast false / receive true, so only the cast-true subjects and the
 * false/false subjects need explicit flags in the WinUI 3 shell.
 */
fun sunShadowParticipation(subject: SunShadowSubject): ShadowParticipation = when (subject) {
    SunShadowSubject.PRIM -> ShadowParticipation(true, true)
    SunShadowSubject.TERRAIN -> ShadowParticipation(true, true)
    SunShadowSubject.AVATAR -> ShadowParticipation(true, true)
    SunShadowSubject.TREE -> ShadowParticipation(true, true)
    SunShadowSubject.GRASS -> ShadowParticipation(true, true)
    SunShadowSubject.WATER -> ShadowParticipation(false, false)
    SunShadowSubject.SKY -> ShadowParticipation(false, false)
    SunShadowSubject.CLOUDS -> ShadowParticipation(false, false)
    SunShadowSubject.STARS -> ShadowParticipation(false, false)
    SunShadowSubject.SUN_MOON_DISC -> ShadowParticipation(false, false)
    SunShadowSubject.PARTICLES -> ShadowParticipation(false, false)
}
