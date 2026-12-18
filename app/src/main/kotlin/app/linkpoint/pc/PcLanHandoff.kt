package app.linkpoint.pc

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LAN mDNS/TCP session release handoff compatible with Android's
 * `LocalHandoffCoordinator.kt:L48-L113` / `LocalHandoffSourceServer.kt`.
 *
 * Protocol:
 * - Service type: `_linkpoint-handoff._tcp.local.` (mDNS port 5353).
 * - TCP handshake: PC connects to discovered LAN peer with bounded timeout,
 *   sends one newline-delimited JSON [PcHandoffReleaseRequest] carrying a
 *   cryptographic nonce, accountKey, gridKey, and optional targetRegion.
 * - Peer replies with one newline-delimited JSON [PcHandoffReleaseResponse]
 *   echoing the exact nonce.
 * - Any timeout, network failure, or nonce mismatch degrades safely so normal
 *   login proceeds without blocking.
 */
object PcLanHandoffProtocol {
    const val SERVICE_TYPE: String = "_linkpoint-handoff._tcp.local."
    const val MDNS_MULTICAST_GROUP: String = "224.0.0.251"
    const val MDNS_PORT: Int = 5353
    const val PROTOCOL_VERSION: Int = 1
    const val DEFAULT_TIMEOUT_MS: Int = 2_500

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val rng = SecureRandom()

    fun generateNonce(): String {
        val bytes = ByteArray(16)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun accountKey(gridKey: String, accountName: String): String =
        PcChatLogStore.sanitizeKey("${gridKey.trim()}_${accountName.trim()}")

    fun encodeRequest(req: PcHandoffReleaseRequest): String = json.encodeToString(req)

    fun decodeRequest(line: String): PcHandoffReleaseRequest? =
        runCatching { json.decodeFromString<PcHandoffReleaseRequest>(line.trim()) }.getOrNull()

    fun encodeResponse(resp: PcHandoffReleaseResponse): String = json.encodeToString(resp)

    fun decodeResponse(line: String): PcHandoffReleaseResponse? =
        runCatching { json.decodeFromString<PcHandoffReleaseResponse>(line.trim()) }.getOrNull()

    /**
     * Build a minimal DNS-SD PTR query packet for `_linkpoint-handoff._tcp.local.`
     * so PC can probe Android NSD listeners on the local subnet without native libs.
     */
    fun buildMdnsPtrQuery(serviceType: String = SERVICE_TYPE): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        // DNS header: ID=0, Flags=0, QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        val labels = serviceType.trimEnd('.').split('.').filter { it.isNotEmpty() }
        for (label in labels) {
            val raw = label.encodeToByteArray()
            out.write(raw.size and 0xFF)
            out.write(raw)
        }
        out.write(0) // root terminator
        // QTYPE = PTR (12), QCLASS = IN (1)
        out.write(byteArrayOf(0, 12, 0, 1))
        return out.toByteArray()
    }
}

@Serializable
data class PcHandoffPeer(
    val deviceName: String,
    val host: String,
    val port: Int,
    val accountKey: String = "",
    val gridKey: String = "",
    val protocolVersion: Int = PcLanHandoffProtocol.PROTOCOL_VERSION,
)

@Serializable
data class PcHandoffReleaseRequest(
    val action: String = "RELEASE_SESSION",
    val nonce: String,
    val accountKey: String,
    val gridKey: String,
    val targetRegion: String? = null,
    val requesterDevice: String = "LinkpointPC",
    val protocolVersion: Int = PcLanHandoffProtocol.PROTOCOL_VERSION,
)

@Serializable
data class PcHandoffReleaseResponse(
    val accepted: Boolean,
    val nonce: String,
    val status: String = "",
    val message: String = "",
)

sealed class PcHandoffOutcome {
    data class Released(val peer: PcHandoffPeer, val message: String) : PcHandoffOutcome()
    data class Rejected(val peer: PcHandoffPeer, val reason: String) : PcHandoffOutcome()
    data class TimedOut(val reason: String) : PcHandoffOutcome()
    data object NoPeerFound : PcHandoffOutcome()
}

/**
 * Coordinates LAN session release requests from PC to an active Android peer.
 * Always enforces [timeoutMs] and degrades safely to [PcHandoffOutcome.TimedOut]
 * or [PcHandoffOutcome.NoPeerFound] so login is never blocked.
 */
class PcLanHandoffCoordinator(
    private val peerProvider: (gridKey: String, accountName: String) -> PcHandoffPeer? = { _, _ -> null },
) {
    /**
     * Send an optional mDNS PTR browse probe on the local LAN (best-effort,
     * never throws if multicast is restricted).
     */
    fun sendMdnsProbe(): Boolean = runCatching {
        val group = InetAddress.getByName(PcLanHandoffProtocol.MDNS_MULTICAST_GROUP)
        MulticastSocket().use { socket ->
            socket.timeToLive = 1
            val payload = PcLanHandoffProtocol.buildMdnsPtrQuery()
            socket.send(DatagramPacket(payload, payload.size, group, PcLanHandoffProtocol.MDNS_PORT))
        }
        true
    }.getOrDefault(false)

    /**
     * Request session release from a specific [peer] over TCP with a strict
     * connect + read timeout. Verifies that the response nonce matches the request.
     */
    fun requestSessionRelease(
        peer: PcHandoffPeer,
        gridKey: String,
        accountName: String,
        targetRegion: String? = null,
        timeoutMs: Int = PcLanHandoffProtocol.DEFAULT_TIMEOUT_MS,
        requesterDevice: String = "LinkpointPC",
    ): PcHandoffOutcome {
        val clampedTimeout = timeoutMs.coerceIn(100, 10_000)
        val nonce = PcLanHandoffProtocol.generateNonce()
        val req = PcHandoffReleaseRequest(
            nonce = nonce,
            accountKey = PcLanHandoffProtocol.accountKey(gridKey, accountName),
            gridKey = gridKey.trim(),
            targetRegion = targetRegion?.trim()?.ifEmpty { null },
            requesterDevice = requesterDevice,
        )
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(peer.host, peer.port), clampedTimeout)
                socket.soTimeout = clampedTimeout
                val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                writer.write(PcLanHandoffProtocol.encodeRequest(req))
                writer.newLine()
                writer.flush()

                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val line = reader.readLine()
                    ?: return PcHandoffOutcome.TimedOut("Peer closed connection without response")
                val resp = PcLanHandoffProtocol.decodeResponse(line)
                    ?: return PcHandoffOutcome.Rejected(peer, "Invalid handoff response")
                if (resp.nonce != nonce) {
                    return PcHandoffOutcome.Rejected(peer, "Handoff nonce mismatch")
                }
                if (resp.accepted) {
                    PcHandoffOutcome.Released(peer, resp.message.ifBlank { "Active session released" })
                } else {
                    PcHandoffOutcome.Rejected(peer, resp.message.ifBlank { resp.status.ifBlank { "Release declined" } })
                }
            }
        } catch (e: Exception) {
            PcHandoffOutcome.TimedOut(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Resolve a LAN peer for `(gridKey, accountName)` and attempt session release.
     * Returns [PcHandoffOutcome.NoPeerFound] immediately when no peer is available.
     */
    fun tryReleaseActivePeer(
        gridKey: String,
        accountName: String,
        targetRegion: String? = null,
        timeoutMs: Int = PcLanHandoffProtocol.DEFAULT_TIMEOUT_MS,
    ): PcHandoffOutcome {
        val peer = peerProvider(gridKey, accountName) ?: return PcHandoffOutcome.NoPeerFound
        return requestSessionRelease(peer, gridKey, accountName, targetRegion, timeoutMs)
    }
}

/**
 * Lightweight TCP handoff responder (loopback-safe) used for deterministic
 * offline verification in `SelfTest.kt` and optional local peer testing.
 */
class PcLanHandoffTestServer(
    private val expectedAccountKey: String,
    private val delayMs: Long = 0L,
    private val acceptRelease: Boolean = true,
) : Closeable {
    private val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    val port: Int get() = serverSocket.localPort
    @Volatile var lastReceivedRequest: PcHandoffReleaseRequest? = null
        private set

    private val worker = Thread({
        while (running.get()) {
            val client = try {
                serverSocket.accept()
            } catch (_: Exception) {
                break
            }
            client.use { sock ->
                runCatching {
                    sock.soTimeout = 2_000
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                    val line = reader.readLine() ?: return@runCatching
                    val req = PcLanHandoffProtocol.decodeRequest(line) ?: return@runCatching
                    lastReceivedRequest = req
                    if (delayMs > 0L) Thread.sleep(delayMs)
                    val matched = acceptRelease && req.accountKey == expectedAccountKey
                    val resp = PcHandoffReleaseResponse(
                        accepted = matched,
                        nonce = req.nonce,
                        status = if (matched) "RELEASED" else "MISMATCH",
                        message = if (matched) "Android session released" else "Account mismatch",
                    )
                    val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
                    writer.write(PcLanHandoffProtocol.encodeResponse(resp))
                    writer.newLine()
                    writer.flush()
                }
            }
        }
    }, "linkpoint-handoff-test-server").apply {
        isDaemon = true
        start()
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        worker.interrupt()
    }
}
