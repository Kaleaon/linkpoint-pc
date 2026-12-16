package app.linkpoint.pc

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Per-account chat & IM transcript store (mirror cycle 340 — Android
 * a60b1d1c "feat(viewer): add new UI layout packs and movement
 * preferences", remote Linkpoint-Android head d7557524; the ChatLogStore
 * half of that commit, the AO half having landed as cycle 339).
 *
 * Android source, blob-verified against a60b1d1c via the Git Database
 * API this cycle (do not trust the brief alone):
 * - `data/ChatLogStore.kt` blob 5e2ffc127fba47783de2d6144c3b14450d3e5b0a
 *   (168 lines, 6,392 B): ChatLogRecord / ChatLogStore / sanitizeKey /
 *   encodeRecord / decodeRecord / channels / filter /
 *   formatPlainTextExport.
 * - `viewer/ViewerHost.kt` (same commit): store at
 *   `File(app.filesDir, "chat_logs")` (:257), append wiring for live
 *   chat (:492–523) + group chat (:526–557), load/clear (:1625–1630),
 *   activeAccountKey `"<grid>_<name>"` (:1610–1613),
 *   activeAccountLabel (:1616–1617), chatLogsEnabled gate (:492, :530).
 * - `data/Prefs.kt` (same commit): `chat_logs_enabled`, default true
 *   (:571–573); `ao_profile_<safeKey>` reuses ChatLogStore.sanitizeKey
 *   (:594, :599).
 * - `ui/PresenceAndLogsUi.kt` (same commit): the logs sheet —
 *   search + channel chips + newest-first list + CreateDocument
 *   plain-text export (:250–360), Clear with confirm.
 * - `MobileDailyDriverTest.kt` (same commit): the store test
 *   (:67–117) — the vectors this file's selftest mirrors.
 *
 * This file is the pure half only (no Swing, no AppConfig, no base
 * import — java.io + java.time + java.util only) so it compiles
 * standalone with kotlinc, like PcAo.kt / PcTouchJoystick.kt.
 * PcChatLogHost.kt owns the session feed; PcChatLogPanel.kt owns the
 * Swing UI.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The model, the codec, the retention rule and the export format
 *   are verbatim — same tab-delimited 6-field records, same escapes,
 *   same 4 MiB / 8,000-line retention, same export header and line
 *   shape — so a transcript written here decodes on Android and vice
 *   versa (pinned by the selftest vectors, mirror of
 *   MobileDailyDriverTest).
 * - Storage root differs by platform, as it must: Android uses the
 *   app-private `filesDir/chat_logs/`; the bridge writes next to the
 *   app (`user.dir/chat_logs/`, the same home MacroStore's
 *   `linkpoint-macro-settings.txt` + `automation.macro` use). The
 *   per-account layout inside the root is identical:
 *   `chat_logs/<sanitized accountKey>/transcript.log`.
 * - The account key is Android's verbatim: `"<grid>_<name>"`
 *   (PcChatLogHost), sanitized here by [sanitizeKey] exactly as
 *   Android's Prefs does for `ao_profile_<safeKey>`.
 * - Timestamps render in the JVM default time zone on both sides
 *   (Android's SimpleDateFormat + this file's DateTimeFormatter) — a transcript
 *   exported on one machine reads with that machine's zone, as on
 *   Android. The stored epoch millis are zone-free.
 * - The WinUI 3 shell owns its own logs UI geometry; the bridge
 *   panel is the parity reference, as with the AO drawer.
 */

/** A single persisted local chat, direct IM, or group chat transcript line. */
data class PcChatLogRecord(
    val timestampMs: Long,
    val channelKey: String,
    val channelLabel: String,
    val senderName: String,
    val message: String,
    val outgoing: Boolean,
)

/**
 * Zero-permission, app-private per-account chat & IM transcript store
 * (`chat_logs/` under the root dir). Stores UTF-8 tab-delimited lines
 * so transcripts stay fast to append, search, filter, and export via
 * the bridge's save-file export path without requesting device
 * storage permissions.
 */
class PcChatLogStore(
    private val rootDir: File,
) {
    private val lock = Any()

    fun append(accountKey: String, record: PcChatLogRecord) {
        val cleanMsg = record.message.trim()
        if (cleanMsg.isEmpty()) return
        synchronized(lock) {
            val file = fileForAccount(accountKey)
            file.parentFile?.mkdirs()
            val line = encodeRecord(record.copy(message = cleanMsg))
            file.appendText("$line\n", Charsets.UTF_8)
            trimIfOversized(file)
        }
    }

    fun loadAll(accountKey: String): List<PcChatLogRecord> = synchronized(lock) {
        val file = fileForAccount(accountKey)
        if (!file.exists()) return emptyList()
        runCatching {
            file.useLines(Charsets.UTF_8) { seq ->
                seq.mapNotNull { decodeRecord(it) }.toList()
            }
        }.getOrDefault(emptyList())
    }

    fun clear(accountKey: String) = synchronized(lock) {
        val file = fileForAccount(accountKey)
        if (file.exists()) {
            file.delete()
        }
    }

    /** The transcript file for an account — the layout the selftest pins. */
    fun fileForAccount(accountKey: String): File {
        val safe = sanitizeKey(accountKey)
        return File(File(rootDir, safe), "transcript.log")
    }

    private fun trimIfOversized(file: File) {
        if (file.length() <= MAX_LOG_BYTES) return
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        val kept = lines.takeLast(MAX_RETAINED_LINES)
        file.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
    }

    companion object {
        const val CHANNEL_ALL = "all"
        const val CHANNEL_LOCAL = "local"
        const val MAX_LOG_BYTES = 4L * 1024L * 1024L
        const val MAX_RETAINED_LINES = 8_000

        private val LOG_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneId.systemDefault())

        fun sanitizeKey(raw: String): String =
            raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_").ifBlank { "default" }

        private fun esc(s: String): String =
            s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

        private fun unesc(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        '\\' -> sb.append('\\')
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        fun encodeRecord(r: PcChatLogRecord): String =
            "${r.timestampMs}\t${esc(r.channelKey)}\t${esc(r.channelLabel)}\t${esc(r.senderName)}\t${if (r.outgoing) "1" else "0"}\t${esc(r.message)}"

        fun decodeRecord(line: String): PcChatLogRecord? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 6) return null
            val ts = parts[0].toLongOrNull() ?: return null
            return PcChatLogRecord(
                timestampMs = ts,
                channelKey = unesc(parts[1]),
                channelLabel = unesc(parts[2]),
                senderName = unesc(parts[3]),
                outgoing = parts[4] == "1",
                message = unesc(parts[5]),
            )
        }

        /** Ordered list of distinct channels (`channelKey to displayLabel`) present in [records]. */
        fun channels(records: List<PcChatLogRecord>): List<Pair<String, String>> {
            val map = LinkedHashMap<String, String>()
            map[CHANNEL_ALL] = "All"
            for (r in records) {
                if (r.channelKey.isNotBlank()) {
                    map[r.channelKey] = r.channelLabel.ifBlank { r.channelKey }
                }
            }
            return map.entries.map { it.key to it.value }
        }

        /** Pure case-insensitive search and channel filter over loaded [records]. */
        fun filter(
            records: List<PcChatLogRecord>,
            query: String,
            channelKey: String = CHANNEL_ALL,
        ): List<PcChatLogRecord> {
            val q = query.trim().lowercase(Locale.US)
            return records.filter { rec ->
                val channelOk = channelKey == CHANNEL_ALL || rec.channelKey == channelKey
                val queryOk = q.isEmpty() ||
                    rec.message.lowercase(Locale.US).contains(q) ||
                    rec.senderName.lowercase(Locale.US).contains(q) ||
                    rec.channelLabel.lowercase(Locale.US).contains(q)
                channelOk && queryOk
            }
        }

        /** One rendered transcript line — the export's per-record shape, shared with the panel. */
        fun formatLogLine(r: PcChatLogRecord, fmt: DateTimeFormatter = LOG_TIME_FORMATTER): String {
            val ts = fmt.format(Instant.ofEpochMilli(r.timestampMs))
            val dir = if (r.outgoing) "You" else r.senderName.ifBlank { "Unknown" }
            return "[$ts] [${r.channelLabel}] $dir: ${r.message}"
        }

        /** Format filtered chat log records as a clean UTF-8 plain-text transcript for export/sharing. */
        fun formatPlainTextExport(
            records: List<PcChatLogRecord>,
            accountLabel: String,
            channelLabel: String = "All Channels",
        ): String = buildString {
            appendLine("# Linkpoint Chat Log — $accountLabel ($channelLabel)")
            appendLine("# Entries: ${records.size}")
            appendLine()
            for (r in records) {
                appendLine(formatLogLine(r))
            }
        }
    }
}
