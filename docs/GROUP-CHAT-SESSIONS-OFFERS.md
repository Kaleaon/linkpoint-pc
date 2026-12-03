# Group chat sessions + interactive pending offer cards (mirror cycle 82, PR #5)

Landed 2026-12-02 (Windows loop session 286) from Android PR #5
`feat: group chat sessions, group notices, and interactive pending offer
cards` (merge `0637ec86`, merged 2026-12-02T20:37:27Z, +2467/−108).
The mirror cycle-82 Windows leg was SPEC-ONLY (loop session 284 held the
pc-seed lock); this landing implements its §5 checklist from the surviving
spec §0–§1.4 + the MIRROR-STATE cycle-82 Windows-leg record + the Android
trunk source. NOTE: `mirror82-windows-spec.md` in the Windows goal's
`hidden_files/` is TRUNCATED — it ends mid-sentence at §1.4
("looksLikeEventNotice(subject, body): event/part"); the §2–§7 content the
MIRROR-STATE record cites (session-283 delta, base surface, vectors
V1–V20, landing checklist §5, WinUI notes §6) is not in the file. The
landing is grounded in the surviving sections + the MIRROR-STATE record +
trunk code read live; the mirror coordinator should re-issue or repair
the spec file.

## What landed (bridge / Swing shell)

- `GroupChatSessions.kt` (NEW, pure): the conversation list —
  `mergeGroupConversations` (membership groups first, then groups known
  only from an open session, a pushed notice, or a chat invitation),
  `groupConversationPreview` (last line / session-active / tap-to-join),
  `groupSessionStatusText`, `liveNoticesForGroup`, `groupInviteLine`.
  The Groups tab's list renderer now shows `[Live] Name (N notices) —
  preview` instead of the old `name — group notices on/off` line; the
  on/off state lives on the Notices panel toggle, where it is set.
- `OfferCards.kt` (NEW, pure): `assetTypeLabelFor` (trunk table verbatim),
  `offerCardTitle`, `offerAcceptLabel` ("Pay L$X & Join" / "Join Group" /
  "Accept"), `offerFeeBadgeText`, `offerGroupName` (membership → invite
  text regexes → "—"), `extractGroupNameFromInvitationText` (trunk
  regexes verbatim), `offerBlockableSenderId`, `offerBlockMuteType`,
  `offerCounterText` ("1 of N"), `offerInventoryBody`, `offerDetailText`.
  The Offers tab gains a Block button (decline + `addMute`) and a counter;
  the Accept button's label follows the selected offer.
- `GroupNotices.kt` additions: `looksLikeEventNotice` (trunk regexes
  verbatim), `buildNoticeIcs` (trunk `fromGroupNotice` ported to
  kotlinx-datetime — ISO/US dates, TIME_AMPM, SLT zone, next-hour
  default, 60-minute duration, 15-minute reminder — built on the base's
  `Ics.build`/`IcsEvent`/`Ics.fileName`), `noticeDetailText` with the
  bridge-local answered state. The Notices panel gains an "Export .ics"
  button, enabled only for event-like notices, and the attachment
  Accept/Decline buttons disable once answered this session.
- `Social.kt`: `dedupedGroupChatEntries` — the self-echo dedup at render
  time (an incoming own line matching an outgoing line within 10 s is
  dropped; base follow-up B11).
- `Main.kt`: conversation rows rebuilt on every chat/groups/notices/
  invites flow tick; the Groups tab gains a chat-invitation strip
  (first pending invite + Accept via the ChatSessionRequest cap +
  Dismiss, local only); the group transcript uses the deduped entries.
- SelfTest: `runGroupChatSessionChecks` (13 checks c82g-1..13) +
  `runOfferCardsChecks` (16 checks c82o-1..16), 1852 → 1881 PASS.

## What the bridge already had (session 283 + base surface)

Session 283 landed the archived-notices half (list/detail UI over the
base's `requestGroupNotices` / `requestGroupNotice` / `sendGroupNotice` /
`respondToGroupNoticeAttachment` / `setGroupAcceptNotices`, 12 checks).
The base already carries the whole group-chat verb set
(`openGroupChat` / `sendGroupChat` / `leaveGroupChat`,
`acceptGroupChatInvite`, `acceptOffer` / `declineOffer` for all seven
`PendingOffer` kinds, `destinationFolderId`, the bucket parsers in
`im/Offers.kt`, `GroupStore` with chats/invites/notices/noticeLists) —
this landing wires the shell against it, it does not re-do it.

## Honest limits (what is NOT here)

- No live group-chat leg: no live session + no group on the test grid has
  exercised any of this against OpenSim — Joe-gated, same as session 283.
  OpenSim group-notices/chat-session support is unverified.
- No `startGroupSession` cap-first start and no 16-session LRU eviction:
  the base has neither (follow-up B2). Opening sends the UDP dialog-15
  start directly; "Live" means "we opened it this session".
- No group-name requests: the base has no UUIDGroupNameRequest/Reply
  (Low 237/238) or AgentDataUpdateRequest (Low 386) — follow-up B1.
  Invite names resolve from the membership list or the invite text.
- No decline-to-Trash move: the base's `declineOffer` for an inventory
  offer refuses without moving anything (follow-up B3). The card text
  does not claim the trunk's Trash line.
- No attachment state in the base's `GroupNotice` (follow-up B5): the
  answered set is bridge-local, this session only, and the .ics builder
  is the bridge-local half of `fromGroupNotice` (the base's `Ics` is the
  shared half).
- No self-echo dedup in the base (follow-up B11): the dedup runs at
  render time in the bridge only.
- No Block button on group invitations (the sender is the group itself),
  no unread/typing badges, no notice compose with attachment, no
  accept-notices toggle in the session view.
- The trunk's dialog-41 (TYPING_START) bug — typing-start mapped to
  creating a `PendingOffer.Friend`, so any resident starting to type
  spawns a spurious friendship card — is deliberately NOT reproduced:
  the bridge has no typing-event input surface. (Android V23.)
- Lure decline follows the BASE (IM dialog 24, DENY_TELEPORT); the trunk
  sends nothing. Adjudication owed — no side picked here.
- No MSVC/WinUI compile — UNVERIFIED-ON-WINDOWS until Joe runs it.

## Base follow-ups (not bridge work, recorded for the base sessions)

B1 group-name requests 237/238/386/389; B2 lazy cap-first
`startGroupSession` + 16-session LRU; B3 decline-to-Trash move with the
protected-system-folder guard; B4 invite-accept group-list add +
balance refresh on fee; B5 `Ics.fromGroupNotice` in commonMain +
`attachmentState` in `GroupNotice`; B6 lure-decline adjudication (base
dialog 24 vs trunk nothing); B7 invite-answer from-name (base literal
"name"/"message" quirk vs trunk login full name); B8 shared
`assetTypeLabelFor`; B9 `sendGroupNotice` bucket inconsistency
(LLSD-XML vs the binary [flag, type, group, name] layout both parsers
expect); B10 destination-folder rule (trunk mesh 49 → Objects; base
falls back to root); B11 self-echo dedup in the base's dialog-17 arm.

## WinUI 3 shell notes (spec-only)

The native shell mirrors this landing with: a Groups conversation list
(name + Live badge + notice-count chip + last-message preview), a
session view with a notices toggle + live-notice strip, notice cards
with one-tap attachment Save/Decline and .ics export, and pending-offer
cards with fee badge, "Pay L$X & Join"/"Join Group" accept labels,
asset-type labels, Block, and the "1 of N" counter. The C-ABI surface
for this piece is `LP_EVENT_GROUP_CHAT` (19) + the groups/notices
getters already in `c-abi-header-draft.h`; no new C-ABI names were
needed — the WinUI positions stay spec-only until the native shell
exists.
