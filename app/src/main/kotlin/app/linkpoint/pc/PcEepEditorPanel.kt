package app.linkpoint.pc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * Desktop Swing EEP Studio (`PcEepEditorPanel`) hosted in a floating window or dockable panel
 * beside the 3D viewport.
 *
 * Features:
 * - Split-pane workflow embedding [PcMyEnvironmentsPanel] on the left so users can load an
 *   existing inventory Settings asset (`AssetType = 56` / `AT_LINK`) directly into the draft.
 * - Three tabs:
 *   - **Sky** (17 sliders + paired numeric inputs)
 *   - **Water** (9 sliders + paired numeric inputs)
 *   - **Day Cycle** (Fixed vs 4-Phase toggle, Time-of-Day scrub, Day Length + paired numeric inputs)
 * - Live local preview on every slider drag and numeric entry commit.
 * - Save Settings XML (`Day Cycle`, `Sky`, or `Water`) to inventory via `saveSettingsAsset`.
 * - Guarded `Apply to Parcel` and `Apply to Region` via `applyEnvironmentToGrid` with capability
 *   checks and busy disabling.
 * - Full RLVa `canSetEnvironment()` enforcement with clear locked notice.
 */
class PcEepEditorPanel(
    private val eepSession: PcEepEnvironmentSession,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var draft: PcEepDraftState = PcEepDraftState.fromSample(eepSession.currentSample())
    private var updatingControls = false
    private var working = false

    private data class BoundControl(
        val slider: javax.swing.JSlider,
        val field: JTextField,
        val min: Float,
        val max: Float,
        val scale: Int,
        val formatter: (Float) -> String,
        val getter: (PcEepDraftState) -> Float,
    )

    private val boundControls = ArrayList<BoundControl>()

    private val rlvaLockedLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)),
    ).apply {
        name = "eep_editor_rlva_locked"
        isVisible = false
    }

    private val headerSubtitleLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop("Local / Region Environment")),
    ).apply {
        name = "eep_editor_subtitle"
    }

    val tabbedPane = JTabbedPane().apply {
        name = "eep_editor_tabs"
    }

    // Day Cycle mode toggles
    val fixedModeButton = JToggleButton(PcStrings.desktop("Fixed Sky & Water")).apply {
        name = "eep_mode_fixed"
        addActionListener {
            if (!updatingControls && isSelected) {
                updateDraftAndPreview { it.copy(useFourPhaseCycle = false) }
            }
        }
    }
    val fourPhaseModeButton = JToggleButton(PcStrings.desktop("4-Phase Day Cycle")).apply {
        name = "eep_mode_daycycle"
        addActionListener {
            if (!updatingControls && isSelected) {
                updateDraftAndPreview { it.copy(useFourPhaseCycle = true) }
            }
        }
    }

    // Save & Grid Apply controls
    val assetNameField = PcAccessibleControls.accessibleTextField(
        label = PcStrings.desktop("Settings Asset Name"),
        text = "Linkpoint Environment",
        columns = 18,
    ).apply {
        name = "eep_asset_name_input"
    }

    val saveTargetCombo: JComboBox<PcEepSaveTarget> = PcAccessibleControls.accessibleComboBox(
        label = PcStrings.desktop("Save Asset Type"),
        items = PcEepSaveTarget.entries.toTypedArray(),
    ).apply {
        name = "eep_save_target_combo"
        selectedItem = PcEepSaveTarget.DAY_CYCLE
    }

    val saveInventoryButton = JButton(PcStrings.desktop("Save to Inventory")).apply {
        name = "eep_save_inventory_button"
        addActionListener { saveDraftToInventory() }
    }

    val applyParcelButton = JButton(PcStrings.desktop("Apply to Parcel")).apply {
        name = "eep_apply_parcel"
        addActionListener { applyDraftToGrid(parcelScope = true) }
    }

    val applyRegionButton = JButton(PcStrings.desktop("Apply to Region")).apply {
        name = "eep_apply_region"
        addActionListener { applyDraftToGrid(parcelScope = false) }
    }

    val revertButton = JButton(PcStrings.desktop("Revert to Shared")).apply {
        name = "eep_revert_local"
        addActionListener { revertToShared() }
    }

    val statusLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop("Adjust any slider for live 3D viewport preview.")),
    ).apply {
        name = "eep_editor_status"
    }

    val embeddedPicker: PcMyEnvironmentsPanel = PcMyEnvironmentsPanel(
        eepSession = eepSession,
        scope = scope,
        showUseSharedButton = false,
        onSelectEntry = { entry -> loadEntryIntoDraft(entry) },
        onStatus = onStatus,
    )

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        preferredSize = Dimension(920, 620)

        // Header
        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(
                JLabel(PcStrings.desktop("EEP Environment Studio")).apply {
                    font = font.deriveFont(Font.BOLD, font.size + 1f)
                },
            )
            add(headerSubtitleLabel)
        }
        header.add(titleRow)
        val rlvaRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(rlvaLockedLabel)
        }
        header.add(rlvaRow)
        add(header, BorderLayout.NORTH)

        // Tabs: Sky (17 sliders), Water (9 sliders), Day Cycle
        tabbedPane.addTab(PcStrings.desktop("Sky"), buildSkyTab())
        tabbedPane.addTab(PcStrings.desktop("Water"), buildWaterTab())
        tabbedPane.addTab(PcStrings.desktop("Day Cycle"), buildDayCycleTab())

        // Split pane: embedded My Environments picker on the left, 3-tab editor on the right
        val splitPane = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, embeddedPicker, tabbedPane).apply {
            name = "eep_editor_split_pane"
            resizeWeight = 0.35
            dividerLocation = 340
            isOneTouchExpandable = true
        }
        add(splitPane, BorderLayout.CENTER)

        // Footer: Save to Inventory + Parcel/Region Apply + Revert + Status
        val footer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createEmptyBorder(4, 0, 0, 0)
        }
        val saveRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 3)).apply {
            add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Asset Name:"), assetNameField))
            add(assetNameField)
            add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Type:"), saveTargetCombo))
            add(saveTargetCombo)
            add(saveInventoryButton)
        }
        val gridRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 3)).apply {
            add(applyParcelButton)
            add(applyRegionButton)
            add(revertButton)
        }
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(statusLabel)
        }
        footer.add(saveRow)
        footer.add(gridRow)
        footer.add(statusRow)
        add(footer, BorderLayout.SOUTH)

        syncControlsFromDraft()
        refresh()
    }

    /** Current immutable draft state (exposed for SelfTest verification). */
    fun currentDraft(): PcEepDraftState = draft

    /** Total number of bound slider+numeric controls across all tabs (17 Sky + 9 Water + 2 Day Cycle = 28). */
    fun boundSliderCount(): Int = boundControls.size

    private fun buildSkyTab(): JComponent {
        val grid = JPanel(GridBagLayout())
        var row = 0
        row = addSectionHeader(grid, row, PcStrings.desktop("Sun & Moon Geometry"))
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sun Azimuth"), "eep_sun_az",
            0f, 360f, 1, PcSliderValueUnit.DEGREES, { "${it.roundToInt()}°" }, { it.sunAzimuth },
        ) { d, v -> d.copy(sunAzimuth = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sun Elevation"), "eep_sun_el",
            -45f, 88f, 1, PcSliderValueUnit.DEGREES, { "${it.roundToInt()}°" }, { it.sunElevation },
        ) { d, v -> d.copy(sunElevation = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Moon Brightness"), "eep_moon_bright",
            0f, 2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.moonBrightness },
        ) { d, v -> d.copy(moonBrightness = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Star Brightness"), "eep_star_bright",
            0f, 500f, 1, PcSliderValueUnit.INTEGER, { "${it.roundToInt()}" }, { it.starBrightness },
        ) { d, v -> d.copy(starBrightness = v) }

        row = addSectionHeader(grid, row, PcStrings.desktop("Sunlight & Horizon"))
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sunlight Red"), "eep_sun_r",
            0f, 1.5f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.sunlightR },
        ) { d, v -> d.copy(sunlightR = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sunlight Green"), "eep_sun_g",
            0f, 1.5f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.sunlightG },
        ) { d, v -> d.copy(sunlightG = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sunlight Blue"), "eep_sun_b",
            0f, 1.5f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.sunlightB },
        ) { d, v -> d.copy(sunlightB = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Ambient Light"), "eep_ambient",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.ambientLevel },
        ) { d, v -> d.copy(ambientLevel = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Horizon Red"), "eep_hor_r",
            0f, 1.2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.blueHorizonR },
        ) { d, v -> d.copy(blueHorizonR = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Horizon Green"), "eep_hor_g",
            0f, 1.2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.blueHorizonG },
        ) { d, v -> d.copy(blueHorizonG = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Horizon Blue"), "eep_hor_b",
            0f, 1.2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.blueHorizonB },
        ) { d, v -> d.copy(blueHorizonB = v) }

        row = addSectionHeader(grid, row, PcStrings.desktop("Atmosphere, Clouds & IBL"))
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Haze Horizon"), "eep_haze_hor",
            0f, 2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.hazeHorizon },
        ) { d, v -> d.copy(hazeHorizon = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Haze Density"), "eep_haze_den",
            0f, 3f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.hazeDensity },
        ) { d, v -> d.copy(hazeDensity = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Cloud Coverage"), "eep_cloud_cov",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.cloudShadow },
        ) { d, v -> d.copy(cloudShadow = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Cloud Scale"), "eep_cloud_scale",
            0.1f, 3f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.cloudScale },
        ) { d, v -> d.copy(cloudScale = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Sky Gamma"), "eep_gamma",
            0.4f, 3f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.gamma },
        ) { d, v -> d.copy(gamma = v) }
        addSliderNumericRow(
            grid, row, PcStrings.desktop("Probe Ambiance"), "eep_probe_amb",
            0f, 2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.probeAmbiance },
        ) { d, v -> d.copy(probeAmbiance = v) }

        return JScrollPane(grid)
    }

    private fun buildWaterTab(): JComponent {
        val grid = JPanel(GridBagLayout())
        var row = 0
        row = addSectionHeader(grid, row, PcStrings.desktop("Water Absorption & Fog"))
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Water Fog Red"), "eep_water_r",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.fogR },
        ) { d, v -> d.copy(fogR = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Water Fog Green"), "eep_water_g",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.fogG },
        ) { d, v -> d.copy(fogG = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Water Fog Blue"), "eep_water_b",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.fogB },
        ) { d, v -> d.copy(fogB = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Fog Density"), "eep_water_den",
            0f, 10f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.waterFogDensity },
        ) { d, v -> d.copy(waterFogDensity = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Underwater Fog Mod"), "eep_underwater_mod",
            0.05f, 2f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.underwaterFogMod },
        ) { d, v -> d.copy(underwaterFogMod = v) }

        row = addSectionHeader(grid, row, PcStrings.desktop("Surface & Reflections"))
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Fresnel Scale"), "eep_fresnel_scale",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.fresnelScale },
        ) { d, v -> d.copy(fresnelScale = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Fresnel Offset"), "eep_fresnel_off",
            0f, 1f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.fresnelOffset },
        ) { d, v -> d.copy(fresnelOffset = v) }
        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Blur Multiplier"), "eep_blur_mult",
            0f, 0.25f, 1000, PcSliderValueUnit.MULTIPLIER, ::fmt3, { it.blurMultiplier },
        ) { d, v -> d.copy(blurMultiplier = v) }
        addSliderNumericRow(
            grid, row, PcStrings.desktop("Wave Speed"), "eep_wave_speed",
            -3f, 3f, 100, PcSliderValueUnit.MULTIPLIER, ::fmt2, { it.waveSpeed },
        ) { d, v -> d.copy(waveSpeed = v) }

        return JScrollPane(grid)
    }

    private fun buildDayCycleTab(): JComponent {
        val grid = JPanel(GridBagLayout())
        var row = 0
        row = addSectionHeader(grid, row, PcStrings.desktop("Day Cycle Mode & Scrubber"))

        val modeGroup = ButtonGroup().apply {
            add(fixedModeButton)
            add(fourPhaseModeButton)
        }
        val modeRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            add(fixedModeButton)
            add(fourPhaseModeButton)
        }
        val gbc = GridBagConstraints().apply {
            gridx = 0
            gridy = row++
            gridwidth = 3
            fill = GridBagConstraints.HORIZONTAL
            weightx = 1.0
            insets = Insets(2, 4, 6, 4)
        }
        grid.add(modeRow, gbc)

        row = addSliderNumericRow(
            grid, row, PcStrings.desktop("Time of Day Scrub"), "eep_day_scrub",
            0f, 1f, 1000, PcSliderValueUnit.MULTIPLIER, ::formatCycleHour, { it.timeOfDayFraction },
        ) { d, v -> d.copy(timeOfDayFraction = v, useFourPhaseCycle = true) }

        addSliderNumericRow(
            grid, row, PcStrings.desktop("Day Length (hrs)"), "eep_day_length",
            1f, 24f, 10, PcSliderValueUnit.MULTIPLIER, { "${fmt1(it)} h" }, { it.dayLengthHours },
        ) { d, v -> d.copy(dayLengthHours = v) }

        return JScrollPane(grid)
    }

    private fun addSectionHeader(grid: JPanel, row: Int, title: String): Int {
        val label = JLabel(title).apply {
            font = font.deriveFont(Font.BOLD)
            border = BorderFactory.createEmptyBorder(6, 2, 2, 2)
        }
        val gbc = GridBagConstraints().apply {
            gridx = 0
            gridy = row
            gridwidth = 3
            anchor = GridBagConstraints.WEST
            fill = GridBagConstraints.HORIZONTAL
            weightx = 1.0
            insets = Insets(4, 4, 2, 4)
        }
        grid.add(label, gbc)
        return row + 1
    }

    private fun addSliderNumericRow(
        grid: JPanel,
        row: Int,
        labelText: String,
        controlName: String,
        min: Float,
        max: Float,
        scale: Int,
        unit: PcSliderValueUnit,
        formatter: (Float) -> String,
        getter: (PcEepDraftState) -> Float,
        updater: (PcEepDraftState, Float) -> PcEepDraftState,
    ): Int {
        val minInt = (min * scale).roundToInt()
        val maxInt = (max * scale).roundToInt()
        val initial = getter(draft).coerceIn(min, max)
        val slider = PcAccessibleControls.accessibleSlider(
            label = labelText,
            value = initial,
            min = minInt,
            max = maxInt,
            unit = unit,
            initialSliderValue = (initial * scale).roundToInt().coerceIn(minInt, maxInt),
            valueTransform = { it.toFloat() / scale.toFloat() },
        ).apply {
            name = controlName
        }
        val numericField = PcAccessibleControls.accessibleTextField(
            label = "$labelText value",
            text = formatNumericInput(initial, scale),
            columns = 6,
            accessibleDescription = formatter(initial),
        ).apply {
            name = "${controlName}_input"
            toolTipText = formatter(initial)
        }

        slider.addChangeListener {
            if (updatingControls) return@addChangeListener
            val nextVal = (slider.value.toFloat() / scale.toFloat()).coerceIn(min, max)
            updatingControls = true
            try {
                numericField.text = formatNumericInput(nextVal, scale)
                numericField.toolTipText = formatter(nextVal)
            } finally {
                updatingControls = false
            }
            updateDraftAndPreview { d -> updater(d, nextVal) }
        }

        fun commitNumericField() {
            if (updatingControls) return
            val parsed = numericField.text.trim().toFloatOrNull()
            if (parsed == null || !parsed.isFinite()) {
                updatingControls = true
                try {
                    numericField.text = formatNumericInput(getter(draft), scale)
                } finally {
                    updatingControls = false
                }
                return
            }
            val clamped = parsed.coerceIn(min, max)
            updatingControls = true
            try {
                slider.value = (clamped * scale).roundToInt().coerceIn(minInt, maxInt)
                numericField.text = formatNumericInput(clamped, scale)
                numericField.toolTipText = formatter(clamped)
            } finally {
                updatingControls = false
            }
            updateDraftAndPreview { d -> updater(d, clamped) }
        }

        numericField.addActionListener { commitNumericField() }
        numericField.addFocusListener(
            object : FocusAdapter() {
                override fun focusLost(e: FocusEvent?) = commitNumericField()
            },
        )

        val rowLabel = PcAccessibleControls.accessibleLabel(labelText, slider)
        val labelGbc = GridBagConstraints().apply {
            gridx = 0
            gridy = row
            anchor = GridBagConstraints.WEST
            insets = Insets(2, 4, 2, 6)
        }
        val sliderGbc = GridBagConstraints().apply {
            gridx = 1
            gridy = row
            fill = GridBagConstraints.HORIZONTAL
            weightx = 1.0
            insets = Insets(2, 2, 2, 6)
        }
        val fieldGbc = GridBagConstraints().apply {
            gridx = 2
            gridy = row
            anchor = GridBagConstraints.EAST
            insets = Insets(2, 2, 2, 4)
        }
        grid.add(rowLabel, labelGbc)
        grid.add(slider, sliderGbc)
        grid.add(numericField, fieldGbc)

        boundControls += BoundControl(slider, numericField, min, max, scale, formatter, getter)
        return row + 1
    }

    private fun syncControlsFromDraft() {
        updatingControls = true
        try {
            for (c in boundControls) {
                val v = c.getter(draft).coerceIn(c.min, c.max)
                val minInt = (c.min * c.scale).roundToInt()
                val maxInt = (c.max * c.scale).roundToInt()
                c.slider.value = (v * c.scale).roundToInt().coerceIn(minInt, maxInt)
                c.field.text = formatNumericInput(v, c.scale)
                c.field.toolTipText = c.formatter(v)
            }
            fixedModeButton.isSelected = !draft.useFourPhaseCycle
            fourPhaseModeButton.isSelected = draft.useFourPhaseCycle
        } finally {
            updatingControls = false
        }
    }

    private fun previewLocally(state: PcEepDraftState) {
        if (!eepSession.canSetEnvironment()) {
            statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            updateControlStates()
            return
        }
        val sky = state.buildSky()
        val water = state.buildWater()
        val cleanName = assetNameField.text.trim().ifBlank { "Linkpoint Environment" }
        if (state.useFourPhaseCycle) {
            val cycle = PcEnvironmentSerializer.presetFourPointDayCycle(
                baseSky = sky,
                water = water,
                name = cleanName,
                cloudScale = state.cloudScale.toDouble(),
                reflectionProbeAmbiance = state.probeAmbiance.toDouble(),
            )
            eepSession.setPreviewDayCycle(
                dayCycle = cycle,
                dayLength = (state.dayLengthHours * 3600f).toDouble(),
                scrubFraction = state.timeOfDayFraction.toDouble(),
            )
        } else {
            eepSession.setFixedEnvironment(sky, water, sourceAssetId = null, presetLabel = cleanName)
        }
    }

    private fun updateDraftAndPreview(transform: (PcEepDraftState) -> PcEepDraftState) {
        val next = transform(draft)
        draft = next
        if (next.useFourPhaseCycle != fourPhaseModeButton.isSelected) {
            updatingControls = true
            try {
                fixedModeButton.isSelected = !next.useFourPhaseCycle
                fourPhaseModeButton.isSelected = next.useFourPhaseCycle
            } finally {
                updatingControls = false
            }
        }
        previewLocally(next)
    }

    private suspend fun loadEntryIntoDraft(entry: PcEepInventoryEntry) {
        val assetId = entry.resolved.assetId ?: throw IllegalStateException("Selected item has no asset ID")
        SwingUtilities.invokeLater {
            working = true
            statusLabel.text = PcStrings.desktop("Loading ${entry.item.name}…")
            updateControlStates()
        }
        try {
            val parsed = eepSession.applySettingsAssetLocally(assetId, entry.item.name)
            SwingUtilities.invokeLater {
                if (parsed == null) {
                    statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
                    onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
                } else {
                    draft = PcEepDraftState.fromParsedSettings(parsed, eepSession.currentSample())
                    assetNameField.text = entry.item.name.ifBlank { parsed.name }.take(63)
                    saveTargetCombo.selectedItem = when (parsed) {
                        is PcParsedEnvironmentSettings.SkySettings -> PcEepSaveTarget.SKY
                        is PcParsedEnvironmentSettings.WaterSettings -> PcEepSaveTarget.WATER
                        is PcParsedEnvironmentSettings.DayCycleSettings -> PcEepSaveTarget.DAY_CYCLE
                    }
                    tabbedPane.selectedIndex = when (parsed) {
                        is PcParsedEnvironmentSettings.SkySettings -> 0
                        is PcParsedEnvironmentSettings.WaterSettings -> 1
                        is PcParsedEnvironmentSettings.DayCycleSettings -> 2
                    }
                    syncControlsFromDraft()
                    val msg = "Loaded ${entry.item.name} into EEP Studio."
                    statusLabel.text = PcStrings.desktop(msg)
                    onStatus(msg)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = e.message ?: "Could not load Settings asset"
            SwingUtilities.invokeLater {
                statusLabel.text = PcStrings.desktop(err)
                onStatus(err)
            }
        } finally {
            SwingUtilities.invokeLater {
                working = false
                updateControlStates()
            }
        }
    }

    fun saveDraftToInventory() {
        val snapshot = draft
        val target = (saveTargetCombo.selectedItem as? PcEepSaveTarget) ?: PcEepSaveTarget.DAY_CYCLE
        val name = assetNameField.text.trim().ifBlank { "Linkpoint EEP" }.take(63)
        working = true
        statusLabel.text = PcStrings.desktop("Saving $name (${target.label}) to inventory…")
        updateControlStates()
        scope.launch {
            try {
                val xml = snapshot.toSettingsXml(target, name)
                val uploaded = eepSession.saveSettingsAsset(name, xml)
                SwingUtilities.invokeLater {
                    val msg = "Saved EEP Settings asset to inventory (${uploaded.assetId})."
                    statusLabel.text = PcStrings.desktop(msg)
                    onStatus(msg)
                    embeddedPicker.refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.message ?: "Could not save Settings asset"
                SwingUtilities.invokeLater {
                    statusLabel.text = PcStrings.desktop(err)
                    onStatus(err)
                }
            } finally {
                SwingUtilities.invokeLater {
                    working = false
                    updateControlStates()
                }
            }
        }
    }

    fun applyDraftToGrid(parcelScope: Boolean) {
        if (!eepSession.hasExtEnvironmentCap) {
            val msg = "This region does not advertise ExtEnvironment."
            statusLabel.text = PcStrings.desktop(msg)
            onStatus(msg)
            updateControlStates()
            return
        }
        val parcelId = if (parcelScope) {
            eepSession.parcelLocalId ?: run {
                val msg = "No active parcel selected for parcel EEP apply."
                statusLabel.text = PcStrings.desktop(msg)
                onStatus(msg)
                return
            }
        } else {
            null
        }
        val snapshot = draft
        val name = assetNameField.text.trim().ifBlank { "Linkpoint Environment" }
        working = true
        statusLabel.text = PcStrings.desktop(
            if (parcelScope) "Applying EEP environment to parcel…" else "Applying EEP environment to region…",
        )
        updateControlStates()
        scope.launch {
            try {
                val sky = snapshot.buildSky()
                val water = snapshot.buildWater()
                val cycle = if (snapshot.useFourPhaseCycle) {
                    PcEnvironmentSerializer.presetFourPointDayCycle(
                        baseSky = sky,
                        water = water,
                        name = name,
                        cloudScale = snapshot.cloudScale.toDouble(),
                        reflectionProbeAmbiance = snapshot.probeAmbiance.toDouble(),
                    )
                } else {
                    null
                }
                eepSession.applyEnvironmentToGrid(
                    sky = sky,
                    water = water,
                    parcelLocalId = parcelId,
                    dayLength = (snapshot.dayLengthHours * 3600f).toDouble(),
                    dayCycleOverride = cycle,
                )
                SwingUtilities.invokeLater {
                    val msg = if (parcelScope) "Applied EEP environment to parcel." else "Applied EEP environment to region."
                    statusLabel.text = PcStrings.desktop(msg)
                    onStatus(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.message ?: if (parcelScope) {
                    "Parcel EEP update denied"
                } else {
                    "Region EEP update requires estate manager rights"
                }
                SwingUtilities.invokeLater {
                    statusLabel.text = PcStrings.desktop(err)
                    onStatus(err)
                }
            } finally {
                SwingUtilities.invokeLater {
                    working = false
                    updateControlStates()
                }
            }
        }
    }

    fun revertToShared() {
        if (!eepSession.canSetEnvironment()) {
            statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            updateControlStates()
            return
        }
        if (eepSession.clearFixedEnvironment()) {
            draft = PcEepDraftState.fromSample(eepSession.currentSample())
            syncControlsFromDraft()
            val msg = "Reverted to shared region environment."
            statusLabel.text = PcStrings.desktop(msg)
            onStatus(msg)
        }
    }

    fun refresh() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { refresh() }
            return
        }
        val parcelLabel = eepSession.parcelName?.let { "Parcel: $it" }
        val regionLabel = eepSession.regionName?.let { "Region: $it" }
        headerSubtitleLabel.text = PcStrings.desktop(
            listOfNotNull(regionLabel, parcelLabel).joinToString(" · ").ifBlank { "Local / Region Environment" },
        )
        embeddedPicker.refresh()
        updateControlStates()
    }

    private fun updateControlStates() {
        val envAllowed = eepSession.canSetEnvironment()
        val hasExtEnv = eepSession.hasExtEnvironmentCap
        val hasParcel = eepSession.parcelLocalId != null
        rlvaLockedLabel.isVisible = !envAllowed

        val localControlsEnabled = envAllowed && !working
        for (c in boundControls) {
            c.slider.isEnabled = localControlsEnabled
            c.field.isEnabled = localControlsEnabled
            c.slider.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
        }
        fixedModeButton.isEnabled = localControlsEnabled
        fourPhaseModeButton.isEnabled = localControlsEnabled
        revertButton.isEnabled = localControlsEnabled

        saveInventoryButton.isEnabled = !working
        applyParcelButton.isEnabled = !working && hasExtEnv && hasParcel
        applyRegionButton.isEnabled = !working && hasExtEnv
        applyParcelButton.toolTipText = when {
            !hasExtEnv -> PcStrings.desktop("ExtEnvironment capability is not available in this region")
            !hasParcel -> PcStrings.desktop("No active parcel loaded")
            else -> null
        }
        applyRegionButton.toolTipText = if (!hasExtEnv) {
            PcStrings.desktop("ExtEnvironment capability is not available in this region")
        } else {
            null
        }
    }

    companion object {
        fun fmt1(v: Float): String = String.format(Locale.US, "%.1f", v)
        fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
        fun fmt3(v: Float): String = String.format(Locale.US, "%.3f", v)

        private fun formatNumericInput(v: Float, scale: Int): String = when {
            scale <= 1 -> "${v.roundToInt()}"
            scale <= 10 -> fmt1(v)
            scale <= 100 -> fmt2(v)
            else -> fmt3(v)
        }

        fun formatCycleHour(frac: Float): String {
            val totalMinutes = (frac.coerceIn(0f, 1f) * 24f * 60f).roundToInt() % (24 * 60)
            val h = totalMinutes / 60
            val m = totalMinutes % 60
            return String.format(Locale.US, "%02d:%02d SLT-cycle", h, m)
        }
    }
}
