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
        }
        return victims
    }

    /**
     * Record a freshly uploaded texture (after [evictFor]). [width] is
     * the decoded width (level 0); null when unknown — a width-less
     * entry is never a projector candidate (the bound resolve needs
     * the width for `PROJECTOR_LOD`).
     */
    fun record(id: Uuid, glId: Int, dataBytes: Long, width: Int? = null) {
        // Defensive: a re-admission over an existing entry replaces
        // the old bytes instead of double-counting them, and removing
        // before re-inserting moves it to the back of LinkedHashMap
        // admission order for deterministic tie-breaking.
        bytes[id]?.let { bytesUsed -= it }
        ids.remove(id)
        ids[id] = glId
        bytes[id] = dataBytes
        if (width != null) widths[id] = width else widths.remove(id)
        lastUsed[id] = frame
        usedThisFrame += id
        bytesUsed += dataBytes
        uploadsThisFrame++
    }

    /** Drop all accounting without deleting GL handles (context rebuild). */
    fun clear() {
        ids.clear(); bytes.clear(); lastUsed.clear(); usedThisFrame.clear(); widths.clear()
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
