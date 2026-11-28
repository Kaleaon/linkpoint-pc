package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginFailure
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.UrlConnectionHttp
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Linkpoint PC — Milestone 1 bridge app.
 *
 * A small Swing front-end over the linkpoint-base core (the same core code the
 * Android app uses): a login window (grid picker, MFA prompt-and-retry) and a
 * session window (agent + region, local chat). This is a functional bridge
 * that proves real grid login on Windows today; the native C++ / WinUI 3 shell
 * in this repo remains the destination and replaces it milestone by milestone.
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

fun main(args: Array<String>) {
    if ("--selftest" in args) {
        kotlin.system.exitProcess(SelfTest.run())
    }
    SwingUtilities.invokeLater { LoginWindow().show() }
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
                    onLoggedIn(grid, username, result)
                    return@launch
                } catch (e: LoginFailure) {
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
            frame.dispose()
            SessionWindow(result).show()
        }
    }
}

class SessionWindow(private val loginResult: LoginResult) {
    private val frame = JFrame("Linkpoint — ${loginResult.fullName}")
    private val session = ViewerSession(http, appScope)
    private val headerLabel = JLabel("Connecting…")
    private val statusLabel = JLabel(" ")
    private val chatArea = JTextArea()
    private val sayField = JTextField()
    private val sayButton = JButton("Say")
    private val logoutButton = JButton("Log out")
    private var shownChatIds = HashSet<Long>()

    fun show() {
        chatArea.isEditable = false
        chatArea.lineWrap = true
        chatArea.wrapStyleWord = true
        val chatScroll = JScrollPane(chatArea)

        val header = JPanel(BorderLayout())
        header.add(headerLabel, BorderLayout.WEST)
        header.add(logoutButton, BorderLayout.EAST)

        val sayRow = JPanel(BorderLayout())
        sayRow.add(sayField, BorderLayout.CENTER)
        sayRow.add(sayButton, BorderLayout.EAST)

        val south = JPanel(BorderLayout())
        south.add(sayRow, BorderLayout.NORTH)
        south.add(statusLabel, BorderLayout.SOUTH)

        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent) {
                appScope.launch {
                    runCatching { session.logout() }
                    SwingUtilities.invokeLater { kotlin.system.exitProcess(0) }
                }
            }
        })
        frame.contentPane.layout = BorderLayout()
        frame.add(header, BorderLayout.NORTH)
        frame.add(chatScroll, BorderLayout.CENTER)
        frame.add(south, BorderLayout.SOUTH)
        frame.preferredSize = Dimension(640, 480)
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true

        sayButton.addActionListener { say() }
        sayField.addActionListener { say() }
        logoutButton.addActionListener {
            logoutButton.isEnabled = false
            sayButton.isEnabled = false
            statusLabel.text = "Logging out…"
            appScope.launch {
                runCatching { session.logout() }
                SwingUtilities.invokeLater {
                    frame.dispose()
                    LoginWindow().show()
                }
            }
        }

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
        appScope.launch {
            session.region.collect { SwingUtilities.invokeLater { updateHeader() } }
        }
        appScope.launch {
            session.balance.collect { SwingUtilities.invokeLater { updateHeader() } }
        }
        appScope.launch {
            session.chat.collect { entries ->
                val fresh = entries.filter { it.id !in shownChatIds }
                if (fresh.isEmpty()) return@collect
                shownChatIds.addAll(fresh.map { it.id })
                SwingUtilities.invokeLater {
                    for (entry in fresh) {
                        val line = when (entry.kind) {
                            ChatKind.SYSTEM -> entry.text
                            else -> "${entry.fromName}: ${entry.text}"
                        }
                        chatArea.append(line + "\n")
                    }
                    chatArea.caretPosition = chatArea.document.length
                }
            }
        }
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
}
