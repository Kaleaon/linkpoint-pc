package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupSessionParticipant
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Live group chat participant roster sidebar matching Android's `GroupRosterPanel`
 * (`ChatRichContent.kt:L742-L815`) with desktop-ergonomic `ALL` / `MODERATORS` / `MUTED`
 * filters and moderator-only right-click text & voice mute actions.
 *
 * Guardrails:
 * - Hides all moderator menu items when [isLocalModerator] returns `false`
 *   (no disabled probing, matching `VoiceModerationMenu.kt`).
 * - Blocks self-muting when right-clicking the local user's own row.
 * - Displays an honest inline status line when `ChatSessionRequest` is unavailable on OpenSim.
 */
class GroupRosterSidebar(
    private val selfIdProvider: () -> Uuid?,
    private val isLocalModeratorProvider: () -> Boolean,
    private val hasChatSessionCapProvider: () -> Boolean,
    private val onMuteParticipant: (
        participant: GroupSessionParticipant,
        muteText: Boolean,
        muteVoice: Boolean,
        onResult: (ok: Boolean, errorMessage: String?) -> Unit,
    ) -> Unit,
    private val onReportAbuse: ((GroupSessionParticipant) -> Unit)? = null,
) : JPanel(BorderLayout(4, 4)) {

    private var allParticipants: List<GroupSessionParticipant> = emptyList()
    private var activeFilter: PcGroupRosterFilter = PcGroupRosterFilter.ALL

    private val headerLabel = JLabel(PcStrings.desktop("Participants (0)"))
    private val searchField = JTextField(12)
    private val allToggle = JToggleButton(PcStrings.desktop("All"), true)
    private val modsToggle = JToggleButton(PcStrings.desktop("Moderators"), false)
    private val mutedToggle = JToggleButton(PcStrings.desktop("Muted"), false)
    private val listModel = DefaultListModel<GroupSessionParticipant>()
    private val participantList = JList(listModel)
    private val statusLabel = JLabel(PcStrings.desktop("Right-click a participant for options."))

    init {
        preferredSize = Dimension(240, 0)
        border = BorderFactory.createEmptyBorder(4, 4, 4, 4)

        headerLabel.font = headerLabel.font.deriveFont(Font.BOLD)

        val toggleGroup = ButtonGroup()
        toggleGroup.add(allToggle)
        toggleGroup.add(modsToggle)
        toggleGroup.add(mutedToggle)

        allToggle.addActionListener { setFilter(PcGroupRosterFilter.ALL) }
        modsToggle.addActionListener { setFilter(PcGroupRosterFilter.MODERATORS) }
        mutedToggle.addActionListener { setFilter(PcGroupRosterFilter.MUTED) }

        searchField.toolTipText = PcStrings.desktop("Filter participants by name")
        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = rebuildList()
            override fun removeUpdate(e: DocumentEvent) = rebuildList()
            override fun changedUpdate(e: DocumentEvent) = rebuildList()
        })

        val filterBar = JPanel(FlowLayout(FlowLayout.LEFT, 2, 2))
        filterBar.add(allToggle)
        filterBar.add(modsToggle)
        filterBar.add(mutedToggle)

        val topPanel = JPanel(BorderLayout(2, 2))
        topPanel.add(headerLabel, BorderLayout.NORTH)
        topPanel.add(searchField, BorderLayout.CENTER)
        topPanel.add(filterBar, BorderLayout.SOUTH)

        participantList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        participantList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val p = value as? GroupSessionParticipant
                if (p != null) {
                    text = PcGroupRosterLogic.formatParticipantRow(p, selfIdProvider())
                    if (!isSelected) {
                        foreground = when {
                            p.isTextMuted || p.isVoiceMuted -> Color(165, 42, 42)
                            p.isModerator -> Color(21, 101, 192)
                            else -> list.foreground
                        }
                    }
                }
                return c
            }
        }

        participantList.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = maybeShowPopup(e)
            override fun mouseReleased(e: MouseEvent) = maybeShowPopup(e)
        })

        statusLabel.font = statusLabel.font.deriveFont(statusLabel.font.size2D - 1f)

        add(topPanel, BorderLayout.NORTH)
        add(JScrollPane(participantList), BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)
    }

    fun setParticipants(participants: Collection<GroupSessionParticipant>) {
        allParticipants = participants.toList()
        rebuildList()
    }

    fun setStatusMessage(message: String) {
        statusLabel.text = message
    }

    private fun setFilter(filter: PcGroupRosterFilter) {
        activeFilter = filter
        rebuildList()
    }

    private fun rebuildList() {
        val selectedId = participantList.selectedValue?.agentId
        val filtered = PcGroupRosterLogic.filterParticipants(allParticipants, activeFilter, searchField.text)
        listModel.clear()
        var restoreIndex = -1
        filtered.forEachIndexed { idx, p ->
            listModel.addElement(p)
            if (p.agentId == selectedId) restoreIndex = idx
        }
        if (restoreIndex >= 0) participantList.selectedIndex = restoreIndex
        headerLabel.text = "${PcStrings.desktop("Participants")} (${filtered.size}/${allParticipants.size})"
    }

    private fun maybeShowPopup(e: MouseEvent) {
        if (!e.isPopupTrigger) return
        val idx = participantList.locationToIndex(e.point)
        if (idx < 0) return
        val bounds = participantList.getCellBounds(idx, idx) ?: return
        if (!bounds.contains(e.point)) return
        participantList.selectedIndex = idx
        val participant = listModel.getElementAt(idx) ?: return

        val selfId = selfIdProvider()
        val isMod = isLocalModeratorProvider()
        val modItems = PcGroupRosterLogic.buildModerationMenuItems(participant, selfId, isMod)

        val menu = JPopupMenu()
        var addedAny = false
        for (item in modItems) {
            when (item.kind) {
                PcGroupModerationMenuKind.HEADER -> {
                    val header = JMenuItem(item.label)
                    header.isEnabled = false
                    menu.add(header)
                    menu.addSeparator()
                    addedAny = true
                }
                else -> {
                    val mi = JMenuItem(PcStrings.desktop(item.label))
                    mi.addActionListener {
                        val capAvailable = hasChatSessionCapProvider()
                        if (!capAvailable) {
                            statusLabel.text = PcGroupRosterLogic.muteStatusLine(
                                participantName = participant.name,
                                muteText = item.nextTextMuted,
                                muteVoice = item.nextVoiceMuted,
                                ok = false,
                                capAvailable = false,
                            )
                            return@addActionListener
                        }
                        statusLabel.text = PcStrings.desktop("Updating moderation...")
                        onMuteParticipant(participant, item.nextTextMuted, item.nextVoiceMuted) { ok, err ->
                            statusLabel.text = PcGroupRosterLogic.muteStatusLine(
                                participantName = participant.name,
                                muteText = item.nextTextMuted,
                                muteVoice = item.nextVoiceMuted,
                                ok = ok,
                                capAvailable = true,
                                errorMessage = err,
                            )
                        }
                    }
                    menu.add(mi)
                    addedAny = true
                }
            }
        }

        val reportCb = onReportAbuse
        if (reportCb != null && (selfId == null || participant.agentId != selfId)) {
            if (addedAny) menu.addSeparator()
            val reportItem = JMenuItem(PcStrings.desktop("Report Abuse..."))
            reportItem.addActionListener { reportCb(participant) }
            menu.add(reportItem)
            addedAny = true
        }

        if (addedAny) {
            menu.show(participantList, e.x, e.y)
        }
    }
}
