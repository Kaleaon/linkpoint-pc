# Mirror cycle 432 — Windows follow-up (skip ID-less inventory records)

Target: Android `4c662201f22ef8ec7eb7eeae84860309bdd7b9d6`
"fix(inventory): skip ID-less inventory records instead of
failing the fetch" (parent
`d51a1c1951203e99bb7db9a1a4cc79b89e9739df`, 3 files,
+101/-17), pinned from the actual diff via the PAT route
(gh.py GET, GH_LIMIT=1000000).

## Android semantics pinned

- One malformed FetchInventoryDescendents2 record used to throw
  IOException out of the whole folder load (2.0.36 fatal,
  fingerprint 5f65089e). Now bad records are skipped + counted;
  good items/folders still land.
- Folder record not a map, or `folder_id` missing/not a UUID:
  skipped (children not processed/counted). `categories` /
  `items` missing or non-list: treated as empty, NOT counted
  (was an "incomplete listing" throw).
- Child folder not a map, or `category_id` missing/not a UUID:
  skipped. Item not a map, or `item_id` missing/not a UUID:
  skipped. `parent_id` missing/not a UUID defaults to the
  containing folder (kept); a present wrong parent skips
  (was a throw for both kinds). Kept items sort by lowercased
  name (pre-existing).
- Skips aggregate response-wide; if > 0, exactly one telemetry
  entry (only with a recovery manager; null = silent):
  category `inventory`, code `INVENTORY_RECORD_SKIPPED`,
  message `Skipped N malformed inventory record(s) without a
  usable ID/parent`. No per-record detail/reason breakdown
  (gap, mirrored as-is). Telemetry fires BEFORE the
  requested-folder check, so it can accompany an error.
- Only a response missing the requested folder entirely stays
  an error (`Inventory service did not return the requested
  folder.`), including when its own record is ID-less. A
  present-but-empty requested folder succeeds. No folder list
  at all keeps the pre-existing throw.
- Mirrored-as-is edges: zero UUID kept for folder/category/
  item ids (no blank-ID check) but zero `parent_id` is a
  valid-but-wrong parent and skips; wrong-typed parent
  forgiven vs wrong-typed own ID skipped; no dedupe —
  duplicate folder = last item list wins, duplicate category
  id last-wins in the store, duplicate items both kept.
  Partial defaults unchanged (missing/zero asset id = item
  kept with null asset id). Missing/non-list categories/items
  silently clear/prune on merge (gap, as-is).
- Still fatal: no cap, HTTP error, non-map response, absent
  `folders`, requested folder absent from parsed result
  (incl. its own record skipped) — throw before the store
  update, so parsed siblings do not land.
- Merge on success: item list replaces, folder marked loaded,
  unreturned known children pruned (a skipped known child is
  removed).
- Secondary (ViewerHost): active-error bug-report title is
  `[<code>] <category>` only (message suffix split
  fingerprints); message/details fields unchanged.
- Android test asserts no-throw, good item/child land, root
  loaded, telemetry code exists; it does not assert the skip
  count/message, wrong-parent child, non-map records, absent
  categories/items, requested-missing error, or the title
  (gaps flagged; Windows vectors pin them anyway).

## What landed locally (not pushed)

- `winui/LinkpointWinUI/InventoryRecordPolicy.h` — header-only
  C++ contract in Windows parameters: raw-record model (ids
  pre-type-checked, nullopt = missing/non-UUID), skip/count
  evaluation, single aggregated telemetry entry, requested-
  folder / no-folder-list errors, store-update gate +
  merge/prune decision, bug-report title rule (second change
  mirrored, not just dispositioned),
  self-test.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

Desktop translation: policy sits beside the WinUI inventory
surface, skip telemetry goes to the diagnostics sink (never an
InfoBar — the fetch succeeded), requested-folder-missing is
the only user-visible failure. The WinUI shell has no live
inventory/session surface yet, so this is contract + vectors
only, honestly labelled; no live wiring is claimed.

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of
the header self-test via the fixed `sweep.py` (registration
audit retained, now 15 policy headers); `git diff --check`
clean. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile).

Catch-up: wire into the WinUI inventory/session surface when
it lands (LLSD decode feeding RawFolder/RawRecord, diagnostics
telemetry sink, bug-report title at the shell error surface),
MSVC compile; Windows push still gated on Shout-fix re-chain
onto `9637acf8` + unsigned signer gate (Windows loop owns it).
