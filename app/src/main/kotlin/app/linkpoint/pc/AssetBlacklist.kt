package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.candidateAssets
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/**
 * The permanent Asset Blacklist manager (design §14 U-51, mirror cycle 50):
 * the bridge side of Firestorm's "could never go back" hiding pair.
 *
 * Hiding is TWO mechanisms (F289.1): session-only temporary derender,
 * keyed by object instance UUID and held in the core's in-memory
 * [app.linkpoint.core.scene.DerenderStore], plus this permanent Asset
 * Blacklist, keyed by asset UUID, persisted per account so a re-rezzed
 * copy of a blacklisted asset stays hidden across relogs. The core owns
 * the in-memory set and its line format (`# linkpoint-asset-blacklist
 * v1`, one asset UUID per line, sorted); this file is the shell that
 * owns the per-account file next to the app (the OmnifilterStore /
 * LanguagePicker pattern — same slug, same home), loads it into the
 * session after login, and saves it whenever the set changes.
 *
 * WINUI 3 POSITION: the native shell has no search home yet — this
 * panel (and the Area Search tab's Blacklist button) is the parity
 * reference for it. No second UI is built here. UNVERIFIED-ON-WINDOWS
 * until Joe runs it on his PC.
 */

/** The per-account blacklist file name (same slug as the other per-account stores). */
fun blacklistFileName(gridKey: String, username: String): String =
    "asset-blacklist-" + languagePreferenceSlug(gridKey, username) + ".txt"

/** The shell's default pick when the user blacklists from an Area Search hit: the core's candidate order — sculpt/mesh first, then textures, then PBR materials; a sound asset is never a candidate (blacklisting hides, it does not mute). Null when the object has no black-listable asset. */
fun firstBlacklistCandidate(obj: SimObject): Uuid? = candidateAssets(obj).firstOrNull()

object AssetBlacklistStore {
    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun blacklistFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, blacklistFileName(gridKey, username))

    /** The raw file text (null when missing/unreadable — the normal first-run state, an empty set). */
    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { blacklistFile(gridKey, username, dir).readText() }.getOrNull()

    /** Load the per-account file into the session (after login). A missing file leaves the session's set untouched — it starts empty. */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        val text = readText(gridKey, username, dir) ?: return
        session.loadAssetBlacklist(text)
    }

    /** Save the session's current set to the per-account file (whenever the set changes). */
    fun save(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(blacklistFile(gridKey, username, dir), session.assetBlacklistText()) }
    }
}

/**
 * The Asset Blacklist manager panel: the session's blacklisted asset
 * ids, with an Unblacklist button for the selected one. The list is a
 * live read of the session's set ([ViewerSession.blacklistedAssets]);
 * [refresh] re-reads it after the file load at login or after a
 * blacklist action in the Area Search tab.
 */
class AssetBlacklistPanel(
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val onStatus: (String) -> Unit = {},
) : JPanel(BorderLayout()) {

    private val unblacklistButton = JButton(PcStrings.desktop("Unblacklist"))
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val listModel = DefaultListModel<String>()
    private val assetList = JList(listModel)
    private val statusLabel = JLabel(PcStrings.desktop("Assets hidden everywhere they appear, across relogs."))

    private var assets: List<Uuid> = emptyList()

    init {
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT))
        buttons.add(unblacklistButton)
        buttons.add(refreshButton)
        add(buttons, BorderLayout.NORTH)
        assetList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        add(JScrollPane(assetList), BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        unblacklistButton.isEnabled = false
        assetList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                unblacklistButton.isEnabled = assetList.selectedIndex in assets.indices
            }
        }
        unblacklistButton.addActionListener {
            val id = assets.getOrNull(assetList.selectedIndex) ?: return@addActionListener
            session.unblacklistAsset(id)
            AssetBlacklistStore.save(session, gridKey, username)
            refresh()
            onStatus("Removed $id from the Asset Blacklist")
        }
        refreshButton.addActionListener { refresh() }
        refresh()
    }

    /** Re-read the session's set into the list. */
    fun refresh() {
        val selected = assets.getOrNull(assetList.selectedIndex)
        assets = session.blacklistedAssets()
        SwingUtilities.invokeLater {
            listModel.clear()
            assets.forEach { listModel.addElement(it.toString()) }
            statusLabel.text = when {
                assets.isEmpty() -> "No assets blacklisted — blacklisted assets stay hidden everywhere they appear."
                else -> "${assets.size} blacklisted asset(s). Objects made of them stay hidden."
            }
            if (selected != null) {
                val idx = assets.indexOf(selected)
                if (idx >= 0) assetList.selectedIndex = idx
            }
            unblacklistButton.isEnabled = assetList.selectedIndex in assets.indices
        }
    }
}
