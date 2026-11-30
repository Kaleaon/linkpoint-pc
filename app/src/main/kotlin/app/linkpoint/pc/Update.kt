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
const val LINKPOINT_PC_VERSION = "6.0.1"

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
     */
    fun applyScriptText(pid: Long, stagingDirName: String, zipName: String): String = buildString {
        appendLine("@echo off")
        appendLine("setlocal")
        appendLine("cd /d \"%~dp0\"")
        appendLine("set PID=$pid")
        appendLine(":waitloop")
        appendLine("tasklist /FI \"PID eq %PID%\" 2>nul | find \"%PID%\" >nul")
        appendLine("if not errorlevel 1 (")
        appendLine("  timeout /t 1 /nobreak >nul")
        appendLine("  goto waitloop")
        appendLine(")")
        appendLine("xcopy /E /Y /Q \"$stagingDirName\\*\" \".\" >nul")
        appendLine("rmdir /S /Q \"$stagingDirName\"")
        appendLine("del /F /Q \"$zipName\" 2>nul")
        appendLine("start \"\" \"LinkpointPC.bat\"")
        appendLine("del \"%~f0\"")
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
                script.writeText(
                    Updater.applyScriptText(ProcessHandle.current().pid(), stagingDir.name, zipFile.name),
                )
                AppLog.info("update ${info.version} staged; handing over to apply-update.bat")
                JOptionPane.showMessageDialog(
                    owner,
                    "Linkpoint ${info.version} is downloaded and verified.\n" +
                        "Linkpoint will now close, install it, and restart.",
                    "Update ready", JOptionPane.INFORMATION_MESSAGE,
                )
                runCatching {
                    ProcessBuilder("cmd", "/c", "apply-update.bat")
                        .directory(installDir)
                        .start()
                }
                kotlin.system.exitProcess(0)
            }
        }
    }.apply { isDaemon = true; name = "linkpoint-update-download" }.start()
    dialog.isVisible = true
}
