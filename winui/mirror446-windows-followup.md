# Mirror cycle 446 — Windows follow-up (Android 5959400e, sub-chunk B)

Target: Android commit `5959400e1f409846bf418f3b11eb1c38b9743f84`
(parent `e3118ece`), sub-chunk B app-shell only:
`McpOkHttpRelayClient` (new, +194), `McpAppTestRunner` (new, +308),
`McpSessionBridgeImpl` (+801/-4), `McpBridgeService` (+119/-20,
residual only — PR80 lifecycle was cycle 436, not re-mirrored),
`ViewerHost` (+193/-6). Sub-chunk A was cycle 445
(`McpRelayPolicy.h`, reused for scope + URL validation); UI/prefs/
models sub-chunks are not in this leg.

Landed locally as `winui/LinkpointWinUI/McpAppShellPolicy.h` (pure
C++ contract, no WinRT/sockets/WebSocket/JSON parser; shell owns
transport and parsed arguments). Registered in vcxproj + filters.
Contract-only: no live MCP server/relay/test-runner surface on
Windows yet, no wiring claimed. UNVERIFIED-ON-WINDOWS (no
MSVC/WinUI compile). Not pushed: Shout-fix re-chain onto pc head
`9637acf8` + signer gate pending (Windows loop owns it).

Covered: relay client (connection state + exact status strings,
validateRelayUrl start gate with throw-on-invalid, Bearer +
protocol handshake headers, credential-free hello frame, 4-thread
worker pool / single retry scheduler, connect 15 s / read 0 /
ping 25 s / retry-on-failure, open/message/closing/failure
decisions, reconnect backoff attempt cap 5 with exact 2/2/4/8/16 s
sequence — the 30 s ceiling is never reached — idempotent close
order); bridge service residual (`mcp_scope`/`mcp_public_url`/
`mcp_relay_url` extras with legacy LAN fallback, persist rules,
per-scope bind/advertise plan incl. REMOTE_PUBLIC public-URL
validation + allowed-host singleton and LAN-address requirement,
relay start only for INTERNET_RELAY, Running defaults, mode
labels, failure/stopServerAndRelay/onDestroy rules); ViewerHost
(scope/LAN/public/relay/port setters with restart conditions,
navigation telemetry + pending-trigger consume-by-id, teleport
history merge/fallback/clear, local-grid toggles); test runner
(PASS/FAIL/SKIP, report JSON key order, suite normalization and
case plan — unknown suite runs zero cases and passes — exception
details, token/floor/URL/cache/shader/stats/navigation/session/
networking verdicts and QA vectors); session bridge (13 new tools
+ 3 resources, navigate vocabularies and NONE-clear quirk,
manage_session gate orders incl. local-grid 15×100 ms poll,
configure_viewer_settings field order/aliases/clamps, capture
defaults + 16000-char scene cap, assert_app_state failure
collection, control_movement mapping/duration clamp/RLVa gates,
teleport-history/social/wear actions with exact errors, app-state/
render-stats/diagnostics/saved-accounts JSON key inventories).

Windows translation notes: intent extras become shell start
parameters with the same keys; saved-password wording names
Credential Manager instead of Android Keystore (secrets still
never exposed — `hasSavedPassword` only).

Catch-up: live MCP HTTP server + WSS relay client + QA runner +
session bridge over base C ABI (U-67; core is base-candidate),
WinUI navigation/control-center wiring, Credential Manager token
storage, MSVC compile, push re-chain/signer.
