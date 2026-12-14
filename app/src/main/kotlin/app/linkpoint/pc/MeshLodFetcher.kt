package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpException
import app.linkpoint.core.scene.LlMesh
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
 * per LOD: [peek] takes the distance-appropriate LOD (see [MeshLod]) and
 * decodes it on first use. No base-seed touch this cycle (Session 2 flag;
 * U-62 in flight there) — when the base lands its own per-LOD fetcher,
 * this file deletes in favour of it.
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
) {
    private val gate = Semaphore(maxConcurrent)
    /** Raw asset bytes, downloaded once per id. */
    private val downloads = java.util.concurrent.ConcurrentHashMap<Uuid, Deferred<Result<ByteArray>>>()
    /** Decoded meshes, one job per (id, preferred LOD); a null LOD means highest available. */
    private val decoded = java.util.concurrent.ConcurrentHashMap<Pair<Uuid, String?>, Deferred<Result<LlMesh.Decoded>>>()

    /** The decoded mesh at the requested LOD if it has arrived, null while pending, failed or unavailable. */
    fun peek(id: Uuid, preferredLod: String? = null): LlMesh.Decoded? {
        val key = id to preferredLod
        val done = decoded[key]
        if (done != null) return if (done.isCompleted) done.getCompleted().getOrNull() else null
        // No decode job yet: if the bytes already landed, decode them synchronously (one-off per LOD).
        val raw = downloads[id] ?: return null
        if (!raw.isCompleted) return null
        val bytes = raw.getCompleted().getOrNull() ?: return null
        val result = runCatching { LlMesh.decode(bytes, preferredLod) }
        decoded.putIfAbsent(key, CompletableDeferred(result))
        return result.getOrNull()
    }

    /** Start (or join) the download. Call every frame for visible meshes; it is cheap once started. */
    fun request(id: Uuid): Deferred<Result<LlMesh.Decoded>>? {
        val download = download(id) ?: return null
        val key = id to null
        decoded[key]?.let { return it }
        val job = scope.async {
            download.await().mapCatching { LlMesh.decode(it) }
        }
        val prior = decoded.putIfAbsent(key, job)
        if (prior != null) { job.cancel(); return prior }
        return job
    }

    private fun download(id: Uuid): Deferred<Result<ByteArray>>? {
        downloads[id]?.let { return it }
        val cap = capability() ?: return null
        val job = scope.async {
            gate.withPermit {
                runCatching {
                    val sep = if (cap.contains('?')) '&' else '?'
                    val r = http.get(
                        "$cap${sep}mesh_id=$id",
                        mapOf("Accept" to "application/vnd.ll.mesh"),
                        60_000,
                        PcBoundedHttp.MAX_MESH_RESPONSE_BYTES,
                    )
                    if (!r.ok) throw HttpException("Mesh $id: HTTP ${r.status}", r.status)
                    r.body
                }
            }
        }
        val prior = downloads.putIfAbsent(id, job)
        if (prior != null) { job.cancel(); return prior }
        return job
    }

    /**
     * The failure for [id], if any — per-LOD decode failures first, then the
     * raw download failure. Mirrors the trunk: a LOD that fails to decode
     * (malformed block for that level) is reported even when the download
     * itself succeeded.
     */
    fun failure(id: Uuid): Throwable? {
        decoded.entries.firstOrNull { it.key.first == id && it.value.isCompleted }
            ?.value?.getCompleted()?.exceptionOrNull()?.let { return it }
        val raw = downloads[id] ?: return null
        return if (raw.isCompleted) raw.getCompleted().exceptionOrNull() else null
    }

    fun clear() { downloads.clear(); decoded.clear() }
}
