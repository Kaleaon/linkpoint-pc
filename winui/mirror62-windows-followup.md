# Mirror cycle 62 — U-57 Render-others-as / avatar-complexity management: WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 62); this document is the WinUI 3
shell's build order for the same U-57 surface, in the shell's own
parameters (mouse + keyboard, multi-window resizable desktop UI,
menu bar, macOS-style entitlements do NOT apply — Windows
entitlements/sandbox and file-access conventions do). The bridge is
the parity reference, not a second render shell.
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Core pins (linkpoint-base remote main `f251ca87`, U-57 landing
`484ee96d`, Nov 30, 2026): RenderMode.kt `86c1e17d…`,
AvatarComplexity.kt `9feb7781…`, AvatarComplexityGatherer.kt
`c2561409…`, AvatarRenderInfo.kt `614bb3cd…`, Caps.kt
`3087309a…`, ViewerSession.kt `1188ea69…` — all byte-identical
between that remote ref and the local base-seed checkout the bridge
builds against. Design truth: NEW-VERSION-DESIGN.md §14 U-57 +
`~/workspace/linkpoint-u57/DESIGN.md` (gaps F57.1–F57.10,
decisions D57.1–D57.10).

## §0 — What the bridge landed (the parity reference)

- `app/src/main/kotlin/app/linkpoint/pc/RenderComplexity.kt`
  (new): the per-account stores (`render-settings-<slug>.txt`
  in the bridge's `linkpoint-render-settings v1` format,
  `render-exceptions-<slug>.txt` holding the core's exact
  `linkpoint-render-exceptions v1` text), the Settings-combo
  labels for all five Catznip modes + the three official
  complexity modes, the warning-bar line formatters, the
  renderer draw actions, the jelly-reason derivation, and the
  download-suppression hook.
- `Main.kt`: the Settings tab's fourteenth section (rows
  117–128 — others-mode selector, complexity-mode combo,
  max-complexity spinner, non-impostors spinner, friends-only /
  friends-always-full / nearby-exceptions / colourise-jelly
  toggles, summary line, exceptions editor), the Nearby tab's
  U-57 warning-bar line under the cycle-2 animesh line, the
  collectors on `avatarComplexity` / `renderSettings` /
  `renderInfoRegion`, and the load at `show()` before the tabs
  are built.
- `SceneRenderer.kt`: the per-frame visibility-rank counter
  (self = 1, visible avatars 2, 3, 4… in draw order) and the
  draw decisions in `drawAvatarMarker` — HIDDEN skips the draw,
  SILHOUETTE tints the marker with the jelly colour, IMPOSTER
  draws the full marker (no billboard path yet — documented,
  never faked).
- `SelfTest.kt`: `runRenderComplexityChecks` (defaults,
  file formats, decision pins, jelly colours, session verbs,
  labels, draw actions, suppression predicate).
- This document.

## §1 — The render model (same core, same values)

The WinUI 3 shell consumes the same core surface the bridge
does — no second model, no re-derived values:

- `RenderSettings` + `RenderExceptions` + `RenderDecision` +
  `RenderOthersMode` (EVERYONE / IMPOSTERS / SILHOUETTES /
  SELF_AND_EXCEPTIONS / ONLY_SELF — all five pinned from
  RenderMode.kt, never guessed) + `RenderComplexityMode`
  (0 / 1 / 2) + `jellyColor` + `decideRender` +
  `shouldNotifyRegion` + `RenderInfoRegionReport`, over the
  C ABI (`lp_render_settings*` / `lp_render_exceptions*` —
  names PROPOSED-ONLY, see §7).
- Official defaults, verbatim from
  official-settings-26.5.xml @ cf586871: mode 0, max complexity
  0 = disabled (unlimited), max non-impostors 12 (slider max
  66 = unlimited), max ART 4.699 ms, friends-only off;
  Catznip defaults per the core: friends always full ON,
  nearby exceptions OFF, nearby range 20 m, others mode
  EVERYONE, pop-up delay 300 s, own-complexity notice off,
  jelly not colourised.
- D57.1 / D57.2 (the decision priorities): per-avatar setting
  beats the mode switch; the mute list beats everything; ONLY_SELF
  is absolute for non-self avatars but exempts control avatars
  (animeshes) — the U-58 interaction.
- D57.9: the core owns the shape and the defaults; the shell
  owns the files. The WinUI shell uses the SAME per-account
  file names and formats as the bridge (one install, one set of
  files — a user must not lose render settings by switching
  shells). See §6 for the Windows home (open item O-M62-2).

## §2 — Settings · 4030 RENDER section (WinUI 3)

Translate the bridge's Settings rows 117–128, in WinUI 3
controls (mouse + keyboard: ComboBox, NumberBox, ToggleSwitch,
TextBox — no touch targets, no 44 pt rule):

- RENDER · 01 "Render others as" — ComboBox with the five
  Catznip labels, verbatim from the bridge:
  Everyone / Everyone as imposters / Everyone as silhouettes /
  Only self + exceptions / Only myself. Default Everyone.
- RENDER · 02 "Complexity mode" — ComboBox: Limit by
  complexity / Always show friends / Only show friends.
  Default Limit by complexity.
- RENDER · 03 "Max complexity" — NumberBox 0–1,000,000,
  step 1,000; 0 = unlimited (the official disabled value).
  Default 0.
- RENDER · 04 "Non-impostors" — NumberBox / Slider 0–66;
  66 = unlimited (`NON_IMPOSTORS_MAX_SLIDER`). Default 12.
- RENDER · 05 toggles — Friends only (hide all non-friends),
  Friends always render fully, Nearby avatars are exceptions,
  Colourise jellydolls by avatar (unofficial — label it so;
  the official build does NOT define COLORIZE_JELLYDOLLS,
  D57.8).
- RENDER · 06 summary line — the bridge's
  `formatRenderSettingsSummary` text, verbatim.
- RENDER · 07 exceptions editor — a TextBox holding the
  core's `linkpoint-render-exceptions v1` text (one line per
  avatar: UUID + 0 normal / 1 never render / 2 always render),
  with an Apply button. The editor shows the canonical
  re-serialized text after Apply (bad lines dropped, never
  fatal — the core's `RenderExceptions.parse`).
- Apply writes through to the live session at once
  (`setRenderSettings` / `loadRenderExceptions`) and persists
  per account — no restart, no next-login delay (unlike the
  U-56 menu trim, which applies at next login).

## §3 — The warning bar (WinUI 3)

The bridge's Nearby-tab line is the parity reference for the
native "Not Everyone Is Rendered Fully" warning bar:

- One line per nearby avatar that is NOT rendered fully:
  name — complexity — decision — visibility rank
  (`formatAvatarRenderLine`), in Nearby-list order (self = 1,
  visible avatars 2, 3, 4…).
- The settled lines, verbatim: "No avatars nearby yet." /
  "Everyone nearby is rendered fully."
- The region tail when the AvatarRenderInfo cap has answered:
  "Region reports N avatars, M over the limit."
  (D57.10 — the 300 s pop-up delay is shell-side timing; the
  bridge shows the line, never a pop-up. The WinUI shell's
  pop-up, if it ever ships one, waits for the delay + the
  `shouldNotifyRegion` "did it change enough" call — do not
  ship a pop-up on first sight of the counts.)
- Placement: the warning bar sits over the 3D view (the
  viewer's bar), with a reset control — the bridge has no
  warning bar yet, so the bar's geometry is M3 work, not this
  chunk. Until then the Nearby-tab line IS the bar.
- The own-complexity notice (`showMyComplexityChanges`,
  default 0 = off) is a line, never a pop-up, until Joe
  asks for the notice.

## §4 — Jelly / imposter / silhouette in the Filament view

- SILHOUETTE: the avatar draws as a solid-colour jelly —
  the Filament material tinted with `jellyColor` at the derived
  reason (0.3 grey for DO_NOT_RENDER / MUTE_LIST / TOO_COMPLEX /
  TOO_SLOW when not colourised; the UUID spectrum path when
  `colorizeJellydolls` is on; white for SIMPLE_IMPOSTER).
  The bridge's marker tint is the placeholder for this — the
  native jelly is a real Filament material, not a marker tint.
- HIDDEN: the avatar is not drawn at all (the bridge already
  skips the draw — same rule).
- IMPOSTER: the textured billboard (`LLPipeline::
  generateImpostor`). The bridge has NO billboard path — its
  IMPOSTER decision draws the full marker, documented as a
  gap. The WinUI shell must NOT copy that fallback as the
  design: the native imposter is a real billboard, and until
  it exists the shell reports the decision on the warning-bar
  line and draws the avatar fully, labelled as the gap — never
  a fake billboard.
- Visibility rank: the shell supplies it (U-61 owns the
  camera model; until then the rank is draw/list order, as in
  the bridge — self = 1, visible avatars 2, 3, 4…, invisible
  avatars `maxNonImpostors × 5`).

## §5 — Download suppression (the hook)

Catznip silhouettes prevent avatar texture downloads; a
hidden avatar needs none either; an imposter still needs its
texture (the billboard IS the texture). The bridge's
`avatarTexturesSuppressed(decision)` is the predicate — the
native baked-texture fetch calls it before fetching an
avatar's baked textures, and skips the fetch when it returns
true. The bridge fetches no per-avatar textures today, so the
hook is specified-not-live there; the native fetch wires it
when the baked-texture path lands. Do not suppress prim /
sculpt / mesh downloads on this predicate — it is avatar
textures only.

## §6 — File location on Windows

Same file names as the bridge (`render-settings-<slug>.txt`,
`render-exceptions-<slug>.txt`, same slug as the blacklist /
viewer-mode stores). Resolved (O-M62-2 / O-M61-2 closed): both the
bridge and the WinUI 3 shell store these files relative to the
executable directory (parent directory of `LinkpointWinUI.exe` via
`GetModuleFileNameW`, governed by `docs/WINUI-TRANSITION-CONTRACT.md`
and `PortableStoragePolicy.h`). One portable folder, one set of
files covering viewer-mode, render-settings, and exceptions
together.

## §7 — What is NOT in this chunk

- The C-ABI names (`lp_render_settings*` /
  `lp_render_exceptions*` / `lp_render_decision*`) are
  PROPOSED-ONLY (O-M62-1) — the header draft has no render
  names yet, and the freeze does not move for a proposal.
- The imposter billboard (§4) — specified, not built.
- The ART render-time feed (F57.9 / O298.4) — only the
  native renderer can supply per-avatar GPU times, via
  `setAvatarRenderTime`; until the profiling lands,
  `tooSlow` reads false and the too-slow path is untested
  live (pinned at the pure-function level in the selftest).
- The region-notification pop-up (300 s delay) and the
  own-complexity notice — lines, never pop-ups, until Joe
  asks.
- The visibility rank / camera distance (F57.8) — U-61's
  camera model; draw/list order until then.
- The AvatarRenderInfo live leg — the local OpenSim does not
  offer the cap (the base live leg: 13 caps, no
  AvatarRenderInfo, zero render-info requests in 20 s), so
  the GET-15 s / POST-60 + 2/av loop is unit-proven only
  until a grid that offers the cap is reached.

## §8 — Open items

- O-M62-1: C-ABI `lp_render_*` names — proposed-only (see §7).
- O-M62-2: **Closed** — file home resolved to executable-relative
  storage beside `LinkpointWinUI.exe` (shared with O-M61-2,
  `docs/WINUI-TRANSITION-CONTRACT.md`, `PortableStoragePolicy.h`).
- O-M62-3: the imposter billboard — real Filament billboard vs
  the bridge's full-marker fallback (the fallback must NOT
  become the native design).
- O-M62-4: the warning bar's geometry over the 3D view +
  its reset control (M3 work).
- O-M62-5: live leg on Joe's PC — the Settings controls, the
  warning-bar line, and the jelly tint on a real grid
  (UNVERIFIED-ON-WINDOWS until then).
- O-M62-6: the ART feed — per-avatar GPU render times from
  the native renderer (F57.9).
- O-M62-7: the region-notification pop-up (300 s delay +
  `shouldNotifyRegion`) — Joe's call whether it ever pops up.

## §9 — Verification owed (WinUI shell, Joe-gated)

- First WinUI build: the RENDER section renders, Apply flips
  the live session, the files round-trip (same names/formats
  as the bridge — a settings file written by the bridge loads
  in the native shell and vice versa).
- Live leg on Joe's PC: over-limit avatar renders as a jelly
  (grey 0.3), an imposter decision reports on the warning-bar
  line, ONLY_SELF hides non-self avatars, the exceptions
  editor's DO_NOT_RENDER line silhouettes that avatar, the
  region tail appears when the cap answers.
- No MSVC/WinUI compile exists on this VM — every WinUI claim
  above is a spec, labelled pending until Joe runs it.
