package app.linkpoint.pc

import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.WearableEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Strictly per-account and per-grid read-only Offline Companion Hub data layer.
 *
 * Mirrors Android `OfflineCompanionHubLogic.kt` / `OfflineCompanionHubScreen.kt`:
 * - Account isolation key matches [PcChatLogStore.sanitizeKey] (`"<gridKey>_<accountName>"`).
 * - Chat Logs read from [PcChatLogStore] (`chat_logs/<safeKey>/transcript.log`).
 * - Landmarks & Outfits read from per-account atomic JSON snapshots under
 *   `offline_cache/<safeKey>/landmarks.json` and `outfits.json`.
 * - Connect & Teleport emits a [PcOfflineConnectHandoffRequest] for `LoginWindow`.
 */
@Serializable
data class PcOfflineLandmark(
    val id: String,
    val name: String,
    val region: String = "",
    val x: Int = PcSlurlParser.DEFAULT_X,
    val y: Int = PcSlurlParser.DEFAULT_Y,
    val z: Int = PcSlurlParser.DEFAULT_Z,
    val description: String = "",
    val savedAtMs: Long = 0L,
) {
    fun toStartDestination(): String {
        val cleanRegion = region.trim()
        if (cleanRegion.isNotEmpty()) {
            val cx = x.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
            val cy = y.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
            val cz = z.coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z)
            return "$cleanRegion/$cx/$cy/$cz"
        }
        return name.trim()
    }
}

@Serializable
data class PcOfflineOutfit(
    val name: String,
    val folderId: String = "",
    val wearableNames: List<String> = emptyList(),
    val isCurrentWorn: Boolean = false,
    val savedAtMs: Long = 0L,
)

data class PcOfflineAccountKey(
    val gridKey: String,
    val gridLabel: String,
    val accountName: String,
) {
    val storageKey: String
        get() = PcChatLogStore.sanitizeKey("${gridKey.trim()}_${accountName.trim()}")

    fun displayLabel(): String = "$accountName — $gridLabel"
}

enum class PcOfflineHubTab {
    CHAT_LOGS,
    LANDMARKS,
    OUTFITS,
    OUTBOX,
}

data class PcOfflineConnectHandoffRequest(
    val gridKey: String,
    val accountName: String,
    val destination: String?,
)

data class PcOfflineAccountSnapshot(
    val account: PcOfflineAccountKey,
    val chatLogs: List<PcChatLogRecord>,
    val landmarks: List<PcOfflineLandmark>,
    val outfits: List<PcOfflineOutfit>,
)

object PcOfflineSnapshotCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    fun encodeLandmarks(items: List<PcOfflineLandmark>): String = json.encodeToString(items)

    fun decodeLandmarks(raw: String?): List<PcOfflineLandmark> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<PcOfflineLandmark>>(raw) }.getOrDefault(emptyList())
    }

    fun encodeOutfits(items: List<PcOfflineOutfit>): String = json.encodeToString(items)

    fun decodeOutfits(raw: String?): List<PcOfflineOutfit> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<PcOfflineOutfit>>(raw) }.getOrDefault(emptyList())
    }
}

class PcOfflineLandmarkStore(
    private val rootDir: File = File(File(System.getProperty("user.dir")), "offline_cache"),
) {
    fun fileFor(gridKey: String, accountName: String): File {
        val safe = PcChatLogStore.sanitizeKey("${gridKey.trim()}_${accountName.trim()}")
        return File(File(rootDir, safe), "landmarks.json")
    }

    fun load(gridKey: String, accountName: String): List<PcOfflineLandmark> {
        val file = fileFor(gridKey, accountName)
        if (!file.exists()) return emptyList()
        return PcOfflineSnapshotCodec.decodeLandmarks(runCatching { file.readText(Charsets.UTF_8) }.getOrNull())
    }

    fun save(gridKey: String, accountName: String, landmarks: List<PcOfflineLandmark>): Boolean {
        val file = fileFor(gridKey, accountName)
        file.parentFile?.mkdirs()
        return runCatching {
            AtomicFiles.writeText(file, PcOfflineSnapshotCodec.encodeLandmarks(landmarks))
            true
        }.getOrDefault(false)
    }

    fun saveFromSession(
        gridKey: String,
        accountName: String,
        inventoryLandmarks: List<InventoryItem>,
        favorites: List<TeleportLocation> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val combined = LinkedHashMap<String, PcOfflineLandmark>()
        for (fav in favorites) {
            val norm = fav.normalized()
            val key = "fav:${norm.region}:${norm.clampedX}:${norm.clampedY}:${norm.clampedZ}"
            combined[key] = PcOfflineLandmark(
                id = key,
                name = norm.label.ifBlank { norm.region },
                region = norm.region,
                x = norm.clampedX,
                y = norm.clampedY,
                z = norm.clampedZ,
                description = "Saved Favorite",
                savedAtMs = nowMs,
            )
        }
        for (item in inventoryLandmarks) {
            val parsed = PcSlurlParser.parse(item.name)
            combined[item.id.toString()] = PcOfflineLandmark(
                id = item.id.toString(),
                name = item.name,
                region = parsed?.region ?: "",
                x = parsed?.x ?: PcSlurlParser.DEFAULT_X,
                y = parsed?.y ?: PcSlurlParser.DEFAULT_Y,
                z = parsed?.z ?: PcSlurlParser.DEFAULT_Z,
                description = item.description,
                savedAtMs = nowMs,
            )
        }
        return save(gridKey, accountName, combined.values.toList())
    }
}

class PcOfflineOutfitStore(
    private val rootDir: File = File(File(System.getProperty("user.dir")), "offline_cache"),
) {
    fun fileFor(gridKey: String, accountName: String): File {
        val safe = PcChatLogStore.sanitizeKey("${gridKey.trim()}_${accountName.trim()}")
        return File(File(rootDir, safe), "outfits.json")
    }

    fun load(gridKey: String, accountName: String): List<PcOfflineOutfit> {
        val file = fileFor(gridKey, accountName)
        if (!file.exists()) return emptyList()
        return PcOfflineSnapshotCodec.decodeOutfits(runCatching { file.readText(Charsets.UTF_8) }.getOrNull())
    }

    fun save(gridKey: String, accountName: String, outfits: List<PcOfflineOutfit>): Boolean {
        val file = fileFor(gridKey, accountName)
        file.parentFile?.mkdirs()
        return runCatching {
            AtomicFiles.writeText(file, PcOfflineSnapshotCodec.encodeOutfits(outfits))
            true
        }.getOrDefault(false)
    }

    fun saveFromSession(
        gridKey: String,
        accountName: String,
        wearables: List<WearableEntry>,
        inventory: InventoryState,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val itemNames = inventory.items.values.flatten().associate { it.id to it.name }
        val out = mutableListOf<PcOfflineOutfit>()
        if (wearables.isNotEmpty()) {
            out.add(
                PcOfflineOutfit(
                    name = "Currently Worn",
                    wearableNames = wearables.map { itemNames[it.itemId] ?: it.itemId.toString() },
                    isCurrentWorn = true,
                    savedAtMs = nowMs,
                ),
            )
        }
        val outfitsRoot = inventory.folders.values.firstOrNull { it.name.equals("My Outfits", ignoreCase = true) }
        if (outfitsRoot != null) {
            for (folder in inventory.children(outfitsRoot.id)) {
                val items = inventory.items[folder.id].orEmpty().map { it.name }
                out.add(
                    PcOfflineOutfit(
                        name = folder.name,
                        folderId = folder.id.toString(),
                        wearableNames = items,
                        isCurrentWorn = false,
                        savedAtMs = nowMs,
                    ),
                )
            }
        }
        return save(gridKey, accountName, out)
    }
}

/**
 * Read-only Offline Companion Hub repository enforcing strict per-account and
 * per-grid isolation across Chat Logs, Landmarks, and Outfits.
 */
class PcOfflineCompanionRepository(
    private val chatLogStore: PcChatLogStore = PcChatLogStore(File(File(System.getProperty("user.dir")), "chat_logs")),
    private val landmarkStore: PcOfflineLandmarkStore = PcOfflineLandmarkStore(),
    private val outfitStore: PcOfflineOutfitStore = PcOfflineOutfitStore(),
) {
    fun listAccounts(config: AppConfig): List<PcOfflineAccountKey> {
        val seen = LinkedHashMap<String, PcOfflineAccountKey>()
        fun addAccount(gridKey: String, accountName: String) {
            val cleanName = accountName.trim()
            if (cleanName.isEmpty()) return
            val cleanGrid = gridKey.trim().ifEmpty { Grid.AGNI.key }
            val label = Grid.byKey(cleanGrid).label
            val key = PcOfflineAccountKey(cleanGrid, label, cleanName)
            seen.putIfAbsent(key.storageKey, key)
        }
        for (p in config.loginProfiles) {
            addAccount(p.gridKey, p.name)
        }
        if (config.username.isNotBlank()) {
            addAccount(config.gridKey, config.username)
        }
        return seen.values.toList()
    }

    fun loadSnapshot(account: PcOfflineAccountKey): PcOfflineAccountSnapshot {
        val accountKey = "${account.gridKey}_${account.accountName}"
        val chats = chatLogStore.loadAll(accountKey)
        val landmarks = landmarkStore.load(account.gridKey, account.accountName)
        val outfits = outfitStore.load(account.gridKey, account.accountName)
        return PcOfflineAccountSnapshot(
            account = account,
            chatLogs = chats,
            landmarks = landmarks,
            outfits = outfits,
        )
    }
}
