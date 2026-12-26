package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.io.File
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Swing UI section for "Backup, Restore & Reset" mounted under
 * [PcPreferenceCategory.ADVANCED_CACHE] in [PcPreferencesPanel].
 *
 * Provides:
 * - Six canonical category checkboxes matching Android `SettingsCategory`
 * - Export mode toggle (Full Desktop Backup vs Android-Compatible Export)
 * - Native [JFileChooser] Export & Import flows
 * - Restore Preview Dialog with export metadata, per-category counts, and skipped Android-only keys
 * - Destructive Reset Confirmation Dialog
 * - Inline Undo banner for one-click rollback of the most recent import or reset
 */
class PcSettingsBackupPanel(
    private val service: PcSettingsBackupService,
    private val parentComponentProvider: () -> Component? = { null },
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(0, 8)) {

    private val categoryBoxes: Map<PcSettingsCategory, JCheckBox> =
        PcSettingsCategory.entries.associateWith { cat ->
            JCheckBox(PcStrings.desktop(cat.displayName), true).apply {
                toolTipText = PcStrings.desktop(cat.summary)
            }
        }

    private val fullDesktopModeRadio = JRadioButton(PcStrings.desktop(PcBackupExportMode.FULL_DESKTOP.displayName), true).apply {
        toolTipText = PcStrings.desktop("Includes shared Android keys, desktop-only preferences, and per-account feature stores.")
    }
    private val androidCompatibleModeRadio = JRadioButton(PcStrings.desktop(PcBackupExportMode.ANDROID_COMPATIBLE.displayName), false).apply {
        toolTipText = PcStrings.desktop("Emits only keys allowlisted by Linkpoint Android so mobile import succeeds without rejection.")
    }

    private val selectAllButton = JButton(PcStrings.desktop("Select All"))
    private val clearSelectionButton = JButton(PcStrings.desktop("Clear"))
    private val exportButton = JButton(PcStrings.desktop("Export Backup…"))
    private val importButton = JButton(PcStrings.desktop("Import / Restore…"))
    private val resetButton = JButton(PcStrings.desktop("Reset Selected Categories…"))

    private val undoBannerPanel = JPanel(BorderLayout(8, 0)).apply {
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createEtchedBorder(),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )
        isVisible = false
    }
    private val undoBannerLabel = JLabel(PcStrings.desktop("Settings updated."))
    private val undoButton = JButton(PcStrings.desktop("Undo"))
    private val dismissUndoButton = JButton(PcStrings.desktop("Dismiss"))

    private val statusLabel = JLabel(
        PcStrings.desktop("Backups exclude passwords, MFA tokens, device ID, ToS acceptance, and update state."),
    )

    init {
        val content = JPanel(GridBagLayout())
        var row = 0

        fun addFullRow(comp: Component, topInset: Int = 3) {
            val c = GridBagConstraints().apply {
                gridx = 0
                gridy = row++
                gridwidth = 2
                fill = GridBagConstraints.HORIZONTAL
                anchor = GridBagConstraints.WEST
                weightx = 1.0
                insets = Insets(topInset, 2, 3, 2)
            }
            content.add(comp, c)
        }

        // Inline Undo banner (shown after import or scoped reset)
        val undoButtons = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(undoButton)
            add(dismissUndoButton)
        }
        undoBannerPanel.add(undoBannerLabel, BorderLayout.CENTER)
        undoBannerPanel.add(undoButtons, BorderLayout.EAST)
        addFullRow(undoBannerPanel, topInset = 0)

        // Category selection grid
        val catPanel = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Preference categories"))
        }
        PcSettingsCategory.entries.forEachIndexed { idx, cat ->
            val cb = categoryBoxes.getValue(cat)
            val c = GridBagConstraints().apply {
                gridx = idx % 2
                gridy = idx / 2
                anchor = GridBagConstraints.WEST
                fill = GridBagConstraints.HORIZONTAL
                weightx = 0.5
                insets = Insets(2, 6, 2, 6)
            }
            catPanel.add(cb, c)
        }
        val catQuickRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(selectAllButton)
            add(clearSelectionButton)
        }
        val quickC = GridBagConstraints().apply {
            gridx = 0
            gridy = (PcSettingsCategory.entries.size + 1) / 2
            gridwidth = 2
            anchor = GridBagConstraints.WEST
            insets = Insets(4, 2, 2, 2)
        }
        catPanel.add(catQuickRow, quickC)
        addFullRow(catPanel)

        // Export mode selector
        val modeGroup = ButtonGroup()
        modeGroup.add(fullDesktopModeRadio)
        modeGroup.add(androidCompatibleModeRadio)
        val modePanel = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Export mode"))
            add(fullDesktopModeRadio)
            add(androidCompatibleModeRadio)
        }
        addFullRow(modePanel)

        // Primary action buttons
        val actionsRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(exportButton)
            add(importButton)
            add(resetButton)
        }
        addFullRow(actionsRow)

        addFullRow(statusLabel, topInset = 4)
        add(content, BorderLayout.NORTH)

        selectAllButton.addActionListener {
            categoryBoxes.values.forEach { it.isSelected = true }
        }
        clearSelectionButton.addActionListener {
            categoryBoxes.values.forEach { it.isSelected = false }
        }
        exportButton.addActionListener { handleExportAction() }
        importButton.addActionListener { handleImportAction() }
        resetButton.addActionListener { handleResetAction() }
        undoButton.addActionListener { performUndo() }
        dismissUndoButton.addActionListener { hideUndoBanner() }
    }

    /** Currently checked categories in the main panel. */
    fun selectedCategories(): Set<PcSettingsCategory> =
        categoryBoxes.filterValues { it.isSelected }.keys

    /** Currently selected export mode. */
    fun selectedExportMode(): PcBackupExportMode =
        if (androidCompatibleModeRadio.isSelected) PcBackupExportMode.ANDROID_COMPATIBLE else PcBackupExportMode.FULL_DESKTOP

    fun setSelectedExportMode(mode: PcBackupExportMode) {
        fullDesktopModeRadio.isSelected = mode == PcBackupExportMode.FULL_DESKTOP
        androidCompatibleModeRadio.isSelected = mode == PcBackupExportMode.ANDROID_COMPATIBLE
    }

    fun setCategorySelected(category: PcSettingsCategory, selected: Boolean) {
        categoryBoxes[category]?.isSelected = selected
    }

    val isUndoBannerVisible: Boolean
        get() = undoBannerPanel.isVisible

    val statusText: String
        get() = statusLabel.text

    private fun dialogParent(): Component =
        parentComponentProvider() ?: SwingUtilities.getWindowAncestor(this) ?: this

    private fun handleExportAction() {
        val selected = selectedCategories()
        if (selected.isEmpty()) {
            reportStatus(PcStrings.desktop("Select at least one category to export."))
            return
        }
        val mode = selectedExportMode()
        val chooser = JFileChooser()
        chooser.selectedFile = File(PcSettingsBackupCodec.defaultBackupFileName())
        chooser.fileFilter = FileNameExtensionFilter(PcStrings.desktop("Linkpoint Settings Backup (*.json)"), "json")
        if (chooser.showSaveDialog(dialogParent()) == JFileChooser.APPROVE_OPTION) {
            val target = ensureJsonExtension(chooser.selectedFile)
            val ok = service.exportBackupToFile(target, selected, mode)
            if (ok) {
                reportStatus(PcStrings.desktop("Exported ${mode.displayName} (${selected.size} categories) to ${target.name}"))
            } else {
                reportStatus(PcStrings.desktop("Could not write backup file ${target.name}."))
            }
        }
    }

    private fun handleImportAction() {
        val chooser = JFileChooser()
        chooser.fileFilter = FileNameExtensionFilter(PcStrings.desktop("Linkpoint Settings Backup (*.json)"), "json")
        if (chooser.showOpenDialog(dialogParent()) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        val previewResult = service.previewBackupFile(file)
        previewResult.onFailure { err ->
            val msg = err.message ?: "Invalid settings backup file."
            reportStatus(PcStrings.desktop("Backup rejected: $msg"))
            JOptionPane.showMessageDialog(
                dialogParent(),
                msg,
                PcStrings.desktop("Invalid Backup File"),
                JOptionPane.ERROR_MESSAGE,
            )
        }.onSuccess { preview ->
            val chosen = promptRestorePreviewDialog(preview)
            if (chosen != null && chosen.isNotEmpty()) {
                applyImportFromPreview(preview, chosen)
            }
        }
    }

    /**
     * Builds the restore preview dialog content panel (also reusable in headless tests).
     */
    fun buildRestorePreviewContent(preview: PcSettingsBackupPreview): Pair<JPanel, Map<PcSettingsCategory, JCheckBox>> {
        val root = JPanel(BorderLayout(0, 8))
        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(
                JLabel(PcStrings.desktop("Exported (UTC): ${preview.exportedAtUtc}")).apply {
                    font = font.deriveFont(Font.BOLD)
                },
            )
            add(JLabel(PcStrings.desktop("Source app version: ${preview.appVersion}")))
            add(
                JLabel(
                    PcStrings.desktop(
                        "Applicable entries: ${preview.totalApplicableEntries} · Skipped Android-only keys: ${preview.totalSkippedAndroidOnlyKeys}",
                    ),
                ),
            )
        }
        root.add(header, BorderLayout.NORTH)

        val checksPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Select categories to restore"))
        }
        val boxes = LinkedHashMap<PcSettingsCategory, JCheckBox>()
        for (cat in PcSettingsCategory.entries) {
            val count = preview.categoryEntryCounts[cat] ?: 0
            val skipped = preview.skippedAndroidOnlyKeys[cat]?.size ?: 0
            val suffix = if (skipped > 0) " ($count applicable, $skipped Android-only skipped)" else " ($count entries)"
            val box = JCheckBox(PcStrings.desktop("${cat.displayName}$suffix"), count > 0).apply {
                isEnabled = count > 0
            }
            boxes[cat] = box
            checksPanel.add(box)
        }
        root.add(checksPanel, BorderLayout.CENTER)

        if (preview.totalSkippedAndroidOnlyKeys > 0) {
            val skippedText = buildString {
                for ((cat, keys) in preview.skippedAndroidOnlyKeys) {
                    if (keys.isEmpty()) continue
                    appendLine("${cat.displayName}: ${keys.joinToString(", ")}")
                }
            }.trim()
            val area = JTextArea(skippedText, 4, 42).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
            }
            val skippedPanel = JPanel(BorderLayout()).apply {
                border = BorderFactory.createTitledBorder(PcStrings.desktop("Skipped Android-only keys (not applied on PC)"))
                add(JScrollPane(area).apply { preferredSize = Dimension(420, 88) }, BorderLayout.CENTER)
            }
            root.add(skippedPanel, BorderLayout.SOUTH)
        }

        return root to boxes
    }

    private fun promptRestorePreviewDialog(preview: PcSettingsBackupPreview): Set<PcSettingsCategory>? {
        val (panel, boxes) = buildRestorePreviewContent(preview)
        val choice = JOptionPane.showConfirmDialog(
            dialogParent(),
            panel,
            PcStrings.desktop("Restore Settings Preview"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (choice != JOptionPane.OK_OPTION) return null
        return boxes.filterValues { it.isEnabled && it.isSelected }.keys
    }

    /** Applies a previewed restore directly and shows the inline Undo banner. */
    fun applyImportFromPreview(
        preview: PcSettingsBackupPreview,
        chosenCategories: Set<PcSettingsCategory>,
    ): PcSettingsOperationResult {
        val result = service.importBackup(preview.document, chosenCategories)
        val summary = PcStrings.desktop(
            "Restored ${result.appliedPreferenceCount} preference(s) and ${result.appliedStoreFileCount} store file(s) across ${result.appliedCategories.size} category(ies).",
        )
        showUndoBanner(summary)
        reportStatus(summary)
        return result
    }

    private fun handleResetAction() {
        val selected = selectedCategories()
        if (selected.isEmpty()) {
            reportStatus(PcStrings.desktop("Select at least one category to reset."))
            return
        }
        val confirmMessage = buildResetConfirmationMessage(selected)
        val choice = JOptionPane.showConfirmDialog(
            dialogParent(),
            confirmMessage,
            PcStrings.desktop("Confirm Settings Reset"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (choice == JOptionPane.OK_OPTION) {
            applyConfirmedReset(selected)
        }
    }

    fun buildResetConfirmationMessage(selected: Set<PcSettingsCategory>): String {
        val names = selected.joinToString("\n") { "  • ${it.displayName}" }
        return PcStrings.desktop(
            "Reset the following categories to defaults?\n\n$names\n\n" +
                "Both AppConfig settings and matching per-account store files will be reset. " +
                "Passwords, MFA tokens, device ID, and ToS acceptance are never touched. " +
                "You can undo this reset immediately using the Undo banner.",
        )
    }

    /** Executes a confirmed reset and reveals the inline Undo banner. */
    fun applyConfirmedReset(selected: Set<PcSettingsCategory>): PcSettingsOperationResult {
        val result = service.resetCategories(selected)
        val summary = PcStrings.desktop(
            "Reset ${result.appliedCategories.size} category(ies) (${result.appliedPreferenceCount} preferences, ${result.appliedStoreFileCount} store file(s)).",
        )
        showUndoBanner(summary)
        reportStatus(summary)
        return result
    }

    /** Restores the active rollback snapshot and hides the inline Undo banner. */
    fun performUndo(): Boolean {
        val snapshot = service.lastRollbackSnapshot ?: return false
        val ok = service.restoreRollback(snapshot)
        hideUndoBanner()
        val msg = if (ok) {
            PcStrings.desktop("Undid previous change and restored prior settings.")
        } else {
            PcStrings.desktop("Undo completed with partial file warnings.")
        }
        reportStatus(msg)
        return ok
    }

    private fun showUndoBanner(message: String) {
        undoBannerLabel.text = message
        undoBannerPanel.isVisible = true
        revalidate()
        repaint()
    }

    private fun hideUndoBanner() {
        undoBannerPanel.isVisible = false
        revalidate()
        repaint()
    }

    private fun reportStatus(message: String) {
        statusLabel.text = message
        onStatus(message)
    }

    private fun ensureJsonExtension(file: File): File =
        if (file.name.lowercase().endsWith(".json")) file else File(file.parentFile, "${file.name}.json")

    companion object {
        val SECTION_KEYWORDS: List<String> = listOf(
            "backup",
            "restore",
            "export",
            "import",
            "reset",
            "undo",
            "android",
            "json",
            "settings",
        )
    }
}
