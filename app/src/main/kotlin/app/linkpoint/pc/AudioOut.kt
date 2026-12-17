package app.linkpoint.pc

import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundFetcher
import com.jcraft.jogg.Packet
import com.jcraft.jogg.Page
import com.jcraft.jogg.StreamState
import com.jcraft.jogg.SyncState
import com.jcraft.jorbis.Block
import com.jcraft.jorbis.Comment
import com.jcraft.jorbis.DspState
import com.jcraft.jorbis.Info
import app.linkpoint.base.Uuid
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The app-side half of the core's sound design (Milestone 4, Phase A).
 *
 * The core decides WHAT plays: [app.linkpoint.core.audio.SoundScene] listens to the session's
 * sound events and the objects' carried sounds, spatializes them with
 * [app.linkpoint.core.audio.SpatialAudio] against the listener, and drives a
 * [SoundBackend] with per-channel stereo volumes. This file is that backend for
 * the JVM: it takes the Ogg Vorbis bytes the core's [SoundFetcher] downloaded,
 * decodes them with JOrbis (pure Java), and plays them through Java Sound,
 * applying the scene's left/right volumes chunk by chunk so moving sounds pan
 * and fade live. All the maths that can be checked without audio hardware
 * lives in [PcmMath] and the channel bookkeeping, and is covered by --selftest.
 */

/** Interleaved stereo 16-bit PCM, always two channels (mono sources are duplicated at decode). */
class DecodedPcm(val sampleRate: Int, val samples: ShortArray) {
    val frames: Int get() = samples.size / 2
}

/** Turns Ogg Vorbis bytes into PCM. An interface so --selftest can stand in a fixed clip. */
fun interface VorbisDecoder {
    fun decode(ogg: ByteArray): DecodedPcm
}

/** Pure sample maths, shared by the player and the selftest. */
object PcmMath {
    /** Applies per-ear volumes to interleaved stereo PCM in place, hard-clipping at full scale. */
    fun applyStereoGain(pcm: ShortArray, left: Float, right: Float) {
        var i = 0
        while (i + 1 < pcm.size) {
            pcm[i] = scale(pcm[i], left)
            pcm[i + 1] = scale(pcm[i + 1], right)
            i += 2
        }
    }

    private fun scale(v: Short, gain: Float): Short {
        if (gain == 1f) return v
        if (gain == 0f) return 0
        val s = (v * gain).toInt()
        return when {
            s > Short.MAX_VALUE -> Short.MAX_VALUE
            s < Short.MIN_VALUE -> Short.MIN_VALUE
            else -> s.toShort()
        }
    }

    /** Root-mean-square level of interleaved PCM, 0..1 against full scale. */
    fun rms(pcm: ShortArray): Float {
        if (pcm.isEmpty()) return 0f
        var sum = 0.0
        for (v in pcm) sum += (v / 32768.0) * (v / 32768.0)
        return sqrt(sum / pcm.size).toFloat()
    }

    /** Packs interleaved 16-bit samples into little-endian bytes (Java Sound's PCM_SIGNED order). */
    fun toBytes(pcm: ShortArray, off: Int, shorts: Int, out: ByteArray) {
        var j = 0
        for (k in 0 until shorts) {
            val v = pcm[off + k].toInt()
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v shr 8) and 0xFF).toByte()
        }
    }
}

/** JOrbis decoding: the whole clip is decoded up front (grid sounds are short; the fetcher caps them at 4 MB). */
class JorbisDecoder : VorbisDecoder {
    override fun decode(ogg: ByteArray): DecodedPcm {
        val oy = SyncState().apply { init() }
        val page = Page()
        val stream = StreamState()
        val packet = Packet()
        val info = Info().apply { init() }
        val comment = Comment().apply { init() }
        var inputAt = 0
        fun feed(): Boolean {
            if (inputAt >= ogg.size) return false
            val n = min(8192, ogg.size - inputAt)
            // JOrbis SyncState.buffer() does NOT return a byte array: it
            // reserves space in the state's own buffer and returns the
            // int OFFSET into oy.data where the caller must copy. The
            // pre-6.0.4 code passed that Int to System.arraycopy as the
            // destination array, so EVERY decode died with
            // ArrayStoreException ("destination type java.lang.Integer
            // is not an array") and no in-world sound ever played on a
            // real PC (Joe's 2026-12-01 log, channels 1..87+). The
            // selftest never caught it because it only ever used a fake
            // decoder — see the real-Ogg regression check in SelfTest.
            val offset = oy.buffer(8192)
            System.arraycopy(ogg, inputAt, oy.data, offset, n)
            oy.wrote(n)
            inputAt += n
            return true
        }
        try {
            feed()
            check(oy.pageout(page) == 1) { "Not an Ogg stream" }
            stream.init(page.serialno())
            // Three header packets (identification, comments, codebooks), across as many pages as it takes.
            var headers = 0
            var firstPage = true
            while (headers < 3) {
                if (!firstPage) {
                    var r = oy.pageout(page)
                    while (r == 0) {
                        check(feed()) { "Truncated Ogg headers" }
                        r = oy.pageout(page)
                    }
                    check(r == 1) { "Corrupt Ogg page" }
                }
                firstPage = false
                stream.pagein(page)
                while (headers < 3) {
                    val r = stream.packetout(packet)
                    if (r == 0) break
                    if (r < 0) continue
                    check(info.synthesis_headerin(comment, packet) >= 0) { "Not Vorbis audio" }
                    headers++
                }
            }
            val dsp = DspState()
            check(dsp.synthesis_init(info) == 0) { "Vorbis init failed" }
            val block = Block(dsp)
            val channels = max(1, info.channels)
            val out = ShortBuf()
            val pcm = arrayOfNulls<Array<FloatArray>>(1)
            val index = IntArray(channels)
            var done = false
            while (!done) {
                var r = oy.pageout(page)
                while (r == 0) {
                    if (!feed()) { done = true; break }
                    r = oy.pageout(page)
                }
                if (done) break
                if (r < 0) continue
                stream.pagein(page)
                while (true) {
                    val pr = stream.packetout(packet)
                    if (pr == 0) break
                    if (pr < 0) continue
                    if (block.synthesis(packet) == 0) {
                        dsp.synthesis_blockin(block)
                        while (true) {
                            val n = dsp.synthesis_pcmout(pcm, index)
                            if (n <= 0) break
                            val chans = pcm[0]!!
                            for (i in 0 until n) {
                                out.add(toShort(chans[0][index[0] + i]))
                                out.add(toShort(if (channels > 1) chans[1][index[1] + i] else chans[0][index[0] + i]))
                            }
                            dsp.synthesis_read(n)
                        }
                    }
                }
                if (page.eos() != 0) done = true
            }
            return DecodedPcm(info.rate, out.toArray())
        } finally {
            runCatching { stream.clear() }
            runCatching { oy.clear() }
        }
    }

    private fun toShort(v: Float): Short {
        val s = (v.coerceIn(-1f, 1f) * 32767f).toInt()
        return s.toShort()
    }

    private class ShortBuf {
        private var a = ShortArray(1 shl 15)
        private var n = 0
        fun add(v: Short) {
            if (n == a.size) a = a.copyOf(a.size * 2)
            a[n++] = v
        }
        fun toArray(): ShortArray = a.copyOf(n)
    }
}

/** One open output line, abstracted so --selftest can run without audio hardware. */
interface PcmLine {
    fun write(bytes: ByteArray, off: Int, len: Int): Int
    fun drain()
    fun stop()
    fun close()
}

fun interface LineFactory {
    fun create(format: AudioFormat, outputDevice: String?): PcmLine
}

/** Real lines via Java Sound, honouring a chosen output device by mixer name. */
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

/** Sound categories routed through [JavaSoundBackend] for independent mixer gains. */
enum class SoundCategory {
    SOUNDS,
    AMBIENT,
    UI,
}

/**
 * [SoundBackend] over Java Sound. Each channel gets a daemon player thread that
 * streams its clip in ~100 ms chunks, re-applying the channel's current volumes
 * per chunk; looped channels wrap, one-shots report back through [onFinished]
 * (wire it to `SoundScene.onChannelFinished`). Playback failures (no audio
 * hardware, undecodable clip) end the channel quietly and report it finished,
 * so the scene never wedges on a channel that cannot play.
 */
class JavaSoundBackend(
    private val fetcher: SoundFetcher,
    private val decoder: VorbisDecoder = JorbisDecoder(),
    private val lineFactory: LineFactory = JavaSoundLineFactory(),
    private val outputDevice: () -> String? = { null },
    private val categoryGain: (SoundCategory) -> Float = { 1f },
) : SoundBackend {
    var onFinished: (Int) -> Unit = {}

    private class Chan(val id: Int, val category: SoundCategory) {
        @Volatile var left = 0f
        @Volatile var right = 0f
        @Volatile var stopped = false
        @Volatile var line: PcmLine? = null
    }

    private val channels = ConcurrentHashMap<Int, Chan>()
    private val nextUiChannelId = java.util.concurrent.atomic.AtomicInteger(-1)
    val activeCount: Int get() = channels.size

    override fun play(channel: Int, soundId: Uuid, loop: Boolean, left: Float, right: Float) {
        val sound = fetcher.peek(soundId)
        if (sound == null) {
            onFinished(channel)
            return
        }
        stop(channel)
        val category = if (loop) SoundCategory.AMBIENT else SoundCategory.SOUNDS
        val ch = Chan(channel, category)
        ch.left = left
        ch.right = right
        channels[channel] = ch
        val t = Thread({ runChannel(ch, sound.bytes, loop) }, "linkpoint-sound-$channel")
        t.isDaemon = true
        t.start()
    }

    /** Plays a one-shot UI sound clip scaled by [SoundCategory.UI] gain. */
    fun playUiSound(ogg: ByteArray, gain: Float = 1f) {
        val uiScale = categoryGain(SoundCategory.UI).coerceIn(0f, 1f)
        if (uiScale <= 0f || gain <= 0f) return
        val id = nextUiChannelId.getAndDecrement()
        val ch = Chan(id, SoundCategory.UI)
        ch.left = gain.coerceIn(0f, 1f)
        ch.right = gain.coerceIn(0f, 1f)
        channels[id] = ch
        val t = Thread({ runChannel(ch, ogg, loop = false, notifyFinished = false) }, "linkpoint-ui-sound-$id")
        t.isDaemon = true
        t.start()
    }

    override fun setVolume(channel: Int, left: Float, right: Float) {
        channels[channel]?.let { it.left = left; it.right = right }
    }

    override fun stop(channel: Int) {
        val ch = channels.remove(channel) ?: return
        ch.stopped = true
        ch.line?.stop()
        ch.line?.close()
    }

    fun shutdown() {
        for (id in channels.keys.toList()) stop(id)
    }

    private fun runChannel(ch: Chan, ogg: ByteArray, loop: Boolean, notifyFinished: Boolean = true) {
        var finishedNaturally = false
        try {
            val pcm = decoder.decode(ogg)
            if (pcm.frames == 0) {
                finishedNaturally = true
                return
            }
            val format = AudioFormat(pcm.sampleRate.toFloat(), 16, 2, true, false)
            val line = lineFactory.create(format, outputDevice())
            ch.line = line
            val chunkFrames = max(256, pcm.sampleRate / 10)
            val chunk = ShortArray(chunkFrames * 2)
            val bytes = ByteArray(chunkFrames * 4)
            var frame = 0
            while (!ch.stopped) {
                var filled = 0
                while (filled < chunkFrames) {
                    val srcFrame = frame + filled
                    if (srcFrame >= pcm.frames) {
                        if (!loop) break
                        val wrapped = srcFrame % pcm.frames
                        chunk[filled * 2] = pcm.samples[wrapped * 2]
                        chunk[filled * 2 + 1] = pcm.samples[wrapped * 2 + 1]
                    } else {
                        chunk[filled * 2] = pcm.samples[srcFrame * 2]
                        chunk[filled * 2 + 1] = pcm.samples[srcFrame * 2 + 1]
                    }
                    filled++
                }
                if (filled == 0) {
                    finishedNaturally = true
                    break
                }
                val seg = chunk.copyOf(filled * 2)
                val catScale = categoryGain(ch.category).coerceIn(0f, 1f)
                PcmMath.applyStereoGain(seg, ch.left * catScale, ch.right * catScale)
                PcmMath.toBytes(seg, 0, filled * 2, bytes)
                var off = 0
                val total = filled * 4
                while (off < total && !ch.stopped) {
                    val w = line.write(bytes, off, total - off)
                    if (w <= 0) break
                    off += w
                }
                frame += filled
                if (!loop && frame >= pcm.frames) {
                    finishedNaturally = true
                    break
                }
            }
            if (finishedNaturally && !ch.stopped) runCatching { line.drain() }
        } catch (e: Exception) {
            // Undecodable clip, missing output device, no audio
            // hardware: end the channel, never wedge the scene — but
            // log it. This used to be completely silent, so "no sound"
            // reports carried no evidence at all.
            AppLog.error("sound: playback failed on channel ${ch.id}", e)
            finishedNaturally = true
        } finally {
            ch.line?.close()
            channels.remove(ch.id, ch)
            if (notifyFinished && finishedNaturally && !ch.stopped) onFinished(ch.id)
        }
    }
}
