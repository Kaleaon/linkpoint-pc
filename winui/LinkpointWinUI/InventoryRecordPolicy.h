// InventoryRecordPolicy.h — Windows mirror of Android
// 4c662201f22ef8ec7eb7eeae84860309bdd7b9d6 "fix(inventory):
// skip ID-less inventory records instead of failing the fetch"
// (parent d51a1c1951203e99bb7db9a1a4cc79b89e9739df), mirror
// cycle 432.
//
// Android semantics pinned from the 4c662201 diff via the PAT
// route (gh.py GET, GH_LIMIT=1000000; 3 files, +101/-17):
//  - One malformed FetchInventoryDescendents2 record used to
//    throw IOException out of the whole folder load (2.0.36
//    fatal, fingerprint 5f65089e). Now bad records are skipped
//    and counted; good items/folders still land.
//  - Folder record: not an LLSD map, or "folder_id" missing /
//    not a UUID -> skipped (its categories/items are not
//    processed or counted individually). "categories" /
//    "items" missing or not a list -> treated as empty, NOT
//    counted as skipped (previously an "incomplete listing"
//    throw).
//  - Child folder ("categories" entry): not a map, or
//    "category_id" missing / not a UUID -> skipped.
//    "parent_id" missing / not a UUID defaults to the
//    containing folder id (kept); a present parent_id that
//    differs from the containing folder -> skipped (was a
//    "wrong parent" throw).
//  - Item: not a map, or "item_id" missing / not a UUID ->
//    skipped; parent_id defaults the same way; wrong parent
//    -> skipped. Kept items are sorted by lowercased name
//    (pre-existing behaviour, unchanged).
//  - Skips aggregate across the whole response. If the count
//    is > 0, exactly ONE telemetry entry is logged (only when
//    an error-recovery manager exists; null manager = silent):
//    category "inventory", code "INVENTORY_RECORD_SKIPPED",
//    message "Skipped N malformed inventory record(s) without
//    a usable ID/parent". No per-record detail or reason
//    breakdown is recorded (gap, mirrored as-is). Telemetry is
//    emitted BEFORE the requested-folder check below, so it
//    fires even when the fetch then errors.
//  - Only a response missing the requested folder entirely
//    stays an error: if the requested folder id never lands in
//    the new-items map (absent, or its own record ID-less),
//    IOException "Inventory service did not return the
//    requested folder." A requested folder present with all
//    items skipped, or with categories/items absent, succeeds
//    as an empty folder. A response with no folder list at
//    all keeps its pre-existing throw ("Inventory service
//    returned no folder list.").
//  - Mirrored-as-is edges: a zero UUID is a UUID and is kept
//    for folder/category/item ids (no blank-ID check), but a
//    zero parent_id is a valid-but-wrong parent and skips; a
//    wrong-typed parent_id is forgiven (defaults) while a
//    wrong-typed own ID is skipped; no dedupe — a duplicate
//    folder record overwrites the earlier record's item list
//    (last wins), a duplicate category id is last-wins in the
//    folder store, duplicate items are BOTH kept. Partial-
//    record defaults are unchanged by this commit (e.g. an
//    item whose asset id is missing/zero is kept with a null
//    asset id). Missing/non-list categories/items silently
//    clear/prune on merge (see below) — gap, mirrored as-is.
//  - Still fatal (unchanged): no FetchInventoryDescendents2
//    cap, HTTP error, non-map response, absent "folders"
//    list, and the requested folder absent from the parsed
//    result — including when its own record was skipped. That
//    throw happens BEFORE the store update, so sibling
//    folders/items parsed from the same response do NOT land.
//  - Merge on success: the returned item list replaces the
//    folder's stored list, the folder is marked loaded, and
//    known child folders not returned are pruned — so a known
//    child whose record was skipped this fetch is removed.
//  - Secondary change (ViewerHost): the active-error bug
//    report title is now "[<code>] <category>" only, matching
//    ErrorRecoveryComponents; the old ": <message.take(72)>"
//    suffix split one failure into two fingerprints. The
//    message and details fields are unchanged.
//  - Android test (SessionRobustnessTest.
//    malformedInventoryRecordsAreSkippedNotFatal): root folder
//    with a good child folder + ID-less child, a good item +
//    ID-less item + wrong-parent item, plus an ID-less folder
//    record; asserts no throw, only the good item lands (name
//    + id), the good child folder lands, root is loaded, and
//    an INVENTORY_RECORD_SKIPPED telemetry entry exists. It
//    does not assert the skip count/message, wrong-parent
//    child folders, non-map records, absent categories/items,
//    the requested-folder-missing error, or the title change
//    (gaps, flagged; the vectors below pin them anyway).
//
// Pure C++ header/logic only: no WinRT, no UI, no sockets, no
// HTTP, no LLSD parser. Ids arrive here already type-checked:
// std::nullopt means "missing or not a UUID" exactly as
// Android's `as? UUID` cast yields null. Desktop translation,
// not an Android copy: on Windows this policy sits beside the
// WinUI inventory surface, skipped-record telemetry goes to
// the shell diagnostics sink (never an InfoBar — the fetch
// succeeded), and the requested-folder-missing error is the
// only user-visible failure. The WinUI shell has no live
// inventory/session surface yet, so this pins the shared
// contract for that surface; no live wiring is claimed.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux
// only; no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <cctype>
#include <map>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::inventory_record {

inline constexpr const char* kTelemetryCategory = "inventory";
inline constexpr const char* kRecordSkippedCode =
    "INVENTORY_RECORD_SKIPPED";
inline constexpr const char* kNoFolderListError =
    "Inventory service returned no folder list.";
inline constexpr const char* kRequestedFolderMissingError =
    "Inventory service did not return the requested folder.";

// One raw child-folder ("categories") or item record, reduced
// to the fields this policy decides on. isMap=false models a
// non-map LLSD entry; id/parentId nullopt models a missing or
// non-UUID value.
struct RawRecord {
    bool isMap = true;
    std::optional<std::string> id;
    std::optional<std::string> parentId;
    std::string name;
};

// One raw folder record. categories/items nullopt models a
// missing or non-list value (treated as empty, not skipped).
struct RawFolder {
    bool isMap = true;
    std::optional<std::string> folderId;
    std::optional<std::vector<RawRecord>> categories;
    std::optional<std::vector<RawRecord>> items;
};

struct TelemetryEntry {
    std::string category;
    std::string code;
    std::string message;
};

struct FetchResult {
    bool ok = false;
    std::string error;  // set when !ok
    // folder id -> kept item names, sorted by lowercased name.
    std::map<std::string, std::vector<std::string>> itemsByFolder;
    // Kept child-folder ids, in response order; a duplicate
    // category id collapses to its last occurrence (last-wins
    // in the folder store).
    std::vector<std::string> childFolderIds;
    // True only when the store update may land. On the
    // requested-folder-missing error the throw precedes the
    // store update: parsed siblings do NOT land, so callers
    // must discard itemsByFolder/childFolderIds when false.
    bool storeUpdateApplied = false;
    int skippedRecords = 0;
    // Present only when skippedRecords > 0 AND a telemetry sink
    // exists. Emitted before the requested-folder check, so it
    // can accompany an error result.
    std::optional<TelemetryEntry> telemetry;
};

inline std::string lowercased(const std::string& s) {
    std::string out = s;
    std::transform(out.begin(), out.end(), out.begin(),
                   [](unsigned char c) {
                       return static_cast<char>(std::tolower(c));
                   });
    return out;
}

// Evaluate one FetchInventoryDescendents2 response.
// hasFolderList=false models a response with no usable
// "folders" list (pre-existing throw, unchanged by 4c662201).
// hasTelemetrySink models a non-null error-recovery manager.
inline FetchResult evaluateFetch(const std::string& requestedFolderId,
                                 bool hasFolderList,
                                 const std::vector<RawFolder>& folders,
                                 bool hasTelemetrySink) {
    FetchResult result;
    if (!hasFolderList) {
        result.error = kNoFolderListError;
        return result;
    }
    for (const RawFolder& folder : folders) {
        if (!folder.isMap || !folder.folderId.has_value()) {
            ++result.skippedRecords;
            continue;
        }
        const std::string& fid = *folder.folderId;
        const std::vector<RawRecord> categories =
            folder.categories.value_or(std::vector<RawRecord>{});
        const std::vector<RawRecord> items =
            folder.items.value_or(std::vector<RawRecord>{});
        for (const RawRecord& category : categories) {
            if (!category.isMap || !category.id.has_value()) {
                ++result.skippedRecords;
                continue;
            }
            const std::string parent =
                category.parentId.value_or(fid);
            if (parent != fid) {
                ++result.skippedRecords;
                continue;
            }
            auto dup = std::find(result.childFolderIds.begin(),
                                 result.childFolderIds.end(),
                                 *category.id);
            if (dup != result.childFolderIds.end()) {
                result.childFolderIds.erase(dup);
            }
            result.childFolderIds.push_back(*category.id);
        }
        std::vector<std::string> keptNames;
        for (const RawRecord& item : items) {
            if (!item.isMap || !item.id.has_value()) {
                ++result.skippedRecords;
                continue;
            }
            const std::string parent = item.parentId.value_or(fid);
            if (parent != fid) {
                ++result.skippedRecords;
                continue;
            }
            keptNames.push_back(item.name);
        }
        std::sort(keptNames.begin(), keptNames.end(),
                  [](const std::string& a, const std::string& b) {
                      return lowercased(a) < lowercased(b);
                  });
        // Duplicate folder record: last item list wins.
        result.itemsByFolder[fid] = keptNames;
    }
    if (result.skippedRecords > 0 && hasTelemetrySink) {
        result.telemetry = TelemetryEntry{
            kTelemetryCategory, kRecordSkippedCode,
            "Skipped " + std::to_string(result.skippedRecords) +
                " malformed inventory record(s) without a usable "
                "ID/parent"};
    }
    if (result.itemsByFolder.find(requestedFolderId) ==
        result.itemsByFolder.end()) {
        result.error = kRequestedFolderMissingError;
        return result;
    }
    result.ok = true;
    result.storeUpdateApplied = true;
    return result;
}

// Merge decision for a successful fetch of one folder: its
// item list is replaced, it is marked loaded, and known child
// folders not returned are pruned (a skipped known child is
// therefore removed). A failed fetch merges nothing.
struct MergeDecision {
    bool replaceItems = false;
    bool markLoaded = false;
    std::vector<std::string> prunedChildIds;
};

inline MergeDecision mergeDecision(
    const FetchResult& result,
    const std::vector<std::string>& knownChildIds) {
    MergeDecision decision;
    if (!result.ok || !result.storeUpdateApplied) return decision;
    decision.replaceItems = true;
    decision.markLoaded = true;
    for (const std::string& known : knownChildIds) {
        if (std::find(result.childFolderIds.begin(),
                      result.childFolderIds.end(),
                      known) == result.childFolderIds.end()) {
            decision.prunedChildIds.push_back(known);
        }
    }
    return decision;
}

// Active-error bug-report title: code + category only. The
// message travels in its own field; putting any of it in the
// title splits one failure into multiple fingerprints.
inline std::string activeErrorBugReportTitle(const std::string& code,
                                             const std::string& category) {
    return "[" + code + "] " + category;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult inventoryRecordSelfTest() {
    SelfTestResult r;
    auto check = [&r](bool cond) {
        ++r.checks;
        if (!cond) ++r.failures;
    };
    const std::string root = "00000000-0000-4000-8000-000000000001";
    const std::string goodItem = "10000000-0000-4000-8000-000000000001";
    const std::string goodChild = "00000000-0000-4000-8000-0000000000aa";

    // Android test vector: good child + ID-less child; good
    // item + ID-less item + wrong-parent item; ID-less folder.
    RawFolder rootFolder;
    rootFolder.folderId = root;
    rootFolder.categories = std::vector<RawRecord>{
        RawRecord{true, goodChild, root, "Good Folder"},
        RawRecord{true, std::nullopt, root, "No ID Folder"},
    };
    rootFolder.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "Good Item"},
        RawRecord{true, std::nullopt, root, "No ID Item"},
        RawRecord{true, "20000000-0000-4000-8000-000000000001",
                  "30000000-0000-4000-8000-000000000001",
                  "Wrong Parent Item"},
    };
    RawFolder idlessFolder;
    idlessFolder.categories = std::vector<RawRecord>{};
    idlessFolder.items = std::vector<RawRecord>{};
    FetchResult res = evaluateFetch(
        root, true, {rootFolder, idlessFolder}, true);
    check(res.ok);
    check(res.error.empty());
    check(res.itemsByFolder[root] ==
          std::vector<std::string>{"Good Item"});
    check(res.childFolderIds ==
          std::vector<std::string>{goodChild});
    check(res.skippedRecords == 4);
    check(res.telemetry.has_value());
    check(res.telemetry->category == kTelemetryCategory);
    check(res.telemetry->code == kRecordSkippedCode);
    check(res.telemetry->message ==
          "Skipped 4 malformed inventory record(s) without a "
          "usable ID/parent");

    // No telemetry sink (null recovery manager): skips are
    // silent, fetch still succeeds.
    FetchResult silent = evaluateFetch(
        root, true, {rootFolder, idlessFolder}, false);
    check(silent.ok);
    check(silent.skippedRecords == 4);
    check(!silent.telemetry.has_value());

    // Clean response: nothing skipped, no telemetry.
    RawFolder clean;
    clean.folderId = root;
    clean.categories = std::vector<RawRecord>{};
    clean.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "Only Item"}};
    FetchResult cleanRes = evaluateFetch(root, true, {clean}, true);
    check(cleanRes.ok);
    check(cleanRes.skippedRecords == 0);
    check(!cleanRes.telemetry.has_value());

    // Non-map records at every level are skipped, not fatal.
    RawFolder nonMaps;
    nonMaps.folderId = root;
    nonMaps.categories = std::vector<RawRecord>{
        RawRecord{false, goodChild, root, "Non-map child"}};
    nonMaps.items = std::vector<RawRecord>{
        RawRecord{false, goodItem, root, "Non-map item"}};
    RawFolder nonMapFolder;
    nonMapFolder.isMap = false;
    nonMapFolder.folderId = "40000000-0000-4000-8000-000000000001";
    FetchResult nm = evaluateFetch(
        root, true, {nonMaps, nonMapFolder}, true);
    check(nm.ok);
    check(nm.skippedRecords == 3);
    check(nm.itemsByFolder[root].empty());
    check(nm.childFolderIds.empty());

    // Missing / non-list categories+items: empty, not skipped,
    // requested folder still succeeds as an empty folder.
    RawFolder bare;
    bare.folderId = root;
    FetchResult bareRes = evaluateFetch(root, true, {bare}, true);
    check(bareRes.ok);
    check(bareRes.skippedRecords == 0);
    check(bareRes.itemsByFolder[root].empty());

    // Wrong-parent child folder skipped; missing parent_id
    // defaults to the containing folder for both kinds.
    RawFolder parents;
    parents.folderId = root;
    parents.categories = std::vector<RawRecord>{
        RawRecord{true, goodChild,
                  "50000000-0000-4000-8000-000000000001",
                  "Wrong Parent Folder"},
        RawRecord{true, "60000000-0000-4000-8000-000000000001",
                  std::nullopt, "Default Parent Folder"},
    };
    parents.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, std::nullopt,
                  "Default Parent Item"}};
    FetchResult par = evaluateFetch(root, true, {parents}, true);
    check(par.ok);
    check(par.skippedRecords == 1);
    check(par.childFolderIds == std::vector<std::string>{
              "60000000-0000-4000-8000-000000000001"});
    check(par.itemsByFolder[root] ==
          std::vector<std::string>{"Default Parent Item"});

    // Requested folder absent entirely: still an error, and
    // telemetry for skips fires before that check.
    FetchResult missing = evaluateFetch(
        root, true, {idlessFolder}, true);
    check(!missing.ok);
    check(missing.error == kRequestedFolderMissingError);
    check(missing.skippedRecords == 1);
    check(missing.telemetry.has_value());

    // Requested folder present but a different folder was
    // asked for: error, no skips, no telemetry.
    FetchResult other = evaluateFetch(
        "70000000-0000-4000-8000-000000000001", true, {clean},
        true);
    check(!other.ok);
    check(other.error == kRequestedFolderMissingError);
    check(other.skippedRecords == 0);
    check(!other.telemetry.has_value());

    // No folder list at all: pre-existing error, unchanged.
    FetchResult noList = evaluateFetch(root, false, {}, true);
    check(!noList.ok);
    check(noList.error == kNoFolderListError);
    check(noList.skippedRecords == 0);

    // Zero UUID is a UUID: kept (no blank-ID check, as-is).
    RawFolder zero;
    zero.folderId = root;
    zero.items = std::vector<RawRecord>{RawRecord{
        true, "00000000-0000-0000-0000-000000000000", root,
        "Zero ID Item"}};
    FetchResult zeroRes = evaluateFetch(root, true, {zero}, true);
    check(zeroRes.ok);
    check(zeroRes.skippedRecords == 0);
    check(zeroRes.itemsByFolder[root] ==
          std::vector<std::string>{"Zero ID Item"});

    // Kept items sort by lowercased name.
    RawFolder sorting;
    sorting.folderId = root;
    sorting.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "banana"},
        RawRecord{true, "80000000-0000-4000-8000-000000000001",
                  root, "Apple"},
        RawRecord{true, "90000000-0000-4000-8000-000000000001",
                  root, "cherry"},
    };
    FetchResult sorted = evaluateFetch(root, true, {sorting}, true);
    check(sorted.itemsByFolder[root] ==
          (std::vector<std::string>{"Apple", "banana", "cherry"}));

    // Duplicate folder record: last item list wins, child
    // folders accumulate (mirrored as-is).
    RawFolder dupA;
    dupA.folderId = root;
    dupA.categories = std::vector<RawRecord>{
        RawRecord{true, goodChild, root, "Child A"}};
    dupA.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "First"}};
    RawFolder dupB;
    dupB.folderId = root;
    dupB.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "Second"}};
    FetchResult dup = evaluateFetch(root, true, {dupA, dupB}, true);
    check(dup.ok);
    check(dup.itemsByFolder[root] ==
          std::vector<std::string>{"Second"});
    check(dup.childFolderIds ==
          std::vector<std::string>{goodChild});

    // Store update lands only on success; siblings parsed in
    // a requested-missing response do not land.
    check(res.storeUpdateApplied);
    check(!missing.storeUpdateApplied);
    check(!noList.storeUpdateApplied);

    // Zero parent_id is valid-but-wrong: skipped (zero own id
    // above is kept).
    RawFolder zeroParent;
    zeroParent.folderId = root;
    zeroParent.items = std::vector<RawRecord>{RawRecord{
        true, goodItem, "00000000-0000-0000-0000-000000000000",
        "Zero Parent Item"}};
    FetchResult zp = evaluateFetch(root, true, {zeroParent}, true);
    check(zp.ok);
    check(zp.skippedRecords == 1);
    check(zp.itemsByFolder[root].empty());

    // No dedupe for items (both kept); duplicate category id
    // collapses last-wins to one entry.
    RawFolder dups;
    dups.folderId = root;
    dups.categories = std::vector<RawRecord>{
        RawRecord{true, goodChild, root, "Child v1"},
        RawRecord{true, goodChild, root, "Child v2"},
    };
    dups.items = std::vector<RawRecord>{
        RawRecord{true, goodItem, root, "Twin"},
        RawRecord{true, goodItem, root, "Twin"},
    };
    FetchResult dupRes = evaluateFetch(root, true, {dups}, true);
    check(dupRes.ok);
    check(dupRes.skippedRecords == 0);
    check(dupRes.childFolderIds ==
          std::vector<std::string>{goodChild});
    check(dupRes.itemsByFolder[root] ==
          (std::vector<std::string>{"Twin", "Twin"}));

    // Merge: replace + loaded + prune unreturned known
    // children (incl. a skipped known child); failure merges
    // nothing.
    MergeDecision merge = mergeDecision(
        res, {goodChild, "a0000000-0000-4000-8000-000000000001"});
    check(merge.replaceItems);
    check(merge.markLoaded);
    check(merge.prunedChildIds == std::vector<std::string>{
              "a0000000-0000-4000-8000-000000000001"});
    MergeDecision noMerge = mergeDecision(missing, {goodChild});
    check(!noMerge.replaceItems);
    check(!noMerge.markLoaded);
    check(noMerge.prunedChildIds.empty());

    // Bug-report title: code + category only, no message.
    check(activeErrorBugReportTitle("CAPS_FETCH", "caps") ==
          "[CAPS_FETCH] caps");
    check(activeErrorBugReportTitle("INVENTORY", "inventory") ==
          "[INVENTORY] inventory");

    return r;
}

}  // namespace linkpoint::inventory_record
