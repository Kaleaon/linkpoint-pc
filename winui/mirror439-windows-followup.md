# Mirror cycle 439 — Windows follow-up

Target: Android PR #58 merge `e66ea60000914d798d0eaf7a6cbc04d10acc0f68`
(parents `fad5c26a` + `a5d63988`, 7 files +176/-21)
"Isolate Filament texture uploads and use non-deprecated
ToneMapper in glow grading" (diff pinned via the PAT route,
`gh.py GET`, `GH_LIMIT=1000000`). Android: new
`FilamentTextureUploads.kt` +74 (sole
`Texture.PixelBufferDescriptor` / `@Suppress("DEPRECATION")`
seam, three `uploadImage` overloads: full level, 2D sub-rect,
3D slice/cubemap face), 7 call sites rerouted in
`GpuTextures.kt` (media dirty-rect RGBA, placeholder RGBA,
decoded RGBA + `generateMipmaps` when levels > 1),
`Materials.kt` (1x1 white RGBA, 1x1 white cubemap faces 0..5),
`ReflectionsManager.kt` (per level/face RGB
`UINT_10F_11F_11F_REV`), `Terrain.kt` (R/UBYTE composition);
`WorldRenderer.kt` glow grading via `ToneMapper.Linear/ACES/
Filmic` + `ColorGrading.Builder.toneMapper(...)` +
`view.colorGrading` assignment (NEUTRAL -> Linear, tint 0,
syncGlow's own suppress removed), `view.colorGrading = null`
before `destroyColorGrading` in `destroy()`; new
`FilamentDeprecationGuardTest.kt` +83. Zero core/base files,
so base is untouched here too (U-67 in flight).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/FilamentUploadGradingPolicy.h` — pure
  C++ contract, no WinRT/Filament/UI/IO. The WinUI shell has
  no live Filament renderer surface yet, so this pins the
  contract; no wiring is claimed. Windows translation: the
  deprecation Android isolates is a Java-binding artifact
  (Filament 1.81.0 Java `PixelBufferDescriptor` is
  `@Deprecated`, every `setImage` still requires one); in C++
  the descriptor is the ordinary upload vehicle, so the seam
  discipline travels instead — exactly one future TU
  (`FilamentTextureUploads.h/.cpp`) may name
  `PixelBufferDescriptor` or call `setImage`, at most one
  MSVC `#pragma warning(suppress: 4996)` and only there, and
  the seam owns source-byte lifetime until the descriptor
  completion callback (C++ raw pointer + size + callback vs
  Android direct ByteBuffer). Pinned as data/vectors:
  the three upload shapes, only the format/type pairs the 7
  call sites use (R/UBYTE=1B, RGBA/UBYTE=4B,
  RGB/UINT_10F_11F_11F_REV=4B; others rejected), overflow-safe
  required-bytes + validation (level/offsets/extents, cubemap
  face 0..5, depth 1, buffer size), the 7-site inventory
  (mipmaps only on decoded), `cinematic::ToneMapperCurve`
  (cycle 417) -> Filament ToneMapper mapping with
  Neutral->Linear, ColorGrading builder spec (tint pinned 0),
  syncGlow/destroy step ordering (assign new/null before
  destroying old; clear -> destroyColorGrading ->
  destroyView; else-branch post flag untouched, as-is), and
  a runnable static guard mirroring
  `FilamentDeprecationGuardTest` (descriptor/setImage only in
  seam, suppress at most one in seam, no
  `setToneMapping(`/`.toneMapping(`/`->toneMapping(` anywhere,
  seam must exist — no vacuous pass).
- `ClInclude` registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: no live renderer, no `FilamentTextureUploads`
seam TU yet, no Filament link claimed.

Verification: fixed `sweep.py` (contents updated:
FilamentUploadGradingPolicy in list, 22 headers) — see
Windows STATE.md mirror-cycle-439 entry for counts.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: land the live `FilamentTextureUploads.h/.cpp` seam
with the Windows Filament renderer (descriptor + callback
lifetime, three upload shapes), wire the 7 call-site
analogues and syncGlow/destroy grading lifetime through it,
run `runDeprecationGuard` over the shell sources in the
build/test path; MSVC compile; push re-chain/signer.
