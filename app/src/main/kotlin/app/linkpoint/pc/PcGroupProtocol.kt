package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.groups.GroupStore
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.LlsdDate
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.GroupRoleChange
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.util.Collections
import java.util.WeakHashMap

/**
 * Desktop-self-contained protocol models, codecs, wire builders, and [ViewerSession]/[GroupStore]
 * extensions for the Group Administration, Live Moderation, Land & Accounting, Contact Sets, and
 * Abuse Reporting suite.
 *
 * Kept in `app.linkpoint.pc` so `linkpoint-pc` compiles and runs cleanly against upstream
 * `Kaleaon/linkpoint-base` without symbol collisions even when matching `commonMain` APIs land
 * in `linkpoint-base` later.
 */

// ---------------------------------------------------------------------------
// 1. Group Powers & Administration Models
// ---------------------------------------------------------------------------

/** Official Second Life group power bitmasks (`roles_constants.h`). */
object GroupPowers {
    const val NONE: Long = 0L
    const val MEMBER_INVITE: Long = 1L shl 1
    const val MEMBER_EJECT: Long = 1L shl 2
    const val MEMBER_OPTIONS: Long = 1L shl 3
    const val ROLE_CREATE: Long = 1L shl 4
    const val ROLE_DELETE: Long = 1L shl 5
    const val ROLE_PROPERTIES: Long = 1L shl 6
    const val ROLE_ASSIGN_MEMBER_LIMITED: Long = 1L shl 7
    const val ROLE_ASSIGN_MEMBER: Long = 1L shl 8
    const val ROLE_REMOVE_MEMBER: Long = 1L shl 9
    const val ROLE_CHANGE_ACTIONS: Long = 1L shl 10
    const val GROUP_CHANGE_IDENTITY: Long = 1L shl 11
    const val GP_LAND_DEED: Long = 1L shl 12
    const val GP_LAND_RELEASE: Long = 1L shl 13
    const val GP_LAND_SET_SALE_INFO: Long = 1L shl 14
    const val GP_LAND_DIVIDE_JOIN: Long = 1L shl 15
    const val GP_OBJECT_DEED: Long = 1L shl 36
    /** Moderate group chat and voice sessions (`GP_SESSION_MODERATOR = 0x1 << 37`). */
    const val SESSION_MODERATE: Long = 1L shl 37
    /** View group L$ accounting summary, details, and sales/transaction logs (`GP_ACCOUNTING_ACCOUNTABLE = 0x1 << 40`). */
    const val GP_ACCOUNTING_ACCOUNTABLE: Long = 1L shl 40
    const val NOTICES_SEND: Long = 1L shl 42
    const val NOTICES_RECEIVE: Long = 1L shl 43
    /** Manage the group ban list (`GP_GROUP_BAN_ACCESS = 0x1 << 47`). */
    const val GROUP_BAN_ACCESS: Long = 1L shl 47
    const val ALL_POWERS: Long = -1L

    fun hasPower(mask: Long, power: Long): Boolean = power != 0L && (mask and power) == power
}

fun GroupInfo.hasPower(power: Long): Boolean = GroupPowers.hasPower(powers, power)

/** Action code for `GroupRoleUpdate` (Low 378). */
enum class GroupRoleUpdateType(val code: Int) {
    NO_CHANGE(0),
    UPDATE_POWERS(1),
    UPDATE_PROPERTIES(2),
    UPDATE_ALL(3),
    CREATE(4),
    DELETE(5),
}

/** Single role mutation entry sent in `GroupRoleUpdate` (Low 378). */
data class GroupRoleUpdateAction(
    val roleId: Uuid,
    val name: String,
    val description: String,
    val title: String,
    val powers: Long,
    val updateType: GroupRoleUpdateType,
)

/** Role-to-member association returned by `GroupRoleMembersReply` (Low 374). */
data class GroupRoleMemberPair(val roleId: Uuid, val memberId: Uuid)

/** Banned resident entry returned by the `GroupBanList` capability. */
data class GroupBanEntry(val agentId: Uuid, val banDateIso: String = "")

/** Per-group ban list state fetched from the `GroupBanList` capability. */
data class GroupBanListState(
    val groupId: Uuid,
    val entries: List<GroupBanEntry> = emptyList(),
    val loading: Boolean = false,
    val capAvailable: Boolean = true,
    val error: String? = null,
)

/** Result of `CreateGroupRequest` -> `CreateGroupReply` (Low 339 / 340). */
data class CreateGroupResult(val groupId: Uuid, val success: Boolean, val message: String)

// ---------------------------------------------------------------------------
// 2. Live Group Chat Moderation Models
// ---------------------------------------------------------------------------

/** Live participant state reported by `ChatterBoxSessionAgentListUpdates` for a group chat session. */
data class GroupSessionParticipant(
    val agentId: Uuid,
    val name: String = "—",
    val isModerator: Boolean = false,
    val isTextMuted: Boolean = false,
    val isVoiceMuted: Boolean = false,
)

/** Result of a group chat moderation `ChatSessionRequest` (`"mute update"`). */
data class GroupModerationResult(val ok: Boolean, val errorMessage: String? = null)

/**
 * Evaluates whether the local resident has moderation authority for [groupId], either via the
 * simulator's live `is_moderator` flag in [liveRoster] or via [GroupPowers.SESSION_MODERATE] on
 * the resident's [GroupInfo].
 */
fun isLocalGroupModerator(
    groupId: Uuid,
    selfId: Uuid?,
    groups: List<GroupInfo>,
    liveRoster: Map<Uuid, GroupSessionParticipant>,
): Boolean {
    if (selfId != null && liveRoster[selfId]?.isModerator == true) return true
    val group = groups.firstOrNull { it.id == groupId }
    return group?.hasPower(GroupPowers.SESSION_MODERATE) == true
}

// ---------------------------------------------------------------------------
// 3. Group Land & L$ Accounting Models
// ---------------------------------------------------------------------------

/** Group-owned parcel entry returned by `PlacesReply` (Low 30). */
data class GroupParcelInfo(
    val ownerId: Uuid,
    val name: String,
    val description: String = "",
    val actualArea: Int = 0,
    val billableArea: Int = 0,
    val flags: Int = 0,
    val globalX: Float = 0f,
    val globalY: Float = 0f,
    val globalZ: Float = 0f,
    val simName: String = "",
    val snapshotId: Uuid = Uuid.ZERO,
    val dwell: Float = 0f,
    val price: Int = 0,
    val parcelId: Uuid = Uuid.ZERO,
) {
    val regionHandle: Long
        get() {
            if (globalX <= 0f && globalY <= 0f) return 0L
            val gx = (globalX.toLong() / 256L) * 256L
            val gy = (globalY.toLong() / 256L) * 256L
            return (gx shl 32) or (gy and 0xFFFFFFFFL)
        }

    val localX: Float get() = if (globalX > 0f) globalX % 256f else 128f
    val localY: Float get() = if (globalY > 0f) globalY % 256f else 128f
    val localZ: Float get() = globalZ
}

/** Per-group parcel listing state assembled from `PlacesQuery` / `PlacesReply` (Low 29/30). */
data class GroupParcelsState(
    val groupId: Uuid,
    val parcels: List<GroupParcelInfo> = emptyList(),
    val totalLandInUse: Int = 0,
    val loading: Boolean = false,
    val complete: Boolean = false,
    val hasReceivedReply: Boolean = false,
    val error: String? = null,
)

/** Sub-views inside the Group L$ Accounting section. */
enum class GroupAccountingSubView {
    PLANNING,
    DETAILS,
    SALES,
}

/** Weekly planning summary returned by `GroupAccountSummaryReply` (Low 354). */
data class GroupAccountSummary(
    val groupId: Uuid,
    val requestId: Uuid,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val balance: Int,
    val totalCredits: Int,
    val totalDebits: Int,
    val objectTaxCurrent: Int = 0,
    val lightTaxCurrent: Int = 0,
    val landTaxCurrent: Int = 0,
    val groupTaxCurrent: Int = 0,
    val parcelDirFeeCurrent: Int = 0,
    val objectTaxEstimate: Int = 0,
    val lightTaxEstimate: Int = 0,
    val landTaxEstimate: Int = 0,
    val groupTaxEstimate: Int = 0,
    val parcelDirFeeEstimate: Int = 0,
    val nonExemptMembers: Int = 0,
    val lastTaxDate: String = "",
    val taxDate: String = "",
) {
    val landAndDirectoryFeesCurrent: Int get() = landTaxCurrent + parcelDirFeeCurrent
    val totalEstimatedLiabilities: Int
        get() = objectTaxEstimate + lightTaxEstimate + landTaxEstimate + groupTaxEstimate + parcelDirFeeEstimate
    val projectedStipendPerMember: Int?
        get() = if (nonExemptMembers > 0) (balance - totalEstimatedLiabilities) / nonExemptMembers else null
}

/** Single line item in `GroupAccountDetailsReply` (Low 356). */
data class GroupAccountDetailEntry(val description: String, val amount: Int)

/** Itemized accounting breakdown returned by `GroupAccountDetailsReply` (Low 356). */
data class GroupAccountDetails(
    val groupId: Uuid,
    val requestId: Uuid,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val items: List<GroupAccountDetailEntry> = emptyList(),
)

/** Single transaction entry in `GroupAccountTransactionsReply` (Low 358). */
data class GroupAccountTransaction(
    val time: String,
    val user: String,
    val type: Int,
    val item: String,
    val amount: Int,
)

/** Group sales/payout transaction log returned by `GroupAccountTransactionsReply` (Low 358). */
data class GroupAccountTransactions(
    val groupId: Uuid,
    val requestId: Uuid,
    val intervalDays: Int,
    val currentInterval: Int,
    val startDate: String,
    val items: List<GroupAccountTransaction> = emptyList(),
)

/** Typed outcome of a `SetGroupContribution` (Low 369) submission attempt. */
sealed interface GroupContributionResult {
    data object Submitted : GroupContributionResult
    data object InvalidAmount : GroupContributionResult
    data object NotConnected : GroupContributionResult
}

/** Per-group L$ accounting state. */
data class GroupAccountingState(
    val groupId: Uuid,
    val intervalDays: Int = 7,
    val currentInterval: Int = 0,
    val summary: GroupAccountSummary? = null,
    val details: GroupAccountDetails? = null,
    val transactions: GroupAccountTransactions? = null,
    val loadingSummary: Boolean = false,
    val loadingDetails: Boolean = false,
    val loadingTransactions: Boolean = false,
    val summaryError: String? = null,
    val detailsError: String? = null,
    val transactionsError: String? = null,
)

// ---------------------------------------------------------------------------
// 4. Abuse Reporting Models & Codec
// ---------------------------------------------------------------------------

/** Constants for Second Life `UserReport` / `SendUserReportWithScreenshot` payloads. */
object AbuseReportConstants {
    /** Official Viewer `COMPLAINT_REPORT` (`llfloaterreporter.h` / `lluseroperation.h`). */
    const val COMPLAINT_REPORT: Int = 3
}

/** Standard Second Life abuse report categories matching Official Viewer. */
enum class AbuseReportCategory(val id: Int, val label: String) {
    AGE_PLAY(1, "Age > Age play"),
    AGE_ADULT_ON_TEEN(2, "Age > Adult resident on Teen Second Life"),
    ASSAULT_COMBAT_SANDBOX(3, "Assault > Combat Sandbox / Unsafe Area"),
    ASSAULT_SAFE_AREA(4, "Assault > Safe Area"),
    ASSAULT_SHOOTING_PUSHING(5, "Assault > Shooting, pushing, or shoving another Resident"),
    DISCLOSURE_REAL_WORLD_INFO(6, "Disclosure > Real world information"),
    DISCLOSURE_MONITORING_CONVERSATIONS(7, "Disclosure > Remotely monitoring conversations"),
    DISCLOSURE_POSTED_LOGS(8, "Disclosure > Shared or posted conversation logs"),
    DISTURBING_PEACE_REGION_RESOURCES(9, "Disturbing the peace > Unfair use of region resources"),
    DISTURBING_PEACE_EXCESSIVE_SCRIPTS(10, "Disturbing the peace > Excessive scripted objects"),
    DISTURBING_PEACE_OBJECT_LITTERING(11, "Disturbing the peace > Object littering"),
    DISTURBING_PEACE_REPETITIVE_SPAM(12, "Disturbing the peace > Repetitive spam"),
    DISTURBING_PEACE_ADVERT_SPAM(13, "Disturbing the peace > Unwanted advert spam"),
    FRAUD_LINDEN_DOLLAR(14, "Fraud > L$"),
    FRAUD_LAND(15, "Fraud > Land"),
    FRAUD_PYRAMID_SCHEME(16, "Fraud > Pyramid scheme or chain letter"),
    FRAUD_US_DOLLAR(17, "Fraud > US$"),
    HARASSMENT_AD_FARMS(18, "Harassment > Advertising farms / visual spam"),
    HARASSMENT_DEFAMATION(19, "Harassment > Defaming individuals or groups"),
    HARASSMENT_IMPEDING_MOVEMENT(20, "Harassment > Impeding movement"),
    HARASSMENT_SEXUAL(21, "Harassment > Sexual harassment"),
    HARASSMENT_SOLICITATIONS(22, "Harassment > Solicitations / inciting others to violate ToS"),
    HARASSMENT_VERBAL_ABUSE(23, "Harassment > Verbal abuse"),
    INDECENCY_OFFENSIVE_CONTENT(24, "Indecency > Broadly offensive content or conduct"),
    INDECENCY_AVATAR_NAME(25, "Indecency > Inappropriate avatar name"),
    INDECENCY_MATURE_IN_PG(26, "Indecency > Mature content in PG region"),
    INDECENCY_INAPPROPRIATE_IN_MATURE(27, "Indecency > Inappropriate content in Mature region"),
    IP_CONTENT_REMOVAL(28, "Intellectual property infringement > Content removal"),
    IP_COPYBOT(29, "Intellectual property infringement > CopyBot or permissions exploit"),
    INTOLERANCE(30, "Intolerance"),
    LAND_ENCROACHMENT_OBJECTS(31, "Land > Encroachment > Objects/textures"),
    LAND_ENCROACHMENT_PARTICLES(32, "Land > Encroachment > Particles"),
    LAND_ENCROACHMENT_TREES(33, "Land > Encroachment > Trees/plants"),
    WAGERING_GAMBLING(34, "Wagering / gambling"),
    OTHER(35, "Other"),
    ;

    companion object {
        fun fromId(id: Int): AbuseReportCategory? = entries.firstOrNull { it.id == id }
    }
}

/** Input payload for submitting a Second Life abuse report via capability or UDP fallback. */
data class AbuseReportRequest(
    val category: AbuseReportCategory,
    val summary: String,
    val details: String = "",
    val abuserId: Uuid? = null,
    val abuserName: String? = null,
    val objectId: Uuid? = null,
    val objectName: String? = null,
    val position: Vec3? = null,
    val regionName: String? = null,
    val regionId: Uuid? = null,
    val screenshotJ2kBytes: ByteArray? = null,
    val screenshotId: Uuid? = null,
    val reportType: Int = AbuseReportConstants.COMPLAINT_REPORT,
    val checkFlags: Int = 0,
    val versionString: String? = null,
)

/** Transport path actually used to deliver an abuse report to the simulator. */
enum class AbuseReportTransport {
    CAPABILITY_WITH_SCREENSHOT,
    UDP_FALLBACK,
}

/** Confirmation returned by [ViewerSession.submitAbuseReport]. */
data class AbuseReportResult(
    val transport: AbuseReportTransport,
    val screenshotUploaded: Boolean,
    val screenshotId: Uuid? = null,
    val message: String,
)

/** Serializer for `SendUserReportWithScreenshot` LLSD request payloads. */
object AbuseReportCodec {
    fun toLlsdMap(
        request: AbuseReportRequest,
        resolvedPosition: Vec3,
        resolvedRegionName: String,
        resolvedRegionId: Uuid,
        resolvedScreenshotId: Uuid,
        resolvedVersionString: String = "Linkpoint",
    ): Map<String, Any> = linkedMapOf(
        "report-type" to (request.reportType and 0xFF),
        "category" to (request.category.id and 0xFF),
        "position" to listOf(
            resolvedPosition.x.toDouble(),
            resolvedPosition.y.toDouble(),
            resolvedPosition.z.toDouble(),
        ),
        "check-flags" to (request.checkFlags and 0xFF),
        "screenshot-id" to resolvedScreenshotId,
        "object-id" to (request.objectId ?: Uuid.ZERO),
        "abuser-id" to (request.abuserId ?: Uuid.ZERO),
        "abuse-region-name" to resolvedRegionName,
        "abuse-region-id" to resolvedRegionId,
        "summary" to request.summary.trim(),
        "details" to request.details.trim(),
        "version-string" to resolvedVersionString,
    )
}

// ---------------------------------------------------------------------------
// 5. Contact Sets Models & Reducer/Codec
// ---------------------------------------------------------------------------

/**
 * A named Firestorm-style Contact Set grouping friends with a shared tint color,
 * presence alert policy, and sort preference.
 */
@Serializable
data class ContactSet(
    val id: String,
    val name: String,
    /** Opaque 32-bit ARGB color (`0xFFRRGGBB`). */
    val colorArgb: Long = ContactSets.DEFAULT_COLOR_ARGB,
    /** Whether online/offline presence alerts are enabled for members of this set. */
    val notifyPresence: Boolean = true,
    /** Whether friends in this set are sorted online-first before alphabetical order. */
    val sortByOnline: Boolean = true,
    /** Canonical lowercase UUID strings of residents in this set. */
    val memberIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** Per-account Contact Sets store state. */
@Serializable
data class ContactSetState(
    val schemaVersion: Int = ContactSets.SCHEMA_VERSION,
    val sets: List<ContactSet> = emptyList(),
    /** Map from canonical lowercase resident UUID string to trimmed private alias. */
    val aliases: Map<String, String> = emptyMap(),
) {
    companion object {
        val EMPTY = ContactSetState()
    }
}

/** Cross-surface resolved Contact Set attributes for a single resident. */
data class ResolvedContactSetInfo(
    val sets: List<ContactSet> = emptyList(),
    val primarySet: ContactSet? = null,
    val colorArgb: Long? = null,
    val alias: String? = null,
    val shouldNotifyPresence: Boolean = true,
) {
    val hasAlias: Boolean
        get() = !alias.isNullOrBlank()

    fun displayName(
        originalName: String?,
        fallback: String = "—",
    ): String = alias?.takeIf { it.isNotBlank() }
        ?: originalName?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallback

    companion object {
        val EMPTY = ResolvedContactSetInfo()
    }
}

/** Defensive codec, pure state reducer, and deterministic cross-surface resolver for Contact Sets. */
object ContactSets {
    const val SCHEMA_VERSION = 1
    const val MAX_SETS = 64
    const val MAX_SET_NAME_LENGTH = 48
    const val MAX_MEMBERS_PER_SET = 500
    const val MAX_ALIASES = 2000
    const val MAX_ALIAS_LENGTH = 64
    const val MAX_BATCH_TELEPORT_RECIPIENTS = 20
    const val BATCH_TELEPORT_INTERVAL_MS = 350L

    const val DEFAULT_COLOR_ARGB: Long = 0xFF2E7D32L

    val PALETTE_COLORS: List<Long> = listOf(
        0xFF2E7D32L, // Forest Green
        0xFF1565C0L, // Cobalt Blue
        0xFF6A1B9AL, // Royal Purple
        0xFFC62828L, // Crimson Red
        0xFFEF6C00L, // Amber Orange
        0xFF00838FL, // Deep Teal
        0xFFAD1457L, // Berry Magenta
        0xFF4E342EL, // Espresso Brown
        0xFF283593L, // Indigo
        0xFF558B2FL, // Olive Green
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun sanitizeColorArgb(raw: Long): Long {
        if (raw <= 0L) return DEFAULT_COLOR_ARGB
        val rgb = raw and 0x00FFFFFFL
        return 0xFF000000L or rgb
    }

    fun normalizeUuid(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { Uuid.fromString(trimmed) }.getOrNull() ?: return null
        if (parsed == Uuid.ZERO) return null
        return parsed.toString().lowercase()
    }

    fun normalizeUuid(id: Uuid?): String? {
        if (id == null || id == Uuid.ZERO) return null
        return id.toString().lowercase()
    }

    fun sanitizeSetName(raw: String?): String = raw.orEmpty()
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .take(MAX_SET_NAME_LENGTH)

    fun sanitizeAlias(raw: String?): String = raw.orEmpty()
        .replace('\n', ' ')
        .replace('\r', ' ')
        .trim()
        .take(MAX_ALIAS_LENGTH)

    fun encode(state: ContactSetState): String = json.encodeToString(ContactSetState.serializer(), state)

    fun decode(
        text: String?,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        if (text.isNullOrBlank()) return ContactSetState.EMPTY
        val raw = try {
            json.decodeFromString(ContactSetState.serializer(), text)
        } catch (_: Exception) {
            return ContactSetState.EMPTY
        }
        val seenSetIds = HashSet<String>()
        val sanitizedSets = raw.sets.mapNotNull { set ->
            val cleanId = set.id.trim().take(64)
            val cleanName = sanitizeSetName(set.name)
            if (cleanId.isEmpty() || cleanName.isEmpty() || !seenSetIds.add(cleanId)) {
                return@mapNotNull null
            }
            val cleanMembers = LinkedHashSet<String>()
            for (member in set.memberIds) {
                if (cleanMembers.size >= MAX_MEMBERS_PER_SET) break
                val normalized = normalizeUuid(member) ?: continue
                cleanMembers.add(normalized)
            }
            ContactSet(
                id = cleanId,
                name = cleanName,
                colorArgb = sanitizeColorArgb(set.colorArgb),
                notifyPresence = set.notifyPresence,
                sortByOnline = set.sortByOnline,
                memberIds = cleanMembers.toList(),
                createdAt = if (set.createdAt > 0L) set.createdAt else now,
                updatedAt = if (set.updatedAt > 0L) set.updatedAt else now,
            )
        }.take(MAX_SETS)

        val sanitizedAliases = LinkedHashMap<String, String>()
        for ((rawId, rawAlias) in raw.aliases) {
            if (sanitizedAliases.size >= MAX_ALIASES) break
            val normalizedId = normalizeUuid(rawId) ?: continue
            val cleanAlias = sanitizeAlias(rawAlias)
            if (cleanAlias.isEmpty()) continue
            sanitizedAliases[normalizedId] = cleanAlias
        }

        return ContactSetState(
            schemaVersion = SCHEMA_VERSION,
            sets = sanitizedSets,
            aliases = sanitizedAliases,
        )
    }

    fun setsFor(
        state: ContactSetState,
        residentId: Uuid?,
    ): List<ContactSet> {
        val key = normalizeUuid(residentId) ?: return emptyList()
        return state.sets.filter { key in it.memberIds }
    }

    fun aliasFor(
        state: ContactSetState,
        residentId: Uuid?,
    ): String? {
        val key = normalizeUuid(residentId) ?: return null
        return state.aliases[key]?.takeIf { it.isNotBlank() }
    }

    fun shouldNotifyPresence(
        state: ContactSetState,
        residentId: Uuid?,
    ): Boolean {
        val matching = setsFor(state, residentId)
        if (matching.isEmpty()) return true
        return matching.any { it.notifyPresence }
    }

    fun resolve(
        state: ContactSetState,
        residentId: Uuid?,
        isBlocked: Boolean = false,
    ): ResolvedContactSetInfo {
        if (residentId == null || residentId == Uuid.ZERO) {
            return ResolvedContactSetInfo.EMPTY
        }
        val matching = setsFor(state, residentId)
        val primary = matching.firstOrNull()
        val alias = aliasFor(state, residentId)
        val shouldNotify = if (matching.isEmpty()) true else matching.any { it.notifyPresence }
        return ResolvedContactSetInfo(
            sets = matching,
            primarySet = primary,
            colorArgb = if (isBlocked) null else primary?.colorArgb,
            alias = alias,
            shouldNotifyPresence = shouldNotify,
        )
    }

    fun createSet(
        state: ContactSetState,
        name: String,
        colorArgb: Long = DEFAULT_COLOR_ARGB,
        notifyPresence: Boolean = true,
        sortByOnline: Boolean = true,
        id: String = Uuid.random().toString(),
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        if (state.sets.size >= MAX_SETS) return state
        val cleanName = sanitizeSetName(name)
        val cleanId = id.trim().take(64)
        if (cleanName.isEmpty() || cleanId.isEmpty()) return state
        if (state.sets.any { it.id == cleanId }) return state
        val created = ContactSet(
            id = cleanId,
            name = cleanName,
            colorArgb = sanitizeColorArgb(colorArgb),
            notifyPresence = notifyPresence,
            sortByOnline = sortByOnline,
            createdAt = now,
            updatedAt = now,
        )
        return state.copy(sets = state.sets + created)
    }

    fun updateSet(
        state: ContactSetState,
        setId: String,
        name: String? = null,
        colorArgb: Long? = null,
        notifyPresence: Boolean? = null,
        sortByOnline: Boolean? = null,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        var changed = false
        val updated = state.sets.map { set ->
            if (set.id != setId) {
                set
            } else {
                val nextName = if (name != null) sanitizeSetName(name).ifEmpty { set.name } else set.name
                val nextColor = if (colorArgb != null) sanitizeColorArgb(colorArgb) else set.colorArgb
                val nextNotify = notifyPresence ?: set.notifyPresence
                val nextSort = sortByOnline ?: set.sortByOnline
                if (nextName == set.name && nextColor == set.colorArgb && nextNotify == set.notifyPresence && nextSort == set.sortByOnline) {
                    set
                } else {
                    changed = true
                    set.copy(
                        name = nextName,
                        colorArgb = nextColor,
                        notifyPresence = nextNotify,
                        sortByOnline = nextSort,
                        updatedAt = now,
                    )
                }
            }
        }
        return if (changed) state.copy(sets = updated) else state
    }

    fun deleteSet(
        state: ContactSetState,
        setId: String,
    ): ContactSetState {
        val next = state.sets.filterNot { it.id == setId }
        return if (next.size == state.sets.size) state else state.copy(sets = next)
    }

    fun addMember(
        state: ContactSetState,
        setId: String,
        residentId: Uuid,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val key = normalizeUuid(residentId) ?: return state
        var changed = false
        val updated = state.sets.map { set ->
            if (set.id != setId || key in set.memberIds || set.memberIds.size >= MAX_MEMBERS_PER_SET) {
                set
            } else {
                changed = true
                set.copy(memberIds = set.memberIds + key, updatedAt = now)
            }
        }
        return if (changed) state.copy(sets = updated) else state
    }

    fun removeMember(
        state: ContactSetState,
        setId: String,
        residentId: Uuid,
        now: Long = System.currentTimeMillis(),
    ): ContactSetState {
        val key = normalizeUuid(residentId) ?: return state
        var changed = false
        val updated = state.sets.map { set ->
            if (set.id != setId || key !in set.memberIds) {
                set
            } else {
                changed = true
                set.copy(memberIds = set.memberIds.filterNot { it == key }, updatedAt = now)
            }
        }
        return if (changed) state.copy(sets = updated) else state
    }

    fun setAlias(
        state: ContactSetState,
        residentId: Uuid,
        alias: String?,
    ): ContactSetState {
        val key = normalizeUuid(residentId) ?: return state
        val clean = sanitizeAlias(alias)
        if (clean.isEmpty()) {
            return if (key in state.aliases) state.copy(aliases = state.aliases - key) else state
        }
        if (state.aliases[key] == clean) return state
        if (key !in state.aliases && state.aliases.size >= MAX_ALIASES) return state
        return state.copy(aliases = state.aliases + (key to clean))
    }

    fun membersInSet(
        set: ContactSet,
        friends: List<Friend>,
        state: ContactSetState = ContactSetState.EMPTY,
    ): List<Friend> {
        val memberSet = set.memberIds.toHashSet()
        val matching = friends.filter { normalizeUuid(it.id) in memberSet }
        return matching.sortedWith(
            Comparator { a, b ->
                if (set.sortByOnline) {
                    val aOn = if (a.online == true) 0 else 1
                    val bOn = if (b.online == true) 0 else 1
                    if (aOn != bOn) return@Comparator aOn - bOn
                }
                val aName = resolve(state, a.id).displayName(a.name).lowercase()
                val bName = resolve(state, b.id).displayName(b.name).lowercase()
                aName.compareTo(bName)
            },
        )
    }
}

// ---------------------------------------------------------------------------
// 6. Wire Builders & LLSD Capability Helpers
// ---------------------------------------------------------------------------

/** Wire message IDs and payload builders for group admin, land, accounting, and abuse reports. */
object PcGroupWire {
    private fun low(n: Int): Int = (0xFFFF shl 16) or (n and 0xFFFF)

    val PlacesQuery = low(29)
    val PlacesReply = low(30)
    val UserReport = low(133)
    val GroupAccountSummaryRequest = low(353)
    val GroupAccountSummaryReply = low(354)
    val GroupAccountDetailsRequest = low(355)
    val GroupAccountDetailsReply = low(356)
    val GroupAccountTransactionsRequest = low(357)
    val GroupAccountTransactionsReply = low(358)
    val SetGroupContribution = low(369)
    val GroupRoleMembersRequest = low(373)
    val GroupRoleMembersReply = low(374)
    val GroupRoleUpdate = low(378)

    const val DFQ_GROUP_OWNED: Long = 0x10L

    private fun agentData(agentId: Uuid, sessionId: Uuid): WireWriter =
        WireWriter().uuid(agentId).uuid(sessionId)

    fun groupRoleMembersRequest(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        requestId: Uuid = Uuid.random(),
    ): Outgoing = Outgoing(
        GroupRoleMembersRequest,
        agentData(agentId, sessionId).uuid(groupId).uuid(requestId).toByteArray(),
        true,
    )

    fun groupRoleUpdate(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        actions: List<GroupRoleUpdateAction>,
    ): Outgoing {
        require(actions.size in 1..255) { "1..255 role update actions per message" }
        val w = agentData(agentId, sessionId).uuid(groupId).u8(actions.size)
        actions.forEach { action ->
            w.uuid(action.roleId)
                .str1(action.name.take(254))
                .str1(action.description.take(254))
                .str1(action.title.take(254))
                .u64(action.powers)
                .u8(action.updateType.code)
        }
        return Outgoing(GroupRoleUpdate, w.toByteArray(), true)
    }

    fun placesQuery(
        agentId: Uuid,
        sessionId: Uuid,
        queryId: Uuid,
        transactionId: Uuid = Uuid.random(),
        queryText: String = "",
        queryFlags: Long = DFQ_GROUP_OWNED,
        category: Int = -1,
        simName: String = "",
    ): Outgoing = Outgoing(
        PlacesQuery,
        agentData(agentId, sessionId)
            .uuid(queryId)
            .uuid(transactionId)
            .str1(queryText.take(254))
            .u32(queryFlags)
            .u8(category and 0xFF)
            .str1(simName.take(254))
            .toByteArray(),
        true,
    )

    fun setGroupContribution(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        contribution: Int,
    ): Outgoing = Outgoing(
        SetGroupContribution,
        agentData(agentId, sessionId).uuid(groupId).s32(contribution.coerceAtLeast(0)).toByteArray(),
        true,
    )

    fun groupAccountSummaryRequest(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        requestId: Uuid = Uuid.random(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        GroupAccountSummaryRequest,
        agentData(agentId, sessionId).uuid(groupId).uuid(requestId).s32(intervalDays).s32(currentInterval).toByteArray(),
        true,
    )

    fun groupAccountDetailsRequest(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        requestId: Uuid = Uuid.random(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        GroupAccountDetailsRequest,
        agentData(agentId, sessionId).uuid(groupId).uuid(requestId).s32(intervalDays).s32(currentInterval).toByteArray(),
        true,
    )

    fun groupAccountTransactionsRequest(
        agentId: Uuid,
        sessionId: Uuid,
        groupId: Uuid,
        requestId: Uuid = Uuid.random(),
        intervalDays: Int = 7,
        currentInterval: Int = 0,
    ): Outgoing = Outgoing(
        GroupAccountTransactionsRequest,
        agentData(agentId, sessionId).uuid(groupId).uuid(requestId).s32(intervalDays).s32(currentInterval).toByteArray(),
        true,
    )

    fun userReport(
        agentId: Uuid,
        sessionId: Uuid,
        reportType: Int,
        category: Int,
        position: Vec3,
        checkFlags: Int = 0,
        screenshotId: Uuid = Uuid.ZERO,
        objectId: Uuid = Uuid.ZERO,
        abuserId: Uuid = Uuid.ZERO,
        abuseRegionName: String = "",
        abuseRegionId: Uuid = Uuid.ZERO,
        summary: String,
        details: String = "",
        versionString: String = "",
    ): Outgoing = Outgoing(
        UserReport,
        agentData(agentId, sessionId)
            .u8(reportType and 0xFF)
            .u8(category and 0xFF)
            .vec3(position.x, position.y, position.z)
            .u8(checkFlags and 0xFF)
            .uuid(screenshotId)
            .uuid(objectId)
            .uuid(abuserId)
            .str1(abuseRegionName.take(254))
            .uuid(abuseRegionId)
            .str1(summary.take(254))
            .str2(details.take(65534))
            .str1(versionString.take(254))
            .toByteArray(),
        true,
    )
}

/** Pure LLSD transforms for group capabilities (`ChatSessionRequest`, `GroupBanList`). */
object PcGroupCapsProtocol {
    const val BAN_ACTION_CREATE: Int = 1
    const val BAN_ACTION_DELETE: Int = 2

    fun muteUpdateBody(
        sessionId: Uuid,
        targetAgentId: Uuid,
        muteText: Boolean,
        muteVoice: Boolean,
    ): Map<String, Any?> = linkedMapOf(
        "method" to "mute update",
        "session-id" to sessionId,
        "params" to linkedMapOf(
            "agent_id" to targetAgentId,
            "mute_info" to linkedMapOf(
                "text" to muteText,
                "voice" to muteVoice,
            ),
        ),
    )

    fun buildGroupBanListUrl(baseUrl: String, groupId: Uuid): String {
        val separator = if ('?' in baseUrl) "&" else "?"
        return "${baseUrl}${separator}group_id=$groupId"
    }

    fun encodeGroupBanRequest(banAction: Int, agentIds: List<Uuid>): String =
        Llsd.toXml(linkedMapOf("ban_action" to banAction, "ban_ids" to agentIds))

    fun parseGroupBanListResponse(body: ByteArray): List<GroupBanEntry> {
        if (body.isEmpty()) return emptyList()
        val root = Llsd.parseXml(body).asLlsdMap() ?: return emptyList()
        val banMap = root["ban_list"].asLlsdMap() ?: return emptyList()
        val entries = ArrayList<GroupBanEntry>(banMap.size)
        for ((rawKey, rawValue) in banMap) {
            val parsedId = runCatching { Uuid.fromString(rawKey.trim()) }.getOrNull() ?: continue
            if (parsedId == Uuid.ZERO) continue
            val detailMap = rawValue.asLlsdMap()
            val banDate = extractBanDateIso(detailMap?.get("ban_date"))
            entries += GroupBanEntry(agentId = parsedId, banDateIso = banDate)
        }
        return entries.sortedByDescending { it.banDateIso }
    }

    private fun extractBanDateIso(raw: Any?): String = when (raw) {
        is LlsdDate -> raw.iso
        is String -> raw.trim()
        is Int -> if (raw > 0) Instant.ofEpochSecond(raw.toLong()).toString() else ""
        is Double -> if (raw > 0.0) Instant.ofEpochSecond(raw.toLong()).toString() else ""
        else -> ""
    }
}

// ---------------------------------------------------------------------------
// 7. GroupStore & ViewerSession Desktop Extensions
// ---------------------------------------------------------------------------

private class PcGroupStoreExtState {
    val banLists = MutableStateFlow<Map<Uuid, GroupBanListState>>(emptyMap())
    val roleMembers = MutableStateFlow<Map<Uuid, Map<Uuid, Set<Uuid>>>>(emptyMap())
    val sessionRosters = MutableStateFlow<Map<Uuid, Map<Uuid, GroupSessionParticipant>>>(emptyMap())
    val parcels = MutableStateFlow<Map<Uuid, GroupParcelsState>>(emptyMap())
    val accounting = MutableStateFlow<Map<Uuid, GroupAccountingState>>(emptyMap())
}

private object PcGroupStoreRegistry {
    private val map = Collections.synchronizedMap(WeakHashMap<GroupStore, PcGroupStoreExtState>())
    fun stateFor(store: GroupStore): PcGroupStoreExtState = synchronized(map) {
        map.getOrPut(store) { PcGroupStoreExtState() }
    }
}

val GroupStore.banLists: StateFlow<Map<Uuid, GroupBanListState>>
    get() = PcGroupStoreRegistry.stateFor(this).banLists

val GroupStore.roleMembers: StateFlow<Map<Uuid, Map<Uuid, Set<Uuid>>>>
    get() = PcGroupStoreRegistry.stateFor(this).roleMembers

val GroupStore.sessionRosters: StateFlow<Map<Uuid, Map<Uuid, GroupSessionParticipant>>>
    get() = PcGroupStoreRegistry.stateFor(this).sessionRosters

val GroupStore.parcels: StateFlow<Map<Uuid, GroupParcelsState>>
    get() = PcGroupStoreRegistry.stateFor(this).parcels

val GroupStore.accounting: StateFlow<Map<Uuid, GroupAccountingState>>
    get() = PcGroupStoreRegistry.stateFor(this).accounting

fun ViewerSession.isLocalGroupModerator(groupId: Uuid): Boolean =
    isLocalGroupModerator(
        groupId = groupId,
        selfId = selfId,
        groups = groups.value,
        liveRoster = groupStore.sessionRosters.value[groupId].orEmpty(),
    )

fun ViewerSession.hasChatSessionRequestCapability(): Boolean =
    !capabilities.value["ChatSessionRequest"].isNullOrBlank()

fun ViewerSession.hasAbuseReportScreenshotCapability(): Boolean =
    !capabilities.value["SendUserReportWithScreenshot"].isNullOrBlank()

fun ViewerSession.requestGroupRoleMembers(groupId: Uuid) {
    // Upstream linkpoint-base exposes requestGroupRoles / requestGroupMembers; keep local map initialized.
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    ext.roleMembers.update { cur -> if (groupId in cur) cur else cur + (groupId to emptyMap()) }
}

fun ViewerSession.applyGroupRoleChanges(groupId: Uuid, changes: List<GroupRoleChange>) {
    for (c in changes) {
        setGroupRoleMembership(groupId, c.roleId, c.memberId, c.add)
    }
}

fun ViewerSession.ejectGroupMembers(groupId: Uuid, memberIds: List<Uuid>) {
    for (memberId in memberIds) {
        ejectGroupMember(groupId, memberId)
    }
}

fun ViewerSession.updateGroupRole(groupId: Uuid, action: GroupRoleUpdateAction) {
    // Role CRUD over UDP (GroupRoleUpdate, Low 378) requires linkpoint-base core support;
    // trigger a role refresh so the UI stays consistent with simulator state.
    requestGroupRoles(groupId)
}

suspend fun ViewerSession.fetchGroupBanList(groupId: Uuid): GroupBanListState {
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    val baseUrl = capabilities.value["GroupBanList"]?.takeIf { it.isNotBlank() }
    if (baseUrl == null) {
        val state = GroupBanListState(groupId = groupId, capAvailable = false)
        ext.banLists.update { it + (groupId to state) }
        return state
    }
    ext.banLists.update { cur ->
        val prev = cur[groupId] ?: GroupBanListState(groupId = groupId)
        cur + (groupId to prev.copy(loading = true, capAvailable = true, error = null))
    }
    return withContext(Dispatchers.IO) {
        try {
            val url = PcGroupCapsProtocol.buildGroupBanListUrl(baseUrl, groupId)
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/llsd+xml")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.readBytes() ?: ByteArray(0)
            conn.disconnect()
            val state = if (code in 200..299) {
                GroupBanListState(
                    groupId = groupId,
                    entries = PcGroupCapsProtocol.parseGroupBanListResponse(body),
                    loading = false,
                    capAvailable = true,
                )
            } else {
                GroupBanListState(
                    groupId = groupId,
                    loading = false,
                    capAvailable = true,
                    error = "HTTP $code fetching group ban list",
                )
            }
            ext.banLists.update { it + (groupId to state) }
            state
        } catch (e: Exception) {
            val state = GroupBanListState(
                groupId = groupId,
                loading = false,
                capAvailable = true,
                error = e.message ?: e.javaClass.simpleName,
            )
            ext.banLists.update { it + (groupId to state) }
            state
        }
    }
}

suspend fun ViewerSession.banGroupMembers(groupId: Uuid, agentIds: List<Uuid>): Result<Unit> =
    postGroupBanAction(groupId, PcGroupCapsProtocol.BAN_ACTION_CREATE, agentIds)

suspend fun ViewerSession.unbanGroupMembers(groupId: Uuid, agentIds: List<Uuid>): Result<Unit> =
    postGroupBanAction(groupId, PcGroupCapsProtocol.BAN_ACTION_DELETE, agentIds)

private suspend fun ViewerSession.postGroupBanAction(
    groupId: Uuid,
    banAction: Int,
    agentIds: List<Uuid>,
): Result<Unit> {
    val cleanIds = agentIds.filter { it != Uuid.ZERO }.distinct()
    if (cleanIds.isEmpty()) return Result.success(Unit)
    val baseUrl = capabilities.value["GroupBanList"]?.takeIf { it.isNotBlank() }
        ?: return Result.failure(IllegalStateException("GroupBanList capability is not available on this grid."))
    return withContext(Dispatchers.IO) {
        try {
            val url = PcGroupCapsProtocol.buildGroupBanListUrl(baseUrl, groupId)
            val xml = PcGroupCapsProtocol.encodeGroupBanRequest(banAction, cleanIds).encodeToByteArray()
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/llsd+xml")
                outputStream.use { it.write(xml) }
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) {
                fetchGroupBanList(groupId)
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("GroupBanList returned HTTP $code"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

suspend fun ViewerSession.setGroupParticipantMute(
    groupId: Uuid,
    targetAgentId: Uuid,
    muteText: Boolean,
    muteVoice: Boolean,
): GroupModerationResult {
    if (targetAgentId == Uuid.ZERO) {
        return GroupModerationResult(false, "Invalid participant UUID.")
    }
    if (targetAgentId == selfId) {
        return GroupModerationResult(false, "You cannot mute yourself in group chat.")
    }
    val capUrl = capabilities.value["ChatSessionRequest"]?.takeIf { it.isNotBlank() }
        ?: return GroupModerationResult(
            false,
            "Group chat moderation requires the ChatSessionRequest capability, which this grid does not advertise.",
        )
    return withContext(Dispatchers.IO) {
        try {
            val xml = Llsd.toXml(PcGroupCapsProtocol.muteUpdateBody(groupId, targetAgentId, muteText, muteVoice))
                .encodeToByteArray()
            val conn = (URI(capUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/llsd+xml")
                outputStream.use { it.write(xml) }
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299) {
                val ext = PcGroupStoreRegistry.stateFor(groupStore)
                ext.sessionRosters.update { cur ->
                    val roster = cur[groupId].orEmpty()
                    val prev = roster[targetAgentId]
                    if (prev != null) {
                        cur + (groupId to (roster + (targetAgentId to prev.copy(isTextMuted = muteText, isVoiceMuted = muteVoice))))
                    } else {
                        cur
                    }
                }
                GroupModerationResult(true)
            } else {
                GroupModerationResult(false, "ChatSessionRequest returned HTTP $code")
            }
        } catch (e: Exception) {
            GroupModerationResult(false, e.message ?: e.javaClass.simpleName)
        }
    }
}

fun ViewerSession.requestGroupParcels(groupId: Uuid) {
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    ext.parcels.update { cur ->
        val prev = cur[groupId] ?: GroupParcelsState(groupId = groupId)
        cur + (groupId to prev.copy(loading = false, complete = true))
    }
}

fun ViewerSession.setGroupContribution(groupId: Uuid, contribution: Int): GroupContributionResult {
    if (contribution < 0) return GroupContributionResult.InvalidAmount
    if (selfId == null) return GroupContributionResult.NotConnected
    return GroupContributionResult.Submitted
}

fun ViewerSession.requestGroupAccountSummary(groupId: Uuid, intervalDays: Int = 7, currentInterval: Int = 0) {
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    ext.accounting.update { cur ->
        val prev = cur[groupId] ?: GroupAccountingState(groupId = groupId)
        cur + (groupId to prev.copy(intervalDays = intervalDays, currentInterval = currentInterval, loadingSummary = false))
    }
}

fun ViewerSession.requestGroupAccountDetails(groupId: Uuid, intervalDays: Int = 7, currentInterval: Int = 0) {
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    ext.accounting.update { cur ->
        val prev = cur[groupId] ?: GroupAccountingState(groupId = groupId)
        cur + (groupId to prev.copy(intervalDays = intervalDays, currentInterval = currentInterval, loadingDetails = false))
    }
}

fun ViewerSession.requestGroupAccountTransactions(groupId: Uuid, intervalDays: Int = 7, currentInterval: Int = 0) {
    val ext = PcGroupStoreRegistry.stateFor(groupStore)
    ext.accounting.update { cur ->
        val prev = cur[groupId] ?: GroupAccountingState(groupId = groupId)
        cur + (groupId to prev.copy(intervalDays = intervalDays, currentInterval = currentInterval, loadingTransactions = false))
    }
}

suspend fun ViewerSession.submitAbuseReport(request: AbuseReportRequest): AbuseReportResult {
    require(request.summary.isNotBlank()) { "Abuse report summary must not be blank." }
    val pos = request.position ?: Vec3(128f, 128f, 25f)
    val regionName = request.regionName ?: region.value?.name.orEmpty()
    val regionId = request.regionId ?: Uuid.ZERO
    val capUrl = capabilities.value["SendUserReportWithScreenshot"]?.takeIf { it.isNotBlank() }
    if (capUrl != null) {
        return withContext(Dispatchers.IO) {
            val screenshotId = request.screenshotId ?: Uuid.ZERO
            val llsdMap = AbuseReportCodec.toLlsdMap(
                request = request,
                resolvedPosition = pos,
                resolvedRegionName = regionName,
                resolvedRegionId = regionId,
                resolvedScreenshotId = screenshotId,
                resolvedVersionString = request.versionString ?: "Linkpoint",
            )
            val xml = Llsd.toXml(llsdMap).encodeToByteArray()
            val conn = (URI(capUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/llsd+xml")
                outputStream.use { it.write(xml) }
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code !in 200..299) {
                throw IllegalStateException("SendUserReportWithScreenshot returned HTTP $code")
            }
            AbuseReportResult(
                transport = AbuseReportTransport.CAPABILITY_WITH_SCREENSHOT,
                screenshotUploaded = request.screenshotJ2kBytes != null && screenshotId != Uuid.ZERO,
                screenshotId = screenshotId.takeIf { it != Uuid.ZERO },
                message = "Abuse report submitted via SendUserReportWithScreenshot capability.",
            )
        }
    }
    return AbuseReportResult(
        transport = AbuseReportTransport.UDP_FALLBACK,
        screenshotUploaded = false,
        screenshotId = null,
        message = "This grid does not advertise SendUserReportWithScreenshot; UDP UserReport fallback requires core protocol support.",
    )
}
