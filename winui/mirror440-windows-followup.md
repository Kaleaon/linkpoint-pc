# Mirror cycle 440 — Windows follow-up

Target: Android PR #61 merge `cd40b9cb1656423855ad607c738889000666d9db`
(parents `46ea14d6` + `2c319446`, 9 files +521/-553) "Share
WaterMaterialDriver across EnvironmentRenderer and
WaterPrimRenderer" (diff + full `WaterMaterialDriver.kt`
pinned via the PAT route). Android: new
`WaterMaterialDriver.kt` +319 (`WaterSurfaceParams` contract +
one shared driver owning the `water.mat`/`underwater.mat`
instances, all sampler binds and uniform writes, and the
above/underwater instance swap), `EnvironmentRenderer.kt`
+44/-268 and `WaterPrimRenderer.kt` +54/-220 slimmed to
populating `WaterSurfaceParams`, `WorldRenderer.kt` +14/-6
paired binds deduped behind
`bindWaterEnvironmentMap`/`bindWaterRefractionMap`, 5 guard
tests repointed at the shared driver. Zero core/base files,
so base is untouched here too (U-67 in flight).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/WaterMaterialDriverPolicy.h` — pure
  C++ contract, no WinRT/Filament/UI/IO. The WinUI shell has
  no live Filament world-renderer/water surface yet, so this
  pins the contract; no wiring is claimed. Windows
  translation: the dedup discipline travels, the mechanism is
  re-expressed — the policy is a pure state machine returning
  the ordered action list (uniform writes, sampler binds,
  instance swap, destroys) for the one future TU
  (`WaterMaterialDriver.h/.cpp`, Filament C++ on Vulkan) to
  execute; only that TU may write water/underwater uniforms.
  Pinned exactly: wave tables (uFrequency/uPhase/uAmplitude/
  uDirection01/uDirection23), uNormalScale 0.06, the 25 init
  seed writes in order (white normal maps, white-cubemap env,
  clamp-linear refraction, explicit matc-default guards,
  underwater uLightDir (0,0,1)/uVolumetric 0), mid-session
  initial env/refraction seeding, identity-gated
  bindEnvironmentMap/bindRefractionMap (null restores
  placeholders; refraction always clamp-linear), the full
  per-sync update order (atmosphere first, displacers,
  normal-map bind, glint/refraction, all 9 underwater
  uniforms every sync, swap last incl. the instance-0
  flag-flips-anyway quirk), normal-map bind lifecycle
  (readiness gate, next-texture fallback to current,
  white-restore disable), onBeforeDestroyTexture
  rebind/unbind, destroy order water-then-underwater,
  region-vs-prim parameter population as the only delta
  (region cross-fade/blend/REGION vs prim single-map/PRIMS
  with exact absent-value rules), WorldRenderer paired-bind
  dispatch region-then-prims, and a runnable source guard
  mirroring the 5 repointed Android guard tests (driver-only
  uniform writes, delegation, forwards, unbind-before-
  reflections-uninstall, clamp-only refraction). Core-resolved
  values (resolveWaterNormalBind, WaterGlint, WaterFog,
  WaterPrimRefraction.resolve, cutsForLevel, atmosphere) are
  injected inputs, never reinvented.
- `ClInclude` registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: no live renderer, no `WaterMaterialDriver`
TU yet, no Filament link claimed.

Verification: fixed `sweep.py` (contents updated:
WaterMaterialDriverPolicy in list, 23 headers) — see Windows
STATE.md mirror-cycle-440 entry for counts.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: land the live `WaterMaterialDriver.h/.cpp` TU with
the Windows Filament renderer executing the action list,
wire region + prim water through regionParams/primParams and
the paired-bind dispatch, supply core-resolved inputs via the
base C ABI, run `runWaterDriverGuard` over the shell sources
in the build/test path; MSVC compile; push re-chain/signer.
