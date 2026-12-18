// NotificationCenterPolicy.h — Windows mirror of Android PR76
// merge f8a07de4749c724f1da9a63821a3c71abd7771d4 "Implement
// persistent notification center drawer, LoadURL, and script
// debit caution modal" (15 files, +2645/-58), mirror cycle 434.
// Diff pinned via PAT route (gh.py GET, GH_LIMIT=1000000).
//
// Bounded chunk: the shared decision contract, not the Compose
// drawer (NotificationCenterUi.kt, 1,027 lines) and not live
// session wiring. Pinned semantics:
//  - Wire ids (Low): AlertMessage 134 (Trusted, Unencoded),
//    AgentAlertMessage 135 (Trusted, Unencoded), LoadURL 194
//    (Trusted, Zerocoded). AlertMessage body: Message str1, then
//    optional AlertInfo count u8 + (Key str1, Value str1) pairs,
//    read only while bytes remain (missing value -> ""). Agent-
//    AlertMessage: AgentID uuid, Modal bool, Message str1.
//    LoadURL: ObjectName str1, ObjectID uuid, OwnerID uuid,
//    OwnerIsGroup bool, Message str1, URL str1.
//  - ImDialog additions: MESSAGE_BOX 1, GOTO_URL 28,
//    FROM_TASK_AS_ALERT 31. MESSAGE_BOX -> modal alert from
//    sender; FROM_TASK_AS_ALERT -> non-modal object alert;
//    GOTO_URL -> LoadURL path (sender is object+owner).
//    EventQueue equivalents: "AlertMessage" / "AgentAlert-
//    Message" (AlertData[0] or AlertData map; Message, Modal
//    bool-or-nonzero-number) and "LoadURL" (Data[0]/Data/body;
//    ObjectName/ObjectID/OwnerID/OwnerIsGroup/Message/URL,
//    unparseable UUID -> null UUID). Blank alert text dropped.
//  - Record: category ACTIONABLE/LINKS/ALERTS, kind SCRIPT_
//    PERMISSION/WEB_LINK/OFFER/SCRIPT_DIALOG/SIMULATOR_ALERT,
//    status UNREAD/READ/RESOLVED/DISMISSED/EXPIRED. Active =
//    UNREAD or READ; history = the rest. Feed is newest-first,
//    capped at 200 (MAX_HISTORY) on add, on every mutation, on
//    encode and on decode; add de-dupes by id (new copy wins,
//    moves to front). Unread count = UNREAD tally; badge label
//    is none at <=0, the number, or "99+" above 99. Filter tabs
//    All/Actionable/Links/Alerts filter by category (All = all).
//  - Mutations: markRead UNREAD->READ only; markAllRead all
//    UNREAD->READ; dismiss active only -> DISMISSED, summary
//    defaults "Dismissed" (existing summary kept); markWebLink-
//    Opened any status -> RESOLVED "Opened" (as-is); clearRead
//    keeps ONLY UNREAD (read/resolved/dismissed/expired all
//    removed); resolveByReference active only, sets status +
//    summary. Every mutation re-caps, recounts, persists.
//  - Persistence: per-agent snapshot {items, doNotDisturb},
//    key "notifications_<agentId>"; encode caps at 200, decode
//    blank/corrupt -> none, unknown keys ignored, defaults
//    encoded. Restore: sessionBound+active -> EXPIRED
//    "Expired (previous session)" (existing summary kept),
//    DND restored, unread recounted, re-persist iff changed;
//    no snapshot -> empty, DND off. Logout: sessionBound+
//    active -> EXPIRED "Expired (logged out)", persist, then
//    in-memory feed/DND/unread cleared. Drawer + pending web-
//    link modal also close on logout/account switch.
//  - Session-bound: script permissions, script dialogs, and
//    lure/teleport-request offers. Not session-bound: alerts,
//    web links, friend/inventory/group offers. Reference ids:
//    "perm:<taskId>:<itemId>:<questions>",
//    "dlg:<objectId>:<channel>:<receivedAt>", offers use the
//    offer id; record ids "alert:"/"url:"/"notif_perm:"/
//    "notif_dlg:" + seq + ":" + clock, offers "notif_offer:" +
//    offer id. Offer resolution: accept -> RESOLVED "Accepted",
//    decline -> DISMISSED "Declined"; dialog button -> RESOLVED
//    "Selected: <label>", text reply -> RESOLVED "Replied",
//    dialog dismiss -> DISMISSED "Dismissed".
//  - LoadURL validation: trim; empty rejected; any whitespace
//    or ISO control char rejected; only http/https scheme
//    (case-insensitive, stored lowercased) with a non-blank
//    host accepted; valid result keeps the trimmed URL as-is.
//    A rejected link is STILL recorded (host null) and logged;
//    only the open action is gated on Valid. Muted object, or
//    muted non-group owner, suppresses the record entirely.
//    GOTO_URL payload: binaryBucket UTF-8, trailing NULs and
//    whitespace trimmed, wins as URL with message as prompt;
//    else first https?://\S+ in the message (trailing . , ; )
//    stripped from the URL, full match removed from prompt);
//    else prompt = trimmed message, URL empty.
//  - Script permissions (llscriptruntimeperms.h): 19 bits
//    0x0002..0x80000 with pinned labels (see table below);
//    unknown/zero mask -> "Script Permission (0x<hex>)",
//    lowercase unpadded hex. Caution mask = DEBIT 0x0002 |
//    PRIVILEGED_DEBIT 0x80000. Debit title "L$ Debit Permission
//    Warning", other caution "Elevated Script Permission
//    Warning", else "Script Permission Request". Answering
//    logs "[Script Security Audit] " (caution) or "[Script
//    Permissions] " + Granted/Denied + labels + object/owner
//    (blank -> "Scripted Object"/"Unknown") and resolves the
//    record with summary Granted/Denied.
//  - Do Not Disturb: suppresses offers banner, script-dialog
//    card and non-caution script-permission banner; caution
//    prompts ALWAYS show the modal (first caution prompt wins,
//    even under DND); everything still queues into the center.
//    DND persists per agent.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP, no JSON. Desktop translation, not an Android copy: on
// Windows this policy sits beside the future WinUI notification
// surface (taskbar/tray badge + flyout drawer, keyboard-first
// list, modal caution dialog, default-browser open only after
// host confirmation); the base DLL/session layer owns UDP/caps
// and the per-agent store (JSON codec is a base candidate —
// core NotificationModels is NOT in linkpoint-base yet, U-67).
// UNVERIFIED-ON-WINDOWS until compiled with MSVC/WinUI.

#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "AsciiStringUtils.h"

namespace linkpoint::notification_center {

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

// --- Wire / dialog ids ----------------------------------------------
inline constexpr int kAlertMessage = 134;
inline constexpr int kAgentAlertMessage = 135;
inline constexpr int kLoadUrl = 194;
inline constexpr int kImMessageBox = 1;
inline constexpr int kImGotoUrl = 28;
inline constexpr int kImFromTaskAsAlert = 31;
inline constexpr int kMaxHistory = 200;
inline constexpr int kBadgeCap = 99;

inline std::string orBlank(const std::string& s, const char* fallback) {
    return ascii::isBlank(s) ? std::string(fallback) : s;
}

// --- Record model -----------------------------------------------------
enum class Category { Actionable,
                      Links,
                      Alerts };
enum class Kind {
    ScriptPermission,
    WebLink,
    Offer,
    ScriptDialog,
    SimulatorAlert
};
enum class Status { Unread,
                    Read,
                    Resolved,
                    Dismissed,
                    Expired };
enum class FilterTab { All,
                       Actionable,
                       Links,
                       Alerts };

struct Record {
    std::string id;
    Category category = Category::Alerts;
    Kind kind = Kind::SimulatorAlert;
    std::string title;
    std::string subtitle;
    std::string body;
    std::int64_t timestampMs = 0;
    Status status = Status::Unread;
    std::optional<std::string> resolutionSummary;
    bool requiresCaution = false;
    bool modal = false;
    std::optional<std::string> url;
    std::optional<std::string> host;
    std::optional<std::string> senderId;
    std::optional<std::string> senderName;
    bool senderIsObject = false;
    std::optional<std::string> referenceId;
    bool sessionBound = false;
};
inline bool isActive(const Record& r) {
    return r.status == Status::Unread || r.status == Status::Read;
}
inline bool isHistory(const Record& r) {
    return !isActive(r);
}

inline std::vector<Record> capped(std::vector<Record> items) {
    if (static_cast<int>(items.size()) > kMaxHistory)
        items.resize(static_cast<std::size_t>(kMaxHistory));
    return items;
}
inline int unreadCount(const std::vector<Record>& items) {
    int n = 0;
    for (const auto& r : items)
        if (r.status == Status::Unread) ++n;
    return n;
}
inline std::optional<std::string> badgeLabel(int unread) {
    if (unread <= 0) return std::nullopt;
    if (unread > kBadgeCap) return std::string("99+");
    return std::to_string(unread);
}
inline std::vector<Record> filtered(const std::vector<Record>& items,
                                    FilterTab tab) {
    if (tab == FilterTab::All) return items;
    const Category want = tab == FilterTab::Actionable
                              ? Category::Actionable
                          : tab == FilterTab::Links ? Category::Links
                                                    : Category::Alerts;
    std::vector<Record> out;
    for (const auto& r : items)
        if (r.category == want) out.push_back(r);
    return out;
}

// --- Mutations (each result is re-capped; caller recounts/persists) ---
inline std::vector<Record> addNotification(std::vector<Record> items,
                                           const Record& record) {
    std::vector<Record> out;
    out.push_back(record);
    for (const auto& r : items)
        if (r.id != record.id) out.push_back(r);
    return capped(std::move(out));
}
inline std::vector<Record> markRead(std::vector<Record> items,
                                    const std::string& id) {
    for (auto& r : items)
        if (r.id == id && r.status == Status::Unread)
            r.status = Status::Read;
    return capped(std::move(items));
}
inline std::vector<Record> markAllRead(std::vector<Record> items) {
    for (auto& r : items)
        if (r.status == Status::Unread) r.status = Status::Read;
    return capped(std::move(items));
}
inline std::vector<Record> dismiss(std::vector<Record> items,
                                   const std::string& id) {
    for (auto& r : items)
        if (r.id == id && isActive(r)) {
            r.status = Status::Dismissed;
            if (!r.resolutionSummary) r.resolutionSummary = "Dismissed";
        }
    return capped(std::move(items));
}
inline std::vector<Record> markWebLinkOpened(std::vector<Record> items,
                                             const std::string& id) {
    for (auto& r : items)
        if (r.id == id) {
            r.status = Status::Resolved;
            r.resolutionSummary = "Opened";
        }
    return capped(std::move(items));
}
inline std::vector<Record> clearRead(const std::vector<Record>& items) {
    std::vector<Record> out;
    for (const auto& r : items)
        if (r.status == Status::Unread) out.push_back(r);
    return capped(std::move(out));
}
inline std::vector<Record> resolveByReference(std::vector<Record> items,
                                              const std::string& refId,
                                              Status status,
                                              const std::string& summary) {
    for (auto& r : items)
        if (r.referenceId && *r.referenceId == refId && isActive(r)) {
            r.status = status;
            r.resolutionSummary = summary;
        }
    return capped(std::move(items));
}

// --- Restore / logout expiry ------------------------------------------
struct RestoreResult {
    std::vector<Record> items;
    bool doNotDisturb = false;
    bool changed = false; // re-persist iff true
};
inline RestoreResult restore(
    const std::optional<std::pair<std::vector<Record>, bool>>& stored) {
    RestoreResult out;
    if (!stored) return out;
    out.doNotDisturb = stored->second;
    out.items = capped(stored->first);
    for (auto& r : out.items)
        if (r.sessionBound && isActive(r)) {
            r.status = Status::Expired;
            if (!r.resolutionSummary)
                r.resolutionSummary = "Expired (previous session)";
            out.changed = true;
        }
    return out;
}
inline std::vector<Record> expireOnLogout(std::vector<Record> items) {
    for (auto& r : items)
        if (r.sessionBound && isActive(r)) {
            r.status = Status::Expired;
            if (!r.resolutionSummary)
                r.resolutionSummary = "Expired (logged out)";
        }
    return capped(std::move(items));
}
inline std::string storeKey(const std::string& agentId) {
    return "notifications_" + agentId;
}
inline bool decodeYieldsNone(const std::string& raw, bool parseOk) {
    return ascii::isBlank(raw) || !parseOk;
}

// --- Reference / record ids -------------------------------------------
inline std::string scriptPermissionRefId(const std::string& taskId,
                                         const std::string& itemId,
                                         int questions) {
    return "perm:" + taskId + ":" + itemId + ":" +
           std::to_string(questions);
}
inline std::string scriptDialogRefId(const std::string& objectId,
                                     int channel,
                                     std::int64_t receivedAt) {
    return "dlg:" + objectId + ":" + std::to_string(channel) + ":" +
           std::to_string(receivedAt);
}
inline bool offerIsSessionBound(bool isLure, bool isTeleportRequest) {
    return isLure || isTeleportRequest;
}

// --- LoadURL validation -------------------------------------------------
struct LoadUrlResult {
    bool valid = false;
    std::string url;    // trimmed, as-is (valid only)
    std::string scheme; // lowercased (valid only)
    std::string host;   // valid only
    std::string reason; // rejected only
};
inline LoadUrlResult validateLoadUrl(const std::optional<std::string>& raw) {
    LoadUrlResult out;
    const std::string t = ascii::trim(raw.value_or(""));
    if (t.empty()) {
        out.reason = "Empty URL";
        return out;
    }
    for (char ch : t) {
        const auto c = static_cast<unsigned char>(ch);
        if (c <= 0x20 || c == 0x7F) {
            out.reason =
                "URL contains invalid whitespace or control characters";
            return out;
        }
    }
    const auto colon = t.find(':');
    if (colon == std::string::npos || colon == 0) {
        out.reason = "Missing URL scheme";
        return out;
    }
    const std::string scheme = ascii::lowerAscii(t.substr(0, colon));
    if (scheme != "https" && scheme != "http") {
        out.reason = "Unsupported scheme '" + scheme +
                     "' (only https and http are allowed)";
        return out;
    }
    // java.net.URI host: only from a //authority; user-info and
    // port are stripped, [ipv6] kept bracketless.
    std::string host;
    const std::string rest = t.substr(colon + 1);
    if (rest.rfind("//", 0) == 0) {
        std::string authority = rest.substr(2);
        authority = authority.substr(
            0, authority.find_first_of("/?#"));
        const auto at = authority.rfind('@');
        if (at != std::string::npos) authority = authority.substr(at + 1);
        if (!authority.empty() && authority.front() == '[') {
            const auto close = authority.find(']');
            if (close != std::string::npos)
                host = authority.substr(1, close - 1);
        } else {
            host = authority.substr(0, authority.find(':'));
        }
    }
    if (ascii::isBlank(host)) {
        out.reason = "URL must include a destination host";
        return out;
    }
    out.valid = true;
    out.url = t;
    out.scheme = scheme;
    out.host = host;
    return out;
}
inline bool loadUrlSuppressedByMute(bool objectMuted, bool ownerIsGroup,
                                    bool ownerIsNull, bool ownerMuted) {
    return objectMuted || (!ownerIsGroup && !ownerIsNull && ownerMuted);
}

// GOTO_URL payload: returns {prompt, url}.
inline std::pair<std::string, std::string> parseGotoUrlPayload(
    const std::string& message, const std::string& binaryBucket) {
    std::string bucket = binaryBucket;
    while (!bucket.empty() && bucket.back() == '\0') bucket.pop_back();
    bucket = ascii::trim(bucket);
    if (!bucket.empty()) return {ascii::trim(message), bucket};
    const std::string lower = ascii::lowerAscii(message);
    std::size_t pos = lower.find("https://");
    std::size_t schemeLen = 8;
    const std::size_t httpPos = lower.find("http://");
    if (httpPos != std::string::npos &&
        (pos == std::string::npos || httpPos < pos)) {
        pos = httpPos;
        schemeLen = 7;
    }
    if (pos == std::string::npos) return {ascii::trim(message), ""};
    std::size_t end = pos + schemeLen;
    while (end < message.size() &&
           message[end] != ' ' && message[end] != '\t' &&
           message[end] != '\r' && message[end] != '\n')
        ++end;
    std::string url = message.substr(pos, end - pos);
    while (!url.empty() &&
           std::string(".,;)").find(url.back()) != std::string::npos)
        url.pop_back();
    const std::string prompt =
        ascii::trim(message.substr(0, pos) + message.substr(end));
    return {prompt, url};
}

// --- Script permissions -------------------------------------------------
inline constexpr int kPermDebit = 0x0002;
inline constexpr int kPermPrivilegedDebit = 0x80000;
inline constexpr int kCautionPermissions =
    kPermDebit | kPermPrivilegedDebit;
inline bool requiresCaution(int questions) {
    return (questions & kCautionPermissions) != 0;
}
inline bool isDebitRequest(int questions) {
    return (questions & kPermDebit) != 0;
}
inline std::vector<std::string> permissionLabels(int questions) {
    static const std::pair<int, const char*> kTable[] = {
        {0x0002, "Debit L$"},
        {0x0004, "Take Controls"},
        {0x0008, "Remap Controls"},
        {0x0010, "Animate Avatar"},
        {0x0020, "Attach to Avatar"},
        {0x0040, "Release Ownership"},
        {0x0080, "Change Links"},
        {0x0100, "Change Joints"},
        {0x0200, "Change Permissions"},
        {0x0400, "Track Camera"},
        {0x0800, "Control Camera"},
        {0x1000, "Teleport"},
        {0x2000, "Experience"},
        {0x4000, "Manage Estate"},
        {0x8000, "Override Animations"},
        {0x10000, "Return Objects"},
        {0x20000, "Force Sit Avatar"},
        {0x40000, "Change Environment"},
        {0x80000, "Transfer L$ (Elevated)"},
    };
    std::vector<std::string> out;
    for (const auto& [bit, label] : kTable)
        if (questions & bit) out.emplace_back(label);
    if (out.empty()) {
        // Kotlin Int.toString(16): lowercase, unpadded, signed.
        const bool neg = questions < 0;
        unsigned v = neg ? static_cast<unsigned>(-static_cast<std::int64_t>(
                               questions))
                         : static_cast<unsigned>(questions);
        std::string hex = v == 0 ? "0" : "";
        while (v != 0) {
            const unsigned d = v & 0xF;
            hex.insert(hex.begin(),
                       static_cast<char>(d < 10 ? '0' + d
                                                : 'a' + (d - 10)));
            v >>= 4;
        }
        out.push_back("Script Permission (0x" +
                      std::string(neg ? "-" : "") + hex + ")");
    }
    return out;
}
inline std::string joinLabels(const std::vector<std::string>& labels) {
    std::string out;
    for (std::size_t i = 0; i < labels.size(); ++i) {
        if (i) out += ", ";
        out += labels[i];
    }
    return out;
}
inline const char* permissionTitle(int questions) {
    if (isDebitRequest(questions)) return "L$ Debit Permission Warning";
    if (requiresCaution(questions))
        return "Elevated Script Permission Warning";
    return "Script Permission Request";
}
inline std::string permissionBody(int questions) {
    if (isDebitRequest(questions))
        return "Granting Debit L$ lets this script take L$ from your "
               "account. Deny unless you trust the owner.";
    if (requiresCaution(questions))
        return "This script requests elevated permissions (" +
               joinLabels(permissionLabels(questions)) +
               "). Deny unless you trust the owner.";
    return "Requests: " + joinLabels(permissionLabels(questions));
}
inline std::string permissionAuditLine(bool grant, int questions,
                                       const std::string& objectName,
                                       const std::string& objectOwner) {
    return std::string(requiresCaution(questions)
                           ? "[Script Security Audit] "
                           : "[Script Permissions] ") +
           (grant ? "Granted " : "Denied ") +
           joinLabels(permissionLabels(questions)) + " for " +
           orBlank(objectName, "Scripted Object") + " (Owner: " +
           orBlank(objectOwner, "Unknown") + ")";
}

// --- Alert / link record titles -----------------------------------------
inline const char* alertTitle(bool senderIsObject) {
    return senderIsObject ? "Object Alert" : "Simulator Alert";
}
inline std::optional<std::string> alertSystemLine(
    const std::string& message, bool senderIsObject,
    const std::string& senderName) {
    const std::string clean = ascii::trim(message);
    if (clean.empty()) return std::nullopt;
    const std::string subtitle = ascii::trim(senderName);
    // Android uses a U+00B7 separator; escaped to keep ASCII source.
    if (!subtitle.empty())
        return "[" + std::string(alertTitle(senderIsObject)) +
               " \xC2\xB7 " + subtitle + "] " + clean;
    return "[" + std::string(alertTitle(senderIsObject)) + "] " + clean;
}

// --- Do Not Disturb surface rules ---------------------------------------
enum class PermissionSurface { None,
                               Banner,
                               CautionModal };
inline PermissionSurface permissionSurface(
    const std::vector<int>& pendingQuestions, bool doNotDisturb) {
    for (int q : pendingQuestions)
        if (requiresCaution(q)) return PermissionSurface::CautionModal;
    if (doNotDisturb || pendingQuestions.empty())
        return PermissionSurface::None;
    return PermissionSurface::Banner;
}
inline bool offersBannerShown(bool doNotDisturb) {
    return !doNotDisturb;
}
inline bool scriptDialogCardShown(bool doNotDisturb) {
    return !doNotDisturb;
}

// --- Self-test ------------------------------------------------------------
inline SelfTestResult notificationCenterSelfTest() {
    SelfTestResult r;
    auto check = [&](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    check(kAlertMessage == 134 && kAgentAlertMessage == 135 &&
          kLoadUrl == 194);
    check(kImMessageBox == 1 && kImGotoUrl == 28 &&
          kImFromTaskAsAlert == 31);
    check(kMaxHistory == 200 && kBadgeCap == 99);
    Record a;
    a.id = "a";
    Record b;
    b.id = "b";
    b.category = Category::Links;
    b.kind = Kind::WebLink;
    check(isActive(a) && !isHistory(a));
    a.status = Status::Resolved;
    check(!isActive(a) && isHistory(a));
    a.status = Status::Unread;
    // Add: newest first, de-dupe by id, cap 200.
    auto items = addNotification({}, a);
    items = addNotification(items, b);
    check(items.size() == 2 && items[0].id == "b");
    Record a2 = a;
    a2.title = "new";
    items = addNotification(items, a2);
    check(items.size() == 2 && items[0].id == "a" &&
          items[0].title == "new");
    std::vector<Record> many;
    for (int i = 0; i < 250; ++i) {
        Record x;
        x.id = "n" + std::to_string(i);
        many = addNotification(many, x);
    }
    check(many.size() == 200 && many[0].id == "n249" &&
          many[199].id == "n50");
    check(unreadCount(items) == 2);
    check(!badgeLabel(0) && !badgeLabel(-3));
    check(badgeLabel(1) == std::optional<std::string>("1"));
    check(badgeLabel(99) == std::optional<std::string>("99"));
    check(badgeLabel(100) == std::optional<std::string>("99+"));
    check(filtered(items, FilterTab::All).size() == 2);
    check(filtered(items, FilterTab::Links).size() == 1);
    check(filtered(items, FilterTab::Alerts).size() == 1);
    check(filtered(items, FilterTab::Actionable).empty());
    // Mutations.
    auto m = markRead(items, "a");
    check(m[0].status == Status::Read && unreadCount(m) == 1);
    check(markRead(m, "a")[0].status == Status::Read);
    check(unreadCount(markAllRead(items)) == 0);
    auto d = dismiss(items, "b");
    check(d[1].status == Status::Dismissed &&
          d[1].resolutionSummary ==
              std::optional<std::string>("Dismissed"));
    check(dismiss(d, "b")[1].status == Status::Dismissed);
    Record kept = b;
    kept.resolutionSummary = "Declined";
    check(dismiss({kept}, "b")[0].resolutionSummary ==
          std::optional<std::string>("Declined"));
    auto opened = markWebLinkOpened(d, "b");
    check(opened[1].status == Status::Resolved &&
          opened[1].resolutionSummary ==
              std::optional<std::string>("Opened"));
    auto cleared = clearRead(m);
    check(cleared.size() == 1 && cleared[0].id == "b");
    Record ref = a;
    ref.referenceId = "perm:t:i:2";
    auto resolved = resolveByReference({ref}, "perm:t:i:2",
                                       Status::Resolved, "Denied");
    check(resolved[0].status == Status::Resolved &&
          resolved[0].resolutionSummary ==
              std::optional<std::string>("Denied"));
    check(resolveByReference(resolved, "perm:t:i:2", Status::Dismissed,
                             "x")[0]
              .status == Status::Resolved);
    check(resolveByReference({ref}, "other", Status::Resolved, "x")[0]
              .status == Status::Unread);
    // Restore / logout.
    Record bound = a;
    bound.sessionBound = true;
    Record link = b;
    auto restored = restore(std::make_pair(
        std::vector<Record>{bound, link}, true));
    check(restored.changed && restored.doNotDisturb);
    check(restored.items[0].status == Status::Expired &&
          restored.items[0].resolutionSummary ==
              std::optional<std::string>("Expired (previous session)"));
    check(restored.items[1].status == Status::Unread);
    check(unreadCount(restored.items) == 1);
    auto empty = restore(std::nullopt);
    check(empty.items.empty() && !empty.doNotDisturb && !empty.changed);
    Record doneBound = bound;
    doneBound.status = Status::Resolved;
    check(!restore(std::make_pair(std::vector<Record>{doneBound},
                                  false))
               .changed);
    auto loggedOut = expireOnLogout({bound, link});
    check(loggedOut[0].status == Status::Expired &&
          loggedOut[0].resolutionSummary ==
              std::optional<std::string>("Expired (logged out)"));
    check(loggedOut[1].status == Status::Unread);
    check(storeKey("agent-1") == "notifications_agent-1");
    check(decodeYieldsNone("  ", true));
    check(decodeYieldsNone("{bad", false));
    check(!decodeYieldsNone("{}", true));
    check(scriptPermissionRefId("t", "i", 2) == "perm:t:i:2");
    check(scriptDialogRefId("o", -7, 123) == "dlg:o:-7:123");
    check(offerIsSessionBound(true, false));
    check(offerIsSessionBound(false, true));
    check(!offerIsSessionBound(false, false));
    // LoadURL validation.
    auto https = validateLoadUrl(
        std::string("https://marketplace.secondlife.com/orders?id=42"));
    check(https.valid && https.scheme == "https" &&
          https.host == "marketplace.secondlife.com");
    auto http = validateLoadUrl(std::string("  HTTP://Example.ORG/help "));
    check(http.valid && http.scheme == "http" &&
          http.host == "Example.ORG" &&
          http.url == "HTTP://Example.ORG/help");
    check(validateLoadUrl(std::string("https://user@h.example:8443/x"))
              .host == "h.example");
    check(validateLoadUrl(std::string("https://[::1]:8080/x")).host ==
          "::1");
    check(!validateLoadUrl(std::nullopt).valid);
    check(validateLoadUrl(std::string("")).reason == "Empty URL");
    check(validateLoadUrl(std::string("https://exa mple.com")).reason ==
          "URL contains invalid whitespace or control characters");
    check(!validateLoadUrl(std::string("javascript:alert(1)")).valid);
    check(!validateLoadUrl(std::string("file:///etc/passwd")).valid);
    check(!validateLoadUrl(std::string("secondlife:///app/agent")).valid);
    check(validateLoadUrl(std::string("example.com/no-scheme")).reason ==
          "Missing URL scheme");
    check(validateLoadUrl(std::string("https:///path-only")).reason ==
          "URL must include a destination host");
    check(validateLoadUrl(std::string("https:opaque")).reason ==
          "URL must include a destination host");
    check(loadUrlSuppressedByMute(true, false, false, false));
    check(loadUrlSuppressedByMute(false, false, false, true));
    check(!loadUrlSuppressedByMute(false, true, false, true));
    check(!loadUrlSuppressedByMute(false, false, true, true));
    check(!loadUrlSuppressedByMute(false, false, false, false));
    // GOTO_URL payload.
    auto bucket = parseGotoUrlPayload("Visit us",
                                      std::string("https://x.example/\0\0", 19));
    check(bucket.first == "Visit us" &&
          bucket.second == "https://x.example/");
    auto inlineUrl =
        parseGotoUrlPayload("See https://x.example/a, thanks", "");
    check(inlineUrl.second == "https://x.example/a");
    check(inlineUrl.first == "See  thanks");
    auto none = parseGotoUrlPayload("  no link here ", "");
    check(none.first == "no link here" && none.second.empty());
    auto firstWins = parseGotoUrlPayload(
        "http://a.example then https://b.example", "");
    check(firstWins.second == "http://a.example");
    // Script permissions.
    check(kCautionPermissions == 0x80002);
    check(requiresCaution(0x0002) && isDebitRequest(0x0002));
    check(requiresCaution(0x80000) && !isDebitRequest(0x80000));
    check(!requiresCaution(0x0080 | 0x8000 | 0x10000));
    check(permissionLabels(0x0080) ==
          std::vector<std::string>{"Change Links"});
    check(permissionLabels(0x8000) ==
          std::vector<std::string>{"Override Animations"});
    check(permissionLabels(0x10000) ==
          std::vector<std::string>{"Return Objects"});
    check(permissionLabels(0x0002 | 0x0010) ==
          (std::vector<std::string>{"Debit L$", "Animate Avatar"}));
    check(permissionLabels(0xFFFFF).size() == 19);
    check(permissionLabels(0) ==
          std::vector<std::string>{"Script Permission (0x0)"});
    check(permissionLabels(0x100000) ==
          std::vector<std::string>{"Script Permission (0x100000)"});
    check(std::string(permissionTitle(0x0002)) ==
          "L$ Debit Permission Warning");
    check(std::string(permissionTitle(0x80000)) ==
          "Elevated Script Permission Warning");
    check(std::string(permissionTitle(0x0010)) ==
          "Script Permission Request");
    check(permissionBody(0x0002).find("take L$") != std::string::npos);
    check(permissionBody(0x80000).find("Transfer L$ (Elevated)") !=
          std::string::npos);
    check(permissionBody(0x0010) == "Requests: Animate Avatar");
    check(permissionAuditLine(false, 0x0002, "Prize Chair",
                              "Vex Resident") ==
          "[Script Security Audit] Denied Debit L$ for Prize Chair "
          "(Owner: Vex Resident)");
    check(permissionAuditLine(true, 0x0010, "", "") ==
          "[Script Permissions] Granted Animate Avatar for Scripted "
          "Object (Owner: Unknown)");
    // Alerts + DND surfaces.
    check(std::string(alertTitle(true)) == "Object Alert");
    check(std::string(alertTitle(false)) == "Simulator Alert");
    check(!alertSystemLine("  ", false, ""));
    check(alertSystemLine("Restart soon", false, "") ==
          std::optional<std::string>("[Simulator Alert] Restart soon"));
    check(alertSystemLine("Hi", true, "Kiosk") ==
          std::optional<std::string>("[Object Alert \xC2\xB7 Kiosk] Hi"));
    check(permissionSurface({}, false) == PermissionSurface::None);
    check(permissionSurface({0x0010}, false) ==
          PermissionSurface::Banner);
    check(permissionSurface({0x0010}, true) == PermissionSurface::None);
    check(permissionSurface({0x0010, 0x0002}, true) ==
          PermissionSurface::CautionModal);
    check(permissionSurface({0x80000}, false) ==
          PermissionSurface::CautionModal);
    check(offersBannerShown(false) && !offersBannerShown(true));
    check(scriptDialogCardShown(false) && !scriptDialogCardShown(true));
    return r;
}

} // namespace linkpoint::notification_center
