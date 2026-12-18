package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.model.InventoryItem
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * Local-only inventory sound preview controller + non-modal media preview
 * dialog (sound audition, animation preview, and gesture playback).
 *
 * [PcSoundPreviewController] decodes Ogg Vorbis bytes via [StbVorbisDecoder]
 * and streams PCM over a dedicated non-spatial Java Sound [PcmLine]
 * decoupled from [app.linkpoint.core.audio.SoundScene]. It emits ZERO
 * Second Life simulator packets and stops cleanly when muted, closed, or
 * superseded by another preview request.
 */
interface PcmLine {
    fun write(bytes: ByteArray, off: Int, len: Int): Int
    fun drain()
    fun stop()
    fun close()
}

fun interface LineFactory {
    fun create(format: AudioFormat, outputDevice: String?): PcmLine
}

/** Dedicated non-spatial Java Sound PCM line for local inventory sound previews. */
class JavaSoundLineFactory : LineFactory {
    override fun create(format: AudioFormat, outputDevice: String?): PcmLine {
        val named = outputDevice?.takeIf { it.isNotBlank() }
        val mixerInfo = named?.let { name -> AudioSystem.getMixerInfo().firstOrNull { it.name == name } }
        val line = if (mixerInfo != null) {
            AudioSystem.getMixer(mixerInfo).getLine(DataLine.Info(SourceDataLine::class.java, format)) as SourceDataLine
        } else {
            AudioSystem.getSourceDataLine(format)
        }
        line.open(format, 16_384)
        line.start()
        return object : PcmLine {
            override fun write(bytes: ByteArray, off: Int, len: Int): Int = line.write(bytes, off, len)
            override fun drain() = line.drain()
            override fun stop() { runCatching { line.stop(); line.flush() } }
            override fun close() { runCatching { line.close() } }
        }
    }
}

sealed class PcSoundPreviewState {
    data object Idle : PcSoundPreviewState()
    data class Loading(val assetId: Uuid) : PcSoundPreviewState()
    data class Playing(val assetId: Uuid, val sampleRate: Int, val frames: Int) : PcSoundPreviewState()
    data class Stopped(val assetId: Uuid) : PcSoundPreviewState()
    data class Error(val assetId: Uuid, val message: String) : PcSoundPreviewState()
}

fun interface PcSoundByteProvider {
    suspend fun fetchOggBytes(assetId: Uuid): ByteArray?
}

class PcSoundPreviewController(
    private val scope: CoroutineScope,
    private val byteProvider: PcSoundByteProvider,
    private val decoder: VorbisDecoder = StbVorbisDecoder(),
    private val lineFactory: LineFactory = JavaSoundLineFactory(),
    private val outputDevice: () -> String? = { null },
) {
    constructor(
        scope: CoroutineScope,
        fetcher: SoundFetcher,
        decoder: VorbisDecoder = StbVorbisDecoder(),
        lineFactory: LineFactory = JavaSoundLineFactory(),
        outputDevice: () -> String? = { null },
    ) : this(
        scope = scope,
        byteProvider = PcSoundByteProvider { assetId ->
            fetcher.request(assetId)
            for (attempt in 0 until 60) {
                fetcher.peek(assetId)?.let { return@PcSoundByteProvider it.bytes }
                fetcher.failure(assetId)?.let { throw it }
                delay(100L)
            }
            fetcher.peek(assetId)?.bytes
        },
        decoder = decoder,
        lineFactory = lineFactory,
        outputDevice = outputDevice,
    )

    private val epoch = AtomicLong(0L)
    private val listeners = mutableListOf<(PcSoundPreviewState) -> Unit>()

    @Volatile
    var state: PcSoundPreviewState = PcSoundPreviewState.Idle
        private set

    @Volatile
    var muted: Boolean = false
        private set

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeLine: PcmLine? = null

    @Volatile
    private var activeAssetId: Uuid? = null

    fun addListener(listener: (PcSoundPreviewState) -> Unit) {
        synchronized(listeners) { listeners += listener }
    }

    fun removeListener(listener: (PcSoundPreviewState) -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }

    /** Start local-only playback of [assetId], superseding any active preview. */
    fun play(assetId: Uuid) {
        stopInternal(emitStopped = false)
        if (muted) {
            setState(PcSoundPreviewState.Stopped(assetId))
            return
        }
        val myEpoch = epoch.incrementAndGet()
        activeAssetId = assetId
        setState(PcSoundPreviewState.Loading(assetId))
        activeJob = scope.launch(Dispatchers.IO) {
            try {
                val ogg = byteProvider.fetchOggBytes(assetId)
                if (epoch.get() != myEpoch || muted) {
                    setState(PcSoundPreviewState.Stopped(assetId))
                    return@launch
                }
                if (ogg == null || ogg.isEmpty()) {
                    setState(PcSoundPreviewState.Error(assetId, "Sound asset could not be fetched."))
                    return@launch
                }
                val pcm = decoder.decode(ogg)
                if (epoch.get() != myEpoch || muted) {
                    setState(PcSoundPreviewState.Stopped(assetId))
                    return@launch
                }
                if (pcm.frames <= 0) {
                    setState(PcSoundPreviewState.Stopped(assetId))
                    return@launch
                }
                val format = AudioFormat(pcm.sampleRate.toFloat(), 16, 2, true, false)
                val line = lineFactory.create(format, outputDevice())
                activeLine = line
                setState(PcSoundPreviewState.Playing(assetId, pcm.sampleRate, pcm.frames))
                try {
                    val chunkFrames = max(256, pcm.sampleRate / 10)
                    val chunk = ShortArray(chunkFrames * 2)
                    val bytes = ByteArray(chunkFrames * 4)
                    var frame = 0
                    while (frame < pcm.frames && epoch.get() == myEpoch && !muted) {
                        val nFrames = min(chunkFrames, pcm.frames - frame)
                        val shorts = nFrames * 2
                        System.arraycopy(pcm.samples, frame * 2, chunk, 0, shorts)
                        PcmMath.applyStereoGain(chunk, 1f, 1f)
                        PcmMath.toBytes(chunk, 0, shorts, bytes)
                        line.write(bytes, 0, shorts * 2)
                        frame += nFrames
                    }
                    if (epoch.get() == myEpoch && !muted) {
                        line.drain()
                    }
                } finally {
                    runCatching { line.stop() }
                    runCatching { line.close() }
                    if (activeLine === line) activeLine = null
                }
                if (epoch.get() == myEpoch) {
                    setState(PcSoundPreviewState.Stopped(assetId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch.get() == myEpoch) {
                    setState(PcSoundPreviewState.Error(assetId, e.message ?: e.javaClass.simpleName))
                }
            }
        }
    }

    /** Mute or unmute local previews; muting immediately stops active playback. */
    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            stop()
        }
    }

    /** Stop any in-flight fetch or active playback cleanly. */
    fun stop() {
        stopInternal(emitStopped = true)
    }

    private fun stopInternal(emitStopped: Boolean) {
        epoch.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        activeLine?.let { line ->
            runCatching { line.stop() }
            runCatching { line.close() }
        }
        activeLine = null
        val prev = activeAssetId
        activeAssetId = null
        if (emitStopped && prev != null) {
            setState(PcSoundPreviewState.Stopped(prev))
        } else if (emitStopped) {
            setState(PcSoundPreviewState.Idle)
        }
    }

    private fun setState(next: PcSoundPreviewState) {
        state = next
        val snapshot = synchronized(listeners) { listeners.toList() }
        snapshot.forEach { it(next) }
    }
}

/**
 * Non-modal Swing dialog for local-only sound audition and animation/gesture
 * preview (matching Android's `InventoryMediaPreviewSheet.kt`).
 */
class PcMediaPreviewDialog(
    owner: Window?,
    private val item: InventoryItem,
    private val soundController: PcSoundPreviewController?,
    private val actionsSession: PcInventoryActionsSession?,
    private val onStatus: (String) -> Unit = {},
) : JDialog(owner, "Media Preview: ${item.name}", ModalityType.MODELESS) {

    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val statusLabel = PcAccessibleControls.accessibleStatusLabel("Ready.")
    private val playButton = JButton(PcStrings.desktop("Play"))
    private val stopButton = JButton(PcStrings.desktop("Stop"))
    private val muteCheck = JCheckBox(PcStrings.desktop("Mute local preview"), soundController?.muted == true)
    private val closeButton = JButton(PcStrings.base("common.close"))

    private val soundListener: (PcSoundPreviewState) -> Unit = { st ->
        SwingUtilities.invokeLater { renderSoundState(st) }
    }

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(480, 220)

        val header = JPanel()
        header.layout = BoxLayout(header, BoxLayout.Y_AXIS)
        header.border = BorderFactory.createEmptyBorder(10, 12, 4, 12)
        header.add(SwingSafeText.plainLabel("Item: ${item.name}"))
        header.add(SwingSafeText.plainLabel("Type: ${inventoryAssetTypeLabel(item.assetType)}"))
        header.add(
            SwingSafeText.plainLabel(
                when (item.assetType) {
                    ASSET_SOUND -> "Local preview only (no simulator packets sent)."
                    PcInventoryActionLogic.ASSET_ANIMATION -> "Animation preview — starts/stops animation on your avatar."
                    PcInventoryActionLogic.ASSET_GESTURE -> "Gesture playback — triggers gesture via ViewerSession."
                    else -> "Media preview."
                },
            ),
        )
        add(header, BorderLayout.NORTH)

        val center = JPanel(FlowLayout(FlowLayout.LEFT, 8, 8))
        center.border = BorderFactory.createEmptyBorder(4, 12, 4, 12)
        when (item.assetType) {
            ASSET_SOUND -> {
                playButton.text = "Play Sound (Local)"
                stopButton.text = "Stop"
                center.add(playButton)
                center.add(stopButton)
                center.add(muteCheck)
            }
            PcInventoryActionLogic.ASSET_ANIMATION -> {
                playButton.text = "Start Animation"
                stopButton.text = "Stop Animation"
                center.add(playButton)
                center.add(stopButton)
            }
            PcInventoryActionLogic.ASSET_GESTURE -> {
                playButton.text = "Play Gesture"
                stopButton.isVisible = false
                center.add(playButton)
            }
            else -> {
                center.add(playButton)
                center.add(stopButton)
            }
        }
        add(center, BorderLayout.CENTER)

        val south = JPanel(BorderLayout(6, 0))
        south.border = BorderFactory.createEmptyBorder(4, 12, 10, 12)
        south.add(statusLabel, BorderLayout.CENTER)
        south.add(closeButton, BorderLayout.EAST)
        add(south, BorderLayout.SOUTH)

        playButton.addActionListener { onPlay() }
        stopButton.addActionListener { onStop() }
        muteCheck.addActionListener {
            soundController?.setMuted(muteCheck.isSelected)
            if (muteCheck.isSelected) reportStatus("Local sound preview muted.")
        }
        closeButton.addActionListener { dispose() }

        soundController?.addListener(soundListener)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent?) {
                cleanup()
            }
        })
        pack()
        setLocationRelativeTo(owner)
    }

    private fun onPlay() {
        when (item.assetType) {
            ASSET_SOUND -> {
                val assetId = item.assetId
                val ctrl = soundController
                if (assetId == null) {
                    reportStatus("Sound item has no asset UUID.")
                    return
                }
                if (ctrl == null) {
                    reportStatus("Local sound preview controller is not wired.")
                    return
                }
                ctrl.play(assetId)
            }
            PcInventoryActionLogic.ASSET_ANIMATION -> {
                val assetId = item.assetId
                val session = actionsSession
                if (assetId == null || session == null) {
                    reportStatus("Animation has no asset UUID or session is unavailable.")
                    return
                }
                dialogScope.launch {
                    val res = session.startAnimation(assetId)
                    SwingUtilities.invokeLater {
                        res.onSuccess { reportStatus("Started animation \"${item.name}\".") }
                            .onFailure { e -> reportStatus("Could not start animation: ${e.message}") }
                    }
                }
            }
            PcInventoryActionLogic.ASSET_GESTURE -> {
                val session = actionsSession
                if (session == null) {
                    reportStatus("Session is unavailable.")
                    return
                }
                dialogScope.launch {
                    val res = session.playGesture(item)
                    SwingUtilities.invokeLater {
                        res.onSuccess { played ->
                            reportStatus(if (played) "Played gesture \"${item.name}\"." else "Gesture did not trigger.")
                        }.onFailure { e ->
                            reportStatus("Could not play gesture: ${e.message}")
                        }
                    }
                }
            }
        }
    }

    private fun onStop() {
        when (item.assetType) {
            ASSET_SOUND -> {
                soundController?.stop()
                reportStatus("Stopped local sound preview.")
            }
            PcInventoryActionLogic.ASSET_ANIMATION -> {
                val assetId = item.assetId ?: return
                val session = actionsSession ?: return
                dialogScope.launch {
                    val res = session.stopAnimation(assetId)
                    SwingUtilities.invokeLater {
                        res.onSuccess { reportStatus("Stopped animation \"${item.name}\".") }
                            .onFailure { e -> reportStatus("Could not stop animation: ${e.message}") }
                    }
                }
            }
        }
    }

    private fun renderSoundState(st: PcSoundPreviewState) {
        if (item.assetType != ASSET_SOUND) return
        when (st) {
            is PcSoundPreviewState.Idle -> statusLabel.text = "Ready."
            is PcSoundPreviewState.Loading -> statusLabel.text = "Fetching sound asset…"
            is PcSoundPreviewState.Playing -> statusLabel.text = "Playing locally (${st.sampleRate} Hz, ${st.frames} frames)…"
            is PcSoundPreviewState.Stopped -> statusLabel.text = "Stopped."
            is PcSoundPreviewState.Error -> statusLabel.text = "Preview error: ${st.message}"
        }
    }

    private fun reportStatus(msg: String) {
        statusLabel.text = msg
        onStatus(msg)
    }

    private fun cleanup() {
        soundController?.removeListener(soundListener)
        if (item.assetType == ASSET_SOUND) {
            soundController?.stop()
        }
        dialogScope.cancel()
    }
}
