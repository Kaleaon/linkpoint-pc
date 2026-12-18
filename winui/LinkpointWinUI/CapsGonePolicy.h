// CapsGonePolicy.h — Windows mirror of Android
// 4fb59a32d6fb8802cef253ec697e024f4da0313d "fix(caps):
// seed/ExtEnvironment 404 is capability-gone, not a retryable
// crash", mirror cycle 430.
//
// Android semantics pinned from the 4fb59a32 diff via the PAT route
// (gh.py GET, GH_LIMIT=1000000; 5 files, +187/-4):
//  - A simulator answering 404/410 for the seed capability has
//    deleted the whole cap set for that sim session (region
//    restart, agent re-established elsewhere, duplicate login)
//    while the UDP circuit stays up. Caps.fetch and the
//    ExtEnvironment fetch throw a typed CapabilityGoneException
//    (a PermanentFailureException) on 404/410; other non-OK
//    statuses keep the plain "<what> answered HTTP <status>"
//    error.
//  - ErrorRecoveryManager treats PermanentFailureException as
//    non-retryable: the task is removed after ONE attempt,
//    telemetry "<code>_GONE" is logged, and the active-error /
//    bug-report path is never raised — a known grid condition is
//    not a client crash.
//  - The caps supervisor, on a gone seed: ignores it if the seed
//    is no longer current or the session is DISCONNECTED /
//    LOGGING_OUT; otherwise drops the stale caps and the
//    environment base URL, logs caps/CAPS_FETCH_GONE, shows one
//    "trying to restore" error notice on the first probe, and
//    re-probes the seed with doubling backoff
//    (base * 2^probe, probes 1..6, MAX_SEED_GONE_PROBES = 6;
//    no delay when the base backoff is <= 0). A successful seed
//    fetch resets the probe count. If the seed is still gone on
//    the probe after the sixth re-probe (7 seed fetches total:
//    initial + 6 re-probes), it emits the Disconnected notice
//    "The region's capabilities expired and could not be
//    restored" and tears down so auto-relogin fetches a fresh
//    seed instead of stranding a CONNECTED-but-cap-less session.
//  - Recovery-retry tasks that hit CapabilityGoneException while
//    refetching caps (event-queue recovery, caps fetch) swallow
//    it and hand back to the supervisor via a caps restart with
//    the environment preserved; they never surface it as their
//    own retryable failure.
//  - A gone ExtEnvironment is fetched once and forgotten: the
//    environment base URL is cleared only if it still matches
//    the dead one, environment/ENV_FETCH_GONE telemetry is
//    logged, no retry is enqueued, the fallback/fixed
//    environment stays, and the session NEVER disconnects over
//    environment alone (a later caps refresh installs a fresh
//    ExtEnvironment).
//  - Teardown clears the capability map and the environment
//    base URL so a later login cannot reuse a dead session's
//    capability URLs.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP. Desktop translation, not an Android copy: on Windows the
// supervisor lives beside the WinUI session surface, the first-
// probe notice is a desktop InfoBar-style strip, the final
// Disconnected notice routes to the login surface where
// auto-relogin (BackgroundSessionPolicy) takes over, and
// telemetry goes to the shell's diagnostics sink. The WinUI
// shell has no live session/caps surface yet (see
// NetworkRecoveryPolicy.h), so this pins the shared contract
// for that surface; no live wiring is claimed.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile has run.
#pragma once

#include <cstdint>
#include <optional>
#include <stdexcept>
#include <string>

namespace linkpoint::caps_gone {

// --- Typed failures -----------------------------------------------------------
// PermanentFailure: retrying the identical request cannot
// succeed. CapabilityGone: the simulator deleted that capability
// set server-side; only a fresh seed (re-login / new region
// entry) or the sim re-creating caps at the same seed restores
// them.

class PermanentFailureException : public std::runtime_error {
  public:
    explicit PermanentFailureException(const std::string& message)
        : std::runtime_error(message) {}
};

class CapabilityGoneException : public PermanentFailureException {
  public:
    CapabilityGoneException(int status, const std::string& what)
        : PermanentFailureException(what + " answered HTTP " +
                                    std::to_string(status) +
                                    " (capability gone)"),
          status_(status), what_(what) {}
    int status() const { return status_; }
    const std::string& capWhat() const { return what_; }

  private:
    int status_;
    std::string what_;
};

inline bool isCapabilityGoneStatus(int status) {
    return status == 404 || status == 410;
}

enum class CapFetchOutcome { Ok,
                             CapabilityGone,
                             HttpError };

// Seed fetch ("Seed capability") and ExtEnvironment fetch
// ("ExtEnvironment") share the classification: 404/410 is gone,
// any other non-2xx is the plain HTTP error, 2xx proceeds.
inline CapFetchOutcome classifyCapFetch(int status) {
    if (isCapabilityGoneStatus(status))
        return CapFetchOutcome::CapabilityGone;
    if (status < 200 || status >= 300) return CapFetchOutcome::HttpError;
    return CapFetchOutcome::Ok;
}

inline std::string capHttpErrorMessage(const std::string& what, int status) {
    return what + " answered HTTP " + std::to_string(status);
}

inline constexpr const char* kSeedCapabilityWhat = "Seed capability";
inline constexpr const char* kExtEnvironmentWhat = "ExtEnvironment";

// --- Error-recovery treatment of permanent failures ---------------------------

struct RecoveryDecision {
    bool retryable;
    int maxAttempts; // attempts actually made
    bool removeTask;
    bool raiseActiveError;     // active-error / bug-report path
    std::string telemetryCode; // "<code>_GONE" for permanent
    std::string telemetryMessage;
};

// A permanent failure stops after the first attempt regardless
// of the task's configured maxRetries, removes the task, logs
// "<code>_GONE" telemetry ("<description> cannot succeed by
// retrying: <error>", error carried as metadata), and never
// raises the active error. A transient failure keeps the
// ordinary retry behaviour.
inline RecoveryDecision recoveryDecision(bool permanentFailure,
                                         const std::string& code,
                                         const std::string& description,
                                         const std::string& errorMessage,
                                         int maxRetries) {
    if (permanentFailure) {
        return {false, 1, true, false, code + "_GONE",
                description + " cannot succeed by retrying: " + errorMessage};
    }
    return {true, maxRetries, false, true, code, errorMessage};
}

// --- Caps supervisor: gone seed ------------------------------------------------

enum class SessionPhase { Active,
                          Disconnected,
                          LoggingOut };

inline constexpr int kMaxSeedGoneProbes = 6;
inline constexpr const char* kCapsCategory = "caps";
inline constexpr const char* kCapsFetchGoneCode = "CAPS_FETCH_GONE";
inline constexpr const char* kSeedGoneRestoringNotice =
    "The region's capabilities expired; trying to restore them\xE2\x80\xA6";
inline constexpr const char* kSeedGoneDisconnectedNotice =
    "The region's capabilities expired and could not be restored";

enum class SeedGoneAction {
    IgnoreStaleSeed,     // seed no longer current: supervisor exits
    IgnoreTerminalPhase, // DISCONNECTED / LOGGING_OUT: exits
    Reprobe,             // drop stale caps, wait backoff, fetch again
    DisconnectForRelogin // still gone past the probe budget: teardown
};

struct SeedGoneDecision {
    SeedGoneAction action;
    int probe;                 // 1-based count incl. this failure
    bool dropCapabilities;     // clear the stale cap map
    bool clearEnvironmentBase; // forget the environment base URL
    bool logTelemetry;         // caps/CAPS_FETCH_GONE
    std::string telemetryMessage;
    bool showRestoringNotice; // first probe only
    bool showDisconnectedNotice;
    std::int64_t delayMs; // doubling backoff before re-probe
};

// Stateful probe counter for one caps-supervisor run. A
// successful seed fetch resets the count; each gone answer
// increments it. Probes 1..kMaxSeedGoneProbes re-probe after
// base * 2^probe ms (skipped when base <= 0); the next gone
// answer disconnects for auto-relogin. Total seed fetches in
// the always-gone case: 1 initial + 6 re-probes = 7.
class SeedGoneSupervisor {
  public:
    void onSeedFetchSuccess() { probes_ = 0; }
    int probes() const { return probes_; }

    SeedGoneDecision onSeedGone(bool seedStillCurrent, SessionPhase phase,
                                std::int64_t baseBackoffMs) {
        if (!seedStillCurrent)
            return {SeedGoneAction::IgnoreStaleSeed, probes_,
                    false, false, false, "", false, false, 0};
        if (phase != SessionPhase::Active)
            return {SeedGoneAction::IgnoreTerminalPhase, probes_,
                    false, false, false, "", false, false, 0};
        ++probes_;
        SeedGoneDecision d;
        d.probe = probes_;
        d.dropCapabilities = true;
        d.clearEnvironmentBase = true;
        d.logTelemetry = true;
        d.telemetryMessage = "Seed capability is gone (probe " +
                             std::to_string(probes_) + "/" +
                             std::to_string(kMaxSeedGoneProbes) + ")";
        d.showRestoringNotice = probes_ == 1;
        if (probes_ > kMaxSeedGoneProbes) {
            d.action = SeedGoneAction::DisconnectForRelogin;
            d.showDisconnectedNotice = true;
            d.delayMs = 0;
        } else {
            d.action = SeedGoneAction::Reprobe;
            d.showDisconnectedNotice = false;
            d.delayMs = baseBackoffMs > 0
                            ? baseBackoffMs * (std::int64_t{1} << probes_)
                            : 0;
        }
        return d;
    }

  private:
    int probes_ = 0;
};

// --- Recovery-retry hand-back --------------------------------------------------
// Event-queue-recovery and caps-fetch retry tasks that refetch
// caps and hit CapabilityGoneException swallow it and restart
// caps with the environment preserved, handing the gone seed to
// the supervisor above; the retry task itself neither retries
// the dead URL nor surfaces an error.

struct RecoveryHandback {
    bool swallowGone;
    bool restartCaps;
    bool preserveEnvironment;
    bool surfaceError;
};

inline RecoveryHandback recoveryTaskGoneHandback() {
    return {true, true, true, false};
}

// --- Gone ExtEnvironment ---------------------------------------------------------

inline constexpr const char* kEnvironmentCategory = "environment";
inline constexpr const char* kEnvFetchGoneCode = "ENV_FETCH_GONE";
inline constexpr const char* kEnvFetchGoneMessage =
    "ExtEnvironment capability is gone; keeping the current environment";

struct EnvGoneDecision {
    bool clearEnvironmentBase;   // only if it still matches the dead base
    bool logTelemetry;           // environment/ENV_FETCH_GONE
    bool enqueueRetry;           // never: fetched once, forgotten
    bool keepCurrentEnvironment; // fallback/fixed stays
    bool disconnectSession;      // never over environment alone
};

inline EnvGoneDecision extEnvironmentGone(
    const std::optional<std::string>& currentBase,
    const std::string& deadBase) {
    return {currentBase.has_value() && *currentBase == deadBase,
            true, false, true, false};
}

// --- Teardown ----------------------------------------------------------------------
// Capability URLs belong to the dead sim session; teardown
// clears the cap map and the environment base URL so a later
// login (or a still-running fetch) cannot reuse them before
// fresh caps arrive.

struct TeardownCapsDecision {
    bool clearCapabilities;
    bool clearEnvironmentBase;
};

inline TeardownCapsDecision teardownCaps() {
    return {true, true};
}

// --- Self-test -----------------------------------------------------------------------

struct SelfTestResult {
    int checks;
    int failures;
};

inline SelfTestResult runCapsGonePolicySelfTest() {
    int checks = 0, failures = 0;
    auto check = [&](bool ok) {
        ++checks;
        if (!ok) ++failures;
    };

    // Classification: 404/410 gone, other non-2xx plain error.
    check(isCapabilityGoneStatus(404));
    check(isCapabilityGoneStatus(410));
    check(!isCapabilityGoneStatus(403));
    check(!isCapabilityGoneStatus(200));
    check(classifyCapFetch(404) == CapFetchOutcome::CapabilityGone);
    check(classifyCapFetch(410) == CapFetchOutcome::CapabilityGone);
    check(classifyCapFetch(500) == CapFetchOutcome::HttpError);
    check(classifyCapFetch(200) == CapFetchOutcome::Ok);
    check(classifyCapFetch(204) == CapFetchOutcome::Ok);
    check(capHttpErrorMessage(kSeedCapabilityWhat, 500) ==
          "Seed capability answered HTTP 500");
    check(capHttpErrorMessage(kExtEnvironmentWhat, 503) ==
          "ExtEnvironment answered HTTP 503");

    // Typed exception: permanent, carries status/what, exact message.
    CapabilityGoneException gone(404, kSeedCapabilityWhat);
    check(gone.status() == 404);
    check(gone.capWhat() == "Seed capability");
    const PermanentFailureException& asPermanent = gone;
    check(std::string(asPermanent.what()) ==
          "Seed capability answered HTTP 404 (capability gone)");
    CapabilityGoneException envGoneEx(410, kExtEnvironmentWhat);
    check(std::string(static_cast<const PermanentFailureException&>(
                          envGoneEx)
                          .what()) ==
          "ExtEnvironment answered HTTP 410 (capability gone)");

    // Recovery: permanent = one attempt, _GONE telemetry, no
    // active error/bug report, whatever maxRetries says.
    RecoveryDecision perm = recoveryDecision(
        true, "CAPS_FETCH", "Refresh region capabilities",
        "Seed capability answered HTTP 404 (capability gone)", 3);
    check(!perm.retryable);
    check(perm.maxAttempts == 1);
    check(perm.removeTask);
    check(!perm.raiseActiveError);
    check(perm.telemetryCode == "CAPS_FETCH_GONE");
    check(perm.telemetryMessage ==
          "Refresh region capabilities cannot succeed by retrying: "
          "Seed capability answered HTTP 404 (capability gone)");
    RecoveryDecision permEnv = recoveryDecision(
        true, "ENV_FETCH", "Refresh region environment", "x", 3);
    check(permEnv.telemetryCode == "ENV_FETCH_GONE");
    check(permEnv.maxAttempts == 1);
    // Transient failures keep ordinary retry behaviour.
    RecoveryDecision trans = recoveryDecision(
        false, "CAPS_FETCH", "Refresh region capabilities", "boom", 3);
    check(trans.retryable);
    check(trans.maxAttempts == 3);
    check(trans.raiseActiveError);
    check(trans.telemetryCode == "CAPS_FETCH");

    // Supervisor: stale seed / terminal phase ignored, no count.
    SeedGoneSupervisor sup;
    SeedGoneDecision stale =
        sup.onSeedGone(false, SessionPhase::Active, 1000);
    check(stale.action == SeedGoneAction::IgnoreStaleSeed);
    check(!stale.dropCapabilities && !stale.logTelemetry);
    check(sup.probes() == 0);
    check(sup.onSeedGone(true, SessionPhase::Disconnected, 1000).action ==
          SeedGoneAction::IgnoreTerminalPhase);
    check(sup.onSeedGone(true, SessionPhase::LoggingOut, 1000).action ==
          SeedGoneAction::IgnoreTerminalPhase);
    check(sup.probes() == 0);

    // Probes 1..6 re-probe with doubling backoff base*2^probe;
    // restoring notice on probe 1 only; caps/env dropped and
    // telemetry logged every time.
    const std::int64_t base = 1000;
    for (int probe = 1; probe <= kMaxSeedGoneProbes; ++probe) {
        SeedGoneDecision d =
            sup.onSeedGone(true, SessionPhase::Active, base);
        check(d.action == SeedGoneAction::Reprobe);
        check(d.probe == probe);
        check(d.dropCapabilities && d.clearEnvironmentBase);
        check(d.logTelemetry);
        check(d.telemetryMessage ==
              "Seed capability is gone (probe " + std::to_string(probe) +
                  "/6)");
        check(d.showRestoringNotice == (probe == 1));
        check(!d.showDisconnectedNotice);
        check(d.delayMs == base * (std::int64_t{1} << probe));
    }
    // Seventh gone answer (initial fetch + 6 re-probes) disconnects.
    SeedGoneDecision last = sup.onSeedGone(true, SessionPhase::Active, base);
    check(last.action == SeedGoneAction::DisconnectForRelogin);
    check(last.probe == kMaxSeedGoneProbes + 1);
    check(last.showDisconnectedNotice);
    check(!last.showRestoringNotice);
    check(last.delayMs == 0);
    check(last.dropCapabilities && last.clearEnvironmentBase);
    check(std::string(kSeedGoneDisconnectedNotice) ==
          "The region's capabilities expired and could not be restored");
    check(std::string(kCapsCategory) == "caps");
    check(std::string(kCapsFetchGoneCode) == "CAPS_FETCH_GONE");

    // Success resets the probe budget; zero base = no delay.
    sup.onSeedFetchSuccess();
    check(sup.probes() == 0);
    SeedGoneDecision again = sup.onSeedGone(true, SessionPhase::Active, 0);
    check(again.action == SeedGoneAction::Reprobe);
    check(again.probe == 1);
    check(again.showRestoringNotice);
    check(again.delayMs == 0);

    // Recovery-retry hand-back: swallow, restart caps preserving
    // environment, surface nothing.
    RecoveryHandback hb = recoveryTaskGoneHandback();
    check(hb.swallowGone && hb.restartCaps && hb.preserveEnvironment);
    check(!hb.surfaceError);

    // Gone ExtEnvironment: fetched once, forgotten, never
    // disconnects, current environment kept; base cleared only
    // on match.
    EnvGoneDecision envMatch =
        extEnvironmentGone(std::string("https://caps/env"), "https://caps/env");
    check(envMatch.clearEnvironmentBase);
    check(envMatch.logTelemetry);
    check(!envMatch.enqueueRetry);
    check(envMatch.keepCurrentEnvironment);
    check(!envMatch.disconnectSession);
    EnvGoneDecision envOther =
        extEnvironmentGone(std::string("https://caps/new"), "https://caps/env");
    check(!envOther.clearEnvironmentBase);
    check(!envOther.disconnectSession);
    EnvGoneDecision envNone = extEnvironmentGone(std::nullopt, "https://caps/env");
    check(!envNone.clearEnvironmentBase);
    check(std::string(kEnvironmentCategory) == "environment");
    check(std::string(kEnvFetchGoneCode) == "ENV_FETCH_GONE");
    check(std::string(kEnvFetchGoneMessage) ==
          "ExtEnvironment capability is gone; keeping the current "
          "environment");

    // Teardown clears cap URLs for the next login.
    TeardownCapsDecision td = teardownCaps();
    check(td.clearCapabilities && td.clearEnvironmentBase);

    return {checks, failures};
}

} // namespace linkpoint::caps_gone
