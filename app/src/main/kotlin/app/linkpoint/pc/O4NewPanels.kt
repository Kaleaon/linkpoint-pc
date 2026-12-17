package app.linkpoint.pc

import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities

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
        val refreshButton = locButton("pc.ui.refresh")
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
 * [TeleportPanel.Controller], and displays phase label, percent progress,
 * elapsed time, error text, and guarded Retry / Cancel / Dismiss controls.
 */
class PcTeleportPanel(
    private val currentRegion: () -> String,
    private val tracker: TeleportSessionTracker,
    private val controller: TeleportPanel.Controller,
    private val onStartTarget: (TeleportPanel.SlurlTeleportTarget, Long) -> Unit,
    private val onStartHome: (Long) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : JPanel(BorderLayout()) {
    private val regionField = JTextField(24)
    private val destinationLabel = JLabel("")
    private val phaseLabel = locLabel("pc.ui.idle")
    private val progressBar = JProgressBar(0, 100).apply {
        isStringPainted = true
        value = 0
        string = ""
        isVisible = false
    }
    private val statusLabel = JLabel("")
    private val elapsedLabel = JLabel("")
    private val errorLabel = JLabel("")
    private val retryButton = locButton("pc.ui.retry").apply { isEnabled = false }
    private val cancelButton = locButton("pc.ui.cancel").apply { isEnabled = false }
    private val dismissButton = locButton("pc.ui.dismiss").apply { isEnabled = false }

    init {
        val form = JPanel(FlowLayout(FlowLayout.LEFT))
        form.add(locLabel("pc.ui.region_slurl"))
        form.add(regionField)
        val go = locButton("pc.ui.teleport")
        go.addActionListener { submitDestination() }
        form.add(go)
        val home = locButton("pc.ui.teleport_home")
        home.addActionListener { submitHome() }
        form.add(home)
        add(form, BorderLayout.NORTH)

        val progressPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(destinationLabel)
            add(phaseLabel)
            add(progressBar)
            add(statusLabel)
            add(elapsedLabel)
            add(errorLabel)
        }
        add(progressPanel, BorderLayout.CENTER)

        val actions = JPanel(FlowLayout(FlowLayout.LEFT))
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
        actions.add(retryButton)
        actions.add(cancelButton)
        actions.add(dismissButton)
        add(actions, BorderLayout.SOUTH)

        refreshView()
    }

    /** Parse the destination field via [TeleportPanel.slurlTeleportTarget] and start an epoch-guarded attempt. */
    fun submitDestination(rawInput: String = regionField.text): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            errorLabel.text = "Type a region name or SLurl first."
            return false
        }
        val target = TeleportPanel.slurlTeleportTarget(trimmed)
        if (target == null) {
            errorLabel.text = "Invalid region or SLurl: \"$trimmed\""
            return false
        }
        errorLabel.text = ""
        val attemptId = tracker.beginLookup(target.toRestartString())
        refreshView()
        onStartTarget(target, attemptId)
        return true
    }

    /** Start an epoch-guarded Teleport Home attempt. */
    fun submitHome() {
        errorLabel.text = ""
        val attemptId = tracker.beginLookup("Home")
        refreshView()
        onStartHome(attemptId)
    }

    /** Refresh UI controls from [TeleportPanel.Controller.view] on the Swing EDT. */
    fun refreshView() {
        val update = Runnable {
            val view = controller.view(clock())
            if (view == null) {
                destinationLabel.text = "Current region: ${currentRegion().ifBlank { "not connected" }}"
                phaseLabel.text = "No teleport in progress"
                progressBar.isVisible = false
                progressBar.value = 0
                progressBar.string = ""
                statusLabel.text = ""
                elapsedLabel.text = ""
                retryButton.isEnabled = false
                retryButton.toolTipText = null
                cancelButton.isEnabled = false
                dismissButton.isEnabled = false
            } else {
                destinationLabel.text = "Destination: ${view.destinationText}"
                val attemptSuffix = view.attemptText?.let { " ($it)" } ?: ""
                phaseLabel.text = "${view.phaseLabel}$attemptSuffix"
                progressBar.isVisible = true
                progressBar.value = view.stepPercent
                progressBar.string = "${view.stepPercent}%"
                statusLabel.text = view.statusText
                elapsedLabel.text = "Elapsed: ${view.elapsedText}"
                errorLabel.text = view.errorText?.let { "Error: $it" } ?: ""
                retryButton.isEnabled = view.retryEnabled
                retryButton.toolTipText = view.retryUnavailableReason
                cancelButton.isEnabled = view.cancelEnabled
                dismissButton.isEnabled = view.dismissEnabled
            }
        }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }
}
