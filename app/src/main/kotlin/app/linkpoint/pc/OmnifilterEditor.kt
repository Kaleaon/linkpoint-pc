package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.filter.FieldMatchKind
import app.linkpoint.core.filter.MessageRule
import app.linkpoint.core.filter.MessageSourceType
import app.linkpoint.core.filter.OmnifilterImportResult
import app.linkpoint.core.filter.OmnifilterNotecard
import app.linkpoint.core.filter.OmnifilterRuleSet
import app.linkpoint.core.filter.OmnifilterSettings
import app.linkpoint.core.model.ConnectionState
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Frame
import java.awt.GridLayout
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Bridge-app U-65 piece (mirror cycle 30): the Omnifilter editor
 * floater as a Swing dialog — the parity reference the WinUI 3
 * floater (spec §2, MESSAGE RULES · OMNIFILTER, 720×560
 * reference) translates at M3. The WinUI floater stays SPEC-ONLY;
 * this dialog is the bridge's live editor against the landed
 * core. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 *
 * Shape (spec §2.1/§2.2/§2.3/§4):
 * - Rules tab: master toggle (ships OFF; OFF means the matcher
 *   never runs), rule-set selector ("Default" always present,
 *   cannot be removed) with ADD SET / RENAME SET / DELETE SET,
 *   rule list in user order (first enabled rule wins) with UP /
 *   DOWN reorder, ADD RULE (opens the editor on the new rule
 *   immediately, so an actionless rule is never saved by
 *   accident) / DELETE RULE (confirm), and the rule editor pane
 *   below the list (name, enabled, sender + match + Aa,
 *   content + match + Aa, region, owner UUID, 13 source-type
 *   checkboxes, one action, reply delay 0–3 s in 0.1 s steps).
 * - Filter log tab (§4): the core's log, polled on a 1 s timer
 *   while open (never pushed, no event kind); CLEAR LOG empties
 *   the view only — the log is session-scoped and never
 *   persisted. A dropped line appears here even though it never
 *   reaches chat (D-U65-10).
 * - Import / export (§2.3): rule sets travel as inventory
 *   notecards `[Omnifilter] <name>` (header + version ≤ 4,
 *   duplicate names rejected). The bridge has no inventory
 *   notecard picker — import pastes a notecard BODY, export
 *   shows the body text to copy (the WinUI picker is
 *   inventory-screen-spec §2, not this dialog).
 *
 * Save semantics (spec §2.2/§8): the editor writes through to
 * the in-memory document on every field change; the file is
 * written on a 5 s dirty timer + on close, and the push to the
 * core (`session.updateOmnifilterSettings`) rides the same
 * timer — one push per dirty window, never per keystroke. An
 * invalid rule (bad owner UUID, no source type) cannot be left:
 * leaving the editor pane with an invalid rule keeps the dialog
 * open on that rule with the error line shown — the shell never
 * pushes an invalid document to the core. The file is the
 * per-account `omnifilter-<slug>.xml` next to the app
 * (`OmnifilterStore`); the core owns the format.
 *
 * The dialog works offline: rules are edited against the stored
 * document and apply at the next login (the session loads them
 * in `collectSession`). The filter-log tab says so while there
 * is no live session.
 */
class OmnifilterEditorDialog(
    owner: Frame,
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
) : JDialog(owner, "MESSAGE RULES · OMNIFILTER", false) {

    /** The working document — the file's content, edited in place. The core's copy is pushed on the dirty timer. */
    private var doc: OmnifilterSettings = session.omnifilterSettings.value

    /** The selected rule's index in the selected set, or -1. */
    private var selectedRuleIndex: Int = -1

    /** True while the editor pane is being populated from the model — field listeners stay silent. */
    private var populating: Boolean = false

    private val statusLabel = JLabel()
    private val masterToggle = JCheckBox(PcStrings.desktop("OMNIFILTER")).apply {
        isSelected = doc.enabled
        toolTipText = PcStrings.desktop("Shipped OFF — OFF means the matcher never runs: every message is delivered unfiltered.")
    }
    private val setCombo = PcAccessibleControls.accessibleComboBox<String>("Rule set")
    private val ruleListModel = DefaultListModel<String>()
    private val ruleList = JList(ruleListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val errorLabel = JLabel()
    private val warningLabel = JLabel()
    private val nameField = PcAccessibleControls.accessibleTextField("Name", columns = 24)
    private val enabledBox = JCheckBox(PcStrings.desktop("Enabled"))
    private val senderField = PcAccessibleControls.accessibleTextField("Sender", columns = 24)
    private val senderMatchCombo = PcAccessibleControls.accessibleComboBox("Sender match mode", arrayOf("Exact", "Substring", "Regex"))
    private val senderAaBox = JCheckBox(PcStrings.desktop("Aa (case sensitive)"))
    private val contentField = PcAccessibleControls.accessibleTextField("Content", columns = 24)
    private val contentMatchCombo = PcAccessibleControls.accessibleComboBox("Content match mode", arrayOf("Exact", "Substring", "Regex"))
    private val contentAaBox = JCheckBox(PcStrings.desktop("Aa (case sensitive)"))
    private val regionField = PcAccessibleControls.accessibleTextField("Region (exact, empty = any)", columns = 24)
    private val ownerField = PcAccessibleControls.accessibleTextField("Owner UUID (exact, empty = any)", columns = 24)
    private val sourceBoxes: Map<MessageSourceType, JCheckBox> =
        OMNIFILTER_SOURCE_TYPES.associate { (type, label) -> type to JCheckBox(label) }
    private val actionCombo = PcAccessibleControls.accessibleComboBox("Action", arrayOf("Chat Replace", "Button Reply", "Text Box Reply"))
    private val actionValueField = PcAccessibleControls.accessibleTextField("Value", columns = 24)
    private val actionHintLabel = JLabel()
    private val delaySlider = PcAccessibleControls.accessibleSlider(
        "Reply Delay",
        0f,
        0,
        30,
        PcSliderValueUnit.INTEGER,
    ).apply {
        majorTickSpacing = 10
        minorTickSpacing = 1
        paintTicks = true
    }
    private val delayLabel = JLabel(PcStrings.desktop("0.0 s"))
    private val logArea = JTextArea().apply { isEditable = false }
    private val logNoteLabel = JLabel()

    /** The 5 s dirty timer (spec §8): one file write + one core push per dirty window, never per keystroke. */
    private val dirtyTimer = Timer(5000) { flush() }.apply { isRepeats = false }

    /** The 1 s filter-log poll (spec §4): while the dialog is open, never pushed, no event kind. */
    private val logTimer = Timer(1000) { refreshLog() }.apply { isRepeats = true }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        preferredSize = Dimension(720, 560)
        layout = BorderLayout()

        val header = JPanel(BorderLayout())
        header.add(masterToggle, BorderLayout.WEST)
        header.add(statusLabel, BorderLayout.CENTER)
        add(header, BorderLayout.NORTH)

        val tabs = JTabbedPane()
        tabs.addTab(PcStrings.desktop("Rules"), rulesPanel())
        tabs.addTab(PcStrings.desktop("Filter log"), logPanel())
        add(tabs, BorderLayout.CENTER)

        masterToggle.addActionListener {
            doc = doc.copy(enabled = masterToggle.isSelected)
            markDirty()
        }
        ruleList.addListSelectionListener {
            if (!it.valueIsAdjusting) selectRule(ruleList.selectedIndex)
        }
        setCombo.addActionListener {
            val name = setCombo.selectedItem as? String ?: return@addActionListener
            if (name != doc.selectedRuleSet) {
                doc = doc.copy(selectedRuleSet = name)
                selectedRuleIndex = -1
                refreshRuleList()
                markDirty()
            }
        }

        // Field listeners write through to the in-memory document on
        // every change (spec §2.2) — no per-field SAVE button.
        nameField.onDocumentChange { applyEditorToRule() }
        senderField.onDocumentChange { applyEditorToRule() }
        contentField.onDocumentChange { applyEditorToRule() }
        regionField.onDocumentChange { applyEditorToRule() }
        ownerField.onDocumentChange { applyEditorToRule() }
        actionValueField.onDocumentChange { applyEditorToRule() }
        enabledBox.addActionListener { applyEditorToRule() }
        senderMatchCombo.addActionListener { applyEditorToRule() }
        senderAaBox.addActionListener { applyEditorToRule() }
        contentMatchCombo.addActionListener { applyEditorToRule() }
        contentAaBox.addActionListener { applyEditorToRule() }
        for (box in sourceBoxes.values) box.addActionListener { applyEditorToRule() }
        actionCombo.addActionListener {
            if (!populating) {
                // One action per rule (spec §2.2): choosing an action
                // clears the other two reply fields, so the model
                // never carries two actions at once.
                val current = currentRule() ?: return@addActionListener
                val cleared = when (actionCombo.selectedIndex) {
                    0 -> current.copy(buttonReply = "", textBoxReply = "")
                    1 -> current.copy(chatReplace = "", textBoxReply = "")
                    else -> current.copy(chatReplace = "", buttonReply = "")
                }
                replaceCurrentRule(cleared)
                populateEditor(cleared)
                applyEditorToRule()
            }
        }
        delaySlider.addChangeListener {
            delayLabel.text = "${delaySlider.value / 10.0} s"
            if (!delaySlider.valueIsAdjusting) applyEditorToRule()
        }

        refreshStatus()
        refreshSetCombo()
        refreshRuleList()
        selectRule(if (doc.selectedRules().isNotEmpty()) 0 else -1)
        refreshLog()
        logTimer.start()
        pack()
        setLocationRelativeTo(owner)
    }

    private fun rulesPanel(): JPanel {
        val panel = JPanel(BorderLayout())

        val setRow = JPanel()
        setRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Rule set:"), setCombo))
        setRow.add(setCombo)
        val addSetButton = JButton(PcStrings.desktop("ADD SET")).apply {
            addActionListener { addRuleSet() }
        }
        val renameSetButton = JButton(PcStrings.desktop("RENAME SET")).apply {
            addActionListener { renameRuleSet() }
        }
        val deleteSetButton = JButton(PcStrings.desktop("DELETE SET")).apply {
            addActionListener { deleteRuleSet() }
        }
        setRow.add(addSetButton)
        setRow.add(renameSetButton)
        setRow.add(deleteSetButton)
        panel.add(setRow, BorderLayout.NORTH)

        val listPanel = JPanel(BorderLayout())
        listPanel.add(JScrollPane(ruleList), BorderLayout.CENTER)
        val listButtons = JPanel()
        val upButton = JButton(PcStrings.desktop("UP")).apply { addActionListener { moveRule(-1) } }
        val downButton = JButton(PcStrings.desktop("DOWN")).apply { addActionListener { moveRule(1) } }
        val addRuleButton = JButton(PcStrings.desktop("ADD RULE")).apply { addActionListener { addRule() } }
        val deleteRuleButton = JButton(PcStrings.desktop("DELETE RULE")).apply { addActionListener { deleteRule() } }
        listButtons.add(upButton)
        listButtons.add(downButton)
        listButtons.add(addRuleButton)
        listButtons.add(deleteRuleButton)
        listPanel.add(listButtons, BorderLayout.SOUTH)

        val editor = editorPanel()
        val split = javax.swing.JSplitPane(
            javax.swing.JSplitPane.VERTICAL_SPLIT,
            listPanel,
            JScrollPane(editor),
        ).apply { dividerLocation = 180 }
        panel.add(split, BorderLayout.CENTER)

        val footer = JPanel()
        val importButton = JButton(PcStrings.desktop("IMPORT")).apply { addActionListener { importRuleSet() } }
        val exportButton = JButton(PcStrings.desktop("EXPORT")).apply { addActionListener { exportRuleSet() } }
        val closeButton = JButton(PcStrings.desktop("CLOSE")).apply { addActionListener { dispose() } }
        footer.add(importButton)
        footer.add(exportButton)
        footer.add(closeButton)
        panel.add(footer, BorderLayout.SOUTH)
        return panel
    }

    private fun editorPanel(): JPanel {
        val panel = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        fun row(label: String, comp: javax.swing.JComponent): JPanel {
            val row = JPanel(BorderLayout())
            row.add(PcAccessibleControls.accessibleLabel(label, comp), BorderLayout.WEST)
            row.add(comp, BorderLayout.CENTER)
            return row
        }
        fun matchRow(field: JTextField, combo: JComboBox<String>, aa: JCheckBox): JPanel {
            val row = JPanel()
            row.add(field)
            row.add(combo)
            row.add(aa)
            return row
        }
        panel.add(row("Name:", nameField))
        panel.add(enabledBox)
        panel.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Sender:"), senderField))
        panel.add(matchRow(senderField, senderMatchCombo, senderAaBox))
        panel.add(JLabel(OMNIFILTER_SENDER_REGEX_HINT))
        panel.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Content:"), contentField))
        panel.add(matchRow(contentField, contentMatchCombo, contentAaBox))
        panel.add(JLabel(OMNIFILTER_CONTENT_REGEX_HINT))
        panel.add(row("Region (exact, empty = any):", regionField))
        panel.add(row("Owner UUID (exact, empty = any):", ownerField))
        val sources = JPanel(GridLayout(0, 3))
        for ((_, box) in sourceBoxes) sources.add(box)
        panel.add(JLabel(PcStrings.desktop("Source types (at least one):")))
        panel.add(sources)
        panel.add(row("Action:", actionCombo))
        panel.add(row("Value:", actionValueField))
        panel.add(actionHintLabel)
        val delayRow = JPanel()
        delayRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Reply Delay:"), delaySlider))
        delayRow.add(delaySlider)
        delayRow.add(delayLabel)
        panel.add(delayRow)
        panel.add(warningLabel)
        panel.add(errorLabel)
        return panel
    }

    private fun logPanel(): JPanel {
        val panel = JPanel(BorderLayout())
        panel.add(JScrollPane(logArea), BorderLayout.CENTER)
        val footer = JPanel(BorderLayout())
        footer.add(logNoteLabel, BorderLayout.CENTER)
        val clearButton = JButton(PcStrings.desktop("CLEAR LOG")).apply {
            addActionListener {
                session.clearFilterLog()
                refreshLog()
            }
        }
        footer.add(clearButton, BorderLayout.EAST)
        panel.add(footer, BorderLayout.SOUTH)
        return panel
    }

    private fun refreshStatus() {
        val live = session.state.value == ConnectionState.CONNECTED
        statusLabel.text = if (live) {
            "Live session — rules filter now. The filter log is session-scoped and cleared on logout."
        } else {
            "No live session — rules are stored and apply at the next login."
        }
    }

    private fun refreshSetCombo() {
        val names = doc.ruleSets.map { it.name }
        setCombo.model = DefaultComboBoxModel(names.toTypedArray())
        setCombo.selectedItem = doc.selectedRuleSet
    }

    private fun refreshRuleList() {
        val rules = doc.selectedRules()
        ruleListModel.clear()
        rules.forEach { ruleListModel.addElement(omnifilterRuleSummary(it)) }
        if (selectedRuleIndex in rules.indices) {
            ruleList.selectedIndex = selectedRuleIndex
        }
    }

    /** The selected rule, or null when none is selected. */
    private fun currentRule(): MessageRule? {
        val rules = doc.selectedRules()
        return if (selectedRuleIndex in rules.indices) rules[selectedRuleIndex] else null
    }

    private fun selectRule(index: Int) {
        // Leaving the editor pane with an invalid rule keeps the
        // dialog open on that rule with the error line shown
        // (spec §2.2) — the shell never pushes an invalid document.
        if (selectedRuleIndex >= 0 && index != selectedRuleIndex) {
            val error = currentRuleError()
            if (error != null) {
                errorLabel.text = error
                ruleList.selectedIndex = selectedRuleIndex
                return
            }
        }
        selectedRuleIndex = index
        val rule = currentRule()
        if (rule == null) {
            errorLabel.text = ""
            warningLabel.text = ""
            actionHintLabel.text = OMNIFILTER_NO_RULE_SELECTED_LINE
        } else {
            populateEditor(rule)
        }
    }

    private fun populateEditor(rule: MessageRule) {
        populating = true
        try {
            nameField.text = rule.name
            enabledBox.isSelected = rule.enabled
            senderField.text = rule.sender
            senderMatchCombo.selectedIndex = rule.senderMatch.ordinal
            senderAaBox.isSelected = !rule.senderCaseInsensitive
            contentField.text = rule.content
            contentMatchCombo.selectedIndex = rule.contentMatch.ordinal
            contentAaBox.isSelected = !rule.contentCaseInsensitive
            regionField.text = rule.region
            ownerField.text = rule.ownerId?.toString() ?: ""
            for ((type, box) in sourceBoxes) box.isSelected = type in rule.types
            when {
                rule.buttonReply.isNotEmpty() -> {
                    actionCombo.selectedIndex = 1
                    actionValueField.text = rule.buttonReply
                    actionHintLabel.text = OMNIFILTER_BUTTON_REPLY_HINT
                }
                rule.chatReplace.isNotEmpty() -> {
                    actionCombo.selectedIndex = 0
                    actionValueField.text = rule.chatReplace
                    actionHintLabel.text = OMNIFILTER_EMPTY_REPLACEMENT_LINE
                }
                else -> {
                    actionCombo.selectedIndex = 2
                    actionValueField.text = rule.textBoxReply
                    actionHintLabel.text = OMNIFILTER_EMPTY_TEXT_REPLY_LINE
                }
            }
            delaySlider.value = (rule.replyDelayMs / 100).coerceIn(0, 30)
            delayLabel.text = "${rule.replyDelayMs / 1000.0} s"
            delaySlider.isVisible = actionCombo.selectedIndex != 0
            val warnings = omnifilterRuleWarnings(rule)
            warningLabel.text = warnings.joinToString(" ")
            errorLabel.text = currentRuleError() ?: ""
        } finally {
            populating = false
        }
    }

    /** The selected rule's save error, or null when it may be saved. */
    private fun currentRuleError(): String? {
        val rule = currentRule() ?: return null
        // The owner field is the text the user typed (the model holds
        // the parsed UUID or null) — validate the text, not the model.
        return validateOmnifilterRule(ownerField.text, rule.types)
    }

    /** Writes the editor pane's fields back into the working document, then marks it dirty. */
    private fun applyEditorToRule() {
        if (populating) return
        val rule = currentRule() ?: return
        val types = sourceBoxes.filterValues { it.isSelected }.keys
        val owner = parseOwnerUuid(ownerField.text)
        val matchKind = { index: Int -> FieldMatchKind.entries[index] }
        val rebuilt = rule.copy(
            name = nameField.text,
            enabled = enabledBox.isSelected,
            sender = senderField.text,
            senderMatch = matchKind(senderMatchCombo.selectedIndex),
            senderCaseInsensitive = !senderAaBox.isSelected,
            content = contentField.text,
            contentMatch = matchKind(contentMatchCombo.selectedIndex),
            contentCaseInsensitive = !contentAaBox.isSelected,
            region = regionField.text,
            ownerId = owner,
            types = types,
            chatReplace = if (actionCombo.selectedIndex == 0) actionValueField.text else "",
            buttonReply = if (actionCombo.selectedIndex == 1) actionValueField.text else "",
            textBoxReply = if (actionCombo.selectedIndex == 2) actionValueField.text else "",
            replyDelayMs = if (actionCombo.selectedIndex == 0) 0 else omnifilterDelayMs(delaySlider.value / 10.0),
        )
        replaceCurrentRule(rebuilt)
        val warnings = omnifilterRuleWarnings(rebuilt)
        warningLabel.text = warnings.joinToString(" ")
        errorLabel.text = validateOmnifilterRule(ownerField.text, types) ?: ""
        delaySlider.isVisible = actionCombo.selectedIndex != 0
        actionHintLabel.text = when (actionCombo.selectedIndex) {
            0 -> OMNIFILTER_EMPTY_REPLACEMENT_LINE
            1 -> OMNIFILTER_BUTTON_REPLY_HINT
            else -> OMNIFILTER_EMPTY_TEXT_REPLY_LINE
        }
        markDirty()
    }

    private fun replaceCurrentRule(rebuilt: MessageRule) {
        val set = doc.selected()
        val rules = set.rules.toMutableList()
        if (selectedRuleIndex !in rules.indices) return
        rules[selectedRuleIndex] = rebuilt
        val newSet = OmnifilterRuleSet(set.name, rules)
        doc = doc.withRuleSet(newSet)
        val summary = omnifilterRuleSummary(rebuilt)
        if (selectedRuleIndex in 0 until ruleListModel.size()) {
            ruleListModel.set(selectedRuleIndex, summary)
        }
    }

    private fun renumberRules(rules: List<MessageRule>): List<MessageRule> =
        rules.mapIndexed { index, rule -> rule.copy(order = index) }

    private fun addRule() {
        val set = doc.selected()
        val rule = newOmnifilterRule(order = set.rules.size)
        val newSet = OmnifilterRuleSet(set.name, renumberRules(set.rules + rule))
        doc = doc.withRuleSet(newSet)
        refreshRuleList()
        // The editor opens on the new rule immediately (spec §2.1),
        // so an actionless rule is never saved by accident.
        selectRule(newSet.rules.size - 1)
        markDirty()
    }

    private fun deleteRule() {
        val rule = currentRule() ?: return
        val answer = JOptionPane.showConfirmDialog(
            this,
            "Delete rule '${rule.name.ifEmpty { "Untitled rule" }}'?",
            "Delete rule",
            JOptionPane.YES_NO_OPTION,
        )
        if (answer != JOptionPane.YES_OPTION) return
        val set = doc.selected()
        val rules = renumberRules(set.rules.filterIndexed { index, _ -> index != selectedRuleIndex })
        doc = doc.withRuleSet(OmnifilterRuleSet(set.name, rules))
        selectedRuleIndex = -1
        refreshRuleList()
        selectRule(if (rules.isNotEmpty()) 0 else -1)
        markDirty()
    }

    private fun moveRule(delta: Int) {
        val set = doc.selected()
        val from = selectedRuleIndex
        val to = from + delta
        if (from !in set.rules.indices || to !in set.rules.indices) return
        val rules = set.rules.toMutableList()
        val moved = rules.removeAt(from)
        rules.add(to, moved)
        doc = doc.withRuleSet(OmnifilterRuleSet(set.name, renumberRules(rules)))
        refreshRuleList()
        selectRule(to)
        markDirty()
    }

    private fun addRuleSet() {
        val name = JOptionPane.showInputDialog(this, "Rule set name:", "Add rule set", JOptionPane.PLAIN_MESSAGE)
            ?.trim().orEmpty()
        if (name.isEmpty()) return
        if (doc.ruleSets.any { it.name == name }) {
            JOptionPane.showMessageDialog(this, "A rule set named '$name' already exists.", "Add rule set", JOptionPane.WARNING_MESSAGE)
            return
        }
        doc = doc.withRuleSet(OmnifilterRuleSet(name, emptyList())).copy(selectedRuleSet = name)
        refreshSetCombo()
        selectedRuleIndex = -1
        refreshRuleList()
        selectRule(-1)
        markDirty()
    }

    private fun renameRuleSet() {
        val old = doc.selectedRuleSet
        val name = JOptionPane.showInputDialog(this, "Rename rule set '$old' to:", "Rename rule set", JOptionPane.PLAIN_MESSAGE)
            ?.trim().orEmpty()
        if (name.isEmpty() || name == old) return
        if (doc.ruleSets.any { it.name == name }) {
            JOptionPane.showMessageDialog(this, "A rule set named '$name' already exists.", "Rename rule set", JOptionPane.WARNING_MESSAGE)
            return
        }
        doc = renameOmnifilterRuleSet(doc, old, name)
        refreshSetCombo()
        refreshRuleList()
        markDirty()
    }

    private fun deleteRuleSet() {
        val name = doc.selectedRuleSet
        if (!canDeleteRuleSet(name)) {
            JOptionPane.showMessageDialog(this, "\"Default\" cannot be removed.", "Delete rule set", JOptionPane.WARNING_MESSAGE)
            return
        }
        val answer = JOptionPane.showConfirmDialog(
            this,
            "Delete rule set '$name'?",
            "Delete rule set",
            JOptionPane.YES_NO_OPTION,
        )
        if (answer != JOptionPane.YES_OPTION) return
        doc = deleteOmnifilterRuleSet(doc, name)
        refreshSetCombo()
        selectedRuleIndex = -1
        refreshRuleList()
        selectRule(-1)
        markDirty()
    }

    private fun importRuleSet() {
        val area = JTextArea(12, 60)
        val answer = JOptionPane.showConfirmDialog(
            this,
            JScrollPane(area),
            "Paste the Omnifilter notecard body ([Omnifilter] <name>)",
            JOptionPane.OK_CANCEL_OPTION,
        )
        if (answer != JOptionPane.OK_OPTION) return
        val body = area.text
        val parsed = OmnifilterNotecard.parse(body)
        if (parsed == null) {
            JOptionPane.showMessageDialog(this, "Not an Omnifilter notecard (bad header or version).", "Import", JOptionPane.WARNING_MESSAGE)
            return
        }
        // The import quirk is NOT reproduced (K-U65-6): the core
        // reads owner_id whenever it is present.
        when (val result = session.importOmnifilterRuleSet(parsed.name, body)) {
            is OmnifilterImportResult.Imported -> {
                doc = session.omnifilterSettings.value
                refreshSetCombo()
                refreshRuleList()
                selectRule(-1)
                markDirty()
            }
            is OmnifilterImportResult.Rejected -> {
                JOptionPane.showMessageDialog(this, result.reason, "Import", JOptionPane.WARNING_MESSAGE)
            }
        }
    }

    private fun exportRuleSet() {
        val name = doc.selectedRuleSet
        val body = session.exportOmnifilterRuleSet(name)
        if (body == null) {
            JOptionPane.showMessageDialog(this, "No rule set named '$name'.", "Export", JOptionPane.WARNING_MESSAGE)
            return
        }
        val area = JTextArea(body, 12, 60).apply { isEditable = false }
        JOptionPane.showMessageDialog(
            this,
            JScrollPane(area),
            "Notecard body for ${omnifilterNotecardName(name)} — copy into an inventory notecard of that name",
            JOptionPane.INFORMATION_MESSAGE,
        )
    }

    private fun refreshLog() {
        val entries = filterLogView(session.filterLog.value)
        logArea.text = entries.joinToString("\n") { formatFilterLogEntry(it) }
        logNoteLabel.text = if (session.state.value == ConnectionState.CONNECTED) {
            "${entries.size} row(s), newest last, at most 200. Dropped lines are logged here even though they never reach chat."
        } else {
            "No live session — the filter log is session-scoped and cleared on logout."
        }
    }

    /** Starts (or restarts) the 5 s dirty timer (spec §8). */
    private fun markDirty() {
        dirtyTimer.restart()
    }

    /**
     * Flushes the working document: the file is written and the
     * document pushed to the core — unless the selected rule is
     * invalid, in which case the dialog stays open on that rule
     * with the error line shown and nothing is pushed (spec §2.2).
     */
    private fun flush() {
        val error = currentRuleError()
        if (error != null) {
            errorLabel.text = error
            return
        }
        OmnifilterStore.saveSettings(doc, gridKey, username)
        session.updateOmnifilterSettings(doc)
    }

    override fun dispose() {
        dirtyTimer.stop()
        logTimer.stop()
        // Closing writes the file (spec §2.1/§8: on-close save).
        flush()
        super.dispose()
    }
}

/** Opens the Omnifilter editor floater (spec §1.1) — the bridge's FILTER button target. */
fun openOmnifilterEditor(owner: Frame, session: ViewerSession, gridKey: String, username: String) {
    SwingUtilities.invokeLater {
        OmnifilterEditorDialog(owner, session, gridKey, username).apply { isVisible = true }
    }
}
