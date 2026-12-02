# Mirror cycle 57 — Windows piece follow-up (E-6 amblit term)

Bridge piece LANDED (this cycle, Kaleaon/linkpoint-pc): the pure port of
the Amblit resolver (`app/src/main/kotlin/app/linkpoint/pc/Amblit.kt`),
18 `--selftest` checks (`runAmblitChecks` in SelfTest.kt, porting the
trunk's 13-test `AmblitTest` plus two bridge-input-rule checks), and this
file — the bridge material-expression spec for the Filament decision.
UNVERIFIED-ON-WINDOWS until Joe runs it — no live leg is claimed anywhere
in this cycle, and the material wiring itself is NOT landed here.

Trunk source (Linkpoint-Android remote main 36412dcf, session 260):
`core/env/Amblit.kt` (pure resolver) + `AmblitTest` 13/13. Design §6 E-6
remainder (rewritten session 260): the viewer MIXES amblit and probe
irradiance — diffuse IBL = `(1-s)·amblit + s²·probe`, s =
`reflection_probe_ambiance` (default 1.0 auto-adjust; absent key → 1.0;
asset value for EEP skies carrying the key).

## §1 — What the bridge landed (the parity reference)

| Piece | Contents |
|---|---|
| `Amblit.kt` | `tmpAmbient` / `amblitRaw` / `ambientLightingFactor` / `amblitGreyPerFrame` (non-classic) / `amblitClassicPerFrame` (record) / `probeMixWeights` / `mixAmblitProbe` / `probeScaleForAsset` / `AmblitBind` + `resolveBind` — function-for-function the trunk resolver, same constants (0.9, 0.57, sky_ambient_scale 1.5, luminance weights 0.2126/0.7152/0.0722), same hand-computed pins |
| `SelfTest.kt` | `runAmblitChecks()` — 18 checks: the 13 trunk vectors (tmpAmbient ×4, amblitRaw pins, ambientLightingFactor pins, grey per frame ×3, classic RGB, mix weights at s = 0/0.5/1/1.5/−0.5, mix pins, probe-scale asset rule, default-sky bind, bind weights, bind-grey composition) + 2 bridge-input-rule checks (below) |
| `WaterFog.kt` | `srgbToLinear` doc updated — the EOTF now has TWO consumers (fog + `Amblit.amblitGreyPerFrame`); one definition, do not duplicate it. Formula-identical to the trunk's `DynamicSH.srgbToLinear` (the bridge has no DynamicSH) |
| This file | The bridge material-expression spec (§2–§5) + the wiring follow-up (§6) |

## §2 — The bridge input rule (load-bearing)

`Amblit.resolveBind` takes the **RAW** sky ambient — `ShAmbient.sceneAmbient(env)`
(cycle 54) — never `env.ambientColor`. The local base-seed is still PRE-E-6, so
`EnvSample.ambientColor` is the RAISED sunAmbient by day (the cycle-54 tripwire
check in SelfTest asserts exactly that); feeding the raised value here would
double-apply the cloud-shadow raise. SelfTest pins it: the bind from the raw
scene ambient matches the pinned half-cloud grey (0.08944999032424292), while
the bind from the raised ambient gives a different grey.

`probeScale` is an explicit parameter until the wiring chunk lands the
`Sky.reflectionProbeAmbiance` field in the base (the local base-seed has no
such field — grep-verified this cycle). Callers pass 1.0 (auto-adjust) until
then. `Amblit.probeScaleForAsset` is the parse rule for when the field lands:
absent key → 1.0, present key → the asset value.

## §3 — The Filament expression, translated to the bridge

The trunk decision (design §6, E-6 remainder): diffuse IBL =
`(1-s)·amblit + s²·probe`, expressed as (a) the IndirectLight intensity
carries the s² probe weight, and (b) the amblit term enters `prim_lit.mat`
(+ masked sibling) as a `postLightingColor` additive:
`amblitFrag · (1-s) · baseColor/π`, where
`amblitFrag = uAmblitGrey × ambientLightingFactor(material.normal, uAmblitLightDir)`.
NOT emissive (must never trip bloom); NOT `ambientOcclusion`.

Bridge translation, piece by piece:

1. **The s² probe weight has no bridge target today.** The bridge has no
   probe IBL and no Filament backend — its IBL-intensity path is spec-only
   (ShAmbient.kt). The s² weight is therefore a **WinUI 3 Filament-shell
   instruction** (§5) and a trunk-side consequence, recorded here, not
   applied in the bridge. It must NOT be applied to `uAmbient`: `uAmbient`
   is the analytic ambient (raw), not the probe — scaling it by s² would
   black out the scene at s = 0, where the viewer is pure amblit, not
   black. At the default s = 1 the weight is 1.0 and nothing changes.
2. **The additive lands in `LIT_FRAGMENT` as `col += amblitFrag · (1-s) · base.rgb/π`.**
   The bridge's lit program already accumulates the projector term with
   `col += projDiffuse + projAmb` (SceneRenderer.kt, the `uUseProjector`
   block) — the trunk's write-once trap (plain `=` on `postLightingColor`
   in the Filament projector code) does NOT exist in the bridge's shape:
   the amblit term accumulates into `col` the same way, after the
   projector block, before the water-fog step. Order pinned for the
   wiring chunk: projector term first, then amblit, then water fog, then
   distance haze — the bridge's existing order (projector → water fog →
   haze) with amblit slotted between projector and water fog.
3. **Uniforms (wiring chunk):** `uAmblitGrey` (the `resolveBind` grey),
   `uAmblitLightDir` (the sample's light direction), `uAmblitWeight`
   (the precomputed `1 − s`, not the raw probe scale — the CPU resolver
   owns the mix). Bound per frame from one `resolveBind` call, at the
   same cadence as the environment sync.
4. **NOT emissive, NOT ambientOcclusion — same as the trunk.** The
   bridge lit program has a `uEmissive` uniform and the glow path feeds
   the bloom threshold (s258 `uGlow`); the amblit term must never route
   through either. It is dim irradiance, not emission. It must not scale
   the specular IBL either — there is no `ambientOcclusion` uniform in
   the bridge lit program today, and the wiring chunk must not invent
   one for this term.
5. **The normal factor is per-fragment in-shader** (`ambientLightingFactor`
   on the fragment normal and `uAmblitLightDir`), exactly as the trunk's
   `prim_lit.mat` does it. The resolver's grey carries no normal factor.

## §4 — Bridge colour-space deviation (wiring-chunk decision, NOT decided here)

The trunk's `uAmblitGrey` is a LINEAR grey (sRGB→linear decoded, then
luminance). The bridge lit program works in DISPLAY-encoded space — it
samples every texture raw with no linear pipeline, and only the water-fog
step linearises with the 2.2 gamma pair (SceneRenderer.kt, `srgbToLinear`
in `LIT_FRAGMENT`). So the wiring chunk must decide, and record the
decision when it takes it:

- (a) carry a display-encoded grey uniform (`pow(grey, 1/2.2)` per the
  bridge's gamma pair) and add it to `col` in display space, or
- (b) apply the additive inside a linearised `col` (linearise `col`,
  add, re-encode) — the shape the water-fog step already uses.

Do NOT assume (a) is right because it is cheaper, and do NOT assume (b)
is right because it matches the trunk: the trunk's materials are linear
throughout, the bridge's are not, and the on-screen difference is a
brightness question only a device run settles. The resolver's pinned
grey values are linear in both cases — the encoding decision lives in
the wiring chunk, not in `Amblit.kt`.

## §5 — WinUI 3 Filament-shell remainder (M3)

The WinUI 3 shell (Filament on Vulkan, over the base mingwX64 DLL) takes
the trunk expression verbatim, because it runs the trunk's materials:

1. **IndirectLight intensity carries the s² probe weight** — the
   `DynamicSH.iblIntensity` consequence: the Lumiya luminance×4 rule is
   SUPERSEDED by the probe-scale rule (`iblIntensity(ambient, probeScale)`
   = Lumiya base × `probeMixWeights(probeScale).probeWeight`; s² in the
   normal [0, 1] range, the raw scale above 1, 0 below 0 — the old 0.05
   floor is GONE, because it would leak probe light at s = 0). The noon
   SH coefficients themselves are untouched, but the `iblIntensity` pins +
   `IndirectLightManager` + `ReflectionsManager` fingerprint change.
2. **`prim_lit.mat` + `prim_lit_mask.mat` accumulate the amblit term into
   `postLightingColor` (`+=`) after the projector block's plain `=`** —
   never overwriting it. Uniforms `uAmblitGrey` / `uAmblitLightDir` /
   `uAmblitWeight`, pushed from `WorldRenderer.syncEnvironment` at the
   ~1/s environment cadence, unconditional on the dynamic-sky IBL flag.
3. **Noon brightness calibration must be re-checked on device after the
   wiring** (the `iblIntensity` rule changes) — never assumed. Same for
   the bridge's display-encoded grey decision (§4): on-screen look is
   unverified (no device) until Joe runs it.

## §6 — Follow-up: the wiring chunk (NOT landed here)

The next mirror target once Android session 262 lands the trunk wiring:

1. `Sky.reflectionProbeAmbiance` in the base (parse from
   `reflection_probe_ambiance` / `reflectionProbeAmbiance`, absent → 1.0
   auto-adjust, lerps in `blendSky`, 1.0 in `DEFAULT_SKY` and the legacy
   WindLight presets) — then the bridge's `resolveBind` call site reads
   it instead of passing 1.0.
2. `uAmblitGrey` / `uAmblitLightDir` / `uAmblitWeight` uniforms in the
   bridge `LIT_FRAGMENT` (+ the masked sibling, if the bridge gains one)
   and in `prim_lit.mat` / `prim_lit_mask.mat` for the WinUI shell;
   per-frame bind from `resolveBind`; the §4 colour-space decision
   recorded when taken.
3. The `DynamicSH.iblIntensity` probe-scale consequence (trunk side) and
   its fingerprint change; noon brightness calibration re-check on device.
4. The TS reference generator (`tools/env_ref.ts.txt:385`) still computes
   the raised `sunAmbient` — not this chunk (recorded in the s260 capture
   note); the fixture's values are unchanged and still pin it.
5. Water: `waterF :213-217/:293/:299/:301` is the correct cite (the s259
   `:387/:526` cites were WRONG — waterF.glsl is 347 lines at cf58687);
   water's ambient reaches it through the analytic term, not through
   `mSunAmbient` — no water change in the wiring chunk.

Traps carried from the s260 capture note: the trunk is non-classic only
(the classic RGB path in `Amblit.kt` is for the record / mirror shells);
the viewer's separate `refParams.y` radiance scale is a recorded
deviation, not implemented (the trunk's single-intensity structure makes
the specular follow the diffuse scale, as today).
