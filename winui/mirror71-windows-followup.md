# Mirror cycle 71 — Windows follow-up: Phase 6 XR seam (design §9, U-33)

**Status: bridge landed this cycle; WinUI 3 native shell is SPEC-ONLY.
No WinUI code was written, no second implementation exists.**

## What landed in the bridge (this cycle)

`app/src/main/kotlin/app/linkpoint/pc/XrSeam.kt` — the pure-Kotlin XR seam
mirroring design §9 (session 274, Dec 2, 2026):

- `XrCameraRig`: head pose (position + `[x, y, z, w]` quaternion, same
  convention as `Environment.directionFrom`) → per-eye `lookAt`
  triples; default IPD 0.064 m is the flat fallback only; flat mode
  re-presents the orbit camera's eye/target/up for both eyes.
- `fovToProjection` (per-eye `XrFovf` + near/far → asymmetric-frustum
  4×4, row-major, OpenGL clip) + `symmetricProjection` (vertical FOV +
  aspect; matches the flat world's 60° vertical). The rig never
  re-derives the flat projection.
- `XrSessionController`: `IDLE → PROBING → READY → SESSION_RUNNING →
  SESSION_STOPPED → IDLE`, `NO_RUNTIME` as the probe-failure terminal
  from `PROBING`, `ERROR` reachable from any state; only the legal
  edges exist, anything else throws `IllegalStateException`. The
  controller owns no native handle.
- `XrRuntimeProbe` + `NoRuntimeXrProbe`: the shipped probe returns
  `Absent("No XR runtime found on this device", null)` — honest on a
  machine with no runtime and no OpenXR SDK linked.
- Selftest: 64 new checks (per-eye triples incl. yaw/pitch/roll
  goldens, projection goldens incl. off-centre terms, NDC −1/+1 spot
  check, the full legal/illegal edge table, probe shapes).

Provenance note: the trunk seam was still in flight / uncommitted
when this leg landed, so this file mirrors the DESIGN spec; cycle 72
re-verifies it field-for-field against the landed trunk seam.

## WinUI 3 native shell — what this becomes on a real PC (spec only)

The bridge is the interim form. When the WinUI 3 shell grows its XR
path (bridge step 2 + device-gated spike), the shape is:

1. **Runtime probe (native, C++).** The shell links the Khronos
   OpenXR loader 1.1.65 (the same pinned loader as §9) and calls the
   native `nativeProbeRuntime` sequence (`xrCreateInstance` →
   `xrGetSystem` head-mounted-display → `xrGetSystemProperties` →
   `xrDestroyInstance`). On a PC with no runtime this returns a
   non-zero `XrResult` and the shell shows "No XR runtime found" with
   a Back action — never a crash, never a fake session. The bridge's
   `NoRuntimeXrProbe` is the placeholder that behaviour replaces; the
   probe result feeds `XrSessionController` (`probeSucceeded` /
   `probeFailed`), it does not bypass it.
2. **Session + swapchain (native, C++).** `xrCreateSession` with the
   Vulkan graphics binding (`XrGraphicsBindingVulkanKHR` — Filament
   on Vulkan on Windows, same as Android), reference space `LOCAL`,
   swapchain images handed to Filament as external render targets.
   The `XrSessionController` state machine is the shell's lifecycle
   owner: the native session attaches behind it, exactly as the
   bridge KDoc states. No session exists while the controller is in
   `IDLE` / `PROBING` / `READY` / `NO_RUNTIME` / `ERROR`.
3. **Per-eye present (C++/WinRT + Filament).** Per frame, `xrLocateViews`
   supplies the per-eye poses verbatim (the runtime already applies
   the wearer's IPD — the bridge's IPD split is never used on the live
   path). Each eye's pose + the runtime's per-eye `XrFovf` feed the
   seam's math (`eyeViews` shape, `fovToProjection`) to build the two
   Filament `Camera.lookAt` triples and projection matrices; Filament
   renders stereo via View-level `StereoscopicOptions` into the
   swapchain images. The 2D cockpit (Pass-2 HUD) maps to XR panels
   per §9; the flat session window keeps running unchanged underneath
   — XR is a second presentation of the one world.
4. **Controllers + in-headset UI.** Controller profiles and in-headset
   UI are bridge step 2 work, device-gated; nothing here claims them.

## Open items (not this cycle)

- **O-XR-1:** `ERROR` has no outgoing edge in §9 — a controller in
  `ERROR` is terminal and the caller builds a fresh one. If the trunk
  seam lands a recovery edge, cycle 72 adopts it.
- **O-XR-2:** No Windows OpenXR SDK is staged anywhere on this VM and
  no loader is linked by the bridge. Staging the loader (or deciding
  the WinUI shell links it from vcpkg / the Khronos release) is a
  bridge-step-2 decision, on a machine with a headset.
- **O-XR-3:** The WinUI 3 shell has no XR UI surface yet (no runtime
  status row, no "enter VR" control, no in-headset panel host). Those
  are shell work once a device exists to test against; inventing them
  now would be unverifiable chrome.
- **O-XR-4:** The trunk seam's landing may rename or reshape the
  seam (it was uncommitted at mirror time). Cycle 72's drift check is
  the gate: if the trunk diverges, this bridge file is corrected to
  match, not defended.
- **O-XR-5:** `symmetricProjection` reuses `fovToProjection` through
  `atan(tan(·))`; exact to double rounding (selftest pins it against
  the direct frustum golden). No action unless the trunk lands a
  direct construction.

## Verification (this cycle)

- Isolated scratch build + `--selftest` (see
  `hidden_files/mirror71-verify-build.log`): full-tree kotlinc
  compile clean; selftest ALL CHECKS PASSED (1542 → 1607, +65).
- No MSVC/WinUI compile here — UNVERIFIED-ON-WINDOWS until Joe runs
  it. No live-socket tests. No device, no runtime, no headset: the XR
  half is math + state machine + honest probe only, exactly as §9
  scopes step 1.
