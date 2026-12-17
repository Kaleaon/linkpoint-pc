package app.linkpoint.pc

import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.Timer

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

/** Offline Grid panel (5030): what the viewer knows while offline. */
fun offlineGridLines(gridKey: String, regionName: String, connected: Boolean): List<String> = listOf(
    "OFFLINE GRID · 5030",
    if (connected) "Status: connected to $gridKey${if (regionName.isNotBlank()) " — $regionName" else ""}."
    else "Status: not connected.",
    "When a grid is unreachable the login window stays up and names the failure — " +
        "there is no separate offline world in the bridge, and this panel does not invent one.",
    "Saved login profiles and grids live on the login window (LOGIN · 4010).",
)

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
        val refreshButton = JButton("Refresh")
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
 * Teleport panel (1040): parses user inputs via [TeleportPanel.slurlTeleportTarget],
 * tracks epoch-guarded progress through [TeleportSessionTracker] and
 * [TeleportPanel.Controller], and renders live phase, elapsed time, progress bar,
 * failure text, and gated Retry / Cancel / Dismiss controls inline.
 */
class PcTeleportPanel(
    private val currentRegion: () -> String,
    private val tracker: TeleportSessionTracker,
    private val controller: TeleportPanel.Controller,
    private val onStartTarget: (TeleportPanel.SlurlTeleportTarget, Long) -> Unit,
    private val onStartHome: (Long) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : JPanel(BorderLayout(0, 8)) {
    private val regionField = JTextField(24)
    private val goButton = JButton("Teleport")
    private val homeButton = JButton("Teleport home")
    private val currentRegionLabel = JLabel("")
    private val inputHintLabel = JLabel(" ")

    // Inline TeleportPanelView card (hidden when no teleport session is active).
    private val progressCard = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = true
        background = PcTheme.colors.surf2
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(PcTheme.colors.ink2),
            BorderFactory.createEmptyBorder(10, 12, 10, 12),
        )
        isVisible = false
    }
    private val phaseHeadingLabel = JLabel("")
    private val destinationElapsedLabel = JLabel("")
    private val detailStatusLabel = JLabel("")
    private val progressBar = JProgressBar(0, 100).apply {
        isStringPainted = true
        alignmentX = LEFT_ALIGNMENT
    }
    private val errorLabel = JLabel("").apply {
        isVisible = false
    }
    private val retryReasonLabel = JLabel("").apply {
        isVisible = false
    }
    private val retryButton = JButton("Retry")
    private val cancelButton = JButton("Cancel")
    private val dismissButton = JButton("Dismiss")

    private var connected: Boolean = true
    private val elapsedTimer = Timer(1_000) { renderView() }.apply {
        isRepeats = true
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        val form = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        form.add(JLabel("Region / SLurl:"))
        form.add(regionField)
        goButton.addActionListener { submitDestination() }
        regionField.addActionListener { submitDestination() }
        form.add(goButton)
        homeButton.addActionListener { submitHome() }
        form.add(homeButton)

        val headerBlock = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(form)
            val regionRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                add(currentRegionLabel)
                add(inputHintLabel)
            }
            add(regionRow)
        }
        add(headerBlock, BorderLayout.NORTH)

        phaseHeadingLabel.font = phaseHeadingLabel.font.deriveFont(Font.BOLD, 14f)
        phaseHeadingLabel.foreground = PcTheme.colors.ink
        phaseHeadingLabel.alignmentX = LEFT_ALIGNMENT
        destinationElapsedLabel.foreground = PcTheme.colors.ink2
        destinationElapsedLabel.alignmentX = LEFT_ALIGNMENT
        detailStatusLabel.foreground = PcTheme.colors.ink
        detailStatusLabel.alignmentX = LEFT_ALIGNMENT
        errorLabel.foreground = PcTheme.chatTextColor(PcTheme.colors.err)
        errorLabel.font = errorLabel.font.deriveFont(Font.BOLD)
        errorLabel.alignmentX = LEFT_ALIGNMENT
        retryReasonLabel.foreground = PcTheme.colors.ink2
        retryReasonLabel.alignmentX = LEFT_ALIGNMENT

        val actionsRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            add(retryButton)
            add(cancelButton)
            add(dismissButton)
        }

        retryButton.addActionListener {
            controller.retry()
            refreshView()
        }
        cancelButton.addActionListener {
            controller.cancel()
            refreshView()
        }
        dismissButton.addActionListener {
            controller.dismiss()
            refreshView()
        }

        progressCard.add(phaseHeadingLabel)
        progressCard.add(Box.createVerticalStrut(4))
        progressCard.add(destinationElapsedLabel)
        progressCard.add(Box.createVerticalStrut(4))
        progressCard.add(detailStatusLabel)
        progressCard.add(Box.createVerticalStrut(6))
        progressCard.add(progressBar)
        progressCard.add(Box.createVerticalStrut(6))
        progressCard.add(errorLabel)
        progressCard.add(retryReasonLabel)
        progressCard.add(Box.createVerticalStrut(8))
        progressCard.add(actionsRow)

        val centerHost = JPanel(BorderLayout())
        centerHost.add(progressCard, BorderLayout.NORTH)
        add(centerHost, BorderLayout.CENTER)

        refreshView()
    }

    /** Parse the destination field via [TeleportPanel.slurlTeleportTarget] and start an epoch-guarded attempt. */
    fun submitDestination(rawInput: String = regionField.text): Boolean {
        if (!connected) {
            inputHintLabel.text = "Not connected to a region."
            return false
        }
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            inputHintLabel.text = "Type a region name or SLurl first."
            return false
        }
        val target = TeleportPanel.slurlTeleportTarget(trimmed)
        if (target == null) {
            inputHintLabel.text = "Invalid region or SLurl: \"$trimmed\""
            return false
        }
        inputHintLabel.text = " "
        val attemptId = tracker.beginLookup(target.toRestartString())
        refreshView()
        onStartTarget(target, attemptId)
        return true
    }

    /** Start an epoch-guarded Teleport Home attempt. */
    fun submitHome() {
        if (!connected) {
            inputHintLabel.text = "Not connected to a region."
            return
        }
        inputHintLabel.text = " "
        val attemptId = tracker.beginLookup("Home")
        refreshView()
        onStartHome(attemptId)
    }

    /** Enable or disable teleport launch controls and refresh controller-gated Retry state. */
    fun setConnected(isConnected: Boolean) {
        val update = {
            connected = isConnected
            regionField.isEnabled = isConnected
            goButton.isEnabled = isConnected
            homeButton.isEnabled = isConnected
            val tip = if (isConnected) null else "Connect to a region to teleport."
            goButton.toolTipText = tip
            homeButton.toolTipText = tip
            renderView()
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(update)
    }

    /** Re-read region name and [TeleportPanel.Controller] view on the EDT. */
    fun refresh() = refreshView()

    /** Refresh UI controls from [TeleportPanel.Controller.view] on the Swing EDT. */
    fun refreshView() {
        if (SwingUtilities.isEventDispatchThread()) {
            renderView()
        } else {
            SwingUtilities.invokeLater { renderView() }
        }
    }

    /** Stop the elapsed-time ticker when the session window closes or logs out. */
    fun stop() {
        val halt = { elapsedTimer.stop() }
        if (SwingUtilities.isEventDispatchThread()) halt() else SwingUtilities.invokeLater(halt)
    }

    private fun renderView() {
        val regionName = currentRegion().ifBlank { "not connected" }
        currentRegionLabel.text = "Current region: $regionName"
        val view = controller.view(clock())
        if (view == null) {
            progressCard.isVisible = false
            if (elapsedTimer.isRunning) elapsedTimer.stop()
            revalidate()
            repaint()
            return
        }

        progressCard.isVisible = true
        phaseHeadingLabel.text = view.phaseLabel
        val attemptSuffix = view.attemptText?.let { " · $it" }.orEmpty()
        destinationElapsedLabel.text = "Destination: ${view.destinationText} · Elapsed: ${view.elapsedText}$attemptSuffix"
        detailStatusLabel.text = view.statusText
        progressBar.value = view.stepPercent
        progressBar.string = "${view.stepPercent}%"

        val isFailed = view.phase == PcTeleportPhase.FAILED
        errorLabel.text = view.errorText?.let { "Error: $it" }.orEmpty()
        errorLabel.isVisible = isFailed && !view.errorText.isNullOrBlank()

        val reason = view.retryUnavailableReason
        retryReasonLabel.text = if (isFailed && !view.retryEnabled && !reason.isNullOrBlank()) {
            "Retry unavailable: $reason"
        } else {
            ""
        }
        retryReasonLabel.isVisible = retryReasonLabel.text.isNotEmpty()

        retryButton.isVisible = isFailed
        retryButton.isEnabled = view.retryEnabled
        retryButton.toolTipText = reason

        cancelButton.isVisible = view.cancelEnabled
        cancelButton.isEnabled = view.cancelEnabled

        dismissButton.isVisible = view.dismissEnabled
        dismissButton.isEnabled = view.dismissEnabled

        if (TeleportPanel.isInFlight(view.phase)) {
            if (!elapsedTimer.isRunning) elapsedTimer.start()
        } else {
            if (elapsedTimer.isRunning) elapsedTimer.stop()
        }
        revalidate()
        repaint()
    }
}
