package app.linkpoint.pc

import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportJson
import app.linkpoint.core.diagnostics.BugReportKind
import app.linkpoint.core.diagnostics.DiagnosticsReporter
import app.linkpoint.core.diagnostics.LpLog
import app.linkpoint.core.diagnostics.ReportRedactor
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Automated bug / log reporting for the Windows bridge (Joe's order,
 * Dec 1, 2026 — spec: bug-reporting-spec.md in the Android goal's
 * hidden_files; shared core `app.linkpoint.core.diagnostics` in
 * linkpoint-base remote main f251ca87).
 *
 * The bridge's half of the spec:
 * 1. The platform uncaught-exception handler, installed at startup
 *    (after [AppLog.install], so this handler chains to AppLog's —
 *    the crash is still written to linkpoint-pc.log too). The handler
 *    calls [capture] synchronously, persists the queue, then chains.
 * 2. The pending queue persisted as one `<id>.json` per report in
 *    `bug-reports/` beside the app, written on capture and reloaded
 *    at launch — a crashed run's reports go out first at the next
 *    launch. Files are pruned only once their report has actually
 *    been sent (2xx), so a failed flush never loses a report.
 * 3. Flush on a background thread after any capture, at launch, and
 *    after login — never blocking the crash path past the file write.
 * 4. The buffer is fed two ways: [AppLog] routes every line through
 *    [LpLog], and [attachLogFileTail] folds the tail of
 *    linkpoint-pc.log into the buffer at capture time (the Nov 30
 *    lesson: render errors must reach the log, and the log must reach
 *    Tinker — the file tail covers lines older than the buffer's
 *    300-line window).
 * 5. Settings: "Send bug reports to Tinker automatically" (default
 *    ON) + an endpoint override field, both in [AppConfig]; a
 *    "Send bug report now" button (MANUAL kind, optional user note)
 *    in the session window header and the Settings tab.
 *
 * Transport status (Dec 1, 2026): the Vercel ingest endpoint is NOT
 * deployed yet (team-scope blocked, awaiting Joe), so until it is
 * live every flush fails and reports stay queued on-device — capture
 * and queue work from day one, delivery starts the day the endpoint
 * deploys. NOTHING here claims a live delivery leg. No secrets ever
 * ship: the endpoint is a bare URL, and the core redactor strips
 * credentials / session keys before a report is queued.
 *
 * The WinUI 3 C++ SEH / vectored handler is a translation spec only
 * (winui/mirror64-windows-followup.md) — this file is the JVM bridge
 * leg, and it is UNVERIFIED-ON-WINDOWS until Joe runs it.
 *
 * Mirror cycle 73 (Dec 2, 2026) verified this surface against the
 * Studio landing's `AutoBugReporter` / `BugReportModels`
 * (remote main cb2c91d2, blobs b25450bf / 5223db02) and added the two
 * bridge-safe pieces: [recordBreadcrumb] (Android's breadcrumb ring,
 * in the bridge's log-tail form) and [pendingCrashCount] (the
 * bridge's form of Android's pending-crash prompt). The Android
 * tree's diagnostics model DIVERGES from the staged base package
 * (see winui/mirror73-windows-followup.md): it carries its own
 * richer `BugReport` schema (severity taxonomy, fingerprint dedup,
 * breadcrumbs, material records, status lifecycle) in its own
 * `core/diagnostics/` instead of the base schema v1 — the bridge
 * does NOT re-implement that model here; reconciling the two
 * schemas is a base follow-up, not a second bridge implementation.
 *
 * Mirror cycle 84 (Dec 2, 2026) adds the PR #20 post-crash popup
 * half: the durable unacknowledged-crash marker file, the
 * pending-crash selection, dismiss/sent side-state in [AppConfig]
 * (the base schema v1 has no reviewed/status fields), and the
 * GitHub Send flow through [PcGitHubBugReportBuilder] — see
 * docs/BUG-REPORTING-WINDOWS.md ("Post-crash popup (PR #20, cycle
 * 84)"). The collector path is unchanged: dismissal is popup state
 * only, never a delete, never a flush stop (trap T84-3).
 *
 * Every function here is failure-proof: a reporting problem must
 * never become an app problem.
 */
object BugReports {
    @Volatile
    private var customReportsDir: File? = null

    /** The on-disk queue. Tests point this at a temp dir; the app uses [AppDataPaths]. */
    var reportsDir: File
        get() = customReportsDir ?: AppDataPaths.file("bug-reports")
        set(value) {
            customReportsDir = if (value == AppDataPaths.file("bug-reports")) null else value
        }

    /** Maximum number of queued report JSON files retained on disk (<= 0 disables count cap). */
    @Volatile
    var maxFiles: Int = 50

    /** Maximum total byte size of queued report JSON files retained on disk (<= 0 disables byte cap). */
    @Volatile
    var maxTotalBytes: Long = 5L * 1024L * 1024L

    /** Maximum age in milliseconds for queued report JSON files retained on disk (<= 0 disables age cap). */
    @Volatile
    var maxAgeMs: Long = 30L * 24L * 60L * 60L * 1000L

    private val retentionLock = Any()
    private val evictedIds: LinkedHashSet<String> = LinkedHashSet()

    /**
     * Where the popup's acknowledged/sent id sets live (mirror cycle
     * 84). The default reads/writes the real properties file; tests
     * replace it with an in-memory store so no SelfTest ever touches
     * the user's settings. The store is always loaded FRESH before a
     * mutation (never a cached copy) so a concurrent save — e.g. the
     * self-update throttle stamp at login-window show — is not
     * clobbered by a dismiss.
     */
    interface PromptConfigStore {
        fun load(): AppConfig
        fun save(config: AppConfig): Boolean
    }

    private object FilePromptConfigStore : PromptConfigStore {
        override fun load(): AppConfig = AppConfig.load()
        override fun save(config: AppConfig): Boolean = config.save()
    }

    @Volatile
    var promptConfigStore: PromptConfigStore = FilePromptConfigStore

    /**
     * Opens a URL in the system browser (mirror cycle 84, GitHub
     * Send flow). Returns true when the browser launched. Tests
     * replace it with a stub that records the URL and returns true —
     * no real browser ever opens from a SelfTest.
     */
    @Volatile
    var urlOpener: (String) -> Boolean = { url -> openInBrowser(url) }

    /** Writes text to the system clipboard (tests replace it with a capture). */
    @Volatile
    var clipboardWriter: (String) -> Unit = { text -> copyTextToClipboard(text) }

    /** Copy [text] to the clipboard through [clipboardWriter]. Never throws. */
    fun copyToClipboard(text: String) {
        runCatching { clipboardWriter(text) }
    }

    @Volatile
    var installed: Boolean = false
        private set

    private var reporter: DiagnosticsReporter? = null

    /** The "Send bug reports automatically" toggle (default ON). OFF still captures + queues — it only stops the send. */
    @Volatile
    private var sendEnabled: Boolean = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The endpoint in force: the user's override, or the core default when the field is blank. */
    fun endpointFor(config: AppConfig): String =
        config.bugReportEndpoint.trim().ifEmpty { DiagnosticsReporter.DEFAULT_ENDPOINT }

    /** (Re)build the reporter from the stored settings — call after Apply, and at startup via [install]. */
    fun configure(http: Http, config: AppConfig) {
        sendEnabled = config.bugReportsOn
        synchronized(retentionLock) { evictedIds.clear() }
        reporter = DiagnosticsReporter(
            http = http,
            endpoint = endpointFor(config),
            platform = "windows",
            appVersion = LINKPOINT_PC_VERSION,
        )
    }

    /** Install the uncaught-exception handler, reload the on-disk queue, and flush on a background thread. */
    fun install(http: Http, config: AppConfig) {
        configure(http, config)
        restorePendingFromDisk()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val id = runCatching {
                capture(BugReportKind.CRASH, "Uncaught exception on thread '${thread.name}'", error)
            }.getOrNull()
            // The crash-path marker (mirror cycle 84, M1): written
            // synchronously and fsync'd BEFORE chaining to the
            // previous handler, so the next launch's popup can find
            // this crash even if the process dies right after. The
            // write must not throw — a failed marker write must never
            // break the chain (trap T84-5).
            if (id != null) runCatching { writeUnacknowledgedCrashMarker(id) }
            // Keep whatever behaviour was there before (AppLog's
            // handler writes the crash to linkpoint-pc.log).
            runCatching { previous?.uncaughtException(thread, error) }
        }
        installed = true
        recordBreadcrumb("lifecycle", "BugReports installed (Linkpoint PC $LINKPOINT_PC_VERSION)")
        flushAsync()
    }

    /** Shell/session-supplied context (grid, region, avatar name). Redacted at capture; never credentials. */
    fun setContext(key: String, value: String) {
        runCatching { reporter?.setContext(key, PcCapUrlScrub(value)) }
    }

    fun setSessionContext(gridKey: String, avatarName: String) {
        setContext("grid", gridKey)
        setContext("avatar", avatarName)
    }

    fun pendingCount(): Int = reporter?.pendingCount ?: 0

    /**
     * Record one structured breadcrumb (mirror cycle 73, Android
     * `AutoBugReporter.recordBreadcrumb`): a sanitized, 240-char
     * capped `[category] message` line in the [LpLog] buffer, so it
     * ships in the next report's log tail — the bridge's form of
     * Android's 60-entry breadcrumb ring (the buffer holds 300
     * lines, a report carries its last 200). The line goes to the
     * buffer only, not the log file, the way Android's breadcrumbs
     * live in the report, not logcat. Never throws.
     */
    fun recordBreadcrumb(category: String, message: String) {
        runCatching {
            LpLog.buffer.add(ReportRedactor.redact("[$category] $message").take(240))
        }
    }

    /**
     * How many queued reports are CRASH kind (mirror cycle 73, the
     * bridge's form of Android's `pendingCrashPrompt`): the count of
     * un-sent fatal crashes, including ones restored from a previous
     * run's on-disk queue at [install] time — the "a previous run
     * crashed" signal the shell can surface at startup. The base
     * schema has no reviewed flag, so "pending" here means queued,
     * not unreviewed; a crash that was sent (or whose file was
     * pruned after a 2xx) leaves the count.
     */
    fun pendingCrashCount(): Int {
        val r = reporter ?: return 0
        return r.pendingJson().count { text ->
            runCatching { BugReportJson.decode(text).kind == BugReportKind.CRASH }.getOrDefault(false)
        }
    }

    /** The reporter in force, for tests only (endpoint / platform / version pins). */
    internal fun reporterForTest(): DiagnosticsReporter? = reporter

    // ---- Post-crash popup state (mirror cycle 84, PR #20) ----

    /** The M1 marker file: one line, the unacknowledged crash id. Written atomically + fsync'd by [AtomicFiles]. */
    fun unacknowledgedCrashMarkerFile(): File = File(reportsDir, "unacknowledged-crash-id.txt")

    /** Write the M1 marker synchronously (crash path). True when the file holds [id]. */
    fun writeUnacknowledgedCrashMarker(id: String): Boolean =
        runCatching { AtomicFiles.writeText(unacknowledgedCrashMarkerFile(), id) }.getOrDefault(false)

    /** The id the M1 marker names, or null when there is no marker. */
    fun readUnacknowledgedCrashId(): String? = runCatching {
        unacknowledgedCrashMarkerFile().takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** Delete the M1 marker (dismiss / send / reopen-supersede). Never throws. */
    fun clearUnacknowledgedCrashMarker() {
        runCatching { unacknowledgedCrashMarkerFile().takeIf { it.isFile }?.delete() }
    }

    /** The ids the user has acknowledged ("Not now" / any close path), from the prompt store. */
    fun promptAcknowledgedIds(): Set<String> =
        runCatching { promptConfigStore.load().bugPromptAcknowledgedIds }.getOrDefault(emptySet())

    /** The ids already sent to GitHub, from the prompt store. */
    fun promptGitHubSentIds(): Set<String> =
        runCatching { promptConfigStore.load().bugGitHubSentIds }.getOrDefault(emptySet())

    /** The queued CRASH-kind report ids (acknowledged or not). */
    private fun pendingCrashIds(): Set<String> {
        val r = reporter ?: return emptySet()
        return r.pendingJson()
            .mapNotNull { runCatching { BugReportJson.decode(it) }.getOrNull() }
            .filter { it.kind == BugReportKind.CRASH }
            .map { it.id }.toSet()
    }

    /**
     * The crash the login window should offer to report (mirror cycle
     * 84, M2): the report the M1 marker names when it names a queued,
     * unacknowledged CRASH-kind report, else the newest queued
     * CRASH-kind report that is not acknowledged and not GitHub-sent.
     * Null when there is none. The base schema has no reviewed flag,
     * so "unacknowledged" is read from the [AppConfig] side-state.
     */
    fun pendingCrashReport(): BugReport? {
        val r = reporter ?: return null
        val acknowledged = promptAcknowledgedIds()
        val sent = promptGitHubSentIds()
        val crashes = r.pendingJson()
            .mapNotNull { runCatching { BugReportJson.decode(it) }.getOrNull() }
            .filter { it.kind == BugReportKind.CRASH && it.id !in acknowledged && it.id !in sent }
        if (crashes.isEmpty()) return null
        val markerId = readUnacknowledgedCrashId()
        val preferred = markerId?.let { id -> crashes.firstOrNull { it.id == id } }
        return preferred ?: crashes.maxByOrNull { it.epochMs }
    }

    /**
     * Acknowledge a crash prompt (mirror cycle 84, M3): [reportId]
     * joins the acknowledged set, or — with no id, the trunk
     * behaviour — every pending crash id does. The M1 marker is
     * cleared when it names the dismissed crash (or when dismissing
     * all). Dismissal is popup state ONLY: it must NOT delete the
     * `bug-reports/<id>.json` file and must NOT stop the collector
     * flush for that report (trap T84-3) — the user said "don't
     * bother me", not "don't tell Tinker".
     */
    fun dismissCrashPrompt(reportId: String? = null) {
        val ids = if (reportId != null) setOf(reportId) else pendingCrashIds()
        if (ids.isEmpty()) return
        updatePromptState { config ->
            config.copy(
                bugPromptAcknowledgedIds = (config.bugPromptAcknowledgedIds + ids).toList().takeLast(50).toSet(),
            )
        }
        val markerId = readUnacknowledgedCrashId()
        if (reportId == null || markerId == reportId) clearUnacknowledgedCrashMarker()
    }

    /**
     * Re-open a dismissed crash prompt (mirror cycle 84, M3 — wired
     * for the C5 diagnostics panel future; uncalled until C5): the id
     * leaves the acknowledged set and the M1 marker is re-written, so
     * the next launch offers it again.
     */
    fun reopenCrashPrompt(reportId: String) {
        updatePromptState { config ->
            config.copy(bugPromptAcknowledgedIds = config.bugPromptAcknowledgedIds - reportId)
        }
        runCatching { writeUnacknowledgedCrashMarker(reportId) }
    }

    /**
     * The GitHub Send flow (mirror cycle 84, M6): build the payload,
     * copy the FULL Markdown to the clipboard (truncated or not),
     * open the pre-filled issue URL in the system browser. On a
     * successful launch the report is marked SENT (both sets) and
     * every OTHER currently-pending crash id is acknowledged only
     * (trunk rule, trap T84-9 — they were not sent, so they must not
     * read as sent, and they must not prompt again either). The M1
     * marker is cleared. On a failed launch nothing is marked — the
     * dialog shows the URL with a Copy button instead. Returns the
     * payload + whether the browser launched, or null when the
     * payload could not be built.
     */
    fun sendCrashReportToGitHub(
        report: BugReport,
        notes: String = "",
        themeLabel: String = "",
    ): PcGitHubSendResult? {
        val payload = runCatching {
            PcGitHubBugReportBuilder.build(report, notes, themeLabel = themeLabel)
        }.getOrNull() ?: return null
        copyToClipboard(payload.fullMarkdown)
        val launched = runCatching { urlOpener(payload.issueUrl) }.getOrDefault(false)
        if (launched) {
            val others = pendingCrashIds() - report.id
            updatePromptState { config ->
                config.copy(
                    bugGitHubSentIds = (config.bugGitHubSentIds + report.id).toList().takeLast(50).toSet(),
                    bugPromptAcknowledgedIds =
                        (config.bugPromptAcknowledgedIds + report.id + others).toList().takeLast(50).toSet(),
                )
            }
            clearUnacknowledgedCrashMarker()
        }
        return PcGitHubSendResult(payload, launched)
    }

    /**
     * The manual GitHub report (mirror cycle 84, M7): capture a
     * MANUAL-kind report, then send it through the GitHub flow. A
     * blank summary becomes "Bug report from Linkpoint PC v<version>".
     * Returns the send result, or null when the capture failed.
     */
    fun createAndSendManualBugReportToGitHub(
        summary: String,
        notes: String,
        themeLabel: String = "",
    ): PcGitHubSendResult? {
        val title = summary.trim().takeIf { it.isNotEmpty() }
            ?: "Bug report from Linkpoint PC v$LINKPOINT_PC_VERSION"
        val id = capture(BugReportKind.MANUAL, title, detail = notes.trim().takeIf { it.isNotEmpty() })
            ?: return null
        val report = reporter?.pendingJson()
            ?.mapNotNull { runCatching { BugReportJson.decode(it) }.getOrNull() }
            ?.firstOrNull { it.id == id } ?: return null
        return sendCrashReportToGitHub(report, notes, themeLabel)
    }

    /** Load the prompt store fresh, apply [mutate], save. Never throws; a failed save keeps the old sets. */
    private fun updatePromptState(mutate: (AppConfig) -> AppConfig) {
        runCatching {
            val current = promptConfigStore.load()
            promptConfigStore.save(mutate(current))
        }
    }

    /**
     * Capture a report NOW and queue it. Synchronous and non-suspending
     * (safe on a crash path): folds the log-file tail into the buffer,
     * builds + redacts the report, persists the queue, then flushes on
     * a background thread when sending is enabled. Returns the report
     * id, or null when reporting is not configured / a step failed.
     */
    fun capture(
        kind: BugReportKind,
        title: String,
        throwable: Throwable? = null,
        detail: String? = null,
    ): String? {
        val r = reporter ?: return null
        return runCatching {
            attachLogFileTail()
            // Bridge-local stopgap (mirror cycle 84, M8): the strings
            // the bridge itself passes are scrubbed through the full
            // GitHub sanitizer before they reach the core, so a bare
            // capability URL the bridge writes never reaches the
            // on-disk queue. The throwable's stack trace is built by
            // the core and stays base-owned (B84-2).
            val id = r.capture(kind, PcCapUrlScrub(title), detail?.let { PcCapUrlScrub(it) }, throwable)
            persistPending()
            if (sendEnabled) flushAsync()
            id
        }.getOrNull()
    }

    /** A non-fatal error (a caught exception on a path that must leave evidence, e.g. the login attempt). */
    fun captureError(title: String, throwable: Throwable? = null, detail: String? = null): String? =
        capture(BugReportKind.ERROR, title, throwable, detail)

    /**
     * The MANUAL leg: an explicit user action ("Send bug report now",
     * optional note). Sends even when automatic sending is off — the
     * user asked for this one. Returns the report id, or null.
     */
    fun manualReport(note: String?): String? {
        val r = reporter ?: return null
        return runCatching {
            attachLogFileTail()
            val detail = note?.trim()?.takeIf { it.isNotEmpty() }?.let { "User note: ${PcCapUrlScrub(it)}" }
            val id = r.capture(BugReportKind.MANUAL, "Manual bug report", detail)
            persistPending()
            flushAsync(force = true)
            id
        }.getOrNull()
    }

    /**
     * Fold the tail of linkpoint-pc.log into the log buffer, so a
     * report carries lines older than the buffer's 300-line window.
     * Lines whose message is already in the buffer are skipped (the
     * file and the buffer carry the same events in different formats:
     * `stamp [LEVEL] message` vs `L/tag: message`), so the tail is
     * evidence, not duplication.
     */
    fun attachLogFileTail(maxLines: Int = 100) {
        runCatching {
            val file = AppLog.file
            if (!file.isFile) return
            val lines = file.readLines().takeLast(maxLines)
            if (lines.isEmpty()) return
            val buffered = LpLog.buffer.tail()
            for (line in lines) {
                val message = line.substringAfter("] ", "").ifEmpty { line }
                if (buffered.none { it.contains(message) }) LpLog.buffer.add(line)
            }
        }
    }

    private data class RetainedReportFile(
        val file: File,
        val id: String,
        val timestampMs: Long,
        val sizeBytes: Long,
    )

    /**
     * Enforce bounded on-disk retention for `bug-reports/<id>.json` files:
     * deletes unreadable/corrupt JSON files, expired files older than [maxAgeMs],
     * and oldest files above [maxFiles] or [maxTotalBytes].
     *
     * Never touches `unacknowledged-crash-id.txt` and skips evicting its target
     * crash file for count/byte caps while that file is within [maxAgeMs].
     * Evicted IDs are recorded in memory so [persistPending] does not re-write
     * files still held in [DiagnosticsReporter]'s in-memory queue. Never throws.
     */
    fun pruneRetention(nowMs: Long = System.currentTimeMillis()): Int {
        return runCatching {
            synchronized(retentionLock) {
                if (!reportsDir.isDirectory) return@synchronized 0
                val jsonFiles = reportsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                    ?: return@synchronized 0
                if (jsonFiles.isEmpty()) return@synchronized 0

                val limitFiles = maxFiles
                val limitBytes = maxTotalBytes
                val limitAgeMs = maxAgeMs
                val protectedCrashId = readUnacknowledgedCrashId()

                var deleted = 0
                val retained = ArrayList<RetainedReportFile>(jsonFiles.size)

                for (file in jsonFiles) {
                    val fallbackId = file.name.removeSuffix(".json")
                    val decoded = runCatching { BugReportJson.decode(file.readText()) }.getOrNull()
                    if (decoded == null) {
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            deleted++
                            evictedIds.add(fallbackId)
                        }
                        continue
                    }
                    val mtime = runCatching { file.lastModified() }.getOrDefault(0L)
                    val ts = when {
                        decoded.epochMs > 0L && mtime > 0L -> minOf(decoded.epochMs, mtime)
                        decoded.epochMs > 0L -> decoded.epochMs
                        else -> mtime
                    }
                    if (limitAgeMs > 0L && ts > 0L && nowMs - ts > limitAgeMs) {
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            deleted++
                            evictedIds.add(decoded.id)
                            evictedIds.add(fallbackId)
                        }
                        continue
                    }
                    val size = runCatching { file.length() }.getOrDefault(0L).coerceAtLeast(0L)
                    retained.add(RetainedReportFile(file = file, id = decoded.id, timestampMs = ts, sizeBytes = size))
                }

                retained.sortWith(compareBy<RetainedReportFile>({ it.timestampMs }, { it.file.name }))

                var remainingCount = retained.size
                var totalBytes = retained.sumOf { it.sizeBytes }

                for (entry in retained) {
                    val overCount = limitFiles > 0 && remainingCount > limitFiles
                    val overBytes = limitBytes > 0L && totalBytes > limitBytes
                    if (!overCount && !overBytes) break
                    if (protectedCrashId != null && entry.id == protectedCrashId) continue
                    if (runCatching { entry.file.delete() }.getOrDefault(false)) {
                        deleted++
                        remainingCount--
                        totalBytes -= entry.sizeBytes
                        evictedIds.add(entry.id)
                        evictedIds.add(entry.file.name.removeSuffix(".json"))
                    }
                }
                deleted
            }
        }.getOrDefault(0)
    }

    /** Write every queued report to `bug-reports/<id>.json` (no-op for reports already on disk or evicted). */
    fun persistPending() {
        val r = reporter ?: return
        runCatching {
            reportsDir.mkdirs()
            for (text in r.pendingJson()) {
                val id = runCatching { BugReportJson.decode(text).id }.getOrNull() ?: continue
                val evicted = synchronized(retentionLock) { id in evictedIds }
                if (evicted) continue
                val file = File(reportsDir, "$id.json")
                if (!file.isFile) runCatching { AtomicFiles.writeText(file, text) }
            }
        }
        pruneRetention()
    }

    /** Reload the on-disk queue at launch (a crashed run's reports go out first). */
    fun restorePendingFromDisk() {
        val r = reporter ?: return
        pruneRetention()
        runCatching {
            if (!reportsDir.isDirectory) return
            val texts = reportsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedBy { it.name }
                ?.mapNotNull { runCatching { it.readText() }.getOrNull() }
                ?: return
            r.restorePending(texts)
        }
    }

    /** Delete on-disk files whose report has left the queue (i.e. was sent). Files for still-queued reports stay. */
    fun pruneSent() {
        val r = reporter ?: return
        pruneSent(r)
    }

    /**
     * The reporter-bound half of [pruneSent]. The reporter is a
     * parameter, not re-read, on purpose (mirror cycle 73, found by
     * the re-chained build): `flushAsync` launches its prune on a
     * background thread, and `configure()` can replace the reporter
     * before that prune runs — the old code re-read the CURRENT
     * reporter (a fresh, empty one after a reconfigure) and deleted
     * every on-disk file, including reports that were still queued
     * and unsent, so a following restore found nothing. Pruning
     * against the reporter the flush actually ran on deletes only
     * files for reports that flush removed from THAT queue.
     */
    private fun pruneSent(r: DiagnosticsReporter) {
        runCatching {
            if (!reportsDir.isDirectory) return
            val pendingIds = r.pendingJson()
                .mapNotNull { runCatching { BugReportJson.decode(it).id }.getOrNull() }
                .toHashSet()
            reportsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.forEach { file ->
                if (file.name.removeSuffix(".json") !in pendingIds) runCatching { file.delete() }
            }
        }
    }

    /** Flush on a background thread, then prune. Never blocks the caller. */
    fun flushAsync(force: Boolean = false) {
        if (!sendEnabled && !force) return
        val r = reporter ?: return
        scope.launch {
            runCatching { r.flush() }
            pruneSent(r)
        }
    }

    /** Flush synchronously (tests, and any future explicit "flush now" call). Returns how many were sent. */
    suspend fun flushNow(force: Boolean = false): Int {
        if (!sendEnabled && !force) return 0
        val r = reporter ?: return 0
        val sent = runCatching { r.flush() }.getOrDefault(0)
        pruneSent(r)
        return sent
    }
}

/** The result of a GitHub Send: the built payload + whether the browser actually launched (spec §4 M6). */
data class PcGitHubSendResult(val payload: PcGitHubIssuePayload, val launched: Boolean)
