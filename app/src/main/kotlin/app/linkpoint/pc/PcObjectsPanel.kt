package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.mute.MuteType
import app.linkpoint.core.scene.ObjectProperties
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities

/** One selectable row in [PcObjectsPanel]. */
data class PcObjectRow(
    val obj: SimObject,
    val worldPosition: Vec3,
    val properties: ObjectProperties?,
    val isDerendered: Boolean,
    val isBlacklisted: Boolean,
    val hasBlacklistCandidate: Boolean,
    val hasSharedMedia: Boolean = false,
) {
    val isRoot: Boolean get() = obj.parentId == 0L

    fun displayName(): String =
        properties?.name?.takeIf { it.isNotBlank() } ?: "Object #${obj.localId}"
}

/**
 * Filter and sort region scene rows for [PcObjectsPanel]:
 * - Optionally restricts to root objects (`parentId == 0L`) when [rootsOnly] is true.
 * - Matches [query] case-insensitively against object name, local ID (`42` or `#42`),
 *   full UUID, object kind (`Prim`, `Avatar`, `Tree`, …), or description.
 * - Sorts root objects before child objects, then by ascending `localId`.
 */
fun filterAndSortPcObjectRows(
    rows: List<PcObjectRow>,
    query: String,
    rootsOnly: Boolean,
): List<PcObjectRow> {
    val needle = query.trim().lowercase(Locale.ROOT)
    val idNeedle = needle.removePrefix("#")
    return rows
        .asSequence()
        .filter { row -> !rootsOnly || row.isRoot }
        .filter { row ->
            if (needle.isEmpty()) return@filter true
            val nameMatch = row.displayName().lowercase(Locale.ROOT).contains(needle)
            val idStr = row.obj.localId.toString()
            val idMatch = idStr.contains(needle) || (idNeedle.isNotEmpty() && idStr.contains(idNeedle))
            val uuidMatch = row.obj.fullId?.toString()?.lowercase(Locale.ROOT)?.contains(needle) == true
            val kindMatch = objectKindLabel(row.obj.pcode).lowercase(Locale.ROOT).contains(needle)
            val descMatch = row.properties?.description?.lowercase(Locale.ROOT)?.contains(needle) == true
            nameMatch || idMatch || uuidMatch || kindMatch || descMatch
        }
        .sortedWith(compareBy<PcObjectRow>({ !it.isRoot }, { it.obj.localId }))
        .toList()
}

/** Render one [PcObjectRow] as a concise list entry showing root/child hierarchy and visibility state. */
fun formatPcObjectRowLine(row: PcObjectRow): String = buildString {
    append(if (row.isRoot) "[Root] " else "[Child of #${row.obj.parentId}] ")
    append(row.displayName())
    append(" (#${row.obj.localId}, ${objectKindLabel(row.obj.pcode)}) @ ")
    append(
        String.format(
            Locale.US,
            "%.1f, %.1f, %.1f",
            row.worldPosition.x,
            row.worldPosition.y,
            row.worldPosition.z,
        ),
    )
    if (row.isDerendered) append(" [Derendered]")
    if (row.isBlacklisted) append(" [Blacklisted]")
    if (row.hasSharedMedia) append(" [MOAP]")
}

/**
 * Interactive Objects panel (1060) replacing the read-only [PcInfoPanel] text
 * dump. Backed live by `session.scene.snapshot()`, synchronized bidirectionally
 * with [PcObjectSelectionModel], and wired to existing [ViewerSession] actions.
 */
class PcObjectsPanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val selectionModel: PcObjectSelectionModel,
    private val gridKey: String,
    private val username: String,
    private val onFocusCamera: (Vec3, String) -> Unit,
    private val onPayObject: (localId: Long, fullId: Uuid, cachedProps: ObjectProperties?) -> Unit,
    private val onInspectObject: (PcSelectedObject) -> Unit,
    private val onEditMaterials: (Uuid) -> Unit,
    private val onVisibilityChanged: () -> Unit,
    private val onStatus: (String) -> Unit,
    private val mediaTracker: ObjectMediaTracker? = null,
    private val onOpenSharedMedia: ((Uuid, Int) -> Unit)? = null,
) : JPanel(BorderLayout(6, 6)) {

    private val filterField = JTextField(20)
    private val rootsOnlyBox = JCheckBox(PcStrings.desktop("Roots only"), false)
    private val refreshButton = JButton(PcStrings.shell("commerce_linden_payment_modal_refresh"))
    private val summaryLabel = JLabel(PcStrings.desktop("Objects: 0"))

    private val listModel = DefaultListModel<String>()
    private val objectList = JList(listModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }

    private val focusButton = JButton(PcStrings.desktop("Focus Camera"))
    private val teleportButton = JButton(PcStrings.desktop("Teleport"))
    private val payButton = JButton(PcStrings.desktop("Pay"))
    private val derenderButton = JButton(PcStrings.desktop("Derender"))
    private val restoreButton = JButton(PcStrings.desktop("Restore"))
    private val blacklistButton = JButton(PcStrings.desktop("Blacklist Asset"))
    private val blockButton = JButton(PcStrings.desktop("Block Object"))
    private val inspectButton = JButton(PcStrings.desktop("Inspect"))
    private val editMaterialsButton = JButton(PcStrings.desktop("Edit Materials"))
    private val openSharedMediaButton = JButton(PcStrings.desktop("Open Shared Media")).apply { isEnabled = false }

    private var allRows: List<PcObjectRow> = emptyList()
    private var filteredRows: List<PcObjectRow> = emptyList()
    private var syncingSelection = false

    private val unsubscribeSelection: () -> Unit

    init {
        border = BorderFactory.createEmptyBorder(6, 6, 6, 6)

        val filterBar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
        filterBar.add(JLabel(PcStrings.desktop("Filter:")))
        filterField.toolTipText = PcStrings.desktop("Filter by object name, local ID, UUID, or kind")
        filterBar.add(filterField)
        filterBar.add(rootsOnlyBox)
        filterBar.add(refreshButton)
        filterBar.add(summaryLabel)

        val actionsBar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        actionsBar.add(focusButton)
        actionsBar.add(teleportButton)
        actionsBar.add(payButton)
        actionsBar.add(derenderButton)
        actionsBar.add(restoreButton)
        actionsBar.add(blacklistButton)
        actionsBar.add(blockButton)
        actionsBar.add(inspectButton)
        actionsBar.add(editMaterialsButton)
        if (mediaTracker != null && onOpenSharedMedia != null) {
            actionsBar.add(openSharedMediaButton)
        }

        val north = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(filterBar)
            add(actionsBar)
        }
        add(north, BorderLayout.NORTH)
        add(JScrollPane(objectList), BorderLayout.CENTER)

        filterField.onDocumentChange { applyFilterAndRender() }
        rootsOnlyBox.addActionListener { applyFilterAndRender() }
        refreshButton.addActionListener { refresh() }

        objectList.addListSelectionListener { e ->
            if (e.valueIsAdjusting || syncingSelection) return@addListSelectionListener
            val row = selectedRow()
            syncingSelection = true
            try {
                if (row == null) {
                    selectionModel.clear()
                } else {
                    selectionModel.select(rowToSelection(row))
                }
            } finally {
                syncingSelection = false
            }
            updateActionButtons()
        }

        focusButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            onFocusCamera(row.worldPosition, row.displayName())
        }
        teleportButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val region = session.region.value?.name
            if (region.isNullOrBlank()) {
                onStatus("No region yet — teleport is unavailable.")
                return@addActionListener
            }
            val pos = row.worldPosition
            teleportButton.isEnabled = false
            onStatus("Teleporting to $region (${pos.x.toInt()}, ${pos.y.toInt()}, ${pos.z.toInt()})…")
            scope.launch {
                try {
                    session.teleport(region, pos.x, pos.y, pos.z)
                    SwingUtilities.invokeLater {
                        onStatus("Teleported to ${row.displayName()} in $region.")
                        updateActionButtons()
                    }
                } catch (e: Exception) {
                    SwingUtilities.invokeLater {
                        onStatus("Teleport failed: ${e.message ?: e.javaClass.simpleName}")
                        updateActionButtons()
                    }
                }
            }
        }
        payButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            onPayObject(row.obj.localId, fullId, row.properties)
        }
        derenderButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            session.derender(fullId)
            onVisibilityChanged()
            refresh()
            onStatus("Derendered ${row.displayName()} for this session.")
        }
        restoreButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            session.underender(fullId)
            onVisibilityChanged()
            refresh()
            onStatus("Restored ${row.displayName()}.")
        }
        blacklistButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val assetId = firstBlacklistCandidate(row.obj)
            if (assetId == null) {
                onStatus(PcObjectActionAvailability.MISSING_BLACKLIST_ASSET_TOOLTIP)
                return@addActionListener
            }
            session.blacklistAsset(assetId)
            AssetBlacklistStore.save(session, gridKey, username)
            onVisibilityChanged()
            refresh()
            onStatus("Blacklisted asset $assetId (${row.displayName()}).")
        }
        blockButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            val label = row.displayName()
            scope.launch {
                val res = runCatching { session.addMute(MuteType.OBJECT, fullId, label) }
                SwingUtilities.invokeLater {
                    if (res.isSuccess) {
                        onStatus("Blocked object $label.")
                    } else {
                        val err = res.exceptionOrNull()
                        onStatus("Block failed: ${err?.message ?: err?.javaClass?.simpleName}")
                    }
                }
            }
        }
        inspectButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            onInspectObject(rowToSelection(row))
        }
        editMaterialsButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            onEditMaterials(fullId)
        }
        openSharedMediaButton.addActionListener {
            val row = selectedRow() ?: return@addActionListener
            val fullId = row.obj.fullId ?: return@addActionListener
            val tracker = mediaTracker ?: return@addActionListener
            val face = PcSharedMediaLogic.listMediaFaces(tracker, fullId).firstOrNull()?.first ?: 0
            onOpenSharedMedia?.invoke(fullId, face)
        }

        unsubscribeSelection = selectionModel.addObjectListener { sel ->
            SwingUtilities.invokeLater { syncFromSelectionModel(sel) }
        }

        refresh()
    }

    /** Re-read `session.scene.snapshot()` and refresh the visible list, EDT-safe. */
    fun refresh() {
        val snapshot = session.scene.snapshot()
        val rows = snapshot.map { obj ->
            val worldPos = session.scene.worldTransform(obj)?.first ?: obj.position
            val props = obj.fullId?.let { session.propertiesStore[it] }
            val derendered = obj.fullId?.let { session.isDerendered(it) } ?: false
            val blacklisted = session.isHidden(obj) && !derendered
            val hasCandidate = firstBlacklistCandidate(obj) != null
            val hasMedia = mediaTracker != null && obj.fullId?.let {
                PcSharedMediaLogic.listMediaFaces(mediaTracker, it).isNotEmpty()
            } == true
            PcObjectRow(
                obj = obj,
                worldPosition = worldPos,
                properties = props,
                isDerendered = derendered,
                isBlacklisted = blacklisted,
                hasBlacklistCandidate = hasCandidate,
                hasSharedMedia = hasMedia,
            )
        }
        val apply = {
            allRows = rows
            applyFilterAndRender()
        }
        if (SwingUtilities.isEventDispatchThread()) apply() else SwingUtilities.invokeLater(apply)
    }

    fun stop() {
        unsubscribeSelection()
    }

    private fun selectedRow(): PcObjectRow? = filteredRows.getOrNull(objectList.selectedIndex)

    private fun rowToSelection(row: PcObjectRow): PcSelectedObject = PcSelectedObject(
        localId = row.obj.localId,
        fullId = row.obj.fullId,
        worldPosition = row.worldPosition,
        properties = row.properties,
    )

    private fun applyFilterAndRender() {
        filteredRows = filterAndSortPcObjectRows(
            rows = allRows,
            query = filterField.text,
            rootsOnly = rootsOnlyBox.isSelected,
        )
        val rootCount = allRows.count { it.isRoot }
        summaryLabel.text = "${filteredRows.size} / ${allRows.size} ($rootCount roots)"
        syncingSelection = true
        try {
            listModel.clear()
            for (row in filteredRows) {
                listModel.addElement(formatPcObjectRowLine(row))
            }
            val currentSel = selectionModel.selected
            if (currentSel != null) {
                val idx = filteredRows.indexOfFirst { it.obj.localId == currentSel.localId }
                if (idx >= 0) {
                    objectList.selectedIndex = idx
                    objectList.ensureIndexIsVisible(idx)
                } else {
                    objectList.clearSelection()
                }
            }
        } finally {
            syncingSelection = false
        }
        updateActionButtons()
    }

    private fun syncFromSelectionModel(sel: PcSelectedObject?) {
        if (syncingSelection) return
        if (sel != null && allRows.none { it.obj.localId == sel.localId }) {
            refresh()
            return
        }
        syncingSelection = true
        try {
            if (sel == null) {
                objectList.clearSelection()
            } else {
                val idx = filteredRows.indexOfFirst { it.obj.localId == sel.localId }
                if (idx >= 0) {
                    objectList.selectedIndex = idx
                    objectList.ensureIndexIsVisible(idx)
                } else {
                    objectList.clearSelection()
                }
            }
        } finally {
            syncingSelection = false
        }
        updateActionButtons()
    }

    private fun updateActionButtons() {
        val row = selectedRow()
        val avail = resolvePcObjectActionAvailability(
            hasSelection = row != null,
            fullId = row?.obj?.fullId,
            isDerendered = row?.isDerendered ?: false,
            hasBlacklistCandidate = row?.hasBlacklistCandidate ?: false,
            hasWorldPosition = row != null,
        )
        val missingIdTip = avail.missingFullIdReason?.let { PcStrings.desktop(it) }
        val missingBlacklistTip = avail.missingBlacklistAssetReason?.let { PcStrings.desktop(it) }

        focusButton.isEnabled = avail.canFocusCamera
        teleportButton.isEnabled = avail.canTeleport
        payButton.isEnabled = avail.canPay
        payButton.toolTipText = if (avail.canPay) null else missingIdTip
        derenderButton.isEnabled = avail.canDerender
        derenderButton.toolTipText = if (avail.canDerender) null else missingIdTip
        restoreButton.isEnabled = avail.canRestore
        restoreButton.toolTipText = if (avail.canRestore) null else missingIdTip
        blacklistButton.isEnabled = avail.canBlacklist
        blacklistButton.toolTipText = if (avail.canBlacklist) null else missingBlacklistTip
        blockButton.isEnabled = avail.canBlock
        blockButton.toolTipText = if (avail.canBlock) null else missingIdTip
        inspectButton.isEnabled = avail.canInspect
        inspectButton.toolTipText = if (avail.canInspect) null else missingIdTip
        editMaterialsButton.isEnabled = avail.canEditMaterials
        editMaterialsButton.toolTipText = if (avail.canEditMaterials) null else missingIdTip
        openSharedMediaButton.isEnabled = row != null && row.hasSharedMedia && onOpenSharedMedia != null
    }
}
