package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Window
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import java.nio.charset.StandardCharsets
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import javax.swing.table.DefaultTableModel

/**
 * Attaches live word-boundary Firestorm auto-replace, `Ctrl+Z` / Undo-chip reversion with
 * suppression tracking, and send-time final-token expansion to any Swing [JTextField].
 */
class PcAutoReplaceComposerBinder(
    private val field: JTextField,
    private val isLocalChat: Boolean,
    private val enabledProvider: () -> Boolean,
    private val listsProvider: () -> List<PcAutoReplaceList>,
    private val macroPrefixProvider: () -> String = { "/lua" },
    private val commandLineEnabledProvider: () -> Boolean = { true },
    private val isViewerCommandInput: (String) -> Boolean = { false },
    private val onStatus: (String) -> Unit = {},
) {
    val state = PcAutoReplaceComposerState()
    val undoChipButton: JButton = JButton(PcStrings.desktop("Undo")).apply {
        isVisible = false
        isFocusable = false
        margin = Insets(1, 6, 1, 6)
        toolTipText = PcStrings.desktop("Revert the last auto-replace expansion (Ctrl+Z)")
        addActionListener { undoLastExpansion() }
    }

    private var applying = false

    init {
        field.onDocumentChange {
            if (applying) return@onDocumentChange
            SwingUtilities.invokeLater {
                if (applying) return@invokeLater
                val currentText = field.text
                val caret = field.caretPosition
                val edit = state.onTextChanged(
                    currentText = currentText,
                    cursorPosition = caret,
                    enabled = enabledProvider(),
                    lists = listsProvider(),
                    isLocalChat = isLocalChat,
                    macroPrefix = macroPrefixProvider(),
                    commandLineEnabled = commandLineEnabledProvider(),
                    isViewerCommandInput = isViewerCommandInput,
                )
                if (edit != null) {
                    applyText(edit.text, edit.cursorPosition)
                    undoChipButton.text = PcStrings.desktopFmt("Undo \"{0}\"", edit.originalKeyword)
                    undoChipButton.isVisible = true
                } else if (state.lastEdit == null) {
                    undoChipButton.isVisible = false
                }
            }
        }

        val ctrlZ = KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_DOWN_MASK)
        field.getInputMap(JComponent.WHEN_FOCUSED).put(ctrlZ, "pc.autoreplace.undo")
        field.actionMap.put(
            "pc.autoreplace.undo",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    undoLastExpansion()
                }
            },
        )
    }

    fun undoLastExpansion(): Boolean {
        val reverted = state.undoLastEdit(field.text) ?: return false
        applyText(reverted.originalText, reverted.originalCursorPosition)
        undoChipButton.isVisible = false
        onStatus(PcStrings.desktopFmt("Reverted auto-replace for \"{0}\".", reverted.originalKeyword))
        return true
    }

    /** Expands the final token before `LocalChatComposer.parse` / IM / group send runs. */
    fun expandBeforeSend(rawText: String): String {
        val expanded = state.expandOnSend(
            text = rawText,
            enabled = enabledProvider(),
            lists = listsProvider(),
            isLocalChat = isLocalChat,
            macroPrefix = macroPrefixProvider(),
            commandLineEnabled = commandLineEnabledProvider(),
            isViewerCommandInput = isViewerCommandInput,
        )
        undoChipButton.isVisible = false
        return expanded
    }

    fun reset() {
        state.reset()
        undoChipButton.isVisible = false
    }

    private fun applyText(text: String, caret: Int) {
        applying = true
        try {
            field.text = text
            field.caretPosition = caret.coerceIn(0, text.length)
        } finally {
            applying = false
        }
    }
}

/**
 * Desktop Firestorm-compatible Auto-Replace manager dialog:
 * - Enable/disable toggle
 * - Priority-ordered list management (Add, Delete, Move Up, Move Down)
 * - Entry CRUD (Keyword -> Replacement)
 * - `JFileChooser` import and export for Firestorm `autoreplace.xml` LLSD files
 * - Reset to bundled Firestorm defaults
 */
class PcAutoReplaceDialog(
    owner: Window?,
    initialEnabled: Boolean,
    initialLists: List<PcAutoReplaceList>,
    private val onSave: (Boolean, List<PcAutoReplaceList>) -> Unit,
) : JDialog(owner, PcStrings.desktop("Auto-Replace Settings"), Dialog.ModalityType.APPLICATION_MODAL) {

    private data class MutableListItem(
        var name: String,
        val entries: LinkedHashMap<String, String>,
    ) {
        override fun toString(): String = "$name (${entries.size})"
    }

    private val workingLists = ArrayList<MutableListItem>()
    private val enableBox = JCheckBox(PcStrings.desktop("Enable chat auto-replace"), initialEnabled)
    private val listsModel = DefaultListModel<MutableListItem>()
    private val listsJList = JList(listsModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val tableModel = object : DefaultTableModel(
        arrayOf(PcStrings.desktop("Keyword"), PcStrings.desktop("Replacement")),
        0,
    ) {
        override fun isCellEditable(row: Int, column: Int): Boolean = false
    }
    private val entriesTable = JTable(tableModel).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
    }
    private val statusLabel = JLabel(
        PcStrings.desktop("Priority order: top list matches first. Press Ctrl+Z after an expansion to undo."),
    )

    init {
        for (l in initialLists) {
            workingLists += MutableListItem(l.name, LinkedHashMap(l.entries))
        }
        rebuildListsModel(selectIndex = if (workingLists.isNotEmpty()) 0 else -1)

        val root = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
            preferredSize = Dimension(720, 480)
        }

        val topRow = JPanel(BorderLayout(8, 0)).apply {
            add(enableBox, BorderLayout.WEST)
            val ioRow = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
            val importBtn = JButton(PcStrings.desktop("Import XML…"))
            val exportBtn = JButton(PcStrings.desktop("Export XML…"))
            val resetBtn = JButton(PcStrings.desktop("Reset Defaults"))
            importBtn.addActionListener { importXml() }
            exportBtn.addActionListener { exportXml() }
            resetBtn.addActionListener { resetDefaults() }
            ioRow.add(importBtn)
            ioRow.add(exportBtn)
            ioRow.add(resetBtn)
            add(ioRow, BorderLayout.EAST)
        }
        root.add(topRow, BorderLayout.NORTH)

        // Left: priority-ordered lists
        val leftPanel = JPanel(BorderLayout(4, 4))
        leftPanel.add(
            JLabel(PcStrings.desktop("Replacement Lists (Priority Order)")).apply {
                font = font.deriveFont(Font.BOLD)
            },
            BorderLayout.NORTH,
        )
        leftPanel.add(JScrollPane(listsJList), BorderLayout.CENTER)
        val listBtns = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val addListBtn = JButton(PcStrings.desktop("Add List"))
        val delListBtn = JButton(PcStrings.desktop("Delete"))
        val upBtn = JButton(PcStrings.desktop("Up"))
        val downBtn = JButton(PcStrings.desktop("Down"))
        addListBtn.addActionListener { addList() }
        delListBtn.addActionListener { deleteSelectedList() }
        upBtn.addActionListener { moveSelectedList(-1) }
        downBtn.addActionListener { moveSelectedList(1) }
        listBtns.add(addListBtn)
        listBtns.add(delListBtn)
        listBtns.add(upBtn)
        listBtns.add(downBtn)
        leftPanel.add(listBtns, BorderLayout.SOUTH)

        // Right: entries in selected list
        val rightPanel = JPanel(BorderLayout(4, 4))
        rightPanel.add(
            JLabel(PcStrings.desktop("Entries in Selected List")).apply {
                font = font.deriveFont(Font.BOLD)
            },
            BorderLayout.NORTH,
        )
        rightPanel.add(JScrollPane(entriesTable), BorderLayout.CENTER)
        val entryBtns = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val addEntryBtn = JButton(PcStrings.desktop("Add Entry"))
        val editEntryBtn = JButton(PcStrings.desktop("Edit Entry"))
        val removeEntryBtn = JButton(PcStrings.desktop("Remove Entry"))
        addEntryBtn.addActionListener { addOrEditEntry(existingKeyword = null) }
        editEntryBtn.addActionListener {
            val row = entriesTable.selectedRow
            if (row >= 0) {
                val kw = tableModel.getValueAt(row, 0)?.toString()
                if (!kw.isNullOrEmpty()) addOrEditEntry(existingKeyword = kw)
            }
        }
        removeEntryBtn.addActionListener { removeSelectedEntry() }
        entryBtns.add(addEntryBtn)
        entryBtns.add(editEntryBtn)
        entryBtns.add(removeEntryBtn)
        rightPanel.add(entryBtns, BorderLayout.SOUTH)

        listsJList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) refreshEntriesTable()
        }

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPanel, rightPanel).apply {
            dividerLocation = 250
            resizeWeight = 0.35
        }
        root.add(split, BorderLayout.CENTER)

        val bottomBar = JPanel(BorderLayout(8, 0))
        bottomBar.add(statusLabel, BorderLayout.CENTER)
        val actionBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        val saveBtn = JButton(PcStrings.base("common.save"))
        val cancelBtn = JButton(PcStrings.base("common.cancel"))
        saveBtn.addActionListener {
            val snapshot = workingLists.map { PcAutoReplaceList(it.name, LinkedHashMap(it.entries)) }
            onSave(enableBox.isSelected, snapshot)
            dispose()
        }
        cancelBtn.addActionListener { dispose() }
        actionBtns.add(saveBtn)
        actionBtns.add(cancelBtn)
        bottomBar.add(actionBtns, BorderLayout.EAST)
        root.add(bottomBar, BorderLayout.SOUTH)

        contentPane = root
        defaultCloseOperation = DISPOSE_ON_CLOSE
        PcTheme.applyTo(root)
        pack()
        setLocationRelativeTo(owner)
    }

    private fun selectedList(): MutableListItem? = listsJList.selectedValue

    private fun rebuildListsModel(selectIndex: Int) {
        listsModel.clear()
        for (item in workingLists) {
            listsModel.addElement(item)
        }
        if (selectIndex in 0 until listsModel.size()) {
            listsJList.selectedIndex = selectIndex
        }
        refreshEntriesTable()
    }

    private fun refreshEntriesTable() {
        tableModel.rowCount = 0
        val list = selectedList() ?: return
        for ((k, v) in list.entries) {
            tableModel.addRow(arrayOf(k, v))
        }
    }

    private fun addList() {
        val raw = JOptionPane.showInputDialog(
            this,
            PcStrings.desktop("Enter a name for the new replacement list:"),
            PcStrings.desktop("Add Auto-Replace List"),
            JOptionPane.PLAIN_MESSAGE,
        ) ?: return
        val name = raw.trim()
        if (name.isEmpty()) return
        if (workingLists.any { it.name.equals(name, ignoreCase = true) }) {
            statusLabel.text = PcStrings.desktopFmt("A list named \"{0}\" already exists.", name)
            return
        }
        workingLists.add(MutableListItem(name, LinkedHashMap()))
        rebuildListsModel(workingLists.lastIndex)
    }

    private fun deleteSelectedList() {
        val idx = listsJList.selectedIndex
        if (idx !in workingLists.indices) return
        workingLists.removeAt(idx)
        val next = idx.coerceAtMost(workingLists.lastIndex)
        rebuildListsModel(next)
    }

    private fun moveSelectedList(delta: Int) {
        val idx = listsJList.selectedIndex
        val target = idx + delta
        if (idx !in workingLists.indices || target !in workingLists.indices) return
        val item = workingLists.removeAt(idx)
        workingLists.add(target, item)
        rebuildListsModel(target)
    }

    private fun addOrEditEntry(existingKeyword: String?) {
        val list = selectedList() ?: return
        val kwField = JTextField(existingKeyword ?: "", 20)
        val repField = JTextField(existingKeyword?.let { list.entries[it] } ?: "", 28)
        val form = JPanel(GridBagLayout())
        val leftC = GridBagConstraints().apply {
            gridx = 0
            anchor = GridBagConstraints.WEST
            insets = Insets(4, 4, 4, 8)
        }
        val rightC = GridBagConstraints().apply {
            gridx = 1
            fill = GridBagConstraints.HORIZONTAL
            weightx = 1.0
            insets = Insets(4, 4, 4, 4)
        }
        leftC.gridy = 0
        rightC.gridy = 0
        form.add(JLabel(PcStrings.desktop("Keyword:")), leftC)
        form.add(kwField, rightC)
        leftC.gridy = 1
        rightC.gridy = 1
        form.add(JLabel(PcStrings.desktop("Replacement:")), leftC)
        form.add(repField, rightC)

        val title = if (existingKeyword == null) {
            PcStrings.desktop("Add Auto-Replace Entry")
        } else {
            PcStrings.desktop("Edit Auto-Replace Entry")
        }
        val ok = JOptionPane.showConfirmDialog(this, form, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
        if (ok != JOptionPane.OK_OPTION) return
        val kw = kwField.text.trim()
        val rep = repField.text
        if (kw.isEmpty()) return
        if (existingKeyword != null && existingKeyword != kw) {
            list.entries.remove(existingKeyword)
        }
        list.entries[kw] = rep
        val sel = listsJList.selectedIndex
        rebuildListsModel(sel)
    }

    private fun removeSelectedEntry() {
        val list = selectedList() ?: return
        val row = entriesTable.selectedRow
        if (row < 0) return
        val kw = tableModel.getValueAt(row, 0)?.toString() ?: return
        list.entries.remove(kw)
        val sel = listsJList.selectedIndex
        rebuildListsModel(sel)
    }

    private fun importXml() {
        val chooser = JFileChooser().apply {
            dialogTitle = PcStrings.desktop("Import Firestorm autoreplace.xml")
            fileFilter = FileNameExtensionFilter("Firestorm LLSD XML (*.xml)", "xml")
        }
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile ?: return
        val raw = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrElse { e ->
            statusLabel.text = PcStrings.desktopFmt("Could not read file: {0}", e.message ?: "I/O error")
            return
        }
        when (val result = PcAutoReplaceLlsdCodec.importFromXml(raw)) {
            is PcAutoReplaceImportResult.Success -> {
                workingLists.clear()
                for (l in result.lists) {
                    workingLists += MutableListItem(l.name, LinkedHashMap(l.entries))
                }
                rebuildListsModel(if (workingLists.isNotEmpty()) 0 else -1)
                statusLabel.text = PcStrings.desktopFmt(
                    "Imported {0} list(s) from {1}.",
                    result.lists.size,
                    file.name,
                )
            }
            is PcAutoReplaceImportResult.Failure -> {
                statusLabel.text = result.message
            }
        }
    }

    private fun exportXml() {
        val chooser = JFileChooser().apply {
            dialogTitle = PcStrings.desktop("Export Firestorm autoreplace.xml")
            selectedFile = File("autoreplace.xml")
            fileFilter = FileNameExtensionFilter("Firestorm LLSD XML (*.xml)", "xml")
        }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile ?: return
        val snapshot = workingLists.map { PcAutoReplaceList(it.name, LinkedHashMap(it.entries)) }
        val xml = PcAutoReplaceLlsdCodec.exportToXml(snapshot)
        val ok = AtomicFiles.writeText(file, xml)
        statusLabel.text = if (ok) {
            PcStrings.desktopFmt("Exported {0} list(s) to {1}.", snapshot.size, file.name)
        } else {
            PcStrings.desktop("Could not write auto-replace XML file.")
        }
    }

    private fun resetDefaults() {
        workingLists.clear()
        for (l in PcDefaultAutoReplaceLists.defaults()) {
            workingLists += MutableListItem(l.name, LinkedHashMap(l.entries))
        }
        rebuildListsModel(if (workingLists.isNotEmpty()) 0 else -1)
        statusLabel.text = PcStrings.desktop("Restored default Firestorm auto-replace lists.")
    }
}
