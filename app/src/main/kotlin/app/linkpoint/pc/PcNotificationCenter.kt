package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.PendingOffer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent Notification Center, wire/EventQueue decoders (`AlertMessage` 134,
 * `AgentAlertMessage` 135, `LoadURL` 194), `LoadURL` validation, `GOTO_URL`
 * payload extraction, 19-bit script permission decoding, Do Not Disturb rules,
 * and 200-item per-agent atomic persistence.
 *
 * Mirrors `winui/LinkpointWinUI/NotificationCenterPolicy.h:L27-L92` and Android
 * `NotificationCenterUi.kt` in Swing-free Kotlin so both `Main.kt` and headless
 * `SelfTest.kt` execute the exact same policy contract.
 */
object PcNotificationPolicy {
    const val WIRE_ALERT_MESSAGE: Int = 134
    const val WIRE_AGENT_ALERT_MESSAGE: Int = 135
    const val WIRE_LOAD_URL: Int = 194
    const val IM_MESSAGE_BOX: Int = 1
    const val IM_GOTO_URL: Int = 28
    const val IM_FROM_TASK_AS_ALERT: Int = 31

    const val MAX_HISTORY: Int = 200
    const val BADGE_CAP: Int = 99

    const val PERM_DEBIT: Int = 0x0002
    const val PERM_PRIVILEGED_DEBIT: Int = 0x80000
    const val CAUTION_PERMISSIONS: Int = PERM_DEBIT or PERM_PRIVILEGED_DEBIT

    private val PERMISSION_TABLE: List<Pair<Int, String>> = listOf(
        0x0002 to "Debit L$",
        0x0004 to "Take Controls",
        0x0008 to "Remap Controls",
        0x0010 to "Animate Avatar",
        0x0020 to "Attach to Avatar",
        0x0040 to "Release Ownership",
        0x0080 to "Change Links",
        0x0100 to "Change Joints",
        0x0200 to "Change Permissions",
        0x0400 to "Track Camera",
        0x0800 to "Control Camera",
        0x1000 to "Teleport",
        0x2000 to "Experience",
        0x4000 to "Manage Estate",
        0x8000 to "Override Animations",
        0x10000 to "Return Objects",
        0x20000 to "Force Sit Avatar",
        0x40000 to "Change Environment",
        0x80000 to "Transfer L$ (Elevated)",
    )

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    fun storeKey(agentId: String): String = "notifications_${agentId.trim()}"

    fun unreadCount(items: List<PcNotificationRecord>): Int =
        items.count { it.status == PcNotificationStatus.UNREAD }

    fun badgeLabel(unread: Int): String? = when {
        unread <= 0 -> null
        unread > BADGE_CAP -> "99+"
        else -> unread.toString()
    }

    fun capped(items: List<PcNotificationRecord>): List<PcNotificationRecord> =
        if (items.size > MAX_HISTORY) items.take(MAX_HISTORY) else items

    fun filtered(
        items: List<PcNotificationRecord>,
        tab: PcNotificationFilterTab,
    ): List<PcNotificationRecord> = when (tab) {
        PcNotificationFilterTab.ALL -> items
        PcNotificationFilterTab.ACTIONABLE -> items.filter { it.category == PcNotificationCategory.ACTIONABLE }
        PcNotificationFilterTab.LINKS -> items.filter { it.category == PcNotificationCategory.LINKS }
        PcNotificationFilterTab.ALERTS -> items.filter { it.category == PcNotificationCategory.ALERTS }
    }

    fun addNotification(
        items: List<PcNotificationRecord>,
        record: PcNotificationRecord,
    ): List<PcNotificationRecord> {
        val out = ArrayList<PcNotificationRecord>(minOf(items.size + 1, MAX_HISTORY))
        out.add(record)
        for (existing in items) {
            if (existing.id != record.id) {
                out.add(existing)
                if (out.size >= MAX_HISTORY) break
            }
        }
        return out
    }

    fun markRead(items: List<PcNotificationRecord>, id: String): List<PcNotificationRecord> =
        capped(items.map { if (it.id == id && it.status == PcNotificationStatus.UNREAD) it.copy(status = PcNotificationStatus.READ) else it })

    fun markAllRead(items: List<PcNotificationRecord>): List<PcNotificationRecord> =
        capped(items.map { if (it.status == PcNotificationStatus.UNREAD) it.copy(status = PcNotificationStatus.READ) else it })

    fun dismiss(items: List<PcNotificationRecord>, id: String): List<PcNotificationRecord> =
        capped(items.map {
            if (it.id == id && it.isActive) {
                it.copy(
                    status = PcNotificationStatus.DISMISSED,
                    resolutionSummary = it.resolutionSummary ?: "Dismissed",
                )
            } else {
                it
            }
        })

    fun markWebLinkOpened(items: List<PcNotificationRecord>, id: String): List<PcNotificationRecord> =
        capped(items.map {
            if (it.id == id) {
                it.copy(
                    status = PcNotificationStatus.RESOLVED,
                    resolutionSummary = "Opened",
                )
            } else {
                it
            }
        })

    fun clearRead(items: List<PcNotificationRecord>): List<PcNotificationRecord> =
        capped(items.filter { it.status == PcNotificationStatus.UNREAD })

    fun resolveByReference(
        items: List<PcNotificationRecord>,
        referenceId: String,
        status: PcNotificationStatus,
        summary: String,
    ): List<PcNotificationRecord> =
        capped(items.map {
            if (it.referenceId == referenceId && it.isActive) {
                it.copy(status = status, resolutionSummary = summary)
            } else {
                it
            }
        })

    fun restore(snapshot: PcNotificationSnapshot?): PcNotificationRestoreResult {
        if (snapshot == null) {
            return PcNotificationRestoreResult(emptyList(), doNotDisturb = false, changed = false)
        }
        var changed = snapshot.items.size > MAX_HISTORY
        val restored = capped(snapshot.items).map { record ->
            if (record.sessionBound && record.isActive) {
                changed = true
                record.copy(
                    status = PcNotificationStatus.EXPIRED,
                    resolutionSummary = record.resolutionSummary ?: "Expired (previous session)",
                )
            } else {
                record
            }
        }
        return PcNotificationRestoreResult(
            items = restored,
            doNotDisturb = snapshot.doNotDisturb,
            changed = changed,
        )
    }

    fun expireOnLogout(items: List<PcNotificationRecord>): List<PcNotificationRecord> =
        capped(items.map { record ->
            if (record.sessionBound && record.isActive) {
                record.copy(
                    status = PcNotificationStatus.EXPIRED,
                    resolutionSummary = record.resolutionSummary ?: "Expired (logged out)",
                )
            } else {
                record
            }
        })

    fun encodeSnapshot(snapshot: PcNotificationSnapshot): String =
        json.encodeToString(snapshot.copy(items = capped(snapshot.items)))

    fun decodeSnapshot(raw: String?): PcNotificationSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val parsed = json.decodeFromString<PcNotificationSnapshot>(raw)
            parsed.copy(items = capped(parsed.items))
        }.getOrNull()
    }

    fun scriptPermissionRefId(taskId: String, itemId: String, questions: Int): String =
        "perm:$taskId:$itemId:$questions"

    fun scriptDialogRefId(objectId: String, channel: Int, receivedAt: Long): String =
        "dlg:$objectId:$channel:$receivedAt"

    fun offerIsSessionBound(isLure: Boolean, isTeleportRequest: Boolean): Boolean =
        isLure || isTeleportRequest

    fun requiresCaution(questions: Int): Boolean = (questions and CAUTION_PERMISSIONS) != 0

    fun isDebitRequest(questions: Int): Boolean = (questions and PERM_DEBIT) != 0

    fun permissionLabels(questions: Int): List<String> {
        val out = mutableListOf<String>()
        for ((bit, label) in PERMISSION_TABLE) {
            if ((questions and bit) != 0) out.add(label)
        }
        if (out.isEmpty()) {
            out.add("Script Permission (0x${questions.toString(16)})")
        }
        return out
    }

    fun permissionTitle(questions: Int): String = when {
        isDebitRequest(questions) -> "L$ Debit Permission Warning"
        requiresCaution(questions) -> "Elevated Script Permission Warning"
        else -> "Script Permission Request"
    }

    fun permissionBody(questions: Int): String = when {
        isDebitRequest(questions) ->
            "Granting Debit L$ lets this script take L$ from your account. Deny unless you trust the owner."
        requiresCaution(questions) ->
            "This script requests elevated permissions (${permissionLabels(questions).joinToString(", ")}). Deny unless you trust the owner."
        else ->
            "Requests: ${permissionLabels(questions).joinToString(", ")}"
    }

    fun permissionAuditLine(
        grant: Boolean,
        questions: Int,
        objectName: String,
        objectOwner: String,
    ): String {
        val prefix = if (requiresCaution(questions)) "[Script Security Audit] " else "[Script Permissions] "
        val verb = if (grant) "Granted " else "Denied "
        val obj = objectName.ifBlank { "Scripted Object" }
        val owner = objectOwner.ifBlank { "Unknown" }
        return "$prefix$verb${permissionLabels(questions).joinToString(", ")} for $obj (Owner: $owner)"
    }

    fun permissionSurface(pendingQuestions: List<Int>, doNotDisturb: Boolean): PcPermissionSurface {
        if (pendingQuestions.any { requiresCaution(it) }) return PcPermissionSurface.CAUTION_MODAL
        if (doNotDisturb || pendingQuestions.isEmpty()) return PcPermissionSurface.NONE
        return PcPermissionSurface.BANNER
    }

    fun offersBannerShown(doNotDisturb: Boolean): Boolean = !doNotDisturb

    fun scriptDialogCardShown(doNotDisturb: Boolean): Boolean = !doNotDisturb

    fun alertTitle(senderIsObject: Boolean): String =
        if (senderIsObject) "Object Alert" else "Simulator Alert"

    fun alertSystemLine(message: String, senderIsObject: Boolean, senderName: String): String? {
        val clean = message.trim()
        if (clean.isEmpty()) return null
        val sub = senderName.trim()
        val title = alertTitle(senderIsObject)
        return if (sub.isNotEmpty()) "[$title \u00B7 $sub] $clean" else "[$title] $clean"
    }

    fun validateLoadUrl(raw: String?): PcLoadUrlValidation {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return PcLoadUrlValidation.Invalid("Empty URL")
        for (ch in trimmed) {
            val code = ch.code
            if (code <= 0x20 || code == 0x7F || Character.isISOControl(ch) || ch.isWhitespace()) {
                return PcLoadUrlValidation.Invalid("URL contains invalid whitespace or control characters")
            }
        }
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return PcLoadUrlValidation.Invalid("Missing URL scheme")
        val scheme = trimmed.substring(0, colon).lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") {
            return PcLoadUrlValidation.Invalid("Unsupported scheme '$scheme' (only https and http are allowed)")
        }
        val rest = trimmed.substring(colon + 1)
        var host = ""
        if (rest.startsWith("//")) {
            var authority = rest.substring(2)
            val cut = authority.indexOfAny(charArrayOf('/', '?', '#'))
            if (cut >= 0) authority = authority.substring(0, cut)
            val at = authority.lastIndexOf('@')
            if (at >= 0) authority = authority.substring(at + 1)
            host = if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close > 1) authority.substring(1, close) else ""
            } else {
                val portSep = authority.indexOf(':')
                if (portSep >= 0) authority.substring(0, portSep) else authority
            }
        }
        if (host.isBlank()) {
            return PcLoadUrlValidation.Invalid("URL must include a destination host")
        }
        return PcLoadUrlValidation.Valid(url = trimmed, scheme = scheme, host = host)
    }

    fun isLoadUrlSuppressedByMute(
        objectMuted: Boolean,
        ownerIsGroup: Boolean,
        ownerIsNull: Boolean,
        ownerMuted: Boolean,
    ): Boolean = objectMuted || (!ownerIsGroup && !ownerIsNull && ownerMuted)

    fun parseGotoUrlPayload(message: String, binaryBucket: ByteArray): Pair<String, String> {
        var end = binaryBucket.size
        while (end > 0 && binaryBucket[end - 1] == 0.toByte()) end--
        val bucketStr = binaryBucket.decodeToString(0, end).trim()
        if (bucketStr.isNotEmpty()) {
            return message.trim() to bucketStr
        }
        val lower = message.lowercase(Locale.US)
        val httpsPos = lower.indexOf("https://")
        val httpPos = lower.indexOf("http://")
        val pos = when {
            httpsPos >= 0 && httpPos >= 0 -> minOf(httpsPos, httpPos)
            httpsPos >= 0 -> httpsPos
            httpPos >= 0 -> httpPos
            else -> -1
        }
        if (pos < 0) return message.trim() to ""
        var urlEnd = pos + if (lower.startsWith("https://", pos)) 8 else 7
        while (urlEnd < message.length && !message[urlEnd].isWhitespace()) {
            urlEnd++
        }
        var url = message.substring(pos, urlEnd)
        while (url.isNotEmpty() && url.last() in charArrayOf('.', ',', ';', ')')) {
            url = url.dropLast(1)
        }
        val prompt = (message.substring(0, pos) + message.substring(urlEnd)).trim()
        return prompt to url
    }

    // ---- Wire & EventQueue decoders (Requirement 2) -------------------------

    /** Decode `AlertMessage` (Low 134): Message str1, optional AlertInfo count u8 + (Key str1, Value str1). */
    fun decodeAlertMessage(payload: ByteArray): PcDecodedAlertMessage {
        val reader = WireByteReader(payload)
        val message = reader.str1()
        val info = LinkedHashMap<String, String>()
        if (reader.remaining() > 0) {
            val count = reader.u8()
            var remaining = count
            while (remaining-- > 0 && reader.remaining() > 0) {
                val key = reader.str1()
                val value = if (reader.remaining() > 0) reader.str1() else ""
                if (key.isNotEmpty()) info[key] = value
            }
        }
        return PcDecodedAlertMessage(message = message, alertInfo = info)
    }

    /** Decode `AgentAlertMessage` (Low 135): AgentID uuid, Modal bool, Message str1. */
    fun decodeAgentAlertMessage(payload: ByteArray): PcDecodedAgentAlertMessage? {
        if (payload.size < 18) return null
        val reader = WireByteReader(payload)
        val agentId = reader.uuid()
        val modal = reader.bool()
        val message = reader.str1()
        return PcDecodedAgentAlertMessage(agentId = agentId, modal = modal, message = message)
    }

    /** Decode `LoadURL` (Low 194): ObjectName str1, ObjectID uuid, OwnerID uuid, OwnerIsGroup bool, Message str1, URL str1. */
    fun decodeLoadUrlPacket(payload: ByteArray): PcDecodedLoadUrl? {
        val reader = WireByteReader(payload)
        if (reader.remaining() < 1) return null
        val objectName = reader.str1()
        if (reader.remaining() < 33) return null
        val objectId = reader.uuid()
        val ownerId = reader.uuid()
        val ownerIsGroup = reader.bool()
        val message = reader.str1()
        val url = reader.str1()
        return PcDecodedLoadUrl(
            objectName = objectName,
            objectId = objectId,
            ownerId = ownerId,
            ownerIsGroup = ownerIsGroup,
            message = message,
            url = url,
        )
    }

    /** Decode EventQueue `"AlertMessage"` or `"AgentAlertMessage"`. Blank alert text is dropped (returns null). */
    fun decodeEventQueueAlert(eventName: String, body: Map<String, Any?>): PcDecodedEventQueueAlert? {
        if (eventName != "AlertMessage" && eventName != "AgentAlertMessage") return null
        val alertData = body["AlertData"]
        val map: Map<*, *> = when (alertData) {
            is List<*> -> alertData.firstOrNull() as? Map<*, *> ?: body
            is Map<*, *> -> alertData
            else -> body
        }
        val message = (map["Message"] ?: map["message"])?.toString()?.trim().orEmpty()
        if (message.isEmpty()) return null
        val rawModal = map["Modal"] ?: map["modal"]
        val modal = when (rawModal) {
            is Boolean -> rawModal
            is Number -> rawModal.toDouble() != 0.0
            is String -> rawModal.equals("true", ignoreCase = true) || (rawModal.toIntOrNull() ?: 0) != 0
            else -> false
        }
        return PcDecodedEventQueueAlert(
            eventName = eventName,
            message = message,
            modal = modal,
        )
    }

    /** Decode EventQueue `"LoadURL"` (`Data[0]` / `Data` / body; unparseable UUID -> `Uuid.ZERO`). */
    fun decodeEventQueueLoadUrl(body: Map<String, Any?>): PcDecodedLoadUrl? {
        val dataNode = body["Data"]
        val map: Map<*, *> = when (dataNode) {
            is List<*> -> dataNode.firstOrNull() as? Map<*, *> ?: body
            is Map<*, *> -> dataNode
            else -> body
        }
        val url = (map["URL"] ?: map["url"])?.toString().orEmpty()
        val message = (map["Message"] ?: map["message"])?.toString().orEmpty()
        if (url.isBlank() && message.isBlank()) return null
        val objectName = (map["ObjectName"] ?: map["object_name"])?.toString().orEmpty()
        val objectId = parseUuidOrZero(map["ObjectID"] ?: map["object_id"])
        val ownerId = parseUuidOrZero(map["OwnerID"] ?: map["owner_id"])
        val rawGroup = map["OwnerIsGroup"] ?: map["owner_is_group"]
        val ownerIsGroup = when (rawGroup) {
            is Boolean -> rawGroup
            is Number -> rawGroup.toInt() != 0
            is String -> rawGroup.equals("true", ignoreCase = true) || rawGroup == "1"
            else -> false
        }
        return PcDecodedLoadUrl(
            objectName = objectName,
            objectId = objectId,
            ownerId = ownerId,
            ownerIsGroup = ownerIsGroup,
            message = message,
            url = url,
        )
    }

    private fun parseUuidOrZero(raw: Any?): Uuid {
        if (raw is Uuid) return raw
        val s = raw?.toString()?.trim().orEmpty()
        if (s.isEmpty()) return Uuid.ZERO
        return runCatching { Uuid.parse(s) }.getOrNull() ?: Uuid.ZERO
    }

    private class WireByteReader(private val bytes: ByteArray) {
        private var pos = 0

        fun remaining(): Int = (bytes.size - pos).coerceAtLeast(0)

        fun u8(): Int {
            if (pos >= bytes.size) return 0
            return bytes[pos++].toInt() and 0xFF
        }

        fun bool(): Boolean = u8() != 0

        fun str1(): String {
            if (remaining() <= 0) return ""
            val len = u8().coerceAtMost(remaining())
            if (len <= 0) return ""
            val end = if (bytes[pos + len - 1] == 0.toByte()) len - 1 else len
            val out = bytes.decodeToString(pos, pos + end)
            pos += len
            return out
        }

        fun uuid(): Uuid {
            if (remaining() < 16) return Uuid.ZERO
            val buf = ByteBuffer.wrap(bytes, pos, 16).order(ByteOrder.BIG_ENDIAN)
            val msb = buf.long
            val lsb = buf.long
            pos += 16
            return Uuid(msb, lsb)
        }
    }
}

@Serializable
enum class PcNotificationCategory {
    ACTIONABLE,
    LINKS,
    ALERTS,
}

@Serializable
enum class PcNotificationKind {
    SCRIPT_PERMISSION,
    WEB_LINK,
    OFFER,
    SCRIPT_DIALOG,
    SIMULATOR_ALERT,
}

@Serializable
enum class PcNotificationStatus {
    UNREAD,
    READ,
    RESOLVED,
    DISMISSED,
    EXPIRED,
}

enum class PcNotificationFilterTab {
    ALL,
    ACTIONABLE,
    LINKS,
    ALERTS,
}

enum class PcPermissionSurface {
    NONE,
    BANNER,
    CAUTION_MODAL,
}

sealed class PcLoadUrlValidation {
    data class Valid(val url: String, val scheme: String, val host: String) : PcLoadUrlValidation()
    data class Invalid(val reason: String) : PcLoadUrlValidation()
}

data class PcDecodedAlertMessage(
    val message: String,
    val alertInfo: Map<String, String>,
)

data class PcDecodedAgentAlertMessage(
    val agentId: Uuid,
    val modal: Boolean,
    val message: String,
)

data class PcDecodedLoadUrl(
    val objectName: String,
    val objectId: Uuid,
    val ownerId: Uuid,
    val ownerIsGroup: Boolean,
    val message: String,
    val url: String,
)

data class PcDecodedEventQueueAlert(
    val eventName: String,
    val message: String,
    val modal: Boolean,
)

@Serializable
data class PcNotificationRecord(
    val id: String,
    val category: PcNotificationCategory = PcNotificationCategory.ALERTS,
    val kind: PcNotificationKind = PcNotificationKind.SIMULATOR_ALERT,
    val title: String = "",
    val subtitle: String = "",
    val body: String = "",
    val timestampMs: Long = 0L,
    val status: PcNotificationStatus = PcNotificationStatus.UNREAD,
    val resolutionSummary: String? = null,
    val requiresCaution: Boolean = false,
    val modal: Boolean = false,
    val url: String? = null,
    val host: String? = null,
    val senderId: String? = null,
    val senderName: String? = null,
    val senderIsObject: Boolean = false,
    val referenceId: String? = null,
    val sessionBound: Boolean = false,
) {
    val isActive: Boolean
        get() = status == PcNotificationStatus.UNREAD || status == PcNotificationStatus.READ

    val isHistory: Boolean
        get() = !isActive
}

@Serializable
data class PcNotificationSnapshot(
    val items: List<PcNotificationRecord> = emptyList(),
    val doNotDisturb: Boolean = false,
)

data class PcNotificationRestoreResult(
    val items: List<PcNotificationRecord>,
    val doNotDisturb: Boolean,
    val changed: Boolean,
)

/**
 * Per-agent atomic JSON persistence for [PcNotificationSnapshot], using
 * `notifications_<sanitizedAgentId>.json` under [rootDir].
 */
class PcNotificationStore(
    private val rootDir: File = File(File(System.getProperty("user.dir")), "notifications"),
) {
    fun fileForAgent(agentId: String): File {
        val safeKey = PcChatLogStore.sanitizeKey(PcNotificationPolicy.storeKey(agentId))
        return File(rootDir, "$safeKey.json")
    }

    fun load(agentId: String): PcNotificationSnapshot? {
        val file = fileForAgent(agentId)
        if (!file.exists()) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return PcNotificationPolicy.decodeSnapshot(raw)
    }

    fun save(agentId: String, snapshot: PcNotificationSnapshot): Boolean {
        val file = fileForAgent(agentId)
        file.parentFile?.mkdirs()
        val encoded = PcNotificationPolicy.encodeSnapshot(snapshot)
        return runCatching {
            AtomicFiles.writeText(file, encoded)
            true
        }.getOrDefault(false)
    }
}

/**
 * Stateful, thread-safe coordinator backing the Swing Notification Center drawer
 * and exposing a single notification stream so transient alert toasts/chimes
 * (such as PR #88) can subscribe without duplicating alert state.
 */
class PcNotificationCenterCoordinator(
    private val store: PcNotificationStore = PcNotificationStore(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val seq = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val newRecordListeners = CopyOnWriteArrayList<(PcNotificationRecord, Boolean) -> Unit>()

    private var activeAgentId: String? = null
    private var _items: List<PcNotificationRecord> = emptyList()
    private var _doNotDisturb: Boolean = false

    val items: List<PcNotificationRecord>
        get() = synchronized(lock) { _items }

    val doNotDisturb: Boolean
        get() = synchronized(lock) { _doNotDisturb }

    val unreadCount: Int
        get() = synchronized(lock) { PcNotificationPolicy.unreadCount(_items) }

    val badgeLabel: String?
        get() = PcNotificationPolicy.badgeLabel(unreadCount)

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Subscribe to newly added notifications (receiving `(record, doNotDisturb)`).
     * Transient toast/chime engines (PR #88) can attach here so banners and tray
     * history read from a single authoritative stream without duplicate alerts.
     */
    fun addNewRecordListener(listener: (PcNotificationRecord, Boolean) -> Unit) {
        newRecordListeners.add(listener)
    }

    fun removeNewRecordListener(listener: (PcNotificationRecord, Boolean) -> Unit) {
        newRecordListeners.remove(listener)
    }

    fun restoreForAgent(agentId: String): PcNotificationRestoreResult {
        val result: PcNotificationRestoreResult
        synchronized(lock) {
            activeAgentId = agentId
            val stored = store.load(agentId)
            result = PcNotificationPolicy.restore(stored)
            _items = result.items
            _doNotDisturb = result.doNotDisturb
            if (result.changed) {
                store.save(agentId, PcNotificationSnapshot(_items, _doNotDisturb))
            }
        }
        notifyListeners()
        return result
    }

    fun addNotification(record: PcNotificationRecord) {
        val dnd: Boolean
        val isNew: Boolean
        synchronized(lock) {
            isNew = _items.none { it.id == record.id }
            _items = PcNotificationPolicy.addNotification(_items, record)
            dnd = _doNotDisturb
            persistLocked()
        }
        notifyListeners()
        if (isNew) {
            for (l in newRecordListeners) l(record, dnd)
        }
    }

    fun recordSimulatorAlert(
        message: String,
        modal: Boolean = false,
        senderName: String = "",
        senderId: String? = null,
        senderIsObject: Boolean = false,
    ): PcNotificationRecord? {
        val clean = message.trim()
        if (clean.isEmpty()) return null
        val now = clock()
        val record = PcNotificationRecord(
            id = "alert:${seq.incrementAndGet()}:$now",
            category = PcNotificationCategory.ALERTS,
            kind = PcNotificationKind.SIMULATOR_ALERT,
            title = PcNotificationPolicy.alertTitle(senderIsObject),
            subtitle = senderName.trim(),
            body = clean,
            timestampMs = now,
            status = PcNotificationStatus.UNREAD,
            modal = modal,
            senderId = senderId,
            senderName = senderName.trim().ifEmpty { null },
            senderIsObject = senderIsObject,
            sessionBound = false,
        )
        addNotification(record)
        return record
    }

    fun recordLoadUrl(
        rawUrl: String,
        message: String,
        objectName: String,
        objectId: String? = null,
        ownerIsGroup: Boolean = false,
        objectMuted: Boolean = false,
        ownerMuted: Boolean = false,
        ownerIsNull: Boolean = false,
    ): PcNotificationRecord? {
        if (PcNotificationPolicy.isLoadUrlSuppressedByMute(objectMuted, ownerIsGroup, ownerIsNull, ownerMuted)) {
            return null
        }
        val validation = PcNotificationPolicy.validateLoadUrl(rawUrl)
        val now = clock()
        val validUrl = (validation as? PcLoadUrlValidation.Valid)?.url ?: rawUrl.trim().ifEmpty { null }
        val host = (validation as? PcLoadUrlValidation.Valid)?.host
        val bodyText = buildString {
            val cleanMsg = message.trim()
            if (cleanMsg.isNotEmpty()) append(cleanMsg)
            if (validation is PcLoadUrlValidation.Invalid) {
                if (isNotEmpty()) append("\n")
                append("Blocked URL: ${validation.reason}")
            }
        }
        val record = PcNotificationRecord(
            id = "url:${seq.incrementAndGet()}:$now",
            category = PcNotificationCategory.LINKS,
            kind = PcNotificationKind.WEB_LINK,
            title = if (host != null) "Web Link ($host)" else "Blocked Web Link",
            subtitle = objectName.ifBlank { "Scripted Object" },
            body = bodyText.ifBlank { rawUrl.trim() },
            timestampMs = now,
            status = PcNotificationStatus.UNREAD,
            url = validUrl,
            host = host,
            senderId = objectId,
            senderName = objectName.ifBlank { null },
            senderIsObject = true,
            sessionBound = false,
        )
        addNotification(record)
        return record
    }

    /**
     * Synchronize live `session.offers` into the persistent notification tray.
     * Existing offers with the same id are preserved without resetting their
     * read/resolved status.
     */
    fun ingestPendingOffers(
        offers: List<PendingOffer>,
        groups: List<GroupInfo>,
    ): List<PcNotificationRecord> {
        val added = mutableListOf<PcNotificationRecord>()
        val dnd: Boolean
        synchronized(lock) {
            val existingIds = _items.mapTo(HashSet()) { it.id }
            var current = _items
            val now = clock()
            for (offer in offers) {
                val record = offerToNotificationRecord(offer, groups, now)
                if (record.id !in existingIds) {
                    current = PcNotificationPolicy.addNotification(current, record)
                    existingIds.add(record.id)
                    added.add(record)
                }
            }
            if (added.isNotEmpty()) {
                _items = current
                persistLocked()
            }
            dnd = _doNotDisturb
        }
        if (added.isNotEmpty()) {
            notifyListeners()
            for (rec in added) {
                for (l in newRecordListeners) l(rec, dnd)
            }
        }
        return added
    }

    fun markRead(id: String) {
        synchronized(lock) {
            _items = PcNotificationPolicy.markRead(_items, id)
            persistLocked()
        }
        notifyListeners()
    }

    fun markAllRead() {
        synchronized(lock) {
            _items = PcNotificationPolicy.markAllRead(_items)
            persistLocked()
        }
        notifyListeners()
    }

    fun dismiss(id: String) {
        synchronized(lock) {
            _items = PcNotificationPolicy.dismiss(_items, id)
            persistLocked()
        }
        notifyListeners()
    }

    fun markWebLinkOpened(id: String) {
        synchronized(lock) {
            _items = PcNotificationPolicy.markWebLinkOpened(_items, id)
            persistLocked()
        }
        notifyListeners()
    }

    fun clearRead() {
        synchronized(lock) {
            _items = PcNotificationPolicy.clearRead(_items)
            persistLocked()
        }
        notifyListeners()
    }

    fun resolveByReference(
        referenceId: String,
        status: PcNotificationStatus,
        summary: String,
    ) {
        synchronized(lock) {
            _items = PcNotificationPolicy.resolveByReference(_items, referenceId, status, summary)
            persistLocked()
        }
        notifyListeners()
    }

    fun setDoNotDisturb(enabled: Boolean) {
        synchronized(lock) {
            if (_doNotDisturb == enabled) return
            _doNotDisturb = enabled
            persistLocked()
        }
        notifyListeners()
    }

    fun expireAndClearOnLogout() {
        synchronized(lock) {
            val expired = PcNotificationPolicy.expireOnLogout(_items)
            activeAgentId?.let { id ->
                store.save(id, PcNotificationSnapshot(expired, _doNotDisturb))
            }
            _items = emptyList()
            _doNotDisturb = false
            activeAgentId = null
        }
        notifyListeners()
    }

    private fun persistLocked() {
        val id = activeAgentId ?: return
        store.save(id, PcNotificationSnapshot(_items, _doNotDisturb))
    }

    private fun notifyListeners() {
        for (l in listeners) l()
    }
}
