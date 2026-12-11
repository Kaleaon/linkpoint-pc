# Mirror cycle 457A — Windows leg (localization catalog/policy)

Target: Android PR #115 "Localize Compose UI strings, model labels,
plurals, and add CI localization guardrails", feature
188999315f0a0a76770556d2035a2c4719290bd8, merge
e3216501e0ee95051ffc1120cab20eb5f1b377e1 (66 files +2168/-873,
extracted via PAT route, GH_LIMIT=1000000). Sub-chunk A ONLY:
string catalog + coverage guardrail + plurals/format/fallback
policy. Call-site rewiring is 457B (next cycle), not done here.

## Android contract pinned

- Five domain catalogs in res/values/ (default locale only; the
  PR adds no values-<lang> translations): shell 226, world 154,
  settings 159, social 157, commerce 58 = 754 strings, keys
  unique across all five; guardrail also scans strings.xml for
  tag:name duplicates across all six files.
- 8 plurals, each exactly one+other with %1$d per item:
  upload_cost_linden; chat_group_notice_count,
  chat_group_notices_button, radar_nearby_count_header;
  world_gestures_active_subtitle, world_gestures_active_section,
  world_gestures_inventory_section, world_gesture_step_count.
- Format args numbered positional only (%1$s..%7$s, %1$d/%2$d,
  %% literal); unnumbered specifier = guardrail failure unless
  formatted="false" (one such entry). No translatable="false".
- Guardrail (UiLocalizationCoverageTest): coverage
  localized/(localized+non-exempt hardcoded Text literals)
  >= 95% over >= 55 UI files; exempt technical tokens, unit-only
  interpolated literals, non-alphabetic literals; model layer
  @StringRes + sealed RenderFallbackReason; debug
  isPseudoLocalesEnabled=true (en-rXA); catalog floors
  >= 400 strings / >= 5 plurals.
- Fallback: default values catalog serves every locale whole;
  future per-key fallback to default, never key-as-text.

## Windows landing (local only, NOT pushed)

- `winui/LinkpointWinUI/LocalizationCatalogPolicy.h` — pure C++
  contract: domain counts/plural keys, format validation +
  Android %N$s -> WinUI {N-1} conversion, catalog validation
  (duplicates, unnumbered args, one+other, floors), coverage
  math + exemption sets, CLDR plural selection (en/fr/ja),
  per-key locale fallback chain, plural text fallback,
  debug-only pseudolocale rule, self-test vectors.
- Registered in LinkpointWinUI.vcxproj + .vcxproj.filters;
  sweep.py HEADERS/SELFTESTS + cycle-457 checks.

## Existing Windows i18n credited (extended, not duplicated)

U-63 `winui/generate_resw.py` already generates
Strings/{en,fr,ja}/Resources.resw (346 entries) verbatim from
linkpoint-base core StringKeys/StringsTable; only en is
PRIResource-registered (fr/ja held until en PRI proven on
Windows, cycle-450 pin). That is the base-core catalog; this
header adds the PR #115 app-shell domain catalog policy beside
it. Key spaces stay distinct (base dotted vs app snake_case).

## Windows translation notes

.resw + ResourceLoader (GetForViewIndependentUse off-UI-thread)
/ x:Uid; GetString does no formatting, hence {0}-style
conversion; locale from GlobalizationPreferences with
PrimaryLanguageOverride; .resw has no plurals, so quantity
selection is shell code over "<key>.one"/".other" keys;
pseudolocale en-XA debug-only for clipping checks in resizable
desktop/menu/mouse-keyboard surfaces; access keys/accelerators
exempt like Android technical tokens.

UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile here; host g++
sweep vectors only. No live ResourceLoader call claimed.

## Catch-up / 457B

- 457B: rewire WinUI shell call sites to ResourceLoader/x:Uid,
  generate the app-shell .resw catalogs from the Android domain
  files, wire the coverage scan over XAML/C++ literals.
- fr/ja PRI registration once en PRI path proven on Windows;
  MSVC compile; push waits Shout-fix re-chain onto pc head
  9637acf8 + signer gate (Windows loop owns it, not re-asked).
