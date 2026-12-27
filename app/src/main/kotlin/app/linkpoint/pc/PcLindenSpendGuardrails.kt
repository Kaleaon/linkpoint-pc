package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * Enforcement mode when an outgoing L$ payment crosses a configured daily cap
 * or single-payment threshold.
 */
@Serializable
enum class PcSpendGuardrailMode(val label: String) {
    SOFT_WARNING("Soft warning (require explicit confirmation)"),
    HARD_BLOCK("Hard block (prevent sending)"),
    ;

    override fun toString(): String = PcStrings.desktop(label)
}

/**
 * Per-account L$ spend guardrail configuration persisted as JSON under
 * `transaction_logs/<account>/spend_guardrails.json`.
 *
 * - [dailyCapLinden]: cumulative daily outgoing L$ cap (`0` disables; range `0..10_000_000`).
 * - [singlePaymentWarningLinden]: per-payment L$ threshold (`0` disables; range `0..10_000_000`).
 * - [mode]: `SOFT_WARNING` requires explicit confirmation; `HARD_BLOCK` prevents transmission.
 * - [duplicateWindowSeconds]: rapid duplicate detection window in seconds (`0` disables; default `60`, range `0..3_600`).
 */
@Serializable
data class PcLindenSpendGuardrailConfig(
    val dailyCapLinden: Int = 0,
    val singlePaymentWarningLinden: Int = 0,
    val mode: PcSpendGuardrailMode = PcSpendGuardrailMode.SOFT_WARNING,
    val duplicateWindowSeconds: Int = DEFAULT_DUPLICATE_WINDOW_SECONDS,
) {
    val hasDailyCap: Boolean get() = dailyCapLinden > 0
    val hasSinglePaymentThreshold: Boolean get() = singlePaymentWarningLinden > 0
    val hasDuplicateAlert: Boolean get() = duplicateWindowSeconds > 0
    val isConfigured: Boolean get() = hasDailyCap || hasSinglePaymentThreshold || hasDuplicateAlert

    /** Clamp all numeric fields into their supported bounds. */
    fun normalized(): PcLindenSpendGuardrailConfig = copy(
        dailyCapLinden = dailyCapLinden.coerceIn(0, MAX_LINDEN_LIMIT),
        singlePaymentWarningLinden = singlePaymentWarningLinden.coerceIn(0, MAX_LINDEN_LIMIT),
        duplicateWindowSeconds = duplicateWindowSeconds.coerceIn(0, MAX_DUPLICATE_WINDOW_SECONDS),
    )

    companion object {
        const val MAX_LINDEN_LIMIT = 10_000_000
        const val MAX_DUPLICATE_WINDOW_SECONDS = 3_600
        const val DEFAULT_DUPLICATE_WINDOW_SECONDS = 60

        val DEFAULT = PcLindenSpendGuardrailConfig()
    }
}

/**
 * Normalized non-failed outgoing L$ transfer used for daily spend totals and
 * rapid duplicate-payment detection.
 */
data class PcSpendOutflowRecord(
    val timestampMs: Long,
    val targetId: Uuid?,
    val targetName: String,
    val amountLinden: Int,
)

/**
 * Details of a recent non-failed outgoing payment matching the proposed
 * recipient and amount within [PcLindenSpendGuardrailConfig.duplicateWindowSeconds].
 */
data class PcRecentDuplicatePayment(
    val amountLinden: Int,
    val targetName: String,
    val timestampMs: Long,
    val secondsAgo: Long,
)

/**
 * Full guardrail evaluation for a proposed outgoing L$ payment or land purchase.
 */
data class PcSpendGuardrailEvaluation(
    val proposedAmountLinden: Int,
    val todaySpentLinden: Int,
    val projectedDailyTotalLinden: Int,
    val exceedsDailyCap: Boolean,
    val exceedsSinglePaymentThreshold: Boolean,
    val recentDuplicate: PcRecentDuplicatePayment?,
    val config: PcLindenSpendGuardrailConfig,
) {
    val limitTriggered: Boolean get() = exceedsDailyCap || exceedsSinglePaymentThreshold

    val isHardBlocked: Boolean
        get() = limitTriggered && config.mode == PcSpendGuardrailMode.HARD_BLOCK

    val requiresExplicitConfirmation: Boolean
        get() = !isHardBlocked && (limitTriggered || recentDuplicate != null)

    val hasAlert: Boolean
        get() = isHardBlocked || requiresExplicitConfirmation

    fun canProceed(explicitlyConfirmed: Boolean): Boolean =
        !isHardBlocked && (!requiresExplicitConfirmation || explicitlyConfirmed)
}

/**
 * Pure, deterministic evaluator for desktop L$ spend guardrails.
 *
 * Combines settled outgoing ledger entries ([PcLedgerRecord]) and unconfirmed
 * session payment notices ([PcPaymentNotice]) without double-counting once a
 * payment settles via `MoneyBalanceReply`.
 */
object PcLindenSpendGuardrailEvaluator {
    private const val SETTLEMENT_LOOKBACK_MS = 5_000L
    private const val SETTLEMENT_MATCH_WINDOW_MS = 120_000L

    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

    /**
     * Merge persisted/session [ledgerRecords] and in-memory [paymentNotices]
     * into non-failed outgoing [PcSpendOutflowRecord] entries without
     * double-counting notices whose `MoneyBalanceReply` has already landed in
     * the ledger (whether settled or refused).
     */
    fun mergeOutflows(
        ledgerRecords: List<PcLedgerRecord>,
        paymentNotices: List<PcPaymentNotice>,
    ): List<PcSpendOutflowRecord> {
        val outgoingLedger = ledgerRecords.filter { !it.incoming && abs(it.amountLinden) > 0 }
        val outflows = ArrayList<PcSpendOutflowRecord>(outgoingLedger.size + paymentNotices.size)
        for (record in outgoingLedger) {
            if (!record.success) continue
            outflows.add(
                PcSpendOutflowRecord(
                    timestampMs = record.timestampMs,
                    targetId = parseNonZeroUuid(record.counterpartyId),
                    targetName = record.counterpartyName.trim(),
                    amountLinden = abs(record.amountLinden),
                ),
            )
        }

        val matchedLedgerIndices = HashSet<Int>()
        for (notice in paymentNotices) {
            if (notice.direction != PcPaymentDirection.OUTGOING) continue
            if (notice.status == PcPaymentStatus.FAILED) continue
            if (notice.amount <= 0) continue

            val matchedIndex = findMatchingLedgerIndex(notice, outgoingLedger, matchedLedgerIndices)
            if (matchedIndex >= 0) {
                matchedLedgerIndices.add(matchedIndex)
                continue
            }

            outflows.add(
                PcSpendOutflowRecord(
                    timestampMs = notice.timestampMs,
                    targetId = notice.targetId?.takeIf { it != Uuid.ZERO },
                    targetName = notice.targetName.trim(),
                    amountLinden = notice.amount,
                ),
            )
        }

        return outflows.sortedByDescending { it.timestampMs }
    }

    private fun findMatchingLedgerIndex(
        notice: PcPaymentNotice,
        outgoingLedger: List<PcLedgerRecord>,
        alreadyMatched: Set<Int>,
    ): Int {
        val noticeUuid = notice.targetId?.takeIf { it != Uuid.ZERO }
        val noticeName = normalizeRecipientName(notice.targetName)
        val minTs = notice.timestampMs - SETTLEMENT_LOOKBACK_MS
        val maxTs = notice.timestampMs + SETTLEMENT_MATCH_WINDOW_MS

        var bestIndex = -1
        var bestDelta = Long.MAX_VALUE
        for (i in outgoingLedger.indices) {
            if (i in alreadyMatched) continue
            val record = outgoingLedger[i]
            if (abs(record.amountLinden) != notice.amount) continue
            if (record.timestampMs < minTs || record.timestampMs > maxTs) continue

            val recordUuid = parseNonZeroUuid(record.counterpartyId)
            val recipientMatches = recipientsMatch(
                leftId = noticeUuid,
                leftName = noticeName,
                rightId = recordUuid,
                rightName = normalizeRecipientName(record.counterpartyName),
            )
            if (!recipientMatches) continue

            val delta = abs(record.timestampMs - notice.timestampMs)
            if (delta < bestDelta) {
                bestDelta = delta
                bestIndex = i
            }
        }
        return bestIndex
    }

    /**
     * Sum all outgoing L$ outflows occurring on the same local calendar date as
     * [nowMs] in [zoneId].
     */
    fun todayOutflowTotalLinden(
        outflows: List<PcSpendOutflowRecord>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        var total = 0L
        for (item in outflows) {
            if (item.amountLinden <= 0) continue
            val itemDate = Instant.ofEpochMilli(item.timestampMs).atZone(zoneId).toLocalDate()
            if (itemDate == today) {
                total += item.amountLinden.toLong()
            }
        }
        return total.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Find the most recent outgoing payment matching [proposedAmountLinden] and
     * recipient ([targetId] first, falling back to case-insensitive [targetName]
     * when UUID is absent) within [windowSeconds] prior to [nowMs].
     */
    fun findRecentDuplicate(
        outflows: List<PcSpendOutflowRecord>,
        proposedAmountLinden: Int,
        targetId: Uuid?,
        targetName: String,
        windowSeconds: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): PcRecentDuplicatePayment? {
        if (proposedAmountLinden <= 0 || windowSeconds <= 0) return null
        val windowMs = windowSeconds.toLong() * 1_000L
        val cleanTargetId = targetId?.takeIf { it != Uuid.ZERO }
        val cleanTargetName = normalizeRecipientName(targetName)

        var newest: PcSpendOutflowRecord? = null
        for (item in outflows) {
            if (item.amountLinden != proposedAmountLinden) continue
            val elapsedMs = nowMs - item.timestampMs
            if (elapsedMs < 0L || elapsedMs > windowMs) continue
            val matches = recipientsMatch(
                leftId = cleanTargetId,
                leftName = cleanTargetName,
                rightId = item.targetId?.takeIf { it != Uuid.ZERO },
                rightName = normalizeRecipientName(item.targetName),
            )
            if (!matches) continue
            if (newest == null || item.timestampMs > newest.timestampMs) {
                newest = item
            }
        }

        val hit = newest ?: return null
        val secondsAgo = ((nowMs - hit.timestampMs) / 1_000L).coerceAtLeast(0L)
        return PcRecentDuplicatePayment(
            amountLinden = hit.amountLinden,
            targetName = hit.targetName.ifBlank { targetName.ifBlank { "—" } },
            timestampMs = hit.timestampMs,
            secondsAgo = secondsAgo,
        )
    }

    /** Evaluate a proposed payment against [config] and merged [ledgerRecords]/[paymentNotices]. */
    fun evaluate(
        config: PcLindenSpendGuardrailConfig,
        proposedAmountLinden: Int,
        targetId: Uuid?,
        targetName: String,
        ledgerRecords: List<PcLedgerRecord>,
        paymentNotices: List<PcPaymentNotice>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): PcSpendGuardrailEvaluation {
        val normalized = config.normalized()
        val outflows = mergeOutflows(ledgerRecords, paymentNotices)
        val todaySpent = todayOutflowTotalLinden(outflows, nowMs, zoneId)
        val safeProposed = proposedAmountLinden.coerceAtLeast(0)
        val projectedLong = todaySpent.toLong() + safeProposed.toLong()
        val projectedInt = projectedLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val exceedsDaily = normalized.hasDailyCap && safeProposed > 0 && projectedLong > normalized.dailyCapLinden.toLong()
        val exceedsSingle = normalized.hasSinglePaymentThreshold && safeProposed > normalized.singlePaymentWarningLinden
        val duplicate = findRecentDuplicate(
            outflows = outflows,
            proposedAmountLinden = safeProposed,
            targetId = targetId,
            targetName = targetName,
            windowSeconds = normalized.duplicateWindowSeconds,
            nowMs = nowMs,
        )
        return PcSpendGuardrailEvaluation(
            proposedAmountLinden = safeProposed,
            todaySpentLinden = todaySpent,
            projectedDailyTotalLinden = projectedInt,
            exceedsDailyCap = exceedsDaily,
            exceedsSinglePaymentThreshold = exceedsSingle,
            recentDuplicate = duplicate,
            config = normalized,
        )
    }

    /** Format a concise local clock time (`HH:mm:ss`) for duplicate payment banners. */
    fun formatLocalTime(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        LOCAL_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))

    /** Build human-readable reason lines for [evaluation]. */
    fun reasonLines(
        evaluation: PcSpendGuardrailEvaluation,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<String> {
        val lines = ArrayList<String>(3)
        if (evaluation.exceedsDailyCap) {
            lines.add(
                PcStrings.desktopFmt(
                    "Daily cap exceeded: today's spend is L$ {0}, and this L$ {1} payment raises today's total to L$ {2} (cap L$ {3}).",
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.todaySpentLinden),
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.proposedAmountLinden),
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.projectedDailyTotalLinden),
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.config.dailyCapLinden),
                ),
            )
        }
        if (evaluation.exceedsSinglePaymentThreshold) {
            lines.add(
                PcStrings.desktopFmt(
                    "Single-payment threshold exceeded: L$ {0} is above your L$ {1} single-payment limit.",
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.proposedAmountLinden),
                    PcLandCommerceDefaults.formatWholeNumber(evaluation.config.singlePaymentWarningLinden),
                ),
            )
        }
        evaluation.recentDuplicate?.let { dup ->
            val timeStr = formatLocalTime(dup.timestampMs, zoneId)
            lines.add(
                PcStrings.desktopFmt(
                    "Possible duplicate payment: you already sent L$ {0} to {1} {2}s ago (at {3}).",
                    PcLandCommerceDefaults.formatWholeNumber(dup.amountLinden),
                    dup.targetName,
                    dup.secondsAgo,
                    timeStr,
                ),
            )
        }
        return lines
    }

    /** Short single-line summary for hard-block rejection status messages. */
    fun hardBlockMessage(evaluation: PcSpendGuardrailEvaluation): String {
        val reasons = reasonLines(evaluation)
        return if (reasons.isNotEmpty()) {
            PcStrings.desktopFmt("Blocked by spend guardrails: {0}", reasons.joinToString(" "))
        } else {
            PcStrings.desktop("Blocked by spend guardrails (Hard block mode).")
        }
    }

    private fun parseNonZeroUuid(raw: String?): Uuid? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = Uuid.parse(trimmed) ?: return null
        return parsed.takeIf { it != Uuid.ZERO }
    }

    private fun normalizeRecipientName(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed == "—") "" else trimmed.lowercase(Locale.US)
    }

    private fun recipientsMatch(
        leftId: Uuid?,
        leftName: String,
        rightId: Uuid?,
        rightName: String,
    ): Boolean {
        if (leftId != null && rightId != null) {
            return leftId == rightId
        }
        return leftName.isNotEmpty() && rightName.isNotEmpty() && leftName == rightName
    }
}

/**
 * Per-account JSON persistence for [PcLindenSpendGuardrailConfig] under the
 * existing `transaction_logs/<sanitized_account_key>/` directory, written
 * crash-safely via [AtomicFiles.writeText].
 */
class PcSpendGuardrailStore(
    private val rootDir: File = AppDataPaths.file("transaction_logs"),
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun fileForAccount(accountKey: String): File {
        val safe = PcChatLogStore.sanitizeKey(accountKey)
        return File(File(rootDir, safe), CONFIG_FILE_NAME)
    }

    fun load(accountKey: String): PcLindenSpendGuardrailConfig = synchronized(lock) {
        val file = fileForAccount(accountKey)
        if (!file.exists()) return PcLindenSpendGuardrailConfig.DEFAULT
        runCatching {
            val raw = file.readText(Charsets.UTF_8)
            json.decodeFromString<PcLindenSpendGuardrailConfig>(raw).normalized()
        }.getOrDefault(PcLindenSpendGuardrailConfig.DEFAULT)
    }

    fun save(accountKey: String, config: PcLindenSpendGuardrailConfig): Boolean = synchronized(lock) {
        val normalized = config.normalized()
        val file = fileForAccount(accountKey)
        val encoded = json.encodeToString(normalized)
        AtomicFiles.writeText(file, encoded)
    }

    companion object {
        const val CONFIG_FILE_NAME = "spend_guardrails.json"
    }
}

/**
 * Session-scoped coordinator binding the active account's spend guardrail
 * config, local transaction ledger, and in-memory payment notices.
 */
class PcSpendGuardrailHost(
    private val accountKey: () -> String,
    private val ledgerRecordsProvider: () -> List<PcLedgerRecord>,
    private val paymentNoticesProvider: () -> List<PcPaymentNotice>,
    private val store: PcSpendGuardrailStore = PcSpendGuardrailStore(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    constructor(
        session: ViewerSession,
        accountKey: () -> String,
        ledgerHost: PcTransactionLedgerHost?,
        noticeLog: PcPaymentNoticeLog,
        store: PcSpendGuardrailStore = PcSpendGuardrailStore(),
    ) : this(
        accountKey = accountKey,
        ledgerRecordsProvider = {
            val sessionEntries = session.transactionHistory.entries.value
            if (ledgerHost != null) {
                ledgerHost.syncFromSession(sessionEntries)
            } else {
                sessionEntries.map { entry ->
                    PcTransactionLedgerStore.fromHistoryEntry(entry, session.nameOf(entry.counterpartId))
                }
            }
        },
        paymentNoticesProvider = { noticeLog.snapshot() },
        store = store,
    )

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var cachedKey: String = accountKey()
    private var cachedConfig: PcLindenSpendGuardrailConfig = store.load(cachedKey)

    fun accountKeyNow(): String = accountKey()

    fun configFile(): File = store.fileForAccount(accountKey())

    fun config(): PcLindenSpendGuardrailConfig = synchronized(lock) {
        val key = accountKey()
        if (key != cachedKey) {
            cachedKey = key
            cachedConfig = store.load(key)
        }
        cachedConfig
    }

    fun updateConfig(next: PcLindenSpendGuardrailConfig): Boolean {
        val normalized = next.normalized()
        val key = accountKey()
        val saved = store.save(key, normalized)
        synchronized(lock) {
            cachedKey = key
            cachedConfig = normalized
        }
        notifyListeners()
        return saved
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            runCatching { listener() }
        }
    }

    fun todaySpentLinden(
        nowMs: Long = clockMs(),
        zoneId: ZoneId = zoneIdProvider(),
    ): Int {
        val outflows = PcLindenSpendGuardrailEvaluator.mergeOutflows(
            ledgerRecords = ledgerRecordsProvider(),
            paymentNotices = paymentNoticesProvider(),
        )
        return PcLindenSpendGuardrailEvaluator.todayOutflowTotalLinden(outflows, nowMs, zoneId)
    }

    fun evaluate(
        proposedAmountLinden: Int,
        targetId: Uuid?,
        targetName: String,
        nowMs: Long = clockMs(),
        zoneId: ZoneId = zoneIdProvider(),
    ): PcSpendGuardrailEvaluation = PcLindenSpendGuardrailEvaluator.evaluate(
        config = config(),
        proposedAmountLinden = proposedAmountLinden,
        targetId = targetId,
        targetName = targetName,
        ledgerRecords = ledgerRecordsProvider(),
        paymentNotices = paymentNoticesProvider(),
        nowMs = nowMs,
        zoneId = zoneId,
    )

    fun summaryLine(
        nowMs: Long = clockMs(),
        zoneId: ZoneId = zoneIdProvider(),
    ): String {
        val cfg = config()
        val spent = PcLandCommerceDefaults.formatWholeNumber(todaySpentLinden(nowMs, zoneId))
        val modeShort = if (cfg.mode == PcSpendGuardrailMode.HARD_BLOCK) {
            PcStrings.desktop("Hard block")
        } else {
            PcStrings.desktop("Soft warning")
        }
        val capPart = if (cfg.hasDailyCap) {
            PcStrings.desktopFmt(
                "Today's spend: L$ {0} / L$ {1} daily cap ({2})",
                spent,
                PcLandCommerceDefaults.formatWholeNumber(cfg.dailyCapLinden),
                modeShort,
            )
        } else {
            PcStrings.desktopFmt("Today's spend: L$ {0} (no daily cap)", spent)
        }
        val extras = ArrayList<String>(2)
        if (cfg.hasSinglePaymentThreshold) {
            extras.add(
                PcStrings.desktopFmt(
                    "Single limit: L$ {0}",
                    PcLandCommerceDefaults.formatWholeNumber(cfg.singlePaymentWarningLinden),
                ),
            )
        }
        if (cfg.hasDuplicateAlert) {
            extras.add(PcStrings.desktopFmt("Duplicate alert: {0}s", cfg.duplicateWindowSeconds))
        }
        return if (extras.isEmpty()) capPart else "$capPart  ·  ${extras.joinToString("  ·  ")}"
    }
}
