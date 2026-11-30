package app.linkpoint.pc

import java.io.File
import java.util.Properties
import app.linkpoint.base.Uuid

/**
 * Local settings for the bridge app, kept in a plain properties file next to the
 * app (the launcher runs from the app folder). Holds the last grid, the last
 * user name, this install's random device id, and — after an MFA login — the
 * grid-issued MFA hash so this device is not challenged again (the same thing
 * the official viewer keeps). The account password is NEVER stored here or
 * anywhere else; it exists only in memory while a login is running.
 */
data class AppConfig(
    val gridKey: String = "agni",
    val customUrl: String = "",
    val username: String = "",
    val deviceId: String = Uuid.random().toString(),
    val mfaHash: String = "",
    val soundEnabled: Boolean = true,
    val soundVolume: Int = 80,
    val inputDevice: String = "",
    val outputDevice: String = "",
) {
    fun toProperties(): Properties {
        val p = Properties()
        p.setProperty("grid", gridKey)
        p.setProperty("customUrl", customUrl)
        p.setProperty("username", username)
        p.setProperty("deviceId", deviceId)
        p.setProperty("mfaHash", mfaHash)
        p.setProperty("soundEnabled", soundEnabled.toString())
        p.setProperty("soundVolume", soundVolume.toString())
        p.setProperty("inputDevice", inputDevice)
        p.setProperty("outputDevice", outputDevice)
        return p
    }

    companion object {
        val FILE = File(System.getProperty("user.dir"), "linkpoint-pc.properties")

        fun fromProperties(p: Properties): AppConfig = AppConfig(
            gridKey = p.getProperty("grid", "agni"),
            customUrl = p.getProperty("customUrl", ""),
            username = p.getProperty("username", ""),
            deviceId = p.getProperty("deviceId")?.takeIf { it.isNotBlank() } ?: Uuid.random().toString(),
            mfaHash = p.getProperty("mfaHash", ""),
            soundEnabled = p.getProperty("soundEnabled", "true") != "false",
            soundVolume = p.getProperty("soundVolume", "80")?.toIntOrNull()?.coerceIn(0, 100) ?: 80,
            inputDevice = p.getProperty("inputDevice", ""),
            outputDevice = p.getProperty("outputDevice", ""),
        )

        fun load(file: File = FILE): AppConfig {
            if (!file.isFile) return AppConfig()
            val p = Properties()
            runCatching { file.inputStream().use { p.load(it) } }
            return fromProperties(p)
        }
    }

    fun save(file: File = FILE) {
        runCatching { file.outputStream().use { toProperties().store(it, "Linkpoint PC (bridge app) settings — no password is ever stored") } }
    }
}
