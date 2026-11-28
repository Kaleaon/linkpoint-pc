package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine
import javax.swing.*
import kotlin.math.min

/**
 * Voice (Milestone 4, Phase B) — the honest state of voice in this app.
 *
 * What the base core actually has today (verified against its sources):
 * the seed capability request asks regions for the two voice-account
 * provisioning caps, `ProvisionVoiceAccountRequest` and
 * `ParcelVoiceInfoRequest` — and nothing in the core consumes them.
 * There is no WebRTC signaling in the core at all: no
 * `VoiceSignalingRequest` flow, no SimulatorFeatures `VoiceServerType`
 * gate, no SDP/ICE handling. A voice channel therefore cannot be joined
 * from the app layer yet, and this panel never pretends otherwise.
 *
 * What IS real here: the region's granted caps are read live from the
 * session; the microphone/speaker pickers enumerate the machine's real
 * audio devices (the speaker choice is honoured by the in-world sound
 * output too); and the microphone check captures from the chosen mic
 * and meters the real level — a local check only, since there is no
 * channel to transmit to. The join button runs the readiness evaluation
 * below and reports exactly where the path stops.
 *
 * When the core gains the signaling consumer, the engine for the peer
 * connection is `dev.onvoid.webrtc:webrtc-java` (native WebRTC with
 * Windows binaries), following the gated-off Kotlin voice design kept
 * in the Lumiya tree (WebRtcVoiceGate / SdpMunger / SLDataProtocol) and
 * the secondlife_voice_webrtc skill's account of the grid flow:
 * provision → VoiceSignalingRequest → SDP offer/answer → ICE → data
 * channel for gain/PTT state.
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
    initialInput: String?,
    initialOutput: String?,
    private val onDevicesChosen: (input: String?, output: String?) -> Unit,
) : JPanel(BorderLayout()) {
    private val statusArea = JTextArea()
    private val joinButton = JButton("Check voice availability")
    private val micCombo = JComboBox<String>()
    private val speakerCombo = JComboBox<String>()
    private val levelBar = JProgressBar(0, 100)
    private val micTestButton = JToggleButton("Test microphone")
    private val pttButton = JButton("Hold to test (push-to-talk)")
    private val mic = MicCapture { micCombo.selectedItem?.toString()?.takeIf { it != DEFAULT_DEVICE } }
    private val meterTimer = Timer(90) {
        levelBar.value = min(100, (mic.level * 140).toInt())
        if (!mic.running && micTestButton.isSelected) micTestButton.isSelected = false
        mic.takeError()?.let {
            statusArea.text = "Microphone check failed: $it"
            micTestButton.isSelected = false
        }
    }

    init {
        statusArea.isEditable = false
        statusArea.lineWrap = true
        statusArea.wrapStyleWord = true
        statusArea.text = "Not checked yet — press the button to read this region's voice state from the session."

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

        joinButton.addActionListener {
            val r = evaluateVoice(session.capabilities.value)
            statusArea.text = r.headline + "\n\n" + r.detail
        }
        micTestButton.addActionListener {
            if (micTestButton.isSelected) mic.start() else mic.stop()
        }
        pttButton.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) { mic.start() }
            override fun mouseReleased(e: MouseEvent) { if (!micTestButton.isSelected) mic.stop() }
        })
        meterTimer.start()

        val form = JPanel(GridBagLayout())
        val c = GridBagConstraints().apply { insets = Insets(4, 6, 4, 6); anchor = GridBagConstraints.WEST }
        fun row(y: Int, label: String, comp: java.awt.Component) {
            c.gridx = 0; c.gridy = y; c.fill = GridBagConstraints.NONE; form.add(JLabel(label), c)
            c.gridx = 1; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1.0; form.add(comp, c)
            c.weightx = 0.0
        }
        row(0, "Voice channel", joinButton)
        row(1, "Microphone", micCombo)
        row(2, "Speakers", speakerCombo)
        row(3, "Mic level", levelBar)
        val micRow = JPanel()
        micRow.add(micTestButton)
        micRow.add(pttButton)
        row(4, "Mic check", micRow)

        add(JScrollPane(statusArea).apply { preferredSize = Dimension(600, 110) }, BorderLayout.NORTH)
        add(form, BorderLayout.CENTER)
        add(
            JLabel("The mic check is local only — nothing is transmitted. Voice channels wait on the core's WebRTC signaling."),
            BorderLayout.SOUTH,
        )
    }

    fun stop() {
        meterTimer.stop()
        mic.stop()
    }

    companion object {
        const val DEFAULT_DEVICE = "System default"
    }
}
