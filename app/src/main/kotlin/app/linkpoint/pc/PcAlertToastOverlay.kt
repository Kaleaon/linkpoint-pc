package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.Timer

/**
 * Lightweight Swing toast stack hosted in `JLayeredPane.POPUP_LAYER` of
 * `dockedRoot` (docked mode) or `frame.layeredPane` (tabbed mode).
 *
 * Never re-parents or resizes the heavyweight 3D canvas, passes all mouse
 * events outside active toast cards straight through via [contains],
 * auto-dismisses each toast after [AUTO_DISMISS_MS] (6 seconds), and
 * focuses the matching IM, group, offer, or friend when clicked.
 */
class PcAlertToastOverlay(
    private val onToastClick: (PcAlertEvent) -> Unit,
    private val autoDismissMs: Int = AUTO_DISMISS_MS,
    private val maxVisible: Int = MAX_VISIBLE_TOASTS,
) : JPanel(null) {
    companion object {
        const val AUTO_DISMISS_MS: Int = 6_000
        const val MAX_VISIBLE_TOASTS: Int = 4
        private const val TOAST_WIDTH_PX: Int = 340
        private const val EDGE_MARGIN_PX: Int = 12
        private const val TOP_OFFSET_PX: Int = 38
    }

    private data class ActiveToast(
        val event: PcAlertEvent,
        val card: JPanel,
        val timer: Timer,
    )

    private val stackPanel = JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    private val active = mutableListOf<ActiveToast>()

    init {
        isOpaque = false
        name = "pc-alert-toast-overlay"
        add(stackPanel)
    }

    /** Pass clicks outside the visible toast stack straight through to underlying panels / 3D canvas. */
    override fun contains(x: Int, y: Int): Boolean {
        if (active.isEmpty() || !stackPanel.isVisible) return false
        return stackPanel.bounds.contains(x, y)
    }

    /** Push a new toast onto the stack, evicting the oldest if [maxVisible] is reached. */
    fun showToast(event: PcAlertEvent) {
        while (active.size >= maxVisible) {
            dismiss(active.first())
        }
        lateinit var entry: ActiveToast
        val card = buildToastCard(event, onClick = {
            dismiss(entry)
            onToastClick(event)
        }, onClose = {
            dismiss(entry)
        })
        val timer = Timer(autoDismissMs) {
            dismiss(entry)
        }.apply {
            isRepeats = false
            start()
        }
        entry = ActiveToast(event, card, timer)
        active += entry
        rebuildStack()
    }

    /** Number of currently visible toast cards. */
    fun activeToastCount(): Int = active.size

    /** Dismiss all active toasts and stop all timers (called on logout/teardown). */
    fun dispose() {
        for (entry in active) {
            entry.timer.stop()
        }
        active.clear()
        stackPanel.removeAll()
        stackPanel.isVisible = false
        revalidate()
        repaint()
    }

    override fun doLayout() {
        super.doLayout()
        layoutStack()
    }

    private fun dismiss(entry: ActiveToast) {
        entry.timer.stop()
        if (active.remove(entry)) {
            rebuildStack()
        }
    }

    private fun rebuildStack() {
        stackPanel.removeAll()
        for ((index, entry) in active.withIndex()) {
            if (index > 0) stackPanel.add(Box.createVerticalStrut(6))
            stackPanel.add(entry.card)
        }
        stackPanel.isVisible = active.isNotEmpty()
        layoutStack()
        revalidate()
        repaint()
    }

    private fun layoutStack() {
        if (active.isEmpty()) {
            stackPanel.setBounds(0, 0, 0, 0)
            return
        }
        val availW = (width - EDGE_MARGIN_PX * 2).coerceAtLeast(180)
        val w = TOAST_WIDTH_PX.coerceAtMost(availW)
        stackPanel.size = Dimension(w, Short.MAX_VALUE.toInt())
        val prefH = stackPanel.preferredSize.height.coerceAtLeast(48)
        val maxH = (height - TOP_OFFSET_PX - EDGE_MARGIN_PX).coerceAtLeast(48)
        val h = prefH.coerceAtMost(maxH)
        val x = (width - w - EDGE_MARGIN_PX).coerceAtLeast(EDGE_MARGIN_PX)
        val y = TOP_OFFSET_PX.coerceAtMost((height - h - EDGE_MARGIN_PX).coerceAtLeast(0))
        stackPanel.setBounds(x, y, w, h)
        stackPanel.doLayout()
    }

    private fun buildToastCard(
        event: PcAlertEvent,
        onClick: () -> Unit,
        onClose: () -> Unit,
    ): JPanel {
        val colors = PcTheme.colors
        val accent = accentColorFor(event.category, colors)
        val bg = colors.surf2
        val fg = colors.ink

        val card = JPanel(BorderLayout(8, 2)).apply {
            isOpaque = true
            background = bg
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 4, 1, 1, accent),
                BorderFactory.createEmptyBorder(7, 10, 7, 8),
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            maximumSize = Dimension(TOAST_WIDTH_PX, 96)
            alignmentX = JComponent.LEFT_ALIGNMENT
        }

        val headerRow = JPanel(BorderLayout(6, 0)).apply { isOpaque = false }
        val badgeLabel = SwingSafeText.plainLabel("[${event.category.label}] ${event.title}").apply {
            foreground = fg
            font = font.deriveFont(Font.BOLD, 12f)
        }
        val closeBtn = JButton("×").apply {
            isFocusable = false
            isBorderPainted = false
            isContentAreaFilled = false
            foreground = colors.ink2
            margin = Insets(0, 4, 0, 4)
            toolTipText = PcStrings.desktop("Dismiss notification")
            addActionListener { onClose() }
        }
        headerRow.add(badgeLabel, BorderLayout.CENTER)
        headerRow.add(closeBtn, BorderLayout.EAST)

        val bodyLabel = SwingSafeText.plainLabel(event.body.take(90)).apply {
            foreground = colors.ink2
            font = font.deriveFont(Font.PLAIN, 11.5f)
        }

        card.add(headerRow, BorderLayout.NORTH)
        card.add(bodyLabel, BorderLayout.CENTER)

        val clickListener = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                onClick()
            }
        }
        card.addMouseListener(clickListener)
        headerRow.addMouseListener(clickListener)
        badgeLabel.addMouseListener(clickListener)
        bodyLabel.addMouseListener(clickListener)
        return card
    }

    private fun accentColorFor(category: PcAlertCategory, colors: PcThemeColors): Color = when (category) {
        PcAlertCategory.IM -> colors.pri
        PcAlertCategory.GROUP -> colors.sec
        PcAlertCategory.OFFER -> Color(0xE6, 0xA2, 0x3C)
        PcAlertCategory.FRIEND_ONLINE -> Color(0x3F, 0xB9, 0x50)
        PcAlertCategory.FRIEND_OFFLINE -> colors.ink2
        PcAlertCategory.EVENT_REMINDER -> Color(0x58, 0xA6, 0xFF)
    }
}
