// AgentWearablesFoundationPolicy.h — Windows mirror of the PR #59
// foundation (Android merge 46ea14d6, "Wire AgentWearablesUpdate
// and Current Outfit Folder sync", +1346/-100, merged 2026-12-10),
// the distinct prerequisite under PR #69's hardening delta
// (cycle 422, AgentWearablesCofSyncPolicy.h). Mirror cycle 423.
//
// Audit against cycles 420/421 (WearableResolutionPolicy.h) and
// 422: those pin slot resolution, COF replace/save-outfit rules,
// decode truncation guards, serial reset (PR69), createLink
// routing (PR69 form), COF mutex discipline and detach routing.
// They do NOT pin the PR59 foundation below, which is what this
// header adds — nothing from 420-422 is redefined:
//   1. Wire model: Msg ids Low 381/382/383, outbound encode
//      (take(255), entry = itemId+assetId+typeCode&0xFF),
//      inbound decode skipping unknown wearable type codes.
//   2. Inbound application: agent filter (self or NULL_UUID),
//      serial advance to max(cur, serialNum+1), NULL itemId
//      skipped, name fallback chain, whole worn map REPLACED
//      (duplicate slot: last wins, first position kept).
//   3. Transmit plan: sort by wearable code, serial post-
//      increment, AgentWearablesUpdate then AgentIsNowWearing
//      (itemId, code) pairs; request-once-on-connect gate;
//      syncAppearanceToGrid parameter choice.
//   4. syncCofAddItems planning: replaced-id stale sweep,
//      already-linked check against the PRE-LOOP COF snapshot
//      (duplicate targets in one call double-link — pinned
//      quirk), AT_LINK linkInvType, optimistic entry fields,
//      AT_LINK_FOLDER base-outfit link (invType 8) replacing
//      old folder links; removeCofLinkItems local filter.
//   5. RLVa per-layer add/remove outfit gates (RlvaEngine.kt
//      canAddOutfit/canRemoveOutfit) and the wear / take-off /
//      attach / outfit-folder gate decisions built on them,
//      with the exact refusal notices.
//   6. Worn display entries for the desktop outfit panel
//      (OutfitBomDialogs logic, re-expressed for mouse/keyboard
//      multi-window shell; Android Compose chrome not copied).
//
// Superseded PR59 forms are NOT reintroduced: createInventoryLink
// AIS error fall-through + 254-char truncation + random-UUID
// return, and serial persisting across login/disconnect reset,
// were both replaced by PR69 (cycle 422 pins the current form).
// Android UI files in PR59 (InfoScreens / OutfitsAppearanceScreen
// / ThemedToolChrome) are shell chrome; only their shared logic
// (item 6, wear/take-off enablement via isMandatoryBodyPart) is
// mirrored. Pure C++: no WinRT, UI, sockets or HTTP; the WinUI
// shell has no live outfit surface yet, so this is the contract
// it binds when that surface lands.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run. No live wiring is claimed.
#pragma once

#include <algorithm>
#include <cstdint>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "AsciiStringUtils.h"
#include "WearableResolutionPolicy.h"

namespace linkpoint::wearables_foundation {

using wearable_resolution::Inventory;
using wearable_resolution::InventoryItem;
using wearable_resolution::isBodyPart;
using wearable_resolution::isBomLayer;
using wearable_resolution::kAssetBodyPart;
using wearable_resolution::kAssetClothing;
using wearable_resolution::kAssetLink;
using wearable_resolution::kAssetLinkFolder;
using wearable_resolution::kAssetMesh;
using wearable_resolution::kAssetObject;
using wearable_resolution::kInvTypeWearableLink;
using wearable_resolution::wearableCode;
using wearable_resolution::wearableLabel;
using wearable_resolution::wearableLayerName;
using wearable_resolution::WearableType;
using wearable_resolution::wearableTypeFromCode;
using wearable_resolution::WornWearable;

// NULL_UUID is "" by the WornWearable caller convention (420).
inline bool isNullUuid(const std::string& id) {
    return id.empty();
}

// ---- 1. Wire model (Wire.kt / Messages.kt) ----
inline constexpr std::int32_t kMsgAgentWearablesRequest = 381; // Low
inline constexpr std::int32_t kMsgAgentWearablesUpdate = 382;  // Low
inline constexpr std::int32_t kMsgAgentIsNowWearing = 383;     // Low
inline constexpr std::size_t kMaxWearablesOnWire = 255;        // take(255)

struct WireWearableEntry {
    std::string itemId;
    std::string assetId;
    std::int32_t typeCode = 0;
};

// Outbound AgentWearablesUpdate body after agentId+sessionId:
// u32 serial, u8 count, count * (uuid itemId, uuid assetId,
// u8 type code & 0xFF). Zerocoded, NotTrusted (Outgoing flag).
inline std::vector<WireWearableEntry> encodeWearables(
    const std::vector<WornWearable>& wearables) {
    std::vector<WireWearableEntry> out;
    const std::size_t n =
        std::min(wearables.size(), kMaxWearablesOnWire);
    for (std::size_t i = 0; i < n; ++i) {
        out.push_back({wearables[i].itemId, wearables[i].assetId,
                       wearableCode(wearables[i].wearableType) & 0xFF});
    }
    return out;
}

// Inbound decode: entries whose type code has no WearableType
// are dropped; the rest keep wire order, name empty. (Truncated-
// tail guard is PR69, pinned in cycle 422.)
inline std::vector<WornWearable> decodeWearables(
    const std::vector<WireWearableEntry>& entries) {
    std::vector<WornWearable> out;
    for (const auto& e : entries) {
        const auto wt = wearableTypeFromCode(e.typeCode);
        if (!wt) continue;
        WornWearable w;
        w.wearableType = *wt;
        w.itemId = e.itemId;
        w.assetId = e.assetId;
        out.push_back(w);
    }
    return out;
}

// ---- 2. Inbound application (ViewerSession AgentWearablesUpdate) ----
struct InboundResult {
    bool applied = false;
    std::int64_t nextSerial = 1;
    std::vector<WornWearable> worn; // slot-keyed, insertion order
};

// Applies only when agentId is self or NULL_UUID. Serial advances
// to max(current, serialNum + 1) even if every entry is skipped.
// The worn map is replaced wholesale: slots absent from the
// update disappear. NULL itemIds are skipped. Name resolution:
// entry name if non-blank, else the loaded inventory item's name
// (even if blank — Kotlin ?: only falls through on absence),
// else the previous worn entry for the same slot+item, else the
// slot label. Duplicate slot in one update: last value wins at
// the first insertion position (LinkedHashMap semantics).
inline InboundResult applyInboundWearables(
    const std::vector<WornWearable>& current, const Inventory& inv,
    const std::string& agentId, const std::string& selfId,
    std::int64_t serialNum, std::int64_t currentSerial,
    const std::vector<WornWearable>& entries) {
    InboundResult r;
    r.nextSerial = currentSerial;
    r.worn = current;
    if (agentId != selfId && !isNullUuid(agentId)) return r;
    r.applied = true;
    r.nextSerial = std::max(currentSerial, serialNum + 1);
    r.worn.clear();
    for (const auto& entry : entries) {
        if (isNullUuid(entry.itemId)) continue;
        WornWearable w = entry;
        if (ascii::isBlank(w.name)) {
            if (const InventoryItem* item = inv.findItem(entry.itemId)) {
                w.name = item->name;
            } else {
                const WornWearable* prev = nullptr;
                for (const auto& c : current) {
                    if (c.wearableType == entry.wearableType &&
                        c.itemId == entry.itemId)
                        prev = &c;
                }
                w.name = prev ? prev->name
                              : wearableLabel(entry.wearableType);
            }
        }
        bool replaced = false;
        for (auto& existing : r.worn) {
            if (existing.wearableType == w.wearableType) {
                existing = w;
                replaced = true;
                break;
            }
        }
        if (!replaced) r.worn.push_back(w);
    }
    return r;
}

// ---- 3. Transmit / request / appearance sync ----
// transmitWornWearables: no circuit -> nothing sent and the
// serial is NOT consumed. Otherwise entries sort by wearable
// code, the serial post-increments, AgentWearablesUpdate goes
// first and AgentIsNowWearing carries (itemId, code) pairs in
// the same sorted order.
struct TransmitPlan {
    bool send = false;
    std::int64_t serialUsed = 0;
    std::int64_t nextSerial = 1;
    std::vector<WireWearableEntry> updateEntries;
    std::vector<std::pair<std::string, std::int32_t>> isNowWearing;
};

inline TransmitPlan planTransmit(
    bool circuitPresent, const std::vector<WornWearable>& worn,
    std::int64_t currentSerial) {
    TransmitPlan p;
    p.nextSerial = currentSerial;
    if (!circuitPresent) return p;
    std::vector<WornWearable> sorted = worn;
    std::stable_sort(sorted.begin(), sorted.end(),
                     [](const WornWearable& a, const WornWearable& b) {
                         return wearableCode(a.wearableType) <
                                wearableCode(b.wearableType);
                     });
    p.send = true;
    p.serialUsed = currentSerial;
    p.nextSerial = currentSerial + 1;
    p.updateEntries = encodeWearables(sorted);
    for (const auto& w : sorted) {
        p.isNowWearing.push_back(
            {w.itemId, wearableCode(w.wearableType)});
    }
    return p;
}

// On connect, AgentWearablesRequest (Low 381) is sent once:
// wearablesSyncedFromServer is set BEFORE the send, so a null
// circuit still consumes the once-flag (pinned quirk). Login
// reset and disconnect clear the flag and the worn map; the
// serial reset on those paths is PR69 (cycle 422), not PR59.
inline bool shouldRequestWearablesOnConnect(bool connected,
                                            bool syncedFromServer) {
    return connected && !syncedFromServer;
}

// syncAppearanceToGrid: no-op unless connected with a circuit;
// existing non-empty visual params win, else defaults; the
// appearance serial post-increments (AgentSetAppearance Low 84).
enum class AppearanceParams { None,
                              Existing,
                              Default };
inline AppearanceParams appearanceParamsChoice(bool connected,
                                               bool circuitPresent,
                                               bool hasExistingParams) {
    if (!connected || !circuitPresent) return AppearanceParams::None;
    return hasExistingParams ? AppearanceParams::Existing
                             : AppearanceParams::Default;
}

// ---- 4. syncCofAddItems / removeCofLinkItems planning ----
struct CofLinkToCreate {
    std::string targetId;
    std::int32_t assetType = kAssetLink;
    std::int32_t invType = kInvTypeWearableLink;
    std::string name;
    std::string description;
    // Optimistic COF entry fields (id comes from createLink):
    std::string parentId; // the COF folder
    std::string assetId;  // == targetId
    std::int32_t flags = 0;
};

struct SyncCofAddPlan {
    bool noop = true; // no COF folder -> early return
    std::vector<std::string> staleReplacedLinkIds;
    std::vector<CofLinkToCreate> links;
    std::vector<std::string> oldFolderLinkIds;
    std::optional<CofLinkToCreate> baseFolderLink;
};

// Order pinned from ViewerSession.syncCofAddItems: (a) stale
// links for replacedItemIds are removed first (entry id in set,
// or AT_LINK pointing into set); (b) currentCof is re-read after
// that removal and is the snapshot for every already-linked
// check in the loop — entries added by this call are NOT in it,
// so the same target twice in itemsToLink creates two links;
// (c) linkInvType is 18 for clothing/body-part targets, else the
// target's own invType; (d) with a base outfit folder, old
// AT_LINK_FOLDER entries (from the same snapshot) are removed
// and one AT_LINK_FOLDER link (invType 8, empty description,
// flags 0) is created; (e) optimistic entries append to COF.
// Targets arrive already link-resolved (resolveLinkedItem).
inline SyncCofAddPlan planSyncCofAdd(
    const std::string& cofId,
    const std::vector<InventoryItem>& existingCof,
    const std::vector<InventoryItem>& currentCofAfterStaleRemoval,
    const std::vector<InventoryItem>& targetsToLink,
    const std::vector<std::string>& replacedItemIds,
    const std::optional<std::pair<std::string, std::string>>&
        baseOutfitFolder) { // (folderId, folderName)
    SyncCofAddPlan p;
    if (isNullUuid(cofId)) return p;
    p.noop = false;
    if (!replacedItemIds.empty()) {
        for (const auto& e : existingCof) {
            const bool idHit =
                std::find(replacedItemIds.begin(), replacedItemIds.end(),
                          e.id) != replacedItemIds.end();
            const bool linkHit =
                e.assetType == kAssetLink && e.assetId &&
                std::find(replacedItemIds.begin(), replacedItemIds.end(),
                          *e.assetId) != replacedItemIds.end();
            if (idHit || linkHit) p.staleReplacedLinkIds.push_back(e.id);
        }
    }
    for (const auto& target : targetsToLink) {
        bool alreadyLinked = false;
        for (const auto& e : currentCofAfterStaleRemoval) {
            if (e.id == target.id ||
                (e.assetType == kAssetLink && e.assetId &&
                 *e.assetId == target.id))
                alreadyLinked = true;
        }
        if (alreadyLinked) continue;
        CofLinkToCreate link;
        link.targetId = target.id;
        link.assetType = kAssetLink;
        link.invType = (target.assetType == kAssetClothing ||
                        target.assetType == kAssetBodyPart)
                           ? kInvTypeWearableLink
                           : target.invType;
        link.name = target.name;
        link.description = target.description;
        link.parentId = cofId;
        link.assetId = target.id;
        link.flags = target.flags;
        p.links.push_back(link);
    }
    if (baseOutfitFolder) {
        for (const auto& e : currentCofAfterStaleRemoval) {
            if (e.assetType == kAssetLinkFolder)
                p.oldFolderLinkIds.push_back(e.id);
        }
        CofLinkToCreate link;
        link.targetId = baseOutfitFolder->first;
        link.assetType = kAssetLinkFolder;
        link.invType = 8;
        link.name = baseOutfitFolder->second;
        link.description = "";
        link.parentId = cofId;
        link.assetId = baseOutfitFolder->first;
        link.flags = 0;
        p.baseFolderLink = link;
    }
    return p;
}

// removeCofLinkItems: empty list is a no-op; each delete is
// runCatching (one failure does not stop the rest — transport
// side, cycle 422 mutex discipline applies); the local COF list
// then drops every entry whose id is in the remove set.
inline std::vector<InventoryItem> applyLocalCofRemoval(
    const std::vector<InventoryItem>& cof,
    const std::vector<std::string>& linkItemIds) {
    std::vector<InventoryItem> out;
    for (const auto& e : cof) {
        if (std::find(linkItemIds.begin(), linkItemIds.end(), e.id) ==
            linkItemIds.end())
            out.push_back(e);
    }
    return out;
}

// ---- 5. RLVa outfit gates (RlvaEngine.kt) ----
// Restrictions are (verb, argument) pairs; argument "" is the
// unqualified restriction. canAddOutfit(layer): no "addoutfit"
// restriction at all, and (layer empty or no layer-qualified
// "addoutfit" restriction). canRemoveOutfit mirrors with
// "remoutfit". canModifyOutfit() = canAddOutfit() &&
// canRemoveOutfit() (both unqualified).
using RlvaRestrictions =
    std::vector<std::pair<std::string, std::string>>;

inline bool rlvaRestricted(const RlvaRestrictions& r,
                           const std::string& verb,
                           const std::string& arg) {
    for (const auto& p : r) {
        if (p.first == verb && p.second == arg) return true;
    }
    return false;
}
inline bool canAddOutfit(const RlvaRestrictions& r,
                         const std::string& layerName = "") {
    return !rlvaRestricted(r, "addoutfit", "") &&
           (layerName.empty() ||
            !rlvaRestricted(r, "addoutfit", layerName));
}
inline bool canRemoveOutfit(const RlvaRestrictions& r,
                            const std::string& layerName = "") {
    return !rlvaRestricted(r, "remoutfit", "") &&
           (layerName.empty() ||
            !rlvaRestricted(r, "remoutfit", layerName));
}
inline bool canModifyOutfit(const RlvaRestrictions& r) {
    return canAddOutfit(r) && canRemoveOutfit(r);
}

// wearItem gate: adding to the slot must be allowed, and if the
// slot is occupied removing the incumbent must be allowed too.
// Same per-item rule inside wearOutfitFolder / wearFolderOutfit-
// Items, where a refused item is skipped, not fatal.
inline bool wearSlotAllowed(const RlvaRestrictions& r, WearableType slot,
                            bool slotOccupied) {
    const std::string layer = wearableLayerName(slot);
    return canAddOutfit(r, layer) &&
           (!slotOccupied || canRemoveOutfit(r, layer));
}

enum class TakeOffGate {
    Allow,
    RefuseMandatoryBodyPart,
    RefuseRlva,
    NotWorn
};
// takeOffWearable order: mandatory body part first, then RLVa
// remoutfit for the layer, then presence in the worn map.
inline TakeOffGate takeOffGate(const RlvaRestrictions& r,
                               WearableType slot, bool present) {
    if (isBodyPart(slot)) return TakeOffGate::RefuseMandatoryBodyPart;
    if (!canRemoveOutfit(r, wearableLayerName(slot)))
        return TakeOffGate::RefuseRlva;
    if (!present) return TakeOffGate::NotWorn;
    return TakeOffGate::Allow;
}

inline std::string outfitRestrictedNotice() {
    return "Outfit changes are restricted by RLVa";
}
inline std::string mandatoryBodyPartNotice(WearableType slot) {
    return std::string("Cannot remove required body part (") +
           wearableLabel(slot) + ") without a replacement";
}
inline std::string removeRestrictedNotice(WearableType slot) {
    return std::string("Removing ") + wearableLabel(slot) +
           " is restricted by RLVa";
}

// wearOutfitFolder entry gate: replace mode needs canModifyOutfit,
// additive mode only canAddOutfit (both unqualified).
inline bool wearOutfitFolderAllowed(const RlvaRestrictions& r,
                                    bool replace) {
    return replace ? canModifyOutfit(r) : canAddOutfit(r);
}

// attachInventoryItem routing (PR59): clothing/body-part items
// route to wearItem BEFORE any RLVa check here (wearItem applies
// its own per-layer gate); other items need unqualified
// canAddOutfit, else refuse; allowed objects rez as attachments.
// wearItem itself routes object/mesh (6/49) back to attach at
// point 0 and refuses every other non-wearable type.
enum class AttachRoute59 { WearItem,
                           RezAttachment,
                           RefuseRlva };
inline AttachRoute59 attachInventoryRoute(const RlvaRestrictions& r,
                                          std::int32_t assetType) {
    if (assetType == kAssetClothing || assetType == kAssetBodyPart)
        return AttachRoute59::WearItem;
    if (!canAddOutfit(r)) return AttachRoute59::RefuseRlva;
    return AttachRoute59::RezAttachment;
}
enum class WearItemRoute { Wear,
                           AttachObject,
                           Refuse };
inline WearItemRoute wearItemRoute(bool slotResolved,
                                   std::int32_t assetType) {
    if (slotResolved) return WearItemRoute::Wear;
    if (assetType == kAssetObject || assetType == kAssetMesh)
        return WearItemRoute::AttachObject;
    return WearItemRoute::Refuse;
}

// takeOffWearableItem fallback: not in the worn map, but a COF
// entry matches by id or AT_LINK target — resolve its slot; a
// body-part slot or RLVa-locked layer refuses, otherwise just
// the COF link is removed (+ appearance sync), worn map and
// AgentWearablesUpdate are untouched. No COF match / no slot:
// plain false, no notice.
enum class TakeOffItemRoute {
    DelegateToSlot, // found in worn map
    RemoveCofLinkOnly,
    RefuseMandatoryBodyPart,
    RefuseRlva,
    NotFound
};
inline TakeOffItemRoute takeOffItemRoute(
    bool inWornMap, bool cofMatch,
    const std::optional<WearableType>& cofSlot,
    const RlvaRestrictions& r) {
    if (inWornMap) return TakeOffItemRoute::DelegateToSlot;
    if (!cofMatch || !cofSlot) return TakeOffItemRoute::NotFound;
    if (isBodyPart(*cofSlot))
        return TakeOffItemRoute::RefuseMandatoryBodyPart;
    if (!canRemoveOutfit(r, wearableLayerName(*cofSlot)))
        return TakeOffItemRoute::RefuseRlva;
    return TakeOffItemRoute::RemoveCofLinkOnly;
}

// ---- 6. Worn display entries (desktop outfit panel) ----
// Live worn map wins when non-empty: sorted by code, (slot
// label, name or slot label, isBomLayer). Otherwise fall back
// to inventory items of assetType 5/13 in given order, slot
// label from the raw flags wearable type or "Body Part" /
// "Clothing", name as-is, BoM flag from that raw type.
struct WornDisplayEntry {
    std::string slotLabel;
    std::string name;
    bool bomLayer = false;
};
inline std::vector<WornDisplayEntry> wornDisplayEntries(
    const std::vector<WornWearable>& worn,
    const std::vector<InventoryItem>& fallbackItems) {
    std::vector<WornDisplayEntry> out;
    if (!worn.empty()) {
        std::vector<WornWearable> sorted = worn;
        std::stable_sort(
            sorted.begin(), sorted.end(),
            [](const WornWearable& a, const WornWearable& b) {
                return wearableCode(a.wearableType) <
                       wearableCode(b.wearableType);
            });
        for (const auto& w : sorted) {
            out.push_back({wearableLabel(w.wearableType),
                           ascii::isBlank(w.name)
                               ? wearableLabel(w.wearableType)
                               : w.name,
                           isBomLayer(w.wearableType)});
        }
        return out;
    }
    for (const auto& item : fallbackItems) {
        if (item.assetType != kAssetClothing &&
            item.assetType != kAssetBodyPart)
            continue;
        const auto wt = item.wearableType();
        out.push_back({wt ? wearableLabel(*wt)
                          : (item.assetType == kAssetBodyPart
                                 ? "Body Part"
                                 : "Clothing"),
                       item.name, wt && isBomLayer(*wt)});
    }
    return out;
}

// ---- Self-test vectors (host-compiled; not app-wired) ----
inline int runAgentWearablesFoundationPolicySelfTest() {
    int failures = 0;
    auto check = [&failures](bool ok) {
        if (!ok) ++failures;
    };
    auto worn = [](WearableType t, const std::string& item,
                   const std::string& asset = "",
                   const std::string& name = "") {
        WornWearable w;
        w.wearableType = t;
        w.itemId = item;
        w.assetId = asset;
        w.name = name;
        return w;
    };
    auto item = [](const std::string& id, std::int32_t assetType,
                   std::int32_t invType = 0,
                   const std::string& name = "",
                   std::optional<std::string> assetId = std::nullopt,
                   std::int32_t flags = 0) {
        InventoryItem it;
        it.id = id;
        it.assetType = assetType;
        it.invType = invType;
        it.name = name;
        it.assetId = assetId;
        it.flags = flags;
        return it;
    };

    // 1. Wire model.
    check(kMsgAgentWearablesRequest == 381 &&
          kMsgAgentWearablesUpdate == 382 &&
          kMsgAgentIsNowWearing == 383);
    std::vector<WornWearable> many(
        300, worn(WearableType::Shirt, "i", "a"));
    check(encodeWearables(many).size() == 255);
    auto enc = encodeWearables(
        {worn(WearableType::Alpha, "i1", "a1")});
    check(enc.size() == 1 && enc[0].typeCode == 13 &&
          enc[0].itemId == "i1" && enc[0].assetId == "a1");
    auto dec = decodeWearables({{"i1", "a1", 4},
                                {"i2", "a2", 99},
                                {"i3", "a3", 0}});
    check(dec.size() == 2 &&
          dec[0].wearableType == WearableType::Shirt &&
          dec[1].wearableType == WearableType::Shape &&
          dec[0].name.empty());

    // 2. Inbound application.
    Inventory inv;
    inv.items = {item("i1", 5, 18, "Blue Shirt"),
                 item("i2", 5, 18, "")};
    std::vector<WornWearable> current = {
        worn(WearableType::Pants, "old", "ao", "Old Pants"),
        worn(WearableType::Shirt, "i9", "a9", "Kept Name")};
    auto foreign = applyInboundWearables(
        current, inv, "someone-else", "me", 10, 3,
        {worn(WearableType::Shirt, "i1", "a1")});
    check(!foreign.applied && foreign.worn.size() == 2 &&
          foreign.nextSerial == 3);
    auto in = applyInboundWearables(
        current, inv, "", "me", 10, 3,
        {worn(WearableType::Shirt, "i1", "a1"),
         worn(WearableType::Pants, "", "ax"),   // NULL item skipped
         worn(WearableType::Shirt, "i2", "a2"), // dup slot, last wins
         worn(WearableType::Shoes, "i3", "a3", "  ")});
    check(in.applied && in.nextSerial == 11);
    check(in.worn.size() == 2); // pants slot gone: map replaced
    check(in.worn[0].wearableType == WearableType::Shirt &&
          in.worn[0].itemId == "i2" && in.worn[0].name.empty());
    check(in.worn[1].name == "Shoes"); // label fallback
    auto kept = applyInboundWearables(
        current, inv, "me", "me", 1, 7,
        {worn(WearableType::Shirt, "i9", "a9")});
    check(kept.nextSerial == 7); // serial never goes backwards
    check(kept.worn.size() == 1 && kept.worn[0].name == "Kept Name");
    auto named = applyInboundWearables(
        current, inv, "me", "me", 2, 7,
        {worn(WearableType::Shirt, "i1", "a1", "Wire Name")});
    check(named.worn[0].name == "Wire Name");

    // 3. Transmit / request / appearance.
    auto noCircuit = planTransmit(
        false, {worn(WearableType::Shirt, "i1")}, 5);
    check(!noCircuit.send && noCircuit.nextSerial == 5);
    auto tx = planTransmit(
        true,
        {worn(WearableType::Pants, "i2", "a2"),
         worn(WearableType::Shape, "i1", "a1")},
        5);
    check(tx.send && tx.serialUsed == 5 && tx.nextSerial == 6);
    check(tx.updateEntries.size() == 2 &&
          tx.updateEntries[0].typeCode == 0 &&
          tx.updateEntries[1].typeCode == 5);
    check(tx.isNowWearing.size() == 2 &&
          tx.isNowWearing[0].first == "i1" &&
          tx.isNowWearing[1].second == 5);
    check(shouldRequestWearablesOnConnect(true, false));
    check(!shouldRequestWearablesOnConnect(true, true));
    check(!shouldRequestWearablesOnConnect(false, false));
    check(appearanceParamsChoice(true, true, true) ==
          AppearanceParams::Existing);
    check(appearanceParamsChoice(true, true, false) ==
          AppearanceParams::Default);
    check(appearanceParamsChoice(false, true, true) ==
          AppearanceParams::None);
    check(appearanceParamsChoice(true, false, true) ==
          AppearanceParams::None);

    // 4. syncCofAddItems planning.
    std::vector<InventoryItem> cof = {
        item("link-old", kAssetLink, 18, "Old", "replaced-1"),
        item("direct", kAssetClothing, 18, "Direct"),
        item("folder-link", kAssetLinkFolder, 8, "Base", "folder-0"),
        item("link-keep", kAssetLink, 18, "Keep", "keep-1")};
    auto plan = planSyncCofAdd(
        "cof", cof, cof,
        {item("new-1", kAssetClothing, 0, "New Shirt", "asset-1", 4),
         item("keep-1", kAssetClothing, 0, "Keep"),
         item("direct", kAssetClothing, 0, "Direct"),
         item("obj-1", kAssetObject, 6, "Hat", "asset-2"),
         item("new-1", kAssetClothing, 0, "New Shirt", "asset-1", 4)},
        {"replaced-1"},
        std::make_pair(std::string("folder-1"),
                       std::string("My Outfit")));
    check(!plan.noop);
    check(plan.staleReplacedLinkIds.size() == 1 &&
          plan.staleReplacedLinkIds[0] == "link-old");
    // new-1 twice (pre-loop snapshot quirk) + obj-1; keep/direct skip.
    check(plan.links.size() == 3);
    check(plan.links[0].assetType == kAssetLink &&
          plan.links[0].invType == 18 &&
          plan.links[0].parentId == "cof" &&
          plan.links[0].assetId == "new-1" &&
          plan.links[0].flags == 4);
    check(plan.links[1].targetId == "obj-1" &&
          plan.links[1].invType == 6); // non-wearable keeps invType
    check(plan.oldFolderLinkIds.size() == 1 &&
          plan.oldFolderLinkIds[0] == "folder-link");
    check(plan.baseFolderLink &&
          plan.baseFolderLink->assetType == kAssetLinkFolder &&
          plan.baseFolderLink->invType == 8 &&
          plan.baseFolderLink->targetId == "folder-1" &&
          plan.baseFolderLink->description.empty() &&
          plan.baseFolderLink->flags == 0);
    check(planSyncCofAdd("", cof, cof, {}, {}, std::nullopt).noop);
    auto removed = applyLocalCofRemoval(cof, {"link-old", "direct"});
    check(removed.size() == 2 && removed[0].id == "folder-link");
    check(applyLocalCofRemoval(cof, {}).size() == cof.size());

    // 5. RLVa gates.
    RlvaRestrictions none;
    check(canAddOutfit(none) && canRemoveOutfit(none) &&
          canModifyOutfit(none));
    RlvaRestrictions addShirt = {{"addoutfit", "shirt"}};
    check(canAddOutfit(addShirt));
    check(!canAddOutfit(addShirt, "shirt"));
    check(canAddOutfit(addShirt, "pants"));
    check(canModifyOutfit(addShirt)); // qualified only
    RlvaRestrictions remAll = {{"remoutfit", ""}};
    check(!canRemoveOutfit(remAll) &&
          !canRemoveOutfit(remAll, "shirt"));
    check(!canModifyOutfit(remAll));
    check(wearSlotAllowed(none, WearableType::Shirt, true));
    check(!wearSlotAllowed(addShirt, WearableType::Shirt, false));
    RlvaRestrictions remShirt = {{"remoutfit", "shirt"}};
    check(wearSlotAllowed(remShirt, WearableType::Shirt, false));
    check(!wearSlotAllowed(remShirt, WearableType::Shirt, true));
    check(takeOffGate(none, WearableType::Shape, true) ==
          TakeOffGate::RefuseMandatoryBodyPart);
    check(takeOffGate(remShirt, WearableType::Shirt, true) ==
          TakeOffGate::RefuseRlva);
    check(takeOffGate(none, WearableType::Shirt, false) ==
          TakeOffGate::NotWorn);
    check(takeOffGate(none, WearableType::Shirt, true) ==
          TakeOffGate::Allow);
    check(mandatoryBodyPartNotice(WearableType::Skin) ==
          "Cannot remove required body part (Skin) without a "
          "replacement");
    check(removeRestrictedNotice(WearableType::Shirt) ==
          "Removing Shirt is restricted by RLVa");
    check(outfitRestrictedNotice() ==
          "Outfit changes are restricted by RLVa");
    check(wearOutfitFolderAllowed(remAll, false));
    check(!wearOutfitFolderAllowed(remAll, true));
    RlvaRestrictions addAll = {{"addoutfit", ""}};
    check(attachInventoryRoute(addAll, kAssetClothing) ==
          AttachRoute59::WearItem); // wear gate applies inside
    check(attachInventoryRoute(addAll, kAssetObject) ==
          AttachRoute59::RefuseRlva);
    check(attachInventoryRoute(none, kAssetObject) ==
          AttachRoute59::RezAttachment);
    check(wearItemRoute(true, kAssetClothing) == WearItemRoute::Wear);
    check(wearItemRoute(false, kAssetMesh) ==
          WearItemRoute::AttachObject);
    check(wearItemRoute(false, 7) == WearItemRoute::Refuse);
    check(takeOffItemRoute(true, false, std::nullopt, none) ==
          TakeOffItemRoute::DelegateToSlot);
    check(takeOffItemRoute(false, true, WearableType::Shirt, none) ==
          TakeOffItemRoute::RemoveCofLinkOnly);
    check(takeOffItemRoute(false, true, WearableType::Hair, none) ==
          TakeOffItemRoute::RefuseMandatoryBodyPart);
    check(takeOffItemRoute(false, true, WearableType::Shirt,
                           remShirt) == TakeOffItemRoute::RefuseRlva);
    check(takeOffItemRoute(false, false, std::nullopt, none) ==
          TakeOffItemRoute::NotFound);
    check(takeOffItemRoute(false, true, std::nullopt, none) ==
          TakeOffItemRoute::NotFound);

    // 6. Display entries.
    auto disp = wornDisplayEntries(
        {worn(WearableType::Alpha, "i2", "a2", ""),
         worn(WearableType::Shirt, "i1", "a1", "Blue Shirt")},
        {item("x", kAssetObject, 6, "Ignored")});
    check(disp.size() == 2 && disp[0].slotLabel == "Shirt" &&
          disp[0].name == "Blue Shirt" && !disp[0].bomLayer);
    check(disp[1].slotLabel == "Alpha Mask" &&
          disp[1].name == "Alpha Mask" && disp[1].bomLayer);
    auto fallback = wornDisplayEntries(
        {},
        {item("b", kAssetBodyPart, 0, "My Shape", std::nullopt, 0),
         item("c", kAssetClothing, 0, "Mystery", std::nullopt, 99),
         item("o", kAssetObject, 6, "Hat")});
    check(fallback.size() == 2 && fallback[0].slotLabel == "Shape" &&
          fallback[1].slotLabel == "Clothing" &&
          fallback[1].name == "Mystery");

    return failures;
}

} // namespace linkpoint::wearables_foundation
