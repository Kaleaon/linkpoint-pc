package app.linkpoint.pc

import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GridLayout
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.io.File
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JColorChooser
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Appearance picker for the Windows bridge app — the Swing translation
 * of Android's AppearanceBottomSheet / appearanceSettingsItems
 * (AppearancePicker.kt): all 21 layout packs and 64 colour packs,
 * filterable by the five palette families, switchable live in place
 * from both the login window and the session Settings tab.
 *
 * Includes:
 *  - [PcLiveDesignPreviewCard] live header preview with 72×48 Graphics2D
 *    wireframe, family/status/glass badges, and optional Pip-Boy CRT
 *    scanline overlay;
 *  - all 13 [PcAppearancePicker.FEATURED_COMBOS] one-tap chips with
 *    3-colour swatches;
 *  - 48×32 Graphics2D layout wireframes in every layout pack cell;
 *  - conditional CRT (Pip-Boy) and Glass (glass-capable packs) switches
 *    wired to [AppConfig.crtEffectsEnabled] and [AppConfig.glassEffectsEnabled];
 *  - unconditional [PcMovementPad] reset to [PcTouchJoystickState.NEUTRAL]
 *    whenever a palette, layout pack, or featured combo is applied;
 *  - collapsible colour-preset groups per [PcPaletteFamily] (mirror cycle 115).
 */
class AppearancePanel(
    initialPaletteKey: String,
    initialLayoutKey: String,
    initialCrtEffectsEnabled: Boolean = true,
    initialGlassEffectsEnabled: Boolean = true,
    private val onCrtEffectsChanged: (Boolean) -> Unit = {},
    private val onGlassEffectsChanged: (Boolean) -> Unit = {},
    private val onMovementPadReset: (PcTouchJoystickState) -> Unit = {},
    private val onSelect: (paletteKey: String, layoutKey: String) -> Unit,
    initialCustomThemeJson: String = "",
    initialCustomThemeActive: Boolean = false,
    private val onCustomThemeChanged: (json: String, active: Boolean) -> Unit = { _, _ -> },
) : JPanel(BorderLayout(0, 6)) {

    constructor(
        initialPaletteKey: String,
        initialLayoutKey: String,
        onSelect: (paletteKey: String, layoutKey: String) -> Unit,
    ) : this(
        initialPaletteKey = initialPaletteKey,
        initialLayoutKey = initialLayoutKey,
        initialCrtEffectsEnabled = true,
        initialGlassEffectsEnabled = true,
        onCrtEffectsChanged = {},
        onGlassEffectsChanged = {},
        onMovementPadReset = {},
        onSelect = onSelect,
    )

    private var paletteKey: String = PcPalettes.byKey(initialPaletteKey).key
    private var layoutKey: String = PcLayoutPacks.byKey(initialLayoutKey).key
    private var crtEffectsEnabled: Boolean = initialCrtEffectsEnabled
    private var glassEffectsEnabled: Boolean = initialGlassEffectsEnabled
    private var family: PcPaletteFamily = PcPaletteFamily.ALL
    private var suppressingEvents: Boolean = false

    private var customThemeDraft: PcCustomTheme =
        PcCustomThemeCodec.parsePersistedOrNull(initialCustomThemeJson)
            ?: PcCustomThemeCodec.themeFromPalette(PcPalettes.byKey(paletteKey))
    private var customThemeActive: Boolean =
        initialCustomThemeActive && PcCustomThemeCodec.parsePersistedOrNull(initialCustomThemeJson) != null
    private var activeCustomTokenKey: String = PcCustomThemeCodec.EDITABLE_THEME_TOKENS.first().key

    private var movementPadResetCounter: Int = 0
    private var lastResetState: PcTouchJoystickState = PcMovementPad.resetState()

    /** Trunk rule: all colour preset groups start minimized. */
    private val expandedGroups = mutableSetOf<PcPaletteFamily>()

    private val summaryLabel = JLabel()
    private val layoutSectionLabel = JLabel()
    private val layoutModel = DefaultListModel<PcLayoutPack>()
    private val layoutList = JList(layoutModel)
    private val familyCombo = PcAccessibleControls.accessibleComboBox("Family", PcPaletteFamily.entries.toTypedArray())

    // Live Design Preview Card widgets
    private val livePreviewCardPanel = JPanel(BorderLayout(10, 4))
    private val livePreviewWireframe = WireframePreviewCanvas(
        PcAppearancePicker.LIVE_PREVIEW_WIREFRAME_WIDTH_PX,
        PcAppearancePicker.LIVE_PREVIEW_WIREFRAME_HEIGHT_PX,
    )
    private val livePreviewTitleLabel = JLabel()
    private val livePreviewSubtitleLabel = JLabel()
    private val livePreviewFamilyBadge = JLabel()
    private val livePreviewStatusBadge = JLabel()
    private val livePreviewGlassBadge = JLabel()

    // Featured Combos strip (13 chips in a 4-column grid so no label truncates)
    private val featuredCombosGrid = JPanel(GridLayout(0, 4, 4, 4))
    private val featuredComboButtons = linkedMapOf<String, JButton>()

    // Main tabs: Presets & Layouts | Custom Theme Studio
    private val mainTabs = JTabbedPane()

    // Custom Theme Studio widgets
    private val customThemeActiveCheckBox = JCheckBox(PcStrings.desktop("Enable custom theme"))
    private val customThemeNameField = JTextField(18)
    private val customThemeStatusLabel = JLabel(" ")
    private val customContrastBanner = JLabel()
    private val customContrastList = JTextArea(8, 28)
    private val customTokenSwatchButtons = linkedMapOf<String, JButton>()
    private val customTokenHexFields = linkedMapOf<String, JTextField>()
    private val customActiveTokenLabel = JLabel()

    // Conditional CRT & Glass switches
    private val switchesPanel = JPanel()
    private val crtSwitchCheckBox = JCheckBox()
    private val glassSwitchCheckBox = JCheckBox()

    // Collapsible colour-preset groups
    private val activeSummarySwatches = SwatchStrip(14, 14)
    private val activeSummaryTitle = JLabel()
    private val activeSummarySubtitle = JLabel()
    private val expandAllButton = JButton(PcStrings.desktop("Expand all"))
    private val groupsColumn = JPanel()

    private val groupLists = mutableMapOf<PcPaletteFamily, JList<PcPaletteDef>>()
    private val groupToggleButtons = mutableMapOf<PcPaletteFamily, JButton>()
    private val groupPreviewStrips = mutableMapOf<PcPaletteFamily, SwatchStrip>()
    private val groupAccentBars = mutableMapOf<PcPaletteFamily, JPanel>()
    private val groupCards = mutableMapOf<PcPaletteFamily, JPanel>()

    init {
        PcLayoutPacks.ALL.forEach { layoutModel.addElement(it) }
        layoutList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        layoutList.fixedCellHeight = 44
        layoutList.cellRenderer = LayoutPackRenderer { resolvedColors() }
        layoutList.selectedIndex = PcLayoutPacks.ALL.indexOfFirst { it.key == layoutKey }.coerceAtLeast(0)
        layoutList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || suppressingEvents) return@addListSelectionListener
            val pack = layoutList.selectedValue ?: return@addListSelectionListener
            if (pack.key != layoutKey) {
                layoutKey = pack.key
                triggerMovementPadReset()
                refreshSummary()
                onSelect(paletteKey, layoutKey)
            }
        }

        familyCombo.addActionListener {
            family = familyCombo.selectedItem as? PcPaletteFamily ?: PcPaletteFamily.ALL
            refillPalettes()
        }

        expandAllButton.addActionListener {
            if (allVisibleExpanded()) minimizeAllGroups() else expandAllGroups()
        }

        crtSwitchCheckBox.isSelected = crtEffectsEnabled
        crtSwitchCheckBox.addActionListener {
            if (suppressingEvents) return@addActionListener
            setCrtEffectsEnabled(crtSwitchCheckBox.isSelected)
        }

        glassSwitchCheckBox.isSelected = glassEffectsEnabled
        glassSwitchCheckBox.addActionListener {
            if (suppressingEvents) return@addActionListener
            setGlassEffectsEnabled(glassSwitchCheckBox.isSelected)
        }

        // ---- Top stack: header + Live Design Preview Card + 12 Featured Combos ----
        val topStack = JPanel()
        topStack.layout = BoxLayout(topStack, BoxLayout.Y_AXIS)

        val header = JPanel(BorderLayout())
        header.add(summaryLabel, BorderLayout.WEST)
        val familyRow = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 2))
        familyRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Family"), familyCombo))
        familyRow.add(familyCombo)
        header.add(familyRow, BorderLayout.EAST)
        topStack.add(header)

        // Live Design Preview Card
        livePreviewCardPanel.isOpaque = true
        livePreviewCardPanel.add(livePreviewWireframe, BorderLayout.WEST)
        val previewTextCol = JPanel()
        previewTextCol.isOpaque = false
        previewTextCol.layout = BoxLayout(previewTextCol, BoxLayout.Y_AXIS)
        livePreviewTitleLabel.font = livePreviewTitleLabel.font.deriveFont(Font.BOLD, 13f)
        livePreviewTitleLabel.alignmentX = Component.LEFT_ALIGNMENT
        livePreviewSubtitleLabel.alignmentX = Component.LEFT_ALIGNMENT
        previewTextCol.add(livePreviewTitleLabel)
        previewTextCol.add(livePreviewSubtitleLabel)
        val badgeRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        badgeRow.isOpaque = false
        badgeRow.alignmentX = Component.LEFT_ALIGNMENT
        for (badge in listOf(livePreviewFamilyBadge, livePreviewStatusBadge, livePreviewGlassBadge)) {
            badge.isOpaque = true
            badge.font = badge.font.deriveFont(Font.BOLD, 11f)
            badgeRow.add(badge)
        }
        previewTextCol.add(badgeRow)
        livePreviewCardPanel.add(previewTextCol, BorderLayout.CENTER)
        topStack.add(livePreviewCardPanel)
        add(topStack, BorderLayout.NORTH)

        // Featured Design Combos strip (all 13 combos) inside Presets tab
        val combosSection = JPanel(BorderLayout(0, 3))
        combosSection.border = BorderFactory.createEmptyBorder(4, 2, 4, 2)
        combosSection.add(JLabel(PcTheme.headerText("Featured combos (${PcAppearancePicker.FEATURED_COMBOS.size})")), BorderLayout.NORTH)
        for (combo in PcAppearancePicker.FEATURED_COMBOS) {
            val btn = JButton(combo.label)
            btn.horizontalAlignment = JButton.LEFT
            btn.margin = java.awt.Insets(3, 6, 3, 6)
            btn.addActionListener { applyFeaturedCombo(combo.id) }
            featuredComboButtons[combo.id] = btn
            featuredCombosGrid.add(btn)
        }
        combosSection.add(featuredCombosGrid, BorderLayout.CENTER)

        // ---- Presets tab: Featured combos + Layout packs | Colour preset groups ----
        val summaryStrip = JPanel(BorderLayout())
        summaryStrip.add(activeSummarySwatches, BorderLayout.WEST)
        val summaryText = JPanel()
        summaryText.layout = BoxLayout(summaryText, BoxLayout.Y_AXIS)
        summaryText.add(activeSummaryTitle)
        summaryText.add(activeSummarySubtitle)
        summaryStrip.add(summaryText, BorderLayout.CENTER)

        groupsColumn.layout = BoxLayout(groupsColumn, BoxLayout.Y_AXIS)
        groupsColumn.add(summaryStrip)
        val expandRow = JPanel(FlowLayout(FlowLayout.LEFT))
        expandRow.add(expandAllButton)
        groupsColumn.add(expandRow)

        switchesPanel.layout = BoxLayout(switchesPanel, BoxLayout.Y_AXIS)
        switchesPanel.border = BorderFactory.createEmptyBorder(4, 2, 2, 2)
        switchesPanel.add(crtSwitchCheckBox)
        switchesPanel.add(glassSwitchCheckBox)

        val lists = JPanel(BorderLayout(6, 0))
        val layoutPane = JScrollPane(layoutList)
        layoutPane.preferredSize = Dimension(350, 260)
        val left = JPanel(BorderLayout(0, 4))
        left.add(layoutSectionLabel, BorderLayout.NORTH)
        left.add(layoutPane, BorderLayout.CENTER)
        left.add(switchesPanel, BorderLayout.SOUTH)

        val right = JPanel(BorderLayout(0, 4))
        right.add(JLabel(PcTheme.headerText("Colour pack (${PcPalettes.ALL.size})")), BorderLayout.NORTH)
        val groupsScroll = JScrollPane(groupsColumn)
        groupsScroll.preferredSize = Dimension(410, 260)
        right.add(groupsScroll, BorderLayout.CENTER)

        lists.add(left, BorderLayout.WEST)
        lists.add(right, BorderLayout.CENTER)

        val presetsTab = JPanel(BorderLayout(0, 4))
        presetsTab.add(combosSection, BorderLayout.NORTH)
        presetsTab.add(lists, BorderLayout.CENTER)

        val studioTab = buildCustomThemeStudioTab()
        mainTabs.addTab(PcStrings.desktop("Presets & Layouts"), presetsTab)
        mainTabs.addTab(PcStrings.desktop("Custom Theme Studio"), studioTab)
        add(mainTabs, BorderLayout.CENTER)

        refillPalettes()
        refreshCustomThemeUi()
        refreshSummary()
        preferredSize = Dimension(880, 620)
    }

    // ---- public state (also the SelfTest hooks) ----

    /** Groups currently rendered, in trunk order, after the family filter. */
    fun visibleGroups(): List<PcPaletteFamily> =
        if (family == PcPaletteFamily.ALL) PcPresetGroupStyle.GROUP_ORDER else listOf(family)

    fun isGroupExpanded(group: PcPaletteFamily): Boolean = group in expandedGroups

    fun allVisibleExpanded(): Boolean =
        visibleGroups().isNotEmpty() && visibleGroups().all { it in expandedGroups }

    fun toggleGroup(group: PcPaletteFamily) {
        if (group in expandedGroups) expandedGroups.remove(group) else expandedGroups.add(group)
        refreshGroup(group)
        refreshExpandAllButton()
    }

    fun expandAllGroups() {
        expandedGroups.addAll(visibleGroups())
        visibleGroups().forEach { refreshGroup(it) }
        refreshExpandAllButton()
    }

    fun minimizeAllGroups() {
        expandedGroups.removeAll(visibleGroups().toSet())
        visibleGroups().forEach { refreshGroup(it) }
        refreshExpandAllButton()
    }

    fun groupPaletteKeys(group: PcPaletteFamily): List<String> =
        PcPresetGroupStyle.palettesIn(group).map { it.key }

    /** Trunk badge text: "$count presets". */
    fun groupCountText(group: PcPaletteFamily): String =
        "${PcPresetGroupStyle.palettesIn(group).size} presets"

    fun groupToggleText(group: PcPaletteFamily): String = buildGroupToggleText(group)

    /** Colours currently painted in the group's minimized preview strip. */
    fun previewSwatchColors(group: PcPaletteFamily): List<Color> =
        groupPreviewStrips[group]?.colors ?: emptyList()

    fun activeSummaryTitle(): String = activeSummaryTitle.text

    fun activeSummarySubtitle(): String = activeSummarySubtitle.text

    fun selectedFamily(): PcPaletteFamily = family

    fun setFamily(next: PcPaletteFamily) {
        familyCombo.selectedItem = next
        // The combo listener fires refillPalettes(); if the value was
        // already selected no event fires, so refill explicitly.
        family = next
        refillPalettes()
    }

    fun selectedPaletteKey(): String = paletteKey

    fun selectedLayoutKey(): String = layoutKey

    /** Select a layout pack by key through the same path as a user click. */
    fun selectLayout(key: String) {
        val pack = PcLayoutPacks.byKey(key)
        val idx = PcLayoutPacks.ALL.indexOfFirst { it.key == pack.key }
        if (idx >= 0) layoutList.selectedIndex = idx
    }

    /** Apply one of the 12 [PcAppearancePicker.FEATURED_COMBOS] in a single tap. */
    fun applyFeaturedCombo(id: String): Boolean {
        val combo = PcAppearancePicker.featuredComboById(id) ?: return false
        val targetLayout = PcLayoutPacks.byKey(combo.layoutKey).key
        val targetPalette = PcPalettes.byKey(combo.paletteKey).key
        layoutKey = targetLayout
        paletteKey = targetPalette
        suppressingEvents = true
        try {
            val lIdx = PcLayoutPacks.ALL.indexOfFirst { it.key == layoutKey }
            if (lIdx >= 0) layoutList.selectedIndex = lIdx
            val targetGroup = PcPalettes.byKey(paletteKey).family()
            for ((group, list) in groupLists) {
                if (group == targetGroup) {
                    val pIdx = PcPresetGroupStyle.palettesIn(group).indexOfFirst { it.key == paletteKey }
                    if (pIdx >= 0) list.selectedIndex = pIdx
                } else if (list.selectedValue != null) {
                    list.clearSelection()
                }
            }
        } finally {
            suppressingEvents = false
        }
        triggerMovementPadReset()
        refreshSummary()
        onSelect(paletteKey, layoutKey)
        return true
    }

    fun featuredComboIds(): List<String> = featuredComboButtons.keys.toList()

    fun livePreviewCard(): PcLiveDesignPreviewCard {
        val activePalette = PcPalettes.byKey(paletteKey)
        val activeLayout = PcLayoutPacks.byKey(layoutKey)
        return PcAppearancePicker.liveDesignPreviewCard(
            layout = activeLayout,
            palette = activePalette,
            colors = resolvedColors(),
            crtEffectsEnabled = crtEffectsEnabled,
            glassEffectsEnabled = glassEffectsEnabled,
        )
    }

    fun isCrtSwitchVisible(): Boolean = crtSwitchCheckBox.isVisible

    fun isCrtEffectsEnabled(): Boolean = crtEffectsEnabled

    fun setCrtEffectsEnabled(enabled: Boolean) {
        crtEffectsEnabled = enabled
        suppressingEvents = true
        try {
            crtSwitchCheckBox.isSelected = enabled
        } finally {
            suppressingEvents = false
        }
        refreshSummary()
        onCrtEffectsChanged(enabled)
    }

    fun isGlassSwitchVisible(): Boolean = glassSwitchCheckBox.isVisible

    fun isGlassEffectsEnabled(): Boolean = glassEffectsEnabled

    fun setGlassEffectsEnabled(enabled: Boolean) {
        glassEffectsEnabled = enabled
        suppressingEvents = true
        try {
            glassSwitchCheckBox.isSelected = enabled
        } finally {
            suppressingEvents = false
        }
        refreshSummary()
        onGlassEffectsChanged(enabled)
    }

    /** Number of times [PcMovementPad] was reset to NEUTRAL by picker selections. */
    fun movementPadResetCount(): Int = movementPadResetCounter

    /** Last movement pad state emitted by a picker selection (always NEUTRAL). */
    fun lastMovementPadState(): PcTouchJoystickState = lastResetState

    /**
     * Select a palette by key through the same listener path a user click
     * takes: expands the palette's group and selects its row. If the
     * palette's group is filtered out, the family filter resets to ALL
     * first so the row exists to select.
     */
    fun selectPalette(key: String) {
        val pal = PcPalettes.byKey(key)
        val group = pal.family()
        if (group !in visibleGroups()) setFamily(PcPaletteFamily.ALL)
        if (group !in expandedGroups) {
            expandedGroups.add(group)
            refreshGroup(group)
            refreshExpandAllButton()
        }
        val list = groupLists[group] ?: return
        val idx = PcPresetGroupStyle.palettesIn(group).indexOfFirst { it.key == pal.key }
        if (idx >= 0) list.selectedIndex = idx
    }

    // ---- Custom Theme Studio public API (also SelfTest hooks) ----

    fun selectStudioTab(studio: Boolean) {
        mainTabs.selectedIndex = if (studio) 1 else 0
    }

    fun isCustomThemeActive(): Boolean = customThemeActive

    fun customThemeDraft(): PcCustomTheme = customThemeDraft

    fun customThemeContrastWarnings(): List<PcThemeContrastWarning> =
        PcCustomThemeCodec.auditCustomThemeContrast(
            customThemeDraft.colors,
            PcCustomThemeCodec.fallbackColorsForPalette(PcPalettes.byKey(paletteKey)),
        )

    fun customThemeStatusMessage(): String = customThemeStatusLabel.text

    fun setCustomThemeActive(active: Boolean) {
        customThemeActive = active
        customThemeDraft = customThemeDraft.copy(active = active)
        suppressingEvents = true
        try {
            customThemeActiveCheckBox.isSelected = active
        } finally {
            suppressingEvents = false
        }
        persistAndNotifyCustomTheme()
    }

    fun setCustomThemeToken(tokenKey: String, hex: String): Boolean {
        if (!PcCustomThemeCodec.isValidHexColor(hex)) return false
        if (PcCustomThemeCodec.EDITABLE_THEME_TOKENS.none { it.key == tokenKey }) return false
        val normalized = PcCustomThemeCodec.normalizeHexColor(hex)
        val updatedColors = LinkedHashMap(customThemeDraft.colors)
        updatedColors[tokenKey] = normalized
        customThemeDraft = customThemeDraft.copy(colors = updatedColors)
        activeCustomTokenKey = tokenKey
        customThemeStatusLabel.text = PcStrings.desktop("Updated $tokenKey to $normalized")
        refreshCustomThemeUi()
        refreshSummary()
        return true
    }

    fun importCustomThemeJson(json: String): PcThemeValidationResult {
        val result = PcCustomThemeCodec.validateThemeJson(json)
        if (result.valid && result.theme != null) {
            customThemeDraft = result.theme.copy(active = true)
            customThemeActive = true
            customThemeStatusLabel.text = PcStrings.desktop("Imported custom theme: ${result.theme.name}")
            persistAndNotifyCustomTheme()
        } else {
            val msg = result.errors.firstOrNull()?.formatMessage() ?: "Invalid theme JSON"
            customThemeStatusLabel.text = PcStrings.desktop("Import failed: $msg")
        }
        return result
    }

    fun importCustomThemeShareLink(linkOrJson: String): PcThemeValidationResult {
        val trimmed = linkOrJson.trim()
        if (trimmed.startsWith("{")) {
            return importCustomThemeJson(trimmed)
        }
        val decoded = PcCustomThemeCodec.decodeSharedTheme(trimmed)
        if (decoded != null) {
            customThemeDraft = decoded.copy(active = true)
            customThemeActive = true
            customThemeStatusLabel.text = PcStrings.desktop("Imported theme: ${decoded.name}")
            persistAndNotifyCustomTheme()
            return PcThemeValidationResult(valid = true, errors = emptyList(), theme = customThemeDraft)
        }
        val err = PcThemeValidationError.InvalidJsonSyntax("Invalid share link or theme payload")
        customThemeStatusLabel.text = PcStrings.desktop("Import failed: ${err.formatMessage()}")
        return PcThemeValidationResult(valid = false, errors = listOf(err), theme = null)
    }

    fun exportCustomThemeJson(): String = PcCustomThemeCodec.toJsonString(customThemeDraft, pretty = true)

    fun exportCustomThemeShareLink(): String = PcCustomThemeCodec.encodeShareLink(customThemeDraft)

    fun resetCustomTheme() {
        customThemeDraft = PcCustomThemeCodec.themeFromPalette(PcPalettes.byKey(paletteKey), active = false)
        customThemeActive = false
        customThemeStatusLabel.text = PcStrings.desktop("Reset custom theme to active palette")
        persistAndNotifyCustomTheme()
    }

    // ---- internals ----

    private fun resolvedColors(): PcThemeColors {
        val base = PcPalettes.byKey(paletteKey)
        val effective = if (customThemeActive) {
            PcCustomThemeCodec.mergeWithPalette(base, customThemeDraft.copy(active = true))
        } else {
            base
        }
        return PcTheme.resolve(effective, PcLayoutPacks.byKey(layoutKey))
    }

    private fun persistAndNotifyCustomTheme() {
        val trimmedName = PcCustomThemeCodec.normalizeThemeName(customThemeNameField.text)
        customThemeDraft = customThemeDraft.copy(name = trimmedName, active = customThemeActive)
        triggerMovementPadReset()
        refreshCustomThemeUi()
        refreshSummary()
        val json = PcCustomThemeCodec.toJsonString(customThemeDraft, pretty = false)
        onCustomThemeChanged(json, customThemeActive)
    }

    private fun buildCustomThemeStudioTab(): JPanel {
        val root = JPanel(BorderLayout(6, 6))
        root.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        // Top controls: active toggle, theme name, seed & reset buttons
        val topBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        customThemeActiveCheckBox.isSelected = customThemeActive
        customThemeActiveCheckBox.addActionListener {
            if (suppressingEvents) return@addActionListener
            setCustomThemeActive(customThemeActiveCheckBox.isSelected)
        }
        topBar.add(customThemeActiveCheckBox)
        topBar.add(JLabel(PcStrings.desktop("Theme name")))
        customThemeNameField.text = customThemeDraft.name
        customThemeNameField.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent?) {
                val cleaned = PcCustomThemeCodec.normalizeThemeName(customThemeNameField.text)
                customThemeNameField.text = cleaned
                customThemeDraft = customThemeDraft.copy(name = cleaned)
            }
        })
        topBar.add(customThemeNameField)

        val seedBtn = JButton(PcStrings.desktop("Seed from palette"))
        seedBtn.addActionListener {
            customThemeDraft = PcCustomThemeCodec.themeFromPalette(PcPalettes.byKey(paletteKey), active = customThemeActive)
            customThemeStatusLabel.text = PcStrings.desktop("Seeded tokens from ${PcPalettes.byKey(paletteKey).name}")
            refreshCustomThemeUi()
            refreshSummary()
        }
        topBar.add(seedBtn)

        val resetBtn = JButton(PcStrings.desktop("Reset"))
        resetBtn.addActionListener { resetCustomTheme() }
        topBar.add(resetBtn)

        // Quick-picker swatch bar (8 swatches applied to the selected token)
        val quickBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        quickBar.add(JLabel(PcStrings.desktop("Quick swatches:")))
        quickBar.add(customActiveTokenLabel)
        for (swatch in PcCustomThemeCodec.QUICK_PICKER_SWATCHES) {
            val swatchBtn = JButton("")
            swatchBtn.margin = java.awt.Insets(0, 0, 0, 0)
            swatchBtn.preferredSize = Dimension(24, 22)
            swatchBtn.background = PcCustomThemeCodec.parseHexToColor(swatch.hex) ?: Color.GRAY
            swatchBtn.isOpaque = true
            swatchBtn.toolTipText = "${swatch.name} (${swatch.hex})"
            swatchBtn.addActionListener {
                setCustomThemeToken(activeCustomTokenKey, swatch.hex)
                if (customThemeActive) persistAndNotifyCustomTheme()
            }
            quickBar.add(swatchBtn)
        }

        val northCol = JPanel()
        northCol.layout = BoxLayout(northCol, BoxLayout.Y_AXIS)
        northCol.add(topBar)
        northCol.add(quickBar)
        root.add(northCol, BorderLayout.NORTH)

        // Center-left: 15 editable color token rows
        val tokensGrid = JPanel(GridLayout(0, 1, 0, 4))
        tokensGrid.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
        for (token in PcCustomThemeCodec.EDITABLE_THEME_TOKENS) {
            val row = JPanel(BorderLayout(6, 0))
            val lbl = JLabel(PcStrings.desktop(token.label))
            lbl.preferredSize = Dimension(160, 24)
            row.add(lbl, BorderLayout.WEST)

            val rightControls = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0))
            val swatchBtn = JButton("")
            swatchBtn.margin = java.awt.Insets(0, 0, 0, 0)
            swatchBtn.preferredSize = Dimension(32, 24)
            swatchBtn.isOpaque = true
            swatchBtn.toolTipText = PcStrings.desktop("Pick color for ${token.label}")
            swatchBtn.addActionListener {
                activeCustomTokenKey = token.key
                refreshActiveTokenLabel()
                val fallback = PcCustomThemeCodec.fallbackColorsForPalette(PcPalettes.byKey(paletteKey))[token.key] ?: "#808080"
                val currentColor = PcCustomThemeCodec.parseHexToColor(customThemeDraft.colors[token.key] ?: fallback) ?: Color.GRAY
                val picked = JColorChooser.showDialog(this, PcStrings.desktop("Choose ${token.label}"), currentColor)
                if (picked != null) {
                    val hex = PcCustomThemeCodec.colorToHex(picked)
                    setCustomThemeToken(token.key, hex)
                    if (customThemeActive) persistAndNotifyCustomTheme()
                }
            }
            customTokenSwatchButtons[token.key] = swatchBtn
            rightControls.add(swatchBtn)

            val hexField = JTextField(8)
            hexField.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            val commitHex = {
                val raw = hexField.text.trim()
                if (setCustomThemeToken(token.key, raw)) {
                    if (customThemeActive) persistAndNotifyCustomTheme()
                } else {
                    customThemeStatusLabel.text = PcStrings.desktop("Invalid hex for ${token.label}: expected #RRGGBB")
                    hexField.text = customThemeDraft.colors[token.key] ?: ""
                }
            }
            hexField.addActionListener { commitHex() }
            hexField.addFocusListener(object : FocusAdapter() {
                override fun focusGained(e: FocusEvent?) {
                    activeCustomTokenKey = token.key
                    refreshActiveTokenLabel()
                }
                override fun focusLost(e: FocusEvent?) {
                    val current = customThemeDraft.colors[token.key] ?: ""
                    if (hexField.text.trim().uppercase() != current) {
                        commitHex()
                    }
                }
            })
            customTokenHexFields[token.key] = hexField
            rightControls.add(hexField)

            row.add(rightControls, BorderLayout.EAST)
            tokensGrid.add(row)
        }
        val tokensScroll = JScrollPane(tokensGrid)
        tokensScroll.preferredSize = Dimension(430, 260)

        // Center-right: Live 34-pair WCAG AA contrast audit
        val auditPanel = JPanel(BorderLayout(4, 4))
        auditPanel.border = BorderFactory.createTitledBorder(PcStrings.desktop("WCAG AA Contrast Audit (34 pairs)"))
        customContrastBanner.font = customContrastBanner.font.deriveFont(Font.BOLD, 12f)
        auditPanel.add(customContrastBanner, BorderLayout.NORTH)
        customContrastList.isEditable = false
        customContrastList.lineWrap = true
        customContrastList.wrapStyleWord = true
        auditPanel.add(JScrollPane(customContrastList), BorderLayout.CENTER)

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tokensScroll, auditPanel)
        split.resizeWeight = 0.56
        root.add(split, BorderLayout.CENTER)

        // Bottom: Apply/Save, Import/Export JSON, Share Link copy/paste + status line
        val actionsBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        val applyBtn = JButton(PcStrings.desktop("Apply & Save"))
        applyBtn.addActionListener {
            customThemeActive = true
            suppressingEvents = true
            try {
                customThemeActiveCheckBox.isSelected = true
            } finally {
                suppressingEvents = false
            }
            customThemeStatusLabel.text = PcStrings.desktop("Applied custom theme: ${customThemeDraft.name}")
            persistAndNotifyCustomTheme()
        }
        actionsBar.add(applyBtn)

        val importJsonBtn = JButton(PcStrings.desktop("Import JSON…"))
        importJsonBtn.addActionListener {
            val chooser = JFileChooser()
            chooser.fileFilter = FileNameExtensionFilter(PcStrings.desktop("Theme JSON (*.json)"), "json")
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                val file = chooser.selectedFile
                val bytes = runCatching { file.readBytes() }.getOrNull()
                if (bytes == null) {
                    customThemeStatusLabel.text = PcStrings.desktop("Could not read file")
                } else if (bytes.size > PcCustomThemeCodec.MAX_THEME_FILE_SIZE) {
                    customThemeStatusLabel.text = PcStrings.desktop("File exceeds 500 KB limit")
                } else {
                    importCustomThemeJson(bytes.toString(Charsets.UTF_8))
                }
            }
        }
        actionsBar.add(importJsonBtn)

        val exportJsonBtn = JButton(PcStrings.desktop("Export JSON…"))
        exportJsonBtn.addActionListener {
            val chooser = JFileChooser()
            chooser.selectedFile = File(PcCustomThemeCodec.exportFileName(customThemeDraft))
            chooser.fileFilter = FileNameExtensionFilter(PcStrings.desktop("Theme JSON (*.json)"), "json")
            if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
                runCatching {
                    chooser.selectedFile.writeText(exportCustomThemeJson(), Charsets.UTF_8)
                    customThemeStatusLabel.text = PcStrings.desktop("Exported JSON to ${chooser.selectedFile.name}")
                }.onFailure {
                    customThemeStatusLabel.text = PcStrings.desktop("Export failed: ${it.message}")
                }
            }
        }
        actionsBar.add(exportJsonBtn)

        val copyLinkBtn = JButton(PcStrings.desktop("Copy Share Link"))
        copyLinkBtn.addActionListener {
            val link = exportCustomThemeShareLink()
            runCatching {
                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(link), null)
                customThemeStatusLabel.text = PcStrings.desktop("Copied share link (${link.length} chars)")
            }.onFailure {
                customThemeStatusLabel.text = PcStrings.desktop("Clipboard unavailable")
            }
        }
        actionsBar.add(copyLinkBtn)

        val pasteLinkBtn = JButton(PcStrings.desktop("Paste Share Link…"))
        pasteLinkBtn.addActionListener {
            val input = JOptionPane.showInputDialog(
                this,
                PcStrings.desktop("Paste share link (?theme=…) or v1 theme JSON:"),
                PcStrings.desktop("Import Share Link"),
                JOptionPane.PLAIN_MESSAGE,
            )
            if (!input.isNullOrBlank()) {
                importCustomThemeShareLink(input)
            }
        }
        actionsBar.add(pasteLinkBtn)

        val southCol = JPanel(BorderLayout(0, 2))
        southCol.add(actionsBar, BorderLayout.NORTH)
        southCol.add(customThemeStatusLabel, BorderLayout.SOUTH)
        root.add(southCol, BorderLayout.SOUTH)

        return root
    }

    private fun refreshActiveTokenLabel() {
        val label = PcCustomThemeCodec.EDITABLE_THEME_TOKENS.firstOrNull { it.key == activeCustomTokenKey }?.label ?: activeCustomTokenKey
        customActiveTokenLabel.text = "[$label]"
    }

    private fun refreshCustomThemeUi() {
        suppressingEvents = true
        try {
            customThemeActiveCheckBox.isSelected = customThemeActive
            if (customThemeNameField.text != customThemeDraft.name) {
                customThemeNameField.text = customThemeDraft.name
            }
            val fallbackColors = PcCustomThemeCodec.fallbackColorsForPalette(PcPalettes.byKey(paletteKey))
            for (token in PcCustomThemeCodec.EDITABLE_THEME_TOKENS) {
                val hex = customThemeDraft.colors[token.key] ?: fallbackColors[token.key] ?: "#808080"
                customTokenHexFields[token.key]?.text = hex
                customTokenSwatchButtons[token.key]?.background =
                    PcCustomThemeCodec.parseHexToColor(hex) ?: Color.GRAY
            }
            refreshActiveTokenLabel()
            val warnings = customThemeContrastWarnings()
            val totalPairs = PcCustomThemeCodec.CUSTOM_THEME_CONTRAST_PAIRS.size
            if (warnings.isEmpty()) {
                customContrastBanner.text = PcStrings.desktop("$totalPairs/$totalPairs pairs pass WCAG AA (4.5:1)")
                customContrastList.text = PcStrings.desktop("All $totalPairs WCAG AA contrast pairs pass.")
            } else {
                customContrastBanner.text =
                    PcStrings.desktop("${warnings.size} of $totalPairs pairs below 4.5:1 WCAG AA")
                customContrastList.text = warnings.joinToString("\n") { w ->
                    "• ${w.label}: ${"%.2f".format(w.ratio)}:1 (needs 4.5:1)"
                }
            }
            customContrastList.caretPosition = 0
        } finally {
            suppressingEvents = false
        }
    }

    private fun triggerMovementPadReset() {
        val neutral = PcMovementPad.resetState()
        lastResetState = neutral
        movementPadResetCounter += 1
        onMovementPadReset(neutral)
    }

    private fun buildGroupToggleText(group: PcPaletteFamily): String {
        val chevron = if (group in expandedGroups) "▾" else "▸"
        val label = PcTheme.headerText(group.label)
        val count = groupCountText(group)
        val active = PcPalettes.byKey(paletteKey)
        val activeMark = if (active.family() == group) " · Active: ${PcTheme.headerText(active.name)}" else ""
        return "$chevron $label — $count$activeMark"
    }

    private fun refreshExpandAllButton() {
        expandAllButton.text = if (allVisibleExpanded()) "Minimize all" else "Expand all"
    }

    private fun refreshGroup(group: PcPaletteFamily) {
        val expanded = group in expandedGroups
        val colors = resolvedColors()
        groupLists[group]?.isVisible = expanded
        groupToggleButtons[group]?.let { button ->
            button.text = buildGroupToggleText(group)
            button.accessibleContext.accessibleName =
                (if (expanded) "Minimize " else "Expand ") + group.label
            button.toolTipText = (if (expanded) "Minimize " else "Expand ") + group.label +
                " (${groupCountText(group)})"
        }
        val strip = groupPreviewStrips[group]
        if (strip != null) {
            strip.colors = PcPresetGroupStyle.previewSwatches(group, PcPalettes.byKey(paletteKey))
            strip.isVisible = !expanded
        }
        groupAccentBars[group]?.background = PcPresetGroupStyle.accent(group, colors)
        groupCards[group]?.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(PcPresetGroupStyle.accent(group, colors)),
            BorderFactory.createEmptyBorder(2, 2, 2, 2),
        )
        revalidate()
        repaint()
    }

    private fun styleBadge(label: JLabel, text: String?, style: PcAccentBadgeStyle?) {
        if (text == null || style == null) {
            label.isVisible = false
            return
        }
        label.isVisible = true
        label.text = " $text "
        label.background = style.background
        label.foreground = style.foreground
        label.border = if (style.border != null) {
            BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(style.border.color, style.border.widthPx.toInt().coerceAtLeast(1)),
                BorderFactory.createEmptyBorder(1, 4, 1, 4),
            )
        } else {
            BorderFactory.createEmptyBorder(2, 5, 2, 5)
        }
    }

    private fun refreshSummary() {
        val activePalette = PcPalettes.byKey(paletteKey)
        val activeLayout = PcLayoutPacks.byKey(layoutKey)
        val activeGroup = activePalette.family()
        val colors = resolvedColors()

        summaryLabel.text = "${activeLayout.name} · ${activePalette.name}"
        activeSummaryTitle.text = "Active: ${PcTheme.headerText(activePalette.name)}"
        activeSummarySubtitle.text = "${activeGroup.label} · Tap any preset group below to expand"
        activeSummarySwatches.colors = activePalette.fiveSwatches()

        // Live Design Preview Card
        val card = PcAppearancePicker.liveDesignPreviewCard(
            layout = activeLayout,
            palette = activePalette,
            colors = colors,
            crtEffectsEnabled = crtEffectsEnabled,
            glassEffectsEnabled = glassEffectsEnabled,
        )
        livePreviewCardPanel.background = card.background
        livePreviewCardPanel.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(card.border.color, card.border.widthPx.toInt().coerceAtLeast(1)),
            BorderFactory.createEmptyBorder(6, 8, 6, 8),
        )
        livePreviewWireframe.configure(
            chrome = activeLayout.navChrome,
            selected = true,
            colors = colors,
            crtOverlay = card.crtOverlayVisible,
        )
        livePreviewTitleLabel.text = card.title
        livePreviewTitleLabel.foreground = colors.ink
        livePreviewSubtitleLabel.text = card.subtitle
        livePreviewSubtitleLabel.foreground = colors.ink2
        styleBadge(livePreviewFamilyBadge, card.familyBadgeText, card.familyBadge)
        styleBadge(livePreviewStatusBadge, card.statusBadgeText, card.statusBadge)
        styleBadge(livePreviewGlassBadge, card.glassBadgeText, card.glassBadge)

        // Featured Combos chips
        for (combo in PcAppearancePicker.FEATURED_COMBOS) {
            val btn = featuredComboButtons[combo.id] ?: continue
            val chip = PcAppearancePicker.featuredComboChip(
                combo = combo,
                currentLayoutKey = layoutKey,
                currentPaletteKey = paletteKey,
                currentLayout = activeLayout,
                colors = colors,
            )
            btn.text = chip.label
            btn.icon = ComboSwatchIcon(chip.swatches, colors.outv)
            btn.background = chip.background
            btn.foreground = chip.labelColor
            btn.font = btn.font.deriveFont(if (chip.labelBold) Font.BOLD else Font.PLAIN, 11f)
            btn.border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(chip.border.color, chip.border.widthPx.toInt().coerceAtLeast(1)),
                BorderFactory.createEmptyBorder(2, 4, 2, 4),
            )
            btn.toolTipText = "${chip.layout.name} · ${chip.palette.name}"
        }

        // Layout pack section header + conditional CRT & Glass switches
        val section = PcAppearancePicker.appearanceLayoutPackSection(
            layout = activeLayout,
            colors = colors,
            crtEffectsEnabled = crtEffectsEnabled,
            glassEffectsEnabled = glassEffectsEnabled,
        )
        layoutSectionLabel.text = section.title
        layoutSectionLabel.toolTipText = section.subtitle

        suppressingEvents = true
        try {
            val crtRow = section.crtSwitch
            crtSwitchCheckBox.isVisible = section.crtSwitchVisible && crtRow != null
            if (crtRow != null) {
                crtSwitchCheckBox.text = crtRow.title
                crtSwitchCheckBox.toolTipText = crtRow.summary
                crtSwitchCheckBox.isSelected = crtRow.checked
            }
            val glassRow = section.glassSwitch
            glassSwitchCheckBox.isVisible = section.glassSwitchVisible && glassRow != null
            if (glassRow != null) {
                glassSwitchCheckBox.text = glassRow.title
                glassSwitchCheckBox.toolTipText = glassRow.summary
                glassSwitchCheckBox.isSelected = glassRow.checked
            }
            switchesPanel.isVisible = crtSwitchCheckBox.isVisible || glassSwitchCheckBox.isVisible
        } finally {
            suppressingEvents = false
        }

        layoutList.repaint()
        visibleGroups().forEach { refreshGroup(it) }
        refreshExpandAllButton()
    }

    private fun onPaletteSelected(pal: PcPaletteDef) {
        if (pal.key == paletteKey) return
        paletteKey = pal.key
        // Single-selection semantics across groups: clear the other lists.
        for ((group, list) in groupLists) {
            if (group != pal.family() && list.selectedValue != null) list.clearSelection()
        }
        triggerMovementPadReset()
        refreshSummary()
        onSelect(paletteKey, layoutKey)
    }

    private fun refillPalettes() {
        // Rebuild the group cards under the summary strip + expand row.
        while (groupsColumn.componentCount > 2) groupsColumn.remove(2)
        groupLists.clear()
        groupToggleButtons.clear()
        groupPreviewStrips.clear()
        groupAccentBars.clear()
        groupCards.clear()
        val colors = resolvedColors()
        for (group in visibleGroups()) {
            val palettes = PcPresetGroupStyle.palettesIn(group)
            val card = JPanel(BorderLayout())
            val accent = PcPresetGroupStyle.accent(group, colors)
            card.border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(accent),
                BorderFactory.createEmptyBorder(2, 2, 2, 2),
            )
            val accentBar = JPanel()
            accentBar.background = accent
            accentBar.preferredSize = Dimension(6, 0)
            val headerPanel = JPanel(BorderLayout())
            headerPanel.add(accentBar, BorderLayout.WEST)
            val headerCenter = JPanel()
            headerCenter.layout = BoxLayout(headerCenter, BoxLayout.Y_AXIS)
            val toggle = JButton(buildGroupToggleText(group))
            toggle.horizontalAlignment = JButton.LEFT
            toggle.addActionListener { toggleGroup(group) }
            headerCenter.add(toggle)
            val tagline = JLabel(PcPresetGroupStyle.tagline(group))
            tagline.foreground = colors.ink2
            headerCenter.add(tagline)
            val strip = SwatchStrip(16, 8)
            headerCenter.add(strip)
            headerPanel.add(headerCenter, BorderLayout.CENTER)
            card.add(headerPanel, BorderLayout.NORTH)

            val model = DefaultListModel<PcPaletteDef>()
            palettes.forEach { model.addElement(it) }
            val list = JList(model)
            list.selectionMode = ListSelectionModel.SINGLE_SELECTION
            list.cellRenderer = PaletteRowRenderer()
            list.visibleRowCount = palettes.size
            list.addListSelectionListener { e ->
                if (e.valueIsAdjusting || suppressingEvents) return@addListSelectionListener
                val selected = list.selectedValue ?: return@addListSelectionListener
                onPaletteSelected(selected)
            }
            val idx = palettes.indexOfFirst { it.key == paletteKey }
            if (idx >= 0) list.selectedIndex = idx
            list.isVisible = group in expandedGroups
            card.add(list, BorderLayout.CENTER)

            groupLists[group] = list
            groupToggleButtons[group] = toggle
            groupPreviewStrips[group] = strip
            groupAccentBars[group] = accentBar
            groupCards[group] = card
            groupsColumn.add(card)
            refreshGroup(group)
        }
        refreshExpandAllButton()
        revalidate()
        repaint()
    }

    /** Layout pack list cell with a live 48×32 Graphics2D wireframe preview. */
    private class LayoutPackRenderer(
        private val colorsProvider: () -> PcThemeColors,
    ) : ListCellRenderer<PcLayoutPack> {
        private var currentPack: PcLayoutPack? = null
        private var currentSelected: Boolean = false
        private var currentColors: PcThemeColors = PcTheme.colors

        private val cellPanel = object : JPanel() {
            init {
                isOpaque = true
                preferredSize = Dimension(320, 44)
            }

            override fun paintComponent(g: Graphics) {
                super.paintComponent(g)
                val pack = currentPack ?: return
                val c = currentColors
                val g2 = g.create() as Graphics2D
                try {
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                    val wfW = PcAppearancePicker.TILE_WIREFRAME_WIDTH_PX.toFloat()
                    val wfH = PcAppearancePicker.TILE_WIREFRAME_HEIGHT_PX.toFloat()
                    val wfY = ((height - wfH) / 2f).coerceAtLeast(2f)
                    val wfG = g2.create(6, wfY.toInt(), wfW.toInt(), wfH.toInt()) as Graphics2D
                    try {
                        paintWireframe(wfG, pack.navChrome, currentSelected, c, wfW, wfH, crtOverlay = false)
                    } finally {
                        wfG.dispose()
                    }
                    val textX = 6 + wfW.toInt() + 10
                    val fg = if (currentSelected) c.onPriC else c.ink
                    val subFg = if (currentSelected) c.onPriC else c.ink2
                    g2.color = fg
                    g2.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
                    g2.drawString(pack.name, textX, 18)
                    g2.color = subFg
                    g2.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
                    g2.drawString(pack.subtitle, textX, 34)
                } finally {
                    g2.dispose()
                }
            }
        }

        override fun getListCellRendererComponent(
            list: JList<out PcLayoutPack>, value: PcLayoutPack?, index: Int,
            isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            val c = colorsProvider()
            currentPack = value
            currentSelected = isSelected
            currentColors = c
            cellPanel.background = if (isSelected) c.priC else c.bg
            return cellPanel
        }
    }

    /** Palette row with the same five swatches Android shows (bg, surf, pri, sec, sec2). */
    private class PaletteRowRenderer : ListCellRenderer<PcPaletteDef> {
        override fun getListCellRendererComponent(
            list: JList<out PcPaletteDef>, value: PcPaletteDef?, index: Int,
            isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            val pal = value ?: return JLabel()
            val c = PcTheme.colors
            val panel = object : JPanel(FlowLayout(FlowLayout.LEFT, 4, 4)) {
                override fun paintComponent(g: Graphics) {
                    super.paintComponent(g)
                    var x = 6
                    for (swatch in pal.fiveSwatches()) {
                        g.color = swatch
                        g.fillRect(x, 6, 16, 16)
                        g.color = c.outv
                        g.drawRect(x, 6, 16, 16)
                        x += 20
                    }
                }
            }
            panel.isOpaque = true
            panel.background = if (isSelected) c.priC else c.bg
            panel.preferredSize = Dimension(360, 30)
            val spacer = JPanel()
            spacer.isOpaque = false
            spacer.preferredSize = Dimension(104, 1)
            panel.add(spacer)
            val text = JLabel("${pal.name}${if (pal.light) " (light)" else ""} — ${pal.note}")
            text.foreground = if (isSelected) c.onPriC else c.ink
            panel.add(text)
            return panel
        }
    }

    /** 3-swatch icon (bg / pri / sec) painted on each Featured Combo chip. */
    private class ComboSwatchIcon(
        private val swatches: List<Color>,
        private val borderColor: Color,
    ) : Icon {
        override fun getIconWidth(): Int = if (swatches.isEmpty()) 0 else swatches.size * 9
        override fun getIconHeight(): Int = 10
        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            var ox = x
            for (swatch in swatches) {
                g.color = swatch
                g.fillRect(ox, y, 7, 10)
                g.color = borderColor
                g.drawRect(ox, y, 7, 10)
                ox += 9
            }
        }
    }

    /** Swing component that paints any [PcNavChrome] wireframe via [Graphics2D]. */
    class WireframePreviewCanvas(
        private val wPx: Int,
        private val hPx: Int,
    ) : JPanel() {
        private var chrome: PcNavChrome = PcNavChrome.BOTTOM_DOCK
        private var selected: Boolean = false
        private var colors: PcThemeColors = PcTheme.colors
        private var crtOverlay: Boolean = false

        init {
            isOpaque = false
            preferredSize = Dimension(wPx, hPx)
            minimumSize = Dimension(wPx, hPx)
            maximumSize = Dimension(wPx, hPx)
        }

        fun configure(chrome: PcNavChrome, selected: Boolean, colors: PcThemeColors, crtOverlay: Boolean) {
            this.chrome = chrome
            this.selected = selected
            this.colors = colors
            this.crtOverlay = crtOverlay
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val g2 = g.create() as Graphics2D
            try {
                paintWireframe(g2, chrome, selected, colors, wPx.toFloat(), hPx.toFloat(), crtOverlay)
            } finally {
                g2.dispose()
            }
        }
    }

    /** A row of colour-preview swatches, painted directly (no per-swatch components). */
    private class SwatchStrip(private val swatchWidth: Int, private val swatchHeight: Int) : JPanel() {
        var colors: List<Color> = emptyList()
            set(value) {
                field = value
                preferredSize = Dimension(
                    if (value.isEmpty()) 0 else value.size * (swatchWidth + 3),
                    swatchHeight,
                )
                revalidate()
                repaint()
            }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            var x = 0
            for (c in colors) {
                g.color = c
                g.fillRect(x, 0, swatchWidth, swatchHeight)
                g.color = PcTheme.colors.outv
                g.drawRect(x, 0, swatchWidth, swatchHeight)
                x += swatchWidth + 3
            }
        }
    }

    companion object {
        /**
         * Renders all [PcAppearancePicker.wireframeElements] ops onto [g2], including
         * Rect, RoundRect, Line, Circle, and Polyline, plus an optional Pip-Boy CRT
         * scanline overlay.
         */
        fun paintWireframe(
            g2: Graphics2D,
            chrome: PcNavChrome,
            selected: Boolean,
            colors: PcThemeColors,
            w: Float,
            h: Float,
            crtOverlay: Boolean = false,
        ) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val palette = PcAppearancePicker.wireframeColors(chrome, selected, colors)
            val ops = PcAppearancePicker.wireframeElements(chrome, w, h)
            for (op in ops) {
                g2.color = PcAppearancePicker.opColor(op, palette)
                when (op) {
                    is PcWireframeRect -> {
                        g2.fill(Rectangle2D.Float(op.x, op.y, op.width, op.height))
                    }
                    is PcWireframeRoundRect -> {
                        val arc = op.cornerRadius * 2f
                        g2.fill(RoundRectangle2D.Float(op.x, op.y, op.width, op.height, arc, arc))
                    }
                    is PcWireframeLine -> {
                        g2.stroke = BasicStroke(op.strokeWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                        g2.draw(Line2D.Float(op.x1, op.y1, op.x2, op.y2))
                    }
                    is PcWireframeCircle -> {
                        val d = op.radius * 2f
                        g2.fill(Ellipse2D.Float(op.cx - op.radius, op.cy - op.radius, d, d))
                    }
                    is PcWireframePolyline -> {
                        if (op.points.size >= 2) {
                            g2.stroke = BasicStroke(op.strokeWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                            val path = Path2D.Float()
                            path.moveTo(op.points[0].first, op.points[0].second)
                            for (i in 1 until op.points.size) {
                                path.lineTo(op.points[i].first, op.points[i].second)
                            }
                            g2.draw(path)
                        }
                    }
                }
            }
            if (crtOverlay) {
                g2.color = PcDesignPackShells.crtGlowColor(colors)
                g2.fill(Rectangle2D.Float(0f, 0f, w, h))
                g2.color = PcDesignPackShells.crtLineColor(colors)
                g2.stroke = BasicStroke(1f)
                var y = 2f
                while (y < h) {
                    g2.draw(Line2D.Float(0f, y, w, y))
                    y += 3f
                }
            }
        }
    }
}

/** Standalone dialog helper used by the login window and Settings Appearance Studio. */
fun showAppearanceDialog(
    owner: Component?,
    config: AppConfig,
    onMovementPadReset: (PcTouchJoystickState) -> Unit = {},
    onApplied: (AppConfig) -> Unit,
) {
    val dialog = javax.swing.JDialog(
        javax.swing.SwingUtilities.getWindowAncestor(owner),
        "Appearance — Theme & Layout",
        java.awt.Dialog.ModalityType.APPLICATION_MODAL,
    )
    var current = config
    lateinit var panel: AppearancePanel
    panel = AppearancePanel(
        initialPaletteKey = config.paletteKey,
        initialLayoutKey = config.layoutKey,
        initialCrtEffectsEnabled = config.crtEffectsEnabled,
        initialGlassEffectsEnabled = config.glassEffectsEnabled,
        onCrtEffectsChanged = { enabled ->
            current = current.copy(crtEffectsEnabled = enabled)
            current.save()
            onApplied(current)
        },
        onGlassEffectsChanged = { enabled ->
            current = current.copy(glassEffectsEnabled = enabled)
            current.save()
            onApplied(current)
        },
        onMovementPadReset = onMovementPadReset,
        onSelect = { palette, layout ->
            current = current.copy(paletteKey = palette, layoutKey = layout)
            current.save()
            PcTheme.apply(palette, layout, current.activeCustomTheme())
            PcTheme.applyTo(panel)
            onApplied(current)
        },
        initialCustomThemeJson = config.customThemeJson,
        initialCustomThemeActive = config.customThemeActive,
        onCustomThemeChanged = { json, active ->
            current = current.copy(customThemeJson = json, customThemeActive = active)
            current.save()
            PcTheme.apply(current.paletteKey, current.layoutKey, current.activeCustomTheme())
            PcTheme.applyTo(panel)
            onApplied(current)
        },
    )
    dialog.contentPane.add(panel)
    val close = javax.swing.JButton(PcStrings.base("common.close"))
    close.addActionListener { dialog.dispose() }
    val south = JPanel(FlowLayout(FlowLayout.RIGHT))
    south.add(close)
    dialog.contentPane.add(south, BorderLayout.SOUTH)
    dialog.pack()
    dialog.setLocationRelativeTo(owner)
    dialog.isVisible = true
}
