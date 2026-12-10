# Mirror cycle 419 — Windows follow-up (WebRTC voice parity)

Target: Android PR62 facb66d0 "WebRTC voice parity: TURN config,
10 Hz spatial poses, auto-rejoin, and reactive mute" (13 files
+696/-93, in Android main 5959400e). Exact constants/logic read via
the PAT route (commit + VoiceController/VoiceSession/SlData/
VoiceTypes/VoiceEngine/SoundController at facb66d0).
Landed locally only (NOT pushed — push waits on the Shout-fix
re-chain onto pc remote head 9637acf8; Windows loop owns it).

## Landed

- `winui/LinkpointWinUI/VoiceParityPolicy.h` — pure C++ header/logic
  (no WinRT/UI/engine/sockets):
  1. TURN/ICE: `defaultStunServers` (agni 3 hosts, other grids 2,
     `stun:stunN.<grid>.secondlife.io:3478`, blank/null grid none),
     cached provisioned servers win at join, non-empty provisioned
     list is cached + applied to the live peer before the remote
     answer, username/password set only when non-empty, RTC policy
     Unified Plan / max-bundle / require RTCP mux / GATHER_CONTINUALLY,
     single ICE-failure retry gate (not itself a retry, started
     without cached servers, cache now non-empty, session current,
     not already triggered — a second failure ends FAILED).
  2. Spatial: 100 ms (10 Hz) interval, `globalPosFromRegionHandle`
     (double, centimetres), `Heading` identity/fromYaw/fromForward/
     fromQuaternion (x100, degenerate forward -> identity), exact
     `{"sp":..,"sh":..,"lp":..,"lh":..}` frame, latest-wins
     `SpatialPoseGate` (unchanged pose not re-sent; mark sent only
     on successful send), speaker fallback avatar -> region pos,
     ears-at-camera listener selection.
  3. Auto-rejoin: Local join sets intent, Multiagent clears it;
     region entry preserves Multiagent, leaves spatial keeping
     intent; parcel info stashed while availability Unknown,
     applied when WebRtc, spatial left (intent kept) when
     Unavailable; parcel disabled = empty channelUri or non-empty
     server type != "webrtc"; already-connected same channelUri is
     a no-op; parcelLocalId 0 -> null. PR62 has NO backoff timer —
     rejoin is event-driven (SimulatorFeatures + ParcelProperties)
     and the only cap is the single ICE retry; none invented.
  4. Reactive mute: one muted flag for UI + mic; user toggles set
     either way, inbound self moderator-mute sets true, moderator
     unmute never unmutes; new/swapped track inherits mic-enabled;
     processing swap skipped for closed/listen-only peers.
- `runVoiceParityPolicySelfTest()` in the same header (authored
  checks incl. PR62's spatial test vectors; not wired into the app).
- Header registered as `ClInclude` in `LinkpointWinUI.vcxproj` +
  `.filters`.

## Verification

Host g++ -std=c++17 -Wall -Wextra -Werror compile + run of the
self-test on Linux: 69 checks, failures=0, exit 0; git diff --check
clean. No MSVC/WinUI compile — UNVERIFIED-ON-WINDOWS.

## Catch-up / not claimed

- Contract-only: the WinUI shell has no live voice surface (no
  WebRTC engine, peer connection, data channel, or voice UI in
  winui/), so nothing is wired live. The Kotlin bridge's VoicePanel
  is a separate surface and was not touched. When the desktop
  voice engine lands, bind createPeerConnection/updateIceServers,
  the 100 ms spatial ticker, parcel/region rejoin drivers, and the
  mute UI to this policy.
- MSVC compile of the header inside the WinUI project still owed
  (Joe's PC / CI); live TURN/spatial/rejoin proof needs a real
  region + voice server.
