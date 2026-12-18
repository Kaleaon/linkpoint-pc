package app.linkpoint.pc

import app.linkpoint.core.input.GameControlButton
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer as SwingTimer
import javax.swing.UIManager

/**
 * The visual gamepad mapping diagram — the Windows bridge mirror of
 * Android's `ControllerMappingDiagram.kt` (Compose Canvas + clickable
 * buttons, mirror cycle 123, Android remote main `738b1860`).
 *
 * WINDOWS TRANSLATION: Compose Canvas becomes a Swing [JPanel] with
 * custom painting for the controller body (rounded shell, D-pad cross,
 * face-button rings, stick wells, shoulder bars) and REAL [JButton]s
 * for the 16 physical controls — real buttons are keyboard-focusable
 * and expose accessible names, which a painted hit-zone could not.
 * Preset chips are real buttons; the rebind dialog is a modal
 * [JDialog] with an action list (click-to-pick) plus hardware
 * capture: while it is open, pressing a controller button
 * re-targets the dialog to that button (mirror cycle 126, §5 —
 * the [captureSource] Main.kt wires to the mapper session's
 * live state, fed from the [GameControlBridge] poll loop).
 *
 * COLOURS: every colour comes from [UIManager] (the active Look &
 * Feel / layout pack) — no hardcoded hex, no `Color(...)` literals
 * anywhere in this file (the Android test's no-hardcoded-hex rule,
 * carried over). The pressed highlight is the Look & Feel's list
 * selection background.
 *
 * Headless-safe: constructing the panels never creates a top-level
 * window — the rebind dialog is built only on a button click — so
 * the checks in [PcGamepadMappingDiagramChecks] run headless.
 */

/** Diagram geometry: where each physical control sits on the 560×300 panel. */
object PcGamepadDiagramLayout {
    const val PANEL_WIDTH: Int = 560
    const val PANEL_HEIGHT: Int = 300

    fun buttonBounds(id: PcGamepadButtonId): Rectangle = when (id) {
        PcGamepadButtonId.Trigger(PcTriggerSide.LEFT) -> Rectangle(48, 8, 72, 26)
        PcGamepadButtonId.Canonical(GameControlButton.LEFT_SHOULDER) -> Rectangle(128, 8, 72, 26)
        PcGamepadButtonId.Canonical(GameControlButton.RIGHT_SHOULDER) -> Rectangle(360, 8, 72, 26)
        PcGamepadButtonId.Trigger(PcTriggerSide.RIGHT) -> Rectangle(440, 8, 72, 26)
        PcGamepadButtonId.Canonical(GameControlButton.DPAD_UP) -> Rectangle(96, 108, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.DPAD_DOWN) -> Rectangle(96, 184, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.DPAD_LEFT) -> Rectangle(52, 146, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.DPAD_RIGHT) -> Rectangle(140, 146, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.NORTH) -> Rectangle(418, 108, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.WEST) -> Rectangle(374, 146, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.EAST) -> Rectangle(462, 146, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.SOUTH) -> Rectangle(418, 184, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.SELECT) -> Rectangle(228, 146, 52, 28)
        PcGamepadButtonId.Canonical(GameControlButton.START) -> Rectangle(280, 146, 52, 28)
        PcGamepadButtonId.Canonical(GameControlButton.LEFT_STICK) -> Rectangle(178, 208, 44, 44)
        PcGamepadButtonId.Canonical(GameControlButton.RIGHT_STICK) -> Rectangle(338, 208, 44, 44)
        else -> Rectangle(0, 0, 44, 44)
    }
}

private fun uiColor(key: String, fallbackKey: String): java.awt.Color =
    UIManager.getColor(key) ?: UIManager.getColor(fallbackKey) ?: java.awt.Color.LIGHT_GRAY

/**
 * The painted controller body + the 16 control buttons. Call
 * [applyConfig] when the mapping changes and [applyLiveState] on
 * each poll tick while the mapper is active.
 */
class PcGamepadDiagramPanel(
    initialConfig: PcGamepadMappingConfig = PcGamepadMappingConfig.DEFAULT,
    private val onSelectButton: (PcGamepadButtonId) -> Unit = {},
) : JPanel(null) {
    var config: PcGamepadMappingConfig = initialConfig
        private set

    var liveState: PcGamepadLiveState = PcGamepadLiveState()
        private set

    /** The 16 control buttons, in catalog order. */
    val controlButtons: List<JButton>

    init {
        preferredSize = Dimension(PcGamepadDiagramLayout.PANEL_WIDTH, PcGamepadDiagramLayout.PANEL_HEIGHT)
        border = BorderFactory.createEmptyBorder()
        val buttons = ArrayList<JButton>()
        for (spec in PcGamepadButtonCatalog.ALL_BUTTONS) {
            val button = JButton()
            button.bounds = PcGamepadDiagramLayout.buttonBounds(spec.id)
            button.font = button.font.deriveFont(11f)
            button.isFocusPainted = true
            button.addActionListener { onSelectButton(spec.id) }
            buttons.add(button)
            add(button)
        }
        controlButtons = buttons
        refreshButtons()
    }

    fun applyConfig(newConfig: PcGamepadMappingConfig) {
        config = newConfig
        refreshButtons()
    }

    fun applyLiveState(state: PcGamepadLiveState) {
        liveState = state
        refreshButtons()
    }

    private fun refreshButtons() {
        val pressedBackground = UIManager.getColor("List.selectionBackground")
        for ((index, spec) in PcGamepadButtonCatalog.ALL_BUTTONS.withIndex()) {
            val button = controlButtons[index]
            val action = config.actionForGamepadButton(spec.id)
            val shortLabel = PcControllerMappingLabels.shortActionLabel(action)
            button.text = "<html><center><b>${spec.shortGlyph}</b><br>${shortLabel}</center></html>"
            val name = "${spec.fullName} — ${action?.label ?: "Unbound"}"
            button.accessibleContext.accessibleName = name
            button.toolTipText = "${spec.fullName}: ${action?.label ?: "Unbound"} (${spec.secondLifeHint})"
            if (spec.id in liveState.pressedButtons && pressedBackground != null) {
                button.background = pressedBackground
                button.isOpaque = true
            } else {
                button.background = UIManager.getColor("Button.background")
            }
        }
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val body = uiColor("Button.background", "Panel.background")
        val edge = uiColor("Label.foreground", "Button.foreground")
        val well = uiColor("Button.shadow", "Panel.background")
        // Controller shell.
        g2.color = body
        g2.fillRoundRect(16, 40, 528, 244, 48, 48)
        g2.color = edge
        g2.drawRoundRect(16, 40, 528, 244, 48, 48)
        // Shoulder bars.
        g2.color = well
        g2.fillRoundRect(44, 36, 164, 14, 7, 7)
        g2.fillRoundRect(352, 36, 164, 14, 7, 7)
        // D-pad cross well.
        g2.color = well
        g2.fillRoundRect(88, 100, 60, 136, 8, 8)
        g2.fillRoundRect(44, 138, 148, 60, 8, 8)
        // Face-button ring well.
        g2.color = well
        g2.fillOval(366, 100, 148, 148)
        // Stick wells.
        g2.fillOval(170, 200, 60, 60)
        g2.fillOval(330, 200, 60, 60)
        // Centre pill.
        g2.fillRoundRect(220, 138, 120, 44, 22, 22)
        g2.dispose()
    }
}

/**
 * The full mapping section for the Settings tab: preset chips +
 * preset status, the diagram, the left-stick mode toggle, restore.
 * Owns a [PcGamepadMappingConfig] and reports every change through
 * [onConfigChanged] (the follow-up wiring persists it per account).
 * The rebind dialog opens on a diagram-button click; it is
 * click-to-pick, and while it is open a controller press captured
 * through [captureSource] re-targets it to the pressed button
 * (mirror cycle 126, §5) — never while the world is active, which
 * the mapper-active gate already guarantees.
 */
class PcGamepadMappingPanel(
    initialConfig: PcGamepadMappingConfig = PcGamepadMappingConfig.DEFAULT,
) : JPanel(BorderLayout()) {
    var config: PcGamepadMappingConfig = initialConfig
        private set

    /** Called with the new config on every preset / rebind / restore / mode change. */
    var onConfigChanged: ((PcGamepadMappingConfig) -> Unit)? = null

    /**
     * The live pressed button while a rebind dialog is open, or null
     * when nothing is pressed (mirror cycle 126, §5). Main.kt wires
     * it to the mapper session's `liveState.lastButton` — the poll
     * loop's feed — so a controller press re-targets the open
     * dialog; null (the default) leaves the dialog click-to-pick
     * only. Read on the event thread by a 100 ms timer while the
     * dialog is open, never by the poll loop itself.
     */
    var captureSource: (() -> PcGamepadButtonId?)? = null

    val diagramPanel: PcGamepadDiagramPanel
    val presetChips: List<JButton>
    val restoreButton: JButton
    val modeRadios: List<JRadioButton>
    val presetStatusLabel: JLabel
    val liveStatusLabel: JLabel

    init {
        // ---- Preset row ----
        val presetRow = JPanel(FlowLayout(FlowLayout.LEFT))
        presetRow.add(JLabel(PcStrings.desktop("Preset:")))
        val chips = ArrayList<JButton>()
        for (preset in PcGamepadPreset.entries) {
            val chip = JButton(preset.label)
            chip.toolTipText = preset.summary
            chip.accessibleContext.accessibleName = "Apply preset ${preset.label}: ${preset.summary}"
            chip.addActionListener { applyPreset(preset) }
            chips.add(chip)
            presetRow.add(chip)
        }
        presetChips = chips
        presetStatusLabel = JLabel()
        presetRow.add(presetStatusLabel)
        restoreButton = JButton(PcStrings.desktop("Restore defaults"))
        restoreButton.toolTipText = PcStrings.desktop("Restore the SL Standard preset and the Twin-Stick left-stick mode")
        restoreButton.accessibleContext.accessibleName = "Restore defaults: SL Standard preset"
        restoreButton.addActionListener { restoreDefaults() }
        presetRow.add(restoreButton)
        add(presetRow, BorderLayout.NORTH)

        // ---- Diagram ----
        diagramPanel = PcGamepadDiagramPanel(initialConfig) { id -> showRebindDialog(id) }
        add(diagramPanel, BorderLayout.CENTER)

        // ---- Left-stick mode + live status ----
        val bottomRow = JPanel(FlowLayout(FlowLayout.LEFT))
        bottomRow.add(JLabel(PcStrings.desktop("Left stick:")))
        val group = ButtonGroup()
        val radios = ArrayList<JRadioButton>()
        for (mode in PcLeftStickMode.entries) {
            val radio = JRadioButton("${mode.label} — ${mode.summary}")
            radio.accessibleContext.accessibleName = "Left stick mode ${mode.label}: ${mode.summary}"
            radio.addActionListener { setLeftStickMode(mode) }
            group.add(radio)
            radios.add(radio)
            bottomRow.add(radio)
        }
        modeRadios = radios
        liveStatusLabel = JLabel(PcStrings.desktop("No controller input"))
        bottomRow.add(liveStatusLabel)
        add(bottomRow, BorderLayout.SOUTH)

        refreshAll()
    }

    fun applyPreset(preset: PcGamepadPreset) {
        updateConfig(config.withGamepadPreset(preset))
    }

    fun restoreDefaults() {
        updateConfig(PcGamepadMappingConfig.DEFAULT)
    }

    fun setLeftStickMode(mode: PcLeftStickMode) {
        if (mode == config.leftStickMode) return
        updateConfig(config.copy(leftStickMode = mode))
    }

    /** Feed mapper live state (from [PcGamepadMapperSession]) — highlights pressed buttons. */
    fun setLiveState(state: PcGamepadLiveState) {
        diagramPanel.applyLiveState(state)
        liveStatusLabel.text = when (val last = state.lastButton) {
            null -> "No controller input"
            else -> {
                val spec = PcGamepadButtonCatalog.byId(last)
                val action = config.actionForGamepadButton(last)
                "Pressed: ${spec?.fullName ?: last.displayLabel} — ${action?.label ?: "Unbound"}"
            }
        }
    }

    private fun updateConfig(newConfig: PcGamepadMappingConfig) {
        config = newConfig
        refreshAll()
        onConfigChanged?.invoke(newConfig)
    }

    private fun refreshAll() {
        diagramPanel.applyConfig(config)
        presetStatusLabel.text = config.matchingGamepadPreset()?.label ?: "Custom"
        for ((index, mode) in PcLeftStickMode.entries.withIndex()) {
            modeRadios[index].isSelected = config.leftStickMode == mode
        }
    }

    /** Modal rebind dialog: pick the action for [buttonId], or unbind it. Built lazily on click. */
    private fun showRebindDialog(buttonId: PcGamepadButtonId) {
        // The dialog only ever targets a diagram button (the 16
        // catalog controls); GUIDE/HOME has no diagram button and
        // can never open — or re-target — this dialog.
        var targetButton = buttonId
        var targetSpec = PcGamepadButtonCatalog.byId(buttonId) ?: return
        val entries = ArrayList<String>()
        entries.add("Unbound")
        for (action in PcWorldAction.entries) {
            entries.add("${action.label} (${action.category.label})")
        }
        val list = JList(entries.toTypedArray())
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.visibleRowCount = 12
        val owner = SwingUtilities.getWindowAncestor(this)
        val dialog = JDialog(owner, "Rebind ${targetSpec.fullName}", java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        fun selectTargetAction() {
            val current = config.actionForGamepadButton(targetButton)
            list.selectedIndex = if (current == null) 0 else PcWorldAction.entries.indexOf(current) + 1
        }
        selectTargetAction()
        dialog.contentPane.add(JScrollPane(list), BorderLayout.CENTER)
        val note = JLabel("Press a controller button to pick it, or choose an action for ${targetSpec.fullName} below.")
        dialog.contentPane.add(note, BorderLayout.NORTH)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val bindButton = JButton(PcStrings.desktop("Bind"))
        bindButton.addActionListener {
            val picked = list.selectedIndex
            val action = if (picked <= 0) null else PcWorldAction.entries[picked - 1]
            updateConfig(config.withGamepadButtonMapped(targetButton, action))
            dialog.dispose()
        }
        val unbindButton = JButton(PcStrings.shell("settings_controller_mapping_dia_unbind"))
        unbindButton.toolTipText = "Clear the binding on ${targetSpec.fullName}"
        unbindButton.accessibleContext.accessibleName = "Unbind ${targetSpec.fullName}"
        unbindButton.addActionListener {
            updateConfig(config.withGamepadButtonMapped(targetButton, null))
            dialog.dispose()
        }
        val cancelButton = JButton(PcStrings.base("chrome.cancel_radial"))
        cancelButton.addActionListener { dialog.dispose() }
        buttons.add(bindButton)
        buttons.add(unbindButton)
        buttons.add(cancelButton)
        dialog.contentPane.add(buttons, BorderLayout.SOUTH)
        // Hardware capture (mirror cycle 126, §5 — mirroring the
        // keyboard capture in PcWorldInputController): while the
        // dialog is open, a controller press re-targets it to the
        // pressed button — the dialog follows the hardware, it never
        // binds on press alone (Bind / Unbind still confirm). The
        // timer stops when the dialog closes; with no capture source
        // the dialog stays click-to-pick only.
        val captureTimer = SwingTimer(100) {
            val captured = captureSource?.invoke() ?: return@SwingTimer
            val resolved = resolveCaptureTarget(targetButton, captured)
            if (resolved == targetButton) return@SwingTimer
            val resolvedSpec = PcGamepadButtonCatalog.byId(resolved) ?: return@SwingTimer
            targetButton = resolved
            targetSpec = resolvedSpec
            dialog.title = "Rebind ${targetSpec.fullName}"
            note.text = "Press a controller button to pick it, or choose an action for ${targetSpec.fullName} below."
            unbindButton.toolTipText = "Clear the binding on ${targetSpec.fullName}"
            unbindButton.accessibleContext.accessibleName = "Unbind ${targetSpec.fullName}"
            selectTargetAction()
        }
        dialog.addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosed(e: java.awt.event.WindowEvent) {
                captureTimer.stop()
            }
        })
        captureTimer.start()
        dialog.pack()
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
    }
}

/**
 * The rebind dialog's pending pick (mirror cycle 126, §5): a freshly
 * captured controller button re-targets the dialog to that button;
 * no capture (null) or the button already targeted leaves the
 * current target standing — the dialog never re-targets on a stale
 * press, and it never binds on press alone. Pure; covered by
 * --selftest.
 */
fun resolveCaptureTarget(current: PcGamepadButtonId, captured: PcGamepadButtonId?): PcGamepadButtonId =
    if (captured != null && captured != current) captured else current

/** Headless structural checks for the diagram panel (the Android diagram-source test, as runtime checks). */
object PcGamepadMappingDiagramChecks {
    fun runAll(panel: PcGamepadMappingPanel = PcGamepadMappingPanel()): List<PcGamepadMappingChecks.Check> {
        val out = ArrayList<PcGamepadMappingChecks.Check>()
        fun check(name: String, ok: Boolean, detail: String = "") = out.add(PcGamepadMappingChecks.Check(name, ok, detail))

        // V-123-D1 — all 16 controls are real, focusable buttons with names.
        run {
            val buttons = panel.diagramPanel.controlButtons
            val ok = buttons.size == 16 &&
                buttons.all { it.isFocusable && it.text.isNotBlank() } &&
                buttons.all { it.accessibleContext.accessibleName?.isNotBlank() == true } &&
                buttons.map { it.bounds }.distinct().size == 16
            check("gamepad diagram: all 16 physical controls are real focusable buttons with distinct positions and accessible names", ok)
        }

        // V-123-D2 — preset chips + restore are present.
        run {
            val ok = panel.presetChips.size == PcGamepadPreset.entries.size &&
                panel.presetChips.all { it.text.isNotBlank() } &&
                panel.restoreButton.text.isNotBlank()
            check("gamepad diagram: preset chips for every preset plus a Restore defaults button are present", ok)
        }

        // V-123-D3 — chips apply presets and restore returns to DEFAULT.
        run {
            panel.applyPreset(PcGamepadPreset.SL_CAMERA_ORBIT)
            val orbitOk = panel.config.matchingGamepadPreset() == PcGamepadPreset.SL_CAMERA_ORBIT &&
                panel.presetStatusLabel.text == PcGamepadPreset.SL_CAMERA_ORBIT.label &&
                panel.config.leftStickMode == PcLeftStickMode.SL_TURN
            panel.restoreDefaults()
            val restoreOk = panel.config == PcGamepadMappingConfig.DEFAULT &&
                panel.presetStatusLabel.text == PcGamepadPreset.SL_STANDARD.label
            check("gamepad diagram: preset chips apply presets (orbit shows SL_CAMERA_ORBIT + SL_TURN) and Restore returns to SL_STANDARD defaults", orbitOk && restoreOk)
        }

        // V-123-D4 — left-stick mode radios track the config.
        run {
            panel.setLeftStickMode(PcLeftStickMode.SL_TURN)
            val turnOk = panel.modeRadios[PcLeftStickMode.entries.indexOf(PcLeftStickMode.SL_TURN)].isSelected &&
                panel.config.leftStickMode == PcLeftStickMode.SL_TURN
            panel.setLeftStickMode(PcLeftStickMode.SL_STRAFE)
            val strafeOk = panel.modeRadios[PcLeftStickMode.entries.indexOf(PcLeftStickMode.SL_STRAFE)].isSelected
            check("gamepad diagram: left-stick mode radios track the config (SL_TURN then SL_STRAFE)", turnOk && strafeOk)
        }

        // V-123-D5 — live state highlights the pressed button and names it.
        run {
            val frame = XInputFrame(0, 0, 0, 0, 0, 0, XInputButtons.A)
            panel.setLiveState(xinputFrameToLiveState(frame))
            val aButton = panel.diagramPanel.controlButtons[PcGamepadButtonCatalog.ALL_BUTTONS.indexOfFirst { it.id == PcGamepadButtonId.Canonical(GameControlButton.SOUTH) }]
            val pressedBackground = UIManager.getColor("List.selectionBackground")
            val highlightOk = pressedBackground == null || aButton.background == pressedBackground
            val labelOk = panel.liveStatusLabel.text.startsWith("Pressed:") &&
                panel.liveStatusLabel.text.contains("A / Cross")
            panel.setLiveState(PcGamepadLiveState())
            val clearedOk = panel.liveStatusLabel.text == "No controller input"
            check("gamepad diagram: live state highlights the pressed button (Pad A) and names it in the status line", highlightOk && labelOk && clearedOk)
        }

        return out
    }
}
