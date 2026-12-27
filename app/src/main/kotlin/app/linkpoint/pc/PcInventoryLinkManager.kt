package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import kotlinx.coroutines.CancellationException

/**
 * Pure JVM reverse-link scanner, broken-link classifier, wearable layer-order
 * token preserver, and safe create-before-delete bulk replacement coordinator
 * mirroring Android's `InventoryLinkManager.kt`.
 *
 * Guardrails:
 * - Always skips Current Outfit Folder (`FT_CURRENT_OUTFIT = 46`), Library,
 *   and Trash entries across scans, bulk replacement, and bulk deletion.
 * - Never flags an unresolved link as [PcBrokenLinkReason.TARGET_MISSING]
 *   unless [crawlComplete] is true.
 * - Always creates replacement links in each folder BEFORE deleting old links
 *   in that folder, and aborts deletion in that folder if link creation fails
 *   or returns invalid/zero UUIDs.
 */

enum class PcBrokenLinkScope(val label: String) {
    MY_OUTFITS("My Outfits"),
    ALL_INVENTORY("All Inventory"),
}

enum class PcBrokenLinkReason(val label: String) {
    MISSING_TARGET_ID("Missing target UUID"),
    ZERO_TARGET_ID("Empty target UUID"),
    TARGET_MISSING("Target deleted or missing"),
    TARGET_IN_TRASH("Target is in Trash"),
    CIRCULAR_LINK("Circular link reference"),
}

data class PcLinkEntry(
    val linkItem: InventoryItem,
    val folderId: Uuid,
    val folderName: String,
    val folderPath: String,
    val targetId: Uuid?,
    val reason: PcBrokenLinkReason? = null,
)

enum class PcLinkBulkPhase {
    CREATING_LINKS,
    DELETING_LINKS,
    COMPLETE,
}

data class PcLinkBulkProgress(
    val phase: PcLinkBulkPhase,
    val completed: Int,
    val total: Int,
    val currentFolderName: String = "",
    val currentItemName: String = "",
)

data class PcLinkBulkOperationResult(
    val succeeded: Int,
    val failed: Int,
    val skipped: Int,
    val cancelled: Boolean,
    val errors: List<String> = emptyList(),
)

/**
 * Preserves Second Life stackable wearable layer-order tokens (`@<type><layer>`,
 * e.g. `@00`, `@40`, `@52`, `@130`) stored in outfit link descriptions.
 */
object PcWearableLayerToken {
    private val TOKEN_REGEX = Regex("""@\d{2,4}""")

    fun extractToken(description: String): String? =
        TOKEN_REGEX.find(description)?.value

    /**
     * Merge any `@<type><layer>` token from [oldLinkDescription] onto
     * [replacementDescription] without duplicating an identical token.
     */
    fun preserveLayerToken(oldLinkDescription: String, replacementDescription: String): String {
        val token = extractToken(oldLinkDescription) ?: return replacementDescription
        if (replacementDescription.contains(token)) return replacementDescription
        val cleaned = replacementDescription.trim()
        return if (cleaned.isEmpty()) token else "$cleaned $token"
    }
}

object PcInventoryLinkScanner {

    private const val MAX_CHAIN_HOPS = 8

    /** True when [folderId] is excluded from link scans and bulk mutations (COF, Library, or Trash). */
    fun isExcludedFolder(state: InventoryState, folderId: Uuid): Boolean =
        PcInventoryClipboardPolicy.isCurrentOutfitFolder(state, folderId) ||
            PcLibraryLogic.isLibraryFolder(state, folderId) ||
            PcInventoryClipboardPolicy.isInTrash(state, folderId)

    /**
     * Find all `ASSET_LINK` entries pointing to [targetItemId] across inventory,
     * excluding Current Outfit Folder, Library, and Trash.
     */
    fun findAllLinks(
        state: InventoryState,
        targetItemId: Uuid,
    ): List<PcLinkEntry> {
        if (targetItemId == Uuid.ZERO) return emptyList()
        val out = ArrayList<PcLinkEntry>()
        for ((folderId, items) in state.items) {
            if (isExcludedFolder(state, folderId)) continue
            val folderName = state.folders[folderId]?.name?.ifBlank { folderId.toString() } ?: folderId.toString()
            val folderPath = folderDisplayPath(state, folderId)
            for (item in items) {
                if (item.assetType != ASSET_LINK) continue
                if (item.assetId == targetItemId) {
                    out += PcLinkEntry(
                        linkItem = item,
                        folderId = folderId,
                        folderName = folderName,
                        folderPath = folderPath,
                        targetId = item.assetId,
                        reason = null,
                    )
                }
            }
        }
        return out.sortedWith(compareBy({ it.folderPath.lowercase() }, { it.linkItem.name.lowercase() }, { it.linkItem.id.toString() }))
    }

    /**
     * Scan [scope] (`MY_OUTFITS` or `ALL_INVENTORY`) for broken `ASSET_LINK` entries,
     * skipping Current Outfit Folder, Library, and Trash.
     *
     * Guardrail: an unresolved link is NEVER flagged as [PcBrokenLinkReason.TARGET_MISSING]
     * unless [crawlComplete] is true.
     */
    fun findBrokenLinks(
        state: InventoryState,
        scope: PcBrokenLinkScope,
        crawlComplete: Boolean,
    ): List<PcLinkEntry> {
        val allowedFolderIds: Set<Uuid>? = when (scope) {
            PcBrokenLinkScope.MY_OUTFITS -> {
                val outfitsRoot = PcOutfitLookbookModel.outfitsRoot(state) ?: return emptyList()
                state.folders.keys.filterTo(HashSet()) { id ->
                    isFolderDescendantOrSelf(state.folders, outfitsRoot.id, id)
                }
            }
            PcBrokenLinkScope.ALL_INVENTORY -> null
        }

        val itemIndex = HashMap<Uuid, InventoryItem>()
        for (list in state.items.values) {
            for (item in list) {
                itemIndex[item.id] = item
            }
        }

        val out = ArrayList<PcLinkEntry>()
        for ((folderId, items) in state.items) {
            if (allowedFolderIds != null && folderId !in allowedFolderIds) continue
            if (isExcludedFolder(state, folderId)) continue
            val folderName = state.folders[folderId]?.name?.ifBlank { folderId.toString() } ?: folderId.toString()
            val folderPath = folderDisplayPath(state, folderId)
            for (item in items) {
                if (item.assetType != ASSET_LINK) continue
                val reason = classifyLink(state, itemIndex, item, crawlComplete) ?: continue
                out += PcLinkEntry(
                    linkItem = item,
                    folderId = folderId,
                    folderName = folderName,
                    folderPath = folderPath,
                    targetId = item.assetId,
                    reason = reason,
                )
            }
        }
        return out.sortedWith(compareBy({ it.folderPath.lowercase() }, { it.linkItem.name.lowercase() }, { it.linkItem.id.toString() }))
    }

    private fun classifyLink(
        state: InventoryState,
        itemIndex: Map<Uuid, InventoryItem>,
        link: InventoryItem,
        crawlComplete: Boolean,
    ): PcBrokenLinkReason? {
        val initialTarget = link.assetId ?: return PcBrokenLinkReason.MISSING_TARGET_ID
        if (initialTarget == Uuid.ZERO) return PcBrokenLinkReason.ZERO_TARGET_ID

        val visited = HashSet<Uuid>()
        visited += link.id
        var currentTarget = initialTarget
        var hops = 0
        while (hops < MAX_CHAIN_HOPS) {
            if (!visited.add(currentTarget)) return PcBrokenLinkReason.CIRCULAR_LINK
            val resolved = itemIndex[currentTarget]
            if (resolved == null) {
                // Legacy folder link or unloaded target
                if (currentTarget in state.folders) {
                    return if (PcInventoryClipboardPolicy.isInTrash(state, currentTarget)) {
                        PcBrokenLinkReason.TARGET_IN_TRASH
                    } else {
                        null
                    }
                }
                return if (crawlComplete) PcBrokenLinkReason.TARGET_MISSING else null
            }
            if (PcInventoryClipboardPolicy.isInTrash(state, resolved.parentId)) {
                return PcBrokenLinkReason.TARGET_IN_TRASH
            }
            if (resolved.assetType == ASSET_LINK) {
                val nextTarget = resolved.assetId ?: return PcBrokenLinkReason.MISSING_TARGET_ID
                if (nextTarget == Uuid.ZERO) return PcBrokenLinkReason.ZERO_TARGET_ID
                currentTarget = nextTarget
                hops++
                continue
            }
            return null
        }
        return PcBrokenLinkReason.CIRCULAR_LINK
    }

    private fun folderDisplayPath(state: InventoryState, folderId: Uuid): String {
        val path = PcFindOriginalLogic.folderAncestorPath(state.folders, folderId)
        if (path.isEmpty()) return state.folders[folderId]?.name ?: folderId.toString()
        return path.mapNotNull { id -> state.folders[id]?.name?.takeIf { it.isNotBlank() } }
            .joinToString(" / ")
            .ifBlank { folderId.toString() }
    }
}

class PcInventoryLinkManagerCoordinator(
    private val aisSession: PcInventoryAisSession,
) {
    /**
     * Replace [entries] with links to [replacementItem], grouped by folder.
     *
     * Safety invariants:
     * 1. Skips Current Outfit Folder, Library, and Trash entries.
     * 2. Creates replacement links in each folder BEFORE deleting old links in that folder.
     * 3. Preserves stackable wearable `@<type><layer>` tokens from each old link's description.
     * 4. Validates that AISv3 returned valid non-zero created link UUIDs before deleting old links.
     * 5. Checks [isCancelled] between folders.
     */
    suspend fun replaceLinks(
        entries: List<PcLinkEntry>,
        replacementItem: InventoryItem,
        onProgress: (PcLinkBulkProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): PcLinkBulkOperationResult {
        val state = aisSession.inventory
        if (!PcInventoryClipboardPolicy.canCreateLinkTo(state, replacementItem) ||
            PcFindOriginalLogic.isLink(replacementItem)
        ) {
            return PcLinkBulkOperationResult(
                succeeded = 0,
                failed = entries.size,
                skipped = 0,
                cancelled = false,
                errors = listOf("Replacement item \"${replacementItem.name}\" cannot be linked."),
            )
        }

        val eligible = ArrayList<PcLinkEntry>()
        var skipped = 0
        for (entry in entries) {
            if (PcInventoryLinkScanner.isExcludedFolder(state, entry.folderId)) {
                skipped++
            } else {
                eligible += entry
            }
        }
        if (eligible.isEmpty()) {
            return PcLinkBulkOperationResult(0, 0, skipped, cancelled = false)
        }

        val byFolder = eligible.groupBy { it.folderId }
        val total = eligible.size
        var completed = 0
        var succeeded = 0
        var failed = 0
        val errors = ArrayList<String>()

        for ((folderId, folderEntries) in byFolder) {
            if (isCancelled()) {
                return PcLinkBulkOperationResult(succeeded, failed, skipped, cancelled = true, errors = errors)
            }
            val folderName = folderEntries.first().folderName
            onProgress(
                PcLinkBulkProgress(
                    phase = PcLinkBulkPhase.CREATING_LINKS,
                    completed = completed,
                    total = total,
                    currentFolderName = folderName,
                    currentItemName = replacementItem.name,
                ),
            )

            val payloads = folderEntries.map { oldEntry ->
                val preservedDesc = PcWearableLayerToken.preserveLayerToken(
                    oldLinkDescription = oldEntry.linkItem.description,
                    replacementDescription = replacementItem.description,
                )
                PcInventoryPasteLinkPayload(
                    linkedId = replacementItem.id,
                    assetType = ASSET_LINK,
                    invType = replacementItem.invType,
                    name = replacementItem.name,
                    description = preservedDesc,
                )
            }

            val createRes = try {
                aisSession.createLinksBatch(folderId, payloads)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            val created = createRes.getOrNull()
            val validCreatedCount = created?.createdIds?.count { PcAisProtocol.isValidCreatedAisLinkId(it) } ?: 0
            if (createRes.isFailure || validCreatedCount < folderEntries.size) {
                failed += folderEntries.size
                completed += folderEntries.size
                val reason = createRes.exceptionOrNull()?.message
                    ?: "AISv3 returned only $validCreatedCount/${folderEntries.size} valid link UUID(s); old links preserved."
                errors += "$folderName: $reason"
                continue
            }

            // Creation succeeded: now delete the old links in this folder.
            onProgress(
                PcLinkBulkProgress(
                    phase = PcLinkBulkPhase.DELETING_LINKS,
                    completed = completed,
                    total = total,
                    currentFolderName = folderName,
                    currentItemName = folderEntries.first().linkItem.name,
                ),
            )
            val oldIds = folderEntries.map { it.linkItem.id }
            val deleteRes = try {
                aisSession.deleteLinksBatch(oldIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            deleteRes.onSuccess { del ->
                succeeded += del.deletedIds.size
                failed += del.failedIds.size
                errors += del.errors.map { "$folderName: $it" }
            }.onFailure { err ->
                failed += oldIds.size
                errors += "$folderName: created new links, but failed deleting old links: ${err.message}"
            }
            completed += folderEntries.size
            runCatching { aisSession.fetchFolder(folderId) }
        }

        onProgress(PcLinkBulkProgress(PcLinkBulkPhase.COMPLETE, completed, total))
        return PcLinkBulkOperationResult(succeeded, failed, skipped, cancelled = false, errors = errors)
    }

    /**
     * Delete confirmed broken links in batches, skipping Current Outfit Folder,
     * Library, and Trash entries, with progress reporting and cancellation.
     */
    suspend fun deleteBrokenLinks(
        entries: List<PcLinkEntry>,
        onProgress: (PcLinkBulkProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): PcLinkBulkOperationResult {
        val state = aisSession.inventory
        val eligible = ArrayList<PcLinkEntry>()
        var skipped = 0
        for (entry in entries) {
            if (PcInventoryLinkScanner.isExcludedFolder(state, entry.folderId)) {
                skipped++
            } else {
                eligible += entry
            }
        }
        if (eligible.isEmpty()) {
            return PcLinkBulkOperationResult(0, 0, skipped, cancelled = false)
        }

        val byFolder = eligible.groupBy { it.folderId }
        val total = eligible.size
        var completed = 0
        var succeeded = 0
        var failed = 0
        val errors = ArrayList<String>()

        for ((folderId, folderEntries) in byFolder) {
            if (isCancelled()) {
                return PcLinkBulkOperationResult(succeeded, failed, skipped, cancelled = true, errors = errors)
            }
            val folderName = folderEntries.first().folderName
            onProgress(
                PcLinkBulkProgress(
                    phase = PcLinkBulkPhase.DELETING_LINKS,
                    completed = completed,
                    total = total,
                    currentFolderName = folderName,
                    currentItemName = folderEntries.first().linkItem.name,
                ),
            )
            val ids = folderEntries.map { it.linkItem.id }
            val delRes = try {
                aisSession.deleteLinksBatch(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            delRes.onSuccess { del ->
                succeeded += del.deletedIds.size
                failed += del.failedIds.size
                errors += del.errors.map { "$folderName: $it" }
            }.onFailure { err ->
                failed += ids.size
                errors += "$folderName: ${err.message ?: err.javaClass.simpleName}"
            }
            completed += folderEntries.size
            runCatching { aisSession.fetchFolder(folderId) }
        }

        onProgress(PcLinkBulkProgress(PcLinkBulkPhase.COMPLETE, completed, total))
        return PcLinkBulkOperationResult(succeeded, failed, skipped, cancelled = false, errors = errors)
    }
}
