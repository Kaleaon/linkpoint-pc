package app.linkpoint.pc

import app.linkpoint.core.scene.Vec3

/**
 * Spot shadow-map assignment (design §6, E-3 spot shadows — mirror
 * cycle 25).
 *
 * This is the Windows shell-side mirror of the Android trunk's
 * `core/scene/SpotShadow.kt` + `WorldRenderer.syncLights` spot half
 * (Linkpoint-Android remote main 5c28af5b, sessions 241/242): the same
 * 2-map cap, the same ≥ 2 gate, the same projected-area priority at
 * the same doubly-offset evaluation point, the same stable-sort tie
 * rule. Pinned official viewer cf58687 — spec-capture
 * browser-task:f45bf288, 02:42–03:16 CST Dec 1, 2026, + the raw-read
 * follow-up that corrected the offset rule (03:17–03:18 CST).
 *
 * The viewer allocates exactly 2 spot shadow maps when
 * `RenderShadowDetail` > 1 (`allocateShadowBuffer`,
 * `pipeline.cpp:1004–1010`) and picks the 2 winners by projected
 * screen pixel area: `LLVOVolume::updateSpotLightPriority`
 * (`llvovolume.cpp:3334–3352`) scores `mSpotLightPriority =
 * gPipeline.calcPixelArea(pos, LLVector3(r,r,r), *camera)`, evaluated
 * at a doubly-offset point (`llvovolume.cpp:3342–3350`): `pos = light
 * position + (spot direction × r) − (camera at-axis × r)` — first
 * pushed forward along the beam by the radius (`:3345–3347`), then
 * pulled back along the camera's forward axis by the same radius
 * (`:3349–3350`). `getSpotLightPriority` is :3329–3331; the update
 * early-returns during cube snapshots (:3336–3339).
 *
 * The trunk is FORWARD and the viewer has NO forward-path spot
 * shadows (`generateSunShadow` returns if `!sRenderDeferred`,
 * `pipeline.cpp:9915`), so this is a deliberate forward analogue,
 * not viewer parity — the same deviation the Android trunk records,
 * carried here unchanged.
 *
 * WINUI 3 FILAMENT SHELL — SHADOW-MAP APPLICATION IS THE M3
 * REMAINDER, SPECIFIED HERE, NOT FAKED. The bridge app in this repo
 * is a forward-GL JVM renderer; it has no Filament engine and no
 * shadow-map pass, so no shadow is ever rendered by the bridge. What
 * IS real here: the resolver below, the per-sync winner selection in
 * [SceneRenderer] (≤ 2 winners, published as
 * `lastSpotShadowWinners`), and the [FilamentLightSync] reconcile,
 * which rebuilds a light entity when it wins or loses a slot — the
 * same rebuild Filament 1.53.4 forces, because `LightManager` has no
 * `setCastShadows` (only `Builder.castShadows`, `LightManager.h:465`).
 * The WinUI 3 Filament shell drives the same model with a real
 * backend and applies the maps as follows (the Android trunk's
 * `WorldRenderer` is the worked reference):
 * - Light entities: `Builder.castShadows(castsShadow)` — true only
 *   for the ≤ 2 winners this sync; a slot change SNAPs the entity
 *   (destroy + recreate). There is NO `PROJECTOR_SHADOW_FADE`
 *   cross-fade in Filament — the viewer's fade (`shadowUtil.glsl`
 *   5-tap `pcfSpotShadow`) has no Filament analogue and Filament
 *   does its own PCF. `LightFade` still fades the light's INTENSITY
 *   (the per-frame visibility); only the shadow snaps. Recorded
 *   deviation, not a bug.
 * - Prim `Drawn`: `RenderableManager.Builder.castShadows(true)
 *   .receiveShadows(true)` — prims cast into the ≤ 2 spot maps and
 *   receive them, the viewer rendering prims via `renderShadow` with
 *   every lit surface receiving via the light map.
 * - Terrain: `castShadows(true)` (receive follows the lit terrain
 *   material).
 * - Environment dome (sky / water / clouds / stars):
 *   `castShadows(false)` / `receiveShadows(false)` — the dome never
 *   participates in shadow maps.
 * - Sun: `castShadows(false)` — the 4-split sun shadows are a
 *   separate, later chunk (level 1 is the no-op half of this
 *   setting); the sun entity in the bridge is a shader uniform, not
 *   an entity, so there is nothing to flip here. [UPDATE, mirror
 *   cycle 39: the sun shadows ARE built now — see SunShadow.kt; the
 *   sun's CSM options + caster toggle live in [SceneRenderer] via
 *   [SunShadowSync], and this bullet's "later chunk" is closed.]
 * Nothing here claims a Filament entity or a shadow map exists on
 * Windows until the WinUI 3 shell supplies the backend and Joe runs
 * it on his PC. UNVERIFIED-ON-WINDOWS.
 */

/** The viewer allocates exactly 2 spot shadow maps (`pipeline.cpp:1004–1010`). */
const val MAX_SPOT_SHADOWS = 2

/** Spot shadows turn on at `RenderShadowDetail` ≥ 2 (viewer `> 1` ≡ `≥ 2`). */
const val SPOT_SHADOW_DETAIL_MIN = 2

/** The viewer's `RenderShadowDetail` default (`settings.xml:9461`). */
const val SHADOW_DETAIL_DEFAULT = 2

/** Clamp a stored / UI shadow-detail level to the 0..2 range (fail-open to the default is the caller's job). */
fun clampShadowDetail(v: Int): Int = v.coerceIn(0, 2)

/**
 * The Settings rows (Settings → Graphics), the viewer's
 * `RenderShadowDetail` labels — 0 None, 1 Sun/Moon, 2 Sun/Moon +
 * Projectors — the same triples the Android trunk's Settings screen
 * shows. Level 1 is live since mirror cycle 39 (E-7 sun shadows):
 * the sun carries the viewer's 4-split CSM when detail ≥ 1
 * ([sunShadowsEnabled], SunShadow.kt); it was a no-op before that
 * cycle (the sun stayed unshadowed — the later gap the old comment
 * recorded).
 */
val SHADOW_DETAIL_LEVELS: List<Triple<Int, String, String>> = listOf(
    Triple(0, "None", "No shadows"),
    Triple(1, "Sun/Moon", "Sun shadows (4-split CSM)"),
    Triple(2, "Sun/Moon + Projectors", "Spot lights cast shadows"),
)

/**
 * Projected-area priority of one spot spec as seen from [camera]
 * looking along [cameraAt] (the camera's forward axis, unit length):
 * the `calcPixelArea` score with the constant screen factor divided
 * out, so ranking by this value is ranking by pixel area for a fixed
 * frame.
 *
 * The evaluation point is the viewer's doubly-offset point
 * (`llvovolume.cpp:3342–3350`): `position + direction × radius −
 * cameraAt × radius` — forward along the beam, back along the camera
 * axis. `distance` is clamped to [MIN_SHADOW_DISTANCE] so a camera
 * sitting on the evaluation point scores finite instead of infinite.
 */
const val MIN_SHADOW_DISTANCE = 0.001f

fun spotShadowPriority(spec: FilamentLightSpec, camera: Vec3, cameraAt: Vec3): Float {
    if (!spec.isSpot || spec.radius <= 0f) return 0f
    val eval = spec.position + (spec.direction ?: Vec3(0f, 0f, -1f)) * spec.radius - cameraAt * spec.radius
    val distance = (eval - camera).length().coerceAtLeast(MIN_SHADOW_DISTANCE)
    val r = spec.radius / distance
    return r * r
}

/**
 * The localIds of the spot lights that cast shadows this sync: spots
 * only, the [MAX_SPOT_SHADOWS] highest priorities, gated on
 * [shadowDetail] ≥ [SPOT_SHADOW_DETAIL_MIN]. Ties keep input order
 * (Kotlin's sort is stable, matching the viewer's insertion sort in
 * `setupSpotLight`). Empty when the gate is off — level 0/1 behaves
 * like the viewer with spot maps unallocated (the sun maps the
 * level-1 half buys are the E-7 CSM — SunShadow.kt, mirror cycle 39 —
 * selected separately in [SceneRenderer.syncSunShadows]).
 *
 * Point lights never win: the viewer's 2 maps are spot maps only
 * (`mShadowSpotLight[2]`), and a point light has no projection
 * frustum to shadow-map. Level 1 does not buy a spot map — the sun
 * maps at that level are the E-7 CSM (SunShadow.kt, mirror cycle 39),
 * selected separately in [SceneRenderer.syncSunShadows].
 */
fun selectSpotShadowLights(
    specs: List<FilamentLightSpec>,
    camera: Vec3,
    cameraAt: Vec3,
    shadowDetail: Int,
): Set<Long> {
    if (shadowDetail < SPOT_SHADOW_DETAIL_MIN) return emptySet()
    return specs.asSequence()
        .filter { it.isSpot }
        .sortedByDescending { spotShadowPriority(it, camera, cameraAt) }
        .take(MAX_SPOT_SHADOWS)
        .map { it.localId }
        .toSet()
}
