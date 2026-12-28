package app.linkpoint.pc

import app.linkpoint.core.model.PendingOffer
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * Security confirmation modals for the Notification Center:
 * - Script debit / elevated permission caution modal (`0x0002` / `0x80000`),
 *   which ALWAYS presents even when Do Not Disturb is active.
 * - Web-link host confirmation modal before launching the default browser.
 */
object PcNotificationCenterDialogs {

    /**
     * Show the mandatory modal security warning for script debit / elevated
     * permission requests (`0x0002` / `0x80000`). Defaults to Deny.
     * Returns `true` iff the user explicitly chose Grant.
     */
    fun showScriptDebitCautionModal(
        parent: Component?,
        offer: PendingOffer.ScriptPermissions,
        ownerLabel: String = "",
    ): Boolean {
        val title = PcNotificationPolicy.permissionTitle(offer.questions)
        val body = PcNotificationPolicy.permissionBody(offer.questions)
        val labels = PcNotificationPolicy.permissionLabels(offer.questions).joinToString(", ")
        val objName = offer.fromName.ifBlank { "Scripted Object" }
        val owner = ownerLabel.ifBlank { offer.fromId.toString() }

        val panel = JPanel()
        panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
        panel.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)

        val warnHeading = JLabel(PcStrings.desktop(title)).apply {
            font = font.deriveFont(Font.BOLD, 14f)
            foreground = Color(0xB0, 0x00, 0x20)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        val details = JTextArea(
            "$body\n\nObject: $objName\nOwner: $owner\nPermissions: $labels",
            5,
            42,
        ).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            alignmentX = Component.LEFT_ALIGNMENT
        }
        panel.add(warnHeading)
        panel.add(JScrollPane(details))

        val denyLabel = PcStrings.desktop("Deny (Recommended)")
        val grantLabel = PcStrings.desktop("Grant Permission")
        val choice = JOptionPane.showOptionDialog(
            parent,
            panel,
            title,
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            arrayOf(denyLabel, grantLabel),
            denyLabel,
        )
        return choice == 1
    }

    /**
     * Validate [rawUrl] via [PcNotificationPolicy.validateLoadUrl] and require
     * explicit user confirmation of the destination host before browser launch.
     */
    fun confirmAndOpenWebLink(
        parent: Component?,
        rawUrl: String,
        senderName: String,
        onBlocked: (String) -> Unit = {},
        onOpened: (String) -> Unit = {},
        onLaunchFailed: () -> Unit = {},
    ): Boolean {
        when (val validation = PcNotificationPolicy.validateLoadUrl(rawUrl)) {
            is PcLoadUrlValidation.Invalid -> {
                onBlocked(validation.reason)
                JOptionPane.showMessageDialog(
                    parent,
                    PcStrings.desktopFmt("Blocked unsafe web link: {0}", validation.reason),
                    PcStrings.desktop("Blocked Web Link"),
                    JOptionPane.WARNING_MESSAGE,
                )
                return false
            }
            is PcLoadUrlValidation.Valid -> {
                val from = senderName.ifBlank { "Scripted Object" }
                val message = "Open external link in your browser?\n\n" +
                    "Destination host: ${validation.host}\n" +
                    "Full URL: ${validation.url}\n" +
                    "Sent by: $from"
                val openLabel = PcStrings.desktop("Open in Browser")
                val cancelLabel = PcStrings.base("common.cancel")
                val choice = JOptionPane.showOptionDialog(
                    parent,
                    message,
                    PcStrings.desktop("Confirm Web Link"),
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.QUESTION_MESSAGE,
                    null,
                    arrayOf(openLabel, cancelLabel),
                    cancelLabel,
                )
                if (choice != 0) return false
                val ok = openInBrowser(validation.url)
                if (ok) onOpened(validation.url) else onLaunchFailed()
                return ok
            }
        }
    }
}

/**
 * Swing Notification Center drawer/panel mounted in `SessionWindow`:
 * - Filter tabs: All, Actionable, Links, Alerts
 * - Unread count badge (`N` / `99+`)
 * - Persisted Do Not Disturb toggle
 * - Inspect, Mark Read, Mark All Read, Clear Read, Dismiss, and host-confirmed Open Link
 */
class PcNotificationCenterPanel(
    private val coordinator: PcNotificationCenterCoordinator,
    private val parentFrame: Component? = null,
    private val onStatus: (String) -> Unit = {},
    private val evacuationHost: PcRegionRestartEvacuationHost? = null,
) : JPanel(BorderLayout(0, 6)) {

    private var activeTab: PcNotificationFilterTab = PcNotificationFilterTab.ALL
    private var syncingDnd = false
    val restartCard: PcRegionRestartNotificationCard? = evacuationHost?.let { host ->
        PcRegionRestartNotificationCard(
            coordinator = coordinator,
            evacuationHost = host,
            onStatus = onStatus,
        )
    }

    private val headerBadgeLabel = JLabel(PcStrings.desktop("Notification Center")).apply {
        font = font.deriveFont(Font.BOLD, 13f)
    }
    private val dndCheckBox = JCheckBox(PcStrings.desktop("Do Not Disturb")).apply {
        toolTipText = PcStrings.desktop("Suppresses offer banners and non-caution prompts; L$ debit warnings still appear.")
    }

    private val allTabBtn = JToggleButton(PcStrings.desktop("All"), true)
    private val actionableTabBtn = JToggleButton(PcStrings.desktop("Actionable"))
    private val linksTabBtn = JToggleButton(PcStrings.desktop("Links"))
    private val alertsTabBtn = JToggleButton(PcStrings.desktop("Alerts"))

    private val listModel = DefaultListModel<PcNotificationRecord>()
    private val recordList = JList(listModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val detailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }

    private val markAllReadBtn = JButton(PcStrings.desktop("Mark All Read"))
    private val clearReadBtn = JButton(PcStrings.desktop("Clear Read"))
    private val dismissBtn = JButton(PcStrings.desktop("Dismiss"))
    private val openLinkBtn = JButton(PcStrings.desktop("Open Link"))

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
        .withZone(ZoneId.systemDefault())

    private val listener: () -> Unit = {
        if (SwingUtilities.isEventDispatchThread()) {
            refreshView()
        } else {
            SwingUtilities.invokeLater { refreshView() }
        }
    }

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(BorderLayout(6, 4))
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 2))
        titleRow.add(headerBadgeLabel)
        titleRow.add(dndCheckBox)
        topBar.add(titleRow, BorderLayout.NORTH)

        val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val group = ButtonGroup()
        val tabButtons = listOf(
            allTabBtn to PcNotificationFilterTab.ALL,
            actionableTabBtn to PcNotificationFilterTab.ACTIONABLE,
            linksTabBtn to PcNotificationFilterTab.LINKS,
            alertsTabBtn to PcNotificationFilterTab.ALERTS,
        )
        for ((btn, tab) in tabButtons) {
            group.add(btn)
            filterRow.add(btn)
            btn.addActionListener {
                activeTab = tab
                refreshView()
            }
        }
        topBar.add(filterRow, BorderLayout.CENTER)
        restartCard?.let { card ->
            topBar.add(card, BorderLayout.SOUTH)
        }
        add(topBar, BorderLayout.NORTH)

        recordList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PcNotificationRecord)?.let { rec ->
                    val tag = when (rec.status) {
                        PcNotificationStatus.UNREAD -> "[NEW]"
                        PcNotificationStatus.READ -> "[READ]"
                        PcNotificationStatus.RESOLVED -> "[DONE]"
                        PcNotificationStatus.DISMISSED -> "[DISMISSED]"
                        PcNotificationStatus.EXPIRED -> "[EXPIRED]"
                    }
                    val caution = if (rec.requiresCaution) " [CAUTION]" else ""
                    val sub = if (rec.subtitle.isNotBlank()) " — ${rec.subtitle}" else ""
                    text = "$tag$caution ${rec.title}$sub"
                    if (!isSelected && rec.requiresCaution && rec.isActive) {
                        foreground = Color(0xB0, 0x00, 0x20)
                    }
                }
                return c
            }
        }
        recordList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val selected = recordList.selectedValue
            if (selected != null && selected.status == PcNotificationStatus.UNREAD) {
                coordinator.markRead(selected.id)
            }
            updateDetailPane()
        }

        val split = JSplitPane(
            JSplitPane.HORIZONTAL_SPLIT,
            JScrollPane(recordList),
            JScrollPane(detailArea),
        )
        split.dividerLocation = 290
        add(split, BorderLayout.CENTER)

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actions.add(openLinkBtn)
        actions.add(dismissBtn)
        actions.add(markAllReadBtn)
        actions.add(clearReadBtn)
        add(actions, BorderLayout.SOUTH)

        dndCheckBox.addActionListener {
            if (syncingDnd) return@addActionListener
            coordinator.setDoNotDisturb(dndCheckBox.isSelected)
            onStatus(
                if (dndCheckBox.isSelected) {
                    PcStrings.desktop("Do Not Disturb enabled (script L$ debit warnings still appear).")
                } else {
                    PcStrings.desktop("Do Not Disturb disabled.")
                },
            )
        }
        markAllReadBtn.addActionListener {
            coordinator.markAllRead()
            onStatus(PcStrings.desktop("All notifications marked read."))
        }
        clearReadBtn.addActionListener {
            coordinator.clearRead()
            onStatus(PcStrings.desktop("Cleared read and resolved notifications."))
        }
        dismissBtn.addActionListener {
            val rec = recordList.selectedValue ?: return@addActionListener
            coordinator.dismiss(rec.id)
            onStatus(PcStrings.desktop("Notification dismissed."))
        }
        openLinkBtn.addActionListener {
            val rec = recordList.selectedValue ?: return@addActionListener
            val rawUrl = rec.url ?: return@addActionListener
            val opened = PcNotificationCenterDialogs.confirmAndOpenWebLink(
                parent = parentFrame ?: this,
                rawUrl = rawUrl,
                senderName = rec.senderName ?: rec.subtitle,
                onBlocked = { reason -> onStatus("Blocked link: $reason") },
                onOpened = { url -> onStatus("Opened $url") },
            )
            if (opened) {
                coordinator.markWebLinkOpened(rec.id)
            }
        }

        coordinator.addListener(listener)
        refreshView()
    }

    fun stop() {
        restartCard?.stop()
        coordinator.removeListener(listener)
    }

    fun refreshView() {
        val selectedId = recordList.selectedValue?.id
        val allItems = coordinator.items
        val unread = coordinator.unreadCount
        val badge = PcNotificationPolicy.badgeLabel(unread)
        headerBadgeLabel.text = if (badge != null) {
            PcStrings.desktopFmt("Notification Center ({0} unread)", badge)
        } else {
            PcStrings.desktop("Notification Center")
        }

        syncingDnd = true
        dndCheckBox.isSelected = coordinator.doNotDisturb
        syncingDnd = false

        val filtered = PcNotificationPolicy.filtered(allItems, activeTab)
        listModel.clear()
        for (item in filtered) listModel.addElement(item)
        if (selectedId != null) {
            val idx = (0 until listModel.size()).firstOrNull { listModel.getElementAt(it).id == selectedId }
            if (idx != null) recordList.selectedIndex = idx
        }
        updateDetailPane()
    }

    private fun updateDetailPane() {
        val rec = recordList.selectedValue
        if (rec == null) {
            detailArea.text = PcStrings.desktop(
                "Select a notification to inspect its details, host verification, or resolution history.",
            )
            dismissBtn.isEnabled = false
            openLinkBtn.isEnabled = false
            return
        }
        val ts = if (rec.timestampMs > 0L) timeFormatter.format(Instant.ofEpochMilli(rec.timestampMs)) else "—"
        detailArea.text = buildString {
            appendLine(rec.title)
            if (rec.subtitle.isNotBlank()) appendLine("From: ${rec.subtitle}")
            appendLine("Category: ${rec.category.name} · Kind: ${rec.kind.name} · Status: ${rec.status.name}")
            appendLine("Time: $ts")
            if (rec.requiresCaution) appendLine("SECURITY CAUTION: Script debit / elevated permission")
            if (rec.url != null) {
                appendLine("URL: ${rec.url}")
                appendLine("Verified host: ${rec.host ?: "Blocked / invalid"}")
            }
            if (rec.resolutionSummary != null) {
                appendLine("Resolution: ${rec.resolutionSummary}")
            }
            appendLine()
            append(rec.body)
        }
        detailArea.caretPosition = 0
        dismissBtn.isEnabled = rec.isActive
        openLinkBtn.isEnabled = rec.kind == PcNotificationKind.WEB_LINK &&
            rec.url != null &&
            rec.host != null
    }
}
