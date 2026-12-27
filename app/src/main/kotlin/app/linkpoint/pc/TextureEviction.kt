package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.image.TextureData
import kotlin.math.max
import kotlin.math.min

/**
 * GPU texture memory eviction (design §6; mirror cycle 8).
 *
 * This is the Windows shell-side mirror of the Android trunk's
 * `TextureEviction.kt` (Linkpoint-Android remote main 158606e0, sessions
 * 231/232/233): the same policy, the same budget default, the same byte
 * accounting, the same diagnostics — expressed for the bridge app's
 * forward-GL renderer instead of Filament.
 *
 * The official viewer does NOT evict whole textures under pressure: it
 * raises discard levels (mip shedding via `LLImageGL::scaleDown()`,
 * driven by virtual size / on-screen state / `sDesiredDiscardBias`;
 * `llviewertexture.cpp:3035`, `llviewertexturelist.cpp:901` at
 * cf58687). The trunk uploads each texture as one immutable texture
 * with its full RGBA8 mip chain, so it has no re-upload-at-lower-
 * discard path — whole-texture eviction under a byte budget is the
 * trunk's translation, an explicit deviation from the viewer mechanism,
 * recorded here rather than silently copied. Byte accounting is exact:
 * a texture's GPU bytes are the sum of its mip-level byte sizes (the
 * trunk's `TextureData.levels` are RGBA8, so this IS the viewer's
 * `getMipBytes` sum).
 *
 * Policy: on upload, if the projected total exceeds the budget, evict
 * least-recently-used textures first, oldest `lastUsedFrame` first,
 * until under budget. A texture used this frame is never evicted (it
 * is on screen now). A single texture larger than the whole budget is
 * still admitted — the viewer likewise never refuses a texture, it
 * only sheds mips — after evicting everything else eligible. The
 * viewer keeps last-used timestamps (`LLImageGL::mLastBindTime`,
 * `LLViewerTexture::mLastReferencedTimer`) but does NOT sort by them
 * for eviction; the trunk DOES use last-used order, because
 * whole-texture eviction has no virtual-size signal to sort by instead.
 *
 * Traps NOT copied (from the Android landing record):
 * - Do NOT implement the viewer's discard-level mip shedding as if it
 *   were whole-texture eviction — the two mechanisms are different,
 *   and this file is the whole-texture one.
 * - `llviewertexturemanager.cpp` does NOT exist (header-only static
 *   interface in `llviewertexture.h:619`); do not cite it.
 * - `setCachedRawImage` does not exist at cf58687.
 * - No generic object-count cap (the viewer has none).
 * - Rigged volumes are NOT excluded from culling (dynamic
 *   LastAnimExtents bounds instead) — recorded here because the design
 *   §6 LOD text once said otherwise; it is not this chunk's work
 *   (LOD policy landed in mirror cycle 13: MeshLod.kt +
 *   MeshLodFetcher.kt + SceneRenderer wiring).
 *
 * NOT in this chunk (later chunks): the lazy-flush shape (a
 * pressure-independent 30 s unreferenced-eviction trigger would
 * re-fetch on re-entry and needs its own call), fetch priority by
 * virtual size (the fetcher has no per-face pixel area). The
 * 2-uploads-per-frame cap ([TextureEviction.DEFAULT_MAX_UPLOADS_PER_FRAME])
 * is now active via `GpuTextureStore.canUpload()` and enforced in
 * `SceneRenderer.glTexture` so texture arrival bursts do not stall a
 * single frame.
 * LOD policy is NOT in this list any more: it landed in mirror cycle
 * 13 (`MeshLod` resolver + `MeshLodFetcher` + `SceneRenderer`
 * mesh-cache keyed by (asset, LOD)).
 */
object TextureEviction {
    /**
     * Trunk default budget, 256 MiB. NOT a viewer value: the viewer's
     * autodetect formula is `budget = max(1024, VRAM / 2)` MB with a
     * 768 MB floor (`llviewertexture.cpp:483`), and the trunk has no
     * GPU VRAM detection to feed it. Recorded as tunable (a `Prefs`
     * key), not hard-wired as parity.
     */
    const val DEFAULT_BUDGET_BYTES: Long = 256L * 1024 * 1024

    /** Default per-frame cap on new GPU texture uploads to prevent frame stalls during bursts. */
    const val DEFAULT_MAX_UPLOADS_PER_FRAME: Int = 2

    /** One uploaded texture as the policy sees it. */
    class Entry(val id: Uuid, val bytes: Long, val lastUsedFrame: Long)

    /**
     * Victims to evict, oldest-used first, so that admitting
     * [incomingBytes] keeps the total at or under [budgetBytes].
     * Entries in [usedThisFrame] are never returned. Returns an empty
     * list when the projected total is already within budget. When the
     * incoming texture alone exceeds the budget, every eligible entry
     * is returned and the texture is still admitted (see the object
     * doc).
     */
    fun selectVictims(
        entries: List<Entry>,
        incomingBytes: Long,
        budgetBytes: Long,
        usedThisFrame: Set<Uuid>,
    ): List<Uuid> {
        var over = entries.sumOf { it.bytes } + incomingBytes - budgetBytes
        if (over <= 0) return emptyList()
        val victims = ArrayList<Uuid>()
        // sortedBy is stable: equal lastUsedFrame keeps insertion order, so the choice is deterministic.
        for (e in entries.sortedBy { it.lastUsedFrame }) {
            if (over <= 0) break
            if (e.id in usedThisFrame) continue
            victims += e.id
            over -= e.bytes
        }
        return victims
    }

    /** Exact GPU bytes of an uploaded texture: the sum of its RGBA8 mip levels. */
    fun gpuBytes(data: TextureData): Long = data.levels.sumOf { it.size.toLong() }

    /**
     * The viewer's budget formula (`LLViewerTexture::updateClass`,
     * `llviewertexture.cpp:483`): `budget = (max_vram_budget == 0 ?
     * llmax(1024, gGLManager.mVRAM / tex_vram_divisor) :
     * max_vram_budget)`, where `RenderMaxVRAMBudget` is the
     * `settings.xml` U32 (0 = autodetect) and the divisor's code
     * fallback is 2. All values in MiB. The trunk does NOT use this
     * formula for its own budget (no VRAM detection) — it is pinned
     * here so the shell can report what the viewer would budget on
     * the same hardware, and so the deviation stays visible.
     */
    fun viewerBudgetMb(vramMb: Long, maxVramBudgetMb: Long): Long =
        if (maxVramBudgetMb == 0L) max(1024L, vramMb / 2) else maxVramBudgetMb

    /**
     * The viewer's eviction target (`llviewertexture.cpp:483`):
     * `target = llmax(llmin(budget - 512, budget * 0.8),
     * MIN_VRAM_BUDGET = 768)`, in MiB. Integer arithmetic: the
     * `budget * 0.8` term is `budget * 4 / 5`.
     */
    fun viewerTargetMb(budgetMb: Long): Long =
        max(min(budgetMb - 512, budgetMb * 4 / 5), 768L)

    /**
     * Resolve the default GPU texture budget in bytes for this desktop host
     * via [PcRenderMemoryBudget], replacing the static 256 MiB cap on hosts
     * with detected physical RAM while keeping [DEFAULT_BUDGET_BYTES] as the
     * baseline fallback.
     */
    fun resolveHostBudgetBytes(
        requestedMb: Int = PcRenderMemoryBudget.REFERENCE_HIGH_VRAM_BUDGET_MB,
        profile: HostMemoryProfile = PcRenderMemoryBudget.probeHostMemory(),
    ): Long = PcRenderMemoryBudget.effectiveVramBudgetMb(requestedMb, profile).toLong() * PcRenderMemoryBudget.BYTES_PER_MIB
}

/**
 * Host physical RAM and JVM heap capability snapshot for desktop budget resolution
 * (modeled on Linkpoint-Android `DeviceMemoryProfile` in `RenderMemoryBudget.kt`).
 */
data class HostMemoryProfile(
    val totalPhysicalRamBytes: Long,
    val isLowRamHost: Boolean = false,
    val maxJavaHeapBytes: Long = Runtime.getRuntime().maxMemory(),
) {
    val totalPhysicalRamMb: Int
        get() = (totalPhysicalRamBytes / PcRenderMemoryBudget.BYTES_PER_MIB).toInt().coerceAtLeast(0)
}

/**
 * Proportional GPU geometry cache entry and byte ceilings derived from the host RAM budget
 * (modeled on Linkpoint-Android `MemoryBudgetProfile` / `RenderMemoryBudget.kt`).
 */
data class GeometryCacheBudget(
    val textureBudgetBytes: Long,
    val primMaxEntries: Int,
    val primMaxBytes: Long,
    val meshMaxEntries: Int,
    val meshMaxBytes: Long,
    val sculptMaxEntries: Int,
    val sculptMaxBytes: Long,
)

/**
 * Host RAM-aware GPU texture and geometry budget resolver (modeled on
 * Linkpoint-Android `RenderMemoryBudget.kt:36-160`).
 */
object PcRenderMemoryBudget {
    const val MIN_VRAM_BUDGET_MB: Int = 64
    const val MAX_VRAM_BUDGET_MB: Int = 1024
    const val DEFAULT_VRAM_BUDGET_MB: Int = 256
    const val REFERENCE_HIGH_VRAM_BUDGET_MB: Int = 512
    const val HIGH_END_HEAP_THRESHOLD_BYTES: Long = 512L * 1024L * 1024L

    /**
     * Default prim geometry cache entry limit: exceeds
     * [PcRenderOptimization.MAX_DRAWN_OBJECTS] (2,500) plus HUD attachments
     * and avatar/tree marker shapes.
     */
    const val DEFAULT_PRIM_CACHE_CAPACITY: Int = 3072

    const val BYTES_PER_KIB: Long = 1024L
    const val BYTES_PER_MIB: Long = 1024L * 1024L

    internal const val RAM_CLASS_2GB_MAX_MB: Long = 2304L
    internal const val RAM_CLASS_3GB_MAX_MB: Long = 3328L
    internal const val RAM_CLASS_4GB_MAX_MB: Long = 4608L
    internal const val RAM_CLASS_6GB_MAX_MB: Long = 6656L

    /** Probe physical host RAM via `OperatingSystemMXBean` when available on JVM, falling back to `0L`. */
    fun probeHostMemory(): HostMemoryProfile {
        val maxHeap = Runtime.getRuntime().maxMemory().coerceAtLeast(0L)
        val totalRam = runCatching {
            val bean = java.lang.management.ManagementFactory.getOperatingSystemMXBean()
            val m = bean.javaClass.methods.firstOrNull {
                (it.name == "getTotalMemorySize" || it.name == "getTotalPhysicalMemorySize") && it.parameterCount == 0
            }
            (m?.invoke(bean) as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
        }.getOrDefault(0L)
        val lowRam = totalRam in 1L..(RAM_CLASS_2GB_MAX_MB * BYTES_PER_MIB)
        return HostMemoryProfile(
            totalPhysicalRamBytes = totalRam,
            isLowRamHost = lowRam,
            maxJavaHeapBytes = maxHeap,
        )
    }

    /** Safe Java-heap-derived VRAM ceiling (40% of [maxJavaHeapBytes], floored at [MIN_VRAM_BUDGET_MB]). */
    internal fun heapVramCeilingMb(maxJavaHeapBytes: Long): Int =
        (maxJavaHeapBytes / BYTES_PER_MIB * 2L / 5L).toInt().coerceAtLeast(MIN_VRAM_BUDGET_MB)

    /** Safe effective VRAM budget ceiling (in MiB) derived from physical host RAM. */
    fun physicalRamCeilingMb(
        totalPhysicalRamBytes: Long,
        isLowRamHost: Boolean = false,
    ): Int {
        val ramMb = (totalPhysicalRamBytes / BYTES_PER_MIB).coerceAtLeast(0L)
        if (ramMb <= 0L) return if (isLowRamHost) 128 else MAX_VRAM_BUDGET_MB
        val tierCap = when {
            ramMb <= RAM_CLASS_2GB_MAX_MB -> if (isLowRamHost) 96 else 128
            ramMb <= RAM_CLASS_3GB_MAX_MB -> 192
            ramMb <= RAM_CLASS_4GB_MAX_MB -> 256
            ramMb <= RAM_CLASS_6GB_MAX_MB -> 768
            else -> MAX_VRAM_BUDGET_MB
        }
        return if (isLowRamHost) min(tierCap, 128) else tierCap
    }

    /** Resolve the effective GPU texture VRAM budget in MiB (`64..1024`). */
    fun effectiveVramBudgetMb(
        requestedMb: Int = REFERENCE_HIGH_VRAM_BUDGET_MB,
        memoryProfile: HostMemoryProfile? = null,
    ): Int {
        val clamped = requestedMb.coerceIn(MIN_VRAM_BUDGET_MB, MAX_VRAM_BUDGET_MB)
        val rawHeapBytes = memoryProfile?.maxJavaHeapBytes ?: Runtime.getRuntime().maxMemory()
        val safeHeapBytes = if (rawHeapBytes > 0L) rawHeapBytes else HIGH_END_HEAP_THRESHOLD_BYTES
        val heapCapMb = heapVramCeilingMb(safeHeapBytes)
        val ceilingMb = if (memoryProfile != null && memoryProfile.totalPhysicalRamBytes > 0L) {
            val ramCapMb = physicalRamCeilingMb(
                totalPhysicalRamBytes = memoryProfile.totalPhysicalRamBytes,
                isLowRamHost = memoryProfile.isLowRamHost,
            )
            if (safeHeapBytes < HIGH_END_HEAP_THRESHOLD_BYTES) {
                min(heapCapMb, ramCapMb)
            } else {
                ramCapMb
            }
        } else {
            if (memoryProfile?.isLowRamHost == true) min(heapCapMb, 128) else heapCapMb
        }
        return clamped.coerceAtMost(ceilingMb.coerceAtLeast(MIN_VRAM_BUDGET_MB))
    }

    /**
     * Resolve proportional GPU texture + prim/mesh/sculpt LRU geometry cache budgets
     * from the host's physical RAM and JVM heap.
     */
    fun resolveGeometryBudget(
        requestedVramMb: Int = REFERENCE_HIGH_VRAM_BUDGET_MB,
        memoryProfile: HostMemoryProfile = probeHostMemory(),
    ): GeometryCacheBudget {
        val vramMb = effectiveVramBudgetMb(requestedVramMb, memoryProfile)
        val scale = vramMb.toFloat() / REFERENCE_HIGH_VRAM_BUDGET_MB.toFloat()
        val primEntries = (DEFAULT_PRIM_CACHE_CAPACITY * scale).toInt().coerceIn(512, DEFAULT_PRIM_CACHE_CAPACITY * 2)
        val primBytes = (48L * BYTES_PER_MIB * scale).toLong().coerceIn(12L * BYTES_PER_MIB, 96L * BYTES_PER_MIB)
        val meshEntries = (1024 * scale).toInt().coerceIn(192, 2048)
        val meshBytes = (128L * BYTES_PER_MIB * scale).toLong().coerceIn(24L * BYTES_PER_MIB, 256L * BYTES_PER_MIB)
        val sculptEntries = (256 * scale).toInt().coerceIn(64, 512)
        val sculptBytes = (24L * BYTES_PER_MIB * scale).toLong().coerceIn(6L * BYTES_PER_MIB, 48L * BYTES_PER_MIB)
        return GeometryCacheBudget(
            textureBudgetBytes = vramMb.toLong() * BYTES_PER_MIB,
            primMaxEntries = primEntries,
            primMaxBytes = primBytes,
            meshMaxEntries = meshEntries,
            meshMaxBytes = meshBytes,
            sculptMaxEntries = sculptEntries,
            sculptMaxBytes = sculptBytes,
        )
    }
}

/**
 * Access-order LRU cache for GPU geometry face lists with dual entry-count and estimated-byte
 * caps plus deferred active-set retirement (modeled on Linkpoint-Android
 * `BoundedGpuGeometryCache` in `BoundedRenderCaches.kt:279-320`).
 *
 * Evicted faces move into [pendingRetirement] rather than deleting GL buffers mid-draw; the
 * renderer calls [sweepPending] on the OpenGL render thread after frame draw completes so no
 * buffer bound during the frame is ever deleted prematurely.
 */
class BoundedGpuGeometryCache<K, F>(
    maxEntries: Int,
    maxEstimatedBytes: Long,
    private val onEvictKey: ((K) -> Unit)? = null,
    private val estimateFaceBytes: (F) -> Long,
) {
    private data class Entry<F>(
        val faces: List<F>,
        val estimatedBytes: Long,
    )

    var maxEntries: Int = maxEntries.coerceAtLeast(1)
        private set
    var maxEstimatedBytes: Long = maxEstimatedBytes.coerceAtLeast(1L)
        private set

    private val lru = LinkedHashMap<K, Entry<F>>(64, 0.75f, true)
    private val pendingRetirement: MutableSet<F> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    var totalEstimatedBytes: Long = 0L
        private set
    var evictionCount: Long = 0L
        private set

    val size: Int get() = lru.size
    val pendingRetirementCount: Int get() = pendingRetirement.size

    operator fun get(key: K): List<F>? = lru[key]?.faces

    inline fun getOrPut(key: K, upload: () -> List<F>?): List<F>? {
        get(key)?.let { return it }
        val uploaded = upload() ?: return null
        if (uploaded.isNotEmpty()) {
            put(key, uploaded)
        }
        return uploaded
    }

    fun put(key: K, faces: List<F>) {
        val previous = lru.remove(key)
        if (previous != null) {
            totalEstimatedBytes = (totalEstimatedBytes - previous.estimatedBytes).coerceAtLeast(0L)
            if (previous.faces !== faces) {
                pendingRetirement.addAll(previous.faces)
            }
        }
        for (f in faces) {
            pendingRetirement.remove(f)
        }
        val bytes = faces.sumOf { estimateFaceBytes(it).coerceAtLeast(0L) }
        lru[key] = Entry(faces, bytes)
        totalEstimatedBytes += bytes
        evictToLimits(protectedKey = key, entryLimit = maxEntries, byteLimit = maxEstimatedBytes)
    }

    fun updateLimits(newMaxEntries: Int, newMaxEstimatedBytes: Long) {
        maxEntries = newMaxEntries.coerceAtLeast(1)
        maxEstimatedBytes = newMaxEstimatedBytes.coerceAtLeast(1L)
        evictToLimits(protectedKey = null, entryLimit = maxEntries, byteLimit = maxEstimatedBytes)
    }

    /**
     * Retire cached entries under memory pressure or on region teleports.
     * When [aggressive] is true, every entry not referenced by [activeFaces] is queued for retirement.
     */
    fun trim(aggressive: Boolean, activeFaces: Set<F>) {
        if (lru.isEmpty()) return
        if (aggressive) {
            val it = lru.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val hasActive = activeFaces.isNotEmpty() && entry.value.faces.any { it in activeFaces }
                if (!hasActive) {
                    totalEstimatedBytes = (totalEstimatedBytes - entry.value.estimatedBytes).coerceAtLeast(0L)
                    pendingRetirement.addAll(entry.value.faces)
                    val evictedKey = entry.key
                    it.remove()
                    evictionCount++
                    onEvictKey?.invoke(evictedKey)
                }
            }
        } else {
            evictToLimits(
                protectedKey = null,
                entryLimit = (maxEntries / 2).coerceAtLeast(1),
                byteLimit = (maxEstimatedBytes / 2L).coerceAtLeast(1L),
            )
        }
    }

    /**
     * Destroy every face in [pendingRetirement] that is neither in [activeFaces] nor currently
     * resident in [lru]. Must be called on the OpenGL render thread after frame draw completes.
     */
    fun sweepPending(activeFaces: Set<F>, destroyFace: (F) -> Unit): Int {
        if (pendingRetirement.isEmpty()) return 0
        val stillCached: MutableSet<F> =
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        for (entry in lru.values) {
            stillCached.addAll(entry.faces)
        }
        var destroyed = 0
        val it = pendingRetirement.iterator()
        while (it.hasNext()) {
            val face = it.next()
            if (face in stillCached) {
                it.remove()
                continue
            }
            if (face in activeFaces) continue
            it.remove()
            destroyFace(face)
            destroyed++
        }
        return destroyed
    }

    /** Drop all entries and pending retirements WITHOUT deleting GL handles (context rebuild). */
    fun clearWithoutDelete() {
        lru.clear()
        pendingRetirement.clear()
        totalEstimatedBytes = 0L
    }

    /** Destroy all resident and pending faces on the GL thread, then clear. */
    fun destroyAll(destroyFace: (F) -> Unit): Int {
        val allFaces: MutableSet<F> =
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        for (entry in lru.values) allFaces.addAll(entry.faces)
        allFaces.addAll(pendingRetirement)
        lru.clear()
        pendingRetirement.clear()
        totalEstimatedBytes = 0L
        for (f in allFaces) destroyFace(f)
        return allFaces.size
    }

    private fun evictToLimits(protectedKey: K?, entryLimit: Int, byteLimit: Long) {
        if (lru.isEmpty()) return
        val it = lru.entries.iterator()
        while (it.hasNext() && (lru.size > entryLimit || totalEstimatedBytes > byteLimit)) {
            val entry = it.next()
            if (protectedKey != null && entry.key == protectedKey && lru.size == 1) break
            if (protectedKey != null && entry.key == protectedKey) continue
            totalEstimatedBytes = (totalEstimatedBytes - entry.value.estimatedBytes).coerceAtLeast(0L)
            pendingRetirement.addAll(entry.value.faces)
            val evictedKey = entry.key
            it.remove()
            evictionCount++
            onEvictKey?.invoke(evictedKey)
        }
    }
}

/**
 * The bridge renderer's uploaded-texture store: the `GpuTextures`
 * half of the Android landing, for forward GL instead of Filament.
 * Holds the GL texture handle per asset id plus the accounting the
 * policy needs (bytes, last-used frame, used-this-frame set), and
 * evicts through [TextureEviction] before a new upload is recorded.
 *
 * Render thread only: [onDelete] runs `glDeleteTextures` on the
 * evicted handle, so every call must happen with the GL context
 * current (in practice, from `SceneRenderer.glTexture` / `init`).
 * White / terrain-composition / layer-fallback textures are NOT in
 * this store — they are renderer-owned, never fetched, never evicted.
 * [clear] drops the maps without deleting GL handles: it is the
 * context-rebuild path (`SceneRenderer.init`), where the old handles
 * are already meaningless. [destroy] deletes every handle first.
 */
class GpuTextureStore(
    private val budgetBytes: Long = TextureEviction.DEFAULT_BUDGET_BYTES,
    private val maxUploadsPerFrame: Int = TextureEviction.DEFAULT_MAX_UPLOADS_PER_FRAME,
    private val onDelete: (Int) -> Unit = {},
) {
    /**
     * Insertion order preserves admission order so [TextureEviction.selectVictims]'s
     * stable sort breaks equal `lastUsedFrame` ties deterministically without a
     * separate sequence map. Re-admitting an existing key in [record] removes and
     * re-inserts it to move it to the back of admission order.
     */
    private val ids = LinkedHashMap<Uuid, Int>()
    private val bytes = HashMap<Uuid, Long>()
    /**
     * The fetched texture width remembered at upload (design §6, E-3
     * material pass, mirror cycle 31): the fetcher releases decoded
     * pixels after upload, so the width lives here — the spot-projector
     * pass needs it for `PROJECTOR_LOD` = log2(width) (the Android
     * `GpuTextures` remembers it the same way, session 246). A texture
     * recorded without a width carries none — the bound resolve treats
     * that as not resident, never as width 0.
     */
    private val widths = HashMap<Uuid, Int>()
    /**
     * Whether the fetched texture carries an alpha channel, remembered at
     * upload alongside [widths] so resident GPU textures never need to
     * query the texture fetcher after decoded pixels are released.
     */
    private val alphas = HashMap<Uuid, Boolean>()
    private val lastUsed = HashMap<Uuid, Long>()
    private val usedThisFrame = HashSet<Uuid>()
    private var frame = 0L
    private var bytesUsed = 0L
    private var uploadsThisFrame = 0

    /** Uploaded textures currently held, for diagnostics. */
    val textureCount: Int get() = ids.size
    /** Exact GPU bytes currently held (sum of the uploaded mip chains). */
    val textureBytesUsed: Long get() = bytesUsed
    /** Frames seen (advanced by [beginFrame]); the policy's clock. */
    val frameCount: Long get() = frame

    /** True while another new texture upload is permitted in the current frame. */
    fun canUpload(): Boolean = uploadsThisFrame < maxUploadsPerFrame

    /** Called once per frame so a burst of arrivals does not stall one frame. */
    fun beginFrame() {
        usedThisFrame.clear()
        uploadsThisFrame = 0
        frame++
    }

    /** The uploaded GL handle, or null if this texture is not held. Marks it used this frame. */
    fun get(id: Uuid): Int? {
        ids[id]?.let {
            lastUsed[id] = frame
            usedThisFrame += id
            return it
        }
        return null
    }

    /**
     * The fetched texture width remembered at upload, or null when the
     * texture is not held or was recorded without one. Marks it used
     * this frame, like [get] — a projector lookup must never let the
     * texture be evicted under itself.
     */
    fun width(id: Uuid): Int? {
        widths[id]?.let {
            lastUsed[id] = frame
            usedThisFrame += id
            return it
        }
        return null
    }

    /**
     * Whether the uploaded texture has an alpha channel, or null when the
     * texture is not held or was recorded without alpha metadata. Marks it
     * used this frame, like [get] and [width].
     */
    fun hasAlpha(id: Uuid): Boolean? {
        alphas[id]?.let {
            lastUsed[id] = frame
            usedThisFrame += id
            return it
        }
        return null
    }

    /**
     * Evict least-recently-used textures not used this frame until
     * admitting [incomingBytes] fits the budget. Returns the evicted
     * ids (their handles are already deleted via [onDelete]). Call
     * before the GL upload, then [record] the new texture — the same
     * order as the Android `GpuTextures.get` (`evictFor` then upload).
     */
    fun evictFor(incomingBytes: Long): List<Uuid> {
        if (incomingBytes <= budgetBytes - bytesUsed) return emptyList()
        val victims = TextureEviction.selectVictims(entries(), incomingBytes, budgetBytes, usedThisFrame)
        for (victim in victims) {
            ids.remove(victim)?.let(onDelete)
            bytesUsed -= bytes.remove(victim) ?: 0L
            lastUsed.remove(victim)
            widths.remove(victim)
            alphas.remove(victim)
        }
        return victims
    }

    /**
     * Record a freshly uploaded texture (after [evictFor]). [width] is
     * the decoded width (level 0); null when unknown — a width-less
     * entry is never a projector candidate (the bound resolve needs
     * the width for `PROJECTOR_LOD`).
     */
    fun record(id: Uuid, glId: Int, dataBytes: Long, width: Int? = null, hasAlpha: Boolean? = null) {
        // Defensive: a re-admission over an existing entry replaces
        // the old bytes instead of double-counting them, and removing
        // before re-inserting moves it to the back of LinkedHashMap
        // admission order for deterministic tie-breaking.
        bytes[id]?.let { bytesUsed -= it }
        ids.remove(id)
        ids[id] = glId
        bytes[id] = dataBytes
        if (width != null) widths[id] = width else widths.remove(id)
        if (hasAlpha != null) alphas[id] = hasAlpha else alphas.remove(id)
        lastUsed[id] = frame
        usedThisFrame += id
        bytesUsed += dataBytes
        uploadsThisFrame++
    }

    /** Drop all accounting without deleting GL handles (context rebuild). */
    fun clear() {
        ids.clear(); bytes.clear(); lastUsed.clear(); usedThisFrame.clear(); widths.clear(); alphas.clear()
        bytesUsed = 0L; uploadsThisFrame = 0
    }

    /** Delete every held GL handle, then drop all accounting. */
    fun destroy() {
        for (glId in ids.values) onDelete(glId)
        clear()
    }

    private fun entries(): List<TextureEviction.Entry> =
        ids.keys.map { id -> TextureEviction.Entry(id, bytes[id] ?: 0L, lastUsed[id] ?: 0L) }
}

/**
 * WinUI 3 Filament texture-store eviction — SPEC ONLY, not
 * implemented. The bridge renderer is forward GL; the WinUI 3 shell
 * is Filament on Vulkan, and its texture store is where this policy
 * lands for real on Windows. No MSVC / WinUI compile exists in this
 * sandbox, so this object pins the translation instead of code:
 *
 * - Same policy, same budget: [TextureEviction.selectVictims] over
 *   the shell's uploaded Filament textures, [TextureEviction.
 *   DEFAULT_BUDGET_BYTES] (256 MiB) until the shell can read VRAM
 *   and apply [TextureEviction.viewerBudgetMb] /
 *   [TextureEviction.viewerTargetMb].
 * - Same accounting: a frame counter advanced once per render-loop
 *   frame, last-used frame + mip-chain bytes per texture, a
 *   used-this-frame set; eviction runs before the upload that would
 *   exceed the budget, never evicting a texture used this frame.
 * - The Filament translation of the delete: `engine.destroyTexture`
 *   on the evicted `Texture` (the Android `GpuTextures.evictFor`
 *   shape), then the texture is re-fetched on re-entry — the same
 *   re-fetch cost as the bridge store's `glDeleteTextures`.
 * - Diagnostics surface in the 3D VIEW (1010) status strip as
 *   `textures N (M MiB)`, the same line the bridge app appends to
 *   its session-window status line.
 * - The same deviation holds: Filament textures are immutable with
 *   full mip chains, so there is no discard-level mip shedding —
 *   whole-texture eviction only, exactly as in this file.
 * - The 2-uploads-per-frame cap the Android `GpuTextures` carries
 *   is a follow-up for the Filament store too, not assumed present.
 */
object FilamentTextureEvictionSpec {
    /** The WinUI 3 Filament store uses the same trunk default budget. */
    const val BUDGET_BYTES: Long = TextureEviction.DEFAULT_BUDGET_BYTES
}
