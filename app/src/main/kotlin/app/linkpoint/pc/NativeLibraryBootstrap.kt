package app.linkpoint.pc

import java.io.File

/**
 * Startup bootstrap that keeps native library loading and transient native
 * extractions inside the Linkpoint PC application directory.
 *
 * Packaged Windows launches (`jpackage` app-image and `LinkpointPC.bat`) pass
 * all six native/temp JVM properties explicitly. This bootstrap runs at the
 * start of `main()` before any native loader (JNA DPAPI, LWJGL OpenGL/OpenAL/
 * STB, WebRTC, or XInput) to:
 * 1. Create the effective app-local temp directory (`<installDir>/tmp/natives`
 *    or an explicit launcher override) if missing.
 * 2. Pin any unset native/temp system properties (and replace OS-global
 *    default `java.io.tmpdir`) without overwriting explicit launcher overrides.
 * 3. Prune stale version folders and stale extracted native files from older
 *    app versions under the app-local temp directory.
 *
 * Non-throwing by design so restricted environments or filesystem errors never
 * block startup.
 */
object NativeLibraryBootstrap {
    const val PROP_JAVA_IO_TMPDIR: String = "java.io.tmpdir"
    const val PROP_LWJGL_LIBRARY_PATH: String = "org.lwjgl.librarypath"
    const val PROP_LWJGL_EXTRACT_PATH: String = "org.lwjgl.system.SharedLibraryExtractPath"
    const val PROP_JNA_BOOT_LIBRARY_PATH: String = "jna.boot.library.path"
    const val PROP_JNA_TMPDIR: String = "jna.tmpdir"
    const val PROP_JAVA_LIBRARY_PATH: String = "java.library.path"

    const val VERSION_MARKER_NAME: String = ".linkpoint-natives-version"

    private val VERSION_DIR_REGEX = Regex("""^(?:v)?\d+(?:\.\d+){1,3}(?:[-+][A-Za-z0-9._-]+)?$""", RegexOption.IGNORE_CASE)

    private val STALE_NATIVE_EXTENSIONS = setOf(".dll", ".so", ".dylib", ".tmp")
    private val STALE_NATIVE_PREFIXES = listOf("webrtc-java", "jna", "lwjgl", "openal")

    data class Result(
        val nativesDir: File,
        val tempDir: File,
        val tempDirReady: Boolean,
        val pinnedProperties: Map<String, String>,
        val prunedStaleCount: Int,
    )

    /**
     * Initialize native library and app-local temp properties. Never throws.
     */
    fun initialize(
        installDir: File = AppDataPaths.installDir(),
        currentVersion: String = LINKPOINT_PC_VERSION,
        getProperty: (String) -> String? = { key -> runCatching { System.getProperty(key) }.getOrNull() },
        setProperty: (String, String) -> Unit = { key, value -> runCatching { System.setProperty(key, value) } },
        env: Map<String, String> = runCatching { System.getenv() }.getOrDefault(emptyMap()),
    ): Result {
        val absInstallDir = runCatching { installDir.absoluteFile }.getOrElse { installDir }
        val appDir = File(absInstallDir, "app")
        val nativesDir = File(appDir, "natives")
        val defaultTempDir = File(File(absInstallDir, "tmp"), "natives")

        return runCatching {
            val pinned = LinkedHashMap<String, String>()

            val existingTmp = getProperty(PROP_JAVA_IO_TMPDIR)?.trim().orEmpty()
            val effectiveTempDir = if (existingTmp.isEmpty() || isOsDefaultTempDir(existingTmp, env)) {
                setProperty(PROP_JAVA_IO_TMPDIR, defaultTempDir.path)
                pinned[PROP_JAVA_IO_TMPDIR] = defaultTempDir.path
                defaultTempDir
            } else {
                File(existingTmp)
            }

            val tempDirReady = runCatching {
                effectiveTempDir.isDirectory || effectiveTempDir.mkdirs() || effectiveTempDir.isDirectory
            }.getOrDefault(false)

            fun pinIfMissing(key: String, value: String) {
                val existing = getProperty(key)?.trim().orEmpty()
                if (existing.isEmpty()) {
                    setProperty(key, value)
                    pinned[key] = value
                }
            }

            pinIfMissing(PROP_LWJGL_EXTRACT_PATH, effectiveTempDir.path)
            pinIfMissing(PROP_JNA_TMPDIR, effectiveTempDir.path)
            pinIfMissing(PROP_LWJGL_LIBRARY_PATH, nativesDir.path)
            pinIfMissing(PROP_JNA_BOOT_LIBRARY_PATH, nativesDir.path)
            pinIfMissing(
                PROP_JAVA_LIBRARY_PATH,
                "${nativesDir.path}${File.pathSeparator}${appDir.path}${File.pathSeparator}${absInstallDir.path}",
            )

            val prunedCount = if (tempDirReady && isInsideDirectory(effectiveTempDir, absInstallDir)) {
                pruneStaleEntries(effectiveTempDir, currentVersion)
            } else {
                0
            }

            Result(
                nativesDir = nativesDir,
                tempDir = effectiveTempDir,
                tempDirReady = tempDirReady,
                pinnedProperties = pinned,
                prunedStaleCount = prunedCount,
            )
        }.getOrElse {
            Result(
                nativesDir = nativesDir,
                tempDir = defaultTempDir,
                tempDirReady = false,
                pinnedProperties = emptyMap(),
                prunedStaleCount = 0,
            )
        }
    }

    internal fun isOsDefaultTempDir(rawPath: String, env: Map<String, String>): Boolean {
        val normTarget = normalizePathForComparison(rawPath)
        if (normTarget.isEmpty()) return true
        if (normTarget == "/tmp" || normTarget == "/var/tmp") return true

        val envKeys = listOf("TEMP", "TMP", "TMPDIR")
        for (key in envKeys) {
            val envVal = env[key]?.trim().orEmpty()
            if (envVal.isNotEmpty() && normalizePathForComparison(envVal) == normTarget) {
                return true
            }
        }
        val lower = normTarget.lowercase()
        return lower.endsWith("/appdata/local/temp") || lower.endsWith("/windows/temp")
    }

    private fun normalizePathForComparison(rawPath: String): String = runCatching {
        val unified = rawPath.trim().replace('\\', '/').trimEnd('/')
        if (unified.isEmpty() && rawPath.trim().isNotEmpty()) "/" else unified
    }.getOrDefault("")

    private fun isInsideDirectory(candidate: File, parent: File): Boolean = runCatching {
        val parentPath = parent.toPath().toAbsolutePath().normalize()
        val candidatePath = candidate.toPath().toAbsolutePath().normalize()
        candidatePath.startsWith(parentPath)
    }.getOrDefault(false)

    private fun pruneStaleEntries(tempDir: File, currentVersion: String): Int {
        var pruned = 0
        val normalizedCurrent = normalizeVersionName(currentVersion)
        val children = runCatching { tempDir.listFiles()?.toList() }.getOrNull().orEmpty()

        for (child in children) {
            if (!child.isDirectory) continue
            if (!VERSION_DIR_REGEX.matches(child.name)) continue
            if (normalizeVersionName(child.name).equals(normalizedCurrent, ignoreCase = true)) continue
            if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                pruned++
            }
        }

        val markerFile = File(tempDir, VERSION_MARKER_NAME)
        val previousVersion = runCatching {
            if (markerFile.isFile) markerFile.readText().trim() else ""
        }.getOrDefault("")

        if (previousVersion.isNotEmpty() &&
            !normalizeVersionName(previousVersion).equals(normalizedCurrent, ignoreCase = true)
        ) {
            for (child in children) {
                if (!child.isFile || child.name == VERSION_MARKER_NAME) continue
                if (!looksLikeExtractedNativeFile(child.name)) continue
                if (runCatching { child.delete() }.getOrDefault(false)) {
                    pruned++
                }
            }
        }

        if (!previousVersion.equals(currentVersion, ignoreCase = false)) {
            runCatching { markerFile.writeText("$currentVersion\n") }
        }

        return pruned
    }

    private fun normalizeVersionName(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("v", ignoreCase = true) && trimmed.length > 1 && trimmed[1].isDigit()) {
            trimmed.substring(1)
        } else {
            trimmed
        }
    }

    private fun looksLikeExtractedNativeFile(name: String): Boolean {
        val lower = name.lowercase()
        return STALE_NATIVE_EXTENSIONS.any { lower.endsWith(it) } ||
            STALE_NATIVE_PREFIXES.any { lower.startsWith(it) }
    }
}
