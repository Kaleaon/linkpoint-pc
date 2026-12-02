# Mirror cycle 73 — Windows follow-up: Studio landing cb2c91d2 (media + diagnostics telemetry)

**Status: bridge delta-mirrored this cycle; WinUI 3 native shell is SPEC-ONLY.
No WinUI code was written, no second implementation exists.**

Target: the Studio landing on Kaleaon/Linkpoint-Android remote main
`cb2c91d2` (2026-12-02T18:14:01Z = 12:14:01 CST; parent `bc6b3526`,
tree `89e769aa`): "feat: add media support and diagnostic telemetry".
53 files added + 45 changed. The avatar/animation/UI pile in that
landing is INVENTORY ONLY this cycle, not landed. The compileSdk 36
downgrade + AAR metadata waiver is Android-toolchain-only — NOT
copied. U-67 is NOT landed in base — not claimed.

## What this cycle did

Three seams, in Windows parameters, against the remote Android tree
read by blob (all five SHAs verified with `git hash-object`):

1. **U-32 adapter** — `AndroidWebRtcVoiceEngine.kt` (`55dd9ece`) +
   `VoiceEngine.kt` (`93b54db8`) vs the bridge's `WebRtcEngine.kt`.
2. **Diagnostics** — `AutoBugReporter.kt` (`b25450bf`) +
   `BugReportModels.kt` (`5223db02`) vs the bridge's `BugReports.kt`
   + the staged base diagnostics package.
3. **XR step 2** — `OpenXrSessionManager.kt` (`c3db268a`) as a
   spec/contract note + the pure head-tracker math in the bridge.

### Verified identical (no change)

- **Core voice contract byte-identical.** base-seed's
  `VoiceEngine.kt` hashes to `93b54db8` — the same blob the
  Android tree carries. The six contract points (Unified Plan,
  MAXBUNDLE, REQUIRE RTCP mux, "SLData" before offer, mic track
  before offer, SDP as strings, idempotent close) are the same
  contract the bridge already implements.
- **APM plan identical.** The bridge `VoiceApmConfig` data class +
  `fromSettings` are identical to the trunk's
  `VoiceApmConfig.kt` (`4c4ee9b1`, re-checked this cycle — cycle 70
  already verified it; zero drift since).
- **DEFAULT settings → same four APM booleans.** Android's offer
  MediaConstraints from `VoiceProcessingSettings.DEFAULT`
  (EC on, AGC on, NS level 4 → on, high-pass on) match the bridge
  plan from the same defaults, pinned by selftest. The off-state
  matches too (EC/AGC/NS off, high-pass still on).
- **Factory/ADM/APM application.** Android builds its factory with
  `JavaAudioDeviceModule` (hardware AEC/NS flags from the settings)
  + the APM media constraints; the bridge builds its factory with
  the Windows ADM layer fallback chain (6.0.4 fix) + the factory
  `AudioProcessing` carrying the same plan. The hardware flags are
  Android-only (the Java SDK's `setUseHardware*`); Windows Core
  Audio exposes no such toggle to libwebrtc — already recorded in
  `WebRtcEngine.kt`, unchanged.
- **Data channel shape.** Android: ordered, `negotiated = false`.
  Bridge: `RTCDataChannelInit` javap-verified defaults are exactly
  that (`ordered=true`, `negotiated=false`, `maxPacketLifeTime=-1`,
  `maxRetransmits=-1`, `id=-1`, `priority=LOW`); the bridge now pins
  the shape through `VoiceEngineTranslation.dataChannelInit()`
  instead of an inline init.
- **Install point — deliberate difference, not drift.** Android
  installs its engine once at host init (`ViewerHost`,
  `session.voice.engine = voiceEngine`). The bridge installs lazily
  at join via `installVoiceEngine` so login never loads the
  natives. Both hand the core the same boundary.

### Landed this cycle (bridge code)

1. **`VoiceEngineTranslation.offerOptions()` + `dataChannelInit()`.**
   The offer options the bridge passes to `createOffer` are now a
   named, pinned translation (bare `RTCOfferOptions()`: no ICE
   restart, VAD on) instead of an anonymous inline construction;
   `Peer.createOffer` / `Peer.createDataChannel` use them.
2. **`BugReports.recordBreadcrumb(category, message)`.** Android's
   breadcrumb ring in the bridge's log-tail form: a sanitized
   (core `ReportRedactor`), 240-char capped `[category] message`
   line in the `LpLog` buffer, so it ships in the next report's log
   tail. Buffer-only, not the log file — the way Android's
   breadcrumbs live in the report, not logcat. `install()` records
   one `lifecycle` breadcrumb, mirroring Android's init line.
3. **`BugReports.pendingCrashCount()`.** The bridge's form of
   Android's `pendingCrashPrompt`: how many queued reports are
   CRASH kind, including ones restored from a previous run's
   on-disk queue at install time. The base schema has no reviewed
   flag, so "pending" means queued, not unreviewed.
4. **`XrHeadTracker`** (`XrSeam.kt`): the Android IMU path's math as
   pure functions — `recenterQuat` (conjugate of the raw pose),
   `multiply` (Hamilton product), `normalize` (zero-norm →
   identity), `deltaQuat` (invBase × raw, normalised), `yawPitchDeg`
   (Android's exact formulas: yaw `atan2(2(wz+xy), 1−2(y²+z²))`,
   pitch `asin(2(wy−zx))` clamped). Selftest pins the 90° yaw /
   90° pitch goldens, recenter-to-identity, scaled-pose
   normalisation, and non-finite rejection — with one honest
   correction found by the first run: at pitch 90° yaw is undefined
   (gimbal lock; the `atan2` denominator is zero and its sign is
   pure rounding — Android Float gives 0, bridge Double gives 180),
   so the check pins pitch 90 and accepts either singular yaw. A
   second run found the pitch golden itself needs a 1e-4 tolerance,
   not 1e-9: `asin` near ±1 amplifies a 1-ulp input error
   (`2·sin²(π/4)` = 0.9999999999999998) into ~1.2e-6 degrees.

### Divergence found — diagnostics schema (FLAG FOR THE COORDINATOR)

The Android tree's `core/diagnostics/` contains ONLY
`BugReportModels.kt` (`5223db02`) — a rich `BugReport` schema
(severity taxonomy ×6: FATAL_CRASH / NATIVE_OR_ANR /
RENDERER_ERROR / NETWORK_ERROR / NON_FATAL_ERROR / USER_FEEDBACK;
SHA-256 fingerprint dedup with `occurrenceCount`; breadcrumbs;
`.filamat` material compile records; status lifecycle
PENDING / SENT / FAILED / DISMISSED; `reviewed` flag; Markdown
formatter; a sanitizer that is a superset of the base redactor —
emails, bare Bearer tokens, IPv4 except loopback, URL creds,
`mfa_hash`/`mfa_token`, `circuit_code`). It does NOT contain the
staged base package (`BugReport.kt` schema v1,
`DiagnosticsReporter`, `LogBuffer`, `ReportRedactor`) — the Studio
landing built a parallel diagnostics model in its own `core/`
instead of using the staged base package. The Windows bridge uses
the base schema v1. The bridge does NOT re-implement the Android
model here (brief: note divergence, do not invent a second
implementation). Reconciling the two schemas — severity taxonomy,
fingerprint dedup, redaction superset, breadcrumbs, material
records, previous-run native-exit detection — is a BASE follow-up:
either the base package adopts the richer model (and the bridge
adopts it with the shells), or the Android tree is brought back to
the staged package. Until then the shells' reports are not the
same shape.

Smaller divergences in the same area, also base follow-ups, not
bridge code:

- **Redaction superset** (above): base `ReportRedactor` covers
  key-shaped assignments + `Authorization:` headers only.
- **Endpoint validation:** Android's `isValidEndpoint` accepts
  `https://` + `http://127.0.0.1` + `http://localhost` only; the
  base `DiagnosticsReporter` validates nothing.
- **Material compile records:** Android attaches
  `MobileMaterialCompiler.records` (`.filamat` name/source/size/
  ms/error) to every report. The bridge has no material-compile
  hook (only `FilamentVersion.kt` mentions `.filamat`, in KDoc) —
  nothing to attach yet.
- **Previous-run native crash / ANR detection:** Android inspects
  `ActivityManager.getHistoricalProcessExitReasons` (API 30+) at
  startup for native crashes, ANRs, and low-memory kills. The
  Windows equivalent is the WinUI 3 SEH / vectored handler
  (spec only, `mirror64-windows-followup.md`) + the JVM handler
  here; `pendingCrashCount()` covers the queued-crash signal only.
- **Share / copy:** Android shares a report via FileProvider and
  copies Markdown to the clipboard. No Windows shell equivalent
  yet — the bridge's `manualReport` + on-disk `bug-reports/` queue
  is the export path.

### Divergence found — voice listen-only (O-73-V1, OPEN)

Android's `addMicrophoneTrack` returns silently without a track
when `RECORD_AUDIO` is not granted — listen-only: the offer still
negotiates audio receive. The bridge's `addMicrophoneTrack` throws
`VoiceException` on any mic failure and the join fails. The trunk
degrades; the bridge fails clean. Flipping that is a join-semantics
+ panel-state decision (the WinUI shell has no listen-only state
yet — the panel currently explains a mic failure as a join
failure), so it stays open, not a silent change. If the core ever
gains a listen-only state, the bridge adopts the trunk shape.

### Not drift (recorded, not changed)

- **Offer receive flags have no binding knob.** Android passes
  `OfferToReceiveAudio=true, OfferToReceiveVideo=false` in its
  offer MediaConstraints. webrtc-java 1.0.2's `RTCOfferOptions`
  exposes NO offer-to-receive fields (javap: only `iceRestart`,
  `restrictToStableOrHaveLocalOffer`, `voiceActivityDetection`).
  The native default governs, with the mic track already added
  before the offer (contract point 3). Whether the native default
  offers audio receive here is a live-leg question, not a claim.
- **AudioManager comms mode.** Android sets `MODE_IN_COMMUNICATION`
  on peer-connection creation and restores it on close. Windows
  has no equivalent — the ADM owns the audio session. Nothing to
  mirror.
- **Engine release.** Android's `release()` disposes factory + ADM.
  The core `VoiceEngine` has no release method; the bridge's
  factory/module live for the app lifetime. Not a gap.
- **Mic track / stream labels.** Android `ARDAMSa0` / `ARDAMS`,
  bridge `linkpoint-mic` / `linkpoint-voice` — local labels, no
  interop effect.

## XR step 2 — contract (spec note, no native code)

Android's `OpenXrSessionManager` is a runtime probe + IMU fallback,
NOT a native session: it queries the
`org.khronos.openxr.OpenXRRuntimeService` intent and a known-package
list (Meta Horizon OS, Android XR, Pico XR, Monado, Steam Link XR),
binds the hardware rotation-vector sensor
(`TYPE_GAME_ROTATION_VECTOR` / `TYPE_ROTATION_VECTOR`), feeds the
delta quaternion into the stereo rig, and derives yaw/pitch for a
status readout. There is no `xrCreateSession`, no swapchain, no
frame loop in it — the native session is still bridge step 2 on
every platform, and the bridge mirrors only the math the Android
file actually ships (`XrHeadTracker`, above).

Windows translation of the probe half:

| Android surface | Windows translation |
|---|---|
| Intent-service query + known XR packages | OpenXR loader instance enumeration (`xrEnumerateInstanceExtensionProperties` / `xrCreateInstance` probe) against the installed runtimes: Windows Mixed Reality (Holographic), SteamVR, Oculus/Meta, Varjo, Monado. No loader staged on this VM, no native code here. |
| `TYPE_GAME_ROTATION_VECTOR` sensor | `Windows.Devices.Sensors` OrientationSensor, or a `SpatialLocator` head pose when a Mixed Reality headset is present. Same ENU Z-up quaternion convention. |
| `recenter()` (conjugate of the raw pose) | `XrHeadTracker.recenterQuat` — landed in the bridge. |
| `onHeadPose` delta → `CameraRig.stereo` | `XrHeadTracker.deltaQuat` → `XrCameraRig.eyeViews` head orientation — landed. |
| `XrRuntimeStatus` (detected / runtimeName / hasRotationSensor / trackingActive / yaw / pitch) | `XrProbeResult.Present` / `Absent` (already in the seam) + `XrSessionState.SESSION_RUNNING` (already in the controller) + `XrHeadTracker.yawPitchDeg` (landed). |
| XR IPD pref 55–74 mm (`xrIpdMm`) | Bridge `XrCameraRig.DEFAULT_IPD_METRES` 0.064 m — consistent; the live path uses the runtime's per-eye poses verbatim. |

Still owed, unchanged from step 1: the native session
(`xrCreateSession` + graphics binding Vulkan), swapchain images as
Filament external render targets, the frame loop
(`xrWaitFrame` / `xrBeginFrame` / `xrLocateViews` /
`xrEndFrame`), controller profiles, and any WinUI XR UI surface.
No OpenXR SDK staged, no loader linked, no headset, no runtime on
this machine.

## Open items (not this cycle)

- **O-73-V1:** Voice listen-only vs fail-join (see above). Needs a
  core/panel decision before the bridge changes `addMicrophoneTrack`.
- **O-73-D1 (coordinator):** Android diagnostics schema vs staged
  base package (see above). Base follow-up; the bridge follows
  whichever schema base lands.
- **O-73-D2:** Base redaction superset + endpoint validation (see
  above). Base follow-ups.
- **O-73-X1:** Native XR session / swapchain / frame loop — bridge
  step 2, device-gated, no SDK staged.
- **O-73-X2:** WinUI 3 shell has no XR UI surface (no runtime
  status row, no "enter VR" control). Shell work once a device
  exists.
- **O-73-M1:** The Media3 parcel-audio / material-compiler /
  input-device-tracking parts of `cb2c91d2` are inventory only this
  cycle (avatar/animation/UI pile not landed).

## Verification (this cycle)

- Isolated scratch build + `--selftest` (see
  `hidden_files/mirror73-verify-build.log`): full-tree kotlinc
  compile clean; selftest ALL CHECKS PASSED (1616 → 1631, +15:
  offer options, data-channel init, DEFAULT APM booleans,
  processing-off high-pass, breadcrumb lands / redacted / capped,
  pending-crash count / flush clears, XR yaw 90 / pitch 90
  (singular yaw accepted) / identity / recenter / scaled recenter
  / non-finite rejection).
- No MSVC/WinUI compile here — UNVERIFIED-ON-WINDOWS until Joe runs
  it. No live-socket tests. No live voice leg (no device, no
  runtime, no headset): the voice half is adapter + contract +
  APM only; the XR half is probe math + state machine + honest
  no-runtime stub, exactly as §9 scopes steps 1–2.
