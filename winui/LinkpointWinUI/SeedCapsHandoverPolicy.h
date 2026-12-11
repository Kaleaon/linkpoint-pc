// SeedCapsHandoverPolicy.h — Windows mirror of Android PR #87
// d51a1c1951203e99bb7db9a1a4cc79b89e9739df "fix(net): avoid
// re-POSTing consumed seed capabilities, fail fast on 4xx, and
// escalate failed UDP rebind cleanly", mirror cycle 431.
//
// Android semantics pinned from the actual d51a1c19 diff via the
// PAT route (gh.py GET, GH_LIMIT=1000000; 9 files, +737/-101:
// core ViewerSession/Caps/ErrorRecoveryManager/Http/
// VoiceController/VoiceSignaling + tests; shell ViewerHost):
//  - Second Life's seed_capability URL is single-use: re-POSTing
//    it returns HTTP 404. The session tracks seedCapabilityConsumed,
//    set only after a SUCCESSFUL seed fetch (initial caps fetch,
//    caps-fetch retry, event-queue recovery fetch), reset on a
//    fresh circuit attach, on a non-preserving caps start (new
//    region), and on teardown.
//  - Caps WANTED gains "SimulatorFeatures"; fetchWithFeatures
//    returns SeedResult(caps, simulatorFeatures): caps are the
//    string-valued entries, simulatorFeatures is the inline
//    SimulatorFeatures map when present (else null), so voice
//    never needs a second seed POST. Seed POST timeout 30 s,
//    Accept/Content-Type application/llsd+xml; 404/410 stays
//    CapabilityGoneException (cycle 430), other non-OK is now a
//    typed HttpStatusException carrying the status.
//  - HttpStatusException.isPermanentClientError: status in
//    400..499 except 408 (Request Timeout) and 429 (Too Many
//    Requests). ErrorRecoveryManager.isNonRetryable walks the
//    whole cause chain: any PermanentFailureException or
//    permanent-4xx HttpStatusException makes the task stop after
//    one attempt with "<code>_GONE" telemetry and no active
//    error / bug report (a known grid condition, not a crash).
//  - Retry tasks gain reportErrorOnFailure (default true): on
//    exhaustion "<code>_EXHAUSTED" telemetry always logs, but
//    the active error is raised only when the flag is set.
//    Silent (false) tasks: ENV_FETCH, EVENT_QUEUE_RECOVERY,
//    CIRCUIT_TIMEOUT (whose maxRetries also drops 3 -> 2).
//  - UDP rebind keeps already-resolved caps: if the cap map is
//    non-empty it is kept as-is and only the EventQueue
//    supervisor restarts (reuseExistingCaps) when it is not
//    running and EventQueueGet exists; a seed fetch on rebind
//    happens only when caps are empty, the seed is non-blank
//    and unconsumed, and no caps job is active. Reused caps do
//    not republish caps/ObjectMedia/voice/environment; only the
//    EventQueue supervisor runs against the existing URL.
//  - EventQueue gone (404): if the refresh budget is exhausted
//    OR the seed is blank, error notice "The event queue is
//    gone (HTTP 404)" and stop. Recovery otherwise reuses
//    existing caps when the seed was consumed and EventQueueGet
//    is known; else it fetches the seed once (marking it
//    consumed) and reuses the result; a CapabilityGone there
//    hands back to the caps supervisor (cycle 430 probing).
//  - Seed gone after at least one EventQueue refresh with a
//    consumed seed = the simulator evicted this session's caps:
//    drop caps + environment base, caps/CAPS_FETCH_GONE
//    telemetry, Disconnected notice "The region's capabilities
//    expired and could not be restored" + teardown for
//    auto-relogin (without a recovery manager: the EventQueue
//    error notice instead). Stale seed / DISCONNECTED /
//    LOGGING_OUT still ignore the gone signal.
//  - Other caps-fetch failures: non-retryable (permanent 4xx)
//    fails fast — caps/CAPS_FETCH_GONE telemetry, error notice
//    "Could not reach the region's capabilities: ..." only when
//    no recovery manager, never a retry. Transient failures
//    enqueue CAPS_FETCH retry only while the seed is unconsumed
//    (checked again inside the task, with seed currency), and a
//    successful retry republishes caps/ObjectMedia/voice/env
//    then restarts caps reusing them.
//  - ExtEnvironment permanent 4xx is gone-like: base cleared
//    only on match, environment/ENV_FETCH_GONE telemetry
//    "ExtEnvironment unavailable (HTTP <status>); keeping the
//    current environment", no retry, never disconnects.
//    Transient env failures retry silently; inside the retry a
//    gone/permanent failure clears the matching base and
//    rethrows so recovery logs it as gone.
//  - Voice region entry never re-POSTs a consumed seed:
//    precedence is prefetched inline features, then a GET of
//    the resolved SimulatorFeatures cap URL (30 s, Accept
//    application/llsd+xml; non-OK or unparseable = null;
//    SimulatorFeatures sub-map unwrapped, else root), then
//    seedAlreadyFetched = no features, and only an unfetched
//    seed is POSTed. Blank seed + no prefetched + blank cap URL
//    returns early; cancellation always propagates.
//  - Handover probe (probeOrReconnectAfterHandover) is
//    single-flight and CONNECTED-only: rebind UDP in place,
//    then poll every 50 ms for up to reconnectProbeMs for any
//    packet newer than the pre-rebind lastReceivedAt. Silence
//    enters RECONNECTING for one follow-up rebind + probe;
//    an answer restores CONNECTED and clears the active error;
//    continued silence logs session/HANDOVER_RECONNECT_ESCALATED,
//    emits Disconnected "The simulator stopped responding" and
//    tears down so full login acquires a fresh circuit + seed
//    (unless already DISCONNECTED/LOGGING_OUT). A failed first
//    rebind returns without a state change.
//  - The circuit-lost error "The simulator did not answer the
//    circuit request" is suppressed while RECONNECTING or after
//    any rebind has started (lastRebindStartedAt != 0, stamped
//    on successful rebind, reset on circuit attach/teardown),
//    and during a teleport with retries left. The shell also
//    suppresses that exact notice (breadcrumb only, no alert
//    sound, no bug report) while RECONNECTING, and treats an
//    active error as expected handover recovery — breadcrumb
//    only — when offline or coded CIRCUIT_TIMEOUT /
//    TRANSPORT_REBIND.
//  - Shell handover handling fires only while CONNECTED (no
//    longer RECONNECTING), breadcrumbs "Network handover
//    (gen=<gen>); probing active transport", and launches the
//    probe directly instead of a TRANSPORT_REBIND retry task.
//    Auto-reconnect (10 attempts) waits for connectivity to
//    return before an attempt, re-checking user intent,
//    auto-reconnect preference and CONNECTED state after the
//    wait.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP. Desktop translation, not an Android copy: on Windows
// the handover signal is a NetworkInformation status/adapter
// change (wired vs Wi-Fi, VPN up/down, sleep/resume) rather
// than a mobile radio switch, the rebind is a WinSock socket
// rebind beside the WinUI session surface, suppressed transient
// errors become diagnostics breadcrumbs instead of InfoBar
// alerts, and escalation routes to the login surface where
// auto-relogin (BackgroundSessionPolicy) takes over. The WinUI
// shell has no live session/caps surface yet, so this pins the
// shared contract for that surface; no live wiring is claimed.
// UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::seed_handover {

// ---- HTTP status classification (Http.kt) ----

inline constexpr int kSeedFetchTimeoutMs = 30000;
inline constexpr int kFeaturesCapGetTimeoutMs = 30000;
inline constexpr int kEnvironmentFetchTimeoutMs = 30000;
inline constexpr const char* kLlsdXmlMediaType = "application/llsd+xml";
inline constexpr const char* kSimulatorFeaturesCap = "SimulatorFeatures";
inline constexpr const char* kEventQueueGetCap = "EventQueueGet";

// 4xx that will not succeed on blind retry; 408/429 stay retryable.
inline bool isPermanentClientError(int status) {
    return status >= 400 && status <= 499 && status != 408 && status != 429;
}

inline bool isCapabilityGoneStatus(int status) {
    return status == 404 || status == 410;
}

// One link of an exception cause chain, as classified by the caller.
struct CauseLink {
    bool permanentFailure = false;   // PermanentFailureException
    std::optional<int> httpStatus;   // HttpStatusException status
};

// isNonRetryable: any link in the chain decides.
inline bool isNonRetryable(const std::vector<CauseLink>& chain) {
    for (const CauseLink& link : chain) {
        if (link.permanentFailure) return true;
        if (link.httpStatus && isPermanentClientError(*link.httpStatus)) {
            return true;
        }
    }
    return false;
}

// ---- Retry-task failure policy (ErrorRecoveryManager.kt) ----

struct RetryTaskPolicy {
    int maxRetries = 3;                 // capped at 3 on enqueue
    bool reportErrorOnFailure = true;   // PR #87 addition
};

inline int cappedMaxRetries(int requested) {
    return requested < 3 ? requested : 3;
}

struct RetryFailureDecision {
    bool stopNow = false;          // no further attempts
    bool logGoneTelemetry = false; // "<code>_GONE"
    bool logExhaustedTelemetry = false;  // "<code>_EXHAUSTED"
    bool raiseActiveError = false; // active-error / bug-report path
};

// Non-retryable failure inside a retry task: stop at once, gone
// telemetry, never the active error.
inline RetryFailureDecision nonRetryableFailure() {
    RetryFailureDecision d;
    d.stopNow = true;
    d.logGoneTelemetry = true;
    return d;
}

// Retries exhausted: exhausted telemetry always; active error only
// when the task opted in (the default).
inline RetryFailureDecision exhaustedFailure(const RetryTaskPolicy& task) {
    RetryFailureDecision d;
    d.stopNow = true;
    d.logExhaustedTelemetry = true;
    d.raiseActiveError = task.reportErrorOnFailure;
    return d;
}

// The silent tasks PR #87 pins (reportErrorOnFailure = false).
inline RetryTaskPolicy environmentFetchRetry() { return {3, false}; }
inline RetryTaskPolicy eventQueueRecoveryRetry() { return {3, false}; }
inline RetryTaskPolicy circuitTimeoutRetry() { return {2, false}; }
inline constexpr const char* kEnvironmentCategory = "environment";
inline constexpr const char* kEnvFetchCode = "ENV_FETCH";
inline constexpr const char* kCapsCategory = "caps";
inline constexpr const char* kEventQueueRecoveryCode = "EVENT_QUEUE_RECOVERY";
inline constexpr const char* kCapsFetchCode = "CAPS_FETCH";
inline constexpr const char* kCapsFetchGoneCode = "CAPS_FETCH_GONE";
inline constexpr const char* kCircuitTimeoutCode = "CIRCUIT_TIMEOUT";
inline constexpr const char* kTransportRebindCode = "TRANSPORT_REBIND";

// ---- Consumed-seed tracking (ViewerSession.kt) ----

struct SeedState {
    bool consumed = false;
    // Set only after a successful seed fetch returns.
    void onSeedFetchSucceeded() { consumed = true; }
    // Fresh circuit attach, new-region caps start, teardown.
    void reset() { consumed = false; }
};

// Caps decision on UDP rebind: never re-POST a consumed seed.
enum class RebindCapsAction {
    KeepExistingCaps,        // caps kept; EQ supervisor already running
    RestartEventQueueOnly,   // reuseExistingCaps supervisor restart
    FetchSeed,               // seed non-blank, unconsumed, no caps job
    Nothing,                 // blank/consumed seed or caps job active
};

inline RebindCapsAction rebindCapsAction(bool capsNonEmpty,
                                         bool hasEventQueueGet,
                                         bool capsJobActive,
                                         bool seedNonBlank,
                                         bool seedConsumed) {
    if (capsNonEmpty) {
        if (!capsJobActive && hasEventQueueGet) {
            return RebindCapsAction::RestartEventQueueOnly;
        }
        return RebindCapsAction::KeepExistingCaps;
    }
    if (seedNonBlank && !seedConsumed && !capsJobActive) {
        return RebindCapsAction::FetchSeed;
    }
    return RebindCapsAction::Nothing;
}

// startCaps entry: blank seed with no reusable caps does nothing;
// reused caps run only the EventQueue supervisor (no republish of
// caps/ObjectMedia/voice/environment, environment preserved).
struct StartCapsDecision {
    bool run = false;
    bool preserveEnvironment = false;
    bool republishCaps = false;
};

inline StartCapsDecision startCaps(bool seedNonBlank,
                                   bool preserveEnvironment,
                                   bool reuseExistingCaps,
                                   bool capsNonEmpty) {
    const bool hasInitialCaps = reuseExistingCaps && capsNonEmpty;
    StartCapsDecision d;
    d.run = seedNonBlank || hasInitialCaps;
    d.preserveEnvironment = preserveEnvironment || reuseExistingCaps;
    d.republishCaps = d.run && !hasInitialCaps;
    return d;
}

// ---- EventQueue-gone recovery ----

inline constexpr const char* kEventQueueGoneNotice =
    "The event queue is gone (HTTP 404)";

// Refresh budget exhausted or blank seed: notice and stop. The
// budget value itself is the caller's MAX_CAP_REFRESHES pin.
inline bool eventQueueGoneIsTerminal(int goneRefreshes,
                                     int maxCapRefreshes,
                                     bool seedNonBlank) {
    return goneRefreshes >= maxCapRefreshes || !seedNonBlank;
}

enum class EventQueueRecoveryAction {
    ReuseExistingCaps,   // consumed seed + known EventQueueGet
    FetchSeedOnce,       // fetch, mark consumed, then reuse result
    HandBackToSupervisor // fetch answered CapabilityGone
};

inline EventQueueRecoveryAction eventQueueRecoveryAction(
    bool seedConsumed, bool hasEventQueueGet, bool fetchAnsweredGone) {
    if (seedConsumed && hasEventQueueGet) {
        return EventQueueRecoveryAction::ReuseExistingCaps;
    }
    if (fetchAnsweredGone) {
        return EventQueueRecoveryAction::HandBackToSupervisor;
    }
    return EventQueueRecoveryAction::FetchSeedOnce;
}

// ---- Seed-gone escalation after EventQueue refresh ----

inline constexpr const char* kCapsExpiredNotice =
    "The region's capabilities expired and could not be restored";

enum class SeedGoneAction {
    Ignore,                 // stale seed or session ending
    ProbeWithBackoff,       // cycle 430 supervisor probing
    DisconnectForRelogin,   // evicted caps: notice + teardown
    EventQueueErrorNotice,  // evicted caps, no recovery manager
};

inline SeedGoneAction seedGoneAction(bool seedIsCurrent,
                                     bool sessionEnding,
                                     int goneRefreshes,
                                     bool seedConsumed,
                                     bool hasRecoveryManager) {
    if (!seedIsCurrent || sessionEnding) return SeedGoneAction::Ignore;
    if (goneRefreshes > 0 && seedConsumed) {
        return hasRecoveryManager ? SeedGoneAction::DisconnectForRelogin
                                  : SeedGoneAction::EventQueueErrorNotice;
    }
    return SeedGoneAction::ProbeWithBackoff;
}

// ---- Generic caps-fetch failure ----

struct CapsFetchFailureDecision {
    bool failFast = false;          // non-retryable: no retry at all
    bool logCapsFetchGone = false;
    bool showErrorNotice = false;   // only without a recovery manager
    bool enqueueRetry = false;      // transient + unconsumed only
};

inline CapsFetchFailureDecision capsFetchFailure(
    const std::vector<CauseLink>& chain,
    bool hasRecoveryManager,
    bool seedConsumed,
    bool sessionEnding) {
    CapsFetchFailureDecision d;
    if (isNonRetryable(chain)) {
        d.failFast = true;
        d.logCapsFetchGone = true;
        d.showErrorNotice = !hasRecoveryManager;
        return d;
    }
    d.enqueueRetry =
        hasRecoveryManager && !seedConsumed && !sessionEnding;
    d.showErrorNotice = !d.enqueueRetry && !hasRecoveryManager;
    return d;
}

// Inside the CAPS_FETCH retry the guards are re-checked.
inline bool capsFetchRetryMayRun(bool seedIsCurrent,
                                 bool seedConsumed,
                                 bool sessionEnding) {
    return seedIsCurrent && !seedConsumed && !sessionEnding;
}

// ---- ExtEnvironment permanent 4xx ----

inline constexpr const char* kEnvFetchGoneCode = "ENV_FETCH_GONE";

struct EnvFailureDecision {
    bool clearEnvironmentBase = false;  // only when it still matches
    bool logEnvFetchGone = false;
    bool enqueueSilentRetry = false;
    bool disconnectSession = false;     // never, for environment alone
};

inline EnvFailureDecision extEnvironmentFailure(
    int status, bool baseStillMatches) {
    EnvFailureDecision d;
    if (isCapabilityGoneStatus(status) || isPermanentClientError(status)) {
        d.clearEnvironmentBase = baseStillMatches;
        d.logEnvFetchGone = true;
        return d;
    }
    d.enqueueSilentRetry = true;
    return d;
}

inline std::string envUnavailableMessage(int status) {
    return "ExtEnvironment unavailable (HTTP " + std::to_string(status) +
           "); keeping the current environment";
}

// ---- Voice SimulatorFeatures sourcing ----

enum class FeaturesSource {
    None,             // blank seed, nothing prefetched, no cap URL
    PrefetchedInline, // from the seed response itself
    CapUrlGet,        // GET the resolved SimulatorFeatures cap
    SeedAlreadyFetched,  // consumed seed: no features, no re-POST
    SeedPost,         // only an unfetched seed is POSTed
};

inline FeaturesSource featuresSource(bool hasPrefetched,
                                     bool featuresCapUrlNonBlank,
                                     bool seedAlreadyFetched,
                                     bool seedNonBlank) {
    if (hasPrefetched) return FeaturesSource::PrefetchedInline;
    if (featuresCapUrlNonBlank) return FeaturesSource::CapUrlGet;
    if (seedAlreadyFetched) return FeaturesSource::SeedAlreadyFetched;
    if (!seedNonBlank) return FeaturesSource::None;
    return FeaturesSource::SeedPost;
}

// Cap-URL GET: non-OK or unparseable yields no features.
inline bool featuresCapGetUsable(int status, bool parsedAsMap) {
    return status >= 200 && status <= 299 && parsedAsMap;
}

// ---- Handover probe / rebind escalation ----

inline constexpr int kHandoverPollMs = 50;
inline constexpr const char* kSessionCategory = "session";
inline constexpr const char* kHandoverEscalatedCode =
    "HANDOVER_RECONNECT_ESCALATED";
inline constexpr const char* kSimulatorStoppedNotice =
    "The simulator stopped responding";
inline constexpr const char* kCircuitRequestError =
    "The simulator did not answer the circuit request";

enum class SessionState {
    Disconnected,
    Connecting,
    Connected,
    Reconnecting,
    LoggingOut,
};

// Single-flight, CONNECTED-only, circuit required.
inline bool handoverProbeMayStart(bool alreadyInProgress,
                                  SessionState state,
                                  bool hasCircuit) {
    return !alreadyInProgress && state == SessionState::Connected &&
           hasCircuit;
}

enum class HandoverPhaseOutcome {
    Answered,        // packet newer than the pre-rebind baseline
    StateMovedOn,    // no longer in the probing state
    Silent,          // probe window expired with no answer
};

inline HandoverPhaseOutcome handoverPhaseOutcome(
    std::int64_t lastReceivedAt,
    std::int64_t baseline,
    SessionState state,
    SessionState probingState) {
    if (lastReceivedAt > baseline) return HandoverPhaseOutcome::Answered;
    if (state != probingState) return HandoverPhaseOutcome::StateMovedOn;
    return HandoverPhaseOutcome::Silent;
}

struct HandoverEscalation {
    bool logEscalatedTelemetry = false;
    bool emitDisconnectedNotice = false;
    bool teardown = false;
};

// After both probes stay silent: escalate unless already ending.
inline HandoverEscalation handoverEscalation(SessionState state) {
    HandoverEscalation e;
    if (state != SessionState::Disconnected &&
        state != SessionState::LoggingOut) {
        e.logEscalatedTelemetry = true;
        e.emitDisconnectedNotice = true;
        e.teardown = true;
    }
    return e;
}

// Second probe answered (or state already back to CONNECTED):
// restore CONNECTED and clear the active error.
inline bool handoverRecovered(std::int64_t lastReceivedAt,
                              std::int64_t retryBaseline,
                              SessionState state) {
    return lastReceivedAt > retryBaseline ||
           state == SessionState::Connected;
}

// Circuit-lost notice gate: suppressed while RECONNECTING, after
// any rebind started, or during a teleport with retries left.
inline bool emitCircuitRequestError(bool isUseCircuitCode,
                                    bool teleportRetriesLeft,
                                    SessionState state,
                                    std::int64_t lastRebindStartedAt) {
    return isUseCircuitCode && !teleportRetriesLeft &&
           state != SessionState::Reconnecting &&
           lastRebindStartedAt == 0;
}

// ---- Shell (ViewerHost) translation ----

// Handover handling fires only while CONNECTED.
inline bool shellHandlesHandover(SessionState state) {
    return state == SessionState::Connected;
}

inline std::string handoverBreadcrumb(std::int64_t generation) {
    return "Network handover (gen=" + std::to_string(generation) +
           "); probing active transport";
}

// Exact circuit-request notice while RECONNECTING is breadcrumb
// noise: no alert sound, no bug report.
inline bool suppressAsHandoverNoise(SessionState state,
                                   const std::string& noticeText) {
    return state == SessionState::Reconnecting &&
           noticeText == kCircuitRequestError;
}

// Active error is expected handover recovery (breadcrumb only)
// when offline or coded CIRCUIT_TIMEOUT / TRANSPORT_REBIND.
inline bool expectedHandoverRecovery(bool online,
                                     const std::string& code) {
    return !online || code == kCircuitTimeoutCode ||
           code == kTransportRebindCode;
}

// Auto-reconnect: 10 attempts; an offline attempt waits for
// connectivity, then re-checks intent/preference/state.
inline constexpr int kAutoReconnectAttempts = 10;

inline bool autoReconnectMayAttempt(bool userWantsConnected,
                                    bool autoReconnectEnabled,
                                    SessionState state) {
    return userWantsConnected && autoReconnectEnabled &&
           state != SessionState::Connected;
}

// ---- Self-test ----

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult seedCapsHandoverSelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };

    // Permanent-4xx classification: 408/429 excluded.
    check(isPermanentClientError(400));
    check(isPermanentClientError(403));
    check(isPermanentClientError(404));
    check(isPermanentClientError(410));
    check(isPermanentClientError(499));
    check(!isPermanentClientError(408));
    check(!isPermanentClientError(429));
    check(!isPermanentClientError(200));
    check(!isPermanentClientError(500));
    check(!isPermanentClientError(503));
    check(isCapabilityGoneStatus(404) && isCapabilityGoneStatus(410));
    check(!isCapabilityGoneStatus(403));

    // Cause-chain non-retryable walk.
    check(isNonRetryable({{true, std::nullopt}}));
    check(isNonRetryable({{false, std::nullopt}, {false, 403}}));
    check(!isNonRetryable({{false, 429}}));
    check(!isNonRetryable({{false, 500}, {false, std::nullopt}}));
    check(!isNonRetryable({}));

    // Retry policy: cap 3, silent tasks, exhaustion reporting.
    check(cappedMaxRetries(5) == 3);
    check(cappedMaxRetries(2) == 2);
    check(RetryTaskPolicy{}.reportErrorOnFailure);
    check(!environmentFetchRetry().reportErrorOnFailure);
    check(!eventQueueRecoveryRetry().reportErrorOnFailure);
    check(!circuitTimeoutRetry().reportErrorOnFailure);
    check(circuitTimeoutRetry().maxRetries == 2);
    RetryFailureDecision gone = nonRetryableFailure();
    check(gone.stopNow && gone.logGoneTelemetry && !gone.raiseActiveError);
    RetryFailureDecision loud = exhaustedFailure(RetryTaskPolicy{});
    check(loud.logExhaustedTelemetry && loud.raiseActiveError);
    RetryFailureDecision silent = exhaustedFailure(circuitTimeoutRetry());
    check(silent.logExhaustedTelemetry && !silent.raiseActiveError);

    // Consumed-seed lifecycle.
    SeedState seed;
    check(!seed.consumed);
    seed.onSeedFetchSucceeded();
    check(seed.consumed);
    seed.reset();
    check(!seed.consumed);

    // Rebind caps decision: consumed seed is never re-POSTed.
    check(rebindCapsAction(true, true, false, true, true) ==
          RebindCapsAction::RestartEventQueueOnly);
    check(rebindCapsAction(true, true, true, true, true) ==
          RebindCapsAction::KeepExistingCaps);
    check(rebindCapsAction(true, false, false, true, true) ==
          RebindCapsAction::KeepExistingCaps);
    check(rebindCapsAction(false, false, false, true, false) ==
          RebindCapsAction::FetchSeed);
    check(rebindCapsAction(false, false, false, true, true) ==
          RebindCapsAction::Nothing);
    check(rebindCapsAction(false, false, false, false, false) ==
          RebindCapsAction::Nothing);
    check(rebindCapsAction(false, false, true, true, false) ==
          RebindCapsAction::Nothing);

    // startCaps: reuse runs EQ only, blank seed + no caps is inert.
    StartCapsDecision reuse = startCaps(true, true, true, true);
    check(reuse.run && reuse.preserveEnvironment && !reuse.republishCaps);
    StartCapsDecision fresh = startCaps(true, false, false, false);
    check(fresh.run && !fresh.preserveEnvironment && fresh.republishCaps);
    check(!startCaps(false, false, false, false).run);
    check(startCaps(false, false, true, true).run);

    // EventQueue-gone terminal + recovery routing.
    check(eventQueueGoneIsTerminal(3, 3, true));
    check(eventQueueGoneIsTerminal(0, 3, false));
    check(!eventQueueGoneIsTerminal(1, 3, true));
    check(eventQueueRecoveryAction(true, true, false) ==
          EventQueueRecoveryAction::ReuseExistingCaps);
    check(eventQueueRecoveryAction(false, false, false) ==
          EventQueueRecoveryAction::FetchSeedOnce);
    check(eventQueueRecoveryAction(false, false, true) ==
          EventQueueRecoveryAction::HandBackToSupervisor);
    check(std::string(kEventQueueGoneNotice) ==
          "The event queue is gone (HTTP 404)");

    // Seed-gone escalation needs refresh + consumed seed.
    check(seedGoneAction(true, false, 1, true, true) ==
          SeedGoneAction::DisconnectForRelogin);
    check(seedGoneAction(true, false, 1, true, false) ==
          SeedGoneAction::EventQueueErrorNotice);
    check(seedGoneAction(true, false, 0, true, true) ==
          SeedGoneAction::ProbeWithBackoff);
    check(seedGoneAction(true, false, 1, false, true) ==
          SeedGoneAction::ProbeWithBackoff);
    check(seedGoneAction(false, false, 1, true, true) ==
          SeedGoneAction::Ignore);
    check(seedGoneAction(true, true, 1, true, true) ==
          SeedGoneAction::Ignore);

    // Caps-fetch failure: permanent fails fast, transient retries
    // only while unconsumed.
    CapsFetchFailureDecision perm =
        capsFetchFailure({{false, 403}}, true, false, false);
    check(perm.failFast && perm.logCapsFetchGone && !perm.enqueueRetry);
    check(!perm.showErrorNotice);
    check(capsFetchFailure({{false, 403}}, false, false, false)
              .showErrorNotice);
    check(capsFetchFailure({{false, 500}}, true, false, false)
              .enqueueRetry);
    check(!capsFetchFailure({{false, 500}}, true, true, false)
               .enqueueRetry);
    check(!capsFetchFailure({{false, 500}}, true, false, true)
               .enqueueRetry);
    check(capsFetchRetryMayRun(true, false, false));
    check(!capsFetchRetryMayRun(true, true, false));
    check(!capsFetchRetryMayRun(false, false, false));

    // ExtEnvironment permanent 4xx: gone-like, never disconnects.
    EnvFailureDecision env403 = extEnvironmentFailure(403, true);
    check(env403.clearEnvironmentBase && env403.logEnvFetchGone);
    check(!env403.enqueueSilentRetry && !env403.disconnectSession);
    check(!extEnvironmentFailure(403, false).clearEnvironmentBase);
    check(extEnvironmentFailure(429, true).enqueueSilentRetry);
    check(extEnvironmentFailure(500, true).enqueueSilentRetry);
    check(envUnavailableMessage(403) ==
          "ExtEnvironment unavailable (HTTP 403); keeping the current "
          "environment");

    // Voice features precedence: never re-POST a consumed seed.
    check(featuresSource(true, true, true, true) ==
          FeaturesSource::PrefetchedInline);
    check(featuresSource(false, true, true, true) ==
          FeaturesSource::CapUrlGet);
    check(featuresSource(false, false, true, true) ==
          FeaturesSource::SeedAlreadyFetched);
    check(featuresSource(false, false, false, true) ==
          FeaturesSource::SeedPost);
    check(featuresSource(false, false, false, false) ==
          FeaturesSource::None);
    check(featuresCapGetUsable(200, true));
    check(!featuresCapGetUsable(404, true));
    check(!featuresCapGetUsable(200, false));

    // Handover probe gating and outcomes.
    check(handoverProbeMayStart(false, SessionState::Connected, true));
    check(!handoverProbeMayStart(true, SessionState::Connected, true));
    check(!handoverProbeMayStart(false, SessionState::Reconnecting, true));
    check(!handoverProbeMayStart(false, SessionState::Connected, false));
    check(kHandoverPollMs == 50);
    check(handoverPhaseOutcome(200, 100, SessionState::Connected,
                               SessionState::Connected) ==
          HandoverPhaseOutcome::Answered);
    check(handoverPhaseOutcome(100, 100, SessionState::Disconnected,
                               SessionState::Connected) ==
          HandoverPhaseOutcome::StateMovedOn);
    check(handoverPhaseOutcome(100, 100, SessionState::Connected,
                               SessionState::Connected) ==
          HandoverPhaseOutcome::Silent);
    check(handoverRecovered(200, 100, SessionState::Reconnecting));
    check(handoverRecovered(100, 100, SessionState::Connected));
    check(!handoverRecovered(100, 100, SessionState::Reconnecting));
    HandoverEscalation esc = handoverEscalation(SessionState::Reconnecting);
    check(esc.logEscalatedTelemetry && esc.emitDisconnectedNotice &&
          esc.teardown);
    check(!handoverEscalation(SessionState::Disconnected).teardown);
    check(!handoverEscalation(SessionState::LoggingOut).teardown);
    check(std::string(kSimulatorStoppedNotice) ==
          "The simulator stopped responding");
    check(std::string(kHandoverEscalatedCode) ==
          "HANDOVER_RECONNECT_ESCALATED");

    // Circuit-lost notice suppression.
    check(emitCircuitRequestError(true, false, SessionState::Connected, 0));
    check(!emitCircuitRequestError(true, false,
                                   SessionState::Reconnecting, 0));
    check(!emitCircuitRequestError(true, false, SessionState::Connected,
                                   12345));
    check(!emitCircuitRequestError(true, true, SessionState::Connected, 0));
    check(!emitCircuitRequestError(false, false, SessionState::Connected,
                                   0));

    // Shell translation pins.
    check(shellHandlesHandover(SessionState::Connected));
    check(!shellHandlesHandover(SessionState::Reconnecting));
    check(handoverBreadcrumb(7) ==
          "Network handover (gen=7); probing active transport");
    check(suppressAsHandoverNoise(SessionState::Reconnecting,
                                  kCircuitRequestError));
    check(!suppressAsHandoverNoise(SessionState::Connected,
                                   kCircuitRequestError));
    check(!suppressAsHandoverNoise(SessionState::Reconnecting, "other"));
    check(expectedHandoverRecovery(false, "ANYTHING"));
    check(expectedHandoverRecovery(true, "CIRCUIT_TIMEOUT"));
    check(expectedHandoverRecovery(true, "TRANSPORT_REBIND"));
    check(!expectedHandoverRecovery(true, "CAPS_FETCH"));
    check(kAutoReconnectAttempts == 10);
    check(autoReconnectMayAttempt(true, true, SessionState::Disconnected));
    check(!autoReconnectMayAttempt(true, true, SessionState::Connected));
    check(!autoReconnectMayAttempt(false, true, SessionState::Disconnected));
    check(!autoReconnectMayAttempt(true, false, SessionState::Disconnected));

    // Wire pins.
    check(kSeedFetchTimeoutMs == 30000);
    check(kFeaturesCapGetTimeoutMs == 30000);
    check(std::string(kSimulatorFeaturesCap) == "SimulatorFeatures");
    check(std::string(kEventQueueGetCap) == "EventQueueGet");
    check(std::string(kLlsdXmlMediaType) == "application/llsd+xml");

    return r;
}

}  // namespace linkpoint::seed_handover
