package app.linkpoint.pc

import app.linkpoint.core.model.ConnectionState
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/**
 * Unified recovery state machines and inline Swing surfaces for
 * connection drops, teleport errors, and 3D viewport render faults.
 *
 * All state transitions here are pure and thread-safe so they can be
 * exercised directly by `--selftest` without live sockets or OpenGL.
 */
data class ConnectionBannerState(
    val visible: Boolean = false,
    val message: String = "",
    val reconnectEnabled: Boolean = true,
    val reconnecting: Boolean = false,
)

/**
 * Pure state machine driving the inline connection recovery banner in
 * [SessionWindow]. Stays hidden while [ConnectionState.CONNECTED] or
 * during intentional logout; surfaces on connect exceptions or
 * [ConnectionState.DISCONNECTED] and guards duplicate reconnect clicks
 * while [ConnectionState.CONNECTING] or an in-flight reconnect is active.
 */
class ConnectionRecoveryController {
    private var loggingOut: Boolean = false
    private var hasExplicitFailure: Boolean = false

    @Volatile
    var state: ConnectionBannerState = ConnectionBannerState()
        private set

    @Synchronized
    fun onConnectionState(connectionState: ConnectionState): ConnectionBannerState {
        @Suppress("REDUNDANT_ELSE_IN_WHEN")
        state = when (connectionState) {
            ConnectionState.CONNECTED -> {
                loggingOut = false
                hasExplicitFailure = false
                ConnectionBannerState(visible = false, message = "", reconnectEnabled = true, reconnecting = false)
            }
            ConnectionState.CONNECTING -> {
                if (state.visible) {
                    state.copy(
                        message = "Reconnecting to the region…",
                        reconnectEnabled = false,
                        reconnecting = true,
                    )
                } else {
                    state.copy(reconnectEnabled = false, reconnecting = false)
                }
            }
            ConnectionState.LOGGING_OUT -> {
                loggingOut = true
                hasExplicitFailure = false
                ConnectionBannerState(visible = false, message = "", reconnectEnabled = false, reconnecting = false)
            }
            ConnectionState.DISCONNECTED -> {
                if (loggingOut) {
                    ConnectionBannerState(visible = false, message = "", reconnectEnabled = false, reconnecting = false)
                } else {
                    val reason = if (hasExplicitFailure && state.message.isNotBlank()) {
                        state.message
                    } else {
                        "Disconnected from the region. You can reconnect or return to login."
                    }
                    ConnectionBannerState(
                        visible = true,
                        message = reason,
                        reconnectEnabled = true,
                        reconnecting = false,
                    )
                }
            }
            else -> {
                if (loggingOut) {
                    ConnectionBannerState(visible = false, message = "", reconnectEnabled = false, reconnecting = false)
                } else {
                    ConnectionBannerState(
                        visible = true,
                        message = "Reconnecting to the region…",
                        reconnectEnabled = false,
                        reconnecting = true,
                    )
                }
            }
        }
        return state
    }

    @Synchronized
    fun onConnectFailure(plainReason: String): ConnectionBannerState {
        if (loggingOut) return state
        hasExplicitFailure = true
        val clean = plainReason.trim().ifEmpty { "Could not connect to the region." }
        state = ConnectionBannerState(
            visible = true,
            message = clean,
            reconnectEnabled = true,
            reconnecting = false,
        )
        return state
    }

    /**
     * Gate duplicate Reconnect clicks while [ConnectionState.CONNECTING]
     * or an in-flight reconnect attempt is already active. Returns true
     * only when a new reconnect attempt should be started.
     */
    @Synchronized
    fun tryBeginReconnect(currentState: ConnectionState): Boolean {
        if (loggingOut) return false
        if (currentState == ConnectionState.CONNECTING ||
            currentState.name == "RECOVERING" ||
            state.reconnecting
        ) return false
        hasExplicitFailure = false
        state = ConnectionBannerState(
            visible = true,
            message = "Reconnecting to the region…",
            reconnectEnabled = false,
            reconnecting = true,
        )
        return true
    }

    @Synchronized
    fun onLoggingOut(): ConnectionBannerState {
        loggingOut = true
        hasExplicitFailure = false
        state = ConnectionBannerState(visible = false, message = "", reconnectEnabled = false, reconnecting = false)
        return state
    }
}

/**
 * Pure render-health and circuit-breaker tracker for [View3DPanel].
 *
 * - Non-fatal warnings (e.g. fallback sky sampling) are surfaced in the
 *   status strip without incrementing the fatal fault counter, and clear
 *   automatically after [warningClearFrames] consecutive healthy frames.
 * - Fatal faults (`canvas.render()` exceptions or `glReady == false`)
 *   increment [consecutiveFailures]. Once [fatalThreshold] consecutive
 *   faults occur, [circuitTripped] becomes true so the render loop halts
 *   and swaps to the recovery overlay.
 */
class View3DRenderHealthTracker(
    val fatalThreshold: Int = DEFAULT_FATAL_THRESHOLD,
    val warningClearFrames: Int = DEFAULT_WARNING_CLEAR_FRAMES,
) {
    companion object {
        const val DEFAULT_FATAL_THRESHOLD: Int = 5
        const val DEFAULT_WARNING_CLEAR_FRAMES: Int = 3
    }

    @Volatile var transientWarning: String? = null
        private set
    @Volatile var consecutiveHealthyFrames: Int = 0
        private set
    @Volatile var consecutiveFailures: Int = 0
        private set
    @Volatile var circuitTripped: Boolean = false
        private set
    @Volatile var fatalMessage: String? = null
        private set
    @Volatile var lastDiagnostics: String = ""
        private set

    @Synchronized
    fun noteWarning(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        transientWarning = clean
        consecutiveHealthyFrames = 0
    }

    @Synchronized
    fun noteFatalError(plainMessage: String, diagnostics: String) {
        val clean = plainMessage.trim().ifEmpty { "The 3D graphics renderer encountered an error." }
        fatalMessage = clean
        if (diagnostics.isNotBlank()) lastDiagnostics = diagnostics
    }

    /**
     * Record a completed `canvas.render()` call. If [glReady] is false,
     * counts as a fatal fault toward [fatalThreshold]; otherwise resets
     * [consecutiveFailures] and auto-clears any [transientWarning] after
     * [warningClearFrames] consecutive healthy frames.
     *
     * Returns true when the circuit breaker is tripped.
     */
    @Synchronized
    fun onFrameRendered(
        glReady: Boolean,
        notReadyPlainMessage: String = "3D graphics shaders could not be initialized on this device.",
        notReadyDiagnostics: String = "SceneRenderer.glReady == false",
    ): Boolean {
        if (!glReady) {
            return onFrameException(fatalMessage ?: notReadyPlainMessage, notReadyDiagnostics)
        }
        consecutiveFailures = 0
        if (transientWarning != null) {
            consecutiveHealthyFrames++
            if (consecutiveHealthyFrames >= warningClearFrames) {
                transientWarning = null
                consecutiveHealthyFrames = 0
            }
        }
        return circuitTripped
    }

    /**
     * Record a `canvas.render()` exception. Returns true once
     * [consecutiveFailures] reaches [fatalThreshold] and trips the
     * circuit breaker.
     */
    @Synchronized
    fun onFrameException(plainMessage: String, diagnostics: String): Boolean {
        consecutiveHealthyFrames = 0
        consecutiveFailures++
        val clean = plainMessage.trim().ifEmpty { "The 3D renderer stopped due to repeated graphics errors." }
        fatalMessage = clean
        if (diagnostics.isNotBlank()) lastDiagnostics = diagnostics
        if (consecutiveFailures >= fatalThreshold) {
            circuitTripped = true
        }
        return circuitTripped
    }

    /** Status text for the 3D viewport footer: transient warning while active, else live stats. */
    @Synchronized
    fun statusSummary(liveStats: String): String = transientWarning ?: liveStats

    @Synchronized
    fun resetForRetry() {
        transientWarning = null
        consecutiveHealthyFrames = 0
        consecutiveFailures = 0
        circuitTripped = false
        fatalMessage = null
    }
}

/** Convert a raw connection exception into plain, user-facing copy. */
fun plainConnectionError(error: Throwable?): String {
    val msg = sanitizeUserMessage(error?.message)
    val typeName = error?.javaClass?.simpleName.orEmpty()
    return when {
        typeName.contains("Timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) ->
            "Connection timed out. Check your network and try reconnecting."
        typeName.contains("UnknownHost", ignoreCase = true) || typeName.contains("Connect", ignoreCase = true) ->
            "Unable to reach the region server. Check your internet connection and retry."
        msg.isNotBlank() -> "Connection failed: $msg"
        else -> "Could not connect to the region. Try reconnecting or return to login."
    }
}

/** Convert a raw teleport exception into plain, user-facing copy. */
fun plainTeleportError(error: Throwable?): String {
    val msg = sanitizeUserMessage(error?.message)
    val typeName = error?.javaClass?.simpleName.orEmpty()
    return when {
        msg.contains("not connected", ignoreCase = true) -> "Not connected to the region."
        typeName.contains("Timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) ->
            "Teleport timed out while contacting the destination region."
        msg.isNotBlank() -> msg
        else -> "Teleport could not be completed. Please try again."
    }
}

/** Convert a raw 3D/OpenGL exception into plain, user-facing copy. */
fun plainRenderError(error: Throwable?): String {
    val msg = sanitizeUserMessage(error?.message)
    return when {
        // Erin, Win10, 6.0.6 (Dec 22, 2026): lwjgl3-awt's dummy-window
        // creation registers the AWTAPPWNDCLASS window class; when
        // that (or the dummy window / pixel format) fails, the canvas
        // never gets a GL context and the viewport stays black. Name
        // the likely cause and the next step instead of a generic
        // "repeated graphics errors" line.
        msg.contains("RegisterClassEx", ignoreCase = true) ||
            msg.contains("dummy window", ignoreCase = true) ||
            msg.contains("pixel format", ignoreCase = true) ||
            msg.contains("wgl", ignoreCase = true) ->
            "The 3D window could not be created on this PC (graphics driver / " +
                "window-class failure). Updating the GPU driver, then Retry, " +
                "usually fixes this; Copy Diagnostics sends us the exact error."
        msg.contains("shader", ignoreCase = true) ->
            "3D graphics shaders failed to initialize on this device."
        msg.contains("context", ignoreCase = true) || msg.contains("opengl", ignoreCase = true) ||
            msg.contains("gl", ignoreCase = true) ->
            "The 3D graphics context could not be initialized on this device."
        else ->
            "The 3D viewport encountered repeated graphics errors and was paused."
    }
}

private fun sanitizeUserMessage(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val firstLine = raw.lineSequence().firstOrNull()?.trim().orEmpty()
    if (firstLine.isEmpty()) return ""
    // Strip leading fully-qualified Java/Kotlin exception class prefixes.
    val stripped = firstLine.replace(Regex("^[a-zA-Z0-9_.]+Exception:\\s*"), "")
        .replace(Regex("^[a-zA-Z0-9_.]+Error:\\s*"), "")
        .trim()
    if (stripped.length > 160) return stripped.take(157) + "…"
    return stripped
}

/** Build a plain-text diagnostics block for the 3D recovery overlay clipboard action. */
fun format3dDiagnostics(
    version: String,
    regionName: String,
    failureCount: Int,
    lastError: String,
    logFilePath: String,
): String = buildString {
    appendLine("Linkpoint PC 3D Diagnostics")
    appendLine("Version: $version")
    appendLine("Region: ${regionName.ifBlank { "(none)" }}")
    appendLine("OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
    appendLine("Java: ${System.getProperty("java.version")} (${System.getProperty("java.vendor")})")
    appendLine("Consecutive 3D faults: $failureCount")
    appendLine("Last error: ${lastError.ifBlank { "(none)" }}")
    appendLine("Log file: $logFilePath")
}.trimEnd()

/**
 * Inline, non-blocking connection recovery banner mounted at the top of
 * [SessionWindow]. Stays hidden while connected; surfaces plain reason
 * text with Reconnect and Return to Login actions on disconnect or
 * connect failure.
 */
class ConnectionBannerPanel(
    private val onReconnect: () -> Unit,
    private val onReturnToLogin: () -> Unit,
    private val onReviewOutbox: (() -> Unit)? = null,
) : JPanel(BorderLayout(12, 0)) {
    val reasonLabel = JLabel("")
    val outboxButton = JButton(PcStrings.desktop("Offline Outbox…"))
    val reconnectButton = JButton(PcStrings.desktop("Reconnect"))
    val returnToLoginButton = JButton(PcStrings.desktop("Return to Login"))

    init {
        isOpaque = true
        background = PcTheme.colors.surf2
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 1, 0, PcTheme.colors.err),
            BorderFactory.createEmptyBorder(6, 10, 6, 10),
        )
        reasonLabel.foreground = PcTheme.chatTextColor(PcTheme.colors.err)
        reasonLabel.font = reasonLabel.font.deriveFont(Font.BOLD)
        reasonLabel.accessibleContext.accessibleName = "Connection status alert"
        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
            if (onReviewOutbox != null) {
                add(outboxButton)
            }
            add(reconnectButton)
            add(returnToLoginButton)
        }
        add(reasonLabel, BorderLayout.CENTER)
        add(actions, BorderLayout.EAST)

        outboxButton.addActionListener { onReviewOutbox?.invoke() }
        reconnectButton.addActionListener { onReconnect() }
        returnToLoginButton.addActionListener { onReturnToLogin() }
        isVisible = false
    }

    fun applyState(state: ConnectionBannerState) {
        val update: () -> Unit = {
            reasonLabel.text = state.message
            reconnectButton.isEnabled = state.reconnectEnabled
            reconnectButton.text = if (state.reconnecting) {
                PcStrings.desktop("Reconnecting…")
            } else {
                PcStrings.desktop("Reconnect")
            }
            isVisible = state.visible
            parent?.let {
                it.revalidate()
                it.repaint()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }
}

/**
 * Plain-language 3D recovery overlay shown inside [View3DPanel]'s center
 * [java.awt.CardLayout] when the render circuit breaker trips.
 */
class View3DRecoveryOverlayPanel(
    private val onRetry3D: () -> Unit,
    private val onContinue2D: () -> Unit,
    private val onCopyDiagnostics: () -> Unit,
) : JPanel(GridBagLayout()) {
    val titleLabel = JLabel(PcStrings.desktop("3D View Paused"), SwingConstants.CENTER)
    val detailLabel = JLabel(
        PcStrings.desktop("The 3D viewport encountered repeated graphics errors and was paused to keep your session responsive."),
        SwingConstants.CENTER,
    )
    val feedbackLabel = JLabel(" ", SwingConstants.CENTER)
    val retryButton = JButton(PcStrings.desktop("Retry 3D View"))
    val continue2dButton = JButton(PcStrings.desktop("Continue in 2D / Chat Mode"))
    val copyDiagnosticsButton = JButton(PcStrings.desktop("Copy Diagnostics"))

    init {
        isOpaque = true
        background = PcTheme.colors.bg
        border = BorderFactory.createEmptyBorder(24, 24, 24, 24)

        val card = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = true
            background = PcTheme.colors.surf
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PcTheme.colors.ink2),
                BorderFactory.createEmptyBorder(18, 20, 18, 20),
            )
            maximumSize = Dimension(460, 320)
        }
        titleLabel.alignmentX = CENTER_ALIGNMENT
        titleLabel.font = titleLabel.font.deriveFont(Font.BOLD, 16f)
        titleLabel.foreground = PcTheme.colors.ink

        detailLabel.alignmentX = CENTER_ALIGNMENT
        detailLabel.foreground = PcTheme.colors.ink2

        feedbackLabel.alignmentX = CENTER_ALIGNMENT
        feedbackLabel.foreground = PcTheme.chatTextColor(PcTheme.colors.info)

        val primaryButtons = JPanel(FlowLayout(FlowLayout.CENTER, 8, 4)).apply {
            isOpaque = false
            alignmentX = CENTER_ALIGNMENT
            add(retryButton)
            add(continue2dButton)
        }
        val secondaryButtons = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0)).apply {
            isOpaque = false
            alignmentX = CENTER_ALIGNMENT
            add(copyDiagnosticsButton)
        }

        card.add(titleLabel)
        card.add(Box.createVerticalStrut(10))
        card.add(detailLabel)
        card.add(Box.createVerticalStrut(14))
        card.add(primaryButtons)
        card.add(Box.createVerticalStrut(6))
        card.add(secondaryButtons)
        card.add(Box.createVerticalStrut(10))
        card.add(feedbackLabel)

        val gbc = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            insets = Insets(12, 12, 12, 12)
            anchor = GridBagConstraints.CENTER
        }
        add(card, gbc)

        retryButton.addActionListener { onRetry3D() }
        continue2dButton.addActionListener { onContinue2D() }
        copyDiagnosticsButton.addActionListener { onCopyDiagnostics() }
    }

    fun setReason(plainMessage: String) {
        val update = {
            val clean = plainMessage.trim().ifEmpty {
                "The 3D viewport encountered repeated graphics errors and was paused to keep your session responsive."
            }
            detailLabel.text = "<html><div style='text-align:center;width:320px;'>$clean</div></html>"
            feedbackLabel.text = " "
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    fun setFeedback(message: String) {
        val update = { feedbackLabel.text = message }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }
}
