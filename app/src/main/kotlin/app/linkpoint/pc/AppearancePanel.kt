package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import javax.swing.DefaultListModel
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
 * (AppearancePicker.kt): the 6 layout packs and the 24 colour packs,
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
 */
class AppearancePanel(
    initialPaletteKey: String,
    initialLayoutKey: String,
    private val onSelect: (paletteKey: String, layoutKey: String) -> Unit,
) : JPanel(BorderLayout()) {

    private var paletteKey: String = PcPalettes.byKey(initialPaletteKey).key
    private var layoutKey: String = PcLayoutPacks.byKey(initialLayoutKey).key
    private var family: PcPaletteFamily = PcPaletteFamily.ALL

    private val summaryLabel = JLabel()
    private val layoutModel = DefaultListModel<PcLayoutPack>()
    private val paletteModel = DefaultListModel<PcPaletteDef>()
    private val layoutList = JList(layoutModel)
    private val paletteList = JList(paletteModel)
    private val familyCombo = JComboBox(PcPaletteFamily.values())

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

        paletteList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        paletteList.cellRenderer = PaletteRowRenderer()
        paletteList.addListSelectionListener { e ->
            if (e.valueIsAdjusting) return@addListSelectionListener
            val pal = paletteList.selectedValue ?: return@addListSelectionListener
            if (pal.key != paletteKey) {
                paletteKey = pal.key
                refreshSummary()
                onSelect(paletteKey, layoutKey)
            }
        }

        familyCombo.addActionListener {
            family = familyCombo.selectedItem as? PcPaletteFamily ?: PcPaletteFamily.ALL
            refillPalettes()
        }

        val header = JPanel(BorderLayout())
        header.add(summaryLabel, BorderLayout.WEST)
        val familyRow = JPanel(FlowLayout(FlowLayout.RIGHT))
        familyRow.add(JLabel("Family"))
        familyRow.add(familyCombo)
        header.add(familyRow, BorderLayout.EAST)
        add(header, BorderLayout.NORTH)

        val lists = JPanel(BorderLayout())
        val layoutPane = JScrollPane(layoutList)
        layoutPane.preferredSize = Dimension(300, 260)
        val palettePane = JScrollPane(paletteList)
        palettePane.preferredSize = Dimension(380, 260)
        val left = JPanel(BorderLayout())
        left.add(JLabel(PcTheme.headerText("Layout pack")), BorderLayout.NORTH)
        left.add(layoutPane, BorderLayout.CENTER)
        val right = JPanel(BorderLayout())
        right.add(JLabel(PcTheme.headerText("Colour pack")), BorderLayout.NORTH)
        right.add(palettePane, BorderLayout.CENTER)
        lists.add(left, BorderLayout.WEST)
        lists.add(right, BorderLayout.CENTER)
        add(lists, BorderLayout.CENTER)

        refillPalettes()
        refreshSummary()
        preferredSize = Dimension(720, 320)
    }

    private fun refillPalettes() {
        paletteModel.clear()
        val filtered = if (family == PcPaletteFamily.ALL) PcPalettes.ALL else PcPalettes.ALL.filter { it.family() == family }
        filtered.forEach { paletteModel.addElement(it) }
        val idx = filtered.indexOfFirst { it.key == paletteKey }
        if (idx >= 0) paletteList.selectedIndex = idx
    }

    private fun refreshSummary() {
        summaryLabel.text = "${PcLayoutPacks.byKey(layoutKey).name} · ${PcPalettes.byKey(paletteKey).name}"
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
