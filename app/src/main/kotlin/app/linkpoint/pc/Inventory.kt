package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.event.ActionEvent
import java.awt.event.HierarchyEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.AbstractAction
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.DropMode
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.TransferHandler
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeCellRenderer
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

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
    WORN("Worn"),
    RECENT("Recent"),
    FAVOURITES("★ Favourites"),
    TEXTURES("Textures"),
    OBJECTS("Objects"),
    WEARABLES("Wearables"),
    MEDIA("Sound & Anim"),
    SCRIPTS("Scripts"),
    OTHER("Other"),
}

private val KNOWN_TAB_ASSET_TYPES: Set<Int> = setOf(0, 57, 6, 49, 5, 13, 1, 20, 21, 10)

/** True when [item] belongs to [tab]'s family (ALL/LIBRARY/WORN/RECENT/FAVOURITES handled by [filterInventoryTreeByTab]). */
fun inventoryItemMatchesTab(item: InventoryItem, tab: PcInventoryFilterTab): Boolean = when (tab) {
    PcInventoryFilterTab.ALL,
    PcInventoryFilterTab.LIBRARY,
    PcInventoryFilterTab.WORN,
    PcInventoryFilterTab.RECENT,
    PcInventoryFilterTab.FAVOURITES, -> true
    PcInventoryFilterTab.TEXTURES -> item.assetType == 0 || item.assetType == 57
    PcInventoryFilterTab.OBJECTS -> item.assetType == 6 || item.assetType == 49
    PcInventoryFilterTab.WEARABLES -> item.assetType == 5 || item.assetType == 13
    PcInventoryFilterTab.MEDIA -> item.assetType == 1 || item.assetType == 20 || item.assetType == 21
    PcInventoryFilterTab.SCRIPTS -> item.assetType == 10
    PcInventoryFilterTab.OTHER -> item.assetType !in KNOWN_TAB_ASSET_TYPES
}

/**
 * Keep only items matching [tab] (and, for FAVOURITES/WORN/RECENT, only IDs in
 * the corresponding set; for LIBRARY, only the Library subtree); folders survive
 * only on a kept item's path.
 */
fun filterInventoryTreeByTab(
    roots: List<InventoryTreeNode>,
    tab: PcInventoryFilterTab,
    favouriteIds: Set<Uuid>,
    wornItemIds: Set<Uuid> = emptySet(),
    recentItemIds: Set<Uuid> = emptySet(),
): List<InventoryTreeNode> {
    if (tab == PcInventoryFilterTab.ALL) return roots
    if (tab == PcInventoryFilterTab.LIBRARY) {
        return roots.filter { PcLibraryLogic.isLibraryRootNode(it) }
    }
    fun keep(item: InventoryItem): Boolean = when (tab) {
        PcInventoryFilterTab.FAVOURITES -> item.id in favouriteIds
        PcInventoryFilterTab.WORN -> item.id in wornItemIds
        PcInventoryFilterTab.RECENT -> item.id in recentItemIds
        else -> inventoryItemMatchesTab(item, tab)
    }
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
 * `filterInventoryTreeByTab(filterInventoryTree(roots, query), tab, favouriteIds, wornItemIds, recentItemIds)`
 * while allocating at most one filtered tree and fast-pathing blank queries on [PcInventoryFilterTab.ALL].
 */
fun filterInventoryTree(
    roots: List<InventoryTreeNode>,
    query: String,
    tab: PcInventoryFilterTab,
    favouriteIds: Set<Uuid>,
    wornItemIds: Set<Uuid> = emptySet(),
    recentItemIds: Set<Uuid> = emptySet(),
): List<InventoryTreeNode> {
    val needle = query.trim()
    if (needle.isEmpty() && tab == PcInventoryFilterTab.ALL) return roots
    if (needle.isEmpty()) return filterInventoryTreeByTab(roots, tab, favouriteIds, wornItemIds, recentItemIds)
    if (tab == PcInventoryFilterTab.ALL) return filterInventoryTree(roots, needle)
    if (tab == PcInventoryFilterTab.LIBRARY) {
        return filterInventoryTree(roots.filter { PcLibraryLogic.isLibraryRootNode(it) }, needle)
    }
    fun keepTab(item: InventoryItem): Boolean = when (tab) {
        PcInventoryFilterTab.FAVOURITES -> item.id in favouriteIds
        PcInventoryFilterTab.WORN -> item.id in wornItemIds
        PcInventoryFilterTab.RECENT -> item.id in recentItemIds
        else -> inventoryItemMatchesTab(item, tab)
    }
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
 * Session-scoped index of recently acquired or created inventory items.
 * Tracks items newly observed across [InventoryState] updates after the initial
 * snapshot as well as items whose [InventoryItem.creationDate] falls within
 * [recentWindowSec] (default 24 hours).
 */
class PcRecentInventoryIndex(
    private val recentWindowSec: Long = 24L * 60L * 60L,
) {
    private val seenIds = HashSet<Uuid>()
    private val recent = LinkedHashSet<Uuid>()
    private var initialized = false

    fun observe(state: InventoryState, nowEpochSec: Long = System.currentTimeMillis() / 1000L) {
        val allItems = state.items.values.flatten()
        if (allItems.isEmpty()) return
        if (!initialized) {
            for (item in allItems) {
                seenIds += item.id
                if (item.creationDate > 0 && nowEpochSec - item.creationDate.toLong() <= recentWindowSec) {
                    recent += item.id
                }
            }
            initialized = true
            return
        }
        for (item in allItems) {
            val isNew = seenIds.add(item.id)
            if (isNew || (item.creationDate > 0 && nowEpochSec - item.creationDate.toLong() <= recentWindowSec)) {
                recent += item.id
            }
        }
    }

    fun markRecent(itemId: Uuid) {
        seenIds += itemId
        recent += itemId
    }

    fun recentIds(): Set<Uuid> = recent.toSet()
}

const val FOLDER_TYPE_LOST_AND_FOUND = 16
const val FOLDER_TYPE_CURRENT_OUTFIT = 46

/** True when [folder] is a protected system root folder that must not be deleted or moved. */
fun isProtectedSystemFolder(folder: InventoryFolder, rootId: Uuid?): Boolean {
    if (rootId != null && folder.id == rootId) return true
    if (folder.typeDefault in setOf(FOLDER_TYPE_TRASH, FOLDER_TYPE_MY_OUTFITS, FOLDER_TYPE_CURRENT_OUTFIT, FOLDER_TYPE_LOST_AND_FOUND)) {
        return true
    }
    return folder.name.equals("Inventory", ignoreCase = true) ||
        folder.name.equals("My Inventory", ignoreCase = true) ||
        folder.name.equals("Trash", ignoreCase = true) ||
        folder.name.equals("My Outfits", ignoreCase = true) ||
        folder.name.equals("Current Outfit", ignoreCase = true)
}

/** Find the system `Trash` folder (`typeDefault == 14`, or named `"Trash"`). */
fun findTrashFolder(state: InventoryState): InventoryFolder? =
    state.folders.values.firstOrNull { it.typeDefault == FOLDER_TYPE_TRASH }
        ?: state.folders.values.firstOrNull { it.name.equals("Trash", ignoreCase = true) }

/** True when [parentId] is the Trash folder itself or lies inside Trash. */
fun isInsideTrash(folders: Map<Uuid, InventoryFolder>, parentId: Uuid?, trashId: Uuid?): Boolean =
    trashId != null && parentId != null && isFolderDescendantOrSelf(folders, trashId, parentId)

/** Session tracker remembering original parent folders for items/folders moved to Trash. */
class PcTrashTracker {
    private val itemOrigins = HashMap<Uuid, Uuid>()
    private val folderOrigins = HashMap<Uuid, Uuid>()

    fun recordItemOrigin(itemId: Uuid, previousParentId: Uuid) {
        itemOrigins[itemId] = previousParentId
    }

    fun recordFolderOrigin(folderId: Uuid, previousParentId: Uuid) {
        folderOrigins[folderId] = previousParentId
    }

    fun peekItemOrigin(itemId: Uuid): Uuid? = itemOrigins[itemId]
    fun peekFolderOrigin(folderId: Uuid): Uuid? = folderOrigins[folderId]

    fun consumeItemOrigin(itemId: Uuid): Uuid? = itemOrigins.remove(itemId)
    fun consumeFolderOrigin(folderId: Uuid): Uuid? = folderOrigins.remove(folderId)
}

/** Drag-and-drop payload carrying selected inventory item and/or folder IDs. */
data class PcInventoryDragPayload(
    val itemIds: List<Uuid> = emptyList(),
    val folderIds: List<Uuid> = emptyList(),
) {
    val isEmpty: Boolean get() = itemIds.isEmpty() && folderIds.isEmpty()
}

/**
 * Pure validation for dropping [payload] onto [targetFolderId]:
 * rejects empty payloads, missing target folders, protected system folders,
 * and dropping any folder onto itself or a descendant via [isFolderDescendantOrSelf].
 */
fun canDropInventoryPayload(
    state: InventoryState,
    payload: PcInventoryDragPayload,
    targetFolderId: Uuid,
): Boolean {
    if (payload.isEmpty || targetFolderId !in state.folders) return false
    for (folderId in payload.folderIds) {
        val folder = state.folders[folderId] ?: return false
        if (isProtectedSystemFolder(folder, state.rootId)) return false
        if (isFolderDescendantOrSelf(state.folders, folderId, targetFolderId)) return false
    }
    return true
}

private val INVENTORY_DRAG_FLAVOR = DataFlavor(
    PcInventoryDragPayload::class.java,
    "Linkpoint Inventory Selection",
)

private class InventoryPayloadTransferable(
    private val payload: PcInventoryDragPayload,
    private val rezPayload: PcViewportRezDragPayload? = null,
) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> =
        if (rezPayload != null) {
            arrayOf(INVENTORY_DRAG_FLAVOR, PcViewportRezDragPayload.FLAVOR, DataFlavor.stringFlavor)
        } else {
            arrayOf(INVENTORY_DRAG_FLAVOR)
        }

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean =
        flavor == INVENTORY_DRAG_FLAVOR ||
            (rezPayload != null && (flavor == PcViewportRezDragPayload.FLAVOR || flavor == DataFlavor.stringFlavor))

    override fun getTransferData(flavor: DataFlavor): Any = when {
        flavor == INVENTORY_DRAG_FLAVOR -> payload
        rezPayload != null && flavor == PcViewportRezDragPayload.FLAVOR -> rezPayload
        rezPayload != null && flavor == DataFlavor.stringFlavor -> rezPayload.encode()
        else -> throw UnsupportedFlavorException(flavor)
    }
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
    private val sessionId: Uuid? = null,
    private val seedCapability: String? = null,
    private val soundPreviewController: PcSoundPreviewController? = null,
    private val actionsSession: PcInventoryActionsSession? = null,
    private val shareSession: PcShareSession? = null,
    private val onStatus: (String) -> Unit = {},
    private val aisSession: PcInventoryAisSession? = null,
    private val uploadSession: PcAssetUploadSession = UnavailablePcAssetUploadSession,
    private val thumbnailCache: PcOutfitThumbnailCache = PcOutfitThumbnailCache(),
    private val viewportSnapshotProvider: () -> BufferedImage? = { null },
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
    private val copyButton = JButton(PcStrings.desktop("Copy"))
    private val pasteButton = JButton(PcStrings.desktop("Paste"))
    private val pasteAsLinkButton = JButton(PcStrings.desktop("Paste as Link"))
    private val linkManagerButton = JButton(PcStrings.desktop("Link Manager…"))
    private val changeThumbnailButton = JButton(PcStrings.desktop("Change Thumbnail…"))
    private val deleteButton = JButton(PcStrings.shell("settings_outfits_appearance_delete_2"))
    private val restoreButton = JButton(PcStrings.desktop("Restore"))
    private val emptyTrashButton = JButton(PcStrings.desktop("Empty Trash"))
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
    private val effectiveAisSession: PcInventoryAisSession =
        aisSession ?: PcInventoryAisSessionAdapter(session, http, thumbnailCache)
    private val clipboard = PcInventoryClipboard()
    private val tabButtons = LinkedHashMap<PcInventoryFilterTab, javax.swing.JToggleButton>()

    // Quick Unpacker + shopping tools: the unpack banner + Unpack Box button,
    // wired to PcUnpackProtocol over the session's active circuit.
    private val unpackHost = PcUnpackHost(
        panelScope,
        PcUnpackSessionAdapter(session, { sessionId }, panelScope),
    )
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
    private val recentIndex = PcRecentInventoryIndex()
    private val trashTracker = PcTrashTracker()
    private var wornItemIds: Set<Uuid> = emptySet()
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
        folderTree.selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        folderTree.dragEnabled = true
        folderTree.dropMode = DropMode.ON
        folderTree.transferHandler = createFolderTreeTransferHandler()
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
            private fun maybeShowFolderPopup(e: MouseEvent) {
                if (!e.isPopupTrigger) return
                val rowPath = folderTree.getPathForLocation(e.x, e.y)
                if (rowPath != null) {
                    folderTree.selectionPath = rowPath
                }
                val folder = selectedTreeFolder() ?: return
                showFolderContextMenu(folder, e.component, e.x, e.y)
            }

            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) {
                    maybeShowFolderPopup(e)
                    return
                }
                if (itemList.selectedIndex >= 0) {
                    itemList.clearSelection()
                    updateButtons()
                }
            }

            override fun mouseReleased(e: MouseEvent) = maybeShowFolderPopup(e)
        })

        itemList.selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        itemList.dragEnabled = true
        itemList.transferHandler = createItemListTransferHandler()
        itemList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryItem)?.let {
                    val wornPrefix = if (it.id in wornItemIds) "[Worn] " else ""
                    val favPrefix = if (it.id in favouriteIds) "★ " else ""
                    text = favPrefix + wornPrefix + inventoryItemLine(it)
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
        // Double-click, Enter, and Open share PcInventoryActionLogic.primaryTapDecision:
        // texture preview, notecard editor, confirmed landmark teleport, and
        // wearable/attachment wear-or-detach toggle or media preview.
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
        bindClipboardShortcuts(itemList)
        bindClipboardShortcuts(folderTree)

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
        actions.add(copyButton)
        actions.add(pasteButton)
        actions.add(pasteAsLinkButton)
        actions.add(linkManagerButton)
        actions.add(changeThumbnailButton)
        actions.add(deleteButton)
        actions.add(restoreButton)
        actions.add(emptyTrashButton)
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
        copyButton.addActionListener { onClipboardCopy() }
        pasteButton.addActionListener { onClipboardPaste() }
        pasteAsLinkButton.addActionListener { onClipboardPasteAsLink() }
        linkManagerButton.addActionListener { openLinkManagerDialog() }
        changeThumbnailButton.addActionListener { openChangeThumbnailDialog() }
        deleteButton.addActionListener { onDelete() }
        restoreButton.addActionListener { onRestore() }
        emptyTrashButton.addActionListener { onEmptyTrash() }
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
            val items = itemList.selectedValuesList
            if (items.isEmpty()) {
                reportStatus("Pick an item to favourite.")
            } else {
                for (item in items) {
                    favouriteIds = PcInventoryFavourites.toggle(favouriteIds, item.id)
                }
                PcInventoryFavourites.save(favouriteIds)
                reportStatus(
                    if (items.size == 1) {
                        val item = items.first()
                        if (item.id in favouriteIds) "Favourited ${item.name}." else "Removed ${item.name} from favourites."
                    } else {
                        "Toggled favourites for ${items.size} items."
                    },
                )
                if (filterTab == PcInventoryFilterTab.FAVOURITES) rebuildTree() else refreshItemList()
            }
        }
    }

    private fun collectInventory() {
        refreshWornIds()
        panelScope.launch {
            session.inventory.collect { state ->
                SwingUtilities.invokeLater { applyState(state) }
            }
        }
        panelScope.launch {
            session.ownAppearance.wearables.collect {
                SwingUtilities.invokeLater {
                    refreshWornIds()
                    if (filterTab == PcInventoryFilterTab.WORN) rebuildTree() else itemList.repaint()
                }
            }
        }
        panelScope.launch {
            session.attachments.attachments.collect {
                SwingUtilities.invokeLater {
                    refreshWornIds()
                    if (filterTab == PcInventoryFilterTab.WORN) rebuildTree() else itemList.repaint()
                }
            }
        }
    }

    private fun refreshWornIds() {
        val self = session.selfId
        val atts = if (self != null) session.attachments.attachmentsFor(self).values else emptyList()
        wornItemIds = collectWornItemIds(session.ownAppearance.wearables.value, atts)
    }

    private fun applyState(state: InventoryState) {
        if (stopped) return
        currentState = state
        recentIndex.observe(state)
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

    private fun selectedTreeFolders(): List<InventoryFolder> =
        folderTree.selectionPaths.orEmpty().mapNotNull { path ->
            val node = path.lastPathComponent as? DefaultMutableTreeNode
            (node?.userObject as? FolderTreeEntry)?.folder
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
        val filteredRoots = filterInventoryTree(
            baseTree(),
            query,
            filterTab,
            favouriteIds,
            wornItemIds = wornItemIds,
            recentItemIds = recentIndex.recentIds(),
        )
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
        val selectedItems = itemList.selectedValuesList
        if (selectedItems.size > 1) {
            detailLabel.text = "${selectedItems.size} items selected."
            return
        }
        val item = selectedItems.firstOrNull()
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
        val selectedFolders = selectedTreeFolders()
        val selectedItems = itemList.selectedValuesList
        val item = selectedItems.firstOrNull()
        val trashId = findTrashFolder(currentState)?.id
        val anyProtectedFolder = selectedFolders.any { isProtectedSystemFolder(it, currentState.rootId) }
        val inLibrary = filterTab == PcInventoryFilterTab.LIBRARY ||
            PcLibraryLogic.isLibraryFolder(currentState, folderId) ||
            selectedFolders.any { PcLibraryLogic.isLibraryFolder(currentState, it.id) } ||
            selectedItems.any { PcLibraryLogic.isLibraryItem(currentState, it) }
        val inTrashSelection = !inLibrary && when {
            selectedItems.isNotEmpty() -> selectedItems.all { isInsideTrash(currentState.folders, it.parentId, trashId) }
            selectedFolders.isNotEmpty() -> selectedFolders.all {
                it.id != trashId && isInsideTrash(currentState.folders, it.parentId, trashId)
            }
            else -> false
        }

        openButton.isEnabled = item != null
        fetchFolderButton.isEnabled = folderId != null || currentState.rootId != null
        newFolderButton.isEnabled = !inLibrary && (folderId != null || currentState.rootId != null)
        newNotecardButton.isEnabled = !inLibrary && (folderId != null || currentState.rootId != null)
        val clipProjection = clipboard.project(currentState, folderId)
        renameButton.isEnabled = !inLibrary && (selectedItems.size == 1 || (selectedItems.isEmpty() && folderId != null))
        moveButton.isEnabled = !inLibrary && hasFolders && (selectedItems.isNotEmpty() || (selectedFolders.isNotEmpty() && !anyProtectedFolder))
        copyButton.isEnabled = selectedItems.any { PcInventoryClipboardPolicy.canCopyToClipboard(currentState, it) }
        pasteButton.isEnabled = clipProjection.canPasteCopy
        pasteAsLinkButton.isEnabled = clipProjection.canPasteAsLink
        linkManagerButton.isEnabled = hasFolders
        changeThumbnailButton.isEnabled = !inLibrary && (item != null || folderId != null)
        deleteButton.isEnabled = !inLibrary && (selectedItems.isNotEmpty() || (selectedFolders.isNotEmpty() && !anyProtectedFolder))
        restoreButton.isEnabled = inTrashSelection
        emptyTrashButton.isEnabled = trashId != null
        unpackButton.isEnabled = selectedItems.size == 1 && item != null && PcInventoryActionLogic.isUnpackable(item)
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
                if (http != null) openNotecardEditor(item) else openNotecardDialog(PcNotecardEditMode.Edit(item, ""))
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM ->
                confirmLandmarkTeleport(item)
            PcInventoryActionLogic.PcInventoryPrimaryTapDecision.OPEN_ACTION_SHEET -> {
                when (item.assetType) {
                    ASSET_SOUND,
                    PcInventoryActionLogic.ASSET_ANIMATION,
                    PcInventoryActionLogic.ASSET_GESTURE,
                    -> openMediaPreview(item)
                    PcInventoryActionLogic.ASSET_CLOTHING,
                    PcInventoryActionLogic.ASSET_BODY_PART,
                    PcInventoryActionLogic.ASSET_OBJECT,
                    -> onPrimaryWearableOrAttachmentToggle(item)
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
        addMenu(PcStrings.desktop("Share…"), !inLibrary && !PcFindOriginalLogic.isLink(item)) { openShareDialog(item) }
        addMenu(PcStrings.desktop("Find Original"), PcFindOriginalLogic.isLink(item)) { findOriginalAndNavigate(item) }
        menu.addSeparator()
        val clipProjection = clipboard.project(currentState, selectedFolderId ?: item.parentId)
        val selectedForCopy = itemList.selectedValuesList.ifEmpty { listOf(item) }
        addMenu(
            PcStrings.desktop("Copy"),
            selectedForCopy.any { PcInventoryClipboardPolicy.canCopyToClipboard(currentState, it) },
        ) { onClipboardCopy() }
        addMenu(PcStrings.desktop("Paste"), clipProjection.canPasteCopy) { onClipboardPaste() }
        addMenu(PcStrings.desktop("Paste as Link"), clipProjection.canPasteAsLink) { onClipboardPasteAsLink() }
        menu.addSeparator()
        addMenu(PcStrings.desktop("Link Manager…"), true) { openLinkManagerDialog(item) }
        addMenu(PcStrings.desktop("Change Thumbnail…"), !inLibrary) {
            openChangeThumbnailDialogFor(PcThumbnailTarget.Item(item))
        }
        menu.show(invoker, x, y)
    }

    private fun showFolderContextMenu(folder: InventoryFolder, invoker: Component, x: Int, y: Int) {
        val inLibrary = PcLibraryLogic.isLibraryFolder(currentState, folder.id)
        val clipProjection = clipboard.project(currentState, folder.id)
        val menu = JPopupMenu()
        val addMenu = { label: String, enabled: Boolean, action: () -> Unit ->
            val mi = JMenuItem(label)
            mi.isEnabled = enabled
            mi.addActionListener { action() }
            menu.add(mi)
        }
        addMenu(PcStrings.desktop("Paste"), clipProjection.canPasteCopy) { onClipboardPaste(folder.id) }
        addMenu(PcStrings.desktop("Paste as Link"), clipProjection.canPasteAsLink) { onClipboardPasteAsLink(folder.id) }
        menu.addSeparator()
        addMenu(PcStrings.desktop("Link Manager…"), true) { openLinkManagerDialog(null) }
        addMenu(PcStrings.desktop("Change Thumbnail…"), !inLibrary) {
            openChangeThumbnailDialogFor(PcThumbnailTarget.Folder(folder.id, folder.name.ifBlank { folder.id.toString() }))
        }
        menu.show(invoker, x, y)
    }

    private fun bindClipboardShortcuts(component: JComponent) {
        val mask = runCatching { Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx }
            .getOrDefault(InputEvent.CTRL_DOWN_MASK)
        component.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, mask), "inventory-clipboard-copy")
        component.actionMap.put("inventory-clipboard-copy", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = onClipboardCopy()
        })
        component.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_V, mask), "inventory-clipboard-paste")
        component.actionMap.put("inventory-clipboard-paste", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = onClipboardPaste()
        })
        component.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_V, mask or InputEvent.SHIFT_DOWN_MASK),
            "inventory-clipboard-paste-link",
        )
        component.actionMap.put("inventory-clipboard-paste-link", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = onClipboardPasteAsLink()
        })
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
        val client = http
        if (client == null) {
            openNotecardDialog(PcNotecardEditMode.Create(folderId))
            return
        }
        val dialog = PcNotecardEditorDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            mode = PcNotecardEditMode.Create(folderId),
            scope = panelScope,
            loadText = null,
            onSave = { title, body ->
                val capUrl = PcNotecardService.resolveUpdateNotecardCap(
                    client,
                    session.capabilities.value,
                    seedCapability,
                ) ?: error("Region did not grant UpdateNotecardAgentInventory capability.")
                val beforeIds = session.inventory.value.items[folderId].orEmpty().map { it.id }.toSet()
                session.createInventoryItem(
                    folderId = folderId,
                    assetType = PcInventoryActionLogic.ASSET_NOTECARD,
                    invType = PcInventoryActionLogic.ASSET_NOTECARD,
                    name = title,
                    description = "",
                )
                session.fetchInventoryFolder(folderId)
                val created = session.inventory.value.items[folderId].orEmpty()
                    .firstOrNull { it.id !in beforeIds && it.name == title }
                    ?: error("Created notecard \"$title\" was not returned by folder refresh.")
                recentIndex.markRecent(created.id)
                PcNotecardService.saveNotecardText(client, capUrl, created.id, body)
                SwingUtilities.invokeLater { reportStatus("Created and saved notecard \"$title\".") }
            },
        )
        dialog.isVisible = true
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

    /** Double-click on a texture opens the J2K preview dialog. */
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

    /** Double-click on a notecard opens [PcNotecardEditorDialog] backed by ViewerAsset + UpdateNotecardAgentInventory. */
    private fun openNotecardEditor(item: InventoryItem) {
        val client = http
        if (client == null) {
            reportStatus("No HTTP client is wired for notecard reading/saving.")
            return
        }
        val assetId = item.assetId
        val loader: (suspend () -> String)? = if (assetId != null) {
            {
                val capUrl = session.capabilities.value[PcNotecardService.CAP_VIEWER_ASSET]
                    ?: error("Region did not grant ViewerAsset capability.")
                PcNotecardService.fetchNotecardText(client, capUrl, assetId)
            }
        } else {
            null
        }
        val dialog = PcNotecardEditorDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            mode = PcNotecardEditMode.Edit(item, ""),
            scope = panelScope,
            loadText = loader,
            onSave = { _, body ->
                val capUrl = PcNotecardService.resolveUpdateNotecardCap(
                    client,
                    session.capabilities.value,
                    seedCapability,
                ) ?: error("Region did not grant UpdateNotecardAgentInventory capability.")
                PcNotecardService.saveNotecardText(client, capUrl, item.id, body)
                SwingUtilities.invokeLater { reportStatus("Saved notecard \"${item.name}\".") }
            },
        )
        dialog.isVisible = true
    }

    /** Double-click on a wearable or attachment toggles wearing/detaching it. */
    private fun onPrimaryWearableOrAttachmentToggle(item: InventoryItem) {
        if (item.assetType !in setOf(
                PcInventoryActionLogic.ASSET_CLOTHING,
                PcInventoryActionLogic.ASSET_BODY_PART,
                PcInventoryActionLogic.ASSET_OBJECT,
            )
        ) {
            return
        }
        if (session.state.value != ConnectionState.CONNECTED) {
            reportStatus("Not connected.")
            return
        }
        val currentlyWorn = session.isInventoryItemWorn(item)
        panelScope.launch {
            try {
                val msg = if (currentlyWorn) {
                    session.detachInventoryItem(item)
                } else {
                    session.wearInventoryItem(item)
                }
                SwingUtilities.invokeLater {
                    refreshWornIds()
                    if (filterTab == PcInventoryFilterTab.WORN) rebuildTree() else itemList.repaint()
                    reportStatus(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("wear/detach toggle failed", e)
                SwingUtilities.invokeLater {
                    reportStatus("Could not update worn item: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun createItemListTransferHandler(): TransferHandler = object : TransferHandler() {
        override fun getSourceActions(c: JComponent): Int = COPY_OR_MOVE

        override fun createTransferable(c: JComponent): Transferable? {
            val selected = itemList.selectedValuesList
            if (selected.isEmpty()) return null
            val ids = selected.map { it.id }
            val rezPayload = selected.firstOrNull()?.let(PcViewportRezDragPayload::fromItem)
            return InventoryPayloadTransferable(PcInventoryDragPayload(itemIds = ids), rezPayload)
        }
    }

    private fun createFolderTreeTransferHandler(): TransferHandler = object : TransferHandler() {
        override fun getSourceActions(c: JComponent): Int = MOVE

        override fun createTransferable(c: JComponent): Transferable? {
            val movable = selectedTreeFolders()
                .filterNot { isProtectedSystemFolder(it, currentState.rootId) }
                .map { it.id }
            if (movable.isEmpty()) return null
            return InventoryPayloadTransferable(PcInventoryDragPayload(folderIds = movable))
        }

        override fun canImport(support: TransferSupport): Boolean {
            if (!support.isDrop || !support.isDataFlavorSupported(INVENTORY_DRAG_FLAVOR)) return false
            val targetId = dropTargetFolderId(support) ?: return false
            val payload = runCatching {
                support.transferable.getTransferData(INVENTORY_DRAG_FLAVOR) as? PcInventoryDragPayload
            }.getOrNull() ?: return false
            return canDropInventoryPayload(currentState, payload, targetId)
        }

        override fun importData(support: TransferSupport): Boolean {
            if (!canImport(support)) return false
            val targetId = dropTargetFolderId(support) ?: return false
            val payload = runCatching {
                support.transferable.getTransferData(INVENTORY_DRAG_FLAVOR) as? PcInventoryDragPayload
            }.getOrNull() ?: return false
            if (!canDropInventoryPayload(currentState, payload, targetId)) {
                reportStatus("Cannot drop a folder into itself, a descendant, or move a system folder.")
                return false
            }
            val targetName = currentState.folders[targetId]?.name?.ifBlank { targetId.toString() } ?: targetId.toString()
            val total = payload.itemIds.size + payload.folderIds.size
            runInventoryAction("move selection", "Moved $total entry/entries into \"$targetName\".") {
                for (itemId in payload.itemIds) {
                    session.moveInventoryItem(itemId, targetId)
                }
                for (folderId in payload.folderIds) {
                    session.moveInventoryFolder(folderId, targetId)
                }
            }
            return true
        }

        private fun dropTargetFolderId(support: TransferSupport): Uuid? {
            val dl = support.dropLocation as? JTree.DropLocation ?: return null
            val node = dl.path?.lastPathComponent as? DefaultMutableTreeNode ?: return null
            return (node.userObject as? FolderTreeEntry)?.folder?.id
        }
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
        val items = itemList.selectedValuesList
        if (items.isNotEmpty()) {
            if (items.any { PcLibraryLogic.isLibraryItem(currentState, it) }) {
                reportStatus("Library items are read-only — use Copy item instead.")
                return
            }
            val prompt = if (items.size == 1) "Move \"${items.first().name}\" into:" else "Move ${items.size} items into:"
            val dest = pickDestinationFolder("Move item", prompt) ?: return
            val movable = items.filter { it.parentId != dest.id }
            if (movable.isEmpty()) {
                reportStatus("Selection is already in that folder.")
                return
            }
            runInventoryAction("move item", "Moved ${movable.size} item(s) to ${dest.path}.") {
                for (item in movable) {
                    session.moveInventoryItem(item.id, dest.id)
                }
            }
            return
        }
        val folders = selectedTreeFolders()
        if (folders.isEmpty()) {
            reportStatus("Pick a folder or item to move.")
            return
        }
        if (folders.any { isProtectedSystemFolder(it, currentState.rootId) }) {
            reportStatus("Cannot move a protected system folder.")
            return
        }
        if (folders.any { PcLibraryLogic.isLibraryFolder(currentState, it.id) }) {
            reportStatus("Library folders are read-only.")
            return
        }
        val first = folders.first()
        val prompt = if (folders.size == 1) "Move folder \"${first.name}\" into:" else "Move ${folders.size} folders into:"
        val dest = pickDestinationFolder(
            "Move folder",
            prompt,
            excludeFolderId = if (folders.size == 1) first.id else null,
        ) ?: return
        val invalid = folders.any { isFolderDescendantOrSelf(currentState.folders, it.id, dest.id) }
        if (invalid) {
            reportStatus("Cannot move a folder into itself or a descendant.")
            return
        }
        val movable = folders.filter { it.parentId != dest.id }
        if (movable.isEmpty()) {
            reportStatus("Folder selection is already in that folder.")
            return
        }
        runInventoryAction("move folder", "Moved ${movable.size} folder(s) to ${dest.path}.") {
            for (folder in movable) {
                session.moveInventoryFolder(folder.id, dest.id)
            }
        }
    }

    private fun onClipboardCopy() {
        val selected = itemList.selectedValuesList
        if (selected.isEmpty()) {
            reportStatus("Select one or more items to copy.")
            return
        }
        val captured = clipboard.captureSelection(currentState, selected)
        if (captured == 0) {
            reportStatus("No eligible items in selection to copy to clipboard.")
        } else {
            reportStatus("Copied $captured item(s) to session clipboard.")
        }
        updateButtons()
    }

    private fun onClipboardPaste(explicitTargetFolderId: Uuid? = null) {
        val targetFolderId = explicitTargetFolderId ?: selectedFolderId
        val projection = clipboard.project(currentState, targetFolderId)
        if (!projection.canPasteCopy || targetFolderId == null) {
            reportStatus(projection.blockedReason ?: "No copyable items on clipboard.")
            return
        }
        val copyable = PcInventoryClipboardPolicy.pasteCopyEntries(currentState, clipboard.entries)
        val folderName = currentState.folders[targetFolderId]?.name?.ifBlank { targetFolderId.toString() } ?: targetFolderId.toString()
        panelScope.launch {
            val res = effectiveAisSession.copyItemsBatch(copyable.map { it.itemId }, targetFolderId)
            SwingUtilities.invokeLater {
                res.onSuccess { batch ->
                    val suffix = if (batch.failedIds.isNotEmpty()) " (${batch.failedIds.size} failed)" else ""
                    reportStatus("Pasted ${batch.copiedCount} item(s) into \"$folderName\"$suffix.")
                }.onFailure { err ->
                    reportStatus("Paste failed: ${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onClipboardPasteAsLink(explicitTargetFolderId: Uuid? = null) {
        val targetFolderId = explicitTargetFolderId ?: selectedFolderId
        val projection = clipboard.project(currentState, targetFolderId)
        if (!projection.canPasteAsLink || targetFolderId == null) {
            reportStatus(projection.blockedReason ?: "No linkable items on clipboard.")
            return
        }
        val payloads = PcInventoryClipboardPolicy.pasteLinkPayloads(currentState, clipboard.entries)
        val folderName = currentState.folders[targetFolderId]?.name?.ifBlank { targetFolderId.toString() } ?: targetFolderId.toString()
        panelScope.launch {
            val res = effectiveAisSession.createLinksBatch(targetFolderId, payloads)
            SwingUtilities.invokeLater {
                res.onSuccess { batch ->
                    reportStatus("Pasted ${batch.createdIds.size} link(s) into \"$folderName\".")
                }.onFailure { err ->
                    reportStatus("Paste as Link failed: ${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
    }

    private fun openLinkManagerDialog(preselectedItem: InventoryItem? = itemList.selectedValue) {
        val effectiveTarget = preselectedItem?.let { item ->
            if (PcFindOriginalLogic.isLink(item)) {
                (PcFindOriginalLogic.resolveFindOriginal(currentState, item) as? PcFindOriginalResult.FoundItem)?.targetItem
            } else {
                item
            }
        }
        PcLinkManagerDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            aisSession = effectiveAisSession,
            initialTargetItem = effectiveTarget,
            initialTabIndex = if (effectiveTarget != null) 0 else 2,
            onStatus = { reportStatus(it) },
        ).isVisible = true
    }

    private fun openChangeThumbnailDialog() {
        val selectedItem = itemList.selectedValue
        if (selectedItem != null) {
            openChangeThumbnailDialogFor(PcThumbnailTarget.Item(selectedItem))
            return
        }
        val folderId = selectedFolderId ?: return
        val folder = currentState.folders[folderId] ?: return
        openChangeThumbnailDialogFor(PcThumbnailTarget.Folder(folder.id, folder.name.ifBlank { folder.id.toString() }))
    }

    private fun openChangeThumbnailDialogFor(target: PcThumbnailTarget) {
        PcChangeThumbnailDialog(
            owner = SwingUtilities.getWindowAncestor(this),
            target = target,
            aisSession = effectiveAisSession,
            uploadSession = uploadSession,
            thumbnailCache = thumbnailCache,
            textureFetcher = textureFetcher,
            viewportSnapshotProvider = viewportSnapshotProvider,
            onStatus = { reportStatus(it) },
        ).isVisible = true
    }

    private fun onDelete() {
        val trashFolder = findTrashFolder(currentState)
        val trashId = trashFolder?.id
        val items = itemList.selectedValuesList
        if (items.isNotEmpty()) {
            if (items.any { PcLibraryLogic.isLibraryItem(currentState, it) }) {
                reportStatus("Library items are read-only.")
                return
            }
            val allInTrash = items.all { isInsideTrash(currentState.folders, it.parentId, trashId) }
            if (allInTrash || trashId == null) {
                val prompt = if (items.size == 1) {
                    "Permanently delete \"${items.first().name}\"? This cannot be undone."
                } else {
                    "Permanently delete ${items.size} items? This cannot be undone."
                }
                val go = JOptionPane.showConfirmDialog(
                    this,
                    prompt,
                    "Permanently delete",
                    JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                )
                if (go != JOptionPane.OK_OPTION) return
                runInventoryAction("delete item", "Permanently deleted ${items.size} item(s).") {
                    for (item in items) {
                        trashTracker.consumeItemOrigin(item.id)
                        session.deleteInventoryItem(item.id)
                    }
                    clipboard.pruneOnItemsDeleted(items.map { it.id })
                }
            } else {
                runInventoryAction("move to Trash", "Moved ${items.size} item(s) to Trash.") {
                    for (item in items) {
                        if (!isInsideTrash(currentState.folders, item.parentId, trashId)) {
                            trashTracker.recordItemOrigin(item.id, item.parentId)
                            session.moveInventoryItem(item.id, trashId)
                        }
                    }
                    clipboard.pruneOnItemsDeleted(items.map { it.id })
                }
            }
            return
        }
        val folders = selectedTreeFolders()
        if (folders.isEmpty()) {
            reportStatus("Pick a folder or item to delete.")
            return
        }
        if (folders.any { isProtectedSystemFolder(it, currentState.rootId) }) {
            reportStatus("Cannot delete a protected system folder.")
            return
        }
        if (folders.any { PcLibraryLogic.isLibraryFolder(currentState, it.id) }) {
            reportStatus("Library folders are read-only.")
            return
        }
        val allInTrash = folders.all { isInsideTrash(currentState.folders, it.parentId, trashId) }
        if (allInTrash || trashId == null) {
            val prompt = if (folders.size == 1) {
                "Permanently delete folder \"${folders.first().name}\" and its contents? This cannot be undone."
            } else {
                "Permanently delete ${folders.size} folders and their contents? This cannot be undone."
            }
            val go = JOptionPane.showConfirmDialog(
                this,
                prompt,
                "Permanently delete folder",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE,
            )
            if (go != JOptionPane.OK_OPTION) return
            runInventoryAction("delete folder", "Permanently deleted ${folders.size} folder(s).") {
                val snap = currentState
                for (folder in folders) {
                    trashTracker.consumeFolderOrigin(folder.id)
                    session.deleteInventoryFolder(folder.id)
                }
                clipboard.pruneOnBulkDeleted(snap, emptyList(), folders.map { it.id })
            }
        } else {
            runInventoryAction("move folder to Trash", "Moved ${folders.size} folder(s) to Trash.") {
                val snap = currentState
                for (folder in folders) {
                    if (!isInsideTrash(currentState.folders, folder.parentId, trashId)) {
                        folder.parentId?.let { trashTracker.recordFolderOrigin(folder.id, it) }
                        session.moveInventoryFolder(folder.id, trashId)
                    }
                }
                clipboard.pruneOnBulkDeleted(snap, emptyList(), folders.map { it.id })
            }
        }
    }

    private fun onRestore() {
        val trashId = findTrashFolder(currentState)?.id
        if (trashId == null) {
            reportStatus("Trash folder not found.")
            return
        }
        val items = itemList.selectedValuesList.filter { isInsideTrash(currentState.folders, it.parentId, trashId) }
        if (items.isNotEmpty()) {
            val fallbackDest: FolderChoice? = if (items.any {
                    val prev = trashTracker.peekItemOrigin(it.id)
                    prev == null || prev !in currentState.folders || isInsideTrash(currentState.folders, prev, trashId)
                }
            ) {
                pickDestinationFolder("Restore from Trash", "Restore ${items.size} item(s) to:", excludeFolderId = trashId)
                    ?: return
            } else {
                null
            }
            runInventoryAction("restore item", "Restored ${items.size} item(s) from Trash.") {
                for (item in items) {
                    val recorded = trashTracker.consumeItemOrigin(item.id)
                    val destId = if (recorded != null && recorded in currentState.folders && !isInsideTrash(currentState.folders, recorded, trashId)) {
                        recorded
                    } else {
                        fallbackDest?.id ?: currentState.rootId ?: continue
                    }
                    session.moveInventoryItem(item.id, destId)
                }
            }
            return
        }
        val folders = selectedTreeFolders().filter {
            it.id != trashId && isInsideTrash(currentState.folders, it.parentId, trashId)
        }
        if (folders.isEmpty()) {
            reportStatus("Select items or folders inside Trash to restore.")
            return
        }
        val fallbackDest: FolderChoice? = if (folders.any {
                val prev = trashTracker.peekFolderOrigin(it.id)
                prev == null || prev !in currentState.folders || isInsideTrash(currentState.folders, prev, trashId)
            }
        ) {
            pickDestinationFolder("Restore from Trash", "Restore ${folders.size} folder(s) to:", excludeFolderId = trashId)
                ?: return
        } else {
            null
        }
        runInventoryAction("restore folder", "Restored ${folders.size} folder(s) from Trash.") {
            for (folder in folders) {
                val recorded = trashTracker.consumeFolderOrigin(folder.id)
                val destId = if (recorded != null && recorded in currentState.folders && !isInsideTrash(currentState.folders, recorded, trashId)) {
                    recorded
                } else {
                    fallbackDest?.id ?: currentState.rootId ?: continue
                }
                session.moveInventoryFolder(folder.id, destId)
            }
        }
    }

    private fun onEmptyTrash() {
        val trashFolder = findTrashFolder(currentState)
        if (trashFolder == null) {
            reportStatus("Trash folder not found.")
            return
        }
        if (PcLibraryLogic.isLibraryFolder(currentState, trashFolder.id)) {
            reportStatus("Library folders are read-only.")
            return
        }
        val go = JOptionPane.showConfirmDialog(
            this,
            "Permanently delete all items and folders inside Trash? This cannot be undone.",
            "Empty Trash",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
        )
        if (go != JOptionPane.OK_OPTION) return
        runInventoryAction("empty Trash", "Emptied Trash.") {
            if (trashFolder.id !in session.inventory.value.loaded) {
                session.fetchInventoryFolder(trashFolder.id)
            }
            val state = session.inventory.value
            val itemsToDelete = state.items[trashFolder.id].orEmpty()
            val foldersToDelete = state.children(trashFolder.id)
            for (item in itemsToDelete) {
                trashTracker.consumeItemOrigin(item.id)
                session.deleteInventoryItem(item.id)
            }
            for (folder in foldersToDelete) {
                trashTracker.consumeFolderOrigin(folder.id)
                session.deleteInventoryFolder(folder.id)
            }
            clipboard.pruneOnBulkDeleted(state, itemsToDelete.map { it.id }, foldersToDelete.map { it.id })
        }
    }

    private fun reportStatus(message: String) {
        statusLabel.text = message
        onStatus(message)
    }

    /** Cancel background coroutines and timers when the session window closes or logs out. */
    fun stop() {
        stopped = true
        clipboard.clear()
        filterDebounceTimer.stop()
        stateCoalesceTimer.stop()
        panelScope.cancel()
    }
}
