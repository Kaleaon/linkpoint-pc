package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupSessionParticipant

/** Filter modes for the live group chat participant roster sidebar. */
enum class PcGroupRosterFilter(val label: String) {
    ALL("All"),
    MODERATORS("Moderators"),
    MUTED("Muted"),
}

/** Right-click context menu action kinds for live group chat moderation. */
enum class PcGroupModerationMenuKind {
    HEADER,
    TOGGLE_TEXT_MUTE,
    TOGGLE_VOICE_MUTE,
    MUTE_BOTH,
    UNMUTE_BOTH,
}

/** One entry in the group chat participant moderation popup menu. */
data class PcGroupModerationMenuItem(
    val kind: PcGroupModerationMenuKind,
    val label: String,
    val nextTextMuted: Boolean = false,
    val nextVoiceMuted: Boolean = false,
)

/**
 * Pure filtering, sorting, and moderation menu rules for the live group chat roster sidebar.
 *
 * Guardrails:
 * - Follows `VoiceModerationMenu.kt` (D-VMM-3): hides all moderator menu items completely
 *   when [isLocalModerator] is `false` instead of showing disabled items or probing caps.
 * - Blocks self-muting: when `participant.agentId == selfId`, returns an empty menu list.
 * - Reports clear inline status messages when `ChatSessionRequest` is unavailable (OpenSim).
 */
object PcGroupRosterLogic {

    /** Filter and deterministically sort participants (moderators first, then alphabetically). */
    fun filterParticipants(
        participants: Collection<GroupSessionParticipant>,
        filter: PcGroupRosterFilter,
        query: String = "",
    ): List<GroupSessionParticipant> {
        val needle = query.trim().lowercase()
        return participants
            .asSequence()
            .filter { p ->
                when (filter) {
                    PcGroupRosterFilter.ALL -> true
                    PcGroupRosterFilter.MODERATORS -> p.isModerator
                    PcGroupRosterFilter.MUTED -> p.isTextMuted || p.isVoiceMuted
                }
            }
            .filter { p ->
                needle.isEmpty() ||
                    p.name.lowercase().contains(needle) ||
                    p.agentId.toString().lowercase().contains(needle)
            }
            .sortedWith(
                compareByDescending<GroupSessionParticipant> { it.isModerator }
                    .thenBy { it.name.lowercase() }
                    .thenBy { it.agentId.toString() },
            )
            .toList()
    }

    /**
     * Build the right-click moderation menu items for [participant].
     * Returns an empty list when the local user lacks moderator authority OR when
     * [participant] is the local user (self-muting is blocked).
     */
    fun buildModerationMenuItems(
        participant: GroupSessionParticipant,
        selfId: Uuid?,
        isLocalModerator: Boolean,
    ): List<PcGroupModerationMenuItem> {
        if (!isLocalModerator) return emptyList()
        if (selfId != null && participant.agentId == selfId) return emptyList()

        val items = ArrayList<PcGroupModerationMenuItem>(5)
        items += PcGroupModerationMenuItem(
            kind = PcGroupModerationMenuKind.HEADER,
            label = participant.name.ifBlank { participant.agentId.toString() },
        )
        items += PcGroupModerationMenuItem(
            kind = PcGroupModerationMenuKind.TOGGLE_TEXT_MUTE,
            label = if (participant.isTextMuted) "Unmute text chat" else "Mute text chat",
            nextTextMuted = !participant.isTextMuted,
            nextVoiceMuted = participant.isVoiceMuted,
        )
        items += PcGroupModerationMenuItem(
            kind = PcGroupModerationMenuKind.TOGGLE_VOICE_MUTE,
            label = if (participant.isVoiceMuted) "Unmute voice" else "Mute voice",
            nextTextMuted = participant.isTextMuted,
            nextVoiceMuted = !participant.isVoiceMuted,
        )
        if (!participant.isTextMuted || !participant.isVoiceMuted) {
            items += PcGroupModerationMenuItem(
                kind = PcGroupModerationMenuKind.MUTE_BOTH,
                label = "Mute text & voice",
                nextTextMuted = true,
                nextVoiceMuted = true,
            )
        }
        if (participant.isTextMuted || participant.isVoiceMuted) {
            items += PcGroupModerationMenuItem(
                kind = PcGroupModerationMenuKind.UNMUTE_BOTH,
                label = "Unmute text & voice",
                nextTextMuted = false,
                nextVoiceMuted = false,
            )
        }
        return items
    }

    /** Format a compact participant badge string for display in the roster sidebar. */
    fun formatParticipantRow(
        participant: GroupSessionParticipant,
        selfId: Uuid?,
    ): String {
        val tags = ArrayList<String>(4)
        if (selfId != null && participant.agentId == selfId) tags += "You"
        if (participant.isModerator) tags += "Mod"
        if (participant.isTextMuted && participant.isVoiceMuted) {
            tags += "Text+Voice Muted"
        } else {
            if (participant.isTextMuted) tags += "Text Muted"
            if (participant.isVoiceMuted) tags += "Voice Muted"
        }
        val base = participant.name.ifBlank { participant.agentId.toString() }
        return if (tags.isEmpty()) base else "$base  [${tags.joinToString(", ")}]"
    }

    /** Honest inline status line after attempting a group chat mute update. */
    fun muteStatusLine(
        participantName: String,
        muteText: Boolean,
        muteVoice: Boolean,
        ok: Boolean,
        capAvailable: Boolean,
        errorMessage: String? = null,
    ): String {
        if (!capAvailable) {
            return "ChatSessionRequest capability is unavailable on this region/grid (OpenSim). Group chat moderation is disabled."
        }
        if (!ok) {
            return errorMessage?.takeIf { it.isNotBlank() }
                ?: "Failed to update moderation state for $participantName."
        }
        val summary = when {
            muteText && muteVoice -> "muted text & voice for $participantName"
            muteText -> "muted text for $participantName"
            muteVoice -> "muted voice for $participantName"
            else -> "unmuted $participantName"
        }
        return "Updated moderation: $summary."
    }
}
