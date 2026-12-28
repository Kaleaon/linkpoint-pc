package app.linkpoint.pc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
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
import javax.swing.JSpinner
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

/**
 * Compact host seam shared between [PcAutomationHubPanel], [PcQuickPrefsPanel],
 * and `PcCommandPaletteDialog` so every desktop surface reads the same routine
 * catalog, live status, Cancel, and Emergency Kill Switch state.
 */
interface PcQuickRoutinesStripHost {
    fun allRoutines(): List<QuickRoutine>
    fun currentStatus(): QuickRoutineStatus
    fun isKillSwitchEngaged(): Boolean
    fun startRoutine(routine: QuickRoutine): QuickRoutineStartResult
    fun cancelActiveRoutine()
    fun toggleKillSwitch()
    fun addStateListener(listener: () -> Unit)
    fun removeStateListener(listener: () -> Unit)
}

/**
 * Tabbed desktop Automation Hub replacing the standalone `MacroConsolePanel` mount:
 * 1. **Quick Routines** — one-click built-in and custom routines, live progress strip,
 *    Cancel & Emergency Kill Switch controls, and visual Routine Builder.
 * 2. **Automation Rules** — visual debounced trigger rules (`REGION_ENTER`, `PARCEL_ENTER`,
 *    `BATTERY_SAVER`, `APP_BACKGROUND`, `BATTERY_OR_THERMAL`) with teleport-loop guard.
 * 3. **Macro Console** — existing `/lua` script console preserved without regression.
 */
class PcAutomationHubPanel(
    private val runner: QuickRoutineRunner,
    private val policy: PcAutomationPolicyController,
    private val ruleEngine: AutomationRuleEngine,
    val macroConsole: MacroConsolePanel,
    private val scope: CoroutineScope,
    private val initialCustomRoutines: List<QuickRoutine>,
    private val initialRules: List<AutomationRule>,
    private val onSaveCustomRoutines: (List<QuickRoutine>) -> Unit,
    private val onSaveRules: (List<AutomationRule>) -> Unit,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()), PcQuickRoutinesStripHost {

    private val lock = Any()
    private var customRoutines: List<QuickRoutine> = initialCustomRoutines.toList()
    private var rules: List<AutomationRule> = initialRules.toList()
    private val stateListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val jobs = mutableListOf<Job>()

    val tabs = JTabbedPane()

    // Live progress & kill-switch bar
    private val killSwitchBannerLabel = JLabel("").apply {
        font = font.deriveFont(Font.BOLD)
        foreground = Color(0xB0, 0x00, 0x20)
        isVisible = false
    }
    private val statusLabel = JLabel(PcStrings.desktop("Ready — pick a Quick Routine to run.")).apply {
        font = font.deriveFont(Font.BOLD)
    }
    private val cancelRoutineButton = JButton(PcStrings.desktop("Cancel")).apply {
        isEnabled = false
    }
    private val killSwitchButton = JButton(PcStrings.desktop("Emergency Kill Switch")).apply {
        foreground = Color(0xB0, 0x00, 0x20)
        toolTipText = PcStrings.desktop("Immediately halt any running routine and block automatic rules until cleared.")
    }
    private val newRoutineButton = JButton(PcStrings.desktop("New Routine"))
    private val routinesCardsContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    // Rules tab widgets
    private val rulesListModel = DefaultListModel<AutomationRule>()
    private val rulesList = JList(rulesListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val ruleToggleButton = JButton(PcStrings.desktop("Enable / Disable"))
    private val ruleNewButton = JButton(PcStrings.desktop("New Rule"))
    private val ruleEditButton = JButton(PcStrings.desktop("Edit Rule"))
    private val ruleDeleteButton = JButton(PcStrings.desktop("Delete Rule"))
    private val ruleEventsArea = JTextArea(5, 50).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        text = PcStrings.desktop("No automatic rule events yet.")
    }

    init {
        val routinesTab = buildQuickRoutinesTab()
        val rulesTab = buildAutomationRulesTab()

        tabs.addTab(PcStrings.desktop("Quick Routines"), routinesTab)
        tabs.addTab(PcStrings.desktop("Automation Rules"), rulesTab)
        tabs.addTab(PcStrings.desktop("Macro Console"), macroConsole)
        add(tabs, BorderLayout.CENTER)

        cancelRoutineButton.addActionListener { cancelActiveRoutine() }
        killSwitchButton.addActionListener { toggleKillSwitch() }
        newRoutineButton.addActionListener { openRoutineEditor(null) }

        ruleNewButton.addActionListener { openRuleEditor(null) }
        ruleEditButton.addActionListener {
            val selected = rulesList.selectedValue ?: return@addActionListener
            openRuleEditor(selected)
        }
        ruleDeleteButton.addActionListener {
            val selected = rulesList.selectedValue ?: return@addActionListener
            deleteRule(selected.id)
        }
        ruleToggleButton.addActionListener {
            val selected = rulesList.selectedValue ?: return@addActionListener
            toggleRuleEnabled(selected.id)
        }
        rulesList.addListSelectionListener { updateRuleButtons() }

        jobs += scope.launch {
            runner.status.collect {
                SwingUtilities.invokeLater {
                    refreshStatusBar()
                    notifyStateListeners()
                }
            }
        }
        jobs += scope.launch {
            policy.killSwitchEngaged.collect {
                SwingUtilities.invokeLater {
                    refreshStatusBar()
                    rebuildRoutineCards()
                    notifyStateListeners()
                }
            }
        }
        jobs += scope.launch {
            ruleEngine.events.collect { event ->
                val line = when (event) {
                    is AutomationRuleEvent.Fired ->
                        "[FIRED] ${event.rule.name} -> ${event.routine.name}: ${event.reason}"
                    is AutomationRuleEvent.Blocked ->
                        "[BLOCKED] ${event.rule.name}: ${event.reason}"
                }
                SwingUtilities.invokeLater {
                    if (ruleEventsArea.text == PcStrings.desktop("No automatic rule events yet.")) {
                        ruleEventsArea.text = line
                    } else {
                        ruleEventsArea.append("\n$line")
                    }
                    ruleEventsArea.caretPosition = ruleEventsArea.document.length
                }
            }
        }

        rebuildRoutineCards()
        rebuildRulesList()
        refreshStatusBar()
    }

    fun stop() {
        for (job in jobs) job.cancel()
        jobs.clear()
    }

    override fun allRoutines(): List<QuickRoutine> = synchronized(lock) {
        BuiltInRoutines.ALL + customRoutines
    }

    fun currentCustomRoutines(): List<QuickRoutine> = synchronized(lock) { customRoutines }

    fun currentRules(): List<AutomationRule> = synchronized(lock) { rules }

    override fun currentStatus(): QuickRoutineStatus = runner.status.value

    override fun isKillSwitchEngaged(): Boolean = policy.killSwitchEngaged.value

    override fun startRoutine(routine: QuickRoutine): QuickRoutineStartResult {
        val result = runner.startWithResult(routine, scope)
        when (result) {
            QuickRoutineStartResult.STARTED ->
                onStatus(PcStrings.desktopFmt("Running routine: {0}", routine.name))
            QuickRoutineStartResult.ALREADY_RUNNING ->
                onStatus(PcStrings.desktop("Another routine is already running. Cancel it first."))
            QuickRoutineStartResult.BLOCKED_BY_KILL_SWITCH ->
                onStatus(PcStrings.desktop("Emergency Kill Switch is engaged — clear it before running routines."))
        }
        return result
    }

    override fun cancelActiveRoutine() {
        runner.stop()
        onStatus(PcStrings.desktop("Active routine cancelled."))
    }

    override fun toggleKillSwitch() {
        if (policy.killSwitchEngaged.value) {
            policy.clearKillSwitch()
            onStatus(PcStrings.desktop("Emergency Kill Switch cleared."))
        } else {
            policy.engageKillSwitch()
            runner.onKillSwitchTriggered()
            ruleEngine.onKillSwitchTriggered()
            onStatus(PcStrings.desktop("Emergency Kill Switch engaged — all routines and rules halted."))
        }
    }

    override fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    override fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    fun saveCustomRoutine(routine: QuickRoutine) {
        val sanitized = AutomationStorageCodec.sanitizeRoutine(routine) ?: return
        synchronized(lock) {
            customRoutines = customRoutines.filterNot { it.id == sanitized.id } + sanitized
        }
        onSaveCustomRoutines(currentCustomRoutines())
        SwingUtilities.invokeLater {
            rebuildRoutineCards()
            notifyStateListeners()
        }
        onStatus(PcStrings.desktopFmt("Saved routine: {0}", sanitized.name))
    }

    fun deleteCustomRoutine(routineId: String) {
        synchronized(lock) {
            customRoutines = customRoutines.filterNot { it.id == routineId }
        }
        onSaveCustomRoutines(currentCustomRoutines())
        SwingUtilities.invokeLater {
            rebuildRoutineCards()
            notifyStateListeners()
        }
        onStatus(PcStrings.desktop("Custom routine deleted."))
    }

    fun saveRule(rule: AutomationRule) {
        val clean = rule.sanitized()
        synchronized(lock) {
            rules = rules.filterNot { it.id == clean.id } + clean
        }
        if (!clean.enabled) {
            ruleEngine.cancelRule(clean.id)
        }
        onSaveRules(currentRules())
        SwingUtilities.invokeLater { rebuildRulesList() }
        onStatus(PcStrings.desktopFmt("Saved automation rule: {0}", clean.name))
    }

    fun deleteRule(ruleId: String) {
        ruleEngine.cancelRule(ruleId)
        synchronized(lock) {
            rules = rules.filterNot { it.id == ruleId }
        }
        onSaveRules(currentRules())
        SwingUtilities.invokeLater { rebuildRulesList() }
        onStatus(PcStrings.desktop("Automation rule deleted."))
    }

    fun toggleRuleEnabled(ruleId: String) {
        val updated = synchronized(lock) {
            rules = rules.map { r ->
                if (r.id == ruleId) r.copy(enabled = !r.enabled) else r
            }
            rules.firstOrNull { it.id == ruleId }
        }
        if (updated != null && !updated.enabled) {
            ruleEngine.cancelRule(updated.id)
        }
        onSaveRules(currentRules())
        SwingUtilities.invokeLater { rebuildRulesList() }
    }

    private fun buildQuickRoutinesTab(): JPanel {
        val root = JPanel(BorderLayout(0, 8))
        root.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        val topStack = JPanel()
        topStack.layout = BoxLayout(topStack, BoxLayout.Y_AXIS)

        val killBannerRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        killBannerRow.add(killSwitchBannerLabel)
        topStack.add(killBannerRow)

        val progressBar = JPanel(BorderLayout(8, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PcTheme.colors.ink2),
                BorderFactory.createEmptyBorder(6, 8, 6, 8),
            )
            add(statusLabel, BorderLayout.CENTER)
            val controls = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(cancelRoutineButton)
                add(killSwitchButton)
                add(newRoutineButton)
            }
            add(controls, BorderLayout.EAST)
        }
        topStack.add(progressBar)
        root.add(topStack, BorderLayout.NORTH)
        root.add(JScrollPane(routinesCardsContainer), BorderLayout.CENTER)
        return root
    }

    private fun buildAutomationRulesTab(): JPanel {
        val root = JPanel(BorderLayout(0, 8))
        root.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        val header = JPanel(BorderLayout(6, 4))
        header.add(
            JLabel(PcStrings.desktop("Automatic Rules (debounced & loop-guarded)")).apply {
                font = font.deriveFont(Font.BOLD, 13f)
            },
            BorderLayout.NORTH,
        )
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(ruleNewButton)
            add(ruleEditButton)
            add(ruleToggleButton)
            add(ruleDeleteButton)
        }
        header.add(buttons, BorderLayout.SOUTH)
        root.add(header, BorderLayout.NORTH)

        rulesList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? AutomationRule)?.let { rule ->
                    val stateTag = if (rule.enabled) "[ON]" else "[OFF]"
                    val routineName = allRoutines().firstOrNull { it.id == rule.routineId }?.name ?: rule.routineId
                    val matchPart = if (rule.matchValue.isNotBlank()) " (${rule.matchValue})" else ""
                    val debSec = rule.debounceMs / 1000L
                    val coolSec = rule.cooldownMs / 1000L
                    text = "$stateTag ${rule.name} — ${rule.triggerType.name}$matchPart -> $routineName (debounce ${debSec}s, cooldown ${coolSec}s)"
                }
                return c
            }
        }
        root.add(JScrollPane(rulesList), BorderLayout.CENTER)

        val logPanel = JPanel(BorderLayout(0, 4))
        logPanel.add(JLabel(PcStrings.desktop("Recent rule activity:")), BorderLayout.NORTH)
        logPanel.add(JScrollPane(ruleEventsArea), BorderLayout.CENTER)
        root.add(logPanel, BorderLayout.SOUTH)
        return root
    }

    private fun rebuildRoutineCards() {
        routinesCardsContainer.removeAll()
        val killed = policy.killSwitchEngaged.value
        val routines = allRoutines()
        for (routine in routines) {
            val card = JPanel(BorderLayout(8, 4)).apply {
                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createEmptyBorder(3, 0, 3, 0),
                    BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(PcTheme.colors.ink2),
                        BorderFactory.createEmptyBorder(8, 10, 8, 10),
                    ),
                )
                maximumSize = Dimension(Int.MAX_VALUE, 96)
            }
            val textCol = JPanel()
            textCol.layout = BoxLayout(textCol, BoxLayout.Y_AXIS)
            val badge = if (routine.isBuiltIn) PcStrings.desktop("Built-in") else PcStrings.desktop("Custom")
            val titleLabel = JLabel("${routine.name}  [$badge]").apply {
                font = font.deriveFont(Font.BOLD, 13f)
            }
            val summaryLabel = PcTheme.styleSecondaryLabel(
                JLabel("${routine.summary} (${routine.steps.size} steps)"),
            )
            textCol.add(titleLabel)
            textCol.add(summaryLabel)
            card.add(textCol, BorderLayout.CENTER)

            val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
            val runBtn = JButton(PcStrings.desktop("Run")).apply {
                isEnabled = !killed && !runner.isRunning
                addActionListener { startRoutine(routine) }
            }
            actions.add(runBtn)
            if (!routine.isBuiltIn) {
                val editBtn = JButton(PcStrings.desktop("Edit")).apply {
                    addActionListener { openRoutineEditor(routine) }
                }
                val delBtn = JButton(PcStrings.desktop("Delete")).apply {
                    addActionListener { deleteCustomRoutine(routine.id) }
                }
                actions.add(editBtn)
                actions.add(delBtn)
            }
            card.add(actions, BorderLayout.EAST)
            routinesCardsContainer.add(card)
        }
        routinesCardsContainer.add(Box.createVerticalGlue())
        routinesCardsContainer.revalidate()
        routinesCardsContainer.repaint()
    }

    private fun rebuildRulesList() {
        val selectedId = rulesList.selectedValue?.id
        rulesListModel.clear()
        for (rule in currentRules()) {
            rulesListModel.addElement(rule)
        }
        if (selectedId != null) {
            val idx = (0 until rulesListModel.size()).firstOrNull { rulesListModel.getElementAt(it).id == selectedId }
            if (idx != null) rulesList.selectedIndex = idx
        }
        updateRuleButtons()
    }

    private fun updateRuleButtons() {
        val hasSelection = rulesList.selectedValue != null
        ruleEditButton.isEnabled = hasSelection
        ruleToggleButton.isEnabled = hasSelection
        ruleDeleteButton.isEnabled = hasSelection
    }

    private fun refreshStatusBar() {
        val killed = policy.killSwitchEngaged.value
        killSwitchBannerLabel.text = PcStrings.desktop("EMERGENCY KILL SWITCH ENGAGED — routines and automatic rules are halted.")
        killSwitchBannerLabel.isVisible = killed
        killSwitchButton.text = if (killed) {
            PcStrings.desktop("Clear Kill Switch")
        } else {
            PcStrings.desktop("Emergency Kill Switch")
        }

        val st = runner.status.value
        when (st) {
            is QuickRoutineStatus.Idle -> {
                statusLabel.text = PcStrings.desktop("Ready — pick a Quick Routine to run.")
                cancelRoutineButton.isEnabled = false
            }
            is QuickRoutineStatus.Running -> {
                statusLabel.text = PcStrings.desktopFmt(
                    "Running {0} — Step {1}/{2}: {3}",
                    st.routineName,
                    st.stepIndex,
                    st.totalSteps,
                    st.stepLabel,
                )
                cancelRoutineButton.isEnabled = true
            }
            is QuickRoutineStatus.Completed -> {
                statusLabel.text = PcStrings.desktopFmt("Completed: {0}", st.summary)
                cancelRoutineButton.isEnabled = false
            }
            is QuickRoutineStatus.Cancelled -> {
                statusLabel.text = PcStrings.desktopFmt("Cancelled {0}: {1}", st.routineName, st.reason)
                cancelRoutineButton.isEnabled = false
            }
            is QuickRoutineStatus.Failed -> {
                statusLabel.text = PcStrings.desktopFmt("Failed at {0}: {1}", st.failedStepLabel, st.errorMessage)
                cancelRoutineButton.isEnabled = false
            }
        }
        rebuildRoutineCards()
    }

    private fun openRoutineEditor(existing: QuickRoutine?) {
        val owner = SwingUtilities.getWindowAncestor(this) as? Frame
        val dialog = JDialog(
            owner,
            if (existing == null) PcStrings.desktop("New Quick Routine") else PcStrings.desktop("Edit Quick Routine"),
            true,
        )
        val content = JPanel(BorderLayout(8, 8))
        content.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        val nameField = JTextField(existing?.name ?: "", 24)
        val summaryField = JTextField(existing?.summary ?: "", 30)
        val form = JPanel(GridLayout(2, 2, 6, 6)).apply {
            add(JLabel(PcStrings.desktop("Routine name:")))
            add(nameField)
            add(JLabel(PcStrings.desktop("Summary:")))
            add(summaryField)
        }
        content.add(form, BorderLayout.NORTH)

        val stepsModel = DefaultListModel<QuickRoutineStep>()
        existing?.steps?.forEach { stepsModel.addElement(it) }
        val stepsList = JList(stepsModel).apply {
            visibleRowCount = 6
            cellRenderer = object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(
                    list: JList<*>,
                    value: Any?,
                    index: Int,
                    isSelected: Boolean,
                    cellHasFocus: Boolean,
                ): Component {
                    val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                    (value as? QuickRoutineStep)?.let { step ->
                        text = "${index + 1}. ${step.label} (${step.toolName})"
                    }
                    return c
                }
            }
        }

        val addStepPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 4))
        addStepPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("Add Routine Step"))
        for (kind in AutomationStepKind.entries) {
            val supported = PcAutomationStepSupport.isSupported(kind)
            val btn = JButton(PcStrings.desktop(PcAutomationStepSupport.displayLabel(kind))).apply {
                isEnabled = supported
                if (!supported) {
                    toolTipText = PcStrings.desktop(
                        PcAutomationStepSupport.unsupportedReason(kind) ?: "Unavailable on Linkpoint PC.",
                    )
                }
                addActionListener {
                    promptStepForKind(dialog, kind)?.let { step ->
                        stepsModel.addElement(step)
                    }
                }
            }
            addStepPanel.add(btn)
        }

        val removeStepBtn = JButton(PcStrings.desktop("Remove Selected Step")).apply {
            addActionListener {
                val idx = stepsList.selectedIndex
                if (idx >= 0) stepsModel.removeElementAt(idx)
            }
        }

        val center = JPanel(BorderLayout(6, 6))
        center.add(addStepPanel, BorderLayout.NORTH)
        center.add(JScrollPane(stepsList), BorderLayout.CENTER)
        center.add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(removeStepBtn) }, BorderLayout.SOUTH)
        content.add(center, BorderLayout.CENTER)

        val saveBtn = JButton(PcStrings.desktop("Save Routine")).apply {
            addActionListener {
                val name = nameField.text.trim()
                val steps = (0 until stepsModel.size()).map { stepsModel.getElementAt(it) }
                if (name.isEmpty() || steps.isEmpty()) {
                    JOptionPane.showMessageDialog(
                        dialog,
                        PcStrings.desktop("Enter a routine name and add at least one step."),
                        PcStrings.desktop("Incomplete Routine"),
                        JOptionPane.WARNING_MESSAGE,
                    )
                    return@addActionListener
                }
                val routine = QuickRoutine(
                    id = existing?.id ?: "custom_${System.currentTimeMillis()}",
                    name = name,
                    summary = summaryField.text.trim().ifBlank { AutomationStepBuilders.summarizeSteps(steps) },
                    icon = existing?.icon ?: QuickRoutineIcon.AUTO_AWESOME,
                    steps = steps,
                    isBuiltIn = false,
                )
                saveCustomRoutine(routine)
                dialog.dispose()
            }
        }
        val cancelBtn = JButton(PcStrings.desktop("Cancel")).apply {
            addActionListener { dialog.dispose() }
        }
        content.add(
            JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(cancelBtn)
                add(saveBtn)
            },
            BorderLayout.SOUTH,
        )

        dialog.contentPane = content
        dialog.preferredSize = Dimension(620, 440)
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }

    private fun promptStepForKind(parent: Component, kind: AutomationStepKind): QuickRoutineStep? = when (kind) {
        AutomationStepKind.STOP_MOVEMENT -> AutomationStepBuilders.stopMovementStep()
        AutomationStepKind.PRESENCE -> {
            val choices = arrayOf("online", "away", "busy")
            val picked = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Choose presence status:"),
                PcStrings.desktop("Set Presence"),
                JOptionPane.QUESTION_MESSAGE,
                null,
                choices,
                choices[0],
            ) as? String ?: return null
            AutomationStepBuilders.presenceStep(picked)
        }
        AutomationStepKind.CAMERA -> {
            val choices = arrayOf("behind", "front", "side", "overhead", "reset")
            val picked = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Choose camera preset:"),
                PcStrings.desktop("Camera Preset"),
                JOptionPane.QUESTION_MESSAGE,
                null,
                choices,
                choices[0],
            ) as? String ?: return null
            AutomationStepBuilders.cameraStep(picked)
        }
        AutomationStepKind.GRAPHICS -> {
            val choices = arrayOf("low", "medium", "high")
            val picked = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Choose graphics preset:"),
                PcStrings.desktop("Graphics & Draw Distance"),
                JOptionPane.QUESTION_MESSAGE,
                null,
                choices,
                choices[1],
            ) as? String ?: return null
            val draw = when (picked) {
                "low" -> 64
                "high" -> 256
                else -> 128
            }
            AutomationStepBuilders.graphicsStep(graphicsPreset = picked, drawDistanceMeters = draw)
        }
        AutomationStepKind.OUTFIT -> {
            val query = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Outfit folder name or search text:"),
                PcStrings.desktop("Wear Outfit"),
                JOptionPane.QUESTION_MESSAGE,
            )?.trim() ?: return null
            if (query.isEmpty()) null else AutomationStepBuilders.outfitStep(query)
        }
        AutomationStepKind.AO_SET -> {
            val setName = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Animation Override set name:"),
                PcStrings.desktop("Select AO Set"),
                JOptionPane.QUESTION_MESSAGE,
            )?.trim() ?: return null
            if (setName.isEmpty()) null else AutomationStepBuilders.aoSetStep(setName)
        }
        AutomationStepKind.LANDMARK -> {
            val dest = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Landmark name, region SLurl, or 'home':"),
                PcStrings.desktop("Teleport / Landmark"),
                JOptionPane.QUESTION_MESSAGE,
            )?.trim() ?: return null
            when {
                dest.isEmpty() -> null
                dest.equals("home", ignoreCase = true) -> AutomationStepBuilders.teleportHomeStep()
                else -> AutomationStepBuilders.landmarkStep(dest)
            }
        }
        AutomationStepKind.AVATAR_POSE -> {
            val pose = JOptionPane.showInputDialog(
                parent,
                PcStrings.desktop("Pose animation name or 'reset':"),
                PcStrings.desktop("Avatar Pose"),
                JOptionPane.QUESTION_MESSAGE,
            )?.trim() ?: return null
            if (pose.isEmpty()) null else AutomationStepBuilders.avatarPoseStep(pose)
        }
        AutomationStepKind.EEP_ENVIRONMENT,
        AutomationStepKind.WEATHER,
        AutomationStepKind.CINEMATIC_LOOK,
        -> null
    }

    private fun openRuleEditor(existing: AutomationRule?) {
        val owner = SwingUtilities.getWindowAncestor(this) as? Frame
        val dialog = JDialog(
            owner,
            if (existing == null) PcStrings.desktop("New Automation Rule") else PcStrings.desktop("Edit Automation Rule"),
            true,
        )
        val content = JPanel(BorderLayout(8, 8))
        content.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        val routines = allRoutines()
        val nameField = JTextField(existing?.name ?: "", 24)
        val triggerBox = JComboBox(
            arrayOf(
                AutomationTriggerType.REGION_ENTER,
                AutomationTriggerType.PARCEL_ENTER,
                AutomationTriggerType.BATTERY_SAVER,
                AutomationTriggerType.BATTERY_OR_THERMAL,
                AutomationTriggerType.APP_BACKGROUND,
            ),
        ).apply {
            selectedItem = existing?.triggerType ?: AutomationTriggerType.REGION_ENTER
        }
        val matchField = JTextField(existing?.matchValue ?: "", 24)
        val routineBox = JComboBox(routines.toTypedArray()).apply {
            renderer = object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(
                    list: JList<*>,
                    value: Any?,
                    index: Int,
                    isSelected: Boolean,
                    cellHasFocus: Boolean,
                ): Component {
                    val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                    (value as? QuickRoutine)?.let { r -> text = r.name }
                    return c
                }
            }
            val currentIdx = routines.indexOfFirst { it.id == existing?.routineId }
            if (currentIdx >= 0) selectedIndex = currentIdx
        }
        val debounceSpinner = JSpinner(
            SpinnerNumberModel(
                ((existing?.debounceMs ?: AutomationTriggerType.DEFAULT_LOCATION_DEBOUNCE_MS) / 1000L).toInt().coerceIn(0, 120),
                0,
                120,
                1,
            ),
        )
        val cooldownSpinner = JSpinner(
            SpinnerNumberModel(
                ((existing?.cooldownMs ?: AutomationTriggerType.DEFAULT_COOLDOWN_MS) / 1000L).toInt().coerceIn(5, 3600),
                5,
                3600,
                5,
            ),
        )
        val enabledBox = JCheckBox(PcStrings.desktop("Enabled"), existing?.enabled ?: true)

        fun syncMatchState() {
            val trigger = triggerBox.selectedItem as? AutomationTriggerType ?: AutomationTriggerType.REGION_ENTER
            matchField.isEnabled = trigger.requiresLocationMatch
        }
        triggerBox.addActionListener { syncMatchState() }
        syncMatchState()

        val form = JPanel(GridLayout(7, 2, 6, 6)).apply {
            add(JLabel(PcStrings.desktop("Rule name:")))
            add(nameField)
            add(JLabel(PcStrings.desktop("Trigger:")))
            add(triggerBox)
            add(JLabel(PcStrings.desktop("Region / Parcel match:")))
            add(matchField)
            add(JLabel(PcStrings.desktop("Target routine:")))
            add(routineBox)
            add(JLabel(PcStrings.desktop("Debounce (seconds):")))
            add(debounceSpinner)
            add(JLabel(PcStrings.desktop("Cooldown (seconds):")))
            add(cooldownSpinner)
            add(JLabel(""))
            add(enabledBox)
        }
        content.add(form, BorderLayout.CENTER)

        val saveBtn = JButton(PcStrings.desktop("Save Rule")).apply {
            addActionListener {
                val ruleName = nameField.text.trim()
                val trigger = triggerBox.selectedItem as? AutomationTriggerType ?: AutomationTriggerType.REGION_ENTER
                val routine = routineBox.selectedItem as? QuickRoutine
                if (ruleName.isEmpty() || routine == null) {
                    JOptionPane.showMessageDialog(
                        dialog,
                        PcStrings.desktop("Enter a rule name and choose a target routine."),
                        PcStrings.desktop("Incomplete Rule"),
                        JOptionPane.WARNING_MESSAGE,
                    )
                    return@addActionListener
                }
                if (!AutomationStepBuilders.isRoutineSafeForTrigger(routine, trigger)) {
                    JOptionPane.showMessageDialog(
                        dialog,
                        PcStrings.desktop("Teleport routines cannot be bound to REGION_ENTER or PARCEL_ENTER rules (teleport-loop guard)."),
                        PcStrings.desktop("Rule Blocked by Safety Guard"),
                        JOptionPane.WARNING_MESSAGE,
                    )
                    return@addActionListener
                }
                val rule = AutomationRule(
                    id = existing?.id ?: "rule_${System.currentTimeMillis()}",
                    name = ruleName,
                    routineId = routine.id,
                    triggerType = trigger,
                    matchValue = if (trigger.requiresLocationMatch) matchField.text.trim() else "",
                    enabled = enabledBox.isSelected,
                    debounceMs = ((debounceSpinner.value as? Number)?.toLong() ?: 3L) * 1000L,
                    cooldownMs = ((cooldownSpinner.value as? Number)?.toLong() ?: 60L) * 1000L,
                )
                saveRule(rule)
                dialog.dispose()
            }
        }
        val cancelBtn = JButton(PcStrings.desktop("Cancel")).apply {
            addActionListener { dialog.dispose() }
        }
        content.add(
            JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                add(cancelBtn)
                add(saveBtn)
            },
            BorderLayout.SOUTH,
        )

        dialog.contentPane = content
        dialog.pack()
        dialog.setLocationRelativeTo(owner)
        dialog.isVisible = true
    }

    private fun notifyStateListeners() {
        for (l in stateListeners) l()
    }
}
