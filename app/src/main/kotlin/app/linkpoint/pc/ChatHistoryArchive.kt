package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.im.ChatHistoryCsv
import app.linkpoint.core.im.ServiceChatRow
import java.io.File

/**
 * The shell-owned per-resident chat-history archive (design §14 U-54,
 * mirror cycle 55): the durable form of the official viewer 26.5
 * cross-device history, split the way the core pins it — the core owns
 * the model + the CSV format ([ChatHistoryCsv]), this file owns the
 * files, the same split as the U-51 asset blacklist.
 *
 * Layout (per account, next to the app — the AssetBlacklistStore /
 * RecordingConsentStore pattern): one directory per account,
 * `chat-history-<slug>/`, holding the viewer's own file names:
 * - `chat_service_<uuid>.csv` — one archive per resident, header
 *   [ChatHistoryCsv.HEADER], rows oldest-first (as the viewer
 *   publishes them; the reader reverses into newest-first for the
 *   store).
 * - `chat_service_index.csv` — the archive index, header
 *   [ChatHistoryCsv.INDEX_HEADER], one line per archived resident.
 * - `chat_service_state.xml` — the account-wide deletion cutoff, in a
 *   shell-local one-attribute schema (`deleted_before_ticks`, the
 *   TimeUuid tick count; 0 = no cutoff). The viewer's exact schema for
 *   this file is unverified — only the cutoff value is carried, and
 *   the file is ours; a future claim may adopt the viewer's schema
 *   verbatim without changing any value the store sees.
 *
 * The archive is a cache, not the source of truth: the service
 * re-serves rows on the next pass, so a missing / torn / unparsable
 * file never fails a login and never loses a live message — a bad
 * record is dropped, a torn tail is dropped, a missing directory is
 * the normal first-run state. Rows at or below the deletion cutoff
 * are suppressed on load, never merely flagged (the core's rule).
 *
 * The transcript-consent gate lives here too ([ChatHistoryConsentStore]):
 * the core's `KeepConversationLogTranscripts > 1` setting, stored per
 * account, default true — a missing or corrupt file never silently
 * opts the user out.
 *
 * WINUI 3 POSITION: the native shell has no history home yet — this
 * store + the Messages-tab stitched view are the parity reference
 * for it. No second UI is built here. UNVERIFIED-ON-WINDOWS until
 * Joe runs it on his PC.
 */

/** The per-resident archive file name — the viewer's name, verbatim. */
fun chatServiceFileName(residentId: Uuid): String = "chat_service_$residentId.csv"

/** The resident id a `chat_service_<uuid>.csv` name carries, or null when the name is not one. */
fun residentIdFromArchiveFile(name: String): Uuid? {
    if (!name.startsWith("chat_service_") || !name.endsWith(".csv")) return null
    val inner = name.removePrefix("chat_service_").removeSuffix(".csv")
    return runCatching { Uuid.fromString(inner) }.getOrNull()
}

/**
 * Parses the shell-local state file into the deletion cutoff in
 * TimeUuid ticks. Missing, unreadable, or malformed text reads as 0
 * (no cutoff) — the fail-safe direction. Pure; covered by --selftest.
 */
fun parseStateCutoff(text: String): ULong {
    val match = Regex("""deleted_before_ticks\s*=\s*"(\d+)"""").find(text) ?: return 0UL
    return match.groupValues[1].toULongOrNull() ?: 0UL
}

/** The state file text for a cutoff — the shell-local schema (see the file KDoc). Pure; covered by --selftest. */
fun stateXml(ticks: ULong): String =
    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<chat_service_state deleted_before_ticks=\"$ticks\"/>\n"

/**
 * One archive's text: the header, then the rows oldest-first (the
 * viewer's publish order) — the store holds rows newest-first, so
 * callers pass [rows] in store order and this reverses them. Pure;
 * covered by --selftest.
 */
fun archiveText(rows: List<ServiceChatRow>): String {
    val sb = StringBuilder(ChatHistoryCsv.HEADER).append('\n')
    for (row in rows.asReversed()) sb.append(ChatHistoryCsv.rowToCsv(row)).append('\n')
    return sb.toString()
}

/** One line of the archive index: filename, agent id, agent name, display name — CSV-quoted. Pure; covered by --selftest. */
fun indexLine(fileName: String, agentId: Uuid, agentName: String, displayName: String): String =
    listOf(fileName, agentId.toString(), agentName, displayName)
        .joinToString(",") { ChatHistoryCsv.quoteCsv(it) }

/** The whole index text: the header, then one line per archived resident. Pure; covered by --selftest. */
fun indexText(agentId: Uuid, agentName: String, entries: List<Pair<Uuid, String>>): String {
    val sb = StringBuilder(ChatHistoryCsv.INDEX_HEADER).append('\n')
    for ((residentId, displayName) in entries) {
        sb.append(indexLine(chatServiceFileName(residentId), agentId, agentName, displayName)).append('\n')
    }
    return sb.toString()
}

object ChatHistoryArchiveStore {
    const val DIR_PREFIX = "chat-history-"
    const val INDEX_FILE = "chat_service_index.csv"
    const val STATE_FILE = "chat_service_state.xml"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun archiveDir(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, DIR_PREFIX + languagePreferenceSlug(gridKey, username))

    fun archiveFile(residentId: Uuid, gridKey: String, username: String, dir: File = appDir()): File =
        File(archiveDir(gridKey, username, dir), chatServiceFileName(residentId))

    fun indexFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(archiveDir(gridKey, username, dir), INDEX_FILE)

    fun stateFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(archiveDir(gridKey, username, dir), STATE_FILE)

    /**
     * Reads one resident's archive into store order (newest-first).
     * A missing or unreadable file is the normal first-run state —
     * an empty list. The header line is skipped; a record that fails
     * [ChatHistoryCsv.rowFromFields] is dropped and the file continues;
     * a torn tail is already dropped by the core parser. Rows at or
     * below [cutoffTicks] are suppressed.
     */
    fun readArchive(
        residentId: Uuid,
        agentId: Uuid,
        cutoffTicks: ULong = 0UL,
        gridKey: String,
        username: String,
        dir: File = appDir(),
    ): List<ServiceChatRow> {
        val text = runCatching { archiveFile(residentId, gridKey, username, dir).readText() }.getOrNull()
            ?: return emptyList()
        val parsed = ChatHistoryCsv.parseCsvRecords(text)
        val rows = ArrayList<ServiceChatRow>()
        for (fields in parsed.records) {
            if (fields == ChatHistoryCsv.HEADER.split(",")) continue
            val row = ChatHistoryCsv.rowFromFields(fields, agentId, residentId) ?: continue
            if (row.key.ticks <= cutoffTicks) continue
            rows += row
        }
        // File order is oldest-first; the store wants newest-first.
        return rows.asReversed()
    }

    /** Writes one resident's archive (store order in, oldest-first on disk). Creates the account directory. */
    fun writeArchive(
        residentId: Uuid,
        rows: List<ServiceChatRow>,
        gridKey: String,
        username: String,
        dir: File = appDir(),
    ) {
        runCatching {
            val accountDir = archiveDir(gridKey, username, dir)
            accountDir.mkdirs()
            AtomicFiles.writeText(archiveFile(residentId, gridKey, username, dir), archiveText(rows))
        }
    }

    /**
     * Writes every resident's archive the store holds rows for, plus
     * the index — the save half of the load/save pair. Returns how
     * many archives were written. A store with no rows writes nothing
     * (no empty index, no directory) — the save is a no-op until there
     * is history to keep. Display names come from the newest row's
     * sender name, then the friend list, then nearby; unknown stays
     * blank rather than invented.
     */
    fun saveAll(
        session: ViewerSession,
        agentName: String,
        gridKey: String,
        username: String,
        dir: File = appDir(),
    ): Int {
        val selfId = session.selfId ?: return 0
        val histories = session.chatHistoryStore.histories.value
        val withRows = histories.values.filter { it.rows.isNotEmpty() }
        if (withRows.isEmpty()) return 0
        runCatching { archiveDir(gridKey, username, dir).mkdirs() }
        val indexEntries = ArrayList<Pair<Uuid, String>>(withRows.size)
        for (history in withRows) {
            writeArchive(history.residentId, history.rows, gridKey, username, dir)
            val displayName = history.rows.firstOrNull { it.fromId == history.residentId }?.fromName
                ?: session.friends.value.firstOrNull { it.id == history.residentId }?.name
                ?: session.nearby.value.firstOrNull { it.id == history.residentId }?.name
                ?: ""
            indexEntries += history.residentId to displayName
        }
        runCatching {
            AtomicFiles.writeText(indexFile(gridKey, username, dir),
                indexText(selfId, agentName, indexEntries.sortedBy { it.first.toString() }),
            )
        }
        return withRows.size
    }

    /**
     * Loads every archive in the account directory into the store,
     * after login. The directory listing — not the index — enumerates
     * the archives, so a stale index can never hide one. Each file's
     * rows apply as a non-terminal page (the load never claims
     * coverage — the next live pass still proves it; see
     * [app.linkpoint.core.im.ChatHistoryStore.applyPage]). A missing
     * directory is the normal first-run state. The cutoff is read
     * from the store (set by [loadStateInto] first); callers must load
     * the state before the archives.
     */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        val selfId = session.selfId ?: return
        val accountDir = archiveDir(gridKey, username, dir)
        val files = runCatching { accountDir.listFiles() }.getOrNull() ?: return
        val cutoff = session.chatHistoryStore.deletedBeforeTicks
        for (file in files.orEmpty()) {
            val residentId = residentIdFromArchiveFile(file.name) ?: continue
            val rows = readArchive(residentId, selfId, cutoff, gridKey, username, dir)
            if (rows.isEmpty()) continue
            session.chatHistoryStore.applyPage(
                residentId,
                rows,
                terminal = false,
                advertisedAtPassStart = null,
                nowMs = System.currentTimeMillis(),
            )
        }
    }

    /** The deletion cutoff the state file holds (0 when the file is missing or malformed). */
    fun readStateCutoff(gridKey: String, username: String, dir: File = appDir()): ULong {
        val text = runCatching { stateFile(gridKey, username, dir).readText() }.getOrNull()
            ?: return 0UL
        return parseStateCutoff(text)
    }

    /** Writes the deletion cutoff to the state file. Creates the account directory. */
    fun writeStateCutoff(ticks: ULong, gridKey: String, username: String, dir: File = appDir()) {
        runCatching {
            archiveDir(gridKey, username, dir).mkdirs()
            AtomicFiles.writeText(stateFile(gridKey, username, dir), stateXml(ticks))
        }
    }

    /** Applies the stored deletion cutoff to the session's history store (after login, before [loadInto]). */
    fun loadStateInto(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        session.chatHistoryStore.deletedBeforeTicks = readStateCutoff(gridKey, username, dir)
    }
}

/**
 * The shell's per-account transcript-consent setting (the core's
 * `KeepConversationLogTranscripts > 1` gate, U-54): the file carries
 * the key `transcript_consent` under a `# linkpoint-transcript-consent
 * v1` header, mirroring [RecordingConsentStore]'s shape so the core
 * can adopt it verbatim. Default TRUE — a missing or corrupt file
 * never silently opts the user out.
 */
object ChatHistoryConsentStore {
    const val FILE_PREFIX = "transcript-consent-"
    const val FILE_SUFFIX = ".txt"
    const val FORMAT_HEADER = "# linkpoint-transcript-consent v1"
    const val CONSENT_KEY = "transcript_consent"
    const val CONSENT_DEFAULT = true

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    /** Parses one settings-file text into the stored consent; a missing key or an unreadable value reads as the default TRUE. Pure; covered by --selftest. */
    fun parseConsent(text: String): Boolean {
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val eq = trimmed.indexOf('=')
            if (eq < 0) continue
            if (trimmed.substring(0, eq).trim() != CONSENT_KEY) continue
            return when (trimmed.substring(eq + 1).trim().lowercase()) {
                "false" -> false
                "true" -> true
                else -> CONSENT_DEFAULT
            }
        }
        return CONSENT_DEFAULT
    }

    /** Missing or unreadable settings fail safe to the default (consent TRUE). No file is created by a load. */
    fun loadConsent(gridKey: String, username: String, dir: File = appDir()): Boolean {
        val text = runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()
            ?: return CONSENT_DEFAULT
        return parseConsent(text)
    }

    fun saveConsent(consent: Boolean, gridKey: String, username: String, dir: File = appDir()) {
        runCatching {
            AtomicFiles.writeText(settingsFile(gridKey, username, dir),
                "$FORMAT_HEADER\n$CONSENT_KEY=$consent\n",
            )
        }
    }

    /** Applies the stored consent to the session's history store (after login). */
    fun applyTo(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        session.chatHistoryStore.transcriptConsent = loadConsent(gridKey, username, dir)
    }
}
