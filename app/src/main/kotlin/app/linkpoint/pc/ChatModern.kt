package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.ChatEntry
import java.io.File
import java.util.Properties

/**
 * Chat modernisation (modernization programme pass 2, 2026-12-04) —
 * the three chat behaviours the modern viewers converged on and the
 * bridge lacked: @mentions (official viewer 26.5 / Firestorm),
 * per-group snooze (Catznip, where group snoozing originated), and
 * torn-off IM conversations (Firestorm-style detachable windows).
 *
 * Everything here is bridge-side and pure where it matters: mention
 * detection runs over the core's existing [ChatEntry] fields (sender
 * name, text, outgoing/history flags — no base change needed; see
 * hidden_files/base-spec-chat-surfaces-pass2.md), snooze is a bridge
 * notification preference (the base pushes no notifications of its
 * own), and the torn-off registry is window bookkeeping. The pure
 * logic is exercised directly by `--selftest`.
 */

// ---- @mentions ---------------------------------------------------------------

/** One detected mention: the matched span [start, endExclusive) in the text. */
data class MentionMatch(val start: Int, val endExclusive: Int, val token: String)

/**
 * Detect mentions of the signed-in resident in [text].
 *
 * A mention is a whole-token match (word boundaries, case-insensitive)
 * against any of the resident's name forms: the full name
 * ("Kaleaon Resident"), the first name, the last name when it is not
 * the generic "Resident", or the same forms prefixed with '@'
 * ("@kaleaon", "@Kaleaon Resident"). The '@' form is the explicit
 * modern-viewer pattern; the bare-name form is how SL residents have
 * always addressed each other in local chat. Substring hits inside a
 * longer word never count ("Kaleaons" is not a mention of "Kaleaon").
 */
object MentionDetector {

    /** The name forms that count as addressing [fullName]. */
    fun nameForms(fullName: String): List<String> {
        val parts = fullName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return emptyList()
        val forms = LinkedHashSet<String>()
        forms += parts.joinToString(" ")
        forms += parts.first()
        if (parts.size > 1 && !parts.last().equals("Resident", ignoreCase = true)) {
            forms += parts.last()
        }
        return forms.toList()
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '.'

    /** All mention spans in [text] for [fullName], in order, non-overlapping. */
    fun findMentions(text: String, fullName: String): List<MentionMatch> {
        if (text.isBlank() || fullName.isBlank()) return emptyList()
        val forms = nameForms(fullName)
            .flatMap { form -> listOf("@$form", form) }
            // Longest first so "@Kaleaon Resident" wins over "@Kaleaon".
            .sortedByDescending { it.length }
        val out = mutableListOf<MentionMatch>()
        var i = 0
        while (i < text.length) {
            // A match may only start at a token boundary (the '@' of a
            // mention may itself follow whitespace/punctuation).
            val atBoundary = i == 0 || !isWordChar(text[i - 1])
            var matched = false
            if (atBoundary) {
                for (form in forms) {
                    if (text.regionMatches(i, form, 0, form.length, ignoreCase = true)) {
                        val end = i + form.length
                        if (end >= text.length || !isWordChar(text[end])) {
                            out += MentionMatch(i, end, text.substring(i, end))
                            i = end
                            matched = true
                            break
                        }
                    }
                }
            }
            if (!matched) i++
        }
        return out
    }

    /**
     * True when [entry] should be surfaced as a mention of [fullName]:
     * a live, incoming line (never our own words, never a history row,
     * never a system line) whose text mentions the resident.
     */
    fun isMentionFor(entry: ChatEntry, fullName: String): Boolean {
        if (entry.outgoing || entry.history) return false
        if (entry.fromName.equals(fullName, ignoreCase = true)) return false
        return findMentions(entry.text, fullName).isNotEmpty()
    }
}

// ---- Group snooze (Catznip pattern) ------------------------------------------

/**
 * Per-group notification snooze: while a group is snoozed its chat
 * still renders in the transcript, but it does not raise unread /
 * notification surfaces. Durations follow the Catznip pattern:
 * 1 hour, 8 hours, or until turned back on. State persists per
 * account in a properties file (the [AccessibilityStore] pattern:
 * fail-open load, atomic save via [AtomicFiles]).
 */
object GroupSnooze {
    const val ONE_HOUR_MS: Long = 3_600_000L
    const val EIGHT_HOURS_MS: Long = 28_800_000L
    /** Snoozed with no expiry (until unsnoozed). */
    const val INDEFINITE: Long = Long.MAX_VALUE

    /** groupId -> snooze expiry epoch ms ([INDEFINITE] = no expiry). */
    fun isSnoozed(snoozes: Map<Uuid, Long>, groupId: Uuid, nowMs: Long): Boolean {
        val until = snoozes[groupId] ?: return false
        return until == INDEFINITE || nowMs < until
    }

    /** The map with [groupId] snoozed for [durationMs] from [nowMs]. */
    fun snooze(snoozes: Map<Uuid, Long>, groupId: Uuid, durationMs: Long, nowMs: Long): Map<Uuid, Long> {
        val until = if (durationMs == INDEFINITE) INDEFINITE else nowMs + durationMs
        return snoozes + (groupId to until)
    }

    /** The map with [groupId]'s snooze removed. */
    fun unsnooze(snoozes: Map<Uuid, Long>, groupId: Uuid): Map<Uuid, Long> = snoozes - groupId

    /** The map with expired timed snoozes dropped (indefinite kept). */
    fun pruneExpired(snoozes: Map<Uuid, Long>, nowMs: Long): Map<Uuid, Long> =
        snoozes.filterValues { it == INDEFINITE || nowMs < it }

    fun serialize(snoozes: Map<Uuid, Long>): String = buildString {
        appendLine("# linkpoint-group-snooze v1")
        for ((id, until) in snoozes.entries.sortedBy { it.key.toString() }) {
            appendLine("$id=$until")
        }
    }

    fun parse(text: String?): Map<Uuid, Long> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<Uuid, Long>()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            val id = runCatching { Uuid.parse(t.substring(0, eq).trim()) }.getOrNull() ?: continue
            val until = t.substring(eq + 1).trim().toLongOrNull() ?: continue
            out[id] = until
        }
        return out
    }

    // -- persistence (per account, the waypoint-file pattern) --

    private fun appDir(): File = File(System.getProperty("user.dir") ?: ".")

    fun snoozeFile(gridKey: String, username: String, dir: File = appDir()): File {
        val safe = (gridKey + "-" + username).replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return File(dir, "linkpoint-group-snooze-$safe.properties")
    }

    fun load(gridKey: String, username: String, dir: File = appDir()): Map<Uuid, Long> =
        runCatching { parse(snoozeFile(gridKey, username, dir).takeIf { it.isFile }?.readText()) }
            .getOrDefault(emptyMap())

    fun save(snoozes: Map<Uuid, Long>, gridKey: String, username: String, dir: File = appDir()): Boolean =
        AtomicFiles.writeText(snoozeFile(gridKey, username, dir), serialize(snoozes))
}

// ---- Torn-off IM conversations (Firestorm pattern) ---------------------------

/**
 * Bookkeeping for torn-off (detached) IM conversation windows: the
 * set of partners whose conversation currently lives in its own
 * window. Pure set logic here; Main.kt owns the actual frames and
 * renders the same transcript content into them.
 */
object TornOffConversations {
    fun detach(detached: Set<Uuid>, partner: Uuid): Set<Uuid> = detached + partner
    fun reattach(detached: Set<Uuid>, partner: Uuid): Set<Uuid> = detached - partner
    fun isDetached(detached: Set<Uuid>, partner: Uuid): Boolean = partner in detached
    /** Detached partners that still have a conversation (prune on rebuild). */
    fun prune(detached: Set<Uuid>, livePartners: Set<Uuid>): Set<Uuid> = detached intersect livePartners
}
