package app.linkpoint.pc

import java.io.File
import java.nio.file.Files
import java.util.Arrays

/**
 * Resolves the persistent user-state directory for Linkpoint PC.
 *
 * Default resolution is strictly self-contained and relocatable:
 * - Explicit override (`-Dlinkpoint.data.dir` / `LINKPOINT_DATA_DIR`)
 * - Explicit OS-profile opt-in (`--os-profile`, `-Dlinkpoint.storage=os-profile`,
 *   or `LINKPOINT_STORAGE=os-profile`) -> OS profile directory
 * - Default app-relative storage -> `<installDir>/data` whenever `<installDir>`
 *   is writable (keeping binaries separated from user state and caches while
 *   making the entire folder portable across Windows, macOS, and Linux)
 * - Read-only install-directory fallback -> OS profile directory:
 *   - Windows -> `%LOCALAPPDATA%\Linkpoint` (fallback: `%USERPROFILE%\AppData\Local\Linkpoint`)
 *   - macOS -> `~/Library/Application Support/Linkpoint`
 *   - Linux/other -> `$XDG_DATA_HOME/Linkpoint` (fallback: `~/.local/share/Linkpoint`)
 *
 * Every function here is non-throwing (see `docs/PERSISTENCE-HARDENING.md`):
 * any environment or filesystem error falls back safely without blocking startup.
 */
object AppDataPaths {
    const val APP_DIR_NAME: String = "Linkpoint"
    const val DATA_SUBDIR_NAME: String = "data"
    const val PORTABLE_ARG: String = "--portable"
    const val PORTABLE_PROP: String = "linkpoint.portable"
    const val PORTABLE_ENV: String = "LINKPOINT_PORTABLE"
    const val OS_PROFILE_ARG: String = "--os-profile"
    const val STORAGE_PROP: String = "linkpoint.storage"
    const val STORAGE_ENV: String = "LINKPOINT_STORAGE"
    const val STORAGE_MODE_OS_PROFILE: String = "os-profile"
    const val DATA_DIR_PROP: String = "linkpoint.data.dir"
    const val DATA_DIR_ENV: String = "LINKPOINT_DATA_DIR"

    val PORTABLE_MARKER_FILES: List<String> = listOf(
        "portable.txt",
        "linkpoint-portable.marker",
    )

    enum class StorageMode {
        EXPLICIT_OVERRIDE,
        APP_RELATIVE,
        OS_PROFILE_OPT_IN,
        OS_PROFILE_FALLBACK_READ_ONLY,
    }

    data class Resolution(
        val dataDir: File,
        val mode: StorageMode,
    )

    @Volatile
    private var portableFlag: Boolean = false

    @Volatile
    private var osProfileFlag: Boolean = false

    @Volatile
    private var overrideDataDir: File? = null

    @Volatile
    private var overrideInstallDir: File? = null

    @Volatile
    private var configuredResolution: Resolution? = null

    /** Parse startup CLI flags (`--os-profile`, `--portable`) and cache startup resolution. Never throws. */
    fun configure(args: Array<String>) {
        runCatching {
            portableFlag = args.any { it.equals(PORTABLE_ARG, ignoreCase = true) }
            osProfileFlag = args.any { it.equals(OS_PROFILE_ARG, ignoreCase = true) }
            configuredResolution = resolveStorage()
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

    /** True when explicit OS-profile storage was requested via CLI, system property, or environment. */
    fun isOsProfileRequested(
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliOsProfile: Boolean = osProfileFlag,
    ): Boolean = runCatching {
        if (cliOsProfile) return true
        if (props[STORAGE_PROP]?.trim()?.equals(STORAGE_MODE_OS_PROFILE, ignoreCase = true) == true) return true
        env[STORAGE_ENV]?.trim()?.equals(STORAGE_MODE_OS_PROFILE, ignoreCase = true) == true
    }.getOrDefault(false)

    /** True when app-relative portable storage is active (default unless OS-profile mode is requested). */
    fun isPortable(
        installDir: File = installDir(),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliPortable: Boolean = portableFlag,
        cliOsProfile: Boolean = osProfileFlag,
    ): Boolean = runCatching {
        if (isOsProfileRequested(env, props, cliOsProfile)) return false
        if (cliPortable) return true
        if (isTruthy(props[PORTABLE_PROP])) return true
        if (isTruthy(env[PORTABLE_ENV])) return true
        if (PORTABLE_MARKER_FILES.any { File(installDir, it).isFile }) return true
        true
    }.getOrDefault(true)

    /**
     * Resolve the platform OS-global profile directory (`%LOCALAPPDATA%\Linkpoint`,
     * `~/Library/Application Support/Linkpoint`, or `$XDG_DATA_HOME/Linkpoint`).
     * Never throws; falls back to `<installDir>/data` if no platform data root can be determined.
     */
    fun resolveOsProfileDir(
        installDir: File = installDir(),
        osName: String = runCatching { System.getProperty("os.name") ?: "" }.getOrDefault(""),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
    ): File = runCatching {
        val fallback = File(installDir, DATA_SUBDIR_NAME)
        val osLower = osName.lowercase()
        val userHome = props["user.home"]?.trim().orEmpty()
        when {
            osLower.startsWith("windows") -> {
                val localAppData = env["LOCALAPPDATA"]?.trim().orEmpty()
                when {
                    localAppData.isNotEmpty() -> File(localAppData, APP_DIR_NAME)
                    userHome.isNotEmpty() -> File(File(File(userHome, "AppData"), "Local"), APP_DIR_NAME)
                    else -> fallback
                }
            }
            osLower.contains("mac") || osLower.contains("darwin") -> {
                if (userHome.isNotEmpty()) {
                    File(File(File(userHome, "Library"), "Application Support"), APP_DIR_NAME)
                } else {
                    fallback
                }
            }
            else -> {
                val xdgDataHome = env["XDG_DATA_HOME"]?.trim().orEmpty()
                when {
                    xdgDataHome.isNotEmpty() -> File(xdgDataHome, APP_DIR_NAME)
                    userHome.isNotEmpty() -> File(File(File(userHome, ".local"), "share"), APP_DIR_NAME)
                    else -> fallback
                }
            }
        }
    }.getOrElse { File(installDir, DATA_SUBDIR_NAME) }

    /**
     * Checks whether `<installDir>/data` can be created and written to.
     * Never throws; returns false if `<installDir>` is read-only or `<installDir>/data` is blocked by a file.
     */
    fun isInstallDirWritable(installDir: File): Boolean = runCatching {
        val dataSubdir = File(installDir, DATA_SUBDIR_NAME)
        if (dataSubdir.exists() && !dataSubdir.isDirectory) return false
        val probeDir = if (dataSubdir.isDirectory) dataSubdir else installDir
        if (!probeDir.exists()) {
            var ancestor: File? = probeDir.parentFile
            while (ancestor != null && !ancestor.exists()) {
                ancestor = ancestor.parentFile
            }
            return ancestor != null && ancestor.isDirectory && Files.isWritable(ancestor.toPath())
        }
        if (!probeDir.isDirectory) return false
        if (!Files.isWritable(probeDir.toPath())) return false
        val probe = File.createTempFile(".linkpoint-write-probe-", ".tmp", probeDir)
        runCatching { probe.delete() }
        true
    }.getOrDefault(false)

    /**
     * Pure storage resolver returning both the resolved directory and why it was selected.
     * Never throws; defaults to `<installDir>/data` when writable and falls back to OS profile when read-only.
     */
    fun resolveStorage(
        installDir: File = installDir(),
        osName: String = runCatching { System.getProperty("os.name") ?: "" }.getOrDefault(""),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliPortable: Boolean = portableFlag,
        cliOsProfile: Boolean = osProfileFlag,
        installDirWritable: Boolean? = null,
    ): Resolution = runCatching {
        val explicitProp = props[DATA_DIR_PROP]?.trim().orEmpty()
        if (explicitProp.isNotEmpty()) {
            return Resolution(File(explicitProp), StorageMode.EXPLICIT_OVERRIDE)
        }
        val explicitEnv = env[DATA_DIR_ENV]?.trim().orEmpty()
        if (explicitEnv.isNotEmpty()) {
            return Resolution(File(explicitEnv), StorageMode.EXPLICIT_OVERRIDE)
        }

        if (isOsProfileRequested(env, props, cliOsProfile)) {
            return Resolution(
                resolveOsProfileDir(installDir, osName, env, props),
                StorageMode.OS_PROFILE_OPT_IN,
            )
        }

        val writable = installDirWritable ?: isInstallDirWritable(installDir)
        if (writable) {
            Resolution(File(installDir, DATA_SUBDIR_NAME), StorageMode.APP_RELATIVE)
        } else {
            Resolution(
                resolveOsProfileDir(installDir, osName, env, props),
                StorageMode.OS_PROFILE_FALLBACK_READ_ONLY,
            )
        }
    }.getOrElse { Resolution(File(installDir, DATA_SUBDIR_NAME), StorageMode.APP_RELATIVE) }

    /**
     * Pure data-directory resolver for production and deterministic tests.
     * Never throws; defaults to `<installDir>/data` when writable and falls back to OS profile when read-only.
     */
    fun resolveDataDir(
        installDir: File = installDir(),
        osName: String = runCatching { System.getProperty("os.name") ?: "" }.getOrDefault(""),
        env: Map<String, String> = safeEnv(),
        props: Map<String, String> = safeProps(),
        cliPortable: Boolean = portableFlag,
        cliOsProfile: Boolean = osProfileFlag,
        installDirWritable: Boolean? = null,
    ): File = resolveStorage(
        installDir = installDir,
        osName = osName,
        env = env,
        props = props,
        cliPortable = cliPortable,
        cliOsProfile = cliOsProfile,
        installDirWritable = installDirWritable,
    ).dataDir

    /** Active storage resolution (cached by [configure] for startup callers). Never throws. */
    fun activeResolution(): Resolution {
        overrideDataDir?.let { return Resolution(it, StorageMode.EXPLICIT_OVERRIDE) }
        return configuredResolution ?: resolveStorage()
    }

    /** The active persistent user-state directory. Never throws. */
    fun dataDir(): File = overrideDataDir ?: configuredResolution?.dataDir ?: resolveDataDir()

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
        val prevOsProfile = osProfileFlag
        val prevResolution = configuredResolution
        overrideDataDir = dir
        if (dir == null) configuredResolution = null
        return try {
            block()
        } finally {
            overrideDataDir = prevDir
            portableFlag = prevPortable
            osProfileFlag = prevOsProfile
            configuredResolution = prevResolution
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
        listOf(PORTABLE_PROP, STORAGE_PROP, DATA_DIR_PROP, "user.home", "os.name").forEach { key ->
            System.getProperty(key)?.let { out[key] = it }
        }
        out
    }.getOrDefault(emptyMap())
}

/**
 * Idempotent, crash-safe, one-time migration of legacy user-state files into
 * [AppDataPaths.dataDir].
 *
 * Runs at startup before `AppLog.install()` and `AppConfig.load()`:
 * - Consolidates flat install-root user state (including `linkpoint-pc.credentials`
 *   and `Cache/`) into `<installDir>/data/` through [AtomicFiles.write], verifying
 *   each copied file byte-for-byte before removing the root duplicate so stale
 *   copies do not remain at the install root.
 * - When `<installDir>/data/` contains no user state and an OS-global Linkpoint
 *   folder holds PR-#60 state, performs a one-time reverse import into
 *   `<installDir>/data/` without overwriting existing local files and without
 *   deleting files in the OS-global folder.
 * - Writes `.linkpoint-migrated-v1` in the target data root with relative
 *   metadata only (no absolute paths) once all discovered files copy cleanly;
 *   if any copy fails, the marker is omitted so the next launch resumes.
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
        val sourceKind: String = "none",
    )

    private val EXACT_USER_STATE_FILES: Set<String> = setOf(
        "linkpoint-pc.properties",
        "linkpoint-pc.credentials",
        "linkpoint-layout.properties",
        "linkpoint-pc.log",
        "linkpoint-pc.log.1",
        "linkpoint-camera-presets.txt",
        "linkpoint-inventory-favourites.txt",
        "linkpoint-pinned-outfits.txt",
        "linkpoint-macro-settings.txt",
        "linkpoint-text-mode-settings.txt",
        "linkpoint-voice-processing-settings.txt",
        "automation.macro",
        "mfa-tokens.dat",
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
        "gestures-active-" to ".txt",
        "gesture-" to ".gesture",
        "shape-" to ".wearable",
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
        "webview2",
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
        "tmp",
        "data",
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

    /** True if [name] is one of Linkpoint PC's persistent user-state stores. */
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

    /** True when [dir] already contains at least one persistent user-state file or directory. */
    fun hasUserStateEntries(dir: File): Boolean = runCatching {
        if (!dir.isDirectory) return false
        val customScripts = readCustomMacroScriptNames(dir)
        dir.listFiles()?.any { entry ->
            isLegacyUserStateEntry(entry.name, entry.isDirectory, customScripts)
        } == true
    }.getOrDefault(false)

    /**
     * Consolidate flat install-root state from [legacyDir] into [targetDir], or
     * perform a one-time reverse import from [osProfileDir] when [targetDir] has
     * no user state yet. Never throws.
     */
    fun migrateIfNeeded(
        legacyDir: File = AppDataPaths.installDir(),
        targetDir: File = AppDataPaths.dataDir(),
        osProfileDir: File? = null,
        cleanupLegacyRoot: Boolean = isSubdirectoryOf(targetDir, legacyDir),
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

        val legacyEntries = if (v1Done) {
            runCatching { legacyDir.listFiles()?.toList() }.getOrNull().orEmpty()
                .filter { entry -> isV2LegacyUserStateEntry(entry.name, entry.isDirectory) }
                .sortedBy { it.name }
        } else {
            listUserStateEntries(legacyDir)
        }
        var migrated = 0
        var skippedExisting = 0
        var failed = 0
        var sourceKind = "none"

        if (legacyEntries.isNotEmpty()) {
            sourceKind = "install-root"
            val stats = migrateEntries(legacyEntries, targetDir, deleteSourceAfterVerify = cleanupLegacyRoot)
            migrated += stats.migratedCount
            skippedExisting += stats.skippedExistingCount
            failed += stats.failedCount
        } else if (!v1Done && osProfileDir != null && osProfileDir.isDirectory) {
            val osCanonical = runCatching { osProfileDir.canonicalFile }.getOrElse { osProfileDir.absoluteFile }
            if (osCanonical != targetCanonical && osCanonical != legacyCanonical && !hasUserStateEntries(targetDir)) {
                val osEntries = listUserStateEntries(osProfileDir)
                if (osEntries.isNotEmpty()) {
                    sourceKind = "os-profile"
                    val stats = migrateEntries(osEntries, targetDir, deleteSourceAfterVerify = false)
                    migrated += stats.migratedCount
                    skippedExisting += stats.skippedExistingCount
                    failed += stats.failedCount
                }
            }
        }

        if (failed > 0) {
            return Result(
                status = Status.PARTIAL_FAILURE,
                migratedCount = migrated,
                skippedExistingCount = skippedExisting,
                failedCount = failed,
                sourceKind = sourceKind,
            )
        }

        if (!v1Done) {
            val markerText = buildString {
                appendLine("# linkpoint-data-migration v1")
                appendLine("source_kind=$sourceKind")
                appendLine("migrated=$migrated")
                appendLine("skipped_existing=$skippedExisting")
            }
            if (!AtomicFiles.writeText(markerFile, markerText)) {
                return Result(
                    status = Status.PARTIAL_FAILURE,
                    migratedCount = migrated,
                    skippedExistingCount = skippedExisting,
                    failedCount = 1,
                    sourceKind = sourceKind,
                )
            }
        }

        if (!v2Done) {
            val v2MarkerText = buildString {
                appendLine("# linkpoint-data-migration v2")
                appendLine("source_kind=$sourceKind")
                appendLine("migrated=$migrated")
                appendLine("skipped_existing=$skippedExisting")
            }
            if (!AtomicFiles.writeText(v2MarkerFile, v2MarkerText)) {
                return Result(
                    status = Status.PARTIAL_FAILURE,
                    migratedCount = migrated,
                    skippedExistingCount = skippedExisting,
                    failedCount = 1,
                    sourceKind = sourceKind,
                )
            }
        }

        Result(
            status = Status.MIGRATED,
            migratedCount = migrated,
            skippedExistingCount = skippedExisting,
            failedCount = 0,
            sourceKind = sourceKind,
        )
    }.getOrElse {
        Result(status = Status.PARTIAL_FAILURE, failedCount = 1)
    }

    private fun listUserStateEntries(dir: File): List<File> {
        val customScripts = readCustomMacroScriptNames(dir)
        return runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty()
            .filter { entry ->
                isLegacyUserStateEntry(entry.name, entry.isDirectory, customScripts)
            }
            .sortedBy { it.name }
    }

    private fun migrateEntries(
        entries: List<File>,
        targetDir: File,
        deleteSourceAfterVerify: Boolean,
    ): Result {
        var migrated = 0
        var skippedExisting = 0
        var failed = 0

        for (entry in entries) {
            val dest = File(targetDir, entry.name)
            if (entry.isDirectory) {
                val stats = copyDirectoryAtomically(entry, dest, deleteSourceAfterVerify)
                migrated += stats.migratedCount
                skippedExisting += stats.skippedExistingCount
                failed += stats.failedCount
            } else if (entry.isFile) {
                if (dest.exists()) {
                    skippedExisting++
                    if (deleteSourceAfterVerify && dest.isFile) {
                        runCatching { entry.delete() }
                    }
                } else if (copyFileAtomically(entry, dest) && verifyCopiedFile(entry, dest)) {
                    migrated++
                    if (deleteSourceAfterVerify) {
                        runCatching { entry.delete() }
                    }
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

    private fun isSubdirectoryOf(child: File, parent: File): Boolean = runCatching {
        val childPath = child.canonicalFile.toPath()
        val parentPath = parent.canonicalFile.toPath()
        childPath != parentPath && childPath.startsWith(parentPath)
    }.getOrDefault(false)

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

    private fun copyDirectoryAtomically(
        srcDir: File,
        dstDir: File,
        deleteSourceAfterVerify: Boolean,
    ): Result {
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
                val sub = copyDirectoryAtomically(child, childDst, deleteSourceAfterVerify)
                migrated += sub.migratedCount
                skippedExisting += sub.skippedExistingCount
                failed += sub.failedCount
            } else if (child.isFile) {
                if (childDst.exists()) {
                    skippedExisting++
                    if (deleteSourceAfterVerify && childDst.isFile) {
                        runCatching { child.delete() }
                    }
                } else if (copyFileAtomically(child, childDst) && verifyCopiedFile(child, childDst)) {
                    migrated++
                    if (deleteSourceAfterVerify) {
                        runCatching { child.delete() }
                    }
                } else {
                    failed++
                }
            }
        }
        if (deleteSourceAfterVerify && failed == 0) {
            runCatching {
                if (srcDir.listFiles()?.isEmpty() == true) {
                    srcDir.delete()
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

    private fun verifyCopiedFile(src: File, dst: File): Boolean = runCatching {
        if (!src.isFile || !dst.isFile) return@runCatching false
        if (src.length() != dst.length()) return@runCatching false
        src.inputStream().buffered().use { in1 ->
            dst.inputStream().buffered().use { in2 ->
                val buf1 = ByteArray(8192)
                val buf2 = ByteArray(8192)
                var equal = true
                while (equal) {
                    val n1 = in1.readNBytes(buf1, 0, buf1.size)
                    val n2 = in2.readNBytes(buf2, 0, buf2.size)
                    if (n1 != n2) {
                        equal = false
                    } else if (n1 == 0) {
                        break
                    } else if (!Arrays.equals(buf1, 0, n1, buf2, 0, n2)) {
                        equal = false
                    }
                }
                equal
            }
        }
    }.getOrDefault(false)
}
