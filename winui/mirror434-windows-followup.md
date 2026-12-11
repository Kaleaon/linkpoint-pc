# Mirror cycle 434 — Windows follow-up

Target: Android PR76 merge `f8a07de4749c724f1da9a63821a3c71abd7771d4`
"Implement persistent notification center drawer, LoadURL, and script
debit caution modal" (15 files, +2645/-58; diff pinned via the PAT
route, `gh.py GET`, `GH_LIMIT=1000000`).

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned by
the Windows loop):

- `winui/LinkpointWinUI/NotificationCenterPolicy.h` — pure C++
  contract, no WinRT/UI/sockets/HTTP/JSON: AlertMessage (Low 134),
  AgentAlertMessage (135) and LoadURL (194) wire ids/field layouts;
  ImDialog MESSAGE_BOX 1 / GOTO_URL 28 / FROM_TASK_AS_ALERT 31 and
  the EventQueue equivalents; record category/kind/status model,
  newest-first feed capped at 200 with de-dupe by id, unread/badge
  (99+) and All/Actionable/Links/Alerts filtering; mark-read /
  mark-all / dismiss / web-link-opened / clear-read (keeps only
  UNREAD) / resolve-by-reference mutations; per-agent persistence
  key, restore expiry of session-bound actives ("Expired (previous
  session)") and logout expiry ("Expired (logged out)"); LoadURL
  validation (http/https + non-blank host only, rejected links still
  recorded, mute suppression) and GOTO_URL payload parsing; the 19
  script-permission bits/labels, caution mask (DEBIT 0x0002 |
  PRIVILEGED_DEBIT 0x80000), debit/elevated titles, bodies and the
  nearby-chat audit line; Do Not Disturb surface rules (caution modal
  always wins, banners/cards suppressed, everything still queues).
- Registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: the WinUI shell has no live notification/session
surface yet, so nothing here is wired into App/MainWindow.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox;
host g++ self-test only). Core `NotificationModels` is not in
linkpoint-base yet (U-67 in progress) — this header is the shell-side
contract until base exposes it via the C ABI; delete/retire then.

Not in this bounded chunk (catch-up): the drawer/flyout UI itself
(desktop translation: taskbar/tray badge, keyboard-first list,
multi-window), the LoadURL host-confirmation modal + default-browser
open, the script debit caution modal wiring, per-agent JSON store
(Windows app-data), typing-peer indicator, live session wiring when
the base/session layer lands, MSVC compile, and the push gate.
