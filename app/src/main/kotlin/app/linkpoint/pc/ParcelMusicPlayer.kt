package app.linkpoint.pc

import com.sedmelluq.discord.lavaplayer.natives.mp3.Mp3DecoderLibrary
import org.lwjgl.stb.STBVorbis
import org.lwjgl.stb.STBVorbisComment
import org.lwjgl.stb.STBVorbisInfo
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Validates stream and parcel media URLs before opening any socket or
 * launching an external browser. Blocks non-HTTP schemes (`file:`,
 * `javascript:`, `ftp:`, `data:`, etc.) and malformed or control-char URLs.
 */
object StreamUrlValidator {
    private val ALLOWED_SCHEMES = setOf("http", "https")

    fun validate(rawUrl: String?): Result<URI> {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Stream URL is empty"))
        }
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) {
            return Result.failure(IllegalArgumentException("Stream URL contains control characters"))
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Malformed stream URL: ${e.message ?: trimmed}", e))
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme !in ALLOWED_SCHEMES) {
            return Result.failure(
                IllegalArgumentException("Unsupported URL scheme '${scheme ?: "none"}' (only http/https allowed)"),
            )
        }
        if (uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Stream URL is missing a host"))
        }
        return Result.success(uri)
    }

    fun isValid(rawUrl: String?): Boolean = validate(rawUrl).isSuccess
}

// IcyMetadataParser is unified in ParcelMediaHttpGuard.kt.

/**
 * Demultiplexes inline ICY metadata blocks out of an audio byte stream every
 * [metaInterval] bytes so decoders receive pure MP3/Ogg audio frames while
 * [onMetadata] receives parsed `StreamTitle` updates.
 */
class IcyDemuxInputStream(
    input: InputStream,
    private val metaInterval: Int,
    private val onMetadata: (String) -> Unit,
) : FilterInputStream(input) {

    private var bytesUntilMeta = metaInterval

    override fun read(): Int {
        if (metaInterval <= 0) return `in`.read()
        if (bytesUntilMeta == 0) {
            if (!readMetadataBlock()) return -1
            bytesUntilMeta = metaInterval
        }
        val b = `in`.read()
        if (b >= 0) bytesUntilMeta--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        if (metaInterval <= 0) return `in`.read(b, off, len)
        if (bytesUntilMeta == 0) {
            if (!readMetadataBlock()) return -1
            bytesUntilMeta = metaInterval
        }
        val toRead = min(len, bytesUntilMeta)
        val n = `in`.read(b, off, toRead)
        if (n > 0) bytesUntilMeta -= n
        return n
    }

    private fun readMetadataBlock(): Boolean {
        val lenByte = `in`.read()
        if (lenByte < 0) return false
        val metaLen = lenByte * 16
        if (metaLen == 0) return true
        val buf = ByteArray(metaLen)
        var offset = 0
        while (offset < metaLen) {
            val n = `in`.read(buf, offset, metaLen - offset)
            if (n < 0) return false
            offset += n
        }
        val raw = String(buf, StandardCharsets.UTF_8)
        IcyMetadataParser.parseStreamTitle(raw)?.let(onMetadata)
        return true
    }
}

enum class ParcelMusicState {
    STOPPED,
    CONNECTING,
    BUFFERING,
    PLAYING,
    PAUSED,
    RECONNECTING,
    ERROR,
    ;

    val isActive: Boolean
        get() = this == PLAYING || this == CONNECTING || this == BUFFERING || this == RECONNECTING
}

data class ParcelMusicSnapshot(
    val state: ParcelMusicState = ParcelMusicState.STOPPED,
    val url: String = "",
    val streamTitle: String = "",
    val stationName: String = "",
    val errorMessage: String = "",
    val retryAttempt: Int = 0,
) {
    /** Display title for the top bar and parcel panel (track title, then station name). */
    val displayTitle: String
        get() = streamTitle.ifBlank { stationName }
}

/** An opened audio stream returned by [StreamOpener], injectable for `--selftest`. */
data class OpenedAudioStream(
    val stream: InputStream,
    val contentType: String = "",
    val icyMetaInt: Int = 0,
    val stationName: String = "",
    val closeable: Closeable = stream,
)

fun interface StreamOpener {
    fun open(uri: URI): OpenedAudioStream
}

/** Parsed MPEG audio frame header (sample rate and channel count). */
internal data class MpegFrameInfo(val sampleRate: Int, val channels: Int)

/**
 * Lightweight MPEG-1/2/2.5 audio frame header parser for native `libmpg123`
 * streaming sample rate and channel count detection.
 */
internal object MpegHeaderParser {
    private val MPEG1_RATES = intArrayOf(44100, 48000, 32000)
    private val MPEG2_RATES = intArrayOf(22050, 24000, 16000)
    private val MPEG25_RATES = intArrayOf(11025, 12000, 8000)

    fun findFirstFrame(data: ByteArray, offset: Int, length: Int): MpegFrameInfo? {
        val end = offset + length - 4
        var i = offset
        while (i <= end) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = data[i + 1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                val version = (b1 shr 3) and 0x03
                val layer = (b1 shr 1) and 0x03
                val b2 = data[i + 2].toInt() and 0xFF
                val bitrateIdx = (b2 shr 4) and 0x0F
                val sampleRateIdx = (b2 shr 2) and 0x03
                if (version != 1 && layer != 0 && bitrateIdx != 15 && sampleRateIdx != 3) {
                    val sampleRate = when (version) {
                        3 -> MPEG1_RATES[sampleRateIdx]
                        2 -> MPEG2_RATES[sampleRateIdx]
                        0 -> MPEG25_RATES[sampleRateIdx]
                        else -> 0
                    }
                    if (sampleRate > 0) {
                        val b3 = data[i + 3].toInt() and 0xFF
                        val channelMode = (b3 shr 6) and 0x03
                        val channels = if (channelMode == 3) 1 else 2
                        return MpegFrameInfo(sampleRate = sampleRate, channels = channels)
                    }
                }
            }
            i++
        }
        return null
    }
}

/**
 * Native parcel music stream player supporting HTTP, HTTPS, Icecast, and
 * Shoutcast MP3 (`libmpg123` via `lavaplayer-natives`) and Ogg Vorbis
 * (`stb_vorbis` push-mode via LWJGL) streams through [PcmStreamSinkFactory]
 * (backed by [OpenAlSoundBackend] with pre-allocated reusable buffers and
 * native OpenAL `AL_GAIN`).
 *
 * All network I/O, native decoding, and OpenAL buffer queueing run on a
 * daemon worker thread — control methods never block the Swing EDT.
 */
class ParcelMusicPlayer(
    private val sinkFactory: PcmStreamSinkFactory,
    private val streamOpener: StreamOpener = HttpStreamOpener(),
    private val sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
    private val onUnsupportedFormat: ((url: String, reason: String) -> Unit)? = null,
) {
    constructor(
        soundBackend: OpenAlSoundBackend,
        streamOpener: StreamOpener = HttpStreamOpener(),
        sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
        onUnsupportedFormat: ((url: String, reason: String) -> Unit)? = null,
    ) : this(
        sinkFactory = PcmStreamSinkFactory { initialGain -> soundBackend.openStream(initialGain) },
        streamOpener = streamOpener,
        sleepFn = sleepFn,
        onUnsupportedFormat = onUnsupportedFormat,
    )

    @Volatile private var gain: Float = 0.8f
    @Volatile private var enabled: Boolean = true
    @Volatile private var userPaused: Boolean = false
    @Volatile private var currentUrl: String = ""
    @Volatile private var snapshot: ParcelMusicSnapshot = ParcelMusicSnapshot()
    @Volatile private var shutdownFlag: Boolean = false

    private val generation = AtomicLong(0L)
    private val activeWorkers = AtomicInteger(0)
    private val lock = Any()
    private var activeThread: Thread? = null
    private var activeCloseable: Closeable? = null
    private var activeSink: PcmStreamSink? = null

    var onStateChanged: (ParcelMusicSnapshot) -> Unit = {}

    val currentSnapshot: ParcelMusicSnapshot get() = snapshot
    val activeWorkerCount: Int get() = activeWorkers.get()

    /** Updates linear music gain (`0f..1f`), applied live via native OpenAL `AL_GAIN`. */
    fun setGain(newGain: Float) {
        val clamped = newGain.coerceIn(0f, 1f)
        gain = clamped
        val sink = synchronized(lock) { activeSink }
        sink?.setGain(if (enabled) clamped else 0f)
    }

    /**
     * Enables or disables music playback (driven by mixer Master/Music mute).
     * Disabling stops any active stream immediately; enabling resumes the
     * current parcel URL if one is set and not explicitly paused.
     */
    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
        if (!isEnabled) {
            stopInternal(ParcelMusicState.STOPPED, keepUrl = true)
        } else if (!userPaused && currentUrl.isNotBlank() && snapshot.state == ParcelMusicState.STOPPED) {
            startStream(currentUrl)
        }
    }

    /** Starts or resumes playback of [url] (or the current parcel URL if null). */
    fun play(url: String? = null) {
        if (shutdownFlag) return
        val target = (url ?: currentUrl).trim()
        currentUrl = target
        userPaused = false
        if (target.isEmpty()) {
            stopInternal(ParcelMusicState.STOPPED, keepUrl = false)
            return
        }
        val validated = StreamUrlValidator.validate(target)
        if (validated.isFailure) {
            stopInternal(
                ParcelMusicState.ERROR,
                keepUrl = true,
                error = validated.exceptionOrNull()?.message ?: "Invalid stream URL",
            )
            return
        }
        if (!enabled) {
            updateSnapshot(
                ParcelMusicSnapshot(
                    state = ParcelMusicState.STOPPED,
                    url = target,
                ),
            )
            return
        }
        startStream(target)
    }

    /** Pauses active playback without forgetting the current parcel URL. */
    fun pause() {
        userPaused = true
        stopInternal(ParcelMusicState.PAUSED, keepUrl = true)
    }

    /** Stops active playback and clears error/title state while retaining the parcel URL. */
    fun stop() {
        stopInternal(ParcelMusicState.STOPPED, keepUrl = true)
    }

    /**
     * Called when `session.parcel.value` changes on region entry or parcel crossing.
     * Identical URLs are ignored so parcel metadata refreshes do not stutter audio.
     */
    fun onParcelChanged(newMusicUrl: String?) {
        if (shutdownFlag) return
        val normalized = newMusicUrl?.trim().orEmpty()
        if (normalized == currentUrl) return
        currentUrl = normalized
        if (normalized.isEmpty()) {
            stopInternal(ParcelMusicState.STOPPED, keepUrl = false)
            return
        }
        val validated = StreamUrlValidator.validate(normalized)
        if (validated.isFailure) {
            stopInternal(
                ParcelMusicState.ERROR,
                keepUrl = true,
                error = validated.exceptionOrNull()?.message ?: "Blocked stream URL",
            )
            return
        }
        if (enabled && !userPaused) {
            startStream(normalized)
        } else {
            stopInternal(
                if (userPaused) ParcelMusicState.PAUSED else ParcelMusicState.STOPPED,
                keepUrl = true,
            )
        }
    }

    /** Stops any active stream permanently and closes open sockets/sinks. */
    fun shutdown() {
        shutdownFlag = true
        stopInternal(ParcelMusicState.STOPPED, keepUrl = false)
    }

    private fun startStream(url: String) {
        val gen = generation.incrementAndGet()
        closeActiveHandles()
        updateSnapshot(
            ParcelMusicSnapshot(
                state = ParcelMusicState.CONNECTING,
                url = url,
            ),
        )
        val worker = Thread({ runStreamLoop(gen, url) }, "linkpoint-parcel-music-$gen").apply {
            isDaemon = true
        }
        synchronized(lock) {
            if (gen == generation.get()) {
                activeThread = worker
            }
        }
        activeWorkers.incrementAndGet()
        try {
            worker.start()
        } catch (t: Throwable) {
            activeWorkers.decrementAndGet()
            throw t
        }
    }

    private fun stopInternal(
        targetState: ParcelMusicState,
        keepUrl: Boolean,
        error: String = "",
    ) {
        generation.incrementAndGet()
        if (!keepUrl) currentUrl = ""
        closeActiveHandles()
        updateSnapshot(
            ParcelMusicSnapshot(
                state = targetState,
                url = if (keepUrl) currentUrl else "",
                errorMessage = error,
            ),
        )
    }

    private fun closeActiveHandles() {
        val threadToInterrupt: Thread?
        val closeable: Closeable?
        val sink: PcmStreamSink?
        synchronized(lock) {
            threadToInterrupt = activeThread
            closeable = activeCloseable
            sink = activeSink
            activeThread = null
            activeCloseable = null
            activeSink = null
        }
        runCatching { sink?.stop() }
        runCatching { sink?.close() }
        runCatching { closeable?.close() }
        runCatching { threadToInterrupt?.interrupt() }
    }

    private fun isCurrent(gen: Long): Boolean = !shutdownFlag && generation.get() == gen

    private fun updateSnapshot(next: ParcelMusicSnapshot) {
        snapshot = next
        runCatching { onStateChanged(next) }
    }

    private fun openSinkForStream(gen: Long, url: String, station: String): PcmStreamSink? {
        val initialGain = if (enabled) gain else 0f
        val openedSink = sinkFactory.openStream(initialGain)
            ?: throw IOException("OpenAL Soft streaming output unavailable")
        synchronized(lock) {
            if (!isCurrent(gen)) {
                runCatching { openedSink.close() }
                return null
            }
            activeSink = openedSink
        }
        updateSnapshot(
            snapshot.copy(
                state = ParcelMusicState.PLAYING,
                url = url,
                stationName = station,
                errorMessage = "",
                retryAttempt = 0,
            ),
        )
        return openedSink
    }

    private fun runStreamLoop(gen: Long, url: String) {
        try {
            val uri = StreamUrlValidator.validate(url).getOrElse { e ->
                if (isCurrent(gen)) {
                    updateSnapshot(
                        ParcelMusicSnapshot(
                            state = ParcelMusicState.ERROR,
                            url = url,
                            errorMessage = e.message ?: "Invalid stream URL",
                        ),
                    )
                }
                return
            }

            var attempt = 0
            while (isCurrent(gen)) {
                var opened: OpenedAudioStream? = null
                try {
                    if (attempt == 0) {
                        updateSnapshot(ParcelMusicSnapshot(state = ParcelMusicState.CONNECTING, url = url))
                    } else {
                        updateSnapshot(
                            ParcelMusicSnapshot(
                                state = ParcelMusicState.RECONNECTING,
                                url = url,
                                retryAttempt = attempt,
                            ),
                        )
                    }
                    opened = streamOpener.open(uri)
                    if (!isCurrent(gen)) {
                        runCatching { opened.closeable.close() }
                        return
                    }
                    synchronized(lock) {
                        if (isCurrent(gen)) activeCloseable = opened.closeable
                    }

                    val ct = opened.contentType.lowercase()
                    val pathLower = uri.path.orEmpty().lowercase()
                    if (isUnsupportedNativeCodec(ct, pathLower)) {
                        throw UnsupportedStreamFormatException("Unsupported native audio codec ($ct)")
                    }

                    val station = opened.stationName
                    updateSnapshot(
                        ParcelMusicSnapshot(
                            state = ParcelMusicState.BUFFERING,
                            url = url,
                            stationName = station,
                        ),
                    )

                    val demuxed: InputStream = if (opened.icyMetaInt > 0) {
                        IcyDemuxInputStream(opened.stream, opened.icyMetaInt) { title ->
                            if (isCurrent(gen)) {
                                updateSnapshot(
                                    snapshot.copy(
                                        streamTitle = title,
                                        stationName = station,
                                    ),
                                )
                            }
                        }
                    } else {
                        opened.stream
                    }

                    val pushback = PushbackInputStream(BufferedInputStream(demuxed, 16_384), 16)
                    val isOgg = detectOggFormat(ct, pathLower, pushback)

                    attempt = 0 // Reset backoff once connected and streaming.
                    if (isOgg) {
                        decodeOggStream(gen, url, station, pushback)
                    } else {
                        decodeMp3Stream(gen, url, station, pushback)
                    }
                    // Clean EOF (e.g., finite clip or server closed cleanly).
                    if (isCurrent(gen)) {
                        updateSnapshot(
                            ParcelMusicSnapshot(
                                state = ParcelMusicState.STOPPED,
                                url = url,
                                stationName = station,
                            ),
                        )
                    }
                    return
                } catch (e: UnsupportedStreamFormatException) {
                    if (isCurrent(gen)) {
                        val reason = e.message ?: "Unsupported stream format"
                        val fallbackHandler = onUnsupportedFormat
                        if (fallbackHandler != null) {
                            fallbackHandler(url, reason)
                        } else {
                            updateSnapshot(
                                ParcelMusicSnapshot(
                                    state = ParcelMusicState.ERROR,
                                    url = url,
                                    errorMessage = reason,
                                ),
                            )
                        }
                    }
                    return
                } catch (e: Exception) {
                    if (!isCurrent(gen)) return
                    AppLog.error("parcel music: stream error on $url (attempt ${attempt + 1})", e)
                    attempt++
                    if (attempt > MAX_RECONNECT_ATTEMPTS) {
                        updateSnapshot(
                            ParcelMusicSnapshot(
                                state = ParcelMusicState.ERROR,
                                url = url,
                                errorMessage = e.message ?: e.javaClass.simpleName,
                                retryAttempt = attempt,
                            ),
                        )
                        return
                    }
                    val delayMs = reconnectDelayMs(attempt)
                    updateSnapshot(
                        ParcelMusicSnapshot(
                            state = ParcelMusicState.RECONNECTING,
                            url = url,
                            errorMessage = e.message ?: "Reconnecting…",
                            retryAttempt = attempt,
                        ),
                    )
                    try {
                        sleepFn(delayMs)
                    } catch (_: InterruptedException) {
                        return
                    }
                } finally {
                    val sinkToClose: PcmStreamSink?
                    synchronized(lock) {
                        sinkToClose = activeSink
                        if (activeCloseable === opened?.closeable) activeCloseable = null
                        activeSink = null
                    }
                    runCatching { sinkToClose?.stop() }
                    runCatching { sinkToClose?.close() }
                    runCatching { opened?.closeable?.close() }
                }
            }
        } finally {
            activeWorkers.decrementAndGet()
        }
    }

    private fun isUnsupportedNativeCodec(contentType: String, pathLower: String): Boolean =
        contentType.contains("aac") ||
            contentType.contains("aacp") ||
            contentType.contains("opus") ||
            contentType.contains("flac") ||
            contentType.contains("vnd.apple.mpegurl") ||
            pathLower.endsWith(".aac") ||
            pathLower.endsWith(".m4a") ||
            pathLower.endsWith(".opus") ||
            pathLower.endsWith(".m3u8")

    private fun detectOggFormat(contentType: String, path: String, stream: PushbackInputStream): Boolean {
        if (contentType.contains("ogg") || contentType.contains("vorbis")) return true
        if (contentType.contains("mpeg") || contentType.contains("mp3")) return false
        val header = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = stream.read(header, read, 4 - read)
            if (n < 0) break
            read += n
        }
        if (read > 0) stream.unread(header, 0, read)
        if (read == 4 &&
            header[0] == 'O'.code.toByte() &&
            header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() &&
            header[3] == 'S'.code.toByte()
        ) {
            return true
        }
        return path.endsWith(".ogg") || path.endsWith(".oga")
    }

    /**
     * Native MP3 streaming decoder backed by `libmpg123` (`lavaplayer-natives`).
     * Reuses pre-allocated direct buffers for zero per-frame JVM heap allocations.
     */
    private fun decodeMp3Stream(
        gen: Long,
        url: String,
        station: String,
        stream: InputStream,
    ) {
        val lib = Mp3DecoderLibrary.getInstance()
        val handle = lib.create()
        if (handle == 0L) throw IOException("Native libmpg123 decoder failed to initialize")

        val readBuf = ByteArray(4096)
        val directIn: ByteBuffer = ByteBuffer.allocateDirect(4096)
        val directOut: ShortBuffer = ByteBuffer.allocateDirect(16_384 * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        val stereoOut: ShortBuffer = ByteBuffer.allocateDirect(16_384 * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()

        var sink: PcmStreamSink? = null
        var sampleRate = 44_100
        var channels = 2
        var formatDetected = false
        try {
            while (isCurrent(gen)) {
                val n = stream.read(readBuf, 0, readBuf.size)
                if (n < 0) break
                if (n == 0) continue

                if (!formatDetected) {
                    MpegHeaderParser.findFirstFrame(readBuf, 0, n)?.let { info ->
                        sampleRate = info.sampleRate
                        channels = info.channels
                        formatDetected = true
                    }
                }

                directIn.clear()
                directIn.put(readBuf, 0, n)
                directIn.flip()

                var inputLen = n
                // lavaplayer's mp3.c returns `done` only when `mpg123_decode` returns `MPG123_OK`
                // (i.e. when the requested output byte count is completely filled). Requesting
                // 576 samples per call (1152 B mono / 2304 B stereo) evenly divides both MPEG-1
                // (1152 samples/frame) and MPEG-2/2.5 (576 samples/frame) with zero dropped PCM.
                val outChunkBytes = if (channels == 1) 1152 else 2304
                while (isCurrent(gen)) {
                    directOut.clear()
                    val result = lib.decode(
                        handle,
                        directIn,
                        inputLen,
                        directOut,
                        outChunkBytes,
                    )
                    inputLen = 0
                    if (result == Mp3DecoderLibrary.ERROR_NEW_FORMAT) {
                        continue
                    }
                    if (result == Mp3DecoderLibrary.ERROR_NEED_MORE || result == 0) {
                        break
                    }
                    if (result < 0) {
                        throw IOException("Native MP3 decode error (code=$result)")
                    }
                    val shortsDecoded = result / 2
                    if (shortsDecoded <= 0) break

                    if (sink == null) {
                        sink = openSinkForStream(gen, url, station) ?: return
                    }

                    if (channels == 1) {
                        stereoOut.clear()
                        var i = 0
                        while (i < shortsDecoded && stereoOut.remaining() >= 2) {
                            val s = directOut.get(i)
                            stereoOut.put(s)
                            stereoOut.put(s)
                            i++
                        }
                        stereoOut.flip()
                        sink.enqueueStereoPcm(stereoOut, sampleRate)
                    } else {
                        directOut.position(0)
                        directOut.limit(shortsDecoded)
                        sink.enqueueStereoPcm(directOut, sampleRate)
                    }
                }
            }
            sink?.drain()
        } finally {
            runCatching { lib.destroy(handle) }
        }
    }

    /**
     * Native Ogg Vorbis push-mode streaming decoder backed by LWJGL `stb_vorbis`.
     * Reuses a single native input `ByteBuffer` and output `ShortBuffer` per stream
     * (zero per-chunk `ShortArray` allocations, zero Kotlin gain math).
     */
    private fun decodeOggStream(
        gen: Long,
        url: String,
        station: String,
        stream: InputStream,
    ) {
        val readTmp = ByteArray(4096)
        var inBuf = MemoryUtil.memAlloc(65_536)
        var pcmBuf = MemoryUtil.memAllocShort(8_192)
        var vorbisHandle = 0L
        var sink: PcmStreamSink? = null

        fun readMoreIntoBuffer(): Boolean {
            if (inBuf.remaining() < readTmp.size) {
                val newCap = min(inBuf.capacity() * 2, 1_048_576)
                if (newCap <= inBuf.capacity()) return false
                val grown = MemoryUtil.memAlloc(newCap)
                inBuf.flip()
                grown.put(inBuf)
                MemoryUtil.memFree(inBuf)
                inBuf = grown
            }
            val toRead = min(readTmp.size, inBuf.remaining())
            val n = stream.read(readTmp, 0, toRead)
            if (n <= 0) return false
            inBuf.put(readTmp, 0, n)
            return true
        }

        try {
            // Phase 1: push bytes until stb_vorbis parses the Ogg Vorbis headers.
            MemoryStack.stackPush().use { stack ->
                val consumed = stack.mallocInt(1)
                val error = stack.mallocInt(1)
                while (isCurrent(gen) && vorbisHandle == 0L) {
                    if (!readMoreIntoBuffer()) {
                        if (inBuf.position() == 0) return
                    }
                    inBuf.flip()
                    val h = STBVorbis.stb_vorbis_open_pushdata(inBuf, consumed, error, null)
                    if (h != 0L) {
                        vorbisHandle = h
                        inBuf.position(inBuf.position() + consumed.get(0))
                        inBuf.compact()
                        break
                    }
                    val err = error.get(0)
                    inBuf.compact()
                    if (err != STBVorbis.VORBIS_need_more_data) {
                        throw IOException("Not a valid Ogg Vorbis stream (stb_vorbis error=$err)")
                    }
                }
            }
            if (vorbisHandle == 0L || !isCurrent(gen)) return

            var sampleRate: Int
            MemoryStack.stackPush().use { stack ->
                val info = STBVorbisInfo.malloc(stack)
                STBVorbis.stb_vorbis_get_info(vorbisHandle, info)
                sampleRate = info.sample_rate().takeIf { it > 0 } ?: 44_100

                val comment = STBVorbisComment.malloc(stack)
                STBVorbis.stb_vorbis_get_comment(vorbisHandle, comment)
                extractStbVorbisTitle(comment)?.let { vorbisTitle ->
                    if (isCurrent(gen)) {
                        updateSnapshot(snapshot.copy(streamTitle = vorbisTitle, stationName = station))
                    }
                }
            }

            sink = openSinkForStream(gen, url, station) ?: return

            // Phase 2: stream decoded audio frames directly into pre-allocated native ShortBuffer.
            MemoryStack.stackPush().use { stack ->
                val channelsOut = stack.mallocInt(1)
                val outputPtr = stack.mallocPointer(1)
                val samplesOut = stack.mallocInt(1)

                while (isCurrent(gen)) {
                    inBuf.flip()
                    if (inBuf.hasRemaining()) {
                        val used = STBVorbis.stb_vorbis_decode_frame_pushdata(
                            vorbisHandle,
                            inBuf,
                            channelsOut,
                            outputPtr,
                            samplesOut,
                        )
                        val samples = samplesOut.get(0)
                        if (used > 0) {
                            inBuf.position(inBuf.position() + used)
                            inBuf.compact()
                            if (samples > 0) {
                                val chCount = channelsOut.get(0).coerceAtLeast(1)
                                val neededShorts = samples * 2
                                if (pcmBuf.capacity() < neededShorts) {
                                    MemoryUtil.memFree(pcmBuf)
                                    pcmBuf = MemoryUtil.memAllocShort(neededShorts)
                                }
                                val ptrs = MemoryUtil.memPointerBuffer(outputPtr.get(0), chCount)
                                val left = MemoryUtil.memFloatBuffer(ptrs.get(0), samples)
                                val right = if (chCount > 1) MemoryUtil.memFloatBuffer(ptrs.get(1), samples) else left
                                pcmBuf.clear()
                                var i = 0
                                while (i < samples) {
                                    pcmBuf.put(i * 2, floatToShort(left.get(i)))
                                    pcmBuf.put(i * 2 + 1, floatToShort(right.get(i)))
                                    i++
                                }
                                pcmBuf.position(0)
                                pcmBuf.limit(neededShorts)
                                sink.enqueueStereoPcm(pcmBuf, sampleRate)
                            }
                            continue
                        }
                    }
                    inBuf.compact()
                    if (!readMoreIntoBuffer()) {
                        break
                    }
                }
            }
            sink.drain()
        } finally {
            if (vorbisHandle != 0L) runCatching { STBVorbis.stb_vorbis_close(vorbisHandle) }
            MemoryUtil.memFree(pcmBuf)
            MemoryUtil.memFree(inBuf)
        }
    }

    private fun extractStbVorbisTitle(comment: STBVorbisComment): String? {
        val count = comment.comment_list_length()
        if (count <= 0) return null
        val list = comment.comment_list()
        if (list.capacity() < count) return null
        var artist = ""
        var title = ""
        for (i in 0 until count) {
            val addr = list.get(i)
            if (addr == 0L) continue
            val s = runCatching { MemoryUtil.memUTF8(addr) }.getOrNull() ?: continue
            val eq = s.indexOf('=')
            if (eq <= 0) continue
            val key = s.substring(0, eq).uppercase()
            val value = s.substring(eq + 1).trim()
            when (key) {
                "TITLE" -> if (value.isNotEmpty()) title = value
                "ARTIST" -> if (value.isNotEmpty()) artist = value
            }
        }
        return when {
            artist.isNotEmpty() && title.isNotEmpty() -> "$artist - $title"
            title.isNotEmpty() -> title
            else -> null
        }
    }

    private fun floatToShort(v: Float): Short =
        (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    private class UnsupportedStreamFormatException(message: String) : IOException(message)

    companion object {
        const val MAX_RECONNECT_ATTEMPTS = 5
        const val INITIAL_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 16_000L

        /** Bounded exponential backoff delay for 1-based reconnect [attempt]. */
        fun reconnectDelayMs(attempt: Int): Long {
            val exp = (attempt - 1).coerceIn(0, 10)
            return min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl exp)
        }
    }
}

/**
 * Default [StreamOpener] supporting HTTP, HTTPS, Icecast, Shoutcast v2
 * (via [HttpURLConnection] with validated redirects and `.pls`/`.m3u`
 * resolution), and Shoutcast v1 (`ICY 200 OK` raw HTTP/1.0 fallback).
 */
class HttpStreamOpener(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxRedirects: Int = 5,
) : StreamOpener {

    override fun open(uri: URI): OpenedAudioStream = openWithRedirects(uri, 0)

    private fun openWithRedirects(uri: URI, depth: Int): OpenedAudioStream {
        if (depth > maxRedirects) {
            throw IOException("Too many redirects ($maxRedirects) for stream URL")
        }
        StreamUrlValidator.validate(uri.toString()).getOrThrow()

        val conn = (uri.toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Icy-MetaData", "1")
            setRequestProperty("User-Agent", "LinkpointPC/$LINKPOINT_PC_VERSION")
            setRequestProperty("Accept", "*/*")
        }

        val status = try {
            conn.responseCode
        } catch (e: IOException) {
            conn.disconnect()
            // Legacy Shoutcast v1 servers respond with `ICY 200 OK`, which
            // HttpURLConnection rejects as an invalid HTTP status line.
            if (uri.scheme.equals("http", ignoreCase = true)) {
                return openLegacyShoutcast(uri)
            }
            throw e
        }

        if (status in 300..399) {
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank()) throw IOException("Redirect ($status) without Location header")
            val resolved = uri.resolve(location.trim())
            val validated = StreamUrlValidator.validate(resolved.toString()).getOrThrow()
            return openWithRedirects(validated, depth + 1)
        }

        if (status !in 200..299) {
            conn.disconnect()
            throw IOException("Stream server returned HTTP $status")
        }

        val contentType = conn.contentType.orEmpty()
        val pathLower = uri.path.orEmpty().lowercase()
        if (isPlaylist(contentType, pathLower)) {
            val body = conn.inputStream.use { it.readNBytes(32_768).toString(StandardCharsets.UTF_8) }
            conn.disconnect()
            if (PlaylistUnpacker.isHlsBody(body)) {
                throw IOException("HLS playlist requires VLC fallback")
            }
            val nextUrl = IcyMetadataParser.extractFirstPlaylistStreamUrl(body)
                ?: throw IOException("Playlist contained no valid http/https stream URL")
            val nextUri = StreamUrlValidator.validate(nextUrl).getOrThrow()
            return openWithRedirects(nextUri, depth + 1)
        }

        val metaInt = conn.getHeaderField("icy-metaint")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val stationName = conn.getHeaderField("icy-name")?.trim().orEmpty()
        val input = conn.inputStream
        val closeable = Closeable {
            runCatching { input.close() }
            runCatching { conn.disconnect() }
        }
        return OpenedAudioStream(
            stream = input,
            contentType = contentType,
            icyMetaInt = metaInt,
            stationName = stationName,
            closeable = closeable,
        )
    }

    private fun openLegacyShoutcast(uri: URI): OpenedAudioStream {
        val host = uri.host ?: throw IOException("Missing host")
        val port = if (uri.port > 0) uri.port else 80
        val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
            (uri.rawQuery?.let { "?$it" } ?: "")
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val req = "GET $path HTTP/1.0\r\n" +
                "Host: $host:$port\r\n" +
                "User-Agent: LinkpointPC/$LINKPOINT_PC_VERSION\r\n" +
                "Icy-MetaData: 1\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().write(req.toByteArray(StandardCharsets.US_ASCII))
            socket.getOutputStream().flush()

            val input = BufferedInputStream(socket.getInputStream(), 16_384)
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty response from Shoutcast server")
            if (!statusLine.contains("200")) {
                throw IOException("Shoutcast server returned: $statusLine")
            }
            var contentType = ""
            var metaInt = 0
            var stationName = ""
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                when (key) {
                    "content-type" -> contentType = value
                    "icy-metaint" -> metaInt = value.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    "icy-name" -> stationName = value
                }
            }
            val closeable = Closeable {
                runCatching { input.close() }
                runCatching { socket.close() }
            }
            return OpenedAudioStream(
                stream = input,
                contentType = contentType,
                icyMetaInt = metaInt,
                stationName = stationName,
                closeable = closeable,
            )
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b < 0) return null
        while (b >= 0) {
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) break
            b = input.read()
        }
        return sb.toString()
    }

    private fun isPlaylist(contentType: String, pathLower: String): Boolean {
        val ct = contentType.lowercase()
        return ct.contains("mpegurl") ||
            ct.contains("scpls") ||
            pathLower.endsWith(".m3u") ||
            pathLower.endsWith(".m3u8") ||
            pathLower.endsWith(".pls")
    }
}
