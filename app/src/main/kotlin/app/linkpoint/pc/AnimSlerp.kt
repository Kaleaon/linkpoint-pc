package app.linkpoint.pc

import app.linkpoint.core.scene.Quat
import kotlin.math.acos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * `.anim` rotation interpolation (design §6/§14, animation — mirror cycle 133).
 *
 * This is the Windows shell-side mirror of the Android trunk's slerp fix
 * (Linkpoint-Android remote main 8b9d7f38, "fix(core): slerp .anim rotation
 * interpolation instead of nlerp", 3 files: AnimDecoder.kt +40/−1,
 * AnimationPlayer.kt +2/−2, AnimationSlerpTest.kt +153 new): the trunk's
 * `KeyframeAnim.sampleRotation` and `AnimationPlayer` blend accumulation
 * used normalized lerp, which is not constant-angular-velocity like the
 * official viewer's slerp (`LLKeyframeMotion`). The fix adds
 * `KeyframeAnim.slerpQuat` and uses it at all three call sites;
 * `nlerpQuat` stays as the near-identical fallback only. This file ports
 * both functions verbatim (same argument order `a, b, t`, same threshold,
 * same fallback) plus the two call-site operations as pure seam functions
 * ([sampleRotationSlerp] and [accumulateBlendRotation]).
 *
 * Semantics (pinned — do NOT invent a different threshold): shortest arc
 * (negate [b] when the dot is negative, since q and −q are the same
 * rotation); falls back to [nlerpQuat] when the dot exceeds
 * [ANIM_SLERP_NEAR_IDENTICAL_DOT] (1 − 1e-6), where sin(theta) ~ 0 would
 * divide by ~0. Formula: theta = acos(dot clamped [−1, 1]);
 * w0 = sin((1−t)·theta)/sin(theta); w1 = sin(t·theta)/sin(theta);
 * result = a·w0 + b·w1.
 *
 * Discriminator (the trunk's AnimationSlerpTest, 7 tests): at t = 0.25 of
 * a 90° turn about Z, slerp gives 22.5° (z = sin 11.25° = 0.19509,
 * w = 0.98079) while nlerp gives ~21.6° (z = 0.18735); midpoint t = 0.5
 * gives 45° (z = 0.38268, w = 0.92388); endpoints return inputs exactly;
 * antipodal input takes the shortest arc; unit length is preserved
 * (1.0 ± 1e-4). The difference is small per key but accumulates across
 * a multi-key track — that is the whole fix.
 *
 * NO PLAYER YET: the bridge has no `.anim` playback path — no
 * `AnimationPlayer` call sites, no `KeyframeAnim` decoding, no
 * `sampleRotation` caller (the only `AnimationPlayer` mention in the
 * bridge is a KDoc line in PoserPanel.kt). [sampleRotationSlerp] and
 * [accumulateBlendRotation] are the pure seam functions the future
 * player (bridge or WinUI 3) calls; they are real, selftested code, not
 * a player. Do NOT read this file as claiming the bridge plays `.anim`
 * files — it does not, yet.
 *
 * BASE DIVERGENCE (read-only finding, NOT fixed here — base-seed is
 * blocked: U-67 in flight + the Windows-loop Session 2 flag): the
 * shared core's `KeyframeMotion.sampleRotation` and `AnimationPlayer`
 * blend accumulation still use `KeyframeMotion.nlerp` — the viewer's
 * `nlerp`, which is normalized lerp in the same hemisphere and slerp
 * only when the quaternions are more than 90° apart — and the core's
 * `slerp` falls back at dot > 0.9995f, not the trunk's 1 − 1e-6. The
 * trunk and the core therefore disagree at these call sites today: for
 * a 90° turn at t = 0.25 the core's `nlerp` gives z = 0.18735 where the
 * trunk's `slerpQuat` gives z = 0.19509. Which one the official viewer
 * actually does at these call sites is an open question — the trunk's
 * commit message asserts `LLKeyframeMotion` uses slerp, the core's
 * `KeyframeMotion` KDoc asserts the viewer uses `nlerp` — and this
 * mirror does not adjudicate it: the bridge follows the trunk, the
 * reconciliation belongs to the base loop (O-ANIM-SLERP-1). When the
 * core adopts slerp at those call sites, the bridge's player should
 * call the core, and this file's seam functions become the bridge-side
 * fallback only. Until then, do NOT "fix" this file to match the
 * core's `nlerp` — that would reintroduce the trunk bug.
 *
 * WINUI 3 POSITION: the native shell has no `.anim` player yet either —
 * this file is the parity reference for it. No second UI is built here.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** The near-identical fallback threshold, pinned from the trunk (8b9d7f38): `1f - 1e-6f`. */
const val ANIM_SLERP_NEAR_IDENTICAL_DOT = 1f - 1e-6f

/**
 * Spherical linear interpolation between unit quaternions [a] and [b] —
 * the interpolation the official viewer (`LLKeyframeMotion`) uses for
 * `.anim` rotation keys, giving constant angular velocity between keys.
 * Verbatim port of the trunk's `KeyframeAnim.slerpQuat` (8b9d7f38).
 */
fun slerpQuat(a: Quat, b: Quat, t: Float): Quat {
    var bx = b.x; var by = b.y; var bz = b.z; var bw = b.w
    var dot = a.x * bx + a.y * by + a.z * bz + a.w * bw
    if (dot < 0f) {
        bx = -bx; by = -by; bz = -bz; bw = -bw
        dot = -dot
    }
    if (dot > ANIM_SLERP_NEAR_IDENTICAL_DOT) {
        return nlerpQuat(a, Quat(bx, by, bz, bw), t)
    }
    val theta = acos(dot.coerceIn(-1f, 1f))
    val sinTheta = sin(theta)
    val w0 = sin((1f - t) * theta) / sinTheta
    val w1 = sin(t * theta) / sinTheta
    return Quat(
        a.x * w0 + bx * w1,
        a.y * w0 + by * w1,
        a.z * w0 + bz * w1,
        a.w * w0 + bw * w1,
    )
}

/**
 * Normalized lerp between unit quaternions — kept as the near-identical
 * fallback for [slerpQuat], not as a general interpolator. Verbatim port
 * of the trunk's `KeyframeAnim.nlerpQuat` (8b9d7f38).
 */
fun nlerpQuat(a: Quat, b: Quat, t: Float): Quat {
    var bx = b.x; var by = b.y; var bz = b.z; var bw = b.w
    val dot = a.x * bx + a.y * by + a.z * bz + a.w * bw
    if (dot < 0f) {
        bx = -bx; by = -by; bz = -bz; bw = -bw
    }
    val omt = 1f - t
    val x = a.x * omt + bx * t
    val y = a.y * omt + by * t
    val z = a.z * omt + bz * t
    val w = a.w * omt + bw * t
    val len = sqrt(x * x + y * y + z * z + w * w)
    return if (len > 1e-6f) Quat(x / len, y / len, z / len, w / len) else Quat.IDENTITY
}

/**
 * The between-keys core of the trunk's `KeyframeAnim.sampleRotation`
 * (8b9d7f38): interpolate between the bracketing rotation keys [prev] at
 * [prevTime] and [next] at [nextTime] for timeline time [time]. A
 * zero-length span returns [next]; otherwise alpha is clamped to [0, 1]
 * and the rotation is [slerpQuat]. The key lookup (binary search, end-key
 * clamping before the first / past the last key) is the future player's
 * job — this is the interpolation step only.
 */
fun sampleRotationSlerp(prev: Quat, next: Quat, prevTime: Float, nextTime: Float, time: Float): Quat {
    val span = nextTime - prevTime
    if (span <= 1e-6f) return next
    val alpha = ((time - prevTime) / span).coerceIn(0f, 1f)
    return slerpQuat(prev, next, alpha)
}

/**
 * One blend-accumulation step of the trunk's `AnimationPlayer` (8b9d7f38):
 * fold rotation [rot] with weight [take] into the running accumulation
 * [acc], where [totalApplied] is the weight already accumulated. The
 * first contribution (totalApplied ≤ 1e-4) blends from identity; later
 * ones blend from the running accumulation at ratio
 * take / (totalApplied + take). Both steps use [slerpQuat] — the trunk
 * fix changed exactly these two call sites from `nlerpQuat`.
 */
fun accumulateBlendRotation(acc: Quat, rot: Quat, take: Float, totalApplied: Float): Quat {
    if (totalApplied <= 1e-4f) {
        return slerpQuat(Quat.IDENTITY, rot, take)
    }
    val ratio = take / (totalApplied + take)
    return slerpQuat(acc, rot, ratio)
}
