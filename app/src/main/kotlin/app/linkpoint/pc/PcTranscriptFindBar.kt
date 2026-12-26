package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import java.awt.Insets
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.text.DefaultHighlighter

/**
 * Inline `Ctrl+F` find bar for live Local, IM, Group, and torn-off IM chat panes.
 *
 * Uses [PcTranscriptSearchEngine] (literal case-insensitive substring matching across
 * sender names and message bodies), highlights all matches and the active match via
 * [JTextPane.getHighlighter], and supports `Enter` (Next), `Shift+Enter` (Previous),
 * and `Esc` (Close).
 */
class PcTranscriptFindBar(
    private val targetPane: JTextPane,
    private val onCloseFocusReturn: (() -> Unit)? = null,
) : JPanel(BorderLayout(6, 0)) {

    val searchState = PcTranscriptSearchState()
    val queryField = PcAccessibleControls.accessibleTextField("Find in chat").apply {
        columns = 20
    }
    val counterLabel = JLabel("0 / 0")
    val prevButton = JButton(PcStrings.desktop("Previous")).apply {
        isFocusable = false
        margin = Insets(2, 6, 2, 6)
        toolTipText = PcStrings.desktop("Previous match (Shift+Enter)")
    }
    val nextButton = JButton(PcStrings.desktop("Next")).apply {
        isFocusable = false
        margin = Insets(2, 6, 2, 6)
        toolTipText = PcStrings.desktop("Next match (Enter)")
    }
    val closeButton = JButton("×").apply {
        isFocusable = false
        margin = Insets(2, 6, 2, 6)
        toolTipText = PcStrings.desktop("Close find bar (Esc)")
    }

    private val highlightTags = ArrayList<Any>()

    init {
        isOpaque = true
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, PcTheme.colors.ink2),
            BorderFactory.createEmptyBorder(4, 6, 4, 6),
        )

        val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            isOpaque = false
            add(JLabel(PcStrings.desktop("Find:")))
            add(queryField)
            add(counterLabel)
        }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            isOpaque = false
            add(prevButton)
            add(nextButton)
            add(closeButton)
        }
        add(left, BorderLayout.CENTER)
        add(right, BorderLayout.EAST)

        queryField.onDocumentChange { runSearch(scrollToActive = true) }
        nextButton.addActionListener { jumpNext() }
        prevButton.addActionListener { jumpPrev() }
        closeButton.addActionListener { closeBar() }

        val enterKey = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0)
        val shiftEnterKey = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK)
        val escKey = KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)

        queryField.getInputMap(JComponent.WHEN_FOCUSED).put(enterKey, "pc.find.next")
        queryField.actionMap.put(
            "pc.find.next",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    jumpNext()
                }
            },
        )
        queryField.getInputMap(JComponent.WHEN_FOCUSED).put(shiftEnterKey, "pc.find.prev")
        queryField.actionMap.put(
            "pc.find.prev",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    jumpPrev()
                }
            },
        )
        queryField.getInputMap(JComponent.WHEN_FOCUSED).put(escKey, "pc.find.close")
        queryField.actionMap.put(
            "pc.find.close",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    closeBar()
                }
            },
        )

        isVisible = false
    }

    /** Binds `Ctrl+F` on [container] (and descendants) to open and focus this find bar. */
    fun bindCtrlF(container: JComponent) {
        val ctrlF = KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK)
        container.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(ctrlF, "pc.find.open")
        container.actionMap.put(
            "pc.find.open",
            object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    openAndFocus()
                }
            },
        )
    }

    fun openAndFocus() {
        isVisible = true
        parent?.revalidate()
        parent?.repaint()
        runSearch(scrollToActive = true)
        SwingUtilities.invokeLater {
            queryField.requestFocusInWindow()
            queryField.selectAll()
        }
    }

    fun closeBar() {
        clearHighlights()
        searchState.clear()
        counterLabel.text = "0 / 0"
        isVisible = false
        parent?.revalidate()
        parent?.repaint()
        onCloseFocusReturn?.invoke() ?: targetPane.requestFocusInWindow()
    }

    /** Re-runs highlighting when new messages arrive while the find bar is open. */
    fun refreshIfVisible() {
        if (!isVisible) return
        runSearch(scrollToActive = false)
    }

    fun jumpNext() {
        if (searchState.matches.isEmpty()) {
            runSearch(scrollToActive = true)
            return
        }
        val match = searchState.nextMatch()
        updateHighlightsAndCounter(scrollTo = match)
    }

    fun jumpPrev() {
        if (searchState.matches.isEmpty()) {
            runSearch(scrollToActive = true)
            return
        }
        val match = searchState.prevMatch()
        updateHighlightsAndCounter(scrollTo = match)
    }

    private fun runSearch(scrollToActive: Boolean) {
        val doc = targetPane.document
        val docText = runCatching { doc.getText(0, doc.length) }.getOrDefault("")
        searchState.update(docText, queryField.text)
        updateHighlightsAndCounter(scrollTo = if (scrollToActive) searchState.activeMatch() else null)
    }

    private fun updateHighlightsAndCounter(scrollTo: PcDocumentMatchSpan?) {
        clearHighlights()
        counterLabel.text = searchState.counterText()
        val matches = searchState.matches
        val activeIdx = searchState.activeIndex
        val highlighter = targetPane.highlighter
        val allPainter = DefaultHighlighter.DefaultHighlightPainter(Color(0xFF, 0xD5, 0x4F, 110))
        val activePainter = DefaultHighlighter.DefaultHighlightPainter(Color(0xFF, 0x98, 0x00, 190))

        for ((idx, span) in matches.withIndex()) {
            val painter = if (idx == activeIdx) activePainter else allPainter
            runCatching {
                highlightTags += highlighter.addHighlight(span.start, span.end, painter)
            }
        }
        if (scrollTo != null) {
            runCatching {
                val rect = targetPane.modelToView2D(scrollTo.start)
                if (rect != null) {
                    targetPane.scrollRectToVisible(rect.bounds)
                }
            }
        }
    }

    private fun clearHighlights() {
        val highlighter = targetPane.highlighter
        for (tag in highlightTags) {
            runCatching { highlighter.removeHighlight(tag) }
        }
        highlightTags.clear()
    }
}
