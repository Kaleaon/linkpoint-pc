package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState

/**
 * Pure, Swing-free, network-free logic for desktop Inventory parity:
 * - Library root detection, read-only guards, and personal copy destination
 *   resolution before wearing a Library item.
 * - Find Original link resolution (`ASSET_LINK` / `ASSET_LINK_FOLDER`) with
 *   ancestor folder paths for expanding and highlighting in [InventoryPanel].
 * - Inventory share validation (transfer/no-copy/link/trash/self rules) and
 *   creator/UUID-aware inventory search.
 * - Linden v2 notecard embedded attachment parsing paired with
 *   [PcNotecardEncoder.extractBodyText].
 */

const val ASSET_SOUND: Int = 1
const val ASSET_LINK: Int = 24
const val ASSET_LINK_FOLDER: Int = 25

/** Folder typeDefault for the Second Life Trash folder (`FT_TRASH = 14`). */
const val FOLDER_TYPE_TRASH: Int = 14

/** Folder typeDefault for the Second Life Clothing folder (`FT_CLOTHING = 5`). */
const val FOLDER_TYPE_CLOTHING: Int = 5

/** Folder typeDefault for the Second Life Objects folder (`FT_OBJECT = 6`). */
const val FOLDER_TYPE_OBJECT: Int = 6

/** Folder typeDefault for the Second Life Notecards folder (`FT_NOTECARD = 7`). */
const val FOLDER_TYPE_NOTECARD: Int = 7

// ---------------------------------------------------------------------------
// Library subtree detection & read-only guards
// ---------------------------------------------------------------------------

object PcLibraryLogic {

    /**
     * Resolve the Second Life Library root folder id.
     * Prefers [explicitLibraryRootId] when supplied by a newer core/adapter;
     * otherwise locates a top-level folder named `"Library"` (case-insensitive)
     * distinct from the personal [InventoryState.rootId].
     */
    fun libraryRootId(state: InventoryState, explicitLibraryRootId: Uuid? = null): Uuid? {
        if (explicitLibraryRootId != null && explicitLibraryRootId in state.folders) {
            return explicitLibraryRootId
        }
        return state.folders.values.firstOrNull { folder ->
            folder.id != state.rootId &&
                folder.name.equals("Library", ignoreCase = true) &&
                (folder.parentId == null || folder.parentId == Uuid.ZERO || folder.parentId !in state.folders)
        }?.id
    }

    /** True when [folderId] is the Library root or any descendant folder inside Library. */
    fun isLibraryFolder(
        state: InventoryState,
        folderId: Uuid?,
        explicitLibraryRootId: Uuid? = null,
    ): Boolean {
        if (folderId == null) return false
        val libRoot = libraryRootId(state, explicitLibraryRootId) ?: return false
        return isFolderDescendantOrSelf(state.folders, libRoot, folderId)
    }

    /** True when [item] resides inside the read-only Library subtree. */
    fun isLibraryItem(
        state: InventoryState,
        item: InventoryItem,
        explicitLibraryRootId: Uuid? = null,
    ): Boolean = isLibraryFolder(state, item.parentId, explicitLibraryRootId)

    /** True when [node] is a top-level Library root node (used by [filterInventoryTreeByTab]). */
    fun isLibraryRootNode(node: InventoryTreeNode): Boolean =
        node.folder.name.equals("Library", ignoreCase = true) &&
            (node.folder.parentId == null || node.folder.parentId == Uuid.ZERO)

    /**
     * Resolve a writable personal inventory folder to receive an auto-copied
     * Library item before wearing/attaching. Prefers Clothing for wearables,
     * Objects for attachments/objects, and falls back to [InventoryState.rootId].
     */
    fun resolvePersonalCopyDestination(state: InventoryState, item: InventoryItem): Uuid? {
        val personalRoot = state.rootId ?: return null
        val desiredType = when (item.assetType) {
            PcInventoryActionLogic.ASSET_CLOTHING,
            PcInventoryActionLogic.ASSET_BODY_PART,
            -> FOLDER_TYPE_CLOTHING
            PcInventoryActionLogic.ASSET_OBJECT -> FOLDER_TYPE_OBJECT
            PcInventoryActionLogic.ASSET_NOTECARD -> FOLDER_TYPE_NOTECARD
            else -> -1
        }
        if (desiredType >= 0) {
            val match = state.folders.values.firstOrNull { folder ->
                folder.typeDefault == desiredType &&
                    isFolderDescendantOrSelf(state.folders, personalRoot, folder.id)
            }
            if (match != null) return match.id
        }
        return personalRoot
    }
}

// ---------------------------------------------------------------------------
// Find Original link resolution
// ---------------------------------------------------------------------------

sealed class PcFindOriginalResult {
    data class FoundItem(
        val targetItem: InventoryItem,
        val folderPath: List<Uuid>,
    ) : PcFindOriginalResult()

    data class FoundFolder(
        val targetFolder: InventoryFolder,
        val folderPath: List<Uuid>,
    ) : PcFindOriginalResult()

    data class BrokenLink(val reason: String) : PcFindOriginalResult()

    data object NotALink : PcFindOriginalResult()
}

object PcFindOriginalLogic {

    fun isLink(item: InventoryItem): Boolean =
        item.assetType == ASSET_LINK || item.assetType == ASSET_LINK_FOLDER

    /**
     * Resolve a link item (`ASSET_LINK` = 24 or `ASSET_LINK_FOLDER` = 25) to its
     * underlying inventory item or folder, returning the ordered root-to-target
     * folder UUID path so the Swing tree can expand every ancestor deterministically.
     */
    fun resolveFindOriginal(state: InventoryState, item: InventoryItem): PcFindOriginalResult {
        if (!isLink(item)) return PcFindOriginalResult.NotALink
        val targetId = item.assetId
            ?: return PcFindOriginalResult.BrokenLink("Link \"${item.name}\" has no target UUID.")
        if (targetId == Uuid.ZERO) {
            return PcFindOriginalResult.BrokenLink("Link \"${item.name}\" points to an empty UUID.")
        }

        if (item.assetType == ASSET_LINK_FOLDER) {
            val folder = state.folders[targetId]
                ?: return PcFindOriginalResult.BrokenLink("Target folder for \"${item.name}\" is not loaded or was deleted.")
            return PcFindOriginalResult.FoundFolder(folder, folderAncestorPath(state.folders, folder.id))
        }

        // ASSET_LINK: assetId holds the original InventoryItem.id (or folder id in legacy links).
        val allItems = state.items.values.asSequence().flatten()
        val targetItem = allItems.firstOrNull { it.id == targetId && !isLink(it) }
            ?: allItems.firstOrNull { it.id == targetId }
        if (targetItem != null) {
            return PcFindOriginalResult.FoundItem(
                targetItem = targetItem,
                folderPath = folderAncestorPath(state.folders, targetItem.parentId),
            )
        }
        val fallbackFolder = state.folders[targetId]
        if (fallbackFolder != null) {
            return PcFindOriginalResult.FoundFolder(
                targetFolder = fallbackFolder,
                folderPath = folderAncestorPath(state.folders, fallbackFolder.id),
            )
        }
        return PcFindOriginalResult.BrokenLink(
            "Original item for \"${item.name}\" could not be found in loaded inventory (fetch its parent folder or it may have been deleted).",
        )
    }

    /** Compute root-to-leaf ancestor path for [folderId], cycle-guarded. */
    fun folderAncestorPath(folders: Map<Uuid, InventoryFolder>, folderId: Uuid): List<Uuid> {
        val reversed = ArrayList<Uuid>()
        val seen = HashSet<Uuid>()
        var cur: Uuid? = folderId
        while (cur != null && cur != Uuid.ZERO && seen.add(cur)) {
            if (cur in folders) reversed += cur
            cur = folders[cur]?.parentId
        }
        reversed.reverse()
        return reversed
    }
}

// ---------------------------------------------------------------------------
// Inventory Share validation & search
// ---------------------------------------------------------------------------

sealed class PcShareValidation {
    data class Allowed(val requiresNoCopyConfirmation: Boolean) : PcShareValidation()
    data class Blocked(val reason: String) : PcShareValidation()
}

object PcShareValidator {

    /**
     * Validate whether [item] may be shared with [recipientId].
     * Blocks links, non-transferable items, trashed items, and zero/self recipients.
     * Flags no-copy items so the UI requires explicit confirmation before sending.
     */
    fun validateShareItem(
        item: InventoryItem,
        recipientId: Uuid?,
        selfId: Uuid?,
        state: InventoryState,
    ): PcShareValidation {
        if (recipientId == null || recipientId == Uuid.ZERO) {
            return PcShareValidation.Blocked("Select a recipient before sharing.")
        }
        if (selfId != null && recipientId == selfId) {
            return PcShareValidation.Blocked("You cannot share an inventory item with yourself.")
        }
        if (PcFindOriginalLogic.isLink(item)) {
            return PcShareValidation.Blocked("Inventory links cannot be shared directly — use Find Original first.")
        }
        if (isInTrash(state, item.parentId)) {
            return PcShareValidation.Blocked("Items in Trash cannot be shared.")
        }
        val canTransfer = (item.ownerMask and PERM_TRANSFER) != 0
        if (!canTransfer) {
            return PcShareValidation.Blocked("\"${item.name}\" is No-Transfer and cannot be shared.")
        }
        val isNoCopy = (item.ownerMask and PERM_COPY) == 0
        return PcShareValidation.Allowed(requiresNoCopyConfirmation = isNoCopy)
    }

    fun isInTrash(state: InventoryState, folderId: Uuid): Boolean {
        val trashFolder = state.folders.values.firstOrNull {
            it.typeDefault == FOLDER_TYPE_TRASH || it.name.equals("Trash", ignoreCase = true)
        } ?: return false
        return isFolderDescendantOrSelf(state.folders, trashFolder.id, folderId)
    }

    /**
     * Search shareable items matching [query] across item name, description,
     * item UUID, asset UUID, and creator UUID (matching Android PR #1164).
     */
    fun filterShareableItems(
        items: Collection<InventoryItem>,
        query: String,
        onlyTransferable: Boolean = false,
    ): List<InventoryItem> {
        val needle = query.trim()
        return items.asSequence()
            .filter { !PcFindOriginalLogic.isLink(it) }
            .filter { !onlyTransferable || (it.ownerMask and PERM_TRANSFER) != 0 }
            .filter { item ->
                if (needle.isEmpty()) true
                else {
                    item.name.contains(needle, ignoreCase = true) ||
                        item.description.contains(needle, ignoreCase = true) ||
                        item.id.toString().contains(needle, ignoreCase = true) ||
                        (item.assetId?.toString()?.contains(needle, ignoreCase = true) == true) ||
                        (item.creatorId != Uuid.ZERO && item.creatorId.toString().contains(needle, ignoreCase = true))
                }
            }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
            .toList()
    }
}

// ---------------------------------------------------------------------------
// Notecard reader & embedded attachment parser
// ---------------------------------------------------------------------------

data class PcNotecardAttachment(
    val index: Int,
    val name: String,
    val assetType: Int,
    val itemId: Uuid,
    val assetId: Uuid?,
    val description: String = "",
)

data class PcNotecardDocument(
    val item: InventoryItem,
    val bodyText: String,
    val attachments: List<PcNotecardAttachment>,
)

object PcNotecardParser {

    /**
     * Decode a Linden text v2 notecard payload into body text (via
     * [PcNotecardEncoder.extractBodyText]) plus any embedded inventory
     * attachments listed inside `LLEmbeddedItems version 1`.
     */
    fun parse(item: InventoryItem, rawBytes: ByteArray): PcNotecardDocument {
        val body = PcNotecardEncoder.extractBodyText(rawBytes)
        val attachments = parseEmbeddedAttachments(rawBytes)
        return PcNotecardDocument(item = item, bodyText = body, attachments = attachments)
    }

    /** Parse `inv_item` blocks inside `LLEmbeddedItems version 1`. */
    fun parseEmbeddedAttachments(rawBytes: ByteArray): List<PcNotecardAttachment> {
        if (rawBytes.isEmpty()) return emptyList()
        val text = rawBytes.toString(Charsets.UTF_8)
        val embeddedStart = text.indexOf("LLEmbeddedItems")
        if (embeddedStart < 0) return emptyList()
        val textLenIdx = text.indexOf("Text length", startIndex = embeddedStart)
        val headerSlice = if (textLenIdx > embeddedStart) {
            text.substring(embeddedStart, textLenIdx)
        } else {
            text.substring(embeddedStart)
        }

        val out = ArrayList<PcNotecardAttachment>()
        val lines = headerSlice.lineSequence().map { it.trim() }.toList()
        var i = 0
        var idx = 0
        while (i < lines.size) {
            if (lines[i].startsWith("inv_item")) {
                var itemId = Uuid.ZERO
                var assetId: Uuid? = null
                var name = ""
                var desc = ""
                var assetType = PcInventoryActionLogic.ASSET_OBJECT
                var depth = 0
                i++
                while (i < lines.size) {
                    val line = lines[i]
                    if (line == "{") {
                        depth++
                    } else if (line == "}") {
                        depth--
                        if (depth <= 0) {
                            i++
                            break
                        }
                    } else if (line.startsWith("item_id")) {
                        val raw = line.removePrefix("item_id").trim()
                        runCatching { Uuid.parse(raw) }.getOrNull()?.let { itemId = it }
                    } else if (line.startsWith("asset_id")) {
                        val raw = line.removePrefix("asset_id").trim()
                        assetId = runCatching { Uuid.parse(raw) }.getOrNull()?.takeIf { it != Uuid.ZERO }
                    } else if (line.startsWith("name")) {
                        name = line.removePrefix("name").trim().removeSuffix("|").trim()
                    } else if (line.startsWith("desc")) {
                        desc = line.removePrefix("desc").trim().removeSuffix("|").trim()
                    } else if (line.startsWith("type")) {
                        assetType = parseAssetTypeToken(line.removePrefix("type").trim())
                    }
                    i++
                }
                if (name.isNotBlank() || itemId != Uuid.ZERO) {
                    out += PcNotecardAttachment(
                        index = idx++,
                        name = name.ifBlank { "Embedded item #${idx}" },
                        assetType = assetType,
                        itemId = if (itemId != Uuid.ZERO) itemId else (assetId ?: Uuid.ZERO),
                        assetId = assetId,
                        description = desc,
                    )
                }
            } else {
                i++
            }
        }
        return out
    }

    private fun parseAssetTypeToken(token: String): Int {
        token.toIntOrNull()?.let { return it }
        return when (token.lowercase()) {
            "texture" -> PcInventoryActionLogic.ASSET_TEXTURE
            "sound" -> ASSET_SOUND
            "landmark" -> PcInventoryActionLogic.ASSET_LANDMARK
            "clothing" -> PcInventoryActionLogic.ASSET_CLOTHING
            "object" -> PcInventoryActionLogic.ASSET_OBJECT
            "notecard" -> PcInventoryActionLogic.ASSET_NOTECARD
            "lsltext", "script" -> 10
            "bodypart" -> PcInventoryActionLogic.ASSET_BODY_PART
            "animatn", "animation" -> PcInventoryActionLogic.ASSET_ANIMATION
            "gesture" -> PcInventoryActionLogic.ASSET_GESTURE
            else -> PcInventoryActionLogic.ASSET_OBJECT
        }
    }
}
