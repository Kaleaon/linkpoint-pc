package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.mode.CameraOffset
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraPreset
import app.linkpoint.core.scene.CameraPresetSettings
import app.linkpoint.core.scene.CameraState
import app.linkpoint.core.scene.LeapCameraApi
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlin.math.PI

/**
 * U-61 camera presets + LEAP-style camera API — the bridge app's shell-side piece.
 *
 * The core owns the preset values, the resolve math, the settings format
 * and the reply shape (base remote main fe95aaba, local c32d129, tree
 * 9e63fb91 — `scene/Camera.kt`, `scene/LeapCamera.kt`, `ViewerSession.kt`
 * camera verbs). This file owns only what a shell must own: the
 * per-account camera-presets file on disk, the bridge-side port of the
 * preset data + resolve math (the values below are pinned verbatim from
 * that core tree — the selftest asserts the port equals the core, so a
 * drift in either place fails loudly instead of silently), the pure
 * helpers the panel and the selftest share, and the bridge app's camera
 * panel — the preset picker, custom save/apply/delete/reset, and the
 * LEAP `getCamera` read-out, wired to the live session and driving the
 * 3D view's orbit camera + projection FoV.
 *
 * WinUI 3 shell position: the native shell's camera floater + FoV slider
 * are the follow-up (u61-camera-presets-ui-spec.md) — this Swing panel is
 * their parity reference, not a second camera shell to duplicate. When the
 * WinUI shell gains its session window, this panel translates to Windows
 * parameters (mouse/keyboard, multi-window desktop UI, menu bar); until
 * then the WinUI side is the [FilamentCameraSpec] note below, not a build.
 * E-1 sun/moon light stays a separate chunk (not folded in).
 *
 * Honest limits (from the core landing record — never faked here):
 * - Kokua's five extra presets (Left/Right/Top/FPS/Nearer) are UNPINNED
 *   — never invented; this panel offers only the six value-pinned
 *   built-ins plus the user's own customs.
 * - The LEAP transport (child process, stdin/stdout LLSD pumps) does not
 *   exist — [LeapCameraApi] is a read-out surface only; this panel shows
 *   the reply, it does not serve a LEAP client.
 * - The orbit controller is U-66's job: applying a preset sets the 3D
 *   view's camera once; the orbit drag/wheel controls keep working
 *   afterwards and are not locked to the preset.
 * - setCameraParams / removeCameraParams (follow-cam, permission-gated)
 *   are not in scope and are not offered.
 * - The viewer's live camera adds mThirdPersonHeadOffset on top of the
 *   frame centre; the core resolve starts from the avatar root position
 *   and so does this port — the shell refines with head height later.
 */

// ---- The bridge-side port of the preset data + resolve math ----------------

/**
 * The six value-pinned built-ins, verbatim from the core tree
 * (official viewer preset files at cf586871 + Penny Patton's
 * over-the-shoulder table, Inara tutorial). The core's companion holds
 * the same values; these are the bridge's own copy so the Windows shell
 * does not depend on the live base checkout's contents for its camera
 * behaviour — the selftest's drift-guard checks assert the two copies
 * agree on every field.
 *
 * Offsets are in the avatar's frame: x = forward axis (negative =
 * behind the avatar), y = side (positive = left), z = up.
 */
object BridgeCameraPresets {
    /** The official `CameraAngle` — 60° in radians (F32 value from the preset files). */
    const val DEFAULT_FOV_RADIANS: Float = 1.047197551f

    /** The official `CameraOffsetScale` default. */
    const val DEFAULT_OFFSET_SCALE: Float = 1.0f

    /** The official `CameraZoomFraction` from the preset files. */
    const val DEFAULT_ZOOM_FRACTION: Float = 0.90322577953338623f

    /** The default active preset — the official `PresetCameraActive` default. */
    const val DEFAULT_ACTIVE_NAME: String = "Rear View"

    /** Front View — official preset file `Front.xml` at cf586871. */
    val FRONT: CameraPreset = CameraPreset(
        name = "Front View",
        cameraOffset = CameraOffset(2.2f, 0.0f, 0.0f),
        focusOffset = CameraOffset(0.0f, 0.0f, 0.0f),
    )

    /** Rear View — official preset file `Rear.xml` at cf586871. */
    val REAR: CameraPreset = CameraPreset(
        name = "Rear View",
        cameraOffset = CameraOffset(-3.0f, 0.0f, 0.75f),
        focusOffset = CameraOffset(1.0f, 0.0f, 1.0f),
    )

    /** Side View — official preset file `Side.xml` at cf586871. */
    val SIDE: CameraPreset = CameraPreset(
        name = "Side View",
        cameraOffset = CameraOffset(-1.0f, 0.7f, 0.5f),
        focusOffset = CameraOffset(1.5f, 0.7f, 1.0f),
    )

    /** Over the shoulder, left — Penny Patton (Inara tutorial), scale 1.5. */
    val OVER_SHOULDER_LEFT: CameraPreset = CameraPreset(
        name = "Over the Shoulder — Left",
        cameraOffset = CameraOffset(-2.0f, 0.4f, -0.2f),
        focusOffset = CameraOffset(0.9f, 0.7f, 0.2f),
        offsetScale = 1.5f,
    )

    /** Over the shoulder, centre — Penny Patton (Inara tutorial), scale 1.5. */
    val OVER_SHOULDER_CENTRE: CameraPreset = CameraPreset(
        name = "Over the Shoulder — Centre",
        cameraOffset = CameraOffset(-2.0f, 0.0f, -0.2f),
        focusOffset = CameraOffset(0.9f, 0.0f, 0.2f),
        offsetScale = 1.5f,
    )

    /** Over the shoulder, right — Penny Patton (Inara tutorial), scale 1.5. */
    val OVER_SHOULDER_RIGHT: CameraPreset = CameraPreset(
        name = "Over the Shoulder — Right",
        cameraOffset = CameraOffset(-2.0f, -0.4f, -0.2f),
        focusOffset = CameraOffset(0.9f, -0.7f, 0.2f),
        offsetScale = 1.5f,
    )

    /** The six value-pinned built-ins (3 official + 3 Penny Patton). */
    val BUILT_INS: List<CameraPreset> = listOf(
        FRONT, REAR, SIDE,
        OVER_SHOULDER_LEFT, OVER_SHOULDER_CENTRE, OVER_SHOULDER_RIGHT,
    )

    /** Looks a built-in up by name (exact, then case-insensitive). */
    fun builtInByName(name: String): CameraPreset? =
        BUILT_INS.firstOrNull { it.name == name }
            ?: BUILT_INS.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /**
     * Resolves [preset] into a [CameraState] for an avatar at
     * [avatarPosition] facing [avatarRotation] — the viewer's
     * third-person math (`llagentcamera.cpp` 26.5.1,
     * `calcCameraPositionTargetGlobal`): focus = avatar position +
     * rotated focus offset, **unscaled**; camera = focus + rotated
     * camera offset × zoomFraction × offsetScale; the camera looks at
     * the focus. This is the port of `CameraPreset.resolve` — same
     * formula, same order, same constants.
     */
    fun resolve(preset: CameraPreset, avatarPosition: Vec3, avatarRotation: Quat): CameraState {
        val focus = avatarPosition + avatarRotation.rotate(preset.focusOffset.toVec3())
        val offset = avatarRotation.rotate(preset.cameraOffset.toVec3() * (preset.zoomFraction * preset.offsetScale))
        val position = focus + offset
        return CameraState(
            position = position,
            rotation = CameraState.lookAt(position, focus),
            focus = focus,
            fovRadians = preset.fovRadians,
            mode = CameraMode.ThirdPerson,
        )
    }

    private fun CameraOffset.toVec3() = Vec3(x, y, z)
}

// ---- The per-account camera-presets file store (D56.5/D59.6) ---------------

/**
 * The shell's per-account camera-presets file, next to the app (the same
 * home AppConfig, MacroStore and TextModeStore use). The file carries the
 * core's `# linkpoint-camera-presets v1` format verbatim — the core owns
 * the format, the shell owns the path.
 */
object CameraPresetStore {
    const val SETTINGS_FILE_NAME = "linkpoint-camera-presets.txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(dir: File = appDir()): File = File(dir, SETTINGS_FILE_NAME)

    /** Missing or unreadable settings fail safe to the core defaults (Rear View, no customs). */
    fun loadSettings(dir: File = appDir()): CameraPresetSettings {
        val text = runCatching { settingsFile(dir).readText() }.getOrNull() ?: return CameraPresetSettings.DEFAULT
        return CameraPresetSettings.parse(text)
    }

    fun saveSettings(settings: CameraPresetSettings, dir: File = appDir()) {
        runCatching { settingsFile(dir).writeText(settings.serialize()) }
    }
}

// ---- Pure helpers shared by the panel and the selftest ---------------------

/** One-decimal degrees for a field-of-view in radians (the panel + readout show degrees; the math stays radians). */
fun fovDegrees(fovRadians: Float): Float = (fovRadians * 180f / PI.toFloat())

/** Parses a "x, y, z" offset the user typed; null when it is not three finite numbers. */
fun parseCameraOffset(text: String): CameraOffset? {
    val parts = text.split(',').map { it.trim().toFloatOrNull() ?: return null }
    if (parts.size != 3 || parts.any { !it.isFinite() }) return null
    return CameraOffset(parts[0], parts[1], parts[2])
}

/** One vector, two decimals — the read-out format, shared so the panel and the selftest print the same line. */
fun formatVec3(v: Vec3): String = "(%.2f, %.2f, %.2f)".format(v.x, v.y, v.z)

/** One quaternion, two decimals, [x, y, z, w] order — the LEAP reply order. */
fun formatQuat(q: Quat): String = "[%.2f, %.2f, %.2f, %.2f]".format(q.x, q.y, q.z, q.w)

/** The live camera state as one human line: position, focus, FoV, mode. */
fun formatCameraReadout(state: CameraState): String =
    "position ${formatVec3(state.position)} · focus ${formatVec3(state.focus)} · " +
        "FoV %.1f° (%.4f rad) · %s".format(fovDegrees(state.fovRadians), state.fovRadians, state.mode)

/**
 * The LEAP `getCamera` reply map as read-only lines — the exact keys the
 * official viewer replies with (`position`, `rotation` [x, y, z, w],
 * `fov` in radians, `focus_position`), agent coordinates, reals as
 * Double. Read-only: this panel never sends a LEAP request, it only
 * shows what the session's current camera state would answer.
 */
fun formatLeapCameraReply(reply: Map<String, Any?>): String {
    fun vec(key: String): String {
        val list = reply[key] as? List<*> ?: return "?"
        if (list.size != 3) return "?"
        val nums = list.map { (it as? Number)?.toDouble() ?: return "?" }
        return "(%.2f, %.2f, %.2f)".format(nums[0], nums[1], nums[2])
    }
    fun quat(key: String): String {
        val list = reply[key] as? List<*> ?: return "?"
        if (list.size != 4) return "?"
        val nums = list.map { (it as? Number)?.toDouble() ?: return "?" }
        return "[%.2f, %.2f, %.2f, %.2f]".format(nums[0], nums[1], nums[2], nums[3])
    }
    val fov = (reply["fov"] as? Number)?.toDouble()
    return buildString {
        appendLine("LLAgent getCamera — read-only (the LEAP transport does not exist in this build):")
        appendLine("  position       ${vec("position")}")
        appendLine("  rotation       ${quat("rotation")}")
        appendLine("  fov            ${if (fov == null) "?" else "%.4f rad (%.1f°)".format(fov, fov * 180.0 / PI)}")
        appendLine("  focus_position ${vec("focus_position")}")
    }.trimEnd()
}

// ---- The bridge app's camera panel -----------------------------------------

/**
 * The Camera tab: the U-61 preset UI over the live session.
 *
 * Picker: the six built-ins plus the user's customs (customs replace a
 * built-in of the same name — the official Save floater permits it;
 * Reset restores the defaults). Apply resolves the preset at the
 * avatar's live position + body yaw through the session, makes it
 * active, persists the file, and drives the 3D view through
 * [onCameraApplied] (the 3D view takes the resolved eye + focus + FoV
 * once; the orbit controls keep working afterwards — U-66 owns the
 * orbit controller, not this tab).
 *
 * Custom: name + camera offset + focus offset + FoV in degrees; Save
 * stores it (offset scale 1.0, zoom fraction the preset-file value —
 * the form does not expose them, the way the official Save floater
 * does not expose them either); Delete removes a custom only (built-ins
 * cannot be deleted — Reset restores a replaced default); Reset
 * restores Rear View active with no customs and re-resolves at the
 * avatar. Every failure the core reports arrives as a ViewerNotice in
 * the session window's status bar — this panel never invents its own
 * error text for a failed verb, and a bad form value disables Save
 * with the honest line instead of letting the click fail.
 *
 * LEAP read-out: the `getCamera` reply for the session's current camera
 * state, shown read-only with a Refresh button — the panel never sends
 * a LEAP request.
 */
class CameraPanel(
    private val session: ViewerSession,
    private val onCameraApplied: (CameraState) -> Unit = {},
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout()) {
    private val presetModel = DefaultListModel<String>()
    private val presetList = JList(presetModel)
    private val activeLabel = JLabel(" ")
    private val readoutArea = JTextArea(6, 60)

    private val customNameField = JTextField(28)
    private val customCameraField = JTextField("0, 0, 0", 18)
    private val customFocusField = JTextField("0, 0, 0", 18)
    private val customFovField = JTextField("60", 6)
    private val saveCustomButton = JButton("Save custom preset")
    private val customHintLabel = JLabel(" ")

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)

        // ---- Preset picker: built-ins + customs, Apply / Refresh ----
        val pickerPane = JPanel(BorderLayout())
        presetList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val pickerButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val applyButton = JButton("Apply preset")
        val deleteButton = JButton("Delete custom")
        val resetButton = JButton("Reset to defaults")
        val refreshButton = JButton("Refresh")
        pickerButtons.add(applyButton)
        pickerButtons.add(deleteButton)
        pickerButtons.add(resetButton)
        pickerButtons.add(refreshButton)
        pickerPane.add(JLabel("Camera presets (official viewer values + Penny Patton over-the-shoulder):"), BorderLayout.NORTH)
        pickerPane.add(JScrollPane(presetList), BorderLayout.CENTER)
        val pickerSouth = JPanel(BorderLayout())
        pickerSouth.add(pickerButtons, BorderLayout.NORTH)
        pickerSouth.add(activeLabel, BorderLayout.SOUTH)
        pickerPane.add(pickerSouth, BorderLayout.SOUTH)
        add(pickerPane)

        applyButton.addActionListener { applySelected() }
        deleteButton.addActionListener { deleteSelected() }
        resetButton.addActionListener { resetPresets() }
        refreshButton.addActionListener { refreshPresets() }

        // ---- Custom preset form: name + offsets + FoV ----
        val customPane = JPanel(FlowLayout(FlowLayout.LEFT))
        customPane.add(JLabel("Custom name:"))
        customPane.add(customNameField)
        customPane.add(JLabel("Camera offset x, y, z:"))
        customPane.add(customCameraField)
        customPane.add(JLabel("Focus offset x, y, z:"))
        customPane.add(customFocusField)
        customPane.add(JLabel("FoV°:"))
        customPane.add(customFovField)
        customPane.add(saveCustomButton)
        add(customPane)
        add(customHintLabel)

        saveCustomButton.addActionListener { saveCustom() }
        val formDocListener = object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = updateSaveState()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = updateSaveState()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = updateSaveState()
        }
        customNameField.document.addDocumentListener(formDocListener)
        customCameraField.document.addDocumentListener(formDocListener)
        customFocusField.document.addDocumentListener(formDocListener)
        customFovField.document.addDocumentListener(formDocListener)

        // ---- LEAP getCamera read-out (read-only) ----
        val leapPane = JPanel(BorderLayout())
        leapPane.add(JLabel("Live camera — LEAP getCamera read-out (read-only):"), BorderLayout.NORTH)
        readoutArea.isEditable = false
        leapPane.add(JScrollPane(readoutArea), BorderLayout.CENTER)
        val leapButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val refreshReadoutButton = JButton("Refresh read-out")
        leapButtons.add(refreshReadoutButton)
        leapPane.add(leapButtons, BorderLayout.SOUTH)
        add(leapPane)

        refreshReadoutButton.addActionListener { refreshReadout() }

        refreshPresets()
        refreshReadout()
        updateSaveState()
    }

    /** The selected preset name, or the active preset when nothing is selected. */
    private fun selectedName(): String? =
        presetList.selectedValue?.removeSuffix(" — active") ?: session.cameraPresetSettings.value.activeName

    private fun refreshPresets() {
        val settings = runCatching { session.cameraPresetSettings.value }.getOrNull()
            ?: CameraPresetSettings.DEFAULT
        val names = (BridgeCameraPresets.BUILT_INS.map { it.name } + settings.customs.map { it.name })
            .distinct()
        SwingUtilities.invokeLater {
            presetModel.clear()
            names.forEach { name ->
                presetModel.addElement(if (name == settings.activeName) "$name — active" else name)
            }
            presetList.setSelectedValue(
                names.firstOrNull { it == settings.activeName }?.let { "$it — active" },
                true,
            )
            activeLabel.text = "Active: ${settings.activeName} — " +
                formatCameraReadout(runCatching { session.cameraState.value }.getOrNull()
                    ?: CameraPresetSettings.DEFAULT_STATE)
        }
    }

    private fun refreshReadout() {
        val state = runCatching { session.cameraState.value }.getOrNull()
            ?: CameraPresetSettings.DEFAULT_STATE
        val reply = runCatching { session.leapCameraReply() }.getOrNull()
            ?: LeapCameraApi.getCameraReply(state)
        SwingUtilities.invokeLater {
            readoutArea.text = formatCameraReadout(state) + "\n\n" + formatLeapCameraReply(reply)
        }
    }

    /** Persists the session's current settings to the per-account file. */
    private fun persist() {
        runCatching { session.cameraPresetSettings.value }.onSuccess { settings ->
            CameraPresetStore.saveSettings(settings)
        }
    }

    private fun applySelected() {
        val name = selectedName() ?: run {
            onStatus("Pick a preset first.")
            return
        }
        val applied = runCatching { session.applyCameraPreset(name) }.getOrElse { e ->
            onStatus(e.message ?: e.javaClass.simpleName)
            return
        }
        if (!applied) {
            onStatus("No camera preset named \"$name\".")
            return
        }
        persist()
        runCatching { session.cameraState.value }.onSuccess { onCameraApplied(it) }
        refreshPresets()
        refreshReadout()
        onStatus("Camera preset \"$name\" applied.")
    }

    private fun deleteSelected() {
        val name = selectedName() ?: run {
            onStatus("Pick a preset first.")
            return
        }
        val deleted = runCatching { session.deleteCameraPreset(name) }.getOrElse { e ->
            onStatus(e.message ?: e.javaClass.simpleName)
            return
        }
        if (!deleted) {
            onStatus("Built-in camera presets can't be deleted — Reset restores the defaults.")
            return
        }
        persist()
        refreshPresets()
        refreshReadout()
        onStatus("Deleted custom preset \"$name\".")
    }

    private fun resetPresets() {
        runCatching { session.resetCameraPresets() }.onFailure { e ->
            onStatus(e.message ?: e.javaClass.simpleName)
            return
        }
        persist()
        runCatching { session.cameraState.value }.onSuccess { onCameraApplied(it) }
        refreshPresets()
        refreshReadout()
        onStatus("Camera presets reset — Rear View active.")
    }

    /** Whether the custom form parses: a non-blank name, two "x, y, z" offsets, a finite FoV in degrees. */
    private fun customFormValid(): Boolean {
        if (customNameField.text.trim().isEmpty()) return false
        if (parseCameraOffset(customCameraField.text) == null) return false
        if (parseCameraOffset(customFocusField.text) == null) return false
        val fov = customFovField.text.trim().toFloatOrNull() ?: return false
        return fov.isFinite() && fov > 0f && fov < 180f
    }

    private fun updateSaveState() {
        val nameOk = customNameField.text.trim().isNotEmpty()
        val camOk = parseCameraOffset(customCameraField.text) != null
        val focusOk = parseCameraOffset(customFocusField.text) != null
        val fov = customFovField.text.trim().toFloatOrNull()
        val fovOk = fov != null && fov.isFinite() && fov > 0f && fov < 180f
        saveCustomButton.isEnabled = nameOk && camOk && focusOk && fovOk
        customHintLabel.text = when {
            !nameOk -> "Give the custom preset a name first."
            !camOk -> "Camera offset must be three numbers, like \"-3, 0, 0.75\"."
            !focusOk -> "Focus offset must be three numbers, like \"1, 0, 1\"."
            !fovOk -> "FoV must be a number of degrees between 0 and 180."
            else -> "Saving a built-in name replaces that built-in — Reset restores it."
        }
    }

    private fun saveCustom() {
        if (!customFormValid()) {
            updateSaveState()
            return
        }
        val name = customNameField.text.trim()
        val cameraOffset = parseCameraOffset(customCameraField.text)!!
        val focusOffset = parseCameraOffset(customFocusField.text)!!
        val fovDegreesValue = customFovField.text.trim().toFloat()
        val preset = CameraPreset(
            name = name,
            cameraOffset = cameraOffset,
            focusOffset = focusOffset,
            fovRadians = fovDegreesValue * PI.toFloat() / 180f,
            offsetScale = BridgeCameraPresets.DEFAULT_OFFSET_SCALE,
            zoomFraction = BridgeCameraPresets.DEFAULT_ZOOM_FRACTION,
        )
        val saved = runCatching { session.saveCameraPreset(preset) }.getOrElse { e ->
            onStatus(e.message ?: e.javaClass.simpleName)
            return
        }
        if (!saved) {
            onStatus("Camera preset needs a name.")
            return
        }
        persist()
        refreshPresets()
        onStatus("Saved custom preset \"$name\".")
    }
}

/**
 * WinUI 3 Filament camera — SPEC ONLY, not implemented. The bridge
 * renderer is forward GL; the WinUI 3 shell is Filament on Vulkan, and
 * its camera floater is where this preset piece lands for real on
 * Windows. No MSVC / WinUI compile exists in this sandbox, so this
 * object pins the translation instead of code:
 *
 * - Same preset data, same resolve: [BridgeCameraPresets.BUILT_INS]
 *   and [BridgeCameraPresets.resolve] feed the Filament `Camera`
 *   (eye = resolved position, lookAt the resolved focus, vertical FoV
 *   = the preset's `fovRadians` — 60° by default); the same per-account
 *   `# linkpoint-camera-presets v1` file, the shell's path, the core's
 *   format.
 * - Same picker: the floater lists Front / Side / Rear + Penny Patton
 *   Left / Centre / Right + the user's customs, with Apply / Save /
 *   Delete / Reset — the same verbs the session exposes, translated to
 *   WinUI 3 controls (see u61-camera-presets-ui-spec.md for the floater
 *   + FoV slider layout; the slider is the FoV follow-up, not this
 *   chunk).
 * - Same read-out: the floater's debug line shows the LEAP `getCamera`
 *   reply (position / rotation / fov / focus_position) read-only, the
 *   same shape [formatLeapCameraReply] prints here.
 * - The same honest limits hold: Kokua's five extra presets stay
 *   unpinned (never invented), the LEAP transport does not exist, the
 *   orbit controller is U-66's job, and the live camera's
 *   mThirdPersonHeadOffset is not modelled.
 */
object FilamentCameraSpec {
    /** The WinUI 3 floater uses the same default FoV as the bridge port. */
    const val DEFAULT_FOV_RADIANS: Float = BridgeCameraPresets.DEFAULT_FOV_RADIANS

    /** The WinUI 3 floater uses the same default active preset as the bridge port. */
    const val DEFAULT_ACTIVE_NAME: String = BridgeCameraPresets.DEFAULT_ACTIVE_NAME
}
