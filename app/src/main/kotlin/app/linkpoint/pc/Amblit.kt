package app.linkpoint.pc

import kotlin.math.abs
import kotlin.math.pow

/**
 * Analytic ambient light — the viewer's `amblit` term (design §6, E-6
 * remainder; mirror cycle 57 — mirrors trunk session 260, Linkpoint-Android
 * remote 36412dcf; pinned official viewer cf58687 — spec-capture
 * browser-task:b4e4cbd9, 00:02–00:18 CST Dec 2, + the trunk's own raw read
 * of `llsettingssky.cpp` at the same commit).
 *
 * The viewer does NOT feed objects amblit AND probe irradiance additively —
 * it MIXES them. `softenLightF.glsl:174` seeds `irradiance = amblit_linear`,
 * then `sampleReflectionProbes` (`class3/deferred/reflectionProbeF.glsl:774-779`,
 * via `doProbeSample` :735-747 → `sampleProbeAmbient` :634 →
 * `tapIrradianceMap` :569/:571) replaces it with
 * `mix(amblit, probe * s, min(s, 1.0))` where `s = refParams[i].x`, the
 * probe's irradiance scale — so diffuse IBL = `(1-s)·amblit + s²·probe`
 * (s = 0 → pure amblit, s = 1 → pure probe). `adjustIrradiance`
 * (`softenLightF.glsl:109-117`) is a no-op without HAS_SSAO. The legacy
 * branch (`:214/:219/:221/:224`) uses the same mix via
 * `sampleReflectionProbesLegacy` (`:842-864`).
 *
 * `amblit` itself (`calcAtmosphericVars` /
 * `calcAtmosphericVarsLinear`, `class1/windlight/atmosphericsFuncs.glsl:110-125`
 * / `:147-165`): `tmpAmbient = amb_color + (1 - amb_color) * cloud_shadow * 0.5`,
 * `amblit = pow(tmpAmbient, 0.9) * 0.57`; the non-classic branch (`:154-159`)
 * then decodes it sRGB→linear and desaturates it to a greyscale luminance
 * (`dot(amblit, (0.2126, 0.7152, 0.0722))`); `:164 amblit *= sky_ambient_scale`.
 * It is PER-FRAGMENT: `ambientLighting(norm, light_dir)` (`:137-144`) scales
 * it by the surface normal in `calcAtmosphericVarsLinear` `:152`.
 *
 * Probe scale default (trunk's raw read, `llsettingssky.cpp`):
 * `reflection_probe_ambiance` (`:253`); `DEFAULT_AUTO_ADJUST_PROBE_AMBIANCE = 1.f`
 * (`:259-261`); `getReflectionProbeAmbiance(auto_adjust)` (`:3394-3409`)
 * returns 1.0 when auto-adjusting, else the asset value — so s = 1.0 for
 * legacy/auto-adjust skies (the default, including the built-in default sky)
 * and the asset value for EEP skies that carry the key. At s = 1 the viewer
 * diffuse IBL is pure probe and amblit contributes nothing.
 *
 * DECISION (Filament expression, trunk session 260 — the bridge
 * material-expression spec is `winui/mirror57-windows-followup.md`):
 * diffuse IBL = `(1-s)·amblit + s²·probe`, expressed as (a) the IndirectLight
 * intensity carries the s² probe weight, and (b) the amblit term enters
 * `prim_lit.mat` (+ masked sibling) as a `postLightingColor` additive:
 * `amblitFrag · (1-s) · baseColor/π`, where
 * `amblitFrag = uAmblitGrey × ambientLightingFactor(material.normal, uAmblitLightDir)`.
 * NOT emissive (must never trip bloom); NOT `ambientOcclusion`.
 *
 * BRIDGE NOTES — read before calling:
 * - This file is the pure resolver only (per-frame part + the mix weights +
 *   the bind resolver [resolveBind]); the per-fragment normal factor lives
 *   in the material shader, and the material bind is the wiring chunk
 *   (mirror cycle 59, LANDED — `SceneRenderer` LIT_FRAGMENT + the
 *   `setLitLighting` bind; see `winui/mirror59-windows-followup.md`).
 * - The [ambient] input MUST be the RAW sky ambient — `ShAmbient.sceneAmbient(env)`
 *   (cycle 54) — never `env.ambientColor`: the local base-seed is still PRE-E-6,
 *   so `EnvSample.ambientColor` is the RAISED sunAmbient by day (the cycle-54
 *   tripwire check in SelfTest asserts exactly that). Feeding the raised value
 *   here would double-apply the cloud-shadow raise.
 * - The [probeScale] input is the sky's resolved `reflectionProbeAmbiance`;
 *   the local base-seed has NO such field yet (grep-verified this cycle), so
 *   callers pass it explicitly — 1.0 (auto-adjust) until the BASE lands the
 *   `Sky.reflectionProbeAmbiance` field and the parse (base follow-up, open —
 *   the wiring chunk passes 1.0 and does not fake a base value).
 * - `RenderSkyAutoAdjustAmbientScale` 0.75 (O-M57-5, ANSWERED cycle 59): it
 *   scales the viewer's `ambient_color` uniform itself
 *   (`llsettingsvo.cpp:799`, trunk doc cite, line numbers unpinned) — but NO
 *   0.75 factor exists in the trunk core, the base-seed, or the bridge
 *   (grep-verified cycle 59), and `ShAmbient.sceneAmbient` returns
 *   `sky.ambient` verbatim, exactly as the trunk's `sample.ambientColor`
 *   (post-E-6) is the raw ambient. The wiring chunk does NOT apply it: the
 *   trunk is the authority and the trunk's s262 wiring doesn't either.
 *   Carried as open deviation O-M59-1 (if the viewer's auto-adjust ambient
 *   scale applies to the ambient that feeds amblit, both trunk and bridge
 *   greys are off by that factor in auto-adjust mode — the trunk owns the
 *   viewer-behaviour call).
 * - `srgbToLinear` is `WaterFog.srgbToLinear` — formula-identical to the
 *   trunk's `DynamicSH.srgbToLinear` (the bridge has no DynamicSH; the EOTF
 *   is defined once, in WaterFog.kt).
 * - CONSEQUENCE (wiring chunk, LANDED cycle 59): `DynamicSH.iblIntensity(ambient)` — the
 *   Lumiya luminance×4 rule — is SUPERSEDED by the probe-scale rule, landed
 *   in the bridge as `ShAmbient.iblIntensity` (spec-only pure function; the
 *   WinUI shell applies it to its IndirectLight) and in the trunk's
 *   `DynamicSH.iblIntensity` (s262); the noon SH coefficients themselves are
 *   untouched, but the `iblIntensity` pins + `IndirectLightManager` +
 *   `ReflectionsManager` fingerprint change, and the noon brightness
 *   calibration must be re-checked on device, not assumed.
 *   `postLightingColor` is write-once in the current projector code — the
 *   amblit term ACCUMULATES into the same slot, never overwrites it (in the
 *   bridge: `col +=` via the linearise round-trip; in the trunk materials:
 *   `+=` on `postLightingColor`).
 */
object Amblit {

    /** `pow(tmpAmbient, 0.9)` — `atmosphericsFuncs.glsl:125`. */
    const val AMBLIT_EXPONENT = 0.9

    /** `* 0.57` — `atmosphericsFuncs.glsl:125`. */
    const val AMBLIT_SCALE = 0.57

    /** `sky_ambient_scale` — `RenderSkyAmbientScale`, default 1.5 (`llsettingsvo.cpp:806`). */
    const val SKY_AMBIENT_SCALE = 1.5

    /** `sky_sunlight_scale` — `RenderSkySunlightScale`, default 1.5 (`llsettingsvo.cpp:804`).
     * Record only: it scales `sunlit`, not `amblit`. */
    const val SKY_SUNLIGHT_SCALE = 1.5

    /** `DEFAULT_AUTO_ADJUST_PROBE_AMBIANCE` — `llsettingssky.cpp:259-261`. */
    const val PROBE_AMBIANCE_AUTO_ADJUST = 1.0

    /** Greyscale luminance weights — `calcAtmosphericVarsLinear` `:156`. */
    val LUMINANCE_WEIGHTS = doubleArrayOf(0.2126, 0.7152, 0.0722)

    /**
     * `tmpAmbient = amb_color + (1 - amb_color) * cloud_shadow * 0.5`,
     * per channel (`atmosphericsFuncs.glsl:113`). [ambient] is the RAW sky
     * ambient (`ShAmbient.sceneAmbient`, never `EnvSample.ambientColor`);
     * [cloudShadow] is the sky's `cloud_shadow` (0..1).
     */
    fun tmpAmbient(ambient: DoubleArray, cloudShadow: Double): DoubleArray =
        DoubleArray(3) { ambient[it] + (1.0 - ambient[it]) * cloudShadow * 0.5 }

    /**
     * `amblit = pow(tmpAmbient, 0.9) * 0.57`, per channel
     * (`atmosphericsFuncs.glsl:125`) — still in display space; the
     * non-classic branch decodes it afterwards ([amblitGreyPerFrame]).
     */
    fun amblitRaw(tmpAmbient: DoubleArray): DoubleArray =
        DoubleArray(3) { tmpAmbient[it].pow(AMBLIT_EXPONENT) * AMBLIT_SCALE }

    /**
     * `ambientLighting(norm, light_dir)` (`atmosphericsFuncs.glsl:137-144`):
     * `min(|dot|, 1) * 0.5`, squared, `1 - that` — a scalar in [0.75, 1.0]:
     * 1.0 when the normal is perpendicular to the light direction, 0.75
     * when parallel or anti-parallel. Applied per fragment in the material
     * shader; kept here pure so the mirror shells and the tests share it.
     */
    fun ambientLightingFactor(normal: DoubleArray, lightDir: DoubleArray): Double {
        val dot = abs(
            normal[0] * lightDir[0] + normal[1] * lightDir[1] + normal[2] * lightDir[2],
        ).coerceIn(0.0, 1.0)
        val a = dot * 0.5
        return 1.0 - a * a
    }

    /**
     * Non-classic per-frame amblit: sRGB→linear decode of [amblitRaw], then
     * greyscale luminance, then `× sky_ambient_scale`
     * (`calcAtmosphericVarsLinear` `:154-159` + `:164`). The normal factor
     * is NOT applied here — the material shader multiplies it per fragment.
     * Returns the single grey scalar the `uAmblitGrey` uniform carries.
     */
    fun amblitGreyPerFrame(
        ambient: DoubleArray,
        cloudShadow: Double,
        skyAmbientScale: Double = SKY_AMBIENT_SCALE,
    ): Double {
        val raw = amblitRaw(tmpAmbient(ambient, cloudShadow))
        val lum = LUMINANCE_WEIGHTS[0] * WaterFog.srgbToLinear(raw[0]) +
            LUMINANCE_WEIGHTS[1] * WaterFog.srgbToLinear(raw[1]) +
            LUMINANCE_WEIGHTS[2] * WaterFog.srgbToLinear(raw[2])
        return lum * skyAmbientScale
    }

    /**
     * Classic per-frame amblit: the raw RGB value `× sky_ambient_scale` —
     * no sRGB decode, no greyscale (`calcAtmosphericVarsLinear` skips
     * `:154-159` in classic mode; `:164` still applies). The trunk is
     * non-classic only; kept for the record / mirror shells.
     */
    fun amblitClassicPerFrame(
        ambient: DoubleArray,
        cloudShadow: Double,
        skyAmbientScale: Double = SKY_AMBIENT_SCALE,
    ): DoubleArray {
        val raw = amblitRaw(tmpAmbient(ambient, cloudShadow))
        return DoubleArray(3) { raw[it] * skyAmbientScale }
    }

    /** The two weights of the viewer mix `diffuse = (1-s)·amblit + s²·probe`. */
    data class ProbeMixWeights(val amblitWeight: Double, val probeWeight: Double)

    /**
     * Mix weights for probe scale [probeScale] (`tapIrradianceMap`
     * `:569/:571`: `col = probe * s; col = mix(amblit, col, min(s, 1.0))`).
     * The mix weight is clamped to [0, 1]; the pre-scale is the raw value,
     * so s > 1 keeps scaling the probe up (`probeWeight = wMix * s`) while
     * the amblit weight is already 0, and s < 0 clamps to pure amblit.
     */
    fun probeMixWeights(probeScale: Double): ProbeMixWeights {
        val wMix = probeScale.coerceIn(0.0, 1.0)
        return ProbeMixWeights(amblitWeight = 1.0 - wMix, probeWeight = wMix * probeScale)
    }

    /**
     * The viewer mix itself, per channel: `(1-s)·amblit + s²·probe`
     * (`tapIrradianceMap` `:569/:571`, with the [probeMixWeights] rule).
     */
    fun mixAmblitProbe(amblit: DoubleArray, probe: DoubleArray, probeScale: Double): DoubleArray {
        val w = probeMixWeights(probeScale)
        return DoubleArray(3) { w.amblitWeight * amblit[it] + w.probeWeight * probe[it] }
    }

    /**
     * Probe scale for a sky asset: absent `reflection_probe_ambiance` key
     * (legacy / auto-adjust sky) → [PROBE_AMBIANCE_AUTO_ADJUST] (1.0);
     * present key → the asset value (`loadValuesFromLLSD` `:2197-2213`).
     */
    fun probeScaleForAsset(assetValue: Double?): Double =
        assetValue ?: PROBE_AMBIANCE_AUTO_ADJUST

    /**
     * The per-frame amblit bind (design §6, E-6 remainder — the wiring chunk):
     * the three values the lit materials need, resolved from one environment
     * sample. [ambient] is the sample's RAW ambient
     * (`ShAmbient.sceneAmbient` — raw sky ambient by day, moon ambient by
     * night); [cloudShadow] the sky's `cloud_shadow`; [probeScale] the sky's
     * resolved `reflectionProbeAmbiance` (1.0 auto-adjust until the wiring
     * chunk lands the field).
     *
     * [AmblitBind.grey] is [amblitGreyPerFrame] (the non-classic grey scalar
     * for `uAmblitGrey`); [AmblitBind.amblitWeight] is the mix weight for
     * `uAmblitWeight` (1 at s = 0, 0 at s = 1 — at the default scale the
     * additive vanishes and the material is pure probe, exactly the viewer
     * at defaults); [AmblitBind.probeWeight] is the same mix's probe weight,
     * which the IndirectLight intensity carries — one resolver, so the shader
     * additive and the IBL intensity can never disagree about the mix. The
     * per-fragment normal factor lives in the material shader, and the light
     * direction rides separately (`uAmblitLightDir` = the sample's light
     * direction).
     */
    data class AmblitBind(val grey: Double, val amblitWeight: Double, val probeWeight: Double)

    fun resolveBind(ambient: DoubleArray, cloudShadow: Double, probeScale: Double): AmblitBind {
        val weights = probeMixWeights(probeScale)
        return AmblitBind(
            grey = amblitGreyPerFrame(ambient, cloudShadow),
            amblitWeight = weights.amblitWeight,
            probeWeight = weights.probeWeight,
        )
    }
}
