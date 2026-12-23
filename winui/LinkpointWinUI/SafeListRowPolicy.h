// SafeListRowPolicy.h — Windows mirror of Android
// e2584fd5bd8072965afb53e2838e0ac2734b96fa sub-chunk C (#55
// SafeListItem sweep + raw-ListItem source-scan ban), mirror
// cycle 428.
//
// Android semantics pinned from the e258 diff + SafeListItem.kt at
// that commit: Material3 ListItemMeasurePolicy can throw
// IllegalArgumentException (maxWidth >= minWidth / negative-width
// Constraints) when leading + trailing + horizontal padding exceed
// the available width (issues #46/#55). SafeListItem is the drop-in
// replacement whose measure policy clamps every slot's remaining
// width budget to >= 0 before constructing Constraints. e258
// migrated the remaining 26 raw rows (InfoScreens 22,
// OutfitsAppearanceScreen 2, Root 1, WorldAoDrawer 1) and tightened
// SafeListItemLayoutTest from "no ListItem with a Row in
// trailingContent" to a total ban: no raw ListItem( call and no
// `import androidx.compose.material3.ListItem` anywhere under ui/.
//
// Windows translation (WinUI parameters, no Compose copy): the
// WinUI shell has no list surface yet, so this is contract +
// vectors only, honestly labelled; no live wiring is claimed.
// When list surfaces land, every row is built through one
// SafeListRow wrapper (a UserControl whose Grid columns are
// Auto / * / Auto with the budgets below applied in its measure
// pass) instead of hand-rolled ListViewItem/ListBoxItem templates
// whose fixed leading/trailing columns can starve or overflow the
// content column at narrow window widths, large text scaling, or
// wide trailing controls. The layout arithmetic below is the
// contract that wrapper implements, in DIPs (WinUI's unit), with
// the same defaults Android pins: horizontal padding 16, vertical
// padding 10, item spacing 12, min height 56. The source-scan ban
// analogue is scanForRawListRows(): raw ListViewItem/ListBoxItem
// use outside the SafeListRow wrapper files is a violation, the
// same shape as Android's total raw-ListItem ban (no exceptions
// for "simple" rows).
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <limits>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::safe_list_row {

// Slot identifiers (Android layoutIds safe_list_leading/content/
// trailing); the WinUI wrapper names its Grid columns the same.
inline constexpr const char* kSlotLeading = "safe_list_leading";
inline constexpr const char* kSlotContent = "safe_list_content";
inline constexpr const char* kSlotTrailing = "safe_list_trailing";

// Android SafeListItem defaults, in DIPs.
inline constexpr double kDefaultHorizontalPadding = 16.0;
inline constexpr double kDefaultVerticalPadding = 10.0;
inline constexpr double kDefaultItemSpacing = 12.0;
inline constexpr double kDefaultMinHeight = 56.0;
// Content column: headline over supporting, 2 DIP apart (Android
// Arrangement.spacedBy(2.dp)); headline takes the body-large text
// style, supporting the body-medium style in the variant content
// colour; container is transparent unless the caller overrides.
inline constexpr double kContentRowSpacing = 2.0;

struct RowSpec {
    double horizontalPadding = kDefaultHorizontalPadding;
    double verticalPadding = kDefaultVerticalPadding;
    double itemSpacing = kDefaultItemSpacing;
    double minHeight = kDefaultMinHeight;
};

// Desired (intrinsic) size of one slot; nullopt = slot absent.
// Headline content is always present on Android; supporting is
// part of the content slot, bottomContent is a separate full-width
// strip below the row (see below), never a fourth column.
struct SlotSize {
    double width = 0.0;
    double height = 0.0;
};

struct RowConstraints {
    double minWidth = 0.0;
    double maxWidth = std::numeric_limits<double>::infinity();
    double minHeight = 0.0;
    double maxHeight = std::numeric_limits<double>::infinity();
};

struct RowLayout {
    // Budget each slot was measured with; never negative, never
    // NaN. Infinity only when the row width is unbounded.
    double leadingMaxWidth = 0.0;
    double trailingMaxWidth = 0.0;
    double contentMaxWidth = 0.0;
    double childMaxHeight = 0.0;
    // Measured (clamped-to-budget) slot sizes actually placed.
    SlotSize leading{};
    SlotSize content{};
    SlotSize trailing{};
    bool hasLeading = false;
    bool hasTrailing = false;
    double layoutWidth = 0.0;
    double layoutHeight = 0.0;
    // Placement, relative to the row's top-left.
    double leadingX = 0.0;
    double leadingY = 0.0;
    double contentX = 0.0;
    double contentY = 0.0;
    double trailingX = 0.0;
    double trailingY = 0.0;
};

inline double clampNonNegative(double v) {
    // Android coerceAtLeast(0) on every padding/spacing/budget;
    // NaN desired sizes are treated as 0 rather than poisoning
    // the row (WinUI measure can hand back NaN for empty slots).
    if (std::isnan(v)) return 0.0;
    return std::max(0.0, v);
}

inline double clampToBudget(double desired, double budget) {
    desired = clampNonNegative(desired);
    if (std::isinf(budget)) return desired;
    return std::min(desired, clampNonNegative(budget));
}

// The clamped slot-budget measure, in Android's exact order:
// leading first (full available width), then trailing (what
// leading + spacing left), then content (what both left). Every
// remaining budget is clamped to >= 0 — this clamp is the whole
// point; a negative budget must never reach a child measure.
inline RowLayout measureSafeListRow(const RowSpec& spec,
                                    const RowConstraints& constraints,
                                    std::optional<SlotSize> leading,
                                    SlotSize content,
                                    std::optional<SlotSize> trailing) {
    const double hPad = clampNonNegative(spec.horizontalPadding);
    const double vPad = clampNonNegative(spec.verticalPadding);
    const double spacing = clampNonNegative(spec.itemSpacing);
    const double minHeight = clampNonNegative(spec.minHeight);
    const double inf = std::numeric_limits<double>::infinity();

    RowLayout out;
    out.hasLeading = leading.has_value();
    out.hasTrailing = trailing.has_value();

    out.childMaxHeight = std::isinf(constraints.maxHeight)
                             ? inf
                             : clampNonNegative(constraints.maxHeight - vPad * 2.0);
    const double availableWidth = std::isinf(constraints.maxWidth)
                                      ? inf
                                      : clampNonNegative(constraints.maxWidth - hPad * 2.0);

    out.leadingMaxWidth = availableWidth;
    if (leading) {
        out.leading = {clampToBudget(leading->width, out.leadingMaxWidth),
                       clampToBudget(leading->height, out.childMaxHeight)};
    }
    const double leadingOccupied =
        leading ? out.leading.width + spacing : 0.0;

    out.trailingMaxWidth = std::isinf(availableWidth)
                               ? inf
                               : clampNonNegative(availableWidth - leadingOccupied);
    if (trailing) {
        out.trailing = {clampToBudget(trailing->width, out.trailingMaxWidth),
                        clampToBudget(trailing->height, out.childMaxHeight)};
    }
    const double trailingOccupied =
        trailing ? out.trailing.width + spacing : 0.0;

    out.contentMaxWidth = std::isinf(availableWidth)
                              ? inf
                              : clampNonNegative(availableWidth - leadingOccupied -
                                                 trailingOccupied);
    out.content = {clampToBudget(content.width, out.contentMaxWidth),
                   clampToBudget(content.height, out.childMaxHeight)};

    const double intrinsicTotalWidth =
        hPad * 2.0 + leadingOccupied + out.content.width + trailingOccupied;
    if (!std::isinf(constraints.maxWidth)) {
        // Bounded: fill the offered width, clamped into
        // [minWidth, maxWidth] (Android coerceIn; min>max is
        // normalised so the clamp itself can never throw).
        const double lo = std::min(constraints.minWidth, constraints.maxWidth);
        out.layoutWidth = std::clamp(constraints.maxWidth, lo,
                                     constraints.maxWidth);
    } else {
        out.layoutWidth = std::max(intrinsicTotalWidth, constraints.minWidth);
    }

    const double tallest = std::max({out.leading.height, out.content.height,
                                     out.trailing.height});
    const double desiredHeight = std::max(minHeight, tallest + vPad * 2.0);
    const double heightCap =
        std::max(constraints.maxHeight, constraints.minHeight);
    out.layoutHeight = std::clamp(desiredHeight, constraints.minHeight,
                                  heightCap);

    double x = hPad;
    if (leading) {
        out.leadingX = x;
        out.leadingY =
            clampNonNegative((out.layoutHeight - out.leading.height) / 2.0);
        x += out.leading.width + spacing;
    }
    out.contentX = x;
    out.contentY =
        clampNonNegative((out.layoutHeight - out.content.height) / 2.0);
    if (trailing) {
        out.trailingX =
            clampNonNegative(out.layoutWidth - hPad - out.trailing.width);
        out.trailingY =
            clampNonNegative((out.layoutHeight - out.trailing.height) / 2.0);
    }
    return out;
}

// Rows with multiple action controls (Friends/Radar/Objects on
// Android) put a horizontally scrollable action strip in
// bottomContent below the row so headline/supporting always get
// the full row width; the strip is never squeezed into the
// trailing slot. Total height = row height + strip height.
inline double totalHeightWithBottomContent(double rowHeight,
                                           double bottomHeight) {
    return clampNonNegative(rowHeight) + clampNonNegative(bottomHeight);
}

// --- Source-scan ban analogue -------------------------------------
// Android (e258): walk every .kt under ui/, flag any raw
// `ListItem(` call (word-boundary regex) and any
// `import androidx.compose.material3.ListItem`; assert none, with
// "Raw Material3 ListItem found (use SafeListItem): [...]".
// Windows: walk the WinUI shell sources (.xaml/.cpp/.h), flag any
// raw ListViewItem/ListBoxItem element or construction outside the
// SafeListRow wrapper's own files. ListView/ListBox containers
// themselves are fine — it is the hand-rolled item row that is
// banned, exactly as only the row composable is banned on Android.

inline bool isSafeListRowWrapperFile(const std::string& fileName) {
    // The wrapper (and this policy) may name the raw types; no
    // other shell file may. Matches on the file-name tail.
    static const char* kExempt[] = {"SafeListRowPolicy.h", "SafeListRow.xaml",
                                    "SafeListRow.xaml.h",
                                    "SafeListRow.xaml.cpp"};
    for (const char* name : kExempt) {
        const std::string suffix(name);
        if (fileName.size() >= suffix.size() &&
            fileName.compare(fileName.size() - suffix.size(),
                             suffix.size(), suffix) == 0) {
            return true;
        }
    }
    return false;
}

struct RawRowViolation {
    std::string fileName;
    std::size_t line = 0; // 1-based
    std::string token;    // "ListViewItem" or "ListBoxItem"
};

inline bool isIdentifierChar(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
           (c >= '0' && c <= '9') || c == '_';
}

// Flags word-boundary occurrences of the raw item types, so
// SafeListRow / MyListViewItemHelper do not false-positive (the
// analogue of Android's (?<![A-Za-z0-9_]) lookbehind).
inline std::vector<RawRowViolation> scanForRawListRows(
    const std::string& fileName, const std::string& content) {
    std::vector<RawRowViolation> violations;
    if (isSafeListRowWrapperFile(fileName)) return violations;
    static const char* kBanned[] = {"ListViewItem", "ListBoxItem"};
    for (const char* tokenC : kBanned) {
        const std::string token(tokenC);
        std::size_t pos = 0;
        while ((pos = content.find(token, pos)) != std::string::npos) {
            const bool leftOk =
                pos == 0 || !isIdentifierChar(content[pos - 1]);
            const std::size_t after = pos + token.size();
            const bool rightOk = after >= content.size() ||
                                 !isIdentifierChar(content[after]);
            if (leftOk && rightOk) {
                const std::size_t line =
                    1 + static_cast<std::size_t>(std::count(
                            content.begin(),
                            content.begin() +
                                static_cast<std::ptrdiff_t>(pos),
                            '\n'));
                violations.push_back({fileName, line, token});
            }
            pos = after;
        }
    }
    std::sort(violations.begin(), violations.end(),
              [](const RawRowViolation& a, const RawRowViolation& b) {
                  return a.line < b.line;
              });
    return violations;
}

// --- Self-test (authored, not app-wired) ---------------------------
inline int runSafeListRowPolicySelfTest() {
    int failures = 0;
    auto check = [&failures](bool ok) {
        if (!ok) ++failures;
    };
    const double inf = std::numeric_limits<double>::infinity();
    const RowSpec spec; // 16 / 10 / 12 / 56 defaults

    check(spec.horizontalPadding == 16.0 && spec.verticalPadding == 10.0 &&
          spec.itemSpacing == 12.0 && spec.minHeight == 56.0);
    check(kContentRowSpacing == 2.0);

    // Roomy row: leading 24, content 200, trailing 48 in 400.
    {
        auto l = measureSafeListRow(spec, {0, 400, 0, inf}, SlotSize{24, 24},
                                    {200, 40}, SlotSize{48, 32});
        check(l.layoutWidth == 400);
        check(l.leadingMaxWidth == 368);  // 400 - 2*16
        check(l.trailingMaxWidth == 332); // 368 - (24+12)
        check(l.contentMaxWidth == 272);  // 332 - (48+12)
        check(l.content.width == 200 && l.trailing.width == 48);
        check(l.leadingX == 16 && l.contentX == 52);
        check(l.trailingX == 336);   // 400 - 16 - 48
        check(l.layoutHeight == 60); // max(56, 40+20)
        check(l.contentY == 10 && l.leadingY == 18);
    }
    // The #46/#55 crash shape: leading + trailing + padding exceed
    // the width. Budgets clamp at 0; nothing goes negative.
    {
        auto l = measureSafeListRow(spec, {0, 100, 0, inf}, SlotSize{80, 24},
                                    {200, 40}, SlotSize{80, 32});
        check(l.leading.width == 68); // clamped to 100-32
        check(l.trailingMaxWidth == 0);
        check(l.trailing.width == 0);
        check(l.contentMaxWidth == 0);
        check(l.content.width == 0);
        check(l.layoutWidth == 100);
        check(l.trailingX == 84); // 100 - 16 - 0
    }
    // Narrower than the padding alone.
    {
        auto l = measureSafeListRow(spec, {0, 20, 0, inf}, SlotSize{24, 24},
                                    {200, 40}, SlotSize{48, 32});
        check(l.leadingMaxWidth == 0 && l.contentMaxWidth == 0);
        check(l.layoutWidth == 20 && l.trailingX == 4);
    }
    // Zero width, and min>max constraints never throw.
    {
        auto l = measureSafeListRow(spec, {0, 0, 0, inf}, std::nullopt,
                                    {200, 40}, std::nullopt);
        check(l.layoutWidth == 0 && l.content.width == 0);
        auto m = measureSafeListRow(spec, {300, 100, 0, inf}, std::nullopt,
                                    {200, 40}, std::nullopt);
        check(m.layoutWidth == 100);
    }
    // No leading/trailing: content gets everything but padding,
    // no spacing is charged for absent slots.
    {
        auto l = measureSafeListRow(spec, {0, 400, 0, inf}, std::nullopt,
                                    {200, 20}, std::nullopt);
        check(l.contentMaxWidth == 368 && l.contentX == 16);
        check(l.layoutHeight == 56); // min height floor
    }
    // Unbounded width: intrinsic total, infinite budgets.
    {
        auto l = measureSafeListRow(spec, {0, inf, 0, inf}, SlotSize{24, 24},
                                    {200, 40}, SlotSize{48, 32});
        check(std::isinf(l.contentMaxWidth));
        check(l.layoutWidth == 32 + 36 + 200 + 60);
        check(l.trailingX == l.layoutWidth - 16 - 48);
    }
    // Bounded height clamps children and the row; min height wins
    // over a smaller cap (Android coerceIn(min, max(min,max))).
    {
        auto l = measureSafeListRow(spec, {0, 400, 0, 50}, std::nullopt,
                                    {200, 100}, std::nullopt);
        check(l.childMaxHeight == 30 && l.content.height == 30);
        check(l.layoutHeight == 50);
        auto m = measureSafeListRow(spec, {0, 400, 80, 50}, std::nullopt,
                                    {200, 20}, std::nullopt);
        check(m.layoutHeight == 80);
    }
    // Negative spec values coerce to 0, as on Android.
    {
        RowSpec bad{-5, -5, -5, -5};
        auto l = measureSafeListRow(bad, {0, 100, 0, inf}, SlotSize{10, 10},
                                    {50, 10}, std::nullopt);
        check(l.leadingMaxWidth == 100 && l.contentX == 10);
        check(l.layoutHeight == 10);
    }
    // Bottom action strip adds below the row, full width.
    check(totalHeightWithBottomContent(56, 44) == 100);
    check(totalHeightWithBottomContent(56, -1) == 56);

    // Source-scan ban: raw items flagged with line numbers,
    // containers and lookalike names are not, wrapper exempt.
    {
        auto v = scanForRawListRows(
            "FriendsPage.xaml",
            "<ListView>\n  <ListViewItem Content=\"x\"/>\n</ListView>\n");
        check(v.size() == 1 && v[0].line == 2 &&
              v[0].token == "ListViewItem");
        auto w = scanForRawListRows(
            "RadarPage.xaml.cpp",
            "auto item = ListBoxItem();\nSafeListRow row;\n");
        check(w.size() == 1 && w[0].line == 1 &&
              w[0].token == "ListBoxItem");
        check(scanForRawListRows("SafeListRow.xaml",
                                 "<ListViewItem/>\n")
                  .empty());
        check(scanForRawListRows("SafeListRowPolicy.h", "ListViewItem")
                  .empty());
        check(scanForRawListRows("MainWindow.xaml",
                                 "<ListView><SafeListRow/></ListView>\n"
                                 "MyListViewItemHelper h;\n")
                  .empty());
        check(isSafeListRowWrapperFile("winui/SafeListRow.xaml.cpp"));
        check(!isSafeListRowWrapperFile("winui/MainWindow.xaml.cpp"));
    }

    return failures;
}

} // namespace linkpoint::safe_list_row
