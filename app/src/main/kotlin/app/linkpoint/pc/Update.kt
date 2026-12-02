package app.linkpoint.pc

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JProgressBar
import javax.swing.SwingUtilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Self-update (Milestone 6), mirroring the TeleFlip design: a manifest on
 * the repo's main branch names the newest release; the app fetches it,
 * compares versions, downloads the release zip with progress, verifies
 * its SHA-256, and hands the swap to a small batch script that waits for
 * this process to exit, copies the new files over the install, and
 * relaunches. Nothing is applied from an unverified download.
 *
 * [LINKPOINT_PC_VERSION] is the one version string for this build: the
 * app reports it, the package zip is named with it, the GitHub release
 * tag carries it, and update.json's "version" must exceed it before the
 * updater offers anything.
 */
const val LINKPOINT_PC_VERSION = "6.0.5"

/** Where the update manifest lives (committed to linkpoint-pc main). */
const val UPDATE_MANIFEST_URL = "https://raw.githubusercontent.com/Kaleaon/linkpoint-pc/main/update.json"

/** One release as the manifest describes it. */
data class UpdateInfo(val version: String, val downloadUrl: String, val sha256: String)

/** Parse an update.json body; null when any required field is missing or malformed. */
fun parseUpdateManifest(jsonText: String): UpdateInfo? = try {
    val obj = Json.parseToJsonElement(jsonText).jsonObject
    val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val url = obj["downloadUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val sha = obj["sha256"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
    if (version.isEmpty() || url.isEmpty() || sha.length != 64 || sha.any { it !in '0'..'9' && it !in 'a'..'f' }) {
        null
    } else {
        UpdateInfo(version, url, sha)
    }
} catch (e: Exception) {
    null
}

/** Dotted-numeric version comparison: is [remote] strictly newer than [local]? Non-numeric parts count as 0. */
fun isNewerVersion(remote: String, local: String): Boolean {
    fun parts(v: String) = v.trim().removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
    val r = parts(remote)
    val l = parts(local)
    for (i in 0 until maxOf(r.size, l.size)) {
        val rv = r.getOrElse(i) { 0 }
        val lv = l.getOrElse(i) { 0 }
        if (rv != lv) return rv > lv
    }
    return false
}

/** Lowercase hex SHA-256 of [bytes]. */
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Lowercase hex SHA-256 of a file, streamed. */
fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

object Updater {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    /** GET the manifest; null on any network or parse failure. */
    fun fetchLatest(manifestUrl: String = UPDATE_MANIFEST_URL): UpdateInfo? = try {
        val conn = openGet(manifestUrl)
        if (conn.responseCode != 200) {
            null
        } else {
            parseUpdateManifest(conn.inputStream.bufferedReader().use { it.readText() })
        }
    } catch (e: Exception) {
        AppLog.error("update check: manifest fetch failed", e)
        null
    }

    /**
     * Download [url] to [dest], reporting progress as a 0.0–1.0 fraction
     * (null fraction when the server gives no length). False on failure;
     * a partial file is left for the caller to delete.
     */
    fun download(url: String, dest: File, onProgress: (Double?) -> Unit): Boolean = try {
        val conn = openGet(url)
        if (conn.responseCode != 200) {
            false
        } else {
            val total = conn.contentLengthLong
            conn.inputStream.buffered().use { input ->
                dest.outputStream().buffered().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        onProgress(if (total > 0) done.toDouble() / total else null)
                    }
                }
            }
            true
        }
    } catch (e: Exception) {
        AppLog.error("update download failed", e)
        false
    }

    /** Extract [zip] under [destDir] (created fresh). Entries escaping the directory are refused. */
    fun extractZip(zip: File, destDir: File): Boolean = try {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        val root = destDir.canonicalFile
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                val target = File(destDir, entry.name).canonicalFile
                if (!target.path.startsWith(root.path)) return false
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().buffered().use { zin.copyTo(it) }
                }
                zin.closeEntry()
            }
        }
        true
    } catch (e: Exception) {
        AppLog.error("update extract failed", e)
        false
    }

    /**
     * The apply script: waits until [pid] (this app's process) is gone,
     * copies the staged tree over the install directory, cleans up, and
     * relaunches LinkpointPC.bat. Written next to the app, run detached.
     *
     * Hardened for 6.0.2 after Joe's 6.0.1 self-update silently never
     * applied (his 2026-11-30 log: "update 6.0.1 staged" at 14:44:19, no
     * relaunch, next start ten minutes later still 6.0.0). The old
     * script could fail at three points and leave no trace anywhere:
     * the PID wait used a bare substring `find` (the PID digits anywhere
     * in the tasklist output counted as "still running"), xcopy's
     * output went to nul with no errorlevel check (a failed copy still
     * deleted the staging tree, relaunched the OLD version, and the
     * script deleted itself). This script therefore:
     *
     *  - logs every step to update-apply.log beside the app, xcopy's
     *    own output included (the file list is the copy's receipt);
     *  - waits on an exact PID match — the digits bounded by spaces in
     *    the tasklist row, so a longer PID or a memory figure that
     *    merely contains the digits cannot hold the wait open — and
     *    gives up after 120 s, logging and touching nothing;
     *  - checks xcopy's errorlevel, retries up to 5 times, and on
     *    final failure keeps the staging tree, the zip, and itself
     *    for inspection instead of cleaning up the evidence;
     *  - only cleans up and self-deletes after a verified copy.
     */
    fun applyScriptText(pid: Long, stagingDirName: String, zipName: String): String = buildString {
        appendLine("@echo off")
        appendLine("setlocal")
        appendLine("cd /d \"%~dp0\"")
        appendLine("set PID=$pid")
        appendLine("set LOG=update-apply.log")
        appendLine("echo [%DATE% %TIME%] apply-update: waiting for PID %PID% to exit >> \"%LOG%\"")
        appendLine("set /a WAITS=0")
        appendLine(":waitloop")
        appendLine("tasklist /FI \"PID eq %PID%\" /NH 2>nul | findstr /C:\" %PID% \" >nul")
        appendLine("if errorlevel 1 goto apply")
        appendLine("set /a WAITS+=1")
        appendLine("if %WAITS% GEQ 120 goto giveup")
        appendLine("timeout /t 1 /nobreak >nul")
        appendLine("goto waitloop")
        appendLine(":giveup")
        appendLine("echo [%DATE% %TIME%] apply-update: PID %PID% still running after %WAITS% seconds - update NOT applied, staging kept >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":apply")
        appendLine("echo [%DATE% %TIME%] apply-update: PID %PID% exited after %WAITS% seconds; copying the staged update >> \"%LOG%\"")
        appendLine("set /a TRIES=0")
        appendLine(":copyloop")
        appendLine("set /a TRIES+=1")
        appendLine("xcopy /E /Y \"$stagingDirName\\*\" \".\" >> \"%LOG%\" 2>&1")
        appendLine("if not errorlevel 1 goto copied")
        appendLine("echo [%DATE% %TIME%] apply-update: xcopy attempt %TRIES% failed >> \"%LOG%\"")
        appendLine("if %TRIES% GEQ 5 goto copyfailed")
        appendLine("timeout /t 2 /nobreak >nul")
        appendLine("goto copyloop")
        appendLine(":copyfailed")
        appendLine("echo [%DATE% %TIME%] apply-update: xcopy FAILED after %TRIES% attempts - update NOT applied, staging kept for inspection >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":copied")
        appendLine("echo [%DATE% %TIME%] apply-update: copy complete on attempt %TRIES%; cleaning up and relaunching >> \"%LOG%\"")
        appendLine("rmdir /S /Q \"$stagingDirName\"")
        appendLine("del /F /Q \"$zipName\" 2>nul")
        // 6.0.4: releases are built on GitHub Actions and ship a real
        // LinkpointPC.exe (jpackage app-image) next to the .bat — prefer
        // the exe, fall back to the bat for older zip-only installs.
        appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\")")
        appendLine("echo [%DATE% %TIME%] apply-update: update applied and relaunched >> \"%LOG%\"")
        appendLine("del \"%~f0\"")
        appendLine(":end")
    }

    private fun openGet(url: String): HttpURLConnection {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "LinkpointPC/$LINKPOINT_PC_VERSION")
        return conn
    }
}

/**
 * The "Check for Updates" button's whole flow, dialogs included. Safe to
 * call from any window: the check runs off the EDT, dialogs come back on
 * it. On a confirmed, verified update the app exits and the apply script
 * finishes the swap and relaunches.
 */
fun checkForUpdatesInteractive(owner: java.awt.Component?) {
    val installDir = File(System.getProperty("user.dir"))
    Thread {
        val latest = Updater.fetchLatest()
        SwingUtilities.invokeLater {
            when {
                latest == null -> JOptionPane.showMessageDialog(
                    owner,
                    "Could not check for updates — the update server did not answer.\n" +
                        "Check your connection and try again.",
                    "Check for Updates", JOptionPane.WARNING_MESSAGE,
                )
                !isNewerVersion(latest.version, LINKPOINT_PC_VERSION) -> JOptionPane.showMessageDialog(
                    owner,
                    "You're up to date — this is Linkpoint $LINKPOINT_PC_VERSION, the newest release.",
                    "Check for Updates", JOptionPane.INFORMATION_MESSAGE,
                )
                else -> {
                    val go = JOptionPane.showConfirmDialog(
                        owner,
                        "Linkpoint ${latest.version} is available (you have $LINKPOINT_PC_VERSION).\n" +
                            "Download it now? Linkpoint will close, install the update, and restart.",
                        "Update available", JOptionPane.OK_CANCEL_OPTION, JOptionPane.INFORMATION_MESSAGE,
                    )
                    if (go == JOptionPane.OK_OPTION) downloadAndApply(owner, installDir, latest)
                }
            }
        }
    }.apply { isDaemon = true; name = "linkpoint-update-check" }.start()
}

private fun downloadAndApply(owner: java.awt.Component?, installDir: File, info: UpdateInfo) {
    val zipFile = File(installDir, "linkpoint-update-${info.version}.zip")
    val stagingDir = File(installDir, "update-staging")
    val bar = JProgressBar(0, 100).apply { isIndeterminate = true }
    val dialog = JDialog(
        javax.swing.SwingUtilities.getWindowAncestor(owner) as? java.awt.Frame,
        "Updating Linkpoint", true,
    )
    dialog.contentPane.add(JLabel("  Downloading Linkpoint ${info.version}…  "), java.awt.BorderLayout.NORTH)
    dialog.contentPane.add(bar, java.awt.BorderLayout.SOUTH)
    dialog.setSize(360, 90)
    dialog.setLocationRelativeTo(owner)
    Thread {
        var ok = Updater.download(info.downloadUrl, zipFile) { fraction ->
            SwingUtilities.invokeLater {
                if (fraction == null) {
                    bar.isIndeterminate = true
                } else {
                    bar.isIndeterminate = false
                    bar.value = (fraction * 100).toInt()
                }
            }
        }
        if (ok && sha256Hex(zipFile) != info.sha256) {
            AppLog.info("update download failed its SHA-256 check — refusing to apply it")
            zipFile.delete()
            ok = false
        }
        if (ok) ok = Updater.extractZip(zipFile, stagingDir)
        val applied = ok
        SwingUtilities.invokeLater {
            dialog.isVisible = false
            dialog.dispose()
            if (!applied) {
                zipFile.delete()
                JOptionPane.showMessageDialog(
                    owner,
                    "The update could not be downloaded or did not verify — nothing was changed.\n" +
                        "Your current Linkpoint $LINKPOINT_PC_VERSION is untouched.",
                    "Update failed", JOptionPane.ERROR_MESSAGE,
                )
            } else {
                val script = File(installDir, "apply-update.bat")
                AtomicFiles.writeText(script,
                    Updater.applyScriptText(ProcessHandle.current().pid(), stagingDir.name, zipFile.name),
                )
                AppLog.info("update ${info.version} staged; handing over to apply-update.bat")
                JOptionPane.showMessageDialog(
                    owner,
                    "Linkpoint ${info.version} is downloaded and verified.\n" +
                        "Linkpoint will now close, install it, and restart.",
                    "Update ready", JOptionPane.INFORMATION_MESSAGE,
                )
                // The handover itself is logged only once it is proven:
                // before 6.0.2 the "handing over" line was written BEFORE
                // this launch and a failed launch was swallowed by
                // runCatching, so the app exited, nothing applied, and the
                // log still read as if the update had been handed over
                // (Joe's 2026-11-30 log, 14:44:19 — no relaunch followed).
                // A failed launch now keeps the app running and says so.
                val launched = try {
                    ProcessBuilder("cmd", "/c", "apply-update.bat")
                        .directory(installDir)
                        .start()
                    true
                } catch (e: Exception) {
                    AppLog.error("apply-update.bat could not be launched — update staged but NOT applied", e)
                    false
                }
                if (launched) {
                    AppLog.info("apply-update.bat launched; exiting so it can swap the files")
                    kotlin.system.exitProcess(0)
                } else {
                    JOptionPane.showMessageDialog(
                        owner,
                        "The update is downloaded, but the install script could not be started.\n" +
                            "Linkpoint will stay on $LINKPOINT_PC_VERSION. The staged update is kept in\n" +
                            "the update-staging folder — see linkpoint-pc.log for the launch error.",
                        "Update not applied", JOptionPane.ERROR_MESSAGE,
                    )
                }
            }
        }
    }.apply { isDaemon = true; name = "linkpoint-update-download" }.start()
    dialog.isVisible = true
}
