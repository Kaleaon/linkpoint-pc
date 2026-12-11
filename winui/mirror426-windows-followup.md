# Mirror cycle 426 — Windows follow-up (sub-chunk A: background session)

Target: Android `e2584fd5bd8072965afb53e2838e0ac2734b96fa`
"fix(viewer): issue sweep crash fixes + Lumiya-style background
session, auto-relogin, message notifications", sub-chunk A only
(background session / notifications / auto-relogin), extracted via
the PAT route (gh.py, uppercase GET, GH_LIMIT=1000000).

## What landed locally (not pushed)

- `winui/LinkpointWinUI/BackgroundSessionPolicy.h` — header-only
  C++ contract in Windows parameters. The WinUI shell has no live
  session/chat surface yet (MainWindow is the catalogue proof), so
  no live wiring is claimed; this pins the contract that surface
  must implement.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

## Contract pinned (exact Android values)

1. Prefs/defaults: `auto_reconnect=true`, `notify_im_group=true`,
   `notify_local_chat=false`, `keep_wifi_on=true`. Settings toggles
   for auto-reconnect / IM-group / local-chat with Android's exact
   titles, summaries, and AutomationIds (testTag translation);
   keep-connection also gets a toggle on Windows (pref-only on
   Android) because tray behaviour must be discoverable.
2. Background notifications only while backgrounded with the session
   alive: IM + object-IM follow notify-im-group, local follows
   notify-local-chat, system/outgoing never notify; group chat
   follows notify-im-group. First chat emission is history (baseline
   only), group counts baseline on first sight, and freshness
   advances while foreground so nothing replays. Toast shape: title
   fallback "Linkpoint", body 240 / expanded 1000 chars, group title
   "<group> · <sender>" ("Group" fallback), channel
   messages/Messages, id 2000+(hash&0x3FF), missing-session hash 100.
3. Auto-relogin is the final fallback behind PR72 handover
   (cycle 424): only a DISCONNECTED drop after CONNECTED schedules
   it — never after explicit logout/alt-switch. ≤10 attempts, 3 s
   delay before each, login at start location "last", remember,
   ToS accepted, empty MFA token, save-password per opt-in pref,
   45 s resolve wait at 500 ms polls; stops on success, MFA demand,
   logout/alt-switch/pref-off; gives up after 10.
4. Retained secret is memory-only (saved-password store is only a
   fallback source), wiped and cleared with userWantsConnected and
   any pending relogin on logout and on alt-switch.

## Windows translation (not an Android copy)

No foreground service / START_STICKY / WiFi lock / dataSync timeout.
Keep-connection = close-to-tray keeps the session (explicit Quit /
Logout ends it; keep off = close ends it); tray icon carries the
status parts ("Connected" / "Reconnecting…" / "Voice active" /
now-playing); notifications are Windows toasts whose activation
restores the window and dismisses the toast; OS session-end stops
cleanly with no sticky-restart claim.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of the
header self-test (counts in commit/STATE record); `git diff --check`
clean; scratch cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
compile).

Catch-up: wire tray presence + toast notifications + auto-relogin
when the WinUI session/chat surface exists, MSVC compile; Windows
push still gated on Shout-fix re-chain onto `9637acf8` + signer
gate.
