package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatInvite
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRole

/**
 * Group chat sessions (mirror cycle 82 — Android PR #5 "group chat sessions,
 * group notices, and interactive pending offer cards", merge 0637ec86).
 *
 * Pure helpers over the base's group surface. The trunk keeps group chat in
 * a separate `GroupChatEntry` map with its own 16-session LRU, 100-notice
 * and 500-line caps and a `startGroupSession` cap-first start; the base has
 * none of that (base follow-up B2) — it routes group traffic through the
 * shared [ChatEntry] list keyed by the group id as its session id, and the
 * bridge opens/closes sessions with `openGroupChat` / `leaveGroupChat`
 * (dialog 15 / 18). These helpers therefore render what the base actually
 * carries, using the trunk's list/preview/badge rules verbatim where they
 * apply. Kept free of Swing so SelfTest can cover the merge/preview rules
 * offline; no live grid is needed for any of this.
 *
 * Base divergences, recorded not papered over:
 * - D1: the base's [GroupNotice] has no `groupName` (trunk's fallback
 *   "first notice's group name" cannot run) — an unknown group is "—".
 * - D2: no 16-session LRU eviction in the base — `openGroups` is the
 *   bridge's own opened set, and "Live" means "we opened it this session",
 *   the same local-start meaning as the trunk's `activeGroupSessions`.
 * - D3: no `startGroupSession` cap-first start — opening sends the UDP
 *   dialog-15 start directly (base `openGroupChat`); the ChatSessionRequest
 *   cap is only used for answering invitations (`acceptGroupChatInvite`).
 * - D4: the trunk's dialog-41 (TYPING_START) bug — it maps typing-start to
 *   creating a `PendingOffer.Friend`, so any resident starting to type
 *   spawns a spurious friendship card — is NOT reproduced here: the bridge
 *   has no typing-event input surface at all, and offers only ever arrive
 *   from the base's `offers` flow. (Android leg V23, must-not-reproduce.)
 */

/** One row of the group-conversations list: the trunk's `GroupsChat` list item, in bridge terms. */
data class PcGroupConversation(
    val groupId: Uuid,
    val name: String,
    /** "From: text" for the last line, or the trunk's tap-to-join / session-active line. */
    val preview: String,
    val lastTimestampMs: Long,
    /** We opened this group's chat this session (the trunk's "Live" badge). */
    val isActive: Boolean,
    /** Pushed full notices waiting in this group (the trunk's notice-count chip). */
    val noticeCount: Int,
    /** Unread non-snoozed messages waiting in this group. */
    val unreadCount: Int = 0,
)

/**
 * The conversation list: membership groups first (the feed's order), then
 * any group we know only from an open session, a pushed notice, or a chat
 * invitation — with the trunk's fallback name "—" (D1: no group name on the
 * base's notice model). Mirrors the trunk's `GroupsChat` `allGroups` build.
 */
fun mergeGroupConversations(
    groups: List<GroupInfo>,
    entries: List<ChatEntry>,
    openGroups: Set<Uuid>,
    notices: Map<Uuid, GroupNotice>,
    invites: List<GroupChatInvite>,
    unreadCounts: Map<Uuid, Int> = emptyMap(),
): List<PcGroupConversation> {
    val byId = LinkedHashMap<Uuid, GroupInfo>(groups.size + openGroups.size + invites.size)
    for (group in groups) {
        byId[group.id] = group
    }
    // Only ids the base can vouch for as groups count as extra
    // conversations: an open session, a pushed notice's group, or a chat
    // invitation's session. A chat entry's session id alone cannot — a
    // 1-to-1 IM session id is an XOR of two agent ids, and nothing in the
    // entry says it is a group.
    for (id in openGroups) {
        if (id !in byId) {
            byId[id] = GroupInfo(id, "—", acceptNotices = true)
        }
    }
    val noticeCounts = HashMap<Uuid, Int>()
    for (notice in notices.values) {
        val gid = notice.groupId
        noticeCounts[gid] = (noticeCounts[gid] ?: 0) + 1
        if (gid !in byId) {
            byId[gid] = GroupInfo(gid, "—", acceptNotices = true)
        }
    }
    for (invite in invites) {
        val sid = invite.sessionId
        if (sid !in byId) {
            byId[sid] = GroupInfo(sid, "—", acceptNotices = true)
        }
    }
    // One pass over chat entries to find the last line per group in the
    // same (timestampMs, id) order `groupChatEntries` renders in — the
    // trunk takes the last arrival, not the first of a timestamp tie.
    val lastByGroup = HashMap<Uuid, ChatEntry>()
    for (entry in entries) {
        if (entry.kind != ChatKind.IM) continue
        val sid = entry.sessionId ?: continue
        if (sid !in byId) continue
        val prev = lastByGroup[sid]
        if (prev == null ||
            entry.timestampMs > prev.timestampMs ||
            (entry.timestampMs == prev.timestampMs && entry.id >= prev.id)
        ) {
            lastByGroup[sid] = entry
        }
    }
    return byId.values.map { g ->
        val last = lastByGroup[g.id]
        val active = g.id in openGroups
        PcGroupConversation(
            groupId = g.id,
            name = g.name.ifBlank { "—" },
            preview = groupConversationPreview(last, active),
            lastTimestampMs = last?.timestampMs ?: 0L,
            isActive = active,
            noticeCount = noticeCounts[g.id] ?: 0,
            unreadCount = (unreadCounts[g.id] ?: 0).coerceAtLeast(0),
        )
    }
}

/** The trunk's preview rule: last line, else the active / tap-to-join line. */
fun groupConversationPreview(last: ChatEntry?, isActive: Boolean): String = when {
    last != null -> "${last.fromName}: ${last.text}"
    isActive -> "Session active — tap to send a message"
    else -> "Tap to join group chat on demand"
}

/** The session-view header line: joined (simulator-confirmed), starting, or not open. */
fun groupSessionStatusText(isActive: Boolean, joined: Boolean): String = when {
    joined -> "Group session active"
    isActive -> "Starting group session…"
    else -> "Chat not open — use Open chat to join it."
}

/** Pushed full notices for one group, newest first — the session view's live-notice strip. */
fun liveNoticesForGroup(notices: Map<Uuid, GroupNotice>, groupId: Uuid): List<GroupNotice> =
    notices.values.filter { it.groupId == groupId }.sortedByDescending { it.timestampSec }

/** One line for a pending chat-session invitation in the Groups tab strip. */
fun groupInviteLine(invite: GroupChatInvite): String {
    val who = invite.fromName.ifBlank { "—" }
    val what = if (invite.voice) "voice chat invitation" else "chat invitation"
    return "Chat invitation from $who — $what" + if (invite.text.isNotBlank()) ": ${invite.text}" else ""
}

/**
 * Render one row in the Groups tab list, showing the active-group badge
 * (`[Active]`), open chat session badge (`[Live]`), unread count, notice count,
 * snooze tag, and preview or notice preference. Pure; covered by --selftest.
 */
fun formatGroupListRow(
    info: GroupInfo,
    row: PcGroupConversation?,
    isActiveGroup: Boolean,
    isSnoozed: Boolean,
): String {
    val activeTag = if (isActiveGroup) "[Active] " else ""
    val snoozedTag = if (isSnoozed) " [snoozed]" else ""
    return if (row == null) {
        "$activeTag${info.name}$snoozedTag — group notices ${if (info.acceptNotices) "on" else "off"}"
    } else {
        val live = if (row.isActive) "[Live] " else ""
        val unread = if (row.unreadCount > 0) " (${row.unreadCount} new)" else ""
        val notices = if (row.noticeCount > 0) " (${row.noticeCount} notices)" else ""
        "$activeTag$live${row.name}$unread$notices$snoozedTag — ${row.preview}"
    }
}

/**
 * Format the Group Info charter and summary panel text. Reports an honest
 * timeout message when the grid did not answer the profile query.
 * Pure; covered by --selftest.
 */
fun formatGroupProfileSummary(
    group: GroupInfo?,
    profile: GroupProfile?,
    founderName: String?,
    timedOut: Boolean,
): String {
    if (group == null) return "Select a group to inspect its details."
    if (profile == null) {
        return if (timedOut) {
            "${group.name}\n\nGroup details did not arrive from the grid (timed out or unsupported on this region)."
        } else {
            "${group.name}\n\nLoading group details…"
        }
    }
    val founder = founderName?.takeIf { it.isNotBlank() }
        ?: if (profile.founderId == Uuid.ZERO) "Unknown" else profile.founderId.toString()
    val enrollment = if (profile.openEnrollment) "Open enrollment" else "Invite only"
    val fee = if (profile.membershipFee > 0) "L$${profile.membershipFee}" else "Free"
    val charter = profile.charter.trim().ifEmpty { "(No charter set)" }
    val sb = StringBuilder()
    sb.append(profile.name.ifBlank { group.name }).append('\n')
    sb.append("Founder: ").append(founder).append('\n')
    sb.append("Members: ").append(profile.memberCount)
        .append("  |  Roles: ").append(profile.roleCount).append('\n')
    sb.append("Enrollment: ").append(enrollment)
        .append("  |  Fee: ").append(fee).append('\n')
    if (profile.memberTitle.isNotBlank()) {
        sb.append("Your title: ").append(profile.memberTitle).append('\n')
    }
    sb.append('\n').append("Charter:\n").append(charter)
    return sb.toString()
}

/** Format one [GroupRole] row for the Group Info roles list. Pure; covered by --selftest. */
fun formatGroupRoleLine(role: GroupRole): String {
    val name = role.name.ifBlank { "Unnamed role" }
    val title = role.title.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
    val members = "${role.memberCount} ${if (role.memberCount == 1) "member" else "members"}"
    val desc = role.description.trim().takeIf { it.isNotEmpty() }?.let { " — $it" } ?: ""
    return "$name$title — $members$desc"
}

/** Format one [GroupMember] row for the Group Info members list. Pure; covered by --selftest. */
fun formatGroupMemberLine(member: GroupMember, resolvedName: String?): String {
    val name = resolvedName?.takeIf { it.isNotBlank() } ?: member.id.toString()
    val title = member.title.trim().ifEmpty { "Member" }
    val ownerTag = if (member.isOwner) " [Owner]" else ""
    val online = member.onlineStatus.trim().ifEmpty { "status unknown" }
    return "$name — $title$ownerTag ($online)"
}

