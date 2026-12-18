# Theming & design parity — Windows vs Android vs other viewers

Status: landed in the bridge app (Theme.kt, AppearancePanel.kt,
AppConfig palette/layout, Main.kt wiring, SelfTest runThemeChecks).
Verification: standalone kotlinc build + full selftest in the build
sandbox (Linux). Windows run: PENDING Joe's PC — never presented as a
Windows build/run proof.

## The gap this closes

Before this work the Windows bridge had **no theme system**:

- default Swing look-and-feel everywhere,
- two hard-coded chat colours in Main.kt,
- a "High contrast theme" checkbox visible but **disabled**, with the
  note that no Ktheme variant was minted (Main.kt, U-74 section).

Android has had the full design system since the layout-pack landing:

- 56 Ktheme colour packs (`Palettes.kt`) × 17 layout packs
  (`LayoutPacks.kt`) at Android 853f4c00, orthogonal — geometry ⊥ colour (design §7),
- live switching from the login screen **and** the viewer header
  (`AppearancePicker.kt`, a bottom sheet), plus the Settings screen,
- persisted in Prefs under the keys `palette` / `layout`,
- WCAG 2.1 contrast enforcement in the scheme builder
  (`Theme.kt` + `ColorContrast.kt`): text 4.5, chrome 3.0, and the
  LCARS void rule (pure-black background, light-palette ink swap).

This tree now carries the full **64 × 21 = 1,344** canonical Android theme
catalog generated directly from schema v4 `canonical-tokens.json` (pinned to
`linkpoint-android` `06c0d6bdc6ad4a9395103ac1417830a84d006a40` / upstream
`linkpoint-design` `193e7795`): all 64 canonical palettes, all 21 layout packs
(including `SWISS`, `BRUTALIST`, `SKEUOMORPH`, and `CYBERPUNK`), 60 palette
aliases, 16 layout aliases, all 13 `FEATURED_COMBOS` led by
`cyberpunk_vaporwave`, all 21 `LpLayoutModel.GEOMETRY` entries, all 21
`PcAppearancePicker` wireframes, the upgraded Swing `AppearancePanel` with the
interactive **Custom Theme Studio**, and the `PcChromeHost` docked chrome
adapter.

## Canonical Token Codegen Pipeline

- **Source of truth:** `app/src/main/design-tokens/canonical-tokens.json` (schema v4).
- **Generator:** `tools/generate-design-tokens.py` (Python 3 stdlib only, works cleanly with standalone `kotlinc` builds in `app/build.sh` and `app/build-windows.ps1`).
- **Generated files:**
  - `app/src/main/kotlin/app/linkpoint/pc/GeneratedCanonicalPalettes.kt` (`CanonicalPalettes`: 64 palettes, 60 aliases, 64 family assignments)
  - `app/src/main/kotlin/app/linkpoint/pc/GeneratedCanonicalLayoutPacks.kt` (`CanonicalLayoutPacks`: 21 layout packs, 16 aliases)
- **CI drift gate:** `.github/workflows/ci.yml` runs `python3 linkpoint-pc/tools/generate-design-tokens.py --check-only` on every pull request and fails if generated Kotlin drifts from `canonical-tokens.json`.

## What the Windows bridge now carries (1:1)

| Piece | Android | Windows bridge now |
|---|---|---|
| Colour packs | 64 in `CanonicalPalettes` (schema v4) | 64 in `PcPalettes.ALL` — generated verbatim from `canonical-tokens.json`, 60 canonical aliases, family partition `18/10/19/17` |
| Layout packs | 21 in `CanonicalLayoutPacks` (schema v4) | 21 in `PcLayoutPacks.ALL` — generated verbatim from `canonical-tokens.json`, 16 canonical aliases, all 21 have dedicated `LpLayoutModel.GEOMETRY` entries and `PcNavChrome` branches |
| Palette families | 5 (`PaletteFamily`) | 5 (`PcPaletteFamily`) — canonical grouping (`18/10/19/17` across the 4 concrete groups) |
| Contrast | `ColorContrast` (Compose) | `PcColorContrast` — same WCAG math ported to `java.awt.Color` (all 64 × 21 = 1,344 pairs verified: text ≥ 4.5, chrome ≥ 3.0) |
| Scheme resolution | `buildLinkpointColorScheme` + extra tokens, void rule | `PcTheme.resolve` — same void rule, contrast floors, and active `PcCustomTheme` override via `PcCustomThemeCodec.mergeWithPalette` |
| Custom Theme Studio | `CustomTheme.kt` + `CustomThemeStudioSection.kt` | Pure-Kotlin v1 codec (`PcCustomTheme.kt`: 15 editable tokens, derived surface tokens, 34 WCAG AA contrast pairs, 500 KB JSON validator, `linkpoint://theme/` base64url share links) + interactive Swing studio tab in `AppearancePanel` |
| Picker | Bottom sheet from login + header + Settings | Upgraded `AppearancePanel` (live design preview card, all 13 `FEATURED_COMBOS` chips led by `cyberpunk_vaporwave`, direct `Graphics2D` wireframes for all 21 packs, conditional CRT & glass switches, Custom Theme Studio tab, `PcMovementPad` reset to `NEUTRAL`) reachable from Login and Settings (`Appearance Studio…`) |
| Docked chrome | Adaptive nav chrome (TOP / LEFT / BOTTOM) + Pip-Boy CRT overlay | `PcChromeHost` in `PcDockedSessionWindow` — movable TOP/LEFT/BOTTOM nav strip driven by `chromePlacementFor(pack)`, pack header styling, optional Pip-Boy CRT overlay (never recolours the 3D OpenGL canvas) |
| Persistence | Prefs `palette` / `layout` / `custom_theme_json` / `custom_theme_active` | AppConfig properties `palette` / `layout` / `custom_theme_json` / `custom_theme_active` / `crt_effects_enabled` / `glass_effects_enabled`, canonical alias normalization, fail-open on corrupt custom theme JSON |
| Tests | Android theme + custom theme unit tests | `SelfTest.runThemeChecks`, `runCustomThemeChecks`, `runMirrorCycle350/355/370`, `runO5LayoutPackSwitchChecks` — 64×21 contrast sweep, 60+16 alias normalization, 13 featured combos, custom theme validation/contrast/share-link/persistence checks |

## Parity with other viewers

- **Firestorm / official SL viewer / Alchemy / Singularity** all ship
  a skin/theme choice in Preferences (Firestorm: Preferences → Skins;
  the official viewer: a small set of built-in skins). Linkpoint PC
  now meets that bar — a theme picker reachable before login and
  in-session — and exceeds it in range: 56 colour packs × 17 layout
  packs = 952 combinations, against a handful of fixed skins, with
  contrast enforced rather than assumed.
- **LCARS / Zune labelling rule (Joe, Nov 28, 2026)** holds: the
  layout pack keeps its design name "Sweep Console" with the LCARS
  subtitle, the Metro pack is the Zune-lineage Metro (top pivot),
  and no flavour text replaces real names — picker rows show the
  pack's real name, key, and note.

## Contrast follow-up — Android 1440e2c4 parity (Session 282)

Android's `1440e2c4` ("Theme compliance for Dec features") fixed two
defects the Session 280 landing inherited, and this bridge now carries
both fixes:

- **Status tokens enforced on the elevated panel container.** `PcTheme.resolve`
  gained a `statusToken()` helper: ok/warn/info/badge are enforced at the
  3.0 chrome floor against `surf2` in addition to bg/surf (worst case
  before the fix was 1.97:1 — ok, forest × polished). The resolved
  tokens also gained their matched on-colours (`onOk`/`onWarn`/`onInfo`,
  `bestOnColor(token, bg, ink)` as in Android's extra colours).
- **Matched on-colour helper.** `PcTheme.onColorFor(accent)` maps an
  accent slot to its matched on-colour (sec→onSec, sec2→onSec2,
  err→onErr, ok→onOk, warn→onWarn, info→onInfo, bdg→onBdg, else
  onPri) — the bridge's panel-title / active-chip equivalent of
  Android's `ColorScheme.onColorFor`. The bridge's one live use is the
  chat styles: the old hard-coded `Color.GRAY` / fixed-hex message
  styles are gone, replaced by theme-derived styles computed fresh
  from the current theme (system/history → ink2; object → info,
  outgoing → ok, both lifted to the 4.5 text floor by
  `PcTheme.chatTextColor`, since the tokens themselves are
  chrome-enforced at 3.0 and body text needs 4.5).
- **Pairings check.** `SelfTest.runThemeChecks` gained the
  Dec-feature chrome pairings check (Android's
  `decFeatureChromePairingsMeetContrastAcrossMatrix`): accent slots as
  text, status tokens vs surf2, matched on-colours at 90% alpha over
  surf2, chat body text at the text floor, text over the two
  translucent-surface blends the bridge can express (status strip
  78%, picker tile 35%), and LCARS void accents — all across the
  34×10 matrix at Android's 2.95 / 4.45 floors. The buy-drawer and
  incident-strip pairings have no PC token analogue (no
  secondary/error container tokens) and a probe showed the nearest
  blends do not hold the text floor, so they are not asserted.

No palette values changed — `1440e2c4` touched enforcement only.

## Mirror cycle 337 — 10 new palettes + 4 new layout packs (Android a60b1d1c)

Android a60b1d1c ("feat(viewer): add new UI layout packs and movement
preferences", parent cea65f1a) grew the theme set 41 → 51 palettes and
8 → 12 layout packs, with no changes to the existing 41 palettes'
token values (verified by diffing the cea65f1a and a60b1d1c blobs).
This leg mirrors the theme data only — movement preferences, the
touch joystick, and the rest of a60b1d1c are queued follow-ups.

- New palettes, token values verbatim from `Palettes.kt` at a60b1d1c:
  cyber_ice, lcars_picard, liquid_sky, pipboy_amber, pipboy_blue,
  pipboy_green, pipboy_manual, pipboy_white, stargate_destiny,
  synthwave (23 tokens each). Families per Android's `family()` at
  a60b1d1c: cyber_ice / pipboy_green / pipboy_blue / pipboy_white /
  synthwave → TERMINAL & NEON; lcars_picard / pipboy_amber /
  stargate_destiny → CONSOLE & AMBER; liquid_sky / pipboy_manual are
  light → DAYLIGHT. Bridge group sizes are now 10 / 7 / 10 / 7.
- New layout packs, geometry verbatim from `LayoutPacks.kt` at
  a60b1d1c: PIP_BOY (key `pipboy`, corners 2/3/4, border 1.5,
  monospace, uppercase), STARGATE (key `stargate`, corners 4/6/10,
  border 1.25, uppercase), LIQUID_GLASS (key `liquid_glass`, corners
  16/22/28, border 1), M3_EXPRESSIVE (key `m3_expressive`, corners
  12/20/28, border 1). `PcLayoutPack.borderWidth` is now Float so the
  fractional 1.5 / 1.25 carry exactly; the six older packs keep their
  values (1f / 1f / 0f / 0f / 1f / 1f).
- Android's six new `FeaturedDesignCombo` entries have no Windows
  equivalent (the bridge has no featured-combo surface) and are not
  mirrored; noted as a follow-up, not a gap in the pack data.
- Re-chain note: this tree is pre-D220 (24 base palettes), so this
  commit lands 24 → 34 palettes and 6 → 10 packs locally. Mirror
  cycle 355 adds the 4 featured-combo palettes locally (34 → 38);
  all four already exist on remote pc main with identical values
  (verified via the GitHub API read of head 9637acf8), so on
  re-chain they dedupe. Remote pc main already carries 35 (24 + 11:
  cobalt, gold, lcars_tng, metro_cyan, metro_zune, stargate_atlantis,
  stargate_sg1, material_design, material_design_dark, liquid_glass,
  liquid_glass_dark — head 9637acf8, tree 3c55b851); on re-chain the
  same delta lands as 35 → 45 palettes, 6 → 10 packs
  (45 × 10 = 450 combinations). Still unported after this leg: the
  six A2 palettes (celestial, cyberv, frost, obsidian_copper,
  parchment, phosphor) and layout packs ORBITAL + COMPACT. The four
  new packs resolve to polished geometry in `PcLayoutModel` via its
  documented unknown-pack fallback until a geometry pass assigns
  them their own entries.
- Verification this cycle: Python replication of `PcTheme.resolve`
  + every SelfTest theme assertion over the 34×10 matrix (see the
  cycle-337 verification note in the Windows STATE.md) — no kotlinc
  build was run (memory gate: ~1 GB available, a sibling Quest
  compile in flight). UNVERIFIED-ON-WINDOWS until Joe runs it.

## Honest limits

- Swing paints some controls through the platform look-and-feel.
  `PcTheme.apply` sets UIManager defaults (windows opened afterwards
  inherit in full) and `PcTheme.applyTo` recolours an open window
  tree live — containers, labels, buttons, tabs, lists, text fields.
  Native-drawn title bars and scroll bars follow the OS, as in any
  Swing app.
- In the docked session window (`PcDockedSessionWindow`), `PcChromeHost`
  now moves the navigation strip between `TOP`, `LEFT`, and `BOTTOM`
  slots according to `chromePlacementFor(pack)`, applies pack header
  styling, and renders the optional Pip-Boy CRT scanline overlay over
  chrome only. The legacy `JTabbedPane` fallback remains available when
  the docked layout flag is off. AGSL shaders remain Android-only and
  are never faked in Swing.
- The 3D view (OpenGL canvas, Windlight-driven) and chat name colours
  (accessibility-owned, U-74 colourblind cues) are not recoloured by
  the theme — on Android the 3D world likewise keeps its environment
  colours; only UI chrome is themed.
- No Windows run yet: proof is kotlinc compile + selftest on Linux,
  labelled UNVERIFIED-ON-WINDOWS until Joe runs the next release.

## Mirror cycle 370 — 5 classic-app palettes + 5 packs + glass toggle (Android 853f4c00)

Android 853f4c00 ("feat(materials): enable depth culling and correct
sky dome clipping", v2.0.0.107) grew the theme set 51 → 56 palettes
and 12 → 17 layout packs. This leg mirrors the theme data only —
the materials/renderer half landed in mirror cycle 369; the
ClassicAppShells / LiquidGlassShaders / SkinNativeControls surfaces
and the screen deltas are design-gated and NOT implemented here
(see winui/mirror370-windows-followup.md).

- New palettes, token values verbatim from `Palettes.kt` at
  fe51689d: winamp_classic, aero_aurora, xmb_wave, win95_classic,
  aqua_pinstripe (23 tokens each). Families per Android's
  `family()` at 853f4c00: winamp_classic → TERMINAL & NEON,
  aero_aurora → CONSOLE & AMBER, xmb_wave → METAL & JEWEL,
  win95_classic / aqua_pinstripe are light → DAYLIGHT. Bridge
  group sizes are now 12 / 10 / 11 / 10.
- New layout packs, geometry verbatim from `LayoutPacks.kt` at
  fe51689d: WINAMP (key `winamp`, corners 0/1/2, border 1.5,
  monospace, uppercase, spacing 8, letter 1.1), WIN95 (key
  `win95`, corners 0/0/0, border 1.5, sans, spacing 8, letter
  0.0), FRUTIGER_AERO (key `frutiger_aero`, corners 10/14/18,
  border 1, spacing 10, letter 0.2), PSP_XMB (key `psp_xmb`,
  corners 8/12/16, border 0.75, spacing 10, letter 0.45),
  MAC_AQUA (key `mac_aqua`, corners 8/12/16, border 1, spacing
  10, letter 0.15). New `PcNavChrome` values WINAMP_CLASSIC,
  WIN95_CLASSIC, FRUTIGER_AERO, PSP_XMB, MAC_AQUA (15 total);
  LIQUID_GLASS subtitle updated to the frosted-glass wording.
- Glass effects: Android `Prefs.glass_effects_enabled` (default
  true) + `LinkpointTheme.glassEffectsEnabled` land as
  `AppConfig.glassEffectsEnabled` (persisted, default true) and
  `PcTheme.glassEffectsActive(layout, enabled)` — the toggle gates
  the Windows glass treatment via `PcNavChrome.supportsGlassEffects()`
  (true for LIQUID_GLASS, FRUTIGER_AERO, MAC_AQUA, BOTTOM_DOCK,
  PSP_XMB); AGSL shaders are Android-only and are never faked here.
  The picker gains the GLASS ON / GLASS OFF live-preview badge and
  the glass switch row (testTag `appearance_glass_effects_switch`),
  and FEATURED_COMBOS grows 6 → 11 with the five classic-app
  combos, reordered to Android's 853f4c00 list order
  (liquid_glass_light first; metro_zune_hd omitted — its
  `metro_zune` palette is not in the Windows tree).
- Geometry tables (`PcNavChromeGeometry`, `PcSettingsThemeStyle`)
  carry the 5 new chromes' branches verbatim from
  ThemedToolChrome.kt / WorldChatBar.kt / AdaptiveSplitCockpit.kt
  at fe51689d, under the bridge's token-collapse rules
  (surfaceContainer → surf, surfaceContainerLow → surf, G348-2).
  The bevel3D / frutigerAeroGloss / silk-wave / pinstripe /
  traffic-light surface modifiers have no bridge equivalent —
  geometry only, not shaders. The 5 new wireframe arms are not
  modelled (Compose drawCircle / drawPath; PcWireframeOp has only
  Rect / RoundRect / Line).
- Re-chain note: this tree is pre-D220 (24 base palettes), so this
  commit lands 38 → 43 palettes and 10 → 15 packs locally. On
  re-chain the same delta lands as 45 → 50 palettes, 10 → 15 packs
  (50 × 15 = 750 combinations). Still unported after this leg: the
  six A2 palettes (celestial, cyberv, frost, obsidian_copper,
  parchment, phosphor) and layout packs ORBITAL + COMPACT, plus
  metro_zune_hd (its `metro_zune` palette is not in the Windows
  tree).
- Verification this cycle: Python replication of `PcTheme.resolve`
  + every SelfTest theme assertion over the 43×15 matrix (see the
  cycle-370 verification note in the Windows STATE.md) — no kotlinc
  build was run (memory gate: ~1.4 GB available). UNVERIFIED-ON-WINDOWS until Joe runs it.
