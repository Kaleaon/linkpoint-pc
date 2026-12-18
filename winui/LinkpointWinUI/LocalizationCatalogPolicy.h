// LocalizationCatalogPolicy.h — Windows mirror cycle 457A of
// Android PR #115 "Localize Compose UI strings, model labels,
// plurals, and add CI localization guardrails", feature
// 188999315f0a0a76770556d2035a2c4719290bd8, merge
// e3216501e0ee95051ffc1120cab20eb5f1b377e1 on base
// 2dc79305f21b9810cf1b5d58e82feb863705f047 (66 files
// +2168/-873, extracted via PAT route, GH_LIMIT=1000000).
// Sub-chunk A ONLY: string catalog + coverage guardrail +
// plurals/format/fallback policy. Call-site rewiring of the
// WinUI shell is 457B (next cycle) and is NOT done here.
//
// Android catalog contract (exact, from the PR patches):
//  - Five domain files under res/values/ (the DEFAULT locale;
//    the PR adds NO values-<lang> translations):
//    strings_shell.xml 226 strings, strings_world.xml 154,
//    strings_settings.xml 159, strings_social.xml 157,
//    strings_commerce.xml 58 — 754 <string> total, all keys
//    unique across the five (snake_case names), plus the
//    pre-existing strings.xml which the guardrail also scans
//    for duplicates (tag:name identity across all six files).
//  - 8 <plurals>, each defining exactly quantity one + other,
//    each item carrying %1$d: upload_cost_linden (commerce);
//    chat_group_notice_count, chat_group_notices_button,
//    radar_nearby_count_header (social);
//    world_gestures_active_subtitle,
//    world_gestures_active_section,
//    world_gestures_inventory_section,
//    world_gesture_step_count (world).
//  - Format args are NUMBERED POSITIONAL only: %1$s..%7$s
//    (163/42/24/13/7/3/2 occurrences), %1$d/%2$d in strings,
//    %% literal once. Unnumbered %s/%d/etc. is a guardrail
//    failure (regex (?<!%)%(?!%|\d+\$)[sdfoxegac]) unless the
//    entry is formatted="false" (exactly one such entry:
//    settings_cache_settings_automatically_evicts_older_
//    cached_files, whose text contains a literal %).
//    No translatable="false" entries.
//  - Guardrail (UiLocalizationCoverageTest, 271 lines, runs
//    in :app:testDebugUnitTest + CI): (1) coverage =
//    stringResource/pluralStringResource call count /
//    (localized + non-exempt hardcoded Text("...") literals)
//    >= 0.95 across >= 55 Compose UI files; exempt = exact
//    technical tokens (L$, FPS, HUD, UUID, RLVa, ...), unit-
//    only interpolated literals (m/s/ms/px/dp/KB/...), and
//    non-alphabetic literals. (2) model layer carries
//    @StringRes ids + sealed RenderFallbackReason, no English
//    prose. (3) core surfaces resolve via stringResource /
//    pluralStringResource; debug buildType sets
//    isPseudoLocalesEnabled = true (en-rXA pseudolocale).
//    (4) domain XML well-formed, duplicate-free, numbered
//    args, plurals one+other, floors >= 400 strings and
//    >= 5 plurals across the scanned files.
//  - Fallback: with only res/values/ present, every locale
//    resolves the default (English source) catalog whole;
//    a key missing from a future values-<lang> falls back
//    per-key to the default value (Android resource
//    resolution) — never to the key name, never empty.
//
// Existing Windows i18n credited and EXTENDED, not replaced:
// U-63 (mirror cycle 24) winui/generate_resw.py generates
// winui/Strings/{en,fr,ja}/Resources.resw (346 entries each)
// verbatim from linkpoint-base core i18n StringKeys/
// StringsTable ({name} placeholders, missing translation =
// hard failure); only en is PRIResource-registered in the
// vcxproj (fr/ja deliberately unregistered until the en PRI
// path is proven on Windows — cycle-450 pin). That catalog
// is the BASE-core string set; this header adds the PR #115
// APP-shell domain catalog policy beside it. The two key
// spaces stay distinct (base dotted keys vs app snake_case)
// and must not be merged or hand-copied into each other.
//
// Windows translation (desktop parameters, not a copy):
//  - Catalog storage: .resw under Strings/<bcp47>/ loaded
//    via Windows.ApplicationModel.Resources.ResourceLoader
//    (GetForViewIndependentUse for non-UI threads) / x:Uid
//    in XAML; each locale folder registered as PRIResource
//    once proven. ResourceLoader.GetString does NO argument
//    formatting, so %1$s-style args convert to {0}-style for
//    the shell formatter (androidFormatToWinUi below).
//  - Locale choice: Windows.System.UserProfile.
//    GlobalizationPreferences.Languages order by default;
//    in-app override via ApplicationLanguages.
//    PrimaryLanguageOverride; fallback chain requested ->
//    language-only -> en (default catalog) per key.
//  - Plurals: .resw has no <plurals>; quantity selection is
//    shell code (selectPluralCategory, CLDR categories) over
//    per-quantity keys "<key>.one"/"<key>.other" etc., with
//    missing category -> other -> en other.
//  - Pseudolocale: debug-only en-XA expansion build of the
//    en catalog (accent + bracket + ~40% lengthening) to
//    catch clipping in resizable desktop panels, menu bar
//    and mouse/keyboard surfaces (access keys/accelerators
//    are NOT localized text and stay exempt, like Android's
//    technical tokens). Never shipped in Release.
//  - Coverage guardrail equivalent: sweep/CI scan of XAML +
//    C++ shell literals vs ResourceLoader/x:Uid resolution,
//    same >= 95% floor and exemption classes (457B wires
//    the call sites; this header pins the policy + math).
//
// UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile here; host
// g++ self-test vectors only. No live ResourceLoader call
// is claimed.
#pragma once

#include <array>
#include <cstddef>
#include <optional>
#include <set>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace linkpoint::localization_catalog {

// ---- Catalog shape (PR #115 exact counts) -------------------
struct DomainCatalog {
    std::string_view file;
    int strings;
    int plurals;
};
inline constexpr std::array<DomainCatalog, 5> kDomains{{
    {"strings_shell.xml", 226, 0},
    {"strings_world.xml", 154, 4},
    {"strings_settings.xml", 159, 0},
    {"strings_social.xml", 157, 3},
    {"strings_commerce.xml", 58, 1},
}};
inline constexpr int kTotalStrings = 754;
inline constexpr int kTotalPlurals = 8;
// Guardrail floors (UiLocalizationCoverageTest).
inline constexpr int kMinCatalogStrings = 400;
inline constexpr int kMinCatalogPlurals = 5;
inline constexpr int kMinUiFiles = 55;
inline constexpr double kMinCoverage = 0.95;
// Default/source locale; PR #115 ships no translations.
inline constexpr std::string_view kDefaultLocale = "en";
// Debug-only pseudolocale (Android en-rXA -> BCP47 en-XA).
inline constexpr std::string_view kPseudoLocale = "en-XA";
// Existing U-63 base catalog locales (generate_resw.py).
inline constexpr std::array<std::string_view, 3> kBaseLocales{
    {"en", "fr", "ja"}};

inline constexpr std::array<std::string_view, 8> kPluralKeys{{
    "upload_cost_linden",
    "chat_group_notice_count",
    "chat_group_notices_button",
    "radar_nearby_count_header",
    "world_gestures_active_subtitle",
    "world_gestures_active_section",
    "world_gestures_inventory_section",
    "world_gesture_step_count",
}};

// ---- Format-arg policy --------------------------------------
// Numbered positional only (%1$s, %2$d); %% is a literal %.
// Unnumbered specifiers rejected unless formatted=false.
inline bool hasUnnumberedFormatSpecifier(std::string_view text) {
    for (std::size_t i = 0; i < text.size(); ++i) {
        if (text[i] != '%') continue;
        if (i + 1 >= text.size()) return false;
        const char next = text[i + 1];
        if (next == '%') {
            ++i;
            continue;
        }
        if (next >= '0' && next <= '9') continue; // numbered
        switch (next) {
        case 's':
        case 'd':
        case 'f':
        case 'o':
        case 'x':
        case 'e':
        case 'g':
        case 'a':
        case 'c':
            return true;
        default:
            break;
        }
    }
    return false;
}

// Highest numbered argument index used (0 = none), or -1 on
// an unnumbered specifier. Gaps are reported by the caller
// comparing against the expected arity.
inline int maxFormatArgIndex(std::string_view text) {
    int best = 0;
    for (std::size_t i = 0; i < text.size(); ++i) {
        if (text[i] != '%') continue;
        if (i + 1 < text.size() && text[i + 1] == '%') {
            ++i;
            continue;
        }
        std::size_t j = i + 1;
        int index = 0;
        bool digits = false;
        while (j < text.size() && text[j] >= '0' &&
               text[j] <= '9') {
            index = index * 10 + (text[j] - '0');
            digits = true;
            ++j;
        }
        if (digits && j < text.size() && text[j] == '$') {
            if (index > best) best = index;
            i = j;
        } else if (j < text.size()) {
            const char c = text[j];
            if (c == 's' || c == 'd' || c == 'f' || c == 'o' ||
                c == 'x' || c == 'e' || c == 'g' || c == 'a' ||
                c == 'c') {
                return -1;
            }
        }
    }
    return best;
}

// Android %N$s / %N$d -> WinUI {N-1}; %% -> %. Returns
// nullopt on an unnumbered specifier (guardrail failure).
inline std::optional<std::string> androidFormatToWinUi(
    std::string_view text) {
    std::string out;
    for (std::size_t i = 0; i < text.size();) {
        if (text[i] != '%') {
            out += text[i++];
            continue;
        }
        if (i + 1 < text.size() && text[i + 1] == '%') {
            out += '%';
            i += 2;
            continue;
        }
        std::size_t j = i + 1;
        int index = 0;
        bool digits = false;
        while (j < text.size() && text[j] >= '0' &&
               text[j] <= '9') {
            index = index * 10 + (text[j] - '0');
            digits = true;
            ++j;
        }
        if (!digits || j + 1 >= text.size() || text[j] != '$' ||
            index < 1) {
            return std::nullopt;
        }
        out += '{';
        out += std::to_string(index - 1);
        out += '}';
        i = j + 2; // skip $ and conversion char
    }
    return out;
}

// ---- Catalog validation -------------------------------------
struct CatalogEntry {
    std::string domain; // e.g. strings_shell.xml / strings.xml
    std::string key;
    std::string text;
    bool formatted = true;
    bool isPlural = false;
    // Plural quantities present, e.g. {"one", "other"}.
    std::vector<std::string> quantities;
};

struct CatalogVerdict {
    bool ok = true;
    std::vector<std::string> problems;
};

// Duplicate tag:key across ALL files (incl. strings.xml),
// unnumbered args (formatted=false exempt), plurals must
// define one+other, floors >= 400 strings / >= 5 plurals
// when enforceFloors (full-catalog scan).
inline CatalogVerdict validateCatalog(
    const std::vector<CatalogEntry>& entries,
    bool enforceFloors) {
    CatalogVerdict v;
    std::set<std::string> seen;
    int strings = 0;
    int plurals = 0;
    for (const auto& e : entries) {
        const std::string id =
            (e.isPlural ? "plurals:" : "string:") + e.key;
        if (e.key.empty()) {
            v.ok = false;
            v.problems.push_back("empty key in " + e.domain);
        }
        if (!seen.insert(id).second) {
            v.ok = false;
            v.problems.push_back("duplicate " + id);
        }
        if (e.formatted && hasUnnumberedFormatSpecifier(e.text)) {
            v.ok = false;
            v.problems.push_back("unnumbered format in " + id);
        }
        if (e.isPlural) {
            ++plurals;
            bool one = false;
            bool other = false;
            for (const auto& q : e.quantities) {
                if (q == "one") one = true;
                if (q == "other") other = true;
            }
            if (!one || !other) {
                v.ok = false;
                v.problems.push_back(
                    "plurals missing one/other: " + id);
            }
        } else {
            ++strings;
        }
    }
    if (enforceFloors) {
        if (strings < kMinCatalogStrings) {
            v.ok = false;
            v.problems.push_back("string floor not met");
        }
        if (plurals < kMinCatalogPlurals) {
            v.ok = false;
            v.problems.push_back("plurals floor not met");
        }
    }
    return v;
}

// ---- Coverage guardrail -------------------------------------
inline const std::set<std::string>& exemptExactTokens() {
    static const std::set<std::string> tokens = {
        "L$",
        "FPS",
        "HUD",
        "GLES",
        "PBR",
        "UUID",
        "SLURL",
        "MCP",
        "AO",
        "RLVa",
        "EEP",
        "BOM",
        "LSL",
        "LOD",
        "VRAM",
        "RGB",
        "XYZ",
        "X",
        "Y",
        "Z",
        "W",
        "2D",
        "3D",
        "360\xC2\xB0",
        "UI",
        "IM",
        "ID",
        "IP",
        "URL",
        "HTTP",
        "HTTPS",
        "UDP",
        "TCP",
        "DNS",
        "API",
        "JSON",
        "GLSL",
        "GLB",
        "DAE",
        "PNG",
        "JPEG",
        "J2K",
        "WAV",
        "OGG",
        "BVH",
        "ANIM",
        "COLLADA",
        "glTF",
        "MFA",
        "TOTP",
        "1x",
        "2x",
        "4x",
        "MS",
        "KB",
        "MB",
        "GB",
        "Hz",
        "dB",
        "m",
        "km",
        "s",
        "A",
        "B",
        "C",
        "D",
        "L1",
        "L2",
        "R1",
        "R2",
        "LB",
        "RB",
        "LT",
        "RT",
        "D-Pad",
        "L3",
        "R3",
        "Start",
        "Select",
    };
    return tokens;
}
inline const std::set<std::string>& exemptUnits() {
    static const std::set<std::string> units = {
        "m",
        "s",
        "ms",
        "px",
        "dp",
        "KB",
        "MB",
        "GB",
        "FPS",
        "Hz",
        "dB",
        "x",
        "X",
        "Y",
        "Z",
        "L",
    };
    return units;
}

// literalOnlyText: literal segments with interpolations
// stripped (caller strips, as Android's extractor does).
inline bool isNonExemptEnglishLiteral(
    std::string_view literalOnlyText, bool hasInterpolation) {
    std::string trimmed;
    std::size_t b = 0;
    std::size_t e = literalOnlyText.size();
    while (b < e && literalOnlyText[b] == ' ') ++b;
    while (e > b && literalOnlyText[e - 1] == ' ') --e;
    trimmed = std::string(literalOnlyText.substr(b, e - b));
    if (trimmed.empty()) return false;
    if (exemptExactTokens().count(trimmed) != 0) return false;
    std::vector<std::string> words;
    std::string word;
    for (char c : trimmed) {
        const bool alpha = (c >= 'A' && c <= 'Z') ||
                           (c >= 'a' && c <= 'z');
        if (alpha) {
            word += c;
        } else if (!word.empty()) {
            words.push_back(word);
            word.clear();
        }
    }
    if (!word.empty()) words.push_back(word);
    if (words.empty()) return false;
    if (hasInterpolation) {
        bool allUnits = true;
        for (const auto& w : words) {
            if (exemptUnits().count(w) == 0) allUnits = false;
        }
        if (allUnits) return false;
    }
    return true;
}

struct CoverageVerdict {
    double coverage = 0.0;
    bool ok = false;
};
inline CoverageVerdict coverageVerdict(int localizedCalls,
                                       int hardcodedNonExempt,
                                       int uiFiles) {
    CoverageVerdict v;
    const int total = localizedCalls + hardcodedNonExempt;
    if (total <= 0 || uiFiles < kMinUiFiles) return v;
    v.coverage = static_cast<double>(localizedCalls) /
                 static_cast<double>(total);
    v.ok = v.coverage >= kMinCoverage;
    return v;
}

// ---- Plurals + fallback -------------------------------------
enum class PluralCategory { Zero,
                            One,
                            Two,
                            Few,
                            Many,
                            Other };

// CLDR cardinal rules for the locales in play: en one iff
// n==1; fr one iff n==0 or 1; ja always other. Unknown
// locales use the en rule until their catalog lands (the
// fallback chain then serves en text anyway).
inline PluralCategory selectPluralCategory(
    std::string_view locale, long long count) {
    const std::string_view lang = locale.substr(0, 2);
    if (lang == "ja") return PluralCategory::Other;
    if (lang == "fr") {
        return (count == 0 || count == 1)
                   ? PluralCategory::One
                   : PluralCategory::Other;
    }
    return count == 1 ? PluralCategory::One
                      : PluralCategory::Other;
}
inline std::string_view pluralCategoryName(PluralCategory c) {
    switch (c) {
    case PluralCategory::Zero:
        return "zero";
    case PluralCategory::One:
        return "one";
    case PluralCategory::Two:
        return "two";
    case PluralCategory::Few:
        return "few";
    case PluralCategory::Many:
        return "many";
    case PluralCategory::Other:
        return "other";
    }
    return "other";
}

// Per-key fallback chain: requested locale -> language-only
// -> default en. Returns the locale that should serve the
// key given which locales define it; never the key itself.
inline std::string resolveLocaleForKey(
    std::string_view requested,
    const std::set<std::string>& localesDefiningKey) {
    const std::string req(requested);
    if (localesDefiningKey.count(req) != 0) return req;
    const std::size_t dash = req.find('-');
    if (dash != std::string::npos) {
        const std::string lang = req.substr(0, dash);
        if (localesDefiningKey.count(lang) != 0) return lang;
    }
    return std::string(kDefaultLocale);
}

// Plural text fallback: selected category in serving locale
// -> other in serving locale -> en other. Inputs are the
// quantity->text maps (empty map = locale lacks the key).
inline std::optional<std::string> resolvePluralText(
    PluralCategory selected,
    const std::vector<std::pair<std::string, std::string>>&
        serving,
    const std::vector<std::pair<std::string, std::string>>&
        fallbackEn) {
    const std::string want(pluralCategoryName(selected));
    for (const auto& kv : serving) {
        if (kv.first == want) return kv.second;
    }
    for (const auto& kv : serving) {
        if (kv.first == "other") return kv.second;
    }
    for (const auto& kv : fallbackEn) {
        if (kv.first == "other") return kv.second;
    }
    return std::nullopt;
}

// Pseudolocale is a DEBUG-only surface (Android debug
// buildType); Release must never offer en-XA.
inline bool pseudoLocaleAllowed(bool debugBuild) {
    return debugBuild;
}

// ---- Self-test ----------------------------------------------
struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult localizationCatalogSelfTest() {
    SelfTestResult r;
    const auto check = [&r](bool ok) {
        ++r.checks;
        if (!ok) ++r.failures;
    };

    int sumStrings = 0;
    int sumPlurals = 0;
    for (const auto& d : kDomains) {
        sumStrings += d.strings;
        sumPlurals += d.plurals;
    }
    check(sumStrings == kTotalStrings && kTotalStrings == 754);
    check(sumPlurals == kTotalPlurals && kTotalPlurals == 8);
    check(kPluralKeys.size() == 8);
    check(kDomains[0].strings == 226 && kDomains[4].strings == 58);

    // Format policy.
    check(!hasUnnumberedFormatSpecifier("Hello %1$s, %2$d new"));
    check(hasUnnumberedFormatSpecifier("Hello %s"));
    check(hasUnnumberedFormatSpecifier("100%d done"));
    check(!hasUnnumberedFormatSpecifier("100%% done"));
    check(!hasUnnumberedFormatSpecifier("no args at all"));
    check(maxFormatArgIndex("%1$s %3$s") == 3);
    check(maxFormatArgIndex("plain") == 0);
    check(maxFormatArgIndex("%s") == -1);
    check(maxFormatArgIndex("%% %2$d") == 2);
    const auto conv = androidFormatToWinUi("%1$s paid %2$d L$ (%%)");
    check(conv.has_value() && *conv == "{0} paid {1} L$ (%)");
    check(!androidFormatToWinUi("bad %s").has_value());
    const auto conv7 = androidFormatToWinUi("%7$s");
    check(conv7.has_value() && *conv7 == "{6}");

    // Catalog validation.
    std::vector<CatalogEntry> good;
    good.push_back({"strings_shell.xml", "a_key", "Hi %1$s", true, false, {}});
    good.push_back({"strings_world.xml", "world_gesture_step_count", "%1$d steps", true, true, {"one", "other"}});
    good.push_back({"strings_settings.xml", "pct_key", "below 10% free", false, false, {}});
    check(validateCatalog(good, false).ok);
    std::vector<CatalogEntry> dup = good;
    dup.push_back({"strings.xml", "a_key", "again", true, false, {}});
    check(!validateCatalog(dup, false).ok);
    std::vector<CatalogEntry> badPlural;
    badPlural.push_back({"strings_social.xml", "p_key", "%1$d", true, true, {"other"}});
    check(!validateCatalog(badPlural, false).ok);
    std::vector<CatalogEntry> badFmt;
    badFmt.push_back({"strings_shell.xml", "f_key", "Hi %s", true, false, {}});
    check(!validateCatalog(badFmt, false).ok);
    check(!validateCatalog(good, true).ok); // floors unmet

    // Coverage guardrail + exemptions.
    check(coverageVerdict(950, 50, 55).ok);
    check(!coverageVerdict(949, 51, 55).ok);
    check(!coverageVerdict(100, 0, 54).ok); // file floor
    check(!coverageVerdict(0, 0, 60).ok);
    check(!isNonExemptEnglishLiteral("L$", false));
    check(!isNonExemptEnglishLiteral("RLVa", false));
    check(!isNonExemptEnglishLiteral("123 : 45", false));
    check(!isNonExemptEnglishLiteral(" m", true));
    check(isNonExemptEnglishLiteral("Teleport home", false));
    check(isNonExemptEnglishLiteral(" nearby", true));

    // Plurals + fallback.
    check(selectPluralCategory("en", 1) == PluralCategory::One);
    check(selectPluralCategory("en", 0) == PluralCategory::Other);
    check(selectPluralCategory("en-US", 2) ==
          PluralCategory::Other);
    check(selectPluralCategory("fr", 0) == PluralCategory::One);
    check(selectPluralCategory("fr", 2) == PluralCategory::Other);
    check(selectPluralCategory("ja", 1) == PluralCategory::Other);
    check(resolveLocaleForKey("fr-CA", {"en", "fr"}) == "fr");
    check(resolveLocaleForKey("de-DE", {"en"}) == "en");
    check(resolveLocaleForKey("ja", {"en", "ja"}) == "ja");
    const std::vector<std::pair<std::string, std::string>> fr{
        {"other", "autre"}};
    const std::vector<std::pair<std::string, std::string>> en{
        {"one", "one"}, {"other", "other"}};
    const auto p1 = resolvePluralText(PluralCategory::One, fr, en);
    check(p1.has_value() && *p1 == "autre");
    const std::vector<std::pair<std::string, std::string>> none;
    const auto p2 =
        resolvePluralText(PluralCategory::One, none, en);
    check(p2.has_value() && *p2 == "other");
    check(pseudoLocaleAllowed(true));
    check(!pseudoLocaleAllowed(false));
    check(kDefaultLocale == "en" && kPseudoLocale == "en-XA");
    check(kBaseLocales[1] == "fr" && kBaseLocales[2] == "ja");

    return r;
}

} // namespace linkpoint::localization_catalog
