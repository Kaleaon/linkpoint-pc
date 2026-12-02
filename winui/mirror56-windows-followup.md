# Mirror cycle 56 — Windows piece follow-up (U-55 game controller / joystick support)

Bridge piece LANDED (this cycle, Kaleaon/linkpoint-pc): the XInput
gamepad adapter over the core input surface
(`app/src/main/kotlin/app/linkpoint/pc/GameControl.kt`), the Settings
tab Gamepad section (Main.kt), the per-account settings in AppConfig,
the `linkpoint-xinput` JNI binding source
(`app/src/main/native/xinput-bridge.c`), and 31 `--selftest` checks
(`runGameControlChecks`). This file is the WINUI 3 SHELL remainder:
what the native shell must still build, and the live-controller
verification Joe runs on his PC. UNVERIFIED-ON-WINDOWS until then —
no live controller leg is claimed anywhere in this cycle.

Core surface (linkpoint-base remote main f251ca87, landing a87bd38f):
`input/GameControl.kt` (canonical axes/buttons, semantic slots,
calibration, trigger fan-out/merge, default mode mappings verbatim,
keyboard translation, `computeServerState`/`computeActions`, run
hysteresis, `GameControlEngine`, region gate) + the full 32-bit
`AgentControl` table (ALWAYS_RUN deleted — it is NUDGE_AT_POS, bit 19)
+ GameControlData High 33 send-only + AgentRequestSit High 6 +
session verbs (`feedGameControlInput`, `setGameControlMode`, cursor
position/buttons, sit/stand one-pulse, `requestSitOnObject`). Gate:
viewer two-step — seed resolves the SimulatorFeatures cap URL, GET
that URL, read `GameControlEnabled` (a seed POST alone returns the
URL, not the features).

## §1 — What the bridge landed (the parity reference)

| Piece | Contents |
|---|---|
| `GameControl.kt` | `XInputButtons` (XInput.h bits verbatim), `XInputFrame` → `CanonicalGamepadInput` (Y axes negated into SDL convention; triggers one-sided [0, 1]; NO XInput thumbstick dead zone — the core's per-axis calibration is the only dead zone), `GameControlSettings` (sensitivity / per-axis dead zones / invert mask / send-to-server / start mode / per-action rumble toggles), `GamepadPoller` + `XInputGamepadPoller` (JNI, guarded load — idles without the DLL, never throws), `GameControlBridge` (50 ms poll while the region gate is open; misc-bit actions: TOGGLE_SIT → ground sit/stand, TOGGLE_MOUSELOOK/FLYCAM/CURSOR → mode switches, ESC → AVATAR; CURSOR-mode pointer feed; rumble pulses for teleport / IM / collision) |
| `Main.kt` | Settings tab Gamepad section (rows 97–110) + bridge create/start/stop wiring + teleport + IM-arrival rumble hooks |
| `AppConfig.kt` | `gameControl*` fields + `toGameControlSettings()` (per-account store, animesh pattern) |
| `app/src/main/native/xinput-bridge.c` | JNI `pollStateNative` / `setVibrationNative` over runtime-loaded xinput1_4.dll (→1_3 →9_1_0); MSVC `cl.exe /LD` build, no link-time xinput.lib |
| `SelfTest.kt` | `runGameControlChecks()` — 20 checks (button table, Y negation, triggers, sensitivity, dead-zone parse/format, invert mask, calibration, mode names, misc toggles, sit decision, AppConfig round-trip, session feed → flags + wire state, dead-zone feed, cursor semantic slots, bridge mode toggles incl. the held-button edge rule, disconnected sit-toggle swallow, rumble pulse/zero/disabled-toggle, IM rumble dedupe) |

## §2 — The gate rule this leg follows (and its known trade-off)

The bridge feeds controller input ONLY while `session.gameControlEnabled`
is true (the region gate, observed as a flow; the poll loop idles while
closed and the Settings section says so). This is STRICTER than the
core, which would still drive local AgentUpdate flags while the gate is
closed and only withhold GameControlData. Consequence: on a region that
does not advertise the feature (OpenSim's flag value is UNVERIFIED —
the U-55 live leg proved the two-step fetch returns the feature map,
not that OpenSim sets the flag), the controller does nothing at all in
the bridge. The WinUI shell MAY relax this to local-only control
(feed for AgentUpdate flags, never send GameControlData while closed)
— that is a shell decision to record here when taken, not a silent
change: the gate line must keep telling the user which half is live.

## §3 — WinUI 3 shell remainder (M3)

1. **CONTROLLER · GAMEPAD screen (Settings · 4030 GAMEPAD).**
   Translate the bridge Settings section 1:1 — enable, sensitivity,
   dead zone, stick-Y inversion, start mode, send-to-server, the three
   rumble toggles, the gate line. The bridge section is the parity
   reference; the WinUI screen reads/writes the same AppConfig keys
   through the C-ABI settings surface when it lands (no C-ABI gamepad
   surface exists yet — that claim is owed: settings get/set +
   `lp_gamepad_capabilities_json` honesty mechanism, on the U-74
   pattern).
2. **XInput in C++/WinRT.** The native shell polls XInput directly
   (Windows.Gaming.Input or raw XInputGetState — the raw API matches
   the bridge's mapping table exactly; Gaming.Input needs a mapping
   re-derivation, so raw XInput is preferred). The bridge's JNI DLL is
   NOT used by the WinUI shell — it exists only for the JVM bridge app.
   Poll at the shell's frame cadence; feed through the same core
   `feedGameControlInput` surface over the C ABI (the C-ABI claim in
   §3.1 must expose it: canonical axes + button mask + mode set +
   cursor position/buttons + sit/stand one-pulse + requestSitOnObject).
3. **Sit on object.** Wire `requestSitOnObject` to the WinUI 3D
   picker: when the user has an object picked, the TOGGLE_SIT edge
   (X button by default) sits on the picked object; with no pick it
   toggles ground sit/stand as the bridge does. The bridge exposes the
   verb but leaves it unwired (its picker is stubbed).
4. **Cursor mode, native.** Feed the hardware pointer position over
   the 3D view (the bridge feeds the AWT pointer) AND the hardware
   mouse buttons via GetAsyncKeyState (the bridge cannot read them —
   no global hook in Swing — and does not pretend to).
5. **TOGGLE_FLY / TOGGLE_SPEAK.** The bridge logs these without
   actuating (no movement surface, no PTT toggle). The WinUI shell
   owns them: TOGGLE_FLY flips the movement fly flag, TOGGLE_SPEAK
   flips push-to-talk.
6. **Collision rumble.** The toggle is persisted and the trigger
   exists (`rumbleCollision`) but has NO caller — ViewerSession
   exposes no collision event. Wire it when the core gains one; until
   then the toggle must read as pending, never as live.
7. **Multi-controller.** The bridge polls controller 0 only (the
   viewer tracks one active controller). Controller selection is a
   later WinUI item, not this cycle.

## §4 — Build + verification on Joe's PC (the live leg)

1. Build the JNI DLL (bridge app only):
   `cl.exe /LD /I "%JAVA_HOME%\include" /I "%JAVA_HOME%\include\win32"
   app\src\main\native\xinput-bridge.c /Fe:linkpoint-xinput.dll`
   and place `linkpoint-xinput.dll` next to the bridge app.
2. Run the bridge app with `--selftest` — the 31 U-55 checks must
   pass (they pass on this VM without a controller; the poller check
   asserts unavailable there, available on the PC once the DLL is
   present).
3. Log in to a region, open Settings → Gamepad, confirm the gate line
   reads "region supports game control" (OpenSim: report the actual
   flag — if it reads unsupported, that is the §2 trade-off biting,
   and the controller stays idle by design).
4. With an XInput controller connected: left stick walks the avatar
   (up = forward), right stick turns/looks, triggers fly up/down,
   A jumps, B crouches, X toggles sit/stand, START toggles
   mouselook, right-stick click toggles flycam, SELECT toggles the
   cursor. In CURSOR mode the pointer position drives the cursor
   semantic slots.
5. Rumble: teleport pulses both motors, an IM arrival ticks the
   right motor, each toggle in Settings silences its action.
6. Report back: gate flag value on the test region, which of (4)–(5)
   worked, and any dead-zone/sensitivity value that felt wrong
   (defaults: sensitivity 1.0, dead zone 2048).

## §5 — Gaps carried (not hidden)

- G-U55-W1: the sit toggle tracks its own state — a sit made through
  another path (double-click, UI sit button) desyncs it until the
  next ground sit/stand. A core sitting-state flow would fix it.
- G-U55-W2: no C-ABI gamepad surface yet — the WinUI shell cannot
  feed the core until the §3.1 claim lands.
- G-U55-W3: OpenSim's `GameControlEnabled` value unverified — the
  gate may read closed on the test grid (§2).
- G-U55-W4: collision rumble has no trigger (§3.6).
- G-U55-W5: TOGGLE_FLY / TOGGLE_SPEAK unactuated in the bridge (§3.5).
- G-U55-W6: controller 0 only; no controller selection UI.
