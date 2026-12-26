# Mirror cycle 61 — U-56 Simplified / onboarding mode: WinUI 3 follow-up

Scope: the native WinUI 3 shell half of the U-56 bridge leg landed on
Kaleaon/linkpoint-pc this cycle (ViewerMode.kt + Main.kt Settings
section + menu trim + SelfTest `runViewerModeChecks`, 29 checks).
SPEC ONLY — no WinUI 3 code is built here (no MSVC / WinUI compile
in this sandbox; UNVERIFIED-ON-WINDOWS until Joe runs it). The Swing
bridge section is the parity reference; this note translates it into
Windows parameters.

Core authority: linkpoint-base remote main `f251ca87` (U-56 landing
`116c08f4f`, claim `6490445d`, record `5b37b2754`). The three U-56
core files are byte-identical between that ref and the local
base-seed checkout (blob shas verified via the GitHub API).
Landing choices pinned in `~/workspace/linkpoint-u56/DESIGN.md`.

## §0 — What the bridge landed (the parity reference)

- `ViewerModeStore`: per-account file `viewer-mode-<slug>.txt`
  next to the app; `loadViewerMode` before connect, `save` on flip
  and after login (first-run clearing, D56.3).
- Settings section (after Gamepad): mode combo, first-run line,
  defaults readout, first-login line, Apply. Apply flips the draw
  distance live (core re-sends AgentUpdate at once, D56.6, far 64 m
  Simplified / 128 m Extended); the menu layout applies at next
  login (Scenegate: XUI tree selected at startup).
- Menu trim: Simplified hides Messages / Friends / Groups tabs
  (the Scenegate Communicate equivalents); no Build equivalent
  exists in the bridge; Automation / Text mode / Settings stay
  visible in both modes, as Advanced / Develop / Admin do in
  Scenegate.

## §1 — The mode model (same core, same values)

The WinUI shell consumes the same core types over the C ABI
(`ViewerMode`, `ViewerModeState`, `ModeDefaults`) — no second
model. The C-ABI surface for the mode is NOT yet claimed (see
§8, O-M61-1): until it lands, the WinUI shell reads the same
per-account file the bridge writes (the core owns the format,
the shell owns the file — D56.5) and applies the mode at
startup. The values are pinned, never re-chosen: Simplified
64 m, Extended 128 m; Simplified camera tuning avatar-visible,
rear offset (-2.0, 0, -0.4), scale 1.3; Extended the official
values. Parse fails open to Extended; fresh install defaults
to Simplified (parse ≠ default — D56.2).

## §2 — Settings · 4030 MODE section (WinUI 3)

One section in the session window's Settings page, same rows as
the bridge, translated to WinUI 3 controls:

- `ComboBox` Simplified / Extended (default: the stored mode;
  fresh install Simplified), with an Apply `Button`. The
  first-person DEFAULT camera mode is U-61's job — this section
  shows only the camera TUNING the mode carries (D56.4), never
  a camera-mode switch.
- First-run `TextBlock`: "First run — welcome…" while `firstRun`
  is true, the settled line after. The flag clears on first
  successful login (core `connect()`); the shell saves the file
  after login so the transition persists.
- Defaults readout `TextBlock`: "Draw distance 64 m · …" from
  the active mode's bundle.
- First-login `TextBlock`: the grid's `first_login` flag
  (yes / no / not sent by this grid) — a DIFFERENT flag from
  install first-run, shown on its own line, never conflated
  (D56.3). OpenSim does not send it; the line says so.
- Honest line under Apply: "Apply flips the draw distance at
  once; the menu layout applies at next login."

## §3 — Menu trim (WinUI 3 MenuBar)

Scenegate's mechanism is one `Mode` setting selecting a whole
alternate XUI tree at startup (F297.1); the trim is measured
(F297.2): Communicate and Build dropped entirely (131 vs 208
`menu_item_call`, ~37% fewer), Advanced / Develop / Admin
remain. In the WinUI 3 shell the trim is a `MenuBar` built
once at session-window construction from the loaded mode:

- Simplified: no Communicate menu (no Friends / IM / Groups
  entries) and no Build menu. The WinUI shell HAS a Build
  menu to hide (unlike the bridge, which has no build UI) —
  the trim there is real, not notional.
- Extended: the full menu set.
- Advanced / Develop / Admin menus stay visible in both
  modes (their *contents* may differ — not diffed in the
  survey; do not invent a contents trim).
- A mode flip while connected re-sends AgentUpdate at once
  (far live now) but does NOT rebuild the `MenuBar` — the
  layout applies at the next login, as in the bridge.

## §4 — Draw distance → Filament camera far

The mode's draw distance flows through the core `agentUpdate`
far value (`ViewerSession.kt:6017`, `farMeters =
drawDistanceMeters()`); the sim re-streams at the new
distance. The WinUI Filament camera's far plane is a SEPARATE
number (the renderer's cull, like the bridge renderer's own
`drawDistance`): do NOT wire the mode value into the Filament
far plane as if they were one setting. The bridge keeps them
separate for the same reason (its LOD draw distance owns the
renderer); if a later chunk unifies them, that chunk pins the
coupling explicitly. Until then the mode value is the interest
distance only.

## §5 — First-run onboarding (WinUI 3)

On `firstRun` true the session window opens in Simplified mode
with the MODE section's welcome line visible; no separate
onboarding wizard is built in this chunk (Scenegate's
onboarding IS the simplified tree, not a wizard). The welcome
line is the onboarding surface. Clearing happens once, on the
first successful login, and the mode stays Simplified until
the user flips it.

## §6 — File location on Windows

Both the bridge and the WinUI 3 shell store the file relative to
the executable directory (parent directory of `LinkpointWinUI.exe`
via `GetModuleFileNameW`, governed by
`docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`
— never an `ApplicationData` local folder or OS-global AppData
root). The file name keeps the same slug
(`viewer-mode-<grid>-<user>.txt`) and the core's
`linkpoint-viewer-mode v1` format verbatim, so a user upgrading in
place or moving the portable folder keeps one mode.

## §7 — What is NOT in this chunk

- No first-person default camera mode (U-61).
- No status-bar / camera-floater trim decision (O297.6 — the
  survey shows simplified ships its own status bar + camera
  floater; whether the WinUI shell trims those too is an open
  scope call, not defaulted here).
- No `setMenuMode` body pin (O297.5 — unpinned in Scenegate
  source; the XUI-subdir resolution is inferred).
- No restart-vs-live-rebuild decision beyond the carried
  default (restart at startup; §3).

## §8 — Open items

- O-M61-1 (C-ABI): no `lp_viewer_mode*` names exist yet — the
  mode verbs (`setViewerMode` / `loadViewerMode` /
  `viewerModeText`, the mode state snapshot, the first-login
  flag) need a C-ABI claim before the native shell can call
  them; names proposed-only, never used here.
- O-M61-2 (file home): **Closed** — resolved in favor of
  executable-relative storage beside `LinkpointWinUI.exe` (§6,
  `docs/WINUI-TRANSITION-CONTRACT.md`, `PortableStoragePolicy.h`).
- O-M61-3 (trim scope): status-bar / camera-floater trim
  (O297.6) — open scope call.
- O-M61-4 (restart): whether a mode flip should offer an
  immediate session-window rebuild instead of waiting for the
  next login — open; the carried default is next login.
- O-M61-5 (live leg): the whole U-56 bridge leg is
  UNVERIFIED-ON-WINDOWS until Joe runs it on his PC
  (fresh install Simplified, first-run cleared on login,
  far 64/128/64 across flips, trim visible).

## §9 — Verification owed (WinUI shell, Joe-gated)

Fresh install → Simplified, first-run line shown; login →
first-run cleared and persisted; flip to Extended → far
128 m (AgentUpdate re-sent at once); flip back → 64 m;
relogin in Simplified → Communicate + Build menus absent,
Advanced / Develop / Admin present; relogin in Extended →
full menus. None of this is provable in this sandbox.
