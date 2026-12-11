# Mirror cycle 435 — Windows follow-up

Target: Android PR #77 merge `74c8420eb8b5c0303100fd5f3fb90d590f748a28`
"Offload and spatially index PredictiveTexturePreloader off the UI
thread" (11 files, +930/-163; diff pinned via the PAT route,
`gh.py GET`, `GH_LIMIT=1000000`).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned by
the Windows loop):

- `winui/LinkpointWinUI/PredictivePreloadPolicy.h` — pure C++
  contract, no WinRT/UI/sockets/HTTP: 100 ms schedule gate
  (stamp-then-submit, motion-frame path, budget + enabled gates),
  worker single-pass CAS with drop-overlap, 128-id FIFO buffer
  (drain/clear/invalidate/shutdown, buffer only if open+enabled),
  shell warm queue caps (48 Filament / 128 GLES) and 2-per-frame
  GPU warming budget, top-down slab per backend; lock-guarded
  preloader state (enabled/telemetry/reset, disabled telemetry,
  significant-motion interval halving, lastPass stamped in-lock);
  spatially indexed planning (no scene snapshot; avatar/attachment
  indexes; near-halo + outer + optional look-ahead octree queries
  all excluding the viewport; three-query dedupe with the
  outer-recording rule); octree emit (radius reach, near-guard
  culler with culled count, silent exclude culler); flat
  24-float frustum planes with allocation-free sphere/AABB tests;
  world scoring (100 + dist - size bonus - approach bonus),
  predictive classification, top-K cutoff with min-dim early
  return and merge rules (cutoff not updated on merge, as-is);
  thread-safe resident-full set (preview uploads never add, media
  frames always add, prune/evict/destroy rules).
- Registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: the WinUI shell has no live renderer/session
surface yet, so nothing here is wired into App/MainWindow.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox;
host g++ self-test only). Core `PredictiveTexturePreloader` /
`FrustumCuller` / `SceneStore` / `SpatialOctree` are not in
linkpoint-base yet (U-67 in progress) — this header is the
shell-side contract until base exposes them via the C ABI;
delete/retire then. Desktop translation notes: planning runs on
a background executor, never the DispatcherQueue/render thread;
GPU preview warming stays on the render thread; mouse/keyboard
camera motion feeds the same pose stream Android touch does.

Not in this bounded chunk (catch-up): the background executor +
cancellation wiring, live SceneStore/octree query surface, the
Filament texture cache resident-full integration, telemetry UI,
MSVC compile, and the push gate.
