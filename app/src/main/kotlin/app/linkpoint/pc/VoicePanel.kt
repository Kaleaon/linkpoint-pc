package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceEvent
import app.linkpoint.core.voice.VoiceModeration
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceSessionState
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Point
import java.awt.event.KeyEvent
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
 *   pasted from the call's invite. The viewer's way of fetching them —
 *   ChatSessionRequest method "call", whose answer's voice_credentials
 *   carry exactly this channel + credentials (verified against the
 *   official viewer, Apple goal Session 77) — is not implemented in
 *   the base yet (its ChatSessionRequest code covers "accept
 *   invitation" for text sessions only), so the paste row stays and is
 *   not pretended to be more than it is.
 *
 * A live call can only be verified on a real grid from a real PC;
 * everything in this panel is wired to the real core APIs regardless.
 */

enum class VoiceStage {
    /** The region granted neither voice provisioning cap. */
    NO_VOICE_CAPS,

    /**
     * Provisioning caps granted and the core's WebRTC signaling is
     * present (VoiceSignaling / VoiceChannelSession, landed in the
     * core Nov 28, 2026): whether a channel can actually be joined is
     * decided by the region gate + the engine, in [evaluateJoin] —
     * this stage only says the caps are here. (Before mirror cycle
     * 69 this stage was SIGNALING_NOT_IN_CORE: the core then had no
     * signaling consumer, so the Join button stopped here. That is no
     * longer true, and the panel must not say it is.)
     */
    SIGNALING_READY,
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
            VoiceStage.SIGNALING_READY, provisioning, parcel,
            "Voice provisioning exists here.",
            "Granted: " + listOfNotNull(
                if (provisioning) "ProvisionVoiceAccountRequest" else null,
                if (parcel) "ParcelVoiceInfoRequest" else null,
            ).joinToString(", ") + ". Joining a channel provisions the voice account, negotiates with the " +
                "region's voice service (SDP offer/answer over ProvisionVoiceAccountRequest, ICE trickle over " +
                "VoiceSignalingRequest where granted) and opens the SLData control channel. Whether Join is " +
                "available right now is decided by the region's voice gate and the voice engine — see the panel status.",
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

/**
 * Turn a raw core/engine voice failure into words a user can act on:
 * what happened, in plain terms, and what to do next. The raw string
 * is kept in the log (the panel logs every failure it shows); it is
 * never the only thing the user sees. Pure; covered by --selftest.
 */
fun voiceFailureMessage(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return "Voice failed for an unknown reason. Send linkpoint-pc.log (next to the app) so it can be looked at."
    val lower = text.lowercase()
    return when {
        "native library could not load" in lower -> text
        "provisionvoiceaccountrequest cap not granted" in lower ->
            "This region did not grant the voice provisioning cap, so there is no voice service here to join. " +
                "Voice works where the region grants its voice caps and the parcel offers a channel."
        "provisionvoiceaccountrequest failed" in lower ->
            "The region's voice service did not answer the join request. It may be busy or down, or this " +
                "parcel's channel may not accept a join right now. Wait a moment and press Join again — if it " +
                "keeps failing, send linkpoint-pc.log (next to the app)."
        "voice is disabled on this parcel" in lower ->
            "Voice is turned off on this parcel. Move to a parcel where voice is enabled, then press Join."
        "parcel voice server is" in lower ->
            "This parcel's voice runs on a system Linkpoint cannot use — only WebRTC voice works. " +
                "The parcel reported: ${text.substringAfter("is ").substringBefore(",")}."
        "not webrtc" in lower || "vivox" in lower ->
            "This voice channel is not WebRTC, and Linkpoint speaks WebRTC only. Nothing is wrong with your " +
                "microphone — this parcel/region's voice runs on a different system."
        "could not create an audio device" in lower || "create audiodevicemodule failed" in lower ||
            "audio device module" in lower ->
            text // createAudioDeviceModule's message already says what to check, in plain words.
        "ice connection failed" in lower ->
            "You joined, but the voice connection itself could not be kept up (the network path for the audio " +
                "failed). This is usually a firewall or NAT problem. Leave, check the connection, and join again."
        // Word-boundary ICE only. Before 6.0.4 this was `"ice" in lower`,
        // which also matches the "ice" inside "device" — so an
        // AudioDeviceModule creation failure (no peer connection ever
        // existed) was shown to Joe as a firewall/NAT problem
        // (2026-12-01). ICE failures now have to actually say ICE.
        ("ice connection" in lower || "iceconnectionstate" in lower || " ice " in lower) && "fail" in lower ->
            "The voice connection could not be set up (the network path for the audio failed). " +
                "This is usually a firewall or NAT problem. Try Join again."
        "microphone not found" in lower || "output device not found" in lower ->
            "The chosen audio device is not there any more — it may have been unplugged or renamed. " +
                "Pick the device again in the Voice tab (or use System default) and try again."
        "microphone" in lower || "mic" in lower ->
            "The microphone could not be started. It may be unplugged, busy in another app, or blocked by " +
                "Windows microphone privacy settings. Check those, then try again."
        "no voice engine installed" in lower ->
            "No voice engine is installed in this build, so voice cannot start. The rest of the viewer is unaffected."
        "not idle" in lower ->
            "The previous voice session has not finished closing yet. Wait a second and press Join again."
        "data channel" in lower ->
            "The voice control channel could not be opened, so the call cannot start. Try Join again; " +
                "if it keeps failing, send linkpoint-pc.log (next to the app)."
        else -> "Voice hit a problem: $text — if it keeps happening, send linkpoint-pc.log (next to the app)."
    }
}

/** [voiceFailureMessage] for a thrown failure (engine Errors arrive here already converted by the engine). */
fun voiceThrowableMessage(t: Throwable): String = when (t) {
    is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError ->
        "The voice engine's native library could not load on this PC. Voice needs the Windows media " +
            "components the WebRTC library is built on; the exact load error is in linkpoint-pc.log (next to the app)."
    else -> voiceFailureMessage(t.message ?: t.javaClass.simpleName)
}

/** Names of the machine's real capture devices (mixers that can open a target line). */
fun listCaptureDevices(): List<String> =
    try {
        val names = AudioSystem.getMixerInfo().filter { info ->
            runCatching {
                AudioSystem.getMixer(info).isLineSupported(DataLine.Info(TargetDataLine::class.java, null))
            }.getOrDefault(false)
        }.map { it.name }
        if (names.isEmpty()) {
            AppLog.info("voice: no microphone (capture) devices found on this machine — the mic picker only offers the system default")
        }
        names
    } catch (t: Throwable) {
        AppLog.error("voice: listing microphone devices failed", t)
        emptyList()
    }

/** Names of the machine's real playback devices (mixers that can open a source line). */
fun listPlaybackDevices(): List<String> =
    try {
        val names = AudioSystem.getMixerInfo().filter { info ->
            runCatching {
                AudioSystem.getMixer(info).isLineSupported(DataLine.Info(SourceDataLine::class.java, null))
            }.getOrDefault(false)
        }.map { it.name }
        if (names.isEmpty()) {
            AppLog.info("voice: no speaker (playback) devices found on this machine — the speaker picker only offers the system default")
        }
        names
    } catch (t: Throwable) {
        AppLog.error("voice: listing speaker devices failed", t)
        emptyList()
    }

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
    @Volatile private var pendingError: Throwable? = null

    /** Returns and clears the last capture error, if any. */
    fun takeError(): Throwable? {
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
                if (running) {
                    // Logged here, at the failure site: a mic check that
                    // only wrote its error into the panel text left
                    // nothing in linkpoint-pc.log to send back.
                    AppLog.error("voice: microphone check capture failed", e)
                    pendingError = e
                }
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
    private val engineNoteLabel = PcAccessibleControls.accessibleStatusLabel("")
    private val statusArea = PcAccessibleControls.accessibleStatusArea("Reading this region's voice state…")
    private val joinButton = JButton(PcStrings.desktop("Join voice channel"))
    private val checkButton = JButton(PcStrings.desktop("Check voice availability"))
    private val participantsModel = DefaultListModel<Uuid>()
    private val participantsList = JList(participantsModel)
    private val peerMuteBox = JCheckBox(PcStrings.desktop("Mute them"))
    private val peerVolumeSlider = PcAccessibleControls.accessibleSlider(
        "Participant volume",
        1f,
        0,
        100,
        PcSliderValueUnit.PERCENT,
        initialSliderValue = 100,
    )
    private val micCombo = PcAccessibleControls.accessibleComboBox<String>("Microphone")
    private val speakerCombo = PcAccessibleControls.accessibleComboBox<String>("Speakers")
    private val levelBar = JProgressBar(0, 100)
    private val micTestButton = JToggleButton(PcStrings.desktop("Test microphone"))
    private val micMuteBox = JCheckBox(PcStrings.desktop("Mute microphone"))
    private val pttModeBox = JCheckBox(PcStrings.desktop("Push-to-talk"))
    private val pttButton = JButton(PcStrings.desktop("Hold to talk"))
    private val channelField = PcAccessibleControls.accessibleTextField("Channel")
    private val credentialsField = PcAccessibleControls.accessibleTextField("Credentials")
    private val joinCallButton = JButton(PcStrings.desktop("Join call"))
    private val mic = MicCapture { micCombo.selectedItem?.toString()?.takeIf { it != DEFAULT_DEVICE } }
    @Volatile private var participantsSnapshot: Map<Uuid, VoiceParticipant> = emptyMap()

    private val refreshTimer = Timer(120) {
        val inCall = session.voice.state.value == VoiceSessionState.CONNECTED
        val eng = engine // snapshot: the engine is installed after construction (M5.1)
        val level = if (inCall && eng != null) eng.localMicLevel() else mic.level
        levelBar.value = min(100, (level * 140).toInt())
        if (!mic.running && micTestButton.isSelected) micTestButton.isSelected = false
        mic.takeError()?.let {
            statusArea.text = "Microphone check failed. ${voiceThrowableMessage(it)}"
            micTestButton.isSelected = false
        }
        refreshJoinButton()
        refreshParticipantRows()
    }

    init {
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
        // U-62: the moderation menu (voice-moderation-menu-spec.md) —
        // right-click (or the keyboard context-menu key) on a participant
        // row opens it. It is built fresh on every open (D-VMM-6):
        // enablement is re-read from moderationContext() +
        // isNearbyChatModerator, and a non-moderator gets no menu at all
        // (D-VMM-3 — hidden, never disabled). The host list is this
        // panel's participants list: the bridge has no CHAT · 2010
        // LOCAL-mode participant list, and the spec's §12 names this
        // list as the bridge parity piece.
        peerMuteBox.toolTipText = PcStrings.desktop("Mute for me only — personal mute; moderators cannot see this.")
        val popupListener = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.isPopupTrigger) showModerationMenu(e.point)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.isPopupTrigger) showModerationMenu(e.point)
            }
        }
        participantsList.addMouseListener(popupListener)
        participantsList.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_CONTEXT_MENU, 0), "voice-moderation-menu",
        )
        participantsList.inputMap.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK), "voice-moderation-menu",
        )
        participantsList.actionMap.put("voice-moderation-menu", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent) {
                val idx = participantsList.selectedIndex
                if (idx < 0) return
                val rect = participantsList.getCellBounds(idx, idx) ?: return
                showModerationMenu(Point(rect.x + rect.width / 2, rect.y + rect.height / 2))
            }
        })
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
        pttButton.text = "Hold to talk / test"
        pttButton.toolTipText = PcStrings.desktop("Hold Space, press Enter to toggle, or press with mouse to transmit. Focus loss mutes.")
        PcAccessibleControls.styleControlRow(
            control = pttButton,
            accessibleName = "Push to talk",
            accessibleDescription = "Hold Space or press Enter to toggle voice transmission; tabbing away mutes.",
        )
        val pttLiveRegion = PcLiveRegion(pttButton, preserveName = true)
        fun beginPttTransmit() {
            if (pttModeBox.isSelected) session.voice.setMicrophoneMuted(false) else mic.start()
            pttLiveRegion.announce("Push-to-talk active — transmitting", assertive = false)
        }
        fun endPttTransmit() {
            if (pttModeBox.isSelected) {
                session.voice.setMicrophoneMuted(true)
            } else if (!micTestButton.isSelected) {
                mic.stop()
            }
            pttLiveRegion.announce("Push-to-talk released — muted", assertive = false)
        }
        pttButton.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (!pttButton.isEnabled) return
                beginPttTransmit()
            }

            override fun mouseReleased(e: MouseEvent) {
                endPttTransmit()
            }
        })
        PcAccessibleControls.bindHoldAndToggleButton(
            button = pttButton,
            actionPrefix = "voice-ptt",
            onPress = ::beginPttTransmit,
            onRelease = ::endPttTransmit,
        )

        val form = JPanel(GridBagLayout())
        val rowInsets = Insets(4, 6, 4, 6)
        fun row(y: Int, label: String, comp: javax.swing.JComponent, labelTarget: javax.swing.JComponent = comp) {
            PcAccessibleControls.accessibleFormRow(form, y, label, comp, insets = rowInsets, labelTarget = labelTarget)
        }
        val joinRow = JPanel()
        joinRow.add(joinButton)
        joinRow.add(checkButton)
        row(0, "Voice channel", joinRow, labelTarget = joinButton)
        val participantsPane = JScrollPane(participantsList).apply { preferredSize = Dimension(600, 96) }
        row(1, "Participants", participantsPane, labelTarget = participantsList)
        val peerRow = JPanel()
        peerRow.add(peerMuteBox)
        peerRow.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Volume"), peerVolumeSlider, "Participant volume"))
        peerVolumeSlider.preferredSize = Dimension(140, 24)
        peerRow.add(peerVolumeSlider)
        row(2, "Participant", peerRow, labelTarget = peerMuteBox)
        row(3, "Microphone", micCombo)
        row(4, "Speakers", speakerCombo)
        row(5, "Mic level", levelBar)
        val micRow = JPanel()
        micRow.add(micMuteBox)
        micRow.add(pttModeBox)
        micRow.add(pttButton)
        micRow.add(micTestButton)
        row(6, "Microphone use", micRow, labelTarget = micMuteBox)
        val callRow = JPanel(BorderLayout(4, 0))
        val callFields = JPanel(GridBagLayout())
        val cc = GridBagConstraints().apply { insets = Insets(0, 2, 0, 2); anchor = GridBagConstraints.WEST }
        cc.gridx = 0; cc.gridy = 0; callFields.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Channel"), channelField), cc)
        cc.gridx = 1; cc.fill = GridBagConstraints.HORIZONTAL; cc.weightx = 1.0
        channelField.columns = 18
        callFields.add(channelField, cc)
        cc.gridx = 2; cc.fill = GridBagConstraints.NONE; cc.weightx = 0.0; callFields.add(PcAccessibleControls.accessibleLabel(PcStrings.desktop("Credentials"), credentialsField), cc)
        cc.gridx = 3; cc.fill = GridBagConstraints.HORIZONTAL; cc.weightx = 1.0
        credentialsField.columns = 18
        callFields.add(credentialsField, cc)
        callRow.add(callFields, BorderLayout.CENTER)
        callRow.add(joinCallButton, BorderLayout.EAST)
        row(7, "Group / P2P call", callRow, labelTarget = channelField)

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

    private var pttKeyboardOpen: Boolean = false

    /**
     * Toggle microphone mute from keyboard (`TOGGLE_VOICE_MUTE` / Alt+V).
     * In push-to-talk mode this toggles PTT transmission; in open-mic mode
     * it toggles [micMuteBox] and pushes the mute state to the session.
     */
    fun toggleVoiceMute() {
        SwingUtilities.invokeLater {
            if (pttModeBox.isSelected) {
                pttKeyboardOpen = !pttKeyboardOpen
                session.voice.setMicrophoneMuted(!pttKeyboardOpen)
            } else {
                pttKeyboardOpen = false
                micMuteBox.isSelected = !micMuteBox.isSelected
                session.voice.setMicrophoneMuted(micMuteBox.isSelected)
            }
        }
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

    /** Toggle local microphone mute (used by Alt+V world shortcut), keeping the UI checkbox in sync. */
    fun toggleMicMute(): Boolean {
        val nextMuted = !micMuteBox.isSelected
        session.voice.setMicrophoneMuted(nextMuted)
        SwingUtilities.invokeLater { micMuteBox.isSelected = nextMuted }
        return nextMuted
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

    /**
     * Build and show the moderation menu for the participant row under
     * [point] (spec §2.2/§3). Enablement is evaluated fresh at every
     * open (D-VMM-6): the context comes from `moderationContext()` and
     * the predicate is the core's `isNearbyChatModerator` — never a verb
     * probe, never cached. A non-moderator gets no menu at all
     * (D-VMM-3); the four verbs are always offered together, never a
     * toggle (D-VMM-4). The header shows the selected avatar's trust
     * rank, display-only (§7 — ageDays is null here: the bridge fetches
     * no profile for an arbitrary participant, so the rank starts from
     * the VISITOR base and is never guessed). Right-click with no row
     * under the pointer opens no menu: mute-all needs a participant
     * context.
     */
    private fun showModerationMenu(point: Point) {
        val idx = participantsList.locationToIndex(point)
        if (idx < 0) return
        participantsList.selectedIndex = idx
        val id = participantsModel.getElementAt(idx)
        val name = nameFor(id) ?: (id.toString().substring(0, 8) + "…")
        val isModerator = session.moderationContext()
            ?.let { VoiceModeration.isNearbyChatModerator(it) } ?: false
        val items = buildModerationMenuItems(name, session.trustRankFor(id, null), isModerator)
        if (items.isEmpty()) return
        val menu = JPopupMenu()
        for (item in items) {
            when (item.kind) {
                ModerationMenuKind.HEADER -> {
                    menu.add(JMenuItem(item.label).apply { isEnabled = false })
                }
                ModerationMenuKind.MUTE_ALL, ModerationMenuKind.UNMUTE_ALL -> {
                    // The separator sits between the per-avatar verbs
                    // and the parcel-wide verbs (spec §3.1).
                    if (item.kind == ModerationMenuKind.MUTE_ALL) menu.addSeparator()
                    menu.add(JMenuItem(item.label).apply {
                        addActionListener { invokeModerationVerb(item.kind, id, name) }
                    })
                }
                else -> menu.add(JMenuItem(item.label).apply {
                    addActionListener { invokeModerationVerb(item.kind, id, name) }
                })
            }
        }
        menu.show(participantsList, point.x, point.y)
    }

    /**
     * Invoke one moderation verb and report the outcome as a status
     * line, never silently (D-VMM-7, spec §5.3). The verbs are
     * fire-and-forget: the effect arrives back over SLData as "m"
     * frames and folds into the row's "muted" tag — the panel never
     * invents a confirmation from the POST itself. A false return with
     * no granted cap is the honest OpenSim case ("not available in
     * this region"); with the cap granted it is a failed POST. The
     * menu stays available either way — a failed verb never hides it.
     */
    private fun invokeModerationVerb(kind: ModerationMenuKind, id: Uuid, name: String) {
        panelScope.launch {
            val ok = try {
                when (kind) {
                    ModerationMenuKind.MUTE_ONE -> session.voice.moderateMute(id)
                    ModerationMenuKind.UNMUTE_ONE -> session.voice.moderateUnmute(id)
                    ModerationMenuKind.MUTE_ALL -> session.voice.moderateMuteAll()
                    ModerationMenuKind.UNMUTE_ALL -> session.voice.moderateUnmuteAll()
                    ModerationMenuKind.HEADER -> false
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                AppLog.error("voice moderation $kind failed", t)
                false
            }
            val capGranted = session.capabilities.value.containsKey("SpatialVoiceModerationRequest")
            SwingUtilities.invokeLater {
                statusArea.text = moderationStatusLine(kind, name, ok, capGranted)
            }
            AppLog.info("voice moderation: $kind for $name -> ok=$ok capGranted=$capGranted")
        }
    }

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
            state != VoiceSessionState.CLOSING &&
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
            "\n\nLast attempt failed: ${voiceFailureMessage(failure)}"
        } else {
            ""
        }
        statusArea.text = gate.headline + "\n\n" + gate.detail + parcelNote + failureNote
    }

    private fun onJoinLeaveClicked() {
        val state = session.voice.state.value
        if (state == VoiceSessionState.CONNECTED) {
            AppLog.info("voice: leave requested")
            panelScope.launch {
                try {
                    session.voice.leave()
                    AppLog.info("voice: left the channel")
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    AppLog.error("voice leave failed", t)
                }
            }
            return
        }
        val gate = evaluateJoin(session.voice.availability.value, session.capabilities.value, state, engine != null)
        if (!gate.canJoin) {
            showGate()
            return
        }
        AppLog.info("voice: join requested (local channel)")
        panelScope.launch {
            try {
                session.voice.joinLocal()
                AppLog.info("voice: joined the local channel")
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                // Throwable, not just Exception: a native library that
                // fails to initialise surfaces as an Error, and it must
                // land here (and in the log), not in the void.
                AppLog.error("voice join failed", t)
                SwingUtilities.invokeLater {
                    statusArea.text = "Join failed. ${voiceThrowableMessage(t)}"
                }
            }
        }
    }

    private fun onJoinCallClicked() {
        val state = session.voice.state.value
        if (state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING ||
            state == VoiceSessionState.CLOSING
        ) {
            statusArea.text = "Voice is busy right now (${state.name.lowercase()}). Leave the current channel or wait for it to finish, then join the call."
            return
        }
        if (engine == null || session.voice.availability.value is VoiceAvailability.Unavailable) {
            showGate()
            return
        }
        val channel = channelField.text.trim()
        val credentials = credentialsField.text.trim()
        if (channel.isEmpty() || credentials.isEmpty()) {
            statusArea.text = "A group/P2P call needs both the channel and its credentials — they come from the call's invite."
            return
        }
        AppLog.info("voice: join requested (group/P2P call)")
        panelScope.launch {
            try {
                session.voice.joinMultiagent(channel, credentials)
                AppLog.info("voice: joined the group/P2P call")
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                AppLog.error("voice call join failed", t)
                SwingUtilities.invokeLater {
                    statusArea.text = "Call join failed. ${voiceThrowableMessage(t)}"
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
            session.voice.events.collect { event ->
                // U-62: a moderator muted the LOCAL user (spec §6). The
                // core already cut the microphone
                // (VoiceChannelSession.applyModeratorMute); the panel
                // shows the mic control as muted and notes the cut in
                // the status area. The unmute half shows the
                // notification but NEVER re-enables the microphone —
                // the user presses push-to-talk (or unmutes) again,
                // exactly as the viewer behaves. The event can arrive
                // for a participant who has not joined yet (the
                // pending-mute buffer applies it at join), so this
                // path handles it at any time, not only mid-session.
                if (event is VoiceEvent.SelfModeratorMuted) {
                    AppLog.info("voice: moderator ${if (event.muted) "muted" else "unmuted"} our voice")
                    SwingUtilities.invokeLater {
                        statusArea.text = selfModeratorMutedLine(event.muted)
                        if (event.muted) micMuteBox.isSelected = true
                    }
                }
            }
        }
        panelScope.launch {
            session.voice.failure.collect { failure ->
                // Failures that happen AFTER a join returned — the ICE
                // connection dying is the big one — arrive only on this
                // flow. They used to reach nothing but this panel's text
                // area: never the log, so a user reporting "voice broke"
                // had nothing to send back. Log each distinct failure
                // once, with its raw text.
                if (failure != null && failure != lastLoggedFailure) {
                    lastLoggedFailure = failure
                    AppLog.info("voice session failed: $failure")
                }
                if (failure == null) lastLoggedFailure = null
                SwingUtilities.invokeLater { showGate() }
            }
        }
    }

    @Volatile
    private var lastLoggedFailure: String? = null

    fun stop() {
        refreshTimer.stop()
        mic.stop()
        panelScope.cancel()
    }

    companion object {
        const val DEFAULT_DEVICE = "System default"
    }
}
