package app.linkpoint.pc

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Parsed command-line arguments for Linkpoint PC.
 *
 * Supports:
 * - `--selftest`
 * - `--register-protocols` / `--unregister-protocols`
 * - `--slurl <url>` / `--slurl=<url>`
 * - bare positional URI matching `secondlife://`, `sl://`, or `hop://`
 */
data class PcLaunchArgs(
    val selftest: Boolean = false,
    val registerProtocols: Boolean = false,
    val unregisterProtocols: Boolean = false,
    val slurl: String? = null,
)

/**
 * Returns true if [raw] begins with one of the registered viewer URI schemes
 * (`secondlife://`, `sl://`, or `hop://`), case-insensitively.
 */
fun isExternalSlurlScheme(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.startsWith("secondlife://", ignoreCase = true) ||
        trimmed.startsWith("sl://", ignoreCase = true) ||
        trimmed.startsWith("hop://", ignoreCase = true)
}

/**
 * Pure CLI parser for [main]. Accepts `--slurl <url>`, `--slurl=<url>`,
 * bare positional `secondlife://` / `sl://` / `hop://` URIs, plus
 * `--selftest`, `--register-protocols`, and `--unregister-protocols`.
 */
fun parseLaunchArgs(args: Array<String>): PcLaunchArgs {
    var selftest = false
    var registerProtocols = false
    var unregisterProtocols = false
    var slurl: String? = null
    var i = 0
    while (i < args.size) {
        val arg = args[i]
        when {
            arg == "--selftest" -> selftest = true
            arg == "--register-protocols" -> registerProtocols = true
            arg == "--unregister-protocols" -> unregisterProtocols = true
            arg == "--slurl" -> {
                val next = args.getOrNull(i + 1)
                if (next != null) {
                    slurl = next
                    i += 1
                }
            }
            arg.startsWith("--slurl=", ignoreCase = false) -> {
                val value = arg.substring("--slurl=".length)
                if (value.isNotEmpty()) slurl = value
            }
            !arg.startsWith("-") && slurl == null && isExternalSlurlScheme(arg) -> {
                slurl = arg.trim()
            }
        }
        i += 1
    }
    return PcLaunchArgs(
        selftest = selftest,
        registerProtocols = registerProtocols,
        unregisterProtocols = unregisterProtocols,
        slurl = slurl,
    )
}

// ---------------------------------------------------------------------------
// Per-user Windows HKCU protocol registration
// ---------------------------------------------------------------------------

/** Ownership state of a single URI scheme in HKCU\Software\Classes. */
enum class PcSchemeRegistrationState {
    /** Registered under HKCU and pointing at the current executable path. */
    REGISTERED_CURRENT,
    /** Registered under HKCU to Linkpoint PC, but at a different (moved) path. */
    REGISTERED_MOVED,
    /** Registered under HKCU or HKCR to a different application (e.g. Firestorm). */
    OWNED_BY_OTHER,
    /** No handler registered for this scheme. */
    UNREGISTERED,
}

data class PcProtocolStatusReport(
    val exePath: String,
    val supportedOnOs: Boolean,
    val schemes: Map<String, PcSchemeRegistrationState>,
) {
    fun summaryLine(): String {
        if (!supportedOnOs) return "Protocol registration is only supported on Windows."
        val values = schemes.values
        return when {
            values.isNotEmpty() && values.all { it == PcSchemeRegistrationState.REGISTERED_CURRENT } ->
                "Registered for this install (${schemes.keys.joinToString(", ")})"
            values.any { it == PcSchemeRegistrationState.REGISTERED_MOVED } ->
                "Registered to a different folder (portable install moved) — click Register to update"
            values.all { it == PcSchemeRegistrationState.UNREGISTERED } ->
                "Not registered"
            values.all { it == PcSchemeRegistrationState.OWNED_BY_OTHER } ->
                "Owned by another application"
            else -> {
                val parts = schemes.entries.joinToString(", ") { (k, v) ->
                    val label = when (v) {
                        PcSchemeRegistrationState.REGISTERED_CURRENT -> "registered"
                        PcSchemeRegistrationState.REGISTERED_MOVED -> "moved"
                        PcSchemeRegistrationState.OWNED_BY_OTHER -> "other app"
                        PcSchemeRegistrationState.UNREGISTERED -> "unregistered"
                    }
                    "$k: $label"
                }
                "Mixed ($parts)"
            }
        }
    }
}

data class PcProtocolOpResult(
    val ok: Boolean,
    val affectedSchemes: List<String>,
    val skippedSchemes: List<String> = emptyList(),
    val message: String,
)

/**
 * Abstraction over Windows Registry access so registration logic is 100%
 * testable on Linux and Windows without mutating the host registry.
 */
interface WindowsRegistryBackend {
    val isWindows: Boolean
    fun queryCommand(root: String, scheme: String): String?
    fun importRegFile(regContent: String): Boolean
    fun deleteHkcuScheme(scheme: String): Boolean

    /**
     * Registers [schemes] under `HKCU\Software\Classes` pointing at [exePath].
     * Defaults to delegating to [importRegFile] so existing test fakes keep working;
     * live JNA backends override this to write keys directly in-process.
     */
    fun registerSchemes(exePath: String, schemes: List<String>): Boolean =
        importRegFile(PcProtocolRegistrar.buildRegisterRegFile(exePath, schemes))
}

/**
 * In-process Windows Registry backend using bundled JNA (`Advapi32Util` and
 * `WinReg`) with zero `reg.exe` subprocesses or temporary `.reg` files.
 */
object JnaWindowsRegistryBackend : WindowsRegistryBackend {
    private const val HKCU_CLASSES_SUBKEY = "Software\\Classes"

    override val isWindows: Boolean
        get() = System.getProperty("os.name", "").contains("Windows", ignoreCase = true)

    override fun queryCommand(root: String, scheme: String): String? {
        if (!isWindows || scheme.isBlank() || scheme.contains('\\')) return null
        val (hkey, subKey) = when (root) {
            PcProtocolRegistrar.HKCU_CLASSES_ROOT ->
                WinReg.HKEY_CURRENT_USER to "$HKCU_CLASSES_SUBKEY\\$scheme\\shell\\open\\command"
            PcProtocolRegistrar.HKCR_ROOT ->
                WinReg.HKEY_CLASSES_ROOT to "$scheme\\shell\\open\\command"
            else -> return null
        }
        return try {
            val value = Advapi32Util.registryGetValue(hkey, subKey, "")
            (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    override fun registerSchemes(exePath: String, schemes: List<String>): Boolean {
        if (!isWindows) return false
        if (schemes.isEmpty()) return true
        val command = PcProtocolRegistrar.formatRegistryCommand(exePath)
        val icon = "$exePath,0"
        return try {
            for (scheme in schemes) {
                if (scheme.isBlank() || scheme.contains('\\')) continue
                val baseKey = "$HKCU_CLASSES_SUBKEY\\$scheme"
                val desc = PcProtocolRegistrar.schemeDescription(scheme)
                Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, baseKey)
                Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, baseKey, "", desc)
                Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, baseKey, "URL Protocol", "")

                val iconKey = "$baseKey\\DefaultIcon"
                Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, iconKey)
                Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, iconKey, "", icon)

                val commandKey = "$baseKey\\shell\\open\\command"
                Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, commandKey)
                Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, commandKey, "", command)
            }
            true
        } catch (e: Exception) {
            AppLog.error("protocol: JNA registry write failed", e)
            false
        } catch (e: LinkageError) {
            AppLog.error("protocol: JNA registry native linkage failed on write", e)
            false
        }
    }

    override fun importRegFile(regContent: String): Boolean {
        if (!isWindows) return false
        return try {
            var currentSubKey: String? = null
            for (rawLine in regContent.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("Windows Registry Editor")) {
                    continue
                }
                if (line.startsWith("[") && line.endsWith("]")) {
                    val section = line.substring(1, line.length - 1)
                    if (section.startsWith("HKEY_CURRENT_USER\\", ignoreCase = true)) {
                        currentSubKey = section.substring("HKEY_CURRENT_USER\\".length)
                        Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, currentSubKey)
                    } else {
                        currentSubKey = null
                    }
                    continue
                }
                val subKey = currentSubKey ?: continue
                when {
                    line.startsWith("@=\"") && line.endsWith("\"") -> {
                        val value = unescapeRegString(line.substring(3, line.length - 1))
                        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, subKey, "", value)
                    }
                    line.startsWith("\"") && line.endsWith("\"") -> {
                        val eqIdx = line.indexOf("\"=\"")
                        if (eqIdx > 0) {
                            val name = unescapeRegString(line.substring(1, eqIdx))
                            val value = unescapeRegString(line.substring(eqIdx + 3, line.length - 1))
                            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, subKey, name, value)
                        }
                    }
                }
            }
            true
        } catch (e: Exception) {
            AppLog.error("protocol: JNA reg import failed", e)
            false
        } catch (e: LinkageError) {
            AppLog.error("protocol: JNA reg import native linkage failed", e)
            false
        }
    }

    override fun deleteHkcuScheme(scheme: String): Boolean {
        if (!isWindows || scheme.isBlank() || scheme.contains('\\')) return false
        val keyPath = "$HKCU_CLASSES_SUBKEY\\$scheme"
        return try {
            if (!Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, keyPath)) return false
            deleteKeyTree(WinReg.HKEY_CURRENT_USER, keyPath)
            true
        } catch (e: Exception) {
            AppLog.error("protocol: JNA registry delete failed for $scheme", e)
            false
        } catch (e: LinkageError) {
            AppLog.error("protocol: JNA registry native linkage failed on delete for $scheme", e)
            false
        }
    }

    private fun deleteKeyTree(root: WinReg.HKEY, keyPath: String) {
        if (!Advapi32Util.registryKeyExists(root, keyPath)) return
        for (child in Advapi32Util.registryGetKeys(root, keyPath)) {
            deleteKeyTree(root, "$keyPath\\$child")
        }
        Advapi32Util.registryDeleteKey(root, keyPath)
    }

    internal fun unescapeRegString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                if (next == '\\' || next == '"') {
                    sb.append(next)
                    i += 2
                    continue
                }
            }
            sb.append(ch)
            i += 1
        }
        return sb.toString()
    }
}

/**
 * Live Windows Registry backend using built-in `reg.exe` (no elevation needed
 * for `HKEY_CURRENT_USER\Software\Classes`).
 */
object RegExeRegistryBackend : WindowsRegistryBackend {
    override val isWindows: Boolean
        get() = System.getProperty("os.name", "").contains("Windows", ignoreCase = true)

    override fun queryCommand(root: String, scheme: String): String? {
        if (!isWindows) return null
        val key = "$root\\$scheme\\shell\\open\\command"
        return runCatching {
            val proc = ProcessBuilder("reg", "query", key, "/ve")
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return null
            }
            if (proc.exitValue() != 0) return null
            parseRegQueryDefaultValue(output)
        }.getOrNull()
    }

    internal fun resolveRegTempDir(): File {
        val preferred = AppDataPaths.file("temp")
        if (!preferred.exists()) {
            preferred.mkdirs()
        }
        if (preferred.isDirectory) {
            return preferred
        }
        val fallback = AppDataPaths.dataDir()
        if (!fallback.exists()) {
            fallback.mkdirs()
        }
        return fallback
    }

    internal fun writeTempRegFile(regContent: String): File {
        val tempDir = resolveRegTempDir()
        val temp = File.createTempFile("linkpoint-protocols-", ".reg", tempDir)
        try {
            val crlf = regContent.replace("\r\n", "\n").replace("\n", "\r\n")
            val utf16 = crlf.toByteArray(Charsets.UTF_16LE)
            temp.outputStream().use { out ->
                // UTF-16LE BOM required by Windows Registry Editor Version 5.00
                out.write(0xFF)
                out.write(0xFE)
                out.write(utf16)
            }
            return temp
        } catch (e: Exception) {
            runCatching { temp.delete() }
            throw e
        }
    }

    override fun importRegFile(regContent: String): Boolean {
        if (!isWindows) return false
        var temp: File? = null
        return try {
            temp = writeTempRegFile(regContent)
            val proc = ProcessBuilder("reg", "import", temp.absolutePath)
                .redirectErrorStream(true)
                .start()
            proc.inputStream.readBytes()
            if (!proc.waitFor(10, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return false
            }
            proc.exitValue() == 0
        } catch (e: Exception) {
            AppLog.error("protocol: reg import failed", e)
            false
        } finally {
            runCatching { temp?.delete() }
        }
    }

    override fun deleteHkcuScheme(scheme: String): Boolean {
        if (!isWindows) return false
        val key = "${PcProtocolRegistrar.HKCU_CLASSES_ROOT}\\$scheme"
        return runCatching {
            val proc = ProcessBuilder("reg", "delete", key, "/f")
                .redirectErrorStream(true)
                .start()
            proc.inputStream.readBytes()
            if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return false
            }
            proc.exitValue() == 0
        }.getOrDefault(false)
    }

    internal fun parseRegQueryDefaultValue(output: String): String? {
        for (line in output.lineSequence()) {
            val match = REG_SZ_LINE.find(line) ?: continue
            val value = match.groupValues[1].trim()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    private val REG_SZ_LINE = Regex("""\s+REG_(?:EXPAND_)?SZ\s+(.+)$""")
}

/**
 * Manages per-user (`HKCU\Software\Classes`) URI protocol registration for
 * `secondlife://`, `sl://`, and `hop://` without requiring admin privileges.
 */
object PcProtocolRegistrar {
    val SCHEMES: List<String> = listOf("secondlife", "sl", "hop")
    const val HKCU_CLASSES_ROOT = "HKCU\\Software\\Classes"
    const val HKCR_ROOT = "HKCR"

    private val SCHEME_DESCRIPTIONS = mapOf(
        "secondlife" to "URL:Second Life Protocol",
        "sl" to "URL:Second Life SL Protocol",
        "hop" to "URL:Hypergrid Protocol",
    )

    internal fun schemeDescription(scheme: String): String =
        SCHEME_DESCRIPTIONS[scheme] ?: "URL:Linkpoint PC $scheme Protocol"

    /** Resolves `<install-dir>\LinkpointPC.exe` from the current process or `user.dir`. */
    fun resolveExecutablePath(
        userDir: File = File(System.getProperty("user.dir") ?: "."),
        processCommand: String? = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull(),
    ): String {
        if (!processCommand.isNullOrBlank()) {
            val cmdFile = File(processCommand)
            if (cmdFile.name.equals("LinkpointPC.exe", ignoreCase = true) && cmdFile.isFile) {
                return cmdFile.absolutePath
            }
        }
        return File(userDir.absoluteFile, "LinkpointPC.exe").absolutePath
    }

    /** Formats the exact `shell\open\command` registry value: `"<exePath>" --slurl "%1"`. */
    fun formatRegistryCommand(exePath: String): String = "\"$exePath\" --slurl \"%1\""

    /** Escapes a value for a Windows Registry Editor Version 5.00 `.reg` string literal. */
    fun escapeRegString(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    /** Builds a `.reg` script registering [schemes] under `HKEY_CURRENT_USER\Software\Classes`. */
    fun buildRegisterRegFile(exePath: String, schemes: List<String> = SCHEMES): String {
        val command = escapeRegString(formatRegistryCommand(exePath))
        val icon = escapeRegString("$exePath,0")
        return buildString {
            appendLine("Windows Registry Editor Version 5.00")
            appendLine()
            for (scheme in schemes) {
                val desc = escapeRegString(schemeDescription(scheme))
                appendLine("[HKEY_CURRENT_USER\\Software\\Classes\\$scheme]")
                appendLine("@=\"$desc\"")
                appendLine("\"URL Protocol\"=\"\"")
                appendLine()
                appendLine("[HKEY_CURRENT_USER\\Software\\Classes\\$scheme\\DefaultIcon]")
                appendLine("@=\"$icon\"")
                appendLine()
                appendLine("[HKEY_CURRENT_USER\\Software\\Classes\\$scheme\\shell\\open\\command]")
                appendLine("@=\"$command\"")
                appendLine()
            }
        }
    }

    /**
     * Returns true if a registered `shell\open\command` value belongs to
     * Linkpoint PC (even if a portable install was moved to another folder).
     */
    fun isOwnedByLinkpoint(command: String?): Boolean {
        if (command.isNullOrBlank()) return false
        val lower = command.lowercase()
        return lower.contains("linkpointpc.exe") || lower.contains("app.linkpoint.pc.mainkt")
    }

    /** Inspects the current registration state of all schemes. */
    fun inspectStatus(
        exePath: String = resolveExecutablePath(),
        backend: WindowsRegistryBackend = JnaWindowsRegistryBackend,
    ): PcProtocolStatusReport {
        if (!backend.isWindows) {
            return PcProtocolStatusReport(
                exePath = exePath,
                supportedOnOs = false,
                schemes = SCHEMES.associateWith { PcSchemeRegistrationState.UNREGISTERED },
            )
        }
        val expectedCmd = formatRegistryCommand(exePath)
        val states = linkedMapOf<String, PcSchemeRegistrationState>()
        for (scheme in SCHEMES) {
            val hkcuCmd = backend.queryCommand(HKCU_CLASSES_ROOT, scheme)
            val state = when {
                hkcuCmd != null -> when {
                    hkcuCmd.equals(expectedCmd, ignoreCase = true) -> PcSchemeRegistrationState.REGISTERED_CURRENT
                    isOwnedByLinkpoint(hkcuCmd) -> PcSchemeRegistrationState.REGISTERED_MOVED
                    else -> PcSchemeRegistrationState.OWNED_BY_OTHER
                }
                else -> {
                    val hkcrCmd = backend.queryCommand(HKCR_ROOT, scheme)
                    when {
                        hkcrCmd == null -> PcSchemeRegistrationState.UNREGISTERED
                        isOwnedByLinkpoint(hkcrCmd) -> PcSchemeRegistrationState.REGISTERED_MOVED
                        else -> PcSchemeRegistrationState.OWNED_BY_OTHER
                    }
                }
            }
            states[scheme] = state
        }
        return PcProtocolStatusReport(exePath = exePath, supportedOnOs = true, schemes = states)
    }

    /** Registers all schemes (`secondlife`, `sl`, `hop`) under `HKCU\Software\Classes`. */
    fun registerAll(
        exePath: String = resolveExecutablePath(),
        backend: WindowsRegistryBackend = JnaWindowsRegistryBackend,
    ): PcProtocolOpResult {
        if (!backend.isWindows) {
            return PcProtocolOpResult(
                ok = false,
                affectedSchemes = emptyList(),
                skippedSchemes = SCHEMES,
                message = "Protocol registration is only supported on Windows.",
            )
        }
        val ok = backend.registerSchemes(exePath, SCHEMES)
        return if (ok) {
            PcProtocolOpResult(
                ok = true,
                affectedSchemes = SCHEMES,
                message = "Registered ${SCHEMES.joinToString(", ")} to $exePath",
            )
        } else {
            PcProtocolOpResult(
                ok = false,
                affectedSchemes = emptyList(),
                skippedSchemes = SCHEMES,
                message = "Failed to write HKCU\\Software\\Classes protocol entries.",
            )
        }
    }

    /**
     * First-run registration: registers only schemes that have no conflicting
     * handler in `HKCU\Software\Classes` or `HKCR`.
     */
    fun registerUnclaimed(
        exePath: String = resolveExecutablePath(),
        backend: WindowsRegistryBackend = JnaWindowsRegistryBackend,
    ): PcProtocolOpResult {
        if (!backend.isWindows) {
            return PcProtocolOpResult(
                ok = false,
                affectedSchemes = emptyList(),
                skippedSchemes = SCHEMES,
                message = "Protocol registration is only supported on Windows.",
            )
        }
        val status = inspectStatus(exePath, backend)
        val toRegister = SCHEMES.filter { status.schemes[it] == PcSchemeRegistrationState.UNREGISTERED }
        val skipped = SCHEMES.filterNot { it in toRegister }
        if (toRegister.isEmpty()) {
            return PcProtocolOpResult(
                ok = true,
                affectedSchemes = emptyList(),
                skippedSchemes = skipped,
                message = "No unclaimed protocol schemes to register.",
            )
        }
        val ok = backend.registerSchemes(exePath, toRegister)
        return if (ok) {
            PcProtocolOpResult(
                ok = true,
                affectedSchemes = toRegister,
                skippedSchemes = skipped,
                message = "Registered unclaimed schemes (${toRegister.joinToString(", ")}) to $exePath",
            )
        } else {
            PcProtocolOpResult(
                ok = false,
                affectedSchemes = emptyList(),
                skippedSchemes = SCHEMES,
                message = "Failed to register unclaimed protocol schemes.",
            )
        }
    }

    /**
     * Removes ONLY `HKCU\Software\Classes\<scheme>` keys owned by Linkpoint PC,
     * leaving other viewers (e.g. Firestorm, Official Viewer) untouched.
     */
    fun unregisterOwned(
        backend: WindowsRegistryBackend = JnaWindowsRegistryBackend,
    ): PcProtocolOpResult {
        if (!backend.isWindows) {
            return PcProtocolOpResult(
                ok = false,
                affectedSchemes = emptyList(),
                skippedSchemes = SCHEMES,
                message = "Protocol unregistration is only supported on Windows.",
            )
        }
        val removed = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        var allOk = true
        for (scheme in SCHEMES) {
            val hkcuCmd = backend.queryCommand(HKCU_CLASSES_ROOT, scheme)
            if (isOwnedByLinkpoint(hkcuCmd)) {
                if (backend.deleteHkcuScheme(scheme)) {
                    removed.add(scheme)
                } else {
                    allOk = false
                    skipped.add(scheme)
                }
            } else {
                skipped.add(scheme)
            }
        }
        val msg = when {
            removed.isEmpty() && allOk -> "No Linkpoint PC protocol entries found under HKCU."
            allOk -> "Unregistered ${removed.joinToString(", ")} from HKCU\\Software\\Classes."
            else -> "Partially unregistered (${removed.joinToString(", ")}); some entries failed."
        }
        return PcProtocolOpResult(ok = allOk, affectedSchemes = removed, skippedSchemes = skipped, message = msg)
    }
}

// ---------------------------------------------------------------------------
// Authenticated single-instance loopback IPC server & client
// ---------------------------------------------------------------------------

/** Lockfile payload persisted atomically in `user.dir`. */
data class PcIpcLockInfo(
    val port: Int,
    val token: String,
    val pid: Long = 0L,
) {
    fun serialize(): String = "port=$port\ntoken=$token\npid=$pid\n"

    companion object {
        const val LOCK_FILE_NAME = "linkpoint-pc-ipc.lock"
        const val TOKEN_HEX_LENGTH = 64 // 256-bit random token

        fun defaultLockFile(userDir: File = File(System.getProperty("user.dir") ?: ".")): File =
            File(userDir.absoluteFile, LOCK_FILE_NAME)

        fun generateToken(random: SecureRandom = SecureRandom()): String {
            val bytes = ByteArray(32)
            random.nextBytes(bytes)
            val sb = StringBuilder(TOKEN_HEX_LENGTH)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        fun parse(text: String): PcIpcLockInfo? {
            var port: Int? = null
            var token: String? = null
            var pid = 0L
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                when (k) {
                    "port" -> port = v.toIntOrNull()?.takeIf { it in 1..65535 }
                    "token" -> token = v.takeIf { it.length == TOKEN_HEX_LENGTH && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }
                    "pid" -> pid = v.toLongOrNull() ?: 0L
                }
            }
            val p = port ?: return null
            val t = token ?: return null
            return PcIpcLockInfo(port = p, token = t, pid = pid)
        }

        fun readFile(file: File): PcIpcLockInfo? {
            if (!file.isFile) return null
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return parse(text)
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}

enum class PcIpcForwardStatus {
    /** Successfully forwarded to a live primary instance. */
    FORWARDED,
    /** Primary instance is live and rejected the URI as malformed. */
    REJECTED_INVALID,
    /** No lockfile existed; caller should start as primary instance. */
    NO_INSTANCE,
    /** Lockfile was stale or corrupt and has been cleaned up; caller should start as primary. */
    STALE_CLEANED,
}

data class PcIpcForwardResult(
    val status: PcIpcForwardStatus,
    val detail: String = "",
)

/**
 * Single-instance loopback IPC server bound strictly to `127.0.0.1` on an
 * ephemeral port, authenticating every incoming message with a 256-bit
 * per-instance token, rejecting payloads over 4 KiB, and validating every
 * URI strictly through [PcSlurlParser.parseUrl].
 */
class PcLoopbackIpcServer(
    val lockFile: File = PcIpcLockInfo.defaultLockFile(),
    private val onSlurl: (rawUrl: String, dest: PcSlurlDestination) -> Unit,
    private val onRejected: (reason: String) -> Unit = { reason -> AppLog.info("ipc: rejected ($reason)") },
) {
    companion object {
        const val MAX_PAYLOAD_BYTES = 4096
        const val SOCKET_TIMEOUT_MS = 2000
        const val OK_RESPONSE = "OK"
    }

    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var lockInfo: PcIpcLockInfo? = null

    val port: Int get() = lockInfo?.port ?: -1
    val token: String get() = lockInfo?.token ?: ""

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            val loopback = InetAddress.getByName("127.0.0.1")
            val ss = ServerSocket(0, 16, loopback)
            val info = PcIpcLockInfo(
                port = ss.localPort,
                token = PcIpcLockInfo.generateToken(),
                pid = runCatching { ProcessHandle.current().pid() }.getOrDefault(0L),
            )
            if (!AtomicFiles.writeText(lockFile, info.serialize())) {
                runCatching { ss.close() }
                running.set(false)
                return false
            }
            restrictLockFilePermissions(lockFile)
            serverSocket = ss
            lockInfo = info
            val t = Thread({ acceptLoop(ss, info.token) }, "linkpoint-ipc-server").apply {
                isDaemon = true
                start()
            }
            acceptThread = t
            true
        } catch (e: Exception) {
            AppLog.error("ipc: failed to start loopback server", e)
            running.set(false)
            false
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        val mine = lockInfo
        if (mine != null) {
            val current = PcIpcLockInfo.readFile(lockFile)
            if (current != null && current.port == mine.port && current.token == mine.token) {
                runCatching { lockFile.delete() }
            }
        }
        lockInfo = null
    }

    private fun acceptLoop(ss: ServerSocket, expectedToken: String) {
        val expectedBytes = expectedToken.toByteArray(Charsets.UTF_8)
        while (running.get() && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: Exception) {
                break
            }
            handleClient(client, expectedBytes)
        }
    }

    private fun handleClient(socket: Socket, expectedTokenBytes: ByteArray) {
        try {
            socket.use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val payload = readBoundedLine(sock.getInputStream(), MAX_PAYLOAD_BYTES)
                if (payload == null) {
                    onRejected("payload_too_large")
                    writeLine(sock, "ERR payload_too_large")
                    return
                }
                val trimmed = payload.trimEnd('\r', '\n')
                val sep = trimmed.indexOf('\t')
                if (sep <= 0) {
                    onRejected("unauthorized")
                    writeLine(sock, "ERR unauthorized")
                    return
                }
                val providedToken = trimmed.substring(0, sep)
                val providedBytes = providedToken.toByteArray(Charsets.UTF_8)
                if (!MessageDigest.isEqual(expectedTokenBytes, providedBytes)) {
                    onRejected("unauthorized")
                    writeLine(sock, "ERR unauthorized")
                    return
                }
                val rawUri = trimmed.substring(sep + 1).trim()
                if (rawUri.isEmpty()) {
                    onRejected("invalid_slurl")
                    writeLine(sock, "ERR invalid_slurl")
                    return
                }
                val dest = PcSlurlParser.parseUrl(rawUri)
                if (dest == null) {
                    onRejected("invalid_slurl")
                    writeLine(sock, "ERR invalid_slurl")
                    return
                }
                onSlurl(rawUri, dest)
                writeLine(sock, OK_RESPONSE)
            }
        } catch (e: Exception) {
            onRejected("io_error: ${e.javaClass.simpleName}")
        }
    }

    private fun writeLine(socket: Socket, line: String) {
        runCatching {
            val out = socket.getOutputStream()
            out.write("$line\n".toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun restrictLockFilePermissions(file: File) {
        runCatching {
            Files.setPosixFilePermissions(
                file.toPath(),
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        }
    }

    internal fun readBoundedLine(input: InputStream, maxBytes: Int): String? {
        val out = ByteArrayOutputStream(256)
        var count = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            count += 1
            if (count > maxBytes) return null
            out.write(b)
        }
        return out.toString(Charsets.UTF_8)
    }
}

/**
 * Client for forwarding a SLURL to a live primary instance over `127.0.0.1`
 * and recovering from stale lockfiles.
 */
object PcLoopbackIpcClient {
    const val TIMEOUT_MS = 2000

    /**
     * Attempts to forward [slurl] to the instance described by [lockFile].
     * Waits up to [timeoutMs] (default 2 seconds) for an acknowledgment.
     * If [lockFile] is corrupt or unreachable, deletes it and returns
     * [PcIpcForwardStatus.STALE_CLEANED].
     */
    fun tryForward(
        slurl: String,
        lockFile: File = PcIpcLockInfo.defaultLockFile(),
        timeoutMs: Int = TIMEOUT_MS,
    ): PcIpcForwardResult {
        if (!lockFile.isFile) {
            return PcIpcForwardResult(PcIpcForwardStatus.NO_INSTANCE)
        }
        val info = PcIpcLockInfo.readFile(lockFile)
        if (info == null) {
            runCatching { lockFile.delete() }
            return PcIpcForwardResult(PcIpcForwardStatus.STALE_CLEANED, "corrupt lockfile removed")
        }
        return sendRaw(info.port, info.token, slurl, lockFile, timeoutMs)
    }

    /**
     * Probes whether [lockFile] currently points to a listening loopback server.
     * Cleans up [lockFile] if it is corrupt or unreachable.
     */
    fun isLiveOrCleanStale(
        lockFile: File = PcIpcLockInfo.defaultLockFile(),
        timeoutMs: Int = 500,
    ): Boolean {
        if (!lockFile.isFile) return false
        val info = PcIpcLockInfo.readFile(lockFile)
        if (info == null) {
            runCatching { lockFile.delete() }
            return false
        }
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), info.port), timeoutMs)
            }
            true
        } catch (_: Exception) {
            runCatching { lockFile.delete() }
            false
        }
    }

    internal fun sendRaw(
        port: Int,
        token: String,
        slurl: String,
        lockFileToCleanOnFailure: File?,
        timeoutMs: Int = TIMEOUT_MS,
    ): PcIpcForwardResult {
        val sanitizedSlurl = slurl.replace("\r", "").replace("\n", "")
        return try {
            Socket().use { sock ->
                sock.soTimeout = timeoutMs
                sock.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), timeoutMs)
                val out = sock.getOutputStream()
                out.write("$token\t$sanitizedSlurl\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val response = sock.getInputStream().bufferedReader(Charsets.UTF_8).readLine()?.trim()
                when {
                    response == PcLoopbackIpcServer.OK_RESPONSE ->
                        PcIpcForwardResult(PcIpcForwardStatus.FORWARDED, "OK")
                    response != null && response.startsWith("ERR invalid_slurl") ->
                        PcIpcForwardResult(PcIpcForwardStatus.REJECTED_INVALID, response)
                    else -> {
                        // Unexpected response or another process reused the port; treat lockfile as stale.
                        if (lockFileToCleanOnFailure != null) runCatching { lockFileToCleanOnFailure.delete() }
                        PcIpcForwardResult(PcIpcForwardStatus.STALE_CLEANED, response ?: "empty response")
                    }
                }
            }
        } catch (e: Exception) {
            if (lockFileToCleanOnFailure != null) runCatching { lockFileToCleanOnFailure.delete() }
            PcIpcForwardResult(PcIpcForwardStatus.STALE_CLEANED, e.message ?: e.javaClass.simpleName)
        }
    }
}

// ---------------------------------------------------------------------------
// In-session external SLURL teleport confirmation prompt
// ---------------------------------------------------------------------------

data class PcExternalTeleportPrompt(
    val title: String,
    val message: String,
    val hasGridMismatch: Boolean,
)

/**
 * Formats the mandatory in-session confirmation dialog for an external SLURL
 * (`winui/mirror74-windows-followup.md:L92-L105`), including a grid mismatch
 * warning whenever the link explicitly targets a different grid than
 * [currentGridKey].
 */
fun buildExternalTeleportPrompt(
    dest: PcSlurlDestination,
    currentGridKey: String,
): PcExternalTeleportPrompt {
    val label = dest.toDisplayLabel()
    val host = dest.gridHost?.trim()?.takeIf { it.isNotEmpty() }
    val targetGridKey = PcSlurlParser.matchKnownGridKey(host)
    val mismatch = host != null && (targetGridKey == null || !targetGridKey.equals(currentGridKey, ignoreCase = true))
    val msg = if (mismatch) {
        val targetDesc = if (targetGridKey != null) "$host ($targetGridKey)" else host
        "Teleport to $label?\n\nWarning: This link targets grid \"$targetDesc\", " +
            "but you are currently logged in to \"$currentGridKey\"."
    } else {
        "Teleport to $label?"
    }
    return PcExternalTeleportPrompt(
        title = "Teleport to SLurl?",
        message = msg,
        hasGridMismatch = mismatch,
    )
}
