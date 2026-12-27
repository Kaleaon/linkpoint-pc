package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.AvatarAttachment

/**
 * Outfits & Wearables planning and session helpers.
 *
 * Pure outfit resolution and mutation planning live in top-level functions
 * so `--selftest` verifies link resolution, Replace vs Add, required body-part
 * preservation, and single-item wear/detach without a live network.
 */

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
                att?.itemId != null -> detachAttachment(att.itemId)
                att != null && att.objectLocalId != 0L -> detachObject(att.objectLocalId)
                else -> detachAttachment(item.id)
            }
            "Detached \"${item.name}\"."
        }
        else -> "Cannot detach \"${item.name}\"."
    }
}
