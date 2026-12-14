package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel

/**
 * Appearance picker for the Windows bridge app — the Swing translation
 * of Android's AppearanceBottomSheet / appearanceSettingsItems
 * (AppearancePicker.kt): the 15 layout packs and the 43 colour packs,
 * filterable by the same five palette families, switchable live in
 * place from both the login window and the session Settings tab —
 * Android reaches its sheet from the login screen and the viewer
 * header; the bridge reaches this panel from the login window's
 * APPEARANCE button and Settings · APPEARANCE.
 *
 * Selection is live: choosing a pack fires [onSelect] immediately
 * (no Apply step), exactly as Android's tiles/rows do. Persistence is
 * the caller's job (AppConfig palette/layout keys — the same key
 * names Android's Prefs uses: "palette" and "layout").
 *
 * Mirror cycle 115 (trunk c3c5a6e0): the colour packs render as
 * COLLAPSIBLE PRESET GROUPS, one expandable section per
 * [PcPaletteFamily] in [PcPresetGroupStyle.GROUP_ORDER], exactly as
 * Android's AppearanceColourPackSection does:
 *  - every group starts MINIMIZED and clearly labelled; the user
 *    expands a group on demand (header toggle, keyboard-focusable
 *    button — Space/Enter — with an accessible Expand/Minimize name);
 *  - each group header shows the group label, the trunk tagline, a
 *    "N presets" count badge, the active preset's name when the group
 *    contains it, and colour-preview swatches while minimized (the
 *    active palette's five tokens when it is in the group, otherwise
 *    the first six palettes' primary colours);
 *  - an "Expand all / Minimize all" toggle covers the visible groups;
 *  - a compact active-preset summary stays visible above the groups
 *    even when every group is minimized.
 * The family filter narrows the rendered groups to one (or ALL shows
 * all four). Layout packs are NOT grouped — Android groups colour
 * presets only, and so does this panel.
 */
class AppearancePanel(
    initialPaletteKey: String,
    initialLayoutKey: String,
    private val onSelect: (paletteKey: String, layoutKey: String) -> Unit,
) : JPanel(BorderLayout()) {

    private var paletteKey: String = PcPalettes.byKey(initialPaletteKey).key
    private var layoutKey: String = PcLayoutPacks.byKey(initialLayoutKey).key
    private var family: PcPaletteFamily = PcPaletteFamily.ALL

    /** Trunk rule: all colour preset groups start minimized. */
    private val expandedGroups = mutableSetOf<PcPaletteFamily>()

    private val summaryLabel = JLabel()
    private val layoutModel = DefaultListModel<PcLayoutPack>()
    private val layoutList = JList(layoutModel)
    private val familyCombo = PcAccessibleControls.accessibleComboBox("Family", PcPaletteFamily.values())

    private val activeSummarySwatches = SwatchStrip(14, 14)
    private val activeSummaryTitle = JLabel()
    private val activeSummarySubtitle = JLabel()
    private val expandAllButton = JButton("Expand all")
    private val groupsColumn = JPanel()

    private val groupLists = mutableMapOf<PcPaletteFamily, JList<PcPaletteDef>>()
    private val groupToggleButtons = mutableMapOf<PcPaletteFamily, JButton>()
    private val groupPreviewStrips = mutableMapOf<PcPaletteFamily, SwatchStrip>()
    private val groupAccentBars = mutableMapOf<PcPaletteFamily, JPanel>()
    private val groupCards = mutableMapOf<PcPaletteFamily, JPanel>()

    init {
        PcLayoutPacks.ALL.forEach { layoutModel.addElement(it) }
        layoutList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        layoutList.cellRenderer = LayoutPackRenderer()
        layoutList.selectedIndex = PcLayoutPacks.ALL.indexOfFirst { it.key == layoutKey }.coerceAtLeast(0)
        layoutList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val pack = layoutList.selectedValue ?: return@addListSelectionListener
            if (pack.key != layoutKey) {
                layoutKey = pack.key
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

        val header = JPanel(BorderLayout())
        header.add(summaryLabel, BorderLayout.WEST)
        val familyRow = JPanel(FlowLayout(FlowLayout.RIGHT))
        familyRow.add(PcAccessibleControls.accessibleLabel("Family", familyCombo))
        familyRow.add(familyCombo)
        header.add(familyRow, BorderLayout.EAST)
        add(header, BorderLayout.NORTH)

        // Active-preset summary strip: always visible, even when every
        // preset group is minimized (trunk: colour_presets_active_summary).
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

        val lists = JPanel(BorderLayout())
        val layoutPane = JScrollPane(layoutList)
        layoutPane.preferredSize = Dimension(300, 260)
        val left = JPanel(BorderLayout())
        left.add(JLabel(PcTheme.headerText("Layout pack")), BorderLayout.NORTH)
        left.add(layoutPane, BorderLayout.CENTER)
        val right = JPanel(BorderLayout())
        right.add(JLabel(PcTheme.headerText("Colour pack")), BorderLayout.NORTH)
        val groupsScroll = JScrollPane(groupsColumn)
        groupsScroll.preferredSize = Dimension(380, 260)
        right.add(groupsScroll, BorderLayout.CENTER)
        lists.add(left, BorderLayout.WEST)
        lists.add(right, BorderLayout.CENTER)
        add(lists, BorderLayout.CENTER)

        refillPalettes()
        refreshSummary()
        preferredSize = Dimension(720, 320)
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

    // ---- internals ----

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
        groupAccentBars[group]?.background = PcPresetGroupStyle.accent(group, PcTheme.colors)
        groupCards[group]?.border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(PcPresetGroupStyle.accent(group, PcTheme.colors)),
            BorderFactory.createEmptyBorder(2, 2, 2, 2),
        )
        revalidate()
        repaint()
    }

    private fun refreshSummary() {
        val activePalette = PcPalettes.byKey(paletteKey)
        val activeLayout = PcLayoutPacks.byKey(layoutKey)
        val activeGroup = activePalette.family()
        summaryLabel.text = "${activeLayout.name} · ${activePalette.name}"
        activeSummaryTitle.text = "Active: ${PcTheme.headerText(activePalette.name)}"
        activeSummarySubtitle.text = "${activeGroup.label} · Tap any preset group below to expand"
        activeSummarySwatches.colors =
            listOf("bg", "surf", "pri", "sec", "sec2").map { activePalette.color(it) }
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
        for (group in visibleGroups()) {
            val palettes = PcPresetGroupStyle.palettesIn(group)
            val card = JPanel(BorderLayout())
            val accent = PcPresetGroupStyle.accent(group, PcTheme.colors)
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
            tagline.foreground = PcTheme.colors.ink2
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
                if (e.valueIsAdjusting) return@addListSelectionListener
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

    private class LayoutPackRenderer : ListCellRenderer<PcLayoutPack> {
        private val label = JLabel()
        override fun getListCellRendererComponent(
            list: JList<out PcLayoutPack>, value: PcLayoutPack?, index: Int,
            isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            label.text = if (value == null) "" else "${value.name} — ${value.subtitle}"
            label.isOpaque = true
            label.background = if (isSelected) PcTheme.colors.priC else PcTheme.colors.bg
            label.foreground = if (isSelected) PcTheme.colors.onPriC else PcTheme.colors.ink
            return label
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
                    for (token in listOf("bg", "surf", "pri", "sec", "sec2")) {
                        g.color = pal.color(token)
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
}

/** Standalone dialog helper used by the login window. */
fun showAppearanceDialog(owner: Component?, config: AppConfig, onApplied: (AppConfig) -> Unit) {
    val dialog = javax.swing.JDialog(
        javax.swing.SwingUtilities.getWindowAncestor(owner),
        "Appearance — Theme & Layout",
        java.awt.Dialog.ModalityType.APPLICATION_MODAL,
    )
    var current = config
    lateinit var panel: AppearancePanel
    panel = AppearancePanel(config.paletteKey, config.layoutKey) { palette, layout ->
        current = current.copy(paletteKey = palette, layoutKey = layout)
        current.save()
        PcTheme.apply(palette, layout)
        PcTheme.applyTo(panel)
        onApplied(current)
    }
    dialog.contentPane.add(panel)
    val close = javax.swing.JButton("Close")
    close.addActionListener { dialog.dispose() }
    val south = JPanel(FlowLayout(FlowLayout.RIGHT))
    south.add(close)
    dialog.contentPane.add(south, BorderLayout.SOUTH)
    dialog.pack()
    dialog.setLocationRelativeTo(owner)
    dialog.isVisible = true
}
