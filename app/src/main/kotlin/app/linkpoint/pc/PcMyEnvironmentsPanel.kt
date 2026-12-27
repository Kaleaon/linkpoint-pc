package app.linkpoint.pc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JToggleButton
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Desktop Swing panel for browsing, searching, filtering, and applying inventory EEP Settings
 * assets (`AssetType = 56`, resolving `AT_LINK` items) without leaving the 3D viewport.
 *
 * Can be hosted standalone in a floating dialog or embedded inside [PcEepEditorPanel]'s split pane
 * with a custom [onSelectEntry] loader.
 */
class PcMyEnvironmentsPanel(
    private val eepSession: PcEepEnvironmentSession,
    private val scope: CoroutineScope,
    private val showUseSharedButton: Boolean = true,
    private val onSelectEntry: (suspend (PcEepInventoryEntry) -> Unit)? = null,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private var activeFilter = PcMyEnvironmentsFilter.ALL
    private var loading = false

    private val rlvaLockedLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)),
    ).apply {
        name = "my_environments_rlva_locked"
        isVisible = false
    }

    val searchField = PcAccessibleControls.accessibleTextField(
        label = PcStrings.desktop("Search Environments"),
        columns = 18,
        accessibleDescription = PcStrings.desktop("Filter inventory EEP Settings assets by name or description"),
    ).apply {
        name = "my_environments_search"
    }

    private val filterButtons: Map<PcMyEnvironmentsFilter, JToggleButton> =
        PcMyEnvironmentsFilter.entries.associateWith { filter ->
            JToggleButton(PcStrings.desktop(filter.label)).apply {
                name = "my_environments_filter_${filter.name.lowercase()}"
                isSelected = filter == PcMyEnvironmentsFilter.ALL
                addActionListener {
                    if (isSelected) {
                        activeFilter = filter
                        refresh()
                    }
                }
            }
        }

    private val listModel = DefaultListModel<PcEepInventoryEntry>()
    val entriesList: JList<PcEepInventoryEntry> = JList(listModel).apply {
        name = "my_environments_list"
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        visibleRowCount = 10
        accessibleContext.accessibleName = PcStrings.desktop("My Environments inventory list")
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val entry = value as? PcEepInventoryEntry ?: return c
                val activeAssetId = eepSession.fixedSkyAssetId.value
                val isActive = entry.resolved.assetId != null && entry.resolved.assetId == activeAssetId
                val linkTag = if (entry.isLink) " [Link]" else ""
                val activeTag = if (isActive) " [Active]" else ""
                text = "${entry.item.name}$linkTag — ${entry.kind.label} · ${entry.breadcrumb}$activeTag"
                if (isActive) {
                    font = font.deriveFont(Font.BOLD)
                }
                return c
            }
        }
        addMouseListener(
            object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount >= 2 && isEnabled) {
                        applySelectedEntry()
                    }
                }
            },
        )
    }

    val applyButton = JButton(
        PcStrings.desktop(if (onSelectEntry != null) "Load into Studio" else "Apply Locally"),
    ).apply {
        name = "my_environments_apply"
        addActionListener { applySelectedEntry() }
    }

    val useSharedButton = JButton(PcStrings.desktop("Use Shared Environment")).apply {
        name = "my_environments_use_shared"
        isVisible = showUseSharedButton
        addActionListener { useSharedEnvironment() }
    }

    private val refreshButton = JButton(PcStrings.desktop("Refresh")).apply {
        name = "my_environments_refresh"
        addActionListener { refresh() }
    }

    val statusLabel = PcTheme.styleSecondaryLabel(
        JLabel(PcStrings.desktop("Select a Sky, Water, or Day Cycle asset from inventory.")),
    ).apply {
        name = "my_environments_status"
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        preferredSize = Dimension(340, 420)

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(
                JLabel(PcStrings.desktop("My Environments")).apply {
                    font = font.deriveFont(Font.BOLD)
                },
            )
        }
        header.add(titleRow)

        val rlvaRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(rlvaLockedLabel)
        }
        header.add(rlvaRow)

        val searchRow = JPanel(BorderLayout(4, 0)).apply {
            add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Search:"), searchField), BorderLayout.WEST)
            add(searchField, BorderLayout.CENTER)
            border = BorderFactory.createEmptyBorder(2, 0, 4, 0)
        }
        header.add(searchRow)

        val filterGroup = ButtonGroup()
        val filterRow = JPanel(java.awt.GridLayout(1, 4, 4, 0)).apply {
            border = BorderFactory.createEmptyBorder(2, 0, 4, 0)
            filterButtons.values.forEach { btn ->
                btn.margin = java.awt.Insets(2, 4, 2, 4)
                filterGroup.add(btn)
                add(btn)
            }
        }
        header.add(filterRow)
        add(header, BorderLayout.NORTH)

        add(JScrollPane(entriesList), BorderLayout.CENTER)

        val footer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }
        val actionRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(applyButton)
            if (showUseSharedButton) {
                add(useSharedButton)
            }
            add(refreshButton)
        }
        footer.add(actionRow)
        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(statusLabel)
        }
        footer.add(statusRow)
        add(footer, BorderLayout.SOUTH)

        searchField.document.addDocumentListener(
            object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) = refresh()
                override fun removeUpdate(e: DocumentEvent?) = refresh()
                override fun changedUpdate(e: DocumentEvent?) = refresh()
            },
        )
        entriesList.addListSelectionListener { updateControlStates() }
        refresh()
    }

    /** Current filtered entries exposed for testing and inspection. */
    fun currentEntries(): List<PcEepInventoryEntry> {
        val out = ArrayList<PcEepInventoryEntry>(listModel.size())
        var idx = 0
        while (idx < listModel.size()) {
            out += listModel.getElementAt(idx)
            idx++
        }
        return out
    }

    fun setFilter(filter: PcMyEnvironmentsFilter) {
        activeFilter = filter
        filterButtons[filter]?.isSelected = true
        refresh()
    }

    fun refresh() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { refresh() }
            return
        }
        val selectedId = entriesList.selectedValue?.item?.id
        val entries = PcEepInventoryHelper.filterEntries(
            inv = eepSession.inventoryState,
            query = searchField.text,
            filter = activeFilter,
            peekCached = { assetId -> eepSession.peekCachedSettings(assetId) },
        )
        listModel.clear()
        var restoreIndex = -1
        for ((i, entry) in entries.withIndex()) {
            listModel.addElement(entry)
            if (selectedId != null && entry.item.id == selectedId) {
                restoreIndex = i
            }
        }
        if (restoreIndex >= 0) {
            entriesList.selectedIndex = restoreIndex
        } else if (entries.isNotEmpty() && entriesList.selectedIndex < 0) {
            entriesList.selectedIndex = 0
        }
        if (entries.isEmpty()) {
            statusLabel.text = PcStrings.desktop("No matching EEP Settings assets in loaded inventory.")
        } else {
            statusLabel.text = PcStrings.desktop("${entries.size} environment asset(s) available.")
        }
        updateControlStates()
    }

    private fun updateControlStates() {
        val envAllowed = eepSession.canSetEnvironment()
        rlvaLockedLabel.isVisible = !envAllowed
        val hasSelection = entriesList.selectedValue != null
        applyButton.isEnabled = envAllowed && !loading && hasSelection
        useSharedButton.isEnabled = envAllowed && !loading
        entriesList.isEnabled = !loading
        applyButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
        useSharedButton.toolTipText = if (!envAllowed) PcRlvaUiGates.ENV_LOCKED_MESSAGE else null
    }

    fun applySelectedEntry() {
        if (!eepSession.canSetEnvironment()) {
            statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            updateControlStates()
            return
        }
        val entry = entriesList.selectedValue ?: return
        val assetId = entry.resolved.assetId
        if (assetId == null) {
            val msg = PcStrings.desktop("Selected item has no Settings asset ID.")
            statusLabel.text = msg
            onStatus(msg)
            return
        }
        loading = true
        statusLabel.text = PcStrings.desktop("Loading ${entry.item.name}…")
        updateControlStates()
        scope.launch {
            try {
                if (onSelectEntry != null) {
                    onSelectEntry.invoke(entry)
                    SwingUtilities.invokeLater {
                        statusLabel.text = PcStrings.desktop("Loaded ${entry.item.name}.")
                    }
                } else {
                    val parsed = eepSession.applySettingsAssetLocally(assetId, entry.item.name)
                    SwingUtilities.invokeLater {
                        if (parsed == null) {
                            statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
                            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
                        } else {
                            val msg = "Applied ${entry.item.name} (${parsed.kind.label}) locally."
                            statusLabel.text = PcStrings.desktop(msg)
                            onStatus(msg)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.message ?: "Failed to load Settings asset"
                SwingUtilities.invokeLater {
                    statusLabel.text = PcStrings.desktop(err)
                    onStatus(err)
                }
            } finally {
                SwingUtilities.invokeLater {
                    loading = false
                    entriesList.repaint()
                    updateControlStates()
                }
            }
        }
    }

    fun useSharedEnvironment() {
        if (!eepSession.canSetEnvironment()) {
            statusLabel.text = PcStrings.desktop(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            onStatus(PcRlvaUiGates.ENV_LOCKED_MESSAGE)
            updateControlStates()
            return
        }
        if (eepSession.clearFixedEnvironment()) {
            val msg = "Restored shared region environment."
            statusLabel.text = PcStrings.desktop(msg)
            onStatus(msg)
            entriesList.repaint()
            updateControlStates()
        }
    }
}
