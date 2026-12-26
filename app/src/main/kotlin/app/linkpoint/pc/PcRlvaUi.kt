package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Point2D
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.math.roundToInt

private fun rlvaWrappingLabel(initialText: String): JTextArea = JTextArea(initialText).apply {
    isEditable = false
    isOpaque = false
    isFocusable = false
    lineWrap = true
    wrapStyleWord = true
    border = null
    font = UIManager.getFont("Label.font") ?: font
    rows = 1
}

/**
 * Desktop Swing UI surfaces for RLVa (`app/`):
 *  - [PcRlvaStatusDialog]: status, active restrictions, audit flags, and
 *    always-reachable Emergency Clear All / Disable RLVa buttons.
 *  - [PcRlvaLockedPanelHost]: card-layout wrapper for Inventory / World Map
 *    panels that swaps to a locked placeholder while keeping Emergency Clear
 *    All and Disable RLVa visible and clickable in the locked panel chrome.
 *  - [PcRlvaVisionSphereOverlay]: strictly non-hit-test radial vision-sphere
 *    overlay painted below toolbar and HUD controls in `View3DPanel`.
 */

class PcRlvaStatusDialog(
    owner: Frame?,
    private val adapter: PcRlvaSessionAdapter,
    private val onEmergencyClear: () -> Unit,
    private val onDisableRlva: () -> Unit,
) : JDialog(owner, PcStrings.desktop("RLVa Status & Emergency Controls"), false) {

    private val stateLabel = JLabel(PcStrings.desktop("RLVa: Disabled"))
    private val flagsLabel = rlvaWrappingLabel(PcStrings.desktop("Active gates: none"))
    private val restrictionsModel = DefaultListModel<String>()
    private val restrictionsList = JList(restrictionsModel)
    val emergencyClearButton = JButton(PcStrings.desktop("Emergency Clear All"))
    val disableRlvaButton = JButton(PcStrings.desktop("Disable RLVa"))
    private val refreshButton = JButton(PcStrings.desktop("Refresh"))
    private val closeButton = JButton(PcStrings.desktop("Close"))

    private val stateListener: () -> Unit = {
        SwingUtilities.invokeLater { refresh() }
    }

    init {
        layout = BorderLayout(8, 8)
        (contentPane as? JComponent)?.border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

        val header = JPanel(GridBagLayout())
        val gc = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            weightx = 1.0
            fill = GridBagConstraints.HORIZONTAL
            insets = Insets(2, 0, 2, 0)
        }
        stateLabel.font = stateLabel.font.deriveFont(Font.BOLD, 14f)
        header.add(stateLabel, gc)
        gc.gridy = 1
        header.add(flagsLabel, gc)
        add(header, BorderLayout.NORTH)

        restrictionsList.visibleRowCount = 10
        val scroll = JScrollPane(restrictionsList).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Active Restrictions"))
            preferredSize = Dimension(460, 220)
        }
        add(scroll, BorderLayout.CENTER)

        val emergencyRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Emergency Recovery"))
        }
        emergencyClearButton.addActionListener {
            onEmergencyClear()
            refresh()
        }
        disableRlvaButton.addActionListener {
            onDisableRlva()
            refresh()
        }
        refreshButton.addActionListener { refresh() }
        closeButton.addActionListener { dispose() }
        emergencyRow.add(emergencyClearButton)
        emergencyRow.add(disableRlvaButton)
        emergencyRow.add(refreshButton)
        emergencyRow.add(closeButton)
        add(emergencyRow, BorderLayout.SOUTH)

        adapter.addListener(stateListener)
        refresh()
        pack()
        minimumSize = Dimension(500, 340)
        setLocationRelativeTo(owner)
    }

    fun refresh() {
        val enabled = adapter.enabled
        val count = adapter.activeCount()
        stateLabel.text = if (enabled) {
            PcStrings.desktop("RLVa: Enabled ($count active restrictions)")
        } else {
            PcStrings.desktop("RLVa: Disabled (enable in Settings)")
        }
        val flags = adapter.auditFlags()
        flagsLabel.text = if (flags.isEmpty()) {
            PcStrings.desktop("Active gates: none")
        } else {
            PcStrings.desktop("Active gates: ${flags.joinToString(" · ")}")
        }
        restrictionsModel.clear()
        val active = adapter.activeRestrictions()
        if (active.isEmpty()) {
            restrictionsModel.addElement(PcStrings.desktop("No active restrictions."))
        } else {
            for (r in active) {
                restrictionsModel.addElement("${r.objectName}: ${r.formatCommand()}")
            }
        }
        // Emergency actions stay enabled and clickable at all times.
        emergencyClearButton.isEnabled = true
        disableRlvaButton.isEnabled = true
    }

    override fun dispose() {
        adapter.removeListener(stateListener)
        super.dispose()
    }
}

/**
 * Wraps a desktop panel (Inventory or World Map) in a [CardLayout] so when an
 * RLVa restriction locks it (`@showinv=n` / `@showworldmap=n`), the panel shows
 * a clear placeholder with always-reachable Emergency Clear All and Disable RLVa
 * controls.
 */
class PcRlvaLockedPanelHost(
    private val content: JComponent,
    lockedTitle: String,
    lockedMessage: String,
    onEmergencyClear: () -> Unit,
    onDisableRlva: () -> Unit,
) : JPanel(CardLayout()) {

    private val cardLayout: CardLayout get() = layout as CardLayout
    val emergencyClearButton = JButton(PcStrings.desktop("Emergency Clear All"))
    val disableRlvaButton = JButton(PcStrings.desktop("Disable RLVa"))

    @Volatile
    var isLocked: Boolean = false
        private set

    init {
        val lockedPanel = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createEmptyBorder(24, 24, 24, 24)
        }
        val gc = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            weightx = 1.0
            fill = GridBagConstraints.HORIZONTAL
            insets = Insets(6, 6, 6, 6)
        }
        val titleLabel = JLabel(lockedTitle).apply {
            font = font.deriveFont(Font.BOLD, 16f)
        }
        val msgLabel = rlvaWrappingLabel(lockedMessage)
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            add(emergencyClearButton)
            add(disableRlvaButton)
        }
        emergencyClearButton.addActionListener { onEmergencyClear() }
        disableRlvaButton.addActionListener { onDisableRlva() }

        lockedPanel.add(titleLabel, gc)
        gc.gridy = 1
        lockedPanel.add(msgLabel, gc)
        gc.gridy = 2
        lockedPanel.add(actions, gc)

        add(content, CARD_CONTENT)
        add(lockedPanel, CARD_LOCKED)
        cardLayout.show(this, CARD_CONTENT)
    }

    fun setLocked(locked: Boolean) {
        isLocked = locked
        cardLayout.show(this, if (locked) CARD_LOCKED else CARD_CONTENT)
        revalidate()
        repaint()
    }

    companion object {
        private const val CARD_CONTENT = "content"
        private const val CARD_LOCKED = "locked"
    }
}

/**
 * Quantize camera distance to 1 cm increments so floating-point noise does not
 * trigger redundant RLVa vision-sphere EDT dispatches or repaints while still
 * reflecting camera zoom changes immediately.
 */
internal fun quantizeRlvaCameraDistanceCm(cameraDistanceMeters: Float): Int =
    if (cameraDistanceMeters.isFinite()) {
        (cameraDistanceMeters.coerceIn(-10_000f, 10_000f) * 100f).roundToInt()
    } else {
        0
    }

/**
 * Strictly non-hit-test radial vision-sphere overlay for `View3DPanel`.
 * [contains] always returns false so pointer events pass through to the
 * viewport and never block toolbar or HUD emergency controls.
 */
open class PcRlvaVisionSphereOverlay : JComponent() {
    @Volatile
    private var sphereState: PcRlvaVisionSphereState = PcRlvaEngine.inactiveSphere()

    @Volatile
    private var cameraDistanceMeters: Float = 7.5f

    private var hasAppliedState: Boolean = false
    private var appliedQuantizedDistanceCm: Int = Int.MIN_VALUE

    init {
        isOpaque = false
        isFocusable = false
    }

    fun updateState(state: PcRlvaVisionSphereState, cameraDistanceMeters: Float) {
        val targetVisible = state.active
        val quantizedDist = if (targetVisible) quantizeRlvaCameraDistanceCm(cameraDistanceMeters) else 0
        if (hasAppliedState &&
            sphereState == state &&
            appliedQuantizedDistanceCm == quantizedDist &&
            isVisible == targetVisible
        ) {
            return
        }
        hasAppliedState = true
        this.sphereState = state
        this.cameraDistanceMeters = cameraDistanceMeters
        this.appliedQuantizedDistanceCm = quantizedDist
        if (isVisible != targetVisible) {
            isVisible = targetVisible
        }
        repaint()
    }

    fun currentOverlayGeometry(widthPx: Float = width.toFloat(), heightPx: Float = height.toFloat()): PcRlvaSphereOverlay =
        PcRlvaUiGates.sphereOverlay(sphereState, cameraDistanceMeters, widthPx, heightPx)

    override fun contains(x: Int, y: Int): Boolean = false

    override fun paintComponent(g: Graphics) {
        val s = sphereState
        if (!s.active || width <= 0 || height <= 0) return
        val ov = PcRlvaUiGates.sphereOverlay(s, cameraDistanceMeters, width.toFloat(), height.toFloat())
        if (ov.edgeAlpha <= 0f && ov.centerAlpha <= 0f) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val r = (ov.tintRed * 255f).toInt().coerceIn(0, 255)
            val gr = (ov.tintGreen * 255f).toInt().coerceIn(0, 255)
            val b = (ov.tintBlue * 255f).toInt().coerceIn(0, 255)
            val centerColor = Color(r, gr, b, (ov.centerAlpha * 255f).toInt().coerceIn(0, 255))
            val edgeColor = Color(r, gr, b, (ov.edgeAlpha * 255f).toInt().coerceIn(0, 255))
            val center = Point2D.Float(width * 0.5f, height * 0.5f)
            val paint = RadialGradientPaint(
                center,
                ov.radiusPx.coerceAtLeast(1f),
                floatArrayOf(0f, 1f),
                arrayOf(centerColor, edgeColor),
            )
            g2.paint = paint
            g2.fillRect(0, 0, width, height)
        } finally {
            g2.dispose()
        }
    }
}
