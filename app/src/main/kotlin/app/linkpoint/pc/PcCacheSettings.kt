package app.linkpoint.pc

import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Settings tab's cache section (mirror cycle 75, C3) — the Swing form
 * for the bridge's disk cache, following the existing Apply-button +
 * summary-label section pattern in `Main.kt`.
 *
 * Total-limit presets (512 MB / 2 GB / 10 GB / 25 GB / 50 GB / 100 GB) +
 * a limit field, per-bucket enable checkboxes + per-bucket Clear buttons,
 * Clear All (confirm dialog — Android HAS a confirm here, unlike the M2
 * cache-screen-spec's no-confirm rule; the disk store makes clearing
 * destructive-slow, so the confirm follows Android and the spec §5.1
 * no-confirm line is amended by this landing), Refresh (re-reads the
 * overview), used/limit + free-space lines + the over-free-space warning
 * verbatim from Android ("Configured cap exceeds current free space —
 * LRU eviction trims caches automatically"). Reads `AppConfig` keys;
 * applies through the live [PcAssetCacheManager].
 *
 * `cacheLocationExternal` is stored but IGNORED on Windows — the bridge
 * has no external dir, and the visible line below says so (spec §4.4,
 * O-C75-4). No second root is invented.
 *
 * The `streaming/` row is honest about its state: the bucket is external
 * (tracked-only, no files yet), so its Clear button clears the tracked
 * provider (currently a no-op) and its used line reads "external — no
 * files yet". The per-fetcher rows (Textures / Meshes & sculpts /
 * Sounds) stay out of this section — their disk hooks wait on the base
 * commonMain cache port (O-C75-BASE); only the Downloads row (the
 * `PcCachingHttp` store) is live.
 */
class PcCacheSettingsSection(
    private val manager: PcAssetCacheManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onStatus: (String) -> Unit,
) {
    private val limitField = PcAccessibleControls.accessibleTextField("Total cache limit (MB)", columns = 8)
    private val bucketBoxes: Map<PcCacheBucket, JCheckBox> =
        PcCacheBucket.entries.associateWith { JCheckBox(it.label) }
    private val bucketClearButtons: Map<PcCacheBucket, JButton> =
        PcCacheBucket.entries.associateWith { JButton(PcStrings.base("common.clear")) }
    private val bucketUsedLabels: Map<PcCacheBucket, JLabel> =
        PcCacheBucket.entries.associateWith { JLabel() }
    private val summaryLabel = JLabel()
    private val freeSpaceLabel = JLabel()
    private val warningLabel = JLabel(
        "Configured cap exceeds current free space — LRU eviction trims caches automatically",
    )
    private val applyButton = JButton(PcStrings.desktop("Apply cache settings"))
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val clearAllButton = JButton(PcStrings.desktop("Clear all caches"))

    /** Confirmation prompt hook for Clear All (overridable in headless tests). */
    internal var confirmClearAll: (String) -> Boolean = { total ->
        JOptionPane.showConfirmDialog(
            applyButton,
            "Clear all caches? This deletes $total of cached files. They re-download on demand.",
            "Clear all caches",
            JOptionPane.YES_NO_OPTION,
        ) == JOptionPane.YES_OPTION
    }

    init {
        applyButton.addActionListener { applyFromUi() }
        refreshButton.addActionListener { refreshOverview() }
        clearAllButton.addActionListener { clearAllFromUi() }
        for (bucket in PcCacheBucket.entries) {
            bucketClearButtons.getValue(bucket).addActionListener { clearBucketFromUi(bucket) }
        }
        // Bucket checkboxes stage until Apply, like the other sections —
        // no listener needed until the Apply button is pressed.
    }

    private fun setMutatingButtonsEnabled(enabled: Boolean) {
        applyButton.isEnabled = enabled
        clearAllButton.isEnabled = enabled
        for (button in bucketClearButtons.values) {
            button.isEnabled = enabled
        }
    }

    private fun applyOverviewToUi(overview: PcCacheOverview) {
        summaryLabel.text = "Used ${PcAssetCacheManager.formatBytes(overview.totalBytesUsed)}" +
            " of ${PcAssetCacheManager.formatMbBudget((overview.totalLimitBytes / (1024L * 1024L)).toInt())}" +
            " total · ${overview.buckets.sumOf { it.entryCount }} entries"
        freeSpaceLabel.text =
            "Free disk space: ${PcAssetCacheManager.formatBytes(overview.freeDiskBytes)}" +
                " · Cache root: ${overview.rootPath}"
        warningLabel.isVisible = overview.totalLimitBytes > overview.freeDiskBytes
        for (row in overview.buckets) {
            val label = bucketUsedLabels.getValue(row.bucket)
            label.text = if (row.bucket == PcCacheBucket.STREAMING) {
                "external — no files yet"
            } else if (!row.enabled) {
                "disabled"
            } else {
                "${PcAssetCacheManager.formatBytes(row.bytesUsed)} / " +
                    PcAssetCacheManager.formatBytes(row.limitBytes) +
                    " · ${row.entryCount} entries · ${row.hits} hits / ${row.misses} misses"
            }
        }
    }

    /** Load the stored prefs into the controls, then refresh the overview. */
    fun refreshFromConfig() {
        scope.launch {
            val (account, overview) = withContext(ioDispatcher) {
                AppConfig.load() to manager.overview()
            }
            SwingUtilities.invokeLater {
                limitField.text = account.cacheTotalLimitMb.toString()
                for (bucket in PcCacheBucket.entries) {
                    bucketBoxes.getValue(bucket).isSelected =
                        account.cacheBucketEnabled[bucket.dirName] ?: true
                }
                applyOverviewToUi(overview)
            }
        }
    }

    /** Re-read the live manager state into the summary + per-bucket lines. */
    fun refreshOverview() {
        scope.launch {
            val overview = withContext(ioDispatcher) { manager.overview() }
            SwingUtilities.invokeLater {
                applyOverviewToUi(overview)
            }
        }
    }

    internal fun applyFromUi() {
        val rawLimitText = limitField.text.trim()
        val enabled = PcCacheBucket.entries.associate { bucket ->
            bucket.dirName to (bucketBoxes.getValue(bucket).isSelected)
        }
        setMutatingButtonsEnabled(false)
        scope.launch {
            var appliedLimitMb: Int? = null
            var overview: PcCacheOverview? = null
            try {
                withContext(ioDispatcher) {
                    val account = AppConfig.load()
                    val limitMb = rawLimitText.toIntOrNull()?.coerceIn(
                        PcAssetCacheManager.MIN_TOTAL_LIMIT_MB,
                        PcAssetCacheManager.MAX_TOTAL_LIMIT_MB,
                    ) ?: account.cacheTotalLimitMb
                    val saved = account.copy(
                        cacheTotalLimitMb = limitMb,
                        cacheBucketEnabled = enabled,
                    )
                    saved.save()
                    manager.setTotalLimitMb(limitMb)
                    for (bucket in PcCacheBucket.entries) {
                        manager.setBucketEnabled(bucket, enabled.getValue(bucket.dirName))
                    }
                    appliedLimitMb = limitMb
                    overview = manager.overview()
                }
            } finally {
                val finalLimitMb = appliedLimitMb
                val finalOverview = overview
                SwingUtilities.invokeLater {
                    if (finalLimitMb != null) {
                        limitField.text = finalLimitMb.toString()
                    }
                    if (finalOverview != null) {
                        applyOverviewToUi(finalOverview)
                    }
                    setMutatingButtonsEnabled(true)
                    if (finalLimitMb != null) {
                        onStatus("Cache settings saved — total limit ${PcAssetCacheManager.formatMbBudget(finalLimitMb)}.")
                    }
                }
            }
        }
    }

    internal fun clearAllFromUi() {
        setMutatingButtonsEnabled(false)
        scope.launch {
            val total = try {
                withContext(ioDispatcher) {
                    PcAssetCacheManager.formatBytes(manager.overview().totalBytesUsed)
                }
            } catch (t: Throwable) {
                SwingUtilities.invokeLater { setMutatingButtonsEnabled(true) }
                throw t
            }
            SwingUtilities.invokeLater {
                val confirmed = confirmClearAll(total)
                if (!confirmed) {
                    setMutatingButtonsEnabled(true)
                    return@invokeLater
                }
                scope.launch {
                    var overview: PcCacheOverview? = null
                    try {
                        overview = withContext(ioDispatcher) {
                            manager.clearAll()
                            manager.overview()
                        }
                    } finally {
                        val finalOverview = overview
                        SwingUtilities.invokeLater {
                            if (finalOverview != null) {
                                applyOverviewToUi(finalOverview)
                            }
                            setMutatingButtonsEnabled(true)
                            if (finalOverview != null) {
                                onStatus("All caches cleared ($total deleted).")
                            }
                        }
                    }
                }
            }
        }
    }

    internal fun clearBucketFromUi(bucket: PcCacheBucket) {
        setMutatingButtonsEnabled(false)
        scope.launch {
            var overview: PcCacheOverview? = null
            try {
                overview = withContext(ioDispatcher) {
                    manager.clearBucket(bucket)
                    manager.overview()
                }
            } finally {
                val finalOverview = overview
                SwingUtilities.invokeLater {
                    if (finalOverview != null) {
                        applyOverviewToUi(finalOverview)
                    }
                    setMutatingButtonsEnabled(true)
                    if (finalOverview != null) {
                        onStatus("${bucket.label} cache cleared.")
                    }
                }
            }
        }
    }

    /**
     * Add this section's rows to the Settings form via [srow], starting at
     * [firstRow]. Returns the next free row number.
     */
    fun addRows(srow: (Int, JComponent) -> Unit, firstRow: Int): Int {
        var row = firstRow
        srow(row++, JLabel(PcStrings.desktop("Cache — disk cache (streaming cache)")))
        val limitRow = PcAccessibleControls.accessibleFormRow(
            PcStrings.desktop("Total cache limit (MB):"),
            limitField,
            JLabel(PcStrings.desktop("(256–102400, default 2048)")),
        )
        srow(row++, limitRow)
        val presetsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        for ((label, mb) in PRESETS) {
            val button = JButton(label)
            button.addActionListener { limitField.text = mb.toString() }
            presetsRow.add(button)
        }
        srow(row++, presetsRow)
        for (bucket in PcCacheBucket.entries) {
            val bucketRow = JPanel(FlowLayout(FlowLayout.LEFT))
            bucketRow.add(bucketBoxes.getValue(bucket))
            bucketRow.add(bucketClearButtons.getValue(bucket))
            bucketRow.add(bucketUsedLabels.getValue(bucket))
            if (bucket == PcCacheBucket.STREAMING) {
                bucketRow.add(JLabel(PcStrings.desktop("No media engine yet — the streaming store is reserved, nothing writes here.")))
            }
            srow(row++, bucketRow)
        }
        val buttonsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        buttonsRow.add(applyButton)
        buttonsRow.add(refreshButton)
        buttonsRow.add(clearAllButton)
        srow(row++, buttonsRow)
        srow(row++, summaryLabel)
        srow(row++, freeSpaceLabel)
        srow(row++, warningLabel)
        srow(row++, JLabel(PcStrings.desktop("External storage is not a Windows concept — the cache lives in Cache/ next to the app.")))
        srow(row++, JLabel(PcStrings.desktop("Downloads (map tiles, playlists, web images) cache through the HTTP layer now. Textures, meshes and sounds wait on the base cache port (O-C75-BASE).")))
        refreshFromConfig()
        return row
    }

    companion object {
        /** Preset buttons (label to MiB), Android's presets verbatim. */
        val PRESETS: List<Pair<String, Int>> = listOf(
            "512 MB" to 512,
            "2 GB" to 2048,
            "10 GB" to 10240,
            "25 GB" to 25600,
            "50 GB" to 51200,
            "100 GB" to 102400,
        )
    }
}
