package app.linkpoint.pc

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe file replacement for every file this app persists.
 *
 * The stores in this package all used to write straight onto the live
 * file (`File.writeText`, `File.outputStream()`). Both truncate the
 * target before the new bytes exist, so a crash, a power loss or a
 * full disk between truncate and flush leaves an empty or half-written
 * file behind — and the reader then silently falls back to defaults.
 * For `linkpoint-pc.properties` that means a new device id (the grid
 * challenges the machine again) and every per-account preference gone;
 * for the per-feature stores it means the user's settings vanish with
 * no error anywhere.
 *
 * [write] closes that window: the new content goes to a temporary file
 * in the same directory, is flushed and fsynced, and only then replaces
 * the target with a single rename (ATOMIC_MOVE where the filesystem
 * supports it, a plain replace otherwise). A failure at any point
 * leaves the previous file exactly as it was, and no temporary file in
 * the directory afterwards.
 *
 * Every function here returns false instead of throwing: a settings
 * write must never become an app problem (the same rule AppLog holds).
 */
object AtomicFiles {
    /** Default directory for per-app and per-account settings files. */
    fun appDir(): File = File(System.getProperty("user.dir") ?: ".")

    /** Read [file] as UTF-8, or null when missing or unreadable. */
    fun readTextOrNull(file: File): String? = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()

    /** Write [file] with [block], replacing it atomically. False on any failure. */
    fun write(file: File, block: (OutputStream) -> Unit): Boolean {
        val target = file.absoluteFile
        val dir = target.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        var temp: File? = null
        return try {
            // Same directory as the target so the final rename never
            // crosses a filesystem boundary (which would not be atomic).
            temp = File.createTempFile(".${target.name}.", ".tmp", dir)
            FileOutputStream(temp).use { out ->
                block(out)
                out.flush()
                out.fd.sync()
            }
            moveIntoPlace(temp, target)
            true
        } catch (e: Exception) {
            false
        } finally {
            // After a successful move the temp file no longer exists;
            // after a failure this removes the partial write.
            runCatching { if (temp != null && temp!!.exists()) temp!!.delete() }
        }
    }

    /** Write [text] to [file] as UTF-8, replacing it atomically. False on any failure. */
    fun writeText(file: File, text: String): Boolean = write(file) { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
    }

    private fun moveIntoPlace(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
