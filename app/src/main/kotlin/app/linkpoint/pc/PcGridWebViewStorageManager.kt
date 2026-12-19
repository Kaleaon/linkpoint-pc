package app.linkpoint.pc

import java.io.File
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Per-grid WebView2 storage isolation manager — Windows desktop parity with Linkpoint Android
 * `GridWebViewStorageManager.kt`.
 *
 * - Maps every grid key (or custom grid URI) to a deterministic sanitized profile name `grid_<key>`.
 * - Resolves each grid's isolated WebView2 `userDataFolder` (`<baseRoot>/webview2/grid_<key>`),
 *   so switching grids never shares cookies, DOM storage, or HTTP cache across grids.
 * - Tracks live bound WebView2 instances per profile so a profile directory is never deleted while
 *   a WebView2 instance is actively holding file locks on it; deletion is deferred until the last
 *   bound instance detaches.
 */
class PcGridWebViewStorageManager(
    private val storageRoot: Path = defaultStorageRoot(),
    initialGridKey: String = DEFAULT_GRID_KEY,
) {
    private val lock = Any()
    private val activeHandlesByProfile = LinkedHashMap<String, MutableList<WeakReference<Any>>>()
    private val pendingDeleteProfiles = LinkedHashSet<String>()
    private var activeGridKey: String = sanitizeGridKey(initialGridKey)

    /** Deterministic sanitized `grid_<key>` profile name for [gridKey]. */
    fun profileName(gridKey: String): String = profileNameForGridKey(gridKey)

    /**
     * Returns the isolated WebView2 `userDataFolder` path for [gridKey] (`<root>/grid_<key>`).
     * Verifies the resolved path stays strictly inside [storageRoot] (no path traversal).
     */
    fun userDataFolderForGrid(gridKey: String): Path {
        val profile = profileNameForGridKey(gridKey)
        val rootNorm = storageRoot.toAbsolutePath().normalize()
        val resolved = rootNorm.resolve(profile).normalize()
        require(resolved.startsWith(rootNorm) && resolved != rootNorm) {
            "Resolved WebView2 profile path escaped storage root: $resolved"
        }
        return resolved
    }

    /**
     * Binds [handle] (a WebView2 host or sheet instance) to [gridKey]'s isolated profile BEFORE
     * any URL is loaded, ensuring the profile directory exists and tracking the active reference.
     * Returns the bound `(profileName, userDataFolder)` pair.
     */
    fun attachWebView(handle: Any, gridKey: String): Pair<String, Path> {
        val profile = profileNameForGridKey(gridKey)
        val folder = userDataFolderForGrid(gridKey)
        runCatching { Files.createDirectories(folder) }
        synchronized(lock) {
            activeGridKey = sanitizeGridKey(gridKey)
            pendingDeleteProfiles.remove(profile)
            val refs = activeHandlesByProfile.getOrPut(profile) { mutableListOf() }
            pruneDeadRefsLocked(refs)
            if (refs.none { it.get() === handle }) {
                refs.add(WeakReference(handle))
            }
        }
        return profile to folder
    }

    /**
     * Unregisters [handle] when its WebView2 host closes. If the profile was marked for deferred
     * deletion and no active handles remain, deletes ONLY that grid's `grid_<key>` directory.
     */
    fun detachWebView(handle: Any, gridKey: String): Boolean {
        val profile = profileNameForGridKey(gridKey)
        val shouldDelete = synchronized(lock) {
            val refs = activeHandlesByProfile[profile]
            if (refs != null) {
                refs.removeAll { it.get() == null || it.get() === handle }
                if (refs.isEmpty()) {
                    activeHandlesByProfile.remove(profile)
                }
            }
            !activeHandlesByProfile.containsKey(profile) && pendingDeleteProfiles.remove(profile)
        }
        if (shouldDelete) {
            return deleteDirectoryTree(userDataFolderForGrid(gridKey))
        }
        return false
    }

    /** Records a grid switch so callers can inspect the active isolated profile. */
    fun onGridSwitched(targetGridKey: String): String {
        val sanitized = sanitizeGridKey(targetGridKey)
        synchronized(lock) {
            activeGridKey = sanitized
        }
        return profileNameForGridKey(sanitized)
    }

    fun currentGridKey(): String = synchronized(lock) { activeGridKey }

    /**
     * Clears cookies, DOM storage, and HTTP cache for ONLY [gridKey]'s `grid_<key>` directory,
     * leaving all other grid profiles untouched. Defers directory deletion if a WebView2 is
     * currently attached to that profile.
     */
    fun clearGridStorage(gridKey: String): Boolean {
        val profile = profileNameForGridKey(gridKey)
        val hasActive = synchronized(lock) {
            val refs = activeHandlesByProfile[profile]
            if (refs != null) {
                pruneDeadRefsLocked(refs)
                if (refs.isEmpty()) activeHandlesByProfile.remove(profile)
            }
            val active = activeHandlesByProfile.containsKey(profile)
            if (active) pendingDeleteProfiles.add(profile) else pendingDeleteProfiles.remove(profile)
            active
        }
        return if (hasActive) {
            false
        } else {
            deleteDirectoryTree(userDataFolderForGrid(gridKey))
        }
    }

    /** Purges every `grid_*` profile directory under [storageRoot]. */
    fun clearAllGridsStorage(): Int {
        val profiles = LinkedHashSet<String>()
        val rootFile = storageRoot.toFile()
        if (rootFile.isDirectory) {
            rootFile.listFiles()?.forEach { child ->
                if (child.isDirectory && isGridProfileName(child.name)) {
                    profiles.add(child.name)
                }
            }
        }
        synchronized(lock) {
            for (name in activeHandlesByProfile.keys) {
                if (isGridProfileName(name)) profiles.add(name)
            }
        }
        var deleted = 0
        for (profile in profiles) {
            val key = profile.removePrefix(PROFILE_PREFIX)
            if (clearGridStorage(key)) deleted++
        }
        return deleted
    }

    /** Lists all existing `grid_*` profile directories currently on disk. */
    fun listStoredProfiles(): List<String> {
        val rootFile = storageRoot.toFile()
        if (!rootFile.isDirectory) return emptyList()
        return rootFile.listFiles()
            ?.filter { it.isDirectory && isGridProfileName(it.name) }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
    }

    internal fun activeWebViewCount(gridKey: String): Int {
        val profile = profileNameForGridKey(gridKey)
        return synchronized(lock) {
            val refs = activeHandlesByProfile[profile] ?: return@synchronized 0
            pruneDeadRefsLocked(refs)
            if (refs.isEmpty()) activeHandlesByProfile.remove(profile)
            refs.size
        }
    }

    internal fun isProfilePendingDeletion(gridKey: String): Boolean {
        val profile = profileNameForGridKey(gridKey)
        return synchronized(lock) { profile in pendingDeleteProfiles }
    }

    private fun pruneDeadRefsLocked(refs: MutableList<WeakReference<Any>>) {
        refs.removeAll { it.get() == null }
    }

    private fun deleteDirectoryTree(path: Path): Boolean {
        val rootNorm = storageRoot.toAbsolutePath().normalize()
        val target = path.toAbsolutePath().normalize()
        if (!target.startsWith(rootNorm) || target == rootNorm) return false
        val file = target.toFile()
        if (!file.exists()) return true
        return runCatching { file.deleteRecursively() }.getOrDefault(false)
    }

    companion object {
        const val PROFILE_PREFIX: String = "grid_"
        const val DEFAULT_GRID_KEY: String = "default"
        private const val MAX_KEY_LEN: Int = 64

        /**
         * Sanitizes an arbitrary grid key or custom login URL into a safe, deterministic
         * filesystem identifier matching `[a-z0-9_-]{1,64}` (no path separators or `..`).
         */
        fun sanitizeGridKey(raw: String?): String {
            if (raw.isNullOrBlank()) return DEFAULT_GRID_KEY
            val lowered = raw.trim().lowercase(Locale.ROOT)
            val sb = StringBuilder(minOf(lowered.length, MAX_KEY_LEN))
            var lastUnderscore = false
            for (ch in lowered) {
                val safe = when {
                    ch in 'a'..'z' || ch in '0'..'9' || ch == '-' -> {
                        lastUnderscore = false
                        ch
                    }
                    else -> {
                        if (lastUnderscore) continue
                        lastUnderscore = true
                        '_'
                    }
                }
                sb.append(safe)
                if (sb.length >= MAX_KEY_LEN) break
            }
            val cleaned = sb.toString().trim('_', '-')
            return cleaned.ifEmpty { DEFAULT_GRID_KEY }
        }

        /** Deterministic profile name `grid_<sanitizedKey>`. */
        fun profileNameForGridKey(gridKey: String?): String = "$PROFILE_PREFIX${sanitizeGridKey(gridKey)}"

        /** True when [name] is a Linkpoint per-grid WebView2 profile folder name. */
        fun isGridProfileName(name: String): Boolean =
            name.startsWith(PROFILE_PREFIX) && name.length > PROFILE_PREFIX.length

        /** Default per-user WebView2 profiles root under `%LOCALAPPDATA%\Linkpoint\webview2` (or user.home fallback). */
        fun defaultStorageRoot(): Path {
            val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            val base = if (localAppData != null) {
                File(localAppData, "Linkpoint")
            } else {
                File(System.getProperty("user.home", "."), ".linkpoint")
            }
            return File(base, "webview2").toPath()
        }
    }
}
