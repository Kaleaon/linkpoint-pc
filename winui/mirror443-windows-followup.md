# Mirror cycle 443 — Windows follow-up (Android PR66)

Target: Android PR66 merge `43b637ee46a85ad5c50da21acb7c89cdeb6f6890`
(parents `e46dd861` + `0f909b94`, 15 files +835/-57):
`perf(scene): gate media/water scans on dirty updates and split
structural vs motion versions`. Diff pinned exact via the PAT route
(`gh_read.py` GET, `GH_LIMIT=1000000`). PR77 spatial-index/offload
delta (cycle 435) not re-mirrored.

Landed locally only (NOT pushed — Shout-fix re-chain onto pc remote
head `9637acf8` + signer gate pending, Windows loop owns it):
`winui/LinkpointWinUI/SceneDirtyMotionPolicy.h`, registered in
`LinkpointWinUI.vcxproj` + `.filters`. Pure C++ contract, no
WinRT/Filament/UI/sockets; contract-only — the WinUI shell has no
live scene/renderer surface yet, so no wiring is claimed.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

## What the contract pins

- **Version split**: `version` bumps on any change;
  `structuralVersion` only on topology/appearance/media/override/
  texture-bearing updates, never texture-free motion. Per-message
  structural bumps coalesce to one; `version` bumps once per
  object message regardless. Direct mutators keep PR66's guards
  (owner only when present+changed, conditional only when changed).
  Renderer sync, background frame prep, retained draw cache, asset
  prefetch and the BoM attachments card key freshness on
  `structuralVersion` (`freshnessKey`); a source guard flags bare
  `scene.version` reads in those consumers.
- **Bounded motion queues**: cap `MAX_DIRTY_MOTION_IDS = 2048`
  distinct localIds per consumer, dedup set; the 2049th distinct
  id clears the set and latches overflow (further adds no-op until
  drained); overflow drain returns empty+overflowed and resets.
  Motion fan-out is root + linkset descendants to every consumer.
  Windows translation: Android's second consumer is the GLES
  renderer; Windows has one Filament/Vulkan renderer, so the
  second independent queue belongs to background frame prep /
  retained draw cache. Semantics identical, identity differs.
- **Dirty media/water/killed sets**: exact `recordMediaAndWaterDirty`
  rules (new object: media iff `mediaVersion` present, water iff
  `text` present; changed media version or replaced fullId with
  media; text / attachment-link / fullId change for water;
  replaced fullId queued as killed; attachment-link change walks
  text-bearing descendants BFS depth < 8). Drain drops dead ids,
  requeue only if still live, `markAllMediaDirty` for late
  ObjectMedia cap arrival, kill removes dirty entries and queues
  the fullId.
- **Check planners** (ViewerSession): killed prune first and
  unconditionally; media dirty set is not drained without the
  ObjectMedia cap; per-candidate order cap-reached→requeue (before
  any skip), no-fullId/unparseable/not-newer→skip,
  active/cooldown→requeue, else launch. Water: no-fullId or
  neither marker nor marked→skip; Fetch with no circuit or cap
  reached→requeue, `markFetched` only on launch; note eligibility
  `!attached && !isAvatar`. Fetch caps are core-injected (not in
  the PR66 diff). `WaterPrimTracker.removeAll` drops departed ids
  directly, no scene scan.
- **Frame decisions**: overflow forces full sync; otherwise the
  sync-policy verdict chooses full sync vs O(k) motion patch.
  Full sync passes the real dt to `updatePoses` (was 0) and
  suppresses the duplicate per-frame pose update. Periodic
  consumer: full sync on force / structural change / >200 ms
  resync (strictly greater), else patch.
- **Motion patch**: branch order avatar/animesh-rigged (unit
  scale) → owner-avatar attachment (skipped when animated-drawn,
  per-frame path owns it) → plain (abs scale, mesh-LOD recheck:
  desired≠current forces next sync). Effective LOD factor floored
  at 0.25. Retained-cache radius floors at 0.5 m, attachments at
  the injected floor. `hasTransparentFace` reset per drawn object
  per scan, set by the exact alpha predicate (threshold 0.98,
  alpha-mask and BoM-clear exceptions); transparent moved objects
  invalidate the retained draw cache for depth-sort order.

## Catch-up (live wiring, not claimed here)

- Base C ABI surface for `structuralVersion`, dirty drains and
  motion batches (core SceneStore is Android-core, not yet base —
  U-67); Windows shell must consume, never reimplement, the store.
- Live Filament renderer executing full-sync vs motion-patch,
  TransformManager in-place updates, attachment transforms,
  MeshLod selection, background prep worker keyed on structural.
- ObjectMedia / water-prim fetch wiring with the real per-sync
  caps from core.
- MSVC compile; push re-chain onto `9637acf8` + signer gate.
