package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.money.TransactionHistoryEntry
import app.linkpoint.core.money.TransactionHistoryTotals
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/** Direction filter for the local L$ transaction ledger. */
enum class PcLedgerDirectionFilter(val label: String) {
    ALL("All"),
    INCOMING("Incoming"),
    OUTGOING("Outgoing"),
    ;

    override fun toString(): String = label
}

/** Settlement status filter for the local L$ transaction ledger. */
enum class PcLedgerStatusFilter(val label: String) {
    ALL("All"),
    SETTLED("Settled"),
    REFUSED("Refused"),
    ;

    override fun toString(): String = label
}

/**
 * One persisted L$ transaction record in the per-account local archive.
 * Stores both settled and refused entries observed from `session.transactionHistory`
 * so multi-session history survives restarts.
 */
data class PcLedgerRecord(
    val timestampMs: Long,
    val transactionId: String,
    val incoming: Boolean,
    val amountLinden: Int,
    val counterpartyId: String,
    val counterpartyName: String,
    val type: String,
    val success: Boolean,
    val description: String,
    val balanceAfter: Int? = null,
) {
    val directionLabel: String get() = if (incoming) "incoming" else "outgoing"
    val statusLabel: String get() = if (success) "settled" else "refused"
    val signedAmount: Int get() = if (incoming) abs(amountLinden) else -abs(amountLinden)

    /**
     * Deduplication key: prefers `(transactionId, timestampMs)` when a real
     * non-zero transaction UUID is present, and falls back to all identifying
     * fields when the transaction UUID is absent or nil so distinct entries
     * sharing a millisecond timestamp are never collapsed.
     */
    fun dedupKey(): String {
        val cleanTid = transactionId.trim()
        return if (cleanTid.isNotEmpty() && cleanTid != Uuid.ZERO.toString()) {
            "$cleanTid|$timestampMs"
        } else {
            "nil|$timestampMs|$incoming|${abs(amountLinden)}|$counterpartyId|$type|$success|$description"
        }
    }
}

/**
 * Per-account persistent local transaction ledger following the `<grid>_<name>`
 * directory layout of [PcChatLogStore] and crash-safe atomic writes of [AtomicFiles].
 */
class PcTransactionLedgerStore(
    private val rootDir: File,
) {
    private val lock = Any()

    fun fileForAccount(accountKey: String): File {
        val safe = PcChatLogStore.sanitizeKey(accountKey)
        return File(File(rootDir, safe), "transactions.tsv")
    }

    fun loadAll(accountKey: String): List<PcLedgerRecord> = synchronized(lock) {
        val file = fileForAccount(accountKey)
        if (!file.exists()) return emptyList()
        val parsed = runCatching {
            file.useLines(Charsets.UTF_8) { seq ->
                seq.mapNotNull { decodeRecord(it) }.toList()
            }
        }.getOrDefault(emptyList())
        mergeRecords(emptyList(), parsed)
    }

    fun saveAll(accountKey: String, records: List<PcLedgerRecord>): Boolean = synchronized(lock) {
        val normalized = mergeRecords(emptyList(), records)
        val file = fileForAccount(accountKey)
        val content = buildString {
            for (r in normalized) {
                append(encodeRecord(r)).append('\n')
            }
        }
        AtomicFiles.writeText(file, content)
    }

    fun mergeAndSave(accountKey: String, incoming: List<PcLedgerRecord>): List<PcLedgerRecord> = synchronized(lock) {
        val existing = loadAll(accountKey)
        val merged = mergeRecords(existing, incoming)
        saveAll(accountKey, merged)
        merged
    }

    companion object {
        const val MAX_RECORDS = 10_000

        const val CSV_HEADER =
            "timestamp_iso,transaction_id,direction,amount_linden,counterparty_id,counterparty_name,type,status,description"

        private val FORMULA_PREFIXES = charArrayOf('=', '+', '-', '@')

        private val ISO_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).withZone(ZoneOffset.UTC)

        fun fromHistoryEntry(entry: TransactionHistoryEntry, counterpartyName: String?): PcLedgerRecord {
            val resolvedName = counterpartyName?.takeIf { it.isNotBlank() } ?: entry.counterpartId.toString()
            val typeLabel = entry.type?.name ?: "TYPE_${entry.transaction.transactionType}"
            // linkpoint-base TransactionHistoryEntry does not carry transactionId yet;
            // dedupKey() falls back to all identifying fields when transactionId is empty.
            val tidStr = ""
            return PcLedgerRecord(
                timestampMs = entry.atEpochMs,
                transactionId = tidStr,
                incoming = entry.incoming,
                amountLinden = abs(entry.signedAmount),
                counterpartyId = entry.counterpartId.toString(),
                counterpartyName = resolvedName,
                type = typeLabel,
                success = entry.success,
                description = entry.description,
                balanceAfter = entry.balanceAfter,
            )
        }

        /**
         * Merge [existing] and [incoming] records with deduplication by
         * transaction UUID + timestamp, sorted newest-first and capped at [maxRecords].
         * When duplicates collide, the record with a richer counterparty name wins.
         */
        fun mergeRecords(
            existing: List<PcLedgerRecord>,
            incoming: List<PcLedgerRecord>,
            maxRecords: Int = MAX_RECORDS,
        ): List<PcLedgerRecord> {
            val byKey = LinkedHashMap<String, PcLedgerRecord>()
            for (r in existing) {
                byKey[r.dedupKey()] = r
            }
            for (r in incoming) {
                val k = r.dedupKey()
                val prev = byKey[k]
                if (prev == null) {
                    byKey[k] = r
                } else if (prev.counterpartyName == prev.counterpartyId && r.counterpartyName != r.counterpartyId) {
                    byKey[k] = r
                }
            }
            return byKey.values
                .sortedWith(compareByDescending<PcLedgerRecord> { it.timestampMs }.thenBy { it.dedupKey() })
                .take(maxRecords)
        }

        fun filter(
            records: List<PcLedgerRecord>,
            query: String,
            direction: PcLedgerDirectionFilter,
            status: PcLedgerStatusFilter,
        ): List<PcLedgerRecord> {
            val q = query.trim().lowercase(Locale.US)
            return records.filter { r ->
                val dirOk = when (direction) {
                    PcLedgerDirectionFilter.ALL -> true
                    PcLedgerDirectionFilter.INCOMING -> r.incoming
                    PcLedgerDirectionFilter.OUTGOING -> !r.incoming
                }
                val statusOk = when (status) {
                    PcLedgerStatusFilter.ALL -> true
                    PcLedgerStatusFilter.SETTLED -> r.success
                    PcLedgerStatusFilter.REFUSED -> !r.success
                }
                val queryOk = q.isEmpty() ||
                    r.counterpartyName.lowercase(Locale.US).contains(q) ||
                    r.counterpartyId.lowercase(Locale.US).contains(q) ||
                    r.description.lowercase(Locale.US).contains(q) ||
                    r.type.lowercase(Locale.US).contains(q) ||
                    r.transactionId.lowercase(Locale.US).contains(q)
                dirOk && statusOk && queryOk
            }
        }

        /** Earned / spent / count over settled records only. */
        fun totals(records: List<PcLedgerRecord>): TransactionHistoryTotals {
            var earned = 0
            var spent = 0
            var count = 0
            for (r in records) {
                if (!r.success) continue
                count++
                if (r.incoming) earned += abs(r.amountLinden) else spent += abs(r.amountLinden)
            }
            return TransactionHistoryTotals(earned, spent, count)
        }

        fun formatTimestampIso(epochMs: Long): String =
            ISO_UTC_FORMATTER.format(Instant.ofEpochMilli(epochMs))

        /**
         * Neutralize spreadsheet formula prefixes (`=`, `+`, `-`, `@`) in
         * free-text CSV fields by prepending a single quote.
         */
        fun neutralizeFormula(value: String): String {
            val trimmed = value.trimStart(' ', '\t', '\r', '\n')
            return if (trimmed.isNotEmpty() && trimmed[0] in FORMULA_PREFIXES) "'$value" else value
        }

        /** Escape a single field per RFC 4180. */
        fun escapeCsvField(value: String): String {
            val needsQuote = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
            return if (!needsQuote) value else "\"${value.replace("\"", "\"\"")}\""
        }

        /**
         * Format [records] as RFC 4180 CSV with exact header columns and
         * spreadsheet formula-injection neutralization on free-text fields.
         */
        fun formatCsv(records: List<PcLedgerRecord>): String = buildString {
            append(CSV_HEADER).append("\r\n")
            for (r in records) {
                val fields = listOf(
                    formatTimestampIso(r.timestampMs),
                    r.transactionId,
                    r.directionLabel,
                    abs(r.amountLinden).toString(),
                    r.counterpartyId,
                    neutralizeFormula(r.counterpartyName),
                    neutralizeFormula(r.type),
                    r.statusLabel,
                    neutralizeFormula(r.description),
                )
                append(fields.joinToString(",") { escapeCsvField(it) })
                append("\r\n")
            }
        }

        fun formatDisplayLine(r: PcLedgerRecord): String {
            val sign = if (r.incoming) "+" else "−"
            val amt = abs(r.amountLinden)
            val status = if (r.success) "" else " (refused)"
            val desc = r.description.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            val bal = r.balanceAfter?.let { " [bal L\$$it]" }.orEmpty()
            val ts = formatTimestampIso(r.timestampMs)
            return "$ts  $sign L$ $amt — ${r.counterpartyName} (${r.type})$status$desc$bal"
        }

        internal fun encodeRecord(r: PcLedgerRecord): String = listOf(
            r.timestampMs.toString(),
            escapeTsv(r.transactionId),
            if (r.incoming) "1" else "0",
            abs(r.amountLinden).toString(),
            escapeTsv(r.counterpartyId),
            escapeTsv(r.counterpartyName),
            escapeTsv(r.type),
            if (r.success) "1" else "0",
            escapeTsv(r.description),
            r.balanceAfter?.toString().orEmpty(),
        ).joinToString("\t")

        internal fun decodeRecord(line: String): PcLedgerRecord? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 9) return null
            val ts = parts[0].toLongOrNull() ?: return null
            val amount = parts[3].toIntOrNull() ?: return null
            val bal = parts.getOrNull(9)?.takeIf { it.isNotBlank() }?.toIntOrNull()
            return PcLedgerRecord(
                timestampMs = ts,
                transactionId = unescapeTsv(parts[1]),
                incoming = parts[2] == "1",
                amountLinden = abs(amount),
                counterpartyId = unescapeTsv(parts[4]),
                counterpartyName = unescapeTsv(parts[5]),
                type = unescapeTsv(parts[6]),
                success = parts[7] == "1",
                description = unescapeTsv(parts[8]),
                balanceAfter = bal,
            )
        }

        private fun escapeTsv(s: String): String =
            s.replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\r", "\\r")
                .replace("\n", "\\n")

        private fun unescapeTsv(s: String): String {
            if (!s.contains('\\')) return s
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'n' -> sb.append('\n')
                        '\\' -> sb.append('\\')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}

/**
 * Session-scoped coordinator for the persistent per-account L$ ledger.
 * Loads stored history on startup, merges live `session.transactionHistory`
 * entries with deduplication, persists asynchronously via [AtomicFiles],
 * and provides CSV export.
 */
class PcTransactionLedgerHost(
    private val session: ViewerSession,
    private val accountKey: () -> String,
    private val store: PcTransactionLedgerStore = PcTransactionLedgerStore(
        AppDataPaths.file("transaction_logs"),
    ),
) {
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pc-transaction-ledger").apply { isDaemon = true }
    }
    private var cachedRecords: List<PcLedgerRecord> = store.loadAll(accountKey())

    fun accountKeyNow(): String = accountKey()

    fun ledgerFile(): File = store.fileForAccount(accountKey())

    /** Current merged records (stored + current session), newest-first. */
    fun mergedRecords(): List<PcLedgerRecord> = synchronized(lock) { cachedRecords }

    /** Merge current session entries into the persistent ledger and schedule an atomic write. */
    fun syncFromSession(entries: List<TransactionHistoryEntry>): List<PcLedgerRecord> {
        val converted = entries.map { e ->
            PcTransactionLedgerStore.fromHistoryEntry(e, session.nameOf(e.counterpartId))
        }
        val key = accountKey()
        val merged = synchronized(lock) {
            val next = PcTransactionLedgerStore.mergeRecords(cachedRecords, converted)
            val changed = next != cachedRecords
            cachedRecords = next
            if (changed) {
                writer.execute { store.saveAll(key, next) }
            }
            next
        }
        return merged
    }

    /** Totals across all persisted + current-session settled records. */
    fun storedTotals(): TransactionHistoryTotals =
        PcTransactionLedgerStore.totals(mergedRecords())

    /** Totals for the current session only. */
    fun sessionTotals(): TransactionHistoryTotals = session.transactionHistory.totals()

    /** Write [records] as RFC 4180 CSV to [targetFile] atomically. */
    fun exportCsv(records: List<PcLedgerRecord>, targetFile: File): Boolean =
        AtomicFiles.writeText(targetFile, PcTransactionLedgerStore.formatCsv(records))
}
