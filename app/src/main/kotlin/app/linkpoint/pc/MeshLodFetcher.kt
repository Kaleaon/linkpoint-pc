package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpException
import app.linkpoint.core.scene.LlMesh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * LOD-aware mesh fetcher for the bridge app — mirror of the Android trunk's
 * `MeshFetcher` (sessions 234/235, design §6, remote 122e8a05), landed here
 * as mirror cycle 13.
 *
 * Why a bridge-side fetcher instead of the base's `MeshFetcher`: the base
 * snapshot this bridge builds against predates the LOD landing — its
 * `MeshFetcher.peek(id)` decodes highest-first only and caches one decode
 * per id, with no per-LOD entry point. The base's `LlMesh.decode(bytes,
 * preferred)` DOES already take a preferred LOD (preferred-first order),
 * so this fetcher reuses it and mirrors the trunk shape on top of base
 * APIs only: download-once / decode-per-LOD. One asset carries all four
 * LOD blocks, so the raw asset downloads once per id while the decode is
 * per LOD: [request] schedules asynchronous per-LOD decodes on
 * [decodeDispatcher], [peek] is strictly non-blocking, and both the raw
 * download cache and decoded face cache enforce bounded byte-budget LRU
 * eviction. [release] drops decoded CPU faces after GPU upload while keeping
 * raw bytes cached for future LOD transitions.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile exists
 * in this sandbox; the WinUI 3 Filament mesh-LOD switch is a follow-up,
 * recorded spec-only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MeshLodFetcher(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
    maxConcurrent: Int = 4,
    maxDownloadBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
    maxDecodedBytes: Long = DEFAULT_MAX_DECODED_BYTES,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val diskCache: PcDiskByteCache? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private class DownloadEntry(
        val deferred: Deferred<Result<ByteArray>>,
        var bytes: Long = 0L,
        var accounted: Boolean = false,
    )

    private class DecodedEntry(
        val deferred: Deferred<Result<LlMesh.Decoded>>,
        var bytes: Long = 0L,
        var accounted: Boolean = false,
    )

    private val gate = Semaphore(maxConcurrent)
    private val downloadLock = Any()
    private val decodeLock = Any()
    private val maxDownloadBytes: Long = maxDownloadBytes.coerceAtLeast(1L)
    private val maxDecodedBytes: Long = maxDecodedBytes.coerceAtLeast(1L)

    /** Raw asset bytes, downloaded once per id (access-ordered LRU). */
    private val downloads = LinkedHashMap<Uuid, DownloadEntry>(64, 0.75f, true)
    private var downloadBytesUsed: Long = 0L
    private val lastDownloadFailures = LinkedHashMap<Uuid, Throwable>(32, 0.75f, true)

    /** Decoded meshes, one job per (id, preferred LOD) (access-ordered LRU); null LOD means highest available. */
    private val decoded = LinkedHashMap<Pair<Uuid, String?>, DecodedEntry>(64, 0.75f, true)
    private var decodedBytesUsed: Long = 0L
    private val lastDecodeFailures = LinkedHashMap<Pair<Uuid, String?>, Throwable>(32, 0.75f, true)

    /** Number of raw download entries currently cached. */
    val downloadEntryCount: Int get() = synchronized(downloadLock) { downloads.size }

    /** Exact bytes currently held in the raw download cache. */
    val downloadBytes: Long get() = synchronized(downloadLock) { downloadBytesUsed }

    /** Number of per-LOD decoded entries currently cached. */
    val decodedEntryCount: Int get() = synchronized(decodeLock) { decoded.size }

    /** Exact CPU array bytes currently held in the decoded mesh cache. */
    val decodedBytes: Long get() = synchronized(decodeLock) { decodedBytesUsed }

    /** The decoded mesh at the requested LOD if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: Uuid, preferredLod: String? = null): LlMesh.Decoded? {
        val key = id to preferredLod
        val entry = synchronized(decodeLock) { decoded[key] }
        if (entry != null) {
            return if (entry.deferred.isCompleted) entry.deferred.getCompleted().getOrNull() else null
        }
        // No decode job yet: if the download already started, schedule the background decode without blocking.
        val existingDownload = synchronized(downloadLock) { downloads[id]?.deferred }
        if (existingDownload != null) {
            requestWithDownload(key, preferredLod, existingDownload)
        }
        return null
    }

    /** Start (or join) the download and background decode for [preferredLod]. Call every frame for visible meshes; it is cheap once started. */
    fun request(id: Uuid, preferredLod: String? = null): Deferred<Result<LlMesh.Decoded>>? {
        val download = download(id) ?: return null
        val key = id to preferredLod
        synchronized(decodeLock) {
            decoded[key]?.let { return it.deferred }
        }
        return requestWithDownload(key, preferredLod, download)
    }

    private fun requestWithDownload(
        key: Pair<Uuid, String?>,
        preferredLod: String?,
        download: Deferred<Result<ByteArray>>,
    ): Deferred<Result<LlMesh.Decoded>> {
        lateinit var entry: DecodedEntry
        val job = scope.async(decodeDispatcher, start = CoroutineStart.LAZY) {
            try {
                val result = download.await().mapCatching { LlMesh.decode(it, preferredLod) }
                val err = result.exceptionOrNull()
                if (err is CancellationException) throw err
                val mesh = result.getOrNull()
                if (mesh != null) {
                    val size = GeometryEviction.cpuDecodedMeshBytes(mesh)
                    synchronized(decodeLock) {
                        lastDecodeFailures.remove(key)
                        if (decoded[key] === entry) {
                            decodedBytesUsed += size - entry.bytes
                            entry.bytes = size
                            entry.accounted = true
                            evictDecodedLocked(protectKey = key)
                        }
                    }
                } else if (err != null) {
                    synchronized(decodeLock) {
                        if (decoded[key] === entry) {
                            decoded.remove(key)
                        }
                        recordFailureLocked(lastDecodeFailures, key, err)
                    }
                }
                result
            } catch (ce: CancellationException) {
                synchronized(decodeLock) {
                    if (decoded[key] === entry) {
                        decoded.remove(key)
                        decodedBytesUsed -= entry.bytes
                    }
                }
                throw ce
            }
        }
        entry = DecodedEntry(job)
        val winner = synchronized(decodeLock) {
            decoded[key]?.let { return@synchronized it.deferred }
            lastDecodeFailures.remove(key)
            decoded[key] = entry
            null
        }
        if (winner != null) {
            job.cancel()
            return winner
        }
        job.start()
        return job
    }

    private fun download(id: Uuid): Deferred<Result<ByteArray>>? {
        synchronized(downloadLock) {
            downloads[id]?.let { return it.deferred }
        }
        val cap = capability() ?: return null
        lateinit var entry: DownloadEntry
        val cacheKey = meshCacheKey(id)
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                val cachedResult = if (diskCache != null) {
                    val cached = withContext(ioDispatcher) { diskCache.get(cacheKey) }
                    if (cached != null && cached.isNotEmpty()) {
                        val hitCheck = PcBoundedHttp.checkCachedHit(
                            cached.size.toLong(),
                            PcBoundedHttp.MAX_MESH_RESPONSE_BYTES.toLong(),
                        )
                        if (!hitCheck.ok) {
                            Result.failure(IOException(hitCheck.message))
                        } else {
                            Result.success(cached)
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }
                val result = cachedResult ?: gate.withPermit {
                    runCatching {
                        val sep = if (cap.contains('?')) '&' else '?'
                        val r = http.get(
                            "$cap${sep}mesh_id=$id",
                            mapOf("Accept" to "application/vnd.ll.mesh"),
                            60_000,
                            PcBoundedHttp.MAX_MESH_RESPONSE_BYTES,
                        )
                        if (!r.ok) throw HttpException("Mesh $id: HTTP ${r.status}", r.status)
                        if (diskCache != null &&
                            r.status != HTTP_PARTIAL_CONTENT &&
                            PcBoundedHttp.shouldStoreInCache(
                                cacheable = true,
                                status = r.status,
                                bodySize = r.body.size.toLong(),
                                maxCacheableEntryBytes = PcAssetCacheManager.MAX_CACHEABLE_ENTRY_BYTES.toLong(),
                            )
                        ) {
                            withContext(ioDispatcher) { diskCache.put(cacheKey, r.body) }
                        }
                        r.body
                    }
                }
                val err = result.exceptionOrNull()
                if (err is CancellationException) throw err
                val body = result.getOrNull()
                if (body != null) {
                    val size = body.size.toLong()
                    synchronized(downloadLock) {
                        lastDownloadFailures.remove(id)
                        if (downloads[id] === entry) {
                            downloadBytesUsed += size - entry.bytes
                            entry.bytes = size
                            entry.accounted = true
                            evictDownloadsLocked(protectKey = id)
                        }
                    }
                } else if (err != null) {
                    synchronized(downloadLock) {
                        if (downloads[id] === entry) {
                            downloads.remove(id)
                        }
                        recordFailureLocked(lastDownloadFailures, id, err)
                    }
                }
                result
            } catch (ce: CancellationException) {
                synchronized(downloadLock) {
                    if (downloads[id] === entry) {
                        downloads.remove(id)
                        downloadBytesUsed -= entry.bytes
                    }
                }
                throw ce
            }
        }
        entry = DownloadEntry(job)
        val winner = synchronized(downloadLock) {
            downloads[id]?.let { return@synchronized it.deferred }
            lastDownloadFailures.remove(id)
            downloads[id] = entry
            null
        }
        if (winner != null) {
            job.cancel()
            return winner
        }
        job.start()
        return job
    }

    /** Drop decoded CPU faces for ([id], [preferredLod]) after GPU upload while retaining raw bytes. */
    fun release(id: Uuid, preferredLod: String? = null) {
        val key = id to preferredLod
        synchronized(decodeLock) {
            val entry = decoded[key] ?: return
            if (entry.deferred.isCompleted && entry.deferred.getCompleted().isSuccess) {
                decoded.remove(key)
                decodedBytesUsed -= entry.bytes
            }
        }
    }

    /**
     * The failure for [id], if any — per-LOD decode failures first, then the
     * raw download failure. Mirrors the trunk: a LOD that fails to decode
     * (malformed block for that level) is reported even when the download
     * itself succeeded.
     */
    fun failure(id: Uuid): Throwable? {
        val decodeFailure = synchronized(decodeLock) {
            lastDecodeFailures.entries.firstOrNull { it.key.first == id }?.value
        }
        if (decodeFailure != null) return decodeFailure
        return synchronized(downloadLock) { lastDownloadFailures[id] }
    }

    /** Cancel in-flight jobs and drop all cached raw downloads and decoded faces. */
    fun clear() {
        val downloadJobs = synchronized(downloadLock) {
            val jobs = downloads.values.map { it.deferred }
            downloads.clear()
            downloadBytesUsed = 0L
            lastDownloadFailures.clear()
            jobs
        }
        val decodeJobs = synchronized(decodeLock) {
            val jobs = decoded.values.map { it.deferred }
            decoded.clear()
            decodedBytesUsed = 0L
            lastDecodeFailures.clear()
            jobs
        }
        for (job in downloadJobs) job.cancel()
        for (job in decodeJobs) job.cancel()
    }

    private fun <K> recordFailureLocked(map: LinkedHashMap<K, Throwable>, key: K, error: Throwable) {
        map[key] = error
        val it = map.entries.iterator()
        while (map.size > MAX_RECORDED_FAILURES && it.hasNext()) {
            it.next()
            it.remove()
        }
    }

    private fun evictDownloadsLocked(protectKey: Uuid) {
        if (downloadBytesUsed <= maxDownloadBytes) return
        val it = downloads.entries.iterator()
        while (downloadBytesUsed > maxDownloadBytes && it.hasNext()) {
            val (key, entry) = it.next()
            if (key == protectKey) continue
            if (!entry.accounted || entry.bytes <= 0L) continue
            it.remove()
            downloadBytesUsed -= entry.bytes
        }
    }

    private fun evictDecodedLocked(protectKey: Pair<Uuid, String?>) {
        if (decodedBytesUsed <= maxDecodedBytes) return
        val it = decoded.entries.iterator()
        while (decodedBytesUsed > maxDecodedBytes && it.hasNext()) {
            val (key, entry) = it.next()
            if (key == protectKey) continue
            if (!entry.accounted || entry.bytes <= 0L) continue
            it.remove()
            decodedBytesUsed -= entry.bytes
        }
    }

    companion object {
        /** Default raw compressed LLMesh download cache cap (64 MiB). */
        const val DEFAULT_MAX_DOWNLOAD_BYTES: Long = 64L * 1024 * 1024

        /** Default decoded CPU mesh face cache cap (32 MiB, aligned with WinUI ready-for-GPU budget). */
        const val DEFAULT_MAX_DECODED_BYTES: Long = 32L * 1024 * 1024

        /** Maximum number of recent download/decode failures retained for [failure] diagnostics. */
        const val MAX_RECORDED_FAILURES: Int = 256

        private const val HTTP_PARTIAL_CONTENT: Int = 206

        /** Content-addressed disk cache key for a mesh asset (`mesh_<uuid>`). */
        fun meshCacheKey(id: Uuid): String = "mesh_${id.toString().lowercase()}"
    }
}
