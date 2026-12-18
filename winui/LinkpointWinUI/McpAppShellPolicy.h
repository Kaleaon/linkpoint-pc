// McpAppShellPolicy.h -- Windows mirror cycle 446, sub-chunk B
// APP-SHELL ONLY of Android commit
// 5959400e1f409846bf418f3b11eb1c38b9743f84 "feat(mcp): add MCP
// relay client, test runner, and session bridge enhancements"
// (parent e3118eced080e630a28cb6dcabab593f97370035). Pinned via
// PAT route (gh.py GET, GH_LIMIT=2000000). In scope:
// McpOkHttpRelayClient.kt (new, +194), McpAppTestRunner.kt (new,
// +308), McpSessionBridgeImpl.kt (+801/-4), McpBridgeService.kt
// (+119/-20, residual only -- PR80 lifecycle was cycle 436 and is
// not re-mirrored), ViewerHost.kt (+193/-6). Sub-chunk A (core
// relay protocol / local server / policy) was cycle 445
// (McpRelayPolicy.h, reused here for scope + URL validation);
// UI/prefs/models sub-chunks are not in this leg. Pure C++
// contract: no WinRT/UI/sockets/WebSocket/JSON parser -- the shell
// owns WinHTTP/WebSocket transport, DispatcherQueue marshaling and
// parsed argument fields; decisions, constants and exact strings
// live here. Contract-only: no live MCP surface on Windows yet.
// UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile in this sandbox).
//
// Windows translation, not a copy: Android foreground-service
// intents/extras become shell start parameters with the same keys;
// "Keystore" saved-password wording becomes Credential Manager;
// tabs/overlays are the WinUI navigation surface names carried
// over as the shared MCP vocabulary. Thresholds, gate order,
// defaults and error strings are otherwise exact, including the
// quirks noted inline (backoff never reaches its 30 s ceiling,
// unknown QA suite passes with zero cases, hover height applies
// before movement-action validation).

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <utility>
#include <vector>

#include "AsciiStringUtils.h"
#include "McpRelayPolicy.h"

namespace linkpoint::mcp_app_shell {

using mcp_relay::AccessScope;

inline std::string upperAscii(std::string s) {
    for (char& c : s)
        if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 'a' + 'A');
    return s;
}
inline std::string jsonEscape(const std::string& s) {
    std::string out;
    for (char c : s) {
        switch (c) {
        case '"':
            out += "\\\"";
            break;
        case '\\':
            out += "\\\\";
            break;
        case '\n':
            out += "\\n";
            break;
        case '\r':
            out += "\\r";
            break;
        case '\t':
            out += "\\t";
            break;
        default:
            out += c;
            break;
        }
    }
    return out;
}
inline std::string jsonString(const std::string& s) {
    return "\"" + jsonEscape(s) + "\"";
}
inline std::string joinComma(const std::vector<std::string>& parts) {
    std::string out;
    for (std::size_t i = 0; i < parts.size(); ++i) {
        if (i != 0) out += ", ";
        out += parts[i];
    }
    return out;
}

// ---- McpOkHttpRelayClient (+194) ----
// Outbound authenticated wss:// client: validateRelayUrl gate
// (cycle 445), Bearer handshake (token never logged), frames
// dispatched off the socket callback onto a bounded pool so
// approval waits never stall keepalive pings.
inline constexpr int kRelayWorkerThreads = 4;
inline constexpr const char* kRelayWorkerThreadName =
    "linkpoint-mcp-relay-worker";
inline constexpr const char* kRelayRetryThreadName =
    "linkpoint-mcp-relay-retry";
inline constexpr bool kRelayThreadsDaemon = true;
inline constexpr int kRelayConnectTimeoutSec = 15;
inline constexpr int kRelayReadTimeoutMs = 0; // no read timeout
inline constexpr int kRelayPingIntervalSec = 25;
inline constexpr bool kRelayRetryOnConnectionFailure = true;
inline constexpr int kRelayCloseCodeNormal = 1000;
inline constexpr const char* kRelayAuthorizationHeader = "Authorization";
inline constexpr const char* kRelayProtocolHeader =
    "X-Linkpoint-Mcp-Protocol";
inline constexpr const char* kRelayDefaultClientName =
    "Internet WSS Relay";
inline constexpr bool kRelayAllowUnenvelopedOnAuthenticatedSocket = true;

struct RelayConnectionState {
    bool active = false;
    bool connected = false;
    std::string relayUrl;
    std::string statusText = "Off";
};

struct RelayStartDecision {
    bool dial = false;
    bool throwInvalid = false;  // IllegalArgumentException(reason)
    std::string validatedUrl;   // normalized, when dial
    RelayConnectionState state; // published on invalid; dial()
                                // publishes Connecting separately
};
inline RelayStartDecision decideRelayStart(const std::string& rawUrl) {
    const mcp_relay::UrlValidation v =
        mcp_relay::validateRelayUrl(rawUrl);
    RelayStartDecision d;
    if (!v.valid) {
        d.throwInvalid = true;
        d.state = RelayConnectionState{false, false, rawUrl, v.reason};
        return d;
    }
    d.dial = true;
    d.validatedUrl = v.normalizedUrl;
    return d;
}
inline RelayConnectionState relayConnectingState(
    const std::string& validatedUrl) {
    return RelayConnectionState{true, false, validatedUrl,
                                "Connecting to internet relay…"};
}
inline RelayConnectionState relayConnectedState(
    const std::string& validatedUrl) {
    return RelayConnectionState{true, true, validatedUrl,
                                "Connected via encrypted WSS relay"};
}
inline RelayConnectionState relayDisconnectedState(
    const std::string& validatedUrl) {
    return RelayConnectionState{false, false, validatedUrl,
                                "Disconnected"};
}
inline RelayConnectionState relayOffForScopeState(AccessScope scope) {
    RelayConnectionState s;
    s.statusText =
        std::string("Off (") + mcp_relay::accessScopeLabel(scope) + ")";
    return s;
}
// Handshake header values; the token is a value for the transport
// only and must never reach a log/status string.
inline std::string relayBearerHeaderValue(const std::string& token) {
    return "Bearer " + token;
}
// Hello frame after onOpen: no credentials (auth was verified at
// upgrade / per-envelope). protocolVersion is the catalog value
// supplied by the shell (McpCatalog.PROTOCOL_VERSION on Android).
inline std::string relayHelloFrame(const std::string& protocolVersion) {
    return "{\"type\":\"linkpoint_ready\",\"protocolVersion\":" +
           jsonString(protocolVersion) + "}";
}

struct RelayOpenDecision {
    bool closeSocket = false; // closed already: close(1000, ...)
    const char* closeReason = "";
    bool resetReconnectAttempt = false;
    bool sendHello = false;
    bool publishConnected = false;
};
inline RelayOpenDecision decideRelayOpen(bool closed) {
    RelayOpenDecision d;
    if (closed) {
        d.closeSocket = true;
        d.closeReason = "Service stopped";
        return d;
    }
    d.resetReconnectAttempt = true;
    d.sendHello = true;
    d.publishConnected = true;
    return d;
}
// onMessage: dropped when closed, else handled on the worker pool;
// ReplyText and Rejected-with-error-text are sent back, NoReply
// sends nothing (frame routing itself is cycle 445).
enum class RelayReplyAction { Drop,
                              SendReply,
                              SendError,
                              SendNothing };
inline RelayReplyAction decideRelayReply(bool closed,
                                         mcp_relay::RelayOutcome o,
                                         bool hasErrorText) {
    if (closed) return RelayReplyAction::Drop;
    if (o == mcp_relay::RelayOutcome::ReplyText)
        return RelayReplyAction::SendReply;
    if (o == mcp_relay::RelayOutcome::Rejected)
        return hasErrorText ? RelayReplyAction::SendError
                            : RelayReplyAction::SendNothing;
    return RelayReplyAction::SendNothing;
}

// Reconnect backoff: attempt = min(++attempt, 5);
// delaySec = clamp(1 << (attempt-1), 2, 30). Exact sequence is
// 2,2,4,8,16,16,... -- the 30 s ceiling is never reached.
inline int nextReconnectAttempt(int current) {
    const int next = current + 1;
    return next > 5 ? 5 : next;
}
inline std::int64_t reconnectDelaySec(int attempt) {
    const int a = attempt < 1 ? 1 : (attempt > 5 ? 5 : attempt);
    const std::int64_t raw = std::int64_t{1} << (a - 1);
    return raw < 2 ? 2 : (raw > 30 ? 30 : raw);
}
struct RelayReconnectDecision {
    bool schedule = false;
    int attempt = 0;
    std::int64_t delaySec = 0;
    RelayConnectionState state;
};
inline RelayReconnectDecision decideScheduleReconnect(
    bool closed, int currentAttempt, const std::string& validatedUrl,
    const std::string& status) {
    RelayReconnectDecision d;
    if (closed) return d;
    d.schedule = true;
    d.attempt = nextReconnectAttempt(currentAttempt);
    d.delaySec = reconnectDelaySec(d.attempt);
    d.state = RelayConnectionState{
        true, false, validatedUrl,
        status + " · retry in " + std::to_string(d.delaySec) + "s"};
    return d; // scheduler failure is swallowed (runCatching)
}
// onClosing: always close(1000, null); reconnect only if not closed.
inline std::string relayClosingStatus(int code) {
    return "Relay closed (" + std::to_string(code) + ")";
}
// onFailure: dropped when closed; label is HTTP code when a
// response exists, else the exception simple name, else fallback.
inline std::string relayFailureCodeMessage(bool hasResponseCode,
                                           int responseCode,
                                           const std::string& simpleName) {
    if (hasResponseCode) return "HTTP " + std::to_string(responseCode);
    return simpleName.empty() ? "Network error" : simpleName;
}
inline std::string relayFailureStatus(const std::string& codeMsg) {
    return "Reconnecting (" + codeMsg + ")…";
}
// close(): idempotent CAS; order is socket close(1000,"Stopped"),
// retry scheduler shutdownNow, worker pool shutdownNow, then the
// Disconnected state. Each step is failure-swallowed.
struct RelayClosePlan {
    bool proceed = false;
    const char* socketCloseReason = "Stopped";
    bool shutdownRetryScheduler = false;
    bool shutdownWorkerPool = false;
    bool publishDisconnected = false;
};
inline RelayClosePlan decideRelayClose(bool alreadyClosed) {
    RelayClosePlan p;
    if (alreadyClosed) return p;
    p.proceed = true;
    p.shutdownRetryScheduler = true;
    p.shutdownWorkerPool = true;
    p.publishDisconnected = true;
    return p;
}

// ---- McpBridgeService residual (+119/-20) ----
// Start-parameter keys (Android intent extras; same keys here).
inline constexpr const char* kExtraEnabled = "mcp_enabled";
inline constexpr const char* kExtraLanEnabled = "mcp_lan_enabled";
inline constexpr const char* kExtraScope = "mcp_scope";
inline constexpr const char* kExtraPublicUrl = "mcp_public_url";
inline constexpr const char* kExtraRelayUrl = "mcp_relay_url";
inline constexpr const char* kExtraPort = "mcp_port";
inline constexpr const char* kActionKillSwitch =
    "app.linkpoint.viewer.action.MCP_KILL_SWITCH";
inline constexpr const char* kMcpChannelId = "mcp_bridge";
inline constexpr const char* kMcpChannelName = "MCP Agent Server";

enum class RuntimeStatusKind { Stopped,
                               Starting,
                               Running,
                               Failed };
struct RunningStatus {
    std::string endpointUrl;
    bool lanEnabled = false;
    int port = 0;
    AccessScope scope = AccessScope::Loopback;
    std::string localLoopbackUrl;
    std::string publicEndpointUrl; // empty = none
    std::string relayUrl;          // empty = none
};
// Running defaults: scope from lanEnabled, localLoopbackUrl =
// endpointUrl, public/relay absent.
inline RunningStatus runningStatusDefaults(const std::string& endpointUrl,
                                           bool lanEnabled, int port) {
    RunningStatus r;
    r.endpointUrl = endpointUrl;
    r.lanEnabled = lanEnabled;
    r.port = port;
    r.scope = lanEnabled ? AccessScope::Lan : AccessScope::Loopback;
    r.localLoopbackUrl = endpointUrl;
    return r;
}
inline bool parseAccessScope(const std::string& raw, AccessScope& out) {
    if (raw == "LOOPBACK") {
        out = AccessScope::Loopback;
        return true;
    }
    if (raw == "LAN") {
        out = AccessScope::Lan;
        return true;
    }
    if (raw == "REMOTE_PUBLIC") {
        out = AccessScope::RemotePublic;
        return true;
    }
    if (raw == "INTERNET_RELAY") {
        out = AccessScope::InternetRelay;
        return true;
    }
    return false;
}
// Scope resolution: valid mcp_scope extra wins; an unparseable one
// falls through to the legacy mcp_lan_enabled extra when present,
// else the persisted scope.
inline AccessScope resolveAccessScope(bool hasScopeExtra,
                                      const std::string& scopeExtra,
                                      bool hasLanExtra, bool lanExtra,
                                      AccessScope persisted) {
    AccessScope parsed = AccessScope::Loopback;
    if (hasScopeExtra && parseAccessScope(scopeExtra, parsed))
        return parsed;
    if (hasLanExtra)
        return lanExtra ? AccessScope::Lan : AccessScope::Loopback;
    return persisted;
}
inline bool scopeLanFlag(AccessScope s) {
    return s == AccessScope::Lan || s == AccessScope::RemotePublic;
}
// Persist-on-start rules: scope + port always; public/relay URLs
// only when their extra was supplied; enabled set true. The
// disabled path persists enabled=false, stops server+relay,
// publishes Stopped and does not stick.
struct ServicePersistPlan {
    bool persistScope = true;
    bool persistPort = true;
    bool persistPublicUrl = false;
    bool persistRelayUrl = false;
    bool persistEnabledTrue = true;
};
inline ServicePersistPlan servicePersistPlan(bool hasPublicExtra,
                                             bool hasRelayExtra) {
    ServicePersistPlan p;
    p.persistPublicUrl = hasPublicExtra;
    p.persistRelayUrl = hasRelayExtra;
    return p;
}
inline std::string serviceStartingText(AccessScope scope) {
    return std::string("Starting MCP server (") +
           mcp_relay::accessScopeLabel(scope) + ")...";
}

struct ServiceBindPlan {
    bool ok = false;
    std::string error; // thrown as IllegalArgumentException
    std::string advertisedHost;
    std::string bindAddress;
    bool needsLanAddress = false;    // shell resolves; may throw
    bool lanAddressOptional = false; // REMOTE_PUBLIC host guess
    std::string validatedPublicUrl;  // empty = none
    std::vector<std::string> allowedPublicHosts;
    bool startRelay = false;
    bool publishRelayOff = false;
};
// Bind/advertise per scope. Public URL is validated only for
// REMOTE_PUBLIC with a non-blank value (blank = no public URL, no
// error); allowedPublicHosts is exactly the validated host.
// lanAddress is the shell-resolved private LAN address (empty when
// unavailable): LAN requires it, REMOTE_PUBLIC falls back to
// loopback for the advertised host guess. Both bind 0.0.0.0;
// LOOPBACK and INTERNET_RELAY bind/advertise loopback only.
inline ServiceBindPlan planServiceBind(AccessScope scope,
                                       const std::string& rawPublicUrl,
                                       const std::string& lanAddress) {
    ServiceBindPlan p;
    const std::string loopback = mcp_relay::kDefaultLoopbackHost;
    if (scope == AccessScope::RemotePublic &&
        !ascii::trim(rawPublicUrl).empty()) {
        const mcp_relay::UrlValidation check =
            mcp_relay::validatePublicEndpointUrl(rawPublicUrl);
        if (!check.valid) {
            p.error = check.reason;
            return p;
        }
        p.validatedPublicUrl = check.normalizedUrl;
        p.allowedPublicHosts.push_back(check.host);
    }
    switch (scope) {
    case AccessScope::Loopback:
        p.advertisedHost = loopback;
        p.bindAddress = loopback;
        break;
    case AccessScope::Lan:
        p.needsLanAddress = true;
        if (lanAddress.empty()) {
            p.error =
                "No private Wi-Fi/LAN address found. Connect to "
                "Wi-Fi or use Device Only / WSS Relay mode.";
            return p;
        }
        p.advertisedHost = lanAddress;
        p.bindAddress = "0.0.0.0";
        break;
    case AccessScope::RemotePublic:
        p.needsLanAddress = true;
        p.lanAddressOptional = true;
        p.advertisedHost = lanAddress.empty() ? loopback : lanAddress;
        p.bindAddress = "0.0.0.0";
        break;
    case AccessScope::InternetRelay:
        p.advertisedHost = loopback;
        p.bindAddress = loopback;
        p.startRelay = true;
        break;
    }
    p.publishRelayOff = !p.startRelay;
    p.ok = true;
    return p;
}
// Relay state callback also refreshes the notification, but only
// while the server instance exists.
inline std::string relayNotificationText(const std::string& statusText) {
    return "Internet Relay · " + statusText;
}
inline bool shouldUpdateRelayNotification(bool serverExists) {
    return serverExists;
}
// Active relay URL reported in Running is the raw value trimmed,
// not the validated/normalized one (exact Android behaviour).
inline std::string reportedRelayUrl(const std::string& rawRelayUrl) {
    return ascii::trim(rawRelayUrl);
}
inline std::string localLoopbackUrl(const std::string& advertisedHost,
                                    int port) {
    return "http://" + advertisedHost + ":" + std::to_string(port) +
           "/mcp";
}
inline std::string serviceModeLabel(AccessScope scope,
                                    const std::string& endpointUrl,
                                    const std::string& activeRelayUrl) {
    switch (scope) {
    case AccessScope::Loopback:
        return "Device only · " + endpointUrl;
    case AccessScope::Lan:
        return "Wi-Fi / LAN · " + endpointUrl;
    case AccessScope::RemotePublic:
        return "Internet Tunnel · " + endpointUrl;
    case AccessScope::InternetRelay:
        return "Internet WSS Relay · " +
               (activeRelayUrl.empty() ? std::string("Connecting")
                                       : activeRelayUrl);
    }
    return endpointUrl;
}
// Start failure: stopServerAndRelay, persist enabled=false,
// publish Failed(message ?: fallback), stop self, not sticky.
inline std::string serviceFailureMessage(const std::string& message) {
    return message.empty() ? "Could not start MCP server" : message;
}
// stopServerAndRelay order: relay close, relay=null, relayState
// reset to default, server close, server=null. Failures swallowed.
struct StopServerAndRelayPlan {
    bool closeRelayFirst = true;
    bool resetRelayState = true;
    bool closeServerAfterRelay = true;
};
// onDestroy: stop, then Stopped unless current status is Failed.
inline bool publishStoppedOnDestroy(RuntimeStatusKind current) {
    return current != RuntimeStatusKind::Failed;
}

// ---- ViewerHost residual (+193/-6) ----
inline constexpr const char* kDefaultActiveTab = "CHAT";
inline constexpr const char* kDefaultWorldTool = "NONE";
inline constexpr const char* kDefaultStartupOverlay = "NONE";
inline constexpr int kMcpPortMin = 1024;
inline constexpr int kMcpPortMax = 65535;
inline int clampMcpPort(int port) {
    return port < kMcpPortMin ? kMcpPortMin
                              : (port > kMcpPortMax ? kMcpPortMax : port);
}
// setMcpServerEnabled start parameters carry all five extras;
// disabling stops the service and publishes Stopped + default
// relay state.
struct McpEnablePlan {
    bool startService = false;
    bool stopService = false;
    bool publishStopped = false;
    bool resetRelayState = false;
    bool includeScopeExtra = true;
    bool includeLanExtra = true; // derived scopeLanFlag(scope)
    bool includePublicUrlExtra = true;
    bool includeRelayUrlExtra = true;
    bool includePortExtra = true;
};
inline McpEnablePlan planSetMcpEnabled(bool enabled) {
    McpEnablePlan p;
    p.startService = enabled;
    p.stopService = !enabled;
    p.publishStopped = !enabled;
    p.resetRelayState = !enabled;
    return p;
}
// Scope change persists + mirrors lanEnabled and restarts only
// when Running. Public/relay URL setters trim, persist, and
// restart only when Running in their own scope.
inline bool restartOnScopeChange(RuntimeStatusKind status) {
    return status == RuntimeStatusKind::Running;
}
inline bool restartOnPublicUrlChange(RuntimeStatusKind status,
                                     AccessScope scope) {
    return status == RuntimeStatusKind::Running &&
           scope == AccessScope::RemotePublic;
}
inline bool restartOnRelayUrlChange(RuntimeStatusKind status,
                                    AccessScope scope) {
    return status == RuntimeStatusKind::Running &&
           scope == AccessScope::InternetRelay;
}
inline AccessScope scopeForLanToggle(bool lan) {
    return lan ? AccessScope::Lan : AccessScope::Loopback;
}
// applyMcpPermissionProfile: apply, then persist exported
// permissions (same persistence as a single permission change).

// App navigation telemetry + pending triggers. One stamp per
// request; blank fields ignored; values trimmed + uppercased;
// clearMoreScreen wins over moreScreen; zenMode only when given.
struct AppNavigationState {
    std::string activeTab = kDefaultActiveTab;
    std::int64_t pendingTabId = 0;
    std::string pendingTab;       // empty = none
    std::string activeMoreScreen; // empty = none
    std::int64_t pendingMoreId = 0;
    bool hasPendingMore = false;
    std::string pendingMore; // empty + hasPendingMore = clear
    std::string activeWorldTool = kDefaultWorldTool;
    std::int64_t pendingWorldToolId = 0;
    std::string pendingWorldTool;
    bool zenMode = false;
    std::int64_t pendingZenId = 0;
    bool hasPendingZen = false;
    bool pendingZen = false;
    std::string activeStartupOverlay = kDefaultStartupOverlay;
    std::int64_t pendingOverlayId = 0;
    std::string pendingOverlay;
};
struct NavigationRequest {
    std::string tab;
    std::string moreScreen;
    bool clearMoreScreen = false;
    std::string worldTool;
    bool hasZenMode = false;
    bool zenMode = false;
    std::string startupOverlay;
};
inline void requestAppNavigation(AppNavigationState& s,
                                 std::int64_t stamp,
                                 const NavigationRequest& req) {
    if (!ascii::trim(req.tab).empty()) {
        s.activeTab = upperAscii(ascii::trim(req.tab));
        s.pendingTabId = stamp;
        s.pendingTab = s.activeTab;
    }
    if (req.clearMoreScreen) {
        s.activeMoreScreen.clear();
        s.pendingMoreId = stamp;
        s.hasPendingMore = true;
        s.pendingMore.clear();
    } else if (!ascii::trim(req.moreScreen).empty()) {
        s.activeMoreScreen = upperAscii(ascii::trim(req.moreScreen));
        s.pendingMoreId = stamp;
        s.hasPendingMore = true;
        s.pendingMore = s.activeMoreScreen;
    }
    if (!ascii::trim(req.worldTool).empty()) {
        s.activeWorldTool = upperAscii(ascii::trim(req.worldTool));
        s.pendingWorldToolId = stamp;
        s.pendingWorldTool = s.activeWorldTool;
    }
    if (req.hasZenMode) {
        s.zenMode = req.zenMode;
        s.pendingZenId = stamp;
        s.hasPendingZen = true;
        s.pendingZen = req.zenMode;
    }
    if (!ascii::trim(req.startupOverlay).empty()) {
        s.activeStartupOverlay =
            upperAscii(ascii::trim(req.startupOverlay));
        s.pendingOverlayId = stamp;
        s.pendingOverlay = s.activeStartupOverlay;
    }
}
// Reporters set the active value verbatim (no normalization);
// consumers clear the pending trigger only on an exact id match.
inline bool consumePending(std::int64_t pendingId, bool hasPending,
                           std::int64_t requestId) {
    return hasPending && pendingId == requestId;
}
// Teleport-history host wiring: live history merges into the
// persisted per-grid list only when incoming is non-empty (then
// save + publish); grid switch reloads that grid's list;
// teleport-to-history is CONNECTED-only and falls back to a
// coordinate teleport when the entry teleport returns false;
// clear wipes persisted + published.
inline bool shouldMergeTeleportHistory(std::size_t incomingCount) {
    return incomingCount != 0;
}
enum class HistoryTeleportPlan { Ignore,
                                 Entry,
                                 Coordinates };
inline HistoryTeleportPlan planHistoryTeleport(bool connected,
                                               bool entryTeleportOk) {
    if (!connected) return HistoryTeleportPlan::Ignore;
    return entryTeleportOk ? HistoryTeleportPlan::Entry
                           : HistoryTeleportPlan::Coordinates;
}
// Local-grid host toggles persist enabled/shareable and start or
// stop the service; stop also publishes the default Stopped
// runtime status. (Service internals are another sub-chunk.)

// ---- McpAppTestRunner (+308) ----
enum class TestStatus { Pass,
                        Fail,
                        Skip };
inline const char* testStatusName(TestStatus s) {
    switch (s) {
    case TestStatus::Pass:
        return "PASS";
    case TestStatus::Fail:
        return "FAIL";
    case TestStatus::Skip:
        return "SKIP";
    }
    return "FAIL";
}
struct TestCaseResult {
    std::string suite;
    std::string name;
    TestStatus status = TestStatus::Skip;
    std::int64_t durationMs = 0;
    std::string details;
};
struct TestSuiteReport {
    std::string suite;
    int passedCount = 0;
    int failedCount = 0;
    int skippedCount = 0;
    std::int64_t durationMs = 0;
    std::vector<TestCaseResult> results;
    bool allPassed() const { return failedCount == 0; }
};
// Report JSON key order is exact: suite, allPassed, passedCount,
// failedCount, skippedCount, durationMs, results[] each with
// suite, name, status, durationMs, details.
inline std::string testReportJson(const TestSuiteReport& r) {
    std::string out = "{\"suite\":" + jsonString(r.suite) +
                      ",\"allPassed\":" + (r.allPassed() ? "true" : "false") +
                      ",\"passedCount\":" + std::to_string(r.passedCount) +
                      ",\"failedCount\":" + std::to_string(r.failedCount) +
                      ",\"skippedCount\":" + std::to_string(r.skippedCount) +
                      ",\"durationMs\":" + std::to_string(r.durationMs) +
                      ",\"results\":[";
    for (std::size_t i = 0; i < r.results.size(); ++i) {
        const TestCaseResult& c = r.results[i];
        if (i != 0) out += ",";
        out += "{\"suite\":" + jsonString(c.suite) +
               ",\"name\":" + jsonString(c.name) +
               ",\"status\":" + jsonString(testStatusName(c.status)) +
               ",\"durationMs\":" + std::to_string(c.durationMs) +
               ",\"details\":" + jsonString(c.details) + "}";
    }
    return out + "]}";
}
inline TestSuiteReport summarizeTestReport(
    const std::string& suiteKey, std::int64_t durationMs,
    std::vector<TestCaseResult> cases) {
    TestSuiteReport r;
    r.suite = suiteKey;
    r.durationMs = durationMs < 0 ? 0 : durationMs;
    for (const TestCaseResult& c : cases) {
        if (c.status == TestStatus::Pass) ++r.passedCount;
        if (c.status == TestStatus::Fail) ++r.failedCount;
        if (c.status == TestStatus::Skip) ++r.skippedCount;
    }
    r.results = std::move(cases);
    return r;
}
// Suite key: trim + lowercase, empty -> "all". An unknown suite
// runs zero cases and therefore reports allPassed (exact quirk).
inline std::string normalizeSuiteKey(const std::string& suite) {
    const std::string key =
        ascii::lowerAscii(ascii::trim(suite));
    return key.empty() ? "all" : key;
}
struct PlannedCase {
    const char* suite;
    const char* name;
};
// Case plan in run order. "shaders" selects the renderer suite;
// the grid probe case exists only with includeNetworkProbe.
inline std::vector<PlannedCase> planTestCases(
    const std::string& suiteKey, bool includeNetworkProbe) {
    const bool all = suiteKey == "all";
    std::vector<PlannedCase> out;
    if (all || suiteKey == "security") {
        out.push_back({"security", "bearer_token_entropy"});
        out.push_back({"security", "world_build_confirmation_floor"});
        out.push_back({"security", "internet_url_ssrf_and_tls_guards"});
    }
    if (all || suiteKey == "storage") {
        out.push_back({"storage", "cache_manager_and_disk_quotas"});
        out.push_back({"storage", "graphics_preset_and_slurl_codecs"});
    }
    if (all || suiteKey == "teleport_history")
        out.push_back(
            {"teleport_history", "history_merge_filter_and_codec"});
    if (all || suiteKey == "renderer" || suiteKey == "shaders") {
        out.push_back({"renderer", "render_backend_preflight"});
        out.push_back(
            {"renderer", "mobile_filamat_shader_compilation"});
        out.push_back({"renderer", "live_world_render_stats"});
    }
    if (all || suiteKey == "navigation")
        out.push_back({"navigation", "ui_route_walkthrough"});
    if (all || suiteKey == "session")
        out.push_back({"session", "live_session_and_mesh_scan"});
    if (all || suiteKey == "networking") {
        out.push_back(
            {"networking", "connectivity_recovery_and_mcp_transport"});
        if (includeNetworkProbe)
            out.push_back({"networking", "grid_info_live_probe"});
    }
    return out;
}
// runCase: a thrown case is FAIL "SimpleName: message" with
// "unexpected failure" for a null message; duration floored at 0.
inline std::string testCaseFailureDetails(
    const std::string& simpleName, const std::string& message) {
    return simpleName + ": " +
           (message.empty() ? std::string("unexpected failure")
                            : message);
}
inline std::int64_t testCaseDurationMs(std::int64_t startMs,
                                       std::int64_t endMs) {
    const std::int64_t d = endMs - startMs;
    return d < 0 ? 0 : d;
}
// Security cases.
inline constexpr std::size_t kBearerTokenMinChars = 22;
inline TestStatus bearerTokenVerdict(std::size_t tokenLength) {
    return tokenLength >= kBearerTokenMinChars ? TestStatus::Pass
                                               : TestStatus::Fail;
}
// rez_prim floor: set ALLOW, expect clamped ASK, restore previous
// (restore happens before the verdict, pass or fail).
inline TestStatus confirmationFloorVerdict(
    mcp_relay::ToolPermission clamped) {
    return clamped == mcp_relay::ToolPermission::Ask
               ? TestStatus::Pass
               : TestStatus::Fail;
}
// URL-guard case vectors (validation itself is cycle 445):
// ws://relay.example.com/mcp invalid, metadata public invalid,
// wss://relay.example.com/ws valid, https://mcp.example.com valid
// and normalized to end /mcp.
inline bool urlGuardCasePasses() {
    const mcp_relay::UrlValidation cleartext =
        mcp_relay::validateRelayUrl("ws://relay.example.com/mcp");
    const mcp_relay::UrlValidation metadata =
        mcp_relay::validatePublicEndpointUrl(
            "https://169.254.169.254/latest");
    const mcp_relay::UrlValidation wss =
        mcp_relay::validateRelayUrl("wss://relay.example.com/ws");
    const mcp_relay::UrlValidation https =
        mcp_relay::validatePublicEndpointUrl("https://mcp.example.com");
    const std::string suffix = "/mcp";
    const bool endsMcp =
        https.normalizedUrl.size() >= suffix.size() &&
        https.normalizedUrl.compare(
            https.normalizedUrl.size() - suffix.size(), suffix.size(),
            suffix) == 0;
    return !cleartext.valid && !metadata.valid && wss.valid &&
           https.valid && endsMcp;
}
// Storage cases: quota bytes = limitMb * 1024 * 1024 must be > 0
// and used >= 0; preset codec round-trip of one "mcp-qa" preset;
// SLURL secondlife://Ahern/128/64/32 parses region Ahern, x 128.
inline TestStatus cacheQuotaVerdict(std::int64_t limitMb,
                                    std::int64_t totalBytesUsed) {
    const std::int64_t quota = limitMb * 1024 * 1024;
    return quota > 0 && totalBytesUsed >= 0 ? TestStatus::Pass
                                            : TestStatus::Fail;
}
inline constexpr const char* kQaPresetName = "mcp-qa";
inline constexpr const char* kQaSlurl = "secondlife://Ahern/128/64/32";
// Teleport-history case vectors: Sandbox Alpha entries 0.4/0.1 m
// apart dedupe on merge (merged size 2 with Harbor Beta), filter
// "harbor" singles Harbor Beta, codec round-trip keeps 2.
inline constexpr const char* kQaHistoryFilter = "harbor";
// Renderer cases: backend preflight always PASSes (reports only);
// shader case PASSes iff no record has a non-blank error (zero
// records PASS); live stats SKIP when disconnected, else PASS iff
// drawn <= objectsInRegion or objectsInRegion == 0.
inline TestStatus shaderCompilationVerdict(std::size_t failedCount) {
    return failedCount == 0 ? TestStatus::Pass : TestStatus::Fail;
}
inline TestStatus liveRenderStatsVerdict(bool connected, int drawn,
                                         int objectsInRegion) {
    if (!connected) return TestStatus::Skip;
    return drawn <= objectsInRegion || objectsInRegion == 0
               ? TestStatus::Pass
               : TestStatus::Fail;
}
// Navigation walk: 40 ms per step; connected walks six tabs then
// MORE/SETTINGS and MORE/DIAGNOSTICS; disconnected walks four
// startup overlays. Restore (default true) re-requests the prior
// tab/more/world-tool/zen when connected (overlay not restored)
// and the prior overlay when disconnected.
inline constexpr int kNavigationStepDelayMs = 40;
inline std::vector<const char*> navigationWalkTabs() {
    return {"CHAT", "PEOPLE", "RADAR", "MAP", "MORE", "WORLD"};
}
inline std::vector<const char*> navigationWalkOverlays() {
    return {"SETTINGS", "DEVELOPER_SETTINGS", "DIAGNOSTICS",
            "MCP_AGENT"};
}
// Session case: SKIP disconnected; else region present and avatar
// x/y finite within 0..256, mesh scan includes prims + avatar.
inline TestStatus liveSessionVerdict(bool connected, bool hasRegion,
                                     double x, double y) {
    if (!connected) return TestStatus::Skip;
    const bool ok = hasRegion && x == x && y == y && x >= 0.0 &&
                    x <= 256.0 && y >= 0.0 && y <= 256.0;
    return ok ? TestStatus::Pass : TestStatus::Fail;
}
// Networking case: FAIL only on an active recovery error; the
// optional grid probe PASSes iff its error is null/blank.
inline TestStatus networkingVerdict(bool hasRecoveryError) {
    return hasRecoveryError ? TestStatus::Fail : TestStatus::Pass;
}
inline TestStatus gridProbeVerdict(const std::string& error) {
    return ascii::trim(error).empty() ? TestStatus::Pass
                                      : TestStatus::Fail;
}

// ---- McpSessionBridgeImpl residual (+801/-4) ----
// New tools in dispatch order; pre-existing tools unchanged
// except stop_movement (below) and the rez_prim shape error.
inline std::vector<const char*> newBridgeTools() {
    return {"get_app_state", "get_app_diagnostics",
            "list_saved_accounts", "navigate_app", "manage_session",
            "configure_viewer_settings", "capture_viewport_and_scene",
            "run_app_test_suite", "assert_app_state",
            "control_movement", "teleport_history_action",
            "send_social_message", "wear_or_detach_inventory"};
}
inline std::vector<const char*> newBridgeResources() {
    return {"linkpoint://app/state", "linkpoint://app/diagnostics",
            "linkpoint://app/render-stats"};
}
// get_app_diagnostics defaults; the diagnostics resource pins
// breadcrumbs=true, meshScan=false.
inline constexpr bool kDiagnosticsDefaultBreadcrumbs = true;
inline constexpr bool kDiagnosticsDefaultMeshScan = false;
// run_app_test_suite defaults; result isError is always false --
// a failed suite is reported in the JSON, not as a tool error.
struct TestSuiteArgs {
    std::string suite = "all";
    bool includeNetworkProbe = false;
    bool restoreOriginalRoute = true;
};
inline TestSuiteArgs resolveTestSuiteArgs(const std::string& suite,
                                          bool hasProbe, bool probe,
                                          bool hasRestore,
                                          bool restore) {
    TestSuiteArgs a;
    const std::string trimmed = ascii::trim(suite);
    a.suite = trimmed.empty() ? "all" : trimmed;
    if (hasProbe) a.includeNetworkProbe = probe;
    if (hasRestore) a.restoreOriginalRoute = restore;
    return a;
}
// stop_movement addition: after stopping the waypoint walk, a
// connected session also gets setMovement(0,0,0,fly=false).
inline bool stopMovementZeroesSession(bool connected) {
    return connected;
}
inline const char* rezPrimShapeError(const std::string& shape,
                                     std::string& storage) {
    storage = "Unsupported shape '" + shape +
              "'. Use box, sphere, cylinder, prism, or torus.";
    return storage.c_str();
}

// navigate_app: tab/overlay vocabularies; moreScreen and
// worldTool are unvalidated pass-throughs (uppercased).
inline std::vector<const char*> validNavigateTabs() {
    return {"CHAT", "PEOPLE", "RADAR", "MAP", "WORLD", "MORE"};
}
inline std::vector<const char*> validNavigateOverlays() {
    return {"NONE", "SETTINGS", "CONTROLS", "DEVELOPER_SETTINGS",
            "DIAGNOSTICS", "MCP_AGENT"};
}
struct NavigateDecision {
    bool ok = false;
    std::string error;
    NavigationRequest request;
};
inline NavigateDecision decideNavigateApp(const std::string& tab,
                                          const std::string& moreScreen,
                                          const std::string& worldTool,
                                          bool hasZen, bool zen,
                                          const std::string& overlay) {
    NavigateDecision d;
    const std::string rawTab = upperAscii(ascii::trim(tab));
    const std::string rawMore = upperAscii(ascii::trim(moreScreen));
    const std::string rawTool = upperAscii(ascii::trim(worldTool));
    const std::string rawOverlay = upperAscii(ascii::trim(overlay));
    const auto known = [](const std::vector<const char*>& set,
                          const std::string& v) {
        for (const char* s : set)
            if (v == s) return true;
        return false;
    };
    if (!rawTab.empty() && !known(validNavigateTabs(), rawTab)) {
        std::vector<std::string> names;
        for (const char* s : validNavigateTabs()) names.push_back(s);
        d.error = "Unknown tab '" + rawTab +
                  "'. Use one of: " + joinComma(names);
        return d;
    }
    if (!rawOverlay.empty() &&
        !known(validNavigateOverlays(), rawOverlay)) {
        std::vector<std::string> names;
        for (const char* s : validNavigateOverlays()) names.push_back(s);
        d.error = "Unknown startupOverlay '" + rawOverlay +
                  "'. Use one of: " + joinComma(names);
        return d;
    }
    const bool clearMore = rawMore == "NONE";
    d.request.tab =
        (!rawMore.empty() && rawTab.empty()) ? "MORE" : rawTab;
    d.request.moreScreen = clearMore ? "" : rawMore;
    d.request.clearMoreScreen = clearMore;
    d.request.worldTool = rawTool;
    d.request.hasZenMode = hasZen;
    d.request.zenMode = zen;
    d.request.startupOverlay = rawOverlay;
    d.ok = true;
    return d;
}
// navigate_app response keys: navigated, connectionState,
// activeTab, activeMoreScreen (NONE when null), activeWorldTool,
// zenMode, startupOverlay.

// manage_session actions and gates.
inline std::vector<const char*> manageSessionActions() {
    return {"login_saved", "login_credentials", "switch_alt",
            "logout", "start_local_grid", "stop_local_grid"};
}
inline std::string manageSessionUnsupported(const std::string& action) {
    return "Unsupported manage_session action '" + action +
           "'. Use login_saved, login_credentials, switch_alt, "
           "logout, start_local_grid, or stop_local_grid.";
}
// start_local_grid polls status 15 x 100 ms for Hosting/Failed,
// then reports Starting with the shareable flag.
inline constexpr int kLocalGridPollAttempts = 15;
inline constexpr int kLocalGridPollDelayMs = 100;
// Saved-account match: null name/grid are wildcards, comparison
// is case-insensitive, first match wins.
inline bool savedAccountMatches(const std::string& wantName,
                                const std::string& wantGrid,
                                const std::string& accName,
                                const std::string& accGrid) {
    return (wantName.empty() || ascii::equalsIgnoreCase(accName, wantName)) &&
           (wantGrid.empty() || ascii::equalsIgnoreCase(accGrid, wantGrid));
}
struct LoginPlan {
    bool ok = false;
    std::string error;
    bool remember = true;
    bool savePassword = false;
    std::string mfaToken; // always empty from MCP
    bool tosAccepted = true;
};
// login_saved gate order: disconnected, account match, saved
// password present, ToS accepted; then login with remember +
// savePassword true, start = arg ?: saved start location.
inline LoginPlan planLoginSaved(bool disconnected, bool matched,
                                bool hasSavedPassword,
                                const std::string& residentName,
                                bool tosAccepted,
                                const std::string& gridLabel) {
    LoginPlan p;
    if (!disconnected) {
        p.error =
            "Already connected or connecting; logout first or use "
            "switch_alt.";
        return p;
    }
    if (!matched) {
        p.error = "No saved account found matching criteria.";
        return p;
    }
    if (!hasSavedPassword) {
        // Android: "No encrypted Keystore password saved for ...".
        p.error = "No encrypted Credential Manager password saved for '" +
                  residentName + "'.";
        return p;
    }
    if (!tosAccepted) {
        p.error = "Terms of Service must be accepted on LoginScreen "
                  "for '" +
                  gridLabel + "'.";
        return p;
    }
    p.ok = true;
    p.savePassword = true;
    return p;
}
// login_credentials gate order: disconnected, residentName,
// password, ToS; savePassword false, start = arg ?: persisted.
inline LoginPlan planLoginCredentials(bool disconnected,
                                      const std::string& residentName,
                                      bool hasPassword, bool tosAccepted,
                                      const std::string& gridLabel) {
    LoginPlan p;
    if (!disconnected) {
        p.error =
            "Already connected or connecting; logout first or use "
            "switch_alt.";
        return p;
    }
    if (ascii::trim(residentName).empty()) {
        p.error = "Missing 'residentName'.";
        return p;
    }
    if (!hasPassword) {
        p.error = "Missing 'password'.";
        return p;
    }
    if (!tosAccepted) {
        p.error = "Terms of Service must be accepted on LoginScreen "
                  "for '" +
                  gridLabel + "'.";
        return p;
    }
    p.ok = true;
    p.savePassword = false;
    return p;
}
// switch_alt: match (else error), ToS for the account's grid,
// then switch. No disconnected gate.
inline std::string switchAltError(bool matched, bool tosAccepted,
                                  const std::string& gridKey) {
    if (!matched) return "No matching saved account profile found.";
    if (!tosAccepted)
        return "Terms of Service not yet accepted for grid '" + gridKey +
               "'.";
    return "";
}
inline std::string logoutResultText(bool disconnected) {
    return disconnected ? "Already disconnected." : "Logout initiated.";
}

// configure_viewer_settings: fields apply in this exact order;
// unknown renderBackend/graphicsPreset abort with an error after
// any earlier field already applied; empty applied set errors.
inline std::vector<const char*> viewerSettingFields() {
    return {"renderBackend", "graphicsPreset", "showRenderStats",
            "developerMode", "performanceMonitor", "drawDistanceMeters",
            "palette", "layout", "rlvaEnabled", "miniMapVisible",
            "aoEnabled", "localHoverHeight"};
}
enum class RenderBackendChoice { Filament,
                                 OpenGlEs,
                                 Unknown };
inline RenderBackendChoice resolveRenderBackend(
    const std::string& raw) {
    const std::string key = ascii::lowerAscii(ascii::trim(raw));
    if (key == "filament" || key == "pbr")
        return RenderBackendChoice::Filament;
    if (key == "gles" || key == "opengl_es" || key == "opengles" ||
        key == "lumiya")
        return RenderBackendChoice::OpenGlEs;
    return RenderBackendChoice::Unknown; // shell then tries
    // backend key/name match before erroring
}
inline std::string renderBackendError(const std::string& raw) {
    return "Unknown renderBackend '" + raw +
           "'. Use 'filament' or 'opengl_es'.";
}
inline std::string graphicsPresetError(const std::string& raw) {
    return "Unknown graphicsPreset '" + raw +
           "'. Use low, medium, high, ultra, or recommended.";
}
inline double clampDrawDistanceMeters(double meters) {
    return meters < 32.0 ? 32.0 : (meters > 512.0 ? 512.0 : meters);
}
inline std::string settingsAppliedText(
    const std::vector<std::string>& applied) {
    if (applied.empty()) return "No recognized setting fields were supplied.";
    return "Updated settings: " + joinComma(applied);
}
// Applied entries: renderBackend=<shortLabel>,
// graphicsPreset=<label>, booleans as true/false,
// drawDistanceMeters=<clamped int>, palette/layout/hover read
// back from host state after applying.

// capture_viewport_and_scene defaults and payload shaping.
inline constexpr bool kCaptureDefaultIncludeScene = true;
inline constexpr bool kCaptureDefaultIncludeSnapshot = true;
inline constexpr bool kCaptureDefaultResolveMissingNames = false;
inline constexpr std::size_t kSceneMarkdownMaxChars = 16000;
inline std::string truncateSceneMarkdown(const std::string& md) {
    return md.size() <= kSceneMarkdownMaxChars
               ? md
               : md.substr(0, kSceneMarkdownMaxChars);
}
inline bool captureHasImage(bool includeSnapshot, bool hasSnapshot,
                            std::size_t jpegBytes) {
    return includeSnapshot && hasSnapshot && jpegBytes != 0;
}
// Payload keys: sceneObjectCount, sceneDrawnCount,
// hasViewportImage, imageWidthPx, imageHeightPx, activeBackend,
// sceneMarkdown (only when includeScene). Image mime defaults to
// image/jpeg (cycle 445 content-block rule).

// assert_app_state: every supplied expectation checked, failures
// collected (not first-failure); passed = no failures and the
// tool result isError = !passed.
struct AssertExpectations {
    std::string connectionState;
    std::string tab;
    std::string moreScreen;
    std::string regionContains;
    std::string renderBackend;
    bool requireZeroShaderErrors = false;
    bool requireNoActiveRecoveryError = false;
};
struct AssertActual {
    std::string connectionState;
    std::string tab;
    std::string moreScreen; // "NONE" when null
    std::string regionName; // em dash when none
    std::string renderBackendLabel;
    std::string renderBackendKey;
    std::string renderBackendName;
    std::vector<std::string> failedShaderNames;
    bool hasRecoveryError = false;
    std::string recoveryCode;
    std::string recoveryMessage;
};
inline std::vector<std::string> assertAppStateFailures(
    const AssertExpectations& exp, const AssertActual& act) {
    std::vector<std::string> failures;
    const auto wanted = [](const std::string& v) {
        return !ascii::trim(v).empty();
    };
    if (wanted(exp.connectionState) &&
        !ascii::equalsIgnoreCase(act.connectionState,
                                 ascii::trim(exp.connectionState)))
        failures.push_back("Expected connectionState=" +
                           ascii::trim(exp.connectionState) +
                           " but was " + act.connectionState);
    if (wanted(exp.tab) &&
        !ascii::equalsIgnoreCase(act.tab, ascii::trim(exp.tab)))
        failures.push_back("Expected activeTab=" +
                           ascii::trim(exp.tab) + " but was " +
                           act.tab);
    if (wanted(exp.moreScreen) &&
        !ascii::equalsIgnoreCase(act.moreScreen,
                                 ascii::trim(exp.moreScreen)))
        failures.push_back("Expected activeMoreScreen=" +
                           ascii::trim(exp.moreScreen) +
                           " but was " + act.moreScreen);
    if (wanted(exp.regionContains) &&
        !ascii::containsIgnoreCase(
            act.regionName, ascii::trim(exp.regionContains)))
        failures.push_back("Expected regionName containing '" +
                           ascii::trim(exp.regionContains) +
                           "' but was '" + act.regionName + "'");
    if (wanted(exp.renderBackend)) {
        const std::string e = ascii::trim(exp.renderBackend);
        if (!ascii::equalsIgnoreCase(act.renderBackendKey, e) &&
            !ascii::equalsIgnoreCase(act.renderBackendLabel, e) &&
            !ascii::equalsIgnoreCase(act.renderBackendName, e))
            failures.push_back("Expected renderBackend=" + e +
                               " but was " + act.renderBackendLabel);
    }
    if (exp.requireZeroShaderErrors && !act.failedShaderNames.empty())
        failures.push_back(
            "Found " + std::to_string(act.failedShaderNames.size()) +
            " failed shader(s): " + joinComma(act.failedShaderNames));
    if (exp.requireNoActiveRecoveryError && act.hasRecoveryError)
        failures.push_back("Active recovery error [" + act.recoveryCode +
                           "]: " + act.recoveryMessage);
    return failures;
}
// Assert body keys: passed, actual{connectionState, activeTab,
// activeMoreScreen, regionName, renderBackend}, failures[].

// control_movement: connected gate first; hoverHeightMeters
// applies (sync immediately) before action validation; fly
// defaults to current locomotion; durationMs clamps 50..3000.
inline constexpr std::int64_t kMovementDurationMinMs = 50;
inline constexpr std::int64_t kMovementDurationMaxMs = 3000;
inline std::int64_t clampMovementDurationMs(std::int64_t ms) {
    return ms < kMovementDurationMinMs
               ? kMovementDurationMinMs
               : (ms > kMovementDurationMaxMs ? kMovementDurationMaxMs
                                              : ms);
}
struct MovementVector {
    bool ok = false;
    bool stop = false;
    int forward = 0;
    int strafe = 0;
    int up = 0;
    int turn = 0;
    bool fly = false;
    std::string error;
};
inline MovementVector resolveMovement(const std::string& actionRaw,
                                      bool flyRequested) {
    MovementVector m;
    m.fly = flyRequested;
    const std::string action =
        ascii::lowerAscii(ascii::trim(actionRaw));
    if (action == "forward") m.forward = 1;
    else if (action == "back" || action == "backward") m.forward = -1;
    else if (action == "left" || action == "strafe_left") m.strafe = 1;
    else if (action == "right" || action == "strafe_right")
        m.strafe = -1;
    else if (action == "up" || action == "ascend") {
        m.up = 1;
        m.fly = true;
    } else if (action == "down" || action == "descend") m.up = -1;
    else if (action == "turn_left") m.turn = 1;
    else if (action == "turn_right") m.turn = -1;
    else if (action == "fly_on") m.fly = true;
    else if (action == "fly_off") m.fly = false;
    else if (action == "stop") m.stop = true;
    else {
        m.error = "Unsupported action '" + action +
                  "'. Use forward, back, left, right, up, down, "
                  "turn_left, turn_right, fly_on, fly_off, or stop.";
        return m;
    }
    m.ok = true;
    return m;
}
// After mapping, fly under an RLVa @fly lock errors. A timed
// move (duration given and any axis nonzero) zeroes movement
// after the delay keeping fly; fly_on/fly_off alone never time.
inline bool movementIsTimed(bool hasDuration, const MovementVector& m) {
    return hasDuration &&
           (m.forward != 0 || m.strafe != 0 || m.up != 0 ||
            m.turn != 0);
}
inline constexpr const char* kNotConnectedError =
    "Not connected to a region.";
inline constexpr const char* kRlvaFlyError =
    "Flying is restricted by active RLVa @fly lock.";

// teleport_history_action.
inline std::vector<const char*> teleportHistoryActions() {
    return {"list", "back", "forward", "home", "teleport_recent"};
}
inline std::string teleportHistoryUnsupported(
    const std::string& action) {
    return "Unsupported teleport_history_action '" + action +
           "'. Use list, back, forward, home, or teleport_recent.";
}
// list is ungated (count + entries with index/regionName and
// int-truncated x/y/z + timestampMs). back/forward/teleport_recent
// need connected + RLVa canTeleportLocation; home needs connected
// and is blocked only when BOTH landmark and location teleports
// are restricted.
inline bool teleportHomeBlocked(bool canLandmark, bool canLocation) {
    return !canLandmark && !canLocation;
}
inline constexpr const char* kRlvaTeleportError =
    "Teleport blocked by active RLVa restriction.";
inline constexpr const char* kRlvaTeleportHomeError =
    "Teleport Home blocked by active RLVa restriction.";
// teleport_recent target order: explicit index, else first
// regionName/query filter match, else most recent entry.

// send_social_message.
inline std::vector<const char*> socialModes() {
    return {"im", "group_chat", "presence"};
}
inline std::string socialUnsupported(const std::string& mode) {
    return "Unsupported social mode '" + mode +
           "'. Use im, group_chat, or presence.";
}
inline constexpr std::size_t kSocialMessageMaxChars = 1024;
inline std::string prepareSocialMessage(const std::string& raw) {
    const std::string trimmed = ascii::trim(raw);
    return trimmed.size() <= kSocialMessageMaxChars
               ? trimmed
               : trimmed.substr(0, kSocialMessageMaxChars);
}
// presence matches status name or label case-insensitively and is
// not connection-gated; im/group_chat are. Target resolution:
// parseable targetUuid first, else first case-insensitive name
// contains-match (friends then nearby for IM; groups for group
// chat); RLVa @sendim checked on the resolved id.
inline std::string presenceUnknownError(const std::string& raw) {
    return "Unknown presence '" + raw +
           "'. Use online, away, or busy.";
}
inline constexpr const char* kRlvaSendImError =
    "Instant messaging is restricted by active RLVa @sendim lock.";
inline constexpr const char* kRlvaGroupChatError =
    "Group chat is restricted by active RLVa @sendim lock.";

// wear_or_detach_inventory: connected gate before action parse;
// replaceOutfit defaults true; lookup is UUID first, then first
// case-insensitive name contains-match. detach falls back to a
// direct detach by itemUuid when no loaded item matches.
inline std::vector<const char*> wearActions() {
    return {"wear_item", "detach_item", "wear_outfit"};
}
inline std::string wearUnsupported(const std::string& action) {
    return "Unsupported action '" + action +
           "'. Use wear_item, detach_item, or wear_outfit.";
}
inline constexpr bool kWearOutfitDefaultReplace = true;

// Resource/status JSON key inventories (builders stay shell-side
// over base C ABI snapshots; key order is the contract).
inline std::vector<const char*> appStateJsonKeys() {
    return {"connectionState", "regionName", "avatarName",
            "activeTab", "activeMoreScreen", "activeWorldTool",
            "zenMode", "startupOverlay", "renderBackend",
            "renderBackendRequested", "showRenderStats", "liveFps",
            "drawnObjects", "objectsInRegion", "vramUsedMb",
            "recentTeleportCount", "mcpAccessScope",
            "mcpRelayConnected", "mcpRelayStatus", "localGridStatus"};
}
inline std::vector<const char*> renderStatsJsonKeys() {
    return {"engineLabel", "activeBackend", "detectedGles", "fps",
            "targetFps", "frameTimeMs", "objectsInRegion", "drawn",
            "culled", "avatars", "jellyDolls", "attachments",
            "particles", "gpuSkinned", "waterPrims", "meshesPending",
            "meshesFailed", "texturesPending", "vramUsedMb",
            "sunShadowsActive", "dynamicSkyIbl", "iblRebuilds",
            "reflectionsRebuilds", "vsyncStatus",
            "maxRenderScalePercent"};
}
// Diagnostics: telemetryRecent capped 15, breadcrumbs 25 (only
// when requested), meshScan only when requested AND connected;
// shader rows carry error only when present; activeRecoveryError
// only when present.
inline constexpr std::size_t kDiagnosticsTelemetryCap = 15;
inline constexpr std::size_t kDiagnosticsBreadcrumbCap = 25;
inline std::vector<const char*> appDiagnosticsJsonKeys() {
    return {"networkOnline", "renderBackend", "shaderCount",
            "shaderFailedCount", "shaders", "activeRecoveryError",
            "telemetryCount", "telemetryRecent", "bugReportCount",
            "cacheBytes", "cacheLimitMb", "breadcrumbs", "meshScan"};
}
// Saved accounts expose hasSavedPassword only, never the secret;
// grids list is built-ins then customs with tosAccepted; localGrid
// carries loginUrl/shareable only while Hosting.
inline std::vector<const char*> savedAccountsJsonKeys() {
    return {"savedAccounts", "grids", "localGrid"};
}
inline std::vector<const char*> savedAccountEntryKeys() {
    return {"gridKey", "gridLabel", "residentName", "startLocation",
            "lastLoginMs", "hasSavedPassword"};
}

// ---- Self-test ----
struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};
inline SelfTestResult runMcpAppShellPolicySelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };

    // Relay client constants + start gate.
    check(kRelayWorkerThreads == 4 && kRelayPingIntervalSec == 25);
    check(kRelayConnectTimeoutSec == 15 && kRelayReadTimeoutMs == 0);
    check(kRelayRetryOnConnectionFailure && kRelayThreadsDaemon);
    check(std::string(kRelayDefaultClientName) == "Internet WSS Relay");
    check(kRelayAllowUnenvelopedOnAuthenticatedSocket);
    RelayStartDecision sd = decideRelayStart("ws://relay.example.com/mcp");
    check(!sd.dial && sd.throwInvalid && !sd.state.active &&
          sd.state.relayUrl == "ws://relay.example.com/mcp" &&
          !sd.state.statusText.empty());
    sd = decideRelayStart("  wss://relay.example.com/ws ");
    check(sd.dial && !sd.throwInvalid &&
          sd.validatedUrl == "wss://relay.example.com/ws");
    check(relayConnectingState("u").statusText ==
          "Connecting to internet relay…");
    check(relayConnectingState("u").active &&
          !relayConnectingState("u").connected);
    check(relayConnectedState("u").connected &&
          relayConnectedState("u").statusText ==
              "Connected via encrypted WSS relay");
    check(relayDisconnectedState("u").statusText == "Disconnected" &&
          !relayDisconnectedState("u").active);
    check(RelayConnectionState{}.statusText == "Off");
    check(relayOffForScopeState(AccessScope::Loopback).statusText ==
          std::string("Off (") +
              mcp_relay::accessScopeLabel(AccessScope::Loopback) + ")");
    check(relayBearerHeaderValue("tok") == "Bearer tok");
    check(relayHelloFrame("2025-03-26") ==
          "{\"type\":\"linkpoint_ready\",\"protocolVersion\":"
          "\"2025-03-26\"}");
    check(relayHelloFrame("x").find("Bearer") == std::string::npos);

    // Relay open/message/close decisions.
    RelayOpenDecision od = decideRelayOpen(true);
    check(od.closeSocket && std::string(od.closeReason) == "Service stopped" &&
          !od.sendHello && !od.publishConnected);
    od = decideRelayOpen(false);
    check(!od.closeSocket && od.resetReconnectAttempt && od.sendHello &&
          od.publishConnected);
    check(decideRelayReply(true, mcp_relay::RelayOutcome::ReplyText,
                           false) == RelayReplyAction::Drop);
    check(decideRelayReply(false, mcp_relay::RelayOutcome::ReplyText,
                           false) == RelayReplyAction::SendReply);
    check(decideRelayReply(false, mcp_relay::RelayOutcome::Rejected,
                           true) == RelayReplyAction::SendError);
    check(decideRelayReply(false, mcp_relay::RelayOutcome::Rejected,
                           false) == RelayReplyAction::SendNothing);
    check(decideRelayReply(false, mcp_relay::RelayOutcome::NoReply,
                           false) == RelayReplyAction::SendNothing);

    // Backoff exact sequence incl. cap quirk.
    check(nextReconnectAttempt(0) == 1 && nextReconnectAttempt(4) == 5);
    check(nextReconnectAttempt(5) == 5 && nextReconnectAttempt(99) == 5);
    check(reconnectDelaySec(1) == 2 && reconnectDelaySec(2) == 2);
    check(reconnectDelaySec(3) == 4 && reconnectDelaySec(4) == 8);
    check(reconnectDelaySec(5) == 16 && reconnectDelaySec(6) == 16);
    RelayReconnectDecision rd =
        decideScheduleReconnect(true, 0, "u", "x");
    check(!rd.schedule);
    rd = decideScheduleReconnect(false, 0, "u", relayClosingStatus(1001));
    check(rd.schedule && rd.attempt == 1 && rd.delaySec == 2 &&
          rd.state.statusText == "Relay closed (1001) · retry in 2s" &&
          rd.state.active && !rd.state.connected);
    rd = decideScheduleReconnect(false, 5, "u", "Reconnecting (HTTP 503)…");
    check(rd.attempt == 5 && rd.delaySec == 16 &&
          rd.state.statusText ==
              "Reconnecting (HTTP 503)… · retry in 16s");
    check(relayFailureCodeMessage(true, 401, "IOException") == "HTTP 401");
    check(relayFailureCodeMessage(false, 0, "IOException") ==
          "IOException");
    check(relayFailureCodeMessage(false, 0, "") == "Network error");
    check(relayFailureStatus("HTTP 401") == "Reconnecting (HTTP 401)…");
    RelayClosePlan cp = decideRelayClose(true);
    check(!cp.proceed && !cp.publishDisconnected);
    cp = decideRelayClose(false);
    check(cp.proceed && cp.shutdownRetryScheduler &&
          cp.shutdownWorkerPool && cp.publishDisconnected &&
          std::string(cp.socketCloseReason) == "Stopped");

    // Bridge service residual.
    check(std::string(kExtraScope) == "mcp_scope" &&
          std::string(kExtraPublicUrl) == "mcp_public_url" &&
          std::string(kExtraRelayUrl) == "mcp_relay_url");
    check(std::string(kExtraEnabled) == "mcp_enabled" &&
          std::string(kExtraLanEnabled) == "mcp_lan_enabled" &&
          std::string(kExtraPort) == "mcp_port");
    check(std::string(kMcpChannelName) == "MCP Agent Server" &&
          std::string(kMcpChannelId) == "mcp_bridge");
    RunningStatus rs = runningStatusDefaults("http://127.0.0.1:8765/mcp",
                                             false, 8765);
    check(rs.scope == AccessScope::Loopback &&
          rs.localLoopbackUrl == rs.endpointUrl &&
          rs.publicEndpointUrl.empty() && rs.relayUrl.empty());
    rs = runningStatusDefaults("e", true, 1);
    check(rs.scope == AccessScope::Lan);
    AccessScope parsed = AccessScope::Loopback;
    check(parseAccessScope("INTERNET_RELAY", parsed) &&
          parsed == AccessScope::InternetRelay);
    check(!parseAccessScope("internet_relay", parsed));
    check(resolveAccessScope(true, "LAN", true, false,
                             AccessScope::Loopback) == AccessScope::Lan);
    check(resolveAccessScope(true, "bogus", true, true,
                             AccessScope::Loopback) == AccessScope::Lan);
    check(resolveAccessScope(true, "bogus", false, false,
                             AccessScope::RemotePublic) ==
          AccessScope::RemotePublic);
    check(resolveAccessScope(false, "", true, false,
                             AccessScope::Lan) == AccessScope::Loopback);
    check(scopeLanFlag(AccessScope::Lan) &&
          scopeLanFlag(AccessScope::RemotePublic) &&
          !scopeLanFlag(AccessScope::Loopback) &&
          !scopeLanFlag(AccessScope::InternetRelay));
    ServicePersistPlan pp = servicePersistPlan(true, false);
    check(pp.persistScope && pp.persistPort && pp.persistPublicUrl &&
          !pp.persistRelayUrl && pp.persistEnabledTrue);
    check(serviceStartingText(AccessScope::InternetRelay) ==
          std::string("Starting MCP server (") +
              mcp_relay::accessScopeLabel(AccessScope::InternetRelay) +
              ")...");

    ServiceBindPlan bp =
        planServiceBind(AccessScope::Loopback, "", "");
    check(bp.ok && bp.advertisedHost == "127.0.0.1" &&
          bp.bindAddress == "127.0.0.1" && !bp.startRelay &&
          bp.publishRelayOff);
    bp = planServiceBind(AccessScope::Lan, "", "192.168.1.5");
    check(bp.ok && bp.advertisedHost == "192.168.1.5" &&
          bp.bindAddress == "0.0.0.0" && bp.needsLanAddress);
    bp = planServiceBind(AccessScope::Lan, "", "");
    check(!bp.ok && bp.error.find("Device Only / WSS Relay") !=
                        std::string::npos);
    bp = planServiceBind(AccessScope::RemotePublic,
                         "https://mcp.example.com", "");
    check(bp.ok && bp.advertisedHost == "127.0.0.1" &&
          bp.bindAddress == "0.0.0.0" && bp.lanAddressOptional &&
          bp.validatedPublicUrl == "https://mcp.example.com/mcp" &&
          bp.allowedPublicHosts.size() == 1 &&
          bp.allowedPublicHosts[0] == "mcp.example.com");
    bp = planServiceBind(AccessScope::RemotePublic, "  ", "10.0.0.9");
    check(bp.ok && bp.validatedPublicUrl.empty() &&
          bp.allowedPublicHosts.empty() && bp.advertisedHost == "10.0.0.9");
    bp = planServiceBind(AccessScope::RemotePublic,
                         "https://169.254.169.254/latest", "10.0.0.9");
    check(!bp.ok && !bp.error.empty());
    bp = planServiceBind(AccessScope::Lan, "https://bad.example", "10.0.0.9");
    check(bp.ok && bp.validatedPublicUrl.empty()); // not validated
    bp = planServiceBind(AccessScope::InternetRelay, "", "");
    check(bp.ok && bp.startRelay && !bp.publishRelayOff &&
          bp.bindAddress == "127.0.0.1");
    check(relayNotificationText("Connected") ==
          "Internet Relay · Connected");
    check(shouldUpdateRelayNotification(true) &&
          !shouldUpdateRelayNotification(false));
    check(reportedRelayUrl("  wss://r.example/ws ") ==
          "wss://r.example/ws");
    check(localLoopbackUrl("192.168.1.5", 8765) ==
          "http://192.168.1.5:8765/mcp");
    check(serviceModeLabel(AccessScope::Loopback, "e", "") ==
          "Device only · e");
    check(serviceModeLabel(AccessScope::Lan, "e", "") ==
          "Wi-Fi / LAN · e");
    check(serviceModeLabel(AccessScope::RemotePublic, "e", "") ==
          "Internet Tunnel · e");
    check(serviceModeLabel(AccessScope::InternetRelay, "e", "") ==
          "Internet WSS Relay · Connecting");
    check(serviceModeLabel(AccessScope::InternetRelay, "e", "wss://r") ==
          "Internet WSS Relay · wss://r");
    check(serviceFailureMessage("") == "Could not start MCP server");
    check(serviceFailureMessage("boom") == "boom");
    check(publishStoppedOnDestroy(RuntimeStatusKind::Running));
    check(!publishStoppedOnDestroy(RuntimeStatusKind::Failed));

    // ViewerHost residual.
    check(clampMcpPort(80) == 1024 && clampMcpPort(70000) == 65535 &&
          clampMcpPort(8765) == 8765);
    McpEnablePlan ep = planSetMcpEnabled(true);
    check(ep.startService && !ep.stopService && ep.includeScopeExtra &&
          ep.includePublicUrlExtra && ep.includeRelayUrlExtra);
    ep = planSetMcpEnabled(false);
    check(ep.stopService && ep.publishStopped && ep.resetRelayState);
    check(restartOnScopeChange(RuntimeStatusKind::Running) &&
          !restartOnScopeChange(RuntimeStatusKind::Stopped));
    check(restartOnPublicUrlChange(RuntimeStatusKind::Running,
                                   AccessScope::RemotePublic));
    check(!restartOnPublicUrlChange(RuntimeStatusKind::Running,
                                    AccessScope::Lan));
    check(restartOnRelayUrlChange(RuntimeStatusKind::Running,
                                  AccessScope::InternetRelay));
    check(!restartOnRelayUrlChange(RuntimeStatusKind::Starting,
                                   AccessScope::InternetRelay));
    check(scopeForLanToggle(true) == AccessScope::Lan &&
          scopeForLanToggle(false) == AccessScope::Loopback);

    AppNavigationState nav;
    check(nav.activeTab == "CHAT" && nav.activeWorldTool == "NONE" &&
          nav.activeStartupOverlay == "NONE" && !nav.zenMode);
    NavigationRequest nr;
    nr.tab = " world ";
    nr.moreScreen = "settings";
    nr.hasZenMode = true;
    nr.zenMode = true;
    requestAppNavigation(nav, 42, nr);
    check(nav.activeTab == "WORLD" && nav.pendingTab == "WORLD" &&
          nav.pendingTabId == 42 && nav.activeMoreScreen == "SETTINGS" &&
          nav.zenMode && nav.hasPendingZen && nav.pendingZen);
    NavigationRequest clear;
    clear.clearMoreScreen = true;
    clear.moreScreen = "DIAGNOSTICS"; // clear wins
    requestAppNavigation(nav, 43, clear);
    check(nav.activeMoreScreen.empty() && nav.hasPendingMore &&
          nav.pendingMore.empty() && nav.pendingMoreId == 43);
    NavigationRequest blank;
    blank.tab = "  ";
    requestAppNavigation(nav, 44, blank);
    check(nav.activeTab == "WORLD" && nav.pendingTabId == 42);
    check(consumePending(42, true, 42) && !consumePending(42, true, 41) &&
          !consumePending(42, false, 42));
    check(shouldMergeTeleportHistory(1) && !shouldMergeTeleportHistory(0));
    check(planHistoryTeleport(false, true) ==
          HistoryTeleportPlan::Ignore);
    check(planHistoryTeleport(true, true) == HistoryTeleportPlan::Entry);
    check(planHistoryTeleport(true, false) ==
          HistoryTeleportPlan::Coordinates);

    // Test runner.
    check(std::string(testStatusName(TestStatus::Pass)) == "PASS" &&
          std::string(testStatusName(TestStatus::Skip)) == "SKIP");
    check(normalizeSuiteKey("  Security ") == "security");
    check(normalizeSuiteKey("") == "all" &&
          normalizeSuiteKey("  ") == "all");
    check(planTestCases("all", false).size() == 12);
    check(planTestCases("all", true).size() == 13);
    check(planTestCases("security", false).size() == 3);
    check(planTestCases("shaders", false).size() == 3);
    check(planTestCases("renderer", false).size() == 3);
    check(planTestCases("networking", true).size() == 2);
    check(planTestCases("bogus", true).empty());
    check(planTestCases("all", false)[0].name ==
          std::string("bearer_token_entropy"));
    TestSuiteReport rep = summarizeTestReport(
        "bogus", -5, std::vector<TestCaseResult>{});
    check(rep.allPassed() && rep.durationMs == 0 &&
          rep.passedCount == 0);
    rep = summarizeTestReport(
        "all", 9,
        std::vector<TestCaseResult>{
            {"security", "a", TestStatus::Pass, 1, "ok"},
            {"session", "b", TestStatus::Skip, 0, "off"},
            {"storage", "c", TestStatus::Fail, 2, "bad \"x\""}});
    check(rep.passedCount == 1 && rep.failedCount == 1 &&
          rep.skippedCount == 1 && !rep.allPassed());
    const std::string rj = testReportJson(rep);
    check(rj.find("\"suite\":\"all\",\"allPassed\":false") == 1);
    check(rj.find("\"status\":\"SKIP\"") != std::string::npos);
    check(rj.find("bad \\\"x\\\"") != std::string::npos);
    check(testCaseFailureDetails("IOException", "disk") ==
          "IOException: disk");
    check(testCaseFailureDetails("IOException", "") ==
          "IOException: unexpected failure");
    check(testCaseDurationMs(10, 4) == 0 && testCaseDurationMs(4, 10) == 6);
    check(bearerTokenVerdict(22) == TestStatus::Pass &&
          bearerTokenVerdict(21) == TestStatus::Fail);
    check(confirmationFloorVerdict(mcp_relay::ToolPermission::Ask) ==
          TestStatus::Pass);
    check(confirmationFloorVerdict(mcp_relay::ToolPermission::Allow) ==
          TestStatus::Fail);
    check(urlGuardCasePasses());
    check(cacheQuotaVerdict(512, 0) == TestStatus::Pass &&
          cacheQuotaVerdict(0, 0) == TestStatus::Fail &&
          cacheQuotaVerdict(512, -1) == TestStatus::Fail);
    check(shaderCompilationVerdict(0) == TestStatus::Pass &&
          shaderCompilationVerdict(1) == TestStatus::Fail);
    check(liveRenderStatsVerdict(false, 5, 1) == TestStatus::Skip);
    check(liveRenderStatsVerdict(true, 5, 5) == TestStatus::Pass);
    check(liveRenderStatsVerdict(true, 6, 5) == TestStatus::Fail);
    check(liveRenderStatsVerdict(true, 6, 0) == TestStatus::Pass);
    check(navigationWalkTabs().size() == 6 &&
          navigationWalkOverlays().size() == 4 &&
          kNavigationStepDelayMs == 40);
    check(liveSessionVerdict(false, false, 0, 0) == TestStatus::Skip);
    check(liveSessionVerdict(true, true, 128, 64) == TestStatus::Pass);
    check(liveSessionVerdict(true, true, 257, 64) == TestStatus::Fail);
    check(liveSessionVerdict(true, false, 128, 64) == TestStatus::Fail);
    check(networkingVerdict(true) == TestStatus::Fail &&
          networkingVerdict(false) == TestStatus::Pass);
    check(gridProbeVerdict("") == TestStatus::Pass &&
          gridProbeVerdict("down") == TestStatus::Fail);

    // Session bridge surface.
    check(newBridgeTools().size() == 13 &&
          newBridgeResources().size() == 3);
    check(std::string(newBridgeTools()[0]) == "get_app_state" &&
          std::string(newBridgeTools()[12]) ==
              "wear_or_detach_inventory");
    check(kDiagnosticsDefaultBreadcrumbs &&
          !kDiagnosticsDefaultMeshScan);
    TestSuiteArgs ta = resolveTestSuiteArgs("", false, true, false, false);
    check(ta.suite == "all" && !ta.includeNetworkProbe &&
          ta.restoreOriginalRoute);
    ta = resolveTestSuiteArgs(" security ", true, true, true, false);
    check(ta.suite == "security" && ta.includeNetworkProbe &&
          !ta.restoreOriginalRoute);
    check(stopMovementZeroesSession(true) &&
          !stopMovementZeroesSession(false));
    std::string shapeErr;
    check(std::string(rezPrimShapeError("cone", shapeErr)) ==
          "Unsupported shape 'cone'. Use box, sphere, cylinder, "
          "prism, or torus.");

    NavigateDecision nd =
        decideNavigateApp("chat", "", "", false, false, "");
    check(nd.ok && nd.request.tab == "CHAT");
    nd = decideNavigateApp("", "settings", "", false, false, "");
    check(nd.ok && nd.request.tab == "MORE" &&
          nd.request.moreScreen == "SETTINGS");
    nd = decideNavigateApp("", "NONE", "", false, false, "");
    check(nd.ok && nd.request.clearMoreScreen &&
          nd.request.tab == "MORE"); // exact quirk
    nd = decideNavigateApp("bogus", "", "", false, false, "");
    check(!nd.ok && nd.error ==
                        "Unknown tab 'BOGUS'. Use one of: CHAT, PEOPLE, "
                        "RADAR, MAP, WORLD, MORE");
    nd = decideNavigateApp("", "", "", false, false, "bogus");
    check(!nd.ok && nd.error.find("Unknown startupOverlay 'BOGUS'") == 0);
    nd = decideNavigateApp("", "", "build", true, true, "mcp_agent");
    check(nd.ok && nd.request.worldTool == "BUILD" &&
          nd.request.hasZenMode && nd.request.zenMode &&
          nd.request.startupOverlay == "MCP_AGENT");

    check(manageSessionActions().size() == 6);
    check(manageSessionUnsupported("x").find(
              "Unsupported manage_session action 'x'") == 0);
    check(kLocalGridPollAttempts == 15 && kLocalGridPollDelayMs == 100);
    check(savedAccountMatches("", "", "Any One", "agni"));
    check(savedAccountMatches("any one", "AGNI", "Any One", "agni"));
    check(!savedAccountMatches("Other", "", "Any One", "agni"));
    LoginPlan lp = planLoginSaved(false, true, true, "A B", true, "SL");
    check(!lp.ok && lp.error.find("Already connected") == 0);
    lp = planLoginSaved(true, false, true, "A B", true, "SL");
    check(!lp.ok &&
          lp.error == "No saved account found matching criteria.");
    lp = planLoginSaved(true, true, false, "A B", true, "SL");
    check(!lp.ok && lp.error.find("Credential Manager") !=
                        std::string::npos);
    lp = planLoginSaved(true, true, true, "A B", false, "Second Life");
    check(!lp.ok && lp.error.find("LoginScreen for 'Second Life'") !=
                        std::string::npos);
    lp = planLoginSaved(true, true, true, "A B", true, "SL");
    check(lp.ok && lp.remember && lp.savePassword &&
          lp.mfaToken.empty() && lp.tosAccepted);
    lp = planLoginCredentials(true, " ", true, true, "SL");
    check(!lp.ok && lp.error == "Missing 'residentName'.");
    lp = planLoginCredentials(true, "A B", false, true, "SL");
    check(!lp.ok && lp.error == "Missing 'password'.");
    lp = planLoginCredentials(true, "A B", true, true, "SL");
    check(lp.ok && !lp.savePassword && lp.remember);
    check(switchAltError(false, true, "agni") ==
          "No matching saved account profile found.");
    check(switchAltError(true, false, "agni").find("'agni'") !=
          std::string::npos);
    check(switchAltError(true, true, "agni").empty());
    check(logoutResultText(true) == "Already disconnected." &&
          logoutResultText(false) == "Logout initiated.");

    check(viewerSettingFields().size() == 12);
    check(resolveRenderBackend("PBR") ==
          RenderBackendChoice::Filament);
    check(resolveRenderBackend("lumiya") ==
          RenderBackendChoice::OpenGlEs);
    check(resolveRenderBackend("opengles") ==
          RenderBackendChoice::OpenGlEs);
    check(resolveRenderBackend("vulkan") == RenderBackendChoice::Unknown);
    check(renderBackendError("vulkan") ==
          "Unknown renderBackend 'vulkan'. Use 'filament' or "
          "'opengl_es'.");
    check(graphicsPresetError("max").find(
              "low, medium, high, ultra, or recommended") !=
          std::string::npos);
    check(clampDrawDistanceMeters(16) == 32.0 &&
          clampDrawDistanceMeters(999) == 512.0 &&
          clampDrawDistanceMeters(128) == 128.0);
    check(settingsAppliedText({}) ==
          "No recognized setting fields were supplied.");
    check(settingsAppliedText({"a=1", "b=true"}) ==
          "Updated settings: a=1, b=true");

    check(kCaptureDefaultIncludeScene && kCaptureDefaultIncludeSnapshot &&
          !kCaptureDefaultResolveMissingNames);
    check(truncateSceneMarkdown(std::string(16001, 'x')).size() == 16000);
    check(captureHasImage(true, true, 10) &&
          !captureHasImage(false, true, 10) &&
          !captureHasImage(true, true, 0) &&
          !captureHasImage(true, false, 10));

    AssertExpectations exp;
    AssertActual act;
    act.connectionState = "CONNECTED";
    act.tab = "WORLD";
    act.moreScreen = "NONE";
    act.regionName = "Ahern Sandbox";
    act.renderBackendLabel = "Filament";
    act.renderBackendKey = "filament";
    act.renderBackendName = "FILAMENT";
    check(assertAppStateFailures(exp, act).empty());
    exp.connectionState = "connected";
    exp.regionContains = "ahern";
    exp.renderBackend = "FILAMENT";
    check(assertAppStateFailures(exp, act).empty());
    exp.tab = "CHAT";
    exp.moreScreen = "SETTINGS";
    exp.requireZeroShaderErrors = true;
    act.failedShaderNames = {"sky", "water"};
    exp.requireNoActiveRecoveryError = true;
    act.hasRecoveryError = true;
    act.recoveryCode = "NET";
    act.recoveryMessage = "down";
    const std::vector<std::string> fails =
        assertAppStateFailures(exp, act);
    check(fails.size() == 4);
    check(fails[0] == "Expected activeTab=CHAT but was WORLD");
    check(fails[2].find("Found 2 failed shader(s): sky, water") == 0);
    check(fails[3] == "Active recovery error [NET]: down");

    check(clampMovementDurationMs(1) == 50 &&
          clampMovementDurationMs(9999) == 3000 &&
          clampMovementDurationMs(500) == 500);
    MovementVector mv = resolveMovement("forward", false);
    check(mv.ok && mv.forward == 1 && !mv.fly);
    mv = resolveMovement("backward", true);
    check(mv.forward == -1 && mv.fly);
    mv = resolveMovement("strafe_left", false);
    check(mv.strafe == 1);
    mv = resolveMovement("right", false);
    check(mv.strafe == -1);
    mv = resolveMovement("ascend", false);
    check(mv.up == 1 && mv.fly);
    mv = resolveMovement("descend", true);
    check(mv.up == -1 && mv.fly);
    mv = resolveMovement("turn_left", false);
    check(mv.turn == 1);
    mv = resolveMovement("fly_off", true);
    check(mv.ok && !mv.fly && !movementIsTimed(true, mv));
    mv = resolveMovement("stop", true);
    check(mv.ok && mv.stop);
    mv = resolveMovement("jump", false);
    check(!mv.ok && mv.error.find("Unsupported action 'jump'") == 0);
    mv = resolveMovement("forward", false);
    check(movementIsTimed(true, mv) && !movementIsTimed(false, mv));

    check(teleportHistoryActions().size() == 5);
    check(teleportHistoryUnsupported("x").find(
              "Use list, back, forward, home, or teleport_recent") !=
          std::string::npos);
    check(teleportHomeBlocked(false, false) &&
          !teleportHomeBlocked(true, false) &&
          !teleportHomeBlocked(false, true));
    check(socialModes().size() == 3 &&
          socialUnsupported("x") ==
              "Unsupported social mode 'x'. Use im, group_chat, or "
              "presence.");
    check(prepareSocialMessage("  hi  ") == "hi");
    check(prepareSocialMessage(std::string(2000, 'x')).size() == 1024);
    check(presenceUnknownError("dnd") ==
          "Unknown presence 'dnd'. Use online, away, or busy.");
    check(wearActions().size() == 3 && kWearOutfitDefaultReplace);
    check(wearUnsupported("x") ==
          "Unsupported action 'x'. Use wear_item, detach_item, or "
          "wear_outfit.");

    check(appStateJsonKeys().size() == 20);
    check(renderStatsJsonKeys().size() == 25);
    check(appDiagnosticsJsonKeys().size() == 13);
    check(kDiagnosticsTelemetryCap == 15 &&
          kDiagnosticsBreadcrumbCap == 25);
    check(savedAccountsJsonKeys().size() == 3 &&
          savedAccountEntryKeys().size() == 6);
    check(std::string(savedAccountEntryKeys()[5]) ==
          "hasSavedPassword");
    return r;
}

} // namespace linkpoint::mcp_app_shell
