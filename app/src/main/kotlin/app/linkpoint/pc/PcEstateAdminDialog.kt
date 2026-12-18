package app.linkpoint.pc

import app.linkpoint.base.Uuid
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Insets
import java.awt.Window
import java.awt.event.KeyEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableRowSorter

/**
 * Phase 2 Desktop Swing Estate Administration suite:
 * - [PcEstateAdminDialog]: 4-tab dialog (Access, Region, Debug, Estate)
 * - [PcEstateTopObjectsPanel] / [PcEstateTopObjectsDialog]: sortable & filterable
 *   Top Scripts / Top Colliders `JTable` with owner filtering and Return / Disable actions.
 *
 * All controls are permission-gated by estate manager status and connection state.
 */

private class TopObjectsTableModel : AbstractTableModel() {
    private val columns = arrayOf(
        PcStrings.desktop("Score (ms)"),
        PcStrings.desktop("Object Name"),
        PcStrings.desktop("Owner"),
        PcStrings.desktop("Location"),
        PcStrings.desktop("Local ID"),
    )
    var rows: List<PcLandStatEntry> = emptyList()
        set(value) {
            field = value
            fireTableDataChanged()
        }

    override fun getRowCount(): Int = rows.size
    override fun getColumnCount(): Int = columns.size
    override fun getColumnName(column: Int): String = columns[column]
    override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
        0 -> Float::class.javaObjectType
        4 -> Long::class.javaObjectType
        else -> String::class.java
    }

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
        val e = rows[rowIndex]
        return when (columnIndex) {
            0 -> e.score
            1 -> e.taskName
            2 -> e.ownerName
            3 -> PcEstateTopObjectsState.formatCoordinates(e.locationX, e.locationY, e.locationZ)
            4 -> e.taskLocalId
            else -> ""
        }
    }
}

class PcEstateTopObjectsPanel(
    private val canMutate: Boolean,
    private val gateway: PcWorldAdminGateway,
    initialEntries: List<PcLandStatEntry> = emptyList(),
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout(8, 8)) {

    private var allEntries: List<PcLandStatEntry> = initialEntries
    private val modeCombo = JComboBox(PcLandStatReportType.entries.map { it.label }.toTypedArray()).apply {
        selectedIndex = 1 // Top Scripts default
    }
    private val filterField = JTextField(18)
    private val sortCombo = JComboBox(PcLandStatSortOrder.entries.map { it.label }.toTypedArray())
    private val refreshButton = JButton(PcStrings.desktop("Refresh"))
    private val returnButton = JButton(PcStrings.desktop("Return Selected"))
    private val disableButton = JButton(PcStrings.desktop("Disable Selected"))
    private val summaryLabel = JLabel("")
    private val tableModel = TopObjectsTableModel()
    private val table = JTable(tableModel).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        fillsViewportHeight = true
        rowSorter = TableRowSorter(tableModel)
    }

    init {
        val toolbar = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val row1 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                add(JLabel(PcStrings.desktop("Report:")))
                add(modeCombo)
                add(JLabel(PcStrings.desktop("Sort:")))
                add(sortCombo)
                add(refreshButton)
            }
            val row2 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                add(JLabel(PcStrings.desktop("Filter (owner/object):")))
                add(filterField)
            }
            add(row1)
            add(row2)
        }
        add(toolbar, BorderLayout.NORTH)
        add(JScrollPane(table), BorderLayout.CENTER)

        val footer = JPanel(BorderLayout(6, 6)).apply {
            add(summaryLabel, BorderLayout.CENTER)
            val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(disableButton)
                add(returnButton)
            }
            add(actions, BorderLayout.EAST)
        }
        add(footer, BorderLayout.SOUTH)

        val docListener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = applyFilterAndSort()
            override fun removeUpdate(e: DocumentEvent?) = applyFilterAndSort()
            override fun changedUpdate(e: DocumentEvent?) = applyFilterAndSort()
        }
        filterField.document.addDocumentListener(docListener)
        sortCombo.addActionListener { applyFilterAndSort() }
        modeCombo.addActionListener { requestRefresh() }
        refreshButton.addActionListener { requestRefresh() }

        table.selectionModel.addListSelectionListener { updateActionButtons() }
        returnButton.addActionListener { actOnSelected(disable = false) }
        disableButton.addActionListener { actOnSelected(disable = true) }

        applyFilterAndSort()
        updateActionButtons()
    }

    fun setEntries(entries: List<PcLandStatEntry>) {
        allEntries = entries
        applyFilterAndSort()
    }

    private fun selectedEntry(): PcLandStatEntry? {
        val viewRow = table.selectedRow
        if (viewRow < 0) return null
        val modelRow = table.convertRowIndexToModel(viewRow)
        return tableModel.rows.getOrNull(modelRow)
    }

    private fun applyFilterAndSort() {
        val sortOrder = PcLandStatSortOrder.entries.getOrElse(sortCombo.selectedIndex) { PcLandStatSortOrder.SCORE_DESC }
        val filtered = PcEstateTopObjectsState.filterAndSort(allEntries, filterField.text, sortOrder)
        tableModel.rows = filtered
        summaryLabel.text = if (filtered.isEmpty()) {
            PcStrings.desktop("No objects reported — click Refresh while connected as estate manager.")
        } else {
            PcStrings.desktopFmt("Showing {0} of {1} objects.", filtered.size, allEntries.size)
        }
        updateActionButtons()
    }

    private fun updateActionButtons() {
        val hasSel = selectedEntry() != null
        returnButton.isEnabled = canMutate && hasSel
        disableButton.isEnabled = canMutate && hasSel
    }

    private fun requestRefresh() {
        val reportType = PcLandStatReportType.entries.getOrElse(modeCombo.selectedIndex) { PcLandStatReportType.TOP_SCRIPTS }
        val res = gateway.requestLandStats(reportType, filterField.text.trim())
        onStatus(res.message)
    }

    private fun actOnSelected(disable: Boolean) {
        val entry = selectedEntry() ?: return
        val verb = if (disable) PcStrings.desktop("Disable scripts in") else PcStrings.desktop("Return")
        val confirm = JOptionPane.showConfirmDialog(
            this,
            PcStrings.desktopFmt("{0} \"{1}\" (owner: {2})?", verb, entry.taskName, entry.ownerName),
            PcStrings.desktop("Confirm Estate Object Action"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (confirm != JOptionPane.OK_OPTION) return
        val res = if (disable) gateway.disableEstateObject(entry) else gateway.returnEstateObject(entry)
        onStatus(res.message)
    }
}

class PcEstateTopObjectsDialog(
    owner: Window?,
    canMutate: Boolean,
    gateway: PcWorldAdminGateway,
    initialEntries: List<PcLandStatEntry> = emptyList(),
    onStatus: (String) -> Unit,
) : JDialog(owner, PcStrings.desktop("Top Scripts & Top Colliders"), ModalityType.APPLICATION_MODAL) {
    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(760, 440)
        layout = BorderLayout(8, 8)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
        add(PcEstateTopObjectsPanel(canMutate, gateway, initialEntries, onStatus), BorderLayout.CENTER)
        val close = JButton(PcStrings.desktop("Close")).apply { addActionListener { dispose() } }
        add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(close) }, BorderLayout.SOUTH)
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        pack()
        setLocationRelativeTo(owner)
    }
}

class PcEstateAdminDialog(
    owner: Window?,
    private val regionName: String,
    private val canManageEstate: Boolean,
    private val covenant: PcEstateCovenantInfo,
    private val gateway: PcWorldAdminGateway,
    initialDraft: PcEstateRegionDraft = PcEstateRegionDraft(),
    initialTopObjects: List<PcLandStatEntry> = emptyList(),
    private val onStatus: (String) -> Unit,
) : JDialog(owner, PcStrings.desktop("Estate Administration"), ModalityType.APPLICATION_MODAL) {

    private var draft: PcEstateRegionDraft = initialDraft
    private val accessLists: MutableMap<PcEstateAccessListKind, MutableList<PcEstateAccessEntry>> =
        PcEstateAccessListKind.entries.associateWith { mutableListOf<PcEstateAccessEntry>() }.toMutableMap()

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(820, 560)
        layout = BorderLayout(8, 8)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        val header = JPanel(BorderLayout()).apply {
            val statusText = if (canManageEstate) {
                PcStrings.desktopFmt("Region: {0} — Estate manager controls enabled.", regionName.ifBlank { "Unknown" })
            } else {
                PcStrings.desktopFmt("Region: {0} — Read-only (estate manager permission required).", regionName.ifBlank { "Unknown" })
            }
            add(JLabel(statusText), BorderLayout.WEST)
        }
        add(header, BorderLayout.NORTH)

        val tabs = JTabbedPane().apply {
            addTab(PcStrings.desktop(PcEstateAdminTab.ACCESS.title), buildAccessTab())
            addTab(PcStrings.desktop(PcEstateAdminTab.REGION.title), buildRegionTab())
            addTab(PcStrings.desktop(PcEstateAdminTab.DEBUG.title), buildDebugTab(initialTopObjects))
            addTab(PcStrings.desktop(PcEstateAdminTab.ESTATE.title), buildEstateTab())
        }
        add(tabs, BorderLayout.CENTER)

        val closeBtn = JButton(PcStrings.desktop("Close")).apply { addActionListener { dispose() } }
        add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(closeBtn) }, BorderLayout.SOUTH)

        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        pack()
        setLocationRelativeTo(owner)
    }

    private fun buildAccessTab(): JPanel {
        val panel = JPanel(BorderLayout(8, 8))
        val kindCombo = JComboBox(PcEstateAccessListKind.entries.map { it.label }.toTypedArray())
        val uuidField = JTextField(28)
        val addBtn = JButton(PcStrings.desktop("Add")).apply { isEnabled = canManageEstate }
        val removeBtn = JButton(PcStrings.desktop("Remove Selected")).apply { isEnabled = false }
        val kickBtn = JButton(PcStrings.desktop("Kick from Estate")).apply { isEnabled = canManageEstate }
        val tpHomeBtn = JButton(PcStrings.desktop("Teleport Home")).apply { isEnabled = canManageEstate }

        val model = object : AbstractTableModel() {
            var rows: List<PcEstateAccessEntry> = emptyList()
                set(value) {
                    field = value
                    fireTableDataChanged()
                }
            override fun getRowCount(): Int = rows.size
            override fun getColumnCount(): Int = 2
            override fun getColumnName(column: Int): String =
                if (column == 0) PcStrings.desktop("Name") else PcStrings.desktop("UUID")
            override fun getValueAt(rowIndex: Int, columnIndex: Int): Any =
                if (columnIndex == 0) rows[rowIndex].name.ifBlank { "—" } else rows[rowIndex].id.toString()
        }
        val table = JTable(model).apply {
            setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
            fillsViewportHeight = true
        }

        fun currentKind(): PcEstateAccessListKind =
            PcEstateAccessListKind.entries.getOrElse(kindCombo.selectedIndex) { PcEstateAccessListKind.BANNED }

        fun refreshRows() {
            model.rows = accessLists[currentKind()].orEmpty().toList()
            removeBtn.isEnabled = canManageEstate && table.selectedRow >= 0
        }

        kindCombo.addActionListener { refreshRows() }
        table.selectionModel.addListSelectionListener {
            removeBtn.isEnabled = canManageEstate && table.selectedRow >= 0
        }
        addBtn.addActionListener {
            val id = PcParcelSaleValidator.parseBuyerUuid(uuidField.text)
            if (id == null) {
                onStatus(PcStrings.desktop("Enter a valid non-zero UUID."))
                return@addActionListener
            }
            val kind = currentKind()
            val list = accessLists.getValue(kind)
            if (list.none { it.id == id }) list.add(PcEstateAccessEntry(id, id.toString()))
            val res = gateway.updateEstateAccess(kind, id, add = true)
            onStatus(res.message)
            uuidField.text = ""
            refreshRows()
        }
        removeBtn.addActionListener {
            val row = table.selectedRow
            val entry = model.rows.getOrNull(row) ?: return@addActionListener
            val kind = currentKind()
            accessLists.getValue(kind).removeAll { it.id == entry.id }
            val res = gateway.updateEstateAccess(kind, entry.id, add = false)
            onStatus(res.message)
            refreshRows()
        }
        kickBtn.addActionListener {
            val id = PcParcelSaleValidator.parseBuyerUuid(uuidField.text)
                ?: model.rows.getOrNull(table.selectedRow)?.id
            if (id == null) {
                onStatus(PcStrings.desktop("Select a resident or enter a UUID first."))
                return@addActionListener
            }
            onStatus(gateway.kickOrTeleportHomeFromEstate(id, kick = true).message)
        }
        tpHomeBtn.addActionListener {
            val id = PcParcelSaleValidator.parseBuyerUuid(uuidField.text)
                ?: model.rows.getOrNull(table.selectedRow)?.id
            if (id == null) {
                onStatus(PcStrings.desktop("Select a resident or enter a UUID first."))
                return@addActionListener
            }
            onStatus(gateway.kickOrTeleportHomeFromEstate(id, kick = false).message)
        }

        val top = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(JLabel(PcStrings.desktop("List:")))
            add(kindCombo)
            add(JLabel(PcStrings.desktop("Resident/Group UUID:")))
            add(uuidField)
            add(addBtn)
        }
        val bottom = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
            add(removeBtn)
            add(tpHomeBtn)
            add(kickBtn)
        }
        panel.add(top, BorderLayout.NORTH)
        panel.add(JScrollPane(table), BorderLayout.CENTER)
        panel.add(bottom, BorderLayout.SOUTH)
        return panel
    }

    private fun buildRegionTab(): JPanel {
        val panel = JPanel(BorderLayout(8, 8))
        val grid = JPanel(GridBagLayout())
        val gc = GridBagConstraints().apply {
            insets = Insets(4, 6, 4, 6)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }

        val blockTerraform = JCheckBox(PcStrings.desktop("Block Terraform"), draft.blockTerraform).apply { isEnabled = canManageEstate }
        val blockFly = JCheckBox(PcStrings.desktop("Block Fly"), draft.blockFly).apply { isEnabled = canManageEstate }
        val allowDamage = JCheckBox(PcStrings.desktop("Allow Damage"), draft.allowDamage).apply { isEnabled = canManageEstate }
        val restrictPush = JCheckBox(PcStrings.desktop("Restrict Push"), draft.restrictPush).apply { isEnabled = canManageEstate }
        val allowResell = JCheckBox(PcStrings.desktop("Allow Land Resell"), draft.allowLandResell).apply { isEnabled = canManageEstate }
        val allowParcelChanges = JCheckBox(PcStrings.desktop("Allow Parcel Join/Subdivide"), draft.allowParcelChanges).apply { isEnabled = canManageEstate }
        val agentLimitField = JTextField(draft.agentLimit.toString(), 8).apply { isEnabled = canManageEstate }
        val objectBonusField = JTextField(draft.objectBonus.toString(), 8).apply { isEnabled = canManageEstate }

        val checks = listOf(blockTerraform, blockFly, allowDamage, restrictPush, allowResell, allowParcelChanges)
        checks.forEachIndexed { idx, cb ->
            gc.gridx = idx % 2
            gc.gridy = idx / 2
            gc.weightx = 0.5
            grid.add(cb, gc)
        }

        gc.gridx = 0; gc.gridy = 3; gc.weightx = 0.0
        grid.add(JLabel(PcStrings.desktop("Agent Limit (1–100):")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        grid.add(agentLimitField, gc)

        gc.gridx = 0; gc.gridy = 4; gc.weightx = 0.0
        grid.add(JLabel(PcStrings.desktop("Object Bonus (0.01–10.0):")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        grid.add(objectBonusField, gc)

        val applyBtn = JButton(PcStrings.desktop("Apply Region Settings")).apply {
            isEnabled = canManageEstate
            addActionListener {
                val limit = PcEstateRegionDraft.parseAgentLimit(agentLimitField.text)
                val bonus = PcEstateRegionDraft.parseObjectBonus(objectBonusField.text)
                if (limit == null || bonus == null) {
                    onStatus(PcStrings.desktop("Agent limit must be 1–100 and object bonus must be 0.01–10.0."))
                    return@addActionListener
                }
                draft = draft.copy(
                    blockTerraform = blockTerraform.isSelected,
                    blockFly = blockFly.isSelected,
                    allowDamage = allowDamage.isSelected,
                    restrictPush = restrictPush.isSelected,
                    allowLandResell = allowResell.isSelected,
                    allowParcelChanges = allowParcelChanges.isSelected,
                    agentLimit = limit,
                    objectBonus = bonus,
                )
                onStatus(gateway.applyEstateRegionSettings(draft).message)
            }
        }
        panel.add(grid, BorderLayout.NORTH)
        panel.add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(applyBtn) }, BorderLayout.SOUTH)
        return panel
    }

    private fun buildDebugTab(initialTopObjects: List<PcLandStatEntry>): JPanel {
        val panel = JPanel(BorderLayout(8, 8))
        val disableScripts = JCheckBox(PcStrings.desktop("Disable Scripts"), draft.disableScripts).apply { isEnabled = canManageEstate }
        val disableCollisions = JCheckBox(PcStrings.desktop("Disable Collisions"), draft.disableCollisions).apply { isEnabled = canManageEstate }
        val disablePhysics = JCheckBox(PcStrings.desktop("Disable Physics"), draft.disablePhysics).apply { isEnabled = canManageEstate }
        val applyDebugBtn = JButton(PcStrings.desktop("Apply Debug Flags")).apply {
            isEnabled = canManageEstate
            addActionListener {
                draft = draft.copy(
                    disableScripts = disableScripts.isSelected,
                    disableCollisions = disableCollisions.isSelected,
                    disablePhysics = disablePhysics.isSelected,
                )
                onStatus(gateway.applyEstateRegionSettings(draft).message)
            }
        }
        val restartBtn = JButton(PcStrings.desktop("Restart Region")).apply {
            isEnabled = canManageEstate
            addActionListener { onStatus(gateway.restartRegion(cancel = false).message) }
        }
        val cancelRestartBtn = JButton(PcStrings.desktop("Cancel Restart")).apply {
            isEnabled = canManageEstate
            addActionListener { onStatus(gateway.restartRegion(cancel = true).message) }
        }
        val toggles = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
                add(disableScripts)
                add(disableCollisions)
                add(disablePhysics)
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
                add(applyDebugBtn)
                add(restartBtn)
                add(cancelRestartBtn)
            })
        }

        val topObjects = PcEstateTopObjectsPanel(
            canMutate = canManageEstate,
            gateway = gateway,
            initialEntries = initialTopObjects,
            onStatus = onStatus,
        )
        panel.add(toggles, BorderLayout.NORTH)
        panel.add(topObjects, BorderLayout.CENTER)
        return panel
    }

    private fun buildEstateTab(): JPanel {
        val panel = JPanel(BorderLayout(8, 8))
        val top = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val options = JPanel(GridLayout(2, 2, 6, 4))
            val fixedSun = JCheckBox(PcStrings.desktop("Fixed Sun"), draft.fixedSun).apply { isEnabled = canManageEstate }
            val allowDirectTp = JCheckBox(PcStrings.desktop("Allow Direct Teleport"), draft.allowDirectTeleport).apply { isEnabled = canManageEstate }
            val publicAccess = JCheckBox(PcStrings.desktop("Public Access"), draft.publicAccess).apply { isEnabled = canManageEstate }
            val sunHourField = JTextField(draft.sunHour.toString(), 6).apply { isEnabled = canManageEstate }
            options.add(fixedSun)
            options.add(allowDirectTp)
            options.add(publicAccess)
            options.add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                add(JLabel(PcStrings.desktop("Sun Hour (0–24):")))
                add(sunHourField)
            })
            add(options)

            val msgRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
            val msgField = JTextField(32).apply { isEnabled = canManageEstate }
            val sendMsgBtn = JButton(PcStrings.desktop("Send Estate Message")).apply {
                isEnabled = canManageEstate
                addActionListener {
                    val text = msgField.text.trim()
                    if (text.isEmpty()) return@addActionListener
                    onStatus(gateway.sendEstateMessage(text).message)
                    msgField.text = ""
                }
            }
            msgRow.add(JLabel(PcStrings.desktop("Broadcast:")))
            msgRow.add(msgField)
            msgRow.add(sendMsgBtn)
            add(msgRow)
        }

        val covArea = JTextArea(
            covenant.covenantText.ifBlank { PcStrings.desktop("No estate covenant text loaded.") },
        ).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            rows = 8
        }
        val covScroll = JScrollPane(covArea).apply {
            border = BorderFactory.createTitledBorder(
                PcStrings.desktopFmt("Estate Covenant — {0}", covenant.estateName.ifBlank { regionName.ifBlank { "Current Estate" } }),
            )
        }

        panel.add(top, BorderLayout.NORTH)
        panel.add(covScroll, BorderLayout.CENTER)
        return panel
    }
}
