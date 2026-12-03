# Mirror cycle 81 — Windows: PR #7 map / radar / logo a11y

**Landed by the Windows 20-minute loop, session 287 (2026-12-02 ~20:30–21:00 CST),
from `hidden_files/mirror81-windows-spec.md` §4. Android PR #7 merge
`ccfab4bf` ("Fix map tile grid semantics, radar spatial summary, and logo
200% font scaling & reduced motion"), re-verified live via gh.py at land
time (merge commit + parents + verified signature + the `RadarAccessibility`,
`LinkpointLogo` and `MapScreenAccessibility` function bodies read in full).
The 1440e2c4 trio was already landed (session 282, `a37c908`) — not re-landed.**

## Per-piece result

- **Map — LANDED (bridge).** `Minimap.kt`: `formatMinimapDescription`
  (`"Minimap centered on current region $label"` — the PC surface is ONE
  region, so it must never claim Android's "5 by 5"); the canvas is now
  one accessible stop (`accessibleName = "Minimap"`, description refreshed
  on every region/nearby update, `"Not connected"` while disconnected);
  arrow keys move the waypoint one step (1/32 of the current zoom span:
  2 m CLOSE / 4 m MEDIUM / 8 m FAR; Up = north; plants a waypoint at
  self when none exists; clamped to the region square). Centre marker
  VERIFIED-ALREADY: the self marker already draws the filled dot + white
  ring + `"YOU"` text — not re-drawn.
- **Radar — LANDED (bridge).** `Minimap.kt`: `summarizeNearby` (count +
  nearest only, verbatim Android strings; nearest by reported distance
  when finite and ≥ 0, else 3D from positions; never invents a bearing;
  dx = dy = 0 reads "at current position"; full-word bearings via a new
  `directionWordFull` — the abbreviated `directionWord` contract is NOT
  widened). `Main.kt`: the summary is a `JLabel` in the Nearby tab's
  north stack (between the animesh line and the warning-bar line),
  refreshed in `rebuildNearby` from the session region position; `nearbyLine`
  is UNCHANGED. Role.Button work is N/A on Swing (list rows are list
  items; the action buttons are already real `JButton`s) — recorded, not
  skipped.
- **Logo / crystal — WinUI SPEC-ONLY + bridge pure-function vectors.**
  The bridge has no logo or crystal surface. `LogoAccessibility.kt` (new)
  carries the WinUI-consumable vectors: `lockupFontSizesSp` (title
  w×0.074 → 14–28 sp, subtitle w×0.043 → 11–16 sp, degenerate widths fall
  back to 256 dp, as in the trunk), `scaledTextPx` (sp × density × font
  scale — linear, never divided by the scale), `isReducedMotion` /
  `shouldAnimate`, `resolveContentDescription` (null stays null, Full
  upgrades to `"Linkpoint, SecondLife Communicator"`),
  `resolveLockupTextColours` (ink/ink2 lifted to ≥ 4.5 vs bg AND surf),
  description consts (`"Loading"`, `"Linkpoint crystal logo"`,
  `"Teleport transition progress"`). The build rule lives in the Windows
  goal's `hidden_files/mirror81-winui-logo-spec.md`: real `TextBlock`
  nodes, no canvas-drawn text, no `/ fontScale` division; reduced motion
  reads `UISettings.AnimationsEnabled == false`; the bridge `TextScale`
  stays capped at 1.50× (the 200% rule governs the WinUI lockup only).

## Verification

- Scratch kotlinc build against base snapshot `9ab9dd4` (fixed
  `hidden_files/build.sh`, zero downloads): **SELFTEST 1897 PASS,
  0 FAIL** (1881 → 1897, all 16 new `c81` checks green), jar md5
  `489ee982`. First build attempt green — no fixes needed.
- New checks `runMirrorCycle81A11yChecks` (c81-1..16): map description +
  fallback; radar bearings (8 sectors + North boundaries); summary (all 6
  §5 cases); logo floor + 100%→200% doubling + degenerate-width fallback;
  lockup contrast ≥ 4.45 vs bg AND surf across the PC 24×6 matrix (144
  combos — PC is still 24×6 until the catalogue delta lands; 240 NOT
  asserted); reduced-motion truth table; content-description rules;
  canvas accessible name + live description (drives a real `MinimapPanel`
  through `updateRegion`); `directionWord` abbreviation contract
  unchanged; crystal description consts.
- Grep: no `/ fontScale` division and no `drawLogoLockup` / `DrawText`
  lockup in code — the only hits are prose mentions of the prohibition
  in the KDoc / WinUI spec.
- No MSVC / WinUI compile — UNVERIFIED-ON-WINDOWS until Joe runs it.
  No live-socket tests. No base-seed touch (Session 2 flag stands).
  No palette token values changed.

## Honest limits + follow-ups

- No live a11y leg anywhere (no TalkBack / VoiceOver / 200%-font
  observation from any shell's own code) — Joe-gated, needs a live
  session + a screen reader.
- The 30×8 theme catalogue delta (6 palettes + 2 packs) is a separate
  chunk, NOT folded in — the logo contrast check runs over the PC matrix
  as it stands (24×6 = 144).
- The WinUI logo / crystal implementation itself is still spec-only
  (`mirror81-winui-logo-spec.md`); the bridge vectors are its testable
  half.
- `hidden_files/map-screen-spec.md` NOT edited: the landing changes the
  bridge Map tab only; the WinUI Map tab's contract is unchanged.
- Cycle 83 (PR #15 AISv3) is the mirror job's, NOT this loop's chunk;
  its Windows leg is spec-only.
