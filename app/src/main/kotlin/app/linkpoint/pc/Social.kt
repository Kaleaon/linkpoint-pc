package app.linkpoint.pc

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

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
fun imPartnerId(entry: ChatEntry): UUID? = if (entry.kind == ChatKind.IM) entry.fromId else null

/** IM entries grouped by conversation partner, each conversation in arrival order. */
fun groupImConversations(entries: List<ChatEntry>): Map<UUID, List<ChatEntry>> =
    entries.filter { it.kind == ChatKind.IM }
        .groupBy { imPartnerId(it) }
        .filterKeys { it != null }
        .mapKeys { it.key!! }
        .mapValues { (_, list) -> list.sortedWith(compareBy({ it.timestampMs }, { it.id })) }

/** Best known display name for a conversation partner: friend name, then nearby name, then an incoming IM's sender name. */
fun conversationDisplayName(
    partnerId: UUID,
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
    val partnerId: UUID,
    val title: String,
    val lastText: String,
    val lastTimestampMs: Long,
    val messageCount: Int,
)

/** One summary per IM conversation, most recent first — the conversation list's model. */
fun conversationSummaries(
    entries: List<ChatEntry>,
    friends: List<Friend>,
    nearby: List<NearbyAvatar>,
): List<ConversationSummary> =
    groupImConversations(entries).map { (partner, list) ->
        val last = list.last()
        ConversationSummary(
            partnerId = partner,
            title = conversationDisplayName(partner, list, friends, nearby),
            lastText = last.text,
            lastTimestampMs = last.timestampMs,
            messageCount = list.size,
        )
    }.sortedByDescending { it.lastTimestampMs }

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

fun friendLine(friend: Friend): String {
    val name = friend.name?.takeIf { it.isNotBlank() } ?: friend.id.toString()
    return "${presenceMarker(friend.online)} $name — ${presenceLabel(friend.online)}"
}

fun nearbyLine(avatar: NearbyAvatar): String {
    val name = avatar.name?.takeIf { it.isNotBlank() } ?: avatar.id.toString()
    val dist = avatar.distance?.let { "${it.toInt()} m away" } ?: "distance unknown"
    return "$name — $dist — (${avatar.x}, ${avatar.y}, ${avatar.z})"
}

fun offerTitle(offer: PendingOffer): String = when (offer) {
    is PendingOffer.Friend -> "Friend request from ${offer.fromName}"
    is PendingOffer.Lure -> "Teleport offer from ${offer.fromName}"
}

fun offerKindLabel(offer: PendingOffer): String = when (offer) {
    is PendingOffer.Friend -> "Friend request"
    is PendingOffer.Lure -> "Teleport offer"
}

/** Parse a typed avatar UUID; null when the text is not one. */
fun parseUuid(text: String): UUID? = runCatching { UUID.fromString(text.trim()) }.getOrNull()
