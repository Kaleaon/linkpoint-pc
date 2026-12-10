# Mirror cycle 422 — Windows follow-up (AgentWearablesUpdate / COF sync)

Target: Android 16c129fb (PR #69, merged 2026-12-10) "Wire
AgentWearablesUpdate and Current Outfit Folder sync" —
ViewerSession.kt +110/-50, AisClient.kt +38,
InventoryRepository.kt +13, UdpInventoryDataSource.kt +30,
Models.kt +11/-1, Messages.kt +3/-2, tests +487. Exact patch
read via the PAT route (gh.py GET commit, GH_LIMIT=1000000).
Landed locally on cycle-421 62ec307, NOT pushed (push waits on
the Shout-fix re-chain onto pc remote head 9637acf8 + signer
gate; Windows loop owns it).

PR #59 overlap: same title, merged earlier 2026-12-10 (head
ed023207, base e66ea600, 10 files +1346/-100). PR #69 (head
e9a431ae, base d5c1e82b) landed after it on the post-PR78 tree,
so 16c129fb is the current Android-main state and this cycle
mirrors its delta; PR #59's earlier bulk is the pre-existing
wearable/COF machinery already covered by cycles 420/421's
contract. No separate PR #59 mirror remains owed beyond that.

## Landed (new winui/LinkpointWinUI/AgentWearablesCofSyncPolicy.h)

Pure C++, includes WearableResolutionPolicy.h for types, no
WinRT/UI/sockets/HTTP; ClInclude in vcxproj + filters;
runAgentWearablesCofSyncPolicySelfTest() authored, not app-wired.

1. Wire decode guards: missing AgentWearablesUpdate count byte
   decodes as 0; entries are 33 bytes (itemId+assetId+type) and
   decoding stops before a truncated tail entry.
2. wearableSerial resets to 1 on login reset and on disconnect.
3. resolveLinkedItem synthesis for unloaded AT_LINK targets:
   id=target, assetType inferred from invType (18 -> 13 when
   flags code is a body part, code 0 SHAPE included — unlike
   effectiveAssetType's non-zero guard — else 5; 6 -> 6; else
   stays 24), assetId from the worn record when known.
4. createLink routing: repository AIS-first (POST
   category/{folderId}, {"links":[{linked_id,type,inv_type,
   name,desc}]}, defaults 24/18, no 254-char truncation),
   UDP LinkInventoryItem fallback only on capability-unavailable
   or HTTP 405/501, other AIS errors propagate; UDP returns
   targetId and logs the exact operation string; session
   unparseable/missing return -> random UUID.
5. COF mutex discipline: whole sync operation locked with a
   locked inner removal helper, empty removal is a pre-lock
   no-op, take-off stale set computed inside the lock.
6. detachInventoryItem routing: worn wearable (direct or via
   COF link) routes to takeOffWearable before the RLVa detach
   gate; otherwise detach COF-link target and remove stale
   links (id==item, id==target, AT_LINK->target).
   removeWearable = takeOffWearable alias.
7. Save-outfit completion links for worn wearables not already
   linked (skip NULL itemId, dedupe by target, AT_LINK/18,
   name or slot label).
8. Mandatory body parts pinned to SHAPE/SKIN/HAIR/EYES exactly;
   rlvaName lowercase slot name.

Not mirrored: ThemedToolChrome disabled-chip colour (Android UI
chrome). Base-candidate: the whole contract is shared-core
material for linkpoint-base commonMain when U-67 clears; base
untouched this cycle.

## Verification / status

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of the
self-test (50 checks, failures=0) plus the 420/421 header
self-test in the same binary; git diff --check clean.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Contract-only:
the WinUI shell has no live outfit/appearance surface, no live
wiring claimed.

Catch-up: bind desktop outfit UI/COF/wear/take-off/detach/
save-outfit + AIS/UDP link transport when the surface lands;
MSVC compile; live-grid COF proof.
