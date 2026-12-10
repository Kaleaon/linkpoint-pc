# Mirror cycle 415 — CameraRig coupling: WinUI 3 follow-up

Translation spec + bridge contract. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 415, local commit on top of
6cdb62c, unlanded stack — push waits on the Shout-fix re-chain onto
remote 9637acf8, Windows loop owns it; signer gate fail-closed).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Trunk pin: Kaleaon/Linkpoint-Android
96331384cc0617617a6f7446fd00bb86f71b55bb (parent fe51689d),
CameraRig coupling chunk only: core/scene/CameraRig.kt +313/-25,
new core CameraRigCouplingTest +233. Both diffs read verbatim via
gh.py (GH_LIMIT=1000000, uppercase GET) this cycle — unlike cycle
414, no spec gap on this chunk.

## What the trunk changed

- CameraMode relabelled: ORBIT "Orbit"->"Follow" (locked behind
  avatar head), FOCUS "Focus"->"Free Orbit", FREE_PAN
  "Free Pan"->"Camera Pan"; MOUSELOOK unchanged. New
  `couplesAvatarHeading`: ORBIT/MOUSELOOK true, FOCUS/FREE_PAN false.
- `lockedYawOffset` (0 = directly behind head); coupled heading =
  wrapAngle(cameraYaw - lockedYawOffset); camera-only modes leave
  avatar yaw untouched.
- Snap presets BEHIND/SHOULDER/FRONT/LEFT/RIGHT/OVERHEAD with exact
  yaw/pitch/distance/decouples values; user custom snap angle with
  `yaw|pitch|dist|0/1` serialization, parse rejecting
  blank/malformed/non-finite/bad-flag, clamping pitch -0.45..1.42
  and distance 1.2..64.
- `resolveMovementStep`: coupled turn flag +/-1 while heading
  changes past 0.03 rad (0.02 with movement input), explicit turn
  wins, one turn=0 settle dispatch when a camera-turn pulse ends,
  camera-only modes never dispatch without locomotion input.
- Drag: FREE_PAN pans (scale distance*0.0022 clamped 0.006..0.09),
  other modes orbit (-dx*0.006 yaw, dy*0.004 pitch); cycle order
  ORBIT->FOCUS->FREE_PAN->MOUSELOOK; defaults pitch 0.32,
  distance 7.5; wrapAngle into (-PI, PI], non-finite -> 0.

## Bridge contract landed this cycle

New `PcCameraRigCoupling.kt`: PcCameraMode (+couplesAvatarHeading),
PcCameraSnapPreset, PcCameraSnapAngle serialize/parse,
resolvePcCameraSnapPreset/Custom/Reset, capturePcCameraSnapAngle,
pcCameraNextMode, pcCameraClampPitch, resolvePcCameraMouseDrag,
pcCameraAvatarHeading, resolvePcCameraMovementStep. Vectors in
SelfTest `runMirrorCycle415CameraCouplingChecks()` (7 checks,
trunk CameraRigCouplingTest vectors in pure-resolver form).

## WinUI 3 build order (Windows parameters)

1. Shell rig state per view (multi-window): mode/yaw/pitch/
   distance/lockedYawOffset/focus/freeOffset; mouse drag in the
   active viewport feeds resolvePcCameraMouseDrag with the trunk
   scales (no Windows rescaling pinned — none invented).
2. Keyboard turn/move keys feed explicitTurn/hasMovementInput;
   dispatch only when resolvePcCameraMovementStep says so,
   including the turn=0 settle frame. Camera-only modes must
   never turn the avatar from mouse orbit/pan.
3. Snap preset + custom-angle UI binds the resolvers above;
   custom angle persists via the trunk serialization format.

## Gaps (recorded — never faked)

- Contract only: no live shell rig wiring this cycle; the bridge
  movement dispatch is untouched (forward/back behaviour neither
  read nor changed here).
- SelfTest authored, not executed: build.sh needs ~4.5 GB
  (kotlinc -Xmx4g), memory available ~2.1 GB at leg time; disk
  54 GB, below the 55 GB floor, no downloads.
- No base change; base-seed untouched.
