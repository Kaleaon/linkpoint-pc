// WearableResolutionPolicy.h — Windows mirror of the Android wearable
// type/slot resolution contract (Android d9639795, parent 5959400e;
// ViewerSession.kt +174/-46, Models.kt helpers it builds on),
// mirror cycle 420; reconciled to Android d5c1e82b (PR #78, shipped
// v2.0.0.129; ViewerSession.kt +19/-7) in mirror cycle 421:
// session resolver AT_LINK branch, isBodyPartItem resolved-type
// clause, takeOffOrDetachItem mandatory-body-part pre-refusal +
// no double take-off, unresolved-link assetId NULL_UUID, COF scan
// from the captured inventory snapshot. Texture-upload executor
// changes in d9639795 are NOT this cycle.
//
// Pure C++ header/logic only: no WinRT, no UI, no inventory service,
// no network. The WinUI shell has no live outfit/appearance surface
// yet, so this pins the shared contract for the desktop outfit UI
// (mouse/keyboard, multi-window) to bind when that surface lands:
//   1. WearableType codes 0..16, labels, body-part / BoM flags.
//   2. Link unwrapping (AT_LINK=24, cycle-safe), effective asset
//      type with invType fallback for unloaded link targets.
//   3. Slot resolution order: live worn wearables first, then
//      InventoryState.resolveWearableType, then assetType/flags
//      fallback (13->body-part-or-SHAPE, 5->clothing-or-SHIRT,
//      unresolved AT_LINK+invType18->raw flags code, else none).
//   4. isWearableItem / isBodyPartItem (mandatory SHAPE/SKIN/HAIR/
//      EYES never removed without replacement).
//   5. Downstream decisions d9639795 changed to use the above:
//      COF link invType/already-linked, take-off unwrapping order,
//      takeOffOrDetach routing, wear-folder classification and
//      replace-mode COF stale rules, attachment point 0x80 for
//      outfit attachments, attach routing, save-outfit dedupe.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run. No live wiring is claimed.
#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::wearable_resolution {

// Asset types named by the contract (Models.kt InventoryItem doc).
inline constexpr std::int32_t kAssetClothing = 5;
inline constexpr std::int32_t kAssetObject = 6;
inline constexpr std::int32_t kAssetBodyPart = 13;
inline constexpr std::int32_t kAssetLink = 24;       // AT_LINK
inline constexpr std::int32_t kAssetLinkFolder = 25; // AT_LINK_FOLDER
inline constexpr std::int32_t kAssetMesh = 49;
inline constexpr std::int32_t kInvTypeWearableLink = 18;
inline constexpr std::int32_t kFtCurrentOutfit = 46;
inline constexpr std::int32_t kFtMyOutfits = 48;
// wearOutfitFolder attaches object/mesh items at 0x80 (was 0).
inline constexpr std::int32_t kOutfitAttachmentPoint = 0x80;

enum class WearableType : std::int32_t {
    Shape = 0,
    Skin = 1,
    Hair = 2,
    Eyes = 3,
    Shirt = 4,
    Pants = 5,
    Shoes = 6,
    Socks = 7,
    Jacket = 8,
    Gloves = 9,
    Undershirt = 10,
    Underpants = 11,
    Skirt = 12,
    Alpha = 13,
    Tattoo = 14,
    Physics = 15,
    Universal = 16,
};

inline std::optional<WearableType> wearableTypeFromCode(std::int32_t code) {
    if (code < 0 || code > 16) return std::nullopt;
    return static_cast<WearableType>(code);
}
inline std::int32_t wearableCode(WearableType t) {
    return static_cast<std::int32_t>(t);
}
inline const char* wearableLabel(WearableType t) {
    switch (t) {
    case WearableType::Shape:
        return "Shape";
    case WearableType::Skin:
        return "Skin";
    case WearableType::Hair:
        return "Hair";
    case WearableType::Eyes:
        return "Eyes";
    case WearableType::Shirt:
        return "Shirt";
    case WearableType::Pants:
        return "Pants";
    case WearableType::Shoes:
        return "Shoes";
    case WearableType::Socks:
        return "Socks";
    case WearableType::Jacket:
        return "Jacket";
    case WearableType::Gloves:
        return "Gloves";
    case WearableType::Undershirt:
        return "Undershirt";
    case WearableType::Underpants:
        return "Underpants";
    case WearableType::Skirt:
        return "Skirt";
    case WearableType::Alpha:
        return "Alpha Mask";
    case WearableType::Tattoo:
        return "Tattoo";
    case WearableType::Physics:
        return "Physics";
    case WearableType::Universal:
        return "Universal BoM";
    }
    return "";
}
inline bool isBodyPart(WearableType t) {
    return wearableCode(t) <= 3;
}
inline bool isBomLayer(WearableType t) {
    return t == WearableType::Alpha || t == WearableType::Tattoo ||
           t == WearableType::Universal;
}
// RLVa layer name: slot.name.lowercase() in Kotlin.
inline std::string wearableLayerName(WearableType t) {
    switch (t) {
    case WearableType::Shape:
        return "shape";
    case WearableType::Skin:
        return "skin";
    case WearableType::Hair:
        return "hair";
    case WearableType::Eyes:
        return "eyes";
    case WearableType::Shirt:
        return "shirt";
    case WearableType::Pants:
        return "pants";
    case WearableType::Shoes:
        return "shoes";
    case WearableType::Socks:
        return "socks";
    case WearableType::Jacket:
        return "jacket";
    case WearableType::Gloves:
        return "gloves";
    case WearableType::Undershirt:
        return "undershirt";
    case WearableType::Underpants:
        return "underpants";
    case WearableType::Skirt:
        return "skirt";
    case WearableType::Alpha:
        return "alpha";
    case WearableType::Tattoo:
        return "tattoo";
    case WearableType::Physics:
        return "physics";
    case WearableType::Universal:
        return "universal";
    }
    return "";
}

struct InventoryItem {
    std::string id;
    std::string parentId;
    std::string name;
    std::int32_t assetType = 0;
    std::int32_t invType = 0;
    std::string description;
    std::optional<std::string> assetId; // link target id for AT_LINK
    std::int32_t flags = 0;
    bool isLink() const {
        return assetType == kAssetLink || assetType == kAssetLinkFolder;
    }
    // InventoryItem.wearableType: raw flags code, no body/clothing guard.
    std::optional<WearableType> wearableType() const {
        if (assetType == kAssetClothing || assetType == kAssetBodyPart)
            return wearableTypeFromCode(flags & 0xFF);
        return std::nullopt;
    }
};

struct WornWearable {
    WearableType wearableType = WearableType::Shape;
    std::string itemId;
    std::string assetId; // NULL_UUID == "" here by caller convention
    std::string name;
    bool isMandatoryBodyPart() const { return isBodyPart(wearableType); }
};

// Loaded inventory items (all fetched folders flattened). Kotlin
// iterates a folder map; first match wins, as here.
struct Inventory {
    std::vector<InventoryItem> items;
    const InventoryItem* findItem(const std::string& itemId) const {
        for (const auto& it : items)
            if (it.id == itemId) return &it;
        return nullptr;
    }
};

namespace detail {
inline bool contains(const std::vector<std::string>& v, const std::string& s) {
    for (const auto& x : v)
        if (x == s) return true;
    return false;
}
} // namespace detail

// InventoryState.resolveItem: follow AT_LINK while target is loaded;
// cycle-safe via visited ids; stops at missing assetId/target.
inline InventoryItem resolveItem(const Inventory& inv, InventoryItem item) {
    std::vector<std::string> visited;
    while (item.assetType == kAssetLink &&
           !detail::contains(visited, item.id)) {
        visited.push_back(item.id);
        if (!item.assetId) break;
        const InventoryItem* next = inv.findItem(*item.assetId);
        if (!next) break;
        item = *next;
    }
    return item;
}

// InventoryState.linkTargetId: like resolveItem, but an unloaded
// target still yields that target's id; direct items yield own id.
inline std::string linkTargetId(const Inventory& inv, InventoryItem item) {
    std::vector<std::string> visited;
    while (item.assetType == kAssetLink &&
           !detail::contains(visited, item.id)) {
        visited.push_back(item.id);
        if (!item.assetId) break;
        const InventoryItem* next = inv.findItem(*item.assetId);
        if (!next) return *item.assetId;
        item = *next;
    }
    return item.id;
}

// InventoryState.effectiveAssetType: resolved type, else invType
// fallback for an unresolved link. Note invType 18: body part (13)
// only when flags code is a body part AND non-zero — code 0 (SHAPE)
// deliberately falls to clothing (5), guarding uninitialized flags.
inline std::int32_t effectiveAssetType(const Inventory& inv,
                                       const InventoryItem& item) {
    const InventoryItem resolved = resolveItem(inv, item);
    if (resolved.assetType != kAssetLink) return resolved.assetType;
    switch (resolved.invType) {
    case 0:
    case 15:
        return 0;
    case 1:
        return 1;
    case 2:
        return 2;
    case 3:
        return 3;
    case 6:
    case 17:
        return 6;
    case 7:
        return 7;
    case 10:
        return 10;
    case 18: {
        const auto wt = wearableTypeFromCode(resolved.flags & 0xFF);
        return (wt && isBodyPart(*wt) && (resolved.flags & 0xFF) != 0)
                   ? kAssetBodyPart
                   : kAssetClothing;
    }
    case 19:
        return 20;
    case 20:
        return 21;
    case 22:
        return 49;
    case 25:
        return 56;
    case 26:
        return 57;
    default:
        return resolved.assetType;
    }
}

// InventoryState.resolveWearableType: resolved item's raw wearable
// type; else unresolved AT_LINK with invType 18 and flags code in
// 1..16 (0 excluded — uninitialized-flags guard). No guard that a
// clothing item's code is non-body-part, or vice versa.
inline std::optional<WearableType> stateResolveWearableType(
    const Inventory& inv, const InventoryItem& item) {
    const InventoryItem resolved = resolveItem(inv, item);
    if (auto wt = resolved.wearableType()) return wt;
    if (resolved.assetType == kAssetLink &&
        resolved.invType == kInvTypeWearableLink) {
        const std::int32_t code = resolved.flags & 0xFF;
        if (code >= 1 && code <= 16) return wearableTypeFromCode(code);
    }
    return std::nullopt;
}

// ViewerSession.resolveWearableType (d5c1e82b form): full cycle-safe
// resolveItem against the captured inventory snapshot (replacing
// the pre-d5c resolveLinkedItem hop), then guarded fallback —
// body part keeps only body-part codes else SHAPE; clothing keeps
// only non-body-part codes else SHIRT (flags==0 never overwrites
// SHAPE). NEW AT_LINK branch (resolved item still a link, i.e.
// target unloaded): stateResolveWearableType(item), else the first
// live worn wearable whose itemId == linkTargetId(item) — note:
// target id only, the link's own id is NOT matched here. Other
// asset types: none.
inline std::optional<WearableType> sessionResolveWearableType(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& item) {
    const InventoryItem resolved = resolveItem(inv, item);
    if (resolved.assetType == kAssetBodyPart) {
        const auto wt = wearableTypeFromCode(resolved.flags & 0xFF);
        return (wt && isBodyPart(*wt)) ? wt : WearableType::Shape;
    }
    if (resolved.assetType == kAssetClothing) {
        const auto wt = wearableTypeFromCode(resolved.flags & 0xFF);
        return (wt && !isBodyPart(*wt)) ? wt : WearableType::Shirt;
    }
    if (resolved.assetType == kAssetLink) {
        if (auto wt = stateResolveWearableType(inv, item)) return wt;
        const std::string targetId = linkTargetId(inv, item);
        for (const auto& w : worn)
            if (w.itemId == targetId) return w.wearableType;
        return std::nullopt;
    }
    return std::nullopt;
}

// ViewerSession.resolveWearableSlot (new in d9639795). Order:
//  1. live worn wearables matching item.id OR link target id
//     (first match in iteration order);
//  2. stateResolveWearableType;
//  3. resolved assetType fallback: 13 guarded-or-SHAPE, 5
//     guarded-or-SHIRT, unresolved AT_LINK+invType18 raw flags
//     code (0 allowed here -> SHAPE), else none.
inline std::optional<WearableType> resolveWearableSlot(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& item) {
    const std::string targetId = linkTargetId(inv, item);
    for (const auto& w : worn)
        if (w.itemId == item.id || w.itemId == targetId)
            return w.wearableType;
    if (auto wt = stateResolveWearableType(inv, item)) return wt;
    const InventoryItem resolved = resolveItem(inv, item);
    if (resolved.assetType == kAssetBodyPart) {
        const auto wt = wearableTypeFromCode(resolved.flags & 0xFF);
        return (wt && isBodyPart(*wt)) ? wt : WearableType::Shape;
    }
    if (resolved.assetType == kAssetClothing) {
        const auto wt = wearableTypeFromCode(resolved.flags & 0xFF);
        return (wt && !isBodyPart(*wt)) ? wt : WearableType::Shirt;
    }
    if (resolved.assetType == kAssetLink &&
        resolved.invType == kInvTypeWearableLink)
        return wearableTypeFromCode(resolved.flags & 0xFF);
    return std::nullopt;
}

inline bool isWearableItem(const Inventory& inv,
                           const std::vector<WornWearable>& worn,
                           const InventoryItem& item) {
    const std::int32_t eff = effectiveAssetType(inv, item);
    if (eff == kAssetClothing || eff == kAssetBodyPart) return true;
    const std::string targetId = linkTargetId(inv, item);
    for (const auto& w : worn)
        if (w.itemId == item.id || w.itemId == targetId) return true;
    return false;
}

inline bool isBodyPartItem(const Inventory& inv,
                           const std::vector<WornWearable>& worn,
                           const InventoryItem& item) {
    // d5c1e82b clause: a resolved wearable type that is a body part
    // counts even when effective type is clothing — e.g. an
    // assetType-5 item whose raw flags code is SKIN, or a link
    // resolving to one. (Unresolved invType-18 links with code
    // 1..3 already reach eff==13; code 0 stays excluded.)
    const auto resolvedType = stateResolveWearableType(inv, item);
    if (effectiveAssetType(inv, item) == kAssetBodyPart ||
        (resolvedType && isBodyPart(*resolvedType)))
        return true;
    const std::string targetId = linkTargetId(inv, item);
    for (const auto& w : worn)
        if ((w.itemId == item.id || w.itemId == targetId) &&
            isBodyPart(w.wearableType))
            return true;
    return false;
}

// --- Downstream decisions -------------------------------------------

// COF / save-outfit link creation: wearable links carry invType 18,
// everything else keeps the resolved item's invType.
inline std::int32_t linkInvTypeFor(const Inventory& inv,
                                   const InventoryItem& item) {
    const std::int32_t eff = effectiveAssetType(inv, item);
    if (eff == kAssetClothing || eff == kAssetBodyPart)
        return kInvTypeWearableLink;
    return resolveItem(inv, item).invType;
}

// Already in COF: an entry that IS the target, or an AT_LINK to it.
inline bool alreadyLinkedInCof(const std::vector<InventoryItem>& cof,
                               const std::string& targetId) {
    for (const auto& e : cof)
        if (e.id == targetId ||
            (e.assetType == kAssetLink && e.assetId &&
             *e.assetId == targetId))
            return true;
    return false;
}

enum class FolderItemKind { Wearable,
                            Attachment,
                            Ignored };
// wearOutfitFolder classification: slot wins first; else effective
// object (6) / mesh (49) is an attachment; else ignored.
inline FolderItemKind classifyFolderItem(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& item) {
    if (resolveWearableSlot(inv, worn, item)) return FolderItemKind::Wearable;
    const std::int32_t eff = effectiveAssetType(inv, item);
    if (eff == kAssetObject || eff == kAssetMesh)
        return FolderItemKind::Attachment;
    return FolderItemKind::Ignored;
}

// COF snapshot scan (d5c1e82b): the replace sweep reads existing
// COF entries from the SAME captured inventory snapshot the rest
// of the wear operation uses (inv.items[cofId]), never a fresh
// re-read of live inventory state mid-operation.
inline std::vector<InventoryItem> cofSnapshotEntries(
    const Inventory& snapshot, const std::string& cofId) {
    std::vector<InventoryItem> out;
    for (const auto& it : snapshot.items)
        if (it.parentId == cofId) out.push_back(it);
    return out;
}

enum class CofReplaceAction { Keep,
                              RemoveStaleLink,
                              DetachAndRemove };
// Replace-mode COF sweep, in d9639795 order: link-folder stale;
// body part ALWAYS kept; incoming target kept (link id intact);
// slot-resolved or effective-clothing stale; effective object/mesh
// detached (by target id) + stale; anything else kept.
inline CofReplaceAction cofReplaceAction(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& cofEntry,
    const std::vector<std::string>& incomingTargetIds) {
    if (cofEntry.assetType == kAssetLinkFolder)
        return CofReplaceAction::RemoveStaleLink;
    if (isBodyPartItem(inv, worn, cofEntry)) return CofReplaceAction::Keep;
    if (detail::contains(incomingTargetIds, linkTargetId(inv, cofEntry)))
        return CofReplaceAction::Keep;
    if (resolveWearableSlot(inv, worn, cofEntry) ||
        effectiveAssetType(inv, cofEntry) == kAssetClothing)
        return CofReplaceAction::RemoveStaleLink;
    const std::int32_t eff = effectiveAssetType(inv, cofEntry);
    if (eff == kAssetObject || eff == kAssetMesh)
        return CofReplaceAction::DetachAndRemove;
    return CofReplaceAction::Keep;
}

// Wearing into an occupied slot: previous item id is marked removed
// only when it differs from the incoming target id; re-wearing the
// same target un-marks it.
enum class WornReplacement { NoPrevious,
                             MarkPreviousRemoved,
                             UnmarkSame };
inline WornReplacement wornReplacement(
    const std::optional<WornWearable>& prev, const std::string& targetId) {
    if (!prev) return WornReplacement::NoPrevious;
    return prev->itemId != targetId ? WornReplacement::MarkPreviousRemoved
                                    : WornReplacement::UnmarkSame;
}
// WornWearable recorded for an applied item: target id, resolved
// asset id (NULL when absent), resolved name or slot label.
// d5c1e82b: an unresolved AT_LINK resolved item records NULL_UUID
// ("" here) — its assetId is the link TARGET id, never an asset id,
// and must not leak into the worn record.
inline WornWearable appliedWornWearable(WearableType slot,
                                        const std::string& targetId,
                                        const InventoryItem& resolved) {
    WornWearable w;
    w.wearableType = slot;
    w.itemId = targetId;
    w.assetId = resolved.assetType == kAssetLink
                    ? ""
                    : resolved.assetId.value_or("");
    w.name = resolved.name.empty() ? wearableLabel(slot) : resolved.name;
    return w;
}

enum class AttachRoute { Wear,
                         RezAttachment };
// attachInventoryItem: effective clothing/body-part wears; else rez
// single attachment by link target id (RLVa gate is caller's).
inline AttachRoute attachRoute(const Inventory& inv,
                               const InventoryItem& item) {
    const std::int32_t eff = effectiveAssetType(inv, resolveItem(inv, item));
    return (eff == kAssetClothing || eff == kAssetBodyPart)
               ? AttachRoute::Wear
               : AttachRoute::RezAttachment;
}

enum class TakeOffRoute {
    RefuseMandatoryBodyPart,
    TakeOffWearable,
    DetachAttachment
};
// takeOffOrDetachItem (d5c1e82b form): FIRST, a mandatory body
// part (isBodyPartItem) is refused outright — exact notice naming
// resolveWearableSlot's label, or "Body part" when no slot
// resolves — before any take-off/detach is attempted. Otherwise
// wearable (by isWearableItem) takes off, else detach by target id.
inline TakeOffRoute takeOffOrDetachRoute(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& item) {
    if (isBodyPartItem(inv, worn, item))
        return TakeOffRoute::RefuseMandatoryBodyPart;
    return isWearableItem(inv, worn, item)
               ? TakeOffRoute::TakeOffWearable
               : TakeOffRoute::DetachAttachment;
}
// Take-off attempt order (d5c1e82b no-double rule): target id
// first; the item's own id is tried ONLY when it differs from the
// target id (a direct item is never taken off twice).
inline std::vector<std::string> takeOffAttemptIds(
    const InventoryItem& item, const std::string& targetId) {
    if (item.id == targetId) return {targetId};
    return {targetId, item.id};
}

// takeOffWearableItem lookup order: direct worn entry, then worn
// entry for the unwrapped link target, then COF entry (own id, or
// AT_LINK to itemId / unwrappedId). Body-part COF entries refuse
// with this exact notice; RLVa refusal names the slot label.
inline std::string bodyPartRemovalNotice(
    std::optional<WearableType> slot) {
    return std::string("Cannot remove required body part (") +
           (slot ? wearableLabel(*slot) : "Body part") +
           ") without a replacement";
}
inline std::string rlvaRemovalNotice(WearableType slot) {
    return std::string("Removing ") + wearableLabel(slot) +
           " is restricted by RLVa";
}

// Full takeOffOrDetachItem plan (d5c1e82b): route + refusal notice
// (empty unless refused) + take-off attempt ids (empty unless
// taking off; detach uses targetId alone).
struct TakeOffOrDetachPlan {
    TakeOffRoute route = TakeOffRoute::DetachAttachment;
    std::string notice;
    std::string targetId;
    std::vector<std::string> attemptIds;
};
inline TakeOffOrDetachPlan planTakeOffOrDetach(
    const Inventory& inv, const std::vector<WornWearable>& worn,
    const InventoryItem& item) {
    TakeOffOrDetachPlan plan;
    plan.route = takeOffOrDetachRoute(inv, worn, item);
    plan.targetId = linkTargetId(inv, item);
    if (plan.route == TakeOffRoute::RefuseMandatoryBodyPart)
        plan.notice =
            bodyPartRemovalNotice(resolveWearableSlot(inv, worn, item));
    if (plan.route == TakeOffRoute::TakeOffWearable)
        plan.attemptIds = takeOffAttemptIds(item, plan.targetId);
    return plan;
}

// Save-outfit planning: skip AT_LINK_FOLDER, dedupe by target id
// (first wins), then a second pass adds worn wearables not already
// linked (NULL item id skipped) as invType-18 links named by worn
// name, else resolved name, else slot label. sentCount counts both.
struct SaveOutfitLink {
    std::string targetId;
    std::int32_t invType = 0;
    std::string name;
    std::string description;
};
inline std::vector<SaveOutfitLink> planSaveOutfitLinks(
    const Inventory& inv, const std::vector<InventoryItem>& cofItems,
    const std::vector<WornWearable>& worn) {
    std::vector<SaveOutfitLink> out;
    std::vector<std::string> linked;
    for (const auto& item : cofItems) {
        if (item.assetType == kAssetLinkFolder) continue;
        const std::string targetId = linkTargetId(inv, item);
        if (detail::contains(linked, targetId)) continue;
        linked.push_back(targetId);
        const InventoryItem resolved = resolveItem(inv, item);
        SaveOutfitLink link;
        link.targetId = targetId;
        link.invType = linkInvTypeFor(inv, item);
        link.name = resolved.name.empty() ? item.name : resolved.name;
        link.description = resolved.description;
        out.push_back(link);
    }
    for (const auto& w : worn) {
        if (w.itemId.empty() || detail::contains(linked, w.itemId))
            continue;
        linked.push_back(w.itemId);
        const InventoryItem* resolved = inv.findItem(w.itemId);
        SaveOutfitLink link;
        link.targetId = w.itemId;
        link.invType = kInvTypeWearableLink;
        link.name = !w.name.empty()
                        ? w.name
                        : (resolved ? resolved->name
                                    : wearableLabel(w.wearableType));
        link.description = resolved ? resolved->description : "";
        out.push_back(link);
    }
    return out;
}

// --- Self-test (authored; not wired into the app) --------------------

inline int runWearableResolutionPolicySelfTest() {
    int failures = 0;
    const auto check = [&failures](bool ok) {
        if (!ok) ++failures;
    };
    const auto item = [](const char* id, std::int32_t asset,
                         std::int32_t invType, std::int32_t flags,
                         std::optional<std::string> assetId = std::nullopt,
                         const char* name = "") {
        InventoryItem it;
        it.id = id;
        it.assetType = asset;
        it.invType = invType;
        it.flags = flags;
        it.assetId = assetId;
        it.name = name;
        return it;
    };

    // Codes / labels / flags.
    check(wearableTypeFromCode(0) == WearableType::Shape);
    check(wearableTypeFromCode(16) == WearableType::Universal);
    check(!wearableTypeFromCode(17) && !wearableTypeFromCode(-1));
    check(std::string(wearableLabel(WearableType::Alpha)) == "Alpha Mask");
    check(std::string(wearableLabel(WearableType::Universal)) ==
          "Universal BoM");
    check(isBodyPart(WearableType::Eyes) && !isBodyPart(WearableType::Shirt));
    check(isBomLayer(WearableType::Tattoo) &&
          !isBomLayer(WearableType::Physics));
    check(wearableLayerName(WearableType::Undershirt) == "undershirt");

    // Raw item wearableType: no guard, flags low byte only.
    check(item("a", 5, 18, 0x100 | 4).wearableType() == WearableType::Shirt);
    check(item("a", 5, 18, 0).wearableType() == WearableType::Shape);
    check(!item("a", 6, 6, 4).wearableType());

    const InventoryItem shirt = item("shirt", 5, 18, 4, std::nullopt, "Tee");
    const InventoryItem shape = item("shape", 13, 18, 0);
    const InventoryItem skin = item("skin", 13, 18, 1);
    const InventoryItem object = item("obj", 6, 6, 0);
    const InventoryItem shirtLink =
        item("slink", 24, 18, 4, std::string("shirt"));
    const InventoryItem deadLink =
        item("dlink", 24, 18, 7, std::string("gone"));
    const Inventory inv{{shirt, shape, skin, object, shirtLink, deadLink}};
    const std::vector<WornWearable> noWorn;

    // Link unwrapping + cycle safety.
    check(resolveItem(inv, shirtLink).id == "shirt");
    check(resolveItem(inv, deadLink).id == "dlink");
    check(linkTargetId(inv, shirtLink) == "shirt");
    check(linkTargetId(inv, deadLink) == "gone");
    check(linkTargetId(inv, shirt) == "shirt");
    const Inventory cyc{{item("x", 24, 18, 4, std::string("y")),
                         item("y", 24, 18, 4, std::string("x"))}};
    check(resolveItem(cyc, cyc.items[0]).assetType == 24);
    check(linkTargetId(cyc, cyc.items[0]) == "x");

    // Effective asset type fallbacks (unresolved link invTypes).
    check(effectiveAssetType(inv, shirtLink) == 5);
    check(effectiveAssetType(inv, item("l", 24, 22, 0)) == 49);
    check(effectiveAssetType(inv, item("l", 24, 6, 0)) == 6);
    check(effectiveAssetType(inv, item("l", 24, 18, 1)) == 13);
    check(effectiveAssetType(inv, item("l", 24, 18, 0)) == 5); // SHAPE guard
    check(effectiveAssetType(inv, item("l", 24, 18, 4)) == 5);
    check(effectiveAssetType(inv, item("l", 24, 99, 0)) == 24);

    // stateResolveWearableType: raw, 1..16 link guard.
    check(stateResolveWearableType(inv, shirt) == WearableType::Shirt);
    check(stateResolveWearableType(inv, item("c", 5, 18, 1)) ==
          WearableType::Skin); // unguarded at this layer
    check(stateResolveWearableType(inv, deadLink) == WearableType::Socks);
    check(!stateResolveWearableType(inv, item("l", 24, 18, 0)));
    check(!stateResolveWearableType(inv, object));

    // sessionResolveWearableType: guarded fallbacks.
    check(sessionResolveWearableType(inv, noWorn, item("c", 5, 18, 0)) ==
          WearableType::Shirt);
    check(sessionResolveWearableType(inv, noWorn, item("c", 5, 18, 1)) ==
          WearableType::Shirt);
    check(sessionResolveWearableType(inv, noWorn, item("b", 13, 18, 4)) ==
          WearableType::Shape);
    check(sessionResolveWearableType(inv, noWorn, skin) == WearableType::Skin);
    check(!sessionResolveWearableType(inv, noWorn, object));

    // resolveWearableSlot order: worn beats flags; target id matches.
    const std::vector<WornWearable> worn{
        {WearableType::Jacket, "shirt", "", ""},
        {WearableType::Skin, "skin", "", ""}};
    check(resolveWearableSlot(inv, worn, shirt) == WearableType::Jacket);
    check(resolveWearableSlot(inv, worn, shirtLink) == WearableType::Jacket);
    check(resolveWearableSlot(inv, noWorn, shirt) == WearableType::Shirt);
    check(resolveWearableSlot(inv, noWorn, deadLink) == WearableType::Socks);
    // Unresolved link flags 0: state layer refuses, slot fallback
    // returns raw code 0 -> SHAPE (exact d9639795 behaviour).
    check(resolveWearableSlot(inv, noWorn, item("l", 24, 18, 0)) ==
          WearableType::Shape);
    check(!resolveWearableSlot(inv, noWorn, object));
    check(!resolveWearableSlot(inv, noWorn, item("l", 24, 6, 4)));

    // isWearableItem / isBodyPartItem.
    check(isWearableItem(inv, noWorn, shirtLink));
    check(isWearableItem(inv, noWorn, deadLink)); // eff 5 via invType 18
    check(!isWearableItem(inv, noWorn, object));
    check(isWearableItem(inv, worn, item("shirt", 6, 6, 0))); // worn match
    check(isBodyPartItem(inv, noWorn, skin));
    check(!isBodyPartItem(inv, noWorn, shirt));
    check(isBodyPartItem(inv, worn, item("skin", 6, 6, 0)));
    check(!isBodyPartItem(inv, noWorn, item("l", 24, 18, 0))); // eff 5

    // COF link decisions.
    check(linkInvTypeFor(inv, shirtLink) == 18);
    check(linkInvTypeFor(inv, item("o", 6, 6, 0)) == 6);
    check(alreadyLinkedInCof({shirtLink}, "shirt"));
    check(alreadyLinkedInCof({shirt}, "shirt"));
    check(!alreadyLinkedInCof({object}, "shirt"));

    // Folder classification + replace sweep.
    check(classifyFolderItem(inv, noWorn, shirt) ==
          FolderItemKind::Wearable);
    check(classifyFolderItem(inv, noWorn, object) ==
          FolderItemKind::Attachment);
    check(classifyFolderItem(inv, noWorn, item("n", 7, 7, 0)) ==
          FolderItemKind::Ignored);
    check(cofReplaceAction(inv, noWorn, item("f", 25, 0, 0), {}) ==
          CofReplaceAction::RemoveStaleLink);
    check(cofReplaceAction(inv, noWorn, skin, {}) ==
          CofReplaceAction::Keep);
    check(cofReplaceAction(inv, noWorn, shirt, {"shirt"}) ==
          CofReplaceAction::Keep);
    check(cofReplaceAction(inv, noWorn, shirt, {}) ==
          CofReplaceAction::RemoveStaleLink);
    check(cofReplaceAction(inv, noWorn, object, {}) ==
          CofReplaceAction::DetachAndRemove);
    check(cofReplaceAction(inv, noWorn, item("n", 7, 7, 0), {}) ==
          CofReplaceAction::Keep);

    // Replacement / applied record / routes / notices.
    check(wornReplacement(std::nullopt, "a") ==
          WornReplacement::NoPrevious);
    check(wornReplacement(WornWearable{WearableType::Shirt, "a", "", ""},
                          "b") == WornReplacement::MarkPreviousRemoved);
    check(wornReplacement(WornWearable{WearableType::Shirt, "a", "", ""},
                          "a") == WornReplacement::UnmarkSame);
    const WornWearable applied =
        appliedWornWearable(WearableType::Shirt, "shirt", shirt);
    check(applied.itemId == "shirt" && applied.name == "Tee");
    check(appliedWornWearable(WearableType::Pants, "p",
                              item("p", 5, 18, 5))
              .name == "Pants");
    check(attachRoute(inv, shirtLink) == AttachRoute::Wear);
    check(attachRoute(inv, object) == AttachRoute::RezAttachment);
    check(kOutfitAttachmentPoint == 0x80);
    check(takeOffOrDetachRoute(inv, noWorn, shirt) ==
          TakeOffRoute::TakeOffWearable);
    check(takeOffOrDetachRoute(inv, noWorn, object) ==
          TakeOffRoute::DetachAttachment);
    check(bodyPartRemovalNotice(WearableType::Skin) ==
          "Cannot remove required body part (Skin) without a replacement");
    check(bodyPartRemovalNotice(std::nullopt) ==
          "Cannot remove required body part (Body part) without a "
          "replacement");
    check(rlvaRemovalNotice(WearableType::Shirt) ==
          "Removing Shirt is restricted by RLVa");

    // --- d5c1e82b reconciliation vectors (cycle 421) ---
    // Session resolver AT_LINK branch: unresolved link resolves via
    // state layer (invType 18, code 1..16)...
    check(sessionResolveWearableType(inv, noWorn, deadLink) ==
          WearableType::Socks);
    // ...code 0 excluded there, worn match by TARGET id fills in...
    const std::vector<WornWearable> wornGone{
        {WearableType::Hair, "gone", "", ""}};
    check(sessionResolveWearableType(inv, wornGone,
                                     item("l0", 24, 18, 0,
                                          std::string("gone"))) ==
          WearableType::Hair);
    // ...but a worn entry under the link's OWN id does NOT match.
    const std::vector<WornWearable> wornOwn{
        {WearableType::Hair, "l0", "", ""}};
    check(!sessionResolveWearableType(
        inv, wornOwn, item("l0", 24, 18, 0, std::string("gone"))));
    // Non-wearable unresolved link (invType 6): state layer silent,
    // worn-by-target still answers (exact d5c branch order).
    check(sessionResolveWearableType(inv, wornGone,
                                     item("lo", 24, 6, 0,
                                          std::string("gone"))) ==
          WearableType::Hair);
    check(!sessionResolveWearableType(
        inv, noWorn, item("lo", 24, 6, 0, std::string("gone"))));
    // Multi-hop link chain resolves through resolveItem (d5c).
    const Inventory chain{{shirt, item("mid", 24, 18, 0, std::string("shirt")),
                           item("top", 24, 18, 0, std::string("mid"))}};
    check(sessionResolveWearableType(chain, noWorn, chain.items[2]) ==
          WearableType::Shirt);

    // isBodyPartItem resolved-type clause: clothing item carrying
    // a body-part flags code now counts; plain clothing does not.
    check(isBodyPartItem(inv, noWorn, item("c", 5, 18, 1)));
    check(isBodyPartItem(inv, noWorn, item("c", 5, 18, 3)));
    check(!isBodyPartItem(inv, noWorn, item("c", 5, 18, 4)));
    // Replace sweep consequence: such an entry is always kept.
    check(cofReplaceAction(inv, noWorn, item("c", 5, 18, 1), {}) ==
          CofReplaceAction::Keep);

    // takeOffOrDetach pre-refusal + no double take-off.
    const auto refuseSkin = planTakeOffOrDetach(inv, noWorn, skin);
    check(refuseSkin.route == TakeOffRoute::RefuseMandatoryBodyPart);
    check(refuseSkin.notice ==
          "Cannot remove required body part (Skin) without a "
          "replacement");
    check(refuseSkin.attemptIds.empty());
    // Clothing-with-body-code refuses too (clause above), slot from
    // resolveWearableSlot = raw SKIN code.
    const auto refuseCloth =
        planTakeOffOrDetach(inv, noWorn, item("c", 5, 18, 1));
    check(refuseCloth.route == TakeOffRoute::RefuseMandatoryBodyPart &&
          refuseCloth.notice.find("(Skin)") != std::string::npos);
    // Direct wearable: single attempt (no double take-off).
    const auto offShirt = planTakeOffOrDetach(inv, noWorn, shirt);
    check(offShirt.route == TakeOffRoute::TakeOffWearable);
    check(offShirt.attemptIds.size() == 1 &&
          offShirt.attemptIds[0] == "shirt");
    // Link wearable: target first, then own id.
    const auto offLink = planTakeOffOrDetach(inv, noWorn, shirtLink);
    check(offLink.attemptIds.size() == 2 &&
          offLink.attemptIds[0] == "shirt" &&
          offLink.attemptIds[1] == "slink");
    // Object still detaches by target id, no attempts.
    const auto offObj = planTakeOffOrDetach(inv, noWorn, object);
    check(offObj.route == TakeOffRoute::DetachAttachment &&
          offObj.targetId == "obj" && offObj.attemptIds.empty());

    // Unresolved-link applied record: assetId NULL, name kept.
    const WornWearable appliedLink = appliedWornWearable(
        WearableType::Socks, "gone",
        item("dlink", 24, 18, 7, std::string("gone"), "Socks Link"));
    check(appliedLink.assetId.empty() &&
          appliedLink.itemId == "gone" &&
          appliedLink.name == "Socks Link");
    // Resolved wearable keeps its real asset id.
    check(appliedWornWearable(WearableType::Shirt, "shirt",
                              item("shirt", 5, 18, 4,
                                   std::string("asset-1"), "Tee"))
              .assetId == "asset-1");

    // COF snapshot scan: only entries parented to the COF folder,
    // from the snapshot passed in.
    InventoryItem cofChild = shirtLink;
    cofChild.parentId = "cof";
    InventoryItem otherChild = object;
    otherChild.parentId = "elsewhere";
    const Inventory snap{{shirt, cofChild, otherChild}};
    const auto cofEntries = cofSnapshotEntries(snap, "cof");
    check(cofEntries.size() == 1 && cofEntries[0].id == "slink");
    check(cofSnapshotEntries(snap, "missing").empty());

    // Save-outfit plan: folder-link skip, dedupe, worn second pass.
    const std::vector<InventoryItem> cof{
        item("lf", 25, 0, 0), shirtLink, shirt,
        item("olink", 24, 6, 0, std::string("obj"))};
    const std::vector<WornWearable> worn2{
        {WearableType::Shirt, "shirt", "", ""},
        {WearableType::Skin, "skin", "", ""},
        {WearableType::Hair, "", "", ""}};
    const auto plan = planSaveOutfitLinks(inv, cof, worn2);
    check(plan.size() == 3);
    check(plan[0].targetId == "shirt" && plan[0].invType == 18 &&
          plan[0].name == "Tee");
    check(plan[1].targetId == "obj" && plan[1].invType == 6);
    check(plan[2].targetId == "skin" && plan[2].invType == 18);

    return failures;
}

} // namespace linkpoint::wearable_resolution
