package app.linkpoint.pc

import java.net.URI
import java.util.Locale

/**
 * Shared HTTP/HTTPS URL allowlist for external browser launches in the JVM bridge,
 * matching the policy in `winui/LinkpointWinUI/NotificationCenterPolicy.h`
 * (`validateLoadUrl`).
 *
 * No-log rule: neither valid nor rejected URLs are ever written to [AppLog].
 */
sealed class ExternalUrlValidation {
    data class Valid(
        val uri: URI,
        val url: String,
        val scheme: String,
        val host: String,
    ) : ExternalUrlValidation()

    data class Rejected(val reason: String) : ExternalUrlValidation()
}

/** Status line shown when a PendingOffer.LoadUrl fails HTTP/HTTPS validation. */
const val LOAD_URL_REJECTED_LINE =
    "Blocked web page offer: only HTTP and HTTPS links are supported."

/** Status line shown when a validated PendingOffer.LoadUrl cannot be opened in a browser. */
const val LOAD_URL_NO_BROWSER_LINE =
    "Could not open web page in your browser."

/**
 * Validate an external URL before handing it to the system browser:
 * - trims leading/trailing whitespace and rejects empty strings
 * - rejects ASCII control characters, embedded whitespace, and ISO control characters
 * - requires an `http` or `https` scheme (case-insensitive)
 * - parses with [java.net.URI] and requires a non-empty destination host
 */
fun validateExternalUrl(raw: String?): ExternalUrlValidation {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) {
        return ExternalUrlValidation.Rejected("Empty URL")
    }
    for (ch in trimmed) {
        val code = ch.code
        if (code <= 0x20 || code == 0x7F || ch.isWhitespace() || ch.isISOControl()) {
            return ExternalUrlValidation.Rejected(
                "URL contains invalid whitespace or control characters",
            )
        }
    }
    val colon = trimmed.indexOf(':')
    if (colon <= 0) {
        return ExternalUrlValidation.Rejected("Missing URL scheme")
    }
    val rawScheme = trimmed.substring(0, colon).lowercase(Locale.ROOT)
    if (rawScheme != "https" && rawScheme != "http") {
        return ExternalUrlValidation.Rejected(
            "Unsupported scheme '$rawScheme' (only https and http are allowed)",
        )
    }
    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return ExternalUrlValidation.Rejected("Malformed URL")
    }
    val parsedScheme = uri.scheme?.lowercase(Locale.ROOT)
    if (parsedScheme != "https" && parsedScheme != "http") {
        return ExternalUrlValidation.Rejected(
            "Unsupported scheme '${parsedScheme.orEmpty()}' (only https and http are allowed)",
        )
    }
    val rawHost = uri.host
    if (rawHost.isNullOrBlank()) {
        return ExternalUrlValidation.Rejected("URL must include a destination host")
    }
    val host = if (rawHost.startsWith('[') && rawHost.endsWith(']') && rawHost.length > 2) {
        rawHost.substring(1, rawHost.length - 1)
    } else {
        rawHost
    }
    return ExternalUrlValidation.Valid(
        uri = uri,
        url = trimmed,
        scheme = parsedScheme,
        host = host,
    )
}

/**
 * Validate [url] with [validateExternalUrl] and invoke [launcher] only when valid.
 * Never logs [url] and never throws.
 */
internal fun openValidatedUrl(url: String, launcher: (URI) -> Boolean): Boolean {
    val validated = validateExternalUrl(url) as? ExternalUrlValidation.Valid ?: return false
    return try {
        launcher(validated.uri)
    } catch (_: Exception) {
        false
    }
}
