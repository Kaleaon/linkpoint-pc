package app.linkpoint.pc

import app.linkpoint.core.login.LoginClient
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToInt

/**
 * Parsed destination from a Second Life / OpenSim SLurl (`secondlife://`, `sl://`, `hop://`,
 * `https://maps.secondlife.com/secondlife/`), a `uri:Region&x&y&z` login start location, or a
 * `Region/x/y/z` / plain region string.
 *
 * Bridge-local port of the Android trunk's `app.linkpoint.core.tools.SlurlParser` /
 * `SlurlDestination` (Linkpoint-Android remote main 9fc18230, mirror cycle 74) — same
 * rules, same vectors (see `runMirrorCycle74SlurlChecks` in SelfTest.kt). The `Pc`
 * prefix marks it as the bridge's own copy: it exists because linkpoint-base has
 * no SLurl parser yet and base-seed work is flag-blocked (Session 2 notice; U-67
 * in flight there). BASE FOLLOW-UP (O-SLURL-1): when the base loop lands the
 * parser in linkpoint-base commonMain, DELETE this file and switch every use
 * to the core type — the vectors are written to port 1:1, so the swap is
 * mechanical. Until then this file is the only SLurl parser the Windows
 * bridge (and its WinUI 3 follow-up) may use.
 *
 * The parser is pure: no network, no session, no grid lookup. A region name
 * is never guessed from a URL that is not a SLurl — `parseUrl` rejects plain
 * region names so an external deep link only ever fires on a genuine SLurl.
 */
data class PcSlurlDestination(
    val region: String,
    val x: Int = PcSlurlParser.DEFAULT_X,
    val y: Int = PcSlurlParser.DEFAULT_Y,
    val z: Int = PcSlurlParser.DEFAULT_Z,
    val gridHost: String? = null,
) {
    /** Login `start` parameter format validated through [LoginClient.normalizeStart]. */
    fun toStartLocationUri(): String = LoginClient.normalizeStart("uri:$region&$x&$y&$z")

    fun toDisplayLabel(): String = "$region ($x, $y, $z)"

    fun toCoordinatePath(): String = "$region/$x/$y/$z"
}

/**
 * Pure-Kotlin SLurl and coordinate string parser modeled after Official Viewer `llslurl.cpp`
 * (via the Android trunk port above). Do NOT invent SLurl forms: the official viewer /
 * Firestorm govern, and every accepted form below is one the trunk's vectors pin.
 */
object PcSlurlParser {
    const val DEFAULT_X = 128
    const val DEFAULT_Y = 128
    const val DEFAULT_Z = 30
    const val MIN_XY = 0
    const val MAX_XY = 255
    const val MIN_Z = 0
    const val MAX_Z = 4095

    private val REGION_NAME_REGEX = Regex("""[\w .'-]{1,64}""")
    private val HOST_AUTHORITY_REGEX = Regex("""(\[[0-9a-fA-F:]+\]|[A-Za-z0-9.-]+)(:\d{1,5})?""")
    private val WEB_SLURL_HOSTS = setOf(
        "maps.secondlife.com",
        "slurl.com",
        "www.slurl.com",
    )

    /**
     * Strictly parses explicit SLurl link schemes (`secondlife://`, `sl://`, `hop://`,
     * `http(s)://maps.secondlife.com/secondlife/`, `http(s)://(www.)slurl.com/secondlife/`).
     * Rejects plain region names so external deep links and chat-link interceptors
     * only trigger on genuine SLurl links.
     */
    fun parseUrl(rawUrl: String): PcSlurlDestination? {
        val url = rawUrl.trim()
        if (url.isEmpty()) return null
        val stripped = stripQueryAndFragment(url)

        return when {
            stripped.startsWith("secondlife://", ignoreCase = true) ->
                parseViewerScheme(stripped.substring("secondlife://".length))

            stripped.startsWith("sl://", ignoreCase = true) ->
                parseViewerScheme(stripped.substring("sl://".length))

            stripped.startsWith("hop://", ignoreCase = true) ->
                parseHopScheme(stripped.substring("hop://".length))

            stripped.startsWith("https://", ignoreCase = true) ->
                parseWebMapScheme(stripped.substring("https://".length))

            stripped.startsWith("http://", ignoreCase = true) ->
                parseWebMapScheme(stripped.substring("http://".length))

            else -> null
        }
    }

    /**
     * Parses any SLurl link supported by [parseUrl], `uri:Region&x&y&z` login start URIs,
     * `Region/x/y/z` coordinate strings, and plain region names.
     */
    fun parse(rawInput: String): PcSlurlDestination? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null

        parseUrl(input)?.let { return it }

        if (input.startsWith("uri:", ignoreCase = true)) {
            return parseStartUri(input.substring(4))
        }

        // Reject any other URI schemes (e.g. https://example.com, javascript:, mailto:)
        // rather than misinterpreting them as region names.
        if (input.contains(':')) return null

        val clean = stripQueryAndFragment(input).trim().trim('/')
        if (clean.isEmpty()) return null
        return parseRegionSegments(clean.split('/'), gridHost = null)
    }

    /** Maps a known SLurl/hop grid authority to a built-in grid key, if recognized. */
    fun matchKnownGridKey(gridHost: String?): String? {
        val host = gridHost?.substringBefore(':')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            host == "osgrid.org" || host.endsWith(".osgrid.org") -> "osgrid"
            host == "kitely.com" || host.endsWith(".kitely.com") -> "kitely"
            host.contains("aditi.lindenlab.com") -> "aditi"
            host.contains("agni.lindenlab.com") || host.endsWith(".secondlife.com") -> "agni"
            else -> null
        }
    }

    private fun parseViewerScheme(body: String): PcSlurlDestination? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null

        // Handle secondlife:///app/... and secondlife://app/...
        val normalizedApp = trimmed.trimStart('/')
        if (normalizedApp.startsWith("app/", ignoreCase = true)) {
            val afterApp = normalizedApp.substring("app/".length)
            val locationRemainder = when {
                afterApp.startsWith("teleport/", ignoreCase = true) -> afterApp.substring("teleport/".length)
                afterApp.startsWith("worldmap/", ignoreCase = true) -> afterApp.substring("worldmap/".length)
                else -> return null
            }
            val clean = locationRemainder.trim('/')
            if (clean.isEmpty()) return null
            return parseRegionSegments(clean.split('/'), gridHost = null)
        }

        val clean = normalizedApp.trimEnd('/')
        if (clean.isEmpty()) return null
        val segments = clean.split('/')

        // Support grid-qualified viewer SLurls like secondlife://util.aditi.lindenlab.com/secondlife/Region/x/y/z
        if (segments.size >= 3 &&
            segments[1].equals("secondlife", ignoreCase = true) &&
            HOST_AUTHORITY_REGEX.matches(segments[0]) &&
            segments[0].contains('.')
        ) {
            return parseRegionSegments(segments.drop(2), gridHost = segments[0])
        }

        return parseRegionSegments(segments, gridHost = null)
    }

    private fun parseHopScheme(body: String): PcSlurlDestination? {
        val slash = body.indexOf('/')
        if (slash <= 0 || slash + 1 >= body.length) return null
        val host = body.substring(0, slash).trim()
        if (!HOST_AUTHORITY_REGEX.matches(host)) return null

        val remainder = body.substring(slash + 1).trim('/')
        if (remainder.isEmpty()) return null

        if (remainder.startsWith("app/", ignoreCase = true)) {
            val afterApp = remainder.substring("app/".length)
            val locationRemainder = when {
                afterApp.startsWith("teleport/", ignoreCase = true) -> afterApp.substring("teleport/".length)
                afterApp.startsWith("worldmap/", ignoreCase = true) -> afterApp.substring("worldmap/".length)
                else -> return null
            }.trim('/')
            if (locationRemainder.isEmpty()) return null
            return parseRegionSegments(locationRemainder.split('/'), gridHost = host)
        }

        return parseRegionSegments(remainder.split('/'), gridHost = host)
    }

    private fun parseWebMapScheme(body: String): PcSlurlDestination? {
        val slash = body.indexOf('/')
        if (slash <= 0 || slash + 1 >= body.length) return null
        val host = body.substring(0, slash).substringBefore(':').lowercase()
        if (host !in WEB_SLURL_HOSTS) return null

        val path = body.substring(slash + 1).trim('/')
        val prefix = "secondlife/"
        if (!path.startsWith(prefix, ignoreCase = true)) return null
        val remainder = path.substring(prefix.length).trim('/')
        if (remainder.isEmpty()) return null
        return parseRegionSegments(remainder.split('/'), gridHost = null)
    }

    private fun parseStartUri(body: String): PcSlurlDestination? {
        val trimmed = stripQueryAndFragment(body).trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('&')
        if (parts.size != 1 && parts.size != 4) return null
        return parseRegionSegments(parts, gridHost = null)
    }

    private fun parseRegionSegments(segments: List<String>, gridHost: String?): PcSlurlDestination? {
        if (segments.isEmpty() || segments.size > 4) return null
        if (segments.any { it.isEmpty() }) return null

        val decodedRegion = decodePercentUtf8(segments[0])?.trim() ?: return null
        if (!REGION_NAME_REGEX.matches(decodedRegion)) return null

        val x = if (segments.size >= 2) {
            parseCoordinate(segments[1])?.coerceIn(MIN_XY, MAX_XY) ?: return null
        } else {
            DEFAULT_X
        }
        val y = if (segments.size >= 3) {
            parseCoordinate(segments[2])?.coerceIn(MIN_XY, MAX_XY) ?: return null
        } else {
            DEFAULT_Y
        }
        val z = if (segments.size >= 4) {
            parseCoordinate(segments[3])?.coerceIn(MIN_Z, MAX_Z) ?: return null
        } else {
            DEFAULT_Z
        }

        return PcSlurlDestination(
            region = decodedRegion,
            x = x,
            y = y,
            z = z,
            gridHost = gridHost,
        )
    }

    private fun parseCoordinate(token: String): Int? {
        val s = token.trim()
        if (s.isEmpty()) return null
        s.toIntOrNull()?.let { return it }
        val dbl = s.toDoubleOrNull() ?: return null
        if (!dbl.isFinite()) return null
        return dbl.roundToInt()
    }

    private fun stripQueryAndFragment(value: String): String =
        value.substringBefore('?').substringBefore('#')

    private fun decodePercentUtf8(value: String): String? {
        if (!value.contains('%')) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%') {
                if (i + 2 >= value.length) return null
                val hi = Character.digit(value[i + 1], 16)
                val lo = Character.digit(value[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                i += 1
            }
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching { decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString() }.getOrNull()
    }
}

/** The login form's start-location modes — Last / Home / Custom region or SLurl (mirror cycle 74). */
enum class PcStartMode {
    LAST,
    HOME,
    CUSTOM,
}

/**
 * Resolves the login form's start-location choice to the `start` string a
 * [LoginRequest] carries (through [LoginClient.normalizeStart] at the
 * `buildParams` call site — this function returns the raw value, and the
 * core validates it again at login). Returns null when CUSTOM input is not
 * a valid region name, `Region/x/y/z`, or SLurl — the caller shows the
 * honest line and attempts no login. Mirrors the Android LoginScreen's
 * custom-start validation ("Enter a valid region name, Region/x/y/z, or
 * SLurl"), in bridge terms.
 */
fun resolvePcLoginStart(mode: PcStartMode, customInput: String): String? = when (mode) {
    PcStartMode.LAST -> "last"
    PcStartMode.HOME -> "home"
    PcStartMode.CUSTOM -> PcSlurlParser.parse(customInput)?.toStartLocationUri()
}

/**
 * Maps an external SLurl's grid authority to one of the login form's picker
 * grid keys — but ONLY when that key is actually offered by the picker.
 * The picker offers agni / osgrid / local; a Kitely or Aditi SLurl matches
 * a real grid key the bridge cannot select, so it returns null and the
 * login stays on the grid the user already picked (the start location
 * still applies — the region may exist on the user's custom grid). Never
 * silently switch the user to a grid they did not pick. (O-SLURL-2:
 * Kitely/Aditi picker entries are a follow-up, not this cycle.)
 */
fun pickerGridKeyForSlurl(dest: PcSlurlDestination, availableKeys: Set<String>): String? {
    val matched = PcSlurlParser.matchKnownGridKey(dest.gridHost) ?: return null
    return matched.takeIf { it in availableKeys }
}
