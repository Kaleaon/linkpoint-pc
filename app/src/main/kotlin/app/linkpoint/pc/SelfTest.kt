package app.linkpoint.pc

import app.linkpoint.core.ViewerIdentity
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.login.LoginRequest
import java.util.Properties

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
