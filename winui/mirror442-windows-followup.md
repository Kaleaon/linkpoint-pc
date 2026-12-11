# Mirror cycle 442 — Windows follow-up

Target: Android PR #60 merge `0cb897023a3392d11f330dcbca6a900cabd64475`
(parents `cd40b9cb` + `f3e0a05f`, 12 files +807/-156) "perf(world):
evict uploaded CPU copies and stage top-down flips via
textureStagingPool" (diff pinned via the PAT route).
SharedTextureStreamer +137/-37, SharedRenderResourcePool +86/-38,
GlesGeometryCache +176/-11, GpuTextures/GlesTextureCache/
GlesWorldRenderer/GlesEnvironmentPasses/AvatarRenderer/
WorldRenderer/PriorityTextureLoadQueue, tests +241/-19.
Zero core/base files, so base is untouched here too (U-67 in
flight). The e258-B pool clamp (cycle 427), PR77 preload (435)
and PR58 upload seam (439) are not re-mirrored; PR60 delta only.

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/UploadedCpuEvictionPolicy.h` — pure C++
  contract, no WinRT/Filament/UI/IO. The WinUI shell has no live
  Filament world-renderer surface yet, so this pins the contract;
  no wiring is claimed. Windows translation: Android's backend-swap
  pin (GLES<->Filament) becomes an explicit device-loss /
  renderer-recreate pin on the single Filament/Vulkan backend —
  while pinned, decoded textures and packed geometry stay resident
  for re-upload; unpinned, GPU upload consumes the CPU copy.
  Pinned exactly: caps (texture 128 MiB, geometry 96 MiB, rigged
  24 MiB, ready-for-GPU 32 MiB, MIN_POOL 1024; fallback staging
  pool 4 KiB / 4 MiB / 12 MiB); refcounted pin floored at 0;
  pooled texture entry carries no retained top-down slab
  (totalBytes = dataBytes, attach/duplicate API deleted);
  decoded data pooled and packed geometry attached only while
  pinned; full-res never downgraded by preview; consume/evict
  after upload (preview mips stay pooled, pinned stays, byte
  totals floored at 0); rigged consume drops packed slabs and
  retains CPU faces only under min(geometry, rigged) cap,
  evicting others LRU-style protecting the kept key, removing
  the entry when its faces alone exceed the cap; ready-for-GPU
  byte accounting (replace subtracts prior bytes, negative
  coerces to 0, cap coerced to MIN_POOL, lowest-priority unread
  evicted — highest tier, farthest, oldest — never the
  just-enqueued id, evicted ids pool-evicted and track-dropped
  unless active; poll/remove/clear untrack bytes; dispatch
  blocked at/over the un-coerced cap); top-down flip staged
  from the staging pool (flip only exact RGBA8 height>1, slab
  released strictly in the PixelBufferDescriptor completion
  callback, immediately-plus-rethrow on setImage failure,
  owned fallback pool cleared with the cache, shared pool not);
  geometry scratch staging (strides 32/64, uint indices only
  ES3 and >65535 vertices, vertex dynamic / index static,
  index-then-vertex slab release in finally, index-failure
  deletes the vertex buffer, empty geometry uploads nothing,
  in-place static update refusals, joint clamp, weight
  normalize-or-(1,0,0,0) at sum>1e-5, short-index clamp,
  rigged bounds pads 0.5/0.5/1.2 floors 1.0/1.0/1.2).
- `ClInclude` registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: no live renderer, no Filament link claimed.
Note: the Android merge diff shows a leftover
`t.uploadImage(engine, 0, buf, ...)` context line after the new
`setImage` descriptor call in GpuTextures — not mirrored; the
descriptor path is the PR60 intent (flagged for the Android loop
if it is real at head).

Verification: fixed `sweep.py` (contents updated:
UploadedCpuEvictionPolicy in list, 25 headers) — see Windows
STATE.md mirror-cycle-442 entry for counts.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: land the live renderer TU executing this policy
(shared pool + streamer over the base C ABI, staging-pool
descriptor uploads, consume-after-upload at every upload site,
scratch-staged geometry upload), MSVC compile; push
re-chain/signer.
