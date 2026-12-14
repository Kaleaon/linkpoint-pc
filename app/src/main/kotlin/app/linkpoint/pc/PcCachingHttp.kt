package app.linkpoint.pc

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse

/**
 * Bridge-local port of the Android trunk's `core/cache/CachingHttp`
 * (Android 5de41303, mirror cycle 75) — the HTTP-layer cache, bridge-owned
 * half (C3). Wraps the base [Http] interface; GET-only, backed by the
 * manager's `downloads` bucket. Map tiles (`map.secondlife.com`) and
 * playlist fetches flow through it from day one, because the bridge's
 * session + fetchers all take the wrapped client from `Main.kt`.
 *
 * Rules, adopted from Android 5de41303:
 * - A GET is cached only when the scheme is http/https, the URL is not on
 *   the bypass list, the response is `ok` with a non-empty body, and the
 *   body is at most [PcAssetCacheManager.MAX_CACHEABLE_ENTRY_BYTES]
 *   (32 MiB). Cache key `"http_get:" + url`. A hit returns
 *   `HttpResponse(200, cached)`.
 * - POST always bypasses (never cached, never read). Other verbs go
 *   straight to the upstream client.
 * - Bypass list (Android's, verbatim): `eventqueue`, `extenvironment`,
 *   `parcel_id=` + `environment`, `get_grid_info`, `voice` +
 *   (`provision` | `signal` | `moderation`). Login / EventQueue / voice
 *   caps never touch the disk — that is what keeps credentials, MFA
 *   hashes, session keys and capability URLs out of every bucket.
 *
 * HONEST DIVERGENCE (seam limitation, not a shortcut): Android also
 * refuses to cache a GET whose *response* carries `Cache-Control:
 * no-store`. The bridge cannot observe that directive — base
 * [HttpResponse] carries no headers (status + body only). The wrapper
 * therefore honours an explicit *request-side* `Cache-Control: no-store`
 * instead, and the response directive stays unimplemented until the Http
 * seam grows a headers surface. The c75-4 selftest pins the
 * request-side rule and names this gap in its check text.
 *
 * Like [PcDiskByteCache], this is a `Pc*` stopgap: delete it when base
 * commonMain lands its own `CachingHttp` (O-C75-BASE).
 */
class PcCachingHttp(
    private val upstream: Http,
    private val cache: PcDiskByteCache,
) : Http {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = get(url, headers, timeoutMs, PcBoundedHttp.DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse {
        PcBoundedHttp.requireNonNegativeCap(maxResponseBytes.toLong())
        if (!isCacheableGet(url, headers)) return upstream.get(url, headers, timeoutMs, maxResponseBytes)
        val key = CACHE_KEY_PREFIX + url
        cache.get(key)?.let { cached ->
            val hitCheck = PcBoundedHttp.checkCachedHit(cached.size.toLong(), maxResponseBytes.toLong())
            if (!hitCheck.ok) throw java.io.IOException(hitCheck.message)
            return HttpResponse(200, cached)
        }
        val response = upstream.get(url, headers, timeoutMs, maxResponseBytes)
        if (PcBoundedHttp.shouldStoreInCache(
                cacheable = true,
                status = response.status,
                bodySize = response.body.size.toLong(),
                maxCacheableEntryBytes = PcAssetCacheManager.MAX_CACHEABLE_ENTRY_BYTES.toLong(),
            )
        ) {
            cache.put(key, response.body)
        }
        return response
    }

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = post(url, body, contentType, headers, timeoutMs, PcBoundedHttp.DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse {
        PcBoundedHttp.requireNonNegativeCap(maxResponseBytes.toLong())
        return upstream.post(url, body, contentType, headers, timeoutMs, maxResponseBytes)
    }

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = request(method, url, body, contentType, headers, timeoutMs, PcBoundedHttp.DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse {
        PcBoundedHttp.requireNonNegativeCap(maxResponseBytes.toLong())
        return when (method.uppercase()) {
            "GET" -> get(url, headers, timeoutMs, maxResponseBytes)
            "POST" -> post(
                url,
                body ?: ByteArray(0),
                PcBoundedHttp.defaultContentType(contentType),
                headers,
                timeoutMs,
                maxResponseBytes,
            )
            else -> upstream.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
        }
    }

    companion object {
        const val CACHE_KEY_PREFIX: String = "http_get:"

        /** Android's bypass list, verbatim (see the class KDoc). Matching is
         * case-insensitive: cap names like `ExtEnvironment` are mixed-case
         * in the core, and a bypass that only fires on lowercase would
         * silently cache the event queue on a real grid. */
        fun isBypassedUrl(url: String): Boolean {
            val lower = url.lowercase()
            return when {
                "eventqueue" in lower -> true
                "extenvironment" in lower -> true
                "parcel_id=" in lower && "environment" in lower -> true
                "get_grid_info" in lower -> true
                "voice" in lower && ("provision" in lower || "signal" in lower || "moderation" in lower) -> true
                else -> false
            }
        }

        /** GET-cacheable? Scheme + bypass list + request-side no-store. */
        fun isCacheableGet(url: String, headers: Map<String, String> = emptyMap()): Boolean {
            val lower = url.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
            if (isBypassedUrl(url)) return false
            val cacheControl = headers.entries
                .firstOrNull { it.key.equals("Cache-Control", ignoreCase = true) }?.value ?: ""
            if ("no-store" in cacheControl.lowercase()) return false
            return true
        }
    }
}
