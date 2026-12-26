# winui/ — the WinUI 3 shell's home (M3)

> **Parity delivery policy:** Until the WinUI 3 shell reaches feature parity
> and replaces `app/` in `build-release.yml`, **`app/` (and shared
> `linkpoint-base` `commonMain`) is the required Windows delivery target for
> all Android mirror cycles.** Every `*Policy.h` header here must be included
> and vector-tested by `winui/PolicyTests/PolicyTests.cpp` (compiled and run
> under MSVC in `.github/workflows/winui-ci.yml`) and classified in
> [`docs/WINUI-POLICY-TRIAGE.md`](../docs/WINUI-POLICY-TRIAGE.md).

This directory holds the WinUI 3 shell project
(`LinkpointWinUI/LinkpointWinUI.vcxproj`, C++/WinRT, unpackaged and
self-contained — no `Package.appxmanifest`, `AppxPackage=false`) plus
its policy headers and the string catalogue below. `.github/workflows/winui-ci.yml`
compiles the project and all 37 `*Policy.h` headers (via `PolicyHeaderCheck.cpp`)
on `windows-latest` under `/W4` and `NOMINMAX`; however, the shell itself is
still unshipped and the shipped app remains the Kotlin/Swing bridge in `app/`,
which loads nothing from here. See `docs/WINUI-TRANSITION-CONTRACT.md` for
the executable-relative portable storage contract and cutover parity gates. The shell
carries no version of its own: `app.manifest`'s assemblyIdentity mirrors the
bridge's canonical `LINKPOINT_PC_VERSION` (see `docs/SELF-UPDATE.md`).

## Strings/ — the .resw catalogue (U-63)

One `Resources.resw` per shipped catalogue code, under
`Strings/<lang>/Resources.resw` (`en`, `fr`, `ja` in this chunk):

- The folders use the **core catalogue codes** (en/fr/ja), not
  en-US/fr-FR/ja-JP — the 1:1 mapping with
  `LanguageResolver.SUPPORTED` is deliberate, so a shell-side lookup
  needs no translation table. The WinUI project confirms or
  corrects this when it lands; the generator is the only place
  that knows the mapping.
- The files are **generated** by `generate_resw.py` from the U-63
  core inventory (`StringKeys.ALL` for en, the `StringsTable` FR/JA
  maps for fr/ja). **Never hand-edit them** — edit the core
  inventory and regenerate.
- French and Japanese are consumed **verbatim** from the core
  (D63.5 first-pass); this directory never re-translates or "fixes"
  text. Native-speaker review is owed at the core, not here.
- `{name}` placeholders pass through untouched; values are
  XML-escaped by the generator.
- A missing translation is a **hard failure** at generation time,
  not a silent fallback to English — a gap must be visible.
- A new catalogue (German first) joins by adding its folder and
  regenerating — no code change in the resolver, same here.

## Verification

`python3 winui/generate_resw.py --check-only` re-parses the three
`.resw` files and verifies every value against the core maps, the
key sets are identical across languages, and each file holds exactly
`StringKeys.COUNT` entries (346 in this chunk). XML validity alone
is not the claim — value-equality with the core is.

## Honest limits

- These files are **UNVERIFIED-ON-WINDOWS**: no WinUI compile has
  consumed them (no MSVC here). The check above proves the XML
  parses and the values equal the core inventory — it does not
  prove the WinUI resource loader accepts the files. That proof
  waits on Joe's PC run of the WinUI shell.
- The bridge app does not render from these files: its own Swing
  labels stay English (see `LanguagePicker.kt`,
  `LANGUAGE_HONEST_LINE`). The picker sets the preference the core
  and the future WinUI shell use.
