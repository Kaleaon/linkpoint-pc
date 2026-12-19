package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import javax.swing.AbstractButton
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSeparator
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JViewport
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants
import javax.swing.Scrollable
import javax.swing.SwingUtilities
import javax.swing.border.TitledBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

/**
 * Top-level categories for the desktop Preferences panel.
 * Every Settings section registers into one of these six categories.
 */
enum class PcPreferenceCategory(val id: String, val displayName: String) {
    GENERAL("general", "General"),
    GRAPHICS("graphics", "Graphics"),
    AUDIO_VOICE("audio_voice", "Audio and Voice"),
    CONTROLS_INPUT("controls_input", "Controls and Input"),
    CHAT_PRIVACY("chat_privacy", "Chat and Privacy"),
    ADVANCED_CACHE("advanced_cache", "Advanced and Cache"),
}

/**
 * One logical Preferences section mounted inside [PcPreferencesPanel].
 *
 * [searchableText] indexes [title], [category], explicit [keywords], and all
 * visible Swing labels/buttons/combos inside [component] so live search finds
 * controls by section name, control label, or keyword.
 */
data class PcPreferenceSection(
    val id: String,
    val category: PcPreferenceCategory,
    val title: String,
    val keywords: List<String> = emptyList(),
    val component: JComponent,
) {
    private val cachedIndex: String by lazy {
        buildString {
            append(title).append(' ')
            append(category.displayName).append(' ')
            for (kw in keywords) {
                append(kw).append(' ')
            }
            appendComponentText(component, this)
        }.lowercase()
    }

    /** True when every whitespace-delimited token in [query] matches this section. */
    fun matches(query: String): Boolean {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return true
        val tokens = trimmed.split(WHITESPACE_RE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val haystack = cachedIndex
        return tokens.all { token -> haystack.contains(token) }
    }

    companion object {
        private val WHITESPACE_RE = Regex("\\s+")
        private val HTML_TAG_RE = Regex("<[^>]+>")

        private fun stripHtml(text: String?): String =
            text?.replace(HTML_TAG_RE, " ")?.trim().orEmpty()

        private fun appendComponentText(comp: Component, out: StringBuilder) {
            if (comp is JComponent) {
                val border = comp.border
                if (border is TitledBorder && !border.title.isNullOrBlank()) {
                    out.append(stripHtml(border.title)).append(' ')
                }
                val tip = comp.toolTipText
                if (!tip.isNullOrBlank()) {
                    out.append(stripHtml(tip)).append(' ')
                }
            }
            when (comp) {
                is JLabel -> {
                    val t = stripHtml(comp.text)
                    if (t.isNotEmpty()) out.append(t).append(' ')
                }
                is AbstractButton -> {
                    val t = stripHtml(comp.text)
                    if (t.isNotEmpty()) out.append(t).append(' ')
                }
                is JTextComponent -> {
                    val t = stripHtml(comp.text)
                    if (t.isNotEmpty()) out.append(t).append(' ')
                }
                is JComboBox<*> -> {
                    for (i in 0 until comp.itemCount) {
                        val item = comp.getItemAt(i)?.toString()
                        if (!item.isNullOrBlank()) out.append(stripHtml(item)).append(' ')
                    }
                }
            }
            if (comp is Container) {
                for (child in comp.components) {
                    appendComponentText(child, out)
                }
            }
        }
    }
}

/**
 * Helper for building a single vertical GridBagLayout Preferences section with
 * consistent insets, wrapping note text, and compatibility with row-callback
 * helpers like [PcCacheSettingsSection.addRows].
 */
class PcPreferenceSectionBuilder {
    val panel: JPanel = JPanel(GridBagLayout()).apply {
        border = BorderFactory.createEmptyBorder(4, 4, 8, 4)
    }

    private var nextRow = 0

    fun addRow(comp: JComponent) {
        val c = GridBagConstraints().apply {
            gridx = 0
            gridy = nextRow++
            gridwidth = 2
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            weightx = 1.0
            insets = Insets(3, 4, 3, 4)
        }
        panel.add(comp, c)
    }

    fun addRowAt(rowIndex: Int, comp: JComponent) {
        val y = rowIndex.coerceAtLeast(nextRow)
        nextRow = y + 1
        val c = GridBagConstraints().apply {
            gridx = 0
            gridy = y
            gridwidth = 2
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            weightx = 1.0
            insets = Insets(3, 4, 3, 4)
        }
        panel.add(comp, c)
    }

    fun addPair(label: String, field: JComponent) {
        val y = nextRow++
        val left = GridBagConstraints().apply {
            gridx = 0
            gridy = y
            gridwidth = 1
            fill = GridBagConstraints.NONE
            anchor = GridBagConstraints.WEST
            weightx = 0.0
            insets = Insets(3, 4, 3, 8)
        }
        val right = GridBagConstraints().apply {
            gridx = 1
            gridy = y
            gridwidth = 1
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.WEST
            weightx = 1.0
            insets = Insets(3, 4, 3, 4)
        }
        panel.add(JLabel(label), left)
        panel.add(field, right)
    }

    /**
     * Add a read-only wrapping explanatory note that tracks viewport width so
     * long descriptions never clip horizontally at 720x540 dp.
     */
    fun addNote(text: String) {
        addRow(createWrappingNote(text))
    }

    /** Adapter matching the `(Int, JComponent) -> Unit` signature of [PcCacheSettingsSection.addRows]. */
    fun rowAdapter(): (Int, JComponent) -> Unit = { _, comp -> addRow(comp) }

    companion object {
        fun createWrappingNote(text: String): JTextArea =
            object : JTextArea(text) {
                init {
                    lineWrap = true
                    wrapStyleWord = true
                    isEditable = false
                    isOpaque = false
                    isFocusable = false
                    border = BorderFactory.createEmptyBorder(1, 0, 2, 0)
                }

                override fun getPreferredSize(): Dimension {
                    val parentWidth = parent?.let { p ->
                        val ins = p.insets
                        p.width - ins.left - ins.right - 16
                    } ?: 0
                    val targetWidth = if (parentWidth > 120) parentWidth else 420
                    val rootView = (getUI() as? javax.swing.plaf.TextUI)?.getRootView(this)
                    if (rootView != null) {
                        rootView.setSize(targetWidth.toFloat(), Float.MAX_VALUE)
                        val prefH = kotlin.math.ceil(
                            rootView.getPreferredSpan(javax.swing.text.View.Y_AXIS).toDouble(),
                        ).toInt()
                        val ins = insets
                        val minH = getFontMetrics(font).height + ins.top + ins.bottom
                        return Dimension(targetWidth, (prefH + ins.top + ins.bottom).coerceAtLeast(minH))
                    }
                    return super.getPreferredSize()
                }

                override fun getMinimumSize(): Dimension {
                    val pref = preferredSize
                    return Dimension(0, pref.height)
                }
            }
    }
}

/** Build a [PcPreferenceSection] using [PcPreferenceSectionBuilder]. */
fun buildPreferenceSection(
    id: String,
    category: PcPreferenceCategory,
    title: String,
    keywords: List<String> = emptyList(),
    build: PcPreferenceSectionBuilder.() -> Unit,
): PcPreferenceSection {
    val builder = PcPreferenceSectionBuilder()
    builder.build()
    return PcPreferenceSection(
        id = id,
        category = category,
        title = title,
        keywords = keywords,
        component = builder.panel,
    )
}

/**
 * Vertically scrollable container that tracks viewport width whenever the
 * viewport is at least as wide as its minimum width, preventing horizontal
 * clipping of wrapped descriptions while still allowing horizontal scroll
 * if a child control has a wider minimum size.
 */
private class PreferencesScrollableContent : JPanel(), Scrollable {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = BorderFactory.createEmptyBorder(8, 10, 12, 10)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        UNIT_INCREMENT_PX

    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstantsCompat.VERTICAL) {
            (visibleRect.height - UNIT_INCREMENT_PX).coerceAtLeast(UNIT_INCREMENT_PX)
        } else {
            (visibleRect.width - UNIT_INCREMENT_PX).coerceAtLeast(UNIT_INCREMENT_PX)
        }

    override fun getScrollableTracksViewportWidth(): Boolean {
        val vp = parent as? JViewport ?: return true
        return vp.width >= minimumSize.width
    }

    override fun getScrollableTracksViewportHeight(): Boolean = false

    private object SwingConstantsCompat {
        const val VERTICAL = javax.swing.SwingConstants.VERTICAL
    }

    companion object {
        const val UNIT_INCREMENT_PX = 20
    }
}

/**
 * Categorized Preferences panel with a pinned top live search bar, a left
 * category rail, and a vertically scrollable right pane inside a [JSplitPane].
 *
 * Uses standard Swing components so [PcTheme] styles it automatically across
 * all palettes and layout packs, and works identically in both the docked
 * floating dialog (720x540 dp default) and the tabbed window (880x560 frame).
 */
class PcPreferencesPanel(
    val sections: List<PcPreferenceSection>,
) : JPanel(BorderLayout()) {

    val categories: List<PcPreferenceCategory> = PcPreferenceCategory.entries

    val searchField: JTextField = JTextField(24).apply {
        toolTipText = "Search preferences by section title, control label, or keyword"
        accessibleContext.accessibleName = "Search preferences"
    }

    val clearSearchButton: JButton = JButton("Clear").apply {
        toolTipText = "Clear search query"
        isEnabled = false
    }

    val resetSearchButton: JButton = JButton("Reset search").apply {
        toolTipText = "Clear the search filter and return to the selected category"
    }

    private val searchSummaryLabel: JLabel = JLabel("")
    private val emptyStateMessageLabel: JLabel = JLabel("No settings match your search.")

    private val categoryListModel = DefaultListModel<PcPreferenceCategory>().apply {
        categories.forEach { addElement(it) }
    }

    val categoryList: JList<PcPreferenceCategory> = JList(categoryListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        selectedIndex = 0
        accessibleContext.accessibleName = "Preference categories"
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                if (value is PcPreferenceCategory) {
                    text = value.displayName
                }
                if (c is JComponent) {
                    c.border = BorderFactory.createEmptyBorder(6, 10, 6, 10)
                }
                return c
            }
        }
    }

    private val contentContainer = PreferencesScrollableContent()

    val contentScrollPane: JScrollPane = JScrollPane(
        contentContainer,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED,
    ).apply {
        border = BorderFactory.createEmptyBorder()
        verticalScrollBar.unitIncrement = SCROLL_UNIT_INCREMENT_PX
        horizontalScrollBar.unitIncrement = SCROLL_UNIT_INCREMENT_PX
    }

    private val categoryScrollPane: JScrollPane = JScrollPane(
        categoryList,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
    ).apply {
        minimumSize = Dimension(CATEGORY_RAIL_MIN_WIDTH_PX, 120)
        preferredSize = Dimension(CATEGORY_RAIL_DEFAULT_WIDTH_PX, 400)
    }

    val splitPane: JSplitPane = JSplitPane(
        JSplitPane.HORIZONTAL_SPLIT,
        categoryScrollPane,
        contentScrollPane,
    ).apply {
        dividerLocation = CATEGORY_RAIL_DEFAULT_WIDTH_PX
        resizeWeight = 0.0
        isContinuousLayout = true
        border = BorderFactory.createEmptyBorder()
    }

    private val emptyStatePanel: JPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = BorderFactory.createEmptyBorder(24, 16, 24, 16)
        emptyStateMessageLabel.alignmentX = Component.LEFT_ALIGNMENT
        resetSearchButton.alignmentX = Component.LEFT_ALIGNMENT
        add(emptyStateMessageLabel)
        add(Box.createVerticalStrut(10))
        add(resetSearchButton)
    }

    private var activeCategory: PcPreferenceCategory = PcPreferenceCategory.GENERAL
    private var currentVisibleIds: List<String> = emptyList()
    private var showingEmptyState: Boolean = false
    private var suppressCategoryEvent: Boolean = false

    var selectedCategory: PcPreferenceCategory
        get() = activeCategory
        set(value) {
            if (activeCategory == value && searchField.text.isBlank()) return
            activeCategory = value
            suppressCategoryEvent = true
            try {
                categoryList.setSelectedValue(value, true)
            } finally {
                suppressCategoryEvent = false
            }
            if (searchField.text.isNotEmpty()) {
                searchField.text = ""
            } else {
                refreshContent()
            }
        }

    init {
        val searchControls = JPanel(BorderLayout(6, 0)).apply {
            add(JLabel("Search:"), BorderLayout.WEST)
            add(searchField, BorderLayout.CENTER)
            add(clearSearchButton, BorderLayout.EAST)
        }
        val searchBar = JPanel(BorderLayout(8, 2)).apply {
            border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
            add(searchControls, BorderLayout.CENTER)
            add(searchSummaryLabel, BorderLayout.SOUTH)
        }

        add(searchBar, BorderLayout.NORTH)
        add(splitPane, BorderLayout.CENTER)

        clearSearchButton.addActionListener { resetSearch() }
        resetSearchButton.addActionListener { resetSearch() }

        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = onSearchChanged()
            override fun removeUpdate(e: DocumentEvent) = onSearchChanged()
            override fun changedUpdate(e: DocumentEvent) = onSearchChanged()
        })

        categoryList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || suppressCategoryEvent) return@addListSelectionListener
            val chosen = categoryList.selectedValue ?: return@addListSelectionListener
            activeCategory = chosen
            if (searchField.text.isNotEmpty()) {
                searchField.text = ""
            } else {
                refreshContent()
            }
        }

        refreshContent()
    }

    /** All registered sections belonging to [category] in registration order. */
    fun sectionsInCategory(category: PcPreferenceCategory): List<PcPreferenceSection> =
        sections.filter { it.category == category }

    /** All registered sections matching [query] across all categories. */
    fun matchingSections(query: String): List<PcPreferenceSection> =
        sections.filter { it.matches(query) }

    /** IDs of the sections currently rendered in the right pane. */
    fun visibleSectionIds(): List<String> = currentVisibleIds

    /** Whether the no-results empty state is currently displayed. */
    fun isEmptyStateVisible(): Boolean = showingEmptyState

    /** Clear the search field and restore the active category view. */
    fun resetSearch() {
        if (searchField.text.isNotEmpty()) {
            searchField.text = ""
        } else {
            refreshContent()
        }
    }

    private fun onSearchChanged() {
        clearSearchButton.isEnabled = searchField.text.isNotEmpty()
        refreshContent()
    }

    private fun refreshContent() {
        val query = searchField.text.trim()
        val isSearching = query.isNotEmpty()
        clearSearchButton.isEnabled = searchField.text.isNotEmpty()

        val displayed = if (isSearching) {
            matchingSections(query)
        } else {
            sectionsInCategory(activeCategory)
        }

        contentContainer.removeAll()
        currentVisibleIds = displayed.map { it.id }

        if (isSearching && displayed.isEmpty()) {
            showingEmptyState = true
            searchSummaryLabel.text = "No matches for \"$query\""
            emptyStateMessageLabel.text = "No settings match \"$query\"."
            emptyStatePanel.alignmentX = Component.LEFT_ALIGNMENT
            contentContainer.add(emptyStatePanel)
            contentContainer.add(Box.createVerticalGlue())
        } else {
            showingEmptyState = false
            searchSummaryLabel.text = if (isSearching) {
                val noun = if (displayed.size == 1) "section" else "sections"
                "Showing ${displayed.size} matching $noun across all categories"
            } else {
                ""
            }

            for ((index, section) in displayed.withIndex()) {
                if (index > 0) {
                    val sep = JSeparator().apply {
                        maximumSize = Dimension(Int.MAX_VALUE, 2)
                        alignmentX = Component.LEFT_ALIGNMENT
                    }
                    contentContainer.add(Box.createVerticalStrut(6))
                    contentContainer.add(sep)
                    contentContainer.add(Box.createVerticalStrut(6))
                }
                contentContainer.add(wrapSectionCard(section, showCategoryBadge = isSearching))
            }
            contentContainer.add(Box.createVerticalGlue())
        }

        contentContainer.revalidate()
        contentContainer.repaint()
        contentScrollPane.viewport.viewPosition = Point(0, 0)
        SwingUtilities.invokeLater {
            contentScrollPane.verticalScrollBar.value = 0
        }
    }

    private fun wrapSectionCard(section: PcPreferenceSection, showCategoryBadge: Boolean): JPanel {
        val headerText = if (showCategoryBadge) {
            "${section.category.displayName} · ${section.title}"
        } else {
            section.title
        }
        val titleLabel = JLabel(headerText).apply {
            font = font.deriveFont(Font.BOLD, (font.size2D + 1.0f).coerceAtLeast(13.0f))
            border = BorderFactory.createEmptyBorder(2, 4, 4, 4)
        }
        return JPanel(BorderLayout()).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            add(titleLabel, BorderLayout.NORTH)
            add(section.component, BorderLayout.CENTER)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }
    }

    companion object {
        const val SCROLL_UNIT_INCREMENT_PX = 20
        const val CATEGORY_RAIL_MIN_WIDTH_PX = 150
        const val CATEGORY_RAIL_DEFAULT_WIDTH_PX = 180
    }
}
