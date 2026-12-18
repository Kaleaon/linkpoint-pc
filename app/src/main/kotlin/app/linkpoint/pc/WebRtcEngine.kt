package app.linkpoint.pc

import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceCandidate
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoiceException
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceProcessingSettings
import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.PeerConnectionObserver
import dev.onvoid.webrtc.RTCBundlePolicy
import dev.onvoid.webrtc.RTCConfiguration
import dev.onvoid.webrtc.RTCDataChannelBuffer
import dev.onvoid.webrtc.RTCDataChannelInit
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
import dev.onvoid.webrtc.media.audio.AudioProcessing
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.AudioTrackSource
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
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
 *
 * U-32 engine boundary, verified (mirror cycle 70, Dec 2, 2026 —
 * design §6, trunk `VoiceApmConfig.kt` @ aee881cb, webrtc-java
 * 1.0.2 sources @ v1.0.2): the factory is built with the ADM + the
 * `AudioProcessing` carrying the APM plan (`PeerConnectionFactory
 * (module, ap)`), which the binding wires as the factory's APM and
 * the capture proxy's APM, so record and playout reach the same
 * module; without an APM the binding builds a default builtin APM
 * (all components disabled at create-time), so the fallback path is
 * unprocessed rather than broken. The mic source's `AudioOptions`
 * are pinned from the staged plan ([VoiceEngineTranslation
 * .audioOptions]) — in 1.0.2 they are inert for processing, but the
 * bare default is all-false, the opposite of the viewer shape.
 * Binding limits, recorded not worked around: the ADM exposes no
 * stereo recording/playout setters, so the viewer's mono-capture /
 * stereo-playout shape cannot be set through it — whether the native
 * defaults match is pending a real-PC check; there is no
 * hardware-processing disable on the Windows ADM path (the Java
 * SDK's `setUseHardware*` flags are Android-only — Windows Core
 * Audio exposes no such toggle to libwebrtc, so software APM via
 * the factory is the whole story); the viewer port range 60000–
 * 60100 is available via `PortAllocatorConfig.minPort/maxPort` but
 * deliberately NOT set — no live ICE leg exists to prove the
 * 100-port range from Joe's network, so it is a candidate for the
 * live-leg session, not a blind mirror. No Windows Voice Clarity
 * yet — pending, not this cycle.
 *
 * Mirror cycle 73 (Dec 2, 2026) re-verified this adapter
 * field-for-field against the Studio landing's
 * `AndroidWebRtcVoiceEngine` (remote main cb2c91d2, blobs
 * 55dd9ece / 93b54db8): the core contract file is byte-identical
 * between base-seed and the Android tree (`VoiceEngine.kt`
 * 93b54db8); the APM plan data class + `fromSettings` are
 * identical to the trunk's `VoiceApmConfig.kt` (4c4ee9b1, re-checked
 * this cycle); factory/ADM/APM application, the mic track, the
 * ordered "SLData" channel before the offer, MAXBUNDLE + REQUIRE
 * RTCP mux all match — see [VoiceEngineTranslation.offerOptions]
 * and [VoiceEngineTranslation.dataChannelInit] for the two shapes
 * this cycle pinned. Two divergences, recorded not changed:
 * (1) the offer receive flags have no binding knob (see
 * `offerOptions`); (2) listen-only: Android's `addMicrophoneTrack`
 * returns silently without a track when mic permission is absent
 * (still negotiates audio receive), while this engine throws
 * `VoiceException` on any mic failure and the join fails — the
 * trunk degrades, the bridge fails clean. Flipping that is a
 * join-semantics + panel-state decision (the WinUI shell has no
 * listen-only state yet), so it stays open as O-73-V1, not a
 * silent change. Install point: Android installs its engine once
 * at host init (`ViewerHost`, `session.voice.engine =
 * voiceEngine`); the bridge installs lazily at join via
 * `installVoiceEngine` so login never loads the natives — a
 * deliberate difference, not drift.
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

    /**
     * The offer options the bridge passes to `createOffer` (mirror
     * cycle 73, verified against the Android adapter
     * `AndroidWebRtcVoiceEngine.createOffer`, remote main cb2c91d2):
     * the bare `RTCOfferOptions()` — no ICE restart, no
     * restrict-to-stable-or-have-local-offer, voice activity
     * detection on (the three javap-verified 1.0.2 defaults).
     *
     * Binding limit, recorded not worked around: the Android adapter
     * passes `OfferToReceiveAudio=true, OfferToReceiveVideo=false`
     * in its offer MediaConstraints, but webrtc-java 1.0.2 exposes
     * NO offer-to-receive fields on `RTCOfferOptions` at all
     * (javap: only `iceRestart`,
     * `restrictToStableOrHaveLocalOffer`, `voiceActivityDetection`),
     * so the bridge cannot express the receive direction
     * explicitly — the native default governs, with the mic track
     * already added before the offer (contract point 3). Whether
     * the native default offers audio receive here is a live-leg
     * question, not a claim: no live voice leg exists yet.
     */
    fun offerOptions(): RTCOfferOptions = RTCOfferOptions()

    /**
     * The data-channel init the bridge passes to
     * `createDataChannel` (mirror cycle 73, the Android
     * `SLData` shape): ordered, unnegotiated, no retransmit caps.
     * The 1.0.2 defaults already are this shape (javap:
     * `ordered=true`, `negotiated=false`, `maxPacketLifeTime=-1`,
     * `maxRetransmits=-1`, `id=-1`, `priority=LOW`) — the explicit
     * `ordered = true` pins the contract point instead of relying
     * on the default, the way the Android adapter sets it
     * explicitly in its `DataChannel.Init`.
     */
    fun dataChannelInit(): RTCDataChannelInit =
        RTCDataChannelInit().apply { ordered = true }

    /**
     * The APM plan → mic-source [AudioOptions] (U-32, mirror cycle 70):
     * the viewer values for the audio source — echo cancellation,
     * AGC and noise suppression from the plan, high-pass always on —
     * matching the viewer audio shape in design §6
     * (`AudioOptions` auto_gain_control / echo_cancellation /
     * noise_suppression true).
     *
     * Why this is pinned explicitly instead of relying on the
     * `AudioOptions()` default: the default constructor leaves all
     * four fields false (verified by javap on webrtc-java 1.0.2 —
     * the constructor assigns nothing), which is the opposite of the
     * viewer shape. In webrtc-java 1.0.2 the options are inert for
     * processing — `DeviceAudioSource` stores them and only exposes
     * them via `options()`; the capture path runs
     * `ProcessAudioFrame` through the factory's shared
     * `AudioProcessing`, whose config is what
     * [WebRtcVoiceEngine.applyVoiceProcessing] sets (verified
     * against the v1.0.2 sources:
     * `DeviceAudioSource.cpp`, `JNI_PeerConnectionFactory.cpp`
     * `:126-203` — the Java `AudioProcessing` becomes the factory's
     * APM via `CustomAudioProcessing` and the capture proxy's APM
     * via `SetAudioProcessing`, so record and playout reach the same
     * module, which is what echo cancellation needs). Pinning the
     * viewer values here means any consumer of the source options —
     * present or in a later binding — sees the viewer shape instead
     * of all-false; the APM config applied through the factory
     * remains authoritative for the actual processing.
     */
    fun audioOptions(plan: VoiceApmConfig): AudioOptions =
        AudioOptions().apply {
            echoCancellation = plan.echoCancellerEnabled
            autoGainControl = plan.gainController2Enabled
            noiseSuppression = plan.noiseSuppressionEnabled
            highpassFilter = plan.highPassFilterEnabled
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

/**
 * Convert anything the native layer throws into the boundary's
 * [VoiceException]. This conversion is load-bearing, not cosmetic: the
 * core's join path catches `Exception` only, so a native load failure
 * surfacing as an `Error` (UnsatisfiedLinkError, NoClassDefFoundError,
 * ExceptionInInitializerError — the shape a missing Media Foundation /
 * failed DLL load takes) used to escape the core entirely and wedge
 * the voice session in CONNECTING forever, with Join dead and no
 * failure ever recorded. As a VoiceException the same failure lands in
 * the core's FAILED state, the panel shows it, and Join can be retried.
 * Covered by --selftest.
 */
internal fun voiceEngineFailure(what: String, t: Throwable): VoiceException {
    if (t is VoiceException) return t
    val detail = t.message ?: t.javaClass.simpleName
    return when (t) {
        is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError ->
            VoiceException(
                "The voice engine's native library could not load on this PC ($detail). " +
                    "Voice needs the Windows media components the WebRTC library is built on; " +
                    "the exact load error is in linkpoint-pc.log.",
            )
        else -> VoiceException("$what failed: $detail")
    }
}

class WebRtcVoiceEngine(
    private val inputDeviceName: () -> String?,
    private val outputDeviceName: () -> String?,
) : VoiceEngine {

    private var deviceModule: AudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null

    /**
     * The libwebrtc audio-processing instance the factory was built
     * with (U-62/U-32, mirror cycle 69): created lazily with the
     * factory, null until then — and null forever when the natives
     * cannot load, in which case processing is simply unavailable and
     * joins proceed without it (the core treats processing as
     * best-effort; a missing APM must never break a call).
     */
    private var audioProcessing: AudioProcessing? = null

    /**
     * The last APM plan applied (or staged for the factory): the
     * viewer mapping of the current voice-processing settings.
     * Exposed for --selftest — it proves the settings reached the
     * engine without loading any native.
     */
    @Volatile
    var lastAppliedApmPlan: VoiceApmConfig? = null
        private set

    /**
     * Apply the voice-processing settings (U-62): the core calls this
     * when the peer connection is created and again whenever the app
     * changes the settings. The plan is recorded immediately (so a
     * settings change before the first join is not lost) and pushed
     * into the live `AudioProcessing` when one exists; otherwise it
     * is applied at factory creation. Every native touch is guarded:
     * on a machine where the WebRTC natives cannot load, this is a
     * no-op that logs, never a join-breaking throw.
     */
    override fun applyVoiceProcessing(settings: VoiceProcessingSettings) {
        val plan = VoiceApmConfig.fromSettings(settings)
        lastAppliedApmPlan = plan
        val ap = audioProcessing ?: return
        try {
            ap.applyConfig(VoiceApmTranslation.toEngineConfig(plan))
        } catch (t: Throwable) {
            AppLog.error("voice engine: applying voice-processing settings failed", t)
        }
    }

    @Volatile
    private var localTrack: AudioTrack? = null
    @Volatile private var desiredPlayoutGain: Float = 1f
    @Volatile private var desiredPlayoutMuted: Boolean = false

    override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
        // First use is where the WebRTC natives actually load (the
        // factory is lazy so login never touches them). Any failure —
        // including Errors from the native loader — is converted and
        // logged here; see voiceEngineFailure for why raw Errors must
        // never cross this boundary.
        try {
            val f = factory()
            return Peer(f, VoiceEngineTranslation.configuration(iceServers))
        } catch (t: Throwable) {
            AppLog.error("voice engine: peer connection creation failed", t)
            throw voiceEngineFailure("Voice engine start", t)
        }
    }

    /** Re-apply the panel's current mic/speaker choices to the live device module. */
    fun applyDeviceChoices() {
        val module = deviceModule ?: return
        applyDevices(module)
        applyPlayoutVolume(module)
    }

    /**
     * Updates the WebRTC voice playout gain (`0f..1f`) and mute state.
     * Stored immediately so it takes effect when the native ADM is created,
     * and applied live when an ADM is active; safely no-ops when natives are absent.
     */
    fun setPlayoutVolume(gain: Float, muted: Boolean) {
        desiredPlayoutGain = gain.coerceIn(0f, 1f)
        desiredPlayoutMuted = muted
        val module = deviceModule ?: return
        applyPlayoutVolume(module)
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
            val module = createAudioDeviceModule()
            applyDevices(module)
            applyPlayoutVolume(module)
            // U-62/U-32 (mirror cycle 69): the factory gets the
            // viewer's APM plan via an AudioProcessing instance, so
            // the echo canceller / AGC / noise suppression the user
            // configured actually run in libwebrtc. Creating the
            // instance touches the natives, so it is guarded like
            // every other native touch here: when it fails, the
            // factory is built without APM and the call proceeds
            // unprocessed rather than not at all. The plan applied is
            // the latest the core handed over, or the viewer defaults
            // when the core has not handed any over yet.
            val ap = audioProcessing ?: createAudioProcessing()
            val created = if (ap != null) {
                try {
                    PeerConnectionFactory(module, ap)
                } catch (t: Throwable) {
                    AppLog.error("voice engine: factory with audio processing failed; continuing without APM", t)
                    runCatching { ap.dispose() }
                    audioProcessing = null
                    PeerConnectionFactory(module)
                }
            } else {
                PeerConnectionFactory(module)
            }
            deviceModule = module
            factory = created
            return created
        }
    }

    /**
     * Create the libwebrtc audio-processing instance and apply the
     * current plan to it. Returns null (logged) when the natives
     * cannot load — the caller builds the factory without APM.
     */
    private fun createAudioProcessing(): AudioProcessing? {
        val created = guarded("voice audio processing creation") { AudioProcessing() } ?: return null
        val plan = lastAppliedApmPlan ?: VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT)
        lastAppliedApmPlan = plan
        try {
            created.applyConfig(VoiceApmTranslation.toEngineConfig(plan))
        } catch (t: Throwable) {
            AppLog.error("voice engine: applying the initial voice-processing settings failed", t)
        }
        audioProcessing = created
        return created
    }

    /**
     * Create the native audio device module, walking the Windows audio
     * layers from newest to most compatible. Before 6.0.4 this asked
     * for kWindowsCoreAudio2 only, and on Joe's PC (2026-12-01 log)
     * its native initialiser threw `java.lang.Error: Create
     * AudioDeviceModule failed` — every voice join died before a peer
     * connection existed, and the panel then mislabelled the failure
     * as a firewall/NAT problem (see VoicePanel.voiceFailureMessage).
     * Each layer is tried in turn and every failure is logged, so a
     * returned log names the layer that finally worked — or, when all
     * fail, the thrown VoiceException says plainly that the PC's audio
     * device layer could not be created, with the checks to run.
     */
    private fun createAudioDeviceModule(): AudioDeviceModule {
        val layers = listOf(
            dev.onvoid.webrtc.media.audio.AudioLayer.kWindowsCoreAudio2,
            dev.onvoid.webrtc.media.audio.AudioLayer.kWindowsCoreAudio,
            dev.onvoid.webrtc.media.audio.AudioLayer.kPlatformDefaultAudio,
        )
        var lastFailure: Throwable? = null
        for (layer in layers) {
            try {
                val module = AudioDeviceModule(layer)
                if (layer != layers.first()) {
                    AppLog.info("voice engine: audio device module created with fallback layer $layer")
                }
                return module
            } catch (t: Throwable) {
                lastFailure = t
                AppLog.error("voice engine: AudioDeviceModule creation failed for layer $layer", t)
            }
        }
        throw VoiceException(
            "The voice engine could not create an audio device on this PC " +
                "(${lastFailure?.message ?: lastFailure?.javaClass?.simpleName ?: "unknown error"}). " +
                "Check that a microphone and speakers/headphones are plugged in and enabled, that " +
                "Windows Settings > Privacy > Microphone allows desktop apps, and that no other app " +
                "holds the microphone exclusively — then try Join again.",
        )
    }

    /**
     * Apply the panel's chosen devices to the engine's module. The
     * panel's pickers list Java Sound mixer names while the engine
     * enumerates its own device names, so a chosen name can legitimately
     * be absent here — that used to fail silently inside runCatching,
     * leaving the user on the default device with no hint. Now every
     * miss and every failure is logged with both the wanted name and
     * what the engine actually offers, so a returned log shows it.
     */
    private fun applyDevices(module: AudioDeviceModuleBase) {
        inputDeviceName()?.takeIf { it.isNotBlank() }?.let { wanted ->
            try {
                val devices = module.recordingDevices
                val match = devices.firstOrNull { it.name == wanted }
                if (match != null) {
                    module.setRecordingDevice(match)
                } else {
                    AppLog.info(
                        "voice engine: chosen microphone \"$wanted\" is not one of the engine's " +
                            "recording devices ${devices.map { it.name }} — the engine default is used",
                    )
                }
            } catch (t: Throwable) {
                AppLog.error("voice engine: applying the chosen microphone failed", t)
            }
        }
        outputDeviceName()?.takeIf { it.isNotBlank() }?.let { wanted ->
            try {
                val devices = module.playoutDevices
                val match = devices.firstOrNull { it.name == wanted }
                if (match != null) {
                    module.setPlayoutDevice(match)
                } else {
                    AppLog.info(
                        "voice engine: chosen speakers \"$wanted\" are not one of the engine's " +
                            "playout devices ${devices.map { it.name }} — the engine default is used",
                    )
                }
            } catch (t: Throwable) {
                AppLog.error("voice engine: applying the chosen speakers failed", t)
            }
        }
    }

    private fun applyPlayoutVolume(module: AudioDeviceModuleBase) {
        try {
            val muted = desiredPlayoutMuted || desiredPlayoutGain <= 0f
            module.setSpeakerMute(muted)
            if (!muted) {
                val minVol = module.minSpeakerVolume
                val maxVol = module.maxSpeakerVolume
                val target = AudioMixerMath.scalePlayoutVolume(desiredPlayoutGain, minVol, maxVol)
                module.setSpeakerVolume(target)
            }
        } catch (t: Throwable) {
            AppLog.error("voice engine: applying playout volume failed", t)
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
            try {
                val created = Channel(pc.createDataChannel(label, VoiceEngineTranslation.dataChannelInit()))
                channel = created
                return created
            } catch (t: Throwable) {
                AppLog.error("voice engine: data channel creation failed", t)
                throw voiceEngineFailure("Voice data channel creation", t)
            }
        }

        override fun addMicrophoneTrack() {
            // A missing/busy microphone surfaces here, at native track
            // creation. Convert (and log) like every other engine entry
            // point so the core fails the join cleanly instead of the
            // raw native error escaping past its Exception catch.
            //
            // The source options carry the viewer values from the
            // staged APM plan (U-32, mirror cycle 70 — see
            // VoiceEngineTranslation.audioOptions): the bare
            // AudioOptions() default is all-false, the opposite of
            // the viewer shape.
            try {
                val plan = lastAppliedApmPlan
                    ?: VoiceApmConfig.fromSettings(VoiceProcessingSettings.DEFAULT)
                val source = factory.createAudioSource(VoiceEngineTranslation.audioOptions(plan))
                val track = factory.createAudioTrack("linkpoint-mic", source)
                pc.addTrack(track, listOf("linkpoint-voice"))
                micSource = source
                micTrack = track
                localTrack = track
            } catch (t: Throwable) {
                AppLog.error("voice engine: microphone track creation failed", t)
                throw voiceEngineFailure("Microphone start", t)
            }
        }

        override suspend fun createOffer(): String = suspendCancellableCoroutine { cont ->
            val observer = object : CreateSessionDescriptionObserver {
                override fun onSuccess(description: RTCSessionDescription) {
                    if (cont.isActive) cont.resume(description.sdp)
                }

                override fun onFailure(error: String) {
                    if (cont.isActive) cont.resumeWithException(VoiceException("Engine createOffer failed: $error"))
                }
            }
            try {
                pc.createOffer(VoiceEngineTranslation.offerOptions(), observer)
            } catch (t: Throwable) {
                AppLog.error("voice engine: createOffer call failed", t)
                if (cont.isActive) cont.resumeWithException(voiceEngineFailure("Voice offer creation", t))
            }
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
                try {
                    if (local) pc.setLocalDescription(description, observer) else pc.setRemoteDescription(description, observer)
                } catch (t: Throwable) {
                    AppLog.error("voice engine: set${if (local) "Local" else "Remote"}Description call failed", t)
                    if (cont.isActive) cont.resumeWithException(voiceEngineFailure("Voice negotiation", t))
                }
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
            // Engine thread: log the transitions that matter so a call
            // that connects-then-dies (or never connects) leaves its
            // story in linkpoint-pc.log, not just a panel line.
            if (state == RTCIceConnectionState.FAILED || state == RTCIceConnectionState.DISCONNECTED ||
                state == RTCIceConnectionState.CONNECTED
            ) {
                AppLog.info("voice engine: ICE connection state $state")
            }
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
            } else if (!isOpen && openNotified) {
                // The control channel died mid-call: participants and
                // spatial updates stop with it. Logged because the
                // panel otherwise just goes quietly stale.
                AppLog.info("voice engine: SLData channel closed after having opened")
            }
        }

        override fun onMessage(buffer: RTCDataChannelBuffer) {
            VoiceEngineTranslation.dataChannelText(buffer)?.let { listener?.onMessage(it) }
        }
    }
}
