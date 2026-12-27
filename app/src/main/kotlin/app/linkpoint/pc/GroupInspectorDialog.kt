package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.model.GroupRole
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel

/**
 * Snapshot of all group data rendered inside [GroupInspectorDialog].
 * Immutable so Swing EDT updates are simple and offline previews/tests can construct fixtures directly.
 */
data class GroupInspectorSnapshot(
    val group: GroupInfo,
    val profile: GroupProfile? = null,
    val roles: List<GroupRole> = emptyList(),
    val members: List<GroupMember> = emptyList(),
    val roleMembers: Map<Uuid, Set<Uuid>> = emptyMap(),
    val noticeEntries: List<GroupNoticeSummary> = emptyList(),
    val noticesById: Map<Uuid, GroupNotice> = emptyMap(),
    val banList: GroupBanListState? = null,
    val parcels: GroupParcelsState? = null,
    val accounting: GroupAccountingState? = null,
    val resolveName: (Uuid) -> String = { it.toString() },
)

/** Callbacks invoked by [GroupInspectorDialog] to dispatch commands to `ViewerSession`. */
interface GroupInspectorHost {
    fun onRefreshAll(groupId: Uuid)
    fun onSaveGroupInfo(
        groupId: Uuid,
        charter: String,
        showInList: Boolean,
        insigniaId: Uuid,
        membershipFee: Int,
        openEnrollment: Boolean,
        allowPublish: Boolean,
        maturePublish: Boolean,
    )
    fun onActivateGroup(groupId: Uuid)
    fun onLeaveGroup(groupId: Uuid)
    fun onComposeNotice(groupId: Uuid)
    fun onRequestNoticeDetail(groupId: Uuid, noticeId: Uuid)
    fun onInviteMember(groupId: Uuid, targetAgentId: Uuid, roleId: Uuid)
    fun onApplyMemberRoleChanges(groupId: Uuid, memberId: Uuid, addedRoleIds: List<Uuid>, removedRoleIds: List<Uuid>)
    fun onEjectMember(groupId: Uuid, memberId: Uuid)
    fun onSaveRole(groupId: Uuid, action: GroupRoleUpdateAction)
    fun onDeleteRole(groupId: Uuid, roleId: Uuid)
    fun onRefreshBanList(groupId: Uuid)
    fun onBanResidents(groupId: Uuid, agentIds: List<Uuid>)
    fun onUnbanResidents(groupId: Uuid, agentIds: List<Uuid>)
    fun onRefreshParcels(groupId: Uuid)
    fun onTeleportToParcel(parcel: GroupParcelInfo)
    fun onSetContribution(groupId: Uuid, amountSqm: Int)
    fun onRefreshAccounting(groupId: Uuid, intervalDays: Int, currentInterval: Int)
    fun onReportAbuse(target: PcAbuseReportTarget)
}

/**
 * Six-tab desktop Swing Group Inspector covering:
 * 1. Overview (charter, enrollment, fee, publish flags)
 * 2. Notices (search, sort, attachments-only filter, detail view, compose with attachment)
 * 3. Members (sortable table, right-click role assignment, eject, ban, report abuse)
 * 4. Roles (sortable table + editor across all 12 GroupPowers abilities, Everyone/Owners protected)
 * 5. Bans (GroupBanList capability table with OpenSim missing-capability status banner)
 * 6. Land & L$ (tier contribution, parcel table with teleport, GP_ACCOUNTING_ACCOUNTABLE-gated Planning/Details/Sales)
 */
class GroupInspectorDialog(
    owner: Frame?,
    initialSnapshot: GroupInspectorSnapshot,
    private val host: GroupInspectorHost,
) : JDialog(owner, "${PcStrings.desktop("Group Inspector")} — ${initialSnapshot.group.name}", false) {

    private var snapshot: GroupInspectorSnapshot = initialSnapshot
    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

    private val tabs = JTabbedPane()
    private val statusLabel = JLabel(PcStrings.desktop("Ready."))

    // ---- Overview widgets ----
    private val overviewTitleLabel = JLabel()
    private val overviewMetaLabel = JLabel()
    private val charterArea = JTextArea(6, 44)
    private val openEnrollmentBox = JCheckBox(PcStrings.desktop("Open enrollment (anyone can join)"))
    private val showInListBox = JCheckBox(PcStrings.desktop("Show group in search"))
    private val allowPublishBox = JCheckBox(PcStrings.desktop("Allow publishing on web"))
    private val maturePublishBox = JCheckBox(PcStrings.desktop("Mature content"))
    private val feeSpinner = JSpinner(SpinnerNumberModel(0, 0, 1_000_000, 10))
    private val saveOverviewBtn = JButton(PcStrings.desktop("Save Changes"))

    // ---- Notices widgets ----
    private val noticeSearchField = JTextField(16)
    private val noticeSortCombo = JComboBox(PcGroupNoticeSortMode.entries.toTypedArray())
    private val noticeAttachmentsOnlyBox = JCheckBox(PcStrings.desktop("Attachments only"))
    private val noticesTableModel = NoticesTableModel()
    private val noticesTable = JTable(noticesTableModel)
    private val noticeDetailArea = JTextArea(8, 40)
    private var filteredNotices: List<GroupNoticeSummary> = emptyList()

    // ---- Members widgets ----
    private val memberSearchField = JTextField(18)
    private val membersTableModel = MembersTableModel()
    private val membersTable = JTable(membersTableModel)
    private var filteredMembers: List<GroupMember> = emptyList()
    private val inviteMemberBtn = JButton(PcStrings.desktop("Invite Resident..."))

    // ---- Roles widgets ----
    private val rolesTableModel = RolesTableModel()
    private val rolesTable = JTable(rolesTableModel)
    private val roleNameField = JTextField(22)
    private val roleTitleField = JTextField(22)
    private val roleDescField = JTextField(22)
    private val abilityCheckboxes = LinkedHashMap<Long, JCheckBox>()
    private val newRoleBtn = JButton(PcStrings.desktop("New Role"))
    private val saveRoleBtn = JButton(PcStrings.desktop("Save Role"))
    private val deleteRoleBtn = JButton(PcStrings.desktop("Delete Role"))
    private val roleGuardLabel = JLabel("")
    private var editingRoleId: Uuid? = null
    private var creatingNewRole: Boolean = false

    // ---- Bans widgets ----
    private val banStatusLabel = JLabel("")
    private val bansTableModel = BansTableModel()
    private val bansTable = JTable(bansTableModel)
    private val banAddBtn = JButton(PcStrings.desktop("Ban Resident (UUID)..."))
    private val banRemoveBtn = JButton(PcStrings.desktop("Unban Selected"))

    // ---- Land & L$ widgets ----
    private val landSummaryLabel = JLabel("")
    private val contributionField = JTextField(8)
    private val updateContributionBtn = JButton(PcStrings.desktop("Update Contribution"))
    private val parcelsTableModel = ParcelsTableModel()
    private val parcelsTable = JTable(parcelsTableModel)
    private val teleportParcelBtn = JButton(PcStrings.desktop("Teleport to Parcel"))
    private val accountingGateLabel = JLabel("")
    private val accountingTabs = JTabbedPane()
    private val planningArea = JTextArea(7, 45)
    private val detailsTableModel = AccountDetailsTableModel()
    private val detailsTable = JTable(detailsTableModel)
    private val salesTableModel = AccountSalesTableModel()
    private val salesTable = JTable(salesTableModel)
    private val accountingPeriodLabel = JLabel("")
    private var accountingIntervalOffset = 0

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        preferredSize = Dimension(940, 660)

        tabs.addTab(PcStrings.desktop("Overview"), buildOverviewTab())
        tabs.addTab(PcStrings.desktop("Notices"), buildNoticesTab())
        tabs.addTab(PcStrings.desktop("Members"), buildMembersTab())
        tabs.addTab(PcStrings.desktop("Roles"), buildRolesTab())
        tabs.addTab(PcStrings.desktop("Bans"), buildBansTab())
        tabs.addTab(PcStrings.desktop("Land & L$"), buildLandAndMoneyTab())

        val refreshAllBtn = JButton(PcStrings.desktop("Refresh All"))
        refreshAllBtn.addActionListener {
            statusLabel.text = PcStrings.desktop("Refreshing group data...")
            host.onRefreshAll(snapshot.group.id)
        }
        val closeBtn = JButton(PcStrings.desktop("Close"))
        closeBtn.addActionListener { dispose() }

        val bottomBar = JPanel(BorderLayout(6, 4))
        bottomBar.border = BorderFactory.createEmptyBorder(4, 8, 6, 8)
        bottomBar.add(statusLabel, BorderLayout.CENTER)
        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        rightBtns.add(refreshAllBtn)
        rightBtns.add(closeBtn)
        bottomBar.add(rightBtns, BorderLayout.EAST)

        contentPane = JPanel(BorderLayout(6, 6)).apply {
            border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
            add(tabs, BorderLayout.CENTER)
            add(bottomBar, BorderLayout.SOUTH)
        }

        updateSnapshot(initialSnapshot)
        pack()
        setLocationRelativeTo(owner)
    }

    fun selectTab(index: Int) {
        if (index in 0 until tabs.tabCount) tabs.selectedIndex = index
    }

    fun updateSnapshot(next: GroupInspectorSnapshot) {
        snapshot = next
        title = "${PcStrings.desktop("Group Inspector")} — ${next.group.name}"
        refreshOverviewUi()
        refreshNoticesUi()
        refreshMembersUi()
        refreshRolesUi()
        refreshBansUi()
        refreshLandAndMoneyUi()
    }

    private fun buildOverviewTab(): JPanel {
        val root = JPanel(BorderLayout(8, 8))
        root.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        overviewTitleLabel.font = overviewTitleLabel.font.deriveFont(Font.BOLD, overviewTitleLabel.font.size2D + 3f)
        val header = JPanel()
        header.layout = BoxLayout(header, BoxLayout.Y_AXIS)
        header.add(overviewTitleLabel)
        header.add(overviewMetaLabel)

        charterArea.lineWrap = true
        charterArea.wrapStyleWord = true
        val charterPanel = JPanel(BorderLayout(4, 4))
        charterPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Charter"))
        charterPanel.add(JScrollPane(charterArea), BorderLayout.CENTER)

        val settings = JPanel(GridBagLayout())
        settings.border = BorderFactory.createTitledBorder(PcStrings.desktop("Enrollment & Publishing"))
        val gbc = GridBagConstraints().apply {
            insets = Insets(4, 6, 4, 6)
            anchor = GridBagConstraints.WEST
        }
        gbc.gridx = 0; gbc.gridy = 0
        settings.add(openEnrollmentBox, gbc)
        gbc.gridx = 1
        settings.add(showInListBox, gbc)
        gbc.gridx = 0; gbc.gridy = 1
        settings.add(allowPublishBox, gbc)
        gbc.gridx = 1
        settings.add(maturePublishBox, gbc)
        gbc.gridx = 0; gbc.gridy = 2
        settings.add(JLabel(PcStrings.desktop("Membership fee (L$):")), gbc)
        gbc.gridx = 1
        settings.add(feeSpinner, gbc)

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        val activateBtn = JButton(PcStrings.desktop("Activate Group"))
        val leaveBtn = JButton(PcStrings.desktop("Leave Group"))
        activateBtn.addActionListener {
            host.onActivateGroup(snapshot.group.id)
            statusLabel.text = PcStrings.desktop("Activated group.")
        }
        leaveBtn.addActionListener {
            val confirm = JOptionPane.showConfirmDialog(
                this,
                "${PcStrings.desktop("Leave group")} '${snapshot.group.name}'?",
                PcStrings.desktop("Leave Group"),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE,
            )
            if (confirm == JOptionPane.YES_OPTION) {
                host.onLeaveGroup(snapshot.group.id)
                dispose()
            }
        }
        saveOverviewBtn.addActionListener {
            val prof = snapshot.profile
            host.onSaveGroupInfo(
                groupId = snapshot.group.id,
                charter = charterArea.text.trim(),
                showInList = showInListBox.isSelected,
                insigniaId = prof?.insigniaId ?: snapshot.group.insigniaId ?: Uuid.ZERO,
                membershipFee = (feeSpinner.value as? Number)?.toInt() ?: 0,
                openEnrollment = openEnrollmentBox.isSelected,
                allowPublish = allowPublishBox.isSelected,
                maturePublish = maturePublishBox.isSelected,
            )
            statusLabel.text = PcStrings.desktop("Group info update sent.")
        }
        actions.add(saveOverviewBtn)
        actions.add(activateBtn)
        actions.add(leaveBtn)

        val south = JPanel(BorderLayout(4, 4))
        south.add(settings, BorderLayout.CENTER)
        south.add(actions, BorderLayout.SOUTH)

        root.add(header, BorderLayout.NORTH)
        root.add(charterPanel, BorderLayout.CENTER)
        root.add(south, BorderLayout.SOUTH)
        return root
    }

    private fun refreshOverviewUi() {
        val g = snapshot.group
        val p = snapshot.profile
        overviewTitleLabel.text = g.name
        val memberCount = p?.memberCount ?: snapshot.members.size
        val founder = p?.founderId?.let { snapshot.resolveName(it) } ?: "—"
        overviewMetaLabel.text = "${PcStrings.desktop("Members:")} $memberCount  •  " +
            "${PcStrings.desktop("Founder:")} $founder  •  " +
            "${PcStrings.desktop("Your contribution:")} ${g.contribution} m²"

        if (p != null) {
            charterArea.text = p.charter
            openEnrollmentBox.isSelected = p.openEnrollment
            showInListBox.isSelected = p.showInList
            allowPublishBox.isSelected = p.allowPublish
            maturePublishBox.isSelected = p.maturePublish
            feeSpinner.value = p.membershipFee.coerceAtLeast(0)
        }
        val canEdit = PcGroupAdminLogic.canEditGroupInfo(g.powers)
        charterArea.isEditable = canEdit
        openEnrollmentBox.isEnabled = canEdit
        showInListBox.isEnabled = canEdit
        allowPublishBox.isEnabled = canEdit
        maturePublishBox.isEnabled = canEdit
        feeSpinner.isEnabled = canEdit
        saveOverviewBtn.isEnabled = canEdit
    }

    private fun buildNoticesTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        topBar.add(JLabel(PcStrings.desktop("Search:")))
        topBar.add(noticeSearchField)
        topBar.add(JLabel(PcStrings.desktop("Sort:")))
        topBar.add(noticeSortCombo)
        topBar.add(noticeAttachmentsOnlyBox)
        val newBtn = JButton(PcStrings.desktop("New Notice..."))
        newBtn.addActionListener { host.onComposeNotice(snapshot.group.id) }
        topBar.add(newBtn)

        noticeSearchField.document.addDocumentListener(simpleDocListener { refreshNoticesUi() })
        noticeSortCombo.addActionListener { refreshNoticesUi() }
        noticeAttachmentsOnlyBox.addActionListener { refreshNoticesUi() }

        noticesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        noticesTable.autoCreateRowSorter = true
        noticesTable.selectionModel.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val viewRow = noticesTable.selectedRow
            if (viewRow < 0) return@addListSelectionListener
            val modelRow = noticesTable.convertRowIndexToModel(viewRow)
            val entry = filteredNotices.getOrNull(modelRow) ?: return@addListSelectionListener
            val full = snapshot.noticesById[entry.id]
            if (full != null) {
                noticeDetailArea.text = "${full.subject}\nFrom: ${full.fromName}\n" +
                    (full.attachment?.let { "Attachment: ${it.name}\n" } ?: "") +
                    "\n${full.body}"
            } else {
                noticeDetailArea.text = PcStrings.desktop("Loading notice body...")
                host.onRequestNoticeDetail(snapshot.group.id, entry.id)
            }
        }

        noticeDetailArea.isEditable = false
        noticeDetailArea.lineWrap = true
        noticeDetailArea.wrapStyleWord = true

        val split = JSplitPane(
            JSplitPane.VERTICAL_SPLIT,
            JScrollPane(noticesTable),
            JScrollPane(noticeDetailArea),
        )
        split.dividerLocation = 260

        root.add(topBar, BorderLayout.NORTH)
        root.add(split, BorderLayout.CENTER)
        return root
    }

    private fun refreshNoticesUi() {
        val sort = noticeSortCombo.selectedItem as? PcGroupNoticeSortMode ?: PcGroupNoticeSortMode.NEWEST_FIRST
        filteredNotices = PcSocialSortFilter.filterAndSortNoticeEntries(
            entries = snapshot.noticeEntries,
            query = noticeSearchField.text,
            attachmentsOnly = noticeAttachmentsOnlyBox.isSelected,
            sortMode = sort,
        )
        noticesTableModel.fireTableDataChanged()
    }

    private fun buildMembersTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        topBar.add(JLabel(PcStrings.desktop("Search members:")))
        topBar.add(memberSearchField)
        inviteMemberBtn.addActionListener { promptInviteMember() }
        topBar.add(inviteMemberBtn)

        memberSearchField.document.addDocumentListener(simpleDocListener { refreshMembersUi() })

        membersTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        membersTable.autoCreateRowSorter = true
        membersTable.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = maybeShowMemberPopup(e)
            override fun mouseReleased(e: MouseEvent) = maybeShowMemberPopup(e)
        })

        val hint = JLabel(PcStrings.desktop("Right-click a member to assign roles, eject, ban, or report abuse."))
        root.add(topBar, BorderLayout.NORTH)
        root.add(JScrollPane(membersTable), BorderLayout.CENTER)
        root.add(hint, BorderLayout.SOUTH)
        return root
    }

    private fun refreshMembersUi() {
        val needle = memberSearchField.text.trim().lowercase()
        filteredMembers = snapshot.members.filter { m ->
            needle.isEmpty() ||
                snapshot.resolveName(m.id).lowercase().contains(needle) ||
                m.title.lowercase().contains(needle)
        }
        inviteMemberBtn.isEnabled = snapshot.group.hasPower(GroupPowers.MEMBER_INVITE)
        membersTableModel.fireTableDataChanged()
    }

    private fun promptInviteMember() {
        val rawId = JOptionPane.showInputDialog(
            this,
            PcStrings.desktop("Enter resident UUID to invite to this group:"),
            PcStrings.desktop("Invite Resident"),
            JOptionPane.PLAIN_MESSAGE,
        )?.trim().orEmpty()
        val targetId = runCatching { Uuid.fromString(rawId) }.getOrNull()
        if (targetId == null || targetId == Uuid.ZERO) {
            statusLabel.text = PcStrings.desktop("Enter a valid resident UUID.")
            return
        }
        host.onInviteMember(snapshot.group.id, targetId, Uuid.ZERO)
        statusLabel.text = "${PcStrings.desktop("Invitation sent to")} $targetId"
    }

    private fun maybeShowMemberPopup(e: MouseEvent) {
        if (!e.isPopupTrigger) return
        val row = membersTable.rowAtPoint(e.point)
        if (row < 0) return
        membersTable.setRowSelectionInterval(row, row)
        val modelRow = membersTable.convertRowIndexToModel(row)
        val member = filteredMembers.getOrNull(modelRow) ?: return
        val memberName = snapshot.resolveName(member.id)
        val localPowers = snapshot.group.powers

        val menu = JPopupMenu()
        if (PcGroupAdminLogic.canManageMemberRoles(localPowers)) {
            val rolesItem = JMenuItem(PcStrings.desktop("Assign / Remove Roles..."))
            rolesItem.addActionListener { openMemberRolesDialog(member, memberName) }
            menu.add(rolesItem)
        }
        if (PcGroupAdminLogic.canEjectMembers(localPowers) && !member.isOwner) {
            val ejectItem = JMenuItem(PcStrings.desktop("Eject Member..."))
            ejectItem.addActionListener {
                val confirm = JOptionPane.showConfirmDialog(
                    this,
                    "${PcStrings.desktop("Eject")} $memberName ${PcStrings.desktop("from")} ${snapshot.group.name}?",
                    PcStrings.desktop("Eject Member"),
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (confirm == JOptionPane.YES_OPTION) {
                    host.onEjectMember(snapshot.group.id, member.id)
                    statusLabel.text = "${PcStrings.desktop("Ejected")} $memberName."
                }
            }
            menu.add(ejectItem)
        }
        if (PcGroupAdminLogic.canManageBanList(localPowers) && !member.isOwner) {
            val banItem = JMenuItem(PcStrings.desktop("Ban Member..."))
            banItem.addActionListener {
                val confirm = JOptionPane.showConfirmDialog(
                    this,
                    "${PcStrings.desktop("Ban")} $memberName ${PcStrings.desktop("from")} ${snapshot.group.name}?",
                    PcStrings.desktop("Ban Member"),
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (confirm == JOptionPane.YES_OPTION) {
                    host.onBanResidents(snapshot.group.id, listOf(member.id))
                    statusLabel.text = "${PcStrings.desktop("Ban requested for")} $memberName."
                }
            }
            menu.add(banItem)
        }
        if (menu.componentCount > 0) menu.addSeparator()
        val reportItem = JMenuItem(PcStrings.desktop("Report Abuse..."))
        reportItem.addActionListener {
            host.onReportAbuse(PcAbuseReportTarget(abuserId = member.id, abuserName = memberName))
        }
        menu.add(reportItem)
        menu.show(membersTable, e.x, e.y)
    }

    private fun openMemberRolesDialog(member: GroupMember, memberName: String) {
        val currentRoles = snapshot.roleMembers[member.id].orEmpty()
        val editableRoles = snapshot.roles.filter { it.id != Uuid.ZERO }
        if (editableRoles.isEmpty()) {
            JOptionPane.showMessageDialog(
                this,
                PcStrings.desktop("No custom roles loaded yet. Click Refresh All first."),
                PcStrings.desktop("Assign Roles"),
                JOptionPane.INFORMATION_MESSAGE,
            )
            return
        }
        val panel = JPanel()
        panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
        val boxes = LinkedHashMap<Uuid, JCheckBox>()
        for (role in editableRoles) {
            val box = JCheckBox("${role.name} (${role.title})", role.id in currentRoles)
            boxes[role.id] = box
            panel.add(box)
        }
        val res = JOptionPane.showConfirmDialog(
            this,
            JScrollPane(panel).apply { preferredSize = Dimension(320, 220) },
            "${PcStrings.desktop("Roles for")} $memberName",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (res != JOptionPane.OK_OPTION) return
        val added = boxes.filter { (id, box) -> box.isSelected && id !in currentRoles }.keys.toList()
        val removed = boxes.filter { (id, box) -> !box.isSelected && id in currentRoles }.keys.toList()
        if (added.isNotEmpty() || removed.isNotEmpty()) {
            host.onApplyMemberRoleChanges(snapshot.group.id, member.id, added, removed)
            statusLabel.text = "${PcStrings.desktop("Updated roles for")} $memberName."
        }
    }

    private fun buildRolesTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        rolesTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        rolesTable.autoCreateRowSorter = true
        rolesTable.selectionModel.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val viewRow = rolesTable.selectedRow
            if (viewRow < 0) return@addListSelectionListener
            val modelRow = rolesTable.convertRowIndexToModel(viewRow)
            snapshot.roles.getOrNull(modelRow)?.let { loadRoleIntoEditor(it) }
        }

        val editor = JPanel(BorderLayout(6, 6))
        editor.border = BorderFactory.createTitledBorder(PcStrings.desktop("Role Editor"))

        val fields = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply {
            insets = Insets(3, 4, 3, 4)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }
        gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0
        fields.add(JLabel(PcStrings.desktop("Role Name:")), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        fields.add(roleNameField, gbc)
        gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0
        fields.add(JLabel(PcStrings.desktop("Title:")), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        fields.add(roleTitleField, gbc)
        gbc.gridx = 0; gbc.gridy = 2; gbc.weightx = 0.0
        fields.add(JLabel(PcStrings.desktop("Description:")), gbc)
        gbc.gridx = 1; gbc.weightx = 1.0
        fields.add(roleDescField, gbc)

        val abilitiesPanel = JPanel(GridLayout(0, 2, 6, 2))
        abilitiesPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Role Abilities (GroupPowers)"))
        for (ability in PcGroupAdminLogic.EDITABLE_ABILITIES + PcGroupAdminLogic.EXTENDED_ABILITIES) {
            val cb = JCheckBox(PcStrings.desktop(ability.label))
            cb.toolTipText = PcStrings.desktop(ability.description)
            abilityCheckboxes[ability.mask] = cb
            abilitiesPanel.add(cb)
        }

        newRoleBtn.addActionListener {
            creatingNewRole = true
            editingRoleId = Uuid.random()
            roleNameField.text = ""
            roleTitleField.text = ""
            roleDescField.text = ""
            abilityCheckboxes.values.forEach { it.isSelected = false }
            roleGuardLabel.text = PcStrings.desktop("Creating new custom role. Fill fields and click Save Role.")
            deleteRoleBtn.isEnabled = false
            saveRoleBtn.isEnabled = PcGroupAdminLogic.canCreateRole(snapshot.group.powers)
        }
        saveRoleBtn.addActionListener { saveCurrentRole() }
        deleteRoleBtn.addActionListener { deleteCurrentRole() }

        val roleBtns = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        roleBtns.add(newRoleBtn)
        roleBtns.add(saveRoleBtn)
        roleBtns.add(deleteRoleBtn)

        roleGuardLabel.foreground = Color(120, 80, 20)
        val south = JPanel(BorderLayout(4, 4))
        south.add(roleGuardLabel, BorderLayout.NORTH)
        south.add(roleBtns, BorderLayout.SOUTH)

        editor.add(fields, BorderLayout.NORTH)
        editor.add(JScrollPane(abilitiesPanel), BorderLayout.CENTER)
        editor.add(south, BorderLayout.SOUTH)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(rolesTable), editor)
        split.dividerLocation = 340
        root.add(split, BorderLayout.CENTER)
        return root
    }

    private fun refreshRolesUi() {
        rolesTableModel.fireTableDataChanged()
        newRoleBtn.isEnabled = PcGroupAdminLogic.canCreateRole(snapshot.group.powers)
        val selected = snapshot.roles.firstOrNull { it.id == editingRoleId } ?: snapshot.roles.firstOrNull()
        if (!creatingNewRole && selected != null) {
            loadRoleIntoEditor(selected)
        }
    }

    private fun loadRoleIntoEditor(role: GroupRole) {
        creatingNewRole = false
        editingRoleId = role.id
        roleNameField.text = role.name
        roleTitleField.text = role.title
        roleDescField.text = role.description
        for ((mask, cb) in abilityCheckboxes) {
            cb.isSelected = GroupPowers.hasPower(role.powers, mask)
        }
        val ownerRoleId = snapshot.profile?.ownerRoleId
        val protectedRole = PcGroupAdminLogic.isProtectedRole(role.id, ownerRoleId)
        val canEdit = PcGroupAdminLogic.canEditRoles(snapshot.group.powers)
        val canDelete = PcGroupAdminLogic.canDeleteRole(role.id, ownerRoleId, snapshot.group.powers)
        saveRoleBtn.isEnabled = canEdit
        deleteRoleBtn.isEnabled = canDelete
        roleGuardLabel.text = if (protectedRole) {
            PcStrings.desktop("Built-in role (Everyone / Owners) is protected and cannot be deleted.")
        } else {
            ""
        }
    }

    private fun saveCurrentRole() {
        val roleId = editingRoleId ?: return
        val name = roleNameField.text.trim()
        if (name.isEmpty()) {
            statusLabel.text = PcStrings.desktop("Role name cannot be empty.")
            return
        }
        var powers = 0L
        for ((mask, cb) in abilityCheckboxes) {
            powers = PcGroupAdminLogic.toggleAbility(powers, mask, cb.isSelected)
        }
        val updateType = if (creatingNewRole) GroupRoleUpdateType.CREATE else GroupRoleUpdateType.UPDATE_ALL
        host.onSaveRole(
            snapshot.group.id,
            GroupRoleUpdateAction(
                roleId = roleId,
                name = name,
                description = roleDescField.text.trim(),
                title = roleTitleField.text.trim(),
                powers = powers,
                updateType = updateType,
            ),
        )
        creatingNewRole = false
        statusLabel.text = "${PcStrings.desktop("Saved role")} '$name'."
    }

    private fun deleteCurrentRole() {
        val roleId = editingRoleId ?: return
        val ownerRoleId = snapshot.profile?.ownerRoleId
        if (!PcGroupAdminLogic.canDeleteRole(roleId, ownerRoleId, snapshot.group.powers)) {
            statusLabel.text = PcStrings.desktop("This role is protected and cannot be deleted.")
            return
        }
        val confirm = JOptionPane.showConfirmDialog(
            this,
            "${PcStrings.desktop("Delete role")} '${roleNameField.text.trim()}'?",
            PcStrings.desktop("Delete Role"),
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (confirm == JOptionPane.YES_OPTION) {
            host.onDeleteRole(snapshot.group.id, roleId)
            statusLabel.text = PcStrings.desktop("Role deletion requested.")
        }
    }

    private fun buildBansTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(BorderLayout(6, 4))
        banStatusLabel.font = banStatusLabel.font.deriveFont(Font.ITALIC)
        topBar.add(banStatusLabel, BorderLayout.CENTER)

        val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        val refreshBtn = JButton(PcStrings.desktop("Refresh"))
        refreshBtn.addActionListener { host.onRefreshBanList(snapshot.group.id) }
        banAddBtn.addActionListener {
            val rawId = JOptionPane.showInputDialog(
                this,
                PcStrings.desktop("Enter resident UUID to ban from this group:"),
                PcStrings.desktop("Ban Resident"),
                JOptionPane.PLAIN_MESSAGE,
            )?.trim().orEmpty()
            val targetId = runCatching { Uuid.fromString(rawId) }.getOrNull()
            if (targetId == null || targetId == Uuid.ZERO) {
                statusLabel.text = PcStrings.desktop("Enter a valid resident UUID.")
                return@addActionListener
            }
            host.onBanResidents(snapshot.group.id, listOf(targetId))
            statusLabel.text = "${PcStrings.desktop("Ban requested for")} $targetId"
        }
        banRemoveBtn.addActionListener {
            val viewRow = bansTable.selectedRow
            if (viewRow < 0) return@addActionListener
            val modelRow = bansTable.convertRowIndexToModel(viewRow)
            val entry = snapshot.banList?.entries?.getOrNull(modelRow) ?: return@addActionListener
            host.onUnbanResidents(snapshot.group.id, listOf(entry.agentId))
            statusLabel.text = "${PcStrings.desktop("Unban requested for")} ${snapshot.resolveName(entry.agentId)}"
        }
        btns.add(refreshBtn)
        btns.add(banAddBtn)
        btns.add(banRemoveBtn)
        topBar.add(btns, BorderLayout.EAST)

        bansTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        bansTable.autoCreateRowSorter = true

        root.add(topBar, BorderLayout.NORTH)
        root.add(JScrollPane(bansTable), BorderLayout.CENTER)
        return root
    }

    private fun refreshBansUi() {
        val state = snapshot.banList
        banStatusLabel.text = PcGroupAdminLogic.banListStatusMessage(state)
        banStatusLabel.foreground = if (state != null && !state.capAvailable) Color(180, 95, 6) else Color(60, 60, 60)
        val canManage = PcGroupAdminLogic.canManageBanList(snapshot.group.powers) && (state?.capAvailable != false)
        banAddBtn.isEnabled = canManage
        banRemoveBtn.isEnabled = canManage && !state?.entries.isNullOrEmpty()
        bansTableModel.fireTableDataChanged()
    }

    private fun buildLandAndMoneyTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        // Top: Tier contribution & land summary
        val tierBar = JPanel(BorderLayout(6, 4))
        tierBar.border = BorderFactory.createTitledBorder(PcStrings.desktop("Land & Tier Contribution"))
        tierBar.add(landSummaryLabel, BorderLayout.NORTH)
        val contribRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        contribRow.add(JLabel(PcStrings.desktop("Your contribution (m²):")))
        contribRow.add(contributionField)
        updateContributionBtn.addActionListener {
            val (validation, sqm) = PcGroupAdminLogic.validateTierContribution(contributionField.text)
            if (validation != GroupContributionValidation.VALID || sqm == null) {
                statusLabel.text = PcStrings.desktop("Enter a valid non-negative tier contribution in m².")
                return@addActionListener
            }
            host.onSetContribution(snapshot.group.id, sqm)
            statusLabel.text = "${PcStrings.desktop("Submitted tier contribution:")} $sqm m²"
        }
        contribRow.add(updateContributionBtn)
        val refreshParcelsBtn = JButton(PcStrings.desktop("Refresh Parcels"))
        refreshParcelsBtn.addActionListener { host.onRefreshParcels(snapshot.group.id) }
        contribRow.add(refreshParcelsBtn)
        teleportParcelBtn.addActionListener { teleportSelectedParcel() }
        contribRow.add(teleportParcelBtn)
        tierBar.add(contribRow, BorderLayout.SOUTH)

        parcelsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        parcelsTable.autoCreateRowSorter = true
        parcelsTable.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) teleportSelectedParcel()
            }
        })

        val parcelsPanel = JPanel(BorderLayout(4, 4))
        parcelsPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Group Parcels"))
        parcelsPanel.add(JScrollPane(parcelsTable), BorderLayout.CENTER)

        // Bottom: L$ Accounting (GP_ACCOUNTING_ACCOUNTABLE gated)
        planningArea.isEditable = false
        planningArea.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        detailsTable.autoCreateRowSorter = true
        salesTable.autoCreateRowSorter = true

        accountingTabs.addTab(PcStrings.desktop("Planning"), JScrollPane(planningArea))
        accountingTabs.addTab(PcStrings.desktop("Details"), JScrollPane(detailsTable))
        accountingTabs.addTab(PcStrings.desktop("Sales"), JScrollPane(salesTable))

        val accHeader = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        val prevBtn = JButton(PcStrings.desktop("< Previous"))
        val nextBtn = JButton(PcStrings.desktop("Next >"))
        val refreshAccBtn = JButton(PcStrings.desktop("Refresh L$"))
        prevBtn.addActionListener {
            accountingIntervalOffset++
            host.onRefreshAccounting(snapshot.group.id, 7, accountingIntervalOffset)
        }
        nextBtn.addActionListener {
            if (accountingIntervalOffset > 0) accountingIntervalOffset--
            host.onRefreshAccounting(snapshot.group.id, 7, accountingIntervalOffset)
        }
        refreshAccBtn.addActionListener {
            host.onRefreshAccounting(snapshot.group.id, 7, accountingIntervalOffset)
        }
        accHeader.add(prevBtn)
        accHeader.add(nextBtn)
        accHeader.add(refreshAccBtn)
        accHeader.add(accountingPeriodLabel)

        val accountingPanel = JPanel(BorderLayout(4, 4))
        accountingPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Group L$ Accounting"))
        accountingPanel.add(accountingGateLabel, BorderLayout.NORTH)
        val accContent = JPanel(BorderLayout(4, 4))
        accContent.add(accHeader, BorderLayout.NORTH)
        accContent.add(accountingTabs, BorderLayout.CENTER)
        accountingPanel.add(accContent, BorderLayout.CENTER)

        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, parcelsPanel, accountingPanel)
        split.dividerLocation = 210

        root.add(tierBar, BorderLayout.NORTH)
        root.add(split, BorderLayout.CENTER)
        return root
    }

    private fun teleportSelectedParcel() {
        val viewRow = parcelsTable.selectedRow
        if (viewRow < 0) return
        val modelRow = parcelsTable.convertRowIndexToModel(viewRow)
        val parcel = snapshot.parcels?.parcels?.getOrNull(modelRow) ?: return
        host.onTeleportToParcel(parcel)
        statusLabel.text = "${PcStrings.desktop("Teleporting to parcel")} '${parcel.name}'..."
    }

    private fun refreshLandAndMoneyUi() {
        val totalContributed = snapshot.members.sumOf { it.contribution.coerceAtLeast(0) }
        val inUse = snapshot.parcels?.totalLandInUse ?: 0
        val available = PcGroupAdminLogic.availableGroupLandSqm(totalContributed, inUse)
        landSummaryLabel.text = "${PcStrings.desktop("Total Contributed:")} $totalContributed m²  •  " +
            "${PcStrings.desktop("Land In Use:")} $inUse m²  •  " +
            "${PcStrings.desktop("Available:")} $available m²"
        contributionField.text = snapshot.group.contribution.toString()
        parcelsTableModel.fireTableDataChanged()
        teleportParcelBtn.isEnabled = !snapshot.parcels?.parcels.isNullOrEmpty()

        val canViewAccounting = PcGroupAdminLogic.canViewGroupAccounting(snapshot.group)
        accountingTabs.isVisible = canViewAccounting
        if (!canViewAccounting) {
            accountingGateLabel.foreground = Color(180, 95, 6)
            accountingGateLabel.text = PcStrings.desktop(
                "L$ accounting requires the 'Accountable' group power (GP_ACCOUNTING_ACCOUNTABLE).",
            )
            accountingPeriodLabel.text = ""
            return
        }
        accountingGateLabel.foreground = Color(46, 125, 50)
        accountingGateLabel.text = PcStrings.desktop("Authorized via GP_ACCOUNTING_ACCOUNTABLE.")

        val acc = snapshot.accounting
        val summary = acc?.summary
        accountingPeriodLabel.text = summary?.let {
            "${PcStrings.desktop("Period start:")} ${it.startDate} (${it.intervalDays}d)"
        } ?: PcStrings.desktop("Click Refresh L$ to load accounting data.")

        planningArea.text = if (summary != null) {
            buildString {
                appendLine("Balance:             L$ ${summary.balance}")
                appendLine("Total Credits:       L$ ${summary.totalCredits}")
                appendLine("Total Debits:        L$ ${summary.totalDebits}")
                appendLine("Land & Dir Fees:     L$ ${summary.landAndDirectoryFeesCurrent}")
                appendLine("Estimated Liability: L$ ${summary.totalEstimatedLiabilities}")
                appendLine("Non-exempt Members:  ${summary.nonExemptMembers}")
                summary.projectedStipendPerMember?.let {
                    appendLine("Projected Stipend:   L$ $it / member")
                }
            }
        } else {
            PcStrings.desktop("No summary data loaded yet.")
        }
        detailsTableModel.fireTableDataChanged()
        salesTableModel.fireTableDataChanged()
    }

    private fun simpleDocListener(onChange: () -> Unit): DocumentListener = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = onChange()
        override fun removeUpdate(e: DocumentEvent) = onChange()
        override fun changedUpdate(e: DocumentEvent) = onChange()
    }

    private inner class NoticesTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Subject"),
            PcStrings.desktop("Sender"),
            PcStrings.desktop("Date"),
            PcStrings.desktop("Attachment"),
        )
        override fun getRowCount(): Int = filteredNotices.size
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val n = filteredNotices[rowIndex]
            return when (columnIndex) {
                0 -> n.subject
                1 -> n.fromName
                2 -> if (n.timestampSec > 0) dateFmt.format(Instant.ofEpochSecond(n.timestampSec)) else "—"
                3 -> if (n.hasAttachment) PcStrings.desktop("Yes") else "—"
                else -> ""
            }
        }
    }

    private inner class MembersTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Member"),
            PcStrings.desktop("Title"),
            PcStrings.desktop("Contribution (m²)"),
            PcStrings.desktop("Last Online"),
            PcStrings.desktop("Owner"),
        )
        override fun getRowCount(): Int = filteredMembers.size
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val m = filteredMembers[rowIndex]
            return when (columnIndex) {
                0 -> snapshot.resolveName(m.id)
                1 -> m.title
                2 -> m.contribution
                3 -> m.onlineStatus.ifBlank { "—" }
                4 -> if (m.isOwner) PcStrings.desktop("Yes") else ""
                else -> ""
            }
        }
    }

    private inner class RolesTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Role"),
            PcStrings.desktop("Title"),
            PcStrings.desktop("Members"),
            PcStrings.desktop("Abilities"),
        )
        override fun getRowCount(): Int = snapshot.roles.size
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val r = snapshot.roles[rowIndex]
            return when (columnIndex) {
                0 -> r.name
                1 -> r.title
                2 -> r.memberCount
                3 -> PcGroupAdminLogic.countEditableAbilities(r.powers)
                else -> ""
            }
        }
    }

    private inner class BansTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Resident"),
            PcStrings.desktop("Agent ID"),
            PcStrings.desktop("Ban Date"),
        )
        override fun getRowCount(): Int = snapshot.banList?.entries?.size ?: 0
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val b = snapshot.banList!!.entries[rowIndex]
            return when (columnIndex) {
                0 -> snapshot.resolveName(b.agentId)
                1 -> b.agentId.toString()
                2 -> b.banDateIso.ifBlank { "—" }
                else -> ""
            }
        }
    }

    private inner class ParcelsTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Parcel"),
            PcStrings.desktop("Region"),
            PcStrings.desktop("Area (m²)"),
            PcStrings.desktop("Position"),
        )
        override fun getRowCount(): Int = snapshot.parcels?.parcels?.size ?: 0
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val p = snapshot.parcels!!.parcels[rowIndex]
            return when (columnIndex) {
                0 -> p.name.ifBlank { "—" }
                1 -> p.simName.ifBlank { "—" }
                2 -> p.actualArea
                3 -> "(${p.localX.toInt()}, ${p.localY.toInt()}, ${p.localZ.toInt()})"
                else -> ""
            }
        }
    }

    private inner class AccountDetailsTableModel : AbstractTableModel() {
        private val cols = arrayOf(PcStrings.desktop("Description"), PcStrings.desktop("Amount (L$)"))
        override fun getRowCount(): Int = snapshot.accounting?.details?.items?.size ?: 0
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val item = snapshot.accounting!!.details!!.items[rowIndex]
            return if (columnIndex == 0) item.description else item.amount
        }
    }

    private inner class AccountSalesTableModel : AbstractTableModel() {
        private val cols = arrayOf(
            PcStrings.desktop("Time"),
            PcStrings.desktop("Resident"),
            PcStrings.desktop("Item"),
            PcStrings.desktop("Amount (L$)"),
        )
        override fun getRowCount(): Int = snapshot.accounting?.transactions?.items?.size ?: 0
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(column: Int): String = cols[column]
        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val tx = snapshot.accounting!!.transactions!!.items[rowIndex]
            return when (columnIndex) {
                0 -> tx.time
                1 -> tx.user
                2 -> tx.item
                3 -> tx.amount
                else -> ""
            }
        }
    }

    companion object {
        /** Prompts for new group creation parameters and invokes [onCreate] when confirmed. */
        fun showCreateGroupDialog(
            owner: Frame?,
            onCreate: (
                name: String,
                charter: String,
                showInList: Boolean,
                membershipFee: Int,
                openEnrollment: Boolean,
                allowPublish: Boolean,
                maturePublish: Boolean,
            ) -> Unit,
        ) {
            val nameField = JTextField(26)
            val charterArea = JTextArea(4, 26).apply { lineWrap = true; wrapStyleWord = true }
            val openBox = JCheckBox(PcStrings.desktop("Open enrollment"), true)
            val searchBox = JCheckBox(PcStrings.desktop("Show in search"), true)
            val publishBox = JCheckBox(PcStrings.desktop("Allow publish"), true)
            val matureBox = JCheckBox(PcStrings.desktop("Mature content"), false)
            val feeSpinner = JSpinner(SpinnerNumberModel(0, 0, 1_000_000, 10))

            val panel = JPanel(GridBagLayout())
            val gbc = GridBagConstraints().apply {
                insets = Insets(4, 4, 4, 4)
                anchor = GridBagConstraints.WEST
                fill = GridBagConstraints.HORIZONTAL
            }
            gbc.gridx = 0; gbc.gridy = 0; gbc.weightx = 0.0
            panel.add(JLabel(PcStrings.desktop("Group Name:")), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0
            panel.add(nameField, gbc)
            gbc.gridx = 0; gbc.gridy = 1; gbc.weightx = 0.0
            panel.add(JLabel(PcStrings.desktop("Charter:")), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0
            panel.add(JScrollPane(charterArea), gbc)
            gbc.gridx = 0; gbc.gridy = 2; gbc.weightx = 0.0
            panel.add(JLabel(PcStrings.desktop("Membership fee (L$):")), gbc)
            gbc.gridx = 1; gbc.weightx = 1.0
            panel.add(feeSpinner, gbc)
            gbc.gridx = 0; gbc.gridy = 3; gbc.gridwidth = 2
            panel.add(openBox, gbc)
            gbc.gridy = 4
            panel.add(searchBox, gbc)
            gbc.gridy = 5
            panel.add(publishBox, gbc)
            gbc.gridy = 6
            panel.add(matureBox, gbc)

            val res = JOptionPane.showConfirmDialog(
                owner,
                panel,
                PcStrings.desktop("Create New Group"),
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE,
            )
            if (res != JOptionPane.OK_OPTION) return
            val cleanName = nameField.text.trim()
            if (cleanName.isEmpty()) return
            onCreate(
                cleanName,
                charterArea.text.trim(),
                searchBox.isSelected,
                (feeSpinner.value as? Number)?.toInt() ?: 0,
                openBox.isSelected,
                publishBox.isSelected,
                matureBox.isSelected,
            )
        }
    }
}
