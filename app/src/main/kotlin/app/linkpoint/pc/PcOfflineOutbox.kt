package app.linkpoint.pc

import app.linkpoint.base.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64

enum class PcOfflineOutboxItemStatus {
    PENDING,
    SYNCING,
    FAILED,
}

@Serializable
sealed interface PcOfflineOutboxPayload {
    @Serializable
    @SerialName("queued_im_reply")
    data class QueuedImReply(
        val peerId: String,
        val peerDisplayName: String,
        val messageBody: String,
    ) : PcOfflineOutboxPayload {
        fun peerUuidOrNull(): Uuid? = runCatching { Uuid.parse(peerId.trim()) }.getOrNull()
    }

    @Serializable
    @SerialName("offline_notecard_draft")
    data class OfflineNotecardDraft(
        val title: String,
        val description: String = "",
        val bodyText: String,
    ) : PcOfflineOutboxPayload

    @Serializable
    @SerialName("deferred_outfit_equip")
    data class DeferredOutfitEquip(
        val folderId: String,
        val outfitTitle: String,
        val replace: Boolean = true,
    ) : PcOfflineOutboxPayload {
        fun folderUuidOrNull(): Uuid? = runCatching { Uuid.parse(folderId.trim()) }.getOrNull()
    }
}

@Serializable
data class PcOfflineOutboxItem(
    val id: String,
    val accountScope: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val status: PcOfflineOutboxItemStatus = PcOfflineOutboxItemStatus.PENDING,
    val lastError: String? = null,
    val payload: PcOfflineOutboxPayload,
) {
    fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtMs >= PcOfflineOutboxStore.STALE_ITEM_AGE_MS
}

enum class PcOfflineOutboxError {
    ENCRYPTION_UNAVAILABLE,
    QUEUE_FULL,
    EMPTY_CONTENT,
    NOTECARD_TOO_LARGE,
    INVALID_TARGET,
    ITEM_NOT_FOUND,
    IO_FAILURE,
}

sealed interface PcOfflineOutboxResult<out T> {
    data class Ok<T>(val value: T) : PcOfflineOutboxResult<T>
    data class Error(val code: PcOfflineOutboxError, val detail: String? = null) : PcOfflineOutboxResult<Nothing>
}

sealed interface PcOfflineOutboxLoadResult {
    data class Ok(val items: List<PcOfflineOutboxItem>) : PcOfflineOutboxLoadResult
    data object EncryptionUnavailable : PcOfflineOutboxLoadResult
}

@Serializable
private data class PcOfflineOutboxEnvelope(
    val version: Int = 1,
    val accountScope: String,
    val items: List<PcOfflineOutboxItem> = emptyList(),
)

/**
 * Per-account DPAPI-encrypted offline outbox store for Linkpoint PC.
 *
 * Security & isolation guardrails:
 * - Scoped strictly by `gridKey_accountName` sanitized via [PcChatLogStore.sanitizeKey].
 * - Encrypts the entire outbox JSON envelope with [PcCredentialCipher] (default [WindowsDpapiCipher])
 *   and persists Base64 ciphertext atomically via [AtomicFiles.writeText].
 * - Fails closed when [PcCredentialCipher.isAvailable] is false: never falls back to plaintext
 *   on disk and returns [PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE].
 */
class PcOfflineOutboxStore(
    private val rootDir: File = File(AppDataPaths.dataDir(), "offline_outbox"),
    private val cipher: PcCredentialCipher = WindowsDpapiCipher,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    val isAvailable: Boolean
        get() = cipher.isAvailable

    fun fileForScope(accountScope: String): File {
        val safe = sanitizeScope(accountScope)
        return File(File(rootDir, safe), "outbox.enc")
    }

    fun loadItemsResult(accountScope: String): PcOfflineOutboxLoadResult {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxLoadResult.Ok(emptyList())
        if (!cipher.isAvailable) return PcOfflineOutboxLoadResult.EncryptionUnavailable
        return synchronized(lock) { readEnvelopeLocked(scope) }
    }

    fun loadItems(accountScope: String): List<PcOfflineOutboxItem> = when (val res = loadItemsResult(accountScope)) {
        is PcOfflineOutboxLoadResult.Ok -> res.items
        PcOfflineOutboxLoadResult.EncryptionUnavailable -> emptyList()
    }

    fun pendingCount(accountScope: String): Int = loadItems(accountScope).size

    fun hasPendingItems(accountScope: String): Boolean = loadItems(accountScope).isNotEmpty()

    fun enqueueImReply(
        accountScope: String,
        peerId: Uuid,
        peerDisplayName: String,
        messageBody: String,
    ): PcOfflineOutboxResult<PcOfflineOutboxItem> {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.INVALID_TARGET)
        val cleanBody = messageBody.trim()
        if (cleanBody.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.EMPTY_CONTENT)
        val cleanPeerName = peerDisplayName.trim().ifBlank { peerId.toString() }
        val payload = PcOfflineOutboxPayload.QueuedImReply(
            peerId = peerId.toString(),
            peerDisplayName = cleanPeerName,
            messageBody = cleanBody,
        )
        return enqueueItem(scope, payload, replaceExistingReplaceOutfit = false)
    }

    fun enqueueNotecardDraft(
        accountScope: String,
        title: String,
        description: String = "",
        bodyText: String,
    ): PcOfflineOutboxResult<PcOfflineOutboxItem> {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.INVALID_TARGET)
        val cleanTitle = title.trim().take(MAX_NOTECARD_TITLE_CHARS)
        val cleanDesc = description.trim().take(MAX_NOTECARD_DESC_CHARS)
        if (cleanTitle.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.EMPTY_CONTENT)
        val bodyBytes = bodyText.toByteArray(StandardCharsets.UTF_8).size
        if (bodyBytes > MAX_NOTECARD_BODY_BYTES) {
            return PcOfflineOutboxResult.Error(
                PcOfflineOutboxError.NOTECARD_TOO_LARGE,
                "Notecard body is $bodyBytes bytes (limit $MAX_NOTECARD_BODY_BYTES UTF-8 bytes).",
            )
        }
        val payload = PcOfflineOutboxPayload.OfflineNotecardDraft(
            title = cleanTitle,
            description = cleanDesc,
            bodyText = bodyText,
        )
        return enqueueItem(scope, payload, replaceExistingReplaceOutfit = false)
    }

    fun enqueueDeferredOutfitEquip(
        accountScope: String,
        folderId: Uuid,
        outfitTitle: String,
        replace: Boolean = true,
    ): PcOfflineOutboxResult<PcOfflineOutboxItem> {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.INVALID_TARGET)
        val cleanTitle = outfitTitle.trim().ifBlank { folderId.toString() }
        val payload = PcOfflineOutboxPayload.DeferredOutfitEquip(
            folderId = folderId.toString(),
            outfitTitle = cleanTitle,
            replace = replace,
        )
        return enqueueItem(scope, payload, replaceExistingReplaceOutfit = replace)
    }

    fun markStatus(
        accountScope: String,
        itemId: String,
        status: PcOfflineOutboxItemStatus,
        lastError: String? = null,
    ): PcOfflineOutboxResult<PcOfflineOutboxItem> {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.INVALID_TARGET)
        if (!cipher.isAvailable) {
            return PcOfflineOutboxResult.Error(
                PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE,
                "DPAPI encryption is unavailable on this host.",
            )
        }
        return synchronized(lock) {
            val loaded = readEnvelopeLocked(scope)
            val items = when (loaded) {
                is PcOfflineOutboxLoadResult.Ok -> loaded.items.toMutableList()
                PcOfflineOutboxLoadResult.EncryptionUnavailable ->
                    return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE)
            }
            val idx = items.indexOfFirst { it.id == itemId }
            if (idx < 0) {
                return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.ITEM_NOT_FOUND)
            }
            val updated = items[idx].copy(
                status = status,
                lastError = lastError,
                updatedAtMs = clockMs(),
            )
            items[idx] = updated
            if (!writeEnvelopeLocked(scope, items)) {
                return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.IO_FAILURE)
            }
            _revision.value += 1L
            PcOfflineOutboxResult.Ok(updated)
        }
    }

    fun removeItem(accountScope: String, itemId: String): PcOfflineOutboxResult<Boolean> {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return PcOfflineOutboxResult.Error(PcOfflineOutboxError.INVALID_TARGET)
        if (!cipher.isAvailable) {
            return PcOfflineOutboxResult.Error(PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE)
        }
        return synchronized(lock) {
            val loaded = readEnvelopeLocked(scope)
            val items = when (loaded) {
                is PcOfflineOutboxLoadResult.Ok -> loaded.items.toMutableList()
                PcOfflineOutboxLoadResult.EncryptionUnavailable ->
                    return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE)
            }
            val removed = items.removeAll { it.id == itemId }
            if (!removed) return@synchronized PcOfflineOutboxResult.Ok(false)
            if (!writeEnvelopeLocked(scope, items)) {
                return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.IO_FAILURE)
            }
            _revision.value += 1L
            PcOfflineOutboxResult.Ok(true)
        }
    }

    fun clearAccount(accountScope: String): Boolean {
        val scope = sanitizeScope(accountScope)
        if (scope.isEmpty()) return false
        return synchronized(lock) {
            val file = fileForScope(scope)
            val ok = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
            if (ok) _revision.value += 1L
            ok
        }
    }

    private fun enqueueItem(
        scope: String,
        payload: PcOfflineOutboxPayload,
        replaceExistingReplaceOutfit: Boolean,
    ): PcOfflineOutboxResult<PcOfflineOutboxItem> {
        if (!cipher.isAvailable) {
            return PcOfflineOutboxResult.Error(
                PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE,
                "DPAPI encryption is unavailable on this host; offline outbox writes are disabled.",
            )
        }
        return synchronized(lock) {
            val loaded = readEnvelopeLocked(scope)
            val items = when (loaded) {
                is PcOfflineOutboxLoadResult.Ok -> loaded.items.toMutableList()
                PcOfflineOutboxLoadResult.EncryptionUnavailable ->
                    return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.ENCRYPTION_UNAVAILABLE)
            }
            if (replaceExistingReplaceOutfit) {
                items.removeAll { existing ->
                    val p = existing.payload
                    p is PcOfflineOutboxPayload.DeferredOutfitEquip && p.replace
                }
            }
            if (items.size >= MAX_ITEMS_PER_ACCOUNT) {
                return@synchronized PcOfflineOutboxResult.Error(
                    PcOfflineOutboxError.QUEUE_FULL,
                    "Offline outbox is full ($MAX_ITEMS_PER_ACCOUNT items).",
                )
            }
            val now = clockMs()
            val item = PcOfflineOutboxItem(
                id = Uuid.random().toString(),
                accountScope = scope,
                createdAtMs = now,
                updatedAtMs = now,
                status = PcOfflineOutboxItemStatus.PENDING,
                lastError = null,
                payload = payload,
            )
            items += item
            if (!writeEnvelopeLocked(scope, items)) {
                return@synchronized PcOfflineOutboxResult.Error(PcOfflineOutboxError.IO_FAILURE)
            }
            _revision.value += 1L
            PcOfflineOutboxResult.Ok(item)
        }
    }

    private fun readEnvelopeLocked(scope: String): PcOfflineOutboxLoadResult {
        if (!cipher.isAvailable) return PcOfflineOutboxLoadResult.EncryptionUnavailable
        val file = fileForScope(scope)
        if (!file.isFile) return PcOfflineOutboxLoadResult.Ok(emptyList())
        val raw = runCatching { file.readText(StandardCharsets.UTF_8).trim() }.getOrNull()
            ?: return PcOfflineOutboxLoadResult.Ok(emptyList())
        if (raw.isEmpty()) return PcOfflineOutboxLoadResult.Ok(emptyList())
        var plainBytes: ByteArray? = null
        return try {
            val ciphertext = Base64.getDecoder().decode(raw)
            plainBytes = cipher.unprotect(ciphertext)
            val jsonText = String(plainBytes, StandardCharsets.UTF_8)
            val envelope = json.decodeFromString<PcOfflineOutboxEnvelope>(jsonText)
            if (sanitizeScope(envelope.accountScope) != scope) {
                // Strict scope verification: reject cross-account envelopes.
                PcOfflineOutboxLoadResult.Ok(emptyList())
            } else {
                PcOfflineOutboxLoadResult.Ok(envelope.items.filter { sanitizeScope(it.accountScope) == scope })
            }
        } catch (e: Exception) {
            AppLog.error("offline outbox decrypt/decode failed for $scope", e)
            PcOfflineOutboxLoadResult.Ok(emptyList())
        } finally {
            plainBytes?.fill(0)
        }
    }

    private fun writeEnvelopeLocked(scope: String, items: List<PcOfflineOutboxItem>): Boolean {
        if (!cipher.isAvailable) return false
        val file = fileForScope(scope)
        if (items.isEmpty()) {
            return if (!file.exists()) true else runCatching { file.delete() }.getOrDefault(false)
        }
        val envelope = PcOfflineOutboxEnvelope(
            version = 1,
            accountScope = scope,
            items = items,
        )
        val plainBytes = json.encodeToString(envelope).toByteArray(StandardCharsets.UTF_8)
        return try {
            val encrypted = cipher.protect(plainBytes)
            val encoded = Base64.getEncoder().encodeToString(encrypted)
            file.parentFile?.mkdirs()
            AtomicFiles.writeText(file, encoded)
        } catch (e: Exception) {
            AppLog.error("offline outbox encrypt/write failed for $scope", e)
            false
        } finally {
            plainBytes.fill(0)
        }
    }

    companion object {
        const val MAX_ITEMS_PER_ACCOUNT: Int = 100
        const val MAX_NOTECARD_TITLE_CHARS: Int = 63
        const val MAX_NOTECARD_DESC_CHARS: Int = 127
        const val MAX_NOTECARD_BODY_BYTES: Int = 65_536
        const val STALE_ITEM_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        val shared: PcOfflineOutboxStore = PcOfflineOutboxStore()

        fun canonicalScope(gridKey: String, accountName: String): String {
            if (gridKey.isBlank() || accountName.isBlank()) return ""
            return sanitizeScope("${gridKey.trim()}_${accountName.trim()}")
        }

        fun sanitizeScope(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return PcChatLogStore.sanitizeKey(trimmed)
        }
    }
}

/**
 * Abstraction over a live connected [app.linkpoint.core.ViewerSession] and [PcParityAdapters]
 * for executing approved offline outbox actions sequentially.
 */
interface PcOfflineOutboxSyncGateway {
    fun isConnected(): Boolean
    fun currentAccountScope(): String
    suspend fun sendInstantMessage(peerId: Uuid, messageBody: String, peerDisplayName: String)
    suspend fun createNotecard(title: String, description: String, bodyText: String): Result<Uuid>
    suspend fun wearOutfitFolder(folderId: Uuid, replace: Boolean): Result<String>
}

data class PcOfflineOutboxSyncReport(
    val succeededCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val errors: List<String> = emptyList(),
)

/**
 * Executes user-approved [PcOfflineOutboxItem] entries sequentially on a connected session.
 *
 * Guarantees:
 * - Blocks cross-account flush by verifying [PcOfflineOutboxSyncGateway.currentAccountScope]
 *   matches [accountScope] before every item.
 * - Transitions `PENDING -> SYNCING -> removed` on confirmed success, or `FAILED` with error text
 *   on failure, and restores `PENDING` on [CancellationException].
 */
class PcOfflineOutboxSyncCoordinator(
    private val store: PcOfflineOutboxStore,
    private val gateway: PcOfflineOutboxSyncGateway,
) {
    suspend fun syncApproved(
        accountScope: String,
        approvedIds: Set<String>,
        onProgress: ((List<PcOfflineOutboxItem>) -> Unit)? = null,
    ): PcOfflineOutboxSyncReport {
        val cleanScope = PcOfflineOutboxStore.sanitizeScope(accountScope)
        if (cleanScope.isEmpty() || approvedIds.isEmpty()) {
            return PcOfflineOutboxSyncReport()
        }
        val items = store.loadItems(cleanScope).filter { it.id in approvedIds }
        if (items.isEmpty()) {
            return PcOfflineOutboxSyncReport()
        }

        var succeeded = 0
        var failed = 0
        var skipped = 0
        val errors = ArrayList<String>()

        for ((index, item) in items.withIndex()) {
            val liveScope = PcOfflineOutboxStore.sanitizeScope(gateway.currentAccountScope())
            if (!gateway.isConnected() || liveScope != cleanScope) {
                skipped += items.size - index
                break
            }

            store.markStatus(
                accountScope = cleanScope,
                itemId = item.id,
                status = PcOfflineOutboxItemStatus.SYNCING,
                lastError = null,
            )
            onProgress?.invoke(store.loadItems(cleanScope))

            try {
                when (val payload = item.payload) {
                    is PcOfflineOutboxPayload.QueuedImReply -> {
                        val peerUuid = payload.peerUuidOrNull()
                            ?: throw IllegalArgumentException("Invalid recipient UUID for queued IM.")
                        gateway.sendInstantMessage(
                            peerId = peerUuid,
                            messageBody = payload.messageBody,
                            peerDisplayName = payload.peerDisplayName,
                        )
                    }
                    is PcOfflineOutboxPayload.OfflineNotecardDraft -> {
                        val res = gateway.createNotecard(
                            title = payload.title,
                            description = payload.description,
                            bodyText = payload.bodyText,
                        )
                        if (res.isFailure) {
                            throw res.exceptionOrNull() ?: IllegalStateException("Notecard creation failed.")
                        }
                    }
                    is PcOfflineOutboxPayload.DeferredOutfitEquip -> {
                        val folderUuid = payload.folderUuidOrNull()
                            ?: throw IllegalArgumentException("Invalid outfit folder UUID.")
                        val res = gateway.wearOutfitFolder(
                            folderId = folderUuid,
                            replace = payload.replace,
                        )
                        if (res.isFailure) {
                            throw res.exceptionOrNull() ?: IllegalStateException("Outfit equip failed.")
                        }
                    }
                }
                store.removeItem(cleanScope, item.id)
                succeeded++
            } catch (e: CancellationException) {
                store.markStatus(
                    accountScope = cleanScope,
                    itemId = item.id,
                    status = PcOfflineOutboxItemStatus.PENDING,
                    lastError = null,
                )
                onProgress?.invoke(store.loadItems(cleanScope))
                throw e
            } catch (e: Exception) {
                val errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Sync failed."
                store.markStatus(
                    accountScope = cleanScope,
                    itemId = item.id,
                    status = PcOfflineOutboxItemStatus.FAILED,
                    lastError = errorMessage,
                )
                failed++
                errors += errorMessage
            }
            onProgress?.invoke(store.loadItems(cleanScope))
        }

        return PcOfflineOutboxSyncReport(
            succeededCount = succeeded,
            failedCount = failed,
            skippedCount = skipped,
            errors = errors,
        )
    }
}
