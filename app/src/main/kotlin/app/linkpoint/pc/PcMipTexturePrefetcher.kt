package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpException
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

/**
 * Dedicated low-priority predictive mip texture prefetcher for the desktop bridge.
 *
 * Keeps off-screen predictive texture preloads completely isolated from
 * [app.linkpoint.core.image.TextureFetcher]'s 2-slot gate (`TEXTURE_GATE_SLOTS = 2`)
 * by using its own concurrency [Semaphore], while clamping J2K decode resolution
 * to the requested predictive mip target (32, 64, or 128 px). When backed by
 * [PcAssetCachingHttp], each predictive fetch also warms `cacheManager.textures`
 * on disk so subsequent visible full-resolution loads hit the local cache.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PcMipTexturePrefetcher(
    private val http: Http,
    private val scope: CoroutineScope,
    private val capability: () -> String?,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private class MipEntry(
        val targetMaxDimension: Int,
        val deferred: Deferred<Result<TextureData>>,
    )

    private val gate = Semaphore(maxConcurrent.coerceAtLeast(1))
    private val lock = Any()
    private val entries = object : LinkedHashMap<Uuid, MipEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uuid, MipEntry>?): Boolean {
            if (size > maxCacheEntries) {
                eldest?.value?.deferred?.cancel()
                return true
            }
            return false
        }
    }

    /** Number of currently tracked mip prefetch entries (in-flight or completed). */
    val trackedCount: Int
        get() = synchronized(lock) { entries.size }

    /** Returns the decoded low-res [TextureData] if ready, or null while pending/failed/absent. */
    fun peek(id: Uuid): TextureData? {
        val entry = synchronized(lock) { entries[id] } ?: return null
        return if (entry.deferred.isCompleted) entry.deferred.getCompleted().getOrNull() else null
    }

    /** Returns the failure for [id], if its mip prefetch failed. */
    fun failure(id: Uuid): Throwable? {
        val entry = synchronized(lock) { entries[id] } ?: return null
        return if (entry.deferred.isCompleted) entry.deferred.getCompleted().exceptionOrNull() else null
    }

    /** Returns the normalized mip target dimension (32, 64, or 128) requested for [id], or null if not tracked. */
    fun targetDimensionOf(id: Uuid): Int? =
        synchronized(lock) { entries[id]?.targetMaxDimension }

    /**
     * Queue a low-priority mip-limited prefetch for [id] bounded to [targetMaxDimension]
     * (normalized to 32, 64, or 128 px). Returns true if a new prefetch job was started.
     */
    fun requestMip(id: Uuid, targetMaxDimension: Int): Boolean {
        val normalizedDim = normalizeTargetMaxDimension(targetMaxDimension)
        val cap = capability() ?: return false
        synchronized(lock) {
            val existing = entries[id]
            if (existing != null && existing.targetMaxDimension >= normalizedDim) {
                return false
            }
        }
        val job = scope.async(start = CoroutineStart.LAZY) {
            gate.withPermit {
                runCatching {
                    val body = withContext(ioDispatcher) {
                        val sep = if (cap.contains('?')) '&' else '?'
                        val r = http.get(
                            "$cap${sep}texture_id=$id",
                            mapOf("Accept" to "image/x-j2c"),
                            60_000,
                            PcBoundedHttp.MAX_TEXTURE_RESPONSE_BYTES,
                        )
                        if (!r.ok) throw HttpException("Predictive mip $id: HTTP ${r.status}", r.status)
                        r.body
                    }
                    withContext(decodeDispatcher) {
                        val discard = discardForMaxDimension(body, normalizedDim)
                        val img = J2kDecoder.decode(body, discardLevels = discard)
                        TextureOps.fromImage(img)
                    }
                }
            }
        }
        val entry = MipEntry(normalizedDim, job)
        var replaced: Deferred<Result<TextureData>>? = null
        val accepted = synchronized(lock) {
            val existing = entries[id]
            if (existing != null && existing.targetMaxDimension >= normalizedDim) {
                false
            } else {
                replaced = existing?.deferred
                entries[id] = entry
                true
            }
        }
        if (!accepted) {
            job.cancel()
            return false
        }
        replaced?.cancel()
        job.start()
        return true
    }

    /** Release a completed mip entry once full-resolution upload completes. */
    fun release(id: Uuid) {
        synchronized(lock) {
            val entry = entries[id] ?: return
            if (entry.deferred.isCompleted && entry.deferred.getCompleted().isSuccess) {
                entries.remove(id)
            }
        }
    }

    /** Cancel all in-flight mip prefetch jobs and clear cached mip previews. */
    fun clear() {
        val jobs = synchronized(lock) {
            val all = entries.values.map { it.deferred }
            entries.clear()
            all
        }
        for (job in jobs) job.cancel()
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT: Int = 1
        const val DEFAULT_MAX_CACHE_ENTRIES: Int = 256

        /** Clamp any requested dimension to the allowed predictive mip targets: 32, 64, or 128 px. */
        fun normalizeTargetMaxDimension(targetMaxDimension: Int): Int = when {
            targetMaxDimension <= PcPredictiveTexturePreloader.MIN_PRELOAD_MIP_DIM ->
                PcPredictiveTexturePreloader.MIN_PRELOAD_MIP_DIM
            targetMaxDimension <= PcPredictiveTexturePreloader.DEFAULT_PRELOAD_MIP_DIM ->
                PcPredictiveTexturePreloader.DEFAULT_PRELOAD_MIP_DIM
            else -> PcPredictiveTexturePreloader.AVATAR_PRELOAD_MIP_DIM
        }

        /** Compute J2K discard levels so the decoded larger side is at most [targetMaxDimension]. */
        fun discardForMaxDimension(body: ByteArray, targetMaxDimension: Int): Int {
            val (w, h) = J2kHeader.size(body) ?: return 0
            val maxDim = normalizeTargetMaxDimension(targetMaxDimension)
            var discard = 0
            var size = maxOf(w, h)
            while (size > maxDim) {
                size = (size + 1) / 2
                discard++
            }
            return discard
        }
    }
}
