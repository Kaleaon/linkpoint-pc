package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Host contract for evacuating from a restarting region via saved landmarks,
 * pinned favorites, or Teleport Home.
 */
interface PcRegionRestartEvacuationHost {
    fun evacuationDestinations(): List<PcRestartEvacuationDestination>
    fun evacuateTo(destination: PcRestartEvacuationDestination)
    fun teleportHome()
}

/**
 * Persistent, non-modal high-contrast amber region restart banner mounted in
 * the session window north container beside `connectionBanner`.
 *
 * Guardrails:
 * - Displays a tabular-numeral `MM:SS` countdown (`Font.MONOSPACED`) without
 *   assertive screen-reader live regions on the 1-second tick.
 * - Offers a deduplicated dropdown of `TeleportFavoritesStore` favorites and
 *   `session.landmarks()` entries alongside `Evacuate`, `Teleport Home`, `Stay`,
 *   and `Dismiss` controls.
 * - Showing/hiding never re-parents the heavyweight LWJGL 3D canvas.
 */
class PcRegionRestartBanner(
    private val coordinator: PcNotificationCenterCoordinator,
    private val evacuationHost: PcRegionRestartEvacuationHost,
    private val onStatus: (String) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
) : JPanel(BorderLayout(10, 4)) {

    companion object {
        private val AMBER_BG = Color(0x3B, 0x26, 0x05)
        private val AMBER_BORDER = Color(0xF5, 0x9E, 0x0B)
        private val AMBER_BADGE_BG = Color(0x52, 0x33, 0x06)
        private val AMBER_TEXT = Color(0xFF, 0xF3, 0xD6)
        private val AMBER_ACCENT = Color(0xFF, 0xC1, 0x07)
    }

    val countdownLabel = JLabel("--:--").apply {
        font = Font(Font.MONOSPACED, Font.BOLD, 15)
        foreground = AMBER_ACCENT
        isOpaque = true
        background = AMBER_BADGE_BG
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(AMBER_BORDER, 1),
            BorderFactory.createEmptyBorder(3, 8, 3, 8),
        )
        accessibleContext.accessibleName = "Region restart countdown"
    }
    val headlineLabel = JLabel("").apply {
        font = font.deriveFont(Font.BOLD, 12.5f)
        foreground = AMBER_TEXT
    }
    val destinationModel = DefaultComboBoxModel<PcRestartEvacuationDestination>()
    val destinationCombo = JComboBox(destinationModel).apply {
        preferredSize = Dimension(200, 26)
        toolTipText = PcStrings.desktop("Choose a favorite or saved landmark to evacuate to")
    }
    val evacuateButton = JButton(PcStrings.desktop("Evacuate"))
    val teleportHomeButton = JButton(PcStrings.desktop("Teleport Home"))
    val stayButton = JButton(PcStrings.desktop("Stay"))
    val dismissButton = JButton(PcStrings.desktop("Dismiss"))

    private val tickTimer = Timer(1_000) { updateCountdownText() }.apply {
        isRepeats = true
    }

    private val restartListener: (RegionRestartState?, Boolean) -> Unit = { state, dismissed ->
        val update = { applyRestartState(state, dismissed) }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    init {
        isOpaque = true
        background = AMBER_BG
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 2, 0, AMBER_BORDER),
            BorderFactory.createEmptyBorder(6, 10, 6, 10),
        )

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            add(countdownLabel)
            add(headlineLabel)
        }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
            isOpaque = false
            add(destinationCombo)
            add(evacuateButton)
            add(teleportHomeButton)
            add(stayButton)
            add(dismissButton)
        }
        add(left, BorderLayout.CENTER)
        add(right, BorderLayout.EAST)

        evacuateButton.addActionListener {
            val dest = destinationCombo.selectedItem as? PcRestartEvacuationDestination
            if (dest != null) {
                evacuationHost.evacuateTo(dest)
                onStatus(PcStrings.desktopFmt("Evacuating to {0}…", dest.label))
            }
        }
        teleportHomeButton.addActionListener {
            evacuationHost.teleportHome()
            onStatus(PcStrings.desktop("Teleporting Home to evacuate…"))
        }
        stayButton.addActionListener {
            coordinator.dismissRestartBanner()
            onStatus(PcStrings.desktop("Staying in region — restart controls remain in Notification Center."))
        }
        dismissButton.addActionListener {
            coordinator.dismissRestartBanner()
            onStatus(PcStrings.desktop("Restart banner dismissed — evacuation remains available in Notification Center."))
        }

        coordinator.addRestartListener(restartListener)
        applyRestartState(coordinator.activeRegionRestart, coordinator.restartBannerDismissed)
    }

    fun stop() {
        tickTimer.stop()
        coordinator.removeRestartListener(restartListener)
    }

    fun refreshDestinations() {
        val current = destinationCombo.selectedItem as? PcRestartEvacuationDestination
        val options = evacuationHost.evacuationDestinations()
        destinationModel.removeAllElements()
        for (opt in options) destinationModel.addElement(opt)
        if (current != null) {
            val idx = options.indexOfFirst { it.label == current.label }
            if (idx >= 0) destinationCombo.selectedIndex = idx
        }
        evacuateButton.isEnabled = destinationModel.size > 0
        destinationCombo.isEnabled = destinationModel.size > 0
    }

    private fun applyRestartState(state: RegionRestartState?, dismissed: Boolean) {
        val show = state != null && !dismissed
        if (state != null) {
            val regionLabel = state.regionName.ifBlank { PcStrings.desktop("Current Region") }
            headlineLabel.text = PcStrings.desktopFmt("Region Restart: {0}", regionLabel)
            refreshDestinations()
            updateCountdownText()
        }
        isVisible = show
        if (show && state.restartAtMs != null) {
            if (!tickTimer.isRunning) tickTimer.start()
        } else {
            tickTimer.stop()
        }
        parent?.let {
            it.revalidate()
            it.repaint()
        }
    }

    private fun updateCountdownText() {
        val state = coordinator.activeRegionRestart
        val remaining = state?.remainingSeconds(clockMs())
        countdownLabel.text = if (remaining != null) {
            RegionRestartAlertParser.formatCountdown(remaining)
        } else {
            "--:--"
        }
        if (remaining != null && remaining <= 0L) {
            tickTimer.stop()
        }
    }
}

/**
 * Compact mirrored restart evacuation card embedded inside [PcNotificationCenterPanel] so
 * dismissing the north banner still leaves countdown and evacuation actions immediately
 * accessible until the restart clears or the resident arrives in a new region.
 */
class PcRegionRestartNotificationCard(
    private val coordinator: PcNotificationCenterCoordinator,
    private val evacuationHost: PcRegionRestartEvacuationHost,
    private val onStatus: (String) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
) : JPanel(BorderLayout(8, 4)) {

    companion object {
        private val CARD_BG = Color(0x3B, 0x26, 0x05)
        private val CARD_BORDER = Color(0xF5, 0x9E, 0x0B)
        private val CARD_TEXT = Color(0xFF, 0xF3, 0xD6)
        private val CARD_ACCENT = Color(0xFF, 0xC1, 0x07)
    }

    val countdownLabel = JLabel("--:--").apply {
        font = Font(Font.MONOSPACED, Font.BOLD, 14)
        foreground = CARD_ACCENT
    }
    val titleLabel = JLabel("").apply {
        font = font.deriveFont(Font.BOLD)
        foreground = CARD_TEXT
    }
    val destinationModel = DefaultComboBoxModel<PcRestartEvacuationDestination>()
    val destinationCombo = JComboBox(destinationModel).apply {
        preferredSize = Dimension(180, 25)
    }
    val evacuateButton = JButton(PcStrings.desktop("Evacuate"))
    val teleportHomeButton = JButton(PcStrings.desktop("Teleport Home"))

    private val tickTimer = Timer(1_000) { updateCountdown() }.apply {
        isRepeats = true
    }

    private val restartListener: (RegionRestartState?, Boolean) -> Unit = { state, _ ->
        val update = { syncState(state) }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    init {
        isOpaque = true
        background = CARD_BG
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(CARD_BORDER, 1),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )

        val topRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            add(countdownLabel)
            add(titleLabel)
        }
        val actionRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            isOpaque = false
            add(destinationCombo)
            add(evacuateButton)
            add(teleportHomeButton)
        }
        add(topRow, BorderLayout.NORTH)
        add(actionRow, BorderLayout.SOUTH)

        evacuateButton.addActionListener {
            val dest = destinationCombo.selectedItem as? PcRestartEvacuationDestination
            if (dest != null) {
                evacuationHost.evacuateTo(dest)
                onStatus(PcStrings.desktopFmt("Evacuating to {0}…", dest.label))
            }
        }
        teleportHomeButton.addActionListener {
            evacuationHost.teleportHome()
            onStatus(PcStrings.desktop("Teleporting Home to evacuate…"))
        }

        coordinator.addRestartListener(restartListener)
        syncState(coordinator.activeRegionRestart)
    }

    fun stop() {
        tickTimer.stop()
        coordinator.removeRestartListener(restartListener)
    }

    fun syncState(state: RegionRestartState?) {
        val visible = state != null
        if (state != null) {
            val regionLabel = state.regionName.ifBlank { PcStrings.desktop("Current Region") }
            titleLabel.text = PcStrings.desktopFmt("Active Region Restart: {0}", regionLabel)
            val options = evacuationHost.evacuationDestinations()
            destinationModel.removeAllElements()
            for (opt in options) destinationModel.addElement(opt)
            evacuateButton.isEnabled = destinationModel.size > 0
            destinationCombo.isEnabled = destinationModel.size > 0
            updateCountdown()
        }
        isVisible = visible
        if (visible && state.restartAtMs != null) {
            if (!tickTimer.isRunning) tickTimer.start()
        } else {
            tickTimer.stop()
        }
        revalidate()
        repaint()
    }

    private fun updateCountdown() {
        val remaining = coordinator.activeRegionRestart?.remainingSeconds(clockMs())
        countdownLabel.text = if (remaining != null) {
            RegionRestartAlertParser.formatCountdown(remaining)
        } else {
            "--:--"
        }
        if (remaining != null && remaining <= 0L) {
            tickTimer.stop()
        }
    }
}
