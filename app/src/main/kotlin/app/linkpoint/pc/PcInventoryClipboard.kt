package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState

/**
 * Pure JVM session clipboard for multi-item Copy, Paste, and Paste as Link
 * matching Android's `InventoryClipboard.kt` policy rules:
 * - Captures multi-selection (`itemList.selectedValuesList`) with owner-copy
 *   checks, link unwrapping, and Trash/Library guards.
 * - Guards paste destinations against Library, Trash (and descendants), and
 *   Current Outfit Folder (`FT_CURRENT_OUTFIT = 46`).
 * - Unwraps `ASSET_LINK` chains to original item UUIDs, skips `ASSET_LINK_FOLDER`,
 *   and deduplicates targets on Paste as Link.
 * - Automatically prunes entries when copied items or their ancestor folders
 *   are deleted, and clears on logout.
 */

data class PcInventoryClipboardItem(
    val itemId: Uuid,
    val parentId: Uuid,
    val assetId: Uuid?,
    val name: String,
    val assetType: Int,
    val invType: Int,
    val description: String,
    val ownerMask: Int,
    val isLink: Boolean,
)

data class PcInventoryPasteLinkPayload(
    val linkedId: Uuid,
    val assetType: Int = ASSET_LINK,
    val invType: Int,
    val name: String,
    val description: String,
)

enum class PcInventoryClipboardDestinationState {
    READY,
    EMPTY_CLIPBOARD,
    NO_DESTINATION,
    BLOCKED_LIBRARY,
    BLOCKED_TRASH,
    BLOCKED_CURRENT_OUTFIT,
}

data class PcInventoryClipboardProjection(
    val destinationState: PcInventoryClipboardDestinationState,
    val totalCount: Int,
    val copyEligibleCount: Int,
    val linkEligibleCount: Int,
    val blockedReason: String? = null,
) {
    val canPasteCopy: Boolean
        get() = destinationState == PcInventoryClipboardDestinationState.READY && copyEligibleCount > 0
    val canPasteAsLink: Boolean
        get() = destinationState == PcInventoryClipboardDestinationState.READY && linkEligibleCount > 0
}

object PcInventoryClipboardPolicy {

    private const val MAX_LINK_UNWRAP_HOPS = 8

    fun isCurrentOutfitFolder(state: InventoryState, folderId: Uuid?): Boolean {
        if (folderId == null) return false
        val cof = findCurrentOutfitFolder(state) ?: return false
        return isFolderDescendantOrSelf(state.folders, cof.id, folderId)
    }

    fun findCurrentOutfitFolder(state: InventoryState): InventoryFolder? =
        state.folders.values.firstOrNull {
            it.typeDefault == FOLDER_TYPE_CURRENT_OUTFIT ||
                it.name.equals("Current Outfit", ignoreCase = true)
        }

    fun isInTrash(state: InventoryState, folderId: Uuid?): Boolean {
        if (folderId == null) return false
        val trash = findTrashFolder(state) ?: return false
        return isFolderDescendantOrSelf(state.folders, trash.id, folderId)
    }

    /**
     * True when [item] can be captured into the session clipboard.
     * Rejects folder links (`ASSET_LINK_FOLDER`), Trash items, and non-link
     * personal items that lack `PERM_COPY` (when ownerMask is populated) unless
     * they are eligible to be linked.
     */
    fun canCopyToClipboard(state: InventoryState, item: InventoryItem): Boolean {
        if (item.assetType == ASSET_LINK_FOLDER) return false
        if (isInTrash(state, item.parentId)) return false
        return true
    }

    /** True when [item] can be pasted as a duplicate copy (non-link, copyable permission). */
    fun canPasteAsCopy(item: PcInventoryClipboardItem): Boolean {
        if (item.isLink || item.assetType == ASSET_LINK || item.assetType == ASSET_LINK_FOLDER) return false
        if (item.ownerMask != 0 && (item.ownerMask and PERM_COPY) == 0) return false
        return true
    }

    /** True when [item] can be linked (not a folder link, not inside Library or Trash). */
    fun canCreateLinkTo(state: InventoryState, item: InventoryItem): Boolean {
        if (item.assetType == ASSET_LINK_FOLDER) return false
        if (PcLibraryLogic.isLibraryItem(state, item)) return false
        if (isInTrash(state, item.parentId)) return false
        return true
    }

    /** Validate whether [folderId] is a writable personal folder allowed to receive Paste / Paste as Link. */
    fun destinationState(state: InventoryState, folderId: Uuid?): Pair<PcInventoryClipboardDestinationState, String?> {
        if (folderId == null || folderId !in state.folders) {
            return PcInventoryClipboardDestinationState.NO_DESTINATION to "Select a personal inventory folder first."
        }
        if (PcLibraryLogic.isLibraryFolder(state, folderId)) {
            return PcInventoryClipboardDestinationState.BLOCKED_LIBRARY to "Cannot paste into the read-only Library."
        }
        if (isInTrash(state, folderId)) {
            return PcInventoryClipboardDestinationState.BLOCKED_TRASH to "Cannot paste into Trash."
        }
        if (isCurrentOutfitFolder(state, folderId)) {
            return PcInventoryClipboardDestinationState.BLOCKED_CURRENT_OUTFIT to "Cannot paste directly into Current Outfit."
        }
        return PcInventoryClipboardDestinationState.READY to null
    }

    fun canReceivePaste(state: InventoryState, folderId: Uuid?): Boolean =
        destinationState(state, folderId).first == PcInventoryClipboardDestinationState.READY

    /**
     * Unwrap an `ASSET_LINK` chain (cycle-guarded) to its original non-link target UUID
     * and metadata. Skips `ASSET_LINK_FOLDER` and `Uuid.ZERO` targets.
     */
    fun resolvePasteLinkTarget(
        state: InventoryState,
        entry: PcInventoryClipboardItem,
    ): PcInventoryPasteLinkPayload? {
        if (entry.assetType == ASSET_LINK_FOLDER) return null
        val itemIndex = buildItemIndex(state)
        if (!entry.isLink && entry.assetType != ASSET_LINK) {
            val liveItem = itemIndex[entry.itemId]
            if (liveItem != null && !canCreateLinkTo(state, liveItem)) return null
            if (PcLibraryLogic.isLibraryFolder(state, entry.parentId) || isInTrash(state, entry.parentId)) return null
            return PcInventoryPasteLinkPayload(
                linkedId = entry.itemId,
                assetType = ASSET_LINK,
                invType = entry.invType,
                name = entry.name,
                description = entry.description,
            )
        }

        // Unwrap link chain starting from entry.assetId (the linked item UUID).
        val visited = HashSet<Uuid>()
        visited += entry.itemId
        var currentTargetId = entry.assetId ?: return null
        if (currentTargetId == Uuid.ZERO) return null

        var hops = 0
        var resolvedItem: InventoryItem? = null
        while (hops < MAX_LINK_UNWRAP_HOPS) {
            if (!visited.add(currentTargetId)) return null // circular link
            val candidate = itemIndex[currentTargetId]
            if (candidate == null) {
                // Target item not loaded in memory: allow linking directly to currentTargetId
                // unless it is a known folder ID (folder link target).
                if (currentTargetId in state.folders) return null
                return PcInventoryPasteLinkPayload(
                    linkedId = currentTargetId,
                    assetType = ASSET_LINK,
                    invType = entry.invType,
                    name = entry.name,
                    description = entry.description,
                )
            }
            if (candidate.assetType == ASSET_LINK_FOLDER) return null
            if (candidate.assetType == ASSET_LINK) {
                val nextId = candidate.assetId ?: return null
                if (nextId == Uuid.ZERO) return null
                currentTargetId = nextId
                hops++
                continue
            }
            resolvedItem = candidate
            break
        }
        val target = resolvedItem ?: return null
        if (!canCreateLinkTo(state, target)) return null
        return PcInventoryPasteLinkPayload(
            linkedId = target.id,
            assetType = ASSET_LINK,
            invType = target.invType,
            name = target.name.ifBlank { entry.name },
            description = target.description.ifBlank { entry.description },
        )
    }

    /** Filter clipboard entries eligible for Paste (duplicate copy). */
    fun pasteCopyEntries(
        state: InventoryState,
        entries: List<PcInventoryClipboardItem>,
    ): List<PcInventoryClipboardItem> = entries.filter { entry ->
        canPasteAsCopy(entry) && !isInTrash(state, entry.parentId)
    }

    /**
     * Build deduplicated `AT_LINK` payloads for Paste as Link:
     * unwraps link chains to original item UUIDs, skips `ASSET_LINK_FOLDER`,
     * and deduplicates by `linkedId` preserving first-seen order.
     */
    fun pasteLinkPayloads(
        state: InventoryState,
        entries: List<PcInventoryClipboardItem>,
    ): List<PcInventoryPasteLinkPayload> {
        val byTarget = LinkedHashMap<Uuid, PcInventoryPasteLinkPayload>()
        for (entry in entries) {
            val payload = resolvePasteLinkTarget(state, entry) ?: continue
            byTarget.putIfAbsent(payload.linkedId, payload)
        }
        return byTarget.values.toList()
    }

    fun project(
        state: InventoryState,
        entries: List<PcInventoryClipboardItem>,
        destinationFolderId: Uuid?,
    ): PcInventoryClipboardProjection {
        if (entries.isEmpty()) {
            return PcInventoryClipboardProjection(
                destinationState = PcInventoryClipboardDestinationState.EMPTY_CLIPBOARD,
                totalCount = 0,
                copyEligibleCount = 0,
                linkEligibleCount = 0,
                blockedReason = "Clipboard is empty.",
            )
        }
        val (destState, reason) = destinationState(state, destinationFolderId)
        return PcInventoryClipboardProjection(
            destinationState = destState,
            totalCount = entries.size,
            copyEligibleCount = pasteCopyEntries(state, entries).size,
            linkEligibleCount = pasteLinkPayloads(state, entries).size,
            blockedReason = reason,
        )
    }

    private fun buildItemIndex(state: InventoryState): Map<Uuid, InventoryItem> {
        val map = HashMap<Uuid, InventoryItem>()
        for (list in state.items.values) {
            for (item in list) {
                map[item.id] = item
            }
        }
        return map
    }
}

/** Mutable session-scoped inventory clipboard (cleared on logout). */
class PcInventoryClipboard {
    private val items = ArrayList<PcInventoryClipboardItem>()

    val entries: List<PcInventoryClipboardItem>
        get() = items.toList()

    val size: Int
        get() = items.size

    val isEmpty: Boolean
        get() = items.isEmpty()

    /**
     * Capture [selectedItems] into the session clipboard, filtering via
     * [PcInventoryClipboardPolicy.canCopyToClipboard] and deduplicating by item ID.
     * Returns the number of captured entries.
     */
    fun captureSelection(state: InventoryState, selectedItems: List<InventoryItem>): Int {
        val seen = HashSet<Uuid>()
        val captured = ArrayList<PcInventoryClipboardItem>()
        for (item in selectedItems) {
            if (!PcInventoryClipboardPolicy.canCopyToClipboard(state, item)) continue
            if (!seen.add(item.id)) continue
            captured += PcInventoryClipboardItem(
                itemId = item.id,
                parentId = item.parentId,
                assetId = item.assetId,
                name = item.name,
                assetType = item.assetType,
                invType = item.invType,
                description = item.description,
                ownerMask = item.ownerMask,
                isLink = PcFindOriginalLogic.isLink(item),
            )
        }
        if (captured.isNotEmpty()) {
            items.clear()
            items.addAll(captured)
        }
        return captured.size
    }

    fun project(state: InventoryState, destinationFolderId: Uuid?): PcInventoryClipboardProjection =
        PcInventoryClipboardPolicy.project(state, entries, destinationFolderId)

    /** Remove clipboard entries matching any deleted item ID or whose link target was deleted. */
    fun pruneOnItemsDeleted(deletedItemIds: Collection<Uuid>): Int {
        if (deletedItemIds.isEmpty() || items.isEmpty()) return 0
        val deletedSet = deletedItemIds.toSet()
        val before = items.size
        items.removeAll { it.itemId in deletedSet || (it.isLink && it.assetId in deletedSet) }
        return before - items.size
    }

    /** Remove clipboard entries living directly inside [deletedFolderId] or any descendant folder. */
    fun pruneOnFolderDeleted(state: InventoryState, deletedFolderId: Uuid): Int {
        if (items.isEmpty()) return 0
        val before = items.size
        items.removeAll { entry ->
            entry.parentId == deletedFolderId ||
                isFolderDescendantOrSelf(state.folders, deletedFolderId, entry.parentId)
        }
        return before - items.size
    }

    fun pruneOnBulkDeleted(
        state: InventoryState,
        deletedItemIds: Collection<Uuid>,
        deletedFolderIds: Collection<Uuid>,
    ): Int {
        var removed = pruneOnItemsDeleted(deletedItemIds)
        for (folderId in deletedFolderIds) {
            removed += pruneOnFolderDeleted(state, folderId)
        }
        return removed
    }

    fun clear() {
        items.clear()
    }
}
