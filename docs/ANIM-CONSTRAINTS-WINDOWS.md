# `.anim` joint constraints (POINT/PLANE solver) — Windows bridge parity spec (mirror cycle 175)

Target: Linkpoint-Android remote `e62cc9fb` ("feat(core): .anim joint
constraints — POINT/PLANE solver, player collection, rig FK apply
(Phase 1)", parent `d8dc1da7`, +729/−26, 5 files). Design: §6/§14,
animation.

## What the trunk changed

`AnimConstraint` was parsed by `AnimDecoder` and carried on
`KeyframeAnim` but had no consumer (Phase 1 depth re-audit, run 24).
The commit adds `AnimConstraints.kt` (+332): a stateless per-frame
solver — chain shear toward the goal, viewer verlet relaxation
(`JOINT_LENGTH_K = 0.7`, max 20 iterations), shortest-arc fixups
root-down, end joint keeps pre-solve world orientation, `chainLength ==
0` positional move in parent space, ease-window weight incl. the
`easeOutStop == 0` viewer quirk; GROUND / unknown-type / chain > 3 /
unreachable skipped. `AnimationPlayer.evaluate` collects live
animations' constraints into `BlendedPose.constraints`;
`AvatarRig.computePose` solves after the first FK pass and re-runs FK
with solved rotations/positions; `AvatarRenderer` treats
constraints-only poses as non-null. New `AnimConstraintsTest` (12
tests). Trunk verification claimed: test compile OK, scoped 18-class
loop 231 tests OK, world compile OK, 6 material tests 38 OK, 5
app-water tests 26 OK (295 green, zero failures).

## What the bridge carries

`app/src/main/kotlin/app/linkpoint/pc/AnimConstraints.kt` — port of the
trunk solver over the core's own types: the constraint record is
base-seed's `app.linkpoint.core.scene.AnimConstraint` (decoded by
`KeyframeMotion.decode`; same 86-byte record as the trunk's
`KeyframeAnim.AnimConstraint`, field `type` not `constraintType`),
`Vec3`/`Quat` from base-seed Math.kt, `nlerpQuat` from this package's
AnimSlerp.kt (cycle 133), POINT/PLANE values from
`KeyframeMotion.CONSTRAINT_TYPE_*` (0 / 1). The trunk's
`AvatarRig.JointDef` does not exist in base-seed or the bridge, so the
solver takes the minimal `RigJoint` (name, parent, rest offset) — the
only three fields it reads. Three mechanical adaptations only
(`type`, `inversed()` for the trunk's `inverse()`, `nlerpQuat`); the
solver body is otherwise verbatim. SelfTest
`runMirrorCycle175AnimConstraintsChecks()` translates 9 of the trunk's
12 tests (c175-1..c175-9 + count check) with the trunk test's synthetic
FK.

## What the bridge does NOT have

No rig and no player: base-seed has no `AvatarRig`/`computePose` and
no `BlendedPose` (its `AnimationPlayer` returns per-joint `JointPose`
values and carries no constraint list), and the bridge has neither
either. So the trunk's player-collection step
(`BlendedPose.constraints`), rig step (`computePose` solve + FK
re-run), renderer step (constraints-only poses non-null), decoder
round-trip test, and end-to-end rig test (hand-to-chest) have no bridge
counterpart and are NOT claimed here — they are the follow-on wiring.
The solver is real, selftested code the future rig calls with its own
FK; it is not a playing animation. Do not read this file as claiming
the bridge plays constrained `.anim` files.

## Open items

O-ANIM-CONSTRAINTS-1 — player collection: base `AnimationPlayer` needs
a `BlendedPose`-style constraint list (or the bridge player collects
`AnimConstraint` records from `KeyframeAnimation.constraints` with
sample times itself) before any live animation can feed the solver.
Belongs to the base loop (base-seed flag stands; U-67 in flight) or the
bridge player, once one exists.

O-ANIM-CONSTRAINTS-2 — rig: no `AvatarRig`/`computePose` surface in
base-seed or the bridge, so there is nothing to call `apply` after an
FK pass yet. Same shape as cycle 151's procedural-pose factoring item.
The solver's `RigJoint` + `forwardKinematics` callback are the seam
the future rig fills; the trunk's `AvatarRig.kt` hunks (local offsets,
`runFk`, solve-after-FK, re-run) are the reference for that wiring.

O-ANIM-CONSTRAINTS-3 — the trunk's stateless-cut deviations (no
per-frame `mWeight` smoothing, no `mPositions` shear smoothing, fixed
20-iteration cap, zeroed first-frame velocities, any rig joint as a
chain joint, chainLength-0 moves the source joint) are inherited
verbatim; a stateful cut is a later trunk decision, not a bridge one.

UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
