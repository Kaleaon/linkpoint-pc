package app.linkpoint.pc

import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import java.io.File

/**
 * Crash-safe per-account Contact Sets persistence store for Linkpoint PC.
 *
 * Delegates all JSON encoding/decoding and schema sanitization to shared
 * `linkpoint-base` [ContactSets] and writes atomically via [AtomicFiles].
 */
object PcContactSetsStore {
    private fun sanitizeAccountKey(accountKey: String): String {
        val cleaned = accountKey.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_")
        return cleaned.ifEmpty { "default" }.take(96)
    }

    fun fileForAccount(accountKey: String, baseDir: File = AtomicFiles.appDir()): File =
        File(baseDir, "contact-sets-${sanitizeAccountKey(accountKey)}.json")

    fun load(accountKey: String, baseDir: File = AtomicFiles.appDir()): ContactSetState {
        val raw = AtomicFiles.readTextOrNull(fileForAccount(accountKey, baseDir))
        return ContactSets.decode(raw)
    }

    fun save(accountKey: String, state: ContactSetState, baseDir: File = AtomicFiles.appDir()): Boolean =
        AtomicFiles.writeText(fileForAccount(accountKey, baseDir), ContactSets.encode(state))
}
