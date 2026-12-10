# Mirror cycle 420 — Windows follow-up (wearable type/slot resolution)

Target: Android d9639795 "refactor(viewer): improve wearable
resolution and texture uploads" (parent 5959400e; ViewerSession.kt
+174/-46). Exact constants/logic read via the PAT route (commit
patch + ViewerSession.kt/Models.kt blobs at d9639795). The
texture-upload executor part (FilamentTextureUploads/GpuTextures)
is NOT this cycle. Landed locally only (NOT pushed — push waits on
the Shout-fix re-chain onto pc remote head 9637acf8 + signer gate;
Windows loop owns it).

## Landed

- `winui/LinkpointWinUI/WearableResolutionPolicy.h` — pure C++
  header/logic (no WinRT/UI/inventory service/network):
  1. `WearableType` codes 0–16 with exact labels (Alpha Mask,
     Universal BoM), body-part = SHAPE/SKIN/HAIR/EYES (0–3),
     BoM layer = Alpha/Tattoo/Universal; raw item wearable type
     from `flags & 0xFF` for assetType 5/13 only, unguarded.
  2. Link unwrapping: `resolveItem` / `linkTargetId` follow
     AT_LINK=24 while the target is loaded, cycle-safe; unloaded
     target still yields its id from `linkTargetId`.
     `effectiveAssetType` invType fallback for unresolved links
     (0/15→0, 1→1, 2→2, 3→3, 6/17→6, 7→7, 10→10, 19→20, 20→21,
     22→49, 25→56, 26→57, else 24); invType 18 → body part (13)
     only for a non-zero body-part flags code, else clothing (5)
     — code 0/SHAPE deliberately falls to clothing.
  3. `stateResolveWearableType` (resolved raw type; unresolved
     AT_LINK+invType18 only for flags code 1..16) and the kept
     guarded `sessionResolveWearableType` (13→body-part-or-SHAPE,
     5→clothing-or-SHIRT, else none).
  4. `resolveWearableSlot` order: live worn wearables matching
     item id or link target first, then state resolution, then
     resolved-assetType fallback (13/5 guarded as above;
     unresolved AT_LINK+invType18 raw flags code — 0 yields SHAPE
     here, exact Android behaviour; else none).
     `isWearableItem` / `isBodyPartItem` via effective type or
     worn match.
  5. Downstream decisions: COF/save link invType 18 for effective
     clothing/body-part else resolved invType; already-linked
     check; wear-folder classification (slot → wearable, else
     effective 6/49 → attachment, else ignored); replace-mode COF
     sweep order (link-folder stale → body part always kept →
     incoming target kept → slot/effective-clothing stale →
     effective object/mesh detach+stale → else kept); occupied-
     slot replacement marking (same target un-marks); applied
     worn record (target id, resolved asset id/name-or-label);
     outfit attachments at point 0x80; attach routing (effective
     5/13 wears, else rez by target id); take-off-or-detach
     routing; exact body-part/RLVa refusal notices; save-outfit
     link plan (skip AT_LINK_FOLDER, dedupe by target, worn
     second pass as invType-18 links, NULL worn id skipped).
- `runWearableResolutionPolicySelfTest()` in the same header
  (authored checks; not wired into the app).
- Header registered as `ClInclude` in `LinkpointWinUI.vcxproj` +
  `.filters`.

## Verification

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of the
self-test on Linux: failures=0, exit 0; git diff --check clean.
No MSVC/WinUI compile — UNVERIFIED-ON-WINDOWS.

## Catch-up / not claimed

- Contract-only: the WinUI shell has no live outfit/appearance
  surface (no inventory/outfit UI in winui/), so nothing is wired
  live and no AgentWearablesUpdate/AgentIsNowWearing/
  DetachAttachmentIntoInv sending is claimed. When the desktop
  outfit surface lands (mouse/keyboard, multi-window), bind COF
  linking, wear/take-off, RLVa gates, and save-outfit to this
  policy; the Kotlin bridge inventory is a separate surface and
  was not touched.
- MSVC compile of the header inside the WinUI project still owed
  (Joe's PC / CI); live wear/take-off proof needs a real grid
  session. Texture-upload executor mirror remains a later cycle.
