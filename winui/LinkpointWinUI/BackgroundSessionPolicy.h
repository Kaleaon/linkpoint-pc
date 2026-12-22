// BackgroundSessionPolicy.h — Windows mirror of Android
// e2584fd5bd8072965afb53e2838e0ac2734b96fa sub-chunk A
// (Lumiya-style background session / notifications / auto-relogin),
// mirror cycle 426.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no HTTP.
// Desktop translation, not an Android copy: there is no foreground
// service, START_STICKY, WiFi lock, or dataSync timeout on Windows.
// The equivalents pinned here are: closing/minimising to the system
// tray keeps the session alive (explicit Quit / Logout ends it),
// the tray icon carries the status text Android puts on its ongoing
// notification, message notifications are Windows toast
// notifications (activation restores/focuses the window and dismisses
// the toast), and an OS session-end/shutdown stops cleanly instead
// of being killed. The WinUI shell has no live session/chat surface
// yet, so this pins the shared contract for that surface; no live
// wiring is claimed.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::background_session {

// --- Preferences (exact Android keys + defaults) -----------------------------
// Android Prefs.kt in e2584fd5: auto_reconnect=true,
// notify_im_group=true, notify_local_chat=false, keep_wifi_on=true.
// Windows keeps the same keys/defaults; keep_wifi_on is expressed as
// keep-connection-in-tray (no WiFi lock exists or is claimed).

inline constexpr const char* kPrefAutoReconnect = "auto_reconnect";
inline constexpr const char* kPrefNotifyImGroup = "notify_im_group";
inline constexpr const char* kPrefNotifyLocalChat = "notify_local_chat";
inline constexpr const char* kPrefKeepConnection = "keep_wifi_on";

struct Prefs {
    bool autoReconnect = true;
    bool notifyImGroup = true;
    bool notifyLocalChat = false;
    bool keepConnection = true;
};

// Settings toggles. Android's settings UI exposes the first three
// (exact titles/summaries/AutomationId translation of its testTags);
// keep-connection is a pref-only switch on Android, exposed on
// Windows too because tray behaviour must be discoverable there.
inline constexpr const char* kIdAutoReconnectToggle = "settings_auto_reconnect_toggle";
inline constexpr const char* kIdNotifyImGroupToggle = "settings_notify_im_group_toggle";
inline constexpr const char* kIdNotifyLocalChatToggle = "settings_notify_local_chat_toggle";
inline constexpr const char* kIdKeepConnectionToggle = "settings_keep_connection_toggle";

inline constexpr const char* kAutoReconnectTitle = "Auto-Reconnect After Network Change";
inline constexpr const char* kNotifyImGroupTitle = "IM & Group Notifications in Background";
inline constexpr const char* kNotifyLocalChatTitle = "Local Chat Notifications in Background";

inline std::string autoReconnectSummary(bool on) {
    return on ? "Active \xE2\x80\x94 if the connection drops or you switch networks, "
                "Linkpoint logs back in at your last location automatically"
              : "Off \xE2\x80\x94 a dropped connection stays logged out until you sign in again";
}
inline std::string notifyImGroupSummary(bool on) {
    return on ? "Active \xE2\x80\x94 incoming IMs and group chat notify while Linkpoint "
                "runs in the background"
              : "Off \xE2\x80\x94 no message notifications while backgrounded";
}
inline std::string notifyLocalChatSummary(bool on) {
    return on ? "Active \xE2\x80\x94 nearby local chat also notifies while backgrounded"
              : "Off \xE2\x80\x94 nearby chat stays quiet in the background";
}

// --- Window presence / keep-connection (tray translation) --------------------
// Android: MainActivity onStart/onStop flips appInForeground; the
// started foreground service keeps the session on task removal;
// explicit logout stops it. Windows: foreground = a Linkpoint window
// is active; minimised/hidden-to-tray = backgrounded with the session
// alive; explicit Quit/Logout ends the session. Closing the last
// window hides to tray only while keep-connection is on and a session
// is wanted; with it off, close ends the session like a normal app.

enum class Presence { Foreground,
                      BackgroundTray,
                      Closed };

inline bool appInForeground(Presence p) {
    return p == Presence::Foreground;
}

enum class CloseAction { HideToTray,
                         EndSession };
inline CloseAction closeWindowAction(const Prefs& prefs, bool userWantsConnected) {
    return (prefs.keepConnection && userWantsConnected) ? CloseAction::HideToTray
                                                        : CloseAction::EndSession;
}
// Minimise never ends the session on either platform.
inline bool minimiseKeepsSession() {
    return true;
}
// Explicit Quit and explicit Logout always end it, keep-connection
// notwithstanding (Android: logout stops ViewerService).
inline bool explicitQuitEndsSession() {
    return true;
}
// OS session-end/shutdown: stop cleanly (Android 15 dataSync
// onTimeout analogue); never claim a sticky restart afterwards —
// the next login restarts background presence.
inline bool osSessionEndStopsCleanly() {
    return true;
}
inline bool stickyRestartAfterOsStop() {
    return false;
}

// Tray status text (Android ongoing-notification status parts, in
// order): status override ("Reconnecting\xE2\x80\xA6") else "Connected",
// then "Voice active", then now-playing / "Music playing".
inline std::vector<std::string> trayStatusParts(
    const std::optional<std::string>& statusText, bool voiceActive,
    bool mediaActive, const std::optional<std::string>& nowPlaying) {
    std::vector<std::string> parts;
    parts.push_back(statusText && !statusText->empty() ? *statusText : "Connected");
    if (voiceActive) parts.push_back("Voice active");
    if (mediaActive)
        parts.push_back(nowPlaying && !nowPlaying->empty() ? *nowPlaying : "Music playing");
    return parts;
}
inline constexpr const char* kStatusReconnecting = "Reconnecting\xE2\x80\xA6";

// --- Background message notifications ---------------------------------------
// Post only while backgrounded and the session is alive. Kind gating
// is exact: IM + OBJECT_IM follow notifyImGroup, LOCAL follows
// notifyLocalChat, SYSTEM never notifies, outgoing never notifies.
// Group chat follows notifyImGroup.

enum class ChatKind { Im,
                      ObjectIm,
                      Local,
                      System };

inline bool shouldNotify(ChatKind kind, bool outgoing, Presence presence,
                         bool sessionAlive, const Prefs& prefs) {
    if (outgoing || !sessionAlive || appInForeground(presence)) return false;
    switch (kind) {
    case ChatKind::Im:
    case ChatKind::ObjectIm:
        return prefs.notifyImGroup;
    case ChatKind::Local:
        return prefs.notifyLocalChat;
    case ChatKind::System:
        return false;
    }
    return false;
}
inline bool shouldNotifyGroup(bool outgoing, Presence presence, bool sessionAlive,
                              const Prefs& prefs) {
    return !outgoing && sessionAlive && !appInForeground(presence) &&
           prefs.notifyImGroup;
}

// Freshness: the first chat emission is history loaded at login, not
// new mail — it only baselines lastChatId. Later entries with
// id > lastChatId are fresh; lastChatId advances even while
// foreground (Android advances before the foreground check), so
// returning to background never replays foreground-seen mail.
struct ChatFreshness {
    std::int64_t lastChatId = -1;
    bool firstEmission = true;

    // Returns the fresh ids from this emission, in order.
    std::vector<std::int64_t> onEmission(const std::vector<std::int64_t>& ids) {
        if (firstEmission) {
            firstEmission = false;
            if (!ids.empty()) lastChatId = *std::max_element(ids.begin(), ids.end());
            return {};
        }
        std::vector<std::int64_t> fresh;
        for (std::int64_t id : ids)
            if (id > lastChatId) fresh.push_back(id);
        if (!ids.empty())
            lastChatId = std::max(lastChatId, *std::max_element(ids.begin(), ids.end()));
        return fresh;
    }
};

// Group freshness is per-group seen-count: a group first seen
// baselines at its current size (history is not new), later growth
// yields exactly the new tail indices. Counts advance even while
// foreground / notifications off, same no-replay rule as chat.
struct GroupFreshness {
    std::map<std::string, std::size_t> seenCounts;

    // Returns [begin, end) indices of new entries for this group.
    std::pair<std::size_t, std::size_t> onEmission(const std::string& groupId,
                                                   std::size_t listSize) {
        auto it = seenCounts.find(groupId);
        const std::size_t prev = (it == seenCounts.end()) ? listSize : it->second;
        seenCounts[groupId] = listSize;
        return {std::min(prev, listSize), listSize};
    }
};

// Toast content (Android NotificationCompat shape): title falls back
// to "Linkpoint" when blank, body truncated to 240 chars, expanded
// body to 1000, group title "<group> \xC2\xB7 <sender>" with "Group"
// fallback, channel "messages"/"Messages" at default importance.
// Windows: toast group/tag carry the same identity; activation
// restores the window and dismisses the toast (autoCancel).
inline constexpr const char* kToastChannelId = "messages";
inline constexpr const char* kToastChannelName = "Messages";
inline constexpr std::size_t kToastBodyMax = 240;
inline constexpr std::size_t kToastExpandedMax = 1000;

inline std::string toastTitle(const std::string& fromName) {
    const bool blank = fromName.find_first_not_of(" \t\r\n") == std::string::npos;
    return blank ? "Linkpoint" : fromName;
}
inline std::string groupToastTitle(const std::optional<std::string>& groupName,
                                   const std::string& fromName) {
    return (groupName && !groupName->empty() ? *groupName : std::string("Group")) +
           " \xC2\xB7 " + fromName;
}
inline std::string toastBody(const std::string& text) {
    return text.substr(0, kToastBodyMax);
}
inline std::string toastExpandedBody(const std::string& text) {
    return text.substr(0, kToastExpandedMax);
}
// Notification id: 2000 + (hash & 0x3FF); a missing session id hashes
// as 100 on Android. Same conversation replaces its previous toast.
inline int toastId(std::int64_t hash) {
    return 2000 + static_cast<int>(hash & 0x3FF);
}
inline constexpr std::int64_t kMissingSessionHash = 100;
inline bool toastActivationRestoresWindow() {
    return true;
}
inline bool toastDismissedOnActivation() {
    return true;
}

// --- Auto-relogin (final fallback behind PR72 handover) ---------------------
// PR72 handover recovery (NetworkRecoveryPolicy.h) runs first and
// keeps the session RECONNECTING; only a drop to DISCONNECTED after
// having been CONNECTED — handover exhausted / dead seed or circuit
// that cannot rebind — schedules auto-relogin. It is never the first
// response to a network switch, and never runs after explicit
// logout or alt-switch.

inline constexpr int kAutoReloginMaxAttempts = 10;
inline constexpr std::int64_t kAutoReloginDelayMs = 3000;
inline constexpr std::int64_t kAutoReloginResolveWaitMs = 45000;
inline constexpr std::int64_t kAutoReloginPollMs = 500;
inline constexpr const char* kAutoReloginStartLocation = "last";

// Retained credentials: memory-only for the process lifetime, never
// persisted beyond the existing opt-in saved-password store (which
// is only a fallback source when the retained secret is empty).
// Cleared — secret wiped — on explicit logout and on alt-switch,
// which also cancel any pending auto-relogin and clear
// userWantsConnected.
struct RetainedCredentials {
    bool userWantsConnected = false;
    std::optional<std::string> gridKey;
    std::string name;
    std::string secret; // memory-only; see clear()

    void retain(std::string grid, std::string residentName, std::string password) {
        userWantsConnected = true;
        gridKey = std::move(grid);
        name = std::move(residentName);
        secret = std::move(password);
    }
    void clear() {
        userWantsConnected = false;
        // Wipe before release so the secret does not linger in freed
        // memory (desktop hardening of Android's retainedSecret="").
        std::fill(secret.begin(), secret.end(), '\0');
        secret.clear();
        secret.shrink_to_fit();
    }
    // Effective secret: retained first, saved-password fallback.
    std::string effectiveSecret(const std::string& savedPassword) const {
        return secret.empty() ? savedPassword : secret;
    }
};

// Scheduling gate, evaluated on the DISCONNECTED transition:
// wasConnected && userWantsConnected && autoReconnect pref, no
// auto-relogin already active, and a usable grid/name/secret.
inline bool scheduleAutoRelogin(bool wasConnected, const RetainedCredentials& creds,
                                const Prefs& prefs, bool alreadyActive,
                                const std::string& savedPassword) {
    if (!wasConnected || !creds.userWantsConnected || !prefs.autoReconnect) return false;
    if (alreadyActive) return false;
    if (!creds.gridKey) return false;
    if (creds.name.find_first_not_of(" \t\r\n") == std::string::npos) return false;
    return !creds.effectiveSecret(savedPassword).empty();
}

// Per-attempt plan: tray status shows "Reconnecting\xE2\x80\xA6", wait
// 3 s, then — only if still wanted and still DISCONNECTED — login at
// "last" with remember=true, ToS accepted, no MFA token, and
// savePassword following the existing opt-in pref. Then wait up to
// 45 s (500 ms polls) for the attempt to resolve.
struct AutoReloginAttempt {
    std::int64_t delayBeforeMs = kAutoReloginDelayMs;
    const char* startLocation = kAutoReloginStartLocation;
    bool remember = true;
    bool tosAccepted = true;
    bool mfaTokenEmpty = true;
    bool savePassword = false; // set from the opt-in pref
    std::int64_t resolveWaitMs = kAutoReloginResolveWaitMs;
    std::int64_t pollMs = kAutoReloginPollMs;
};
inline AutoReloginAttempt autoReloginAttempt(bool savePasswordEnabled) {
    AutoReloginAttempt a;
    a.savePassword = savePasswordEnabled;
    return a;
}

enum class ReloginDecision {
    Continue,      // proceed / keep waiting
    StopConnected, // success
    StopUnwanted,  // logout, alt-switch, or pref turned off
    StopNeedsMfa,  // MFA demanded: never guess a token
    NextAttempt,   // attempt failed while DISCONNECTED
    GiveUp,        // 10 attempts exhausted
};

// Before each attempt (and after its 3 s delay): stop if no longer
// wanted / pref off / already CONNECTED; after the delay also stop
// unless still DISCONNECTED (something else is recovering).
inline ReloginDecision reloginGate(bool userWantsConnected, bool autoReconnectPref,
                                   bool connected, bool disconnected, bool afterDelay) {
    if (!userWantsConnected || !autoReconnectPref) return ReloginDecision::StopUnwanted;
    if (connected) return ReloginDecision::StopConnected;
    if (afterDelay && !disconnected) return ReloginDecision::StopUnwanted;
    return ReloginDecision::Continue;
}
// While waiting for an attempt to resolve.
inline ReloginDecision reloginResolve(bool connected, bool needsMfa, bool loginFailed,
                                      bool disconnected) {
    if (connected) return ReloginDecision::StopConnected;
    if (needsMfa) return ReloginDecision::StopNeedsMfa;
    if (loginFailed && disconnected) return ReloginDecision::NextAttempt;
    return ReloginDecision::Continue;
}
inline ReloginDecision reloginAfterAttempts(int attemptsDone) {
    return attemptsDone >= kAutoReloginMaxAttempts ? ReloginDecision::GiveUp
                                                   : ReloginDecision::NextAttempt;
}
inline constexpr const char* kAutoReloginGaveUp =
    "Auto-reconnect gave up after 10 attempts";

// Logout / alt-switch both: userWantsConnected=false, retained
// secret cleared, pending auto-relogin cancelled. (Logout also
// records user-initiated so no disconnect notice / relogin follows;
// see NetworkRecoveryPolicy.h.)
struct SessionEndPlan {
    bool clearUserWantsConnected = true;
    bool clearRetainedSecret = true;
    bool cancelAutoRelogin = true;
};
inline SessionEndPlan logoutPlan() {
    return {};
}
inline SessionEndPlan altSwitchPlan() {
    return {};
}

// --- Self-test ----------------------------------------------------------------

inline int runBackgroundSessionPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) { if (!ok) ++failures; };

    // Defaults + keys (exact Android pins).
    Prefs p;
    check(p.autoReconnect && p.notifyImGroup && !p.notifyLocalChat && p.keepConnection);
    check(std::string(kPrefAutoReconnect) == "auto_reconnect");
    check(std::string(kPrefNotifyImGroup) == "notify_im_group");
    check(std::string(kPrefNotifyLocalChat) == "notify_local_chat");
    check(std::string(kPrefKeepConnection) == "keep_wifi_on");
    check(std::string(kIdAutoReconnectToggle) == "settings_auto_reconnect_toggle");
    check(std::string(kIdNotifyImGroupToggle) == "settings_notify_im_group_toggle");
    check(std::string(kIdNotifyLocalChatToggle) == "settings_notify_local_chat_toggle");
    check(autoReconnectSummary(true).find("last location") != std::string::npos);
    check(autoReconnectSummary(false).find("stays logged out") != std::string::npos);
    check(notifyImGroupSummary(true).find("IMs and group chat") != std::string::npos);
    check(notifyImGroupSummary(false).find("no message notifications") != std::string::npos);
    check(notifyLocalChatSummary(true).find("local chat also notifies") != std::string::npos);
    check(notifyLocalChatSummary(false).find("stays quiet") != std::string::npos);

    // Tray / keep-connection translation.
    check(closeWindowAction(p, true) == CloseAction::HideToTray);
    check(closeWindowAction(p, false) == CloseAction::EndSession);
    Prefs noKeep = p;
    noKeep.keepConnection = false;
    check(closeWindowAction(noKeep, true) == CloseAction::EndSession);
    check(minimiseKeepsSession() && explicitQuitEndsSession());
    check(osSessionEndStopsCleanly() && !stickyRestartAfterOsStop());
    check(appInForeground(Presence::Foreground));
    check(!appInForeground(Presence::BackgroundTray));
    auto parts = trayStatusParts(std::nullopt, false, false, std::nullopt);
    check(parts.size() == 1 && parts[0] == "Connected");
    parts = trayStatusParts(std::string(kStatusReconnecting), true, true, std::nullopt);
    check(parts.size() == 3 && parts[1] == "Voice active" && parts[2] == "Music playing");
    parts = trayStatusParts(std::string(""), false, true, std::string("Song"));
    check(parts.size() == 2 && parts[0] == "Connected" && parts[1] == "Song");

    // Notification gating matrix.
    const Presence bg = Presence::BackgroundTray;
    const Presence fg = Presence::Foreground;
    check(shouldNotify(ChatKind::Im, false, bg, true, p));
    check(shouldNotify(ChatKind::ObjectIm, false, bg, true, p));
    check(!shouldNotify(ChatKind::Local, false, bg, true, p)); // default off
    check(!shouldNotify(ChatKind::System, false, bg, true, p));
    check(!shouldNotify(ChatKind::Im, true, bg, true, p));   // outgoing
    check(!shouldNotify(ChatKind::Im, false, fg, true, p));  // foreground
    check(!shouldNotify(ChatKind::Im, false, bg, false, p)); // session dead
    Prefs localOn = p;
    localOn.notifyLocalChat = true;
    check(shouldNotify(ChatKind::Local, false, bg, true, localOn));
    Prefs imOff = p;
    imOff.notifyImGroup = false;
    check(!shouldNotify(ChatKind::Im, false, bg, true, imOff));
    check(shouldNotifyGroup(false, bg, true, p));
    check(!shouldNotifyGroup(false, bg, true, imOff));
    check(!shouldNotifyGroup(true, bg, true, p));
    check(!shouldNotifyGroup(false, fg, true, p));

    // Chat freshness: history baselines, no foreground replay.
    ChatFreshness cf;
    check(cf.onEmission({5, 9, 7}).empty() && cf.lastChatId == 9);
    check(cf.onEmission({9, 10, 11}) == std::vector<std::int64_t>({10, 11}));
    check(cf.onEmission({10, 11}).empty());
    check(cf.onEmission({}).empty() && cf.lastChatId == 11);
    ChatFreshness emptyFirst;
    check(emptyFirst.onEmission({}).empty() && emptyFirst.lastChatId == -1);
    check(emptyFirst.onEmission({1}) == std::vector<std::int64_t>({1}));

    // Group freshness: first sight baselines, growth yields tail.
    GroupFreshness gf;
    check(gf.onEmission("g1", 3) == std::pair<std::size_t, std::size_t>(3, 3));
    check(gf.onEmission("g1", 5) == std::pair<std::size_t, std::size_t>(3, 5));
    check(gf.onEmission("g2", 2) == std::pair<std::size_t, std::size_t>(2, 2));
    check(gf.onEmission("g1", 5) == std::pair<std::size_t, std::size_t>(5, 5));

    // Toast content.
    check(toastTitle("Alice Resident") == "Alice Resident");
    check(toastTitle("  ") == "Linkpoint");
    check(groupToastTitle(std::string("Builders"), "Bob") ==
          std::string("Builders \xC2\xB7 Bob"));
    check(groupToastTitle(std::nullopt, "Bob") == std::string("Group \xC2\xB7 Bob"));
    check(toastBody(std::string(300, 'x')).size() == 240);
    check(toastExpandedBody(std::string(2000, 'x')).size() == 1000);
    check(toastBody("hi") == "hi");
    check(toastId(0) == 2000 && toastId(0x3FF) == 3023 && toastId(0x400) == 2000);
    check(toastId(kMissingSessionHash) == 2100);
    check(toastActivationRestoresWindow() && toastDismissedOnActivation());

    // Retained credentials: memory-only, cleared on logout/alt.
    RetainedCredentials creds;
    check(!creds.userWantsConnected && creds.secret.empty());
    creds.retain("agni", "Test Resident", "secret");
    check(creds.userWantsConnected && creds.effectiveSecret("saved") == "secret");
    creds.clear();
    check(!creds.userWantsConnected && creds.secret.empty());
    check(creds.effectiveSecret("saved") == "saved"); // saved fallback only

    // Scheduling gate.
    creds.retain("agni", "Test Resident", "secret");
    check(scheduleAutoRelogin(true, creds, p, false, ""));
    check(!scheduleAutoRelogin(false, creds, p, false, "")); // never connected
    check(!scheduleAutoRelogin(true, creds, p, true, ""));   // already active
    Prefs noAuto = p;
    noAuto.autoReconnect = false;
    check(!scheduleAutoRelogin(true, creds, noAuto, false, ""));
    RetainedCredentials loggedOut;
    check(!scheduleAutoRelogin(true, loggedOut, p, false, "saved"));
    RetainedCredentials noSecret;
    noSecret.retain("agni", "Test Resident", "");
    check(scheduleAutoRelogin(true, noSecret, p, false, "saved"));
    check(!scheduleAutoRelogin(true, noSecret, p, false, ""));
    RetainedCredentials noGrid;
    noGrid.userWantsConnected = true;
    noGrid.name = "Test Resident";
    noGrid.secret = "secret";
    check(!scheduleAutoRelogin(true, noGrid, p, false, ""));

    // Attempt plan + bounds.
    check(kAutoReloginMaxAttempts == 10 && kAutoReloginDelayMs == 3000);
    auto attempt = autoReloginAttempt(true);
    check(attempt.delayBeforeMs == 3000 && attempt.resolveWaitMs == 45000 &&
          attempt.pollMs == 500);
    check(std::string(attempt.startLocation) == "last");
    check(attempt.remember && attempt.tosAccepted && attempt.mfaTokenEmpty &&
          attempt.savePassword);
    check(!autoReloginAttempt(false).savePassword);

    // Gates / resolve / give-up.
    check(reloginGate(true, true, false, true, false) == ReloginDecision::Continue);
    check(reloginGate(false, true, false, true, false) == ReloginDecision::StopUnwanted);
    check(reloginGate(true, false, false, true, false) == ReloginDecision::StopUnwanted);
    check(reloginGate(true, true, true, false, false) == ReloginDecision::StopConnected);
    check(reloginGate(true, true, false, false, true) == ReloginDecision::StopUnwanted);
    check(reloginGate(true, true, false, true, true) == ReloginDecision::Continue);
    check(reloginResolve(true, false, false, false) == ReloginDecision::StopConnected);
    check(reloginResolve(false, true, false, true) == ReloginDecision::StopNeedsMfa);
    check(reloginResolve(false, false, true, true) == ReloginDecision::NextAttempt);
    check(reloginResolve(false, false, true, false) == ReloginDecision::Continue);
    check(reloginResolve(false, false, false, true) == ReloginDecision::Continue);
    check(reloginAfterAttempts(9) == ReloginDecision::NextAttempt);
    check(reloginAfterAttempts(10) == ReloginDecision::GiveUp);

    // Logout / alt-switch plans.
    auto lo = logoutPlan();
    check(lo.clearUserWantsConnected && lo.clearRetainedSecret && lo.cancelAutoRelogin);
    auto alt = altSwitchPlan();
    check(alt.clearUserWantsConnected && alt.clearRetainedSecret && alt.cancelAutoRelogin);

    return failures;
}

} // namespace linkpoint::background_session
