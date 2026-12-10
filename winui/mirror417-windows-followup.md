# Mirror cycle 417 — Windows follow-up (CinematicLook)

Target: Android 087c87c7 CinematicLook core contract.
Landed locally only (NOT pushed — push waits on the Shout-fix re-chain
onto pc remote head 9637acf8; Windows loop owns it).

## Landed

- `winui/LinkpointWinUI/CinematicLook.h` — pure C++ header/logic
  (no WinRT/Filament/UI): `PhotoLookFilter` (Neutral / Golden Film /
  Noir B&W / Cyber Neon / Pastel Dream / Arctic Frost with
  exposure/contrast/saturation/temperature values), `ToneMapperCurve`
  (Neutral/ACES/Filmic/Linear), `StudioBackdropMode`
  (World/StudioBlack/StudioWhite/ChromaGreen/SoftSlate with
  replacesWorld + RGB), `CinematicLookSettings` defaults
  (Neutral/Neutral/0/1/1/0, DOF off, 4.0 m focus, f/2.8,
  isolateSelfOnly false, World backdrop), and `resolveCinematicLook`
  with the contract clamps (exposure ±2.5, contrast 0.4–2,
  saturation 0–2, temperature ±1, focus 0.5–120 m, f-stop 1.4–16,
  CoC scale clamp(2.8/fStop, 0.18, 2.2)) and active rule (DOF, or
  non-Neutral filter/tone, or any resolved channel outside the 0.02
  deadband; backdrop/isolate alone do not activate).
- `runCinematicLookSelfTest()` in the same header (authored checks;
  not wired into the app).
- Header registered as `ClInclude` in `LinkpointWinUI.vcxproj` +
  `.filters`.

## Verification

Host g++ compile + run of the self-test on Linux (see STATE.md
cycle-417 entry for the result). No MSVC/WinUI compile —
UNVERIFIED-ON-WINDOWS.

## Catch-up / not claimed

- No live Filament post-process, DOF, backdrop rendering, or
  isolate-self wiring; no settings UI (desktop mouse/keyboard
  controls are a later chunk).
- Persistence keys for the settings are not pinned here — take them
  from the Android source when the UI chunk lands.
- MSVC compile of the header inside the WinUI project still owed
  (Joe's PC / CI).
