package app.linkpoint.pc

import app.linkpoint.core.env.EnvSample

/**
 * E-6 SH ambient split (design §6, mirror cycle 54 — mirrors trunk session 259,
 * Linkpoint-Android remote 7e3addba).
 *
 * The viewer has NO spherical-harmonics irradiance builder: irradiance is a cubemap
 * filter (`irradianceGenF.glsl:185-214`, 32-sample cosine-weighted hemisphere filter
 * over the default probe), so the SH irradiance colours carry no ambient term and
 * no SH ambient term is added here either — the bridge carries no SH builder at
 * all (no DynamicSH; grep-verified), so there is no SH colour for an ambient term
 * to land in. The "SH should carry an ambient term" decision is CLOSED as a
 * non-question (capture note `sh-ambient-e6-s259.md`).
 *
 * The split, per the capture (pinned cf58687):
 * - The C++ `mSunAmbient` raise EXISTS (`llsettingssky.cpp:1733-1738`:
 *   `ambient + (1-ambient)*cloudShadow*0.5`) but `getSunAmbient`/`getMoonAmbient`
 *   have NO caller outside `LLSettingsSky` — a dead end, never ported as a
 *   scene-ambient raise.
 * - The operative raise is SHADER-side: `tmpAmbient` → `amblit =
 *   pow(tmpAmbient, 0.9)*0.57` (softenLightF.glsl:163,174), the PBR irradiance
 *   seed. The bound `ambient_color` uniform is the RAW ambient
 *   (`getTotalAmbient()`, `llsettingssky.cpp:1758`); the raise is re-applied
 *   in-shader and never bound. The probe scale is unraised
 *   (`reflection_probe_ambiance`, no cloudShadow input).
 * - Water has no `ambient_color` uniform and no `cloud_shadow` term
 *   (waterF.glsl:387, :526) — its ambient is `amblit` from
 *   `calcAtmosphericVarsLinear`, i.e. the raise reaches water through the
 *   analytic term, not through `mSunAmbient`.
 *
 * Trunk mapping, mirrored here (the base-seed core the bridge builds against is
 * still PRE-E-6: `EnvSample.ambientColor` there is the RAISED sunAmbient by day,
 * so the bridge applies the split itself and does NOT use `env.ambientColor`):
 * - [sceneAmbient] is the RAW sky ambient by day (`sky.ambient`) and the fixed
 *   moon ambient by night — what feeds `Lighting.ambient` → the IBL intensity +
 *   reflections fingerprint, so the cloud-shadow raise no longer reaches the IBL.
 *   In the bridge this is the `uAmbient` value for the terrain / object / HUD
 *   draws (SceneRenderer.frame) and the IBL-intensity path (spec-only Filament
 *   sync — no Filament backend here).
 * - [waterAmbient] KEEPS the raised `SkyState.sunAmbient` by day (moonAmbient by
 *   night) — the flat analogue of the viewer's raised `amblit` for water; the
 *   exact pow/0.57 shaping is NOT reproduced (recorded deviation, same as the
 *   trunk). In the bridge the water surface rides the one lit program, so the
 *   split is expressed by passing this value as the water draw's `uAmbient`
 *   (there is no separate `uSurfaceAmbient` uniform — see SceneRenderer.drawWater).
 * - `SkyState.sunAmbient` is the WATER-ambient input only; nothing else in the
 *   bridge may read it as a scene ambient.
 *
 * REMAINDER (do NOT land — trunk session 260's in-flight work, Filament
 * expression undecided): the analytic `amblit` term for LIT materials. The
 * trunk's lit path gets ambient only via the Filament IBL, while the viewer
 * feeds objects BOTH `amblit` AND the probe IBL; expressing `amblit` in a
 * Filament lit material without double-counting the IBL diffuse irradiance is
 * the open design question. The bridge's lit program has the same gap: its
 * `uAmbient` is now the raw ambient, and no `amblit` term is added.
 */
object ShAmbient {
    /** The scene ambient the IBL sees: raw sky ambient by day, moon ambient by night. */
    fun sceneAmbient(env: EnvSample): DoubleArray =
        if (env.state.sunUp) env.sky.ambient.copyOf() else env.state.moonAmbient.copyOf()

    /** The water ambient: the raised sunAmbient by day, moon ambient by night. */
    fun waterAmbient(env: EnvSample): DoubleArray =
        if (env.state.sunUp) env.state.sunAmbient.copyOf() else env.state.moonAmbient.copyOf()

    /**
     * IBL intensity from the ambient and the probe scale — the Lumiya rule as the BASE,
     * with the session-262 probe-scale rule on top (design §6, E-6 remainder; mirrors
     * `DynamicSH.iblIntensity` in the trunk, which the bridge has no copy of): the
     * default noon SH has mean linear luminance ~0.13 while the legacy ambient
     * (linearised) is ~1.1, so ×4 puts the noon IBL within ~2× of the legacy
     * ambient's brightness. First-order calibration, tune on device; the structure —
     * ambient-driven, so night gets a dim IBL — is the load-bearing part.
     * [ambient] is the preset's display-space RGB (the same values the environment
     * sync puts into `Lighting.ambient` — the RAW scene ambient, [sceneAmbient]).
     * [probeScale] is the sky's resolved `reflectionProbeAmbiance` (1.0 by default):
     * the intensity carries the viewer's probe weight (`Amblit.probeMixWeights` —
     * `s²` in the normal [0, 1] range, the raw scale above 1, 0 below 0), so at
     * s = 1 this is exactly the old Lumiya rule, at s = 0 the IndirectLight
     * contributes nothing and the diffuse is pure amblit (the `uAmblitWeight`
     * additive in the lit materials), and the two can never disagree about the
     * mix — both resolve from one [Amblit.resolveBind]. The RESULT clamp is
     * [0, 4.0]: the old 0.05 floor is GONE from the result, because a 0.05 floor
     * would leak probe light at s = 0 (the BASE still clamps to [0.05, 4.0]
     * before the probe-weight multiply, so a black ambient at s = 1 still
     * returns 0.05, as the old rule did). The reflections fingerprint is
     * computed from this probe-scale-aware intensity (trunk:
     * `ReflectionsManager.update`), so a probe-scale move rebuilds the
     * IndirectLight and the cubemap skybox on the same sync.
     *
     * Spec-only in the bridge (no Filament backend, no IndirectLight to feed):
     * the WinUI 3 shell applies this to its IndirectLight intensity; the bridge
     * binds nothing with it. The bridge's [DoubleArray] form matches the bridge's
     * ambient type; the trunk's is `FloatArray` — the pins agree to 0.001.
     */
    const val IBL_INTENSITY_FACTOR = 4.0
    const val IBL_INTENSITY_MIN = 0.05
    const val IBL_INTENSITY_MAX = 4.0

    fun iblIntensity(ambient: DoubleArray, probeScale: Double = Amblit.PROBE_AMBIANCE_AUTO_ADJUST): Double {
        val lum = 0.2126 * ambient[0] + 0.7152 * ambient[1] + 0.0722 * ambient[2]
        val base = (lum * IBL_INTENSITY_FACTOR).coerceIn(IBL_INTENSITY_MIN, IBL_INTENSITY_MAX)
        return (base * Amblit.probeMixWeights(probeScale).probeWeight).coerceIn(0.0, IBL_INTENSITY_MAX)
    }
}
