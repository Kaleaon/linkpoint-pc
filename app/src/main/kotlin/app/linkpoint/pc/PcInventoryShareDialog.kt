package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.InventoryItem
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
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
import javax.swing.JScrollPane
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
 * Swing Inventory Share Picker dialog (matching Android's
 * `InventorySharePickerSheet.kt` PR #1178):
 * - Opens from Inventory (pre-selected item -> choose recipient), OR from
 *   IM, Friends, or Profile (pre-selected recipient -> search/choose item).
 * - Enforces [PcShareValidator]: blocks non-transferable, link, trashed,
 *   and self/invalid-recipient shares with clear reasons.
 * - Requires explicit confirmation before sharing No-Copy items.
 */
class PcInventoryShareDialog(
    owner: Window?,
    private val shareSession: PcShareSession,
    private val preselectedItem: InventoryItem? = null,
    private val preselectedRecipientId: Uuid? = null,
    private val preselectedRecipientLabel: String? = null,
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, "Share Inventory Item", ModalityType.APPLICATION_MODAL) {

    private data class RecipientChoice(val id: Uuid, val label: String) {
        override fun toString(): String = label
    }

    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val recipientCombo = JComboBox<RecipientChoice>()
    private val recipientUuidField = JTextField(28)
    private val searchField = JTextField(24)
    private val onlyTransferableCheck = JCheckBox(PcStrings.desktop("Transferable only"), true)
    private val itemModel = DefaultListModel<InventoryItem>()
    private val itemList = JList(itemModel)
    private val validationLabel = PcAccessibleControls.accessibleStatusLabel(" ")
    private val shareButton = JButton(PcStrings.desktop("Share Item"))
    private val closeButton = JButton(PcStrings.base("common.close"))

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(560, 440)

        val north = JPanel(BorderLayout(6, 6))
        north.border = BorderFactory.createEmptyBorder(8, 10, 4, 10)

        val recipientRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        recipientRow.add(JLabel(PcStrings.desktop("Recipient:")))
        val friends = shareSession.friends()
        if (preselectedRecipientId != null) {
            val label = preselectedRecipientLabel?.takeIf { it.isNotBlank() }
                ?: friends.firstOrNull { it.id == preselectedRecipientId }?.name
                ?: preselectedRecipientId.toString()
            recipientCombo.addItem(RecipientChoice(preselectedRecipientId, label))
            recipientUuidField.text = preselectedRecipientId.toString()
        }
        for (f in friends) {
            if (f.id != preselectedRecipientId) {
                val label = f.name?.takeIf { it.isNotBlank() } ?: f.id.toString()
                recipientCombo.addItem(RecipientChoice(f.id, label))
            }
        }
        recipientRow.add(recipientCombo)
        recipientRow.add(JLabel(PcStrings.desktop("or UUID:")))
        recipientRow.add(recipientUuidField)
        north.add(recipientRow, BorderLayout.NORTH)

        val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        filterRow.add(JLabel(PcStrings.desktop("Search item / creator / UUID:")))
        filterRow.add(searchField)
        filterRow.add(onlyTransferableCheck)
        if (preselectedItem != null) {
            filterRow.isVisible = false
        }
        north.add(filterRow, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)

        itemList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        itemList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryItem)?.let { text = inventoryItemLine(it) }
                return c
            }
        }
        val center = JPanel(BorderLayout(4, 4))
        center.border = BorderFactory.createEmptyBorder(0, 10, 0, 10)
        if (preselectedItem != null) {
            center.add(SwingSafeText.plainLabel("Selected item: ${inventoryItemLine(preselectedItem)}"), BorderLayout.NORTH)
            itemModel.addElement(preselectedItem)
            itemList.selectedIndex = 0
        }
        center.add(JScrollPane(itemList), BorderLayout.CENTER)
        add(center, BorderLayout.CENTER)

        val south = JPanel(BorderLayout(6, 4))
        south.border = BorderFactory.createEmptyBorder(4, 10, 8, 10)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        buttons.add(shareButton)
        buttons.add(closeButton)
        south.add(validationLabel, BorderLayout.CENTER)
        south.add(buttons, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        recipientCombo.addActionListener {
            val chosen = recipientCombo.selectedItem as? RecipientChoice
            if (chosen != null) recipientUuidField.text = chosen.id.toString()
            refreshValidation()
        }
        recipientUuidField.onDocumentChange { refreshValidation() }
        searchField.onDocumentChange { rebuildItems() }
        onlyTransferableCheck.addActionListener { rebuildItems() }
        itemList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) refreshValidation()
        }
        shareButton.addActionListener { onShare() }
        closeButton.addActionListener { dispose() }

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                dialogScope.cancel()
            }
        })

        if (preselectedItem == null) {
            rebuildItems()
        }
        if (recipientUuidField.text.isBlank() && recipientCombo.itemCount > 0) {
            (recipientCombo.getItemAt(0) as? RecipientChoice)?.let {
                recipientUuidField.text = it.id.toString()
            }
        }
        refreshValidation()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun selectedItem(): InventoryItem? = preselectedItem ?: itemList.selectedValue

    private fun selectedRecipientId(): Uuid? {
        val raw = recipientUuidField.text.trim()
        if (raw.isNotEmpty()) {
            return runCatching { Uuid.parse(raw) }.getOrNull()
        }
        return (recipientCombo.selectedItem as? RecipientChoice)?.id
    }

    private fun rebuildItems() {
        val allItems = shareSession.inventory.items.values.flatten()
        val filtered = PcShareValidator.filterShareableItems(
            items = allItems,
            query = searchField.text,
            onlyTransferable = onlyTransferableCheck.isSelected,
        )
        itemModel.clear()
        filtered.forEach { itemModel.addElement(it) }
        if (filtered.isNotEmpty() && itemList.selectedIndex < 0) {
            itemList.selectedIndex = 0
        }
        refreshValidation()
    }

    private fun refreshValidation() {
        val item = selectedItem()
        if (item == null) {
            validationLabel.text = "Pick an inventory item to share."
            shareButton.isEnabled = false
            return
        }
        val recipient = selectedRecipientId()
        when (val v = PcShareValidator.validateShareItem(item, recipient, shareSession.selfId, shareSession.inventory)) {
            is PcShareValidation.Blocked -> {
                validationLabel.text = v.reason
                shareButton.isEnabled = false
            }
            is PcShareValidation.Allowed -> {
                validationLabel.text = if (v.requiresNoCopyConfirmation) {
                    "Warning: No-Copy item — sharing will remove it from your inventory (confirmation required)."
                } else {
                    "Ready to share \"${item.name}\"."
                }
                shareButton.isEnabled = true
            }
        }
    }

    private fun onShare() {
        val item = selectedItem() ?: return
        val recipient = selectedRecipientId() ?: return
        val validation = PcShareValidator.validateShareItem(item, recipient, shareSession.selfId, shareSession.inventory)
        when (validation) {
            is PcShareValidation.Blocked -> {
                validationLabel.text = validation.reason
                return
            }
            is PcShareValidation.Allowed -> {
                if (validation.requiresNoCopyConfirmation) {
                    val go = JOptionPane.showConfirmDialog(
                        this,
                        "\"${item.name}\" is No-Copy.\nSharing it will permanently remove it from your inventory.\n\nContinue?",
                        "Confirm No-Copy Share",
                        JOptionPane.YES_NO_OPTION,
                        JOptionPane.WARNING_MESSAGE,
                    )
                    if (go != JOptionPane.YES_OPTION) return
                }
            }
        }
        shareButton.isEnabled = false
        validationLabel.text = "Sharing \"${item.name}\"…"
        dialogScope.launch {
            val res = shareSession.giveInventory(item, recipient)
            SwingUtilities.invokeLater {
                shareButton.isEnabled = true
                res.onSuccess {
                    val msg = "Shared \"${item.name}\" with $recipient."
                    validationLabel.text = msg
                    onStatus(msg)
                    dispose()
                }.onFailure { e ->
                    val msg = "Could not share item: ${e.message ?: e.javaClass.simpleName}"
                    validationLabel.text = msg
                    onStatus(msg)
                }
            }
        }
    }
}
