# Mirror cycle 72 — Windows follow-up: XR seam re-verification vs landed trunk 94a86e5

**Status: bridge delta-mirrored this cycle; WinUI 3 native shell is SPEC-ONLY.
No WinUI code was written, no second implementation exists.**

## What this cycle did

Re-verified the cycle-71 bridge seam (`app/src/main/kotlin/app/linkpoint/pc/XrSeam.kt`)
field-for-field against the LANDED trunk seam — Android local commit
`94a86e5` (Dec 2, 2026, 11:51 CST; remote Android main still `aee881cb`
at cycle start, so the trunk push is Android session 274's, not this
leg's). The trunk files read were the committed `core/.../xr/` sources
plus `XrCameraRigTest.kt` (9 tests) and `XrSessionTest.kt` (7 tests).

### Verified identical (no change)

- Rig math: `rotateVector`/`eyeView`/`fovToProjection`/`symmetricProjection`
  element-for-element — the frustum matrix entries, the asymmetric
  golden (`m[2] = −0.2266815969056775`), the symmetric 60° helper
  (`m[5] = 1/tan30°`), near→NDC −1 / far→+1, and the state-machine
  edge table all agree with the trunk and with design §9.
- Probe shapes: `Present` / `Absent(reason, xrResult?)` / `LoaderMissing`,
  and the shipped stub returns exactly
  `Absent("No XR runtime found on this device", null)`.
- `symmetricProjection` takes **degrees** on the bridge vs **radians**
  in the trunk — a deliberate API-shape difference (the bridge matches
  the flat world's `WorldRenderer.setProjection(60.0, …)` degrees
  convention); the math is identical, pinned against the direct
  frustum golden (O-XR-5, unchanged).
- `eyeView` is per-eye in the trunk, `eyeViews` returns the pair on the
  bridge — API shape only; the triples are identical.

### Drift found and fixed (delta mirror)

1. **Quaternion normalisation (real semantic drift).** The trunk's
   `rotateVector` normalises `q` first (zero-norm → identity); the
   bridge's `rotate` did not. A scaled yaw `(0,0,2s,2s)` rotated `+X`
   to `(−3, 4, 0)` on the bridge — not a rotation at all — while the
   trunk gives `(0, 1, 0)`. Fixed: `rotate` now normalises exactly
   like the trunk (norm `< 1e-9` → identity), with finite-input
   guards. Selftest pins the trunk's
   `nonUnitQuaternionRotatesLikeUnit` vectors.
2. **`project()` was missing.** The trunk ships `project(m, x, y, z)`
   (row-major, divide by w); the bridge computed NDC z inline in the
   selftest only. Added, byte-for-byte the trunk's semantics, with
   selftest checks for near→−1, far→+1, the nonlinear centre depth
   (`0.8018018018018018` at z=−1), and the asymmetric near edges.
3. **Finite-input guards.** The trunk `require`s finite quaternions,
   poses, and FOV angles everywhere; the bridge checked ordering /
   positivity only (a NaN angle or an infinite FOV passed the
   ordering checks). Added to `rotate`, `eyeViews`, `flatEyeViews`,
   and `fovToProjection`.
4. **`reset()` from `ERROR` (O-XR-1 CLOSED).** §9's text gives `ERROR`
   no outgoing edge, but the LANDED trunk has one: `reset()` is legal
   from `NO_RUNTIME`, `SESSION_STOPPED` **and `ERROR`**, clearing the
   latch (trunk `XrSession.kt` `reset()` +
   `XrSessionTest.throwingProbeLatchesErrorInsteadOfPropagating`, which
   resets from `ERROR` and asserts `IDLE` with `lastError` cleared;
   the cycle-71 parity table lists the same edge). The bridge adopts
   it: `reset()` now allows `ERROR`, the edge table and the cycle-71
   selftest check are updated (they asserted reset-from-ERROR throws).
   **Flag for the coordinator:** the cycle-72 brief stated "the trunk
   added no recovery edge" — the committed trunk code, its test, and
   the cycle-71 parity table all show the edge exists. The brief's
   sentence is contradicted by the primary source; O-XR-1 is closed
   by adoption, not left open.
5. **90° pitch + 90° roll per-eye triples added.** The trunk suite has
   NO 90° pitch test (confirmed by reading `XrCameraRigTest.kt`).
   The cycle-71 parity-spec goldens are now selftest checks: pitch
   `q=(0,s,0,s)`, head (10,20,1.7) — LEFT eye (10, 19.968, 1.7),
   target (10, 19.968, 0.7), up (1, 0, 0); RIGHT eye (10, 20.032,
   1.7), target (10, 20.032, 0.7), up (1, 0, 0). Roll `q=(s,0,0,s)` —
   LEFT eye (10, 20, 1.668), target (11, 20, 1.668), up (0, −1, 0);
   RIGHT eye (10, 20, 1.732), target (11, 20, 1.732), up (0, −1, 0).

### Drift item 1 — flatEyeViews shared instance: STAYS MATCHING

The trunk STILL returns `view to view` (`XrCameraRig.kt:139-140`).
The bridge does the same (`Pair(view, view)`) — confirmed, and now
pinned in the bridge KDoc and by a selftest check (`left === right`).
NOT fixed: the observation stays open as a trunk follow-up (two
distinct `EyeView` copies would remove the aliasing hazard; the
trunk has not done it, so the bridge does not silently diverge).

### Drift item 2 — ERROR-latch reading: PINNED, no behaviour change

Pinned in `XrSeam.kt` KDoc (trunk `XrSession.kt:59-60`): a throwing
probe latches `ERROR` with `lastError` instead of propagating;
anything else throws `IllegalStateException`. A *failed transition*
is a legal transition attempted that fails internally; an illegal
call throws. Bridge shape note: the bridge controller is
probe-decoupled (manual `beginProbe` / `probeSucceeded` /
`probeFailed`, `fail()` as the manual latch the native probe path
calls when a native probe step throws; no `runtimeName` /
`lastError` fields). The observable edge table is the trunk's.

### Not drift (recorded, not changed)

- Trunk `PROBING` is transient inside `probeRuntime()`; the bridge
  exposes `PROBING` as an observable state via `beginProbe` — the
  bridge's manual-transition shape, equivalent edges.
- The bridge's `fail()` can latch `ERROR` from any state (matching
  §9's "ERROR reachable from any state on a failed transition"); the
  trunk latches it only from a throwing probe. Documented in the
  KDoc; no change — the bridge has no probe wired into the
  controller yet, and `fail()` is how the native path reports a
  failed probe step.

## Open items (not this cycle)

- **O-XR-1: CLOSED** (see §4 above — reset-from-ERROR adopted).
- **O-XR-2:** No Windows OpenXR SDK staged on this VM; no loader
  linked by the bridge. Bridge-step-2 decision, on a machine with a
  headset.
- **O-XR-3:** The WinUI 3 shell has no XR UI surface yet (no runtime
  status row, no "enter VR" control, no in-headset panel host).
  Shell work once a device exists; inventing it now would be
  unverifiable chrome.
- **O-XR-4:** The trunk seam is still unpushed (local `94a86e5`,
  remote Android main `aee881cb` at cycle start). If session 274's
  push changes the seam, the next cycle re-verifies against the
  remote.
- **O-XR-5:** `symmetricProjection` reuses `fovToProjection` through
  `atan(tan(·))`; exact to double rounding (selftest pins it against
  the direct frustum golden). No action unless the trunk lands a
  direct construction.
- **O-XR-6 (new):** `flatEyeViews` shared-instance aliasing stays
  open as a trunk follow-up (see Drift item 1). If the trunk fixes
  it with two distinct copies, the bridge adopts the fix.
- **O-XR-7 (new):** The bridge controller carries no `runtimeName` /
  `lastError` latch (probe-decoupled shape). If the trunk's probe
  wiring is ever mirrored into the bridge controller, add the fields
  then; the edge table already matches.

## Verification (this cycle)

- Isolated scratch build + `--selftest` (see
  `hidden_files/mirror72-verify-build.log`): full-tree kotlinc
  compile clean; selftest ALL CHECKS PASSED (1607 → 1616, +9:
  pitch triple, roll triple, non-unit quaternion, flat shared
  instance, project near/far/centre, project asymmetric edges,
  reset-from-ERROR recovery, non-finite rejection, project
  rejection).
- No MSVC/WinUI compile here — UNVERIFIED-ON-WINDOWS until Joe runs
  it. No live-socket tests. No device, no runtime, no headset: the XR
  half is math + state machine + honest probe only, exactly as §9
  scopes step 1.
