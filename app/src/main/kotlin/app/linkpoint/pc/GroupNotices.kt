package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import java.time.Instant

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
fun noticeDetailText(notice: GroupNotice): String {
    val body = notice.body.ifBlank { "(no body)" }
    val attachment = notice.attachment?.let { "Attachment: ${it.name} (type ${it.assetType})" }
        ?: "Attachment: none"
    return "From: ${notice.fromName}\n" +
        "Date: ${noticeDateText(notice.timestampSec)}\n" +
        "Subject: ${notice.subject.ifBlank { "(no subject)" }}\n" +
        "\n$body\n" +
        "\n$attachment\n"
}
