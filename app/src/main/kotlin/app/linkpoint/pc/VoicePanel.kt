package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceSessionState
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import app.linkpoint.base.Uuid
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import javax.swing.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * Voice (Milestone 5) — the panel over the core's real voice stack.
 *
 * The base core now carries the whole signaling layer (landed in
 * linkpoint-base, docs/VOICE-SIGNALING.md): the SimulatorFeatures
 * `VoiceServerType` gate, parcel voice info, provisioning, SDP/ICE
 * trickle and the SLData channel protocol. The media engine is the
 * app's [WebRtcVoiceEngine] (webrtc-java), installed on
 * `session.voice` by the session window. This panel is the controls:
 *
 * - Join/Leave for the local (region/parcel) channel, gated by
 *   [evaluateJoin] — when the region is not WebRTC, or granted no
 *   voice caps, Join stays inoperative and the panel says exactly why
 *   instead of faking a connection.
 * - A participants list fed by the core's participants flow (the
 *   SLData mixer frames), with per-peer mute and volume.
 * - Mic/speaker pickers that drive BOTH the in-world sound output and
 *   the voice engine's device module (matched by device name).
 * - Open-mic mute, a push-to-talk mode, and the M4 local microphone
 *   check (real capture + meter; local only, used before joining).
 * - A group/P2P (multiagent) join row: channel + credentials are
 *   pasted from the call's invite — obtaining them via
 *   ChatSessionRequest is core work above this layer and is not
 *   pretended here.
 *
 * A live call can only be verified on a real grid from a real PC;
 * everything in this panel is wired to the real core APIs regardless.
 */

enum class VoiceStage {
    /** The region granted neither voice provisioning cap. */
    NO_VOICE_CAPS,

    /** Provisioning caps granted, but the core has no WebRTC signaling consumer — no channel can be joined. */
    SIGNALING_NOT_IN_CORE,
}

data class VoiceReadiness(
    val stage: VoiceStage,
    val provisioningCap: Boolean,
    val parcelCap: Boolean,
    val headline: String,
    val detail: String,
)

/** Pure readiness evaluation over the session's granted capability map. Covered by --selftest. */
fun evaluateVoice(capabilities: Map<String, String>): VoiceReadiness {
    val provisioning = capabilities.containsKey("ProvisionVoiceAccountRequest")
    val parcel = capabilities.containsKey("ParcelVoiceInfoRequest")
    return if (!provisioning && !parcel) {
        VoiceReadiness(
            VoiceStage.NO_VOICE_CAPS, false, false,
            "This region did not grant the voice caps.",
            "The core asks every region for ProvisionVoiceAccountRequest and ParcelVoiceInfoRequest at seed time; " +
                "this region offered neither, so there is no voice service here to join.",
        )
    } else {
        VoiceReadiness(
            VoiceStage.SIGNALING_NOT_IN_CORE, provisioning, parcel,
            "Voice provisioning exists here, but the core cannot open a voice channel yet.",
            "Granted: " + listOfNotNull(
                if (provisioning) "ProvisionVoiceAccountRequest" else null,
                if (parcel) "ParcelVoiceInfoRequest" else null,
            ).joinToString(", ") + ". Those caps only provision a voice account. Joining a channel needs the " +
                "WebRTC signaling flow (VoiceSignalingRequest, SDP offer/answer, ICE), which the base core does " +
                "not implement yet — so the Join button stops here rather than fake a connection. The microphone " +
                "check below is real but local: nothing is transmitted.",
        )
    }
}

data class VoiceGate(
    val canJoin: Boolean,
    val headline: String,
    val detail: String,
)

/**
 * Whether the local channel may be joined right now, and the words for
 * why not. Pure over the core's gate state, the granted caps, the
 * session state and engine presence. Covered by --selftest.
 */
fun evaluateJoin(
    availability: VoiceAvailability,
    capabilities: Map<String, String>,
    state: VoiceSessionState,
    engineInstalled: Boolean,
): VoiceGate {
    if (!engineInstalled) {
        return VoiceGate(
            false,
            "No voice engine is installed in this build.",
            "The core's signaling is complete, but it speaks SDP and ICE only — a platform media engine " +
                "(here: webrtc-java) must be installed on the session before any channel can carry audio.",
        )
    }
    when (state) {
        VoiceSessionState.CONNECTING -> return VoiceGate(false, "Joining the voice channel…", "Provisioning and negotiating with the region's voice service.")
        VoiceSessionState.CONNECTED -> return VoiceGate(false, "You are in the voice channel.", "Leave ends the channel: the core sends the SLData leave frame and logs the voice session out.")
        VoiceSessionState.CLOSING -> return VoiceGate(false, "Leaving the voice channel…", "Tearing the channel down.")
        VoiceSessionState.FAILED -> Unit // fall through: a fresh join may be attempted
        VoiceSessionState.IDLE, VoiceSessionState.CLOSED -> Unit
    }
    if (availability is VoiceAvailability.Unavailable) {
        return VoiceGate(
            false,
            "This region's voice is not WebRTC.",
            availability.reason + " The core initialises voice only for WebRTC regions " +
                "(SimulatorFeatures VoiceServerType), and never starts a second voice stack.",
        )
    }
    val readiness = evaluateVoice(capabilities)
    if (readiness.stage == VoiceStage.NO_VOICE_CAPS) {
        return VoiceGate(false, readiness.headline, readiness.detail)
    }
    val capsNote = "Granted here: " + listOfNotNull(
        if (readiness.provisioningCap) "ProvisionVoiceAccountRequest" else null,
        if (readiness.parcelCap) "ParcelVoiceInfoRequest" else null,
        if (capabilities.containsKey("VoiceSignalingRequest")) "VoiceSignalingRequest" else null,
    ).joinToString(", ") + "."
    return when (availability) {
        VoiceAvailability.WebRtc -> VoiceGate(
            true,
            "Voice is available here (WebRTC).",
            "$capsNote Join provisions the channel, negotiates with the region's voice service, and opens the SLData control channel.",
        )
        VoiceAvailability.Unknown -> VoiceGate(
            true,
            "This region has not confirmed its voice type.",
            "$capsNote The core lets the join proceed: the parcel check and the provisioning answer decide, and an explicit non-WebRTC answer still refuses.",
        )
        is VoiceAvailability.Unavailable -> error("unreachable: handled above")
    }
}

/** Names of the machine's real capture devices (mixers that can open a target line). */
fun listCaptureDevices(): List<String> = runCatching {
    AudioSystem.getMixerInfo().filter { info ->
        runCatching {
            AudioSystem.getMixer(info).isLineSupported(DataLine.Info(TargetDataLine::class.java, null))
        }.getOrDefault(false)
    }.map { it.name }
}.getOrDefault(emptyList())

/** Names of the machine's real playback devices (mixers that can open a source line). */
fun listPlaybackDevices(): List<String> = runCatching {
    AudioSystem.getMixerInfo().filter { info ->
        runCatching {
            AudioSystem.getMixer(info).isLineSupported(DataLine.Info(SourceDataLine::class.java, null))
        }.getOrDefault(false)
    }.map { it.name }
}.getOrDefault(emptyList())

/** One participant row's text: name when the session knows one, else the short id; level and state appended. */
fun participantLine(id: Uuid, name: String?, p: VoiceParticipant): String = buildString {
    append(name?.takeIf { it.isNotBlank() } ?: (id.toString().substring(0, 8) + "…"))
    if (p.speaking) append(" — speaking")
    append(" — level ").append((p.level * 100).toInt()).append('%')
    if (p.muted) append(" — muted")
    p.gain?.let { append(" — gain ").append(it) }
}

/**
 * Captures the chosen microphone and keeps a smoothed RMS [level] (0..1).
 * Used by the panel's microphone check / push-to-talk test — local only.
 */
class MicCapture(private val deviceName: () -> String?) {
    @Volatile var level: Float = 0f
        private set
    @Volatile var running: Boolean = false
        private set
    @Volatile private var pendingError: String? = null

    /** Returns and clears the last capture error, if any. */
    fun takeError(): String? {
        val e = pendingError
        pendingError = null
        return e
    }

    private var thread: Thread? = null
    private var line: TargetDataLine? = null

    fun start() {
        if (running) return
        pendingError = null
        running = true
        val t = Thread({
            try {
                val format = AudioFormat(44_100f, 16, 1, true, false)
                val named = deviceName()?.takeIf { it.isNotBlank() }
                val l = if (named != null) {
                    val info = AudioSystem.getMixerInfo().firstOrNull { it.name == named }
                        ?: throw IllegalStateException("Microphone not found: $named")
                    AudioSystem.getMixer(info).getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
                } else {
                    AudioSystem.getTargetDataLine(format)
                }
                line = l
                l.open(format, 8192)
                l.start()
                val buf = ByteArray(2048)
                while (running) {
                    val n = l.read(buf, 0, buf.size)
                    if (n <= 0) break
                    val shorts = ShortArray(n / 2) { i ->
                        ((buf[i * 2].toInt() and 0xFF) or (buf[i * 2 + 1].toInt() shl 8)).toShort()
                    }
                    val rms = PcmMath.rms(shorts)
                    level = maxOf(rms, level * 0.75f)
                }
            } catch (e: Exception) {
                if (running) pendingError = e.message ?: e.javaClass.simpleName
            } finally {
                runCatching { line?.stop() }
                runCatching { line?.close() }
                line = null
                level = 0f
                running = false
            }
        }, "linkpoint-mic-check")
        t.isDaemon = true
        thread = t
        t.start()
    }

    fun stop() {
        running = false
        runCatching { line?.stop() }
        runCatching { line?.close() }
    }
}

class VoicePanel(
    private val session: ViewerSession,
    engine: WebRtcVoiceEngine?,
    initialInput: String?,
    initialOutput: String?,
    private val onDevicesChosen: (input: String?, output: String?) -> Unit,
) : JPanel(BorderLayout()) {
    private val panelScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // The media engine, installed after login by the session window
    // (M5.1 deferral): the panel is constructed engine-less, and the
    // engine lands via setEngine — or never, via setEngineUnavailable,
    // in which case joins stay refused and the footer says why.
    @Volatile
    private var engine: WebRtcVoiceEngine? = engine

    /** True once a media engine has been installed on this panel. */
    val engineInstalled: Boolean get() = engine != null

    @Volatile
    private var engineUnavailableNote: String? = null
    private val engineNoteLabel = JLabel("")
    private val statusArea = JTextArea()
    private val joinButton = JButton("Join voice channel")
    private val checkButton = JButton("Check voice availability")
    private val participantsModel = DefaultListModel<Uuid>()
    private val participantsList = JList(participantsModel)
    private val peerMuteBox = JCheckBox("Mute them")
    private val peerVolumeSlider = JSlider(0, 100, 100)
    private val micCombo = JComboBox<String>()
    private val speakerCombo = JComboBox<String>()
    private val levelBar = JProgressBar(0, 100)
    private val micTestButton = JToggleButton("Test microphone")
    private val micMuteBox = JCheckBox("Mute microphone")
    private val pttModeBox = JCheckBox("Push-to-talk")
    private val pttButton = JButton("Hold to talk")
    private val channelField = JTextField()
    private val credentialsField = JTextField()
    private val joinCallButton = JButton("Join call")
    private val mic = MicCapture { micCombo.selectedItem?.toString()?.takeIf { it != DEFAULT_DEVICE } }
    @Volatile private var participantsSnapshot: Map<Uuid, VoiceParticipant> = emptyMap()

    private val refreshTimer = Timer(120) {
        val inCall = session.voice.state.value == VoiceSessionState.CONNECTED
        val eng = engine // snapshot: the engine is installed after construction (M5.1)
        val level = if (inCall && eng != null) eng.localMicLevel() else mic.level
        levelBar.value = min(100, (level * 140).toInt())
        if (!mic.running && micTestButton.isSelected) micTestButton.isSelected = false
        mic.takeError()?.let {
            statusArea.text = "Microphone check failed: $it"
            micTestButton.isSelected = false
        }
        refreshJoinButton()
        refreshParticipantRows()
    }

    init {
        statusArea.isEditable = false
        statusArea.lineWrap = true
        statusArea.wrapStyleWord = true
        statusArea.text = "Reading this region's voice state…"

        micCombo.addItem(DEFAULT_DEVICE)
        listCaptureDevices().forEach { micCombo.addItem(it) }
        speakerCombo.addItem(DEFAULT_DEVICE)
        listPlaybackDevices().forEach { speakerCombo.addItem(it) }
        if (initialInput != null) micCombo.selectedItem = initialInput
        if (initialOutput != null) speakerCombo.selectedItem = initialOutput
        val deviceListener = java.awt.event.ActionListener {
            onDevicesChosen(
                micCombo.selectedItem?.toString()?.takeIf { it != DEFAULT_DEVICE },
                speakerCombo.selectedItem?.toString()?.takeIf { it != DEFAULT_DEVICE },
            )
        }
        micCombo.addActionListener(deviceListener)
        speakerCombo.addActionListener(deviceListener)

        joinButton.addActionListener { onJoinLeaveClicked() }
        checkButton.addActionListener { onCheckClicked() }
        joinCallButton.addActionListener { onJoinCallClicked() }

        participantsList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        participantsList.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): java.awt.Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                val id = value as? Uuid
                val p = id?.let { participantsSnapshot[it] }
                text = if (id == null || p == null) "" else participantLine(id, nameFor(id), p)
                return c
            }
        }
        participantsList.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) syncPeerControls()
        }
        peerMuteBox.addActionListener {
            selectedParticipant()?.let { session.voice.setPeerMuted(it, peerMuteBox.isSelected) }
        }
        peerVolumeSlider.addChangeListener {
            if (!peerVolumeSlider.valueIsAdjusting) {
                selectedParticipant()?.let { session.voice.setPeerVolume(it, peerVolumeSlider.value / 100f) }
            }
        }

        micTestButton.addActionListener {
            if (micTestButton.isSelected) mic.start() else mic.stop()
        }
        micMuteBox.addActionListener {
            session.voice.setMicrophoneMuted(micMuteBox.isSelected)
        }
        pttModeBox.addActionListener {
            val ptt = pttModeBox.isSelected
            micMuteBox.isEnabled = !ptt
            pttButton.isEnabled = ptt
            if (ptt) session.voice.setMicrophoneMuted(true)
            else session.voice.setMicrophoneMuted(micMuteBox.isSelected)
        }
        pttButton.isEnabled = false
        pttButton.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (pttModeBox.isSelected) session.voice.setMicrophoneMuted(false) else mic.start()
            }

            override fun mouseReleased(e: MouseEvent) {
                if (pttModeBox.isSelected) {
                    session.voice.setMicrophoneMuted(true)
                } else if (!micTestButton.isSelected) {
                    mic.stop()
                }
            }
        })
        pttButton.text = "Hold to talk / test"

        val form = JPanel(GridBagLayout())
        val c = GridBagConstraints().apply { insets = Insets(4, 6, 4, 6); anchor = GridBagConstraints.WEST }
        fun row(y: Int, label: String, comp: java.awt.Component) {
            c.gridx = 0; c.gridy = y; c.fill = GridBagConstraints.NONE; c.weightx = 0.0; form.add(JLabel(label), c)
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1.0; form.add(comp, c)
            c.weightx = 0.0
        }
        val joinRow = JPanel()
        joinRow.add(joinButton)
        joinRow.add(checkButton)
        row(0, "Voice channel", joinRow)
        val participantsPane = JScrollPane(participantsList).apply { preferredSize = Dimension(600, 96) }
        row(1, "Participants", participantsPane)
        val peerRow = JPanel()
        peerRow.add(peerMuteBox)
        peerRow.add(JLabel("Volume"))
        peerVolumeSlider.preferredSize = Dimension(140, 24)
        peerRow.add(peerVolumeSlider)
        row(2, "Participant", peerRow)
        row(3, "Microphone", micCombo)
        row(4, "Speakers", speakerCombo)
        row(5, "Mic level", levelBar)
        val micRow = JPanel()
        micRow.add(micMuteBox)
        micRow.add(pttModeBox)
        micRow.add(pttButton)
        micRow.add(micTestButton)
        row(6, "Microphone use", micRow)
        val callRow = JPanel(BorderLayout(4, 0))
        val callFields = JPanel(GridBagLayout())
        val cc = GridBagConstraints().apply { insets = Insets(0, 2, 0, 2); anchor = GridBagConstraints.WEST }
        cc.gridx = 0; cc.gridy = 0; callFields.add(JLabel("Channel"), cc)
        cc.gridx = 1; cc.fill = GridBagConstraints.HORIZONTAL; cc.weightx = 1.0
        channelField.columns = 18
        callFields.add(channelField, cc)
        cc.gridx = 2; cc.fill = GridBagConstraints.NONE; cc.weightx = 0.0; callFields.add(JLabel("Credentials"), cc)
        cc.gridx = 3; cc.fill = GridBagConstraints.HORIZONTAL; cc.weightx = 1.0
        credentialsField.columns = 18
        callFields.add(credentialsField, cc)
        callRow.add(callFields, BorderLayout.CENTER)
        callRow.add(joinCallButton, BorderLayout.EAST)
        row(7, "Group / P2P call", callRow)

        add(JScrollPane(statusArea).apply { preferredSize = Dimension(600, 96) }, BorderLayout.NORTH)
        add(form, BorderLayout.CENTER)
        engineNoteLabel.text = engineNoteText()
        add(engineNoteLabel, BorderLayout.SOUTH)

        collectVoice()
        refreshTimer.start()
        syncPeerControls()
    }

    private fun engineNoteText(): String = when {
        engineUnavailableNote != null -> engineUnavailableNote!!
        engine != null ->
            "Voice engine: WebRTC (webrtc-java) — mic and speakers above drive it. The mic check is local only."
        else ->
            "No voice engine is installed in this build — joins are refused, never faked."
    }

    /** Install the media engine after login (called by the session window). */
    fun setEngine(installed: WebRtcVoiceEngine) {
        engine = installed
        engineUnavailableNote = null
        SwingUtilities.invokeLater {
            engineNoteLabel.text = engineNoteText()
            refreshJoinButton()
        }
    }

    /** Mark voice as disabled for this session, with the reason shown in the footer. */
    fun setEngineUnavailable(note: String) {
        engineUnavailableNote = note
        SwingUtilities.invokeLater {
            engineNoteLabel.text = engineNoteText()
            refreshJoinButton()
        }
    }

    private fun nameFor(id: Uuid): String? =
        session.friends.value.firstOrNull { it.id == id }?.name
            ?: session.nearby.value.firstOrNull { it.id == id }?.name

    private fun selectedParticipant(): Uuid? = participantsList.selectedValue

    private fun syncPeerControls() {
        val id = selectedParticipant()
        val p = id?.let { participantsSnapshot[it] }
        peerMuteBox.isEnabled = id != null
        peerVolumeSlider.isEnabled = id != null
        if (p != null) {
            peerMuteBox.isSelected = p.muted
            p.gain?.let { peerVolumeSlider.value = (it / 2.2f).toInt().coerceIn(0, 100) }
        }
    }

    private fun refreshParticipantRows() {
        val ids = participantsSnapshot.keys.toList()
        val current = (0 until participantsModel.size()).map { participantsModel.getElementAt(it) }
        if (current != ids) {
            val selected = selectedParticipant()
            participantsModel.clear()
            ids.forEach { participantsModel.addElement(it) }
            if (selected != null) {
                val idx = ids.indexOf(selected)
                if (idx >= 0) participantsList.selectedIndex = idx
            }
        } else {
            participantsList.repaint()
        }
    }

    private fun refreshJoinButton() {
        val state = session.voice.state.value
        val gate = evaluateJoin(session.voice.availability.value, session.capabilities.value, state, engine != null)
        when (state) {
            VoiceSessionState.CONNECTED -> {
                joinButton.text = "Leave voice channel"
                joinButton.isEnabled = true
            }
            VoiceSessionState.CONNECTING -> {
                joinButton.text = "Joining…"
                joinButton.isEnabled = false
            }
            VoiceSessionState.CLOSING -> {
                joinButton.text = "Leaving…"
                joinButton.isEnabled = false
            }
            else -> {
                joinButton.text = "Join voice channel"
                joinButton.isEnabled = gate.canJoin
            }
        }
        joinCallButton.isEnabled = state != VoiceSessionState.CONNECTED && state != VoiceSessionState.CONNECTING &&
            engine != null && session.voice.availability.value !is VoiceAvailability.Unavailable
    }

    private fun showGate() {
        val gate = evaluateJoin(
            session.voice.availability.value, session.capabilities.value,
            session.voice.state.value, engine != null,
        )
        val parcel = session.voice.parcelVoice.value
        val parcelNote = if (parcel != null) {
            "\n\nParcel voice: ${parcel.regionName.ifEmpty { "this parcel" }} — " +
                if (parcel.channelUri.isEmpty()) "voice is disabled on this parcel." else "channel offered by the parcel."
        } else {
            ""
        }
        val failure = session.voice.failure.value
        val failureNote = if (failure != null && session.voice.state.value == VoiceSessionState.FAILED) {
            "\n\nLast attempt failed: $failure"
        } else {
            ""
        }
        statusArea.text = gate.headline + "\n\n" + gate.detail + parcelNote + failureNote
    }

    private fun onJoinLeaveClicked() {
        val state = session.voice.state.value
        if (state == VoiceSessionState.CONNECTED) {
            panelScope.launch { runCatching { session.voice.leave() } }
            return
        }
        val gate = evaluateJoin(session.voice.availability.value, session.capabilities.value, state, engine != null)
        if (!gate.canJoin) {
            showGate()
            return
        }
        panelScope.launch {
            try {
                session.voice.joinLocal()
            } catch (t: Throwable) {
                // Throwable, not just Exception: a native library that
                // fails to initialise surfaces as an Error, and it must
                // land here (and in the log), not in the void.
                AppLog.error("voice join failed", t)
                SwingUtilities.invokeLater {
                    statusArea.text = "Join failed: ${t.message ?: t.javaClass.simpleName}"
                }
            }
        }
    }

    private fun onJoinCallClicked() {
        val channel = channelField.text.trim()
        val credentials = credentialsField.text.trim()
        if (channel.isEmpty() || credentials.isEmpty()) {
            statusArea.text = "A group/P2P call needs both the channel and its credentials — they come from the call's invite."
            return
        }
        panelScope.launch {
            try {
                session.voice.joinMultiagent(channel, credentials)
            } catch (t: Throwable) {
                AppLog.error("voice call join failed", t)
                SwingUtilities.invokeLater {
                    statusArea.text = "Call join failed: ${t.message ?: t.javaClass.simpleName}"
                }
            }
        }
    }

    private fun onCheckClicked() {
        panelScope.launch {
            runCatching { session.voice.refreshParcelVoice() }
            SwingUtilities.invokeLater { showGate() }
        }
    }

    private fun collectVoice() {
        panelScope.launch {
            session.voice.state.collect {
                SwingUtilities.invokeLater {
                    refreshJoinButton()
                    showGate()
                }
            }
        }
        panelScope.launch {
            session.voice.availability.collect {
                SwingUtilities.invokeLater {
                    refreshJoinButton()
                    showGate()
                }
            }
        }
        panelScope.launch {
            session.voice.participants.collect { participants ->
                participantsSnapshot = participants
                SwingUtilities.invokeLater {
                    refreshParticipantRows()
                    syncPeerControls()
                }
            }
        }
        panelScope.launch {
            session.voice.failure.collect {
                SwingUtilities.invokeLater { showGate() }
            }
        }
    }

    fun stop() {
        refreshTimer.stop()
        mic.stop()
        panelScope.cancel()
    }

    companion object {
        const val DEFAULT_DEVICE = "System default"
    }
}
