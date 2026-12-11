# Mirror cycle 444 — Windows follow-up (Android PR68 residual)

Target: Android PR68 merge `dfa9fe26c89cfcc237f3cf00268e6c686547a6d5`
(parents `0cb89702` + `59773f46`, 6 files +710/-58): Material3
ListItem negative-width crash fix (#46) — SafeListItem plus the
first Chat/People/More/Info narrow-row migrations and the original
layout test. Diff pinned exact via the PAT route.

Residual only: cycle 428C (`SafeListRowPolicy.h`, `c82cb62`) already
mirrored the clamped slot budgets (16/10/12/56), measure order, and
raw-row source-scan ban from the later e258 sweep. Those are NOT
re-mirrored here; this cycle adds only PR68's original surface
behaviour and the original layout-test cases 428's vectors lack.

Landed locally only (NOT pushed — Shout-fix re-chain onto pc remote
head `9637acf8` + signer gate pending, Windows loop owns it):
`winui/LinkpointWinUI/NarrowRowSurfacePolicy.h`, registered in
`LinkpointWinUI.vcxproj` + `.filters`, reusing
`safe_list_row::measureSafeListRow` for all arithmetic. Pure C++
contract; the WinUI shell has no list surfaces yet, so no wiring is
claimed. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

## What the contract pins

- **Placement rule**: a row of multiple action controls never lives
  in the trailing slot (the #46 crash shape); it goes in a
  full-width horizontally scrollable bottom strip so
  headline/supporting always get the full row width. A single
  trailing control or small badge row may stay trailing. An empty
  trailing slot is omitted, never measured empty (group badge row:
  absent when noticeCount==0 and not active; previously an empty
  Row charged spacing).
- **Chat**: IM headline (name / "name · Blocked", semibold) and
  supporting last-message both 1-line ellipsis; trailing action
  only for a known non-self other. Group row: leading icon,
  headline blank→em dash semibold 1-line ellipsis, preview 1-line
  ellipsis, notice chip "N notice(s)" + "Live" chip (spacing 6,
  chip radius 6, padding 6x2) only when present.
- **People**: Friends headline (null→em dash) + status both 1-line
  ellipsis, presence-dot leading, action strip bottom (padding
  start 32, end 12). Radar headline bold-iff-selected 1-line
  ellipsis, detail 2-line ellipsis, selected container secondary
  at 0.45 alpha else transparent, action strip bottom (padding
  8 horizontal, 2 vertical).
- **More**: Contacts headline 1-line ellipsis, supporting
  note + link labels joined " · " with "No note or links"
  fallback, 2-line ellipsis, trailing kept. Blocked headline +
  detail 1-line ellipsis, trailing Unblock kept.
- **Info Objects**: actions trailing→bottom strip (padding
  16/16/8, spacing 6→8), buttons keep 48x48 minimum, Touch/Sit
  labels custom-if-non-blank else fallback, 1-line ellipsis.
- **Preserved automation ids** (Android testTags →
  AutomationProperties.AutomationId): friend_offer_tp_ /
  friend_request_tp_ / friend_remove_ / friend_block_, radar_row_ /
  radar_row_tp_ / radar_block_, group_chat_item_,
  contact_open_profile_, blocked_unblock_, objects_row_ /
  objects_touch_ / objects_stand_ / objects_sit_.
- **Original PR68 layout-test vectors** not in 428: #46 font-scale
  sweep (360 wide, 12 leading, trailing 368×fontScale, scales
  1/1.5/2/2.5 → content budget 0, height ≥56); extreme narrow
  widths {0,8,16,32,48,120,200,240,320,411} × densities
  {1, 2.625, 3} (slots scale, width does not; budgets/placements
  non-negative); unbounded exact 300x68; tight-height exact
  360x40; normal-width content budget 240, placements 16/52/304.
  Plus strip-never-starves-content (449-wide Friends strip at 360
  leaves content budget 304 and scrolls; the pre-PR68 trailing
  shape starves it to 0) and empty-badge-row spacing.

Windows translation: TextBlocks with
TextTrimming=CharacterEllipsis + MaxLines per surface; bottom
strip is a horizontal ScrollViewer reachable by mouse wheel and
keyboard focus; resizable windows make narrow widths normal, so
every plan is width-parameterised.

## Catch-up (live wiring, not claimed here)

- WinUI Chat/People/More/Info list surfaces on the SafeListRow
  wrapper executing this table (badges, strips, automation ids).
- MSVC compile; push re-chain onto `9637acf8` + signer gate.
