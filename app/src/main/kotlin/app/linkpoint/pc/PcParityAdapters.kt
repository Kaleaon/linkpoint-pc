package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.AppearanceTextures
import app.linkpoint.core.scene.BakedTexture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Testable PC desktop adapter contracts (following the [PcUnpackSession]
 * pattern in [PcInventoryShoppingTools.kt]) decoupling Swing panels and
 * dialogs from [ViewerSession] so every workflow is verified deterministically
 * in `--selftest` against fake sessions, while live adapters wire every
 * existing `linkpoint-base` verb and report honest surface errors for
 * base-owed verbs not yet exported by the pinned `linkpoint-base` commit.
 */

class PcBaseSurfaceMissing(feature: String) : IllegalStateException(
    "$feature requires a linkpoint-base protocol surface that is not exported by the pinned core yet.",
)

// ---------------------------------------------------------------------------
// 1. Outfits adapter contract
// ---------------------------------------------------------------------------

interface PcOutfitsSession {
    val connected: Boolean
    val wearables: List<WearableEntry>
    val inventory: InventoryState
    val cofVersion: Int
    val reconciler: PcAttachmentStateReconciler

    suspend fun wearOutfit(folderId: Uuid, replace: Boolean): Result<String>
    suspend fun wearItem(item: InventoryItem, replace: Boolean): Result<String>
    suspend fun takeOffWearable(itemId: Uuid): Result<Unit>
    suspend fun attachItem(item: InventoryItem, point: Int = 0): Result<Unit>
    suspend fun detachItem(itemId: Uuid): Result<Unit>
    suspend fun removeFromOutfit(folderId: Uuid, itemIds: List<Uuid>): Result<Int>
    suspend fun fetchFolder(folderId: Uuid)
}

// ---------------------------------------------------------------------------
// 2. BoM Layer Manager adapter contract
// ---------------------------------------------------------------------------

interface PcBomSession {
    val wearables: List<WearableEntry>
    val textures: AppearanceTextures
    val inventory: InventoryState

    fun channelDiagnostics(): List<PcBomChannelDiagnostic>
    fun layersForChannel(channel: BakedTexture): List<PcBomLayerEntry>
    suspend fun moveLayer(channel: BakedTexture, itemId: Uuid, delta: Int): Result<List<PcBomLayerEntry>>
    suspend fun removeLayer(itemId: Uuid): Result<Unit>
    suspend fun addWardrobeLayer(item: InventoryItem): Result<Unit>
}

// ---------------------------------------------------------------------------
// 3. Appearance Studio adapter contract
// ---------------------------------------------------------------------------

interface PcAppearanceSession {
    val wearablesLoaded: Boolean
    val visualParamWeights: Map<Int, Float>
    val hoverHeight: Float

    suspend fun saveVisualParams(weights: Map<Int, Float>, hoverHeight: Float): Result<Unit>
}

// ---------------------------------------------------------------------------
// 4. Inventory Actions & Notecard adapter contract
// ---------------------------------------------------------------------------

interface PcInventoryActionsSession {
    val connected: Boolean
    val inventory: InventoryState

    suspend fun teleportToLandmark(item: InventoryItem): Result<Unit>
    suspend fun playGesture(item: InventoryItem): Result<Boolean>
    suspend fun startAnimation(assetId: Uuid): Result<Unit>
    suspend fun stopAnimation(assetId: Uuid): Result<Unit>
    suspend fun wearOrAddItem(item: InventoryItem, replace: Boolean): Result<String>
    suspend fun attachItem(item: InventoryItem, point: Int = 0): Result<Unit>
    suspend fun detachItem(itemId: Uuid): Result<Unit>
    suspend fun rezItem(item: InventoryItem): Result<Unit>
    suspend fun fetchNotecard(item: InventoryItem): Result<PcNotecardDocument>
    suspend fun createNotecard(folderId: Uuid, name: String, body: String): Result<Uuid>
    suspend fun saveNotecard(item: InventoryItem, body: String): Result<Uuid>
    suspend fun copyEmbeddedAttachment(attachment: PcNotecardAttachment, targetFolderId: Uuid): Result<Unit>
}

// ---------------------------------------------------------------------------
// 5. Inventory Share adapter contract
// ---------------------------------------------------------------------------

interface PcShareSession {
    val connected: Boolean
    val selfId: Uuid?
    val inventory: InventoryState

    fun friends(): List<Friend>
    suspend fun giveInventory(item: InventoryItem, recipientId: Uuid): Result<Unit>
    suspend fun giveFolder(folder: InventoryFolder, recipientId: Uuid): Result<Unit>
}

// ---------------------------------------------------------------------------
// 6. AISv3 Inventory Links, Batch Copy, and Thumbnail adapter contract
// ---------------------------------------------------------------------------

data class PcBatchCopyResult(
    val copiedCount: Int,
    val failedIds: List<Uuid> = emptyList(),
    val errors: List<String> = emptyList(),
)

data class PcBatchLinkResult(
    val createdIds: List<Uuid>,
    val requestedCount: Int,
)

data class PcBatchDeleteResult(
    val deletedIds: List<Uuid>,
    val failedIds: List<Uuid> = emptyList(),
    val errors: List<String> = emptyList(),
)

interface PcInventoryAisSession {
    val connected: Boolean
    val hasAisCapability: Boolean
    val inventory: InventoryState

    suspend fun copyItemsBatch(itemIds: List<Uuid>, targetFolderId: Uuid): Result<PcBatchCopyResult>
    suspend fun createLinksBatch(
        targetFolderId: Uuid,
        payloads: List<PcInventoryPasteLinkPayload>,
    ): Result<PcBatchLinkResult>
    suspend fun deleteLinksBatch(linkIds: List<Uuid>): Result<PcBatchDeleteResult>
    suspend fun updateItemThumbnail(itemId: Uuid, thumbnailAssetId: Uuid?): Result<Uuid?>
    suspend fun updateFolderThumbnail(folderId: Uuid, thumbnailAssetId: Uuid?): Result<Uuid?>
    suspend fun fetchFolder(folderId: Uuid)
}

// ---------------------------------------------------------------------------
// Live ViewerSession adapters
// ---------------------------------------------------------------------------

class PcOutfitsSessionAdapter(
    private val session: ViewerSession,
    override val reconciler: PcAttachmentStateReconciler = PcAttachmentStateReconciler(),
) : PcOutfitsSession {

    private val swapMutex = Mutex()

    override val connected: Boolean
        get() = session.state.value == ConnectionState.CONNECTED
    override val wearables: List<WearableEntry>
        get() = session.ownAppearance.wearables.value
    override val inventory: InventoryState
        get() = session.inventory.value
    override val cofVersion: Int
        get() = session.ownAppearance.cofVersion

    override suspend fun wearOutfit(folderId: Uuid, replace: Boolean): Result<String> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            val inv = session.inventory.value
            if (folderId !in inv.loaded) {
                session.fetchInventoryFolder(folderId)
            }
            val updatedInv = session.inventory.value
            val folderName = updatedInv.folders[folderId]?.name ?: folderId.toString()
            val rows = PcOutfitLookbookModel.outfitContents(
                state = updatedInv,
                folderId = folderId,
                wornWearableIds = wearables.map { it.itemId }.toSet(),
                attachedItemIds = reconciler.snapshot().attachments.keys,
            )
            if (rows.isEmpty()) {
                return@withLock Result.failure(IllegalStateException("Outfit \"$folderName\" has no items loaded."))
            }

            val newWearables = if (replace) mutableListOf() else wearables.toMutableList()
            val attachmentsToRez = mutableListOf<Messages.RezAttachment>()
            val attachPairs = mutableListOf<Pair<Uuid, Int>>()
            val ownerId = session.selfId ?: Uuid.ZERO

            for (row in rows) {
                val item = row.resolvedTarget ?: row.entryItem
                val targetId = item.id
                if (row.isWearable) {
                    val assetId = item.assetId ?: continue
                    val wType = item.flags and 0xFF
                    if (replace) {
                        newWearables.removeAll { it.wearableType == wType }
                    }
                    newWearables.removeAll { it.itemId == targetId }
                    newWearables += WearableEntry(targetId, assetId, wType)
                } else if (row.isAttachment) {
                    attachmentsToRez += Messages.RezAttachment(
                        itemId = targetId,
                        ownerId = ownerId,
                        point = 0,
                        itemFlags = item.flags.toLong() and 0xFFFFFFFFL,
                        groupMask = item.groupMask.toLong() and 0xFFFFFFFFL,
                        everyoneMask = item.everyoneMask.toLong() and 0xFFFFFFFFL,
                        nextOwnerMask = item.nextOwnerMask.toLong() and 0xFFFFFFFFL,
                        name = item.name,
                        description = item.description,
                    )
                    attachPairs += targetId to 0
                }
            }

            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(newWearables, nextCof)
            if (attachmentsToRez.isNotEmpty()) {
                session.rezAttachments(attachmentsToRez, firstDetachAll = replace)
            }
            reconciler.reconcileBatchOutfit(attachPairs, replace = replace)

            val verb = if (replace) "Wore" else "Added"
            Result.success("$verb outfit \"$folderName\" (${newWearables.size} wearable(s), ${attachmentsToRez.size} attachment(s)).")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun wearItem(item: InventoryItem, replace: Boolean): Result<String> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            val inv = session.inventory.value
            val effectiveItem = if (PcFindOriginalLogic.isLink(item)) {
                (PcFindOriginalLogic.resolveFindOriginal(inv, item) as? PcFindOriginalResult.FoundItem)?.targetItem ?: item
            } else {
                item
            }
            var copiedNotice = ""
            if (PcLibraryLogic.isLibraryItem(inv, effectiveItem)) {
                val dest = PcLibraryLogic.resolvePersonalCopyDestination(inv, effectiveItem)
                    ?: return@withLock Result.failure(IllegalStateException("Personal inventory root is not loaded yet."))
                session.copyInventoryItem(effectiveItem.id, dest)
                copiedNotice = " (copied from Library to personal inventory)"
            }
            if (effectiveItem.assetType == PcInventoryActionLogic.ASSET_OBJECT) {
                attachItemInternal(effectiveItem, point = 0, replace = replace)
                val verb = if (replace) "Wore" else "Added"
                return@withLock Result.success("$verb attachment \"${effectiveItem.name}\"$copiedNotice.")
            }
            val assetId = effectiveItem.assetId
                ?: return@withLock Result.failure(IllegalStateException("Item \"${effectiveItem.name}\" has no asset UUID."))
            val wType = effectiveItem.flags and 0xFF
            val updated = wearables.toMutableList()
            if (replace) {
                updated.removeAll { it.wearableType == wType }
            }
            updated.removeAll { it.itemId == effectiveItem.id }
            updated += WearableEntry(effectiveItem.id, assetId, wType)
            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(updated, nextCof)
            val verb = if (replace) "Wore" else "Added"
            Result.success("$verb \"${effectiveItem.name}\"$copiedNotice.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun takeOffWearable(itemId: Uuid): Result<Unit> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            val updated = wearables.filterNot { it.itemId == itemId }
            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(updated, nextCof)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun attachItem(item: InventoryItem, point: Int): Result<Unit> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            val inv = session.inventory.value
            if (PcLibraryLogic.isLibraryItem(inv, item)) {
                val dest = PcLibraryLogic.resolvePersonalCopyDestination(inv, item)
                if (dest != null) session.copyInventoryItem(item.id, dest)
            }
            attachItemInternal(item, point = point, replace = false)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun attachItemInternal(item: InventoryItem, point: Int, replace: Boolean) {
        val ownerId = session.selfId ?: Uuid.ZERO
        session.rezAttachment(
            Messages.RezAttachment(
                itemId = item.id,
                ownerId = ownerId,
                point = point,
                itemFlags = item.flags.toLong() and 0xFFFFFFFFL,
                groupMask = item.groupMask.toLong() and 0xFFFFFFFFL,
                everyoneMask = item.everyoneMask.toLong() and 0xFFFFFFFFL,
                nextOwnerMask = item.nextOwnerMask.toLong() and 0xFFFFFFFFL,
                name = item.name,
                description = item.description,
            ),
        )
        if (replace) {
            reconciler.reconcileReplace(item.id, point)
        } else {
            reconciler.reconcileAttach(item.id, point)
        }
    }

    override suspend fun detachItem(itemId: Uuid): Result<Unit> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            session.detachAttachment(itemId)
            reconciler.reconcileDetach(itemId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun removeFromOutfit(folderId: Uuid, itemIds: List<Uuid>): Result<Int> = swapMutex.withLock {
        if (!connected) return@withLock Result.failure(IllegalStateException("Not connected to a region."))
        try {
            val folderItems = session.inventory.value.items[folderId].orEmpty()
            val safeLinkIds = PcOutfitLookbookModel.removableLinkIds(folderItems, itemIds.toSet())
            var removed = 0
            for (linkId in safeLinkIds) {
                session.deleteInventoryItem(linkId)
                removed++
            }
            Result.success(removed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchFolder(folderId: Uuid) {
        if (connected) session.fetchInventoryFolder(folderId)
    }
}

class PcBomSessionAdapter(
    private val session: ViewerSession,
) : PcBomSession {
    override val wearables: List<WearableEntry>
        get() = session.ownAppearance.wearables.value
    override val textures: AppearanceTextures
        get() = session.ownAppearance.textures
    override val inventory: InventoryState
        get() = session.inventory.value

    private fun itemNames(): Map<Uuid, String> =
        session.inventory.value.items.values.flatten().associate { it.id to it.name }

    override fun channelDiagnostics(): List<PcBomChannelDiagnostic> =
        PcBomLayerModel.diagnostics(wearables, textures)

    override fun layersForChannel(channel: BakedTexture): List<PcBomLayerEntry> =
        PcBomLayerModel.layersForChannel(channel, wearables, itemNames())

    override suspend fun moveLayer(
        channel: BakedTexture,
        itemId: Uuid,
        delta: Int,
    ): Result<List<PcBomLayerEntry>> {
        if (session.state.value != ConnectionState.CONNECTED) {
            return Result.failure(IllegalStateException("Not connected to a region."))
        }
        return try {
            val reordered = PcBomLayerModel.reorderLayer(wearables, channel, itemId, delta)
            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(reordered, nextCof)
            Result.success(PcBomLayerModel.layersForChannel(channel, reordered, itemNames()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun removeLayer(itemId: Uuid): Result<Unit> {
        if (session.state.value != ConnectionState.CONNECTED) {
            return Result.failure(IllegalStateException("Not connected to a region."))
        }
        return try {
            val updated = wearables.filterNot { it.itemId == itemId }
            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(updated, nextCof)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun addWardrobeLayer(item: InventoryItem): Result<Unit> {
        if (session.state.value != ConnectionState.CONNECTED) {
            return Result.failure(IllegalStateException("Not connected to a region."))
        }
        return try {
            val assetId = item.assetId
                ?: return Result.failure(IllegalStateException("Wardrobe item \"${item.name}\" has no asset UUID."))
            val wType = item.flags and 0xFF
            val updated = wearables.filterNot { it.itemId == item.id } + WearableEntry(item.id, assetId, wType)
            val nextCof = (session.ownAppearance.cofVersion.coerceAtLeast(0)) + 1
            session.ownAppearance.updateAppearanceFromCOF(updated, nextCof)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

class PcAppearanceSessionAdapter(
    private val session: ViewerSession,
) : PcAppearanceSession {
    override val wearablesLoaded: Boolean
        get() = session.ownAppearance.wearablesSerial != null || session.ownAppearance.wearables.value.isNotEmpty()
    override val visualParamWeights: Map<Int, Float>
        get() = session.ownAppearance.visualParamWeights
    override val hoverHeight: Float
        get() = session.ownAppearance.hoverHeight

    override suspend fun saveVisualParams(weights: Map<Int, Float>, hoverHeight: Float): Result<Unit> {
        if (!wearablesLoaded) {
            return Result.failure(IllegalStateException("Active wearables have not finished loading yet."))
        }
        if (session.state.value != ConnectionState.CONNECTED) {
            return Result.failure(IllegalStateException("Not connected to a region."))
        }
        return try {
            session.ownAppearance.visualParamWeights = LinkedHashMap(weights)
            session.ownAppearance.hoverHeight = hoverHeight
            if (!session.ownAppearance.sendAppearance()) {
                return Result.failure(IllegalStateException("Session has no agent ID yet."))
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

class PcInventoryActionsSessionAdapter(
    private val session: ViewerSession,
    private val outfitsAdapter: PcOutfitsSession,
    private val http: Http? = null,
    private val uploadSession: PcAssetUploadSession = UnavailablePcAssetUploadSession,
) : PcInventoryActionsSession {

    override val connected: Boolean
        get() = session.state.value == ConnectionState.CONNECTED
    override val inventory: InventoryState
        get() = session.inventory.value

    override suspend fun teleportToLandmark(item: InventoryItem): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        return try {
            session.teleportToLandmark(item.id)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun playGesture(item: InventoryItem): Result<Boolean> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        return try {
            Result.success(session.playGesture(item.id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun startAnimation(assetId: Uuid): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        return try {
            session.startAnimation(assetId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun stopAnimation(assetId: Uuid): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        return try {
            session.stopAnimation(assetId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun wearOrAddItem(item: InventoryItem, replace: Boolean): Result<String> =
        outfitsAdapter.wearItem(item, replace = replace)

    override suspend fun attachItem(item: InventoryItem, point: Int): Result<Unit> =
        outfitsAdapter.attachItem(item, point = point)

    override suspend fun detachItem(itemId: Uuid): Result<Unit> =
        outfitsAdapter.detachItem(itemId)

    override suspend fun rezItem(item: InventoryItem): Result<Unit> =
        Result.failure(PcBaseSurfaceMissing("rezInventoryItem (in-world RezObject)"))

    override suspend fun fetchNotecard(item: InventoryItem): Result<PcNotecardDocument> {
        val assetId = item.assetId
            ?: return Result.failure(IllegalStateException("Notecard \"${item.name}\" has no asset UUID."))
        val cap = session.capabilities.value["ViewerAsset"]
        val client = http
        if (cap.isNullOrBlank() || client == null) {
            return Result.failure(PcBaseSurfaceMissing("fetchNotecard (ViewerAsset capability unavailable)"))
        }
        return try {
            val sep = if (cap.contains('?')) '&' else '?'
            val url = "${cap}${sep}notecard_id=$assetId"
            val resp = client.get(url, emptyMap(), 30_000)
            if (!resp.ok) {
                return Result.failure(IllegalStateException("Could not fetch notecard (HTTP ${resp.status})."))
            }
            Result.success(PcNotecardParser.parse(item, resp.body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun createNotecard(folderId: Uuid, name: String, body: String): Result<Uuid> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        val encoded = PcNotecardEncoder.encodeLindenTextV2(body)
        return try {
            val javaFolderId = runCatching { UUID.fromString(folderId.toString()) }.getOrNull()
            val uploaded = uploadSession.uploadNotecardAsset(
                name = name.trim().ifEmpty { "New Notecard" }.take(63),
                notecardBytes = encoded,
                targetFolderId = javaFolderId,
            )
            val parsed = Uuid.parse(uploaded.toString())
                ?: return Result.failure(IllegalStateException("Invalid uploaded notecard UUID: $uploaded"))
            Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun saveNotecard(item: InventoryItem, body: String): Result<Uuid> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        val encoded = PcNotecardEncoder.encodeLindenTextV2(body)
        if (!uploadSession.hasUploadCapability()) {
            return Result.failure(PcBaseSurfaceMissing("saveNotecardText (UpdateNotecardAgentInventory)"))
        }
        return try {
            val javaFolderId = runCatching { UUID.fromString(item.parentId.toString()) }.getOrNull()
            val uploaded = uploadSession.uploadNotecardAsset(
                name = item.name.take(63),
                notecardBytes = encoded,
                targetFolderId = javaFolderId,
            )
            val parsed = Uuid.parse(uploaded.toString())
                ?: return Result.failure(IllegalStateException("Invalid uploaded notecard UUID: $uploaded"))
            Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun copyEmbeddedAttachment(
        attachment: PcNotecardAttachment,
        targetFolderId: Uuid,
    ): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        return try {
            session.copyInventoryItem(attachment.itemId, targetFolderId, attachment.name)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

class PcShareSessionAdapter(
    private val session: ViewerSession,
) : PcShareSession {

    override val connected: Boolean
        get() = session.state.value == ConnectionState.CONNECTED
    override val selfId: Uuid?
        get() = session.selfId
    override val inventory: InventoryState
        get() = session.inventory.value

    override fun friends(): List<Friend> = session.friends.value

    override suspend fun giveInventory(item: InventoryItem, recipientId: Uuid): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        when (val validation = PcShareValidator.validateShareItem(item, recipientId, selfId, inventory)) {
            is PcShareValidation.Blocked -> return Result.failure(IllegalStateException(validation.reason))
            is PcShareValidation.Allowed -> Unit
        }
        return Result.failure(PcBaseSurfaceMissing("giveInventory (IM_INVENTORY_OFFERED)"))
    }

    override suspend fun giveFolder(folder: InventoryFolder, recipientId: Uuid): Result<Unit> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        if (recipientId == Uuid.ZERO || recipientId == selfId) {
            return Result.failure(IllegalStateException("Invalid recipient for folder share."))
        }
        return Result.failure(PcBaseSurfaceMissing("giveInventoryFolder (IM_INVENTORY_OFFERED)"))
    }
}

class PcInventoryAisSessionAdapter(
    private val session: ViewerSession,
    http: Http?,
    private val thumbnailCache: PcOutfitThumbnailCache = PcOutfitThumbnailCache(),
) : PcInventoryAisSession {

    private val aisClient: PcAisInventoryClient? = http?.let { PcAisInventoryClient.forViewerSession(session, it) }

    override val connected: Boolean
        get() = session.state.value == ConnectionState.CONNECTED

    override val hasAisCapability: Boolean
        get() = aisClient?.isAvailable() == true

    override val inventory: InventoryState
        get() = session.inventory.value

    override suspend fun copyItemsBatch(
        itemIds: List<Uuid>,
        targetFolderId: Uuid,
    ): Result<PcBatchCopyResult> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        if (itemIds.isEmpty()) return Result.success(PcBatchCopyResult(0))
        var copied = 0
        val failedIds = ArrayList<Uuid>()
        val errors = ArrayList<String>()
        for (itemId in itemIds) {
            try {
                session.copyInventoryItem(itemId, targetFolderId)
                copied++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedIds += itemId
                errors += "${itemId}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        return Result.success(PcBatchCopyResult(copied, failedIds, errors))
    }

    override suspend fun createLinksBatch(
        targetFolderId: Uuid,
        payloads: List<PcInventoryPasteLinkPayload>,
    ): Result<PcBatchLinkResult> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        val client = aisClient ?: return Result.failure(
            PcAisCapabilityUnavailableException("Cannot create inventory links: HTTP client is unavailable."),
        )
        return try {
            val specs = payloads.map {
                PcAisLinkCreateSpec(
                    linkedId = it.linkedId,
                    assetType = it.assetType,
                    invType = it.invType,
                    name = it.name,
                    description = it.description,
                )
            }
            val resp = client.createLinksBatch(targetFolderId, specs)
            runCatching { session.fetchInventoryFolder(targetFolderId) }
            Result.success(PcBatchLinkResult(resp.createdIds, resp.requestedCount))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteLinksBatch(linkIds: List<Uuid>): Result<PcBatchDeleteResult> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        if (linkIds.isEmpty()) return Result.success(PcBatchDeleteResult(emptyList()))
        val deleted = ArrayList<Uuid>(linkIds.size)
        val failed = ArrayList<Uuid>()
        val errors = ArrayList<String>()
        val client = aisClient
        for (linkId in linkIds) {
            try {
                if (client != null && client.isAvailable()) {
                    client.deleteItem(linkId)
                } else {
                    session.deleteInventoryItem(linkId)
                }
                deleted += linkId
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += linkId
                errors += "${linkId}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        return Result.success(PcBatchDeleteResult(deleted, failed, errors))
    }

    override suspend fun updateItemThumbnail(itemId: Uuid, thumbnailAssetId: Uuid?): Result<Uuid?> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        val client = aisClient ?: return Result.failure(
            PcAisCapabilityUnavailableException("Cannot update item thumbnail: HTTP client is unavailable."),
        )
        return try {
            val synced = client.updateItemThumbnail(itemId, thumbnailAssetId)
            thumbnailCache.putAssetId(itemId, synced)
            thumbnailCache.save()
            Result.success(synced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun updateFolderThumbnail(folderId: Uuid, thumbnailAssetId: Uuid?): Result<Uuid?> {
        if (!connected) return Result.failure(IllegalStateException("Not connected to a region."))
        val client = aisClient ?: return Result.failure(
            PcAisCapabilityUnavailableException("Cannot update folder thumbnail: HTTP client is unavailable."),
        )
        return try {
            val synced = client.updateCategoryThumbnail(folderId, thumbnailAssetId)
            thumbnailCache.putAssetId(folderId, synced)
            thumbnailCache.save()
            Result.success(synced)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchFolder(folderId: Uuid) {
        if (connected) session.fetchInventoryFolder(folderId)
    }
}
