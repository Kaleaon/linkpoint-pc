package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import java.time.Instant
import kotlinx.datetime.Instant as KInstant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.minutes

/**
 * Group notices (design §14 U-14, JOE DIRECTIVE item 2 gap closure C2).
 *
 * Pure helpers over the base's notice surface — the list path
 * (`ViewerSession.requestGroupNotices` → `groupStore.noticeLists`) and the
 * full-notice path (`requestGroupNotice` → dialog 37 → `groupStore.notices`,
 * plus pushed notices, dialog 32). The bridge reads the two flows directly;
 * the WinUI 3 shell reads the same data through `lp_group_notices_json`
 * (groups-screen-spec §7.3). Kept free of Swing so SelfTest can cover the
 * merge/render rules offline; no live grid is needed for any of this.
 */

/** A notice timestamp as display text; 0/negative means the grid sent none. */
fun noticeDateText(timestampSec: Long): String =
    if (timestampSec <= 0) "unknown date" else Instant.ofEpochSecond(timestampSec).toString()

/** One line for a notice in the list: subject — sender · date, plus an attachment marker. */
fun noticeSummaryLine(summary: GroupNoticeSummary): String {
    val subject = summary.subject.ifBlank { "(no subject)" }
    val attachment = if (summary.hasAttachment) " [attachment]" else ""
    return "$subject — ${summary.fromName} · ${noticeDateText(summary.timestampSec)}$attachment"
}

/**
 * The list the Notices view shows for one group: the last
 * GroupNoticesListReply summaries, plus any full notice already in the
 * store (a pushed dialog-32 notice, or one fetched by id) that the list
 * reply did not carry — as a synthetic summary, so a fresh push is
 * readable before the next list fetch. Deduplicated by notice id,
 * newest first.
 */
fun mergedNoticeSummaries(
    groupId: Uuid,
    lists: Map<Uuid, List<GroupNoticeSummary>>,
    full: Map<Uuid, GroupNotice>,
): List<GroupNoticeSummary> {
    val listed = lists[groupId].orEmpty()
    val listedIds = listed.map { it.id }.toSet()
    val extra = full.values
        .filter { it.groupId == groupId && it.id !in listedIds }
        .map {
            GroupNoticeSummary(
                it.id, it.timestampSec, it.fromName, it.subject,
                it.attachment != null, it.attachment?.assetType ?: 0,
            )
        }
    return (listed + extra).sortedByDescending { it.timestampSec }
}

/** The detail text for one full notice: headers, body, attachment line. */
fun noticeDetailText(notice: GroupNotice): String = noticeDetailText(notice, answered = null)

/**
 * The detail text with the bridge-local attachment answer applied: the
 * base's [GroupNotice] carries no attachment state (base follow-up B5),
 * so an answer given this session is recorded in the shell's own map and
 * rendered here. `answered` is true when we accepted, false when we
 * declined, null when the attachment is still unanswered.
 */
fun noticeDetailText(notice: GroupNotice, answered: Boolean?): String {
    val body = notice.body.ifBlank { "(no body)" }
    val attachment = notice.attachment?.let {
        val state = when (answered) {
            true -> " — accepted (this session)"
            false -> " — declined (this session)"
            null -> ""
        }
        "Attachment: ${it.name} (type ${it.assetType})$state"
    } ?: "Attachment: none"
    return "From: ${notice.fromName}\n" +
        "Date: ${noticeDateText(notice.timestampSec)}\n" +
        "Subject: ${notice.subject.ifBlank { "(no subject)" }}\n" +
        "\n$body\n" +
        "\n$attachment\n"
}

private val NOTICE_EVENT_HINT =
    Regex("""\b(event|party|dj|live|meeting|class|show|concert|set|slt|am|pm|20\d{2}-\d{1,2}-\d{1,2})\b""", RegexOption.IGNORE_CASE)
private val NOTICE_SLURL_REGEX =
    Regex("""secondlife://[^\s<>"]+""", RegexOption.IGNORE_CASE)

/**
 * Heuristic for highlighting calendar export on event-oriented group
 * notices (trunk `Ics.looksLikeEventNotice`, verbatim regexes).
 */
fun looksLikeEventNotice(subject: String, body: String): Boolean {
    val combined = "$subject\n$body"
    return NOTICE_EVENT_HINT.containsMatchIn(combined) || NOTICE_SLURL_REGEX.containsMatchIn(combined)
}

private val NOTICE_ISO_DATE_TIME =
    Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})(?:[T\s]+(\d{1,2}):(\d{2}))?\b""")
private val NOTICE_US_DATE_TIME =
    Regex("""\b(\d{1,2})/(\d{1,2})/(20\d{2})(?:\s+(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|AM|PM)?)?\b""")
private val NOTICE_TIME_AMPM =
    Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|AM|PM)\s*(SLT|PST|PDT|UTC|GMT)?\b""")

private fun noticeTo24Hour(hour: Int, ampm: String): Int {
    if (ampm.isEmpty()) return hour.coerceIn(0, 23)
    val h = hour % 12
    return if (ampm.equals("pm", ignoreCase = true)) h + 12 else h
}

/**
 * Build the .ics text for a group notice (trunk `Ics.fromGroupNotice`,
 * ported to kotlinx-datetime — the trunk's java.time version cannot run
 * in commonMain, and the base's `Ics` object (build/fileName) is the
 * shared half; this is the bridge-local half, base follow-up B5).
 * Extracts any date/time (including SLT/PST/PDT) and SLurl location
 * mentioned in the notice, or defaults to the next upcoming hour;
 * 60-minute duration (minimum 15), one 15-minute reminder. The SLT zone
 * is America/Los_Angeles, the same zone the trunk pins.
 */
fun buildNoticeIcs(
    notice: GroupNotice,
    groupName: String,
    nowMs: Long = System.currentTimeMillis(),
    durationMinutes: Long = 60L,
): String {
    val now = KInstant.fromEpochMilliseconds(nowMs)
    val combined = "${notice.subject}\n${notice.body}"
    val effectiveZone = when {
        Regex("""\b(SLT|PST|PDT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ->
            TimeZone.of("America/Los_Angeles")
        Regex("""\b(UTC|GMT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> TimeZone.UTC
        else -> TimeZone.UTC
    }
    val start = parseNoticeStartInstant(combined, now, effectiveZone)
    val location = NOTICE_SLURL_REGEX.find(combined)?.value
    val header = buildString {
        if (groupName.isNotBlank() && groupName != "—") append("Group: ").append(groupName).append('\n')
        if (notice.fromName.isNotBlank()) append("From: ").append(notice.fromName).append('\n')
        if (notice.body.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append(notice.body.trim())
        }
    }.ifBlank { null }
    val summary = notice.subject.ifBlank { groupName.takeIf { it != "—" } ?: "Second Life group notice" }
    return Ics.build(
        IcsEvent(
            uid = "${notice.id}@linkpoint",
            summary = summary,
            start = start,
            end = start + durationMinutes.coerceAtLeast(15L).minutes,
            description = header,
            location = location,
            stamp = now,
            reminders = listOf(15),
        ),
    )
}

private fun parseNoticeStartInstant(text: String, now: KInstant, zone: TimeZone): KInstant {
    NOTICE_ISO_DATE_TIME.find(text)?.let { m ->
        val y = m.groupValues[1].toIntOrNull()
        val mo = m.groupValues[2].toIntOrNull()
        val d = m.groupValues[3].toIntOrNull()
        val hh = m.groupValues[4].toIntOrNull() ?: 12
        val mm = m.groupValues[5].toIntOrNull() ?: 0
        if (y != null && mo in 1..12 && d in 1..31 && hh in 0..23 && mm in 0..59) {
            runCatching { return LocalDateTime(y, mo!!, d!!, hh, mm).toInstant(zone) }.getOrNull()?.let { return it }
        }
    }
    NOTICE_US_DATE_TIME.find(text)?.let { m ->
        val mo = m.groupValues[1].toIntOrNull()
        val d = m.groupValues[2].toIntOrNull()
        val y = m.groupValues[3].toIntOrNull()
        val rawHour = m.groupValues[4].toIntOrNull()
        val mm = m.groupValues[5].toIntOrNull() ?: 0
        val ampm = m.groupValues[6]
        val hh = if (rawHour != null) noticeTo24Hour(rawHour, ampm) else 12
        if (y != null && mo in 1..12 && d in 1..31 && hh in 0..23 && mm in 0..59) {
            runCatching { return LocalDateTime(y, mo!!, d!!, hh, mm).toInstant(zone) }.getOrNull()?.let { return it }
        }
    }
    NOTICE_TIME_AMPM.find(text)?.let { m ->
        val rawHour = m.groupValues[1].toIntOrNull()
        val mm = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3]
        val tzToken = m.groupValues[4].uppercase()
        val timeZone = when (tzToken) {
            "SLT", "PST", "PDT" -> TimeZone.of("America/Los_Angeles")
            "UTC", "GMT" -> TimeZone.UTC
            else -> zone
        }
        if (rawHour != null && rawHour in 1..12 && mm in 0..59) {
            val hh = noticeTo24Hour(rawHour, ampm)
            val zNow = now.toLocalDateTime(timeZone)
            var candidateDate = zNow.date
            var candidate = LocalDateTime(candidateDate, LocalTime(hh, mm)).toInstant(timeZone)
            if (candidate <= now) {
                candidateDate = LocalDate.fromEpochDays(candidateDate.toEpochDays() + 1)
                candidate = LocalDateTime(candidateDate, LocalTime(hh, mm)).toInstant(timeZone)
            }
            return candidate
        }
    }
    val truncated = now.epochSeconds - (now.epochSeconds % 3600)
    return KInstant.fromEpochSeconds(truncated + 3600)
}
