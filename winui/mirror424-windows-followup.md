# Mirror cycle 424 — Windows follow-up (PR72 network handover / cancellable login+teleport)

Target: Android merge cd1ee0163fa9bc6feb4cdfcaac0071a13b852eda
(PR #72) "Recover mobile network handovers, persist disconnect
feedback, and make login/teleport flows cancellable", 19 files.
Exact patch read via the PAT route (gh.py GET commit,
GH_LIMIT=1000000). Landed locally on cycle-423 428e4e9, NOT pushed
(push waits on the Shout-fix re-chain onto pc remote head 9637acf8
+ signer gate; Windows loop owns it).

## Landed (new winui/LinkpointWinUI/NetworkRecoveryPolicy.h)

Pure C++, no WinRT/UI/sockets/HTTP; ClInclude in vcxproj + filters;
runNetworkRecoveryPolicySelfTest() authored, not app-wired.
Desktop translation: connectivity identity is the Windows
adapter/interface handle (NetworkInformation) instead of Android's
networkHandle; the recovery banner is a strip above the main
content in every shell; Cancel sits beside the disabled
Connecting button (mouse/keyboard, Esc may route to it); Android
testTags become WinUI AutomationIds (ids pinned in the header).

1. ConnectionState gains RECONNECTING; root routing keeps Main
   mounted while RECONNECTING, Connecting screen (with Cancel) for
   CONNECTING/LOGGING_OUT, Login for DISCONNECTED; region-title
   fallback "Reconnecting…"; voice/media service activity and
   teleport-prompt queueing extend to RECONNECTING.
2. NetworkMonitor generation: +1 on offline→online and on seamless
   handover, never on going offline. Connectivity snapshot tracker:
   first/same handle no handover, different handle while online =
   handover, stale offline from an abandoned interface ignored,
   active-interface offline marks offline, restore increments.
   Handover reaction: generation increase + online + CONNECTED/
   RECONNECTING enqueues network/TRANSPORT_REBIND ("Reconnecting to
   region after network switch"); any other observation (incl. an
   increase seen while offline) just re-baselines. Manual retry:
   clear error + process queue + rebind enqueue when CONNECTED/
   RECONNECTING ("Reconnecting to region simulator").
3. DisconnectNotice persisted to the login screen: formattedDetail
   (blank reason → "The simulator stopped responding", trailing
   dots stripped, " in <Region>." appended unless already named,
   case-insensitive), recorded only when not user-initiated, region
   = current else last-known; clears on CONNECTED / login start /
   logout / dismiss, survives DISCONNECTED (which also clears the
   active recovery error and stops the background service).
   Reconnect button: label "Reconnect to <Region>"/"Reconnect",
   enabled only when not working + name/password/ToS, start
   location "last"; strings "Session disconnected"/"Dismiss alert".
4. Cancellable login: new login cancels the previous job, clears
   notice + user-initiated flag; cancelLogin cancels the job, UI to
   Idle, and when CONNECTING/LOGGING_OUT marks user-initiated,
   cancels the connection and stops the service; cancellation
   rethrows after resetting UI. Login bounds: 20 s/step, 45 s
   overall, ≤4 indeterminate redirects (next_url, next_options or
   defaults), timeout = IOException "Login timed out after 45s",
   redirect exhaustion message pinned. Cancellable HTTP contract:
   cancel aborts in-flight immediately, late results dropped,
   http/https only.
5. Circuit rebind in place: fresh UDP socket (500 ms timeout),
   sequence/pending/toAck/seen preserved, unacked reliable packets
   retransmit immediately with original sequence numbers, mid-send
   swap retries once on the new socket, closed circuit fails.
   StartPingCheck payload pinned (u8 masked pingId, u32 LE
   oldestUnacked, unreliable).
6. rebindActiveTransport plan: only CONNECTED/RECONNECTING with a
   successfully rebound root circuit, else nothing sent/false;
   circuit code current-else-login, position default (128,128,30);
   root UseCircuitCode + AgentUpdate + StartPingCheck(++seq), each
   rebound child UseCircuitCode(childCode) + AgentUpdate + ping;
   caps restart from seed preserving environment; scene/heightmap/
   chat untouched; child failure does not fail the rebind.
7. EventQueue supervision: exit enum (CANCELLED/GONE_404/
   MAX_FAILURES), offline pause without counting failures, 404
   exits, 499/502/503/504 held-poll continue (failures reset, ack
   kept; 503 new), other non-2xx throws, 15 transient failures
   (was 5), backoff min(base·n, base·15), 100 s poll.
8. Caps supervision: preserve-environment restart semantics (fresh
   region resets env; rebind only re-requests when still fallback),
   loop gating, seed-refresh on EventQueue 404 up to 4 refreshes
   with base·count delay then the gone notice, 404 errors not
   surfaced during refresh, MAX_FAILURES → caps/
   EVENT_QUEUE_RECOVERY and fetch failure → caps/CAPS_FETCH
   retries re-validating seed currency + state, env fetch retry
   environment/ENV_FETCH with generation guard.
9. Silence watchdog: no recovery manager = old disconnect+teardown;
   with one, RECONNECTING + offline wait (≤ silence timeout) +
   bounded probe (session/CIRCUIT_TIMEOUT, max 3, 3 s probe polling
   50 ms, success = inbound packet or CONNECTED, clears active
   error; failure throws "Simulator did not respond after
   rebind"), then disconnect+teardown if still not CONNECTED.
   Inbound packet while RECONNECTING restores CONNECTED.
10. Teleport deadline/cancel: 45 s per-attempt deadline with
    still-waiting guard and exact timeout failure/notice, send
    suppression only when cancelled with no session, requireActive
    progress guard, late Start/Progress/Failed packets cannot
    reopen a cancelled session, failure/notice suppression after
    cancel.
11. cancelConnection/logout race: cancel is a no-op when
    DISCONNECTED, else cancels the logout wait + immediate
    teardown; logout teardown only when its wait is still current
    and state still LOGGING_OUT (5 s wait); teardown clears
    teleport deadline/flag, seed, circuit code.
12. Recovery banner/modal: visible offline/retrying/RECONNECTING
    in every shell, Retry only while online via manual-retry path,
    plain-language copy ("Connection Recovery", "Issue: …",
    "Tried n of 3 times", Show/Hide technical details, View Chat),
    safe-home = teleportHome when CONNECTED else Chat fallback.
13. Telemetry redaction additions: seed-capability/capability/
    cap-url/session-id/circuit-code exact keys + session/
    capability/cap_url/capurl/seedcap substrings → "[REDACTED]";
    cancelled retry task leaves the queue, isRetrying recomputes,
    cancellation rethrows.

Not mirrored: Android Compose chrome (shells/LoginScreen/Root
layouts), OkHttp/URLConnection internals, ConnectivityManager and
foreground-service mechanics — only the shared contract above, in
desktop parameters. Base-candidate: essentially the whole contract
is shared-core material for linkpoint-base commonMain when U-67
clears; base untouched this cycle.

## Verification / status

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of the
header self-test plus the cycle-418/422/423 header self-tests in
one binary (counts in the commit/STATE record); git diff --check
clean; /tmp scratch cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
compile). Contract-only: the WinUI shell has no live session/login
surface (grep: no RECONNECTING/cancelLogin surface outside this
header), so no live wiring is claimed.

Catch-up: bind NetworkInformation adapter tracking, WinHTTP
cancellation, Winsock circuit rebind, banner/modal/login-cancel UI
and the session watchdog when the live surface lands; MSVC
compile; live-grid handover proof; Windows push still gated on
Shout-fix re-chain + signer.
