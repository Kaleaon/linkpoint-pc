package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.AoSet
import app.linkpoint.core.scene.AoState
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * The Animation Override manager (design §14 U-52, mirror cycle 52):
 * the bridge side of Firestorm's built-in multi-track AO.
 *
 * The core owns the model + its LLSD serial form
 * ([app.linkpoint.core.scene.AoSet] / `AoSetSerial`), the engine
 * ([app.linkpoint.core.scene.AoEngine]) and the session verbs
 * (`ViewerSession.setAnimationOverrideEnabled` / `selectAoSet` /
 * `updateAoState` / `cycleAoStateNext` / `cycleAoStatePrevious` /
 * `reassertAlwaysAnimations`); this file is the shell that owns the
 * per-account set file next to the app (the OmnifilterStore /
 * LanguagePicker / AssetBlacklist pattern — same slug, same home),
 * loads it into the session after login, saves it whenever the set
 * changes, and gives the user the minimal picker: enable, stands,
 * next/previous stand, reassert Always, and the per-state step/track
 * summary of the active set.
 *
 * One set per account file in this chunk (the core's serial form holds
 * exactly one set). A multi-set library, the full floater/editor,
 * ZHAO-II notecard import and reading Firestorm sets in place from
 * inventory are FOLLOW-UP, not this chunk.
 *
 * WINUI 3 POSITION: the native shell has no AO home yet — this panel
 * is the parity reference for it. No second UI is built here.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** The per-account AO set file name (same slug as the other per-account stores). */
fun animationOverrideFileName(gridKey: String, username: String): String =
    "animation-override-" + accountSlug(gridKey, username) + ".xml"

object AnimationOverrideStore {
    fun aoFile(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): File =
        File(dir, animationOverrideFileName(gridKey, username))

    /** The raw file text (null when missing/unreadable — the normal first-run state). */
    fun readText(gridKey: String, username: String, dir: File = AtomicFiles.appDir()): String? =
        AtomicFiles.readTextOrNull(aoFile(gridKey, username, dir))

    /**
     * Parse the file text into a set. Null when the text is not a
     * parsable set at all (a foreign file, garbage, an empty name):
     * the core's `Llsd.parseXml` throws on non-LLSD input, so the
     * parse is guarded — a bad file is first-run state, never a
     * login failure.
     */
    fun parseSet(text: String): AoSet? =
        runCatching { AoSet.fromLlsdXml(text) }.getOrNull()?.takeIf { it.name.isNotBlank() }

    /**
     * Load the per-account file into the session (after login). A
     * missing or unparsable file leaves the session's set untouched
     * (null — no set selected). Returns the loaded set, or null.
     */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = AtomicFiles.appDir()): AoSet? {
        val text = readText(gridKey, username, dir) ?: return null
        val set = parseSet(text) ?: return null
        session.selectAoSet(set)
        return set
    }

    /** Save the session's current set to the per-account file. False when no set is selected or the write fails. */
    fun save(session: ViewerSession, gridKey: String, username: String, dir: File = AtomicFiles.appDir()): Boolean {
        val set = session.animationOverride.currentSet ?: return false
        return AtomicFiles.writeText(aoFile(gridKey, username, dir), set.toLlsdXml())
    }
}

/**
 * The Animation Override panel: enable + stands toggles, the set
 * picker (name + save / new-empty-set), next/previous stand,
 * reassert Always, and the 26-state summary of the active set.
 * The list is a live read of the session's engine
 * ([ViewerSession.animationOverride]); [refresh] re-reads it after
 * the file load at login or after any picker action.
 */
class AnimationOverridePanel(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val onEnabled: () -> Unit = {},
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val enableBox = JCheckBox(PcStrings.desktop("Animation override enabled"))
    private val standsBox = JCheckBox(PcStrings.desktop("Override stands"))
    private val setNameField = JTextField(24)
    private val saveButton = JButton(PcStrings.desktop("Save set"))
    private val newButton = JButton(PcStrings.desktop("New empty set"))
    private val nextButton = JButton(PcStrings.desktop("Next stand"))
    private val previousButton = JButton(PcStrings.desktop("Previous stand"))
    private val reassertButton = JButton(PcStrings.desktop("Reassert Always"))
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val listModel = DefaultListModel<String>()
    private val stateList = JList(listModel)
    private val detailLabel = JLabel(PcStrings.desktop("No set loaded."))
    private val statusLabel = JLabel(PcStrings.desktop("Animation override is off — load or create a set, then enable it."))

    private var states: List<AoState> = AoState.entries

    init {
        val top = JPanel(FlowLayout(FlowLayout.LEFT))
        top.add(enableBox)
        top.add(standsBox)
        add(top, BorderLayout.NORTH)

        val middle = JPanel(BorderLayout())
        val picker = JPanel(FlowLayout(FlowLayout.LEFT))
        picker.add(JLabel(PcStrings.desktop("Set:")))
        picker.add(setNameField)
        picker.add(saveButton)
        picker.add(newButton)
        middle.add(picker, BorderLayout.NORTH)
        val actions = JPanel(FlowLayout(FlowLayout.LEFT))
        actions.add(previousButton)
        actions.add(nextButton)
        actions.add(reassertButton)
        actions.add(refreshButton)
        middle.add(actions, BorderLayout.CENTER)
        middle.add(detailLabel, BorderLayout.SOUTH)
        add(middle, BorderLayout.CENTER)

        stateList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val footer = JPanel(FlowLayout(FlowLayout.LEFT))
        footer.add(statusLabel)
        val lower = JPanel(BorderLayout())
        lower.add(JScrollPane(stateList), BorderLayout.CENTER)
        lower.add(footer, BorderLayout.SOUTH)
        add(top, BorderLayout.NORTH)
        add(middle, BorderLayout.CENTER)
        add(lower, BorderLayout.SOUTH)

        enableBox.addActionListener {
            if (enableBox.isSelected) onEnabled()
            session.setAnimationOverrideEnabled(enableBox.isSelected)
            refresh()
            onStatus(
                if (enableBox.isSelected) "Animation override enabled"
                else "Animation override disabled — the Linden animations play again",
            )
        }
        standsBox.addActionListener {
            session.animationOverride.enabledStands = standsBox.isSelected
            onStatus(
                if (standsBox.isSelected) "Stand overrides on"
                else "Stand overrides off — stands play the Linden animation",
            )
        }
        saveButton.addActionListener {
            val name = setNameField.text.trim()
            if (name.isEmpty()) {
                onStatus("Type a set name first")
                return@addActionListener
            }
            val current = session.animationOverride.currentSet
            val set = current?.clone(name) ?: AoSet(name = name)
            session.selectAoSet(set)
            if (AnimationOverrideStore.save(session, gridKey, username)) {
                refresh()
                onStatus("Saved AO set \"$name\"")
            } else {
                onStatus("Could not save AO set \"$name\"")
            }
        }
        newButton.addActionListener {
            val name = setNameField.text.trim().ifEmpty { "My AO" }
            session.selectAoSet(AoSet(name = name))
            if (AnimationOverrideStore.save(session, gridKey, username)) {
                refresh()
                onStatus("Created empty AO set \"$name\" — add states in the editor (follow-up)")
            } else {
                onStatus("Could not save AO set \"$name\"")
            }
        }
        nextButton.addActionListener {
            session.cycleAoStateNext()
            refresh()
            onStatus("Cycled to the next stand")
        }
        previousButton.addActionListener {
            session.cycleAoStatePrevious()
            refresh()
            onStatus("Cycled to the previous stand")
        }
        reassertButton.addActionListener {
            session.reassertAlwaysAnimations()
            refresh()
            onStatus("Re-asserted the Always animations")
        }
        refreshButton.addActionListener { refresh() }
        stateList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateDetail()
        }
        refresh()
    }

    /** One line per state: its configured steps + tracks, or "not configured". */
    private fun stateLine(state: AoState): String {
        val cfg = session.animationOverride.currentSet?.states?.get(state) ?: return "${state.displayName} — not configured"
        val steps = cfg.steps.size
        val tracks = cfg.tracks.size
        val flags = buildList {
            if (cfg.cycle) add("cycles")
            if (cfg.random) add("random")
            if (cfg.cycleTime > 0f) add("${cfg.cycleTime}s")
        }.joinToString(", ")
        return "${state.displayName} — $steps step(s), $tracks track(s)" +
            (if (flags.isEmpty()) "" else " ($flags)")
    }

    private fun updateDetail() {
        val state = states.getOrNull(stateList.selectedIndex) ?: run {
            detailLabel.text = "Select a state to see its steps and tracks."
            return
        }
        val cfg = session.animationOverride.currentSet?.states?.get(state)
        detailLabel.text = when {
            cfg == null -> "${state.displayName}: not configured in this set."
            else -> buildString {
                append("${state.displayName}: ")
                append(cfg.steps.joinToString(", ") { step -> step.name + " (" + step.members.joinToString("+") { it.name } + ")" })
                if (cfg.tracks.isNotEmpty()) {
                    append(" | tracks: ")
                    append(cfg.tracks.joinToString(", ") { track -> track.name + " (" + track.animations.joinToString("+") { it.name } + ")" })
                }
                if (cfg.steps.isEmpty() && cfg.tracks.isEmpty()) append("empty — no animations.")
            }
        }
    }

    /** Re-read the session's engine into every control. */
    fun refresh() {
        val engine = session.animationOverride
        val set = engine.currentSet
        val selected = states.getOrNull(stateList.selectedIndex)
        SwingUtilities.invokeLater {
            enableBox.isSelected = engine.enabled
            standsBox.isSelected = engine.enabledStands
            if (setNameField.text.isEmpty()) setNameField.text = set?.name ?: ""
            listModel.clear()
            states.forEach { listModel.addElement(stateLine(it)) }
            if (selected != null) {
                val idx = states.indexOf(selected)
                if (idx >= 0) stateList.selectedIndex = idx
            }
            updateDetail()
            statusLabel.text = when {
                set == null -> "No AO set loaded — create one, or copy a Firestorm set in (follow-up)."
                !engine.enabled -> "Set \"${set.name}\" loaded — override is off."
                else -> {
                    val current = session.aoCurrentState()?.displayName ?: "none"
                    val playing = session.aoPlaying().size
                    "Set \"${set.name}\" — override on, current state: $current, $playing animation(s) playing."
                }
            }
        }
    }
}
