package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities

/**
 * The chat-logs panel (mirror cycle 340 — Android
 * `ui/PresenceAndLogsUi.kt`'s logs sheet, same commit as
 * PcChatLogStore.kt): search box + channel picker + newest-first
 * transcript list + plain-text export + clear-with-confirm.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose sheet):
 * - Android exports via `CreateDocument("text/plain")`; the bridge
 *   exports via the save-file dialog it already uses for the .ics
 *   notice export (Main.kt) — the user picks where the `.txt` goes.
 * - Android's channel chips become a combo box; the list is a
 *   read-only text area (one rendered line per record, the export's
 *   line shape via [PcChatLogStore.formatLogLine]).
 * - The enabled checkbox is Android's `chatLogsEnabled` toggle
 *   (Prefs `chat_logs_enabled`, default true); the bridge persists it
 *   in AppConfig (`chatLogsEnabled`), wired by Main.kt.
 * - The panel loads lazily on [refresh] — records are read from the
 *   per-account transcript file, never held in memory across
 *   sessions. A missing file is the normal first-run state (empty
 *   list + "No chat logged yet" line), not an error.
 */
class PcChatLogPanel(
    private val host: PcChatLogHost,
    private val onStatus: (String) -> Unit,
    enabled: Boolean,
    private val onEnabledChanged: (Boolean) -> Unit,
) : JPanel(BorderLayout()) {
    private val searchField = PcAccessibleControls.accessibleTextField("Search", columns = 20)
    private val channelBox = PcAccessibleControls.accessibleComboBox<String>("Channel")
    private val enabledBox = JCheckBox("Save chat logs", enabled)
    private val logArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }
    private val countLabel = JLabel()

    /** Channel keys in combo order, parallel to [channelBox]'s items. */
    private var channelKeys: List<String> = listOf(PcChatLogStore.CHANNEL_ALL)
    private var allRecords: List<PcChatLogRecord> = emptyList()
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    init {
        val top = JPanel(FlowLayout(FlowLayout.LEFT))
        top.add(PcAccessibleControls.accessibleLabel("Search:", searchField))
        top.add(searchField)
        top.add(PcAccessibleControls.accessibleLabel("Channel:", channelBox))
        top.add(channelBox)
        top.add(enabledBox)
        add(top, BorderLayout.NORTH)
        add(JScrollPane(logArea), BorderLayout.CENTER)

        val bottom = JPanel(FlowLayout(FlowLayout.LEFT))
        val refreshButton = JButton("Refresh")
        val exportButton = JButton("Export…")
        val clearButton = JButton("Clear logs…")
        bottom.add(refreshButton)
        bottom.add(exportButton)
        bottom.add(clearButton)
        bottom.add(countLabel)
        add(bottom, BorderLayout.SOUTH)

        val reRender: () -> Unit = { render() }
        searchField.addActionListener { reRender() }
        searchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = reRender()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = reRender()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = reRender()
        })
        channelBox.addActionListener { reRender() }
        enabledBox.addActionListener {
            val on = enabledBox.isSelected
            onEnabledChanged(on)
            onStatus(if (on) "Chat logging on." else "Chat logging off — new messages are not saved.")
        }
        refreshButton.addActionListener { refresh() }
        exportButton.addActionListener { exportFiltered() }
        clearButton.addActionListener { clearLogs() }
        refresh()
    }

    /** Reloads the transcript from disk and re-renders. */
    fun refresh() {
        allRecords = host.loadAll()
        val channels = PcChatLogStore.channels(allRecords)
        channelKeys = channels.map { it.first }
        val selected = (channelBox.selectedItem as? String)
            ?.let { label -> channels.firstOrNull { it.second == label }?.first }
            ?: PcChatLogStore.CHANNEL_ALL
        channelBox.removeAllItems()
        for ((_, label) in channels) channelBox.addItem(label)
        channelBox.selectedItem = channels.firstOrNull { it.first == selected }?.second
            ?: channels.firstOrNull()?.second
        render()
    }

    private fun selectedChannelKey(): String {
        val idx = channelBox.selectedIndex.coerceIn(0, channelKeys.size - 1)
        return if (channelKeys.isEmpty()) PcChatLogStore.CHANNEL_ALL else channelKeys[idx]
    }

    private fun filteredNewestFirst(): List<PcChatLogRecord> {
        val key = selectedChannelKey()
        return PcChatLogStore.filter(allRecords, searchField.text ?: "", key).asReversed()
    }

    private fun render() {
        val filtered = filteredNewestFirst()
        val sb = StringBuilder()
        if (filtered.isEmpty()) {
            sb.append(
                if (allRecords.isEmpty()) "No chat logged yet."
                else "No log lines match.",
            ).append('\n')
        } else {
            for (r in filtered) {
                sb.append(PcChatLogStore.formatLogLine(r, timeFmt)).append('\n')
            }
        }
        logArea.text = sb.toString()
        logArea.caretPosition = 0
        countLabel.text = "Showing ${filtered.size} of ${allRecords.size} lines"
    }

    /** Saves the current filter as a plain-text transcript (oldest-first, the export order). */
    private fun exportFiltered() {
        val filtered = filteredNewestFirst().asReversed()
        val channelLabel = (channelBox.selectedItem as? String) ?: "All Channels"
        val chooser = JFileChooser()
        chooser.selectedFile = File("linkpoint-chat-log-${PcChatLogStore.sanitizeKey(host.accountKeyNow())}.txt")
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        val text = PcChatLogStore.formatPlainTextExport(filtered, host.accountLabelNow(), channelLabel)
        runCatching { file.writeText(text, Charsets.UTF_8) }
            .onSuccess { onStatus("Saved ${filtered.size} log lines as ${file.name}.") }
            .onFailure { onStatus("Export failed: ${it.message ?: "unknown error"}") }
    }

    private fun clearLogs() {
        val answer = JOptionPane.showConfirmDialog(
            this,
            "Delete the saved chat log for this account? This cannot be undone.",
            "Clear chat logs",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (answer != JOptionPane.OK_OPTION) return
        host.clear()
        refresh()
        onStatus("Chat log cleared.")
    }
}
