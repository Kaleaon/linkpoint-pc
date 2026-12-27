package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.mute.MuteType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraState
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.SculptFetcher
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.awt.AWTGLCanvas
import org.lwjgl.opengl.awt.GLData
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBoxMenuItem
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Abstraction over OpenGL pixel-pack-buffer and synchronous readback calls so
 * [PcSnapshotReadback] can be verified headlessly in [SelfTest] without a GL context.
 */
internal interface PcSnapshotGlOps {
    fun isPboSupported(): Boolean
    fun genBuffer(): Int
    fun deleteBuffer(bufferId: Int)
    fun bindPixelPackBuffer(bufferId: Int)
    fun allocatePixelPackBuffer(byteCount: Int)
    fun setPackAlignmentOne()
    fun readPixelsAsyncToBoundPbo(width: Int, height: Int)
    fun mapBoundPboReadOnly(): ByteBuffer?
    fun unmapBoundPbo(): Boolean
    fun readPixelsSync(width: Int, height: Int, dst: ByteBuffer)
}

internal object LwjglSnapshotGlOps : PcSnapshotGlOps {
    override fun isPboSupported(): Boolean =
        runCatching { GL.getCapabilities().OpenGL21 }.getOrDefault(false)

    override fun genBuffer(): Int = GL15.glGenBuffers()

    override fun deleteBuffer(bufferId: Int) {
        GL15.glDeleteBuffers(bufferId)
    }

    override fun bindPixelPackBuffer(bufferId: Int) {
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, bufferId)
    }

    override fun allocatePixelPackBuffer(byteCount: Int) {
        GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, byteCount.toLong(), GL15.GL_STREAM_READ)
    }

    override fun setPackAlignmentOne() {
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1)
    }

    override fun readPixelsAsyncToBoundPbo(width: Int, height: Int) {
        GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L)
    }

    override fun mapBoundPboReadOnly(): ByteBuffer? =
        GL15.glMapBuffer(GL21.GL_PIXEL_PACK_BUFFER, GL15.GL_READ_ONLY)

    override fun unmapBoundPbo(): Boolean =
        GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER)

    override fun readPixelsSync(width: Int, height: Int, dst: ByteBuffer) {
        GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, dst)
    }
}

/**
 * Asynchronous OpenGL Pixel Pack Buffer (`GL_PIXEL_PACK_BUFFER`) snapshot readback controller.
 *
 * Initiates a non-blocking DMA transfer on frame N and maps/copies the pixel buffer on
 * frame N+1 before any viewport resize affects the PBO allocation. Falls back cleanly to
 * synchronous `GL11.glReadPixels` using a reusable direct [ByteBuffer] when PBOs are
 * unavailable, mapping fails, or the canvas is stopping.
 */
internal class PcSnapshotReadback(
    private val gl: PcSnapshotGlOps = LwjglSnapshotGlOps,
) {
    internal class InFlightCapture(
        val width: Int,
        val height: Int,
        val byteCount: Int,
        val includeHud: Boolean,
        val onResult: (Result<PcCapturedSnapshot>) -> Unit,
    )

    var pboId: Int = 0
        private set
    var pboCapacityBytes: Int = 0
        private set
    var pboFallbackActive: Boolean = false
        private set
    internal var syncReadBuffer: ByteBuffer? = null
        private set
    private var inFlight: InFlightCapture? = null

    val hasInFlightCapture: Boolean
        get() = inFlight != null

    /** Forget stale GL handles when a new context is created without calling `glDeleteBuffers`. */
    fun onContextCreated() {
        val stale = inFlight
        inFlight = null
        pboId = 0
        pboCapacityBytes = 0
        pboFallbackActive = false
        stale?.onResult(Result.failure(IllegalStateException("OpenGL context recreated during snapshot readback.")))
    }

    /**
     * Complete an in-flight PBO readback initiated on the previous frame (N -> N+1).
     * Returns the failed [InFlightCapture] only when PBO mapping failed so the caller
     * can retry synchronously on the current frame; otherwise returns `null`.
     */
    fun completeInFlightIfAny(): InFlightCapture? {
        val pending = inFlight ?: return null
        inFlight = null
        if (pboId == 0) {
            pboFallbackActive = true
            return pending
        }
        return try {
            gl.bindPixelPackBuffer(pboId)
            val mapped = try {
                gl.mapBoundPboReadOnly()
            } catch (_: Throwable) {
                null
            }
            if (mapped != null && mapped.remaining() >= pending.byteCount) {
                val bytes = ByteArray(pending.byteCount)
                mapped.get(bytes)
                runCatching { gl.unmapBoundPbo() }
                pending.onResult(
                    Result.success(
                        PcCapturedSnapshot(
                            rgbaBottomUp = bytes,
                            width = pending.width,
                            height = pending.height,
                            includeHud = pending.includeHud,
                        ),
                    ),
                )
                null
            } else {
                if (mapped != null) {
                    runCatching { gl.unmapBoundPbo() }
                }
                pboFallbackActive = true
                pending
            }
        } catch (_: Throwable) {
            pboFallbackActive = true
            pending
        } finally {
            runCatching { gl.bindPixelPackBuffer(0) }
        }
    }

    /**
     * Initiate a snapshot capture for the just-rendered [width] x [height] frame.
     * Uses asynchronous PBO transfer when supported and not [stopping]; otherwise falls back
     * immediately to synchronous `glReadPixels` using a reusable direct [ByteBuffer].
     */
    fun captureFrame(
        width: Int,
        height: Int,
        includeHud: Boolean,
        stopping: Boolean,
        onResult: (Result<PcCapturedSnapshot>) -> Unit,
    ) {
        val byteCount = width * height * 4
        if (!stopping && !pboFallbackActive && gl.isPboSupported()) {
            val startedAsync = try {
                if (pboId == 0) {
                    pboId = gl.genBuffer()
                }
                if (pboId == 0) {
                    pboFallbackActive = true
                    false
                } else {
                    gl.bindPixelPackBuffer(pboId)
                    try {
                        if (pboCapacityBytes != byteCount) {
                            gl.allocatePixelPackBuffer(byteCount)
                            pboCapacityBytes = byteCount
                        }
                        gl.setPackAlignmentOne()
                        gl.readPixelsAsyncToBoundPbo(width, height)
                    } finally {
                        gl.bindPixelPackBuffer(0)
                    }
                    inFlight = InFlightCapture(
                        width = width,
                        height = height,
                        byteCount = byteCount,
                        includeHud = includeHud,
                        onResult = onResult,
                    )
                    true
                }
            } catch (_: Throwable) {
                pboFallbackActive = true
                false
            }
            if (startedAsync) return
        }
        captureSync(width, height, byteCount, includeHud, onResult)
    }

    private fun captureSync(
        width: Int,
        height: Int,
        byteCount: Int,
        includeHud: Boolean,
        onResult: (Result<PcCapturedSnapshot>) -> Unit,
    ) {
        val capture = runCatching {
            val existing = syncReadBuffer
            val buf = if (existing != null && existing.capacity() >= byteCount) {
                existing.clear()
                existing.limit(byteCount)
                existing
            } else {
                BufferUtils.createByteBuffer(byteCount).also { syncReadBuffer = it }
            }
            gl.setPackAlignmentOne()
            gl.readPixelsSync(width, height, buf)
            val bytes = ByteArray(byteCount)
            buf.position(0)
            buf.get(bytes)
            PcCapturedSnapshot(
                rgbaBottomUp = bytes,
                width = width,
                height = height,
                includeHud = includeHud,
            )
        }
        onResult(capture)
    }

    /**
     * Release the OpenGL PBO handle and complete/fail any in-flight capture.
     * MUST only be called while the GL context is current.
     */
    fun releaseGlResources() {
        val retry = completeInFlightIfAny()
        retry?.onResult(Result.failure(IllegalStateException("3D canvas disposed before snapshot readback completed.")))
        if (pboId != 0) {
            runCatching { gl.deleteBuffer(pboId) }
            pboId = 0
        }
        pboCapacityBytes = 0
        syncReadBuffer = null
    }
}

/**
 * Run [block] at most once, ever; later calls do nothing and return
 * false. Thread-safe. Used to make the GL canvas's native dispose
 * exactly-once (see the canvas below).
 */
internal class OnceOnly {
    private val done = java.util.concurrent.atomic.AtomicBoolean(false)

    fun run(block: () -> Unit): Boolean {
        if (!done.compareAndSet(false, true)) return false
        block()
        return true
    }
}

/**
 * Sleep for [ms]; returns false when the sleep was interrupted. The
 * render thread's stop signal IS an interrupt (see [View3DPanel.stop]),
 * so interruption is the normal exit path, never an error — before
 * 6.0.1 the loop's bare `Thread.sleep` calls let the
 * InterruptedException escape to the uncaught handler, where it logged
 * as an ERROR on every logout.
 */
internal fun sleepUnlessStopped(ms: Long): Boolean =
    try {
        Thread.sleep(ms)
        true
    } catch (e: InterruptedException) {
        false
    }

/**
 * Compute how many milliseconds the render thread should sleep at the end of a
 * frame to meet its pacing deadline.
 *
 * - When [batterySaverEnabled] is true, target [PcRenderOptimization.BATTERY_SAVER_FRAME_INTERVAL_NS]
 *   (30 FPS) minus [PcRenderOptimization.BATTERY_SAVER_FRAME_TOLERANCE_NS].
 * - When [vsyncEnabled] is true and battery saver is off, return `0L` so hardware
 *   VSync (`swapInterval = 1`) paces the loop at the display refresh rate without
 *   an artificial post-swap sleep that halves 60 Hz frame rates to 30 FPS.
 * - When [vsyncEnabled] is false, sleep only for the remaining frame budget
 *   toward [targetFps].
 */
internal fun computeFramePaceSleepMs(
    elapsedNs: Long,
    vsyncEnabled: Boolean,
    batterySaverEnabled: Boolean,
    targetFps: Float = 60f,
): Long {
    if (batterySaverEnabled) {
        val remainingNs = PcRenderOptimization.BATTERY_SAVER_FRAME_INTERVAL_NS -
            PcRenderOptimization.BATTERY_SAVER_FRAME_TOLERANCE_NS -
            elapsedNs.coerceAtLeast(0L)
        return if (remainingNs > 0L) (remainingNs / 1_000_000L).coerceAtLeast(1L) else 0L
    }
    if (vsyncEnabled) return 0L
    val fps = targetFps.coerceIn(1f, 240f)
    val budgetNs = (1_000_000_000.0 / fps.toDouble()).toLong()
    val remainingNs = budgetNs - elapsedNs.coerceAtLeast(0L)
    return if (remainingNs >= 1_000_000L) remainingNs / 1_000_000L else 0L
}

/**
 * Whether the GL canvas's native drawing surface may be freed at all.
 * Pure decision, covered by --selftest.
 *
 * Joe's hs_err_pid18096.log (Nov 30, 2026, 6.0.2-era build): logout on
 * a machine where the 3D view never rendered called disposeCanvas on a
 * canvas whose JAWT drawing surface was never validly created, and
 * JAWT_FreeDrawingSurface segfaulted natively (EXCEPTION_ACCESS_
 * VIOLATION in awt.dll) — an access violation is not a Java exception,
 * so the 6.0.1 OnceOnly + runCatching guard could not catch it and the
 * whole JVM died with no log line. The rule that follows from that:
 * free the surface ONLY when a surface is known to have been created
 * (initGL ran / a frame rendered) AND the canvas is still displayable;
 * in every other state nothing native was allocated, so skipping the
 * free loses nothing and can never crash.
 */
internal fun shouldFreeGlSurface(surfaceCreated: Boolean, displayable: Boolean): Boolean =
    surfaceCreated && displayable

/**
 * Off-EDT world picking coordinator with monotonic request sequence IDs.
 *
 * Each submitted pick increments [latestSeq]; older in-flight picks are skipped
 * before execution (if still queued) and discarded before EDT delivery so rapid
 * consecutive clicks or viewport teardown never apply stale pick results.
 */
internal class PcAsyncPickCoordinator(
    private val executor: Executor = defaultExecutor(),
    private val ownsExecutor: Boolean = false,
    private val deliverOnEdt: (Runnable) -> Unit = { SwingUtilities.invokeLater(it) },
) {
    private val latestSeq = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    val currentSequence: Long get() = latestSeq.get()

    fun submit(
        pickTask: () -> PcPickHit?,
        onResult: (PcPickHit?) -> Unit,
    ): Long {
        val seq = latestSeq.incrementAndGet()
        if (closed.get()) return seq
        runCatching {
            executor.execute {
                if (closed.get() || latestSeq.get() != seq) return@execute
                val hit = runCatching { pickTask() }.getOrNull()
                if (closed.get() || latestSeq.get() != seq) return@execute
                deliverOnEdt(
                    Runnable {
                        if (!closed.get() && latestSeq.get() == seq) {
                            onResult(hit)
                        }
                    },
                )
            }
        }
        return seq
    }

    /** Invalidate all currently in-flight pick requests without shutting down the worker. */
    fun cancelPending(): Long = latestSeq.incrementAndGet()

    /** Permanently close this coordinator, discarding in-flight picks and shutting down any owned executor. */
    fun close() {
        closed.set(true)
        latestSeq.incrementAndGet()
        if (ownsExecutor) {
            (executor as? ExecutorService)?.shutdownNow()
        }
    }

    companion object {
        fun createOwned(): PcAsyncPickCoordinator = PcAsyncPickCoordinator(
            executor = defaultExecutor(),
            ownsExecutor = true,
        )

        private fun defaultExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "linkpoint-3d-picker").apply { isDaemon = true }
        }
    }
}

/**
 * Lock-free dirty-checking gate for RLVa vision-sphere overlay updates posted
 * from the 60 FPS render loop to the Swing EDT.
 */
internal class PcRlvaOverlayDispatchGate {
    @Volatile
    private var lastState: PcRlvaVisionSphereState? = null

    @Volatile
    private var lastQuantizedDistanceCm: Int = Int.MIN_VALUE

    @Volatile
    private var lastVisible: Boolean = false

    fun shouldDispatch(
        state: PcRlvaVisionSphereState,
        cameraDistanceMeters: Float,
        currentlyVisible: Boolean,
    ): Boolean {
        val targetVisible = state.active
        val quantizedDist = if (targetVisible) quantizeRlvaCameraDistanceCm(cameraDistanceMeters) else 0
        val prev = lastState
        if (prev == null) {
            lastState = state
            lastQuantizedDistanceCm = quantizedDist
            lastVisible = targetVisible
            return targetVisible || currentlyVisible
        }
        if (!targetVisible && !currentlyVisible && !prev.active && !lastVisible) {
            return false
        }
        if (state == prev &&
            quantizedDist == lastQuantizedDistanceCm &&
            currentlyVisible == targetVisible &&
            lastVisible == targetVisible
        ) {
            return false
        }
        lastState = state
        lastQuantizedDistanceCm = quantizedDist
        lastVisible = targetVisible
        return true
    }

    fun reset() {
        lastState = null
        lastQuantizedDistanceCm = Int.MIN_VALUE
        lastVisible = false
    }
}

/**
 * Bounded tracking and visible-fetch gating for predictive texture preloading.
 *
 * - Caps pending predictive IDs (default 512) with LRU eviction so memory never
 *   grows unbounded across teleports or long sessions.
 * - Tracks pending visible texture requests and gates predictive fetches so
 *   off-screen preloads never starve visible in-frustum textures in the 2-slot
 *   [TextureFetcher] (`TEXTURE_GATE_SLOTS = 2`), allowing at most
 *   [maxInFlightPredictive] (default 1) in-flight predictive fetch when no
 *   visible texture fetches are pending.
 * - Counts decoded mips incrementally via [AtomicLong] over only pending IDs
 *   instead of copying and scanning all historical texture IDs on every tick.
 */
internal class PcPredictivePreloadTracker(
    private val maxPendingEntries: Int = MAX_PENDING_PRELOAD_ENTRIES,
    private val maxInFlightPredictive: Int = MAX_IN_FLIGHT_PREDICTIVE_FETCHES,
) {
    private val lock = Any()
    private val inFlightPredictive = LinkedHashSet<Uuid>()
    private val pendingPredictive = object : LinkedHashMap<Uuid, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uuid, Unit>?): Boolean {
            if (size > maxPendingEntries) {
                eldest?.key?.let { inFlightPredictive.remove(it) }
                return true
            }
            return false
        }
    }
    private val pendingVisible = object : LinkedHashMap<Uuid, Unit>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uuid, Unit>?): Boolean =
            size > maxPendingEntries
    }
    private val decodedCount = AtomicLong(0L)

    val pendingPredictiveSize: Int
        get() = synchronized(lock) { pendingPredictive.size }

    val inFlightPredictiveSize: Int
        get() = synchronized(lock) { inFlightPredictive.size }

    val pendingVisibleSize: Int
        get() = synchronized(lock) { pendingVisible.size }

    val totalDecodedCount: Long
        get() = decodedCount.get()

    fun markVisibleRequested(id: Uuid) {
        synchronized(lock) {
            pendingVisible[id] = Unit
        }
    }

    fun markVisibleCompleted(id: Uuid) {
        synchronized(lock) {
            pendingVisible.remove(id)
            inFlightPredictive.remove(id)
            if (pendingPredictive.remove(id) != null) {
                decodedCount.incrementAndGet()
            }
        }
    }

    fun isPendingPredictive(id: Uuid): Boolean =
        synchronized(lock) { pendingPredictive.containsKey(id) }

    fun recordPendingPredictive(id: Uuid) {
        synchronized(lock) {
            pendingPredictive[id] = Unit
        }
    }

    fun tryRequestPredictive(
        id: Uuid,
        isDecoded: (Uuid) -> Boolean,
        isFailed: (Uuid) -> Boolean = { false },
        requestFetch: (Uuid) -> Boolean,
    ): Boolean {
        val visibleSnapshot: List<Uuid>
        val inFlightSnapshot: List<Uuid>
        synchronized(lock) {
            visibleSnapshot = if (pendingVisible.isEmpty()) emptyList() else pendingVisible.keys.toList()
            inFlightSnapshot = if (inFlightPredictive.isEmpty()) emptyList() else inFlightPredictive.toList()
        }
        if (visibleSnapshot.isNotEmpty()) {
            val completedVisible = ArrayList<Uuid>()
            for (vid in visibleSnapshot) {
                if (isDecoded(vid) || isFailed(vid)) completedVisible += vid
            }
            if (completedVisible.isNotEmpty()) {
                synchronized(lock) {
                    for (vid in completedVisible) pendingVisible.remove(vid)
                }
            }
        }
        if (inFlightSnapshot.isNotEmpty()) {
            val decodedInFlight = ArrayList<Uuid>()
            val failedInFlight = ArrayList<Uuid>()
            for (pid in inFlightSnapshot) {
                if (isDecoded(pid)) decodedInFlight += pid
                else if (isFailed(pid)) failedInFlight += pid
            }
            if (decodedInFlight.isNotEmpty() || failedInFlight.isNotEmpty()) {
                synchronized(lock) {
                    for (pid in decodedInFlight) {
                        inFlightPredictive.remove(pid)
                        if (pendingPredictive.remove(pid) != null) {
                            decodedCount.incrementAndGet()
                        }
                    }
                    for (pid in failedInFlight) {
                        inFlightPredictive.remove(pid)
                        pendingPredictive.remove(pid)
                    }
                }
            }
        }
        val canQueue = synchronized(lock) {
            pendingVisible.isEmpty() &&
                inFlightPredictive.size < maxInFlightPredictive &&
                !pendingPredictive.containsKey(id)
        }
        if (!canQueue) return false
        val queued = requestFetch(id)
        if (!queued) return false
        synchronized(lock) {
            pendingPredictive[id] = Unit
            inFlightPredictive.add(id)
        }
        return true
    }

    fun refreshDecodedCount(
        isDecoded: (Uuid) -> Boolean,
        isFailed: (Uuid) -> Boolean = { false },
    ): Long {
        val snapshot = synchronized(lock) {
            if (pendingPredictive.isEmpty()) emptyList() else pendingPredictive.keys.toList()
        }
        if (snapshot.isEmpty()) return decodedCount.get()
        val decodedNow = ArrayList<Uuid>()
        val failedNow = ArrayList<Uuid>()
        for (id in snapshot) {
            if (isDecoded(id)) decodedNow += id
            else if (isFailed(id)) failedNow += id
        }
        if (decodedNow.isNotEmpty() || failedNow.isNotEmpty()) {
            synchronized(lock) {
                for (id in decodedNow) {
                    inFlightPredictive.remove(id)
                    if (pendingPredictive.remove(id) != null) {
                        decodedCount.incrementAndGet()
                    }
                }
                for (id in failedNow) {
                    inFlightPredictive.remove(id)
                    pendingPredictive.remove(id)
                }
            }
        }
        return decodedCount.get()
    }

    fun reset() {
        synchronized(lock) {
            pendingPredictive.clear()
            inFlightPredictive.clear()
            pendingVisible.clear()
        }
        decodedCount.set(0L)
    }

    companion object {
        const val MAX_PENDING_PRELOAD_ENTRIES: Int = 512
        const val MAX_IN_FLIGHT_PREDICTIVE_FETCHES: Int = 1
    }
}

/**
 * Pure helper behind [View3DPanel.applyRenderSettings]: applies renderer settings
 * and propagates `predictiveTexturePreloading` to the preloader toggle.
 */
internal fun applyView3DRenderSettings(
    renderer: SceneRenderer,
    setPreloadEnabled: (Boolean) -> Unit,
    settings: PcRenderOptimization.PcRenderSettings,
) {
    renderer.applyRenderSettings(settings)
    setPreloadEnabled(settings.predictiveTexturePreloading)
}

private fun Uuid.toJavaUuid(): UUID = UUID(mostSignificantBits, leastSignificantBits)
private fun UUID.toCoreUuid(): Uuid = Uuid(mostSignificantBits, leastSignificantBits)

/**
 * The Milestone-3 "3D view" tab: an LWJGL OpenGL canvas embedded in the
 * session window, fed by the core's scene store, heightmap and asset
 * fetchers. Rendering runs on its own thread, never on the Swing EDT.
 *
 * Controls: left-drag orbits, right-drag (or Shift+drag) pans, the wheel
 * zooms, and WASD / arrow keys move across the ground (R/F or PgUp/PgDn go
 * up and down) once the view has keyboard focus — click it first.
 */
class View3DPanel(
    private val session: ViewerSession,
    http: Http,
    private val scope: CoroutineScope,
    /**
     * Object-media playback (design §6, Phase 5, mirror cycle 67): the
     * session's impl registry + frame queue, drained once per frame by
     * the renderer. Null when the window was built without media — the
     * 3D view then draws every face diffuse-only, exactly as before.
     */
    mediaPlayback: MediaPlaybackSession? = null,
    environmentOverride: ((Double) -> EnvSample?)? = null,
    sharedTextureFetcher: TextureFetcher? = null,
    textureHttp: Http = http,
    sculptHttp: Http = http,
    meshDiskCache: PcDiskByteCache? = null,
    private val selectionModel: PcObjectSelectionModel = PcObjectSelectionModel(),
    var onEditObject: ((Long) -> Unit)? = null,
    var onBuyObject: ((Long, Uuid?) -> Unit)? = null,
) : JPanel(BorderLayout()) {

    private val textureFetcher =
        sharedTextureFetcher ?: TextureFetcher(textureHttp, scope, { session.capabilities.value["GetTexture"] })
    private val mipPrefetcher =
        PcMipTexturePrefetcher(textureHttp, scope, { session.capabilities.value["GetTexture"] })
    // Mesh LOD (design §6, mirror cycle 13): the bridge-side
    // MeshLodFetcher replaces the base MeshFetcher here — the base
    // snapshot predates the LOD landing and its fetcher has no per-LOD
    // peek, so the panel feeds the renderer the LOD-aware one (see
    // MeshLodFetcher.kt; it deletes when the base lands its own).
    private val meshFetcher = MeshLodFetcher(
        http = http,
        scope = scope,
        capability = { session.capabilities.value["GetMesh2"] ?: session.capabilities.value["GetMesh"] },
        diskCache = meshDiskCache,
    )
    private val sculptFetcher = SculptFetcher(sculptHttp, scope, { session.capabilities.value["GetTexture"] })
    private val sculptGeometryWorker = SculptGeometryWorker(sculptFetcher, scope)

    val camera = OrbitCamera()

    private val statusLabel = JLabel(PcStrings.desktop("3D view — waiting for the region…"))
    /**
     * MESH LOD debug overlay (design §6, mirror cycle 14): the histogram
     * strip + the "No selection" line, polled from the renderer's
     * published histogram at 1 Hz (spec §4.3, D1 rule). Hidden until the
     * Settings LOD section turns it on (default off); the per-object
     * card is specified-not-shipped — no selection surface exists yet
     * (G-LOD-4, O-LOD-UI-3) — so the second line always reads "No
     * selection" this cycle. The label shows the renderer's resolved
     * details and never recomputes them (K-LOD-3).
     */
    private val lodDebugLabel = JLabel().apply { isVisible = false }
    @Volatile private var showLodDebug = false
    private var lastLodPollMs = 0L
    // Compact render-stats HUD (PcRenderStatsHud.kt): visible only when
    // resolvePcRenderStatsOverlay(perfMonitorVisible, showRenderStats) == COMPACT_STRIP.
    private val renderStatsStripLabel = JLabel("").apply {
        name = PC_WORLD_RENDER_STATS_OVERLAY_ID
        isVisible = false
    }
    @Volatile private var showRenderStats: Boolean = PC_SHOW_RENDER_STATS_DEFAULT
    @Volatile private var perfMonitorVisible: Boolean = false
    var onToggleRenderStats: (() -> Unit)? = null

    // Camera rig coupling (PcCameraRigCoupling.kt): mode, locked yaw offset,
    // and avatar heading dispatch tracking.
    @Volatile var cameraMode: PcCameraMode = PcCameraMode.ORBIT
        private set
    @Volatile private var lockedYawOffset: Float = 0f
    private var lastDispatchedAvatarYaw: Float = 0f
    private var cameraTurnPulseActive: Boolean = false
    private var lastCameraMoveDispatchMs: Long = 0L
    private val cameraModeButton = JButton("Cam: ${PcCameraMode.ORBIT.label}")
    private val cameraPresetCombo = PcAccessibleControls.accessibleComboBox(
        "Camera snap preset",
        PcCameraSnapPreset.entries.map { it.label }.toTypedArray(),
    )
    private val cameraPresetApplyButton = JButton(PcStrings.desktop("Snap"))

    // Predictive texture preloader (PcPredictiveTexturePreloader.kt): dispatched
    // off the render thread with single-flight guard, visible-fetch gating, and
    // bounded LRU tracking.
    private val texturePreloader = PcPredictiveTexturePreloader()
    private val preloadTracker = PcPredictivePreloadTracker()
    private val preloadInFlight = AtomicBoolean(false)
    private val preloadGeneration = AtomicLong(0L)
    @Volatile private var preloadJob: Job? = null
    private var lastPreloadRegionHandle: Long? = null

    private val followButton = JButton(PcStrings.desktop("Go to my avatar"))
    private val resetButton = JButton(PcStrings.desktop("Reset view"))

    /**
     * Client-side Animation Overrider chip (mirror cycle 339 — D261
     * as landed on Android in a60b1d1c; Android's `world_ao_chip`,
     * WorldScreen :1157–1169, label "AO" / "AO · <slot>"). Tapping it
     * raises the AO panel (Main wires [onAoChipClick]); the label is
     * pushed from the host runtime via [setAoChipLabel]. A toolbar
     * button, not a drawer — the bridge has no drawer model; the AO
     * panel is a tab (Main) and this chip is its entry point.
     */
    private val aoChipButton = JButton("AO")
    var onAoChipClick: (() -> Unit)? = null
    /** Called when the resident clicks a MOAP prim or chooses "Open Shared Media" from the context menu. */
    var onOpenSharedMedia: ((Uuid, Int) -> Unit)? = null
    /** Predicate checked on click/context menu to know whether [Uuid] carries Shared Media entries. */
    var hasSharedMedia: ((Uuid) -> Boolean)? = null

    /**
     * Voice chip (mirror cycle 347, W5 — Android's essentials row,
     * first chip). Tapping it raises the Voice panel (Main wires
     * [onVoiceChipClick]); a toolbar button, not a drawer — the
     * Voice panel is a tab (Main), like the AO and Quick chips.
     */
    private val voiceChipButton = JButton(PcStrings.desktop("Voice"))
    var onVoiceChipClick: (() -> Unit)? = null

    /**
     * Tools chip (mirror cycle 347, W5 — Android's
     * `world_tools_menu_chip`). Tapping it opens the TOOLS_MENU
     * ("World Tools", [PcWorldToolsMenu]) as a popup menu anchored
     * at the chip — the bridge has no drawer model, so the menu is
     * the drawer translation; each entry raises its tab through
     * [onToolsMenuEntry] (Main). Disabled entries are shown with
     * their reason, never hidden silently.
     */
    private val toolsChipButton = JButton(PcStrings.desktop("Tools"))
    var onToolsMenuEntry: ((PcToolsMenuEntry) -> Unit)? = null

    /**
     * Cam toggle (mirror cycle 347, W7 — Android's
     * `world_cam_controls_toggle`). Tapping it expands or collapses
     * the camera cluster strip ([camStrip]) below the toolbar;
     * closing Cam hides the hover popover (enforced in
     * [PcCamClusterState], not here). The toggle lives in the
     * essentials row; the strip is the bridge's bottom-end cluster.
     */
    private val camToggleButton = JButton(PcStrings.shell("world_world_cam"))
    private var camState = PcCamClusterState()

    /**
     * Movement-pad style toggle (mirror cycle 347, W6 — Android's
     * corner toggle, `world_movement_style_toggle`). Tapping it
     * swaps DPAD ↔ JOYSTICK through [onMovementStyleToggle] (Main
     * persists the style and calls [applyMovementSettings], which
     * resets the joystick state to NEUTRAL on EVERY style change —
     * the cycle-346 §10.5 stale-stick fix). The label always shows
     * the CURRENT style, so the toggle reads as what the pad is,
     * not what it will become.
     */
    private val movementStyleToggleButton = JButton(PcStrings.desktop("Pad: D-Pad"))
    var onMovementStyleToggle: ((PcMovementControlStyle) -> Unit)? = null
    private var currentMovementStyle: PcMovementControlStyle = PcMovementControlStyle.DPAD

    /**
     * Quick-Prefs chip (mirror cycle 344 — Android's
     * `world_quick_prefs_chip`, WorldScreen :1155, label "Quick").
     * Tapping it toggles the Quick-Prefs drawer: Main wires
     * [onQuickPrefsChipClick] to raise the Quick-Prefs panel
     * (docked: raisePanel; tabbed: select the tab), mirroring the
     * AO chip above. A toolbar button, not a drawer — the bridge
     * has no drawer model; the Quick-Prefs panel is a tab (Main)
     * and this chip is its entry point.
     */
    private val quickPrefsChipButton = JButton(PcStrings.desktop("Quick"))
    var onQuickPrefsChipClick: (() -> Unit)? = null

    /** Snapshot floater button in the 3D toolbar (Ctrl+Shift+S parity). */
    private val snapshotChipButton = JButton(PcStrings.desktop("Snapshot"))
    var onSnapshotClick: (() -> Unit)? = null

    /** Avatar Health emergency recovery shortcut in the 3D viewport toolbar. */
    private val avatarHealthChipButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop(PcWorldAvatarHealthShortcut.LABEL),
        accessibleDescription = PcStrings.desktop("Open Avatar Health panel for self-recovery and attachment diagnostics"),
    ) {
        onAvatarHealthClick?.invoke()
    }.apply {
        name = PcWorldAvatarHealthShortcut.CHIP_ID
    }
    var onAvatarHealthClick: (() -> Unit)? = null

    private class PendingSnapshotRequest(
        val includeHud: Boolean,
        val onResult: (Result<PcCapturedSnapshot>) -> Unit,
    )

    private val pendingSnapshot = java.util.concurrent.atomic.AtomicReference<PendingSnapshotRequest?>(null)
    private val snapshotReadback = PcSnapshotReadback()

    /** Wired by Main: focus the local chat composer and engage text-input focus gate. */
    var onFocusChat: (() -> Unit)? = null

    /** Wired by Main: toggle local voice microphone mute (Alt+V). */
    var onToggleVoiceMute: (() -> Unit)? = null

    /** Wired by Main: toggle HUD attachments visibility (Ctrl+Alt+H). */
    var onToggleHud: (() -> Unit)? = null

    /** Wired by Main: notify CameraPanel when camera mode changes from the 3D view. */
    var onCameraModeChanged: ((CameraState) -> Unit)? = null

    /** Wired by Main: optional status bar message callback. */
    var onStatusMessage: ((String) -> Unit)? = null

    /** Wired by Main: open the confirmed L$ payment modal for an in-world object. */
    var onPayObject: ((localId: Long, fullId: Uuid, cachedProps: ObjectProperties?) -> Unit)? = null

    /** Wired by Main: open MaterialEditorPanel pre-filled with the selected object UUID. */
    var onEditMaterials: ((Uuid) -> Unit)? = null

    /** Wired by Main: open the structured copyable Inspect Object dialog. */
    var onInspectObject: ((PcSelectedObject) -> Unit)? = null

    /** Wired by Main: blacklist an asset UUID, persist via AssetBlacklistStore, and sync panels. */
    var onBlacklistAsset: ((Uuid) -> Unit)? = null

    /** Wired by Main: notify AreaSearchPanel, AssetBlacklistPanel, and PcObjectsPanel after visibility changes. */
    var onObjectVisibilityChanged: (() -> Unit)? = null

    private val selectionChipLabel = JLabel(PcStrings.desktop("No object selected"))
    private val clearSelectionButton = JButton(PcStrings.desktop("Clear"))
    private val selectionStrip = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
        add(selectionChipLabel)
        add(clearSelectionButton)
        isVisible = false
    }
    private var unsubscribeSelection: (() -> Unit)? = null

    /** Narrow RLVa gate provider (camera clamp, vision sphere, @fartouch). */
    @Volatile var rlvaGates: PcRlvaGateProvider? = null

    /** Strictly non-hit-test radial vision-sphere overlay rendered under toolbar/HUD controls. */
    val visionSphereOverlay = PcRlvaVisionSphereOverlay()
    private val rlvaOverlayDispatchGate = PcRlvaOverlayDispatchGate()
    private val pickCoordinator = PcAsyncPickCoordinator.createOwned()

    /** Sync RLVa camera distance bounds and vision-sphere overlay state immediately. */
    fun syncRlvaState() {
        val gates = rlvaGates
        val snapshot = gates?.renderSnapshot() ?: PcRlvaRenderSnapshot.INACTIVE
        camera.applyDistanceLimits(
            minMeters = snapshot.minCameraDistanceMeters,
            maxMeters = snapshot.maxCameraDistanceMeters,
        )
        val sphere = snapshot.visionSphere
        val dist = camera.distance
        if (rlvaOverlayDispatchGate.shouldDispatch(sphere, dist, visionSphereOverlay.isVisible)) {
            SwingUtilities.invokeLater {
                visionSphereOverlay.updateState(sphere, dist)
            }
        }
    }

    /**
     * Client-side AO locomotion feed (mirror cycle 339, feed rules
     * closed at contract level in cycle 354 — PcLocomotionSnapshot.kt):
     * the bridge's ONLY avatar-movement source is the joystick
     * dispatch (keyboard WASD moves the orbit camera, never the
     * avatar), so the feed is built from each dispatch via
     * [buildLocomotionSnapshot] — run is a MOVING state
     * (`(fast || alwaysRun) && moving`), turn from the live stick
     * rate (Android's `stickTurnDir` 0.2 threshold), up 0.
     * isSeated now comes from [seatedTracker], fed from scene
     * parenting on the 1 s tick (Android's `followOwnAvatar` —
     * the base exposes `session.scene` + `session.selfId`, so the
     * cycle-339 "no seated source" gap is closed for the AO feed).
     * isFlying is false (TOGGLE_FLY has no bridge movement surface;
     * the joystick passes fly=false) and isGroundSitting is false
     * (the SIT_ON_GROUND one-pulse lives in GameControl, not in
     * this dispatch — gap G354-3). [onAoEvaluate] is invoked on
     * every dispatch and once a second from the render loop
     * (Android's 1 s stand-cycling ticker); Main wires it to the
     * host.
     */
    var onAoEvaluate: ((PcAoLocomotionState) -> Unit)? = null
    @Volatile private var lastAoLocomotion: PcAoLocomotionState = PcAoLocomotionState()
    private val seatedTracker = PcSeatedTracker()
    private var lastAoTickMs: Long = 0L

    /** Push the AO chip label from the host runtime ("AO" / "AO · <slot>"), EDT-safe. */
    fun setAoChipLabel(text: String) {
        SwingUtilities.invokeLater { aoChipButton.text = text }
    }

    private val renderHealth = View3DRenderHealthTracker()
    /**
     * Callback invoked when the user chooses "Continue in 2D / Chat Mode"
     * from the 3D recovery overlay. Main wires this to focus Local chat
     * in both docked and tabbed layouts.
     */
    var onContinueIn2DMode: (() -> Unit)? = null

    private val centerCards = CardLayout()
    private val centerHost = JPanel(centerCards)
    private val recoveryOverlay = View3DRecoveryOverlayPanel(
        onRetry3D = { retry3DView() },
        onContinue2D = { continueIn2DMode() },
        onCopyDiagnostics = { copyDiagnosticsToClipboard() },
    )

    /**
     * World input focus + single-pointer routing (mirror cycle 78 —
     * Android PR #17): the viewport-scoped keyboard controller
     * ([PcWorldInputController]) and the single-pointer mouse router
     * ([PcPointerRouter]). The router replaces the old ad-hoc
     * `dragButton` int with the named rule (HUD press captures the
     * pointer, world press drags, release clears); the controller's
     * `viewportFocused` gate is driven by the canvas focus listener
     * below, so losing canvas focus clears held keys instead of
     * leaving them stuck (a key released while unfocused never
     * delivers its keyReleased to this listener).
     */
    private val worldInput = PcWorldInputController()
    private val locomotionCoordinator = PcUnifiedLocomotionCoordinator()
    @Volatile private var isGroundSitting: Boolean = false
    @Volatile private var lastTurnDir: Int = 0
    @Volatile private var lastFlyState: Boolean = false

    /**
     * Movement preferences + virtual touch joystick (mirror cycle 338
     * — Android a60b1d1c): the on-screen pad, mouse-driven, in the
     * toolbar next to the view buttons (a separate Swing component,
     * so it never touches the canvas's pointer router — a press on
     * the pad is not a world drag and never orbits). Hidden while
     * the stored style is DPAD (the default — the bridge has no
     * on-screen D-pad UI this cycle, see PcTouchJoystick.kt); the
     * Settings tab's Movement section flips it live via
     * [applyMovementSettings]. [joystickState] is the latest resolved
     * state (EDT writes, render thread reads — hence @Volatile);
     * [joystickSink] turns it into `session.setMovement` calls on
     * the render loop's tick, throttled at Android's 96 ms.
     */
    private val joystickPanel = PcTouchJoystickPanel()
    private val joystickSink = PcJoystickMovementSink()
    @Volatile private var joystickState: PcTouchJoystickState = PcTouchJoystickState.NEUTRAL

    /**
     * The pad's container (mirror cycle 347, W6 — Android pad
     * padding 16 → 12 dp): 12 px insets around the joystick panel
     * ([PcMovementPad.PAD_PADDING_PX]). The wrap, not the panel,
     * carries the padding, so the panel's own 136 px geometry (its
     * max-radius math, its knob math) is untouched. Hidden with the
     * pad while the stored style is DPAD.
     */
    private val joystickPadWrap = JPanel(BorderLayout()).apply {
        border = BorderFactory.createEmptyBorder(
            PcMovementPad.PAD_PADDING_PX,
            PcMovementPad.PAD_PADDING_PX,
            PcMovementPad.PAD_PADDING_PX,
            PcMovementPad.PAD_PADDING_PX,
        )
        add(joystickPanel, BorderLayout.CENTER)
        add(joystickPanel.directionalPad, BorderLayout.SOUTH)
        isVisible = false
    }

    /**
     * The W7 camera cluster strip (mirror cycle 347 — Android's
     * bottom-end cluster, collapsed behind the "Cam" toggle): zoom
     * − / +, the hover chip, the HUD scale row, and the fly row.
     * Hidden until the Cam toggle expands it. The fly row is built
     * hidden and stays hidden — the bridge never flies (no fly
     * surface), so [PcCamClusterState.flyVisible] is always false
     * here; the row exists as the mount point, not as a live
     * control. The hover chip is disabled with the base-gap reason
     * (no setLocalHoverHeight in base f251ca87) and shows the
     * Quick-Prefs hover value through [hoverHeightMetersProvider].
     */
    private val zoomOutButton = JButton(PcStrings.desktop("Zoom −"))
    private val zoomInButton = JButton(PcStrings.desktop("Zoom +"))
    private val hoverChipButton = JButton(PcStrings.desktop("Hover +0.00 m")).apply {
        isEnabled = false
        toolTipText = PcStrings.desktop("Hover height is not applied — linkpoint-base has no setLocalHoverHeight yet (cycles 343–344).")
    }
    private data class HudSelectorEntry(val rootLocalId: Long, val label: String) {
        override fun toString(): String = label
    }

    private var updatingHudSelector: Boolean = false
    private var lastHudSelectorEntries: List<HudSelectorEntry> = emptyList()
    private val hudSelectorCombo = JComboBox<HudSelectorEntry>().apply {
        toolTipText = PcStrings.desktop("Select worn HUD for visibility, move, scale, or reset")
    }
    private val hudVisibleButton = JButton(PcStrings.desktop("Hide")).apply {
        toolTipText = PcStrings.desktop("Toggle visibility of the selected HUD")
    }
    private val hudEditModeButton = JToggleButton(PcStrings.desktop("Move")).apply {
        toolTipText = PcStrings.desktop("Enable HUD pan mode (drag viewport to move the selected HUD)")
    }
    private val hudScaleDownButton = JButton(PcStrings.desktop("HUD −"))
    private val hudScaleUpButton = JButton(PcStrings.desktop("HUD +"))
    private val hudScaleLabel = JLabel(PcStrings.desktop("HUD 1.00×"))
    private val hudResetButton = JButton(PcStrings.desktop("Reset")).apply {
        toolTipText = PcStrings.desktop("Reset scale and pan offsets for the selected HUD")
    }
    private val hudScaleRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(JLabel(PcStrings.desktop("HUD:")))
        add(hudSelectorCombo)
        add(hudVisibleButton)
        add(hudEditModeButton)
        add(hudScaleDownButton)
        add(hudScaleLabel)
        add(hudScaleUpButton)
        add(hudResetButton)
    }
    private val flyChipButton = JButton(PcStrings.shell("world_world_fly")).apply {
        toolTipText = PcStrings.desktop("Toggle flight (F / Home)")
    }
    private val flyUpButton = JButton(PcStrings.shell("world_world_up")).apply {
        toolTipText = PcStrings.desktop("Fly up (E / Page Up)")
    }
    private val flyDownButton = JButton(PcStrings.shell("world_world_down")).apply {
        toolTipText = PcStrings.desktop("Fly down (C / Page Down)")
    }
    private val flyRow = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(flyChipButton)
        add(flyUpButton)
        add(flyDownButton)
        isVisible = false
    }
    private val camStrip = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(cameraModeButton)
        add(cameraPresetCombo)
        add(cameraPresetApplyButton)
        add(zoomOutButton)
        add(zoomInButton)
        add(hoverChipButton)
        add(hudScaleRow)
        add(flyRow)
        isVisible = false
    }

    /** The Quick-Prefs hover height in metres, for the hover chip label (Main wires this to the Quick-Prefs panel). */
    var hoverHeightMetersProvider: (() -> Float)? = null

    /**
     * Mirror cycle 90 (PR #12 `worldTextInputFocus`): the session
     * window's composer focus listeners call this so typing never
     * triggers WASD movement keys. The controller itself stays private
     * to this panel; this one setter is the seam.
     */
    fun setTextInputFocused(focused: Boolean) {
        worldInput.textInputFocused = focused
    }

    /**
     * Mirror cycle 346 (W3 — Android WorldScreen
     * `requestViewportFocus`): return keyboard focus to the 3D
     * viewport — the world view, not a HUD button, drawer, or the
     * chat composer. Windows has no Compose focus to clear, so
     * [clearComposeFocus] is accepted for parity and needs no action
     * here: requesting the canvas moves focus off the composer
     * already. The call is a no-op while the canvas is not yet
     * displayable/showing (Android's attached + visible guard), and
     * a deferred second attempt runs on the EDT (Android's
     * `sv.post { … }`) unless a text field has since taken focus.
     * Call sites: surface start, canvas touch-down below, and the
     * session window's message-sent path (Main.say). Overlay-close
     * has no call site yet — the bridge's AO / Quick-Prefs panels
     * are tabs, not modal overlays, so there is no close event to
     * hook; the WinUI 3 shell owns that call site.
     */
    fun requestViewportFocus(clearComposeFocus: Boolean = false) {
        if (!canvas.isDisplayable || !canvas.isShowing) return
        canvas.requestFocusInWindow()
        SwingUtilities.invokeLater {
            if (canvas.isDisplayable && canvas.isShowing && !worldInput.textInputFocused) {
                canvas.requestFocusInWindow()
            }
        }
    }

    private val pointerRouter = PcPointerRouter()
    private val errorLogOnce = OnceOnly()
    private val renderer = SceneRenderer(
        textureRequest = { id ->
            val queued = textureFetcher.request(id)
            if (queued && textureFetcher.peek(id) == null && textureFetcher.failure(id) == null) {
                preloadTracker.markVisibleRequested(id)
            } else {
                preloadTracker.markVisibleCompleted(id)
            }
        },
        texturePeek = { id ->
            val data = textureFetcher.peek(id)
            if (data != null || textureFetcher.failure(id) != null) {
                preloadTracker.markVisibleCompleted(id)
            }
            data
        },
        textureUploaded = { id ->
            preloadTracker.markVisibleCompleted(id)
            textureFetcher.release(id)
            mipPrefetcher.release(id)
        },
        meshRequest = { id, lod -> meshFetcher.request(id, lod) },
        meshPeek = { id, lod -> meshFetcher.peek(id, lod) },
        sculptRequest = { id, type -> sculptGeometryWorker.request(id, type) },
        sculptPeek = { id, type -> sculptGeometryWorker.peek(id, type) },
        onError = { noteRenderError(it) },
        mediaPlayback = mediaPlayback,
        // Killer Frost water prims (mirror cycle 85): the tracker offers
        // one description fetch per marker appearance; the session's
        // requestObjectProperties sends it (dedup + in-flight cap in
        // the base) and the answer lands in propertiesStore, where the
        // renderer feed picks the description up on the next frame.
        // Failures (not connected, timeout) are swallowed — the prim
        // simply stays plan-less and renders normally.
        waterPrimFetch = { id -> scope.launch { runCatching { session.requestObjectProperties(listOf(id)) } } },
        onWarning = { noteRenderWarning(it) },
        meshUploaded = { id, lod -> meshFetcher.release(id, lod) },
        sculptUploaded = { id, type -> sculptGeometryWorker.release(id, type) },
        geometryBudgetBytes = AppConfig.load().geometryBudgetBytes(),
        environmentOverride = environmentOverride,
    )

    /**
     * Record a non-fatal transient warning (e.g. fallback sky sampling)
     * that will auto-clear after consecutive healthy frames without
     * tripping the fatal render circuit breaker.
     */
    private fun noteRenderWarning(message: String) {
        renderHealth.noteWarning(message)
    }

    /**
     * Record a fatal render error for the recovery overlay, and write
     * the FIRST one this session to AppLog (plus every distinct render
     * exception logged from the render loop).
     */
    private fun noteRenderError(message: String, cause: Throwable? = null) {
        val rawDetail = buildString {
            append(message)
            if (cause != null) {
                append(" (")
                append(cause.javaClass.simpleName)
                cause.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
                append(")")
            }
        }
        renderHealth.noteFatalError(message, rawDetail)
        errorLogOnce.run {
            AppLog.error("3D view render error (first this session): $rawDetail", cause ?: RuntimeException(message))
        }
    }

    /**
     * True once the canvas's native drawing surface is known to exist:
     * initGL ran (the surface was created for the GL context) or a frame
     * rendered successfully. Read by the canvas's dispose gate — see
     * [shouldFreeGlSurface] for why freeing anything else can segfault.
     */
    @Volatile
    private var glSurfaceCreated = false

    private val swapInterval = 1

    private val canvas: AWTGLCanvas = object : AWTGLCanvas(
        GLData().apply {
            majorVersion = 3
            minorVersion = 3
            profile = GLData.Profile.CORE
            forwardCompatible = true
            depthSize = 24
            swapInterval = this@View3DPanel.swapInterval
        },
    ) {
        private val disposeOnce = OnceOnly()

        override fun initGL() {
            GL.createCapabilities()
            glSurfaceCreated = true
            snapshotReadback.onContextCreated()
            renderer.init()
        }

        override fun paintGL() {
            val w = framebufferWidth.coerceAtLeast(1)
            val h = framebufferHeight.coerceAtLeast(1)
            // Complete any PBO transfer initiated on the previous frame before resizing or starting a new one.
            val retrySync = snapshotReadback.completeInFlightIfAny()
            val snapReq = pendingSnapshot.getAndSet(null)
            val effectiveReq = snapReq ?: retrySync?.let { PendingSnapshotRequest(it.includeHud, it.onResult) }
            if (snapReq != null && retrySync != null) {
                retrySync.onResult(Result.failure(IllegalStateException("Snapshot request superseded by a newer capture.")))
            }
            renderer.frame(
                session = session,
                camera = camera,
                width = w,
                height = h,
                includeHudOverride = effectiveReq?.includeHud,
                forceRender = effectiveReq != null,
            )
            if (effectiveReq != null) {
                snapshotReadback.captureFrame(
                    width = w,
                    height = h,
                    includeHud = effectiveReq.includeHud,
                    stopping = !running,
                    onResult = effectiveReq.onResult,
                )
            }
        }

        /**
         * Two distinct native hazards live behind this one call, and
         * disposal has exactly one owner: AWT itself, calling here from
         * removeNotify as the frame tears the component down.
         *
         * - lwjgl3-awt's dispose is not idempotent: a second call frees
         *   an already-freed JAWT drawing surface (Joe's 6.0.0 logout
         *   log — an NPE inside JAWT_FreeDrawingSurface). The
         *   [OnceOnly] funnel keeps the native free exactly-once.
         * - Worse (Joe's hs_err_pid18096.log, Nov 30, 2026): when the
         *   3D view never rendered, the drawing surface was never
         *   validly created, and freeing it segfaulted natively —
         *   runCatching cannot catch an access violation. So the free
         *   only runs when [shouldFreeGlSurface] says a surface is
         *   known to exist and the canvas is still displayable;
         *   otherwise this is a no-op by design, and the skip is
         *   logged so a future crash log can be told apart from a
         *   clean teardown.
         */
        override fun disposeCanvas() {
            disposeOnce.run {
                if (shouldFreeGlSurface(glSurfaceCreated, isDisplayable)) {
                    runCatching {
                        runInContext {
                            snapshotReadback.releaseGlResources()
                            renderer.releasePostProcessResources()
                        }
                    }
                    runCatching { super.disposeCanvas() }
                } else {
                    AppLog.info(
                        "3D canvas dispose skipped (surface created: $glSurfaceCreated, " +
                            "displayable: $isDisplayable) — nothing native to free",
                    )
                }
            }
        }
    }

    @Volatile private var running = false
    private var renderThread: Thread? = null
    private var frames = 0
    private var fpsStamp = System.currentTimeMillis()
    @Volatile private var fps = 0
    /** Pass 2 (adaptive quality): called with each computed FPS value (~2/sec). */
    var onFpsSample: ((Int) -> Unit)? = null
    private var centredOnAvatar = false
    private val pressedKeys = java.util.Collections.synchronizedSet(HashSet<Int>())

    init {
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT))
        toolbar.add(followButton)
        toolbar.add(resetButton)
        toolbar.add(JLabel(PcStrings.desktop("Drag: orbit · Right-drag: pan · Wheel: zoom · WASD: move (click view for keys)")))
        // Mirror cycle 338: the touch joystick rides in the toolbar
        // in its 12 px pad wrap (hidden until the stored style is
        // JOYSTICK — see applyMovementSettings, called from the
        // session window at login and from the Settings Movement
        // section on Apply).
        joystickPanel.isVisible = false
        joystickPanel.onStateChanged = { joystickState = it }
        // Mirror cycle 347, W5: the essentials row, in Android's
        // order — Voice, Quick, AO, Tools. XR Recenter/Exit are
        // absent (no XR runtime) and the Stand/Beacon pills are
        // absent (no seated source, no beacon surface); the Zen
        // toggle already stands alone in the docked header (Main).
        voiceChipButton.addActionListener { onVoiceChipClick?.invoke() }
        toolbar.add(voiceChipButton)
        // Mirror cycle 344: the Quick chip (Android's
        // world_quick_prefs_chip); Main wires the click to raise the
        // Quick-Prefs panel.
        quickPrefsChipButton.addActionListener { onQuickPrefsChipClick?.invoke() }
        toolbar.add(quickPrefsChipButton)
        // Mirror cycle 339: the AO chip (Android's world_ao_chip);
        // Main wires the click to raise the AO panel and pushes the
        // label from the host.
        aoChipButton.addActionListener { onAoChipClick?.invoke() }
        toolbar.add(aoChipButton)
        // Mirror cycle 347, W5: the Tools chip opens the TOOLS_MENU
        // ("World Tools") as a popup menu at the chip — the bridge
        // has no drawer model, so the menu is the drawer translation.
        toolsChipButton.addActionListener { showToolsMenu() }
        toolbar.add(toolsChipButton)
        snapshotChipButton.toolTipText = PcStrings.desktop("Take Snapshot (Ctrl+Shift+S)")
        snapshotChipButton.addActionListener { onSnapshotClick?.invoke() }
        toolbar.add(snapshotChipButton)
        avatarHealthChipButton.toolTipText = PcStrings.desktop("Open Avatar Health (recovery, complexity, script resources)")
        toolbar.add(avatarHealthChipButton)
        // Mirror cycle 347, W7: the Cam toggle expands/collapses the
        // camera cluster strip below the toolbar.
        camToggleButton.addActionListener { toggleCamCluster() }
        toolbar.add(camToggleButton)
        // Mirror cycle 347, W6: the pad style toggle swaps DPAD ↔
        // JOYSTICK; Main persists the style and applies it (which
        // resets the joystick state to NEUTRAL on every change).
        movementStyleToggleButton.addActionListener {
            onMovementStyleToggle?.invoke(PcMovementPad.nextStyle(currentMovementStyle))
        }
        toolbar.add(movementStyleToggleButton)
        toolbar.add(joystickPadWrap)
        // Mirror cycle 347, W7: the camera cluster strip is the
        // second north row, hidden until the Cam toggle expands it.
        zoomOutButton.addActionListener {
            camera.distance = camera.clampDistanceValue(PcCamClusterState.zoomStepDistance(camera.distance, zoomIn = false))
            syncRlvaState()
        }
        zoomInButton.addActionListener {
            camera.distance = camera.clampDistanceValue(PcCamClusterState.zoomStepDistance(camera.distance, zoomIn = true))
            syncRlvaState()
        }
        cameraModeButton.addActionListener { cycleCameraMode() }
        cameraPresetApplyButton.addActionListener {
            val idx = cameraPresetCombo.selectedIndex.coerceIn(0, PcCameraSnapPreset.entries.lastIndex)
            applyCameraSnapPreset(PcCameraSnapPreset.entries[idx])
            syncRlvaState()
        }
        hudSelectorCombo.addActionListener {
            if (updatingHudSelector) return@addActionListener
            val entry = hudSelectorCombo.selectedItem as? HudSelectorEntry ?: return@addActionListener
            renderer.hudDisplay.selectActiveEditHud(entry.rootLocalId)
            refreshCamCluster()
        }
        hudVisibleButton.addActionListener {
            val targetId = selectedHudId() ?: return@addActionListener
            renderer.hudDisplay.toggleVisible(targetId)
            refreshCamCluster()
        }
        hudEditModeButton.addActionListener {
            renderer.hudDisplay.hudEditMode = hudEditModeButton.isSelected && renderer.hudDisplay.visibleHudIds.isNotEmpty()
            refreshCamCluster()
        }
        hudScaleDownButton.addActionListener { stepHudScale(up = false) }
        hudScaleUpButton.addActionListener { stepHudScale(up = true) }
        hudResetButton.addActionListener {
            val targetId = selectedHudId() ?: return@addActionListener
            renderer.hudDisplay.resetTransform(targetId)
            refreshCamCluster()
        }
        flyChipButton.addActionListener { toggleFly() }
        flyUpButton.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { locomotionCoordinator.flyVerticalOverride = 1 }
            override fun mouseReleased(e: MouseEvent) { locomotionCoordinator.flyVerticalOverride = 0 }
        })
        flyUpButton.addActionListener { locomotionCoordinator.pulseVerticalStep(1) }
        flyDownButton.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { locomotionCoordinator.flyVerticalOverride = -1 }
            override fun mouseReleased(e: MouseEvent) { locomotionCoordinator.flyVerticalOverride = 0 }
        })
        flyDownButton.addActionListener { locomotionCoordinator.pulseVerticalStep(-1) }
        val northBox = JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
            add(toolbar)
            add(camStrip)
            add(selectionStrip)
        }
        add(northBox, BorderLayout.NORTH)
        clearSelectionButton.addActionListener {
            selectionModel.clear()
            onStatusMessage?.invoke("Cleared object selection.")
        }
        unsubscribeSelection = selectionModel.addObjectListener { sel ->
            SwingUtilities.invokeLater { updateSelectionStrip(sel) }
        }
        updateSelectionStrip(selectionModel.selected)
        val viewportLayer = object : javax.swing.JLayeredPane() {
            override fun doLayout() {
                val w = width.coerceAtLeast(0)
                val h = height.coerceAtLeast(0)
                canvas.setBounds(0, 0, w, h)
                visionSphereOverlay.setBounds(0, 0, w, h)
            }
        }
        viewportLayer.add(canvas, javax.swing.JLayeredPane.DEFAULT_LAYER)
        viewportLayer.add(visionSphereOverlay, javax.swing.JLayeredPane.PALETTE_LAYER)
        visionSphereOverlay.isVisible = false
        centerHost.add(viewportLayer, CARD_CANVAS)
        centerHost.add(recoveryOverlay, CARD_RECOVERY)
        centerCards.show(centerHost, CARD_CANVAS)
        add(centerHost, BorderLayout.CENTER)
        val southStrip = JPanel(BorderLayout())
        southStrip.add(lodDebugLabel, BorderLayout.NORTH)
        southStrip.add(renderStatsStripLabel, BorderLayout.CENTER)
        southStrip.add(statusLabel, BorderLayout.SOUTH)
        add(southStrip, BorderLayout.SOUTH)

        followButton.addActionListener { centreOnAvatar() }
        resetButton.addActionListener {
            resetCameraRig()
            syncRlvaState()
        }
        worldInput.onAction = { action -> handleWorldAction(action) }
        installInput()
    }

    private fun centreOnAvatar() {
        val self = session.selfId ?: return
        val obj = session.scene.findByFullId(self) ?: return
        val wt = session.scene.worldTransform(obj) ?: return
        camera.target = wt.first
        centredOnAvatar = true
    }

    /**
     * Apply the Settings tab's LOD values to the live renderer (mirror
     * cycle 14): `lodFactor` + draw distance take effect on the next
     * frame through the renderer's fields; `showLodDebug` is shell-side
     * state — it only shows/hides the overlay label, never a renderer
     * mode (§6.3). The avatar LOD factor is NOT here: no avatar-LOD
     * resolver exists, so there is nothing to apply (§3.2). Safe before
     * the first frame: the fields apply whenever the next frame runs.
     */
    fun applyLodSettings(settings: LodUi.LodSettings) {
        val s = settings.clamped()
        renderer.lodFactor = s.lodFactor
        renderer.drawDistance = s.drawDistance
        showLodDebug = s.showLodDebug
        SwingUtilities.invokeLater {
            lodDebugLabel.isVisible = s.showLodDebug
            if (s.showLodDebug) updateLodDebugLabel(force = true)
        }
    }

    /**
     * Apply the stored movement preferences to the live 3D view
     * (mirror cycle 338): JOYSTICK shows the touch joystick in the
     * toolbar (with the stored horizontal mode), DPAD hides it — and
     * a mode switch away from JOYSTICK releases any press in flight
     * first, so a held joystick can never stick across the switch.
     * Safe before the first frame; the render loop picks the state
     * up on its next tick. Called from the session window at login
     * and from the Settings Movement section on Apply.
     */
    fun resetMovementPad() {
        joystickPanel.release()
        joystickState = PcMovementPad.resetState()
        joystickSink.release { dispatch -> dispatchMovement(dispatch) }
    }

    fun applyMovementSettings(style: PcMovementControlStyle, mode: PcJoystickHorizontalMode) {
        // Mirror cycle 347, W6 (the cycle-346 §10.5 stale-stick fix):
        // EVERY style application resets the joystick state to
        // NEUTRAL first — in both directions, and on a mode-only
        // change too — before the new style applies. A press resolved
        // under the old style/mode must never survive into the new
        // one: the panel releases (NEUTRAL out, knob centred), the
        // sink releases (one NEUTRAL dispatch, then disengages), and
        // the held state reads NEUTRAL. Safe before the first frame
        // and at login: both releases are no-ops when nothing is in
        // flight. Called from the session window at login, from the
        // Settings Movement section on Apply, from the QuickPrefs
        // host, and from the toolbar pad toggle (all through Main).
        joystickPanel.release()
        joystickState = PcTouchJoystickState.NEUTRAL
        joystickSink.release { dispatch -> dispatchMovement(dispatch) }
        val showJoystick = style == PcMovementControlStyle.JOYSTICK
        currentMovementStyle = style
        joystickPanel.horizontalMode = mode
        joystickPanel.refreshPalette()
        SwingUtilities.invokeLater {
            movementStyleToggleButton.text = "Pad: ${style.shortLabel}"
            joystickPanel.isVisible = showJoystick
            joystickPadWrap.isVisible = showJoystick
            joystickPanel.parent?.revalidate()
            joystickPadWrap.parent?.revalidate()
        }
    }

    /**
     * Open the TOOLS_MENU (mirror cycle 347, W5/W8 — Android's
     * "World Tools" drawer, TopStart, top 112 dp, max 380 dp): a
     * popup menu anchored at the Tools chip listing
     * [PcWorldToolsMenu.entries]. An enabled entry raises its tab
     * through [onToolsMenuEntry] (Main); a disabled entry is shown
     * with its reason in the label, never hidden silently. Inspect
     * 3D is absent — the bridge has no developer mode
     * ([PcWorldToolsMenu.DEVELOPER_MODE] is false).
     */
    private fun showToolsMenu() {
        val menu = JPopupMenu("World Tools")
        for (entry in PcWorldToolsMenu.entries()) {
            val label = if (entry.enabled) entry.label else "${entry.label} — ${entry.disabledReason}"
            val item = JMenuItem(label).apply {
                isEnabled = entry.enabled
                if (!entry.enabled) toolTipText = entry.disabledReason
                if (entry.enabled) addActionListener { onToolsMenuEntry?.invoke(entry) }
            }
            menu.add(item)
        }
        menu.addSeparator()
        val statsItem = JCheckBoxMenuItem(PC_WORLD_STATS_TOGGLE_CHIP_LABEL, showRenderStats).apply {
            name = PC_WORLD_STATS_TOGGLE_CHIP_ID
            addActionListener { onToggleRenderStats?.invoke() }
        }
        menu.add(statsItem)
        menu.show(toolsChipButton, 0, toolsChipButton.height)
    }

    /** Apply render-stats overlay visibility via [resolvePcRenderStatsOverlay], EDT-safe. */
    fun applyRenderStatsOverlay(show: Boolean, perfMonitor: Boolean = perfMonitorVisible) {
        showRenderStats = show
        perfMonitorVisible = perfMonitor
        val overlay = resolvePcRenderStatsOverlay(perfMonitorVisible, showRenderStats)
        val visible = overlay == PcRenderStatsOverlay.COMPACT_STRIP
        SwingUtilities.invokeLater {
            renderStatsStripLabel.isVisible = visible
            if (visible && renderStatsStripLabel.text.isEmpty()) {
                renderStatsStripLabel.text = "Render stats: waiting for frame…"
            }
            renderStatsStripLabel.parent?.revalidate()
        }
    }

    /** Enable or disable predictive texture preloading (disabled-safe). */
    fun setPredictivePreloadEnabled(enabled: Boolean) {
        texturePreloader.enabled = enabled
    }

    /** Cycle camera mode via [pcCameraNextMode], updating the UI on the Swing EDT. */
    fun cycleCameraMode(): PcCameraMode {
        lockedYawOffset = 0f
        setPcCameraMode(pcCameraNextMode(cameraMode))
        return cameraMode
    }

    /** Apply a deterministic snap preset via [resolvePcCameraSnapPreset]. */
    fun applyCameraSnapPreset(preset: PcCameraSnapPreset): PcCameraSnapState {
        val snap = resolvePcCameraSnapPreset(preset, session.bodyYawRadians)
        applyCameraSnapState(snap)
        publishCameraState()
        return snap
    }

    /** Reset camera rig to default follow view via [resolvePcCameraReset]. */
    fun resetCameraRig(): PcCameraSnapState {
        val snap = resolvePcCameraReset(session.bodyYawRadians)
        applyCameraSnapState(snap)
        followAvatarTarget()
        publishCameraState()
        return snap
    }

    private fun applyCameraSnapState(snap: PcCameraSnapState) {
        cameraMode = snap.mode
        camera.mouselook = (snap.mode == PcCameraMode.MOUSELOOK)
        camera.yaw = snap.yaw
        camera.pitch = pcCameraClampPitch(snap.mode, snap.pitch)
        camera.distance = camera.clampDistanceValue(snap.distanceMeters)
        lockedYawOffset = snap.lockedYawOffset
        val label = "Cam: ${cameraMode.label}"
        SwingUtilities.invokeLater { cameraModeButton.text = label }
        syncCoupledAvatarHeading(hasMovementInput = false, explicitTurn = 0, stateChanged = true)
    }

    /** Route a viewport drag delta through [resolvePcCameraMouseDrag] and avatar heading coupling. */
    fun applyCameraDrag(dx: Int, dy: Int, forcePan: Boolean = false) {
        val dragMode = if (forcePan) PcCameraMode.FREE_PAN else cameraMode
        when (val step = resolvePcCameraMouseDrag(dragMode, camera.distance, dx.toFloat(), dy.toFloat())) {
            PcCameraDragStep.None -> return
            is PcCameraDragStep.Pan -> camera.move(step.deltaUp, step.deltaRight, 0f)
            is PcCameraDragStep.Orbit -> {
                camera.yaw = pcCameraWrapAngle(camera.yaw + step.deltaYaw)
                camera.pitch = pcCameraClampPitch(cameraMode, camera.pitch + step.deltaPitch)
                syncCoupledAvatarHeading(hasMovementInput = false, explicitTurn = 0, stateChanged = false)
            }
        }
    }

    private fun syncCoupledAvatarHeading(
        hasMovementInput: Boolean,
        explicitTurn: Int,
        stateChanged: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val desiredYaw = pcCameraAvatarHeading(
            mode = cameraMode,
            cameraYaw = camera.yaw,
            lockedYawOffset = lockedYawOffset,
            currentAvatarYaw = session.bodyYawRadians,
        )
        val step = resolvePcCameraMovementStep(
            mode = cameraMode,
            cameraYaw = camera.yaw,
            lockedYawOffset = lockedYawOffset,
            currentAvatarYaw = desiredYaw,
            lastDispatchedAvatarYaw = lastDispatchedAvatarYaw,
            hasMovementInput = hasMovementInput,
            explicitTurn = explicitTurn,
            stateChanged = stateChanged,
            moveRefreshDue = (now - lastCameraMoveDispatchMs) >= 100L,
            autoPilotIdle = true,
            cameraTurnPulseActive = cameraTurnPulseActive,
        )
        if (step.shouldDispatch) {
            lastDispatchedAvatarYaw = step.avatarYaw
            cameraTurnPulseActive = step.effectiveTurn != 0
            lastCameraMoveDispatchMs = now
            session.setMovement(
                forward = 0,
                strafe = 0,
                up = 0,
                yaw = step.avatarYaw,
                fly = locomotionCoordinator.isFlying,
                fast = locomotionCoordinator.alwaysRun,
            )
        }
    }

    /** Clear bounded preload tracking state, reset motion history, and invalidate in-flight passes. */
    private fun resetPredictivePreloaderState() {
        preloadGeneration.incrementAndGet()
        preloadJob?.cancel()
        preloadJob = null
        preloadTracker.reset()
        mipPrefetcher.clear()
        texturePreloader.resetMotion()
    }

    /** Dispatch a single-flight throttled predictive texture preload pass off the render thread. */
    private fun tickPredictivePreloader(nowMs: Long) {
        val currentRegionHandle = session.region.value?.handle
        if (currentRegionHandle != null) {
            val prevHandle = lastPreloadRegionHandle
            if (prevHandle != null && prevHandle != currentRegionHandle) {
                resetPredictivePreloaderState()
            }
            lastPreloadRegionHandle = currentRegionHandle
        }
        if (!running || !texturePreloader.enabled) return
        if (!preloadInFlight.compareAndSet(false, true)) return

        val fovDeg = Math.toDegrees(renderer.fovRadians.toDouble()).toFloat().coerceIn(20f, 120f)
        val pose = PcCameraPose(
            eye = camera.eye(),
            center = camera.target,
            fovYDegrees = fovDeg,
        )
        val aspect = canvas.width.coerceAtLeast(1).toFloat() / canvas.height.coerceAtLeast(1).toFloat()
        val drawDistanceMeters = renderer.drawDistance.toFloat()
        val batterySaver = renderer.batterySaverEnabled
        val generation = preloadGeneration.get()

        try {
            val job = scope.launch(Dispatchers.Default) {
                if (!running || !texturePreloader.enabled || preloadGeneration.get() != generation) return@launch
                texturePreloader.tick(
                    pose = pose,
                    aspect = aspect,
                    viewportFovDegrees = fovDeg,
                    drawDistanceMeters = drawDistanceMeters,
                    nowMs = nowMs,
                    batterySaver = batterySaver,
                    isTextureAlreadyReadyOrQueued = { id ->
                        val u = id.toCoreUuid()
                        textureFetcher.peek(u) != null || mipPrefetcher.peek(u) != null || preloadTracker.isPendingPredictive(u)
                    },
                    requestMip = { id, targetMaxDimension ->
                        if (!running || !texturePreloader.enabled || preloadGeneration.get() != generation) {
                            false
                        } else {
                            val u = id.toCoreUuid()
                            preloadTracker.tryRequestPredictive(
                                id = u,
                                isDecoded = { textureFetcher.peek(it) != null || mipPrefetcher.peek(it) != null },
                                isFailed = { textureFetcher.failure(it) != null || mipPrefetcher.failure(it) != null },
                                requestFetch = { reqId ->
                                    if (running && texturePreloader.enabled && preloadGeneration.get() == generation) {
                                        mipPrefetcher.requestMip(reqId, targetMaxDimension)
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                    },
                    decodedMipsCount = {
                        preloadTracker.refreshDecodedCount(
                            isDecoded = { textureFetcher.peek(it) != null || mipPrefetcher.peek(it) != null },
                            isFailed = { textureFetcher.failure(it) != null || mipPrefetcher.failure(it) != null },
                        )
                    },
                    plan = { input ->
                        if (!running || !texturePreloader.enabled || preloadGeneration.get() != generation) {
                            0 to emptyList()
                        } else {
                            planPredictivePreloads(input)
                        }
                    },
                )
            }
            preloadJob = job
            job.invokeOnCompletion { preloadInFlight.set(false) }
        } catch (t: Throwable) {
            preloadInFlight.set(false)
            throw t
        }
    }

    private fun planPredictivePreloads(
        input: PcPredictiveTexturePreloader.PlanInput,
    ): Pair<Int, List<PcPredictiveTextureRequest>> {
        val innerFrustum = PcFrustumCuller.fromCamera(
            pose = input.pose,
            aspect = input.aspect,
            far = input.drawDistanceMeters,
        )
        val outerFar = min(
            input.drawDistanceMeters * PcPredictiveTexturePreloader.OUTER_RANGE_MULTIPLIER,
            input.drawDistanceMeters + PcPredictiveTexturePreloader.OUTER_RANGE_EXTRA_METERS,
        )
        val outerFov = (input.viewportFovDegrees + PcPredictiveTexturePreloader.OUTER_FOV_MARGIN_DEGREES).coerceAtMost(142f)
        val outerFrustum = PcFrustumCuller.fromCamera(
            pose = input.pose.copy(fovYDegrees = outerFov),
            aspect = input.aspect,
            far = outerFar,
        )
        val haloRadius = if (input.batterySaver) {
            PcPredictiveTexturePreloader.BATTERY_SAVER_NEAR_HALO_METERS
        } else {
            PcPredictiveTexturePreloader.NEAR_HALO_RADIUS_METERS
        }
        val bestByTexture = HashMap<UUID, PcPredictiveTextureRequest>()
        var outerCount = 0
        for (obj in session.scene.snapshot()) {
            val wt = session.scene.worldTransform(obj) ?: continue
            val pos = wt.first
            val dx = pos.x - input.pose.eye.x
            val dy = pos.y - input.pose.eye.y
            val dz = pos.z - input.pose.eye.z
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            if (dist > outerFar) continue
            val radius = if (obj.isAvatar) {
                PcPredictiveTexturePreloader.AVATAR_BOUNDS_RADIUS
            } else {
                val sx = abs(obj.scale.x); val sy = abs(obj.scale.y); val sz = abs(obj.scale.z)
                (0.5f * sqrt(sx * sx + sy * sy + sz * sz)).coerceAtLeast(1.0f)
            }
            val inInner = innerFrustum.intersectsSphere(pos, radius)
            val inOuter = outerFrustum.intersectsSphere(pos, radius) || dist <= haloRadius
            if (!obj.isAvatar && (inInner || !inOuter)) continue
            if (obj.isAvatar && !inInner && !inOuter) continue
            if (!inInner) outerCount++

            val te = obj.textures ?: continue
            val targetDim = PcPredictiveTexturePreloader.selectTargetMipDimension(
                distanceMeters = dist,
                radiusMeters = radius,
                isAvatar = obj.isAvatar,
                batterySaver = input.batterySaver,
            )
            val score = if (obj.isAvatar) 10f + dist * 0.6f else 100f + dist - min(radius * 2f, 12f)
            fun considerTexture(texId: Uuid) {
                val jUuid = texId.toJavaUuid()
                if (input.isTextureAlreadyReadyOrQueued(jUuid)) return
                val candidate = PcPredictiveTextureRequest(
                    textureId = jUuid,
                    targetMaxDimension = targetDim,
                    priorityScore = score,
                    isAvatarAsset = obj.isAvatar,
                    inOuterFrustumZone = !inInner,
                )
                val existing = bestByTexture[jUuid]
                if (existing == null || candidate.priorityScore < existing.priorityScore) {
                    bestByTexture[jUuid] = candidate.copy(
                        targetMaxDimension = maxOf(candidate.targetMaxDimension, existing?.targetMaxDimension ?: 0),
                    )
                }
            }
            if (te.default.hasTexture) considerTexture(te.default.textureId)
            for (faceIdx in te.explicitFaces) {
                val f = te.face(faceIdx)
                if (f.hasTexture) considerTexture(f.textureId)
            }
        }
        val ranked = bestByTexture.values.sortedBy { it.priorityScore }.take(input.maxRequests)
        return outerCount to ranked
    }

    /**
     * Flip the Cam toggle (mirror cycle 347, W7): expand or collapse
     * the camera cluster strip. Closing Cam hides the hover popover
     * (enforced in [PcCamClusterState.toggleCam]); opening it
     * refreshes the strip (hover value, HUD-scale row).
     */
    fun toggleCamCluster() {
        camState.toggleCam()
        camStrip.isVisible = camState.camExpanded
        camToggleButton.text = if (camState.camExpanded) "Cam ▲" else "Cam"
        if (camState.camExpanded) refreshCamCluster()
        camStrip.parent?.revalidate()
    }

    private fun selectedHudId(): Long? {
        val fromCombo = (hudSelectorCombo.selectedItem as? HudSelectorEntry)?.rootLocalId
        return fromCombo ?: renderer.hudDisplay.activeEditHudId ?: renderer.wornHudCandidates().firstOrNull()?.rootLocalId
    }

    /**
     * Refresh the expanded camera cluster (mirror cycle 347, W7):
     * the hover chip label from the Quick-Prefs hover value, the multi-HUD
     * controls row (visible whenever at least one selectable HUD is worn),
     * and the fly row. No-op while collapsed; EDT-safe (callers are the
     * toggle handler and the render loop's 500 ms status tick).
     */
    fun refreshCamCluster() {
        if (!camState.camExpanded) return
        val hover = hoverHeightMetersProvider?.invoke() ?: 0f
        hoverChipButton.text = "Hover ${pcFormatHoverHeight(hover)}"
        val wornHuds = renderer.wornHudCandidates()
        val hudWorn = wornHuds.isNotEmpty()
        hudScaleRow.isVisible = camState.hudScaleVisible(hudWorn)
        if (hudWorn) {
            val entries = wornHuds.map { c ->
                val baseName = c.name.trim().ifEmpty { "HUD #${c.rootLocalId}" }
                val suffix = if (renderer.hudDisplay.isVisible(c.rootLocalId)) "" else " [Hidden]"
                HudSelectorEntry(c.rootLocalId, baseName + suffix)
            }
            val targetId = renderer.hudDisplay.activeEditHudId
                ?.takeIf { id -> entries.any { it.rootLocalId == id } }
                ?: renderer.hudDisplay.visibleHudIds.lastOrNull()
                    ?.takeIf { id -> entries.any { it.rootLocalId == id } }
                ?: entries.first().rootLocalId
            if (entries != lastHudSelectorEntries) {
                updatingHudSelector = true
                try {
                    hudSelectorCombo.removeAllItems()
                    for (entry in entries) hudSelectorCombo.addItem(entry)
                    lastHudSelectorEntries = entries
                } finally {
                    updatingHudSelector = false
                }
            }
            val desiredIndex = entries.indexOfFirst { it.rootLocalId == targetId }.coerceAtLeast(0)
            if (hudSelectorCombo.selectedIndex != desiredIndex) {
                updatingHudSelector = true
                try {
                    hudSelectorCombo.selectedIndex = desiredIndex
                } finally {
                    updatingHudSelector = false
                }
            }
            val isTargetVisible = renderer.hudDisplay.isVisible(targetId)
            val transform = renderer.hudDisplay.transformFor(targetId)
            hudVisibleButton.text = if (isTargetVisible) "Hide" else "Show"
            hudEditModeButton.isEnabled = renderer.hudDisplay.visibleHudIds.isNotEmpty()
            hudEditModeButton.isSelected = renderer.hudDisplay.hudEditMode && hudEditModeButton.isEnabled
            hudScaleLabel.text = "HUD ${String.format(java.util.Locale.US, "%.2f", transform.scale)}×"
        } else {
            if (lastHudSelectorEntries.isNotEmpty()) {
                updatingHudSelector = true
                try {
                    hudSelectorCombo.removeAllItems()
                    lastHudSelectorEntries = emptyList()
                } finally {
                    updatingHudSelector = false
                }
            }
            hudEditModeButton.isSelected = false
            hudScaleLabel.text = "HUD 1.00×"
        }
        val flying = locomotionCoordinator.isFlying
        flyChipButton.text = if (flying) "Stop Flying" else "Fly"
        flyRow.isVisible = camState.flyVisible(isFlying = flying)
    }

    /** Toggle live avatar flight state, update the Cam cluster, and dispatch immediately. */
    fun toggleFly() {
        val flying = locomotionCoordinator.toggleFly()
        lastFlyState = flying
        dispatchMovement(
            PcJoystickMovement.neutralDispatch(session.bodyYawRadians, fly = flying),
        )
        SwingUtilities.invokeLater {
            flyChipButton.text = if (flying) "Stop Flying" else "Fly"
            flyRow.isVisible = camState.flyVisible(isFlying = flying)
            camStrip.revalidate()
            camStrip.repaint()
        }
        onStatusMessage?.invoke(if (flying) "Flying enabled." else "Flying disabled.")
    }

    /** Switch live camera mode from CameraPanel or keyboard shortcuts, publishing to [ViewerSession]. */
    fun setCameraMode(mode: CameraMode) {
        setPcCameraMode(mode.toPcCameraMode())
    }

    /** Apply a [PcCameraMode] using [PcCameraRigCoupling] rules and publish [CameraState]. */
    fun setPcCameraMode(mode: PcCameraMode) {
        cameraMode = mode
        camera.mouselook = (mode == PcCameraMode.MOUSELOOK)
        camera.pitch = pcCameraClampPitch(mode, camera.pitch)
        if (mode == PcCameraMode.ORBIT || mode == PcCameraMode.MOUSELOOK) {
            followAvatarTarget()
        }
        val label = "Cam: ${cameraMode.label}"
        SwingUtilities.invokeLater { cameraModeButton.text = label }
        publishCameraState()
    }

    private fun followAvatarTarget() {
        val self = session.selfId ?: return
        val obj = session.scene.findByFullId(self) ?: return
        val wt = session.scene.worldTransform(obj) ?: return
        val pos = wt.first
        camera.target = if (cameraMode == PcCameraMode.MOUSELOOK) {
            Vec3(pos.x, pos.y, pos.z + 0.7f)
        } else {
            pos
        }
        centredOnAvatar = true
    }

    private fun publishCameraState() {
        val eye = camera.eye()
        val focus = camera.focusPoint()
        val state = CameraState(
            position = eye,
            rotation = CameraState.lookAt(eye, focus),
            focus = focus,
            fovRadians = renderer.fovRadians,
            mode = cameraMode.toCoreCameraMode(),
        )
        runCatching { session.updateCameraState(state) }
        onCameraModeChanged?.invoke(state)
    }

    /** Route discrete [PcWorldAction] shortcuts from [worldInput]. */
    private fun handleWorldAction(action: PcWorldAction) {
        when (action) {
            PcWorldAction.TOGGLE_FLY -> toggleFly()
            PcWorldAction.TOGGLE_RUN -> {
                val running = locomotionCoordinator.toggleAlwaysRun()
                onStatusMessage?.invoke(if (running) "Always run: ON" else "Always run: OFF")
            }
            PcWorldAction.TOGGLE_MOUSELOOK -> {
                val next = if (cameraMode == PcCameraMode.MOUSELOOK) PcCameraMode.ORBIT else PcCameraMode.MOUSELOOK
                setPcCameraMode(next)
            }
            PcWorldAction.RESET_CAMERA -> {
                if (selectionModel.selected != null) {
                    selectionModel.clear()
                    onStatusMessage?.invoke("Cleared object selection.")
                } else {
                    resetCameraRig()
                }
            }
            PcWorldAction.SIT_OR_STAND -> {
                val currentlySeated = seatedTracker.isSeated || isGroundSitting
                if (currentlySeated) {
                    runCatching { session.standUp() }
                    isGroundSitting = false
                    onStatusMessage?.invoke("Standing up.")
                } else {
                    runCatching { session.sitOnGround() }
                    isGroundSitting = true
                    onStatusMessage?.invoke("Sitting on ground.")
                }
                lastAoLocomotion = lastAoLocomotion.copy(isGroundSitting = isGroundSitting)
                onAoEvaluate?.invoke(lastAoLocomotion)
            }
            PcWorldAction.INTERACT_RETICLE -> {
                val w = canvas.width
                val h = canvas.height
                if (w > 0 && h > 0) {
                    pickAtCanvasPointAsync(w * 0.5f, h * 0.5f) { hit ->
                        if (hit != null) {
                            tryTouchWorldObject(hit, "object ${hit.localId}")
                        }
                    }
                }
            }
            PcWorldAction.FOCUS_CHAT -> SwingUtilities.invokeLater { onFocusChat?.invoke() }
            PcWorldAction.TOGGLE_VOICE_MUTE -> SwingUtilities.invokeLater { onToggleVoiceMute?.invoke() }
            PcWorldAction.TOGGLE_HUD -> SwingUtilities.invokeLater { onToggleHud?.invoke() }
            PcWorldAction.OPEN_QUICK_MENU -> SwingUtilities.invokeLater { onQuickPrefsChipClick?.invoke() }
            PcWorldAction.TAKE_SNAPSHOT -> SwingUtilities.invokeLater { onSnapshotClick?.invoke() }
            else -> Unit
        }
    }

    private fun pickAtCanvasPointAsync(x: Float, y: Float, onResult: (PcPickHit?) -> Unit) {
        val w = canvas.width
        val h = canvas.height
        if (w <= 0 || h <= 0) {
            pickCoordinator.cancelPending()
            return
        }
        val view = camera.viewMatrix()
        val proj = renderer.currentProjectionMatrix(w, h)
        val drawDistance = renderer.drawDistance.toFloat()
        val hudLocalIds = renderer.currentHudLocalIds()
        val excludeFullId = if (cameraMode == PcCameraMode.MOUSELOOK) session.selfId else null
        pickCoordinator.submit(
            pickTask = {
                PcWorldPicker.pickFromScene(
                    session = session,
                    screenX = x,
                    screenY = y,
                    viewportWidth = w,
                    viewportHeight = h,
                    view = view,
                    projection = proj,
                    drawDistanceMeters = drawDistance,
                    hudLocalIds = hudLocalIds,
                    excludeFullId = excludeFullId,
                )
            },
            onResult = onResult,
        )
    }

    /** Focus the 3D orbit camera on [worldPos] (e.g., from [PcObjectsPanel]). */
    fun focusOnPoint(worldPos: Vec3, label: String) {
        camera.target = worldPos
        setPcCameraMode(PcCameraMode.FOCUS)
        onStatusMessage?.invoke("Focused camera on $label.")
    }

    private fun updateSelectionStrip(selected: PcSelectedObject?) {
        if (selected == null) {
            selectionStrip.isVisible = false
        } else {
            val coords = String.format(
                Locale.US,
                "%.1f, %.1f, %.1f",
                selected.worldPosition.x,
                selected.worldPosition.y,
                selected.worldPosition.z,
            )
            val idSuffix = selected.fullId?.toString()?.take(8)?.let { " · $it…" } ?: " · no UUID"
            selectionChipLabel.text = "Selected: ${selected.displayName()} (#${selected.localId}$idSuffix) @ $coords · Esc to clear"
            selectionStrip.isVisible = true
        }
        selectionStrip.parent?.revalidate()
        selectionStrip.repaint()
    }

    private fun selectPickedHit(hit: PcPickHit): PcSelectedObject {
        val props = hit.fullId?.let { session.propertiesStore[it] }
        val selected = PcSelectedObject(
            localId = hit.localId,
            fullId = hit.fullId,
            worldPosition = hit.objectCenter,
            properties = props,
        )
        selectionModel.select(selected)
        return selected
    }

    private fun tryTouchWorldObject(hit: PcPickHit, label: String) {
        val maxTouch = rlvaGates?.maxTouchDistanceMeters()
        if (maxTouch != null) {
            val selfId = session.selfId
            val attachment = session.attachments.attachmentByLocalId(hit.localId)
                ?: hit.fullId?.let { session.attachments.attachmentByObjectId(it) }
            val isSelfAttached = attachment != null && selfId != null && attachment.agentId == selfId
            val attachPoint = attachment?.point?.id ?: 0
            val selfPos = selfId?.let { id ->
                session.scene.findByFullId(id)?.let { session.scene.worldTransform(it)?.first }
            }
            val distance = if (selfPos != null) {
                val dx = hit.hitPoint.x - selfPos.x
                val dy = hit.hitPoint.y - selfPos.y
                val dz = hit.hitPoint.z - selfPos.z
                sqrt(dx * dx + dy * dy + dz * dz)
            } else {
                null
            }
            val check = PcRlvaUiGates.checkTouchDistance(
                distanceMeters = distance,
                maxTouchDistanceMeters = maxTouch,
                attachmentPoint = attachPoint,
                isSelfAttached = isSelfAttached,
            )
            if (!check.allowed) {
                onStatusMessage?.invoke(check.reason ?: "Touch blocked by RLVa")
                return
            }
        }
        runCatching { session.touchObject(hit.localId, Messages.GrabSurfaceInfo.ZERO) }
        onStatusMessage?.invoke("Touched $label.")
    }

    private fun showWorldObjectContextMenu(hit: PcPickHit, x: Int, y: Int) {
        val selected = if (hit.localId in selectionModel.selectedLocalIds && selectionModel.selectedLocalIds.size >= 2) {
            PcSelectedObject(
                localId = hit.localId,
                fullId = hit.fullId,
                worldPosition = hit.objectCenter,
                properties = hit.fullId?.let { session.propertiesStore[it] },
            )
        } else {
            selectPickedHit(hit)
        }
        val objName = selected.displayName()
        val fullId = hit.fullId
        val simObj = session.scene.get(hit.localId) ?: fullId?.let { session.scene.findByFullId(it) }
        val isDerendered = fullId?.let { session.isDerendered(it) } ?: false
        val blacklistAssetId = simObj?.let { firstBlacklistCandidate(it) }
        val avail = resolvePcObjectActionAvailability(
            hasSelection = true,
            fullId = fullId,
            isDerendered = isDerendered,
            hasBlacklistCandidate = blacklistAssetId != null,
            hasWorldPosition = true,
        )
        val missingIdTip = avail.missingFullIdReason?.let { PcStrings.desktop(it) }
        val missingBlacklistTip = avail.missingBlacklistAssetReason?.let { PcStrings.desktop(it) }

        val menu = JPopupMenu(objName)
        menu.add(JMenuItem(objName).apply { isEnabled = false })
        menu.addSeparator()

        menu.add(JMenuItem(PcStrings.desktop("Touch")).apply {
            isEnabled = avail.canTouch
            addActionListener {
                tryTouchWorldObject(hit, objName)
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Sit")).apply {
            isEnabled = avail.canSit
            toolTipText = if (avail.canSit) null else missingIdTip
            addActionListener {
                fullId?.let { id ->
                    runCatching { session.requestSitOnObject(id) }
                    onStatusMessage?.invoke("Requested sit on $objName.")
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Pay")).apply {
            isEnabled = avail.canPay
            toolTipText = if (avail.canPay) null else missingIdTip
            addActionListener {
                fullId?.let { id ->
                    onPayObject?.invoke(hit.localId, id, selected.properties)
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Inspect")).apply {
            isEnabled = avail.canInspect
            toolTipText = if (avail.canInspect) null else missingIdTip
            addActionListener {
                val handler = onInspectObject
                if (handler != null) {
                    handler(selected)
                } else if (fullId != null) {
                    scope.launch {
                        val props = runCatching { session.requestObjectProperties(listOf(fullId))[fullId] }.getOrNull()
                        if (props != null) selectionModel.updateProperties(fullId, props)
                        val label = props?.name?.takeIf { it.isNotBlank() } ?: objName
                        val desc = props?.description?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
                        SwingUtilities.invokeLater {
                            onStatusMessage?.invoke("Inspected $label (#${hit.localId})$desc")
                        }
                    }
                }
            }
        })
        menu.addSeparator()

        menu.add(JMenuItem(PcStrings.desktop("Focus Camera")).apply {
            isEnabled = avail.canFocusCamera
            addActionListener {
                focusOnPoint(hit.hitPoint, objName)
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Teleport")).apply {
            isEnabled = avail.canTeleport
            addActionListener {
                val region = session.region.value?.name
                if (region.isNullOrBlank()) {
                    onStatusMessage?.invoke("No region yet — teleport is unavailable.")
                    return@addActionListener
                }
                val pos = hit.objectCenter
                onStatusMessage?.invoke("Teleporting to $region (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})…")
                scope.launch {
                    val res = runCatching { session.teleport(region, pos.x, pos.y, pos.z) }
                    SwingUtilities.invokeLater {
                        if (res.isSuccess) {
                            onStatusMessage?.invoke("Teleported to $objName in $region.")
                        } else {
                            val err = res.exceptionOrNull()
                            onStatusMessage?.invoke("Teleport failed: ${err?.message ?: err?.javaClass?.simpleName}")
                        }
                    }
                }
            }
        })
        menu.addSeparator()

        if (isDerendered) {
            menu.add(JMenuItem(PcStrings.desktop("Restore")).apply {
                isEnabled = avail.canRestore
                toolTipText = if (avail.canRestore) null else missingIdTip
                addActionListener {
                    session.underender(fullId)
                    onObjectVisibilityChanged?.invoke()
                    onStatusMessage?.invoke("Restored $objName.")
                }
            })
        } else {
            menu.add(JMenuItem(PcStrings.desktop("Derender")).apply {
                isEnabled = avail.canDerender
                toolTipText = if (avail.canDerender) null else missingIdTip
                addActionListener {
                    fullId?.let { id ->
                        session.derender(id)
                        onObjectVisibilityChanged?.invoke()
                        onStatusMessage?.invoke("Derendered $objName for this session.")
                    }
                }
            })
        }
        menu.add(JMenuItem(PcStrings.desktop("Blacklist Asset")).apply {
            isEnabled = avail.canBlacklist
            toolTipText = if (avail.canBlacklist) null else missingBlacklistTip
            addActionListener {
                val assetId = blacklistAssetId ?: return@addActionListener
                val handler = onBlacklistAsset
                if (handler != null) {
                    handler(assetId)
                } else {
                    session.blacklistAsset(assetId)
                    onObjectVisibilityChanged?.invoke()
                }
                onStatusMessage?.invoke("Blacklisted asset $assetId ($objName).")
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Block Object")).apply {
            isEnabled = avail.canBlock
            toolTipText = if (avail.canBlock) null else missingIdTip
            addActionListener {
                fullId?.let { id ->
                    scope.launch {
                        val res = runCatching { session.addMute(MuteType.OBJECT, id, objName) }
                        SwingUtilities.invokeLater {
                            if (res.isSuccess) {
                                onStatusMessage?.invoke("Blocked object $objName.")
                            } else {
                                val err = res.exceptionOrNull()
                                onStatusMessage?.invoke("Block failed: ${err?.message ?: err?.javaClass?.simpleName}")
                            }
                        }
                    }
                }
            }
        })
        menu.addSeparator()

        menu.add(JMenuItem(PcStrings.desktop("Edit Materials")).apply {
            isEnabled = avail.canEditMaterials
            toolTipText = if (avail.canEditMaterials) null else missingIdTip
            addActionListener {
                fullId?.let { id ->
                    onEditMaterials?.invoke(id)
                }
            }
        })
        menu.addSeparator()
        menu.add(JMenuItem(PcStrings.desktop("Edit")).apply {
            addActionListener {
                selectionModel.selectSingle(hit.localId)
                onEditObject?.invoke(hit.localId)
                onStatusMessage?.invoke("Editing $objName (#${hit.localId}).")
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Buy…")).apply {
            addActionListener {
                selectionModel.selectSingle(hit.localId)
                onBuyObject?.invoke(hit.localId, hit.fullId)
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Duplicate")).apply {
            addActionListener {
                val ids = selectionModel.selectedLocalIds.takeIf { it.isNotEmpty() } ?: listOf(hit.localId)
                scope.launch {
                    val ok = runCatching { ids.forEach { session.duplicateObject(it) } }.isSuccess
                    onStatusMessage?.invoke(
                        if (ok) "Duplicated ${ids.size} object(s)." else "Duplicate failed — check parcel permissions.",
                    )
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Link")).apply {
            isEnabled = selectionModel.selectedLocalIds.size >= 2
            addActionListener {
                val ids = selectionModel.selectedLocalIds
                if (ids.size >= 2) {
                    scope.launch {
                        val ok = runCatching { session.linkObjects(ids) }.isSuccess
                        onStatusMessage?.invoke(
                            if (ok) "Linked ${ids.size} objects." else "Link failed.",
                        )
                    }
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Delink")).apply {
            addActionListener {
                val ids = selectionModel.selectedLocalIds.takeIf { it.isNotEmpty() } ?: listOf(hit.localId)
                scope.launch {
                    val ok = runCatching { session.delinkObjects(ids) }.isSuccess
                    onStatusMessage?.invoke(
                        if (ok) "Delinked ${ids.size} object(s)." else "Delink failed.",
                    )
                }
            }
        })
        menu.add(JMenuItem(PcStrings.desktop("Delete")).apply {
            addActionListener {
                val ids = selectionModel.selectedLocalIds.takeIf { it.isNotEmpty() } ?: listOf(hit.localId)
                scope.launch {
                    var count = 0
                    for (id in ids) {
                        if (runCatching { session.deleteObject(id) }.getOrDefault(false)) count++
                    }
                    selectionModel.clear()
                    onStatusMessage?.invoke("Deleted $count object(s).")
                }
            }
        })
        val hitFullId = hit.fullId
        if (hitFullId != null && hasSharedMedia?.invoke(hitFullId) == true) {
            menu.addSeparator()
            menu.add(JMenuItem(PcStrings.desktop("Open Shared Media")).apply {
                addActionListener {
                    onOpenSharedMedia?.invoke(hitFullId, 0)
                }
            })
        }
        menu.show(canvas, x, y)
    }

    /** Handle an inventory item dragged onto the 3D viewport and rez it at the picked 3D coordinate. */
    private fun handleInventoryDrop(payload: PcViewportRezDragPayload, dropX: Int, dropY: Int): Boolean {
        if (!payload.isRezzableInWorld) {
            onStatusMessage?.invoke("Cannot rez '${payload.name}' — only objects and meshes can be dragged into the scene.")
            return false
        }
        val item = session.inventory.value.items.values
            .asSequence()
            .flatten()
            .firstOrNull { it.id == payload.itemId }
            ?: app.linkpoint.core.model.InventoryItem(
                id = payload.itemId,
                parentId = payload.parentId,
                name = payload.name,
                assetId = payload.assetId ?: Uuid.ZERO,
                assetType = payload.assetType,
                invType = payload.invType,
                description = "",
            )
        val w = canvas.width
        val h = canvas.height
        val fallbackPos = if (w > 0 && h > 0) {
            val ray = PcWorldPicker.screenPointToRay(
                dropX.toFloat(),
                dropY.toFloat(),
                w,
                h,
                camera.viewMatrix(),
                renderer.currentProjectionMatrix(w, h),
            )
            ray?.let {
                Vec3(
                    (it.origin.x + it.direction.x * 3.5f).coerceIn(1f, 255f),
                    (it.origin.y + it.direction.y * 3.5f).coerceIn(1f, 255f),
                    (it.origin.z + it.direction.z * 3.5f).coerceIn(0.5f, 4095f),
                )
            }
        } else {
            null
        }
        val launchRez: (Vec3?) -> Unit = { rezPos ->
            scope.launch {
                val ok = runCatching { session.rezInventoryItem(item, rezPos) }.isSuccess
                onStatusMessage?.invoke(
                    if (ok) "Rezzed '${item.name}' in world." else "Could not rez '${item.name}' — check parcel permissions.",
                )
            }
        }
        if (w > 0 && h > 0) {
            pickAtCanvasPointAsync(dropX.toFloat(), dropY.toFloat()) { hit ->
                launchRez(hit?.hitPoint ?: fallbackPos)
            }
        } else {
            launchRez(fallbackPos)
        }
        return true
    }

    /** One HUD-scale tap (mirror cycle 347, W7): ±[PcHudControls.HUD_SCALE_STEP], clamped [0.4, 1.9]. */
    private fun stepHudScale(up: Boolean) {
        val targetId = selectedHudId() ?: return
        val currentScale = renderer.hudDisplay.transformFor(targetId).scale
        renderer.hudDisplay.setScale(PcHudControls.hudScaleStep(currentScale, up), targetId)
        refreshCamCluster()
    }

    /** One `setMovement` call from the unified locomotion sink (the base's existing dispatch — no new wire protocol). */
    private fun dispatchMovement(dispatch: PcJoystickMovement.Dispatch) {
        session.setMovement(
            forward = dispatch.forward,
            strafe = dispatch.strafe,
            up = dispatch.up,
            yaw = dispatch.yaw,
            fly = dispatch.fly,
            fast = dispatch.fast,
        )
        lastAoLocomotion = buildLocomotionSnapshot(
            forward = dispatch.forward,
            strafe = dispatch.strafe,
            up = dispatch.up,
            turn = lastTurnDir,
            isFlying = dispatch.fly,
            fast = dispatch.fast,
            alwaysRun = locomotionCoordinator.alwaysRun,
            isSeated = seatedTracker.isSeated,
            isGroundSitting = isGroundSitting,
        )
        onAoEvaluate?.invoke(lastAoLocomotion)
    }

    /** Unified keyboard + tap-pulse + joystick tick; replaces the old detached [applyKeys] + [applyJoystick]. */
    private fun applyUnifiedInput(dtSeconds: Float) {
        val axes = worldInput.axes

        // Keyboard camera orbit & zoom (Alt+Arrows, Ctrl+= / Ctrl+-) work in every mode.
        if (axes.lookYaw != 0f || axes.lookPitch != 0f) {
            camera.orbit(axes.lookYaw * 1.6f * dtSeconds, axes.lookPitch * 1.2f * dtSeconds, cameraMode)
        }
        if (axes.zoomDelta != 0f && !camera.mouselook) {
            val zoomFactor = if (axes.zoomDelta > 0f) 1f - 0.9f * dtSeconds else 1f + 0.9f * dtSeconds
            camera.zoomBy(zoomFactor.coerceIn(0.8f, 1.25f))
        }

        // In Flycam (FREE_PAN), WASD/arrows/E/C pan the camera freely without moving the avatar.
        if (cameraMode == PcCameraMode.FREE_PAN) {
            worldInput.drainMovementPulses()
            val speed = (if (locomotionCoordinator.alwaysRun) 24f else 12f) * dtSeconds
            val f = axes.moveForward * speed
            val r = -axes.moveStrafe * speed + -axes.turnYaw * speed
            val u = axes.moveUp * speed
            if (f != 0f || r != 0f || u != 0f) {
                camera.move(f, r, u)
            }
            return
        }

        locomotionCoordinator.drainPulses(worldInput.drainMovementPulses())
        val activeJoystick = if (joystickPanel.isVisible) joystickState else PcTouchJoystickState.NEUTRAL
        val merged = locomotionCoordinator.mergeInputs(axes, activeJoystick)
        if (merged.turnOrbitPulseRad != 0f) {
            camera.orbit(merged.turnOrbitPulseRad, 0f, cameraMode)
        }
        lastTurnDir = PcJoystickMovement.turnDir(merged.joystickState.turnRate)
        joystickSink.tick(
            state = merged.joystickState,
            dtSeconds = dtSeconds,
            bodyYaw = session.bodyYawRadians,
            onOrbitCamera = { deltaYaw ->
                if (cameraMode.couplesAvatarHeading) {
                    camera.orbit(deltaYaw, 0f, cameraMode)
                }
            },
            onDispatch = { dispatch -> dispatchMovement(dispatch) },
            up = merged.upDir,
            fly = merged.fly,
            alwaysRun = merged.alwaysRun,
        )
        if (cameraMode == PcCameraMode.ORBIT || cameraMode == PcCameraMode.MOUSELOOK) {
            followAvatarTarget()
        }
    }

    /**
     * Apply the Settings tab's shadow-detail level to the live
     * renderer (design §6, E-3 spot shadows, mirror cycle 25): the
     * viewer's `RenderShadowDetail` — 0 None, 1 Sun/Moon, 2 Sun/Moon +
     * Projectors — clamped 0..2. Takes effect on the next light sync
     * (the scene-version / 500 ms cadence), no restart. Level 1 is
     * currently a no-op (sun shadows are a later gap). Safe before the
     * first frame: the field applies whenever the next sync runs. The
     * bridge renders no shadow maps — the level gates the winner
     * SELECTION only; the Filament shadow-map application is the
     * WinUI 3 shell's M3 remainder (see SpotShadow.kt).
     */
    fun applyShadowDetail(detail: Int) {
        renderer.shadowDetail = clampShadowDetail(detail)
    }

    /**
     * Apply the Settings tab's glow/bloom switch (design §6, E-5,
     * mirror cycle 45) to the live renderer: the viewer's `RenderGlow`
     * — on is the viewer default. Takes effect on the next glow sync
     * (the applied-options gate in [GlowSync] — the options only move
     * when the flag flips), no restart. Safe before the first frame:
     * the field applies whenever the next frame runs. The bridge
     * renders no bloom pass — the flag gates the RESOLVED OPTIONS +
     * post-processing state only (K-M45-1); the Filament bloom
     * application is the WinUI 3 shell's M3 remainder (see Glow.kt).
     */
    fun applyGlowOn(on: Boolean) {
        renderer.glowOn = on
    }

    /** Apply the persisted Disable Camera Constraints toggle to the live [OrbitCamera]. */
    fun applyDisableCameraConstraints(disabled: Boolean) {
        camera.disableCameraConstraints = disabled
    }

    /**
     * Apply a Quick-Prefs draw-distance change to the live renderer
     * (16–512 m, aligned with [LodUi.clampDrawDistance] and [AppConfig]):
     * the value lands in the renderer's field and takes effect on the
     * next frame, exactly like [applyLodSettings] but for the one
     * value (the Settings LOD row still owns the full triple).
     * Safe before the first frame: the field applies whenever the
     * next frame runs.
     */
    fun applyDrawDistanceMeters(meters: Float) {
        renderer.drawDistance = LodUi.clampDrawDistance(meters.roundToInt())
    }

    /**
     * Apply the Settings tab's Graphics section to the live renderer
     * (design §6, mirror cycle 116): the trunk's `ViewerHost` →
     * `WorldRenderer` wiring. Delegates to
     * [SceneRenderer.applyRenderSettings]; takes effect on the next
     * frame. Safe before the first frame: the fields apply whenever
     * the next frame runs. The bridge renders no Filament dynamic
     * resolution — the resolved profile is published state only (see
     * [SceneRenderer.lastRenderResolutionProfile]).
     */
    fun applyRenderSettings(settings: PcRenderOptimization.PcRenderSettings) {
        applyView3DRenderSettings(renderer, ::setPredictivePreloadEnabled, settings)
    }

    /**
     * One-line live render status for the Settings Graphics section:
     * the resolved V-Sync badge + render-scale ceiling from the last
     * frame, or "—" before the first frame (no measurement claimed
     * before one exists). Predictive-preload telemetry reads 0 until
     * the preloader lands (D116-11) — the line says so rather than
     * showing a bare 0.
     */
    fun graphicsStatusLine(): String {
        val decision = renderer.lastVSyncDecision
        val profile = renderer.lastRenderResolutionProfile
        val preload = texturePreloader.telemetry.value
        val preloadSummary = if (preload.enabled) {
            "predictive preloading: on (${preload.totalMipsQueued} queued, ${preload.totalMipsDecoded} decoded mips)"
        } else {
            "predictive preloading: off (${preload.totalMipsQueued} queued, ${preload.totalMipsDecoded} decoded mips)"
        }
        if (decision == null || profile == null) return "V-Sync: — · render scale: — (no frame yet) · $preloadSummary"
        val scale = "${(profile.maxScale * 100).toInt()}% max scale" +
            if (profile.enabled) " · dynamic resolution on (min ${(profile.minScale * 100).toInt()}%)" else " · dynamic resolution off"
        return "V-Sync: ${decision.statusBadge} · $scale · $preloadSummary"
    }

    /**
     * Apply the Settings tab's "Show HUD Attachments" switch (HUD
     * contract §7) to the live renderer: OFF skips the overlay pass
     * AND the HUD hit-test in [installInput], so taps fall through to
     * orbit/world untouched. Takes effect on the next frame/press.
     */
    fun applyShowHudAttachments(show: Boolean) {
        renderer.showHudAttachments = show
    }

    /**
     * Refresh the overlay label from the renderer's published histogram,
     * at most once a second (spec §4.3 — never per-frame UI churn).
     * Before the first frame the histogram is null and the strip shows
     * "—", not zeros. The second line is always "No selection" this
     * cycle: the per-object card is specified-not-shipped (O-LOD-UI-3).
     */
    private fun updateLodDebugLabel(force: Boolean = false) {
        if (!showLodDebug) return
        val now = System.currentTimeMillis()
        if (!force && now - lastLodPollMs < LodUi.HISTOGRAM_POLL_MS) return
        lastLodPollMs = now
        val histogram = renderer.lastLodHistogram
        val factor = renderer.lodFactor
        val distance = renderer.drawDistance
        SwingUtilities.invokeLater {
            lodDebugLabel.text = "<html>MESH LOD — ${LodUi.formatLodHistogram(histogram)}<br>" +
                "No selection — object selection does not exist yet · LOD factor ${LodUi.formatLodFactor(factor)} · draw distance $distance m</html>"
        }
    }

    /**
     * Drive the 3D view from a resolved [CameraState] (U-61 live-camera
     * drive): the orbit camera takes the preset's eye + focus, and the
     * projection takes the preset's FoV. This sets the camera once — it
     * does not lock it: drag / wheel / WASD keep working afterwards, and
     * the next frame the render loop's `centredOnAvatar` follow does not
     * run (it only centres once, at startup). No-op-safe when called
     * before the first frame; the FoV applies on the next frame.
     */
    fun applyCameraState(state: CameraState) {
        rlvaGates?.let { gates ->
            val snapshot = gates.renderSnapshot()
            camera.applyDistanceLimits(snapshot.minCameraDistanceMeters, snapshot.maxCameraDistanceMeters)
        }
        camera.lookFrom(state.position, state.focus)
        renderer.fovRadians = state.fovRadians
        syncRlvaState()
    }

    private fun installInput() {
        // The 3D view is a focusable accessibility container with a
        // stable spoken name (spec S1/V1 — Android's "3D World
        // Viewport"): Swing's AccessibleContext is the bridge's
        // UIA-ish surface; the WinUI shell exposes the same name
        // through its AutomationPeer.
        canvas.accessibleContext.accessibleName = "3D World Viewport"
        canvas.accessibleContext.accessibleDescription =
            "3D world viewport. HUD and world objects are exposed as accessible buttons."
        var lastX = 0
        var lastY = 0
        var leftPressX = 0
        var leftPressY = 0
        var leftPressWasWorld = false
        canvas.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                leftPressWasWorld = false
                if (e.button == MouseEvent.BUTTON1) {
                    leftPressX = e.x
                    leftPressY = e.y
                }
                // W3 (cycle 346): a press on the world view takes
                // keyboard focus back (Android's onViewportTouchDown
                // → requestViewportFocus(clearComposeFocus = true)).
                requestViewportFocus(clearComposeFocus = true)
                // Multi-HUD hit-test-before-drag routing:
                // Left-clicks capture PcPointerOwner.HUD ONLY when the press
                // hits a visible HUD face (via CPU ray picking) or when HUD
                // edit/move mode is active. Clicking empty viewport space while
                // HUDs are visible falls through to world camera orbit.
                val hudShown = renderer.showHudAttachments &&
                    renderer.hudDisplay.visibleHudIds.isNotEmpty()
                val hudEditMode = hudShown && renderer.hudDisplay.hudEditMode
                val hudHit = e.button == MouseEvent.BUTTON1 &&
                    !hudEditMode &&
                    renderer.handleHudPress(session, e.x, e.y, canvas.width, canvas.height)
                val owner = pointerRouter.press(
                    button = e.button,
                    hudHit = hudHit,
                    hudShown = hudShown,
                    shiftDown = e.isShiftDown,
                    x = e.x,
                    y = e.y,
                    altDown = e.isAltDown,
                    ctrlDown = e.isControlDown,
                    hudEditMode = hudEditMode,
                )
                when (owner) {
                    PcPointerOwner.HUD -> return
                    PcPointerOwner.NONE -> return
                    PcPointerOwner.WORLD_ALT_ORBIT -> {
                        lastX = e.x; lastY = e.y
                        pickAtCanvasPointAsync(e.x.toFloat(), e.y.toFloat()) { hit ->
                            if (hit != null) {
                                camera.target = hit.hitPoint
                                setPcCameraMode(PcCameraMode.FOCUS)
                            }
                        }
                    }
                    else -> {
                        lastX = e.x; lastY = e.y
                        if (e.button == MouseEvent.BUTTON1 && !e.isShiftDown && !e.isAltDown && !e.isControlDown) {
                            leftPressWasWorld = true
                        }
                    }
                }
            }

            override fun mouseReleased(e: MouseEvent) {
                val prevOwner = pointerRouter.release()
                lastX = e.x; lastY = e.y
                val clickX = e.x
                val clickY = e.y
                val shiftDown = e.isShiftDown
                val wasLeftMediaTap = leftPressWasWorld && e.button == MouseEvent.BUTTON1 &&
                    abs(clickX - leftPressX) <= 6 && abs(clickY - leftPressY) <= 6
                if (pointerRouter.lastReleaseWasTap && prevOwner == PcPointerOwner.WORLD_DRAG) {
                    leftPressWasWorld = false
                    pickAtCanvasPointAsync(clickX.toFloat(), clickY.toFloat()) { hit ->
                        if (hit != null) {
                            val label = if (shiftDown) {
                                selectionModel.toggleSelect(hit.localId)
                                hit.fullId?.let { session.propertiesStore[it]?.name }?.takeIf { it.isNotBlank() }
                                    ?: "Object #${hit.localId}"
                            } else {
                                selectPickedHit(hit).displayName()
                            }
                            scope.launch { runCatching { session.inspectObject(hit.localId) } }
                            onStatusMessage?.invoke("Selected $label (#${hit.localId}).")
                            val fullId = hit.fullId
                            if (wasLeftMediaTap && fullId != null && hasSharedMedia?.invoke(fullId) == true) {
                                onOpenSharedMedia?.invoke(fullId, 0)
                            }
                        } else if (!shiftDown) {
                            selectionModel.clear()
                        }
                    }
                } else if (pointerRouter.lastReleaseWasRightTap) {
                    pickAtCanvasPointAsync(clickX.toFloat(), clickY.toFloat()) { hit ->
                        if (hit != null && canvas.isShowing) {
                            if (hit.localId !in selectionModel.selectedLocalIds) {
                                selectPickedHit(hit)
                            }
                            showWorldObjectContextMenu(hit, clickX, clickY)
                        }
                    }
                } else if (wasLeftMediaTap) {
                    leftPressWasWorld = false
                    pickAtCanvasPointAsync(clickX.toFloat(), clickY.toFloat()) { hit ->
                        val fullId = hit?.fullId
                        if (fullId != null && hasSharedMedia?.invoke(fullId) == true) {
                            onOpenSharedMedia?.invoke(fullId, 0)
                        }
                    }
                }
                leftPressWasWorld = false
            }
        })
        transferHandler = PcViewportDropRezHandler(::handleInventoryDrop)
        java.awt.dnd.DropTarget(
            canvas,
            java.awt.dnd.DnDConstants.ACTION_COPY,
            object : java.awt.dnd.DropTargetAdapter() {
                override fun drop(dtde: java.awt.dnd.DropTargetDropEvent) {
                    val t = dtde.transferable
                    val supported = t.isDataFlavorSupported(PcViewportRezDragPayload.FLAVOR) ||
                        t.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.stringFlavor)
                    if (!supported) {
                        dtde.rejectDrop()
                        return
                    }
                    dtde.acceptDrop(java.awt.dnd.DnDConstants.ACTION_COPY)
                    val payload = runCatching {
                        when {
                            t.isDataFlavorSupported(PcViewportRezDragPayload.FLAVOR) ->
                                t.getTransferData(PcViewportRezDragPayload.FLAVOR) as? PcViewportRezDragPayload
                            else ->
                                (t.getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String)
                                    ?.let(PcViewportRezDragPayload::decode)
                        }
                    }.getOrNull()
                    val pt = dtde.location
                    val ok = payload != null && handleInventoryDrop(payload, pt.x, pt.y)
                    dtde.dropComplete(ok)
                }
            },
            true,
        )
        canvas.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val delta = pointerRouter.dragDelta(e.x, e.y)
                if (delta == null) { lastX = e.x; lastY = e.y; return }
                val (dx, dy) = delta
                lastX = e.x; lastY = e.y
                if (pointerRouter.owner == PcPointerOwner.HUD) {
                    if (renderer.hudDisplay.hudEditMode) {
                        val targetId = selectedHudId()
                        val cur = if (targetId != null) {
                            renderer.hudDisplay.transformFor(targetId)
                        } else {
                            renderer.hudDisplay.activeTransform()
                        }
                        val nextX = PcHudControls.hudPanOffset(cur.offsetX, dx, canvas.height)
                        val nextY = PcHudControls.hudPanOffset(cur.offsetY, dy, canvas.height)
                        renderer.hudDisplay.setOffset(nextX, nextY, targetId)
                    }
                    return
                }
                applyCameraDrag(dx, dy, forcePan = pointerRouter.isPan)
            }
        })
        canvas.addMouseWheelListener { e: MouseWheelEvent ->
            rlvaGates?.let { gates ->
                val snapshot = gates.renderSnapshot()
                camera.applyDistanceLimits(snapshot.minCameraDistanceMeters, snapshot.maxCameraDistanceMeters)
            }
            camera.zoomBy(if (e.wheelRotation > 0) 1.12f else 1f / 1.12f)
            syncRlvaState()
        }
        canvas.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                val repeat = e.keyCode in pressedKeys
                pressedKeys += e.keyCode
                val consumed = worldInput.dispatchKeyDirect(
                    e.keyCode,
                    down = true,
                    shift = e.isShiftDown,
                    ctrl = e.isControlDown,
                    alt = e.isAltDown,
                    repeat = repeat,
                )
                if (consumed) e.consume()
            }

            override fun keyReleased(e: KeyEvent) {
                pressedKeys -= e.keyCode
                val consumed = worldInput.dispatchKeyDirect(
                    e.keyCode,
                    down = false,
                    shift = e.isShiftDown,
                    ctrl = e.isControlDown,
                    alt = e.isAltDown,
                )
                if (consumed) e.consume()
            }
        })
        canvas.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                // The 3D viewport holds keyboard focus: world keys are
                // live (PcWorldInputController.viewportFocused).
                worldInput.viewportFocused = true
            }

            override fun focusLost(e: FocusEvent) {
                worldInput.viewportFocused = false
                pressedKeys.clear()
                locomotionCoordinator.cancelAll()
                joystickSink.release(locomotionCoordinator.isFlying) { dispatch -> dispatchMovement(dispatch) }
            }
        })
    }

    fun start() {
        if (running) return
        running = true
        worldInput.worldActive = true
        // W3 (cycle 346): the surface is attached — take viewport
        // focus for the world view (Android requests focus on surface
        // attach/update); a no-op until the canvas is showing.
        requestViewportFocus()
        renderThread = Thread({
            var last = System.currentTimeMillis()
            while (running) {
                val now = System.currentTimeMillis()
                val dt = ((now - last).coerceAtMost(100)) / 1000f
                last = now
                if (canvas.isDisplayable && canvas.isShowing) {
                    val frameStartNs = System.nanoTime()
                    if (!centredOnAvatar) centreOnAvatar()
                    applyUnifiedInput(dt)
                    rlvaGates?.let { gates ->
                        val snapshot = gates.renderSnapshot()
                        camera.applyDistanceLimits(snapshot.minCameraDistanceMeters, snapshot.maxCameraDistanceMeters)
                        val sphere = snapshot.visionSphere
                        val dist = camera.distance
                        if (rlvaOverlayDispatchGate.shouldDispatch(sphere, dist, visionSphereOverlay.isVisible)) {
                            SwingUtilities.invokeLater { visionSphereOverlay.updateState(sphere, dist) }
                        }
                    }
                    tickPredictivePreloader(now)
                    try {
                        canvas.render()
                        glSurfaceCreated = true
                        val tripped = renderHealth.onFrameRendered(renderer.isGlReady)
                        if (tripped) {
                            running = false
                            worldInput.worldActive = false
                            showRecoveryOverlay(
                                renderHealth.fatalMessage
                                    ?: "3D graphics shaders could not be initialized on this device.",
                            )
                            break
                        }
                        if (!renderer.isGlReady) {
                            if (!sleepUnlessStopped(250)) break
                            continue
                        }
                    } catch (t: Throwable) {
                        val plain = plainRenderError(t)
                        val diag = "${t.javaClass.simpleName}: ${t.message ?: "no detail"}"
                        AppLog.error("3D view render exception: $diag", t)
                        noteRenderError(plain, t)
                        val tripped = renderHealth.onFrameException(plain, diag)
                        if (tripped) {
                            running = false
                            worldInput.worldActive = false
                            showRecoveryOverlay(plain)
                            break
                        }
                        if (!sleepUnlessStopped(250)) break
                        continue
                    }
                    frames++
                    if (now - fpsStamp >= 500) {
                        fps = (frames * 1000 / (now - fpsStamp).coerceAtLeast(1)).toInt()
                        onFpsSample?.invoke(fps)
                        frames = 0
                        fpsStamp = now
                        val stats = renderHealth.statusSummary(renderer.lastStats)
                        val preloadTelemetry = texturePreloader.telemetry.value
                        val overlay = resolvePcRenderStatsOverlay(perfMonitorVisible, showRenderStats)
                        updateLodDebugLabel()
                        SwingUtilities.invokeLater {
                            statusLabel.text = if (stats.isEmpty()) "3D view" else "$stats — $fps fps"
                            val showStrip = overlay == PcRenderStatsOverlay.COMPACT_STRIP
                            renderStatsStripLabel.isVisible = showStrip
                            if (showStrip) {
                                val statsPart = if (stats.isEmpty()) "—" else stats
                                renderStatsStripLabel.text =
                                    "STATS · $fps fps · $statsPart · mips q:${preloadTelemetry.totalMipsQueued}/d:${preloadTelemetry.totalMipsDecoded}"
                            }
                            // Mirror cycle 347, W7: the Cam cluster's
                            // HUD-scale row follows the worn HUD (it
                            // hides when no HUD is worn) and its label
                            // follows the live scale — refreshed on the
                            // same 500 ms tick as the status strip.
                            refreshCamCluster()
                        }
                    }
                    // Mirror cycle 339: the client-side AO stand-cycle
                    // ticker (Android's 1 s evaluateAoNow loop) — the
                    // last locomotion re-evaluates so a held stand
                    // cycles on schedule even with no new input.
                    if (now - lastAoTickMs >= 1_000L) {
                        lastAoTickMs = now
                        // Mirror cycle 354: refresh the seated flag
                        // from scene parenting on the same tick
                        // (Android's followOwnAvatar — the base
                        // exposes session.scene + session.selfId).
                        // Only a CHANGED seated value rebuilds the
                        // snapshot, so a steady stand re-evaluates
                        // exactly as before.
                        val selfId = session.selfId
                        val parented = selfId?.let { id ->
                            session.scene.findByFullId(id)?.parentId != 0L
                        } ?: false
                        val seatedNow = seatedTracker.onSceneParented(parented, now)
                        if (seatedNow != lastAoLocomotion.isSeated) {
                            lastAoLocomotion = lastAoLocomotion.copy(isSeated = seatedNow)
                        }
                        onAoEvaluate?.invoke(lastAoLocomotion)
                    }
                    val paceSleepMs = computeFramePaceSleepMs(
                        elapsedNs = System.nanoTime() - frameStartNs,
                        vsyncEnabled = swapInterval > 0,
                        batterySaverEnabled = renderer.batterySaverEnabled,
                        targetFps = renderer.lastVSyncDecision?.targetFps ?: 60f,
                    )
                    if (paceSleepMs > 0L) {
                        if (!sleepUnlessStopped(paceSleepMs)) break
                    } else if (Thread.interrupted()) {
                        break
                    }
                } else {
                    if (!sleepUnlessStopped(120)) break
                }
            }
        }, "linkpoint-3d-render").apply { isDaemon = true; start() }
    }

    /**
     * Queue a render-thread snapshot capture for the next `paintGL()` pass.
     * Fails immediately when the 3D canvas is not running or not currently showing.
     */
    fun requestSnapshot(includeHud: Boolean, onResult: (Result<PcCapturedSnapshot>) -> Unit) {
        if (!running || !canvas.isDisplayable || !canvas.isShowing) {
            onResult(
                Result.failure(
                    IllegalStateException("3D viewport is not currently visible — switch to the 3D view or use Docked layout to capture."),
                ),
            )
            return
        }
        val prev = pendingSnapshot.getAndSet(PendingSnapshotRequest(includeHud, onResult))
        prev?.onResult(Result.failure(IllegalStateException("Snapshot request superseded by a newer capture.")))
    }

    /** True when the 3D canvas is running and currently showing on screen. */
    fun isViewportShowing(): Boolean = running && canvas.isDisplayable && canvas.isShowing

    override fun removeNotify() {
        pickCoordinator.cancelPending()
        super.removeNotify()
    }

    fun stop() {
        running = false
        unsubscribeSelection?.invoke()
        unsubscribeSelection = null
        pickCoordinator.cancelPending()
        rlvaOverlayDispatchGate.reset()
        resetPredictivePreloaderState()
        lastPreloadRegionHandle = null
        worldInput.worldActive = false
        locomotionCoordinator.cancelAll()
        joystickPanel.release()
        joystickState = PcTouchJoystickState.NEUTRAL
        joystickSink.release(locomotionCoordinator.isFlying) { dispatch -> dispatchMovement(dispatch) }
        val thread = renderThread
        renderThread = null
        pendingSnapshot.getAndSet(null)?.onResult(
            Result.failure(IllegalStateException("3D viewport stopped before snapshot capture completed.")),
        )
        if (thread != null) {
            // The interrupt is the loop's normal stop signal (its sleeps
            // read it as "exit quietly" via sleepUnlessStopped). Wait
            // for the loop to leave the canvas, so no render call is in
            // flight when AWT later disposes it; the loop's sleeps are
            // interruptible, so this is milliseconds in practice, and
            // the cap keeps a wedged frame from hanging the logout.
            thread.interrupt()
            if (thread !== Thread.currentThread()) {
                runCatching { thread.join(1_000) }
            }
        }
        // Release session mesh, sculpt, and predictive mip CPU caches after
        // the render loop exits (leaving AWT canvas disposal solely to removeNotify below).
        mipPrefetcher.clear()
        meshFetcher.clear()
        sculptGeometryWorker.clear()
        sculptFetcher.clear()
        // Deliberately NO canvas dispose here (6.0.3). 6.0.1 funnelled
        // an explicit disposeCanvas() through the OnceOnly guard, which
        // fixed 6.0.0's double-dispose Java NPE — but on Joe's PC the
        // surviving explicit dispose crashed the whole JVM natively
        // (hs_err_pid18096.log, 2026-11-30 15:21 CST):
        // EXCEPTION_ACCESS_VIOLATION in JAWT_FreeDrawingSurface on the
        // EDT, stop() → disposeCanvas() → PlatformWin32GLCanvas.dispose.
        // By the time stop() runs, the canvas's JAWT drawing surface is
        // already invalid, and freeing it faults. Canvas disposal now
        // has exactly one owner — AWT's removeNotify path, reached when
        // the session frame disposes the component — landing in the
        // gated disposeCanvas override above: exactly once, and only
        // when a surface actually exists.
    }

    private fun showRecoveryOverlay(plainReason: String) {
        SwingUtilities.invokeLater {
            recoveryOverlay.setReason(plainReason)
            centerCards.show(centerHost, CARD_RECOVERY)
            statusLabel.text = "3D view paused — recovery options available"
            centerHost.revalidate()
            centerHost.repaint()
        }
    }

    private fun retry3DView() {
        stop()
        renderHealth.resetForRetry()
        SwingUtilities.invokeLater {
            centerCards.show(centerHost, CARD_CANVAS)
            statusLabel.text = "Retrying 3D view…"
            centerHost.revalidate()
            centerHost.repaint()
            start()
        }
    }

    private fun continueIn2DMode() {
        stop()
        SwingUtilities.invokeLater {
            recoveryOverlay.setFeedback("Switched to 2D / Chat mode. You can retry 3D anytime.")
            statusLabel.text = "2D / Chat mode active"
            onContinueIn2DMode?.invoke()
        }
    }

    private fun copyDiagnosticsToClipboard() {
        val report = format3dDiagnostics(
            version = LINKPOINT_PC_VERSION,
            regionName = session.region.value?.name ?: "",
            failureCount = renderHealth.consecutiveFailures,
            lastError = renderHealth.lastDiagnostics.ifBlank { renderHealth.fatalMessage.orEmpty() },
            logFilePath = AppLog.file.absolutePath,
        )
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(report), null)
        }.onSuccess {
            recoveryOverlay.setFeedback("Diagnostics copied to clipboard.")
        }.onFailure { err ->
            AppLog.error("Failed to copy 3D diagnostics to clipboard", err)
            recoveryOverlay.setFeedback("Could not access clipboard. Full log saved at ${AppLog.file.name}.")
        }
    }

    companion object {
        private const val CARD_CANVAS = "canvas"
        private const val CARD_RECOVERY = "recovery"
    }
}
