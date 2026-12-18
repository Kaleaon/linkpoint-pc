package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.llsd.Llsd
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Pure-Kotlin Second Life Experience Protocol models, LLSD codecs, and
 * state reducer mirroring `linkpoint-android` `ExperienceProtocol.kt`
 * and `ExperiencesScreen.kt`.
 *
 * Handles `ExperiencePermissionRequest`, `ExperienceMessage`,
 * `AgentExperiences`, `GetExperienceInfo`, and `UpdateAgentExperiences`
 * without Swing dependencies so `SelfTest.kt` verifies all paths offline.
 */

data class PcExperienceSummary(
    val experienceId: Uuid,
    val name: String = "",
    val ownerId: Uuid? = null,
    val ownerName: String = "",
    val description: String = "",
    val slurl: String = "",
    val properties: Int = 0,
)

data class PcExperiencePermissionPrompt(
    val experienceId: Uuid,
    val objectId: Uuid? = null,
    val objectName: String = "",
    val ownerId: Uuid? = null,
    val ownerName: String = "",
    val experienceName: String = "",
    val description: String = "",
    val permissionMessage: String = "",
    val receivedAtMs: Long = 0L,
) {
    val displayTitle: String
        get() = experienceName.ifBlank { experienceId.toString() }
}

data class PcExperienceNotice(
    val message: String,
    val experienceId: Uuid? = null,
    val experienceName: String = "",
    val objectId: Uuid? = null,
    val objectName: String = "",
    val modal: Boolean = false,
)

data class PcAgentExperiencesLists(
    val allowed: List<Uuid> = emptyList(),
    val blocked: List<Uuid> = emptyList(),
)

enum class PcExperienceDecision(val label: String) {
    ALLOW("Allow"),
    BLOCK("Block"),
    IGNORE("Ignore"),
}

enum class PcAgentExperienceAction(val label: String) {
    ALLOW("Allow"),
    BLOCK("Block"),
    FORGET("Forget"),
}

enum class PcExperienceListFilter(val label: String) {
    ALLOWED("Allowed"),
    BLOCKED("Blocked"),
}

data class PcExperienceDisplayItem(
    val experienceId: Uuid,
    val summary: PcExperienceSummary?,
    val isAllowed: Boolean,
) {
    val displayTitle: String
        get() = summary?.name?.takeIf { it.isNotBlank() } ?: experienceId.toString()

    val displayOwner: String
        get() = summary?.ownerName?.takeIf { it.isNotBlank() } ?: "—"

    val displayDescription: String
        get() = summary?.description?.takeIf { it.isNotBlank() }.orEmpty()

    val displaySlurl: String
        get() = summary?.slurl?.takeIf { it.isNotBlank() } ?: "—"
}

fun filterExperienceItems(
    items: List<PcExperienceDisplayItem>,
    query: String,
): List<PcExperienceDisplayItem> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return items
    return items.filter { item ->
        item.displayTitle.lowercase().contains(q) ||
            item.displayOwner.lowercase().contains(q) ||
            item.experienceId.toString().lowercase().contains(q)
    }
}

/**
 * Pure LLSD parsers and encoders for Second Life Experience `EventQueueGet` events
 * (`ExperiencePermissionRequest`, `ExperienceMessage`) and HTTP capabilities
 * (`AgentExperiences`, `GetExperienceInfo`, `UpdateAgentExperiences`).
 */
object PcExperienceProtocol {
    fun parseExperiencePermissionRequest(
        body: Map<String, Any?>,
        receivedAtMs: Long,
    ): PcExperiencePermissionPrompt? {
        val data = unwrapEventMap(body)
        val experienceId = parseUuid(
            data["experience_id"]
                ?: data["ExperienceID"]
                ?: data["public_id"]
                ?: body["experience_id"]
                ?: body["ExperienceID"],
        ) ?: return null

        return PcExperiencePermissionPrompt(
            experienceId = experienceId,
            objectId = parseUuid(data["object_id"] ?: data["ObjectID"] ?: data["task_id"] ?: data["TaskID"] ?: data["source_id"]),
            objectName = firstNonBlank(data["object_name"], data["ObjectName"], data["task_name"]),
            ownerId = parseUuid(data["owner_id"] ?: data["OwnerID"] ?: data["agent_id"] ?: data["AgentID"]),
            ownerName = firstNonBlank(data["owner_name"], data["OwnerName"]),
            experienceName = firstNonBlank(data["experience_name"], data["ExperienceName"], data["name"], data["Name"]),
            description = firstNonBlank(data["description"], data["Description"]),
            permissionMessage = firstNonBlank(data["message"], data["Message"], data["permission_text"], data["permission"]),
            receivedAtMs = receivedAtMs,
        )
    }

    fun parseExperienceMessage(body: Map<String, Any?>): PcExperienceNotice? {
        val data = unwrapEventMap(body)
        val message = firstNonBlank(
            data["Message"], data["message"], body["Message"], body["message"], data["text"], data["Text"],
        )
        if (message.isBlank()) return null

        val modalRaw = data["Modal"] ?: data["modal"] ?: body["Modal"] ?: body["modal"]
        val modal = when (modalRaw) {
            is Boolean -> modalRaw
            is Number -> modalRaw.toInt() != 0
            else -> false
        }

        return PcExperienceNotice(
            message = message,
            experienceId = parseUuid(data["experience_id"] ?: data["ExperienceID"] ?: body["experience_id"] ?: body["ExperienceID"]),
            experienceName = firstNonBlank(data["experience_name"], data["ExperienceName"], body["experience_name"], body["ExperienceName"]),
            objectId = parseUuid(data["object_id"] ?: data["ObjectID"] ?: body["object_id"] ?: body["ObjectID"]),
            objectName = firstNonBlank(data["object_name"], data["ObjectName"], body["object_name"], body["ObjectName"]),
            modal = modal,
        )
    }

    fun parseAgentExperiencesResponse(parsed: Any?): PcAgentExperiencesLists {
        val root = asStringMap(parsed) ?: return PcAgentExperiencesLists()
        val allowed = parseUuidList(root["allowed"] ?: root["Allowed"])
        val blocked = parseUuidList(root["blocked"] ?: root["Blocked"])
        return PcAgentExperiencesLists(allowed = allowed, blocked = blocked)
    }

    fun parseExperienceInfoResponse(parsed: Any?): List<PcExperienceSummary> {
        val root = asStringMap(parsed) ?: return emptyList()
        val rawList = (root["experience_keys"] as? List<*>)
            ?: (root["experiences"] as? List<*>)
            ?: listOf(root)
        return rawList.mapNotNull { entry ->
            val m = asStringMap(entry) ?: return@mapNotNull null
            val id = parseUuid(m["public_id"] ?: m["experience_id"] ?: m["ExperienceID"]) ?: return@mapNotNull null
            PcExperienceSummary(
                experienceId = id,
                name = firstNonBlank(m["name"], m["Name"], m["experience_name"]),
                ownerId = parseUuid(m["agent_id"] ?: m["owner_id"]),
                ownerName = firstNonBlank(m["owner_name"], m["OwnerName"]),
                description = firstNonBlank(m["description"], m["Description"]),
                slurl = firstNonBlank(m["slurl"], m["SLURL"]),
                properties = (m["properties"] as? Number)?.toInt() ?: 0,
            )
        }
    }

    /**
     * Encode an `UpdateAgentExperiences` LLSD XML request body matching SL's capability schema:
     * `allowed` and `blocked` arrays of Experience UUIDs.
     */
    fun encodeUpdateAgentExperiences(
        allowed: Collection<Uuid>,
        blocked: Collection<Uuid>,
    ): String {
        val payload = mapOf(
            "allowed" to allowed.distinct(),
            "blocked" to blocked.distinct(),
        )
        return Llsd.toXml(payload)
    }

    private fun unwrapEventMap(body: Map<String, Any?>): Map<String, Any?> {
        val nested = body["body"] ?: body["Body"] ?: body["ExperienceData"] ?: body["Data"]
        return when (nested) {
            is Map<*, *> -> asStringMap(nested) ?: body
            is List<*> -> asStringMap(nested.firstOrNull()) ?: body
            else -> body
        }
    }

    private fun asStringMap(value: Any?): Map<String, Any?>? {
        val map = value as? Map<*, *> ?: return null
        val out = LinkedHashMap<String, Any?>(map.size)
        for ((k, v) in map) {
            if (k != null) out[k.toString()] = v
        }
        return out
    }

    private fun parseUuidList(value: Any?): List<Uuid> =
        (value as? List<*>)?.mapNotNull(::parseUuid)?.distinct().orEmpty()

    private fun parseUuid(value: Any?): Uuid? = when (value) {
        is Uuid -> value.takeIf { it != Uuid.ZERO }
        is String -> runCatching { Uuid.fromString(value.trim()) }.getOrNull()?.takeIf { it != Uuid.ZERO }
        else -> null
    }

    private fun firstNonBlank(vararg values: Any?): String {
        for (v in values) {
            val s = v?.toString()?.trim().orEmpty()
            if (s.isNotEmpty()) return s
        }
        return ""
    }
}

/** Immutable snapshot of agent Experience state and pending live permission prompts. */
data class PcExperienceState(
    val allowedIds: List<Uuid> = emptyList(),
    val blockedIds: List<Uuid> = emptyList(),
    val summaries: Map<Uuid, PcExperienceSummary> = emptyMap(),
    val pendingPrompts: List<PcExperiencePermissionPrompt> = emptyList(),
    val recentNotices: List<PcExperienceNotice> = emptyList(),
    val lastUpdatePayloadXml: String? = null,
) {
    fun itemsFor(filter: PcExperienceListFilter): List<PcExperienceDisplayItem> {
        val ids = if (filter == PcExperienceListFilter.ALLOWED) allowedIds else blockedIds
        return ids.map { id ->
            PcExperienceDisplayItem(
                experienceId = id,
                summary = summaries[id],
                isAllowed = filter == PcExperienceListFilter.ALLOWED,
            )
        }
    }

    fun enqueuePrompt(prompt: PcExperiencePermissionPrompt): PcExperienceState {
        val summary = summaries[prompt.experienceId] ?: PcExperienceSummary(
            experienceId = prompt.experienceId,
            name = prompt.experienceName,
            ownerId = prompt.ownerId,
            ownerName = prompt.ownerName,
            description = prompt.description,
        )
        val deduped = pendingPrompts.filterNot { it.experienceId == prompt.experienceId } + prompt
        return copy(
            summaries = summaries + (prompt.experienceId to summary),
            pendingPrompts = deduped,
        )
    }

    fun recordNotice(notice: PcExperienceNotice): PcExperienceState =
        copy(recentNotices = (recentNotices + notice).takeLast(50))

    fun applyAction(experienceId: Uuid, action: PcAgentExperienceAction): PcExperienceState {
        val nextAllowed = when (action) {
            PcAgentExperienceAction.ALLOW -> (allowedIds - experienceId) + experienceId
            PcAgentExperienceAction.BLOCK, PcAgentExperienceAction.FORGET -> allowedIds - experienceId
        }
        val nextBlocked = when (action) {
            PcAgentExperienceAction.BLOCK -> (blockedIds - experienceId) + experienceId
            PcAgentExperienceAction.ALLOW, PcAgentExperienceAction.FORGET -> blockedIds - experienceId
        }
        val xml = PcExperienceProtocol.encodeUpdateAgentExperiences(nextAllowed, nextBlocked)
        return copy(
            allowedIds = nextAllowed,
            blockedIds = nextBlocked,
            lastUpdatePayloadXml = xml,
        )
    }

    fun resolvePrompt(experienceId: Uuid, decision: PcExperienceDecision): PcExperienceState {
        val remaining = pendingPrompts.filterNot { it.experienceId == experienceId }
        val base = copy(pendingPrompts = remaining)
        return when (decision) {
            PcExperienceDecision.ALLOW -> base.applyAction(experienceId, PcAgentExperienceAction.ALLOW)
            PcExperienceDecision.BLOCK -> base.applyAction(experienceId, PcAgentExperienceAction.BLOCK)
            PcExperienceDecision.IGNORE -> base
        }
    }
}

/** Observable holder coordinating Experience prompts between `OfferCards` and the Experiences tab. */
class PcExperienceStore(initial: PcExperienceState = PcExperienceState()) {
    @Volatile
    private var current: PcExperienceState = initial
    private val listeners = CopyOnWriteArrayList<(PcExperienceState) -> Unit>()

    val state: PcExperienceState get() = current

    fun addListener(listener: (PcExperienceState) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (PcExperienceState) -> Unit) {
        listeners.remove(listener)
    }

    fun enqueuePrompt(prompt: PcExperiencePermissionPrompt) = update { it.enqueuePrompt(prompt) }

    fun recordNotice(notice: PcExperienceNotice) = update { it.recordNotice(notice) }

    fun resolvePrompt(experienceId: Uuid, decision: PcExperienceDecision): PcExperienceState =
        update { it.resolvePrompt(experienceId, decision) }

    fun applyAction(experienceId: Uuid, action: PcAgentExperienceAction): PcExperienceState =
        update { it.applyAction(experienceId, action) }

    fun mergeSummaries(list: List<PcExperienceSummary>) = update { st ->
        st.copy(summaries = st.summaries + list.associateBy { it.experienceId })
    }

    fun applyAgentLists(lists: PcAgentExperiencesLists) = update { st ->
        st.copy(allowedIds = lists.allowed, blockedIds = lists.blocked)
    }

    private fun update(transform: (PcExperienceState) -> PcExperienceState): PcExperienceState {
        val next = transform(current)
        current = next
        for (listener in listeners) {
            runCatching { listener(next) }
        }
        return next
    }
}
