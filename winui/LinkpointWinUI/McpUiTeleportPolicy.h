// McpUiTeleportPolicy.h -- Windows mirror cycle 447, sub-chunk C
// UI/data of Android commit
// 5959400e1f409846bf418f3b11eb1c38b9743f84 "feat(mcp): add MCP
// relay client, test runner, and session bridge enhancements"
// (parent e3118eced080e630a28cb6dcabab593f97370035). Pinned via
// PAT route (gh.py GET, GH_LIMIT=2000000). In scope:
// McpControlCenterScreen.kt (+270/-36), TeleportHistoryDropdown.kt
// (new, +408), TeleportModalSheet.kt (+209/-27), Root.kt
// (+107/-52, mostly re-indent around the new approval overlay),
// Prefs.kt (+46), SavedAccountProfiles.kt (+58 RecentTeleportCodec),
// InventoryActionLogic.kt (+35/-3), LoginScreen.kt (+32/-3),
// WorldScreen.kt (+38/-1), OutfitBomDialogs.kt (+28/-19),
// MoreScreens.kt (+18), AutoBugReporter.kt (+4). PLUS the pulled-
// forward sub-chunk D contract credited here so cycle 448 does not
// re-mirror it: Models.kt TeleportHistoryEntry/Filter (+156/-4
// file total) and InventoryState resolveItem/linkTargetId/
// effectiveAssetType link-chain. Sub-chunk A was cycle 445
// (McpRelayPolicy.h: scope labels/summaries + URL validation reused
// here), B was cycle 446 (McpAppShellPolicy.h). The link-chain
// implementation itself already landed in cycle 420
// (WearableResolutionPolicy.h, from a later Android commit); this
// leg credits the 5959400e Models.kt form and pins its vectors
// against that implementation rather than duplicating it.
// Pure C++ contract: no WinRT/XAML/sockets -- the shell owns the
// WinUI controls, DispatcherQueue marshaling, settings storage and
// clipboard; decisions, constants and exact strings live here.
// Contract-only: no live MCP control-center / teleport-history
// surface on Windows yet. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
// compile in this sandbox).
//
// Windows translation, not a copy: Compose dp become WinUI
// effective pixels 1:1 (48 dp targets stay 48 epx, above the
// Windows 40 epx floor); FilterChip row becomes a horizontally
// scrolling selector, dropdowns become flyout/list surfaces driven
// by mouse + keyboard (search box keeps focus, Enter selects);
// "Keystore Bearer" wording becomes Credential Manager; Android
// animator-duration-scale reduced-motion becomes the Windows
// "show animations" setting mapped to the same scale<=0 rule.
// Thresholds, gate order, defaults and strings are otherwise
// exact, including quirks noted inline (mergeRecent with
// maxEntries<=0 still returns one entry; codec decode keeps
// entries past the sixth pipe field by ignoring them).

#pragma once

#include <algorithm>
#include <charconv>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "AsciiStringUtils.h"
#include "McpRelayPolicy.h"
#include "WearableResolutionPolicy.h"

namespace linkpoint::mcp_ui_teleport {

using mcp_relay::AccessScope;
using mcp_relay::PermissionProfile;

// ---- D credit: Models.kt TeleportHistoryEntry / Filter ----

struct TeleportHistoryEntry {
    std::string regionName;
    std::int64_t regionHandle = 0;
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    std::int64_t timestampMs = 0;
};

// Kotlin Float.toInt(): truncates toward zero, saturates, NaN -> 0.
inline std::int32_t floatToIntKotlin(float v) {
    if (std::isnan(v)) return 0;
    if (v >= 2147483647.0f) return 2147483647;
    if (v <= -2147483648.0f) return -2147483647 - 1;
    return static_cast<std::int32_t>(v);
}
inline std::string coordinatesLabel(const TeleportHistoryEntry& e) {
    return "(" + std::to_string(floatToIntKotlin(e.x)) + ", " +
           std::to_string(floatToIntKotlin(e.y)) + ", " +
           std::to_string(floatToIntKotlin(e.z)) + ")";
}
inline std::string displayLabel(const TeleportHistoryEntry& e) {
    return e.regionName + " " + coordinatesLabel(e);
}
inline bool matchesQuery(const TeleportHistoryEntry& e,
                         const std::string& query) {
    const std::string needle = ascii::lowerAscii(
        ascii::trim(query, ascii::kExtendedAsciiWhitespace));
    if (needle.empty()) return true;
    const std::string xi = std::to_string(floatToIntKotlin(e.x));
    const std::string yi = std::to_string(floatToIntKotlin(e.y));
    const std::string zi = std::to_string(floatToIntKotlin(e.z));
    const std::string regionLower = ascii::lowerAscii(e.regionName);
    const std::string coordsSlash = xi + "/" + yi + "/" + zi;
    const std::string coordsComma = xi + ", " + yi + ", " + zi;
    const std::string slurlLike = regionLower + "/" + coordsSlash;
    return regionLower.find(needle) != std::string::npos ||
           coordsComma.find(needle) != std::string::npos ||
           coordsSlash.find(needle) != std::string::npos ||
           slurlLike.find(needle) != std::string::npos;
}

inline constexpr std::int32_t kDefaultMaxRecent = 32;
inline constexpr float kSameSpotDistanceSq = 4.0f; // 2 m radius

inline bool isSameSpot(const TeleportHistoryEntry& a,
                       const TeleportHistoryEntry& b) {
    const bool sameRegion =
        (a.regionHandle != 0 && b.regionHandle != 0)
            ? a.regionHandle == b.regionHandle
            : ascii::equalsIgnoreCase(a.regionName, b.regionName);
    if (!sameRegion) return false;
    const float dx = a.x - b.x;
    const float dy = a.y - b.y;
    const float dz = a.z - b.z;
    return (dx * dx + dy * dy + dz * dz) <= kSameSpotDistanceSq;
}

// Newest first, blank region names dropped, same-spot duplicates
// skipped. Kotlin quirk kept: the size check runs after the add,
// so maxEntries <= 0 still yields one entry (when any candidate
// survives the blank filter).
inline std::vector<TeleportHistoryEntry> mergeRecent(
    const std::vector<TeleportHistoryEntry>& incoming,
    const std::vector<TeleportHistoryEntry>& existing,
    std::int32_t maxEntries = kDefaultMaxRecent) {
    std::vector<TeleportHistoryEntry> ordered;
    for (const auto& e : incoming)
        if (!ascii::isBlank(e.regionName, ascii::kExtendedAsciiWhitespace))
            ordered.push_back(e);
    for (const auto& e : existing)
        if (!ascii::isBlank(e.regionName, ascii::kExtendedAsciiWhitespace))
            ordered.push_back(e);
    std::stable_sort(ordered.begin(), ordered.end(),
                     [](const TeleportHistoryEntry& a,
                        const TeleportHistoryEntry& b) {
                         return a.timestampMs > b.timestampMs;
                     });
    std::vector<TeleportHistoryEntry> result;
    for (const auto& candidate : ordered) {
        bool dup = false;
        for (const auto& kept : result)
            if (isSameSpot(kept, candidate)) {
                dup = true;
                break;
            }
        if (dup) continue;
        result.push_back(candidate);
        if (static_cast<std::int64_t>(result.size()) >= maxEntries)
            break;
    }
    return result;
}

// Every whitespace token must match (AND); blank query passes all.
inline std::vector<TeleportHistoryEntry> filterRecent(
    const std::vector<TeleportHistoryEntry>& entries,
    const std::string& query) {
    const std::string trimmed =
        ascii::trim(query, ascii::kExtendedAsciiWhitespace);
    if (trimmed.empty()) return entries;
    std::vector<std::string> tokens;
    std::size_t i = 0;
    while (i < trimmed.size()) {
        while (i < trimmed.size() &&
               (trimmed[i] == ' ' || trimmed[i] == '\t' ||
                trimmed[i] == '\n' || trimmed[i] == '\r' ||
                trimmed[i] == '\f' || trimmed[i] == '\v'))
            ++i;
        const std::size_t start = i;
        while (i < trimmed.size() && trimmed[i] != ' ' &&
               trimmed[i] != '\t' && trimmed[i] != '\n' &&
               trimmed[i] != '\r' && trimmed[i] != '\f' &&
               trimmed[i] != '\v')
            ++i;
        if (i > start) tokens.push_back(trimmed.substr(start, i - start));
    }
    std::vector<TeleportHistoryEntry> out;
    for (const auto& e : entries) {
        bool all = true;
        for (const auto& t : tokens)
            if (!matchesQuery(e, t)) {
                all = false;
                break;
            }
        if (all) out.push_back(e);
    }
    return out;
}

// TeleportHistoryState gained recentLocations beside back/forward.
struct TeleportHistoryState {
    std::vector<TeleportHistoryEntry> backStack;
    std::vector<TeleportHistoryEntry> forwardStack;
    std::vector<TeleportHistoryEntry> recentLocations;
    bool canGoBack() const { return !backStack.empty(); }
    bool canGoForward() const { return !forwardStack.empty(); }
};

// ---- SavedAccountProfiles.kt RecentTeleportCodec (+58) ----
// Pipe codec, one entry per line:
//   esc(region)|handle|x|y|z|timestampMs
// esc: backslash doubled, '|' -> "\p", newline dropped (CR kept).
// unesc: "\\" -> '\', "\p" -> '|', "\<other>" -> <other>, a
// trailing lone backslash is kept verbatim.

inline std::string codecEsc(const std::string& s) {
    std::string out;
    for (char c : s) {
        if (c == '\\') out += "\\\\";
        else if (c == '|') out += "\\p";
        else if (c == '\n') continue;
        else out += c;
    }
    return out;
}
inline std::string codecUnesc(const std::string& s) {
    std::string out;
    std::size_t i = 0;
    while (i < s.size()) {
        if (s[i] == '\\' && i + 1 < s.size()) {
            if (s[i + 1] == '\\') out += '\\';
            else if (s[i + 1] == 'p') out += '|';
            else out += s[i + 1];
            i += 2;
        } else {
            out += s[i];
            ++i;
        }
    }
    return out;
}
// Kotlin Float.toString for the values this codec writes.
inline std::string floatToStringKotlin(float v) {
    if (std::isnan(v)) return "NaN";
    if (std::isinf(v)) return v > 0 ? "Infinity" : "-Infinity";
    char buf[64];
    const auto res = std::to_chars(buf, buf + sizeof(buf), v);
    std::string s(buf, res.ptr);
    if (s.find_first_of(".eE") == std::string::npos) s += ".0";
    return s;
}
inline std::string encodeRecentTeleports(
    const std::vector<TeleportHistoryEntry>& entries) {
    std::string out;
    const std::size_t n =
        std::min(entries.size(),
                 static_cast<std::size_t>(kDefaultMaxRecent));
    for (std::size_t i = 0; i < n; ++i) {
        if (i != 0) out += '\n';
        const auto& e = entries[i];
        out += codecEsc(e.regionName) + "|" +
               std::to_string(e.regionHandle) + "|" +
               floatToStringKotlin(e.x) + "|" +
               floatToStringKotlin(e.y) + "|" +
               floatToStringKotlin(e.z) + "|" +
               std::to_string(e.timestampMs);
    }
    return out;
}
inline bool parseLongStrict(const std::string& s, std::int64_t& out) {
    if (s.empty()) return false;
    const char* begin = s.data();
    const char* end = begin + s.size();
    const auto res = std::from_chars(begin, end, out);
    return res.ec == std::errc() && res.ptr == end;
}
inline bool parseFloatStrict(const std::string& s, float& out) {
    if (s == "NaN") {
        out = std::nanf("");
        return true;
    }
    if (s == "Infinity" || s == "+Infinity") {
        out = HUGE_VALF;
        return true;
    }
    if (s == "-Infinity") {
        out = -HUGE_VALF;
        return true;
    }
    if (s.empty()) return false;
    char* end = nullptr;
    out = std::strtof(s.c_str(), &end);
    return end != nullptr && *end == '\0';
}
// Decode: blank raw -> empty; lines with <6 fields, unparseable
// handle/x/y/z, or blank region are skipped; a bad timestamp
// defaults to 0; fields past the sixth are ignored; the result
// is mergeRecent-normalized (newest first, deduped, capped 32).
inline std::vector<TeleportHistoryEntry> decodeRecentTeleports(
    const std::optional<std::string>& raw) {
    if (!raw.has_value() ||
        ascii::isBlank(*raw, ascii::kExtendedAsciiWhitespace))
        return {};
    std::vector<TeleportHistoryEntry> parsed;
    std::size_t pos = 0;
    while (pos <= raw->size()) {
        const std::size_t nl = raw->find('\n', pos);
        std::string line = raw->substr(
            pos, nl == std::string::npos ? std::string::npos
                                         : nl - pos);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        pos = nl == std::string::npos ? raw->size() + 1 : nl + 1;
        if (ascii::isBlank(line, ascii::kExtendedAsciiWhitespace)) continue;
        std::vector<std::string> parts;
        std::size_t p = 0;
        while (true) {
            const std::size_t bar = line.find('|', p);
            parts.push_back(line.substr(
                p, bar == std::string::npos ? std::string::npos
                                            : bar - p));
            if (bar == std::string::npos) break;
            p = bar + 1;
        }
        if (parts.size() < 6) continue;
        TeleportHistoryEntry e;
        e.regionName = ascii::trim(codecUnesc(parts[0]),
                                   ascii::kExtendedAsciiWhitespace);
        if (!parseLongStrict(parts[1], e.regionHandle)) continue;
        if (!parseFloatStrict(parts[2], e.x)) continue;
        if (!parseFloatStrict(parts[3], e.y)) continue;
        if (!parseFloatStrict(parts[4], e.z)) continue;
        if (!parseLongStrict(parts[5], e.timestampMs))
            e.timestampMs = 0;
        if (ascii::isBlank(e.regionName, ascii::kExtendedAsciiWhitespace))
            continue;
        parsed.push_back(e);
    }
    return mergeRecent(parsed, {});
}

// ---- Prefs.kt (+46) ----

inline constexpr const char* kPrefMcpAccessScope = "mcp_access_scope";
inline constexpr const char* kPrefMcpLanEnabled = "mcp_lan_enabled";
inline constexpr const char* kPrefMcpPublicEndpointUrl =
    "mcp_public_endpoint_url";
inline constexpr const char* kPrefMcpRelayUrl = "mcp_relay_url";
inline constexpr std::size_t kMcpUrlPrefMaxChars = 512;

// Saved scope name wins; unknown/absent falls back to the legacy
// LAN flag (LAN when on, LOOPBACK when off).
inline AccessScope resolveStoredAccessScope(
    const std::optional<std::string>& saved, bool lanEnabled) {
    if (saved.has_value()) {
        for (AccessScope s : {AccessScope::Loopback, AccessScope::Lan,
                              AccessScope::RemotePublic,
                              AccessScope::InternetRelay})
            if (*saved == mcp_relay::accessScopeName(s)) return s;
    }
    return lanEnabled ? AccessScope::Lan : AccessScope::Loopback;
}
// Setter also rewrites the legacy flag: on only for LAN and
// REMOTE_PUBLIC (INTERNET_RELAY turns it off).
inline bool lanFlagForScope(AccessScope s) {
    return s == AccessScope::Lan || s == AccessScope::RemotePublic;
}
// URL prefs: getter trims (absent -> ""); setter trims then caps
// at 512 chars.
inline std::string normalizeMcpUrlPref(const std::string& v) {
    std::string t = ascii::trim(v, ascii::kExtendedAsciiWhitespace);
    if (t.size() > kMcpUrlPrefMaxChars) t.resize(kMcpUrlPrefMaxChars);
    return t;
}
inline std::string storedMcpUrlPref(
    const std::optional<std::string>& raw) {
    return raw.has_value()
               ? ascii::trim(*raw, ascii::kExtendedAsciiWhitespace)
               : std::string();
}
// ChatLogStore.sanitizeKey: trim, lowercase, [^a-z0-9._-] -> '_',
// blank -> "default". Per-grid recent-teleport key below.
inline std::string sanitizeGridKey(const std::string& raw) {
    std::string out;
    for (char c : ascii::lowerAscii(
             ascii::trim(raw, ascii::kExtendedAsciiWhitespace))) {
        const bool ok = (c >= 'a' && c <= 'z') ||
                        (c >= '0' && c <= '9') || c == '.' ||
                        c == '_' || c == '-';
        out += ok ? c : '_';
    }
    return out.empty() ? std::string("default") : out;
}
inline std::string recentTeleportsPrefKey(const std::string& gridKey) {
    return "recent_teleports_" +
           sanitizeGridKey(
               ascii::isBlank(gridKey, ascii::kExtendedAsciiWhitespace)
                   ? "default"
                   : gridKey);
}
// Save path normalizes through mergeRecent before encoding.
inline std::string encodeRecentTeleportsForSave(
    const std::vector<TeleportHistoryEntry>& entries) {
    return encodeRecentTeleports(mergeRecent(entries, {}));
}

// ---- InventoryActionLogic.kt (+35/-3) + D link-chain credit ----
// Models.kt resolveItem / linkTargetId / effectiveAssetType are
// the cycle-420
// wearable_resolution implementation; aliased here under the
// Models.kt names this leg credits.

using wearable_resolution::Inventory;
using wearable_resolution::InventoryItem;
inline InventoryItem stateResolveItem(const Inventory& inv,
                                      const InventoryItem& item) {
    return wearable_resolution::resolveItem(inv, item);
}
inline std::string stateLinkTargetId(const Inventory& inv,
                                     const InventoryItem& item) {
    return wearable_resolution::linkTargetId(inv, item);
}
inline std::int32_t stateEffectiveAssetType(const Inventory& inv,
                                            const InventoryItem& item) {
    return wearable_resolution::effectiveAssetType(inv, item);
}

inline constexpr std::int32_t kAssetTexture = 0;
inline constexpr std::int32_t kAssetLandmark = 3;
inline constexpr std::int32_t kAssetClothing = 5;
inline constexpr std::int32_t kAssetObject = 6;
inline constexpr std::int32_t kAssetNotecard = 7;
inline constexpr std::int32_t kAssetBodyPart = 13;
inline constexpr std::int32_t kAssetAnimation = 20;
inline constexpr std::int32_t kAssetGesture = 21;
inline constexpr std::int32_t kAssetLink = 24;
inline constexpr std::int32_t kAssetLinkFolder = 25;
inline constexpr std::int32_t kAssetMesh = 49;
inline constexpr std::int32_t kAssetSettings = 56;
inline constexpr std::int32_t kAssetMaterial = 57;

inline std::string assetTypeLabel(std::int32_t type) {
    switch (type) {
    case kAssetTexture:
        return "Texture";
    case 1:
        return "Sound";
    case 2:
        return "Calling card";
    case kAssetLandmark:
        return "Landmark";
    case kAssetClothing:
        return "Clothing";
    case kAssetObject:
        return "Object";
    case kAssetNotecard:
        return "Notecard";
    case 10:
        return "Script";
    case kAssetBodyPart:
        return "Body part";
    case kAssetAnimation:
        return "Animation";
    case kAssetGesture:
        return "Gesture";
    case kAssetLink:
        return "Link";
    case kAssetLinkFolder:
        return "Folder link";
    case kAssetMesh:
        return "Mesh";
    case kAssetSettings:
        return "Settings";
    case kAssetMaterial:
        return "Material";
    default:
        return "Item (" + std::to_string(type) + ")";
    }
}
// Link items read "<effective> link" ("Link" when unresolved);
// non-links label the resolved item's type.
inline std::string assetTypeLabel(const Inventory& inv,
                                  const InventoryItem& item) {
    if (item.assetType == kAssetLink) {
        const std::int32_t eff = stateEffectiveAssetType(inv, item);
        if (eff == kAssetLink) return "Link";
        return assetTypeLabel(eff) + " link";
    }
    return assetTypeLabel(stateResolveItem(inv, item).assetType);
}
inline bool isWearableOrAttachable(const Inventory& inv,
                                   const InventoryItem& item) {
    const std::int32_t eff = stateEffectiveAssetType(inv, item);
    return eff == kAssetClothing || eff == kAssetBodyPart ||
           eff == kAssetObject;
}
enum class PrimaryTapDecision {
    OpenLandmarkTeleportConfirm,
    OpenNotecardReader,
    OpenTexturePreview,
    OpenActionSheet,
};
inline PrimaryTapDecision primaryTapDecisionForType(
    std::int32_t assetType) {
    switch (assetType) {
    case kAssetLandmark:
        return PrimaryTapDecision::OpenLandmarkTeleportConfirm;
    case kAssetNotecard:
        return PrimaryTapDecision::OpenNotecardReader;
    case kAssetTexture:
        return PrimaryTapDecision::OpenTexturePreview;
    default:
        return PrimaryTapDecision::OpenActionSheet;
    }
}
inline PrimaryTapDecision primaryTapDecision(
    const InventoryItem& item) {
    return primaryTapDecisionForType(item.assetType);
}
// State form follows loaded AT_LINK targets (resolved type, not
// the invType effective-type fallback).
inline PrimaryTapDecision primaryTapDecision(
    const Inventory& inv, const InventoryItem& item) {
    return primaryTapDecisionForType(stateResolveItem(inv, item).assetType);
}

// ---- AutoBugReporter.kt (+4) ----

inline constexpr std::int32_t kMaxBreadcrumbs = 60;
inline constexpr std::int32_t kRecentBreadcrumbsDefaultLimit = 30;
// recentBreadcrumbs: last `limit` entries, limit coerced 1..60.
inline std::int32_t recentBreadcrumbsTake(
    std::int32_t available,
    std::int32_t limit = kRecentBreadcrumbsDefaultLimit) {
    const std::int32_t coerced =
        std::max(1, std::min(limit, kMaxBreadcrumbs));
    return std::max(0, std::min(available, coerced));
}

// ---- McpControlCenterScreen.kt (+270/-36) ----

inline constexpr const char* kControlCenterCardTitle =
    "MCP Server & Internet Bridge";
inline constexpr const char* kEnableMcpTitle = "Enable MCP Server";
inline constexpr const char* kEnableMcpSummary =
    "Runs in a foreground service so agents can control & test the "
    "entire app (including before login).";
inline constexpr const char* kNetworkAccessScopeLabel =
    "Network Access Scope";
inline constexpr const char* kInternetSecurityBanner =
    "Internet security active: TLS (https:// or wss://), Keystore "
    "Bearer "
    "token authentication, Host allowlist, and per-IP brute-force "
    "rate limiting (HTTP 429) are enforced.";
// Windows wording for the same banner (Credential Manager).
inline constexpr const char* kInternetSecurityBannerWindows =
    "Internet security active: TLS (https:// or wss://), Credential "
    "Manager Bearer "
    "token authentication, Host allowlist, and per-IP "
    "brute-force rate limiting (HTTP 429) are enforced.";
inline constexpr const char* kAuditTrailEmptyText =
    "No agent tool calls recorded yet. Once an external MCP client "
    "connects locally or via the internet, every read, prompt, and "
    "tool call appears here.";
inline constexpr std::int32_t kScopeChipMinHeightDp = 48;
inline constexpr std::int32_t kScopeChipIconDp = 16;
inline constexpr std::int32_t kScopeRowSpacingDp = 6;

inline std::vector<AccessScope> accessScopePickerOrder() {
    return {AccessScope::Loopback, AccessScope::Lan,
            AccessScope::RemotePublic, AccessScope::InternetRelay};
}
inline const char* accessScopeIconName(AccessScope s) {
    switch (s) {
    case AccessScope::Loopback:
        return "Shield";
    case AccessScope::Lan:
        return "Wifi";
    case AccessScope::RemotePublic:
        return "Public";
    case AccessScope::InternetRelay:
        return "Cloud";
    }
    return "";
}
inline std::string accessScopeTestTag(AccessScope s) {
    return "mcp_scope_" +
           ascii::lowerAscii(mcp_relay::accessScopeName(s));
}
inline bool showsInternetSecurityBanner(AccessScope s) {
    return s == AccessScope::RemotePublic ||
           s == AccessScope::InternetRelay;
}
inline bool showsPublicUrlField(AccessScope s) {
    return s == AccessScope::RemotePublic;
}
inline bool showsRelayUrlField(AccessScope s) {
    return s == AccessScope::InternetRelay;
}

enum class McpRuntimeKind { Running,
                            Starting,
                            Failed,
                            Stopped };
struct McpRuntimeView {
    McpRuntimeKind kind = McpRuntimeKind::Stopped;
    AccessScope scope = AccessScope::Loopback; // when Running
    std::string endpointUrl;                   // when Running
    std::string publicEndpointUrl;             // when Running
    std::string localLoopbackUrl;              // when Running
    std::string failureMessage;                // when Failed
};

// Header status line; relay scope appends the relay state text.
inline std::string mcpStatusSummary(const McpRuntimeView& st,
                                    const std::string& relayStatusText) {
    switch (st.kind) {
    case McpRuntimeKind::Running:
        if (st.scope == AccessScope::InternetRelay)
            return "Running · " +
                   std::string(mcp_relay::accessScopeLabel(st.scope)) +
                   " (" + relayStatusText + ")";
        return "Running · " +
               std::string(mcp_relay::accessScopeLabel(st.scope));
    case McpRuntimeKind::Starting:
        return "Starting MCP server...";
    case McpRuntimeKind::Failed:
        return "Failed: " + st.failureMessage;
    case McpRuntimeKind::Stopped:
        return "Stopped · Toggle on to control & test Linkpoint "
               "via MCP";
    }
    return "";
}

// The URL the card displays / copies, per selected scope (not the
// running scope): relay and public fall back to stored values,
// then to the example placeholders; LAN/loopback fall back to the
// wildcard/loopback bind form on the configured port.
inline std::string primaryDisplayUrl(AccessScope selected,
                                     const McpRuntimeView& st,
                                     const std::string& relayUrlStored,
                                     const std::string& publicUrlStored,
                                     std::int32_t port) {
    const bool running = st.kind == McpRuntimeKind::Running;
    switch (selected) {
    case AccessScope::InternetRelay:
        return ascii::isBlank(relayUrlStored,
                              ascii::kExtendedAsciiWhitespace)
                   ? "wss://your-relay.example.com/mcp-relay"
                   : relayUrlStored;
    case AccessScope::RemotePublic:
        if (running &&
            !ascii::isBlank(st.publicEndpointUrl,
                            ascii::kExtendedAsciiWhitespace))
            return st.publicEndpointUrl;
        return ascii::isBlank(publicUrlStored,
                              ascii::kExtendedAsciiWhitespace)
                   ? "https://your-tunnel.example.com/mcp"
                   : publicUrlStored;
    case AccessScope::Lan:
        return running ? st.endpointUrl
                       : "http://0.0.0.0:" + std::to_string(port) +
                             "/mcp";
    case AccessScope::Loopback:
        return running ? st.endpointUrl
                       : "http://127.0.0.1:" +
                             std::to_string(port) + "/mcp";
    }
    return "";
}
inline const char* endpointUrlLabel(AccessScope s) {
    return s == AccessScope::InternetRelay ? "Relay Endpoint URL"
                                           : "MCP Endpoint URL";
}
// Secondary "Local loopback: ..." line shows only while running
// and only when it differs from the primary display URL.
inline bool showsLocalLoopbackLine(const McpRuntimeView& st,
                                   const std::string& primaryUrl) {
    return st.kind == McpRuntimeKind::Running &&
           st.localLoopbackUrl != primaryUrl;
}
inline std::string localLoopbackLine(const McpRuntimeView& st) {
    return "Local loopback: " + st.localLoopbackUrl;
}
inline constexpr const char* kCopyMcpUrlLabel = "MCP URL";

// Ready-to-paste client config snippet. Relay scope uses the
// websocket-relay shape; every other scope the plain url shape.
// Token is supplied by the shell (never stored in this contract).
inline std::string mcpClientConfigSnippet(AccessScope selected,
                                          const std::string& primaryUrl,
                                          const std::string& token) {
    if (selected == AccessScope::InternetRelay) {
        return "{\n"
               "  \"mcpServers\": {\n"
               "    \"linkpoint\": {\n"
               "      \"type\": \"websocket-relay\",\n"
               "      \"relayUrl\": \"" +
               primaryUrl + "\",\n"
                            "      \"headers\": {\n"
                            "        \"Authorization\": \"Bearer " +
               token + "\"\n"
                       "      }\n"
                       "    }\n"
                       "  }\n"
                       "}";
    }
    return "{\n"
           "  \"mcpServers\": {\n"
           "    \"linkpoint\": {\n"
           "      \"url\": \"" +
           primaryUrl + "\",\n"
                        "      \"headers\": {\n"
                        "        \"Authorization\": \"Bearer " +
           token + "\"\n"
                   "      }\n"
                   "    }\n"
                   "  }\n"
                   "}";
}

// URL field state, validated live via cycle-445 McpRelayProtocol.
// Error shows only for non-blank invalid input; Apply enables
// only on Valid (blank cannot apply).
struct McpUrlFieldView {
    bool isError = false;
    bool applyEnabled = false;
    std::string supportingText;
};
inline McpUrlFieldView publicUrlFieldView(const std::string& input,
                                          std::int32_t port) {
    const auto v = mcp_relay::validatePublicEndpointUrl(input);
    McpUrlFieldView out;
    out.isError =
        !ascii::isBlank(input, ascii::kExtendedAsciiWhitespace) && !v.valid;
    out.applyEnabled = v.valid;
    if (ascii::isBlank(input, ascii::kExtendedAsciiWhitespace))
        out.supportingText = "Point your reverse proxy/tunnel at "
                             "127.0.0.1:" +
                             std::to_string(port);
    else if (!v.valid)
        out.supportingText = v.reason;
    else
        out.supportingText = "Allowlisted host active: " + v.normalizedUrl;
    return out;
}
inline McpUrlFieldView relayUrlFieldView(
    const std::string& input, const std::string& relayStatusText) {
    const auto v = mcp_relay::validateRelayUrl(input);
    McpUrlFieldView out;
    out.isError =
        !ascii::isBlank(input, ascii::kExtendedAsciiWhitespace) && !v.valid;
    out.applyEnabled = v.valid;
    if (ascii::isBlank(input, ascii::kExtendedAsciiWhitespace))
        out.supportingText =
            "Connects outbound via TLS WebSocket to bypass carrier "
            "CGNAT/NAT.";
    else if (!v.valid)
        out.supportingText = v.reason;
    else
        out.supportingText = "Relay status: " + relayStatusText;
    return out;
}
inline constexpr const char* kPublicUrlFieldLabel =
    "Public HTTPS URL (Tunnel / Reverse Proxy)";
inline constexpr const char* kPublicUrlPlaceholder =
    "https://linkpoint-mcp.example.com/mcp";
inline constexpr const char* kPublicUrlInputTag = "mcp_public_url_input";
inline constexpr const char* kApplyPublicUrlTag =
    "mcp_apply_public_url_button";
inline constexpr const char* kApplyPublicUrlText = "Apply Public URL";
inline constexpr const char* kPublicUrlAppliedNotice =
    "Public HTTPS endpoint updated";
inline constexpr const char* kRelayUrlFieldLabel =
    "Encrypted Relay WebSocket URL (wss://)";
inline constexpr const char* kRelayUrlPlaceholder =
    "wss://relay.example.com/mcp-relay";
inline constexpr const char* kRelayUrlInputTag = "mcp_relay_url_input";
inline constexpr const char* kApplyRelayUrlTag =
    "mcp_apply_relay_url_button";
inline constexpr const char* kApplyRelayUrlText = "Apply Relay URL";
inline constexpr const char* kRelayUrlAppliedNotice =
    "WSS Relay URL updated";
inline constexpr std::int32_t kApplyUrlButtonMinHeightDp = 48;
// Stored value wins over the field whenever it changes underneath
// (remember(stored) + LaunchedEffect sync, both fields).
inline std::string syncUrlInput(const std::string& input,
                                const std::string& stored) {
    return input != stored ? stored : input;
}

// Quick Permission Profiles card.
inline constexpr const char* kProfilesCardTitle =
    "Quick Permission Profiles";
inline constexpr const char* kProfilesCardSummary =
    "Switch quickly between locked-down read-only governance and "
    "unattended Full App Control & E2E Testing (World Building "
    "always stays Ask).";
inline std::vector<PermissionProfile> permissionProfileOrder() {
    return {PermissionProfile::SafeDefault,
            PermissionProfile::InteractiveAsk,
            PermissionProfile::FullAppTest};
}
inline std::string permissionProfileTestTag(PermissionProfile p) {
    return "mcp_profile_" +
           ascii::lowerAscii(mcp_relay::permissionProfileName(p));
}
inline std::string permissionProfileAppliedNotice(PermissionProfile p) {
    return "Applied preset: " +
           std::string(mcp_relay::permissionProfileLabel(p));
}

// ---- TeleportHistoryDropdown.kt (new, +408) ----

inline std::string formatRecentTeleportAge(std::int64_t timestampMs,
                                           std::int64_t nowMs) {
    if (timestampMs <= 0) return "";
    const std::int64_t deltaMs = std::max<std::int64_t>(0, nowMs - timestampMs);
    const std::int64_t mins = deltaMs / 60000;
    const std::int64_t hours = mins / 60;
    const std::int64_t days = hours / 24;
    if (mins < 1) return "Just now";
    if (mins < 60) return std::to_string(mins) + "m ago";
    if (hours < 24) return std::to_string(hours) + "h ago";
    return std::to_string(days) + "d ago";
}

inline constexpr const char* kDropdownTriggerTagDefault =
    "teleport_history_dropdown_trigger";
inline constexpr const char* kDropdownPanelTagDefault =
    "teleport_history_dropdown_panel";
inline constexpr const char* kDropdownSearchTagDefault =
    "teleport_history_search_input";
inline constexpr const char* kDropdownItemTagPrefixDefault =
    "teleport_history_item";
inline constexpr const char* kDropdownClearAllTag =
    "teleport_history_clear_all";
inline constexpr const char* kDropdownCloseTag =
    "teleport_history_close";
inline constexpr std::int32_t kDropdownColumnSpacingDp = 6;
inline constexpr std::int32_t kDropdownTriggerMinHeightDp = 48;
inline constexpr float kDropdownTriggerExpandedAlpha = 0.55f;
inline constexpr float kDropdownTriggerCollapsedAlpha = 0.78f;
inline constexpr float kDropdownTriggerBorderExpandedAlpha = 0.65f;
inline constexpr float kDropdownTriggerBorderCollapsedAlpha = 0.65f;
inline constexpr std::int32_t kDropdownTriggerPaddingHDp = 12;
inline constexpr std::int32_t kDropdownTriggerPaddingVDp = 10;
inline constexpr std::int32_t kDropdownTriggerSpacingDp = 10;
inline constexpr std::int32_t kDropdownHistoryIconDp = 18;
inline constexpr std::int32_t kDropdownChevronIconDp = 20;
inline constexpr std::int32_t kDropdownChevronTweenMs = 180;
inline constexpr float kDropdownChevronExpandedDeg = 180.0f;
inline constexpr std::int32_t kDropdownEnterFadeMs = 180;
inline constexpr std::int32_t kDropdownEnterExpandMs = 200;
inline constexpr std::int32_t kDropdownExitFadeMs = 150;
inline constexpr std::int32_t kDropdownExitShrinkMs = 180;
inline constexpr std::int32_t kDropdownPanelPaddingDp = 10;
inline constexpr std::int32_t kDropdownPanelSpacingDp = 8;
inline constexpr std::int32_t kDropdownPanelTonalElevationDp = 2;
inline constexpr float kDropdownPanelBorderAlpha = 0.7f;
inline constexpr std::int32_t kDropdownSearchRowSpacingDp = 6;
inline constexpr std::int32_t kDropdownSearchIconDp = 18;
inline constexpr std::int32_t kDropdownClearIconDp = 16;
inline constexpr std::int32_t kDropdownIconButtonMinDp = 48;
inline constexpr std::int32_t kDropdownListMaxHeightDp = 216;
inline constexpr float kDropdownDividerAlpha = 0.4f;
inline constexpr std::int32_t kDropdownItemMinHeightDp = 48;
inline constexpr std::int32_t kDropdownItemPaddingHDp = 8;
inline constexpr std::int32_t kDropdownItemPaddingVDp = 8;
inline constexpr std::int32_t kDropdownItemSpacingDp = 10;
inline constexpr std::int32_t kDropdownItemPlaceIconDp = 18;
inline constexpr std::int32_t kDropdownItemGoIconDp = 16;

inline constexpr const char* kDropdownTitle = "Recent Teleports";
inline std::string dropdownTriggerSubtitle(
    const std::vector<TeleportHistoryEntry>& entries) {
    if (entries.empty()) return "No locations visited yet";
    return std::to_string(entries.size()) + " recent · " +
           displayLabel(entries.front());
}
inline std::string dropdownTriggerContentDescription(
    bool expanded, std::size_t entryCount) {
    if (expanded) return "Collapse recent teleport locations dropdown";
    return "Open recent teleport locations dropdown (" +
           std::to_string(entryCount) + " saved)";
}
inline constexpr const char* kDropdownSearchPlaceholder =
    "Search region or coords…";
inline constexpr const char* kDropdownClearSearchDescription =
    "Clear teleport search";
inline constexpr const char* kDropdownClearAllDescription =
    "Clear recent teleport history";
inline constexpr const char* kDropdownCloseDescription =
    "Close recent teleport history";
// Clear-all shows only with a handler and non-empty entries; the
// close button only when the trigger is hidden (banner embedding).
inline bool showsDropdownClearAll(bool hasClearHandler,
                                  std::size_t entryCount) {
    return hasClearHandler && entryCount > 0;
}
inline bool showsDropdownClose(bool showTrigger) {
    return !showTrigger;
}
inline bool showsDropdownSearchClear(const std::string& query) {
    return !query.empty();
}
enum class DropdownBodyKind { Empty,
                              NoMatch,
                              List };
inline DropdownBodyKind dropdownBodyKind(std::size_t entryCount,
                                         std::size_t filteredCount) {
    if (entryCount == 0) return DropdownBodyKind::Empty;
    if (filteredCount == 0) return DropdownBodyKind::NoMatch;
    return DropdownBodyKind::List;
}
inline constexpr const char* kDropdownEmptyTitle =
    "No recent teleport locations yet";
inline constexpr const char* kDropdownEmptySummary =
    "Regions you teleport from or arrive in appear here.";
inline std::string dropdownNoMatchText(const std::string& query) {
    return "No locations match \"" + query + "\"";
}
inline std::string dropdownShowAllText(std::size_t entryCount) {
    return "Show all (" + std::to_string(entryCount) + ")";
}
inline std::string dropdownItemSubtitle(const TeleportHistoryEntry& e,
                                        std::int64_t nowMs) {
    const std::string age = formatRecentTeleportAge(e.timestampMs, nowMs);
    if (!age.empty()) return coordinatesLabel(e) + " · " + age;
    return coordinatesLabel(e);
}
inline std::string dropdownItemGoDescription(
    const TeleportHistoryEntry& e) {
    return "Teleport to " + displayLabel(e);
}
inline std::string dropdownItemTag(const std::string& prefix,
                                   std::size_t index) {
    return prefix + "_" + std::to_string(index);
}
// Controlled vs internal expansion: a non-null expanded prop wins;
// the setter always reports through the callback.
inline bool dropdownIsExpanded(std::optional<bool> controlled,
                               bool internal) {
    return controlled.has_value() ? *controlled : internal;
}
// Selecting an item clears the search, collapses, then reports.
struct DropdownSelectEffects {
    std::string searchQuery;
    bool expanded;
    bool reportSelection;
};
inline DropdownSelectEffects dropdownSelectEffects() {
    return {"", false, true};
}

// ---- TeleportModalSheet.kt (+209/-27) ----

inline constexpr std::int32_t kBannerEnterFadeMs = 200;
inline constexpr std::int32_t kBannerExitFadeMs = 260;
inline constexpr std::int32_t kBannerProgressTweenMs = 220;
inline constexpr std::int32_t kBannerLogoBoxDp = 38;
inline constexpr std::int32_t kBannerLogoPaddingDp = 4;
inline constexpr float kBannerLogoFailedSurfaceAlpha = 0.14f;
inline constexpr float kBannerLogoSurfaceAlpha = 0.72f;
inline constexpr float kBannerLogoBorderAlpha = 0.28f;
inline constexpr float kBannerLogoFailedSecondaryAlpha = 0.78f;
inline constexpr float kBannerLogoFailedOutlineAlpha = 0.6f;
inline constexpr std::int32_t kBannerRowSpacingDp = 10;
inline constexpr std::int32_t kBannerHistoryIconDp = 20;
inline constexpr std::int32_t kBannerHistoryButtonMinDp = 48;
inline constexpr std::int32_t kBannerActionPaddingHDp = 6;
inline constexpr std::int32_t kBannerActionPaddingVDp = 4;
inline constexpr std::int32_t kBannerHistorySpacerDp = 8;
inline constexpr const char* kBannerLogoTag =
    "teleport_banner_pyramid_logo";
inline constexpr const char* kBannerHistoryToggleTag =
    "teleport_banner_history_toggle";
inline constexpr const char* kBannerHistoryPanelTag =
    "teleport_banner_history_dropdown";
inline constexpr const char* kBannerHistorySearchTag =
    "teleport_banner_history_search";
inline constexpr const char* kBannerHistoryItemTagPrefix =
    "teleport_banner_history_item";

enum class TeleportPresentationMode { BannerRemote,
                                      SilentLocal,
                                      Other };
enum class TeleportPhaseKind { InProgress,
                               Failed,
                               Other };
// Banner shows for any non-silent-local state, and for silent
// local only when it failed; null state hides.
inline bool shouldShowBanner(bool hasState,
                             TeleportPresentationMode mode,
                             TeleportPhaseKind phase) {
    return hasState &&
           (mode != TeleportPresentationMode::SilentLocal ||
            phase == TeleportPhaseKind::Failed);
}
// CrystalLoaderDefaults.isReducedMotion: animator scale <= 0.
// Windows: animations disabled maps to scale 0.
inline bool isReducedMotion(float animatorDurationScale) {
    return animatorDurationScale <= 0.0f;
}
inline constexpr float kAnimatorScaleDefault = 1.0f;
// Reduced motion: no enter/exit transition at all; progress snaps
// instead of the 220 ms tween. Enter otherwise slides from
// -fullHeight (spring, no bounce, medium-low stiffness) + 200 ms
// fade; exit is the 260 ms fade only.
inline bool bannerEnterAnimated(bool reducedMotion) {
    return !reducedMotion;
}
inline bool bannerExitAnimated(bool reducedMotion) {
    return !reducedMotion;
}
inline std::int32_t bannerProgressTweenMs(bool reducedMotion) {
    return reducedMotion ? 0 : kBannerProgressTweenMs;
}
inline float bannerProgressFraction(std::int32_t percent) {
    const float f = static_cast<float>(percent) / 100.0f;
    return std::max(0.0f, std::min(1.0f, f));
}
// Logo animates except in the failed state; history toggle label
// flips with expansion; history state is keyed by attemptId (a
// new attempt starts collapsed); selecting a recent collapses
// the history before reporting.
inline bool bannerLogoAnimated(bool isFailed) {
    return !isFailed;
}
inline const char* bannerHistoryToggleDescription(bool expanded) {
    return expanded ? "Hide recent teleport locations"
                    : "Search recent teleport locations";
}
inline bool bannerHistoryStartsExpanded() {
    return false;
}
inline bool bannerSelectCollapsesHistory() {
    return true;
}
// Exit keeps rendering the last shown teleport (lastTeleport).
inline bool bannerRetainsLastStateOnExit() {
    return true;
}

// ---- Root.kt (+107/-52) ----

inline constexpr std::int32_t kApprovalOverlayPaddingHDp = 16;
inline constexpr std::int32_t kApprovalOverlayPaddingVDp = 12;
inline constexpr std::int32_t kApprovalOverlayMaxWidthDp = 460;
inline constexpr const char* kApprovalKillSwitchReason =
    "Global App Overlay";
// The global approval card is suppressed while the user is
// already looking at an MCP surface: pre-login MCP_AGENT overlay,
// WORLD tab, or MORE > MCP_AGENT.
inline bool inOwnMcpCard(bool disconnected,
                         const std::string& startupOverlay,
                         const std::string& activeTab,
                         const std::string& activeMoreSubscreen) {
    return (disconnected && startupOverlay == "MCP_AGENT") ||
           (!disconnected && activeTab == "WORLD") ||
           (!disconnected && activeTab == "MORE" &&
            activeMoreSubscreen == "MCP_AGENT");
}
inline bool showsApprovalOverlay(std::size_t pendingCount,
                                 bool ownMcpCard) {
    return pendingCount > 0 && !ownMcpCard;
}
// MCP tab navigation: case-insensitive tab match; leaving WORLD
// clears zen; the request is consumed whether or not it matched.
struct TabNavigationResult {
    bool matched;
    std::string tab;
    bool zenMode;
    bool consume;
};
inline TabNavigationResult resolveTabNavigation(
    const std::vector<std::string>& tabNames,
    const std::string& currentTab, bool zenMode,
    const std::string& requested) {
    for (const auto& name : tabNames) {
        if (ascii::equalsIgnoreCase(name, requested)) {
            return {true, name,
                    name != "WORLD" ? false : zenMode, true};
        }
    }
    return {false, currentTab, zenMode, true};
}
// MCP zen request: turning zen on outside WORLD first switches
// to WORLD; zen then takes the requested value; always consumed.
struct ZenNavigationResult {
    std::string tab;
    bool zenMode;
    bool consume;
};
inline ZenNavigationResult resolveZenNavigation(
    const std::string& currentTab, bool requestedZen) {
    return {(requestedZen && currentTab != "WORLD") ? "WORLD"
                                                    : currentTab,
            requestedZen, true};
}
// Split cockpit: WORLD tab, not zen, width >= 840 dp, enabled;
// panes weigh 0.64 / 0.36. The expand affordance shows in the
// same width band when the cockpit is disabled.
inline constexpr std::int32_t kSplitCockpitMinWidthDp = 840;
inline constexpr float kSplitCockpitWorldWeight = 0.64f;
inline constexpr float kSplitCockpitPaneWeight = 0.36f;
inline bool useSplitCockpit(const std::string& currentTab, bool isZen,
                            std::int32_t availWidthDp,
                            bool splitCockpitEnabled) {
    return currentTab == "WORLD" && !isZen &&
           availWidthDp >= kSplitCockpitMinWidthDp &&
           splitCockpitEnabled;
}
inline bool showsSplitCockpitExpand(bool isZen,
                                    std::int32_t availWidthDp,
                                    bool splitCockpitEnabled) {
    return !isZen && availWidthDp >= kSplitCockpitMinWidthDp &&
           !splitCockpitEnabled;
}
inline constexpr const char* kSplitCockpitExpandTag =
    "split_cockpit_expand";
inline constexpr const char* kSplitCockpitExpandDescription =
    "Open split-screen cockpit";
inline constexpr std::int32_t kSplitCockpitExpandMinDp = 48;
inline constexpr std::int32_t kSplitCockpitExpandPaddingDp = 8;
// Banners (offers / autopilot / script) hide in zen; autopilot
// also hides on RADAR. Teleport sheet anchors TopCenter and is
// wired to recent locations + select/clear handlers.
inline bool showsRootBanners(bool isZen) {
    return !isZen;
}
inline bool showsAutoPilotBanner(bool isZen,
                                 const std::string& currentTab) {
    return !isZen && currentTab != "RADAR";
}

// ---- MoreScreens.kt (+18) ----

// MCP more-navigation: null target clears return+screen; a named
// target matches case-insensitively (clearing returnScreen);
// unmatched names leave the screen untouched; always consumed.
struct MoreNavigationResult {
    bool matched;
    std::optional<std::string> screen;
    bool clearReturnScreen;
    bool consume;
};
inline MoreNavigationResult resolveMoreNavigation(
    const std::vector<std::string>& screenNames,
    const std::optional<std::string>& currentScreen,
    const std::optional<std::string>& requested) {
    if (!requested.has_value())
        return {true, std::nullopt, true, true};
    for (const auto& name : screenNames)
        if (ascii::equalsIgnoreCase(name, *requested))
            return {true, name, true, true};
    return {false, currentScreen, false, true};
}

// ---- LoginScreen.kt (+32/-3) ----

inline std::vector<std::string> startupOverlayNames() {
    return {"NONE", "SETTINGS", "CONTROLS", "DEVELOPER_SETTINGS",
            "DIAGNOSTICS", "MCP_AGENT"};
}
inline const char* mcpAgentOverlayTitle() {
    return "MCP Agent Server";
}
// Back from SETTINGS or MCP_AGENT returns to NONE.
inline std::string startupOverlayBackTarget(const std::string& overlay) {
    if (overlay == "SETTINGS" || overlay == "MCP_AGENT") return "NONE";
    return overlay;
}
// MCP overlay navigation: case-insensitive match; DIAGNOSTICS
// also sets openedDiagnosticsDirectly; always consumed; the
// current overlay name is reported on every change.
struct StartupOverlayNavigationResult {
    bool matched;
    std::string overlay;
    bool openedDiagnosticsDirectly;
    bool consume;
};
inline StartupOverlayNavigationResult resolveStartupOverlayNavigation(
    const std::string& currentOverlay, bool openedDirectly,
    const std::string& requested) {
    for (const auto& name : startupOverlayNames()) {
        if (ascii::equalsIgnoreCase(name, requested)) {
            return {true, name,
                    openedDirectly || name == "DIAGNOSTICS", true};
        }
    }
    return {false, currentOverlay, openedDirectly, true};
}
inline constexpr const char* kLoginMcpButtonTag = "login_mcp_button";
inline constexpr const char* kLoginMcpButtonText = "MCP";
inline constexpr const char* kLoginMcpButtonIconDescription = "MCP Agent";
inline constexpr std::int32_t kLoginMcpButtonIconDp = 18;
inline constexpr std::int32_t kLoginMcpButtonSpacerDp = 6;
inline constexpr std::int32_t kLoginMcpButtonPaddingHDp = 12;
inline constexpr std::int32_t kLoginMcpButtonPaddingVDp = 8;
inline constexpr std::int32_t kLoginMcpButtonMinHeightDp = 48;

// ---- WorldScreen.kt (+38/-1) ----

inline constexpr const char* kWorldToolsSubtitle =
    "Photo, Stats, Teleports, Gestures, Search & Camera";
inline constexpr const char* kWorldToolsHistoryTriggerTag =
    "world_tools_teleport_history_trigger";
inline constexpr const char* kWorldToolsHistoryPanelTag =
    "world_tools_teleport_history_dropdown";
inline constexpr const char* kWorldToolsHistorySearchTag =
    "world_tools_teleport_history_search";
inline constexpr const char* kWorldToolsHistoryItemTagPrefix =
    "world_tools_teleport_history_item";
inline constexpr std::int32_t kWorldToolsScrollMaxHeightDp = 420;
inline constexpr std::int32_t kWorldToolsSpacingDp = 10;
inline constexpr float kWorldToolsDividerAlpha = 0.5f;
// Selecting a recent closes the active tool (NONE) then teleports;
// MCP world-tool navigation matches case-insensitively and is
// always consumed; the active tool name is reported on change.
inline const char* worldToolAfterRecentSelect() {
    return "NONE";
}
struct WorldToolNavigationResult {
    bool matched;
    std::string tool;
    bool consume;
};
inline WorldToolNavigationResult resolveWorldToolNavigation(
    const std::vector<std::string>& toolNames,
    const std::string& currentTool, const std::string& requested) {
    for (const auto& name : toolNames)
        if (ascii::equalsIgnoreCase(name, requested))
            return {true, name, true};
    return {false, currentTool, true};
}

// ---- OutfitBomDialogs.kt (+28/-19) ----
// Wearable entries now derive from worn items + live wearables
// against the inventory snapshot (link-aware), replacing the
// wornWearables map parameter. Attachments key on scene.version
// (was structuralVersion).

struct OutfitWearableEntry {
    std::optional<wearable_resolution::WearableType> slot;
    std::string slotLabel;
    std::string name;
};
struct LiveWearable {
    wearable_resolution::WearableType slot;
    std::string itemId;
};
// isWearableItem / resolveWearableSlot are the cycle-420 session
// resolvers; the shell supplies their verdicts per worn item via
// these parallel inputs (same order as wornItems).
struct WornItemVerdict {
    bool isWearable;
    std::optional<wearable_resolution::WearableType> slot;
};
inline std::vector<OutfitWearableEntry> outfitWearableEntries(
    const Inventory& inv, const std::vector<InventoryItem>& wornItems,
    const std::vector<WornItemVerdict>& verdicts,
    const std::vector<LiveWearable>& liveWearables) {
    std::vector<OutfitWearableEntry> entries;
    std::vector<std::string> seenIds;
    const auto seen = [&seenIds](const std::string& id) {
        return std::find(seenIds.begin(), seenIds.end(), id) !=
               seenIds.end();
    };
    for (std::size_t i = 0; i < wornItems.size(); ++i) {
        if (i >= verdicts.size() || !verdicts[i].isWearable) continue;
        const InventoryItem& item = wornItems[i];
        const InventoryItem resolved = stateResolveItem(inv, item);
        seenIds.push_back(item.id);
        seenIds.push_back(stateLinkTargetId(inv, item));
        OutfitWearableEntry entry;
        entry.slot = verdicts[i].slot;
        entry.slotLabel =
            verdicts[i].slot.has_value()
                ? wearable_resolution::wearableLabel(*verdicts[i].slot)
                : (stateEffectiveAssetType(inv, item) == kAssetBodyPart
                       ? "Body Part"
                       : "Clothing");
        entry.name =
            ascii::isBlank(resolved.name, ascii::kExtendedAsciiWhitespace)
                ? item.name
                : resolved.name;
        entries.push_back(entry);
    }
    for (const auto& live : liveWearables) {
        if (seen(live.itemId)) continue;
        OutfitWearableEntry entry;
        entry.slot = live.slot;
        entry.slotLabel = wearable_resolution::wearableLabel(live.slot);
        const InventoryItem* found = inv.findItem(live.itemId);
        entry.name =
            (found != nullptr &&
             !ascii::isBlank(found->name, ascii::kExtendedAsciiWhitespace))
                ? found->name
                : entry.slotLabel;
        entries.push_back(entry);
    }
    return entries;
}
inline std::int32_t outfitBomCount(
    const std::vector<OutfitWearableEntry>& entries) {
    std::int32_t n = 0;
    for (const auto& e : entries)
        if (e.slot.has_value() &&
            wearable_resolution::isBomLayer(*e.slot))
            ++n;
    return n;
}
inline std::string outfitWearableSummary(std::size_t entryCount,
                                         std::int32_t bomCount,
                                         std::size_t hiddenClassicSlots) {
    return std::to_string(entryCount) + " wearables (" +
           std::to_string(bomCount) + " BoM layers) · " +
           std::to_string(hiddenClassicSlots) +
           " classic slot(s) BoM-active";
}

// ---- Self-test ----

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};
inline SelfTestResult runMcpUiTeleportPolicySelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    const auto entry = [](const char* name, std::int64_t handle,
                          float x, float y, float z,
                          std::int64_t ts) {
        TeleportHistoryEntry e;
        e.regionName = name;
        e.regionHandle = handle;
        e.x = x;
        e.y = y;
        e.z = z;
        e.timestampMs = ts;
        return e;
    };

    // D credit: entry labels + query matching.
    const auto ahern = entry("Ahern", 100, 128.9f, 64.2f, 30.0f, 5000);
    check(coordinatesLabel(ahern) == "(128, 64, 30)");
    check(displayLabel(ahern) == "Ahern (128, 64, 30)");
    check(matchesQuery(ahern, ""));
    check(matchesQuery(ahern, "  AHER "));
    check(matchesQuery(ahern, "128/64/30"));
    check(matchesQuery(ahern, "128, 64"));
    check(matchesQuery(ahern, "ahern/128"));
    check(!matchesQuery(ahern, "da boom"));
    check(floatToIntKotlin(-1.9f) == -1);
    check(kDefaultMaxRecent == 32 && kSameSpotDistanceSq == 4.0f);

    // Same-spot: handle wins when both nonzero, else name ci;
    // distance squared <= 4 inclusive.
    check(isSameSpot(ahern, entry("Other", 100, 130.9f, 64.2f, 30, 1)));
    check(!isSameSpot(ahern, entry("Ahern", 200, 128.9f, 64.2f, 30, 1)));
    check(isSameSpot(entry("Ahern", 0, 0, 0, 0, 1),
                     entry("ahern", 0, 2, 0, 0, 2)));
    check(!isSameSpot(entry("Ahern", 0, 0, 0, 0, 1),
                      entry("Ahern", 0, 2.01f, 0, 0, 2)));

    // mergeRecent: newest first, blank dropped, dedupe, cap,
    // maxEntries<=0 quirk.
    const std::vector<TeleportHistoryEntry> inc = {
        entry("New", 1, 10, 10, 10, 300),
        entry("  ", 2, 0, 0, 0, 400),
        entry("Old", 3, 20, 20, 20, 100)};
    const std::vector<TeleportHistoryEntry> old = {
        entry("New", 1, 11, 10, 10, 200),
        entry("Mid", 4, 30, 30, 30, 250)};
    const auto merged = mergeRecent(inc, old);
    check(merged.size() == 3);
    check(merged[0].regionName == "New" && merged[0].timestampMs == 300);
    check(merged[1].regionName == "Mid" && merged[2].regionName == "Old");
    check(mergeRecent(inc, old, 2).size() == 2);
    check(mergeRecent(inc, old, 0).size() == 1);
    std::vector<TeleportHistoryEntry> many;
    for (int i = 0; i < 40; ++i)
        many.push_back(entry(("R" + std::to_string(i)).c_str(),
                             1000 + i, static_cast<float>(i * 10), 0, 0,
                             1000 + i));
    check(mergeRecent(many, {}).size() == 32);
    check(mergeRecent(many, {})[0].timestampMs == 1039);

    // filterRecent: token AND.
    check(filterRecent(merged, "").size() == 3);
    check(filterRecent(merged, "new 10/10").size() == 1);
    check(filterRecent(merged, "new 30").empty());
    TeleportHistoryState hs;
    check(!hs.canGoBack() && !hs.canGoForward());
    hs.recentLocations = merged;
    check(hs.recentLocations.size() == 3);

    // Codec round-trip incl escapes; decode skips and defaults.
    const std::vector<TeleportHistoryEntry> codecIn = {
        entry("A|B\\C", 42, 128.5f, 64.0f, 30.25f, 9000),
        entry("Plain", 7, 1, 2, 3, 8000)};
    const std::string encoded = encodeRecentTeleports(codecIn);
    check(encoded == "A\\pB\\\\C|42|128.5|64.0|30.25|9000\n"
                     "Plain|7|1.0|2.0|3.0|8000");
    const auto decoded = decodeRecentTeleports(encoded);
    check(decoded.size() == 2 && decoded[0].regionName == "A|B\\C");
    check(decoded[0].x == 128.5f && decoded[1].timestampMs == 8000);
    check(decodeRecentTeleports(std::nullopt).empty());
    check(decodeRecentTeleports(std::string("  ")).empty());
    const auto messy = decodeRecentTeleports(std::string(
        "Good|5|1|2|3|badts|extra\n"
        "Short|5|1\n"
        "|5|1|2|3|100\n"
        "BadX|5|zz|2|3|100\n"
        "Also|6|4|5|6|200"));
    check(messy.size() == 2);
    check(messy[0].regionName == "Also");
    check(messy[1].regionName == "Good" && messy[1].timestampMs == 0);
    check(codecUnesc("a\\qb\\") == "aqb\\");
    check(codecEsc("a\nb|c\\d") == "ab\\pc\\\\d");
    check(encodeRecentTeleports(many).find('\n') != std::string::npos);
    check(decodeRecentTeleports(encodeRecentTeleports(many)).size() == 32);

    // Prefs.
    check(resolveStoredAccessScope(std::string("INTERNET_RELAY"), false) ==
          AccessScope::InternetRelay);
    check(resolveStoredAccessScope(std::string("bogus"), true) ==
          AccessScope::Lan);
    check(resolveStoredAccessScope(std::nullopt, false) ==
          AccessScope::Loopback);
    check(lanFlagForScope(AccessScope::Lan) &&
          lanFlagForScope(AccessScope::RemotePublic) &&
          !lanFlagForScope(AccessScope::InternetRelay) &&
          !lanFlagForScope(AccessScope::Loopback));
    check(normalizeMcpUrlPref("  https://x.example/mcp ") ==
          "https://x.example/mcp");
    check(normalizeMcpUrlPref(std::string(600, 'a')).size() == 512);
    check(storedMcpUrlPref(std::nullopt).empty());
    check(sanitizeGridKey(" Agni Grid! ") == "agni_grid_");
    check(sanitizeGridKey("   ") == "default");
    check(recentTeleportsPrefKey("") == "recent_teleports_default");
    check(recentTeleportsPrefKey("OSGrid") == "recent_teleports_osgrid");
    check(decodeRecentTeleports(encodeRecentTeleportsForSave(inc))
              .size() == 2);

    // Inventory labels / wearable / tap + D link-chain.
    check(kAssetLink == 24 && kAssetLinkFolder == 25 &&
          kAssetMesh == 49 && kAssetSettings == 56 &&
          kAssetMaterial == 57);
    check(assetTypeLabel(24) == "Link" &&
          assetTypeLabel(25) == "Folder link" &&
          assetTypeLabel(49) == "Mesh" &&
          assetTypeLabel(56) == "Settings" &&
          assetTypeLabel(57) == "Material" &&
          assetTypeLabel(99) == "Item (99)" &&
          assetTypeLabel(2) == "Calling card");
    Inventory inv;
    InventoryItem shirt;
    shirt.id = "shirt1";
    shirt.name = "Shirt";
    shirt.assetType = 5;
    shirt.invType = 18;
    shirt.flags = 4;
    InventoryItem shirtLink;
    shirtLink.id = "link1";
    shirtLink.name = "Shirt link";
    shirtLink.assetType = 24;
    shirtLink.invType = 18;
    shirtLink.assetId = "shirt1";
    shirtLink.flags = 4;
    InventoryItem deadLink;
    deadLink.id = "link2";
    deadLink.name = "Dead";
    deadLink.assetType = 24;
    deadLink.invType = 22;
    deadLink.assetId = "missing";
    InventoryItem cycleA;
    cycleA.id = "ca";
    cycleA.assetType = 24;
    cycleA.assetId = "cb";
    InventoryItem cycleB;
    cycleB.id = "cb";
    cycleB.assetType = 24;
    cycleB.assetId = "ca";
    inv.items = {shirt, shirtLink, deadLink, cycleA, cycleB};
    check(stateResolveItem(inv, shirtLink).id == "shirt1");
    check(stateLinkTargetId(inv, shirtLink) == "shirt1");
    check(stateLinkTargetId(inv, deadLink) == "missing");
    check(stateResolveItem(inv, cycleA).assetType == 24);
    check(stateEffectiveAssetType(inv, shirtLink) == 5);
    check(stateEffectiveAssetType(inv, deadLink) == 49);
    check(assetTypeLabel(inv, shirtLink) == "Clothing link");
    check(assetTypeLabel(inv, deadLink) == "Mesh link");
    check(assetTypeLabel(inv, shirt) == "Clothing");
    InventoryItem orphan;
    orphan.id = "o1";
    orphan.assetType = 24;
    orphan.invType = 99;
    check(assetTypeLabel(inv, orphan) == "Link");
    check(isWearableOrAttachable(inv, shirtLink));
    check(!isWearableOrAttachable(inv, deadLink));
    check(primaryTapDecision(shirtLink) ==
          PrimaryTapDecision::OpenActionSheet);
    InventoryItem lm;
    lm.id = "lm1";
    lm.assetType = 3;
    InventoryItem lmLink;
    lmLink.id = "lml";
    lmLink.assetType = 24;
    lmLink.assetId = "lm1";
    inv.items.push_back(lm);
    inv.items.push_back(lmLink);
    check(primaryTapDecision(inv, lmLink) ==
          PrimaryTapDecision::OpenLandmarkTeleportConfirm);
    check(primaryTapDecisionForType(7) ==
          PrimaryTapDecision::OpenNotecardReader);
    check(primaryTapDecisionForType(0) ==
          PrimaryTapDecision::OpenTexturePreview);

    // AutoBugReporter breadcrumbs.
    check(kMaxBreadcrumbs == 60 &&
          kRecentBreadcrumbsDefaultLimit == 30);
    check(recentBreadcrumbsTake(100) == 30);
    check(recentBreadcrumbsTake(100, 500) == 60);
    check(recentBreadcrumbsTake(100, 0) == 1);
    check(recentBreadcrumbsTake(5) == 5);
    check(recentBreadcrumbsTake(0) == 0);

    // Control center.
    check(accessScopePickerOrder().size() == 4);
    check(std::string(accessScopeIconName(AccessScope::Loopback)) ==
          "Shield");
    check(std::string(accessScopeIconName(AccessScope::InternetRelay)) ==
          "Cloud");
    check(accessScopeTestTag(AccessScope::RemotePublic) ==
          "mcp_scope_remote_public");
    check(showsInternetSecurityBanner(AccessScope::InternetRelay) &&
          !showsInternetSecurityBanner(AccessScope::Lan));
    check(showsPublicUrlField(AccessScope::RemotePublic) &&
          showsRelayUrlField(AccessScope::InternetRelay));
    McpRuntimeView stopped;
    check(mcpStatusSummary(stopped, "") ==
          "Stopped · Toggle on to control & test Linkpoint via MCP");
    McpRuntimeView starting;
    starting.kind = McpRuntimeKind::Starting;
    check(mcpStatusSummary(starting, "") == "Starting MCP server...");
    McpRuntimeView failed;
    failed.kind = McpRuntimeKind::Failed;
    failed.failureMessage = "boom";
    check(mcpStatusSummary(failed, "") == "Failed: boom");
    McpRuntimeView running;
    running.kind = McpRuntimeKind::Running;
    running.scope = AccessScope::InternetRelay;
    running.endpointUrl = "http://127.0.0.1:8765/mcp";
    running.localLoopbackUrl = "http://127.0.0.1:8765/mcp";
    check(mcpStatusSummary(running, "Connected") ==
          "Running · Internet WSS Relay (Connected)");
    running.scope = AccessScope::Lan;
    check(mcpStatusSummary(running, "") ==
          "Running · Private Wi-Fi / LAN");
    check(primaryDisplayUrl(AccessScope::InternetRelay, stopped, "",
                            "", 8765) ==
          "wss://your-relay.example.com/mcp-relay");
    check(primaryDisplayUrl(AccessScope::InternetRelay, stopped,
                            "wss://r.example/ws", "", 8765) ==
          "wss://r.example/ws");
    check(primaryDisplayUrl(AccessScope::RemotePublic, stopped, "",
                            "", 8765) ==
          "https://your-tunnel.example.com/mcp");
    running.publicEndpointUrl = "https://pub.example/mcp";
    check(primaryDisplayUrl(AccessScope::RemotePublic, running, "",
                            "https://stored.example/mcp", 8765) ==
          "https://pub.example/mcp");
    check(primaryDisplayUrl(AccessScope::Lan, stopped, "", "", 8765) ==
          "http://0.0.0.0:8765/mcp");
    check(primaryDisplayUrl(AccessScope::Loopback, stopped, "", "",
                            8765) == "http://127.0.0.1:8765/mcp");
    check(primaryDisplayUrl(AccessScope::Loopback, running, "", "",
                            8765) == "http://127.0.0.1:8765/mcp");
    check(std::string(endpointUrlLabel(AccessScope::InternetRelay)) ==
          "Relay Endpoint URL");
    check(std::string(endpointUrlLabel(AccessScope::Lan)) ==
          "MCP Endpoint URL");
    check(!showsLocalLoopbackLine(running, running.localLoopbackUrl));
    check(showsLocalLoopbackLine(running, "https://pub.example/mcp"));
    check(localLoopbackLine(running) ==
          "Local loopback: http://127.0.0.1:8765/mcp");
    const std::string relaySnippet = mcpClientConfigSnippet(
        AccessScope::InternetRelay, "wss://r.example/ws", "tok");
    check(relaySnippet.find("\"type\": \"websocket-relay\"") !=
          std::string::npos);
    check(relaySnippet.find("\"relayUrl\": \"wss://r.example/ws\"") !=
          std::string::npos);
    const std::string httpSnippet = mcpClientConfigSnippet(
        AccessScope::Lan, "http://127.0.0.1:8765/mcp", "tok");
    check(httpSnippet.find("\"url\": \"http://127.0.0.1:8765/mcp\"") !=
          std::string::npos);
    check(httpSnippet.find("Bearer tok") != std::string::npos);
    const auto pubBlank = publicUrlFieldView("", 8765);
    check(!pubBlank.isError && !pubBlank.applyEnabled &&
          pubBlank.supportingText ==
              "Point your reverse proxy/tunnel at 127.0.0.1:8765");
    const auto pubBad = publicUrlFieldView("http://x.example/mcp", 8765);
    check(pubBad.isError && !pubBad.applyEnabled &&
          !pubBad.supportingText.empty());
    const auto pubOk =
        publicUrlFieldView("https://x.example/mcp", 8765);
    check(!pubOk.isError && pubOk.applyEnabled &&
          pubOk.supportingText.rfind("Allowlisted host active: ", 0) == 0);
    const auto relayBlank = relayUrlFieldView("", "Idle");
    check(relayBlank.supportingText ==
          "Connects outbound via TLS WebSocket to bypass carrier "
          "CGNAT/NAT.");
    const auto relayOk = relayUrlFieldView("wss://r.example/ws",
                                           "Connected");
    check(relayOk.applyEnabled &&
          relayOk.supportingText == "Relay status: Connected");
    check(syncUrlInput("typed", "stored") == "stored");
    check(syncUrlInput("same", "same") == "same");
    check(permissionProfileOrder().size() == 3);
    check(permissionProfileTestTag(PermissionProfile::FullAppTest) ==
          "mcp_profile_full_app_test");
    check(permissionProfileAppliedNotice(
              PermissionProfile::SafeDefault) ==
          "Applied preset: Safe Default");

    // Dropdown.
    check(formatRecentTeleportAge(0, 100000) == "");
    check(formatRecentTeleportAge(100000, 100000) == "Just now");
    check(formatRecentTeleportAge(100000, 100000 + 59999) == "Just now");
    check(formatRecentTeleportAge(0 + 1, 1 + 5 * 60000) == "5m ago");
    check(formatRecentTeleportAge(1, 1 + 3 * 3600000) == "3h ago");
    check(formatRecentTeleportAge(1, 1 + 49 * 3600000) == "2d ago");
    check(formatRecentTeleportAge(200000, 100000) == "Just now");
    check(dropdownTriggerSubtitle({}) == "No locations visited yet");
    check(dropdownTriggerSubtitle(merged) ==
          "3 recent · New (10, 10, 10)");
    check(dropdownTriggerContentDescription(false, 3) ==
          "Open recent teleport locations dropdown (3 saved)");
    check(dropdownTriggerContentDescription(true, 3) ==
          "Collapse recent teleport locations dropdown");
    check(showsDropdownClearAll(true, 1) &&
          !showsDropdownClearAll(true, 0) &&
          !showsDropdownClearAll(false, 1));
    check(showsDropdownClose(false) && !showsDropdownClose(true));
    check(dropdownBodyKind(0, 0) == DropdownBodyKind::Empty);
    check(dropdownBodyKind(2, 0) == DropdownBodyKind::NoMatch);
    check(dropdownBodyKind(2, 1) == DropdownBodyKind::List);
    check(dropdownNoMatchText("xyz") == "No locations match \"xyz\"");
    check(dropdownShowAllText(7) == "Show all (7)");
    check(dropdownItemSubtitle(entry("A", 1, 1, 2, 3, 1000), 61000) ==
          "(1, 2, 3) · 1m ago");
    check(dropdownItemSubtitle(entry("A", 1, 1, 2, 3, 0), 61000) ==
          "(1, 2, 3)");
    check(dropdownItemTag("teleport_history_item", 2) ==
          "teleport_history_item_2");
    check(dropdownIsExpanded(std::optional<bool>(true), false));
    check(!dropdownIsExpanded(std::nullopt, false));
    const auto sel = dropdownSelectEffects();
    check(sel.searchQuery.empty() && !sel.expanded &&
          sel.reportSelection);
    check(kDropdownListMaxHeightDp == 216 &&
          kDropdownEnterExpandMs == 200 &&
          kDropdownExitShrinkMs == 180);

    // Teleport banner.
    check(kBannerEnterFadeMs == 200 && kBannerExitFadeMs == 260);
    check(shouldShowBanner(true, TeleportPresentationMode::BannerRemote,
                           TeleportPhaseKind::InProgress));
    check(!shouldShowBanner(true, TeleportPresentationMode::SilentLocal,
                            TeleportPhaseKind::InProgress));
    check(shouldShowBanner(true, TeleportPresentationMode::SilentLocal,
                           TeleportPhaseKind::Failed));
    check(!shouldShowBanner(false, TeleportPresentationMode::BannerRemote,
                            TeleportPhaseKind::Failed));
    check(isReducedMotion(0.0f) && !isReducedMotion(1.0f));
    check(!bannerEnterAnimated(true) && bannerEnterAnimated(false));
    check(bannerProgressTweenMs(true) == 0 &&
          bannerProgressTweenMs(false) == 220);
    check(bannerProgressFraction(150) == 1.0f &&
          bannerProgressFraction(-5) == 0.0f &&
          bannerProgressFraction(50) == 0.5f);
    check(bannerLogoAnimated(false) && !bannerLogoAnimated(true));
    check(std::string(bannerHistoryToggleDescription(true)) ==
          "Hide recent teleport locations");

    // Root overlay / navigation / cockpit.
    check(inOwnMcpCard(true, "MCP_AGENT", "WORLD", ""));
    check(inOwnMcpCard(false, "NONE", "WORLD", ""));
    check(inOwnMcpCard(false, "NONE", "MORE", "MCP_AGENT"));
    check(!inOwnMcpCard(false, "NONE", "MORE", "SETTINGS"));
    check(!inOwnMcpCard(true, "SETTINGS", "WORLD", ""));
    check(showsApprovalOverlay(2, false) &&
          !showsApprovalOverlay(2, true) &&
          !showsApprovalOverlay(0, false));
    const std::vector<std::string> tabs = {"WORLD", "CHAT", "MORE"};
    const auto tabNav = resolveTabNavigation(tabs, "WORLD", true, "chat");
    check(tabNav.matched && tabNav.tab == "CHAT" && !tabNav.zenMode &&
          tabNav.consume);
    const auto tabMiss =
        resolveTabNavigation(tabs, "WORLD", true, "nope");
    check(!tabMiss.matched && tabMiss.tab == "WORLD" && tabMiss.zenMode &&
          tabMiss.consume);
    const auto zenOn = resolveZenNavigation("CHAT", true);
    check(zenOn.tab == "WORLD" && zenOn.zenMode && zenOn.consume);
    const auto zenOff = resolveZenNavigation("CHAT", false);
    check(zenOff.tab == "CHAT" && !zenOff.zenMode);
    check(useSplitCockpit("WORLD", false, 840, true));
    check(!useSplitCockpit("WORLD", false, 839, true));
    check(!useSplitCockpit("WORLD", true, 1200, true));
    check(showsSplitCockpitExpand(false, 840, false));
    check(!showsSplitCockpitExpand(false, 840, true));
    check(showsRootBanners(false) && !showsRootBanners(true));
    check(!showsAutoPilotBanner(false, "RADAR") &&
          showsAutoPilotBanner(false, "WORLD"));

    // More / Login / World navigation.
    const std::vector<std::string> moreScreens = {"MCP_AGENT",
                                                  "SETTINGS"};
    const auto moreNull = resolveMoreNavigation(
        moreScreens, std::optional<std::string>("SETTINGS"),
        std::nullopt);
    check(moreNull.matched && !moreNull.screen.has_value() &&
          moreNull.clearReturnScreen && moreNull.consume);
    const auto moreHit = resolveMoreNavigation(
        moreScreens, std::nullopt,
        std::optional<std::string>("mcp_agent"));
    check(moreHit.matched && moreHit.screen == "MCP_AGENT");
    const auto moreMiss = resolveMoreNavigation(
        moreScreens, std::optional<std::string>("SETTINGS"),
        std::optional<std::string>("nope"));
    check(!moreMiss.matched && moreMiss.screen == "SETTINGS" &&
          !moreMiss.clearReturnScreen && moreMiss.consume);
    check(startupOverlayNames().size() == 6);
    check(startupOverlayBackTarget("MCP_AGENT") == "NONE");
    check(startupOverlayBackTarget("CONTROLS") == "CONTROLS");
    const auto ovDiag = resolveStartupOverlayNavigation(
        "NONE", false, "diagnostics");
    check(ovDiag.matched && ovDiag.overlay == "DIAGNOSTICS" &&
          ovDiag.openedDiagnosticsDirectly && ovDiag.consume);
    const auto ovMcp =
        resolveStartupOverlayNavigation("NONE", false, "MCP_AGENT");
    check(ovMcp.matched && !ovMcp.openedDiagnosticsDirectly);
    const auto ovMiss =
        resolveStartupOverlayNavigation("SETTINGS", false, "zzz");
    check(!ovMiss.matched && ovMiss.overlay == "SETTINGS" &&
          ovMiss.consume);
    const auto toolNav = resolveWorldToolNavigation(
        {"NONE", "PHOTO"}, "NONE", "photo");
    check(toolNav.matched && toolNav.tool == "PHOTO" && toolNav.consume);
    check(std::string(worldToolAfterRecentSelect()) == "NONE");

    // Outfit entries.
    Inventory oinv;
    InventoryItem tattoo;
    tattoo.id = "tat1";
    tattoo.name = "Ink";
    tattoo.assetType = 5;
    tattoo.invType = 18;
    tattoo.flags = 14;
    InventoryItem tattooLink;
    tattooLink.id = "tatlink";
    tattooLink.name = "";
    tattooLink.assetType = 24;
    tattooLink.invType = 18;
    tattooLink.assetId = "tat1";
    tattooLink.flags = 14;
    InventoryItem body;
    body.id = "body1";
    body.name = "Shape X";
    body.assetType = 13;
    body.invType = 18;
    body.flags = 0;
    oinv.items = {tattoo, tattooLink, body};
    const std::vector<InventoryItem> worn = {tattooLink, body, shirt};
    const std::vector<WornItemVerdict> verdicts = {
        {true, wearable_resolution::WearableType::Tattoo},
        {true, std::nullopt},
        {false, std::nullopt}};
    const std::vector<LiveWearable> live = {
        {wearable_resolution::WearableType::Tattoo, "tat1"},
        {wearable_resolution::WearableType::Alpha, "ghost"}};
    const auto entries =
        outfitWearableEntries(oinv, worn, verdicts, live);
    check(entries.size() == 3);
    check(entries[0].slotLabel == "Tattoo" && entries[0].name == "Ink");
    check(entries[1].slotLabel == "Body Part" &&
          entries[1].name == "Shape X");
    check(entries[2].slotLabel == "Alpha Mask" &&
          entries[2].name == "Alpha Mask");
    check(outfitBomCount(entries) == 2);
    check(outfitWearableSummary(3, 2, 1) ==
          "3 wearables (2 BoM layers) · 1 classic slot(s) BoM-active");
    return r;
}

} // namespace linkpoint::mcp_ui_teleport
