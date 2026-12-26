// AgentWearablesCofSyncPolicy.h — Windows mirror of Android
// 16c129fb (PR #69, merged 2026-12-10) "Wire AgentWearablesUpdate
// and Current Outfit Folder sync": ViewerSession.kt +110/-50,
// AisClient.kt +38, InventoryRepository.kt +13,
// UdpInventoryDataSource.kt +30, Models.kt +11/-1, Messages.kt
// +3/-2. Mirror cycle 422. PR #59 carried the same title and
// merged earlier the same day (head ed023207, base e66ea600);
// PR #69 (head e9a431ae, base d5c1e82b) is the later landing on
// the post-PR78 tree, so this header pins the 16c129fb delta —
// the state Android main actually carries. The ThemedToolChrome
// disabled-chip colour tweak in the same merge is Android UI
// chrome, not mirrored. Builds on WearableResolutionPolicy.h
// (cycles 420/421) for types; nothing there is redefined.
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP. The WinUI shell has no live outfit/appearance surface
// yet, so this pins the contract for the desktop shell
// (mouse/keyboard, multi-window) to bind when that surface lands:
//   1. AgentWearablesUpdate wire decode guards (Messages.kt).
//   2. wearableSerial lifecycle: starts/resets at 1.
//   3. resolveLinkedItem target synthesis for unloaded links.
//   4. createLink routing: AIS-first, UDP LinkInventoryItem
//      fallback (repository withFallback semantics).
//   5. COF sync serialization (cofSyncMutex discipline).
//   6. detachInventoryItem worn/COF-link routing; removeWearable
//      alias; save-outfit worn-wearable link completion.
//   7. Mandatory body parts = SHAPE/SKIN/HAIR/EYES exactly
//      (Models.kt isMandatoryBodyPart; WornWearable delegates to
//      it, no longer "any body part" — same set today because
//      body parts are codes 0..3, pinned so a future body-part
//      code does not silently become mandatory).
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run. No live wiring is claimed.
#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "WearableResolutionPolicy.h"

namespace linkpoint::cof_sync {

using wearable_resolution::Inventory;
using wearable_resolution::InventoryItem;
using wearable_resolution::isBodyPart;
using wearable_resolution::kAssetBodyPart;
using wearable_resolution::kAssetClothing;
using wearable_resolution::kAssetLink;
using wearable_resolution::kAssetObject;
using wearable_resolution::wearableLabel;
using wearable_resolution::WearableType;
using wearable_resolution::wearableTypeFromCode;
using wearable_resolution::WornWearable;

// ---- 1. AgentWearablesUpdate decode guards (Messages.kt) ----
// Body after agentId+sessionId (16+16 bytes) and serial u32:
// count u8, then count entries of itemId(16)+assetId(16)+type u8
// = 33 bytes each. PR69 guards: a missing count byte decodes as
// count 0 (not a crash), and decoding stops before any entry
// with fewer than 33 bytes remaining (truncated tail dropped,
// complete prefix kept). Entry order and type codes are as sent.
inline constexpr std::size_t kWearableEntryBytes = 33;

inline std::size_t decodedWearableCount(std::size_t remainingAfterSerial,
                                        std::int32_t countByte) {
    if (remainingAfterSerial < 1) return 0; // no count byte
    std::size_t remaining = remainingAfterSerial - 1;
    std::size_t n = 0;
    for (std::int32_t i = 0; i < countByte; ++i) {
        if (remaining < kWearableEntryBytes) break;
        remaining -= kWearableEntryBytes;
        ++n;
    }
    return n;
}

// ---- 2. wearableSerial lifecycle ----
// AtomicLong(1) at construction; PR69 resets it to 1 both on the
// login reset path and on disconnect, alongside clearing
// wornWearables and wearablesSyncedFromServer. A new session
// therefore restarts AgentWearablesUpdate serials at 1.
inline constexpr std::int64_t kWearableSerialInitial = 1;
inline std::int64_t wearableSerialAfterReset() {
    return kWearableSerialInitial;
}

// ---- 3. resolveLinkedItem synthesis (ViewerSession.kt) ----
// Non-link, or link with no target id: unchanged. Loaded target:
// the target item. Unloaded target: a synthesized copy of the
// LINK entry with id = targetId, assetType inferred from the
// link's invType (18 -> 13 when flags code is a body part —
// code 0 SHAPE counts here, unlike effectiveAssetType's non-zero
// guard — else 5; 6 -> 6; anything else keeps 24), and assetId =
// the worn wearable's assetId for that target when known, else
// none. Name/flags/etc. stay the link entry's.
inline InventoryItem resolveLinkedItem(
    const Inventory& inv, const InventoryItem& item,
    const std::vector<WornWearable>& worn) {
    if (item.assetType != kAssetLink) return item;
    if (!item.assetId) return item;
    const std::string targetId = *item.assetId;
    if (const InventoryItem* loaded = inv.findItem(targetId))
        return *loaded;
    InventoryItem out = item;
    out.id = targetId;
    if (item.invType == 18) {
        const auto wt = wearableTypeFromCode(item.flags & 0xFF);
        out.assetType = (wt && isBodyPart(*wt)) ? kAssetBodyPart
                                                : kAssetClothing;
    } else if (item.invType == 6) {
        out.assetType = kAssetObject;
    } else {
        out.assetType = item.assetType;
    }
    out.assetId = std::nullopt;
    for (const auto& w : worn) {
        if (w.itemId == targetId) {
            out.assetId = w.assetId;
            break;
        }
    }
    return out;
}

// ---- 4. createLink routing ----
// ViewerSession.createInventoryLink now goes through
// InventoryRepository.createLink (defaults assetType 24 AT_LINK,
// invType 18): AIS first when a client exists, UDP
// LinkInventoryItem fallback ONLY on AisCapabilityUnavailable or
// HTTP 405/501; any other AIS HTTP error propagates (session
// catches all exceptions from the repository call and falls back
// to a random UUID — modelled as nullopt here). AIS wire shape:
// POST {base}/category/{folderId}, JSON
// {"links":[{"linked_id","type","inv_type","name","desc"}]}
// (PR69 drops the old 254-char name/desc truncation), returned
// id extracted from the response, defaulting to targetId. UDP
// path logs, sends via the packet sender when present, and
// returns targetId. Session parses the returned string as UUID;
// unparseable/missing -> random UUID (nullopt here).
enum class CreateLinkRoute { Ais,
                             UdpFallback,
                             PropagateError };

inline CreateLinkRoute createLinkRoute(bool aisClientPresent,
                                       bool capabilityUnavailable,
                                       std::int32_t aisHttpStatus) {
    if (!aisClientPresent) return CreateLinkRoute::UdpFallback;
    if (capabilityUnavailable) return CreateLinkRoute::UdpFallback;
    if (aisHttpStatus == 405 || aisHttpStatus == 501)
        return CreateLinkRoute::UdpFallback;
    if (aisHttpStatus != 0) return CreateLinkRoute::PropagateError;
    return CreateLinkRoute::Ais;
}

inline std::string udpLinkOperationLog(const std::string& folderId,
                                       const std::string& targetId,
                                       std::int32_t assetType,
                                       std::int32_t invType,
                                       const std::string& name) {
    return "UDP:LinkInventoryItem(folderId=" + folderId +
           ", targetId=" + targetId +
           ", assetType=" + std::to_string(assetType) +
           ", invType=" + std::to_string(invType) + ", name=" + name + ")";
}

// ---- 5. COF sync serialization (cofSyncMutex) ----
// One mutex serializes every COF mutation: syncCofLinks holds it
// for the whole operation and calls the *Locked removal helper
// inside (no re-entry); standalone removeCofLinkItems takes it
// (empty list returns before locking); takeOffWearable computes
// its stale-link set INSIDE the lock from live inventory (not
// before); detachInventoryItem's stale removal goes through the
// locking entry point. Desktop binding: one std::mutex /
// WinRT slim lock per session, same discipline — never call the
// locking entry point while already holding it.
enum class CofLockDiscipline {
    WholeOperationLocked,  // syncCofLinks
    LockingEntryPoint,     // removeCofLinkItems (non-empty)
    NoOpBeforeLock,        // removeCofLinkItems (empty)
    ComputeStaleInsideLock // takeOffWearable
};

inline CofLockDiscipline removeCofLinksDiscipline(std::size_t linkCount) {
    return linkCount == 0 ? CofLockDiscipline::NoOpBeforeLock
                          : CofLockDiscipline::LockingEntryPoint;
}

// Stale COF links for a removed worn item (takeOffWearable):
// entry id == itemId, or AT_LINK entry pointing at itemId.
inline std::vector<std::string> staleCofLinkIds(
    const std::vector<InventoryItem>& cofEntries,
    const std::string& itemId) {
    std::vector<std::string> out;
    for (const auto& e : cofEntries) {
        if (e.id == itemId ||
            (e.assetType == kAssetLink && e.assetId &&
             *e.assetId == itemId))
            out.push_back(e.id);
    }
    return out;
}

// ---- 6. detach routing / alias / save-outfit completion ----
// detachInventoryItem(itemId): FIRST, if the item is a worn
// wearable — directly, or via a COF entry whose assetId is a
// worn item — route to takeOffWearable(that slot); this precedes
// the RLVa @detach check. Otherwise RLVa gate, then detach the
// COF AT_LINK's target id (else itemId itself) via
// DetachAttachmentIntoInv, then remove stale COF links matching
// id==itemId, id==targetId, or AT_LINK assetId==targetId.
// removeWearable(type) is a plain alias of takeOffWearable.
enum class DetachRoute {
    TakeOffWearable,
    RefuseRlvaDetach,
    DetachAttachment
};

struct DetachPlan {
    DetachRoute route = DetachRoute::DetachAttachment;
    std::optional<WearableType> slot; // for TakeOffWearable
    std::string detachTargetId;       // for DetachAttachment
    std::vector<std::string> staleLinkIds;
};

inline DetachPlan planDetach(const std::vector<WornWearable>& worn,
                             const std::vector<InventoryItem>& cofEntries,
                             const std::string& itemId,
                             bool rlvaCanDetach) {
    DetachPlan plan;
    const WornWearable* match = nullptr;
    for (const auto& w : worn)
        if (w.itemId == itemId) match = &w;
    if (!match) {
        for (const auto& e : cofEntries) {
            if (e.id == itemId && e.assetId) {
                for (const auto& w : worn)
                    if (w.itemId == *e.assetId) match = &w;
            }
        }
    }
    if (match) {
        plan.route = DetachRoute::TakeOffWearable;
        plan.slot = match->wearableType;
        return plan;
    }
    if (!rlvaCanDetach) {
        plan.route = DetachRoute::RefuseRlvaDetach;
        return plan;
    }
    plan.route = DetachRoute::DetachAttachment;
    plan.detachTargetId = itemId;
    for (const auto& e : cofEntries) {
        if (e.id == itemId && e.assetType == kAssetLink && e.assetId)
            plan.detachTargetId = *e.assetId;
    }
    for (const auto& e : cofEntries) {
        if (e.id == itemId || e.id == plan.detachTargetId ||
            (e.assetType == kAssetLink && e.assetId &&
             *e.assetId == plan.detachTargetId))
            plan.staleLinkIds.push_back(e.id);
    }
    return plan;
}

// Save-outfit completion: after linking the outfit's items, every
// worn wearable not already linked gets an AT_LINK (24) /
// invType 18 link into the new folder; NULL_UUID itemIds are
// skipped; dedupe is by target id against everything already
// linked; link name = worn name, or the slot label when blank.
struct SaveOutfitLink {
    std::string targetId;
    std::int32_t assetType = kAssetLink;
    std::int32_t invType = 18;
    std::string name;
};

inline std::vector<SaveOutfitLink> saveOutfitWornLinks(
    const std::vector<WornWearable>& worn,
    std::vector<std::string> alreadyLinkedTargetIds) {
    std::vector<SaveOutfitLink> out;
    for (const auto& w : worn) {
        if (w.itemId.empty()) continue; // NULL_UUID
        bool seen = false;
        for (const auto& id : alreadyLinkedTargetIds)
            if (id == w.itemId) seen = true;
        if (seen) continue;
        alreadyLinkedTargetIds.push_back(w.itemId);
        SaveOutfitLink link;
        link.targetId = w.itemId;
        link.name = w.name.empty() ? wearableLabel(w.wearableType)
                                   : w.name;
        out.push_back(link);
    }
    return out;
}

// ---- 7. Mandatory body parts (Models.kt) ----
inline bool isMandatoryBodyPart(WearableType t) {
    return t == WearableType::Shape || t == WearableType::Skin ||
           t == WearableType::Hair || t == WearableType::Eyes;
}
// RLVa slot name: WearableType.rlvaName == lowercase enum name;
// identical to wearableLayerName in the 420 header.
inline std::string rlvaName(WearableType t) {
    return wearable_resolution::wearableLayerName(t);
}

// ---- Self-test vectors (host-compiled; not app-wired) ----
inline int runAgentWearablesCofSyncPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) {
        if (!ok) ++failures;
    };
    // Wire guards.
    check(decodedWearableCount(0, 0) == 0);
    check(decodedWearableCount(1, 0) == 0);
    check(decodedWearableCount(1 + 66, 2) == 2);
    check(decodedWearableCount(1 + 66, 5) == 2); // truncated tail
    check(decodedWearableCount(1 + 32, 1) == 0); // partial entry
    check(decodedWearableCount(1 + 33, 1) == 1);
    check(wearableSerialAfterReset() == 1);
    // resolveLinkedItem synthesis.
    Inventory inv;
    InventoryItem loaded;
    loaded.id = "t-loaded";
    loaded.assetType = kAssetClothing;
    inv.items.push_back(loaded);
    InventoryItem link;
    link.id = "link1";
    link.assetType = kAssetLink;
    link.invType = 18;
    link.flags = 0; // SHAPE code
    link.assetId = std::string("t-shape");
    link.name = "Shape link";
    std::vector<WornWearable> worn;
    WornWearable shape;
    shape.wearableType = WearableType::Shape;
    shape.itemId = "t-shape";
    shape.assetId = "asset-shape";
    worn.push_back(shape);
    const InventoryItem synth = resolveLinkedItem(inv, link, worn);
    check(synth.id == "t-shape");
    check(synth.assetType == kAssetBodyPart); // code 0 counts here
    check(synth.assetId && *synth.assetId == "asset-shape");
    check(synth.name == "Shape link");
    link.flags = 8; // JACKET
    link.assetId = std::string("t-jacket");
    const InventoryItem synth2 = resolveLinkedItem(inv, link, worn);
    check(synth2.assetType == kAssetClothing);
    check(!synth2.assetId);
    link.invType = 6;
    check(resolveLinkedItem(inv, link, worn).assetType == kAssetObject);
    link.invType = 99;
    check(resolveLinkedItem(inv, link, worn).assetType == kAssetLink);
    link.assetId = std::string("t-loaded");
    check(resolveLinkedItem(inv, link, worn).id == "t-loaded");
    InventoryItem plain;
    plain.id = "p";
    plain.assetType = kAssetClothing;
    check(resolveLinkedItem(inv, plain, worn).id == "p");
    link.assetId = std::nullopt;
    check(resolveLinkedItem(inv, link, worn).id == "link1");
    // createLink routing.
    check(createLinkRoute(false, false, 0) ==
          CreateLinkRoute::UdpFallback);
    check(createLinkRoute(true, true, 0) ==
          CreateLinkRoute::UdpFallback);
    check(createLinkRoute(true, false, 405) ==
          CreateLinkRoute::UdpFallback);
    check(createLinkRoute(true, false, 501) ==
          CreateLinkRoute::UdpFallback);
    check(createLinkRoute(true, false, 500) ==
          CreateLinkRoute::PropagateError);
    check(createLinkRoute(true, false, 0) == CreateLinkRoute::Ais);
    check(udpLinkOperationLog("f", "t", 24, 18, "n") ==
          "UDP:LinkInventoryItem(folderId=f, targetId=t, "
          "assetType=24, invType=18, name=n)");
    // COF lock discipline + stale set.
    check(removeCofLinksDiscipline(0) ==
          CofLockDiscipline::NoOpBeforeLock);
    check(removeCofLinksDiscipline(2) ==
          CofLockDiscipline::LockingEntryPoint);
    InventoryItem cofLink;
    cofLink.id = "cl1";
    cofLink.assetType = kAssetLink;
    cofLink.assetId = std::string("item-a");
    InventoryItem cofDirect;
    cofDirect.id = "item-a";
    cofDirect.assetType = kAssetClothing;
    InventoryItem cofOther;
    cofOther.id = "cl2";
    cofOther.assetType = kAssetLink;
    cofOther.assetId = std::string("item-b");
    const std::vector<InventoryItem> cof = {cofLink, cofDirect, cofOther};
    check(staleCofLinkIds(cof, "item-a").size() == 2);
    check(staleCofLinkIds(cof, "item-b").size() == 1);
    // Detach routing: worn direct, worn via COF, RLVa, plain.
    WornWearable jacket;
    jacket.wearableType = WearableType::Jacket;
    jacket.itemId = "item-a";
    const std::vector<WornWearable> worn2 = {jacket};
    DetachPlan p1 = planDetach(worn2, cof, "item-a", false);
    check(p1.route == DetachRoute::TakeOffWearable);
    check(p1.slot && *p1.slot == WearableType::Jacket);
    DetachPlan p2 = planDetach(worn2, cof, "cl1", false);
    check(p2.route == DetachRoute::TakeOffWearable);
    DetachPlan p3 = planDetach(worn2, cof, "cl2", false);
    check(p3.route == DetachRoute::RefuseRlvaDetach);
    DetachPlan p4 = planDetach(worn2, cof, "cl2", true);
    check(p4.route == DetachRoute::DetachAttachment);
    check(p4.detachTargetId == "item-b");
    check(p4.staleLinkIds.size() == 1);
    DetachPlan p5 = planDetach(worn2, cof, "loose", true);
    check(p5.detachTargetId == "loose");
    check(p5.staleLinkIds.empty());
    // Save-outfit worn links: dedupe, NULL skip, label fallback.
    WornWearable nullWorn;
    nullWorn.itemId = "";
    WornWearable named;
    named.wearableType = WearableType::Shirt;
    named.itemId = "shirt-1";
    named.name = "My Shirt";
    WornWearable unnamed;
    unnamed.wearableType = WearableType::Pants;
    unnamed.itemId = "pants-1";
    const auto links =
        saveOutfitWornLinks({nullWorn, named, unnamed, named},
                            {"already-1"});
    check(links.size() == 2);
    check(links[0].name == "My Shirt");
    check(links[0].assetType == 24 && links[0].invType == 18);
    check(links[1].name == "Pants");
    check(saveOutfitWornLinks({named}, {"shirt-1"}).empty());
    // Mandatory set + RLVa names.
    check(isMandatoryBodyPart(WearableType::Shape));
    check(isMandatoryBodyPart(WearableType::Skin));
    check(isMandatoryBodyPart(WearableType::Hair));
    check(isMandatoryBodyPart(WearableType::Eyes));
    check(!isMandatoryBodyPart(WearableType::Shirt));
    check(!isMandatoryBodyPart(WearableType::Tattoo));
    check(!isMandatoryBodyPart(WearableType::Universal));
    check(rlvaName(WearableType::Jacket) == "jacket");
    return failures;
}

} // namespace linkpoint::cof_sync
