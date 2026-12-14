package app.linkpoint.pc

import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.net.WearableEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField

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
 * Teleport panel (1040): a destination field + Teleport / Home
 * buttons over the session's real teleport calls. Progress and
 * failure arrive as session notices in chat/status, as elsewhere in
 * the bridge — the panel invents no progress state of its own.
 */
class PcTeleportPanel(
    currentRegion: () -> String,
    private val onTeleport: (String) -> Unit,
    private val onTeleportHome: () -> Unit,
) : JPanel(BorderLayout()) {
    private val regionField = JTextField(24)
    private val status = JLabel("")

    init {
        val form = JPanel(FlowLayout(FlowLayout.LEFT))
        form.add(JLabel(PcStrings.desktop("Region:")))
        form.add(regionField)
        val go = JButton(PcStrings.base("screen.teleport"))
        go.addActionListener {
            val dest = regionField.text.trim()
            if (dest.isEmpty()) {
                status.text = "Type a region name first."
            } else {
                status.text = "Teleporting to $dest…"
                onTeleport(dest)
            }
        }
        form.add(go)
        val home = JButton(PcStrings.base("teleport.teleport_home"))
        home.addActionListener {
            status.text = "Teleporting home…"
            onTeleportHome()
        }
        form.add(home)
        add(form, BorderLayout.NORTH)
        status.text = "Current region: ${currentRegion().ifBlank { "not connected" }}"
        add(status, BorderLayout.CENTER)
    }
}
