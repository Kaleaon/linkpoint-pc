# Mirror cycle 428 — Windows follow-up (sub-chunk C: SafeListItem)

Target: Android `e2584fd5bd8072965afb53e2838e0ac2734b96fa`
"fix(viewer): issue sweep crash fixes + Lumiya-style background
session, auto-relogin, message notifications", sub-chunk C only
(#55 SafeListItem sweep + raw-ListItem ban), extracted via the PAT
route (gh.py, uppercase GET, GH_LIMIT=1000000) plus
`ui/components/SafeListItem.kt` read at that commit. Sub-chunk A
landed cycle 426, B cycle 427.

## Android semantics pinned

- Material3 `ListItemMeasurePolicy` can throw
  `IllegalArgumentException` (negative-width Constraints /
  maxWidth >= minWidth) when leading + trailing + horizontal
  padding exceed the available width (#46/#55).
- `SafeListItem` is the drop-in replacement: slots
  leading/content/trailing, measured in that order, every
  remaining width budget clamped to >= 0 before constructing
  Constraints; defaults horizontalPadding 16dp, verticalPadding
  10dp, itemSpacing 12dp, minHeight 56dp; content column is
  headline (bodyLarge) over supporting (bodyMedium,
  onSurfaceVariant) spaced 2dp; container transparent by default;
  optional `bottomContent` full-width strip below the row for
  multi-action rows (scrollable action row, so text keeps full
  width).
- e258 sweep: the remaining 26 raw rows migrated —
  InfoScreens.kt 22, OutfitsAppearanceScreen.kt 2, Root.kt 1
  (its `ListItemDefaults.colors(containerColor = Transparent)`
  dropped, SafeListItem defaults transparent), WorldAoDrawer.kt 1.
- Ban tightened in SafeListItemLayoutTest:
  `noRawMaterial3ListItemAnywhereInUi` walks every .kt under ui/,
  flags any word-boundary `ListItem(` call and any
  `import androidx.compose.material3.ListItem`, asserts none
  ("Raw Material3 ListItem found (use SafeListItem): [...]").
  Replaces the old narrower Row-in-trailingContent check. No
  exceptions.

## What landed locally (not pushed)

- `winui/LinkpointWinUI/SafeListRowPolicy.h` — header-only C++
  contract in Windows parameters. The WinUI shell has no list
  surface yet (no ListView/ListBox anywhere in winui/), so no
  live wiring is claimed; this pins what the first list surface
  must implement.
- Registered in `LinkpointWinUI.vcxproj` + `.vcxproj.filters`.

## Windows translation (not a Compose copy)

Every WinUI list row is built through one SafeListRow wrapper
(UserControl, Auto/*/Auto Grid) whose measure pass applies the
clamped slot budgets in DIPs with Android's exact defaults and
measure order (leading, then trailing, then content; budgets
never negative; bounded rows fill the offered width; height is
max(56, tallest + 2*10) clamped to the offered range; trailing
right-aligned, slots vertically centred). Multi-action rows use
the bottom strip, never a squeezed trailing slot. The ban
analogue is `scanForRawListRows()`: raw `ListViewItem`/
`ListBoxItem` use in shell sources outside the SafeListRow
wrapper files is a violation (containers themselves are fine —
only the hand-rolled row is banned, as on Android). The current
winui/ tree scans clean (zero raw items).

## Verification / status

Host g++ `-std=c++17 -Wall -Wextra -Werror` compile + run of the
header self-test (roomy row, #46/#55 overflow shape, sub-padding
width, zero/min>max constraints, absent slots, unbounded width,
height clamps, negative spec coercion, bottom strip, ban scan
incl. wrapper exemption and lookalike names); `git diff --check`
clean; scratch cleaned. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
compile).

Catch-up: build the SafeListRow UserControl + wire the ban scan
into the shell's test/sweep step when the first WinUI list
surface lands, MSVC compile; Windows push still gated on
Shout-fix re-chain onto `9637acf8` + unsigned signer gate.
