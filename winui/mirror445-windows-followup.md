# Mirror cycle 445 — Windows follow-up (Android 5959400e, sub-chunk A)

Target: Android commit `5959400e1f409846bf418f3b11eb1c38b9743f84`
(parent `e3118ece`), sub-chunk A only: core `McpRelayProtocol`
(new), `McpProtocol`, `McpLocalServer` policy, `McpPolicyController`.
Sub-chunks B–E (OkHttp relay client, test runner, session bridge,
UI/prefs) not mirrored here; PR80 bridge lifecycle was cycle 436.

Landed locally as `winui/LinkpointWinUI/McpRelayPolicy.h` (pure C++
contract, no WinRT/sockets/HTTP/JSON parser; shell supplies parsed
frame fields and owns transport). Registered in vcxproj + filters.
Contract-only: no live MCP server/relay surface on Windows yet, no
wiring claimed. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).
Not pushed: Shout-fix re-chain onto pc head `9637acf8` + signer gate
pending (Windows loop owns it).

Covered: relay/public URL validation (wss/https enforcement,
loopback ws, private-LAN http, userinfo block, metadata-host +
link-local block, `/mcp` normalization, exact reason strings);
relay frame envelope/ping/pong/ack routing, correlation wrap,
-32700/-32001 errors, client-name trim/48/default, direct-frame
rules; `McpAccessScope` (4) + `McpPermissionProfile` (3),
`SERVER_VERSION 1.1.0`, APP_CONTROL/TESTING categories, 13 new
catalog tools with schemas, 3 resources, `run_full_app_qa` prompt,
schema helpers (`prop`/`objectSchema`/`emptyObjectSchema`),
imageBase64/imageMimeType content block (default image/jpeg);
local-server policy (accessScope/allowedPublicHosts/
publicEndpointUrl endpoint URL, host→origin→rate-limit→auth→route
gate order, 403/429+Retry-After/401/404 bodies, authenticated
`/health`, auth rate limit MAX 5 failures / 60 s lockout with exact
bucket-expiry semantics, `verifyRawToken`/`verifyBearerToken`
constant-time, public `processJsonRpc` dispatch contract, host/
origin allowlists incl. bracket stripPort); policy controller
`applyPermissionProfile` (session-approved cleared, confirmation
floors) + audit redaction (password/token → `***`, 48/160 caps).

Discrepancy flagged for the Android loop: audit redaction emits
`***` in `McpPolicyController` while the commit's own
`McpServerAndPolicyTest` asserts the summary contains
`password=<redacted>` — source governs in this mirror.

Catch-up: live MCP HTTP server + WSS relay client over base C ABI
(U-67; core is base-candidate), settings/control-center UI,
Credential Manager token storage, MSVC compile, push re-chain/signer.
