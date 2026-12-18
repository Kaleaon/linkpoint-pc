// NetworkRecoveryPolicy.h — Windows mirror of Android PR72
// (merge cd1ee0163fa9bc6feb4cdfcaac0071a13b852eda) "Recover mobile
// network handovers, persist disconnect feedback, and make
// login/teleport flows cancellable", mirror cycle 424.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no HTTP.
// Desktop translation, not an Android copy: the connectivity source
// on Windows is NetworkInformation / adapter identity (a stable
// adapter/interface handle) instead of Android's networkHandle, the
// recovery banner is a desktop InfoBar-style strip above the main
// content in every shell, cancel is a mouse/keyboard button beside
// the disabled Connecting button (Esc may route to the same action),
// and Android testTags become WinUI AutomationIds. The WinUI shell
// has no live session/login surface yet, so this pins the shared
// contract for that surface; no live wiring is claimed.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "AsciiStringUtils.h"

namespace linkpoint::network_recovery {

// --- Connection state -------------------------------------------------------

enum class ConnectionState {
    Disconnected,
    Connecting,
    Connected,
    Reconnecting, // new in PR72, between Connected and LoggingOut
    LoggingOut,
};

enum class RootSurface { Login,
                         Connecting,
                         Main };

// DISCONNECTED -> login; CONNECTING/LOGGING_OUT -> connecting screen
// (with Cancel); CONNECTED and RECONNECTING keep the main surface
// mounted (scene/chat survive a handover).
inline RootSurface rootSurface(ConnectionState s) {
    switch (s) {
    case ConnectionState::Disconnected:
        return RootSurface::Login;
    case ConnectionState::Connecting:
    case ConnectionState::LoggingOut:
        return RootSurface::Connecting;
    case ConnectionState::Connected:
    case ConnectionState::Reconnecting:
        return RootSurface::Main;
    }
    return RootSurface::Login;
}

inline std::string regionTitleFallback(ConnectionState s) {
    switch (s) {
    case ConnectionState::Connected:
        return "\xE2\x80\x94"; // —
    case ConnectionState::Reconnecting:
        return "Reconnecting\xE2\x80\xA6";
    default:
        return "Connecting\xE2\x80\xA6";
    }
}

// Voice/media foreground-service activity is maintained while
// CONNECTED or RECONNECTING.
inline bool serviceActive(ConnectionState s) {
    return s == ConnectionState::Connected || s == ConnectionState::Reconnecting;
}

// A teleport destination arriving while CONNECTING, CONNECTED or
// RECONNECTING is queued as a prompt (PR72 adds RECONNECTING).
inline bool teleportPromptQueued(ConnectionState s) {
    return s == ConnectionState::Connecting || s == ConnectionState::Connected ||
           s == ConnectionState::Reconnecting;
}

// --- Network monitor: online + generation -----------------------------------
// Generation increments on offline->online restoration and on a
// seamless handover; going offline and redundant online sets do not.

struct NetworkMonitor {
    bool online = true;
    std::int64_t generation = 0;

    void setOnlineStatus(bool value) {
        const bool was = online;
        online = value;
        if (!was && value) ++generation;
    }
    void notifyNetworkHandover() {
        online = true;
        ++generation;
    }
};

// --- Connectivity snapshot tracker ------------------------------------------
// Pure transition helper behind the platform callback. `handle` is
// the desktop adapter/interface identity (Android: networkHandle).
// A different handle while online is a seamless handover; a stale
// offline callback from an abandoned interface must not mark the
// active interface offline.

struct ConnectivityTracker {
    NetworkMonitor monitor;
    std::optional<std::int64_t> activeHandle;

    void onSnapshot(std::optional<std::int64_t> handle, bool online) {
        if (!online) {
            const bool matchesActive =
                !handle || !activeHandle || *activeHandle == *handle;
            if (matchesActive) activeHandle.reset();
            if (matchesActive) monitor.setOnlineStatus(false);
            return;
        }
        const std::optional<std::int64_t> prev = activeHandle;
        if (handle) activeHandle = handle;
        const bool switched = prev && handle && *prev != *handle;
        if (switched) {
            monitor.notifyNetworkHandover();
        } else {
            monitor.setOnlineStatus(true);
        }
    }
    // Platform reports no usable network at all.
    void onUnavailable() {
        activeHandle.reset();
        monitor.setOnlineStatus(false);
    }
};

// --- Handover reaction --------------------------------------------------------
// On a generation increase while online and CONNECTED/RECONNECTING,
// enqueue a transport rebind. Any other observation (offline, wrong
// state, non-increase) just re-baselines lastGeneration — including
// an increase seen while offline, which is consumed, not deferred.

struct HandoverDecision {
    bool enqueueRebind = false;
    std::int64_t lastGeneration = 0;
};

inline constexpr const char* kRebindCategory = "network";
inline constexpr const char* kRebindCode = "TRANSPORT_REBIND";
inline constexpr const char* kHandoverRebindDescription =
    "Reconnecting to region after network switch";
inline constexpr const char* kManualRebindDescription =
    "Reconnecting to region simulator";

inline HandoverDecision onGenerationObserved(std::int64_t lastGeneration,
                                             std::int64_t generation,
                                             bool online,
                                             ConnectionState state) {
    HandoverDecision d;
    d.lastGeneration = generation;
    d.enqueueRebind = generation > lastGeneration && online &&
                      (state == ConnectionState::Connected ||
                       state == ConnectionState::Reconnecting);
    return d;
}

// Manual retry (banner/modal Retry): clear the active error, process
// the retry queue, and additionally enqueue a rebind when CONNECTED
// or RECONNECTING.
inline bool manualRetryEnqueuesRebind(ConnectionState s) {
    return s == ConnectionState::Reconnecting || s == ConnectionState::Connected;
}

// --- Disconnect notice --------------------------------------------------------
// Persisted across the drop back to the login screen; recorded only
// for unexpected disconnects (never user-initiated logout/cancel).

struct DisconnectNotice {
    std::string reason;
    std::optional<std::string> regionName;
    std::int64_t timestampMs = 0;

    std::string formattedDetail() const {
        std::string clean = ascii::trim(reason, ascii::kExtendedAsciiWhitespace);
        if (clean.empty()) clean = "The simulator stopped responding";
        while (!clean.empty() && clean.back() == '.') clean.pop_back();
        std::optional<std::string> region;
        if (regionName) {
            std::string r = ascii::trim(*regionName, ascii::kExtendedAsciiWhitespace);
            if (!r.empty()) region = r;
        }
        if (region && !ascii::containsIgnoreCase(clean, *region)) {
            return clean + " in " + *region + ".";
        }
        return clean + ".";
    }
};

// Region shown on the notice: current region name, else the last
// known non-blank region name.
inline std::optional<std::string> noticeRegion(
    const std::optional<std::string>& currentRegion,
    const std::optional<std::string>& lastKnownRegion) {
    if (currentRegion) return currentRegion;
    return lastKnownRegion;
}

inline bool recordDisconnectNotice(bool userInitiatedLogout) {
    return !userInitiatedLogout;
}

// The notice clears on: reaching CONNECTED, starting a login,
// logout, and explicit dismiss. It survives the DISCONNECTED
// transition itself (that is the point).
enum class NoticeClearEvent { Connected,
                              LoginStarted,
                              Logout,
                              Dismissed,
                              Disconnected };
inline bool clearsNotice(NoticeClearEvent e) {
    return e != NoticeClearEvent::Disconnected;
}

// On DISCONNECTED the host also clears the active recovery error and
// stops the background service, and resets userInitiatedLogout.
inline constexpr const char* kLoginDisconnectTitle = "Session disconnected";
inline constexpr const char* kLoginDisconnectDismiss = "Dismiss alert";
inline constexpr const char* kReconnectGeneric = "Reconnect";
inline std::string reconnectLabel(const std::optional<std::string>& region) {
    if (region && !ascii::trim(*region, ascii::kExtendedAsciiWhitespace).empty())
        return "Reconnect to " + *region;
    return kReconnectGeneric;
}
// Reconnect is enabled only when not already working and the form
// can submit (name non-blank, password non-empty, ToS accepted);
// it logs in with start location "last".
inline bool reconnectEnabled(bool working, const std::string& name,
                             const std::string& password, bool tosAccepted) {
    return !working && !ascii::trim(name, ascii::kExtendedAsciiWhitespace).empty() &&
           !password.empty() && tosAccepted;
}
inline constexpr const char* kReconnectStartLocation = "last";

// AutomationIds (desktop translation of the Android testTags).
inline constexpr const char* kIdDisconnectBanner = "login_disconnect_banner";
inline constexpr const char* kIdDisconnectDismiss = "login_disconnect_dismiss";
inline constexpr const char* kIdDisconnectReconnect = "login_disconnect_reconnect";
inline constexpr const char* kIdLoginCancel = "login_cancel_button";
inline constexpr const char* kIdConnectingCancel = "connecting_cancel_button";
inline constexpr const char* kIdRecoveryBanner = "error_recovery_banner";
inline constexpr const char* kIdRecoveryRetry = "error_recovery_retry_button";

// --- Cancellable login ---------------------------------------------------------
// Starting a login cancels any previous login job, clears the
// disconnect notice and the user-initiated-logout flag, and sets
// Working. Cancellation returns the UI to Idle and rethrows; the
// job slot clears only if it still holds this job.

struct LoginCancelPlan {
    bool cancelJob = true;
    bool uiToIdle = true;
    bool cancelConnection = false;  // only CONNECTING / LOGGING_OUT
    bool markUserInitiated = false; // suppresses the disconnect notice
    bool stopService = false;
};

inline LoginCancelPlan cancelLoginPlan(ConnectionState s) {
    LoginCancelPlan p;
    if (s == ConnectionState::Connecting || s == ConnectionState::LoggingOut) {
        p.cancelConnection = true;
        p.markUserInitiated = true;
        p.stopService = true;
    }
    return p;
}

// Login HTTP bounds: 20 s per step (was 60 s), 45 s overall across
// at most 4 indeterminate redirects; an overall timeout surfaces as
// an IOException "Login timed out after <overall/1000>s", never as a
// cancellation. Indeterminate: follow next_url, options =
// next_options or the defaults when empty; exhausting the redirects
// fails "The grid kept redirecting the login."
inline constexpr std::int64_t kLoginStepTimeoutMs = 20000;
inline constexpr std::int64_t kLoginOverallTimeoutMs = 45000;
inline constexpr int kLoginMaxRedirectSteps = 4;
inline std::string loginTimeoutMessage(std::int64_t overallMs) {
    return "Login timed out after " + std::to_string(overallMs / 1000) + "s";
}

// Cancellable HTTP transport contract (both Android stacks): cancel
// aborts the in-flight call immediately (OkHttp Call.cancel; the
// URLConnection stack closes the raw socket and disconnects off the
// cancelling thread because disconnect() can block until read
// timeout); a late response/failure after cancellation is dropped,
// never delivered. Only http/https URLs are supported.
inline bool httpSchemeSupported(const std::string& scheme) {
    return scheme == "https" || scheme == "http";
}
inline bool deliverHttpResult(bool callerActive) {
    return callerActive;
}

// --- Circuit rebind --------------------------------------------------------------
// Replaces the UDP socket in place (fresh socket, 500 ms receive
// timeout): sequence, pending reliable packets, toAck and seen sets
// are preserved; unacked reliable packets retransmit immediately
// with their original sequence numbers and a refreshed sent-at. A
// send that fails on the old socket retries once on the new socket
// if it was swapped mid-send. Closed circuit: rebind fails.
inline constexpr std::int64_t kCircuitReceiveTimeoutMs = 500;

struct CircuitRebindPlan {
    bool ok = false;
    bool preserveSequence = true;
    bool preservePending = true;
    bool retransmitUnacked = false;
};
inline CircuitRebindPlan circuitRebindPlan(bool closed) {
    CircuitRebindPlan p;
    p.ok = !closed;
    p.retransmitUnacked = !closed;
    return p;
}
inline bool sendRetryOnNewSocket(bool closed, bool socketSwapped) {
    return !closed && socketSwapped;
}

// StartPingCheck payload: u8 pingId (masked), u32 little-endian
// oldestUnacked (masked); unreliable.
inline std::array<std::uint8_t, 5> startPingCheckPayload(std::int64_t pingId,
                                                         std::int64_t oldestUnacked) {
    const std::uint32_t oldest =
        static_cast<std::uint32_t>(oldestUnacked & 0xFFFFFFFFLL);
    return {static_cast<std::uint8_t>(pingId & 0xFF),
            static_cast<std::uint8_t>(oldest & 0xFF),
            static_cast<std::uint8_t>((oldest >> 8) & 0xFF),
            static_cast<std::uint8_t>((oldest >> 16) & 0xFF),
            static_cast<std::uint8_t>((oldest >> 24) & 0xFF)};
}

// --- Transport rebind (session level) ---------------------------------------------
// Only CONNECTED/RECONNECTING with a root circuit whose rebind
// succeeds; otherwise nothing is sent and the result is false.
// Root: UseCircuitCode(code), AgentUpdate, StartPingCheck(++pingSeq).
// Each child that rebinds: UseCircuitCode(childCode),
// AgentUpdate(position, controlFlags, bodyYaw), StartPingCheck.
// Then caps restart from the seed with the environment preserved.
// Scene, heightmap and chat are untouched. A child rebind failure
// does not fail the whole rebind.

struct RebindPlan {
    bool proceed = false;
    std::int64_t circuitCode = 0;
    std::array<float, 3> position{128.f, 128.f, 30.f};
    bool restartCapsPreservingEnvironment = false;
};

inline RebindPlan rebindActiveTransportPlan(
    ConnectionState state, bool hasRootCircuit, bool rootRebindOk,
    std::int64_t currentCircuitCode, std::int64_t loginCircuitCode,
    const std::optional<std::array<float, 3>>& regionPosition,
    const std::string& seedCapability) {
    RebindPlan p;
    if (state != ConnectionState::Connected && state != ConnectionState::Reconnecting)
        return p;
    if (!hasRootCircuit || !rootRebindOk) return p;
    p.proceed = true;
    p.circuitCode = currentCircuitCode != 0 ? currentCircuitCode : loginCircuitCode;
    if (regionPosition) p.position = *regionPosition;
    p.restartCapsPreservingEnvironment =
        !ascii::trim(seedCapability, ascii::kExtendedAsciiWhitespace).empty();
    return p;
}

// --- EventQueue supervision --------------------------------------------------------

enum class EventQueueExit { Cancelled,
                            Gone404,
                            MaxFailures };

inline constexpr int kEventQueueMaxTransientFailures = 15; // was 5
inline constexpr std::int64_t kEventQueueBaseBackoffMs = 1000;
inline constexpr std::int64_t kEventQueuePollTimeoutMs = 100000;

enum class EventQueueStatusAction { Gone404,
                                    HeldPollContinue,
                                    ThrowHttp,
                                    Deliver };

// 404 = stale capability (exit); 499/502/503/504 = held poll timed
// out / gateway reset: failures reset, ack preserved, poll again
// (503 is new in PR72). Other non-2xx throws.
inline EventQueueStatusAction eventQueueStatusAction(int status) {
    if (status == 404) return EventQueueStatusAction::Gone404;
    if (status == 499 || status == 502 || status == 503 || status == 504)
        return EventQueueStatusAction::HeldPollContinue;
    if (status < 200 || status >= 300) return EventQueueStatusAction::ThrowHttp;
    return EventQueueStatusAction::Deliver;
}

// Backoff after the n-th consecutive failure (n counted from 1):
// min(base*n, base*15); the 15th failure exits instead of delaying.
// While offline the queue pauses (before polling and after an
// exception) without counting failures.
inline std::int64_t eventQueueBackoffMs(std::int64_t baseMs, int failures) {
    return std::min(baseMs * failures, baseMs * 15);
}
inline bool eventQueueExhausted(int failures,
                                int maxFailures = kEventQueueMaxTransientFailures) {
    return failures >= maxFailures;
}

// --- Caps supervision ----------------------------------------------------------------
// startCaps(preserveEnvironment): a fresh region resets the
// environment (cancel fetch, bump generation, FALLBACK, clear base
// URL); a rebind restart preserves it and only re-requests the
// environment when the current one is still the fallback. The loop
// runs while active and not DISCONNECTED/LOGGING_OUT.

inline bool capsLoopRuns(bool active, ConnectionState s) {
    return active && s != ConnectionState::Disconnected &&
           s != ConnectionState::LoggingOut;
}
inline bool requestEnvironmentOnCaps(bool preserveEnvironment, bool currentIsFallback) {
    return !preserveEnvironment || currentIsFallback;
}

// EventQueue 404: refresh the seed capability and continue, up to 4
// refreshes (delay base*refreshCount between), then report
// "The event queue is gone (HTTP 404)" and stop. The 404 itself is
// not surfaced as an error notice during refreshes.
inline constexpr int kMaxCapRefreshes = 4;
inline bool capRefreshContinues(int goneRefreshes) {
    return goneRefreshes < kMaxCapRefreshes;
}
inline std::int64_t capRefreshDelayMs(std::int64_t baseMs, int goneRefreshes) {
    return baseMs * goneRefreshes;
}
inline bool surfaceEventQueueError(const std::string& err) {
    return err.find("HTTP 404") == std::string::npos;
}

// MAX_FAILURES / caps-fetch failure enqueue recovery (category
// "caps", codes EVENT_QUEUE_RECOVERY / CAPS_FETCH, descriptions
// below); the retry re-checks that the seed is still current and
// the session is not DISCONNECTED/LOGGING_OUT before refetching
// caps and restarting with the environment preserved. Without a
// recovery manager (or in a terminal state) a caps-fetch failure
// surfaces "Could not reach the region's capabilities: <msg>".
inline constexpr const char* kCapsCategory = "caps";
inline constexpr const char* kEventQueueRecoveryCode = "EVENT_QUEUE_RECOVERY";
inline constexpr const char* kEventQueueRecoveryDescription = "Restart region event queue";
inline constexpr const char* kCapsFetchCode = "CAPS_FETCH";
inline constexpr const char* kCapsFetchDescription = "Refresh region capabilities";
inline bool capsRetryStillValid(bool seedStillCurrent, ConnectionState s) {
    return seedStillCurrent && s != ConnectionState::Disconnected &&
           s != ConnectionState::LoggingOut;
}

// Environment fetch failure enqueues category "environment", code
// ENV_FETCH, "Refresh region environment"; the retry applies only
// if the generation is unchanged and not DISCONNECTED. A non-OK
// fetch throws "ExtEnvironment answered HTTP <status>"; a fixed
// (local) sky is never overwritten by a region fetch.
inline constexpr const char* kEnvCategory = "environment";
inline constexpr const char* kEnvFetchCode = "ENV_FETCH";
inline constexpr const char* kEnvFetchDescription = "Refresh region environment";
inline bool envRetryStillValid(bool generationSame, ConnectionState s) {
    return generationSame && s != ConnectionState::Disconnected;
}

// --- Silence watchdog / RECONNECTING ---------------------------------------------------
// CONNECTED but silent past the timeout: without a recovery manager
// the old behaviour stands (Disconnected notice + teardown). With
// one: enter RECONNECTING, wait up to the silence timeout for
// connectivity if offline, then enqueue a bounded rebind probe
// (category "session", code CIRCUIT_TIMEOUT, max 3 retries): rebind
// and wait up to reconnectProbeMs (default 3 s, polling 50 ms) for
// any inbound packet; success returns to CONNECTED and clears the
// active error, failure throws "Simulator did not respond after
// rebind". Still not CONNECTED afterwards: Disconnected notice +
// teardown. Any inbound packet while RECONNECTING also flips back
// to CONNECTED and clears the active error before dispatch.

inline constexpr std::int64_t kReconnectProbeMs = 3000;
inline constexpr std::int64_t kReconnectProbePollMs = 50;
inline constexpr int kCircuitTimeoutMaxRetries = 3;
inline constexpr const char* kSessionCategory = "session";
inline constexpr const char* kCircuitTimeoutCode = "CIRCUIT_TIMEOUT";
inline constexpr const char* kSilenceDisconnectReason =
    "The simulator stopped responding";

enum class WatchdogAction { None,
                            DisconnectNow,
                            EnterReconnecting };
inline WatchdogAction watchdogAction(ConnectionState s, bool silentPastTimeout,
                                     bool hasRecoveryManager) {
    if (s != ConnectionState::Connected || !silentPastTimeout)
        return WatchdogAction::None;
    return hasRecoveryManager ? WatchdogAction::EnterReconnecting
                              : WatchdogAction::DisconnectNow;
}
inline bool probeSucceeded(bool packetArrived, ConnectionState s) {
    return packetArrived || s == ConnectionState::Connected;
}
inline bool inboundRestoresConnected(ConnectionState s) {
    return s == ConnectionState::Reconnecting;
}

// --- Teleport deadline + cancellation -----------------------------------------------------
// Default deadline 45 s from sending the request (per attempt id):
// if still waiting (not cancelled, request outstanding, same
// attempt, phase not COMPLETED/FAILED) the attempt fails with
// "The teleport timed out before the simulator responded" plus a
// "Teleport timed out" error notice, and the request/retry state
// clears. Cancel clears the deadline, sets the cancelled flag and
// drops the session; late TeleportStart/Progress/Failed packets
// must not reopen it. Progress updates from the wire require an
// active session.

inline constexpr std::int64_t kTeleportTimeoutMs = 45000;
inline constexpr const char* kTeleportTimeoutFailure =
    "The teleport timed out before the simulator responded";
inline constexpr const char* kTeleportTimeoutNotice = "Teleport timed out";

inline bool teleportDeadlineArmed(std::int64_t timeoutMs, bool hasAttempt) {
    return timeoutMs > 0 && hasAttempt;
}
inline bool teleportStillWaiting(bool cancelled, bool requestOutstanding,
                                 bool sameAttempt, bool phaseCompletedOrFailed) {
    return !cancelled && requestOutstanding && sameAttempt && !phaseCompletedOrFailed;
}
// Sending is suppressed only when cancelled AND no session exists;
// otherwise the send clears the cancelled flag, stops autopilot and
// movement, records the request and resets retries to 1.
inline bool teleportSendSuppressed(bool cancelled, bool hasSession) {
    return cancelled && !hasSession;
}
inline bool teleportProgressApplies(bool requireActive, bool hasSession, bool cancelled) {
    return !requireActive || (hasSession && !cancelled);
}
// Late wire packets after a cancel are dropped unless a (new)
// session exists.
inline bool lateTeleportPacketApplies(bool cancelled, bool hasSession) {
    return !cancelled || hasSession;
}
inline bool teleportFailureApplies(bool cancelled, bool hasAttempt) {
    return !cancelled && hasAttempt;
}

// --- cancelConnection / logout race ---------------------------------------------------------
// cancelConnection: no-op when DISCONNECTED; otherwise cancels the
// pending logout wait and tears down immediately. Logout's own
// teardown runs only if its wait is still the current one and the
// state is still LOGGING_OUT, so a cancelled logout cannot tear
// down a subsequent session. Teardown also clears the teleport
// deadline/cancelled flag, seed capability and circuit code.
inline bool cancelConnectionActs(ConnectionState s) {
    return s != ConnectionState::Disconnected;
}
inline bool logoutTeardownRuns(bool waitStillCurrent, ConnectionState s) {
    return waitStillCurrent && s == ConnectionState::LoggingOut;
}
inline constexpr std::int64_t kLogoutWaitMs = 5000;

// --- Error-recovery banner / modal -------------------------------------------------------------
// Banner shows when offline, retrying, or RECONNECTING, in every
// shell above the content; its Retry button shows only while
// online and runs the manual-retry path. Modal copy is plain
// language; the safe-home action teleports home when CONNECTED and
// otherwise falls back to Chat; a separate View Chat action always
// falls back to Chat. Touch targets stay >= 48 (desktop: 48 epx
// minimum button height in these dialogs).
inline bool recoveryBannerVisible(bool online, bool retrying, ConnectionState s) {
    return !online || retrying || s == ConnectionState::Reconnecting;
}
inline bool recoveryRetryShown(bool online) {
    return online;
}
inline constexpr const char* kRecoveryReconnectingText =
    "Network disconnected. Reconnecting automatically\xE2\x80\xA6";
inline constexpr const char* kRecoveryRetryingText = "Retrying failed requests\xE2\x80\xA6";
inline constexpr const char* kRecoveryModalTitle = "Connection Recovery";
inline std::string recoveryIssueLine(const std::string& code, const std::string& category) {
    return "Issue: " + code + " (" + category + ")";
}
inline std::string recoveryAttemptsLine(int attempts) {
    return "Tried " + std::to_string(attempts) + " of 3 times";
}
inline constexpr const char* kRecoveryShowDetails = "Show technical details";
inline constexpr const char* kRecoveryHideDetails = "Hide technical details";
inline constexpr const char* kRecoveryViewChat = "View Chat";
enum class SafeHomeAction { TeleportHome,
                            FallbackChat };
inline SafeHomeAction safeHomeAction(ConnectionState s) {
    return s == ConnectionState::Connected ? SafeHomeAction::TeleportHome
                                           : SafeHomeAction::FallbackChat;
}

// --- Recovery telemetry redaction ---------------------------------------------------------------
// PR72 adds capability/session/circuit secrets to the sanitizer:
// exact keys plus substring rules. Values become "[REDACTED]";
// other values stringify, null becomes "null". A cancelled retry
// task is removed from the queue, isRetrying recomputes from the
// remaining queue, and cancellation rethrows.

inline bool isSensitiveKey(const std::string& key) {
    const std::string lower = ascii::lowerAscii(key);
    static const char* const kExact[] = {
        "password",
        "pass",
        "token",
        "mfatoken",
        "mfahash",
        "auth",
        "authorization",
        "cookie",
        "secret",
        "credential",
        "credentials",
        "email",
        "ssn",
        "seedcapability",
        "seed_capability",
        "capability",
        "capurl",
        "cap_url",
        "sessionid",
        "session_id",
        "circuitcode",
        "circuit_code",
    };
    for (const char* k : kExact)
        if (lower == k) return true;
    static const char* const kContains[] = {
        "pass",
        "token",
        "secret",
        "session",
        "capability",
        "cap_url",
        "capurl",
        "seedcap",
    };
    for (const char* k : kContains)
        if (lower.find(k) != std::string::npos) return true;
    return false;
}
inline std::string sanitizeValue(const std::string& key,
                                 const std::optional<std::string>& value) {
    if (isSensitiveKey(key)) return "[REDACTED]";
    return value ? *value : "null";
}

// --- Self-test -----------------------------------------------------------------------------------

inline int runNetworkRecoveryPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) { if (!ok) ++failures; };

    // State routing.
    check(rootSurface(ConnectionState::Disconnected) == RootSurface::Login);
    check(rootSurface(ConnectionState::Connecting) == RootSurface::Connecting);
    check(rootSurface(ConnectionState::LoggingOut) == RootSurface::Connecting);
    check(rootSurface(ConnectionState::Connected) == RootSurface::Main);
    check(rootSurface(ConnectionState::Reconnecting) == RootSurface::Main);
    check(regionTitleFallback(ConnectionState::Reconnecting) ==
          std::string("Reconnecting\xE2\x80\xA6"));
    check(serviceActive(ConnectionState::Reconnecting));
    check(!serviceActive(ConnectionState::Connecting));
    check(teleportPromptQueued(ConnectionState::Reconnecting));
    check(!teleportPromptQueued(ConnectionState::Disconnected));

    // Monitor generation.
    NetworkMonitor m;
    check(m.generation == 0);
    m.notifyNetworkHandover();
    check(m.generation == 1 && m.online);
    m.setOnlineStatus(false);
    check(!m.online && m.generation == 1);
    m.setOnlineStatus(true);
    check(m.online && m.generation == 2);
    m.setOnlineStatus(true);
    check(m.generation == 2);

    // Connectivity tracker (PR72 UI-test vectors).
    ConnectivityTracker t;
    t.onSnapshot(1001, true);
    check(t.monitor.generation == 0);
    t.onSnapshot(1001, true);
    check(t.monitor.generation == 0);
    t.onSnapshot(2002, true);
    check(t.monitor.online && t.monitor.generation == 1);
    t.onSnapshot(1001, false); // stale interface
    check(t.monitor.online && t.monitor.generation == 1);
    t.onSnapshot(2002, false);
    check(!t.monitor.online && t.monitor.generation == 1);
    t.onSnapshot(1001, true);
    check(t.monitor.online && t.monitor.generation == 2);
    t.onUnavailable();
    check(!t.monitor.online && !t.activeHandle);

    // Handover decision.
    auto h1 = onGenerationObserved(1, 2, true, ConnectionState::Connected);
    check(h1.enqueueRebind && h1.lastGeneration == 2);
    check(onGenerationObserved(1, 2, true, ConnectionState::Reconnecting).enqueueRebind);
    check(!onGenerationObserved(1, 2, false, ConnectionState::Connected).enqueueRebind);
    check(!onGenerationObserved(1, 2, true, ConnectionState::Disconnected).enqueueRebind);
    check(!onGenerationObserved(2, 2, true, ConnectionState::Connected).enqueueRebind);
    check(manualRetryEnqueuesRebind(ConnectionState::Reconnecting));
    check(!manualRetryEnqueuesRebind(ConnectionState::Connecting));

    // Disconnect notice formatting.
    check(DisconnectNotice{"The simulator stopped responding", "Ahern", 0}
              .formattedDetail() == "The simulator stopped responding in Ahern.");
    check(DisconnectNotice{"Logged in elsewhere", std::nullopt, 0}.formattedDetail() ==
          "Logged in elsewhere.");
    check(DisconnectNotice{"  ", "  ", 0}.formattedDetail() ==
          "The simulator stopped responding.");
    check(DisconnectNotice{"Dropped in ahern...", "Ahern", 0}.formattedDetail() ==
          "Dropped in ahern.");
    check(noticeRegion(std::nullopt, std::optional<std::string>("Ahern")).value() == "Ahern");
    check(recordDisconnectNotice(false) && !recordDisconnectNotice(true));
    check(clearsNotice(NoticeClearEvent::Connected));
    check(!clearsNotice(NoticeClearEvent::Disconnected));
    check(reconnectLabel(std::optional<std::string>("Ahern")) == "Reconnect to Ahern");
    check(reconnectLabel(std::nullopt) == "Reconnect");
    check(reconnectEnabled(false, "Test Resident", "pw", true));
    check(!reconnectEnabled(true, "Test Resident", "pw", true));
    check(!reconnectEnabled(false, " ", "pw", true));
    check(!reconnectEnabled(false, "Test Resident", "", true));
    check(!reconnectEnabled(false, "Test Resident", "pw", false));

    // Login cancel / timeouts.
    auto c1 = cancelLoginPlan(ConnectionState::Connecting);
    check(c1.cancelJob && c1.uiToIdle && c1.cancelConnection && c1.markUserInitiated &&
          c1.stopService);
    auto c2 = cancelLoginPlan(ConnectionState::Connected);
    check(c2.cancelJob && c2.uiToIdle && !c2.cancelConnection && !c2.stopService);
    check(kLoginStepTimeoutMs == 20000 && kLoginOverallTimeoutMs == 45000);
    check(loginTimeoutMessage(45000) == "Login timed out after 45s");
    check(httpSchemeSupported("https") && !httpSchemeSupported("ftp"));
    check(deliverHttpResult(true) && !deliverHttpResult(false));

    // Circuit rebind + ping payload.
    check(circuitRebindPlan(false).ok && circuitRebindPlan(false).retransmitUnacked);
    check(!circuitRebindPlan(true).ok);
    check(sendRetryOnNewSocket(false, true) && !sendRetryOnNewSocket(true, true));
    auto ping = startPingCheckPayload(0x108, 0x01020304);
    check(ping[0] == 0x08 && ping[1] == 0x04 && ping[2] == 0x03 && ping[3] == 0x02 &&
          ping[4] == 0x01);

    // Session rebind plan.
    auto r1 = rebindActiveTransportPlan(ConnectionState::Connected, true, true, 0, 99,
                                        std::nullopt, "https://seed");
    check(r1.proceed && r1.circuitCode == 99 && r1.position[0] == 128.f &&
          r1.position[2] == 30.f && r1.restartCapsPreservingEnvironment);
    check(!rebindActiveTransportPlan(ConnectionState::Disconnected, true, true, 7, 99,
                                     std::nullopt, "s")
               .proceed);
    check(!rebindActiveTransportPlan(ConnectionState::Connected, true, false, 7, 99,
                                     std::nullopt, "s")
               .proceed);
    auto r2 = rebindActiveTransportPlan(
        ConnectionState::Reconnecting, true, true, 7, 99,
        std::array<float, 3>{10.f, 20.f, 30.f}, "  ");
    check(r2.proceed && r2.circuitCode == 7 && r2.position[0] == 10.f &&
          !r2.restartCapsPreservingEnvironment);

    // EventQueue.
    check(eventQueueStatusAction(404) == EventQueueStatusAction::Gone404);
    check(eventQueueStatusAction(499) == EventQueueStatusAction::HeldPollContinue);
    check(eventQueueStatusAction(502) == EventQueueStatusAction::HeldPollContinue);
    check(eventQueueStatusAction(503) == EventQueueStatusAction::HeldPollContinue);
    check(eventQueueStatusAction(504) == EventQueueStatusAction::HeldPollContinue);
    check(eventQueueStatusAction(500) == EventQueueStatusAction::ThrowHttp);
    check(eventQueueStatusAction(200) == EventQueueStatusAction::Deliver);
    check(eventQueueBackoffMs(1000, 3) == 3000);
    check(eventQueueBackoffMs(1000, 99) == 15000);
    check(eventQueueExhausted(15) && !eventQueueExhausted(14));

    // Caps supervision.
    check(capsLoopRuns(true, ConnectionState::Reconnecting));
    check(!capsLoopRuns(true, ConnectionState::LoggingOut));
    check(requestEnvironmentOnCaps(false, false));
    check(!requestEnvironmentOnCaps(true, false));
    check(requestEnvironmentOnCaps(true, true));
    check(capRefreshContinues(3) && !capRefreshContinues(4));
    check(capRefreshDelayMs(5, 2) == 10);
    check(!surfaceEventQueueError("The event queue is gone (HTTP 404)"));
    check(surfaceEventQueueError("boom"));
    check(capsRetryStillValid(true, ConnectionState::Connected));
    check(!capsRetryStillValid(false, ConnectionState::Connected));
    check(envRetryStillValid(true, ConnectionState::Reconnecting));
    check(!envRetryStillValid(true, ConnectionState::Disconnected));

    // Watchdog.
    check(watchdogAction(ConnectionState::Connected, true, false) ==
          WatchdogAction::DisconnectNow);
    check(watchdogAction(ConnectionState::Connected, true, true) ==
          WatchdogAction::EnterReconnecting);
    check(watchdogAction(ConnectionState::Reconnecting, true, true) ==
          WatchdogAction::None);
    check(probeSucceeded(true, ConnectionState::Reconnecting));
    check(!probeSucceeded(false, ConnectionState::Reconnecting));
    check(inboundRestoresConnected(ConnectionState::Reconnecting));

    // Teleport deadline/cancel.
    check(teleportDeadlineArmed(45000, true) && !teleportDeadlineArmed(0, true));
    check(teleportStillWaiting(false, true, true, false));
    check(!teleportStillWaiting(true, true, true, false));
    check(!teleportStillWaiting(false, true, false, false));
    check(teleportSendSuppressed(true, false) && !teleportSendSuppressed(true, true));
    check(teleportProgressApplies(true, true, false));
    check(!teleportProgressApplies(true, false, true));
    check(teleportProgressApplies(false, false, true));
    check(!lateTeleportPacketApplies(true, false));
    check(lateTeleportPacketApplies(true, true));
    check(teleportFailureApplies(false, true) && !teleportFailureApplies(true, true));

    // cancelConnection / logout race.
    check(cancelConnectionActs(ConnectionState::LoggingOut));
    check(!cancelConnectionActs(ConnectionState::Disconnected));
    check(logoutTeardownRuns(true, ConnectionState::LoggingOut));
    check(!logoutTeardownRuns(false, ConnectionState::Connected));

    // Banner/modal.
    check(recoveryBannerVisible(true, false, ConnectionState::Reconnecting));
    check(!recoveryBannerVisible(true, false, ConnectionState::Connected));
    check(recoveryBannerVisible(false, false, ConnectionState::Connected));
    check(recoveryRetryShown(true) && !recoveryRetryShown(false));
    check(recoveryIssueLine("TRANSPORT_REBIND", "network") ==
          "Issue: TRANSPORT_REBIND (network)");
    check(recoveryAttemptsLine(2) == "Tried 2 of 3 times");
    check(safeHomeAction(ConnectionState::Connected) == SafeHomeAction::TeleportHome);
    check(safeHomeAction(ConnectionState::Reconnecting) == SafeHomeAction::FallbackChat);

    // Redaction.
    check(sanitizeValue("seed_capability", std::optional<std::string>("https://x")) ==
          "[REDACTED]");
    check(sanitizeValue("session_id", std::optional<std::string>("uuid")) == "[REDACTED]");
    check(sanitizeValue("circuit_code", std::optional<std::string>("987654")) == "[REDACTED]");
    check(sanitizeValue("region", std::optional<std::string>("Sandcastle")) == "Sandcastle");
    check(sanitizeValue("region", std::nullopt) == "null");
    check(isSensitiveKey("MySessionThing") && isSensitiveKey("cap_url_x"));
    check(!isSensitiveKey("region"));

    return failures;
}

} // namespace linkpoint::network_recovery
