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
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlin.math.PI
import kotlin.math.roundToInt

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
 * Mirror cycle 11 (U-61 CAMERA FLOATER + FoV SLIDER, the shell-side
 * follow-up) extends this panel into the floater's parity reference:
 * zoom + FoV sliders as preset editors, Esc edit-cancel snapping to the
 * selected preset's saved values, a current-pose readout + mode row, and
 * the LEAP `getCamera` read-only line — all against the session verbs
 * cycle 9 wired. The WinUI 3 floater position is recorded spec-only in
 * [FilamentCameraSpec] (child `Window` + a CAMERA button in the session
 * window's header action row, D-U61-UI-1) — no second console/panel is
 * built here; the WinUI floater itself is still pending Joe's PC run.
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

    fun settingsFile(dir: File = AtomicFiles.appDir()): File = File(dir, SETTINGS_FILE_NAME)

    /** Missing or unreadable settings fail safe to the core defaults (Rear View, no customs). */
    fun loadSettings(dir: File = AtomicFiles.appDir()): CameraPresetSettings {
        val text = AtomicFiles.readTextOrNull(settingsFile(dir)) ?: return CameraPresetSettings.DEFAULT
        return CameraPresetSettings.parse(text)
    }

    fun saveSettings(settings: CameraPresetSettings, dir: File = AtomicFiles.appDir()) {
        AtomicFiles.writeText(settingsFile(dir), settings.serialize())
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

// ---- The floater follow-up (mirror cycle 11): preset editor ---------------

/**
 * The slider bounds for the preset editors — the ONE named place the
 * range lives, so the open pin is visible instead of scattered literals.
 *
 * OPEN (O-U61-UI-3): the official / Catznip slider ranges are unpinned
 * in every source this spec could reach, so these bounds are provisional
 * placeholders, never pinned values. They only have to hold the pinned
 * defaults (zoom 0.90322577953338623, FoV 60°) with room to edit either
 * way; the follow-up pins them from Catznip R13 or
 * `llfloatercamerapresets.cpp` and changes exactly these constants.
 * The sliders are 0..[STEPS] integer positions mapped linearly onto the
 * range, so a bound change never touches the panel code.
 */
object CameraSliderRange {
    const val ZOOM_MIN: Float = 0.1f
    const val ZOOM_MAX: Float = 2.0f
    const val FOV_DEGREES_MIN: Float = 1f
    const val FOV_DEGREES_MAX: Float = 179f
    const val STEPS: Int = 1000
}

/**
 * The preset editor: the SELECTED preset's saved values plus the
 * slider edits held in memory only — the pure half of the floater's
 * slider behaviour (u61-camera-presets-ui-spec.md §5), shared by the
 * panel and the selftest so the behaviour is proven without a window.
 *
 * Selecting a preset loads its saved values into the sliders; it does
 * NOT make it active. Moving a slider edits the selected preset's
 * unsaved values only — nothing is written until SAVE. Esc discards
 * the unsaved edits and snaps both sliders back to the selected
 * preset's saved values (the Catznip snap, kept as edit-cancel: in
 * M2 there is no live camera to snap, so the snap target is the saved
 * preset, K10). Selecting another preset also discards unsaved edits
 * (no silent save, no dirty-check dialog).
 */
class CameraPresetEditor(initial: CameraPreset) {
    var selected: CameraPreset = initial
        private set
    var editedZoomFraction: Float = initial.zoomFraction
        private set
    var editedFovRadians: Float = initial.fovRadians
        private set

    /** True once either slider has moved off the selected preset's saved values. */
    val isDirty: Boolean
        get() = editedZoomFraction != selected.zoomFraction ||
            editedFovRadians != selected.fovRadians

    /** Selects [preset], loading its saved values and discarding any unsaved edits. */
    fun select(preset: CameraPreset) {
        selected = preset
        editedZoomFraction = preset.zoomFraction
        editedFovRadians = preset.fovRadians
    }

    /** A zoom-slider move: edits the selected preset's zoom fraction in memory only. */
    fun setZoomFraction(value: Float) {
        editedZoomFraction = value
    }

    /** A FoV-slider move: edits the selected preset's FoV in memory only. */
    fun setFovRadians(value: Float) {
        editedFovRadians = value
    }

    /** Esc edit-cancel: snaps both sliders back to the selected preset's saved values. */
    fun cancelEdits() {
        editedZoomFraction = selected.zoomFraction
        editedFovRadians = selected.fovRadians
    }

    /** The selected preset with the current slider values — what SAVE persists. */
    fun editedPreset(): CameraPreset =
        selected.copy(zoomFraction = editedZoomFraction, fovRadians = editedFovRadians)

    /** The zoom slider position (0..[CameraSliderRange.STEPS]) for the current edited zoom. */
    fun zoomSliderPosition(): Int = zoomToSlider(editedZoomFraction)

    /** The FoV slider position (0..[CameraSliderRange.STEPS]) for the current edited FoV. */
    fun fovSliderPosition(): Int = fovDegreesToSlider(fovDegrees(editedFovRadians))

    companion object {
        fun zoomToSlider(zoomFraction: Float): Int =
            ((zoomFraction - CameraSliderRange.ZOOM_MIN) /
                (CameraSliderRange.ZOOM_MAX - CameraSliderRange.ZOOM_MIN) *
                CameraSliderRange.STEPS).roundToInt()
                .coerceIn(0, CameraSliderRange.STEPS)

        fun zoomFromSlider(position: Int): Float =
            CameraSliderRange.ZOOM_MIN +
                (position.coerceIn(0, CameraSliderRange.STEPS).toFloat() / CameraSliderRange.STEPS) *
                (CameraSliderRange.ZOOM_MAX - CameraSliderRange.ZOOM_MIN)

        fun fovDegreesToSlider(degrees: Float): Int =
            ((degrees - CameraSliderRange.FOV_DEGREES_MIN) /
                (CameraSliderRange.FOV_DEGREES_MAX - CameraSliderRange.FOV_DEGREES_MIN) *
                CameraSliderRange.STEPS).roundToInt()
                .coerceIn(0, CameraSliderRange.STEPS)

        /** A FoV slider position back to radians (the slider shows degrees, the file stores radians). */
        fun fovRadiansFromSlider(position: Int): Float {
            val degrees = CameraSliderRange.FOV_DEGREES_MIN +
                (position.coerceIn(0, CameraSliderRange.STEPS).toFloat() / CameraSliderRange.STEPS) *
                (CameraSliderRange.FOV_DEGREES_MAX - CameraSliderRange.FOV_DEGREES_MIN)
            return degrees * PI.toFloat() / 180f
        }
    }
}

/** The mode row's label for one [CameraMode] (the floater shows the mode, never a guessed one). */
fun formatCameraModeLabel(mode: CameraMode): String = when (mode) {
    CameraMode.ThirdPerson -> "THIRD PERSON"
    CameraMode.Mouselook -> "MOUSELOOK"
    CameraMode.Flycam -> "FLYCAM"
    CameraMode.Orbit -> "ORBIT"
}

/**
 * The mode row's one line: the current mode, plus the active preset name
 * in the preset-resolvable mode (ThirdPerson). Before the pose JSON
 * carries a mode (B8.11, claim's O3) the WinUI floater shows `—`; the
 * bridge panel always has a live session state, so it never shows `—`.
 */
fun formatModeRow(mode: CameraMode, activeName: String): String =
    if (mode == CameraMode.ThirdPerson) "MODE: THIRD PERSON — $activeName"
    else "MODE: ${formatCameraModeLabel(mode)}"

/** One offset as the "x, y, z" text the custom form parses back. */
fun formatCameraOffset(offset: CameraOffset): String = "${offset.x}, ${offset.y}, ${offset.z}"

/**
 * One preset-list row: the name, a `MODIFIED` tag when a custom replaces
 * a built-in of the same name (the official Save floater permits the
 * replace; the tag keeps it honest), and an `ACTIVE` badge on the active
 * preset. The panel strips both suffixes back to the bare name on read.
 */
fun cameraPresetDisplayName(name: String, isModified: Boolean, isActive: Boolean): String =
    name + (if (isModified) " — MODIFIED" else "") + (if (isActive) " — active" else "")

/** Strips the display suffixes [cameraPresetDisplayName] adds, back to the bare preset name. */
fun cameraPresetNameFromDisplay(display: String): String =
    display.removeSuffix(" — active").removeSuffix(" — MODIFIED")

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
 * Custom: name + camera offset + focus offset; Save stores it (offset
 * scale 1.0, zoom fraction the preset-file value — the form does not
 * expose them, the way the official Save floater does not expose them
 * either); Delete removes a custom only (built-ins cannot be deleted —
 * Reset restores a replaced default); Reset restores Rear View active
 * with no customs and re-resolves at the avatar. Every failure the core
 * reports arrives as a ViewerNotice in the session window's status bar —
 * this panel never invents its own error text for a failed verb, and a
 * bad form value disables Save with the honest line instead of letting
 * the click fail.
 *
 * Floater follow-up (mirror cycle 11): zoom + FoV sliders edit the
 * SELECTED preset's values in memory only ([CameraPresetEditor]) — the
 * value labels show the edited numbers (zoom 3 decimals, FoV degrees
 * 1 decimal) and SAVE persists them as the custom's `zoom_fraction=` /
 * `fov=` (the stored value is the exact radian float — the slider
 * writes radians, the label renders degrees, so there is no
 * degree-round-trip loss). Esc discards the unsaved slider edits and
 * snaps both sliders back to the selected preset's saved values;
 * selecting another preset discards them too. The mode row shows the
 * live [CameraMode] from the session state with the active preset name
 * in ThirdPerson; Mouselook / Flycam / Orbit switching stays
 * contract-only in M2 (disabled with the honest lines — the switcher
 * needs the 3D view, and orbit itself is U-66). The slider ranges are
 * the single named [CameraSliderRange] constants, flagged OPEN
 * (O-U61-UI-3) until the follow-up pins them from Catznip R13 or the
 * official floater source.
 *
 * LEAP read-out: the `getCamera` reply for the session's current camera
 * state, shown read-only with a Refresh button — the panel never sends
 * a LEAP request.
 */
class CameraPanel(
    private val session: ViewerSession,
    private val onCameraApplied: (CameraState) -> Unit = {},
    private val onModeSelected: (CameraMode) -> Unit = {},
    private val onStatus: (String) -> Unit,
    initialDisableCameraConstraints: Boolean = false,
    private val onDisableCameraConstraintsChanged: (Boolean) -> Unit = {},
) : JPanel(BorderLayout()) {
    private val presetModel = DefaultListModel<String>()
    private val presetList = JList(presetModel)
    private val activeLabel = JLabel(" ")
    private val readoutArea = JTextArea(6, 60)

    private val customNameField = PcAccessibleControls.accessibleTextField("Custom name", columns = 28)
    private val customCameraField = PcAccessibleControls.accessibleTextField("Camera offset x, y, z", "0, 0, 0", 18)
    private val customFocusField = PcAccessibleControls.accessibleTextField("Focus offset x, y, z", "0, 0, 0", 18)
    private val saveCustomButton = JButton(PcStrings.desktop("Save custom preset"))
    private val customHintLabel = JLabel(" ")

    // Floater follow-up (mirror cycle 11): the preset editor + sliders + mode row.
    private val editor = CameraPresetEditor(CameraPreset.REAR)
    private val zoomSlider = PcAccessibleControls.accessibleSlider(
        label = "Zoom",
        value = CameraPresetEditor.zoomFromSlider(CameraSliderRange.STEPS / 2),
        min = 0,
        max = CameraSliderRange.STEPS,
        unit = PcSliderValueUnit.PERCENT,
        initialSliderValue = CameraSliderRange.STEPS / 2,
        valueTransform = { CameraPresetEditor.zoomFromSlider(it) },
    )
    private val zoomValueLabel = JLabel(" ")
    private val fovSlider = PcAccessibleControls.accessibleSlider(
        label = "FoV",
        value = Math.toDegrees(CameraPresetEditor.fovRadiansFromSlider(CameraSliderRange.STEPS / 2).toDouble()).toFloat(),
        min = 0,
        max = CameraSliderRange.STEPS,
        unit = PcSliderValueUnit.DEGREES,
        initialSliderValue = CameraSliderRange.STEPS / 2,
        valueTransform = { Math.toDegrees(CameraPresetEditor.fovRadiansFromSlider(it).toDouble()).toFloat() },
    )
    private val fovValueLabel = JLabel(" ")
    private val sliderStatusLabel = JLabel(" ")
    private val modeLabel = JLabel(" ")
    private val disableConstraintsBox = JCheckBox(
        PcStrings.desktop("Disable camera constraints (RLVa limits still enforced)"),
        initialDisableCameraConstraints,
    )
    private var updatingSliders = false

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)

        // ---- Preset picker: built-ins + customs, Apply / Refresh ----
        val pickerPane = JPanel(BorderLayout())
        presetList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        presetList.addListSelectionListener { event ->
            if (!event.valueIsAdjusting) onPresetSelected()
        }
        val pickerButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val applyButton = JButton(PcStrings.desktop("Apply preset"))
        val deleteButton = JButton(PcStrings.desktop("Delete custom"))
        val resetButton = JButton(PcStrings.desktop("Reset to defaults"))
        val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
        pickerButtons.add(applyButton)
        pickerButtons.add(deleteButton)
        pickerButtons.add(resetButton)
        pickerButtons.add(refreshButton)
        pickerPane.add(JLabel(PcStrings.desktop("Camera presets (official viewer values + Penny Patton over-the-shoulder):")), BorderLayout.NORTH)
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

        // ---- Custom preset form: name + offsets (FoV + zoom are the sliders below) ----
        val customPane = JPanel(FlowLayout(FlowLayout.LEFT))
        customPane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Custom name:"), customNameField))
        customPane.add(customNameField)
        customPane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Camera offset x, y, z:"), customCameraField))
        customPane.add(customCameraField)
        customPane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Focus offset x, y, z:"), customFocusField))
        customPane.add(customFocusField)
        customPane.add(saveCustomButton)
        add(customPane)
        add(customHintLabel)

        saveCustomButton.addActionListener { saveCustom() }
        customNameField.onDocumentChange { updateSaveState() }
        customCameraField.onDocumentChange { updateSaveState() }
        customFocusField.onDocumentChange { updateSaveState() }

        // ---- Zoom + FoV sliders: editors for the SELECTED preset (mirror cycle 11) ----
        // They edit the selected preset's saved values in memory only; SAVE
        // persists them, Esc discards them. The ranges are the single named
        // CameraSliderRange constants, flagged OPEN (O-U61-UI-3).
        val sliderPane = JPanel(FlowLayout(FlowLayout.LEFT))
        sliderPane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Zoom:"), zoomSlider))
        sliderPane.add(zoomSlider)
        sliderPane.add(zoomValueLabel)
        sliderPane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("FoV:"), fovSlider))
        sliderPane.add(fovSlider)
        sliderPane.add(fovValueLabel)
        add(sliderPane)
        add(sliderStatusLabel)

        zoomSlider.addChangeListener {
            if (!updatingSliders) {
                editor.setZoomFraction(CameraPresetEditor.zoomFromSlider(zoomSlider.value))
                updateSliderLabels()
            }
        }
        fovSlider.addChangeListener {
            if (!updatingSliders) {
                editor.setFovRadians(CameraPresetEditor.fovRadiansFromSlider(fovSlider.value))
                updateSliderLabels()
            }
        }

        // Esc anywhere in this tab = edit-cancel: snap both sliders back to
        // the selected preset's saved values (Catznip snap, K10).
        getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "camera-cancel-slider-edits",
        )
        actionMap.put("camera-cancel-slider-edits", object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) = cancelSliderEdits()
        })

        // ---- Mode row: live mode readout + Mouselook / Flycam / Orbit switches ----
        val modePane = JPanel(FlowLayout(FlowLayout.LEFT))
        modePane.add(modeLabel)
        val mouselookButton = JButton(PcStrings.desktop("Mouselook")).apply {
            toolTipText = PcStrings.desktop("Switch between Mouselook (first-person) and Third Person")
            addActionListener { switchMode(CameraMode.Mouselook) }
        }
        val flycamButton = JButton(PcStrings.desktop("Flycam")).apply {
            toolTipText = PcStrings.desktop("Switch between Flycam (free camera) and Third Person")
            addActionListener { switchMode(CameraMode.Flycam) }
        }
        val orbitButton = JButton(PcStrings.desktop("Orbit")).apply {
            toolTipText = PcStrings.desktop("Switch between Free Orbit and Third Person")
            addActionListener { switchMode(CameraMode.Orbit) }
        }
        modePane.add(mouselookButton)
        modePane.add(flycamButton)
        modePane.add(orbitButton)
        disableConstraintsBox.addActionListener {
            val enabled = disableConstraintsBox.isSelected
            onDisableCameraConstraintsChanged(enabled)
            onStatus(
                if (enabled) PcStrings.desktop("Camera constraints disabled (RLVa limits still enforced).")
                else PcStrings.desktop("Camera constraints enabled."),
            )
        }
        modePane.add(disableConstraintsBox)
        add(modePane)

        // ---- LEAP getCamera read-out (read-only) ----
        val leapPane = JPanel(BorderLayout())
        leapPane.add(JLabel(PcStrings.desktop("Live camera — LEAP getCamera read-out (read-only):")), BorderLayout.NORTH)
        readoutArea.isEditable = false
        leapPane.add(JScrollPane(readoutArea), BorderLayout.CENTER)
        val leapButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val refreshReadoutButton = JButton(PcStrings.desktop("Refresh read-out"))
        leapButtons.add(refreshReadoutButton)
        leapPane.add(leapButtons, BorderLayout.SOUTH)
        add(leapPane)

        refreshReadoutButton.addActionListener { refreshReadout() }

        refreshPresets()
        refreshReadout()
        updateSaveState()
        syncSlidersFromEditor()
    }

    /** Keep the Disable Camera Constraints checkbox synced when toggled from Quick-Prefs or Settings. */
    fun setDisableCameraConstraints(disabled: Boolean) {
        if (disableConstraintsBox.isSelected != disabled) {
            disableConstraintsBox.isSelected = disabled
        }
    }

    /** The selected preset name, or the active preset when nothing is selected. */
    private fun selectedName(): String? =
        presetList.selectedValue?.let { cameraPresetNameFromDisplay(it) }
            ?: session.cameraPresetSettings.value.activeName

    private fun refreshPresets() {
        val settings = runCatching { session.cameraPresetSettings.value }.getOrNull()
            ?: CameraPresetSettings.DEFAULT
        val names = (BridgeCameraPresets.BUILT_INS.map { it.name } + settings.customs.map { it.name })
            .distinct()
        SwingUtilities.invokeLater {
            presetModel.clear()
            names.forEach { name ->
                val isModified = settings.customs.any { it.name == name } &&
                    BridgeCameraPresets.builtInByName(name) != null
                presetModel.addElement(
                    cameraPresetDisplayName(name, isModified, name == settings.activeName),
                )
            }
            presetList.setSelectedValue(
                names.firstOrNull { it == settings.activeName }?.let {
                    val isModified = settings.customs.any { c -> c.name == it } &&
                        BridgeCameraPresets.builtInByName(it) != null
                    cameraPresetDisplayName(it, isModified, true)
                },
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
            updateModeRow(state)
        }
    }

    /** The mode row: the live mode from the session state + the active preset name. */
    private fun updateModeRow(state: CameraState) {
        val activeName = runCatching { session.cameraPresetSettings.value.activeName }.getOrNull()
            ?: CameraPresetSettings.DEFAULT.activeName
        modeLabel.text = formatModeRow(state.mode, activeName)
    }

    /** Refresh the mode label and LEAP readout from the live session camera state (EDT-safe). */
    fun refreshCameraMode() {
        refreshReadout()
    }

    private fun switchMode(requested: CameraMode) {
        val current = runCatching { session.cameraState.value }.getOrNull()
            ?: CameraPresetSettings.DEFAULT_STATE
        val target = if (current.mode == requested) CameraMode.ThirdPerson else requested
        session.updateCameraState(current.copy(mode = target))
        onModeSelected(target)
        refreshReadout()
        onStatus("Camera mode: ${target.name}")
    }

    /**
     * A preset was picked in the list: load its saved values into the
     * sliders for editing (selecting does NOT make it active) and
     * prefill the custom form from it. Any unsaved slider edits on the
     * previous preset are discarded — no silent save, no dialog.
     */
    private fun onPresetSelected() {
        val name = selectedName() ?: return
        val settings = runCatching { session.cameraPresetSettings.value }.getOrNull()
            ?: CameraPresetSettings.DEFAULT
        val preset = settings.presetByName(name) ?: return
        if (editor.isDirty) {
            onStatus("Unsaved slider edits on \"${editor.selected.name}\" discarded.")
        }
        editor.select(preset)
        syncSlidersFromEditor()
        customCameraField.text = formatCameraOffset(preset.cameraOffset)
        customFocusField.text = formatCameraOffset(preset.focusOffset)
        customNameField.text = if (settings.customs.any { it.name == name }) name else ""
        updateSaveState()
    }

    /** Pushes the editor's current values into both sliders + value labels (no dirty marking). */
    private fun syncSlidersFromEditor() {
        updatingSliders = true
        try {
            zoomSlider.value = editor.zoomSliderPosition()
            fovSlider.value = editor.fovSliderPosition()
        } finally {
            updatingSliders = false
        }
        updateSliderLabels()
    }

    /** Refreshes the slider value labels + the dirty status line. */
    private fun updateSliderLabels() {
        zoomValueLabel.text = "%.3f".format(editor.editedZoomFraction)
        fovValueLabel.text = "%.1f°".format(fovDegrees(editor.editedFovRadians))
        sliderStatusLabel.text = if (editor.isDirty) {
            "Editing \"${editor.selected.name}\" — unsaved changes; SAVE persists them, Esc discards them."
        } else {
            "SELECT TO EDIT · APPLY MAKES IT ACTIVE"
        }
    }

    /** Esc edit-cancel: snaps both sliders back to the selected preset's saved values. */
    private fun cancelSliderEdits() {
        if (!editor.isDirty) return
        editor.cancelEdits()
        syncSlidersFromEditor()
        onStatus("Slider edits discarded — back to \"${editor.selected.name}\"'s saved values.")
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

    /** Whether the custom form parses: a non-blank name and two "x, y, z" offsets (FoV + zoom ride the sliders). */
    private fun customFormValid(): Boolean {
        if (customNameField.text.trim().isEmpty()) return false
        if (parseCameraOffset(customCameraField.text) == null) return false
        if (parseCameraOffset(customFocusField.text) == null) return false
        return true
    }

    private fun updateSaveState() {
        val nameOk = customNameField.text.trim().isNotEmpty()
        val camOk = parseCameraOffset(customCameraField.text) != null
        val focusOk = parseCameraOffset(customFocusField.text) != null
        saveCustomButton.isEnabled = nameOk && camOk && focusOk
        customHintLabel.text = when {
            !nameOk -> "Give the custom preset a name first."
            !camOk -> "Camera offset must be three numbers, like \"-3, 0, 0.75\"."
            !focusOk -> "Focus offset must be three numbers, like \"1, 0, 1\"."
            else -> "Saving a built-in name replaces that built-in — Reset restores it."
        }
    }

    /**
     * SAVE CURRENT: saves the CURRENT slider values (FoV + zoom, from the
     * editor) with the form's name + offsets as a custom under the typed
     * name. Blank name → the core's notice text, no write. The saved
     * preset becomes the editor's selected preset, so the sliders are
     * clean against what was just saved.
     */
    private fun saveCustom() {
        if (!customFormValid()) {
            updateSaveState()
            return
        }
        val name = customNameField.text.trim()
        val cameraOffset = parseCameraOffset(customCameraField.text)!!
        val focusOffset = parseCameraOffset(customFocusField.text)!!
        val preset = CameraPreset(
            name = name,
            cameraOffset = cameraOffset,
            focusOffset = focusOffset,
            fovRadians = editor.editedFovRadians,
            offsetScale = BridgeCameraPresets.DEFAULT_OFFSET_SCALE,
            zoomFraction = editor.editedZoomFraction,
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
        editor.select(preset)
        syncSlidersFromEditor()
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
 *   + FoV slider layout). Mirror cycle 11 landed the slider behaviour
 *   in this file's [CameraPanel] ([CameraPresetEditor], zoom + FoV
 *   sliders as preset editors, Esc edit-cancel, mode row) as the
 *   floater's parity reference.
 * - Same read-out: the floater's debug line shows the LEAP `getCamera`
 *   reply (position / rotation / fov / focus_position) read-only, the
 *   same shape [formatLeapCameraReply] prints here.
 * - Same honest limits hold: Kokua's five extra presets stay
 *   unpinned (never invented), the LEAP transport does not exist, the
 *   orbit controller is U-66's job, and the live camera's
 *   mThirdPersonHeadOffset is not modelled.
 * - Floater position (D-U61-UI-1, spec-only): the floater is a WinUI 3
 *   child `Window` (non-modal, owned by the session window, one
 *   instance), titled `CAMERA · PRESETS`, opened from a `CAMERA`
 *   button in the session window's header action row (live on the
 *   session window only — disabled on the login window, no session, no
 *   camera state of record). Closing the floater never touches the
 *   camera state; closing the session window closes the floater with
 *   it. No screen code — the floater is not one of the 22 numbered
 *   screens (the LCARS canonical table has no camera code).
 */
object FilamentCameraSpec {
    /** The WinUI 3 floater uses the same default FoV as the bridge port. */
    const val DEFAULT_FOV_RADIANS: Float = BridgeCameraPresets.DEFAULT_FOV_RADIANS

    /** The WinUI 3 floater uses the same default active preset as the bridge port. */
    const val DEFAULT_ACTIVE_NAME: String = BridgeCameraPresets.DEFAULT_ACTIVE_NAME
}
