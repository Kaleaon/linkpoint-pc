package app.linkpoint.pc

import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.Sky
import app.linkpoint.core.env.SkyState
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL30
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.round

/**
 * Reflections cubemap source — Windows bridge port (mirror cycle 93,
 * Android tree 993924d9, design §6 W-3).
 *
 * Port of Linkpoint-Android `app/.../world/ReflectionsManager.kt` (blob
 * d0709bbf, 9,275 B): owns the scene's reflections cubemap, regenerated
 * from the resolved sky — but only when the sky actually moved, gated on
 * the fingerprint, so the reflections and the irradiance change on the
 * same sync.
 *
 * Bridge translation (see mirror93-windows-spec.md §2):
 * - The trunk owns a Filament `Texture` + `Skybox` (`Engine`, `Scene`).
 *   The bridge owns a GL texture id (`Int?`; null = no cubemap) — the
 *   handle the cycle-91 bind seam already speaks (D91-1).
 * - D93-1 (T91-2, the identity gate): the trunk rebuilds as a FRESH
 *   `Texture` object on fingerprint change because the gate is referential
 *   identity (`===`) — a re-upload in place would silently never rebind.
 *   The bridge gate is value equality (`==`) over GL ids, so the same
 *   rule applies in the bridge's form: [PcCubemapGl.createCubemap] ALWAYS
 *   mints a fresh id (`glGenTextures`) and NEVER re-uploads into the old
 *   id. Pinned by C93-23.
 * - D93-3 (fingerprint domain): the trunk gates on
 *   `DynamicSH.fingerprint(shIrradiance, iblIntensity(...))`. The bridge
 *   has NO DynamicSH and no `Sky.reflectionProbeAmbiance` yet, so
 *   [fingerprint] is FNV-1a over the `EnvSample`'s sky + state numeric
 *   fields — the fields that determine the radiance — same contract (moves
 *   exactly when the sky moves), different domain. `Water` is NOT in it
 *   (water does not move the sky radiance, same as the trunk's fingerprint
 *   which is over SH + intensity only).
 * - D93-4 (format cache): the trunk checks
 *   `Texture.isTextureFormatSupported(R11F_G11F_B10F)` once and caches the
 *   result — once unsupported, always unsupported for the manager's life.
 *   The bridge keeps the rule verbatim, over
 *   [PcCubemapGl.supportsR11F_G11F_B10F].
 * - D93-5 (no Skybox): the bridge has NO Skybox object — the flat sky is
 *   `SceneRenderer.frame()`'s existing `glClearColor(horizon)`. `uninstall`
 *   therefore returns `Unit`, not a skybox; the flat colour needs no object
 *   to return. The WinUI 3 shell takes the real Skybox half (C93-2).
 * - D93-6 (context rebuild): the trunk never rebuilds its engine
 *   mid-session; the bridge's AWTGLCanvas CAN get a new context
 *   (`SceneRenderer.init()` is the "new context" hook). [onContextRebuilt]
 *   forgets the ids + fingerprint WITHOUT GL calls — deleting old-context
 *   ids on the new context would be wrong (ids may be reused).
 * - D93-7 (throttle placement): the trunk throttles the whole environment
 *   sync (`syncEnvironment` runs at most once per second); the bridge
 *   samples the environment per frame, so the throttle lives INSIDE
 *   [update] ([SYNC_INTERVAL_NS], checked against the `nowNs` the caller
 *   passes). The first call always attempts; a failed attempt still records
 *   the attempt time so retries are throttled too.
 * - Retired textures: the trunk defers destroying the old texture until
 *   after consumers have rebound (`destroyRetired`), and destroys the
 *   PREVIOUSLY retired texture at install time. The bridge keeps that
 *   shape: [update] deletes the previously retired id at install, and the
 *   just-replaced id becomes the new retired one until the caller runs
 *   [destroyRetired] after the frame's binds. The delete is safe there
 *   because the binds record the NEW id in every consumer's state before
 *   the call, and the draws read that state (never the old id).
 *
 * Never throws from [update]: an unsupported format or a failed upload
 * leaves the previous cubemap (or no cubemap) in place and returns false,
 * so a context that cannot do R11F_G11F_B10F cubemaps still renders.
 * The GL upload path ([LwjglCubemapGl]) is compiled but never executed in
 * this sandbox (no GL context in SelfTest) — the decision logic is verified
 * through a fake [PcCubemapGl] instead (C93-19..C93-29).
 *
 * WinUI 3 position: the native shell takes the real Filament
 * `ReflectionsManager` verbatim (C93-2, spec-only); this class is its
 * parity reference. UNVERIFIED-ON-WINDOWS until Joe runs it.
 */

/**
 * The GL backend a reflections cubemap needs — injected so the decision
 * logic is testable without a GL context (SelfTest runs headless). The
 * caller ([SceneRenderer.frame]) runs every call on the GL thread with a
 * current context; the fake in SelfTest never touches GL.
 */
interface PcCubemapGl {
    /** Whether the context supports R11F_G11F_B10F cubemaps. */
    fun supportsR11F_G11F_B10F(): Boolean

    /**
     * Creates a FRESH GL cubemap texture id from level-0 packed faces in
     * [level0] and generates mipmaps on the GPU (T91-2: never re-upload into
     * an existing id), or null on failure; never throws.
     */
    fun createCubemap(level0: PcDynamicCubemap.Level0CubemapBuffer): Int?

    /** Deletes one GL texture id; never throws. */
    fun deleteTexture(id: Int)
}

/**
 * The LWJGL backend (bridge parameters): `GL_TEXTURE_CUBE_MAP` + 6 level-0
 * `glTexImage2D` uploads from reusable off-heap staging memory followed by
 * GPU mipmap generation via `GL30.glGenerateMipmap`.
 */
object LwjglCubemapGl : PcCubemapGl {
    override fun supportsR11F_G11F_B10F(): Boolean {
        return try {
            // R11F_G11F_B10F is core since GL 3.0; the bridge's shaders
            // already need 3.3-class GL, so this is a belt-and-braces gate
            // mirroring the trunk's Texture.isTextureFormatSupported.
            val version = GL11.glGetString(GL11.GL_VERSION) ?: return false
            val m = Regex("""(\d+)\.(\d+)""").find(version) ?: return false
            val major = m.groupValues[1].toInt()
            val minor = m.groupValues[2].toInt()
            major > 3 || (major == 3 && minor >= 0)
        } catch (t: Throwable) {
            false
        }
    }

    override fun createCubemap(level0: PcDynamicCubemap.Level0CubemapBuffer): Int? {
        var tex = 0
        return try {
            tex = GL11.glGenTextures()
            GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, tex)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE)
            val size = level0.size
            for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                GL11.glTexImage2D(
                    GL13.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face,
                    0,
                    GL30.GL_R11F_G11F_B10F,
                    size,
                    size,
                    0,
                    GL11.GL_RGB,
                    GL30.GL_UNSIGNED_INT_10F_11F_11F_REV,
                    level0.faceView(face),
                )
            }
            GL30.glGenerateMipmap(GL13.GL_TEXTURE_CUBE_MAP)
            GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, 0)
            tex
        } catch (t: Throwable) {
            // A half-built texture must not leak its id: delete the minted
            // id (tracked locally — the binding query would be wrong if
            // glGenTextures itself threw), then report the failure.
            if (tex != 0) {
                try {
                    GL11.glDeleteTextures(tex)
                } catch (ignored: Throwable) {
                    // Best effort only — the failure return below is the signal.
                }
            }
            try {
                GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, 0)
            } catch (ignored: Throwable) {
            }
            null
        }
    }

    override fun deleteTexture(id: Int) {
        try {
            GL11.glDeleteTextures(id)
        } catch (t: Throwable) {
            // Deleting a dead id is harmless; never throw from teardown.
        }
    }
}

/**
 * Owns the scene's reflections cubemap GL texture id, regenerated from the
 * resolved sky on a dedicated background worker — the bridge analogue of the
 * trunk's `ReflectionsManager` (Filament `Texture` + `Skybox`), over GL
 * texture ids.
 */
class PcReflectionsManager(
    private val worker: Executor = defaultWorker,
    private val cubemapSize: Int = PcDynamicCubemap.BASE_SIZE,
) {
    companion object {
        /** The trunk's environment-sync cadence (~1/s), applied inside [update] (D93-7). */
        const val SYNC_INTERVAL_NS = 1_000_000_000L

        /**
         * Default quantization step (0.002 = 1 / 500) for sky colours, unit
         * directions, rotations, and scalar factors in [fingerprint]. Finer
         * than R11F_G11F_B10F precision (~0.8%) and a 64px cubemap texel's
         * angular width (~1.4 deg), while absorbing sub-perceptual 1 Hz
         * floating-point drift during continuous day cycles.
         */
        const val FINGERPRINT_QUANTIZE_STEP = 0.002
        private const val QUANTIZE_SCALE = 1.0 / FINGERPRINT_QUANTIZE_STEP
        private const val FINE_QUANTIZE_SCALE = 100_000.0
        private const val COARSE_QUANTIZE_SCALE = 1.0
        private const val MAX_POOLED_BUFFERS = 2

        /** Shared single-thread daemon worker for off-thread level-0 cubemap generation. */
        private val defaultWorker: Executor by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "linkpoint-cubemap-worker").apply {
                    isDaemon = true
                }
            }
        }

        private fun quantize(d: Double, scale: Double): Long {
            if (d.isNaN()) return Long.MIN_VALUE
            if (d.isInfinite()) return if (d > 0.0) Long.MAX_VALUE else Long.MIN_VALUE + 1L
            val scaled = d * scale
            if (scaled >= Long.MAX_VALUE.toDouble()) return Long.MAX_VALUE
            if (scaled <= Long.MIN_VALUE.toDouble()) return Long.MIN_VALUE + 2L
            return round(scaled).toLong()
        }

        /**
         * The sky fingerprint (D93-3): quantized FNV-1a over the `EnvSample`'s
         * sky + state numeric fields — every field that determines the radiance.
         * Sub-perceptual floating-point drift below the quantization step hashes
         * identically; `Water` is not in it.
         */
        fun fingerprint(env: EnvSample): Long {
            var h = -3750763034362895579L // FNV-1a 64 offset basis, as signed Long
            fun mix(v: Long) {
                h = h xor v
                h *= 1099511628211L // FNV-1a 64 prime
            }
            fun mixQ(d: Double, scale: Double = QUANTIZE_SCALE) = mix(quantize(d, scale))
            fun mixA(a: DoubleArray, scale: Double = QUANTIZE_SCALE) {
                var i = 0
                while (i < a.size) {
                    mixQ(a[i], scale)
                    i++
                }
            }
            val sky = env.sky
            mixA(sky.sunlightColor)
            mixA(sky.ambient)
            mixA(sky.blueHorizon)
            mixA(sky.blueDensity)
            mixQ(sky.hazeHorizon)
            mixQ(sky.hazeDensity)
            mixQ(sky.densityMultiplier, FINE_QUANTIZE_SCALE)
            mixQ(sky.distanceMultiplier)
            mixQ(sky.maxY, COARSE_QUANTIZE_SCALE)
            mixA(sky.glow)
            mixQ(sky.cloudShadow)
            mixQ(sky.gamma)
            mixA(sky.sunRotation)
            mixA(sky.moonRotation)
            mixQ(sky.moonBrightness)
            mixQ(sky.starBrightness, COARSE_QUANTIZE_SCALE)
            mixQ(sky.sunScale)
            mixQ(sky.moonScale)
            mixA(sky.cloudColor)
            val state = env.state
            mixA(state.sunDirection)
            mixA(state.moonDirection)
            mix(if (state.sunUp) 1L else 0L)
            mix(if (state.moonUp) 1L else 0L)
            mixA(state.lightDirection)
            mixQ(state.sunMoonGlowFactor)
            mixA(state.sunDiffuse)
            mixA(state.sunAmbient)
            mixA(state.moonDiffuse)
            mixA(state.moonAmbient)
            return h
        }
    }

    private class BuildRequest(
        val sky: Sky,
        val state: SkyState,
        val fingerprint: Long,
        val generation: Long,
    )

    private class CompletedBuild(
        val buffer: PcDynamicCubemap.Level0CubemapBuffer,
        val fingerprint: Long,
        val generation: Long,
    )

    /** The cubemap GL texture id feeding the water binds, or null while unavailable. */
    var reflections: Int? = null
        private set

    /** True once a cubemap is installed (the trunk's `installed`). */
    val installed: Boolean get() = reflections != null

    /** Cubemap rebuilds since creation (the trunk's `WorldStats.reflectionsRebuilds`). */
    var rebuilds: Int = 0
        private set

    /** Total number of background sky evaluations actually executed (diagnostics / tests). */
    internal var workerEvaluations: Int = 0
        private set

    /** Total number of direct staging buffers allocated by this manager's pool (diagnostics / tests). */
    internal var allocatedStagingBuffers: Int = 0
        private set

    /** The replaced cubemap id, awaiting [destroyRetired] once consumers rebound. */
    private var retiredTextureId: Int? = null

    private var lastFingerprint: Long? = null
    private var formatChecked = false
    private var formatSupported = false
    private var lastAttemptNs = -1L

    private val stateLock = ReentrantLock()
    private val stateChanged = stateLock.newCondition()
    private var generation: Long = 0L
    private var pendingRequest: BuildRequest? = null
    private var inFlightFingerprint: Long? = null
    private var workerScheduled: Boolean = false
    private var readyBuild: CompletedBuild? = null
    private val freeBuffers = ArrayDeque<PcDynamicCubemap.Level0CubemapBuffer>(MAX_POOLED_BUFFERS)

    /**
     * Non-blocking reflections sync for the OpenGL render thread.
     *
     * - When [hasActiveConsumer] is false, skips cubemap generation completely
     *   and returns false so unbound scenes do no work.
     * - Polls and installs any completed background cubemap buffer (issuing 6
     *   level-0 uploads + GPU mipmaps) without being blocked by the 1 s sync
     *   throttle.
     * - Schedules at most one latest-only background build when the 1 s
     *   throttle and quantized fingerprint gates trip.
     *
     * Returns true when a fresh cubemap texture id was installed on this call;
     * never blocks on sky generation and never throws.
     */
    fun update(
        env: EnvSample,
        nowNs: Long,
        gl: PcCubemapGl,
        hasActiveConsumer: Boolean = true,
    ): Boolean {
        if (!hasActiveConsumer) return false

        // 1. Install any completed background build first (never blocked by SYNC_INTERVAL_NS).
        val installedBefore = installReadyBuild(gl)

        // 2. Check throttle, format support, and quantized fingerprint before scheduling.
        if (lastAttemptNs >= 0L && nowNs - lastAttemptNs < SYNC_INTERVAL_NS) {
            return installedBefore
        }
        lastAttemptNs = nowNs
        val fp = fingerprint(env)
        if (fp == lastFingerprint) return installedBefore
        if (!formatChecked) {
            formatSupported = gl.supportsR11F_G11F_B10F()
            formatChecked = true
        }
        if (!formatSupported) return installedBefore

        scheduleBuild(env.sky, env.state, fp)

        // 3. Non-blocking check in case an injected inline test executor completed immediately.
        return installedBefore || installReadyBuild(gl)
    }

    private fun scheduleBuild(sky: Sky, state: SkyState, fp: Long) {
        val shouldDispatch: Boolean = stateLock.withLock {
            if (fp == inFlightFingerprint && pendingRequest == null) {
                return
            }
            pendingRequest = BuildRequest(sky, state, fp, generation)
            if (!workerScheduled) {
                workerScheduled = true
                true
            } else {
                false
            }
        }
        if (shouldDispatch) {
            try {
                worker.execute(::runWorkerLoop)
            } catch (t: Throwable) {
                stateLock.withLock {
                    workerScheduled = false
                    pendingRequest = null
                    inFlightFingerprint = null
                    stateChanged.signalAll()
                }
            }
        }
    }

    private fun runWorkerLoop() {
        val dirScratch = DoubleArray(3)
        try {
            while (true) {
                var req: BuildRequest? = null
                var buf: PcDynamicCubemap.Level0CubemapBuffer? = null
                val done = stateLock.withLock {
                    val next = pendingRequest
                    if (next == null) {
                        workerScheduled = false
                        inFlightFingerprint = null
                        stateChanged.signalAll()
                        true
                    } else {
                        pendingRequest = null
                        if (next.generation == generation) {
                            req = next
                            inFlightFingerprint = next.fingerprint
                            buf = if (freeBuffers.isNotEmpty()) {
                                freeBuffers.removeFirst()
                            } else {
                                allocatedStagingBuffers++
                                PcDynamicCubemap.Level0CubemapBuffer(cubemapSize)
                            }
                        }
                        false
                    }
                }
                if (done) return
                val activeReq = req ?: continue
                val activeBuf = buf ?: continue
                val succeeded = try {
                    PcDynamicCubemap.generateLevel0Packed(activeReq.sky, activeReq.state, activeBuf, dirScratch)
                    true
                } catch (t: Throwable) {
                    false
                }
                stateLock.withLock {
                    workerEvaluations++
                    if (!succeeded || activeReq.generation != generation) {
                        returnBufferLocked(activeBuf)
                    } else {
                        readyBuild?.let { returnBufferLocked(it.buffer) }
                        readyBuild = CompletedBuild(activeBuf, activeReq.fingerprint, activeReq.generation)
                    }
                    if (pendingRequest == null) {
                        inFlightFingerprint = null
                    }
                    stateChanged.signalAll()
                }
            }
        } catch (t: Throwable) {
            stateLock.withLock {
                workerScheduled = false
                pendingRequest = null
                inFlightFingerprint = null
                stateChanged.signalAll()
            }
        }
    }

    private fun installReadyBuild(gl: PcCubemapGl): Boolean {
        val completed: CompletedBuild = stateLock.withLock {
            val candidate = readyBuild
            readyBuild = null
            if (candidate != null && candidate.generation != generation) {
                returnBufferLocked(candidate.buffer)
                null
            } else {
                candidate
            }
        } ?: return false

        val newId = try {
            gl.createCubemap(completed.buffer)
        } catch (t: Throwable) {
            null
        } finally {
            stateLock.withLock {
                returnBufferLocked(completed.buffer)
            }
        }
        if (newId == null) return false

        // Install: point consumers at the new id first (the SceneRenderer
        // syncs run next, in the same frame), then retire the old id —
        // never delete it before the consumers have rebound. The previously
        // retired id is now safe to free (consumers had a whole sync).
        val oldId = reflections
        reflections = newId
        retiredTextureId?.let { gl.deleteTexture(it) }
        retiredTextureId = oldId
        lastFingerprint = completed.fingerprint
        rebuilds++
        return true
    }

    private fun returnBufferLocked(buf: PcDynamicCubemap.Level0CubemapBuffer) {
        if (freeBuffers.size < MAX_POOLED_BUFFERS) {
            freeBuffers.addLast(buf)
        }
    }

    private fun invalidateInFlight() {
        stateLock.withLock {
            generation++
            pendingRequest = null
            inFlightFingerprint = null
            readyBuild?.let { returnBufferLocked(it.buffer) }
            readyBuild = null
            stateChanged.signalAll()
        }
    }

    /**
     * Waits until the background worker has no pending or in-flight work.
     * Used only by headless tests in `SelfTest.kt` to drive async builds
     * deterministically without arbitrary sleeps.
     */
    internal fun awaitIdleForTest(timeoutMs: Long = 5_000L): Boolean {
        var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        stateLock.withLock {
            while (workerScheduled || pendingRequest != null) {
                if (remainingNanos <= 0L) return false
                try {
                    remainingNanos = stateChanged.awaitNanos(remainingNanos)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return true
        }
    }

    /** Destroys a replaced reflections cubemap once all consumers have rebound. */
    fun destroyRetired(gl: PcCubemapGl) {
        retiredTextureId?.let { gl.deleteTexture(it) }
        retiredTextureId = null
    }

    /**
     * Flag-off path (design §6 "Dynamic sky lighting"): tears the cubemap
     * and its retired predecessor down, invalidates any in-flight worker job,
     * and resets the fingerprint so the next [update] after the flag comes
     * back on rebuilds from scratch.
     * The flat colour needs no object on the bridge (D93-5) — `frame()`'s
     * `glClearColor(horizon)` IS the flat skybox.
     */
    fun uninstall(gl: PcCubemapGl) {
        invalidateInFlight()
        reflections?.let { gl.deleteTexture(it) }
        reflections = null
        destroyRetired(gl)
        lastFingerprint = null
        lastAttemptNs = -1L
    }

    /**
     * Teardown: invalidates any in-flight worker job, destroys the cubemap
     * and its retired predecessor, and resets the fingerprint. No renderer
     * destroy hook calls this today (C93-3 — `disposeCanvas` is guarded
     * post-6.0.1); GL textures die with their context on window close.
     */
    fun destroy(gl: PcCubemapGl) {
        invalidateInFlight()
        reflections?.let { gl.deleteTexture(it) }
        reflections = null
        destroyRetired(gl)
        lastFingerprint = null
        lastAttemptNs = -1L
    }

    /**
     * The GL context was rebuilt (`SceneRenderer.init()`): the old texture
     * ids belong to the dead context, so invalidate any in-flight worker job
     * and forget them WITHOUT GL calls (D93-6) and reset the fingerprint so
     * the next [update] rebuilds from scratch.
     */
    fun onContextRebuilt() {
        invalidateInFlight()
        reflections = null
        retiredTextureId = null
        lastFingerprint = null
        lastAttemptNs = -1L
    }
}
