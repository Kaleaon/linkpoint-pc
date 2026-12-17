package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraState
import app.linkpoint.core.scene.DirectorCurve
import app.linkpoint.core.scene.DirectorFormat
import app.linkpoint.core.scene.DirectorFocusMode
import app.linkpoint.core.scene.DirectorJoint
import app.linkpoint.core.scene.DirectorKeyframe
import app.linkpoint.core.scene.DirectorLockTarget
import app.linkpoint.core.scene.DirectorPlaybackMachine
import app.linkpoint.core.scene.DirectorPlaybackState
import app.linkpoint.core.scene.DirectorTrack
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Frame
import java.awt.Graphics
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.AbstractAction
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTextField
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.PI
import kotlin.math.abs

/**
 * Bridge-app U-66 piece (mirror cycle 33): the DIRECTOR floater +
 * timeline strip, per hidden_files/u66-director-spec.md (Session 177).
 *
 * The WinUI 3 shape (spec §1) is a child Window + a strip docked
 * above the session window's bottom bar, opened by a DIRECTOR button
 * in the header action row. The bridge translation is this non-modal
 * JDialog + a strip panel at its foot, opened by the DIRECTOR button
 * in the session window's header row (Main.kt) — the same floater
 * pattern as the Omnifilter editor (FILTER beside the composer).
 *
 * M2-live here: track editing + keyframe capture from the camera
 * state of record + playback driving the state of record + pace/lock
 * editing + undo/redo (100 steps) + DoF/lens fields (stored only) +
 * ffmpeg path field (editable, validated, never executed). M3-gated
 * rows are present but disabled with their honest line
 * (`NEEDS THE 3D VIEW (M3)`): in-world path drawing, format bars +
 * rule-of-thirds overlay, isolation + green screen, the free camera,
 * and RECORD. The RLVa gate is allow-all until U-42
 * (`rlva_camera_gate` false) — the window never claims protection it
 * does not have (spec §6.4).
 *
 * The dialog drives the session surface directly
 * (`setDirectorTrack` / `captureDirectorKeyframe` /
 * `playDirectorTrack` / `stopDirectorPlayback` / `scrubDirectorTo` /
 * `resumeDirectorPlayback` / `setDirectorLiveLock`); the core's
 * ~33 ms ticker publishes sampled camera states into the state of
 * record, and the dialog's 100 ms drive timer applies the state of
 * record to the 3D view while playback or a live lock is active.
 * Playback state itself is polled on the spec's 1 s timer (§13.3,
 * D-U66-9 — no 1 Hz event flood; the shell never steps the camera
 * from the poll). Closing the window returns the camera to the
 * pre-Director view and closes the strip with it (spec §1/§3.2).
 * Saving is explicit (SAVE) plus save-on-close with the dirty
 * prompt; there is no autosave (spec §11).
 */
class DirectorEditorDialog(
    owner: Frame,
    private val session: ViewerSession,
    private val gridKey: String,
    private val username: String,
    private val onCameraApplied: (CameraState) -> Unit,
) : JDialog(owner, "DIRECTOR", false) {

    /** The working document — published to the session on every edit (the session is the live document; the file is the saved copy). */
    private var doc: DirectorTrack = DirectorTrack(name = "")

    /** The selected keyframe's id, or null. */
    private var selectedKeyframeId: String? = null

    /** The camera state when the window opened — the return view (spec §3.2). */
    private val preDirectorView: CameraState = runCatching { session.cameraState.value }.getOrNull()
        ?: CameraState(Vec3(128f, 128f, 30f), Quat.IDENTITY, Vec3(129f, 128f, 30f), 1.0471975f, CameraMode.Flycam)

    private val history = DirectorHistory()
    private var dirty: Boolean = false
    private var populating: Boolean = false

    /** Wall time the current play started (for the derived playhead readout — the machine owns the clock, this is display only). */
    private var playStartedAtMs: Long = 0L
    /** The start delay the current play is using. */
    private var playDelayMs: Long = DirectorPlaybackMachine.DEFAULT_START_DELAY_MS

    private val statusLabel = locLabel("pc.ui.no_track_loaded_new_track_or_pick_one")
    private val nameField = JTextField(24)
    private val trackCombo = JComboBox<String>()
    private val curveCombo = JComboBox(arrayOf("Catmull-Rom", "Straight lines"))
    private val evenSpeedBox = locCheckBox("pc.ui.even_speed")
    private val totalDurationLabel = locLabel("pc.ui.total")
    private val formatCombo = JComboBox(DirectorFormat.entries.map { it.label }.toTypedArray())
    private val formatLabel = JLabel()
    private val fovSlider = JSlider(30, 120, 60)
    private val fovField = JTextField(6)
    private val rollSlider = JSlider(-180, 180, 0)
    private val rollField = JTextField(6)
    private val kfTimeField = JTextField(8)
    private val kfFovField = JTextField(6)
    private val kfRollField = JTextField(6)
    private val kfDurationField = JTextField(8)
    private val kfMeanSpeedLabel = locLabel("pc.ui.mean_speed")
    private val kfStopBox = locCheckBox("pc.ui.stop_here_hold_until_resume")
    private val lockLabel = locLabel("pc.ui.no_lock")
    private val jointCombo = JComboBox(DirectorJoint.entries.map { it.label }.toTypedArray())
    private val lockKindCombo = JComboBox(arrayOf("Avatar", "Object"))
    private val lockUuidField = JTextField(24)
    private val playButton = locButton("pc.ui.play")
    private val stopButton = locButton("pc.ui.stop")
    private val resumeButton = locButton("pc.ui.resume")
    private val loopBox = locCheckBox("pc.ui.loop")
    private val hideHudsBox = locCheckBox("pc.ui.hide_huds").apply { isSelected = true }
    private val delayField = JTextField("2", 4)
    private val playheadLabel = locLabel("pc.ui.playhead")
    private val apertureField = JTextField(8)
    private val focusModeCombo = JComboBox(arrayOf("Lock target", "Distance"))
    private val focusDistanceField = JTextField(8)
    private val ffmpegField = JTextField(28)
    private val recordButton = locButton("pc.ui.record").apply { isEnabled = false }
    private val strip = TimelineStrip()
    private val stripLiveRegion = PcLiveRegion(strip, preserveName = true)
    private var lastScrubTimeSeconds: Double = 0.0

    /** The 1 s poll (spec §13.3 D-U66-9): playback state + playhead readout only. */
    private val pollTimer = Timer(1000) { poll() }.apply { isRepeats = true }

    /** The 100 ms drive: applies the state of record to the 3D view while playback or a live lock is active. */
    private val driveTimer = Timer(100) { drive() }.apply { isRepeats = true }

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                close()
            }
        })
        // Escape ends playback at any point (spec §9).
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ESCAPE"), "director-stop")
        rootPane.actionMap.put("director-stop", object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                stopPlayback()
            }
        })
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("control Z"), "director-undo")
        rootPane.actionMap.put("director-undo", object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                undo()
            }
        })
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("control Y"), "director-redo")
        rootPane.actionMap.put("director-redo", object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                redo()
            }
        })

        val body = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        body.add(trackHeaderPanel())
        body.add(liveViewPanel())
        body.add(keyframePanel())
        body.add(playbackPanel())
        body.add(lensPanel())
        body.add(environmentPanel())
        body.add(recordingPanel())
        body.add(isolationPanel())
        body.add(freeCameraPanel())
        body.add(locLabel("pc.ui.timeline_click_a_marker_to_select_drag_to_move_i"))
        body.add(strip)
        body.add(
            row(
                PcAccessibleControls.accessibleActionButton(
                    text = "Previous",
                    accessibleName = "Previous keyframe",
                    accessibleDescription = "Select the previous keyframe on the timeline",
                ) { selectAdjacentKeyframe(-1) },
                PcAccessibleControls.accessibleActionButton(
                    text = "Next",
                    accessibleName = "Next keyframe",
                    accessibleDescription = "Select the next keyframe on the timeline",
                ) { selectAdjacentKeyframe(1) },
                PcAccessibleControls.accessibleActionButton(
                    text = "Scrub −",
                    accessibleName = "Scrub playhead backward",
                    accessibleDescription = "Scrub the playhead backward by 0.5 seconds",
                ) { scrubBy(-TIMELINE_SCRUB_STEP_SECONDS) },
                PcAccessibleControls.accessibleActionButton(
                    text = "Scrub +",
                    accessibleName = "Scrub playhead forward",
                    accessibleDescription = "Scrub the playhead forward by 0.5 seconds",
                ) { scrubBy(TIMELINE_SCRUB_STEP_SECONDS) },
                PcAccessibleControls.accessibleActionButton(
                    text = "Nudge −",
                    accessibleName = "Nudge keyframe earlier",
                    accessibleDescription = "Move the selected keyframe earlier by 0.25 seconds",
                ) { nudgeSelectedKeyframe(-TIMELINE_NUDGE_STEP_SECONDS) },
                PcAccessibleControls.accessibleActionButton(
                    text = "Nudge +",
                    accessibleName = "Nudge keyframe later",
                    accessibleDescription = "Move the selected keyframe later by 0.25 seconds",
                ) { nudgeSelectedKeyframe(TIMELINE_NUDGE_STEP_SECONDS) },
            ),
        )
        body.add(statusLabel)
        add(JScrollPane(body), BorderLayout.CENTER)
        refreshTrackList()
        refreshFromDoc()
        syncLiveViewFromSession()
        pack()
        setSize(720, 760)
        pollTimer.start()
        driveTimer.start()
    }

    // ---- Panels (spec §3) ---------------------------------------------------

    private fun row(vararg parts: java.awt.Component): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT)).apply { parts.forEach { add(it) } }

    private fun trackHeaderPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.track"))
        p.add(row(locLabel("pc.ui.name"), nameField, locButton("pc.ui.new_track").apply {
            addActionListener { newTrack() }
        }, locButton("pc.ui.save").apply {
            addActionListener { saveTrack() }
        }, locButton("pc.ui.delete").apply {
            addActionListener { deleteTrack() }
        }))
        p.add(row(locLabel("pc.ui.saved"), trackCombo, curveCombo, evenSpeedBox, totalDurationLabel))
        p.add(row(locLabel("pc.ui.format"), formatCombo, formatLabel))
        nameField.addActionListener { renameTrack() }
        trackCombo.addActionListener { if (!populating) loadSelectedTrack() }
        curveCombo.addActionListener {
            if (populating) return@addActionListener
            edit { it.copy(curve = if (curveCombo.selectedIndex == 0) DirectorCurve.CATMULL_ROM else DirectorCurve.STRAIGHT) }
        }
        evenSpeedBox.addActionListener {
            if (populating) return@addActionListener
            edit { it.withEvenSpeed(evenSpeedBox.isSelected) }
        }
        formatCombo.addActionListener {
            if (populating) return@addActionListener
            val f = DirectorFormat.entries.getOrNull(formatCombo.selectedIndex) ?: return@addActionListener
            edit { it.copy(format = f) }
        }
        return p
    }

    private fun liveViewPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.live_view_view_angle_roll_the_user_s_own_camera"))
        fovSlider.majorTickSpacing = 30
        fovSlider.paintTicks = true
        p.add(row(locLabel("pc.ui.view_angle"), fovSlider, fovField, JLabel("° (30–120)")))
        p.add(row(locLabel("pc.ui.roll"), rollSlider, rollField, JLabel("° (−180–+180)"), locButton("pc.ui.return_view").apply {
            addActionListener { returnToPreDirectorView() }
        }))
        fovSlider.addChangeListener {
            if (populating || fovSlider.valueIsAdjusting) return@addChangeListener
            fovField.text = fovSlider.value.toString()
            applyLiveView()
        }
        fovField.addActionListener {
            fovField.text.toIntOrNull()?.takeIf { it in 30..120 }?.let {
                populating = true
                fovSlider.value = it
                populating = false
                applyLiveView()
            }
        }
        rollSlider.addChangeListener {
            if (populating || rollSlider.valueIsAdjusting) return@addChangeListener
            rollField.text = rollSlider.value.toString()
            applyLiveView()
        }
        rollField.addActionListener {
            rollField.text.toIntOrNull()?.takeIf { it in -180..180 }?.let {
                populating = true
                rollSlider.value = it
                populating = false
                applyLiveView()
            }
        }
        return p
    }

    private fun keyframePanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.selected_keyframe"))
        p.add(row(locLabel("pc.ui.time_s"), kfTimeField, locLabel("pc.ui.view_angle"), kfFovField, locLabel("pc.ui.roll"), kfRollField))
        p.add(row(locLabel("pc.ui.segment_duration_s"), kfDurationField, kfMeanSpeedLabel, kfStopBox))
        p.add(row(locLabel("pc.ui.lock"), lockLabel, locLabel("pc.ui.joint"), jointCombo, locButton("pc.ui.lock_self").apply {
            addActionListener { lockSelf() }
        }, locButton("pc.ui.clear_lock").apply {
            addActionListener { clearLock() }
        }))
        p.add(row(locLabel("pc.ui.lock_uuid_avatar_object_no_name_shown"), lockKindCombo, lockUuidField, locButton("pc.ui.lock_uuid").apply {
            addActionListener { lockUuid() }
        }))
        p.add(row(
            locButton("pc.ui.keyframe_capture_from_live_view").apply { addActionListener { captureKeyframe() } },
            locButton("pc.ui.go_to").apply { addActionListener { goToSelected() } },
            locButton("pc.ui.update").apply { addActionListener { updateSelected() } },
            locButton("pc.ui.delete").apply { addActionListener { deleteSelected() } },
        ))
        kfTimeField.addActionListener { editSelectedTime() }
        kfFovField.addActionListener { editSelectedFov() }
        kfRollField.addActionListener { editSelectedRoll() }
        kfDurationField.addActionListener { editSelectedDuration() }
        kfStopBox.addActionListener {
            if (populating) return@addActionListener
            editSelected { it.copy(stop = kfStopBox.isSelected) }
        }
        return p
    }

    private fun playbackPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.playback"))
        p.add(row(playButton, stopButton, resumeButton, loopBox, hideHudsBox, locLabel("pc.ui.start_delay_s"), delayField, locButton("pc.ui.go_to_start").apply {
            addActionListener { scrubTo(0.0) }
        }))
        p.add(row(playheadLabel))
        playButton.addActionListener { play() }
        stopButton.addActionListener { stopPlayback() }
        resumeButton.addActionListener { resume() }
        return p
    }

    private fun lensPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.picture_lens_track_level_the_renderer_s_dof_valu"))
        p.add(row(locLabel("pc.ui.dof_aperture"), apertureField, locLabel("pc.ui.focus"), focusModeCombo, locLabel("pc.ui.distance_m"), focusDistanceField))
        apertureField.addActionListener {
            val v = apertureField.text.toFloatOrNull()
            edit { it.copy(lens = it.lens.copy(aperture = v)) }
        }
        focusModeCombo.addActionListener {
            if (populating) return@addActionListener
            val mode = if (focusModeCombo.selectedIndex == 0) DirectorFocusMode.LOCK_TARGET else DirectorFocusMode.DISTANCE
            edit { it.copy(lens = it.lens.copy(focusMode = mode)) }
        }
        focusDistanceField.addActionListener {
            val v = focusDistanceField.text.toFloatOrNull()
            edit { it.copy(lens = it.lens.copy(focusDistance = v)) }
        }
        return p
    }

    private fun environmentPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.environment_the_e_1_sun_moon_environment_control"))
        p.add(locLabel("pc.ui.environment_not_connected_the_e_1_c_abi_surface"))
        return p
    }

    private fun recordingPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.recording_ffmpeg_user_supplied_never_shipped_spe"))
        val ffmpeg = resolveFfmpeg(null)
        ffmpegField.text = ""
        p.add(row(locLabel("pc.ui.ffmpeg_path_empty_on_path"), ffmpegField, JLabel(if (ffmpeg != null) "FOUND: ${ffmpeg.path}" else "NO FFMPEG — INSTALL OR PICK ONE")))
        p.add(row(recordButton, locLabel("pc.ui.needs_the_3d_view_m3_record_is_disabled_until_m3")))
        p.add(locLabel("pc.tpl.director_destination", directorRecordDestination().path))
        p.add(locLabel("pc.ui.formats_at_v1_mp4_h_264_mov_prores_422_4444_webm"))
        recordButton.addActionListener {
            statusLabel.text = pcStr("pc.ui.recording_needs_the_3d_view_m3_the_frame_clock_i")
        }
        return p
    }

    private fun isolationPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.isolation_green_screen_m3"))
        p.add(locLabel("pc.ui.needs_the_3d_view_m3_everything_our_avatar_alone"))
        return p
    }

    private fun freeCameraPanel(): JPanel {
        val p = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
        p.add(locLabel("pc.ui.free_camera_m3_shell_side_the_orbit_controller_i"))
        p.add(locLabel("pc.ui.needs_the_3d_view_m3_drag_orbits_around_the_focu"))
        return p
    }

    // ---- Document edits ------------------------------------------------------

    /** Applies [change] to the working document as one undo step, publishes it to the session, and refreshes. */
    private fun edit(change: (DirectorTrack) -> DirectorTrack) {
        if (populating) return
        val next = change(doc)
        if (next == doc) return
        history.push(doc)
        doc = next
        dirty = true
        publish()
        refreshFromDoc()
    }

    /** Publishes the working document to the session (the live document). Skipped with an honest line while the track is unnamed. */
    private fun publish() {
        if (doc.name.isBlank()) {
            statusLabel.text = pcStr("pc.ui.name_the_track_first_play_and_record_stay_blocke")
            return
        }
        val ok = runCatching { session.setDirectorTrack(doc) }.getOrDefault(false)
        if (!ok) statusLabel.text = pcStr("pc.ui.the_track_was_refused_by_the_session_invalid_not")
    }

    private fun newTrack() {
        if (dirty) {
            val choice = JOptionPane.showConfirmDialog(this, "Save the current track first?", pcStr("pc.ui.unsaved_changes"), JOptionPane.YES_NO_CANCEL_OPTION)
            if (choice == JOptionPane.CANCEL_OPTION) return
            if (choice == JOptionPane.YES_OPTION) saveTrack()
        }
        history.clear()
        doc = DirectorTrack(name = "")
        selectedKeyframeId = null
        dirty = false
        populating = true
        nameField.text = ""
        nameField.requestFocus()
        populating = false
        refreshFromDoc()
        statusLabel.text = pcStr("pc.ui.new_track_name_it_then_capture_keyframes_from_th")
    }

    private fun renameTrack() {
        val name = nameField.text.trim()
        if (name.isEmpty()) {
            statusLabel.text = pcStr("pc.ui.name_the_track_first_play_and_record_stay_blocke")
            return
        }
        edit { it.copy(name = name) }
    }

    private fun saveTrack() {
        if (doc.name.isBlank()) {
            statusLabel.text = pcStr("pc.ui.name_the_track_first_nothing_to_save")
            return
        }
        val ok = DirectorTrackStore.saveTrack(doc, gridKey, username)
        if (ok) {
            dirty = false
            refreshTrackList()
            statusLabel.text = pcFmt("pc.tpl.saved_name", doc.name)
        } else {
            statusLabel.text = pcFmt("pc.tpl.could_not_save_track", doc.name)
        }
    }

    private fun deleteTrack() {
        val name = doc.name
        if (name.isBlank()) return
        val choice = JOptionPane.showConfirmDialog(this, "Delete track $name?", pcStr("pc.ui.delete_track"), JOptionPane.YES_NO_OPTION)
        if (choice != JOptionPane.YES_OPTION) return
        DirectorTrackStore.deleteTrack(name, gridKey, username)
        history.clear()
        doc = DirectorTrack(name = "")
        selectedKeyframeId = null
        dirty = false
        refreshTrackList()
        refreshFromDoc()
        statusLabel.text = pcFmt("pc.tpl.deleted_name", name)
    }

    private fun refreshTrackList() {
        populating = true
        trackCombo.removeAllItems()
        DirectorTrackStore.listTracks(gridKey, username).forEach { trackCombo.addItem(it) }
        trackCombo.selectedItem = doc.name.takeIf { it.isNotBlank() }
        populating = false
    }

    private fun loadSelectedTrack() {
        val name = trackCombo.selectedItem as? String ?: return
        val track = DirectorTrackStore.loadTrack(name, gridKey, username) ?: run {
            statusLabel.text = pcFmt("pc.tpl.could_not_load_corrupt", name)
            return
        }
        history.clear()
        doc = track
        selectedKeyframeId = null
        dirty = false
        publish()
        refreshFromDoc()
        statusLabel.text = pcFmt("pc.tpl.loaded_keyframes", name, track.keyframes.size)
    }

    private fun undo() {
        val prev = history.undo(doc) ?: run {
            statusLabel.text = pcStr("pc.ui.nothing_to_undo")
            return
        }
        doc = prev
        dirty = true
        publish()
        refreshFromDoc()
    }

    private fun redo() {
        val next = history.redo(doc) ?: run {
            statusLabel.text = pcStr("pc.ui.nothing_to_redo")
            return
        }
        doc = next
        dirty = true
        publish()
        refreshFromDoc()
    }

    // ---- Live view -----------------------------------------------------------

    private fun syncLiveViewFromSession() {
        val state = runCatching { session.cameraState.value }.getOrNull() ?: return
        populating = true
        fovSlider.value = (state.fovRadians * 180f / PI.toFloat()).toInt().coerceIn(30, 120)
        fovField.text = fovSlider.value.toString()
        rollSlider.value = (state.rollRadians() * 180f / PI.toFloat()).toInt().coerceIn(-180, 180)
        rollField.text = rollSlider.value.toString()
        populating = false
    }

    /** Publishes the slider view angle + roll to the live camera (the state of record) — stored to the track only on capture/update. */
    private fun applyLiveView() {
        val state = runCatching { session.cameraState.value }.getOrNull() ?: return
        val fov = (fovSlider.value * PI / 180.0).toFloat()
        val roll = (rollSlider.value * PI / 180.0).toFloat()
        // Roll composes onto the zero-roll look-at: rebuild from the
        // current forward, then apply the new fov + roll.
        val forward = state.rotation.rotate(Vec3(1f, 0f, 0f))
        val target = state.position + forward * 10f
        val rotation = CameraState.lookAt(state.position, target, roll)
        val next = state.copy(rotation = rotation, fovRadians = fov)
        runCatching { session.updateCameraState(next) }
        onCameraApplied(next)
    }

    private fun returnToPreDirectorView() {
        runCatching { session.updateCameraState(preDirectorView) }
        onCameraApplied(preDirectorView)
        syncLiveViewFromSession()
        statusLabel.text = pcStr("pc.ui.returned_to_the_pre_director_view")
    }

    // ---- Keyframes -----------------------------------------------------------

    private fun selectedKeyframe(): DirectorKeyframe? =
        selectedKeyframeId?.let { id -> doc.keyframes.firstOrNull { it.id == id } }

    /** Captures a keyframe from the live camera at the playhead (or 3 s after the last — row-add spacing, T18). */
    private fun captureKeyframe() {
        if (doc.name.isBlank()) {
            statusLabel.text = pcStr("pc.ui.name_the_track_first_capture_needs_a_named_track")
            return
        }
        publish()
        val at = doc.keyframes.lastOrNull()?.let { it.timeSeconds + it.durationSeconds } ?: 0.0
        val ok = runCatching { session.captureDirectorKeyframe(at) }.getOrDefault(false)
        if (!ok) {
            statusLabel.text = pcStr("pc.ui.capture_refused_the_session_rejected_the_keyfram")
            return
        }
        doc = runCatching { session.directorTrack.value }.getOrNull() ?: doc
        val captured = doc.keyframes.maxByOrNull { it.timeSeconds }
        selectedKeyframeId = captured?.id
        dirty = true
        refreshFromDoc()
        statusLabel.text = pcFmt("pc.tpl.captured_keyframe", captured?.timeSeconds ?: at, captureCameraSpec(runCatching { session.cameraState.value }.getOrNull() ?: preDirectorView))
    }

    private fun goToSelected() {
        val kf = selectedKeyframe() ?: return
        scrubTo(kf.timeSeconds)
    }

    private fun scrubTo(timeSeconds: Double) {
        lastScrubTimeSeconds = timeSeconds.coerceIn(0.0, doc.totalDuration().coerceAtLeast(0.0))
        val ok = runCatching { session.scrubDirectorTo(timeSeconds) }.getOrDefault(false)
        if (ok) {
            runCatching { session.cameraState.value }.onSuccess { onCameraApplied(it) }
            syncLiveViewFromSession()
        } else {
            statusLabel.text = pcStr("pc.ui.scrub_refused_rlva_gate_or_no_track")
        }
    }

    private fun selectAdjacentKeyframe(delta: Int) {
        val keyframes = doc.keyframes
        if (keyframes.isEmpty()) {
            stripLiveRegion.announce("No keyframes on timeline", assertive = false)
            return
        }
        val currentIdx = keyframes.indexOfFirst { it.id == selectedKeyframeId }
        val nextIdx = when {
            currentIdx < 0 -> if (delta >= 0) 0 else keyframes.lastIndex
            else -> (currentIdx + delta).coerceIn(0, keyframes.lastIndex)
        }
        val kf = keyframes[nextIdx]
        selectedKeyframeId = kf.id
        lastScrubTimeSeconds = kf.timeSeconds
        refreshFromDoc()
        stripLiveRegion.announce(
            "Selected keyframe ${nextIdx + 1} of ${keyframes.size} at %.2f s".format(kf.timeSeconds),
            assertive = false,
        )
    }

    private fun scrubBy(deltaSeconds: Double) {
        val total = doc.totalDuration().coerceAtLeast(1.0)
        val next = (lastScrubTimeSeconds + deltaSeconds).coerceIn(0.0, total)
        scrubTo(next)
        stripLiveRegion.announce("Scrubbed playhead to %.2f s".format(next), assertive = false)
    }

    private fun nudgeSelectedKeyframe(deltaSeconds: Double) {
        val kf = selectedKeyframe()
        if (kf == null) {
            stripLiveRegion.announce("Select a keyframe before nudging", assertive = false)
            return
        }
        val idx = doc.keyframes.indexOfFirst { it.id == kf.id }
        if (idx < 0) return
        val nextTime = (kf.timeSeconds + deltaSeconds).coerceAtLeast(0.0)
        edit { it.withKeyframeTime(idx, nextTime) }
        selectedKeyframeId = kf.id
        lastScrubTimeSeconds = nextTime
        refreshFromDoc()
        stripLiveRegion.announce(
            "Moved keyframe ${idx + 1} to %.2f s".format(nextTime),
            assertive = false,
        )
    }

    /** Re-captures the selected keyframe from the current live view — it keeps its time, duration, stop, lock (spec §3.3). */
    private fun updateSelected() {
        val kf = selectedKeyframe() ?: return
        val state = runCatching { session.cameraState.value }.getOrNull() ?: return
        val updated = DirectorKeyframe.fromCameraState(state, kf.timeSeconds, kf.durationSeconds)
            .copy(id = kf.id, stop = kf.stop, lock = kf.lock)
        edit { it.withKeyframe(updated) }
        statusLabel.text = pcFmt("pc.tpl.updated_keyframe", kf.timeSeconds)
    }

    private fun deleteSelected() {
        val kf = selectedKeyframe() ?: return
        edit { it.withoutKeyframe(kf.id) }
        selectedKeyframeId = null
    }

    private fun editSelected(change: (DirectorKeyframe) -> DirectorKeyframe) {
        val kf = selectedKeyframe() ?: return
        edit { track -> track.withKeyframe(change(kf)) }
    }

    private fun editSelectedTime() {
        val kf = selectedKeyframe() ?: return
        val t = kfTimeField.text.toDoubleOrNull() ?: return
        edit { it.withKeyframeTime(doc.keyframes.indexOfFirst { k -> k.id == kf.id }, t) }
    }

    private fun editSelectedFov() {
        val kf = selectedKeyframe() ?: return
        val deg = kfFovField.text.toFloatOrNull() ?: return
        editSelected { it.copy(fovRadians = (deg * PI / 180.0).toFloat()) }
    }

    private fun editSelectedRoll() {
        val kf = selectedKeyframe() ?: return
        val deg = kfRollField.text.toFloatOrNull() ?: return
        val roll = (deg * PI / 180.0).toFloat()
        val forward = kf.rotation.rotate(Vec3(1f, 0f, 0f))
        val target = kf.position + forward * 10f
        editSelected { it.copy(rotation = CameraState.lookAt(kf.position, target, roll)) }
    }

    private fun editSelectedDuration() {
        val kf = selectedKeyframe() ?: return
        val d = kfDurationField.text.toDoubleOrNull() ?: return
        edit { it.withSegmentDuration(doc.keyframes.indexOfFirst { k -> k.id == kf.id }, d) }
    }

    // ---- Lock (spec §6) ------------------------------------------------------

    /** The lock from the camera's focus, M2 shape: the self avatar at the chosen joint (Alt+click picking needs the M3 view). */
    private fun lockSelf() {
        val joint = DirectorJoint.entries.getOrNull(jointCombo.selectedIndex) ?: return
        // agentId is private on the session; selfId is the public
        // accessor (null before login — the window only opens on a live
        // session, so this is a guard, not a path).
        val self = session.selfId ?: return
        val target = DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, self, joint)
        val ok = runCatching { session.setDirectorLiveLock(target) }.getOrDefault(false)
        lockLabel.text = if (ok) "LOCKED · AVATAR · ${joint.label.uppercase()}" else "LOCK REFUSED (RLVa gate)"
        statusLabel.text = if (ok) "Live lock on the self avatar (${joint.label}) — no name shown, kind + joint only." else "Lock refused."
    }

    private fun lockUuid() {
        val id = runCatching { Uuid.fromString(lockUuidField.text.trim()) }.getOrNull()
        if (id == null) {
            statusLabel.text = pcStr("pc.ui.that_is_not_a_valid_avatar_object_uuid")
            return
        }
        // An avatar target carries a joint; an object target carries
        // none (the core's isWellFormed rule — a malformed lock is
        // refused, never published).
        val target = if (lockKindCombo.selectedIndex == 0) {
            val joint = DirectorJoint.entries.getOrNull(jointCombo.selectedIndex) ?: return
            DirectorLockTarget(DirectorLockTarget.Kind.AVATAR, id, joint)
        } else {
            DirectorLockTarget(DirectorLockTarget.Kind.OBJECT, id, null)
        }
        val ok = runCatching { session.setDirectorLiveLock(target) }.getOrDefault(false)
        lockLabel.text = if (ok) "LOCKED · ${target.kind} · ${target.joint?.label?.uppercase() ?: ""}" else "LOCK REFUSED (RLVa gate)"
    }

    private fun clearLock() {
        runCatching { session.setDirectorLiveLock(null) }
        lockLabel.text = pcStr("pc.ui.no_lock")
    }

    // ---- Playback (spec §9) --------------------------------------------------

    private fun play() {
        if (doc.name.isBlank()) {
            statusLabel.text = pcStr("pc.ui.name_the_track_first_play_stays_blocked_until_th")
            return
        }
        if (doc.keyframes.isEmpty()) {
            statusLabel.text = pcStr("pc.ui.play_is_disabled_on_an_empty_track_capture_a_key")
            return
        }
        publish()
        val delayMs = (delayField.text.toDoubleOrNull() ?: 2.0).coerceIn(0.0, 10.0).let { (it * 1000).toLong() }
        playDelayMs = delayMs
        playStartedAtMs = System.currentTimeMillis()
        val ok = runCatching { session.playDirectorTrack(loopBox.isSelected, delayMs) }.getOrDefault(false)
        if (!ok) {
            statusLabel.text = pcStr("pc.ui.playback_refused_rlva_gate_or_invalid_track")
            return
        }
        statusLabel.text = pcFmt("pc.tpl.playing_track", doc.name)
    }

    private fun stopPlayback() {
        runCatching { session.stopDirectorPlayback() }
        runCatching { session.cameraState.value }.onSuccess { onCameraApplied(it) }
        syncLiveViewFromSession()
        statusLabel.text = pcStr("pc.ui.playback_stopped_camera_returned_to_the_pre_play")
    }

    private fun resume() {
        val ok = runCatching { session.resumeDirectorPlayback() }.getOrDefault(false)
        if (!ok) statusLabel.text = pcStr("pc.ui.nothing_held_to_resume")
    }

    /** The 1 s poll (spec §13.3): state + playhead readout only — the camera is never stepped from the poll. */
    private fun poll() {
        val state = runCatching { session.directorState.value }.getOrNull() ?: return
        val total = doc.totalDuration()
        val elapsed = if (playStartedAtMs > 0L) (System.currentTimeMillis() - playStartedAtMs) / 1000.0 else 0.0
        val head = when (state) {
            DirectorPlaybackState.IDLE -> 0.0
            DirectorPlaybackState.DELAY -> 0.0
            else -> (elapsed - playDelayMs / 1000.0).coerceIn(0.0, total)
        }
        playheadLabel.text = pcStr("pc.ui.playhead_1f_1f_s_s").format(head, total, state.name.lowercase())
        playButton.isEnabled = state == DirectorPlaybackState.IDLE && doc.keyframes.isNotEmpty() && doc.name.isNotBlank()
        resumeButton.isEnabled = state == DirectorPlaybackState.STOP_HOLD
        stopButton.isEnabled = state != DirectorPlaybackState.IDLE
        strip.repaint()
    }

    /** Applies the state of record to the 3D view while playback or a live lock is active. */
    private fun drive() {
        if (!isVisible) return
        val state = runCatching { session.directorState.value }.getOrNull() ?: return
        if (state == DirectorPlaybackState.IDLE) return
        runCatching { session.cameraState.value }.onSuccess { onCameraApplied(it) }
    }

    // ---- Refresh / close ------------------------------------------------------

    private fun refreshFromDoc() {
        populating = true
        nameField.text = doc.name
        curveCombo.selectedIndex = if (doc.curve == DirectorCurve.CATMULL_ROM) 0 else 1
        evenSpeedBox.isSelected = doc.evenSpeed
        totalDurationLabel.text = pcStr("pc.ui.total_1f_s").format(doc.totalDuration())
        formatCombo.selectedIndex = DirectorFormat.entries.indexOf(doc.format).coerceAtLeast(0)
        formatLabel.text = formatBarsLabel(doc.format, 1920, 1080)
        apertureField.text = doc.lens.aperture?.toString() ?: ""
        focusModeCombo.selectedIndex = if (doc.lens.focusMode == DirectorFocusMode.LOCK_TARGET) 0 else 1
        focusDistanceField.text = doc.lens.focusDistance?.toString() ?: ""
        val kf = selectedKeyframe()
        if (kf != null) {
            kfTimeField.text = "%.3f".format(kf.timeSeconds)
            kfFovField.text = "%.1f".format(kf.fovRadians * 180f / PI.toFloat())
            kfRollField.text = "%.1f".format(kf.rotation.let { q ->
                val forward = q.rotate(Vec3(1f, 0f, 0f))
                // Roll around the view axis, extracted via the look-at
                // convention (0 for a zero-roll look-at).
                CameraState(kf.position, q, kf.position + forward * 10f, kf.fovRadians, CameraMode.Flycam).rollRadians() * 180f / PI.toFloat()
            })
            kfDurationField.text = if (doc.keyframes.lastOrNull()?.id == kf.id) "—" else "%.3f".format(kf.durationSeconds)
            val idx = doc.keyframes.indexOfFirst { it.id == kf.id }
            kfMeanSpeedLabel.text = pcStr("pc.ui.mean_speed_2f_m_s").format(doc.meanSpeed(idx))
            kfStopBox.isSelected = kf.stop
            lockLabel.text = kf.lock?.let { l ->
                "LOCKED · ${l.kind} · ${l.joint?.label?.uppercase() ?: ""}"
            } ?: "NO LOCK"
        } else {
            kfTimeField.text = ""
            kfFovField.text = ""
            kfRollField.text = ""
            kfDurationField.text = ""
            kfMeanSpeedLabel.text = pcStr("pc.ui.mean_speed")
            kfStopBox.isSelected = false
            lockLabel.text = pcStr("pc.ui.no_lock")
        }
        populating = false
        strip.repaint()
    }

    private fun close() {
        if (dirty) {
            val choice = JOptionPane.showConfirmDialog(
                this, "Save ${doc.name.ifBlank { "the track" }} before closing?", pcStr("pc.ui.unsaved_changes"),
                JOptionPane.YES_NO_CANCEL_OPTION,
            )
            if (choice == JOptionPane.CANCEL_OPTION) return
            if (choice == JOptionPane.YES_OPTION) saveTrack()
        }
        pollTimer.stop()
        driveTimer.stop()
        runCatching { session.stopDirectorPlayback() }
        runCatching { session.updateCameraState(preDirectorView) }
        onCameraApplied(preDirectorView)
        isVisible = false
        dispose()
    }

    /** The timeline strip (spec §4): fixed-fit in v1 — the whole track is visible; keyframe markers, playhead, click/drag/double-click + keyboard scrub/step/nudge. */
    private inner class TimelineStrip : JPanel() {
        init {
            preferredSize = Dimension(680, 64)
            getAccessibleContext().accessibleName = "Director timeline strip"
            getAccessibleContext().accessibleDescription =
                "Use Left and Right arrows to scrub playhead, Up and Down arrows to select previous or next keyframe, Shift+Left and Shift+Right to nudge the selected keyframe, Home to jump to start, or drag with the mouse."
            PcAccessibleControls.bindDirectionalPan(
                component = this,
                actionPrefix = "director-timeline",
                onStep = { dx, dy ->
                    if (dx != 0) scrubBy(dx * TIMELINE_SCRUB_STEP_SECONDS)
                    else if (dy != 0) selectAdjacentKeyframe(dy)
                },
                onHome = {
                    scrubTo(0.0)
                    stripLiveRegion.announce("Scrubbed playhead to 0.00 s", assertive = false)
                },
            )
            val focusedInput = getInputMap(JComponent.WHEN_FOCUSED)
            focusedInput.put(
                KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.SHIFT_DOWN_MASK),
                "director-timeline-nudge-left",
            )
            focusedInput.put(
                KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK),
                "director-timeline-nudge-right",
            )
            actionMap.put("director-timeline-nudge-left", object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    nudgeSelectedKeyframe(-TIMELINE_NUDGE_STEP_SECONDS)
                }
            })
            actionMap.put("director-timeline-nudge-right", object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent?) {
                    nudgeSelectedKeyframe(TIMELINE_NUDGE_STEP_SECONDS)
                }
            })
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.clickCount == 2) {
                        val t = xToTime(e.x)
                        scrubTo(t)
                        return
                    }
                    val kf = nearestKeyframe(e.x)
                    if (kf != null) {
                        selectedKeyframeId = kf.id
                        lastScrubTimeSeconds = kf.timeSeconds
                        refreshFromDoc()
                        val idx = doc.keyframes.indexOfFirst { it.id == kf.id }
                        if (idx >= 0) {
                            stripLiveRegion.announce(
                                "Selected keyframe ${idx + 1} of ${doc.keyframes.size} at %.2f s".format(kf.timeSeconds),
                                assertive = false,
                            )
                        }
                    } else {
                        scrubTo(xToTime(e.x))
                    }
                }

                override fun mousePressed(e: MouseEvent) {
                    requestFocusInWindow()
                    dragKeyframe = nearestKeyframe(e.x)
                    if (dragKeyframe != null) history.push(doc)
                }

                override fun mouseReleased(e: MouseEvent) {
                    if (dragKeyframe != null && dragMoved) {
                        dirty = true
                        publish()
                        refreshFromDoc()
                    }
                    dragKeyframe = null
                    dragMoved = false
                }
            })
            addMouseMotionListener(object : MouseAdapter() {
                override fun mouseDragged(e: MouseEvent) {
                    val kf = dragKeyframe ?: run {
                        // Hold the playhead: the live camera follows the scrub (RLVa-gated).
                        scrubTo(xToTime(e.x))
                        return
                    }
                    val idx = doc.keyframes.indexOfFirst { it.id == kf.id }
                    if (idx < 0) return
                    val t = xToTime(e.x)
                    dragMoved = true
                    doc = if (e.isShiftDown) {
                        // Shift+drag writes the segment's speed (§5, T19).
                        doc.withSegmentDuration(idx, (t - kf.timeSeconds + kf.durationSeconds).coerceAtLeast(0.1))
                    } else {
                        doc.withKeyframeTime(idx, t)
                    }
                    selectedKeyframeId = kf.id
                    refreshFromDoc()
                }
            })
        }

        private var dragKeyframe: DirectorKeyframe? = null
        private var dragMoved: Boolean = false

        private fun timeToX(t: Double): Int {
            val total = doc.totalDuration().coerceAtLeast(1.0)
            return (8 + t / total * (width - 16)).toInt()
        }

        private fun xToTime(x: Int): Double {
            val total = doc.totalDuration().coerceAtLeast(1.0)
            return ((x - 8).toDouble() / (width - 16).coerceAtLeast(1) * total).coerceIn(0.0, total)
        }

        private fun nearestKeyframe(x: Int): DirectorKeyframe? =
            doc.keyframes.minByOrNull { abs(timeToX(it.timeSeconds) - x) }
                ?.takeIf { abs(timeToX(it.timeSeconds) - x) <= 8 }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val total = doc.totalDuration().coerceAtLeast(1.0)
            g.drawLine(8, 32, width - 8, 32)
            for (kf in doc.keyframes) {
                val x = timeToX(kf.timeSeconds)
                val selected = kf.id == selectedKeyframeId
                if (selected) g.fillOval(x - 6, 26, 12, 12) else g.drawOval(x - 5, 27, 10, 10)
                if (kf.stop) g.drawString("HOLD", x - 12, 52)
            }
            // One dot each second (spec §4, T15) — M2 shows the markers
            // only on the strip; the in-world dots are M3.
            var s = 1.0
            while (s < total) {
                g.drawLine(timeToX(s), 30, timeToX(s), 34)
                s += 1.0
            }
            // The playhead (spec §13.3 — advanced by the 1 s poll).
            val elapsed = if (playStartedAtMs > 0L) (System.currentTimeMillis() - playStartedAtMs) / 1000.0 else 0.0
            val state = runCatching { session.directorState.value }.getOrNull()
            if (state != null && state != DirectorPlaybackState.IDLE) {
                val head = (elapsed - playDelayMs / 1000.0).coerceIn(0.0, total)
                val x = timeToX(head)
                g.drawLine(x, 8, x, 56)
            }
        }
    }

    companion object {
        private const val TIMELINE_SCRUB_STEP_SECONDS: Double = 0.5
        private const val TIMELINE_NUDGE_STEP_SECONDS: Double = 0.25
    }
}

/** Opens the Director floater (spec §1) — the bridge's DIRECTOR button target. */
fun openDirectorEditor(
    owner: Frame,
    session: ViewerSession,
    gridKey: String,
    username: String,
    onCameraApplied: (CameraState) -> Unit,
) {
    SwingUtilities.invokeLater {
        DirectorEditorDialog(owner, session, gridKey, username, onCameraApplied).apply { isVisible = true }
    }
}
