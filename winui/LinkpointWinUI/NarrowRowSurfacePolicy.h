// NarrowRowSurfacePolicy.h — Windows mirror, cycle 444, of the
// RESIDUAL of Android PR68 merge
// dfa9fe26c89cfcc237f3cf00268e6c686547a6d5 (parents 0cb89702 +
// 59773f46, 6 files +710/-58): "Fix Material3 ListItem
// negative-width crash on narrow screens (#46)".
//
// Already mirrored, NOT repeated here: cycle 428C
// (SafeListRowPolicy.h, c82cb62) landed the SafeListItem clamped
// slot budgets (padding 16/10, spacing 12, min height 56), the
// measure order, and the raw-row source-scan ban from the later
// e258 sweep. This header mirrors only what PR68 itself added
// first and 428 did not cover: the Chat / People / More / Info
// narrow-row surface migrations, plus the original
// SafeListItemLayoutTest cases that 428's vectors do not include.
// It reuses safe_list_row::measureSafeListRow for all arithmetic;
// no budget rule is restated.
//
// PR68 surface behaviour pinned from the diff, per migrated row:
//  * Chat IM row: headline (name, or "name · Blocked") semibold,
//    supporting = last message; BOTH gained maxLines=1 +
//    ellipsis (headline previously unbounded). Single trailing
//    action kept in the trailing slot, present only when the
//    other party exists and is not self.
//  * Chat group row: leading Groups icon; headline group name
//    (blank -> em dash) semibold 1-line ellipsis (new);
//    supporting preview already 1-line ellipsis. Trailing badge
//    row (notice chip "N notice(s)" + "Live" chip, 6 DIP apart,
//    chips radius 6, padding 6x2) is now ABSENT ENTIRELY when
//    noticeCount==0 and not active — previously an empty Row was
//    always measured, charging spacing for nothing.
//  * People Friends row: headline name (null -> em dash) and
//    supporting status label both 1-line ellipsis (new); leading
//    presence dot kept; the multi-action IconButton row moved
//    OUT of trailing into a full-width horizontally scrollable
//    bottom strip (padding start 32, end 12), so headline /
//    supporting always get the full row width.
//  * People Radar row: headline name bold-if-selected else
//    normal, 1-line ellipsis (new); supporting detail 2-line
//    ellipsis (new); selected container = secondary container
//    at 0.45 alpha, else transparent (moved from ListItemDefaults
//    colors to SafeListItem containerColor, value unchanged);
//    action row likewise moved to a scrollable bottom strip
//    (padding horizontal 8, vertical 2).
//  * More Contacts row: headline 1-line ellipsis, supporting
//    (note + link labels joined " · ", fallback "No note or
//    links") 2-line ellipsis (both new); trailing row kept.
//  * More Blocked row: headline + supporting detail both 1-line
//    ellipsis (new); trailing Unblock button kept.
//  * Info Objects row: action row moved trailing -> scrollable
//    bottom strip (full width, padding start/end 16, bottom 8,
//    spacing 6 -> 8); action buttons keep 48x48 minimum size;
//    Touch/Sit labels (custom name if non-blank, else "Touch" /
//    "Sit") gained 1-line ellipsis. Row click opens details.
//
// General rule the migrations encode: a row of MULTIPLE action
// controls never lives in the trailing slot (that is the #46
// crash shape — wide trailing starves content); it goes in the
// scrollable bottom strip. A single trailing control, or a small
// badge row, may stay trailing. An empty trailing slot is
// omitted, never measured empty. Migrated headlines are always
// single-line ellipsis; supporting text is 1 line, or 2 where
// PR68 pinned 2 (Contacts, Radar).
//
// Windows translation (WinUI parameters, no Compose copy): the
// shell has no list surfaces yet, so this is contract + vectors
// only; no live wiring is claimed. When the surfaces land they
// are ListView rows built on the SafeListRow wrapper: headline /
// supporting are TextBlocks with TextTrimming=CharacterEllipsis
// and MaxLines per the table below (WinUI has no maxLines=1 +
// ellipsis pair; trimming is the analogue), the bottom strip is
// a horizontal ScrollViewer (mouse wheel / shift-wheel and
// keyboard focus traversal reach every action; nothing is
// clipped unreachable), badges are Border+TextBlock chips, and
// Android testTags become AutomationProperties.AutomationId
// values, preserved verbatim per surface below. Resizable
// windows make narrow widths a normal state, not an edge case:
// every plan below is width-parameterised and must hold at any
// window width and text scale.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include "SafeListRowPolicy.h"

#include <cmath>
#include <limits>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::narrow_row_surface {

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

enum class Surface {
    ChatIm,
    ChatGroup,
    PeopleFriends,
    PeopleRadar,
    MoreContacts,
    MoreBlocked,
    InfoObjects,
};

// Where a row's action controls live. BottomStrip is mandatory
// for multi-action rows; Trailing is only for a single control
// or the group badge row; None when the row has no actions.
enum class ActionPlacement { None, Trailing, BottomStrip };

struct TextRule {
    int maxLines = 1;
    bool ellipsis = true;   // WinUI TextTrimming=CharacterEllipsis
    bool semibold = false;  // headline weight where PR68 pins it
};

struct SurfaceSpec {
    Surface surface;
    TextRule headline;
    TextRule supporting;
    bool hasLeading = false;
    ActionPlacement actions = ActionPlacement::None;
    // Bottom-strip padding/spacing in DIPs (0 unless BottomStrip).
    double stripPadStart = 0.0;
    double stripPadEnd = 0.0;
    double stripPadTop = 0.0;
    double stripPadBottom = 0.0;
    double stripSpacing = 0.0;
    bool stripScrollable = false;
    // Minimum action-button size where PR68 pins one (Objects).
    double actionMinWidth = 0.0;
    double actionMinHeight = 0.0;
};

inline SurfaceSpec surfaceSpec(Surface surface) {
    SurfaceSpec s;
    s.surface = surface;
    switch (surface) {
        case Surface::ChatIm:
            s.headline = {1, true, true};
            s.supporting = {1, true, false};
            s.actions = ActionPlacement::Trailing;
            break;
        case Surface::ChatGroup:
            s.headline = {1, true, true};
            s.supporting = {1, true, false};
            s.hasLeading = true;
            s.actions = ActionPlacement::Trailing;  // badge row
            s.stripSpacing = 6.0;  // badge-row spacing, PR68-pinned
            break;
        case Surface::PeopleFriends:
            s.headline = {1, true, false};
            s.supporting = {1, true, false};
            s.hasLeading = true;  // presence dot
            s.actions = ActionPlacement::BottomStrip;
            s.stripPadStart = 32.0;
            s.stripPadEnd = 12.0;
            s.stripScrollable = true;
            break;
        case Surface::PeopleRadar:
            s.headline = {1, true, false};  // bold iff selected
            s.supporting = {2, true, false};
            s.actions = ActionPlacement::BottomStrip;
            s.stripPadStart = 8.0;
            s.stripPadEnd = 8.0;
            s.stripPadTop = 2.0;
            s.stripPadBottom = 2.0;
            s.stripScrollable = true;
            break;
        case Surface::MoreContacts:
            s.headline = {1, true, false};
            s.supporting = {2, true, false};
            s.actions = ActionPlacement::Trailing;
            break;
        case Surface::MoreBlocked:
            s.headline = {1, true, false};
            s.supporting = {1, true, false};
            s.actions = ActionPlacement::Trailing;
            break;
        case Surface::InfoObjects:
            // Headline/supporting already ellipsised pre-PR68;
            // PR68's change is the strip + button-label rules.
            s.headline = {1, true, false};
            s.supporting = {1, true, false};
            s.actions = ActionPlacement::BottomStrip;
            s.stripPadStart = 16.0;
            s.stripPadEnd = 16.0;
            s.stripPadBottom = 8.0;
            s.stripSpacing = 8.0;  // was 6 in the trailing row
            s.stripScrollable = true;
            s.actionMinWidth = 48.0;
            s.actionMinHeight = 48.0;
            break;
    }
    return s;
}

inline std::vector<Surface> allSurfaces() {
    return {Surface::ChatIm, Surface::ChatGroup, Surface::PeopleFriends,
            Surface::PeopleRadar, Surface::MoreContacts,
            Surface::MoreBlocked, Surface::InfoObjects};
}

// The placement rule itself: multi-action rows go to the bottom
// strip, never trailing (the #46 shape); single control / badges
// may stay trailing; no actions, no slot.
inline ActionPlacement placementForActionCount(int actionCount,
                                               bool badgeRow) {
    if (actionCount <= 0 && !badgeRow) return ActionPlacement::None;
    if (badgeRow || actionCount == 1) return ActionPlacement::Trailing;
    return ActionPlacement::BottomStrip;
}

// --- PR68 text / presence rules ----------------------------------
// Em dash U+2014, written as UTF-8 bytes so the source stays
// ASCII (MSVC /utf-8 concern, cf. sweep encoding check).
inline const char* emDash() { return "\xE2\x80\x94"; }
inline const char* middleDot() { return "\xC2\xB7"; }

inline bool isBlank(const std::string& s) {
    for (char c : s) {
        if (c != ' ' && c != '\t' && c != '\n' && c != '\r') return false;
    }
    return true;
}

// Chat IM headline: name, with " · Blocked" appended when blocked.
inline std::string chatImHeadline(const std::string& name, bool blocked) {
    if (!blocked) return name;
    return name + " " + middleDot() + " Blocked";
}

// Chat IM trailing action exists only for a known non-self other.
inline bool chatImTrailingPresent(bool hasOther, bool otherIsSelf) {
    return hasOther && !otherIsSelf;
}

// Group headline: blank name renders as an em dash.
inline std::string chatGroupHeadline(const std::string& name) {
    return isBlank(name) ? std::string(emDash()) : name;
}

// Group badge row exists only when there is a badge to show;
// PR68 made the empty row absent instead of measured-empty.
inline bool chatGroupTrailingPresent(int noticeCount, bool isActive) {
    return noticeCount > 0 || isActive;
}

inline std::string groupNoticeLabel(int noticeCount) {
    return std::to_string(noticeCount) +
           (noticeCount == 1 ? " notice" : " notices");
}

// Friends/Radar headline: unknown name renders as an em dash.
inline std::string peopleHeadline(const std::optional<std::string>& name) {
    return name.has_value() ? *name : std::string(emDash());
}

// Radar headline weight: bold iff selected; container is the
// secondary container at 0.45 alpha iff selected, else
// transparent. Alpha is the pinned value; colour resolution is
// the shell theme's job.
inline bool radarHeadlineBold(bool isSelected) { return isSelected; }
inline double radarContainerAlpha(bool isSelected) {
    return isSelected ? 0.45 : 0.0;
}

// Contacts supporting: non-blank note and non-blank joined link
// labels, joined " · "; empty result falls back verbatim.
inline std::string contactsSupporting(const std::string& note,
                                      const std::string& joinedLinkLabels) {
    std::string out;
    if (!isBlank(note)) out = note;
    if (!isBlank(joinedLinkLabels)) {
        if (!out.empty()) out += std::string(" ") + middleDot() + " ";
        out += joinedLinkLabels;
    }
    return out.empty() ? std::string("No note or links") : out;
}

// Objects action label: custom name if non-blank, else fallback
// ("Touch" / "Sit"); rendered 1-line ellipsis in a >=48 DIP button.
inline std::string objectsActionLabel(
    const std::optional<std::string>& customName,
    const std::string& fallback) {
    if (customName.has_value() && !isBlank(*customName)) return *customName;
    return fallback;
}

// AutomationId prefixes PR68's layout test pins as preserved
// (Android testTags; WinUI AutomationProperties.AutomationId).
inline std::vector<const char*> preservedAutomationIdPrefixes(
    Surface surface) {
    switch (surface) {
        case Surface::PeopleFriends:
            return {"friend_offer_tp_", "friend_request_tp_",
                    "friend_remove_", "friend_block_"};
        case Surface::PeopleRadar:
            return {"radar_row_", "radar_row_tp_", "radar_block_"};
        case Surface::ChatGroup:
            return {"group_chat_item_"};
        case Surface::MoreContacts:
            return {"contact_open_profile_"};
        case Surface::MoreBlocked:
            return {"blocked_unblock_"};
        case Surface::InfoObjects:
            return {"objects_row_", "objects_touch_", "objects_stand_",
                    "objects_sit_"};
        case Surface::ChatIm:
            return {};
    }
    return {};
}

// --- Row planning on the cycle-428 measure -----------------------
struct RowPlan {
    safe_list_row::RowLayout row;
    ActionPlacement placement = ActionPlacement::None;
    // Bottom strip: full row width, scrollable when its content
    // (plus strip padding) exceeds that width; height adds below
    // the row (428 totalHeightWithBottomContent).
    double stripWidth = 0.0;
    double stripContentWidth = 0.0;
    bool stripNeedsScroll = false;
    double totalHeight = 0.0;
    // Content budget the headline/supporting column received;
    // with a bottom strip this is the full available width
    // (minus leading), never starved by the actions.
    double contentBudget = 0.0;
};

// Plan one migrated row at a given window width. trailingDesired
// is used only for Trailing placement; stripDesired only for
// BottomStrip. Absent trailing (empty badge row, self IM) must
// be passed as nullopt so no spacing is charged — PR68's rule.
inline RowPlan planRow(Surface surface, double rowWidth,
                       std::optional<safe_list_row::SlotSize> leading,
                       safe_list_row::SlotSize content,
                       std::optional<safe_list_row::SlotSize> trailing,
                       std::optional<safe_list_row::SlotSize> strip) {
    const SurfaceSpec spec = surfaceSpec(surface);
    RowPlan plan;
    plan.placement = spec.actions;
    const bool useTrailing =
        spec.actions == ActionPlacement::Trailing && trailing.has_value();
    plan.row = safe_list_row::measureSafeListRow(
        safe_list_row::RowSpec{},
        {0.0, safe_list_row::clampNonNegative(rowWidth), 0.0,
         std::numeric_limits<double>::infinity()},
        leading, content,
        useTrailing ? trailing : std::nullopt);
    plan.contentBudget = plan.row.contentMaxWidth;
    plan.totalHeight = plan.row.layoutHeight;
    if (spec.actions == ActionPlacement::BottomStrip &&
        strip.has_value()) {
        plan.stripWidth = plan.row.layoutWidth;
        plan.stripContentWidth =
            spec.stripPadStart + spec.stripPadEnd +
            safe_list_row::clampNonNegative(strip->width);
        plan.stripNeedsScroll = plan.stripContentWidth > plan.stripWidth;
        plan.totalHeight = safe_list_row::totalHeightWithBottomContent(
            plan.row.layoutHeight,
            spec.stripPadTop + spec.stripPadBottom +
                safe_list_row::clampNonNegative(strip->height));
    }
    return plan;
}

// Ellipsis decision for a TextBlock: desired single-line width
// over the content budget truncates (never wraps past maxLines,
// never overflows the row). maxLines>1 surfaces get maxLines
// budgets of the same width before truncating.
inline bool textTruncates(double desiredWidth, double contentBudget,
                          int maxLines) {
    const double lines = maxLines < 1 ? 1.0 : static_cast<double>(maxLines);
    return safe_list_row::clampNonNegative(desiredWidth) >
           safe_list_row::clampNonNegative(contentBudget) * lines;
}

// --- Self-test: PR68 original cases not covered by cycle 428 -----
inline SelfTestResult runNarrowRowSurfacePolicySelfTest() {
    SelfTestResult r;
    auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };
    const double inf = std::numeric_limits<double>::infinity();
    using safe_list_row::measureSafeListRow;
    using safe_list_row::RowSpec;
    using safe_list_row::SlotSize;

    // Surface table: every migrated headline 1-line ellipsis;
    // supporting 2-line only on Contacts + Radar; multi-action
    // surfaces (Friends/Radar/Objects) on the bottom strip.
    for (Surface s : allSurfaces()) {
        const SurfaceSpec spec = surfaceSpec(s);
        check(spec.headline.maxLines == 1 && spec.headline.ellipsis);
        check(spec.supporting.ellipsis);
        const bool twoLine = s == Surface::MoreContacts ||
                             s == Surface::PeopleRadar;
        check(spec.supporting.maxLines == (twoLine ? 2 : 1));
        const bool strip = s == Surface::PeopleFriends ||
                           s == Surface::PeopleRadar ||
                           s == Surface::InfoObjects;
        check((spec.actions == ActionPlacement::BottomStrip) == strip);
        check(!strip || spec.stripScrollable);
    }
    check(surfaceSpec(Surface::ChatIm).headline.semibold);
    check(surfaceSpec(Surface::ChatGroup).headline.semibold);
    check(surfaceSpec(Surface::ChatGroup).hasLeading);
    check(surfaceSpec(Surface::PeopleFriends).hasLeading);
    check(surfaceSpec(Surface::PeopleFriends).stripPadStart == 32.0 &&
          surfaceSpec(Surface::PeopleFriends).stripPadEnd == 12.0);
    check(surfaceSpec(Surface::PeopleRadar).stripPadStart == 8.0 &&
          surfaceSpec(Surface::PeopleRadar).stripPadTop == 2.0);
    check(surfaceSpec(Surface::InfoObjects).stripPadStart == 16.0 &&
          surfaceSpec(Surface::InfoObjects).stripPadBottom == 8.0 &&
          surfaceSpec(Surface::InfoObjects).stripSpacing == 8.0 &&
          surfaceSpec(Surface::InfoObjects).actionMinWidth == 48.0 &&
          surfaceSpec(Surface::InfoObjects).actionMinHeight == 48.0);
    check(surfaceSpec(Surface::ChatGroup).stripSpacing == 6.0);

    // Placement rule.
    check(placementForActionCount(0, false) == ActionPlacement::None);
    check(placementForActionCount(1, false) == ActionPlacement::Trailing);
    check(placementForActionCount(2, false) ==
          ActionPlacement::BottomStrip);
    check(placementForActionCount(6, false) ==
          ActionPlacement::BottomStrip);
    check(placementForActionCount(0, true) == ActionPlacement::Trailing);

    // Text / presence rules.
    check(chatImHeadline("Ada", false) == "Ada");
    check(chatImHeadline("Ada", true) ==
          std::string("Ada ") + middleDot() + " Blocked");
    check(chatImTrailingPresent(true, false));
    check(!chatImTrailingPresent(true, true));
    check(!chatImTrailingPresent(false, false));
    check(chatGroupHeadline("") == emDash());
    check(chatGroupHeadline("  ") == emDash());
    check(chatGroupHeadline("Builders") == "Builders");
    check(!chatGroupTrailingPresent(0, false));  // empty row absent
    check(chatGroupTrailingPresent(1, false));
    check(chatGroupTrailingPresent(0, true));
    check(groupNoticeLabel(1) == "1 notice");
    check(groupNoticeLabel(3) == "3 notices");
    check(peopleHeadline(std::nullopt) == emDash());
    check(peopleHeadline(std::string("Bo")) == "Bo");
    check(radarHeadlineBold(true) && !radarHeadlineBold(false));
    check(radarContainerAlpha(true) == 0.45 &&
          radarContainerAlpha(false) == 0.0);
    check(contactsSupporting("", "") == "No note or links");
    check(contactsSupporting("note", "") == "note");
    check(contactsSupporting("", "web") == "web");
    check(contactsSupporting("note", "web, blog") ==
          std::string("note ") + middleDot() + " web, blog");
    check(objectsActionLabel(std::nullopt, "Touch") == "Touch");
    check(objectsActionLabel(std::string("  "), "Sit") == "Sit");
    check(objectsActionLabel(std::string("Dance"), "Touch") == "Dance");

    // Preserved automation-id prefixes (PR68 layout-test list).
    check(preservedAutomationIdPrefixes(Surface::PeopleFriends).size() ==
          4);
    check(preservedAutomationIdPrefixes(Surface::PeopleRadar).size() == 3);
    check(preservedAutomationIdPrefixes(Surface::InfoObjects).size() == 4);
    check(std::string(preservedAutomationIdPrefixes(
              Surface::ChatGroup)[0]) == "group_chat_item_");
    check(std::string(preservedAutomationIdPrefixes(
              Surface::MoreContacts)[0]) == "contact_open_profile_");
    check(std::string(preservedAutomationIdPrefixes(
              Surface::MoreBlocked)[0]) == "blocked_unblock_");

    // Bottom strip never starves content: Friends row at 360
    // with a 449-wide action strip (the #46 trailing width) —
    // content still gets 360-32-(12+12) = 304; strip scrolls.
    {
        auto p = planRow(Surface::PeopleFriends, 360, SlotSize{12, 12},
                         {220, 40}, std::nullopt, SlotSize{449, 48});
        check(p.placement == ActionPlacement::BottomStrip);
        check(p.contentBudget == 304);
        check(p.stripWidth == 360 && p.stripNeedsScroll);
        check(p.stripContentWidth == 32 + 12 + 449);
        check(p.totalHeight == p.row.layoutHeight + 48);
        // Same actions in trailing (pre-PR68 shape) starve it to 0.
        auto old = measureSafeListRow(RowSpec{}, {0, 360, 0, inf},
                                      SlotSize{12, 12}, {220, 40},
                                      SlotSize{449, 48});
        check(old.contentMaxWidth == 0);
    }
    // Objects strip: padding + spacing pinned; short strip fits.
    {
        auto p = planRow(Surface::InfoObjects, 400, std::nullopt,
                         {200, 40}, std::nullopt, SlotSize{200, 48});
        check(p.contentBudget == 368);
        check(!p.stripNeedsScroll);
        check(p.totalHeight == p.row.layoutHeight + 8 + 48);
    }
    // Empty group badge row charges no spacing: content budget
    // with absent trailing exceeds the badge-present budget.
    {
        auto absent = planRow(Surface::ChatGroup, 360, SlotSize{24, 24},
                              {220, 40}, std::nullopt, std::nullopt);
        auto present = planRow(Surface::ChatGroup, 360, SlotSize{24, 24},
                               {220, 40}, SlotSize{90, 24}, std::nullopt);
        check(absent.contentBudget == 360 - 32 - 36);
        check(present.contentBudget == 360 - 32 - 36 - 102);
        check(absent.contentBudget > present.contentBudget);
    }
    // Truncation decisions follow maxLines.
    check(textTruncates(500, 240, 1));
    check(!textTruncates(240, 240, 1));
    check(!textTruncates(400, 240, 2));
    check(textTruncates(481, 240, 2));

    // PR68 original test: #46 reproduction — 360 width, 12
    // leading, content 220 x (40*fontScale), trailing
    // (368*fontScale) x 48, font scales 1/1.5/2/2.5. Content
    // budget clamps to 0, width 360, height >= 56. (428 covered
    // generic clamping, not this font-scale sweep.)
    for (double fs : {1.0, 1.5, 2.0, 2.5}) {
        auto l = measureSafeListRow(
            RowSpec{}, {360, 360, 0, inf}, SlotSize{12, 12},
            {220, 40 * fs}, SlotSize{368 * fs, 48});
        check(l.layoutWidth == 360);
        check(l.layoutHeight >= 56);
        check(l.contentMaxWidth == 0);
        check(l.content.width == 0);
        check(l.trailingMaxWidth >= 0 && l.leadingMaxWidth >= 0);
    }
    // PR68 original test: extreme narrow widths x densities,
    // fontScale 2 — slots scale with density, width does not;
    // layout width equals offered width, every budget and
    // placement non-negative.
    for (double density : {1.0, 2.625, 3.0}) {
        for (double maxW :
             {0.0, 8.0, 16.0, 32.0, 48.0, 120.0, 200.0, 240.0, 320.0,
              411.0}) {
            auto l = measureSafeListRow(
                RowSpec{}, {0, maxW, 0, inf},
                SlotSize{24 * density, 24 * density},
                {180 * density, 44 * density},
                SlotSize{200 * density, 48 * density});
            check(l.layoutWidth == maxW);
            check(l.layoutHeight >= 0);
            check(l.leadingMaxWidth >= 0 && l.trailingMaxWidth >= 0 &&
                  l.contentMaxWidth >= 0);
            check(l.leadingX >= 0 && l.contentX >= 0 &&
                  l.trailingX >= 0);
            check(l.leadingY >= 0 && l.contentY >= 0 &&
                  l.trailingY >= 0);
        }
    }
    // PR68 original test: unbounded width 300x68 exact, and
    // tight height 360x40 exact (428 used other values).
    {
        auto l = measureSafeListRow(RowSpec{}, {0, inf, 0, inf},
                                    SlotSize{24, 24}, {140, 36},
                                    SlotSize{80, 48});
        check(l.layoutWidth == 300);   // 16+24+12+140+12+80+16
        check(l.layoutHeight == 68);   // max(56, 48+20)
        auto t = measureSafeListRow(RowSpec{}, {360, 360, 40, 40},
                                    SlotSize{24, 24}, {140, 36},
                                    SlotSize{80, 48});
        check(t.layoutWidth == 360 && t.layoutHeight == 40);
    }
    // PR68 original test: normal width content budget 240 with
    // placements 16 / 52 / 304 (content desired 500, trailing 80).
    {
        auto l = measureSafeListRow(RowSpec{}, {400, 400, 0, inf},
                                    SlotSize{24, 24}, {500, 32},
                                    SlotSize{80, 40});
        check(l.contentMaxWidth == 240);
        check(l.leadingX == 16 && l.contentX == 52);
        check(l.trailingX == 400 - 16 - 80);
    }

    return r;
}

}  // namespace linkpoint::narrow_row_surface
