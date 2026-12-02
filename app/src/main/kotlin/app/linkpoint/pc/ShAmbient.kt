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
}
