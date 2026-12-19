/**
 * Bridge port of the Android trunk's `core/cache/BackgroundAssetCache`
 * (Android 6bb511b5, mirror cycle 121) — write-behind engine, auto-purge
 * monitor, glTF cache, telemetry. DELETE when linkpoint-base lands its own
 * in commonMain (O-C120-BASE).
 *
 * Engine core is a 1:1 port against `PcDiskByteCache` / `PcAssetCacheManager`.
 * Avatar prefetch is SPEC-ONLY (see [PcBackgroundAssetCacheEngine.prefetchAvatarAssets]).
 * Trap T-C120-3: the default scope is a daemon thread; a real UI wiring
 * should supply an app-lifetime scope. `attachDiskCache()` must be called
 * or the engine runs memory-only — here `start()` attaches the hooks.
 * Trap T-C120-12 (trunk T12): `stop()` drops pending writes without
 * draining — callers must `flushPendingWrites()` first.
 */
package app.linkpoint.pc

import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.SceneStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Live telemetry emitted by [PcBackgroundAssetCacheEngine] for diagnostics and Settings UI.
 */
data class PcBackgroundCacheTelemetry(
    val running: Boolean = false,
    val pendingWrites: Int = 0,
    val completedWrites: Long = 0L,
    val bytesWrittenInBackground: Long = 0L,
    val avatarAssetsPrefetched: Long = 0L,
    val gltfAssetsCached: Long = 0L,
    val avatarPrefetchStubCalls: Long = 0L,
    val lastSweepMs: Long = 0L,
    val lastPurge: PcAutoPurgeSummary = PcAutoPurgeSummary(),
)

/**
 * Hooks allowing [PcBackgroundAssetCacheEngine] to proactively warm avatar meshes, glTF PBR
 * materials, textures, sculpts, and animations in the background.
 */
data class PcAvatarPrefetchHooks(
    val requestMesh: (UUID) -> Unit = {},
    val requestMaterial: (UUID) -> Unit = {},
    val peekMaterial: (UUID) -> GltfMaterial? = { null },
    val requestTexture: (UUID) -> Unit = {},
    val requestSculpt: (UUID) -> Unit = {},
    val requestAnim: (UUID) -> Unit = {},
)

/**
 * Background caching, disk-space auto-purging, and avatar-asset warming engine for glTF PBR
 * assets, rigged meshes, animations, textures, and general assets.
 *
 * Responsibilities:
 *  1. **Async Write-Behind:** Offloads disk writes for all [PcAssetCacheManager] buckets onto a
 *     dedicated IO coroutine queue while keeping in-flight payloads readable in memory so asset
 *     decoding and avatar rendering never stall on filesystem I/O.
 *  2. **Automatic Disk-Space & High-Water Purging:** Monitors cumulative writes and runs periodic
 *     sweeps invoking [PcAssetCacheManager.autoPurgeIfNeeded], automatically reclaiming older assets
 *     in avatar-preserving bucket order when free disk space or cache utilization crosses thresholds.
 *  3. **Background Avatar Prefetching:** Watches [SceneStore] updates and proactively warms own
 *     avatar and nearby avatars' baked textures, BoM skin slots, rigged meshes, glTF materials
 *     (plus their PBR channel textures), and `.anim` clips before the render loop blocks on them.
 *  4. **glTF Conversion Disk Cache:** Persists converted `.glb` / `.gltf` assets in
 *     [PcAssetCacheManager.gltfAssets] keyed by content hash so repeat previews/uploads are instant.
 */
class PcBackgroundAssetCacheEngine(
    private val cacheManager: PcAssetCacheManager,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sweepIntervalMs: Long = DEFAULT_SWEEP_INTERVAL_MS,
    private val writePurgeThresholdBytes: Long = DEFAULT_WRITE_PURGE_THRESHOLD_BYTES,
    private val onOverviewChanged: ((PcCacheOverview) -> Unit)? = null,
) {
    private data class PendingKey(val bucket: PcCacheBucket, val key: String)

    private data class WriteRequest(
        val bucket: PcCacheBucket,
        val cache: PcDiskByteCache,
        val key: String,
        val data: ByteArray,
        val timestampMs: Long,
    )

    private val pendingWrites = ConcurrentHashMap<PendingKey, ByteArray>()
    private val writeQueue = Channel<WriteRequest>(
        capacity = MAX_PENDING_WRITE_QUEUE,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    private val sweepSignals = Channel<Boolean>(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val bytesSinceLastSweep = AtomicLong(0L)
    private val completedWrites = AtomicLong(0L)
    private val bytesWrittenTotal = AtomicLong(0L)
    private val avatarPrefetchedTotal = AtomicLong(0L)
    private val gltfCachedTotal = AtomicLong(0L)
    private val avatarPrefetchStubCalls = AtomicLong(0L)

    private val _telemetry = MutableStateFlow(PcBackgroundCacheTelemetry())
    val telemetry: StateFlow<PcBackgroundCacheTelemetry> = _telemetry.asStateFlow()

    private var writerJob: Job? = null
    private var monitorJob: Job? = null
    private var prefetchJob: Job? = null

    /**
     * Attach non-blocking write-behind hooks to every managed [PcDiskByteCache] and start the
     * background writer and periodic disk-space auto-purge monitor.
     */
    fun start() {
        if (writerJob?.isActive == true) return
        attachCacheHooks()

        writerJob = scope.launch(ioDispatcher) {
            for (req in writeQueue) {
                val pk = PendingKey(req.bucket, req.key)
                try {
                    req.cache.putImmediate(req.key, req.data, req.timestampMs)
                    completedWrites.incrementAndGet()
                    bytesWrittenTotal.addAndGet(req.data.size.toLong())
                    if (req.bucket == PcCacheBucket.GLTF_ASSETS) {
                        gltfCachedTotal.incrementAndGet()
                    }
                    if (bytesSinceLastSweep.addAndGet(req.data.size.toLong()) >= writePurgeThresholdBytes) {
                        bytesSinceLastSweep.set(0L)
                        sweepSignals.trySend(false)
                    }
                } finally {
                    pendingWrites.remove(pk, req.data)
                    publishTelemetry()
                }
            }
        }

        monitorJob = scope.launch(ioDispatcher) {
            // Initial startup sweep clears stale assets or low-disk overflow from previous sessions.
            runSweepInternal(force = false)
            while (isActive) {
                var force = false
                val signaled = kotlinx.coroutines.withTimeoutOrNull(sweepIntervalMs) {
                    sweepSignals.receive()
                }
                if (signaled != null) {
                    force = signaled
                }
                runSweepInternal(force = force)
            }
        }

        _telemetry.update { it.copy(running = true) }
    }

    /**
     * Start a low-priority background loop watching [sceneProvider] for avatar/attachment arrivals
     * and warming own avatar + nearby avatars' meshes, glTF materials, textures, and animations.
     */
    fun startAvatarPrefetcher(
        sceneProvider: () -> SceneStore?,
        selfIdProvider: () -> UUID?,
        hooks: PcAvatarPrefetchHooks,
        pollIntervalMs: Long = DEFAULT_PREFETCH_POLL_MS,
    ) {
        prefetchJob?.cancel()
        prefetchJob = scope.launch(ioDispatcher) {
            var lastVersion = -1L
            while (isActive) {
                val scene = sceneProvider()
                if (scene != null) {
                    val v = scene.version
                    if (v != lastVersion) {
                        lastVersion = v
                        prefetchAvatarAssets(scene, selfIdProvider(), hooks)
                    }
                }
                delay(pollIntervalMs)
            }
        }
    }

    /**
     * SPEC-ONLY stub (mirror cycle 121, mirror120 spec §3): the real avatar
     * prefetch needs `AvatarAppearanceResolver.bakedTextureFor` /
     * `resolveTexture`, `AvatarTextureSlots` (HEAD_BAKED 8 / UPPER 9 /
     * LOWER 10 / EYES 11 / SKIRT 12 / HAIR 19 / LEFTARM 20 / LEFTLEG 21 /
     * AUX1 22 / AUX2 23 / AUX3 24, `IMG_INVISIBLE`
     * 38b86f85-2575-52a9-a531-23108d8da837, `IMG_DEFAULT_AVATAR`
     * c228d1cf-4b5d-4ba8-84f4-899a0796aa97) and the trunk's
     * `AvatarAppearanceState` — none of it exists in base commonMain (the
     * Android loop's U-57/U-58 gap). The stub records the invocation in
     * telemetry and returns 0; do NOT reimplement the avatar-appearance
     * surface in the mirror. The poll loop in [startAvatarPrefetcher] still
     * runs so the wiring is proven; it warms nothing until base lands it.
     */
    fun prefetchAvatarAssets(
        scene: SceneStore,
        selfId: UUID?,
        hooks: PcAvatarPrefetchHooks,
        maxAvatars: Int = DEFAULT_PREFETCH_MAX_AVATARS,
    ): Int {
        avatarPrefetchStubCalls.incrementAndGet()
        publishTelemetry()
        return 0
    }

    /**
     * Store a converted or downloaded glTF/GLB binary asset in [PcAssetCacheManager.gltfAssets]
     * using non-blocking background persistence.
     */
    fun cacheGltfAsset(assetKey: String, payloadBytes: ByteArray) {
        if (payloadBytes.isEmpty()) return
        cacheManager.gltfAssets.put("gltf_asset_$assetKey", payloadBytes)
    }

    /** Retrieve a previously cached glTF/GLB binary asset from memory write-behind or disk. */
    fun getCachedGltfAsset(assetKey: String): ByteArray? =
        cacheManager.gltfAssets.get("gltf_asset_$assetKey")

    /** Trigger an immediate background disk-space / high-water purge sweep. */
    suspend fun runMaintenanceNow(forceSweep: Boolean = true): PcAutoPurgeSummary = withContext(ioDispatcher) {
        runSweepInternal(force = forceSweep)
    }

    /** Wait until all currently queued background writes have finished flushing to disk. */
    suspend fun flushPendingWrites() = withContext(ioDispatcher) {
        while (pendingWrites.isNotEmpty()) {
            delay(5L)
        }
        publishTelemetry()
    }

    /** Detach hooks and cancel background coroutines cleanly. */
    fun stop() {
        detachCacheHooks()
        prefetchJob?.cancel(); prefetchJob = null
        monitorJob?.cancel(); monitorJob = null
        writerJob?.cancel(); writerJob = null
        pendingWrites.clear()
        _telemetry.update { it.copy(running = false, pendingWrites = 0) }
    }

    private fun attachCacheHooks() {
        for ((bucket, cache) in cacheManager.allDiskCaches()) {
            cache.pendingReader = { key -> pendingWrites[PendingKey(bucket, key)] }
            cache.backgroundWriter = { key, data, ts -> enqueueWrite(bucket, cache, key, data, ts) }
        }
    }

    private fun detachCacheHooks() {
        for ((_, cache) in cacheManager.allDiskCaches()) {
            cache.pendingReader = null
            cache.backgroundWriter = null
        }
    }

    private fun enqueueWrite(
        bucket: PcCacheBucket,
        cache: PcDiskByteCache,
        key: String,
        data: ByteArray,
        timestampMs: Long,
    ): Boolean {
        if (writerJob?.isActive != true) return false
        val limit = cache.maxBytes()
        if (limit <= 0L || data.size.toLong() > limit) return false
        val copy = data.copyOf()
        val pk = PendingKey(bucket, key)
        pendingWrites[pk] = copy
        val sent = writeQueue.trySend(WriteRequest(bucket, cache, key, copy, timestampMs))
        if (sent.isSuccess) {
            publishTelemetry()
            return true
        }
        // Queue is temporarily saturated: remove pending marker so caller falls back to synchronous write.
        pendingWrites.remove(pk, copy)
        return false
    }

    private fun runSweepInternal(force: Boolean): PcAutoPurgeSummary {
        val now = System.currentTimeMillis()
        val summary = cacheManager.autoPurgeIfNeeded(nowMs = now, forceSweep = force)
        _telemetry.update {
            it.copy(
                pendingWrites = pendingWrites.size,
                completedWrites = completedWrites.get(),
                bytesWrittenInBackground = bytesWrittenTotal.get(),
                avatarAssetsPrefetched = avatarPrefetchedTotal.get(),
                gltfAssetsCached = gltfCachedTotal.get(),
                avatarPrefetchStubCalls = avatarPrefetchStubCalls.get(),
                lastSweepMs = now,
                lastPurge = if (summary.filesRemoved > 0 || summary.diskPressureActive != it.lastPurge.diskPressureActive) {
                    summary
                } else {
                    it.lastPurge
                },
            )
        }
        onOverviewChanged?.invoke(cacheManager.overview())
        return summary
    }

    private fun publishTelemetry() {
        _telemetry.update {
            it.copy(
                pendingWrites = pendingWrites.size,
                completedWrites = completedWrites.get(),
                bytesWrittenInBackground = bytesWrittenTotal.get(),
                avatarAssetsPrefetched = avatarPrefetchedTotal.get(),
                gltfAssetsCached = gltfCachedTotal.get(),
                avatarPrefetchStubCalls = avatarPrefetchStubCalls.get(),
            )
        }
    }

    companion object {
        const val DEFAULT_SWEEP_INTERVAL_MS: Long = 45_000L
        const val DEFAULT_PREFETCH_POLL_MS: Long = 1_500L
        const val DEFAULT_WRITE_PURGE_THRESHOLD_BYTES: Long = 8L * 1024L * 1024L // check disk after every 8 MiB written
        const val MAX_PENDING_WRITE_QUEUE: Int = 128
        const val DEFAULT_PREFETCH_MAX_AVATARS: Int = 24

        /** Compute a deterministic SHA-256 hex cache key for local glTF / Collada inputs and options. */
        fun contentHashKey(payload: ByteArray, salt: String = ""): String {
            val md = MessageDigest.getInstance("SHA-256")
            if (salt.isNotEmpty()) {
                md.update(salt.toByteArray(Charsets.UTF_8))
                md.update(0)
            }
            val digest = md.digest(payload)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val i = b.toInt() and 0xFF
                if (i < 16) sb.append('0')
                sb.append(Integer.toHexString(i))
            }
            return sb.toString()
        }
    }
}
