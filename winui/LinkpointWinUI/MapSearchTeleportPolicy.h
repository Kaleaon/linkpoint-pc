// MapSearchTeleportPolicy.h — Windows mirror of Android PR74
// merge d7d605503b313930b84bd6210ff3d46512be83dc "Interactive
// grid-aware world map, search inspector teleports, and safe
// slash teleports" (parents bc125f74 + 841262a3), mirror
// cycle 433. Diff pinned via PAT route (gh.py GET,
// GH_LIMIT=1000000; 13 files, +2656/-273).
//
// Bounded chunk: the shared decision contract, not the Compose
// map/search screens (1,226 lines of UI) and not the procedural
// terrain PNG encoder. Pinned semantics:
//  - Wire ids (Low): ParcelInfoRequest 54 / Reply 55,
//    EventInfoRequest 179 / Reply 180, JoinGroupRequest 343 /
//    Reply 344, MapBlockRequest 407 (MapNameRequest 408 and
//    MapBlockReply 409 pre-existing). Requests are reliable.
//    MapBlockRequest body after AgentData: Flags u32, EstateID
//    u32, Godlike bool, MinX/MaxX/MinY/MaxY u16 each clamped
//    0..65535. ParcelInfo/JoinGroup carry one UUID;
//    EventInfo carries EventID u32.
//  - ParcelInfoReply fields: AgentID, ParcelID, OwnerID,
//    Name str1, Description str1, ActualArea s32, BillableArea
//    s32, Flags u8, GlobalX/Y/Z f32, SimName str1, SnapshotID,
//    Dwell f32, SalePrice s32, AuctionID s32. EventInfoReply:
//    AgentID, EventID u32, Creator/Name/Category str1,
//    Description str2, Date str1, DateUTC/Duration/Cover/
//    Amount u32, SimName str1, GlobalPos vec3d, EventFlags
//    u32. JoinGroupReply: AgentID, GroupID, Success bool.
//  - Directory coordinates: grid = trunc(global/256) clamped
//    >= 0; local = positive-mod(global,256) clamped 1..254;
//    localZ clamped 0..4096; region handle is 0 when both
//    globals <= 0, else ((gridX*256)<<32)|(gridY*256).
//    Maturity: flag bit 0x02 Adult wins over 0x01 Moderate,
//    else General (parcel Flags and event EventFlags alike).
//  - SimAccess rating: 13 General, 21 Moderate, 42 Adult,
//    254 Offline, 255 Water, anything else (incl. absent)
//    Unknown. A map block is online iff present, name
//    non-blank, access neither 254 nor 255 (unknown access
//    with a name counts online — as-is).
//  - Grid-aware tiles: tile URL exists ONLY from the login
//    `map-server-url`; there is NO fallback to Second Life
//    Agni imagery on other grids. Base is trimmed, trailing
//    '/' stripped, must parse with http/https scheme, a
//    non-blank host and no user-info, else null. Negative
//    grid coords -> null. Zoom clamps 1..8, coords align down
//    to the zoom step, path /map-<z>-<x>-<y>-objects.jpg.
//    Login value: string as-is, list -> first element
//    stringified (empty list -> ""), other -> stringified,
//    absent -> ""; sanitized, trailing '/' stripped, empty
//    -> null. (Android's sanitizeOptionalHttpUrl body is not
//    in the PR74 diff; this header applies the MapTiles
//    sanitizer as the Windows translation — flagged.)
//  - requestMapBlocks: no-op unless CONNECTED; suppressed
//    while a map-name lookup is pending; marks the request
//    active until now+3000 ms; rectangle normalized lo<=hi
//    per axis and clamped 0..65535 before sending.
//  - MapBlockReply merge: blocks with x>0 or y>0 upsert by
//    (x,y) (a 0,0 block is the not-found sentinel and never
//    stored; negative coords are stored as-is). A pending
//    name-lookup waiter completes when: no target was set,
//    OR a block name matches the target case-insensitively,
//    OR the 0,0 blank-name sentinel arrives, OR the reply is
//    empty and the 3 s map-block window has expired.
//  - Current-region seeding: skipped when handle is 0 or the
//    region name is blank; an existing same-name block is
//    kept untouched; otherwise seeded with access default
//    13, water height default 20 clamped 0..255, agents =
//    nearby+1 capped at 255, flags 0, null map image.
//  - Inspector waits (parcel/event/join-group/group-profile):
//    8,000 ms timeout; registering a new wait for the same
//    key cancels the previous one; cleanup removes only its
//    own wait; login/teardown cancels and clears all waits.
//    Group profile answers from cache without a request.
//    Join timeout -> false; parcel/event timeout -> null.
//  - JoinGroupReply: completes the waiter; on success, when
//    CONNECTED, an AgentDataUpdateRequest follows and a
//    system line "Joined <label>" (known group name, else
//    cached profile name, else "group"); on failure an error
//    notice "Could not join group" and no system line.
//  - Map tap: world coords floor to grid; negative grid, or
//    a block that is neither the current region nor online,
//    resolves OfflineWater (teleport unavailable). Online
//    taps clamp local coords 1..254, name falls back block
//    name -> current region name -> "Region <gx>, <gy>",
//    access falls back block -> current (current only).
//    Viewport: screen<->grid with tile size floored at 1 px
//    for screen->grid and pan (grid->screen uses the raw
//    tile size — as-is); pan clamps centre 0..65535.
//  - Safe slash teleport: unconnected dispatch is not
//    handled (false). With an async scope, teleport failures
//    are caught (cancellation rethrown) and reported as a
//    system line 'Teleport to "<name>" failed: <reason>',
//    blank reason -> "Region lookup failed". Without a
//    scope, only a same-region (case-insensitive) destination
//    teleports locally; anything else reports 'Teleport to
//    "<name>" could not be started'. System lines are
//    trimmed; empty ones are dropped.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP. Desktop translation, not an Android copy: on Windows
// this policy sits beside the future WinUI map/search surface
// (mouse pan/zoom + keyboard search in desktop parameters);
// the base DLL/session layer owns the actual UDP/HTTP work.
// UNVERIFIED-ON-WINDOWS until compiled with MSVC/WinUI.

#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace linkpoint::map_search_teleport {

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

// --- Wire ids (Low) -------------------------------------------------
inline constexpr int kParcelInfoRequest = 54;
inline constexpr int kParcelInfoReply = 55;
inline constexpr int kEventInfoRequest = 179;
inline constexpr int kEventInfoReply = 180;
inline constexpr int kJoinGroupRequest = 343;
inline constexpr int kJoinGroupReply = 344;
inline constexpr int kMapBlockRequest = 407;
inline constexpr int kMapNameRequest = 408;
inline constexpr int kMapBlockReply = 409;
inline constexpr bool kRequestsReliable = true;
inline constexpr std::int64_t kInspectorWaitTimeoutMs = 8000;
inline constexpr std::int64_t kMapBlockActiveWindowMs = 3000;

inline int clampInt(int v, int lo, int hi) {
    return std::max(lo, std::min(hi, v));
}
inline float clampFloat(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}
inline bool isBlank(const std::string& s) {
    return s.find_first_not_of(" \t\r\n") == std::string::npos;
}
inline std::string trim(const std::string& s) {
    const auto b = s.find_first_not_of(" \t\r\n");
    if (b == std::string::npos) return "";
    const auto e = s.find_last_not_of(" \t\r\n");
    return s.substr(b, e - b + 1);
}
inline std::string lowerAscii(std::string s) {
    for (char& c : s)
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    return s;
}
inline bool equalsIgnoreCase(const std::string& a, const std::string& b) {
    return lowerAscii(a) == lowerAscii(b);
}

// --- Coordinates ----------------------------------------------------
inline std::uint64_t regionHandle(int gridX, int gridY) {
    return (static_cast<std::uint64_t>(
                static_cast<std::int64_t>(gridX) * 256) << 32) |
           (static_cast<std::uint64_t>(
                static_cast<std::int64_t>(gridY) * 256) & 0xFFFFFFFFULL);
}
inline int gridFromGlobal(double global) {
    // Kotlin Double.toInt() truncates toward zero.
    return std::max(0, static_cast<int>(global / 256.0));
}
inline float localFromGlobal(double global) {
    double m = std::fmod(global, 256.0);
    if (m < 0) m += 256.0;
    return clampFloat(static_cast<float>(m), 1.0f, 254.0f);
}
inline float localZFromGlobal(double globalZ) {
    return clampFloat(static_cast<float>(globalZ), 0.0f, 4096.0f);
}
inline std::uint64_t directoryRegionHandle(double gx, double gy) {
    if (gx <= 0.0 && gy <= 0.0) return 0;
    return regionHandle(gridFromGlobal(gx), gridFromGlobal(gy));
}
inline std::uint64_t globalToRegionHandle(double gx, double gy) {
    const int x = std::max(0, static_cast<int>(std::floor(gx / 256.0)));
    const int y = std::max(0, static_cast<int>(std::floor(gy / 256.0)));
    return regionHandle(x, y);
}
inline const char* maturityLabel(std::uint64_t flags) {
    if (flags & 0x02ULL) return "Adult";
    if (flags & 0x01ULL) return "Moderate";
    return "General";
}
inline const char* ratingName(std::optional<int> access) {
    if (!access) return "Unknown";
    switch (*access) {
        case 13: return "General";
        case 21: return "Moderate";
        case 42: return "Adult";
        case 254: return "Offline";
        case 255: return "Water";
        default: return "Unknown";
    }
}

struct MapBlock {
    int x = 0;
    int y = 0;
    std::string name;
    int access = 0;
    std::uint64_t regionFlags = 0;
    int waterHeight = 0;
    int agents = 0;
    bool mapImageIsNull = true;
};
inline bool isBlockOnline(const std::optional<MapBlock>& block) {
    return block && !isBlank(block->name) && block->access != 254 &&
           block->access != 255;
}

// --- Grid-aware tile URL --------------------------------------------
inline std::optional<std::string> sanitizeMapServerBase(
    const std::optional<std::string>& raw) {
    if (!raw) return std::nullopt;
    std::string t = trim(*raw);
    while (!t.empty() && t.back() == '/') t.pop_back();
    if (t.empty()) return std::nullopt;
    const auto schemeEnd = t.find("://");
    if (schemeEnd == std::string::npos) return std::nullopt;
    const std::string scheme = lowerAscii(t.substr(0, schemeEnd));
    if (scheme != "http" && scheme != "https") return std::nullopt;
    const std::string rest = t.substr(schemeEnd + 3);
    const std::string authority = rest.substr(0, rest.find('/'));
    if (authority.empty() || authority.find('@') != std::string::npos)
        return std::nullopt;
    const std::string host = authority.substr(0, authority.find(':'));
    if (isBlank(host)) return std::nullopt;
    if (t.find_first_of(" \t\r\n") != std::string::npos)
        return std::nullopt;
    return t;
}
inline std::optional<std::string> tileUrl(
    int x, int y, const std::optional<std::string>& mapServerUrl,
    int zoomLevel = 1) {
    if (x < 0 || y < 0) return std::nullopt;
    const auto base = sanitizeMapServerBase(mapServerUrl);
    if (!base) return std::nullopt;
    const int z = clampInt(zoomLevel, 1, 8);
    const int step = 1 << (z - 1);
    const int ax = (x / step) * step;
    const int ay = (y / step) * step;
    return *base + "/map-" + std::to_string(z) + "-" +
           std::to_string(ax) + "-" + std::to_string(ay) +
           "-objects.jpg";
}
// Login `map-server-url` extraction: caller stringifies per the
// pinned rules (list -> first element, absent -> "") first.
inline std::optional<std::string> loginMapServerUrl(
    const std::string& stringified) {
    auto v = sanitizeMapServerBase(stringified);
    if (!v || v->empty()) return std::nullopt;
    return v;
}

// --- MapBlock request / reply ---------------------------------------
struct MapBlockRequestDecision {
    bool send = false;
    int loX = 0, hiX = 0, loY = 0, hiY = 0;
    std::int64_t activeUntilMs = 0;
};
inline MapBlockRequestDecision requestMapBlocks(
    bool connected, bool nameLookupPending, std::int64_t nowMs,
    int minX, int maxX, int minY, int maxY) {
    MapBlockRequestDecision d;
    if (!connected || nameLookupPending) return d;
    d.send = true;
    d.activeUntilMs = nowMs + kMapBlockActiveWindowMs;
    d.loX = clampInt(std::min(minX, maxX), 0, 65535);
    d.hiX = clampInt(std::max(minX, maxX), 0, 65535);
    d.loY = clampInt(std::min(minY, maxY), 0, 65535);
    d.hiY = clampInt(std::max(minY, maxY), 0, 65535);
    return d;
}
// Upsert merge; returns blocks actually stored.
inline int mergeMapBlocks(std::vector<MapBlock>& store,
                          const std::vector<MapBlock>& incoming) {
    int stored = 0;
    for (const auto& b : incoming) {
        if (!(b.x > 0 || b.y > 0)) continue;
        auto it = std::find_if(store.begin(), store.end(),
                               [&](const MapBlock& s) {
                                   return s.x == b.x && s.y == b.y;
                               });
        if (it == store.end()) store.push_back(b); else *it = b;
        ++stored;
    }
    return stored;
}
inline bool nameLookupWaiterCompletes(
    bool hasWaiter, const std::optional<std::string>& target,
    const std::vector<MapBlock>& blocks, std::int64_t nowMs,
    std::int64_t mapBlockActiveUntilMs) {
    if (!hasWaiter) return false;
    if (!target) return true;
    for (const auto& b : blocks)
        if (equalsIgnoreCase(b.name, *target)) return true;
    for (const auto& b : blocks)
        if (b.x == 0 && b.y == 0 && isBlank(b.name)) return true;
    return blocks.empty() && nowMs >= mapBlockActiveUntilMs;
}
struct SeedDecision {
    bool seed = false;
    MapBlock block;
};
inline SeedDecision seedCurrentRegionBlock(
    std::uint64_t handle, int gridX, int gridY,
    const std::optional<std::string>& regionName,
    std::optional<int> access, std::optional<float> waterHeight,
    int nearbyCount, const std::optional<MapBlock>& existing) {
    SeedDecision d;
    if (handle == 0 || !regionName || isBlank(*regionName)) return d;
    if (existing && existing->name == *regionName) return d;
    d.seed = true;
    d.block.x = gridX;
    d.block.y = gridY;
    d.block.name = *regionName;
    d.block.access = access.value_or(13);
    d.block.regionFlags = 0;
    d.block.waterHeight =
        clampInt(static_cast<int>(waterHeight.value_or(20.0f)), 0, 255);
    d.block.agents = std::min(nearbyCount + 1, 255);
    d.block.mapImageIsNull = true;
    return d;
}

// --- Inspector waits --------------------------------------------------
struct WaitRegistration {
    bool cancelsPrevious = false;
    std::int64_t timeoutMs = kInspectorWaitTimeoutMs;
};
inline WaitRegistration registerWait(bool previousWaitPresent) {
    return WaitRegistration{previousWaitPresent,
                            kInspectorWaitTimeoutMs};
}
inline bool cleanupRemovesWait(bool cleanupWaitIsRegisteredWait) {
    return cleanupWaitIsRegisteredWait;
}
inline bool groupProfileNeedsRequest(bool cachedProfilePresent) {
    return !cachedProfilePresent;
}

// --- Join group -------------------------------------------------------
struct JoinGroupOutcome {
    bool completeWaiter = true;
    bool sendAgentDataUpdate = false;
    std::optional<std::string> systemLine;
    std::optional<std::string> errorNotice;
};
inline JoinGroupOutcome joinGroupReply(
    bool success, bool connected,
    const std::optional<std::string>& knownName,
    const std::optional<std::string>& profileName) {
    JoinGroupOutcome o;
    if (success) {
        o.sendAgentDataUpdate = connected;
        const std::string label =
            knownName ? *knownName
                      : (profileName ? *profileName : "group");
        o.systemLine = "Joined " + label;
    } else {
        o.errorNotice = "Could not join group";
    }
    return o;
}

// --- Map viewport / tap ----------------------------------------------
struct Viewport {
    float centerGridX = 0;
    float centerGridY = 0;
    float tileSizePx = 64;
};
inline std::pair<float, float> screenToGrid(const Viewport& v, float tapX,
                                            float tapY, float widthPx,
                                            float heightPx) {
    const float safe = std::max(v.tileSizePx, 1.0f);
    return {v.centerGridX + (tapX - widthPx / 2.0f) / safe,
            v.centerGridY - (tapY - heightPx / 2.0f) / safe};
}
inline std::pair<float, float> gridToScreen(const Viewport& v, float wx,
                                            float wy, float widthPx,
                                            float heightPx) {
    return {widthPx / 2.0f + (wx - v.centerGridX) * v.tileSizePx,
            heightPx / 2.0f - (wy - v.centerGridY) * v.tileSizePx};
}
inline Viewport panByPixels(Viewport v, float panX, float panY) {
    const float safe = std::max(v.tileSizePx, 1.0f);
    v.centerGridX = clampFloat(v.centerGridX - panX / safe, 0, 65535);
    v.centerGridY = clampFloat(v.centerGridY + panY / safe, 0, 65535);
    return v;
}
struct TapResult {
    bool online = false;  // false = OfflineWater
    int gridX = 0, gridY = 0;
    float localX = 0, localY = 0;
    std::string regionName;
    std::optional<int> access;
    std::uint64_t handle = 0;
};
inline TapResult resolveTap(float worldX, float worldY,
                            const std::optional<MapBlock>& block,
                            int currentGridX, int currentGridY,
                            const std::optional<std::string>& curName,
                            std::optional<int> curAccess) {
    TapResult r;
    r.gridX = static_cast<int>(std::floor(worldX));
    r.gridY = static_cast<int>(std::floor(worldY));
    if (r.gridX < 0 || r.gridY < 0) return r;
    const bool isCurrent =
        r.gridX == currentGridX && r.gridY == currentGridY;
    if (!isCurrent && !isBlockOnline(block)) return r;
    r.online = true;
    r.localX = clampFloat(
        (worldX - static_cast<float>(r.gridX)) * 256.0f, 1, 254);
    r.localY = clampFloat(
        (worldY - static_cast<float>(r.gridY)) * 256.0f, 1, 254);
    if (block && !isBlank(block->name))
        r.regionName = block->name;
    else if (isCurrent && curName && !isBlank(*curName))
        r.regionName = *curName;
    else
        r.regionName = "Region " + std::to_string(r.gridX) + ", " +
                       std::to_string(r.gridY);
    r.access = block ? std::optional<int>(block->access)
                     : (isCurrent ? curAccess : std::nullopt);
    r.handle = regionHandle(r.gridX, r.gridY);
    return r;
}

// --- Safe slash teleport ----------------------------------------------
enum class SlashTeleportAction {
    NotHandled,        // unconnected
    AsyncTeleport,     // scope present: guarded async teleport
    LocalTeleport,     // no scope, same region
    CouldNotStart,     // no scope, other/unknown region
};
inline SlashTeleportAction slashTeleportAction(
    bool connected, bool hasScope,
    const std::optional<std::string>& currentRegion,
    const std::string& destination) {
    if (!connected) return SlashTeleportAction::NotHandled;
    if (hasScope) return SlashTeleportAction::AsyncTeleport;
    if (currentRegion && equalsIgnoreCase(*currentRegion, destination))
        return SlashTeleportAction::LocalTeleport;
    return SlashTeleportAction::CouldNotStart;
}
inline std::string slashTeleportFailureLine(
    const std::string& regionName,
    const std::optional<std::string>& reason) {
    const std::string r =
        (reason && !isBlank(*reason)) ? *reason : "Region lookup failed";
    return "Teleport to \"" + regionName + "\" failed: " + r;
}
inline std::string slashTeleportCouldNotStartLine(
    const std::string& regionName) {
    return "Teleport to \"" + regionName + "\" could not be started";
}
inline std::optional<std::string> appendSystemMessage(
    const std::string& text) {
    const std::string clean = trim(text);
    if (clean.empty()) return std::nullopt;
    return clean;
}

// --- Self-test ----------------------------------------------------------
inline SelfTestResult mapSearchTeleportSelfTest() {
    SelfTestResult r;
    auto check = [&](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    check(kParcelInfoRequest == 54 && kParcelInfoReply == 55);
    check(kEventInfoRequest == 179 && kEventInfoReply == 180);
    check(kJoinGroupRequest == 343 && kJoinGroupReply == 344);
    check(kMapBlockRequest == 407 && kMapNameRequest == 408 &&
          kMapBlockReply == 409);
    check(kRequestsReliable && kInspectorWaitTimeoutMs == 8000 &&
          kMapBlockActiveWindowMs == 3000);
    // Coordinates.
    check(gridFromGlobal(256.0 * 1000 + 128) == 1000);
    check(gridFromGlobal(-300.0) == 0);
    check(localFromGlobal(256.0 * 10 + 0.0) == 1.0f);
    check(localFromGlobal(256.0 * 10 + 255.0) == 254.0f);
    check(localFromGlobal(-10.0) == 246.0f);
    check(localZFromGlobal(-5.0) == 0.0f);
    check(localZFromGlobal(9999.0) == 4096.0f);
    check(directoryRegionHandle(0, 0) == 0);
    check(directoryRegionHandle(-1, -1) == 0);
    check(directoryRegionHandle(256.0 * 3, 256.0 * 4) ==
          regionHandle(3, 4));
    check(globalToRegionHandle(256.0 * 3 + 10, 256.0 * 4 + 10) ==
          regionHandle(3, 4));
    check(regionHandle(1, 2) ==
          ((static_cast<std::uint64_t>(256) << 32) | 512ULL));
    check(std::string(maturityLabel(0x03)) == "Adult");
    check(std::string(maturityLabel(0x01)) == "Moderate");
    check(std::string(maturityLabel(0x00)) == "General");
    check(std::string(ratingName(13)) == "General");
    check(std::string(ratingName(21)) == "Moderate");
    check(std::string(ratingName(42)) == "Adult");
    check(std::string(ratingName(254)) == "Offline");
    check(std::string(ratingName(255)) == "Water");
    check(std::string(ratingName(0)) == "Unknown");
    check(std::string(ratingName(std::nullopt)) == "Unknown");
    MapBlock online{10, 10, "Here", 21, 0, 20, 1, true};
    check(isBlockOnline(online));
    check(!isBlockOnline(std::nullopt));
    MapBlock blank = online; blank.name = "  ";
    check(!isBlockOnline(blank));
    MapBlock off = online; off.access = 254;
    check(!isBlockOnline(off));
    MapBlock water = online; water.access = 255;
    check(!isBlockOnline(water));
    MapBlock unknown = online; unknown.access = 0;
    check(isBlockOnline(unknown));
    // Tile URL: grid-aware, never Agni fallback.
    check(!tileUrl(1000, 1000, std::nullopt));
    check(!tileUrl(1000, 1000, std::string("")));
    check(!tileUrl(-1, 1000, std::string("https://maps.example.com")));
    check(tileUrl(1000, 1001, std::string("https://maps.example.com/")) ==
          std::optional<std::string>(
              "https://maps.example.com/map-1-1000-1001-objects.jpg"));
    check(tileUrl(1003, 1005, std::string("http://grid.example:8080/tiles"),
                  3) ==
          std::optional<std::string>(
              "http://grid.example:8080/tiles/map-3-1000-1004-objects.jpg"));
    check(tileUrl(1000, 1000, std::string("https://maps.example.com"), 99)
              ->find("/map-8-") != std::string::npos);
    check(!tileUrl(1, 1, std::string("ftp://maps.example.com")));
    check(!tileUrl(1, 1, std::string("https://user@maps.example.com")));
    check(!tileUrl(1, 1, std::string("not a url")));
    check(loginMapServerUrl("https://maps.example.com//") ==
          std::optional<std::string>("https://maps.example.com"));
    check(!loginMapServerUrl(""));
    check(!loginMapServerUrl("javascript:alert(1)"));
    // MapBlock request gating/normalization.
    check(!requestMapBlocks(false, false, 0, 0, 1, 0, 1).send);
    check(!requestMapBlocks(true, true, 0, 0, 1, 0, 1).send);
    auto req = requestMapBlocks(true, false, 1000, 10, 5, 70000, -3);
    check(req.send && req.loX == 5 && req.hiX == 10 && req.loY == 0 &&
          req.hiY == 65535 && req.activeUntilMs == 4000);
    // Merge + waiter.
    std::vector<MapBlock> store;
    MapBlock sentinel{0, 0, "", 255, 0, 0, 0, true};
    check(mergeMapBlocks(store, {sentinel, online}) == 1);
    check(store.size() == 1 && store[0].name == "Here");
    MapBlock renamed = online; renamed.name = "There";
    check(mergeMapBlocks(store, {renamed}) == 1);
    check(store.size() == 1 && store[0].name == "There");
    MapBlock neg{-1, 5, "Neg", 13, 0, 20, 0, true};
    check(mergeMapBlocks(store, {neg}) == 1 && store.size() == 2);
    check(!nameLookupWaiterCompletes(false, std::nullopt, {}, 0, 0));
    check(nameLookupWaiterCompletes(true, std::nullopt, {}, 0, 9999));
    check(nameLookupWaiterCompletes(true, std::string("there"),
                                    {renamed}, 0, 9999));
    check(nameLookupWaiterCompletes(true, std::string("Elsewhere"),
                                    {sentinel}, 0, 9999));
    check(!nameLookupWaiterCompletes(true, std::string("Elsewhere"),
                                     {renamed}, 0, 9999));
    check(!nameLookupWaiterCompletes(true, std::string("Elsewhere"), {},
                                     100, 9999));
    check(nameLookupWaiterCompletes(true, std::string("Elsewhere"), {},
                                    9999, 9999));
    // Seeding.
    check(!seedCurrentRegionBlock(0, 1, 2, std::string("A"),
                                  std::nullopt, std::nullopt, 0,
                                  std::nullopt).seed);
    check(!seedCurrentRegionBlock(9, 1, 2, std::string(" "),
                                  std::nullopt, std::nullopt, 0,
                                  std::nullopt).seed);
    auto seed = seedCurrentRegionBlock(9, 1, 2, std::string("A"),
                                       std::nullopt, std::nullopt, 300,
                                       std::nullopt);
    check(seed.seed && seed.block.access == 13 &&
          seed.block.waterHeight == 20 && seed.block.agents == 255 &&
          seed.block.mapImageIsNull);
    check(!seedCurrentRegionBlock(9, 1, 2, std::string("A"), 42, 30.0f,
                                  0, seed.block).seed);
    auto reseed = seedCurrentRegionBlock(9, 1, 2, std::string("B"), 42,
                                         300.0f, 2, seed.block);
    check(reseed.seed && reseed.block.access == 42 &&
          reseed.block.waterHeight == 255 && reseed.block.agents == 3);
    // Waits / join.
    check(registerWait(true).cancelsPrevious);
    check(!registerWait(false).cancelsPrevious);
    check(registerWait(false).timeoutMs == 8000);
    check(cleanupRemovesWait(true) && !cleanupRemovesWait(false));
    check(!groupProfileNeedsRequest(true));
    check(groupProfileNeedsRequest(false));
    auto joined = joinGroupReply(true, true, std::string("Fans"),
                                 std::nullopt);
    check(joined.completeWaiter && joined.sendAgentDataUpdate &&
          joined.systemLine == std::optional<std::string>("Joined Fans") &&
          !joined.errorNotice);
    auto joinedOff = joinGroupReply(true, false, std::nullopt,
                                    std::string("Crew"));
    check(!joinedOff.sendAgentDataUpdate &&
          joinedOff.systemLine ==
              std::optional<std::string>("Joined Crew"));
    auto joinedAnon = joinGroupReply(true, true, std::nullopt,
                                     std::nullopt);
    check(joinedAnon.systemLine ==
          std::optional<std::string>("Joined group"));
    auto joinFail = joinGroupReply(false, true, std::string("Fans"),
                                   std::nullopt);
    check(!joinFail.sendAgentDataUpdate && !joinFail.systemLine &&
          joinFail.errorNotice ==
              std::optional<std::string>("Could not join group"));
    // Viewport / tap.
    Viewport v{1000.5f, 1000.5f, 64.0f};
    auto g = screenToGrid(v, 400, 300, 800, 600);
    check(g.first == 1000.5f && g.second == 1000.5f);
    auto s = gridToScreen(v, 1001.5f, 999.5f, 800, 600);
    check(s.first == 464.0f && s.second == 364.0f);
    Viewport panned = panByPixels(v, 64, -64);
    check(panned.centerGridX == 999.5f && panned.centerGridY == 999.5f);
    Viewport clamped = panByPixels(Viewport{0, 0, 64}, 6400, -6400);
    check(clamped.centerGridX == 0 && clamped.centerGridY == 0);
    auto tapOff = resolveTap(-0.5f, 10.5f, std::nullopt, 10, 10,
                             std::nullopt, std::nullopt);
    check(!tapOff.online && tapOff.gridX == -1);
    auto tapWater = resolveTap(11.5f, 10.5f, water, 10, 10,
                               std::nullopt, std::nullopt);
    check(!tapWater.online);
    auto tapOn = resolveTap(10.5f, 10.25f, online, 9, 9, std::nullopt,
                            std::nullopt);
    check(tapOn.online && tapOn.regionName == "Here" &&
          tapOn.localX == 128.0f && tapOn.localY == 64.0f &&
          tapOn.access == std::optional<int>(21) &&
          tapOn.handle == regionHandle(10, 10));
    auto tapCur = resolveTap(10.0f, 10.999f, std::nullopt, 10, 10,
                             std::string("Home"), 13);
    check(tapCur.online && tapCur.regionName == "Home" &&
          tapCur.localX == 1.0f && tapCur.localY == 254.0f &&
          tapCur.access == std::optional<int>(13));
    auto tapAnon = resolveTap(10.5f, 10.5f, std::nullopt, 10, 10,
                              std::nullopt, std::nullopt);
    check(tapAnon.online && tapAnon.regionName == "Region 10, 10" &&
          !tapAnon.access);
    // Slash teleport safety.
    check(slashTeleportAction(false, true, std::nullopt, "A") ==
          SlashTeleportAction::NotHandled);
    check(slashTeleportAction(true, true, std::nullopt, "A") ==
          SlashTeleportAction::AsyncTeleport);
    check(slashTeleportAction(true, false, std::string("home"), "HOME") ==
          SlashTeleportAction::LocalTeleport);
    check(slashTeleportAction(true, false, std::string("Home"), "Away") ==
          SlashTeleportAction::CouldNotStart);
    check(slashTeleportAction(true, false, std::nullopt, "Away") ==
          SlashTeleportAction::CouldNotStart);
    check(slashTeleportFailureLine("Away", std::string("no route")) ==
          "Teleport to \"Away\" failed: no route");
    check(slashTeleportFailureLine("Away", std::string("  ")) ==
          "Teleport to \"Away\" failed: Region lookup failed");
    check(slashTeleportFailureLine("Away", std::nullopt) ==
          "Teleport to \"Away\" failed: Region lookup failed");
    check(slashTeleportCouldNotStartLine("Away") ==
          "Teleport to \"Away\" could not be started");
    check(appendSystemMessage("  hi  ") ==
          std::optional<std::string>("hi"));
    check(!appendSystemMessage("   "));
    return r;
}

}  // namespace linkpoint::map_search_teleport
