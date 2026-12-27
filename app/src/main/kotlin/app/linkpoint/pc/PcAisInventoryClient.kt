package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.time.Duration
import java.net.http.HttpResponse as JdkHttpResponse

/**
 * PC-side AISv3 (`InventoryAPIv3`) capability client over [Http] and [Llsd],
 * following the [DesktopCapabilityAssetUploadSession] pattern without
 * modifying `linkpoint-base`.
 *
 * Supports:
 * - Batched link creation: `POST /category/{folderId}?tid={tid}` with LLSD XML `links` array.
 * - Link/item deletion: `DELETE /item/{itemId}` (treating HTTP 410 Gone as success).
 * - Item & category thumbnail updates: `PATCH /item/{itemId}` and `PATCH /category/{folderId}`
 *   with LLSD XML `thumbnail` map (`{"thumbnail": {"asset_id": <uuid>}}`).
 */

class PcAisCapabilityUnavailableException(
    message: String,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

data class PcAisLinkCreateSpec(
    val linkedId: Uuid,
    val assetType: Int = ASSET_LINK,
    val invType: Int = 0,
    val name: String,
    val description: String = "",
)

data class PcAisBatchLinkResponse(
    val createdIds: List<Uuid>,
    val requestedCount: Int,
)

/** Pure LLSD XML request builders, URL formatters, and response parsers for AISv3. */
object PcAisProtocol {
    const val CAP_NAME: String = "InventoryAPIv3"
    const val LLSD_CONTENT_TYPE: String = "application/llsd+xml"
    const val DEFAULT_TIMEOUT_MS: Int = 60_000
    const val MAX_LINKS_PER_BATCH: Int = 50

    /**
     * Second Life Bakes-on-Mesh sentinel UUIDs (`IMG_USE_BAKED_*`).
     * Treated as cleared/no thumbnail (while preserving blank and invisible textures).
     */
    val BOM_SENTINEL_TEXTURE_IDS: Set<Uuid> = setOf(
        Uuid.fromString("5a9f4a74-30f2-821c-b88d-70499d3e7183"), // IMG_USE_BAKED_HEAD
        Uuid.fromString("ae2de45c-d252-537d-f3a6-b5ee473380d1"), // IMG_USE_BAKED_UPPER
        Uuid.fromString("24daea5f-0539-cfcf-047f-fbc40b2786ba"), // IMG_USE_BAKED_LOWER
        Uuid.fromString("52cc6bb6-2ee5-e632-d3ad-50197b1dcb8a"), // IMG_USE_BAKED_EYES
        Uuid.fromString("43529ce8-7faa-ad92-165a-bc4078371687"), // IMG_USE_BAKED_SKIRT
        Uuid.fromString("09aac1fb-6bce-0bee-7d44-caac6dbb6c63"), // IMG_USE_BAKED_HAIR
        Uuid.fromString("ff62763f-d60a-9855-890b-0c96f8f8cd98"), // IMG_USE_BAKED_LEFTARM
        Uuid.fromString("8e915e25-31d1-cc95-ae08-d58a47489095"), // IMG_USE_BAKED_LEFTLEG
        Uuid.fromString("9742065b-19b5-297c-858a-29711d539043"), // IMG_USE_BAKED_AUX1
        Uuid.fromString("03642e83-2bd1-4eb9-34b4-4c47ed586d2d"), // IMG_USE_BAKED_AUX2
        Uuid.fromString("edd51b77-fc10-ce7a-4b3d-011dfc349e4f"), // IMG_USE_BAKED_AUX3
    )

    fun isBomSentinelTextureId(id: Uuid?): Boolean = id != null && id in BOM_SENTINEL_TEXTURE_IDS

    /** Normalize a thumbnail UUID: `Uuid.ZERO` and BoM sentinel UUIDs map to `null` (cleared). */
    fun normalizeThumbnailAssetId(id: Uuid?): Uuid? {
        if (id == null || id == Uuid.ZERO || isBomSentinelTextureId(id)) return null
        return id
    }

    /** True when [id] is a valid non-null, non-zero created AISv3 link item UUID. */
    fun isValidCreatedAisLinkId(id: Uuid?): Boolean = id != null && id != Uuid.ZERO

    fun buildCreateLinksUrl(capUrl: String, folderId: Uuid, tid: Uuid = Uuid.random()): String =
        "${capUrl.trimEnd('/')}/category/$folderId?tid=$tid"

    fun buildCategoryPatchUrl(capUrl: String, folderId: Uuid): String =
        "${capUrl.trimEnd('/')}/category/$folderId"

    fun buildItemPatchUrl(capUrl: String, itemId: Uuid): String =
        "${capUrl.trimEnd('/')}/item/$itemId"

    fun buildDeleteItemUrl(capUrl: String, itemId: Uuid): String =
        "${capUrl.trimEnd('/')}/item/$itemId"

    fun buildCreateLinksXml(specs: List<PcAisLinkCreateSpec>): String {
        val linkMaps = specs.map { spec ->
            linkedMapOf<String, Any?>(
                "linked_id" to spec.linkedId,
                "type" to spec.assetType,
                "inv_type" to spec.invType,
                "name" to spec.name,
                "desc" to spec.description,
            )
        }
        return Llsd.toXml(mapOf("links" to linkMaps))
    }

    fun buildThumbnailPatchXml(thumbnailAssetId: Uuid?): String {
        val effectiveId = normalizeThumbnailAssetId(thumbnailAssetId) ?: Uuid.ZERO
        return Llsd.toXml(
            mapOf(
                "thumbnail" to mapOf(
                    "asset_id" to effectiveId,
                ),
            ),
        )
    }

    /** Parse `{"thumbnail": {"asset_id": <uuid>}}` from an LLSD map, masking `Uuid.ZERO` and BoM sentinels. */
    fun parseLlsdThumbnailId(llsdMap: Map<String, Any?>?): Uuid? {
        if (llsdMap == null) return null
        val thumbMap = llsdMap["thumbnail"].asLlsdMap() ?: return null
        val raw = thumbMap["asset_id"]
        val parsed = when (raw) {
            is Uuid -> raw
            is String -> runCatching { Uuid.parse(raw.trim()) }.getOrNull()
            else -> null
        }
        return normalizeThumbnailAssetId(parsed)
    }

    /**
     * Parse created link item UUIDs from an AISv3 `POST /category/{id}?tid=...` LLSD XML reply.
     * Checks `_created_items` first, then `_embedded.links` and `_embedded.items`, rejecting `Uuid.ZERO`.
     */
    fun parseCreatedLinkIds(responseBody: ByteArray): List<Uuid> {
        if (responseBody.isEmpty()) return emptyList()
        val root = runCatching { Llsd.parseXml(responseBody).asLlsdMap() }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<Uuid>()

        root["_created_items"].asLlsdList()?.forEach { entry ->
            val id = parseUuidValue(entry)
            if (isValidCreatedAisLinkId(id)) out += id!!
        }
        if (out.isNotEmpty()) return out.toList()

        val embedded = root["_embedded"].asLlsdMap()
        if (embedded != null) {
            for (key in listOf("links", "items")) {
                when (val container = embedded[key]) {
                    is List<*> -> container.forEach { elem ->
                        val m = elem.asLlsdMap()
                        val id = parseUuidValue(m?.get("item_id")) ?: parseUuidValue(m?.get("id"))
                        if (isValidCreatedAisLinkId(id)) out += id!!
                    }
                    is Map<*, *> -> {
                        for ((k, v) in container) {
                            val m = v.asLlsdMap()
                            val id = parseUuidValue(m?.get("item_id"))
                                ?: parseUuidValue(m?.get("id"))
                                ?: parseUuidValue(k)
                            if (isValidCreatedAisLinkId(id)) out += id!!
                        }
                    }
                }
            }
        }
        return out.toList()
    }

    private fun parseUuidValue(raw: Any?): Uuid? = when (raw) {
        is Uuid -> raw
        is String -> runCatching { Uuid.parse(raw.trim()) }.getOrNull()
        else -> null
    }
}

/**
 * Live AISv3 HTTP capability client.
 *
 * For `PATCH` requests, tries [Http.request] first (so fake [Http] instances in
 * `--selftest` intercept calls directly), and falls back to JDK 21's
 * [java.net.http.HttpClient] when [HttpURLConnection]-based implementations throw
 * [UnsupportedOperationException] for `PATCH`.
 */
class PcAisInventoryClient(
    private val http: Http,
    private val isConnected: () -> Boolean,
    private val aisCapUrl: () -> String?,
    private val patchFallback: (suspend (url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int) -> HttpResponse)? = null,
) {
    private val jdkClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofMillis(PcAisProtocol.DEFAULT_TIMEOUT_MS.toLong()))
            .build()
    }

    fun isAvailable(): Boolean = isConnected() && !aisCapUrl().isNullOrBlank()

    private fun requireCapUrl(operation: String): String {
        if (!isConnected()) {
            throw PcAisCapabilityUnavailableException("Cannot $operation: not connected to a region.")
        }
        val cap = aisCapUrl()?.trim().orEmpty()
        if (cap.isBlank()) {
            throw PcAisCapabilityUnavailableException(
                "Cannot $operation: this region does not advertise ${PcAisProtocol.CAP_NAME}.",
            )
        }
        return cap
    }

    suspend fun createLinksBatch(
        folderId: Uuid,
        specs: List<PcAisLinkCreateSpec>,
    ): PcAisBatchLinkResponse {
        if (specs.isEmpty()) return PcAisBatchLinkResponse(emptyList(), 0)
        val capUrl = requireCapUrl("create inventory links")
        val allCreated = ArrayList<Uuid>(specs.size)
        for (chunk in specs.chunked(PcAisProtocol.MAX_LINKS_PER_BATCH)) {
            val url = PcAisProtocol.buildCreateLinksUrl(capUrl, folderId, Uuid.random())
            val xml = PcAisProtocol.buildCreateLinksXml(chunk)
            val response = try {
                http.post(
                    url = url,
                    body = xml.encodeToByteArray(),
                    contentType = PcAisProtocol.LLSD_CONTENT_TYPE,
                    headers = mapOf("Accept" to PcAisProtocol.LLSD_CONTENT_TYPE),
                    timeoutMs = PcAisProtocol.DEFAULT_TIMEOUT_MS,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException("AISv3 create links failed: ${e.message ?: e.javaClass.simpleName}", e)
            }
            checkStatus(response, "POST", "create inventory links")
            val created = PcAisProtocol.parseCreatedLinkIds(response.body)
            if (created.isEmpty()) {
                throw IllegalStateException("AISv3 create links succeeded (HTTP ${response.status}) but returned no valid link UUIDs.")
            }
            allCreated += created
        }
        return PcAisBatchLinkResponse(createdIds = allCreated, requestedCount = specs.size)
    }

    suspend fun deleteItem(itemId: Uuid): Boolean {
        val capUrl = requireCapUrl("delete inventory item")
        val url = PcAisProtocol.buildDeleteItemUrl(capUrl, itemId)
        val response = try {
            http.request(
                method = "DELETE",
                url = url,
                body = null,
                contentType = null,
                headers = mapOf("Accept" to PcAisProtocol.LLSD_CONTENT_TYPE),
                timeoutMs = PcAisProtocol.DEFAULT_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            throw PcAisCapabilityUnavailableException("HTTP DELETE unavailable: ${e.message}", 501, e)
        } catch (e: Exception) {
            throw IllegalStateException("AISv3 delete item failed: ${e.message ?: e.javaClass.simpleName}", e)
        }
        if (response.status == 410) return true
        checkStatus(response, "DELETE", "delete inventory item")
        return true
    }

    suspend fun updateCategoryThumbnail(folderId: Uuid, thumbnailAssetId: Uuid?): Uuid? {
        val capUrl = requireCapUrl("update folder thumbnail")
        val url = PcAisProtocol.buildCategoryPatchUrl(capUrl, folderId)
        val xml = PcAisProtocol.buildThumbnailPatchXml(thumbnailAssetId)
        val response = executePatch(url, xml.encodeToByteArray(), "update folder thumbnail")
        checkStatus(response, "PATCH", "update folder thumbnail")
        return PcAisProtocol.normalizeThumbnailAssetId(thumbnailAssetId)
    }

    suspend fun updateItemThumbnail(itemId: Uuid, thumbnailAssetId: Uuid?): Uuid? {
        val capUrl = requireCapUrl("update item thumbnail")
        val url = PcAisProtocol.buildItemPatchUrl(capUrl, itemId)
        val xml = PcAisProtocol.buildThumbnailPatchXml(thumbnailAssetId)
        val response = executePatch(url, xml.encodeToByteArray(), "update item thumbnail")
        checkStatus(response, "PATCH", "update item thumbnail")
        return PcAisProtocol.normalizeThumbnailAssetId(thumbnailAssetId)
    }

    private suspend fun executePatch(url: String, body: ByteArray, operation: String): HttpResponse {
        val headers = mapOf("Accept" to PcAisProtocol.LLSD_CONTENT_TYPE)
        return try {
            http.request(
                method = "PATCH",
                url = url,
                body = body,
                contentType = PcAisProtocol.LLSD_CONTENT_TYPE,
                headers = headers,
                timeoutMs = PcAisProtocol.DEFAULT_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnsupportedOperationException) {
            val fallback = patchFallback
            if (fallback != null) {
                fallback(url, body, PcAisProtocol.LLSD_CONTENT_TYPE, headers, PcAisProtocol.DEFAULT_TIMEOUT_MS)
            } else {
                sendJdkPatch(url, body, PcAisProtocol.LLSD_CONTENT_TYPE, headers, PcAisProtocol.DEFAULT_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            throw IllegalStateException("AISv3 $operation failed: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    private suspend fun sendJdkPatch(
        url: String,
        body: ByteArray,
        contentType: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): HttpResponse = withContext(Dispatchers.IO) {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofMillis(timeoutMs.toLong()))
            .header("Content-Type", contentType)
            .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(body))
        for ((k, v) in headers) {
            builder.header(k, v)
        }
        val resp = jdkClient.send(builder.build(), JdkHttpResponse.BodyHandlers.ofByteArray())
        HttpResponse(resp.statusCode(), resp.body() ?: ByteArray(0))
    }

    private fun checkStatus(response: HttpResponse, verb: String, operation: String) {
        if (response.status == 405 || response.status == 501) {
            throw PcAisCapabilityUnavailableException(
                "AISv3 $verb is not supported by this region (HTTP ${response.status}) while trying to $operation.",
                httpStatus = response.status,
            )
        }
        if (!response.ok) {
            throw IllegalStateException(
                "AISv3 $verb failed while trying to $operation (HTTP ${response.status}).",
            )
        }
    }

    companion object {
        fun forViewerSession(session: ViewerSession, http: Http): PcAisInventoryClient =
            PcAisInventoryClient(
                http = http,
                isConnected = { session.state.value == ConnectionState.CONNECTED },
                aisCapUrl = { session.capabilities.value[PcAisProtocol.CAP_NAME] },
            )
    }
}
