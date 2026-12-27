package app.linkpoint.pc

import app.linkpoint.core.model.MediaState
import app.linkpoint.core.model.ParcelMedia
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resident-controlled override for parcel audio-only media playback so the user can always
 * halt simulator-started media (`ParcelMediaCommandMessage`) in one click — parity with
 * Linkpoint Android `ParcelAudioPlayer.kt`.
 */
enum class MediaUserOverride {
    /** Follow the simulator's `ParcelMediaCommandMessage` state (`PLAY`/`LOOP`/`PAUSE`/`STOP`). */
    FOLLOW_SIMULATOR,

    /** Resident explicitly requested playback even while the simulator state is stopped/paused. */
    FORCE_PLAY,

    /** Resident explicitly stopped playback, overriding simulator `PLAY`/`LOOP` until reset or resumed. */
    FORCE_STOP,
}

/** Pure state-transition rules for [PcParcelAudioPlayer] media overrides, shared with SelfTest. */
object ParcelMediaOverrideLogic {
    fun reconcileOverride(
        currentOverride: MediaUserOverride,
        previousMediaUrl: String?,
        currentMediaUrl: String?,
        simulatorState: MediaState,
    ): MediaUserOverride {
        if (previousMediaUrl != currentMediaUrl) {
            return MediaUserOverride.FOLLOW_SIMULATOR
        }
        if (currentOverride == MediaUserOverride.FORCE_STOP && simulatorState == MediaState.STOPPED) {
            return MediaUserOverride.FOLLOW_SIMULATOR
        }
        return currentOverride
    }

    fun shouldPlayMedia(
        connected: Boolean,
        mediaOn: Boolean,
        hasAudioMedia: Boolean,
        simulatorState: MediaState,
        override: MediaUserOverride,
    ): Boolean {
        if (!connected || !mediaOn || !hasAudioMedia) return false
        return when (override) {
            MediaUserOverride.FOLLOW_SIMULATOR -> simulatorState == MediaState.PLAYING
            MediaUserOverride.FORCE_PLAY -> true
            MediaUserOverride.FORCE_STOP -> false
        }
    }

    fun nextOverrideForToggle(
        currentlyPlaying: Boolean,
        simulatorState: MediaState,
    ): MediaUserOverride = if (currentlyPlaying) {
        if (simulatorState == MediaState.PLAYING) {
            MediaUserOverride.FORCE_STOP
        } else {
            MediaUserOverride.FOLLOW_SIMULATOR
        }
    } else {
        if (simulatorState == MediaState.PLAYING) {
            MediaUserOverride.FOLLOW_SIMULATOR
        } else {
            MediaUserOverride.FORCE_PLAY
        }
    }
}

/** Playback lifecycle state for one streaming channel (parcel music or parcel audio media). */
enum class StreamStatus {
    IDLE,
    PREPARING,
    PLAYING,
    PAUSED,
    ERROR,
}

/** Observable state rendered by the Parcel panel and audio HUD. */
data class ParcelAudioState(
    val musicUrl: String? = null,
    val customMusicUrl: String = "",
    val activeMusicUrl: String? = null,
    val music: StreamStatus = StreamStatus.IDLE,
    val musicMessage: String? = null,
    val musicMeta: StreamMeta = StreamMeta(),
    val musicVolume: Int = 80,
    val musicMuted: Boolean = false,
    val media: ParcelMedia? = null,
    val mediaStatus: StreamStatus = StreamStatus.IDLE,
    val mediaMessage: String? = null,
    val mediaMeta: StreamMeta = StreamMeta(),
    val mediaOverride: MediaUserOverride = MediaUserOverride.FOLLOW_SIMULATOR,
    val mediaWanted: Boolean = false,
    val runtimeAvailable: Boolean = false,
    val runtimeNotice: String? = null,
) {
    val isMediaPlaying: Boolean
        get() = mediaWanted || mediaStatus == StreamStatus.PLAYING || mediaStatus == StreamStatus.PREPARING

    val isMusicPlaying: Boolean
        get() = music == StreamStatus.PLAYING || music == StreamStatus.PREPARING

    val nowPlayingBanner: String?
        get() = musicMeta.displayLine ?: mediaMeta.displayLine
}

// ---------------------------------------------------------------------------
// JNA libvlc native bindings (zero extra JARs; reuses jna-5.15.0.jar)
// ---------------------------------------------------------------------------

/** Minimal C ABI surface of `libvlc` needed for internet radio, HLS, and MOAP video playback. */
internal interface LibVlcNative : Library {
    fun libvlc_new(argc: Int, argv: StringArray?): Pointer?
    fun libvlc_release(instance: Pointer)
    fun libvlc_media_new_location(instance: Pointer, mrl: String): Pointer?
    fun libvlc_media_add_option(media: Pointer, options: String)
    fun libvlc_media_get_meta(media: Pointer, meta: Int): Pointer?
    fun libvlc_media_release(media: Pointer)
    fun libvlc_free(ptr: Pointer)
    fun libvlc_media_player_new(instance: Pointer): Pointer?
    fun libvlc_media_player_release(player: Pointer)
    fun libvlc_media_player_set_media(player: Pointer, media: Pointer?)
    fun libvlc_media_player_play(player: Pointer): Int
    fun libvlc_media_player_set_pause(player: Pointer, doPause: Int)
    fun libvlc_media_player_stop(player: Pointer)
    fun libvlc_media_player_set_hwnd(player: Pointer, drawable: Pointer?)
    fun libvlc_media_player_set_xwindow(player: Pointer, drawable: Int)
    fun libvlc_media_player_get_state(player: Pointer): Int
    fun libvlc_media_player_get_time(player: Pointer): Long
    fun libvlc_media_player_set_time(player: Pointer, timeMs: Long)
    fun libvlc_media_player_get_length(player: Pointer): Long
    fun libvlc_audio_set_volume(player: Pointer, volume: Int): Int
    fun libvlc_audio_set_mute(player: Pointer, mute: Int)
    fun libvlc_audio_get_mute(player: Pointer): Int

    companion object {
        // libvlc_meta_t constants
        const val META_TITLE = 0
        const val META_ARTIST = 1
        const val META_GENRE = 2
        const val META_NOW_PLAYING = 12

        // libvlc_state_t constants
        const val STATE_NOTHING_SPECIAL = 0
        const val STATE_OPENING = 1
        const val STATE_BUFFERING = 2
        const val STATE_PLAYING = 3
        const val STATE_PAUSED = 4
        const val STATE_STOPPED = 5
        const val STATE_ENDED = 6
        const val STATE_ERROR = 7
    }
}

/** Discovers and loads `libvlc` safely; never crashes when VLC is not installed. */
object LibVlcRuntime {
    internal const val MEDIA_EXECUTOR_THREAD_NAME: String = "linkpoint-libvlc"

    internal val SHARED_INSTANCE_ARGS: Array<String> = arrayOf(
        "--quiet",
        "--network-caching=1500",
        "--no-video-title-show",
    )

    internal data class ProbeResult(
        val available: Boolean,
        val library: LibVlcNative?,
        val message: String,
    )

    private data class CacheKey(
        val installDirPath: String,
        val portable: Boolean,
        val allowHostFallback: Boolean,
    )

    @Volatile private var cachedKey: CacheKey? = null
    @Volatile private var cached: ProbeResult? = null
    @Volatile private var mediaThread: Thread? = null

    private val instanceLock = Any()
    private var sharedInstance: Pointer? = null
    private var sharedInstanceLibrary: LibVlcNative? = null
    private var sharedInstanceRefCount: Int = 0

    internal val mediaExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, MEDIA_EXECUTOR_THREAD_NAME).apply {
            isDaemon = true
            mediaThread = this
        }
    }

    internal fun isOnMediaThread(): Boolean = Thread.currentThread() === mediaThread

    internal fun submitMediaTask(task: () -> Unit): Future<*> = mediaExecutor.submit(task)

    internal fun <T> callMediaTask(default: T, task: () -> T): T {
        if (isOnMediaThread()) {
            return runCatching(task).getOrDefault(default)
        }
        return try {
            mediaExecutor.submit<T>(task).get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            default
        } catch (_: Throwable) {
            default
        }
    }

    internal fun acquireInstance(vlc: LibVlcNative? = probe().library): Pointer? {
        val lib = vlc ?: return null
        synchronized(instanceLock) {
            if (sharedInstance != null && sharedInstanceLibrary === lib) {
                sharedInstanceRefCount++
                return sharedInstance
            }
            val created = runCatching {
                lib.libvlc_new(SHARED_INSTANCE_ARGS.size, StringArray(SHARED_INSTANCE_ARGS))
            }.getOrNull() ?: return null
            sharedInstance = created
            sharedInstanceLibrary = lib
            sharedInstanceRefCount = 1
            return created
        }
    }

    internal fun releaseInstance(vlc: LibVlcNative? = probe().library) {
        val lib = vlc ?: return
        synchronized(instanceLock) {
            val inst = sharedInstance ?: return
            if (sharedInstanceRefCount <= 0) return
            if (sharedInstanceLibrary !== null && sharedInstanceLibrary !== lib) return
            sharedInstanceRefCount--
            if (sharedInstanceRefCount == 0) {
                sharedInstance = null
                sharedInstanceLibrary = null
                runCatching { lib.libvlc_release(inst) }
            }
        }
    }

    internal fun resetCache() {
        synchronized(this) {
            cachedKey = null
            cached = null
        }
    }

    fun candidateInstallDirs(
        installDir: File = AppDataPaths.installDir(),
        isWindows: Boolean = System.getProperty("os.name", "").lowercase().contains("win"),
        portable: Boolean = AppDataPaths.isPortable(installDir),
        allowHostFallback: Boolean = AppConfig.load().allowPortableHostMediaFallback,
        env: Map<String, String> = runCatching { System.getenv() }.getOrDefault(emptyMap()),
    ): List<File> {
        val dirs = ArrayList<File>()
        // Prioritize bundled app-local libvlc relative to the install root.
        dirs += File(installDir, "app/vlc")
        dirs += File(installDir, "vlc")
        val includeHostPaths = !portable || allowHostFallback
        if (includeHostPaths) {
            val envPlugin = env["VLC_PLUGIN_PATH"]?.takeIf { it.isNotBlank() }
            if (envPlugin != null) {
                val f = File(envPlugin)
                dirs += f
                f.parentFile?.let { dirs += it }
            }
            if (isWindows) {
                val pf = env["ProgramFiles"] ?: "C:\\Program Files"
                val pf86 = env["ProgramFiles(x86)"] ?: "C:\\Program Files (x86)"
                dirs += File(pf, "VideoLAN\\VLC")
                dirs += File(pf86, "VideoLAN\\VLC")
            } else {
                dirs += File("/usr/lib/x86_64-linux-gnu")
                dirs += File("/usr/lib64")
                dirs += File("/usr/lib")
            }
        }
        return dirs.distinct()
    }

    internal fun probe(
        installDir: File = AppDataPaths.installDir(),
        portable: Boolean = AppDataPaths.isPortable(installDir),
        allowHostFallback: Boolean = AppConfig.load().allowPortableHostMediaFallback,
    ): ProbeResult {
        val key = CacheKey(installDir.absolutePath, portable, allowHostFallback)
        if (cachedKey == key) {
            cached?.let { return it }
        }
        synchronized(this) {
            if (cachedKey == key) {
                cached?.let { return it }
            }
            for (dir in candidateInstallDirs(
                installDir = installDir,
                portable = portable,
                allowHostFallback = allowHostFallback,
            )) {
                if (dir.isDirectory) {
                    runCatching { NativeLibrary.addSearchPath("vlc", dir.absolutePath) }
                    runCatching { NativeLibrary.addSearchPath("libvlc", dir.absolutePath) }
                    runCatching { NativeLibrary.addSearchPath("vlccore", dir.absolutePath) }
                    runCatching { NativeLibrary.addSearchPath("libvlccore", dir.absolutePath) }
                }
            }
            val loaded = runCatching { Native.load("vlc", LibVlcNative::class.java) }.getOrNull()
                ?: runCatching { Native.load("libvlc", LibVlcNative::class.java) }.getOrNull()
            val result = if (loaded != null) {
                ProbeResult(true, loaded, "libvlc runtime loaded")
            } else if (portable && !allowHostFallback) {
                ProbeResult(
                    available = false,
                    library = null,
                    message = "Bundled libvlc runtime not found in app/vlc — restore the bundled app/vlc folder or enable host fallback in Settings.",
                )
            } else {
                ProbeResult(
                    available = false,
                    library = null,
                    message = "libvlc runtime not found — restore bundled app/vlc or install VLC media player (64-bit) to play parcel audio and video streams.",
                )
            }
            cachedKey = key
            cached = result
            return result
        }
    }
}

/** Abstraction over a single streaming audio/video player instance (libvlc in production, fake in selftest). */
interface StreamMediaBackend {
    val isAvailable: Boolean
    val unavailableMessage: String?

    fun play(url: String, volume: Int, muted: Boolean, loop: Boolean = false, videoHwnd: Long = 0L): Boolean
    fun setPaused(paused: Boolean)
    fun stop()
    fun setVolume(volume: Int)
    fun setMuted(muted: Boolean)
    fun seekMs(positionMs: Long)
    fun currentMeta(): StreamMeta
    fun isStreamEndedOrError(): Boolean
    fun release()
}

/** Production [StreamMediaBackend] backed by native `libvlc` via JNA. */
class LibVlcStreamBackend internal constructor(
    private val audioOnly: Boolean = true,
    probeOverride: LibVlcRuntime.ProbeResult? = null,
) : StreamMediaBackend {
    constructor(audioOnly: Boolean = true) : this(audioOnly = audioOnly, probeOverride = null)

    private val probe = probeOverride ?: LibVlcRuntime.probe()
    private val lib: LibVlcNative? = probe.library
    // Native pointers and ref-count flag below are accessed exclusively on LibVlcRuntime.mediaExecutor.
    private var instance: Pointer? = null
    private var acquiredInstance: Boolean = false
    private var player: Pointer? = null
    private var currentMedia: Pointer? = null
    private val released = AtomicBoolean(false)

    override val isAvailable: Boolean get() = lib != null && !released.get()
    override val unavailableMessage: String? get() = if (lib == null) probe.message else null

    private fun ensurePlayerOnExecutor(vlc: LibVlcNative): Boolean {
        if (released.get()) return false
        if (instance == null) {
            val acquired = LibVlcRuntime.acquireInstance(vlc) ?: return false
            instance = acquired
            acquiredInstance = true
        }
        val inst = instance ?: return false
        if (player == null) {
            player = runCatching { vlc.libvlc_media_player_new(inst) }.getOrNull()
        }
        return player != null
    }

    override fun play(url: String, volume: Int, muted: Boolean, loop: Boolean, videoHwnd: Long): Boolean {
        val vlc = lib ?: return false
        if (released.get()) return false
        return LibVlcRuntime.callMediaTask(default = false) {
            if (released.get()) return@callMediaTask false
            if (!ensurePlayerOnExecutor(vlc)) return@callMediaTask false
            val inst = instance ?: return@callMediaTask false
            val mp = player ?: return@callMediaTask false
            runCatching {
                currentMedia?.let { vlc.libvlc_media_release(it); currentMedia = null }
                val media = vlc.libvlc_media_new_location(inst, url) ?: return@callMediaTask false
                if (loop) vlc.libvlc_media_add_option(media, ":input-repeat=65535")
                if (audioOnly) vlc.libvlc_media_add_option(media, ":no-video")
                vlc.libvlc_media_player_set_media(mp, media)
                currentMedia = media
                if (!audioOnly && videoHwnd != 0L) {
                    val isWindows = System.getProperty("os.name", "").lowercase().contains("win")
                    if (isWindows) {
                        vlc.libvlc_media_player_set_hwnd(mp, Pointer.createConstant(videoHwnd))
                    } else {
                        vlc.libvlc_media_player_set_xwindow(mp, videoHwnd.toInt())
                    }
                }
                vlc.libvlc_audio_set_volume(mp, volume.coerceIn(0, 100))
                vlc.libvlc_audio_set_mute(mp, if (muted) 1 else 0)
                vlc.libvlc_media_player_play(mp) == 0
            }.getOrDefault(false)
        }
    }

    override fun setPaused(paused: Boolean) {
        val vlc = lib ?: return
        if (released.get()) return
        runCatching {
            LibVlcRuntime.submitMediaTask {
                if (released.get()) return@submitMediaTask
                val mp = player ?: return@submitMediaTask
                runCatching { vlc.libvlc_media_player_set_pause(mp, if (paused) 1 else 0) }
            }
        }
    }

    override fun stop() {
        val vlc = lib ?: return
        if (released.get()) return
        runCatching {
            LibVlcRuntime.submitMediaTask {
                val mp = player ?: return@submitMediaTask
                runCatching { vlc.libvlc_media_player_stop(mp) }
            }
        }
    }

    override fun setVolume(volume: Int) {
        val vlc = lib ?: return
        if (released.get()) return
        val clamped = volume.coerceIn(0, 100)
        runCatching {
            LibVlcRuntime.submitMediaTask {
                if (released.get()) return@submitMediaTask
                val mp = player ?: return@submitMediaTask
                runCatching { vlc.libvlc_audio_set_volume(mp, clamped) }
            }
        }
    }

    override fun setMuted(muted: Boolean) {
        val vlc = lib ?: return
        if (released.get()) return
        runCatching {
            LibVlcRuntime.submitMediaTask {
                if (released.get()) return@submitMediaTask
                val mp = player ?: return@submitMediaTask
                runCatching { vlc.libvlc_audio_set_mute(mp, if (muted) 1 else 0) }
            }
        }
    }

    override fun seekMs(positionMs: Long) {
        val vlc = lib ?: return
        if (released.get()) return
        val clampedMs = positionMs.coerceAtLeast(0L)
        runCatching {
            LibVlcRuntime.submitMediaTask {
                if (released.get()) return@submitMediaTask
                val mp = player ?: return@submitMediaTask
                runCatching { vlc.libvlc_media_player_set_time(mp, clampedMs) }
            }
        }
    }

    override fun currentMeta(): StreamMeta {
        val vlc = lib ?: return StreamMeta()
        if (released.get()) return StreamMeta()
        return LibVlcRuntime.callMediaTask(default = StreamMeta()) {
            if (released.get()) return@callMediaTask StreamMeta()
            val media = currentMedia ?: return@callMediaTask StreamMeta()
            fun readMeta(id: Int): String? {
                val ptr = runCatching { vlc.libvlc_media_get_meta(media, id) }.getOrNull() ?: return null
                return try {
                    ptr.getString(0, "UTF-8")?.trim()?.ifEmpty { null }
                } finally {
                    runCatching { vlc.libvlc_free(ptr) }
                }
            }
            StreamMeta(
                title = readMeta(LibVlcNative.META_TITLE),
                artist = readMeta(LibVlcNative.META_ARTIST),
                genre = readMeta(LibVlcNative.META_GENRE),
                nowPlaying = readMeta(LibVlcNative.META_NOW_PLAYING),
            )
        }
    }

    override fun isStreamEndedOrError(): Boolean {
        val vlc = lib ?: return false
        if (released.get()) return false
        return LibVlcRuntime.callMediaTask(default = false) {
            if (released.get()) return@callMediaTask false
            val mp = player ?: return@callMediaTask false
            val state = runCatching { vlc.libvlc_media_player_get_state(mp) }.getOrDefault(LibVlcNative.STATE_NOTHING_SPECIAL)
            state == LibVlcNative.STATE_ERROR || state == LibVlcNative.STATE_ENDED
        }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        val vlc = lib ?: return
        runCatching {
            LibVlcRuntime.submitMediaTask {
                val mp = player
                player = null
                val media = currentMedia
                currentMedia = null
                val hadInstance = acquiredInstance
                acquiredInstance = false
                instance = null
                runCatching {
                    if (mp != null) {
                        vlc.libvlc_media_player_stop(mp)
                        vlc.libvlc_media_player_release(mp)
                    }
                }
                runCatching {
                    if (media != null) {
                        vlc.libvlc_media_release(media)
                    }
                }
                if (hadInstance) {
                    LibVlcRuntime.releaseInstance(vlc)
                }
            }
        }
    }
}

/**
 * Primary parcel audio [StreamMediaBackend] backed by the shared [OpenAlSoundBackend]
 * and native streaming decoders (`stb_vorbis` push-mode + `libmpg123`).
 *
 * Delegates to an optional `libvlc` fallback ([fallbackBackendFactory]) ONLY when an
 * unsupported codec or container (such as AAC or HLS) is encountered AND
 * [fallbackAvailable] succeeds. Native OpenAL playback is stopped before starting
 * `libvlc`, and `libvlc` is stopped before starting native OpenAL playback, so both
 * stacks never play concurrently.
 */
class OpenAlStreamMediaBackend(
    private val sinkFactory: PcmStreamSinkFactory,
    private val streamOpener: StreamOpener = HttpStreamOpener(),
    private val fallbackAvailable: () -> Boolean = { LibVlcRuntime.probe().available },
    private val fallbackBackendFactory: () -> StreamMediaBackend = { LibVlcStreamBackend(audioOnly = true) },
) : StreamMediaBackend {
    constructor(
        soundBackend: OpenAlSoundBackend,
        streamOpener: StreamOpener = HttpStreamOpener(),
        fallbackAvailable: () -> Boolean = { LibVlcRuntime.probe().available },
        fallbackBackendFactory: () -> StreamMediaBackend = { LibVlcStreamBackend(audioOnly = true) },
    ) : this(
        sinkFactory = PcmStreamSinkFactory { initialGain -> soundBackend.openStream(initialGain) },
        streamOpener = streamOpener,
        fallbackAvailable = fallbackAvailable,
        fallbackBackendFactory = fallbackBackendFactory,
    )

    private val released = AtomicBoolean(false)
    private val lock = Any()
    private var fallbackBackend: StreamMediaBackend? = null

    @Volatile private var usingFallback: Boolean = false
    @Volatile private var lastVolume: Int = 80
    @Volatile private var lastMuted: Boolean = false
    @Volatile private var lastLoop: Boolean = false
    @Volatile private var lastErrorMessage: String? = null

    private val nativePlayer = ParcelMusicPlayer(
        sinkFactory = sinkFactory,
        streamOpener = streamOpener,
        onUnsupportedFormat = { url, reason -> delegateUnsupportedToFallback(url, reason) },
    )

    override val isAvailable: Boolean get() = !released.get()
    override val unavailableMessage: String? get() = lastErrorMessage

    /** True when the optional `libvlc` fallback is currently active (exposed for `--selftest`). */
    val isUsingFallback: Boolean get() = usingFallback

    /** Current native [ParcelMusicSnapshot] (exposed for UI and `--selftest`). */
    val nativeSnapshot: ParcelMusicSnapshot get() = nativePlayer.currentSnapshot

    override fun play(url: String, volume: Int, muted: Boolean, loop: Boolean, videoHwnd: Long): Boolean {
        if (released.get()) return false
        lastVolume = volume.coerceIn(0, 100)
        lastMuted = muted
        lastLoop = loop
        lastErrorMessage = null

        if (isFallbackOnlyUrl(url)) {
            return startFallback(url, "Unsupported native codec/HLS URL")
        }

        // Stop any active libvlc fallback before starting native OpenAL streaming.
        synchronized(lock) {
            if (usingFallback) {
                runCatching { fallbackBackend?.stop() }
                usingFallback = false
            }
        }
        val gain = if (muted) 0f else lastVolume / 100f
        nativePlayer.setEnabled(true)
        nativePlayer.setGain(gain)
        nativePlayer.play(url)
        return true
    }

    private fun delegateUnsupportedToFallback(url: String, reason: String) {
        if (released.get()) return
        nativePlayer.stop()
        startFallback(url, reason)
    }

    private fun startFallback(url: String, reason: String): Boolean {
        nativePlayer.stop()
        if (!fallbackAvailable()) {
            usingFallback = false
            lastErrorMessage = "$reason — install 64-bit VLC for AAC/HLS streams."
            return false
        }
        val fb = synchronized(lock) {
            if (released.get()) return false
            val existing = fallbackBackend ?: fallbackBackendFactory().also { fallbackBackend = it }
            usingFallback = true
            existing
        }
        if (!fb.isAvailable) {
            usingFallback = false
            lastErrorMessage = fb.unavailableMessage ?: "$reason — libvlc unavailable."
            return false
        }
        val ok = fb.play(url, lastVolume, lastMuted, loop = lastLoop)
        if (!ok) {
            usingFallback = false
            lastErrorMessage = "libvlc fallback failed to start stream."
        }
        return ok
    }

    override fun setPaused(paused: Boolean) {
        if (usingFallback) {
            fallbackBackend?.setPaused(paused)
        } else if (paused) {
            nativePlayer.pause()
        } else {
            nativePlayer.play()
        }
    }

    override fun stop() {
        nativePlayer.stop()
        synchronized(lock) {
            runCatching { fallbackBackend?.stop() }
            usingFallback = false
        }
    }

    override fun setVolume(volume: Int) {
        lastVolume = volume.coerceIn(0, 100)
        if (usingFallback) {
            fallbackBackend?.setVolume(lastVolume)
        } else {
            nativePlayer.setGain(if (lastMuted) 0f else lastVolume / 100f)
        }
    }

    override fun setMuted(muted: Boolean) {
        lastMuted = muted
        if (usingFallback) {
            fallbackBackend?.setMuted(muted)
        } else {
            nativePlayer.setGain(if (muted) 0f else lastVolume / 100f)
        }
    }

    override fun seekMs(positionMs: Long) {
        if (usingFallback) fallbackBackend?.seekMs(positionMs)
    }

    override fun currentMeta(): StreamMeta {
        if (usingFallback) {
            return fallbackBackend?.currentMeta() ?: StreamMeta()
        }
        val snap = nativePlayer.currentSnapshot
        return StreamMeta(
            title = snap.streamTitle.ifBlank { null },
            station = snap.stationName.ifBlank { null },
            nowPlaying = snap.streamTitle.ifBlank { null },
        )
    }

    override fun isStreamEndedOrError(): Boolean {
        if (usingFallback) {
            return fallbackBackend?.isStreamEndedOrError() == true
        }
        return nativePlayer.currentSnapshot.state == ParcelMusicState.ERROR || lastErrorMessage != null
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        nativePlayer.shutdown()
        synchronized(lock) {
            runCatching { fallbackBackend?.release() }
            fallbackBackend = null
            usingFallback = false
        }
    }

    companion object {
        internal fun isFallbackOnlyUrl(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            return path.endsWith(".m3u8") ||
                path.endsWith(".aac") ||
                path.endsWith(".m4a") ||
                path.endsWith(".opus")
        }
    }
}

/**
 * Unified coordinator for parcel internet audio streams:
 *  - **music**: parcel `musicUrl` or resident-supplied custom radio URL (unpacks `.pls`/`.m3u`/`.xspf`,
 *    decodes MP3/Ogg natively on OpenAL Soft with optional `libvlc` fallback for AAC/HLS, extracts
 *    ICY metadata, reconnects on drop, respects stop/pause overrides).
 *  - **media**: audio-only `ParcelMedia`, controlled by simulator `ParcelMediaCommandMessage`
 *    and resident one-click [MediaUserOverride].
 */
class PcParcelAudioPlayer(
    private val scope: CoroutineScope,
    private val musicBackend: StreamMediaBackend = LibVlcStreamBackend(audioOnly = true),
    private val mediaBackend: StreamMediaBackend = LibVlcStreamBackend(audioOnly = true),
    initialCustomUrl: String = "",
    initialMusicEnabled: Boolean = true,
    initialMusicVolume: Int = 80,
    initialMediaEnabled: Boolean = true,
    initialMediaVolume: Int = 80,
) {
    private val _state = MutableStateFlow(
        ParcelAudioState(
            customMusicUrl = initialCustomUrl.trim(),
            musicVolume = initialMusicVolume.coerceIn(0, 100),
            runtimeAvailable = musicBackend.isAvailable,
            runtimeNotice = musicBackend.unavailableMessage,
        ),
    )
    val state: StateFlow<ParcelAudioState> = _state

    @Volatile private var connected: Boolean = false
    @Volatile private var parcelMusicUrl: String? = null
    @Volatile private var customMusicUrl: String = initialCustomUrl.trim()
    @Volatile private var musicEnabled: Boolean = initialMusicEnabled
    @Volatile private var musicVolume: Int = initialMusicVolume.coerceIn(0, 100)
    @Volatile private var musicMuted: Boolean = false
    @Volatile private var userPaused: Boolean = false
    @Volatile private var stoppedMusicUrl: String? = null

    @Volatile private var parcelMedia: ParcelMedia? = null
    @Volatile private var simulatorMediaState: MediaState = MediaState.STOPPED
    @Volatile private var simulatorMediaLoop: Boolean = false
    @Volatile private var mediaEnabled: Boolean = initialMediaEnabled
    @Volatile private var mediaVolume: Int = initialMediaVolume.coerceIn(0, 100)
    @Volatile private var mediaOverride: MediaUserOverride = MediaUserOverride.FOLLOW_SIMULATOR
    @Volatile private var lastMediaUrl: String? = null
    @Volatile private var activeMusicTarget: String? = null
    @Volatile private var activeMediaTarget: String? = null

    private var musicJob: Job? = null
    private var mediaJob: Job? = null

    /** Update simulator connection + parcel music/media inputs. */
    fun updateFromSession(
        isConnected: Boolean,
        musicUrl: String?,
        media: ParcelMedia?,
        simState: MediaState,
        simLoop: Boolean = false,
    ) {
        connected = isConnected
        parcelMusicUrl = musicUrl?.trim()?.ifBlank { null }
        parcelMedia = media
        simulatorMediaState = simState
        simulatorMediaLoop = simLoop
        reconcile()
    }

    /** Update audio preferences from Settings / AppConfig. */
    fun updatePreferences(
        musicOn: Boolean = musicEnabled,
        musicVol: Int = musicVolume,
        mediaOn: Boolean = mediaEnabled,
        mediaVol: Int = mediaVolume,
    ) {
        musicEnabled = musicOn
        musicVolume = musicVol.coerceIn(0, 100)
        mediaEnabled = mediaOn
        mediaVolume = mediaVol.coerceIn(0, 100)
        musicBackend.setVolume(musicVolume)
        mediaBackend.setVolume(mediaVolume)
        _state.value = _state.value.copy(musicVolume = musicVolume)
        reconcile()
    }

    fun setVolume(volume: Int) {
        musicVolume = volume.coerceIn(0, 100)
        mediaVolume = musicVolume
        musicBackend.setVolume(musicVolume)
        mediaBackend.setVolume(mediaVolume)
        _state.value = _state.value.copy(musicVolume = musicVolume)
    }

    fun setMuted(muted: Boolean) {
        musicMuted = muted
        musicBackend.setMuted(muted)
        mediaBackend.setMuted(muted)
        _state.value = _state.value.copy(musicMuted = muted)
    }

    /**
     * Applies 7-channel [AudioMixerState] gains and mute flags to parcel music and
     * parcel audio media in one unified update.
     */
    fun applyMixerState(mixer: AudioMixerState) {
        val masterOn = !mixer.masterMuted
        val effectiveMusicVol = (mixer.effectiveGain(AudioChannel.MUSIC) * 100f).toInt().coerceIn(0, 100)
        val effectiveMediaVol = (mixer.effectiveGain(AudioChannel.MEDIA) * 100f).toInt().coerceIn(0, 100)
        musicVolume = mixer.musicVolume.coerceIn(0, 100)
        mediaVolume = mixer.mediaVolume.coerceIn(0, 100)
        musicMuted = mixer.isEffectivelyMuted(AudioChannel.MUSIC)
        musicEnabled = masterOn && !mixer.musicMuted
        mediaEnabled = masterOn && !mixer.mediaMuted
        musicBackend.setVolume(effectiveMusicVol)
        musicBackend.setMuted(musicMuted)
        mediaBackend.setVolume(effectiveMediaVol)
        mediaBackend.setMuted(mixer.isEffectivelyMuted(AudioChannel.MEDIA))
        _state.value = _state.value.copy(
            musicVolume = musicVolume,
            musicMuted = musicMuted,
        )
        reconcile()
    }

    /** Projects current coordinator state into [ParcelMusicSnapshot] for toolbar and parcel UI. */
    fun toMusicSnapshot(): ParcelMusicSnapshot {
        val st = _state.value
        val mappedState = when (st.music) {
            StreamStatus.IDLE -> ParcelMusicState.STOPPED
            StreamStatus.PREPARING -> ParcelMusicState.CONNECTING
            StreamStatus.PLAYING -> ParcelMusicState.PLAYING
            StreamStatus.PAUSED -> ParcelMusicState.PAUSED
            StreamStatus.ERROR -> ParcelMusicState.ERROR
        }
        return ParcelMusicSnapshot(
            state = mappedState,
            url = st.activeMusicUrl.orEmpty(),
            streamTitle = st.musicMeta.nowPlaying ?: st.musicMeta.title.orEmpty(),
            stationName = st.musicMeta.station.orEmpty(),
            errorMessage = if (st.music == StreamStatus.ERROR) st.musicMessage.orEmpty() else "",
        )
    }

    fun setCustomMusicUrl(url: String) {
        customMusicUrl = url.trim()
        userPaused = false
        stoppedMusicUrl = null
        reconcile()
    }

    fun playMusic() {
        userPaused = false
        stoppedMusicUrl = null
        if (_state.value.music == StreamStatus.PAUSED && activeMusicTarget != null) {
            musicBackend.setPaused(false)
            _state.value = _state.value.copy(music = StreamStatus.PLAYING, musicMessage = null)
        } else {
            reconcile(forceReconnectMusic = true)
        }
    }

    fun pauseMusic() {
        if (_state.value.music == StreamStatus.PLAYING || _state.value.music == StreamStatus.PREPARING) {
            userPaused = true
            musicBackend.setPaused(true)
            _state.value = _state.value.copy(music = StreamStatus.PAUSED, musicMessage = "Paused")
        }
    }

    fun stopMusic() {
        userPaused = false
        stoppedMusicUrl = effectiveMusicUrl()
        musicJob?.cancel()
        musicJob = null
        activeMusicTarget = null
        musicBackend.stop()
        _state.value = _state.value.copy(
            music = StreamStatus.IDLE,
            musicMessage = "Stopped by resident",
            musicMeta = StreamMeta(),
        )
    }

    fun reconnectMusic() {
        userPaused = false
        stoppedMusicUrl = null
        reconcile(forceReconnectMusic = true)
    }

    /** One-click toggle for parcel audio media playback using [ParcelMediaOverrideLogic]. */
    fun toggleMediaPlayback() {
        mediaOverride = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = _state.value.isMediaPlaying,
            simulatorState = simulatorMediaState,
        )
        reconcile()
    }

    fun setMediaOverride(override: MediaUserOverride) {
        mediaOverride = override
        reconcile()
    }

    private fun effectiveMusicUrl(): String? = customMusicUrl.ifBlank { null } ?: parcelMusicUrl

    private fun reconcile(forceReconnectMusic: Boolean = false) {
        val effMusic = effectiveMusicUrl()
        if (stoppedMusicUrl != null && stoppedMusicUrl != effMusic) {
            stoppedMusicUrl = null
        }
        val allowMusicHere = if (customMusicUrl.isNotBlank()) true else connected
        val wantMusic = allowMusicHere && musicEnabled && !effMusic.isNullOrBlank() && stoppedMusicUrl != effMusic

        val audioMedia = parcelMedia?.takeIf { it.isAudioOnly && it.url.isNotBlank() }
        val curMediaUrl = audioMedia?.url
        mediaOverride = ParcelMediaOverrideLogic.reconcileOverride(
            currentOverride = mediaOverride,
            previousMediaUrl = lastMediaUrl,
            currentMediaUrl = curMediaUrl,
            simulatorState = simulatorMediaState,
        )
        lastMediaUrl = curMediaUrl
        val wantMedia = ParcelMediaOverrideLogic.shouldPlayMedia(
            connected = connected,
            mediaOn = mediaEnabled,
            hasAudioMedia = audioMedia != null,
            simulatorState = simulatorMediaState,
            override = mediaOverride,
        )

        _state.value = _state.value.copy(
            musicUrl = parcelMusicUrl,
            customMusicUrl = customMusicUrl,
            activeMusicUrl = effMusic,
            media = parcelMedia,
            mediaOverride = mediaOverride,
            mediaWanted = wantMedia,
            runtimeAvailable = musicBackend.isAvailable,
            runtimeNotice = musicBackend.unavailableMessage,
        )

        if (!wantMusic) {
            if (activeMusicTarget != null || musicJob != null) {
                musicJob?.cancel()
                musicJob = null
                activeMusicTarget = null
                musicBackend.stop()
                if (_state.value.music != StreamStatus.IDLE) {
                    _state.value = _state.value.copy(music = StreamStatus.IDLE, musicMeta = StreamMeta())
                }
            }
        } else if (!userPaused && (forceReconnectMusic || effMusic != activeMusicTarget)) {
            startMusicStream(effMusic)
        }

        if (!wantMedia) {
            if (activeMediaTarget != null || mediaJob != null) {
                mediaJob?.cancel()
                mediaJob = null
                activeMediaTarget = null
                mediaBackend.stop()
                _state.value = _state.value.copy(mediaStatus = StreamStatus.IDLE, mediaMeta = StreamMeta())
            }
        } else if (curMediaUrl != activeMediaTarget) {
            startMediaStream(curMediaUrl!!, simulatorMediaLoop || audioMedia.loop)
        }
    }

    private fun startMusicStream(rawUrl: String) {
        musicJob?.cancel()
        activeMusicTarget = rawUrl
        if (!musicBackend.isAvailable) {
            _state.value = _state.value.copy(
                music = StreamStatus.ERROR,
                musicMessage = musicBackend.unavailableMessage ?: "libvlc runtime unavailable",
            )
            return
        }
        _state.value = _state.value.copy(
            music = StreamStatus.PREPARING,
            musicMessage = "Connecting to stream…",
            musicMeta = StreamMeta(),
        )
        musicJob = scope.launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive && activeMusicTarget == rawUrl) {
                try {
                    val unpacked = PlaylistUnpacker.resolvePlayableUrl(rawUrl)
                    val icyMeta = IcyMetadataParser.probeIcyMetadata(unpacked.url)
                    val initialMeta = if (unpacked.title != null && icyMeta.station == null) {
                        icyMeta.copy(station = unpacked.title)
                    } else {
                        icyMeta
                    }
                    val ok = musicBackend.play(unpacked.url, musicVolume, musicMuted, loop = false)
                    if (!ok) {
                        throw java.io.IOException("libvlc failed to start playback")
                    }
                    attempt = 0
                    _state.value = _state.value.copy(
                        music = StreamStatus.PLAYING,
                        musicMessage = null,
                        musicMeta = initialMeta,
                    )
                    // Poll live ICY / libvlc metadata and watch for unexpected stream drop.
                    while (isActive && activeMusicTarget == rawUrl) {
                        delay(3_000)
                        if (userPaused) continue
                        val liveMeta = IcyMetadataParser.merge(_state.value.musicMeta, musicBackend.currentMeta())
                        if (liveMeta != _state.value.musicMeta) {
                            _state.value = _state.value.copy(musicMeta = liveMeta)
                        }
                        if (musicBackend.isStreamEndedOrError()) {
                            break
                        }
                    }
                    if (!isActive || activeMusicTarget != rawUrl) break
                    attempt++
                    val backoffMs = (2_000L shl minOf(attempt, 4)).coerceAtMost(30_000L)
                    _state.value = _state.value.copy(
                        music = StreamStatus.PREPARING,
                        musicMessage = "Stream dropped — reconnecting in ${backoffMs / 1000}s…",
                    )
                    delay(backoffMs)
                } catch (blocked: BlockedMediaTargetException) {
                    _state.value = _state.value.copy(
                        music = StreamStatus.ERROR,
                        musicMessage = blocked.message ?: "Blocked private/loopback media URL",
                    )
                    break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    attempt++
                    val backoffMs = (2_000L shl minOf(attempt, 4)).coerceAtMost(30_000L)
                    _state.value = _state.value.copy(
                        music = StreamStatus.ERROR,
                        musicMessage = "Stream error (${e.message ?: "unreachable"}) — retrying in ${backoffMs / 1000}s",
                    )
                    delay(backoffMs)
                }
            }
        }
    }

    private fun startMediaStream(rawUrl: String, loop: Boolean) {
        mediaJob?.cancel()
        activeMediaTarget = rawUrl
        if (!mediaBackend.isAvailable) {
            _state.value = _state.value.copy(
                mediaStatus = StreamStatus.ERROR,
                mediaMessage = mediaBackend.unavailableMessage ?: "libvlc runtime unavailable",
            )
            return
        }
        _state.value = _state.value.copy(
            mediaStatus = StreamStatus.PREPARING,
            mediaMessage = "Loading parcel audio media…",
            mediaMeta = StreamMeta(),
        )
        mediaJob = scope.launch(Dispatchers.IO) {
            try {
                val unpacked = PlaylistUnpacker.resolvePlayableUrl(rawUrl)
                val icyMeta = IcyMetadataParser.probeIcyMetadata(unpacked.url)
                val ok = mediaBackend.play(unpacked.url, mediaVolume, musicMuted, loop = loop)
                if (!ok) {
                    _state.value = _state.value.copy(
                        mediaStatus = StreamStatus.ERROR,
                        mediaMessage = "libvlc failed to start parcel media playback",
                    )
                    return@launch
                }
                _state.value = _state.value.copy(
                    mediaStatus = StreamStatus.PLAYING,
                    mediaMessage = null,
                    mediaMeta = icyMeta,
                )
            } catch (blocked: BlockedMediaTargetException) {
                _state.value = _state.value.copy(
                    mediaStatus = StreamStatus.ERROR,
                    mediaMessage = blocked.message ?: "Blocked private/loopback media URL",
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    mediaStatus = StreamStatus.ERROR,
                    mediaMessage = "Parcel media error: ${e.message ?: "unreachable"}",
                )
            }
        }
    }

    fun release() {
        musicJob?.cancel()
        mediaJob?.cancel()
        musicBackend.release()
        mediaBackend.release()
    }
}
