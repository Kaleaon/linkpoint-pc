# Mirror cycle 369 — Materials / renderer: WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 369, local commit on top of
e191744); this document is the WinUI 3 shell's build order for the
same materials/renderer surface, in the shell's own parameters
(mouse + keyboard, multi-window resizable desktop UI, menu bar,
Windows entitlements/sandbox and file-access conventions).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pins (Kaleaon/Linkpoint-Android 2.0.5 landing 853f4c00
'feat(materials): enable depth culling and correct sky dome
clipping', parent d7557524; remote main fe51689d is a README-only
marker on top; v2.0.0.107 live): the MATERIALS/RENDERER half only —
14 files + tests. The UI-shell half (ClassicAppShells /
LiquidGlassShaders / SkinNativeControls + UI deltas) is cycle 370
and is NOT covered here.

## What the trunk changed

- `aurora_sky.mat`, `god_rays.mat`: `depthCulling : false` →
  `true` (depthWrite stays false); vertex pins the sky layer to a
  1050 m dome (`getWorldCameraPosition() + getPosition().xyz *
  1050.0` via `getClipFromWorldMatrix()`; god rays use
  `getClipFromViewMatrix() * vec4(0.0, 0.0, -1050.0, 1.0)`); the
  old `clip.xyww` far-plane pin is GONE (under Filament reversed-Z
  it pinned to the NEAR plane, `z/w = 1.0`); below-threshold output
  is `discard`, never black (`elev <= 0.05 || uAuroraStrength <=
  0.005` for aurora; `uRayStrength <= 0.005` and intensity `<=
  0.002` for god rays). God-ray shape retuned: radial decay
  `exp(-dist * 2.45)` / core `exp(-dist * 9.0) * 0.24`, strength
  factor 0.42, clamp 0.45.
- `clouds.mat`, `stars.mat` (new mobile-compiled overrides):
  `depthCulling : true`, `depthWrite : false`, device vertex
  domain, same 1050 m dome projection; clouds discard at `alpha1
  <= 0.001` and output PREMULTIPLIED alpha
  (`vec4(mapped * alpha1, alpha1)`) for Filament's transparent
  (ONE / ONE_MINUS_SRC_ALPHA) blend, so clear sky (alpha 0) never
  adds a translucent white haze veil; stars discard at alpha `<=
  0.001` and premultiply the same way
  (`vec4(col.rgb * col.a, col.a)`).
- `core/scene/FilamentRenderPolicy.kt` (new, pure): the resolvers
  the bridge ported as `PcFilamentRenderPolicy` — see
  `PcFilamentRenderPolicy.kt`. Constants: reversed-Z far plane NDC
  0.0, max bloom highlight clamp 4.0, max Filament bloom strength
  0.28, max god-ray strength 0.45. `resolvePostProcess`: bloom ×
  0.35, cap 0.28, 3 levels, highlight clamp 4.0, LINEAR tone
  mapping; off → `postProcessingEnabled = false`.
  `resolveViewFog`: OFF by default (Z-up world vs Y-up fog); when
  enabled: distance 36, cut-off `drawDistance * 1.10` clamped
  `[64, CAMERA_FAR − 40]`, maxOpacity `fogDensity * 14` in
  `[0.04, 0.45]`, density `* 0.25` in `[0.0005, 0.012]`,
  heightFalloff 0, `fogColorFromIbl` false, inScatteringSize −1.
  `resolveDynamicResolutionEnabled`, `resolveGodRaysStrength`
  (× 0.65, cap 0.45, 0 if !showSky / !showGodRays / isolated),
  `resolveSkyAuroraStrength` (clamp 0..1).
- `RenderDebugFilter` new toggles + defaults: showCloudsAndStars /
  showSkyAurora / showGodRays / showFilamentBloom true,
  showFilamentViewFog false, enableDynamicResolution true.
- `RenderPipelineTelemetry` + diagnostics snapshot wiring +
  `## Render Pipeline & Post-Processing Telemetry` markdown
  section (mirrored in the bridge as
  `PcRenderPipelineTelemetry.toMarkdownSection()`).
- `EnvironmentRenderer`: `setLayerVisibility` gains
  `showCloudsAndStars`; `updateAurora` takes effective aurora /
  god-ray strengths; god-ray draw gated on showGodRays.
- `WorldRenderer`: `syncGlow` / `syncAuroraFog` resolve through the
  policy; dynamic-resolution resolve goes through the policy gate;
  diagnostics snapshot carries the telemetry.
- Tests: `FilamentRenderPolicyTest` (policy goldens),
  `FilamentAtmosphereMaterialsTest` (`.mat` rules), plus
  CloudMaterialTest / StarMaterialTest deltas.

## WinUI 3 build order (Filament on Vulkan)

1. Apply the `.mat` rules to the shell's Filament materials
   (aurora sky, god rays, clouds, stars): `depthCulling : true`
   with `depthWrite : false`, device vertex domain, 1050 m dome
   projection via the active projection matrix, `discard` below
   the thresholds above (never black output), premultiplied-alpha
   cloud/star output. The 1050 m dome sits inside the trunk's
   CAMERA_FAR (1100 m); the bridge GL far is 1200 m — the shell's
   own far plane is its own parameter, but the dome MUST stay
   inside it (dome < far, with the same 50 m margin class as the
   trunk: dome 1050, far ≥ 1100).
2. Apply the post-process plan through `PcFilamentRenderPolicy`
   (the bridge publishes `lastFilamentPostProcessPlan` per frame):
   `View.setToneMapping(LINEAR)` + `BloomOptions` (strength /
   resolution ≤ 384 / 3 levels / threshold / highlight 4.0 /
   lens flare off / ADD blend) + `isPostProcessingEnabled` exactly
   when the plan says to — never per frame. Behaviour change to
   carry: applied bloom is now 0.11375 at the defaults (0.325 ×
   0.35), not 0.325; resolution 384, levels 3.
3. Apply the view-fog plan through `lastFilamentViewFogPlan`:
   `View.setFogOptions` exactly when the plan is enabled (default
   OFF — do not enable it for the Z-up world unless the diagnostic
   opt-in is on); when enabled, the Z-up-safe parameters above
   (heightFalloff 0, no IBL fog colour, inScatteringSize −1).
4. Apply the dynamic-resolution gate: the shell's
   `DynamicResolutionOptions` enablement is the policy-resolved
   value (`SceneRenderer` publishes it via
   `renderPipelineTelemetry.dynamicResolutionEnabled`).
5. Render the telemetry section (`renderPipelineTelemetry.
   toMarkdownSection()`) in the diagnostics overlay / status
   line, in the trunk's section shape.
6. Layer visibility: `showCloudsAndStars` gates the cloud + star
   layers; god-ray draws gate on `showGodRays` as well as
   `showSky`. These gates live in the shell's sky passes, which do
   not exist yet — they land WITH the passes, not before.

## Spec gaps (bridge-side, recorded — never faked)

- The bridge GL path has NO sky-dome / aurora / cloud / star /
  god-ray draw pass (the sky is a `glClearColor` of the sampled
  horizon), so the sky-layer depth rule (depth-tested sky layers,
  1050 m dome, discard-below-threshold, premultiplied-alpha cloud
  output) is specified here for the shell and is NOT a bridge
  behaviour. The constants are pinned in
  `PcFilamentRenderPolicy.kt` (`PC_SKY_DOME_DISTANCE_METERS`,
  `PC_REVERSED_Z_FAR_PLANE_NDC`, `PC_*_DISCARD_*`).
- The bridge GL path has no reversed-Z equivalent (standard depth,
  near 0.1 / far 1200); the reversed-Z far-plane constant is
  Filament-side only.
- The bridge has no `AuroraAtmosphereFrame` / `AuroraRenderSettings`
  (linkpoint-base at f251ca87 is pre-aurora-frame); the bridge
  resolvers take `PcAuroraFrameInput` (null until the aurora work
  lands a frame) and the `GlowSettings` strength. The base-seed
  half of this cycle is NOT this leg's work (U-67 in flight;
  Session 2 flag still blocks base-seed ops).
- The bridge has no layer filter in its GL draws and no
  diagnostics snapshot type, so `PcRenderDebugFilter` gates the
  resolvers + telemetry today; draw gating and the diagnostics
  snapshot wiring are the shell's, per the build order above.
- No forward/back dispatch is touched by this cycle; no movement
  state is read or written.
