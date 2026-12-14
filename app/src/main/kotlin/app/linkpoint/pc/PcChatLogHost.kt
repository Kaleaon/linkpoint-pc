package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * The session feed for the per-account chat log (mirror cycle 340 —
 * Android ViewerHost.kt :492–557 + :1620–1630, same commit as
 * PcChatLogStore.kt). The host owns the append wiring from the
 * session's `chat` flow; the store owns the file; the panel owns the
 * UI. No WinUI 3 code here — the WinUI shell owns its own logs UI
 * geometry; this host + panel are the parity reference.
 *
 * Channel keys mirror Android's verbatim (see [pcChatLogChannel]):
 * - local chat + object IM → `local` / "Local Chat"
 * - one-to-one IM → `im_<sessionId|fromId>` / "IM · <partner>"
 * - group chat → `group_<groupId>` / "Group · <name>"
 * System lines are never recorded (Android skips ChatKind.SYSTEM
 * before appending); blank messages are dropped by the store.
 *
 * DEDUP + RESET (Android's `lastRecordedChatId` watermark, verbatim):
 * the session's `chat` flow re-emits the whole list on every change,
 * so the host records only entries with an id past the watermark and
 * advances the watermark over every entry it sees — including system
 * lines and, while logging is disabled, everything (re-enabling never
 * backfills, as on Android). The watermark resets on disconnect: the
 * base clears `_chat` on (re)connect and entry ids are session-local,
 * so a stale watermark would swallow the next session's first lines
 * (Android ViewerHost :449 resets for the same reason).
 *
 * THREADING: appends run on a single daemon writer thread, in
 * snapshot order — never on the Swing EDT (the chat collector calls
 * [noteChatEntries] from `invokeLater`). The store is synchronized,
 * so the panel's [loadAll] may run concurrently with appends.
 * Nothing here touches linkpoint-base (U-67 in flight): group ids
 * come from the session's `groups` flow, partner names from
 * `friends`/`nearby` — the same lookups Main.kt already uses.
 */

/**
 * Pure channel derivation for one [ChatEntry] — the Android
 * ViewerHost :503–511 (live chat) + :540–548 (group chat) mapping,
 * factored so the selftest can pin it without a session.
 *
 * [groupIds] is the set of group ids whose session ids mark group
 * traffic (the bridge's [isGroupSessionEntry] rule); [groupNameFor]
 * resolves a group id to its display name; [partnerNameFor] resolves
 * an agent id to a display name. Returns null for system lines.
 *
 * TRANSLATION NOTE (no knownName on this side): Android resolves an
 * outgoing IM's partner via `session.knownName(fromId)`. The bridge
 * has no such call — the conversation key ([ChatEntry.sessionId]) IS
 * the partner id for one-to-one IM here, so the outgoing partner is
 * resolved by session id first, then from id, then "IM". Incoming
 * lines keep Android's rule exactly: the sender's own name, blank →
 * partner lookup → "IM".
 */
fun pcChatLogChannel(
    entry: ChatEntry,
    groupIds: Set<Uuid>,
    groupNameFor: (Uuid) -> String?,
    partnerNameFor: (Uuid?) -> String?,
): Pair<String, String>? {
    return when (entry.kind) {
        ChatKind.SYSTEM -> null
        ChatKind.OBJECT_IM, ChatKind.LOCAL ->
            PcChatLogStore.CHANNEL_LOCAL to "Local Chat"

        ChatKind.IM -> {
            val gid = entry.sessionId
            if (gid != null && gid in groupIds) {
                "group_$gid" to "Group · ${groupNameFor(gid) ?: "Group"}"
            } else {
                val sid = entry.sessionId?.toString() ?: entry.fromId?.toString() ?: "im"
                val partner = if (!entry.outgoing) {
                    entry.fromName.ifBlank { partnerNameFor(entry.sessionId) ?: "IM" }
                } else {
                    partnerNameFor(entry.sessionId) ?: partnerNameFor(entry.fromId) ?: "IM"
                }
                "im_$sid" to "IM · $partner"
            }
        }
    }
}

/** Android's account key, verbatim: `"<grid>_<name>"` (ViewerHost :1610–1613). */
fun pcChatLogAccountKey(gridKey: String, residentName: String): String =
    "${gridKey.ifBlank { "agni" }}_${residentName.ifBlank { "resident" }}"

class PcChatLogHost(
    private val session: ViewerSession,
    private val accountKey: () -> String,
    private val accountLabel: () -> String,
    private val enabled: () -> Boolean = { true },
    private val store: PcChatLogStore = PcChatLogStore(
        File(File(System.getProperty("user.dir")), "chat_logs"),
    ),
) : Closeable {
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pc-chat-log").apply { isDaemon = true }
    }

    @Volatile
    private var lastRecordedChatId: Long = 0

    /** The account key this host records under right now (raw; the store sanitizes it). */
    fun accountKeyNow(): String = accountKey()

    /** The account label the export header carries. */
    fun accountLabelNow(): String = accountLabel()

    fun isEnabled(): Boolean = enabled()

    /** The transcript file for the current account (for status text). */
    fun transcriptFile(): File = store.fileForAccount(accountKey())

    /** All recorded lines for the current account, oldest-first. */
    fun loadAll(): List<PcChatLogRecord> = store.loadAll(accountKey())

    /** Deletes the current account's transcript file. */
    fun clear() = store.clear(accountKey())

    /**
     * Records the fresh entries of a `session.chat` snapshot. Safe to
     * call from the EDT — the work happens on the writer thread, in
     * snapshot order, so concurrent snapshots cannot interleave.
     */
    fun noteChatEntries(entries: List<ChatEntry>) {
        if (writer.isShutdown) return
        val snapshot = entries.toList()
        try {
            writer.execute { recordFresh(snapshot) }
        } catch (_: RejectedExecutionException) {
            // Host closed concurrently while a late snapshot arrived from the EDT.
        }
    }

    private fun recordFresh(entries: List<ChatEntry>) {
        if (!enabled()) {
            // Disabled still advances the watermark: re-enabling
            // never backfills (Android's group-chat branch does the
            // same with recordedCounts).
            for (e in entries) {
                if (e.id > lastRecordedChatId) lastRecordedChatId = e.id
            }
            return
        }
        val key = accountKey()
        val groupIds = session.groups.value.map { it.id }.toSet()
        val groupNameFor: (Uuid) -> String? = { gid ->
            session.groups.value.firstOrNull { it.id == gid }?.name
        }
        val partnerNameFor: (Uuid?) -> String? = { id ->
            if (id == null) null
            else session.friends.value.firstOrNull { it.id == id }?.name
                ?: session.nearby.value.firstOrNull { it.id == id }?.name
        }
        for (e in entries) {
            if (e.id <= lastRecordedChatId) continue
            lastRecordedChatId = e.id
            val (chKey, chLabel) = pcChatLogChannel(e, groupIds, groupNameFor, partnerNameFor)
                ?: continue
            store.append(
                key,
                PcChatLogRecord(
                    timestampMs = e.timestampMs,
                    channelKey = chKey,
                    channelLabel = chLabel,
                    senderName = e.fromName.ifBlank { "Resident" },
                    message = e.text,
                    outgoing = e.outgoing,
                ),
            )
        }
    }

    /** A dropped session stops the watermark: entry ids are session-local (Android ViewerHost :449). */
    fun onDisconnected() {
        lastRecordedChatId = 0
    }

    internal val isShutdown: Boolean get() = writer.isShutdown

    internal fun awaitTermination(timeoutMs: Long): Boolean =
        writer.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)

    /** Shut down the writer executor when the session window closes or logs out. */
    override fun close() {
        writer.shutdown()
    }
}
