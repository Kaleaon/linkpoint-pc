package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary

/** Sort modes for the desktop Groups list. */
enum class PcGroupListSortMode(val label: String) {
    NAME_ASC("Name (A-Z)"),
    NAME_DESC("Name (Z-A)"),
    UNREAD_FIRST("Unread first"),
    CONTRIBUTION_DESC("Tier contribution"),
}

/** Sort modes for the desktop Group Notices list. */
enum class PcGroupNoticeSortMode(val label: String) {
    NEWEST_FIRST("Newest first"),
    OLDEST_FIRST("Oldest first"),
    SUBJECT_ASC("Subject (A-Z)"),
    SENDER_ASC("Sender (A-Z)"),
}

/** Filter modes for the desktop Nearby / Radar avatar list. */
enum class PcRadarAvatarFilter(val label: String) {
    ALL("All nearby"),
    FRIENDS_ONLY("Friends only"),
    NON_FRIENDS("Non-friends"),
    WITHIN_20M("Chat range (<= 20m)"),
    WITHIN_96M("Shout range (<= 96m)"),
}

/** Sort modes for the desktop Nearby / Radar avatar list. */
enum class PcRadarAvatarSort(val label: String) {
    DISTANCE_ASC("Nearest first"),
    DISTANCE_DESC("Farthest first"),
    NAME_ASC("Name (A-Z)"),
    NAME_DESC("Name (Z-A)"),
}

/** Lightweight radar avatar row model for pure desktop filtering and sorting. */
data class PcRadarEntry(
    val id: Uuid,
    val name: String,
    val distanceMeters: Float,
    val isFriend: Boolean,
    val contactSetName: String? = null,
)

/**
 * Pure per-group unread message & notice counter tracker for the Groups tab.
 * Keeps chat and notice unread counts separate while exposing a combined total.
 */
class PcGroupUnreadTracker {
    private val unreadChat = LinkedHashMap<Uuid, Int>()
    private val unreadNotices = LinkedHashMap<Uuid, Int>()

    fun recordChatMessage(groupId: Uuid, isSelectedGroup: Boolean) {
        if (isSelectedGroup) return
        unreadChat[groupId] = (unreadChat[groupId] ?: 0) + 1
    }

    fun recordNotice(groupId: Uuid, isSelectedGroup: Boolean) {
        if (isSelectedGroup) return
        unreadNotices[groupId] = (unreadNotices[groupId] ?: 0) + 1
    }

    fun markGroupRead(groupId: Uuid) {
        unreadChat.remove(groupId)
        unreadNotices.remove(groupId)
    }

    fun unreadChatCount(groupId: Uuid): Int = unreadChat[groupId] ?: 0
    fun unreadNoticeCount(groupId: Uuid): Int = unreadNotices[groupId] ?: 0
    fun totalUnread(groupId: Uuid): Int = unreadChatCount(groupId) + unreadNoticeCount(groupId)
    fun totalAcrossAllGroups(): Int = unreadChat.values.sum() + unreadNotices.values.sum()

    fun snapshotTotals(): Map<Uuid, Int> {
        val keys = unreadChat.keys + unreadNotices.keys
        return keys.associateWith { totalUnread(it) }.filterValues { it > 0 }
    }

    fun clear() {
        unreadChat.clear()
        unreadNotices.clear()
    }
}

/** Pure desktop sort and filter helpers for Groups, Notices, and Radar lists. */
object PcSocialSortFilter {

    fun filterAndSortGroups(
        groups: List<GroupInfo>,
        query: String,
        sortMode: PcGroupListSortMode,
        unreadCounts: Map<Uuid, Int> = emptyMap(),
        activeGroupId: Uuid? = null,
    ): List<GroupInfo> {
        val needle = query.trim().lowercase()
        val filtered = if (needle.isEmpty()) {
            groups
        } else {
            groups.filter { it.name.lowercase().contains(needle) }
        }
        val comparator: Comparator<GroupInfo> = when (sortMode) {
            PcGroupListSortMode.NAME_ASC -> compareBy<GroupInfo> { it.name.lowercase() }
            PcGroupListSortMode.NAME_DESC -> compareByDescending<GroupInfo> { it.name.lowercase() }
            PcGroupListSortMode.UNREAD_FIRST -> compareByDescending<GroupInfo> { unreadCounts[it.id] ?: 0 }
                .thenByDescending { it.id == activeGroupId }
                .thenBy { it.name.lowercase() }
            PcGroupListSortMode.CONTRIBUTION_DESC -> compareByDescending<GroupInfo> { it.contribution }
                .thenBy { it.name.lowercase() }
        }
        return filtered.sortedWith(comparator)
    }

    fun formatGroupListLabel(
        group: GroupInfo,
        isActive: Boolean,
        isSnoozed: Boolean,
        unreadCount: Int,
    ): String {
        val sb = StringBuilder()
        if (isActive) sb.append("★ ")
        sb.append(group.name.ifBlank { group.id.toString() })
        if (unreadCount > 0) sb.append(" ($unreadCount)")
        if (isSnoozed) sb.append(" [snoozed]")
        return sb.toString()
    }

    fun filterAndSortNoticeEntries(
        entries: List<GroupNoticeSummary>,
        query: String,
        attachmentsOnly: Boolean,
        sortMode: PcGroupNoticeSortMode,
    ): List<GroupNoticeSummary> {
        val needle = query.trim().lowercase()
        val filtered = entries.filter { entry ->
            if (attachmentsOnly && !entry.hasAttachment) return@filter false
            if (needle.isEmpty()) return@filter true
            entry.subject.lowercase().contains(needle) ||
                entry.fromName.lowercase().contains(needle)
        }
        val comparator: Comparator<GroupNoticeSummary> = when (sortMode) {
            PcGroupNoticeSortMode.NEWEST_FIRST -> compareByDescending<GroupNoticeSummary> { it.timestampSec }
            PcGroupNoticeSortMode.OLDEST_FIRST -> compareBy<GroupNoticeSummary> { it.timestampSec }
            PcGroupNoticeSortMode.SUBJECT_ASC -> compareBy<GroupNoticeSummary> { it.subject.lowercase() }
                .thenByDescending { it.timestampSec }
            PcGroupNoticeSortMode.SENDER_ASC -> compareBy<GroupNoticeSummary> { it.fromName.lowercase() }
                .thenByDescending { it.timestampSec }
        }
        return filtered.sortedWith(comparator)
    }

    fun filterAndSortNotices(
        notices: List<GroupNotice>,
        query: String,
        attachmentsOnly: Boolean,
        sortMode: PcGroupNoticeSortMode,
    ): List<GroupNotice> {
        val needle = query.trim().lowercase()
        val filtered = notices.filter { n ->
            if (attachmentsOnly && n.attachment == null) return@filter false
            if (needle.isEmpty()) return@filter true
            n.subject.lowercase().contains(needle) ||
                n.fromName.lowercase().contains(needle) ||
                n.body.lowercase().contains(needle)
        }
        val comparator: Comparator<GroupNotice> = when (sortMode) {
            PcGroupNoticeSortMode.NEWEST_FIRST -> compareByDescending<GroupNotice> { it.timestampSec }
            PcGroupNoticeSortMode.OLDEST_FIRST -> compareBy<GroupNotice> { it.timestampSec }
            PcGroupNoticeSortMode.SUBJECT_ASC -> compareBy<GroupNotice> { it.subject.lowercase() }
                .thenByDescending { it.timestampSec }
            PcGroupNoticeSortMode.SENDER_ASC -> compareBy<GroupNotice> { it.fromName.lowercase() }
                .thenByDescending { it.timestampSec }
        }
        return filtered.sortedWith(comparator)
    }

    fun filterAndSortRadar(
        entries: List<PcRadarEntry>,
        query: String,
        filter: PcRadarAvatarFilter,
        sort: PcRadarAvatarSort,
    ): List<PcRadarEntry> {
        val needle = query.trim().lowercase()
        val filtered = entries.filter { e ->
            val filterOk = when (filter) {
                PcRadarAvatarFilter.ALL -> true
                PcRadarAvatarFilter.FRIENDS_ONLY -> e.isFriend
                PcRadarAvatarFilter.NON_FRIENDS -> !e.isFriend
                PcRadarAvatarFilter.WITHIN_20M -> e.distanceMeters <= 20f
                PcRadarAvatarFilter.WITHIN_96M -> e.distanceMeters <= 96f
            }
            if (!filterOk) return@filter false
            needle.isEmpty() ||
                e.name.lowercase().contains(needle) ||
                (e.contactSetName?.lowercase()?.contains(needle) == true)
        }
        val comparator: Comparator<PcRadarEntry> = when (sort) {
            PcRadarAvatarSort.DISTANCE_ASC -> compareBy<PcRadarEntry> { it.distanceMeters }
                .thenBy { it.name.lowercase() }
            PcRadarAvatarSort.DISTANCE_DESC -> compareByDescending<PcRadarEntry> { it.distanceMeters }
                .thenBy { it.name.lowercase() }
            PcRadarAvatarSort.NAME_ASC -> compareBy<PcRadarEntry> { it.name.lowercase() }
                .thenBy { it.distanceMeters }
            PcRadarAvatarSort.NAME_DESC -> compareByDescending<PcRadarEntry> { it.name.lowercase() }
                .thenBy { it.distanceMeters }
        }
        return filtered.sortedWith(comparator)
    }
}
