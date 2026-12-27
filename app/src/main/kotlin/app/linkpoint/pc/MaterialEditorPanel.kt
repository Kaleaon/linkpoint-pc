package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.TextureSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

/**
 * Live material editor panel (design §6, Phase 4 shell; mirror cycle 60).
 * The bridge side of the trunk's live material editor
 * (Linkpoint-Android remote main 80e6d7ed, sessions 263/264): the separate
 * single-instance `live_material_editor` floater (`LLMaterialEditor`), NOT a
 * Build tab; edits send on EVERY control commit, no Apply/OK; the payload is
 * a FULL merged override document per face.
 *
 * Desktop-window parameters (the bridge is the Swing parity reference for
 * the WinUI 3 shell — see `winui/mirror60-windows-followup.md`): a tab in
 * the session window, keyboard-first (Tab order follows the field order,
 * Enter in the object field loads the face, every spinner/slider commits on
 * change), resizable.
 *
 * HONEST LIMITS, stated on the panel, not hidden:
 * - No object-selection model and no build UI exist yet — the editor takes
 *   an object UUID + face index typed in by hand; selection/picking is a
 *   separate prerequisite chunk. The object must already be in the scene
 *   store (its 0x80 material ids arrive with ObjectUpdate); until its full
 *   id is known the panel cannot commit and says so.
 * - A face with no material or the blank sentinel shows defaults with every
 *   control DISABLED (the viewer's setEnableEditing rule).
 * - The base asset is fetched on demand; until it arrives the editor shows
 *   the sDefault values and the user re-loads the face (the panel says so).
 * - Writes fan out to the ONE face named here — the viewer fans out to
 *   every selected face, but there is no selection yet, so there is nothing
 *   to fan out to. The Object tab (MultipleObjectUpdate UDP) is a later
 *   chunk and is NOT built here.
 * - Live OpenSim proof unattempted; the server echo is not consumed as
 *   confirmation. UNVERIFIED-ON-WINDOWS until Joe runs it.
 */
class MaterialEditorPanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val selectionModel: PcObjectSelectionModel? = null,
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout()) {

    private val committer = MaterialEditCommitter(session)

    private val objectField = PcAccessibleControls.accessibleTextField("Object UUID", columns = 36)
    private val faceSpinner = PcAccessibleControls.accessibleSpinner("Face", SpinnerNumberModel(0, 0, 44, 1))
    private val loadButton = JButton(PcStrings.desktop("Load face"))
    private val stateLabel = JLabel(PcStrings.desktop("No face loaded — select an object in 3D or Objects, or type an object UUID and face index, then Load face."))

    private val baseR = PcAccessibleControls.accessibleSpinner("Base colour, Red", SpinnerNumberModel(100, 0, 100, 1))
    private val baseG = PcAccessibleControls.accessibleSpinner("Base colour, Green", SpinnerNumberModel(100, 0, 100, 1))
    private val baseB = PcAccessibleControls.accessibleSpinner("Base colour, Blue", SpinnerNumberModel(100, 0, 100, 1))
    private val transparencySlider = PcAccessibleControls.accessibleSlider(
        "Transparency",
        0f,
        0,
        100,
        PcSliderValueUnit.PERCENT,
        initialSliderValue = 0,
    )
    private val metallicSlider = PcAccessibleControls.accessibleSlider(
        "Metallic",
        1f,
        0,
        100,
        PcSliderValueUnit.PERCENT,
        initialSliderValue = 100,
    )
    private val roughnessSlider = PcAccessibleControls.accessibleSlider(
        "Roughness",
        1f,
        0,
        100,
        PcSliderValueUnit.PERCENT,
        initialSliderValue = 100,
    )
    private val emissiveR = PcAccessibleControls.accessibleSpinner("Emissive colour, Red", SpinnerNumberModel(0, 0, 100, 1))
    private val emissiveG = PcAccessibleControls.accessibleSpinner("Emissive colour, Green", SpinnerNumberModel(0, 0, 100, 1))
    private val emissiveB = PcAccessibleControls.accessibleSpinner("Emissive colour, Blue", SpinnerNumberModel(0, 0, 100, 1))
    private val alphaModeBox = PcAccessibleControls.accessibleComboBox("Alpha mode", arrayOf("OPAQUE", "BLEND", "MASK"))
    private val alphaCutoffSlider = PcAccessibleControls.accessibleSlider(
        "Alpha cutoff",
        0.5f,
        0,
        100,
        PcSliderValueUnit.PERCENT,
        initialSliderValue = 50,
    )
    private val doubleSidedBox = JCheckBox(PcStrings.desktop("Double sided"))
    private val baseColorTexField = PcAccessibleControls.accessibleTextField("Base-colour texture UUID", columns = 36)
    private val metallicRoughnessTexField = PcAccessibleControls.accessibleTextField("Metallic/roughness texture UUID", columns = 36)
    private val emissiveTexField = PcAccessibleControls.accessibleTextField("Emissive texture UUID", columns = 36)
    private val normalTexField = PcAccessibleControls.accessibleTextField("Normal texture UUID", columns = 36)

    /** The controls that edit the material — enabled only while the face is editable. */
    private val editControls: List<java.awt.Component> = listOf(
        baseR, baseG, baseB, transparencySlider, metallicSlider, roughnessSlider,
        emissiveR, emissiveG, emissiveB, alphaModeBox, alphaCutoffSlider, doubleSidedBox,
        baseColorTexField, metallicRoughnessTexField, emissiveTexField, normalTexField,
    )

    private var state: MaterialEditorState? = null
    private var objectId: Uuid? = null
    private var side: Int = 0
    /** True while a control value is being written into the panel (not by the user) — suppresses re-commit. */
    private var applyingState = false

    init {
        val top = JPanel(FlowLayout(FlowLayout.LEFT))
        top.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Object UUID:"), objectField))
        top.add(objectField)
        top.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Face:"), faceSpinner))
        top.add(faceSpinner)
        top.add(loadButton)
        loadButton.addActionListener { loadFace() }
        objectField.addActionListener { loadFace() }

        val fields = JPanel(GridLayout(0, 2, 4, 4))
        fun row(label: String, control: javax.swing.JComponent, labelTarget: javax.swing.JComponent = control) {
            fields.add(PcAccessibleControls.accessibleLabel(label, labelTarget))
            fields.add(control)
        }
        val baseRgbLabel = JLabel("Base colour R/G/B (0–100%):")
        fields.add(baseRgbLabel)
        fields.add(
            PcAccessibleControls.accessibleMultiPartRow(
                "Base colour",
                "Red" to baseR,
                "Green" to baseG,
                "Blue" to baseB,
                groupLabelComponent = baseRgbLabel,
            ),
        )
        row("Transparency (0–100%):", transparencySlider)
        row("Metallic (0–100%):", metallicSlider)
        row("Roughness (0–100%):", roughnessSlider)
        val emissiveRgbLabel = JLabel("Emissive R/G/B (0–100%):")
        fields.add(emissiveRgbLabel)
        fields.add(
            PcAccessibleControls.accessibleMultiPartRow(
                "Emissive colour",
                "Red" to emissiveR,
                "Green" to emissiveG,
                "Blue" to emissiveB,
                groupLabelComponent = emissiveRgbLabel,
            ),
        )
        row("Alpha mode:", alphaModeBox)
        row("Alpha cutoff (0–100%):", alphaCutoffSlider)
        row("Double sided:", doubleSidedBox)
        row("Base-colour texture UUID (blank clears):", baseColorTexField)
        row("Metallic/roughness texture UUID (blank clears):", metallicRoughnessTexField)
        row("Emissive texture UUID (blank clears):", emissiveTexField)
        row("Normal texture UUID (blank clears):", normalTexField)

        val notes = JLabel(
            PcStrings.desktop(
                "<html>Synced with the active 3D / Objects / Build Studio selection (or enter an object UUID + face manually). " +
                    "Every change sends immediately (live mode, no Apply button).</html>",
            ),
        )

        add(top, BorderLayout.NORTH)
        add(fields, BorderLayout.CENTER)
        val south = JPanel(BorderLayout())
        south.add(stateLabel, BorderLayout.NORTH)
        south.add(notes, BorderLayout.SOUTH)
        add(south, BorderLayout.SOUTH)

        // Every control commit applies the edit and live-commits it.
        fun spinnerEdit(get: () -> MaterialEdit) = { if (!applyingState) commitEdit(get()) }
        baseR.addChangeListener { spinnerEdit { MaterialEdit.BaseColor(rgbFrom(baseR, baseG, baseB)) }() }
        baseG.addChangeListener { spinnerEdit { MaterialEdit.BaseColor(rgbFrom(baseR, baseG, baseB)) }() }
        baseB.addChangeListener { spinnerEdit { MaterialEdit.BaseColor(rgbFrom(baseR, baseG, baseB)) }() }
        transparencySlider.addChangeListener { if (!applyingState && !transparencySlider.valueIsAdjusting) commitEdit(MaterialEdit.Transparency(transparencySlider.value.toFloat())) }
        metallicSlider.addChangeListener { if (!applyingState && !metallicSlider.valueIsAdjusting) commitEdit(MaterialEdit.MetallicFactor(metallicSlider.value / 100f)) }
        roughnessSlider.addChangeListener { if (!applyingState && !roughnessSlider.valueIsAdjusting) commitEdit(MaterialEdit.RoughnessFactor(roughnessSlider.value / 100f)) }
        emissiveR.addChangeListener { spinnerEdit { MaterialEdit.EmissiveColor(rgbFrom(emissiveR, emissiveG, emissiveB)) }() }
        emissiveG.addChangeListener { spinnerEdit { MaterialEdit.EmissiveColor(rgbFrom(emissiveR, emissiveG, emissiveB)) }() }
        emissiveB.addChangeListener { spinnerEdit { MaterialEdit.EmissiveColor(rgbFrom(emissiveR, emissiveG, emissiveB)) }() }
        alphaModeBox.addActionListener { if (!applyingState) commitEdit(MaterialEdit.AlphaMode(AlphaMode.valueOf(alphaModeBox.selectedItem as String))) }
        alphaCutoffSlider.addChangeListener { if (!applyingState && !alphaCutoffSlider.valueIsAdjusting) commitEdit(MaterialEdit.AlphaCutoff(alphaCutoffSlider.value / 100f)) }
        doubleSidedBox.addActionListener { if (!applyingState) commitEdit(MaterialEdit.DoubleSided(doubleSidedBox.isSelected)) }
        baseColorTexField.addActionListener { commitTextureEdit(TextureSlot.BASE_COLOR, baseColorTexField.text) }
        metallicRoughnessTexField.addActionListener { commitTextureEdit(TextureSlot.METALLIC_ROUGHNESS, metallicRoughnessTexField.text) }
        emissiveTexField.addActionListener { commitTextureEdit(TextureSlot.EMISSIVE, emissiveTexField.text) }
        normalTexField.addActionListener { commitTextureEdit(TextureSlot.NORMAL, normalTexField.text) }

        setControlsEnabled(false)
        selectionModel?.addListener { snap ->
            SwingUtilities.invokeLater { syncFromSelection(snap) }
        }
        selectionModel?.let { syncFromSelection(it.snapshot) }
    }

    /** Automatically sync the material editor to the active 3D / Build Studio object selection. */
    private fun syncFromSelection(snap: PcObjectSelectionModel.Snapshot) {
        val localId = snap.primaryLocalId ?: return
        val obj = session.scene.get(localId) ?: return
        val fullId = obj.fullId ?: return
        val targetFace = (snap.selectedFace ?: 0).coerceIn(0, 44)
        if (objectId == fullId && side == targetFace && state != null) return
        objectField.text = fullId.toString()
        faceSpinner.value = targetFace
        loadFace()
    }

    private fun rgbFrom(r: JSpinner, g: JSpinner, b: JSpinner): FloatArray =
        floatArrayOf((r.value as Int) / 100f, (g.value as Int) / 100f, (b.value as Int) / 100f)

    private fun setControlsEnabled(enabled: Boolean) {
        editControls.forEach { it.isEnabled = enabled }
    }

    /**
     * Populate the panel with a selected object [id] and [face] (default 0)
     * and immediately load the face from the live scene store.
     */
    fun selectObject(id: Uuid, face: Int = 0) {
        val apply = {
            objectField.text = id.toString()
            faceSpinner.value = face.coerceIn(0, 44)
            loadFace()
        }
        if (SwingUtilities.isEventDispatchThread()) apply() else SwingUtilities.invokeLater(apply)
    }

    /**
     * Resolve the face's editor state from the session (the viewer's
     * setFromSelection): the 0x80 material id from the scene store, the base
     * asset from the material fetcher (fetched on demand when it has not
     * arrived yet), the 0x4175 override from the scene store. While a commit
     * is in flight the editor drops the re-resolve (the viewer's
     * `mOverrideInProgress` rule) — the user re-loads the face afterwards.
     */
    fun loadFace() {
        if (committer.inFlight) {
            onStatus("Material editor: a commit is in flight — re-load the face after it lands.")
            return
        }
        val id = parseUuid(objectField.text)
        if (id == null) {
            stateLabel.text = "Object UUID is not a UUID — nothing loaded."
            onStatus("Material editor: object UUID is not a UUID.")
            return
        }
        val face = (faceSpinner.value as Int)
        val obj = session.scene.findByFullId(id)
        if (obj == null) {
            stateLabel.text = "Object $id is not in the scene yet — no material ids known."
            onStatus("Material editor: object is not in the scene yet.")
            return
        }
        val materialId = obj.materialIds[face]
        val base = materialId?.let { session.materialFetcher.peek(it) }
        if (materialId != null && materialId != BLANK_MATERIAL_ASSET_ID && base == null) {
            session.requestFaceMaterial(obj.localId, face)
            stateLabel.text = "Base material $materialId is still fetching — Load face again when it arrives."
            onStatus("Material editor: base material still fetching; load the face again.")
            return
        }
        val override = session.scene.overridesFor(obj.localId)?.get(face)
        objectId = id
        side = face
        state = resolveEditorState(base, override, materialId)
        showState(state!!)
    }

    private fun showState(s: MaterialEditorState) {
        applyingState = true
        try {
            val m = s.material
            baseR.value = (m.baseColor[0] * 100).toInt()
            baseG.value = (m.baseColor[1] * 100).toInt()
            baseB.value = (m.baseColor[2] * 100).toInt()
            transparencySlider.value = s.transparency.toInt()
            metallicSlider.value = (m.metallicFactor * 100).toInt()
            roughnessSlider.value = (m.roughnessFactor * 100).toInt()
            emissiveR.value = (m.emissive[0] * 100).toInt()
            emissiveG.value = (m.emissive[1] * 100).toInt()
            emissiveB.value = (m.emissive[2] * 100).toInt()
            alphaModeBox.selectedItem = m.alphaMode.name
            alphaCutoffSlider.value = (m.alphaCutoff * 100).toInt()
            doubleSidedBox.isSelected = m.doubleSided
            baseColorTexField.text = m.textures[TextureSlot.BASE_COLOR]?.toString() ?: ""
            metallicRoughnessTexField.text = m.textures[TextureSlot.METALLIC_ROUGHNESS]?.toString() ?: ""
            emissiveTexField.text = m.textures[TextureSlot.EMISSIVE]?.toString() ?: ""
            normalTexField.text = m.textures[TextureSlot.NORMAL]?.toString() ?: ""
        } finally {
            applyingState = false
        }
        setControlsEnabled(s.editable)
        stateLabel.text = when (s.faceState) {
            MaterialFaceState.NO_MATERIAL -> "Face $side has no material — defaults shown, editing disabled."
            MaterialFaceState.BLANK -> "Face $side has the blank material — defaults shown, editing disabled."
            MaterialFaceState.BASE_ONLY -> "Face $side: base material ${s.baseMaterialId} — editable, no override yet."
            MaterialFaceState.OVERRIDE -> "Face $side: base material ${s.baseMaterialId} + override — editable."
        }
    }

    private fun commitTextureEdit(slot: TextureSlot, text: String) {
        if (applyingState) return
        val id = text.trim().takeIf { it.isNotEmpty() }?.let { parseUuid(it) }
        if (text.trim().isNotEmpty() && id == null) {
            onStatus("Material editor: '$text' is not a UUID — texture unchanged.")
            return
        }
        val edit = when (slot) {
            TextureSlot.BASE_COLOR -> MaterialEdit.BaseColorTexture(id)
            TextureSlot.METALLIC_ROUGHNESS -> MaterialEdit.MetallicRoughnessTexture(id)
            TextureSlot.EMISSIVE -> MaterialEdit.EmissiveTexture(id)
            TextureSlot.NORMAL -> MaterialEdit.NormalTexture(id)
            TextureSlot.OCCLUSION -> return
        }
        commitEdit(edit)
    }

    /**
     * One live commit: apply the edit to the state, build the merged override
     * document, and commit it (queue + immediate flush). A null document
     * means nothing changed — no commit is attempted. A refused commit (one
     * already in flight) is reported, not retried — the user re-commits by
     * moving the control again.
     */
    private fun commitEdit(edit: MaterialEdit) {
        val current = state ?: return
        val edited = applyEdit(current, edit)
        if (edited === current || edited.dirty == current.dirty) return
        state = edited
        val doc = buildOverrideDocument(edited) ?: return
        val id = objectId ?: return
        scope.launch {
            val ok = committer.commitFaceMaterialEdit(id, side, doc)
            SwingUtilities.invokeLater {
                if (ok) {
                    stateLabel.text = "Face $side: ${edit.field} sent (live commit)."
                    onStatus("Material editor: ${edit.field} sent for face $side.")
                } else if (committer.inFlight) {
                    onStatus("Material editor: commit refused — one already in flight.")
                } else {
                    stateLabel.text = "Face $side: commit failed (cap missing or region refused) — edit kept locally, move the control to retry."
                    onStatus("Material editor: commit failed for face $side.")
                }
            }
        }
    }
}
