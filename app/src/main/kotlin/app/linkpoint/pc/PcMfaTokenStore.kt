package app.linkpoint.pc

import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.Properties

/**
 * Encryption backend for [PcMfaTokenStore].
 *
 * Implementations protect and unprotect raw MFA bypass token bytes bound to
 * an additional authenticated entropy value (the canonical scope key). Any
 * error MUST fail closed by returning `null` — never by returning plaintext.
 */
interface PcMfaSecretProtector {
    /** Encrypt [plaintext] bound to [entropy]. Returns `null` on failure. */
    fun protect(plaintext: ByteArray, entropy: ByteArray): ByteArray?

    /** Decrypt [ciphertext] bound to [entropy]. Returns `null` on failure. */
    fun unprotect(ciphertext: ByteArray, entropy: ByteArray): ByteArray?
}

/**
 * Windows DPAPI protector backed by in-process JNA `Crypt32Util.cryptProtectData`
 * and `Crypt32Util.cryptUnprotectData` scoped to `CurrentUser` with optional
 * UTF-8 scope-key entropy (binary-compatible with `.NET ProtectedData` blobs).
 *
 * Fails closed by returning `null` on non-Windows hosts or on any exception
 * or `LinkageError`.
 */
object WindowsDpapiMfaProtector : PcMfaSecretProtector {
    private const val DPAPI_FLAGS = WinCrypt.CRYPTPROTECT_UI_FORBIDDEN

    override fun protect(plaintext: ByteArray, entropy: ByteArray): ByteArray? {
        if (!PcMfaTokenStore.isWindowsOs() || plaintext.isEmpty()) return null
        return try {
            Crypt32Util.cryptProtectData(
                plaintext,
                entropy.takeIf { it.isNotEmpty() },
                DPAPI_FLAGS,
                null,
                null,
            )
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    override fun unprotect(ciphertext: ByteArray, entropy: ByteArray): ByteArray? {
        if (!PcMfaTokenStore.isWindowsOs() || ciphertext.isEmpty()) return null
        return try {
            Crypt32Util.cryptUnprotectData(
                ciphertext,
                entropy.takeIf { it.isNotEmpty() },
                DPAPI_FLAGS,
                null,
            )
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }
}

/**
 * Scoped, at-rest-protected store for grid MFA bypass tokens (`mfa_hash`).
 *
 * Every token is keyed strictly by the normalized `(gridKey, loginUrl, username)`
 * tuple so a token issued for one grid, login endpoint, or avatar is never
 * attached to a login request for any other grid, custom URL, or account.
 *
 * Storage policy:
 * - Stored at [AppDataPaths.file]`("mfa-tokens.dat")`, respecting portable mode
 *   and explicit data-directory overrides.
 * - On Windows (`requireEncryption = true`), tokens are encrypted in-process
 *   with Windows DPAPI (`CurrentUser`) via JNA `Crypt32Util` bound to the
 *   canonical scope key. Any encryption/decryption failure fails closed
 *   (returns `""` on read, `false` on write) and never falls back to plaintext.
 * - On non-Windows systems (`requireEncryption = false`), tokens are written
 *   atomically with owner-only `0600` POSIX permissions. When not in portable
 *   mode or an explicit override, an existing legacy
 *   `$XDG_CONFIG_HOME/linkpoint/mfa-tokens.dat` (or
 *   `~/.config/linkpoint/mfa-tokens.dat`) file is copied once into
 *   [AppDataPaths.dataDir] (or read as fallback if copying fails) so existing
 *   installs avoid an unexpected MFA prompt.
 */
class PcMfaTokenStore(
    private val storeFile: File? = null,
    private val requireEncryption: Boolean = isWindowsOs(),
    private val protector: PcMfaSecretProtector? = if (requireEncryption) WindowsDpapiMfaProtector else null,
) {
    private val lock = Any()

    private val activeStoreFile: File
        get() = storeFile ?: defaultStoreFile()

    /**
     * Return the stored MFA bypass token for the exact `(gridKey, loginUrl, username)`
     * tuple, or `""` when absent, invalid, or when decryption fails (fail closed).
     */
    fun loadToken(gridKey: String, loginUrl: String, username: String): String {
        val canonical = canonicalScopeKey(gridKey, loginUrl, username) ?: return ""
        val entryKey = scopeHashHex(canonical)
        val rawValue = synchronized(lock) {
            val target = activeStoreFile
            loadProperties(target).getProperty(entryKey)
        } ?: return ""

        return if (requireEncryption) {
            if (!rawValue.startsWith(PREFIX_DPAPI)) return ""
            val activeProtector = protector ?: return ""
            val ciphertext = runCatching {
                Base64.getDecoder().decode(rawValue.removePrefix(PREFIX_DPAPI))
            }.getOrNull() ?: return ""
            val entropy = canonical.toByteArray(Charsets.UTF_8)
            var plaintext: ByteArray? = null
            try {
                plaintext = activeProtector.unprotect(
                    ciphertext = ciphertext,
                    entropy = entropy,
                ) ?: return ""
                String(plaintext, Charsets.UTF_8).trim()
            } finally {
                plaintext?.fill(0)
                entropy.fill(0)
            }
        } else {
            if (!rawValue.startsWith(PREFIX_FILE)) return ""
            val decoded = runCatching {
                Base64.getDecoder().decode(rawValue.removePrefix(PREFIX_FILE))
            }.getOrNull() ?: return ""
            try {
                String(decoded, Charsets.UTF_8).trim()
            } finally {
                decoded.fill(0)
            }
        }
    }

    /**
     * Persist [token] under the exact `(gridKey, loginUrl, username)` tuple.
     * Blank scope components or blank tokens are rejected. On Windows, fails
     * closed (`false`) if DPAPI encryption is unavailable or fails.
     */
    fun saveToken(gridKey: String, loginUrl: String, username: String, token: String): Boolean {
        val trimmedToken = token.trim()
        if (trimmedToken.isEmpty()) return false
        val canonical = canonicalScopeKey(gridKey, loginUrl, username) ?: return false
        val entryKey = scopeHashHex(canonical)

        val plainBytes = trimmedToken.toByteArray(Charsets.UTF_8)
        val encodedValue = try {
            if (requireEncryption) {
                val activeProtector = protector ?: return false
                val entropy = canonical.toByteArray(Charsets.UTF_8)
                val protectedBytes = try {
                    activeProtector.protect(
                        plaintext = plainBytes,
                        entropy = entropy,
                    ) ?: return false
                } finally {
                    entropy.fill(0)
                }
                if (protectedBytes.isEmpty()) return false
                PREFIX_DPAPI + Base64.getEncoder().encodeToString(protectedBytes)
            } else {
                PREFIX_FILE + Base64.getEncoder().encodeToString(plainBytes)
            }
        } finally {
            plainBytes.fill(0)
        }

        return synchronized(lock) {
            val target = activeStoreFile
            val props = loadProperties(target)
            props.setProperty(entryKey, encodedValue)
            writePropertiesSecurely(target, props)
        }
    }

    /** Remove any stored token for `(gridKey, loginUrl, username)`. */
    fun removeToken(gridKey: String, loginUrl: String, username: String): Boolean {
        val canonical = canonicalScopeKey(gridKey, loginUrl, username) ?: return false
        val entryKey = scopeHashHex(canonical)
        return synchronized(lock) {
            val target = activeStoreFile
            val props = loadProperties(target)
            if (!props.containsKey(entryKey)) return@synchronized true
            props.remove(entryKey)
            writePropertiesSecurely(target, props)
        }
    }

    private fun loadProperties(target: File): Properties {
        if (!target.isFile && storeFile == null && !isWindowsOs() &&
            !AppDataPaths.isPortable() && !AppDataPaths.hasExplicitDataDir()
        ) {
            val legacy = legacyNonWindowsConfigFile()
            if (legacy.isFile && !samePath(target, legacy)) {
                val legacyProps = readPropertiesFromFile(legacy)
                if (legacyProps.isNotEmpty()) {
                    writePropertiesSecurely(target, legacyProps)
                }
                if (!target.isFile) {
                    return legacyProps
                }
            }
        }
        return readPropertiesFromFile(target)
    }

    private fun readPropertiesFromFile(file: File): Properties {
        val props = Properties()
        if (!file.isFile) return props
        runCatching {
            file.inputStream().use { props.load(it) }
        }
        return props
    }

    internal fun migrateLegacyConfigIfNeeded(target: File, legacyFile: File): Boolean {
        if (target.isFile || !legacyFile.isFile || samePath(target, legacyFile)) return false
        val legacyProps = readPropertiesFromFile(legacyFile)
        if (legacyProps.isEmpty()) return false
        return writePropertiesSecurely(target, legacyProps)
    }

    private fun samePath(a: File, b: File): Boolean {
        val ca = runCatching { a.canonicalFile }.getOrElse { a.absoluteFile }
        val cb = runCatching { b.canonicalFile }.getOrElse { b.absoluteFile }
        return ca == cb
    }

    private fun writePropertiesSecurely(targetFile: File, props: Properties): Boolean {
        val target = targetFile.absoluteFile
        val dir = target.parentFile ?: return false
        if (!ensureDirectory(dir)) return false

        var tempPath: Path? = null
        return try {
            val dirPath = dir.toPath()
            val supportsPosix = !isWindowsOs() && runCatching {
                Files.getFileStore(dirPath).supportsFileAttributeView("posix")
            }.getOrDefault(false)

            tempPath = if (supportsPosix) {
                Files.createTempFile(
                    dirPath,
                    ".${target.name}.",
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(OWNER_ONLY_FILE_PERMS),
                )
            } else {
                Files.createTempFile(dirPath, ".${target.name}.", ".tmp")
            }

            val tempFile = tempPath.toFile()
            FileOutputStream(tempFile).use { out ->
                props.store(out, "Linkpoint PC scoped MFA bypass tokens")
                out.flush()
                out.fd.sync()
            }

            if (supportsPosix) {
                Files.setPosixFilePermissions(tempPath, OWNER_ONLY_FILE_PERMS)
            }

            moveIntoPlace(tempPath, target.toPath())
            if (supportsPosix) {
                Files.setPosixFilePermissions(target.toPath(), OWNER_ONLY_FILE_PERMS)
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { if (tempPath != null) Files.deleteIfExists(tempPath) }
        }
    }

    private fun ensureDirectory(dir: File): Boolean {
        if (dir.isDirectory) return true
        val created = dir.mkdirs() || dir.isDirectory
        if (!created) return false
        if (!isWindowsOs()) {
            runCatching {
                val path = dir.toPath()
                if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(path, OWNER_ONLY_DIR_PERMS)
                }
            }
        }
        return true
    }

    private fun moveIntoPlace(temp: Path, target: Path) {
        try {
            Files.move(
                temp,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val PREFIX_DPAPI = "dpapi:"
        private const val PREFIX_FILE = "file:"
        private const val TOKEN_FILE_NAME = "mfa-tokens.dat"

        private val OWNER_ONLY_FILE_PERMS: Set<PosixFilePermission> =
            PosixFilePermissions.fromString("rw-------")

        private val OWNER_ONLY_DIR_PERMS: Set<PosixFilePermission> =
            PosixFilePermissions.fromString("rwx------")

        private val WHITESPACE_RUN = Regex("\\s+")

        /** Default process-wide store resolving dynamically via [AppDataPaths]. */
        val defaultStore: PcMfaTokenStore = PcMfaTokenStore()

        fun loadToken(gridKey: String, loginUrl: String, username: String): String =
            defaultStore.loadToken(gridKey, loginUrl, username)

        fun saveToken(gridKey: String, loginUrl: String, username: String, token: String): Boolean =
            defaultStore.saveToken(gridKey, loginUrl, username, token)

        fun removeToken(gridKey: String, loginUrl: String, username: String): Boolean =
            defaultStore.removeToken(gridKey, loginUrl, username)

        internal fun isWindowsOs(osName: String = System.getProperty("os.name", "")): Boolean =
            osName.lowercase(Locale.US).contains("win")

        internal fun defaultStoreFile(): File = AppDataPaths.file(TOKEN_FILE_NAME)

        internal fun legacyNonWindowsConfigFile(
            env: Map<String, String> = System.getenv(),
            userHome: String = System.getProperty("user.home", "."),
        ): File {
            val xdgConfig = env["XDG_CONFIG_HOME"]?.trim().orEmpty()
            val baseDir = if (xdgConfig.isNotEmpty()) {
                File(xdgConfig, "linkpoint")
            } else {
                File(File(userHome, ".config"), "linkpoint")
            }
            return File(baseDir, TOKEN_FILE_NAME)
        }

        /**
         * Canonicalize a login URL so minor syntactic variants (uppercase
         * scheme/host, explicit default port, trailing slash, fragment) map to
         * the same key while distinct hosts, non-default ports, paths, and
         * queries remain strictly isolated.
         */
        fun normalizeLoginUrl(loginUrl: String): String? {
            val trimmed = loginUrl.trim()
            if (trimmed.isEmpty()) return null
            val parsed = runCatching { URI(trimmed) }.getOrNull()
            if (parsed != null && !parsed.scheme.isNullOrBlank() && !parsed.host.isNullOrBlank()) {
                val scheme = parsed.scheme.lowercase(Locale.US)
                val host = parsed.host.lowercase(Locale.US)
                val port = parsed.port
                val portPart = when {
                    port < 0 -> ""
                    scheme == "https" && port == 443 -> ""
                    scheme == "http" && port == 80 -> ""
                    else -> ":$port"
                }
                val path = (parsed.rawPath ?: "").trimEnd('/')
                val query = parsed.rawQuery?.let { "?$it" } ?: ""
                return "$scheme://$host$portPart$path$query"
            }
            return trimmed.lowercase(Locale.US).trimEnd('/').ifEmpty { null }
        }

        /**
         * Build the canonical length-prefixed scope key for `(gridKey, loginUrl, username)`.
         * Returns `null` if any component is blank.
         */
        fun canonicalScopeKey(gridKey: String, loginUrl: String, username: String): String? {
            val normGrid = gridKey.trim().lowercase(Locale.US)
            val normUrl = normalizeLoginUrl(loginUrl) ?: return null
            val normUser = username.trim().replace(WHITESPACE_RUN, " ").lowercase(Locale.US)
            if (normGrid.isEmpty() || normUser.isEmpty()) return null
            return "${normGrid.length}:$normGrid|${normUrl.length}:$normUrl|${normUser.length}:$normUser"
        }

        internal fun scopeHashHex(canonicalKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonicalKey.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}
