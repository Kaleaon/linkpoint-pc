package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.table.AbstractTableModel

/**
 * Desktop Swing Link Manager dialog mirroring Android's `InventoryLinkManagerSheet`
 * with three tabs:
 * 1. `Find Links`: reverse-link scan for a selected inventory item.
 * 2. `Replace`: bulk replacement of selected links across outfit/inventory folders
 *    using create-before-delete while preserving `@<type><layer>` wearable tokens.
 * 3. `Broken Links`: scan My Outfits or All Inventory for broken links and delete
 *    confirmed broken links with cancellation and progress reporting.
 */
class PcLinkManagerDialog(
    owner: Window?,
    private val aisSession: PcInventoryAisSession,
    initialTargetItem: InventoryItem? = null,
    initialTabIndex: Int = 0,
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, PcStrings.desktop("Link Manager"), ModalityType.APPLICATION_MODAL) {

    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val coordinator = PcInventoryLinkManagerCoordinator(aisSession)
    private val cancelFlag = AtomicBoolean(false)
    private var activeJob: Job? = null

    private val tabs = JTabbedPane()
    private val progressBar = JProgressBar(0, 100).apply {
        isStringPainted = true
        isVisible = false
    }
    private val cancelOpButton = JButton(PcStrings.base("common.cancel")).apply { isVisible = false }
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel(PcStrings.desktop("Link Manager ready."))

    // ---- Tab 1: Find Links ----
    private val findSourceFilterField = JTextField(18)
    private val findSourceModel = DefaultListModel<InventoryItem>()
    private val findSourceList = JList(findSourceModel)
    private val findLinksTableModel = LinkEntryTableModel(showReason = false)
    private val findLinksTable = JTable(findLinksTableModel)
    private val scanFindButton = JButton(PcStrings.desktop("Find Links"))
    private val sendToReplaceButton = JButton(PcStrings.desktop("Replace Selected…"))

    // ---- Tab 2: Replace ----
    private val replaceEntriesTableModel = LinkEntryTableModel(showReason = false)
    private val replaceEntriesTable = JTable(replaceEntriesTableModel)
    private val replacementFilterField = JTextField(18)
    private val replacementModel = DefaultListModel<InventoryItem>()
    private val replacementList = JList(replacementModel)
    private val runReplaceButton = JButton(PcStrings.desktop("Replace Links"))

    // ---- Tab 3: Broken Links ----
    private val brokenScopeCombo = JComboBox(PcBrokenLinkScope.entries.map { it.label }.toTypedArray())
    private val crawlCompleteCheck = JCheckBox(PcStrings.desktop("Crawl complete (include missing targets)"), false)
    private val scanBrokenButton = JButton(PcStrings.desktop("Scan Broken Links"))
    private val deleteBrokenButton = JButton(PcStrings.desktop("Delete Selected Broken Links"))
    private val brokenTableModel = LinkEntryTableModel(showReason = true)
    private val brokenTable = JTable(brokenTableModel)

    private val closeButton = JButton(PcStrings.base("common.close"))

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(820, 560)

        tabs.addTab(PcStrings.desktop("Find Links"), buildFindTab())
        tabs.addTab(PcStrings.desktop("Replace"), buildReplaceTab())
        tabs.addTab(PcStrings.desktop("Broken Links"), buildBrokenTab())

        val south = JPanel(BorderLayout(6, 4))
        south.border = BorderFactory.createEmptyBorder(0, 8, 8, 8)
        val progressRow = JPanel(BorderLayout(6, 0))
        progressRow.add(progressBar, BorderLayout.CENTER)
        progressRow.add(cancelOpButton, BorderLayout.EAST)
        south.add(progressRow, BorderLayout.NORTH)
        val footerRow = JPanel(BorderLayout(6, 0))
        footerRow.add(statusLabel, BorderLayout.CENTER)
        footerRow.add(closeButton, BorderLayout.EAST)
        south.add(footerRow, BorderLayout.SOUTH)

        add(tabs, BorderLayout.CENTER)
        add(south, BorderLayout.SOUTH)

        cancelOpButton.addActionListener {
            cancelFlag.set(true)
            reportStatus("Cancelling link operation…")
        }
        closeButton.addActionListener { dispose() }
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                cancelFlag.set(true)
                activeJob?.cancel()
                dialogScope.cancel()
            }
        })

        populateSourceItems(initialTargetItem)
        populateReplacementItems()
        if (initialTargetItem != null) {
            runFindLinks(initialTargetItem)
        }
        if (initialTabIndex in 0 until tabs.tabCount) {
            tabs.selectedIndex = initialTabIndex
        }

        pack()
        setLocationRelativeTo(owner)
    }

    /** Expose selected tab for selftest and visual verification. */
    fun selectTab(index: Int) {
        if (index in 0 until tabs.tabCount) tabs.selectedIndex = index
    }

    fun findLinksRowCountForTest(): Int = findLinksTableModel.rowCount
    fun brokenLinksRowCountForTest(): Int = brokenTableModel.rowCount
    fun triggerBrokenScanForTest(scope: PcBrokenLinkScope, crawlComplete: Boolean) {
        brokenScopeCombo.selectedIndex = scope.ordinal
        crawlCompleteCheck.isSelected = crawlComplete
        runBrokenScan()
    }

    private fun buildFindTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        findSourceList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        findSourceList.cellRenderer = itemCellRenderer()
        val leftTop = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        leftTop.add(JLabel(PcStrings.desktop("Item:")))
        leftTop.add(findSourceFilterField)
        val leftPane = JPanel(BorderLayout(4, 4))
        leftPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Source Item"))
        leftPane.add(leftTop, BorderLayout.NORTH)
        leftPane.add(JScrollPane(findSourceList), BorderLayout.CENTER)

        findLinksTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        val rightActions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightActions.add(scanFindButton)
        rightActions.add(sendToReplaceButton)
        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Reverse Links"))
        rightPane.add(JScrollPane(findLinksTable), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 290
        root.add(split, BorderLayout.CENTER)

        findSourceFilterField.onDocumentChange { populateSourceItems(findSourceList.selectedValue) }
        findSourceList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                findSourceList.selectedValue?.let { runFindLinks(it) }
            }
        }
        scanFindButton.addActionListener {
            val selected = findSourceList.selectedValue
            if (selected == null) {
                reportStatus("Select a source item to find links.")
            } else {
                runFindLinks(selected)
            }
        }
        sendToReplaceButton.addActionListener {
            val entries = selectedRowsFrom(findLinksTable, findLinksTableModel)
                .ifEmpty { findLinksTableModel.allRows() }
            if (entries.isEmpty()) {
                reportStatus("No reverse links available to replace.")
                return@addActionListener
            }
            replaceEntriesTableModel.setRows(entries)
            if (entries.isNotEmpty()) {
                replaceEntriesTable.setRowSelectionInterval(0, entries.lastIndex)
            }
            tabs.selectedIndex = 1
        }
        return root
    }

    private fun buildReplaceTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        replaceEntriesTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        val leftPane = JPanel(BorderLayout(4, 4))
        leftPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Links to Replace"))
        leftPane.add(JScrollPane(replaceEntriesTable), BorderLayout.CENTER)

        replacementList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        replacementList.cellRenderer = itemCellRenderer()
        val rightTop = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        rightTop.add(JLabel(PcStrings.desktop("Filter:")))
        rightTop.add(replacementFilterField)
        val rightActions = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 2))
        rightActions.add(runReplaceButton)
        val rightPane = JPanel(BorderLayout(4, 4))
        rightPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Replacement Item"))
        rightPane.add(rightTop, BorderLayout.NORTH)
        rightPane.add(JScrollPane(replacementList), BorderLayout.CENTER)
        rightPane.add(rightActions, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 430
        root.add(split, BorderLayout.CENTER)

        replacementFilterField.onDocumentChange { populateReplacementItems() }
        runReplaceButton.addActionListener { startBulkReplace() }
        return root
    }

    private fun buildBrokenTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        topBar.add(JLabel(PcStrings.desktop("Scope:")))
        topBar.add(brokenScopeCombo)
        topBar.add(crawlCompleteCheck)
        topBar.add(scanBrokenButton)
        root.add(topBar, BorderLayout.NORTH)

        brokenTable.selectionModel.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        root.add(JScrollPane(brokenTable), BorderLayout.CENTER)

        val bottomBar = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 2))
        bottomBar.add(deleteBrokenButton)
        root.add(bottomBar, BorderLayout.SOUTH)

        scanBrokenButton.addActionListener { runBrokenScan() }
        deleteBrokenButton.addActionListener { startDeleteBroken() }
        return root
    }

    private fun itemCellRenderer(): DefaultListCellRenderer = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
            (value as? InventoryItem)?.let { text = inventoryItemLine(it) }
            return c
        }
    }

    private fun linkablePersonalItems(query: String): List<InventoryItem> {
        val state = aisSession.inventory
        val needle = query.trim()
        return state.items.values.asSequence()
            .flatten()
            .filter { !PcFindOriginalLogic.isLink(it) && PcInventoryClipboardPolicy.canCreateLinkTo(state, it) }
            .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) || it.id.toString().contains(needle, ignoreCase = true) }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
            .toList()
    }

    private fun populateSourceItems(preferred: InventoryItem?) {
        val items = linkablePersonalItems(findSourceFilterField.text)
        findSourceModel.clear()
        items.forEach { findSourceModel.addElement(it) }
        val idx = if (preferred != null) items.indexOfFirst { it.id == preferred.id } else -1
        if (idx >= 0) {
            findSourceList.selectedIndex = idx
        } else if (items.isNotEmpty()) {
            findSourceList.selectedIndex = 0
        }
    }

    private fun populateReplacementItems() {
        val prev = replacementList.selectedValue?.id
        val items = linkablePersonalItems(replacementFilterField.text)
        replacementModel.clear()
        items.forEach { replacementModel.addElement(it) }
        val idx = if (prev != null) items.indexOfFirst { it.id == prev } else -1
        if (idx >= 0) replacementList.selectedIndex = idx
    }

    private fun runFindLinks(targetItem: InventoryItem) {
        val links = PcInventoryLinkScanner.findAllLinks(aisSession.inventory, targetItem.id)
        findLinksTableModel.setRows(links)
        replaceEntriesTableModel.setRows(links)
        reportStatus("Found ${links.size} link(s) referencing \"${targetItem.name}\".")
    }

    private fun runBrokenScan() {
        val scope = PcBrokenLinkScope.entries.getOrElse(brokenScopeCombo.selectedIndex) { PcBrokenLinkScope.MY_OUTFITS }
        val crawlComplete = crawlCompleteCheck.isSelected
        val broken = PcInventoryLinkScanner.findBrokenLinks(aisSession.inventory, scope, crawlComplete)
        brokenTableModel.setRows(broken)
        reportStatus("Found ${broken.size} broken link(s) in ${scope.label}.")
    }

    private fun startBulkReplace() {
        val entries = selectedRowsFrom(replaceEntriesTable, replaceEntriesTableModel)
            .ifEmpty { replaceEntriesTableModel.allRows() }
        val replacement = replacementList.selectedValue
        if (entries.isEmpty()) {
            reportStatus("Select links to replace first.")
            return
        }
        if (replacement == null) {
            reportStatus("Select a replacement item first.")
            return
        }
        val confirm = JOptionPane.showConfirmDialog(
            this,
            "Replace ${entries.size} link(s) with \"${replacement.name}\"? New links are created in each folder before old links are removed.",
            PcStrings.desktop("Replace Links"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (confirm != JOptionPane.OK_OPTION) return

        setBusy(true, entries.size)
        activeJob = dialogScope.launch {
            val result = coordinator.replaceLinks(
                entries = entries,
                replacementItem = replacement,
                onProgress = { p -> updateProgress(p) },
                isCancelled = { cancelFlag.get() },
            )
            SwingUtilities.invokeLater {
                setBusy(false, 0)
                val summary = buildString {
                    append("Replaced ${result.succeeded} link(s)")
                    if (result.failed > 0) append(", ${result.failed} failed")
                    if (result.skipped > 0) append(", ${result.skipped} skipped")
                    if (result.cancelled) append(" (cancelled)")
                    if (result.errors.isNotEmpty()) append(" — ${result.errors.first()}")
                }
                reportStatus(summary)
                findSourceList.selectedValue?.let { runFindLinks(it) }
            }
        }
    }

    private fun startDeleteBroken() {
        val entries = selectedRowsFrom(brokenTable, brokenTableModel)
            .ifEmpty { brokenTableModel.allRows() }
        if (entries.isEmpty()) {
            reportStatus("No broken links selected to delete.")
            return
        }
        val confirm = JOptionPane.showConfirmDialog(
            this,
            "Delete ${entries.size} confirmed broken link(s)? Current Outfit, Library, and Trash entries are skipped.",
            PcStrings.desktop("Delete Selected Broken Links"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (confirm != JOptionPane.OK_OPTION) return

        setBusy(true, entries.size)
        activeJob = dialogScope.launch {
            val result = coordinator.deleteBrokenLinks(
                entries = entries,
                onProgress = { p -> updateProgress(p) },
                isCancelled = { cancelFlag.get() },
            )
            SwingUtilities.invokeLater {
                setBusy(false, 0)
                val summary = buildString {
                    append("Deleted ${result.succeeded} broken link(s)")
                    if (result.failed > 0) append(", ${result.failed} failed")
                    if (result.skipped > 0) append(", ${result.skipped} skipped")
                    if (result.cancelled) append(" (cancelled)")
                    if (result.errors.isNotEmpty()) append(" — ${result.errors.first()}")
                }
                reportStatus(summary)
                runBrokenScan()
            }
        }
    }

    private fun setBusy(busy: Boolean, total: Int) {
        cancelFlag.set(false)
        progressBar.isVisible = busy
        cancelOpButton.isVisible = busy
        if (busy) {
            progressBar.maximum = total.coerceAtLeast(1)
            progressBar.value = 0
            progressBar.string = "0 / $total"
        }
        runReplaceButton.isEnabled = !busy
        deleteBrokenButton.isEnabled = !busy
        scanBrokenButton.isEnabled = !busy
        scanFindButton.isEnabled = !busy
    }

    private fun updateProgress(p: PcLinkBulkProgress) {
        SwingUtilities.invokeLater {
            progressBar.maximum = p.total.coerceAtLeast(1)
            progressBar.value = p.completed.coerceIn(0, progressBar.maximum)
            progressBar.string = "${p.completed} / ${p.total} — ${p.currentFolderName}"
        }
    }

    private fun selectedRowsFrom(table: JTable, model: LinkEntryTableModel): List<PcLinkEntry> =
        table.selectedRows.asList().mapNotNull { model.rowAt(it) }

    private fun reportStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    private class LinkEntryTableModel(private val showReason: Boolean) : AbstractTableModel() {
        private var rows: List<PcLinkEntry> = emptyList()
        private val columns = if (showReason) {
            arrayOf("Link Name", "Folder", "Reason")
        } else {
            arrayOf("Link Name", "Folder", "Description")
        }

        fun setRows(next: List<PcLinkEntry>) {
            rows = next
            fireTableDataChanged()
        }

        fun allRows(): List<PcLinkEntry> = rows
        fun rowAt(index: Int): PcLinkEntry? = rows.getOrNull(index)

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val row = rows[rowIndex]
            return when (columnIndex) {
                0 -> row.linkItem.name.ifBlank { row.linkItem.id.toString() }
                1 -> row.folderPath
                2 -> if (showReason) (row.reason?.label ?: "") else row.linkItem.description
                else -> ""
            }
        }
    }
}
