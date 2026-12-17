package app.linkpoint.pc

import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

/**
 * Registers a [DocumentListener] on this text component's current [javax.swing.text.Document]
 * that forwards inserts, removals, and attribute changes to [onChange].
 *
 * Returns the registered [DocumentListener] so callers can remove it later if needed.
 */
internal fun JTextComponent.onDocumentChange(onChange: () -> Unit): DocumentListener {
    val listener = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = onChange()
        override fun removeUpdate(e: DocumentEvent) = onChange()
        override fun changedUpdate(e: DocumentEvent) = onChange()
    }
    document.addDocumentListener(listener)
    return listener
}
