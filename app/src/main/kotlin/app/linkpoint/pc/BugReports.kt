package app.linkpoint.pc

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
 * Every function here is failure-proof: a reporting problem must
 * never become an app problem.
 */
object BugReports {
    /** The on-disk queue. Tests point this at a temp dir; the app uses the default. */
    @Volatile
    var reportsDir: File = File(System.getProperty("user.dir") ?: ".", "bug-reports")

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
            runCatching { capture(BugReportKind.CRASH, "Uncaught exception on thread '${thread.name}'", error) }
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
        runCatching { reporter?.setContext(key, value) }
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
            val id = r.capture(kind, title, detail, throwable)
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
            val detail = note?.trim()?.takeIf { it.isNotEmpty() }?.let { "User note: $it" }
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

    /** Write every queued report to `bug-reports/<id>.json` (no-op for reports already on disk). */
    fun persistPending() {
        val r = reporter ?: return
        runCatching {
            reportsDir.mkdirs()
            for (text in r.pendingJson()) {
                val id = runCatching { BugReportJson.decode(text).id }.getOrNull() ?: continue
                val file = File(reportsDir, "$id.json")
                if (!file.isFile) runCatching { AtomicFiles.writeText(file, text) }
            }
        }
    }

    /** Reload the on-disk queue at launch (a crashed run's reports go out first). */
    fun restorePendingFromDisk() {
        val r = reporter ?: return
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
