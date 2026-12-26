package app.linkpoint.pc

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Raised when a parcel media request, playlist entry, or HTTP redirect targets a non-public host
 * or IP address (loopback, link-local, RFC 1918, CGNAT, unique-local, multicast, etc.).
 */
class BlockedMediaTargetException(message: String) : IOException(message)

/**
 * Shared SSRF guard for parcel audio/video streaming, playlist unpacking, and Shared Media
 * WebView2 navigation — parity with Linkpoint Android `ParcelMediaHttpGuard` and
 * `StreamUrlResolver`.
 *
 * Blocks non-HTTP(S) schemes, local-only hostnames (`localhost`, `*.local`, `*.internal`),
 * and any private/loopback/link-local/CGNAT/ULA/multicast IP address before opening streams
 * or following redirects.
 */
object ParcelMediaHttpGuard {
    const val MAX_REDIRECTS: Int = 5

    /** True when [hostname] is a local-only or malformed hostname that must never be contacted. */
    fun isDisallowedHostname(hostname: String?): Boolean {
        val raw = hostname?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return true
        if (raw.isEmpty()) return true
        if (raw == "localhost" || raw.endsWith(".localhost")) return true
        if (raw == "local" || raw.endsWith(".local")) return true
        if (raw.endsWith(".internal") || raw.endsWith(".home.arpa")) return true
        if (raw == "ip6-localhost" || raw == "ip6-loopback") return true
        if (raw == "metadata.google.internal" || raw == "metadata") return true
        return false
    }

    /**
     * True when [addr] is a globally routable public IP address.
     * Rejects loopback, RFC 1918, link-local, CGNAT (100.64.0.0/10), 0.0.0.0/8,
     * benchmark/documentation/reserved IPv4 blocks, IPv6 ULA (fc00::/7), and multicast.
     */
    fun isPublicAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        return when (addr) {
            is Inet4Address -> isPublicIpv4(addr.address)
            is Inet6Address -> isPublicIpv6(addr.address)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        // 0.0.0.0/8 ("this network")
        if (b0 == 0) return false
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) return false
        // 100.64.0.0/10 (RFC 6598 CGNAT)
        if (b0 == 100 && (b1 and 0xC0) == 64) return false
        // 127.0.0.0/8 (loopback)
        if (b0 == 127) return false
        // 169.254.0.0/16 (link-local / cloud metadata)
        if (b0 == 169 && b1 == 254) return false
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && b1 in 16..31) return false
        // 192.0.0.0/24 (IETF protocol assignments)
        if (b0 == 192 && b1 == 0 && b2 == 0) return false
        // 192.0.2.0/24 (TEST-NET-1)
        if (b0 == 192 && b1 == 0 && b2 == 2) return false
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) return false
        // 198.18.0.0/15 (benchmarking)
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return false
        // 198.51.100.0/24 (TEST-NET-2)
        if (b0 == 198 && b1 == 51 && b2 == 100) return false
        // 203.0.113.0/24 (TEST-NET-3)
        if (b0 == 203 && b1 == 0 && b2 == 113) return false
        // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved / broadcast)
        if (b0 >= 224) return false
        return true
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        // :: (unspecified) and ::1 (loopback)
        val allZeroFirst15 = (0 until 15).all { bytes[it].toInt() == 0 }
        if (allZeroFirst15 && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) return false
        // fc00::/7 (Unique Local Address)
        if ((b0 and 0xFE) == 0xFC) return false
        // fe80::/10 (link-local) and fec0::/10 (deprecated site-local)
        if (b0 == 0xFE && (b1 and 0xC0) in setOf(0x80, 0xC0)) return false
        // ff00::/8 (multicast)
        if (b0 == 0xFF) return false
        // IPv4-mapped ::ffff:0:0/96
        val isV4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        if (isV4Mapped) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        return true
    }

    /**
     * Parses a numeric IP literal (dotted IPv4, integer/hex/octal IPv4, or bracketed/bare IPv6)
     * without triggering DNS lookup. Returns null for regular domain names.
     */
    internal fun parseIpLiteralOrNull(host: String): InetAddress? {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        if (clean.isEmpty()) return null
        // IPv6 literal contains ':'
        if (clean.contains(':')) {
            val withoutZone = clean.substringBefore('%')
            return runCatching { InetAddress.getByName(withoutZone) }.getOrNull()
        }
        // Single integer / hex / octal IPv4 literal (e.g. 2130706433 or 0x7f000001)
        val singleInt = parseIpv4Part(clean)
        if (singleInt != null) {
            val b = byteArrayOf(
                ((singleInt ushr 24) and 0xFF).toByte(),
                ((singleInt ushr 16) and 0xFF).toByte(),
                ((singleInt ushr 8) and 0xFF).toByte(),
                (singleInt and 0xFF).toByte(),
            )
            return runCatching { InetAddress.getByAddress(b) }.getOrNull()
        }
        // Dotted numeric IPv4 (handles decimal, octal 0177.0.0.1, hex 0x7f.0.0.1)
        val parts = clean.split('.')
        if (parts.size in 2..4 && parts.all { parseIpv4Part(it) != null }) {
            val nums = parts.map { parseIpv4Part(it)!! }
            val v: Long = when (nums.size) {
                2 -> ((nums[0] and 0xFFL) shl 24) or (nums[1] and 0xFFFFFFL)
                3 -> ((nums[0] and 0xFFL) shl 24) or ((nums[1] and 0xFFL) shl 16) or (nums[2] and 0xFFFFL)
                else -> ((nums[0] and 0xFFL) shl 24) or ((nums[1] and 0xFFL) shl 16) or ((nums[2] and 0xFFL) shl 8) or (nums[3] and 0xFFL)
            }
            val b = byteArrayOf(
                ((v ushr 24) and 0xFF).toByte(),
                ((v ushr 16) and 0xFF).toByte(),
                ((v ushr 8) and 0xFF).toByte(),
                (v and 0xFF).toByte(),
            )
            return runCatching { InetAddress.getByAddress(b) }.getOrNull()
        }
        return null
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        return try {
            when {
                part.startsWith("0x", ignoreCase = true) -> part.substring(2).toLong(16)
                part.startsWith("0") && part.length > 1 && part.all { it in '0'..'7' } -> part.toLong(8)
                part.all { it in '0'..'9' } -> part.toLong(10)
                else -> null
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    /**
     * Pure syntactic + literal-IP SSRF check (no DNS lookup).
     * Returns true iff [rawUrl] is a valid `http://` or `https://` URL whose host is not
     * disallowed and, if an IP literal, is globally routable.
     */
    fun isPlayableHttpUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host ?: return false
        if (isDisallowedHostname(host)) return false
        val ipLiteral = parseIpLiteralOrNull(host)
        if (ipLiteral != null && !isPublicAddress(ipLiteral)) return false
        return true
    }

    /**
     * Validates [rawUrl] against SSRF rules. When [resolveDns] is true, resolves the hostname
     * via [dnsResolver] and rejects the URL if any returned address is non-public.
     * Throws [BlockedMediaTargetException] on any violation.
     */
    fun validateUrl(
        rawUrl: String,
        resolveDns: Boolean = true,
        dnsResolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ): URI {
        val trimmed = rawUrl.trim()
        if (!isPlayableHttpUrl(trimmed)) {
            throw BlockedMediaTargetException("Blocked non-public or unsupported media URL: $trimmed")
        }
        val uri = URI(trimmed)
        val host = uri.host ?: throw BlockedMediaTargetException("Blocked media URL with missing host")
        if (resolveDns) {
            val resolved = try {
                dnsResolver(host)
            } catch (e: Exception) {
                throw BlockedMediaTargetException("Unable to resolve media host '$host': ${e.message}")
            }
            if (resolved.isEmpty()) {
                throw BlockedMediaTargetException("No DNS addresses resolved for media host '$host'")
            }
            val blocked = resolved.firstOrNull { !isPublicAddress(it) }
            if (blocked != null) {
                throw BlockedMediaTargetException("Blocked non-public media address for host '$host'")
            }
        }
        return uri
    }

    /**
     * Opens an SSRF-guarded [HttpURLConnection], manually following up to [MAX_REDIRECTS]
     * HTTP 3xx redirects and validating every hop's URL and DNS resolution before connecting.
     */
    fun openGuardedConnection(
        rawUrl: String,
        method: String = "GET",
        connectTimeoutMs: Int = PcStreamingCache.DIRECT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = PcStreamingCache.DIRECT_READ_TIMEOUT_MS,
        headers: Map<String, String> = emptyMap(),
        resolveDns: Boolean = true,
    ): HttpURLConnection {
        var current = rawUrl.trim()
        var hop = 0
        while (hop <= MAX_REDIRECTS) {
            hop++
            val uri = validateUrl(current, resolveDns = resolveDns)
            val conn = (uri.toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "Linkpoint-PC/$LINKPOINT_PC_VERSION")
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("HTTP $code redirect with empty Location header")
                }
                val resolved = uri.resolve(location).toASCIIString()
                if (!isPlayableHttpUrl(resolved)) {
                    throw BlockedMediaTargetException("Blocked redirect to non-public media URL")
                }
                current = resolved
                continue
            }
            return conn
        }
        throw IOException("Too many HTTP redirects (> $MAX_REDIRECTS)")
    }
}

/**
 * Unpacks `.pls`, `.m3u` / `.m3u8` (non-HLS), and `.xspf` streaming audio playlists into
 * direct stream URLs while preserving HLS playlists (`#EXT-X-TARGETDURATION` / `#EXT-X-STREAM-INF`)
 * for direct `libvlc` playback.
 */
object PlaylistUnpacker {
    const val MAX_UNPACK_DEPTH: Int = 3

    enum class PlaylistKind { PLS, M3U, XSPF, HLS, NONE }

    data class UnpackedEntry(
        val url: String,
        val title: String? = null,
    )

    /** Detect playlist kind from URL extension and optional Content-Type header. */
    fun detectKind(url: String, contentType: String? = null): PlaylistKind {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            mime == "application/vnd.apple.mpegurl" || mime == "application/x-mpegurl" -> {
                if (path.endsWith(".m3u8")) PlaylistKind.HLS else PlaylistKind.M3U
            }
            mime == "audio/x-scpls" || path.endsWith(".pls") -> PlaylistKind.PLS
            mime == "audio/x-mpegurl" || mime == "audio/mpegurl" || path.endsWith(".m3u") -> PlaylistKind.M3U
            path.endsWith(".m3u8") -> PlaylistKind.HLS
            mime == "application/xspf+xml" || path.endsWith(".xspf") -> PlaylistKind.XSPF
            else -> PlaylistKind.NONE
        }
    }

    /** True when the body looks like an HLS playlist that libvlc should play directly. */
    fun isHlsBody(body: String): Boolean {
        val upper = body.uppercase(Locale.ROOT)
        return upper.contains("#EXT-X-TARGETDURATION") ||
            upper.contains("#EXT-X-STREAM-INF") ||
            upper.contains("#EXT-X-MEDIA-SEQUENCE")
    }

    /** Parse a SHOUTcast/Icecast `.pls` playlist body. */
    fun parsePls(body: String): List<UnpackedEntry> {
        val files = LinkedHashMap<Int, String>()
        val titles = HashMap<Int, String>()
        for (raw in body.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (value.isEmpty()) continue
            when {
                key.startsWith("File", ignoreCase = true) -> {
                    val idx = key.substring(4).toIntOrNull() ?: continue
                    files[idx] = value
                }
                key.startsWith("Title", ignoreCase = true) -> {
                    val idx = key.substring(5).toIntOrNull() ?: continue
                    titles[idx] = value
                }
            }
        }
        return files.entries.sortedBy { it.key }.map { (idx, url) ->
            UnpackedEntry(url = url, title = titles[idx])
        }
    }

    /** Parse an `.m3u` / `.m3u8` audio playlist body (returns empty list if [isHlsBody] is true). */
    fun parseM3u(body: String): List<UnpackedEntry> {
        if (isHlsBody(body)) return emptyList()
        val out = ArrayList<UnpackedEntry>()
        var pendingTitle: String? = null
        for (raw in body.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val comma = line.indexOf(',')
                if (comma >= 0 && comma + 1 < line.length) {
                    pendingTitle = line.substring(comma + 1).trim().ifEmpty { null }
                }
                continue
            }
            if (line.startsWith("#")) continue
            out += UnpackedEntry(url = line, title = pendingTitle)
            pendingTitle = null
        }
        return out
    }

    /**
     * Parse an `.xspf` XML playlist body with XXE / DOCTYPE strictly disabled.
     * Malformed XML or DOCTYPE payloads return an empty list safely.
     */
    fun parseXspf(body: String): List<UnpackedEntry> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            val doc = dbf.newDocumentBuilder().parse(ByteArrayInputStream(trimmed.toByteArray(Charsets.UTF_8)))
            val tracks = doc.getElementsByTagNameNS("*", "track")
            val out = ArrayList<UnpackedEntry>()
            for (i in 0 until tracks.length) {
                val track = tracks.item(i)
                var loc: String? = null
                var title: String? = null
                val children = track.childNodes
                for (j in 0 until children.length) {
                    val child = children.item(j)
                    val local = (child.localName ?: child.nodeName).lowercase(Locale.ROOT)
                    val text = child.textContent?.trim().orEmpty()
                    if (text.isEmpty()) continue
                    if (local == "location" && loc == null) loc = text
                    if (local == "title" && title == null) title = text
                }
                if (loc != null) out += UnpackedEntry(url = loc, title = title)
            }
            out
        }.getOrDefault(emptyList())
    }

    /**
     * Unpack playlist [body] of [kind] and keep only SSRF-safe HTTP(S) URLs.
     * For [PlaylistKind.HLS] or HLS-tagged M3U bodies, returns a single entry pointing to [sourceUrl].
     */
    fun unpackBody(
        sourceUrl: String,
        body: String,
        kind: PlaylistKind,
    ): List<UnpackedEntry> {
        if (kind == PlaylistKind.HLS || (kind == PlaylistKind.M3U && isHlsBody(body))) {
            return if (ParcelMediaHttpGuard.isPlayableHttpUrl(sourceUrl)) {
                listOf(UnpackedEntry(url = sourceUrl))
            } else {
                emptyList()
            }
        }
        val baseUri = runCatching { URI(sourceUrl) }.getOrNull()
        val rawEntries = when (kind) {
            PlaylistKind.PLS -> parsePls(body)
            PlaylistKind.M3U -> parseM3u(body)
            PlaylistKind.XSPF -> parseXspf(body)
            PlaylistKind.HLS, PlaylistKind.NONE -> emptyList()
        }
        return rawEntries.mapNotNull { entry ->
            val resolved = if (baseUri != null) {
                runCatching { baseUri.resolve(entry.url).toASCIIString() }.getOrElse { entry.url }
            } else {
                entry.url
            }
            if (ParcelMediaHttpGuard.isPlayableHttpUrl(resolved)) {
                entry.copy(url = resolved)
            } else {
                null
            }
        }
    }

    /**
     * Resolves a stream URL, fetching and unpacking `.pls`/`.m3u`/`.xspf` playlists up to
     * [MAX_UNPACK_DEPTH] levels while enforcing [ParcelMediaHttpGuard] and
     * [PcStreamingCache.PLAYLIST_READ_CAP_BYTES].
     */
    fun resolvePlayableUrl(rawUrl: String): UnpackedEntry {
        var current = rawUrl.trim()
        ParcelMediaHttpGuard.validateUrl(current)
        var resolvedTitle: String? = null
        var depth = 0
        while (depth < MAX_UNPACK_DEPTH) {
            depth++
            val kind = detectKind(current)
            if (kind == PlaylistKind.NONE || kind == PlaylistKind.HLS) {
                return UnpackedEntry(url = current, title = resolvedTitle)
            }
            val conn = ParcelMediaHttpGuard.openGuardedConnection(
                rawUrl = current,
                method = "GET",
                headers = mapOf("Accept" to "*/*"),
            )
            val body = try {
                if (conn.responseCode !in 200..299) {
                    return UnpackedEntry(url = current, title = resolvedTitle)
                }
                val detected = detectKind(current, conn.contentType).takeIf { it != PlaylistKind.NONE } ?: kind
                val bytes = conn.inputStream.use { input ->
                    val buf = ByteArray(PcStreamingCache.PLAYLIST_READ_CAP_BYTES)
                    var total = 0
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n <= 0) break
                        total += n
                    }
                    buf.copyOf(total)
                }
                val text = String(bytes, Charsets.UTF_8)
                val entries = unpackBody(current, text, detected)
                val first = entries.firstOrNull()
                    ?: throw BlockedMediaTargetException("Playlist contained no playable public stream URLs")
                if (first.url == current) {
                    return UnpackedEntry(url = current, title = first.title ?: resolvedTitle)
                }
                resolvedTitle = first.title ?: resolvedTitle
                first.url
            } finally {
                conn.disconnect()
            }
            ParcelMediaHttpGuard.validateUrl(body)
            current = body
        }
        return UnpackedEntry(url = current, title = resolvedTitle)
    }
}

/** Live stream metadata extracted from ICY headers / in-band ICY frames or libvlc media meta. */
data class StreamMeta(
    val station: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val nowPlaying: String? = null,
    val genre: String? = null,
    val bitrateKbps: Int? = null,
) {
    /** Best human-readable Now Playing line for the Parcel panel banner. */
    val displayLine: String?
        get() = when {
            !nowPlaying.isNullOrBlank() -> nowPlaying
            !artist.isNullOrBlank() && !title.isNullOrBlank() -> "$artist — $title"
            !title.isNullOrBlank() -> title
            !station.isNullOrBlank() -> station
            else -> null
        }
}

/** Pure ICY header and `StreamTitle='...';` metadata parser. */
object IcyMetadataParser {
    private const val STREAM_TITLE_KEY = "StreamTitle='"
    private val STREAM_TITLE_RE = Regex("""StreamTitle\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)

    /** Parse ICY HTTP response headers (`icy-name`, `icy-genre`, `icy-br`). */
    fun parseHeaders(headers: Map<String, String?>): StreamMeta {
        val lower = headers.entries.associate { (k, v) -> k.lowercase(Locale.ROOT) to v?.trim() }
        val station = lower["icy-name"]?.ifBlank { null }
        val genre = lower["icy-genre"]?.ifBlank { null }
        val br = lower["icy-br"]?.toIntOrNull()?.takeIf { it > 0 }
        return StreamMeta(station = station, genre = genre, bitrateKbps = br)
    }

    /** Extract raw `StreamTitle='...'` string (preserving apostrophes inside titles). */
    fun parseStreamTitle(rawMetadata: String): String? {
        if (rawMetadata.isEmpty()) return null
        val cleaned = rawMetadata.trimEnd('\u0000').trim()
        val startIdx = cleaned.indexOf(STREAM_TITLE_KEY, ignoreCase = true)
        if (startIdx < 0) return null
        val valueStart = startIdx + STREAM_TITLE_KEY.length
        // ICY terminates fields with `';` — prefer that delimiter so titles
        // containing apostrophes (e.g. `Don't Stop`) remain intact.
        val endPair = cleaned.indexOf("';", valueStart)
        val endIdx = when {
            endPair >= 0 -> endPair
            else -> cleaned.lastIndexOf('\'').takeIf { it >= valueStart } ?: cleaned.length
        }
        val title = cleaned.substring(valueStart, endIdx).trim()
        return title.takeIf { it.isNotEmpty() }
    }

    /** Parses `.m3u` or `.pls` playlist bodies and returns the first valid HTTP(S) stream URL. */
    fun extractFirstPlaylistStreamUrl(body: String): String? {
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val candidate = if (line.startsWith("File", ignoreCase = true) && line.contains('=')) {
                line.substringAfter('=').trim()
            } else {
                line
            }
            if (StreamUrlValidator.isValid(candidate)) return candidate
        }
        return null
    }

    /** Parse an in-band ICY metadata block (e.g. `StreamTitle='Artist - Track';StreamUrl='';`). */
    fun parseStreamTitleBlock(rawBlock: String): StreamMeta {
        val cleaned = rawBlock.replace("\u0000", "").trim()
        val match = STREAM_TITLE_RE.find(cleaned) ?: return StreamMeta()
        val rawTitle = match.groupValues[1].trim()
        if (rawTitle.isEmpty()) return StreamMeta()
        val sep = rawTitle.indexOf(" - ")
        return if (sep > 0 && sep + 3 < rawTitle.length) {
            StreamMeta(
                artist = rawTitle.substring(0, sep).trim().ifEmpty { null },
                title = rawTitle.substring(sep + 3).trim().ifEmpty { null },
                nowPlaying = rawTitle,
            )
        } else {
            StreamMeta(title = rawTitle, nowPlaying = rawTitle)
        }
    }

    /** Merge station headers with live track metadata (newer non-blank values win). */
    fun merge(base: StreamMeta, update: StreamMeta): StreamMeta = StreamMeta(
        station = update.station?.ifBlank { null } ?: base.station,
        title = update.title?.ifBlank { null } ?: base.title,
        artist = update.artist?.ifBlank { null } ?: base.artist,
        nowPlaying = update.nowPlaying?.ifBlank { null } ?: base.nowPlaying,
        genre = update.genre?.ifBlank { null } ?: base.genre,
        bitrateKbps = update.bitrateKbps ?: base.bitrateKbps,
    )

    /**
     * Lightweight one-shot ICY metadata probe using `Icy-MetaData: 1` (SSRF-guarded).
     * Reads response headers and, when `icy-metaint` is present and bounded, reads the first
     * in-band metadata block. Safe to call off the EDT; returns empty [StreamMeta] on error.
     */
    fun probeIcyMetadata(rawUrl: String): StreamMeta = runCatching {
        val conn = ParcelMediaHttpGuard.openGuardedConnection(
            rawUrl = rawUrl,
            method = "GET",
            connectTimeoutMs = 5_000,
            readTimeoutMs = 5_000,
            headers = mapOf(PcStreamingCache.ICY_METADATA_HEADER to PcStreamingCache.ICY_METADATA_VALUE),
        )
        try {
            if (conn.responseCode !in 200..299) return StreamMeta()
            val headerMap = LinkedHashMap<String, String?>()
            for (name in listOf("icy-name", "icy-genre", "icy-br", "icy-metaint")) {
                headerMap[name] = conn.getHeaderField(name)
            }
            var meta = parseHeaders(headerMap)
            val metaint = headerMap["icy-metaint"]?.trim()?.toIntOrNull()
            if (metaint != null && metaint in 1..262_144) {
                conn.inputStream.use { input ->
                    var remaining = metaint
                    val skipBuf = ByteArray(4096)
                    while (remaining > 0) {
                        val n = input.read(skipBuf, 0, minOf(skipBuf.size, remaining))
                        if (n <= 0) return meta
                        remaining -= n
                    }
                    val lenByte = input.read()
                    if (lenByte > 0) {
                        val metaLen = lenByte * 16
                        val metaBuf = ByteArray(metaLen)
                        var read = 0
                        while (read < metaLen) {
                            val n = input.read(metaBuf, read, metaLen - read)
                            if (n <= 0) break
                            read += n
                        }
                        val block = String(metaBuf, 0, read, Charsets.UTF_8)
                        meta = merge(meta, parseStreamTitleBlock(block))
                    }
                }
            }
            meta
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(StreamMeta())
}
