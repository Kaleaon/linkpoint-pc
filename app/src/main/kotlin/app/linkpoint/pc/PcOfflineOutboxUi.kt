package app.linkpoint.pc

import app.linkpoint.base.Uuid
import java.awt.BorderLayout
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Window
import javax.swing.BorderFactory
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
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * Outbox tab panel mounted inside [PcOfflineCompanionHubPanel] (`PcOfflineHubTab.OUTBOX`).
 *
 * Enforces fail-closed DPAPI gating: when [PcOfflineOutboxStore.isAvailable] is false,
 * all write actions are disabled cleanly and a clear status banner explains why.
 */
class PcOfflineOutboxTabPanel(
    private val store: PcOfflineOutboxStore = PcOfflineOutboxStore.shared,
    private val onSyncApproved: ((accountScope: String, approvedIds: Set<String>, onDone: (PcOfflineOutboxSyncReport) -> Unit) -> Unit)? = null,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(0, 6)) {

    private var currentAccount: PcOfflineAccountKey? = null
    private var cachedOutfits: List<PcOfflineOutfit> = emptyList()
    private val itemsModel = DefaultListModel<PcOfflineOutboxItem>()
    private val itemsList = JList(itemsModel).apply {
        selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
    }
    private val bannerLabel = JLabel("")
    private val queueImButton = JButton(PcStrings.desktop("Queue IM Reply…"))
    private val queueNotecardButton = JButton(PcStrings.desktop("Queue Notecard…"))
    private val queueOutfitButton = JButton(PcStrings.desktop("Queue Outfit…"))
    private val syncButton = JButton(PcStrings.desktop("Approve & Sync Selected"))
    private val discardButton = JButton(PcStrings.desktop("Discard Selected"))

    init {
        border = BorderFactory.createEmptyBorder(4, 4, 4, 4)

        bannerLabel.font = bannerLabel.font.deriveFont(Font.PLAIN, 12f)
        add(bannerLabel, BorderLayout.NORTH)

        itemsList.setCellRenderer { list, value, _, isSelected, _ ->
            JLabel(formatItemRow(value)).apply {
                isOpaque = true
                background = if (isSelected) list.selectionBackground else list.background
                foreground = if (isSelected) list.selectionForeground else list.foreground
                border = BorderFactory.createEmptyBorder(3, 6, 3, 6)
            }
        }
        add(JScrollPane(itemsList), BorderLayout.CENTER)

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actions.add(queueImButton)
        actions.add(queueNotecardButton)
        actions.add(queueOutfitButton)
        actions.add(syncButton)
        actions.add(discardButton)
        add(actions, BorderLayout.SOUTH)

        queueImButton.addActionListener { openQueueImDialog() }
        queueNotecardButton.addActionListener { openQueueNotecardDialog() }
        queueOutfitButton.addActionListener { openQueueOutfitDialog() }
        discardButton.addActionListener { discardSelected() }
        syncButton.addActionListener { syncSelected() }

        refresh()
    }

    fun setAccount(account: PcOfflineAccountKey?, outfits: List<PcOfflineOutfit> = emptyList()) {
        currentAccount = account
        cachedOutfits = outfits
        refresh()
    }

    fun refresh() {
        itemsModel.clear()
        val account = currentAccount
        val writable = store.isAvailable && account != null
        queueImButton.isEnabled = writable
        queueNotecardButton.isEnabled = writable
        queueOutfitButton.isEnabled = writable
        discardButton.isEnabled = writable

        if (!store.isAvailable) {
            bannerLabel.text = PcStrings.desktop(
                "Offline outbox is disabled on this host because Windows DPAPI encryption is unavailable (fail-closed, no plaintext fallback).",
            )
            syncButton.isEnabled = false
            return
        }
        if (account == null) {
            bannerLabel.text = PcStrings.desktop("Select an account to view or queue encrypted offline actions.")
            syncButton.isEnabled = false
            return
        }

        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        val items = store.loadItems(scope)
        for (item in items) itemsModel.addElement(item)
        if (itemsModel.size() > 0) {
            itemsList.setSelectionInterval(0, itemsModel.size() - 1)
        }
        syncButton.isEnabled = onSyncApproved != null && items.isNotEmpty()
        bannerLabel.text = PcStrings.desktopFmt(
            "Encrypted DPAPI outbox for {0}: {1} queued item(s).",
            account.displayLabel(),
            items.size,
        )
    }

    private fun openQueueImDialog() {
        val account = currentAccount ?: return
        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        val peerIdField = JTextField(32)
        val peerNameField = JTextField(24)
        val bodyArea = JTextArea(4, 32).apply {
            lineWrap = true
            wrapStyleWord = true
        }
        val form = buildForm(
            listOf(
                PcStrings.desktop("Recipient UUID:") to peerIdField,
                PcStrings.desktop("Recipient Name:") to peerNameField,
                PcStrings.desktop("Message:") to JScrollPane(bodyArea),
            ),
        )
        val ok = JOptionPane.showConfirmDialog(
            this,
            form,
            PcStrings.desktop("Queue Offline IM Reply"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (ok != JOptionPane.OK_OPTION) return
        val peerUuid = runCatching { Uuid.parse(peerIdField.text.trim()) }.getOrNull()
        if (peerUuid == null) {
            onStatus(PcStrings.desktop("Invalid recipient UUID."))
            return
        }
        when (val res = store.enqueueImReply(scope, peerUuid, peerNameField.text, bodyArea.text)) {
            is PcOfflineOutboxResult.Ok -> {
                onStatus(PcStrings.desktop("Queued IM reply in encrypted outbox."))
                refresh()
            }
            is PcOfflineOutboxResult.Error -> {
                onStatus(res.detail ?: PcStrings.desktop("Could not queue IM reply."))
            }
        }
    }

    private fun openQueueNotecardDialog() {
        val account = currentAccount ?: return
        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        val titleField = JTextField(28)
        val descField = JTextField(28)
        val bodyArea = JTextArea(6, 32).apply {
            lineWrap = true
            wrapStyleWord = true
        }
        val form = buildForm(
            listOf(
                PcStrings.desktop("Notecard Title:") to titleField,
                PcStrings.desktop("Description:") to descField,
                PcStrings.desktop("Body:") to JScrollPane(bodyArea),
            ),
        )
        val ok = JOptionPane.showConfirmDialog(
            this,
            form,
            PcStrings.desktop("Queue Offline Notecard Draft"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (ok != JOptionPane.OK_OPTION) return
        when (val res = store.enqueueNotecardDraft(scope, titleField.text, descField.text, bodyArea.text)) {
            is PcOfflineOutboxResult.Ok -> {
                onStatus(PcStrings.desktop("Queued notecard draft in encrypted outbox."))
                refresh()
            }
            is PcOfflineOutboxResult.Error -> {
                onStatus(res.detail ?: PcStrings.desktop("Could not queue notecard draft."))
            }
        }
    }

    private fun openQueueOutfitDialog() {
        val account = currentAccount ?: return
        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        val folderOutfits = cachedOutfits.filter { it.folderId.isNotBlank() }
        val outfitCombo = JComboBox<String>().apply {
            for (o in folderOutfits) addItem(o.name)
        }
        val folderIdField = JTextField(folderOutfits.firstOrNull()?.folderId ?: "", 32)
        val titleField = JTextField(folderOutfits.firstOrNull()?.name ?: "", 24)
        val replaceBox = JCheckBox(PcStrings.desktop("Replace current outfit"), true)
        outfitCombo.addActionListener {
            val selected = folderOutfits.getOrNull(outfitCombo.selectedIndex)
            if (selected != null) {
                folderIdField.text = selected.folderId
                titleField.text = selected.name
            }
        }
        val rows = mutableListOf<Pair<String, javax.swing.JComponent>>()
        if (folderOutfits.isNotEmpty()) {
            rows += PcStrings.desktop("Cached Outfit:") to outfitCombo
        }
        rows += PcStrings.desktop("Outfit Folder UUID:") to folderIdField
        rows += PcStrings.desktop("Outfit Name:") to titleField
        rows += "" to replaceBox
        val form = buildForm(rows)
        val ok = JOptionPane.showConfirmDialog(
            this,
            form,
            PcStrings.desktop("Queue Deferred Outfit Equip"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (ok != JOptionPane.OK_OPTION) return
        val folderUuid = runCatching { Uuid.parse(folderIdField.text.trim()) }.getOrNull()
        if (folderUuid == null) {
            onStatus(PcStrings.desktop("Invalid outfit folder UUID."))
            return
        }
        when (val res = store.enqueueDeferredOutfitEquip(scope, folderUuid, titleField.text, replaceBox.isSelected)) {
            is PcOfflineOutboxResult.Ok -> {
                onStatus(PcStrings.desktop("Queued outfit equip in encrypted outbox."))
                refresh()
            }
            is PcOfflineOutboxResult.Error -> {
                onStatus(res.detail ?: PcStrings.desktop("Could not queue outfit equip."))
            }
        }
    }

    private fun discardSelected() {
        val account = currentAccount ?: return
        val selected = itemsList.selectedValuesList
        if (selected.isEmpty()) return
        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        for (item in selected) {
            store.removeItem(scope, item.id)
        }
        onStatus(PcStrings.desktopFmt("Discarded {0} outbox item(s).", selected.size))
        refresh()
    }

    private fun syncSelected() {
        val account = currentAccount ?: return
        val handler = onSyncApproved ?: return
        val selected = itemsList.selectedValuesList
        if (selected.isEmpty()) return
        val scope = PcOfflineOutboxStore.canonicalScope(account.gridKey, account.accountName)
        syncButton.isEnabled = false
        handler(scope, selected.map { it.id }.toSet()) { report ->
            SwingUtilities.invokeLater {
                onStatus(
                    PcStrings.desktopFmt(
                        "Outbox sync finished: {0} sent, {1} failed, {2} skipped.",
                        report.succeededCount,
                        report.failedCount,
                        report.skippedCount,
                    ),
                )
                refresh()
            }
        }
    }

    companion object {
        internal fun formatItemRow(item: PcOfflineOutboxItem?): String {
            if (item == null) return ""
            val statusTag = "[${item.status.name}]"
            val summary = when (val p = item.payload) {
                is PcOfflineOutboxPayload.QueuedImReply ->
                    "IM -> ${p.peerDisplayName}: ${p.messageBody.take(64)}"
                is PcOfflineOutboxPayload.OfflineNotecardDraft ->
                    "Notecard: ${p.title}"
                is PcOfflineOutboxPayload.DeferredOutfitEquip -> {
                    val mode = if (p.replace) "Replace" else "Add"
                    "Outfit ($mode): ${p.outfitTitle}"
                }
            }
            val err = item.lastError?.takeIf { it.isNotBlank() }?.let { " — Error: $it" } ?: ""
            return "$statusTag $summary$err"
        }

        private fun buildForm(rows: List<Pair<String, javax.swing.JComponent>>): JPanel {
            val panel = JPanel(GridBagLayout())
            for ((idx, pair) in rows.withIndex()) {
                val (label, comp) = pair
                val lc = GridBagConstraints().apply {
                    gridx = 0
                    gridy = idx
                    anchor = GridBagConstraints.NORTHWEST
                    insets = Insets(4, 4, 4, 8)
                }
                val rc = GridBagConstraints().apply {
                    gridx = 1
                    gridy = idx
                    fill = GridBagConstraints.HORIZONTAL
                    weightx = 1.0
                    insets = Insets(4, 4, 4, 4)
                }
                panel.add(JLabel(label), lc)
                panel.add(comp, rc)
            }
            return panel
        }
    }
}

/**
 * Post-disconnect review dialog allowing a resident who just lost connection to queue
 * follow-up IM replies, notecard drafts, or outfit equips in their encrypted outbox.
 */
object PcPostDisconnectOutboxDialog {
    fun show(
        owner: Window?,
        account: PcOfflineAccountKey,
        outfits: List<PcOfflineOutfit>,
        store: PcOfflineOutboxStore = PcOfflineOutboxStore.shared,
        onStatus: (String) -> Unit = {},
    ) {
        val dialog = JDialog(
            owner,
            PcStrings.desktop("Post-Disconnect Offline Outbox"),
            Dialog.ModalityType.APPLICATION_MODAL,
        )
        val panel = PcOfflineOutboxTabPanel(
            store = store,
            onSyncApproved = null,
            onStatus = onStatus,
        )
        panel.setAccount(account, outfits)
        val root = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
            preferredSize = Dimension(640, 400)
            add(
                JLabel(
                    PcStrings.desktop("Queue follow-up IMs, notecard drafts, or outfit changes to review and send when you reconnect."),
                ),
                BorderLayout.NORTH,
            )
            add(panel, BorderLayout.CENTER)
            val closeBtn = JButton(PcStrings.desktop("Close"))
            closeBtn.addActionListener { dialog.dispose() }
            val footer = JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(closeBtn) }
            add(footer, BorderLayout.SOUTH)
        }
        dialog.contentPane = root
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        PcTheme.applyTo(root)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }
}

/**
 * Reconnect approval dialog shown when a resident reconnects with pending encrypted outbox items
 * for the active account. Never flushes items automatically without explicit approval.
 */
object PcReconnectOutboxReviewDialog {
    fun show(
        owner: Window?,
        account: PcOfflineAccountKey,
        store: PcOfflineOutboxStore = PcOfflineOutboxStore.shared,
        onSyncApproved: (accountScope: String, approvedIds: Set<String>, onDone: (PcOfflineOutboxSyncReport) -> Unit) -> Unit,
        onStatus: (String) -> Unit = {},
    ) {
        val dialog = JDialog(
            owner,
            PcStrings.desktop("Review Queued Offline Actions"),
            Dialog.ModalityType.APPLICATION_MODAL,
        )
        val panel = PcOfflineOutboxTabPanel(
            store = store,
            onSyncApproved = onSyncApproved,
            onStatus = onStatus,
        )
        panel.setAccount(account)
        val root = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
            preferredSize = Dimension(660, 420)
            add(
                JLabel(
                    PcStrings.desktop("Select queued items to execute sequentially on this connected session, or discard them."),
                ),
                BorderLayout.NORTH,
            )
            add(panel, BorderLayout.CENTER)
            val closeBtn = JButton(PcStrings.desktop("Close"))
            closeBtn.addActionListener { dialog.dispose() }
            val footer = JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(closeBtn) }
            add(footer, BorderLayout.SOUTH)
        }
        dialog.contentPane = root
        dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        PcTheme.applyTo(root)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }
}
