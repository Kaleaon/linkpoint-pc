package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.Vec3
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.GridLayout
import java.awt.Insets
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.KeyEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTabbedPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableRowSorter

/**
 * Timed parcel ban dialog supporting permanent (`Always`) and temporary durations
 * (`1..8766` hours with `1h`, `24h`, and `7d` presets), mirroring `ParcelBanDurationDialog.kt`.
 */
class PcParcelBanDurationDialog(
    owner: Window?,
    private val residentLabel: String,
    private val onConfirm: (mode: PcParcelBanDurationMode, hours: Int) -> Unit,
) : JDialog(owner, PcStrings.desktop("Ban Resident from Parcel"), ModalityType.APPLICATION_MODAL) {

    private val alwaysRadio = JRadioButton(PcStrings.desktop("Always (permanent ban)"), false)
    private val tempRadio = JRadioButton(PcStrings.desktop("Temporary (1 to 8766 hours)"), true)
    private val hoursField = JTextField(PARCEL_BAN_DEFAULT_TEMPORARY_HOURS.toString(), 8)
    private val validationLabel = JLabel("")
    private val banButton = JButton(PcStrings.desktop("Confirm Ban"))
    private val cancelButton = JButton(PcStrings.desktop("Cancel"))

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(420, 240)
        layout = BorderLayout(8, 8)
        (contentPane as JComponent).border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        add(JLabel(PcStrings.desktopFmt("Ban resident: {0}", residentLabel)), BorderLayout.NORTH)

        val body = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            val bg = ButtonGroup()
            bg.add(alwaysRadio)
            bg.add(tempRadio)
            add(alwaysRadio)
            add(tempRadio)

            val hoursRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                add(JLabel(PcStrings.desktop("Duration (hours):")))
                add(hoursField)
                for (preset in PC_PARCEL_BAN_PRESETS) {
                    val btn = JButton(preset.label)
                    btn.addActionListener {
                        tempRadio.isSelected = true
                        hoursField.text = preset.hours.toString()
                        refreshValidation()
                    }
                    add(btn)
                }
            }
            add(hoursRow)
            add(validationLabel)
        }
        add(body, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            add(cancelButton)
            add(banButton)
        }
        add(buttons, BorderLayout.SOUTH)

        val listener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = refreshValidation()
            override fun removeUpdate(e: DocumentEvent?) = refreshValidation()
            override fun changedUpdate(e: DocumentEvent?) = refreshValidation()
        }
        hoursField.document.addDocumentListener(listener)
        alwaysRadio.addActionListener { refreshValidation() }
        tempRadio.addActionListener { refreshValidation() }
        cancelButton.addActionListener { dispose() }
        banButton.addActionListener { confirm() }

        rootPane.defaultButton = banButton
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        refreshValidation()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun refreshValidation() {
        val temporary = tempRadio.isSelected
        hoursField.isEnabled = temporary
        if (!temporary) {
            banButton.isEnabled = true
            validationLabel.text = PcStrings.desktop("Permanent parcel ban (until manually removed).")
            return
        }
        val parsed = parseParcelBanHours(hoursField.text)
        banButton.isEnabled = parsed != null
        validationLabel.text = if (parsed != null) {
            PcStrings.desktopFmt("Temporary ban for {0} hour(s).", parsed)
        } else {
            PcStrings.desktopFmt("Enter a whole number from {0} to {1} hours.", PARCEL_BAN_MIN_HOURS, PARCEL_BAN_MAX_HOURS)
        }
    }

    private fun confirm() {
        val mode = if (alwaysRadio.isSelected) PcParcelBanDurationMode.ALWAYS else PcParcelBanDurationMode.TEMPORARY
        val hours = if (mode == PcParcelBanDurationMode.ALWAYS) 0 else (parseParcelBanHours(hoursField.text) ?: return)
        onConfirm(mode, hours)
        dispose()
    }
}

private class ParcelAccessTableModel(private val showExpiry: Boolean) : AbstractTableModel() {
    var rows: List<PcParcelAccessEntry> = emptyList()
        set(value) {
            field = value
            fireTableDataChanged()
        }

    override fun getRowCount(): Int = rows.size
    override fun getColumnCount(): Int = if (showExpiry) 3 else 2
    override fun getColumnName(column: Int): String = when (column) {
        0 -> PcStrings.desktop("Resident")
        1 -> PcStrings.desktop("UUID")
        else -> PcStrings.desktop("Expiry")
    }

    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
        val e = rows[rowIndex]
        return when (columnIndex) {
            0 -> e.name.ifBlank { "—" }
            1 -> e.agentId.toString()
            else -> formatParcelBanExpiryLabel(e.time)
        }
    }
}

private class ExperiencesTableModel : AbstractTableModel() {
    private val columns = arrayOf(
        PcStrings.desktop("Experience"),
        PcStrings.desktop("Owner"),
        PcStrings.desktop("Status"),
        PcStrings.desktop("ID"),
    )
    var rows: List<PcExperienceDisplayItem> = emptyList()
        set(value) {
            field = value
            fireTableDataChanged()
        }

    override fun getRowCount(): Int = rows.size
    override fun getColumnCount(): Int = columns.size
    override fun getColumnName(column: Int): String = columns[column]
    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
        val item = rows[rowIndex]
        return when (columnIndex) {
            0 -> item.displayTitle
            1 -> item.displayOwner
            2 -> if (item.isAllowed) PcStrings.desktop("Allowed") else PcStrings.desktop("Blocked")
            3 -> item.experienceId.toString()
            else -> ""
        }
    }
}

/**
 * Interactive desktop Swing Land & Parcel Administration panel replacing the
 * read-only `PcInfoPanel` for `"parcel"` in both docked and tabbed layouts.
 *
 * Covers Phase 1 (General, Media, Options, Objects, Access & Return, Buy/Sell Land,
 * Timed Bans, Experiences) and Phase 2 (Land & Terraform + Estate Admin / Top Objects).
 */
class PcParcelAdminPanel(
    private val owner: Window?,
    private val connectionStateProvider: () -> ConnectionState,
    private val parcelProvider: () -> ParcelInfo?,
    private val regionProvider: () -> RegionInfo?,
    private val balanceProvider: () -> Int?,
    private val groupsProvider: () -> List<GroupInfo>,
    private val selfIdProvider: () -> Uuid?,
    private val experienceStore: PcExperienceStore,
    private val gateway: PcWorldAdminGateway,
    private val onStatus: (String) -> Unit,
    enableAutoRefresh: Boolean = true,
    private val musicSnapshotProvider: () -> ParcelMusicSnapshot = { ParcelMusicSnapshot() },
    private val onPlayMusic: (String) -> Unit = {},
    private val onStopMusic: () -> Unit = {},
    private val onOpenMediaUrl: (java.net.URI) -> Unit = { uri -> openExternalBrowser(uri) },
    private val onCopyText: (String) -> Unit = { text -> copyToClipboard(text) },
    private val liveAudioComponent: java.awt.Component? = null,
) : JPanel(BorderLayout(8, 8)) {

    constructor(
        owner: Window?,
        session: ViewerSession,
        experienceStore: PcExperienceStore,
        onStatus: (String) -> Unit,
        gateway: PcWorldAdminGateway = PcSessionWorldAdminGateway(session),
        musicSnapshotProvider: () -> ParcelMusicSnapshot = { ParcelMusicSnapshot() },
        onPlayMusic: (String) -> Unit = {},
        onStopMusic: () -> Unit = {},
        onOpenMediaUrl: (java.net.URI) -> Unit = { uri -> openExternalBrowser(uri) },
        onCopyText: (String) -> Unit = { text -> copyToClipboard(text) },
        liveAudioComponent: java.awt.Component? = null,
    ) : this(
        owner = owner,
        connectionStateProvider = { session.state.value },
        parcelProvider = { session.parcel.value },
        regionProvider = { session.region.value },
        balanceProvider = { session.balance.value },
        groupsProvider = { session.groups.value },
        selfIdProvider = { session.selfId },
        experienceStore = experienceStore,
        gateway = gateway,
        onStatus = onStatus,
        enableAutoRefresh = true,
        musicSnapshotProvider = musicSnapshotProvider,
        onPlayMusic = onPlayMusic,
        onStopMusic = onStopMusic,
        onOpenMediaUrl = onOpenMediaUrl,
        onCopyText = onCopyText,
        liveAudioComponent = liveAudioComponent,
    )

    private var draft: PcParcelEditDraft? = null
    private var syncingFields = false
    private var permissions = PcParcelPermissions.evaluate(ConnectionState.DISCONNECTED, null, null, null, emptyList())
    private val allowList = mutableListOf<PcParcelAccessEntry>()
    private val banList = mutableListOf<PcParcelAccessEntry>()
    private val covenant = PcEstateCovenantInfo(estateName = "", covenantText = "", loaded = true)

    // Header & status banners
    private val titleLabel = JLabel(PcStrings.desktop("PARCEL · 1050")).apply {
        font = font.deriveFont(Font.BOLD, font.size + 2f)
    }
    private val permissionLabel = JLabel("")
    private val dirtyBadgeLabel = JLabel("")
    private val conflictBanner = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isVisible = false }
    private val switchBanner = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply { isVisible = false }
    private val buyLandButton = JButton(PcStrings.desktop("Buy Land…"))
    private val sellLandButton = JButton(PcStrings.desktop("Sell Land…"))
    private val estateAdminButton = JButton(PcStrings.desktop("Estate Admin…"))
    private val applyButton = JButton(PcStrings.desktop("Apply Changes"))
    private val revertButton = JButton(PcStrings.desktop("Revert"))

    // General tab
    private val nameField = JTextField(28)
    private val descArea = JTextArea(4, 28).apply { lineWrap = true; wrapStyleWord = true }
    private val generalMetaLabel = JLabel("")

    // Media tab
    private val musicUrlField = JTextField(32)
    private val mediaUrlField = JTextField(32)
    private val mediaMetaLabel = JLabel("")
    private val streamStatusLabel = SwingSafeText.plainLabel(PcStrings.desktop("Music: none"))
    private val musicPlayStopButton = JButton(PcStrings.desktop("Play Music"))
    private val copyMusicUrlButton = JButton(PcStrings.desktop("Copy Music URL"))
    private val openMediaButton = JButton(PcStrings.desktop("Open Media in Browser"))
    private val copyMediaUrlButton = JButton(PcStrings.desktop("Copy Media URL"))

    // Options tab
    private val cbFly = JCheckBox(PcStrings.desktop("Allow Fly"))
    private val cbScripts = JCheckBox(PcStrings.desktop("Allow Other Scripts"))
    private val cbCreateObjects = JCheckBox(PcStrings.desktop("Allow Create Objects"))
    private val cbGroupObjects = JCheckBox(PcStrings.desktop("Allow Group Objects"))
    private val cbLandmark = JCheckBox(PcStrings.desktop("Allow Create Landmark"))
    private val cbDamage = JCheckBox(PcStrings.desktop("Allow Damage"))
    private val cbRestrictPush = JCheckBox(PcStrings.desktop("Restrict Push"))
    private val cbShowSearch = JCheckBox(PcStrings.desktop("Show Place in Search"))
    private val cbVoice = JCheckBox(PcStrings.desktop("Allow Voice Chat"))
    private val cbEstateVoice = JCheckBox(PcStrings.desktop("Use Estate Voice Channel"))
    private val cbMature = JCheckBox(PcStrings.desktop("Mature Content"))
    private val landingTypeCombo = JComboBox(PcParcelLandingType.entries.map { it.label }.toTypedArray())
    private val landingXField = JTextField("128", 5)
    private val landingYField = JTextField("128", 5)
    private val landingZField = JTextField("25", 5)
    private val passPriceField = JTextField("0", 6)
    private val passHoursField = JTextField("0", 6)

    // Objects tab
    private val primSummaryLabel = JLabel("")
    private val autoReturnField = JTextField("0", 8)
    private val applyAutoReturnButton = JButton(PcStrings.desktop("Set Auto-Return"))
    private val returnOwnerButton = JButton(PcStrings.desktop("Return Owner Objects"))
    private val returnGroupButton = JButton(PcStrings.desktop("Return Group Objects"))
    private val returnOtherButton = JButton(PcStrings.desktop("Return Other Objects"))
    private val topObjectsButton = JButton(PcStrings.desktop("Top Scripts & Colliders…"))

    // Access & Return tab
    private val accessUuidField = JTextField(26)
    private val accessNameField = JTextField(16)
    private val allowModel = ParcelAccessTableModel(showExpiry = false)
    private val banModel = ParcelAccessTableModel(showExpiry = true)
    private val allowTable = JTable(allowModel).apply { setSelectionMode(ListSelectionModel.SINGLE_SELECTION); fillsViewportHeight = true }
    private val banTable = JTable(banModel).apply { setSelectionMode(ListSelectionModel.SINGLE_SELECTION); fillsViewportHeight = true }
    private val addAllowButton = JButton(PcStrings.desktop("Add to Allow List"))
    private val removeAllowButton = JButton(PcStrings.desktop("Remove Allowed"))
    private val timedBanButton = JButton(PcStrings.desktop("Timed Ban…"))
    private val removeBanButton = JButton(PcStrings.desktop("Unban Selected"))

    // Land & Terraform tab (Phase 2)
    private val westField = JTextField("124", 5)
    private val southField = JTextField("124", 5)
    private val eastField = JTextField("128", 5)
    private val northField = JTextField("128", 5)
    private val boundsSummaryLabel = JLabel("")
    private val subdivideButton = JButton(PcStrings.desktop("Subdivide Land"))
    private val joinButton = JButton(PcStrings.desktop("Join Land"))
    private val terraformToolCombo = JComboBox(PcTerraformTool.entries.map { it.label }.toTypedArray())
    private val terraformSizeCombo = JComboBox(arrayOf("Small (1)", "Medium (2)", "Large (3)"))
    private val terraformStrengthSlider = JSlider(1, 10, 5)
    private val applyTerraformButton = JButton(PcStrings.desktop("Apply Terraform"))

    // Experiences tab
    private val expFilterCombo = JComboBox(PcExperienceListFilter.entries.map { it.label }.toTypedArray())
    private val expSearchField = JTextField(18)
    private val expModel = ExperiencesTableModel()
    private val expTable = JTable(expModel).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        fillsViewportHeight = true
        rowSorter = TableRowSorter(expModel)
    }
    private val expDetailArea = JTextArea(4, 30).apply { isEditable = false; lineWrap = true; wrapStyleWord = true }
    private val expAllowButton = JButton(PcStrings.desktop("Allow"))
    private val expBlockButton = JButton(PcStrings.desktop("Block"))
    private val expForgetButton = JButton(PcStrings.desktop("Forget"))

    val tabs: JTabbedPane = JTabbedPane()

    private val refreshTimer: Timer? = if (enableAutoRefresh) {
        Timer(1200) { syncFromLiveSession() }.apply { isRepeats = true }
    } else {
        null
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        buildHeader()
        buildTabs()
        add(tabs, BorderLayout.CENTER)
        wireListeners()

        // Keyboard shortcut: Ctrl/Cmd+S applies dirty parcel edits.
        val menuMask = Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx
        registerKeyboardAction(
            { if (applyButton.isEnabled) applyDirtyChanges() },
            KeyStroke.getKeyStroke(KeyEvent.VK_S, menuMask),
            JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
        )

        experienceStore.addListener { SwingUtilities.invokeLater { refreshExperiencesTable() } }
        syncFromLiveSession()
        refreshExperiencesTable()
        refreshTimer?.start()
    }

    override fun removeNotify() {
        refreshTimer?.stop()
        super.removeNotify()
    }

    /** Push a parcel snapshot directly (used by live sync and offline tests). */
    fun reconcileParcel(snapshot: PcParcelSnapshot?) {
        if (snapshot == null) {
            if (draft == null) updateControlsState()
            return
        }
        draft = draft?.reconcile(snapshot) ?: PcParcelEditDraft.fromParcel(snapshot)
        renderDraftToWidgets()
        updateControlsState()
    }

    /** Expose current dirty-tracked draft for offline testing and diagnostics. */
    fun currentDraft(): PcParcelEditDraft? = draft

    private fun buildHeader() {
        val topContainer = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

        val row1 = JPanel(BorderLayout(8, 4)).apply {
            val left = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                add(titleLabel)
                add(permissionLabel)
                add(dirtyBadgeLabel)
            }
            val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(buyLandButton)
                add(sellLandButton)
                add(estateAdminButton)
                add(revertButton)
                add(applyButton)
            }
            add(left, BorderLayout.CENTER)
            add(right, BorderLayout.EAST)
        }
        topContainer.add(row1)

        conflictBanner.add(JLabel(PcStrings.desktop("Simulator updated this parcel while you have unsaved edits.")))
        val keepLocalBtn = JButton(PcStrings.desktop("Keep Local")).apply {
            addActionListener {
                draft = draft?.keepLocalEdits()
                updateControlsState()
            }
        }
        val reloadServerBtn = JButton(PcStrings.desktop("Reload Server")).apply {
            addActionListener {
                draft = draft?.reloadServerValues()
                renderDraftToWidgets()
                updateControlsState()
            }
        }
        conflictBanner.add(keepLocalBtn)
        conflictBanner.add(reloadServerBtn)
        topContainer.add(conflictBanner)

        switchBanner.add(JLabel(PcStrings.desktop("You entered another parcel while unsaved edits are pending.")))
        val switchParcelBtn = JButton(PcStrings.desktop("Discard & Switch")).apply {
            addActionListener {
                draft = draft?.discardAndLoadPendingParcel()
                renderDraftToWidgets()
                updateControlsState()
            }
        }
        val stayEditingBtn = JButton(PcStrings.desktop("Keep Editing")).apply {
            addActionListener {
                draft = draft?.keepEditingAfterParcelSwitch()
                updateControlsState()
            }
        }
        switchBanner.add(switchParcelBtn)
        switchBanner.add(stayEditingBtn)
        topContainer.add(switchBanner)

        add(topContainer, BorderLayout.NORTH)
    }

    private fun buildTabs() {
        tabs.addTab(PcStrings.desktop("General"), buildGeneralTab())
        tabs.addTab(PcStrings.desktop("Media"), buildMediaTab())
        tabs.addTab(PcStrings.desktop("Options"), buildOptionsTab())
        tabs.addTab(PcStrings.desktop("Objects"), buildObjectsTab())
        tabs.addTab(PcStrings.desktop("Access & Return"), buildAccessTab())
        tabs.addTab(PcStrings.desktop("Land & Terraform"), buildLandTerraformTab())
        tabs.addTab(PcStrings.desktop("Experiences"), buildExperiencesTab())
    }

    /** Switch directly to the Experiences management tab (used by Avatar Health). */
    fun selectExperiencesTab() {
        val idx = tabs.indexOfTab(PcStrings.desktop("Experiences"))
        if (idx >= 0) tabs.selectedIndex = idx
    }

    private fun buildGeneralTab(): JPanel {
        val p = JPanel(GridBagLayout())
        val gc = GridBagConstraints().apply {
            insets = Insets(5, 6, 5, 6)
            anchor = GridBagConstraints.NORTHWEST
            fill = GridBagConstraints.HORIZONTAL
        }
        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0.0
        p.add(JLabel(PcStrings.desktop("Parcel Name:")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        p.add(nameField, gc)

        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0.0
        p.add(JLabel(PcStrings.desktop("Description:")), gc)
        gc.gridx = 1; gc.weightx = 1.0; gc.weighty = 0.5; gc.fill = GridBagConstraints.BOTH
        p.add(JScrollPane(descArea), gc)

        gc.gridx = 0; gc.gridy = 2; gc.gridwidth = 2; gc.weighty = 0.0; gc.fill = GridBagConstraints.HORIZONTAL
        p.add(generalMetaLabel, gc)
        return p
    }

    private fun buildMediaTab(): JPanel {
        val p = JPanel(GridBagLayout())
        val gc = GridBagConstraints().apply {
            insets = Insets(5, 6, 5, 6)
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
        }
        gc.gridx = 0; gc.gridy = 0; gc.weightx = 0.0
        p.add(JLabel(PcStrings.desktop("Music Stream URL:")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        p.add(musicUrlField, gc)

        gc.gridx = 0; gc.gridy = 1; gc.weightx = 0.0
        p.add(JLabel(PcStrings.desktop("Parcel Media URL:")), gc)
        gc.gridx = 1; gc.weightx = 1.0
        p.add(mediaUrlField, gc)

        gc.gridx = 0; gc.gridy = 2; gc.gridwidth = 2
        p.add(mediaMetaLabel, gc)

        gc.gridx = 0; gc.gridy = 3; gc.gridwidth = 2
        p.add(streamStatusLabel, gc)

        val playbackRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(musicPlayStopButton)
            add(copyMusicUrlButton)
            add(openMediaButton)
            add(copyMediaUrlButton)
        }
        gc.gridx = 0; gc.gridy = 4; gc.gridwidth = 2
        p.add(playbackRow, gc)

        if (liveAudioComponent != null) {
            gc.gridx = 0; gc.gridy = 5; gc.gridwidth = 2; gc.weightx = 1.0; gc.weighty = 1.0
            gc.fill = GridBagConstraints.BOTH
            p.add(liveAudioComponent, gc)
        }
        return p
    }

    private fun buildOptionsTab(): JPanel {
        val outer = JPanel(BorderLayout(8, 8))
        val flagsGrid = JPanel(GridLayout(0, 2, 8, 4)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Parcel Flags"))
            listOf(
                cbFly, cbScripts, cbCreateObjects, cbGroupObjects,
                cbLandmark, cbDamage, cbRestrictPush, cbShowSearch,
                cbVoice, cbEstateVoice, cbMature,
            ).forEach { add(it) }
        }
        val landingPanel = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Landing & Passes"))
            val gc = GridBagConstraints().apply {
                insets = Insets(4, 6, 4, 6)
                anchor = GridBagConstraints.WEST
            }
            gc.gridx = 0; gc.gridy = 0; add(JLabel(PcStrings.desktop("Teleport Routing:")), gc)
            gc.gridx = 1; add(landingTypeCombo, gc)

            val coords = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                add(JLabel("X")); add(landingXField)
                add(JLabel("Y")); add(landingYField)
                add(JLabel("Z")); add(landingZField)
            }
            gc.gridx = 0; gc.gridy = 1; add(JLabel(PcStrings.desktop("Landing Point:")), gc)
            gc.gridx = 1; add(coords, gc)

            val passes = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                add(JLabel(PcStrings.desktop("Pass Price (L$):"))); add(passPriceField)
                add(JLabel(PcStrings.desktop("Hours:"))); add(passHoursField)
            }
            gc.gridx = 0; gc.gridy = 2; add(JLabel(PcStrings.desktop("Access Passes:")), gc)
            gc.gridx = 1; add(passes, gc)
        }
        outer.add(flagsGrid, BorderLayout.NORTH)
        outer.add(landingPanel, BorderLayout.CENTER)
        return outer
    }

    private fun buildObjectsTab(): JPanel {
        val p = JPanel(BorderLayout(8, 8))
        val top = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(primSummaryLabel)
            val autoRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                add(JLabel(PcStrings.desktop("Auto-return other residents' objects (minutes, 0 = off):")))
                add(autoReturnField)
                add(applyAutoReturnButton)
            }
            add(autoRow)
            val returnRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                add(returnOwnerButton)
                add(returnGroupButton)
                add(returnOtherButton)
                add(topObjectsButton)
            }
            add(returnRow)
        }
        p.add(top, BorderLayout.NORTH)
        return p
    }

    private fun buildAccessTab(): JPanel {
        val p = JPanel(BorderLayout(8, 8))
        val inputRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(JLabel(PcStrings.desktop("Resident UUID:")))
            add(accessUuidField)
            add(JLabel(PcStrings.desktop("Name:")))
            add(accessNameField)
            add(addAllowButton)
            add(timedBanButton)
        }
        val tables = JPanel(GridLayout(1, 2, 8, 8)).apply {
            val allowPane = JPanel(BorderLayout(4, 4)).apply {
                border = BorderFactory.createTitledBorder(PcStrings.desktop("Allowed Residents"))
                add(JScrollPane(allowTable), BorderLayout.CENTER)
                add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(removeAllowButton) }, BorderLayout.SOUTH)
            }
            val banPane = JPanel(BorderLayout(4, 4)).apply {
                border = BorderFactory.createTitledBorder(PcStrings.desktop("Banned Residents"))
                add(JScrollPane(banTable), BorderLayout.CENTER)
                add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(removeBanButton) }, BorderLayout.SOUTH)
            }
            add(allowPane)
            add(banPane)
        }
        p.add(inputRow, BorderLayout.NORTH)
        p.add(tables, BorderLayout.CENTER)
        return p
    }

    private fun buildLandTerraformTab(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }

        val boundaryPanel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 6)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Parcel Boundaries (4m grid snapped)"))
            add(JLabel(PcStrings.desktop("West:"))); add(westField)
            add(JLabel(PcStrings.desktop("South:"))); add(southField)
            add(JLabel(PcStrings.desktop("East:"))); add(eastField)
            add(JLabel(PcStrings.desktop("North:"))); add(northField)
            add(subdivideButton)
            add(joinButton)
            add(boundsSummaryLabel)
        }
        p.add(boundaryPanel)

        val terraformPanel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 6)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Terraform Brush"))
            add(JLabel(PcStrings.desktop("Tool:"))); add(terraformToolCombo)
            add(JLabel(PcStrings.desktop("Size:"))); add(terraformSizeCombo)
            add(JLabel(PcStrings.desktop("Strength:"))); add(terraformStrengthSlider)
            add(applyTerraformButton)
        }
        p.add(terraformPanel)

        val estateRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 6)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Estate Administration"))
            val openEstate = JButton(PcStrings.desktop("Open Estate Administration Dialog…")).apply {
                addActionListener { openEstateAdminDialog() }
            }
            add(openEstate)
        }
        p.add(estateRow)
        return p
    }

    private fun buildExperiencesTab(): JPanel {
        val p = JPanel(BorderLayout(8, 8))
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(JLabel(PcStrings.desktop("List:")))
            add(expFilterCombo)
            add(JLabel(PcStrings.desktop("Search:")))
            add(expSearchField)
            add(expAllowButton)
            add(expBlockButton)
            add(expForgetButton)
        }
        p.add(toolbar, BorderLayout.NORTH)
        p.add(JScrollPane(expTable), BorderLayout.CENTER)
        p.add(JScrollPane(expDetailArea).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Experience Details"))
        }, BorderLayout.SOUTH)
        return p
    }

    private fun wireListeners() {
        fun onTextChange(field: JTextField, update: (PcParcelEditDraft, String) -> PcParcelEditDraft) {
            field.document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) = applyEdit()
                override fun removeUpdate(e: DocumentEvent?) = applyEdit()
                override fun changedUpdate(e: DocumentEvent?) = applyEdit()
                private fun applyEdit() {
                    if (syncingFields) return
                    val current = draft ?: return
                    draft = update(current, field.text)
                    updateControlsState()
                }
            })
        }
        onTextChange(nameField) { d, v -> d.withName(v) }
        onTextChange(musicUrlField) { d, v -> d.withMusicUrl(v) }
        onTextChange(mediaUrlField) { d, v -> d.withMediaUrl(v) }
        onTextChange(autoReturnField) { d, v -> d.withAutoReturnText(v) }
        onTextChange(passPriceField) { d, v -> d.withPassPriceText(v) }
        onTextChange(passHoursField) { d, v -> d.withPassHoursText(v) }

        descArea.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = syncDesc()
            override fun removeUpdate(e: DocumentEvent?) = syncDesc()
            override fun changedUpdate(e: DocumentEvent?) = syncDesc()
            private fun syncDesc() {
                if (syncingFields) return
                val current = draft ?: return
                draft = current.withDescription(descArea.text)
                updateControlsState()
            }
        })

        fun wireFlag(cb: JCheckBox, bit: Long) {
            cb.addActionListener {
                if (syncingFields) return@addActionListener
                val current = draft ?: return@addActionListener
                draft = current.withFlagBit(bit, cb.isSelected)
                updateControlsState()
            }
        }
        wireFlag(cbFly, PcParcelFlags.ALLOW_FLY)
        wireFlag(cbScripts, PcParcelFlags.ALLOW_OTHER_SCRIPTS)
        wireFlag(cbCreateObjects, PcParcelFlags.CREATE_OBJECTS)
        wireFlag(cbGroupObjects, PcParcelFlags.ALLOW_GROUP_OBJECTS)
        wireFlag(cbLandmark, PcParcelFlags.ALLOW_LANDMARK)
        wireFlag(cbDamage, PcParcelFlags.ALLOW_DAMAGE)
        wireFlag(cbRestrictPush, PcParcelFlags.RESTRICT_PUSHOBJECT)
        wireFlag(cbShowSearch, PcParcelFlags.SHOW_DIRECTORY)
        wireFlag(cbVoice, PcParcelFlags.ALLOW_VOICE_CHAT)
        wireFlag(cbEstateVoice, PcParcelFlags.USE_ESTATE_VOICE_CHAN)
        wireFlag(cbMature, PcParcelFlags.MATURE_PUBLISH)

        landingTypeCombo.addActionListener {
            if (syncingFields) return@addActionListener
            val current = draft ?: return@addActionListener
            val lt = PcParcelLandingType.entries.getOrElse(landingTypeCombo.selectedIndex) { PcParcelLandingType.DIRECT }
            draft = current.withLandingType(lt)
            updateControlsState()
        }

        val landingListener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = syncLoc()
            override fun removeUpdate(e: DocumentEvent?) = syncLoc()
            override fun changedUpdate(e: DocumentEvent?) = syncLoc()
            private fun syncLoc() {
                if (syncingFields) return
                val current = draft ?: return
                val x = landingXField.text.trim().toFloatOrNull() ?: return
                val y = landingYField.text.trim().toFloatOrNull() ?: return
                val z = landingZField.text.trim().toFloatOrNull() ?: return
                draft = current.withLandingLocation(Vec3(x, y, z))
                updateControlsState()
            }
        }
        landingXField.document.addDocumentListener(landingListener)
        landingYField.document.addDocumentListener(landingListener)
        landingZField.document.addDocumentListener(landingListener)

        applyButton.addActionListener { applyDirtyChanges() }
        revertButton.addActionListener {
            draft = draft?.reloadServerValues()
            renderDraftToWidgets()
            updateControlsState()
        }
        buyLandButton.addActionListener { openBuyLandDialog() }
        sellLandButton.addActionListener { openSellLandDialog() }
        estateAdminButton.addActionListener { openEstateAdminDialog() }

        applyAutoReturnButton.addActionListener {
            val d = draft ?: return@addActionListener
            val mins = d.autoReturnText.trim().toIntOrNull()
            if (mins == null || mins < 0) {
                onStatus(PcStrings.desktop("Auto-return must be a non-negative number of minutes."))
                return@addActionListener
            }
            val res = gateway.setAutoReturnMinutes(d.localId, mins)
            if (res.accepted) draft = d.clearDirtyForAutoReturn()
            onStatus(res.message)
            updateControlsState()
        }

        fun wireReturn(btn: JButton, type: PcParcelReturnType) {
            btn.addActionListener {
                val d = draft ?: return@addActionListener
                val confirm = JOptionPane.showConfirmDialog(
                    this,
                    PcStrings.desktopFmt("Return {0} on \"{1}\"?", type.label, d.name.ifBlank { "Parcel #${d.localId}" }),
                    PcStrings.desktop("Confirm Object Return"),
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (confirm != JOptionPane.OK_OPTION) return@addActionListener
                onStatus(gateway.returnParcelObjects(d.localId, type).message)
            }
        }
        wireReturn(returnOwnerButton, PcParcelReturnType.OWNER)
        wireReturn(returnGroupButton, PcParcelReturnType.GROUP)
        wireReturn(returnOtherButton, PcParcelReturnType.OTHER)
        topObjectsButton.addActionListener {
            PcEstateTopObjectsDialog(
                owner = owner,
                canMutate = permissions.isEstateManager,
                gateway = gateway,
                onStatus = onStatus,
            ).isVisible = true
        }

        addAllowButton.addActionListener {
            val id = PcParcelSaleValidator.parseBuyerUuid(accessUuidField.text)
            if (id == null) {
                onStatus(PcStrings.desktop("Enter a valid non-zero resident UUID."))
                return@addActionListener
            }
            val name = accessNameField.text.trim().ifBlank { id.toString() }
            if (allowList.none { it.agentId == id }) {
                allowList.add(PcParcelAccessEntry(id, 0, name))
                allowModel.rows = allowList.toList()
            }
            val localId = draft?.localId ?: -1
            onStatus(gateway.updateAccessList(localId, isBanList = false, entries = allowList.toList()).message)
            accessUuidField.text = ""
            accessNameField.text = ""
        }
        removeAllowButton.addActionListener {
            val row = allowTable.selectedRow
            val entry = allowModel.rows.getOrNull(row) ?: return@addActionListener
            allowList.removeAll { it.agentId == entry.agentId }
            allowModel.rows = allowList.toList()
            val localId = draft?.localId ?: -1
            onStatus(gateway.updateAccessList(localId, isBanList = false, entries = allowList.toList()).message)
        }
        timedBanButton.addActionListener {
            val id = PcParcelSaleValidator.parseBuyerUuid(accessUuidField.text)
            if (id == null) {
                onStatus(PcStrings.desktop("Enter a valid non-zero resident UUID to ban."))
                return@addActionListener
            }
            val name = accessNameField.text.trim().ifBlank { id.toString() }
            PcParcelBanDurationDialog(owner, name) { mode, hours ->
                val expiry = computeParcelBanExpiryEpochSeconds(mode, hours)
                val updated = upsertParcelBanEntry(banList, id, expiry, name)
                banList.clear()
                banList.addAll(updated)
                banModel.rows = banList.toList()
                val localId = draft?.localId ?: -1
                onStatus(gateway.updateAccessList(localId, isBanList = true, entries = banList.toList()).message)
                accessUuidField.text = ""
                accessNameField.text = ""
            }.isVisible = true
        }
        removeBanButton.addActionListener {
            val row = banTable.selectedRow
            val entry = banModel.rows.getOrNull(row) ?: return@addActionListener
            banList.removeAll { it.agentId == entry.agentId }
            banModel.rows = banList.toList()
            val localId = draft?.localId ?: -1
            onStatus(gateway.updateAccessList(localId, isBanList = true, entries = banList.toList()).message)
        }

        subdivideButton.addActionListener {
            val bounds = currentSnappedBounds()
            boundsSummaryLabel.text = PcStrings.desktopFmt("{0} m² selected", bounds.areaSqm)
            onStatus(gateway.subdivideParcel(bounds).message)
        }
        joinButton.addActionListener {
            val bounds = currentSnappedBounds()
            boundsSummaryLabel.text = PcStrings.desktopFmt("{0} m² selected", bounds.areaSqm)
            onStatus(gateway.joinParcels(bounds).message)
        }
        applyTerraformButton.addActionListener {
            val bounds = currentSnappedBounds()
            val tool = PcTerraformTool.entries.getOrElse(terraformToolCombo.selectedIndex) { PcTerraformTool.FLATTEN }
            val brush = PcTerraformBrush(
                tool = tool,
                sizeLevel = terraformSizeCombo.selectedIndex + 1,
                strength = terraformStrengthSlider.value / 10f,
            ).normalized()
            onStatus(gateway.applyTerraform(bounds, brush).message)
        }

        expFilterCombo.addActionListener { refreshExperiencesTable() }
        expSearchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = refreshExperiencesTable()
            override fun removeUpdate(e: DocumentEvent?) = refreshExperiencesTable()
            override fun changedUpdate(e: DocumentEvent?) = refreshExperiencesTable()
        })
        expTable.selectionModel.addListSelectionListener { updateSelectedExperienceDetail() }
        expAllowButton.addActionListener { applyExperienceAction(PcAgentExperienceAction.ALLOW) }
        expBlockButton.addActionListener { applyExperienceAction(PcAgentExperienceAction.BLOCK) }
        expForgetButton.addActionListener { applyExperienceAction(PcAgentExperienceAction.FORGET) }

        musicPlayStopButton.addActionListener {
            val snap = musicSnapshotProvider()
            val active = snap.state == ParcelMusicState.PLAYING ||
                snap.state == ParcelMusicState.CONNECTING ||
                snap.state == ParcelMusicState.BUFFERING ||
                snap.state == ParcelMusicState.RECONNECTING
            if (active) {
                onStopMusic()
            } else {
                val url = currentMusicUrl()
                if (StreamUrlValidator.isValid(url)) {
                    onPlayMusic(url)
                } else {
                    onStatus(PcStrings.desktop("Parcel music URL is missing or not an HTTP/HTTPS stream."))
                }
            }
            refreshMusicControls()
        }
        copyMusicUrlButton.addActionListener {
            val url = currentMusicUrl()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus(PcStrings.desktop("Copied parcel music URL to clipboard."))
            }
        }
        openMediaButton.addActionListener {
            val url = currentMediaUrl()
            val validated = StreamUrlValidator.validate(url)
            if (validated.isSuccess) {
                onOpenMediaUrl(validated.getOrThrow())
                onStatus(PcStrings.desktop("Opening parcel media URL in browser…"))
            } else {
                onStatus(
                    PcStrings.desktopFmt(
                        "Blocked parcel media URL: {0}",
                        validated.exceptionOrNull()?.message ?: "invalid URL",
                    ),
                )
            }
        }
        copyMediaUrlButton.addActionListener {
            val url = currentMediaUrl()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus(PcStrings.desktop("Copied parcel media URL to clipboard."))
            }
        }
    }

    /** Refresh both live parcel state and parcel music playback controls. */
    fun refresh() {
        syncFromLiveSession()
    }

    private fun currentMusicUrl(): String =
        (parcelProvider()?.musicUrl ?: draft?.musicUrl).orEmpty().trim()

    private fun currentMediaUrl(): String =
        (parcelProvider()?.mediaUrl ?: draft?.mediaUrl).orEmpty().trim()

    private fun refreshMusicControls() {
        val snap = musicSnapshotProvider()
        val musicUrl = currentMusicUrl()
        val validMusic = StreamUrlValidator.isValid(musicUrl)
        val active = snap.state == ParcelMusicState.PLAYING ||
            snap.state == ParcelMusicState.CONNECTING ||
            snap.state == ParcelMusicState.BUFFERING ||
            snap.state == ParcelMusicState.RECONNECTING
        musicPlayStopButton.text = if (active) PcStrings.desktop("Stop Music") else PcStrings.desktop("Play Music")
        musicPlayStopButton.isEnabled = active || validMusic
        copyMusicUrlButton.isEnabled = musicUrl.isNotEmpty()

        val mediaUrl = currentMediaUrl()
        openMediaButton.isEnabled = StreamUrlValidator.isValid(mediaUrl)
        copyMediaUrlButton.isEnabled = mediaUrl.isNotEmpty()

        streamStatusLabel.text = PcParcelPanel.formatStreamStatus(snap)
        streamStatusLabel.toolTipText =
            snap.displayTitle.takeIf { it.isNotBlank() } ?: snap.errorMessage.takeIf { it.isNotBlank() }
    }

    private fun currentSnappedBounds(): PcParcelSelectionBounds {
        val w = westField.text.trim().toFloatOrNull() ?: 124f
        val s = southField.text.trim().toFloatOrNull() ?: 124f
        val e = eastField.text.trim().toFloatOrNull() ?: (w + 4f)
        val n = northField.text.trim().toFloatOrNull() ?: (s + 4f)
        return PcParcelSelectionBounds.snapped(w, s, e, n)
    }

    private fun syncFromLiveSession() {
        val baseParcel = parcelProvider()
        val snap = baseParcel?.let { PcParcelSnapshot.fromBase(it) }
        permissions = PcParcelPermissions.evaluate(
            connectionState = connectionStateProvider(),
            parcel = snap,
            region = regionProvider(),
            selfId = selfIdProvider(),
            groups = groupsProvider(),
        )
        if (snap != null) {
            reconcileParcel(snap)
        } else {
            updateControlsState()
        }
        refreshMusicControls()
    }

    private fun renderDraftToWidgets() {
        val d = draft ?: return
        syncingFields = true
        try {
            if (nameField.text != d.name) nameField.text = d.name
            if (descArea.text != d.description) descArea.text = d.description
            if (musicUrlField.text != d.musicUrl) musicUrlField.text = d.musicUrl
            if (mediaUrlField.text != d.mediaUrl) mediaUrlField.text = d.mediaUrl
            if (autoReturnField.text != d.autoReturnText) autoReturnField.text = d.autoReturnText
            if (passPriceField.text != d.passPriceText) passPriceField.text = d.passPriceText
            if (passHoursField.text != d.passHoursText) passHoursField.text = d.passHoursText

            cbFly.isSelected = (d.flags and PcParcelFlags.ALLOW_FLY) != 0L
            cbScripts.isSelected = (d.flags and PcParcelFlags.ALLOW_OTHER_SCRIPTS) != 0L
            cbCreateObjects.isSelected = (d.flags and PcParcelFlags.CREATE_OBJECTS) != 0L
            cbGroupObjects.isSelected = (d.flags and PcParcelFlags.ALLOW_GROUP_OBJECTS) != 0L
            cbLandmark.isSelected = (d.flags and PcParcelFlags.ALLOW_LANDMARK) != 0L
            cbDamage.isSelected = (d.flags and PcParcelFlags.ALLOW_DAMAGE) != 0L
            cbRestrictPush.isSelected = (d.flags and PcParcelFlags.RESTRICT_PUSHOBJECT) != 0L
            cbShowSearch.isSelected = (d.flags and PcParcelFlags.SHOW_DIRECTORY) != 0L
            cbVoice.isSelected = (d.flags and PcParcelFlags.ALLOW_VOICE_CHAT) != 0L
            cbEstateVoice.isSelected = (d.flags and PcParcelFlags.USE_ESTATE_VOICE_CHAN) != 0L
            cbMature.isSelected = (d.flags and PcParcelFlags.MATURE_PUBLISH) != 0L

            landingTypeCombo.selectedIndex = PcParcelLandingType.entries.indexOf(d.landingType).coerceAtLeast(0)
            landingXField.text = d.landingLocation.x.toInt().toString()
            landingYField.text = d.landingLocation.y.toInt().toString()
            landingZField.text = d.landingLocation.z.toInt().toString()

            val b = d.baseline
            generalMetaLabel.text = PcStrings.desktopFmt(
                "Area: {0} m²  ·  Owner: {1}  ·  Sale: {2}",
                PcLandCommerceDefaults.formatWholeNumber(b.areaSqm),
                if (b.isGroupOwned) "Group (${b.groupId ?: "—"})" else (b.ownerId?.toString() ?: "—"),
                if (b.isForSale) "For Sale (L$${PcLandCommerceDefaults.formatWholeNumber(b.salePrice)})" else "Not for sale",
            )
            mediaMetaLabel.text = PcStrings.desktopFmt(
                "Media type: {0}  ·  Size: {1}×{2}  ·  Auto-scale: {3}  ·  Loop: {4}",
                b.mediaType.ifBlank { "—" },
                b.mediaWidth,
                b.mediaHeight,
                if (b.mediaAutoScale) "Yes" else "No",
                if (b.mediaLoop) "Yes" else "No",
            )
            primSummaryLabel.text = PcStrings.desktopFmt(
                "Prims: {0} / {1}  (Owner: {2}, Group: {3}, Other: {4})",
                b.totalPrims?.toString() ?: "—",
                b.maxPrims?.toString() ?: "—",
                b.ownerPrims?.toString() ?: "—",
                b.groupPrims?.toString() ?: "—",
                b.otherPrims?.toString() ?: "—",
            )
        } finally {
            syncingFields = false
        }
    }

    private fun updateControlsState() {
        val regionName = regionProvider()?.name.orEmpty().ifBlank { "not connected" }
        val parcelName = draft?.name?.ifBlank { "Unnamed Parcel" } ?: "No parcel"
        titleLabel.text = PcStrings.desktopFmt("PARCEL · 1050 — {0} ({1})", parcelName, regionName)
        permissionLabel.text = permissions.statusSummary

        val d = draft
        val dirty = d?.hasDirtyFields == true
        dirtyBadgeLabel.text = if (d != null && dirty) {
            PcStrings.desktopFmt("Unsaved changes ({0} field(s)) — press Ctrl+S or Apply Changes.", d.dirtyFields.size)
        } else {
            ""
        }
        conflictBanner.isVisible = d?.serverChangedWhileDirty == true
        switchBanner.isVisible = d?.pendingParcelSwitch != null

        val canEdit = permissions.canEditMetadata
        listOf(
            nameField, musicUrlField, mediaUrlField, landingXField, landingYField, landingZField,
            passPriceField, passHoursField,
        ).forEach { it.isEditable = canEdit }
        descArea.isEditable = canEdit
        listOf(
            cbFly, cbScripts, cbCreateObjects, cbGroupObjects, cbLandmark, cbDamage,
            cbRestrictPush, cbShowSearch, cbVoice, cbEstateVoice, cbMature, landingTypeCombo,
        ).forEach { it.isEnabled = canEdit }

        applyButton.isEnabled = canEdit && dirty
        revertButton.isEnabled = dirty

        autoReturnField.isEditable = permissions.canReturnObjects
        applyAutoReturnButton.isEnabled = permissions.canReturnObjects
        returnOwnerButton.isEnabled = permissions.canReturnObjects
        returnGroupButton.isEnabled = permissions.canReturnObjects
        returnOtherButton.isEnabled = permissions.canReturnObjects

        addAllowButton.isEnabled = permissions.canManageAccess
        removeAllowButton.isEnabled = permissions.canManageAccess
        timedBanButton.isEnabled = permissions.canManageAccess
        removeBanButton.isEnabled = permissions.canManageAccess

        buyLandButton.isEnabled = permissions.connected && permissions.hasParcel
        sellLandButton.isEnabled = permissions.canSetSale

        subdivideButton.isEnabled = permissions.canSubdivideOrJoin
        joinButton.isEnabled = permissions.canSubdivideOrJoin
        applyTerraformButton.isEnabled = permissions.canTerraform
    }

    private fun applyDirtyChanges() {
        val d = draft ?: return
        val mask = d.dirtyUpdateFlags()
        if (mask == 0L) return
        val res = gateway.updateParcelProperties(d, mask)
        if (res.accepted) {
            draft = d.clearDirtyForUpdateFlags(mask)
        }
        onStatus(res.message)
        updateControlsState()
    }

    private fun openBuyLandDialog() {
        PcBuyLandDialog(
            owner = owner,
            parcel = draft?.baseline,
            selfId = selfIdProvider(),
            currentBalance = balanceProvider(),
            groups = groupsProvider(),
            covenant = covenant.copy(estateName = regionProvider()?.name.orEmpty()),
            gateway = gateway,
            onStatus = onStatus,
        ).isVisible = true
    }

    private fun openSellLandDialog() {
        PcSellLandDialog(
            owner = owner,
            parcel = draft?.baseline,
            selfId = selfIdProvider(),
            groups = groupsProvider(),
            isEstateManager = permissions.isEstateManager,
            gateway = gateway,
            onStatus = onStatus,
        ).isVisible = true
    }

    private fun openEstateAdminDialog() {
        PcEstateAdminDialog(
            owner = owner,
            regionName = regionProvider()?.name.orEmpty(),
            canManageEstate = permissions.isEstateManager,
            covenant = covenant.copy(estateName = regionProvider()?.name.orEmpty()),
            gateway = gateway,
            onStatus = onStatus,
        ).isVisible = true
    }

    private fun refreshExperiencesTable() {
        val filter = PcExperienceListFilter.entries.getOrElse(expFilterCombo.selectedIndex) { PcExperienceListFilter.ALLOWED }
        val items = experienceStore.state.itemsFor(filter)
        expModel.rows = filterExperienceItems(items, expSearchField.text)
        updateSelectedExperienceDetail()
    }

    private fun selectedExperience(): PcExperienceDisplayItem? {
        val viewRow = expTable.selectedRow
        if (viewRow < 0) return null
        val modelRow = expTable.convertRowIndexToModel(viewRow)
        return expModel.rows.getOrNull(modelRow)
    }

    private fun updateSelectedExperienceDetail() {
        val item = selectedExperience()
        expAllowButton.isEnabled = item != null && !item.isAllowed
        expBlockButton.isEnabled = item != null && item.isAllowed
        expForgetButton.isEnabled = item != null
        expDetailArea.text = if (item == null) {
            PcStrings.desktop("Select an Experience to inspect its owner, description, and SLURL, or manage Allow/Block/Forget status.")
        } else {
            buildString {
                appendLine("Experience: ${item.displayTitle}")
                appendLine("Owner: ${item.displayOwner}")
                appendLine("SLURL: ${item.displaySlurl}")
                if (item.displayDescription.isNotBlank()) {
                    appendLine()
                    append(item.displayDescription)
                }
            }
        }
    }

    private fun applyExperienceAction(action: PcAgentExperienceAction) {
        val item = selectedExperience() ?: return
        val next = experienceStore.applyAction(item.experienceId, action)
        val xml = next.lastUpdatePayloadXml.orEmpty()
        val res = gateway.updateAgentExperiences(xml, item.experienceId, action)
        onStatus(res.message)
        refreshExperiencesTable()
    }

    companion object {
        private fun copyToClipboard(text: String) {
            runCatching {
                val sel = java.awt.datatransfer.StringSelection(text)
                Toolkit.getDefaultToolkit().systemClipboard.setContents(sel, null)
            }
        }

        private fun openExternalBrowser(uri: java.net.URI) {
            Thread({
                runCatching {
                    if (java.awt.Desktop.isDesktopSupported()) {
                        val desktop = java.awt.Desktop.getDesktop()
                        if (desktop.isSupported(java.awt.Desktop.Action.BROWSE)) {
                            desktop.browse(uri)
                        }
                    }
                }.onFailure { e ->
                    AppLog.error("parcel admin panel: failed to open media URL in browser", e)
                }
            }, "linkpoint-open-media-browser").apply { isDaemon = true }.start()
        }
    }
}
