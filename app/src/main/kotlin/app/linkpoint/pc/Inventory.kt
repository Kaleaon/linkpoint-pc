package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeCellRenderer
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Inventory (Milestone 6+) — pure tree/filter/formatting helpers and the Swing
 * [InventoryPanel] over the core's real [ViewerSession] inventory state and
 * mutation APIs.
 *
 * The pure helpers below have no Swing or session dependency and are exercised
 * directly by `--selftest`.
 */

/** Second Life permission mask bits (llpermissionsflags.h) carried in [InventoryItem.ownerMask]. */
const val PERM_TRANSFER = 0x00002000
const val PERM_MODIFY = 0x00004000
const val PERM_COPY = 0x00008000

/** A folder node in the assembled inventory tree, with sorted child folders and items. */
data class InventoryTreeNode(
    val folder: InventoryFolder,
    val children: List<InventoryTreeNode>,
    val items: List<InventoryItem>,
)

/** One slash-separated folder choice for move/copy destination pickers. */
data class FolderChoice(val id: Uuid, val path: String) {
    override fun toString(): String = path
}

/** Human-readable name for a Second Life asset type code ([InventoryItem.assetType]). */
fun inventoryAssetTypeLabel(assetType: Int): String = when (assetType) {
    0 -> "Texture"
    1 -> "Sound"
    2 -> "Calling card"
    3 -> "Landmark"
    5 -> "Clothing"
    6 -> "Object"
    7 -> "Notecard"
    10 -> "Script"
    13 -> "Body part"
    20 -> "Animation"
    21 -> "Gesture"
    24 -> "Link"
    25 -> "Folder link"
    49 -> "Mesh"
    56 -> "Settings"
    57 -> "Material"
    else -> "Type $assetType"
}

/**
 * Short permission summary for a Second Life permission bitmask (such as
 * [InventoryItem.ownerMask]): `M` modify, `C` copy, `T` transfer, `"none"` when
 * a non-zero mask grants none of those three, or `""` when [mask] is 0.
 */
fun formatPermissionMask(mask: Int): String {
    if (mask == 0) return ""
    val parts = mutableListOf<String>()
    if (mask and PERM_MODIFY != 0) parts += "M"
    if (mask and PERM_COPY != 0) parts += "C"
    if (mask and PERM_TRANSFER != 0) parts += "T"
    return if (parts.isEmpty()) "none" else parts.joinToString("/")
}

/** One item row's display text: name, asset type, and owner permissions summary when carried. */
fun inventoryItemLine(item: InventoryItem): String {
    val name = item.name.ifBlank { item.id.toString() }
    val type = inventoryAssetTypeLabel(item.assetType)
    val perms = formatPermissionMask(item.ownerMask)
    return if (perms.isEmpty()) "$name [$type]" else "$name [$type] ($perms)"
}

/** One folder row's display text: name, plus item count once its contents have been loaded. */
fun inventoryFolderLine(folder: InventoryFolder, loaded: Boolean, itemCount: Int): String {
    val name = folder.name.ifBlank { folder.id.toString() }
    return if (loaded) "$name ($itemCount)" else name
}

/**
 * Build a sorted folder tree from flat [folders] and [items] collections.
 *
 * Top-level roots are folders whose parent is null, [Uuid.ZERO], themselves, or
 * absent from [folders]; if [rootId] is among them it is placed first. Parent
 * cycles are broken safely so malformed trees cannot loop infinitely, and any
 * folders in a rootless cycle are still surfaced deterministically.
 */
fun buildInventoryTree(
    folders: Collection<InventoryFolder>,
    items: Collection<InventoryItem>,
    rootId: Uuid? = null,
): List<InventoryTreeNode> {
    if (folders.isEmpty()) return emptyList()
    val byId = folders.associateBy { it.id }
    val childrenByParent = HashMap<Uuid, MutableList<InventoryFolder>>()
    for (folder in byId.values) {
        val parent = folder.parentId
        if (parent != null && parent != Uuid.ZERO && parent != folder.id && parent in byId) {
            childrenByParent.getOrPut(parent) { mutableListOf() }.add(folder)
        }
    }
    val itemsByParent = items.groupBy { it.parentId }
        .mapValues { (_, list) -> list.sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() })) }

    val topFolders = byId.values
        .filter { f ->
            val p = f.parentId
            p == null || p == Uuid.ZERO || p == f.id || p !in byId
        }
        .sortedWith(
            compareBy<InventoryFolder>(
                { if (rootId != null && it.id == rootId) 0 else 1 },
                { it.name.lowercase() },
                { it.id.toString() },
            ),
        )

    val visited = HashSet<Uuid>()
    fun buildNode(folder: InventoryFolder, ancestry: Set<Uuid>): InventoryTreeNode {
        visited += folder.id
        val nextAncestry = ancestry + folder.id
        val childFolders = childrenByParent[folder.id]
            .orEmpty()
            .filter { it.id !in nextAncestry }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
        return InventoryTreeNode(
            folder = folder,
            children = childFolders.map { buildNode(it, nextAncestry) },
            items = itemsByParent[folder.id].orEmpty(),
        )
    }

    val roots = mutableListOf<InventoryTreeNode>()
    for (top in topFolders) {
        if (top.id !in visited) roots += buildNode(top, emptySet())
    }
    val remaining = byId.values
        .filter { it.id !in visited }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
    for (folder in remaining) {
        if (folder.id !in visited) roots += buildNode(folder, emptySet())
    }
    return roots
}

/** Build a folder tree directly from a core [InventoryState]. */
fun buildInventoryTree(state: InventoryState): List<InventoryTreeNode> =
    buildInventoryTree(state.folders.values, state.items.values.flatten(), state.rootId)

/** Filter a flat list of items by case-insensitive substring match on [InventoryItem.name]. */
fun filterInventoryItems(items: List<InventoryItem>, query: String): List<InventoryItem> {
    val needle = query.trim()
    if (needle.isEmpty()) return items
    return items.filter { it.name.contains(needle, ignoreCase = true) }
}

/**
 * Filter a folder tree by case-insensitive substring match on folder and item names.
 *
 * A folder is kept if its own name matches, if any of its items match, or if any
 * descendant folder is kept. When a folder's own name matches, its direct items
 * remain visible; otherwise only items matching [query] are retained.
 */
fun filterInventoryTree(roots: List<InventoryTreeNode>, query: String): List<InventoryTreeNode> {
    val needle = query.trim()
    if (needle.isEmpty()) return roots
    fun filterNode(node: InventoryTreeNode): InventoryTreeNode? {
        val folderMatches = node.folder.name.contains(needle, ignoreCase = true)
        val matchingItems = filterInventoryItems(node.items, needle)
        val matchingChildren = node.children.mapNotNull { filterNode(it) }
        if (!folderMatches && matchingItems.isEmpty() && matchingChildren.isEmpty()) return null
        val keptItems = if (folderMatches) node.items else matchingItems
        return InventoryTreeNode(node.folder, matchingChildren, keptItems)
    }
    return roots.mapNotNull { filterNode(it) }
}

/**
 * True when [candidateParentId] is [folderId] itself or lies inside [folderId]'s
 * subtree in [folders]. Used to prevent moving a folder into itself or a descendant.
 */
fun isFolderDescendantOrSelf(
    folders: Map<Uuid, InventoryFolder>,
    folderId: Uuid,
    candidateParentId: Uuid,
): Boolean {
    var cur: Uuid? = candidateParentId
    val seen = HashSet<Uuid>()
    while (cur != null && cur != Uuid.ZERO && seen.add(cur)) {
        if (cur == folderId) return true
        cur = folders[cur]?.parentId
    }
    return false
}

/** Flatten a folder tree into depth-first slash-separated paths for destination pickers. */
fun flattenFolderChoices(roots: List<InventoryTreeNode>): List<FolderChoice> {
    val out = mutableListOf<FolderChoice>()
    fun walk(node: InventoryTreeNode, prefix: String) {
        val name = node.folder.name.ifBlank { node.folder.id.toString() }
        val path = if (prefix.isEmpty()) name else "$prefix / $name"
        out += FolderChoice(node.folder.id, path)
        for (child in node.children) walk(child, path)
    }
    for (root in roots) walk(root, "")
    return out
}


/**
 * Inventory filter tabs (modernization pass 2 — Firestorm's custom
 * filter tabs + the official viewer's Favourites, in one row): ALL is
 * today's behaviour; FAVOURITES keeps only starred items (and the
 * folders on their path); the type tabs keep one asset family. Pure
 * tree transforms, the [filterInventoryTree] shape.
 */
enum class PcInventoryFilterTab(val label: String) {
    ALL("All"),
    LIBRARY("Library"),
    FAVOURITES("★ Favourites"),
    TEXTURES("Textures"),
    OBJECTS("Objects"),
    WEARABLES("Wearables"),
    MEDIA("Sound & Anim"),
    SCRIPTS("Scripts"),
    OTHER("Other"),
}

private val KNOWN_TAB_ASSET_TYPES: Set<Int> = setOf(0, 57, 6, 49, 5, 13, 1, 20, 21, 10)

/** True when [item] belongs to [tab]'s family (ALL/LIBRARY/FAVOURITES handled at tree level). */
fun inventoryItemMatchesTab(item: InventoryItem, tab: PcInventoryFilterTab): Boolean = when (tab) {
    PcInventoryFilterTab.ALL, PcInventoryFilterTab.LIBRARY, PcInventoryFilterTab.FAVOURITES -> true
    PcInventoryFilterTab.TEXTURES -> item.assetType == 0 || item.assetType == 57
    PcInventoryFilterTab.OBJECTS -> item.assetType == 6 || item.assetType == 49
    PcInventoryFilterTab.WEARABLES -> item.assetType == 5 || item.assetType == 13
    PcInventoryFilterTab.MEDIA -> item.assetType == 1 || item.assetType == 20 || item.assetType == 21
    PcInventoryFilterTab.SCRIPTS -> item.assetType == 10
    PcInventoryFilterTab.OTHER -> item.assetType !in KNOWN_TAB_ASSET_TYPES
}

/** Keep only items matching [tab] (and, for FAVOURITES, only [favouriteIds]; for LIBRARY, only the Library subtree). */
fun filterInventoryTreeByTab(
    roots: List<InventoryTreeNode>,
    tab: PcInventoryFilterTab,
    favouriteIds: Set<Uuid>,
): List<InventoryTreeNode> {
    if (tab == PcInventoryFilterTab.ALL) return roots
    if (tab == PcInventoryFilterTab.LIBRARY) {
        return roots.filter { PcLibraryLogic.isLibraryRootNode(it) }
    }
    fun keep(item: InventoryItem): Boolean =
        inventoryItemMatchesTab(item, tab) && (tab != PcInventoryFilterTab.FAVOURITES || item.id in favouriteIds)
    fun filterNode(node: InventoryTreeNode): InventoryTreeNode? {
        val keptItems = node.items.filter { keep(it) }
        val keptChildren = node.children.mapNotNull { filterNode(it) }
        if (keptItems.isEmpty() && keptChildren.isEmpty()) return null
        return InventoryTreeNode(node.folder, keptChildren, keptItems)
    }
    return roots.mapNotNull { filterNode(it) }
}

/**
 * Single-pass combined filter matching
 * `filterInventoryTreeByTab(filterInventoryTree(roots, query), tab, favouriteIds)`
 * while allocating at most one filtered tree and fast-pathing blank queries on [PcInventoryFilterTab.ALL].
 */
fun filterInventoryTree(
    roots: List<InventoryTreeNode>,
    query: String,
    tab: PcInventoryFilterTab,
    favouriteIds: Set<Uuid>,
): List<InventoryTreeNode> {
    val needle = query.trim()
    if (needle.isEmpty() && tab == PcInventoryFilterTab.ALL) return roots
    if (needle.isEmpty()) return filterInventoryTreeByTab(roots, tab, favouriteIds)
    if (tab == PcInventoryFilterTab.ALL) return filterInventoryTree(roots, needle)
    if (tab == PcInventoryFilterTab.LIBRARY) {
        return filterInventoryTree(roots.filter { PcLibraryLogic.isLibraryRootNode(it) }, needle)
    }
    fun keepTab(item: InventoryItem): Boolean =
        inventoryItemMatchesTab(item, tab) && (tab != PcInventoryFilterTab.FAVOURITES || item.id in favouriteIds)
    fun filterNode(node: InventoryTreeNode): InventoryTreeNode? {
        val folderMatches = node.folder.name.contains(needle, ignoreCase = true)
        val keptItems = if (folderMatches) {
            node.items.filter { keepTab(it) }
        } else {
            node.items.filter { keepTab(it) && it.name.contains(needle, ignoreCase = true) }
        }
        val keptChildren = node.children.mapNotNull { filterNode(it) }
        if (keptItems.isEmpty() && keptChildren.isEmpty()) return null
        return InventoryTreeNode(node.folder, keptChildren, keptItems)
    }
    return roots.mapNotNull { filterNode(it) }
}

/**
 * Inventory favourites (pass 2): a per-install set of item ids,
 * starred from the Inventory panel. Persisted as one id per line via
 * [AtomicFiles] (fail-open load — a corrupt file means no favourites,
 * never a broken panel). Bridge-local by design: favourites are a
 * viewer convenience, not grid state.
 */
object PcInventoryFavourites {
    fun serialize(ids: Set<Uuid>): String = buildString {
        appendLine("# linkpoint-inventory-favourites v1")
        for (id in ids.map { it.toString() }.sorted()) appendLine(id)
    }

    fun parse(text: String?): Set<Uuid> {
        if (text.isNullOrBlank()) return emptySet()
        return text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()
    }

    fun toggle(ids: Set<Uuid>, itemId: Uuid): Set<Uuid> = if (itemId in ids) ids - itemId else ids + itemId

    fun file(dir: java.io.File = AppDataPaths.dataDir()): java.io.File =
        java.io.File(dir, "linkpoint-inventory-favourites.txt")

    fun load(dir: java.io.File = AppDataPaths.dataDir()): Set<Uuid> =
        runCatching { parse(file(dir).takeIf { it.isFile }?.readText()) }.getOrDefault(emptySet())

    fun save(ids: Set<Uuid>, dir: java.io.File = AppDataPaths.dataDir()): Boolean =
        AtomicFiles.writeText(file(dir), serialize(ids))
}

/**
 * Swing inventory browser wired to [ViewerSession.inventory] and the session's
 * real fetch/mutation methods (`fetchInventoryFolder`, `createInventoryFolder`,
 * `renameInventoryFolder`, `renameInventoryItem`, `moveInventoryFolder`,
 * `moveInventoryItem`, `copyInventoryItem`, `deleteInventoryFolder`,
 * `deleteInventoryItem`).
 */
class InventoryPanel(
    private val session: ViewerSession,
    private val http: Http? = null,
    private val onEditScript: ((InventoryItem) -> Unit)? = null,
    private val soundPreviewController: PcSoundPreviewController? = null,
    private val actionsSession: PcInventoryActionsSession? = null,
    private val shareSession: PcShareSession? = null,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private data class FolderTreeEntry(
        val folder: InventoryFolder,
        val loaded: Boolean,
        val itemCount: Int,
    )

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val filterField = PcAccessibleControls.accessibleTextField("Filter")
    private val clearFilterButton = JButton(PcStrings.base("common.clear"))
    private val fetchFolderButton = JButton(PcStrings.desktop("Fetch folder"))

    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode("Inventory"))
    private val folderTree = JTree(treeModel)

    private val itemModel = DefaultListModel<InventoryItem>()
    private val itemList = JList(itemModel)
    private val detailLabel = JLabel(PcStrings.desktop("Pick a folder to inspect its contents."))

    private val openButton = PcAccessibleControls.accessibleActionButton(
        text = PcStrings.desktop("Open"),
        accessibleDescription = "Open the selected inventory item",
    ) {
        itemList.selectedValue?.let { activateItem(it) }
    }
    private val newFolderButton = JButton(PcStrings.desktop("New folder"))
    private val newNotecardButton = JButton(PcStrings.desktop("New notecard"))
    private val renameButton = JButton(PcStrings.shell("settings_outfit_bom_dialogs_rename"))
    private val moveButton = JButton(PcStrings.desktop("Move…"))
    private val copyItemButton = JButton(PcStrings.desktop("Copy item…"))
    private val deleteButton = JButton(PcStrings.shell("settings_outfits_appearance_delete_2"))
    private val wearButton = JButton(PcStrings.desktop("Wear"))
    private val addButton = JButton(PcStrings.desktop("Add"))
    private val attachButton = JButton(PcStrings.desktop("Attach"))
    private val detachButton = JButton(PcStrings.desktop("Detach"))
    private val rezButton = JButton(PcStrings.desktop("Rez"))
    private val previewButton = JButton(PcStrings.desktop("Preview"))
    private val shareButton = JButton(PcStrings.desktop("Share…"))
    private val findOriginalButton = JButton(PcStrings.desktop("Find Original"))
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel(" ")

    private val effectiveActionsSession: PcInventoryActionsSession =
        actionsSession ?: PcInventoryActionsSessionAdapter(
            session = session,
            outfitsAdapter = PcOutfitsSessionAdapter(session),
            http = http,
        )
    private val effectiveShareSession: PcShareSession =
        shareSession ?: PcShareSessionAdapter(session)
    private val tabButtons = LinkedHashMap<PcInventoryFilterTab, javax.swing.JToggleButton>()

    // Mirror cycle 342 (Android a60b1d1c — Quick Unpacker + shopping
    // tools): the unpack banner + Unpack Box button, and the texture
    // preview fetcher. The fetcher exists only when Main passes its
    // Http; without it, double-clicking a texture reports so honestly.
    private val unpackHost = PcUnpackHost(panelScope, PcUnpackSessionAdapter(session))
    private val textureFetcher: TextureFetcher? =
        http?.let { TextureFetcher(it, panelScope, capability = { session.capabilities.value["GetTexture"] }) }
    private val unpackButton = JButton(PcStrings.desktop("Unpack Box"))
    private val editScriptButton = JButton(PcStrings.desktop("Edit Script"))
    private val unpackBannerLabel = PcAccessibleControls.accessibleStatusLabel(" ")
    private val unpackDismissButton = JButton(PcStrings.base("common.dismiss"))
    private val unpackBanner = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
        add(unpackBannerLabel)
        add(unpackDismissButton)
        isVisible = false
    }

    private var currentState: InventoryState = session.inventory.value
    private var cachedTreeState: InventoryState? = null
    private var cachedBaseTree: List<InventoryTreeNode> = emptyList()
    private var filterTab: PcInventoryFilterTab = PcInventoryFilterTab.ALL
    private var favouriteIds: Set<Uuid> = PcInventoryFavourites.load()
    private val favouriteButton = JButton(PcStrings.desktop("★ Favourite"))
    private var displayedItemsByFolder: Map<Uuid, List<InventoryItem>> = emptyMap()
    private var selectedFolderId: Uuid? = null
    private var rebuildingTree = false
    private var treeDirty = false
    @Volatile
    private var stopped = false
    private val inFlightFetches = HashSet<Uuid>()

    private val filterDebounceTimer = Timer(150) { rebuildTreeOrDefer() }.apply { isRepeats = false }
    private val stateCoalesceTimer = Timer(75) { rebuildTreeOrDefer() }.apply { isRepeats = false }

    init {
        val filterRow = JPanel(BorderLayout(6, 0))
        filterRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Filter:"), filterField), BorderLayout.WEST)
        filterRow.add(filterField, BorderLayout.CENTER)
        val filterRight = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0))
        filterRight.add(clearFilterButton)
        filterRight.add(fetchFolderButton)
        filterRow.add(filterRight, BorderLayout.EAST)

        folderTree.isRootVisible = false
        folderTree.showsRootHandles = true
        folderTree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        folderTree.cellRenderer = object : DefaultTreeCellRenderer() {
            override fun getTreeCellRendererComponent(
                tree: JTree, value: Any?, sel: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
            ): Component {
                val c = super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus)
                val node = value as? DefaultMutableTreeNode
                val entry = node?.userObject as? FolderTreeEntry
                if (entry != null) {
                    text = inventoryFolderLine(entry.folder, entry.loaded, entry.itemCount)
                }
                return c
            }
        }
        folderTree.addTreeSelectionListener {
            if (rebuildingTree) return@addTreeSelectionListener
            val folder = selectedTreeFolder()
            selectedFolderId = folder?.id
            itemList.clearSelection()
            refreshItemList()
            updateButtons()
            if (folder != null && folder.id !in currentState.loaded) {
                triggerFetch(folder.id, automatic = true)
            }
        }
        // Clicking the tree again when the same folder is already selected lets
        // the user clear item selection and target the folder for Rename/Move/Delete.
        folderTree.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (itemList.selectedIndex >= 0) {
                    itemList.clearSelection()
                    updateButtons()
                }
            }
        })

        itemList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        itemList.dragEnabled = true
        itemList.transferHandler = PcInventoryDragExportHandler { itemList.selectedValue }
        itemList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryItem)?.let {
                    text = (if (it.id in favouriteIds) "★ " else "") + inventoryItemLine(it)
                }
                return c
            }
        }
        itemList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                updateDetailLabel()
                updateButtons()
            }
        }
        itemList.addMouseListener(object : MouseAdapter() {
            private fun maybeShowPopup(e: MouseEvent) {
                if (!e.isPopupTrigger) return
                val idx = itemList.locationToIndex(e.point)
                if (idx >= 0) itemList.selectedIndex = idx
                val item = itemList.selectedValue ?: return
                showItemContextMenu(item, e.component, e.x, e.y)
            }

            override fun mousePressed(e: MouseEvent) = maybeShowPopup(e)
            override fun mouseReleased(e: MouseEvent) = maybeShowPopup(e)
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 2) return
                val item = itemList.selectedValue ?: return
                activateItem(item)
            }
        })
        itemList.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "inventory-clear-item-selection")
        itemList.actionMap.put("inventory-clear-item-selection", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                if (itemList.selectedIndex >= 0) {
                    itemList.clearSelection()
                    updateDetailLabel()
                    updateButtons()
                }
                folderTree.requestFocusInWindow()
            }
        })
        PcAccessibleControls.bindListActivation(
            list = itemList,
            actionKey = "inventory-open-selected-item",
            onActivate = ::activateItem,
        )

        val leftPane = JScrollPane(folderTree).apply { preferredSize = Dimension(280, 0) }
        val rightPane = JPanel(BorderLayout())
        rightPane.add(JScrollPane(itemList), BorderLayout.CENTER)
        rightPane.add(detailLabel, BorderLayout.SOUTH)
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, rightPane)
        split.dividerLocation = 280

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        actions.add(openButton)
        actions.add(wearButton)
        actions.add(addButton)
        actions.add(attachButton)
        actions.add(detachButton)
        actions.add(rezButton)
        actions.add(previewButton)
        actions.add(shareButton)
        actions.add(findOriginalButton)
        actions.add(unpackButton)
        actions.add(newFolderButton)
        actions.add(newNotecardButton)
        actions.add(renameButton)
        actions.add(moveButton)
        actions.add(copyItemButton)
        actions.add(deleteButton)
        actions.add(favouriteButton)
        actions.add(editScriptButton)
        val south = JPanel(BorderLayout())
        south.add(unpackBanner, BorderLayout.NORTH)
        south.add(actions, BorderLayout.CENTER)
        south.add(statusLabel, BorderLayout.SOUTH)

        val tabRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        val tabGroup = javax.swing.ButtonGroup()
        for (tab in PcInventoryFilterTab.entries) {
            val toggle = javax.swing.JToggleButton(tab.label).apply {
                isSelected = tab == PcInventoryFilterTab.ALL
                addActionListener {
                    filterTab = tab
                    filterDebounceTimer.stop()
                    stateCoalesceTimer.stop()
                    rebuildTreeOrDefer()
                }
            }
            tabGroup.add(toggle)
            tabRow.add(toggle)
            tabButtons[tab] = toggle
        }
        val north = JPanel(BorderLayout())
        north.add(filterRow, BorderLayout.NORTH)
        north.add(tabRow, BorderLayout.SOUTH)
        add(north, BorderLayout.NORTH)
        add(split, BorderLayout.CENTER)
        add(south, BorderLayout.SOUTH)

        wireControls()
        addHierarchyListener { e ->
            if ((e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong()) != 0L && isShowing && treeDirty && !stopped) {
                filterDebounceTimer.stop()
                stateCoalesceTimer.stop()
                rebuildTree()
            }
        }
        applyState(currentState)
        collectInventory()
        // Mirror cycle 342: the unpack banner follows the host state
        // (Android's InventoryUnpackStatusBanner over unpackProgress).
        unpackHost.addListener { state ->
            SwingUtilities.invokeLater { updateUnpackBanner(state) }
        }
    }

    private fun wireControls() {
        filterField.onDocumentChange { scheduleFilterRebuild() }
        clearFilterButton.addActionListener {
            filterField.text = ""
            filterDebounceTimer.stop()
            stateCoalesceTimer.stop()
            rebuildTreeOrDefer()
            filterField.requestFocusInWindow()
        }
        fetchFolderButton.addActionListener {
            val folderId = selectedFolderId ?: currentState.rootId
            if (folderId == null) {
                reportStatus("Pick a folder to fetch.")
            } else {
                triggerFetch(folderId, automatic = false)
            }
        }
        newFolderButton.addActionListener { onNewFolder() }
        newNotecardButton.addActionListener { onNewNotecard() }
        renameButton.addActionListener { onRename() }
        moveButton.addActionListener { onMove() }
        copyItemButton.addActionListener { onCopyItem() }
        deleteButton.addActionListener { onDelete() }
        wearButton.addActionListener { itemList.selectedValue?.let { onWearOrAdd(it, replace = true) } }
        addButton.addActionListener { itemList.selectedValue?.let { onWearOrAdd(it, replace = false) } }
        attachButton.addActionListener { itemList.selectedValue?.let { onAttach(it) } }
        detachButton.addActionListener { itemList.selectedValue?.let { onDetach(it) } }
        rezButton.addActionListener { itemList.selectedValue?.let { onRez(it) } }
        previewButton.addActionListener { itemList.selectedValue?.let { openMediaOrTexturePreview(it) } }
        shareButton.addActionListener { itemList.selectedValue?.let { openShareDialog(it) } }
        findOriginalButton.addActionListener { itemList.selectedValue?.let { findOriginalAndNavigate(it) } }
        unpackButton.addActionListener { onUnpackBox() }
        editScriptButton.addActionListener {
            val item = itemList.selectedValue ?: return@addActionListener
            if (item.assetType == 10) {
                onEditScript?.invoke(item)
            }
        }
        unpackDismissButton.addActionListener { unpackHost.dismiss() }
        favouriteButton.addActionListener {
            val item = itemList.selectedValue
            if (item == null) {
                reportStatus("Pick an item to favourite.")
            } else {
                favouriteIds = PcInventoryFavourites.toggle(favouriteIds, item.id)
                PcInventoryFavourites.save(favouriteIds)
                reportStatus(
                    if (item.id in favouriteIds) "Favourited ${item.name}." else "Removed ${item.name} from favourites.",
                )
                refreshItemList()
            }
        }
    }

    private fun collectInventory() {
        panelScope.launch {
            session.inventory.collect { state ->
                SwingUtilities.invokeLater { applyState(state) }
            }
        }
    }

    private fun applyState(state: InventoryState) {
        if (stopped) return
        currentState = state
        scheduleStateRebuild()
    }

    private fun baseTree(): List<InventoryTreeNode> {
        val state = currentState
        if (cachedTreeState !== state) {
            cachedBaseTree = buildInventoryTree(state)
            cachedTreeState = state
        }
        return cachedBaseTree
    }

    private fun scheduleFilterRebuild() {
        if (stopped) return
        treeDirty = true
        if (isShowing) filterDebounceTimer.restart()
    }

    private fun scheduleStateRebuild() {
        if (stopped) return
        treeDirty = true
        if (isShowing) stateCoalesceTimer.restart()
    }

    private fun rebuildTreeOrDefer() {
        if (stopped) return
        if (!isShowing) {
            treeDirty = true
            return
        }
        rebuildTree()
    }

    private fun selectedTreeFolder(): InventoryFolder? {
        val node = folderTree.lastSelectedPathComponent as? DefaultMutableTreeNode ?: return null
        return (node.userObject as? FolderTreeEntry)?.folder
    }

    private fun treePathFor(node: DefaultMutableTreeNode): TreePath {
        val nodes = node.path
        return TreePath(Array<Any>(nodes.size) { nodes[it] })
    }

    private fun rebuildTree() {
        filterDebounceTimer.stop()
        stateCoalesceTimer.stop()
        treeDirty = false
        val expandedIds = HashSet<Uuid>()
        for (row in 0 until folderTree.rowCount) {
            if (folderTree.isExpanded(row)) {
                val node = folderTree.getPathForRow(row)?.lastPathComponent as? DefaultMutableTreeNode
                val entry = node?.userObject as? FolderTreeEntry
                if (entry != null) expandedIds += entry.folder.id
            }
        }
        val query = filterField.text
        val filteredRoots = filterInventoryTree(baseTree(), query, filterTab, favouriteIds)
        val itemsIndex = HashMap<Uuid, List<InventoryItem>>()
        val nodeMap = HashMap<Uuid, DefaultMutableTreeNode>()

        fun toSwingNode(treeNode: InventoryTreeNode): DefaultMutableTreeNode {
            itemsIndex[treeNode.folder.id] = treeNode.items
            val entry = FolderTreeEntry(
                folder = treeNode.folder,
                loaded = treeNode.folder.id in currentState.loaded,
                itemCount = treeNode.items.size,
            )
            val swingNode = DefaultMutableTreeNode(entry)
            nodeMap[treeNode.folder.id] = swingNode
            for (child in treeNode.children) {
                swingNode.add(toSwingNode(child))
            }
            return swingNode
        }

        val swingRoot = DefaultMutableTreeNode("Inventory")
        for (root in filteredRoots) {
            swingRoot.add(toSwingNode(root))
        }
        displayedItemsByFolder = itemsIndex

        rebuildingTree = true
        try {
            treeModel.setRoot(swingRoot)
            val filtering = query.isNotBlank()
            if (filtering) {
                for (node in nodeMap.values) {
                    if (node.childCount > 0) folderTree.expandPath(treePathFor(node))
                }
            } else {
                for (root in filteredRoots) {
                    nodeMap[root.folder.id]?.let { folderTree.expandPath(treePathFor(it)) }
                }
                for (id in expandedIds) {
                    nodeMap[id]?.let { folderTree.expandPath(treePathFor(it)) }
                }
            }
            val selId = selectedFolderId
            if (selId != null) {
                val targetNode = nodeMap[selId]
                if (targetNode != null) {
                    folderTree.selectionPath = treePathFor(targetNode)
                } else {
                    selectedFolderId = null
                }
            }
        } finally {
            rebuildingTree = false
        }

        refreshItemList()
        updateButtons()
    }

    private fun refreshItemList() {
        val previousItemId = itemList.selectedValue?.id
        val folderId = selectedFolderId
        val items = if (folderId != null) displayedItemsByFolder[folderId].orEmpty() else emptyList()
        itemModel.clear()
        items.forEach { itemModel.addElement(it) }
        if (previousItemId != null) {
            val idx = items.indexOfFirst { it.id == previousItemId }
            if (idx >= 0) itemList.selectedIndex = idx
        }
        updateDetailLabel()
    }

    private fun updateDetailLabel() {
        val item = itemList.selectedValue
        if (item != null) {
            val desc = item.description.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
            detailLabel.text = "Item: ${inventoryItemLine(item)}$desc"
            return
        }
        val folderId = selectedFolderId
        if (folderId == null) {
            detailLabel.text = if (currentState.folders.isEmpty()) {
                "Inventory skeleton not loaded yet."
            } else {
                "Pick a folder to inspect its contents."
            }
            return
        }
        val folderName = currentState.folders[folderId]?.name?.ifBlank { folderId.toString() } ?: folderId.toString()
        val count = itemModel.size()
        detailLabel.text = when {
            folderId in inFlightFetches -> "Folder: $folderName — fetching…"
            folderId in currentState.loaded -> "Folder: $folderName — $count item(s)"
            else -> "Folder: $folderName — not fetched yet (click Fetch folder to load)"
        }
    }

    private fun updateButtons() {
        val hasFolders = currentState.folders.isNotEmpty()
        val folderId = selectedFolderId
        val item = itemList.selectedValue
        val isRoot = folderId != null && folderId == currentState.rootId
        val inLibrary = filterTab == PcInventoryFilterTab.LIBRARY ||
            PcLibraryLogic.isLibraryFolder(currentState, folderId) ||
            (item != null && PcLibraryLogic.isLibraryItem(currentState, item))

        openButton.isEnabled = item != null
        fetchFolderButton.isEnabled = folderId != null || currentState.rootId != null
        newFolderButton.isEnabled = !inLibrary && (folderId != null || currentState.rootId != null)
        newNotecardButton.isEnabled = !inLibrary && (folderId != null || currentState.rootId != null)
        renameButton.isEnabled = !inLibrary && (item != null || folderId != null)
        moveButton.isEnabled = !inLibrary && hasFolders && (item != null || (folderId != null && !isRoot))
        copyItemButton.isEnabled = hasFolders && item != null
        deleteButton.isEnabled = !inLibrary && (item != null || (folderId != null && !isRoot))
        unpackButton.isEnabled = item != null && PcInventoryActionLogic.isUnpackable(item)
        editScriptButton.isEnabled = item != null && item.assetType == 10 && onEditScript != null
        val isWearableOrObj = item != null && (
            item.assetType == PcInventoryActionLogic.ASSET_CLOTHING ||
                item.assetType == PcInventoryActionLogic.ASSET_BODY_PART ||
                item.assetType == PcInventoryActionLogic.ASSET_OBJECT ||
                PcFindOriginalLogic.isLink(item)
            )
        wearButton.isEnabled = isWearableOrObj
        addButton.isEnabled = isWearableOrObj
        attachButton.isEnabled = item != null && (item.assetType == PcInventoryActionLogic.ASSET_OBJECT || PcFindOriginalLogic.isLink(item))
        detachButton.isEnabled = item != null && (item.assetType == PcInventoryActionLogic.ASSET_OBJECT || PcFindOriginalLogic.isLink(item))
        rezButton.isEnabled = item != null && item.assetType == PcInventoryActionLogic.ASSET_OBJECT
        previewButton.isEnabled = item != null && (
            item.assetType == PcInventoryActionLogic.ASSET_TEXTURE ||
                item.assetType == ASSET_SOUND ||
                item.assetType == PcInventoryActionLogic.ASSET_ANIMATION ||
                item.assetType == PcInventoryActionLogic.ASSET_GESTURE
            )
        shareButton.isEnabled = item != null && !inLibrary && !PcFindOriginalLogic.isLink(item)
        findOriginalButton.isEnabled = item != null && PcFindOriginalLogic.isLink(item)
    }

    private fun activateItem(item: InventoryItem) {
        if (item.assetType == 10 && onEditScript != null) {
            onEditScript.invoke(item)
            return
        }
        when (PcInventoryActionLogic.primaryTapDecision(item)) {
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW ->
                openTexturePreview(item)
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_NOTECARD_READER ->
                openNotecardDialog(PcNotecardEditMode.Edit(item, ""))
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM ->
                confirmLandmarkTeleport(item)
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_ACTION_SHEET -> {
                when (item.assetType) {
                    ASSET_SOUND,
                    PcInventoryActionLogic.ASSET_ANIMATION,
                    PcInventoryActionLogic.ASSET_GESTURE,
                    -> openMediaPreview(item)
                    else -> showItemContextMenu(item, itemList, 16, 16)
                }
            }
        }
    }

    private fun showItemContextMenu(item: InventoryItem, invoker: Component, x: Int, y: Int) {
        val inLibrary = PcLibraryLogic.isLibraryItem(currentState, item)
        val menu = JPopupMenu()
        val addMenu = { label: String, enabled: Boolean, action: () -> Unit ->
            val mi = JMenuItem(label)
            mi.isEnabled = enabled
            mi.addActionListener { action() }
            menu.add(mi)
        }
        val isWearableOrObj = item.assetType == PcInventoryActionLogic.ASSET_CLOTHING ||
            item.assetType == PcInventoryActionLogic.ASSET_BODY_PART ||
            item.assetType == PcInventoryActionLogic.ASSET_OBJECT ||
            PcFindOriginalLogic.isLink(item)
        addMenu("Wear", isWearableOrObj) { onWearOrAdd(item, replace = true) }
        addMenu("Add", isWearableOrObj) { onWearOrAdd(item, replace = false) }
        addMenu("Attach", item.assetType == PcInventoryActionLogic.ASSET_OBJECT || PcFindOriginalLogic.isLink(item)) { onAttach(item) }
        addMenu("Detach", item.assetType == PcInventoryActionLogic.ASSET_OBJECT || PcFindOriginalLogic.isLink(item)) { onDetach(item) }
        addMenu("Rez", item.assetType == PcInventoryActionLogic.ASSET_OBJECT) { onRez(item) }
        addMenu("Unpack Box", PcInventoryActionLogic.isUnpackable(item)) { onUnpackBox() }
        menu.addSeparator()
        if (item.assetType == PcInventoryActionLogic.ASSET_NOTECARD) {
            addMenu("Read / Edit Notecard", true) { openNotecardDialog(PcNotecardEditMode.Edit(item, "")) }
        }
        if (item.assetType == PcInventoryActionLogic.ASSET_LANDMARK) {
            addMenu("Teleport to Landmark…", true) { confirmLandmarkTeleport(item) }
        }
        addMenu(
            "Preview",
            item.assetType == PcInventoryActionLogic.ASSET_TEXTURE ||
                item.assetType == ASSET_SOUND ||
                item.assetType == PcInventoryActionLogic.ASSET_ANIMATION ||
                item.assetType == PcInventoryActionLogic.ASSET_GESTURE,
        ) { openMediaOrTexturePreview(item) }
        addMenu("Share…", !inLibrary && !PcFindOriginalLogic.isLink(item)) { openShareDialog(item) }
        addMenu("Find Original", PcFindOriginalLogic.isLink(item)) { findOriginalAndNavigate(item) }
        menu.show(invoker, x, y)
    }

    private fun confirmLandmarkTeleport(item: InventoryItem) {
        val choice = JOptionPane.showConfirmDialog(
            this,
            "Teleport to landmark \"${item.name}\"?",
            "Landmark Teleport",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE,
        )
        if (choice != JOptionPane.YES_OPTION) return
        panelScope.launch {
            val res = effectiveActionsSession.teleportToLandmark(item)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Teleporting to landmark \"${item.name}\"…") }
                    .onFailure { e -> reportStatus("Landmark teleport failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun openNotecardDialog(mode: PcNotecardEditMode) {
        PcNotecardDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            actionsSession = effectiveActionsSession,
            mode = mode,
            onStatus = { reportStatus(it) },
        ).isVisible = true
    }

    private fun openMediaPreview(item: InventoryItem) {
        PcMediaPreviewDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            item = item,
            soundController = soundPreviewController,
            actionsSession = effectiveActionsSession,
            onStatus = { reportStatus(it) },
        ).isVisible = true
    }

    private fun openMediaOrTexturePreview(item: InventoryItem) {
        if (item.assetType == PcInventoryActionLogic.ASSET_TEXTURE) {
            openTexturePreview(item)
        } else {
            openMediaPreview(item)
        }
    }

    private fun openShareDialog(item: InventoryItem) {
        PcInventoryShareDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            shareSession = effectiveShareSession,
            preselectedItem = item,
            onStatus = { reportStatus(it) },
        ).isVisible = true
    }

    private fun onWearOrAdd(item: InventoryItem, replace: Boolean) {
        panelScope.launch {
            val res = effectiveActionsSession.wearOrAddItem(item, replace = replace)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus(it) }
                    .onFailure { e -> reportStatus("Wear/Add failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun onAttach(item: InventoryItem) {
        panelScope.launch {
            val res = effectiveActionsSession.attachItem(item, point = 0)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Attached \"${item.name}\".") }
                    .onFailure { e -> reportStatus("Attach failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun onDetach(item: InventoryItem) {
        val targetId = if (PcFindOriginalLogic.isLink(item)) (item.assetId ?: item.id) else item.id
        panelScope.launch {
            val res = effectiveActionsSession.detachItem(targetId)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Detached \"${item.name}\".") }
                    .onFailure { e -> reportStatus("Detach failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun onRez(item: InventoryItem) {
        panelScope.launch {
            val res = effectiveActionsSession.rezItem(item)
            SwingUtilities.invokeLater {
                res.onSuccess { reportStatus("Rezzed \"${item.name}\".") }
                    .onFailure { e -> reportStatus("Could not rez \"${item.name}\": ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun onNewNotecard() {
        val folderId = selectedFolderId ?: currentState.rootId
        if (folderId == null) {
            reportStatus("Pick a personal folder first.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, folderId)) {
            reportStatus("Library folders are read-only.")
            return
        }
        openNotecardDialog(PcNotecardEditMode.Create(folderId))
    }

    /**
     * Resolve a link item via [PcFindOriginalLogic.resolveFindOriginal], switch
     * to the appropriate tab, expand the target folder path, and highlight the
     * original item (also invoked from [PcOutfitsPanel]).
     */
    fun findOriginalAndNavigate(item: InventoryItem) {
        when (val res = PcFindOriginalLogic.resolveFindOriginal(currentState, item)) {
            is PcFindOriginalResult.FoundItem -> {
                navigateToItem(res.targetItem.parentId, res.targetItem.id)
                reportStatus("Found original: \"${res.targetItem.name}\".")
            }
            is PcFindOriginalResult.FoundFolder -> {
                navigateToFolder(res.targetFolder.id)
                reportStatus("Found original folder: \"${res.targetFolder.name}\".")
            }
            is PcFindOriginalResult.BrokenLink -> reportStatus(res.reason)
            is PcFindOriginalResult.NotALink -> {
                navigateToItem(item.parentId, item.id)
                reportStatus("Selected \"${item.name}\".")
            }
        }
    }

    /** Expand ancestor path, select [folderId], and highlight [itemId] if present. */
    fun navigateToItem(folderId: Uuid, itemId: Uuid) {
        navigateToFolder(folderId)
        for (i in 0 until itemModel.size()) {
            if (itemModel.getElementAt(i).id == itemId) {
                itemList.selectedIndex = i
                itemList.ensureIndexIsVisible(i)
                break
            }
        }
        updateDetailLabel()
        updateButtons()
    }

    /** Switch to ALL (or LIBRARY if inside Library), expand ancestor path, and select [folderId]. */
    fun navigateToFolder(folderId: Uuid) {
        val targetTab = if (PcLibraryLogic.isLibraryFolder(currentState, folderId)) {
            PcInventoryFilterTab.LIBRARY
        } else {
            PcInventoryFilterTab.ALL
        }
        if (filterTab != targetTab) {
            filterTab = targetTab
            tabButtons[targetTab]?.isSelected = true
        }
        if (filterField.text.isNotEmpty()) {
            filterField.text = ""
        }
        selectedFolderId = folderId
        rebuildTree()
        val root = treeModel.root as? DefaultMutableTreeNode ?: return
        val pathIds = PcFindOriginalLogic.folderAncestorPath(currentState.folders, folderId)
        var cur = root
        for (id in pathIds) {
            var matched: DefaultMutableTreeNode? = null
            for (i in 0 until cur.childCount) {
                val child = cur.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                val entry = child.userObject as? FolderTreeEntry
                if (entry?.folder?.id == id) {
                    matched = child
                    break
                }
            }
            if (matched != null) {
                val tp = treePathFor(matched)
                folderTree.expandPath(tp)
                cur = matched
            }
        }
        if (cur !== root) {
            val tp = treePathFor(cur)
            folderTree.selectionPath = tp
            folderTree.scrollPathToVisible(tp)
        }
        refreshItemList()
        updateButtons()
    }

    /** Mirror cycle 342: Android's InventoryUnpackStatusBanner as a Swing strip. */
    private fun updateUnpackBanner(state: PcUnpackProgressState) {
        when (state) {
            is PcUnpackProgressState.Idle -> {
                unpackBannerLabel.text = " "
                unpackBanner.isVisible = false
            }
            is PcUnpackProgressState.Working -> {
                unpackBannerLabel.text = "Unpacking ${state.itemName} — ${state.stepLabel}"
                unpackDismissButton.isVisible = false
                unpackBanner.isVisible = true
            }
            is PcUnpackProgressState.Done -> {
                unpackBannerLabel.text = "Unpacked ${state.itemName} — ${state.summary}"
                unpackDismissButton.isVisible = true
                unpackBanner.isVisible = true
            }
            is PcUnpackProgressState.Error -> {
                unpackBannerLabel.text = "Could not unpack ${state.itemName} — ${state.reason}"
                unpackDismissButton.isVisible = true
                unpackBanner.isVisible = true
            }
        }
    }

    /** Mirror cycle 342: the action sheet's "Unpack Box (Rez & Copy Contents)". */
    private fun onUnpackBox() {
        val item = itemList.selectedValue
        if (item == null) {
            reportStatus("Pick a boxed object to unpack.")
            return
        }
        if (!PcInventoryActionLogic.isUnpackable(item)) {
            reportStatus("Only boxed objects (asset type 6) can be unpacked.")
            return
        }
        unpackHost.unpackBoxItem(item)
    }

    /** Mirror cycle 342: double-click on a texture opens the J2K preview dialog. */
    private fun openTexturePreview(item: InventoryItem) {
        if (item.assetId == null) {
            reportStatus("This texture item has no asset UUID.")
            return
        }
        val fetcher = textureFetcher
        if (fetcher == null) {
            reportStatus("No texture fetcher is wired in this build (no Http passed to the inventory panel).")
            return
        }
        PcTexturePreviewDialog(SwingUtilities.getWindowAncestor(this), fetcher, item).isVisible = true
    }

    private fun triggerFetch(folderId: Uuid, automatic: Boolean) {
        if (session.state.value != ConnectionState.CONNECTED) {
            if (!automatic) reportStatus("Not connected.")
            return
        }
        if (!inFlightFetches.add(folderId)) return
        updateDetailLabel()
        panelScope.launch {
            try {
                session.fetchInventoryFolder(folderId)
                SwingUtilities.invokeLater {
                    inFlightFetches.remove(folderId)
                    updateDetailLabel()
                    if (!automatic) reportStatus("Folder fetched.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("inventory fetch failed", e)
                SwingUtilities.invokeLater {
                    inFlightFetches.remove(folderId)
                    updateDetailLabel()
                    reportStatus("Could not fetch folder: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun runInventoryAction(actionName: String, doneStatus: String, block: suspend () -> Unit) {
        panelScope.launch {
            try {
                block()
                SwingUtilities.invokeLater { reportStatus(doneStatus) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("inventory $actionName failed", e)
                SwingUtilities.invokeLater {
                    reportStatus("Could not $actionName: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onNewFolder() {
        val parentId = selectedFolderId ?: currentState.rootId
        if (parentId == null) {
            reportStatus("Pick a parent folder first.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, parentId)) {
            reportStatus("Library folders are read-only.")
            return
        }
        val parentName = currentState.folders[parentId]?.name?.ifBlank { parentId.toString() } ?: "Inventory"
        val name = JOptionPane.showInputDialog(
            this,
            "New folder name inside \"$parentName\":",
            "New folder",
            JOptionPane.PLAIN_MESSAGE,
        )?.trim()
        if (name.isNullOrEmpty()) return
        runInventoryAction("create folder", "Created folder \"$name\".") {
            session.createInventoryFolder(parentId, name)
        }
    }

    private fun onRename() {
        val item = itemList.selectedValue
        if (item != null) {
            if (PcLibraryLogic.isLibraryItem(currentState, item)) {
                reportStatus("Library items are read-only.")
                return
            }
            val newName = JOptionPane.showInputDialog(
                this,
                "Rename item \"${item.name}\" to:",
                item.name,
            )?.trim()
            if (newName.isNullOrEmpty() || newName == item.name) return
            runInventoryAction("rename item", "Renamed item to \"$newName\".") {
                session.renameInventoryItem(item.id, newName)
            }
            return
        }
        val folderId = selectedFolderId
        val folder = folderId?.let { currentState.folders[it] }
        if (folder == null) {
            reportStatus("Pick a folder or item to rename.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, folder.id)) {
            reportStatus("Library folders are read-only.")
            return
        }
        val newName = JOptionPane.showInputDialog(
            this,
            "Rename folder \"${folder.name}\" to:",
            folder.name,
        )?.trim()
        if (newName.isNullOrEmpty() || newName == folder.name) return
        runInventoryAction("rename folder", "Renamed folder to \"$newName\".") {
            session.renameInventoryFolder(folder.id, newName)
        }
    }

    private fun pickDestinationFolder(title: String, prompt: String, excludeFolderId: Uuid? = null): FolderChoice? {
        val allChoices = flattenFolderChoices(baseTree())
        val choices = if (excludeFolderId != null) {
            allChoices.filterNot { isFolderDescendantOrSelf(currentState.folders, excludeFolderId, it.id) }
        } else {
            allChoices
        }
        if (choices.isEmpty()) {
            reportStatus("No valid destination folder available.")
            return null
        }
        return JOptionPane.showInputDialog(
            this,
            prompt,
            title,
            JOptionPane.PLAIN_MESSAGE,
            null,
            choices.toTypedArray(),
            choices.first(),
        ) as? FolderChoice
    }

    private fun onMove() {
        val item = itemList.selectedValue
        if (item != null) {
            if (PcLibraryLogic.isLibraryItem(currentState, item)) {
                reportStatus("Library items are read-only — use Copy item instead.")
                return
            }
            val dest = pickDestinationFolder("Move item", "Move \"${item.name}\" into:") ?: return
            if (dest.id == item.parentId) {
                reportStatus("\"${item.name}\" is already in that folder.")
                return
            }
            runInventoryAction("move item", "Moved \"${item.name}\" to ${dest.path}.") {
                session.moveInventoryItem(item.id, dest.id)
            }
            return
        }
        val folderId = selectedFolderId
        val folder = folderId?.let { currentState.folders[it] }
        if (folder == null) {
            reportStatus("Pick a folder or item to move.")
            return
        }
        if (folder.id == currentState.rootId) {
            reportStatus("Cannot move the root inventory folder.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, folder.id)) {
            reportStatus("Library folders are read-only.")
            return
        }
        val dest = pickDestinationFolder(
            "Move folder",
            "Move folder \"${folder.name}\" into:",
            excludeFolderId = folder.id,
        ) ?: return
        if (dest.id == folder.parentId) {
            reportStatus("\"${folder.name}\" is already in that folder.")
            return
        }
        runInventoryAction("move folder", "Moved folder \"${folder.name}\" to ${dest.path}.") {
            session.moveInventoryFolder(folder.id, dest.id)
        }
    }

    private fun onCopyItem() {
        val item = itemList.selectedValue
        if (item == null) {
            reportStatus("Pick an item to copy.")
            return
        }
        val dest = pickDestinationFolder("Copy item", "Copy \"${item.name}\" into:") ?: return
        runInventoryAction("copy item", "Copied \"${item.name}\" to ${dest.path}.") {
            session.copyInventoryItem(item.id, dest.id)
        }
    }

    private fun onDelete() {
        val item = itemList.selectedValue
        if (item != null) {
            if (PcLibraryLogic.isLibraryItem(currentState, item)) {
                reportStatus("Library items are read-only.")
                return
            }
            val go = JOptionPane.showConfirmDialog(
                this,
                "Delete item \"${item.name}\"?",
                "Delete item",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE,
            )
            if (go != JOptionPane.OK_OPTION) return
            runInventoryAction("delete item", "Deleted item \"${item.name}\".") {
                session.deleteInventoryItem(item.id)
            }
            return
        }
        val folderId = selectedFolderId
        val folder = folderId?.let { currentState.folders[it] }
        if (folder == null) {
            reportStatus("Pick a folder or item to delete.")
            return
        }
        if (folder.id == currentState.rootId) {
            reportStatus("Cannot delete the root inventory folder.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, folder.id)) {
            reportStatus("Library folders are read-only.")
            return
        }
        val go = JOptionPane.showConfirmDialog(
            this,
            "Delete folder \"${folder.name}\" and its contents?",
            "Delete folder",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (go != JOptionPane.OK_OPTION) return
        runInventoryAction("delete folder", "Deleted folder \"${folder.name}\".") {
            session.deleteInventoryFolder(folder.id)
        }
    }

    private fun reportStatus(message: String) {
        statusLabel.text = message
        onStatus(message)
    }

    /** Cancel background coroutines and timers when the session window closes or logs out. */
    fun stop() {
        stopped = true
        filterDebounceTimer.stop()
        stateCoalesceTimer.stop()
        panelScope.cancel()
    }
}
