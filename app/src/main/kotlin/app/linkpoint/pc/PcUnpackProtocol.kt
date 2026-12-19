package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Second Life UDP protocol surfaces required by the Quick Unpacker
 * ([PcUnpackFlow] / [PcUnpackSessionAdapter]):
 * - `rezInventoryItem` (`RezObject`, Low 293)
 * - `inspectObject` (`ObjectSelect`, Low 110 + `requestObjectProperties`)
 * - `requestTaskInventory` (`RequestTaskInventory`, Low 289) + `ReplyTaskInventory`
 *   (Low 290) + Xfer file download (`RequestXfer` / `SendXferPacket` / `ConfirmXferPacket`)
 * - `copyTaskInventoryToFolder` (`MoveTaskInventory`, Low 288)
 * - `deleteObject` (`DeRezObject`, Low 291 to Trash, falling back to `ObjectDelete`)
 *
 * Built directly over `linkpoint-base`'s public `Circuit`, `WireWriter`,
 * `WireReader`, and `Messages` APIs so `linkpoint-pc` compiles cleanly
 * against unmodified `linkpoint-base`.
 */
object PcUnpackWire {
    val MSG_MOVE_TASK_INVENTORY: Int = (0xFFFF0000L or 288L).toInt()
    val MSG_REQUEST_TASK_INVENTORY: Int = (0xFFFF0000L or 289L).toInt()
    val MSG_REPLY_TASK_INVENTORY: Int = (0xFFFF0000L or 290L).toInt()
    val MSG_DEREZ_OBJECT: Int = (0xFFFF0000L or 291L).toInt()
    val MSG_REZ_OBJECT: Int = (0xFFFF0000L or 293L).toInt()
    const val DEREZ_DESTINATION_TRASH: Int = 4

    /** Build a reliable `RezObject` (Low 293) packet to rez [item] at [rayEnd]. */
    fun buildRezObject(
        agentId: Uuid,
        sessionId: Uuid,
        item: InventoryItem,
        rayStart: FloatArray,
        rayEnd: FloatArray,
        groupId: Uuid = Uuid.ZERO,
    ): Outgoing {
        val w = WireWriter()
            // AgentData
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(groupId)
            // RezData
            .uuid(Uuid.ZERO) // FromTaskID
            .u8(1) // BypassRaycast = 1
            .f32(rayStart[0]).f32(rayStart[1]).f32(rayStart[2])
            .f32(rayEnd[0]).f32(rayEnd[1]).f32(rayEnd[2])
            .uuid(Uuid.ZERO) // RayTargetID
            .u8(0) // RayEndIsIntersection
            .u8(0) // RezSelected
            .u8(0) // RemoveItem
            .u32(item.flags.toLong() and 0xFFFFFFFFL)
            .u32(item.groupMask.toLong() and 0xFFFFFFFFL)
            .u32(item.everyoneMask.toLong() and 0xFFFFFFFFL)
            .u32(item.nextOwnerMask.toLong() and 0xFFFFFFFFL)
            // InventoryData
            .uuid(item.id)
            .uuid(item.parentId)
            .uuid(item.creatorId)
            .uuid(if (item.ownerId != Uuid.ZERO) item.ownerId else agentId)
            .uuid(item.groupId)
            .u32(item.baseMask.toLong() and 0xFFFFFFFFL)
            .u32(item.ownerMask.toLong() and 0xFFFFFFFFL)
            .u32(item.groupMask.toLong() and 0xFFFFFFFFL)
            .u32(item.everyoneMask.toLong() and 0xFFFFFFFFL)
            .u32(item.nextOwnerMask.toLong() and 0xFFFFFFFFL)
            .bool(item.groupOwned)
            .uuid(Uuid.ZERO) // TransactionID
            .u8(item.assetType)
            .u8(item.invType)
            .u32(item.flags.toLong() and 0xFFFFFFFFL)
            .u8(item.saleType)
            .s32(item.salePrice)
            .str1(item.name)
            .str1(item.description)
            .s32(item.creationDate)
            .u32(Messages.itemCrc(item))
        return Outgoing(MSG_REZ_OBJECT, w.toByteArray(), true)
    }

    /** Build a reliable `ObjectSelect` (Low 110) packet for [localId]. */
    fun buildObjectSelect(agentId: Uuid, sessionId: Uuid, localId: Long): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u8(1)
            .u32(localId and 0xFFFFFFFFL)
        return Outgoing(Msg.ObjectSelect, w.toByteArray(), true)
    }

    /** Build a reliable `RequestTaskInventory` (Low 289) packet for [localId]. */
    fun buildRequestTaskInventory(agentId: Uuid, sessionId: Uuid, localId: Long): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u32(localId and 0xFFFFFFFFL)
        return Outgoing(MSG_REQUEST_TASK_INVENTORY, w.toByteArray(), true)
    }

    /** Build a reliable `MoveTaskInventory` (Low 288) packet to copy an entry to [folderId]. */
    fun buildMoveTaskInventory(
        agentId: Uuid,
        sessionId: Uuid,
        localId: Long,
        folderId: Uuid,
        itemId: Uuid,
    ): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .u32(localId and 0xFFFFFFFFL)
            .uuid(folderId)
            .uuid(itemId)
        return Outgoing(MSG_MOVE_TASK_INVENTORY, w.toByteArray(), true)
    }

    /** Build a reliable `DeRezObject` (Low 291) packet sending [localId] to Trash. */
    fun buildDeRezObject(
        agentId: Uuid,
        sessionId: Uuid,
        localId: Long,
        destination: Int = DEREZ_DESTINATION_TRASH,
        destinationId: Uuid = Uuid.ZERO,
        groupId: Uuid = Uuid.ZERO,
        transactionId: Uuid = Uuid.random(),
    ): Outgoing {
        val w = WireWriter()
            .uuid(agentId)
            .uuid(sessionId)
            .uuid(groupId)
            .u8(destination)
            .uuid(destinationId)
            .uuid(transactionId)
            .u8(1) // PacketCount
            .u8(0) // PacketNumber
            .u8(1) // ObjectData count
            .u32(localId and 0xFFFFFFFFL)
        return Outgoing(MSG_DEREZ_OBJECT, w.toByteArray(), true)
    }

    /** Decoded `ReplyTaskInventory` (Low 290) payload. */
    data class ReplyTaskInventory(val taskId: Uuid, val serial: Int, val filename: String)

    fun parseReplyTaskInventory(body: ByteArray): ReplyTaskInventory? = runCatching {
        val r = WireReader(body)
        val taskId = r.uuid()
        val serial = r.s16()
        val filename = r.str1()
        ReplyTaskInventory(taskId, serial, filename)
    }.getOrNull()

    /**
     * Parse Linden task-inventory text format (downloaded via Xfer after
     * `ReplyTaskInventory`) into [PcTaskInventoryItem] entries.
     *
     * Format consists of `inv_object { ... }` (the container itself, skipped)
     * followed by zero or more `inv_item { ... item_id <uuid> ... name <name>| ... }` blocks.
     */
    fun parseTaskInventoryText(text: String): List<PcTaskInventoryItem> {
        if (text.isBlank()) return emptyList()
        val items = mutableListOf<PcTaskInventoryItem>()
        var inItem = false
        var depth = 0
        var currentId: Uuid? = null
        var currentName: String? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (!inItem) {
                if (line.startsWith("inv_item")) {
                    inItem = true
                    depth = 0
                    currentId = null
                    currentName = null
                }
                continue
            }
            when {
                line == "{" -> depth++
                line == "}" -> {
                    depth--
                    if (depth <= 0) {
                        val id = currentId
                        if (id != null && id != Uuid.ZERO) {
                            val name = (currentName ?: "").removeSuffix("|").trim().ifBlank { id.toString() }
                            items += PcTaskInventoryItem(id, name)
                        }
                        inItem = false
                    }
                }
                depth == 1 && line.startsWith("item_id") -> {
                    val token = line.removePrefix("item_id").trim().substringBefore(' ')
                    currentId = runCatching { Uuid.parse(token) }.getOrNull()
                }
                depth == 1 && line.startsWith("name") -> {
                    currentName = line.removePrefix("name").trim()
                }
            }
        }
        return items
    }
}

/**
 * Live session protocol bridge for the 5 unpack surfaces.
 *
 * Listens on the active [Circuit.messages] flow for `ReplyTaskInventory` and
 * its follow-up Xfer packets (`SendXferPacket` / `AbortXfer`), storing parsed
 * contents by object full [Uuid].
 */
class PcUnpackProtocol(
    private val session: ViewerSession,
    private val sessionIdProvider: () -> Uuid? = { null },
    private val scope: CoroutineScope,
) {
    private val taskInventories = ConcurrentHashMap<Uuid, List<PcTaskInventoryItem>>()
    private val xferIdSeq = AtomicLong(0x5043_554E_0000_0001L)

    private class PendingXfer(val taskId: Uuid, val buffer: ByteArrayOutputStream = ByteArrayOutputStream())

    private val pendingXfers = ConcurrentHashMap<ULong, PendingXfer>()

    @Volatile
    private var attachedCircuit: Circuit? = null
    @Volatile
    private var listenerJob: Job? = null

    private fun requireCircuitAndIds(): Triple<Circuit, Uuid, Uuid> {
        check(session.state.value == ConnectionState.CONNECTED) { "Not connected to a region." }
        val circuit = session.currentCircuit ?: error("No active simulator circuit.")
        val agentId = session.selfId ?: error("No agent UUID available.")
        val sessionId = sessionIdProvider() ?: error("No session UUID available for unpack protocol.")
        ensureCircuitListener(circuit)
        return Triple(circuit, agentId, sessionId)
    }

    private fun ensureCircuitListener(circuit: Circuit) {
        if (attachedCircuit === circuit && listenerJob?.isActive == true) return
        synchronized(this) {
            if (attachedCircuit === circuit && listenerJob?.isActive == true) return
            listenerJob?.cancel()
            attachedCircuit = circuit
            listenerJob = scope.launch {
                circuit.messages.collect { msg -> handleMessage(circuit, msg) }
            }
        }
    }

    private fun handleMessage(circuit: Circuit, msg: Received) {
        when (msg.id) {
            PcUnpackWire.MSG_REPLY_TASK_INVENTORY -> {
                val reply = PcUnpackWire.parseReplyTaskInventory(msg.body) ?: return
                if (reply.filename.isBlank()) {
                    taskInventories[reply.taskId] = emptyList()
                    return
                }
                val xferId = xferIdSeq.incrementAndGet().toULong()
                pendingXfers[xferId] = PendingXfer(reply.taskId)
                circuit.send(Messages.requestXfer(xferId, reply.filename))
            }
            Msg.SendXferPacket -> {
                val parsed: Triple<ULong, Int, ByteArray> = runCatching {
                    val r = WireReader(msg.body)
                    val id = r.u64().toULong()
                    val packetNum = r.u32().toInt()
                    val data = r.bin2()
                    Triple(id, packetNum, data)
                }.getOrNull() ?: return
                val (id, rawPacket, data) = parsed
                val xfer = pendingXfers[id] ?: return
                val isLast = (rawPacket and Int.MIN_VALUE) != 0
                val cleanPacket = rawPacket and 0x7FFFFFFF
                // Packet 0 carries a 4-byte little-endian total-size prefix in SL Xfer.
                val payloadOffset = if (cleanPacket == 0 && data.size >= 4) 4 else 0
                if (data.size > payloadOffset) {
                    xfer.buffer.write(data, payloadOffset, data.size - payloadOffset)
                }
                circuit.send(Messages.confirmXferPacket(id, cleanPacket))
                if (isLast) {
                    pendingXfers.remove(id)
                    val text = xfer.buffer.toByteArray().decodeToString()
                    taskInventories[xfer.taskId] = PcUnpackWire.parseTaskInventoryText(text)
                }
            }
            Msg.AbortXfer -> {
                val id = runCatching { WireReader(msg.body).u64().toULong() }.getOrNull() ?: return
                pendingXfers.remove(id)
            }
        }
    }

    fun rezInventoryItem(item: InventoryItem) {
        val (circuit, agentId, sessionId) = requireCircuitAndIds()
        val selfAvatar = session.scene.snapshot().firstOrNull { it.fullId == agentId }
        val basePos = selfAvatar?.position
        val start = if (basePos != null) floatArrayOf(basePos.x, basePos.y, basePos.z) else floatArrayOf(128f, 128f, 25f)
        val end = floatArrayOf(start[0] + 1.5f, start[1], start[2])
        circuit.send(PcUnpackWire.buildRezObject(agentId, sessionId, item, start, end))
    }

    suspend fun inspectObject(localId: Long) {
        val (circuit, agentId, sessionId) = requireCircuitAndIds()
        circuit.send(PcUnpackWire.buildObjectSelect(agentId, sessionId, localId))
        val fullId = session.scene.get(localId)?.fullId
        if (fullId != null) {
            runCatching { session.requestObjectProperties(listOf(fullId)) }
        }
    }

    fun requestTaskInventory(localId: Long) {
        val (circuit, agentId, sessionId) = requireCircuitAndIds()
        session.scene.get(localId)?.fullId?.let { taskInventories.remove(it) }
        circuit.send(PcUnpackWire.buildRequestTaskInventory(agentId, sessionId, localId))
    }

    fun taskInventory(fullId: Uuid): List<PcTaskInventoryItem> = taskInventories[fullId].orEmpty()

    fun copyTaskInventoryToFolder(localId: Long, folderId: Uuid, itemId: Uuid) {
        val (circuit, agentId, sessionId) = requireCircuitAndIds()
        circuit.send(PcUnpackWire.buildMoveTaskInventory(agentId, sessionId, localId, folderId, itemId))
    }

    fun deleteObject(localId: Long) {
        val (circuit, agentId, sessionId) = requireCircuitAndIds()
        circuit.send(PcUnpackWire.buildDeRezObject(agentId, sessionId, localId))
    }
}
