package app.linkpoint.pc

import java.util.UUID

/**
 * Resident presence (Online / Away / Busy) + IM auto-response (mirror
 * cycle 343 — Android a60b1d1c "feat(viewer): add new UI layout packs
 * and movement preferences", remote Linkpoint-Android head d7557524;
 * the PRESENCE half of that commit).
 *
 * Android sources, blob-verified against a60b1d1c via the Git Database
 * API this cycle (do not trust the brief alone):
 * - `core/.../tools/PresenceAndAo.kt` blob 983ef37b (455 lines):
 *   PresenceStatus / PresenceConfig / PresenceAutoReplyPolicy — the
 *   AO half (AoSlot … AoCodec, NotecardEncoder) was ALREADY mirrored
 *   by cycle 339 (PcAo.kt) and is NOT redone here.
 * - `ui/PresenceAndLogsUi.kt` blob 71e93412 (765 lines):
 *   PresenceStatusChip / PresenceSettingsDialog /
 *   ChatLogHistorySheet / AltAccountSwitcherDialog. The logs sheet
 *   was ALREADY mirrored by cycle 340 (PcChatLogPanel.kt — search +
 *   channel filter + plain-text export + clear-with-confirm); this
 *   cycle mirrors the three presence pieces only.
 * - `viewer/ViewerHost.kt` (same commit): setPresenceStatus /
 *   updatePresenceSettings (:~1569), presence restore on login,
 *   presence chip + account hub in Root.kt, chip + Logs chip in
 *   ChatScreen.kt.
 * - `core/.../ViewerSession.kt` blob f43ea556: presenceConfig
 *   StateFlow, setPresence (anims + AgentUpdate), updatePresenceConfig,
 *   auto-reply evaluation on MESSAGE_FROM_AGENT, BUSY_AUTO_RESPONSE
 *   receive arm, LURE_USER auto-decline arm, AWAY flag in
 *   sendAgentUpdate.
 * - `data/Prefs.kt` (same commit): presence_away_message /
 *   presence_busy_message (take(500)) / presence_busy_auto_decline_tp
 *   (default true).
 * - `core/.../PresenceAndAoTest.kt` blob 314f0950: the policy test
 *   (:24–58) — the vectors this file's selftest mirrors.
 *
 * This file is the pure half only (no Swing, no AppConfig, no base
 * import — java.util.UUID only) so it compiles standalone with
 * kotlinc, like PcAo.kt / PcChatLogStore.kt. PcPresenceHost.kt owns
 * the session send; PcPresenceDialog.kt owns the Swing UI.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The model, the policy and the anim-diff rule are verbatim — same
 *   statuses, labels, defaults, 10-minute cooldown, 256-sender cap,
 *   same built-in anim UUIDs — so a config written here means the
 *   same thing on Android and vice versa (pinned by the selftest
 *   vectors, mirror of PresenceAndAoTest).
 * - The AWAY/BUSY built-in animations go out over the base's existing
 *   `sendOwnAnimations` verb (PcAoHost's `pcAoToBaseToggles` mapping),
 *   exactly as Android's `sendAnimations` does — no new base surface
 *   was needed for the anims.
 * - BASE FOLLOW-UPS (linkpoint-base f251ca87, read-only this cycle —
 *   U-67 in flight, base-seed flag-gated, NO base touch):
 *   B343-1: no BUSY_AUTO_RESPONSE dialog send — base `ImDialog` has
 *   no BUSY_AUTO_RESPONSE constant and `ViewerSession
 *   .sendInstantMessage` hardcodes dialog 0 (MESSAGE_FROM_AGENT),
 *   so the auto-reply text goes out as a plain IM (the receiver
 *   still reads the text; the local echo carries the "[Auto-Reply ·
 *   Away]" prefix, as on Android). A `sendAutoReply` verb (or a
 *   dialog parameter) is the base follow-up.
 *   B343-2: no DENY_LURE send — base has no deny-lure verb (only
 *   `offerTeleport`), so Busy auto-decline of teleport offers is
 *   persisted but NOT enforced on the bridge yet; offers still
 *   arrive while Busy and the dialog says so honestly. The base
 *   follow-up is a deny-lure verb (dialog DENY_LURE + the
 *   LURE_USER receive arm's decline branch).
 *   B343-3: no AgentControl.AWAY flag in the bridge's AgentUpdate —
 *   the constant exists in base Wire.kt (0x8000000L) but base
 *   `sendAgentUpdate` never ORs it in, and the bridge cannot send
 *   AgentUpdate itself. The Away/Busy state still reaches the grid
 *   through the built-in anims; the AWAY flag is the base follow-up.
 *   B343-4: base drops incoming BUSY_AUTO_RESPONSE (dialog 27) in
 *   `onInstantMessage`'s `else -> Unit` — others' auto-responses
 *   never surface as chat lines here, so the bridge can never
 *   reply-loop on them; the policy's non-standard-dialog guard is
 *   still kept (it also guards the group/session arms).
 * - Group-vs-1:1 triage: base ChatEntry carries no dialog /
 *   fromGroup field, and dialog-0 group traffic ALSO arrives as
 *   ChatKind.IM (base ViewerSession.kt:1622–1632). The host treats
 *   an entry as group traffic when its sessionId is a known group id
 *   (session.groups) — the same group-id set PcChatLogHost uses.
 *   A 1:1 IM whose sessionId happens to equal a group id cannot
 *   occur (IM session ids are derived from the two agent ids).
 * - Android's presence messages are GLOBAL prefs, not per-account
 *   (Prefs.awayMessage / busyMessage / busyAutoDeclineTp) — the
 *   bridge persists them as global AppConfig fields, same shape.
 *   The status itself always starts ONLINE on login (Android
 *   ViewerHost restores only the messages, never the status).
 */

/** Resident online presence state (Android PresenceStatus, verbatim). */
enum class PcPresenceStatus(val label: String, val shortLabel: String) {
    ONLINE("Online", "Online"),
    AWAY("Away", "Away"),
    BUSY("Busy (Do Not Disturb)", "Busy"),
    ;

    companion object {
        /** Standard Second Life built-in Away animation UUID (`ANIM_AGENT_AWAY`). */
        val AWAY_ANIM_ID: UUID = UUID.fromString("fd037134-85d4-f241-72c6-4f42164fedee")

        /** Standard Second Life built-in Busy animation UUID (`ANIM_AGENT_BUSY`). */
        val BUSY_ANIM_ID: UUID = UUID.fromString("efcf670c-2d18-8128-973a-034ebc806b67")

        fun fromKey(raw: String?): PcPresenceStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: ONLINE
    }
}

/** Editable presence configuration, persisted globally (Android PresenceConfig, verbatim). */
data class PcPresenceConfig(
    val status: PcPresenceStatus = PcPresenceStatus.ONLINE,
    val awayMessage: String = DEFAULT_AWAY_MESSAGE,
    val busyMessage: String = DEFAULT_BUSY_MESSAGE,
    val busyAutoDeclineTp: Boolean = true,
) {
    fun activeAutoReplyText(): String? = when (status) {
        PcPresenceStatus.ONLINE -> null
        PcPresenceStatus.AWAY -> awayMessage.trim().ifBlank { DEFAULT_AWAY_MESSAGE }
        PcPresenceStatus.BUSY -> busyMessage.trim().ifBlank { DEFAULT_BUSY_MESSAGE }
    }

    companion object {
        const val DEFAULT_AWAY_MESSAGE = "I am currently away from my device and will reply when I return."
        const val DEFAULT_BUSY_MESSAGE = "I am in Busy mode right now and cannot respond to messages."
        const val MAX_MESSAGE_CHARS = 500
    }
}

/**
 * Pure, JVM-testable loop-safe IM auto-responder rate limiter
 * (Android PresenceAutoReplyPolicy, verbatim). Sends at most one
 * auto-response per unique sender within [cooldownMs] (default 10
 * minutes), and suppresses replies to self, group messages,
 * system/object IMs, or other auto-responses.
 */
class PcPresenceAutoReplyPolicy(
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private val lastRepliedBySender = LinkedHashMap<UUID, Long>()

    fun clearHistory() {
        lastRepliedBySender.clear()
    }

    /**
     * Returns the auto-response text to send for an incoming IM, or
     * `null` if no auto-reply should be sent.
     */
    fun evaluateReply(
        config: PcPresenceConfig,
        senderId: UUID,
        selfId: UUID?,
        fromGroup: Boolean,
        isStandardAgentIm: Boolean,
        nowMs: Long,
    ): String? {
        val reply = config.activeAutoReplyText() ?: return null
        if (!isStandardAgentIm || fromGroup) return null
        if (senderId == UUID(0, 0) || senderId == selfId) return null
        val prev = lastRepliedBySender[senderId]
        if (prev != null && (nowMs - prev) in 0L until cooldownMs) {
            return null
        }
        lastRepliedBySender[senderId] = nowMs
        if (lastRepliedBySender.size > MAX_TRACKED_SENDERS) {
            val iter = lastRepliedBySender.entries.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
        return reply
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 10L * 60L * 1_000L
        private const val MAX_TRACKED_SENDERS = 256
    }
}

/**
 * The `AgentAnimation` diff for a presence change (Android
 * ViewerSession.setPresence / updatePresenceConfig, verbatim):
 * stop the previous status's built-in anim (if any), start the new
 * status's (if any). ONLINE stops both, starts nothing. A no-op
 * change yields an empty list.
 */
fun pcPresenceAnimDiff(
    prev: PcPresenceStatus,
    next: PcPresenceStatus,
): List<Pair<UUID, Boolean>> {
    if (prev == next) return emptyList()
    val diffs = ArrayList<Pair<UUID, Boolean>>(2)
    if (prev == PcPresenceStatus.AWAY) diffs += (PcPresenceStatus.AWAY_ANIM_ID to false)
    if (prev == PcPresenceStatus.BUSY) diffs += (PcPresenceStatus.BUSY_ANIM_ID to false)
    if (next == PcPresenceStatus.AWAY) diffs += (PcPresenceStatus.AWAY_ANIM_ID to true)
    if (next == PcPresenceStatus.BUSY) diffs += (PcPresenceStatus.BUSY_ANIM_ID to true)
    return diffs
}
