# Mirror cycle 78 — Windows follow-up: World HUD accessibility + input focus

Mirror of Linkpoint-Android remote main `8c719052` (Merge PR #17,
2026-12-02): accessible WorldSurfaceView, single-pointer HUD/world
controls, and viewport-scoped key handling. The bridge half landed
in this cycle (`WorldInput.kt`, routing + focus wiring in
`View3DPanel.kt`, `--selftest` vectors); this file is the WinUI 3
native-shell translation, spec-only — no MSVC/WinUI compile exists
in this sandbox. UNVERIFIED-ON-WINDOWS until Joe runs it.

The full Android parity spec + vectors + traps are in
`mirror78-android-spec.md` (Android goal hidden_files) — spec
S1–S18, vectors V1–V18, traps T1–T13. This file translates them to
Windows; where the bridge could not honestly land a piece, the gap
is named, not hidden.

## What the bridge landed (for the WinUI translator)

- `WorldInput.kt` — `PcWorldAction` (the same 24 actions, categories
  and hold flags as Android's `WorldAction`), `PcKeyChord` (AWT
  `VK_*` codes; `vk:shift:ctrl:alt` wire shape, same as Android's),
  `PcInputConfig` (primary + secondary chords, gamepad table carried
  for format parity, deadzone/sensitivity/turn-speed/invert,
  `keyboardEnabled`/`gamepadEnabled`, the `v=1` line format
  byte-compatible in shape with Android's — a config file
  round-trips), `PcWorldInputController` (the four gates:
  world-active, text-input-focused, viewport-focused, overlay-open;
  any gate lost clears held axes; rebind capture with Esc-cancel,
  Tab-exempt, dialog-button activation exempt), `PcPointerRouter`
  (single-pointer split: HUD press captures, world press drags,
  release clears; S9 state-based — a HUD shown means the press
  addresses the HUD even on a miss; S10 tap rule 24 px / 500 ms),
  `PcTapRule`, `PcHudControls` (portable numbers: 350 ms nudge,
  0.28 rad turn step, 1.4 m zoom step, HUD scale step 0.15 clamp
  [0.4, 1.9], HUD pan clamp ±1.5), `PcVirtualNodeId`
  (collision-free HUD/scene IDs — full 32-bit localId, Trap T2),
  `PcHudA11yNode` / `PcSceneA11yNode` + `selectSceneTargets`
  (≤20 nodes, ≤64 m, root objects + avatars only, re-select ≤1 Hz),
  `PcNodeCache` (750 ms TTL; invalidates on ANY HUD transform
  change, drag-pan included — Trap T11), `PcHudActivation`
  (S6 decision: Touch / FallbackPending face 0 + centre UV /
  NoTarget), `PcWorldSurfaceA11y` (status text, HUD-control focus
  order, HUD-prim label rules, scene-node labels, binding-row
  labels), `PcControlsStore` (per-account `controls-<slug>.txt`,
  fail-safe to defaults).
- `View3DPanel.kt` — the canvas is now a named accessibility
  container (`AccessibleContext.accessibleName = "3D World
  Viewport"`, S1/V1); the mouse routing runs through
  `PcPointerRouter` (HUD press captures, world drag orbits, right /
  Shift+left pans, HUD-shown drag pans the HUD, release clears);
  the canvas focus listener drives `viewportFocused` (losing focus
  clears held keys AND the movement set — a key released while
  unfocused no longer sticks); `worldActive` follows `start()` /
  `stop()`. Behaviour change, recorded: with a HUD displayed, a
  surface drag now pans the HUD (S9) instead of orbiting — the
  world is unreachable until the HUD is hidden, so the "Show HUD
  Attachments" switch stays visible (Trap T4).
- Selftest vectors (`runMirrorCycle78WorldInputChecks`,
  `--selftest`): SL defaults by key meaning; chord serialize/parse;
  conflict move; config round-trip + clamps; `shapeAxis`; the four
  gates; exact-chord-first (Shift+A strafes, bare A turns);
  one-shot fire-once; modifier-change release; Shift+Tab escape
  with Tab bound; capture exemptions; T13 traversal refusal;
  router ownership + S10 tap rule; status text; focus order;
  HUD-prim labels; virtual nodes (48 px floor, T1); virtual IDs
  (V6); scene labels + selection + cap (V5); activation fallback
  (V8); D-pad / zoom / HUD-scale numbers (V11/V12); V13/V14/V17
  key-scope vectors; node cache; binding-row labels (S16);
  per-account store round-trip + fail-safe.
- Base surface used (read-only, local base-seed 9ab9dd4): none new —
  `SimObject.text` (hover text), `Hud.linksetTransforms` /
  `Hud.fit` / `Hud.hudTouch`, `HudDisplayState` (select/pan/scale
  clamp [0.4, 1.9]), `HudPicker` (stubbed), `HudPickResult`.
  No base work for this target (U-67 in flight there).

## Gaps the bridge records honestly (do not present as landed)

- **No Swing Controls section yet.** The model + store + capture
  logic are landed and verified, but the Settings tab has no
  Controls section (its `srow` numbering makes that a bigger
  edit). The WinUI shell builds the full Controls screen from §1
  below; the Swing section is a follow-up. `CONTROLS_CAPABILITIES`
  says so (`controls_keyboard_rebind_ui: false`).
- **No a11y activation send.** `resolveHudActivation` models the
  S6 fallback (face 0 / centre UV) but the bridge withholds the
  send — it needs a real FaceIndex + ST from `HudPicker`, which is
  stubbed (HUD contract §6: never fabricate a FaceIndex/ST).
  `CONTROLS_CAPABILITIES["controls_hud_a11y_activate"]` is false.
  The WinUI shell sends the fallback once its picker exists.
- **Touch strafe is gone (Trap T3).** Android's D-pad offers turn,
  not strafe, and `strafe = hwStrafe` only. The bridge keeps
  keyboard strafe (Shift+A/D); do not present the D-pad as a full
  replacement for the old touch pad.
- **Trap T5 — tap-handled is not tap-succeeded.** The router's
  `lastReleaseWasTap` reports the S10 rule only; whether the tap
  DID anything is the routing result (HUD touch sent / world pick
  opened), never the tap event itself.
- **Live key routing is the model, not the loop.** View3DPanel
  still drives movement from its `pressedKeys` set; the
  controller's `dispatchKeyDirect` is the verified model the
  WinUI shell wires to its own key path. The focus listener +
  router ARE live in the bridge (focus loss clears held keys).
- **Scene-node projection is the renderer's job.** The bridge
  owns selection + labelling (`selectSceneTargets` takes
  already-projected rects); the WinUI shell projects through its
  live camera pose (near plane 0.1, centre outside ±1.15 NDC
  dropped — spec §1).
- **No TalkBack / Narrator run anywhere.** All semantics claims
  are code-read, not observed on a device or on Joe's PC.

## 1. WinUI 3 translation

### The Controls screen (Settings · 4030 CONTROLS)

Port `ControlsSettingsScreen.kt` to WinUI 3, following the
bridge's `PcInputConfig` as the spec (port the rules 1:1, do not
re-derive them):

- Toggles as row-level switches with spoken On/Off state
  (S16): Keyboard enabled, Gamepad enabled, Invert Look X,
  Invert Look Y. The row owns the toggle (`ToggleSwitch`
  `IsOn` bound to the row; the inner switch does not toggle
  itself). Each row ≥48 dp effective height.
- Sliders with name + value, decorative label hidden from the
  screen reader (S16): Stick Deadzone (%), Camera Look
  Sensitivity (×), Keyboard Turn Speed (rad/s). The slider
  carries `AutomationProperties.Name` + the value string; the
  visible label text is `AccessibilityView="Raw"`.
- Binding rows (S16): one row per action, grouped Movement /
  Camera / Interaction / Interface, each exposing
  `"<Action label>, Primary Key: <label>"` (+ Alternate Key,
  Controller Button) with a "Rebind …" action. Tap a slot →
  the capture dialog (below).
- Capture dialog: prompt states "Press Esc to cancel or Tab to
  navigate dialog actions." (keyboard) / "or press Esc / Back to
  cancel." (gamepad). **"Bind Esc" and "Bind Tab" buttons** so
  the two exempt keys can still be bound deliberately (S15);
  Esc is the in-world camera reset by default and must remain
  rebindable. Conflict dialog is **Overwrite / Cancel only**
  (no Swap). Capture exemptions (S14): modifier-only keys never
  captured; Esc/Back cancels without overwriting; Tab navigates;
  Enter/Space activate a focused dialog button; gamepad capture
  has no Esc/Back cancel — the dialog Cancel button is the only
  path (Trap T9: provide it explicitly for controller-only
  users).
- **Trap T13 is a hard rule:** bare Tab and Shift+Tab can NEVER
  be bound to a world action — the rebind path refuses them
  (`PcInputConfig.withKeyBinding` does this on the bridge).
  Quick-menu default is **Ctrl+F** (S15); bare Tab stays free
  for focus traversal. Shift+Tab always escapes the viewport,
  even when a Tab binding arrives in a hand-edited config.
- Persistence: the same `v=1` line format as the bridge's
  `PcControlsStore`, per account, stored in the executable-relative
  `Controls\` directory beside `LinkpointWinUI.exe` per
  `docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`.

### The accessible world surface (S1–S7)

- The 3D view is a focusable UIA container named **"3D World
  Viewport"** (S1/V1) — `AutomationPeer` with virtual children,
  never `IsOffscreen`/collapsed while interactive. The bridge's
  `AccessibleContext.accessibleName` is the same name.
- Virtual children: HUD-prim nodes (role "HUD button", labels
  per §2 of the spec: `name[: hoverText]` + `(<HUD name>, Link
  N)` / `(Link 1)` / `(HUD)` suffix) and world-object nodes
  (roles "Resident" / "Interactive object" / "Object", labels
  `"<name>, Resident|Interactive object|Object, <d> meters"`).
  IDs use the bridge's `PcVirtualNodeId` scheme (full 32-bit
  localId, high-word tag — Trap T2: never mask to 28 bits).
- Bounds: projected object bounds enlarged to **one 48 dp
  minimum target** for HUD and world nodes alike (Trap T1 — do
  NOT copy Android's 36 px HUD floor). Off-screen nodes omitted.
  Overlapping hits resolve HUD-first, then priority, then the
  smaller rect.
- Scene set: ≤20 nodes, ≤64 m, root objects + avatars only
  (self excluded), re-selected ≤1 Hz; unnamed unscripted prims
  are fallback fill only. Node bounds cache ≤750 ms; ANY HUD
  transform change invalidates — select, scale, reset AND
  drag-pan (Trap T11).
- Activation (S6): HUD → ray-pick at node centre, falling back
  to face 0 / centre UV and still sending; world → ray-pick at
  centre, falling back to a synthetic pick at the object
  position that opens the action sheet anyway. Never a silent
  no-op. The bridge models this decision and withholds the send
  until its picker lands — the shell sends.
- Focus order (S16 + bridge `hudControlFocusOrder`): status
  strip (announced, never focused) → Zen toggle → D-pad
  (Up/Left/Right/Down) → zoom out/in → HUD scale down/up/reset
  → fly up/down → toggle fly → toggle HUD. All controls ≥48 dp.
- Live region (S17): the status text (bridge
  `worldStatusText`) is the polite live-region content for
  async capture/status updates.

### Single-pointer controls (S8–S11)

- Every pinch/drag function has a single-pointer equivalent:
  zoom ± buttons (1.4 m per tap, hold = continuous), HUD scale
  ± buttons (0.15 per tap, clamp [0.4, 1.9]), HUD reset
  (scale 1, offsets 0), D-pad (48 dp targets; tap = 350 ms step
  — turn step 0.28 rad; hold = continuous; opposing buttons
  cancel; hardware input wins over touch; D-pad dims, never
  disables, while hardware is active), fly up/down (tap = 350 ms
  vertical step, hold = continuous; only while flying).
- Disambiguation is by STATE (S9): HUD displayed → surface
  gestures address the HUD (tap = HUD touch, drag = HUD pan
  ±1.5 view units, pinch = HUD scale); otherwise the world
  (tap = pick, drag = orbit, pinch = camera distance 1.5–80 m).
  A second pointer only feeds the pinch ratio, never a second
  action. The HUD chip / "None" menu item (HUD-hide affordance)
  stays visible — without it users are trapped behind their HUD
  (Trap T4).
- Tap rule (S10): pointer up with Manhattan travel ≤24 px AND
  duration <500 ms — or any duration while touch exploration /
  Narrator scan mode is active (duration waived, slop kept —
  Trap T6).

### Viewport-scoped keys (S12–S13)

- World keys are consumed ONLY when: world active AND no text
  field focused AND no overlay open AND viewport focused
  (keyboard only — gamepad bypasses only the viewport-focus
  gate, Trap T8). Losing any condition clears held movement
  immediately. The bridge defaults `viewportFocused` to FALSE
  (Trap T7) — the viewport must affirmatively gain focus.
- Focus entry: tap the 3D surface (or window focus returning
  to it). Focus exit: focus a HUD control / text field, open
  any overlay, or lose window focus — held keys release at
  once, and Tab/Enter/Space/Escape/arrows reach the focused
  control unconsumed (V13).
- What stays global: Shift+Tab (guaranteed focus exit, S13),
  app-level shortcuts owned by the session window, and Back
  (closes HUD menu → pick sheet → tool drawer, in that order —
  not a world action). Default chords are the SL viewer defaults
  (WASD/arrows, Shift+A/D strafe, E/PgUp fly-up, F fly, Ctrl+R
  run, M mouselook, Esc reset camera, Ctrl+=/− zoom, Alt+arrows
  orbit, Space interact, Ctrl+Shift+S sit/stand, Alt+V voice
  mute, Enter focus chat, Ctrl+Alt+H zen HUD, Ctrl+F quick
  menu). Chord matching is exact-modifier-first.

## 2. Verification performed (bridge)

- Scratch build via the fixed `build.sh` (Windows goal
  hidden_files) against base snapshot 9ab9dd4, zero downloads;
  `--selftest` run from the scratch jar (non-network).
- **1755 PASS / 0 FAIL** (baseline 1701 + 54 new c78 checks,
  all 54 passing). Compile clean — warnings only, all
  pre-existing. First green run had 4 c78 failures (label
  branch order, gamepad-table round-trip, HudCenter2 root
  label) + 2 pre-existing `br:` restore flakes; the `br:`
  pair passed on the re-run with no code change — a known
  background-flush race in the restore test, untouched by
  this cycle (BugReports.kt not in the diff).

## 3. Open items for the WinUI shell

- Build the Controls screen (§1) incl. the capture dialog
  with Bind-Esc / Bind-Tab and the Overwrite/Cancel conflict
  dialog.
- Project scene nodes through the live camera pose (§1) and
  wire HUD activation to the real picker (face/UV/ST), sending
  the S6 fallback when the pick misses.
- Restore a touch/mouse strafe control, or record the T3 gap in
  the shell's own notes — do not present the D-pad as a full
  replacement.
- First Narrator run on a real PC is the proof for all of §1's
  semantics claims; none of it is verified here.
