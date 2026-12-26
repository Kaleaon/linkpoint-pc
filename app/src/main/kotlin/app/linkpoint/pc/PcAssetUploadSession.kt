package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * Bridge gateway for the trunk's `ViewerSession` upload verbs (Android
 * 6bb511b5, mirror cycle 121) — `hasUploadCapability()` + the 7 verbs
 * (`uploadTexture` / `uploadMeshModel` / `uploadSoundAsset` /
 * `uploadAnimationAsset` / `uploadMaterialAsset` / `uploadNotecardAsset` /
 * `uploadScriptAsset`) with `targetFolderId` + `nextOwnerMask` (default
 * 581632 = `0x8E000` = MOVE|MODIFY|COPY|TRANSFER). DELETE when
 * linkpoint-base lands the verbs in commonMain `ViewerSession`
 * (O-C120-BASE); the panel then wires the real session instead.
 *
 * Costs (trunk §7, V9): texture/mesh/sound/animation L$10; material /
 * notecard / script L$0. Folder typeDefaults: texture 0, mesh 49, sound 1,
 * animation 20, material 57, notecard 7, script `lsltext` / 10.
 */
interface PcAssetUploadSession {

    /** True when the session is CONNECTED and the region advertises `NewFileAgentInventory`. */
    fun hasUploadCapability(): Boolean

    suspend fun uploadTexture(
        name: String,
        imageBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadMeshModel(
        name: String,
        llMeshBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadSoundAsset(
        name: String,
        wavBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadAnimationAsset(
        name: String,
        animBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadMaterialAsset(
        name: String,
        gltfMaterialBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadNotecardAsset(
        name: String,
        notecardBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID

    suspend fun uploadScriptAsset(
        name: String,
        scriptBytes: ByteArray,
        description: String = "Uploaded from Linkpoint",
        targetFolderId: UUID? = null,
        nextOwnerMask: Int = 581632,
    ): UUID
}

/**
 * The bridge's session until base lands the verbs: every verb refuses
 * with the O-C120-BASE reason. Conversion, inspection, and local `.glb`
 * save work offline through the panel; the grid button stays disabled
 * (`hasUploadCapability()` is false). Nothing here is verified against a
 * live grid — the live upload leg is Joe-gated.
 */
object UnavailablePcAssetUploadSession : PcAssetUploadSession {

    const val UNAVAILABLE_REASON: String =
        "Asset upload is not available: linkpoint-base has no upload verbs yet " +
            "(O-C120-BASE). Conversion and local .glb save still work."

    override fun hasUploadCapability(): Boolean = false

    override suspend fun uploadTexture(
        name: String,
        imageBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadMeshModel(
        name: String,
        llMeshBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadSoundAsset(
        name: String,
        wavBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadAnimationAsset(
        name: String,
        animBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadMaterialAsset(
        name: String,
        gltfMaterialBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadNotecardAsset(
        name: String,
        notecardBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)

    override suspend fun uploadScriptAsset(
        name: String,
        scriptBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = throw IllegalStateException(UNAVAILABLE_REASON)
}

/**
 * The upload trigger's cleaned inputs: asset name capped at 63 chars,
 * description at 127 (the trunk's `.take(63)` / `.take(127)`), receipts
 * capped at 10 (newest + `take(9)`).
 */
data class PcUploadTriggerPlan(
    val name: String,
    val description: String,
    val targetFolderId: UUID?,
    val nextOwnerMask: Int,
) {
    companion object {
        const val MAX_NAME_CHARS: Int = 63
        const val MAX_DESC_CHARS: Int = 127
        const val MAX_RECEIPTS: Int = 10

        fun cleanName(raw: String): String =
            raw.ifBlank { "Uploaded Asset" }.take(MAX_NAME_CHARS)

        fun cleanDescription(raw: String): String = raw.take(MAX_DESC_CHARS)
    }
}

/** Live upload readiness reported to [PcAssetUploadPanel]. */
enum class PcUploadCapabilityStatus {
    READY,
    DISCONNECTED,
    CAPABILITY_UNAVAILABLE,
}

/** One entry in the upload target-folder dropdown (`folderId == null` means kind default folder). */
data class PcUploadFolderOption(
    val folderId: UUID?,
    val label: String,
) {
    override fun toString(): String = label
}

/** Wire parameters for one `NewFileAgentInventory` asset upload verb. */
data class PcUploadVerbSpec(
    val assetType: String,
    val inventoryType: String,
    val defaultFolderType: Int,
    val expectedUploadCostLinden: Int,
    val fallbackFolderType: Int? = null,
)

/**
 * Pure LLSD XML request/response and inventory folder resolution helpers for
 * Second Life / OpenSim `NewFileAgentInventory` two-step uploads.
 */
object PcNewFileAgentInventoryProtocol {
    const val CAP_NAME: String = "NewFileAgentInventory"
    const val LLSD_CONTENT_TYPE: String = "application/llsd+xml"
    const val BINARY_CONTENT_TYPE: String = "application/octet-stream"
    const val UPLOAD_TIMEOUT_MS: Int = 60_000

    val VERB_TEXTURE = PcUploadVerbSpec("texture", "texture", defaultFolderType = 0, expectedUploadCostLinden = 10)
    val VERB_MESH = PcUploadVerbSpec("mesh", "object", defaultFolderType = 49, expectedUploadCostLinden = 10, fallbackFolderType = 6)
    val VERB_SOUND = PcUploadVerbSpec("sound", "sound", defaultFolderType = 1, expectedUploadCostLinden = 10)
    val VERB_ANIMATION = PcUploadVerbSpec("animation", "animation", defaultFolderType = 20, expectedUploadCostLinden = 10)
    val VERB_MATERIAL = PcUploadVerbSpec("material", "material", defaultFolderType = 57, expectedUploadCostLinden = 0)
    val VERB_NOTECARD = PcUploadVerbSpec("notecard", "notecard", defaultFolderType = 7, expectedUploadCostLinden = 0)
    val VERB_SCRIPT = PcUploadVerbSpec("lsltext", "script", defaultFolderType = 10, expectedUploadCostLinden = 0)

    /**
     * Resolve the destination folder UUID for an upload:
     * 1. Explicit [targetFolderId] if chosen by the user.
     * 2. Matching `typeDefault == defaultFolderType` from loaded inventory folders.
     * 3. Optional [fallbackFolderType] (e.g., Objects folder `6` when no dedicated Meshes folder `49` exists).
     * 4. Inventory root folder if loaded, otherwise [Uuid.ZERO].
     */
    fun resolveFolderId(
        inventory: InventoryState,
        targetFolderId: UUID?,
        defaultFolderType: Int,
        fallbackFolderType: Int? = null,
    ): Uuid {
        if (targetFolderId != null) {
            return Uuid.fromString(targetFolderId.toString())
        }
        val folders = inventory.folders.values
        folders.firstOrNull { it.typeDefault == defaultFolderType }?.let { return it.id }
        if (fallbackFolderType != null) {
            folders.firstOrNull { it.typeDefault == fallbackFolderType }?.let { return it.id }
        }
        return inventory.rootId ?: Uuid.ZERO
    }

    /**
     * Build the dropdown folder options: always starts with the category default
     * (`folderId = null`), followed by all loaded inventory folders sorted by display path.
     */
    fun buildFolderOptions(
        inventory: InventoryState,
        defaultFolderLabel: String,
    ): List<PcUploadFolderOption> {
        val defaultOption = PcUploadFolderOption(
            folderId = null,
            label = "Default ($defaultFolderLabel)",
        )
        if (inventory.folders.isEmpty()) return listOf(defaultOption)
        val byId = inventory.folders
        val rootId = inventory.rootId
        val entries = byId.values
            .filter { it.name.isNotBlank() }
            .map { folder ->
                val path = folderDisplayPath(folder, byId, rootId)
                PcUploadFolderOption(
                    folderId = UUID.fromString(folder.id.toString()),
                    label = path,
                )
            }
            .sortedBy { it.label.lowercase() }
        return listOf(defaultOption) + entries
    }

    private fun folderDisplayPath(
        folder: InventoryFolder,
        byId: Map<Uuid, InventoryFolder>,
        rootId: Uuid?,
    ): String {
        val segments = ArrayList<String>(4)
        var current: InventoryFolder? = folder
        val visited = HashSet<Uuid>()
        var depth = 0
        while (current != null && depth < 16 && visited.add(current.id)) {
            if (current.id == rootId && segments.isNotEmpty()) break
            if (current.name.isNotBlank()) segments.add(current.name)
            val parent = current.parentId ?: break
            current = byId[parent]
            depth++
        }
        segments.reverse()
        return if (segments.isEmpty()) folder.name else segments.joinToString(" / ")
    }

    /** Build the Step-1 LLSD map for `NewFileAgentInventory`. */
    fun buildRequestMap(
        spec: PcUploadVerbSpec,
        name: String,
        description: String,
        folderId: Uuid,
        nextOwnerMask: Int,
    ): Map<String, Any?> = linkedMapOf(
        "folder_id" to folderId,
        "asset_type" to spec.assetType,
        "inventory_type" to spec.inventoryType,
        "name" to PcUploadTriggerPlan.cleanName(name),
        "description" to PcUploadTriggerPlan.cleanDescription(description),
        "everyone_mask" to 0,
        "group_mask" to 0,
        "next_owner_mask" to nextOwnerMask,
        "expected_upload_cost" to spec.expectedUploadCostLinden,
    )

    /** Serialize the Step-1 `NewFileAgentInventory` request as LLSD XML. */
    fun buildRequestXml(
        spec: PcUploadVerbSpec,
        name: String,
        description: String,
        folderId: Uuid,
        nextOwnerMask: Int,
    ): String = Llsd.toXml(buildRequestMap(spec, name, description, folderId, nextOwnerMask))

    /** Parse the Step-1 capability response and return the temporary `uploader` URL. */
    fun parseUploaderUrl(responseBody: ByteArray): String {
        val root = parseLlsdMapOrThrow(responseBody, "Capability negotiation failed: server returned invalid LLSD XML.")
        val state = (root["state"] as? String)?.trim()?.lowercase().orEmpty()
        val errorDetail = extractErrorDetail(root)
        if (state == "error" || (state.isNotEmpty() && state != "upload" && errorDetail != null)) {
            throw IllegalStateException(formatUploadError("Capability negotiation failed", errorDetail ?: "state=$state"))
        }
        val uploader = (root["uploader"] as? String)?.trim().orEmpty()
        if (uploader.isBlank()) {
            val detail = errorDetail ?: if (state.isNotBlank()) "unexpected state '$state'" else "missing uploader URL"
            throw IllegalStateException(formatUploadError("Capability negotiation failed", detail))
        }
        return uploader
    }

    /** Parse the Step-2 upload completion response and return the newly created asset UUID. */
    fun parseCompletedAssetId(responseBody: ByteArray): UUID {
        val root = parseLlsdMapOrThrow(responseBody, "Asset upload failed: server returned invalid completion LLSD XML.")
        val state = (root["state"] as? String)?.trim()?.lowercase().orEmpty()
        val errorDetail = extractErrorDetail(root)
        if (state == "error" || (state.isNotEmpty() && state != "complete")) {
            throw IllegalStateException(formatUploadError("Asset upload failed", errorDetail ?: "unexpected state '$state'"))
        }
        val rawAsset = root["new_asset"] ?: root["asset_id"]
        val parsed = when (rawAsset) {
            is Uuid -> if (rawAsset == Uuid.ZERO) null else UUID.fromString(rawAsset.toString())
            is String -> rawAsset.trim().takeIf { it.isNotEmpty() }?.let { str ->
                runCatching { UUID.fromString(str) }.getOrNull()?.takeIf { it.mostSignificantBits != 0L || it.leastSignificantBits != 0L }
            }
            else -> null
        }
        if (parsed == null) {
            throw IllegalStateException(
                formatUploadError("Asset upload failed", errorDetail ?: "server did not return a valid new_asset UUID"),
            )
        }
        return parsed
    }

    fun extractErrorDetail(map: Map<String, Any?>?): String? {
        if (map == null) return null
        val errField = map["error"]
        val nested = errField.asLlsdMap()
        val nestedMsg = (nested?.get("message") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val nestedId = (nested?.get("identifier") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val errString = (errField as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val topMsg = (map["message"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val reason = (map["reason"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val parts = listOfNotNull(nestedMsg ?: errString ?: topMsg ?: reason, nestedId)
            .distinct()
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" — ")
    }

    fun extractErrorDetailFromBody(body: ByteArray): String? {
        if (body.isEmpty()) return null
        val parsed = runCatching { Llsd.parseXml(body).asLlsdMap() }.getOrNull()
        extractErrorDetail(parsed)?.let { return it }
        val plain = body.decodeToString().trim()
        return plain.takeIf { it.isNotEmpty() && !it.startsWith("<") }?.take(200)
    }

    fun formatUploadError(prefix: String, detail: String, httpStatus: Int? = null): String {
        val lower = detail.lowercase()
        val isInsufficientBalance = lower.contains("insufficient") ||
            lower.contains("not enough") ||
            lower.contains("l$") ||
            lower.contains("funds") ||
            lower.contains("balance")
        if (isInsufficientBalance) {
            return "Insufficient L$ balance: $detail"
        }
        val isFormatRejected = httpStatus == 415 || httpStatus == 422 ||
            lower.contains("invalid") ||
            lower.contains("format") ||
            lower.contains("unsupported") ||
            lower.contains("corrupt") ||
            lower.contains("decode") ||
            lower.contains("malformed")
        if (isFormatRejected) {
            return "Grid rejected the asset format: $detail"
        }
        val statusSuffix = if (httpStatus != null) " (HTTP $httpStatus)" else ""
        return "$prefix$statusSuffix: $detail"
    }

    private fun parseLlsdMapOrThrow(body: ByteArray, fallbackMessage: String): Map<String, Any?> {
        val parsed = runCatching { Llsd.parseXml(body).asLlsdMap() }.getOrNull()
        return parsed ?: throw IllegalStateException(fallbackMessage)
    }
}

/**
 * Live desktop [PcAssetUploadSession] adapter that speaks the two-step
 * `NewFileAgentInventory` LLSD XML capability flow over the viewer's [Http]
 * client, without modifying `linkpoint-base`.
 */
class DesktopCapabilityAssetUploadSession(
    private val http: Http,
    private val isConnected: () -> Boolean,
    private val uploadCapUrl: () -> String?,
    private val inventoryState: () -> InventoryState = { InventoryState() },
    private val balanceProvider: () -> Int? = { null },
) : PcAssetUploadSession {

    fun capabilityStatus(): PcUploadCapabilityStatus = when {
        !isConnected() -> PcUploadCapabilityStatus.DISCONNECTED
        uploadCapUrl().isNullOrBlank() -> PcUploadCapabilityStatus.CAPABILITY_UNAVAILABLE
        else -> PcUploadCapabilityStatus.READY
    }

    override fun hasUploadCapability(): Boolean = capabilityStatus() == PcUploadCapabilityStatus.READY

    override suspend fun uploadTexture(
        name: String,
        imageBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_TEXTURE, name, imageBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadMeshModel(
        name: String,
        llMeshBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_MESH, name, llMeshBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadSoundAsset(
        name: String,
        wavBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_SOUND, name, wavBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadAnimationAsset(
        name: String,
        animBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_ANIMATION, name, animBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadMaterialAsset(
        name: String,
        gltfMaterialBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_MATERIAL, name, gltfMaterialBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadNotecardAsset(
        name: String,
        notecardBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_NOTECARD, name, notecardBytes, description, targetFolderId, nextOwnerMask)

    override suspend fun uploadScriptAsset(
        name: String,
        scriptBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID = uploadViaCapability(PcNewFileAgentInventoryProtocol.VERB_SCRIPT, name, scriptBytes, description, targetFolderId, nextOwnerMask)

    private suspend fun uploadViaCapability(
        spec: PcUploadVerbSpec,
        name: String,
        payloadBytes: ByteArray,
        description: String,
        targetFolderId: UUID?,
        nextOwnerMask: Int,
    ): UUID {
        require(payloadBytes.isNotEmpty()) { "Asset payload is empty." }
        if (!isConnected()) {
            throw IllegalStateException("Cannot upload asset: not connected to a region.")
        }
        val capUrl = uploadCapUrl()?.trim().orEmpty()
        if (capUrl.isBlank()) {
            throw IllegalStateException(
                "Cannot upload asset: this region does not advertise ${PcNewFileAgentInventoryProtocol.CAP_NAME}.",
            )
        }
        val balance = balanceProvider()
        if (spec.expectedUploadCostLinden > 0 && balance != null && balance < spec.expectedUploadCostLinden) {
            throw IllegalStateException(
                "Insufficient L$ balance: upload costs L$${spec.expectedUploadCostLinden}, but your balance is L$$balance.",
            )
        }

        val folderId = PcNewFileAgentInventoryProtocol.resolveFolderId(
            inventory = inventoryState(),
            targetFolderId = targetFolderId,
            defaultFolderType = spec.defaultFolderType,
            fallbackFolderType = spec.fallbackFolderType,
        )
        val requestXml = PcNewFileAgentInventoryProtocol.buildRequestXml(
            spec = spec,
            name = name,
            description = description,
            folderId = folderId,
            nextOwnerMask = nextOwnerMask,
        )

        val step1Response = try {
            http.post(
                url = capUrl,
                body = requestXml.encodeToByteArray(),
                contentType = PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE,
                headers = mapOf("Accept" to PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE),
                timeoutMs = PcNewFileAgentInventoryProtocol.UPLOAD_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("Capability negotiation failed: ${e.message ?: e.javaClass.simpleName}", e)
        }

        if (!step1Response.ok) {
            val detail = PcNewFileAgentInventoryProtocol.extractErrorDetailFromBody(step1Response.body)
                ?: "HTTP ${step1Response.status}"
            throw IllegalStateException(
                PcNewFileAgentInventoryProtocol.formatUploadError(
                    prefix = "Capability negotiation failed",
                    detail = detail,
                    httpStatus = step1Response.status,
                ),
            )
        }

        val uploaderUrl = PcNewFileAgentInventoryProtocol.parseUploaderUrl(step1Response.body)

        val step2Response = try {
            http.post(
                url = uploaderUrl,
                body = payloadBytes,
                contentType = PcNewFileAgentInventoryProtocol.BINARY_CONTENT_TYPE,
                headers = mapOf("Accept" to PcNewFileAgentInventoryProtocol.LLSD_CONTENT_TYPE),
                timeoutMs = PcNewFileAgentInventoryProtocol.UPLOAD_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException("Asset upload transfer failed: ${e.message ?: e.javaClass.simpleName}", e)
        }

        if (!step2Response.ok) {
            val detail = PcNewFileAgentInventoryProtocol.extractErrorDetailFromBody(step2Response.body)
                ?: "HTTP ${step2Response.status}"
            throw IllegalStateException(
                PcNewFileAgentInventoryProtocol.formatUploadError(
                    prefix = "Asset upload failed",
                    detail = detail,
                    httpStatus = step2Response.status,
                ),
            )
        }

        return PcNewFileAgentInventoryProtocol.parseCompletedAssetId(step2Response.body)
    }

    companion object {
        fun forViewerSession(session: ViewerSession, http: Http): DesktopCapabilityAssetUploadSession =
            DesktopCapabilityAssetUploadSession(
                http = http,
                isConnected = { session.state.value == ConnectionState.CONNECTED },
                uploadCapUrl = { session.capabilities.value[PcNewFileAgentInventoryProtocol.CAP_NAME] },
                inventoryState = { session.inventory.value },
                balanceProvider = { session.balance.value },
            )
    }
}
