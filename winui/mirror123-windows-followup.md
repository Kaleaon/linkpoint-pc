# Mirror cycle 123 — Windows follow-up (gamepad controller mapping visualizer)

Android source: Linkpoint-Android remote main `738b1860` ("feat: add gamepad
controller mapping visualizer", 2026-12-03). This leg landed the bridge-app
model + Swing diagram + self-check vectors in
`app/src/main/kotlin/app/linkpoint/pc/`:

- `GamepadMapping.kt` — `PcGamepadMappingConfig` (bindings keyed by canonical
  `GameControlButton` + `LEFT_TRIGGER`/`RIGHT_TRIGGER`, presets
  `SL_STANDARD`/`SL_CAMERA_ORBIT`, `withGamepadButtonMapped` rebind/unbind,
  `matchingGamepadPreset`, `v=2` serialization round-trip),
  `PcGamepadButtonCatalog` (16 physical controls), `PcGamepadLiveState` /
  `xinputFrameToLiveState` (XInput frame → live state, trigger threshold
  0.5), `PcGamepadMapperSession` (`visualMapperActive` equivalent),
  `PcControllerMappingLabels`, `PcGamepadMappingChecks.runAll()` (V-123-1..8).
- `GamepadMappingDiagram.kt` — `PcGamepadDiagramPanel` (painted controller
  body + 16 real focusable JButtons), `PcGamepadMappingPanel` (preset chips,
  restore, left-stick radios, live status), rebind dialog (click-to-pick),
  `PcGamepadMappingDiagramChecks.runAll()` (V-123-D1..D5, headless).

NOT done in this leg (the Windows loop's O2 session owns Main.kt /
SelfTest.kt / AppConfig.kt right now — this leg deliberately did not touch
them; do these once the O2 session lands and the tree is quiet):

## Cycle 126 follow-up — LANDED (mirror cycle 126, Dec 4, 2026)

O2 has landed since (remote `ee11e998`, local `eb41fed`), the tree is
quiet, and §§1–5 below are now implemented in the bridge (commit
pending — see the cycle-126 record in the Windows goal's STATE.md):

- §1 Settings wiring: `PcGamepadMappingPanel` in the Settings tab
  (srow 110, sharing the row with the XInput-only note — the srow
  numbers below it do NOT shift), `onConfigChanged` persists the
  `v=2` text at once and pushes it to the live bridge,
  `GameControlBridge.onFrame` feeds the `PcGamepadMapperSession`
  while the panel is showing (hierarchy listener activates /
  deactivates it), `panel.setLiveState` on each polled frame.
- §2 Persistence: `AppConfig.gamepadMapping` (the `v=2` text, blank
  reads as DEFAULT) + `toGamepadMappingConfig()`; stored by
  `onConfigChanged` and by `applyGamepadSettingsFromUi()`; loaded
  into the panel at build time and into the bridge at login.
- §3 SelfTest wiring: `runMirrorCycle126GamepadFollowupChecks()`
  feeds every V-123-1..8 / V-123-D1..D5 result through `check(...)`
  and adds the V-126 vectors (below).
- §4 Trigger actuation: `GameControlBridge.feedFrame` consults the
  active mapping — ZOOM_IN/ZOOM_OUT bound to a trigger drive a
  signed zoom delta from the trigger magnitude (`onZoomDelta`,
  applied to the 3D camera via `gamepadTriggerZoomFactor`, 3% per
  50 ms tick at full deflection); a one-shot action bound to a
  trigger fires `onTriggerAction` once on the rising 0.5 edge,
  dispatched in Main.kt to the matching session verb where one
  exists (SIT_OR_STAND → toggleSit, TOGGLE_MOUSELOOK → mode
  toggle, RESET_CAMERA → camera reset, FOCUS_CHAT → chat focus,
  TOGGLE_ZEN_HUD → HUD toggle; TOGGLE_FLY / INTERACT_RETICLE /
  TOGGLE_VOICE_MUTE / OPEN_QUICK_MENU / TOGGLE_RUN have no bridge
  verb and are logged, not faked). D126-1: a trigger bound in the
  mapping is CONSUMED — its axis is zeroed in the core feed, so the
  core never also flies (AVATAR) / booms (FLYCAM) on it; an unbound
  trigger feeds through exactly as before. Any OTHER hold action
  bound to a trigger is consumed and not actuated (no analog drive
  surface). Digital rebinds are NOT translated — a button bound in
  the mapping still feeds the core's default button mapping
  alongside it; that translation is a separate chunk, not §4.
- §5 Hardware capture: the rebind dialog takes its pending pick
  from `captureSource` (Main.kt wires it to the mapper session's
  `liveState.lastButton`) — a controller press while the dialog is
  open re-targets it to the pressed button (GUIDE/HOME has no
  diagram button and never re-targets); Bind / Unbind / Cancel
  still confirm, nothing binds on press alone. Wired, not live
  proven: no controller exists on this VM, so capture is
  selftest-verified at the plumbing level only
  (`resolveCaptureTarget` + the panel's capture source); a real pad
  on Joe's PC is still the live proof.

## 1. Settings wiring (Main.kt, gamepad section ~line 2395, srows 97–109)

Add a row after the gamepad Apply button (srow 109) holding a
`PcGamepadMappingPanel` (preferred size 560×~380). Wire
`panel.onConfigChanged` to persist the config (see §2) and to push the
mapping into the live bridge (see §4). Set the panel's live state from
the bridge poll loop: `gameControlBridge` gains an `onFrame` hook, or the
session window feeds each polled `XInputFrame` to a
`PcGamepadMapperSession` and calls `panel.setLiveState(session.liveState)`
while the Settings tab is showing. While the mapper panel is visible the
mapper session is active, so frames are telemetry, not world input
(`PcGamepadMapperSession.noteFrame` returns true = consumed).

## 2. Persistence (AppConfig.kt)

Add a `gamepadMapping: String` field holding the `v=2` text
(`PcGamepadMappingConfig.serialize()` / `.parse()`), per account like the
other gamepad settings (the animesh pattern). Default is the empty string
→ `PcGamepadMappingConfig.DEFAULT`. `applyGamepadSettingsFromUi()`
(~line 4065) reads the panel config and stores it; the Settings tab
loads it into the panel at build time. Do NOT reuse the mirror-78 `g.`
table for this: that table carries Android `KeyEvent` codes verbatim for
file-format parity and is stored, never actuated. The `v=2` format is the
Windows-native one (canonical button names only).

## 3. SelfTest wiring (SelfTest.kt)

Add `runMirrorCycle123GamepadMappingChecks()` that feeds every
`PcGamepadMappingChecks.runAll()` result (V-123-1..8) and every
`PcGamepadMappingDiagramChecks.runAll()` result (V-123-D1..D5) through
`check(...)`, and call it from `run()` next to
`runMirrorCycle78WorldInputChecks()` / `runGameControlChecks()`. Until
then the vectors run from a scratch main (see the mirror123 build log) —
they are NOT in `--selftest` yet, and that gap must be closed by this
follow-up, not left silent.

## 4. Trigger-threshold actuation (GameControl.kt / GameControlBridge)

A trigger binding (LT/RT) in the mapping means "fire when that trigger
passes 0.5". The bridge feeds triggers as axes today
(`xinputFrameToCanonical`); it does not yet translate a mapping's trigger
binding into a core action. The follow-up: `GameControlBridge.feedFrame`
consults the active `PcGamepadMappingConfig` — when a trigger-bound action
is a hold action (ZOOM_IN/ZOOM_OUT), drive it from the trigger axis
magnitude; when it is a one-shot action, edge-detect the threshold
crossing and invoke the matching session verb. Until then a trigger-bound
action is displayed and persisted correctly but does not actuate — the
diagram must not claim otherwise (it does not: the status line reports
presses only).

## 5. Hardware capture during rebind

The rebind dialog is click-to-pick today. Once §1 wires the poll loop,
add capture: while the dialog is open, the mapper session's
`liveState.lastButton` becomes the dialog's pending pick (with an
"Unbind" button and Cancel, mirroring the keyboard capture in
`PcWorldInputController`). Do not capture while the world is active —
the mapper-active gate already guarantees that.

## 6. WinUI 3 shell spec note (no MSVC/WinUI compile on this VM)

The native shell renders the SAME model: preset chips, a controller
diagram with clickable controls, a rebind dialog, restore — expressed in
WinUI 3 controls (no Swing, no Compose). It reads the `v=2` text through
the C-ABI surface (new getter `lp_gamepad_mapping_json` + setter, in the
C-ABI spec's style; the bridge's per-account store is the interim home).
XInput in the shell comes from the Windows.Gaming.Input API (or the
existing `xinput-bridge.c` JNI shape, ported) — the shell does NOT reuse
Android key codes either. Live-controller proof (real pad on Joe's PC:
diagram highlights, rebind-by-press, trigger zoom) is Joe-gated and
pending everywhere; nothing in this leg claims it.

## Verification status

- Scratch `build.sh` + full `--selftest`: see
  `hidden_files/mirror123-verify-build.log` (this leg's run) and
  `hidden_files/mirror126-verify-build.log` (the cycle-126
  follow-up run — the V-123 vectors now run inside `--selftest`
  via `runMirrorCycle126GamepadFollowupChecks()`, plus the V-126
  vectors: trigger zoom deltas, one-shot rising edges, trigger
  consumption in the core feed, the onFrame hook, the zoom factor,
  the AppConfig round-trip, and the capture plumbing).
- Model + diagram vectors V-123-1..8 / V-123-D1..D5: inside
  `--selftest` since cycle 126 (§3) — they ran from a scratch main
  only before that (see the mirror123 log).
- OpenSim local grid: `http://127.0.0.1:9000/` HTTP 404 = grid listening
  (no login leg — none is claimed).
- UNVERIFIED-ON-WINDOWS until Joe runs it on his PC with a real
  controller (XInput DLL, trigger actuation §4, WinUI shell §6).
