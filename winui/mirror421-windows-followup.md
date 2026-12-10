# Mirror cycle 421 — Windows follow-up (wearable reconciliation delta)

Target: Android d5c1e82b (PR #78, shipped v2.0.0.129) "fix(core):
reconcile duplicate WornWearable and fix :core build from 5959400"
— ViewerSession.kt +19/-7, Models.kt blank-line removal only.
Exact patch read via the PAT route (gh.py GET commit, GH_LIMIT=
1000000). Landed locally on cycle-420 1f9bbbe, NOT pushed (push
waits on the Shout-fix re-chain onto pc remote head 9637acf8 +
signer gate; Windows loop owns it).

## Landed (all in WearableResolutionPolicy.h)

1. Session-resolver AT_LINK branch: `sessionResolveWearableType`
   now takes the worn list, resolves via full cycle-safe
   `resolveItem` on the captured snapshot (replacing the pre-d5c
   one-hop resolve), and when the resolved item is still AT_LINK
   returns `stateResolveWearableType(item)` else the first worn
   wearable whose itemId == `linkTargetId(item)` — target id only,
   the link's own id is not matched (exact d5c order).
2. `isBodyPartItem` resolved-type clause: true when effective
   type is 13 OR the state-resolved wearable type is a body part
   — so an assetType-5 item carrying a body-part flags code (or a
   link resolving to one) now counts, and the replace-mode COF
   sweep consequently always keeps it. Code-0 guard unchanged.
3. `takeOffOrDetachItem` mandatory-body-part pre-refusal:
   `TakeOffRoute::RefuseMandatoryBodyPart` checked before any
   take-off/detach, exact notice naming `resolveWearableSlot`'s
   label or "Body part"; `planTakeOffOrDetach` bundles route +
   notice + target + attempt ids. No double take-off: attempt ids
   are target first, own id only when it differs from target.
4. Unresolved-link applied record: `appliedWornWearable` records
   assetId NULL_UUID ("" here) when the resolved item is AT_LINK
   — the link target id no longer leaks as an asset id; resolved
   wearables keep their real asset id.
5. COF snapshot scan: `cofSnapshotEntries(snapshot, cofId)` —
   the replace sweep reads existing COF entries from the same
   captured inventory snapshot as the rest of the wear operation,
   never a fresh live re-read.

Where d5c changed cycle-420 behaviour, d5c wins (items 1–4 above
are those changes; cycle-420 tests updated only for the new
session-resolver signature).

## Verification

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of
`runWearableResolutionPolicySelfTest()` on Linux: 103 check calls
(81 cycle-420 + 22 d5c vectors), failures=0, exit 0;
git diff --check clean. No MSVC/WinUI compile —
UNVERIFIED-ON-WINDOWS.

## Catch-up / not claimed

- Contract-only, as cycle 420: no live outfit/appearance surface
  in the WinUI shell; bind when the desktop outfit UI lands.
  MSVC compile + live-grid wear/take-off proof still owed.
