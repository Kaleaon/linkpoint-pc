package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RadialGradientPaint
import java.awt.geom.Point2D
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities

/**
 * Desktop RLVa status & emergency-control dialog opened from the Tools menu
 * ("RLVa") or locked-panel chrome.
 *
 * Always exposes:
 * - RLVa enable/disable toggle
 * - Active audit flags summary
 * - Active restriction list (object name + behaviour/option)
 * - Always-reachable "Emergency Clear All" and "Disable RLVa" buttons
 */
class PcRlvaDialog(
    owner: Frame?,
    private val engine: PcRlvaEngine,
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, PcStrings.desktop("RLVa Controls"), false) {

    private val enabledBox = JCheckBox(PcStrings.desktop("Enable RLVa"), engine.enabled)
    private val statusSummary = JLabel(" ")
    private val auditFlagsLabel = JLabel(" ")
    private val restrictionsModel = DefaultListModel<String>()
    private val restrictionsList = JList(restrictionsModel)
    val emergencyClearButton = JButton(PcStrings.desktop("Emergency Clear All"))
    val disableRlvaButton = JButton(PcStrings.desktop("Disable RLVa"))

    private val changeListener: () -> Unit = {
        SwingUtilities.invokeLater { refresh() }
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        (contentPane as? JComponent)?.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        val topPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            enabledBox.alignmentX = Component.LEFT_ALIGNMENT
            statusSummary.alignmentX = Component.LEFT_ALIGNMENT
            auditFlagsLabel.alignmentX = Component.LEFT_ALIGNMENT
            add(enabledBox)
            add(Box.createVerticalStrut(4))
            add(statusSummary)
            add(Box.createVerticalStrut(4))
            add(auditFlagsLabel)
        }
        add(topPanel, BorderLayout.NORTH)

        val scroll = JScrollPane(restrictionsList).apply {
            preferredSize = Dimension(460, 220)
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Active RLVa Restrictions"))
        }
        add(scroll, BorderLayout.CENTER)

        val emergencyRow = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 4)).apply {
            add(emergencyClearButton)
            add(disableRlvaButton)
        }
        add(emergencyRow, BorderLayout.SOUTH)

        enabledBox.addActionListener {
            engine.enabled = enabledBox.isSelected
            onStatus(if (engine.enabled) "RLVa enabled." else "RLVa disabled.")
            refresh()
        }
        emergencyClearButton.addActionListener {
            engine.clearAll()
            onStatus("RLVa: emergency cleared all active restrictions.")
            refresh()
        }
        disableRlvaButton.addActionListener {
            engine.clearAll()
            engine.enabled = false
            onStatus("RLVa disabled and all restrictions cleared.")
            refresh()
        }

        engine.addChangeListener(changeListener)
        addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosed(e: java.awt.event.WindowEvent?) {
                engine.removeChangeListener(changeListener)
            }
        })

        refresh()
        pack()
        setLocationRelativeTo(owner)
    }

    fun refresh() {
        enabledBox.isSelected = engine.enabled
        val count = engine.activeCount()
        statusSummary.text = if (!engine.enabled) {
            "RLVa is disabled (no restrictions enforced)."
        } else if (count == 0) {
            "RLVa is enabled — no active restrictions."
        } else {
            "RLVa is enabled — $count active restriction(s)."
        }
        val flags = PcRlvaEngine.auditFlags(engine)
        auditFlagsLabel.text = if (flags.isEmpty()) {
            "Audit flags: none"
        } else {
            "Audit flags: ${flags.joinToString(" · ")}"
        }
        restrictionsModel.clear()
        for (r in engine.activeRestrictions()) {
            val suffix = if (r.option.isEmpty()) "" else ":${r.option}"
            restrictionsModel.addElement("${r.objectName} — @${r.behaviour}$suffix")
        }
    }
}

/**
 * Locked-panel wrapper for Inventory (`@showinv=n`) and World Map
 * (`@showworldmap=n`). Switches between [content] and a locked placeholder
 * while keeping always-reachable "Emergency Clear All" and "Disable RLVa"
 * controls in the panel chrome.
 */
class PcRlvaLockedPanel(
    private val content: Component,
    private val lockedTitle: String,
    private val lockedMessage: String,
    private val isUnlocked: () -> Boolean,
    private val onEmergencyClear: () -> Unit,
    private val onDisableRlva: () -> Unit,
) : JPanel(CardLayout()) {

    val emergencyClearButton = JButton(PcStrings.desktop("Emergency Clear All"))
    val disableRlvaButton = JButton(PcStrings.desktop("Disable RLVa"))
    private val cardLayout = layout as CardLayout

    var locked: Boolean = false
        private set

    init {
        add(content, CARD_CONTENT)
        val lockedPane = JPanel(BorderLayout(8, 8)).apply {
            border = BorderFactory.createEmptyBorder(24, 24, 24, 24)
            val center = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                val titleLabel = JLabel(lockedTitle).apply {
                    font = font.deriveFont(Font.BOLD, font.size2D + 3f)
                    alignmentX = Component.LEFT_ALIGNMENT
                }
                val msgLabel = JLabel(lockedMessage).apply {
                    alignmentX = Component.LEFT_ALIGNMENT
                }
                add(titleLabel)
                add(Box.createVerticalStrut(8))
                add(msgLabel)
            }
            add(center, BorderLayout.CENTER)
            val chrome = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
                add(emergencyClearButton)
                add(disableRlvaButton)
            }
            add(chrome, BorderLayout.SOUTH)
        }
        add(lockedPane, CARD_LOCKED)

        emergencyClearButton.addActionListener {
            onEmergencyClear()
            refreshLockState()
        }
        disableRlvaButton.addActionListener {
            onDisableRlva()
            refreshLockState()
        }
        refreshLockState()
    }

    fun refreshLockState() {
        locked = !isUnlocked()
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
 * Non-hit-test radial vision-sphere overlay rendered over the 3D viewport
 * below HUD/toolbar controls (`RlvaPolicy.h:L238-L258`).
 *
 * Overrides [contains] to always return `false` so pointer events pass
 * straight through to the 3D viewport and HUD controls.
 */
class PcRlvaVisionSphereOverlay : JComponent() {
    @Volatile
    var sphereState: PcRlvaVisionSphereState = PcRlvaVisionSphereState.INACTIVE

    @Volatile
    var cameraDistanceMeters: Float = 7.5f

    init {
        isOpaque = false
    }

    override fun contains(x: Int, y: Int): Boolean = false

    fun update(state: PcRlvaVisionSphereState, cameraDistance: Float) {
        val changed = sphereState != state || kotlin.math.abs(cameraDistanceMeters - cameraDistance) > 1e-3f
        sphereState = state
        cameraDistanceMeters = cameraDistance
        isVisible = state.active
        if (changed && state.active) repaint()
    }

    override fun paintComponent(g: Graphics) {
        val state = sphereState
        if (!state.active) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val overlay = PcRlvaEngine.sphereOverlay(state, cameraDistanceMeters, w, h)
        val g2 = g.create() as Graphics2D
        try {
            val r = (overlay.tintRed * 255f).toInt().coerceIn(0, 255)
            val gr = (overlay.tintGreen * 255f).toInt().coerceIn(0, 255)
            val b = (overlay.tintBlue * 255f).toInt().coerceIn(0, 255)
            val centerA = (overlay.centerAlpha * 255f).toInt().coerceIn(0, 255)
            val edgeA = (overlay.edgeAlpha * 255f).toInt().coerceIn(0, 255)
            val paint = RadialGradientPaint(
                Point2D.Float(w * 0.5f, h * 0.5f),
                overlay.radiusPx,
                floatArrayOf(0f, 1f),
                arrayOf(Color(r, gr, b, centerA), Color(r, gr, b, edgeA)),
            )
            g2.paint = paint
            g2.fillRect(0, 0, width, height)
        } finally {
            g2.dispose()
        }
    }
}
