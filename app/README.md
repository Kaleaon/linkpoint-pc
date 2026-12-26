# app/ — Milestone 1–6 bridge app

A small Kotlin/Swing front-end over the linkpoint-base core
(`LoginClient` + `ViewerSession` from base-seed's `commonMain`/`jvmMain` —
the same grid-verified core the Android app uses). It exists to prove real
grid login on Windows today, packaged plug-and-play with a bundled JRE on
the base-tester pattern.

**This is a functional bridge, not the destination** — and until the
native WinUI 3 shell reaches feature parity, **`app/` (plus shared
`linkpoint-base` `commonMain`) is the required Windows delivery target
for all Android mirror cycles** (see
[`docs/WINUI-POLICY-TRIAGE.md`](../docs/WINUI-POLICY-TRIAGE.md)). The
Windows shell this repo is pinned to — C++ (MSVC) + WinUI 3 via
C++/WinRT, Filament on Vulkan, calling the base DLL through its C ABI —
replaces it milestone by milestone (see the roadmap in the repo README).
Nothing here pretends to be that shell.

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
  balance display with a refresh button. Honest gaps at the time, not
  faked: the core then had no group chat (groups were list-only), no
  per-conversation unread counts or typing indicators, no
  remove-friend/rights/mute, no payments or transaction history, and
  incoming item offers arrived as system text only, not actionable
  offers. Milestone 6 (below) closed every one of those gaps against
  the current core.
- The password is held only in memory during a login call; the core
  hashes it (`$1$` + MD5; truncated to 16 characters only for Linden
  hosts, mirroring the official viewer — other grids get the full
  password) before anything goes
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
- Milestone 6 (6.0.0 — base refresh + self-update): the app was
  rebuilt against the current linkpoint-base (the core's full
  standard-feature pass: U-14–U-31, U-51–U-56, the native CME fix).
  The base API moved under the app — the common `Uuid` replaced
  `java.util.UUID` across the models, the JVM/Android-shared actuals
  moved to a `javaMain` source set, and atomicfu + kotlinx-datetime
  joined the dependency set (build.sh packs both) — and every tab
  was re-wired to the current surface. Newly wired: all seven
  `PendingOffer` kinds in the Offers tab (script dialogs answer
  through `respondToScriptDialog` with the dialog's own buttons;
  page offers open in the browser); per-conversation unread counts,
  mark-read-on-open and typing indicators both ways in Messages
  (U-18, via `conversationStore`); real group chat in the Groups tab
  (U-14 — group-session entries are separated from one-to-one IM by
  their session id); Remove friend (U-16); a Transactions tab fed by
  `transactionHistory` (U-21, session-only by protocol design); and
  a Mute tab over `muteStore` + the add/remove mute verbs (U-15).
  Plus self-update: a "Check for Updates" button on the login window
  and in the session header fetches `update.json` from this repo's
  main branch, compares versions, downloads the release zip with
  progress, verifies its SHA-256 before applying, and hands the swap
  to `apply-update.bat`, which waits for the app process to exit,
  copies the staged tree over the install, and relaunches. 6.0.0 is
  the first release the button can find. Still shell-side follow-up
  (core surfaces exist, no PC UI yet): directory search, profiles/
  picks, inventory mutation UI, area search/derender, the animation
  override, poser/photo tools, chat-history sync, game control, and
  the simplified-mode shell trim.
- Milestone 6.0.1 (the logout teardown fix): Joe's 6.0.0 log — a
  successful live-grid login and ~80 s in-world — showed two uncaught
  exceptions during logout. (1) The 3D render loop's bare
  `Thread.sleep` calls let stop()'s interrupt escape as an
  InterruptedException to the uncaught handler; the loop now sleeps
  through `sleepUnlessStopped`, which reads interruption as the
  normal stop signal, and stop() joins the render thread (1 s cap)
  before disposing the canvas. (2) The canvas was disposed twice —
  stop()'s explicit `disposeCanvas()` and AWT's removeNotify during
  Frame.dispose — and lwjgl3-awt's second dispose NPEs inside
  JAWT_FreeDrawingSurface on the freed surface; the canvas subclass
  now funnels every dispose through a `OnceOnly` guard so the native
  dispose runs exactly once. The uncaught handler and AppLog stay —
  they worked as designed; a normal logout now produces no ERROR
  entries. AppLog's startup line also carries the version now
  (`startupLogLine()`), so a returned log names its build.
- Persistence hardening: every settings store now writes through
  `AtomicFiles` instead of truncating the live file — content goes to a
  temporary file in the same directory, is flushed and fsynced, and
  replaces the target with one atomic rename. A crash, a full disk or a
  failed write leaves the previous file intact instead of an empty one
  that silently reloads as defaults (which used to cost the install its
  device id and every per-account preference), and no temporary file
  survives either outcome. `AppConfig.save` reports success instead of
  swallowing it, and the three call sites that used an exception as
  their success signal read that return value now. `AppLog` also
  rotates at 1 MiB into a single `linkpoint-pc.log.1` backup, so a
  long-running install no longer grows its log without bound. Thirty
  call sites across nineteen files, plus the two `Properties` stores;
  see `docs/PERSISTENCE-HARDENING.md` (verified on `windows-latest` NTFS
  in `.github/workflows/ci.yml`).
- Portable media runtimes & WebView2 isolation: Windows releases bundle
  a trimmed 64-bit `libvlc` runtime inside `app/vlc/` (`libvlc.dll`,
  `libvlccore.dll`, audio/video streaming plugins without Qt GUI or
  skins, and LGPL-2.1 license notices) plus `app/WebView2Loader.dll` so
  parcel audio, video/HLS streaming, and Shared Media work on clean
  Windows hosts without installing VLC. Per-grid WebView2 profiles
  (`grid_<key>`) live under `AppDataPaths.dataDir()/webview2/`
  (`%LOCALAPPDATA%\Linkpoint\webview2\` for standard installs, or
  `<installDir>\webview2\` in portable mode via `--portable` /
  `portable.txt`) and are protected across self-updates. In portable
  mode, host-OS runtime probes (`C:\Program Files\VideoLAN\VLC`,
  `/usr/lib*`, and OS Evergreen WebView2) are disabled by default unless
  opted in under Settings -> Parcel audio & Object Media.
- Optional Fixed Version WebView2 sidecar (offline Windows hosts): the
  default release ZIP does not bundle the ~150 MB Chromium Fixed Version
  WebView2 runtime. On offline Windows hosts without Microsoft Edge
  WebView2 Evergreen Runtime (or for strictly self-contained portable
  runs), download the x64 Fixed Version WebView2 Runtime `.cab` from
  Microsoft and extract its contents into `app/webview2/` next to
  `LinkpointPC.exe` (so `app/webview2/msedgewebview2.exe` exists).
  Linkpoint PC probes `app/webview2/` before any host Evergreen runtime
  and falls back cleanly to **Open in Browser** when no runtime is
  available.
- `--selftest`: 1535 non-network checks (grid selection, name parsing,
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
  classpath, plus the M6 checks: the update manifest parser, the
  version comparison, the SHA-256 digest against the FIPS vector, the
  apply-script shape, group-session separation, and the transaction /
  mute line helpers, plus the 6.0.1 checks: the render loop's quiet
  interrupted stop, the exactly-once guarded dispose, and the
  versioned startup log line, plus the persistence checks: atomic
  replace semantics, the old file surviving a failed write, no leftover
  temporary files, the settings round-trip, and log rotation) printing
  PASS/FAIL and ending in `ALL CHECKS PASSED`.

## Installation (Windows)

- **First install (recommended):** Download
  `linkpoint-pc-portable-<version>.zip` from
  [GitHub Releases](https://github.com/Kaleaon/linkpoint-pc/releases/latest),
  extract it to any folder or drive you choose, and run `LinkpointPC.exe`.
- **Self-contained portable state:** The portable archive includes a
  `portable.txt` marker at the root next to `LinkpointPC.exe`. Because
  `portable.txt` is present, Linkpoint PC stores all settings, caches,
  and logs inside the extracted folder and writes nothing to
  `%LOCALAPPDATA%\Linkpoint` or Windows Installer registration.
- **Moving or backing up your installation:** Close Linkpoint PC, then
  move or copy the entire extracted folder to another directory, drive,
  or backup location. Launching `LinkpointPC.exe` from the new path
  preserves all settings, caches, and logs automatically.
- **In-app updates:** Clicking **Check for Updates** downloads the
  allowlisted updater archive (`linkpoint-pc-app-<version>.zip`, which
  omits `portable.txt`) via `update.json` and swaps only `app/`,
  `runtime/`, `LinkpointPC.exe`, `LinkpointPC.bat`, and `README.txt`.
  Portable installs keep their `portable.txt` and folder-local data, and
  existing `%LOCALAPPDATA%\Linkpoint` installs keep their existing data
  directory.

## Build

`./build.sh` — standalone kotlinc 2.4.21 + JDK 21 against a base-seed
checkout (pass `BASE_SEED=` if the checkout is not where the script's
default arithmetic looks); dependency jars are the exact versions
linkpoint-base declares (kotlinx-coroutines 1.10.2,
kotlinx-serialization 1.8.1, atomicfu 0.29.0, kotlinx-datetime 0.6.2)
plus LWJGL 3.3.6 (core + OpenGL + jawt + lwjgl3-awt 0.2.1, with
Windows natives) for the 3D view, JOrbis 0.0.17.4 for sound decoding,
and webrtc-java 1.0.2 (API + Windows x86_64 natives) for the voice
engine. Verified in the build sandbox: compile 0 errors, selftest
1535/1535, including a run from the packaged layout. The script pins the
compiler heap (`JAVA_OPTS=-Xmx3g` when unset) — the same value
`build-windows.ps1` passes to the compiler directly. Without it the
default launcher heap is too small for the base plus the app in one
invocation and the compiler dies with `OutOfMemoryError` mid-resolve.

## Continuous integration

`.github/workflows/ci.yml` builds the app and runs the full selftest on
every push to `main` and every pull request (ubuntu-latest, the same
`app/build.sh` this sandbox uses, against a fresh linkpoint-base
checkout), so a change is compiled before a release tag is cut rather
than by the release runner afterwards. Two checks ride along that
nothing ran before: `winui/generate_resw.py --check-only` proves the
generated `.resw` catalogue still equals the core inventory, and
`tools/check-release-consistency.py` proves `update.json` names the
same version the app reports (a manifest pointing at the wrong zip is
silent on the user's side). Releases still come from
`.github/workflows/build-release.yml` on a `v*` tag.

The sandbox cannot hold a grid session (its network never delivers
simulator-to-viewer UDP), but the 6.0.0 sign-in path was exercised
headlessly through the build's own classes — the same `LoginClient`
request the login window sends, over the app's own HTTP stack —
against the local OpenSim test grid: the login succeeded and the
full response (identity, inventory skeleton, session details) came
back correctly. Joe's runs of the M1, M2 and M5.1 packages on his
Windows PC completed live grid logins — the M5.1 log showed the
session window open with only the 3D view failing, which 5.2 fixed.
The 6.0.0 package's own Windows run is his next test.

## Trademark notice

Second Life is a trademark of Linden Lab; this project is not affiliated with or endorsed by Linden Lab.
