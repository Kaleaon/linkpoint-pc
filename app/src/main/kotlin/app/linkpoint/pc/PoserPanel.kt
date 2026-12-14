package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.AvatarSkeleton
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.mayaQuatXyz
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

/**
 * The Photo-studio poser (design §14 U-53, mirror cycle 53): the bridge
 * side of Firestorm's Poser.
 *
 * The core owns the model ([app.linkpoint.core.scene.Poser]: the override
 * map over the AnimationPlayer pose-map level, interpolation, mirror /
 * clone / swap, undo/redo, T-pose, motion-state capture, LLSD save/load
 * in the `linkpoint-pose` v1 record form) and the session verbs
 * (`ViewerSession.setPoserJointRotation` / `setPoserJointPosition` /
 * `setPoserJointScale` / `clearPoserJoint` / `mirrorPoserJointTo` /
 * `clonePoserJointTo` / `swapPoserJoints` / `undoPoserChange` /
 * `redoPoserChange` / `poserToRest` / `capturePoseMotionStates` /
 * `poseMotionStates` / `savePose` / `loadPose` / `savePoserPreset` / `loadPoserPreset` /
 * `deletePoserPreset` / `setLegacyPoseAnimation`). This file is the shell
 * that owns the per-account pose files next to the app (the
 * OmnifilterStore / LanguagePicker / AssetBlacklist / AnimationOverride
 * pattern — same slug, same home), gives the user the bone-by-bone
 * editor, and shows the live proof the bridge can actually show.
 *
 * SELF ONLY in this chunk: the panel poses `session.selfId` (the core
 * supports any subject, but posing another avatar is a Firestorm-advanced
 * flow — follow-up, not this tab). The core's in-session presets
 * (`savePoserPreset`) are session-scoped and clear on disconnect; the
 * per-account FILES are the persistent preset library, and saving a pose
 * writes both (the file + the in-session preset of the same name), so
 * the core's `poserPresets()` list never claims a name with no file
 * behind it. Loading a pose applies the FILE (the in-session preset is
 * not re-read from the session — the file is the truth).
 *
 * HONEST LIMITS, stated on the panel, not hidden:
 * - The bridge draws avatars as simple markers (SceneRenderer), not
 *   skinned figures — a posed avatar is NOT visible as a posed figure
 *   in the 3D view. The visible proof is the live posed-extents readout
 *   (`ViewerSession.avatarSpatialExtents` reads `posedPose`): a 90-degree
 *   shoulder override moves the extents, T-pose returns them to rest.
 * - Scale overrides are SAVED, not rendered (`JointPose` has no scale
 *   channel — the core's stated limit).
 * - A rotation Apply REPLACES the joint's rotation delta with the
 *   spinner values (degrees, Maya XYZ order, via `mayaQuatXyz`) — it
 *   does not add to the existing delta. The current delta is shown as
 *   a quaternion so the replace is visible.
 * - Interpolation is exponential (tau 0.25 s): after an Apply the posed
 *   map takes ~4 s to settle — the extents readout is refreshed on
 *   demand (Refresh button), not asserted instantly.
 *
 * WINUI 3 POSITION: the native shell has no poser home yet — this panel
 * is the parity reference for it. No second UI is built here.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** The per-account pose-file name (same slug as the other per-account stores). */
fun poseFileName(gridKey: String, username: String, presetName: String): String =
    "pose-" + languagePreferenceSlug(gridKey, username) + "-" + sanitisePresetName(presetName) + ".xml"

/**
 * A preset name made filesystem-safe. Lowercased first (Windows
 * filesystems are case-insensitive — "My Pose" and "my pose" must not be
 * two files), then letters/digits/dot/underscore/dash survive and
 * anything else becomes a dash, runs collapse, leading/trailing dashes
 * and dots are trimmed. Blank folds to "pose". NOTE: two names can fold
 * to the same file (e.g. "My Pose" and "My-Pose") — the later save
 * overwrites the earlier one, and the preset list shows file names, so no
 * silent duplicate ever appears.
 */
fun sanitisePresetName(name: String): String {
    val folded = name.trim().lowercase().map { c ->
        if (c.isLetterOrDigit() || c == '.' || c == '_' || c == '-') c else '-'
    }.joinToString("")
    val collapsed = folded.replace(Regex("-+"), "-").trim('-', '.')
    return collapsed.ifEmpty { "pose" }
}

object PoseStore {
    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun poseFile(gridKey: String, username: String, presetName: String, dir: File = appDir()): File =
        File(dir, poseFileName(gridKey, username, presetName))

    /** The raw file text (null when missing/unreadable — the normal first-run state). */
    fun readText(gridKey: String, username: String, presetName: String, dir: File = appDir()): String? =
        runCatching { poseFile(gridKey, username, presetName, dir).readText() }.getOrNull()

    /** The preset names with a file for this account, sorted. */
    fun listNames(gridKey: String, username: String, dir: File = appDir()): List<String> {
        val prefix = "pose-" + languagePreferenceSlug(gridKey, username) + "-"
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return emptyList()
        return files.filter { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(".xml") }
            .map { it.name.removePrefix(prefix).removeSuffix(".xml") }
            .sorted()
    }

    /**
     * Save the session's current pose under [presetName]: the file holds
     * the EXACT string from `session.savePose()` (no re-serialising, no
     * shell-invented fields), and the in-session preset of the same name
     * is registered too. False when the name is blank or the write fails.
     */
    fun save(session: ViewerSession, gridKey: String, username: String, presetName: String, dir: File = appDir()): Boolean {
        if (presetName.isBlank()) return false
        val xml = session.savePose()
        val wrote = AtomicFiles.writeText(poseFile(gridKey, username, presetName, dir), xml)
        if (!wrote) return false
        session.savePoserPreset(presetName)
        return true
    }

    /**
     * Load the named pose file onto self. False when there is no file or
     * the file is not a pose record — and then nothing is applied (the
     * core's `loadPose` contract).
     */
    fun load(session: ViewerSession, gridKey: String, username: String, presetName: String, dir: File = appDir()): Boolean {
        val text = readText(gridKey, username, presetName, dir) ?: return false
        return session.loadPose(xml = text)
    }

    /** Delete the pose file + the in-session preset of the same name. False when there was no file. */
    fun delete(session: ViewerSession, gridKey: String, username: String, presetName: String, dir: File = appDir()): Boolean {
        val removed = runCatching { poseFile(gridKey, username, presetName, dir).delete() }.getOrDefault(false)
        session.deletePoserPreset(presetName)
        return removed
    }
}

/**
 * The Poser panel: the bone picker + the per-joint editor + mirror/clone/
 * swap + undo/redo/T-pose + pose files + the legacy pose animation.
 * [refresh] re-reads the session after any action or login.
 */
class PoserPanel(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val groupCombo = PcAccessibleControls.accessibleComboBox<String>("Group")
    private val boneListModel = DefaultListModel<String>()
    private val boneList = JList(boneListModel)
    private val currentLabel = JLabel("Select a bone.")
    private val rotXSpinner = PcAccessibleControls.accessibleSpinner("Rotation, X", SpinnerNumberModel(0, -180, 180, 5))
    private val rotYSpinner = PcAccessibleControls.accessibleSpinner("Rotation, Y", SpinnerNumberModel(0, -180, 180, 5))
    private val rotZSpinner = PcAccessibleControls.accessibleSpinner("Rotation, Z", SpinnerNumberModel(0, -180, 180, 5))
    private val zeroBaseBox = JCheckBox("Zero-base (absolute rotation)")
    private val applyRotButton = JButton("Apply rotation")
    private val posXField = PcAccessibleControls.accessibleTextField("Position delta, X", columns = 6)
    private val posYField = PcAccessibleControls.accessibleTextField("Position delta, Y", columns = 6)
    private val posZField = PcAccessibleControls.accessibleTextField("Position delta, Z", columns = 6)
    private val applyPosButton = JButton("Apply position")
    private val clearPosButton = JButton("Clear position")
    private val scaleXField = PcAccessibleControls.accessibleTextField("Scale delta, X", columns = 6)
    private val scaleYField = PcAccessibleControls.accessibleTextField("Scale delta, Y", columns = 6)
    private val scaleZField = PcAccessibleControls.accessibleTextField("Scale delta, Z", columns = 6)
    private val applyScaleButton = JButton("Apply scale")
    private val clearScaleButton = JButton("Clear scale")
    private val clearJointButton = JButton("Clear joint")
    private val fromCombo = PcAccessibleControls.accessibleComboBox<String>("From bone")
    private val toCombo = PcAccessibleControls.accessibleComboBox<String>("To bone")
    private val mirrorButton = JButton("Mirror")
    private val cloneButton = JButton("Clone")
    private val swapButton = JButton("Swap")
    private val undoButton = JButton("Undo")
    private val redoButton = JButton("Redo")
    private val tposeButton = JButton("T-pose")
    private val captureButton = JButton("Capture motion states")
    private val poseNameField = PcAccessibleControls.accessibleTextField("Pose", columns = 18)
    private val savePoseButton = JButton("Save pose")
    private val loadPoseButton = JButton("Load pose")
    private val deletePoseButton = JButton("Delete pose")
    private val presetListModel = DefaultListModel<String>()
    private val presetList = JList(presetListModel)
    private val legacyField = PcAccessibleControls.accessibleTextField("Legacy pose animation UUID", columns = 36)
    private val setLegacyButton = JButton("Set pose animation")
    private val clearLegacyButton = JButton("Clear pose animation")
    private val extentsLabel = JLabel("Log in to see posed extents.")
    private val refreshExtentsButton = JButton("Refresh extents")
    private val refreshButton = JButton("Refresh")
    private val statusLabel = JLabel("Poser poses your own avatar, bone by bone (Firestorm's Poser).")

    private var selectedBone: String? = null

    init {
        val groups = listOf("All") + AvatarSkeleton.BONE_TABLE.map { it.group }.distinct().sorted() + "Collision volumes"
        groups.forEach { groupCombo.addItem(it) }
        AvatarSkeleton.BONE_TABLE.map { it.name }.sorted().forEach { fromCombo.addItem(it); toCombo.addItem(it) }
        boneList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        presetList.selectionMode = ListSelectionModel.SINGLE_SELECTION

        val left = JPanel(BorderLayout())
        val groupRow = PcAccessibleControls.accessibleFormRow("Group:", groupCombo)
        left.add(groupRow, BorderLayout.NORTH)
        left.add(JScrollPane(boneList), BorderLayout.CENTER)
        add(left, BorderLayout.WEST)

        val center = JPanel(BorderLayout())
        val editor = JPanel(FlowLayout(FlowLayout.LEFT))
        editor.add(currentLabel)
        center.add(editor, BorderLayout.NORTH)
        val forms = JPanel(FlowLayout(FlowLayout.LEFT))
        val rotLabel = JLabel("Rotation deg X/Y/Z:")
        PcAccessibleControls.applyMultiPartLabels(
            "Rotation",
            listOf("X" to rotXSpinner, "Y" to rotYSpinner, "Z" to rotZSpinner),
            groupLabelComponent = rotLabel,
        )
        forms.add(rotLabel)
        forms.add(rotXSpinner)
        forms.add(rotYSpinner)
        forms.add(rotZSpinner)
        forms.add(zeroBaseBox)
        forms.add(applyRotButton)
        val posLabel = JLabel("Position delta m X/Y/Z:")
        PcAccessibleControls.applyMultiPartLabels(
            "Position delta",
            listOf("X" to posXField, "Y" to posYField, "Z" to posZField),
            groupLabelComponent = posLabel,
        )
        forms.add(posLabel)
        forms.add(posXField)
        forms.add(posYField)
        forms.add(posZField)
        forms.add(applyPosButton)
        forms.add(clearPosButton)
        val scaleLabel = JLabel("Scale delta X/Y/Z (saved, NOT rendered):")
        PcAccessibleControls.applyMultiPartLabels(
            "Scale delta",
            listOf("X" to scaleXField, "Y" to scaleYField, "Z" to scaleZField),
            groupLabelComponent = scaleLabel,
        )
        forms.add(scaleLabel)
        forms.add(scaleXField)
        forms.add(scaleYField)
        forms.add(scaleZField)
        forms.add(applyScaleButton)
        forms.add(clearScaleButton)
        forms.add(clearJointButton)
        center.add(forms, BorderLayout.CENTER)
        val ops = JPanel(FlowLayout(FlowLayout.LEFT))
        ops.add(PcAccessibleControls.accessibleLabel("From:", fromCombo, "From bone"))
        ops.add(fromCombo)
        ops.add(PcAccessibleControls.accessibleLabel("To:", toCombo, "To bone"))
        ops.add(toCombo)
        ops.add(mirrorButton)
        ops.add(cloneButton)
        ops.add(swapButton)
        ops.add(undoButton)
        ops.add(redoButton)
        ops.add(tposeButton)
        ops.add(captureButton)
        center.add(ops, BorderLayout.SOUTH)
        add(center, BorderLayout.CENTER)

        val right = JPanel(BorderLayout())
        val poseRow = PcAccessibleControls.accessibleFormRow(
            "Pose:",
            poseNameField,
            savePoseButton,
            loadPoseButton,
            deletePoseButton,
        )
        right.add(poseRow, BorderLayout.NORTH)
        right.add(JScrollPane(presetList), BorderLayout.CENTER)
        val legacyRow = PcAccessibleControls.accessibleFormRow(
            "Legacy pose animation UUID:",
            legacyField,
            setLegacyButton,
            clearLegacyButton,
        )
        val extentsRow = JPanel(FlowLayout(FlowLayout.LEFT))
        extentsRow.add(extentsLabel)
        extentsRow.add(refreshExtentsButton)
        val footer = JPanel(BorderLayout())
        footer.add(legacyRow, BorderLayout.NORTH)
        footer.add(extentsRow, BorderLayout.CENTER)
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT))
        statusRow.add(statusLabel)
        statusRow.add(refreshButton)
        footer.add(statusRow, BorderLayout.SOUTH)
        right.add(footer, BorderLayout.SOUTH)
        add(right, BorderLayout.EAST)

        groupCombo.addActionListener { refillBones() }
        boneList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                selectedBone = boneList.selectedValue
                updateCurrent()
            }
        }
        applyRotButton.addActionListener { applyRotation() }
        applyPosButton.addActionListener { applyPosition() }
        clearPosButton.addActionListener { clearChannel("position") }
        applyScaleButton.addActionListener { applyScale() }
        clearScaleButton.addActionListener { clearChannel("scale") }
        clearJointButton.addActionListener {
            val joint = selectedBone ?: run { onStatus("Select a bone first"); return@addActionListener }
            val cleared = session.clearPoserJoint(jointName = joint)
            updateCurrent()
            refreshExtents()
            onStatus(if (cleared) "Cleared the override on $joint" else "$joint had no override to clear")
        }
        mirrorButton.addActionListener { pairOp("mirror") }
        cloneButton.addActionListener { pairOp("clone") }
        swapButton.addActionListener { pairOp("swap") }
        undoButton.addActionListener {
            val undone = session.undoPoserChange()
            updateCurrent()
            refreshExtents()
            onStatus(if (undone) "Undid the last poser change" else "Nothing to undo")
        }
        redoButton.addActionListener {
            val redone = session.redoPoserChange()
            updateCurrent()
            refreshExtents()
            onStatus(if (redone) "Redid the undone poser change" else "Nothing to redo")
        }
        tposeButton.addActionListener {
            session.poserToRest()
            updateCurrent()
            refreshExtents()
            onStatus("T-pose applied — every bone at its rest rotation. Undo history cleared.")
        }
        captureButton.addActionListener {
            session.capturePoseMotionStates()
            val states = session.poseMotionStates()
            onStatus(
                if (states.isEmpty()) "No animations playing to capture — start an animation first, then capture."
                else "Captured ${states.size} posing animation(s) — the next pose save carries them.",
            )
        }
        savePoseButton.addActionListener {
            val name = poseNameField.text.trim()
            if (name.isEmpty()) {
                onStatus("Type a pose name first")
                return@addActionListener
            }
            if (PoseStore.save(session, gridKey, username, name)) {
                refreshPresets()
                onStatus("Saved pose \"$name\" (file + in-session preset)")
            } else {
                onStatus("Could not save pose \"$name\"")
            }
        }
        loadPoseButton.addActionListener {
            val name = poseNameField.text.trim().ifEmpty { presetList.selectedValue }
            if (name.isNullOrEmpty()) {
                onStatus("Type a pose name or select one from the list")
                return@addActionListener
            }
            if (PoseStore.load(session, gridKey, username, name)) {
                poseNameField.text = name
                updateCurrent()
                refreshExtents()
                onStatus("Loaded pose \"$name\"")
            } else {
                onStatus("Could not load pose \"$name\" — no file, or not a pose record; nothing applied")
            }
        }
        deletePoseButton.addActionListener {
            val name = poseNameField.text.trim().ifEmpty { presetList.selectedValue }
            if (name.isNullOrEmpty()) {
                onStatus("Type a pose name or select one from the list")
                return@addActionListener
            }
            if (PoseStore.delete(session, gridKey, username, name)) {
                refreshPresets()
                onStatus("Deleted pose \"$name\"")
            } else {
                onStatus("No saved pose \"$name\" to delete")
            }
        }
        presetList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) presetList.selectedValue?.let { poseNameField.text = it }
        }
        setLegacyButton.addActionListener {
            val id = runCatching { Uuid.fromString(legacyField.text.trim()) }.getOrNull()
            if (id == null) {
                onStatus("That is not a valid animation UUID")
                return@addActionListener
            }
            session.setLegacyPoseAnimation(id)
            refreshLegacy()
            onStatus("Legacy pose animation set to $id (the previous pose animation was stopped first)")
        }
        clearLegacyButton.addActionListener {
            session.setLegacyPoseAnimation(null)
            refreshLegacy()
            onStatus("Legacy pose animation cleared (stopped)")
        }
        refreshExtentsButton.addActionListener { refreshExtents() }
        refreshButton.addActionListener { refresh() }
        refillBones()
        refresh()
    }

    private fun selfId(): Uuid? = session.selfId

    private fun refillBones() {
        val group = groupCombo.selectedItem as? String ?: "All"
        val names = when (group) {
            "All" -> AvatarSkeleton.BONE_TABLE.map { it.name }
            "Collision volumes" -> AvatarSkeleton.COLLISION_VOLUME_NAMES.toList()
            else -> AvatarSkeleton.BONE_TABLE.filter { it.group == group }.map { it.name }
        }.sorted()
        boneListModel.clear()
        names.forEach { boneListModel.addElement(it) }
    }

    private fun applyRotation() {
        val joint = selectedBone ?: run { onStatus("Select a bone first"); return }
        val quat = mayaQuatXyz(
            Vec3(
                (rotXSpinner.value as Number).toFloat(),
                (rotYSpinner.value as Number).toFloat(),
                (rotZSpinner.value as Number).toFloat(),
            ),
        )
        val ok = session.setPoserJointRotation(
            jointName = joint,
            delta = quat,
            zeroBase = zeroBaseBox.isSelected,
        )
        updateCurrent()
        refreshExtents()
        onStatus(
            if (ok) "Set $joint rotation to ${formatQuat(quat)}" +
                (if (zeroBaseBox.isSelected) " (zero-base: absolute, not on top of the animation)" else "") +
                " — the pose settles over ~4 s"
            else "$joint is not a known bone — nothing set",
        )
    }

    private fun parseVec3Fields(x: JTextField, y: JTextField, z: JTextField): Vec3? {
        val xv = x.text.trim().toFloatOrNull() ?: return null
        val yv = y.text.trim().toFloatOrNull() ?: return null
        val zv = z.text.trim().toFloatOrNull() ?: return null
        return Vec3(xv, yv, zv)
    }

    private fun applyPosition() {
        val joint = selectedBone ?: run { onStatus("Select a bone first"); return }
        val delta = parseVec3Fields(posXField, posYField, posZField)
            ?: run { onStatus("Position needs three numbers (metres) — blank is not a delta"); return }
        val ok = session.setPoserJointPosition(jointName = joint, delta = delta)
        updateCurrent()
        refreshExtents()
        onStatus(if (ok) "Set $joint position delta to ${formatVec3(delta)}" else "$joint is not a known bone — nothing set")
    }

    private fun applyScale() {
        val joint = selectedBone ?: run { onStatus("Select a bone first"); return }
        val delta = parseVec3Fields(scaleXField, scaleYField, scaleZField)
            ?: run { onStatus("Scale needs three numbers — blank is not a delta"); return }
        val ok = session.setPoserJointScale(jointName = joint, delta = delta)
        updateCurrent()
        onStatus(
            if (ok) "Set $joint scale delta to ${formatVec3(delta)} — saved with the pose, NOT rendered (JointPose has no scale channel)"
            else "$joint is not a known bone — nothing set",
        )
    }

    private fun clearChannel(channel: String) {
        val joint = selectedBone ?: run { onStatus("Select a bone first"); return }
        val ok = when (channel) {
            "position" -> session.setPoserJointPosition(jointName = joint, delta = null)
            else -> session.setPoserJointScale(jointName = joint, delta = null)
        }
        updateCurrent()
        if (channel == "position") refreshExtents()
        onStatus(if (ok) "Cleared the $channel delta on $joint" else "$joint is not a known bone — nothing cleared")
    }

    private fun pairOp(op: String) {
        val from = fromCombo.selectedItem as? String ?: return
        val to = toCombo.selectedItem as? String ?: return
        val ok = when (op) {
            "mirror" -> session.mirrorPoserJointTo(fromJoint = from, toJoint = to)
            "clone" -> session.clonePoserJointTo(fromJoint = from, toJoint = to)
            else -> session.swapPoserJoints(aJoint = from, bJoint = to)
        }
        updateCurrent()
        refreshExtents()
        val verb = when (op) {
            "mirror" -> "Mirrored $from onto $to (reflected)"
            "clone" -> "Cloned $from onto $to"
            else -> "Swapped $from and $to"
        }
        onStatus(if (ok) verb else "That pair was refused — unknown bone name; nothing changed")
    }

    /** The selected joint's current override, as one human line. */
    private fun updateCurrent() {
        val joint = selectedBone
        val self = selfId()
        if (joint == null || self == null) {
            currentLabel.text = if (joint == null) "Select a bone." else "Log in to pose."
            return
        }
        val override = session.poser.sessionOrNull(self)?.overrides?.get(joint)
        currentLabel.text = if (override == null) {
            "$joint — no override."
        } else {
            "$joint — rotation ${formatQuat(override.rotationDelta)}" +
                (override.positionDelta?.let { " position ${formatVec3(it)}" } ?: "") +
                (override.scaleDelta?.let { " scale ${formatVec3(it)} (saved, not rendered)" } ?: "") +
                (if (override.zeroBase) " zero-base" else "")
        }
    }

    private fun refreshLegacy() {
        val current = session.legacyPoseAnimation()
        legacyField.text = current?.toString() ?: ""
        statusLabel.text = if (current == null) {
            "No legacy pose animation playing."
        } else {
            "Legacy pose animation $current playing."
        }
    }

    /** The posed extents readout — the bridge's visible proof a pose took effect. */
    private fun refreshExtents() {
        val self = selfId() ?: run {
            extentsLabel.text = "Log in to see posed extents."
            return
        }
        val box = runCatching { session.avatarSpatialExtents(self) }.getOrNull()
        extentsLabel.text = if (box == null) {
            "Posed extents unavailable."
        } else {
            "Posed extents min ${formatVec3(box.min)} max ${formatVec3(box.max)} — compare with rest: T-pose returns these to the rest values."
        }
    }

    private fun refreshPresets() {
        val names = (PoseStore.listNames(gridKey, username) + session.poserPresets()).distinct().sorted()
        val selected = presetList.selectedValue
        presetListModel.clear()
        names.forEach { presetListModel.addElement(it) }
        if (selected != null && names.contains(selected)) presetList.setSelectedValue(selected, true)
    }

    /** Re-read the session into every control. */
    fun refresh() {
        SwingUtilities.invokeLater {
            updateCurrent()
            refreshPresets()
            refreshLegacy()
            refreshExtents()
            val self = selfId()
            val posing = self != null && session.isPosing(self)
            val count = self?.let { session.poser.sessionOrNull(it)?.overrides?.size } ?: 0
            statusLabel.text = when {
                self == null -> "Log in to pose your avatar."
                posing -> "Posing — $count joint(s) overridden."
                else -> "Poser poses your own avatar, bone by bone (Firestorm's Poser)."
            }
        }
    }
}
