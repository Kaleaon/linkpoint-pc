# Mirror cycle 59 — Windows piece follow-up (E-6 amblit material wiring)

Bridge piece LANDED (this cycle, Kaleaon/linkpoint-pc): the amblit
material wiring — `uAmblitGrey` / `uAmblitLightDir` / `uAmblitWeight`
uniforms in the bridge `LIT_FRAGMENT` + the per-frame bind from
`Amblit.resolveBind` (the `reamblit` equivalent), the
`ShAmbient.iblIntensity` probe-scale consequence as a pure function, and
5 new `--selftest` checks (runAmblitChecks is now 23). This closes
O-M57-4 (the wiring itself) and answers O-M57-5 (the 0.75 auto-adjust
ambient scale) and O-M57-1 (the §4 display-space grey decision).
UNVERIFIED-ON-WINDOWS until Joe runs it — no live leg is claimed
anywhere in this cycle.

Trunk source (Linkpoint-Android remote main f2016b31, session 262):
`core/env/Amblit.kt` (resolveBind) + `core/env/DynamicSH.kt`
(iblIntensity with probeScale) + `app/.../world/Materials.kt`
(reamblit) + `WorldRenderer.syncEnvironment` (the ~1/s call) +
`materials/prim_lit.mat` + `materials/prim_lit_mask.mat` (the term) +
`AmblitTest` 16/16, `DynamicSHTest` 15/15, `AmblitMaterialTest` 5/5.
Capture note:
`~/workspace/goals/linkpoint-viewer-new-version-continual-development/hidden_files/amblit-wiring-s262.md`.

## §1 — What the bridge landed

| Piece | Contents |
|---|---|
| `SceneRenderer.kt` | `uAmblitGrey` (float) / `uAmblitLightDir` (vec3) / `uAmblitWeight` (float) in `LIT_FRAGMENT` + `LIT_UNIFORMS`; the amblit block after the projector block, before the water fog (pinned order projector → amblit → water fog → haze); `currentAmblitBind` field (material defaults grey 0 / weight 0 until the first resolve); resolve in `frame()` from the same sample that feeds `uAmbient`; bind in `setLitLighting` (the one funnel for drawObjects / drawWater / drawHudOverlay); `litShaderHasAmblitUniforms()` + `litShaderHasAmblitTerm()` predicates |
| `ShAmbient.kt` | `iblIntensity(ambient, probeScale)` — the Lumiya luminance×4 base × probe weight, spec-only pure function (the WinUI shell applies it to its IndirectLight; the bridge binds nothing with it) + `IBL_INTENSITY_FACTOR/MIN/MAX` (4.0 / 0.05 / 4.0) |
| `SelfTest.kt` | 5 new checks in `runAmblitChecks` (now 23): uniforms present, term order + accumulation, projector term preserved, iblIntensity pins, −0.0 epsilon handling |
| `Amblit.kt` | Doc touch-ups only (K-M57-2/K-M57-3): the wiring is no longer "the cycle 58 target" — it is cycle 59, LANDED; the 0.75 note recorded with the O-M57-5 answer; the iblIntensity consequence marked LANDED |
| This file | The wiring record (§2–§9) + the two decisions (O-M57-1, O-M57-5) |

## §2 — The bridge input rule (unchanged from cycle 57)

`Amblit.resolveBind` takes the **RAW** sky ambient —
`ShAmbient.sceneAmbient(env)` — never `env.ambientColor`. The local
base-seed is still PRE-E-6, so `EnvSample.ambientColor` is the RAISED
sunAmbient by day (base-seed `RegionEnvironment.kt`: `ambientColor`
is `state.sunAmbient` when the sun is up; the trunk's post-E-6
`ambientColor` is the raw `sky.ambient` instead). The selftest pins
the rule both ways (raw → 0.08944999032424292; raised 0.4375 → a
different grey).

`probeScale` is 1.0 (auto-adjust) in the bridge's resolve call until
the base lands `Sky.reflectionProbeAmbiance` — re-verified this cycle:
0 `reflectionProbeAmbiance` / `reflection_probe_ambiance` hits in
base-seed `src/`. The bridge passes 1.0 and does NOT fake a base
value (base follow-up, §9).

## §3 — The bind (the `reamblit` equivalent)

Trunk (`WorldRenderer.syncEnvironment`, s262): after
`materials.relight(lighting)`, `Amblit.resolveBind(sample.ambientColor,
sample.sky.cloudShadow, sample.sky.reflectionProbeAmbiance)` then
`materials.reamblit(grey, lightDir, weight)` over every cached lit +
lit-masked instance, on the ~1/s environment cadence; new instances
start with the material defaults (grey 0, weight 0) until the next sync.

Bridge translation:

1. **Cadence is per-frame, not ~1/s — a deliberate deviation, not a
   drift.** The bridge has no ~1/s environment sync: `frame()` samples
   the environment and binds `uAmbient` every frame, and the trunk's
   throttle exists for Filament material-instance update cost, which
   the bridge does not pay (its binds are 3 `glUniform` calls per
   pass). The resolve sits in `frame()` right after the ambient split
   (the trunk's relight-then-reamblit order, minus the relight the
   bridge has no copy of), from the SAME sample that feeds `uAmbient`
   — the one-resolver property is preserved, and the values change
   only as fast as the sky does. A ~1/s throttle would be a new
   mechanism with no bridge precedent; it is not added.
2. **No "new instance" lag in the bridge.** The bridge has no material
   instances — every lit draw binds fresh uniforms from
   `currentAmblitBind` — so the trunk's one-sync lag note does not
   apply. Before the first resolve the field holds the material
   defaults (grey 0, weight 0), and GLSL uniforms default to 0, so the
   additive vanishes either way.
3. **Light direction is `sun`.** The trunk passes
   `sample.state.lightDirection` (direction towards the light); the
   bridge's `sun` is the same direction, already normalised (E-1
   `sceneLight`). The bind reads it in `setLitLighting`, the one funnel
   for all three lit-program uses (drawObjects, drawWater,
   drawHudOverlay), so the water surface — not a prim face — carries
   the same values as program state, exactly as the projector flag
   does.
4. **Unconditional on the dynamic-sky IBL flag**, as in the trunk:
   amblit is the analytic ambient the viewer always applies
   (softenLightF); at the default scale the weight is 0 and the
   additive vanishes.

## §4 — Bridge colour-space decision (O-M57-1 — DECIDED this cycle: (b))

The trunk's `uAmblitGrey` is a LINEAR grey; the bridge lit program
works in DISPLAY-encoded space (textures sampled raw, no linear
pipeline; only the water-fog step linearises with the 2.2 gamma pair).
Decision: **(b) — the additive goes inside a linearised `col`**
(linearise `col`, add the linear term, re-encode), the shape the
water-fog step already uses. Option (a) (a display-encoded grey
uniform added to `col` in display space) is REJECTED on evidence.

Worked values (hand-computed, python3, this cycle — ambient 0.25,
half cloud → grey 0.08944999032424292 linear; s = 0 → weight 1.0;
base 0.5 display; normal factor 1.0; col linear 0.1, display 0.3511):

- (a): grey display = 0.0894^(1/2.2) = 0.3338; term =
  0.3338 × 1 × 1 × 0.5/π = **+0.0531 display**.
- (b): base linear = 0.5^2.2 = 0.2176; term linear =
  0.0894 × 0.2176/π = 0.0062; col 0.1 → 0.1062 linear →
  display delta **+0.0097**.

(a) over-brightens the additive by **~5.5×** at these values — the
display-space addition of an encoded grey is not the linear addition
the trunk performs (addition, unlike multiplication, is not
gamma-invariant: the bridge's `base.rgb * light` display multiply IS
the linear-correct product, but an encoded-grey display ADD is not the
linear add). (b) reproduces the trunk's linear term exactly (same
0.0062 added to the same linear colour) and reuses the waterFog
gamma-pair pattern already in this shader. The round-trip also
linearises the emissive + projector terms already in `col` — the same
approximation waterFog makes. The block is gated on
`uAmblitWeight > 0.0` (the trunk runs its block unconditionally; weight
0 adds nothing either way), so the default sky renders bit-identical
to before. On-screen look is still unverified until Joe runs it; the
noon brightness calibration re-check rides with the live leg (§9).

The masked sibling needs no bridge decision: this single lit program
already discards on `base.a < 0.02`, so one term covers opaque +
masked faces.

## §5 — WinUI 3 Filament-shell remainder (M3)

The WinUI 3 shell (Filament on Vulkan, over the base mingwX64 DLL)
takes the trunk expression verbatim, because it runs the trunk's
materials:

1. **`prim_lit.mat` + `prim_lit_mask.mat` — LANDED ON THE TRUNK
   (s262, f2016b31).** Both declare the three uniforms
   (`uAmblitGrey` / `uAmblitLightDir` / `uAmblitWeight` — the
   precomputed 1−s, NOT the raw scale; no `uAmblitProbeScale` exists)
   and accumulate `material.postLightingColor += vec4(amblitTerm,
   0.0)` after the projector block's plain `=` — verified by reading
   the trunk files this cycle (the term, the `+=`, and the order are
   all present; `AmblitMaterialTest` 5/5 pins them). **pc-seed holds
   no `.mat` files** — the WinUI shell consumes the trunk materials
   verbatim via the base DLL — so there is nothing to edit here; the
   .mat wiring is VERIFIED-ON-TRUNK, Windows proof pending Joe's PC
   run. The masked sibling's fog-hook ordering vs `postLightingColor`
   is still UNPINNED (the s246 open flag, carried — the amblit term
   rides the same slot as the projector term, so no new question).
2. **IndirectLight intensity carries the s² probe weight** —
   `DynamicSH.iblIntensity(ambient, probeScale)` = Lumiya base ×
   `probeMixWeights(probeScale).probeWeight`; s² in the normal [0, 1]
   range, the raw scale above 1, 0 below 0 — the old 0.05 floor is
   GONE from the result (the base still clamps to [0.05, 4.0] before
   the multiply, so a black ambient at s = 1 still returns 0.05, as
   the old rule did). The bridge's `ShAmbient.iblIntensity` is the
   pure-function mirror of it (same formula, `DoubleArray` form — the
   pins agree to 0.001); the shell applies it to its IndirectLight.
   `IndirectLightManager.update` gains `probeScale` (default 1.0) on
   the trunk; the shell mirrors that signature.
3. **Reflections fingerprint uses the probe-scale-aware
   intensity** (trunk: `ReflectionsManager.update` fingerprints with
   `DynamicSH.fingerprint(sh, iblIntensity(ambient, probeScale))`) —
   so a probe-scale move rebuilds the IndirectLight and the cubemap
   skybox on the same sync. The bridge has no fingerprint function
   (no SH, no cubemap); the rule is recorded here for the shell.
4. **Noon brightness calibration must be re-checked on device after
   the wiring** (the `iblIntensity` rule changed) — never assumed.
   Same for the bridge's §4 decision: on-screen look is unverified
   (no device) until Joe runs it.

## §6 — Traps (carried from s262, all pinned in the selftest)

- **Negative-zero probeWeight (−0.0).** A tiny-negative probe scale
  gives `probeWeight = 0.0 × −1e-17 = −0.0` — equal in value to 0.0,
  distinct under `Double.equals`. The selftest compares field-wise
  with epsilon only (as the trunk's `AmblitTest` does); never
  data-class `==` on an `AmblitBind`.
- **Uniform is `uAmblitWeight` (precomputed 1−s), NOT
  `uAmblitProbeScale`.** Pinned in `litShaderHasAmblitUniforms`.
- **The term accumulates, never overwrites.** `col +=` via the
  linearise round-trip in the bridge; `+=` on `postLightingColor` in
  the trunk materials. The projector term is re-checked intact by its
  own predicate.
- **NOT emissive, NOT ambientOcclusion.** Pinned in
  `litShaderHasAmblitTerm` (the block never mentions `uEmissive`).
- **The TS reference generator (`tools/env_ref.ts.txt:385`) still
  computes the raised `sunAmbient`** — not this chunk; the fixture's
  values are unchanged.

## §7 — O-M57-5 ANSWERED: `RenderSkyAutoAdjustAmbientScale` 0.75

**Question:** does `ShAmbient.sceneAmbient` already return the
0.75-scaled ambient, or must the wiring chunk apply it before
`resolveBind`?

**Answer: NO — it does not, and the wiring chunk does NOT apply it.**

Evidence, all re-verified this cycle:

1. `ShAmbient.sceneAmbient` returns `env.sky.ambient` verbatim by
   day (`env.state.moonAmbient` by night) — no scale anywhere in the
   function.
2. The trunk's wiring input is the same raw value:
   `WorldRenderer.syncEnvironment` passes `sample.ambientColor`, and
   the trunk's post-E-6 `EnvSample.ambientColor` is `sky.ambient`
   (raw) by day — the trunk's own doc cites the AMBIENT uniform as
   `getTotalAmbient()`, the raw ambient (`llsettingssky.cpp:1758`).
   (The bridge must NOT read `env.ambientColor`: the pre-E-6
   base-seed's `ambientColor` is the RAISED `sunAmbient` — §2.)
3. No 0.75 factor exists anywhere in the trunk core, the base-seed,
   or the bridge (grep-verified this cycle: the only "0.75" hits are
   the `ambientLightingFactor` range doc and the `Amblit.kt` doc
   cite itself). The trunk's s262 wiring does not apply it either.

So the bridge matches the trunk exactly, and the 0.75 remains an
unported viewer detail in BOTH. The trunk doc's cite
(`RenderSkyAutoAdjustAmbientScale` 0.75, `llsettingsvo.cpp:799`,
"scales the `ambient_color` uniform itself, not the scale", line
numbers unpinned) does not establish which mode it applies in or
whether the ambient that feeds amblit is the scaled uniform — the
trunk is the authority for the viewer-behaviour call and the trunk
didn't port it, so the mirror does not invent it. Carried as open
deviation **O-M59-1**: if the viewer's auto-adjust ambient scale
applies to the ambient that feeds amblit, both trunk and bridge
greys are off by that factor in auto-adjust mode.

## §8 — C-ABI

0 `amblit` hits in the 672-line header draft
(`hidden_files/c-abi-header-draft.h`) — freeze unchanged. Correct,
and now decided (the mirror-57 open question): the bind rides the
existing environment sync — it resolves from the same `EnvSample`
the sync already consumes, and the bridge bind is bridge-internal
(`setLitLighting`). No new C-ABI names are proposed this cycle. The
WinUI shell's `reamblit` equivalent reads the probe scale from the
same environment sync once the base field lands; if that sync does
not yet carry `reflectionProbeAmbiance`, that is a C-ABI follow-up
owned by the base landing (the field does not exist in base yet at
all), to be verified against the header draft then — not invented
here.

## §9 — Open items

- **O-M59-1:** the 0.75 auto-adjust ambient scale (see §7) —
  unported viewer detail in trunk + bridge; trunk owns the call.
- **O-M59-2:** `Sky.reflectionProbeAmbiance` in the base (parse from
  `reflection_probe_ambiance` / `reflectionProbeAmbiance`, absent →
  1.0 auto-adjust, lerps in `blendSky`, 1.0 in `DEFAULT_SKY` and the
  legacy WindLight presets) — base side; the bridge passes 1.0 until
  it lands. (Carried from O-M57-2.)
- **O-M59-3:** noon brightness calibration re-check on device (the
  `iblIntensity` rule changed) + the §4 decision's on-screen look
  (carried from O-M57-3).
- **O-M59-4:** the masked sibling's fog-hook ordering vs
  `postLightingColor` is still unpinned (s246 open flag, carried).
- **O-M59-5:** live leg on Joe's PC — UNVERIFIED-ON-WINDOWS until he
  runs it; no MSVC/WinUI compile here, no live login leg.

## §10 — Verification

Isolated scratch build (point-in-time base snapshot via `git
archive` + working-tree copy, own output dir, all `.deps` jars
already present, ZERO downloads, `JAVA_OPTS=-Xmx3g`) — full-tree
kotlinc compile + `--selftest`. See the build log in the Windows
goal `hidden_files/mirror59-build.log`. Counts: 23 amblit checks
(18 from cycle 57 + 5 new this cycle), all green; the full selftest
count is in the log.
