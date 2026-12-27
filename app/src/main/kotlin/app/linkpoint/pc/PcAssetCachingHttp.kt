package app.linkpoint.pc

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI

/**
 * Content-addressed capability HTTP adapter for immutable world asset GETs
 * (`GetTexture` and `ViewerAsset` sound fetches).
 *
 * Unlike [PcCachingHttp] (which keys public URLs verbatim and bypasses all
 * `/cap/` and `/caps/` paths), this adapter is strictly allowlisted to a
 * single [AssetKind] (`texture_id` or `sound_id`) and keys entries solely by
 * content-addressed asset key (`tex_<uuid>`, `sculpt_<uuid>`, or `sound_<uuid>`).
 * Capability URLs, session tokens, cookies, and auth headers are never written
 * into cache keys or disk files.
 */
class PcAssetCachingHttp(
    private val upstream: Http,
    private val cache: PcDiskByteCache,
    private val kind: AssetKind,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Http {

    enum class AssetKind(
        val keyPrefix: String,
        val queryParam: String,
    ) {
        TEXTURE("tex_", "texture_id"),
        SCULPT("sculpt_", "texture_id"),
        SOUND("sound_", "sound_id"),
    }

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
        val key = cacheKeyForGet(url, headers, kind)
            ?: return upstream.get(url, headers, timeoutMs, maxResponseBytes)

        withContext(ioDispatcher) { cache.get(key) }?.let { cached ->
            val hitCheck = PcBoundedHttp.checkCachedHit(cached.size.toLong(), maxResponseBytes.toLong())
            if (!hitCheck.ok) throw IOException(hitCheck.message)
            return HttpResponse(200, cached)
        }

        val response = upstream.get(url, headers, timeoutMs, maxResponseBytes)
        if (response.status != HTTP_PARTIAL_CONTENT &&
            PcBoundedHttp.shouldStoreInCache(
                cacheable = true,
                status = response.status,
                bodySize = response.body.size.toLong(),
                maxCacheableEntryBytes = PcAssetCacheManager.MAX_CACHEABLE_ENTRY_BYTES.toLong(),
            )
        ) {
            withContext(ioDispatcher) { cache.put(key, response.body) }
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
        private const val HTTP_PARTIAL_CONTENT: Int = 206

        private val SENSITIVE_REQUEST_HEADERS: Set<String> = setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
        )

        private val CANONICAL_UUID_RE = Regex(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
        )

        /**
         * Returns the content-addressed cache key (`tex_<uuid>`, `sculpt_<uuid>`, or `sound_<uuid>`)
         * when [url] and [headers] represent a safe, allowlisted immutable asset GET, or `null`
         * when the request must bypass the disk cache.
         */
        fun cacheKeyForGet(
            url: String,
            headers: Map<String, String>,
            kind: AssetKind,
        ): String? {
            val lower = url.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
            if (isNonAssetSensitiveUrl(lower)) return null
            if (hasBlockedHeaders(headers)) return null
            val assetUuid = extractAssetUuid(url, kind.queryParam) ?: return null
            return kind.keyPrefix + assetUuid
        }

        private fun isNonAssetSensitiveUrl(lowerUrl: String): Boolean = when {
            "eventqueue" in lowerUrl -> true
            "extenvironment" in lowerUrl -> true
            "parcel_id=" in lowerUrl && "environment" in lowerUrl -> true
            "get_grid_info" in lowerUrl -> true
            "voice" in lowerUrl && ("provision" in lowerUrl || "signal" in lowerUrl || "moderation" in lowerUrl) -> true
            else -> false
        }

        private fun hasBlockedHeaders(headers: Map<String, String>): Boolean {
            for ((rawName, rawValue) in headers) {
                val name = rawName.trim().lowercase()
                if (name in SENSITIVE_REQUEST_HEADERS) return true
                if (name == "range") return true
                if (name == "cache-control" && "no-store" in rawValue.lowercase()) return true
            }
            return false
        }

        internal fun extractAssetUuid(url: String, paramName: String): String? {
            val rawQuery = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
            if (rawQuery.isEmpty()) return null
            val parts = rawQuery.split('&')
            for (part in parts) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq)
                if (!key.equals(paramName, ignoreCase = false)) continue
                val value = part.substring(eq + 1).trim()
                if (CANONICAL_UUID_RE.matches(value)) {
                    return value.lowercase()
                }
            }
            return null
        }
    }
}
