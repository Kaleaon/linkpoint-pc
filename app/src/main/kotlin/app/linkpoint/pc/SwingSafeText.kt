package app.linkpoint.pc

import java.awt.Component
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JTextArea
import javax.swing.UIManager

/**
 * Shared plain-text Swing helpers for untrusted remote strings (script dialog
 * messages/buttons, MFA challenges, login error/status lines).
 *
 * Swing's [javax.swing.plaf.basic.BasicHTML] interprets any `JLabel`,
 * `JButton`, or `JOptionPane` string starting with `<html>` as HTML markup,
 * which enables dialog spoofing and outbound HTTP/SMB requests via `<img>`
 * tags. These helpers keep untrusted text strictly plain-text without
 * stripping or mutating the underlying strings, while leaving intentional
 * static HTML labels (such as TPV disclosures) unaffected.
 */
object SwingSafeText {
    /** Swing client property key that disables `BasicHTML` rendering on a component. */
    const val HTML_DISABLE_KEY: String = "html.disable"

    /** Disable Swing HTML rendering on [component]. */
    fun <T : JComponent> disableHtml(component: T): T {
        component.putClientProperty(HTML_DISABLE_KEY, true)
        return component
    }

    /**
     * Create a plain-text [JLabel] with `html.disable` set *before* assigning
     * [text], so `BasicHTML` never parses untrusted text even transiently.
     */
    fun plainLabel(text: String = ""): JLabel {
        val label = disableHtml(JLabel())
        label.text = text
        return label
    }

    /**
     * Create a plain-text [JButton] with `html.disable` set *before* assigning
     * [text], preserving the exact raw label string.
     */
    fun plainButton(text: String): JButton {
        val button = disableHtml(JButton())
        button.text = text
        return button
    }

    /**
     * Create a non-editable, word-wrapped [JTextArea] for untrusted dialog
     * messages. `JTextArea` uses a plain document and never invokes `BasicHTML`.
     */
    fun plainMessageArea(text: String, columns: Int = 40): JTextArea {
        val area = JTextArea(text).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            isOpaque = false
            border = null
            this.columns = columns
            UIManager.getFont("Label.font")?.let { font = it }
            UIManager.getColor("Label.foreground")?.let { foreground = it }
        }
        // Give the wrapped JTextArea a concrete width before JOptionPane lays
        // it out so preferred height accounts for wrapped lines.
        val prefWidth = area.preferredSize.width.coerceAtLeast(320)
        area.size = Dimension(prefWidth, Short.MAX_VALUE.toInt())
        return area
    }

    /**
     * Components backing a plain-text option dialog, exposed for unit testing
     * without requiring a display server.
     */
    data class PlainOptionPane(
        val pane: JOptionPane,
        val messageArea: JTextArea,
        val buttons: List<JButton>,
    )

    /**
     * Build a [JOptionPane] whose message is a plain-text [JTextArea] and whose
     * option controls are plain-text [JButton]s with `html.disable = true`.
     * Clicking button `i` sets `pane.value = i`, matching the selected-index
     * contract of [JOptionPane.showOptionDialog].
     */
    fun createPlainOptionPane(
        message: String,
        options: List<String>,
        messageType: Int = JOptionPane.PLAIN_MESSAGE,
        initialSelectionIndex: Int = 0,
    ): PlainOptionPane {
        val messageArea = plainMessageArea(message)
        val buttons = options.map { plainButton(it) }
        val initialButton = buttons.getOrNull(initialSelectionIndex)
        val pane = JOptionPane(
            messageArea,
            messageType,
            JOptionPane.DEFAULT_OPTION,
            null,
            buttons.toTypedArray(),
            initialButton,
        )
        buttons.forEachIndexed { index, button ->
            button.addActionListener {
                pane.value = index
            }
        }
        return PlainOptionPane(pane, messageArea, buttons)
    }

    /**
     * Show a modal plain-text option dialog and return the 0-based index of
     * the clicked option, or [JOptionPane.CLOSED_OPTION] (`-1`) if dismissed.
     */
    fun showPlainOptionDialog(
        parentComponent: Component?,
        message: String,
        title: String,
        options: List<String>,
        messageType: Int = JOptionPane.PLAIN_MESSAGE,
        initialSelectionIndex: Int = 0,
    ): Int {
        val built = createPlainOptionPane(message, options, messageType, initialSelectionIndex)
        val dialog = built.pane.createDialog(parentComponent, title)
        return try {
            dialog.isVisible = true
            val selected = built.pane.value
            if (selected is Int && selected in options.indices) selected else JOptionPane.CLOSED_OPTION
        } finally {
            dialog.dispose()
        }
    }

    /**
     * Show a modal plain-text input dialog whose prompt [message] is rendered
     * in a non-editable [JTextArea] instead of an HTML-capable [JLabel].
     */
    fun showPlainInputDialog(
        parentComponent: Component?,
        message: String,
        title: String,
        messageType: Int = JOptionPane.PLAIN_MESSAGE,
    ): String? = JOptionPane.showInputDialog(
        parentComponent,
        plainMessageArea(message),
        title,
        messageType,
    )

    /**
     * Format the login ToS fallback HTML line with [gridLabel] XML-escaped
     * (including quotes) as defense in depth.
     */
    fun formatTosFallbackHtml(gridLabel: String): String {
        val safeLabel = PcXmlSupport.escapeXml(gridLabel, escapeQuotes = true)
        return "<html>Before logging in, read the Terms of Service published by $safeLabel on its website.</html>"
    }
}
