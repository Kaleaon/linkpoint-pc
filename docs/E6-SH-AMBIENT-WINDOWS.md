# E-6 SH ambient — Windows bridge parity spec (mirror cycle 54)

Target: trunk session 259, Linkpoint-Android remote `7e3addba` (local `6db0651`,
tree `ab5654f6`). Capture note:
`~/workspace/goals/linkpoint-viewer-new-version-continual-development/hidden_files/sh-ambient-e6-s259.md`.
Design: NEW-VERSION-DESIGN.md §6, E-6 line CLOSED.

## What the viewer actually does (capture, pinned cf58687)

- The viewer has **NO spherical-harmonics irradiance builder**. Irradiance is a
  cubemap: `LLReflectionMapManager::updateProbeFace` renders the default probe
  with sky/water/terrain/clouds only (`llreflectionmapmanager.cpp:783`), then
  `gIrradianceGenProgram` (`class2/interface/irradianceGenF.glsl:185-214`,
  32-sample cosine-weighted hemisphere filter) writes the 16px
  `mIrradianceMaps` (:991-992). The SH irradiance colours therefore carry no
  ambient term, and no SH ambient term is added anywhere — the "SH should carry
  an ambient term" decision is CLOSED as a non-question.
- The C++ `mSunAmbient` raise EXISTS (`llsettingssky.cpp:1733-1738`:
  `ambient + (1-ambient)*cloudShadow*0.5`) but `getSunAmbient`/`getMoonAmbient`
  have NO caller outside `LLSettingsSky` — a dead end, NOT ported as a
  scene-ambient raise.
- The operative raise is SHADER-side: `calcAtmosphericVars` /
  `calcAtmosphericVarsLinear` (`class1/windlight/atmosphericsFuncs.glsl:110-125`)
  recompute `tmpAmbient = amb_color + (1-amb_color)*cloud_shadow*0.5`, giving
  `amblit = pow(tmpAmbient, 0.9)*0.57`, which `softenLightF.glsl:163,174` feeds
  as the PBR irradiance seed. The bound `ambient_color` uniform is the RAW
  ambient (`getTotalAmbient()` = raw ambient, `llsettingssky.cpp:1758`;
  `llsettingsvo.cpp:725-747` applyToUniforms, `:793` applySpecial) — the raise
  is re-applied in-shader, never bound.
- The probe scale is unraised: `refParams.x` comes from the separate
  `reflection_probe_ambiance` setting (`llsettingssky.cpp:1822-1830`;
  `llreflectionmapmanager.cpp:1094, 1131-1134, 1208-1212`), NOT from ambient or
  `mSunAmbient` — no cloudShadow input. Second, weaker route: skyF/cloudsF bake
  the same raise into the sky/cloud colours rendered into the probe cubemap —
  and during the irradiance pass the AMBIENT uniform is forced to 0
  (`llsettingsvo.cpp:825-827`), so the baked-in raise there is only the
  `(1-0)*cloud_shadow*0.5` residual.
- Water: NO `ambient_color` uniform, NO `cloud_shadow` term — its ambient is
  `amblit` from `calcAtmosphericVarsLinear` (waterF.glsl:387, :526), i.e. the
  raise reaches water through the analytic term, not through `mSunAmbient`.

## Trunk split (mirrored here)

- `EnvSample.ambientColor` is now the RAW sky ambient by day (`moonAmbient` by
  night) and feeds `Lighting.ambient` → `DynamicSH.iblIntensity` + the
  reflections fingerprint — the cloud-shadow raise no longer reaches the IBL.
- The water ambient (`uSurfaceAmbient`, incl. the underwater variant) KEEPS the
  raised `SkyState.sunAmbient` — the flat analogue of the viewer's raised
  `amblit` for water; the exact pow/0.57 shaping is NOT reproduced (recorded
  deviation).
- `SkyState.sunAmbient` keeps the C++ raise (fixture-pinned) with a narrowed
  KDoc: water-ambient input only.
- Trunk golden: EnvTest `sceneAmbientIsRawAmbientUnderCloudShadow` (sunAmbient
  0.4375 raised, ambientColor 0.25 raw at cloudShadow 0.5).

## Windows bridge mapping

The base-seed core the bridge builds against (HEAD `9ab9dd4`) is still PRE-E-6:
its `EnvSample.ambientColor` is the RAISED sunAmbient by day. The bridge
therefore applies the split itself and never reads `env.ambientColor`
(`ShAmbient.kt`); a selftest tripwire pins the pre-E-6 base value so the bridge
knows when the base lands E-6 and can switch to `env.ambientColor`.

| Path | Value | Trunk analogue |
|---|---|---|
| Scene ambient — terrain / object / HUD draws (`uAmbient` on the lit program) + IBL-intensity path (spec-only Filament sync) | `ShAmbient.sceneAmbient(env)` = raw `sky.ambient` by day, `moonAmbient` by night | `EnvSample.ambientColor` → `Lighting.ambient` |
| Water ambient — water draw (`uAmbient` on the lit program) | `ShAmbient.waterAmbient(env)` = raised `state.sunAmbient` by day, `moonAmbient` by night | `uSurfaceAmbient` (incl. underwater variant) |
| SH colours | No ambient term — the bridge carries no SH builder (no DynamicSH; grep-verified), so there is no SH colour for a term to land in | `irradianceGenF` has no ambient/cloud term of its own |

Windows-parameter notes:

- The bridge water surface rides the ONE lit program, so the split is expressed
  by passing different ambient values to the water draw vs the scene draws —
  there is no separate `uSurfaceAmbient` uniform (see
  `SceneRenderer.drawWater` comment). The underwater variant reads the same
  value through the same program.
- `SkyState.sunAmbient` is the WATER-ambient input only; nothing else in the
  bridge may read it as a scene ambient.
- `ShAmbient` returns copies, so a caller mutating a result can never corrupt
  the sky.

## Verification

`runShAmbientChecks()` in SelfTest.kt — 11 checks:

1. `sunAmbient` keeps the C++ raise (golden 0.4375).
2. Scene ambient is the raw sky ambient under cloud shadow (golden 0.25,
   exactly `sky.ambient`).
3. Water ambient keeps the raised sunAmbient (golden 0.4375).
4. The raise does not leak into the scene/IBL path (scene ≠ sunAmbient).
5. Tripwire: base `EnvSample.ambientColor` is STILL the raised value (pre-E-6
   core — when the base lands E-6 this check fails and the bridge switches to
   `env.ambientColor`).
6. Night: scene ambient is the fixed moon ambient (0.00825, 0.00825, 0.015).
7. Night: water ambient is the moon ambient too.
8. cloudShadow 0: scene == water == raw ambient.
9. cloudShadow 1: water 0.625, scene stays raw 0.25.
10. Fallback sky splits too (ambient 0.25 raw, sunAmbient 0.3512125 raised at
    cloudShadow 0.2699).
11. Split returns copies (mutation-proof).

Isolated scratch build (point-in-time base snapshot `9ab9dd4` + working tree,
own output dir, all 14 `.deps` jars present, ZERO downloads,
`JAVA_OPTS=-Xmx3g`): compiles clean, selftest 1199/1199 PASS, 0 FAIL
(1188 + 11 new). Scratch removed after. No live-socket tests; local OpenSim
answers HTTP 404 on http://127.0.0.1:9000/ (grid listening). No MSVC/WinUI
compile here — Windows proof pending Joe's PC run, as always. The bridge
publishes the model only — no claim of an on-screen render.

## REMAINDER — NOT landed

The analytic `amblit` term for LIT materials (E-6 remainder, trunk session
260's in-flight work): the trunk's lit path gets ambient only via the Filament
IBL, while the viewer feeds objects BOTH `amblit` (the irradiance seed,
`softenLightF.glsl:174`) AND the probe IBL. Expressing `amblit` in a Filament
lit material without double-counting the IBL diffuse irradiance is the open
design question (an emissive additive would double-count; SH reduction vs a
separate term undecided). The bridge has the same gap: its lit program's
`uAmbient` is now the raw ambient, and no `amblit` term is added. This doc +
STATE.md record it; do not land an `amblit` term until the Filament-expression
design decision lands on the trunk.
