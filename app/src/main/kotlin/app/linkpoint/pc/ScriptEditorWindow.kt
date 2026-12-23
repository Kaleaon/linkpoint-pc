package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Multi-tab desktop LSL & SLua script editor window supporting syntax highlighting,
 * line numbers, search & replace, dirty-state close prompts, save/compile upload,
 * running-state toggles, and script resets.
 */
class ScriptEditorWindow(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit,
) : JFrame(PcStrings.desktop("Script Editor — LSL / SLua")) {

    private val tabs = JTabbedPane()
    private val openTabs = LinkedHashMap<String, TabView>()

    private val findField = JTextField(16)
    private val replaceField = JTextField(16)
    private val caseSensitiveBox = JCheckBox(PcStrings.desktop("Match case"))
    private val findStatusLabel = JLabel("")

    private val monoFont = Font(Font.MONOSPACED, Font.PLAIN, 13)

    private val styleDefault = SimpleAttributeSet().apply { StyleConstants.setForeground(this, Color(225, 228, 232)) }
    private val styleKeyword = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, Color(198, 120, 221))
        StyleConstants.setBold(this, true)
    }
    private val styleType = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, Color(86, 182, 194))
        StyleConstants.setBold(this, true)
    }
    private val styleBuiltin = SimpleAttributeSet().apply { StyleConstants.setForeground(this, Color(97, 175, 239)) }
    private val styleEvent = SimpleAttributeSet().apply { StyleConstants.setForeground(this, Color(229, 192, 123)) }
    private val styleString = SimpleAttributeSet().apply { StyleConstants.setForeground(this, Color(152, 195, 121)) }
    private val styleComment = SimpleAttributeSet().apply {
        StyleConstants.setForeground(this, Color(120, 132, 148))
        StyleConstants.setItalic(this, true)
    }
    private val styleNumber = SimpleAttributeSet().apply { StyleConstants.setForeground(this, Color(209, 154, 102)) }

    private inner class TabView(var state: ScriptTabState) {
        val root = JPanel(BorderLayout(4, 4))
        val editor = JTextPane().apply {
            font = monoFont
            background = Color(30, 34, 42)
            foreground = Color(225, 228, 232)
            caretColor = Color.WHITE
        }
        val gutter = JTextArea("1").apply {
            font = monoFont
            isEditable = false
            background = Color(24, 27, 34)
            foreground = Color(120, 130, 145)
            border = BorderFactory.createEmptyBorder(2, 6, 2, 6)
        }
        val diagnosticsArea = JTextArea(4, 60).apply {
            font = monoFont
            isEditable = false
            background = Color(24, 27, 34)
            foreground = Color(220, 200, 140)
            text = PcStrings.desktop("Ready.")
        }
        val languageBox = JComboBox(ScriptLanguage.entries.toTypedArray()).apply {
            selectedItem = state.language
        }
        val runningBox = JCheckBox(PcStrings.desktop("Running"), state.running).apply {
            isEnabled = state.isTaskScript
        }
        val saveButton = JButton(PcStrings.desktop("Save & Compile"))
        val resetButton = JButton(PcStrings.desktop("Reset")).apply {
            isEnabled = state.isTaskScript
        }
        val closeButton = JButton(PcStrings.desktop("Close Tab"))

        var suppressingEvents = false
        var lastMatchIndex = -1

        init {
            val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                add(JLabel(PcStrings.desktop("Target:")))
                add(languageBox)
                add(saveButton)
                add(runningBox)
                add(resetButton)
                add(closeButton)
            }
            val scroll = JScrollPane(editor).apply {
                setRowHeaderView(gutter)
            }
            val diagScroll = JScrollPane(diagnosticsArea).apply {
                border = BorderFactory.createTitledBorder(PcStrings.desktop("Compile Diagnostics"))
            }
            val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, scroll, diagScroll).apply {
                resizeWeight = 0.82
            }
            root.add(toolbar, BorderLayout.NORTH)
            root.add(split, BorderLayout.CENTER)

            editor.document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent) = onTextEdited()
                override fun removeUpdate(e: DocumentEvent) = onTextEdited()
                override fun changedUpdate(e: DocumentEvent) = Unit
            })
            languageBox.addActionListener {
                val lang = languageBox.selectedItem as? ScriptLanguage ?: return@addActionListener
                state = state.copy(language = lang)
                applyHighlighting()
            }
            saveButton.addActionListener { saveAndCompile(this) }
            runningBox.addActionListener {
                val oid = state.objectId ?: return@addActionListener
                val wantRun = runningBox.isSelected
                state = state.copy(running = wantRun)
                runCatching { session.setScriptRunning(oid, state.itemId, wantRun) }
                onStatus("Set script ${state.title} running=$wantRun.")
            }
            resetButton.addActionListener {
                val oid = state.objectId ?: return@addActionListener
                runCatching { session.resetScript(oid, state.itemId) }
                diagnosticsArea.text = PcStrings.desktop("Script reset requested.")
                onStatus("Reset script ${state.title}.")
            }
            closeButton.addActionListener { closeTab(state.tabKey) }

            setSourceText(state.currentText, markSaved = true)
        }

        fun setSourceText(text: String, markSaved: Boolean) {
            suppressingEvents = true
            try {
                editor.text = text
                state = if (markSaved) state.copy(savedText = text, currentText = text) else state.copy(currentText = text)
                gutter.text = ScriptEditorLogic.lineNumberGutter(text)
            } finally {
                suppressingEvents = false
            }
            applyHighlighting()
            updateTabTitle(this)
        }

        private fun onTextEdited() {
            if (suppressingEvents) return
            val text = editor.text
            state = state.copy(currentText = text)
            gutter.text = ScriptEditorLogic.lineNumberGutter(text)
            updateTabTitle(this)
            SwingUtilities.invokeLater { applyHighlighting() }
        }

        fun applyHighlighting() {
            val doc = editor.styledDocument
            val text = editor.text
            val spans = ScriptEditorLogic.tokenize(text, state.language)
            suppressingEvents = true
            try {
                doc.setCharacterAttributes(0, text.length, styleDefault, true)
                for (span in spans) {
                    val attr = when (span.kind) {
                        ScriptTokenKind.KEYWORD -> styleKeyword
                        ScriptTokenKind.TYPE -> styleType
                        ScriptTokenKind.BUILTIN -> styleBuiltin
                        ScriptTokenKind.EVENT -> styleEvent
                        ScriptTokenKind.STRING -> styleString
                        ScriptTokenKind.COMMENT -> styleComment
                        ScriptTokenKind.NUMBER -> styleNumber
                    }
                    doc.setCharacterAttributes(span.start, span.end - span.start, attr, true)
                }
            } finally {
                suppressingEvents = false
            }
        }
    }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        preferredSize = Dimension(880, 620)
        layout = BorderLayout(4, 4)

        val findBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(JLabel(PcStrings.desktop("Find:")))
            add(findField)
            val findNextBtn = JButton(PcStrings.desktop("Find Next"))
            add(findNextBtn)
            add(JLabel(PcStrings.desktop("Replace:")))
            add(replaceField)
            val replaceAllBtn = JButton(PcStrings.desktop("Replace All"))
            add(replaceAllBtn)
            add(caseSensitiveBox)
            add(findStatusLabel)
            findNextBtn.addActionListener { findNext() }
            findField.addActionListener { findNext() }
            replaceAllBtn.addActionListener { replaceAll() }
        }

        add(findBar, BorderLayout.NORTH)
        add(tabs, BorderLayout.CENTER)

        rootPane.registerKeyboardAction(
            { currentTab()?.let { saveAndCompile(it) } },
            KeyStroke.getKeyStroke(KeyEvent.VK_S, KeyEvent.CTRL_DOWN_MASK),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )
        rootPane.registerKeyboardAction(
            { findField.requestFocusInWindow(); findField.selectAll() },
            KeyStroke.getKeyStroke(KeyEvent.VK_F, KeyEvent.CTRL_DOWN_MASK),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                val dirty = openTabs.values.filter { it.state.isDirty }
                if (dirty.isNotEmpty()) {
                    val choice = JOptionPane.showConfirmDialog(
                        this@ScriptEditorWindow,
                        PcStrings.desktop("You have unsaved script changes. Close without saving?"),
                        PcStrings.desktop("Unsaved Changes"),
                        JOptionPane.YES_NO_OPTION,
                    )
                    if (choice != JOptionPane.YES_OPTION) return
                }
                isVisible = false
            }
        })

        pack()
    }

    /** Open or focus a script tab (from an in-world object's contents or agent inventory). */
    fun openScript(
        title: String,
        itemId: Uuid,
        objectId: Uuid? = null,
        assetId: Uuid? = null,
        initialSource: String? = null,
    ) {
        val key = "${objectId?.toString() ?: "inv"}:$itemId"
        val existing = openTabs[key]
        if (existing != null) {
            tabs.selectedComponent = existing.root
            isVisible = true
            toFront()
            return
        }
        val initialText = initialSource ?: "// Loading script $title…"
        val lang = ScriptEditorLogic.detectLanguage(initialText)
        val running = objectId?.let { session.scriptRunningStates.value[it to itemId]?.running } ?: true
        val view = TabView(
            ScriptTabState(
                tabKey = key,
                title = title.ifBlank { "Script" },
                itemId = itemId,
                objectId = objectId,
                assetId = assetId,
                language = lang,
                savedText = initialText,
                currentText = initialText,
                running = running,
            ),
        )
        openTabs[key] = view
        tabs.addTab(view.state.tabLabel, view.root)
        tabs.selectedComponent = view.root
        isVisible = true
        toFront()

        if (objectId != null) {
            runCatching { session.queryScriptRunning(objectId, itemId) }
        }
        if (initialSource == null && assetId != null && assetId != Uuid.ZERO) {
            scope.launch {
                val loaded = runCatching { session.fetchScriptText(assetId) }
                SwingUtilities.invokeLater {
                    loaded.onSuccess { text ->
                        val detected = ScriptEditorLogic.detectLanguage(text)
                        view.state = view.state.copy(language = detected)
                        view.languageBox.selectedItem = detected
                        view.setSourceText(text, markSaved = true)
                        view.diagnosticsArea.text = PcStrings.desktop("Loaded script source.")
                    }.onFailure { err ->
                        view.diagnosticsArea.text = "Could not fetch script source: ${err.message ?: err.javaClass.simpleName}"
                    }
                }
            }
        }
    }

    private fun currentTab(): TabView? {
        val comp = tabs.selectedComponent ?: return null
        return openTabs.values.firstOrNull { it.root === comp }
    }

    private fun updateTabTitle(view: TabView) {
        val idx = tabs.indexOfComponent(view.root)
        if (idx >= 0) tabs.setTitleAt(idx, view.state.tabLabel)
    }

    private fun closeTab(key: String) {
        val view = openTabs[key] ?: return
        if (view.state.isDirty) {
            val choice = JOptionPane.showConfirmDialog(
                this,
                PcStrings.desktop("Discard unsaved changes in this script?"),
                PcStrings.desktop("Unsaved Script"),
                JOptionPane.YES_NO_OPTION,
            )
            if (choice != JOptionPane.YES_OPTION) return
        }
        openTabs.remove(key)
        tabs.remove(view.root)
    }

    private fun saveAndCompile(view: TabView) {
        view.saveButton.isEnabled = false
        view.diagnosticsArea.text = PcStrings.desktop("Uploading & compiling…")
        val source = view.editor.text
        val st = view.state
        scope.launch {
            val res = runCatching {
                session.uploadScriptAsset(
                    itemId = st.itemId,
                    source = source,
                    taskId = st.objectId,
                    isRunning = st.running,
                    target = st.language.compileTarget,
                )
            }
            SwingUtilities.invokeLater {
                view.saveButton.isEnabled = true
                res.onSuccess { result ->
                    view.state = view.state.copy(
                        savedText = source,
                        currentText = source,
                        assetId = if (result.assetId != Uuid.ZERO) result.assetId else view.state.assetId,
                        compileErrors = result.errors,
                    )
                    updateTabTitle(view)
                    view.diagnosticsArea.text = if (result.compiled && result.errors.isEmpty()) {
                        PcStrings.desktop("Compiled and saved successfully.")
                    } else if (result.errors.isNotEmpty()) {
                        result.errors.joinToString("\n")
                    } else {
                        PcStrings.desktop("Saved (compilation reported warnings or failure).")
                    }
                    onStatus("Saved script ${st.title} (${st.language.displayName}).")
                }.onFailure { err ->
                    view.diagnosticsArea.text = "Upload failed: ${err.message ?: err.javaClass.simpleName}"
                }
            }
        }
    }

    private fun findNext() {
        val view = currentTab() ?: return
        val q = findField.text
        val matches = ScriptEditorLogic.findAll(view.editor.text, q, caseSensitiveBox.isSelected)
        if (matches.isEmpty()) {
            findStatusLabel.text = PcStrings.desktop("No matches")
            return
        }
        view.lastMatchIndex = (view.lastMatchIndex + 1) % matches.size
        val m = matches[view.lastMatchIndex]
        view.editor.requestFocusInWindow()
        view.editor.select(m.start, m.end)
        findStatusLabel.text = "${view.lastMatchIndex + 1} / ${matches.size}"
    }

    private fun replaceAll() {
        val view = currentTab() ?: return
        val q = findField.text
        if (q.isEmpty()) return
        val (replaced, count) = ScriptEditorLogic.replaceAll(
            view.editor.text,
            q,
            replaceField.text,
            caseSensitiveBox.isSelected,
        )
        if (count > 0) {
            view.setSourceText(replaced, markSaved = false)
        }
        findStatusLabel.text = "Replaced $count"
    }
}
