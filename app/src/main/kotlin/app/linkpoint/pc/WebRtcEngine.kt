package app.linkpoint.pc

import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceCandidate
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoiceException
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.PeerConnectionObserver
import dev.onvoid.webrtc.RTCBundlePolicy
import dev.onvoid.webrtc.RTCConfiguration
import dev.onvoid.webrtc.RTCDataChannelBuffer
import dev.onvoid.webrtc.RTCDataChannelObserver
import dev.onvoid.webrtc.RTCDataChannelState
import dev.onvoid.webrtc.RTCIceCandidate
import dev.onvoid.webrtc.RTCIceConnectionState
import dev.onvoid.webrtc.RTCIceGatheringState
import dev.onvoid.webrtc.RTCIceServer
import dev.onvoid.webrtc.RTCOfferOptions
import dev.onvoid.webrtc.RTCPeerConnection
import dev.onvoid.webrtc.RTCRtcpMuxPolicy
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.SetSessionDescriptionObserver
import dev.onvoid.webrtc.media.audio.AudioDeviceModule
import dev.onvoid.webrtc.media.audio.AudioDeviceModuleBase
import dev.onvoid.webrtc.media.audio.AudioLayer
import dev.onvoid.webrtc.media.audio.AudioOptions
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.AudioTrackSource
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The PC app's voice media engine (Milestone 5): the linkpoint-base
 * core's [VoiceEngine] boundary implemented over
 * `dev.onvoid.webrtc:webrtc-java` (native WebRTC, Windows binaries).
 *
 * The core owns signaling — caps, SDP offer/answer exchange with the
 * region, ICE trickle POSTs, the SLData protocol. This file owns only
 * media: the peer connection, the ordered "SLData" data channel, the
 * microphone capture track, and playback. Playback runs through the
 * engine's own audio device module (Windows Core Audio), with the
 * panel's speaker choice applied by device name via
 * [AudioDeviceModuleBase.setPlayoutDevice] — the engine does not hand
 * decoded voice PCM to outside mixers, so the in-world sound backend
 * is not in the voice path; both honour the same chosen speaker name.
 *
 * The factory and device module are created lazily on the first peer
 * connection, so merely logging in never loads the WebRTC natives.
 * Device choices are re-read from the providers on every join and can
 * be re-applied live with [applyDeviceChoices] (a mid-call switch is
 * best-effort at the native layer; it always takes effect by the next
 * join).
 *
 * The translations between core types and engine types live in
 * [VoiceEngineTranslation] and are covered by --selftest; the native
 * adapter itself can only run where the Windows natives load.
 */
object VoiceEngineTranslation {
    /** Core ICE server -> engine ICE server (credential maps to the engine's password field). */
    fun iceServer(core: IceServerConfig): RTCIceServer {
        val server = RTCIceServer()
        server.urls = core.urls
        server.username = core.username
        server.password = core.credential
        return server
    }

    fun iceServers(core: List<IceServerConfig>): List<RTCIceServer> = core.map(::iceServer)

    /** The boundary's fixed RTC configuration: Unified Plan defaults with max-bundle + required RTCP mux, as the core's contract demands. */
    fun configuration(core: List<IceServerConfig>): RTCConfiguration {
        val config = RTCConfiguration()
        config.iceServers = iceServers(core)
        config.bundlePolicy = RTCBundlePolicy.MAX_BUNDLE
        config.rtcpMuxPolicy = RTCRtcpMuxPolicy.REQUIRE
        return config
    }

    /** Engine candidate -> core candidate (wire shape for the trickle POSTs). */
    fun candidate(engine: RTCIceCandidate): VoiceCandidate =
        VoiceCandidate(engine.sdp, engine.sdpMid, engine.sdpMLineIndex)

    /** Inbound data-channel frame -> text. Binary frames are not SLData and are dropped (null). */
    fun dataChannelText(buffer: RTCDataChannelBuffer): String? {
        if (buffer.binary) return null
        val data = buffer.data
        val bytes = ByteArray(data.remaining())
        data.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    /** Outbound SLData text frame -> engine buffer. */
    fun dataChannelBuffer(text: String): RTCDataChannelBuffer =
        RTCDataChannelBuffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false)
}

class WebRtcVoiceEngine(
    private val inputDeviceName: () -> String?,
    private val outputDeviceName: () -> String?,
) : VoiceEngine {

    private var deviceModule: AudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null

    @Volatile
    private var localTrack: AudioTrack? = null

    override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
        val f = factory()
        val peer = Peer(f, VoiceEngineTranslation.configuration(iceServers))
        return peer
    }

    /** Re-apply the panel's current mic/speaker choices to the live device module. */
    fun applyDeviceChoices() {
        val module = deviceModule ?: return
        applyDevices(module)
    }

    /**
     * The engine-reported local microphone level, 0..1, while a call's
     * capture track exists; 0 otherwise or when the engine cannot
     * report one. The authoritative per-peer levels are the core's
     * SLData mixer frames (the participants flow) — this is only the
     * panel's own-mic meter during a call.
     */
    fun localMicLevel(): Float {
        val track = localTrack ?: return 0f
        return runCatching { (track.signalLevel / 32767f).coerceIn(0f, 1f) }.getOrDefault(0f)
    }

    private fun factory(): PeerConnectionFactory {
        factory?.let { return it }
        synchronized(this) {
            factory?.let { return it }
            val module = AudioDeviceModule(AudioLayer.kWindowsCoreAudio2)
            applyDevices(module)
            val created = PeerConnectionFactory(module)
            deviceModule = module
            factory = created
            return created
        }
    }

    private fun applyDevices(module: AudioDeviceModuleBase) {
        inputDeviceName()?.takeIf { it.isNotBlank() }?.let { wanted ->
            runCatching {
                module.recordingDevices.firstOrNull { it.name == wanted }?.let { module.setRecordingDevice(it) }
            }
        }
        outputDeviceName()?.takeIf { it.isNotBlank() }?.let { wanted ->
            runCatching {
                module.playoutDevices.firstOrNull { it.name == wanted }?.let { module.setPlayoutDevice(it) }
            }
        }
    }

    private inner class Peer(
        private val factory: PeerConnectionFactory,
        configuration: RTCConfiguration,
    ) : VoicePeerConnection, PeerConnectionObserver {
        private val pc: RTCPeerConnection = factory.createPeerConnection(configuration, this)
        private val closed = AtomicBoolean(false)
        private var channel: Channel? = null
        private var micSource: AudioTrackSource? = null
        private var micTrack: AudioTrack? = null

        override var listener: VoicePeerListener? = null

        override fun createDataChannel(label: String): VoiceDataChannel {
            val init = dev.onvoid.webrtc.RTCDataChannelInit().apply { ordered = true }
            val created = Channel(pc.createDataChannel(label, init))
            channel = created
            return created
        }

        override fun addMicrophoneTrack() {
            val source = factory.createAudioSource(AudioOptions())
            val track = factory.createAudioTrack("linkpoint-mic", source)
            pc.addTrack(track, listOf("linkpoint-voice"))
            micSource = source
            micTrack = track
            localTrack = track
        }

        override suspend fun createOffer(): String = suspendCancellableCoroutine { cont ->
            pc.createOffer(RTCOfferOptions(), object : CreateSessionDescriptionObserver {
                override fun onSuccess(description: RTCSessionDescription) {
                    if (cont.isActive) cont.resume(description.sdp)
                }

                override fun onFailure(error: String) {
                    if (cont.isActive) cont.resumeWithException(VoiceException("Engine createOffer failed: $error"))
                }
            })
        }

        override suspend fun setLocalDescription(sdp: String) =
            setDescription(RTCSessionDescription(RTCSdpType.OFFER, sdp), local = true)

        override suspend fun setRemoteDescription(sdp: String) =
            setDescription(RTCSessionDescription(RTCSdpType.ANSWER, sdp), local = false)

        private suspend fun setDescription(description: RTCSessionDescription, local: Boolean) =
            suspendCancellableCoroutine { cont ->
                val observer = object : SetSessionDescriptionObserver {
                    override fun onSuccess() {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(error: String) {
                        if (cont.isActive) {
                            cont.resumeWithException(
                                VoiceException("Engine set${if (local) "Local" else "Remote"}Description failed: $error"),
                            )
                        }
                    }
                }
                if (local) pc.setLocalDescription(description, observer) else pc.setRemoteDescription(description, observer)
            }

        override fun setMicrophoneEnabled(enabled: Boolean) {
            runCatching { micTrack?.isEnabled = enabled }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { channel?.close() }
            channel = null
            if (localTrack === micTrack) localTrack = null
            runCatching { micTrack?.dispose() }
            runCatching { micSource?.dispose() }
            micTrack = null
            micSource = null
            runCatching { pc.close() }
        }

        // ---- PeerConnectionObserver (engine threads; forward only, never block) ----

        override fun onIceCandidate(candidate: RTCIceCandidate) {
            listener?.onIceCandidate(VoiceEngineTranslation.candidate(candidate))
        }

        override fun onIceGatheringChange(state: RTCIceGatheringState) {
            if (state == RTCIceGatheringState.COMPLETE) listener?.onIceGatheringComplete()
        }

        override fun onIceConnectionChange(state: RTCIceConnectionState) {
            if (state == RTCIceConnectionState.FAILED) listener?.onIceConnectionFailed()
        }
    }

    private class Channel(
        private val rtc: dev.onvoid.webrtc.RTCDataChannel,
    ) : VoiceDataChannel, RTCDataChannelObserver {
        override var listener: VoiceDataChannelListener? = null

        @Volatile
        private var openNotified = false

        init {
            rtc.registerObserver(this)
        }

        override val isOpen: Boolean
            get() = runCatching { rtc.state == RTCDataChannelState.OPEN }.getOrDefault(false)

        override fun send(text: String): Boolean {
            if (!isOpen) return false
            return runCatching {
                rtc.send(VoiceEngineTranslation.dataChannelBuffer(text))
                true
            }.getOrDefault(false)
        }

        override fun close() {
            runCatching { rtc.unregisterObserver() }
            runCatching { rtc.close() }
            runCatching { rtc.dispose() }
        }

        // ---- RTCDataChannelObserver ----

        override fun onBufferedAmountChange(previousAmount: Long) {}

        override fun onStateChange() {
            if (isOpen && !openNotified) {
                openNotified = true
                listener?.onOpen()
            }
        }

        override fun onMessage(buffer: RTCDataChannelBuffer) {
            VoiceEngineTranslation.dataChannelText(buffer)?.let { listener?.onMessage(it) }
        }
    }
}
