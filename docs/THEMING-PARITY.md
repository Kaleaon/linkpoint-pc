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

- 51 Ktheme colour packs (`Palettes.kt`) × 12 layout packs
  (`LayoutPacks.kt`) at Android a60b1d1c, orthogonal — geometry ⊥ colour (design §7),
- live switching from the login screen **and** the viewer header
  (`AppearancePicker.kt`, a bottom sheet), plus the Settings screen,
- persisted in Prefs under the keys `palette` / `layout`,
- WCAG 2.1 contrast enforcement in the scheme builder
  (`Theme.kt` + `ColorContrast.kt`): text 4.5, chrome 3.0, and the
  LCARS void rule (pure-black background, light-palette ink swap).

This tree carries 34 × 10 of that 51 × 12 (see the cycle-337 note
below); the rest is the re-chain gap, not a design gap.

## What the Windows bridge now carries (1:1)

| Piece | Android | Windows bridge now |
|---|---|---|
| Colour packs | 51 in `Palettes.ALL` (Android a60b1d1c) | 34 in `PcPalettes.ALL` — same keys, names, light flags, notes, and all token values verbatim |
| Layout packs | 12 in `LayoutPacks.ALL` | 10 in `PcLayoutPacks.ALL` — same keys, names, subtitles, nav-chrome kinds, corner radii, border widths, void flag, header case, font families, spacing, letter spacing |
| Palette families | 5 (`PaletteFamily`) | 5 (`PcPaletteFamily`) — same grouping rule |
| Contrast | `ColorContrast` (Compose) | `PcColorContrast` — same WCAG math ported to `java.awt.Color` |
| Scheme resolution | `buildLinkpointColorScheme` + extra tokens, void rule | `PcTheme.resolve` — same void rule and contrast floors |
| Picker | Bottom sheet from login + header + Settings | `AppearancePanel` dialog from the login window's APPEARANCE button + Settings · APPEARANCE rows in the session window; live on selection, no Apply step |
| Persistence | Prefs `palette` / `layout`, defaults `ink` / `polished` | AppConfig properties `palette` / `layout`, same defaults, unknown keys fall back the same way |
| Tests | Android theme unit tests | `SelfTest.runThemeChecks` — key/token spot-pins against Android values, 34×10 contrast sweep, void rule, persistence round-trip |

## Parity with other viewers

- **Firestorm / official SL viewer / Alchemy / Singularity** all ship
  a skin/theme choice in Preferences (Firestorm: Preferences → Skins;
  the official viewer: a small set of built-in skins). Linkpoint PC
  now meets that bar — a theme picker reachable before login and
  in-session — and exceeds it in range: 38 colour packs × 10 layout
  packs = 380 combinations, against a handful of fixed skins, with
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
- The layout pack drives fonts, header case, spacing data and the
  void rule in the bridge; it does **not** restructure the session
  window's navigation (still a tabbed pane for every pack — no LCARS
  elbow spine or Metro pivot strip in Swing). The nav-chrome kind is
  carried as data so the WinUI 3 shell, which remains spec-only,
  translates the same contract later — the same parity-reference
  pattern the other bridge panels already follow.
- The 3D view (OpenGL canvas, Windlight-driven) and chat name colours
  (accessibility-owned, U-74 colourblind cues) are not recoloured by
  the theme — on Android the 3D world likewise keeps its environment
  colours; only UI chrome is themed.
- No Windows run yet: proof is kotlinc compile + selftest on Linux,
  labelled UNVERIFIED-ON-WINDOWS until Joe runs the next release.
