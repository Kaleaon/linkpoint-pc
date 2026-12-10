# Mirror cycle 423 — Windows follow-up (PR59 foundation)

Target: Android merge 46ea14d6 (PR #59, merged 2026-12-10)
"Wire AgentWearablesUpdate and Current Outfit Folder sync",
+1346/-100, 10 files. Exact patch read via the PAT route
(gh.py GET commit, GH_LIMIT=1000000). Landed locally on
cycle-422 4becda7, NOT pushed (push waits on the Shout-fix
re-chain onto pc remote head 9637acf8 + signer gate; Windows
loop owns it).

## Audit (why 420/421/422 did not close PR59)

Cycles 420/421 (WearableResolutionPolicy.h) pin slot resolution,
COF replace/save-outfit rules and take-off planning; cycle 422
(AgentWearablesCofSyncPolicy.h, PR69 delta) pins decode
truncation guards, serial reset, createLink routing, COF mutex
discipline and detach routing. None of them pinned the PR59
foundation: the wire encode/decode model, inbound worn-map
application, transmit/request planning, syncCofAddItems
planning, or the RLVa per-layer outfit gates. This cycle lands
that foundation; nothing from 420-422 is redefined.

## Landed (new winui/LinkpointWinUI/AgentWearablesFoundationPolicy.h)

Pure C++, includes WearableResolutionPolicy.h for types, no
WinRT/UI/sockets/HTTP; ClInclude in vcxproj + filters;
runAgentWearablesFoundationPolicySelfTest() authored, not
app-wired.

1. Wire model: Msg Low 381 request / 382 update / 383
   AgentIsNowWearing; outbound encode take(255), entry
   itemId+assetId+typeCode&0xFF; inbound decode drops entries
   with unknown wearable type codes, keeps wire order.
2. Inbound application: applies only for self or NULL_UUID
   agent; serial advances to max(cur, serialNum+1); NULL
   itemIds skipped; name fallback entry -> loaded inventory
   item (even blank) -> previous same slot+item -> slot label;
   worn map replaced wholesale, duplicate slot last-wins at
   first position.
3. Transmit plan: no circuit = nothing sent, serial not
   consumed; else sort by wearable code, serial post-increment,
   AgentWearablesUpdate then AgentIsNowWearing (itemId, code)
   pairs. Request-once-on-connect gate (flag set before send —
   null circuit still consumes it). syncAppearanceToGrid
   parameter choice (existing non-empty wins, else defaults;
   no-op unless connected with circuit).
4. syncCofAddItems planning: replaced-id stale sweep first;
   already-linked checked against the pre-loop COF snapshot
   (duplicate targets in one call double-link — pinned quirk);
   AT_LINK with invType 18 for clothing/body-part targets else
   target invType; optimistic entry fields; AT_LINK_FOLDER
   base-outfit link (invType 8, empty desc, flags 0) replacing
   old folder links. removeCofLinkItems local filter (empty =
   no-op).
5. RLVa per-layer gates: canAddOutfit/canRemoveOutfit with
   optional layer argument, canModifyOutfit = both unqualified;
   wear-slot gate (add + incumbent removal), take-off gate
   order mandatory -> RLVa -> presence, outfit-folder gate
   (replace = modify, additive = add), attach routing
   (clothing/body part -> wearItem before RLVa check; else
   unqualified add gate), wearItem object/mesh route-back,
   takeOffWearableItem COF-link-only fallback; exact refusal
   notices.
6. Worn display entries for the desktop outfit panel: live
   worn map sorted by code (label, name-or-label, BoM flag),
   else inventory 5/13 fallback with raw-type or
   "Body Part"/"Clothing" label.

Not mirrored: Android Compose chrome in PR59 (InfoScreens,
OutfitsAppearanceScreen, ThemedToolChrome) — only shared logic
above. Superseded PR59 forms deliberately not reintroduced:
createInventoryLink AIS fall-through/254-char truncation/
random-UUID return and serial persisting across reset (both
replaced by PR69, cycle 422). Base-candidate: the whole
contract is shared-core material for linkpoint-base commonMain
when U-67 clears; base untouched this cycle.

## Verification / status

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run:
foundation self-test 68 checks failures=0, plus cycle-422 and
420/421 header self-tests in the same binary, all failures=0,
exit 0; git diff --check clean; /tmp scratch cleaned.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Contract-only:
the WinUI shell has no live outfit/appearance surface, no live
wiring claimed.

Catch-up: bind desktop outfit UI/COF/wear/take-off + wire
transport when the surface lands; MSVC compile; live-grid COF
proof; Windows push still gated on Shout-fix re-chain + signer.
