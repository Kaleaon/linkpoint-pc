package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.FriendRights
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.money.TransactionHistoryEntry
import app.linkpoint.core.mute.MuteEntry
import app.linkpoint.core.mute.MuteType
import app.linkpoint.core.names.PeopleHit
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.linkpoint.base.Uuid
import kotlin.math.roundToInt

/**
 * Pure, non-network helpers behind the Milestone-2 chat/social UI: IM
 * conversation grouping, display names, presence and offer labels, and line
 * formatting. Everything here is derived from the core's own models
 * (ChatEntry / Friend / NearbyAvatar / PendingOffer); nothing invents grid
 * behaviour. The selftest exercises these functions directly.
 */

private val TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

/** Wall-clock time of a chat entry, in the machine's local zone. */
fun formatChatTime(timestampMs: Long): String = TIME_FORMAT.format(Instant.ofEpochMilli(timestampMs))

/**
 * The conversation partner of an IM entry. The core's semantics make this
 * uniform: an incoming IM carries its sender in [ChatEntry.fromId], and an
 * outgoing IM entry carries its recipient there (see ViewerSession's
 * sendInstantMessage). Non-IM entries have no IM partner.
 */
fun imPartnerId(entry: ChatEntry): Uuid? = if (entry.kind == ChatKind.IM) entry.fromId else null

/** IM entries grouped by conversation partner, each conversation in arrival order. */
fun groupImConversations(entries: List<ChatEntry>): Map<Uuid, List<ChatEntry>> =
    entries.filter { it.kind == ChatKind.IM }
        .groupBy { imPartnerId(it) }
        .filterKeys { it != null }
        .mapKeys { it.key!! }
        .mapValues { (_, list) -> list.sortedWith(compareBy({ it.timestampMs }, { it.id })) }

/**
 * Index friend display names by UUID, preserving first-match semantics
 * (`friends.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }`).
 */
fun indexFriendNames(friends: List<Friend>): Map<Uuid, String?> {
    val map = HashMap<Uuid, String?>(friends.size)
    for (friend in friends) {
        if (!map.containsKey(friend.id)) {
            map[friend.id] = friend.name?.takeIf { it.isNotBlank() }
        }
    }
    return map
}

/**
 * Index nearby avatar display names by UUID, preserving first-match semantics
 * (`nearby.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }`).
 */
fun indexNearbyNames(nearby: List<NearbyAvatar>): Map<Uuid, String?> {
    val map = HashMap<Uuid, String?>(nearby.size)
    for (avatar in nearby) {
        if (!map.containsKey(avatar.id)) {
            map[avatar.id] = avatar.name?.takeIf { it.isNotBlank() }
        }
    }
    return map
}

/** Best known display name for a conversation partner using pre-indexed friend/nearby maps. */
fun conversationDisplayName(
    partnerId: Uuid,
    entries: List<ChatEntry>,
    friendNames: Map<Uuid, String?>,
    nearbyNames: Map<Uuid, String?>,
): String {
    friendNames[partnerId]?.let { return it }
    nearbyNames[partnerId]?.let { return it }
    // Outgoing entries carry OUR name in fromName, so only incoming ones can name the partner.
    entries.lastOrNull { !it.outgoing && it.fromName.isNotBlank() }?.let { return it.fromName }
    return partnerId.toString()
}

/** Best known display name for a conversation partner: friend name, then nearby name, then an incoming IM's sender name. */
fun conversationDisplayName(
    partnerId: Uuid,
    entries: List<ChatEntry>,
    friends: List<Friend>,
    nearby: List<NearbyAvatar>,
): String {
    friends.firstOrNull { it.id == partnerId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
    nearby.firstOrNull { it.id == partnerId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
    // Outgoing entries carry OUR name in fromName, so only incoming ones can name the partner.
    entries.lastOrNull { !it.outgoing && it.fromName.isNotBlank() }?.let { return it.fromName }
    return partnerId.toString()
}

data class ConversationSummary(
    val partnerId: Uuid,
    val title: String,
    val lastText: String,
    val lastTimestampMs: Long,
    val messageCount: Int,
    /** The conversation's IM session id — the core's unread/typing key (U-18); null before any entry carries one. */
    val sessionKey: Uuid? = null,
)

/** Build conversation summaries from already-grouped 1:1 IM entries and pre-indexed name maps. */
fun conversationSummariesFromGrouped(
    grouped: Map<Uuid, List<ChatEntry>>,
    friendNames: Map<Uuid, String?>,
    nearbyNames: Map<Uuid, String?>,
): List<ConversationSummary> =
    grouped.map { (partner, list) ->
        val last = list.last()
        ConversationSummary(
            partnerId = partner,
            title = conversationDisplayName(partner, list, friendNames, nearbyNames),
            lastText = last.text,
            lastTimestampMs = last.timestampMs,
            messageCount = list.size,
            sessionKey = list.firstOrNull { it.sessionId != null }?.sessionId,
        )
    }.sortedByDescending { it.lastTimestampMs }

/** One summary per IM conversation, most recent first — the conversation list's model. */
fun conversationSummaries(
    entries: List<ChatEntry>,
    friends: List<Friend>,
    nearby: List<NearbyAvatar>,
): List<ConversationSummary> =
    conversationSummariesFromGrouped(
        grouped = groupImConversations(entries),
        friendNames = indexFriendNames(friends),
        nearbyNames = indexNearbyNames(nearby),
    )

/**
 * True when [entry] is group-session traffic: an IM entry whose session
 * id is one of our group ids. Group chat (U-14) shares the chat model
 * with one-to-one IM, keyed by the group id as its session id — the
 * one-to-one views must not mistake it for a conversation with whoever
 * happened to speak.
 */
fun isGroupSessionEntry(entry: ChatEntry, groupIds: Set<Uuid>): Boolean =
    entry.kind == ChatKind.IM && entry.sessionId != null && entry.sessionId in groupIds

/** A group's chat entries in arrival order — the Groups tab transcript model. */
fun groupChatEntries(entries: List<ChatEntry>, groupId: Uuid): List<ChatEntry> =
    entries.filter { it.kind == ChatKind.IM && it.sessionId == groupId }
        .sortedWith(compareBy({ it.timestampMs }, { it.id }))

/**
 * The transcript as rendered: [groupChatEntries] with the self-echo
 * dedup applied (mirror cycle 82, base follow-up B11). The base's
 * `sendGroupChat` appends our outgoing line, and the simulator echoes it
 * back as an incoming line from our own id; the trunk drops the echo when
 * it matches an outgoing line within 10 s (`appendGroupChatEntry`). The
 * base does not dedup yet, so the bridge drops it at render time — an
 * incoming line from [selfId] whose text matches an outgoing line sent
 * within the 10 s window. With no self id (before login) nothing is
 * dropped; a genuinely repeated line from someone else is never dropped.
 */
fun dedupedGroupChatEntries(entries: List<ChatEntry>, groupId: Uuid, selfId: Uuid?): List<ChatEntry> {
    val listed = groupChatEntries(entries, groupId)
    if (selfId == null) return listed
    // Because `listed` is sorted ascending by (timestampMs, id), every
    // earlier outgoing line has ts <= entry.timestampMs, so checking the
    // latest outgoing timestamp for `entry.text` is exact.
    val latestOutgoingByText = HashMap<String, Long>()
    val kept = ArrayList<ChatEntry>(listed.size)
    for (entry in listed) {
        if (entry.outgoing) {
            latestOutgoingByText[entry.text] = entry.timestampMs
            kept += entry
        } else if (entry.fromId == selfId) {
            val lastOutgoingTs = latestOutgoingByText[entry.text]
            val echo = lastOutgoingTs != null && (entry.timestampMs - lastOutgoingTs) in 0..10_000L
            if (!echo) kept += entry
        } else {
            kept += entry
        }
    }
    return kept
}

/** Incremental render action for a chat transcript pane. */
sealed class TranscriptUpdate {
    /** Rendered state did not change — leave document and caret/scroll position untouched. */
    data object NoOp : TranscriptUpdate()
    /** Same conversation with new trailing entries appended — insert only [entries]. */
    data class Append(val entries: List<ChatEntry>) : TranscriptUpdate()
    /** Conversation, empty state, consent gate, or prefix/order changed — rewrite full document. */
    data class Rewrite(val emptyMessage: String?, val entries: List<ChatEntry>) : TranscriptUpdate()
}

/**
 * Tracks the last rendered key, empty-state message, and entry list for a
 * transcript pane so unchanged updates are no-ops and trailing additions
 * append without clearing the document.
 */
class IncrementalTranscriptState<K> {
    private var hasRendered = false
    private var lastKey: K? = null
    private var lastEmptyMessage: String? = null
    private var lastEntries: List<ChatEntry> = emptyList()

    fun plan(key: K, emptyMessage: String?, entries: List<ChatEntry>): TranscriptUpdate {
        if (hasRendered && key == lastKey && emptyMessage == lastEmptyMessage && entries == lastEntries) {
            return TranscriptUpdate.NoOp
        }
        val canAppend = hasRendered &&
            key == lastKey &&
            emptyMessage == null &&
            lastEmptyMessage == null &&
            entries.size > lastEntries.size &&
            isPrefix(lastEntries, entries)
        val update = if (canAppend) {
            TranscriptUpdate.Append(entries.subList(lastEntries.size, entries.size).toList())
        } else {
            TranscriptUpdate.Rewrite(emptyMessage, entries)
        }
        hasRendered = true
        lastKey = key
        lastEmptyMessage = emptyMessage
        lastEntries = entries.toList()
        return update
    }

    fun reset() {
        hasRendered = false
        lastKey = null
        lastEmptyMessage = null
        lastEntries = emptyList()
    }

    private fun isPrefix(previous: List<ChatEntry>, current: List<ChatEntry>): Boolean {
        if (previous.size > current.size) return false
        for (i in previous.indices) {
            if (previous[i] != current[i]) return false
        }
        return true
    }
}

/** One Transactions-tab line: signed amount, counterparty, description, refusal marked. */
fun transactionLine(entry: TransactionHistoryEntry): String {
    val sign = if (entry.signedAmount < 0) "-" else "+"
    val amount = "L\$${kotlin.math.abs(entry.signedAmount)}"
    val direction = if (entry.incoming) "from" else "to"
    val counterpart = entry.counterpartId.toString().take(8) + "..."
    val desc = entry.description.takeIf { it.isNotBlank() } ?: (entry.type?.name ?: "Transaction")
    val status = if (entry.success) "" else " (refused)"
    return "[${formatChatTime(entry.atEpochMs)}] $sign$amount $direction $counterpart — $desc$status"
}

/** One Mute-tab line: the entry's kind and who or what it names. */
fun muteLine(entry: MuteEntry): String {
    val kind = when (entry.type) {
        MuteType.BY_NAME -> "Name"
        MuteType.RESIDENT -> "Resident"
        MuteType.OBJECT -> "Object"
        MuteType.GROUP -> "Group"
        MuteType.EXTERNAL -> "External"
    }
    val name = entry.name.ifBlank { entry.id.toString() }
    return "$kind: $name"
}

/** One local-chat line: timestamped; system lines are marked so the UI can style them apart. */
fun formatLocalChatLine(entry: ChatEntry): String = when (entry.kind) {
    ChatKind.SYSTEM -> "[${formatChatTime(entry.timestampMs)}] * ${entry.text}"
    ChatKind.OBJECT_IM -> "[${formatChatTime(entry.timestampMs)}] ${entry.fromName} (object): ${entry.text}"
    else -> "[${formatChatTime(entry.timestampMs)}] ${entry.fromName}: ${entry.text}"
}

/** One IM transcript line: outgoing lines are attributed to us, incoming to the sender. */
fun formatImLine(entry: ChatEntry, selfName: String?): String {
    val who = if (entry.outgoing) (selfName?.takeIf { it.isNotBlank() } ?: "You") else entry.fromName
    return "[${formatChatTime(entry.timestampMs)}] $who: ${entry.text}"
}

/**
 * One history transcript line (U-54): the service row's text with the
 * `[history]` marker, so a line that arrived from the chat service —
 * not live this login — is visible as such in plain text as well as
 * in the dimmed history style the window renders it with. Pure;
 * covered by --selftest.
 */
fun formatHistoryLine(entry: ChatEntry, selfName: String?): String =
    "[history] " + formatImLine(entry, selfName)

/**
 * The render list for an open 1:1 conversation (U-54): the core's
 * stitched view ([ViewerSession.chatHistoryEntries] — service rows
 * the live flow does not already cover, interleaved with this login's
 * live messages) when it knows anything, else the live list. The
 * fallback is a defensive join: a stitched view that knows nothing
 * must never hide a live message (a session-id join miss would empty
 * the transcript otherwise). Pure; covered by --selftest.
 */
fun stitchedEntriesForRender(stitched: List<ChatEntry>, live: List<ChatEntry>): List<ChatEntry> =
    if (stitched.isNotEmpty()) stitched else live

/**
 * The honest empty-state line for an open 1:1 conversation with no
 * lines to show (U-54) — the first true gate in consent → muted →
 * caps order, so the transcript never claims "no messages yet" when
 * the reason is a gate. Only consulted when the render list is empty
 * (live messages always render, gates or not). Pure; covered by
 * --selftest.
 */
fun historyEmptyState(capsAvailable: Boolean, muted: Boolean, consent: Boolean): String = when {
    !consent -> "Chat history is off — transcript consent is disabled for this account."
    muted -> "History is not synced for a muted resident."
    !capsAvailable -> "This region does not offer chat history — nothing was fetched."
    else -> "No messages yet — say hello."
}

fun presenceLabel(online: Boolean?): String = when (online) {
    true -> "Online"
    false -> "Offline"
    null -> "Presence unknown"
}

fun presenceMarker(online: Boolean?): String = when (online) {
    true -> "●"
    false -> "○"
    null -> "?"
}

/**
 * Compact badge of the [FriendRights] we have granted to a friend.
 * Empty when [rightsGiven] has no recognized bits set.
 */
fun friendRightsBadge(rightsGiven: Int): String {
    val tags = ArrayList<String>(3)
    if (rightsGiven and FriendRights.SEE_ONLINE != 0) tags += "Online"
    if (rightsGiven and FriendRights.SEE_ON_MAP != 0) tags += "Map"
    if (rightsGiven and FriendRights.MODIFY_OBJECTS != 0) tags += "Modify"
    return if (tags.isEmpty()) "" else "[${tags.joinToString(", ")}]"
}

/**
 * Compute an updated [FriendRights] bitmask after toggling [bit] to [enabled].
 * Enforces Second Life / OpenSim map-visibility coupling: granting
 * [FriendRights.SEE_ON_MAP] also grants [FriendRights.SEE_ONLINE], and
 * revoking [FriendRights.SEE_ONLINE] also revokes [FriendRights.SEE_ON_MAP].
 */
fun toggleFriendRight(currentRights: Int, bit: Int, enabled: Boolean): Int {
    val clean = currentRights and FriendRights.ALL
    val updated = if (enabled) {
        when (bit) {
            FriendRights.SEE_ON_MAP -> clean or FriendRights.SEE_ON_MAP or FriendRights.SEE_ONLINE
            else -> clean or (bit and FriendRights.ALL)
        }
    } else {
        when (bit) {
            FriendRights.SEE_ONLINE -> clean and (FriendRights.SEE_ONLINE or FriendRights.SEE_ON_MAP).inv()
            else -> clean and bit.inv()
        }
    }
    return updated and FriendRights.ALL
}

fun friendLine(friend: Friend): String {
    val name = friend.name?.takeIf { it.isNotBlank() } ?: friend.id.toString()
    val badge = friendRightsBadge(friend.rightsGiven)
    val base = "${presenceMarker(friend.online)} $name — ${presenceLabel(friend.online)}"
    return if (badge.isEmpty()) base else "$base $badge"
}

fun nearbyLine(avatar: NearbyAvatar, selfZ: Float? = null): String {
    val name = avatar.name?.takeIf { it.isNotBlank() } ?: avatar.id.toString()
    val dist = avatar.distance?.let { "${it.toInt()} m away" } ?: "distance unknown"
    val base = "$name — $dist — (${avatar.x}, ${avatar.y}, ${avatar.z})"
    if (selfZ == null || !selfZ.isFinite()) return base
    val dz = (avatar.z - selfZ).roundToInt()
    val delta = when {
        dz > 0 -> "+$dz m above"
        dz < 0 -> "$dz m below"
        else -> "same level"
    }
    return "$base ($delta)"
}

fun offerTitle(offer: PendingOffer): String = when (offer) {
    is PendingOffer.Friend -> "Friend request from ${offer.fromName}"
    is PendingOffer.Lure -> "Teleport offer from ${offer.fromName}"
    is PendingOffer.Inventory -> "Inventory offer from ${offer.fromName}"
    is PendingOffer.GroupInvite -> "Group invitation from ${offer.fromName}"
    is PendingOffer.ScriptDialog -> "Dialog from ${offer.fromName}"
    is PendingOffer.ScriptPermissions -> "Permission request from ${offer.fromName}"
    is PendingOffer.LoadUrl -> "Web page offer from ${offer.fromName}"
}

fun offerKindLabel(offer: PendingOffer): String = when (offer) {
    is PendingOffer.Friend -> "Friend request"
    is PendingOffer.Lure -> "Teleport offer"
    is PendingOffer.Inventory -> "Inventory offer"
    is PendingOffer.GroupInvite -> "Group invitation"
    is PendingOffer.ScriptDialog -> "Script dialog"
    is PendingOffer.ScriptPermissions -> "Permission request"
    is PendingOffer.LoadUrl -> "Web page offer"
}

/** Parse a typed avatar Uuid; null when the text is not one. */
fun parseUuid(text: String): Uuid? = runCatching { Uuid.fromString(text.trim()) }.getOrNull()

/** Parsed target from a resident name-or-UUID input (friend request or group invite). */
sealed class FriendRequestTarget {
    data object Empty : FriendRequestTarget()
    data class ByUuid(val id: Uuid) : FriendRequestTarget()
    data class ByName(val query: String) : FriendRequestTarget()
}

/**
 * Classify user input as empty, a valid avatar UUID, or a resident name
 * lookup query. Pure; covered by --selftest.
 */
fun parseFriendRequestTarget(raw: String): FriendRequestTarget {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return FriendRequestTarget.Empty
    val uuid = parseUuid(trimmed)
    return if (uuid != null) FriendRequestTarget.ByUuid(uuid) else FriendRequestTarget.ByName(trimmed)
}

/** Format one directory people-search match for inline lookup lists. */
fun formatPeopleLookupRow(hit: PeopleHit): String {
    val name = hit.fullName.ifEmpty { hit.id.toString() }
    return "$name (${hit.id})"
}

/** Result of attempting a native teleport request through [ViewerSession]. */
sealed class TeleportRequestOutcome {
    data object NativeSent : TeleportRequestOutcome()
    data object UnsupportedByCore : TeleportRequestOutcome()
    data class Failed(val reason: String) : TeleportRequestOutcome()
}

/**
 * Invoke [ViewerSession]'s native `requestTeleport(Uuid, String)` verb when
 * the linked `linkpoint-base` version provides it; otherwise report
 * [TeleportRequestOutcome.UnsupportedByCore] so the UI falls back honestly to IM.
 */
fun tryNativeTeleportRequest(
    session: ViewerSession,
    targetId: Uuid,
    message: String = "Could you teleport me to you?",
): TeleportRequestOutcome {
    val method = runCatching {
        session.javaClass.getMethod("requestTeleport", Uuid::class.java, String::class.java)
    }.getOrNull() ?: return TeleportRequestOutcome.UnsupportedByCore
    return try {
        method.invoke(session, targetId, message)
        TeleportRequestOutcome.NativeSent
    } catch (e: java.lang.reflect.InvocationTargetException) {
        val cause = e.targetException ?: e
        TeleportRequestOutcome.Failed(cause.message ?: cause.javaClass.simpleName)
    } catch (e: Exception) {
        TeleportRequestOutcome.Failed(e.message ?: e.javaClass.simpleName)
    }
}

