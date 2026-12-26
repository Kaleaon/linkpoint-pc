package app.linkpoint.pc

import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Encryption backend for [PcCredentialStore]. Production uses
 * [WindowsDpapiCipher] (current-user Windows DPAPI via JNA); tests
 * and non-Windows hosts can substitute an in-memory or unavailable
 * implementation without touching Windows native libraries.
 */
interface PcCredentialCipher {
    val isAvailable: Boolean
    fun protect(plaintext: ByteArray): ByteArray
    fun unprotect(ciphertext: ByteArray): ByteArray
}

/**
 * Non-Windows fallback cipher: never throws, reports unavailable so
 * the login UI disables "Remember password" and store operations are
 * safe no-ops.
 */
object UnavailableCredentialCipher : PcCredentialCipher {
    override val isAvailable: Boolean = false

    override fun protect(plaintext: ByteArray): ByteArray {
        throw UnsupportedOperationException("DPAPI credential storage is unavailable on this platform")
    }

    override fun unprotect(ciphertext: ByteArray): ByteArray {
        throw UnsupportedOperationException("DPAPI credential storage is unavailable on this platform")
    }
}

/**
 * JNA-backed Windows DPAPI cipher scoped to the current Windows user
 * (`Crypt32Util.cryptProtectData` / `cryptUnprotectData` with default
 * current-user flags).
 */
object WindowsDpapiCipher : PcCredentialCipher {
    override val isAvailable: Boolean
        get() = PcCredentialStore.isWindowsHost()

    override fun protect(plaintext: ByteArray): ByteArray {
        if (!isAvailable) {
            throw UnsupportedOperationException("Windows DPAPI is only available on Windows hosts")
        }
        return Crypt32Util.cryptProtectData(plaintext)
    }

    override fun unprotect(ciphertext: ByteArray): ByteArray {
        if (!isAvailable) {
            throw UnsupportedOperationException("Windows DPAPI is only available on Windows hosts")
        }
        return Crypt32Util.cryptUnprotectData(ciphertext)
    }
}

/**
 * Encrypted credential store for remembered login passwords, kept in a
 * separate `linkpoint-pc.credentials` file next to `linkpoint-pc.properties`
 * so [AppConfig] and `linkpoint-pc.properties` remain strictly password-free.
 *
 * Each entry is keyed by [PcSavedAccountProfile.normalizedIdentity]
 * (`gridKey|residentName`, trimmed and lowercased) and persisted as a
 * Base64-encoded Windows DPAPI ciphertext blob via [AtomicFiles.writeText].
 */
class PcCredentialStore(
    private val explicitFile: File? = null,
    private val cipher: PcCredentialCipher = WindowsDpapiCipher,
) {
    private val file: File
        get() = explicitFile ?: DEFAULT_FILE
    sealed class LoadResult {
        class Found(val password: CharArray) : LoadResult()
        data object Missing : LoadResult()
        data object Corrupted : LoadResult()
        data object UnreadableOnHost : LoadResult()
    }

    private val lock = Any()

    val isAvailable: Boolean
        get() = cipher.isAvailable

    fun hasCredential(gridKey: String, residentName: String): Boolean {
        if (!isAvailable) return false
        val key = credentialKey(gridKey, residentName)
        if (key.isEmpty()) return false
        synchronized(lock) {
            return readEntriesLocked().containsKey(key)
        }
    }

    fun save(gridKey: String, residentName: String, password: CharArray): Boolean {
        if (!isAvailable) return false
        val key = credentialKey(gridKey, residentName)
        if (key.isEmpty() || password.isEmpty()) return false
        val plainBytes = charsToUtf8Bytes(password)
        return try {
            val encrypted = cipher.protect(plainBytes)
            val encoded = Base64.getEncoder().encodeToString(encrypted)
            synchronized(lock) {
                val entries = readEntriesLocked()
                entries[key] = encoded
                writeEntriesLocked(entries)
            }
        } catch (e: Exception) {
            AppLog.error("credential store save failed for $key", e)
            false
        } catch (e: LinkageError) {
            AppLog.error("credential store native linkage failed on save", e)
            false
        } finally {
            plainBytes.fill(0)
        }
    }

    fun load(gridKey: String, residentName: String): LoadResult {
        if (!isAvailable) return LoadResult.Missing
        val key = credentialKey(gridKey, residentName)
        if (key.isEmpty()) return LoadResult.Missing
        val encoded = synchronized(lock) { readEntriesLocked()[key] } ?: return LoadResult.Missing
        val ciphertext = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            AppLog.error("credential store entry has invalid Base64 for $key; dropping corrupt entry", e)
            dropEntry(key)
            return LoadResult.Corrupted
        }
        if (ciphertext.isEmpty()) {
            AppLog.info("credential store entry decoded to empty ciphertext for $key; dropping corrupt entry")
            dropEntry(key)
            return LoadResult.Corrupted
        }
        var plainBytes: ByteArray? = null
        return try {
            plainBytes = cipher.unprotect(ciphertext)
            val chars = utf8BytesToChars(plainBytes)
            if (chars.isEmpty()) {
                dropEntry(key)
                LoadResult.Corrupted
            } else {
                LoadResult.Found(chars)
            }
        } catch (e: Exception) {
            AppLog.info(
                "credential store entry for $key could not be decrypted on this host; preserving entry (${e.javaClass.simpleName})",
            )
            LoadResult.UnreadableOnHost
        } catch (e: LinkageError) {
            AppLog.error("credential store native linkage failed on load", e)
            LoadResult.Missing
        } finally {
            plainBytes?.fill(0)
        }
    }

    fun isUnreadableOnHost(gridKey: String, residentName: String): Boolean {
        if (!hasCredential(gridKey, residentName)) return false
        return when (val result = load(gridKey, residentName)) {
            is LoadResult.Found -> {
                result.password.fill('\u0000')
                false
            }
            LoadResult.UnreadableOnHost -> true
            LoadResult.Missing, LoadResult.Corrupted -> false
        }
    }

    fun delete(gridKey: String, residentName: String): Boolean {
        val key = credentialKey(gridKey, residentName)
        if (key.isEmpty()) return false
        return dropEntry(key)
    }

    private fun dropEntry(key: String): Boolean {
        synchronized(lock) {
            if (!file.isFile) return false
            val entries = readEntriesLocked()
            if (entries.remove(key) == null) return false
            return writeEntriesLocked(entries)
        }
    }

    private fun readEntriesLocked(): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (!file.isFile) return out
        val raw = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return out
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val sep = trimmed.indexOf('=')
            if (sep <= 0 || sep >= trimmed.length - 1) continue
            val key = unescapeKey(trimmed.substring(0, sep))
            val value = trimmed.substring(sep + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                out[key] = value
            }
        }
        return out
    }

    private fun writeEntriesLocked(entries: Map<String, String>): Boolean {
        if (entries.isEmpty()) {
            if (!file.exists()) return true
            val deleted = runCatching { file.delete() }.getOrDefault(false)
            if (deleted || !file.exists()) return true
            return AtomicFiles.writeText(file, "")
        }
        val sb = StringBuilder()
        sb.append(FILE_HEADER).append('\n')
        for ((k, v) in entries.toSortedMap()) {
            sb.append(escapeKey(k)).append('=').append(v).append('\n')
        }
        return AtomicFiles.writeText(file, sb.toString())
    }

    companion object {
        private const val FILE_HEADER = "# Linkpoint PC encrypted credentials (Windows DPAPI — current user)"

        val DEFAULT_FILE: File
            get() = AppDataPaths.file("linkpoint-pc.credentials")

        val shared: PcCredentialStore = PcCredentialStore()

        fun isWindowsHost(osName: String = System.getProperty("os.name", "")): Boolean =
            osName.startsWith("Windows", ignoreCase = true)

        /**
         * Canonical lookup key matching [PcSavedAccountProfile.normalizedIdentity].
         * Returns an empty string if either [gridKey] or [residentName] is blank.
         */
        fun credentialKey(gridKey: String, residentName: String): String {
            if (gridKey.isBlank() || residentName.isBlank()) return ""
            return PcSavedAccountProfile(
                gridKey = gridKey,
                gridLabel = gridKey,
                residentName = residentName,
            ).normalizedIdentity()
        }

        internal fun escapeKey(key: String): String =
            key.replace("\\", "\\\\")
                .replace("=", "\\e")
                .replace("\r", "")
                .replace("\n", "")

        internal fun unescapeKey(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch == '\\' && i + 1 < raw.length) {
                    when (raw[i + 1]) {
                        '\\' -> sb.append('\\')
                        'e' -> sb.append('=')
                        else -> sb.append(raw[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
            val bb: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
            val bytes = ByteArray(bb.remaining())
            bb.get(bytes)
            if (bb.hasArray()) {
                bb.array().fill(0)
            }
            return bytes
        }

        private fun utf8BytesToChars(bytes: ByteArray): CharArray {
            val cb: CharBuffer = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes))
            val chars = CharArray(cb.remaining())
            cb.get(chars)
            if (cb.hasArray()) {
                cb.array().fill('\u0000')
            }
            return chars
        }
    }
}
