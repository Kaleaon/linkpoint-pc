package app.linkpoint.pc

import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.util.Properties
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Non-network self-checks for the bridge app: grid selection, name parsing,
 * password hashing, login-request construction (through the real core),
 * config round-trip, and the MFA failure mapping. Run with `--selftest`.
 * No grid is contacted and no real credential is used.
 */
object SelfTest {
    private var failures = 0

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) {
            println("PASS: $name")
        } else {
            failures++
            println("FAIL: $name${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
    }

    fun run(): Int {
        println("linkpoint-pc bridge app selftest")
        println("================================")

        // Grid picker wiring.
        check("Agni preset is the Linden login URL",
            gridForSelection(Grid.AGNI.label, "").loginUrl == "https://login.agni.lindenlab.com/cgi-bin/login.cgi")
        check("OSGrid preset resolves", gridForSelection(Grid.OSGRID.label, "").key == "osgrid")
        check("local OpenSim preset is 127.0.0.1:9000",
            gridForSelection(LOCAL_GRID.label, "").loginUrl == "http://127.0.0.1:9000/")
        check("custom grid uses the typed URI",
            gridForSelection(CUSTOM_LABEL, "http://example.org:9000/").loginUrl == "http://example.org:9000/")

        // Name parsing through the core.
        check("parseName splits 'First Last'", LoginClient.parseName("First Last") == ("First" to "Last"))
        check("parseName splits 'first.last'", LoginClient.parseName("first.last") == ("first" to "last"))
        check("parseName defaults last name to Resident", LoginClient.parseName("Solo").second == "Resident")

        // Password hashing through the core: $1$ + md5 of the first 16 chars.
        val probe = "selftest-password-not-a-real-one"
        val hash = LoginClient.hashPassword(probe)
        check("password hash has the $1$ form", hash.startsWith("$1$") && hash.length == 35, hash)
        check("hash uses only the first 16 characters",
            LoginClient.hashPassword("0123456789abcdefX") == LoginClient.hashPassword("0123456789abcdefY"))
        check("hash differs for different passwords", LoginClient.hashPassword("alpha") != LoginClient.hashPassword("beta"))

        // Login-request construction through the core.
        val req = LoginRequest(
            grid = Grid.AGNI,
            username = "Selftest Resident",
            password = probe,
            deviceId = "selftest-device",
            platformVersion = platformVersion(),
        )
        val params = LoginClient.buildParams(req)
        check("request carries first/last name", params["first"] == "Selftest" && params["last"] == "Resident")
        check("request carries the hashed password", params["passwd"] == hash)
        check("raw password appears nowhere in the request",
            params.values.none { it.toString().contains(probe) })
        check("request channel is the viewer identity", params["channel"] == ViewerIdentity.CHANNEL)
        check("request start defaults to last location", params["start"] == "last")
        check("request platform_version is set", (params["platform_version"] as? String)?.isNotEmpty() == true)

        // MFA failure mapping through the core.
        val mfa = LoginClient.describeFailure(mapOf("reason" to "mfa_challenge", "message" to "challenge"))
        check("MFA challenge maps to mfaRequired", mfa.mfaRequired && mfa.code == "mfa_required")
        val bad = LoginClient.describeFailure(mapOf("reason" to "key", "message" to "no"))
        check("bad credentials map without MFA", !bad.mfaRequired && bad.code == "bad_credentials")

        // Config round-trip (pure functions; nothing is written to disk here).
        val cfg = AppConfig(gridKey = "custom", customUrl = "http://example.org:9000/", username = "Some One",
            deviceId = "device-123", mfaHash = "hash-abc")
        val back = AppConfig.fromProperties(cfg.toProperties())
        check("config round-trips", back == cfg)
        val sw = java.io.StringWriter()
        cfg.toProperties().store(sw, "")
        val serialized = sw.toString()
        check("config never contains a password field", !serialized.contains("password", ignoreCase = true))

        // A fresh config always has a device id (the core hashes it, never sends it raw).
        val fresh = AppConfig.fromProperties(Properties())
        check("fresh config generates a device id", fresh.deviceId.isNotBlank())

        // ---- Milestone 2: chat / social helpers (pure, no network) ----
        val alice = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val bob = UUID.fromString("22222222-2222-2222-2222-222222222222")
        fun entry(
            id: Long, kind: ChatKind, from: UUID?, name: String, text: String,
            outgoing: Boolean = false, at: Long = 0L,
        ) = ChatEntry(id, kind, from, name, text, 1, null, outgoing, at)

        // IM partner + grouping: incoming carries the sender, outgoing the recipient.
        val imIn1 = entry(1, ChatKind.IM, alice, "Alice A", "hi", at = 1_000)
        val imOut = entry(2, ChatKind.IM, alice, "Me Myself", "hello back", outgoing = true, at = 3_000)
        val imIn2 = entry(3, ChatKind.IM, alice, "Alice A", "how are you", at = 2_000)
        val imBob = entry(4, ChatKind.IM, bob, "Bob B", "yo", at = 5_000)
        val localLine = entry(5, ChatKind.LOCAL, alice, "Alice A", "local hello", at = 4_000)
        val systemLine = entry(6, ChatKind.SYSTEM, null, "", "Alice A accepted your friendship offer", at = 6_000)
        check("IM partner is the sender for incoming", imPartnerId(imIn1) == alice)
        check("IM partner is the recipient for outgoing", imPartnerId(imOut) == alice)
        check("local chat has no IM partner", imPartnerId(localLine) == null)
        val grouped = groupImConversations(listOf(imIn1, imOut, imIn2, imBob, localLine, systemLine))
        check("IM grouping keeps one conversation per partner", grouped.keys == setOf(alice, bob))
        check("IM grouping sorts a conversation by time",
            grouped[alice]?.map { it.id } == listOf(1L, 3L, 2L))
        check("IM grouping excludes local and system lines",
            grouped.values.flatten().none { it.kind != ChatKind.IM })

        // Conversation summaries + display names.
        val friends = listOf(Friend(bob, "Bob B", true, 0, 0))
        val summaries = conversationSummaries(listOf(imIn1, imOut, imIn2, imBob), friends, emptyList())
        check("summaries are most-recent first", summaries.map { it.partnerId } == listOf(bob, alice))
        check("summary counts messages", summaries.first { it.partnerId == alice }.messageCount == 3)
        check("summary names a friend from the friends list",
            summaries.first { it.partnerId == bob }.title == "Bob B")
        check("summary names a stranger from their incoming IM",
            summaries.first { it.partnerId == alice }.title == "Alice A")
        check("display name falls back to the UUID when only outgoing exists",
            conversationDisplayName(bob, listOf(entry(7, ChatKind.IM, bob, "Me Myself", "hi", outgoing = true)), emptyList(), emptyList()) == bob.toString())
        check("display name prefers a nearby name over the UUID",
            conversationDisplayName(bob, emptyList(), emptyList(), listOf(NearbyAvatar(bob, "Bob Nearby", 1, 2, 3, 4.0))) == "Bob Nearby")

        // Line formatting.
        check("chat time formats as HH:mm:ss", Regex("\\d{2}:\\d{2}:\\d{2}").matches(formatChatTime(0L)))
        check("local line carries time, name and text",
            formatLocalChatLine(localLine).let { it.contains("Alice A: local hello") && it.startsWith("[") })
        check("system line is marked as system",
            formatLocalChatLine(systemLine).contains("* Alice A accepted your friendship offer"))
        check("object IM line is marked as object",
            formatLocalChatLine(entry(8, ChatKind.OBJECT_IM, alice, "Doorbell", "ding dong")).contains("Doorbell (object): ding dong"))
        check("IM line attributes outgoing to us",
            formatImLine(imOut, "Me Myself").contains("Me Myself: hello back"))
        check("IM line attributes incoming to the sender",
            formatImLine(imIn1, "Me Myself").contains("Alice A: hi"))

        // Presence, friends, nearby, offers, UUID parsing.
        check("presence labels", presenceLabel(true) == "Online" && presenceLabel(false) == "Offline" && presenceLabel(null) == "Presence unknown")
        check("friend line shows name and presence",
            friendLine(Friend(alice, "Alice A", true, 0, 0)).let { it.contains("Alice A") && it.contains("Online") })
        check("friend line falls back to UUID without a name",
            friendLine(Friend(alice, null, null, 0, 0)).contains(alice.toString()))
        check("nearby line shows whole-metre distance",
            nearbyLine(NearbyAvatar(alice, "Alice A", 10, 20, 30, 42.7)).contains("42 m away"))
        check("nearby line handles unknown distance",
            nearbyLine(NearbyAvatar(alice, "Alice A", 10, 20, 30, null)).contains("distance unknown"))
        check("offer titles name the kind and sender",
            offerTitle(PendingOffer.Friend(alice, "Alice A", "be friends")) == "Friend request from Alice A" &&
                offerTitle(PendingOffer.Lure(alice, "Alice A", "join me")) == "Teleport offer from Alice A")
        check("parseUuid accepts a canonical UUID", parseUuid(" 11111111-1111-1111-1111-111111111111 ") == alice)
        check("parseUuid rejects junk", parseUuid("not-a-uuid") == null && parseUuid("") == null)

        // ---- Milestone 3: 3D view maths (pure, no GL, no network) ----
        fun close(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
        fun vclose(a: Vec3, b: Vec3, eps: Float = 1e-4f) = close(a.x, b.x, eps) && close(a.y, b.y, eps) && close(a.z, b.z, eps)

        check("matrix identity leaves a point unchanged",
            vclose(Mat4.identity().transform(Vec3(3f, -2f, 7f)), Vec3(3f, -2f, 7f)))
        check("model matrix translates",
            vclose(Mat4.model(Vec3(10f, 20f, 30f), Quat.IDENTITY, Vec3(1f, 1f, 1f)).transform(Vec3(1f, 2f, 3f)), Vec3(11f, 22f, 33f)))
        check("model matrix scales",
            vclose(Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 3f, 4f)).transform(Vec3(1f, 1f, 1f)), Vec3(2f, 3f, 4f)))
        val quarter = Quat.aroundZ((PI / 2).toFloat())
        check("model matrix rotates +x to +y about z",
            vclose(Mat4.model(Vec3.ZERO, quarter, Vec3(1f, 1f, 1f)).transform(Vec3(1f, 0f, 0f)), Vec3(0f, 1f, 0f), 1e-3f))
        val packed = Quat.fromPacked(0.2f, 0.3f, 0.1f)
        check("matrix rotation matches the core quaternion rotation",
            vclose(Mat4.rotation(packed).transform(Vec3(0.4f, -0.7f, 1.2f)), packed.rotate(Vec3(0.4f, -0.7f, 1.2f)), 1e-4f))

        // Normal matrix: under scale (2,1,1) a transformed normal stays perpendicular to its tangent.
        run {
            val nm = Mat4.normalMatrix(Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 1f, 1f)))
            fun applyM3(x: Float, y: Float, z: Float): Vec3 = Vec3(
                nm[0] * x + nm[3] * y + nm[6] * z,
                nm[1] * x + nm[4] * y + nm[7] * z,
                nm[2] * x + nm[5] * y + nm[8] * z,
            )
            val s = sqrt(0.5f)
            val n2 = applyM3(s, s, 0f)
            val t2 = Mat4.model(Vec3.ZERO, Quat.IDENTITY, Vec3(2f, 1f, 1f)).transformDir(Vec3(s, -s, 0f))
            check("normal matrix keeps normals perpendicular under non-uniform scale",
                abs(n2.dot(t2)) < 1e-4f && n2.x < n2.y)
        }

        // Perspective: near plane maps to NDC z = -1, far to +1 (after the divide the GPU does).
        run {
            val p = Mat4.perspective(1.0f, 1.5f, 0.5f, 500f)
            fun ndcZ(viewZ: Float): Float {
                val clipZ = p.m[10] * viewZ + p.m[14]
                val w = -viewZ
                return clipZ / w
            }
            check("perspective maps near to -1 and far to +1",
                close(ndcZ(-0.5f), -1f, 1e-3f) && close(ndcZ(-500f), 1f, 1e-3f) && p.m[11] == -1f)
        }

        // Camera: yaw 0 looks north; the target lands at (0, 0, -distance) in view space.
        run {
            val cam = OrbitCamera()
            cam.target = Vec3(128f, 128f, 25f); cam.yaw = 0f; cam.pitch = 0f; cam.distance = 10f
            check("camera eye sits south of the target at yaw 0", vclose(cam.eye(), Vec3(128f, 118f, 25f)))
            check("camera forward is north at yaw 0", vclose(cam.forward2d(), Vec3(0f, 1f, 0f)))
            check("camera right is east at yaw 0", vclose(cam.right2d(), Vec3(1f, 0f, 0f)))
            check("view matrix puts the target straight ahead",
                vclose(cam.viewMatrix().transform(cam.target), Vec3(0f, 0f, -10f), 1e-3f))
            cam.yaw = (PI / 2).toFloat()
            check("camera forward is west at yaw 90 degrees", vclose(cam.forward2d(), Vec3(-1f, 0f, 0f), 1e-5f))
            cam.orbit(0f, 99f)
            check("camera pitch clamps", cam.pitch <= 1.52f)
            cam.zoomBy(1e9f)
            check("camera distance clamps", cam.distance <= 500f)
        }

        // Terrain mesh from a synthetic heightfield.
        run {
            val flat = FloatArray(256 * 256) { 5f }
            val mesh = TerrainMeshBuilder.build(flat, 256, 2, null)
            check("terrain grid covers the whole region", mesh.vertexCount == 129 * 129 && mesh.indices.size == 128 * 128 * 6)
            val mid = (64 * 129 + 64) * 3
            check("flat terrain normals point straight up",
                close(mesh.normals[mid], 0f) && close(mesh.normals[mid + 1], 0f) && close(mesh.normals[mid + 2], 1f))
            check("flat terrain heights are the field heights", close(mesh.positions[mid + 2], 5f))
            val ramp = FloatArray(256 * 256) { (it % 256) * 0.5f }
            val slope = TerrainMeshBuilder.build(ramp, 256, 2, null)
            check("ramped terrain normals lean against the slope",
                close(slope.normals[mid], -0.4472f, 1e-3f) && close(slope.normals[mid + 1], 0f) && slope.normals[mid + 2] > 0f)
            val comp = FloatArray(256 * 256) { 2f }
            val withComp = TerrainMeshBuilder.build(flat, 256, 4, comp)
            check("terrain composition values ride along per-vertex", withComp.comps.all { it == 2f })
        }

        // Prim geometry through the core: the default prim is a half-metre unit box in unit space.
        run {
            val bounds = PrimVolume.build(PrimParams(), 8).bounds()
            check("core prim volume builds a unit box",
                bounds != null && close(bounds[0], -0.5f) && close(bounds[3], 0.5f) && close(bounds[5], 0.5f))
        }

        println("================================")
        return if (failures == 0) {
            println("ALL CHECKS PASSED")
            0
        } else {
            println("SELFTEST FAILED: $failures check(s) failed")
            1
        }
    }
}
