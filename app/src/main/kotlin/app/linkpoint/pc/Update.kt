package app.linkpoint.pc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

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
const val LINKPOINT_PC_VERSION = "6.0.6"

/** Where the update manifest lives (committed to linkpoint-pc main). */
const val UPDATE_MANIFEST_URL = "https://raw.githubusercontent.com/Kaleaon/linkpoint-pc/main/update.json"

/**
 * GitHub releases API for this repo — the self-update check's primary
 * source (mirror cycle 76, C4). NEVER Android's URL
 * (api.github.com/repos/Kaleaon/Linkpoint-Android/releases/latest).
 * Public repo, no auth.
 */
const val PC_LATEST_RELEASE_URL = "https://api.github.com/repos/Kaleaon/linkpoint-pc/releases/latest"

/**
 * Auto-check throttle (mirror cycle 76, C4): at most one automatic
 * check every six hours, the same number as Android
 * (`AUTO_CHECK_INTERVAL_MS` = 21,600,000 ms). The manual button
 * ignores it.
 */
const val AUTO_CHECK_INTERVAL_MS = 21_600_000L

/** One release as the manifest describes it. */
data class UpdateInfo(val version: String, val downloadUrl: String, val sha256: String)

/**
 * Normalize a JVM `os.arch` value (or architecture label) into `"x64"` or `"arm64"`,
 * or null when the architecture is unsupported/unknown.
 */
fun normalizePcArch(osArch: String? = System.getProperty("os.arch")): String? =
    when (osArch?.trim()?.lowercase()) {
        "amd64", "x86_64", "x64" -> "x64"
        "aarch64", "arm64" -> "arm64"
        else -> null
    }

private val ASSET_ARM64_REGEX = Regex("""(?:^|[-_.])(arm64|aarch64)(?:\.zip)?$""")
private val ASSET_X64_REGEX = Regex("""(?:^|[-_.])(x64|x86_64|amd64)(?:\.zip)?$""")

/**
 * Detect an explicit architecture (`"x64"` or `"arm64"`) from a release asset filename
 * or download URL, or null for legacy untagged filenames (e.g. `linkpoint-pc-app-6.0.6.zip`).
 */
fun detectAssetArch(nameOrUrl: String): String? {
    val leaf = nameOrUrl.substringBefore('?').substringBefore('#')
        .substringAfterLast('/').substringAfterLast('\\')
        .trim().lowercase()
    if (leaf.isEmpty()) return null
    return when {
        ASSET_ARM64_REGEX.containsMatchIn(leaf) -> "arm64"
        ASSET_X64_REGEX.containsMatchIn(leaf) -> "x64"
        else -> null
    }
}

/**
 * True iff [nameOrUrl] is compatible with [targetArch]:
 *  - explicitly tagged for [targetArch], or
 *  - untagged (legacy) when [targetArch] is `"x64"`.
 * Cross-architecture packages and untagged legacy packages on `"arm64"` are refused.
 */
fun isAssetCompatibleWithArch(nameOrUrl: String, targetArch: String? = normalizePcArch()): Boolean {
    val arch = normalizePcArch(targetArch) ?: return false
    val assetArch = detectAssetArch(nameOrUrl)
    return when {
        assetArch != null -> assetArch == arch
        arch == "x64" -> true
        else -> false
    }
}

/** Strict allowlist for release version strings (e.g. `6.0.6`, `6.1`, `6.0.5.1`). */
private val RELEASE_VERSION_REGEX = Regex("""^[0-9]+(\.[0-9]+){1,3}$""")

/** Safe single-segment filename allowlist for batch script arguments (no slashes, metacharacters, or `..`). */
private val SAFE_SINGLE_SEGMENT_NAME_REGEX = Regex("""^[A-Za-z0-9._-]+$""")

/** True iff [version] is a strict dotted-numeric release version (`^[0-9]+(\.[0-9]+){1,3}$`). */
fun isValidReleaseVersion(version: String): Boolean = RELEASE_VERSION_REGEX.matches(version)

private fun isSafeSingleSegmentName(name: String): Boolean =
    SAFE_SINGLE_SEGMENT_NAME_REGEX.matches(name) && name != "." && !name.contains("..")

/** Exact lowercase host allowlist for release archive downloads. */
val UPDATE_DOWNLOAD_ALLOWED_HOSTS: Set<String> = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
)

/** Exact lowercase host allowlist for update metadata endpoints (API + manifest). */
val UPDATE_METADATA_ALLOWED_HOSTS: Set<String> = setOf(
    "api.github.com",
    "raw.githubusercontent.com",
)

/**
 * Validate that [url] is an HTTPS URL with no userinfo, no non-default port,
 * and a host matching an exact lowercase entry in [allowedHosts].
 */
fun isAllowedUpdateUrl(url: String, allowedHosts: Set<String>): Boolean {
    val uri = try {
        URI(url)
    } catch (_: Exception) {
        return false
    }
    if (uri.scheme?.equals("https", ignoreCase = true) != true) return false
    if (uri.rawUserInfo != null) return false
    if (uri.port != -1 && uri.port != 443) return false
    val host = uri.host?.lowercase() ?: return false
    return host in allowedHosts
}

/**
 * Resolve a redirect [location] header against [currentUrl] and validate that the
 * target is allowed by [allowedHosts]. Returns null when [location] is missing,
 * blank, malformed, or points outside [allowedHosts].
 */
fun resolveAllowedRedirectUrl(
    currentUrl: String,
    location: String?,
    allowedHosts: Set<String>,
): String? {
    val rawLocation = location?.trim().orEmpty()
    if (rawLocation.isEmpty()) return null
    val resolved = try {
        URI(currentUrl).resolve(rawLocation).toString()
    } catch (_: Exception) {
        return null
    }
    return resolved.takeIf { isAllowedUpdateUrl(it, allowedHosts) }
}

/**
 * Parse an update.json body for [targetArch] (defaulting to the normalized host `os.arch`).
 * Prefers `architectures.<arch>` when present; falls back to legacy top-level `downloadUrl`/`sha256`
 * only on `x64`. Returns null when any required field is missing, malformed, untrusted, or
 * targets a different architecture.
 */
fun parseUpdateManifest(
    jsonText: String,
    targetArch: String? = normalizePcArch(),
): UpdateInfo? = try {
    val arch = normalizePcArch(targetArch) ?: return null
    val obj = Json.parseToJsonElement(jsonText).jsonObject
    val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    if (!isValidReleaseVersion(version)) return null

    val architecturesEl = obj["architectures"]
    val entryObj = when {
        architecturesEl != null -> {
            val arches = architecturesEl.jsonObject
            val matched = arches[arch]
            when {
                matched != null -> matched.jsonObject
                arch == "x64" -> obj
                else -> return null
            }
        }
        arch == "x64" -> obj
        else -> return null
    }

    val url = entryObj["downloadUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    val sha = entryObj["sha256"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
    if (
        !isAllowedUpdateUrl(url, UPDATE_DOWNLOAD_ALLOWED_HOSTS) ||
        !isAssetCompatibleWithArch(url, arch) ||
        sha.length != 64 ||
        sha.any { it !in '0'..'9' && it !in 'a'..'f' }
    ) {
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

private val THREAD_LOCAL_SHA256: ThreadLocal<MessageDigest> =
    ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

private val HEX_DIGITS: CharArray = "0123456789abcdef".toCharArray()

private fun bytesToLowerHex(bytes: ByteArray): String {
    val chars = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[v ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return String(chars)
}

/** Lowercase hex SHA-256 of [bytes]. */
fun sha256Hex(bytes: ByteArray): String {
    val digest = THREAD_LOCAL_SHA256.get()
    digest.reset()
    return bytesToLowerHex(digest.digest(bytes))
}

/** Lowercase hex SHA-256 of a file, streamed. */
fun sha256Hex(file: File): String {
    val digest = THREAD_LOCAL_SHA256.get()
    digest.reset()
    file.inputStream().buffered().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return bytesToLowerHex(digest.digest())
}

object Updater {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECT_HOPS = 5
    private val REDIRECT_STATUS_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)

    internal fun readBoundedMetadata(stream: java.io.InputStream, declaredLength: Long): String =
        PcBoundedHttp.readBoundedBytes(
            stream,
            declaredLength = declaredLength,
            maxBytes = PcBoundedHttp.MAX_UPDATE_METADATA_BYTES.toLong(),
        ).decodeToString()

    /** GET the manifest; null on any network or parse failure. */
    fun fetchLatest(
        manifestUrl: String = UPDATE_MANIFEST_URL,
        targetArch: String? = normalizePcArch(),
    ): UpdateInfo? = try {
        val conn = openGet(manifestUrl, allowedHosts = UPDATE_METADATA_ALLOWED_HOSTS)
        try {
            if (conn.responseCode != 200) {
                null
            } else {
                val body = conn.inputStream.use { stream ->
                    readBoundedMetadata(stream, conn.contentLengthLong)
                }
                parseUpdateManifest(body, targetArch)
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        AppLog.error("update check: manifest fetch failed", e)
        null
    }

    /** GET the releases API's latest release; null on any network or parse failure. */
    fun fetchLatestRelease(
        releasesUrl: String = PC_LATEST_RELEASE_URL,
        targetArch: String? = normalizePcArch(),
    ): PcReleaseInfo? = try {
        val conn = openGet(
            releasesUrl,
            allowedHosts = UPDATE_METADATA_ALLOWED_HOSTS,
            accept = "application/vnd.github+json",
        )
        try {
            if (conn.responseCode != 200) {
                null
            } else {
                val body = conn.inputStream.use { stream ->
                    readBoundedMetadata(stream, conn.contentLengthLong)
                }
                parsePcReleaseJson(body, targetArch)
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        AppLog.error("update check: releases API fetch failed", e)
        null
    }

    /**
     * The combined check (mirror cycle 76, C4 — spec §5.5, O-C76-2):
     * releases API PRIMARY, committed manifest FALLBACK.
     *
     *  - API usable (a zip asset with a SHA-256 digest) → the API
     *    release wins, even when the manifest names a different
     *    version; the disagreement is logged so a stale manifest is
     *    visible instead of silent.
     *  - API unreachable, unparsable, or without a verifiable zip →
     *    the manifest, when it names a newer release. (The manifest
     *    is the only path that works when the API is rate-limited, and
     *    deleting it outright would remove Joe's existing working
     *    path.)
     *  - Neither → null. A newer API release with no digest is NOT
     *    offered as the manifest's older version when the manifest is
     *    also absent — it is returned as-is, and the controller
     *    reports it as unverifiable instead of silently offering
     *    nothing. Retiring update.json outright is a new decision,
     *    not this landing.
     */
    fun fetchBestRelease(targetArch: String? = normalizePcArch()): PcReleaseInfo? {
        val api = fetchLatestRelease(targetArch = targetArch)
        val manifest = fetchLatest(targetArch = targetArch)
        if (api != null && manifest != null && api.tag.removePrefix("v") != manifest.version) {
            AppLog.info(
                "self-update: releases API names ${api.tag} but update.json names ${manifest.version} — the API wins",
            )
        }
        if (api != null && api.zip != null && api.zip.sha256 != null) return api
        if (manifest != null) {
            if (api != null) {
                AppLog.info(
                    "self-update: releases API release ${api.tag} has no verifiable zip; falling back to update.json ${manifest.version}",
                )
            }
            val assetName = runCatching {
                URI(manifest.downloadUrl).path.substringAfterLast('/')
            }.getOrDefault("").ifEmpty { "linkpoint-pc-app-${manifest.version}.zip" }
            return PcReleaseInfo(
                tag = "v" + manifest.version,
                name = null,
                zip = PcReleaseAsset(
                    name = assetName,
                    downloadUrl = manifest.downloadUrl,
                    sizeBytes = -1,
                    sha256 = manifest.sha256,
                ),
            )
        }
        return api
    }

    /**
     * Download [url] to [dest], reporting progress as a 0.0–1.0 fraction
     * (null fraction when the server gives no length). Checks [isCancelled]
     * on each read buffer; when cancelled, stops immediately and removes
     * any partial file. Returns false on cancellation or failure.
     */
    fun download(
        url: String,
        dest: File,
        onProgress: (Double?) -> Unit,
        onBytes: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): Boolean = downloadWithFactory(
        url = url,
        dest = dest,
        onProgress = onProgress,
        onBytes = onBytes,
        isCancelled = isCancelled,
    )

    internal fun downloadWithFactory(
        url: String,
        dest: File,
        onProgress: (Double?) -> Unit,
        onBytes: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        openConnection: (String) -> HttpURLConnection = { target ->
            URI(target).toURL().openConnection() as HttpURLConnection
        },
    ): Boolean = try {
        if (isCancelled()) {
            dest.delete()
            false
        } else {
            val conn = openGetWithFactory(
                url = url,
                allowedHosts = UPDATE_DOWNLOAD_ALLOWED_HOSTS,
                openConnection = openConnection,
            )
            try {
                if (conn.responseCode != 200) {
                    false
                } else {
                    val total = conn.contentLengthLong
                    var cancelled = false
                    conn.inputStream.buffered().use { input ->
                        dest.outputStream().buffered().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                if (isCancelled()) {
                                    cancelled = true
                                    break
                                }
                                val n = input.read(buf)
                                if (n < 0) break
                                if (isCancelled()) {
                                    cancelled = true
                                    break
                                }
                                output.write(buf, 0, n)
                                done += n
                                onProgress(if (total > 0) done.toDouble() / total else null)
                                onBytes?.invoke(done, total)
                            }
                        }
                    }
                    if (cancelled) {
                        dest.delete()
                        false
                    } else {
                        true
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
    } catch (e: Exception) {
        if (isCancelled()) {
            dest.delete()
            false
        } else {
            AppLog.error("update download failed", e)
            false
        }
    }

    const val MAX_ZIP_ENTRIES = 5_000
    const val MAX_ZIP_UNCOMPRESSED_BYTES = 1L * 1024 * 1024 * 1024

    private val PROTECTED_STATE_FILE_NAMES: Set<String> = setOf(
        "linkpoint-pc.properties",
        "linkpoint-layout.properties",
        "linkpoint-pc.log",
        "update-apply.log",
    )

    private fun isProtectedStateEntry(name: String): Boolean {
        val segments = name.lowercase().split('/', '\\')
        return segments.any {
            it in PROTECTED_STATE_FILE_NAMES ||
                it.startsWith("linkpoint-pc.log.") ||
                it.startsWith("update-apply.log.") ||
                it.startsWith("chat-history-") ||
                it == "webview2"
        }
    }

    /**
     * Extract [zip] under [destDir] (created fresh). Entries escaping the
     * canonical destination directory, naming protected user state files, or
     * exceeding [maxEntries] / [maxTotalBytes] are refused and any partial
     * extraction is removed.
     */
    fun extractZip(
        zip: File,
        destDir: File,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxTotalBytes: Long = MAX_ZIP_UNCOMPRESSED_BYTES,
    ): Boolean {
        fun abort(reason: String): Boolean {
            AppLog.info("update extract refused: $reason")
            runCatching { destDir.deleteRecursively() }
            return false
        }
        return try {
            if (destDir.exists()) destDir.deleteRecursively()
            if (!destDir.mkdirs() && !destDir.isDirectory) {
                return abort("could not create staging directory ${destDir.path}")
            }
            val rootPath = destDir.canonicalFile.toPath().normalize()
            var entryCount = 0
            var totalBytes = 0L
            val buf = ByteArray(64 * 1024)
            var failureReason: String? = null
            ZipInputStream(zip.inputStream().buffered()).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxEntries) {
                        failureReason = "archive exceeds maximum entry count ($maxEntries)"
                        break
                    }
                    val rawName = entry.name
                    val normalizedName = rawName.replace('\\', '/')
                    if (normalizedName.startsWith("/") ||
                        (normalizedName.length >= 2 && normalizedName[0].isLetter() && normalizedName[1] == ':')
                    ) {
                        failureReason = "absolute zip entry: $rawName"
                        break
                    }
                    val targetPath = rootPath.resolve(normalizedName).normalize().toAbsolutePath()
                    val canonicalTarget = targetPath.toFile().canonicalFile.toPath()
                    if (!targetPath.startsWith(rootPath) || !canonicalTarget.startsWith(rootPath)) {
                        failureReason = "entry escapes staging directory: $rawName"
                        break
                    }
                    if (!entry.isDirectory && canonicalTarget == rootPath) {
                        failureReason = "file entry resolves to staging root: $rawName"
                        break
                    }
                    val relPath = rootPath.relativize(canonicalTarget).toString().replace('\\', '/')
                    if (listOf(rawName, normalizedName, relPath).any(::isProtectedStateEntry)) {
                        failureReason = "protected state entry: $rawName"
                        break
                    }
                    val target = canonicalTarget.toFile()
                    if (entry.isDirectory) {
                        if (canonicalTarget != rootPath) {
                            target.mkdirs()
                        }
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { out ->
                            while (true) {
                                val n = zin.read(buf)
                                if (n < 0) break
                                totalBytes += n
                                if (totalBytes > maxTotalBytes) {
                                    failureReason = "archive exceeds maximum decompressed size ($maxTotalBytes bytes)"
                                    break
                                }
                                out.write(buf, 0, n)
                            }
                        }
                        if (failureReason != null) break
                    }
                    zin.closeEntry()
                }
            }
            val reason = failureReason
            if (reason != null) {
                abort(reason)
            } else {
                true
            }
        } catch (e: Exception) {
            AppLog.error("update extract failed", e)
            runCatching { destDir.deleteRecursively() }
            false
        }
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
    @JvmOverloads
    fun applyScriptText(
        pid: Long,
        stagingDirName: String,
        zipName: String,
        newVersion: String? = null,
        relaunch: Boolean = true,
    ): String {
        require(isSafeSingleSegmentName(stagingDirName)) { "Unsafe staging directory name: $stagingDirName" }
        require(isSafeSingleSegmentName(zipName)) { "Unsafe zip file name: $zipName" }
        if (newVersion != null) {
            require(isValidReleaseVersion(newVersion)) { "Invalid release version: $newVersion" }
        }
        return buildString {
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
        appendLine("ping -n 2 127.0.0.1 >nul")
        appendLine("goto waitloop")
        appendLine(":giveup")
        appendLine("echo [%DATE% %TIME%] apply-update: PID %PID% still running after %WAITS% seconds - update NOT applied, staging kept >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":apply")
        appendLine("echo [%DATE% %TIME%] apply-update: PID %PID% exited after %WAITS% seconds; backing up the current install >> \"%LOG%\"")
        // O6 rollback backup (pass 2, audit correction): BEFORE the
        // swap, copy the CURRENT shipped rows (spec S7 YES rows) into
        // update-rollback/. The rollback source is this backup of the
        // OLD files - the staged tree and the downloaded zip are the
        // NEW version and can never roll anything back. A failed
        // backup aborts the update with the old install untouched and
        // relaunched (P4: a failed update leaves a working viewer).
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\" rmdir /S /Q \"${PcPendingUpdate.BACKUP_DIR_NAME}\"")
        appendLine("robocopy \".\" \"${PcPendingUpdate.BACKUP_DIR_NAME}\" LinkpointPC.exe LinkpointPC.bat README.txt /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto backupfailed")
        appendLine("if exist \"app\" robocopy \"app\" \"${PcPendingUpdate.BACKUP_DIR_NAME}\\app\" /E /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto backupfailed")
        appendLine("if exist \"runtime\" robocopy \"runtime\" \"${PcPendingUpdate.BACKUP_DIR_NAME}\\runtime\" /E /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto backupfailed")
        appendLine("echo [%DATE% %TIME%] apply-update: backup complete; mirror-swapping the staged update >> \"%LOG%\"")
        appendLine("set /a TRIES=0")
        appendLine(":copyloop")
        appendLine("set /a TRIES+=1")
        appendLine("ver >nul")
        appendLine("if exist \"$stagingDirName\\app\" robocopy \"$stagingDirName\\app\" \"app\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto copyretry")
        appendLine("if exist \"$stagingDirName\\runtime\" robocopy \"$stagingDirName\\runtime\" \"runtime\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto copyretry")
        appendLine("if exist \"$stagingDirName\\LinkpointPC.exe\" (copy /Y \"$stagingDirName\\LinkpointPC.exe\" \"LinkpointPC.exe\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("if exist \"$stagingDirName\\LinkpointPC.bat\" (copy /Y \"$stagingDirName\\LinkpointPC.bat\" \"LinkpointPC.bat\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("if exist \"$stagingDirName\\README.txt\" (copy /Y \"$stagingDirName\\README.txt\" \"README.txt\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("goto copied")
        appendLine(":copyretry")
        appendLine("echo [%DATE% %TIME%] apply-update: mirror swap attempt %TRIES% failed >> \"%LOG%\"")
        appendLine("if %TRIES% GEQ 5 goto copyfailed")
        appendLine("ping -n 3 127.0.0.1 >nul")
        appendLine("goto copyloop")
        appendLine(":copyfailed")
        if (relaunch) {
            appendLine("echo [%DATE% %TIME%] apply-update: mirror swap FAILED after %TRIES% attempts - restoring ${PcPendingUpdate.BACKUP_DIR_NAME} and relaunching prior version >> \"%LOG%\"")
        } else {
            appendLine("echo [%DATE% %TIME%] apply-update: mirror swap FAILED after %TRIES% attempts - restoring ${PcPendingUpdate.BACKUP_DIR_NAME} >> \"%LOG%\"")
        }
        appendLine("call :restore_backup")
        appendLine("del /F /Q \"${PcPendingUpdate.FILE_NAME}\" 2>nul")
        if (relaunch) {
            appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\" --from-updater)")
        }
        appendLine("echo [%DATE% %TIME%] apply-update: copy failure recovered from ${PcPendingUpdate.BACKUP_DIR_NAME}; staging kept for inspection >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":backupfailed")
        appendLine("echo [%DATE% %TIME%] apply-update: backup FAILED - update NOT applied, current version untouched, staging kept for inspection >> \"%LOG%\"")
        if (relaunch) {
            appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\" --from-updater)")
        }
        appendLine("goto end")
        appendLine(":copied")
        if (relaunch) {
            appendLine("echo [%DATE% %TIME%] apply-update: mirror swap complete on attempt %TRIES%; cleaning up and relaunching >> \"%LOG%\"")
        } else {
            appendLine("echo [%DATE% %TIME%] apply-update: mirror swap complete on attempt %TRIES%; cleaning up >> \"%LOG%\"")
        }
        appendLine("rmdir /S /Q \"$stagingDirName\"")
        // O6 (D-O6-6, pass 2): the downloaded zip is KEPT under a
        // fixed name (linkpoint-previous-update.zip) for inspection /
        // manual repair until the new version verifies itself; it is
        // NOT the rollback source (it IS the new version) - rollback
        // restores the update-rollback/ backup taken above. The
        // pending-update file names the version that must verify
        // itself; PcUpdateController.handleFirstRunAndRollback owns
        // the marker/rollback decisions on the next launches.
        appendLine("move /Y \"$zipName\" \"${PcPendingUpdate.KEPT_ZIP_NAME}\" >nul 2>&1")
        if (newVersion != null) {
            appendLine("echo $newVersion> \"${PcPendingUpdate.FILE_NAME}\"")
            if (relaunch) {
                val markerName = PcFirstRunMarker.fileName(newVersion)
                appendLine("set MARKER=$markerName")
                appendLine("set \"WATCH_IMAGE=LinkpointPC.exe\"")
                appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (set \"WATCH_IMAGE=javaw.exe\"& start \"\" \"LinkpointPC.bat\" --from-updater)")
                appendLine("echo [%DATE% %TIME%] apply-update: update applied and relaunched; watchdog polling up to 60s for %MARKER% >> \"%LOG%\"")
                appendLine("set NEW_PID=")
                appendLine("set /a WATCH=0")
                appendLine(":watchloop")
                appendLine("if exist \"%MARKER%\" goto watch_ok")
                appendLine("if defined NEW_PID goto watch_check_pid")
                appendLine("for /f \"tokens=2 delims=,\" %%P in ('tasklist /FI \"IMAGENAME eq %WATCH_IMAGE%\" /FO CSV /NH 2^>nul') do set NEW_PID=%%~P")
                appendLine("if defined NEW_PID echo [%DATE% %TIME%] apply-update: watchdog captured relaunched PID %NEW_PID% >> \"%LOG%\"")
                appendLine("if defined NEW_PID goto watch_check_pid")
                appendLine("if %WATCH% GEQ 5 goto watch_crashed")
                appendLine("goto watch_sleep")
                appendLine(":watch_check_pid")
                appendLine("tasklist /FI \"PID eq %NEW_PID%\" /NH 2>nul | findstr /C:\" %NEW_PID% \" >nul")
                appendLine("if errorlevel 1 goto watch_crashed")
                appendLine(":watch_sleep")
                appendLine("set /a WATCH+=1")
                appendLine("if %WATCH% GEQ 60 goto watch_timeout")
                appendLine("ping -n 2 127.0.0.1 >nul")
                appendLine("goto watchloop")
                appendLine(":watch_ok")
                appendLine("echo [%DATE% %TIME%] apply-update: watchdog saw %MARKER% after %WATCH%s - update verified >> \"%LOG%\"")
                appendLine("goto selfdelete")
                appendLine(":watch_timeout")
                appendLine("if exist \"%MARKER%\" goto watch_ok")
                appendLine("if defined NEW_PID (")
                appendLine("  tasklist /FI \"PID eq %NEW_PID%\" /NH 2>nul | findstr /C:\" %NEW_PID% \" >nul")
                appendLine("  if not errorlevel 1 (")
                appendLine("    echo [%DATE% %TIME%] apply-update: watchdog timed out after %WATCH%s while PID %NEW_PID% is still running - keeping ${PcPendingUpdate.BACKUP_DIR_NAME} for recovery >> \"%LOG%\"")
                appendLine("    goto selfdelete")
                appendLine("  )")
                appendLine(")")
                appendLine(":watch_crashed")
                appendLine("if exist \"%MARKER%\" goto watch_ok")
                appendLine("echo [%DATE% %TIME%] apply-update: watchdog detected startup failure without %MARKER% after %WATCH%s - restoring ${PcPendingUpdate.BACKUP_DIR_NAME} and relaunching prior version >> \"%LOG%\"")
                appendLine("call :restore_backup")
                appendLine("del /F /Q \"${PcPendingUpdate.FILE_NAME}\" 2>nul")
                appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\" --from-updater)")
                appendLine("echo [%DATE% %TIME%] apply-update: watchdog restored prior version and relaunched >> \"%LOG%\"")
                appendLine("goto selfdelete")
            } else {
                appendLine("echo [%DATE% %TIME%] apply-update: update applied (no relaunch) >> \"%LOG%\"")
                appendLine("goto selfdelete")
            }
        } else {
            if (relaunch) {
                // 6.0.4: releases are built on GitHub Actions and ship a real
                // LinkpointPC.exe (jpackage app-image) next to the .bat — prefer
                // the exe, fall back to the bat for older zip-only installs.
                appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\" --from-updater)")
                appendLine("echo [%DATE% %TIME%] apply-update: update applied and relaunched >> \"%LOG%\"")
            } else {
                appendLine("echo [%DATE% %TIME%] apply-update: update applied (no relaunch) >> \"%LOG%\"")
            }
            appendLine("goto selfdelete")
        }
        appendLine(":end")
        appendLine("exit /b 0")
        appendLine(":selfdelete")
        appendLine("(goto) 2>nul & del /F /Q \"%~f0\"")
        appendLine(":restore_backup")
        appendLine("set /a RTRIES=0")
        appendLine(":restoreloop")
        appendLine("set /a RTRIES+=1")
        appendLine("ver >nul")
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\\app\" robocopy \"${PcPendingUpdate.BACKUP_DIR_NAME}\\app\" \"app\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto restoreretry")
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\\runtime\" robocopy \"${PcPendingUpdate.BACKUP_DIR_NAME}\\runtime\" \"runtime\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto restoreretry")
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\\LinkpointPC.exe\" (copy /Y \"${PcPendingUpdate.BACKUP_DIR_NAME}\\LinkpointPC.exe\" \"LinkpointPC.exe\" >> \"%LOG%\" 2>&1 || goto restoreretry)")
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\\LinkpointPC.bat\" (copy /Y \"${PcPendingUpdate.BACKUP_DIR_NAME}\\LinkpointPC.bat\" \"LinkpointPC.bat\" >> \"%LOG%\" 2>&1 || goto restoreretry)")
        appendLine("if exist \"${PcPendingUpdate.BACKUP_DIR_NAME}\\README.txt\" (copy /Y \"${PcPendingUpdate.BACKUP_DIR_NAME}\\README.txt\" \"README.txt\" >> \"%LOG%\" 2>&1 || goto restoreretry)")
        appendLine("echo [%DATE% %TIME%] apply-update: ${PcPendingUpdate.BACKUP_DIR_NAME} restored on attempt %RTRIES% >> \"%LOG%\"")
        appendLine("exit /b 0")
        appendLine(":restoreretry")
        appendLine("echo [%DATE% %TIME%] apply-update: restore attempt %RTRIES% failed >> \"%LOG%\"")
        appendLine("if %RTRIES% GEQ 5 exit /b 1")
        appendLine("ping -n 3 127.0.0.1 >nul")
        appendLine("goto restoreloop")
        }
    }

    private fun openGet(
        url: String,
        allowedHosts: Set<String>,
        accept: String? = null,
    ): HttpURLConnection = openGetWithFactory(url, allowedHosts, accept)

    internal fun openGetWithFactory(
        url: String,
        allowedHosts: Set<String>,
        accept: String? = null,
        openConnection: (String) -> HttpURLConnection = { target ->
            URI(target).toURL().openConnection() as HttpURLConnection
        },
    ): HttpURLConnection {
        var currentUrl = url
        if (!isAllowedUpdateUrl(currentUrl, allowedHosts)) {
            throw SecurityException("Disallowed update URL: $currentUrl")
        }
        var hops = 0
        while (true) {
            val conn = openConnection(currentUrl)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "LinkpointPC/$LINKPOINT_PC_VERSION")
            if (accept != null) conn.setRequestProperty("Accept", accept)
            val status = try {
                conn.responseCode
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
            if (status !in REDIRECT_STATUS_CODES) {
                return conn
            }
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (hops >= MAX_REDIRECT_HOPS) {
                throw java.io.IOException("Too many update redirects (max $MAX_REDIRECT_HOPS)")
            }
            currentUrl = resolveAllowedRedirectUrl(currentUrl, location, allowedHosts)
                ?: throw SecurityException("Disallowed or invalid update redirect target")
            hops++
        }
    }
}

/** Bounded timeout for graceful session logout before launching apply-update.bat (well below its 120 s PID wait). */
const val UPDATE_LOGOUT_TIMEOUT_MS = 10_000L

/**
 * Self-update controller states (mirror cycle 76, C4 — the Android
 * UpdateController states, Swing-shaped). The Android
 * `NeedsInstallPermission` state has NO Windows analogue and is NOT
 * ported: Windows has no per-app install grant. The bridge's
 * equivalent is the apply-script launch-failure path in
 * [PcUpdateController.applyNow], which keeps the app running with an
 * error dialog — so a later reader must not "find" a missing state
 * here and invent one.
 */
sealed class PcUpdateState {
    object Idle : PcUpdateState()
    object Checking : PcUpdateState()
    data class UpToDate(val version: String) : PcUpdateState()
    data class Available(val release: PcReleaseInfo, val currentVersion: String) : PcUpdateState()
    data class Downloading(val release: PcReleaseInfo, val downloaded: Long, val total: Long) : PcUpdateState()
    data class ReadyToInstall(
        val release: PcReleaseInfo,
        val version: String,
        val installDir: File,
        val stagingDir: File,
        val zipFile: File,
        val installOnExit: Boolean = false,
    ) : PcUpdateState()
    data class Failed(val message: String, val release: PcReleaseInfo? = null) : PcUpdateState()
}

/** The session-window header's inline status line for a [PcUpdateState] (spec §5.4, the trunk's UpdateSettingsRow line). */
fun pcUpdateStatusText(state: PcUpdateState): String = when (state) {
    is PcUpdateState.Idle -> " "
    is PcUpdateState.Checking -> "Checking for updates…"
    is PcUpdateState.UpToDate -> "You're on the latest version — v${state.version}"
    is PcUpdateState.Available -> "Linkpoint ${state.release.tag} available"
    is PcUpdateState.Downloading -> "Downloading ${state.release.tag} — ${pcDownloadPercent(state.downloaded, state.total)}%"
    is PcUpdateState.ReadyToInstall ->
        if (state.installOnExit) "Linkpoint v${state.version} will install on exit"
        else "Linkpoint v${state.version} ready to install"
    is PcUpdateState.Failed -> "Update check failed — click to retry"
}

private fun defaultLaunchApplyScript(installDir: File, scriptText: String): Boolean {
    val script = File(installDir, "apply-update.bat")
    AtomicFiles.writeText(script, scriptText)
    AppLog.info("apply-update.bat written; launching handover script")
    return try {
        ProcessBuilder("cmd", "/c", "apply-update.bat")
            .directory(installDir)
            .start()
        true
    } catch (e: Exception) {
        AppLog.error("apply-update.bat could not be launched — update staged but NOT applied", e)
        false
    }
}

/**
 * Self-update controller (mirror cycle 76, C4 — the Android
 * UpdateController port, Swing-shaped). One instance per login window;
 * the session window shares its login window's instance (passed at
 * construction) and passes it back on logout so a staged update
 * survives logout without re-downloading. Network and extraction run
 * on daemon threads without blocking UI input; dialogs and state
 * notifications come back on the EDT.
 *
 *  - [checkAuto]: once per launch, 6 h throttle keyed on
 *    `AppConfig.updateLastCheckMs`, fully silent on failure (offline /
 *    rate-limited / skipped releases change nothing on screen). The
 *    check time is stamped when the check STARTS, so a failed check
 *    still counts as checked for the next six hours — the manual
 *    button always works.
 *  - [checkManual]: ignores the throttle and the skip list, reports
 *    UpToDate or plain-language Failed with Retry (or re-opens the
 *    ready prompt if an update is already staged).
 *  - [skip] records the tag; a newer tag is never hidden by a skip.
 *  - [dismiss] closes the gate (never during a download) and cleans up
 *    any dismissed staged update.
 *  - [cancelDownload] stops an in-flight download, deletes partial
 *    files, and returns to Idle.
 *  - [retry] re-downloads when the failure had a release, else
 *    re-checks.
 *  - [busy] blocks overlapping check/download, mirroring Android.
 */
/** Whether the update gate dialog should open once a newer release is found:
 *  manual checks always prompt; automatic checks respect [canShowPrompt]. */
fun shouldShowUpdateGatePrompt(manual: Boolean, canShowPrompt: Boolean): Boolean =
    manual || canShowPrompt

class PcUpdateController(
    private val getConfig: () -> AppConfig,
    private val saveConfig: (AppConfig) -> Unit,
    private val launchApplyScript: (File, String) -> Boolean = ::defaultLaunchApplyScript,
    private val exitApp: (Int) -> Unit = {
        AppConfig.flush()
        kotlin.system.exitProcess(it)
    },
    private val logoutTimeoutMs: Long = UPDATE_LOGOUT_TIMEOUT_MS,
    private val showErrorMessage: (java.awt.Component?, String, String) -> Unit = { owner, message, title ->
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(owner, message, title, JOptionPane.ERROR_MESSAGE)
        }
    },
) {
    @Volatile
    var state: PcUpdateState = PcUpdateState.Idle
        private set

    /** Inline status listener notified on the EDT after every state change. */
    var statusListener: ((PcUpdateState) -> Unit)? = null

    /**
     * Active session graceful shutdown hook registered by [SessionWindow]
     * on open and cleared on logout or window disposal. Invoked before
     * launching `apply-update.bat` and exiting when the user chooses
     * Restart now.
     */
    @Volatile
    private var sessionShutdownHook: ((timeoutMs: Long, onComplete: () -> Unit) -> Unit)? = null

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

    @Volatile
    var pendingInstallOnExit: Boolean = false
        private set

    private val applyInProgress = AtomicBoolean(false)

    fun registerSessionShutdownHook(hook: (timeoutMs: Long, onComplete: () -> Unit) -> Unit) {
        sessionShutdownHook = hook
    }

    fun clearSessionShutdownHook() {
        sessionShutdownHook = null
    }

    fun hasSessionShutdownHook(): Boolean = sessionShutdownHook != null

    fun busy(): Boolean = state is PcUpdateState.Checking || state is PcUpdateState.Downloading

    /** Is an automatic check due at [nowMs]? True when the last automatic check was at least six hours ago (or never). */
    fun shouldAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = getConfig().updateLastCheckMs
        return nowMs - last >= AUTO_CHECK_INTERVAL_MS
    }

    /** Automatic check (O-C76-4): call once, at login-window show, on a daemon thread — never blocks login.
     *  [canShowPrompt] is evaluated on the EDT before opening the update gate dialog so async checks
     *  do not interrupt an active login or pop up after the login window closes. */
    fun checkAuto(
        owner: java.awt.Component?,
        canShowPrompt: () -> Boolean = { true },
    ) {
        if (busy() || state is PcUpdateState.ReadyToInstall) return
        val now = System.currentTimeMillis()
        if (!shouldAutoCheck(now)) return
        saveConfig(getConfig().copy(updateLastCheckMs = now))
        runCheck(owner, manual = false, canShowPrompt = canShowPrompt)
    }

    /** Manual check: ignores the throttle and the skip list. Wired to both "Check for Updates" buttons. */
    fun checkManual(owner: java.awt.Component?) {
        if (busy()) return
        val ready = state as? PcUpdateState.ReadyToInstall
        if (ready != null) {
            promptReadyToInstall(owner)
            return
        }
        runCheck(owner, manual = true)
    }

    fun skip(tag: String) {
        saveConfig(getConfig().copy(updateSkippedTag = tag))
        pendingInstallOnExit = false
        setState(PcUpdateState.Idle)
    }

    fun dismiss() {
        if (state is PcUpdateState.Downloading) return
        val ready = state as? PcUpdateState.ReadyToInstall
        if (ready != null) {
            runCatching { ready.stagingDir.deleteRecursively() }
            runCatching { ready.zipFile.delete() }
        }
        pendingInstallOnExit = false
        setState(PcUpdateState.Idle)
    }

    /** Cancel an active background download, delete partial files, and return to Idle. */
    fun cancelDownload(): Boolean {
        if (state !is PcUpdateState.Downloading) return false
        activeCancelFlag?.set(true)
        activeCancelFlag = null
        pendingInstallOnExit = false
        setState(PcUpdateState.Idle)
        AppLog.info("update download cancelled by user")
        return true
    }

    /** Mark the verified staged update to be applied when the user exits naturally. */
    fun deferInstallOnExit(): Boolean {
        val ready = state as? PcUpdateState.ReadyToInstall ?: return false
        pendingInstallOnExit = true
        setState(ready.copy(installOnExit = true))
        AppLog.info("update ${ready.version} deferred to install on exit")
        return true
    }

    /**
     * Launch the deferred `apply-update.bat` in no-relaunch mode if the user
     * previously selected Install on exit. Called by `windowClosing` AFTER
     * graceful session teardown and `ChatHistoryArchiveStore.saveAll` finish.
     */
    fun applyDeferredOnExit(): Boolean {
        if (!pendingInstallOnExit) return false
        val ready = state as? PcUpdateState.ReadyToInstall ?: return false
        if (!applyInProgress.compareAndSet(false, true)) return false
        pendingInstallOnExit = false
        val scriptText = Updater.applyScriptText(
            ProcessHandle.current().pid(),
            ready.stagingDir.name,
            ready.zipFile.name,
            ready.version,
            relaunch = false,
        )
        rotateUpdateLog(ready.installDir)
        AppLog.info("update ${ready.version} staged; handing over to apply-update.bat on exit (no relaunch)")
        val launched = launchApplyScript(ready.installDir, scriptText)
        if (!launched) {
            applyInProgress.set(false)
        }
        return launched
    }

    /**
     * Immediately apply the staged update: if an active session shutdown hook
     * is registered, runs graceful session teardown (with bounded logout
     * timeout) first, then launches `apply-update.bat` (with relaunch) and
     * exits cleanly.
     */
    fun applyNow(owner: java.awt.Component?) {
        val ready = state as? PcUpdateState.ReadyToInstall ?: return
        if (!applyInProgress.compareAndSet(false, true)) return
        pendingInstallOnExit = false
        val performHandover = {
            val scriptText = Updater.applyScriptText(
                ProcessHandle.current().pid(),
                ready.stagingDir.name,
                ready.zipFile.name,
                ready.version,
                relaunch = true,
            )
            rotateUpdateLog(ready.installDir)
            AppLog.info("update ${ready.version} staged; handing over to apply-update.bat")
            val launched = launchApplyScript(ready.installDir, scriptText)
            if (launched) {
                AppLog.info("apply-update.bat launched; exiting so it can swap the files")
                exitApp(0)
            } else {
                applyInProgress.set(false)
                showErrorMessage(
                    owner,
                    "The update is downloaded, but the install script could not be started.\n" +
                        "Linkpoint will stay on $LINKPOINT_PC_VERSION. The staged update is kept in\n" +
                        "the update-staging folder — see linkpoint-pc.log for the launch error.",
                    "Update not applied",
                )
            }
        }
        val hook = sessionShutdownHook
        if (hook != null) {
            val completed = AtomicBoolean(false)
            hook(logoutTimeoutMs) {
                if (completed.compareAndSet(false, true)) {
                    performHandover()
                }
            }
        } else {
            performHandover()
        }
    }

    /** Show the ready-to-install choices for the currently staged update. */
    fun promptReadyToInstall(owner: java.awt.Component?) {
        val ready = state as? PcUpdateState.ReadyToInstall ?: return
        if (java.awt.GraphicsEnvironment.isHeadless()) return
        if (hasSessionShutdownHook()) {
            val options = arrayOf("Restart now", "Install on exit", "Later")
            val choice = JOptionPane.showOptionDialog(
                owner,
                "Linkpoint ${ready.version} is downloaded and verified.\n" +
                    "Restart now to install it after saving chat history and logging out, " +
                    "or choose Install on exit to apply it when you close Linkpoint.",
                "Update ready", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                null, options, options[0],
            )
            when (choice) {
                0 -> applyNow(owner)
                1 -> deferInstallOnExit()
                else -> Unit
            }
        } else {
            val options = arrayOf("Restart now", "Install on exit", "Dismiss")
            val choice = JOptionPane.showOptionDialog(
                owner,
                "Linkpoint ${ready.version} is downloaded and verified.\n" +
                    "Restart now to install it, install on exit, or dismiss the staged update.",
                "Update ready", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                null, options, options[0],
            )
            when (choice) {
                0 -> applyNow(owner)
                1 -> deferInstallOnExit()
                2 -> dismiss()
                else -> Unit
            }
        }
    }

    internal fun setReadyToInstallForTest(ready: PcUpdateState.ReadyToInstall) {
        pendingInstallOnExit = ready.installOnExit
        setState(ready)
    }

    internal fun setDownloadingForTest(release: PcReleaseInfo, downloaded: Long, total: Long): AtomicBoolean {
        val flag = AtomicBoolean(false)
        activeCancelFlag = flag
        setState(PcUpdateState.Downloading(release, downloaded, total))
        return flag
    }

    fun retry(owner: java.awt.Component?) {
        val failed = state as? PcUpdateState.Failed
        if (failed?.release != null) {
            downloadRelease(owner, failed.release)
        } else {
            checkManual(owner)
        }
    }

    private fun setState(next: PcUpdateState) {
        state = next
        val listener = statusListener
        if (listener != null) SwingUtilities.invokeLater { listener(next) }
    }

    private fun runCheck(
        owner: java.awt.Component?,
        manual: Boolean,
        canShowPrompt: () -> Boolean = { true },
    ) {
        setState(PcUpdateState.Checking)
        Thread {
            val release = Updater.fetchBestRelease()
            SwingUtilities.invokeLater {
                val skippedTag = getConfig().updateSkippedTag
                val skipped = skippedTag.isNotEmpty() && release?.tag == skippedTag
                when {
                    release == null -> {
                        setState(
                            PcUpdateState.Failed(
                                "Could not check for updates — the update server did not answer.",
                                null,
                            ),
                        )
                        if (manual) {
                            showUpdateFailedDialog(
                                owner,
                                "Could not check for updates — the update server did not answer.\n" +
                                    "Check your connection and try again.",
                            )
                        }
                    }
                    release.zip == null || !isNewerVersion(release.tag, LINKPOINT_PC_VERSION) -> {
                        setState(PcUpdateState.UpToDate(LINKPOINT_PC_VERSION))
                        if (manual) {
                            JOptionPane.showMessageDialog(
                                owner,
                                "You're up to date — this is Linkpoint $LINKPOINT_PC_VERSION, the newest release.", pcStr("pc.ui.check_for_updates"), JOptionPane.INFORMATION_MESSAGE,
                            )
                        }
                    }
                    skipped && !manual -> setState(PcUpdateState.Idle)
                    else -> {
                        setState(PcUpdateState.Available(release, LINKPOINT_PC_VERSION))
                        if (shouldShowUpdateGatePrompt(manual = manual, canShowPrompt = canShowPrompt())) {
                            showUpdateGateDialog(owner, release)
                        }
                    }
                }
            }
        }.apply { isDaemon = true; name = "linkpoint-update-check" }.start()
    }

    /** The trunk's three choices — Update now / Skip this version / Later — with the trunk's copy shape. */
    private fun showUpdateGateDialog(owner: java.awt.Component?, release: PcReleaseInfo) {
        val options = arrayOf("Update now", "Skip this version", "Later")
        val choice = JOptionPane.showOptionDialog(
            owner,
            "Linkpoint ${release.tag} is ready to install. You're on $LINKPOINT_PC_VERSION.\n" +
                (release.zip?.let { zip ->
                    "Download: ${zip.name}" +
                        (if (zip.sizeBytes > 0) " (${zip.sizeBytes / (1024 * 1024)} MB)" else "") + ".\n"
                } ?: "") +
                "The new build downloads from the project's GitHub releases and installs over this one — your settings are kept.",
            "Update available", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
            null, options, options[0],
        )
        when (choice) {
            0 -> downloadRelease(owner, release)
            1 -> skip(release.tag)
            else -> dismiss()
        }
    }

    /** Plain-language failure with Retry / Dismiss (the trunk's Failed state). */
    private fun showUpdateFailedDialog(owner: java.awt.Component?, message: String) {
        val options = arrayOf("Retry", "Dismiss")
        val choice = JOptionPane.showOptionDialog(
            owner, message, "Update failed", JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE,
            null, options, options[0],
        )
        if (choice == 0) retry(owner)
    }

    /**
     * Download [release] with size + SHA-256 verification, then hand
     * the swap to the apply script (the existing [downloadAndApply]
     * path). A release with no digest is refused here, before any
     * download — nothing is applied from an unverified download.
     */
    /**
     * O6 first-run marker + rollback (D-O6-6, pass 2), called once at
     * login-window show (the same point as [checkAuto]). The workable
     * in-app shape under the jpackage launcher (which cannot run
     * pre-launch logic — spec §8.2's honest limit): the app itself
     * evaluates the pending-update state the apply script left behind.
     * - The pending version IS running: it reached the login window,
     *   so it verifies itself — write its marker, clear the pending
     *   file, delete the kept previous zip (retention ends).
     * - A DIFFERENT version is running and the pending one never
     *   verified: the update did not start cleanly — offer rollback
     *   to the kept zip. Never automatic, never on the new version's
     *   first launch (that launch is this code running AS the pending
     *   version, which is the VERIFY arm).
     */
    private fun resetPendingUpdateConfig() {
        runCatching {
            val current = getConfig()
            if (current.updatePendingVersion.isNotEmpty() || current.updateAttempts != 0) {
                saveConfig(current.copy(updatePendingVersion = "", updateAttempts = 0))
            }
        }
    }

    fun handleFirstRunAndRollback(owner: java.awt.Component?) {
        val dir = AppDataPaths.installDir()
        rotateUpdateLog(dir)
        val pending = PcPendingUpdate.read(dir)
        if (pending == null) {
            PcFirstRunMarker.write(dir, LINKPOINT_PC_VERSION)
            PcPendingUpdate.cleanupArtifacts(dir)
            resetPendingUpdateConfig()
            return
        }
        val verifiedAtEntry = PcFirstRunMarker.isVerified(dir, pending)
        val backupDir = File(dir, PcPendingUpdate.BACKUP_DIR_NAME)
        when (rollbackDecision(LINKPOINT_PC_VERSION, pending, verifiedAtEntry)) {
            PcRollbackDecision.VERIFY -> {
                // Audit predicate (V-O6-7): the offer comes only on a
                // REPEAT unverified launch - attempts >= 2 stamped in
                // main() before any window - never pre-empting the
                // first launch, and only when a rollback source (the
                // update-rollback/ backup of the previous version)
                // actually exists.
                val cfg = getConfig()
                val attempts = if (cfg.updatePendingVersion == pending) cfg.updateAttempts else 0
                if (!verifiedAtEntry && attempts >= 2 && backupDir.isDirectory) {
                    val choice = JOptionPane.showOptionDialog(
                        owner,
                        "Linkpoint $pending has started $attempts times without a verified launch.\n" +
                            "Roll back to the previous version (kept in ${PcPendingUpdate.BACKUP_DIR_NAME}), or keep starting $pending?",
                        "Update did not start cleanly", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE,
                        null, arrayOf("Roll back", "Keep starting $pending"), "Keep starting $pending",
                    )
                    if (choice == JOptionPane.YES_OPTION) {
                        rollbackToBackup(owner, dir, backupDir)
                        return
                    }
                    AppLog.info("update $pending: rollback offered at attempt $attempts and declined; verifying this launch")
                }
                PcFirstRunMarker.write(dir, pending)
                PcPendingUpdate.cleanupArtifacts(dir)
                saveConfig(cfg.copy(updatePendingVersion = "", updateAttempts = 0))
                AppLog.info("update $pending verified on first run; kept copy and rollback backup released")
            }
            PcRollbackDecision.OFFER_ROLLBACK -> {
                AppLog.info("update $pending never verified; running $LINKPOINT_PC_VERSION, rollback backup ${if (backupDir.isDirectory) "present" else "MISSING"}")
                if (!backupDir.isDirectory) {
                    // No rollback source exists (the backup is the only
                    // faithful source - the kept zip IS the unverified
                    // version). Clear the record and any stray artifacts
                    // rather than offer a rollback that cannot restore anything.
                    PcPendingUpdate.cleanupArtifacts(dir)
                    resetPendingUpdateConfig()
                    return
                }
                val choice = JOptionPane.showOptionDialog(
                    owner,
                    "Linkpoint $pending was installed but never started cleanly.\n" +
                        "You are running $LINKPOINT_PC_VERSION. Restore the kept previous version?",
                    "Update did not start", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, arrayOf("Restore previous version", "Keep current"), "Keep current",
                )
                if (choice == JOptionPane.YES_OPTION) {
                    rollbackToBackup(owner, dir, backupDir)
                } else {
                    PcPendingUpdate.cleanupArtifacts(dir)
                    resetPendingUpdateConfig()
                    AppLog.info("rollback declined by the user; pending-update record and rollback artifacts cleared")
                }
            }
            PcRollbackDecision.NONE -> Unit
        }
    }

    /** Hand the restore of the update-rollback/ backup to its script and exit. */
    private fun rollbackToBackup(owner: java.awt.Component?, dir: File, backupDir: File) {
        rotateUpdateLog(dir)
        val launched = launchRollbackScript(dir, backupDir)
        if (launched) {
            AppLog.info("rollback to the kept previous version launched; exiting so it can restore the files")
            AppConfig.flush()
            kotlin.system.exitProcess(0)
        } else {
            JOptionPane.showMessageDialog(
                owner,
                "The rollback script could not be started — nothing was changed.",
                "Rollback not applied", JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    /**
     * Download [release], verify size + SHA-256, and extract into
     * `update-staging/` on a background thread without blocking the UI.
     * Transitions to [PcUpdateState.ReadyToInstall] on success so the user
     * can restart now or install on exit.
     */
    fun downloadRelease(owner: java.awt.Component?, release: PcReleaseInfo) {
        if (busy()) return
        val info = release.toUpdateInfo()
        if (info == null) {
            val message =
                "Linkpoint ${release.tag} could not be verified — the release has no SHA-256 digest to check the download against.\n" +
                    "Nothing was changed."
            setState(PcUpdateState.Failed(message, release))
            showUpdateFailedDialog(owner, message)
            return
        }
        if (!isValidReleaseVersion(info.version)) {
            AppLog.info("update refused: invalid release version '${info.version}'")
            setState(PcUpdateState.Failed("Update refused: invalid release version.", release))
            return
        }
        val hostArch = normalizePcArch()
        if (hostArch == null || !isAssetCompatibleWithArch(info.downloadUrl, hostArch)) {
            AppLog.info(
                "update refused: download URL '${info.downloadUrl}' is not compatible with host architecture '${hostArch ?: System.getProperty("os.arch")}'",
            )
            setState(PcUpdateState.Failed("Update refused: incompatible target architecture.", release))
            return
        }
        val installDir = AppDataPaths.installDir()
        val zipFile = File(installDir, "linkpoint-update-${info.version}.zip")
        val zipInsideInstallDir = runCatching {
            zipFile.canonicalFile.parentFile == installDir.canonicalFile
        }.getOrDefault(false)
        if (!zipInsideInstallDir) {
            AppLog.info("update refused: zip path escapes install directory")
            setState(PcUpdateState.Failed("Update refused: zip path escapes install directory.", release))
            return
        }
        val stagingDir = File(installDir, "update-staging")
        val expectedSizeBytes = release.zip?.sizeBytes ?: -1L
        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        pendingInstallOnExit = false
        setState(PcUpdateState.Downloading(release, 0, expectedSizeBytes))
        Thread {
            var ok = Updater.download(
                info.downloadUrl,
                zipFile,
                onProgress = {},
                onBytes = { done, total ->
                    if (!cancelFlag.get()) {
                        setState(PcUpdateState.Downloading(release, done, total))
                    }
                },
                isCancelled = { cancelFlag.get() },
            )
            if (cancelFlag.get()) {
                runCatching { zipFile.delete() }
                runCatching { stagingDir.deleteRecursively() }
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
                setState(PcUpdateState.Idle)
                return@Thread
            }
            if (ok && expectedSizeBytes >= 0 && zipFile.length() != expectedSizeBytes) {
                AppLog.info(
                    "update download size mismatch — got ${zipFile.length()} bytes, expected $expectedSizeBytes — refusing to apply it",
                )
                zipFile.delete()
                ok = false
            }
            if (ok && !cancelFlag.get() && sha256Hex(zipFile) != info.sha256) {
                AppLog.info("update download failed its SHA-256 check — refusing to apply it")
                zipFile.delete()
                ok = false
            }
            if (ok && !cancelFlag.get()) {
                val payloadViolations = payloadStateViolationsInZip(zipFile)
                if (payloadViolations.isNotEmpty()) {
                    AppLog.info(
                        "update download failed payload audit (${payloadViolations.size} disallowed entry/entries, first=${payloadViolations.first()}) — refusing to apply it",
                    )
                    zipFile.delete()
                    ok = false
                }
            }
            if (ok && !cancelFlag.get()) {
                ok = Updater.extractZip(zipFile, stagingDir)
            }
            if (cancelFlag.get()) {
                runCatching { zipFile.delete() }
                runCatching { stagingDir.deleteRecursively() }
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
                setState(PcUpdateState.Idle)
                return@Thread
            }
            val staged = ok
            SwingUtilities.invokeLater {
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
                if (cancelFlag.get()) {
                    runCatching { zipFile.delete() }
                    runCatching { stagingDir.deleteRecursively() }
                    setState(PcUpdateState.Idle)
                    return@invokeLater
                }
                if (!staged) {
                    runCatching { zipFile.delete() }
                    runCatching { stagingDir.deleteRecursively() }
                    val message =
                        "The update could not be downloaded or did not verify — nothing was changed.\n" +
                            "Your current Linkpoint $LINKPOINT_PC_VERSION is untouched."
                    setState(
                        PcUpdateState.Failed(
                            "The update could not be downloaded or did not verify — nothing was changed.",
                            release,
                        ),
                    )
                    showUpdateFailedDialog(owner, message)
                } else {
                    val ready = PcUpdateState.ReadyToInstall(
                        release = release,
                        version = info.version,
                        installDir = installDir,
                        stagingDir = stagingDir,
                        zipFile = zipFile,
                        installOnExit = false,
                    )
                    AppLog.info("update ${info.version} downloaded, verified, and staged in ${stagingDir.name}")
                    setState(ready)
                    promptReadyToInstall(owner)
                }
            }
        }.apply { isDaemon = true; name = "linkpoint-update-download" }.start()
    }
}

    /**
     * The rollback handover script (O6 pass 2): same wait/copy/relaunch
     * pins as [applyScriptText], restoring the update-rollback/ backup
     * of the PREVIOUS version over the install root. Deliberately has
     * NO backup step (backing up here would overwrite the good copy
     * with the broken version) and NO zip handling; it clears the
     * pending-update record so the restored version starts clean.
     */
    fun rollbackScriptText(pid: Long, backupDirName: String): String {
        require(isSafeSingleSegmentName(backupDirName)) { "Unsafe backup directory name: $backupDirName" }
        return buildString {
        appendLine("@echo off")
        appendLine("setlocal")
        appendLine("cd /d \"%~dp0\"")
        appendLine("set PID=$pid")
        appendLine("set LOG=update-apply.log")
        appendLine("echo [%DATE% %TIME%] rollback: waiting for PID %PID% to exit >> \"%LOG%\"")
        appendLine("set /a WAITS=0")
        appendLine(":waitloop")
        appendLine("tasklist /FI \"PID eq %PID%\" /NH 2>nul | findstr /C:\" %PID% \" >nul")
        appendLine("if errorlevel 1 goto apply")
        appendLine("set /a WAITS+=1")
        appendLine("if %WAITS% GEQ 120 goto giveup")
        appendLine("ping -n 2 127.0.0.1 >nul")
        appendLine("goto waitloop")
        appendLine(":giveup")
        appendLine("echo [%DATE% %TIME%] rollback: PID %PID% still running after %WAITS% seconds - rollback NOT applied, backup kept >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":apply")
        appendLine("echo [%DATE% %TIME%] rollback: PID %PID% exited; mirror-restoring the kept previous version >> \"%LOG%\"")
        appendLine("set /a TRIES=0")
        appendLine(":copyloop")
        appendLine("set /a TRIES+=1")
        appendLine("ver >nul")
        appendLine("if exist \"$backupDirName\\app\" robocopy \"$backupDirName\\app\" \"app\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto copyretry")
        appendLine("if exist \"$backupDirName\\runtime\" robocopy \"$backupDirName\\runtime\" \"runtime\" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> \"%LOG%\" 2>&1")
        appendLine("if %ERRORLEVEL% GEQ 8 goto copyretry")
        appendLine("if exist \"$backupDirName\\LinkpointPC.exe\" (copy /Y \"$backupDirName\\LinkpointPC.exe\" \"LinkpointPC.exe\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("if exist \"$backupDirName\\LinkpointPC.bat\" (copy /Y \"$backupDirName\\LinkpointPC.bat\" \"LinkpointPC.bat\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("if exist \"$backupDirName\\README.txt\" (copy /Y \"$backupDirName\\README.txt\" \"README.txt\" >> \"%LOG%\" 2>&1 || goto copyretry)")
        appendLine("goto copied")
        appendLine(":copyretry")
        appendLine("echo [%DATE% %TIME%] rollback: mirror restore attempt %TRIES% failed >> \"%LOG%\"")
        appendLine("if %TRIES% GEQ 5 goto copyfailed")
        appendLine("ping -n 3 127.0.0.1 >nul")
        appendLine("goto copyloop")
        appendLine(":copyfailed")
        appendLine("echo [%DATE% %TIME%] rollback: mirror restore FAILED after %TRIES% attempts - rollback NOT applied, backup kept for inspection >> \"%LOG%\"")
        appendLine("goto end")
        appendLine(":copied")
        appendLine("echo [%DATE% %TIME%] rollback: restore complete on attempt %TRIES%; cleaning up and relaunching >> \"%LOG%\"")
        appendLine("del /F /Q \"${PcPendingUpdate.FILE_NAME}\" 2>nul")
        appendLine("del /F /Q \"${PcPendingUpdate.KEPT_ZIP_NAME}\" 2>nul")
        appendLine("rmdir /S /Q \"$backupDirName\"")
        appendLine("if exist \"LinkpointPC.exe\" (start \"\" \"LinkpointPC.exe\") else (start \"\" \"LinkpointPC.bat\" --from-updater)")
        appendLine("echo [%DATE% %TIME%] rollback: previous version restored and relaunched >> \"%LOG%\"")
        appendLine("(goto) 2>nul & del /F /Q \"%~f0\"")
        appendLine(":end")
        }
    }

    /** True when a pre-window crash can offer rollback to [PcPendingUpdate.BACKUP_DIR_NAME]. */
    fun canOfferPreWindowRollback(dir: File): Boolean =
        PcPendingUpdate.read(dir) != null && File(dir, PcPendingUpdate.BACKUP_DIR_NAME).isDirectory

    /** Write and launch `apply-update.bat` using [rollbackScriptText] to restore [backupDir]. */
    fun launchRollbackScript(dir: File, backupDir: File): Boolean {
        val script = File(dir, "apply-update.bat")
        if (!AtomicFiles.writeText(script, rollbackScriptText(ProcessHandle.current().pid(), backupDir.name))) {
            AppLog.info("rollback: apply-update.bat could not be written")
            return false
        }
        return try {
            ProcessBuilder("cmd", "/c", "apply-update.bat").directory(dir).start()
            true
        } catch (e: Exception) {
            AppLog.error("rollback: apply-update.bat could not be launched", e)
            false
        }
    }

// ---- O6 first-run marker + kept-copy rollback (D-O6-6, pass 2) ---------------
//
// Spec: hidden_files/o6-self-updating-exe-spec.md §8.2. Semantics pinned
// there, filename chosen here: the marker is
// `linkpoint-first-run-<version>.marker` in the install dir, written at
// login-window show. The jpackage launcher cannot run pre-launch logic,
// so the check lives in the app (PcUpdateController.handleFirstRunAndRollback)
// and in the apply script (which leaves the pending-update record and
// keeps the previous zip instead of deleting it).

const val UPDATE_APPLY_LOG_NAME: String = "update-apply.log"

/**
 * Rotate `update-apply.log` in [dir] when it exceeds [maxBytes], keeping a
 * single backup as `update-apply.log.1` (mirroring [AppLog]). Never throws.
 */
fun rotateUpdateLog(dir: File, maxBytes: Long = 1024L * 1024L): Boolean {
    return runCatching {
        if (maxBytes <= 0L) return@runCatching false
        val logFile = File(dir, UPDATE_APPLY_LOG_NAME)
        if (!logFile.isFile || logFile.length() <= maxBytes) return@runCatching false
        val backup = File(dir, "$UPDATE_APPLY_LOG_NAME.1")
        runCatching { if (backup.exists()) backup.delete() }
        if (!logFile.renameTo(backup)) {
            logFile.writeText("")
        }
        true
    }.getOrDefault(false)
}

/** The first-run marker: a version's claim "I launched far enough to show login". */
object PcFirstRunMarker {
    private const val PREFIX: String = "linkpoint-first-run-"
    private const val SUFFIX: String = ".marker"

    fun fileName(version: String): String {
        require(isValidReleaseVersion(version)) { "Invalid release version: $version" }
        return "$PREFIX$version$SUFFIX"
    }
    fun markerFile(dir: File, version: String): File {
        require(isValidReleaseVersion(version)) { "Invalid release version: $version" }
        val file = File(dir, fileName(version))
        require(file.canonicalFile.parentFile == dir.canonicalFile) {
            "Marker path escapes directory for version: $version"
        }
        return file
    }
    fun isVerified(dir: File, version: String): Boolean = markerFile(dir, version).isFile
    fun write(dir: File, version: String): Boolean {
        val target = markerFile(dir, version)
        val written = AtomicFiles.writeText(target, version + "\n")
        if (written) {
            runCatching {
                dir.listFiles { f ->
                    f.isFile &&
                        f.name.startsWith(PREFIX) &&
                        f.name.endsWith(SUFFIX) &&
                        f.name != target.name
                }?.forEach { old ->
                    runCatching { old.delete() }
                }
            }
        }
        return written
    }
}

/** The pending-update record the apply script leaves for the new version. */
object PcPendingUpdate {
    const val FILE_NAME: String = "linkpoint-pending-update.txt"
    /** The kept downloaded zip (the NEW version's artifact, kept for inspection). */
    const val KEPT_ZIP_NAME: String = "linkpoint-previous-update.zip"
    /** The apply script's backup of the PREVIOUS version's shipped files - the rollback source. */
    const val BACKUP_DIR_NAME: String = "update-rollback"

    fun read(dir: File): String? =
        runCatching {
            File(dir, FILE_NAME)
                .takeIf { it.isFile }
                ?.readText()
                ?.trim()
                ?.takeIf { isValidReleaseVersion(it) }
        }.getOrNull()

    fun clear(dir: File) {
        runCatching { File(dir, FILE_NAME).delete() }
    }

    /**
     * Delete all resolved pending-update artifacts (`linkpoint-pending-update.txt`,
     * `linkpoint-previous-update.zip`, and `update-rollback/` recursively). Never throws.
     */
    fun cleanupArtifacts(dir: File) {
        clear(dir)
        runCatching { File(dir, KEPT_ZIP_NAME).takeIf { it.exists() }?.delete() }
        runCatching { File(dir, BACKUP_DIR_NAME).takeIf { it.exists() }?.deleteRecursively() }
    }
}

enum class PcRollbackDecision { NONE, VERIFY, OFFER_ROLLBACK }

/**
 * The rollback decision, pure (spec §8.2): the FIRST launch of a new
 * version is always attempted — running AS the pending version is
 * VERIFY, never a rollback offer. A rollback is offered only when a
 * different version is running, a pending record exists, and that
 * pending version never wrote its marker.
 */
fun rollbackDecision(runningVersion: String, pendingVersion: String?, pendingVerified: Boolean): PcRollbackDecision =
    when {
        pendingVersion == null -> PcRollbackDecision.NONE
        pendingVersion == runningVersion -> PcRollbackDecision.VERIFY
        pendingVerified -> PcRollbackDecision.NONE
        else -> PcRollbackDecision.OFFER_ROLLBACK
    }

/**
 * The pending-update attempt counter (O6 pass 2, audit L6). Stamped
 * EARLY - in main(), before any window exists - so launches that die
 * before the login window still count. A launch counts when the
 * pending record names the running version and its first-run marker
 * is absent. Persisted through AppConfig (updatePendingVersion /
 * updateAttempts keys in linkpoint-pc.properties, itself a NEVER row
 * the updater cannot overwrite).
 */
object PcUpdateAttempts {
    fun stamp(dir: File, config: AppConfig): AppConfig {
        val pending = PcPendingUpdate.read(dir) ?: return config
        if (pending != LINKPOINT_PC_VERSION) return config
        if (PcFirstRunMarker.isVerified(dir, pending)) return config
        val attempts = if (config.updatePendingVersion == pending) config.updateAttempts + 1 else 1
        val updated = config.copy(updatePendingVersion = pending, updateAttempts = attempts)
        updated.save()
        AppLog.info("update $pending: unverified launch attempt $attempts")
        return updated
    }
}

/** V-O6-4 (spec S4.2 rule 4): a downloaded .exe must start with the MZ header. */
fun isExeHeader(bytes: ByteArray): Boolean =
    bytes.size >= 2 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()

/**
 * V-O6-8 (spec S7, R-O6-1): allowlist of shipped binary roots permitted
 * inside a release zip payload (`LinkpointPC.exe`, `LinkpointPC.bat`,
 * `README.txt`, `app/`, `runtime/`). Any entry outside this allowlist —
 * including all 30 user-state stores, `linkpoint-pc.log.1`, updater
 * scripts/rollback dirs, or path-traversal segments — is flagged as a
 * violation.
 */
val UPDATE_ALLOWED_ROOT_FILES: Set<String> = setOf(
    "linkpointpc.exe",
    "linkpointpc.bat",
    "readme.txt",
)

val UPDATE_ALLOWED_ROOT_DIRS: Set<String> = setOf(
    "app",
    "runtime",
)

fun isAllowedPayloadEntry(name: String): Boolean {
    var normalized = name.replace('\\', '/')
    while (normalized.startsWith("/")) normalized = normalized.removePrefix("/")
    while (normalized.startsWith("./")) normalized = normalized.removePrefix("./")
    val isDirEntry = normalized.endsWith("/")
    val segments = normalized.split('/').filter { it.isNotEmpty() }
    if (segments.isEmpty()) return false
    if (segments.any { it == "." || it == ".." }) return false
    val root = segments[0].lowercase()
    if (segments.size == 1) {
        return if (isDirEntry) root in UPDATE_ALLOWED_ROOT_DIRS else root in UPDATE_ALLOWED_ROOT_FILES
    }
    return root in UPDATE_ALLOWED_ROOT_DIRS
}

fun payloadStateViolations(payloadNames: Collection<String>): List<String> =
    payloadNames.filterNot { isAllowedPayloadEntry(it) }

/**
 * Inspects a real release `.zip` archive on disk and returns every
 * disallowed entry name (or a sentinel error if the archive is missing,
 * unreadable, or empty). Never throws.
 */
fun payloadStateViolationsInZip(zipFile: File): List<String> = runCatching {
    if (!zipFile.isFile) return listOf("<missing-zip: ${zipFile.name}>")
    java.util.zip.ZipFile(zipFile).use { zf ->
        val names = zf.entries().asSequence().map { it.name }.toList()
        if (names.isEmpty()) return listOf("<empty-zip: ${zipFile.name}>")
        payloadStateViolations(names)
    }
}.getOrElse { listOf("<unreadable-zip: ${zipFile.name}>") }
