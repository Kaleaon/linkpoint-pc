package app.linkpoint.pc

import java.io.File

/**
 * Resolves the persistent user-state directory for Linkpoint PC.
 *
 * Previously every store in this package resolved against
 * `System.getProperty("user.dir")`, which both Windows package formats
 * (`jpackage --type app-image` and `jpackage --type exe`) pin to the
 * application install root (`$APPDIR\..`). Mixing 30 persistent
 * user-state stores with application binaries exposes user data to
 * update swaps, reinstalls, and Program Files write restrictions.
 *
 * Default resolution:
 * - Explicit override (`-Dlinkpoint.data.dir` / `LINKPOINT_DATA_DIR`)
 * - Portable mode (`--portable`, `-Dlinkpoint.portable=true`,
 *   `LINKPOINT_PORTABLE=1|true`, or a `portable.txt` /
 *   `linkpoint-portable.marker` file beside the executable) -> install root
 * - Windows -> `%LOCALAPPDATA%\Linkpoint` (fallback: `%USERPROFILE%\AppData\Local\Linkpoint`)
 * - macOS -> `~/Library/Application Support/Linkpoint`
 * - Linux/other -> `$XDG_DATA_HOME/Linkpoint` (fallback: `~/.local/share/Linkpoint`)
 *
 * Every function here is non-throwing (see `docs/PERSISTENCE-HARDENING.md`):
 * any environment or filesystem error falls back safely to [installDir].
 */
object AppDataPaths {
    const val APP_DIR_NAME: String = "Linkpoint"
    const val PORTABLE_ARG: String = "--portable"
    const val PORTABLE_PROP: String = "linkpoint.portable"
    const val PORTABLE_ENV: String = "LINKPOINT_PORTABLE"
    const val DATA_DIR_PROP: String = "linkpoint.data.dir"
    const val DATA_DIR_ENV: String = "LINKPOINT_DATA_DIR"

    val PORTABLE_MARKER_FILES: List<String> = listOf(
        "portable.txt",
        "linkpoint-portable.marker",
    )

    @Volatile
    private var portableFlag: Boolean = false

    @Volatile
    private var overrideDataDir: File? = null

    /** Parse startup CLI flags (`--portable`). Safe to call multiple times; never throws. */
    fun configure(args: Array<String>) {
        runCatching {
            if (args.any { it.equals(PORTABLE_ARG, ignoreCase = true) }) {
                portableFlag = true
            }
        }
    }

    /** The application install root (binaries, updater scripts, rollback backup). */
    fun installDir(): File = runCatching {
        File(System.getProperty("user.dir")?.takeIf { it.isNotBlank() } ?: ".")
    }.getOrElse { File(".") }

    /** True when portable mode is active for [installDir]. */
    fun isPortable(
        installDir: File = installDir(),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliPortable: Boolean = portableFlag,
    ): Boolean = runCatching {
        if (cliPortable) return true
        if (isTruthy(props[PORTABLE_PROP])) return true
        if (isTruthy(env[PORTABLE_ENV])) return true
        PORTABLE_MARKER_FILES.any { File(installDir, it).isFile }
    }.getOrDefault(false)

    /**
     * Pure data-directory resolver for production and deterministic tests.
     * Never throws; falls back to [installDir] if no platform data root can be determined.
     */
    fun resolveDataDir(
        installDir: File = installDir(),
        osName: String = runCatching { System.getProperty("os.name") ?: "" }.getOrDefault(""),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliPortable: Boolean = portableFlag,
    ): File = runCatching {
        val explicitProp = props[DATA_DIR_PROP]?.trim().orEmpty()
        if (explicitProp.isNotEmpty()) return File(explicitProp)
        val explicitEnv = env[DATA_DIR_ENV]?.trim().orEmpty()
        if (explicitEnv.isNotEmpty()) return File(explicitEnv)

        if (isPortable(installDir, env, props, cliPortable)) {
            return installDir
        }

        val osLower = osName.lowercase()
        val userHome = props["user.home"]?.trim().orEmpty()
        when {
            osLower.startsWith("windows") -> {
                val localAppData = env["LOCALAPPDATA"]?.trim().orEmpty()
                when {
                    localAppData.isNotEmpty() -> File(localAppData, APP_DIR_NAME)
                    userHome.isNotEmpty() -> File(File(File(userHome, "AppData"), "Local"), APP_DIR_NAME)
                    else -> installDir
                }
            }
            osLower.contains("mac") || osLower.contains("darwin") -> {
                if (userHome.isNotEmpty()) {
                    File(File(File(userHome, "Library"), "Application Support"), APP_DIR_NAME)
                } else {
                    installDir
                }
            }
            else -> {
                val xdgDataHome = env["XDG_DATA_HOME"]?.trim().orEmpty()
                when {
                    xdgDataHome.isNotEmpty() -> File(xdgDataHome, APP_DIR_NAME)
                    userHome.isNotEmpty() -> File(File(File(userHome, ".local"), "share"), APP_DIR_NAME)
                    else -> installDir
                }
            }
        }
    }.getOrElse { installDir }

    /** The active persistent user-state directory. Never throws. */
    fun dataDir(): File = overrideDataDir ?: resolveDataDir()

    /** Resolve a user-state file or subdirectory inside [dataDir]. Never throws. */
    fun file(name: String): File = File(dataDir(), name)

    /** True when an explicit data directory override is active (test override, system property, or env var). */
    internal fun hasExplicitDataDir(
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
    ): Boolean = runCatching {
        if (overrideDataDir != null) return true
        if (!props[DATA_DIR_PROP].isNullOrBlank()) return true
        if (!env[DATA_DIR_ENV].isNullOrBlank()) return true
        false
    }.getOrDefault(false)

    /** Temporarily override [dataDir] for tests, restoring the previous value afterwards. */
    fun <T> withDataDirOverride(dir: File?, block: () -> T): T {
        val prevDir = overrideDataDir
        val prevPortable = portableFlag
        overrideDataDir = dir
        return try {
            block()
        } finally {
            overrideDataDir = prevDir
            portableFlag = prevPortable
        }
    }

    private fun isTruthy(raw: String?): Boolean {
        val v = raw?.trim()?.lowercase() ?: return false
        return v == "1" || v == "true" || v == "yes" || v == "on"
    }

    private fun safeEnv(): Map<String, String> =
        runCatching { System.getenv() }.getOrDefault(emptyMap())

    private fun safeProps(): Map<String, String> = runCatching {
        val out = LinkedHashMap<String, String>()
        listOf(PORTABLE_PROP, DATA_DIR_PROP, "user.home", "os.name").forEach { key ->
            System.getProperty(key)?.let { out[key] = it }
        }
        out
    }.getOrDefault(emptyMap())
}

/**
 * Idempotent, crash-safe, one-time migration of legacy user-state files
 * from the application install root into [AppDataPaths.dataDir].
 *
 * Runs at startup before `AppLog.install()` and `AppConfig.load()`.
 * - Copies every matching legacy user-state file and directory through
 *   [AtomicFiles.write] without overwriting already-present target files.
 * - Keeps all legacy files intact in the install root so a rollback to an
 *   earlier release still has its original state.
 * - Writes `.linkpoint-migrated-v1` in the target data root only after all
 *   discovered files copy cleanly; if any copy fails, the marker is omitted
 *   so the next launch resumes and copies the remaining files.
 * - Never throws.
 */
object AppDataMigration {
    const val MIGRATION_MARKER_NAME: String = ".linkpoint-migrated-v1"

    enum class Status {
        SKIPPED_SAME_DIR,
        ALREADY_MIGRATED,
        MIGRATED,
        PARTIAL_FAILURE,
    }

    data class Result(
        val status: Status,
        val migratedCount: Int = 0,
        val skippedExistingCount: Int = 0,
        val failedCount: Int = 0,
    )

    private val EXACT_USER_STATE_FILES: Set<String> = setOf(
        "linkpoint-pc.properties",
        "linkpoint-pc.credentials",
        "linkpoint-layout.properties",
        "linkpoint-pc.log",
        "linkpoint-pc.log.1",
        "linkpoint-camera-presets.txt",
        "linkpoint-inventory-favourites.txt",
        "linkpoint-macro-settings.txt",
        "linkpoint-text-mode-settings.txt",
        "linkpoint-voice-processing-settings.txt",
        "automation.macro",
        "mfa-tokens.dat",
    )

    private val PREFIXED_USER_STATE_FILES: List<Pair<String, String>> = listOf(
        "controller-" to ".xml",
        "accessibility-" to ".txt",
        "animation-override-" to ".xml",
        "asset-blacklist-" to ".txt",
        "transcript-consent-" to ".txt",
        "linkpoint-group-snooze-" to ".properties",
        "linkpoint-language-preference-" to ".txt",
        "waypoint-" to ".txt",
        "omnifilter-" to ".xml",
        "cmdline-" to ".txt",
        "photo-settings-" to ".properties",
        "pose-" to ".xml",
        "linkpoint-recording-consent-" to ".txt",
        "render-settings-" to ".txt",
        "render-exceptions-" to ".txt",
        "viewer-mode-" to ".txt",
        "controls-" to ".txt",
    )

    private val EXACT_USER_STATE_DIRS: Set<String> = setOf(
        "bug-reports",
        "chat_logs",
        "transaction_logs",
        "cache",
    )

    private val PREFIXED_USER_STATE_DIRS: List<String> = listOf(
        "chat-history-",
        "director-",
    )

    private val EXCLUDED_ROOT_NAMES: Set<String> = setOf(
        "linkpointpc.exe",
        "linkpointpc.bat",
        "readme.txt",
        "app",
        "runtime",
        "apply-update.bat",
        "update-apply.log",
        "update-staging",
        "update-rollback",
        "linkpoint-pending-update.txt",
        "linkpoint-previous-update.zip",
        "portable.txt",
        "linkpoint-portable.marker",
        MIGRATION_MARKER_NAME,
    )

    /** True if [name] at the legacy install root is one of the 30 persistent user-state stores. */
    fun isLegacyUserStateEntry(
        name: String,
        isDirectory: Boolean,
        customMacroScriptNames: Set<String> = emptySet(),
    ): Boolean {
        val lower = name.lowercase()
        if (lower in EXCLUDED_ROOT_NAMES) return false
        if (lower.startsWith("linkpoint-first-run-") && lower.endsWith(".marker")) return false
        if (lower.startsWith("linkpoint-update-") && lower.endsWith(".zip")) return false

        if (isDirectory) {
            return lower in EXACT_USER_STATE_DIRS ||
                PREFIXED_USER_STATE_DIRS.any { lower.startsWith(it) }
        }

        if (lower in EXACT_USER_STATE_FILES) return true
        if (lower.endsWith(".macro")) return true
        if (customMacroScriptNames.any { it.equals(name, ignoreCase = true) }) return true
        return PREFIXED_USER_STATE_FILES.any { (prefix, suffix) ->
            lower.startsWith(prefix) && lower.endsWith(suffix)
        }
    }

    /**
     * Copy legacy user-state stores from [legacyDir] to [targetDir] once.
     * Never throws; returns a [Result] describing what happened.
     */
    fun migrateIfNeeded(
        legacyDir: File = AppDataPaths.installDir(),
        targetDir: File = AppDataPaths.dataDir(),
    ): Result = runCatching {
        val legacyCanonical = runCatching { legacyDir.canonicalFile }.getOrElse { legacyDir.absoluteFile }
        val targetCanonical = runCatching { targetDir.canonicalFile }.getOrElse { targetDir.absoluteFile }
        if (legacyCanonical == targetCanonical) {
            return Result(Status.SKIPPED_SAME_DIR)
        }

        val markerFile = File(targetDir, MIGRATION_MARKER_NAME)
        if (markerFile.isFile) {
            return Result(Status.ALREADY_MIGRATED)
        }

        val customScripts = readCustomMacroScriptNames(legacyDir)
        val entries = runCatching { legacyDir.listFiles()?.toList() }.getOrNull().orEmpty()
            .filter { entry ->
                isLegacyUserStateEntry(entry.name, entry.isDirectory, customScripts)
            }
            .sortedBy { it.name }

        var migrated = 0
        var skippedExisting = 0
        var failed = 0

        for (entry in entries) {
            val dest = File(targetDir, entry.name)
            if (entry.isDirectory) {
                val stats = copyDirectoryAtomically(entry, dest)
                migrated += stats.migratedCount
                skippedExisting += stats.skippedExistingCount
                failed += stats.failedCount
            } else if (entry.isFile) {
                if (dest.exists()) {
                    skippedExisting++
                } else if (copyFileAtomically(entry, dest)) {
                    migrated++
                } else {
                    failed++
                }
            }
        }

        if (failed > 0) {
            return Result(
                status = Status.PARTIAL_FAILURE,
                migratedCount = migrated,
                skippedExistingCount = skippedExisting,
                failedCount = failed,
            )
        }

        val markerText = buildString {
            appendLine("# linkpoint-data-migration v1")
            appendLine("source=${legacyCanonical.path}")
            appendLine("migrated=$migrated")
            appendLine("skipped_existing=$skippedExisting")
        }
        val markerWritten = AtomicFiles.writeText(markerFile, markerText)
        if (!markerWritten) {
            return Result(
                status = Status.PARTIAL_FAILURE,
                migratedCount = migrated,
                skippedExistingCount = skippedExisting,
                failedCount = 1,
            )
        }
        Result(
            status = Status.MIGRATED,
            migratedCount = migrated,
            skippedExistingCount = skippedExisting,
            failedCount = 0,
        )
    }.getOrElse {
        Result(status = Status.PARTIAL_FAILURE, failedCount = 1)
    }

    private fun readCustomMacroScriptNames(legacyDir: File): Set<String> = runCatching {
        val settingsFile = File(legacyDir, MacroStore.SETTINGS_FILE_NAME)
        if (!settingsFile.isFile) return emptySet()
        val result = LinkedHashSet<String>()
        settingsFile.readLines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("automation_script=")) {
                val raw = trimmed.substringAfter("automation_script=").trim()
                val leaf = File(raw).name.trim()
                if (leaf.isNotEmpty() && leaf.lowercase() !in EXCLUDED_ROOT_NAMES) {
                    result.add(leaf)
                }
            }
        }
        result
    }.getOrDefault(emptySet())

    private fun copyDirectoryAtomically(srcDir: File, dstDir: File): Result {
        if (dstDir.isFile) {
            return Result(Status.MIGRATED, skippedExistingCount = 1)
        }
        if (!dstDir.isDirectory && !dstDir.mkdirs() && !dstDir.isDirectory) {
            return Result(Status.PARTIAL_FAILURE, failedCount = 1)
        }
        val children = runCatching { srcDir.listFiles()?.toList() }.getOrNull()
            ?: return Result(Status.PARTIAL_FAILURE, failedCount = 1)
        var migrated = 0
        var skippedExisting = 0
        var failed = 0
        for (child in children.sortedBy { it.name }) {
            val childDst = File(dstDir, child.name)
            if (child.isDirectory) {
                val sub = copyDirectoryAtomically(child, childDst)
                migrated += sub.migratedCount
                skippedExisting += sub.skippedExistingCount
                failed += sub.failedCount
            } else if (child.isFile) {
                if (childDst.exists()) {
                    skippedExisting++
                } else if (copyFileAtomically(child, childDst)) {
                    migrated++
                } else {
                    failed++
                }
            }
        }
        return Result(
            status = if (failed == 0) Status.MIGRATED else Status.PARTIAL_FAILURE,
            migratedCount = migrated,
            skippedExistingCount = skippedExisting,
            failedCount = failed,
        )
    }

    private fun copyFileAtomically(src: File, dst: File): Boolean =
        AtomicFiles.write(dst) { out ->
            src.inputStream().use { input ->
                input.copyTo(out)
            }
        }
}
