package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.audio.SoundBackend
import app.linkpoint.core.audio.SoundFetcher
import org.lwjgl.openal.AL
import org.lwjgl.openal.AL10
import org.lwjgl.openal.ALC
import org.lwjgl.openal.ALC10
import org.lwjgl.openal.ALC11
import org.lwjgl.openal.ALUtil
import org.lwjgl.stb.STBVorbis
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import org.lwjgl.system.libc.LibCStdlib
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Native spatial audio backend (LWJGL 3 OpenAL Soft + stb_vorbis).
 *
 * The core decides WHAT plays: [app.linkpoint.core.audio.SoundScene] listens to the session's
 * sound events and objects' carried sounds, spatializes them with
 * [app.linkpoint.core.audio.SpatialAudio] against the listener, and drives a
 * [SoundBackend] with per-channel stereo volumes.
 *
 * This file provides:
 * - [StbVorbisDecoder]: native Ogg Vorbis decoding via `STBVorbis.stb_vorbis_decode_memory`.
 * - [OpenAlSoundBackend]: single OpenAL Soft device/context, fixed source pool (zero per-sound
 *   JVM threads), bounded LRU OpenAL buffer cache, in-memory output device selection, and
 *   guarded native error handling so headless or hardware-less machines degrade cleanly.
 * - [PcmMath], [stereoGainsToAl], and [resolveOpenAlDeviceName]: pure testable math/helpers.
 */

/** Interleaved stereo 16-bit PCM, always two channels (mono sources are duplicated at decode). */
class DecodedPcm(val sampleRate: Int, val samples: ShortArray) {
    val frames: Int get() = samples.size / 2
}

/** Turns Ogg Vorbis bytes into PCM. An interface so --selftest can stand in a fixed clip. */
fun interface VorbisDecoder {
    fun decode(ogg: ByteArray): DecodedPcm
}

/** Pure sample maths, shared by helpers and --selftest. */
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

    /** Packs interleaved 16-bit samples into little-endian bytes (PCM_SIGNED order). */
    fun toBytes(pcm: ShortArray, off: Int, shorts: Int, out: ByteArray) {
        var j = 0
        for (k in 0 until shorts) {
            val v = pcm[off + k].toInt()
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v shr 8) and 0xFF).toByte()
        }
    }
}

/**
 * Native Ogg Vorbis decoder backed by LWJGL's `stb_vorbis`.
 *
 * Always frees both the temporary input buffer (`MemoryUtil.memFree`) and the
 * C-allocated decoded PCM buffer (`LibCStdlib.free`) in `finally` blocks.
 */
class StbVorbisDecoder : VorbisDecoder {
    override fun decode(ogg: ByteArray): DecodedPcm {
        check(ogg.isNotEmpty()) { "Empty Ogg Vorbis payload" }
        val input: ByteBuffer = MemoryUtil.memAlloc(ogg.size)
        var rawPcm: ShortBuffer? = null
        try {
            input.put(ogg)
            input.flip()
            MemoryStack.stackPush().use { stack ->
                val channelsBuf = stack.mallocInt(1)
                val sampleRateBuf = stack.mallocInt(1)
                rawPcm = STBVorbis.stb_vorbis_decode_memory(input, channelsBuf, sampleRateBuf)
                val pcmBuf = rawPcm ?: throw IllegalStateException("stb_vorbis failed to decode Ogg Vorbis stream")
                val channels = channelsBuf.get(0)
                val sampleRate = sampleRateBuf.get(0)
                check(channels > 0 && sampleRate > 0) {
                    "Invalid Vorbis header: channels=$channels sampleRate=$sampleRate"
                }
                val totalShorts = pcmBuf.remaining()
                val stereo = when (channels) {
                    1 -> {
                        val out = ShortArray(totalShorts * 2)
                        var i = 0
                        while (i < totalShorts) {
                            val s = pcmBuf.get(i)
                            out[i * 2] = s
                            out[i * 2 + 1] = s
                            i++
                        }
                        out
                    }
                    2 -> {
                        val out = ShortArray(totalShorts)
                        pcmBuf.get(out)
                        out
                    }
                    else -> {
                        val frames = totalShorts / channels
                        val out = ShortArray(frames * 2)
                        var f = 0
                        while (f < frames) {
                            val base = f * channels
                            out[f * 2] = pcmBuf.get(base)
                            out[f * 2 + 1] = pcmBuf.get(base + 1)
                            f++
                        }
                        out
                    }
                }
                return DecodedPcm(sampleRate, stereo)
            }
        } finally {
            rawPcm?.let { LibCStdlib.free(it) }
            MemoryUtil.memFree(input)
        }
    }
}

/** OpenAL source gain and listener-relative unit-semicircle position derived from stereo gains. */
data class AlGainPan(val gain: Float, val pan: Float, val posX: Float, val posZ: Float)

/**
 * Maps `SoundScene` per-ear volumes `(left, right)` in `0..1` to an OpenAL source
 * gain and listener-relative `(x, 0, z)` position on the front unit semicircle.
 *
 * - `left == right == g` -> `gain = g`, `pan = 0`, position `(0, 0, -1)` (center).
 * - `left = g, right = 0` -> `gain = g`, `pan = -1`, position `(-1, 0, 0)` (hard left).
 * - `left = 0, right = g` -> `gain = g`, `pan = +1`, position `(+1, 0, 0)` (hard right).
 */
internal fun stereoGainsToAl(left: Float, right: Float): AlGainPan {
    val l = left.coerceIn(0f, 1f)
    val r = right.coerceIn(0f, 1f)
    val gain = max(l, r)
    val sum = l + r
    val pan = if (sum > 1e-6f) ((r - l) / sum).coerceIn(-1f, 1f) else 0f
    val posZ = -sqrt(max(0f, 1f - pan * pan))
    return AlGainPan(gain = gain, pan = pan, posX = pan, posZ = posZ)
}

/** Result of resolving a user-selected output device name against OpenAL Soft's device list. */
data class DeviceResolution(val resolvedName: String?, val fallbackUsed: Boolean)

/**
 * Resolves a saved output device name (typically a Java Sound mixer name from `VoicePanel`)
 * against the device names returned by `ALC11.ALC_ALL_DEVICES_SPECIFIER`.
 *
 * Matches in order:
 * 1. Blank/null -> system default (`null`, no fallback warning).
 * 2. Exact match (case-sensitive, then case-insensitive).
 * 3. OpenAL Soft WASAPI/Pulse prefix match (`"OpenAL Soft on <requested>"`, case-insensitive).
 * 4. Fallback to system default (`null`, `fallbackUsed = true`) so callers can emit a diagnostic log.
 */
internal fun resolveOpenAlDeviceName(requested: String?, availableDevices: List<String>): DeviceResolution {
    val trimmed = requested?.trim()
    if (trimmed.isNullOrEmpty()) return DeviceResolution(null, fallbackUsed = false)
    availableDevices.firstOrNull { it == trimmed }?.let { return DeviceResolution(it, fallbackUsed = false) }
    availableDevices.firstOrNull { it.equals(trimmed, ignoreCase = true) }?.let {
        return DeviceResolution(it, fallbackUsed = false)
    }
    val openAlPrefixed = "OpenAL Soft on $trimmed"
    availableDevices.firstOrNull { it.equals(openAlPrefixed, ignoreCase = true) }?.let {
        return DeviceResolution(it, fallbackUsed = false)
    }
    return DeviceResolution(null, fallbackUsed = true)
}

/** Sound categories routed through [OpenAlSoundBackend] for independent mixer gains. */
enum class SoundCategory {
    SOUNDS,
    AMBIENT,
    UI,
    PREVIEW,
}

/** Streaming stereo 16-bit PCM sink backed by queued OpenAL Soft buffers. */
interface PcmStreamSink : Closeable {
    /** Enqueues interleaved stereo 16-bit PCM samples (`pcm.position()..pcm.limit()`) for playback. */
    fun enqueueStereoPcm(pcm: ShortBuffer, sampleRate: Int)

    /** Sets linear playback gain (`0f..1f`) natively via OpenAL `AL_GAIN`. */
    fun setGain(gain: Float)

    /** Pauses or resumes the streaming OpenAL source. */
    fun setPaused(paused: Boolean)

    /** Waits until currently queued audio finishes playing (or the sink is stopped/closed). */
    fun drain()

    /** Stops playback immediately and discards queued buffers. */
    fun stop()
}

fun interface PcmStreamSinkFactory {
    fun openStream(initialGain: Float): PcmStreamSink?
}

/**
 * Low-level OpenAL Soft operations seam so `--selftest` can exercise [OpenAlSoundBackend]
 * (buffer LRU cache, source pooling, streaming buffers, gain/pan updates, device switching,
 * error handling) deterministically without audio hardware.
 */
interface OpenAlApi {
    fun enumerateOutputDevices(): List<String>
    fun openDevice(deviceName: String?): Long
    fun createContext(device: Long): Long
    fun makeContextCurrent(device: Long, context: Long): Boolean
    fun destroyContext(context: Long)
    fun closeDevice(device: Long)
    fun genBuffer(): Int
    fun deleteBuffer(buffer: Int)
    fun bufferDataFromStereoPcm(buffer: Int, stereoSamples: ShortArray, sampleRate: Int)
    fun bufferDataStereo16(buffer: Int, stereoSamples: ShortBuffer, sampleRate: Int) {
        val len = stereoSamples.remaining()
        val copy = ShortArray(len)
        val pos = stereoSamples.position()
        for (i in 0 until len) copy[i] = stereoSamples.get(pos + i)
        bufferDataFromStereoPcm(buffer, copy, sampleRate)
    }
    fun genSource(): Int
    fun deleteSource(source: Int)
    fun configureSource(source: Int, buffer: Int, loop: Boolean, gain: Float, posX: Float, posZ: Float)
    fun configureStreamingSource(source: Int, gain: Float) {
        configureSource(source, buffer = 0, loop = false, gain = gain, posX = 0f, posZ = -1f)
    }
    fun updateSourceGainPan(source: Int, gain: Float, posX: Float, posZ: Float)
    fun setSourceGain(source: Int, gain: Float) {
        updateSourceGainPan(source, gain, 0f, -1f)
    }
    fun playSource(source: Int)
    fun pauseSource(source: Int) {
        stopSource(source)
    }
    fun stopSource(source: Int)
    fun detachBuffer(source: Int)
    fun isSourcePlaying(source: Int): Boolean
    fun sourceQueueBuffer(source: Int, buffer: Int) {}
    fun sourceUnqueueBuffer(source: Int): Int = 0
    fun getSourceBuffersQueued(source: Int): Int = 0
    fun getSourceBuffersProcessed(source: Int): Int = 0
}

/** Real OpenAL Soft implementation backed by LWJGL 3.3.6 `lwjgl-openal`. */
class LwjglOpenAlApi : OpenAlApi {
    override fun enumerateOutputDevices(): List<String> {
        val list = if (ALC10.alcIsExtensionPresent(0L, "ALC_ENUMERATE_ALL_EXT")) {
            ALUtil.getStringList(0L, ALC11.ALC_ALL_DEVICES_SPECIFIER)
        } else {
            ALUtil.getStringList(0L, ALC10.ALC_DEVICE_SPECIFIER)
        }
        return list ?: emptyList()
    }

    override fun openDevice(deviceName: String?): Long =
        if (deviceName == null) ALC10.alcOpenDevice(null as ByteBuffer?)
        else ALC10.alcOpenDevice(deviceName)

    override fun createContext(device: Long): Long =
        ALC10.alcCreateContext(device, null as IntBuffer?)

    override fun makeContextCurrent(device: Long, context: Long): Boolean {
        if (!ALC10.alcMakeContextCurrent(context)) return false
        val deviceCaps = ALC.createCapabilities(device)
        AL.createCapabilities(deviceCaps)
        return true
    }

    override fun destroyContext(context: Long) {
        ALC10.alcMakeContextCurrent(0L)
        ALC10.alcDestroyContext(context)
    }

    override fun closeDevice(device: Long) {
        ALC10.alcCloseDevice(device)
    }

    override fun genBuffer(): Int = AL10.alGenBuffers()

    override fun deleteBuffer(buffer: Int) {
        AL10.alDeleteBuffers(buffer)
    }

    override fun bufferDataFromStereoPcm(buffer: Int, stereoSamples: ShortArray, sampleRate: Int) {
        // OpenAL Soft only applies 3D/stereo source positioning (AL_POSITION) to MONO buffers.
        // Downmix interleaved stereo directly into a native ShortBuffer so zero extra JVM arrays
        // are allocated, upload as AL_FORMAT_MONO16, and free the native buffer in finally.
        val frames = stereoSamples.size / 2
        val nativePcm = MemoryUtil.memAllocShort(frames)
        try {
            var f = 0
            while (f < frames) {
                val l = stereoSamples[f * 2].toInt()
                val r = stereoSamples[f * 2 + 1].toInt()
                nativePcm.put(f, ((l + r) shr 1).toShort())
                f++
            }
            nativePcm.position(0)
            nativePcm.limit(frames)
            AL10.alBufferData(buffer, AL10.AL_FORMAT_MONO16, nativePcm, sampleRate)
        } finally {
            MemoryUtil.memFree(nativePcm)
        }
    }

    override fun bufferDataStereo16(buffer: Int, stereoSamples: ShortBuffer, sampleRate: Int) {
        if (stereoSamples.isDirect) {
            AL10.alBufferData(buffer, AL10.AL_FORMAT_STEREO16, stereoSamples, sampleRate)
            return
        }
        val len = stereoSamples.remaining()
        val nativePcm = MemoryUtil.memAllocShort(len)
        try {
            val pos = stereoSamples.position()
            for (i in 0 until len) nativePcm.put(i, stereoSamples.get(pos + i))
            nativePcm.position(0)
            nativePcm.limit(len)
            AL10.alBufferData(buffer, AL10.AL_FORMAT_STEREO16, nativePcm, sampleRate)
        } finally {
            MemoryUtil.memFree(nativePcm)
        }
    }

    override fun genSource(): Int = AL10.alGenSources()

    override fun deleteSource(source: Int) {
        AL10.alDeleteSources(source)
    }

    override fun configureSource(source: Int, buffer: Int, loop: Boolean, gain: Float, posX: Float, posZ: Float) {
        AL10.alSourcei(source, AL10.AL_BUFFER, buffer)
        AL10.alSourcei(source, AL10.AL_LOOPING, if (loop) AL10.AL_TRUE else AL10.AL_FALSE)
        AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE)
        AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0f)
        AL10.alSourcef(source, AL10.AL_GAIN, gain)
        AL10.alSource3f(source, AL10.AL_POSITION, posX, 0f, posZ)
    }

    override fun configureStreamingSource(source: Int, gain: Float) {
        AL10.alSourcei(source, AL10.AL_LOOPING, AL10.AL_FALSE)
        AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE)
        AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0f)
        AL10.alSourcef(source, AL10.AL_GAIN, gain)
        AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, 0f)
    }

    override fun updateSourceGainPan(source: Int, gain: Float, posX: Float, posZ: Float) {
        AL10.alSourcef(source, AL10.AL_GAIN, gain)
        AL10.alSource3f(source, AL10.AL_POSITION, posX, 0f, posZ)
    }

    override fun setSourceGain(source: Int, gain: Float) {
        AL10.alSourcef(source, AL10.AL_GAIN, gain)
    }

    override fun playSource(source: Int) {
        AL10.alSourcePlay(source)
    }

    override fun pauseSource(source: Int) {
        AL10.alSourcePause(source)
    }

    override fun stopSource(source: Int) {
        AL10.alSourceStop(source)
    }

    override fun detachBuffer(source: Int) {
        AL10.alSourcei(source, AL10.AL_BUFFER, 0)
    }

    override fun isSourcePlaying(source: Int): Boolean =
        AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING

    override fun sourceQueueBuffer(source: Int, buffer: Int) {
        AL10.alSourceQueueBuffers(source, buffer)
    }

    override fun sourceUnqueueBuffer(source: Int): Int =
        AL10.alSourceUnqueueBuffers(source)

    override fun getSourceBuffersQueued(source: Int): Int =
        AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED)

    override fun getSourceBuffersProcessed(source: Int): Int =
        AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED)
}

/**
 * [SoundBackend] over a single native OpenAL Soft device/context and fixed source pool.
 *
 * Key properties:
 * - Lazy initialization on first [play] (never blocks app startup or login).
 * - Fixed pool of OpenAL source handles (zero per-sound OS threads, zero `SourceDataLine`s).
 * - Bounded LRU cache of decoded OpenAL PCM buffers keyed by `soundId`, with reference-counted
 *   deterministic `alDeleteBuffers` on eviction.
 * - Zero disk config reads on [play]; output device is kept in memory and updated via
 *   [setOutputDevice], reopening the OpenAL device only when the device choice changes.
 * - Single shared daemon reaper thread (created lazily on first one-shot play, parked when idle)
 *   notifies [onFinished] outside the internal lock so `SoundScene` never deadlocks or wedges.
 * - Native load and hardware errors (`UnsatisfiedLinkError`, `NoClassDefFoundError`,
 *   `ExceptionInInitializerError`, device failures) log once and degrade cleanly.
 */
class OpenAlSoundBackend(
    private val fetcher: SoundFetcher,
    private val decoder: VorbisDecoder = StbVorbisDecoder(),
    private val al: OpenAlApi = LwjglOpenAlApi(),
    initialOutputDevice: String? = null,
    private val maxCacheBytes: Long = DEFAULT_CACHE_BUDGET_BYTES,
    private val sourcePoolSize: Int = DEFAULT_SOURCE_POOL_SIZE,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val categoryGain: (SoundCategory) -> Float = { 1f },
) : SoundBackend {

    companion object {
        const val DEFAULT_CACHE_BUDGET_BYTES: Long = 48L * 1024L * 1024L // 48 MiB
        const val DEFAULT_SOURCE_POOL_SIZE: Int = 32
        const val DEFAULT_POLL_INTERVAL_MS: Long = 25L
        const val DEFAULT_STREAM_BUFFER_COUNT: Int = 4

        /** Deterministic 128-bit cache key for UI Ogg Vorbis payloads. */
        internal fun uiSoundCacheKey(ogg: ByteArray): Uuid {
            val digest = MessageDigest.getInstance("SHA-256").digest(ogg)
            var msb = 0L
            var lsb = 0L
            for (i in 0 until 8) msb = (msb shl 8) or (digest[i].toLong() and 0xFFL)
            for (i in 8 until 16) lsb = (lsb shl 8) or (digest[i].toLong() and 0xFFL)
            return Uuid(msb, lsb)
        }
    }

    var onFinished: (Int) -> Unit = {}

    private class CachedBuffer(
        val handle: Int,
        val byteSize: Long,
        val sampleRate: Int,
        val frames: Int,
    )

    private class ActiveChannel(
        val channelId: Int,
        val source: Int,
        val bufferHandle: Int,
        val loop: Boolean,
        val category: SoundCategory,
        var baseLeft: Float,
        var baseRight: Float,
        val notifyFinished: Boolean = true,
        val onComplete: (() -> Unit)? = null,
    )

    private val nextUiChannelId = java.util.concurrent.atomic.AtomicInteger(-1)

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private var nextEphemeralChannelId: Int = -1
    private var deviceHandle: Long = 0L
    private var contextHandle: Long = 0L
    private var deviceGeneration: Int = 0
    private var initialized: Boolean = false
    private var unavailable: Boolean = false
    private var failureLogged: Boolean = false
    private var shutDown: Boolean = false

    private var desiredOutputDevice: String? = initialOutputDevice?.trim()?.takeIf { it.isNotEmpty() }

    private val freeSources = ArrayDeque<Int>(sourcePoolSize)
    private val allSources = ArrayList<Int>(sourcePoolSize)
    private val activeSlots = arrayOfNulls<ActiveChannel>(max(1, sourcePoolSize))
    private var activeChannelCount: Int = 0
    private var oneShotActiveCount: Int = 0
    private val activeStreams = LinkedHashSet<OpenAlStreamHandle>()

    // Access-order LRU cache of uploaded OpenAL buffers keyed by soundId (or UI sound hash).
    private val bufferCache = LinkedHashMap<Uuid, CachedBuffer>(32, 0.75f, true)
    private var cacheBytes: Long = 0L
    private val bufferRefCount = HashMap<Int, Int>(32)
    private val evictedPendingDelete = HashSet<Int>()

    // Reusable scratch arrays for zero-allocation completion polling.
    private val finishedScratch = IntArray(max(16, sourcePoolSize))
    private val finishedCallbacksScratch = ArrayList<() -> Unit>(8)

    private var pollerThread: Thread? = null
    private var pollerRunning: Boolean = false

    val activeCount: Int
        get() = synchronized(lock) { activeChannelCount }

    private fun findActiveSlotLocked(channel: Int): Int {
        var i = 0
        val n = activeSlots.size
        while (i < n) {
            val slot = activeSlots[i]
            if (slot != null && slot.channelId == channel) return i
            i++
        }
        return -1
    }

    private fun putActiveChannelLocked(active: ActiveChannel): Boolean {
        var i = 0
        val n = activeSlots.size
        while (i < n) {
            if (activeSlots[i] == null) {
                activeSlots[i] = active
                activeChannelCount++
                return true
            }
            i++
        }
        return false
    }

    val cachedBufferCount: Int
        get() = synchronized(lock) { bufferCache.size }

    val cachedBytes: Long
        get() = synchronized(lock) { cacheBytes }

    val currentOutputDevice: String?
        get() = synchronized(lock) { desiredOutputDevice }

    override fun play(channel: Int, soundId: Uuid, loop: Boolean, left: Float, right: Float) {
        val sound = fetcher.peek(soundId)
        if (sound == null) {
            onFinished(channel)
            return
        }

        var notifyFinishedImmediate = false
        var polledFinishedCount = 0
        var polledFinishedCopy: IntArray? = null
        val category = if (loop) SoundCategory.AMBIENT else SoundCategory.SOUNDS

        synchronized(lock) {
            if (shutDown) {
                notifyFinishedImmediate = true
                return@synchronized
            }
            if (!ensureInitializedLocked()) {
                notifyFinishedImmediate = true
                return@synchronized
            }

            // Reclaim any naturally completed one-shots before allocating a source.
            polledFinishedCount = pollFinishedLocked()
            if (polledFinishedCount > 0) {
                polledFinishedCopy = finishedScratch.copyOf(polledFinishedCount)
            }

            // Replace any existing playback on the same channel ID.
            stopChannelLocked(channel)

            val cached = getOrUploadBufferLocked(soundId, sound.bytes)
            if (cached == null || cached.frames <= 0) {
                notifyFinishedImmediate = true
                return@synchronized
            }

            val source = if (freeSources.isNotEmpty()) freeSources.removeFirst() else -1
            if (source < 0) {
                notifyFinishedImmediate = true
                return@synchronized
            }

            try {
                val catScale = categoryGain(category).coerceIn(0f, 1f)
                val l = (left.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
                val r = (right.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
                val gain = max(l, r)
                val sum = l + r
                val pan = if (sum > 1e-6f) ((r - l) / sum).coerceIn(-1f, 1f) else 0f
                val posZ = -sqrt(max(0f, 1f - pan * pan))

                al.configureSource(source, cached.handle, loop, gain, pan, posZ)
                al.playSource(source)

                incrementBufferRefLocked(cached.handle)
                putActiveChannelLocked(ActiveChannel(channel, source, cached.handle, loop, category, left, right))
                if (!loop) {
                    oneShotActiveCount++
                    ensurePollerStartedLocked()
                    lock.notifyAll()
                }
            } catch (t: Throwable) {
                freeSources.addLast(source)
                handleNativeFailureLocked("play failed on channel $channel", t)
                notifyFinishedImmediate = true
            }
        }

        polledFinishedCopy?.let { arr ->
            for (i in 0 until polledFinishedCount) onFinished(arr[i])
        }
        if (notifyFinishedImmediate) {
            onFinished(channel)
        }
    }

    /**
     * Plays a one-shot UI sound clip scaled by [SoundCategory.UI] gain.
     *
     * Decodes Ogg Vorbis **outside** `synchronized(lock)` on cache miss and
     * caches uploaded OpenAL buffers in the bounded LRU [bufferCache] so
     * repeated UI chimes reuse the native buffer without stalling spatial audio.
     */
    fun playUiSound(ogg: ByteArray, gain: Float = 1f) {
        if (ogg.isEmpty()) return
        val uiScale = categoryGain(SoundCategory.UI).coerceIn(0f, 1f)
        val clampedGain = gain.coerceIn(0f, 1f)
        if (uiScale <= 0f || clampedGain <= 0f) return

        val cacheKey = uiSoundCacheKey(ogg)
        var polledFinishedCount = 0
        var polledFinishedCopy: IntArray? = null
        var polledCallbacks: List<() -> Unit>? = null
        var cachedHit: CachedBuffer? = null

        synchronized(lock) {
            if (shutDown) return
            if (!ensureInitializedLocked()) return
            polledFinishedCount = pollFinishedLocked()
            if (polledFinishedCount > 0) {
                polledFinishedCopy = finishedScratch.copyOf(polledFinishedCount)
            }
            if (finishedCallbacksScratch.isNotEmpty()) {
                polledCallbacks = ArrayList(finishedCallbacksScratch)
                finishedCallbacksScratch.clear()
            }
            cachedHit = bufferCache[cacheKey]
        }

        // Decode Ogg Vorbis completely outside synchronized(lock) on cache miss.
        val decodedPcm: DecodedPcm? = if (cachedHit == null) {
            try {
                decoder.decode(ogg)
            } catch (t: Throwable) {
                if (isNativeLinkError(t)) {
                    synchronized(lock) {
                        handleNativeFailureLocked("stb_vorbis native decode unavailable", t)
                    }
                } else {
                    AppLog.error("sound: Vorbis decode failed for UI sound", t)
                }
                null
            }
        } else {
            null
        }

        if (cachedHit == null && (decodedPcm == null || decodedPcm.frames <= 0)) {
            polledFinishedCopy?.let { arr -> for (i in 0 until polledFinishedCount) onFinished(arr[i]) }
            polledCallbacks?.forEach { runCatching { it() } }
            return
        }

        synchronized(lock) {
            if (shutDown || !initialized || unavailable) return@synchronized

            val cached = bufferCache[cacheKey] ?: run {
                val pcm = decodedPcm ?: return@synchronized
                uploadAndCacheBufferLocked(cacheKey, pcm) ?: return@synchronized
            }

            val source = if (freeSources.isNotEmpty()) freeSources.removeFirst() else -1
            if (source < 0) return@synchronized

            try {
                val scaledGain = (clampedGain * categoryGain(SoundCategory.UI).coerceIn(0f, 1f)).coerceIn(0f, 1f)
                al.configureSource(source, cached.handle, false, scaledGain, 0f, -1f)
                al.playSource(source)

                val id = nextUiChannelId.getAndDecrement()
                incrementBufferRefLocked(cached.handle)
                putActiveChannelLocked(
                    ActiveChannel(
                        channelId = id,
                        source = source,
                        bufferHandle = cached.handle,
                        loop = false,
                        category = SoundCategory.UI,
                        baseLeft = clampedGain,
                        baseRight = clampedGain,
                        notifyFinished = false,
                    ),
                )
                oneShotActiveCount++
                ensurePollerStartedLocked()
                lock.notifyAll()
            } catch (t: Throwable) {
                freeSources.addLast(source)
                handleNativeFailureLocked("playUiSound failed", t)
            }
        }

        polledFinishedCopy?.let { arr ->
            for (i in 0 until polledFinishedCount) onFinished(arr[i])
        }
        polledCallbacks?.forEach { runCatching { it() } }
    }

    /**
     * Plays a non-spatial stereo inventory sound preview on the shared OpenAL Soft device.
     * Respects [SoundCategory.PREVIEW] (master volume/mute) and output device switching.
     * Returns a non-zero channel handle that can be passed to [stopPreview], or `0` if unavailable.
     */
    fun playPreviewPcm(pcm: DecodedPcm, gain: Float = 1f, onComplete: () -> Unit = {}): Int {
        if (pcm.frames <= 0) return 0
        val clampedGain = gain.coerceIn(0f, 1f)
        val previewScale = categoryGain(SoundCategory.PREVIEW).coerceIn(0f, 1f)
        if (clampedGain <= 0f || previewScale <= 0f) return 0

        var polledFinishedCount = 0
        var polledFinishedCopy: IntArray? = null
        var polledCallbacks: List<() -> Unit>? = null
        var assignedId = 0

        synchronized(lock) {
            if (shutDown || !ensureInitializedLocked()) return 0
            polledFinishedCount = pollFinishedLocked()
            if (polledFinishedCount > 0) {
                polledFinishedCopy = finishedScratch.copyOf(polledFinishedCount)
            }
            if (finishedCallbacksScratch.isNotEmpty()) {
                polledCallbacks = ArrayList(finishedCallbacksScratch)
                finishedCallbacksScratch.clear()
            }
            val source = if (freeSources.isNotEmpty()) freeSources.removeFirst() else return@synchronized
            var bufferHandle = 0
            val nativePcm = MemoryUtil.memAllocShort(pcm.samples.size)
            try {
                nativePcm.put(pcm.samples)
                nativePcm.flip()
                bufferHandle = al.genBuffer()
                if (bufferHandle == 0) {
                    freeSources.addLast(source)
                    return@synchronized
                }
                al.bufferDataStereo16(bufferHandle, nativePcm, pcm.sampleRate)
                val scaledGain = (clampedGain * previewScale).coerceIn(0f, 1f)
                al.configureSource(source, bufferHandle, loop = false, gain = scaledGain, posX = 0f, posZ = -1f)
                al.playSource(source)

                evictedPendingDelete.add(bufferHandle)
                incrementBufferRefLocked(bufferHandle)
                val channelId = nextEphemeralChannelId--
                if (nextEphemeralChannelId >= 0) nextEphemeralChannelId = -1
                putActiveChannelLocked(
                    ActiveChannel(
                        channelId = channelId,
                        source = source,
                        bufferHandle = bufferHandle,
                        loop = false,
                        category = SoundCategory.PREVIEW,
                        baseLeft = clampedGain,
                        baseRight = clampedGain,
                        notifyFinished = false,
                        onComplete = onComplete,
                    ),
                )
                oneShotActiveCount++
                ensurePollerStartedLocked()
                lock.notifyAll()
                assignedId = channelId
            } catch (t: Throwable) {
                if (bufferHandle != 0) runCatching { al.deleteBuffer(bufferHandle) }
                freeSources.addLast(source)
                handleNativeFailureLocked("playPreviewPcm failed", t)
            } finally {
                MemoryUtil.memFree(nativePcm)
            }
        }

        polledFinishedCopy?.let { arr -> for (i in 0 until polledFinishedCount) onFinished(arr[i]) }
        polledCallbacks?.forEach { runCatching { it() } }
        return assignedId
    }

    /** Stops an active preview channel started via [playPreviewPcm]. */
    fun stopPreview(channelId: Int) {
        if (channelId == 0) return
        synchronized(lock) {
            stopChannelLocked(channelId)
        }
    }

    /**
     * Opens a dedicated OpenAL Soft streaming source with [bufferCount] pre-allocated
     * reusable buffers and native `AL_GAIN` control for continuous parcel music/media.
     */
    fun openStream(
        initialGain: Float = 1f,
        bufferCount: Int = DEFAULT_STREAM_BUFFER_COUNT,
    ): PcmStreamSink? {
        val count = bufferCount.coerceIn(2, 16)
        synchronized(lock) {
            if (shutDown || !ensureInitializedLocked()) return null
            val handle = OpenAlStreamHandle(initialGain.coerceIn(0f, 1f), count)
            if (!handle.allocateOnCurrentDeviceLocked()) {
                return null
            }
            activeStreams.add(handle)
            return handle
        }
    }

    private inner class OpenAlStreamHandle(
        initialGain: Float,
        private val bufferCount: Int,
    ) : PcmStreamSink {
        private var source: Int = 0
        private var buffers: IntArray = IntArray(0)
        private val freeBuffers = ArrayDeque<Int>(bufferCount)
        private var deviceGen: Int = -1

        @Volatile private var gain: Float = initialGain.coerceIn(0f, 1f)
        @Volatile private var paused: Boolean = false
        @Volatile private var closed: Boolean = false

        fun allocateOnCurrentDeviceLocked(): Boolean {
            releaseHandlesLocked()
            val src = try {
                al.genSource()
            } catch (t: Throwable) {
                handleNativeFailureLocked("stream alGenSources failed", t)
                return false
            }
            if (src == 0) return false
            val bufs = IntArray(bufferCount)
            var created = 0
            try {
                al.configureStreamingSource(src, gain)
                for (i in 0 until bufferCount) {
                    val b = al.genBuffer()
                    if (b == 0) throw IllegalStateException("alGenBuffers returned 0 for stream buffer")
                    bufs[i] = b
                    created++
                }
            } catch (t: Throwable) {
                for (i in 0 until created) runCatching { al.deleteBuffer(bufs[i]) }
                runCatching { al.deleteSource(src) }
                handleNativeFailureLocked("stream buffer allocation failed", t)
                return false
            }
            source = src
            buffers = bufs
            freeBuffers.clear()
            for (b in bufs) freeBuffers.addLast(b)
            deviceGen = deviceGeneration
            return true
        }

        fun detachOnDeviceTeardownLocked() {
            releaseHandlesLocked()
            deviceGen = -1
        }

        private fun releaseHandlesLocked() {
            val src = source
            val bufs = buffers
            source = 0
            buffers = IntArray(0)
            freeBuffers.clear()
            if (src != 0) {
                runCatching {
                    al.stopSource(src)
                    var queued = al.getSourceBuffersQueued(src)
                    while (queued > 0) {
                        al.sourceUnqueueBuffer(src)
                        queued--
                    }
                    al.detachBuffer(src)
                    al.deleteSource(src)
                }
            }
            for (b in bufs) {
                if (b != 0) runCatching { al.deleteBuffer(b) }
            }
        }

        private fun reclaimProcessedLocked() {
            val src = source
            if (src == 0) return
            var processed = runCatching { al.getSourceBuffersProcessed(src) }.getOrDefault(0)
            while (processed > 0) {
                val unqueued = runCatching { al.sourceUnqueueBuffer(src) }.getOrDefault(0)
                if (unqueued != 0) {
                    freeBuffers.addLast(unqueued)
                }
                processed--
            }
        }

        override fun enqueueStereoPcm(pcm: ShortBuffer, sampleRate: Int) {
            if (!pcm.hasRemaining() || sampleRate <= 0) return
            while (!closed) {
                var queuedOk = false
                synchronized(lock) {
                    if (closed || shutDown) return
                    if (!ensureInitializedLocked()) return
                    if (deviceGen != deviceGeneration || source == 0) {
                        if (!allocateOnCurrentDeviceLocked()) return
                    }
                    reclaimProcessedLocked()
                    if (freeBuffers.isNotEmpty()) {
                        val buf = freeBuffers.removeFirst()
                        try {
                            al.bufferDataStereo16(buf, pcm, sampleRate)
                            al.sourceQueueBuffer(source, buf)
                            al.setSourceGain(source, gain)
                            if (!paused && !al.isSourcePlaying(source)) {
                                al.playSource(source)
                            }
                            queuedOk = true
                        } catch (t: Throwable) {
                            freeBuffers.addLast(buf)
                            handleNativeFailureLocked("stream enqueueStereoPcm failed", t)
                            return
                        }
                    }
                }
                if (queuedOk) return
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }

        override fun setGain(gain: Float) {
            val clamped = gain.coerceIn(0f, 1f)
            this.gain = clamped
            synchronized(lock) {
                if (closed || !initialized || unavailable || source == 0 || deviceGen != deviceGeneration) return
                runCatching { al.setSourceGain(source, clamped) }
            }
        }

        override fun setPaused(paused: Boolean) {
            this.paused = paused
            synchronized(lock) {
                if (closed || !initialized || unavailable || source == 0 || deviceGen != deviceGeneration) return
                runCatching {
                    if (paused) al.pauseSource(source) else al.playSource(source)
                }
            }
        }

        override fun drain() {
            val deadline = System.currentTimeMillis() + 5_000L
            while (!closed && !paused && System.currentTimeMillis() < deadline) {
                val stillPlaying = synchronized(lock) {
                    if (closed || !initialized || unavailable || source == 0 || deviceGen != deviceGeneration) {
                        false
                    } else {
                        reclaimProcessedLocked()
                        runCatching { al.isSourcePlaying(source) }.getOrDefault(false)
                    }
                }
                if (!stillPlaying) return
                try {
                    Thread.sleep(15L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }

        override fun stop() {
            synchronized(lock) {
                if (source == 0) return
                runCatching {
                    al.stopSource(source)
                    var queued = al.getSourceBuffersQueued(source)
                    while (queued > 0) {
                        val b = al.sourceUnqueueBuffer(source)
                        if (b != 0) freeBuffers.addLast(b)
                        queued--
                    }
                }
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            synchronized(lock) {
                activeStreams.remove(this)
                releaseHandlesLocked()
            }
        }
    }

    /** Re-applies current [categoryGain] levels to all active OpenAL sources. */
    fun refreshCategoryGains() {
        synchronized(lock) {
            if (!initialized || unavailable || shutDown) return
            var i = 0
            val n = activeSlots.size
            while (i < n) {
                val active = activeSlots[i]
                if (active != null) {
                    val catScale = categoryGain(active.category).coerceIn(0f, 1f)
                    val l = (active.baseLeft.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
                    val r = (active.baseRight.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
                    val gain = max(l, r)
                    val sum = l + r
                    val pan = if (sum > 1e-6f) ((r - l) / sum).coerceIn(-1f, 1f) else 0f
                    val posZ = -sqrt(max(0f, 1f - pan * pan))
                    try {
                        al.updateSourceGainPan(active.source, gain, pan, posZ)
                    } catch (t: Throwable) {
                        handleNativeFailureLocked("refreshCategoryGains failed on channel ${active.channelId}", t)
                        return
                    }
                }
                i++
            }
        }
    }

    override fun setVolume(channel: Int, left: Float, right: Float) {
        synchronized(lock) {
            if (!initialized || unavailable || shutDown) return
            val slotIdx = findActiveSlotLocked(channel)
            if (slotIdx < 0) return
            val active = activeSlots[slotIdx] ?: return
            active.baseLeft = left
            active.baseRight = right
            val catScale = categoryGain(active.category).coerceIn(0f, 1f)
            val l = (left.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
            val r = (right.coerceIn(0f, 1f) * catScale).coerceIn(0f, 1f)
            val gain = max(l, r)
            val sum = l + r
            val pan = if (sum > 1e-6f) ((r - l) / sum).coerceIn(-1f, 1f) else 0f
            val posZ = -sqrt(max(0f, 1f - pan * pan))
            try {
                al.updateSourceGainPan(active.source, gain, pan, posZ)
            } catch (t: Throwable) {
                handleNativeFailureLocked("setVolume failed on channel $channel", t)
            }
        }
    }

    override fun stop(channel: Int) {
        synchronized(lock) {
            stopChannelLocked(channel)
        }
    }

    /**
     * Updates the in-memory target output device (called when `VoicePanel` saves device settings).
     * Reopens the OpenAL device only when the device choice actually changes.
     */
    fun setOutputDevice(deviceName: String?) {
        val normalized = deviceName?.trim()?.takeIf { it.isNotEmpty() }
        var interruptedChannels: IntArray? = null
        var interruptedCallbacks: List<() -> Unit>? = null
        synchronized(lock) {
            if (normalized == desiredOutputDevice) return
            desiredOutputDevice = normalized
            if (shutDown) return
            // Allow retrying on the newly chosen device if a previous device failed.
            if (unavailable) {
                unavailable = false
                failureLogged = false
            }
            if (initialized) {
                if (activeChannelCount > 0) {
                    val arr = IntArray(activeChannelCount)
                    var outIdx = 0
                    val cbs = ArrayList<() -> Unit>()
                    for (slot in activeSlots) {
                        if (slot != null) {
                            if (slot.notifyFinished && outIdx < arr.size) arr[outIdx++] = slot.channelId
                            slot.onComplete?.let { cbs.add(it) }
                        }
                    }
                    if (outIdx > 0) interruptedChannels = arr.copyOf(outIdx)
                    if (cbs.isNotEmpty()) interruptedCallbacks = cbs
                }
                teardownDeviceLocked()
                ensureInitializedLocked()
            }
        }
        interruptedChannels?.forEach { ch -> onFinished(ch) }
        interruptedCallbacks?.forEach { runCatching { it() } }
    }

    /**
     * Plays a synthesized one-shot stereo PCM clip (such as an in-app alert chime)
     * through the shared OpenAL Soft device, context, and source pool without
     * disturbing spatial world channels or creating a second OpenAL context.
     */
    fun playOneShotPcm(clip: DecodedPcm, gain: Float): Boolean {
        if (clip.frames <= 0) return false
        val clampedGain = gain.coerceIn(0f, 1f)
        if (clampedGain <= 0f) return false

        var polledFinishedCount = 0
        var polledFinishedCopy: IntArray? = null
        var started = false

        synchronized(lock) {
            if (shutDown || !ensureInitializedLocked()) return false

            polledFinishedCount = pollFinishedLocked()
            if (polledFinishedCount > 0) {
                polledFinishedCopy = finishedScratch.copyOf(polledFinishedCount)
            }

            val source = if (freeSources.isNotEmpty()) freeSources.removeFirst() else return@synchronized
            var bufferHandle = 0
            try {
                bufferHandle = al.genBuffer()
                if (bufferHandle == 0) {
                    freeSources.addLast(source)
                    return@synchronized
                }
                al.bufferDataFromStereoPcm(bufferHandle, clip.samples, clip.sampleRate)
                al.configureSource(source, bufferHandle, loop = false, gain = clampedGain, posX = 0f, posZ = -1f)
                al.playSource(source)

                // Mark buffer as ephemeral so decrementBufferRefLocked deletes it once playback finishes.
                evictedPendingDelete.add(bufferHandle)
                incrementBufferRefLocked(bufferHandle)
                val channelId = nextEphemeralChannelId--
                if (nextEphemeralChannelId >= 0) nextEphemeralChannelId = -1
                putActiveChannelLocked(
                    ActiveChannel(
                        channelId = channelId,
                        source = source,
                        bufferHandle = bufferHandle,
                        loop = false,
                        category = SoundCategory.UI,
                        baseLeft = clampedGain,
                        baseRight = clampedGain,
                        notifyFinished = false,
                    ),
                )
                oneShotActiveCount++
                ensurePollerStartedLocked()
                lock.notifyAll()
                started = true
            } catch (t: Throwable) {
                if (bufferHandle != 0) runCatching { al.deleteBuffer(bufferHandle) }
                freeSources.addLast(source)
                handleNativeFailureLocked("playOneShotPcm failed", t)
            }
        }

        polledFinishedCopy?.let { arr ->
            for (i in 0 until polledFinishedCount) onFinished(arr[i])
        }
        return started
    }

    /** Polls active one-shot sources and notifies [onFinished] for any that have completed. */
    fun pollFinished() {
        var count = 0
        var copy: IntArray? = null
        var callbacks: List<() -> Unit>? = null
        synchronized(lock) {
            if (!initialized || unavailable || oneShotActiveCount == 0) return
            count = pollFinishedLocked()
            if (count > 0) {
                copy = finishedScratch.copyOf(count)
            }
            if (finishedCallbacksScratch.isNotEmpty()) {
                callbacks = ArrayList(finishedCallbacksScratch)
                finishedCallbacksScratch.clear()
            }
        }
        copy?.let { arr ->
            for (i in 0 until count) onFinished(arr[i])
        }
        callbacks?.forEach { runCatching { it() } }
    }

    /** Stops all active sources, deletes all cached buffers, and destroys the OpenAL context/device. */
    fun shutdown() {
        val threadToJoin: Thread?
        synchronized(lock) {
            shutDown = true
            pollerRunning = false
            threadToJoin = pollerThread
            pollerThread = null
            teardownDeviceLocked()
            lock.notifyAll()
        }
        if (threadToJoin != null && threadToJoin !== Thread.currentThread()) {
            runCatching { threadToJoin.join(500) }
        }
    }

    private fun ensureInitializedLocked(): Boolean {
        if (initialized) return true
        if (unavailable || shutDown) return false
        var dev = 0L
        var ctx = 0L
        try {
            val available = runCatching { al.enumerateOutputDevices() }.getOrElse { emptyList() }
            val resolution = resolveOpenAlDeviceName(desiredOutputDevice, available)
            if (resolution.fallbackUsed) {
                AppLog.info(
                    "sound: OpenAL device '$desiredOutputDevice' not found in $available; falling back to system default",
                )
            }
            dev = al.openDevice(resolution.resolvedName)
            if (dev == 0L && resolution.resolvedName != null) {
                AppLog.info(
                    "sound: failed to open OpenAL device '${resolution.resolvedName}'; retrying system default",
                )
                dev = al.openDevice(null)
            }
            if (dev == 0L) {
                throw IllegalStateException("alcOpenDevice returned NULL (no audio output device available)")
            }
            ctx = al.createContext(dev)
            if (ctx == 0L) {
                throw IllegalStateException("alcCreateContext returned NULL")
            }
            if (!al.makeContextCurrent(dev, ctx)) {
                throw IllegalStateException("alcMakeContextCurrent returned false")
            }

            allSources.clear()
            freeSources.clear()
            for (i in 0 until sourcePoolSize) {
                val src = al.genSource()
                if (src != 0) {
                    allSources.add(src)
                    freeSources.addLast(src)
                }
            }
            if (allSources.isEmpty()) {
                throw IllegalStateException("alGenSources returned no valid sources")
            }

            deviceHandle = dev
            contextHandle = ctx
            initialized = true
            return true
        } catch (t: Throwable) {
            if (ctx != 0L) runCatching { al.destroyContext(ctx) }
            if (dev != 0L) runCatching { al.closeDevice(dev) }
            handleNativeFailureLocked("OpenAL initialization failed", t)
            return false
        }
    }

    private fun getOrUploadBufferLocked(soundId: Uuid, ogg: ByteArray): CachedBuffer? {
        bufferCache[soundId]?.let { return it }
        val pcm = try {
            decoder.decode(ogg)
        } catch (t: Throwable) {
            if (isNativeLinkError(t)) {
                handleNativeFailureLocked("stb_vorbis native decode unavailable", t)
            } else {
                AppLog.error("sound: Vorbis decode failed for $soundId", t)
            }
            return null
        }
        if (pcm.frames <= 0) return null
        return uploadAndCacheBufferLocked(soundId, pcm)
    }

    private fun uploadAndCacheBufferLocked(cacheKey: Uuid, pcm: DecodedPcm): CachedBuffer? {
        return try {
            val handle = al.genBuffer()
            if (handle == 0) {
                AppLog.error("sound: alGenBuffers returned 0 for $cacheKey", IllegalStateException("alGenBuffers returned 0"))
                return null
            }
            al.bufferDataFromStereoPcm(handle, pcm.samples, pcm.sampleRate)
            val byteSize = pcm.frames.toLong() * 2L // 16-bit mono PCM in native OpenAL memory
            val entry = CachedBuffer(handle, byteSize, pcm.sampleRate, pcm.frames)
            bufferCache[cacheKey] = entry
            cacheBytes += byteSize
            evictBuffersLocked(protectKey = cacheKey)
            entry
        } catch (t: Throwable) {
            handleNativeFailureLocked("OpenAL buffer upload failed for $cacheKey", t)
            null
        }
    }

    private fun evictBuffersLocked(protectKey: Uuid) {
        if (cacheBytes <= maxCacheBytes) return
        val iter = bufferCache.entries.iterator()
        while (cacheBytes > maxCacheBytes && iter.hasNext()) {
            val entry = iter.next()
            if (entry.key == protectKey) continue
            val buf = entry.value
            iter.remove()
            cacheBytes -= buf.byteSize
            val refs = bufferRefCount[buf.handle] ?: 0
            if (refs <= 0) {
                runCatching { al.deleteBuffer(buf.handle) }
            } else {
                evictedPendingDelete.add(buf.handle)
            }
        }
    }

    private fun stopChannelLocked(channel: Int) {
        val slotIdx = findActiveSlotLocked(channel)
        if (slotIdx < 0) return
        val active = activeSlots[slotIdx] ?: return
        activeSlots[slotIdx] = null
        activeChannelCount = max(0, activeChannelCount - 1)
        if (!active.loop) {
            oneShotActiveCount = max(0, oneShotActiveCount - 1)
        }
        runCatching {
            al.stopSource(active.source)
            al.detachBuffer(active.source)
        }
        decrementBufferRefLocked(active.bufferHandle)
        freeSources.addLast(active.source)
    }

    private fun pollFinishedLocked(): Int {
        if (oneShotActiveCount == 0 || activeChannelCount == 0) return 0
        var count = 0
        var i = 0
        val n = activeSlots.size
        while (i < n) {
            val active = activeSlots[i]
            if (active != null && !active.loop) {
                val playing = try {
                    al.isSourcePlaying(active.source)
                } catch (t: Throwable) {
                    handleNativeFailureLocked("isSourcePlaying failed on channel ${active.channelId}", t)
                    false
                }
                if (!playing) {
                    activeSlots[i] = null
                    activeChannelCount = max(0, activeChannelCount - 1)
                    oneShotActiveCount = max(0, oneShotActiveCount - 1)
                    runCatching { al.detachBuffer(active.source) }
                    decrementBufferRefLocked(active.bufferHandle)
                    freeSources.addLast(active.source)
                    if (active.notifyFinished && count < finishedScratch.size) {
                        finishedScratch[count++] = active.channelId
                    }
                    active.onComplete?.let { finishedCallbacksScratch.add(it) }
                }
            }
            i++
        }
        return count
    }

    private fun incrementBufferRefLocked(handle: Int) {
        bufferRefCount[handle] = (bufferRefCount[handle] ?: 0) + 1
    }

    private fun decrementBufferRefLocked(handle: Int) {
        val next = (bufferRefCount[handle] ?: 0) - 1
        if (next <= 0) {
            bufferRefCount.remove(handle)
            if (evictedPendingDelete.remove(handle)) {
                runCatching { al.deleteBuffer(handle) }
            }
        } else {
            bufferRefCount[handle] = next
        }
    }

    private fun teardownDeviceLocked() {
        var i = 0
        val n = activeSlots.size
        while (i < n) {
            val active = activeSlots[i]
            if (active != null) {
                runCatching {
                    al.stopSource(active.source)
                    al.detachBuffer(active.source)
                }
                activeSlots[i] = null
            }
            i++
        }
        activeChannelCount = 0
        oneShotActiveCount = 0

        for (stream in activeStreams) {
            stream.detachOnDeviceTeardownLocked()
        }
        if (shutDown) {
            activeStreams.clear()
        }
        deviceGeneration++

        for (src in allSources) {
            runCatching { al.deleteSource(src) }
        }
        allSources.clear()
        freeSources.clear()

        for (buf in bufferCache.values) {
            runCatching { al.deleteBuffer(buf.handle) }
        }
        bufferCache.clear()
        cacheBytes = 0L

        for (handle in evictedPendingDelete) {
            runCatching { al.deleteBuffer(handle) }
        }
        evictedPendingDelete.clear()
        bufferRefCount.clear()

        if (contextHandle != 0L) {
            runCatching { al.destroyContext(contextHandle) }
            contextHandle = 0L
        }
        if (deviceHandle != 0L) {
            runCatching { al.closeDevice(deviceHandle) }
            deviceHandle = 0L
        }
        initialized = false
    }

    private fun ensurePollerStartedLocked() {
        if (pollerThread != null || shutDown) return
        pollerRunning = true
        val t = Thread({ runPollerLoop() }, "linkpoint-openal-reaper")
        t.isDaemon = true
        pollerThread = t
        t.start()
    }

    private fun runPollerLoop() {
        while (true) {
            var count = 0
            var copy: IntArray? = null
            var callbacks: List<() -> Unit>? = null
            synchronized(lock) {
                while (pollerRunning && !shutDown && oneShotActiveCount == 0) {
                    try {
                        lock.wait()
                    } catch (_: InterruptedException) {
                        if (!pollerRunning || shutDown) return
                    }
                }
                if (!pollerRunning || shutDown) return
                count = pollFinishedLocked()
                if (count > 0) {
                    copy = finishedScratch.copyOf(count)
                }
                if (finishedCallbacksScratch.isNotEmpty()) {
                    callbacks = ArrayList(finishedCallbacksScratch)
                    finishedCallbacksScratch.clear()
                }
            }
            copy?.let { arr ->
                for (i in 0 until count) onFinished(arr[i])
            }
            callbacks?.forEach { runCatching { it() } }
            synchronized(lock) {
                if (!pollerRunning || shutDown) return
                if (oneShotActiveCount > 0) {
                    try {
                        lock.wait(pollIntervalMs)
                    } catch (_: InterruptedException) {
                        if (!pollerRunning || shutDown) return
                    }
                }
            }
        }
    }

    private fun isNativeLinkError(t: Throwable): Boolean =
        t is UnsatisfiedLinkError || t is NoClassDefFoundError || t is ExceptionInInitializerError

    private fun handleNativeFailureLocked(context: String, t: Throwable) {
        unavailable = true
        if (!failureLogged) {
            failureLogged = true
            AppLog.error("sound: $context; spatial audio disabled for current device", t)
        }
    }
}
