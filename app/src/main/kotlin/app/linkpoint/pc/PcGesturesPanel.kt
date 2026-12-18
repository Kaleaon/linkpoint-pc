package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.Gesture
import app.linkpoint.core.scene.GestureStep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Frame
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JSplitPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

/**
 * Dockable Gestures Manager panel (`LpPanelCategory.AVATAR`, id `gestures`),
 * also routed from `PcMoreScreen.GESTURES`. Auto-fetches the Gestures system
 * folder (`assetType == 21`), separates Active and Inactive inventory gestures,
 * and opens [PcGestureEditorDialog] for creating or editing multi-step gestures.
 */
class PcGesturesPanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val gridKey: String,
    private val username: String,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var activeIds: MutableSet<Uuid> = PcGestureStore.loadActiveIds(gridKey, username).toMutableSet()
    private val activeModel = DefaultListModel<String>()
    private val inactiveModel = DefaultListModel<String>()
    private val activeList = JList(activeModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val inactiveList = JList(inactiveModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private var activeEntries: List<PcGestureItemEntry> = emptyList()
    private var inactiveEntries: List<PcGestureItemEntry> = emptyList()

    private val searchField = JTextField(16)
    private val refreshButton = JButton(PcStrings.desktop("Fetch gestures"))
    private val playButton = JButton(PcStrings.desktop("Play"))
    private val activateButton = JButton(PcStrings.desktop("Activate"))
    private val deactivateButton = JButton(PcStrings.desktop("Deactivate"))
    private val newButton = JButton(PcStrings.desktop("New Gesture"))
    private val editButton = JButton(PcStrings.desktop("Edit"))
    private val statusLabel = JLabel(PcStrings.desktop("Browse, play, activate, or author multi-step gestures."))

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        topBar.add(JLabel(PcStrings.desktop("Search:")))
        topBar.add(searchField)
        topBar.add(refreshButton)
        add(topBar, BorderLayout.NORTH)

        val activePane = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Active Gestures"))
            add(JScrollPane(activeList), BorderLayout.CENTER)
        }
        val inactivePane = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Inventory Gestures"))
            add(JScrollPane(inactiveList), BorderLayout.CENTER)
        }
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, activePane, inactivePane).apply {
            resizeWeight = 0.5
        }
        add(split, BorderLayout.CENTER)

        val bottom = JPanel(BorderLayout(4, 4))
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        actions.add(playButton)
        actions.add(activateButton)
        actions.add(deactivateButton)
        actions.add(newButton)
        actions.add(editButton)
        bottom.add(actions, BorderLayout.NORTH)
        bottom.add(statusLabel, BorderLayout.SOUTH)
        add(bottom, BorderLayout.SOUTH)

        wireEvents()
        refresh(fetchFromGrid = true)
    }

    private fun selectedEntry(): PcGestureItemEntry? {
        val ai = activeList.selectedIndex
        if (ai >= 0) return activeEntries.getOrNull(ai)
        val ii = inactiveList.selectedIndex
        if (ii >= 0) return inactiveEntries.getOrNull(ii)
        return null
    }

    private fun wireEvents() {
        searchField.onDocumentChange { rebuildLists() }
        activeList.addListSelectionListener {
            if (!it.valueIsAdjusting && activeList.selectedIndex >= 0) {
                inactiveList.clearSelection()
            }
            syncButtons()
        }
        inactiveList.addListSelectionListener {
            if (!it.valueIsAdjusting && inactiveList.selectedIndex >= 0) {
                activeList.clearSelection()
            }
            syncButtons()
        }
        refreshButton.addActionListener { refresh(fetchFromGrid = true) }
        playButton.addActionListener {
            val entry = selectedEntry() ?: return@addActionListener
            val ok = session.playGesture(entry.itemId) || (entry.assetId != null && session.playGestureAsset(entry.assetId))
            setStatus(
                if (ok) "Playing gesture '${entry.name}'."
                else "Could not play '${entry.name}' (gesture asset not fetched yet).",
            )
        }
        activateButton.addActionListener {
            val entry = selectedEntry() ?: return@addActionListener
            activeIds.add(entry.itemId)
            PcGestureStore.saveActiveIds(gridKey, username, activeIds)
            rebuildLists()
            setStatus("Activated gesture '${entry.name}'.")
        }
        deactivateButton.addActionListener {
            val entry = selectedEntry() ?: return@addActionListener
            activeIds.remove(entry.itemId)
            PcGestureStore.saveActiveIds(gridKey, username, activeIds)
            rebuildLists()
            setStatus("Deactivated gesture '${entry.name}'.")
        }
        newButton.addActionListener { openEditor(existing = null, initialGesture = null) }
        editButton.addActionListener {
            val entry = selectedEntry() ?: return@addActionListener
            openEditor(existing = entry, initialGesture = null)
        }
    }

    private fun openEditor(existing: PcGestureItemEntry?, initialGesture: Gesture?) {
        val owner = SwingUtilities.getWindowAncestor(this) as? Frame
        val dialog = PcGestureEditorDialog(
            owner = owner,
            initialName = existing?.name ?: "New Gesture",
            initialGesture = initialGesture ?: Gesture(
                triggerKey = 0,
                triggerKeyMask = 0L,
                trigger = existing?.trigger ?: "/wave",
                replaceWith = "",
                steps = listOf(GestureStep.Chat("Hello!")),
            ),
        )
        dialog.isVisible = true
        val saved = dialog.savedResult ?: return
        val (gestureName, gesture) = saved
        val wrote = PcGestureStore.saveDraft(gridKey, username, gestureName, gesture)
        if (existing != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { session.updateInventoryItem(existing.itemId, name = gestureName) }
                refresh(fetchFromGrid = false)
            }
        } else {
            val folderId = PcGestureListLogic.gesturesFolderId(session.inventory.value)
                ?: session.inventory.value.rootId
            if (folderId != null) {
                session.createInventoryItem(
                    folderId = folderId,
                    name = gestureName,
                    description = gesture.trigger,
                    assetType = PcGestureCodec.GESTURE_ASSET_TYPE,
                    invType = PcGestureCodec.GESTURE_INV_TYPE,
                )
            }
            refresh(fetchFromGrid = false)
        }
        setStatus(
            if (wrote) "Saved gesture '$gestureName' (${gesture.steps.size} steps)."
            else "Gesture '$gestureName' validated but local draft save failed.",
        )
    }

    private fun rebuildLists() {
        val invItems = PcGestureListLogic.inventoryGestures(session.inventory.value).map { item ->
            PcGestureItemEntry(
                itemId = item.id,
                assetId = item.assetId,
                name = item.name,
                trigger = item.description,
                active = item.id in activeIds,
            )
        }
        val (active, inactive) = PcGestureListLogic.partition(invItems, activeIds, searchField.text)
        activeEntries = active
        inactiveEntries = inactive

        activeModel.clear()
        active.forEach { e ->
            val trig = if (e.trigger.isNotBlank()) " [${e.trigger}]" else ""
            activeModel.addElement("${e.name}$trig")
        }
        inactiveModel.clear()
        inactive.forEach { e ->
            val trig = if (e.trigger.isNotBlank()) " [${e.trigger}]" else ""
            inactiveModel.addElement("${e.name}$trig")
        }
        syncButtons()
    }

    private fun syncButtons() {
        val sel = selectedEntry()
        playButton.isEnabled = sel != null
        editButton.isEnabled = sel != null
        activateButton.isEnabled = sel != null && !sel.active
        deactivateButton.isEnabled = sel != null && sel.active
    }

    private fun setStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    fun refresh(fetchFromGrid: Boolean = false) {
        if (fetchFromGrid) {
            val folderId = PcGestureListLogic.gesturesFolderId(session.inventory.value)
            if (folderId != null) {
                scope.launch(Dispatchers.IO) {
                    runCatching { session.fetchInventoryFolder(folderId) }
                    SwingUtilities.invokeLater { rebuildLists() }
                }
            }
        }
        SwingUtilities.invokeLater { rebuildLists() }
    }
}

/**
 * Modal multi-step Gesture Editor dialog for editing trigger, replacement,
 * trigger key, and ordered Animation / Sound / Chat / Wait steps.
 */
class PcGestureEditorDialog(
    owner: Frame?,
    initialName: String,
    initialGesture: Gesture,
) : JDialog(owner, PcStrings.desktop("Gesture Editor"), true) {

    var savedResult: Pair<String, Gesture>? = null
        private set

    private val nameField = JTextField(initialName, 22)
    private val triggerField = JTextField(initialGesture.trigger, 16)
    private val replaceField = JTextField(initialGesture.replaceWith, 16)
    private val keySpinner = JSpinner(SpinnerNumberModel(initialGesture.triggerKey.coerceIn(0, 255), 0, 255, 1))

    private val steps = ArrayList<GestureStep>(initialGesture.steps)
    private val stepListModel = DefaultListModel<String>()
    private val stepList = JList(stepListModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }

    init {
        layout = BorderLayout(8, 8)
        val header = JPanel(GridBagLayout()).apply {
            border = BorderFactory.createEmptyBorder(8, 8, 4, 8)
        }
        val c = GridBagConstraints().apply {
            insets = Insets(2, 4, 2, 4)
            fill = GridBagConstraints.HORIZONTAL
        }
        c.gridx = 0; c.gridy = 0; c.weightx = 0.0; header.add(JLabel(PcStrings.desktop("Name:")), c)
        c.gridx = 1; c.weightx = 1.0; header.add(nameField, c)
        c.gridx = 0; c.gridy = 1; c.weightx = 0.0; header.add(JLabel(PcStrings.desktop("Trigger:")), c)
        c.gridx = 1; c.weightx = 1.0; header.add(triggerField, c)
        c.gridx = 0; c.gridy = 2; c.weightx = 0.0; header.add(JLabel(PcStrings.desktop("Replace with:")), c)
        c.gridx = 1; c.weightx = 1.0; header.add(replaceField, c)
        c.gridx = 0; c.gridy = 3; c.weightx = 0.0; header.add(JLabel(PcStrings.desktop("Key code:")), c)
        c.gridx = 1; c.weightx = 0.0; header.add(keySpinner, c)
        add(header, BorderLayout.NORTH)

        val center = JPanel(BorderLayout(4, 4)).apply {
            border = BorderFactory.createTitledBorder(PcStrings.desktop("Gesture Steps"))
        }
        center.add(JScrollPane(stepList), BorderLayout.CENTER)

        val stepButtons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val addAnimBtn = JButton(PcStrings.desktop("+ Animation"))
        val addSoundBtn = JButton(PcStrings.desktop("+ Sound"))
        val addChatBtn = JButton(PcStrings.desktop("+ Chat"))
        val addWaitBtn = JButton(PcStrings.desktop("+ Wait"))
        val moveUpBtn = JButton(PcStrings.desktop("Up"))
        val moveDownBtn = JButton(PcStrings.desktop("Down"))
        val removeBtn = JButton(PcStrings.desktop("Remove"))
        stepButtons.add(addAnimBtn)
        stepButtons.add(addSoundBtn)
        stepButtons.add(addChatBtn)
        stepButtons.add(addWaitBtn)
        stepButtons.add(moveUpBtn)
        stepButtons.add(moveDownBtn)
        stepButtons.add(removeBtn)
        center.add(stepButtons, BorderLayout.SOUTH)
        add(center, BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 6))
        val cancelBtn = JButton(PcStrings.desktop("Cancel"))
        val saveBtn = JButton(PcStrings.desktop("Save Gesture"))
        footer.add(cancelBtn)
        footer.add(saveBtn)
        add(footer, BorderLayout.SOUTH)

        addAnimBtn.addActionListener {
            val uuidText = JOptionPane.showInputDialog(this, PcStrings.desktop("Animation asset UUID:"))?.trim() ?: return@addActionListener
            val uuid = runCatching { Uuid.fromString(uuidText) }.getOrNull() ?: run {
                JOptionPane.showMessageDialog(this, PcStrings.desktop("Enter a valid 36-character UUID."))
                return@addActionListener
            }
            val label = JOptionPane.showInputDialog(this, PcStrings.desktop("Animation label:"), "Animation")?.trim().orEmpty()
            steps += GestureStep.Animation(uuid, label, start = true)
            refreshStepList()
        }
        addSoundBtn.addActionListener {
            val uuidText = JOptionPane.showInputDialog(this, PcStrings.desktop("Sound asset UUID:"))?.trim() ?: return@addActionListener
            val uuid = runCatching { Uuid.fromString(uuidText) }.getOrNull() ?: run {
                JOptionPane.showMessageDialog(this, PcStrings.desktop("Enter a valid 36-character UUID."))
                return@addActionListener
            }
            val label = JOptionPane.showInputDialog(this, PcStrings.desktop("Sound label:"), "Sound")?.trim().orEmpty()
            steps += GestureStep.Sound(uuid, label)
            refreshStepList()
        }
        addChatBtn.addActionListener {
            val text = JOptionPane.showInputDialog(this, PcStrings.desktop("Local chat message:")) ?: return@addActionListener
            if (text.trim().isNotEmpty()) {
                steps += GestureStep.Chat(text)
                refreshStepList()
            }
        }
        addWaitBtn.addActionListener {
            val secText = JOptionPane.showInputDialog(this, PcStrings.desktop("Wait seconds:"), "1.0")?.trim() ?: return@addActionListener
            val secs = secText.toFloatOrNull() ?: 1.0f
            val waitAnim = JCheckBox(PcStrings.desktop("Wait until animation finishes"))
            val res = JOptionPane.showConfirmDialog(this, waitAnim, PcStrings.desktop("Wait Options"), JOptionPane.OK_CANCEL_OPTION)
            if (res == JOptionPane.OK_OPTION) {
                steps += GestureStep.Wait(secs.coerceIn(0f, 60f), forTime = secs > 0f || !waitAnim.isSelected, forAnimation = waitAnim.isSelected)
                refreshStepList()
            }
        }
        moveUpBtn.addActionListener {
            val idx = stepList.selectedIndex
            if (idx > 0) {
                val item = steps.removeAt(idx)
                steps.add(idx - 1, item)
                refreshStepList()
                stepList.selectedIndex = idx - 1
            }
        }
        moveDownBtn.addActionListener {
            val idx = stepList.selectedIndex
            if (idx >= 0 && idx < steps.lastIndex) {
                val item = steps.removeAt(idx)
                steps.add(idx + 1, item)
                refreshStepList()
                stepList.selectedIndex = idx + 1
            }
        }
        removeBtn.addActionListener {
            val idx = stepList.selectedIndex
            if (idx in steps.indices) {
                steps.removeAt(idx)
                refreshStepList()
            }
        }
        cancelBtn.addActionListener { dispose() }
        saveBtn.addActionListener {
            val candidate = Gesture(
                triggerKey = (keySpinner.value as? Number)?.toInt() ?: 0,
                triggerKeyMask = initialGesture.triggerKeyMask,
                trigger = triggerField.text.trim(),
                replaceWith = replaceField.text,
                steps = steps.toList(),
            )
            val validation = PcGestureValidator.validate(nameField.text, candidate)
            if (!validation.valid) {
                JOptionPane.showMessageDialog(this, validation.errors.joinToString("\n"))
                return@addActionListener
            }
            savedResult = nameField.text.trim() to candidate
            dispose()
        }

        refreshStepList()
        preferredSize = Dimension(560, 420)
        pack()
        setLocationRelativeTo(owner)
    }

    private fun refreshStepList() {
        stepListModel.clear()
        steps.forEachIndexed { idx, step ->
            stepListModel.addElement("${idx + 1}. ${PcGestureValidator.stepSummary(step)}")
        }
    }
}
