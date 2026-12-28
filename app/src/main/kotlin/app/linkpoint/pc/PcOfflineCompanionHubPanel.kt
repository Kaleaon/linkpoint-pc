package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel

/**
 * Strictly read-only Swing Offline Companion Hub panel:
 * - Account & Grid selector scoped to saved accounts with strict isolation.
 * - Three read-only tabs: Chat Logs (`PcChatLogStore`), Landmarks, and Outfits.
 * - `Connect & Teleport` action hands off the selected account, grid, and
 *   optional landmark destination back to `LoginWindow`.
 */
class PcOfflineCompanionHubPanel(
    private val repository: PcOfflineCompanionRepository = PcOfflineCompanionRepository(),
    private val configProvider: () -> AppConfig = { AppConfig.load() },
    private val onConnectAndTeleport: ((PcOfflineConnectHandoffRequest) -> Unit)? = null,
    private val onStatus: (String) -> Unit = {},
    private val outboxStore: PcOfflineOutboxStore = PcOfflineOutboxStore.shared,
    private val onSyncOutbox: ((accountScope: String, approvedIds: Set<String>, onDone: (PcOfflineOutboxSyncReport) -> Unit) -> Unit)? = null,
) : JPanel(BorderLayout(0, 6)) {

    private var accounts: List<PcOfflineAccountKey> = emptyList()
    private var currentSnapshot: PcOfflineAccountSnapshot? = null
    private var syncingAccounts = false

    private val accountCombo = JComboBox<String>()
    private val refreshButton = JButton(PcStrings.desktop("Refresh"))
    private val connectTeleportButton = JButton(PcStrings.desktop("Connect & Teleport"))
    private val summaryLabel = JLabel(PcStrings.desktop("Read-only offline cache — scoped per account and grid."))

    // Chat Logs tab
    private val chatSearchField = JTextField(18)
    private val chatChannelCombo = JComboBox<String>()
    private val chatLogArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    // Landmarks tab
    private val landmarksModel = DefaultListModel<PcOfflineLandmark>()
    private val landmarksList = JList(landmarksModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val landmarkDetailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    // Outfits tab
    private val outfitsModel = DefaultListModel<PcOfflineOutfit>()
    private val outfitsList = JList(outfitsModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val outfitDetailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    // Outbox tab
    private val outboxTabPanel = PcOfflineOutboxTabPanel(
        store = outboxStore,
        onSyncApproved = onSyncOutbox,
        onStatus = onStatus,
    )

    private val tabs = JTabbedPane()

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        preferredSize = Dimension(720, 460)

        val header = JPanel(BorderLayout(6, 4))
        val titleLabel = JLabel(PcStrings.desktop("Offline Companion Hub")).apply {
            font = font.deriveFont(Font.BOLD, 14f)
        }
        val selectorRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        selectorRow.add(JLabel(PcStrings.desktop("Account:")))
        selectorRow.add(accountCombo)
        selectorRow.add(refreshButton)
        selectorRow.add(connectTeleportButton)

        header.add(titleLabel, BorderLayout.NORTH)
        header.add(selectorRow, BorderLayout.CENTER)
        header.add(summaryLabel, BorderLayout.SOUTH)
        add(header, BorderLayout.NORTH)

        // Tab 1: Chat Logs
        val chatTab = JPanel(BorderLayout(0, 4))
        val chatFilterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        chatFilterRow.add(JLabel(PcStrings.desktop("Search:")))
        chatFilterRow.add(chatSearchField)
        chatFilterRow.add(JLabel(PcStrings.desktop("Channel:")))
        chatFilterRow.add(chatChannelCombo)
        chatTab.add(chatFilterRow, BorderLayout.NORTH)
        chatTab.add(JScrollPane(chatLogArea), BorderLayout.CENTER)
        tabs.addTab(PcStrings.desktop("Chat Logs"), chatTab)

        // Tab 2: Landmarks
        val landmarksTab = JPanel(BorderLayout(6, 0))
        landmarksList.setCellRenderer { list, value, _, isSelected, _ ->
            JLabel(
                if (value != null) {
                    val dest = value.toStartDestination()
                    if (dest.isNotBlank() && dest != value.name) "${value.name} — $dest" else value.name
                } else {
                    ""
                },
            ).apply {
                isOpaque = true
                background = if (isSelected) list.selectionBackground else list.background
                foreground = if (isSelected) list.selectionForeground else list.foreground
                border = BorderFactory.createEmptyBorder(2, 6, 2, 6)
            }
        }
        landmarksList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            updateLandmarkDetail()
        }
        val lmLeft = JScrollPane(landmarksList).apply { preferredSize = Dimension(280, 300) }
        landmarksTab.add(lmLeft, BorderLayout.WEST)
        landmarksTab.add(JScrollPane(landmarkDetailArea), BorderLayout.CENTER)
        tabs.addTab(PcStrings.desktop("Landmarks"), landmarksTab)

        // Tab 3: Outfits
        val outfitsTab = JPanel(BorderLayout(6, 0))
        outfitsList.setCellRenderer { list, value, _, isSelected, _ ->
            JLabel(
                if (value != null) {
                    val tag = if (value.isCurrentWorn) "[Worn] " else ""
                    "$tag${value.name} (${value.wearableNames.size} items)"
                } else {
                    ""
                },
            ).apply {
                isOpaque = true
                background = if (isSelected) list.selectionBackground else list.background
                foreground = if (isSelected) list.selectionForeground else list.foreground
                border = BorderFactory.createEmptyBorder(2, 6, 2, 6)
            }
        }
        outfitsList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            updateOutfitDetail()
        }
        val outLeft = JScrollPane(outfitsList).apply { preferredSize = Dimension(280, 300) }
        outfitsTab.add(outLeft, BorderLayout.WEST)
        outfitsTab.add(JScrollPane(outfitDetailArea), BorderLayout.CENTER)
        tabs.addTab(PcStrings.desktop("Outfits"), outfitsTab)
        tabs.addTab(PcStrings.desktop("Outbox"), outboxTabPanel)

        add(tabs, BorderLayout.CENTER)

        accountCombo.addActionListener {
            if (!syncingAccounts) loadSelectedAccount()
        }
        refreshButton.addActionListener { refreshAccounts() }
        chatSearchField.addActionListener { renderChatLogs() }
        chatChannelCombo.addActionListener { renderChatLogs() }
        connectTeleportButton.isEnabled = onConnectAndTeleport != null
        connectTeleportButton.addActionListener { triggerConnectAndTeleport() }

        refreshAccounts()
    }

    fun refreshAccounts(preselectGridKey: String? = null, preselectAccount: String? = null) {
        val cfg = configProvider()
        accounts = repository.listAccounts(cfg)
        syncingAccounts = true
        accountCombo.removeAllItems()
        for (acc in accounts) {
            accountCombo.addItem(acc.displayLabel())
        }
        if (accounts.isEmpty()) {
            accountCombo.addItem(PcStrings.desktop("No saved accounts yet"))
        } else if (preselectGridKey != null && preselectAccount != null) {
            val idx = accounts.indexOfFirst {
                it.gridKey.equals(preselectGridKey, ignoreCase = true) &&
                    it.accountName.equals(preselectAccount, ignoreCase = true)
            }
            if (idx >= 0) accountCombo.selectedIndex = idx
        }
        syncingAccounts = false
        loadSelectedAccount()
    }

    private fun loadSelectedAccount() {
        val idx = accountCombo.selectedIndex
        val account = accounts.getOrNull(idx)
        if (account == null) {
            currentSnapshot = null
            summaryLabel.text = PcStrings.desktop("Log in once or save a profile to populate offline snapshots.")
            chatLogArea.text = ""
            landmarksModel.clear()
            outfitsModel.clear()
            outboxTabPanel.setAccount(null)
            connectTeleportButton.isEnabled = false
            return
        }
        val snap = repository.loadSnapshot(account)
        currentSnapshot = snap
        summaryLabel.text = PcStrings.desktopFmt(
            "Read-only cache for {0}: {1} chat lines, {2} landmarks, {3} outfits.",
            account.displayLabel(),
            snap.chatLogs.size,
            snap.landmarks.size,
            snap.outfits.size,
        )
        connectTeleportButton.isEnabled = onConnectAndTeleport != null

        // Populate chat channels
        val channels = PcChatLogStore.channels(snap.chatLogs)
        chatChannelCombo.removeAllItems()
        for ((_, label) in channels) chatChannelCombo.addItem(label)
        renderChatLogs()

        // Populate landmarks
        landmarksModel.clear()
        for (lm in snap.landmarks) landmarksModel.addElement(lm)
        if (landmarksModel.size() > 0) landmarksList.selectedIndex = 0
        updateLandmarkDetail()

        // Populate outfits
        outfitsModel.clear()
        for (o in snap.outfits) outfitsModel.addElement(o)
        if (outfitsModel.size() > 0) outfitsList.selectedIndex = 0
        updateOutfitDetail()

        // Sync Outbox tab with selected account
        outboxTabPanel.setAccount(account, snap.outfits)
    }

    private fun renderChatLogs() {
        val snap = currentSnapshot ?: return
        val channels = PcChatLogStore.channels(snap.chatLogs)
        val chIdx = chatChannelCombo.selectedIndex.coerceAtLeast(0)
        val chKey = channels.getOrNull(chIdx)?.first ?: PcChatLogStore.CHANNEL_ALL
        val filtered = PcChatLogStore.filter(snap.chatLogs, chatSearchField.text, chKey)
        chatLogArea.text = if (filtered.isEmpty()) {
            PcStrings.desktop("No cached chat log entries match this filter.")
        } else {
            filtered.asReversed().joinToString("\n") { PcChatLogStore.formatLogLine(it) }
        }
        chatLogArea.caretPosition = 0
    }

    private fun updateLandmarkDetail() {
        val lm = landmarksList.selectedValue
        landmarkDetailArea.text = if (lm == null) {
            PcStrings.desktop("No cached landmarks for this account yet.")
        } else {
            buildString {
                appendLine(lm.name)
                appendLine("Destination: ${lm.toStartDestination().ifBlank { "—" }}")
                if (lm.description.isNotBlank()) {
                    appendLine()
                    appendLine(lm.description)
                }
                appendLine()
                append("Read-only offline snapshot. Use Connect & Teleport to log in directly here.")
            }
        }
        landmarkDetailArea.caretPosition = 0
    }

    private fun updateOutfitDetail() {
        val outfit = outfitsList.selectedValue
        outfitDetailArea.text = if (outfit == null) {
            PcStrings.desktop("No cached outfits for this account yet.")
        } else {
            buildString {
                appendLine(outfit.name)
                if (outfit.isCurrentWorn) appendLine("Status: Last worn outfit snapshot")
                appendLine("Items (${outfit.wearableNames.size}):")
                for (item in outfit.wearableNames) appendLine("  • $item")
            }
        }
        outfitDetailArea.caretPosition = 0
    }

    private fun triggerConnectAndTeleport() {
        val snap = currentSnapshot ?: return
        val handler = onConnectAndTeleport ?: return
        val selectedLm = landmarksList.selectedValue
        val dest = selectedLm?.toStartDestination()?.ifBlank { null }
        val req = PcOfflineConnectHandoffRequest(
            gridKey = snap.account.gridKey,
            accountName = snap.account.accountName,
            destination = dest,
        )
        onStatus(PcStrings.desktopFmt("Preparing Connect & Teleport for {0}…", snap.account.accountName))
        handler(req)
    }

    companion object {
        fun showDialog(
            owner: Window?,
            configProvider: () -> AppConfig = { AppConfig.load() },
            onConnectAndTeleport: (PcOfflineConnectHandoffRequest) -> Unit,
        ) {
            val dialog = JDialog(owner, PcStrings.desktop("Offline Companion Hub"), java.awt.Dialog.ModalityType.APPLICATION_MODAL)
            val panel = PcOfflineCompanionHubPanel(
                configProvider = configProvider,
                onConnectAndTeleport = { req ->
                    dialog.dispose()
                    onConnectAndTeleport(req)
                },
            )
            dialog.contentPane = panel
            dialog.pack()
            dialog.setLocationRelativeTo(owner)
            dialog.isVisible = true
        }
    }
}
