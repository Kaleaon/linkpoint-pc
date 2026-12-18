package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.net.MapBlockInfo
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.floor

/**
 * Grid-aware World Map protocol codecs, tile URL resolution (NEVER falling back
 * to Second Life Agni tiles when a non-SL grid omits `map-server-url`),
 * viewport pan/zoom math, tap resolution, current-region seeding, and safe
 * slash teleport rules.
 *
 * Mirrors `winui/LinkpointWinUI/MapSearchTeleportPolicy.h:L11-L96` in Swing-free
 * Kotlin so both `PcWorldMapPanel` and headless `SelfTest.kt` share one contract.
 */
object PcWorldMapPolicy {
    // Low wire IDs (reliable requests)
    const val WIRE_PARCEL_INFO_REQUEST: Int = 54
    const val WIRE_PARCEL_INFO_REPLY: Int = 55
    const val WIRE_EVENT_INFO_REQUEST: Int = 179
    const val WIRE_EVENT_INFO_REPLY: Int = 180
    const val WIRE_JOIN_GROUP_REQUEST: Int = 343
    const val WIRE_JOIN_GROUP_REPLY: Int = 344
    const val WIRE_MAP_BLOCK_REQUEST: Int = 407
    const val WIRE_MAP_NAME_REQUEST: Int = 408
    const val WIRE_MAP_BLOCK_REPLY: Int = 409

    const val REQUESTS_RELIABLE: Boolean = true
    const val INSPECTOR_WAIT_TIMEOUT_MS: Long = 8_000L
    const val MAP_BLOCK_ACTIVE_WINDOW_MS: Long = 3_000L

    // ---- Coordinates & ratings ----------------------------------------------

    fun regionHandle(gridX: Int, gridY: Int): Long =
        ((gridX.toLong() * 256L) shl 32) or ((gridY.toLong() * 256L) and 0xFFFFFFFFL)

    fun gridCoordsFromHandle(handle: Long): Pair<Int, Int> {
        val gx = ((handle ushr 32) / 256L).toInt()
        val gy = ((handle and 0xFFFFFFFFL) / 256L).toInt()
        return gx to gy
    }

    fun gridFromGlobal(global: Double): Int = (global / 256.0).toInt().coerceAtLeast(0)

    fun localFromGlobal(global: Double): Float {
        var m = global % 256.0
        if (m < 0.0) m += 256.0
        return m.toFloat().coerceIn(1f, 254f)
    }

    fun localZFromGlobal(globalZ: Double): Float = globalZ.toFloat().coerceIn(0f, 4096f)

    fun directoryRegionHandle(gx: Double, gy: Double): Long {
        if (gx <= 0.0 && gy <= 0.0) return 0L
        return regionHandle(gridFromGlobal(gx), gridFromGlobal(gy))
    }

    fun globalToRegionHandle(gx: Double, gy: Double): Long {
        val x = floor(gx / 256.0).toInt().coerceAtLeast(0)
        val y = floor(gy / 256.0).toInt().coerceAtLeast(0)
        return regionHandle(x, y)
    }

    fun maturityLabel(flags: Long): String = when {
        (flags and 0x02L) != 0L -> "Adult"
        (flags and 0x01L) != 0L -> "Moderate"
        else -> "General"
    }

    fun ratingName(access: Int?): String = when (access) {
        13 -> "General"
        21 -> "Moderate"
        42 -> "Adult"
        254 -> "Offline"
        255 -> "Water"
        else -> "Unknown"
    }

    fun isBlockOnline(block: PcWorldMapBlock?): Boolean =
        block != null && block.name.isNotBlank() && block.access != 254 && block.access != 255

    // ---- Grid-aware tile URL resolution (NO Agni fallback) ------------------

    fun sanitizeMapServerBase(raw: String?): String? {
        if (raw == null) return null
        var t = raw.trim()
        while (t.endsWith('/')) t = t.dropLast(1)
        if (t.isEmpty()) return null
        if (t.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
        val schemeEnd = t.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = t.substring(0, schemeEnd).lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return null
        val rest = t.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/')
        if (authority.isEmpty() || authority.contains('@')) return null
        val host = authority.substringBefore(':')
        if (host.isBlank()) return null
        return t
    }

    /**
     * Extract `map-server-url` from `LoginResult.raw`.
     * Never falls back to Second Life Agni URLs when absent.
     */
    fun extractLoginMapServerUrl(loginRaw: Map<String, Any?>): String? {
        val raw = loginRaw["map-server-url"] ?: return null
        val stringified = when (raw) {
            is String -> raw
            is List<*> -> raw.firstOrNull()?.toString().orEmpty()
            else -> raw.toString()
        }
        return sanitizeMapServerBase(stringified)
    }

    fun resolveTileUrl(
        gridX: Int,
        gridY: Int,
        mapServerUrl: String?,
        zoomLevel: Int = 1,
    ): String? {
        if (gridX < 0 || gridY < 0) return null
        val base = sanitizeMapServerBase(mapServerUrl) ?: return null
        val z = zoomLevel.coerceIn(1, 8)
        val step = 1 shl (z - 1)
        val ax = (gridX / step) * step
        val ay = (gridY / step) * step
        return "$base/map-$z-$ax-$ay-objects.jpg"
    }

    // ---- MapBlock request / merge / waiter / seeding ------------------------

    fun requestMapBlocks(
        connected: Boolean,
        nameLookupPending: Boolean,
        nowMs: Long,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
    ): PcMapBlockRequestDecision {
        if (!connected || nameLookupPending) {
            return PcMapBlockRequestDecision(send = false)
        }
        return PcMapBlockRequestDecision(
            send = true,
            loX = minOf(minX, maxX).coerceIn(0, 65535),
            hiX = maxOf(minX, maxX).coerceIn(0, 65535),
            loY = minOf(minY, maxY).coerceIn(0, 65535),
            hiY = maxOf(minY, maxY).coerceIn(0, 65535),
            activeUntilMs = nowMs + MAP_BLOCK_ACTIVE_WINDOW_MS,
        )
    }

    fun mergeMapBlocks(
        store: MutableMap<Pair<Int, Int>, PcWorldMapBlock>,
        incoming: List<PcWorldMapBlock>,
    ): Int {
        var stored = 0
        for (b in incoming) {
            if (!(b.x > 0 || b.y > 0)) continue
            store[b.x to b.y] = b
            stored++
        }
        return stored
    }

    fun nameLookupWaiterCompletes(
        hasWaiter: Boolean,
        targetName: String?,
        blocks: List<PcWorldMapBlock>,
        nowMs: Long,
        mapBlockActiveUntilMs: Long,
    ): Boolean {
        if (!hasWaiter) return false
        if (targetName == null) return true
        if (blocks.any { it.name.equals(targetName, ignoreCase = true) }) return true
        if (blocks.any { it.x == 0 && it.y == 0 && it.name.isBlank() }) return true
        return blocks.isEmpty() && nowMs >= mapBlockActiveUntilMs
    }

    fun seedCurrentRegionBlock(
        handle: Long,
        gridX: Int,
        gridY: Int,
        regionName: String?,
        access: Int?,
        waterHeight: Float?,
        nearbyCount: Int,
        existing: PcWorldMapBlock?,
    ): PcWorldMapBlock? {
        if (handle == 0L || regionName.isNullOrBlank()) return null
        if (existing != null && existing.name == regionName) return null
        return PcWorldMapBlock(
            x = gridX,
            y = gridY,
            name = regionName,
            access = access ?: 13,
            regionFlags = 0L,
            waterHeight = (waterHeight ?: 20f).toInt().coerceIn(0, 255),
            agents = (nearbyCount + 1).coerceIn(1, 255),
            mapImageId = Uuid.ZERO,
        )
    }

    // ---- Viewport & Tap resolution ------------------------------------------

    fun screenToGrid(
        viewport: PcWorldMapViewport,
        tapX: Float,
        tapY: Float,
        widthPx: Float,
        heightPx: Float,
    ): Pair<Float, Float> {
        val safe = viewport.tileSizePx.coerceAtLeast(1f)
        val wx = viewport.centerGridX + (tapX - widthPx / 2f) / safe
        val wy = viewport.centerGridY - (tapY - heightPx / 2f) / safe
        return wx to wy
    }

    fun gridToScreen(
        viewport: PcWorldMapViewport,
        worldX: Float,
        worldY: Float,
        widthPx: Float,
        heightPx: Float,
    ): Pair<Float, Float> {
        val sx = widthPx / 2f + (worldX - viewport.centerGridX) * viewport.tileSizePx
        val sy = heightPx / 2f - (worldY - viewport.centerGridY) * viewport.tileSizePx
        return sx to sy
    }

    fun panByPixels(viewport: PcWorldMapViewport, panX: Float, panY: Float): PcWorldMapViewport {
        val safe = viewport.tileSizePx.coerceAtLeast(1f)
        return viewport.copy(
            centerGridX = (viewport.centerGridX - panX / safe).coerceIn(0f, 65535f),
            centerGridY = (viewport.centerGridY + panY / safe).coerceIn(0f, 65535f),
        )
    }

    fun resolveTap(
        worldX: Float,
        worldY: Float,
        block: PcWorldMapBlock?,
        currentGridX: Int,
        currentGridY: Int,
        currentRegionName: String?,
        currentAccess: Int?,
    ): PcWorldMapTapResult {
        val gx = floor(worldX.toDouble()).toInt()
        val gy = floor(worldY.toDouble()).toInt()
        if (gx < 0 || gy < 0) {
            return PcWorldMapTapResult(online = false, gridX = gx, gridY = gy)
        }
        val isCurrent = gx == currentGridX && gy == currentGridY
        if (!isCurrent && !isBlockOnline(block)) {
            return PcWorldMapTapResult(
                online = false,
                gridX = gx,
                gridY = gy,
                regionName = block?.name.orEmpty(),
                access = block?.access,
            )
        }
        val lx = ((worldX - gx) * 256f).coerceIn(1f, 254f)
        val ly = ((worldY - gy) * 256f).coerceIn(1f, 254f)
        val name = when {
            block != null && block.name.isNotBlank() -> block.name
            isCurrent && !currentRegionName.isNullOrBlank() -> currentRegionName
            else -> "Region $gx, $gy"
        }
        val access = block?.access ?: if (isCurrent) currentAccess else null
        return PcWorldMapTapResult(
            online = true,
            gridX = gx,
            gridY = gy,
            localX = lx,
            localY = ly,
            regionName = name,
            access = access,
            handle = regionHandle(gx, gy),
            agents = block?.agents ?: 0,
            waterHeight = block?.waterHeight ?: 20,
        )
    }

    // ---- Safe slash teleport ------------------------------------------------

    fun slashTeleportAction(
        connected: Boolean,
        hasScope: Boolean,
        currentRegion: String?,
        destination: String,
    ): PcSlashTeleportAction {
        if (!connected) return PcSlashTeleportAction.NOT_HANDLED
        if (hasScope) return PcSlashTeleportAction.ASYNC_TELEPORT
        if (!currentRegion.isNullOrBlank() && currentRegion.equals(destination, ignoreCase = true)) {
            return PcSlashTeleportAction.LOCAL_TELEPORT
        }
        return PcSlashTeleportAction.COULD_NOT_START
    }

    fun slashTeleportFailureLine(regionName: String, reason: String?): String {
        val cleanReason = reason?.trim().takeUnless { it.isNullOrEmpty() } ?: "Region lookup failed"
        return "Teleport to \"$regionName\" failed: $cleanReason"
    }

    fun slashTeleportCouldNotStartLine(regionName: String): String =
        "Teleport to \"$regionName\" could not be started"

    // ---- Wire binary encoders/decoders (Requirement 5) ----------------------

    /** Encode `MapBlockRequest` (Low 407): AgentData + Flags u32, EstateID u32, Godlike bool, MinX/MaxX/MinY/MaxY u16. */
    fun encodeMapBlockRequest(
        agentId: Uuid,
        sessionId: Uuid,
        flags: Int = 0,
        estateId: Int = 0,
        godlike: Boolean = false,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
    ): ByteArray {
        val loX = minOf(minX, maxX).coerceIn(0, 65535)
        val hiX = maxOf(minX, maxX).coerceIn(0, 65535)
        val loY = minOf(minY, maxY).coerceIn(0, 65535)
        val hiY = maxOf(minY, maxY).coerceIn(0, 65535)
        val out = WireWriter()
        out.uuid(agentId)
        out.uuid(sessionId)
        out.u32(flags)
        out.u32(estateId)
        out.bool(godlike)
        out.u16(loX)
        out.u16(hiX)
        out.u16(loY)
        out.u16(hiY)
        return out.toByteArray()
    }

    /** Encode `MapNameRequest` (Low 408): AgentData + Flags u32, EstateID u32, Godlike bool, Name str1. */
    fun encodeMapNameRequest(
        agentId: Uuid,
        sessionId: Uuid,
        name: String,
        flags: Int = 0,
        estateId: Int = 0,
        godlike: Boolean = false,
    ): ByteArray {
        val out = WireWriter()
        out.uuid(agentId)
        out.uuid(sessionId)
        out.u32(flags)
        out.u32(estateId)
        out.bool(godlike)
        out.str1(name.trim())
        return out.toByteArray()
    }

    /** Decode `MapBlockReply` (Low 409) body (after AgentID + Flags u32, block count u8 + entries). */
    fun decodeMapBlockReply(payload: ByteArray): List<PcWorldMapBlock> {
        val r = WireReader(payload)
        if (r.remaining() < 21) return emptyList()
        r.uuid() // AgentID
        r.u32() // Flags
        val count = r.u8()
        val blocks = ArrayList<PcWorldMapBlock>(count)
        var remaining = count
        while (remaining-- > 0 && r.remaining() >= 27) {
            val x = r.u16()
            val y = r.u16()
            val name = r.str1()
            val access = r.u8()
            val regionFlags = r.u32Unsigned()
            val waterHeight = r.u8()
            val agents = r.u8()
            val mapImageId = r.uuid()
            blocks.add(
                PcWorldMapBlock(
                    x = x,
                    y = y,
                    name = name,
                    access = access,
                    regionFlags = regionFlags,
                    waterHeight = waterHeight,
                    agents = agents,
                    mapImageId = mapImageId,
                ),
            )
        }
        return blocks
    }

    /** Encode `ParcelInfoRequest` (Low 54): AgentData + ParcelID uuid. */
    fun encodeParcelInfoRequest(agentId: Uuid, sessionId: Uuid, parcelId: Uuid): ByteArray {
        val out = WireWriter()
        out.uuid(agentId)
        out.uuid(sessionId)
        out.uuid(parcelId)
        return out.toByteArray()
    }

    /** Encode `EventInfoRequest` (Low 179): AgentData + EventID u32. */
    fun encodeEventInfoRequest(agentId: Uuid, sessionId: Uuid, eventId: Int): ByteArray {
        val out = WireWriter()
        out.uuid(agentId)
        out.uuid(sessionId)
        out.u32(eventId)
        return out.toByteArray()
    }

    fun fromCoreBlock(info: MapBlockInfo): PcWorldMapBlock = PcWorldMapBlock(
        x = info.x,
        y = info.y,
        name = info.name,
        access = info.access,
        regionFlags = info.regionFlags,
        waterHeight = info.waterHeight,
        agents = info.agents,
        mapImageId = info.mapImageId,
    )

    private class WireWriter {
        private val out = ByteArrayOutputStream()

        fun u8(v: Int) = out.write(v and 0xFF)
        fun bool(v: Boolean) = u8(if (v) 1 else 0)
        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun u32(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun uuid(u: Uuid) {
            val buf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            buf.putLong(u.mostSignificantBits)
            buf.putLong(u.leastSignificantBits)
            out.write(buf.array())
        }
        fun str1(s: String) {
            val raw = s.encodeToByteArray()
            val len = (raw.size + 1).coerceAtMost(255)
            u8(len)
            out.write(raw, 0, len - 1)
            out.write(0)
        }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private class WireReader(private val bytes: ByteArray) {
        private var pos = 0

        fun remaining(): Int = (bytes.size - pos).coerceAtLeast(0)
        fun u8(): Int = if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else 0
        fun u16(): Int {
            val lo = u8()
            val hi = u8()
            return lo or (hi shl 8)
        }
        fun u32(): Int {
            val b0 = u8()
            val b1 = u8()
            val b2 = u8()
            val b3 = u8()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }
        fun u32Unsigned(): Long = u32().toLong() and 0xFFFFFFFFL
        fun uuid(): Uuid {
            if (remaining() < 16) return Uuid.ZERO
            val buf = ByteBuffer.wrap(bytes, pos, 16).order(ByteOrder.BIG_ENDIAN)
            val msb = buf.long
            val lsb = buf.long
            pos += 16
            return Uuid(msb, lsb)
        }
        fun str1(): String {
            if (remaining() <= 0) return ""
            val len = u8().coerceAtMost(remaining())
            if (len <= 0) return ""
            val end = if (bytes[pos + len - 1] == 0.toByte()) len - 1 else len
            val out = bytes.decodeToString(pos, pos + end)
            pos += len
            return out
        }
    }
}

data class PcWorldMapBlock(
    val x: Int,
    val y: Int,
    val name: String,
    val access: Int = 13,
    val regionFlags: Long = 0L,
    val waterHeight: Int = 20,
    val agents: Int = 0,
    val mapImageId: Uuid = Uuid.ZERO,
)

data class PcMapBlockRequestDecision(
    val send: Boolean = false,
    val loX: Int = 0,
    val hiX: Int = 0,
    val loY: Int = 0,
    val hiY: Int = 0,
    val activeUntilMs: Long = 0L,
)

data class PcWorldMapViewport(
    val centerGridX: Float = 1000.5f,
    val centerGridY: Float = 1000.5f,
    val tileSizePx: Float = 64f,
    val zoomLevel: Int = 1,
)

data class PcWorldMapTapResult(
    val online: Boolean,
    val gridX: Int,
    val gridY: Int,
    val localX: Float = 128f,
    val localY: Float = 128f,
    val regionName: String = "",
    val access: Int? = null,
    val handle: Long = 0L,
    val agents: Int = 0,
    val waterHeight: Int = 20,
)

enum class PcSlashTeleportAction {
    NOT_HANDLED,
    ASYNC_TELEPORT,
    LOCAL_TELEPORT,
    COULD_NOT_START,
}

/**
 * In-memory World Map region block cache and search index for [PcWorldMapPanel].
 */
class PcWorldMapStore {
    private val lock = Any()
    private val blocks = LinkedHashMap<Pair<Int, Int>, PcWorldMapBlock>()

    fun snapshot(): Map<Pair<Int, Int>, PcWorldMapBlock> = synchronized(lock) { LinkedHashMap(blocks) }

    fun blockAt(gridX: Int, gridY: Int): PcWorldMapBlock? = synchronized(lock) { blocks[gridX to gridY] }

    fun merge(incoming: List<PcWorldMapBlock>): Int = synchronized(lock) {
        PcWorldMapPolicy.mergeMapBlocks(blocks, incoming)
    }

    fun seedCurrentRegion(
        handle: Long,
        gridX: Int,
        gridY: Int,
        regionName: String?,
        access: Int? = null,
        waterHeight: Float? = null,
        nearbyCount: Int = 0,
    ): Boolean = synchronized(lock) {
        val existing = blocks[gridX to gridY]
        val seeded = PcWorldMapPolicy.seedCurrentRegionBlock(
            handle = handle,
            gridX = gridX,
            gridY = gridY,
            regionName = regionName,
            access = access,
            waterHeight = waterHeight,
            nearbyCount = nearbyCount,
            existing = existing,
        ) ?: return false
        blocks[gridX to gridY] = seeded
        true
    }

    fun searchByName(query: String): List<PcWorldMapBlock> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return emptyList()
        return synchronized(lock) {
            blocks.values
                .filter { it.name.lowercase(Locale.US).contains(q) }
                .sortedWith(
                    compareByDescending<PcWorldMapBlock> { it.name.equals(q, ignoreCase = true) }
                        .thenByDescending { it.name.lowercase(Locale.US).startsWith(q) }
                        .thenBy { it.name.lowercase(Locale.US) },
                )
        }
    }

    fun clear() = synchronized(lock) { blocks.clear() }
}
