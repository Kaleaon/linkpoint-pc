package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeCellRenderer
import javax.swing.tree.DefaultTreeModel

/**
 * O4 new-code panels (modernization pass 3, 2026-12-04): the eight
 * registry panels that had no docked presence at all — Notices,
 * Teleport, Objects, Parcel, Outfits, Cache, Diagnostics, Offline
 * Grid, Grid Console — plus the asset_upload registry resolution.
 *
 * Every line these panels show comes from a live bridge/core surface
 * (scene snapshot, parcel flow, wearables flow, inventory state,
 * diagnostics values, the on-disk log). Where the core has no surface
 * the panel says so in the established honest wording — nothing here
 * fabricates data. The line builders are pure so the selftest pins
 * them without a window; [PcInfoPanel] is the one shared Swing host.
 */

// ---------------------------------------------------------------------------
// Pure line builders
// ---------------------------------------------------------------------------

/** Kind label for a scene object's pcode (official PCode table). */
fun objectKindLabel(pcode: Int): String = when (pcode) {
    PCode.PRIM -> "Prim"
    PCode.AVATAR -> "Avatar"
    PCode.GRASS -> "Grass"
    PCode.NEW_TREE, PCode.TREE -> "Tree"
    PCode.PARTICLE_SYSTEM -> "Particles"
    else -> "Object ($pcode)"
}

/** Objects panel (1060): the region's scene objects, roots first. */
fun objectsPanelLines(objects: List<SimObject>): List<String> {
    if (objects.isEmpty()) return listOf(
        "OBJECTS · 1060",
        "No objects have arrived from the simulator yet.",
        "Objects appear here as the region sends them — nothing is estimated.",
    )
    val roots = objects.filter { it.parentId == 0L }
    val lines = mutableListOf(
        "OBJECTS · 1060",
        "${objects.size} objects in this region (${roots.size} root objects).",
    )
    for (o in objects.sortedWith(compareBy({ it.parentId != 0L }, { it.localId })).take(200)) {
        val p = o.position
        lines += "#${o.localId} ${objectKindLabel(o.pcode)} at " +
            "${"%.1f".format(p.x)}, ${"%.1f".format(p.y)}, ${"%.1f".format(p.z)}" +
            if (o.parentId != 0L) " (child of #${o.parentId})" else ""
    }
    if (objects.size > 200) lines += "… and ${objects.size - 200} more (list capped at 200)."
    return lines
}

/** Parcel panel (1050): the parcel under the avatar, from the core flow. */
fun parcelPanelLines(parcel: ParcelInfo?, regionName: String): List<String> {
    if (parcel == null) return listOf(
        "PARCEL · 1050",
        "Region: ${regionName.ifBlank { "not connected" }}",
        "Parcel information has not arrived yet — the simulator sends it on region entry.",
    )
    return listOf(
        "PARCEL · 1050",
        "Region: ${regionName.ifBlank { "not connected" }}",
        "Name: ${parcel.name.ifBlank { "—" }}",
        "Description: ${parcel.description.ifBlank { "—" }}",
        "Area: ${parcel.areaSqm} m²",
        "Prims: ${parcel.totalPrims?.toString() ?: "—"} / ${parcel.maxPrims?.toString() ?: "—"}",
        "Owner: ${parcel.ownerId?.toString() ?: if (parcel.isGroupOwned) "Group-owned" else "—"}",
        "Music: ${parcel.musicUrl.ifBlank { "—" }}",
        "Media: ${parcel.mediaUrl.ifBlank { "—" }}",
    )
}

/** Outfits panel (3020): worn wearables + saved outfit folders. */
fun outfitsPanelLines(
    wearables: List<WearableEntry>,
    inventory: InventoryState,
    itemNames: Map<app.linkpoint.base.Uuid, String>,
): List<String> {
    val lines = mutableListOf("OUTFITS · 3020", "WORN — ${wearables.size} wearable(s) on now:")
    if (wearables.isEmpty()) lines += "  (wearables have not arrived yet)"
    for (w in wearables) {
        lines += "  ${itemNames[w.itemId] ?: w.itemId.toString()}"
    }
    val outfitsRoot = inventory.folders.values.firstOrNull { it.name.equals("My Outfits", ignoreCase = true) }
    val saved = outfitsRoot?.let { root -> inventory.children(root.id) } ?: emptyList()
    lines += "SAVED — ${saved.size} outfit folder(s) under My Outfits:"
    for (f in saved) lines += "  ${f.name}"
    if (outfitsRoot == null) {
        lines += "  (the My Outfits folder has not been fetched — open Inventory to load it)"
    }
    lines += "Wearing a saved outfit is not wired in the bridge yet — this panel is read-only."
    return lines
}

/** Offline Grid / Offline Companion Hub summary lines (5030). */
fun offlineGridLines(
    gridKey: String,
    regionName: String,
    connected: Boolean,
    cachedChatLines: Int? = null,
    cachedLandmarks: Int? = null,
    cachedOutfits: Int? = null,
): List<String> = buildList {
    add("OFFLINE GRID · 5030")
    add(
        if (connected) "Status: connected to $gridKey${if (regionName.isNotBlank()) " — $regionName" else ""}."
        else "Status: not connected.",
    )
    add(
        "When a grid is unreachable the login window stays up and names the failure — " +
            "there is no separate offline world in the bridge, and this panel does not invent one.",
    )
    add("Saved login profiles and grids live on the login window (LOGIN · 4010).")
    if (cachedChatLines != null || cachedLandmarks != null || cachedOutfits != null) {
        add(
            "Offline Companion Hub cache: ${cachedChatLines ?: 0} chat log lines, " +
                "${cachedLandmarks ?: 0} landmarks, ${cachedOutfits ?: 0} outfits.",
        )
    }
}

/** Grid Console panel (5040) lines, per o4-grid-console-panel-spec.md:
 *  diagnostics values + session state + capability names + log tail.
 *  Capability URLs are never shown (spec R-11). */
fun gridConsoleLines(
    diagnostics: List<String>,
    sessionState: String,
    capabilityNames: List<String>,
    logTail: List<String>,
): List<String> {
    val lines = mutableListOf("GRID CONSOLE · 5040")
    lines += diagnostics
    lines += "Session: $sessionState"
    lines += if (capabilityNames.isEmpty()) {
        "Capabilities: none granted yet."
    } else {
        "Capabilities (${capabilityNames.size}): ${capabilityNames.sorted().joinToString(", ")}"
    }
    lines += "EventQueue: " + if (capabilityNames.any { it.equals("EventQueueGet", ignoreCase = true) }) {
        "cap present · health unknown (the core exposes no EventQueue health flow)"
    } else {
        "cap not granted"
    }
    lines += "— Log tail —"
    lines += logTail.ifEmpty { listOf("(log is empty)") }
    lines += "Server commands are NOT CONNECTED — the bridge has no RemoteAdmin or " +
        "simulator-console transport, so no command is sent from here."
    return lines
}

/** Notices panel (2040) lines for the standalone extraction: the
 *  merged summaries across every group, newest first (the per-group
 *  interactive list stays in the Groups panel, which owns selection). */
fun noticesPanelLines(summaries: List<String>): List<String> =
    listOf("NOTICES · 2040") +
        if (summaries.isEmpty()) {
            listOf("No group notices have arrived yet. Open a group in the Groups panel to fetch its notices.")
        } else {
            summaries
        }

// ---------------------------------------------------------------------------
// Swing hosts
// ---------------------------------------------------------------------------

/**
 * The shared read-only panel host for the O4 info panels: a text area
 * fed by [linesProvider] plus a Refresh button. [refresh] re-reads the
 * provider — callers wire it to open/refresh actions; nothing polls.
 */
class PcInfoPanel(
    private val linesProvider: () -> List<String>,
) : JPanel(BorderLayout()) {
    private val area = JTextArea()

    init {
        area.isEditable = false
        area.lineWrap = true
        area.wrapStyleWord = true
        add(JScrollPane(area), BorderLayout.CENTER)
        val bar = JPanel(FlowLayout(FlowLayout.RIGHT))
        val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
        refreshButton.addActionListener { refresh() }
        bar.add(refreshButton)
        add(bar, BorderLayout.SOUTH)
        refresh()
    }

    fun refresh() {
        area.text = linesProvider().joinToString("\n")
        area.caretPosition = 0
    }
}

/**
 * Interactive Parcel panel (1050): displays parcel metadata plus Music
 * Play/Stop, Copy Music URL, stream Now Playing readout, Open Media in
 * Browser / Copy Media URL actions, and (when a [PcParcelAudioPlayer] is
 * attached) full `libvlc` parcel audio controls (Play/Pause/Stop/Reconnect,
 * Volume, Mute, Custom Radio URL, and `MediaUserOverride` controls).
 */
class PcParcelPanel(
    private val parcelProvider: () -> ParcelInfo?,
    private val regionProvider: () -> String,
    private val musicSnapshotProvider: () -> ParcelMusicSnapshot = { ParcelMusicSnapshot() },
    private val onPlayMusic: (String) -> Unit = {},
    private val onStopMusic: () -> Unit = {},
    private val onOpenMediaUrl: (java.net.URI) -> Unit = { uri -> openExternalBrowser(uri) },
    private val onCopyText: (String) -> Unit = { text -> copyToClipboard(text) },
    private val onStatus: (String) -> Unit = {},
    private val audioPlayer: PcParcelAudioPlayer? = null,
    private val onCustomUrlSaved: (String) -> Unit = {},
    private val onVolumeChanged: (Int) -> Unit = {},
) : JPanel(BorderLayout(0, 6)) {

    private val area = JTextArea()
    private val musicPlayStopButton = JButton(PcStrings.desktop("Play Music"))
    private val copyMusicUrlButton = JButton(PcStrings.desktop("Copy Music URL"))
    private val openMediaButton = JButton(PcStrings.desktop("Open Media in Browser"))
    private val copyMediaUrlButton = JButton(PcStrings.desktop("Copy Media URL"))
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val streamStatusLabel = SwingSafeText.plainLabel("Music: idle")

    private val nowPlayingLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("Now Playing: —"))).apply {
        font = font.deriveFont(Font.BOLD)
    }
    private val libvlcStatusLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("Stream: IDLE")))
    private val playButton = JButton(PcStrings.desktop("Play"))
    private val pauseButton = JButton(PcStrings.desktop("Pause"))
    private val stopButton = JButton(PcStrings.desktop("Stop"))
    private val reconnectButton = JButton(PcStrings.desktop("Reconnect"))
    private val muteButton = JButton(PcStrings.desktop("Mute"))
    private val volumeSlider = javax.swing.JSlider(0, 100, audioPlayer?.state?.value?.musicVolume ?: 70).apply {
        preferredSize = Dimension(110, 24)
    }
    private val volumeValueLabel = JLabel("${audioPlayer?.state?.value?.musicVolume ?: 70}%")
    private val customUrlField = JTextField(audioPlayer?.state?.value?.customMusicUrl.orEmpty(), 28)
    private val setCustomUrlButton = JButton(PcStrings.desktop("Play Custom URL"))
    private val clearCustomUrlButton = JButton(PcStrings.desktop("Clear"))
    private val mediaStatusLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("Parcel audio media: none")))
    private val mediaToggleButton = JButton(PcStrings.desktop("Play Media"))
    private val mediaResetOverrideButton = JButton(PcStrings.desktop("Follow Simulator"))
    private val runtimeNoticeLabel = SwingSafeText.disableHtml(JLabel(""))

    init {
        area.isEditable = false
        area.lineWrap = true
        area.wrapStyleWord = true
        add(JScrollPane(area), BorderLayout.CENTER)

        val south = JPanel()
        south.layout = BoxLayout(south, BoxLayout.Y_AXIS)
        south.border = BorderFactory.createEmptyBorder(4, 6, 4, 6)

        if (audioPlayer != null) {
            val controls = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                alignmentX = LEFT_ALIGNMENT
                border = BorderFactory.createTitledBorder(PcStrings.desktop("Parcel Audio & Radio"))
            }
            fun fullWidthRow(label: JLabel): JPanel = JPanel(BorderLayout()).apply {
                border = BorderFactory.createEmptyBorder(2, 6, 2, 6)
                add(label, BorderLayout.CENTER)
            }
            controls.add(fullWidthRow(nowPlayingLabel))
            controls.add(fullWidthRow(libvlcStatusLabel))
            controls.add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                add(playButton)
                add(pauseButton)
                add(stopButton)
                add(reconnectButton)
                add(muteButton)
                add(JLabel(PcStrings.desktop("Vol:")))
                add(volumeSlider)
                add(volumeValueLabel)
            })
            controls.add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                add(JLabel(PcStrings.desktop("Custom radio URL:")))
                add(customUrlField)
                add(setCustomUrlButton)
                add(clearCustomUrlButton)
            })
            controls.add(fullWidthRow(mediaStatusLabel))
            controls.add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                add(mediaToggleButton)
                add(mediaResetOverrideButton)
            })
            controls.add(fullWidthRow(runtimeNoticeLabel))
            south.add(controls)

            playButton.addActionListener { audioPlayer.playMusic(); refresh() }
            pauseButton.addActionListener { audioPlayer.pauseMusic(); refresh() }
            stopButton.addActionListener { audioPlayer.stopMusic(); refresh() }
            reconnectButton.addActionListener { audioPlayer.reconnectMusic(); refresh() }
            muteButton.addActionListener {
                val nextMuted = !audioPlayer.state.value.musicMuted
                audioPlayer.setMuted(nextMuted)
                refresh()
            }
            volumeSlider.addChangeListener {
                val vol = volumeSlider.value
                volumeValueLabel.text = "$vol%"
                audioPlayer.setVolume(vol)
                if (!volumeSlider.valueIsAdjusting) onVolumeChanged(vol)
            }
            setCustomUrlButton.addActionListener {
                val url = customUrlField.text.trim()
                audioPlayer.setCustomMusicUrl(url)
                onCustomUrlSaved(url)
                refresh()
            }
            clearCustomUrlButton.addActionListener {
                customUrlField.text = ""
                audioPlayer.setCustomMusicUrl("")
                onCustomUrlSaved("")
                refresh()
            }
            mediaToggleButton.addActionListener { audioPlayer.toggleMediaPlayback(); refresh() }
            mediaResetOverrideButton.addActionListener {
                audioPlayer.setMediaOverride(MediaUserOverride.FOLLOW_SIMULATOR)
                refresh()
            }
        }

        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        statusRow.alignmentX = LEFT_ALIGNMENT
        statusRow.add(streamStatusLabel)
        south.add(statusRow)

        val musicRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        musicRow.alignmentX = LEFT_ALIGNMENT
        musicRow.add(musicPlayStopButton)
        musicRow.add(copyMusicUrlButton)
        south.add(musicRow)

        val mediaRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        mediaRow.alignmentX = LEFT_ALIGNMENT
        mediaRow.add(openMediaButton)
        mediaRow.add(copyMediaUrlButton)
        mediaRow.add(refreshButton)
        south.add(mediaRow)

        add(south, BorderLayout.SOUTH)

        musicPlayStopButton.addActionListener {
            val snap = musicSnapshotProvider()
            val active = snap.state == ParcelMusicState.PLAYING ||
                snap.state == ParcelMusicState.CONNECTING ||
                snap.state == ParcelMusicState.BUFFERING ||
                snap.state == ParcelMusicState.RECONNECTING
            if (active) {
                onStopMusic()
            } else {
                val url = parcelProvider()?.musicUrl?.trim().orEmpty()
                if (StreamUrlValidator.isValid(url)) {
                    onPlayMusic(url)
                } else {
                    onStatus("Parcel music URL is missing or not an HTTP/HTTPS stream.")
                }
            }
            refresh()
        }

        copyMusicUrlButton.addActionListener {
            val url = parcelProvider()?.musicUrl?.trim().orEmpty()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus("Copied parcel music URL to clipboard.")
            }
        }

        openMediaButton.addActionListener {
            val url = parcelProvider()?.mediaUrl?.trim().orEmpty()
            val validated = StreamUrlValidator.validate(url)
            if (validated.isSuccess) {
                onOpenMediaUrl(validated.getOrThrow())
                onStatus("Opening parcel media URL in browser…")
            } else {
                onStatus("Blocked parcel media URL: ${validated.exceptionOrNull()?.message ?: "invalid URL"}")
            }
        }

        copyMediaUrlButton.addActionListener {
            val url = parcelProvider()?.mediaUrl?.trim().orEmpty()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus("Copied parcel media URL to clipboard.")
            }
        }

        refreshButton.addActionListener { refresh() }
        refresh()
    }

    fun refresh() {
        val parcel = parcelProvider()
        val region = regionProvider()
        val snap = musicSnapshotProvider()
        val lines = parcelPanelLines(parcel, region).toMutableList()
        if (snap.displayTitle.isNotBlank()) {
            lines += "Now playing: ${snap.displayTitle}"
        }
        area.text = lines.joinToString("\n")
        area.caretPosition = 0

        val musicUrl = parcel?.musicUrl?.trim().orEmpty()
        val validMusic = StreamUrlValidator.isValid(musicUrl)
        val active = snap.state == ParcelMusicState.PLAYING ||
            snap.state == ParcelMusicState.CONNECTING ||
            snap.state == ParcelMusicState.BUFFERING ||
            snap.state == ParcelMusicState.RECONNECTING
        musicPlayStopButton.text = if (active) "Stop Music" else "Play Music"
        musicPlayStopButton.isEnabled = active || validMusic
        musicPlayStopButton.toolTipText = when {
            active -> "Stop parcel music stream"
            validMusic -> "Play parcel music stream: $musicUrl"
            musicUrl.isBlank() -> "This parcel has no music stream URL"
            else -> "Blocked non-HTTP(S) music URL"
        }
        copyMusicUrlButton.isEnabled = musicUrl.isNotEmpty()

        val mediaUrl = parcel?.mediaUrl?.trim().orEmpty()
        val validMedia = StreamUrlValidator.isValid(mediaUrl)
        openMediaButton.isEnabled = validMedia
        openMediaButton.toolTipText = when {
            validMedia -> "Open parcel media URL in your system browser"
            mediaUrl.isBlank() -> "This parcel has no media URL"
            else -> "Blocked non-HTTP(S) media URL"
        }
        copyMediaUrlButton.isEnabled = mediaUrl.isNotEmpty()

        streamStatusLabel.text = formatStreamStatus(snap)
        streamStatusLabel.toolTipText = snap.displayTitle.takeIf { it.isNotBlank() } ?: snap.errorMessage.takeIf { it.isNotBlank() }

        val player = audioPlayer ?: return
        val st = player.state.value
        val banner = st.nowPlayingBanner
        val stationBitrate = st.musicMeta.bitrateKbps?.let { " ($it kbps)" }.orEmpty()
        nowPlayingLabel.text = "Now Playing: ${banner ?: "—"}$stationBitrate"
        nowPlayingLabel.toolTipText = nowPlayingLabel.text
        val urlSummary = st.activeMusicUrl?.ifBlank { null } ?: "none"
        val msgSuffix = st.musicMessage?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
        libvlcStatusLabel.text = "Stream [${st.music.name}]: $urlSummary$msgSuffix"
        libvlcStatusLabel.toolTipText = libvlcStatusLabel.text
        muteButton.text = if (st.musicMuted) "Unmute" else "Mute"
        if (!volumeSlider.valueIsAdjusting && volumeSlider.value != st.musicVolume) {
            volumeSlider.value = st.musicVolume
            volumeValueLabel.text = "${st.musicVolume}%"
        }

        val audioMedia = st.media?.takeIf { it.isAudioOnly && it.url.isNotBlank() }
        if (audioMedia == null) {
            mediaStatusLabel.text = "Parcel audio media: none"
            mediaStatusLabel.toolTipText = mediaStatusLabel.text
            mediaToggleButton.isEnabled = false
            mediaResetOverrideButton.isEnabled = false
        } else {
            val overrideText = when (st.mediaOverride) {
                MediaUserOverride.FOLLOW_SIMULATOR -> "following simulator"
                MediaUserOverride.FORCE_PLAY -> "forced play"
                MediaUserOverride.FORCE_STOP -> "stopped by resident"
            }
            val mediaMsg = st.mediaMessage?.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            mediaStatusLabel.text = "Parcel media [${st.mediaStatus.name} · $overrideText]: ${audioMedia.url}$mediaMsg"
            mediaStatusLabel.toolTipText = mediaStatusLabel.text
            mediaToggleButton.isEnabled = true
            mediaToggleButton.text = if (st.isMediaPlaying) "Stop Media" else "Play Media"
            mediaResetOverrideButton.isEnabled = st.mediaOverride != MediaUserOverride.FOLLOW_SIMULATOR
        }

        val notice = st.runtimeNotice
        runtimeNoticeLabel.isVisible = !notice.isNullOrBlank()
        runtimeNoticeLabel.text = notice ?: ""
        runtimeNoticeLabel.toolTipText = notice
    }

    /** Exposed for headless selftest assertions. */
    val playStopButtonForTest: JButton get() = musicPlayStopButton
    val copyMusicButtonForTest: JButton get() = copyMusicUrlButton
    val openMediaButtonForTest: JButton get() = openMediaButton
    val streamStatusLabelForTest: JLabel get() = streamStatusLabel

    companion object {
        fun formatStreamStatus(snap: ParcelMusicSnapshot): String = when (snap.state) {
            ParcelMusicState.PLAYING ->
                if (snap.displayTitle.isNotBlank()) "Playing: ${snap.displayTitle}" else "Playing parcel music"
            ParcelMusicState.CONNECTING -> "Connecting to parcel music stream…"
            ParcelMusicState.BUFFERING -> "Buffering parcel music stream…"
            ParcelMusicState.RECONNECTING -> "Reconnecting (attempt ${snap.retryAttempt}/${ParcelMusicPlayer.MAX_RECONNECT_ATTEMPTS})…"
            ParcelMusicState.PAUSED -> "Music paused"
            ParcelMusicState.ERROR -> "Music error: ${snap.errorMessage.ifBlank { "stream unavailable" }}"
            ParcelMusicState.STOPPED -> if (snap.url.isNotBlank()) "Music stopped" else "Music: none"
        }

        private fun copyToClipboard(text: String) {
            runCatching {
                val sel = java.awt.datatransfer.StringSelection(text)
                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(sel, null)
            }
        }

        private fun openExternalBrowser(uri: java.net.URI) {
            Thread({
                runCatching {
                    if (java.awt.Desktop.isDesktopSupported()) {
                        val desktop = java.awt.Desktop.getDesktop()
                        if (desktop.isSupported(java.awt.Desktop.Action.BROWSE)) {
                            desktop.browse(uri)
                        }
                    }
                }.onFailure { e ->
                    AppLog.error("parcel panel: failed to open media URL in browser", e)
                }
            }, "linkpoint-open-media-browser").apply { isDaemon = true }.start()
        }
    }
}

/**
 * Honest asset streaming diagnostics rows (U-69, AssetStreaming.kt):
 * renders [StreamingSnapshot] counts/bytes/budget/top-waiting and
 * [StreamingCapabilities.m2] status rows. Displays dashes ("—") before
 * live data arrives and never fabricates rates or ETAs.
 */
fun streamingDiagnosticsLines(
    snapshot: StreamingSnapshot,
    capabilities: StreamingCapabilities = StreamingCapabilities.m2(),
): List<String> {
    val lines = mutableListOf(
        "$STREAMING_CARD_TAG $STREAMING_CARD_TITLE",
    )
    snapshot.gateLine()?.let { lines += "  Gate: $it" }
    val suppressed = snapshot.noAssetFetch
    lines += "  Pending textures: ${if (suppressed) "—" else snapshot.displayCount(snapshot.texturesPending)}"
    lines += "  Pending meshes: ${if (suppressed) "—" else snapshot.displayCount(snapshot.meshesPending)}"
    lines += "  Pending materials: ${if (suppressed) "—" else snapshot.displayCount(snapshot.materialsPending)}"
    lines += "  Pending sculpts: ${if (suppressed) "—" else snapshot.displayCount(snapshot.sculptsPending)}"
    lines += "  Session bytes downloaded: ${snapshot.displayBytes()}"
    lines += "  Top waiting: ${snapshot.displayTopWaiting()}"
    lines += "  Frame budget (ms): ${snapshot.displayBudgetMs()} — $STREAMING_BUDGET_NOT_CONNECTED_LINE"
    lines += "  On-demand in flight: ${snapshot.displayCount(snapshot.onDemandInFlight)} / cap ${snapshot.onDemandCap}"
    lines += "  Note: $STREAMING_ON_DEMAND_HONEST_LIMIT"
    lines += "  Capabilities: ${streamingCapabilitiesJson(capabilities)}"
    return lines
}

/**
 * Places & Teleport hub panel (desktop parity with Android `PlacesDrawer.kt`):
 * - Navigation bar: Back, Forward, Destination SLurl/region field, Teleport, Home, Set Home.
 * - Mounted [TeleportPanel.Controller] progress strip.
 * - Four tabs:
 *   1. Favorites (Add Current Location, Teleport, Remove)
 *   2. Landmarks (searchable hierarchical folder tree backed by `ViewerSession.inventory`,
 *      Save Landmark Here, Create Folder, Rename, Edit Description, Move, Delete to Trash,
 *      Pin to Favorites, Teleport, with Library read-only and RLVa inventory lock guards)
 *   3. History (grouped into Today, Yesterday, and Earlier buckets with keyboard & double-click teleport)
 *   4. Destinations (per-grid isolated WebView2 Destination Guide via [PcGridWebViewStorageManager])
 */
class PcTeleportPanel(
    private val coordinator: TeleportNavigationCoordinator,
    private val currentRegion: () -> String,
    private val landmarksProvider: () -> List<InventoryItem> = { emptyList() },
    private val onStatus: (String) -> Unit = {},
    private val session: ViewerSession? = null,
    private val dirClient: PcDirectoryAndPlacesClient? = null,
    private val inventoryProvider: () -> InventoryState = { session?.inventory?.value ?: InventoryState() },
    private val libraryRootIdProvider: () -> Uuid? = { null },
    private val canMutateInventory: () -> Boolean = { true },
    private val webViewStorage: PcGridWebViewStorageManager? = null,
    private val gridKey: String = PcGridWebViewStorageManager.DEFAULT_GRID_KEY,
    private val gridLabel: String = gridKey,
    private val loginRaw: Map<String, Any?> = emptyMap(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : JPanel(BorderLayout(0, 6)) {

    constructor(
        currentRegion: () -> String,
        tracker: TeleportSessionTracker,
        controller: TeleportPanel.Controller,
        onStartTarget: (TeleportPanel.SlurlTeleportTarget, Long) -> Unit,
        onStartHome: (Long) -> Unit,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        coordinator = TeleportNavigationCoordinator(
            isConnected = { true },
            currentLocationProvider = { null },
            dispatchTeleport = { region, x, y, z, _ ->
                val target = TeleportPanel.SlurlTeleportTarget(region, x.toInt(), y.toInt(), z.toInt())
                onStartTarget(target, tracker.current?.attemptId ?: 0L)
            },
            dispatchTeleportHome = { _ ->
                onStartHome(tracker.current?.attemptId ?: 0L)
            },
            clock = clock,
            tracker = tracker,
            controller = controller,
        ),
        currentRegion = currentRegion,
        clock = clock,
    )

    private sealed class HistoryRow {
        data class Header(val title: String) : HistoryRow() {
            override fun toString(): String = "— $title —"
        }

        data class Entry(val location: TeleportLocation) : HistoryRow() {
            override fun toString(): String = location.toDisplayLabel()
        }
    }

    private data class FolderChoice(val folder: InventoryFolder) {
        override fun toString(): String = folder.name
    }

    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var connected: Boolean = true

    private val backButton = JButton(PcStrings.desktop("Back"))
    private val forwardButton = JButton(PcStrings.desktop("Forward"))
    private val regionField = PcAccessibleControls.accessibleTextField("Destination", columns = 24).apply {
        toolTipText = PcStrings.desktop("Region name, Region/x/y/z, secondlife:// or hop:// SLurl")
    }
    private val goButton = JButton(PcStrings.base("screen.teleport"))
    private val homeButton = JButton(PcStrings.base("teleport.teleport_home"))
    private val setHomeButton = JButton(PcStrings.desktop("Set Home"))

    // Mounted TeleportPanel.Controller progress strip
    private val progressCard = JPanel(BorderLayout(6, 4)).apply {
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createTitledBorder(PcStrings.desktop("Teleport progress")),
            BorderFactory.createEmptyBorder(4, 6, 4, 6),
        )
        isVisible = false
    }
    private val phaseHeadingLabel = JLabel("")
    private val progressDestinationLabel = JLabel("")
    private val progressStatusLabel = JLabel("")
    private val progressErrorLabel = JLabel("").apply {
        foreground = PcTheme.chatTextColor(PcTheme.colors.err)
        font = font.deriveFont(Font.BOLD)
    }
    private val retryReasonLabel = JLabel("").apply {
        foreground = PcTheme.colors.ink2
        isVisible = false
    }
    private val progressBar = JProgressBar(0, 100).apply { isStringPainted = true }
    private val elapsedLabel = JLabel("")
    private val attemptLabel = JLabel("")
    private val cancelButton = JButton(PcStrings.base("common.cancel"))
    private val retryButton = JButton(PcStrings.base("common.retry"))
    private val dismissButton = JButton(PcStrings.desktop("Dismiss"))

    // Tab container
    private val centerTabs = JTabbedPane()

    val tabCountForTest: Int get() = centerTabs.tabCount
    val setHomeButtonForTest: JButton get() = setHomeButton

    // Favorites list
    private val favoritesModel = DefaultListModel<String>()
    private val favoritesList = JList(favoritesModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    private val addFavoriteButton = JButton(PcStrings.desktop("Add Current Location"))
    private val favoriteTeleportButton = JButton(PcStrings.base("screen.teleport"))
    private val removeFavoriteButton = JButton(PcStrings.shell("shell_more_remove"))
    private var displayedFavorites: List<TeleportLocation> = emptyList()

    // Landmarks hierarchical folder tree
    private val landmarkSearchField = PcAccessibleControls.accessibleTextField("Filter landmarks", columns = 18)
    private val landmarkTreeRoot = DefaultMutableTreeNode(PcStrings.desktop("Landmarks"))
    private val landmarkTreeModel = DefaultTreeModel(landmarkTreeRoot)
    private val landmarkTree = JTree(landmarkTreeModel).apply {
        isRootVisible = false
        showsRootHandles = true
        cellRenderer = object : DefaultTreeCellRenderer() {
            override fun getTreeCellRendererComponent(
                tree: JTree,
                value: Any?,
                sel: Boolean,
                expanded: Boolean,
                leaf: Boolean,
                row: Int,
                hasFocus: Boolean,
            ): Component {
                val c = super.getTreeCellRendererComponent(tree, value, sel, expanded, leaf, row, hasFocus)
                val node = value as? DefaultMutableTreeNode
                val data = node?.userObject as? PcPlacesLogic.LandmarkTreeNodeData
                if (data != null) {
                    text = data.displayLabel
                }
                return c
            }
        }
    }
    private val saveLandmarkHereButton = JButton(PcStrings.desktop("Save Landmark Here"))
    private val createFolderButton = JButton(PcStrings.desktop("New Folder"))
    private val renameLandmarkButton = JButton(PcStrings.desktop("Rename"))
    private val editDescButton = JButton(PcStrings.desktop("Edit Description"))
    private val moveLandmarkButton = JButton(PcStrings.desktop("Move"))
    private val deleteLandmarkButton = JButton(PcStrings.desktop("Delete"))
    private val pinLandmarkButton = JButton(PcStrings.desktop("Pin to Favorites"))
    private val refreshLandmarksButton = JButton(PcStrings.base("common.refresh"))
    private val landmarkTeleportButton = JButton(PcStrings.base("screen.teleport"))

    // Date-bucketed History list
    private val historyModel = DefaultListModel<HistoryRow>()
    private val historyList = JList(historyModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>,
                value: Any?,
                index: Int,
                isSelected: Boolean,
                cellHasFocus: Boolean,
            ): Component {
                val isHeader = value is HistoryRow.Header
                val c = super.getListCellRendererComponent(
                    list,
                    value,
                    index,
                    if (isHeader) false else isSelected,
                    if (isHeader) false else cellHasFocus,
                )
                if (isHeader) {
                    font = font.deriveFont(Font.BOLD)
                    foreground = PcTheme.colors.ink2
                }
                return c
            }
        }
    }
    private val historyTeleportButton = JButton(PcStrings.base("screen.teleport"))

    // Destinations Guide tab
    private val ownedWebViewStorage: PcGridWebViewStorageManager =
        webViewStorage ?: PcGridWebViewStorageManager(initialGridKey = gridKey)
    private val destinationsPane: PcDestinationsGuidePane = PcDestinationsGuidePane(
        gridKey = gridKey,
        gridLabel = gridLabel,
        initialUrl = PcPlacesLogic.destinationsUrlForGrid(gridKey, loginRaw),
        storageManager = ownedWebViewStorage,
        onSlurlTeleport = { slurl -> coordinator.teleportToInput(slurl) },
        onStatus = { msg -> reportStatus(msg) },
    )

    private val statusLabel = JLabel("")

    private val elapsedTimer = Timer(1000) { refreshProgressView() }.apply {
        isRepeats = true
    }

    private val coordinatorListener: () -> Unit = {
        SwingUtilities.invokeLater { refreshAll() }
    }

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val north = JPanel()
        north.layout = BoxLayout(north, BoxLayout.Y_AXIS)

        val navRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        navRow.alignmentX = LEFT_ALIGNMENT
        navRow.add(backButton)
        navRow.add(forwardButton)
        navRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Destination:"), regionField))
        navRow.add(regionField)
        navRow.add(goButton)
        north.add(navRow)

        val homeRow = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        homeRow.alignmentX = LEFT_ALIGNMENT
        homeRow.add(JLabel(PcStrings.desktop("Home:")))
        homeRow.add(homeButton)
        homeRow.add(setHomeButton)
        updateSetHomeButtonState()
        north.add(homeRow)

        // Progress card layout
        val progressHeader = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0))
        phaseHeadingLabel.font = phaseHeadingLabel.font.deriveFont(Font.BOLD)
        progressHeader.add(phaseHeadingLabel)
        progressHeader.add(progressDestinationLabel)
        progressHeader.add(elapsedLabel)
        progressHeader.add(attemptLabel)
        progressCard.add(progressHeader, BorderLayout.NORTH)

        val progressBody = JPanel()
        progressBody.layout = BoxLayout(progressBody, BoxLayout.Y_AXIS)
        progressStatusLabel.alignmentX = LEFT_ALIGNMENT
        progressBar.alignmentX = LEFT_ALIGNMENT
        progressErrorLabel.alignmentX = LEFT_ALIGNMENT
        progressBody.add(progressStatusLabel)
        progressBody.add(progressBar)
        progressBody.add(progressErrorLabel)
        retryReasonLabel.alignmentX = LEFT_ALIGNMENT
        progressBody.add(retryReasonLabel)
        progressCard.add(progressBody, BorderLayout.CENTER)

        val progressActions = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        progressActions.add(cancelButton)
        progressActions.add(retryButton)
        progressActions.add(dismissButton)
        progressCard.add(progressActions, BorderLayout.SOUTH)
        progressCard.alignmentX = LEFT_ALIGNMENT
        north.add(progressCard)

        add(north, BorderLayout.NORTH)

        // Four tabs: Favorites / Landmarks / History / Destinations
        val favoritesTab = JPanel(BorderLayout(0, 4))
        favoritesTab.add(JScrollPane(favoritesList), BorderLayout.CENTER)
        val favoritesButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        favoritesButtons.add(addFavoriteButton)
        favoritesButtons.add(favoriteTeleportButton)
        favoritesButtons.add(removeFavoriteButton)
        favoritesTab.add(favoritesButtons, BorderLayout.SOUTH)
        centerTabs.addTab(PcStrings.desktop("Favorites"), favoritesTab)

        val landmarksTab = JPanel(BorderLayout(0, 4))
        val landmarksTop = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        landmarksTop.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Filter:"), landmarkSearchField))
        landmarksTop.add(landmarkSearchField)
        landmarksTop.add(saveLandmarkHereButton)
        landmarksTop.add(createFolderButton)
        landmarksTop.add(refreshLandmarksButton)
        landmarksTab.add(landmarksTop, BorderLayout.NORTH)
        landmarksTab.add(JScrollPane(landmarkTree), BorderLayout.CENTER)
        val landmarksButtons = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        landmarksButtons.add(landmarkTeleportButton)
        landmarksButtons.add(pinLandmarkButton)
        landmarksButtons.add(renameLandmarkButton)
        landmarksButtons.add(editDescButton)
        landmarksButtons.add(moveLandmarkButton)
        landmarksButtons.add(deleteLandmarkButton)
        landmarksTab.add(landmarksButtons, BorderLayout.SOUTH)
        centerTabs.addTab(PcStrings.desktop("Landmarks"), landmarksTab)

        val historyTab = JPanel(BorderLayout(0, 4))
        historyTab.add(JScrollPane(historyList), BorderLayout.CENTER)
        val historyButtons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        historyButtons.add(historyTeleportButton)
        historyTab.add(historyButtons, BorderLayout.SOUTH)
        centerTabs.addTab(PcStrings.desktop("History"), historyTab)

        centerTabs.addTab(PcStrings.desktop("Destinations"), destinationsPane)

        centerTabs.preferredSize = Dimension(560, 260)
        add(centerTabs, BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)

        // Actions
        goButton.addActionListener { submitDestination() }
        regionField.addActionListener { submitDestination() }

        backButton.addActionListener {
            val prev = coordinator.navigateBack()
            if (prev != null) {
                reportStatus("Teleporting back to ${prev.toDisplayLabel()}…")
            }
        }
        forwardButton.addActionListener {
            val next = coordinator.navigateForward()
            if (next != null) {
                reportStatus("Teleporting forward to ${next.toDisplayLabel()}…")
            }
        }
        homeButton.addActionListener {
            if (coordinator.teleportHome()) {
                reportStatus("Teleporting home…")
            } else {
                reportStatus("Not connected to Second Life.")
            }
        }
        setHomeButton.addActionListener {
            if (!connected) {
                reportStatus("Connect to a region to set Home.")
            } else if (coordinator.setHome()) {
                reportStatus("Home location set to current position.")
            } else {
                reportStatus("Could not update Home location.")
            }
        }

        cancelButton.addActionListener {
            coordinator.cancel()
            reportStatus("Teleport cancelled locally.")
        }
        retryButton.addActionListener { coordinator.retry() }
        dismissButton.addActionListener { coordinator.dismiss() }

        // History wiring (skipping section headers on keyboard nav)
        historyTeleportButton.isEnabled = false
        historyList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                historyTeleportButton.isEnabled = connected && selectedHistoryEntry() != null
            }
        }
        historyTeleportButton.addActionListener { teleportSelectedHistory() }
        historyList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) teleportSelectedHistory()
            }
        })
        historyList.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> teleportSelectedHistory()
                    KeyEvent.VK_DOWN -> selectNextHistoryEntry(1)
                    KeyEvent.VK_UP -> selectNextHistoryEntry(-1)
                }
            }
        })

        // Favorites wiring
        favoriteTeleportButton.isEnabled = false
        removeFavoriteButton.isEnabled = false
        favoritesList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                val hasSelection = favoritesList.selectedIndex in displayedFavorites.indices
                favoriteTeleportButton.isEnabled = connected && hasSelection
                removeFavoriteButton.isEnabled = hasSelection
            }
        }
        addFavoriteButton.addActionListener {
            val saved = coordinator.addCurrentLocationToFavorites()
            if (saved != null) {
                reportStatus("Saved favorite: ${saved.toDisplayLabel()}")
            } else {
                reportStatus("Cannot save favorite — not in a region or already saved.")
            }
        }
        favoriteTeleportButton.addActionListener { teleportSelectedFavorite() }
        favoritesList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) teleportSelectedFavorite()
            }
        })
        removeFavoriteButton.addActionListener {
            val idx = favoritesList.selectedIndex
            if (idx in displayedFavorites.indices && coordinator.removeFavorite(idx)) {
                reportStatus("Favorite removed.")
            }
        }

        // Landmarks tree wiring
        landmarkSearchField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = refreshLandmarks()
            override fun removeUpdate(e: DocumentEvent?) = refreshLandmarks()
            override fun changedUpdate(e: DocumentEvent?) = refreshLandmarks()
        })
        landmarkTree.addTreeSelectionListener { updateLandmarkButtons() }
        landmarkTree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) teleportSelectedLandmark()
            }
        })
        refreshLandmarksButton.addActionListener { refreshLandmarks() }
        landmarkTeleportButton.addActionListener { teleportSelectedLandmark() }
        saveLandmarkHereButton.addActionListener { promptSaveLandmarkHere() }
        createFolderButton.addActionListener { promptCreateLandmarkFolder() }
        renameLandmarkButton.addActionListener { promptRenameSelectedLandmarkOrFolder() }
        editDescButton.addActionListener { promptEditSelectedLandmarkDescription() }
        moveLandmarkButton.addActionListener { promptMoveSelectedLandmark() }
        deleteLandmarkButton.addActionListener { deleteSelectedLandmarkToTrash() }
        pinLandmarkButton.addActionListener { pinSelectedLandmarkToFavorites() }

        coordinator.addListener(coordinatorListener)
        refreshLandmarks()
        refreshAll()
    }

    /** Expose tab count for verification (4 tabs: Favorites, Landmarks, History, Destinations). */
    fun tabCount(): Int = centerTabs.tabCount

    /** Expose Destinations pane for verification. */
    fun destinationsGuidePane(): PcDestinationsGuidePane = destinationsPane

    private fun updateSetHomeButtonState() {
        setHomeButton.isEnabled = connected && coordinator.canSetHome
        setHomeButton.toolTipText = when {
            !connected -> PcStrings.desktop("Connect to a region to set Home.")
            coordinator.canSetHome -> PcStrings.desktop("Set your current location as Home")
            else -> PcStrings.desktop("Set Home is unavailable.")
        }
    }

    private fun selectedHistoryEntry(): TeleportLocation? =
        (historyList.selectedValue as? HistoryRow.Entry)?.location

    private fun selectNextHistoryEntry(delta: Int) {
        val size = historyModel.size()
        if (size == 0) return
        var idx = historyList.selectedIndex + delta
        while (idx in 0 until size) {
            if (historyModel.getElementAt(idx) is HistoryRow.Entry) {
                historyList.selectedIndex = idx
                historyList.ensureIndexIsVisible(idx)
                return
            }
            idx += delta
        }
    }

    private fun selectedLandmarkNode(): PcPlacesLogic.LandmarkTreeNodeData? {
        val node = landmarkTree.lastSelectedPathComponent as? DefaultMutableTreeNode ?: return null
        return node.userObject as? PcPlacesLogic.LandmarkTreeNodeData
    }

    private fun updateLandmarkButtons() {
        val node = selectedLandmarkNode()
        val hasItem = node?.item != null
        val mutable = connected && canMutateInventory() && node != null && !node.isLibrary
        landmarkTeleportButton.isEnabled = connected && hasItem
        pinLandmarkButton.isEnabled = hasItem
        saveLandmarkHereButton.isEnabled = connected && canMutateInventory()
        createFolderButton.isEnabled = connected && canMutateInventory()
        renameLandmarkButton.isEnabled = mutable
        editDescButton.isEnabled = mutable && hasItem
        moveLandmarkButton.isEnabled = mutable && hasItem
        deleteLandmarkButton.isEnabled = mutable
    }

    /** Parse the destination field via [TeleportPanel.slurlTeleportTarget] and start an epoch-guarded attempt. */
    fun submitDestination(rawInput: String = regionField.text): Boolean {
        if (!connected) {
            reportStatus("Not connected to a region.")
            return false
        }
        val raw = rawInput.trim()
        if (raw.isEmpty()) {
            reportStatus("Type a region name, Region/x/y/z, or SLurl first.")
            return false
        }
        val res = coordinator.teleportToInput(raw)
        reportStatus(res.toStatusMessage())
        return res is TeleportResolution.Target
    }

    /** Enable or disable teleport launch controls and refresh controller-gated Retry state. */
    fun setConnected(isConnected: Boolean) {
        val update = {
            connected = isConnected
            regionField.isEnabled = isConnected
            goButton.isEnabled = isConnected
            homeButton.isEnabled = isConnected
            updateSetHomeButtonState()
            val tip = if (isConnected) null else "Connect to a region to teleport."
            goButton.toolTipText = tip
            homeButton.toolTipText = tip
            updateLandmarkButtons()
            refreshAll()
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    /** Re-read region name, navigation lists, and progress view on the EDT. */
    fun refresh() = refreshView()

    /** Refresh UI controls from [TeleportNavigationCoordinator] on the Swing EDT. */
    fun refreshView() {
        if (SwingUtilities.isEventDispatchThread()) {
            refreshAll()
        } else {
            SwingUtilities.invokeLater { refreshAll() }
        }
    }

    private fun teleportSelectedHistory() {
        val loc = selectedHistoryEntry() ?: return
        if (coordinator.teleportTo(loc)) {
            reportStatus("Teleporting to ${loc.toDisplayLabel()}…")
        } else {
            reportStatus("Not connected to Second Life.")
        }
    }

    private fun teleportSelectedFavorite() {
        val loc = displayedFavorites.getOrNull(favoritesList.selectedIndex) ?: return
        if (coordinator.teleportTo(loc)) {
            reportStatus("Teleporting to ${loc.toDisplayLabel()}…")
        } else {
            reportStatus("Not connected to Second Life.")
        }
    }

    private fun teleportSelectedLandmark() {
        val item = selectedLandmarkNode()?.item ?: return
        val resolved = PcPlacesLogic.resolveFavoriteLandmarkTarget(inventoryProvider(), item)
        val label = resolved.name.ifBlank { resolved.id.toString() }
        val ok = coordinator.teleportToLandmark(resolved.id, label) { result ->
            SwingUtilities.invokeLater {
                result.onFailure { e ->
                    reportStatus("Landmark teleport failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        if (ok) {
            reportStatus("Teleporting to landmark \"$label\"…")
        } else {
            reportStatus("Not connected to Second Life.")
        }
    }

    private fun requireMutableInventory(): Boolean {
        if (!connected) {
            reportStatus("Not connected to Second Life.")
            return false
        }
        if (!canMutateInventory()) {
            reportStatus(PcRlvaEngine.INVENTORY_LOCKED_MESSAGE)
            return false
        }
        return true
    }

    private fun promptSaveLandmarkHere() {
        if (!requireMutableInventory()) return
        val state = inventoryProvider()
        val libRoot = libraryRootIdProvider()
        val folders = PcPlacesLogic.writablePersonalLandmarkFolders(state, libRoot)
        if (folders.isEmpty()) {
            reportStatus("No writable personal folder is loaded yet — refresh inventory first.")
            return
        }
        val nameField = JTextField(PcPlacesLogic.sanitizeLandmarkName(currentRegion().ifBlank { "New Landmark" }), 24)
        val descField = JTextField("", 24)
        val folderCombo = JComboBox(folders.map { FolderChoice(it) }.toTypedArray())
        val form = JPanel(GridBagLayout())
        val insets = Insets(3, 6, 3, 6)
        PcAccessibleControls.accessibleFormRow(form, 0, "Name (max 63)", nameField, insets = insets)
        PcAccessibleControls.accessibleFormRow(form, 1, "Description (max 127)", descField, insets = insets)
        PcAccessibleControls.accessibleFormRow(form, 2, "Folder", folderCombo, insets = insets)

        val result = JOptionPane.showConfirmDialog(
            this,
            form,
            PcStrings.desktop("Save Landmark Here"),
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,
        )
        if (result != JOptionPane.OK_OPTION) return

        val cleanName = PcPlacesLogic.sanitizeLandmarkName(nameField.text)
        val cleanDesc = PcPlacesLogic.sanitizeLandmarkDescription(descField.text)
        val chosen = (folderCombo.selectedItem as? FolderChoice)?.folder ?: return
        if (cleanName.isEmpty()) {
            reportStatus("Landmark name cannot be blank.")
            return
        }
        if (PcPlacesLogic.isBlockedLandmarkSaveFolder(state, chosen.id, libRoot)) {
            reportStatus("Cannot save a landmark into Library, Trash, or Current Outfit.")
            return
        }
        val ok = when {
            dirClient != null -> dirClient.createLandmarkInFolder(chosen.id, cleanName, cleanDesc)
            session != null -> runCatching { session?.createLandmark(cleanName, cleanDesc) ?: false }.getOrDefault(false)
            else -> false
        }
        if (ok) {
            reportStatus("Saved landmark \"$cleanName\" in ${chosen.name}.")
        } else {
            reportStatus("Could not save landmark \"$cleanName\".")
        }
    }

    private fun promptCreateLandmarkFolder() {
        if (!requireMutableInventory()) return
        val s = session ?: run {
            reportStatus("Session unavailable.")
            return
        }
        val state = inventoryProvider()
        val libRoot = libraryRootIdProvider()
        val selectedFolder = selectedLandmarkNode()?.folder?.takeIf {
            !PcPlacesLogic.isBlockedLandmarkSaveFolder(state, it.id, libRoot)
        }
        val parentFolder = selectedFolder ?: state.folders.values.firstOrNull {
            it.typeDefault == PcPlacesLogic.FT_LANDMARK && !PcPlacesLogic.isLibraryFolder(state, it.id, libRoot)
        } ?: state.rootId?.let { state.folders[it] }
        if (parentFolder == null) {
            reportStatus("No writable parent folder loaded yet.")
            return
        }
        val rawName = JOptionPane.showInputDialog(
            this,
            "New folder name under ${parentFolder.name}:",
            PcStrings.desktop("Create Landmark Folder"),
            JOptionPane.PLAIN_MESSAGE,
        ) ?: return
        val cleanName = PcPlacesLogic.sanitizeLandmarkName(rawName)
        if (cleanName.isEmpty()) return
        panelScope.launch {
            runCatching { s.createInventoryFolder(parentFolder.id, cleanName) }
                .onSuccess {
                    SwingUtilities.invokeLater {
                        reportStatus("Created folder \"$cleanName\".")
                        refreshLandmarks()
                    }
                }
                .onFailure { err ->
                    SwingUtilities.invokeLater {
                        reportStatus("Create folder failed: ${err.message ?: err.javaClass.simpleName}")
                    }
                }
        }
    }

    private fun promptRenameSelectedLandmarkOrFolder() {
        if (!requireMutableInventory()) return
        val s = session ?: return
        val node = selectedLandmarkNode() ?: return
        if (node.isLibrary) {
            reportStatus("Library items are read-only.")
            return
        }
        val state = inventoryProvider()
        val item = node.item
        val folder = node.folder
        if (item != null) {
            val target = PcPlacesLogic.resolveFavoriteLandmarkTarget(state, item)
            if (PcPlacesLogic.isLibraryItem(state, target, libraryRootIdProvider())) {
                reportStatus("Library landmarks are read-only.")
                return
            }
            val raw = JOptionPane.showInputDialog(this, "Rename landmark:", target.name) ?: return
            val clean = PcPlacesLogic.sanitizeLandmarkName(raw)
            if (clean.isEmpty()) return
            panelScope.launch {
                runCatching { s.renameInventoryItem(target.id, clean) }
                    .onSuccess {
                        SwingUtilities.invokeLater {
                            reportStatus("Renamed landmark to \"$clean\".")
                            refreshLandmarks()
                        }
                    }
                    .onFailure { err ->
                        SwingUtilities.invokeLater {
                            reportStatus("Rename failed: ${err.message ?: err.javaClass.simpleName}")
                        }
                    }
            }
        } else if (folder != null) {
            val raw = JOptionPane.showInputDialog(this, "Rename folder:", folder.name) ?: return
            val clean = PcPlacesLogic.sanitizeLandmarkName(raw)
            if (clean.isEmpty()) return
            panelScope.launch {
                runCatching { s.renameInventoryFolder(folder.id, clean) }
                    .onSuccess {
                        SwingUtilities.invokeLater {
                            reportStatus("Renamed folder to \"$clean\".")
                            refreshLandmarks()
                        }
                    }
                    .onFailure { err ->
                        SwingUtilities.invokeLater {
                            reportStatus("Rename failed: ${err.message ?: err.javaClass.simpleName}")
                        }
                    }
            }
        }
    }

    private fun promptEditSelectedLandmarkDescription() {
        if (!requireMutableInventory()) return
        val s = session ?: return
        val node = selectedLandmarkNode() ?: return
        val item = node.item ?: return
        if (node.isLibrary) {
            reportStatus("Library landmarks are read-only.")
            return
        }
        val state = inventoryProvider()
        val target = PcPlacesLogic.resolveFavoriteLandmarkTarget(state, item)
        if (PcPlacesLogic.isLibraryItem(state, target, libraryRootIdProvider())) {
            reportStatus("Library landmarks are read-only.")
            return
        }
        val raw = JOptionPane.showInputDialog(this, "Landmark description (max 127):", target.description) ?: return
        val clean = PcPlacesLogic.sanitizeLandmarkDescription(raw)
        panelScope.launch {
            runCatching { s.updateInventoryItem(target.id, description = clean) }
                .onSuccess {
                    SwingUtilities.invokeLater {
                        reportStatus("Updated description for \"${target.name}\".")
                        refreshLandmarks()
                    }
                }
                .onFailure { err ->
                    SwingUtilities.invokeLater {
                        reportStatus("Update description failed: ${err.message ?: err.javaClass.simpleName}")
                    }
                }
        }
    }

    private fun promptMoveSelectedLandmark() {
        if (!requireMutableInventory()) return
        val s = session ?: return
        val node = selectedLandmarkNode() ?: return
        val item = node.item ?: return
        if (node.isLibrary) {
            reportStatus("Library landmarks are read-only.")
            return
        }
        val state = inventoryProvider()
        val libRoot = libraryRootIdProvider()
        val target = PcPlacesLogic.resolveFavoriteLandmarkTarget(state, item)
        if (PcPlacesLogic.isLibraryItem(state, target, libRoot)) {
            reportStatus("Library landmarks are read-only.")
            return
        }
        val folders = PcPlacesLogic.writablePersonalLandmarkFolders(state, libRoot)
            .filter { it.id != target.parentId }
        if (folders.isEmpty()) {
            reportStatus("No other personal folder available.")
            return
        }
        val chosen = JOptionPane.showInputDialog(
            this,
            "Move \"${target.name}\" to folder:",
            PcStrings.desktop("Move Landmark"),
            JOptionPane.PLAIN_MESSAGE,
            null,
            folders.map { FolderChoice(it) }.toTypedArray(),
            FolderChoice(folders.first()),
        ) as? FolderChoice ?: return
        runCatching { s.moveInventoryItem(target.id, chosen.folder.id) }
            .onSuccess {
                reportStatus("Moved \"${target.name}\" to ${chosen.folder.name}.")
                refreshLandmarks()
            }
            .onFailure { err ->
                reportStatus("Move failed: ${err.message ?: err.javaClass.simpleName}")
            }
    }

    private fun deleteSelectedLandmarkToTrash() {
        if (!requireMutableInventory()) return
        val s = session ?: return
        val node = selectedLandmarkNode() ?: return
        if (node.isLibrary) {
            reportStatus("Library items are read-only.")
            return
        }
        val state = inventoryProvider()
        val trashFolder = state.folders.values.firstOrNull {
            it.typeDefault == PcPlacesLogic.FT_TRASH && !PcPlacesLogic.isLibraryFolder(state, it.id, libraryRootIdProvider())
        }
        val item = node.item
        val folder = node.folder
        if (item != null) {
            val target = PcPlacesLogic.resolveFavoriteLandmarkTarget(state, item)
            if (PcPlacesLogic.isLibraryItem(state, target, libraryRootIdProvider())) {
                reportStatus("Library landmarks are read-only.")
                return
            }
            if (trashFolder != null) {
                runCatching { s.moveInventoryItem(target.id, trashFolder.id) }
                    .onSuccess {
                        reportStatus("Moved \"${target.name}\" to Trash.")
                        refreshLandmarks()
                    }
                    .onFailure { err ->
                        reportStatus("Delete failed: ${err.message ?: err.javaClass.simpleName}")
                    }
            } else {
                panelScope.launch {
                    runCatching { s.deleteInventoryItem(target.id) }
                        .onSuccess {
                            SwingUtilities.invokeLater {
                                reportStatus("Deleted \"${target.name}\".")
                                refreshLandmarks()
                            }
                        }
                        .onFailure { err ->
                            SwingUtilities.invokeLater {
                                reportStatus("Delete failed: ${err.message ?: err.javaClass.simpleName}")
                            }
                        }
                }
            }
        } else if (folder != null) {
            if (trashFolder != null && folder.id != trashFolder.id) {
                runCatching { s.moveInventoryFolder(folder.id, trashFolder.id) }
                    .onSuccess {
                        reportStatus("Moved folder \"${folder.name}\" to Trash.")
                        refreshLandmarks()
                    }
                    .onFailure { err ->
                        reportStatus("Delete folder failed: ${err.message ?: err.javaClass.simpleName}")
                    }
            } else {
                panelScope.launch {
                    runCatching { s.deleteInventoryFolder(folder.id) }
                        .onSuccess {
                            SwingUtilities.invokeLater {
                                reportStatus("Deleted folder \"${folder.name}\".")
                                refreshLandmarks()
                            }
                        }
                        .onFailure { err ->
                            SwingUtilities.invokeLater {
                                reportStatus("Delete folder failed: ${err.message ?: err.javaClass.simpleName}")
                            }
                        }
                }
            }
        }
    }

    private fun pinSelectedLandmarkToFavorites() {
        val node = selectedLandmarkNode() ?: return
        val item = node.item ?: return
        val state = inventoryProvider()
        val resolved = PcPlacesLogic.resolveFavoriteLandmarkTarget(state, item)
        val regionName = currentRegion().ifBlank { resolved.name.ifBlank { "Favorite" } }
        val added = coordinator.addFavorite(
            TeleportLocation(
                region = regionName,
                label = resolved.name.ifBlank { resolved.id.toString() },
                timestampMs = clock(),
            ),
        )
        if (added) {
            reportStatus("Pinned \"${resolved.name}\" to Favorites.")
        } else {
            reportStatus("Already in Favorites.")
        }
    }

    private fun buildSwingTreeNodes(data: PcPlacesLogic.LandmarkTreeNodeData): DefaultMutableTreeNode {
        val node = DefaultMutableTreeNode(data)
        for (child in data.children) {
            node.add(buildSwingTreeNodes(child))
        }
        return node
    }

    fun refreshLandmarks() {
        val state = runCatching { inventoryProvider() }.getOrElse { InventoryState() }
        val libRoot = libraryRootIdProvider()
        val query = landmarkSearchField.text.trim()
        val treeRoots = if (state.folders.isNotEmpty()) {
            PcPlacesLogic.buildLandmarkFolderTree(state, query, libRoot)
        } else {
            // Fallback when caller supplied only flat landmarksProvider without InventoryState.
            val flat = runCatching { landmarksProvider() }.getOrNull().orEmpty()
                .filter { query.isEmpty() || it.name.contains(query, ignoreCase = true) }
            flat.map { PcPlacesLogic.LandmarkTreeNodeData(item = it, isLibrary = false) }
        }
        val apply = {
            landmarkTreeRoot.removeAllChildren()
            for (r in treeRoots) {
                landmarkTreeRoot.add(buildSwingTreeNodes(r))
            }
            landmarkTreeModel.reload()
            var row = 0
            while (row < landmarkTree.rowCount) {
                landmarkTree.expandRow(row)
                row++
            }
            updateLandmarkButtons()
        }
        if (SwingUtilities.isEventDispatchThread()) apply() else SwingUtilities.invokeLater(apply)
    }

    fun refreshAll() {
        backButton.isEnabled = connected && coordinator.history.canGoBack
        forwardButton.isEnabled = connected && coordinator.history.canGoForward
        updateSetHomeButtonState()

        val recent = coordinator.history.recentEntries()
        val groups = PcPlacesLogic.bucketTeleportHistory(recent, nowMs = clock())
        historyModel.clear()
        for (group in groups) {
            historyModel.addElement(HistoryRow.Header(PcStrings.desktop(group.bucket.label)))
            for (entry in group.entries) {
                historyModel.addElement(HistoryRow.Entry(entry))
            }
        }
        historyTeleportButton.isEnabled = connected && selectedHistoryEntry() != null

        displayedFavorites = coordinator.favorites
        favoritesModel.clear()
        displayedFavorites.forEach { favoritesModel.addElement(it.toDisplayLabel()) }
        val favSel = favoritesList.selectedIndex in displayedFavorites.indices
        favoriteTeleportButton.isEnabled = connected && favSel
        removeFavoriteButton.isEnabled = favSel
        updateLandmarkButtons()

        val region = currentRegion().ifBlank { "not connected" }
        if (statusLabel.text.isBlank() || statusLabel.text.startsWith("Current region:")) {
            statusLabel.text = "Current region: $region"
        }

        refreshProgressView()
    }

    private fun refreshProgressView() {
        val view = coordinator.panelView()
        if (view == null) {
            progressCard.isVisible = false
            if (elapsedTimer.isRunning) elapsedTimer.stop()
            revalidate()
            repaint()
            return
        }
        progressCard.isVisible = true
        phaseHeadingLabel.text = view.phaseLabel
        progressDestinationLabel.text = view.destinationText
        progressStatusLabel.text = view.statusText
        progressBar.value = view.stepPercent
        elapsedLabel.text = view.elapsedText
        attemptLabel.text = view.attemptText ?: ""
        attemptLabel.isVisible = view.attemptText != null
        progressErrorLabel.text = view.errorText ?: ""
        progressErrorLabel.isVisible = !view.errorText.isNullOrBlank()
        val isFailed = view.phase == PcTeleportPhase.FAILED
        val reason = view.retryUnavailableReason
        retryReasonLabel.text = if (isFailed && !view.retryEnabled && !reason.isNullOrBlank()) {
            "Retry unavailable: $reason"
        } else {
            ""
        }
        retryReasonLabel.isVisible = retryReasonLabel.text.isNotEmpty()
        cancelButton.isEnabled = view.cancelEnabled
        retryButton.isEnabled = view.retryEnabled
        retryButton.toolTipText = reason ?: "Retry teleport"
        dismissButton.isEnabled = view.dismissEnabled

        if (TeleportPanel.isInFlight(view.phase)) {
            if (!elapsedTimer.isRunning) elapsedTimer.start()
        } else {
            if (elapsedTimer.isRunning) elapsedTimer.stop()
        }
        revalidate()
        repaint()
    }

    private fun reportStatus(message: String) {
        statusLabel.text = message
        onStatus(message)
    }

    fun stop() {
        elapsedTimer.stop()
        coordinator.removeListener(coordinatorListener)
        destinationsPane.stop()
        panelScope.cancel()
    }
}

/**
 * Interactive Objects panel (1060): shows region objects and lets the resident open Shared Media
 * (MOAP) for any selected object that carries media entries.
 */
class PcObjectsPanel(
    private val objectsProvider: () -> List<SimObject>,
    private val tracker: ObjectMediaTracker,
    private val onOpenSharedMedia: (app.linkpoint.base.Uuid, Int) -> Unit,
) : JPanel(BorderLayout(6, 6)) {

    private val listModel = DefaultListModel<String>()
    private val list = JList(listModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val headerLabel = SwingSafeText.disableHtml(JLabel(PcStrings.desktop("OBJECTS · 1060")))
    private val openMediaButton = JButton(PcStrings.desktop("Open Shared Media")).apply { isEnabled = false }
    private val refreshButton = JButton(PcStrings.desktop("Refresh"))
    private var displayedObjects: List<SimObject> = emptyList()

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
        add(headerLabel, BorderLayout.NORTH)
        add(JScrollPane(list), BorderLayout.CENTER)
        val bar = JPanel(FlowLayout(FlowLayout.RIGHT)).apply {
            add(openMediaButton)
            add(refreshButton)
        }
        add(bar, BorderLayout.SOUTH)

        list.addListSelectionListener { updateSelectionButton() }
        openMediaButton.addActionListener {
            val obj = displayedObjects.getOrNull(list.selectedIndex) ?: return@addActionListener
            val fullId = obj.fullId ?: return@addActionListener
            val face = PcSharedMediaLogic.listMediaFaces(tracker, fullId).firstOrNull()?.first ?: 0
            onOpenSharedMedia(fullId, face)
        }
        refreshButton.addActionListener { refresh() }
        refresh()
    }

    private fun updateSelectionButton() {
        val obj = displayedObjects.getOrNull(list.selectedIndex)
        val fullId = obj?.fullId
        openMediaButton.isEnabled = fullId != null && PcSharedMediaLogic.listMediaFaces(tracker, fullId).isNotEmpty()
    }

    fun refresh() {
        val objects = objectsProvider()
        val roots = objects.count { it.parentId == 0L }
        headerLabel.text = if (objects.isEmpty()) {
            "OBJECTS · 1060 — No objects have arrived from the simulator yet."
        } else {
            "OBJECTS · 1060 — ${objects.size} objects ($roots roots)"
        }
        displayedObjects = objects.sortedWith(compareBy({ it.parentId != 0L }, { it.localId })).take(200)
        listModel.clear()
        for (o in displayedObjects) {
            val p = o.position
            val fullId = o.fullId
            val mediaTag = if (fullId != null && PcSharedMediaLogic.listMediaFaces(tracker, fullId).isNotEmpty()) {
                " [MOAP]"
            } else {
                ""
            }
            val childTag = if (o.parentId != 0L) " (child of #${o.parentId})" else ""
            listModel.addElement(
                "#${o.localId} ${objectKindLabel(o.pcode)} at ${"%.1f".format(p.x)}, ${"%.1f".format(p.y)}, ${"%.1f".format(p.z)}$childTag$mediaTag",
            )
        }
        updateSelectionButton()
    }
}
