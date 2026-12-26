package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.WearableEntry
import java.util.ArrayDeque
import java.util.Locale
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min

/**
 * Bridge-local RLVa engine and narrow session-facing adapter (`app/`),
 * mirroring the canonical semantics and self-test contract of
 * `winui/LinkpointWinUI/RlvaPolicy.h` (Android PR #114).
 *
 * UI callers depend only on [PcRlvaGateProvider] / [PcRlvaSessionAdapter]
 * so `app/` can swap to `linkpoint-base` U-67 later without changing any
 * desktop panel or dialog call site.
 */

enum class PcRlvaCameraMode {
    ORBIT,
    MOUSELOOK,
    FOCUS,
}

sealed class PcRlvaEffect {
    data class ReplyOnChannel(val channel: Int, val message: String) : PcRlvaEffect()
    data class ForceSit(val targetId: String) : PcRlvaEffect()
    data object ForceUnsit : PcRlvaEffect()
    data class ForceTeleport(val x: Float, val y: Float, val z: Float) : PcRlvaEffect()
    data class ForceYaw(val yawRadians: Float) : PcRlvaEffect()
    data class QuerySharedFolder(
        val channel: Int,
        val subPath: String,
        val includeWornState: Boolean,
    ) : PcRlvaEffect()
    data class FindSharedFolder(
        val channel: Int,
        val criteria: String,
    ) : PcRlvaEffect()
    data class AttachSharedFolder(
        val subPath: String,
        val recursive: Boolean,
        val replaceExisting: Boolean,
    ) : PcRlvaEffect()
    data class DetachSharedFolder(
        val subPath: String,
        val recursive: Boolean,
    ) : PcRlvaEffect()
}

data class PcRlvaRestriction(
    val objectId: String,
    val objectName: String,
    val behaviour: String,
    val option: String,
) {
    fun formatCommand(): String = if (option.isEmpty()) "@$behaviour=n" else "@$behaviour:$option=n"
}

data class PcRlvaInventoryFolder(
    val id: String,
    val parentId: String,
    val name: String,
)

data class PcRlvaInventoryItem(
    val id: String,
    val name: String,
    val effectiveAssetType: Int,
    val linkTargetId: String = id,
    val flags: Int = 0,
    val ownerId: String = "",
    val groupMask: Int = 0,
    val everyoneMask: Int = 0,
    val nextOwnerMask: Int = 0,
    val description: String = "",
    val assetId: String? = null,
)

data class PcRlvaInventory(
    val rootId: String? = null,
    val folders: List<PcRlvaInventoryFolder> = emptyList(),
    val itemsByFolder: Map<String, List<PcRlvaInventoryItem>> = emptyMap(),
)

/**
 * Pure camera distance clamp contract matching `RlvaPolicy.h::CameraDistanceClamp`.
 */
class PcRlvaCameraClamp(
    var distance: Float = 7.5f,
    var mode: PcRlvaCameraMode = PcRlvaCameraMode.ORBIT,
    var minDistanceLimit: Float? = null,
    var maxDistanceLimit: Float? = null,
) {
    fun effectiveMaxDistance(): Float =
        maxDistanceLimit?.coerceIn(0f, PcRlvaUiGates.CAMERA_MAX_DISTANCE_METERS)
            ?: PcRlvaUiGates.CAMERA_MAX_DISTANCE_METERS

    fun effectiveMinDistance(): Float {
        val hi = effectiveMaxDistance()
        val lo = minDistanceLimit?.coerceIn(0f, PcRlvaUiGates.CAMERA_MAX_DISTANCE_METERS)
            ?: PcRlvaUiGates.CAMERA_MIN_DISTANCE_METERS
        return min(lo, hi)
    }

    fun clampDistance() {
        distance = distance.coerceIn(effectiveMinDistance(), effectiveMaxDistance())
    }

    fun applyDistanceLimits(minMeters: Float?, maxMeters: Float?) {
        minDistanceLimit = minMeters
        maxDistanceLimit = maxMeters
        clampDistance()
    }

    /** Returns true when the camera mode transitioned into or out of mouselook. */
    fun zoom(deltaMeters: Float): Boolean {
        val lo = effectiveMinDistance()
        val hi = effectiveMaxDistance()
        if (mode == PcRlvaCameraMode.MOUSELOOK) {
            if (deltaMeters > 0.2f && hi > 0.05f) {
                mode = PcRlvaCameraMode.ORBIT
                distance = 2.5f.coerceIn(lo, hi)
                return true
            }
            return false
        }
        distance = (distance + deltaMeters).coerceIn(lo, hi)
        val allowMouselook = minDistanceLimit == null ||
            (minDistanceLimit ?: Float.MAX_VALUE) <= PcRlvaUiGates.CAMERA_MIN_DISTANCE_METERS
        if (allowMouselook &&
            distance <= PcRlvaUiGates.CAMERA_MIN_DISTANCE_METERS + 0.05f &&
            deltaMeters < 0f &&
            mode == PcRlvaCameraMode.ORBIT
        ) {
            mode = PcRlvaCameraMode.MOUSELOOK
            return true
        }
        return false
    }
}

/**
 * Immutable lock-free snapshot of per-frame RLVa render state (camera distance
 * bounds and resolved vision-sphere parameters), published atomically via
 * `@Volatile` whenever restrictions or [PcRlvaEngine.enabled] change.
 */
data class PcRlvaRenderSnapshot(
    val minCameraDistanceMeters: Float? = null,
    val maxCameraDistanceMeters: Float? = null,
    val visionSphere: PcRlvaVisionSphereState = PcRlvaVisionSphereState.INACTIVE,
) {
    companion object {
        val INACTIVE = PcRlvaRenderSnapshot()
    }
}

/**
 * Read-only RLVa gate contract consumed by desktop UI panels and dialogs.
 * Narrow seam designed so `app/` can swap to `linkpoint-base` U-67 later.
 */
interface PcRlvaGateProvider {
    val enabled: Boolean
    fun canSit(): Boolean
    fun canUnsit(): Boolean
    fun canTeleportLandmark(): Boolean
    fun canTeleportLocation(): Boolean
    fun canTeleportHome(): Boolean = canTeleportLocation() && canTeleportLandmark()
    fun canAcceptTeleportLure(senderId: String? = null): Boolean
    fun canSendChat(channel: Int = 0): Boolean
    fun canReceiveChat(): Boolean
    fun canSendIm(targetId: String? = null): Boolean
    fun canReceiveIm(senderId: String? = null): Boolean
    fun canFly(): Boolean
    fun canOpenInventory(): Boolean
    fun canOpenWorldMap(): Boolean
    fun canShowMinimap(): Boolean
    fun canShowNames(): Boolean
    fun canShowLocation(): Boolean
    fun canSetEnvironment(): Boolean
    fun canDetach(attachPointName: String = ""): Boolean
    fun canAddOutfit(layerName: String = ""): Boolean
    fun canRemoveOutfit(layerName: String = ""): Boolean
    fun maxCameraDistanceMeters(): Float?
    fun minCameraDistanceMeters(): Float?
    fun maxTouchDistanceMeters(): Float?
    fun visionSphereState(): PcRlvaVisionSphereState
    fun renderSnapshot(): PcRlvaRenderSnapshot = PcRlvaRenderSnapshot(
        minCameraDistanceMeters = minCameraDistanceMeters(),
        maxCameraDistanceMeters = maxCameraDistanceMeters(),
        visionSphere = visionSphereState(),
    )
    fun activeRestrictions(): List<PcRlvaRestriction>
    fun activeCount(): Int
    fun auditFlags(): List<String>
}

/**
 * Session-facing RLVa adapter seam combining [PcRlvaGateProvider] with
 * enable/clear controls, chat stream interception, and change notifications.
 */
interface PcRlvaSessionAdapter : PcRlvaGateProvider {
    fun setEnabled(enabled: Boolean)
    fun clearAll()
    fun releaseObject(objectId: String)
    /**
     * Inspect a chat snapshot for new `llOwnerSay` `@`-commands.
     * Returns the set of entry IDs consumed as RLVa commands.
     */
    fun onChatSnapshot(entries: List<ChatEntry>): Set<Long>
    fun addListener(listener: () -> Unit)
    fun removeListener(listener: () -> Unit)
}

/**
 * Canonical bridge-local RLVa engine mirroring `winui/LinkpointWinUI/RlvaPolicy.h`.
 */
class PcRlvaEngine {
    companion object {
        const val SHARED_ROOT_NAME = "#RLV"
        const val RLV_VERSION_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2)"
        const val RLVA_VERSION_NEW_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2.0)"
        const val RLVA_VERSION_NUM = "2092800"
        const val BARE_FARTOUCH_METERS = 1.5f
        const val TOUCH_EPSILON_METERS = 1e-3f
        const val CHAT_TYPE_OWNER_SAY = 8
        const val ASSET_TYPE_CLOTHING = 5
        const val ASSET_TYPE_OBJECT = 6
        const val ASSET_TYPE_BODYPART = 13
        const val ASSET_TYPE_LINK = 24
        const val ASSET_TYPE_MESH = 49
        const val INVENTORY_LOCKED_TITLE = "Inventory Locked by RLVa"
        const val INVENTORY_LOCKED_MESSAGE =
            "An active attachment restriction (@showinv=n) is currently blocking Inventory access."
        const val WORLD_MAP_LOCKED_TITLE = "World Map Locked by RLVa"
        const val WORLD_MAP_LOCKED_MESSAGE =
            "An active attachment restriction (@showworldmap=n) is currently blocking World Map access."
        const val LURE_RESTRICTED_NOTICE = "Teleport lures are restricted by RLVa"
        const val TELEPORT_HOME_RESTRICTED_NOTICE = "Teleporting home is restricted by RLVa"

        private val CAM_MAX_PREFIXES = listOf("camdistmax:", "camzoommax:")
        private val CAM_MIN_PREFIXES = listOf("camdistmin:", "camzoommin:")

        fun inactiveSphere(): PcRlvaVisionSphereState = PcRlvaVisionSphereState.INACTIVE

        fun attachmentPointForSharedAttach(replaceExisting: Boolean): Int =
            if (replaceExisting) 0 else 0x80

        fun normalizeOption(option: String): String =
            option.trim().trim('/').lowercase(Locale.ROOT)

        fun formatSharedFolderReply(
            subFolderNames: List<String>,
            includeWornState: Boolean,
        ): String {
            val clean = subFolderNames
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith(".") }
                .sorted()
            if (!includeWornState) return clean.joinToString(",")
            val sb = StringBuilder("|00")
            for (n in clean) {
                sb.append(',').append(n).append("|00")
            }
            return sb.toString()
        }

        private fun folderPathPrefixes(folderPath: String): List<String> {
            val out = ArrayList<String>()
            var acc = ""
            for (seg in normalizeOption(folderPath).split('/')) {
                if (seg.isEmpty()) continue
                acc = if (acc.isEmpty()) seg else "$acc/$seg"
                out.add(acc)
            }
            return out
        }

        private fun parseFloat(raw: String): Float? {
            val t = raw.trim()
            if (t.isEmpty()) return null
            val v = t.toFloatOrNull() ?: return null
            return if (v.isFinite()) v else null
        }

        private fun parseInt(raw: String): Int? {
            val t = raw.trim()
            if (t.isEmpty()) return null
            return t.toIntOrNull()
        }
    }

    @Volatile
    private var enabledState: Boolean = false

    var enabled: Boolean
        get() = enabledState
        set(value) {
            updateEnabled(value)
        }

    @Volatile
    private var cachedRenderSnapshot: PcRlvaRenderSnapshot = PcRlvaRenderSnapshot.INACTIVE

    // TreeMap + TreeSet match std::map / std::set deterministic ordering in RlvaPolicy.h.
    private val byObject = TreeMap<String, TreeSet<String>>()
    private val objectNames = TreeMap<String, String>()
    private val sphereParams = TreeMap<String, PcRlvaVisionSphereState>()

    @Synchronized
    private fun updateEnabled(value: Boolean) {
        if (enabledState == value) return
        enabledState = value
        rebuildRenderSnapshotLocked()
    }

    fun isRlvaCommand(raw: String): Boolean = raw.length >= 2 && raw[0] == '@'

    @Synchronized
    fun processCommand(
        objectId: String,
        objectName: String,
        rawMessage: String,
    ): List<PcRlvaEffect> {
        val effects = ArrayList<PcRlvaEffect>()
        if (!enabled || !isRlvaCommand(rawMessage)) return effects
        if (objectName.trim().isNotEmpty()) {
            objectNames[objectId] = objectName
        }
        for (rawToken in rawMessage.substring(1).split(',')) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue
            val eq = token.indexOf('=')
            val lhs = if (eq < 0) token else token.substring(0, eq).trim()
            val param = if (eq < 0) "" else token.substring(eq + 1).trim()
            val colon = lhs.indexOf(':')
            val behaviour = (if (colon < 0) lhs else lhs.substring(0, colon)).lowercase(Locale.ROOT)
            val option = if (colon < 0) "" else lhs.substring(colon + 1).trim()
            val force = param.equals("force", ignoreCase = true)

            when (behaviour) {
                "clear" -> {
                    if (option.isEmpty()) {
                        byObject.remove(objectId)
                        sphereParams.remove(objectId)
                    } else {
                        val set = byObject[objectId]
                        if (set != null) {
                            val it = set.iterator()
                            while (it.hasNext()) {
                                if (it.next().contains(option, ignoreCase = true)) {
                                    it.remove()
                                }
                            }
                            if (set.isEmpty()) byObject.remove(objectId)
                        }
                        if (option.contains("setsphere", ignoreCase = true) ||
                            option.contains("sphere", ignoreCase = true)
                        ) {
                            sphereParams.remove(objectId)
                        }
                    }
                }
                "version", "versionnew", "versionnum", "getstatus", "getstatusall" -> {
                    val ch = parseInt(param)
                    if (ch != null && ch > 0) {
                        val msg = when (behaviour) {
                            "version" -> RLV_VERSION_STRING
                            "versionnew" -> RLVA_VERSION_NEW_STRING
                            "versionnum" -> RLVA_VERSION_NUM
                            else -> {
                                val filter = option.lowercase(Locale.ROOT)
                                val keys = TreeSet<String>()
                                if (behaviour == "getstatus") {
                                    byObject[objectId]?.let { keys.addAll(it) }
                                } else {
                                    for (set in byObject.values) {
                                        keys.addAll(set)
                                    }
                                }
                                val joined = keys
                                    .filter { filter.isEmpty() || it.contains(filter) }
                                    .joinToString("/")
                                if (joined.isEmpty()) "/" else "/$joined"
                            }
                        }
                        effects.add(PcRlvaEffect.ReplyOnChannel(ch, msg))
                    }
                }
                "sit" -> {
                    if (force && option.isNotEmpty()) {
                        effects.add(PcRlvaEffect.ForceSit(option))
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }
                "unsit" -> {
                    if (force) {
                        effects.add(PcRlvaEffect.ForceUnsit)
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }
                "tpto" -> {
                    if (force && option.isNotEmpty()) {
                        val parts = option.split('/').mapNotNull { parseFloat(it) }
                        if (parts.size >= 3) {
                            effects.add(PcRlvaEffect.ForceTeleport(parts[0], parts[1], parts[2]))
                        }
                    }
                }
                "setrot" -> {
                    if (force && option.isNotEmpty()) {
                        parseFloat(option)?.let { yaw ->
                            effects.add(PcRlvaEffect.ForceYaw(yaw))
                        }
                    }
                }
                "getinv", "getinvworn" -> {
                    val ch = parseInt(param)
                    if (ch != null && ch > 0) {
                        effects.add(
                            PcRlvaEffect.QuerySharedFolder(
                                channel = ch,
                                subPath = option,
                                includeWornState = behaviour == "getinvworn",
                            ),
                        )
                    }
                }
                "findfolder" -> {
                    val ch = parseInt(param)
                    if (ch != null && ch > 0) {
                        effects.add(PcRlvaEffect.FindSharedFolder(channel = ch, criteria = option))
                    }
                }
                "attach", "attachover", "attachall", "attachallover" -> {
                    if (force) {
                        effects.add(
                            PcRlvaEffect.AttachSharedFolder(
                                subPath = option,
                                recursive = behaviour == "attachall" || behaviour == "attachallover",
                                replaceExisting = behaviour == "attach" || behaviour == "attachall",
                            ),
                        )
                    } else {
                        applyRestriction(objectId, "attach", option, param)
                    }
                }
                "detach", "detachall" -> {
                    if (force) {
                        effects.add(
                            PcRlvaEffect.DetachSharedFolder(
                                subPath = option,
                                recursive = behaviour == "detachall",
                            ),
                        )
                    } else {
                        applyRestriction(objectId, "detach", option, param)
                    }
                }
                "setsphere" -> handleSetSphere(objectId, option, param)
                "setsphere_distmin",
                "setsphere_distmax",
                "setsphere_valuemin",
                "setsphere_valuemax",
                "setsphere_tint",
                "setsphere_mode",
                -> handleSetSphereParam(objectId, behaviour, option, param)
                else -> applyRestriction(objectId, behaviour, option, param)
            }
        }
        rebuildRenderSnapshotLocked()
        return effects
    }

    @Synchronized
    fun releaseObject(objectId: String) {
        byObject.remove(objectId)
        objectNames.remove(objectId)
        sphereParams.remove(objectId)
        rebuildRenderSnapshotLocked()
    }

    @Synchronized
    fun clearAll() {
        byObject.clear()
        objectNames.clear()
        sphereParams.clear()
        rebuildRenderSnapshotLocked()
    }

    @Synchronized
    fun isRestricted(behaviour: String, option: String = ""): Boolean {
        if (!enabled) return false
        val b = behaviour.lowercase(Locale.ROOT)
        val norm = normalizeOption(option)
        val exact = if (norm.isEmpty()) b else "$b:$norm"
        for (set in byObject.values) {
            if (b in set || exact in set) return true
        }
        return false
    }

    @Synchronized
    fun hasException(behaviour: String, option: String): Boolean {
        if (!enabled) return false
        val norm = normalizeOption(option)
        if (norm.isEmpty()) return false
        val exact = "${behaviour.lowercase(Locale.ROOT)}:$norm"
        for (set in byObject.values) {
            if (exact in set) return true
        }
        return false
    }

    fun canSit(): Boolean = !isRestricted("sit")
    fun canUnsit(): Boolean = !isRestricted("unsit")
    fun canTeleportLandmark(): Boolean = !isRestricted("tplm")
    fun canTeleportLocation(): Boolean = !isRestricted("tploc")
    fun canTeleportHome(): Boolean = canTeleportLocation() && canTeleportLandmark()
    fun canAcceptTeleportLure(senderId: String? = null): Boolean =
        !isRestricted("tplure") || (senderId != null && hasException("tplure", senderId))
    fun canSendChat(channel: Int = 0): Boolean = if (channel == 0) !isRestricted("sendchat") else true
    fun canReceiveChat(): Boolean = !isRestricted("recvchat")
    fun canSendIm(targetId: String? = null): Boolean =
        !isRestricted("sendim") || (targetId != null && hasException("sendim", targetId))
    fun canReceiveIm(senderId: String? = null): Boolean =
        !isRestricted("recvim") || (senderId != null && hasException("recvim", senderId))
    fun canFly(): Boolean = !isRestricted("fly")
    fun canOpenInventory(): Boolean = !isRestricted("showinv")
    fun canOpenWorldMap(): Boolean = !isRestricted("showworldmap")
    fun canShowMinimap(): Boolean = !isRestricted("showminimap")
    fun canShowNames(): Boolean = !isRestricted("shownames") && !isRestricted("shownametags")
    fun canShowLocation(): Boolean = !isRestricted("showloc")
    fun canSetEnvironment(): Boolean = !isRestricted("setenv")
    fun canDetach(attachPointName: String = ""): Boolean =
        !isRestricted("detach") && (attachPointName.isEmpty() || !isRestricted("detach", attachPointName))
    fun canAddOutfit(layerName: String = ""): Boolean =
        !isRestricted("addoutfit") && (layerName.isEmpty() || !isRestricted("addoutfit", layerName))
    fun canRemoveOutfit(layerName: String = ""): Boolean =
        !isRestricted("remoutfit") && (layerName.isEmpty() || !isRestricted("remoutfit", layerName))
    fun canModifyOutfit(): Boolean = canAddOutfit() && canRemoveOutfit()

    @Synchronized
    fun canAttachSharedFolder(folderPath: String): Boolean {
        if (!enabled) return true
        if (isRestricted("sharedwear")) return false
        for (prefix in folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("attach", prefix) || isRestrictedExact("sharedwear", prefix)) {
                return false
            }
        }
        return true
    }

    @Synchronized
    fun canDetachSharedFolder(folderPath: String): Boolean {
        if (!enabled) return true
        if (isRestricted("sharedunwear")) return false
        for (prefix in folderPathPrefixes(folderPath)) {
            if (isRestrictedExact("detach", prefix) || isRestrictedExact("sharedunwear", prefix)) {
                return false
            }
        }
        return true
    }

    @Synchronized
    fun isFolderLocked(folderPath: String): Boolean =
        !canAttachSharedFolder(folderPath) || !canDetachSharedFolder(folderPath)

    /** Lock-free read of the immutable per-frame RLVa render snapshot. */
    fun renderSnapshot(): PcRlvaRenderSnapshot = cachedRenderSnapshot

    /** Lock-free read of the cached maximum camera distance limit. */
    fun maxCameraDistanceMeters(): Float? = cachedRenderSnapshot.maxCameraDistanceMeters

    /** Lock-free read of the cached minimum camera distance limit. */
    fun minCameraDistanceMeters(): Float? = cachedRenderSnapshot.minCameraDistanceMeters

    @Synchronized
    fun maxTouchDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                if (k == "fartouch") {
                    limit = if (limit != null) min(limit, BARE_FARTOUCH_METERS) else BARE_FARTOUCH_METERS
                } else if (k.startsWith("fartouch:")) {
                    val d = parseFloat(k.substring(9))
                    if (d != null && d >= 0f) {
                        limit = if (limit != null) min(limit, d) else d
                    }
                }
            }
        }
        return limit
    }

    /** Lock-free read of the cached resolved vision-sphere state. */
    fun visionSphereState(): PcRlvaVisionSphereState = cachedRenderSnapshot.visionSphere

    @Synchronized
    internal fun recomputeRenderSnapshotForTest(): PcRlvaRenderSnapshot = computeRenderSnapshotLocked()

    private fun rebuildRenderSnapshotLocked() {
        cachedRenderSnapshot = computeRenderSnapshotLocked()
    }

    private fun computeRenderSnapshotLocked(): PcRlvaRenderSnapshot {
        if (!enabledState) return PcRlvaRenderSnapshot.INACTIVE
        return PcRlvaRenderSnapshot(
            minCameraDistanceMeters = cameraLimit(CAM_MIN_PREFIXES, takeMin = false),
            maxCameraDistanceMeters = cameraLimit(CAM_MAX_PREFIXES, takeMin = true),
            visionSphere = computeVisionSphereStateLocked(),
        )
    }

    private fun computeVisionSphereStateLocked(): PcRlvaVisionSphereState {
        if (!enabledState || !isRestricted("setsphere")) return inactiveSphere()
        val configs = ArrayList<PcRlvaVisionSphereState>()
        for ((objId, set) in byObject) {
            if ("setsphere" !in set) continue
            val existing = sphereParams[objId]
            configs.add(existing ?: PcRlvaVisionSphereState(active = true))
        }
        if (configs.isEmpty()) return PcRlvaVisionSphereState(active = true)
        var out = configs.first().copy(active = true)
        for (i in 1 until configs.size) {
            val c = configs[i]
            out = out.copy(
                active = true,
                distMinMeters = min(out.distMinMeters, c.distMinMeters),
                distMaxMeters = min(out.distMaxMeters, c.distMaxMeters),
                valueMin = max(out.valueMin, c.valueMin),
                valueMax = max(out.valueMax, c.valueMax),
                tintRed = c.tintRed,
                tintGreen = c.tintGreen,
                tintBlue = c.tintBlue,
                mode = c.mode,
            )
        }
        return out.copy(distMaxMeters = max(out.distMaxMeters, out.distMinMeters))
    }

    // ---- #RLV shared-folder tree --------------------------------------------------------

    fun findSharedRootFolder(inv: PcRlvaInventory): PcRlvaInventoryFolder? {
        val rootId = inv.rootId ?: return null
        return inv.folders.firstOrNull { f ->
            f.parentId == rootId && f.name.equals(SHARED_ROOT_NAME, ignoreCase = true)
        }
    }

    fun resolveSharedFolder(inv: PcRlvaInventory, subPath: String): PcRlvaInventoryFolder? {
        val root = findSharedRootFolder(inv) ?: return null
        val segments = subPath.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return root
        var current = root
        for (seg in segments) {
            if (seg.startsWith(".")) return null
            val next = inv.folders.firstOrNull { f ->
                f.parentId == current.id &&
                    !f.name.startsWith(".") &&
                    f.name.equals(seg, ignoreCase = true)
            } ?: return null
            current = next
        }
        return current
    }

    fun visibleSharedSubfolders(inv: PcRlvaInventory, folderId: String): List<PcRlvaInventoryFolder> =
        inv.folders
            .filter { f -> f.parentId == folderId && f.name.trim().isNotEmpty() && !f.name.startsWith(".") }
            .sortedBy { it.name }

    fun querySharedFolderReply(
        inv: PcRlvaInventory,
        subPath: String,
        includeWornState: Boolean,
        wornItemIds: Set<String>,
    ): String {
        val target = resolveSharedFolder(inv, subPath) ?: return ""
        val children = visibleSharedSubfolders(inv, target.id)
        if (!includeWornState) {
            return children.joinToString(",") { it.name }
        }
        val sb = StringBuilder("|").append(computeFolderWornMask(inv, target.id, wornItemIds))
        for (c in children) {
            sb.append(',').append(c.name).append('|').append(computeFolderWornMask(inv, c.id, wornItemIds))
        }
        return sb.toString()
    }

    fun computeFolderWornMask(
        inv: PcRlvaInventory,
        folderId: String,
        wornItemIds: Set<String>,
    ): String {
        val direct = wornStateDigit(wearableOrAttachableItems(inv, folderId), wornItemIds)
        val descendant = wornStateDigit(collectDescendantWearableItems(inv, folderId), wornItemIds)
        return "$direct$descendant"
    }

    fun findSharedFolderPath(inv: PcRlvaInventory, criteria: String): String {
        val root = findSharedRootFolder(inv) ?: return ""
        val keywords = criteria.split("&&")
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
        if (keywords.isEmpty()) return ""
        val queue = ArrayDeque<Pair<PcRlvaInventoryFolder, String>>()
        for (c in visibleSharedSubfolders(inv, root.id)) {
            queue.addLast(c to c.name)
        }
        val visited = HashSet<String>()
        while (queue.isNotEmpty()) {
            val (folder, relPath) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            val lowerPath = relPath.lowercase(Locale.ROOT)
            if (keywords.all { lowerPath.contains(it) }) {
                return relPath
            }
            for (c in visibleSharedSubfolders(inv, folder.id)) {
                queue.addLast(c to "$relPath/${c.name}")
            }
        }
        return ""
    }

    fun collectSharedFolderItems(
        inv: PcRlvaInventory,
        subPath: String,
        recursive: Boolean,
    ): List<Pair<String, PcRlvaInventoryItem>> {
        val out = ArrayList<Pair<String, PcRlvaInventoryItem>>()
        val target = resolveSharedFolder(inv, subPath) ?: return out
        val queue = ArrayDeque<Pair<PcRlvaInventoryFolder, String>>()
        queue.addLast(target to normalizeOption(subPath))
        val visited = HashSet<String>()
        while (queue.isNotEmpty()) {
            val (folder, normPath) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            for (item in wearableOrAttachableItems(inv, folder.id)) {
                out.add(normPath to item)
            }
            if (recursive) {
                for (c in visibleSharedSubfolders(inv, folder.id)) {
                    val lower = c.name.lowercase(Locale.ROOT)
                    val next = if (normPath.isEmpty()) lower else "$normPath/$lower"
                    queue.addLast(c to next)
                }
            }
        }
        return out
    }

    @Synchronized
    fun activeRestrictions(): List<PcRlvaRestriction> {
        if (!enabled) return emptyList()
        val out = ArrayList<PcRlvaRestriction>()
        for ((objId, set) in byObject) {
            val name = objectNames[objId] ?: objId.take(8)
            for (k in set) {
                val colon = k.indexOf(':')
                out.add(
                    PcRlvaRestriction(
                        objectId = objId,
                        objectName = name,
                        behaviour = if (colon < 0) k else k.substring(0, colon),
                        option = if (colon < 0) "" else k.substring(colon + 1),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun activeCount(): Int {
        if (!enabled) return 0
        var n = 0
        for (set in byObject.values) n += set.size
        return n
    }

    @Synchronized
    fun auditFlags(): List<String> {
        val flags = ArrayList<String>()
        if (!canFly()) flags.add("Fly locked")
        if (!canOpenInventory()) flags.add("Inventory locked")
        if (!canOpenWorldMap()) flags.add("World Map locked")
        if (!canShowMinimap()) flags.add("Mini-Map hidden")
        if (!canShowNames()) flags.add("Names hidden")
        if (!canShowLocation()) flags.add("Location hidden")
        if (!canAcceptTeleportLure()) flags.add("TP lures blocked")
        if (!canSetEnvironment()) flags.add("Env locked")
        maxTouchDistanceMeters()?.let { d ->
            flags.add(String.format(Locale.US, "Touch \u2264 %.1fm", d))
        }
        minCameraDistanceMeters()?.let { d ->
            flags.add(String.format(Locale.US, "Cam \u2265 %.1fm", d))
        }
        maxCameraDistanceMeters()?.let { d ->
            flags.add(String.format(Locale.US, "Cam \u2264 %.1fm", d))
        }
        if (visionSphereState().active) flags.add("Vision sphere")
        return flags
    }

    // ---- private helpers ----------------------------------------------------------------

    private fun applyRestriction(
        objectId: String,
        behaviour: String,
        option: String,
        param: String,
    ) {
        val norm = normalizeOption(option)
        val key = if (norm.isEmpty()) behaviour else "$behaviour:$norm"
        when (param.lowercase(Locale.ROOT)) {
            "n", "add" -> byObject.getOrPut(objectId) { TreeSet() }.add(key)
            "y", "rem" -> {
                val set = byObject[objectId]
                if (set != null) {
                    set.remove(key)
                    if (set.isEmpty()) byObject.remove(objectId)
                }
            }
        }
    }

    private fun handleSetSphere(objectId: String, option: String, param: String) {
        when (param.lowercase(Locale.ROOT)) {
            "n", "add" -> {
                applyRestriction(objectId, "setsphere", "", "n")
                var updated = (sphereParams[objectId] ?: PcRlvaVisionSphereState()).copy(active = true)
                if (option.isNotEmpty()) {
                    val parts = option.split('/').mapNotNull { parseFloat(it) }
                    if (parts.size >= 2) {
                        val dMin = max(parts[0], 0f)
                        val dMax = max(parts[1], dMin)
                        updated = updated.copy(distMinMeters = dMin, distMaxMeters = dMax)
                    } else if (parts.size == 1) {
                        updated = updated.copy(distMaxMeters = max(parts[0], 0.1f))
                    }
                }
                sphereParams[objectId] = updated
            }
            "y", "rem" -> {
                val set = byObject[objectId]
                if (set != null) {
                    val it = set.iterator()
                    while (it.hasNext()) {
                        val k = it.next()
                        if (k == "setsphere" || k.startsWith("setsphere:")) {
                            it.remove()
                        }
                    }
                    if (set.isEmpty()) byObject.remove(objectId)
                }
                sphereParams.remove(objectId)
            }
        }
    }

    private fun handleSetSphereParam(
        objectId: String,
        behaviour: String,
        option: String,
        param: String,
    ) {
        val p = param.lowercase(Locale.ROOT)
        if (p != "force" && p != "n" && p != "add") return
        var cur = sphereParams[objectId] ?: PcRlvaVisionSphereState(active = true)
        when (behaviour) {
            "setsphere_distmin" -> parseFloat(option)?.let { cur = cur.copy(distMinMeters = max(it, 0f)) }
            "setsphere_distmax" -> parseFloat(option)?.let { cur = cur.copy(distMaxMeters = max(it, 0f)) }
            "setsphere_valuemin" -> parseFloat(option)?.let { cur = cur.copy(valueMin = it.coerceIn(0f, 1f)) }
            "setsphere_valuemax" -> parseFloat(option)?.let { cur = cur.copy(valueMax = it.coerceIn(0f, 1f)) }
            "setsphere_mode" -> parseInt(option)?.let { cur = cur.copy(mode = it.coerceIn(0, 2)) }
            "setsphere_tint" -> {
                val rgb = option.split('/').mapNotNull { parseFloat(it) }
                if (rgb.size >= 3) {
                    cur = cur.copy(
                        tintRed = rgb[0].coerceIn(0f, 1f),
                        tintGreen = rgb[1].coerceIn(0f, 1f),
                        tintBlue = rgb[2].coerceIn(0f, 1f),
                    )
                }
            }
        }
        sphereParams[objectId] = cur
    }

    private fun isRestrictedExact(behaviour: String, option: String): Boolean {
        val norm = normalizeOption(option)
        if (norm.isEmpty()) return false
        val exact = "${behaviour.lowercase(Locale.ROOT)}:$norm"
        for (set in byObject.values) {
            if (exact in set) return true
        }
        return false
    }

    private fun cameraLimit(prefixes: List<String>, takeMin: Boolean): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (set in byObject.values) {
            for (k in set) {
                for (prefix in prefixes) {
                    if (!k.startsWith(prefix)) continue
                    val d = parseFloat(k.substring(prefix.length))
                    if (d != null && d >= 0f) {
                        limit = when {
                            limit == null -> d
                            takeMin -> min(limit, d)
                            else -> max(limit, d)
                        }
                    }
                }
            }
        }
        return limit
    }

    private fun wearableOrAttachableItems(
        inv: PcRlvaInventory,
        folderId: String,
    ): List<PcRlvaInventoryItem> =
        inv.itemsByFolder[folderId].orEmpty().filter { item ->
            val t = item.effectiveAssetType
            t == ASSET_TYPE_CLOTHING ||
                t == ASSET_TYPE_BODYPART ||
                t == ASSET_TYPE_OBJECT ||
                t == ASSET_TYPE_MESH
        }

    private fun collectDescendantWearableItems(
        inv: PcRlvaInventory,
        folderId: String,
    ): List<PcRlvaInventoryItem> {
        val out = ArrayList<PcRlvaInventoryItem>()
        val queue = ArrayDeque<PcRlvaInventoryFolder>()
        for (c in visibleSharedSubfolders(inv, folderId)) queue.addLast(c)
        val visited = HashSet<String>()
        while (queue.isNotEmpty()) {
            val folder = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            out.addAll(wearableOrAttachableItems(inv, folder.id))
            for (c in visibleSharedSubfolders(inv, folder.id)) queue.addLast(c)
        }
        return out
    }

    private fun wornStateDigit(
        items: List<PcRlvaInventoryItem>,
        wornItemIds: Set<String>,
    ): Int {
        if (items.isEmpty()) return 0
        var worn = 0
        for (item in items) {
            if (item.id in wornItemIds || (item.linkTargetId.isNotEmpty() && item.linkTargetId in wornItemIds)) {
                worn++
            }
        }
        return when {
            worn == 0 -> 1
            worn == items.size -> 3
            else -> 2
        }
    }
}

/**
 * Effect dispatch sink for [PcBridgeRlvaSessionAdapter], enabling both live
 * [ViewerSession] execution and deterministic headless self-tests.
 */
interface PcRlvaEffectSink {
    fun inventorySnapshot(): PcRlvaInventory
    fun wornItemIds(): Set<String>
    fun sendChannelReply(channel: Int, message: String)
    fun attachInventoryItem(item: PcRlvaInventoryItem, replaceExisting: Boolean)
    fun detachInventoryItem(item: PcRlvaInventoryItem)
    fun forceSit(targetId: String) {}
    fun forceUnsit() {}
    fun forceYaw(yawRadians: Float) {}
}

/**
 * Convert `linkpoint-base` [InventoryState] into a [PcRlvaInventory] snapshot,
 * resolving link items (assetType 24) to their target's effective asset type.
 */
fun InventoryState.toPcRlvaInventory(): PcRlvaInventory {
    val allItemsById = HashMap<Uuid, app.linkpoint.core.model.InventoryItem>()
    for (list in items.values) {
        for (it in list) allItemsById[it.id] = it
    }
    val folderList = folders.values.map { f ->
        PcRlvaInventoryFolder(
            id = f.id.toString(),
            parentId = f.parentId?.toString() ?: "",
            name = f.name,
        )
    }
    val itemsMap = HashMap<String, List<PcRlvaInventoryItem>>()
    for ((folderId, list) in items) {
        itemsMap[folderId.toString()] = list.map { item ->
            val target = if (item.assetType == PcRlvaEngine.ASSET_TYPE_LINK && item.assetId != null) {
                allItemsById[item.assetId]
            } else {
                null
            }
            val effectiveType = target?.assetType ?: item.assetType
            val linkTarget = target?.id?.toString() ?: item.assetId?.takeIf { aid ->
                aid != Uuid.ZERO && item.assetType == PcRlvaEngine.ASSET_TYPE_LINK
            }?.toString() ?: item.id.toString()
            PcRlvaInventoryItem(
                id = item.id.toString(),
                name = item.name,
                effectiveAssetType = effectiveType,
                linkTargetId = linkTarget,
                flags = target?.flags ?: item.flags,
                ownerId = (target?.ownerId ?: item.ownerId).toString(),
                groupMask = target?.groupMask ?: item.groupMask,
                everyoneMask = target?.everyoneMask ?: item.everyoneMask,
                nextOwnerMask = target?.nextOwnerMask ?: item.nextOwnerMask,
                description = target?.description ?: item.description,
                assetId = (target?.assetId ?: item.assetId)?.toString(),
            )
        }
    }
    return PcRlvaInventory(
        rootId = rootId?.toString(),
        folders = folderList,
        itemsByFolder = itemsMap,
    )
}

/**
 * Live [PcRlvaEffectSink] backed by a [ViewerSession].
 */
class PcViewerSessionRlvaSink(
    private val session: ViewerSession,
    private val onStatus: (String) -> Unit = {},
) : PcRlvaEffectSink {
    private val trackedAttachedIds = java.util.Collections.synchronizedSet(HashSet<String>())

    override fun inventorySnapshot(): PcRlvaInventory = session.inventory.value.toPcRlvaInventory()

    override fun wornItemIds(): Set<String> {
        val ids = HashSet<String>()
        for (w in session.ownAppearance.wearables.value) {
            ids.add(w.itemId.toString())
        }
        synchronized(trackedAttachedIds) {
            ids.addAll(trackedAttachedIds)
        }
        val selfId = session.selfId
        if (selfId != null) {
            for (att in session.attachments.attachmentsFor(selfId).values) {
                ids.add(att.objectId.toString())
            }
        }
        return ids
    }

    override fun sendChannelReply(channel: Int, message: String) {
        if (channel <= 0) return
        runCatching { session.sendChat(message, chatType = 1, channel = channel) }
            .onFailure { AppLog.error("RLVa channel reply failed (ch=$channel)", it) }
    }

    override fun attachInventoryItem(item: PcRlvaInventoryItem, replaceExisting: Boolean) {
        val targetId = runCatching { Uuid.fromString(item.linkTargetId.ifEmpty { item.id }) }.getOrNull() ?: return
        val selfId = session.selfId ?: Uuid.ZERO
        if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_OBJECT ||
            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_MESH
        ) {
            val point = PcRlvaEngine.attachmentPointForSharedAttach(replaceExisting)
            val ownerUuid = runCatching { Uuid.fromString(item.ownerId) }.getOrNull() ?: selfId
            val rez = Messages.RezAttachment(
                itemId = targetId,
                ownerId = ownerUuid,
                point = point,
                itemFlags = item.flags.toLong() and 0xFFFFFFFFL,
                groupMask = item.groupMask.toLong() and 0xFFFFFFFFL,
                everyoneMask = item.everyoneMask.toLong() and 0xFFFFFFFFL,
                nextOwnerMask = item.nextOwnerMask.toLong() and 0xFFFFFFFFL,
                name = item.name,
                description = item.description,
            )
            runCatching { session.rezAttachment(rez) }
                .onSuccess {
                    trackedAttachedIds.add(item.id)
                    trackedAttachedIds.add(targetId.toString())
                }
                .onFailure { AppLog.error("RLVa rezAttachment failed for ${item.name}", it) }
        } else if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_CLOTHING ||
            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_BODYPART
        ) {
            val assetUuid = item.assetId?.let { runCatching { Uuid.fromString(it) }.getOrNull() } ?: return
            val slot = item.flags and 0xFF
            val current = session.ownAppearance.wearables.value.toMutableList()
            if (replaceExisting) {
                current.removeAll { it.wearableType == slot }
            }
            if (current.none { it.itemId == targetId }) {
                current.add(WearableEntry(itemId = targetId, assetId = assetUuid, wearableType = slot))
                runCatching { session.ownAppearance.setWearables(current) }
                    .onFailure { AppLog.error("RLVa wearable attach failed for ${item.name}", it) }
            }
        }
    }

    override fun detachInventoryItem(item: PcRlvaInventoryItem) {
        val targetId = runCatching { Uuid.fromString(item.linkTargetId.ifEmpty { item.id }) }.getOrNull() ?: return
        if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_OBJECT ||
            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_MESH
        ) {
            runCatching { session.detachAttachment(targetId) }
                .onSuccess {
                    trackedAttachedIds.remove(item.id)
                    trackedAttachedIds.remove(targetId.toString())
                }
                .onFailure { AppLog.error("RLVa detachAttachment failed for ${item.name}", it) }
        } else if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_CLOTHING) {
            val slot = item.flags and 0xFF
            // Body-part slots (0..3: shape, skin, hair, eyes) cannot be removed.
            if (slot in 0..3) return
            val current = session.ownAppearance.wearables.value
            val filtered = current.filterNot {
                it.itemId == targetId || it.itemId.toString() == item.id
            }
            if (filtered.size != current.size) {
                runCatching { session.ownAppearance.setWearables(filtered) }
                    .onFailure { AppLog.error("RLVa wearable detach failed for ${item.name}", it) }
            }
        }
    }

    override fun forceSit(targetId: String) {
        val uuid = runCatching { Uuid.fromString(targetId) }.getOrNull() ?: return
        runCatching { session.requestSitOnObject(uuid) }
            .onFailure { onStatus("RLVa force-sit failed: ${it.message ?: it.javaClass.simpleName}") }
    }

    override fun forceUnsit() {
        runCatching { session.standUp() }
            .onFailure { onStatus("RLVa force-unsit failed: ${it.message ?: it.javaClass.simpleName}") }
    }

    override fun forceYaw(yawRadians: Float) {
        runCatching { session.setMovement(forward = 0, strafe = 0, up = 0, yaw = yawRadians) }
    }
}

/**
 * Bridge-local [PcRlvaSessionAdapter] backed by [PcRlvaEngine] and [PcRlvaEffectSink].
 */
class PcBridgeRlvaSessionAdapter(
    private val sink: PcRlvaEffectSink,
    initialEnabled: Boolean = false,
    private val engine: PcRlvaEngine = PcRlvaEngine(),
) : PcRlvaSessionAdapter {

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val processedChatIds = java.util.Collections.synchronizedSet(HashSet<Long>())

    init {
        engine.enabled = initialEnabled
    }

    override val enabled: Boolean
        get() = engine.enabled

    override fun setEnabled(enabled: Boolean) {
        if (engine.enabled == enabled) return
        engine.enabled = enabled
        if (!enabled) {
            engine.clearAll()
        }
        notifyListeners()
    }

    override fun clearAll() {
        engine.clearAll()
        notifyListeners()
    }

    override fun releaseObject(objectId: String) {
        engine.releaseObject(objectId)
        notifyListeners()
    }

    override fun onChatSnapshot(entries: List<ChatEntry>): Set<Long> {
        val consumed = HashSet<Long>()
        var changed = false
        for (entry in entries) {
            if (!processedChatIds.add(entry.id)) continue
            if (entry.outgoing || entry.history || entry.offline) continue
            if (entry.kind != ChatKind.OBJECT_IM || entry.chatType != PcRlvaEngine.CHAT_TYPE_OWNER_SAY) continue
            if (!engine.isRlvaCommand(entry.text)) continue
            if (!engine.enabled) continue
            consumed.add(entry.id)
            val objectId = entry.fromId?.toString() ?: entry.fromName.ifBlank { "unknown" }
            val effects = engine.processCommand(objectId, entry.fromName, entry.text)
            dispatchEffects(effects)
            changed = true
        }
        if (changed) notifyListeners()
        return consumed
    }

    fun processCommandDirect(objectId: String, objectName: String, rawMessage: String): List<PcRlvaEffect> {
        val effects = engine.processCommand(objectId, objectName, rawMessage)
        if (engine.enabled && engine.isRlvaCommand(rawMessage)) {
            dispatchEffects(effects)
            notifyListeners()
        }
        return effects
    }

    private fun dispatchEffects(effects: List<PcRlvaEffect>) {
        for (effect in effects) {
            when (effect) {
                is PcRlvaEffect.ReplyOnChannel -> sink.sendChannelReply(effect.channel, effect.message)
                is PcRlvaEffect.ForceSit -> sink.forceSit(effect.targetId)
                is PcRlvaEffect.ForceUnsit -> sink.forceUnsit()
                is PcRlvaEffect.ForceTeleport -> {
                    // Intra-region / coordinate teleport requires region lookup; no-op if unavailable.
                }
                is PcRlvaEffect.ForceYaw -> sink.forceYaw(effect.yawRadians)
                is PcRlvaEffect.QuerySharedFolder -> {
                    val reply = engine.querySharedFolderReply(
                        inv = sink.inventorySnapshot(),
                        subPath = effect.subPath,
                        includeWornState = effect.includeWornState,
                        wornItemIds = sink.wornItemIds(),
                    )
                    sink.sendChannelReply(effect.channel, reply)
                }
                is PcRlvaEffect.FindSharedFolder -> {
                    val reply = engine.findSharedFolderPath(sink.inventorySnapshot(), effect.criteria)
                    sink.sendChannelReply(effect.channel, reply)
                }
                is PcRlvaEffect.AttachSharedFolder -> {
                    val items = engine.collectSharedFolderItems(
                        inv = sink.inventorySnapshot(),
                        subPath = effect.subPath,
                        recursive = effect.recursive,
                    )
                    for ((folderPath, item) in items) {
                        if (!engine.canAttachSharedFolder(folderPath)) continue
                        if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_OBJECT ||
                            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_MESH
                        ) {
                            if (!engine.canAddOutfit()) continue
                            sink.attachInventoryItem(item, effect.replaceExisting)
                        } else if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_CLOTHING ||
                            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_BODYPART
                        ) {
                            if (!engine.canAddOutfit()) continue
                            if (effect.replaceExisting && !engine.canRemoveOutfit()) continue
                            sink.attachInventoryItem(item, effect.replaceExisting)
                        }
                    }
                }
                is PcRlvaEffect.DetachSharedFolder -> {
                    val items = engine.collectSharedFolderItems(
                        inv = sink.inventorySnapshot(),
                        subPath = effect.subPath,
                        recursive = effect.recursive,
                    )
                    for ((folderPath, item) in items) {
                        if (!engine.canDetachSharedFolder(folderPath)) continue
                        if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_OBJECT ||
                            item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_MESH
                        ) {
                            if (!engine.canDetach()) continue
                            sink.detachInventoryItem(item)
                        } else if (item.effectiveAssetType == PcRlvaEngine.ASSET_TYPE_CLOTHING) {
                            if (!engine.canRemoveOutfit()) continue
                            sink.detachInventoryItem(item)
                        }
                    }
                }
            }
        }
    }

    override fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    override fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            runCatching { l() }
        }
    }

    override fun canSit(): Boolean = engine.canSit()
    override fun canUnsit(): Boolean = engine.canUnsit()
    override fun canTeleportLandmark(): Boolean = engine.canTeleportLandmark()
    override fun canTeleportLocation(): Boolean = engine.canTeleportLocation()
    override fun canAcceptTeleportLure(senderId: String?): Boolean = engine.canAcceptTeleportLure(senderId)
    override fun canSendChat(channel: Int): Boolean = engine.canSendChat(channel)
    override fun canReceiveChat(): Boolean = engine.canReceiveChat()
    override fun canSendIm(targetId: String?): Boolean = engine.canSendIm(targetId)
    override fun canReceiveIm(senderId: String?): Boolean = engine.canReceiveIm(senderId)
    override fun canFly(): Boolean = engine.canFly()
    override fun canOpenInventory(): Boolean = engine.canOpenInventory()
    override fun canOpenWorldMap(): Boolean = engine.canOpenWorldMap()
    override fun canShowMinimap(): Boolean = engine.canShowMinimap()
    override fun canShowNames(): Boolean = engine.canShowNames()
    override fun canShowLocation(): Boolean = engine.canShowLocation()
    override fun canSetEnvironment(): Boolean = engine.canSetEnvironment()
    override fun canDetach(attachPointName: String): Boolean = engine.canDetach(attachPointName)
    override fun canAddOutfit(layerName: String): Boolean = engine.canAddOutfit(layerName)
    override fun canRemoveOutfit(layerName: String): Boolean = engine.canRemoveOutfit(layerName)
    override fun maxCameraDistanceMeters(): Float? = engine.maxCameraDistanceMeters()
    override fun minCameraDistanceMeters(): Float? = engine.minCameraDistanceMeters()
    override fun maxTouchDistanceMeters(): Float? = engine.maxTouchDistanceMeters()
    override fun visionSphereState(): PcRlvaVisionSphereState = engine.visionSphereState()
    override fun renderSnapshot(): PcRlvaRenderSnapshot = engine.renderSnapshot()
    override fun activeRestrictions(): List<PcRlvaRestriction> = engine.activeRestrictions()
    override fun activeCount(): Int = engine.activeCount()
    override fun auditFlags(): List<String> = engine.auditFlags()
}
