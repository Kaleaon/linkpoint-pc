package app.linkpoint.pc.layout.swing

import app.linkpoint.pc.PcAccessibleControls
import app.linkpoint.pc.PcLayoutPacks
import app.linkpoint.pc.PcStrings
import app.linkpoint.pc.layout.LpLayoutModel
import app.linkpoint.pc.layout.LpPanelCatalogEntry
import app.linkpoint.pc.layout.LpPanelCategory
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Frame
import java.awt.Window
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JCheckBox
import javax.swing.JCheckBoxMenuItem
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Categorized tabbed session container: groups all session panels into the
 * six top-level [LpPanelCategory] tabs with [JTabbedPane.SCROLL_TAB_LAYOUT]
 * on both the outer tab strip and every category sub-tab pane.
 */
class PcCategorizedTabs(
    val outerTabs: JTabbedPane,
) {
    private val subPanes: LinkedHashMap<LpPanelCategory, JTabbedPane> = LinkedHashMap()
    private val idToLocation: MutableMap<String, Pair<LpPanelCategory, JComponent>> = mutableMapOf()
    private val titleToId: MutableMap<String, String> = mutableMapOf()

    init {
        outerTabs.tabLayoutPolicy = JTabbedPane.SCROLL_TAB_LAYOUT
        outerTabs.removeAll()
        for (category in LpPanelCategory.entries) {
            val sub = JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT)
            sub.name = "category-${category.name.lowercase()}"
            subPanes[category] = sub
            outerTabs.addTab(category.displayName, sub)
        }
    }

    /** Add a panel component under its cataloged category (defaults to System if uncataloged). */
    fun addPanel(id: String, component: JComponent, titleOverride: String? = null) {
        val entry = LpLayoutModel.catalogEntry(id)
        val category = entry?.category ?: LpPanelCategory.SYSTEM
        val title = titleOverride ?: entry?.title ?: id
        val sub = subPanes[category] ?: return
        val existingIdx = sub.indexOfComponent(component)
        if (existingIdx >= 0) {
            sub.setTitleAt(existingIdx, title)
        } else {
            sub.addTab(title, component)
        }
        idToLocation[id] = category to component
        titleToId[title] = id
    }

    /** Select the category tab and sub-tab for [id]. Returns true if found. */
    fun selectPanel(id: String): Boolean {
        val (category, component) = idToLocation[id] ?: return false
        val sub = subPanes[category] ?: return false
        val subIdx = sub.indexOfComponent(component)
        if (subIdx < 0) return false
        selectCategory(category)
        sub.selectedIndex = subIdx
        component.requestFocusInWindow()
        return true
    }

    /** Select a panel by its display title. Returns true if found. */
    fun selectPanelByTitle(title: String): Boolean {
        val id = titleToId[title]
            ?: LpLayoutModel.PANEL_CATALOG.firstOrNull { it.title.equals(title, ignoreCase = true) }?.id
            ?: return false
        return selectPanel(id)
    }

    /** Switch the top-level tab strip to [category]. */
    fun selectCategory(category: LpPanelCategory): Boolean {
        val sub = subPanes[category] ?: return false
        val idx = outerTabs.indexOfComponent(sub)
        if (idx < 0) return false
        outerTabs.selectedIndex = idx
        return true
    }

    /** Update the displayed sub-tab title for [id] (e.g. dynamic badge on Offers). */
    fun setPanelTitle(id: String, newTitle: String) {
        val (category, component) = idToLocation[id] ?: return
        val sub = subPanes[category] ?: return
        val subIdx = sub.indexOfComponent(component)
        if (subIdx >= 0) {
            sub.setTitleAt(subIdx, newTitle)
        }
    }

    /** The sub-tab pane for [category]. */
    fun subPaneFor(category: LpPanelCategory): JTabbedPane =
        subPanes[category] ?: error("Missing sub-pane for $category")

    /** Currently registered panel ids. */
    fun panelIds(): Set<String> = idToLocation.keys.toSet()

    /** Total number of panels hosted across all categories. */
    fun panelCount(): Int = idToLocation.size

    /**
     * Live-synchronize visible panels across all category sub-panes for
     * Simplified/Extended mode switches without re-parenting already-visible
     * components (such as `world_3d`) or disposing hidden ones.
     */
    fun syncForMode(extendedMode: Boolean, componentsById: Map<String, JComponent>) {
        val visibleIds = LpLayoutModel.catalogForMode(extendedMode).mapTo(HashSet()) { it.id }
        for (category in LpPanelCategory.entries) {
            val sub = subPanes[category] ?: continue
            val prevSelected = sub.selectedComponent
            val categoryEntries = LpLayoutModel.PANEL_CATALOG.filter { it.category == category }
            for (entry in categoryEntries) {
                if (entry.id !in visibleIds) {
                    val comp = componentsById[entry.id] ?: idToLocation[entry.id]?.second ?: continue
                    val idx = sub.indexOfComponent(comp)
                    if (idx >= 0) sub.removeTabAt(idx)
                    idToLocation.remove(entry.id)
                }
            }
            var targetIdx = 0
            for (entry in categoryEntries) {
                if (entry.id !in visibleIds) continue
                val comp = componentsById[entry.id] ?: continue
                val existingIdx = sub.indexOfComponent(comp)
                if (existingIdx == -1) {
                    sub.insertTab(entry.title, null, comp, null, targetIdx.coerceAtMost(sub.tabCount))
                }
                idToLocation[entry.id] = category to comp
                titleToId[entry.title] = entry.id
                targetIdx++
            }
            if (prevSelected != null) {
                val selIdx = sub.indexOfComponent(prevSelected)
                if (selIdx >= 0) sub.selectedIndex = selIdx
            }
        }
    }
}

/** One direct executable command surfaced in the Ctrl+K Command Palette (e.g. Avatar Recovery, Quick Routines). */
data class PcCommandPaletteCommand(
    val id: String,
    val title: String,
    val categoryLabel: String,
    val keywords: String = "",
    val onInvoke: (() -> Unit)? = null,
)

/** Unified item shown in [PcCommandPaletteDialog]: either a panel launch or a direct command. */
sealed class PcCommandPaletteEntry {
    abstract val displayTitle: String
    abstract val displayCategory: String

    data class Panel(val entry: LpPanelCatalogEntry) : PcCommandPaletteEntry() {
        override val displayTitle: String get() = entry.title
        override val displayCategory: String get() = entry.category.displayName
    }

    data class Command(val command: PcCommandPaletteCommand) : PcCommandPaletteEntry() {
        override val displayTitle: String get() = command.title
        override val displayCategory: String get() = command.categoryLabel
    }
}

/**
 * Pure filtering and ranking model for the Ctrl+K session command palette.
 * Respects viewer-mode gating via [LpLayoutModel.catalogForMode].
 */
object PcCommandPaletteModel {
    fun filter(query: String, extendedMode: Boolean): List<LpPanelCatalogEntry> {
        val available = LpLayoutModel.catalogForMode(extendedMode)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return available
        return available.mapNotNull { entry ->
            val titleLower = entry.title.lowercase()
            val catLower = entry.category.displayName.lowercase()
            val idLower = entry.id.lowercase()
            val rank = when {
                titleLower.startsWith(q) -> 0
                titleLower.contains(q) -> 1
                catLower.contains(q) || idLower.contains(q) -> 2
                else -> return@mapNotNull null
            }
            rank to entry
        }.sortedWith(compareBy<Pair<Int, LpPanelCatalogEntry>> { it.first })
            .map { it.second }
    }

    /** Filter and rank both mode-visible panels and direct recovery/action commands. */
    fun filterEntries(
        query: String,
        extendedMode: Boolean,
        commands: List<PcCommandPaletteCommand> = emptyList(),
    ): List<PcCommandPaletteEntry> {
        val panels = LpLayoutModel.catalogForMode(extendedMode).map { PcCommandPaletteEntry.Panel(it) }
        val cmdEntries = commands.map { PcCommandPaletteEntry.Command(it) }
        val all = panels + cmdEntries
        val q = query.trim().lowercase()
        if (q.isEmpty()) return all
        return all.mapNotNull { item ->
            val titleLower = item.displayTitle.lowercase()
            val catLower = item.displayCategory.lowercase()
            val extraLower = when (item) {
                is PcCommandPaletteEntry.Panel -> item.entry.id.lowercase()
                is PcCommandPaletteEntry.Command -> "${item.command.id} ${item.command.keywords}".lowercase()
            }
            val rank = when {
                titleLower.startsWith(q) -> 0
                titleLower.contains(q) -> 1
                catLower.contains(q) || extraLower.contains(q) -> 2
                else -> return@mapNotNull null
            }
            rank to item
        }.sortedWith(compareBy<Pair<Int, PcCommandPaletteEntry>> { it.first })
            .map { it.second }
    }
}

/**
 * Modal searchable command palette (bound to Ctrl+K) that filters mode-visible
 * panels and direct commands (such as Avatar Recovery actions and Quick Routines)
 * by title/category and focuses or executes the chosen item on Enter.
 */
class PcCommandPaletteDialog(
    owner: Window?,
    private val extendedMode: Boolean,
    private val commands: List<PcCommandPaletteCommand> = emptyList(),
    private val onCommand: (PcCommandPaletteCommand) -> Unit = {},
    private val onSelect: (LpPanelCatalogEntry) -> Unit,
) : JDialog(owner as? Frame, "Command Palette", true) {

    val searchField = PcAccessibleControls.accessibleTextField("Command palette search", columns = 32)
    val listModel = DefaultListModel<PcCommandPaletteEntry>()
    val resultList = JList(listModel)

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        val content = JPanel(BorderLayout(8, 8))
        content.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

        val header = JPanel(BorderLayout(4, 4))
        val hint = PcAccessibleControls.accessibleLabel(
            PcStrings.desktop("Jump to panel or command — Enter to run, Esc to close"),
            searchField,
            accessibleName = "Command palette search",
        )
        header.add(hint, BorderLayout.NORTH)
        header.add(searchField, BorderLayout.CENTER)
        content.add(header, BorderLayout.NORTH)

        resultList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        resultList.visibleRowCount = 12
        resultList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val entry = value as? PcCommandPaletteEntry
                if (entry != null) {
                    text = "${entry.displayTitle}  —  ${entry.displayCategory}"
                }
                return c
            }
        }
        content.add(JScrollPane(resultList), BorderLayout.CENTER)

        contentPane = content
        preferredSize = Dimension(480, 360)

        fun refreshResults() {
            val matches = PcCommandPaletteModel.filterEntries(searchField.text, extendedMode, commands)
            listModel.clear()
            for (m in matches) listModel.addElement(m)
            if (listModel.size() > 0) {
                resultList.selectedIndex = 0
                resultList.ensureIndexIsVisible(0)
            }
        }

        fun commitSelection() {
            val chosen = resultList.selectedValue
                ?: if (listModel.size() > 0) listModel.getElementAt(0) else null
            if (chosen != null) {
                dispose()
                when (chosen) {
                    is PcCommandPaletteEntry.Panel -> onSelect(chosen.entry)
                    is PcCommandPaletteEntry.Command -> {
                        val invoke = chosen.command.onInvoke
                        if (invoke != null) {
                            invoke()
                        } else {
                            onCommand(chosen.command)
                        }
                    }
                }
            }
        }

        searchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = refreshResults()
            override fun removeUpdate(e: DocumentEvent?) = refreshResults()
            override fun changedUpdate(e: DocumentEvent?) = refreshResults()
        })

        searchField.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_DOWN -> {
                        if (listModel.size() > 0) {
                            val next = (resultList.selectedIndex + 1).coerceAtMost(listModel.size() - 1)
                            resultList.selectedIndex = next
                            resultList.ensureIndexIsVisible(next)
                        }
                        e.consume()
                    }
                    KeyEvent.VK_UP -> {
                        if (listModel.size() > 0) {
                            val prev = (resultList.selectedIndex - 1).coerceAtLeast(0)
                            resultList.selectedIndex = prev
                            resultList.ensureIndexIsVisible(prev)
                        }
                        e.consume()
                    }
                    KeyEvent.VK_ENTER -> {
                        commitSelection()
                        e.consume()
                    }
                }
            }
        })

        resultList.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    commitSelection()
                    e.consume()
                }
            }
        })

        resultList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) commitSelection()
            }
        })

        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "palette-close")
        rootPane.actionMap.put("palette-close", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = dispose()
        })

        refreshResults()
        pack()
        setLocationRelativeTo(owner)
    }
}

/** Callbacks wired into the session [JMenuBar] and [PcSessionShortcuts]. */
data class PcSessionShellActions(
    val onOpenCommandPalette: () -> Unit,
    val onSelectPanel: (String) -> Unit,
    val onSelectCategory: (LpPanelCategory) -> Unit,
    val onToggleZen: () -> Unit,
    val onOpenPayments: () -> Unit,
    val onRefreshBalance: () -> Unit,
    val onTeleportHome: () -> Unit,
    val onOpenDirector: () -> Unit,
    val onOpenDiagnostics: () -> Unit,
    val onSendBugReport: () -> Unit,
    val onCheckUpdates: () -> Unit,
    val onShowAbout: () -> Unit,
    val onLogout: () -> Unit,
    val onExit: () -> Unit,
    val onToggleConfirmExit: (Boolean) -> Unit,
    val onSelectLayoutPack: (String) -> Unit = {},
    val onOpenAvatarHealth: () -> Unit = { onSelectPanel("avatar_health") },
    val onStopAndRevokePermissions: () -> Unit = {},
    val onFullAvatarReset: () -> Unit = {},
)

/**
 * Standard desktop [JMenuBar] for the session window: Session, World, Panels,
 * View, and Help menus with visible accelerators and mnemonics.
 */
class PcSessionMenuBar(
    initialExtendedMode: Boolean,
    val dockedMode: Boolean,
    initialConfirmExit: Boolean,
    private val actions: PcSessionShellActions,
) {
    var extendedMode: Boolean = initialExtendedMode
        private set
    val menuBar = JMenuBar()
    val confirmExitCheckItem = JCheckBoxMenuItem(PcStrings.desktop("Confirm before exit / log out"), initialConfirmExit)
    val zenMenuItem: JMenuItem
    private val panelsMenu = JMenu(PcStrings.desktop("Panels")).apply { mnemonic = KeyEvent.VK_P }

    init {
        // ---- Session --------------------------------------------------------
        val sessionMenu = JMenu(PcStrings.desktop("Session")).apply { mnemonic = KeyEvent.VK_S }
        sessionMenu.add(
            menuItem("Command Palette…", KeyEvent.VK_P, PcSessionShortcuts.COMMAND_PALETTE) {
                actions.onOpenCommandPalette()
            },
        )
        sessionMenu.add(menuItem(PcStrings.desktop("Payments / Balance…"), KeyEvent.VK_B, null) { actions.onOpenPayments() })
        sessionMenu.add(menuItem(PcStrings.desktop("Refresh Balance"), KeyEvent.VK_R, null) { actions.onRefreshBalance() })
        sessionMenu.addSeparator()
        sessionMenu.add(menuItem(PcStrings.desktop("Avatar Health…"), KeyEvent.VK_H, null) { actions.onOpenAvatarHealth() })
        sessionMenu.add(menuItem(PcStrings.desktop("Stop & Revoke Permissions"), KeyEvent.VK_V, null) { actions.onStopAndRevokePermissions() })
        sessionMenu.add(menuItem(PcStrings.desktop("Full Avatar Reset"), KeyEvent.VK_F, null) { actions.onFullAvatarReset() })
        sessionMenu.addSeparator()
        confirmExitCheckItem.mnemonic = KeyEvent.VK_C
        confirmExitCheckItem.addActionListener { actions.onToggleConfirmExit(confirmExitCheckItem.isSelected) }
        sessionMenu.add(confirmExitCheckItem)
        sessionMenu.addSeparator()
        sessionMenu.add(
            menuItem("Log out…", KeyEvent.VK_L, PcSessionShortcuts.LOGOUT) {
                actions.onLogout()
            },
        )
        sessionMenu.add(
            menuItem("Exit…", KeyEvent.VK_X, PcSessionShortcuts.EXIT) {
                actions.onExit()
            },
        )
        menuBar.add(sessionMenu)

        // ---- World ----------------------------------------------------------
        val worldMenu = JMenu(PcStrings.desktop("World")).apply { mnemonic = KeyEvent.VK_W }
        worldMenu.add(
            menuItem("Teleport…", KeyEvent.VK_T, PcSessionShortcuts.TELEPORT) {
                actions.onSelectPanel("teleport")
            },
        )
        worldMenu.add(menuItem("Teleport Home", KeyEvent.VK_H, null) { actions.onTeleportHome() })
        worldMenu.addSeparator()
        worldMenu.add(menuItem("Map", KeyEvent.VK_M, null) { actions.onSelectPanel("map") })
        worldMenu.add(menuItem("Nearby / Radar", KeyEvent.VK_N, null) { actions.onSelectPanel("radar") })
        worldMenu.add(menuItem("Search", KeyEvent.VK_S, null) { actions.onSelectPanel("search") })
        worldMenu.addSeparator()
        worldMenu.add(menuItem("Director…", KeyEvent.VK_D, null) { actions.onOpenDirector() })
        menuBar.add(worldMenu)

        // ---- Panels ---------------------------------------------------------
        rebuildPanelsMenu()
        menuBar.add(panelsMenu)

        // ---- View -----------------------------------------------------------
        val viewMenu = JMenu(PcStrings.desktop("View")).apply { mnemonic = KeyEvent.VK_V }
        zenMenuItem = menuItem("Toggle Zen Mode", KeyEvent.VK_Z, PcSessionShortcuts.ZEN_MODE) {
            actions.onToggleZen()
        }.apply {
            isEnabled = dockedMode
            if (!dockedMode) {
                toolTipText = PcStrings.desktop("Zen mode is available in docked layout")
            }
        }
        viewMenu.add(zenMenuItem)
        val categoriesMenu = JMenu(PcStrings.desktop("Switch Category")).apply { mnemonic = KeyEvent.VK_C }
        LpPanelCategory.entries.forEachIndexed { idx, category ->
            val ks = PcSessionShortcuts.categoryKeyStroke(idx)
            categoriesMenu.add(
                menuItem(category.displayName, null, ks) {
                    actions.onSelectCategory(category)
                },
            )
        }
        viewMenu.add(categoriesMenu)
        if (dockedMode) {
            viewMenu.addSeparator()
            val packsMenu = JMenu(PcStrings.desktop("Layout Pack")).apply { mnemonic = KeyEvent.VK_L }
            for (pack in PcLayoutPacks.ALL) {
                val item = JMenuItem("${pack.name} (${pack.key})")
                item.toolTipText = pack.subtitle
                item.addActionListener { actions.onSelectLayoutPack(pack.key) }
                packsMenu.add(item)
            }
            viewMenu.add(packsMenu)
        }
        menuBar.add(viewMenu)

        // ---- Help -----------------------------------------------------------
        val helpMenu = JMenu(PcStrings.desktop("Help")).apply { mnemonic = KeyEvent.VK_H }
        helpMenu.add(menuItem("Diagnostics…", KeyEvent.VK_D, null) { actions.onOpenDiagnostics() })
        helpMenu.add(menuItem("Send Bug Report…", KeyEvent.VK_B, null) { actions.onSendBugReport() })
        helpMenu.add(menuItem("Check for Updates", KeyEvent.VK_U, null) { actions.onCheckUpdates() })
        helpMenu.addSeparator()
        helpMenu.add(menuItem("About Linkpoint PC", KeyEvent.VK_A, null) { actions.onShowAbout() })
        menuBar.add(helpMenu)
    }

    /** Update the Panels menu live when ViewerMode switches between Simplified and Extended. */
    fun setExtendedMode(extended: Boolean) {
        if (extendedMode == extended) return
        extendedMode = extended
        rebuildPanelsMenu()
    }

    private fun rebuildPanelsMenu() {
        panelsMenu.removeAll()
        val grouped = LpLayoutModel.catalogByCategory(extendedMode)
        for ((category, entries) in grouped) {
            if (entries.isEmpty()) continue
            val subMenu = JMenu(category.displayName)
            for (entry in entries) {
                val item = JMenuItem(entry.title)
                item.addActionListener { actions.onSelectPanel(entry.id) }
                subMenu.add(item)
            }
            panelsMenu.add(subMenu)
        }
        panelsMenu.revalidate()
        panelsMenu.repaint()
    }

    private fun menuItem(
        label: String,
        mnemonicKey: Int?,
        acceleratorKey: KeyStroke?,
        onAction: () -> Unit,
    ): JMenuItem = JMenuItem(label).apply {
        if (mnemonicKey != null) mnemonic = mnemonicKey
        if (acceleratorKey != null) accelerator = acceleratorKey
        addActionListener { onAction() }
    }
}

/**
 * Registers global session shortcuts on a [JRootPane] without colliding with
 * chat text entry or local bindings in DirectorEditor (Esc, Ctrl+Z, Ctrl+Y),
 * VoicePanel (ContextMenu, Shift+F10), or CameraPresets (Esc).
 */
object PcSessionShortcuts {
    val COMMAND_PALETTE: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK)
    val TELEPORT: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_T, InputEvent.CTRL_DOWN_MASK)
    val ZEN_MODE: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0)
    val LOGOUT: KeyStroke = KeyStroke.getKeyStroke(
        KeyEvent.VK_L,
        InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
    )
    val EXIT: KeyStroke = KeyStroke.getKeyStroke(KeyEvent.VK_Q, InputEvent.CTRL_DOWN_MASK)

    fun categoryKeyStroke(index: Int): KeyStroke =
        KeyStroke.getKeyStroke(KeyEvent.VK_1 + index, InputEvent.CTRL_DOWN_MASK)

    /** Install all session shortcuts on [rootPane]. */
    fun install(rootPane: JRootPane, actions: PcSessionShellActions) {
        val im = rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        val am = rootPane.actionMap

        fun bind(keyStroke: KeyStroke, actionKey: String, block: () -> Unit) {
            im.put(keyStroke, actionKey)
            am.put(actionKey, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) = block()
            })
        }

        bind(COMMAND_PALETTE, "session-command-palette") { actions.onOpenCommandPalette() }
        bind(TELEPORT, "session-teleport") { actions.onSelectPanel("teleport") }
        bind(ZEN_MODE, "session-toggle-zen") { actions.onToggleZen() }
        bind(LOGOUT, "session-logout") { actions.onLogout() }
        bind(EXIT, "session-exit") { actions.onExit() }
        LpPanelCategory.entries.forEachIndexed { idx, category ->
            bind(categoryKeyStroke(idx), "session-category-${category.name.lowercase()}") {
                actions.onSelectCategory(category)
            }
        }
    }
}

/**
 * Guards window close and logout while connected so accidental clicks do not
 * immediately drop an active session.
 */
object PcExitGuard {
    /** Pure decision rule: confirm only while connected AND preference is enabled. */
    fun shouldConfirmSessionExit(isConnected: Boolean, confirmPreference: Boolean): Boolean =
        isConnected && confirmPreference

    /**
     * Show a modal confirmation dialog before disconnecting. Returns true if
     * the user confirms; returns false if they cancel or close the dialog.
     * If the user checks "Don't ask me again" and confirms, invokes [onDisablePrompt].
     */
    fun confirmSessionExit(
        parent: Component?,
        actionLabel: String,
        onDisablePrompt: () -> Unit,
    ): Boolean {
        val panel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
        }
        val msg = JLabel(PcStrings.desktopFmt("You are currently connected. Are you sure you want to {0}?", actionLabel))
        msg.alignmentX = Component.LEFT_ALIGNMENT
        val dontAsk = JCheckBox(PcStrings.desktop("Don't ask me again"))
        dontAsk.alignmentX = Component.LEFT_ALIGNMENT
        panel.add(msg)
        panel.add(Box.createVerticalStrut(8))
        panel.add(dontAsk)

        val choice = JOptionPane.showConfirmDialog(
            parent,
            panel,
            "Confirm $actionLabel",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (choice == JOptionPane.YES_OPTION) {
            if (dontAsk.isSelected) onDisablePrompt()
            return true
        }
        return false
    }
}
