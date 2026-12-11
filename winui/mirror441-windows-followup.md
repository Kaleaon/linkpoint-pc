# Mirror cycle 441 — Windows follow-up

Target: Android PR #70 merge `3e699e623f843035ee60ad4f77f5d713dfa8388f`
(parents `3409846b` + `9fc84b79`, 4 files +555/-88) "fix(world):
prevent Filament MaterialInstance, texture, and shadow cascade
crashes" (diff pinned via the PAT route). Android: `Materials.kt`
+201/-74 (safe native-handle accessors, batch
`MaterialRetirementLogic`, `TextureRebindLogic`, texture-slot
validation at face/lit/lit-masked/lit-skinned creation, projector
guards), `WorldRenderer.kt` +30/-10 (active handles across all
primitive slots incl. beacon, resident-texture re-resolution,
cascade clamp 1..4), `HudRenderer.kt` +6/-4 (native-handle
collection across `getPrimitiveCount`), new
`FilamentRendererSafetyTest.kt` +318. Zero core/base files, so
base is untouched here too (U-67 in flight). The e2584fd5
sub-chunk B safety contract (cycle 427,
`RendererCrashSafetyPolicy.h`) is not re-mirrored; this is the
PR70 delta only.

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/FilamentRendererSafetyPolicy.h` — pure
  C++ contract, no WinRT/Filament/UI/IO. The WinUI shell has no
  live Filament world-renderer surface yet, so this pins the
  contract; no wiring is claimed. Windows translation: Android
  matches active instances by native pointer because
  `getMaterialInstanceAt` allocates a fresh Java wrapper per
  call; the C++ shell matches by native handle value, never
  object identity, scanning every primitive slot
  (`getPrimitiveCount`), never the face list. Pinned exactly:
  null/destroyed/throwing handle access reads 0; batch
  retirement (scan-order removal + `onRemoveRetired`, single
  `onBatchDestroy` including the stale-only empty-list call so
  texture bindings purge, stale purges uncounted); active
  collection for drawn + HUD (destroyed HUD contributes nothing)
  + beacon (primitives, plus material unless custom filamat);
  texture rebind before destroy (dead instances skipped,
  replacement tracked only when present, stale cache key always
  retired); `onBeforeDestroyTexture` plan (destroyed replacement
  counts as none, white fallback, use-flags clear only with no
  valid replacement, white/white-cubemap replacements untracked,
  projector `uProjMap`/`uUseProjector` rules, last-applied
  clearing); creation-time validation of all four PBR slots
  (destroyed = absent: key native 0, white bound, use-flag 0,
  untracked) with the pinned unlit/skinned sampler parameter
  names; projector activation gate; destroy-all live-only guard;
  resident re-resolution of the four slots after fetch (id +
  resident hit wins, otherwise fetched stands); shadow plan
  (cascades clamp 1..4, splits only above 1 from the pre-existing
  core `selectCascadeSplitPositions` 3-element strictly-increasing
  contract — validated, not reimplemented — map size clamp
  512..max, stable on); runnable source guard translating the
  Android source tests. Lit/lit-masked sampler names stay with
  `applyLitParams` (not in the PR70 diff, not invented here).
- `ClInclude` registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: no live renderer, no Filament link claimed.

Verification: fixed `sweep.py` (contents updated:
FilamentRendererSafetyPolicy in list, 24 headers) — see Windows
STATE.md mirror-cycle-441 entry for counts.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: land the live renderer/materials TU executing this
policy (handle collection over real renderables, batch destroy
with binding purge, rebind-before-destroy, slot validation,
resident re-resolution, shadow options), supply core
`selectCascadeSplitPositions` via the base C ABI, run the source
guard over the shell sources in the build/test path; MSVC
compile; push re-chain/signer.
