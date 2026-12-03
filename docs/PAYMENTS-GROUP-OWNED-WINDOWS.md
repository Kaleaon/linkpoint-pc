# Group-owned payment owner resolution — Windows bridge (mirror cycle 86, PR #18)

Target: Android PR #18, merged on Kaleaon/Linkpoint-Android main as
`15ea10ce` ("fix(payments): resolve PR #3 post-merge regressions cleanly
against latest main"). Full spec + vectors:
`~/workspace/goals/linkpoint-viewer-for-windows-continual-development/hidden_files/mirror86-windows-spec.md`
(§1 trunk diff, §7 vectors c86-1..15).

## Trunk pins

- Merge `15ea10ce` (parents `6f17fea9` + `663ab92c`), diff vs first parent
  3 files +75/−6, read in full from the GitHub API.
- `WorldActionSheet.kt` +1/−1: zero-UUID owner falls back to the scene
  object's owner when the pay target is built.
- `ViewerSession.kt` +9/−4: `missingGroups` tracking + `requestGroupNames`
  on the `ObjectProperties` and `ObjectUpdate` arms; remove-from-
  `_groupOwnedObjects` when a valid owner appears; `requestObjectPayPrice`
  doc Medium 5 → Medium 10; `knownObjectOwnerName` fixed to test the
  OBJECT id (`objectId in _groupOwnedObjects`, not `ownerId in …`) and to
  resolve through `resolveGroupNameOrNull` — `"<Group Name> (Group)"`, else
  `"Group-owned"`.
- `LindenPaymentTest.kt` +65: `groupOwnedObjectResolvesGroupOwnerNameForPaymentConfirmation`
  (nil OwnerID + GroupID set → `"Group-owned"`, then `UUIDGroupNameReply` →
  `"Creators Guild (Group)"`).
- Wire numbers (trunk `Wire.kt` @ `15ea10ce`): UUIDNameRequest Low 235,
  UUIDGroupNameRequest Low 237, UUIDGroupNameReply Low 238,
  ObjectPropertiesFamily Medium 10, RequestObjectPropertiesFamily Medium 5.

## Bridge delta (landed in `Kaleaon/linkpoint-pc` only)

- `PcObjectOwnerName` (`LindenPayment.kt`, new): pure `sanitizeOwnerId` /
  `isGroupOwned` / `resolve` / `ownerLineText` — the bridge's
  `knownObjectOwnerName`. Group-owned objects resolve to
  `"<Name> (Group)"` or `"Group-owned"`; a real owner always wins over a
  group id; blank / "—" group names count as unknown; the nil UUID never
  renders as owner text.
- `PcPaymentTarget.InWorldObject` gains `groupId: Uuid? = null`.
- `Main.kt` (AreaSearchPanel `onPayObject`): the pay target is built with
  `ownerId = hit.properties?.ownerId?.takeIf { it != Uuid.ZERO }` and
  `groupId = hit.properties?.groupId?.takeIf { it != Uuid.ZERO }` — the
  zero-drop half of the trunk's WorldActionSheet change.
- `LindenPaymentDialog`: the properties fetch stores the authoritative
  group id and renders the owner line through `ownerLineText`; the
  header + confirm card use the same resolver; `submitPcPayment` records
  the same label in the sent-payments notice.
- Vectors: `runMirrorCycle86PaymentGroupOwnedChecks()` — 15 c86 checks
  (V1–V15), mirroring the trunk test's two halves plus the resolver rules,
  the wire pins, and the run-count proof.

## Base follow-ups (recorded, NOT landed — base-seed untouched)

- **BF-86-0 (correction):** the cycle-86 brief's "base already has
  UUIDGroupNameRequest Low 237/238" is WRONG. Remote base @ `f251ca87` has
  zero `GroupName` hits in `ViewerSession.kt`, `Messages.kt`, or `Wire.kt`
  (verified by API fetch + grep this cycle); cycle-82 B82-4 recorded the
  numbers as a follow-up, not as landed surface. The base work is the
  whole surface: `Msg.UUIDGroupNameRequest = low(237)` +
  `UUIDGroupNameReply = low(238)`, the builder + reply decode,
  `ViewerSession.requestGroupNames` + `groupNames` cache +
  `resolveGroupNameOrNull`, `_groupOwnedObjects` maintenance (incl. the
  remove-on-valid-owner rule), and `knownObjectOwnerName` in its PR #18
  fixed form. Until it lands, shells resolve group names ONLY from their
  membership list (`session.groups`) and show `"Group-owned"` otherwise.
- **BF-86-1:** base `SimObject` has no `ownerId` field and base
  `ViewerSession` keeps no `objectOwners` map, so the trunk's
  `obj.ownerId` fallback half has no bridge source. A nil owner stays
  "unknown" (null), never a wrong id.
- **BF-86-2 (no action):** base already decodes `ObjectPropertiesFamily`
  Medium 10; the trunk's Medium-9 doc bug was trunk-only, fixed by PR #18.

## WinUI 3 notes

- The native dialog owner line takes the same strings (`"<Name> (Group)"`
  / `"Group-owned"`); no new control, no C-ABI change (the C-ABI already
  exposes owner + group ids; the shell computes the label).
- The zero-UUID drop belongs at the native Area Search → Pay handoff, not
  in the dialog. Spec-only until the WinUI shell exists.
- UNVERIFIED-ON-WINDOWS until Joe runs it (no MSVC/WinUI compile here).

## Verification

- Scratch kotlinc build via fixed `hidden_files/build.sh` (zero
  downloads, base snapshot `9ab9dd4`): `--selftest` 2003 PASS, 0 FAIL
  (1988 baseline at session 291's water-prims landing + 15 new c86
  checks, all green), jar md5 `ada39a38…`, build log at
  `hidden_files/session292-build.log`.
- Landed in `Kaleaon/linkpoint-pc` by Windows-loop session 292
  (2026-12-02, parent `a2cd1f6` water-prims render-decision half);
  remote head + tree verified by post-push readback — see the STATE.md
  session-292 entry.
- No live L$ leg (Joe-gated); no live-socket tests; no OpenSim login leg.
