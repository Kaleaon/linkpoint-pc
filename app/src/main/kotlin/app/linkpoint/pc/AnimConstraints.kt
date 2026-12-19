package app.linkpoint.pc

import app.linkpoint.core.scene.AnimConstraint
import app.linkpoint.core.scene.KeyframeMotion
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlin.math.sqrt

/**
 * `.anim` joint-constraint application (design §6/§14, animation — mirror cycle 175).
 *
 * This is the Windows shell-side mirror of the Android trunk's constraint
 * solver (Linkpoint-Android remote main e62cc9fb, "feat(core): .anim joint
 * constraints — POINT/PLANE solver, player collection, rig FK apply
 * (Phase 1)", 5 files: new core/scene/AnimConstraints.kt +332, new
 * AnimConstraintsTest.kt +324 with 12 tests, AvatarRig.kt +61/−25,
 * AnimationPlayer.kt +9, AvatarRenderer.kt +3/−1). The trunk's solver is a
 * pure function of one frame: chain shear toward the goal, viewer verlet
 * relaxation (JOINT_LENGTH_K 0.7, max 20 iterations), shortest-arc fixups
 * root-down, end joint keeps pre-solve world orientation, chainLength == 0
 * positional move in parent space, ease-window weight incl. the
 * easeOutStop == 0 viewer quirk; GROUND / unknown-type / chain > 3 /
 * unreachable skipped; stateless first cut, deviations documented in the
 * trunk file's KDoc and repeated below.
 *
 * Semantics follow Second Life's `LLKeyframeMotion::applyConstraint` /
 * `applyConstraints` (`indra/llcharacter/llkeyframemotion.cpp`; constraint-
 * type values and the chain-length notes from the SL Wiki "Internal
 * Animation Format"):
 *
 * - Constraint types: 0 = POINT (source volume is pulled straight at the
 *   target point), 1 = PLANE (the target is projected onto the plane
 *   through the keyframed source position whose normal points from the
 *   target joint to the target point). Unknown types are skipped.
 * - `targetVolume == "GROUND"` constrains to the ground; there is no
 *   ground in avatar-root space, so GROUND constraints are skipped
 *   (recorded, not faked).
 * - `chainLength` is NOT inclusive of the source bone itself: for source
 *   `R_HAND` with chain length 2 the chain joints are `R_LOWER_ARM`
 *   (elbow) and `R_UPPER_ARM` (shoulder). The chain is the source joint's
 *   ancestors: index 0 is the source joint's parent, index `chainLength`
 *   is the root. Per the wiki, chain length 4 crashes the viewer and > 4
 *   prevents the animation from playing, so only 0..3 are applied here.
 * - Weight is the constraint's own ease-window factor:
 *   `min(clampRescale(time, easeInStart, easeInStop, 0, 1),
 *   clampRescale(time, easeOutStart, easeOutStop, 1, 0))`, 0 before
 *   `easeInStart`, 0 after `easeOutStop` — including the viewer's quirk
 *   that `easeOutStop == 0` deactivates the constraint for any `time > 0`
 *   while the weight formula itself treats 0 as "no ease-out". Mirrored
 *   exactly.
 * - A chain constraint shears the chain toward the goal (each intermediate
 *   joint moves toward its keyframed position plus its fraction of the
 *   source-to-target vector), relaxes the segment lengths with the viewer's
 *   verlet step (`JOINT_LENGTH_K = 0.7`, 20 iterations max, early exit when
 *   every acceleration is below `0.0005^2`), then rotates each chain joint
 *   root-down with a shortest-arc fixup so its child points at the relaxed
 *   position. The end joint keeps its pre-solve world orientation.
 * - A `chainLength == 0` constraint is positional only: the source joint's
 *   local position offset moves by `source_to_target * weight` (in the
 *   source joint's parent space).
 *
 * Known deviations from the viewer (stateless first cut — the solver is a
 * pure function of one frame, with no per-constraint state carried between
 * frames), as documented in the trunk:
 * - The viewer smooths the reachability weight over frames (`mWeight` lerps
 *   0.3/frame toward 1 when the target is reachable, 0.1/frame toward 0 when
 *   it is not) and keeps the previous frame's intermediate positions in
 *   pelvis space (`mPositions`, `mFixupDistanceRMS`) to smooth the shear.
 *   Here the reachability weight is applied immediately (1 / 0) and each
 *   frame's intermediate positions start from the keyframed pose. Constraints
 *   are therefore slightly stiffer frame-to-frame than the viewer's.
 * - The viewer scales the relaxation iteration count by the character's pixel
 *   area (1..20); here it is always at most 20 with the same early exit.
 * - The viewer's `velocities` array is uninitialised stack memory on the
 *   first frame; here it starts at zero (the sane value).
 * - The viewer requires every chain joint to have a joint-motion track in the
 *   animation (deserialize fails otherwise). Here any rig joint may be a chain
 *   joint: the procedural locomotion pose supplies rotations the animation
 *   does not track, and the blended pose is what the constraint operates on.
 * - A `chainLength == 0` constraint moves the source joint itself here. The
 *   viewer moves the END joint (`mJointStateIndices[0]`, the source joint's
 *   parent) and only when its joint state has POS usage (pelvis only in
 *   practice). The two agree on the source point's world delta; the trunk
 *   rig has no parent above `mPelvis` (it is the root) and no POS-usage
 *   flags, so moving the source joint is the adaptation that preserves the
 *   delta. The chainLength-0 tests pin it.
 * - `targetDir` / `mUseTargetOffset` are parsed but unused by the viewer's
 *   `applyConstraint` in this source version, so they are unused here too.
 *
 * BRIDGE ADAPTATIONS (three, all mechanical — the solver body is otherwise
 * verbatim from the trunk):
 * - The constraint record is the shared core's own
 *   `app.linkpoint.core.scene.AnimConstraint` (decoded by
 *   `KeyframeMotion.decode` in base-seed; the trunk's `KeyframeAnim`
 *   record is the same 86-byte record under another name). Its type field
 *   is named `type`, not the trunk's `constraintType`.
 * - The trunk's `Quat.inverse()` is the core's `Quat.inversed()` here
 *   (base-seed Math.kt names it so; same conjugate-over-squared-length).
 * - The trunk's `KeyframeAnim.nlerpQuat` is this package's own `nlerpQuat`
 *   (AnimSlerp.kt, cycle 133) — the same function, same fallback.
 * - The trunk's `AvatarRig.JointDef` does not exist in base-seed or the
 *   bridge, so the solver takes the minimal [RigJoint] (name, parent,
 *   rest offset) — the only three fields the solver reads. The trunk's
 *   fourth field (`scale`) is never read by the solver.
 * - POINT/PLANE values come from `KeyframeMotion.CONSTRAINT_TYPE_POINT` /
 *   `CONSTRAINT_TYPE_PLANE` (0 / 1) instead of trunk-local constants, so
 *   the core stays the single source of truth for the wire values.
 *
 * NO RIG YET, NO PLAYER YET: the bridge has no `AvatarRig` / `computePose`
 * and no `AnimationPlayer` / `BlendedPose` — base-seed has neither surface
 * either (its `AnimationPlayer` returns per-joint `JointPose` values and
 * carries no constraint list; its `KeyframeMotion` decodes the records but
 * has no solver). [AnimConstraints.apply] is therefore the pure seam
 * function the future rig (bridge or WinUI 3) calls with its own FK: it
 * takes the posed skeleton + a `forwardKinematics` callback and returns
 * the solved rotations / extra positions, exactly as the trunk's
 * `AvatarRig.computePose` calls it after the first FK pass and re-runs FK
 * with the solved values. The trunk's player-collection step
 * (`BlendedPose.constraints`) and renderer step (constraints-only poses
 * are non-null) have no bridge counterpart yet and are NOT claimed here —
 * they are the follow-on wiring, recorded in docs/ANIM-CONSTRAINTS-
 * WINDOWS.md. Do NOT read this file as claiming the bridge plays
 * constrained `.anim` files — it does not, yet.
 *
 * WINUI 3 POSITION: the native shell has no `.anim` player or rig yet
 * either — this file is the parity reference for it. No second UI is built
 * here. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
object AnimConstraints {

    /** Constraint type 0: pull the source volume straight at the target point. */
    const val CONSTRAINT_TYPE_POINT = KeyframeMotion.CONSTRAINT_TYPE_POINT

    /** Constraint type 1: pull the source volume at the target point projected onto a plane. */
    const val CONSTRAINT_TYPE_PLANE = KeyframeMotion.CONSTRAINT_TYPE_PLANE

    /** Target volume name the viewer reserves for a ground constraint. */
    const val GROUND_TARGET_VOLUME = "GROUND"

    /** Chain lengths above this are not applied (wiki: 4 crashes the viewer, > 4 will not play). */
    const val MAX_APPLIED_CHAIN_LENGTH = 3

    private const val JOINT_LENGTH_K = 0.7f
    private const val MAX_ITERATIONS = 20
    private const val MIN_ITERATION_COUNT = 1
    private const val MIN_ACCELERATION_SQUARED = 0.0005f * 0.0005f
    private const val UNREACHABLE_SLOP = 0.95f

    /**
     * One rig joint, as the solver needs it: name, parent name (null for
     * the root), and rest offset in parent space. Mirrors the trunk's
     * `AvatarRig.JointDef` minus `scale`, which the solver never reads.
     */
    data class RigJoint(
        val name: String,
        val parent: String?,
        val pos: Vec3,
    )

    /** One live constraint with its animation-sample time, owning priority, sequence ID, and track ease weight. */
    data class ConstraintApplication(
        val constraint: AnimConstraint,
        val sampleTimeSec: Float,
        val priority: Int = 0,
        val sequenceId: Int = 0,
        val trackWeight: Float = 1f,
    )

    /**
     * Adjusted local rotations (full map: every input entry, chain joints
     * replaced) plus extra local position offsets (only joints a
     * `chainLength == 0` positional constraint moved).
     */
    data class SolvedConstraints(
        val rotations: Map<String, Quat>,
        val positions: Map<String, Vec3>,
    )

    /**
     * Leftover blend weight in `0..1` available on [jointIdx] for a constraint at `(priority, sequenceId)`,
     * after subtracting claims from strictly higher-priority keyframes or strictly higher `(priority, sequenceId)`
     * constraints that have already applied on this frame.
     */
    private fun availableJointWeight(
        jointIdx: Int,
        priority: Int,
        sequenceId: Int,
        kfPriorities: IntArray,
        kfWeights: FloatArray,
        cPriorities: IntArray,
        cSequenceIds: IntArray,
        cWeights: FloatArray,
    ): Float {
        val kfW = kfWeights[jointIdx]
        val kfPri = kfPriorities[jointIdx]
        val kfClaimed = if (kfW > 0f && kfPri > priority) kfW else 0f

        val cW = cWeights[jointIdx]
        val cPri = cPriorities[jointIdx]
        val cSeq = cSequenceIds[jointIdx]
        val cClaimed = if (cW > 0f && (cPri > priority || (cPri == priority && cSeq > sequenceId))) cW else 0f

        val claimed = if (kfClaimed > 0f && cClaimed > 0f && kfPri == cPri) {
            maxOf(kfClaimed, cClaimed)
        } else {
            (kfClaimed + cClaimed).coerceIn(0f, 1f)
        }
        return (1f - claimed).coerceIn(0f, 1f)
    }

    /** Record that a constraint at `(priority, sequenceId)` applied with [weight] on [jointIdx]. */
    private fun recordConstraintClaim(
        jointIdx: Int,
        priority: Int,
        sequenceId: Int,
        weight: Float,
        cPriorities: IntArray,
        cSequenceIds: IntArray,
        cWeights: FloatArray,
    ) {
        val clamped = weight.coerceIn(0f, 1f)
        if (clamped <= 0f) return
        val curW = cWeights[jointIdx]
        val curPri = cPriorities[jointIdx]
        val curSeq = cSequenceIds[jointIdx]
        if (curW <= 0f || priority > curPri) {
            cPriorities[jointIdx] = priority
            cSequenceIds[jointIdx] = sequenceId
            cWeights[jointIdx] = clamped
        } else if (priority == curPri && sequenceId == curSeq) {
            if (clamped > curW) {
                cWeights[jointIdx] = clamped
            }
        } else {
            cWeights[jointIdx] = (curW + clamped).coerceIn(0f, 1f)
        }
    }

    /**
     * The constraint's own ease-window weight at [timeSec], mirroring the
     * viewer's early returns and weight formula exactly (see the file KDoc).
     */
    fun constraintWeight(c: AnimConstraint, timeSec: Float): Float {
        if (timeSec < c.easeInStart) return 0f
        if (timeSec > c.easeOutStop) return 0f
        if (c.easeOutStop == 0f) return 1f
        val easeIn = clampRescale(timeSec, c.easeInStart, c.easeInStop, 0f, 1f)
        val easeOut = clampRescale(timeSec, c.easeOutStart, c.easeOutStop, 1f, 0f)
        return minOf(easeIn, easeOut).coerceIn(0f, 1f)
    }

    /** `clamp_rescale` with a guard for degenerate (zero-span) windows. */
    internal fun clampRescale(value: Float, inMin: Float, inMax: Float, outMin: Float, outMax: Float): Float {
        if (inMax - inMin <= 1e-9f) return if (value >= inMin) outMax else outMin
        val t = ((value - inMin) / (inMax - inMin)).coerceIn(0f, 1f)
        return outMin + t * (outMax - outMin)
    }

    /** Shortest-arc rotation taking [from] onto [to] (both need not be unit). */
    internal fun shortestArc(from: Vec3, to: Vec3): Quat {
        if (from.length() < 1e-9f || to.length() < 1e-9f) return Quat.IDENTITY
        val f = from.normalized()
        val t = to.normalized()
        val dot = f.dot(t).coerceIn(-1f, 1f)
        if (dot > 1f - 1e-6f) return Quat.IDENTITY
        if (dot < -1f + 1e-6f) {
            // 180 degrees: any axis perpendicular to `from` will do.
            val axis = if (kotlin.math.abs(f.x) < 0.9f) Vec3(1f, 0f, 0f).cross(f) else Vec3(0f, 1f, 0f).cross(f)
            val a = axis.normalized()
            return Quat(a.x, a.y, a.z, 0f)
        }
        val cross = f.cross(t)
        val q = Quat(cross.x, cross.y, cross.z, 1f + dot)
        return normalizeQuat(q)
    }

    private fun normalizeQuat(q: Quat): Quat {
        val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        return if (len > 1e-6f) Quat(q.x / len, q.y / len, q.z / len, q.w / len) else Quat.IDENTITY
    }

    /** World position of a volume: its joint's world position plus [offset] rotated by the joint's world rotation. */
    private fun volumePos(jointIdx: Int, worldPositions: Array<Vec3>, worldRotations: Array<Quat>, offset: Vec3): Vec3 =
        worldPositions[jointIdx] + worldRotations[jointIdx].rotate(offset)

    /**
     * Apply [applications] to the posed skeleton.
     *
     * [joints] is the rig (parent-before-child order); [localOffsets] the
     * per-joint local offsets in parent space (rest + shape morph + `.anim`
     * position tracks, scaled — the same values the FK pass used);
     * [localRotations] the local rotations the FK pass used;
     * [worldPositions]/[worldRotations] the FK result for those inputs.
     * [forwardKinematics] re-runs the FK for new rotations / extra position
     * offsets and returns the new world positions and rotations; it is called
     * after each joint fixup so the next fixup sees live values, exactly as
     * the viewer's live joints do.
     *
     * Constraints are applied in list order; unknown volumes, unknown types,
     * GROUND targets, out-of-range chain lengths, and zero-weight constraints
     * are skipped without touching the pose.
     */
    fun apply(
        joints: List<RigJoint>,
        localOffsets: Array<Vec3>,
        localRotations: Map<String, Quat>,
        worldPositions: Array<Vec3>,
        worldRotations: Array<Quat>,
        applications: List<ConstraintApplication>,
        jointPriorities: Map<String, Int> = emptyMap(),
        jointWeights: Map<String, Float> = emptyMap(),
        forwardKinematics: (rotations: Map<String, Quat>, extraPositions: Map<String, Vec3>) -> Pair<Array<Vec3>, Array<Quat>>,
    ): SolvedConstraints {
        val jointIndex = joints.withIndex().associate { (i, j) -> j.name to i }
        val rotations = localRotations.toMutableMap()
        val extraPositions = HashMap<String, Vec3>()
        var worldPos = worldPositions
        var worldRot = worldRotations

        val jointCount = joints.size
        val kfPriorities = IntArray(jointCount) { Int.MIN_VALUE }
        val kfWeights = FloatArray(jointCount)
        if (jointPriorities.isNotEmpty()) {
            for ((name, pri) in jointPriorities) {
                val idx = jointIndex[name] ?: continue
                val w = jointWeights[name] ?: 0f
                kfPriorities[idx] = pri
                kfWeights[idx] = if (w.isFinite()) w.coerceIn(0f, 1f) else 0f
            }
        }
        val cPriorities = IntArray(jointCount) { Int.MIN_VALUE }
        val cSequenceIds = IntArray(jointCount) { Int.MIN_VALUE }
        val cWeights = FloatArray(jointCount)

        val orderedApps = if (applications.size <= 1) {
            applications
        } else {
            applications.sortedWith(
                compareByDescending<ConstraintApplication> { it.priority }
                    .thenByDescending { it.sequenceId },
            )
        }

        for (app in orderedApps) {
            val c = app.constraint
            val trackWeight = if (app.trackWeight.isFinite()) app.trackWeight.coerceIn(0f, 1f) else 0f
            val easeWeight = constraintWeight(c, app.sampleTimeSec) * trackWeight
            if (easeWeight <= 1e-4f) continue
            if (c.type != CONSTRAINT_TYPE_POINT && c.type != CONSTRAINT_TYPE_PLANE) continue
            if (c.targetVolume == GROUND_TARGET_VOLUME) continue // No ground in avatar-root space.
            val srcIdx = jointIndex[c.sourceVolume] ?: continue
            val tgtIdx = jointIndex[c.targetVolume] ?: continue
            val chainLength = c.chainLength
            if (chainLength < 0 || chainLength > MAX_APPLIED_CHAIN_LENGTH) continue

            // Keyframed source point and target point (both in avatar-root space).
            val keyframeSourcePos = volumePos(srcIdx, worldPos, worldRot, c.sourceOffset)
            var targetPos = volumePos(tgtIdx, worldPos, worldRot, c.targetOffset)
            if (c.type == CONSTRAINT_TYPE_PLANE) {
                var norm = targetPos - worldPos[tgtIdx]
                if (norm.length() < 1e-9f) {
                    norm = worldRot[srcIdx].rotate(c.sourceOffset * -1f)
                }
                norm = norm.normalized()
                targetPos = keyframeSourcePos + norm * ((targetPos - keyframeSourcePos).dot(norm))
            }
            val sourceToTarget = targetPos - keyframeSourcePos

            if (chainLength == 0) {
                val availableWeight = availableJointWeight(
                    jointIdx = srcIdx,
                    priority = app.priority,
                    sequenceId = app.sequenceId,
                    kfPriorities = kfPriorities,
                    kfWeights = kfWeights,
                    cPriorities = cPriorities,
                    cSequenceIds = cSequenceIds,
                    cWeights = cWeights,
                )
                val weight = minOf(easeWeight, availableWeight)
                if (weight <= 1e-4f) continue
                // Simple positional constraint: move the source joint's local
                // position offset by source_to_target * weight, expressed in
                // the source joint's parent space.
                val parentIdx = joints[srcIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                val delta = parentRot.inversed().rotate(sourceToTarget * weight)
                val name = joints[srcIdx].name
                extraPositions[name] = (extraPositions[name] ?: Vec3.ZERO) + delta
                recordConstraintClaim(srcIdx, app.priority, app.sequenceId, weight, cPriorities, cSequenceIds, cWeights)
                val (np, nr) = forwardKinematics(rotations, extraPositions)
                worldPos = np
                worldRot = nr
                continue
            }

            // Chain indices: index 0 is the source joint's parent, index
            // `chainLength` is the root (chainLength-th ancestor).
            val chain = ArrayList<Int>(chainLength + 1)
            var cur = srcIdx
            var chainOk = true
            for (i in 0..chainLength) {
                val parent = joints[cur].parent?.let { jointIndex[it] }
                if (parent == null) {
                    chainOk = false
                    break
                }
                chain += parent
                cur = parent
            }
            if (!chainOk) continue
            val rootIdx = chain[chainLength]
            val rootPos = worldPos[rootIdx]

            // Segment lengths from the current (keyframed) world positions.
            val jointLengths = FloatArray(chainLength)
            jointLengths[0] = (worldPos[chain[1]] - keyframeSourcePos).length()
            for (j in 1 until chainLength) {
                jointLengths[j] = (worldPos[chain[j]] - worldPos[chain[j + 1]]).length()
            }
            var totalLength = jointLengths.sum() + (keyframeSourcePos - worldPos[chain[0]]).length()
            if (totalLength <= 1e-9f) continue
            val fractions = FloatArray(chainLength)
            for (j in 1 until chainLength) {
                fractions[j] = jointLengths[j] / totalLength
            }

            // Reachability: the viewer smooths this over frames (mWeight);
            // the stateless cut applies it immediately.
            val toTargetSq = (rootPos - targetPos).let { it.dot(it) }
            val reachable = toTargetSq * UNREACHABLE_SLOP <= totalLength * totalLength
            val baseWeight = if (reachable) easeWeight else 0f
            if (baseWeight <= 1e-4f) continue

            // Per-joint priority arbitration across chain joints (root down to end).
            val jointWeightsForChain = FloatArray(chainLength + 1)
            var maxJointWeight = 0f
            for (j in 0..chainLength) {
                val avail = availableJointWeight(
                    jointIdx = chain[j],
                    priority = app.priority,
                    sequenceId = app.sequenceId,
                    kfPriorities = kfPriorities,
                    kfWeights = kfWeights,
                    cPriorities = cPriorities,
                    cSequenceIds = cSequenceIds,
                    cWeights = cWeights,
                )
                val jw = minOf(baseWeight, avail)
                jointWeightsForChain[j] = jw
                if (jw > maxJointWeight) maxJointWeight = jw
            }
            if (maxJointWeight <= 1e-4f) continue

            // Shear the chain toward the goal, then relax segment lengths.
            val positions = Array(chainLength + 1) { Vec3.ZERO }
            positions[0] = keyframeSourcePos + sourceToTarget * maxJointWeight
            positions[chainLength] = rootPos
            for (j in 1 until chainLength) {
                positions[j] = worldPos[chain[j]] + sourceToTarget * fractions[j]
            }
            val velocities = Array(maxOf(0, chainLength - 1)) { Vec3.ZERO }
            for (iteration in 0 until MAX_ITERATIONS) {
                var finished = 0
                for (j in 1 until chainLength) {
                    val toChild = positions[j - 1] - positions[j]
                    val toParent = positions[j + 1] - positions[j]
                    val accel = toChild * ((toChild.length() - jointLengths[j - 1]) * JOINT_LENGTH_K) +
                        toParent * ((toParent.length() - jointLengths[j]) * JOINT_LENGTH_K)
                    if (accel.dot(accel) < MIN_ACCELERATION_SQUARED) finished++
                    velocities[j - 1] = velocities[j - 1] * 0.7f
                    positions[j] = positions[j] + velocities[j - 1] + accel * 0.5f
                    velocities[j - 1] = velocities[j - 1] + accel
                }
                if (iteration >= MIN_ITERATION_COUNT && finished == chainLength - 1) break
            }

            // Shortest-arc fixups, root down. The end joint keeps its
            // pre-solve world orientation.
            val endIdx = chain[0]
            val endWorldRotBefore = worldRot[endIdx]
            for (j in chainLength downTo 1) {
                val jw = jointWeightsForChain[j]
                if (jw <= 1e-4f) continue
                val curIdx = chain[j]
                val childIdx = chain[j - 1]
                val curRot = worldRot[curIdx]
                val targetAt = positions[j - 1] - positions[j]
                val currentAt = if (j == 1) {
                    volumePos(srcIdx, worldPos, worldRot, c.sourceOffset) - worldPos[curIdx]
                } else {
                    val childOff = localOffsets[childIdx] + (extraPositions[joints[childIdx].name] ?: Vec3.ZERO)
                    curRot.rotate(childOff)
                }
                val fixup = shortestArc(currentAt, targetAt)
                val targetWorldRot = curRot * fixup
                val parentIdx = joints[curIdx].parent?.let { jointIndex[it] }
                val parentRot = parentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                var targetLocal = targetWorldRot * parentRot.inversed()
                if (jw < 1f - 1e-6f) {
                    val curLocal = rotations[joints[curIdx].name] ?: Quat.IDENTITY
                    targetLocal = nlerpQuat(curLocal, targetLocal, jw)
                }
                rotations[joints[curIdx].name] = normalizeQuat(targetLocal)
                recordConstraintClaim(curIdx, app.priority, app.sequenceId, jw, cPriorities, cSequenceIds, cWeights)
                val (np, nr) = forwardKinematics(rotations, extraPositions)
                worldPos = np
                worldRot = nr
            }
            val endWeight = jointWeightsForChain[0]
            if (endWeight > 1e-4f) {
                val endParentIdx = joints[endIdx].parent?.let { jointIndex[it] }
                val endParentRot = endParentIdx?.let { worldRot[it] } ?: Quat.IDENTITY
                val endLocal = endWorldRotBefore * endParentRot.inversed()
                rotations[joints[endIdx].name] = if (endWeight < 1f - 1e-6f) {
                    val curLocal = rotations[joints[endIdx].name] ?: Quat.IDENTITY
                    nlerpQuat(curLocal, normalizeQuat(endLocal), endWeight)
                } else {
                    normalizeQuat(endLocal)
                }
                recordConstraintClaim(endIdx, app.priority, app.sequenceId, endWeight, cPriorities, cSequenceIds, cWeights)
                val (np, nr) = forwardKinematics(rotations, extraPositions)
                worldPos = np
                worldRot = nr
            }
        }

        return SolvedConstraints(rotations = rotations, positions = extraPositions)
    }
}
