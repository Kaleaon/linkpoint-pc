# Group notices in the bridge (U-14, C2)

JOE DIRECTIVE item 2 gap closure C2 (Session 283, Dec 2, 2026). Closes audit
gap G-G1: the bridge had zero calls to `requestGroupNotices` /
`requestGroupNotice` — a resident could not read a group's notices on PC.
The base already carried the whole core surface; this is bridge UI only.

## What the bridge does now

The Groups tab gains a Notices panel under the group chat (vertical split,
chat on top, notices below):

- **List** — notice summaries for the selected group, newest first. The
  list is the last `GroupNoticesListReply` for the group, merged with any
  full notice already in the store (a pushed dialog-32 notice, or one
  fetched by id) that the list reply did not carry — see
  `mergedNoticeSummaries` in `GroupNotices.kt`. One line per notice:
  `subject — sender · date`, plus `[attachment]` when it carries one.
- **Detail** — selecting a notice shows From / Date / Subject / body /
  attachment name. A summary whose full text has not arrived yet shows
  "Fetching the full notice…" and fires one `requestGroupNotice(id)`;
  the detail re-renders when dialog 37 lands in `groupStore.notices`.
- **Refresh notices** — re-asks the grid for the selected group's list.
  The list is also asked once automatically, the first time a group is
  selected in a session.
- **New notice…** — compose dialog (subject + body) sending through
  `session.sendGroupNotice`; the list is re-asked afterwards so the new
  notice shows up once the grid has stored it. Text only — no attachment
  picker yet (follow-up below).
- **Accept / Decline attachment** — enabled only when the selected full
  notice carries an attachment; answers through
  `session.respondToGroupNoticeAttachment` (dialog 33 accept with the
  destination folder id, 34 decline). An Omnifilter rule may already
  have auto-answered the attachment in the base (U-65, D65.6); the
  buttons are the manual path.
- **Group notices on** — checkbox in the panel header, synced from the
  membership feed (`GroupInfo.acceptNotices`), sending through
  `session.setGroupAcceptNotices`. Disabled until the feed has carried
  `listInProfile` — the shell must not invent that value, since it is
  sent back with the toggle.

## Base calls used (all already existed — no base work)

`requestGroupNotices` (GroupNoticesListRequest Low 58),
`requestGroupNotice` (GroupNoticeRequest Low 60, answered by dialog 37),
`sendGroupNotice` (IM dialog 32, `subject|body`, LLSD attachment bucket),
`respondToGroupNoticeAttachment` (dialogs 33/34),
`setGroupAcceptNotices`, and the flows `groupStore.noticeLists` /
`groupStore.notices`. The WinUI 3 shell reads the same data through
`lp_group_notices_json` (groups-screen-spec §7.3); the C-ABI events are
`LP_EVENT_GROUP_NOTICES` / `LP_EVENT_GROUP_NOTICE`.

## Honest limits

- Compose sends text only. Attaching an inventory item needs an item
  picker over the inventory — follow-up, not this chunk.
- No unread counts (groups-screen-spec G5 — the base has no per-group
  unread count; the list shows no badge).
- No live leg yet: reading/sending notices against a real grid
  (including the local OpenSim test grid, whose group-notices support is
  unverified) is Joe-gated. The merge/render rules are covered offline
  by the `runGroupNoticesChecks` selftest checks (12 checks).
- The notices toggle is disabled for a group until the membership feed
  has carried its `listInProfile` value.
