package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSeparator
import javax.swing.JSlider
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * The Quick-Prefs drawer panel (mirror cycle 344 — the Swing
 * translation of Android's `QuickPrefsDrawer.kt`, blob ace465e8).
 *
 * The same eight sections in Android's order — Presence, Movement &
 * Controls, Always Run, Flight Mode, Hover Height, Camera Presets,
 * Sky & Lighting, Graphics & Performance — with the same ranges,
 * steps and labels, over the same prefs (see [PcQuickPrefs.kt] for
 * the verbatim values and the live-vs-disabled table). Rows the base
 * cannot serve yet (Always Run, Flight, Hover, Sky, Mouselook) are
 * shown greyed with the reason, never a fake control.
 *
 * The panel is a thin view over [PcQuickPrefsHost]: every control
 * reads the host and every action goes through it. [refresh]
 * re-reads the host after a login load or a panel action. The
 * active camera / sky preset is panel-local state (Android keeps it
 * in `remember`, default Rear / Region) — it is not persisted.
 *
 * WINUI 3 POSITION: the native shell has no Quick-Prefs home yet —
 * this panel is the parity reference for it. No second UI is built
 * here. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
/** The session-side operations the Quick-Prefs panel needs; Main implements this at login. */
interface PcQuickPrefsHost {
    val presenceStatus: PcPresenceStatus
    fun setPresenceStatus(status: PcPresenceStatus)
    val movementStyle: PcMovementControlStyle
    fun setMovementControlStyle(style: PcMovementControlStyle)
    val joystickMode: PcJoystickHorizontalMode
    fun setJoystickHorizontalMode(mode: PcJoystickHorizontalMode)
    fun applyCameraPreset(preset: PcQuickCameraPreset)
    fun resetCamera()
    val drawDistanceMeters: Int
    fun setDrawDistanceMeters(meters: Int)
    val renderVolumeLodFactor: Float
    fun setRenderVolumeLodFactor(factor: Float)
    val maxAvatarComplexity: Int
    fun setMaxAvatarComplexity(arc: Int)
    val glowOn: Boolean
    fun setGlowOn(on: Boolean)
    val batterySaverEnabled: Boolean
    fun setBatterySaverEnabled(on: Boolean)
    val disableCameraConstraints: Boolean get() = false
    fun setDisableCameraConstraints(disabled: Boolean) {}
    val canSetEnvironment: Boolean get() = true
    val activeSkyPreset: PcQuickSkyPreset get() = PcQuickSkyPreset.REGION
    fun applySkyPreset(preset: PcQuickSkyPreset) {}
    fun openMyEnvironments() {}
    fun openEepStudio() {}
}

class PcQuickPrefsPanel(
    private val host: PcQuickPrefsHost,
    private val onStatus: (String) -> Unit = {},
    private val quickRoutinesHost: PcQuickRoutinesStripHost? = null,
) : JPanel(BorderLayout()) {

    private var refreshing = false
    private var activeCameraPreset = PcQuickCameraPreset.REAR
    private var activeSkyPreset = PcQuickSkyPreset.REGION
    private val quickRoutinesButtonsRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
    private val quickRoutinesStatusLabel = JLabel("")
    private val quickRoutinesCancelBtn = JButton(PcStrings.desktop("Cancel")).apply {
        isVisible = false
        addActionListener { quickRoutinesHost?.cancelActiveRoutine() }
    }
    private val quickRoutinesKillBtn = JButton(PcStrings.desktop("Kill Switch")).apply {
        toolTipText = PcStrings.desktop("Immediately halt running routines and block automatic rules")
        addActionListener { quickRoutinesHost?.toggleKillSwitch() }
    }
    private val quickRoutinesListener: () -> Unit = {
        val update = { refreshQuickRoutinesStrip() }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    // Presence chips (Android testTags quick_prefs_presence_<status>).
    private val presenceButtons = PcPresenceStatus.entries.associateWith { status ->
        JToggleButton(status.shortLabel).apply {
            addActionListener {
                if (isSelected) {
                    host.setPresenceStatus(status)
                    onStatus("Presence set to ${status.label}.")
                }
            }
        }
    }

    // Movement chips (Android testTags quick_prefs_move_<style>).
    private val movementButtons = PcMovementControlStyle.entries.associateWith { style ->
        JToggleButton(style.label).apply {
            addActionListener {
                if (isSelected) {
                    host.setMovementControlStyle(style)
                    onStatus("Movement control: ${style.label}.")
                    refresh()
                }
            }
        }
    }

    // Joystick axis chips (Android testTags quick_prefs_stick_<axis>); shown only under JOYSTICK.
    private val axisRow = JPanel(FlowLayout(FlowLayout.LEFT))
    private val axisButtons = PcJoystickHorizontalMode.entries.associateWith { mode ->
        JToggleButton(mode.label).apply {
            addActionListener {
                if (isSelected) {
                    host.setJoystickHorizontalMode(mode)
                    onStatus("Joystick horizontal axis: ${mode.label}.")
                }
            }
        }
    }

    private val alwaysRunBox = JCheckBox(PcStrings.desktop("Always Run")).apply {
        isEnabled = false
        toolTipText = PcQuickPrefsAvailability.ALWAYS_RUN_BLOCKED_REASON
    }
    private val flyBox = JCheckBox(PcStrings.desktop("Flight Mode")).apply {
        isEnabled = false
        toolTipText = PcQuickPrefsAvailability.FLY_BLOCKED_REASON
    }

    // Hover height (Android slider -0.50..0.50, snap 0.015, Reset > 0.004) — disabled on base.
    private val hoverValueLabel = JLabel(PcStrings.desktop("+0.00 m"))
    private val hoverSlider = PcAccessibleControls.accessibleSlider(
        label = "Hover Height",
        value = 0f,
        min = -50,
        max = 50,
        unit = PcSliderValueUnit.METERS,
        initialSliderValue = 0,
        valueTransform = { it / 100f },
    ).apply { isEnabled = false }
    private val hoverResetButton = JButton(PcStrings.shell("world_quick_prefs_reset_0_00m")).apply { isEnabled = false }

    // Camera presets (Android testTags quick_prefs_cam_<preset>).
    private val cameraButtons = PcQuickCameraPreset.entries.associateWith { preset ->
        JToggleButton(preset.label).apply {
            isEnabled = preset != PcQuickCameraPreset.MOUSELOOK
            if (preset == PcQuickCameraPreset.MOUSELOOK) {
                toolTipText = PcQuickPrefsAvailability.MOUSELOOK_BLOCKED_REASON
            }
            addActionListener {
                if (isSelected && preset != PcQuickCameraPreset.MOUSELOOK) {
                    activeCameraPreset = preset
                    host.applyCameraPreset(preset)
                    onStatus("Camera preset: ${preset.label}.")
                }
            }
        }
    }
    private val cameraResetButton = JButton(PcStrings.shell("world_lsl_script_editor_reset")).apply {
        addActionListener {
            activeCameraPreset = PcQuickCameraPreset.REAR
            host.resetCamera()
            onStatus("Camera reset — Rear view (pitch 0.32, 7.5 m).")
            refresh()
        }
    }
    private val disableCameraConstraintsBox = JCheckBox(PcStrings.desktop("Disable Camera Constraints")).apply {
        toolTipText = PcStrings.desktop("Unlock orbit distance, pitch, and target bounds (RLVa distance limits still apply)")
        addActionListener {
            if (!refreshing) {
                host.setDisableCameraConstraints(isSelected)
                onStatus(
                    if (isSelected) "Camera constraints disabled (RLVa limits still enforced)."
                    else "Camera constraints enabled.",
                )
            }
        }
    }

    // Sky presets (Android testTags quick_prefs_sky_<preset>) — live via PcEepController.
    private val rlvaSkyLockedLabel = secondaryNoteLabel(PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)).apply {
        name = "quick_prefs_rlva_env_locked"
        isVisible = false
    }
    private val skyButtons = PcQuickSkyPreset.entries.associateWith { preset ->
        JToggleButton(PcStrings.desktop(preset.label)).apply {
            name = "quick_prefs_sky_${preset.label.lowercase().replace(' ', '_')}"
            addActionListener {
                if (!refreshing && isSelected) {
                    if (!host.canSetEnvironment) {
                        onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
                        refresh()
                        return@addActionListener
                    }
                    activeSkyPreset = preset
                    host.applySkyPreset(preset)
                    onStatus(
                        if (preset.clearsFixedEnvironment) "Sky environment restored to shared region."
                        else "Sky preset applied: ${preset.label}.",
                    )
                }
            }
        }
    }
    private val myEnvironmentsButton = JButton(PcStrings.desktop("My Environments")).apply {
        name = "quick_prefs_my_environments"
        addActionListener {
            if (!host.canSetEnvironment) {
                onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            } else {
                host.openMyEnvironments()
            }
        }
    }
    private val eepStudioButton = JButton(PcStrings.desktop("EEP Studio")).apply {
        name = "quick_prefs_eep_studio"
        addActionListener {
            if (!host.canSetEnvironment) {
                onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            } else {
                host.openEepStudio()
            }
        }
    }

    // Graphics & Performance (desktop live sliders + toggles).
    private val drawValueLabel = JLabel()
    private val drawSlider = PcAccessibleControls.accessibleSlider(
        label = "Draw Distance",
        value = LodUi.DRAW_DISTANCE_DEFAULT.toFloat(),
        min = QUICK_DRAW_DISTANCE_MIN_METERS.toInt(),
        max = QUICK_DRAW_DISTANCE_MAX_METERS.toInt(),
        unit = PcSliderValueUnit.METERS,
    ).apply {
        name = "quick_prefs_draw_distance_slider"
        addChangeListener {
            val meters = pcQuickDrawDistanceMeters(value.toFloat())
            drawValueLabel.text = "$meters m"
            if (!refreshing && !valueIsAdjusting) {
                host.setDrawDistanceMeters(meters)
                onStatus("Draw distance: $meters m.")
            }
        }
    }
    private val lodFactorValueLabel = JLabel(LodUi.formatLodFactor(LodUi.LOD_FACTOR_DEFAULT))
    private val lodFactorSlider = PcAccessibleControls.accessibleSlider(
        label = "Mesh LOD",
        value = LodUi.LOD_FACTOR_DEFAULT,
        min = (LodUi.LOD_FACTOR_MIN * 100f).roundToInt().coerceAtLeast(1),
        max = (LodUi.LOD_FACTOR_MAX * 100f).roundToInt(),
        unit = PcSliderValueUnit.MULTIPLIER,
        initialSliderValue = (LodUi.LOD_FACTOR_DEFAULT * 100f).roundToInt(),
        valueTransform = { LodUi.clampLodFactor(it / 100f) },
    ).apply {
        name = "quick_prefs_lod_factor_slider"
        addChangeListener {
            val factor = LodUi.clampLodFactor(value / 100f)
            lodFactorValueLabel.text = LodUi.formatLodFactor(factor)
            if (!refreshing && !valueIsAdjusting) {
                host.setRenderVolumeLodFactor(factor)
                onStatus("Mesh LOD factor: ${LodUi.formatLodFactor(factor)}.")
            }
        }
    }
    private val lodResetButton = JButton("Reset 1.00").apply {
        name = "quick_prefs_lod_reset_button"
        addActionListener {
            val defaultFactor = LodUi.LOD_FACTOR_DEFAULT
            refreshing = true
            try {
                lodFactorSlider.value = (defaultFactor * 100f).roundToInt().coerceIn(1, 400)
                lodFactorValueLabel.text = LodUi.formatLodFactor(defaultFactor)
            } finally {
                refreshing = false
            }
            host.setRenderVolumeLodFactor(defaultFactor)
            onStatus("Mesh LOD factor reset to ${LodUi.formatLodFactor(defaultFactor)}.")
        }
    }
    private val complexityValueLabel = JLabel()
    private val complexitySlider = PcAccessibleControls.accessibleSlider(
        label = "Max Avatar Complexity",
        value = QUICK_MAX_COMPLEXITY_DEFAULT.toFloat(),
        min = QUICK_MAX_COMPLEXITY_MIN,
        max = QUICK_MAX_COMPLEXITY_MAX,
        unit = PcSliderValueUnit.INTEGER,
    ).apply {
        name = "quick_prefs_complexity_slider"
        addChangeListener {
            val snapped = pcSnapMaxComplexity(value.toFloat())
            complexityValueLabel.text = pcFormatMaxComplexity(snapped)
            if (!refreshing && !valueIsAdjusting) {
                host.setMaxAvatarComplexity(snapped)
                onStatus("Max avatar complexity: ${pcFormatMaxComplexity(snapped)}.")
            }
        }
    }
    private val glowBox = JCheckBox(PcStrings.desktop("Glow / Bloom")).apply {
        addActionListener {
            host.setGlowOn(isSelected)
            onStatus("Glow / bloom ${if (isSelected) "on" else "off"}.")
        }
    }
    private val batteryBox = JCheckBox(PcStrings.desktop("Battery Saver (30 FPS)")).apply {
        addActionListener {
            host.setBatterySaverEnabled(isSelected)
            onStatus("Battery saver ${if (isSelected) "on — 50–72% scale, 30 FPS cap" else "off"}.")
        }
    }

    init {
        val body = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        if (quickRoutinesHost != null) {
            body.add(section(PcStrings.desktop("Quick Routines")))
            body.add(quickRoutinesButtonsRow)
            val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                add(quickRoutinesStatusLabel)
                add(quickRoutinesCancelBtn)
                add(quickRoutinesKillBtn)
            }
            body.add(statusRow)
            body.add(JSeparator())
            quickRoutinesHost.addStateListener(quickRoutinesListener)
            refreshQuickRoutinesStrip()
        }
        // Live desktop controls first for instant access (Graphics, Camera, Presence, Movement).
        body.add(section("Graphics & Performance"))
        body.add(sliderRow("Draw Distance", drawSlider, drawValueLabel))
        body.add(lodFactorRow())
        body.add(checkRow(glowBox, null))
        body.add(checkRow(batteryBox, null))
        body.add(section("Camera Presets"))
        body.add(cameraRow())
        body.add(checkRow(disableCameraConstraintsBox, null))
        body.add(section("Sky & Lighting"))
        body.add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(rlvaSkyLockedLabel) })
        body.add(skyRow())
        body.add(section("Presence"))
        body.add(chipRow(presenceButtons.values.toList(), "presence"))
        body.add(section("Movement & Controls"))
        body.add(chipRow(movementButtons.values.toList(), "movement"))
        axisButtons.values.forEach { axisRow.add(it) }
        body.add(axisRow)

        // Engine-blocked rows and stored-only preferences grouped in a secondary section below.
        body.add(JSeparator())
        body.add(section("Unavailable & Stored-Only Controls"))
        body.add(sliderRow("Max Avatar Complexity", complexitySlider, complexityValueLabel))
        body.add(noteLabel("Complexity cap is stored; no live avatar-complexity resolver exists in the bridge renderer yet — it feeds preset matching now."))
        body.add(checkRow(alwaysRunBox, PcQuickPrefsAvailability.ALWAYS_RUN_BLOCKED_REASON))
        body.add(checkRow(flyBox, PcQuickPrefsAvailability.FLY_BLOCKED_REASON))
        body.add(hoverRow())
        body.add(mouselookRow())
        add(JScrollPane(body), BorderLayout.CENTER)
        refresh()
    }

    private fun section(title: String): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JLabel(title).apply { font = font.deriveFont(java.awt.Font.BOLD) })
        }

    private fun chipRow(buttons: List<JToggleButton>, groupName: String): JPanel {
        val group = ButtonGroup()
        buttons.forEach { group.add(it) }
        return JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            buttons.forEach { add(it) }
            name = "quick_prefs_chip_row_$groupName"
        }
    }

    private fun secondaryNoteLabel(text: String): JLabel = PcTheme.styleSecondaryLabel(JLabel(text))

    private fun checkRow(box: JCheckBox, note: String?): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(box)
            if (note != null) add(secondaryNoteLabel(note))
        }

    private fun noteLabel(text: String): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(secondaryNoteLabel(text))
            border = BorderFactory.createEmptyBorder(0, 6, 4, 6)
        }

    /**
     * The current hover height in metres (mirror cycle 347, W7 —
     * the Cam cluster's hover chip reads this): the slider spans
     * -50..50 for -0.50..0.50 m ([PcQuickPrefs] range). The row is
     * disabled on base (no setLocalHoverHeight), so the value stays
     * 0 until a base hover verb lands — the chip shows the stored
     * value, never a live one.
     */
    fun currentHoverHeightMeters(): Float = hoverSlider.value / 100f

    private fun hoverRow(): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Hover Height · "), hoverSlider, "Hover Height"))
            add(hoverValueLabel)
            add(hoverSlider)
            add(hoverResetButton)
            add(secondaryNoteLabel(PcQuickPrefsAvailability.HOVER_BLOCKED_REASON))
        }

    private fun cameraRow(): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            cameraButtons
                .filterKeys { it != PcQuickCameraPreset.MOUSELOOK }
                .values
                .forEach { add(it) }
            add(cameraResetButton)
        }

    private fun skyRow(): JPanel {
        val group = ButtonGroup()
        skyButtons.values.forEach { group.add(it) }
        val presets = skyButtons.values.toList()
        val firstRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            presets.take(3).forEach { add(it) }
        }
        val secondRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            presets.drop(3).forEach { add(it) }
        }
        val launcherRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(myEnvironmentsButton)
            add(eepStudioButton)
        }
        return JPanel().apply {
            name = "quick_prefs_chip_row_sky"
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(firstRow)
            add(secondRow)
            add(launcherRow)
        }
    }

    private fun mouselookRow(): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            cameraButtons[PcQuickCameraPreset.MOUSELOOK]?.let { add(it) }
            add(secondaryNoteLabel(PcQuickPrefsAvailability.MOUSELOOK_BLOCKED_REASON))
        }

    private fun lodFactorRow(): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(PcAccessibleControls.accessibleLabel("Mesh LOD (0.01–4.00)", lodFactorSlider, "Mesh LOD"))
            add(lodFactorSlider)
            add(lodFactorValueLabel)
            add(lodResetButton)
        }

    private fun sliderRow(label: String, slider: JSlider, valueLabel: JLabel): JPanel =
        PcAccessibleControls.accessibleFormRow(label, slider, valueLabel)

    fun stop() {
        quickRoutinesHost?.removeStateListener(quickRoutinesListener)
    }

    private fun refreshQuickRoutinesStrip() {
        val rHost = quickRoutinesHost ?: return
        val killed = rHost.isKillSwitchEngaged()
        val st = rHost.currentStatus()
        val isRunning = st is QuickRoutineStatus.Running
        quickRoutinesButtonsRow.removeAll()
        for (routine in rHost.allRoutines()) {
            val btn = JButton(routine.name).apply {
                isEnabled = !killed && !isRunning
                toolTipText = routine.summary
                addActionListener { rHost.startRoutine(routine) }
            }
            quickRoutinesButtonsRow.add(btn)
        }
        quickRoutinesCancelBtn.isVisible = isRunning
        quickRoutinesKillBtn.text = if (killed) {
            PcStrings.desktop("Clear Kill Switch")
        } else {
            PcStrings.desktop("Kill Switch")
        }
        quickRoutinesStatusLabel.text = when {
            killed -> PcStrings.desktop("Kill Switch active — routines paused.")
            st is QuickRoutineStatus.Running -> PcStrings.desktopFmt(
                "Running {0} ({1}/{2}): {3}",
                st.routineName,
                st.stepIndex,
                st.totalSteps,
                st.stepLabel,
            )
            st is QuickRoutineStatus.Completed -> st.summary
            st is QuickRoutineStatus.Cancelled -> PcStrings.desktopFmt("Cancelled: {0}", st.reason)
            st is QuickRoutineStatus.Failed -> PcStrings.desktopFmt("Failed: {0}", st.errorMessage)
            else -> ""
        }
        quickRoutinesButtonsRow.revalidate()
        quickRoutinesButtonsRow.repaint()
    }

    /**
     * Re-read the host into every control (login load, or after a
     * panel action that changes another row — e.g. the movement style
     * shows/hides the joystick axis row). The active camera preset is
     * panel-local and is not reset here.
     */
    fun refresh() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { refresh() }
            return
        }
        refreshing = true
        try {
            presenceButtons[host.presenceStatus]?.isSelected = true
            movementButtons[host.movementStyle]?.isSelected = true
            axisRow.isVisible = host.movementStyle == PcMovementControlStyle.JOYSTICK
            axisButtons[host.joystickMode]?.isSelected = true
            cameraButtons[activeCameraPreset]?.isSelected = true
            disableCameraConstraintsBox.isSelected = host.disableCameraConstraints
            val envAllowed = host.canSetEnvironment
            rlvaSkyLockedLabel.isVisible = !envAllowed
            activeSkyPreset = host.activeSkyPreset
            skyButtons.forEach { (preset, btn) ->
                btn.isEnabled = envAllowed
                btn.isSelected = preset == activeSkyPreset
                btn.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
            }
            myEnvironmentsButton.isEnabled = envAllowed
            myEnvironmentsButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
            eepStudioButton.isEnabled = envAllowed
            eepStudioButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
            val clampedDraw = LodUi.clampDrawDistance(host.drawDistanceMeters)
            drawSlider.value = clampedDraw
            drawValueLabel.text = "$clampedDraw m"
            val clampedLod = LodUi.clampLodFactor(host.renderVolumeLodFactor)
            lodFactorSlider.value = (clampedLod * 100f).roundToInt().coerceIn(1, 400)
            lodFactorValueLabel.text = LodUi.formatLodFactor(clampedLod)
            complexitySlider.value = host.maxAvatarComplexity.coerceIn(
                QUICK_MAX_COMPLEXITY_MIN,
                QUICK_MAX_COMPLEXITY_MAX,
            )
            complexityValueLabel.text = pcFormatMaxComplexity(host.maxAvatarComplexity)
            glowBox.isSelected = host.glowOn
            batteryBox.isSelected = host.batterySaverEnabled
        } finally {
            refreshing = false
        }
    }
}
