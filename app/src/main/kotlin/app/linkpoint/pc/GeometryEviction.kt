package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace

/** Default per-frame cap on new mesh and sculpt VBO uploads in [SceneRenderer]. */
const val DEFAULT_MAX_GEOMETRY_UPLOADS_PER_FRAME: Int = 4

/**
 * Key identifying an uploaded GPU geometry entry in [GpuGeometryStore].
 * Both meshes (per asset + LOD) and sculpts (per asset + sculpt type) share
 * the same GPU geometry pool budget.
 */
sealed interface GpuGeometryKey {
    data class Mesh(val assetId: Uuid, val lod: String) : GpuGeometryKey
    data class Sculpt(val assetId: Uuid, val sculptType: Int) : GpuGeometryKey
}

/**
 * GPU geometry memory accounting and eviction helpers.
 *
 * The default budget (96 MiB) aligns with `kDefaultMaxGeometryPoolBytes` in
 * `winui/LinkpointWinUI/UploadedCpuEvictionPolicy.h` and can be tuned via
 * [AppConfig.geometryBudgetMb].
 */
object GeometryEviction {
    /** Default GPU geometry pool budget: 96 MiB (aligned with WinUI policy header). */
    const val DEFAULT_BUDGET_BYTES: Long = 96L * 1024 * 1024

    /** Exact GPU VBO + IBO bytes uploaded for one [MeshFace] by `SceneRenderer.uploadMesh`. */
    fun gpuFaceBytes(face: MeshFace): Long =
        (face.positions.size.toLong() +
            face.normals.size.toLong() +
            face.uvs.size.toLong() +
            face.indices.size.toLong()) * 4L

    /** Exact GPU VBO + IBO bytes uploaded for a list of [MeshFace]s. */
    fun gpuFacesBytes(faces: List<MeshFace>): Long {
        var total = 0L
        for (face in faces) total += gpuFaceBytes(face)
        return total
    }

    /** Exact CPU array bytes retained by a [MeshFace] (including optional skinning arrays). */
    fun cpuFaceBytes(face: MeshFace): Long {
        var intsAndFloats = face.positions.size.toLong() +
            face.normals.size.toLong() +
            face.uvs.size.toLong() +
            face.indices.size.toLong()
        face.skinJoints?.let { intsAndFloats += it.size.toLong() }
        face.skinWeights?.let { intsAndFloats += it.size.toLong() }
        return intsAndFloats * 4L
    }

    /** Exact CPU array bytes retained by an [LlMesh.Decoded] instance. */
    fun cpuDecodedMeshBytes(decoded: LlMesh.Decoded): Long {
        var total = 0L
        for (face in decoded.faces) total += cpuFaceBytes(face)
        decoded.skin?.let { skin ->
            total += skin.bindShape.size.toLong() * 4L
            for (m in skin.inverseBind) total += m.size.toLong() * 4L
            skin.altInverseBind?.let { alt ->
                for (m in alt) total += m.size.toLong() * 4L
            }
        }
        return total
    }
}

/**
 * Bounded frame-clock LRU store for uploaded GPU mesh and sculpt geometry,
 * modeled on [GpuTextureStore].
 *
 * Render thread only when wired to GL buffer deletion: [onDelete] runs
 * `deleteMesh` on evicted faces with the GL context current. [clear] drops
 * all accounting without invoking [onDelete] for the context-rebuild path
 * (`SceneRenderer.init`), where old handles are already invalid. [destroy]
 * invokes [onDelete] on every held entry first.
 */
class GpuGeometryStore<V>(
    budgetBytes: Long = DEFAULT_BUDGET_BYTES,
    private val onDelete: (V) -> Unit = {},
) {
    var budgetBytes: Long = budgetBytes.coerceAtLeast(1L)
        set(value) {
            field = value.coerceAtLeast(1L)
        }

    private val entries = HashMap<GpuGeometryKey, V>()
    private val bytes = HashMap<GpuGeometryKey, Long>()
    private val lastUsed = HashMap<GpuGeometryKey, Long>()
    private val usedThisFrame = HashSet<GpuGeometryKey>()
    /** Deterministic insertion-order tie-breaker for equal `lastUsedFrame`. */
    private val seq = HashMap<GpuGeometryKey, Long>()
    private var nextSeq = 0L
    private var frame = 0L
    private var currentBytesUsed = 0L

    /** Number of uploaded geometry entries currently held. */
    val entryCount: Int get() = entries.size

    /** Exact GPU VBO + IBO bytes currently held. */
    val bytesUsed: Long get() = currentBytesUsed

    /** Frames seen (advanced by [beginFrame]); the eviction clock. */
    val frameCount: Long get() = frame

    /** Advance the frame clock once per render frame and reset per-frame protection. */
    fun beginFrame() {
        usedThisFrame.clear()
        frame++
    }

    /** Return the uploaded geometry for [key], or null if not resident. Marks it used this frame. */
    fun get(key: GpuGeometryKey): V? {
        entries[key]?.let {
            lastUsed[key] = frame
            usedThisFrame += key
            return it
        }
        return null
    }

    /**
     * Evict least-recently-used entries not used this frame until admitting
     * [incomingBytes] fits within [budgetBytes]. Invokes [onDelete] for each
     * evicted entry and returns the evicted keys.
     */
    fun evictFor(incomingBytes: Long): List<GpuGeometryKey> {
        var over = currentBytesUsed + incomingBytes - budgetBytes
        if (over <= 0L) return emptyList()
        val eligible = ArrayList<GpuGeometryKey>()
        for (key in entries.keys) {
            if (key !in usedThisFrame) eligible += key
        }
        if (eligible.isEmpty()) return emptyList()
        eligible.sortWith { a, b ->
            val frameCmp = (lastUsed[a] ?: 0L).compareTo(lastUsed[b] ?: 0L)
            if (frameCmp != 0) frameCmp else (seq[a] ?: 0L).compareTo(seq[b] ?: 0L)
        }
        val victims = ArrayList<GpuGeometryKey>()
        for (victim in eligible) {
            if (over <= 0L) break
            victims += victim
            entries.remove(victim)?.let(onDelete)
            val removedBytes = bytes.remove(victim) ?: 0L
            currentBytesUsed -= removedBytes
            over -= removedBytes
            lastUsed.remove(victim)
            seq.remove(victim)
        }
        return victims
    }

    /** Record a freshly uploaded geometry entry (after [evictFor]). */
    fun record(key: GpuGeometryKey, value: V, dataBytes: Long) {
        val safeBytes = dataBytes.coerceAtLeast(0L)
        val previous = entries.put(key, value)
        if (previous != null && previous !== value) {
            onDelete(previous)
        }
        bytes[key]?.let { currentBytesUsed -= it }
        bytes[key] = safeBytes
        lastUsed[key] = frame
        usedThisFrame += key
        seq[key] = nextSeq++
        currentBytesUsed += safeBytes
    }

    /** Drop all accounting without invoking [onDelete] (OpenGL context rebuild). */
    fun clear() {
        entries.clear()
        bytes.clear()
        lastUsed.clear()
        usedThisFrame.clear()
        seq.clear()
        currentBytesUsed = 0L
    }

    /** Invoke [onDelete] for every held entry, then drop all accounting. */
    fun destroy() {
        val values = entries.values.toList()
        clear()
        for (value in values) onDelete(value)
    }

    companion object {
        const val DEFAULT_BUDGET_BYTES: Long = GeometryEviction.DEFAULT_BUDGET_BYTES

        fun faceBytes(face: MeshFace): Long = GeometryEviction.gpuFaceBytes(face)

        fun facesBytes(faces: List<MeshFace>): Long = GeometryEviction.gpuFacesBytes(faces)
    }
}
