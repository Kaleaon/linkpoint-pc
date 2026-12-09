# Mirror cycle 370 — Theme data: WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 370, local commit on top of
2af2be9a); this document is the WinUI 3 shell's build order for the
same theme-data surface, in the shell's own parameters (mouse +
keyboard, multi-window resizable desktop UI, menu bar, Windows
entitlements/sandbox and file-access conventions).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pins (Kaleaon/Linkpoint-Android 2.0.5 landing 853f4c00
'feat(materials): enable depth culling and correct sky dome
clipping', parent d7557524; remote main fe51689d is a README-only
marker on top; v2.0.0.107 live): the UI-shell half's BOUNDED
theme-data piece only — Palettes.kt (+5), LayoutPacks.kt (+5 packs,
+5 NavChrome values, LIQUID_GLASS subtitle, supportsGlassEffects),
Prefs.kt (glassEffectsEnabled), Theme.kt (LocalGlassEffectsEnabled),
AppearancePicker.kt (combos + glass badge + glass switch),
SettingsThemeStyle.kt / ThemedToolChrome.kt / WorldChatBar.kt /
AdaptiveSplitCockpit.kt (geometry branches). The materials/renderer
half landed in mirror cycle 369.

## What the bridge already carries (landed this cycle)

- 5 new palettes verbatim (23 tokens each): winamp_classic,
  aero_aurora, xmb_wave, win95_classic, aqua_pinstripe — 43
  PcPalettes × 15 PcLayoutPacks = 645 combinations.
- 5 new packs verbatim: WINAMP, WIN95, FRUTIGER_AERO, PSP_XMB,
  MAC_AQUA (+5 PcNavChrome values; LIQUID_GLASS subtitle
  updated to the frosted-glass wording).
- `PcNavChrome.supportsGlassEffects()` — true for LIQUID_GLASS,
  FRUTIGER_AERO, MAC_AQUA, BOTTOM_DOCK, PSP_XMB; false for the
  other 10 Windows chromes (ORBITAL_HUD joins when that pack
  lands). `PcTheme.glassEffectsActive(layout, enabled)` = toggle
  AND predicate.
- `AppConfig.glassEffectsEnabled` (default true, persisted as
  `glass_effects_enabled`, `withGlassEffectsEnabled` copy helper).
- Geometry branches verbatim in `PcNavChromeGeometry` +
  `PcSettingsThemeStyle` (panel header/colors/shape/container/
  border/elevated, hud chip shape/bg/border, section title
  marker, chat bar shape/feed/container/border, cockpit header
  bg, list spacing, button + badge shapes), under the bridge's
  token-collapse rules (surfaceContainer → surf,
  surfaceContainerLow → surf, G348-2).
- Picker: 11 FEATURED_COMBOS (6 + 5 classic-app, in Android's
  853f4c00 list order — liquid_glass_light first, metro_zune_hd
  omitted since its palette is not in this tree), GLASS ON /
  GLASS OFF live-preview badge for glass-capable non-PipBoy
  packs, glass switch row (testTag
  `appearance_glass_effects_switch`).

## WinUI 3 build order

1. **Glass toggle wiring.** Bind the Appearance-panel glass
   switch row to `AppConfig.glassEffectsEnabled` via
   `withGlassEffectsEnabled` (copy + save), mirroring Android
   ViewerHost.setGlassEffectsEnabled (prefs write + StateFlow
   update). The toggle gates `PcTheme.glassEffectsActive` — the
   WinUI glass treatment (translucent acrylic/mica chrome on
   glass-capable packs). AGSL shaders are Android-only: NEVER
   fake an AGSL shader on Windows; the toggle gates the WinUI
   treatment only.
2. **Glass badge + switch row in the WinUI Appearance panel.**
   Render the live-preview GLASS ON / GLASS OFF badge (accent
   info when on, onSurfaceVariant when off) for glass-capable
   non-PipBoy packs, and the glass switch row with the exact
   title "Refractive glass & specular blur", summary
   "Translucent glass chrome on glass-capable packs — WinUI
   treatment, never an AGSL shader", testTag
   `appearance_glass_effects_switch`. Visible only when the
   pack supports glass and the toggle callback exists.
3. **Featured-combo strip.** Render the 11 combos (Android
   order) with the existing chip contract (selected: primary
   container @0.65 bg, 1.5dp primary border, bold label;
   unselected: surfaceContainerLow bg, 1dp outlineVariant
   border; three 10dp bg/pri/sec swatches; one tap applies
   layout + palette together, joystick/pad reset to NEUTRAL
   first — gap G350-5, cycle-346 rule).
4. **Geometry tables → WinUI chrome.** Translate the
   `PcNavChromeGeometry` tables for the 5 new chromes into the
   WinUI panel header / hud chip / chat bar / cockpit header
   rendering (same values the bridge pins; see the
   SelfTest cycle-370 checks for the exact numbers). The
   WINAMP titlebar (grooved metallic mini titlebar, uppercase
   Black title, 12×4 accent bar, divider) and WIN95 titlebar
   (vibrant accent fill, bold title, 3D raised square close
   button) are WinUI-native XAML, not Compose.
5. **Surface modifiers — WinUI equivalents, not shaders.**
   The Android Compose modifiers have no bridge equivalent;
   each needs a WinUI-native treatment, decided per pack:
   - WINAMP `bevel3D` (grooved 3D bevel) → WinUI `Border` with
     a two-tone highlight/shadow edge, or a `ThemeResource`
     bevel brush.
   - FRUTIGER_AERO `frutigerAeroGloss` (radial gradient +
     white 0.18f top gloss) → WinUI `LinearGradientBrush` /
     `RadialGradientBrush` overlay, white @0.18 top fade.
   - PSP_XMB `silkWave` (faint diagonal wave stripes, white
     0.06f, 26dp spacing) → WinUI tiled `LinearGradientBrush`
     stripes at 26dp spacing, white @0.06.
   - MAC_AQUA `pinstripe` (vertical stripes, primary 0.10f,
     3dp width / 2dp spacing) → WinUI tiled brush, primary
     @0.10, 3dp on / 2dp off.
   - MAC_AQUA traffic-light orbs (red/yellow/green circles,
     11dp, in the header) → WinUI `Ellipse` trio in the header
     row (close/minimize/zoom glyphs; behaviour is the shell's
     call — on Windows they are window chrome, not macOS
     traffic lights).

## Design-gated — NOT in this cycle (no design contract exists)

- `ClassicAppShells.kt` (+1216 lines): WinampShell, Win95Shell,
  FrutigerAeroShell, PspXmbShell, MacAquaShell — the full shell
  surfaces for the 5 new packs. Design lands first per Joe's
  rule (NEW-VERSION-DESIGN.md and the design branch tip: zero
  hits); the bridge models only their geometry tables, not the
  shells. `PcDesignPackShells.shellFor` returns null for all 5
  new chromes until the design contract exists.
- `LiquidGlassShaders.kt` (+719): the AGSL refractive-glass
  shaders. Android-only by construction; the WinUI equivalent
  is item 1 above (acrylic/mica), never a port of the AGSL.
- `SkinNativeControls.kt` (+927): the skinned native-control
  surfaces. Design-gated the same way.
- Screen deltas (DesignPackShells, LoginScreen, MoreScreens,
  PeopleScreens, Root, SettingsThemeStyle, WorldChatBar,
  WorldDiagnosticsPanel, AccessibleControls, ThemedToolChrome,
  AdaptiveSplitCockpit, ViewerHost): the per-screen chrome
  branches for the 5 new packs. The bridge deliberately did NOT
  add the login header/container arms (`PcLoginScreen`
  headerFor/containerFor) or the MoreScreens arms — those are
  screen deltas, design-gated with the rest.

## Gaps carried (bridge-level, not WinUI)

- **Wireframe arms for the 5 new chromes.** The Android
  LayoutWireframePreview arms use `drawCircle` / `drawPath`
  (PSP_XMB wave, FRUTIGER_AERO orb, MAC_AQUA traffic lights)
  and the `PcWireframeOp` model has only Rect / RoundRect /
  Line. Needs new op types (Circle / Path) before the arms can
  be modelled; the radius table is unaffected (Android's
  wireframe `else -> 2f` matches the Windows `else -> 2f`).
  WinUI draws its own preview, so this blocks only the bridge
  preview, not the shell.
- **MacAqua traffic-light orbs have no bridge equivalent.**
  `PcPanelHeaderVariant.MAC_AQUA_PINSTRIPE` records the
  pinstripe titlebar; the orbs are a WinUI XAML concern (item
  5 above), not a bridge geometry value.
- **WINAMP Black / MAC_AQUA SemiBold title weights.** The
  bridge has no Black or SemiBold weight, so both render as
  bold — the closest rendering. WinUI has both weights
  natively; use Black for WINAMP, SemiBold for MAC_AQUA.
- **Pre-existing drifts NOT fixed this cycle** (recorded in
  Theme.kt): Windows `slateg` sits in CONSOLE_AMBER while
  Android puts it in METAL_JEWEL; Windows `metro` name is
  "Metro Cyan" vs Android "Windows Phone Metro"; Windows
  `aero` pri `0xFF39B6F0` vs Android D206 `0xFF12729F`
  (G350-3 drift). The Android loop owns dating those landings.
  Found by the cycle-370 token diff (all 43 Windows rows vs
  Android fe51689d): seven more pre-existing token drifts,
  same pattern — Windows `info`/`warn` alias `sec2`, Android
  later re-tuned them: calm, forest, nouveau, rose, slatec,
  slateg (sec2/info/warn) and solarpunk (pri/onpri plus
  sec2/info/warn). Zero diff lines for those rows this cycle;
  the Android loop owns them too.

## Verification

- Bridge: Python replication of `PcTheme.resolve` + every
  SelfTest theme assertion over the 43×15 matrix (see the
  cycle-370 verification note in the Windows STATE.md) — no
  kotlinc build was run (memory gate: ~1.4 GB available).
  UNVERIFIED-ON-WINDOWS until Joe runs it.
- WinUI: no compile here. The shell build order above is
  spec-only until Joe runs it on his PC.
