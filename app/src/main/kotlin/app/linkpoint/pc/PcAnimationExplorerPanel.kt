package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.table.AbstractTableModel

/**
 * Dockable Animation Explorer panel (`LpPanelCategory.AVATAR`, id `animation_explorer`).
 * Shows Active and Recent tabs, Hide Owned filter, animation name / priority /
 * source object / owner columns, and targeted Stop, Revoke, Local Preview,
 * Blacklist, and Stop All controls with keyboard navigation.
 */
class PcAnimationExplorerPanel(
    private val session: ViewerSession,
    private val gateway: PcAnimationExplorerGateway = SessionAnimationExplorerGateway(session),
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private val tracker = PcAnimationExplorerTracker()
    private val activeModel = AnimTableModel()
    private val recentModel = AnimTableModel()
    private val activeTable = buildTable(activeModel)
    private val recentTable = buildTable(recentModel)
    private val tabs = JTabbedPane()

    private val hideOwnedBox = JCheckBox(PcStrings.desktop("Hide owned"))
    private val searchField = JTextField(16)
    private val refreshButton = JButton(PcStrings.desktop("Refresh"))
    private val stopButton = JButton(PcStrings.desktop("Stop"))
    private val revokeButton = JButton(PcStrings.desktop("Revoke"))
    private val previewButton = JButton(PcStrings.desktop("Local preview"))
    private val blacklistButton = JButton(PcStrings.desktop("Blacklist"))
    private val stopAllButton = JButton(PcStrings.desktop("Stop All"))
    private val statusLabel = JLabel(PcStrings.desktop("Inspect active and recent animations on your avatar."))

    private var previewingId: Uuid? = null

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        topBar.add(hideOwnedBox)
        topBar.add(JLabel(PcStrings.desktop("Filter:")))
        topBar.add(searchField)
        topBar.add(refreshButton)
        add(topBar, BorderLayout.NORTH)

        tabs.addTab(PcStrings.desktop("Active"), JScrollPane(activeTable))
        tabs.addTab(PcStrings.desktop("Recent"), JScrollPane(recentTable))
        add(tabs, BorderLayout.CENTER)

        val bottomPanel = JPanel(BorderLayout(4, 4))
        val actionBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actionBar.add(stopButton)
        actionBar.add(revokeButton)
        actionBar.add(previewButton)
        actionBar.add(blacklistButton)
        actionBar.add(stopAllButton)
        bottomPanel.add(actionBar, BorderLayout.NORTH)
        bottomPanel.add(statusLabel, BorderLayout.SOUTH)
        add(bottomPanel, BorderLayout.SOUTH)

        wireEvents()
        refresh()
    }

    private fun buildTable(model: AnimTableModel): JTable = JTable(model).apply {
        selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        fillsViewportHeight = true
        autoCreateRowSorter = false
        getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(
            KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0),
            "anim.stop",
        )
        actionMap.put("anim.stop", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = stopSelected()
        })
    }

    private fun currentTab(): PcAnimationExplorerTab =
        if (tabs.selectedIndex == 1) PcAnimationExplorerTab.RECENT else PcAnimationExplorerTab.ACTIVE

    private fun selectedEntry(): PcAnimationEntry? {
        val table = if (currentTab() == PcAnimationExplorerTab.ACTIVE) activeTable else recentTable
        val model = if (currentTab() == PcAnimationExplorerTab.ACTIVE) activeModel else recentModel
        val row = table.selectedRow
        return if (row >= 0) model.entryAt(row) else null
    }

    private fun wireEvents() {
        hideOwnedBox.addActionListener { applyFilter() }
        searchField.onDocumentChange { applyFilter() }
        tabs.addChangeListener { syncButtons() }
        activeTable.selectionModel.addListSelectionListener { syncButtons() }
        recentTable.selectionModel.addListSelectionListener { syncButtons() }
        refreshButton.addActionListener { refresh() }
        stopButton.addActionListener { stopSelected() }
        revokeButton.addActionListener { revokeSelected() }
        previewButton.addActionListener { togglePreviewSelected() }
        blacklistButton.addActionListener { toggleBlacklistSelected() }
        stopAllButton.addActionListener {
            gateway.stopAllAnimations()
            previewingId = null
            setStatus(PcStrings.desktop("Stopped all self animations."))
            refresh()
        }
    }

    private fun stopSelected() {
        val entry = selectedEntry() ?: return
        gateway.stopAnimation(entry.animId)
        if (previewingId == entry.animId) previewingId = null
        setStatus("Stopped animation ${entry.name}.")
        refresh()
    }

    private fun revokeSelected() {
        val entry = selectedEntry() ?: return
        val msg = gateway.revokeAnimation(entry.animId, entry.sourceObjectId)
        setStatus(msg)
        refresh()
    }

    private fun togglePreviewSelected() {
        val entry = selectedEntry() ?: return
        if (previewingId == entry.animId) {
            gateway.stopPreview(entry.animId)
            previewingId = null
            setStatus("Stopped local preview of ${entry.name}.")
        } else {
            previewingId?.let { gateway.stopPreview(it) }
            gateway.startPreview(entry.animId)
            previewingId = entry.animId
            setStatus("Previewing ${entry.name} locally.")
        }
        syncButtons()
    }

    private fun toggleBlacklistSelected() {
        val entry = selectedEntry() ?: return
        val next = !entry.isBlacklisted
        gateway.setBlacklisted(entry.animId, next)
        tracker.setBlacklisted(entry.animId, next)
        setStatus(if (next) "Blacklisted ${entry.name}." else "Removed ${entry.name} from blacklist.")
        applyFilter()
    }

    private fun applyFilter() {
        activeModel.setEntries(tracker.filtered(PcAnimationExplorerTab.ACTIVE, hideOwnedBox.isSelected, searchField.text))
        recentModel.setEntries(tracker.filtered(PcAnimationExplorerTab.RECENT, hideOwnedBox.isSelected, searchField.text))
        tabs.setTitleAt(0, "${PcStrings.desktop("Active")} (${activeModel.rowCount})")
        tabs.setTitleAt(1, "${PcStrings.desktop("Recent")} (${recentModel.rowCount})")
        syncButtons()
    }

    private fun syncButtons() {
        val entry = selectedEntry()
        val hasSelection = entry != null
        stopButton.isEnabled = hasSelection
        revokeButton.isEnabled = hasSelection
        previewButton.isEnabled = hasSelection
        blacklistButton.isEnabled = hasSelection
        previewButton.text = if (entry != null && previewingId == entry.animId) {
            PcStrings.desktop("Stop preview")
        } else {
            PcStrings.desktop("Local preview")
        }
        blacklistButton.text = if (entry?.isBlacklisted == true) {
            PcStrings.desktop("Unblacklist")
        } else {
            PcStrings.desktop("Blacklist")
        }
    }

    private fun setStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    fun refresh() {
        val task = Runnable {
            val nowMs = System.currentTimeMillis()
            tracker.updateActive(gateway.snapshotActive(nowMs), nowMs)
            applyFilter()
        }
        if (SwingUtilities.isEventDispatchThread()) {
            task.run()
        } else {
            SwingUtilities.invokeLater(task)
        }
    }

    private class AnimTableModel : AbstractTableModel() {
        private val columns = arrayOf(
            PcStrings.desktop("Animation"),
            PcStrings.desktop("Priority"),
            PcStrings.desktop("Source Object"),
            PcStrings.desktop("Owner"),
            PcStrings.desktop("Status"),
        )
        private var rows: List<PcAnimationEntry> = emptyList()

        fun setEntries(entries: List<PcAnimationEntry>) {
            rows = entries
            fireTableDataChanged()
        }

        fun entryAt(row: Int): PcAnimationEntry? = rows.getOrNull(row)

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val e = rows[rowIndex]
            return when (columnIndex) {
                0 -> e.name
                1 -> e.priority?.toString() ?: "—"
                2 -> e.sourceObjectName
                3 -> e.ownerName
                else -> when {
                    e.isBlacklisted -> PcStrings.desktop("Blacklisted")
                    e.isActive -> PcStrings.desktop("Playing")
                    else -> PcStrings.desktop("Recent")
                }
            }
        }
    }
}
