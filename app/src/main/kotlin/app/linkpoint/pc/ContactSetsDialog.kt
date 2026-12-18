package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.Friend
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.core.tools.ContactSets
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Frame
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

/**
 * Desktop Swing dialog for managing Firestorm-style Contact Sets, swatch colors,
 * presence alert toggles, friend memberships, and private resident aliases.
 *
 * Uses shared `linkpoint-base` [ContactSets] pure reducers and persists changes via [onSave].
 */
class ContactSetsDialog(
    owner: Frame?,
    initialState: ContactSetState,
    private val friends: List<Friend>,
    private val onSave: (ContactSetState) -> Unit,
) : JDialog(owner, PcStrings.desktop("Contact Sets"), true) {

    private var state: ContactSetState = initialState
    private var selectedSetId: String? = initialState.sets.firstOrNull()?.id

    private val setsModel = DefaultListModel<ContactSet>()
    private val setsList = JList(setsModel)
    private val nameField = JTextField(20)
    private val notifyPresenceBox = JCheckBox(PcStrings.desktop("Show online/offline presence alerts"))
    private val sortOnlineBox = JCheckBox(PcStrings.desktop("Sort online members first"))
    private val swatchButtons = ArrayList<JButton>()
    private var activeColorArgb: Long = ContactSets.DEFAULT_COLOR_ARGB
    private val statusLabel = JLabel(PcStrings.desktop("Select or create a Contact Set."))

    private val membersTableModel = MembersTableModel()
    private val membersTable = JTable(membersTableModel)

    private inner class MembersTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("In Set"),
            PcStrings.desktop("Friend"),
            PcStrings.desktop("Private Alias"),
            PcStrings.desktop("Status"),
        )

        override fun getRowCount(): Int = friends.size
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]

        override fun getColumnClass(columnIndex: Int): Class<*> = when (columnIndex) {
            0 -> java.lang.Boolean::class.java
            else -> String::class.java
        }

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean =
            (columnIndex == 0 && selectedSetId != null) || columnIndex == 2

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val friend = friends[rowIndex]
            val key = ContactSets.normalizeUuid(friend.id)
            val set = state.sets.firstOrNull { it.id == selectedSetId }
            return when (columnIndex) {
                0 -> set != null && key != null && key in set.memberIds
                1 -> friend.name?.takeIf { it.isNotBlank() } ?: friend.id.toString()
                2 -> key?.let { state.aliases[it] }.orEmpty()
                3 -> if (friend.online == true) PcStrings.desktop("Online") else PcStrings.desktop("Offline")
                else -> ""
            }
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            val friend = friends[rowIndex]
            if (columnIndex == 0) {
                val sid = selectedSetId ?: return
                val checked = aValue as? Boolean ?: false
                state = if (checked) {
                    ContactSets.addMember(state, sid, friend.id)
                } else {
                    ContactSets.removeMember(state, sid, friend.id)
                }
                rebuildSetsList()
                fireTableRowsUpdated(rowIndex, rowIndex)
            } else if (columnIndex == 2) {
                val alias = aValue?.toString().orEmpty()
                state = ContactSets.setAlias(state, friend.id, alias)
                fireTableRowsUpdated(rowIndex, rowIndex)
            }
        }
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        preferredSize = Dimension(780, 520)

        setsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        setsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val set = value as? ContactSet
                if (set != null) {
                    text = "● ${set.name} (${set.memberIds.size})"
                    if (!isSelected) {
                        foreground = Color((set.colorArgb and 0x00FFFFFFL).toInt())
                    }
                }
                return c
            }
        }
        setsList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            selectedSetId = setsList.selectedValue?.id
            loadSelectedSetIntoForm()
        }

        val newSetBtn = JButton(PcStrings.desktop("New Set"))
        val deleteSetBtn = JButton(PcStrings.desktop("Delete Set"))
        newSetBtn.addActionListener { createNewSet() }
        deleteSetBtn.addActionListener { deleteSelectedSet() }

        val leftButtons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4))
        leftButtons.add(newSetBtn)
        leftButtons.add(deleteSetBtn)

        val leftPanel = JPanel(BorderLayout(4, 4))
        leftPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Contact Sets"))
        leftPanel.add(JScrollPane(setsList), BorderLayout.CENTER)
        leftPanel.add(leftButtons, BorderLayout.SOUTH)
        leftPanel.preferredSize = Dimension(230, 0)

        val propsPanel = JPanel(GridBagLayout())
        propsPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Set Properties"))
        val gbc = GridBagConstraints().apply {
            insets = Insets(4, 4, 4, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }

        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0
        propsPanel.add(JLabel(PcStrings.desktop("Name:")), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        propsPanel.add(nameField, gbc)

        val applyPropsBtn = JButton(PcStrings.desktop("Apply"))
        applyPropsBtn.addActionListener { applySelectedSetProperties() }
        gbc.gridx = 2; gbc.weightx = 0.0
        propsPanel.add(applyPropsBtn, gbc)

        val swatchRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        for (colorArgb in ContactSets.PALETTE_COLORS) {
            val btn = JButton(" ")
            btn.preferredSize = Dimension(24, 24)
            btn.background = Color((colorArgb and 0x00FFFFFFL).toInt())
            btn.isOpaque = true
            btn.addActionListener {
                activeColorArgb = colorArgb
                updateSwatchBorders()
                applySelectedSetProperties()
            }
            swatchButtons += btn
            swatchRow.add(btn)
        }
        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0
        propsPanel.add(JLabel(PcStrings.desktop("Color:")), gbc)
        gbc.gridx = 1; gbc.gridwidth = 2; gbc.weightx = 1.0
        propsPanel.add(swatchRow, gbc)

        gbc.gridx = 0; gbc.gridy = 2; gbc.gridwidth = 3
        propsPanel.add(notifyPresenceBox, gbc)
        gbc.gridy = 3
        propsPanel.add(sortOnlineBox, gbc)

        notifyPresenceBox.addActionListener { applySelectedSetProperties() }
        sortOnlineBox.addActionListener { applySelectedSetProperties() }

        membersTable.autoCreateRowSorter = true
        membersTable.columnModel.getColumn(0).maxWidth = 60
        membersTable.columnModel.getColumn(3).maxWidth = 90

        val membersPanel = JPanel(BorderLayout(4, 4))
        membersPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Friends & Private Aliases"))
        membersPanel.add(JScrollPane(membersTable), BorderLayout.CENTER)

        val rightPanel = JPanel(BorderLayout(6, 6))
        rightPanel.add(propsPanel, BorderLayout.NORTH)
        rightPanel.add(membersPanel, BorderLayout.CENTER)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel)
        split.dividerLocation = 235

        val saveBtn = JButton(PcStrings.desktop("Save & Close"))
        val cancelBtn = JButton(PcStrings.desktop("Cancel"))
        saveBtn.addActionListener {
            applySelectedSetProperties()
            onSave(state)
            dispose()
        }
        cancelBtn.addActionListener { dispose() }

        val bottomBar = JPanel(BorderLayout(6, 4))
        bottomBar.border = BorderFactory.createEmptyBorder(4, 8, 6, 8)
        bottomBar.add(statusLabel, BorderLayout.CENTER)
        val actionButtons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        actionButtons.add(cancelBtn)
        actionButtons.add(saveBtn)
        bottomBar.add(actionButtons, BorderLayout.EAST)

        contentPane = JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
            add(split, BorderLayout.CENTER)
            add(bottomBar, BorderLayout.SOUTH)
        }

        rebuildSetsList()
        loadSelectedSetIntoForm()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun createNewSet() {
        val name = JOptionPane.showInputDialog(
            this,
            PcStrings.desktop("Enter name for new Contact Set:"),
            PcStrings.desktop("New Contact Set"),
            JOptionPane.PLAIN_MESSAGE,
        )?.trim().orEmpty()
        if (name.isEmpty()) return
        val newId = "set-${System.currentTimeMillis()}-${state.sets.size}"
        state = ContactSets.createSet(
            state = state,
            name = name,
            colorArgb = ContactSets.PALETTE_COLORS[state.sets.size % ContactSets.PALETTE_COLORS.size],
            id = newId,
        )
        selectedSetId = newId
        rebuildSetsList()
        loadSelectedSetIntoForm()
        statusLabel.text = "${PcStrings.desktop("Created Contact Set:")} $name"
    }

    private fun deleteSelectedSet() {
        val sid = selectedSetId ?: return
        val set = state.sets.firstOrNull { it.id == sid } ?: return
        val confirm = JOptionPane.showConfirmDialog(
            this,
            "${PcStrings.desktop("Delete Contact Set")} '${set.name}'?",
            PcStrings.desktop("Delete Contact Set"),
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (confirm != JOptionPane.YES_OPTION) return
        state = ContactSets.deleteSet(state, sid)
        selectedSetId = state.sets.firstOrNull()?.id
        rebuildSetsList()
        loadSelectedSetIntoForm()
        statusLabel.text = "${PcStrings.desktop("Deleted Contact Set:")} ${set.name}"
    }

    private fun applySelectedSetProperties() {
        val sid = selectedSetId ?: return
        val cleanName = ContactSets.sanitizeSetName(nameField.text)
        if (cleanName.isEmpty()) return
        state = ContactSets.updateSet(
            state = state,
            setId = sid,
            name = cleanName,
            colorArgb = activeColorArgb,
            notifyPresence = notifyPresenceBox.isSelected,
            sortByOnline = sortOnlineBox.isSelected,
        )
        rebuildSetsList()
        statusLabel.text = "${PcStrings.desktop("Updated Contact Set:")} $cleanName"
    }

    private fun rebuildSetsList() {
        setsModel.clear()
        var restoreIdx = -1
        state.sets.forEachIndexed { idx, s ->
            setsModel.addElement(s)
            if (s.id == selectedSetId) restoreIdx = idx
        }
        if (restoreIdx >= 0) setsList.selectedIndex = restoreIdx
    }

    private fun loadSelectedSetIntoForm() {
        val set = state.sets.firstOrNull { it.id == selectedSetId }
        val enabled = set != null
        nameField.isEnabled = enabled
        notifyPresenceBox.isEnabled = enabled
        sortOnlineBox.isEnabled = enabled
        swatchButtons.forEach { it.isEnabled = enabled }
        if (set != null) {
            nameField.text = set.name
            activeColorArgb = set.colorArgb
            notifyPresenceBox.isSelected = set.notifyPresence
            sortOnlineBox.isSelected = set.sortByOnline
        } else {
            nameField.text = ""
            activeColorArgb = ContactSets.DEFAULT_COLOR_ARGB
            notifyPresenceBox.isSelected = true
            sortOnlineBox.isSelected = true
        }
        updateSwatchBorders()
        membersTableModel.fireTableDataChanged()
    }

    private fun updateSwatchBorders() {
        swatchButtons.forEachIndexed { idx, btn ->
            val colorArgb = ContactSets.PALETTE_COLORS[idx]
            btn.border = if (colorArgb == activeColorArgb) {
                BorderFactory.createLineBorder(Color.BLACK, 2)
            } else {
                BorderFactory.createLineBorder(Color.GRAY, 1)
            }
        }
    }
}
