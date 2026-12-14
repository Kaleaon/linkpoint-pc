package app.linkpoint.pc

import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JTextField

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
    private val onStatus: (String) -> Unit,
) {
    private val limitField = JTextField(8)
    private val bucketBoxes: Map<PcCacheBucket, JCheckBox> =
        PcCacheBucket.entries.associateWith { JCheckBox(it.label) }
    private val bucketUsedLabels: Map<PcCacheBucket, JLabel> =
        PcCacheBucket.entries.associateWith { JLabel() }
    private val summaryLabel = JLabel()
    private val freeSpaceLabel = JLabel()
    private val warningLabel = JLabel(
        "Configured cap exceeds current free space — LRU eviction trims caches automatically",
    )
    private val applyButton = locButton("pc.ui.apply_cache_settings")
    private val refreshButton = locButton("pc.ui.refresh")
    private val clearAllButton = locButton("pc.ui.clear_all_caches")

    init {
        applyButton.addActionListener { applyFromUi() }
        refreshButton.addActionListener { refreshOverview() }
        clearAllButton.addActionListener { clearAllFromUi() }
        // Bucket checkboxes stage until Apply, like the other sections —
        // no listener needed until the Apply button is pressed.
    }

    /** Load the stored prefs into the controls, then refresh the overview. */
    fun refreshFromConfig() {
        val account = AppConfig.load()
        limitField.text = account.cacheTotalLimitMb.toString()
        for (bucket in PcCacheBucket.entries) {
            bucketBoxes.getValue(bucket).isSelected =
                account.cacheBucketEnabled[bucket.dirName] ?: true
        }
        refreshOverview()
    }

    /** Re-read the live manager state into the summary + per-bucket lines. */
    fun refreshOverview() {
        val overview = manager.overview()
        summaryLabel.text = pcFmt("pc.tpl.cache_used", PcAssetCacheManager.formatBytes(overview.totalBytesUsed)) +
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

    private fun applyFromUi() {
        val account = AppConfig.load()
        val limitMb = limitField.text.trim().toIntOrNull()?.coerceIn(
            PcAssetCacheManager.MIN_TOTAL_LIMIT_MB,
            PcAssetCacheManager.MAX_TOTAL_LIMIT_MB,
        ) ?: account.cacheTotalLimitMb
        val enabled = PcCacheBucket.entries.associate { bucket ->
            bucket.dirName to (bucketBoxes.getValue(bucket).isSelected)
        }
        val saved = account.copy(
            cacheTotalLimitMb = limitMb,
            cacheBucketEnabled = enabled,
        )
        saved.save()
        manager.setTotalLimitMb(limitMb)
        for (bucket in PcCacheBucket.entries) {
            manager.setBucketEnabled(bucket, enabled.getValue(bucket.dirName))
        }
        limitField.text = limitMb.toString()
        refreshOverview()
        onStatus("Cache settings saved — total limit ${PcAssetCacheManager.formatMbBudget(limitMb)}.")
    }

    private fun clearAllFromUi() {
        val total = PcAssetCacheManager.formatBytes(manager.overview().totalBytesUsed)
        val answer = JOptionPane.showConfirmDialog(
            applyButton,
            "Clear all caches? This deletes $total of cached files. They re-download on demand.",pcStr("pc.ui.clear_all_caches"),
            JOptionPane.YES_NO_OPTION,
        )
        if (answer != JOptionPane.YES_OPTION) return
        manager.clearAll()
        refreshOverview()
        onStatus("All caches cleared ($total deleted).")
    }

    /**
     * Add this section's rows to the Settings form via [srow], starting at
     * [firstRow]. Returns the next free row number.
     */
    fun addRows(srow: (Int, JComponent) -> Unit, firstRow: Int): Int {
        var row = firstRow
        srow(row++, locLabel("pc.ui.cache_disk_cache_streaming_cache"))
        val limitRow = JPanel(FlowLayout(FlowLayout.LEFT))
        limitRow.add(locLabel("pc.ui.total_cache_limit_mb"))
        limitRow.add(limitField)
        limitRow.add(locLabel("pc.ui.s_256_102400_default_2048"))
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
            val clearButton = locButton("pc.ui.clear")
            clearButton.addActionListener {
                manager.clearBucket(bucket)
                refreshOverview()
                onStatus("${bucket.label} cache cleared.")
            }
            bucketRow.add(clearButton)
            bucketRow.add(bucketUsedLabels.getValue(bucket))
            if (bucket == PcCacheBucket.STREAMING) {
                bucketRow.add(locLabel("pc.ui.no_media_engine_yet_the_streaming_store_is_reser"))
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
        srow(row++, locLabel("pc.ui.external_storage_is_not_a_windows_concept_the_ca"))
        srow(row++, locLabel("pc.ui.downloads_map_tiles_playlists_web_images_cache_t"))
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
