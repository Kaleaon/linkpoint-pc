# Mirror cycle 414 — Sky world vertex domain: WinUI 3 follow-up

Translation spec + bridge contract. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 414, local commit on top of
f83e1a3, unlanded stack — push waits on the Shout-fix re-chain onto
remote 9637acf8, Windows loop owns it; signer gate fail-closed).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pin: Kaleaon/Linkpoint-Android 96331384
'refactor(materials): switch sky elements to world vertex domain'
(parent fe51689d, 34 files).

## What the trunk changed (per coordinator brief)

- `aurora_sky.mat`, `clouds.mat`, `god_rays.mat`, `stars.mat`:
  vertex domain device -> world; domes are camera-centered
  world-space geometry. This SUPERSEDES cycle 369's device-domain
  pin for these layers; cycle-369 depth-culling (true, depthWrite
  false), 1050 m dome distance, discard thresholds and
  premultiplied-alpha cloud/star output carry over unchanged.
- New materials: `sky.mat`, `underwater.mat`, `water.mat`.
- Renderer / environment / terrain / particles / water / materials
  changes, plus core `CameraRig` + `FilamentRenderPolicy` contract
  (camera position feeds the dome centre each frame).

## Bridge contract landed this cycle

`PcFilamentRenderPolicy.kt`: `PC_SKY_VERTEX_DOMAIN = "world"`,
`PC_SKY_WORLD_DOMAIN_MATERIALS`, `PC_SKY_NEW_MATERIALS`,
`resolvePcSkyDomeCenter(camera)` (= camera position) and
`resolvePcSkyDomeVertex(camera, unitDirection)` =
camera + direction * 1050 m, non-finite input degenerating to the
camera position (never NaN). Vectors in SelfTest
`runMirrorCycle414SkyWorldDomainChecks()`.

## WinUI 3 build order (Filament on Vulkan, Windows parameters)

1. Sky-element materials declare `vertexDomain : world`; dome
   geometry is built/placed in world space centred on the camera
   (shell camera rig: mouse+keyboard orbit/fly, multi-window —
   centre follows the active view's camera, per view), radius
   1050 m, inside the shell far plane (dome < far, 50 m margin
   class as cycle 369). No device-space `clip.xyww`-style pins.
2. Add sky / underwater / water materials alongside the existing
   layers; underwater/water follow the same world-space placement
   where camera-centred, otherwise their world geometry as authored.
3. Keep cycle-369 gates: showCloudsAndStars / showSkyAurora /
   showGodRays / showSky, discard-below-threshold, premultiplied
   alpha. These land WITH the shell sky passes, not before.

## Spec gaps (recorded — never faked)

- No trunk diff readback this cycle (Android commit not in the
  local tree; gh.py/gh_fetch execution-risk flag Dec 9), so the
  per-file terrain / particles / water / environment deltas and the
  exact sky/underwater/water material bodies are NOT pinned here.
  Re-read 96331384 when the flag clears and amend this note before
  the shell implements those files.
- Bridge GL path still has no sky-dome/aurora/cloud/star/god-ray
  draw pass (sky = glClearColor horizon); world-domain placement is
  shell behaviour, contract-only on the bridge.
- No base change (base f251ca87; U-67 in flight, base-seed untouched).
- No forward/back dispatch touched; no movement state read/written.
