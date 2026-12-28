package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Insets
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Lightweight Swing toast stack hosted in `JLayeredPane.POPUP_LAYER` of
 * `dockedRoot` (docked mode) or `frame.layeredPane` (tabbed mode).
 *
 * Never re-parents or resizes the heavyweight 3D canvas, passes all mouse
 * events outside active toast cards straight through via [contains],
 * coalesces arriving IM/Group alerts per conversation without clobbering
 * inline reply drafts, pauses auto-dismiss while a reply field is focused
 * or non-empty, and returns focus to the 3D viewport when a reply is sent
 * or dismissed.
 */
class PcAlertToastOverlay(
    private val onToastClick: (PcAlertEvent) -> Unit,
    private val autoDismissMs: Int = AUTO_DISMISS_MS,
    private val maxVisible: Int = MAX_VISIBLE_TOASTS,
    private val onQuickReply: ((PcAlertTarget, String) -> Boolean)? = null,
    private val onFocusReturn: (() -> Unit)? = null,
    private val onTextInputFocusChanged: ((Boolean) -> Unit)? = null,
) : JPanel(null) {
    companion object {
        const val AUTO_DISMISS_MS: Int = 6_000
        const val MAX_VISIBLE_TOASTS: Int = 4
        private const val PRUNE_TICK_MS: Int = 250
        private const val TOAST_WIDTH_PX: Int = 340
        private const val EDGE_MARGIN_PX: Int = 12
        private const val TOP_OFFSET_PX: Int = 38
    }

    private data class ToastCardWidgets(
        val coalesceKey: String,
        val card: JPanel,
        val badgeLabel: JLabel,
        val bodyLabel: JLabel,
        val replyField: JTextField?,
        var latestEvent: PcAlertEvent,
    )

    private val stateMachine = PcQuickReplyToastStateMachine(
        maxVisible = maxVisible,
        defaultTtlMs = autoDismissMs.toLong(),
    )
    private val cardsByKey = LinkedHashMap<String, ToastCardWidgets>()

    private val stackPanel = JPanel().apply {
        isOpaque = false
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    private val pruneTimer = Timer(PRUNE_TICK_MS) {
        val expired = stateMachine.pruneExpired(System.currentTimeMillis())
        if (expired.isNotEmpty()) {
            for (item in expired) {
                cardsByKey.remove(item.coalesceKey)
            }
            rebuildStack()
        }
        if (stateMachine.size() == 0) {
            stopPruneTimer()
        }
    }

    init {
        isOpaque = false
        name = "pc-alert-toast-overlay"
        add(stackPanel)
    }

    /** Pass clicks outside the visible toast stack straight through to underlying panels / 3D canvas. */
    override fun contains(x: Int, y: Int): Boolean {
        if (cardsByKey.isEmpty() || !stackPanel.isVisible) return false
        return stackPanel.bounds.contains(x, y)
    }

    /**
     * Push a new toast onto the stack, coalescing in place when a toast for the same
     * conversation is already visible and preserving any active inline reply draft.
     */
    fun showToast(event: PcAlertEvent) {
        val now = System.currentTimeMillis()
        val result = stateMachine.offer(event, now)
        val item = result.item ?: return

        result.evicted?.let { evicted ->
            cardsByKey.remove(evicted.coalesceKey)
        }

        val existingWidgets = cardsByKey[item.coalesceKey]
        if (result.coalesced && existingWidgets != null) {
            existingWidgets.latestEvent = item.event
            existingWidgets.badgeLabel.text = formatHeader(item)
            existingWidgets.bodyLabel.text = item.latestBody.take(90)
            layoutStack()
            revalidate()
            repaint()
        } else {
            val widgets = buildToastCard(item)
            cardsByKey[item.coalesceKey] = widgets
            rebuildStack()
        }

        if (!pruneTimer.isRunning) {
            pruneTimer.start()
        }
    }

    /** Number of currently visible toast cards. */
    fun activeToastCount(): Int = stateMachine.size()

    /** Dismiss all active toasts and stop the expiry timer (called on logout/teardown). */
    fun dispose() {
        pruneTimer.stop()
        stateMachine.clear()
        cardsByKey.clear()
        stackPanel.removeAll()
        stackPanel.isVisible = false
        onTextInputFocusChanged?.invoke(false)
        revalidate()
        repaint()
    }

    override fun doLayout() {
        super.doLayout()
        layoutStack()
    }

    private fun stopPruneTimer() {
        if (pruneTimer.isRunning) {
            pruneTimer.stop()
        }
    }

    private fun dismissKey(coalesceKey: String, returnFocus: Boolean = false) {
        val removed = stateMachine.dismiss(coalesceKey)
        val widgets = cardsByKey.remove(coalesceKey)
        if (removed || widgets != null) {
            if (widgets?.replyField?.isFocusOwner == true) {
                onTextInputFocusChanged?.invoke(false)
            }
            rebuildStack()
            if (stateMachine.size() == 0) {
                stopPruneTimer()
            }
            if (returnFocus) {
                onFocusReturn?.invoke()
            }
        }
    }

    private fun rebuildStack() {
        stackPanel.removeAll()
        val ordered = stateMachine.snapshot()
        var added = 0
        for (item in ordered) {
            val widgets = cardsByKey[item.coalesceKey] ?: continue
            if (added > 0) stackPanel.add(Box.createVerticalStrut(6))
            stackPanel.add(widgets.card)
            added++
        }
        stackPanel.isVisible = added > 0
        layoutStack()
        revalidate()
        repaint()
    }

    private fun layoutStack() {
        if (cardsByKey.isEmpty()) {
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

    private fun formatHeader(item: PcQuickReplyToastItem): String {
        val base = "[${item.event.category.label}] ${item.title}"
        return if (item.messageCount > 1) "$base (+${item.messageCount - 1})" else base
    }

    private fun buildToastCard(item: PcQuickReplyToastItem): ToastCardWidgets {
        val colors = PcTheme.colors
        val accent = accentColorFor(item.event.category, colors)
        val bg = colors.surf2
        val fg = colors.ink

        val showReplyRow = item.supportsQuickReply && onQuickReply != null
        val card = JPanel(BorderLayout(8, 4)).apply {
            isOpaque = true
            background = bg
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 4, 1, 1, accent),
                BorderFactory.createEmptyBorder(7, 10, 7, 8),
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            maximumSize = Dimension(TOAST_WIDTH_PX, if (showReplyRow) 128 else 96)
            alignmentX = JComponent.LEFT_ALIGNMENT
        }

        val headerRow = JPanel(BorderLayout(6, 0)).apply { isOpaque = false }
        val badgeLabel = SwingSafeText.plainLabel(formatHeader(item)).apply {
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
            addActionListener { dismissKey(item.coalesceKey, returnFocus = true) }
        }
        headerRow.add(badgeLabel, BorderLayout.CENTER)
        headerRow.add(closeBtn, BorderLayout.EAST)

        val bodyLabel = SwingSafeText.plainLabel(item.latestBody.take(90)).apply {
            foreground = colors.ink2
            font = font.deriveFont(Font.PLAIN, 11.5f)
        }

        card.add(headerRow, BorderLayout.NORTH)
        card.add(bodyLabel, BorderLayout.CENTER)

        var replyField: JTextField? = null
        lateinit var widgets: ToastCardWidgets

        if (showReplyRow) {
            val replyPanel = JPanel(BorderLayout(4, 0)).apply {
                isOpaque = false
                cursor = Cursor.getDefaultCursor()
            }
            val field = JTextField().apply {
                toolTipText = PcStrings.desktop("Type a quick reply and press Enter")
                font = font.deriveFont(Font.PLAIN, 11.5f)
            }
            val sendBtn = JButton(PcStrings.desktop("Send")).apply {
                isFocusable = false
                margin = Insets(2, 8, 2, 8)
                font = font.deriveFont(Font.PLAIN, 11f)
            }

            fun submitReply() {
                val text = field.text.trim()
                if (text.isEmpty()) return
                val sent = onQuickReply.invoke(widgets.latestEvent.target, text)
                if (sent) {
                    field.text = ""
                    stateMachine.setDraft(item.coalesceKey, "")
                    dismissKey(item.coalesceKey, returnFocus = true)
                }
            }

            field.document.addDocumentListener(object : DocumentListener {
                private fun syncDraft() {
                    stateMachine.setDraft(item.coalesceKey, field.text)
                }
                override fun insertUpdate(e: DocumentEvent?) = syncDraft()
                override fun removeUpdate(e: DocumentEvent?) = syncDraft()
                override fun changedUpdate(e: DocumentEvent?) = syncDraft()
            })
            field.addFocusListener(object : FocusAdapter() {
                override fun focusGained(e: FocusEvent?) {
                    stateMachine.setReplyFocused(item.coalesceKey, focused = true, nowMs = System.currentTimeMillis())
                    onTextInputFocusChanged?.invoke(true)
                }

                override fun focusLost(e: FocusEvent?) {
                    stateMachine.setReplyFocused(item.coalesceKey, focused = false, nowMs = System.currentTimeMillis())
                    onTextInputFocusChanged?.invoke(false)
                }
            })
            field.addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) {
                    if (e.keyCode == KeyEvent.VK_ESCAPE) {
                        e.consume()
                        dismissKey(item.coalesceKey, returnFocus = true)
                    }
                }
            })
            field.addActionListener { submitReply() }
            sendBtn.addActionListener { submitReply() }

            replyPanel.add(field, BorderLayout.CENTER)
            replyPanel.add(sendBtn, BorderLayout.EAST)
            card.add(replyPanel, BorderLayout.SOUTH)
            replyField = field
        }

        widgets = ToastCardWidgets(
            coalesceKey = item.coalesceKey,
            card = card,
            badgeLabel = badgeLabel,
            bodyLabel = bodyLabel,
            replyField = replyField,
            latestEvent = item.event,
        )

        val clickListener = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val eventToOpen = widgets.latestEvent
                dismissKey(item.coalesceKey, returnFocus = false)
                onToastClick(eventToOpen)
            }
        }
        card.addMouseListener(clickListener)
        headerRow.addMouseListener(clickListener)
        badgeLabel.addMouseListener(clickListener)
        bodyLabel.addMouseListener(clickListener)
        return widgets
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
