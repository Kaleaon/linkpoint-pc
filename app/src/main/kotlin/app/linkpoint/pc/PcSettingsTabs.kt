package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTabbedPane

/**
 * The five Settings category sub-tabs (Focused Utility -> Essential).
 * Each category panel is wrapped in a vertical [JScrollPane] with
 * smooth unit scroll increments so all 23 Settings sections remain
 * reachable inside an 880x560 tabbed window or a 640x520 floating
 * docked dialog with zero vertical clipping.
 */
enum class PcSettingsCategory(val title: String) {
    GENERAL_APPEARANCE("General & Appearance"),
    GRAPHICS_RENDERING("Graphics & Rendering"),
    AVATAR_MOVEMENT("Avatar & Movement"),
    AUDIO_CHAT("Audio & Chat"),
    SYSTEM_DIAGNOSTICS("System & Diagnostics"),
}

/**
 * Incremental two-column [GridBagLayout] form builder for one Settings
 * category tab. Eliminates manual row-index bookkeeping and wraps the
 * finished form in a top-pinned vertical [JScrollPane].
 */
class PcSettingsCategoryForm(val category: PcSettingsCategory) {
    val formPanel: JPanel = JPanel(GridBagLayout()).apply {
        name = "settings_form_${category.name.lowercase()}"
        border = BorderFactory.createEmptyBorder(8, 10, 12, 10)
    }
    private val c = GridBagConstraints().apply {
        fill = GridBagConstraints.HORIZONTAL
        insets = Insets(4, 4, 4, 4)
        weightx = 1.0
    }
    private var nextRow: Int = 0

    fun row(comp: JComponent) {
        c.gridx = 0
        c.gridy = nextRow++
        c.gridwidth = 2
        c.weightx = 1.0
        formPanel.add(comp, c)
    }

    /** Adapter compatible with `PcCacheSettingsSection.addRows(::srow, startRow)`. */
    fun rowAt(@Suppress("UNUSED_PARAMETER") ignoredIndex: Int, comp: JComponent) {
        row(comp)
    }

    fun pair(labelText: String, field: JComponent) {
        val y = nextRow++
        c.gridx = 0
        c.gridy = y
        c.gridwidth = 1
        c.weightx = 0.0
        val lbl = JLabel(labelText)
        PcAccessibleControls.applyLabelFor(lbl, field)
        formPanel.add(lbl, c)
        c.gridx = 1
        c.gridy = y
        c.gridwidth = 1
        c.weightx = 1.0
        formPanel.add(field, c)
    }

    /** Wraps [formPanel] pinned to NORTH inside a smooth-scrolling vertical [JScrollPane]. */
    fun buildScrollPane(): JScrollPane {
        val topPinned = JPanel(BorderLayout()).apply {
            add(formPanel, BorderLayout.NORTH)
        }
        return JScrollPane(
            topPinned,
            JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
        ).apply {
            name = "settings_scroll_${category.name.lowercase()}"
            verticalScrollBar.unitIncrement = SCROLL_UNIT_INCREMENT_PX
            horizontalScrollBar.unitIncrement = SCROLL_UNIT_INCREMENT_PX
            border = BorderFactory.createEmptyBorder()
        }
    }

    companion object {
        const val SCROLL_UNIT_INCREMENT_PX: Int = 16
    }
}

/** Builds the 5-tab Settings [JTabbedPane] from the five [PcSettingsCategoryForm] instances. */
fun buildSettingsCategoryTabs(
    forms: Map<PcSettingsCategory, PcSettingsCategoryForm>,
): JTabbedPane = JTabbedPane().apply {
    name = "settings_category_tabs"
    for (category in PcSettingsCategory.entries) {
        val form = forms[category] ?: PcSettingsCategoryForm(category)
        addTab(category.title, form.buildScrollPane())
    }
}
