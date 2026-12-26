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

    @Volatile
    private var overrideInstallDir: File? = null

    /** Parse startup CLI flags (`--portable`). Safe to call multiple times; never throws. */
    fun configure(args: Array<String>) {
        runCatching {
            if (args.any { it.equals(PORTABLE_ARG, ignoreCase = true) }) {
                portableFlag = true
            }
        }
    }

    /**
     * Pure install-root resolver for production and deterministic tests.
     *
     * Priority order:
     * 1. Explicit test override ([overrideDir])
     * 2. `jpackage.app-path` system property
     * 3. `ProcessHandle.current().info().command()` when it points to `LinkpointPC.exe`
     * 4. `ProtectionDomain.codeSource.location`
     * 5. `user.dir` final fallback
     *
     * Resolved directories pointing to an `app/` subdirectory (such as jpackage's
     * `app/linkpoint-pc.jar`) are normalized to their parent install root. Never throws.
     */
    fun resolveInstallDir(
        overrideDir: File? = overrideInstallDir,
        jpackageAppPath: String? = runCatching { System.getProperty("jpackage.app-path") }.getOrNull(),
        processCommand: String? = runCatching { ProcessHandle.current().info().command().orElse(null) }.getOrNull(),
        codeSourceLocation: File? = runCatching {
            AppDataPaths::class.java.protectionDomain?.codeSource?.location?.toURI()?.let(::File)
        }.getOrNull(),
        userDir: String? = runCatching { System.getProperty("user.dir") }.getOrNull(),
    ): File = runCatching {
        if (overrideDir != null) return overrideDir
        resolveFromJpackagePath(jpackageAppPath)?.let { return it }
        resolveFromProcessCommand(processCommand)?.let { return it }
        resolveFromCodeSource(codeSourceLocation)?.let { return it }
        val fallback = userDir?.trim()?.takeIf { it.isNotEmpty() } ?: "."
        File(fallback)
    }.getOrElse { File(".") }

    /** The application install root (binaries, updater scripts, rollback backup). Never throws. */
    fun installDir(): File = resolveInstallDir()

    private fun resolveFromJpackagePath(rawPath: String?): File? {
        val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val file = File(trimmed)
        val dir = if (file.isDirectory) file else file.parentFile ?: return null
        return normalizeInstallRoot(dir)
    }

    private fun resolveFromProcessCommand(rawCommand: String?): File? {
        val trimmed = rawCommand?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val leafName = trimmed.substringAfterLast('/').substringAfterLast('\\')
        if (!leafName.equals("LinkpointPC.exe", ignoreCase = true)) return null
        val parent = File(trimmed).parentFile ?: return null
        return normalizeInstallRoot(parent)
    }

    private fun resolveFromCodeSource(location: File?): File? {
        if (location == null) return null
        val dir = if (location.isDirectory) location else location.parentFile ?: return null
        return normalizeInstallRoot(dir)
    }

    private fun normalizeInstallRoot(dir: File): File {
        val parent = dir.parentFile
        return if (dir.name.equals("app", ignoreCase = true) && parent != null) {
            parent
        } else {
            dir
        }
    }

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

    /** Temporarily override [installDir] for tests, restoring the previous value afterwards. */
    fun <T> withInstallDirOverride(dir: File?, block: () -> T): T {
        val prevDir = overrideInstallDir
        overrideInstallDir = dir
        return try {
            block()
        } finally {
            overrideInstallDir = prevDir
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
    const val MIGRATION_V2_MARKER_NAME: String = ".linkpoint-migrated-v2"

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
        "linkpoint-layout.properties",
        "linkpoint-pc.log",
        "linkpoint-pc.log.1",
        "linkpoint-camera-presets.txt",
        "linkpoint-inventory-favourites.txt",
        "linkpoint-macro-settings.txt",
        "linkpoint-text-mode-settings.txt",
        "linkpoint-voice-processing-settings.txt",
        "automation.macro",
    )

    private val V2_PREFIXED_USER_STATE_FILES: List<Pair<String, String>> = listOf(
        "teleport-history-" to ".txt",
        "teleport-favorites-" to ".txt",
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
    ) + V2_PREFIXED_USER_STATE_FILES

    private val V2_EXACT_USER_STATE_DIRS: Set<String> = setOf(
        "offline_cache",
        "notifications",
    )

    private val EXACT_USER_STATE_DIRS: Set<String> = setOf(
        "bug-reports",
        "chat_logs",
        "transaction_logs",
        "cache",
    ) + V2_EXACT_USER_STATE_DIRS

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
        MIGRATION_V2_MARKER_NAME,
    )

    /** True if [name] at the legacy install root belongs to the incremental v2 migration pass. */
    fun isV2LegacyUserStateEntry(name: String, isDirectory: Boolean): Boolean {
        val lower = name.lowercase()
        if (lower in EXCLUDED_ROOT_NAMES) return false
        if (isDirectory) {
            return lower in V2_EXACT_USER_STATE_DIRS
        }
        return V2_PREFIXED_USER_STATE_FILES.any { (prefix, suffix) ->
            lower.startsWith(prefix) && lower.endsWith(suffix)
        }
    }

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
        val v2MarkerFile = File(targetDir, MIGRATION_V2_MARKER_NAME)
        val v1Done = markerFile.isFile
        val v2Done = v2MarkerFile.isFile
        if (v1Done && v2Done) {
            return Result(Status.ALREADY_MIGRATED)
        }

        val entries = if (v1Done) {
            runCatching { legacyDir.listFiles()?.toList() }.getOrNull().orEmpty()
                .filter { entry -> isV2LegacyUserStateEntry(entry.name, entry.isDirectory) }
                .sortedBy { it.name }
        } else {
            val customScripts = readCustomMacroScriptNames(legacyDir)
            runCatching { legacyDir.listFiles()?.toList() }.getOrNull().orEmpty()
                .filter { entry ->
                    isLegacyUserStateEntry(entry.name, entry.isDirectory, customScripts)
                }
                .sortedBy { it.name }
        }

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

        if (!v1Done) {
            val markerText = buildString {
                appendLine("# linkpoint-data-migration v1")
                appendLine("source=${legacyCanonical.path}")
                appendLine("migrated=$migrated")
                appendLine("skipped_existing=$skippedExisting")
            }
            if (!AtomicFiles.writeText(markerFile, markerText)) {
                return Result(
                    status = Status.PARTIAL_FAILURE,
                    migratedCount = migrated,
                    skippedExistingCount = skippedExisting,
                    failedCount = 1,
                )
            }
        }

        if (!v2Done) {
            val v2MarkerText = buildString {
                appendLine("# linkpoint-data-migration v2")
                appendLine("source=${legacyCanonical.path}")
                appendLine("migrated=$migrated")
                appendLine("skipped_existing=$skippedExisting")
            }
            if (!AtomicFiles.writeText(v2MarkerFile, v2MarkerText)) {
                return Result(
                    status = Status.PARTIAL_FAILURE,
                    migratedCount = migrated,
                    skippedExistingCount = skippedExisting,
                    failedCount = 1,
                )
            }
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
