package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.Vec3
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities

/**
 * Currently selected in-world object shared across [View3DPanel],
 * [PcObjectsPanel], and [MaterialEditorPanel].
 */
data class PcSelectedObject(
    val localId: Long,
    val fullId: Uuid?,
    val worldPosition: Vec3,
    val properties: ObjectProperties? = null,
) {
    /** Human-readable label preferring the simulator object name over local ID. */
    fun displayName(): String =
        properties?.name?.takeIf { it.isNotBlank() } ?: "Object #$localId"
}

/**
 * Shared thread-safe selection model for in-world objects.
 *
 * Listeners are notified synchronously on selection changes, property
 * enrichment for the currently selected object, or clears. Callers that update
 * Swing components from a listener should marshal onto the EDT if needed.
 */
class PcObjectSelectionModel {
    private val lock = Any()
    private var current: PcSelectedObject? = null
    private val listeners = ArrayList<(PcSelectedObject?) -> Unit>()

    val selected: PcSelectedObject?
        get() = synchronized(lock) { current }

    fun select(selection: PcSelectedObject) {
        val snapshot: List<(PcSelectedObject?) -> Unit>
        synchronized(lock) {
            if (current == selection) return
            current = selection
            snapshot = listeners.toList()
        }
        for (listener in snapshot) listener(selection)
    }

    /**
     * Attach freshly fetched [ObjectProperties] if the currently selected
     * object has matching [fullId]. Returns true when the selection updated.
     */
    fun updateProperties(fullId: Uuid, properties: ObjectProperties): Boolean {
        val updated: PcSelectedObject
        val snapshot: List<(PcSelectedObject?) -> Unit>
        synchronized(lock) {
            val existing = current ?: return false
            if (existing.fullId != fullId) return false
            if (existing.properties == properties) return false
            updated = existing.copy(properties = properties)
            current = updated
            snapshot = listeners.toList()
        }
        for (listener in snapshot) listener(updated)
        return true
    }

    fun clear() {
        val snapshot: List<(PcSelectedObject?) -> Unit>
        synchronized(lock) {
            if (current == null) return
            current = null
            snapshot = listeners.toList()
        }
        for (listener in snapshot) listener(null)
    }

    fun addListener(listener: (PcSelectedObject?) -> Unit): () -> Unit {
        synchronized(lock) {
            listeners += listener
        }
        return { removeListener(listener) }
    }

    fun removeListener(listener: (PcSelectedObject?) -> Unit) {
        synchronized(lock) {
            listeners -= listener
        }
    }
}

/**
 * Enablement state and disabled-reason tooltips for everyday in-world object
 * actions in both [View3DPanel]'s right-click menu and [PcObjectsPanel].
 */
data class PcObjectActionAvailability(
    val canTouch: Boolean,
    val canSit: Boolean,
    val canPay: Boolean,
    val canInspect: Boolean,
    val canFocusCamera: Boolean,
    val canTeleport: Boolean,
    val canDerender: Boolean,
    val canRestore: Boolean,
    val canBlacklist: Boolean,
    val canBlock: Boolean,
    val canEditMaterials: Boolean,
    val missingFullIdReason: String? = null,
    val missingBlacklistAssetReason: String? = null,
) {
    companion object {
        const val MISSING_FULL_ID_TOOLTIP = "Unavailable until the simulator sends this object's UUID."
        const val MISSING_BLACKLIST_ASSET_TOOLTIP = "This object has no black-listable mesh, sculpt, texture, or material assets."
    }
}

/**
 * Pure enablement resolver for in-world object actions.
 *
 * Actions that require a [Uuid] (Sit, Pay, Inspect, Derender, Restore, Block,
 * Edit Materials) are disabled whenever [fullId] is null. Blacklist requires at
 * least one candidate asset from `firstBlacklistCandidate`.
 */
fun resolvePcObjectActionAvailability(
    hasSelection: Boolean,
    fullId: Uuid?,
    isDerendered: Boolean,
    hasBlacklistCandidate: Boolean,
    hasWorldPosition: Boolean = true,
): PcObjectActionAvailability {
    if (!hasSelection) {
        return PcObjectActionAvailability(
            canTouch = false,
            canSit = false,
            canPay = false,
            canInspect = false,
            canFocusCamera = false,
            canTeleport = false,
            canDerender = false,
            canRestore = false,
            canBlacklist = false,
            canBlock = false,
            canEditMaterials = false,
        )
    }
    val hasFullId = fullId != null
    return PcObjectActionAvailability(
        canTouch = true,
        canSit = hasFullId,
        canPay = hasFullId,
        canInspect = hasFullId,
        canFocusCamera = hasWorldPosition,
        canTeleport = hasWorldPosition,
        canDerender = hasFullId && !isDerendered,
        canRestore = hasFullId && isDerendered,
        canBlacklist = hasBlacklistCandidate,
        canBlock = hasFullId,
        canEditMaterials = hasFullId,
        missingFullIdReason = if (!hasFullId) PcObjectActionAvailability.MISSING_FULL_ID_TOOLTIP else null,
        missingBlacklistAssetReason = if (!hasBlacklistCandidate) PcObjectActionAvailability.MISSING_BLACKLIST_ASSET_TOOLTIP else null,
    )
}

/** Structured fields displayed by [PcObjectInspectDialog]. */
data class PcObjectInspectDetails(
    val name: String,
    val description: String,
    val ownerId: Uuid?,
    val groupId: Uuid?,
    val localId: Long,
    val fullId: Uuid?,
    val worldPosition: Vec3,
    val statusNote: String? = null,
) {
    companion object {
        fun fromSelection(selected: PcSelectedObject, statusNote: String? = null): PcObjectInspectDetails {
            val props = selected.properties
            return PcObjectInspectDetails(
                name = props?.name?.takeIf { it.isNotBlank() } ?: selected.displayName(),
                description = props?.description?.takeIf { it.isNotBlank() } ?: "—",
                ownerId = props?.ownerId?.takeIf { it != Uuid.ZERO },
                groupId = props?.groupId?.takeIf { it != Uuid.ZERO },
                localId = selected.localId,
                fullId = selected.fullId,
                worldPosition = selected.worldPosition,
                statusNote = statusNote,
            )
        }
    }
}

/** Pure, copy-friendly formatter for [PcObjectInspectDialog]. */
fun formatObjectInspectText(details: PcObjectInspectDetails): String = buildString {
    appendLine("Name: ${details.name}")
    appendLine("Description: ${details.description}")
    appendLine("Owner: ${details.ownerId?.toString() ?: "—"}")
    appendLine("Group: ${details.groupId?.toString() ?: "—"}")
    appendLine("Local ID: #${details.localId}")
    appendLine("Full UUID: ${details.fullId?.toString() ?: "Unavailable"}")
    append(
        String.format(
            Locale.US,
            "Coordinates: %.2f, %.2f, %.2f",
            details.worldPosition.x,
            details.worldPosition.y,
            details.worldPosition.z,
        ),
    )
    if (!details.statusNote.isNullOrBlank()) {
        appendLine()
        append("Status: ${details.statusNote}")
    }
}

/**
 * Structured, copyable object inspection dialog replacing the single-line
 * status bar readout. Supports live updates when asynchronous
 * `requestObjectProperties` results arrive off the EDT.
 */
class PcObjectInspectDialog(
    owner: Frame?,
    initial: PcObjectInspectDetails,
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, PcStrings.desktop("Inspect Object"), false) {

    private var details: PcObjectInspectDetails = initial
    private val textArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
    }
    private val noteLabel = JLabel(PcStrings.desktop("Select any line to copy, or use Copy All."))

    init {
        layout = BorderLayout(8, 8)
        rootPane.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        add(JScrollPane(textArea), BorderLayout.CENTER)

        val south = JPanel(BorderLayout(8, 4))
        south.add(noteLabel, BorderLayout.WEST)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT))
        val copyButton = JButton(PcStrings.desktop("Copy All"))
        copyButton.addActionListener {
            runCatching {
                Toolkit.getDefaultToolkit().systemClipboard.setContents(
                    StringSelection(textArea.text),
                    null,
                )
            }
            onStatus("Copied object inspection details to clipboard.")
        }
        val closeButton = JButton(PcStrings.desktop("Close"))
        closeButton.addActionListener { dispose() }
        buttons.add(copyButton)
        buttons.add(closeButton)
        south.add(buttons, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        applyDetails(initial)
        preferredSize = Dimension(520, 260)
        pack()
        setLocationRelativeTo(owner)
    }

    /** Update the dialog contents with freshly fetched [ObjectProperties], EDT-safe. */
    fun updateDetails(updated: PcObjectInspectDetails) {
        if (SwingUtilities.isEventDispatchThread()) {
            applyDetails(updated)
        } else {
            SwingUtilities.invokeLater { applyDetails(updated) }
        }
    }

    private fun applyDetails(next: PcObjectInspectDetails) {
        details = next
        textArea.text = formatObjectInspectText(next)
        textArea.caretPosition = 0
    }
}
