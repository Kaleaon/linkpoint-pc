package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryItem
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Swing Notecard reader & editor dialog (matching Android's
 * `NotecardReaderSheet.kt` PR #1035 and [PcNotecardEditorState]):
 * - Loads notecard body and embedded attachments via [PcInventoryActionsSession.fetchNotecard].
 * - Provides one-click "Copy to Inventory" for each embedded attachment.
 * - Supports Create and Edit modes backed by [PcNotecardEncoder.encodeLindenTextV2]
 *   with live UTF-8 byte count.
 */
class PcNotecardDialog(
    owner: Window?,
    private val actionsSession: PcInventoryActionsSession,
    private val mode: PcNotecardEditMode,
    private val onStatus: (String) -> Unit = {},
) : JDialog(
    owner,
    when (mode) {
        is PcNotecardEditMode.Create -> "New Notecard"
        is PcNotecardEditMode.Edit -> "Notecard: ${mode.item.name}"
    },
    ModalityType.MODELESS,
) {
    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val editorState = PcNotecardEditorState(mode)

    private val titleField = JTextField(editorState.title, 32)
    private val bodyArea = JTextArea(editorState.body)
    private val byteCountLabel = JLabel(PcStrings.desktop("0 UTF-8 bytes"))
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel(" ")

    private val attachmentModel = DefaultListModel<PcNotecardAttachment>()
    private val attachmentList = JList(attachmentModel)
    private val copyAttachmentButton = JButton(PcStrings.desktop("Copy to Inventory"))

    private val saveButton = JButton(if (editorState.isCreate) PcStrings.desktop("Create Notecard") else PcStrings.desktop("Save Notecard"))
    private val closeButton = JButton(PcStrings.base("common.close"))

    private val canModify: Boolean = when (mode) {
        is PcNotecardEditMode.Create -> true
        is PcNotecardEditMode.Edit -> (mode.item.ownerMask == 0) || ((mode.item.ownerMask and PERM_MODIFY) != 0)
    }

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(680, 480)

        val north = JPanel(BorderLayout(6, 4))
        north.border = BorderFactory.createEmptyBorder(8, 10, 4, 10)
        north.add(JLabel(PcStrings.desktop("Title:")), BorderLayout.WEST)
        titleField.isEditable = editorState.isCreate
        north.add(titleField, BorderLayout.CENTER)
        north.add(byteCountLabel, BorderLayout.EAST)
        add(north, BorderLayout.NORTH)

        bodyArea.lineWrap = true
        bodyArea.wrapStyleWord = true
        bodyArea.isEditable = canModify
        bodyArea.accessibleContext.accessibleName = "Notecard text body"
        val bodyScroll = JScrollPane(bodyArea)

        attachmentList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        attachmentList.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PcNotecardAttachment)?.let {
                    text = "${it.name} [${inventoryAssetTypeLabel(it.assetType)}]"
                }
                return c
            }
        }
        val attachPanel = JPanel(BorderLayout(4, 4))
        attachPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Embedded Attachments"))
        attachPanel.add(JScrollPane(attachmentList), BorderLayout.CENTER)
        copyAttachmentButton.isEnabled = false
        attachPanel.add(copyAttachmentButton, BorderLayout.SOUTH)
        attachPanel.preferredSize = Dimension(220, 0)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, bodyScroll, attachPanel)
        split.dividerLocation = 430
        split.resizeWeight = 0.7
        add(split, BorderLayout.CENTER)

        val south = JPanel(BorderLayout(6, 4))
        south.border = BorderFactory.createEmptyBorder(4, 10, 8, 10)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        saveButton.isEnabled = canModify && editorState.canSave
        buttons.add(saveButton)
        buttons.add(closeButton)
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(buttons, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        titleField.onDocumentChange {
            editorState.title = titleField.text
            refreshUiState()
        }
        bodyArea.onDocumentChange {
            editorState.body = bodyArea.text
            refreshUiState()
        }
        attachmentList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                copyAttachmentButton.isEnabled = attachmentList.selectedValue != null
            }
        }
        copyAttachmentButton.addActionListener { onCopySelectedAttachment() }
        saveButton.addActionListener { onSave() }
        closeButton.addActionListener { dispose() }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                dialogScope.cancel()
            }
        })

        refreshUiState()
        if (mode is PcNotecardEditMode.Edit && mode.initialText.isEmpty()) {
            loadNotecard(mode.item)
        }
        pack()
        setLocationRelativeTo(owner)
    }

    /** Populate attachments directly (also useful for deterministic selftests). */
    fun setAttachments(attachments: List<PcNotecardAttachment>) {
        attachmentModel.clear()
        attachments.forEach { attachmentModel.addElement(it) }
        copyAttachmentButton.isEnabled = attachmentList.selectedValue != null
    }

    private fun loadNotecard(item: InventoryItem) {
        reportStatus("Loading notecard \"${item.name}\"…")
        dialogScope.launch {
            val res = actionsSession.fetchNotecard(item)
            SwingUtilities.invokeLater {
                res.onSuccess { doc ->
                    bodyArea.text = doc.bodyText
                    editorState.body = doc.bodyText
                    setAttachments(doc.attachments)
                    val attCount = doc.attachments.size
                    reportStatus(
                        if (attCount > 0) "Loaded notecard ($attCount embedded attachment(s))."
                        else "Loaded notecard.",
                    )
                    refreshUiState()
                }.onFailure { e ->
                    reportStatus("Could not load notecard: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onCopySelectedAttachment() {
        val attachment = attachmentList.selectedValue ?: return
        val destFolderId: Uuid = when (mode) {
            is PcNotecardEditMode.Create -> mode.folderId
            is PcNotecardEditMode.Edit -> {
                val inv = actionsSession.inventory
                if (PcLibraryLogic.isLibraryFolder(inv, mode.item.parentId)) {
                    inv.rootId ?: mode.item.parentId
                } else {
                    mode.item.parentId
                }
            }
        }
        reportStatus("Copying \"${attachment.name}\" to inventory…")
        dialogScope.launch {
            val res = actionsSession.copyEmbeddedAttachment(attachment, destFolderId)
            SwingUtilities.invokeLater {
                res.onSuccess {
                    reportStatus("Copied \"${attachment.name}\" to inventory.")
                }.onFailure { e ->
                    reportStatus("Could not copy attachment: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onSave() {
        if (!canModify || !editorState.canSave) return
        editorState.saving = true
        refreshUiState()
        reportStatus(if (editorState.isCreate) "Creating notecard…" else "Saving notecard…")
        dialogScope.launch {
            val res = when (mode) {
                is PcNotecardEditMode.Create ->
                    actionsSession.createNotecard(mode.folderId, editorState.title, editorState.body)
                is PcNotecardEditMode.Edit ->
                    actionsSession.saveNotecard(mode.item, editorState.body)
            }
            SwingUtilities.invokeLater {
                editorState.saving = false
                res.onSuccess { newId ->
                    reportStatus("Saved notecard ($newId).")
                }.onFailure { e ->
                    reportStatus("Could not save notecard: ${e.message ?: e.javaClass.simpleName}")
                }
                refreshUiState()
            }
        }
    }

    private fun refreshUiState() {
        byteCountLabel.text = "${editorState.byteCount} UTF-8 bytes"
        saveButton.isEnabled = canModify && editorState.canSave
    }

    private fun reportStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }
}
