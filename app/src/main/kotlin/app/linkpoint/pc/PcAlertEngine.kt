package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure, Swing-free in-app alert engine for Linkpoint PC.
 *
 * Consumes snapshots from `session.chat`, `session.friends`, and
 * `session.offers`, tracks entry-id watermarks so login scrollback and
 * history rows never alert, diffs friend online/offline transitions,
 * tracks per-group unread counts gated by [GroupSnooze.isSnoozed],
 * applies [PcPresenceStatus.BUSY] suppression and per-category 1.5 s
 * chime/flash rate limits, and synthesizes short distinct PCM chimes
 * playable through [PcAlertPcmSink] (backed by [OpenAlSoundBackend]).
 *
 * Kept completely free of Swing so `--selftest` can verify every rule
 * headlessly without audio hardware or a live grid.
 */
enum class PcAlertCategory(val label: String) {
    IM("IM"),
    GROUP("Group"),
    OFFER("Offer"),
    FRIEND_ONLINE("Friend Online"),
    FRIEND_OFFLINE("Friend Offline"),
    EVENT_REMINDER("Event Reminder"),
}

/** Per-category and per-channel alert preferences (persisted in [AppConfig]). */
data class PcAlertPrefs(
    val imEnabled: Boolean = true,
    val groupEnabled: Boolean = true,
    val offerEnabled: Boolean = true,
    val friendOnlineEnabled: Boolean = true,
    val toastsEnabled: Boolean = true,
    val soundsEnabled: Boolean = true,
    val taskbarFlashEnabled: Boolean = true,
) {
    fun isCategoryEnabled(category: PcAlertCategory): Boolean = when (category) {
        PcAlertCategory.IM -> imEnabled
        PcAlertCategory.GROUP -> groupEnabled
        PcAlertCategory.OFFER -> offerEnabled
        PcAlertCategory.FRIEND_ONLINE, PcAlertCategory.FRIEND_OFFLINE -> friendOnlineEnabled
        PcAlertCategory.EVENT_REMINDER -> true
    }

    companion object {
        fun fromConfig(cfg: AppConfig): PcAlertPrefs = PcAlertPrefs(
            imEnabled = cfg.alertImEnabled,
            groupEnabled = cfg.alertGroupEnabled,
            offerEnabled = cfg.alertOfferEnabled,
            friendOnlineEnabled = cfg.alertFriendOnlineEnabled,
            toastsEnabled = cfg.alertToastsEnabled,
            soundsEnabled = cfg.alertSoundsEnabled,
            taskbarFlashEnabled = cfg.alertTaskbarFlashEnabled,
        )
    }
}

/** Destination focused when the resident clicks an alert toast. */
sealed class PcAlertTarget {
    data class Im(val partnerId: Uuid) : PcAlertTarget()
    data class Group(val groupId: Uuid) : PcAlertTarget()
    data class Offer(val offerId: Uuid) : PcAlertTarget()
    data class Friend(val friendId: Uuid) : PcAlertTarget()
    data class CalendarReminder(
        val reminderId: String,
        val title: String,
        val slurl: String,
        val gridKey: String,
    ) : PcAlertTarget()
}

/** One alert event produced from a live session snapshot. */
data class PcAlertEvent(
    val category: PcAlertCategory,
    val title: String,
    val body: String,
    val target: PcAlertTarget,
    val timestampMs: Long,
    val coalesceKey: String = PcQuickReplyToastStateMachine.defaultCoalesceKey(target),
    val rawPeerName: String? = null,
)

/** Concrete delivery actions after applying toggles, BUSY suppression, and rate limits. */
data class PcAlertDispatch(
    val event: PcAlertEvent,
    val showToast: Boolean,
    val playChime: Boolean,
    val flashTaskbar: Boolean,
)

/** Current unread/pending badge totals across Messages, Groups, and Offers. */
data class PcAlertBadges(
    val imUnread: Int,
    val groupUnread: Int,
    val offerCount: Int,
) {
    val messagesTabTitle: String get() = formatAlertBadgeTitle("Messages", imUnread)
    val groupsTabTitle: String get() = formatAlertBadgeTitle("Groups", groupUnread)
    val offersTabTitle: String get() = formatAlertBadgeTitle("Offers", offerCount)
    val dockImButtonLabel: String get() = formatAlertBadgeTitle("IM", imUnread)
    val dockGroupButtonLabel: String get() = formatAlertBadgeTitle("GROUP", groupUnread)
}

/** Formats a tab, launcher, or dock button label with a count badge when [count] > 0. */
fun formatAlertBadgeTitle(baseTitle: String, count: Int): String =
    if (count > 0) "$baseTitle ($count)" else baseTitle

/**
 * Pure coordinator consuming `session.chat`, `session.friends`, and
 * `session.offers` snapshots.
 */
class PcAlertCoordinator(
    private val rateLimitMs: Long = DEFAULT_RATE_LIMIT_MS,
) {
    companion object {
        const val DEFAULT_RATE_LIMIT_MS: Long = 1_500L
    }

    private var chatSeeded: Boolean = false
    private var lastSeenChatId: Long = 0L

    private var friendsSeeded: Boolean = false
    private val friendOnlineById: MutableMap<Uuid, Boolean?> = HashMap()

    private val seenOfferIds: MutableSet<Uuid> = HashSet()

    private val groupUnreadById: MutableMap<Uuid, Int> = LinkedHashMap()

    private val lastChimeMsByCategory: MutableMap<PcAlertCategory, Long> = HashMap()
    private val lastFlashMsByCategory: MutableMap<PcAlertCategory, Long> = HashMap()

    /** Snapshot of unread counts per group id (only positive entries). */
    fun groupUnreadCounts(): Map<Uuid, Int> = groupUnreadById.filterValues { it > 0 }

    /** Unread count for a single group. */
    fun groupUnreadCount(groupId: Uuid): Int = groupUnreadById[groupId] ?: 0

    /** Sum of unread messages across all non-snoozed groups. */
    fun totalGroupUnread(): Int = groupUnreadById.values.sum()

    /** Clear unread count when the resident selects [groupId]. Returns true if anything changed. */
    fun clearGroupUnread(groupId: Uuid?): Boolean {
        if (groupId == null) return false
        return (groupUnreadById.remove(groupId) ?: 0) > 0
    }

    /** Reset all watermarks, counters, and rate-limit windows (e.g. on logout/disconnect). */
    fun reset() {
        chatSeeded = false
        lastSeenChatId = 0L
        friendsSeeded = false
        friendOnlineById.clear()
        seenOfferIds.clear()
        groupUnreadById.clear()
        lastChimeMsByCategory.clear()
        lastFlashMsByCategory.clear()
    }

    /**
     * Process a `session.chat` snapshot.
     *
     * On the first call, advances the entry-id watermark over any login
     * scrollback without emitting alerts. Subsequent calls inspect only
     * entries with `id > lastSeenChatId`, skipping outgoing and history
     * rows. Group messages are gated by [GroupSnooze.isSnoozed] before
     * incrementing unread counts or dispatching alerts.
     */
    fun onChatSnapshot(
        entries: List<ChatEntry>,
        selfId: Uuid?,
        knownGroupIds: Set<Uuid>,
        groupNames: Map<Uuid, String>,
        groupSnoozes: Map<Uuid, Long>,
        activeGroupId: Uuid?,
        activeImPartnerId: Uuid?,
        prefs: PcAlertPrefs,
        presenceStatus: PcPresenceStatus,
        windowFocused: Boolean,
        nowMs: Long,
        canShowNames: Boolean = true,
    ): List<PcAlertDispatch> {
        if (!chatSeeded) {
            chatSeeded = true
            for (e in entries) {
                if (e.id > lastSeenChatId) lastSeenChatId = e.id
            }
            return emptyList()
        }
        val dispatches = mutableListOf<PcAlertDispatch>()
        for (e in entries) {
            if (e.id <= lastSeenChatId) continue
            lastSeenChatId = e.id
            if (e.kind != ChatKind.IM || e.outgoing || e.history) continue
            val senderId = e.fromId
            if (selfId != null && senderId == selfId) continue
            val sid = e.sessionId

            if (sid != null && sid in knownGroupIds) {
                // Requirement 4: check GroupSnooze before incrementing unread or alerting.
                if (GroupSnooze.isSnoozed(groupSnoozes, sid, nowMs)) continue
                if (activeGroupId != sid) {
                    groupUnreadById[sid] = (groupUnreadById[sid] ?: 0) + 1
                }
                val groupName = groupNames[sid]?.takeIf { it.isNotBlank() } ?: "Group chat"
                val rawSenderName = e.fromName.ifBlank { "Resident" }
                val displaySender = PcRlvaUiGates.displayResidentName(rawSenderName, canShowNames = canShowNames)
                val snippet = e.text.trim().take(140)
                val event = PcAlertEvent(
                    category = PcAlertCategory.GROUP,
                    title = groupName,
                    body = "$displaySender: $snippet",
                    target = PcAlertTarget.Group(sid),
                    timestampMs = nowMs,
                    coalesceKey = "group:$sid",
                    rawPeerName = rawSenderName,
                )
                evaluateDispatch(event, prefs, presenceStatus, windowFocused, nowMs)?.let { dispatches += it }
            } else if (senderId != null) {
                // 1:1 IM check: when selfId and sessionId are both present, verify XOR IM session id
                // so conference/unknown group traffic does not masquerade as a 1:1 IM.
                if (selfId != null && sid != null && sid != Messages.imSessionId(selfId, senderId)) {
                    continue
                }
                // If the resident is already focused on this exact conversation in a focused window,
                // skip redundant toast/chime/flash noise.
                if (windowFocused && activeImPartnerId == senderId) continue
                val rawSenderName = e.fromName.ifBlank { senderId.toString() }
                val displayTitle = PcRlvaUiGates.displayResidentName(rawSenderName, canShowNames = canShowNames)
                val snippet = e.text.trim().take(140)
                val event = PcAlertEvent(
                    category = PcAlertCategory.IM,
                    title = displayTitle,
                    body = snippet.ifEmpty { "(empty message)" },
                    target = PcAlertTarget.Im(senderId),
                    timestampMs = nowMs,
                    coalesceKey = "im:$senderId",
                    rawPeerName = rawSenderName,
                )
                evaluateDispatch(event, prefs, presenceStatus, windowFocused, nowMs)?.let { dispatches += it }
            }
        }
        return dispatches
    }

    /**
     * Process a `session.friends` snapshot.
     *
     * The first non-empty snapshot seeds the baseline presence map without
     * emitting alerts. Subsequent snapshots emit [PcAlertCategory.FRIEND_ONLINE]
     * and [PcAlertCategory.FRIEND_OFFLINE] transitions.
     */
    fun onFriendsSnapshot(
        friends: List<Friend>,
        prefs: PcAlertPrefs,
        presenceStatus: PcPresenceStatus,
        windowFocused: Boolean,
        nowMs: Long,
    ): List<PcAlertDispatch> {
        if (!friendsSeeded) {
            if (friends.isEmpty()) return emptyList()
            friendsSeeded = true
            for (f in friends) {
                friendOnlineById[f.id] = f.online
            }
            return emptyList()
        }
        val dispatches = mutableListOf<PcAlertDispatch>()
        val currentIds = HashSet<Uuid>(friends.size)
        for (f in friends) {
            currentIds += f.id
            val prev = friendOnlineById[f.id]
            val cur = f.online
            friendOnlineById[f.id] = cur
            if (prev == cur || cur == null) continue
            val name = f.name?.takeIf { it.isNotBlank() } ?: f.id.toString()
            val event = when {
                prev == false && cur == true -> PcAlertEvent(
                    category = PcAlertCategory.FRIEND_ONLINE,
                    title = "$name is online",
                    body = "Friend signed in",
                    target = PcAlertTarget.Friend(f.id),
                    timestampMs = nowMs,
                )
                prev == true && cur == false -> PcAlertEvent(
                    category = PcAlertCategory.FRIEND_OFFLINE,
                    title = "$name is offline",
                    body = "Friend signed out",
                    target = PcAlertTarget.Friend(f.id),
                    timestampMs = nowMs,
                )
                else -> null
            }
            if (event != null) {
                evaluateDispatch(event, prefs, presenceStatus, windowFocused, nowMs)?.let { dispatches += it }
            }
        }
        // Remove friends no longer in the list so re-adding later doesn't carry stale state.
        friendOnlineById.keys.retainAll(currentIds)
        return dispatches
    }

    /**
     * Process a `session.offers` snapshot.
     *
     * Each newly seen [PendingOffer] emits one [PcAlertCategory.OFFER] alert
     * formatted with [offerCardTitle].
     */
    fun onOffersSnapshot(
        offers: List<PendingOffer>,
        prefs: PcAlertPrefs,
        presenceStatus: PcPresenceStatus,
        windowFocused: Boolean,
        nowMs: Long,
    ): List<PcAlertDispatch> {
        val dispatches = mutableListOf<PcAlertDispatch>()
        for (offer in offers) {
            if (!seenOfferIds.add(offer.id)) continue
            val heading = offerCardTitle(offer)
            val sender = offer.fromName.ifBlank { "Someone" }
            val detail = offer.text.trim().take(120)
            val body = if (detail.isNotEmpty()) "$sender: $detail" else "From $sender"
            val event = PcAlertEvent(
                category = PcAlertCategory.OFFER,
                title = heading,
                body = body,
                target = PcAlertTarget.Offer(offer.id),
                timestampMs = nowMs,
            )
            evaluateDispatch(event, prefs, presenceStatus, windowFocused, nowMs)?.let { dispatches += it }
        }
        return dispatches
    }

    private fun evaluateDispatch(
        event: PcAlertEvent,
        prefs: PcAlertPrefs,
        presenceStatus: PcPresenceStatus,
        windowFocused: Boolean,
        nowMs: Long,
    ): PcAlertDispatch? {
        if (!prefs.isCategoryEnabled(event.category)) return null
        // Guardrail: BUSY automatically suppresses audible chimes, toast popups, and taskbar flash
        // while keeping unread tab and dock badges accurate.
        if (presenceStatus == PcPresenceStatus.BUSY) {
            return PcAlertDispatch(
                event = event,
                showToast = false,
                playChime = false,
                flashTaskbar = false,
            )
        }
        val showToast = prefs.toastsEnabled
        val playChime = prefs.soundsEnabled && allowRateLimited(lastChimeMsByCategory, event.category, nowMs)
        val flashTaskbar = !windowFocused &&
            prefs.taskbarFlashEnabled &&
            allowRateLimited(lastFlashMsByCategory, event.category, nowMs)
        if (!showToast && !playChime && !flashTaskbar) return null
        return PcAlertDispatch(
            event = event,
            showToast = showToast,
            playChime = playChime,
            flashTaskbar = flashTaskbar,
        )
    }

    private fun allowRateLimited(
        stamps: MutableMap<PcAlertCategory, Long>,
        category: PcAlertCategory,
        nowMs: Long,
    ): Boolean {
        val last = stamps[category]
        if (last != null && nowMs - last < rateLimitMs) return false
        stamps[category] = nowMs
        return true
    }
}

/**
 * Pure PCM chime synthesizer for UI alert categories.
 *
 * Produces short, distinct, soft-enveloped stereo 16-bit PCM clips so each
 * social alert sounds recognizable without requiring bundled audio assets.
 */
object PcAlertChimeSynth {
    const val SAMPLE_RATE: Int = 22_050

    private data class ToneNote(val freqHz: Double, val durationMs: Int, val amplitude: Float)

    private fun notesFor(category: PcAlertCategory): List<ToneNote> = when (category) {
        PcAlertCategory.IM -> listOf(
            ToneNote(587.33, 90, 0.32f), // D5
            ToneNote(880.00, 110, 0.30f), // A5
        )
        PcAlertCategory.GROUP -> listOf(
            ToneNote(440.00, 80, 0.24f), // A4
            ToneNote(523.25, 90, 0.22f), // C5
        )
        PcAlertCategory.OFFER -> listOf(
            ToneNote(659.25, 75, 0.30f), // E5
            ToneNote(783.99, 75, 0.30f), // G5
            ToneNote(1046.50, 100, 0.32f), // C6
        )
        PcAlertCategory.FRIEND_ONLINE -> listOf(
            ToneNote(523.25, 80, 0.28f), // C5
            ToneNote(659.25, 100, 0.28f), // E5
        )
        PcAlertCategory.FRIEND_OFFLINE -> listOf(
            ToneNote(659.25, 80, 0.24f), // E5
            ToneNote(493.88, 100, 0.22f), // B4
        )
        PcAlertCategory.EVENT_REMINDER -> listOf(
            ToneNote(523.25, 80, 0.30f), // C5
            ToneNote(659.25, 80, 0.30f), // E5
            ToneNote(783.99, 110, 0.32f), // G5
        )
    }

    /** Synthesize a fresh stereo 16-bit PCM clip for [category]. */
    fun synthesize(category: PcAlertCategory): DecodedPcm {
        val notes = notesFor(category)
        val totalFrames = notes.sumOf { (SAMPLE_RATE * it.durationMs) / 1000 }
        val samples = ShortArray(totalFrames * 2)
        var frameOffset = 0
        for (note in notes) {
            val frames = (SAMPLE_RATE * note.durationMs) / 1000
            val attackFrames = min(frames / 5, (SAMPLE_RATE * 10) / 1000).coerceAtLeast(1)
            val releaseFrames = min(frames / 3, (SAMPLE_RATE * 25) / 1000).coerceAtLeast(1)
            for (i in 0 until frames) {
                val env = when {
                    i < attackFrames -> i.toFloat() / attackFrames.toFloat()
                    i >= frames - releaseFrames -> (frames - i).toFloat() / releaseFrames.toFloat()
                    else -> 1f
                }.coerceIn(0f, 1f)
                val t = i.toDouble() / SAMPLE_RATE.toDouble()
                // Fundamental + subtle soft 2nd harmonic for a warm bell-like chime.
                val wave = 0.85 * sin(2.0 * PI * note.freqHz * t) +
                    0.15 * sin(2.0 * PI * note.freqHz * 2.0 * t)
                val s = (wave * note.amplitude * env * Short.MAX_VALUE)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                val idx = (frameOffset + i) * 2
                samples[idx] = s
                samples[idx + 1] = s
            }
            frameOffset += frames
        }
        return DecodedPcm(SAMPLE_RATE, samples)
    }
}

/** Sink that plays a synthesized one-shot stereo PCM clip at linear gain (`0f..1f`). */
fun interface PcAlertPcmSink {
    fun play(clip: DecodedPcm, gain: Float, outputDevice: String?): Boolean
}

/**
 * Plays synthesized alert chimes through [PcAlertPcmSink] (backed by the shared
 * [OpenAlSoundBackend] in production, or a fake sink in headless `--selftest`),
 * honoring `soundEnabled`, `soundVolume` (0..100), and `outputDevice`.
 */
class PcAlertChimePlayer(
    private val pcmSink: PcAlertPcmSink = PcAlertPcmSink { _, _, _ -> false },
    private val soundEnabled: () -> Boolean = { true },
    private val soundVolume: () -> Int = { 80 },
    private val outputDevice: () -> String? = { null },
) : Closeable {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pc-alert-chime").apply { isDaemon = true }
    }

    /** Play [category] asynchronously on the chime daemon thread. */
    fun playAsync(category: PcAlertCategory) {
        if (executor.isShutdown) return
        val enabled = soundEnabled()
        val volume = soundVolume().coerceIn(0, 100)
        val device = outputDevice()?.takeIf { it.isNotBlank() }
        if (!enabled || volume <= 0) return
        try {
            executor.execute { playInternal(category, volume, device) }
        } catch (_: RejectedExecutionException) {
            // Player closed concurrently on session teardown.
        }
    }

    /** Play [category] synchronously (used by headless `--selftest` with a fake [PcAlertPcmSink]). */
    fun playSync(category: PcAlertCategory): Boolean {
        val enabled = soundEnabled()
        val volume = soundVolume().coerceIn(0, 100)
        val device = outputDevice()?.takeIf { it.isNotBlank() }
        if (!enabled || volume <= 0) return false
        return playInternal(category, volume, device)
    }

    private fun playInternal(category: PcAlertCategory, volumePercent: Int, device: String?): Boolean {
        val gain = (volumePercent.coerceIn(0, 100) / 100f)
        val clip = PcAlertChimeSynth.synthesize(category)
        return runCatching {
            pcmSink.play(clip, gain, device)
        }.getOrDefault(false)
    }

    override fun close() {
        executor.shutdownNow()
    }
}
