package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.Http
import app.linkpoint.core.render.AvatarComplexityGatherer
import app.linkpoint.core.scene.AttachmentPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * One worn attachment row in the Self-Avatar Attachment Complexity table.
 */
data class PcSelfAttachmentRow(
    val objectId: Uuid,
    val itemId: Uuid?,
    val objectLocalId: Long,
    val name: String,
    val attachPointLabel: String,
    val complexityWeight: Int,
    val isHud: Boolean = false,
)

/**
 * One worn attachment row in the Attachment Script Resources table
 * (populated from the region's `AttachmentResources` capability).
 */
data class PcAttachmentScriptRow(
    val objectId: Uuid?,
    val name: String,
    val attachPointLabel: String,
    val scriptCount: Int,
    val memoryKb: Int,
    val urlCount: Int,
)

/**
 * State of the `AttachmentResources` capability query.
 */
sealed class PcAttachmentResourcesState {
    data object Idle : PcAttachmentResourcesState()
    data object Loading : PcAttachmentResourcesState()
    data class Loaded(
        val rows: List<PcAttachmentScriptRow>,
        val totalScripts: Int,
        val totalMemoryKb: Int,
        val totalUrls: Int,
    ) : PcAttachmentResourcesState()

    data class Unavailable(val reason: String) : PcAttachmentResourcesState()
}

/**
 * Live diagnostic snapshot surfaced by [PcAvatarHealthPanel] and [PcOutfitsPanel].
 */
data class PcAvatarHealthSnapshot(
    val isConnected: Boolean = false,
    val activeAnimationCount: Int = 0,
    val animatingObjectCount: Int = 0,
    val capturedControlCount: Int = 0,
    val grantedScriptObjectCount: Int = 0,
    val selfComplexity: Long = 0L,
    val complexityCeiling: Int = 0,
    val attachments: List<PcSelfAttachmentRow> = emptyList(),
    val scriptResources: PcAttachmentResourcesState = PcAttachmentResourcesState.Idle,
) {
    /** True when a finite ceiling is configured and self complexity exceeds it. */
    val isOverCeiling: Boolean
        get() = complexityCeiling > 0 && selfComplexity > complexityCeiling.toLong()

    /** Compact summary badge text for Outfits and top diagnostic strips. */
    fun complexityBadgeText(): String =
        if (complexityCeiling > 0) {
            val suffix = if (isOverCeiling) " (Over limit)" else ""
            "ARC $selfComplexity / $complexityCeiling$suffix"
        } else {
            "ARC $selfComplexity (Unlimited)"
        }
}

/**
 * Outcome of one Avatar Health recovery or detach action.
 */
data class PcAvatarHealthActionResult(
    val actionId: String,
    val succeeded: Boolean,
    val degraded: Boolean = false,
    val summary: String,
    val detail: String? = null,
) {
    fun formattedMessage(): String =
        if (detail.isNullOrBlank()) summary else "$summary — $detail"
}

/**
 * Gateway connecting [PcAvatarHealthCoordinator] to `ViewerSession` so every
 * recovery workflow, offline fallback, and capability degradation can be tested
 * headlessly in [SelfTest].
 */
interface PcAvatarHealthGateway {
    fun snapshot(): PcAvatarHealthSnapshot
    fun stopAnimations(): PcAvatarHealthActionResult
    fun stopAndRevokePermissions(): PcAvatarHealthActionResult
    fun releaseControls(): PcAvatarHealthActionResult
    fun resetSkeletonAndUndeform(): PcAvatarHealthActionResult
    suspend fun refreshAttachments(): PcAvatarHealthActionResult
    fun forceAppearanceRebake(): PcAvatarHealthActionResult
    fun detachAttachment(row: PcSelfAttachmentRow): PcAvatarHealthActionResult
    suspend fun fetchAttachmentResources(): PcAttachmentResourcesState
}

/**
 * Parses a Second Life `AttachmentResources` capability LLSD XML payload into
 * [PcAttachmentResourcesState.Loaded] or [PcAttachmentResourcesState.Unavailable].
 *
 * Expected LLSD map structure:
 * `{ "attachments": [ { "location": "Chest", "objects": [
 *     { "id": <uuid>, "name": "Mesh Hair", "resources": { "memory": 65536, "urls": 1 }, "scripts": 2 }
 * ] } ] }`
 */
fun parseAttachmentResourcesLlsd(xml: String): PcAttachmentResourcesState {
    if (xml.isBlank()) {
        return PcAttachmentResourcesState.Unavailable("Region returned an empty AttachmentResources response.")
    }
    val parsed = runCatching { Llsd.parseXml(xml) }.getOrNull()
        ?: return PcAttachmentResourcesState.Unavailable("Unable to parse AttachmentResources LLSD payload.")
    val rootMap = parsed as? Map<*, *>
        ?: return PcAttachmentResourcesState.Unavailable("AttachmentResources response was not an LLSD map.")
    val groups = rootMap["attachments"] as? List<*>
        ?: return PcAttachmentResourcesState.Loaded(emptyList(), 0, 0, 0)

    val rows = ArrayList<PcAttachmentScriptRow>()
    for (groupAny in groups) {
        val group = groupAny as? Map<*, *> ?: continue
        val location = group["location"]?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown"
        val objects = group["objects"] as? List<*> ?: continue
        for (objAny in objects) {
            val obj = objAny as? Map<*, *> ?: continue
            val objId = when (val rawId = obj["id"]) {
                is Uuid -> rawId
                is String -> runCatching { Uuid.parse(rawId) }.getOrNull()
                else -> null
            }
            val name = obj["name"]?.toString()?.takeIf { it.isNotBlank() }
                ?: objId?.let { "Attachment ${it.toString().take(8)}" }
                ?: "Attachment"
            val resources = obj["resources"] as? Map<*, *>
            val memoryBytes = llsdNumberToLong(resources?.get("memory") ?: obj["memory"])
            val memoryKb = ((memoryBytes + 1023L) / 1024L).toInt().coerceAtLeast(0)
            val urls = llsdNumberToLong(resources?.get("urls") ?: obj["urls"]).toInt().coerceAtLeast(0)
            val explicitScripts = llsdNumberToLong(obj["scripts"] ?: resources?.get("scripts")).toInt()
            val scriptCount = when {
                explicitScripts > 0 -> explicitScripts
                memoryBytes > 0L || urls > 0 -> 1
                else -> 0
            }
            rows += PcAttachmentScriptRow(
                objectId = objId,
                name = name,
                attachPointLabel = location,
                scriptCount = scriptCount,
                memoryKb = memoryKb,
                urlCount = urls,
            )
        }
    }
    return PcAttachmentResourcesState.Loaded(
        rows = rows,
        totalScripts = rows.sumOf { it.scriptCount },
        totalMemoryKb = rows.sumOf { it.memoryKb },
        totalUrls = rows.sumOf { it.urlCount },
    )
}

private fun llsdNumberToLong(value: Any?): Long = when (value) {
    is Int -> value.toLong()
    is Long -> value
    is Double -> value.toLong()
    is Float -> value.toLong()
    is String -> value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong() ?: 0L
    else -> 0L
}

/**
 * Live [PcAvatarHealthGateway] backed by [ViewerSession] from `linkpoint-base`.
 *
 * Where a `linkpoint-base` protocol verb is not yet exposed on `ViewerSession`
 * (such as `RevokePermissions` or `ForceScriptControlRelease`), this gateway
 * still executes every available local and session recovery step and returns an
 * explicit degraded inline reason instead of failing silently.
 */
class SessionAvatarHealthGateway(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val http: Http = PcBoundedHttp(),
    private val fallbackCeilingProvider: () -> Int = { AppConfig.load().maxAvatarComplexity },
) : PcAvatarHealthGateway {

    private val gatherer by lazy {
        AvatarComplexityGatherer(session.scene, session.appearances, session.attachments)
    }

    @Volatile
    private var lastResourcesState: PcAttachmentResourcesState = PcAttachmentResourcesState.Idle

    override fun snapshot(): PcAvatarHealthSnapshot {
        val connected = session.state.value == ConnectionState.CONNECTED
        val selfId = session.selfId
        val configuredCeiling = session.renderSettings.value.maxComplexity.takeIf { it > 0 }
            ?: fallbackCeilingProvider().coerceAtLeast(0)

        if (selfId == null) {
            return PcAvatarHealthSnapshot(
                isConnected = connected,
                complexityCeiling = configuredCeiling,
                scriptResources = if (connected) {
                    lastResourcesState
                } else {
                    PcAttachmentResourcesState.Unavailable("Disconnected — connect to a region to query AttachmentResources.")
                },
            )
        }

        val activeAnims = (session.animationPlayer.playing(selfId) +
            session.animationPlayer.playingStartedAt(selfId).keys +
            session.aoPlaying()).toSet()

        val breakdown = runCatching { gatherer.gather(selfId) }.getOrNull()
        val wornMap = session.attachments.attachmentsFor(selfId)
        val invByItemId = session.inventory.value.items.values.flatten().associateBy { it.id }

        val rows = ArrayList<PcSelfAttachmentRow>()
        val costByObjectId = HashMap<Uuid, Int>()
        if (breakdown != null) {
            for (att in breakdown.attachments) {
                costByObjectId[att.objectId] = att.cost.cost
            }
            for (ctrl in breakdown.controlAvatars) {
                costByObjectId[ctrl.objectId] = ctrl.cost.cost
            }
            for (hud in breakdown.hud) {
                costByObjectId[hud.objectId] = hud.cost.objectsCost + hud.cost.texturesCost
            }
        }

        val seenObjectIds = HashSet<Uuid>()
        for (att in wornMap.values) {
            seenObjectIds += att.objectId
            val propsName = session.propertiesStore.get(att.objectId)?.name?.takeIf { it.isNotBlank() }
            val invName = att.itemId?.let { invByItemId[it]?.name }?.takeIf { it.isNotBlank() }
            val displayName = propsName ?: invName ?: "Attachment ${att.objectId.toString().take(8)}"
            rows += PcSelfAttachmentRow(
                objectId = att.objectId,
                itemId = att.itemId,
                objectLocalId = att.objectLocalId,
                name = displayName,
                attachPointLabel = att.point.ladName,
                complexityWeight = costByObjectId[att.objectId] ?: 0,
                isHud = att.point.isHud,
            )
        }
        if (breakdown != null) {
            for (att in breakdown.attachments + breakdown.controlAvatars) {
                if (att.objectId == Uuid.ZERO || att.objectId in seenObjectIds) continue
                val propsName = session.propertiesStore.get(att.objectId)?.name?.takeIf { it.isNotBlank() }
                val pointName = AttachmentPoint.fromId(att.point)?.ladName ?: "Unknown"
                rows += PcSelfAttachmentRow(
                    objectId = att.objectId,
                    itemId = null,
                    objectLocalId = 0L,
                    name = propsName ?: "Attachment ${att.objectId.toString().take(8)}",
                    attachPointLabel = pointName,
                    complexityWeight = att.cost.cost,
                    isHud = att.isHud,
                )
            }
        }

        val totalComplexity = breakdown?.total ?: session.complexityFor(selfId) ?: 0L
        val resourcesState = if (!connected) {
            PcAttachmentResourcesState.Unavailable("Disconnected — connect to a region to query AttachmentResources.")
        } else {
            lastResourcesState
        }

        return PcAvatarHealthSnapshot(
            isConnected = connected,
            activeAnimationCount = activeAnims.size,
            animatingObjectCount = 0,
            capturedControlCount = 0,
            grantedScriptObjectCount = 0,
            selfComplexity = totalComplexity,
            complexityCeiling = configuredCeiling,
            attachments = rows.sortedByDescending { it.complexityWeight },
            scriptResources = resourcesState,
        )
    }

    override fun stopAnimations(): PcAvatarHealthActionResult {
        val selfId = session.selfId
        val beforeCount = if (selfId != null) {
            (session.animationPlayer.playing(selfId) + session.aoPlaying()).size
        } else {
            0
        }
        return if (session.state.value == ConnectionState.CONNECTED) {
            runCatching { session.stopAllAnimations() }
            PcAvatarHealthActionResult(
                actionId = "stop_animations",
                succeeded = true,
                summary = "Stopped $beforeCount active animation(s).",
            )
        } else {
            session.animationPlayer.clear()
            PcAvatarHealthActionResult(
                actionId = "stop_animations",
                succeeded = true,
                degraded = true,
                summary = "Cleared local animation playback.",
                detail = "Offline — simulator animation stop will apply after reconnecting.",
            )
        }
    }

    override fun stopAndRevokePermissions(): PcAvatarHealthActionResult {
        val stopRes = stopAnimations()
        session.gameControl.clear()
        val connected = session.state.value == ConnectionState.CONNECTED
        return if (connected) {
            PcAvatarHealthActionResult(
                actionId = "stop_and_revoke",
                succeeded = stopRes.succeeded,
                degraded = true,
                summary = stopRes.summary,
                detail = "RevokePermissions and ForceScriptControlRelease protocol verbs are pending in linkpoint-base.",
            )
        } else {
            PcAvatarHealthActionResult(
                actionId = "stop_and_revoke",
                succeeded = true,
                degraded = true,
                summary = "Cleared local animations and controls.",
                detail = "Offline — RevokePermissions requires an active region connection and linkpoint-base verb.",
            )
        }
    }

    override fun releaseControls(): PcAvatarHealthActionResult {
        session.gameControl.clear()
        val connected = session.state.value == ConnectionState.CONNECTED
        return if (connected) {
            PcAvatarHealthActionResult(
                actionId = "release_controls",
                succeeded = true,
                degraded = true,
                summary = "Cleared local control state.",
                detail = "ForceScriptControlRelease protocol verb is pending in linkpoint-base.",
            )
        } else {
            PcAvatarHealthActionResult(
                actionId = "release_controls",
                succeeded = true,
                degraded = true,
                summary = "Cleared local control state.",
                detail = "Offline — simulator script control release requires a live connection.",
            )
        }
    }

    override fun resetSkeletonAndUndeform(): PcAvatarHealthActionResult {
        val selfId = session.selfId
        if (selfId != null) {
            runCatching { session.poserToRest(selfId) }
        }
        session.poser.clear()
        if (session.state.value != ConnectionState.CONNECTED) {
            session.animationPlayer.clear()
        }
        val modeNote = if (session.state.value == ConnectionState.CONNECTED) {
            "Local pose and skeleton transforms reset to rest."
        } else {
            "Local pose and skeleton transforms reset offline."
        }
        return PcAvatarHealthActionResult(
            actionId = "reset_skeleton",
            succeeded = true,
            summary = "Skeleton reset and undeformed.",
            detail = modeNote,
        )
    }

    override suspend fun refreshAttachments(): PcAvatarHealthActionResult {
        val selfId = session.selfId
        if (session.state.value != ConnectionState.CONNECTED || selfId == null) {
            return PcAvatarHealthActionResult(
                actionId = "refresh_attachments",
                succeeded = false,
                degraded = true,
                summary = "Refresh Attachments unavailable offline.",
                detail = "Connect to a region to request fresh worn object updates.",
            )
        }
        val worn = session.attachments.attachmentsFor(selfId).values.toList()
        val objectIds = worn.map { it.objectId }.filter { it != Uuid.ZERO }.distinct()
        if (objectIds.isNotEmpty()) {
            runCatching { session.requestObjectProperties(objectIds) }
        }
        runCatching { session.recomputeAvatarComplexity() }
        return PcAvatarHealthActionResult(
            actionId = "refresh_attachments",
            succeeded = true,
            degraded = true,
            summary = "Requested metadata refresh for ${objectIds.size} worn attachment(s) and recomputed complexity.",
            detail = "Direct RequestMultipleObjects verb is pending in linkpoint-base.",
        )
    }

    override fun forceAppearanceRebake(): PcAvatarHealthActionResult {
        if (session.state.value != ConnectionState.CONNECTED || session.selfId == null) {
            return PcAvatarHealthActionResult(
                actionId = "force_rebake",
                succeeded = false,
                degraded = true,
                summary = "Force Appearance Rebake unavailable offline.",
                detail = "Connect to a region to rebake wearables and Bakes on Mesh textures.",
            )
        }
        val sentWearing = runCatching { session.ownAppearance.sendAgentIsNowWearing() }.getOrDefault(false)
        val sentAppearance = runCatching { session.ownAppearance.sendAppearance() }.getOrDefault(false)
        val sentTextures = runCatching { session.ownAppearance.sendAvatarTexturesRequest() }.getOrDefault(false)
        val cof = session.ownAppearance.cofVersion.takeIf { it >= 0 } ?: session.appearances.selfCofVersion ?: -1
        if (cof >= 0) {
            scope.launch(Dispatchers.Default) {
                runCatching { session.centralBake.requestBake(cof) }
            }
        }
        val steps = buildList {
            if (sentWearing) add("AgentIsNowWearing")
            if (sentAppearance) add("AvatarAppearance")
            if (sentTextures) add("AvatarTexturesRequest")
            if (cof >= 0) add("CentralBake(COF $cof)")
        }
        return if (steps.isNotEmpty()) {
            PcAvatarHealthActionResult(
                actionId = "force_rebake",
                succeeded = true,
                summary = "Triggered appearance rebake (${steps.joinToString(", ")}).",
            )
        } else {
            PcAvatarHealthActionResult(
                actionId = "force_rebake",
                succeeded = false,
                degraded = true,
                summary = "Appearance rebake could not be sent.",
                detail = "Agent session identifiers are not ready yet.",
            )
        }
    }

    override fun detachAttachment(row: PcSelfAttachmentRow): PcAvatarHealthActionResult {
        if (session.state.value != ConnectionState.CONNECTED) {
            return PcAvatarHealthActionResult(
                actionId = "detach_attachment",
                succeeded = false,
                degraded = true,
                summary = "Cannot detach ${row.name} while offline.",
                detail = "Reconnect to a region to detach worn attachments.",
            )
        }
        return when {
            row.itemId != null -> {
                runCatching { session.detachAttachment(row.itemId) }
                runCatching { session.recomputeAvatarComplexity() }
                PcAvatarHealthActionResult(
                    actionId = "detach_attachment",
                    succeeded = true,
                    summary = "Detached ${row.name} (${row.attachPointLabel}).",
                )
            }
            row.objectLocalId != 0L -> {
                runCatching { session.detachObject(row.objectLocalId) }
                runCatching { session.recomputeAvatarComplexity() }
                PcAvatarHealthActionResult(
                    actionId = "detach_attachment",
                    succeeded = true,
                    summary = "Detached ${row.name} (${row.attachPointLabel}).",
                )
            }
            else -> PcAvatarHealthActionResult(
                actionId = "detach_attachment",
                succeeded = false,
                degraded = true,
                summary = "Cannot detach ${row.name}.",
                detail = "Attachment item ID and local object ID are not yet known from the simulator.",
            )
        }
    }

    override suspend fun fetchAttachmentResources(): PcAttachmentResourcesState {
        if (session.state.value != ConnectionState.CONNECTED) {
            val state = PcAttachmentResourcesState.Unavailable(
                "Disconnected — connect to a region to inspect attachment script resources.",
            )
            lastResourcesState = state
            return state
        }
        val capUrl = session.capabilities.value["AttachmentResources"]
        if (capUrl.isNullOrBlank()) {
            val state = PcAttachmentResourcesState.Unavailable(
                "This region does not advertise the AttachmentResources capability.",
            )
            lastResourcesState = state
            return state
        }
        val result = runCatching {
            val response = http.get(
                url = capUrl,
                headers = mapOf("Accept" to "application/llsd+xml"),
                timeoutMs = 20_000,
            )
            if (response.status !in 200..299) {
                PcAttachmentResourcesState.Unavailable(
                    "AttachmentResources request failed (HTTP ${response.status}).",
                )
            } else {
                parseAttachmentResourcesLlsd(response.body.decodeToString())
            }
        }.getOrElse { err ->
            PcAttachmentResourcesState.Unavailable(
                "AttachmentResources query failed: ${err.message ?: err::class.simpleName}.",
            )
        }
        lastResourcesState = result
        return result
    }
}

/**
 * Coordinates Avatar Health diagnostics, one-click recovery actions, Full Avatar
 * Reset sequencing, and session system-log recording.
 */
class PcAvatarHealthCoordinator(
    private val gateway: PcAvatarHealthGateway,
    private val onLog: (String) -> Unit = { msg -> AppLog.info("avatar_health: $msg") },
) {
    fun snapshot(): PcAvatarHealthSnapshot = gateway.snapshot()

    fun stopAnimations(): PcAvatarHealthActionResult =
        record(gateway.stopAnimations())

    fun stopAndRevokePermissions(): PcAvatarHealthActionResult =
        record(gateway.stopAndRevokePermissions())

    fun releaseControls(): PcAvatarHealthActionResult =
        record(gateway.releaseControls())

    fun resetSkeletonAndUndeform(): PcAvatarHealthActionResult =
        record(gateway.resetSkeletonAndUndeform())

    suspend fun refreshAttachments(): PcAvatarHealthActionResult =
        record(gateway.refreshAttachments())

    fun forceAppearanceRebake(): PcAvatarHealthActionResult =
        record(gateway.forceAppearanceRebake())

    fun detachAttachment(row: PcSelfAttachmentRow): PcAvatarHealthActionResult =
        record(gateway.detachAttachment(row))

    suspend fun refreshScriptResources(): PcAttachmentResourcesState {
        val state = gateway.fetchAttachmentResources()
        when (state) {
            is PcAttachmentResourcesState.Loaded ->
                onLog("AttachmentResources refreshed: ${state.rows.size} attachment(s), ${state.totalScripts} script(s), ${state.totalMemoryKb} KB, ${state.totalUrls} URL(s).")
            is PcAttachmentResourcesState.Unavailable ->
                onLog("AttachmentResources unavailable: ${state.reason}")
            else -> Unit
        }
        return state
    }

    /**
     * Executes Stop & Revoke Permissions, Reset Skeleton & Undeform, Refresh
     * Attachments, and Force Appearance Rebake in sequence and reports the
     * combined outcome.
     */
    suspend fun fullAvatarReset(): PcAvatarHealthActionResult {
        val step1 = gateway.stopAndRevokePermissions()
        val step2 = gateway.resetSkeletonAndUndeform()
        val step3 = gateway.refreshAttachments()
        val step4 = gateway.forceAppearanceRebake()

        val steps = listOf(step1, step2, step3, step4)
        val succeededCount = steps.count { it.succeeded }
        val anyDegraded = steps.any { it.degraded }
        val details = steps.joinToString(" | ") { it.summary }
        val result = PcAvatarHealthActionResult(
            actionId = "full_avatar_reset",
            succeeded = succeededCount > 0,
            degraded = anyDegraded || succeededCount < steps.size,
            summary = "Full Avatar Reset completed ($succeededCount/${steps.size} steps active).",
            detail = details,
        )
        return record(result)
    }

    private fun record(result: PcAvatarHealthActionResult): PcAvatarHealthActionResult {
        onLog("[${result.actionId}] ${result.formattedMessage()}")
        return result
    }
}
