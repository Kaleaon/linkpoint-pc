package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.AppearanceTextures
import app.linkpoint.core.scene.BakedTexture
import app.linkpoint.core.scene.VisualParam
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearableType
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure, Swing-free, network-free state and logic for desktop Outfits,
 * Attachment COF Reconciliation, Appearance Studio, and 11-channel BoM:
 * - [PcAttachmentStateReconciler]: unified attach, detach, replace, batch
 *   outfit, permanent attachment COF, RLVa shared attach link COF, and region
 *   transition reconciliation.
 * - [PcOutfitLookbookModel] + [PcPinnedOutfitsStore] + [PcOutfitThumbnailCache].
 * - [PcAppearanceStudioState]: wearable-load-gated sliders over
 *   [VisualParams.TRANSMITTED] + hover height with unsaved-draft guards.
 * - [PcBomLayerModel]: 11-channel diagnostics over [BakedTexture.entries],
 *   layer reordering, removal, and wardrobe filtering.
 */

// ---------------------------------------------------------------------------
// Attachment state & COF reconciler (Android AttachmentStateReconciler parity)
// ---------------------------------------------------------------------------

enum class PcAttachmentSource {
    LOCAL_USER,
    BATCH_OUTFIT,
    PERMANENT_COF,
    RLVA_SHARED_LINK,
    SIMULATOR_SYNC,
}

data class PcTrackedAttachment(
    val itemId: Uuid,
    val point: Int,
    val source: PcAttachmentSource = PcAttachmentSource.LOCAL_USER,
    val permanent: Boolean = false,
    val rlvaSharedFolderId: Uuid? = null,
)

data class PcCofDiff(
    val linksToAdd: Set<Uuid>,
    val linksToRemove: Set<Uuid>,
    val cofVersionAfter: Int,
) {
    val isEmpty: Boolean get() = linksToAdd.isEmpty() && linksToRemove.isEmpty()
}

data class PcAttachmentReconcileSnapshot(
    val attachments: Map<Uuid, PcTrackedAttachment>,
    val cofLinkIds: Set<Uuid>,
    val cofVersion: Int,
    val lastRegionName: String?,
)

/**
 * Coordinates local attach, detach, replace, batch outfit wear, permanent
 * attachment COF reconciliation, RLVa shared attach link COF sync, and
 * region-transition reconciliation without any Swing or network calls.
 */
class PcAttachmentStateReconciler(initialCofVersion: Int = 0) {

    private val attachments = LinkedHashMap<Uuid, PcTrackedAttachment>()
    private val cofLinks = LinkedHashSet<Uuid>()
    private var cofVersion: Int = initialCofVersion
    private var lastRegionName: String? = null

    fun snapshot(): PcAttachmentReconcileSnapshot = PcAttachmentReconcileSnapshot(
        attachments = LinkedHashMap(attachments),
        cofLinkIds = LinkedHashSet(cofLinks),
        cofVersion = cofVersion,
        lastRegionName = lastRegionName,
    )

    fun isAttached(itemId: Uuid): Boolean = itemId in attachments

    /** Attach a single item (additive), recording its COF link. */
    fun reconcileAttach(
        itemId: Uuid,
        point: Int,
        source: PcAttachmentSource = PcAttachmentSource.LOCAL_USER,
        permanent: Boolean = false,
        rlvaSharedFolderId: Uuid? = null,
    ): PcCofDiff {
        val added = LinkedHashSet<Uuid>()
        attachments[itemId] = PcTrackedAttachment(itemId, point, source, permanent, rlvaSharedFolderId)
        if (cofLinks.add(itemId)) {
            added += itemId
            cofVersion++
        }
        return PcCofDiff(linksToAdd = added, linksToRemove = emptySet(), cofVersionAfter = cofVersion)
    }

    /** Detach a single item and remove its COF link. */
    fun reconcileDetach(itemId: Uuid): PcCofDiff {
        attachments.remove(itemId)
        val removed = LinkedHashSet<Uuid>()
        if (cofLinks.remove(itemId)) {
            removed += itemId
            cofVersion++
        }
        return PcCofDiff(linksToAdd = emptySet(), linksToRemove = removed, cofVersionAfter = cofVersion)
    }

    /** Replace attachments on the same [point] (preserving permanent attachments unless explicitly same id). */
    fun reconcileReplace(itemId: Uuid, point: Int): PcCofDiff {
        val removed = LinkedHashSet<Uuid>()
        val added = LinkedHashSet<Uuid>()
        if (point > 0) {
            val toRemove = attachments.values
                .filter { it.point == point && it.itemId != itemId && !it.permanent }
                .map { it.itemId }
            for (oldId in toRemove) {
                attachments.remove(oldId)
                if (cofLinks.remove(oldId)) removed += oldId
            }
        }
        attachments[itemId] = PcTrackedAttachment(itemId, point, PcAttachmentSource.LOCAL_USER)
        if (cofLinks.add(itemId)) added += itemId
        if (added.isNotEmpty() || removed.isNotEmpty()) cofVersion++
        return PcCofDiff(linksToAdd = added, linksToRemove = removed, cofVersionAfter = cofVersion)
    }

    /**
     * Batch outfit switch: when [replace] is true, removes non-permanent
     * attachments not in [outfitItems]; always adds all [outfitItems] into
     * tracked state and COF links.
     */
    fun reconcileBatchOutfit(
        outfitItems: List<Pair<Uuid, Int>>,
        replace: Boolean,
    ): PcCofDiff {
        val desiredIds = outfitItems.map { it.first }.toSet()
        val removed = LinkedHashSet<Uuid>()
        val added = LinkedHashSet<Uuid>()
        if (replace) {
            val stale = attachments.values
                .filter { it.itemId !in desiredIds && !it.permanent }
                .map { it.itemId }
            for (oldId in stale) {
                attachments.remove(oldId)
                if (cofLinks.remove(oldId)) removed += oldId
            }
        }
        for ((itemId, point) in outfitItems) {
            val existing = attachments[itemId]
            attachments[itemId] = PcTrackedAttachment(
                itemId = itemId,
                point = point,
                source = PcAttachmentSource.BATCH_OUTFIT,
                permanent = existing?.permanent == true,
                rlvaSharedFolderId = existing?.rlvaSharedFolderId,
            )
            if (cofLinks.add(itemId)) added += itemId
        }
        if (added.isNotEmpty() || removed.isNotEmpty()) cofVersion++
        return PcCofDiff(linksToAdd = added, linksToRemove = removed, cofVersionAfter = cofVersion)
    }

    /**
     * Reconcile permanent attachments (e.g. body/head HUDs or simulator-persisted
     * worn attachments) into COF so they are never dropped on relog or outfit switch.
     */
    fun reconcilePermanentAttachmentCof(permanentAttachments: List<Pair<Uuid, Int>>): PcCofDiff {
        val added = LinkedHashSet<Uuid>()
        for ((itemId, point) in permanentAttachments) {
            attachments[itemId] = PcTrackedAttachment(
                itemId = itemId,
                point = point,
                source = PcAttachmentSource.PERMANENT_COF,
                permanent = true,
            )
            if (cofLinks.add(itemId)) added += itemId
        }
        if (added.isNotEmpty()) cofVersion++
        return PcCofDiff(linksToAdd = added, linksToRemove = emptySet(), cofVersionAfter = cofVersion)
    }

    /**
     * Sync RLVa `#RLV` shared-folder attachment links into COF (add newly
     * attached shared links, prune detached shared links belonging to [sharedFolderId]).
     */
    fun reconcileRlvaSharedLinkCof(
        sharedFolderId: Uuid,
        attachedSharedItemIds: Set<Uuid>,
        defaultPoint: Int = 0,
    ): PcCofDiff {
        val added = LinkedHashSet<Uuid>()
        val removed = LinkedHashSet<Uuid>()
        val stale = attachments.values
            .filter { it.rlvaSharedFolderId == sharedFolderId && it.itemId !in attachedSharedItemIds }
            .map { it.itemId }
        for (id in stale) {
            attachments.remove(id)
            if (cofLinks.remove(id)) removed += id
        }
        for (id in attachedSharedItemIds) {
            val existing = attachments[id]
            attachments[id] = PcTrackedAttachment(
                itemId = id,
                point = existing?.point ?: defaultPoint,
                source = PcAttachmentSource.RLVA_SHARED_LINK,
                permanent = existing?.permanent == true,
                rlvaSharedFolderId = sharedFolderId,
            )
            if (cofLinks.add(id)) added += id
        }
        if (added.isNotEmpty() || removed.isNotEmpty()) cofVersion++
        return PcCofDiff(linksToAdd = added, linksToRemove = removed, cofVersionAfter = cofVersion)
    }

    /**
     * Reconcile state across a simulator region transition: preserves permanent
     * and confirmed simulator attachments, drops vanished non-permanent ones,
     * and computes any missing COF links.
     */
    fun onRegionTransition(
        newRegionName: String,
        simulatorReportedAttachmentIds: Set<Uuid>,
    ): PcCofDiff {
        lastRegionName = newRegionName
        val added = LinkedHashSet<Uuid>()
        val removed = LinkedHashSet<Uuid>()
        val vanished = attachments.values
            .filter { it.itemId !in simulatorReportedAttachmentIds && !it.permanent }
            .map { it.itemId }
        for (id in vanished) {
            attachments.remove(id)
            if (cofLinks.remove(id)) removed += id
        }
        for (id in simulatorReportedAttachmentIds) {
            if (id !in attachments) {
                attachments[id] = PcTrackedAttachment(id, 0, PcAttachmentSource.SIMULATOR_SYNC)
            }
            if (cofLinks.add(id)) added += id
        }
        if (added.isNotEmpty() || removed.isNotEmpty()) cofVersion++
        return PcCofDiff(linksToAdd = added, linksToRemove = removed, cofVersionAfter = cofVersion)
    }
}

// ---------------------------------------------------------------------------
// Outfits & Lookbook model
// ---------------------------------------------------------------------------

data class PcOutfitCard(
    val folder: InventoryFolder,
    val itemCount: Int,
    val linkCount: Int,
    val pinned: Boolean,
    val loaded: Boolean,
)

data class PcOutfitContentRow(
    val entryItem: InventoryItem,
    val resolvedTarget: InventoryItem?,
    val isLink: Boolean,
    val isWearable: Boolean,
    val isAttachment: Boolean,
    val isWorn: Boolean,
    val displayName: String,
    val typeLabel: String,
)

object PcOutfitLookbookModel {

    fun outfitsRoot(state: InventoryState): InventoryFolder? =
        state.folders.values.firstOrNull { it.name.equals("My Outfits", ignoreCase = true) }

    fun savedOutfitCards(
        state: InventoryState,
        pinnedIds: Set<Uuid>,
        query: String = "",
        pinnedOnly: Boolean = false,
    ): List<PcOutfitCard> {
        val root = outfitsRoot(state) ?: return emptyList()
        val needle = query.trim()
        return state.children(root.id)
            .map { folder ->
                val items = state.items[folder.id].orEmpty()
                PcOutfitCard(
                    folder = folder,
                    itemCount = items.size,
                    linkCount = items.count { PcFindOriginalLogic.isLink(it) },
                    pinned = folder.id in pinnedIds,
                    loaded = folder.id in state.loaded,
                )
            }
            .filter { card ->
                if (pinnedOnly && !card.pinned) return@filter false
                if (needle.isEmpty()) return@filter true
                if (card.folder.name.contains(needle, ignoreCase = true)) return@filter true
                state.items[card.folder.id].orEmpty().any { it.name.contains(needle, ignoreCase = true) }
            }
            .sortedWith(compareByDescending<PcOutfitCard> { it.pinned }.thenBy { it.folder.name.lowercase() })
    }

    /** Build inline table rows for an expanded saved outfit folder. */
    fun outfitContents(
        state: InventoryState,
        folderId: Uuid,
        wornWearableIds: Set<Uuid>,
        attachedItemIds: Set<Uuid>,
    ): List<PcOutfitContentRow> {
        val rawItems = state.items[folderId].orEmpty()
        return rawItems
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
            .map { entry ->
                val link = PcFindOriginalLogic.isLink(entry)
                val target = if (link) {
                    (PcFindOriginalLogic.resolveFindOriginal(state, entry) as? PcFindOriginalResult.FoundItem)?.targetItem
                } else {
                    entry
                }
                val effective = target ?: entry
                val isWearable = effective.assetType == PcInventoryActionLogic.ASSET_CLOTHING ||
                    effective.assetType == PcInventoryActionLogic.ASSET_BODY_PART
                val isAttachment = effective.assetType == PcInventoryActionLogic.ASSET_OBJECT
                val effectiveId = target?.id ?: entry.assetId ?: entry.id
                val worn = effectiveId in wornWearableIds || entry.id in wornWearableIds ||
                    effectiveId in attachedItemIds || entry.id in attachedItemIds
                PcOutfitContentRow(
                    entryItem = entry,
                    resolvedTarget = target,
                    isLink = link,
                    isWearable = isWearable,
                    isAttachment = isAttachment,
                    isWorn = worn,
                    displayName = entry.name.ifBlank { effective.name.ifBlank { entry.id.toString() } },
                    typeLabel = inventoryAssetTypeLabel(effective.assetType) + if (link) " (Link)" else "",
                )
            }
    }

    /**
     * Restrict batched saved-outfit removal strictly to `ASSET_LINK` (24) and
     * `ASSET_LINK_FOLDER` (25) entries so original inventory items are never
     * accidentally deleted from an outfit folder (Android PR #1200).
     */
    fun removableLinkIds(items: Collection<InventoryItem>, selectedIds: Set<Uuid>): List<Uuid> =
        items.asSequence()
            .filter { it.id in selectedIds && PcFindOriginalLogic.isLink(it) }
            .map { it.id }
            .toList()
}

/** Per-install pinned outfits persistence via [AtomicFiles]. */
object PcPinnedOutfitsStore {
    fun serialize(ids: Set<Uuid>): String = buildString {
        appendLine("# linkpoint-pinned-outfits v1")
        for (id in ids.map { it.toString() }.sorted()) appendLine(id)
    }

    fun parse(text: String?): Set<Uuid> {
        if (text.isNullOrBlank()) return emptySet()
        return text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()
    }

    fun toggle(ids: Set<Uuid>, folderId: Uuid): Set<Uuid> =
        if (folderId in ids) ids - folderId else ids + folderId

    fun file(dir: File = AppDataPaths.dataDir()): File = File(dir, "linkpoint-pinned-outfits.txt")

    fun load(dir: File = AppDataPaths.dataDir()): Set<Uuid> =
        runCatching { parse(file(dir).takeIf { it.isFile }?.readText()) }.getOrDefault(emptySet())

    fun save(ids: Set<Uuid>, dir: File = AppDataPaths.dataDir()): Boolean =
        AtomicFiles.writeText(file(dir), serialize(ids))
}

/**
 * Local viewport snapshot + synced AISv3 thumbnail asset UUID cache for
 * lookbook outfit cards and inventory items/folders.
 *
 * Persists synced thumbnail asset UUIDs via [AtomicFiles] until `linkpoint-base`
 * exposes `thumbnailId` fields directly on [InventoryItem] and [InventoryFolder].
 */
class PcOutfitThumbnailCache {
    private val thumbnails = ConcurrentHashMap<Uuid, BufferedImage>()
    private val assetIds = ConcurrentHashMap<Uuid, Uuid>()

    fun put(folderId: Uuid, image: BufferedImage) {
        thumbnails[folderId] = image
    }

    fun get(folderId: Uuid): BufferedImage? = thumbnails[folderId]

    fun remove(folderId: Uuid) {
        thumbnails.remove(folderId)
    }

    fun size(): Int = thumbnails.size

    /** Record or clear a server-synced AISv3 thumbnail texture UUID for [targetId]. */
    fun putAssetId(targetId: Uuid, assetId: Uuid?) {
        val normalized = PcAisProtocol.normalizeThumbnailAssetId(assetId)
        if (normalized == null) {
            assetIds.remove(targetId)
            thumbnails.remove(targetId)
        } else {
            val previous = assetIds.put(targetId, normalized)
            if (previous != normalized) {
                thumbnails.remove(targetId)
            }
        }
    }

    fun getAssetId(targetId: Uuid): Uuid? = assetIds[targetId]

    fun removeAssetId(targetId: Uuid) {
        assetIds.remove(targetId)
        thumbnails.remove(targetId)
    }

    fun allAssetIds(): Map<Uuid, Uuid> = LinkedHashMap(assetIds)

    fun assetIdCount(): Int = assetIds.size

    fun clearAll() {
        thumbnails.clear()
        assetIds.clear()
    }

    fun save(dir: File = AppDataPaths.dataDir()): Boolean =
        AtomicFiles.writeText(file(dir), serializeAssetIds(assetIds))

    fun load(dir: File = AppDataPaths.dataDir()): Int {
        val parsed = runCatching { parseAssetIds(file(dir).takeIf { it.isFile }?.readText()) }
            .getOrDefault(emptyMap())
        assetIds.clear()
        assetIds.putAll(parsed)
        return assetIds.size
    }

    companion object {
        fun file(dir: File = AppDataPaths.dataDir()): File = File(dir, "linkpoint-thumbnail-cache.txt")

        fun serializeAssetIds(entries: Map<Uuid, Uuid>): String = buildString {
            appendLine("# linkpoint-thumbnail-cache v1")
            for ((targetId, assetId) in entries.entries.sortedBy { it.key.toString() }) {
                val normalized = PcAisProtocol.normalizeThumbnailAssetId(assetId) ?: continue
                appendLine("$targetId=$normalized")
            }
        }

        fun parseAssetIds(text: String?): Map<Uuid, Uuid> {
            if (text.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<Uuid, Uuid>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq <= 0 || eq >= line.lastIndex) continue
                val targetId = runCatching { Uuid.parse(line.substring(0, eq).trim()) }.getOrNull() ?: continue
                val assetId = runCatching { Uuid.parse(line.substring(eq + 1).trim()) }.getOrNull() ?: continue
                val normalized = PcAisProtocol.normalizeThumbnailAssetId(assetId) ?: continue
                out[targetId] = normalized
            }
            return out
        }
    }
}

// ---------------------------------------------------------------------------
// Appearance Studio (wearable-load-gated sliders + draft guard)
// ---------------------------------------------------------------------------

/**
 * Pure state machine for Appearance Studio sliders (matching Android's
 * `BodyShapeEditorLogic.kt` PR #903):
 * - Sliders stay gated (`slidersEnabled == false`) until active wearables
 *   finish loading (`wearablesLoaded == true`), preventing partial or zeroed
 *   visual params from ever being written to the simulator.
 * - Tracks draft edits against baseline weights so unsaved edits prompt
 *   before tab switches or resets.
 */
class PcAppearanceStudioState(
    initialWeights: Map<Int, Float> = emptyMap(),
    initialHoverHeight: Float = 0f,
    wearablesLoaded: Boolean = false,
) {
    var wearablesLoaded: Boolean = wearablesLoaded
        private set

    private val baselineWeights = LinkedHashMap<Int, Float>(initialWeights)
    private val draftWeights = LinkedHashMap<Int, Float>(initialWeights)

    var baselineHoverHeight: Float = initialHoverHeight
        private set
    var draftHoverHeight: Float = initialHoverHeight
        private set

    val slidersEnabled: Boolean get() = wearablesLoaded

    val hasUnsavedChanges: Boolean
        get() = draftHoverHeight != baselineHoverHeight || draftWeights != baselineWeights

    fun syncFromSession(weights: Map<Int, Float>, hoverHeight: Float, loaded: Boolean) {
        wearablesLoaded = loaded
        if (!hasUnsavedChanges) {
            baselineWeights.clear()
            baselineWeights.putAll(weights)
            draftWeights.clear()
            draftWeights.putAll(weights)
            baselineHoverHeight = hoverHeight
            draftHoverHeight = hoverHeight
        }
    }

    /** Returns false and leaves state untouched if wearables have not finished loading. */
    fun setParamWeight(param: VisualParam, value: Float): Boolean {
        if (!wearablesLoaded) return false
        val clamped = value.coerceIn(param.minWeight, param.maxWeight)
        draftWeights[param.id] = clamped
        return true
    }

    /** Returns false and leaves state untouched if wearables have not finished loading. */
    fun setHoverHeight(value: Float): Boolean {
        if (!wearablesLoaded) return false
        draftHoverHeight = value.coerceIn(-2.0f, 2.0f)
        return true
    }

    fun currentWeight(param: VisualParam): Float =
        draftWeights[param.id] ?: param.defaultWeight

    fun draftWeightsSnapshot(): Map<Int, Float> = LinkedHashMap(draftWeights)

    fun resetDraft() {
        draftWeights.clear()
        draftWeights.putAll(baselineWeights)
        draftHoverHeight = baselineHoverHeight
    }

    fun markSaved() {
        baselineWeights.clear()
        baselineWeights.putAll(draftWeights)
        baselineHoverHeight = draftHoverHeight
    }

    companion object {
        const val CATEGORY_ALL = "All"

        fun availableCategories(): List<String> {
            val cats = VisualParams.TRANSMITTED
                .mapNotNull { it.wearable?.takeIf { w -> w.isNotBlank() } }
                .distinct()
                .sorted()
            return listOf(CATEGORY_ALL) + cats
        }

        fun filterParams(category: String, query: String): List<VisualParam> {
            val needle = query.trim()
            return VisualParams.TRANSMITTED.filter { p ->
                val catOk = category == CATEGORY_ALL || (p.wearable?.equals(category, ignoreCase = true) == true)
                val queryOk = needle.isEmpty() ||
                    p.name.replace('_', ' ').contains(needle, ignoreCase = true) ||
                    p.name.contains(needle, ignoreCase = true) ||
                    p.id.toString() == needle
                catOk && queryOk
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 11-channel Bakes on Mesh (BoM) Layer Manager model
// ---------------------------------------------------------------------------

data class PcBomChannelDiagnostic(
    val channel: BakedTexture,
    val displayName: String,
    val bakedTextureId: Uuid?,
    val layerCount: Int,
    val wearableTypes: List<WearableType>,
)

data class PcBomLayerEntry(
    val itemId: Uuid,
    val assetId: Uuid,
    val wearableType: WearableType,
    val name: String,
    val orderIndex: Int,
)

object PcBomLayerModel {

    val ALL_CHANNELS: List<BakedTexture> = BakedTexture.entries

    fun channelDisplayName(channel: BakedTexture): String = when (channel) {
        BakedTexture.BAKED_HEAD -> "Head"
        BakedTexture.BAKED_UPPER -> "Upper Body"
        BakedTexture.BAKED_LOWER -> "Lower Body"
        BakedTexture.BAKED_EYES -> "Eyes"
        BakedTexture.BAKED_SKIRT -> "Skirt"
        BakedTexture.BAKED_HAIR -> "Hair"
        BakedTexture.BAKED_LEFT_ARM -> "Left Arm"
        BakedTexture.BAKED_LEFT_LEG -> "Left Leg"
        BakedTexture.BAKED_AUX1 -> "Aux 1"
        BakedTexture.BAKED_AUX2 -> "Aux 2"
        BakedTexture.BAKED_AUX3 -> "Aux 3"
    }

    fun wearableTypesForChannel(channel: BakedTexture): List<WearableType> =
        channel.localTextures.mapNotNull { it.wearableType }.distinct()

    fun diagnostics(
        wearables: List<WearableEntry>,
        textures: AppearanceTextures,
    ): List<PcBomChannelDiagnostic> = ALL_CHANNELS.map { ch ->
        val types = wearableTypesForChannel(ch)
        val typeIds = types.map { it.id }.toSet()
        val count = wearables.count { it.wearableType in typeIds }
        PcBomChannelDiagnostic(
            channel = ch,
            displayName = channelDisplayName(ch),
            bakedTextureId = textures.baked(ch),
            layerCount = count,
            wearableTypes = types,
        )
    }

    fun layersForChannel(
        channel: BakedTexture,
        wearables: List<WearableEntry>,
        itemNames: Map<Uuid, String>,
    ): List<PcBomLayerEntry> {
        val typeIds = wearableTypesForChannel(channel).map { it.id }.toSet()
        return wearables
            .filter { it.wearableType in typeIds }
            .mapIndexedNotNull { idx, entry ->
                val wt = WearableType.fromId(entry.wearableType) ?: return@mapIndexedNotNull null
                PcBomLayerEntry(
                    itemId = entry.itemId,
                    assetId = entry.assetId,
                    wearableType = wt,
                    name = itemNames[entry.itemId] ?: "${wt.name.lowercase().replaceFirstChar { it.uppercase() }} (${entry.itemId})",
                    orderIndex = idx,
                )
            }
    }

    /** Move [itemId] by [delta] (-1 up, +1 down) within the wearables list for [channel]. */
    fun reorderLayer(
        wearables: List<WearableEntry>,
        channel: BakedTexture,
        itemId: Uuid,
        delta: Int,
    ): List<WearableEntry> {
        if (delta == 0) return wearables
        val typeIds = wearableTypesForChannel(channel).map { it.id }.toSet()
        val channelIndices = wearables.indices.filter { wearables[it].wearableType in typeIds }
        val posInChannel = channelIndices.indexOfFirst { wearables[it].itemId == itemId }
        if (posInChannel < 0) return wearables
        val targetPos = (posInChannel + delta).coerceIn(0, channelIndices.lastIndex)
        if (targetPos == posInChannel) return wearables
        val mutable = wearables.toMutableList()
        val a = channelIndices[posInChannel]
        val b = channelIndices[targetPos]
        val tmp = mutable[a]
        mutable[a] = mutable[b]
        mutable[b] = tmp
        return mutable
    }

    /** Filter wardrobe inventory items eligible as BoM wearables for [channel]. */
    fun wardrobeCandidates(
        state: InventoryState,
        channel: BakedTexture,
        query: String = "",
    ): List<InventoryItem> {
        val needle = query.trim()
        return state.items.values.asSequence()
            .flatten()
            .filter { item ->
                !PcFindOriginalLogic.isLink(item) &&
                    (item.assetType == PcInventoryActionLogic.ASSET_CLOTHING ||
                        item.assetType == PcInventoryActionLogic.ASSET_BODY_PART)
            }
            .filter { item ->
                needle.isEmpty() || item.name.contains(needle, ignoreCase = true)
            }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.id.toString() }))
            .toList()
    }
}
