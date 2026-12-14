package app.linkpoint.pc

import app.linkpoint.core.macro.EnforcementDecision
import app.linkpoint.core.macro.MacroEnforcement
import app.linkpoint.core.scene.CameraState
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Vision-sphere state aggregated from active `@setsphere` restrictions
 * (`winui/LinkpointWinUI/RlvaPolicy.h`, Android PR #114).
 */
data class PcRlvaVisionSphereState(
    val active: Boolean = false,
    val distMinMeters: Float = 0.0f,
    val distMaxMeters: Float = 10.0f,
    val valueMin: Float = 0.0f,
    val valueMax: Float = 1.0f,
    val tintRed: Float = 0.0f,
    val tintGreen: Float = 0.0f,
    val tintBlue: Float = 0.0f,
    val mode: Int = 0,
) {
    fun computeOverlayAlpha(cameraDistanceMeters: Float): Float {
        if (!active) return 0.0f
        val dMin = max(distMinMeters, 0.0f)
        val dMax = max(distMaxMeters, dMin + 0.01f)
        val t = ((cameraDistanceMeters - dMin) / (dMax - dMin)).coerceIn(0.0f, 1.0f)
        val vMin = valueMin.coerceIn(0.0f, 1.0f)
        val vMax = valueMax.coerceIn(0.0f, 1.0f)
        return (vMin + (vMax - vMin) * t).coerceIn(0.0f, 0.94f)
    }

    companion object {
        val INACTIVE = PcRlvaVisionSphereState()
    }
}

/** Radial overlay geometry for the non-hit-test vision-sphere layer. */
data class PcRlvaSphereOverlay(
    val centerAlpha: Float = 0.0f,
    val edgeAlpha: Float = 0.0f,
    val radiusPx: Float = 0.0f,
    val tintRed: Float = 0.0f,
    val tintGreen: Float = 0.0f,
    val tintBlue: Float = 0.0f,
)

enum class PcRlvaEffectKind {
    REPLY_ON_CHANNEL,
    FORCE_SIT,
    FORCE_UNSIT,
    FORCE_TELEPORT,
    FORCE_YAW,
    QUERY_SHARED_FOLDER,
    FIND_SHARED_FOLDER,
    ATTACH_SHARED_FOLDER,
    DETACH_SHARED_FOLDER,
}

data class PcRlvaEffect(
    val kind: PcRlvaEffectKind,
    val channel: Int = 0,
    val message: String = "",
    val targetId: String = "",
    val x: Float = 0.0f,
    val y: Float = 0.0f,
    val z: Float = 0.0f,
    val yawRadians: Float = 0.0f,
    val subPath: String = "",
    val includeWornState: Boolean = false,
    val criteria: String = "",
    val recursive: Boolean = false,
    val replaceExisting: Boolean = false,
)

data class PcRlvaRestriction(
    val objectId: String,
    val objectName: String,
    val behaviour: String,
    val option: String,
)

data class PcRlvaInventoryFolder(
    val id: String,
    val parentId: String,
    val name: String,
)

data class PcRlvaInventoryItem(
    val id: String,
    val name: String,
    val effectiveAssetType: Int = 0,
    val linkTargetId: String = "",
)

data class PcRlvaInventory(
    val rootId: String? = null,
    val folders: List<PcRlvaInventoryFolder> = emptyList(),
    val itemsByFolder: Map<String, List<PcRlvaInventoryItem>> = emptyMap(),
)

enum class PcRlvaCameraMode { ORBIT, MOUSELOOK, FOCUS }

/** Camera distance clamp matching `CameraDistanceClamp` in `RlvaPolicy.h`. */
class PcRlvaCameraClamp(
    var distance: Float = 7.5f,
    var mode: PcRlvaCameraMode = PcRlvaCameraMode.ORBIT,
    var minDistanceLimit: Float? = null,
    var maxDistanceLimit: Float? = null,
) {
    fun effectiveMaxDistance(): Float =
        maxDistanceLimit?.coerceIn(0.0f, PcRlvaEngine.CAMERA_MAX_DISTANCE) ?: PcRlvaEngine.CAMERA_MAX_DISTANCE

    fun effectiveMinDistance(): Float {
        val hi = effectiveMaxDistance()
        val lo = minDistanceLimit?.coerceIn(0.0f, PcRlvaEngine.CAMERA_MAX_DISTANCE) ?: PcRlvaEngine.CAMERA_MIN_DISTANCE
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

    /** Returns true when the mode changed (mouselook transitions). */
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
        val allowMouselook = minDistanceLimit == null || minDistanceLimit!! <= PcRlvaEngine.CAMERA_MIN_DISTANCE
        if (allowMouselook && distance <= PcRlvaEngine.CAMERA_MIN_DISTANCE + 0.05f &&
            deltaMeters < 0.0f && mode == PcRlvaCameraMode.ORBIT
        ) {
            mode = PcRlvaCameraMode.MOUSELOOK
            return true
        }
        return false
    }
}

/**
 * Bridge-local RLVa engine mirroring Android PR #114
 * (`winui/LinkpointWinUI/RlvaPolicy.h`, mirror cycle 456).
 *
 * Structured as a replaceable `Pc*` bridge adapter until `linkpoint-base`
 * lands its shared-core RLVa engine (U-67).
 */
class PcRlvaEngine(
    enabled: Boolean = false,
) {
    @Volatile
    var enabled: Boolean = enabled
        set(value) {
            if (field != value) {
                field = value
                notifyListeners()
            }
        }

    private val byObject = LinkedHashMap<String, MutableSet<String>>()
    private val objectNames = LinkedHashMap<String, String>()
    private val sphereParams = LinkedHashMap<String, PcRlvaVisionSphereState>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addChangeListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeChangeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyListeners() {
        for (l in listeners) l()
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
        if (objectName.trim().isNotEmpty()) objectNames[objectId] = objectName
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
                            set.removeIf { it.contains(option, ignoreCase = true) }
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
                    val ch = param.trim().toIntOrNull()
                    if (ch != null && ch > 0) {
                        val msg = when (behaviour) {
                            "version" -> RLV_VERSION_STRING
                            "versionnew" -> RLVA_VERSION_NEW_STRING
                            "versionnum" -> RLVA_VERSION_NUM
                            else -> {
                                val filter = option.lowercase(Locale.ROOT)
                                val keys = sortedSetOf<String>()
                                if (behaviour == "getstatus") {
                                    byObject[objectId]?.let { keys.addAll(it) }
                                } else {
                                    for (entry in byObject.values) keys.addAll(entry)
                                }
                                val joined = keys
                                    .filter { filter.isEmpty() || it.contains(filter) }
                                    .joinToString("/")
                                if (joined.isEmpty()) "/" else "/$joined"
                            }
                        }
                        effects += PcRlvaEffect(PcRlvaEffectKind.REPLY_ON_CHANNEL, channel = ch, message = msg)
                    }
                }
                "sit" -> {
                    if (force && option.isNotEmpty()) {
                        effects += PcRlvaEffect(PcRlvaEffectKind.FORCE_SIT, targetId = option)
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }
                "unsit" -> {
                    if (force) {
                        effects += PcRlvaEffect(PcRlvaEffectKind.FORCE_UNSIT)
                    } else {
                        applyRestriction(objectId, behaviour, option, param)
                    }
                }
                "tpto" -> {
                    if (force && option.isNotEmpty()) {
                        val parts = option.split('/').mapNotNull { it.trim().toFloatOrNull() }
                        if (parts.size >= 3) {
                            effects += PcRlvaEffect(
                                PcRlvaEffectKind.FORCE_TELEPORT,
                                x = parts[0],
                                y = parts[1],
                                z = parts[2],
                            )
                        }
                    }
                }
                "setrot" -> {
                    if (force && option.isNotEmpty()) {
                        option.trim().toFloatOrNull()?.let { yaw ->
                            effects += PcRlvaEffect(PcRlvaEffectKind.FORCE_YAW, yawRadians = yaw)
                        }
                    }
                }
                "getinv", "getinvworn" -> {
                    val ch = param.trim().toIntOrNull()
                    if (ch != null && ch > 0) {
                        effects += PcRlvaEffect(
                            PcRlvaEffectKind.QUERY_SHARED_FOLDER,
                            channel = ch,
                            subPath = option,
                            includeWornState = behaviour == "getinvworn",
                        )
                    }
                }
                "findfolder" -> {
                    val ch = param.trim().toIntOrNull()
                    if (ch != null && ch > 0) {
                        effects += PcRlvaEffect(
                            PcRlvaEffectKind.FIND_SHARED_FOLDER,
                            channel = ch,
                            criteria = option,
                        )
                    }
                }
                "attach", "attachover", "attachall", "attachallover" -> {
                    if (force) {
                        effects += PcRlvaEffect(
                            PcRlvaEffectKind.ATTACH_SHARED_FOLDER,
                            subPath = option,
                            recursive = behaviour == "attachall" || behaviour == "attachallover",
                            replaceExisting = behaviour == "attach" || behaviour == "attachall",
                        )
                    } else {
                        applyRestriction(objectId, "attach", option, param)
                    }
                }
                "detach", "detachall" -> {
                    if (force) {
                        effects += PcRlvaEffect(
                            PcRlvaEffectKind.DETACH_SHARED_FOLDER,
                            subPath = option,
                            recursive = behaviour == "detachall",
                        )
                    } else {
                        applyRestriction(objectId, "detach", option, param)
                    }
                }
                "setsphere" -> handleSetSphere(objectId, option, param)
                "setsphere_distmin", "setsphere_distmax",
                "setsphere_valuemin", "setsphere_valuemax",
                "setsphere_tint", "setsphere_mode" -> handleSetSphereParam(objectId, behaviour, option, param)
                else -> applyRestriction(objectId, behaviour, option, param)
            }
        }
        notifyListeners()
        return effects
    }

    @Synchronized
    fun releaseObject(objectId: String) {
        byObject.remove(objectId)
        objectNames.remove(objectId)
        sphereParams.remove(objectId)
        notifyListeners()
    }

    @Synchronized
    fun clearAll() {
        byObject.clear()
        objectNames.clear()
        sphereParams.clear()
        notifyListeners()
    }

    @Synchronized
    fun isRestricted(behaviour: String, option: String = ""): Boolean {
        if (!enabled) return false
        val b = behaviour.lowercase(Locale.ROOT)
        val norm = normalizeOption(option)
        val exact = if (norm.isEmpty()) b else "$b:$norm"
        for (keys in byObject.values) {
            if (b in keys || exact in keys) return true
        }
        return false
    }

    @Synchronized
    fun hasException(behaviour: String, option: String): Boolean {
        if (!enabled) return false
        val norm = normalizeOption(option)
        if (norm.isEmpty()) return false
        val exact = "${behaviour.lowercase(Locale.ROOT)}:$norm"
        for (keys in byObject.values) {
            if (exact in keys) return true
        }
        return false
    }

    fun canSit(): Boolean = !isRestricted("sit")
    fun canUnsit(): Boolean = !isRestricted("unsit")
    fun canTeleportLandmark(): Boolean = !isRestricted("tplm")
    fun canTeleportLocation(): Boolean = !isRestricted("tploc")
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

    fun isFolderLocked(folderPath: String): Boolean =
        !canAttachSharedFolder(folderPath) || !canDetachSharedFolder(folderPath)

    @Synchronized
    fun maxCameraDistanceMeters(): Float? = cameraLimit(listOf("camdistmax:", "camzoommax:"), takeMin = true)

    @Synchronized
    fun minCameraDistanceMeters(): Float? = cameraLimit(listOf("camdistmin:", "camzoommin:"), takeMin = false)

    @Synchronized
    fun maxTouchDistanceMeters(): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (keys in byObject.values) {
            for (k in keys) {
                if (k == "fartouch") {
                    limit = limit?.let { min(it, BARE_FARTOUCH_METERS) } ?: BARE_FARTOUCH_METERS
                } else if (k.startsWith("fartouch:")) {
                    val d = k.substring(9).trim().toFloatOrNull()
                    if (d != null && d >= 0.0f) {
                        limit = limit?.let { min(it, d) } ?: d
                    }
                }
            }
        }
        return limit
    }

    @Synchronized
    fun visionSphereState(): PcRlvaVisionSphereState {
        if (!enabled || !isRestricted("setsphere")) return PcRlvaVisionSphereState.INACTIVE
        val configs = ArrayList<PcRlvaVisionSphereState>()
        for ((objId, keys) in byObject) {
            if ("setsphere" !in keys) continue
            configs += sphereParams[objId] ?: PcRlvaVisionSphereState(active = true)
        }
        if (configs.isEmpty()) return PcRlvaVisionSphereState(active = true)
        var out = configs.first().copy(active = true)
        for (i in 1 until configs.size) {
            val c = configs[i]
            out = out.copy(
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

    // ---- #RLV shared-folder tree ----------------------------------------

    fun findSharedRootFolder(inv: PcRlvaInventory): PcRlvaInventoryFolder? {
        val rootId = inv.rootId ?: return null
        return inv.folders.firstOrNull {
            it.parentId == rootId && it.name.equals(SHARED_ROOT_NAME, ignoreCase = true)
        }
    }

    fun resolveSharedFolder(inv: PcRlvaInventory, subPath: String): PcRlvaInventoryFolder? {
        val root = findSharedRootFolder(inv) ?: return null
        val segments = subPath.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        if (segments.isEmpty()) return root
        var current = root
        for (seg in segments) {
            if (seg.startsWith('.')) return null
            val next = inv.folders.firstOrNull {
                it.parentId == current.id && !it.name.startsWith('.') && it.name.equals(seg, ignoreCase = true)
            } ?: return null
            current = next
        }
        return current
    }

    fun visibleSharedSubfolders(inv: PcRlvaInventory, folderId: String): List<PcRlvaInventoryFolder> =
        inv.folders
            .filter { it.parentId == folderId && it.name.trim().isNotEmpty() && !it.name.startsWith('.') }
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
        val sb = StringBuilder()
        sb.append('|').append(computeFolderWornMask(inv, target.id, wornItemIds))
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
            val (folder, path) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            val lowerPath = path.lowercase(Locale.ROOT)
            if (keywords.all { it in lowerPath }) return path
            for (c in visibleSharedSubfolders(inv, folder.id)) {
                queue.addLast(c to "$path/${c.name}")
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
            val (folder, relPath) = queue.removeFirst()
            if (!visited.add(folder.id)) continue
            for (item in wearableOrAttachableItems(inv, folder.id)) {
                out += relPath to item
            }
            if (recursive) {
                for (c in visibleSharedSubfolders(inv, folder.id)) {
                    val next = if (relPath.isEmpty()) c.name.lowercase(Locale.ROOT) else "$relPath/${c.name.lowercase(Locale.ROOT)}"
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
        for ((objId, keys) in byObject) {
            val name = objectNames[objId] ?: objId.take(8)
            for (k in keys) {
                val colon = k.indexOf(':')
                val behaviour = if (colon < 0) k else k.substring(0, colon)
                val option = if (colon < 0) "" else k.substring(colon + 1)
                out += PcRlvaRestriction(objId, name, behaviour, option)
            }
        }
        return out
    }

    @Synchronized
    fun activeCount(): Int {
        if (!enabled) return 0
        return byObject.values.sumOf { it.size }
    }

    /** Clamp a [distance] to active `camdistmin`/`camdistmax` bounds (or [defaultMin]..[defaultMax]). */
    fun clampCameraDistance(
        distance: Float,
        defaultMin: Float = CAMERA_MIN_DISTANCE,
        defaultMax: Float = CAMERA_MAX_DISTANCE,
    ): Float {
        if (!enabled) return distance.coerceIn(defaultMin, defaultMax)
        val maxLimit = maxCameraDistanceMeters()
        val minLimit = minCameraDistanceMeters()
        val hi = maxLimit?.coerceIn(0.0f, defaultMax) ?: defaultMax
        val lo = min(minLimit?.coerceIn(0.0f, defaultMax) ?: defaultMin, hi)
        return distance.coerceIn(lo, hi)
    }

    /** Clamp a [CameraState]'s eye-to-focus distance to active RLVa camera bounds. */
    fun clampCameraState(state: CameraState): CameraState {
        if (!enabled) return state
        val maxLimit = maxCameraDistanceMeters()
        val minLimit = minCameraDistanceMeters()
        if (maxLimit == null && minLimit == null) return state
        val offset = state.position - state.focus
        val dist = offset.length()
        val clamped = clampCameraDistance(dist, defaultMin = 0.0f, defaultMax = 500.0f)
        if (kotlin.math.abs(clamped - dist) < 1e-4f) return state
        if (dist < 1e-6f) return state
        val scale = clamped / dist
        return state.copy(position = state.focus + offset * scale)
    }

    /** Live [MacroEnforcement] camera gate for Director (replaces the allow-all stub). */
    fun directorCameraGate(): MacroEnforcement = object : MacroEnforcement {
        override fun check(action: String): EnforcementDecision {
            if (!enabled) return EnforcementDecision.Allow
            if (action.startsWith("director-")) {
                val maxCam = maxCameraDistanceMeters()
                if (maxCam != null && maxCam <= 0.05f) {
                    return EnforcementDecision.Deny("RLVa restricts camera movement (camdistmax=${formatMeters(maxCam)} m)")
                }
            }
            return EnforcementDecision.Allow
        }
    }

    private fun applyRestriction(objectId: String, behaviour: String, option: String, param: String) {
        val norm = normalizeOption(option)
        val key = if (norm.isEmpty()) behaviour else "$behaviour:$norm"
        when (param.lowercase(Locale.ROOT)) {
            "n", "add" -> byObject.getOrPut(objectId) { linkedSetOf() }.add(key)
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
                    val parts = option.split('/').mapNotNull { it.trim().toFloatOrNull() }
                    if (parts.size >= 2) {
                        val dMin = max(parts[0], 0.0f)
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
                    set.removeIf { it == "setsphere" || it.startsWith("setsphere:") }
                    if (set.isEmpty()) byObject.remove(objectId)
                }
                sphereParams.remove(objectId)
            }
        }
    }

    private fun handleSetSphereParam(objectId: String, behaviour: String, option: String, param: String) {
        val p = param.lowercase(Locale.ROOT)
        if (p != "force" && p != "n" && p != "add") return
        var cur = sphereParams[objectId] ?: PcRlvaVisionSphereState(active = true)
        when (behaviour) {
            "setsphere_distmin" -> option.trim().toFloatOrNull()?.let { cur = cur.copy(distMinMeters = max(it, 0.0f)) }
            "setsphere_distmax" -> option.trim().toFloatOrNull()?.let { cur = cur.copy(distMaxMeters = max(it, 0.0f)) }
            "setsphere_valuemin" -> option.trim().toFloatOrNull()?.let { cur = cur.copy(valueMin = it.coerceIn(0.0f, 1.0f)) }
            "setsphere_valuemax" -> option.trim().toFloatOrNull()?.let { cur = cur.copy(valueMax = it.coerceIn(0.0f, 1.0f)) }
            "setsphere_mode" -> option.trim().toIntOrNull()?.let { cur = cur.copy(mode = it.coerceIn(0, 2)) }
            "setsphere_tint" -> {
                val rgb = option.split('/').mapNotNull { it.trim().toFloatOrNull() }
                if (rgb.size >= 3) {
                    cur = cur.copy(
                        tintRed = rgb[0].coerceIn(0.0f, 1.0f),
                        tintGreen = rgb[1].coerceIn(0.0f, 1.0f),
                        tintBlue = rgb[2].coerceIn(0.0f, 1.0f),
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
        return byObject.values.any { exact in it }
    }

    private fun cameraLimit(prefixes: List<String>, takeMin: Boolean): Float? {
        if (!enabled) return null
        var limit: Float? = null
        for (keys in byObject.values) {
            for (k in keys) {
                for (prefix in prefixes) {
                    if (!k.startsWith(prefix)) continue
                    val d = k.substring(prefix.length).trim().toFloatOrNull()
                    if (d != null && d >= 0.0f) {
                        limit = limit?.let { if (takeMin) min(it, d) else max(it, d) } ?: d
                    }
                }
            }
        }
        return limit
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
            out += wearableOrAttachableItems(inv, folder.id)
            for (c in visibleSharedSubfolders(inv, folder.id)) queue.addLast(c)
        }
        return out
    }

    companion object {
        const val SHARED_ROOT_NAME = "#RLV"
        const val RLV_VERSION_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2)"
        const val RLVA_VERSION_NEW_STRING = "RestrainedLove viewer v2.9.28 (Linkpoint RLVa 2.4.2.0)"
        const val RLVA_VERSION_NUM = "2092800"
        const val CAMERA_MIN_DISTANCE = 1.2f
        const val CAMERA_MAX_DISTANCE = 64.0f
        const val BARE_FARTOUCH_METERS = 1.5f
        const val TOUCH_EPSILON_METERS = 1e-3f

        const val ENV_RESTRICTED_NOTICE = "Environment changes are restricted by RLVa"
        const val LURE_RESTRICTED_NOTICE = "Teleport lures are restricted by RLVa"
        const val TELEPORT_HOME_RESTRICTED_NOTICE = "Teleporting home is restricted by RLVa"
        const val INVENTORY_LOCKED_TITLE = "Inventory Locked by RLVa"
        const val INVENTORY_LOCKED_MESSAGE =
            "An active attachment restriction (@showinv=n) is currently blocking Inventory access."
        const val WORLD_MAP_LOCKED_TITLE = "World Map Locked by RLVa"
        const val WORLD_MAP_LOCKED_MESSAGE =
            "An active attachment restriction (@showworldmap=n) is currently blocking World Map access."

        fun normalizeOption(option: String): String =
            option.trim().trim('/').lowercase(Locale.ROOT)

        fun folderPathPrefixes(folderPath: String): List<String> {
            val out = ArrayList<String>()
            var acc = ""
            for (seg in normalizeOption(folderPath).split('/')) {
                if (seg.isEmpty()) continue
                acc = if (acc.isEmpty()) seg else "$acc/$seg"
                out += acc
            }
            return out
        }

        fun formatSharedFolderReply(
            subFolderNames: List<String>,
            includeWornState: Boolean,
        ): String {
            val clean = subFolderNames
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith('.') }
                .sorted()
            if (!includeWornState) return clean.joinToString(",")
            val sb = StringBuilder("|00")
            for (n in clean) sb.append(',').append(n).append("|00")
            return sb.toString()
        }

        fun sphereOverlay(
            state: PcRlvaVisionSphereState,
            cameraDistanceMeters: Float,
            widthPx: Float,
            heightPx: Float,
        ): PcRlvaSphereOverlay {
            val alpha = state.computeOverlayAlpha(cameraDistanceMeters)
            return PcRlvaSphereOverlay(
                centerAlpha = (alpha * 0.45f).coerceIn(0.0f, 0.85f),
                edgeAlpha = max(alpha, 0.25f).coerceIn(0.0f, 0.94f),
                radiusPx = max(max(widthPx, heightPx) * 0.75f, 1.0f),
                tintRed = state.tintRed.coerceIn(0.0f, 1.0f),
                tintGreen = state.tintGreen.coerceIn(0.0f, 1.0f),
                tintBlue = state.tintBlue.coerceIn(0.0f, 1.0f),
            )
        }

        fun isHudPoint(point: Int): Boolean = point in 31..38

        fun touchBlockedByFartouch(
            maxTouchMeters: Float?,
            distanceMeters: Float,
            hudOrSelfAttached: Boolean,
            positionsKnown: Boolean,
        ): Boolean {
            if (maxTouchMeters == null || hudOrSelfAttached || !positionsKnown) return false
            return distanceMeters > maxTouchMeters + TOUCH_EPSILON_METERS
        }

        private fun formatMeters(meters: Float): String = String.format(Locale.US, "%.1f", meters)

        fun tooFarToTouchNotice(limitMeters: Float): String =
            "Too far to touch (RLVa limit: ${formatMeters(limitMeters)} m)"

        fun objectTooFarNotice(limitMeters: Float): String =
            "Object is too far to touch (RLVa limit: ${formatMeters(limitMeters)} m)"

        fun displayResidentName(hideNames: Boolean, name: String): String {
            if (hideNames) return "A resident"
            return if (name.trim().isEmpty()) "\u2014" else name
        }

        fun locationTitle(hideLocation: Boolean, regionName: String): String =
            if (hideLocation) "Location hidden (RLVa)" else regionName

        fun locationCoords(hideLocation: Boolean, x: Int, y: Int, z: Int): String =
            if (hideLocation) "(\u2014, \u2014, \u2014)" else "($x, $y, $z)"

        fun attachmentPointForSharedAttach(replaceExisting: Boolean): Int =
            if (replaceExisting) 0 else 0x80

        fun auditFlags(engine: PcRlvaEngine): List<String> {
            val flags = ArrayList<String>()
            if (!engine.canFly()) flags += "Fly locked"
            if (!engine.canOpenInventory()) flags += "Inventory locked"
            if (!engine.canOpenWorldMap()) flags += "World Map locked"
            if (!engine.canShowMinimap()) flags += "Mini-Map hidden"
            if (!engine.canShowNames()) flags += "Names hidden"
            if (!engine.canShowLocation()) flags += "Location hidden"
            if (!engine.canAcceptTeleportLure()) flags += "TP lures blocked"
            if (!engine.canSetEnvironment()) flags += "Env locked"
            engine.maxTouchDistanceMeters()?.let { flags += "Touch \u2264 ${formatMeters(it)}m" }
            engine.minCameraDistanceMeters()?.let { flags += "Cam \u2265 ${formatMeters(it)}m" }
            engine.maxCameraDistanceMeters()?.let { flags += "Cam \u2264 ${formatMeters(it)}m" }
            if (engine.visionSphereState().active) flags += "Vision sphere"
            return flags
        }

        private fun wearableOrAttachableItems(
            inv: PcRlvaInventory,
            folderId: String,
        ): List<PcRlvaInventoryItem> =
            inv.itemsByFolder[folderId].orEmpty().filter {
                val t = it.effectiveAssetType
                t == 5 || t == 13 || t == 6 || t == 49
            }

        private fun wornStateDigit(
            items: List<PcRlvaInventoryItem>,
            wornItemIds: Set<String>,
        ): Int {
            if (items.isEmpty()) return 0
            val worn = items.count { it.id in wornItemIds || (it.linkTargetId.isNotEmpty() && it.linkTargetId in wornItemIds) }
            return when {
                worn == 0 -> 1
                worn == items.size -> 3
                else -> 2
            }
        }
    }
}
