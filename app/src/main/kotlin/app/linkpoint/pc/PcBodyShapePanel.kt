package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.VisualParam
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.KeyStroke
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * Dockable Body Shape Studio panel (`LpPanelCategory.AVATAR`, id `body_shape`).
 * Groups `VisualParams` shape sliders by [PcShapeCategory] with live text search,
 * paired [JSlider] + numeric [JSpinner] controls, Undo/Redo (`Ctrl+Z`/`Ctrl+Y`),
 * Compare with Original, Revert, Save (`Ctrl+S`), and Save As Copy.
 */
class PcBodyShapePanel(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val gateway: PcShapeSaveGateway = SessionShapeSaveGateway(session, gridKey, username),
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var draft: PcBodyShapeDraftState = PcBodyShapeDraftState.fromSession(session)
    private var syncing = false

    private val categoryCombo = JComboBox<String>().apply {
        addItem(PcStrings.desktop("All categories"))
        PcShapeCategory.entries.forEach { addItem(PcStrings.desktop(it.title)) }
    }
    private val searchField = JTextField(16)
    private val undoButton = JButton(PcStrings.desktop("Undo"))
    private val redoButton = JButton(PcStrings.desktop("Redo"))
    private val compareToggle = JToggleButton(PcStrings.desktop("Compare original"))
    private val revertButton = JButton(PcStrings.desktop("Revert"))
    private val saveButton = JButton(PcStrings.desktop("Save"))
    private val saveCopyButton = JButton(PcStrings.desktop("Save As Copy"))
    private val refreshButton = JButton(PcStrings.desktop("Reload from avatar"))
    private val statusLabel = JLabel(PcStrings.desktop("Adjust sliders or spinners; edits send live to your avatar appearance."))
    private val markerNoteLabel = PcTheme.styleSecondaryLabel(
        JLabel(
            PcStrings.desktop(
                "3D view shows avatar markers (not skinned meshes); shape edits still send live via OwnAppearance.",
            ),
        ),
    )

    private val slidersContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topPanel = JPanel(BorderLayout(4, 4))
        val filterRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        filterRow.add(JLabel(PcStrings.desktop("Category:")))
        filterRow.add(categoryCombo)
        filterRow.add(JLabel(PcStrings.desktop("Search:")))
        filterRow.add(searchField)
        filterRow.add(refreshButton)

        val actionRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        undoButton.toolTipText = PcStrings.desktop("Undo last shape change (Ctrl+Z)")
        redoButton.toolTipText = PcStrings.desktop("Redo shape change (Ctrl+Y)")
        saveButton.toolTipText = PcStrings.desktop("Save shape in place (Ctrl+S)")
        actionRow.add(undoButton)
        actionRow.add(redoButton)
        actionRow.add(compareToggle)
        actionRow.add(revertButton)
        actionRow.add(saveButton)
        actionRow.add(saveCopyButton)

        topPanel.add(filterRow, BorderLayout.NORTH)
        topPanel.add(actionRow, BorderLayout.CENTER)
        topPanel.add(markerNoteLabel, BorderLayout.SOUTH)
        add(topPanel, BorderLayout.NORTH)

        val scroll = JScrollPane(slidersContainer).apply {
            verticalScrollBar.unitIncrement = 16
        }
        add(scroll, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        wireEvents()
        bindShortcuts()
        rebuildSliders()
        syncToolbarState()
    }

    private fun selectedCategory(): PcShapeCategory? {
        val idx = categoryCombo.selectedIndex
        return if (idx <= 0) null else PcShapeCategory.entries.getOrNull(idx - 1)
    }

    private fun wireEvents() {
        categoryCombo.addActionListener { rebuildSliders() }
        searchField.onDocumentChange { rebuildSliders() }
        undoButton.addActionListener { performUndo() }
        redoButton.addActionListener { performRedo() }
        compareToggle.addActionListener {
            draft = draft.toggleCompare(compareToggle.isSelected)
            gateway.applyLiveWeights(draft.effectiveWeights)
            rebuildSliders()
            syncToolbarState()
            setStatus(
                if (draft.compareWithOriginal) {
                    PcStrings.desktop("Comparing against original shape.")
                } else {
                    PcStrings.desktop("Returned to edited draft.")
                },
            )
        }
        revertButton.addActionListener {
            draft = draft.revertAll()
            gateway.applyLiveWeights(draft.effectiveWeights)
            rebuildSliders()
            syncToolbarState()
            setStatus(PcStrings.desktop("Reverted all sliders to original shape."))
        }
        saveButton.addActionListener { performSaveInPlace() }
        saveCopyButton.addActionListener { performSaveAsCopy() }
        refreshButton.addActionListener { refresh() }
    }

    private fun bindShortcuts() {
        val im = getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        val am = actionMap
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, KeyEvent.CTRL_DOWN_MASK), "shape.undo")
        am.put("shape.undo", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = performUndo()
        })
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, KeyEvent.CTRL_DOWN_MASK), "shape.redo")
        am.put("shape.redo", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = performRedo()
        })
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_S, KeyEvent.CTRL_DOWN_MASK), "shape.save")
        am.put("shape.save", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = performSaveInPlace()
        })
    }

    private fun performUndo() {
        if (!draft.canUndo) return
        draft = draft.undo()
        gateway.applyLiveWeights(draft.effectiveWeights)
        rebuildSliders()
        syncToolbarState()
        setStatus(PcStrings.desktop("Undid last body shape change."))
    }

    private fun performRedo() {
        if (!draft.canRedo) return
        draft = draft.redo()
        gateway.applyLiveWeights(draft.effectiveWeights)
        rebuildSliders()
        syncToolbarState()
        setStatus(PcStrings.desktop("Redid body shape change."))
    }

    private fun performSaveInPlace() {
        val res = gateway.saveInPlace(draft.shapeName, draft.currentWeights)
        if (res.ok) {
            draft = draft.markSaved()
            syncToolbarState()
        }
        setStatus(res.message)
    }

    private fun performSaveAsCopy() {
        val copyName = JOptionPane.showInputDialog(
            this,
            PcStrings.desktop("Enter name for the new body shape copy:"),
            "${draft.shapeName} Copy",
        )?.trim() ?: return
        if (copyName.isEmpty()) return
        val res = gateway.saveAsCopy(copyName, draft.currentWeights)
        if (res.ok) {
            draft = draft.markSaved(copyName)
            syncToolbarState()
        }
        setStatus(res.message)
    }

    private fun rebuildSliders() {
        syncing = true
        try {
            slidersContainer.removeAll()
            val params = PcShapeCatalog.filter(selectedCategory(), searchField.text)
            if (params.isEmpty()) {
                slidersContainer.add(JLabel(PcStrings.desktop("No shape parameters match your filter.")))
            } else {
                for (param in params) {
                    slidersContainer.add(buildParamRow(param))
                }
            }
            slidersContainer.revalidate()
            slidersContainer.repaint()
        } finally {
            syncing = false
        }
    }

    private fun buildParamRow(param: VisualParam): JPanel {
        val row = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createEmptyBorder(2, 4, 2, 4)
            maximumSize = Dimension(Int.MAX_VALUE, 36)
        }
        val pct = PcShapeCatalog.weightToPercent(param, draft.weightFor(param))
        val nameLabel = JLabel(PcShapeCatalog.displayName(param)).apply {
            preferredSize = Dimension(170, 24)
            toolTipText = "ID ${param.id} (${param.minWeight}..${param.maxWeight})"
        }
        val slider = JSlider(0, 1000, (pct * 10.0).roundToInt().coerceIn(0, 1000)).apply {
            isEnabled = !draft.compareWithOriginal
        }
        val spinner = JSpinner(SpinnerNumberModel(pct.roundToInt(), 0, 100, 1)).apply {
            preferredSize = Dimension(68, 24)
            isEnabled = !draft.compareWithOriginal
        }
        val resetBtn = JButton(PcStrings.desktop("Reset")).apply {
            isEnabled = !draft.compareWithOriginal
            addActionListener {
                draft = draft.resetParam(param.id)
                gateway.applyLiveWeights(draft.effectiveWeights)
                rebuildSliders()
                syncToolbarState()
            }
        }

        slider.addChangeListener {
            if (syncing) return@addChangeListener
            val newPct = slider.value / 10.0
            syncing = true
            spinner.value = newPct.roundToInt().coerceIn(0, 100)
            syncing = false
            if (!slider.valueIsAdjusting) {
                val w = PcShapeCatalog.percentToWeight(param, newPct)
                draft = draft.withParam(param.id, w)
                gateway.applyLiveWeights(draft.effectiveWeights)
                syncToolbarState()
            }
        }

        spinner.addChangeListener {
            if (syncing) return@addChangeListener
            val newPct = (spinner.value as? Number)?.toDouble() ?: return@addChangeListener
            syncing = true
            slider.value = (newPct * 10.0).roundToInt().coerceIn(0, 1000)
            syncing = false
            val w = PcShapeCatalog.percentToWeight(param, newPct)
            draft = draft.withParam(param.id, w)
            gateway.applyLiveWeights(draft.effectiveWeights)
            syncToolbarState()
        }

        val c = GridBagConstraints().apply {
            insets = Insets(0, 4, 0, 4)
            fill = GridBagConstraints.HORIZONTAL
            gridy = 0
        }
        c.gridx = 0; c.weightx = 0.0; row.add(nameLabel, c)
        c.gridx = 1; c.weightx = 1.0; row.add(slider, c)
        c.gridx = 2; c.weightx = 0.0; row.add(spinner, c)
        c.gridx = 3; c.weightx = 0.0; row.add(resetBtn, c)
        return row
    }

    private fun syncToolbarState() {
        undoButton.isEnabled = draft.canUndo
        redoButton.isEnabled = draft.canRedo
        compareToggle.isSelected = draft.compareWithOriginal
        revertButton.isEnabled = draft.isDirty
        saveButton.isEnabled = draft.isDirty
    }

    private fun setStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    fun refresh() {
        SwingUtilities.invokeLater {
            draft = PcBodyShapeDraftState.fromSession(session, draft.shapeName)
            rebuildSliders()
            syncToolbarState()
            setStatus(PcStrings.desktop("Loaded current avatar shape weights."))
        }
    }
}
