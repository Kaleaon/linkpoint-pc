# Mirror cycle 458 — Windows leg (457B localization call-site migration)

Target: Android PR #115 localization sub-chunk B — call-site
migration to the catalog pinned in cycle 457A
(`LocalizationCatalogPolicy.h`, feature
188999315f0a0a76770556d2035a2c4719290bd8, HEAD catalog delta
6030ffad). Windows parameters: C++/WinUI 3 `.resw` +
MRT Core `ResourceLoader` / `x:Uid`, not a copy of Compose
`stringResource`. The Kotlin bridge surface in
`app/src/main/kotlin/app/linkpoint/pc/` is credited as the
existing desktop surface; this chunk migrates the WinUI shell
call sites, it does not rewire the bridge.

## Catalog import (738 HEAD entries mapped to .resw keys)

- `winui/app-shell-catalog-manifest.json` — import manifest of
  the Android HEAD catalog: 738 strings (shell 223, settings
  156, world 153, social 148, commerce 58) + 8 plurals, en
  only (PR #115 ships no translations), with the Windows
  mapping pinned in `windowsMapping`.
- `winui/generate_resw.py` extended: en merges the manifest
  beside the U-63 base catalog — snake_case keys unchanged,
  plurals as `<key>.one` / `<key>.other` (`.resw` has no
  plurals element; quantity selection stays shell code per
  457A), Android `%N$s`/`%N$d` converted to `{N-1}`, `%%` to
  `%`, the one `formatted=false` literal-% entry preserved,
  Android `\'`/`\"` unescaped. Five Windows-shell keys added
  (`MainTitle.Text` for `x:Uid`, greeting, catalogue label,
  source lines). Count drift / key collision / plural without
  one+other are hard generator failures.
- Result: `Strings/en/Resources.resw` 1105 entries
  (346 U-63 dotted + 738 shell + 16 plural variants + 5
  Windows-shell); `fr`/`ja` unchanged at 346 U-63 entries —
  shell keys fall back per-key to en, the 346-entry fr/ja
  completeness is NOT claimed for the shell catalog. Only en
  is PRIResource-registered (cycle-450 pin stands). The two
  key spaces stay distinct and are never merged or renamed
  into each other.

## Call-site migration

- `MainWindow.xaml`: hardcoded `Text="Linkpoint"` removed;
  title TextBlock resolves via `x:Uid="MainTitle"`.
- `MainWindow.xaml.cpp`: all UI strings resolve via
  `LoadLocalizedString` over the MRT Core `ResourceLoader`
  (dotted/slashed id candidates retained — the PRI id form is
  still unproven from this VM), `{0}` substitution for the
  catalogue label (GetString does no formatting), brand-name
  fallback only, PRI failure reported via debug output plus
  the localized fallback-source line. No hardcoded English UI
  literals remain in the WinUI shell.

## Coverage scan analogue (>= 95%)

`sweep.py` loc458 section scans the WinUI shell (XAML
Text/Content/Header/Title/PlaceholderText literals + C++
`.Text(L"...")`/`Title(L"...")` literals) against localized
call sites (`x:Uid` + `LoadLocalizedString` key literals),
with Android's exemption classes (exact technical tokens,
non-alphabetic, empty) plus the Linkpoint brand name. It
asserts coverage >= 0.95, the manifest/resw counts above,
plural pairs, no unconverted `%N$` args, and fr/ja pinned at
346. Scope honesty: the WinUI shell is one window today, so
100% here is a small-surface result — the scan is the
guardrail that keeps future panels honest as they land, the
same role `UiLocalizationCoverageTest` plays on Android.
The Kotlin bridge panels are not yet under this scan.

UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile here; host
generator round-trip (`generate_resw.py --check-only`) +
sweep scan only. No live ResourceLoader/PRI call is claimed;
the dotted-vs-slashed resource-id question and the en PRI
path still need Joe's first Windows run.

## Catch-up

- fr/ja shell translations + PRI registration once en PRI is
  proven on Windows; plural quantity selection call site when
  a count surface lands in the shell; coverage scan extended
  to the Kotlin bridge panels; MSVC compile; push waits
  Shout-fix re-chain onto pc head 9637acf8 + signer gate
  (Windows loop owns it, not re-asked).
