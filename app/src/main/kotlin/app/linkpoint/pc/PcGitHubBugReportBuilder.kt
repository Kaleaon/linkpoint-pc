package app.linkpoint.pc

import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportKind
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant

/**
 * Bridge-local port of the Android trunk's `GitHubBugReportBuilder` +
 * `BugReportSanitizer` (PR #20, mirror cycle 84; trunk
 * `core/.../diagnostics/BugReportModels.kt`, blob
 * `a10346c79ac64d4b02c74e42499d45bfa306652b`, merge `474f28cf`).
 * Delete this file when base lands B84-1 (builder in base) + B84-2
 * (hardened sanitizer in base) — the bridge must not become a third
 * schema (B84-3).
 *
 * Adaptations from the trunk, fixed here so the landing does not
 * invent them (spec §4 M6):
 * - The trunk builds from its own rich `BugReport` (severity taxonomy,
 *   exception class, fingerprint, breadcrumbs, material statuses).
 *   The bridge builds from base schema v1 (`BugReport`), which has
 *   none of those: severity label comes from `kind` (CRASH →
 *   "Fatal Crash", ERROR → "Error", MANUAL → "User Feedback");
 *   fingerprint is the bridge rule (first 12 hex of
 *   `sha256Hex(kind + "|" + title + "|" + detail)`) — NOT the trunk
 *   fingerprint, never claimed equal (V15 pins the difference);
 *   exception class is none (schema v1 has no exception field — the
 *   detail's first line is the message, not an exception name; do not
 *   parse one out of it); message = the detail's first 600 chars;
 *   stack trace = the detail itself (schema v1 folds message + stack
 *   into one field); breadcrumbs = the report's `logTail` last 10
 *   lines, labelled "Recent Log Tail", NOT "Breadcrumbs".
 * - The repo is a parameter, default `Kaleaon/linkpoint-pc` — the
 *   trunk hardcodes `Kaleaon/Linkpoint-Android` (trap T84-1); a
 *   Windows crash filed against the Android repo is a wrong-repo
 *   report (V18 guards it).
 * - Timestamps use `java.time.Instant` (JVM bridge; the base
 *   commonMain port in B84-1 will need a portable clock).
 *
 * The truncation ladder is verbatim from the trunk: full body →
 * drop the log tail → binary-search the detail slice, newline-aligned
 * within 120 chars → binary-search the body prefix + note → title 40
 * + "Sanitized crash report copied to clipboard." The FULL Markdown
 * is always returned for the clipboard even when the URL body is
 * truncated.
 */
data class PcGitHubIssuePayload(
    val issueUrl: String,
    val title: String,
    val body: String,
    val fullMarkdown: String,
    val isTruncated: Boolean,
)

/**
 * The hardened sanitizer, ported verbatim from the trunk's
 * `BugReportSanitizer` (same regexes, same order, same replacement
 * strings — including the trunk's `2.0.0.*` IPv4 carve-out, which
 * looks like a typo for a private range but is ported as-is rather
 * than silently "fixed"). Applied to the GITHUB-bound payload only
 * (spec §4 M8): the collector-bound report is redacted only by base
 * `ReportRedactor` until B84-2 lands, and the popup must never claim
 * otherwise.
 */
object PcGitHubSanitizer {
    private const val SECRET_KEYS =
        """[A-Za-z0-9_.\-]*(?:password|passwd|pwd|passphrase|token|secret|api_?key|session_?id|circuit_?code|seed_?capability|cap_?url|mfa_?hash)|pass|authorization|bearer|cookie|set-cookie|id0"""

    /** Second Life & OpenSimulator capability URLs (`/cap/<token>`, `/caps/<token>`, `/CAPS/<token>`). */
    private val capabilityUrlRegex = Regex(
        pattern = """(?i)https?://[^\s"'<>)\],;]+/(?:caps|cap)(?:/[^\s"'<>)\],;]*)?(?=[?#\s"'<>)\],;]|$)""",
    )

    /** Sensitive URL query parameters (`?token=...`, `&session_id=...`, `&password=...`, etc.). */
    private val urlQuerySecretRegex = Regex(
        pattern = """(?i)([?&](?:$SECRET_KEYS)=)(?!\[REDACTED)[^&\s"'<>)\],;]+""",
    )

    /** XML-RPC / LLSD secret elements (`<name>passwd</name><value><string>...</string></value>` or `<key>session_id</key><uuid>...</uuid>`). */
    private val xmlLlsdSecretRegex = Regex(
        pattern = """(?is)(<(?:name|key)>\s*(?:$SECRET_KEYS)\s*</(?:name|key)>\s*(?:<value>\s*)?<(?:string|uuid|uri|binary)>)(?!\[REDACTED)[^<]*(</(?:string|uuid|uri|binary)>)""",
    )

    /** Unquoted or JSON/quoted key-value secret assignments (`password=foo`, `"sessionId": "bar"`). */
    private val secretParamRegex = Regex(
        pattern = """(?i)(?:(["'])($SECRET_KEYS)\1|\b($SECRET_KEYS)\b)\s*[:=]\s*(?!\[REDACTED|"\[REDACTED|'\[REDACTED)("[^"]*"|'[^']*'|[^\s,;&}<>)\]]+)""",
    )
    private val bearerBasicRegex = Regex("""(?i)\b(Bearer|Basic)\s+(?!\[REDACTED)[A-Za-z0-9._\-+/=]{6,}""")
    private val emailRegex = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val urlCredsRegex = Regex("""(https?://)(?!\[REDACTED\]:)([^:@/\s]+):([^@/\s]+)@""")
    private val ipv4Regex = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    fun sanitize(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        out = urlCredsRegex.replace(out, "$1[REDACTED]:[REDACTED]@")
        out = capabilityUrlRegex.replace(out, "[REDACTED_CAP_URL]")
        out = urlQuerySecretRegex.replace(out, "$1[REDACTED]")
        out = xmlLlsdSecretRegex.replace(out, "$1[REDACTED]$2")
        out = secretParamRegex.replace(out) { m ->
            val quote = m.groupValues[1]
            val keyName = m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { "secret" }
            if (quote.isNotEmpty()) {
                "$quote$keyName$quote: \"[REDACTED]\""
            } else {
                "$keyName=[REDACTED]"
            }
        }
        out = bearerBasicRegex.replace(out) { m -> "${m.groupValues[1]} [REDACTED]" }
        out = emailRegex.replace(out, "[REDACTED_EMAIL]")
        out = ipv4Regex.replace(out) { m ->
            val ip = m.value
            if (ip == "127.0.0.1" || ip == "0.0.0.0" || ip.startsWith("2.0.0.")) ip else "[REDACTED_IP]"
        }
        return out
    }
}

/**
 * Bridge-local stopgap for the redaction honesty split (spec §4 M8):
 * the strings the bridge itself passes to `BugReports.capture()`
 * (titles, details, notes, context values) go through the full
 * GitHub sanitizer before they reach the core, so a bare capability
 * URL the bridge itself writes never reaches the on-disk queue. The
 * throwable stack-trace path stays base-owned — the core builds the
 * trace from the throwable inside `DiagnosticsReporter.capture`, and
 * no bridge hook exists there — so a cap URL inside a thrown
 * exception's message still ships to the collector until B84-2
 * lands. Recorded, not hidden: the popup's copy says so (V9).
 */
fun PcCapUrlScrub(text: String): String = PcGitHubSanitizer.sanitize(text)

object PcGitHubBugReportBuilder {
    const val DEFAULT_OWNER_REPO = "Kaleaon/linkpoint-pc"
    const val DEFAULT_MAX_ENCODED_URL_LENGTH = 6_500

    private const val STACK_TRUNCATION_NOTE =
        "… [Stack trace truncated to fit GitHub URL limit — full sanitized report copied to clipboard]"
    private const val BODY_TRUNCATION_NOTE =
        "\n\n… [Report truncated to fit GitHub URL limit — full sanitized report copied to clipboard]"

    /** The bridge fingerprint rule: first 12 hex of SHA-256 over `kind|title|detail`. NOT the trunk fingerprint. */
    fun fingerprint(kind: BugReportKind, title: String, detail: String): String {
        val seed = "${kind.name}|$title|$detail"
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        // 6 bytes = 12 hex chars (take(12) would be 12 bytes = 24 hex).
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    fun severityLabel(kind: BugReportKind): String = when (kind) {
        BugReportKind.CRASH -> "Fatal Crash"
        BugReportKind.ERROR -> "Error"
        BugReportKind.MANUAL -> "User Feedback"
    }

    fun encodeQueryComponent(raw: String): String =
        URLEncoder.encode(raw, Charsets.UTF_8.name()).replace("+", "%20")

    fun composeIssueUrl(ownerRepo: String, title: String, body: String): String =
        "https://github.com/$ownerRepo/issues/new?title=${encodeQueryComponent(title)}&body=${encodeQueryComponent(body)}"

    /**
     * Build the pre-filled GitHub issue URL + full Markdown for a base
     * schema-v1 [report]. [additionalNotes] replaces the notes section
     * (the dialog's notes field); [themeLabel] is the caller's
     * `"layout/palette"` string for the Environment session line ("" =
     * "—"). The payload is fully sanitized; the caller still owns the
     * clipboard copy + browser launch (see [BugReports.sendCrashReportToGitHub]).
     */
    fun build(
        report: BugReport,
        additionalNotes: String = "",
        ownerRepo: String = DEFAULT_OWNER_REPO,
        maxEncodedUrlLength: Int = DEFAULT_MAX_ENCODED_URL_LENGTH,
        themeLabel: String = "",
    ): PcGitHubIssuePayload {
        val safeBudget = maxEncodedUrlLength.coerceAtLeast(320)
        val cleanTitle = PcGitHubSanitizer.sanitize(report.title).take(160)
        val cleanDetail = PcGitHubSanitizer.sanitize(report.detail).take(64_000)
        val cleanNotes = PcGitHubSanitizer.sanitize(additionalNotes.trim()).take(2_000)
        val cleanTail = report.logTail.map { PcGitHubSanitizer.sanitize(it).take(240) }
        val cleanContext = report.context.mapValues { PcGitHubSanitizer.sanitize(it.value).take(240) }
        val issueTitle = safeSlice("[${severityLabel(report.kind)}] ${cleanTitle.ifBlank { "Bug report" }}", 110)
        val fullMarkdown = renderFullMarkdown(
            report = report,
            title = cleanTitle,
            detail = cleanDetail,
            notes = cleanNotes,
            logTail = cleanTail,
            context = cleanContext,
            themeLabel = themeLabel,
        )

        val fullBody = renderIssueBody(
            report = report,
            title = cleanTitle,
            detail = cleanDetail,
            notes = cleanNotes,
            logTail = cleanTail,
            context = cleanContext,
            themeLabel = themeLabel,
            stackSlice = cleanDetail,
            stackTruncated = false,
            includeLogTail = true,
        )
        val fullUrl = composeIssueUrl(ownerRepo, issueTitle, fullBody)
        if (fullUrl.length <= safeBudget) {
            return PcGitHubIssuePayload(fullUrl, issueTitle, fullBody, fullMarkdown, false)
        }

        // First drop the log tail to preserve as much of the stack as possible.
        val noTailFullStack = renderIssueBody(
            report = report,
            title = cleanTitle,
            detail = cleanDetail,
            notes = cleanNotes,
            logTail = cleanTail,
            context = cleanContext,
            themeLabel = themeLabel,
            stackSlice = cleanDetail,
            stackTruncated = false,
            includeLogTail = false,
        )
        val noTailUrl = composeIssueUrl(ownerRepo, issueTitle, noTailFullStack)
        if (noTailUrl.length <= safeBudget) {
            return PcGitHubIssuePayload(
                noTailUrl, issueTitle, noTailFullStack, fullMarkdown,
                cleanTail.isNotEmpty(),
            )
        }

        // Binary-search the detail slice so the final percent-encoded URL fits strictly within safeBudget.
        if (cleanDetail.isNotBlank()) {
            val emptyStackBody = renderIssueBody(
                report = report,
                title = cleanTitle,
                detail = cleanDetail,
                notes = cleanNotes,
                logTail = cleanTail,
                context = cleanContext,
                themeLabel = themeLabel,
                stackSlice = "",
                stackTruncated = true,
                includeLogTail = false,
            )
            if (composeIssueUrl(ownerRepo, issueTitle, emptyStackBody).length <= safeBudget) {
                var low = 0
                var high = cleanDetail.length
                var bestLen = 0
                while (low <= high) {
                    val mid = (low + high) ushr 1
                    val candidateSlice = safeSlice(cleanDetail, mid)
                    val candidateBody = renderIssueBody(
                        report = report,
                        title = cleanTitle,
                        detail = cleanDetail,
                        notes = cleanNotes,
                        logTail = cleanTail,
                        context = cleanContext,
                        themeLabel = themeLabel,
                        stackSlice = candidateSlice,
                        stackTruncated = true,
                        includeLogTail = false,
                    )
                    if (composeIssueUrl(ownerRepo, issueTitle, candidateBody).length <= safeBudget) {
                        bestLen = candidateSlice.length
                        low = mid + 1
                    } else {
                        high = mid - 1
                    }
                }
                val rawSlice = safeSlice(cleanDetail, bestLen)
                // Prefer ending on a clean stack-frame newline if one is close by.
                val lastNewline = rawSlice.lastIndexOf('\n')
                val alignedSlice = if (lastNewline >= (rawSlice.length - 120).coerceAtLeast(1)) {
                    rawSlice.substring(0, lastNewline)
                } else {
                    rawSlice
                }
                val truncatedBody = renderIssueBody(
                    report = report,
                    title = cleanTitle,
                    detail = cleanDetail,
                    notes = cleanNotes,
                    logTail = cleanTail,
                    context = cleanContext,
                    themeLabel = themeLabel,
                    stackSlice = alignedSlice,
                    stackTruncated = true,
                    includeLogTail = false,
                )
                return PcGitHubIssuePayload(
                    composeIssueUrl(ownerRepo, issueTitle, truncatedBody),
                    issueTitle, truncatedBody, fullMarkdown, true,
                )
            }
        }

        // Fallback when metadata/message alone exceeds a very tight budget: binary-search the body prefix directly.
        val baseBody = renderIssueBody(
            report = report,
            title = cleanTitle,
            detail = cleanDetail,
            notes = cleanNotes,
            logTail = cleanTail,
            context = cleanContext,
            themeLabel = themeLabel,
            stackSlice = "",
            stackTruncated = false,
            includeLogTail = false,
        )
        var low = 0
        var high = baseBody.length
        var bestBody = BODY_TRUNCATION_NOTE.trim()
        while (low <= high) {
            val mid = (low + high) ushr 1
            val candidate = safeSlice(baseBody, mid) + BODY_TRUNCATION_NOTE
            if (composeIssueUrl(ownerRepo, issueTitle, candidate).length <= safeBudget) {
                bestBody = candidate
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        var finalUrl = composeIssueUrl(ownerRepo, issueTitle, bestBody)
        var finalTitle = issueTitle
        if (finalUrl.length > safeBudget) {
            finalTitle = safeSlice(issueTitle, 40)
            bestBody = "Sanitized crash report copied to clipboard."
            finalUrl = composeIssueUrl(ownerRepo, finalTitle, bestBody)
        }
        return PcGitHubIssuePayload(finalUrl, finalTitle, bestBody, fullMarkdown, true)
    }

    /** Surrogate-aware slice: never splits a surrogate pair at the cut (trunk `safeSlice`, verbatim). */
    fun safeSlice(text: String, maxChars: Int): String {
        if (maxChars <= 0 || text.isEmpty()) return ""
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && text[end - 1].isHighSurrogate() && end < text.length && text[end].isLowSurrogate()) {
            end -= 1
        }
        return text.substring(0, end)
    }

    private fun sessionLine(context: Map<String, String>, themeLabel: String): String {
        val grid = context["grid"].orEmpty().ifBlank { "—" }
        val region = context["region"].orEmpty().ifBlank { "—" }
        val avatar = context["avatar"].orEmpty().ifBlank { "—" }
        val theme = themeLabel.ifBlank { "—" }
        return "grid `$grid` · region `$region` · avatar `$avatar` · theme `$theme`"
    }

    private fun deviceLine(): String {
        val os = "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})".trim()
        return "$os · Java ${System.getProperty("java.version")}"
    }

    private fun renderIssueBody(
        report: BugReport,
        title: String,
        detail: String,
        notes: String,
        logTail: List<String>,
        context: Map<String, String>,
        themeLabel: String,
        stackSlice: String,
        stackTruncated: Boolean,
        includeLogTail: Boolean,
    ): String = buildString {
        appendLine("## Crash / Bug Summary")
        appendLine("- **Severity:** ${severityLabel(report.kind)}")
        appendLine("- **Fingerprint:** `${fingerprint(report.kind, title, detail)}`")
        appendLine("- **Timestamp:** ${Instant.ofEpochMilli(report.epochMs)}")
        appendLine()
        appendLine("## Environment")
        appendLine("- **App Version:** ${report.appVersion.ifBlank { "—" }} (Filament ${FilamentVersion.FILAMENT_VERSION})")
        appendLine("- **Device:** ${deviceLine()}")
        appendLine("- **Session:** ${sessionLine(context, themeLabel)}")
        if (notes.isNotBlank()) {
            appendLine()
            appendLine("## User Notes")
            appendLine(notes)
        }
        appendLine()
        appendLine("## Error Message")
        appendLine(detail.take(600).ifBlank { "—" })
        if (stackSlice.isNotBlank() || stackTruncated) {
            appendLine()
            appendLine("## Stack Trace")
            appendLine("```text")
            if (stackSlice.isNotBlank()) {
                appendLine(stackSlice.trimEnd())
            }
            if (stackTruncated) {
                appendLine(STACK_TRUNCATION_NOTE)
            }
            appendLine("```")
        }
        if (includeLogTail && logTail.isNotEmpty()) {
            appendLine()
            appendLine("## Recent Log Tail")
            for (line in logTail.takeLast(10)) {
                appendLine("- $line")
            }
        }
        appendLine()
        append("_Sanitized automatically by Linkpoint — passwords, auth tokens, session IDs, and capability URLs redacted._")
    }

    private fun renderFullMarkdown(
        report: BugReport,
        title: String,
        detail: String,
        notes: String,
        logTail: List<String>,
        context: Map<String, String>,
        themeLabel: String,
    ): String = buildString {
        appendLine("# Linkpoint Bug Report (Windows)")
        appendLine()
        appendLine("- **ID:** `${report.id}` (fingerprint `${fingerprint(report.kind, title, detail)}`)")
        appendLine("- **Severity:** ${severityLabel(report.kind)}")
        appendLine("- **Timestamp:** ${Instant.ofEpochMilli(report.epochMs)}")
        appendLine("- **Title:** $title")
        appendLine()
        appendLine("## Environment")
        appendLine("- **App Version:** ${report.appVersion.ifBlank { "—" }} (Filament ${FilamentVersion.FILAMENT_VERSION})")
        appendLine("- **Device:** ${deviceLine()}")
        appendLine("- **Session:** ${sessionLine(context, themeLabel)}")
        if (notes.isNotBlank()) {
            appendLine()
            appendLine("## User Notes")
            appendLine(notes)
        }
        appendLine()
        appendLine("## Error Message")
        appendLine(detail.take(600).ifBlank { "—" })
        if (detail.isNotBlank()) {
            appendLine()
            appendLine("## Stack Trace")
            appendLine("```text")
            appendLine(detail.trimEnd())
            appendLine("```")
        }
        if (logTail.isNotEmpty()) {
            appendLine()
            appendLine("## Recent Log Tail")
            for (line in logTail.takeLast(10)) {
                appendLine("- $line")
            }
        }
        appendLine()
        append("_Sanitized automatically by Linkpoint PC — passwords, auth tokens, session IDs, and capability URLs redacted from the GitHub payload._")
    }
}
