package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Messages
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * The bridge side of Android's ViewerHost presence wiring (mirror
 * cycle 343 — PresenceAndLogsUi + PresenceAndAo, a60b1d1c): owns the
 * presence config + the auto-reply policy, applies status changes
 * to the live session, and answers incoming 1:1 IMs while Away/Busy.
 *
 * LIVE-APPLY SURFACE (all existing base verbs — NO new base surface
 * was needed for what this host sends):
 * - Status anims go out over `ViewerSession.sendOwnAnimations`
 *   (base-seed f251ca87, ViewerSession.kt:2256), via the
 *   [sendAnimations] hook Main wires to `pcAoToBaseToggles` — the
 *   same verb PcAoHost uses, and Android's `sendAnimations` twin.
 *   A status change sends at most two toggles (stop previous
 *   built-in anim, start the new one — [pcPresenceAnimDiff]).
 * - Auto-reply text goes out over `ViewerSession.sendInstantMessage`
 *   (base-seed f251ca87, :3208). It sends dialog 0
 *   (MESSAGE_FROM_AGENT) — see B343-1 in PcPresence.kt: the base
 *   has no BUSY_AUTO_RESPONSE send, so the receiver reads a plain
 *   IM carrying the auto-reply text. The bridge does NOT add a
 *   local echo of its own: `sendInstantMessage` already appends
 *   the outgoing ChatEntry, as on Android (whose local echo is the
 *   "[Auto-Reply · Away]" line — the bridge's echo is the plain
 *   text, another B343-1 shard).
 * - NOTHING is sent while disconnected: both sends are gated on
 *   `session.state == CONNECTED`, as on Android.
 *
 * TRIAGE (what the bridge can honestly tell from the chat feed):
 * base ChatEntry carries no dialog / fromGroup field, and dialog-0
 * group traffic ALSO arrives as ChatKind.IM (base ViewerSession
 * .kt:1622–1632). An entry is treated as a standard 1:1 IM only
 * when its sessionId equals `Messages.imSessionId(selfId, sender)`
 * — the XOR session id the base itself uses for 1:1 IMs
 * (Messages.kt:577). Group dialog-0 entries carry the group id,
 * conference session-send entries carry the conference id, and
 * object IMs arrive as OBJECT_IM — none of them can equal the XOR
 * id, so none of them can trigger a reply. Incoming BUSY_AUTO_
 * RESPONSE (dialog 27) never reaches the feed at all (base drops
 * it in `onInstantMessage`'s `else -> Unit`), so the policy's
 * non-standard-dialog guard is belt-and-braces here (B343-4).
 * Offline IMs (U-19) carry the same XOR session id and DO get a
 * reply — as on Android, whose policy has no offline carve-out.
 *
 * TELEPORT AUTO-DECLINE is NOT wired here: the base has no
 * deny-lure verb (B343-2), so there is nothing honest to send.
 * The setting is still persisted (PcPresenceConfig
 * .busyAutoDeclineTp) and the dialog says so; when the base verb
 * lands, one hook in this host (a Lure-offer check beside
 * noteChatEntries) wires it.
 *
 * Threading mirrors PcChatLogHost: noteChatEntries is safe to call
 * from the EDT (the chat snapshot collector) — triage + send happen
 * on a single daemon writer thread, in snapshot order, behind the
 * entry-id watermark, so concurrent snapshots cannot interleave or
 * double-reply.
 */
class PcPresenceHost(
    private val session: ViewerSession,
    private val loadConfig: () -> PcPresenceConfig,
    private val saveConfig: (PcPresenceConfig) -> Unit,
    private val sendAnimations: (List<Pair<UUID, Boolean>>) -> Unit,
    private val onStatus: (String) -> Unit = {},
    private val onPresenceChanged: (PcPresenceStatus) -> Unit = {},
) : Closeable {
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pc-presence").apply { isDaemon = true }
    }

    @Volatile
    private var lastSeenChatId: Long = 0

    /** The live config (messages + auto-decline persisted globally; status session-local). */
    var config: PcPresenceConfig = loadConfig().copy(status = PcPresenceStatus.ONLINE)
        private set

    /** The live status — what the header chip reads. */
    val status: PcPresenceStatus get() = config.status

    private fun submitToWriter(task: () -> Unit) {
        if (writer.isShutdown) return
        try {
            writer.execute(task)
        } catch (_: RejectedExecutionException) {
            // Host closed concurrently while a late event arrived from the EDT.
        }
    }

    internal val isShutdown: Boolean get() = writer.isShutdown

    internal fun awaitTermination(timeoutMs: Long): Boolean =
        writer.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)

    /** Shut down the writer executor when the session window closes or logs out. */
    override fun close() {
        writer.shutdown()
    }

    /**
     * Load the persisted messages after login (Android ViewerHost:
     * `session.updatePresenceConfig` with the stored messages and
     * status ONLINE). Also clears the reply history, so a reconnect
     * never inherits a stale cooldown from a dropped session.
     */
    fun onLogin() {
        // History clears on the writer thread, in order with any
        // in-flight snapshot, so a reconnect never inherits a stale
        // cooldown — and never races an evaluation mid-batch.
        submitToWriter { policy.clearHistory() }
        config = loadConfig().copy(status = PcPresenceStatus.ONLINE)
        onPresenceChanged(config.status)
    }

    /** A dropped session clears the reply history (Android ViewerHost :449 pattern). */
    fun onDisconnected() {
        // Watermark + policy live on the writer thread — reset them
        // there, in order with any in-flight snapshot, so a stale
        // snapshot can never resurrect a pre-disconnect entry id.
        submitToWriter {
            policy.clearHistory()
            lastSeenChatId = 0
        }
        if (config.status != PcPresenceStatus.ONLINE) {
            config = config.copy(status = PcPresenceStatus.ONLINE)
            onPresenceChanged(config.status)
        }
    }

    /**
     * Set the presence status (Android ViewerHost.setPresenceStatus):
     * no-op on a no-op change; otherwise stop the previous built-in
     * anim + start the new one when connected, and report the change
     * on the status line (Android's `system("Presence set to …")`).
     */
    fun setPresenceStatus(next: PcPresenceStatus) {
        val prev = config.status
        if (prev == next) return
        config = config.copy(status = next)
        if (next == PcPresenceStatus.ONLINE) policy.clearHistory()
        if (session.state.value == ConnectionState.CONNECTED) {
            sendAnimations(pcPresenceAnimDiff(prev, next))
        }
        onPresenceChanged(next)
        onStatus("Presence set to ${next.label}.")
    }

    /**
     * Save edited Away/Busy messages + the auto-decline switch
     * (Android ViewerHost.updatePresenceSettings): messages are
     * capped at 500 chars, as Android's Prefs does with take(500).
     * The status is NOT changed here — the dialog's status radio
     * buttons call [setPresenceStatus] directly.
     */
    fun updatePresenceSettings(
        awayMessage: String,
        busyMessage: String,
        busyAutoDeclineTp: Boolean,
    ) {
        val updated = config.copy(
            awayMessage = awayMessage.take(PcPresenceConfig.MAX_MESSAGE_CHARS),
            busyMessage = busyMessage.take(PcPresenceConfig.MAX_MESSAGE_CHARS),
            busyAutoDeclineTp = busyAutoDeclineTp,
        )
        config = updated
        saveConfig(updated)
    }

    /**
     * Consider the fresh entries of a `session.chat` snapshot for
     * auto-replies. Safe to call from the EDT — the work happens on
     * the writer thread. Only fresh incoming 1:1 IMs (see TRIAGE
     * above) are evaluated, and only while connected.
     */
    fun noteChatEntries(entries: List<ChatEntry>) {
        if (writer.isShutdown) return
        val snapshot = entries.toList()
        submitToWriter { evaluateFresh(snapshot) }
    }

    private val policy = PcPresenceAutoReplyPolicy()

    private fun evaluateFresh(entries: List<ChatEntry>) {
        val self = session.selfId ?: run {
            // No self id yet (pre-login snapshots): still advance the
            // watermark so the entries are never reconsidered later.
            for (e in entries) if (e.id > lastSeenChatId) lastSeenChatId = e.id
            return
        }
        // Snapshot the config once per batch — the EDT may change it
        // mid-batch (dialog Save), and a batch must evaluate against
        // one consistent config.
        val cfg = config
        for (e in entries) {
            if (e.id <= lastSeenChatId) continue
            lastSeenChatId = e.id
            if (e.kind != ChatKind.IM || e.outgoing) continue
            val sender = e.fromId ?: continue
            // 1:1 check: the entry's session id must be the XOR
            // session id for (self, sender) — group + conference
            // traffic carries a different id and is skipped.
            val expectedSession = Messages.imSessionId(self, sender)
            if (e.sessionId != expectedSession) continue
            val reply = policy.evaluateReply(
                config = cfg,
                senderId = UUID.fromString(sender.toString()),
                selfId = UUID.fromString(self.toString()),
                fromGroup = false,
                isStandardAgentIm = true,
                nowMs = System.currentTimeMillis(),
            ) ?: continue
            if (session.state.value != ConnectionState.CONNECTED) continue
            runCatching { session.sendInstantMessage(sender, reply) }
                .onFailure { onStatus("Auto-reply failed: ${it.message ?: "unknown error"}") }
        }
    }
}
