package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.terrain.TerrainComposition
import java.nio.FloatBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Tracks active VAO bindings and cached per-face shader uniforms on the
 * OpenGL render thread so consecutive draws sharing geometry or material
 * values skip redundant `glBindVertexArray`, `glBindTexture`, and
 * `glUniform*` calls while producing identical GL state on every transition.
 */
internal class FaceGlStateCache {
    var activeVao: Int = 0
        private set

    private var colorValid = false
    private var colorR = 0f
    private var colorG = 0f
    private var colorB = 0f
    private var colorA = 0f

    private var fullbrightValid = false
    private var fullbright = 0f

    private var pbrValid = false
    private var pbrRoughness = 0f
    private var pbrMetallic = 0f
    private var pbrEnvIntensity = 0f

    private var emissiveValid = false
    private var emissiveR = 0f
    private var emissiveG = 0f
    private var emissiveB = 0f

    private var useTexValid = false
    private var useTex = 0f

    private var uvTValid = false
    private var uvRepeatU = 0f
    private var uvRepeatV = 0f
    private var uvOffsetU = 0f
    private var uvOffsetV = 0f

    private var uvRotValid = false
    private var uvRotCos = 0f
    private var uvRotSin = 0f

    private var texUnit0Valid = false
    private var texUnit0 = 0

    /** Returns true when `glBindVertexArray(targetVao)` must be called, updating [activeVao]. */
    fun needsVaoBind(targetVao: Int): Boolean {
        if (activeVao == targetVao) return false
        activeVao = targetVao
        return true
    }

    /** Record a VAO bind performed directly outside [needsVaoBind] (e.g. `init` or `uploadMesh`). */
    fun onExternalVaoBind(vao: Int) {
        activeVao = vao
    }

    fun needsColor(r: Float, g: Float, b: Float, a: Float): Boolean {
        if (colorValid && colorR == r && colorG == g && colorB == b && colorA == a) return false
        colorValid = true
        colorR = r
        colorG = g
        colorB = b
        colorA = a
        return true
    }

    fun needsFullbright(value: Float): Boolean {
        if (fullbrightValid && fullbright == value) return false
        fullbrightValid = true
        fullbright = value
        return true
    }

    fun needsPbrParams(roughness: Float, metallic: Float, envIntensity: Float): Boolean {
        if (pbrValid && pbrRoughness == roughness && pbrMetallic == metallic && pbrEnvIntensity == envIntensity) {
            return false
        }
        pbrValid = true
        pbrRoughness = roughness
        pbrMetallic = metallic
        pbrEnvIntensity = envIntensity
        return true
    }

    fun needsEmissive(r: Float, g: Float, b: Float): Boolean {
        if (emissiveValid && emissiveR == r && emissiveG == g && emissiveB == b) return false
        emissiveValid = true
        emissiveR = r
        emissiveG = g
        emissiveB = b
        return true
    }

    fun needsUseTex(value: Float): Boolean {
        if (useTexValid && useTex == value) return false
        useTexValid = true
        useTex = value
        return true
    }

    fun needsUvT(repeatU: Float, repeatV: Float, offsetU: Float, offsetV: Float): Boolean {
        if (uvTValid && uvRepeatU == repeatU && uvRepeatV == repeatV && uvOffsetU == offsetU && uvOffsetV == offsetV) {
            return false
        }
        uvTValid = true
        uvRepeatU = repeatU
        uvRepeatV = repeatV
        uvOffsetU = offsetU
        uvOffsetV = offsetV
        return true
    }

    fun needsUvRot(cosRot: Float, sinRot: Float): Boolean {
        if (uvRotValid && uvRotCos == cosRot && uvRotSin == sinRot) return false
        uvRotValid = true
        uvRotCos = cosRot
        uvRotSin = sinRot
        return true
    }

    fun needsTexUnit0(texId: Int): Boolean {
        if (texUnit0Valid && texUnit0 == texId) return false
        texUnit0Valid = true
        texUnit0 = texId
        return true
    }

    /** Invalidate cached shader uniforms and unit-0 texture binding on program/pass switches. */
    fun invalidateUniforms() {
        colorValid = false
        fullbrightValid = false
        pbrValid = false
        emissiveValid = false
        useTexValid = false
        uvTValid = false
        uvRotValid = false
        texUnit0Valid = false
    }

    /** Clear all cached VAO and uniform state on context init or disposal. */
    fun reset() {
        activeVao = 0
        invalidateUniforms()
    }
}

/**
 * Byte stride and attribute offsets for a single interleaved static vertex buffer
 * containing `aPos` (3f), `aNormal` (3f), optional `aUv` (2f), and optional `aComp` (1f).
 */
internal data class InterleavedVertexLayout(
    val vertexCount: Int,
    val floatsPerVertex: Int,
    val strideBytes: Int,
    val posOffsetBytes: Int,
    val normOffsetBytes: Int,
    val uvOffsetBytes: Int,
    val compOffsetBytes: Int,
) {
    val totalFloats: Int get() = vertexCount * floatsPerVertex

    companion object {
        private const val BYTES_PER_FLOAT = 4

        fun compute(vertexCount: Int, hasUv: Boolean, hasComp: Boolean): InterleavedVertexLayout {
            var offsetFloats = 0
            val posOffset = offsetFloats * BYTES_PER_FLOAT
            offsetFloats += 3
            val normOffset = offsetFloats * BYTES_PER_FLOAT
            offsetFloats += 3
            val uvOffset = if (hasUv) {
                val off = offsetFloats * BYTES_PER_FLOAT
                offsetFloats += 2
                off
            } else {
                -1
            }
            val compOffset = if (hasComp) {
                val off = offsetFloats * BYTES_PER_FLOAT
                offsetFloats += 1
                off
            } else {
                -1
            }
            return InterleavedVertexLayout(
                vertexCount = vertexCount,
                floatsPerVertex = offsetFloats,
                strideBytes = offsetFloats * BYTES_PER_FLOAT,
                posOffsetBytes = posOffset,
                normOffsetBytes = normOffset,
                uvOffsetBytes = uvOffset,
                compOffsetBytes = compOffset,
            )
        }

        /**
         * Pack `aPos`, `aNormal`, optional `aUv`, and optional `aComp` into [out] in
         * interleaved vertex order, flipping [out] ready for `glBufferData`.
         */
        fun packInto(
            positions: FloatArray,
            normals: FloatArray,
            uvs: FloatArray,
            comps: FloatArray?,
            out: FloatBuffer,
        ): InterleavedVertexLayout {
            val vertexCount = positions.size / 3
            val hasUv = vertexCount > 0 && uvs.size >= vertexCount * 2
            val hasComp = vertexCount > 0 && comps != null && comps.size >= vertexCount
            val layout = compute(vertexCount, hasUv = hasUv, hasComp = hasComp)
            out.clear()
            for (v in 0 until vertexCount) {
                val pIdx = v * 3
                out.put(positions[pIdx])
                out.put(positions[pIdx + 1])
                out.put(positions[pIdx + 2])
                if (pIdx + 2 < normals.size) {
                    out.put(normals[pIdx])
                    out.put(normals[pIdx + 1])
                    out.put(normals[pIdx + 2])
                } else {
                    out.put(0f).put(0f).put(1f)
                }
                if (hasUv) {
                    val uvIdx = v * 2
                    out.put(uvs[uvIdx])
                    out.put(uvs[uvIdx + 1])
                }
                if (hasComp) {
                    out.put(comps[v])
                }
            }
            out.flip()
            return layout
        }
    }
}

/** Immutable CPU snapshot of a terrain heightmap version handed to [AsyncTerrainBuilder]. */
internal class TerrainBuildRequest(
    val version: Int,
    val heights: FloatArray,
    val size: Int,
    val stride: Int,
    val startHeights: FloatArray?,
    val heightRanges: FloatArray?,
    val detailTextureIds: List<Uuid>,
)

/** Finished CPU terrain mesh and composition bytes ready for render-thread GL upload. */
internal class TerrainBuildResult(
    val version: Int,
    val mesh: TerrainMeshBuilder.Mesh,
    val compositionBytes: ByteArray?,
    val detailTextureIds: List<Uuid>,
)

/**
 * Single-thread background worker that offloads [TerrainComposition.compose] and
 * [TerrainMeshBuilder.build] off the OpenGL render thread. Rapid heightmap version
 * increments coalesce in a single pending slot so stale intermediate snapshots are
 * skipped; completed results are polled on the render thread for GL upload.
 *
 * Never invokes any OpenGL API.
 */
internal class AsyncTerrainBuilder(
    private val buildFn: (TerrainBuildRequest) -> TerrainBuildResult = ::defaultBuild,
) {
    private val lock = Any()
    private var executor: ExecutorService? = null
    private val pendingRequest = AtomicReference<TerrainBuildRequest?>(null)
    private val completedResult = AtomicReference<TerrainBuildResult?>(null)
    private val workerScheduled = AtomicBoolean(false)
    private val shutdownFlag = AtomicBoolean(false)
    private val generation = AtomicLong(0L)

    val isShutdown: Boolean get() = shutdownFlag.get()

    /** Submit a heightmap snapshot for background build, coalescing any unstarted prior request. */
    fun submit(request: TerrainBuildRequest) {
        if (shutdownFlag.get()) return
        pendingRequest.set(request)
        if (workerScheduled.compareAndSet(false, true)) {
            scheduleDrain()
        }
    }

    /** Poll the latest completed terrain build for render-thread GL upload, or null if none ready. */
    fun pollCompleted(): TerrainBuildResult? = completedResult.getAndSet(null)

    /** Discard pending/in-flight work on GL context rebuild and allow subsequent submissions. */
    fun reset() {
        generation.incrementAndGet()
        pendingRequest.set(null)
        completedResult.set(null)
        shutdownFlag.set(false)
    }

    /** Stop the background worker cleanly so no daemon thread leaks across window closes. */
    fun shutdown() {
        shutdownFlag.set(true)
        generation.incrementAndGet()
        pendingRequest.set(null)
        completedResult.set(null)
        val exec = synchronized(lock) {
            val current = executor
            executor = null
            current
        }
        exec?.shutdownNow()
        workerScheduled.set(false)
    }

    private fun scheduleDrain() {
        val exec = synchronized(lock) {
            if (shutdownFlag.get()) {
                workerScheduled.set(false)
                return
            }
            executor ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "linkpoint-terrain-builder").apply { isDaemon = true }
            }.also { executor = it }
        }
        try {
            exec.execute(::drainLoop)
        } catch (_: RuntimeException) {
            workerScheduled.set(false)
        }
    }

    private fun drainLoop() {
        try {
            while (!shutdownFlag.get()) {
                val req = pendingRequest.getAndSet(null) ?: break
                val gen = generation.get()
                val result = buildFn(req)
                if (!shutdownFlag.get() && generation.get() == gen) {
                    completedResult.set(result)
                }
            }
        } finally {
            workerScheduled.set(false)
            if (!shutdownFlag.get() && pendingRequest.get() != null && workerScheduled.compareAndSet(false, true)) {
                scheduleDrain()
            }
        }
    }

    companion object {
        fun defaultBuild(req: TerrainBuildRequest): TerrainBuildResult {
            val composition = if (
                req.startHeights != null && req.heightRanges != null &&
                req.startHeights.size == 4 && req.heightRanges.size == 4
            ) {
                runCatching {
                    TerrainComposition.compose(
                        req.heights,
                        req.size,
                        TerrainComposition.Params(req.startHeights, req.heightRanges),
                    )
                }.getOrNull()
            } else {
                null
            }
            val mesh = TerrainMeshBuilder.build(req.heights, req.size, req.stride, composition)
            val compBytes = composition?.let { TerrainComposition.toBytes(it) }
            return TerrainBuildResult(
                version = req.version,
                mesh = mesh,
                compositionBytes = compBytes,
                detailTextureIds = req.detailTextureIds,
            )
        }
    }
}
