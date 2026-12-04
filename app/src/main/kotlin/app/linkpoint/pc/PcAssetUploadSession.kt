package app.linkpoint.pc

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
