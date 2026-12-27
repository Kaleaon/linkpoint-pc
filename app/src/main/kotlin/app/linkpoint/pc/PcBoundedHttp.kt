package app.linkpoint.pc

import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URI
import java.net.URL

/**
 * Bridge-local bounded HTTP adapter mirroring Android PR #113
 * (`winui/LinkpointWinUI/HttpResponseCapPolicy.h`, mirror cycle 455).
 *
 * Enforces per-request [maxResponseBytes] caps (default 16 MiB, error
 * responses clamped to 64 KiB), rejects negative caps upfront, rejects
 * oversized declared `Content-Length` headers upfront (except `HEAD`),
 * caps initial buffer allocation at 64 KiB (never pre-allocating from
 * untrusted `Content-Length`), and streams bodies in 8 KiB chunks.
 *
 * Structured as a replaceable `Pc*` bridge adapter matching
 * [PcCachingHttp] and [MeshLodFetcher].
 */
class PcBoundedHttp(
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : Http {

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = get(url, headers, timeoutMs, DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = exchange(url, "GET", null, null, headers, timeoutMs, maxResponseBytes)

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = post(url, body, contentType, headers, timeoutMs, DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun post(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = exchange(url, "POST", body, contentType, headers, timeoutMs, maxResponseBytes)

    suspend fun put(
        url: String,
        body: ByteArray,
        contentType: String = DEFAULT_CONTENT_TYPE,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse = exchange(url, "PUT", body, contentType, headers, timeoutMs, maxResponseBytes)

    suspend fun delete(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
    ): HttpResponse = exchange(url, "DELETE", null, null, headers, timeoutMs, maxResponseBytes)

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = request(method, url, body, contentType, headers, timeoutMs, DEFAULT_MAX_RESPONSE_BYTES)

    override suspend fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = try {
        exchange(url, method.uppercase(), body, contentType, headers, timeoutMs, maxResponseBytes)
    } catch (e: ProtocolException) {
        throw UnsupportedOperationException("HttpURLConnection cannot send the $method verb", e)
    }

    private suspend fun exchange(
        url: String,
        method: String,
        body: ByteArray?,
        contentType: String?,
        headers: Map<String, String>,
        timeoutMs: Int,
        maxResponseBytes: Int,
    ): HttpResponse = withContext(Dispatchers.IO) {
        requireNonNegativeCap(maxResponseBytes.toLong())
        validateBasicUrl(url)
        var currentUri = URI.create(url)
        var currentMethod = method
        var currentBody = body
        var currentContentType = contentType
        var currentHeaders = headers
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            val conn = openConnection(currentUri.toURL())
            try {
                conn.requestMethod = currentMethod
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                for ((k, v) in currentHeaders) conn.setRequestProperty(k, v)
                if (currentBody != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", defaultContentType(currentContentType))
                    conn.outputStream.use { it.write(currentBody) }
                }
                val status = conn.responseCode
                if (isRedirectStatus(status)) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (!location.isNullOrEmpty()) {
                        if (redirects >= MAX_REDIRECTS) {
                            throw IOException("Too many HTTP redirects (exceeded limit of $MAX_REDIRECTS)")
                        }
                        require(!location.any { it == '\r' || it == '\n' || it == '\u0000' }) {
                            "HTTP redirect Location must not contain CR, LF, or NUL characters"
                        }
                        val nextUri = currentUri.resolve(location)
                        validateBasicUrl(nextUri.toString())
                        var nextHeaders = if (isSameOrigin(currentUri, nextUri)) {
                            currentHeaders
                        } else {
                            stripSensitiveHeaders(currentHeaders)
                        }
                        when (status) {
                            307, 308 -> {
                                // Preserve HTTP method, request body, and Content-Type.
                            }
                            303 -> {
                                if (!currentMethod.equals("GET", ignoreCase = true) &&
                                    !currentMethod.equals("HEAD", ignoreCase = true)
                                ) {
                                    currentMethod = "GET"
                                    currentBody = null
                                    currentContentType = null
                                    nextHeaders = stripBodyHeaders(nextHeaders)
                                }
                            }
                            301, 302 -> {
                                if (currentMethod.equals("POST", ignoreCase = true)) {
                                    currentMethod = "GET"
                                    currentBody = null
                                    currentContentType = null
                                    nextHeaders = stripBodyHeaders(nextHeaders)
                                }
                            }
                        }
                        runCatching { conn.inputStream?.close() }
                        runCatching { conn.errorStream?.close() }
                        runCatching { conn.disconnect() }
                        currentUri = nextUri
                        currentHeaders = nextHeaders
                        redirects++
                        continue
                    }
                }
                val cap = effectiveResponseCap(status, maxResponseBytes.toLong())
                    ?: throw IllegalArgumentException(negativeCapMessage(maxResponseBytes.toLong()))
                val declaredLength = conn.contentLengthLong
                val declaredCheck = checkDeclaredLength(currentMethod, declaredLength, cap, headExempt = true)
                if (!declaredCheck.ok) {
                    throw IOException(declaredCheck.message)
                }
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val responseBody = if (stream == null || currentMethod.equals("HEAD", ignoreCase = true)) {
                    ByteArray(0)
                } else {
                    stream.use { readBoundedBytes(it, declaredLength, cap) }
                }
                return@withContext HttpResponse(status, responseBody)
            } catch (t: Throwable) {
                runCatching { conn.disconnect() }
                throw t
            }
        }
        throw IOException("Too many HTTP redirects (exceeded limit of $MAX_REDIRECTS)")
    }

    private fun validateBasicUrl(url: String) {
        val lower = url.lowercase()
        require(lower.startsWith("http://") || lower.startsWith("https://")) {
            "Only http(s) URLs are supported"
        }
        require(!url.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            "HTTP URL must not contain CR, LF, or NUL characters"
        }
    }

    enum class CapError {
        NONE,
        NEGATIVE_CAP,
        DECLARED_TOO_LARGE,
        STREAMED_TOO_LARGE,
        CACHED_TOO_LARGE,
        HEADER_TOO_LARGE,
        INVALID_CHUNK_SIZE,
        OVERFLOWED_CHUNK_SIZE,
        CHUNKED_TOO_LARGE,
        UNEXPECTED_CHUNK_EOF,
        MALFORMED_CONTENT_LENGTH,
        NEGATIVE_CONTENT_LENGTH,
        UNSUPPORTED_METHOD,
    }

    data class CapResult(
        val ok: Boolean = true,
        val error: CapError = CapError.NONE,
        val message: String = "",
    )

    enum class RawBodyMode { EMPTY, CHUNKED, FIXED_LENGTH, CLOSE_DELIMITED }

    data class LengthResult(val result: CapResult, val length: Long = -1L)

    data class ChunkSizeResult(val result: CapResult, val size: Long = -1L)

    enum class Verb { GET, POST, PUT, DELETE, UNSUPPORTED }

    enum class Domain {
        CAPABILITY_RPC,
        LOGIN_XML_RPC,
        GRID_INFO,
        GRID_SPLASH,
        VOICE_SIGNALING,
        MATERIAL_WRITER,
        SOUND,
        TEXTURE,
        MESH,
        SCULPT,
        GENERIC,
    }

    /**
     * Streaming bounded accumulator mirroring `BoundedBodyReader` in
     * `HttpResponseCapPolicy.h`. Discards buffered bytes on failure.
     */
    class BoundedBodyReader(declaredLength: Long, private val maxBytes: Long) {
        var result: CapResult = CapResult()
            private set
        val capacity: Long
        var total: Long = 0L
            private set
        private val out: ByteArrayOutputStream

        init {
            if (maxBytes < 0L) {
                result = capFailure(CapError.NEGATIVE_CAP, "maxBytes must be non-negative: $maxBytes")
                capacity = 0L
                out = ByteArrayOutputStream(0)
            } else {
                if (declaredLength > maxBytes) {
                    result = capFailure(
                        CapError.DECLARED_TOO_LARGE,
                        "HTTP response body length $declaredLength exceeds limit of $maxBytes bytes",
                    )
                }
                capacity = initialCapacity(declaredLength, maxBytes)
                out = ByteArrayOutputStream(capacity.toInt().coerceAtLeast(0))
            }
        }

        fun feed(chunk: ByteArray): Boolean {
            if (!result.ok) return false
            total += chunk.size.toLong()
            if (total > maxBytes) {
                result = capFailure(
                    CapError.STREAMED_TOO_LARGE,
                    "HTTP response body exceeded limit of $maxBytes bytes",
                )
                out.reset()
                return false
            }
            out.write(chunk)
            return true
        }

        fun feed(chunk: String): Boolean = feed(chunk.encodeToByteArray())

        fun bodyBytes(): ByteArray = if (result.ok) out.toByteArray() else ByteArray(0)

        fun bodyString(): String = bodyBytes().decodeToString()
    }

    /** Bounded fixed-length reader mirroring `FixedLengthReader` in `HttpResponseCapPolicy.h`. */
    class FixedLengthReader(declaredLength: Long, maxBytes: Long) {
        var result: CapResult = CapResult()
            private set
        private var remaining: Long = declaredLength
        val capacity: Long
        private val out: ByteArrayOutputStream

        init {
            if (declaredLength > maxBytes) {
                result = capFailure(
                    CapError.DECLARED_TOO_LARGE,
                    "HTTP response body length $declaredLength exceeds limit of $maxBytes bytes",
                )
                remaining = 0L
            }
            capacity = if (declaredLength <= 0L) 0L else minOf(declaredLength, MAX_INITIAL_CAPACITY_BYTES)
            out = ByteArrayOutputStream(capacity.toInt().coerceAtLeast(0))
        }

        fun feed(chunk: ByteArray) {
            if (!result.ok || remaining <= 0L) return
            val take = minOf(remaining, chunk.size.toLong()).toInt()
            out.write(chunk, 0, take)
            remaining -= take.toLong()
        }

        fun feed(chunk: String) = feed(chunk.encodeToByteArray())

        fun bodyString(): String = out.toByteArray().decodeToString()

        val complete: Boolean get() = remaining == 0L
    }

    /** Shared 64 KiB header/trailer budget mirroring `HeaderBudget` in `HttpResponseCapPolicy.h`. */
    class HeaderBudget(budget: Long = MAX_HEADER_BYTES) {
        var remaining: Long = budget
            private set

        fun consumeLine(lineBytes: Long): CapResult {
            if (lineBytes > remaining) {
                return capFailure(
                    CapError.HEADER_TOO_LARGE,
                    "HTTP response header exceeded limit of $MAX_HEADER_BYTES bytes",
                )
            }
            remaining -= lineBytes
            return CapResult()
        }
    }

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES: Int = 16 * 1024 * 1024
        const val MAX_ERROR_RESPONSE_BYTES: Long = 64L * 1024L
        const val MAX_HEADER_BYTES: Long = 64L * 1024L
        const val MAX_CAPABILITY_RESPONSE_BYTES: Int = 1 * 1024 * 1024
        const val MAX_LOGIN_RESPONSE_BYTES: Int = 1 * 1024 * 1024
        const val MAX_GRID_METADATA_BYTES: Int = 1 * 1024 * 1024
        const val MAX_VOICE_SIGNALING_BYTES: Int = 1 * 1024 * 1024
        const val MAX_UPDATE_METADATA_BYTES: Int = 1 * 1024 * 1024
        const val DEFAULT_MAX_BYTES_PER_SOUND: Int = 4 * 1024 * 1024
        const val MAX_TEXTURE_RESPONSE_BYTES: Int = 32 * 1024 * 1024
        const val MAX_MESH_RESPONSE_BYTES: Int = 32 * 1024 * 1024
        const val MAX_SCULPT_RESPONSE_BYTES: Int = 32 * 1024 * 1024
        const val MAX_CACHEABLE_ENTRY_BYTES: Long = 32L * 1024L * 1024L
        const val READ_CHUNK_BYTES: Long = 8L * 1024L
        const val MAX_INITIAL_CAPACITY_BYTES: Long = 65_536L
        const val DEFAULT_TIMEOUT_MS: Int = 30_000
        const val MAX_REDIRECTS: Int = 10
        const val DEFAULT_DELETE_STATUS: Int = 405
        const val DEFAULT_CONTENT_TYPE: String = "application/octet-stream"

        private val SENSITIVE_HEADERS: Set<String> = setOf(
            "authorization",
            "cookie",
            "proxy-authorization",
        )

        private val BODY_HEADERS: Set<String> = setOf(
            "content-type",
            "content-length",
        )

        fun isRedirectStatus(status: Int): Boolean =
            status == 301 || status == 302 || status == 303 || status == 307 || status == 308

        fun isSameOrigin(from: URI, to: URI): Boolean {
            val fromScheme = from.scheme?.lowercase() ?: return false
            val toScheme = to.scheme?.lowercase() ?: return false
            val fromHost = from.host?.lowercase() ?: return false
            val toHost = to.host?.lowercase() ?: return false
            if (fromScheme != toScheme || fromHost != toHost) return false
            return effectivePort(fromScheme, from.port) == effectivePort(toScheme, to.port)
        }

        private fun effectivePort(scheme: String, port: Int): Int = when {
            port != -1 -> port
            scheme == "https" -> 443
            else -> 80
        }

        fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> =
            headers.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }

        private fun stripBodyHeaders(headers: Map<String, String>): Map<String, String> =
            headers.filterKeys { it.lowercase() !in BODY_HEADERS }

        fun capFailure(error: CapError, message: String): CapResult = CapResult(false, error, message)

        fun negativeCapMessage(n: Long): String = "maxResponseBytes must be non-negative: $n"

        fun requireNonNegativeCap(maxResponseBytes: Long) {
            if (maxResponseBytes < 0L) {
                throw IllegalArgumentException(negativeCapMessage(maxResponseBytes))
            }
        }

        fun effectiveResponseCap(status: Int, maxResponseBytes: Long): Long? {
            if (maxResponseBytes < 0L) return null
            return if (status >= 400) minOf(maxResponseBytes, MAX_ERROR_RESPONSE_BYTES) else maxResponseBytes
        }

        fun initialCapacity(declaredLength: Long, maxBytes: Long): Long {
            if (declaredLength > 0L) return minOf(declaredLength, MAX_INITIAL_CAPACITY_BYTES)
            return minOf(maxBytes, READ_CHUNK_BYTES).coerceAtLeast(0L)
        }

        fun checkDeclaredLength(
            method: String,
            declaredLength: Long,
            effectiveCap: Long,
            headExempt: Boolean,
        ): CapResult {
            if (headExempt && method.equals("HEAD", ignoreCase = true)) return CapResult()
            if (declaredLength > effectiveCap) {
                return capFailure(
                    CapError.DECLARED_TOO_LARGE,
                    "HTTP response body length $declaredLength exceeds limit of $effectiveCap bytes",
                )
            }
            return CapResult()
        }

        /**
         * Shared bounded stream reader used by [PcBoundedHttp] and [Updater].
         * Rejects negative caps, rejects oversized declared lengths upfront,
         * caps initial buffer allocation at 64 KiB, and reads in 8 KiB chunks.
         */
        fun readBoundedBytes(
            stream: InputStream,
            declaredLength: Long = -1L,
            maxBytes: Long,
        ): ByteArray {
            if (maxBytes < 0L) {
                throw IllegalArgumentException("maxBytes must be non-negative: $maxBytes")
            }
            if (declaredLength > maxBytes) {
                throw IOException("HTTP response body length $declaredLength exceeds limit of $maxBytes bytes")
            }
            val initCap = initialCapacity(declaredLength, maxBytes).toInt().coerceAtLeast(0)
            val out = ByteArrayOutputStream(initCap)
            val buffer = ByteArray(READ_CHUNK_BYTES.toInt())
            var total = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read.toLong()
                if (total > maxBytes) {
                    throw IOException("HTTP response body exceeded limit of $maxBytes bytes")
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        fun rawBodyMode(
            method: String,
            status: Int,
            chunked: Boolean,
            hasContentLength: Boolean,
        ): RawBodyMode {
            if (method.equals("HEAD", ignoreCase = true) || status == 204 || status == 304) {
                return RawBodyMode.EMPTY
            }
            if (chunked) return RawBodyMode.CHUNKED
            if (hasContentLength) return RawBodyMode.FIXED_LENGTH
            return RawBodyMode.CLOSE_DELIMITED
        }

        fun parseContentLength(header: String): LengthResult {
            val s = header.trim { it == ' ' || it == '\t' }
            if (s.isEmpty()) {
                return LengthResult(
                    capFailure(CapError.MALFORMED_CONTENT_LENGTH, "Malformed Content-Length header: $s"),
                    -1L,
                )
            }
            val start = if (s[0] == '-' || s[0] == '+') 1 else 0
            val digits = start < s.length && (start until s.length).all { s[it] in '0'..'9' }
            if (!digits) {
                return LengthResult(
                    capFailure(CapError.MALFORMED_CONTENT_LENGTH, "Malformed Content-Length header: $s"),
                    -1L,
                )
            }
            val v = s.toLongOrNull() ?: return LengthResult(
                capFailure(CapError.MALFORMED_CONTENT_LENGTH, "Malformed Content-Length header: $s"),
                -1L,
            )
            if (v < 0L) {
                return LengthResult(
                    capFailure(CapError.NEGATIVE_CONTENT_LENGTH, "Negative Content-Length header: $v"),
                    v,
                )
            }
            return LengthResult(CapResult(), v)
        }

        fun parseChunkSize(line: String): ChunkSizeResult {
            val s = line.substringBefore(';').trim { it == ' ' || it == '\t' || it == '\r' }
            if (s.isEmpty() || s[0] == '-' || s[0] == '+') {
                return ChunkSizeResult(
                    capFailure(CapError.INVALID_CHUNK_SIZE, "Invalid HTTP chunk size: '$s'"),
                    -1L,
                )
            }
            var v = 0L
            for (c in s) {
                val d = when (c) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> return ChunkSizeResult(
                        capFailure(CapError.OVERFLOWED_CHUNK_SIZE, "Invalid or overflowed HTTP chunk size: '$s'"),
                        -1L,
                    )
                }
                if (v > (Long.MAX_VALUE - d) / 16L) {
                    return ChunkSizeResult(
                        capFailure(CapError.OVERFLOWED_CHUNK_SIZE, "Invalid or overflowed HTTP chunk size: '$s'"),
                        -1L,
                    )
                }
                v = v * 16L + d
            }
            return ChunkSizeResult(CapResult(), v)
        }

        fun checkChunkFits(chunkSize: Long, totalRead: Long, maxBytes: Long): CapResult {
            if (chunkSize > maxBytes - totalRead) {
                return capFailure(
                    CapError.CHUNKED_TOO_LARGE,
                    "Chunked HTTP response exceeded limit of $maxBytes bytes",
                )
            }
            return CapResult()
        }

        fun chunkEofFailure(): CapResult = capFailure(
            CapError.UNEXPECTED_CHUNK_EOF,
            "Unexpected EOF while reading HTTP chunk",
        )

        fun checkCachedHit(cachedSize: Long, maxResponseBytes: Long): CapResult {
            if (cachedSize > maxResponseBytes) {
                return capFailure(
                    CapError.CACHED_TOO_LARGE,
                    "Cached HTTP response body ($cachedSize bytes) exceeds limit of $maxResponseBytes bytes",
                )
            }
            return CapResult()
        }

        fun shouldStoreInCache(
            cacheable: Boolean,
            status: Int,
            bodySize: Long,
            maxCacheableEntryBytes: Long = MAX_CACHEABLE_ENTRY_BYTES,
        ): Boolean = cacheable && status in 200..299 && bodySize > 0L && bodySize <= maxCacheableEntryBytes

        fun dispatchVerb(method: String): Verb = when (method.uppercase()) {
            "GET" -> Verb.GET
            "POST" -> Verb.POST
            "PUT" -> Verb.PUT
            "DELETE" -> Verb.DELETE
            else -> Verb.UNSUPPORTED
        }

        fun defaultContentType(contentType: String?): String = contentType ?: DEFAULT_CONTENT_TYPE

        fun domainCap(domain: Domain): Long = when (domain) {
            Domain.CAPABILITY_RPC -> MAX_CAPABILITY_RESPONSE_BYTES.toLong()
            Domain.LOGIN_XML_RPC -> MAX_LOGIN_RESPONSE_BYTES.toLong()
            Domain.GRID_INFO -> MAX_GRID_METADATA_BYTES.toLong()
            Domain.GRID_SPLASH -> MAX_GRID_METADATA_BYTES.toLong()
            Domain.VOICE_SIGNALING -> MAX_VOICE_SIGNALING_BYTES.toLong()
            Domain.MATERIAL_WRITER -> MAX_CAPABILITY_RESPONSE_BYTES.toLong()
            Domain.SOUND -> DEFAULT_MAX_BYTES_PER_SOUND.toLong()
            Domain.TEXTURE -> MAX_TEXTURE_RESPONSE_BYTES.toLong()
            Domain.MESH -> MAX_MESH_RESPONSE_BYTES.toLong()
            Domain.SCULPT -> MAX_SCULPT_RESPONSE_BYTES.toLong()
            Domain.GENERIC -> DEFAULT_MAX_RESPONSE_BYTES.toLong()
        }
    }
}
