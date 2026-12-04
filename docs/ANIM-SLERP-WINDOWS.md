# `.anim` rotation interpolation (slerp) — Windows bridge parity spec (mirror cycle 133)

Target: Linkpoint-Android remote `8b9d7f38` ("fix(core): slerp .anim rotation
interpolation instead of nlerp", parent `9ef900e7`, committed 13:54:23Z
= 07:54:23 CST Dec 4, 2026). Design: §6/§14, animation.

## What the trunk changed

`KeyframeAnim.sampleRotation` and `AnimationPlayer`'s blend accumulation
used normalized lerp, which is not constant-angular-velocity like the
official viewer's slerp (`LLKeyframeMotion`). The fix adds
`KeyframeAnim.slerpQuat` (shortest arc, nlerp fallback when dot >
1 − 1e-6) and uses it at all three call sites; `nlerpQuat` stays as the
near-identical fallback only. New `AnimationSlerpTest` (7 tests).
Trunk verification claimed: verify-plan.sh scoped ALL RUNS OK (183 core
incl. 7 new + 36 material + 26 app-water = 245).

## What the bridge carries

`app/src/main/kotlin/app/linkpoint/pc/AnimSlerp.kt` — verbatim port of
`slerpQuat` + `nlerpQuat` (same argument order `a, b, t`, same threshold
`ANIM_SLERP_NEAR_IDENTICAL_DOT = 1f - 1e-6f`) over the core's `Quat`,
plus the two call-site operations as pure seam functions:
`sampleRotationSlerp` (the between-keys core of `sampleRotation`) and
`accumulateBlendRotation` (one blend-accumulation step). SelfTest
`runMirrorCycle133AnimSlerpChecks()` translates the 7 trunk tests
(c133-1..c133-9 + count check).

## What the bridge does NOT have

No `.anim` player: no `AnimationPlayer` call sites, no `KeyframeAnim`
decoding, no `sampleRotation` caller. The seam functions are real,
selftested code the future player calls — not a player. Do not read
this file as claiming the bridge plays `.anim` files.

## Open item

O-ANIM-SLERP-1 — the shared core's `KeyframeMotion.sampleRotation` and
`AnimationPlayer` still use `KeyframeMotion.nlerp` (normalized lerp in
the same hemisphere, slerp only when > 90° apart; fallback threshold
0.9995f, not the trunk's 1 − 1e-6). For a 90° turn at t = 0.25 the core
gives z = 0.18735 where the trunk gives z = 0.19509. Which one the
official viewer actually does at these call sites is unresolved (the
trunk's commit message asserts slerp; the core's KDoc asserts nlerp).
The bridge follows the trunk; reconciliation belongs to the base loop.
When the core adopts slerp at those call sites, the bridge's player
should call the core and this file's seam functions become the
bridge-side fallback only. UNVERIFIED-ON-WINDOWS until Joe runs it.
