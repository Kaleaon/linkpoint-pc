package app.linkpoint.pc

import app.linkpoint.core.model.InventoryItem
import java.awt.BorderLayout
import java.awt.FlowLayout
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
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * The client-side Animation Overrider panel (mirror cycle 339 —
 * D261 as landed on Android in a60b1d1c; the Swing translation of
 * `WorldAoDrawer.kt`, blob 23e1cdb2).
 *
 * Master toggle, set picker (combo + New/Delete), Next Stand,
 * Shuffle, stand-cycle slider (5–180 s, Android's slider range —
 * the codec still clamps 5–600 on decode), Override Furniture Sits,
 * the 13 slot rows with counts, the assigned animations with inline
 * "Playing now" feedback, and an Add Animation picker over the
 * loaded inventory animations (assetType 20). NO ViewerNotice.Info
 * equivalent (Android has none — feedback is inline here, as
 * there), NO attachment/ZHAO HUD tint, NO floatPanel/drag/minimise
 * (the landed shape is a drawer, not a registry floating panel).
 *
 * The panel is a thin view over [PcAoHost]: every control reads the
 * host's profile/runtime and every action goes through the host (which
 * persists per account + live-applies). [refresh] re-reads the host
 * after a login load or a panel action. The inventory list comes
 * from [inventoryAnimations] (the session's loaded items, assetType
 * 20); [onLoadAnimationsFolder] fetches the Animations folder when
 * the user asks (the host's session, via Main's scope).
 *
 * WINUI 3 POSITION: the native shell has no AO home yet — this panel
 * is the parity reference for it. No second UI is built here.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
/** The live AO subtitle (Android WorldAoDrawer.liveSubtitle, verbatim logic) — top-level so the selftest pins it without a session. */
fun pcAoLiveSubtitle(profile: PcAoProfile, runtime: PcAoRuntimeState): String {
    val activeSet = profile.activeSet()
    return when {
        !runtime.enabled -> "Off · ${activeSet.name} (${activeSet.totalAnimationCount()} anims)"
        runtime.playingName != null -> "${runtime.detectedSlot.shortLabel} · ${runtime.playingName}"
        runtime.detectedSlot == PcAoSlot.SIT && !activeSet.overrideSits -> "Paused on furniture sit"
        else -> "Active · ${runtime.detectedSlot.shortLabel} (no override assigned)"
    }
}

class PcAoPanel(
    private val host: PcAoHost,
    private val inventoryAnimations: () -> List<InventoryItem>,
    private val onLoadAnimationsFolder: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val subtitleLabel = JLabel(PcStrings.desktop("Off · Default AO (0 anims)"))
    private val enableBox = JCheckBox(PcStrings.desktop("Client-Side AO Enabled"))
    private val setCombo = JComboBox<String>()
    private val newSetButton = JButton(PcStrings.desktop("New Set"))
    private val deleteSetButton = JButton(PcStrings.desktop("Delete Set"))
    private val nextStandButton = JButton(PcStrings.desktop("Next Stand"))
    private val shuffleButton = JButton(PcStrings.desktop("Shuffle: Off"))
    private val cycleSlider = JSlider(5, 180, 30)
    private val cycleLabel = JLabel(PcStrings.desktop("30s"))
    private val overrideSitsBox = JCheckBox(PcStrings.desktop("Override Furniture Sits"))
    private val slotModel = DefaultListModel<String>()
    private val slotList = JList(slotModel)
    private val animModel = DefaultListModel<String>()
    private val animList = JList(animModel)
    private val detailLabel = JLabel(PcStrings.desktop("No animation assigned yet."))
    private val statusLabel = JLabel(PcStrings.desktop("Client-side AO is off — enable it, then assign animations to slots."))

    private var selectedSlot: PcAoSlot = PcAoSlot.STAND
    private var assigned: List<PcAoAnimEntry> = emptyList()
    private var refreshing = false

    init {
        val top = JPanel(BorderLayout())
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT))
        titleRow.add(JLabel(PcStrings.desktop("Animation Overrider (client-side)")))
        top.add(titleRow, BorderLayout.NORTH)
        top.add(subtitleLabel, BorderLayout.CENTER)
        val enableRow = JPanel(FlowLayout(FlowLayout.LEFT))
        enableRow.add(enableBox)
        enableRow.add(JLabel(PcStrings.desktop("Overrides Stand, Walk, Run, Fly, Hover, and Sit without scripted HUDs")))
        top.add(enableRow, BorderLayout.SOUTH)
        add(top, BorderLayout.NORTH)

        val middle = JPanel(BorderLayout())
        val setsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        setsRow.add(JLabel(PcStrings.desktop("AO Sets:")))
        setsRow.add(setCombo)
        setsRow.add(newSetButton)
        setsRow.add(deleteSetButton)
        middle.add(setsRow, BorderLayout.NORTH)

        val optionsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        optionsRow.add(nextStandButton)
        optionsRow.add(shuffleButton)
        optionsRow.add(JLabel(PcStrings.desktop("Stand Cycle Interval:")))
        optionsRow.add(cycleSlider)
        optionsRow.add(cycleLabel)
        middle.add(optionsRow, BorderLayout.CENTER)

        val sitsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        sitsRow.add(overrideSitsBox)
        sitsRow.add(JLabel(PcStrings.desktop("Off yields cleanly to chairs and poseballs when seated")))
        middle.add(sitsRow, BorderLayout.SOUTH)
        add(middle, BorderLayout.CENTER)

        val lower = JPanel(BorderLayout())
        val slotsPane = JPanel(BorderLayout())
        slotsPane.add(JLabel(PcStrings.desktop("Animation Slots")), BorderLayout.NORTH)
        slotList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        slotsPane.add(JScrollPane(slotList), BorderLayout.CENTER)
        lower.add(slotsPane, BorderLayout.WEST)

        val animPane = JPanel(BorderLayout())
        val animHead = JPanel(FlowLayout(FlowLayout.LEFT))
        val addButton = JButton(PcStrings.desktop("Add Animation"))
        val removeButton = JButton(PcStrings.shell("shell_more_remove"))
        animHead.add(JLabel(PcStrings.desktop("Assigned")))
        animHead.add(addButton)
        animHead.add(removeButton)
        animPane.add(animHead, BorderLayout.NORTH)
        animPane.add(JScrollPane(animList), BorderLayout.CENTER)
        animPane.add(detailLabel, BorderLayout.SOUTH)
        lower.add(animPane, BorderLayout.CENTER)

        val footer = JPanel(FlowLayout(FlowLayout.LEFT))
        footer.add(statusLabel)
        val bottom = JPanel(BorderLayout())
        bottom.add(lower, BorderLayout.CENTER)
        bottom.add(footer, BorderLayout.SOUTH)
        add(bottom, BorderLayout.SOUTH)

        enableBox.addActionListener {
            if (refreshing) return@addActionListener
            host.setAoEnabled(enableBox.isSelected)
            refresh()
            onStatus(
                if (enableBox.isSelected) "Client-side AO enabled"
                else "Client-side AO disabled — the Linden animations play again",
            )
        }
        setCombo.addActionListener {
            if (refreshing) return@addActionListener
            val idx = setCombo.selectedIndex
            val set = host.profile.sets.getOrNull(idx) ?: return@addActionListener
            host.selectAoSet(set.id)
            refresh()
        }
        newSetButton.addActionListener {
            val name = JOptionPane.showInputDialog(this, "Set name:", "New AO Set", JOptionPane.PLAIN_MESSAGE)
                ?: return@addActionListener
            host.createAoSet(name)
            refresh()
            onStatus("Created AO set \"${host.profile.activeSet().name}\"")
        }
        deleteSetButton.addActionListener {
            val set = host.profile.activeSet()
            val choice = JOptionPane.showConfirmDialog(
                this, "Delete AO set \"${set.name}\"?", "Delete AO Set", JOptionPane.YES_NO_OPTION,
            )
            if (choice != JOptionPane.YES_OPTION) return@addActionListener
            host.deleteAoSet(set.id)
            refresh()
            onStatus("Deleted AO set \"${set.name}\"")
        }
        nextStandButton.addActionListener {
            host.cycleAoStandNow()
            refresh()
            onStatus("Cycled to the next stand")
        }
        shuffleButton.addActionListener {
            val set = host.profile.activeSet()
            host.updateAoSetOptions(set.id, randomizeStands = !set.randomizeStands)
            refresh()
        }
        cycleSlider.addChangeListener {
            cycleLabel.text = "${cycleSlider.value}s"
            // Commit only when the drag settles: a save per drag tick
            // would rewrite the properties file dozens of times.
            if (!cycleSlider.valueIsAdjusting && !refreshing) {
                host.updateAoSetOptions(host.profile.activeSet().id, standCycleSeconds = cycleSlider.value)
                refresh()
            }
        }
        overrideSitsBox.addActionListener {
            if (refreshing) return@addActionListener
            host.updateAoSetOptions(host.profile.activeSet().id, overrideSits = overrideSitsBox.isSelected)
            refresh()
        }
        slotList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val slot = PcAoSlot.entries.getOrNull(slotList.selectedIndex) ?: return@addListSelectionListener
                selectedSlot = slot
                refreshAssigned()
            }
        }
        addButton.addActionListener { showAnimPicker() }
        removeButton.addActionListener {
            val entry = assigned.getOrNull(animList.selectedIndex) ?: run {
                onStatus("Select an animation to remove first")
                return@addActionListener
            }
            host.removeAnimationFromAo(selectedSlot, entry.assetId)
            refresh()
            onStatus("Removed \"${entry.name}\" from ${selectedSlot.label}")
        }
        refresh()
    }

    /** The live subtitle (Android WorldAoDrawer.liveSubtitle, verbatim logic). */
    fun liveSubtitle(profile: PcAoProfile, runtime: PcAoRuntimeState): String =
        pcAoLiveSubtitle(profile, runtime)

    private fun showAnimPicker() {
        val dialog = JDialog(SwingUtilities.getWindowAncestor(this), "Add ${selectedSlot.label} Animation", java.awt.Dialog.ModalityType.APPLICATION_MODAL)
        dialog.layout = BorderLayout()
        val searchField = JTextField(24)
        val listModel = DefaultListModel<String>()
        val pickerList = JList(listModel)
        pickerList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        var loaded = inventoryAnimations()

        fun refill() {
            val q = searchField.text.trim().lowercase()
            val filtered = if (q.isEmpty()) loaded else loaded.filter { it.name.lowercase().contains(q) }
            listModel.clear()
            filtered.take(80).forEach { listModel.addElement(it.name.ifBlank { "Animation" }) }
            if (filtered.isEmpty()) listModel.addElement("No loaded animations found — browse your Animations folder in Inventory, or load it now.")
        }
        refill()

        val top = JPanel(FlowLayout(FlowLayout.LEFT))
        top.add(JLabel(PcStrings.desktop("Filter animations:")))
        top.add(searchField)
        val loadButton = JButton(PcStrings.shell("world_world_ao_load_animations_folder"))
        top.add(loadButton)
        dialog.add(top, BorderLayout.NORTH)
        dialog.add(JScrollPane(pickerList), BorderLayout.CENTER)
        val bottom = JPanel(FlowLayout(FlowLayout.RIGHT))
        val addSelected = JButton(PcStrings.desktop("Add"))
        val doneButton = JButton(PcStrings.shell("world_world_ao_done"))
        bottom.add(addSelected)
        bottom.add(doneButton)
        dialog.add(bottom, BorderLayout.SOUTH)

        searchField.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = refill()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = refill()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = refill()
        })
        loadButton.addActionListener {
            onLoadAnimationsFolder()
            // The fetch is async (Main's scope); re-read on the next
            // picker open — the button never blocks the EDT.
            onStatus("Loading the Animations folder — reopen the picker to see it")
        }
        fun addChosen() {
            val q = searchField.text.trim().lowercase()
            val filtered = if (q.isEmpty()) loaded else loaded.filter { it.name.lowercase().contains(q) }
            val item = filtered.take(80).getOrNull(pickerList.selectedIndex) ?: return
            host.addAnimationToAo(selectedSlot, item)
            refresh()
            onStatus("Added \"${item.name.ifBlank { "Animation" }}\" to ${selectedSlot.label}")
            dialog.dispose()
        }
        addSelected.addActionListener { addChosen() }
        pickerList.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 2) addChosen()
            }
        })
        doneButton.addActionListener { dialog.dispose() }
        dialog.setSize(480, 380)
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
    }

    private fun refreshAssigned() {
        val set = host.profile.activeSet()
        assigned = set.animationsFor(selectedSlot)
        animModel.clear()
        val playingId = host.runtime.playingAssetId
        for (entry in assigned) {
            val suffix = if (host.runtime.enabled && playingId == entry.assetId) " — Playing now" else ""
            animModel.addElement(entry.name + suffix)
        }
        detailLabel.text = if (assigned.isEmpty()) {
            "No ${selectedSlot.label.lowercase()} animation assigned yet. Use \"Add Animation\" or pick any Animation in Inventory."
        } else {
            "${selectedSlot.label} (${assigned.size})"
        }
    }

    /** Re-read the host into every control. */
    fun refresh() {
        val profile = host.profile
        val runtime = host.runtime
        val activeSet = profile.activeSet()
        SwingUtilities.invokeLater {
            refreshing = true
            try {
                subtitleLabel.text = liveSubtitle(profile, runtime)
                enableBox.isSelected = profile.enabled
                val names = profile.sets.map { "${it.name} (${it.totalAnimationCount()})" }.toTypedArray()
                setCombo.removeAllItems()
                names.forEach { setCombo.addItem(it) }
                val activeIdx = profile.sets.indexOfFirst { it.id == activeSet.id }.coerceAtLeast(0)
                if (setCombo.selectedIndex != activeIdx) setCombo.selectedIndex = activeIdx
                deleteSetButton.isEnabled = profile.sets.size > 1
                nextStandButton.isEnabled = profile.enabled && activeSet.animationsFor(PcAoSlot.STAND).size > 1
                shuffleButton.text = if (activeSet.randomizeStands) "Shuffle: On" else "Shuffle: Off"
                if (cycleSlider.value != activeSet.standCycleSeconds.coerceIn(5, 180)) {
                    cycleSlider.value = activeSet.standCycleSeconds.coerceIn(5, 180)
                }
                cycleLabel.text = "${cycleSlider.value}s"
                overrideSitsBox.isSelected = activeSet.overrideSits
                slotModel.clear()
                for (slot in PcAoSlot.entries) {
                    val count = activeSet.animationsFor(slot).size
                    slotModel.addElement("${slot.shortLabel}${if (count > 0) " ($count)" else ""}")
                }
                val selIdx = PcAoSlot.entries.indexOf(selectedSlot).coerceAtLeast(0)
                if (slotList.selectedIndex != selIdx) slotList.selectedIndex = selIdx
                refreshAssigned()
                statusLabel.text = when {
                    !profile.enabled -> "Client-side AO is off — enable it, then assign animations to slots."
                    runtime.playingName != null -> "Playing ${runtime.playingName} (${runtime.detectedSlot.shortLabel})."
                    else -> "Set \"${activeSet.name}\" — AO on, ${runtime.detectedSlot.shortLabel} detected, no override assigned."
                }
            } finally {
                refreshing = false
            }
        }
    }
}
