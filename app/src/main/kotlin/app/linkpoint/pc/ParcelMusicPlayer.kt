package app.linkpoint.pc

import com.jcraft.jogg.Packet
import com.jcraft.jogg.Page
import com.jcraft.jogg.StreamState
import com.jcraft.jogg.SyncState
import com.jcraft.jorbis.Block
import com.jcraft.jorbis.Comment
import com.jcraft.jorbis.DspState
import com.jcraft.jorbis.Info
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer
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
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.max
import kotlin.math.min

/** One open PCM output line, abstracted so --selftest can run without audio hardware. */
interface PcmLine {
    fun write(bytes: ByteArray, off: Int, len: Int): Int
    fun drain()
    fun stop()
    fun close()
}

fun interface LineFactory {
    fun create(format: AudioFormat, outputDevice: String?): PcmLine
}

/** Real PCM lines via Java Sound, honouring a chosen output device by mixer name. */
class JavaSoundLineFactory : LineFactory {
    override fun create(format: AudioFormat, outputDevice: String?): PcmLine {
        val named = outputDevice?.takeIf { it.isNotBlank() }
        val line = if (named != null) {
            val mixerInfo = AudioSystem.getMixerInfo().firstOrNull { it.name == named }
                ?: throw IllegalStateException("Output device not found: $named")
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

/**
 * Parses Shoutcast / Icecast ICY inline metadata blocks (e.g.
 * `StreamTitle='Artist - Track';StreamUrl='';`) and extracts clean titles.
 */
object IcyMetadataParser {
    private const val STREAM_TITLE_KEY = "StreamTitle='"

    fun parseStreamTitle(rawMetadata: String): String? {
        if (rawMetadata.isEmpty()) return null
        val cleaned = rawMetadata.trimEnd('\u0000').trim()
        val startIdx = cleaned.indexOf(STREAM_TITLE_KEY, ignoreCase = true)
        if (startIdx < 0) return null
        val valueStart = startIdx + STREAM_TITLE_KEY.length
        // ICY terminates fields with `';` — prefer that delimiter so titles
        // containing apostrophes (e.g. `Don't Stop`) remain intact.
        val endPair = cleaned.indexOf("';", valueStart)
        val endIdx = when {
            endPair >= 0 -> endPair
            else -> cleaned.lastIndexOf('\'').takeIf { it >= valueStart } ?: cleaned.length
        }
        val title = cleaned.substring(valueStart, endIdx).trim()
        return title.takeIf { it.isNotEmpty() }
    }

    /** Parses `.m3u` or `.pls` playlist bodies and returns the first valid HTTP(S) stream URL. */
    fun extractFirstPlaylistStreamUrl(body: String): String? {
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val candidate = if (line.startsWith("File", ignoreCase = true) && line.contains('=')) {
                line.substringAfter('=').trim()
            } else {
                line
            }
            if (StreamUrlValidator.isValid(candidate)) return candidate
        }
        return null
    }
}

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

/**
 * Pure-JVM parcel music stream player supporting HTTP, HTTPS, Icecast, and
 * Shoutcast MP3 (JLayer) and Ogg Vorbis (JOrbis) streams through [LineFactory].
 *
 * All network I/O, decoding, and audio line writes run on a daemon worker
 * thread — control methods never block the Swing Event Dispatch Thread.
 */
class ParcelMusicPlayer(
    private val lineFactory: LineFactory = JavaSoundLineFactory(),
    private val outputDevice: () -> String? = { null },
    private val streamOpener: StreamOpener = HttpStreamOpener(),
    private val sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
) {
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
    private var activeLine: PcmLine? = null

    var onStateChanged: (ParcelMusicSnapshot) -> Unit = {}

    val currentSnapshot: ParcelMusicSnapshot get() = snapshot
    val activeWorkerCount: Int get() = activeWorkers.get()

    /** Updates linear music gain (`0f..1f`), applied live per decoded audio chunk. */
    fun setGain(newGain: Float) {
        gain = newGain.coerceIn(0f, 1f)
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

    /** Re-routes active playback when the user switches the output audio device. */
    fun onOutputDeviceChanged() {
        if (shutdownFlag) return
        val s = snapshot
        if (enabled && !userPaused && currentUrl.isNotBlank() &&
            (s.state == ParcelMusicState.PLAYING || s.state == ParcelMusicState.BUFFERING || s.state == ParcelMusicState.CONNECTING)
        ) {
            startStream(currentUrl)
        }
    }

    /** Stops any active stream permanently and closes open sockets/lines. */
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
        val line: PcmLine?
        synchronized(lock) {
            threadToInterrupt = activeThread
            closeable = activeCloseable
            line = activeLine
            activeThread = null
            activeCloseable = null
            activeLine = null
        }
        runCatching { line?.stop() }
        runCatching { line?.close() }
        runCatching { closeable?.close() }
        runCatching { threadToInterrupt?.interrupt() }
    }

    private fun isCurrent(gen: Long): Boolean = !shutdownFlag && generation.get() == gen

    private fun updateSnapshot(next: ParcelMusicSnapshot) {
        snapshot = next
        runCatching { onStateChanged(next) }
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
                    if (ct.contains("aac") || ct.contains("aacp")) {
                        throw UnsupportedStreamFormatException("AAC streams are not supported yet")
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
                    val isOgg = detectOggFormat(ct, uri.path.orEmpty(), pushback)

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
                        updateSnapshot(
                            ParcelMusicSnapshot(
                                state = ParcelMusicState.ERROR,
                                url = url,
                                errorMessage = e.message ?: "Unsupported stream format",
                            ),
                        )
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
                    val lineToClose: PcmLine?
                    synchronized(lock) {
                        lineToClose = activeLine
                        if (activeCloseable === opened?.closeable) activeCloseable = null
                        activeLine = null
                    }
                    runCatching { lineToClose?.stop() }
                    runCatching { lineToClose?.close() }
                    runCatching { opened?.closeable?.close() }
                }
            }
        } finally {
            activeWorkers.decrementAndGet()
        }
    }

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
        val lowerPath = path.lowercase()
        return lowerPath.endsWith(".ogg") || lowerPath.endsWith(".oga")
    }

    private fun decodeMp3Stream(
        gen: Long,
        url: String,
        station: String,
        stream: InputStream,
    ) {
        val bitstream = Bitstream(stream)
        val decoder = Decoder()
        var line: PcmLine? = null
        var currentSampleRate = -1
        var pcmBytes = ByteArray(8192)
        try {
            while (isCurrent(gen)) {
                val header = bitstream.readFrame() ?: break
                val output = decoder.decodeFrame(header, bitstream) as? SampleBuffer
                bitstream.closeFrame()
                if (output == null || output.bufferLength <= 0) continue

                val sampleRate = decoder.outputFrequency.takeIf { it > 0 } ?: 44100
                val channels = decoder.outputChannels.coerceIn(1, 2)
                if (line == null || sampleRate != currentSampleRate) {
                    runCatching { line?.stop(); line?.close() }
                    val fmt = AudioFormat(sampleRate.toFloat(), 16, 2, true, false)
                    val openedLine = lineFactory.create(fmt, outputDevice())
                    synchronized(lock) {
                        if (!isCurrent(gen)) {
                            runCatching { openedLine.close() }
                            return
                        }
                        activeLine = openedLine
                    }
                    line = openedLine
                    currentSampleRate = sampleRate
                    updateSnapshot(
                        snapshot.copy(
                            state = ParcelMusicState.PLAYING,
                            url = url,
                            stationName = station,
                            errorMessage = "",
                            retryAttempt = 0,
                        ),
                    )
                }

                val rawBuf = output.buffer
                val len = output.bufferLength
                val stereo = if (channels == 1) {
                    ShortArray(len * 2).also { dst ->
                        for (i in 0 until len) {
                            val s = rawBuf[i]
                            dst[i * 2] = s
                            dst[i * 2 + 1] = s
                        }
                    }
                } else {
                    rawBuf.copyOf(len)
                }

                val g = if (enabled) gain else 0f
                PcmMath.applyStereoGain(stereo, g, g)
                val byteCount = stereo.size * 2
                if (pcmBytes.size < byteCount) pcmBytes = ByteArray(byteCount)
                PcmMath.toBytes(stereo, 0, stereo.size, pcmBytes)
                writeAll(line, pcmBytes, byteCount, gen)
            }
        } finally {
            runCatching { bitstream.close() }
        }
    }

    private fun decodeOggStream(
        gen: Long,
        url: String,
        station: String,
        stream: InputStream,
    ) {
        val oy = SyncState().apply { init() }
        val page = Page()
        val os = StreamState()
        val packet = Packet()
        var line: PcmLine? = null
        var currentSampleRate = -1
        var pcmBytes = ByteArray(16_384)
        var streamInitialized = false

        fun feed(): Boolean {
            val offset = oy.buffer(4096)
            val n = stream.read(oy.data, offset, 4096)
            if (n <= 0) return false
            oy.wrote(n)
            return true
        }

        try {
            while (isCurrent(gen)) {
                var pageRes = oy.pageout(page)
                while (pageRes == 0 && isCurrent(gen)) {
                    if (!feed()) return
                    pageRes = oy.pageout(page)
                }
                if (!isCurrent(gen)) return
                if (pageRes < 0) continue

                if (streamInitialized) {
                    runCatching { os.clear() }
                }
                os.init(page.serialno())
                streamInitialized = true

                val info = Info().apply { init() }
                val comment = Comment().apply { init() }
                var headers = 0
                var firstPage = true
                var validVorbis = true

                while (headers < 3 && isCurrent(gen)) {
                    if (!firstPage) {
                        var r = oy.pageout(page)
                        while (r == 0 && isCurrent(gen)) {
                            if (!feed()) return
                            r = oy.pageout(page)
                        }
                        if (!isCurrent(gen)) return
                        if (r < 0) continue
                    }
                    firstPage = false
                    os.pagein(page)
                    while (headers < 3) {
                        val pr = os.packetout(packet)
                        if (pr == 0) break
                        if (pr < 0) continue
                        if (info.synthesis_headerin(comment, packet) < 0) {
                            validVorbis = false
                            break
                        }
                        headers++
                    }
                    if (!validVorbis) break
                }
                if (!validVorbis || !isCurrent(gen)) {
                    throw IOException("Not a valid Ogg Vorbis stream")
                }

                // Extract Vorbis comment metadata (TITLE / ARTIST) when ICY metadata is absent.
                extractVorbisTitle(comment)?.let { vorbisTitle ->
                    if (isCurrent(gen)) {
                        updateSnapshot(snapshot.copy(streamTitle = vorbisTitle, stationName = station))
                    }
                }

                val dsp = DspState()
                if (dsp.synthesis_init(info) != 0) throw IOException("Vorbis DSP init failed")
                val block = Block(dsp)
                val channels = max(1, info.channels)
                val pcmOut = arrayOfNulls<Array<FloatArray>>(1)
                val index = IntArray(channels)

                if (line == null || info.rate != currentSampleRate) {
                    runCatching { line?.stop(); line?.close() }
                    val fmt = AudioFormat(info.rate.toFloat(), 16, 2, true, false)
                    val openedLine = lineFactory.create(fmt, outputDevice())
                    synchronized(lock) {
                        if (!isCurrent(gen)) {
                            runCatching { openedLine.close() }
                            return
                        }
                        activeLine = openedLine
                    }
                    line = openedLine
                    currentSampleRate = info.rate
                    updateSnapshot(
                        snapshot.copy(
                            state = ParcelMusicState.PLAYING,
                            url = url,
                            stationName = station,
                            errorMessage = "",
                            retryAttempt = 0,
                        ),
                    )
                }

                var eos = false
                while (!eos && isCurrent(gen)) {
                    var r = oy.pageout(page)
                    while (r == 0 && isCurrent(gen)) {
                        if (!feed()) return
                        r = oy.pageout(page)
                    }
                    if (!isCurrent(gen)) return
                    if (r < 0) continue
                    os.pagein(page)
                    while (isCurrent(gen)) {
                        val pr = os.packetout(packet)
                        if (pr == 0) break
                        if (pr < 0) continue
                        if (block.synthesis(packet) == 0) {
                            dsp.synthesis_blockin(block)
                            while (isCurrent(gen)) {
                                val samples = dsp.synthesis_pcmout(pcmOut, index)
                                if (samples <= 0) break
                                val chans = pcmOut[0]!!
                                val stereo = ShortArray(samples * 2)
                                for (i in 0 until samples) {
                                    stereo[i * 2] = floatToShort(chans[0][index[0] + i])
                                    stereo[i * 2 + 1] = floatToShort(
                                        if (channels > 1) chans[1][index[1] + i] else chans[0][index[0] + i],
                                    )
                                }
                                dsp.synthesis_read(samples)
                                val g = if (enabled) gain else 0f
                                PcmMath.applyStereoGain(stereo, g, g)
                                val byteCount = stereo.size * 2
                                if (pcmBytes.size < byteCount) pcmBytes = ByteArray(byteCount)
                                PcmMath.toBytes(stereo, 0, stereo.size, pcmBytes)
                                writeAll(line, pcmBytes, byteCount, gen)
                            }
                        }
                    }
                    if (page.eos() != 0) eos = true
                }
            }
        } finally {
            if (streamInitialized) runCatching { os.clear() }
            runCatching { oy.clear() }
        }
    }

    private fun extractVorbisTitle(comment: Comment): String? {
        val rawComments = comment.user_comments ?: return null
        var artist = ""
        var title = ""
        for (bytes in rawComments) {
            if (bytes == null) continue
            val s = String(bytes, StandardCharsets.UTF_8).trimEnd('\u0000')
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

    private fun writeAll(line: PcmLine, bytes: ByteArray, total: Int, gen: Long) {
        var off = 0
        while (off < total && isCurrent(gen)) {
            val w = line.write(bytes, off, total - off)
            if (w <= 0) break
            off += w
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
