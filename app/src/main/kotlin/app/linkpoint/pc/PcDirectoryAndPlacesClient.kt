package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.directory.DirectoryPage
import app.linkpoint.core.directory.EventCategory
import app.linkpoint.core.directory.EventHit
import app.linkpoint.core.directory.ParcelCategory
import app.linkpoint.core.directory.PlaceHit
import app.linkpoint.core.model.GroupProfile
import app.linkpoint.core.names.DirFindFlags
import app.linkpoint.core.names.PeopleHit
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.profile.ClassifiedDetail
import app.linkpoint.core.profile.Vec3d
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Shared desktop directory-search, inspector, group-join, and Set Home wire layer
 * matching Linkpoint Android's `ViewerSessionDirectorySearchHandler.kt` and
 * `winui/LinkpointWinUI/MapSearchTeleportPolicy.h`.
 *
 * All six directory queries (`DirPlacesQuery`, `DirLandQuery`, `DirPeopleQuery`,
 * `DirEventsQuery`, `DirGroupsQuery`, `DirClassifiedQuery`), inspector waits
 * (`ParcelInfoRequest`, `EventInfoRequest`, `ClassifiedInfoRequest`, `JoinGroupRequest`),
 * `SetStartLocationRequest` (Low 324), and targeted-folder landmark creation travel
 * over the active [Circuit] with deterministic offline codecs for `--selftest`.
 */
object PcDirectoryWireIds {
    private fun low(n: Int): Int = (0xFFFF0000L or n.toLong()).toInt()

    val DIR_FIND_QUERY: Int = Msg.DirFindQuery
    val DIR_PLACES_QUERY: Int = Msg.DirPlacesQuery
    val DIR_PLACES_REPLY: Int = Msg.DirPlacesReply
    val DIR_PEOPLE_REPLY: Int = Msg.DirPeopleReply
    val DIR_EVENTS_REPLY: Int = Msg.DirEventsReply
    val DIR_GROUPS_REPLY: Int = low(38)
    val DIR_CLASSIFIED_QUERY: Int = low(39)
    val DIR_CLASSIFIED_REPLY: Int = low(41)
    val DIR_LAND_QUERY: Int = low(48)
    val DIR_LAND_REPLY: Int = low(50)

    val PARCEL_INFO_REQUEST: Int = low(54)
    val PARCEL_INFO_REPLY: Int = low(55)
    val EVENT_INFO_REQUEST: Int = low(179)
    val EVENT_INFO_REPLY: Int = low(180)
    val SET_START_LOCATION_REQUEST: Int = low(324)
    val JOIN_GROUP_REQUEST: Int = Msg.JoinGroupRequest
    val JOIN_GROUP_REPLY: Int = Msg.JoinGroupReply
    val AGENT_DATA_UPDATE_REQUEST: Int = low(386)

    const val DIRECTORY_QUERY_TIMEOUT_MS: Long = 15_000L
    const val INSPECTOR_WAIT_TIMEOUT_MS: Long = 8_000L
}

/** Six desktop Grid Search tabs matching Android `GridSearchScreen`. */
enum class GridSearchTab(val label: String) {
    PLACES("Places"),
    LAND_SALES("Land Sales"),
    EVENTS("Events"),
    GROUPS("Groups"),
    PEOPLE("People"),
    CLASSIFIEDS("Classifieds"),
}

/** Account maturity ceiling parsed from login metadata. */
enum class AccountMaturityLimit(val maxLevel: Int) {
    GENERAL(0),
    MODERATE(1),
    ADULT(2),
    ;

    val allowsModerate: Boolean get() = maxLevel >= MODERATE.maxLevel
    val allowsAdult: Boolean get() = maxLevel >= ADULT.maxLevel

    companion object {
        /**
         * Resolve the account's maturity ceiling from login response fields
         * (`max_agent_maturity`, `access`, `adult_compliant`, `maturity`).
         * Defaults to [MODERATE] when the grid omits maturity metadata so PG and
         * Moderate searches work while Adult stays gated until the grid confirms it.
         */
        fun fromLoginRaw(raw: Map<String, Any?>): AccountMaturityLimit {
            val candidates = listOf(
                raw["max_agent_maturity"],
                raw["maturity"],
                raw["access"],
                raw["max-agent-maturity"],
            ).mapNotNull { it?.toString()?.trim()?.uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }

            for (v in candidates) {
                when {
                    v == "A" || v == "ADULT" || v == "42" -> return ADULT
                    v == "M" || v == "MATURE" || v == "MODERATE" || v == "21" -> return MODERATE
                    v == "G" || v == "PG" || v == "GENERAL" || v == "13" -> return GENERAL
                }
            }
            val adultCompliant = raw["adult_compliant"]
            if (adultCompliant == true || adultCompliant?.toString()?.equals("true", ignoreCase = true) == true ||
                adultCompliant?.toString() == "1"
            ) {
                return ADULT
            }
            return MODERATE
        }
    }
}

/** Land Sales search type bitmask (SL `SearchTypeFlags` / `ST_*`). */
enum class LandSearchType(val label: String, val wireMask: Int) {
    ALL("All Land", 0xFFFFFFFF.toInt()),
    AUCTION("Auction", 1 shl 1),
    MAINLAND("Mainland", 1 shl 2),
    ESTATE("Estate", 1 shl 3),
}

/** Sort order for Land Sales (`DirLandQuery`). */
enum class LandSortOrder(val label: String, val flagBit: Int) {
    PRICE("Price", DirFindFlags.PRICES_SORT),
    PRICE_PER_SQM("Price / m²", DirFindFlags.PER_METER_SORT),
    AREA("Area", DirFindFlags.AREA_SORT),
    NAME("Name", DirFindFlags.NAME_SORT),
}

/** Classifieds search categories (SL `ClassifiedCategories`). */
enum class ClassifiedCategory(val label: String, val wireId: Int) {
    ANY("All Categories", 0),
    SHOPPING("Shopping", 1),
    LAND_RENTAL("Land Rental", 2),
    PROPERTY_RENTAL("Property Rental", 3),
    SPECIAL_ATTRACTION("Special Attraction", 4),
    NEW_PRODUCTS("New Products", 5),
    EMPLOYMENT("Employment", 6),
    WANTED("Wanted", 7),
    SERVICE("Service", 8),
    PERSONAL("Personal", 9),
}

/** Events date filter mode matching Android `GridSearchEventDateMode`. */
enum class EventDateMode(val label: String) {
    UPCOMING("Upcoming"),
    BY_DATE("By Date"),
}

/** One hit from `DirLandReply` (Low 50). */
data class LandSaleHit(
    val parcelId: Uuid,
    val name: String,
    val auction: Boolean,
    val forSale: Boolean,
    val salePrice: Int,
    val actualArea: Int,
)

/** One hit from `DirGroupsReply` (Low 38). */
data class GroupDirHit(
    val groupId: Uuid,
    val name: String,
    val members: Int,
    val searchOrder: Float,
)

/** One hit from `DirClassifiedReply` (Low 41). */
data class ClassifiedDirHit(
    val classifiedId: Uuid,
    val name: String,
    val classifiedFlags: Int,
    val creationDate: Long,
    val expirationDate: Long,
    val priceForListing: Int,
)

/** Full parcel detail from `ParcelInfoReply` (Low 55). */
data class ParcelInfoDetail(
    val parcelId: Uuid,
    val ownerId: Uuid,
    val name: String,
    val description: String,
    val actualArea: Int,
    val billableArea: Int,
    val flags: Int,
    val globalX: Float,
    val globalY: Float,
    val globalZ: Float,
    val simName: String,
    val snapshotId: Uuid,
    val dwell: Float,
    val salePrice: Int,
    val auctionId: Int,
) {
    fun maturityLabel(): String = PcDirectoryFilters.maturityLabel(flags.toLong())

    fun toTeleportLocation(): TeleportLocation? {
        val sim = simName.trim()
        if (sim.isEmpty()) return null
        val (lx, ly, lz) = PcDirectoryFilters.localCoordsFromGlobal(globalX.toDouble(), globalY.toDouble(), globalZ.toDouble())
        return TeleportLocation(sim, lx, ly, lz, label = name.trim())
    }
}

/** Full event detail from `EventInfoReply` (Low 180). */
data class EventInfoDetail(
    val eventId: Long,
    val creator: String,
    val name: String,
    val category: String,
    val description: String,
    val date: String,
    val dateUtc: Long,
    val durationMinutes: Long,
    val coverCharge: Boolean,
    val coverAmount: Long,
    val simName: String,
    val globalPos: Vec3d,
    val eventFlags: Long,
) {
    fun maturityLabel(): String = PcDirectoryFilters.maturityLabel(eventFlags)

    fun toTeleportLocation(): TeleportLocation? {
        val sim = simName.trim()
        if (sim.isEmpty()) return null
        val (lx, ly, lz) = PcDirectoryFilters.localCoordsFromGlobal(globalPos.x, globalPos.y, globalPos.z)
        return TeleportLocation(sim, lx, ly, lz, label = name.trim())
    }
}

/** Result of a `JoinGroupRequest` wait. */
data class JoinGroupResult(
    val groupId: Uuid,
    val success: Boolean,
    val message: String,
)

/**
 * Pure filter-flag encoders and coordinate helpers for Grid Search.
 * All maturity toggles are clamped against [AccountMaturityLimit].
 */
object PcDirectoryFilters {
    /** Encode maturity include bits while strictly enforcing [limit]. */
    fun encodeMaturityFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
    ): Int {
        var flags = 0
        if (includePg) flags = flags or DirFindFlags.INCLUDE_PG
        if (includeModerate && limit.allowsModerate) flags = flags or DirFindFlags.INCLUDE_MATURE
        if (includeAdult && limit.allowsAdult) flags = flags or DirFindFlags.INCLUDE_ADULT
        if (flags == 0) flags = DirFindFlags.INCLUDE_PG
        return flags
    }

    /** Encode `DirPlacesQuery` flags with maturity and sort order. */
    fun encodePlacesFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
        sortByDwell: Boolean = true,
    ): Int {
        val maturity = encodeMaturityFlags(includePg, includeModerate, includeAdult, limit)
        return if (sortByDwell) maturity or DirFindFlags.DWELL_SORT else maturity or DirFindFlags.NAME_SORT
    }

    /** Encode `DirLandQuery` flags with maturity, price/area limits, and sort direction. */
    fun encodeLandFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
        sortOrder: LandSortOrder,
        ascending: Boolean,
        maxPrice: Int?,
        minArea: Int?,
    ): Int {
        var flags = encodeMaturityFlags(includePg, includeModerate, includeAdult, limit) or sortOrder.flagBit
        if (ascending) flags = flags or DirFindFlags.SORT_ASC
        if (maxPrice != null && maxPrice > 0) flags = flags or DirFindFlags.LIMIT_BY_PRICE
        if (minArea != null && minArea > 0) flags = flags or DirFindFlags.LIMIT_BY_AREA
        return flags
    }

    /** Encode `DirFindQuery` flags for Events (`DATE_EVENTS` + maturity). */
    fun encodeEventsFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
    ): Int = DirFindFlags.DATE_EVENTS or encodeMaturityFlags(includePg, includeModerate, includeAdult, limit)

    /** Encode `DirFindQuery` flags for Groups (`GROUPS` + maturity). */
    fun encodeGroupsFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
    ): Int = DirFindFlags.GROUPS or encodeMaturityFlags(includePg, includeModerate, includeAdult, limit)

    /** Encode `DirClassifiedQuery` flags (ClassifiedQueryFlags: bit 2 PG, bit 3 Mature, bit 6 Adult). */
    fun encodeClassifiedFlags(
        includePg: Boolean,
        includeModerate: Boolean,
        includeAdult: Boolean,
        limit: AccountMaturityLimit,
    ): Int {
        var flags = 0
        if (includePg) flags = flags or 0x04
        if (includeModerate && limit.allowsModerate) flags = flags or 0x08
        if (includeAdult && limit.allowsAdult) flags = flags or 0x40
        if (flags == 0) flags = 0x04
        return flags
    }

    /** Maturity label per `MapSearchTeleportPolicy.h:L31-L32` (Adult 0x02 wins over Moderate 0x01, else General). */
    fun maturityLabel(flags: Long): String = when {
        (flags and 0x02L) != 0L -> "Adult"
        (flags and 0x01L) != 0L -> "Moderate"
        else -> "General"
    }

    /** Convert global coordinates to clamped local region coordinates (x/y 1..254, z 0..4095). */
    fun localCoordsFromGlobal(gx: Double, gy: Double, gz: Double): Triple<Int, Int, Int> {
        val lx = (((gx % 256.0) + 256.0) % 256.0).toInt().coerceIn(1, 254)
        val ly = (((gy % 256.0) + 256.0) % 256.0).toInt().coerceIn(1, 254)
        val lz = floor(gz).toInt().coerceIn(0, PcSlurlParser.MAX_Z)
        return Triple(lx, ly, lz)
    }

    /** Encode Events day token: `"u"` for upcoming, or signed decimal day offset (e.g. `"-1"`, `"0"`, `"1"`). */
    fun encodeEventDayToken(mode: EventDateMode, dayOffset: Int): String = when (mode) {
        EventDateMode.UPCOMING -> "u"
        EventDateMode.BY_DATE -> dayOffset.coerceIn(-30, 365).toString()
    }
}

/**
 * Pure wire encoders and decoders for the six directory families, inspector queries,
 * `JoinGroupRequest`/`Reply`, `AgentDataUpdateRequest`, and `SetStartLocationRequest`.
 */
object PcDirectoryCodec {
    private fun agentData(agentId: Uuid, sessionId: Uuid): WireWriter =
        WireWriter().uuid(agentId).uuid(sessionId)

    fun encodeDirPlacesQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        text: String,
        flags: Int,
        category: Int,
        simName: String,
        queryStart: Int,
    ): Outgoing = Messages.dirPlacesQuery(agentId, sessionId, queryId, text, flags, category, simName, queryStart)

    fun encodeDirLandQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        flags: Int,
        searchType: Int,
        price: Int,
        area: Int,
        queryStart: Int,
    ): Outgoing = Outgoing(
        PcDirectoryWireIds.DIR_LAND_QUERY,
        agentData(agentId, sessionId)
            .uuid(queryId)
            .u32(flags.toLong() and 0xFFFFFFFFL)
            .u32(searchType.toLong() and 0xFFFFFFFFL)
            .s32(price)
            .s32(area)
            .s32(queryStart)
            .toByteArray(),
        true,
    )

    fun encodeDirPeopleQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        text: String,
        queryStart: Int,
    ): Outgoing = Messages.dirFindQuery(agentId, sessionId, queryId, text, DirFindFlags.PEOPLE, queryStart)

    fun encodeDirEventsQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        text: String,
        dayToken: String,
        category: Int,
        flags: Int,
        queryStart: Int,
    ): Outgoing = Messages.dirFindQuery(
        agentId,
        sessionId,
        queryId,
        "$dayToken|$category|${text.trim()}",
        flags or DirFindFlags.DATE_EVENTS,
        queryStart,
    )

    fun encodeDirGroupsQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        text: String,
        flags: Int,
        queryStart: Int,
    ): Outgoing = Messages.dirFindQuery(
        agentId,
        sessionId,
        queryId,
        text.trim(),
        flags or DirFindFlags.GROUPS,
        queryStart,
    )

    fun encodeDirClassifiedQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        text: String,
        flags: Int,
        category: Int,
        queryStart: Int,
    ): Outgoing = Outgoing(
        PcDirectoryWireIds.DIR_CLASSIFIED_QUERY,
        agentData(agentId, sessionId)
            .uuid(queryId)
            .str1(text.trim())
            .u32(flags.toLong() and 0xFFFFFFFFL)
            .u32(category.toLong() and 0xFFFFFFFFL)
            .s32(queryStart)
            .toByteArray(),
        true,
    )

    fun encodeParcelInfoRequest(agentId: Uuid, sessionId: Uuid, parcelId: Uuid): Outgoing = Outgoing(
        PcDirectoryWireIds.PARCEL_INFO_REQUEST,
        agentData(agentId, sessionId).uuid(parcelId).toByteArray(),
        true,
    )

    fun encodeEventInfoRequest(agentId: Uuid, sessionId: Uuid, eventId: Long): Outgoing = Outgoing(
        PcDirectoryWireIds.EVENT_INFO_REQUEST,
        agentData(agentId, sessionId).u32(eventId and 0xFFFFFFFFL).toByteArray(),
        true,
    )

    fun encodeJoinGroupRequest(agentId: Uuid, sessionId: Uuid, groupId: Uuid): Outgoing =
        Messages.joinGroupRequest(agentId, sessionId, groupId)

    fun encodeAgentDataUpdateRequest(agentId: Uuid, sessionId: Uuid): Outgoing = Outgoing(
        PcDirectoryWireIds.AGENT_DATA_UPDATE_REQUEST,
        agentData(agentId, sessionId).toByteArray(),
        true,
    )

    /** `SetStartLocationRequest` (Low 324, reliable): sets Home to the agent's current location. */
    fun encodeSetStartLocationRequest(agentId: Uuid, sessionId: Uuid): Outgoing = Outgoing(
        PcDirectoryWireIds.SET_START_LOCATION_REQUEST,
        agentData(agentId, sessionId)
            .str1("")
            .u32(1L)
            .vec3(0f, 0f, 0f)
            .vec3(0f, 0f, 0f)
            .toByteArray(),
        true,
    )

    fun decodeDirPlacesReply(body: ByteArray): Triple<Uuid, List<PlaceHit>, Int> {
        val r = WireReader(body)
        r.uuid() // AgentID
        val queryBlocks = r.u8()
        require(queryBlocks > 0) { "DirPlacesReply missing QueryData" }
        val queryId = r.uuid()
        var i = 1
        while (i < queryBlocks) {
            r.uuid()
            i++
        }
        val replyCount = r.u8()
        val hits = ArrayList<PlaceHit>(replyCount)
        var j = 0
        while (j < replyCount) {
            val parcelId = r.uuid()
            val name = r.str1()
            val forSale = r.bool()
            val auction = r.bool()
            val dwell = r.f32()
            if (parcelId != Uuid.ZERO) {
                hits.add(PlaceHit(parcelId, name, forSale, auction, dwell))
            }
            j++
        }
        var status = 0
        if (r.remaining > 0) {
            val statusBlocks = r.u8()
            var k = 0
            while (k < statusBlocks && r.remaining >= 4) {
                status = status or r.u32().toInt()
                k++
            }
        }
        return Triple(queryId, hits, status)
    }

    fun decodeDirLandReply(body: ByteArray): Pair<Uuid, List<LandSaleHit>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        val queryId = r.uuid()
        val count = r.u8()
        val hits = ArrayList<LandSaleHit>(count)
        var i = 0
        while (i < count) {
            val parcelId = r.uuid()
            val name = r.str1()
            val auction = r.bool()
            val forSale = r.bool()
            val salePrice = r.s32()
            val actualArea = r.s32()
            if (parcelId != Uuid.ZERO) {
                hits.add(LandSaleHit(parcelId, name, auction, forSale, salePrice, actualArea))
            }
            i++
        }
        return queryId to hits
    }

    fun decodeDirGroupsReply(body: ByteArray): Pair<Uuid, List<GroupDirHit>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        val queryId = r.uuid()
        val count = r.u8()
        val hits = ArrayList<GroupDirHit>(count)
        var i = 0
        while (i < count) {
            val groupId = r.uuid()
            val groupName = r.str1()
            val members = r.s32()
            val searchOrder = r.f32()
            if (groupId != Uuid.ZERO) {
                hits.add(GroupDirHit(groupId, groupName, members, searchOrder))
            }
            i++
        }
        return queryId to hits
    }

    fun decodeDirClassifiedReply(body: ByteArray): Pair<Uuid, List<ClassifiedDirHit>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        val queryId = r.uuid()
        val count = r.u8()
        val hits = ArrayList<ClassifiedDirHit>(count)
        var i = 0
        while (i < count) {
            val classifiedId = r.uuid()
            val name = r.str1()
            val classifiedFlags = r.u8()
            val creationDate = r.u32()
            val expirationDate = r.u32()
            val priceForListing = r.s32()
            if (classifiedId != Uuid.ZERO) {
                hits.add(ClassifiedDirHit(classifiedId, name, classifiedFlags, creationDate, expirationDate, priceForListing))
            }
            i++
        }
        return queryId to hits
    }

    fun decodeParcelInfoReply(body: ByteArray): ParcelInfoDetail {
        val r = WireReader(body)
        r.uuid() // AgentID
        val parcelId = r.uuid()
        val ownerId = r.uuid()
        val name = r.str1()
        val desc = r.str1()
        val actualArea = r.s32()
        val billableArea = r.s32()
        val flags = r.u8()
        val globalX = r.f32()
        val globalY = r.f32()
        val globalZ = r.f32()
        val simName = r.str1()
        val snapshotId = r.uuid()
        val dwell = r.f32()
        val salePrice = r.s32()
        val auctionId = r.s32()
        return ParcelInfoDetail(
            parcelId = parcelId,
            ownerId = ownerId,
            name = name,
            description = desc,
            actualArea = actualArea,
            billableArea = billableArea,
            flags = flags,
            globalX = globalX,
            globalY = globalY,
            globalZ = globalZ,
            simName = simName,
            snapshotId = snapshotId,
            dwell = dwell,
            salePrice = salePrice,
            auctionId = auctionId,
        )
    }

    fun decodeEventInfoReply(body: ByteArray): EventInfoDetail {
        val r = WireReader(body)
        r.uuid() // AgentID
        val eventId = r.u32()
        val creator = r.str1()
        val name = r.str1()
        val category = r.str1()
        val desc = r.str2()
        val date = r.str1()
        val dateUtc = r.u32()
        val duration = r.u32()
        val cover = r.u32()
        val amount = r.u32()
        val simName = r.str1()
        val pos = r.vec3d()
        val eventFlags = r.u32()
        return EventInfoDetail(
            eventId = eventId,
            creator = creator,
            name = name,
            category = category,
            description = desc,
            date = date,
            dateUtc = dateUtc,
            durationMinutes = duration,
            coverCharge = cover != 0L,
            coverAmount = amount,
            simName = simName,
            globalPos = Vec3d(pos[0], pos[1], pos[2]),
            eventFlags = eventFlags,
        )
    }

    fun decodeJoinGroupReply(body: ByteArray): Pair<Uuid, Boolean> {
        val r = WireReader(body)
        r.uuid() // AgentID
        val groupId = r.uuid()
        val success = r.bool()
        return groupId to success
    }
}

/**
 * Keyed inspector wait table implementing the exact rules in
 * `winui/LinkpointWinUI/MapSearchTeleportPolicy.h:L67-L72`:
 * - Registering a new wait for the same key cancels the previous wait.
 * - Completing removes and resolves the wait.
 * - Cleanup removes ONLY if the stored wait is still the caller's own wait.
 * - `cancelAll()` cancels and clears every pending wait on login/teardown.
 */
class InspectorWaitRegistry<K : Any, V>(
    val timeoutMs: Long = PcDirectoryWireIds.INSPECTOR_WAIT_TIMEOUT_MS,
) {
    private val waits = ConcurrentHashMap<K, CompletableDeferred<V>>()

    fun register(key: K): CompletableDeferred<V> {
        val next = CompletableDeferred<V>()
        val prev = waits.put(key, next)
        prev?.cancel()
        return next
    }

    fun complete(key: K, value: V): Boolean {
        val wait = waits.remove(key) ?: return false
        return wait.complete(value)
    }

    fun cleanup(key: K, ownWait: CompletableDeferred<V>): Boolean =
        waits.remove(key, ownWait)

    fun cancelAll() {
        val snapshot = waits.keys.toList()
        for (k in snapshot) {
            waits.remove(k)?.cancel()
        }
    }

    fun pendingCount(): Int = waits.size

    suspend fun await(key: K, onSend: () -> Unit): V? {
        val wait = register(key)
        return try {
            onSend()
            withTimeoutOrNull(timeoutMs) { wait.await() }
        } finally {
            cleanup(key, wait)
        }
    }
}

/**
 * Live desktop protocol bridge for Grid Search (all six directory queries),
 * inspector details (parcel, event, classified, group profile), group join,
 * Set Home (`SetStartLocationRequest`), and targeted-folder landmark creation.
 */
class PcDirectoryAndPlacesClient(
    private val session: ViewerSession? = null,
    private val isConnectedProvider: () -> Boolean = {
        session?.state?.value == app.linkpoint.core.model.ConnectionState.CONNECTED
    },
    private val rawSender: ((Outgoing) -> Boolean)? = null,
    private val directoryTimeoutMs: Long = PcDirectoryWireIds.DIRECTORY_QUERY_TIMEOUT_MS,
    inspectorTimeoutMs: Long = PcDirectoryWireIds.INSPECTOR_WAIT_TIMEOUT_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var circuit: Circuit? = null
    @Volatile private var circuitJob: Job? = null
    @Volatile private var agentId: Uuid = Uuid.ZERO
    @Volatile private var sessionId: Uuid = Uuid.ZERO

    private val placesWaits = ConcurrentHashMap<Uuid, CompletableDeferred<Pair<List<PlaceHit>, Int>>>()
    private val landWaits = ConcurrentHashMap<Uuid, CompletableDeferred<List<LandSaleHit>>>()
    private val groupsWaits = ConcurrentHashMap<Uuid, CompletableDeferred<List<GroupDirHit>>>()
    private val classifiedWaits = ConcurrentHashMap<Uuid, CompletableDeferred<List<ClassifiedDirHit>>>()

    val parcelInfoWaits = InspectorWaitRegistry<Uuid, ParcelInfoDetail>(inspectorTimeoutMs)
    val eventInfoWaits = InspectorWaitRegistry<Long, EventInfoDetail>(inspectorTimeoutMs)
    val classifiedDetailWaits = InspectorWaitRegistry<Uuid, ClassifiedDetail?>(inspectorTimeoutMs)
    val joinGroupWaits = InspectorWaitRegistry<Uuid, Boolean>(inspectorTimeoutMs)

    fun configureCredentials(agentId: Uuid, sessionId: Uuid) {
        this.agentId = agentId
        this.sessionId = sessionId
    }

    /** Attach to the active simulator [Circuit] to observe directory & inspector replies. */
    fun attachCircuit(newCircuit: Circuit) {
        circuitJob?.cancel()
        circuit = newCircuit
        circuitJob = scope.launch {
            newCircuit.messages.collect { received ->
                handleReceivedPacket(received)
            }
        }
    }

    /** Cancel all pending waits and detach from the current circuit. */
    fun detach() {
        circuitJob?.cancel()
        circuitJob = null
        circuit = null
        cancelAllWaits()
    }

    fun cancelAllWaits() {
        for (k in placesWaits.keys.toList()) placesWaits.remove(k)?.cancel()
        for (k in landWaits.keys.toList()) landWaits.remove(k)?.cancel()
        for (k in groupsWaits.keys.toList()) groupsWaits.remove(k)?.cancel()
        for (k in classifiedWaits.keys.toList()) classifiedWaits.remove(k)?.cancel()
        parcelInfoWaits.cancelAll()
        eventInfoWaits.cancelAll()
        classifiedDetailWaits.cancelAll()
        joinGroupWaits.cancelAll()
    }

    fun stop() {
        detach()
        scope.cancel()
    }

    private fun sendPacket(msg: Outgoing): Boolean {
        val sender = rawSender
        if (sender != null) return sender(msg)
        val c = circuit ?: return false
        if (!isConnectedProvider()) return false
        c.send(msg)
        return true
    }

    /** Feed a raw received UDP packet into the directory & inspector dispatchers. */
    fun handleReceivedPacket(received: Received) {
        when (received.id) {
            PcDirectoryWireIds.DIR_PLACES_REPLY -> runCatching {
                val (queryId, hits, status) = PcDirectoryCodec.decodeDirPlacesReply(received.body)
                placesWaits.remove(queryId)?.complete(hits to status)
            }
            PcDirectoryWireIds.DIR_LAND_REPLY -> runCatching {
                val (queryId, hits) = PcDirectoryCodec.decodeDirLandReply(received.body)
                landWaits.remove(queryId)?.complete(hits)
            }
            PcDirectoryWireIds.DIR_GROUPS_REPLY -> runCatching {
                val (queryId, hits) = PcDirectoryCodec.decodeDirGroupsReply(received.body)
                groupsWaits.remove(queryId)?.complete(hits)
            }
            PcDirectoryWireIds.DIR_CLASSIFIED_REPLY -> runCatching {
                val (queryId, hits) = PcDirectoryCodec.decodeDirClassifiedReply(received.body)
                classifiedWaits.remove(queryId)?.complete(hits)
            }
            PcDirectoryWireIds.PARCEL_INFO_REPLY -> runCatching {
                val detail = PcDirectoryCodec.decodeParcelInfoReply(received.body)
                parcelInfoWaits.complete(detail.parcelId, detail)
            }
            PcDirectoryWireIds.EVENT_INFO_REPLY -> runCatching {
                val detail = PcDirectoryCodec.decodeEventInfoReply(received.body)
                eventInfoWaits.complete(detail.eventId, detail)
            }
            PcDirectoryWireIds.JOIN_GROUP_REPLY -> runCatching {
                val (groupId, success) = PcDirectoryCodec.decodeJoinGroupReply(received.body)
                joinGroupWaits.complete(groupId, success)
            }
        }
    }

    // ---- Six directory query verbs -------------------------------------------------

    suspend fun searchPlaces(
        text: String,
        queryStart: Int = 0,
        category: Int = ParcelCategory.ANY,
        flags: Int = DirFindFlags.DWELL_SORT or DirFindFlags.INCLUDE_ALL_MATURITIES,
        simName: String = "",
    ): DirectoryPage<PlaceHit>? {
        val cleanSim = simName.trim()
        // If no region filter and we have a session without rawSender override, delegate or use direct wire path.
        if (cleanSim.isEmpty() && rawSender == null && circuit == null && session != null) {
            return session.searchPlaces(text, queryStart, category, flags)
        }
        val queryId = Uuid.random()
        val wait = CompletableDeferred<Pair<List<PlaceHit>, Int>>()
        placesWaits[queryId] = wait
        val sent = sendPacket(
            PcDirectoryCodec.encodeDirPlacesQuery(agentId, sessionId, queryId, text.trim(), flags, category, cleanSim, queryStart),
        )
        if (!sent) {
            placesWaits.remove(queryId, wait)
            return if (cleanSim.isEmpty() && session != null) {
                session.searchPlaces(text, queryStart, category, flags)
            } else {
                null
            }
        }
        val reply = withTimeoutOrNull(directoryTimeoutMs) { wait.await() }
        placesWaits.remove(queryId, wait)
        if (reply == null) return null
        val page = DirectoryPage(queryId, queryStart, reply.first, reply.second)
        session?.directoryStore?.recordPlaces(page)
        return page
    }

    suspend fun searchLandSales(
        queryStart: Int = 0,
        flags: Int = DirFindFlags.PRICES_SORT or DirFindFlags.INCLUDE_ALL_MATURITIES,
        searchType: Int = LandSearchType.ALL.wireMask,
        maxPrice: Int = 0,
        minArea: Int = 0,
    ): DirectoryPage<LandSaleHit>? {
        val queryId = Uuid.random()
        val wait = CompletableDeferred<List<LandSaleHit>>()
        landWaits[queryId] = wait
        val sent = sendPacket(
            PcDirectoryCodec.encodeDirLandQuery(agentId, sessionId, queryId, flags, searchType, maxPrice, minArea, queryStart),
        )
        if (!sent) {
            landWaits.remove(queryId, wait)
            return null
        }
        val hits = withTimeoutOrNull(directoryTimeoutMs) { wait.await() }
        landWaits.remove(queryId, wait)
        return hits?.let { DirectoryPage(queryId, queryStart, it, 0) }
    }

    suspend fun searchPeople(text: String, queryStart: Int = 0): List<PeopleHit>? {
        val s = session ?: return null
        return s.searchPeople(text, queryStart)
    }

    suspend fun searchEvents(
        text: String,
        queryStart: Int = 0,
        day: String = "u",
        category: Int = EventCategory.ALL,
        flags: Int = DirFindFlags.DATE_EVENTS or DirFindFlags.INCLUDE_ALL_MATURITIES,
    ): DirectoryPage<EventHit>? {
        val s = session ?: return null
        return s.searchEvents(text, queryStart, day, category, flags)
    }

    suspend fun searchGroups(
        text: String,
        queryStart: Int = 0,
        flags: Int = DirFindFlags.GROUPS or DirFindFlags.INCLUDE_ALL_MATURITIES,
    ): DirectoryPage<GroupDirHit>? {
        val queryId = Uuid.random()
        val wait = CompletableDeferred<List<GroupDirHit>>()
        groupsWaits[queryId] = wait
        val sent = sendPacket(
            PcDirectoryCodec.encodeDirGroupsQuery(agentId, sessionId, queryId, text, flags, queryStart),
        )
        if (!sent) {
            groupsWaits.remove(queryId, wait)
            return null
        }
        val hits = withTimeoutOrNull(directoryTimeoutMs) { wait.await() }
        groupsWaits.remove(queryId, wait)
        return hits?.let { DirectoryPage(queryId, queryStart, it, 0) }
    }

    suspend fun searchClassifieds(
        text: String,
        queryStart: Int = 0,
        category: Int = ClassifiedCategory.ANY.wireId,
        flags: Int = 0x04 or 0x08 or 0x40,
    ): DirectoryPage<ClassifiedDirHit>? {
        val queryId = Uuid.random()
        val wait = CompletableDeferred<List<ClassifiedDirHit>>()
        classifiedWaits[queryId] = wait
        val sent = sendPacket(
            PcDirectoryCodec.encodeDirClassifiedQuery(agentId, sessionId, queryId, text, flags, category, queryStart),
        )
        if (!sent) {
            classifiedWaits.remove(queryId, wait)
            return null
        }
        val hits = withTimeoutOrNull(directoryTimeoutMs) { wait.await() }
        classifiedWaits.remove(queryId, wait)
        return hits?.let { DirectoryPage(queryId, queryStart, it, 0) }
    }

    // ---- Inspector & action verbs (8,000 ms timeout + supersede cancellation) --------

    suspend fun requestParcelInfo(parcelId: Uuid): ParcelInfoDetail? {
        if (parcelId == Uuid.ZERO) return null
        return parcelInfoWaits.await(parcelId) {
            if (!sendPacket(PcDirectoryCodec.encodeParcelInfoRequest(agentId, sessionId, parcelId))) {
                parcelInfoWaits.cancelAll()
            }
        }
    }

    suspend fun requestEventInfo(eventId: Long): EventInfoDetail? {
        if (eventId <= 0L) return null
        return eventInfoWaits.await(eventId) {
            if (!sendPacket(PcDirectoryCodec.encodeEventInfoRequest(agentId, sessionId, eventId))) {
                eventInfoWaits.cancelAll()
            }
        }
    }

    suspend fun requestClassifiedDetail(classifiedId: Uuid): ClassifiedDetail? {
        val s = session ?: return null
        if (classifiedId == Uuid.ZERO) return null
        val wait = classifiedDetailWaits.register(classifiedId)
        val job = scope.launch {
            val res = runCatching { s.requestClassifiedDetail(classifiedId) }.getOrNull()
            wait.complete(res)
        }
        return try {
            withTimeoutOrNull(classifiedDetailWaits.timeoutMs) { wait.await() }
        } finally {
            job.cancel()
            classifiedDetailWaits.cleanup(classifiedId, wait)
        }
    }

    /** Returns cached [GroupProfile] immediately, or requests it and waits up to 8,000 ms. */
    suspend fun requestGroupProfile(groupId: Uuid): GroupProfile? {
        val s = session ?: return null
        s.groupStore.profiles.value[groupId]?.let { return it }
        runCatching { s.requestGroupProfile(groupId) }.onFailure { return null }
        return withTimeoutOrNull(PcDirectoryWireIds.INSPECTOR_WAIT_TIMEOUT_MS) {
            s.groupStore.profiles.firstOrNull { it.containsKey(groupId) }?.get(groupId)
        }
    }

    /**
     * Send `JoinGroupRequest` (Low 343) and wait up to 8,000 ms for `JoinGroupReply` (Low 344).
     * On success when connected, sends `AgentDataUpdateRequest` (Low 386) per
     * `MapSearchTeleportPolicy.h:L73-L77`.
     */
    suspend fun joinGroup(groupId: Uuid, knownGroupName: String? = null): JoinGroupResult {
        val label = knownGroupName?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.groupStore?.profiles?.value?.get(groupId)?.name?.takeIf { it.isNotBlank() }
            ?: "group"
        val ok = joinGroupWaits.await(groupId) {
            val sent = sendPacket(PcDirectoryCodec.encodeJoinGroupRequest(agentId, sessionId, groupId))
            if (!sent) {
                joinGroupWaits.complete(groupId, false)
            }
        } ?: false
        if (ok) {
            if (isConnectedProvider()) {
                sendPacket(PcDirectoryCodec.encodeAgentDataUpdateRequest(agentId, sessionId))
            }
            return JoinGroupResult(groupId, true, "Joined $label")
        }
        return JoinGroupResult(groupId, false, "Could not join $label")
    }

    /** Send `SetStartLocationRequest` (Low 324, reliable) to set Home at the agent's current position. */
    fun setHomeHere(): Boolean {
        if (!isConnectedProvider() && rawSender == null) return false
        return sendPacket(PcDirectoryCodec.encodeSetStartLocationRequest(agentId, sessionId))
    }

    /**
     * Create a landmark at the agent's current position inside [targetFolderId]
     * (`CreateInventoryItem`, Low 305, Type = 3, InvType = 3).
     */
    fun createLandmarkInFolder(targetFolderId: Uuid, name: String, description: String = ""): Boolean {
        val cleanName = PcPlacesLogic.sanitizeLandmarkName(name)
        if (cleanName.isEmpty()) return false
        val cleanDesc = PcPlacesLogic.sanitizeLandmarkDescription(description)
        if (!isConnectedProvider() && rawSender == null) return false
        return sendPacket(
            Messages.createInventoryItem(
                agentId,
                sessionId,
                targetFolderId,
                Uuid.ZERO,
                0x7FFFFFFF,
                3,
                3,
                0,
                cleanName,
                cleanDesc,
            ),
        )
    }
}
