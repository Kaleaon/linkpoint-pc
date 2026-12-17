package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.AvatarAttachment
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Interactive Outfits & Wearables controller + Swing panel (O4 parity).
 *
 * Pure outfit resolution and mutation planning live in top-level functions
 * so `--selftest` verifies link resolution, Replace vs Add, required body-part
 * preservation, and single-item wear/detach without a live network.
 */

const val ASSET_LINK = 24
const val FOLDER_TYPE_MY_OUTFITS = 48

const val WEARABLE_TYPE_SHAPE = 0
const val WEARABLE_TYPE_SKIN = 1
const val WEARABLE_TYPE_HAIR = 2
const val WEARABLE_TYPE_EYES = 3
const val WEARABLE_TYPE_SHIRT = 4

fun isRequiredBodyPart(wearableType: Int): Boolean = wearableType in 0..3

fun wearableTypeLabel(wearableType: Int): String = when (wearableType) {
    0 -> "Shape"
    1 -> "Skin"
    2 -> "Hair"
    3 -> "Eyes"
    4 -> "Shirt"
    5 -> "Pants"
    6 -> "Shoes"
    7 -> "Socks"
    8 -> "Jacket"
    9 -> "Gloves"
    10 -> "Undershirt"
    11 -> "Underpants"
    12 -> "Skirt"
    13 -> "Alpha"
    14 -> "Tattoo"
    15 -> "Physics"
    16 -> "Universal"
    else -> "Wearable ($wearableType)"
}

fun wearableTypeForItem(item: InventoryItem): Int {
    val fromFlags = item.flags and 0xFF
    if (fromFlags in 0..16 && (fromFlags != 0 || item.assetType == PcInventoryActionLogic.ASSET_BODY_PART)) {
        return fromFlags
    }
    return if (item.assetType == PcInventoryActionLogic.ASSET_BODY_PART) WEARABLE_TYPE_SHAPE else WEARABLE_TYPE_SHIRT
}

/** Unified view of one currently worn wearable or attachment. */
sealed class PcWornEntry {
    abstract val displayName: String
    abstract val kindLabel: String
    abstract val inventoryItemId: Uuid?

    data class Wearable(
        val entry: WearableEntry,
        override val displayName: String,
    ) : PcWornEntry() {
        override val kindLabel: String get() = wearableTypeLabel(entry.wearableType)
        override val inventoryItemId: Uuid get() = entry.itemId
    }

    data class Attachment(
        val attachment: AvatarAttachment,
        override val displayName: String,
    ) : PcWornEntry() {
        override val kindLabel: String get() = "Attached: ${attachment.point.ladName}"
        override val inventoryItemId: Uuid? get() = attachment.itemId
    }

    fun formatLine(): String = "$displayName [$kindLabel]"
}

data class PcResolvedOutfit(
    val wearables: List<InventoryItem>,
    val attachments: List<InventoryItem>,
)

data class PcOutfitMutationPlan(
    val nextWearables: List<WearableEntry>,
    val attachmentsToRez: List<Messages.RezAttachment>,
    val firstDetachAllAttachments: Boolean,
    val attachmentsToDetach: List<AvatarAttachment>,
)

fun findMyOutfitsFolder(inventory: InventoryState): InventoryFolder? =
    inventory.folders.values.firstOrNull { it.typeDefault == FOLDER_TYPE_MY_OUTFITS }
        ?: inventory.folders.values.firstOrNull { it.name.equals("My Outfits", ignoreCase = true) }

fun savedOutfitFolders(inventory: InventoryState): List<InventoryFolder> {
    val root = findMyOutfitsFolder(inventory) ?: return emptyList()
    return inventory.children(root.id).sortedBy { it.name.lowercase() }
}

/**
 * Resolve all items inside [folderId], dereferencing inventory links
 * (`assetType == 24` where `assetId` references the target item's `id`).
 */
fun resolveOutfitFolderItems(inventory: InventoryState, folderId: Uuid): PcResolvedOutfit {
    val rawItems = inventory.items[folderId].orEmpty()
    if (rawItems.isEmpty()) return PcResolvedOutfit(emptyList(), emptyList())
    val allItemsById = HashMap<Uuid, InventoryItem>()
    for (list in inventory.items.values) {
        for (it in list) allItemsById[it.id] = it
    }
    val wearables = mutableListOf<InventoryItem>()
    val attachments = mutableListOf<InventoryItem>()
    val seenIds = HashSet<Uuid>()
    for (raw in rawItems) {
        val resolved = if (raw.assetType == ASSET_LINK && raw.assetId != null) {
            allItemsById[raw.assetId] ?: continue
        } else {
            raw
        }
        if (!seenIds.add(resolved.id)) continue
        when (resolved.assetType) {
            PcInventoryActionLogic.ASSET_CLOTHING,
            PcInventoryActionLogic.ASSET_BODY_PART, -> wearables += resolved
            PcInventoryActionLogic.ASSET_OBJECT -> attachments += resolved
        }
    }
    return PcResolvedOutfit(wearables, attachments)
}

fun toRezAttachment(item: InventoryItem, ownerId: Uuid): Messages.RezAttachment =
    Messages.RezAttachment(
        itemId = item.id,
        ownerId = if (item.ownerId != Uuid.ZERO) item.ownerId else ownerId,
        point = 0, // 0 = item's last/default attachment point
        itemFlags = item.flags.toLong() and 0xFFFFFFFFL,
        groupMask = item.groupMask.toLong() and 0xFFFFFFFFL,
        everyoneMask = item.everyoneMask.toLong() and 0xFFFFFFFFL,
        nextOwnerMask = item.nextOwnerMask.toLong() and 0xFFFFFFFFL,
        name = item.name,
        description = item.description,
    )

/**
 * Plan a Wear (Replace) outfit mutation:
 * - Preserves required base body parts (Shape/Skin/Hair/Eyes) unless the outfit supplies replacements.
 * - Replaces all clothing wearables with the outfit's wearables.
 * - Detaches all current attachments and rezzes the outfit's attachments.
 */
fun planOutfitReplace(
    currentWearables: List<WearableEntry>,
    currentAttachments: List<AvatarAttachment>,
    resolved: PcResolvedOutfit,
    ownerId: Uuid,
): PcOutfitMutationPlan {
    val incomingWearables = resolved.wearables.map { item ->
        WearableEntry(
            itemId = item.id,
            assetId = item.assetId ?: Uuid.ZERO,
            wearableType = wearableTypeForItem(item),
        )
    }
    val incomingTypes = incomingWearables.map { it.wearableType }.toSet()
    val keptBodyParts = currentWearables.filter { isRequiredBodyPart(it.wearableType) && it.wearableType !in incomingTypes }
    val nextWearables = keptBodyParts + incomingWearables
    val rezList = resolved.attachments.map { toRezAttachment(it, ownerId) }
    val detachList = if (rezList.isEmpty()) currentAttachments else emptyList()
    return PcOutfitMutationPlan(
        nextWearables = nextWearables,
        attachmentsToRez = rezList,
        firstDetachAllAttachments = rezList.isNotEmpty(),
        attachmentsToDetach = detachList,
    )
}

/**
 * Plan an Add-to-Outfit mutation:
 * - Replaces matching body-part slots, adds/dedups clothing wearables by itemId.
 * - Rezzes outfit attachments without detaching existing attachments.
 */
fun planOutfitAdd(
    currentWearables: List<WearableEntry>,
    resolved: PcResolvedOutfit,
    ownerId: Uuid,
): PcOutfitMutationPlan {
    val incoming = resolved.wearables.map { item ->
        WearableEntry(
            itemId = item.id,
            assetId = item.assetId ?: Uuid.ZERO,
            wearableType = wearableTypeForItem(item),
        )
    }
    val incomingItemIds = incoming.map { it.itemId }.toSet()
    val incomingBodyPartTypes = incoming.filter { isRequiredBodyPart(it.wearableType) }.map { it.wearableType }.toSet()
    val kept = currentWearables.filter { w ->
        w.itemId !in incomingItemIds &&
            !(isRequiredBodyPart(w.wearableType) && w.wearableType in incomingBodyPartTypes)
    }
    val nextWearables = kept + incoming
    val rezList = resolved.attachments.map { toRezAttachment(it, ownerId) }
    return PcOutfitMutationPlan(
        nextWearables = nextWearables,
        attachmentsToRez = rezList,
        firstDetachAllAttachments = false,
        attachmentsToDetach = emptyList(),
    )
}

/** Plan wearing a single wearable item (replaces matching body part or adds clothing layer). */
fun planWearSingleWearable(
    currentWearables: List<WearableEntry>,
    item: InventoryItem,
): List<WearableEntry> {
    val wType = wearableTypeForItem(item)
    val entry = WearableEntry(item.id, item.assetId ?: Uuid.ZERO, wType)
    val filtered = currentWearables.filter { w ->
        w.itemId != item.id && !(isRequiredBodyPart(wType) && w.wearableType == wType)
    }
    return filtered + entry
}

/**
 * Plan detaching a single wearable by [itemId]. Returns null if the item is not
 * worn or is a required body part (Shape/Skin/Hair/Eyes) that cannot be removed.
 */
fun planDetachSingleWearable(
    currentWearables: List<WearableEntry>,
    itemId: Uuid,
): Result<List<WearableEntry>> {
    val target = currentWearables.firstOrNull { it.itemId == itemId }
        ?: return Result.failure(IllegalStateException("That wearable is not currently worn."))
    if (isRequiredBodyPart(target.wearableType)) {
        return Result.failure(
            IllegalStateException("Cannot detach required body part (${wearableTypeLabel(target.wearableType)}); wear another one to replace it."),
        )
    }
    return Result.success(currentWearables.filter { it.itemId != itemId })
}

/** Build combined worn list (wearables + self attachments) with resolved names. */
fun buildWornEntries(
    wearables: List<WearableEntry>,
    attachments: Collection<AvatarAttachment>,
    inventory: InventoryState,
): List<PcWornEntry> {
    val itemNames = HashMap<Uuid, String>()
    for (list in inventory.items.values) {
        for (it in list) itemNames[it.id] = it.name
    }
    val out = mutableListOf<PcWornEntry>()
    for (w in wearables.sortedBy { it.wearableType }) {
        val name = itemNames[w.itemId]?.takeIf { it.isNotBlank() } ?: w.itemId.toString()
        out += PcWornEntry.Wearable(w, name)
    }
    for (att in attachments.sortedBy { it.point.id }) {
        val name = att.itemId?.let { itemNames[it] }?.takeIf { it.isNotBlank() }
            ?: att.objectId.toString()
        out += PcWornEntry.Attachment(att, name)
    }
    return out
}

/** Collect all currently worn inventory item IDs (wearables + attachments with known item IDs). */
fun collectWornItemIds(
    wearables: List<WearableEntry>,
    attachments: Collection<AvatarAttachment>,
): Set<Uuid> {
    val ids = HashSet<Uuid>(wearables.size + attachments.size)
    for (w in wearables) ids += w.itemId
    for (a in attachments) a.itemId?.let { ids += it }
    return ids
}

// ---------------------------------------------------------------------------
// ViewerSession outfit & wearable mutation extensions
// ---------------------------------------------------------------------------

/** True when [item] is currently worn as a wearable or attachment on this session. */
fun ViewerSession.isInventoryItemWorn(item: InventoryItem): Boolean {
    if (ownAppearance.wearables.value.any { it.itemId == item.id }) return true
    val self = selfId ?: return false
    return attachments.attachmentsFor(self).values.any { it.itemId == item.id }
}

/**
 * Wear a saved outfit folder under `My Outfits` (either replacing the current
 * outfit or adding to it). Fetches the folder first if it has not been loaded.
 */
suspend fun ViewerSession.wearOutfitFolder(folderId: Uuid, replace: Boolean): String {
    require(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    if (folderId !in inventory.value.loaded) {
        fetchInventoryFolder(folderId)
    }
    val inv = inventory.value
    val folderName = inv.folders[folderId]?.name?.ifBlank { folderId.toString() } ?: folderId.toString()
    val resolved = resolveOutfitFolderItems(inv, folderId)
    if (resolved.wearables.isEmpty() && resolved.attachments.isEmpty()) {
        return "Outfit \"$folderName\" has no wearable or attachment items loaded."
    }
    val self = selfId ?: Uuid.ZERO
    val currentWearables = ownAppearance.wearables.value
    val currentAttachments = attachments.attachmentsFor(self).values.toList()
    val plan = if (replace) {
        planOutfitReplace(currentWearables, currentAttachments, resolved, self)
    } else {
        planOutfitAdd(currentWearables, resolved, self)
    }
    ownAppearance.setWearables(plan.nextWearables)
    if (plan.attachmentsToRez.isNotEmpty()) {
        rezAttachments(plan.attachmentsToRez, firstDetachAll = plan.firstDetachAllAttachments)
    } else if (plan.attachmentsToDetach.isNotEmpty()) {
        for (att in plan.attachmentsToDetach) {
            when {
                att.itemId != null -> detachAttachment(att.itemId!!)
                att.objectLocalId != 0L -> detachObject(att.objectLocalId)
            }
        }
    }
    val verb = if (replace) "Wearing" else "Added"
    return "$verb \"$folderName\" (${resolved.wearables.size} wearable(s), ${resolved.attachments.size} attachment(s))."
}

/** Wear a single clothing, body part, or object attachment inventory item. */
fun ViewerSession.wearInventoryItem(item: InventoryItem): String {
    require(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return when (item.assetType) {
        PcInventoryActionLogic.ASSET_CLOTHING,
        PcInventoryActionLogic.ASSET_BODY_PART, -> {
            val next = planWearSingleWearable(ownAppearance.wearables.value, item)
            ownAppearance.setWearables(next)
            "Wearing \"${item.name}\"."
        }
        PcInventoryActionLogic.ASSET_OBJECT -> {
            val self = selfId ?: Uuid.ZERO
            rezAttachment(toRezAttachment(item, self))
            "Attached \"${item.name}\"."
        }
        else -> "Cannot wear \"${item.name}\" (${inventoryAssetTypeLabel(item.assetType)})."
    }
}

/** Detach a single worn wearable or attachment matching [item]. */
fun ViewerSession.detachInventoryItem(item: InventoryItem): String {
    require(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return when (item.assetType) {
        PcInventoryActionLogic.ASSET_CLOTHING,
        PcInventoryActionLogic.ASSET_BODY_PART, -> {
            val res = planDetachSingleWearable(ownAppearance.wearables.value, item.id)
            val next = res.getOrThrow()
            ownAppearance.setWearables(next)
            "Detached \"${item.name}\"."
        }
        PcInventoryActionLogic.ASSET_OBJECT -> {
            val self = selfId
            val att = self?.let { attachments.attachmentsFor(it).values.firstOrNull { a -> a.itemId == item.id } }
            when {
                att?.itemId != null -> detachAttachment(att.itemId!!)
                att != null && att.objectLocalId != 0L -> detachObject(att.objectLocalId)
                else -> detachAttachment(item.id)
            }
            "Detached \"${item.name}\"."
        }
        else -> "Cannot detach \"${item.name}\"."
    }
}

/** Detach one [PcWornEntry] selected in the Outfits panel. */
fun ViewerSession.detachWornEntry(entry: PcWornEntry): String {
    require(state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
    return when (entry) {
        is PcWornEntry.Wearable -> {
            val next = planDetachSingleWearable(ownAppearance.wearables.value, entry.entry.itemId).getOrThrow()
            ownAppearance.setWearables(next)
            "Detached \"${entry.displayName}\"."
        }
        is PcWornEntry.Attachment -> {
            val att = entry.attachment
            when {
                att.itemId != null -> detachAttachment(att.itemId!!)
                att.objectLocalId != 0L -> detachObject(att.objectLocalId)
                else -> error("Attachment \"${entry.displayName}\" has neither an item ID nor a scene local ID.")
            }
            "Detached \"${entry.displayName}\"."
        }
    }
}

// ---------------------------------------------------------------------------
// Interactive Swing Outfits panel (3020)
// ---------------------------------------------------------------------------

/**
 * Interactive Outfits panel (OUTFITS · 3020): replaces the read-only
 * `PcInfoPanel` with selectable Worn items (wearables + attachments) and
 * saved `My Outfits` folders, wired to Wear (Replace), Add to Outfit,
 * Detach, and Fetch actions.
 */
class PcOutfitsPanel(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout(6, 6)) {

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val wornModel = DefaultListModel<PcWornEntry>()
    private val wornList = JList(wornModel)
    private val wornHeader = JLabel(PcStrings.desktop("Worn (0)"))

    private val savedModel = DefaultListModel<InventoryFolder>()
    private val savedList = JList(savedModel)
    private val savedHeader = JLabel(PcStrings.desktop("Saved Outfits — My Outfits (0)"))

    private val wearReplaceButton = JButton(PcStrings.desktop("Wear (Replace)"))
    private val addToOutfitButton = JButton(PcStrings.desktop("Add to Outfit"))
    private val detachButton = JButton(PcStrings.desktop("Detach"))
    private val fetchButton = JButton(PcStrings.desktop("Fetch"))
    private val statusLabel = JLabel(" ")

    init {
        wornList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        wornList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? PcWornEntry)?.let { text = it.formatLine() }
                return c
            }
        }
        wornList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateButtons()
        }

        savedList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        savedList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryFolder)?.let { f ->
                    val loaded = f.id in session.inventory.value.loaded
                    val count = session.inventory.value.items[f.id]?.size ?: 0
                    text = inventoryFolderLine(f, loaded, count)
                }
                return c
            }
        }
        savedList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) updateButtons()
        }

        val wornPane = JPanel(BorderLayout(4, 4)).apply {
            add(wornHeader, BorderLayout.NORTH)
            add(JScrollPane(wornList), BorderLayout.CENTER)
            preferredSize = Dimension(260, 0)
        }
        val savedPane = JPanel(BorderLayout(4, 4)).apply {
            add(savedHeader, BorderLayout.NORTH)
            add(JScrollPane(savedList), BorderLayout.CENTER)
        }

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, wornPane, savedPane).apply {
            dividerLocation = 270
            resizeWeight = 0.45
        }
        add(split, BorderLayout.CENTER)

        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
            add(wearReplaceButton)
            add(addToOutfitButton)
            add(detachButton)
            add(fetchButton)
        }
        val south = JPanel(BorderLayout(4, 2)).apply {
            add(actions, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.SOUTH)
        }
        add(south, BorderLayout.SOUTH)

        wearReplaceButton.addActionListener { onWearSelected(replace = true) }
        addToOutfitButton.addActionListener { onWearSelected(replace = false) }
        detachButton.addActionListener { onDetachSelected() }
        fetchButton.addActionListener { onFetchOutfits() }

        refresh()
        collectFlows()
    }

    private fun collectFlows() {
        panelScope.launch {
            session.ownAppearance.wearables.collect {
                SwingUtilities.invokeLater { refresh() }
            }
        }
        panelScope.launch {
            session.attachments.attachments.collect {
                SwingUtilities.invokeLater { refresh() }
            }
        }
        panelScope.launch {
            session.inventory.collect {
                SwingUtilities.invokeLater { refresh() }
            }
        }
    }

    fun refresh() {
        val inv = session.inventory.value
        val wearables = session.ownAppearance.wearables.value
        val self = session.selfId
        val atts = if (self != null) session.attachments.attachmentsFor(self).values else emptyList()
        val worn = buildWornEntries(wearables, atts, inv)

        val prevWornId = wornList.selectedValue?.inventoryItemId
        wornModel.clear()
        worn.forEach { wornModel.addElement(it) }
        if (prevWornId != null) {
            val idx = worn.indexOfFirst { it.inventoryItemId == prevWornId }
            if (idx >= 0) wornList.selectedIndex = idx
        }
        wornHeader.text = "Worn (${worn.size})"

        val saved = savedOutfitFolders(inv)
        val prevSavedId = savedList.selectedValue?.id
        savedModel.clear()
        saved.forEach { savedModel.addElement(it) }
        if (prevSavedId != null) {
            val idx = saved.indexOfFirst { it.id == prevSavedId }
            if (idx >= 0) savedList.selectedIndex = idx
        }
        val root = findMyOutfitsFolder(inv)
        savedHeader.text = if (root == null) {
            "Saved Outfits — My Outfits (not fetched)"
        } else {
            "Saved Outfits — My Outfits (${saved.size})"
        }
        updateButtons()
    }

    private fun updateButtons() {
        val hasSaved = savedList.selectedValue != null
        val hasWorn = wornList.selectedValue != null
        wearReplaceButton.isEnabled = hasSaved
        addToOutfitButton.isEnabled = hasSaved
        detachButton.isEnabled = hasWorn
        fetchButton.isEnabled = true
    }

    private fun onWearSelected(replace: Boolean) {
        val folder = savedList.selectedValue
        if (folder == null) {
            reportStatus("Select a saved outfit folder first.")
            return
        }
        val verb = if (replace) "Wearing" else "Adding"
        reportStatus("$verb \"${folder.name}\"…")
        panelScope.launch {
            try {
                val msg = session.wearOutfitFolder(folder.id, replace = replace)
                SwingUtilities.invokeLater {
                    refresh()
                    reportStatus(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("outfit wear failed", e)
                SwingUtilities.invokeLater {
                    reportStatus("Could not wear outfit: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onDetachSelected() {
        val entry = wornList.selectedValue
        if (entry == null) {
            reportStatus("Select a worn item to detach.")
            return
        }
        panelScope.launch {
            try {
                val msg = session.detachWornEntry(entry)
                SwingUtilities.invokeLater {
                    refresh()
                    reportStatus(msg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("detach wearable/attachment failed", e)
                SwingUtilities.invokeLater {
                    reportStatus("Could not detach: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onFetchOutfits() {
        if (session.state.value != ConnectionState.CONNECTED) {
            reportStatus("Not connected.")
            return
        }
        val inv = session.inventory.value
        val selected = savedList.selectedValue
        val root = findMyOutfitsFolder(inv)
        val targetId = selected?.id ?: root?.id ?: inv.rootId
        if (targetId == null) {
            reportStatus("Inventory skeleton not loaded yet.")
            return
        }
        reportStatus("Fetching outfits…")
        panelScope.launch {
            try {
                session.fetchInventoryFolder(targetId)
                SwingUtilities.invokeLater {
                    refresh()
                    reportStatus("Fetched outfit folder.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("fetch outfits failed", e)
                SwingUtilities.invokeLater {
                    reportStatus("Could not fetch outfits: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun reportStatus(message: String) {
        statusLabel.text = message
        onStatus(message)
    }

    fun stop() {
        panelScope.cancel()
    }
}
