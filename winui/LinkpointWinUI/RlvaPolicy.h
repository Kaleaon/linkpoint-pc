// RlvaPolicy.h — Windows mirror of Android PR #114
// merge ed89d920 (feature ec4793eb2e0bc27dc6c1676d71b1fb5962c3d902
// on abbdd3dd, 17 files +1417/-74: #RLV shared folders / gates /
// camera clamp / vision sphere), mirror cycle 456.
// HEAD form verified at Android 5cec099365f33b35f11bc289a4b3b8c845ef1071:
// RlvaEngine.kt blob 42c635476852c29c97ab9ae26a2d2c18f3c6f18e is
// byte-identical feature->HEAD; CameraRig/ViewerSession RLVa lines
// (applyDistanceLimits, rlvaVisionSphere, dispatchRlvaShared*,
// fartouch HUD exemption) still present at HEAD.
//
// Android semantics pinned (FEATURE only):
//  - RlvaVisionSphereState: defaults dist 0..10 m, value 0..1,
//    tint 0,0,0, mode 0; computeOverlayAlpha inactive=0, else
//    t=clamp((d-max(distMin,0))/(max(distMax,distMin+0.01)-distMin))
//    lerped between clamped valueMin/valueMax, capped [0,0.94].
//  - New effects: FindSharedFolder(channel,criteria),
//    AttachSharedFolder(subPath,recursive,replaceExisting),
//    DetachSharedFolder(subPath,recursive). Commands (force is
//    case-insensitive everywhere now): findfolder:<crit>=<ch> (ch>0),
//    attach/attachover/attachall/attachallover:<path>=force ->
//    (rec,replace) = (F,T)/(F,F)/(T,T)/(T,F), non-force falls back
//    to an "attach" restriction; detach/detachall likewise with a
//    "detach" restriction fallback. setsphere[:dmin/dmax]=n|add
//    activates (1 part = distMax>=0.1, 2+ parts = distMin>=0,
//    distMax>=distMin), =y|rem clears restriction + params.
//    setsphere_distmin/distmax/valuemin/valuemax/tint/mode take
//    param force|n|add only, values clamped (dist>=0, value/tint
//    [0,1], mode [0,2]); tint needs >=3 parseable r/g/b parts.
//    NOTE: a setsphere_* param command creates params but does NOT
//    itself add the "setsphere" restriction — visionSphereState()
//    stays INACTIVE until @setsphere=n. clear[:opt] and
//    releaseObject/clearAll also drop sphere params (clear with an
//    option containing "sphere" drops params too).
//  - normalizeOption: trim, trim '/', lowercase — applied to every
//    restriction key and gate lookup. hasException(behaviour,opt):
//    exact "behaviour:opt" key present (empty opt = false).
//    canAcceptTeleportLure/canSendIm/canReceiveIm now require an
//    explicit per-sender exception key to override the blanket
//    restriction (previously mere absence of a per-sender key
//    allowed it). canSetEnvironment = !setenv. Other gates:
//    sit/unsit/tplm/tploc/sendchat(ch0 only)/recvchat/fly/showinv/
//    showworldmap/showminimap/shownames+shownametags/showloc,
//    detach/addoutfit/remoutfit with optional per-option check.
//  - Shared-folder locks: canAttachSharedFolder false if blanket
//    sharedwear, or exact attach:<prefix>/sharedwear:<prefix> for
//    any ancestor prefix of the normalized path; detach mirror
//    with sharedunwear/detach. isFolderLocked = either side locked.
//  - Camera limits: maxCameraDistanceMeters = min over
//    camdistmax:/camzoommax: values >=0 (floor lowered 0.25 -> 0);
//    minCameraDistanceMeters = max over camdistmin:/camzoommin:.
//    maxTouchDistanceMeters: bare fartouch = 1.5 m, fartouch:<d>
//    min over d>=0. All null when disabled.
//  - visionSphereState aggregation over objects holding the
//    "setsphere" key: distMin=min, distMax=min (then >=distMin),
//    valueMin=max, valueMax=max, tint/mode from the LAST config;
//    INACTIVE when disabled or no setsphere restriction.
//  - #RLV tree: root = direct child of inventory root named "#RLV"
//    (case-insensitive). resolveSharedFolder walks segments
//    case-insensitively, any segment starting '.' (or a dot-folder
//    in the tree) resolves null; empty path = root. Visible
//    subfolders: non-blank, non-dot, alphabetical.
//    querySharedFolderReply: unresolved = ""; plain = child names
//    comma-joined; worn = "|<selfMask>,<child>|<mask>,..." where
//    mask digit1 = direct wearable/attachable items, digit2 =
//    descendant (visible folders only) items, each 0 none /
//    1 none worn / 2 some / 3 all; wearable asset types 5,13,6,49
//    (effective type); worn if item id OR link target id is worn.
//    findSharedFolderPath: BFS over visible folders, criteria is
//    "&&"-separated lowercase keywords all contained in the
//    lowercase relative path; "" if none / no root / no keywords.
//    collectSharedFolderItems: BFS (visited-guarded), items paired
//    with normalized relative folder path, recursion only into
//    visible subfolders when recursive.
//  - CameraRig clamp: MIN_DISTANCE 1.2, MAX_DISTANCE 64.
//    effectiveMax = clamp(maxLimit,0,64) or 64; effectiveMin =
//    min(clamp(minLimit,0,64) or 1.2, effectiveMax).
//    applyDistanceLimits sets both + clamps immediately; clamp on
//    zoom/focus/preset/custom/reset/bookmark/resolveMono; copyFrom
//    carries limits. Zoom out of mouselook only if hi>0.05, landing
//    distance clamp(2.5); zoom into mouselook only when no min
//    limit or minLimit<=1.2. Renderers (Filament + GLES) apply
//    session limits every frame before resolveMono.
//  - ViewerSession: rlvaVisionSphere flow refreshed on enable/
//    command, INACTIVE on clear/disable/logout; attachedItemIds
//    tracked on attach/detach (target + item id), cleared on
//    logout; worn snapshot = worn wearables + attached + COF items
//    and their link targets. setenv gate on set/clear fixed
//    environment ("Environment changes are restricted by RLVa").
//    Shared attach dispatch: skip folder-locked entries; wearable
//    slot needs canAddOutfit(layer) and, replacing, canRemoveOutfit;
//    attachment (type 6/49) needs canAddOutfit(), rez with
//    attachmentPt 0 (replace) or 0x80 (over), track attached ids.
//    Shared detach: skip folder-locked; worn wearable removed
//    unless body-part slot or !canRemoveOutfit(layer); attachment
//    needs canDetach(), detach + untrack ids. Query/find replies
//    sent on channel as chat type 1. Lure accept gate
//    ("Teleport lures are restricted by RLVa"); teleportHome needs
//    tploc AND tplm ("Teleporting home is restricted by RLVa").
//    touchObject returns bool: fartouch blocks when distance >
//    limit+1e-3, HUD points 31..38 (AttachmentPoints.isHud) and
//    self-attached objects exempt, unknown positions not blocked
//    ("Object is too far to touch (RLVa limit: %.1f m)").
//  - UI gates (translated to desktop idiom below): Inventory and
//    World Map locked placeholders (@showinv/@showworldmap) always
//    keep emergency-clear + disable-RLVa reachable; names masked
//    as "A resident" (@shownames), location title "Location hidden
//    (RLVa)" / coords "(—, —, —)" (@showloc); lure Accept disabled
//    + labelled "Locked" / "Blocked by RLVa (@tplure=n)"; EEP/
//    phototools locked (@setenv); touch pre-check limit+1e-3 with
//    "Too far to touch (RLVa limit: %.1f m)" / "Touch blocked by
//    RLVa"; vision-sphere radial overlay under HUD/emergency
//    controls: radius 0.75*max(w,h), center alpha
//    clamp(0.45*alpha,0,0.85), edge alpha clamp(max(alpha,0.25),
//    0,0.94), tint clamped [0,1]; audit flags incl. Inventory/World
//    Map locked, TP lures blocked, Env locked, Touch/Cam bounds,
//    Vision sphere.
//
// Windows audit (cycle 456): no live WinUI RLVa/session/camera/
// inventory surface exists yet (session + inventory live in the
// base core behind the C ABI, U-67). This header is the CONTRACT
// the WinUI shell must consume: mouse+keyboard multi-window
// translation — locked Inventory/Map windows keep emergency
// actions in the window chrome, overlay is a non-hit-test layer
// under HUD windows. Base-candidate seam: RlvaEngine itself is
// shared-core material (U-67); base untouched this cycle.
// UNVERIFIED-ON-WINDOWS: no MSVC compile here; host g++ vectors.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <optional>
#include <queue>
#include <set>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace linkpoint::rlva {

inline constexpr std::string_view kSharedRootName = "#RLV";
inline constexpr std::string_view kRlvVersionString =
    "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2)";
inline constexpr std::string_view kRlvaVersionNewString =
    "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2.0)";
inline constexpr std::string_view kRlvaVersionNum = "2092800";
inline constexpr float kCameraMinDistance = 1.2f;
inline constexpr float kCameraMaxDistance = 64.0f;
inline constexpr float kBareFartouchMeters = 1.5f;
inline constexpr float kTouchEpsilonMeters = 1e-3f;

inline std::string toLower(std::string_view s) {
    std::string out(s);
    for (char& c : out) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return out;
}
inline std::string trim(std::string_view s) {
    std::size_t b = 0;
    std::size_t e = s.size();
    while (b < e && (s[b] == ' ' || s[b] == '\t' || s[b] == '\n' ||
                     s[b] == '\r')) ++b;
    while (e > b && (s[e - 1] == ' ' || s[e - 1] == '\t' ||
                     s[e - 1] == '\n' || s[e - 1] == '\r')) --e;
    return std::string(s.substr(b, e - b));
}
inline bool equalsIgnoreCase(std::string_view a, std::string_view b) {
    return toLower(a) == toLower(b);
}
inline bool containsIgnoreCase(std::string_view hay, std::string_view needle) {
    return toLower(hay).find(toLower(needle)) != std::string::npos;
}
inline std::vector<std::string> split(std::string_view s, char delim) {
    std::vector<std::string> out;
    std::size_t start = 0;
    for (;;) {
        const std::size_t pos = s.find(delim, start);
        if (pos == std::string_view::npos) {
            out.emplace_back(s.substr(start));
            break;
        }
        out.emplace_back(s.substr(start, pos - start));
        start = pos + 1;
    }
    return out;
}
inline std::optional<float> parseFloat(std::string_view s) {
    const std::string t = trim(s);
    if (t.empty()) return std::nullopt;
    char* end = nullptr;
    const float v = std::strtof(t.c_str(), &end);
    if (end == t.c_str() || *end != '\0') return std::nullopt;
    return v;
}
inline std::optional<int> parseInt(std::string_view s) {
    const std::string t = trim(s);
    if (t.empty()) return std::nullopt;
    char* end = nullptr;
    const long v = std::strtol(t.c_str(), &end, 10);
    if (end == t.c_str() || *end != '\0') return std::nullopt;
    return static_cast<int>(v);
}
inline float clampFloat(float v, float lo, float hi) {
    return std::min(std::max(v, lo), hi);
}

struct VisionSphereState {
    bool active = false;
    float distMinMeters = 0.0f;
    float distMaxMeters = 10.0f;
    float valueMin = 0.0f;
    float valueMax = 1.0f;
    float tintRed = 0.0f;
    float tintGreen = 0.0f;
    float tintBlue = 0.0f;
    int mode = 0;

    float computeOverlayAlpha(float cameraDistanceMeters) const {
        if (!active) return 0.0f;
        const float dMin = std::max(distMinMeters, 0.0f);
        const float dMax = std::max(distMaxMeters, dMin + 0.01f);
        const float t =
            clampFloat((cameraDistanceMeters - dMin) / (dMax - dMin),
                       0.0f, 1.0f);
        const float vMin = clampFloat(valueMin, 0.0f, 1.0f);
        const float vMax = clampFloat(valueMax, 0.0f, 1.0f);
        return clampFloat(vMin + (vMax - vMin) * t, 0.0f, 0.94f);
    }
};
inline VisionSphereState inactiveSphere() { return VisionSphereState{}; }

// Radial overlay geometry (WorldScreen): non-hit-test layer.
struct SphereOverlay {
    float centerAlpha = 0.0f;
    float edgeAlpha = 0.0f;
    float radiusPx = 0.0f;
    float tintRed = 0.0f;
    float tintGreen = 0.0f;
    float tintBlue = 0.0f;
};
inline SphereOverlay sphereOverlay(const VisionSphereState& s,
                                   float cameraDistanceMeters,
                                   float widthPx, float heightPx) {
    const float alpha = s.computeOverlayAlpha(cameraDistanceMeters);
    SphereOverlay o;
    o.centerAlpha = clampFloat(alpha * 0.45f, 0.0f, 0.85f);
    o.edgeAlpha = clampFloat(std::max(alpha, 0.25f), 0.0f, 0.94f);
    o.radiusPx = std::max(std::max(widthPx, heightPx) * 0.75f, 1.0f);
    o.tintRed = clampFloat(s.tintRed, 0.0f, 1.0f);
    o.tintGreen = clampFloat(s.tintGreen, 0.0f, 1.0f);
    o.tintBlue = clampFloat(s.tintBlue, 0.0f, 1.0f);
    return o;
}

enum class EffectKind {
    ReplyOnChannel,
    ForceSit,
    ForceUnsit,
    ForceTeleport,
    ForceYaw,
    QuerySharedFolder,
    FindSharedFolder,
    AttachSharedFolder,
    DetachSharedFolder,
};
struct Effect {
    EffectKind kind = EffectKind::ReplyOnChannel;
    int channel = 0;
    std::string message;
    std::string targetId;
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float yawRadians = 0.0f;
    std::string subPath;
    bool includeWornState = false;
    std::string criteria;
    bool recursive = false;
    bool replaceExisting = false;
};

struct Restriction {
    std::string objectId;
    std::string objectName;
    std::string behaviour;
    std::string option;
};

struct InventoryFolder {
    std::string id;
    std::string parentId;
    std::string name;
};
struct InventoryItem {
    std::string id;
    std::string name;
    int effectiveAssetType = 0;
    std::string linkTargetId;
};
struct Inventory {
    std::optional<std::string> rootId;
    std::vector<InventoryFolder> folders;
    std::map<std::string, std::vector<InventoryItem>> itemsByFolder;
};

class Engine {
  public:
    bool enabled = false;

    bool isRlvaCommand(std::string_view raw) const {
        return raw.size() >= 2 && raw[0] == '@';
    }

    std::vector<Effect> processCommand(const std::string& objectId,
                                       const std::string& objectName,
                                       const std::string& rawMessage) {
        std::vector<Effect> effects;
        if (!enabled || !isRlvaCommand(rawMessage)) return effects;
        if (!trim(objectName).empty()) objectNames_[objectId] = objectName;
        for (const std::string& rawToken :
             split(std::string_view(rawMessage).substr(1), ',')) {
            const std::string token = trim(rawToken);
            if (token.empty()) continue;
            const std::size_t eq = token.find('=');
            const std::string lhs =
                eq == std::string::npos ? token : trim(std::string_view(token).substr(0, eq));
            const std::string param =
                eq == std::string::npos ? std::string()
                                        : trim(std::string_view(token).substr(eq + 1));
            const std::size_t colon = lhs.find(':');
            const std::string behaviour = toLower(
                colon == std::string::npos ? std::string_view(lhs)
                                           : std::string_view(lhs).substr(0, colon));
            const std::string option =
                colon == std::string::npos
                    ? std::string()
                    : trim(std::string_view(lhs).substr(colon + 1));
            const bool force = equalsIgnoreCase(param, "force");

            if (behaviour == "clear") {
                if (option.empty()) {
                    byObject_.erase(objectId);
                    sphereParams_.erase(objectId);
                } else {
                    auto it = byObject_.find(objectId);
                    if (it != byObject_.end()) {
                        for (auto k = it->second.begin();
                             k != it->second.end();) {
                            if (containsIgnoreCase(*k, option)) {
                                k = it->second.erase(k);
                            } else {
                                ++k;
                            }
                        }
                        if (it->second.empty()) byObject_.erase(it);
                    }
                    if (containsIgnoreCase(option, "setsphere") ||
                        containsIgnoreCase(option, "sphere")) {
                        sphereParams_.erase(objectId);
                    }
                }
            } else if (behaviour == "version" ||
                       behaviour == "versionnew" ||
                       behaviour == "versionnum" ||
                       behaviour == "getstatus" ||
                       behaviour == "getstatusall") {
                const auto ch = parseInt(param);
                if (ch.has_value() && *ch > 0) {
                    Effect e;
                    e.kind = EffectKind::ReplyOnChannel;
                    e.channel = *ch;
                    if (behaviour == "version") {
                        e.message = std::string(kRlvVersionString);
                    } else if (behaviour == "versionnew") {
                        e.message = std::string(kRlvaVersionNewString);
                    } else if (behaviour == "versionnum") {
                        e.message = std::string(kRlvaVersionNum);
                    } else {
                        const std::string filter = toLower(option);
                        std::set<std::string> keys;
                        if (behaviour == "getstatus") {
                            const auto it = byObject_.find(objectId);
                            if (it != byObject_.end()) keys = it->second;
                        } else {
                            for (const auto& entry : byObject_) {
                                keys.insert(entry.second.begin(),
                                            entry.second.end());
                            }
                        }
                        std::string joined;
                        for (const std::string& k : keys) {
                            if (!filter.empty() &&
                                k.find(filter) == std::string::npos) {
                                continue;
                            }
                            if (!joined.empty()) joined += "/";
                            joined += k;
                        }
                        e.message = joined.empty() ? "/" : "/" + joined;
                    }
                    effects.push_back(e);
                }
            } else if (behaviour == "sit") {
                if (force && !option.empty()) {
                    Effect e;
                    e.kind = EffectKind::ForceSit;
                    e.targetId = option;
                    effects.push_back(e);
                } else {
                    applyRestriction(objectId, behaviour, option, param);
                }
            } else if (behaviour == "unsit") {
                if (force) {
                    Effect e;
                    e.kind = EffectKind::ForceUnsit;
                    effects.push_back(e);
                } else {
                    applyRestriction(objectId, behaviour, option, param);
                }
            } else if (behaviour == "tpto") {
                if (force && !option.empty()) {
                    std::vector<float> parts;
                    for (const std::string& p : split(option, '/')) {
                        if (const auto v = parseFloat(p)) parts.push_back(*v);
                    }
                    if (parts.size() >= 3) {
                        Effect e;
                        e.kind = EffectKind::ForceTeleport;
                        e.x = parts[0];
                        e.y = parts[1];
                        e.z = parts[2];
                        effects.push_back(e);
                    }
                }
            } else if (behaviour == "setrot") {
                if (force && !option.empty()) {
                    if (const auto v = parseFloat(option)) {
                        Effect e;
                        e.kind = EffectKind::ForceYaw;
                        e.yawRadians = *v;
                        effects.push_back(e);
                    }
                }
            } else if (behaviour == "getinv" || behaviour == "getinvworn") {
                const auto ch = parseInt(param);
                if (ch.has_value() && *ch > 0) {
                    Effect e;
                    e.kind = EffectKind::QuerySharedFolder;
                    e.channel = *ch;
                    e.subPath = option;
                    e.includeWornState = behaviour == "getinvworn";
                    effects.push_back(e);
                }
            } else if (behaviour == "findfolder") {
                const auto ch = parseInt(param);
                if (ch.has_value() && *ch > 0) {
                    Effect e;
                    e.kind = EffectKind::FindSharedFolder;
                    e.channel = *ch;
                    e.criteria = option;
                    effects.push_back(e);
                }
            } else if (behaviour == "attach" || behaviour == "attachover" ||
                       behaviour == "attachall" ||
                       behaviour == "attachallover") {
                if (force) {
                    Effect e;
                    e.kind = EffectKind::AttachSharedFolder;
                    e.subPath = option;
                    e.recursive = behaviour == "attachall" ||
                                  behaviour == "attachallover";
                    e.replaceExisting = behaviour == "attach" ||
                                        behaviour == "attachall";
                    effects.push_back(e);
                } else {
                    applyRestriction(objectId, "attach", option, param);
                }
            } else if (behaviour == "detach" || behaviour == "detachall") {
                if (force) {
                    Effect e;
                    e.kind = EffectKind::DetachSharedFolder;
                    e.subPath = option;
                    e.recursive = behaviour == "detachall";
                    effects.push_back(e);
                } else {
                    applyRestriction(objectId, "detach", option, param);
                }
            } else if (behaviour == "setsphere") {
                handleSetSphere(objectId, option, param);
            } else if (behaviour == "setsphere_distmin" ||
                       behaviour == "setsphere_distmax" ||
                       behaviour == "setsphere_valuemin" ||
                       behaviour == "setsphere_valuemax" ||
                       behaviour == "setsphere_tint" ||
                       behaviour == "setsphere_mode") {
                handleSetSphereParam(objectId, behaviour, option, param);
            } else {
                applyRestriction(objectId, behaviour, option, param);
            }
        }
        return effects;
    }

    void releaseObject(const std::string& objectId) {
        byObject_.erase(objectId);
        objectNames_.erase(objectId);
        sphereParams_.erase(objectId);
    }
    void clearAll() {
        byObject_.clear();
        objectNames_.clear();
        sphereParams_.clear();
    }

    static std::string normalizeOption(std::string_view option) {
        std::string t = trim(option);
        std::size_t b = 0;
        std::size_t e = t.size();
        while (b < e && t[b] == '/') ++b;
        while (e > b && t[e - 1] == '/') --e;
        return toLower(std::string_view(t).substr(b, e - b));
    }

    bool isRestricted(std::string_view behaviour,
                      std::string_view option = "") const {
        if (!enabled) return false;
        const std::string b = toLower(behaviour);
        const std::string norm = normalizeOption(option);
        const std::string exact = norm.empty() ? b : b + ":" + norm;
        for (const auto& entry : byObject_) {
            if (entry.second.count(b) > 0 ||
                entry.second.count(exact) > 0) {
                return true;
            }
        }
        return false;
    }
    bool hasException(std::string_view behaviour,
                      std::string_view option) const {
        if (!enabled) return false;
        const std::string norm = normalizeOption(option);
        if (norm.empty()) return false;
        const std::string exact = toLower(behaviour) + ":" + norm;
        for (const auto& entry : byObject_) {
            if (entry.second.count(exact) > 0) return true;
        }
        return false;
    }

    bool canSit() const { return !isRestricted("sit"); }
    bool canUnsit() const { return !isRestricted("unsit"); }
    bool canTeleportLandmark() const { return !isRestricted("tplm"); }
    bool canTeleportLocation() const { return !isRestricted("tploc"); }
    bool canAcceptTeleportLure(
        const std::optional<std::string>& senderId = std::nullopt) const {
        return !isRestricted("tplure") ||
               (senderId.has_value() && hasException("tplure", *senderId));
    }
    bool canSendChat(int channel = 0) const {
        return channel == 0 ? !isRestricted("sendchat") : true;
    }
    bool canReceiveChat() const { return !isRestricted("recvchat"); }
    bool canSendIm(
        const std::optional<std::string>& targetId = std::nullopt) const {
        return !isRestricted("sendim") ||
               (targetId.has_value() && hasException("sendim", *targetId));
    }
    bool canReceiveIm(
        const std::optional<std::string>& senderId = std::nullopt) const {
        return !isRestricted("recvim") ||
               (senderId.has_value() && hasException("recvim", *senderId));
    }
    bool canFly() const { return !isRestricted("fly"); }
    bool canOpenInventory() const { return !isRestricted("showinv"); }
    bool canOpenWorldMap() const { return !isRestricted("showworldmap"); }
    bool canShowMinimap() const { return !isRestricted("showminimap"); }
    bool canShowNames() const {
        return !isRestricted("shownames") && !isRestricted("shownametags");
    }
    bool canShowLocation() const { return !isRestricted("showloc"); }
    bool canSetEnvironment() const { return !isRestricted("setenv"); }
    bool canDetach(std::string_view attachPointName = "") const {
        return !isRestricted("detach") &&
               (attachPointName.empty() ||
                !isRestricted("detach", attachPointName));
    }
    bool canAddOutfit(std::string_view layerName = "") const {
        return !isRestricted("addoutfit") &&
               (layerName.empty() || !isRestricted("addoutfit", layerName));
    }
    bool canRemoveOutfit(std::string_view layerName = "") const {
        return !isRestricted("remoutfit") &&
               (layerName.empty() || !isRestricted("remoutfit", layerName));
    }
    bool canModifyOutfit() const {
        return canAddOutfit() && canRemoveOutfit();
    }

    bool canAttachSharedFolder(std::string_view folderPath) const {
        if (!enabled) return true;
        if (isRestricted("sharedwear")) return false;
        for (const std::string& prefix : folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("attach", prefix) ||
                isRestrictedExact("sharedwear", prefix)) {
                return false;
            }
        }
        return true;
    }
    bool canDetachSharedFolder(std::string_view folderPath) const {
        if (!enabled) return true;
        if (isRestricted("sharedunwear")) return false;
        for (const std::string& prefix : folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("detach", prefix) ||
                isRestrictedExact("sharedunwear", prefix)) {
                return false;
            }
        }
        return true;
    }
    bool isFolderLocked(std::string_view folderPath) const {
        return !canAttachSharedFolder(folderPath) ||
               !canDetachSharedFolder(folderPath);
    }

    std::optional<float> maxCameraDistanceMeters() const {
        return cameraLimit({"camdistmax:", "camzoommax:"}, true);
    }
    std::optional<float> minCameraDistanceMeters() const {
        return cameraLimit({"camdistmin:", "camzoommin:"}, false);
    }
    std::optional<float> maxTouchDistanceMeters() const {
        if (!enabled) return std::nullopt;
        std::optional<float> limit;
        for (const auto& entry : byObject_) {
            for (const std::string& k : entry.second) {
                if (k == "fartouch") {
                    limit = limit.has_value()
                                ? std::min(*limit, kBareFartouchMeters)
                                : kBareFartouchMeters;
                } else if (k.rfind("fartouch:", 0) == 0) {
                    const auto d = parseFloat(std::string_view(k).substr(9));
                    if (d.has_value() && *d >= 0.0f) {
                        limit = limit.has_value() ? std::min(*limit, *d) : *d;
                    }
                }
            }
        }
        return limit;
    }

    VisionSphereState visionSphereState() const {
        if (!enabled || !isRestricted("setsphere")) return inactiveSphere();
        std::vector<VisionSphereState> configs;
        for (const auto& entry : byObject_) {
            if (entry.second.count("setsphere") == 0) continue;
            const auto it = sphereParams_.find(entry.first);
            if (it != sphereParams_.end()) {
                configs.push_back(it->second);
            } else {
                VisionSphereState s;
                s.active = true;
                configs.push_back(s);
            }
        }
        if (configs.empty()) {
            VisionSphereState s;
            s.active = true;
            return s;
        }
        VisionSphereState out = configs.front();
        out.active = true;
        for (std::size_t i = 1; i < configs.size(); ++i) {
            const VisionSphereState& c = configs[i];
            out.distMinMeters = std::min(out.distMinMeters, c.distMinMeters);
            out.distMaxMeters = std::min(out.distMaxMeters, c.distMaxMeters);
            out.valueMin = std::max(out.valueMin, c.valueMin);
            out.valueMax = std::max(out.valueMax, c.valueMax);
            out.tintRed = c.tintRed;
            out.tintGreen = c.tintGreen;
            out.tintBlue = c.tintBlue;
            out.mode = c.mode;
        }
        out.distMaxMeters = std::max(out.distMaxMeters, out.distMinMeters);
        return out;
    }

    // ---- #RLV shared-folder tree ----
    std::optional<InventoryFolder> findSharedRootFolder(
        const Inventory& inv) const {
        if (!inv.rootId.has_value()) return std::nullopt;
        for (const InventoryFolder& f : inv.folders) {
            if (f.parentId == *inv.rootId &&
                equalsIgnoreCase(f.name, kSharedRootName)) {
                return f;
            }
        }
        return std::nullopt;
    }
    std::optional<InventoryFolder> resolveSharedFolder(
        const Inventory& inv, std::string_view subPath) const {
        const auto root = findSharedRootFolder(inv);
        if (!root.has_value()) return std::nullopt;
        std::vector<std::string> segments;
        for (const std::string& p : split(subPath, '/')) {
            const std::string t = trim(p);
            if (!t.empty()) segments.push_back(t);
        }
        if (segments.empty()) return root;
        InventoryFolder current = *root;
        for (const std::string& seg : segments) {
            if (!seg.empty() && seg[0] == '.') return std::nullopt;
            std::optional<InventoryFolder> next;
            for (const InventoryFolder& f : inv.folders) {
                if (f.parentId == current.id &&
                    (f.name.empty() || f.name[0] != '.') &&
                    equalsIgnoreCase(f.name, seg)) {
                    next = f;
                    break;
                }
            }
            if (!next.has_value()) return std::nullopt;
            current = *next;
        }
        return current;
    }
    std::vector<InventoryFolder> visibleSharedSubfolders(
        const Inventory& inv, const std::string& folderId) const {
        std::vector<InventoryFolder> out;
        for (const InventoryFolder& f : inv.folders) {
            if (f.parentId == folderId && !trim(f.name).empty() &&
                f.name[0] != '.') {
                out.push_back(f);
            }
        }
        std::sort(out.begin(), out.end(),
                  [](const InventoryFolder& a, const InventoryFolder& b) {
                      return a.name < b.name;
                  });
        return out;
    }
    std::string querySharedFolderReply(
        const Inventory& inv, std::string_view subPath,
        bool includeWornState,
        const std::set<std::string>& wornItemIds) const {
        const auto target = resolveSharedFolder(inv, subPath);
        if (!target.has_value()) return "";
        const std::vector<InventoryFolder> children =
            visibleSharedSubfolders(inv, target->id);
        std::string out;
        if (!includeWornState) {
            for (const InventoryFolder& c : children) {
                if (!out.empty()) out += ",";
                out += c.name;
            }
            return out;
        }
        out = "|" + computeFolderWornMask(inv, target->id, wornItemIds);
        for (const InventoryFolder& c : children) {
            out += "," + c.name + "|" +
                   computeFolderWornMask(inv, c.id, wornItemIds);
        }
        return out;
    }
    std::string computeFolderWornMask(
        const Inventory& inv, const std::string& folderId,
        const std::set<std::string>& wornItemIds) const {
        const int direct = wornStateDigit(
            wearableOrAttachableItems(inv, folderId), wornItemIds);
        const int descendant = wornStateDigit(
            collectDescendantWearableItems(inv, folderId), wornItemIds);
        std::string mask;
        mask.push_back(static_cast<char>('0' + direct));
        mask.push_back(static_cast<char>('0' + descendant));
        return mask;
    }
    std::string findSharedFolderPath(const Inventory& inv,
                                     std::string_view criteria) const {
        const auto root = findSharedRootFolder(inv);
        if (!root.has_value()) return "";
        std::vector<std::string> keywords;
        std::size_t start = 0;
        const std::string crit(criteria);
        for (;;) {
            const std::size_t pos = crit.find("&&", start);
            const std::string part = trim(std::string_view(crit).substr(
                start, pos == std::string::npos ? std::string::npos
                                                : pos - start));
            if (!part.empty()) keywords.push_back(toLower(part));
            if (pos == std::string::npos) break;
            start = pos + 2;
        }
        if (keywords.empty()) return "";
        std::queue<std::pair<InventoryFolder, std::string>> queue;
        for (const InventoryFolder& c :
             visibleSharedSubfolders(inv, root->id)) {
            queue.emplace(c, c.name);
        }
        std::set<std::string> visited;
        while (!queue.empty()) {
            const auto front = queue.front();
            queue.pop();
            if (!visited.insert(front.first.id).second) continue;
            const std::string lowerPath = toLower(front.second);
            bool all = true;
            for (const std::string& kw : keywords) {
                if (lowerPath.find(kw) == std::string::npos) all = false;
            }
            if (all) return front.second;
            for (const InventoryFolder& c :
                 visibleSharedSubfolders(inv, front.first.id)) {
                queue.emplace(c, front.second + "/" + c.name);
            }
        }
        return "";
    }
    std::vector<std::pair<std::string, InventoryItem>>
    collectSharedFolderItems(const Inventory& inv,
                             std::string_view subPath,
                             bool recursive) const {
        std::vector<std::pair<std::string, InventoryItem>> out;
        const auto target = resolveSharedFolder(inv, subPath);
        if (!target.has_value()) return out;
        std::queue<std::pair<InventoryFolder, std::string>> queue;
        queue.emplace(*target, normalizeOption(subPath));
        std::set<std::string> visited;
        while (!queue.empty()) {
            const auto front = queue.front();
            queue.pop();
            if (!visited.insert(front.first.id).second) continue;
            for (const InventoryItem& item :
                 wearableOrAttachableItems(inv, front.first.id)) {
                out.emplace_back(front.second, item);
            }
            if (recursive) {
                for (const InventoryFolder& c :
                     visibleSharedSubfolders(inv, front.first.id)) {
                    const std::string next =
                        front.second.empty()
                            ? toLower(c.name)
                            : front.second + "/" + toLower(c.name);
                    queue.emplace(c, next);
                }
            }
        }
        return out;
    }
    static std::string formatSharedFolderReply(
        const std::vector<std::string>& subFolderNames,
        bool includeWornState) {
        std::vector<std::string> clean;
        for (const std::string& n : subFolderNames) {
            const std::string t = trim(n);
            if (!t.empty() && t[0] != '.') clean.push_back(t);
        }
        std::sort(clean.begin(), clean.end());
        std::string out = includeWornState ? "|00" : "";
        for (const std::string& n : clean) {
            if (!out.empty()) out += ",";
            out += includeWornState ? n + "|00" : n;
        }
        return out;
    }

    std::vector<Restriction> activeRestrictions() const {
        std::vector<Restriction> out;
        if (!enabled) return out;
        for (const auto& entry : byObject_) {
            const auto nameIt = objectNames_.find(entry.first);
            const std::string name =
                nameIt != objectNames_.end()
                    ? nameIt->second
                    : entry.first.substr(0, 8);
            for (const std::string& k : entry.second) {
                Restriction r;
                r.objectId = entry.first;
                r.objectName = name;
                const std::size_t colon = k.find(':');
                r.behaviour = colon == std::string::npos
                                  ? k
                                  : k.substr(0, colon);
                r.option = colon == std::string::npos
                               ? ""
                               : k.substr(colon + 1);
                out.push_back(r);
            }
        }
        return out;
    }
    std::size_t activeCount() const {
        if (!enabled) return 0;
        std::size_t n = 0;
        for (const auto& entry : byObject_) n += entry.second.size();
        return n;
    }

  private:
    std::map<std::string, std::set<std::string>> byObject_;
    std::map<std::string, std::string> objectNames_;
    std::map<std::string, VisionSphereState> sphereParams_;

    void applyRestriction(const std::string& objectId,
                          const std::string& behaviour,
                          const std::string& option,
                          const std::string& param) {
        const std::string norm = normalizeOption(option);
        const std::string key = norm.empty() ? behaviour : behaviour + ":" + norm;
        const std::string p = toLower(param);
        if (p == "n" || p == "add") {
            byObject_[objectId].insert(key);
        } else if (p == "y" || p == "rem") {
            const auto it = byObject_.find(objectId);
            if (it != byObject_.end()) {
                it->second.erase(key);
                if (it->second.empty()) byObject_.erase(it);
            }
        }
    }
    void handleSetSphere(const std::string& objectId,
                         const std::string& option,
                         const std::string& param) {
        const std::string p = toLower(param);
        if (p == "n" || p == "add") {
            applyRestriction(objectId, "setsphere", "", "n");
            VisionSphereState updated;
            const auto it = sphereParams_.find(objectId);
            if (it != sphereParams_.end()) updated = it->second;
            updated.active = true;
            if (!option.empty()) {
                std::vector<float> parts;
                for (const std::string& piece : split(option, '/')) {
                    if (const auto v = parseFloat(piece)) {
                        parts.push_back(*v);
                    }
                }
                if (parts.size() >= 2) {
                    updated.distMinMeters = std::max(parts[0], 0.0f);
                    updated.distMaxMeters =
                        std::max(parts[1], updated.distMinMeters);
                } else if (parts.size() == 1) {
                    updated.distMaxMeters = std::max(parts[0], 0.1f);
                }
            }
            sphereParams_[objectId] = updated;
        } else if (p == "y" || p == "rem") {
            const auto it = byObject_.find(objectId);
            if (it != byObject_.end()) {
                for (auto k = it->second.begin(); k != it->second.end();) {
                    if (*k == "setsphere" || k->rfind("setsphere:", 0) == 0) {
                        k = it->second.erase(k);
                    } else {
                        ++k;
                    }
                }
                if (it->second.empty()) byObject_.erase(it);
            }
            sphereParams_.erase(objectId);
        }
    }
    void handleSetSphereParam(const std::string& objectId,
                              const std::string& behaviour,
                              const std::string& option,
                              const std::string& param) {
        const std::string p = toLower(param);
        if (p != "force" && p != "n" && p != "add") return;
        VisionSphereState cur;
        cur.active = true;
        const auto it = sphereParams_.find(objectId);
        if (it != sphereParams_.end()) cur = it->second;
        if (behaviour == "setsphere_distmin") {
            if (const auto v = parseFloat(option)) {
                cur.distMinMeters = std::max(*v, 0.0f);
            }
        } else if (behaviour == "setsphere_distmax") {
            if (const auto v = parseFloat(option)) {
                cur.distMaxMeters = std::max(*v, 0.0f);
            }
        } else if (behaviour == "setsphere_valuemin") {
            if (const auto v = parseFloat(option)) {
                cur.valueMin = clampFloat(*v, 0.0f, 1.0f);
            }
        } else if (behaviour == "setsphere_valuemax") {
            if (const auto v = parseFloat(option)) {
                cur.valueMax = clampFloat(*v, 0.0f, 1.0f);
            }
        } else if (behaviour == "setsphere_mode") {
            if (const auto v = parseInt(option)) {
                cur.mode = std::min(std::max(*v, 0), 2);
            }
        } else if (behaviour == "setsphere_tint") {
            std::vector<float> rgb;
            for (const std::string& piece : split(option, '/')) {
                if (const auto v = parseFloat(piece)) rgb.push_back(*v);
            }
            if (rgb.size() >= 3) {
                cur.tintRed = clampFloat(rgb[0], 0.0f, 1.0f);
                cur.tintGreen = clampFloat(rgb[1], 0.0f, 1.0f);
                cur.tintBlue = clampFloat(rgb[2], 0.0f, 1.0f);
            }
        }
        sphereParams_[objectId] = cur;
    }
    bool isRestrictedExact(std::string_view behaviour,
                           std::string_view option) const {
        const std::string norm = normalizeOption(option);
        if (norm.empty()) return false;
        const std::string exact = toLower(behaviour) + ":" + norm;
        for (const auto& entry : byObject_) {
            if (entry.second.count(exact) > 0) return true;
        }
        return false;
    }
    static std::vector<std::string> folderPathPrefixes(
        std::string_view folderPath) {
        std::vector<std::string> out;
        std::string acc;
        for (const std::string& seg :
             split(normalizeOption(folderPath), '/')) {
            if (seg.empty()) continue;
            acc = acc.empty() ? seg : acc + "/" + seg;
            out.push_back(acc);
        }
        return out;
    }
    std::optional<float> cameraLimit(
        const std::vector<std::string>& prefixes, bool takeMin) const {
        if (!enabled) return std::nullopt;
        std::optional<float> limit;
        for (const auto& entry : byObject_) {
            for (const std::string& k : entry.second) {
                for (const std::string& prefix : prefixes) {
                    if (k.rfind(prefix, 0) != 0) continue;
                    const auto d =
                        parseFloat(std::string_view(k).substr(prefix.size()));
                    if (d.has_value() && *d >= 0.0f) {
                        limit = limit.has_value()
                                    ? (takeMin ? std::min(*limit, *d)
                                               : std::max(*limit, *d))
                                    : *d;
                    }
                }
            }
        }
        return limit;
    }
    static std::vector<InventoryItem> wearableOrAttachableItems(
        const Inventory& inv, const std::string& folderId) {
        std::vector<InventoryItem> out;
        const auto it = inv.itemsByFolder.find(folderId);
        if (it == inv.itemsByFolder.end()) return out;
        for (const InventoryItem& item : it->second) {
            const int t = item.effectiveAssetType;
            if (t == 5 || t == 13 || t == 6 || t == 49) out.push_back(item);
        }
        return out;
    }
    std::vector<InventoryItem> collectDescendantWearableItems(
        const Inventory& inv, const std::string& folderId) const {
        std::vector<InventoryItem> out;
        std::queue<InventoryFolder> queue;
        for (const InventoryFolder& c :
             visibleSharedSubfolders(inv, folderId)) {
            queue.push(c);
        }
        std::set<std::string> visited;
        while (!queue.empty()) {
            const InventoryFolder folder = queue.front();
            queue.pop();
            if (!visited.insert(folder.id).second) continue;
            const std::vector<InventoryItem> items =
                wearableOrAttachableItems(inv, folder.id);
            out.insert(out.end(), items.begin(), items.end());
            for (const InventoryFolder& c :
                 visibleSharedSubfolders(inv, folder.id)) {
                queue.push(c);
            }
        }
        return out;
    }
    static int wornStateDigit(
        const std::vector<InventoryItem>& items,
        const std::set<std::string>& wornItemIds) {
        if (items.empty()) return 0;
        std::size_t worn = 0;
        for (const InventoryItem& item : items) {
            if (wornItemIds.count(item.id) > 0 ||
                wornItemIds.count(item.linkTargetId) > 0) {
                ++worn;
            }
        }
        if (worn == 0) return 1;
        return worn == items.size() ? 3 : 2;
    }
};

// CameraRig distance clamp contract.
enum class CameraMode { Orbit, Mouselook, Focus };
struct CameraDistanceClamp {
    float distance = 7.5f;
    CameraMode mode = CameraMode::Orbit;
    std::optional<float> minDistanceLimit;
    std::optional<float> maxDistanceLimit;

    float effectiveMaxDistance() const {
        return maxDistanceLimit.has_value()
                   ? clampFloat(*maxDistanceLimit, 0.0f, kCameraMaxDistance)
                   : kCameraMaxDistance;
    }
    float effectiveMinDistance() const {
        const float hi = effectiveMaxDistance();
        const float lo = minDistanceLimit.has_value()
                             ? clampFloat(*minDistanceLimit, 0.0f,
                                          kCameraMaxDistance)
                             : kCameraMinDistance;
        return std::min(lo, hi);
    }
    void clampDistance() {
        distance = clampFloat(distance, effectiveMinDistance(),
                              effectiveMaxDistance());
    }
    void applyDistanceLimits(std::optional<float> minMeters,
                             std::optional<float> maxMeters) {
        minDistanceLimit = minMeters;
        maxDistanceLimit = maxMeters;
        clampDistance();
    }
    // Returns true when the mode changed (mouselook transitions).
    bool zoom(float deltaMeters) {
        const float lo = effectiveMinDistance();
        const float hi = effectiveMaxDistance();
        if (mode == CameraMode::Mouselook) {
            if (deltaMeters > 0.2f && hi > 0.05f) {
                mode = CameraMode::Orbit;
                distance = clampFloat(2.5f, lo, hi);
                return true;
            }
            return false;
        }
        distance = clampFloat(distance + deltaMeters, lo, hi);
        const bool allowMouselook =
            !minDistanceLimit.has_value() ||
            *minDistanceLimit <= kCameraMinDistance;
        if (allowMouselook && distance <= kCameraMinDistance + 0.05f &&
            deltaMeters < 0.0f && mode == CameraMode::Orbit) {
            mode = CameraMode::Mouselook;
            return true;
        }
        return false;
    }
};

// Session/UI gate helpers (desktop translation).
inline bool isHudPoint(int point) { return point >= 31 && point <= 38; }
inline bool touchBlockedByFartouch(std::optional<float> maxTouchMeters,
                                   float distanceMeters,
                                   bool hudOrSelfAttached,
                                   bool positionsKnown) {
    if (!maxTouchMeters.has_value() || hudOrSelfAttached ||
        !positionsKnown) {
        return false;
    }
    return distanceMeters > *maxTouchMeters + kTouchEpsilonMeters;
}
inline std::string formatMetersNotice(const char* prefix, float meters) {
    char buf[160];
    std::snprintf(buf, sizeof(buf), "%s%.1f m)", prefix,
                  static_cast<double>(meters));
    return std::string(buf);
}
inline std::string tooFarToTouchNotice(float limitMeters) {
    return formatMetersNotice("Too far to touch (RLVa limit: ",
                              limitMeters);
}
inline std::string objectTooFarNotice(float limitMeters) {
    return formatMetersNotice("Object is too far to touch (RLVa limit: ",
                              limitMeters);
}
inline constexpr std::string_view kEnvRestrictedNotice =
    "Environment changes are restricted by RLVa";
inline constexpr std::string_view kLureRestrictedNotice =
    "Teleport lures are restricted by RLVa";
inline constexpr std::string_view kTeleportHomeRestrictedNotice =
    "Teleporting home is restricted by RLVa";
inline constexpr std::string_view kInventoryLockedTitle =
    "Inventory Locked by RLVa";
inline constexpr std::string_view kInventoryLockedMessage =
    "An active attachment restriction (@showinv=n) is currently "
    "blocking Inventory access.";
inline constexpr std::string_view kWorldMapLockedTitle =
    "World Map Locked by RLVa";
inline constexpr std::string_view kWorldMapLockedMessage =
    "An active attachment restriction (@showworldmap=n) is currently "
    "blocking World Map access.";
inline std::string displayResidentName(bool hideNames,
                                       const std::string& name) {
    if (hideNames) return "A resident";
    return trim(name).empty() ? std::string("\xE2\x80\x94") : name;
}
inline std::string locationTitle(bool hideLocation,
                                 const std::string& regionName) {
    return hideLocation ? "Location hidden (RLVa)" : regionName;
}
inline int attachmentPointForSharedAttach(bool replaceExisting) {
    return replaceExisting ? 0 : 0x80;
}
inline std::vector<std::string> auditFlags(const Engine& e) {
    std::vector<std::string> flags;
    if (!e.canFly()) flags.emplace_back("Fly locked");
    if (!e.canOpenInventory()) flags.emplace_back("Inventory locked");
    if (!e.canOpenWorldMap()) flags.emplace_back("World Map locked");
    if (!e.canShowMinimap()) flags.emplace_back("Mini-Map hidden");
    if (!e.canShowNames()) flags.emplace_back("Names hidden");
    if (!e.canShowLocation()) flags.emplace_back("Location hidden");
    if (!e.canAcceptTeleportLure()) flags.emplace_back("TP lures blocked");
    if (!e.canSetEnvironment()) flags.emplace_back("Env locked");
    char buf[64];
    if (const auto d = e.maxTouchDistanceMeters()) {
        std::snprintf(buf, sizeof(buf), "Touch \xE2\x89\xA4 %.1fm",
                      static_cast<double>(*d));
        flags.emplace_back(buf);
    }
    if (const auto d = e.minCameraDistanceMeters()) {
        std::snprintf(buf, sizeof(buf), "Cam \xE2\x89\xA5 %.1fm",
                      static_cast<double>(*d));
        flags.emplace_back(buf);
    }
    if (const auto d = e.maxCameraDistanceMeters()) {
        std::snprintf(buf, sizeof(buf), "Cam \xE2\x89\xA4 %.1fm",
                      static_cast<double>(*d));
        flags.emplace_back(buf);
    }
    if (e.visionSphereState().active) flags.emplace_back("Vision sphere");
    return flags;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult rlvaSelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    const auto near = [](float a, float b) {
        return std::fabs(a - b) < 1e-3f;
    };

    // Disabled engine: strict no-op, everything allowed.
    Engine off;
    check(off.processCommand("o1", "Obj", "@showinv=n").empty());
    check(off.canOpenInventory() && off.canSetEnvironment());
    check(!off.maxCameraDistanceMeters().has_value());
    check(!off.visionSphereState().active);
    check(off.activeCount() == 0);

    Engine e;
    e.enabled = true;
    check(e.isRlvaCommand("@sit=n"));
    check(!e.isRlvaCommand("@"));
    check(!e.isRlvaCommand("sit=n"));

    // Shared-folder command effects + case-insensitive force.
    std::vector<Effect> fx = e.processCommand(
        "o1", "Collar",
        "@findfolder:outfits&&formal=77,attach:Outfits/Formal=FORCE,"
        "attachover:Outfits/Casual=force,detach:Outfits/Formal=force,"
        "attachall:A=force,attachallover:B=force,detachall:C=force,"
        "getinvworn:Outfits=88,getinv=89");
    check(fx.size() == 9);
    check(fx[0].kind == EffectKind::FindSharedFolder && fx[0].channel == 77 &&
          fx[0].criteria == "outfits&&formal");
    check(fx[1].kind == EffectKind::AttachSharedFolder &&
          fx[1].subPath == "Outfits/Formal" && !fx[1].recursive &&
          fx[1].replaceExisting);
    check(!fx[2].replaceExisting && !fx[2].recursive);
    check(fx[3].kind == EffectKind::DetachSharedFolder && !fx[3].recursive);
    check(fx[4].recursive && fx[4].replaceExisting);
    check(fx[5].recursive && !fx[5].replaceExisting);
    check(fx[6].kind == EffectKind::DetachSharedFolder && fx[6].recursive);
    check(fx[7].kind == EffectKind::QuerySharedFolder &&
          fx[7].includeWornState && fx[7].channel == 88);
    check(!fx[8].includeWornState && fx[8].subPath.empty());
    check(e.processCommand("o1", "", "@findfolder:x=0").empty());
    check(e.processCommand("o1", "", "@findfolder:x=-3").empty());

    // Non-force attach/detach become folder restrictions (normalized).
    e.processCommand("o1", "", "@attach:/Outfits/Formal/=n");
    check(!e.canAttachSharedFolder("outfits/formal"));
    check(!e.canAttachSharedFolder("Outfits/Formal/Sub"));
    check(e.canAttachSharedFolder("outfits/casual"));
    check(e.isFolderLocked("outfits/formal"));
    check(e.canDetachSharedFolder("outfits/formal"));
    e.processCommand("o1", "", "@detach:outfits=n");
    check(!e.canDetachSharedFolder("outfits/casual"));
    e.processCommand("o1", "", "@attach:outfits/formal=y,detach:outfits=y");
    check(e.canAttachSharedFolder("outfits/formal"));
    check(e.canDetachSharedFolder("outfits/casual"));
    e.processCommand("o2", "", "@sharedwear=n");
    check(!e.canAttachSharedFolder("anything"));
    e.processCommand("o2", "", "@sharedwear=y,sharedunwear:locked=n");
    check(e.canAttachSharedFolder("anything"));
    check(!e.canDetachSharedFolder("locked/sub"));
    check(e.canDetachSharedFolder("other"));

    // Gates + explicit-exception semantics.
    e.processCommand("o1", "", "@showinv=n,showworldmap=n,shownames=n,"
                               "showloc=n,setenv=n,tplure=n");
    check(!e.canOpenInventory() && !e.canOpenWorldMap());
    check(!e.canShowNames() && !e.canShowLocation());
    check(!e.canSetEnvironment());
    check(!e.canAcceptTeleportLure());
    check(!e.canAcceptTeleportLure(std::string("sender-1")));
    e.processCommand("o1", "", "@tplure:sender-1=add");
    check(e.canAcceptTeleportLure(std::string("sender-1")));
    check(!e.canAcceptTeleportLure(std::string("sender-2")));
    check(e.hasException("tplure", "SENDER-1"));
    check(!e.hasException("tplure", ""));
    e.processCommand("o1", "", "@sendim=n,sendim:friend=add,sendchat=n");
    check(e.canSendIm(std::string("friend")));
    check(!e.canSendIm(std::string("stranger")));
    check(!e.canSendChat(0) && e.canSendChat(5));
    check(displayResidentName(true, "Alice") == "A resident");
    check(displayResidentName(false, "Alice") == "Alice");
    check(locationTitle(true, "Region") == "Location hidden (RLVa)");
    check(locationTitle(false, "Region") == "Region");

    // Camera / touch limits.
    e.processCommand("o1", "", "@camdistmin:2=n,camzoommin:1=n,"
                               "camdistmax:5=n,camzoommax:9=n,fartouch=n");
    check(near(*e.minCameraDistanceMeters(), 2.0f));
    check(near(*e.maxCameraDistanceMeters(), 5.0f));
    check(near(*e.maxTouchDistanceMeters(), 1.5f));
    e.processCommand("o3", "", "@camdistmax:0=n,fartouch:3=n");
    check(near(*e.maxCameraDistanceMeters(), 0.0f));
    check(near(*e.maxTouchDistanceMeters(), 1.5f));
    e.releaseObject("o3");
    check(near(*e.maxCameraDistanceMeters(), 5.0f));

    CameraDistanceClamp cam;
    cam.distance = 8.0f;
    cam.applyDistanceLimits(2.0f, 5.0f);
    check(near(cam.distance, 5.0f));
    cam.distance = 1.0f;
    cam.clampDistance();
    check(near(cam.distance, 2.0f));
    cam.zoom(-10.0f);
    check(near(cam.distance, 2.0f) && cam.mode == CameraMode::Orbit);
    cam.applyDistanceLimits(std::nullopt, std::nullopt);
    check(near(cam.effectiveMinDistance(), 1.2f));
    check(near(cam.effectiveMaxDistance(), 64.0f));
    cam.distance = 1.25f;
    check(cam.zoom(-0.1f) && cam.mode == CameraMode::Mouselook);
    check(cam.zoom(0.3f) && cam.mode == CameraMode::Orbit &&
          near(cam.distance, 2.5f));
    cam.mode = CameraMode::Mouselook;
    cam.applyDistanceLimits(std::nullopt, 0.0f);
    check(!cam.zoom(1.0f) && cam.mode == CameraMode::Mouselook);
    CameraDistanceClamp inverted;
    inverted.applyDistanceLimits(10.0f, 4.0f);
    check(near(inverted.effectiveMinDistance(), 4.0f));
    check(near(inverted.distance, 4.0f));

    // Vision sphere.
    Engine s;
    s.enabled = true;
    s.processCommand("o1", "", "@setsphere_distmin:1=force,"
                               "setsphere_distmax:5=force,"
                               "setsphere_valuemin:0.1=force,"
                               "setsphere_valuemax:0.8=force,"
                               "setsphere_tint:0.2/0.3/0.4=force,"
                               "setsphere_mode:9=force");
    check(!s.visionSphereState().active);  // params alone do not activate
    s.processCommand("o1", "", "@setsphere=n");
    VisionSphereState sphere = s.visionSphereState();
    check(sphere.active && sphere.mode == 2);
    check(near(sphere.tintRed, 0.2f) && near(sphere.tintBlue, 0.4f));
    check(near(sphere.computeOverlayAlpha(1.0f), 0.1f));
    check(near(sphere.computeOverlayAlpha(3.0f), 0.45f));
    check(near(sphere.computeOverlayAlpha(5.0f), 0.8f));
    check(near(sphere.computeOverlayAlpha(99.0f), 0.8f));
    const SphereOverlay ov = sphereOverlay(sphere, 5.0f, 800.0f, 600.0f);
    check(near(ov.centerAlpha, 0.36f) && near(ov.edgeAlpha, 0.8f));
    check(near(ov.radiusPx, 600.0f));
    s.processCommand("o1", "", "@setsphere=y");
    check(!s.visionSphereState().active);
    check(near(s.visionSphereState().computeOverlayAlpha(5.0f), 0.0f));
    s.processCommand("o1", "", "@setsphere:2/6=n");
    sphere = s.visionSphereState();
    check(near(sphere.distMinMeters, 2.0f) &&
          near(sphere.distMaxMeters, 6.0f));
    s.processCommand("o2", "", "@setsphere:1/4=n,setsphere_valuemin:0.5=n,"
                               "setsphere_tint:1/0/0=n");
    sphere = s.visionSphereState();
    check(near(sphere.distMinMeters, 1.0f));
    check(near(sphere.distMaxMeters, 4.0f));
    check(near(sphere.valueMin, 0.5f));
    s.processCommand("o1", "", "@clear:setsphere");
    s.processCommand("o2", "", "@clear");
    check(!s.visionSphereState().active);
    VisionSphereState capped;
    capped.active = true;
    capped.valueMax = 5.0f;
    check(near(capped.computeOverlayAlpha(99.0f), 0.94f));
    check(near(inactiveSphere().computeOverlayAlpha(3.0f), 0.0f));

    // #RLV tree, worn masks, find, collect.
    Inventory inv;
    inv.rootId = "root";
    inv.folders = {
        {"rlv", "root", "#RLV"},       {"outfits", "rlv", "Outfits"},
        {"formal", "outfits", "Formal"}, {"casual", "outfits", "Casual"},
        {"empty", "rlv", "Empty"},     {"secret", "rlv", ".secret"},
        {"hidden", "secret", "Hidden"},
    };
    inv.itemsByFolder["formal"] = {
        {"i1", "Gown", 5, "i1"}, {"i2", "Hat", 6, "i2"},
        {"i3", "Note", 7, "i3"},
    };
    inv.itemsByFolder["casual"] = {{"link1", "Jeans link", 5, "jeans"}};
    inv.itemsByFolder["outfits"] = {{"i4", "Belt", 49, "i4"}};
    Engine t;
    t.enabled = true;
    check(t.findSharedRootFolder(inv)->id == "rlv");
    check(t.resolveSharedFolder(inv, "outfits/formal")->name == "Formal");
    check(t.resolveSharedFolder(inv, "")->id == "rlv");
    check(!t.resolveSharedFolder(inv, ".secret").has_value());
    check(!t.resolveSharedFolder(inv, ".secret/hidden").has_value());
    check(!t.resolveSharedFolder(inv, "nope").has_value());
    check(t.querySharedFolderReply(inv, "", false, {}) == "Empty,Outfits");
    check(t.querySharedFolderReply(inv, "Outfits", false, {}) ==
          "Casual,Formal");
    check(t.querySharedFolderReply(inv, "missing", false, {}) == "");
    // Formal: direct 1 of 2 worn -> 2, no descendants -> 0.
    check(t.computeFolderWornMask(inv, "formal", {"i1"}) == "20");
    check(t.computeFolderWornMask(inv, "formal", {"i1", "i2"}) == "30");
    check(t.computeFolderWornMask(inv, "formal", {}) == "10");
    check(t.computeFolderWornMask(inv, "empty", {}) == "00");
    // Outfits: direct belt unworn -> 1; descendants some worn -> 2.
    check(t.querySharedFolderReply(inv, "Outfits", true, {"i1"}) ==
          "|12,Casual|10,Formal|20");
    // Link target counts as worn.
    check(t.computeFolderWornMask(inv, "casual", {"jeans"}) == "30");
    check(t.findSharedFolderPath(inv, "outfits&&form") == "Outfits/Formal");
    check(t.findSharedFolderPath(inv, "secret") == "");
    check(t.findSharedFolderPath(inv, "") == "");
    check(t.findSharedFolderPath(inv, "zzz") == "");
    const auto flat = t.collectSharedFolderItems(inv, "Outfits", false);
    check(flat.size() == 1 && flat[0].first == "outfits" &&
          flat[0].second.id == "i4");
    const auto deep = t.collectSharedFolderItems(inv, "Outfits", true);
    check(deep.size() == 4);
    check(deep[1].first == "outfits/casual");
    check(Engine::formatSharedFolderReply({"B", ".dot", "A"}, false) ==
          "A,B");
    check(Engine::formatSharedFolderReply({"B", "A"}, true) ==
          "|00,A|00,B|00");

    // Touch / HUD / notices / audit.
    check(isHudPoint(31) && isHudPoint(38) && !isHudPoint(30) &&
          !isHudPoint(39));
    check(touchBlockedByFartouch(1.5f, 2.0f, false, true));
    check(!touchBlockedByFartouch(1.5f, 1.5f, false, true));
    check(!touchBlockedByFartouch(1.5f, 9.0f, true, true));
    check(!touchBlockedByFartouch(1.5f, 9.0f, false, false));
    check(!touchBlockedByFartouch(std::nullopt, 9.0f, false, true));
    check(tooFarToTouchNotice(1.5f) ==
          "Too far to touch (RLVa limit: 1.5 m)");
    check(attachmentPointForSharedAttach(true) == 0);
    check(attachmentPointForSharedAttach(false) == 0x80);
    const std::vector<std::string> flags = auditFlags(e);
    check(std::find(flags.begin(), flags.end(), "Inventory locked") !=
          flags.end());
    check(std::find(flags.begin(), flags.end(), "Env locked") !=
          flags.end());
    check(e.activeCount() > 0);
    check(!e.activeRestrictions().empty());
    e.clearAll();
    check(e.canOpenInventory() && e.activeCount() == 0);
    check(!e.maxTouchDistanceMeters().has_value());

    // Version / status replies.
    Engine v;
    v.enabled = true;
    fx = v.processCommand("o1", "Obj", "@version=2222,versionnum=2223,"
                                       "showinv=n,getstatus=2224");
    check(fx.size() == 3);
    check(fx[0].message == std::string(kRlvVersionString));
    check(fx[1].message == "2092800");
    check(fx[2].message == "/showinv");
    fx = v.processCommand("o9", "", "@getstatusall=1");
    check(fx.size() == 1 && fx[0].message == "/showinv");

    return r;
}

}  // namespace linkpoint::rlva
