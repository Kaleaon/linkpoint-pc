# Mirror cycle 436 — Windows follow-up

Target: Android PR #80 merge `ea44e0243807be709214bcf84a2a6652e1b7a803`
"fix(mcp): handle Android 15+ FGS timeout and tighten
McpBridgeService lifecycle" (7 files, +476/-28; diff pinned via
the PAT route, `gh.py GET`, `GH_LIMIT=1000000`). The two
test-only logout-suppression lines (SessionTest /
MobileNetworkRecoveryTest) are test harness, no shell contract,
not mirrored.

Landed locally (not pushed — push still waits on the Shout-fix
re-chain onto pc remote `9637acf8` plus the signer gate, owned
by the Windows loop):

- `winui/LinkpointWinUI/McpBridgeLifecyclePolicy.h` — pure C++
  contract, no WinRT/UI/sockets/HTTP. Windows translation of
  the Android FGS invariants (no quota/onTimeout mechanics
  copied): bridge never outlives the app and never resurrects
  itself (stopWithTask, never sticky, OS relaunch without an
  explicit user start stays stopped, enabled pref kept);
  kill switch halts agent actions while the bridge keeps
  running; disabled / not-initialized / start-failure /
  host-launch-failure paths with exact pref-clearing and
  Failed-status preservation; idempotent restart (cancel
  watchdog, stop existing server+relay before starting, never
  two listeners); one shutdown funnel for timeout expiry,
  task removal and idle expiry (cancel watchdog, stop
  relay+server, clear relay state, clear enabled pref, publish
  Stopped, remove tray/foreground notification, unconditional
  stop-self) vs startId-scoped stops; idle watchdog bounds
  15 min disconnected / 60 min connected, 60 s check interval,
  throwing connected-probe counts as disconnected, clock skew
  clamped; activity stamp (core `McpLocalServer`
  `lastActivityAtMs` +4) stamped at construction, server start
  and every JSON-RPC request entry before parsing.
- Registered in `LinkpointWinUI.vcxproj` + `.filters`.

Contract-only: the WinUI shell has no live MCP bridge/session
surface yet, so nothing here is wired into App/MainWindow.
UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox;
host g++ self-test only). Core `McpLocalServer` /
`McpOkHttpRelayClient` / policy controller are not in
linkpoint-base yet (U-67 in progress) — this header is the
shell-side contract until base exposes them via the C ABI;
delete/retire then. Desktop translation notes: the bridge is
an in-process component owned by the main window, never a
Windows service and never registered for application restart;
the watchdog timer is a DispatcherQueueTimer/threadpool timer
in the shell; tray notification removal is best-effort and
must never break teardown; status publication marshals to
the DispatcherQueue thread.

Not in this bounded chunk (catch-up): live MCP server/relay
wiring over the base C ABI, tray icon + kill-switch action,
watchdog timer wiring, session-connected probe wiring,
settings UI for scope/port/relay URL, MSVC compile, and the
push gate.
