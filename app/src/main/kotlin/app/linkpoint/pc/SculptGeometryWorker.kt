package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async

/**
 * Background sculpt geometry worker for the desktop bridge.
 *
 * Wraps the base [SculptFetcher] (which fetches and decodes sculpt map J2K
 * images) and executes [Sculpt.build] on [decodeDispatcher] so the OpenGL
 * render thread never runs CPU sculpt grid generation. Completed [MeshFace]s
 * are held in a byte-budgeted LRU cache and can be dropped via [release]
 * immediately after GPU upload.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SculptGeometryWorker(
    private val imageRequest: (Uuid) -> Boolean,
    private val imagePeek: (Uuid) -> J2kImage?,
    private val scope: CoroutineScope,
    maxBuiltBytes: Long = DEFAULT_MAX_BUILT_BYTES,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    constructor(
        sculptFetcher: SculptFetcher,
        scope: CoroutineScope,
        maxBuiltBytes: Long = DEFAULT_MAX_BUILT_BYTES,
        decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(
        imageRequest = { sculptFetcher.request(it) },
        imagePeek = { sculptFetcher.peek(it) },
        scope = scope,
        maxBuiltBytes = maxBuiltBytes,
        decodeDispatcher = decodeDispatcher,
    )

    private class BuiltEntry(
        val deferred: Deferred<Result<MeshFace>>,
        var bytes: Long = 0L,
        var accounted: Boolean = false,
    )

    private val lock = Any()
    private val maxBuiltBytes: Long = maxBuiltBytes.coerceAtLeast(1L)
    private val built = LinkedHashMap<Pair<Uuid, Int>, BuiltEntry>(64, 0.75f, true)
    private var builtBytesUsed: Long = 0L

    /** Number of built (or in-flight) sculpt entries currently tracked. */
    val builtEntryCount: Int get() = synchronized(lock) { built.size }

    /** Exact CPU bytes currently held for completed sculpt [MeshFace]s. */
    val builtBytes: Long get() = synchronized(lock) { builtBytesUsed }

    /**
     * Request the sculpt map and, once its [J2kImage] has arrived, schedule
     * [Sculpt.build] on [decodeDispatcher]. Returns the build [Deferred] once
     * scheduled, or null while the sculpt map image is still pending.
     */
    fun request(assetId: Uuid, sculptType: Int): Deferred<Result<MeshFace>>? {
        imageRequest(assetId)
        val key = assetId to sculptType
        synchronized(lock) {
            built[key]?.let { return it.deferred }
        }
        val image = imagePeek(assetId) ?: return null
        lateinit var entry: BuiltEntry
        val job = scope.async(decodeDispatcher, start = CoroutineStart.LAZY) {
            val result = runCatching { Sculpt.build(image, sculptType) }
            result.getOrNull()?.let { face ->
                val size = GeometryEviction.cpuFaceBytes(face)
                synchronized(lock) {
                    if (built[key] === entry) {
                        builtBytesUsed += size - entry.bytes
                        entry.bytes = size
                        entry.accounted = true
                        evictBuiltLocked(protectKey = key)
                    }
                }
            }
            result
        }
        entry = BuiltEntry(job)
        val winner = synchronized(lock) {
            built[key]?.let { return@synchronized it.deferred }
            built[key] = entry
            null
        }
        if (winner != null) {
            job.cancel()
            return winner
        }
        job.start()
        return job
    }

    /**
     * Strictly non-blocking lookup: returns the built [MeshFace] if ready, or
     * null while pending, failed, or missing. Never calls [Sculpt.build].
     */
    fun peek(assetId: Uuid, sculptType: Int): MeshFace? {
        val key = assetId to sculptType
        val entry = synchronized(lock) { built[key] } ?: return null
        return if (entry.deferred.isCompleted) entry.deferred.getCompleted().getOrNull() else null
    }

    /** Drop a completed successful built [MeshFace] after GPU upload to free CPU memory. */
    fun release(assetId: Uuid, sculptType: Int) {
        val key = assetId to sculptType
        synchronized(lock) {
            val entry = built[key] ?: return
            if (entry.deferred.isCompleted && entry.deferred.getCompleted().isSuccess) {
                built.remove(key)
                builtBytesUsed -= entry.bytes
            }
        }
    }

    /** Cancel in-flight sculpt builds and drop all cached CPU faces. */
    fun clear() {
        val toCancel = synchronized(lock) {
            val jobs = built.values.map { it.deferred }
            built.clear()
            builtBytesUsed = 0L
            jobs
        }
        for (job in toCancel) job.cancel()
    }

    private fun evictBuiltLocked(protectKey: Pair<Uuid, Int>) {
        if (builtBytesUsed <= maxBuiltBytes) return
        val it = built.entries.iterator()
        while (builtBytesUsed > maxBuiltBytes && it.hasNext()) {
            val (key, entry) = it.next()
            if (key == protectKey) continue
            if (!entry.accounted || entry.bytes <= 0L) continue
            it.remove()
            builtBytesUsed -= entry.bytes
        }
    }

    companion object {
        /** Default CPU budget for built sculpt faces waiting for GPU upload (16 MiB). */
        const val DEFAULT_MAX_BUILT_BYTES: Long = 16L * 1024 * 1024
    }
}
