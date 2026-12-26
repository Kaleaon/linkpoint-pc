package app.linkpoint.pc

import app.linkpoint.core.scene.AnimeshStore
import app.linkpoint.core.scene.AvatarSkeleton
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlin.math.sqrt

/**
 * Rigged avatar and Animesh skeletal evaluation, UBO matrix-palette GPU skinning,
 * CPU skinning fallback, and mesh/Animesh size-culling exemptions (modeled on
 * Linkpoint-Android `AvatarRenderer.kt:1-40`, `AvatarRig.kt:1185-1359`, and
 * `SharedSceneCuller.kt:58-64`).
 */
object PcAvatarRigging {
    /** Maximum GPU skinning palette bones uploaded per UBO (`layout(std140) uniform BoneUniforms`). */
    const val MAX_GPU_BONES: Int = 160

    /** UBO binding point for `BoneUniforms`. */
    const val BONE_UBO_BINDING: Int = 0

    /** Pre-built [AnimConstraints.RigJoint] table from `linkpoint-base` `AvatarSkeleton.BONE_TABLE`. */
    val RIG_JOINTS: List<AnimConstraints.RigJoint> = AvatarSkeleton.BONE_TABLE.map { b ->
        AnimConstraints.RigJoint(name = b.name, parent = b.parent, pos = b.pos)
    }

    /** Joint name -> index in [RIG_JOINTS] (includes canonical names and aliases). */
    val JOINT_INDEX: Map<String, Int> = buildMap {
        AvatarSkeleton.BONE_TABLE.forEachIndexed { idx, bone ->
            put(bone.name, idx)
            for (alias in bone.aliases) putIfAbsent(alias, idx)
        }
    }

    /** Parent index array (`-1` for root `mPelvis`). */
    val PARENT_INDEX: IntArray = IntArray(RIG_JOINTS.size) { i ->
        RIG_JOINTS[i].parent?.let { JOINT_INDEX[it] } ?: -1
    }

    /** Reusable workspace for allocation-free skeletal pose evaluation. */
    class PoseWorkspace {
        val count: Int = RIG_JOINTS.size
        val localOffsets: Array<Vec3> = Array(count) { RIG_JOINTS[it].pos }
        val worldPositions: Array<Vec3> = Array(count) { Vec3.ZERO }
        val worldRotations: Array<Quat> = Array(count) { Quat.IDENTITY }
        val worldMatrices: FloatArray = FloatArray(count * 16)
        var pelvisZ: Float = 0f
        var heightScale: Float = 1f
    }

    /** CPU-skinned vertex positions and normals for faces routed to CPU skinning. */
    class CpuSkinnedGeometry(
        val positions: FloatArray,
        val normals: FloatArray,
    )

    /**
     * Size-culling exemption for avatar attachments (modeled on Linkpoint-Android
     * `SharedSceneCuller.kt:58-63`): mesh attachments and Animesh attachments are never size-culled.
     */
    fun isSizeCullExemptAttachment(
        obj: SimObject,
        attachRoot: SimObject,
        scene: SceneStore,
        animeshStore: AnimeshStore? = null,
    ): Boolean =
        obj.sculpt?.kind == SculptKind.MESH ||
            attachRoot.sculpt?.kind == SculptKind.MESH ||
            obj.isAnimeshRoot ||
            attachRoot.isAnimeshRoot ||
            (animeshStore?.isAnimeshPart(obj, scene) == true) ||
            (scene.linkRoot(obj)?.isAnimeshRoot == true)

    /**
     * Size-culling exemption for world Animesh objects (modeled on Linkpoint-Android
     * `SharedSceneCuller.kt:64`).
     */
    fun isSizeCullExemptWorldAnimesh(
        obj: SimObject,
        scene: SceneStore,
        animeshStore: AnimeshStore? = null,
    ): Boolean =
        obj.isAnimeshRoot ||
            (animeshStore?.isAnimeshPart(obj, scene) == true) ||
            (scene.linkRoot(obj)?.isAnimeshRoot == true)

    /**
     * Compute a live rigged avatar skeleton pose with optional priority-arbitrated
     * [AnimConstraints] IK into [workspace].
     */
    fun computeAvatarPoseInto(
        workspace: PoseWorkspace,
        localRotations: Map<String, Quat> = emptyMap(),
        localPositionDeltas: Map<String, Vec3> = emptyMap(),
        constraints: List<AnimConstraints.ConstraintApplication> = emptyList(),
        jointPriorities: Map<String, Int> = emptyMap(),
        jointWeights: Map<String, Float> = emptyMap(),
        pelvisZ: Float = 0f,
    ): PoseWorkspace {
        val count = workspace.count
        for (i in 0 until count) {
            val rest = RIG_JOINTS[i].pos
            val delta = localPositionDeltas[RIG_JOINTS[i].name]
            workspace.localOffsets[i] = if (delta != null) rest + delta else rest
        }

        fun runFk(rots: Map<String, Quat>, extras: Map<String, Vec3>): Pair<Array<Vec3>, Array<Quat>> {
            val wp = Array(count) { Vec3.ZERO }
            val wr = Array(count) { Quat.IDENTITY }
            for (i in 0 until count) {
                val p = PARENT_INDEX[i]
                val name = RIG_JOINTS[i].name
                val lr = normalizeQuat(rots[name] ?: Quat.IDENTITY)
                val extra = extras[name] ?: Vec3.ZERO
                val off = workspace.localOffsets[i] + extra
                if (p < 0) {
                    wp[i] = Vec3(off.x, off.y, off.z + pelvisZ)
                    wr[i] = lr
                } else {
                    wp[i] = wp[p] + wr[p].rotate(off)
                    wr[i] = normalizeQuat(wr[p] * lr)
                }
            }
            return wp to wr
        }

        var (wp, wr) = runFk(localRotations, emptyMap())
        if (constraints.isNotEmpty()) {
            val solved = AnimConstraints.apply(
                joints = RIG_JOINTS,
                localOffsets = workspace.localOffsets,
                localRotations = localRotations,
                worldPositions = wp,
                worldRotations = wr,
                applications = constraints,
                jointPriorities = jointPriorities,
                jointWeights = jointWeights,
                forwardKinematics = ::runFk,
            )
            val finalFk = runFk(solved.rotations, solved.positions)
            wp = finalFk.first
            wr = finalFk.second
        }

        for (i in 0 until count) {
            workspace.worldPositions[i] = wp[i]
            workspace.worldRotations[i] = wr[i]
            composeTrsMatrixInto(wp[i], wr[i], workspace.worldMatrices, i * 16)
        }
        workspace.pelvisZ = pelvisZ
        workspace.heightScale = 1f
        return workspace
    }

    /**
     * Compute a live rigged Animesh skeleton in object bind space into [workspace]
     * (modeled on Linkpoint-Android `AvatarRig.kt:1185-1359`, `computeAnimeshPoseInto`).
     *
     * Unlike avatar pose evaluation, Animesh keeps unit scales, unscaled rest/override
     * joint positions, zero vertical pelvis grounding (`pelvisZ = 0f`, `heightScale = 1f`),
     * and identity bind-pose local rotations without humanoid procedural locomotion.
     */
    fun computeAnimeshPoseInto(
        workspace: PoseWorkspace,
        animRotations: Map<String, Quat> = emptyMap(),
        animPositions: Map<String, Vec3> = emptyMap(),
        jointPosOverrides: Map<String, Vec3> = emptyMap(),
        constraints: List<AnimConstraints.ConstraintApplication> = emptyList(),
        jointPriorities: Map<String, Int> = emptyMap(),
        jointWeights: Map<String, Float> = emptyMap(),
    ): PoseWorkspace {
        val count = workspace.count
        for (i in 0 until count) {
            val name = RIG_JOINTS[i].name
            val basePos = jointPosOverrides[name] ?: RIG_JOINTS[i].pos
            val animOff = animPositions[name]
            workspace.localOffsets[i] = if (animOff != null) basePos + animOff else basePos
        }

        fun runFk(rots: Map<String, Quat>, extras: Map<String, Vec3>): Pair<Array<Vec3>, Array<Quat>> {
            val wp = Array(count) { Vec3.ZERO }
            val wr = Array(count) { Quat.IDENTITY }
            for (i in 0 until count) {
                val p = PARENT_INDEX[i]
                val name = RIG_JOINTS[i].name
                val lr = normalizeQuat(rots[name] ?: Quat.IDENTITY)
                val extra = extras[name] ?: Vec3.ZERO
                val off = workspace.localOffsets[i] + extra
                if (p < 0) {
                    wp[i] = off
                    wr[i] = lr
                } else {
                    wp[i] = wp[p] + wr[p].rotate(off)
                    wr[i] = normalizeQuat(wr[p] * lr)
                }
            }
            return wp to wr
        }

        var (wp, wr) = runFk(animRotations, emptyMap())
        if (constraints.isNotEmpty()) {
            val solved = AnimConstraints.apply(
                joints = RIG_JOINTS,
                localOffsets = workspace.localOffsets,
                localRotations = animRotations,
                worldPositions = wp,
                worldRotations = wr,
                applications = constraints,
                jointPriorities = jointPriorities,
                jointWeights = jointWeights,
                forwardKinematics = ::runFk,
            )
            val finalFk = runFk(solved.rotations, solved.positions)
            wp = finalFk.first
            wr = finalFk.second
        }

        for (i in 0 until count) {
            workspace.worldPositions[i] = wp[i]
            workspace.worldRotations[i] = wr[i]
            composeTrsMatrixInto(wp[i], wr[i], workspace.worldMatrices, i * 16)
        }
        workspace.pelvisZ = 0f
        workspace.heightScale = 1f
        return workspace
    }

    /**
     * Build the skinning matrix palette (`worldMat[joint] * inverseBind[i] * bindShape`)
     * into [outPalette] (size >= `MAX_GPU_BONES * 16`) for UBO upload or CPU skinning.
     * Returns the active bone count clamped to `0..MAX_GPU_BONES`.
     */
    fun buildSkinPalette(
        skin: LlMesh.MeshSkin,
        workspace: PoseWorkspace,
        outPalette: FloatArray,
    ): Int {
        val boneCount = minOf(skin.jointNames.size, MAX_GPU_BONES)
        val tmp = FloatArray(16)
        val worldSlice = FloatArray(16)
        for (i in 0 until boneCount) {
            val jointIdx = JOINT_INDEX[skin.jointNames[i]]
            val invBind = skin.inverseBind[i]
            if (jointIdx != null) {
                workspace.worldMatrices.copyInto(worldSlice, 0, jointIdx * 16, jointIdx * 16 + 16)
                mulMat4(worldSlice, invBind, tmp)
                mulMat4(tmp, skin.bindShape, outPalette, i * 16)
            } else {
                writeIdentity(outPalette, i * 16)
            }
        }
        return boneCount
    }

    /**
     * CPU skinning fallback for rigged faces ineligible for opaque GPU skinning
     * (`PcRenderOptimization.faceRequiresCpuSkinning` or `!canUseOpaqueGpuSkinning`).
     */
    fun cpuSkinFace(
        face: MeshFace,
        palette: FloatArray,
        boneCount: Int,
    ): CpuSkinnedGeometry {
        val joints = face.skinJoints
        val weights = face.skinWeights
        val vCount = face.vertexCount
        if (joints == null || weights == null || boneCount <= 0) {
            return CpuSkinnedGeometry(face.positions.copyOf(), face.normals.copyOf())
        }
        val outPos = FloatArray(face.positions.size)
        val outNorm = FloatArray(face.normals.size)
        for (v in 0 until vCount) {
            val v3 = v * 3
            val v4 = v * 4
            val px = face.positions[v3]; val py = face.positions[v3 + 1]; val pz = face.positions[v3 + 2]
            val nx = face.normals[v3]; val ny = face.normals[v3 + 1]; val nz = face.normals[v3 + 2]
            var wSum = 0f
            for (k in 0 until 4) wSum += weights[v4 + k]
            if (wSum <= 1e-6f) {
                outPos[v3] = px; outPos[v3 + 1] = py; outPos[v3 + 2] = pz
                outNorm[v3] = nx; outNorm[v3 + 1] = ny; outNorm[v3 + 2] = nz
                continue
            }
            var sx = 0f; var sy = 0f; var sz = 0f
            var snx = 0f; var sny = 0f; var snz = 0f
            val invSum = 1f / wSum
            for (k in 0 until 4) {
                val w = weights[v4 + k] * invSum
                if (w <= 1e-6f) continue
                val bIdx = joints[v4 + k].coerceIn(0, boneCount - 1) * 16
                sx += (palette[bIdx] * px + palette[bIdx + 4] * py + palette[bIdx + 8] * pz + palette[bIdx + 12]) * w
                sy += (palette[bIdx + 1] * px + palette[bIdx + 5] * py + palette[bIdx + 9] * pz + palette[bIdx + 13]) * w
                sz += (palette[bIdx + 2] * px + palette[bIdx + 6] * py + palette[bIdx + 10] * pz + palette[bIdx + 14]) * w
                snx += (palette[bIdx] * nx + palette[bIdx + 4] * ny + palette[bIdx + 8] * nz) * w
                sny += (palette[bIdx + 1] * nx + palette[bIdx + 5] * ny + palette[bIdx + 9] * nz) * w
                snz += (palette[bIdx + 2] * nx + palette[bIdx + 6] * ny + palette[bIdx + 10] * nz) * w
            }
            outPos[v3] = sx; outPos[v3 + 1] = sy; outPos[v3 + 2] = sz
            val nLen = sqrt(snx * snx + sny * sny + snz * snz)
            if (nLen > 1e-6f) {
                outNorm[v3] = snx / nLen; outNorm[v3 + 1] = sny / nLen; outNorm[v3 + 2] = snz / nLen
            } else {
                outNorm[v3] = nx; outNorm[v3 + 1] = ny; outNorm[v3 + 2] = nz
            }
        }
        return CpuSkinnedGeometry(outPos, outNorm)
    }

    private fun normalizeQuat(q: Quat): Quat {
        val len = sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w)
        return if (len > 1e-6f) Quat(q.x / len, q.y / len, q.z / len, q.w / len) else Quat.IDENTITY
    }

    private fun composeTrsMatrixInto(pos: Vec3, rot: Quat, out: FloatArray, off: Int) {
        val x = rot.x; val y = rot.y; val z = rot.z; val w = rot.w
        out[off + 0] = 1f - 2f * (y * y + z * z)
        out[off + 1] = 2f * (x * y + z * w)
        out[off + 2] = 2f * (x * z - y * w)
        out[off + 3] = 0f
        out[off + 4] = 2f * (x * y - z * w)
        out[off + 5] = 1f - 2f * (x * x + z * z)
        out[off + 6] = 2f * (y * z + x * w)
        out[off + 7] = 0f
        out[off + 8] = 2f * (x * z + y * w)
        out[off + 9] = 2f * (y * z - x * w)
        out[off + 10] = 1f - 2f * (x * x + y * y)
        out[off + 11] = 0f
        out[off + 12] = pos.x
        out[off + 13] = pos.y
        out[off + 14] = pos.z
        out[off + 15] = 1f
    }

    private fun writeIdentity(out: FloatArray, off: Int) {
        for (i in 0 until 16) out[off + i] = 0f
        out[off + 0] = 1f; out[off + 5] = 1f; out[off + 10] = 1f; out[off + 15] = 1f
    }

    private fun mulMat4(a: FloatArray, b: FloatArray, out: FloatArray, outOff: Int = 0) {
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += a[k * 4 + row] * b[col * 4 + k]
                }
                out[outOff + col * 4 + row] = sum
            }
        }
    }

    /**
     * GLSL 330 core UBO matrix-palette GPU skinning vertex shader, linked with `LIT_FRAGMENT`
     * for opaque rigged avatars and Animesh.
     */
    const val RIGGED_LIT_VERTEX = """#version 330 core
in vec3 aPos;
in vec3 aNormal;
in vec2 aUv;
in vec4 aJoints;
in vec4 aWeights;
layout(std140) uniform BoneUniforms {
    mat4 uBones[160];
};
uniform mat4 uModel;
uniform mat4 uView;
uniform mat4 uProj;
uniform mat3 uNormalMat;
out vec3 vN;
out vec2 vUv;
out vec3 vWorld;
void main() {
    ivec4 j = clamp(ivec4(aJoints + 0.5), ivec4(0), ivec4(159));
    vec4 w = aWeights;
    float wSum = w.x + w.y + w.z + w.w;
    vec3 skinnedPos = aPos;
    vec3 skinnedNorm = aNormal;
    if (wSum > 0.0001) {
        w /= wSum;
        vec4 p4 = vec4(aPos, 1.0);
        skinnedPos = (uBones[j.x] * p4).xyz * w.x
                   + (uBones[j.y] * p4).xyz * w.y
                   + (uBones[j.z] * p4).xyz * w.z
                   + (uBones[j.w] * p4).xyz * w.w;
        skinnedNorm = (mat3(uBones[j.x]) * aNormal) * w.x
                    + (mat3(uBones[j.y]) * aNormal) * w.y
                    + (mat3(uBones[j.z]) * aNormal) * w.z
                    + (mat3(uBones[j.w]) * aNormal) * w.w;
    }
    vec4 world = uModel * vec4(skinnedPos, 1.0);
    vWorld = world.xyz;
    vN = uNormalMat * normalize(skinnedNorm);
    vUv = aUv;
    gl_Position = uProj * uView * world;
}
"""
}
