# Mirror cycle 456 — Windows follow-up (RLVa shared folders/gates/camera/vision)

Target: Android PR #114, merge `ed89d920`, feature commit
`ec4793eb2e0bc27dc6c1676d71b1fb5962c3d902` on `abbdd3dd`
(17 files, +1417/-74), extracted via the PAT route
(`gh.py GET pulls/114/files`, GH_LIMIT=1000000). HEAD form
verified at Android `5cec099365f33b35f11bc289a4b3b8c845ef1071`:
`RlvaEngine.kt` blob `42c635476852c29c97ab9ae26a2d2c18f3c6f18e`
is byte-identical feature→HEAD; CameraRig/ViewerSession RLVa
lines (`applyDistanceLimits`, `rlvaVisionSphere`,
`dispatchRlvaShared*`, fartouch HUD exemption) still present
at HEAD. FEATURE only mirrored.

## What PR #114 actually is

- Core `RlvaEngine` (+470): `RlvaVisionSphereState` +
  `computeOverlayAlpha` ([0,0.94] cap); new effects
  Find/Attach/DetachSharedFolder (`@findfolder`,
  `@attach[over|all|allover]`, `@detach[all]`, force
  case-insensitive, non-force = folder restriction);
  `@setsphere[:dmin/dmax]` + `setsphere_distmin/distmax/
  valuemin/valuemax/tint/mode` params (clamped; params alone
  do not activate); `normalizeOption` (trim/trim-slash/lower)
  on every key; `hasException` — tplure/sendim/recvim now
  need an explicit per-sender exception key; `canSetEnvironment`;
  shared-folder ancestor-prefix locks (attach/sharedwear,
  detach/sharedunwear); `minCameraDistanceMeters`
  (camdistmin/camzoommin, max-of) and camdistmax floor
  lowered 0.25→0; aggregated `visionSphereState` (distMin/
  distMax min, valueMin/valueMax max, tint/mode last);
  #RLV tree resolution (dot-folders excluded), `queryShared
  FolderReply` with `@getinvworn` 2-digit worn masks
  (types 5/13/6/49, link-target worn), `findSharedFolderPath`
  (`&&` keywords, BFS), `collectSharedFolderItems`.
- `ViewerSession` (+185): vision-sphere flow, attached-item
  tracking + worn snapshot (wearables + attached + COF links),
  setenv gate, shared attach/detach dispatch (folder locks,
  outfit-layer gates, attachmentPt 0 vs 0x80, body-part
  detach guard), lure + teleportHome gates, `touchObject`
  fartouch bool with HUD (points 31..38) / self-attached
  exemption and limit+1e-3.
- `CameraRig` (+44): min/max distance limits, effective
  bounds, clamp on zoom/focus/preset/custom/reset/bookmark/
  resolve, mouselook entry/exit rules; both renderers apply
  session limits per frame.
- UI: Inventory/World Map locked placeholders keeping
  emergency-clear + disable reachable, name/location masking
  ("A resident", "Location hidden (RLVa)"), lure Accept
  "Locked", phototools/EEP env lock, touch pre-checks,
  radial vision-sphere overlay under HUD, audit flags.
- `AttachmentPoints.isHud` 31..38. Tests +331/+97.

## Windows landing

No live WinUI RLVa/session/camera/inventory surface exists
yet (session + inventory live in base core behind the C ABI,
U-67), so this is contract + vectors, honestly labelled:
`winui/LinkpointWinUI/RlvaPolicy.h` (engine parser/effects/
gates, shared-folder tree + worn masks, camera clamp, vision
sphere + overlay geometry, touch/HUD/session notices, audit
flags; desktop translation: locked windows keep emergency
actions in chrome, overlay non-hit-test under HUD windows)
with `rlvaSelfTest()` vectors, registered in vcxproj +
filters and in the fixed `sweep.py`. Base untouched —
`RlvaEngine` is a base-candidate seam for U-67.

UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile in this
sandbox; host g++ sweep only.

## Catch-up

- Live wiring when WinUI session/inventory/camera surfaces
  land over the base C ABI: owner-say command feed, channel
  replies, shared attach/detach dispatch, per-frame camera
  limits, locked-window placeholders, sphere overlay.
- Base C ABI must carry RLVa state/effects (U-67) or the
  engine lands in base commonMain and the shell consumes it.
- MSVC compile on Joe's PC; push still waits on the
  Shout-fix re-chain onto pc head 9637acf8 + signer gate
  (Windows loop owns it) — landed locally only.
