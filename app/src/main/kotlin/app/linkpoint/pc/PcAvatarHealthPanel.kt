package app.linkpoint.pc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.Insets
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.AbstractCellEditor
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableCellEditor
import javax.swing.table.TableCellRenderer

/**
 * Dockable / floating Avatar Health panel (`LpPanelCategory.AVATAR`, id `avatar_health`).
 *
 * Layout:
 * - Top diagnostic strip: Active Animations, Animating Objects, Captured Controls,
 *   and Self-Avatar Complexity vs. configured ceiling (with overrun progress bar).
 * - Left recovery column: one-click recovery buttons (Stop Animations, Stop & Revoke
 *   Permissions, Release Controls, Reset Skeleton & Undeform, Refresh Attachments,
 *   Force Appearance Rebake, Full Avatar Reset) plus direct navigation to Animation
 *   Explorer and Experiences.
 * - Right diagnostics pane: sortable desktop tables for Self-Avatar Attachment
 *   Complexity (with inline Detach button column + keyboard Detach) and Attachment
 *   Script Resources (with manual Refresh button via `AttachmentResources`).
 * - Bottom accessible inline status banner (`PcLiveRegion`).
 */
class PcAvatarHealthPanel(
    private val coordinator: PcAvatarHealthCoordinator,
    private val onOpenAnimationExplorer: () -> Unit = {},
    private val onOpenExperiences: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(8, 8)) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Top diagnostic strip values
    private val activeAnimsValue = JLabel("0")
    private val animatingObjectsValue = JLabel("0")
    private val capturedControlsValue = JLabel("0")
    private val selfComplexityValue = JLabel("ARC 0")
    private val complexityBar = JProgressBar(0, 100).apply {
        isStringPainted = true
        string = PcStrings.desktop("Unlimited")
        getAccessibleContext().accessibleName = PcStrings.desktop("Self-avatar complexity against ceiling")
    }

    // Recovery buttons (left column)
    val stopAnimationsButton: JButton
    val stopAndRevokeButton: JButton
    val releaseControlsButton: JButton
    val resetSkeletonButton: JButton
    val refreshAttachmentsButton: JButton
    val forceRebakeButton: JButton
    val fullResetButton: JButton
    val openAnimationExplorerButton: JButton
    val openExperiencesButton: JButton

    // Right diagnostics tables
    private val complexityTableModel = SelfComplexityTableModel()
    val complexityTable: JTable
    private val detachSelectedButton: JButton

    private val scriptResourcesTableModel = ScriptResourcesTableModel()
    val scriptResourcesTable: JTable
    val refreshScriptResourcesButton: JButton
    private val scriptResourcesHintLabel = JLabel(PcStrings.desktop("Click Refresh to query AttachmentResources from the current region."))

    // Bottom accessible status banner
    val statusBanner = PcAccessibleControls.accessibleStatusLabel(
        PcStrings.desktop("Avatar Health ready."),
    )
    private val statusLiveRegion = PcLiveRegion(statusBanner)

    // Periodic refresh timer — runs only while the panel is showing to avoid hanging headless tests
    private val liveRefreshTimer = Timer(2_000) { refresh() }.apply {
        isRepeats = true
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        getAccessibleContext().accessibleName = PcStrings.desktop("Avatar Health")
        getAccessibleContext().accessibleDescription = PcStrings.desktop(
            "Self-recovery actions, live animation and control diagnostics, attachment complexity, and script memory inspector.",
        )

        stopAnimationsButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Stop Animations"),
            accessibleDescription = PcStrings.desktop("Stop all active animations on your avatar"),
        ) {
            announceResult(coordinator.stopAnimations())
            refresh()
        }
        stopAndRevokeButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Stop & Revoke Permissions"),
            accessibleDescription = PcStrings.desktop("Stop active animations, revoke script permissions, and release captured controls"),
        ) {
            announceResult(coordinator.stopAndRevokePermissions())
            refresh()
        }
        releaseControlsButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Release Controls"),
            accessibleDescription = PcStrings.desktop("Release movement and script controls captured by objects"),
        ) {
            announceResult(coordinator.releaseControls())
            refresh()
        }
        resetSkeletonButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Reset Skeleton & Undeform"),
            accessibleDescription = PcStrings.desktop("Reset local avatar pose and skeleton transforms (works offline)"),
        ) {
            announceResult(coordinator.resetSkeletonAndUndeform())
            refresh()
        }
        refreshAttachmentsButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Refresh Attachments"),
            accessibleDescription = PcStrings.desktop("Request fresh object updates for worn attachments and recompute complexity"),
        ) {
            runAsyncAction { coordinator.refreshAttachments() }
        }
        forceRebakeButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Force Appearance Rebake"),
            accessibleDescription = PcStrings.desktop("Trigger Bakes on Mesh and wearable appearance rebake"),
        ) {
            announceResult(coordinator.forceAppearanceRebake())
            refresh()
        }
        fullResetButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Full Avatar Reset"),
            accessibleDescription = PcStrings.desktop("Run stop and revoke, skeleton reset, attachment refresh, and appearance rebake in sequence"),
        ) {
            runAsyncAction { coordinator.fullAvatarReset() }
        }.apply {
            font = font.deriveFont(Font.BOLD)
        }
        openAnimationExplorerButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Animation Explorer…"),
            accessibleDescription = PcStrings.desktop("Open Animation Explorer to inspect and stop individual animations"),
        ) {
            onOpenAnimationExplorer()
        }
        openExperiencesButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Experiences…"),
            accessibleDescription = PcStrings.desktop("Open Experiences manager to review allowed or blocked experiences"),
        ) {
            onOpenExperiences()
        }

        detachSelectedButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Detach Selected"),
            accessibleDescription = PcStrings.desktop("Detach the selected worn attachment from your avatar"),
        ) {
            detachSelectedAttachment()
        }.apply { isEnabled = false }

        refreshScriptResourcesButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Refresh Script Resources"),
            accessibleDescription = PcStrings.desktop("Query AttachmentResources capability for worn attachment script counts and memory"),
        ) {
            refreshScriptResources()
        }

        complexityTable = buildComplexityTable()
        scriptResourcesTable = buildScriptResourcesTable()

        add(buildTopDiagnosticStrip(), BorderLayout.NORTH)
        add(buildMainSplit(), BorderLayout.CENTER)
        add(buildStatusBanner(), BorderLayout.SOUTH)

        addHierarchyListener { event ->
            if ((event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L) {
                if (isShowing) {
                    refresh()
                    if (!liveRefreshTimer.isRunning) liveRefreshTimer.start()
                } else if (liveRefreshTimer.isRunning) {
                    liveRefreshTimer.stop()
                }
            }
        }

        refresh()
    }

    private fun buildTopDiagnosticStrip(): JPanel {
        val strip = JPanel(GridLayout(1, 4, 8, 4))
        strip.border = BorderFactory.createTitledBorder(PcStrings.desktop("Live Avatar Diagnostics"))
        strip.add(metricCard(PcStrings.desktop("Active Animations"), activeAnimsValue))
        strip.add(metricCard(PcStrings.desktop("Animating Objects"), animatingObjectsValue))
        strip.add(metricCard(PcStrings.desktop("Captured Controls"), capturedControlsValue))

        val complexityCard = JPanel(BorderLayout(4, 4))
        complexityCard.border = BorderFactory.createCompoundBorder(
            BorderFactory.createEtchedBorder(),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )
        val title = JLabel(PcStrings.desktop("Self Complexity"))
        title.font = title.font.deriveFont(Font.PLAIN, 11f)
        selfComplexityValue.font = selfComplexityValue.font.deriveFont(Font.BOLD, 13f)
        complexityCard.add(title, BorderLayout.NORTH)
        complexityCard.add(selfComplexityValue, BorderLayout.CENTER)
        complexityCard.add(complexityBar, BorderLayout.SOUTH)
        strip.add(complexityCard)
        return strip
    }

    private fun metricCard(titleText: String, valueLabel: JLabel): JPanel {
        val card = JPanel(BorderLayout(2, 4))
        card.border = BorderFactory.createCompoundBorder(
            BorderFactory.createEtchedBorder(),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )
        val title = JLabel(titleText)
        title.font = title.font.deriveFont(Font.PLAIN, 11f)
        valueLabel.font = valueLabel.font.deriveFont(Font.BOLD, 16f)
        valueLabel.getAccessibleContext().accessibleName = titleText
        card.add(title, BorderLayout.NORTH)
        card.add(valueLabel, BorderLayout.CENTER)
        return card
    }

    private fun buildMainSplit(): JSplitPane {
        val leftColumn = buildRecoveryColumn()
        val rightDiagnostics = buildDiagnosticsPane()
        return JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftColumn, rightDiagnostics).apply {
            dividerLocation = 268
            resizeWeight = 0.28
        }
    }

    private fun buildRecoveryColumn(): JPanel {
        val col = JPanel()
        col.layout = BoxLayout(col, BoxLayout.Y_AXIS)
        col.border = BorderFactory.createTitledBorder(PcStrings.desktop("Recovery Actions"))

        fun addFullWidth(btn: JButton) {
            btn.alignmentX = Component.LEFT_ALIGNMENT
            btn.margin = Insets(3, 8, 3, 8)
            btn.maximumSize = Dimension(Int.MAX_VALUE, 32)
            btn.preferredSize = Dimension(228, 32)
            col.add(btn)
            col.add(Box.createVerticalStrut(4))
        }

        addFullWidth(fullResetButton)
        addFullWidth(stopAndRevokeButton)
        addFullWidth(stopAnimationsButton)
        addFullWidth(releaseControlsButton)
        addFullWidth(resetSkeletonButton)
        addFullWidth(refreshAttachmentsButton)
        addFullWidth(forceRebakeButton)

        col.add(Box.createVerticalStrut(6))
        val navHeader = JLabel(PcStrings.desktop("Related Tools"))
        navHeader.alignmentX = Component.LEFT_ALIGNMENT
        navHeader.font = navHeader.font.deriveFont(Font.BOLD)
        col.add(navHeader)
        col.add(Box.createVerticalStrut(4))
        addFullWidth(openAnimationExplorerButton)
        addFullWidth(openExperiencesButton)
        col.add(Box.createVerticalGlue())

        val wrapper = JPanel(BorderLayout())
        wrapper.preferredSize = Dimension(264, 380)
        wrapper.add(
            JScrollPane(
                col,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
            ).apply { border = null },
            BorderLayout.CENTER,
        )
        return wrapper
    }

    private fun buildDiagnosticsPane(): JSplitPane {
        // Top table: Self-Avatar Attachment Complexity
        val complexityPane = JPanel(BorderLayout(4, 4))
        complexityPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Self-Avatar Attachment Complexity"))
        val complexityToolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        val refreshComplexityBtn = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Refresh"),
            accessibleDescription = PcStrings.desktop("Refresh self-avatar attachment complexity breakdown"),
        ) { refresh() }
        complexityToolbar.add(refreshComplexityBtn)
        complexityToolbar.add(detachSelectedButton)
        complexityPane.add(complexityToolbar, BorderLayout.NORTH)
        complexityPane.add(JScrollPane(complexityTable), BorderLayout.CENTER)

        // Bottom table: Attachment Script Resources
        val scriptsPane = JPanel(BorderLayout(4, 4))
        scriptsPane.border = BorderFactory.createTitledBorder(PcStrings.desktop("Attachment Script Resources"))
        val scriptsToolbar = JPanel(BorderLayout(6, 2))
        val leftBtns = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        leftBtns.add(refreshScriptResourcesButton)
        scriptsToolbar.add(leftBtns, BorderLayout.WEST)
        scriptsToolbar.add(scriptResourcesHintLabel, BorderLayout.CENTER)
        scriptsPane.add(scriptsToolbar, BorderLayout.NORTH)
        scriptsPane.add(JScrollPane(scriptResourcesTable), BorderLayout.CENTER)

        return JSplitPane(JSplitPane.VERTICAL_SPLIT, complexityPane, scriptsPane).apply {
            dividerLocation = 210
            resizeWeight = 0.55
        }
    }

    private fun buildStatusBanner(): JPanel {
        val bar = JPanel(BorderLayout(6, 2))
        bar.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, java.awt.Color.GRAY),
            BorderFactory.createEmptyBorder(4, 6, 2, 6),
        )
        bar.add(statusBanner, BorderLayout.CENTER)
        return bar
    }

    private fun buildComplexityTable(): JTable {
        val table = JTable(complexityTableModel).apply {
            selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
            fillsViewportHeight = true
            autoCreateRowSorter = true
            rowHeight = 26
            getAccessibleContext().accessibleName = PcStrings.desktop("Self-Avatar Attachment Complexity table")
            getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(
                KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0),
                "avatar_health.detach",
            )
            actionMap.put("avatar_health.detach", object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) = detachSelectedAttachment()
            })
        }
        table.selectionModel.addListSelectionListener {
            detachSelectedButton.isEnabled = table.selectedRow >= 0
        }
        val detachCol = table.columnModel.getColumn(3)
        detachCol.cellRenderer = DetachButtonRenderer()
        detachCol.cellEditor = DetachButtonEditor { modelRow ->
            val row = complexityTableModel.rowAt(modelRow) ?: return@DetachButtonEditor
            detachRow(row)
        }
        detachCol.preferredWidth = 92
        detachCol.minWidth = 88
        detachCol.maxWidth = 104
        return table
    }

    private fun buildScriptResourcesTable(): JTable = JTable(scriptResourcesTableModel).apply {
        selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        fillsViewportHeight = true
        autoCreateRowSorter = true
        rowHeight = 24
        getAccessibleContext().accessibleName = PcStrings.desktop("Attachment Script Resources table")
    }

    private fun detachSelectedAttachment() {
        val viewRow = complexityTable.selectedRow
        if (viewRow < 0) return
        val modelRow = complexityTable.convertRowIndexToModel(viewRow)
        val row = complexityTableModel.rowAt(modelRow) ?: return
        detachRow(row)
    }

    private fun detachRow(row: PcSelfAttachmentRow) {
        val result = coordinator.detachAttachment(row)
        announceResult(result)
        refresh()
    }

    private fun runAsyncAction(block: suspend () -> PcAvatarHealthActionResult) {
        panelScope.launch {
            val result = block()
            SwingUtilities.invokeLater {
                announceResult(result)
                refresh()
            }
        }
    }

    fun triggerStopAndRevoke() {
        announceResult(coordinator.stopAndRevokePermissions())
        refresh()
    }

    fun triggerFullAvatarReset() {
        runAsyncAction { coordinator.fullAvatarReset() }
    }

    fun refreshScriptResources() {
        scriptResourcesHintLabel.text = PcStrings.desktop("Querying AttachmentResources…")
        refreshScriptResourcesButton.isEnabled = false
        panelScope.launch {
            val state = coordinator.refreshScriptResources()
            SwingUtilities.invokeLater {
                refreshScriptResourcesButton.isEnabled = true
                applyScriptResourcesState(state)
                when (state) {
                    is PcAttachmentResourcesState.Loaded ->
                        announceText(
                            PcStrings.desktopFmt(
                                "Loaded script resources: {0} attachment(s), {1} script(s), {2} KB.",
                                state.rows.size,
                                state.totalScripts,
                                state.totalMemoryKb,
                            ),
                        )
                    is PcAttachmentResourcesState.Unavailable -> announceText(state.reason)
                    else -> Unit
                }
            }
        }
    }

    /** Refresh diagnostic strip and tables from [coordinator]. Safe from any thread. */
    fun refresh() {
        val task = Runnable {
            val snap = coordinator.snapshot()
            applySnapshot(snap)
        }
        if (SwingUtilities.isEventDispatchThread()) task.run() else SwingUtilities.invokeLater(task)
    }

    internal fun applySnapshot(snap: PcAvatarHealthSnapshot) {
        activeAnimsValue.text = snap.activeAnimationCount.toString()
        animatingObjectsValue.text = snap.animatingObjectCount.toString()
        capturedControlsValue.text = snap.capturedControlCount.toString()
        selfComplexityValue.text = if (snap.complexityCeiling > 0) {
            "ARC ${snap.selfComplexity} / ${snap.complexityCeiling}"
        } else {
            "ARC ${snap.selfComplexity}"
        }

        if (snap.complexityCeiling > 0) {
            val pct = ((snap.selfComplexity.toDouble() / snap.complexityCeiling.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 100)
            complexityBar.value = pct
            complexityBar.string = if (snap.isOverCeiling) {
                PcStrings.desktopFmt("{0}% (Over ceiling)", ((snap.selfComplexity * 100L) / snap.complexityCeiling).toInt())
            } else {
                "$pct%"
            }
        } else {
            complexityBar.value = 0
            complexityBar.string = PcStrings.desktop("Unlimited")
        }

        complexityTableModel.setRows(snap.attachments)
        detachSelectedButton.isEnabled = complexityTable.selectedRow >= 0
        applyScriptResourcesState(snap.scriptResources)
    }

    private fun applyScriptResourcesState(state: PcAttachmentResourcesState) {
        when (state) {
            is PcAttachmentResourcesState.Idle -> {
                scriptResourcesHintLabel.text = PcStrings.desktop("Click Refresh to query AttachmentResources.")
            }
            is PcAttachmentResourcesState.Loading -> {
                scriptResourcesHintLabel.text = PcStrings.desktop("Querying AttachmentResources…")
            }
            is PcAttachmentResourcesState.Loaded -> {
                scriptResourcesTableModel.setRows(state.rows)
                scriptResourcesHintLabel.text = PcStrings.desktopFmt(
                    "{0} attachment(s) · {1} script(s) · {2} KB · {3} URL(s)",
                    state.rows.size,
                    state.totalScripts,
                    state.totalMemoryKb,
                    state.totalUrls,
                )
            }
            is PcAttachmentResourcesState.Unavailable -> {
                scriptResourcesHintLabel.text = state.reason
            }
        }
    }

    private fun announceResult(result: PcAvatarHealthActionResult) {
        announceText(result.formattedMessage())
    }

    private fun announceText(message: String) {
        statusBanner.text = message
        statusLiveRegion.announce(message, assertive = false)
        onStatus(message)
    }

    /** Clean up timers and coroutines on session teardown. */
    fun stop() {
        if (liveRefreshTimer.isRunning) liveRefreshTimer.stop()
        panelScope.cancel()
    }

    private class SelfComplexityTableModel : AbstractTableModel() {
        private val columns = arrayOf(
            PcStrings.desktop("Attachment"),
            PcStrings.desktop("Attach Point"),
            PcStrings.desktop("ARC Weight"),
            PcStrings.desktop("Action"),
        )
        private var rows: List<PcSelfAttachmentRow> = emptyList()

        fun setRows(next: List<PcSelfAttachmentRow>) {
            rows = next
            fireTableDataChanged()
        }

        fun rowAt(index: Int): PcSelfAttachmentRow? = rows.getOrNull(index)

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            2 -> Int::class.javaObjectType
            else -> String::class.java
        }
        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = columnIndex == 3
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val row = rows[rowIndex]
            return when (columnIndex) {
                0 -> row.name
                1 -> row.attachPointLabel
                2 -> row.complexityWeight
                3 -> PcStrings.desktop("Detach")
                else -> ""
            }
        }
    }

    private class ScriptResourcesTableModel : AbstractTableModel() {
        private val columns = arrayOf(
            PcStrings.desktop("Attachment"),
            PcStrings.desktop("Attach Point"),
            PcStrings.desktop("Scripts"),
            PcStrings.desktop("Memory (KB)"),
            PcStrings.desktop("URLs"),
        )
        private var rows: List<PcAttachmentScriptRow> = emptyList()

        fun setRows(next: List<PcAttachmentScriptRow>) {
            rows = next
            fireTableDataChanged()
        }

        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            2, 3, 4 -> Int::class.javaObjectType
            else -> String::class.java
        }
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val row = rows[rowIndex]
            return when (columnIndex) {
                0 -> row.name
                1 -> row.attachPointLabel
                2 -> row.scriptCount
                3 -> row.memoryKb
                4 -> row.urlCount
                else -> ""
            }
        }
    }

    private class DetachButtonRenderer : JButton(PcStrings.desktop("Detach")), TableCellRenderer {
        init {
            isOpaque = true
            margin = Insets(1, 6, 1, 6)
        }

        override fun getTableCellRendererComponent(
            table: JTable?,
            value: Any?,
            isSelected: Boolean,
            hasFocus: Boolean,
            row: Int,
            column: Int,
        ): Component {
            text = value?.toString() ?: PcStrings.desktop("Detach")
            return this
        }
    }

    private class DetachButtonEditor(
        private val onDetachModelRow: (Int) -> Unit,
    ) : AbstractCellEditor(), TableCellEditor {
        private val button = JButton(PcStrings.desktop("Detach")).apply {
            margin = Insets(1, 6, 1, 6)
        }
        private var currentModelRow: Int = -1

        init {
            button.addActionListener {
                val row = currentModelRow
                fireEditingStopped()
                if (row >= 0) onDetachModelRow(row)
            }
        }

        override fun getTableCellEditorComponent(
            table: JTable?,
            value: Any?,
            isSelected: Boolean,
            row: Int,
            column: Int,
        ): Component {
            currentModelRow = if (table != null) table.convertRowIndexToModel(row) else row
            button.text = value?.toString() ?: PcStrings.desktop("Detach")
            return button
        }

        override fun getCellEditorValue(): Any = button.text
    }
}
