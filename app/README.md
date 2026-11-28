# app/ — Milestone 1–5 bridge app

A small Kotlin/Swing front-end over the linkpoint-base core
(`LoginClient` + `ViewerSession` from base-seed's `commonMain`/`jvmMain` —
the same grid-verified core the Android app uses). It exists to prove real
grid login on Windows today, packaged plug-and-play with a bundled JRE on
the base-tester pattern.

**This is a functional bridge, not the destination.** The Windows shell
this repo is pinned to — C++ (MSVC) + WinUI 3 via C++/WinRT, Filament on
Vulkan, calling the base DLL through its C ABI — replaces it milestone by
milestone (see the roadmap in the repo README). Nothing here pretends to
be that shell.

## What it does

- Login window: avatar name, password, grid picker (Second Life Agni,
  OSGrid, local OpenSim at `http://127.0.0.1:9000/`, custom URI).
- MFA prompt-and-retry when the core's `LoginFailure` reports
  `mfaRequired`; the returned device MFA hash is kept in the local
  settings file so the device is not challenged again.
- Session window: agent name, region name and balance from the session's
  StateFlows, a local-chat view fed by `ViewerSession.chat`, a say box
  wired to `ViewerSession.sendChat`, and a clean `logout()`.
- Milestone 2 (chat/social), all wired to the core's real session APIs:
  local chat with timestamps and system lines styled apart; IM
  conversations grouped app-side by partner (list + per-person panes,
  open-by-UUID, IM buttons on the Friends and Nearby tabs); friends list
  with live presence from the session's `OnlineStatus` handling, friend
  requests sent by UUID and incoming offers accepted/declined; nearby
  people with distances; teleport offers accepted/declined; groups list;
  balance display with a refresh button. Honest gaps, not faked: the
  core has no group chat (groups are list-only), no per-conversation
  unread counts or typing indicators, no remove-friend/rights/mute, no
  payments or transaction history, and incoming item offers arrive as
  system text only, not actionable offers.
- The password is held only in memory during a login call; the core
  hashes it (`$1$` + MD5 of the first 16 characters) before anything goes
  on the wire. It is never stored or logged. The settings file
  (`linkpoint-pc.properties`, next to the app) holds grid, user name,
  device id and the MFA device hash only.
- Milestone 3, first slice (the 3D view): a "3D view" tab with an
  LWJGL OpenGL canvas embedded in the session window, rendering only
  what the core surfaces — the region heightfield from decoded
  LayerData with the viewer's own terrain composition blending of the
  four detail textures (plain layer colours until a texture arrives)
  and the water plane at the region's water level; prim geometry from
  the core's `PrimVolume` at real positions/scales/rotations (linksets
  composed), per-face colours and fetched textures from each object's
  TextureEntry (repeat/offset/rotation, fullbright, glow); mesh and
  sculpt objects from the core's decoded assets once fetched (a plain
  box stands in until then); avatars and trees as simple markers;
  sun/ambient/sky from the region environment (EEP/Windlight). Orbit /
  pan / zoom / WASD camera on its own render thread. Honest limits:
  at most 2,500 objects drawn (nearest the view centre, the status
  line reports skips), avatars are markers (no appearance, attachments
  or animation), grass and particles are not drawn, and the textured
  Filament scene belongs to the native shell's later M3 work.
- Milestone 4, Phase A (sound): the session window gains a sound
  strip (enable toggle + master volume, both persisted, plus a live
  "now playing" count). The core's own `SoundScene` mixer does the
  deciding — session sound events (triggers, attached sounds, gain
  changes, preloads) and object-carried sounds, spatialized by the
  core's `SpatialAudio` against the avatar's position and facing,
  loudest 16 channels — and the app supplies the ears: a Java Sound
  backend that decodes the core-fetched Ogg Vorbis assets with JOrbis
  and streams them with per-channel gain/pan applied live, through
  the system default output or the speaker chosen on the Voice tab.
- Milestone 4, Phase B (voice, first slice): a Voice tab with real
  mic/speaker enumeration, a working local microphone check, and a
  readiness evaluation — written when the core had no signaling yet,
  and kept (the readiness evaluation still runs) as the panel's
  diagnostic layer.
- Milestone 5 (voice channels): the core gained its WebRTC signaling
  layer (linkpoint-base `voice/`: the SimulatorFeatures
  `VoiceServerType` gate, parcel voice info, provisioning, SDP/ICE
  trickle, the SLData protocol), and this app supplies the media
  engine behind the core's `VoiceEngine` boundary — `WebRtcEngine.kt`
  over `dev.onvoid.webrtc:webrtc-java` 1.0.2: a Windows Core Audio
  device module, peer connections with max-bundle + required RTCP
  mux, the ordered "SLData" data channel created before the offer,
  the microphone capture track, and engine playout with the panel's
  mic/speaker choices applied by device name (the engine owns voice
  playback; the in-world sound backend is not in the voice path —
  both honour the same chosen speaker). The natives load lazily, on
  the first join only. The Voice tab is a real voice panel now:
  join/leave gated by `evaluateJoin` over the core's availability
  flow (a non-WebRTC region refuses cleanly; nothing is faked),
  participants from the core's flow with live speaking levels,
  per-peer mute/volume, microphone mute and a push-to-talk mode, the
  local mic check, and a group/P2P (multiagent) join row taking the
  channel + credentials from the call's invite (fetching them via
  ChatSessionRequest is core work above this layer). Not fed yet:
  spatial voice updates from the 3D view. A live call can only be
  verified on a real grid; the sandbox proof is the selftest's
  plumbing suite — the real `VoiceController` driven over a fake
  engine and fake caps, asserting the boundary call order, trickle,
  participants and teardown.
- Milestone 5.1 (login-crash hardening): a field report — the app
  vanished at login on a real PC — drove an audit of everything the
  login path builds. The structural defect: the login window was
  disposed before the session window was built, the whole session UI
  was constructed on the event thread with no failure containment,
  and the launcher (`javaw`, no console) left no trace when anything
  threw. Now: the session window is built and shown first and the
  login window disposed only once it is up, with any failure logged
  and reported in the login window's status line; the app keeps a
  plain log file (`linkpoint-pc.log`, next to the app) with an
  uncaught-exception handler and step logging for the login flow
  (grid + avatar name, response outcome, session window open —
  never the password); the 3D view's construction is guarded (its
  LWJGL canvas loads native libraries during class initialisation),
  degrading to a note in its tab instead of taking the session down;
  and the voice engine is no longer installed while the session
  window is being built — the Voice panel is constructed
  engine-less and the engine is installed, guarded, only after
  login completes, a failure leaving voice visibly disabled and the
  session untouched. The webrtc natives still load lazily, at the
  first join.
  One trade is carried knowingly: the login coroutine still catches
  `Exception` only, so an `Error` during the login call aborts the
  login — but it is now *logged* by the uncaught handler instead of
  vanishing, and there is no sensible retry for a login-path `Error`.
  The zip also ships a `LinkpointPC-debug.bat` launcher that runs
  `java.exe` (not `javaw`) with output to `linkpoint-pc-console.log`
  and the JVM exit code in `linkpoint-pc-exitcode.txt`, for the day
  the app ever closes silently again.
- Milestone 5.2 (the 3D view's missing library): Joe's M5.1 log —
  the hardening working as designed — showed the login succeeding
  and the app surviving, but the 3D view degrading with
  `NoClassDefFoundError: org/lwjgl/system/jawt/JAWT` from
  `PlatformWin32GLCanvas.<clinit>`. lwjgl3-awt declares
  `org.lwjgl:lwjgl-jawt` as a compile dependency and its canvas
  classes link it during class initialisation; the jar was never
  packed. It ships now (3.3.6, matching the pinned LWJGL; it has no
  natives artifact — the bindings resolve the JDK's own jawt
  library, `jawt.dll`, verified present in the bundled JRE's bin).
  The full packaged classpath was then audited with `jdeps` against
  lwjgl3-awt's and webrtc-java's declared dependencies: with jawt
  packed, the only unresolved package anywhere in the set is
  `org.lwjgl.vulkan`, referenced solely by lwjgl3-awt's Vulkan
  canvas family (`org.lwjgl.vulkan.awt`), which this app never
  loads — it uses the OpenGL canvas only, and class loading is
  per-class, so the reference is unreachable. webrtc-java declares
  and needs no third-party runtime dependencies. The selftest
  gained load-only classpath checks (the JAWT class plus the 3D
  canvas / voice / sound class families) so a missing jar fails
  here, not on Joe's PC: initialisation is never triggered, since
  that is where the Windows native loads live.
- `--selftest`: 125 non-network checks (grid selection, name parsing,
  password hashing, login-request construction through the real core,
  MFA failure mapping, config round-trip, the M2 helpers, plus the M3
  maths: matrix/camera behaviour, terrain mesh construction from a
  synthetic heightfield, prim-volume sanity, plus the M4 checks: PCM
  gain/RMS maths, the sound fetcher through a stub cap, the playback
  backend over a fake line, the core's mixer end-to-end, the voice
  readiness matrix, the sound/device config round-trip, plus the M5
  checks: the engine adapter's ICE/candidate/data-channel
  translations, the join-gate matrix, participant rows, and the
  join/leave plumbing through the real core voice controller, plus the
  M5.1 checks: the log file's write round-trip, the guarded containment
  of exceptions and class-init errors, and the deferred voice-engine
  install, plus the M5.2 classpath checks: the JAWT class and the 3D
  canvas / voice / sound class families loadable from the packaged
  classpath) printing PASS/FAIL and ending in `ALL CHECKS PASSED`.

## Build

`./build.sh` — standalone kotlinc 2.4.21 + JDK 21 against a base-seed
checkout (pass `BASE_SEED=` if the checkout is not where the script's
default arithmetic looks); dependency jars are the exact versions
linkpoint-base declares (kotlinx-coroutines 1.10.2,
kotlinx-serialization 1.8.1) plus LWJGL 3.3.6 (core + OpenGL + jawt +
lwjgl3-awt 0.2.1, with Windows natives) for the 3D view, JOrbis
0.0.17.4 for sound decoding, and webrtc-java 1.0.2 (API + Windows
x86_64 natives) for the voice engine. Verified in the build sandbox:
compile 0 errors, selftest 125/125, including a run from the packaged
layout.

The sandbox cannot hold a grid session, but Joe's run of the M1
portable package on his Windows PC completed a live grid login on
Nov 28, 2026 — the core's first live-grid proof. The M2 package's own
Windows run is his next test.

## Trademark notice

Second Life is a trademark of Linden Lab; this project is not affiliated with or endorsed by Linden Lab.
