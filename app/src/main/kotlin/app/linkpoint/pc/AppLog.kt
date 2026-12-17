package app.linkpoint.pc

import app.linkpoint.core.diagnostics.LpLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Crash evidence for the bridge app (Milestone 5.1 hardening).
 *
 * The packaged launcher runs `javaw` with no console, so before this
 * file existed a failure after the login window closed left no trace
 * at all — the app simply vanished. AppLog appends one timestamped
 * line per event to `linkpoint-pc.log` in the app folder (the
 * launcher's working directory), and [install] registers a default
 * uncaught-exception handler so a failure on any thread — the Swing
 * event thread included — is written down before anything else
 * happens.
 *
 * Nothing sensitive is ever logged: call sites log steps and outcomes
 * (window opened, login submitted for a grid, response received,
 * session window opened), never the password or any credential.
 *
 * Every line written here ALSO goes through the core [LpLog] buffer
 * (mirror cycle 64 — bug reporting, Joe's order Dec 1, 2026), so a
 * crash report carries the tail of what the viewer was doing when it
 * died. The buffer is the report's source, not a replacement for
 * this on-disk log: [BugReports.attachLogFileTail] folds this file's
 * tail back into the buffer at capture time, covering lines older
 * than the buffer's 300-line window.
 *
 * Every function here is failure-proof: a logging problem must never
 * become an app problem.
 */
object AppLog {
    @Volatile
    private var customFile: File? = null

    /** The log file. Tests point this at a temp file; the app uses [AppDataPaths]. */
    var file: File
        get() = customFile ?: AppDataPaths.file("linkpoint-pc.log")
        set(value) {
            customFile = if (value == AppDataPaths.file("linkpoint-pc.log")) null else value
        }

    private val lock = Any()
    private val stampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

    /**
     * Rotate once the log passes this size, keeping the previous file as
     * `<name>.1`. A long in-world session writes a line per login step
     * and per failure, and nothing else ever shrank this file — on a
     * daily-driver install it grew without bound. One 1 MiB window is
     * still far more than the bug reporter's tail needs
     * ([BugReports.attachLogFileTail]), so rotation costs no evidence.
     * Tests set this to a small value.
     */
    @Volatile
    var maxBytes: Long = 1024L * 1024L

    /** Register the uncaught-exception handler. Call once, early, from main(). */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            error("uncaught exception on thread '${thread.name}'", error)
            // Keep whatever behaviour was there before (the JVM default prints
            // to stderr; harmless under javaw, useful from a console).
            runCatching { previous?.uncaughtException(thread, error) }
        }
    }

    fun info(message: String) {
        runCatching { LpLog.i("pc", message) }
        write("INFO", message, null)
    }

    /**
     * The last [n] lines of the on-disk log (Grid Console panel,
     * o4-grid-console-panel-spec.md). Failure-proof like everything
     * here: any read problem yields an empty list, never a throw.
     */
    fun tailLines(n: Int): List<String> = runCatching {
        if (!file.isFile) emptyList()
        else file.readLines().takeLast(n.coerceAtLeast(0))
    }.getOrDefault(emptyList())

    fun error(what: String, error: Throwable) {
        runCatching { LpLog.e("pc", what, error) }
        write("ERROR", what, error)
    }

    private fun write(level: String, message: String, error: Throwable?) {
        runCatching {
            val stamp = stampFormatter.format(Instant.now())
            val text = buildString {
                append(stamp).append(" [").append(level).append("] ").append(message).append('\n')
                if (error != null) {
                    val sw = StringWriter()
                    error.printStackTrace(PrintWriter(sw))
                    append(sw.toString())
                    if (!endsWith("\n")) append('\n')
                }
            }
            synchronized(lock) {
                if (maxBytes > 0 && file.length() > maxBytes) rotateLocked()
                file.appendText(text)
            }
        }
    }

    /** Rename the current log to `<name>.1`, replacing any previous backup. Caller holds [lock]. */
    private fun rotateLocked() {
        val backup = File(file.parentFile, file.name + ".1")
        runCatching { if (backup.exists()) backup.delete() }
        runCatching { if (!file.renameTo(backup)) file.writeText(""); }
    }
}

/**
 * Run [block], and on ANY failure — exceptions and class-init errors
 * alike — log it and return null instead of letting it propagate.
 * Used around the pieces of session-window construction that touch
 * native libraries or hardware (the 3D canvas, the voice engine), so
 * one broken optional subsystem can never take the login or the
 * session down with it.
 */
fun <T> guarded(what: String, block: () -> T): T? =
    try {
        block()
    } catch (t: Throwable) {
        AppLog.error("$what failed; continuing without it", t)
        null
    }
