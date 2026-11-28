package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.UrlConnectionHttp
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceEngine
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.util.UUID
import javax.swing.*
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Linkpoint PC — Milestone 1+2 bridge app.
 *
 * A small Swing front-end over the linkpoint-base core (the same core code the
 * Android app uses): a login window (grid picker, MFA prompt-and-retry) and a
 * session window with local chat, IM conversations, friends with live
 * presence, nearby people, pending offers (friend requests and teleport
 * lures), groups, and the L$ balance. This is a functional bridge that runs
 * on Windows today; the native C++ / WinUI 3 shell in this repo remains the
 * destination and replaces it milestone by milestone.
 *
 * The password is held only in memory for the duration of a login call; the
 * core hashes it before anything goes on the wire, and nothing here stores or
 * logs it.
 */

val LOCAL_GRID = Grid("local", "Local OpenSim (127.0.0.1:9000)", "http://127.0.0.1:9000/")
const val CUSTOM_LABEL = "Custom grid URI…"
val PICKER_GRIDS = listOf(Grid.AGNI, Grid.OSGRID, LOCAL_GRID)

fun gridForSelection(label: String?, customUrl: String): Grid = when (label) {
    CUSTOM_LABEL -> Grid("custom", "Custom grid", customUrl.trim().ifEmpty { LOCAL_GRID.loginUrl })
    else -> PICKER_GRIDS.firstOrNull { it.label == label } ?: Grid.AGNI
}

fun platformVersion(): String = "${System.getProperty("os.name")} ${System.getProperty("os.version")}".trim()

private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val http = UrlConnectionHttp()

/**
 * Install a voice media engine on the core's voice controller, the
 * M5.1 deferred way: the engine is created by [makeEngine] only when
 * this is called (after login, from the session window), and any
 * failure — a constructor throw, a class-init error from the native
 * library — is logged and reported as null with the controller left
 * engine-less, so voice simply stays disabled. The grid key feeds the
 * core's STUN defaults, which are Second Life hosts, so only the
 * Linden grids pass theirs through. Covered by --selftest.
 */
internal fun <E : VoiceEngine> installVoiceEngine(
    voice: VoiceController,
    gridKey: String,
    makeEngine: () -> E,
): E? {
    val engine = guarded("voice engine install") { makeEngine() } ?: return null
    voice.engine = engine
    voice.gridKey = gridKey.takeIf { it == Grid.AGNI.key || it == Grid.ADITI.key }
    return engine
}

fun main(args: Array<String>) {
    if ("--selftest" in args) {
        kotlin.system.exitProcess(SelfTest.run())
    }
    // Crash evidence first (M5.1): an uncaught-exception handler plus a
    // plain log file in the app folder, so a failure after the login
    // window closes is written down instead of vanishing with javaw.
    AppLog.install()
    AppLog.info(
        "Linkpoint PC starting (os=${System.getProperty("os.name")} ${System.getProperty("os.version")}, " +
            "java=${System.getProperty("java.version")})",
    )
    SwingUtilities.invokeLater {
        guarded("login window") { LoginWindow().show() }
            ?: run {
                JOptionPane.showMessageDialog(
                    null,
                    "Linkpoint could not open the login window.\nDetails are in linkpoint-pc.log, next to the app.",
                    "Linkpoint",
                    JOptionPane.ERROR_MESSAGE,
                )
                kotlin.system.exitProcess(1)
            }
    }
}

class LoginWindow {
    private var config = AppConfig.load()
    private val frame = JFrame("Linkpoint — Log in")
    private val usernameField = JTextField(24)
    private val passwordField = JPasswordField(24)
    private val gridCombo = JComboBox((PICKER_GRIDS.map { it.label } + CUSTOM_LABEL).toTypedArray())
    private val customUrlField = JTextField(24)
    private val statusLabel = JLabel(" ")
    private val loginButton = JButton("Log in")

    fun show() {
        usernameField.text = config.username
        gridCombo.selectedItem = PICKER_GRIDS.firstOrNull { it.key == config.gridKey }?.label
            ?: if (config.gridKey == "custom") CUSTOM_LABEL else Grid.AGNI.label
        customUrlField.text = config.customUrl
        customUrlField.isEnabled = gridCombo.selectedItem == CUSTOM_LABEL
        gridCombo.addActionListener { customUrlField.isEnabled = gridCombo.selectedItem == CUSTOM_LABEL }

        val form = JPanel(GridBagLayout())
        fun row(y: Int, label: String, field: JComponent) {
            val c = GridBagConstraints()
            c.insets = Insets(4, 8, 4, 8); c.anchor = GridBagConstraints.WEST
            c.gridx = 0; c.gridy = y; form.add(JLabel(label), c)
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1.0; form.add(field, c)
        }
        row(0, "Avatar name", usernameField)
        row(1, "Password", passwordField)
        row(2, "Grid", gridCombo)
        row(3, "Custom URI", customUrlField)
        loginButton.addActionListener { startLogin() }
        frame.rootPane.defaultButton = loginButton

        val south = JPanel(BorderLayout())
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(loginButton, BorderLayout.EAST)

        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.contentPane.layout = BorderLayout()
        frame.add(form, BorderLayout.CENTER)
        frame.add(south, BorderLayout.SOUTH)
        frame.preferredSize = Dimension(460, 230)
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        AppLog.info("login window open")
    }

    private fun setBusy(busy: Boolean, status: String) {
        loginButton.isEnabled = !busy
        usernameField.isEnabled = !busy
        passwordField.isEnabled = !busy
        gridCombo.isEnabled = !busy
        statusLabel.text = status
    }

    private fun startLogin() {
        val username = usernameField.text.trim()
        val password = String(passwordField.password)
        passwordField.text = ""
        if (username.isEmpty() || password.isEmpty()) {
            statusLabel.text = "Enter your avatar name and password."
            return
        }
        val grid = gridForSelection(gridCombo.selectedItem as? String, customUrlField.text)
        setBusy(true, "Contacting the login server…")
        // Step logging for crash evidence: grid and avatar name only —
        // the password is never logged, here or anywhere.
        AppLog.info("login submitted (grid=${grid.key}, user=$username)")
        appScope.launch {
            var mfaToken = ""
            var attempts = 0
            while (true) {
                attempts++
                val req = LoginRequest(
                    grid = grid,
                    username = username,
                    password = password,
                    mfaToken = mfaToken,
                    mfaHash = if (mfaToken.isEmpty()) config.mfaHash else "",
                    deviceId = config.deviceId,
                    platformVersion = platformVersion(),
                )
                try {
                    val result = LoginClient.login(http, req)
                    AppLog.info("login response: success (${result.fullName})")
                    onLoggedIn(grid, username, result)
                    return@launch
                } catch (e: LoginFailure) {
                    AppLog.info("login response: failure (${e.message})")
                    if (e.mfaRequired && attempts <= 3) {
                        val token = promptForMfa(e.message)
                        if (token == null) {
                            SwingUtilities.invokeLater { setBusy(false, "Login cancelled.") }
                            return@launch
                        }
                        mfaToken = token
                        SwingUtilities.invokeLater { statusLabel.text = "Sending the multi-factor code…" }
                        continue
                    }
                    SwingUtilities.invokeLater { setBusy(false, e.message) }
                    return@launch
                } catch (e: Exception) {
                    AppLog.error("login attempt failed with an unexpected exception", e)
                    SwingUtilities.invokeLater {
                        setBusy(false, "Login failed: ${e.message ?: e.javaClass.simpleName}")
                    }
                    return@launch
                }
            }
        }
    }

    private fun promptForMfa(message: String): String? {
        val answer = arrayOfNulls<String>(1)
        val latch = java.util.concurrent.CountDownLatch(1)
        SwingUtilities.invokeLater {
            answer[0] = JOptionPane.showInputDialog(
                frame, message, "Multi-factor authentication", JOptionPane.PLAIN_MESSAGE,
            )?.trim()?.ifEmpty { null }
            latch.countDown()
        }
        latch.await()
        return answer[0]
    }

    private fun onLoggedIn(grid: Grid, username: String, result: LoginResult) {
        config = config.copy(
            gridKey = grid.key,
            customUrl = if (grid.key == "custom") grid.loginUrl else config.customUrl,
            username = username,
            mfaHash = result.mfaHash ?: config.mfaHash,
        )
        config.save()
        SwingUtilities.invokeLater {
            // M5.1 hardening: build and show the session window FIRST and
            // dispose the login window only once the session window is
            // really up. Before this, the login window was disposed first
            // and any failure while the session window was being built
            // (a native library failing to load, a tab that would not
            // construct) left no window at all and no trace — the app
            // simply vanished at login. Now the failure is logged, the
            // login window stays, and the status line says where to look.
            val window = guarded("session window") { SessionWindow(result, grid.key).apply { show() } }
            if (window != null) {
                AppLog.info("session window open")
                frame.dispose()
            } else {
                setBusy(false, "Logged in, but the session window failed to open — see linkpoint-pc.log next to the app.")
            }
        }
    }
}

class SessionWindow(
    private val loginResult: LoginResult,
    private val gridKey: String = Grid.AGNI.key,
) {
    private val frame = JFrame("Linkpoint — ${loginResult.fullName}")
    private val session = ViewerSession(http, appScope)
    private val headerLabel = JLabel("Connecting…")
    private val statusLabel = JLabel(" ")
    private val refreshBalanceButton = JButton("Refresh L$")
    private val logoutButton = JButton("Log out")
    private val tabs = JTabbedPane()

    // Text styles for the chat panes.
    private val normalAttrs = SimpleAttributeSet()
    private val systemAttrs = SimpleAttributeSet().apply {
        StyleConstants.setItalic(this, true)
        StyleConstants.setForeground(this, Color.GRAY)
    }
    private val objectAttrs = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, Color(0x1F, 0x4E, 0x79))
    }
    private val outgoingAttrs = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, Color(0x1E, 0x6B, 0x2E))
    }

    // Local chat tab.
    private val localChatPane = JTextPane()
    private val sayField = JTextField()
    private val sayButton = JButton("Say")
    private var shownLocalIds = HashSet<Long>()

    // IM tab.
    private val conversationModel = DefaultListModel<ConversationSummary>()
    private val conversationList = JList(conversationModel)
    private val imTranscript = JTextPane()
    private val imField = JTextField()
    private val imSendButton = JButton("Send IM")
    private val newImField = JTextField()
    private val newImButton = JButton("Open")
    private var selectedPartner: UUID? = null
    private val manualPartners = LinkedHashSet<UUID>()
    private var updatingConversations = false

    // Friends tab.
    private val friendsModel = DefaultListModel<Friend>()
    private val friendsList = JList(friendsModel)
    private val friendImButton = JButton("IM")
    private val friendTeleportButton = JButton("Offer teleport")
    private val friendUuidField = JTextField()
    private val friendMessageField = JTextField("Would you like to be my friend?")
    private val friendRequestButton = JButton("Send friend request")

    // Nearby tab.
    private val nearbyModel = DefaultListModel<NearbyAvatar>()
    private val nearbyList = JList(nearbyModel)
    private val nearbyImButton = JButton("IM")
    private val nearbyFriendButton = JButton("Friend request")
    private val nearbyTeleportButton = JButton("Offer teleport")

    // Offers tab.
    private val offersModel = DefaultListModel<PendingOffer>()
    private val offersList = JList(offersModel)
    private val offerDetailArea = JTextArea()
    private val acceptOfferButton = JButton("Accept")
    private val declineOfferButton = JButton("Decline")
    private var offersTabIndex = -1

    // Groups tab (list only — the core has no group chat yet).
    private val groupsModel = DefaultListModel<GroupInfo>()
    private val groupsList = JList(groupsModel)

    // 3D view tab (Milestone 3): created in show(), stopped on logout/close.
    private var view3d: View3DPanel? = null

    // Sound (Milestone 4 Phase A): the core's SoundScene over the app's Java Sound backend.
    private var soundScene: SoundScene? = null
    private var soundBackend: JavaSoundBackend? = null
    private val soundEnabledBox = JCheckBox("Sound")
    private val soundVolumeSlider = JSlider(0, 100, 80)
    private val soundStatusLabel = JLabel(" ")

    // Voice tab (Milestone 4 Phase B). The media engine itself is
    // installed after the window is up — see scheduleVoiceEngineInstall.
    private var voicePanel: VoicePanel? = null
    private var voiceEngine: WebRtcVoiceEngine? = null

    fun show() {
        // ---- Local chat tab -------------------------------------------------
        localChatPane.isEditable = false
        val sayRow = JPanel(BorderLayout())
        sayRow.add(sayField, BorderLayout.CENTER)
        sayRow.add(sayButton, BorderLayout.EAST)
        val localTab = JPanel(BorderLayout())
        localTab.add(JScrollPane(localChatPane), BorderLayout.CENTER)
        localTab.add(sayRow, BorderLayout.SOUTH)
        tabs.addTab("Local chat", localTab)

        // ---- IM tab ----------------------------------------------------------
        conversationList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        conversationList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val s = value as? ConversationSummary
                text = if (s == null) "" else {
                    val snippet = s.lastText.take(40)
                    if (s.messageCount == 0) s.title else "${s.title} — $snippet"
                }
                return c
            }
        }
        conversationList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || updatingConversations) return@addListSelectionListener
            val s = conversationList.selectedValue ?: return@addListSelectionListener
            selectedPartner = s.partnerId
            renderImTranscript()
        }
        imTranscript.isEditable = false
        val imSendRow = JPanel(BorderLayout())
        imSendRow.add(imField, BorderLayout.CENTER)
        imSendRow.add(imSendButton, BorderLayout.EAST)
        val imRight = JPanel(BorderLayout())
        imRight.add(JScrollPane(imTranscript), BorderLayout.CENTER)
        imRight.add(imSendRow, BorderLayout.SOUTH)
        val newImRow = JPanel(BorderLayout())
        newImRow.add(JLabel("Avatar UUID: "), BorderLayout.WEST)
        newImRow.add(newImField, BorderLayout.CENTER)
        newImRow.add(newImButton, BorderLayout.EAST)
        val imLeft = JPanel(BorderLayout())
        imLeft.add(JScrollPane(conversationList), BorderLayout.CENTER)
        imLeft.add(newImRow, BorderLayout.SOUTH)
        imLeft.preferredSize = Dimension(280, 0)
        val imTab = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, imLeft, imRight)
        tabs.addTab("Messages", imTab)

        // ---- Friends tab ------------------------------------------------------
        friendsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        friendsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? Friend)?.let { text = friendLine(it) }
                return c
            }
        }
        val friendActions = JPanel(FlowLayout(FlowLayout.LEFT))
        friendActions.add(friendImButton)
        friendActions.add(friendTeleportButton)
        val friendRequestForm = JPanel(GridBagLayout())
        fun frow(y: Int, label: String, field: JComponent, button: JButton?) {
            val c = GridBagConstraints()
            c.insets = Insets(3, 6, 3, 6); c.anchor = GridBagConstraints.WEST
            c.gridx = 0; c.gridy = y; friendRequestForm.add(JLabel(label), c)
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1.0; friendRequestForm.add(field, c)
            if (button != null) { c.gridx = 2; c.fill = GridBagConstraints.NONE; c.weightx = 0.0; friendRequestForm.add(button, c) }
        }
        frow(0, "Avatar UUID", friendUuidField, friendRequestButton)
        frow(1, "Message", friendMessageField, null)
        val friendsSouth = JPanel(BorderLayout())
        friendsSouth.add(friendActions, BorderLayout.NORTH)
        friendsSouth.add(friendRequestForm, BorderLayout.SOUTH)
        val friendsTab = JPanel(BorderLayout())
        friendsTab.add(JScrollPane(friendsList), BorderLayout.CENTER)
        friendsTab.add(friendsSouth, BorderLayout.SOUTH)
        tabs.addTab("Friends", friendsTab)

        // ---- Nearby tab --------------------------------------------------------
        nearbyList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        nearbyList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? NearbyAvatar)?.let { text = nearbyLine(it) }
                return c
            }
        }
        val nearbyActions = JPanel(FlowLayout(FlowLayout.LEFT))
        nearbyActions.add(nearbyImButton)
        nearbyActions.add(nearbyFriendButton)
        nearbyActions.add(nearbyTeleportButton)
        val nearbyTab = JPanel(BorderLayout())
        nearbyTab.add(JScrollPane(nearbyList), BorderLayout.CENTER)
        nearbyTab.add(nearbyActions, BorderLayout.SOUTH)
        tabs.addTab("Nearby", nearbyTab)

        // ---- Offers tab ---------------------------------------------------------
        offersList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        offersList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PendingOffer)?.let { text = offerTitle(it) }
                return c
            }
        }
        offersList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            updateOfferDetail()
        }
        offerDetailArea.isEditable = false
        offerDetailArea.lineWrap = true
        offerDetailArea.wrapStyleWord = true
        val offerButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        offerButtons.add(acceptOfferButton)
        offerButtons.add(declineOfferButton)
        val offersSplit = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(offersList), JScrollPane(offerDetailArea))
        offersSplit.dividerLocation = 280
        val offersTab = JPanel(BorderLayout())
        offersTab.add(offersSplit, BorderLayout.CENTER)
        offersTab.add(offerButtons, BorderLayout.SOUTH)
        tabs.addTab("Offers", offersTab)
        offersTabIndex = tabs.indexOfTab("Offers")

        // ---- Groups tab -----------------------------------------------------------
        groupsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? GroupInfo)?.let {
                    text = "${it.name} — group notices ${if (it.acceptNotices) "on" else "off"}"
                }
                return c
            }
        }
        val groupsTab = JPanel(BorderLayout())
        groupsTab.add(JScrollPane(groupsList), BorderLayout.CENTER)
        groupsTab.add(
            JLabel("Group chat is not in the core yet — this is your groups list only."),
            BorderLayout.SOUTH,
        )
        tabs.addTab("Groups", groupsTab)

        // ---- 3D view tab ------------------------------------------------------------
        // Guarded (M5.1): constructing the panel creates its LWJGL canvas,
        // whose platform class loads the LWJGL native library during class
        // initialisation — on this thread, while the window is being built.
        // If that load ever fails on a given machine, the tab degrades to a
        // note and the rest of the session window still opens, instead of
        // the failure escaping show() and taking the whole login with it.
        val panel3d = guarded("3D view") { View3DPanel(session, http, appScope) }
        if (panel3d != null) {
            view3d = panel3d
            tabs.addTab("3D view", panel3d)
            panel3d.start()
        } else {
            tabs.addTab(
                "3D view",
                JLabel("The 3D view could not start on this machine — see linkpoint-pc.log next to the app. Everything else works."),
            )
        }

        // ---- Sound (M4 Phase A): the core's SoundScene over the app's backend ---------
        val prefs = AppConfig.load()
        val soundFetcher = SoundFetcher(http, appScope, { session.capabilities.value["ViewerAsset"] })
        val backend = JavaSoundBackend(soundFetcher, outputDevice = { AppConfig.load().outputDevice.takeIf { it.isNotBlank() } })
        val scene = SoundScene(backend, soundFetcher)
        backend.onFinished = { ch -> scene.onChannelFinished(ch) }
        scene.masterVolume = prefs.soundVolume / 100f
        scene.enabled = prefs.soundEnabled
        soundBackend = backend
        soundScene = scene
        soundEnabledBox.isSelected = prefs.soundEnabled
        soundVolumeSlider.value = prefs.soundVolume
        soundStatusLabel.text = soundStatusText()

        // ---- Voice tab (M4 Phase B, engine wired in M5, deferred in M5.1) ---------------
        // The panel is built WITHOUT an engine. The engine — the app's half
        // of the core's voice stack — is installed only after this window
        // is up and the session is connecting (scheduleVoiceEngineInstall,
        // below), so nothing voice-related is constructed or class-loaded
        // on the login path at all. Until the install lands, the panel
        // honestly reports that no engine is installed; if the install
        // fails, voice stays disabled with a visible note and the session
        // is unaffected. gridKey feeds the core's STUN defaults, which are
        // Second Life hosts, so only the Linden grids pass theirs through.
        val voice = VoicePanel(
            session,
            null,
            prefs.inputDevice.takeIf { it.isNotBlank() },
            prefs.outputDevice.takeIf { it.isNotBlank() },
        ) { input, output ->
            AppConfig.load().copy(inputDevice = input ?: "", outputDevice = output ?: "").save()
            voiceEngine?.applyDeviceChoices()
        }
        voicePanel = voice
        tabs.addTab("Voice", voice)

        // ---- Frame -----------------------------------------------------------------
        val headerButtons = JPanel(FlowLayout(FlowLayout.RIGHT))
        headerButtons.add(refreshBalanceButton)
        headerButtons.add(logoutButton)
        val header = JPanel(BorderLayout())
        header.add(headerLabel, BorderLayout.WEST)
        header.add(headerButtons, BorderLayout.EAST)
        val soundStrip = JPanel(FlowLayout(FlowLayout.LEFT))
        soundStrip.add(soundEnabledBox)
        soundStrip.add(JLabel("Volume"))
        soundVolumeSlider.preferredSize = Dimension(140, 24)
        soundStrip.add(soundVolumeSlider)
        soundStrip.add(soundStatusLabel)
        val north = JPanel(BorderLayout())
        north.add(header, BorderLayout.NORTH)
        north.add(soundStrip, BorderLayout.SOUTH)

        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent) {
                view3d?.stop()
                stopAudio()
                appScope.launch {
                    runCatching { session.logout() }
                    SwingUtilities.invokeLater { kotlin.system.exitProcess(0) }
                }
            }
        })
        frame.contentPane.layout = BorderLayout()
        frame.add(north, BorderLayout.NORTH)
        frame.add(tabs, BorderLayout.CENTER)
        frame.add(statusLabel, BorderLayout.SOUTH)
        frame.preferredSize = Dimension(880, 560)
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true

        wireActions()
        collectSession()
        scheduleVoiceEngineInstall()
    }

    /**
     * Install the voice media engine now that login has completed and
     * the session window is up (M5.1). Runs on the event thread after
     * show(); any failure — including a class-init error from the
     * engine's native library — disables voice with a visible note in
     * the Voice tab and is written to the log. It can never take the
     * session down: the install goes through [guarded].
     */
    private fun scheduleVoiceEngineInstall() {
        SwingUtilities.invokeLater {
            val engine = installVoiceEngine(session.voice, gridKey) {
                WebRtcVoiceEngine(
                    inputDeviceName = { AppConfig.load().inputDevice.takeIf { it.isNotBlank() } },
                    outputDeviceName = { AppConfig.load().outputDevice.takeIf { it.isNotBlank() } },
                )
            }
            if (engine != null) {
                voiceEngine = engine
                voicePanel?.setEngine(engine)
                AppLog.info("voice engine installed")
            } else {
                voicePanel?.setEngineUnavailable(
                    "The voice engine could not be loaded on this machine, so voice is disabled — see linkpoint-pc.log next to the app.",
                )
            }
        }
    }

    private fun wireActions() {
        sayButton.addActionListener { say() }
        sayField.addActionListener { say() }
        imSendButton.addActionListener { sendIm() }
        imField.addActionListener { sendIm() }
        newImButton.addActionListener {
            val id = parseUuid(newImField.text)
            if (id == null) {
                statusLabel.text = "That is not a valid avatar UUID."
            } else {
                openConversation(id)
            }
        }
        friendImButton.addActionListener {
            friendsList.selectedValue?.let { openConversation(it.id) }
                ?: run { statusLabel.text = "Pick a friend first." }
        }
        friendTeleportButton.addActionListener {
            val f = friendsList.selectedValue
            if (f == null) statusLabel.text = "Pick a friend first." else offerTeleportTo(f.id)
        }
        friendRequestButton.addActionListener {
            val id = parseUuid(friendUuidField.text)
            if (id == null) {
                statusLabel.text = "Enter a valid avatar UUID for the friend request."
            } else {
                sendFriendRequestTo(id, friendMessageField.text)
            }
        }
        nearbyImButton.addActionListener {
            nearbyList.selectedValue?.let { openConversation(it.id) }
                ?: run { statusLabel.text = "Pick someone nearby first." }
        }
        nearbyFriendButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) statusLabel.text = "Pick someone nearby first." else sendFriendRequestTo(a.id, "Would you like to be my friend?")
        }
        nearbyTeleportButton.addActionListener {
            val a = nearbyList.selectedValue
            if (a == null) statusLabel.text = "Pick someone nearby first." else offerTeleportTo(a.id)
        }
        acceptOfferButton.addActionListener {
            val offer = offersList.selectedValue
            if (offer == null) {
                statusLabel.text = "Pick an offer first."
            } else {
                runSessionAction("${offerKindLabel(offer)} accepted") { session.acceptOffer(offer) }
            }
        }
        declineOfferButton.addActionListener {
            val offer = offersList.selectedValue
            if (offer == null) {
                statusLabel.text = "Pick an offer first."
            } else {
                runSessionAction("${offerKindLabel(offer)} declined") { session.declineOffer(offer) }
            }
        }
        refreshBalanceButton.addActionListener {
            runSessionAction("Balance refresh requested") { session.refreshBalance() }
        }
        soundEnabledBox.addActionListener {
            val on = soundEnabledBox.isSelected
            soundScene?.enabled = on
            if (!on) soundScene?.stopAll()
            AppConfig.load().copy(soundEnabled = on).save()
            soundStatusLabel.text = soundStatusText()
        }
        soundVolumeSlider.addChangeListener {
            soundScene?.masterVolume = soundVolumeSlider.value / 100f
            if (!soundVolumeSlider.valueIsAdjusting) {
                AppConfig.load().copy(soundVolume = soundVolumeSlider.value).save()
            }
        }
        logoutButton.addActionListener {
            logoutButton.isEnabled = false
            sayButton.isEnabled = false
            statusLabel.text = "Logging out…"
            view3d?.stop()
            stopAudio()
            appScope.launch {
                runCatching { session.logout() }
                SwingUtilities.invokeLater {
                    frame.dispose()
                    LoginWindow().show()
                }
            }
        }
    }

    private fun soundStatusText(): String {
        val scene = soundScene ?: return " "
        if (!scene.enabled) return "Sound off"
        val n = soundBackend?.activeCount ?: 0
        return if (n == 0) "Sound on" else "Sound on · $n playing"
    }

    /** One sound-scene evaluation: the listener stands where the avatar stands, facing its way. */
    private fun tickSound() {
        val scene = soundScene ?: return
        val selfId = session.selfId ?: return
        val self = session.scene.findByFullId(selfId) ?: return
        val (pos, rot) = session.scene.worldTransform(self) ?: return
        val forward = rot.rotate(app.linkpoint.core.scene.Vec3(1f, 0f, 0f))
        scene.tick(Listener(pos, forward), session.scene)
        val text = soundStatusText()
        SwingUtilities.invokeLater { if (soundStatusLabel.text != text) soundStatusLabel.text = text }
    }

    private fun stopAudio() {
        voicePanel?.stop()
        runCatching { soundScene?.stopAll() }
        runCatching { soundBackend?.shutdown() }
    }

    private fun collectSession() {
        appScope.launch {
            try {
                session.connect(loginResult)
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    statusLabel.text = "Connection failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        appScope.launch {
            session.soundEvents.collect { e -> soundScene?.onEvent(e) }
        }
        appScope.launch {
            while (true) {
                runCatching { tickSound() }
                kotlinx.coroutines.delay(120)
            }
        }
        appScope.launch {
            session.state.collect { state ->
                SwingUtilities.invokeLater {
                    statusLabel.text = when (state) {
                        ConnectionState.CONNECTED -> "Connected."
                        ConnectionState.CONNECTING -> "Connecting to the region…"
                        ConnectionState.LOGGING_OUT -> "Logging out…"
                        ConnectionState.DISCONNECTED -> "Disconnected."
                    }
                    updateHeader()
                }
            }
        }
        appScope.launch { session.region.collect { SwingUtilities.invokeLater { updateHeader() } } }
        appScope.launch { session.balance.collect { SwingUtilities.invokeLater { updateHeader() } } }
        appScope.launch {
            session.chat.collect { entries ->
                SwingUtilities.invokeLater {
                    appendFreshLocalEntries(entries)
                    rebuildConversations()
                }
            }
        }
        appScope.launch {
            session.friends.collect { friends ->
                SwingUtilities.invokeLater {
                    rebuildFriends(friends)
                    rebuildConversations()
                }
            }
        }
        appScope.launch {
            session.nearby.collect { nearby ->
                SwingUtilities.invokeLater {
                    rebuildNearby(nearby)
                    rebuildConversations()
                }
            }
        }
        appScope.launch {
            session.offers.collect { offers ->
                SwingUtilities.invokeLater { rebuildOffers(offers) }
            }
        }
        appScope.launch {
            session.groups.collect { groups ->
                SwingUtilities.invokeLater {
                    groupsModel.clear()
                    groups.forEach { groupsModel.addElement(it) }
                }
            }
        }
        appScope.launch {
            session.notices.collect { notice ->
                val text = when (notice) {
                    is ViewerNotice.Teleport -> notice.text
                    is ViewerNotice.Disconnected -> "Disconnected: ${notice.reason}"
                    is ViewerNotice.Error -> notice.text
                }
                SwingUtilities.invokeLater {
                    statusLabel.text = text
                    appendLocalLine(text, systemAttrs)
                }
            }
        }
    }

    // ---- local chat ------------------------------------------------------------

    private fun appendLocalLine(text: String, attrs: SimpleAttributeSet) {
        val doc = localChatPane.styledDocument
        runCatching { doc.insertString(doc.length, text + "\n", attrs) }
        localChatPane.caretPosition = doc.length
    }

    private fun appendFreshLocalEntries(entries: List<ChatEntry>) {
        val fresh = entries.filter { it.kind != ChatKind.IM && it.id !in shownLocalIds }
        if (fresh.isEmpty()) return
        shownLocalIds.addAll(fresh.map { it.id })
        for (entry in fresh) {
            val attrs = when (entry.kind) {
                ChatKind.SYSTEM -> systemAttrs
                ChatKind.OBJECT_IM -> objectAttrs
                else -> normalAttrs
            }
            appendLocalLine(formatLocalChatLine(entry), attrs)
        }
    }

    // ---- IM conversations --------------------------------------------------------

    private fun openConversation(partner: UUID) {
        manualPartners += partner
        selectedPartner = partner
        rebuildConversations()
        tabs.selectedIndex = tabs.indexOfTab("Messages")
        imField.requestFocusInWindow()
    }

    private fun rebuildConversations() {
        val entries = session.chat.value
        val friends = session.friends.value
        val nearby = session.nearby.value
        var summaries = conversationSummaries(entries, friends, nearby)
        val have = summaries.map { it.partnerId }.toSet()
        val extras = manualPartners.filter { it !in have }.map { p ->
            ConversationSummary(p, conversationDisplayName(p, emptyList(), friends, nearby), "", 0L, 0)
        }
        summaries = summaries + extras
        updatingConversations = true
        try {
            conversationModel.clear()
            summaries.forEach { conversationModel.addElement(it) }
            val sel = selectedPartner
            if (sel != null) {
                val idx = summaries.indexOfFirst { it.partnerId == sel }
                if (idx >= 0) conversationList.selectedIndex = idx
            }
        } finally {
            updatingConversations = false
        }
        renderImTranscript()
    }

    private fun renderImTranscript() {
        val doc = imTranscript.styledDocument
        runCatching {
            doc.remove(0, doc.length)
            val partner = selectedPartner
            if (partner == null) {
                doc.insertString(0, "Pick a conversation, or open one by avatar UUID.\n", systemAttrs)
                return
            }
            val entries = groupImConversations(session.chat.value)[partner].orEmpty()
            if (entries.isEmpty()) {
                doc.insertString(0, "No messages yet — say hello.\n", systemAttrs)
                return
            }
            for (entry in entries) {
                doc.insertString(
                    doc.length,
                    formatImLine(entry, loginResult.fullName) + "\n",
                    if (entry.outgoing) outgoingAttrs else normalAttrs,
                )
            }
            imTranscript.caretPosition = doc.length
        }
    }

    // ---- friends / nearby / offers -------------------------------------------------

    private fun rebuildFriends(friends: List<Friend>) {
        val selectedId = friendsList.selectedValue?.id
        friendsModel.clear()
        friends.forEach { friendsModel.addElement(it) }
        if (selectedId != null) {
            val idx = (0 until friendsModel.size()).firstOrNull { friendsModel.getElementAt(it).id == selectedId }
            if (idx != null) friendsList.selectedIndex = idx
        }
    }

    private fun rebuildNearby(nearby: List<NearbyAvatar>) {
        val selectedId = nearbyList.selectedValue?.id
        nearbyModel.clear()
        nearby.forEach { nearbyModel.addElement(it) }
        if (selectedId != null) {
            val idx = (0 until nearbyModel.size()).firstOrNull { nearbyModel.getElementAt(it).id == selectedId }
            if (idx != null) nearbyList.selectedIndex = idx
        }
    }

    private fun rebuildOffers(offers: List<PendingOffer>) {
        val selected = offersList.selectedValue
        offersModel.clear()
        offers.forEach { offersModel.addElement(it) }
        if (selected != null) {
            val idx = (0 until offersModel.size()).firstOrNull { offersModel.getElementAt(it) == selected }
            if (idx != null) offersList.selectedIndex = idx
        }
        if (offersTabIndex >= 0) {
            tabs.setTitleAt(offersTabIndex, if (offers.isEmpty()) "Offers" else "Offers (${offers.size})")
        }
        updateOfferDetail()
    }

    private fun updateOfferDetail() {
        val offer = offersList.selectedValue
        offerDetailArea.text = when (offer) {
            null -> "Friend requests and teleport offers land here. Pick one to see its message, then Accept or Decline."
            is PendingOffer.Friend ->
                "Friend request from ${offer.fromName}\n\n${offer.text}\n\nAccepting adds them to your friends and sends a calling card, as the core does it."
            is PendingOffer.Lure ->
                "Teleport offer from ${offer.fromName}\n\n${offer.text}\n\nAccepting starts the teleport to where they are."
        }
    }

    // ---- actions ----------------------------------------------------------------------

    private fun runSessionAction(doneStatus: String, action: () -> Unit) {
        try {
            action()
            statusLabel.text = doneStatus
        } catch (e: Exception) {
            statusLabel.text = "Could not: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun sendFriendRequestTo(id: UUID, message: String) {
        runSessionAction("Friend request sent") {
            session.sendFriendRequest(id, message.trim().ifEmpty { "Would you like to be my friend?" })
        }
    }

    private fun offerTeleportTo(id: UUID) {
        runSessionAction("Teleport offer sent") { session.offerTeleport(id) }
    }

    private fun updateHeader() {
        val regionName = session.region.value?.name
        headerLabel.text = buildString {
            append(loginResult.fullName)
            append("  —  ")
            append(if (regionName.isNullOrBlank()) "region …" else regionName)
            session.balance.value?.let { append("  —  L\$").append(it) }
        }
    }

    private fun say() {
        val text = sayField.text
        if (text.isBlank()) return
        try {
            session.sendChat(text)
            sayField.text = ""
        } catch (e: Exception) {
            statusLabel.text = "Could not send: ${e.message ?: "not connected"}"
        }
    }

    private fun sendIm() {
        val partner = selectedPartner
        val text = imField.text
        if (partner == null) {
            statusLabel.text = "Pick or open a conversation first."
            return
        }
        if (text.isBlank()) return
        try {
            session.sendInstantMessage(partner, text)
            imField.text = ""
        } catch (e: Exception) {
            statusLabel.text = "Could not send IM: ${e.message ?: "not connected"}"
        }
    }
}
