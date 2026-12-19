package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.mode.TextModeSettings
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.SimObject
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * U-60 text-only client mode — the bridge app's shell-side piece.
 *
 * The core owns the four verb families and the fetch gate
 * (core/mode/TextModeSettings.kt, ViewerSession.kt touch/grab,
 * landmarks, gesture/animation verbs, the no-asset-fetch gates into
 * the fetchers); this file owns only what a shell must own: the
 * per-account text-mode settings file on disk, the pure helpers the
 * panel and the selftest share, and the bridge app's text-mode panel
 * — the object verbs, the landmark verbs, and the gesture/animation
 * verbs, wired to the live session.
 *
 * WinUI 3 shell position: the native shell's text-mode window is
 * the text-mode-ui-spec.md §1 shape (a mode of the session window,
 * six Radegast tabs + File/World menus, Narrator-walkable) — this
 * Swing panel is its parity reference, not a second text shell to
 * duplicate. When the WinUI shell gains its session window, this
 * panel translates to Windows parameters (keyboard-first, menu-bar
 * entry, resizable multi-window desktop UI); until then the WinUI
 * side is a spec note, not a build. D-U60.1 (which Windows surface
 * carries text mode) was decided by the spec session (text-mode-ui-
 * spec.md §1: WinUI 3 text-mode window + the Kotlin/JVM CLI shell
 * as the operator half; no C++ console host) — this file does not
 * re-decide it. E-1 sun/moon light stays a separate chunk (not
 * folded in); the full text shell (six tabs, two menus) is the
 * WinUI follow-up, not this panel.
 */

// ---- The per-account text-mode settings file store (D56.5/D59.6) -----------

/**
 * The shell's per-account text-mode settings file, next to the app
 * (the same home AppConfig and MacroStore use). The file carries the
 * core's `# linkpoint-text-mode-settings v1` format verbatim — the
 * core owns the format, the shell owns the path — and only the fetch
 * gate: the text-mode toggle itself lives in AppConfig (the shell
 * settings store), not in this file (text-mode-ui-spec.md §3/§17).
 */
object TextModeStore {
    const val SETTINGS_FILE_NAME = "linkpoint-text-mode-settings.txt"

    fun settingsFile(dir: File = AtomicFiles.appDir()): File = File(dir, SETTINGS_FILE_NAME)

    /** Missing or unreadable settings fail safe to the core defaults (assets fetch). */
    fun loadSettings(dir: File = AtomicFiles.appDir()): TextModeSettings {
        val text = AtomicFiles.readTextOrNull(settingsFile(dir)) ?: return TextModeSettings.DEFAULT
        return TextModeSettings.parse(text)
    }

    fun saveSettings(settings: TextModeSettings, dir: File = AtomicFiles.appDir()) {
        AtomicFiles.writeText(settingsFile(dir), settings.serialize())
    }
}

/** Parses a UUID the user typed (gesture item id, animation id); null when it is not a UUID. */
fun parseUuidOrNull(text: String): Uuid? = runCatching { Uuid.fromString(text.trim()) }.getOrNull()

/**
 * Whether the landmark Create button is enabled: the Landmarks
 * folder must be known (the shell has fetched inventory) and the
 * name must be non-blank. The core refuses the same two cases
 * (ViewerSession.createLandmark returns false); the UI disables
 * with the honest line instead of letting the click fail.
 */
fun landmarkCreateEnabled(folderKnown: Boolean, name: String): Boolean =
    folderKnown && name.trim().isNotEmpty()

/** One landmark row: name, description where the item carries one. */
fun formatLandmarkRow(item: InventoryItem): String =
    if (item.description.isBlank()) item.name else "${item.name} — ${item.description}"

/**
 * One nearby-object row. SimObject carries no display name (names
 * arrive over the ObjectName cap, not ObjectUpdate), so the row is
 * honest about what the scene store knows: the local id, the
 * avatar marker, and the region-space position.
 */
fun formatObjectRow(obj: SimObject): String {
    val kind = if (obj.isAvatar) "avatar" else "object"
    val p = obj.position
    return "$kind ${obj.localId} — (${p.x.toInt()}, ${p.y.toInt()}, ${p.z.toInt()})"
}

/**
 * The held-grab state (U-60 family 1): one grab at a time — a second
 * Grab while one is held is refused, never stacked — and the drag
 * clock the sim caps at 100 ms per update (ViewerSession.kt
 * moveGrabbedObject KDoc). The session sends the packets; this
 * class only remembers which object is held and when it last moved.
 */
class GrabState {
    var heldLocalId: Long? = null
        private set
    var heldFullId: Uuid? = null
        private set

    /** The grab offset the hold started with (zero for a plain grab); the drag re-sends it as the initial offset. */
    val grabOffsetInitial: FloatArray = floatArrayOf(0f, 0f, 0f)
    var lastMoveAtMs: Long = 0
        private set

    val isHolding: Boolean get() = heldLocalId != null

    /** Starts a hold; false when one is already held (the caller keeps the old hold). */
    fun start(localId: Long, fullId: Uuid?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (heldLocalId != null) return false
        heldLocalId = localId
        heldFullId = fullId
        lastMoveAtMs = nowMs
        return true
    }

    /** Marks a drag update; returns the milliseconds since the last one, clamped to the sim's 100 ms cap. */
    fun moveTick(nowMs: Long = System.currentTimeMillis()): Long {
        val since = (nowMs - lastMoveAtMs).coerceIn(0L, 100L)
        lastMoveAtMs = nowMs
        return since
    }

    /** Releases the hold; returns the held local id, or null when nothing was held. */
    fun release(): Long? {
        val held = heldLocalId ?: return null
        heldLocalId = null
        heldFullId = null
        return held
    }
}

// ---- The bridge app's text-mode panel ---------------------------------------

/**
 * The Text mode tab: the U-60 verb UI over the live session.
 *
 * Objects: the nearby-object list comes from the SceneStore
 * snapshot — ObjectUpdate keeps flowing into it even with the
 * no-asset-fetch gate on (D60.4), so the list is live in text
 * mode, gated or not. Touch is tap (grab + de-grab, the libomv
 * ClickObject shape); Grab holds until Release, and the four nudge
 * buttons drag the held object in 0.5 m steps. Tap and hold are
 * different buttons — the UI never collapses them into one
 * "click" (spec §13). The surface is always
 * [Messages.GrabSurfaceInfo.ZERO]: text mode has no pick, so it
 * never invents UV data.
 *
 * Landmarks: Create needs the Landmarks folder known (the button
 * stays disabled with the honest line until inventory is fetched);
 * Teleport sends the TeleportLandmarkRequest for the selected
 * landmark. Gestures play by inventory item id; animations start
 * and stop by animation UUID; "Stop all animations" is the
 * Radegast pulse. Every failure the core reports arrives as a
 * ViewerNotice in the session window's status bar (spec §13–§15)
 * — this panel never invents its own error text for a failed verb.
 * Object-sit has no verb (spec §13 gap G7) and is not offered.
 */
class TextModePanel(
    private val session: ViewerSession,
    private val scope: CoroutineScope,
    private val rlvaGates: PcRlvaGateProvider? = null,
    private val onStatus: (String) -> Unit,
) : JPanel(BorderLayout()) {
    private val objectModel = DefaultListModel<SimObject>()
    private val objectList = JList(objectModel)
    private val landmarkModel = DefaultListModel<InventoryItem>()
    private val landmarkList = JList(landmarkModel)
    private val grabState = GrabState()

    private val landmarkNameField = PcAccessibleControls.accessibleTextField("Landmark name", columns = 20)
    private val landmarkDescField = PcAccessibleControls.accessibleTextField("Landmark description", columns = 20)
    private val createLandmarkButton = JButton(PcStrings.desktop("Create landmark here"))
    private val landmarkHintLabel = JLabel(" ")
    private val gestureItemField = PcAccessibleControls.accessibleTextField("Gesture item UUID", columns = 36)
    private val animationIdField = PcAccessibleControls.accessibleTextField("Animation UUID", columns = 36)

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)

        // ---- Nearby objects: touch / grab / drag / release ----
        val objectsPane = JPanel(BorderLayout())
        objectList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        objectList.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? SimObject)?.let { text = formatObjectRow(it) }
                return c
            }
        }
        val objectButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val refreshObjectsButton = JButton(PcStrings.desktop("Refresh objects"))
        val touchButton = JButton(PcStrings.desktop("Touch"))
        val grabButton = JButton(PcStrings.desktop("Grab"))
        val releaseButton = JButton(PcStrings.desktop("Release"))
        val nudgeXPlus = JButton(PcStrings.desktop("Move +X"))
        val nudgeXMinus = JButton(PcStrings.desktop("Move −X"))
        val nudgeYPlus = JButton(PcStrings.desktop("Move +Y"))
        val nudgeYMinus = JButton(PcStrings.desktop("Move −Y"))
        objectButtons.add(refreshObjectsButton)
        objectButtons.add(touchButton)
        objectButtons.add(grabButton)
        objectButtons.add(releaseButton)
        objectButtons.add(nudgeXPlus)
        objectButtons.add(nudgeXMinus)
        objectButtons.add(nudgeYPlus)
        objectButtons.add(nudgeYMinus)
        objectsPane.add(JLabel(PcStrings.desktop("Nearby objects (from the scene — live even with no-asset-fetch on):")), BorderLayout.NORTH)
        objectsPane.add(JScrollPane(objectList), BorderLayout.CENTER)
        objectsPane.add(objectButtons, BorderLayout.SOUTH)
        add(objectsPane)

        refreshObjectsButton.addActionListener { refreshObjects() }
        touchButton.addActionListener { selectedObject()?.let { touch(it) } }
        grabButton.addActionListener { selectedObject()?.let { grab(it) } }
        releaseButton.addActionListener { release() }
        nudgeXPlus.addActionListener { nudge(0.5f, 0f) }
        nudgeXMinus.addActionListener { nudge(-0.5f, 0f) }
        nudgeYPlus.addActionListener { nudge(0f, 0.5f) }
        nudgeYMinus.addActionListener { nudge(0f, -0.5f) }

        // ---- Landmarks: create + teleport ----
        val landmarkPane = JPanel(BorderLayout())
        landmarkList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        landmarkList.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                (value as? InventoryItem)?.let { text = formatLandmarkRow(it) }
                return c
            }
        }
        val landmarkForm = JPanel(FlowLayout(FlowLayout.LEFT))
        landmarkForm.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Name:"), landmarkNameField, "Landmark name"))
        landmarkForm.add(landmarkNameField)
        landmarkForm.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Description:"), landmarkDescField, "Landmark description"))
        landmarkForm.add(landmarkDescField)
        landmarkForm.add(createLandmarkButton)
        val landmarkButtons = JPanel(FlowLayout(FlowLayout.LEFT))
        val refreshLandmarksButton = JButton(PcStrings.desktop("Refresh landmarks"))
        val teleportLandmarkButton = JButton(PcStrings.desktop("Teleport to landmark"))
        landmarkButtons.add(refreshLandmarksButton)
        landmarkButtons.add(teleportLandmarkButton)
        landmarkPane.add(JLabel(PcStrings.desktop("Landmarks (created at your current position):")), BorderLayout.NORTH)
        landmarkPane.add(JScrollPane(landmarkList), BorderLayout.CENTER)
        val landmarkSouth = JPanel(BorderLayout())
        landmarkSouth.add(landmarkForm, BorderLayout.NORTH)
        landmarkSouth.add(landmarkButtons, BorderLayout.CENTER)
        landmarkSouth.add(landmarkHintLabel, BorderLayout.SOUTH)
        landmarkPane.add(landmarkSouth, BorderLayout.SOUTH)
        add(landmarkPane)

        createLandmarkButton.addActionListener { createLandmark() }
        // The Create button follows the typed name live — an empty
        // name disables it with the honest line, without a click.
        landmarkNameField.onDocumentChange {
            updateLandmarkCreateState(
                runCatching { session.landmarksFolderId() }.getOrNull() != null,
            )
        }
        refreshLandmarksButton.addActionListener { refreshLandmarks() }
        teleportLandmarkButton.addActionListener {
            landmarkList.selectedValue?.let { item ->
                runVerb("Teleporting to landmark…") { session.teleportToLandmark(item.id) }
            }
        }

        // ---- Gestures + animations ----
        val gesturePane = JPanel(FlowLayout(FlowLayout.LEFT))
        gesturePane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Gesture item UUID:"), gestureItemField))
        gesturePane.add(gestureItemField)
        val playGestureButton = JButton(PcStrings.desktop("Play gesture"))
        gesturePane.add(playGestureButton)
        gesturePane.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Animation UUID:"), animationIdField))
        gesturePane.add(animationIdField)
        val startAnimButton = JButton(PcStrings.desktop("Start animation"))
        val stopAnimButton = JButton(PcStrings.desktop("Stop animation"))
        val stopAllButton = JButton(PcStrings.desktop("Stop all animations"))
        gesturePane.add(startAnimButton)
        gesturePane.add(stopAnimButton)
        gesturePane.add(stopAllButton)
        add(gesturePane)

        playGestureButton.addActionListener {
            val id = parseUuidOrNull(gestureItemField.text)
            if (id == null) {
                onStatus("That is not an inventory item UUID.")
            } else {
                scope.launch {
                    runCatching { session.playGesture(id) }.onFailure { e -> reportVerbError(e) }
                }
                onStatus("Playing gesture…")
            }
        }
        startAnimButton.addActionListener { animationVerb(animationIdField.text, start = true) }
        stopAnimButton.addActionListener { animationVerb(animationIdField.text, start = false) }
        stopAllButton.addActionListener { runVerb("Stopping all animations…") { session.stopAllAnimations() } }

        refreshObjects()
        refreshLandmarks()
    }

    private fun selectedObject(): SimObject? = objectList.selectedValue

    private fun refreshObjects() {
        val objects = runCatching { session.scene.snapshot() }.getOrNull().orEmpty()
            .filter { !it.isAvatar }
            .sortedBy { it.localId }
        SwingUtilities.invokeLater {
            objectModel.clear()
            objects.forEach { objectModel.addElement(it) }
        }
    }

    private fun refreshLandmarks() {
        val folderKnown = runCatching { session.landmarksFolderId() }.getOrNull() != null
        val landmarks = runCatching { session.landmarks() }.getOrNull().orEmpty()
        SwingUtilities.invokeLater {
            landmarkModel.clear()
            landmarks.forEach { landmarkModel.addElement(it) }
            updateLandmarkCreateState(folderKnown)
        }
    }

    /** The Create button + hint follow the folder state and the typed name, live. */
    private fun updateLandmarkCreateState(folderKnown: Boolean) {
        val nameOk = landmarkNameField.text.trim().isNotEmpty()
        createLandmarkButton.isEnabled = landmarkCreateEnabled(folderKnown, landmarkNameField.text)
        landmarkHintLabel.text = when {
            !folderKnown -> "Inventory still loading — landmarks need the Landmarks folder first."
            !nameOk -> "Give the landmark a name first."
            else -> " "
        }
    }

    private fun touch(obj: SimObject) {
        val maxTouch = rlvaGates?.maxTouchDistanceMeters()
        if (maxTouch != null) {
            val selfId = session.selfId
            val attachment = session.attachments.attachmentByLocalId(obj.localId)
                ?: obj.fullId?.let { session.attachments.attachmentByObjectId(it) }
            val isSelfAttached = attachment != null && selfId != null && attachment.agentId == selfId
            val attachPoint = attachment?.point?.id ?: 0
            val selfPos = selfId?.let { id ->
                session.scene.findByFullId(id)?.let { session.scene.worldTransform(it)?.first }
            }
            val objPos = session.scene.worldTransform(obj)?.first
            val distance = if (selfPos != null && objPos != null) {
                val dx = objPos.x - selfPos.x
                val dy = objPos.y - selfPos.y
                val dz = objPos.z - selfPos.z
                kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            } else {
                null
            }
            val check = PcRlvaUiGates.checkTouchDistance(
                distanceMeters = distance,
                maxTouchDistanceMeters = maxTouch,
                attachmentPoint = attachPoint,
                isSelfAttached = isSelfAttached,
            )
            if (!check.allowed) {
                onStatus(check.reason ?: "Touch blocked by RLVa")
                return
            }
        }
        // Text mode has no pick: the surface is always ZERO, never
        // invented UV data (spec §13). touchObject sends the grab
        // and, 50 ms later, the matching de-grab (the ClickObject
        // shape); both go on the live circuit.
        runVerb("Touched object ${obj.localId}.") {
            session.touchObject(obj.localId, Messages.GrabSurfaceInfo.ZERO)
        }
    }

    private fun grab(obj: SimObject) {
        if (!grabState.start(obj.localId, obj.fullId)) {
            onStatus("Already holding object ${grabState.heldLocalId} — release it first.")
            return
        }
        runVerb("Grabbing object ${obj.localId} — use Move, then Release.") {
            session.grabObject(obj.localId, floatArrayOf(0f, 0f, 0f), Messages.GrabSurfaceInfo.ZERO)
        }
    }

    private fun release() {
        val held = grabState.release() ?: run {
            onStatus("Nothing is grabbed.")
            return
        }
        runVerb("Released object $held.") {
            session.releaseGrab(held, Messages.GrabSurfaceInfo.ZERO)
        }
    }

    private fun nudge(dx: Float, dy: Float) {
        val fullId = grabState.heldFullId ?: run {
            onStatus("Grab an object first — there is nothing to move.")
            return
        }
        val obj = runCatching { session.scene.findByFullId(fullId) }.getOrNull() ?: run {
            onStatus("The grabbed object left the region.")
            return
        }
        val sinceMs = grabState.moveTick()
        val pos = obj.position
        val grabPosition = floatArrayOf(pos.x + dx, pos.y + dy, pos.z)
        runVerb("Moved the grabbed object.") {
            session.moveGrabbedObject(fullId, grabState.grabOffsetInitial, grabPosition, sinceMs, Messages.GrabSurfaceInfo.ZERO)
        }
    }

    private fun createLandmark() {
        val name = landmarkNameField.text.trim()
        val folderKnown = runCatching { session.landmarksFolderId() }.getOrNull() != null
        if (!landmarkCreateEnabled(folderKnown, name)) {
            refreshLandmarks()
            return
        }
        scope.launch {
            val created = runCatching {
                session.createLandmark(name, landmarkDescField.text.trim())
            }.getOrElse { e -> reportVerbError(e); return@launch }
            SwingUtilities.invokeLater {
                if (created) {
                    onStatus("Landmark \"$name\" requested — the simulator assigns its id.")
                    refreshLandmarks()
                }
            }
        }
    }

    private fun animationVerb(text: String, start: Boolean) {
        val id = parseUuidOrNull(text)
        if (id == null) {
            onStatus("That is not an animation UUID.")
            return
        }
        runVerb(if (start) "Starting animation…" else "Stopping animation…") {
            if (start) session.startAnimation(id) else session.stopAnimation(id)
        }
    }

    /** Runs a session verb off the UI thread; a verb that throws (not connected) reports plainly instead of crashing the tab. */
    private fun runVerb(doneText: String, verb: () -> Unit) {
        scope.launch {
            runCatching { verb() }
                .onSuccess { SwingUtilities.invokeLater { onStatus(doneText) } }
                .onFailure { e -> reportVerbError(e) }
        }
    }

    private fun reportVerbError(e: Throwable) {
        SwingUtilities.invokeLater {
            onStatus(e.message ?: e.javaClass.simpleName)
        }
    }
}
