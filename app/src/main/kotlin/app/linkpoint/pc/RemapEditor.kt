package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.DefaultCellEditor
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.table.DefaultTableModel

/**
 * U-74 Accessibility pack — the keyboard remap editor (mirror cycle 43,
 * spec §4.2–§4.4, CONTROLLER · MAPPING · 02 in bridge form).
 *
 * The bridge has no CONTROLLER view, so the ACCESSIBILITY pill's
 * navigation row opens this dialog: the Avatar-mode keyboard table
 * (one row per [RemapAction]), the hold↔toggle column, and the
 * conflict banner. It is LIVE as an editor: Save writes the
 * `keyboard` + `hold_toggle` sections to the controller mappings file
 * (diffs only); the EFFECT is gated on the movement path landing
 * (the bridge has no keyboard movement yet — see `AccessibilityRemap.kt`).
 *
 * Capture flow (spec §4.2/§4.4): click a row's Key cell → the row
 * enters capture → press a key → the [keyEventToVirtualKeyName] name
 * is recorded → conflict check → apply. Escape cancels capture; the
 * row keeps its old binding. A binding to nothing unbinds the action
 * (the row shows "Unbound", never blank). A conflict shows the banner
 * naming both actions with Swap / Replace / Cancel — never a silent
 * steal. The push-to-talk warning line shows whenever PTT shares a key
 * with a movement action (§4.4c). No CmdLine conflict list exists
 * (K-U74-7). The dialog is modal; the dispatcher is removed on close.
 */
class RemapEditorDialog(
    owner: Window?,
    initial: KeyboardRemap,
    private val onSave: (KeyboardRemap) -> Unit,
) : JDialog(owner, "Keyboard remapping — Avatar mode", ModalityType.APPLICATION_MODAL) {

    private var remap: KeyboardRemap = initial
    private var capturingLabel: String? = null
    private var pendingConflict: Pair<String, String>? = null

    private val model = object : DefaultTableModel(arrayOf("Action", "Key", "Hold / Toggle"), 0) {
        override fun isCellEditable(row: Int, column: Int): Boolean {
            if (column != 2) return false
            val action = REMAP_AVATAR_ACTIONS.getOrNull(row) ?: return false
            return action.toggleable
        }
    }
    private val table = JTable(model)
    private val bannerPanel = JPanel(FlowLayout(FlowLayout.LEFT))
    private val bannerLabel = JLabel()
    private val captureLabel = JLabel(PcStrings.desktop("Select a row and press Enter, Space, Rebind selected, or click a Key cell. Escape cancels."))
    private val captureLiveRegion = PcLiveRegion(captureLabel)
    private val pttWarningLabel = JLabel()

    private val dispatcher = java.awt.KeyEventDispatcher { event ->
        val label = capturingLabel ?: return@KeyEventDispatcher false
        if (event.id != KeyEvent.KEY_PRESSED) return@KeyEventDispatcher false
        if (event.keyCode == KeyEvent.VK_ESCAPE) {
            stopCapture()
            return@KeyEventDispatcher true
        }
        val name = keyEventToVirtualKeyName(event.keyCode, event.keyLocation) ?: return@KeyEventDispatcher true
        attemptRebind(label, name)
        true
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        layout = BorderLayout()

        val holdEditor = JComboBox(arrayOf("Hold", "Toggle"))
        table.getColumnModel().getColumn(2).cellEditor = DefaultCellEditor(holdEditor)
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val row = table.rowAtPoint(e.point)
                val col = table.columnAtPoint(e.point)
                if (row < 0 || col != 1) return
                startCapture(REMAP_AVATAR_ACTIONS[row].label)
            }
        })
        PcAccessibleControls.bindTableRowAction(
            table = table,
            actionKey = "remap-rebind-selected-row",
            includeSpace = true,
        ) { row ->
            val action = REMAP_AVATAR_ACTIONS.getOrNull(row) ?: return@bindTableRowAction
            startCapture(action.label)
        }
        model.addTableModelListener { e ->
            if (e.column != 2 || e.firstRow < 0) return@addTableModelListener
            val action = REMAP_AVATAR_ACTIONS.getOrNull(e.firstRow) ?: return@addTableModelListener
            val value = model.getValueAt(e.firstRow, 2) as? String ?: return@addTableModelListener
            remap = remap.withMode(action.label, if (value == "Toggle") RemapHoldMode.TOGGLE else RemapHoldMode.HOLD)
            refreshPttWarning()
        }
        add(JScrollPane(table), BorderLayout.CENTER)

        val swapButton = JButton(PcStrings.desktop("Swap")).apply {
            addActionListener { resolvePending(RemapConflictResolution.SWAP) }
        }
        val replaceButton = JButton(PcStrings.desktop("Replace")).apply {
            addActionListener { resolvePending(RemapConflictResolution.REPLACE) }
        }
        val cancelButton = JButton(PcStrings.base("chrome.cancel_radial")).apply {
            addActionListener { resolvePending(RemapConflictResolution.CANCEL) }
        }
        bannerPanel.add(bannerLabel)
        bannerPanel.add(swapButton)
        bannerPanel.add(replaceButton)
        bannerPanel.add(cancelButton)
        bannerPanel.isVisible = false

        val bottom = JPanel(BorderLayout())
        val statusPanel = JPanel(FlowLayout(FlowLayout.LEFT))
        statusPanel.add(captureLabel)
        statusPanel.add(pttWarningLabel)
        bottom.add(statusPanel, BorderLayout.NORTH)
        bottom.add(bannerPanel, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val rebindButton = PcAccessibleControls.accessibleActionButton(
            text = PcStrings.desktop("Rebind selected"),
            accessibleDescription = "Start keybind capture for the selected action row",
        ) {
            val row = table.selectedRow
            if (row < 0) {
                val msg = "Select an action row first, then press Enter, Space, or Rebind selected."
                captureLabel.text = msg
                captureLiveRegion.announce(msg, assertive = false)
                return@accessibleActionButton
            }
            val action = REMAP_AVATAR_ACTIONS.getOrNull(row) ?: return@accessibleActionButton
            startCapture(action.label)
        }
        val unbindButton = JButton(PcStrings.desktop("Unbind selected")).apply {
            addActionListener {
                val row = table.selectedRow
                if (row < 0) return@addActionListener
                remap = remap.withBinding(REMAP_AVATAR_ACTIONS[row].label, null)
                refreshTable()
            }
        }
        val resetButton = JButton(PcStrings.desktop("Reset to defaults")).apply {
            addActionListener {
                remap = KeyboardRemap.DEFAULT
                refreshTable()
                refreshPttWarning()
            }
        }
        val saveButton = JButton(PcStrings.base("common.save")).apply {
            addActionListener {
                stopCapture()
                onSave(remap)
                dispose()
            }
        }
        val closeButton = JButton(PcStrings.base("chrome.cancel_radial")).apply {
            addActionListener {
                stopCapture()
                dispose()
            }
        }
        buttons.add(rebindButton)
        buttons.add(unbindButton)
        buttons.add(resetButton)
        buttons.add(saveButton)
        buttons.add(closeButton)
        bottom.add(buttons, BorderLayout.SOUTH)
        add(bottom, BorderLayout.SOUTH)

        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) = stopCapture()
        })

        refreshTable()
        refreshPttWarning()
        val scaleMult = PcUiFontScale.currentScale.multiplier
        table.rowHeight = kotlin.math.max(table.rowHeight, (table.font.size2D * 1.4f).toInt())
        setSize((680 * scaleMult).toInt(), (480 * scaleMult).toInt())
        PcUiFontScale.clampWindowToScreen(this)
        setLocationRelativeTo(owner)
    }

    private fun refreshTable() {
        model.rowCount = 0
        for (action in REMAP_AVATAR_ACTIONS) {
            val key = remap.keyFor(action.label) ?: REMAP_UNBOUND_LABEL
            val mode = if (!action.toggleable) "Hold only"
                else if (remap.modeFor(action.label) == RemapHoldMode.TOGGLE) "Toggle" else "Hold"
            model.addRow(arrayOf<Any>(action.label, key, mode))
        }
    }

    private fun refreshPttWarning() {
        pttWarningLabel.text = remap.pushToTalkWarning() ?: ""
    }

    private fun startCapture(label: String) {
        pendingConflict = null
        bannerPanel.isVisible = false
        capturingLabel = label
        val prompt = "Press a key for $label — Esc cancels."
        captureLabel.text = prompt
        captureLiveRegion.announce(prompt, assertive = false)
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
    }

    private fun stopCapture() {
        if (capturingLabel != null) {
            capturingLabel = null
            captureLabel.text = "Select a row and press Enter, Space, Rebind selected, or click a Key cell. Escape cancels."
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher)
        }
    }

    private fun attemptRebind(label: String, key: String) {
        val other = remap.conflictingAction(key, label)
        stopCapture()
        if (other == null) {
            remap = remap.applyRebind(label, key, RemapConflictResolution.REPLACE)
            refreshTable()
            refreshPttWarning()
            return
        }
        pendingConflict = label to key
        bannerLabel.text = "“$key” is already bound to $other. Swap, Replace (unbinds $other), or Cancel:"
        bannerPanel.isVisible = true
        pack()
    }

    private fun resolvePending(resolution: RemapConflictResolution) {
        val (label, key) = pendingConflict ?: return
        pendingConflict = null
        bannerPanel.isVisible = false
        remap = remap.applyRebind(label, key, resolution)
        refreshTable()
        refreshPttWarning()
        pack()
    }
}
