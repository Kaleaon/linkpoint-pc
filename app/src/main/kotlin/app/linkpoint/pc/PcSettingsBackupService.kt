package app.linkpoint.pc

import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * In-memory snapshot captured before any import or scoped reset so the user can
 * revert both [AppConfig] and every affected per-account/global store file in one click.
 */
data class PcSettingsRollbackSnapshot(
    val categories: Set<PcSettingsCategory>,
    val previousConfig: AppConfig,
    val previousStoreFiles: Map<String, String?>,
    val description: String,
) {
    val affectedStoreFileCount: Int
        get() = previousStoreFiles.size
}

/** Preview summary built from a validated [PcSettingsBackupDocument] before applying restore. */
data class PcSettingsBackupPreview(
    val document: PcSettingsBackupDocument,
    val exportedAtUtc: String,
    val appVersion: String,
    val categoryEntryCounts: Map<PcSettingsCategory, Int>,
    val skippedAndroidOnlyKeys: Map<PcSettingsCategory, List<String>>,
    val availableCategories: Set<PcSettingsCategory>,
) {
    val totalApplicableEntries: Int
        get() = categoryEntryCounts.values.sum()

    val totalSkippedAndroidOnlyKeys: Int
        get() = skippedAndroidOnlyKeys.values.sumOf { it.size }
}

/** Outcome of applying a backup import or scoped category reset. */
data class PcSettingsOperationResult(
    val appliedCategories: Set<PcSettingsCategory>,
    val appliedPreferenceCount: Int,
    val appliedStoreFileCount: Int,
    val skippedAndroidOnlyKeyCount: Int,
    val rollbackSnapshot: PcSettingsRollbackSnapshot,
)

/**
 * Unified transactional settings backup, selective restore, scoped reset, and
 * one-click Undo rollback service covering [AppConfig] and all 8 registered
 * desktop feature stores.
 *
 * Guardrails:
 * - Persists [AppConfig] synchronously (`async = false`) during import, reset,
 *   and rollback so queued background writes cannot overwrite restored state.
 * - Writes all store files through [AtomicFiles.writeText] and verifies canonical
 *   path containment inside [dataDirProvider] so no path can escape the data directory.
 * - Never exports, overwrites, or resets excluded secret/device/compliance/update keys.
 */
class PcSettingsBackupService(
    private val configFileProvider: () -> File = { AppConfig.FILE },
    private val dataDirProvider: () -> File = { AtomicFiles.appDir() },
    private val appVersionProvider: () -> String = { LINKPOINT_PC_VERSION },
    private val onReloadLiveState: (AppConfig, Set<PcSettingsCategory>) -> Unit = { _, _ -> },
) {
    @Volatile
    var lastRollbackSnapshot: PcSettingsRollbackSnapshot? = null
        private set

    /**
     * Exports [selectedCategories] from [AppConfig] and registered desktop stores
     * into a pretty-printed `schemaVersion` 1 JSON string.
     */
    fun exportBackup(
        selectedCategories: Set<PcSettingsCategory> = PcSettingsCategory.entries.toSet(),
        mode: PcBackupExportMode = PcBackupExportMode.FULL_DESKTOP,
        now: Instant = Instant.now(),
    ): String {
        val config = AppConfig.load(configFileProvider())
        val dataDir = dataDirProvider()
        val categoriesMap = LinkedHashMap<PcSettingsCategory, Map<String, PcTypedPrefValue>>()

        for (category in PcSettingsCategory.entries) {
            if (category !in selectedCategories) continue
            val entries = LinkedHashMap<String, PcTypedPrefValue>()
            for (binding in PcSettingsKeyRegistry.pcBindingsFor(category)) {
                if (mode == PcBackupExportMode.ANDROID_COMPATIBLE && !binding.androidAllowlisted) continue
                if (PcSettingsKeyRegistry.isExcludedKey(binding.key)) continue
                val value = binding.read(config) ?: continue
                entries[binding.key] = value
            }
            if (category == PcSettingsCategory.SOCIAL_AO) {
                for ((aoKey, aoText) in config.aoProfiles.entries.sortedBy { it.key }) {
                    if (aoKey.startsWith("ao_profile_") &&
                        aoKey.length > "ao_profile_".length &&
                        aoText.isNotBlank() &&
                        !PcSettingsKeyRegistry.isExcludedKey(aoKey)
                    ) {
                        entries[aoKey] = PcTypedPrefValue.StringVal(aoText)
                    }
                }
            }
            categoriesMap[category] = entries
        }

        val storesMap = LinkedHashMap<PcDesktopStoreId, Map<String, String>>()
        if (mode == PcBackupExportMode.FULL_DESKTOP) {
            for (category in PcSettingsCategory.entries) {
                if (category !in selectedCategories) continue
                for (storeId in PcDesktopStoreId.storesFor(category)) {
                    val discovered = storeId.discoverFiles(dataDir)
                    if (discovered.isEmpty()) continue
                    val fileContents = LinkedHashMap<String, String>()
                    for (file in discovered) {
                        if (!storeId.acceptsFileName(file.name)) continue
                        if (!isContainedInDataDir(dataDir, file)) continue
                        val raw = AtomicFiles.readTextOrNull(file) ?: continue
                        fileContents[file.name] = raw
                    }
                    if (fileContents.isNotEmpty()) {
                        storesMap[storeId] = fileContents
                    }
                }
            }
        }

        val doc = PcSettingsBackupDocument(
            schemaVersion = PcSettingsBackupCodec.CURRENT_SCHEMA_VERSION,
            exportedAtUtc = DateTimeFormatter.ISO_INSTANT.format(now),
            appVersion = appVersionProvider(),
            categories = categoriesMap,
            desktopStores = storesMap,
        )
        return PcSettingsBackupCodec.encode(doc, mode)
    }

    /** Exports [selectedCategories] and writes atomically to [targetFile]. Returns true on success. */
    fun exportBackupToFile(
        targetFile: File,
        selectedCategories: Set<PcSettingsCategory> = PcSettingsCategory.entries.toSet(),
        mode: PcBackupExportMode = PcBackupExportMode.FULL_DESKTOP,
        now: Instant = Instant.now(),
    ): Boolean {
        val json = exportBackup(selectedCategories, mode, now)
        return AtomicFiles.writeText(targetFile, json)
    }

    /** Decodes and previews a backup JSON string fail-closed. */
    fun previewBackup(rawJson: String): Result<PcSettingsBackupPreview> =
        toPreviewResult(PcSettingsBackupCodec.decode(rawJson))

    /** Reads [file] (enforcing the 2 MiB limit before parsing) and builds a restore preview. */
    fun previewBackupFile(file: File): Result<PcSettingsBackupPreview> =
        toPreviewResult(PcSettingsBackupCodec.decodeFile(file))

    private fun toPreviewResult(parsed: PcSettingsBackupParseResult): Result<PcSettingsBackupPreview> =
        when (parsed) {
            is PcSettingsBackupParseResult.Failure -> Result.failure(
                IllegalArgumentException("${parsed.error.name}: ${parsed.detail}"),
            )
            is PcSettingsBackupParseResult.Success -> {
                val doc = parsed.document
                val counts = LinkedHashMap<PcSettingsCategory, Int>()
                for (category in PcSettingsCategory.entries) {
                    counts[category] = doc.applicableCountFor(category)
                }
                Result.success(
                    PcSettingsBackupPreview(
                        document = doc,
                        exportedAtUtc = doc.exportedAtUtc.ifBlank { "Unknown" },
                        appVersion = doc.appVersion.ifBlank { "Unknown" },
                        categoryEntryCounts = counts,
                        skippedAndroidOnlyKeys = doc.skippedAndroidOnlyKeys,
                        availableCategories = doc.nonEmptyCategories(),
                    ),
                )
            }
        }

    /**
     * Transactionally imports [selectedCategories] from a validated [document].
     * Captures a [PcSettingsRollbackSnapshot] first, persists [AppConfig] synchronously,
     * writes restored desktop store files via [AtomicFiles], and invokes [onReloadLiveState].
     */
    fun importBackup(
        document: PcSettingsBackupDocument,
        selectedCategories: Set<PcSettingsCategory>,
    ): PcSettingsOperationResult {
        val effectiveCategories = selectedCategories.filterTo(LinkedHashSet()) { it in PcSettingsCategory.entries }
        val configFile = configFileProvider()
        val dataDir = dataDirProvider()
        val previousConfig = AppConfig.load(configFile)

        // Identify all store files that will be written and capture their prior contents.
        val plannedStoreWrites = LinkedHashMap<String, String>()
        for (category in effectiveCategories) {
            for (storeId in PcDesktopStoreId.storesFor(category)) {
                val incomingFiles = document.desktopStores[storeId].orEmpty()
                for ((fileName, content) in incomingFiles) {
                    require(storeId.acceptsFileName(fileName)) {
                        "Invalid desktop store filename '$fileName' for ${storeId.wireKey}"
                    }
                    val target = resolveSafeStoreFile(dataDir, fileName)
                        ?: throw IllegalArgumentException("Store path '$fileName' escapes application data directory")
                    plannedStoreWrites[target.name] = content
                }
            }
        }

        val previousStoreFiles = LinkedHashMap<String, String?>()
        for (fileName in plannedStoreWrites.keys) {
            val target = resolveSafeStoreFile(dataDir, fileName) ?: continue
            previousStoreFiles[fileName] = if (target.isFile) AtomicFiles.readTextOrNull(target) else null
        }

        val snapshot = PcSettingsRollbackSnapshot(
            categories = effectiveCategories,
            previousConfig = previousConfig,
            previousStoreFiles = previousStoreFiles,
            description = "Restored ${effectiveCategories.size} category(ies) from backup",
        )

        var updatedConfig = previousConfig
        var appliedPrefCount = 0
        var skippedCount = 0

        for (category in effectiveCategories) {
            val incoming = document.categories[category].orEmpty()
            for ((key, typedValue) in incoming) {
                if (PcSettingsKeyRegistry.isExcludedKey(key)) continue
                val resolved = PcSettingsKeyRegistry.resolve(key) ?: continue
                if (resolved.category != category) continue
                if (!resolved.supportedOnPc) {
                    skippedCount++
                    continue
                }
                val binding = PcSettingsKeyRegistry.pcBinding(key)
                if (binding != null) {
                    updatedConfig = binding.apply(updatedConfig, typedValue)
                    appliedPrefCount++
                } else if (key.startsWith("ao_profile_") && typedValue is PcTypedPrefValue.StringVal) {
                    val nextAo = updatedConfig.aoProfiles.toMutableMap()
                    if (typedValue.value.isBlank()) {
                        nextAo.remove(key)
                    } else {
                        nextAo[key] = typedValue.value
                    }
                    updatedConfig = updatedConfig.copy(aoProfiles = nextAo)
                    appliedPrefCount++
                }
            }
        }

        // Persist AppConfig synchronously so queued background writes cannot clobber restored state.
        updatedConfig.save(configFile, async = false)

        var appliedStoreCount = 0
        for ((fileName, content) in plannedStoreWrites) {
            val target = resolveSafeStoreFile(dataDir, fileName)
                ?: throw IllegalStateException("Store path '$fileName' escapes application data directory")
            if (AtomicFiles.writeText(target, content)) {
                appliedStoreCount++
            }
        }

        lastRollbackSnapshot = snapshot
        onReloadLiveState(updatedConfig, effectiveCategories)
        return PcSettingsOperationResult(
            appliedCategories = effectiveCategories,
            appliedPreferenceCount = appliedPrefCount,
            appliedStoreFileCount = appliedStoreCount,
            skippedAndroidOnlyKeyCount = skippedCount,
            rollbackSnapshot = snapshot,
        )
    }

    /**
     * Resets [selectedCategories] across both [AppConfig] and matching per-account/global
     * desktop store files to defaults while preserving excluded keys and unselected categories.
     */
    fun resetCategories(selectedCategories: Set<PcSettingsCategory>): PcSettingsOperationResult {
        val effectiveCategories = selectedCategories.filterTo(LinkedHashSet()) { it in PcSettingsCategory.entries }
        val configFile = configFileProvider()
        val dataDir = dataDirProvider()
        val previousConfig = AppConfig.load(configFile)
        val defaults = AppConfig(deviceId = previousConfig.deviceId)

        // Discover all existing store files belonging to selectedCategories for rollback capture & reset.
        val filesToReset = LinkedHashMap<String, File>()
        for (category in effectiveCategories) {
            for (storeId in PcDesktopStoreId.storesFor(category)) {
                for (file in storeId.discoverFiles(dataDir)) {
                    if (isContainedInDataDir(dataDir, file)) {
                        filesToReset[file.name] = file
                    }
                }
            }
        }

        val previousStoreFiles = LinkedHashMap<String, String?>()
        for ((fileName, file) in filesToReset) {
            previousStoreFiles[fileName] = AtomicFiles.readTextOrNull(file)
        }

        val snapshot = PcSettingsRollbackSnapshot(
            categories = effectiveCategories,
            previousConfig = previousConfig,
            previousStoreFiles = previousStoreFiles,
            description = "Reset ${effectiveCategories.size} category(ies) to defaults",
        )

        var updatedConfig = previousConfig
        var resetPrefCount = 0
        for (category in effectiveCategories) {
            for (binding in PcSettingsKeyRegistry.pcBindingsFor(category)) {
                if (PcSettingsKeyRegistry.isExcludedKey(binding.key)) continue
                updatedConfig = binding.reset(updatedConfig, defaults)
                resetPrefCount++
            }
            if (category == PcSettingsCategory.SOCIAL_AO && updatedConfig.aoProfiles.isNotEmpty()) {
                resetPrefCount += updatedConfig.aoProfiles.size
                updatedConfig = updatedConfig.copy(aoProfiles = emptyMap())
            }
        }

        updatedConfig.save(configFile, async = false)

        var resetStoreCount = 0
        for ((_, file) in filesToReset) {
            if (isContainedInDataDir(dataDir, file) && file.isFile) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    resetStoreCount++
                }
            }
        }

        lastRollbackSnapshot = snapshot
        onReloadLiveState(updatedConfig, effectiveCategories)
        return PcSettingsOperationResult(
            appliedCategories = effectiveCategories,
            appliedPreferenceCount = resetPrefCount,
            appliedStoreFileCount = resetStoreCount,
            skippedAndroidOnlyKeyCount = 0,
            rollbackSnapshot = snapshot,
        )
    }

    /**
     * Restores exact prior [AppConfig] and raw store file contents from [snapshot].
     * Persists [AppConfig] synchronously and writes/deletes store files safely inside [dataDirProvider].
     */
    fun restoreRollback(snapshot: PcSettingsRollbackSnapshot): Boolean {
        val configFile = configFileProvider()
        val dataDir = dataDirProvider()
        val configOk = snapshot.previousConfig.save(configFile, async = false)
        var storesOk = true
        for ((fileName, previousContent) in snapshot.previousStoreFiles) {
            val target = resolveSafeStoreFile(dataDir, fileName)
            if (target == null) {
                storesOk = false
                continue
            }
            if (previousContent == null) {
                if (target.isFile && !runCatching { target.delete() }.getOrDefault(false)) {
                    storesOk = false
                }
            } else {
                if (!AtomicFiles.writeText(target, previousContent)) {
                    storesOk = false
                }
            }
        }
        if (lastRollbackSnapshot == snapshot) {
            lastRollbackSnapshot = null
        }
        onReloadLiveState(snapshot.previousConfig, snapshot.categories)
        return configOk && storesOk
    }

    private fun resolveSafeStoreFile(dataDir: File, fileName: String): File? {
        if (!PcSettingsKeyRegistry.isSafeLeafFileName(fileName)) return null
        if (PcSettingsKeyRegistry.isExcludedStoreFileName(fileName.lowercase())) return null
        val candidate = File(dataDir, fileName)
        return if (isContainedInDataDir(dataDir, candidate)) candidate else null
    }

    private fun isContainedInDataDir(dataDir: File, candidate: File): Boolean = runCatching {
        val dirCanonical = dataDir.canonicalFile.toPath()
        val candCanonical = candidate.canonicalFile.toPath()
        candCanonical.parent == dirCanonical && candCanonical.startsWith(dirCanonical)
    }.getOrDefault(false)
}
