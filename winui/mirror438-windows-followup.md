# Mirror cycle 438 — Windows follow-up

Target: Android PR #63 merge `e3118eced080e630a28cb6dcabab593f97370035`
(parents `facb66d0` + `e922b6d7`, 2 files +116/-6)
"fix(materials): fix weather_precip.mat GLSL ES 3.00 compilation
for filamat-android (#47)" (diff + full .mat pinned via the PAT
route, `gh.py GET`, `GH_LIMIT=1000000`). Android:
`weather_precip.mat` +7/-6, new `WeatherPrecipMaterialTest.kt`
+109; zero core/base files, so base is untouched here too
(U-67 in flight).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/WeatherPrecipMaterialPolicy.h` — pure
  C++ contract, no WinRT/Filament/UI/IO. The WinUI shell has no
  live Filament weather surface and ships no .mat asset yet, so
  this pins the contract; no wiring is claimed. Windows
  translation: desktop matc compiles the same material source
  for Vulkan/SPIR-V, not filamat-android/GLSL ES, but all three
  PR #63 fixes are source-level Filament material-language
  rules and are enforced by a validator over the .mat text:
  1. `flipUV : false` — UV0 is signed quad corners
     [-0.5, +0.5]^2 and UV1 is per-drop seeds, not texture
     coordinates; any UV flip corrupts the streak geometry
     whatever the backend's texture-origin convention.
  2. Vertex stage reads `material.uv0` / `material.uv1` —
     `getUV0()`/`getUV1()` are fragment-only on every backend;
     the fragment stage keeps them (legal there).
  3. No reserved word as an identifier in either stage — the
     factor is `dropActive`, never the GLSL ES 3.00 reserved
     keyword Android originally used; the validator rejects
     the overlapping GLSL ES / desktop GLSL reserved set by
     whole-token scan of the original stage text (comments
     included, matching the Android test's strictness).
- Also pinned from the full .mat at `e3118ece`: name
  `weather_precip`, unlit / transparent / world,
  depthCulling true, depthWrite false, doubleSided true,
  requires [uv0, uv1], the exact 11 WeatherRenderer parameters
  with types (the `MaterialInstance::setParameter` contract),
  and premultiplied-alpha fragment output. CPU-side numeric
  helpers mirror the shader math (density step gating incl.
  clamping, uKind rain/snow/sleet bands at 1.5/2.5, speed/size
  variance, volume-axis floor 4.0, near-keep/near-fade/far-fade
  smoothsteps, kind alpha shapes, finalAlpha composition with
  unclamped density factor as-is, 0.85 ceiling, 0.004 discard,
  lightning tint) as shared reference vectors — not a CPU
  precipitation renderer.
- `ClInclude` registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: no live renderer/weather surface, no .mat asset
shipped, no desktop matc run claimed.

Verification: fixed `sweep.py` (contents updated:
WeatherPrecipMaterialPolicy in list, 21 headers) — see
Windows STATE.md mirror-cycle-438 entry for counts.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: ship `weather_precip.mat` as a Windows asset and run
desktop matc (Vulkan) over it in CI; wire WeatherRenderer
equivalent (quad buffer with signed UV0 corners + UV1 seeds,
11 setParameter calls per frame, density/kind from weather
state); run `validateWeatherPrecipMat` in the build/test path;
MSVC compile; push re-chain/signer.
