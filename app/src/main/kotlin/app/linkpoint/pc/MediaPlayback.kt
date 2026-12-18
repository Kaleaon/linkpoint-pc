package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Object-media (MoaP) playback — the pure state machine + resolvers +
 * session controls + media-texture registry (design §6, Phase 5),
 * mirror cycle 67. Bridge-side port of the trunk playback chunk that
 * landed on Kaleaon/Linkpoint-Android remote main `5c7f4e60` (local
 * `36ff396`, sessions 267/268/269; `MediaPlaybackTest` 27/27 there).
 *
 * The shared half has NOT landed in linkpoint-base yet (remote main
 * `f251ca87`: no `ObjectMedia` producer — no `mediaVersion` /
 * `applyObjectMedia` / fetch verbs, no `ObjectMedia` in
 * `Caps.WANTED`) — so this file is the bridge's own copy of the
 * playback state machine, written against the base's `Llsd` / `Http` /
 * `Uuid` only, over the cycle-63 bridge `ObjectMediaTracker`. When base
 * lands the ObjectMedia core, the decode half of `ObjectMedia.kt` is
 * deleted and this file's session half re-roots onto the core types;
 * until then the bridge must not import a core `ObjectMedia` that does
 * not exist.
 *
 * Spec fact (pinned `cf58687`, design §6): one impl per (object,
 * face); a navigate reuses the existing impl and keeps the old frame;
 * frames arrive on the idle tick and upload DIRTY-RECT only; the
 * texture is created empty, then cleared to the background colour on
 * the first valid update; the face is only switched to the media
 * texture by `setPlaying(true)` — before the first frame it shows its
 * own diffuse texture (`alt_image_enable` has NO playback fallback);
 * width/height max 2048 is a REJECTION bound, not a clamp; the viewer
 * recreates the texture per update (a Windows/Nvidia GL blocking
 * quirk — the trunk does NOT copy that, and neither does this bridge);
 * one plugin API (CEF for text/html, libvlc for video and audio); navigation
 * posts to the ObjectMediaNavigate cap with exactly
 * `{object_id, current_url, texture_index}` — NO verb field.
 *
 * Honest gap: no actual video decoding yet — frames arrive at the seam
 * as [MediaPlayback.MediaFrame] (RGBA + dirty rect) through
 * [MediaPlaybackSession.submitMediaFrame], and the CEF/libvlc plugin is
 * not in the trunk either. The resolver + registry + controls here are
 * the seam a decoder plugs into. On-screen look unverified (no device);
 * live OpenSim proof unattempted; failed-map retry has no back-off.
 *
 * Divergences from the trunk (all safe, all pinned in SelfTest):
 * D-M67-1: `Uuid` is the base type (`app.linkpoint.base.Uuid`,
 * strict-canonical parse per UUID-DECISION.md), where the trunk uses
 * `java.util.UUID` — the sim's update id is canonical, so no live
 * value is affected.
 * D-M67-2: the trunk's session block lives in `ViewerSession` and
 * reads `scene.findByFullId` / `scene.snapshot()`; the bridge session
 * ([MediaPlaybackSession]) reads the cycle-63 `ObjectMediaTracker`
 * instead, because base `SimObject` carries no `mediaEntries` yet.
 * The tracker is the bridge's scene for media purposes.
 * D-M67-3: the trunk's `postMediaNavigate` reads the
 * ObjectMediaNavigate cap from the session's own capability map; the
 * bridge reads it from a supplied `navigateCap` lambda over the same
 * map — base `Caps.WANTED` does not fetch it yet (base follow-up
 * O-M67-1), so the cap is absent today and the navigate POST is
 * skipped by the trunk's own `if (cap != null)` guard, never faked.
 * D-M67-4: the trunk's media registry lives in Filament
 * (`GpuTextures`); the bridge registry ([MediaTextureRegistry]) holds
 * the RGBA pixels and the `SceneRenderer` owns the GL handles — same
 * rules (register on first frame filled with the background colour,
 * dirty-rect update, 30 s prune, `get()` checks media first), split
 * across the GL boundary the bridge already has.
 */
object MediaPlayback {
    /** Entry w/h ceiling, `LLMediaEntry::MAX_WIDTH_PIXELS/MAX_HEIGHT_PIXELS`. */
    const val MAX_TEXTURE_SIZE = 2048
    /** LOW/SLIDESHOW priority halves the texture until it fits this size. */
    const val LOW_PRIORITY_MAX_SIZE = 256
    /** Media textures idle this long are dropped (`MAX_INACTIVE_TIME` = 30 s). */
    const val MAX_INACTIVE_MS = 30_000L
    /**
     * Trunk default texture size when neither the entry nor the decoder
     * reports a natural size. The viewer's default size value is NOT pinned at
     * cf58687 (setSizeInternal: "if no size was requested it uses the natural
     * size, else the default" — the default itself was not captured); 1024 is
     * the trunk's choice, flagged here rather than presented as the viewer's.
     */
    const val DEFAULT_TEXTURE_SIZE = 1024

    /** `LLMediaEntry` permission bits (`llmediaentry.h:326–336`). */
    const val PERM_OWNER = 0x01
    const val PERM_GROUP = 0x02
    const val PERM_ANYONE = 0x04
    const val PERM_ALL = 0x07

    /** Which plugin binary plays this media (the `mime_types.xml` mapping). */
    enum class MediaPlugin { WEB, VIDEO, UNKNOWN }

    /** Playback state of one media impl (the viewer's `MEDIA_*` states). */
    enum class MediaPlaybackState { IDLE, LOADING, PLAYING, PAUSED, STOPPED }

    /** Smallest power of two >= [n] (n <= 1 gives 1). */
    fun nextPowerOfTwo(n: Int): Int {
        if (n <= 1) return 1
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /**
     * The entry's w/h are valid to ingest: 0 means unset, anything over 2048
     * is REJECTED by the viewer (`setWidthPixels` returns
     * LSL_STATUS_BOUNDS_ERROR and the entry keeps its previous value) — the
     * trunk keeps the previous entry on such a value, it never clamps.
     */
    fun isValidEntrySize(widthPx: Int, heightPx: Int): Boolean =
        widthPx in 0..MAX_TEXTURE_SIZE && heightPx in 0..MAX_TEXTURE_SIZE

    /**
     * The GL texture size for an impl. Entry size wins when set, else the
     * decoder's natural size, else [DEFAULT_TEXTURE_SIZE]; LOW/SLIDESHOW
     * priority halves both dimensions together until the larger fits
     * [LOW_PRIORITY_MAX_SIZE]; the result is always power-of-two (the
     * viewer's GL texture is, per `getTextureWidth/Height`) and clamped to
     * [MAX_TEXTURE_SIZE]. Note `auto_scale` does NOT appear here: it rounds
     * the *plugin's* requested size, while the trunk's GL texture is PoT
     * regardless — the decoder reads the entry's `autoScale` itself.
     */
    fun resolveTextureSize(
        entryWidth: Int,
        entryHeight: Int,
        naturalWidth: Int,
        naturalHeight: Int,
        lowPriority: Boolean,
    ): Pair<Int, Int> {
        var w = if (entryWidth > 0) entryWidth else if (naturalWidth > 0) naturalWidth else DEFAULT_TEXTURE_SIZE
        var h = if (entryHeight > 0) entryHeight else if (naturalHeight > 0) naturalHeight else DEFAULT_TEXTURE_SIZE
        if (lowPriority) {
            while (maxOf(w, h) > LOW_PRIORITY_MAX_SIZE) { w = (w / 2).coerceAtLeast(1); h = (h / 2).coerceAtLeast(1) }
        }
        return nextPowerOfTwo(w).coerceAtMost(MAX_TEXTURE_SIZE) to nextPowerOfTwo(h).coerceAtMost(MAX_TEXTURE_SIZE)
    }

    /**
     * The viewer's `isAutoPlayable` (`llviewermedia.cpp:4091–4096`): the
     * entry's auto_play AND the parcel auto-play setting AND the tentative
     * auto-play flag. The entry's flag alone never starts playback.
     */
    fun isAutoPlayable(entry: MediaEntry, parcelMediaAutoPlayEnabled: Boolean, tentativeAutoPlay: Boolean): Boolean =
        entry.autoPlay && parcelMediaAutoPlayEnabled && tentativeAutoPlay

    /**
     * The `updateMediaImpl` rule (`llviewermedia.cpp:300`): on entry arrival
     * the impl navigates when the URL is set and (it is a new impl and
     * auto-playable, or it was already loaded and the URL changed) — never
     * when the update came from this viewer itself (`updateFromSelf`). An
     * empty URL unloads instead; that is the caller's branch, not this one.
     */
    fun shouldNavigateOnEntry(
        entry: MediaEntry,
        previousUrl: String,
        wasLoaded: Boolean,
        updateFromSelf: Boolean,
        parcelMediaAutoPlayEnabled: Boolean,
        tentativeAutoPlay: Boolean,
    ): Boolean {
        if (updateFromSelf) return false
        if (entry.currentUrl.isEmpty() && entry.homeUrl.isEmpty()) return false
        if (!wasLoaded) return isAutoPlayable(entry, parcelMediaAutoPlayEnabled, tentativeAutoPlay)
        return effectiveUrl(entry) != previousUrl
    }

    /** The URL an impl navigates to: the current URL, else the home URL. */
    fun effectiveUrl(entry: MediaEntry): String = entry.currentUrl.ifEmpty { entry.homeUrl }

    /**
     * Which plugin plays [url], given the Content-Type when the HEAD probe
     * has already run (null while undiscovered). http/https with no type is
     * UNKNOWN — the decoder must HEAD-probe first (`navigateInternal`);
     * data:/file:/about: are text/html; any other scheme is its own MIME type,
     * and only the "libvlc" scheme maps to video here. The "image" widgetset's
     * impl is NOT pinned at cf58687, so image (glob) is UNKNOWN, not guessed.
     */
    fun resolvePlugin(url: String, contentType: String?): MediaPlugin {
        if (contentType != null) {
            val type = contentType.substringBefore(';').trim().lowercase()
            return when {
                type == "text/html" -> MediaPlugin.WEB
                type.startsWith("video/") || type.startsWith("audio/") -> MediaPlugin.VIDEO
                else -> MediaPlugin.UNKNOWN
            }
        }
        return when (url.substringBefore(':').lowercase()) {
            "", "http", "https" -> MediaPlugin.UNKNOWN
            "data", "file", "about" -> MediaPlugin.WEB
            "libvlc" -> MediaPlugin.VIDEO
            else -> MediaPlugin.UNKNOWN
        }
    }

    /**
     * The ObjectMediaNavigate cap payload
     * (`LLObjectMediaNavigateClient::navigate`, `llmediadataclient.cpp:1049`):
     * exactly `{object_id, current_url, texture_index}` — NO verb field.
     */
    fun navigatePayload(objectId: Uuid, faceIndex: Int, currentUrl: String): Map<String, Any?> =
        mapOf("object_id" to objectId, "current_url" to currentUrl, "texture_index" to faceIndex)

    /** The PERM_INTERACT check: the actor may interact when any bit matches their relation to the object. */
    fun permitsInteract(permsInteract: Int, isOwner: Boolean, isGroupMember: Boolean): Boolean =
        (permsInteract and PERM_ANYONE) != 0 ||
            (isOwner && (permsInteract and PERM_OWNER) != 0) ||
            (isGroupMember && (permsInteract and PERM_GROUP) != 0)

    /**
     * The whitelist check (`LLMediaEntry::checkCandidateUrl`): the URL passes
     * when whitelisting is off or when it matches an entry. The viewer's exact
     * match rule (prefix vs host vs glob) is NOT pinned at cf58687 — the trunk
     * treats entries as prefixes, flagged here rather than presented as the
     * viewer's rule.
     */
    fun passesWhitelist(entry: MediaEntry, candidateUrl: String): Boolean {
        if (!entry.whitelistEnable) return true
        return entry.whitelist.any { candidateUrl.startsWith(it) }
    }

    /** A navigation is allowed when it passes the whitelist AND the actor may interact. */
    fun isNavigationAllowed(entry: MediaEntry, candidateUrl: String, isOwner: Boolean, isGroupMember: Boolean): Boolean =
        passesWhitelist(entry, candidateUrl) && permitsInteract(entry.permsInteract, isOwner, isGroupMember)

    /**
     * First-click delivery (`LLToolPie::shouldAllowFirstMediaInteraction`,
     * `lltoolpie.cpp:1505`, via `handleMediaClick` `:1675`): a focused face
     * gets the mouseDown straight through; an unfocused face's first click
     * only focuses it, and delivers the mouseDown only when the entry's
     * first-click flag AND the shell's setting/relationship verdict
     * ([settingAllows], which already excludes the moap flag) both allow it.
     */
    fun firstClickShouldInteract(focused: Boolean, firstClickInteract: Boolean, settingAllows: Boolean): Boolean =
        focused || (firstClickInteract && settingAllows)

    /** One media impl: the playback state of one (object, face). */
    data class MediaImplState(
        val objectId: Uuid,
        val faceIndex: Int,
        /** The viewer-local media texture id (`LLMediaEntry::getMediaID`). */
        val mediaTextureId: Uuid,
        val homeUrl: String,
        /** The URL the impl is on (empty before the first navigate). */
        val currentUrl: String,
        val state: MediaPlaybackState,
        /** Saved by pause/start/seek while there is no source yet; resumed by loadURI. */
        val previousState: MediaPlaybackState? = null,
        val previousTime: Float = 0f,
        val autoLoop: Boolean,
        val widthPx: Int,
        val heightPx: Int,
        /** Resolved power-of-two GL texture size. */
        val textureWidth: Int,
        val textureHeight: Int,
        val plugin: MediaPlugin = MediaPlugin.UNKNOWN,
        /** True while no decoder source exists for this impl. */
        val hasSource: Boolean = false,
        /** The texture must be (re)created, cleared to the background colour, on the next frame. */
        val needsNewTexture: Boolean = true,
        /** First-click focus: set by the first click on this face. */
        val focused: Boolean = false,
        /** Set when a navigation failed outright and there was nothing to bounce back to. */
        val failed: Boolean = false,
        /** Background colour (ARGB) the texture is cleared to; the viewer's default is white. */
        val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    )

    /** A fresh impl for a face gaining media (`newMediaImpl`, `:274`). */
    fun newImpl(objectId: Uuid, faceIndex: Int, mediaTextureId: Uuid, entry: MediaEntry): MediaImplState {
        val (w, h) = resolveTextureSize(entry.widthPx, entry.heightPx, 0, 0, lowPriority = false)
        return MediaImplState(
            objectId = objectId,
            faceIndex = faceIndex,
            mediaTextureId = mediaTextureId,
            homeUrl = entry.homeUrl,
            currentUrl = "",
            state = MediaPlaybackState.IDLE,
            autoLoop = entry.autoLoop,
            widthPx = entry.widthPx,
            heightPx = entry.heightPx,
            textureWidth = w,
            textureHeight = h,
        )
    }

    /**
     * Apply a newly arrived entry to an impl (the `updateMediaImpl` `:300`
     * sync). Returns null when the entry has no URL at all — the impl
     * unloads. Otherwise refreshes the entry fields, re-resolves the texture
     * size (a size change needs a new texture), and navigates when
     * [shouldNavigateOnEntry] says so.
     */
    fun onEntryArrived(
        state: MediaImplState,
        entry: MediaEntry,
        wasLoaded: Boolean,
        updateFromSelf: Boolean,
        parcelMediaAutoPlayEnabled: Boolean,
        tentativeAutoPlay: Boolean,
    ): MediaImplState? {
        if (entry.currentUrl.isEmpty() && entry.homeUrl.isEmpty()) return null
        val (w, h) = resolveTextureSize(entry.widthPx, entry.heightPx, 0, 0, lowPriority = false)
        val navigate = shouldNavigateOnEntry(entry, state.currentUrl, wasLoaded, updateFromSelf, parcelMediaAutoPlayEnabled, tentativeAutoPlay)
        return state.copy(
            homeUrl = entry.homeUrl,
            currentUrl = if (navigate) effectiveUrl(entry) else state.currentUrl,
            state = if (navigate) MediaPlaybackState.LOADING else state.state,
            previousState = if (navigate) null else state.previousState,
            autoLoop = entry.autoLoop,
            widthPx = entry.widthPx,
            heightPx = entry.heightPx,
            textureWidth = w,
            textureHeight = h,
            needsNewTexture = state.needsNewTexture || w != state.textureWidth || h != state.textureHeight,
        )
    }

    /** `play` (`:2058`): init + load + start, unconditionally. */
    fun play(state: MediaImplState): MediaImplState =
        state.copy(state = MediaPlaybackState.PLAYING, previousState = null, hasSource = true)

    /** `pause` (`:2088`): with a source it pauses; without one it only remembers to pause. */
    fun pause(state: MediaImplState): MediaImplState =
        if (state.hasSource) state.copy(state = MediaPlaybackState.PAUSED)
        else state.copy(previousState = MediaPlaybackState.PAUSED)

    /** `start` (`:2101`): with a source it plays; without one it only remembers to play. */
    fun start(state: MediaImplState): MediaImplState =
        if (state.hasSource) state.copy(state = MediaPlaybackState.PLAYING)
        else state.copy(previousState = MediaPlaybackState.PLAYING)

    /** `stop` (`:2078`): stops the plugin only — the source is kept. */
    fun stop(state: MediaImplState): MediaImplState = state.copy(state = MediaPlaybackState.STOPPED)

    /** `seek` (`:2114`): the time is remembered whether or not a source exists yet. */
    fun seek(state: MediaImplState, time: Float): MediaImplState = state.copy(previousTime = time)

    /**
     * `navigateTo` (`:2584`): the impl loads [url]; a plugin change needs a
     * new texture (the old frame is cleared to the background colour on the
     * next update, `updateMediaImage` `:3150`).
     */
    fun navigateTo(state: MediaImplState, url: String, plugin: MediaPlugin): MediaImplState {
        val pluginChanged = plugin != MediaPlugin.UNKNOWN && plugin != state.plugin
        return state.copy(
            currentUrl = url,
            state = MediaPlaybackState.LOADING,
            previousState = null,
            previousTime = 0f,
            plugin = if (plugin == MediaPlugin.UNKNOWN) state.plugin else plugin,
            needsNewTexture = state.needsNewTexture || pluginChanged,
        )
    }

    /** The first frame arrived: a loading impl is now playing. */
    fun onFrameArrived(state: MediaImplState): MediaImplState =
        if (state.state == MediaPlaybackState.LOADING) state.copy(state = MediaPlaybackState.PLAYING) else state

    /** The texture was (re)created: the next frame uploads into it directly. */
    fun onTextureCreated(state: MediaImplState): MediaImplState = state.copy(needsNewTexture = false)

    /** `unload`: the source is gone and the URLs are cleared. */
    fun unload(state: MediaImplState): MediaImplState =
        state.copy(state = MediaPlaybackState.IDLE, currentUrl = "", hasSource = false, previousState = null, previousTime = 0f)

    /** The plugin exited (`destroyMediaSource`): no source, new texture on the next update. */
    fun onPluginExited(state: MediaImplState): MediaImplState =
        state.copy(hasSource = false, needsNewTexture = true, state = MediaPlaybackState.IDLE)

    /**
     * Bounce-back (`mediaNavigateBounceBack`): returns the impl state plus the
     * URL the decoder must navigate back to — the current URL, else the home
     * URL, else null, in which case the impl fails and unloads
     * (`setMediaFailed` + `unload()`).
     */
    fun bounceBack(state: MediaImplState): Pair<MediaImplState, String?> {
        val back = state.currentUrl.ifEmpty { state.homeUrl }.ifEmpty { null }
        return if (back == null) state.copy(state = MediaPlaybackState.IDLE, failed = true) to null
        else state.copy(currentUrl = back, state = MediaPlaybackState.LOADING) to back
    }

    /** A decoded frame for one media face: RGBA8 pixels for the dirty rect only. */
    data class MediaFrame(
        /** Full GL texture size the rect sits in. */
        val textureWidth: Int,
        val textureHeight: Int,
        val dirtyX: Int,
        val dirtyY: Int,
        val dirtyWidth: Int,
        val dirtyHeight: Int,
        /** dirtyWidth*dirtyHeight*4 bytes, row-major RGBA8, top-left origin. */
        val rgba: ByteArray,
    ) {
        /**
         * The rect sits inside the texture and the byte count matches it.
         * The V orientation of the rect (whether dirtyY counts from the top,
         * as the plugin reports it, or the bottom) is NOT pinned at cf58687
         * and stays flagged: the trunk passes the rect through unchanged and
         * a device run must confirm which edge is up.
         */
        val isValid: Boolean
            get() = textureWidth > 0 && textureHeight > 0 &&
                dirtyWidth > 0 && dirtyHeight > 0 &&
                dirtyX >= 0 && dirtyY >= 0 &&
                dirtyX + dirtyWidth <= textureWidth &&
                dirtyY + dirtyHeight <= textureHeight &&
                rgba.size == dirtyWidth * dirtyHeight * 4

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MediaFrame) return false
            return textureWidth == other.textureWidth && textureHeight == other.textureHeight &&
                dirtyX == other.dirtyX && dirtyY == other.dirtyY &&
                dirtyWidth == other.dirtyWidth && dirtyHeight == other.dirtyHeight &&
                rgba.contentEquals(other.rgba)
        }

        override fun hashCode(): Int {
            var result = textureWidth
            result = 31 * result + textureHeight
            result = 31 * result + dirtyX
            result = 31 * result + dirtyY
            result = 31 * result + dirtyWidth
            result = 31 * result + dirtyHeight
            result = 31 * result + rgba.contentHashCode()
            return result
        }
    }

    /** One frame event, queued for the render thread to upload. */
    data class MediaFrameEvent(val objectId: Uuid, val faceIndex: Int, val frame: MediaFrame)
}

/** The outcome of a plugin-reported navigation (design §6, Phase 5). */
sealed interface MediaNavigateResult {
    data object Allowed : MediaNavigateResult
    data class BounceBack(val url: String) : MediaNavigateResult
    data object Failed : MediaNavigateResult
}

/**
 * The session half of ObjectMedia playback — the trunk `ViewerSession`
 * media block (sessions 267/268/269), bridge-side over the cycle-63
 * [ObjectMediaTracker] (D-M67-2: the tracker is the bridge's scene for
 * media purposes, because base `SimObject` carries no `mediaEntries`
 * yet). One playback impl per (object full id, face index); decoded
 * frames queue for the render thread, which drains them once per frame
 * ([SceneRenderer] calls [drainMediaFrames]).
 *
 * The live trigger (O-M63-1) still stands: nothing in the live session
 * feeds the tracker yet — base `SimObject` carries no `mediaVersion` —
 * so [fetchObjectMedia] is the seam the future batch hook calls, and
 * [startObjectMedia] is what runs when a fetch applies. Until the base
 * half lands, the impls only exist in selftest and in a session the
 * operator drives by hand.
 */
class MediaPlaybackSession(
    private val tracker: ObjectMediaTracker,
    /**
     * Object-media auto-play settings (design §6, Phase 5): the viewer's
     * ParcelMediaAutoPlayEnable / MediaTentativeAutoPlay, both default 1 in
     * settings.xml. Wired from AppConfig by the session window; the defaults
     * keep the session usable standalone.
     */
    private val parcelMediaAutoPlayEnabled: () -> Boolean = { true },
    private val tentativeAutoPlay: () -> Boolean = { true },
    private val http: Http,
    private val scope: CoroutineScope,
    /** The ObjectMediaNavigate cap URL from the live capability map, or null when the region does not offer it. */
    private val navigateCap: () -> String? = { null },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /** Decoded media frames queued for the render thread; the oldest are dropped past this (like soundEvents' 256). */
        const val MAX_MEDIA_FRAMES_QUEUED = 256
    }

    /** Playback impls, one per (object full id, face index) with media (design §6, Phase 5 playback). */
    private val mediaImpls = HashMap<Pair<Uuid, Int>, MediaPlayback.MediaImplState>()
    /** Decoded media frames waiting for the render thread to upload (bounded, drop-oldest like soundEvents). */
    private val mediaFrameQueue = ConcurrentLinkedQueue<MediaPlayback.MediaFrameEvent>()

    /** The playback impl for one media face, or null when that face has no media. */
    fun mediaImplFor(objectId: Uuid, faceIndex: Int): MediaPlayback.MediaImplState? = mediaImpls[objectId to faceIndex]

    /** Snapshot of the playback impls, for the future decoder to poll. */
    fun mediaImplsSnapshot(): List<MediaPlayback.MediaImplState> = mediaImpls.values.toList()

    /**
     * Hand a decoded frame to the render thread (design §6, Phase 5): the
     * decoder calls this on any thread; the world drains the queue once per
     * frame and uploads the dirty rect into the media texture. Returns false
     * (frame dropped) when there is no impl for the face, the frame is
     * invalid, or the impl is not loading or playing.
     */
    fun submitMediaFrame(objectId: Uuid, faceIndex: Int, frame: MediaPlayback.MediaFrame): Boolean {
        val key = objectId to faceIndex
        val impl = mediaImpls[key] ?: return false
        if (!frame.isValid) return false
        if (impl.state != MediaPlayback.MediaPlaybackState.LOADING &&
            impl.state != MediaPlayback.MediaPlaybackState.PLAYING) return false
        mediaImpls[key] = MediaPlayback.onFrameArrived(impl)
        while (mediaFrameQueue.size >= MAX_MEDIA_FRAMES_QUEUED) mediaFrameQueue.poll()
        mediaFrameQueue.offer(MediaPlayback.MediaFrameEvent(objectId, faceIndex, frame))
        return true
    }

    /** Drain the queued media frames (render thread, once per frame). */
    fun drainMediaFrames(): List<MediaPlayback.MediaFrameEvent> {
        val out = ArrayList<MediaPlayback.MediaFrameEvent>()
        while (true) out.add(mediaFrameQueue.poll() ?: break)
        return out
    }

    /** The world reports a media texture (re)created, so the impl stops asking for one. */
    fun markMediaTextureCreated(objectId: Uuid, faceIndex: Int) {
        val key = objectId to faceIndex
        mediaImpls[key]?.let { mediaImpls[key] = MediaPlayback.onTextureCreated(it) }
    }

    /** Play / pause / stop / seek on one media face (the LLViewerMediaImpl controls, design §6). */
    fun playObjectMedia(objectId: Uuid, faceIndex: Int) = updateMediaImpl(objectId, faceIndex, MediaPlayback::play)
    fun pauseObjectMedia(objectId: Uuid, faceIndex: Int) = updateMediaImpl(objectId, faceIndex, MediaPlayback::pause)
    fun stopObjectMedia(objectId: Uuid, faceIndex: Int) = updateMediaImpl(objectId, faceIndex, MediaPlayback::stop)
    fun seekObjectMedia(objectId: Uuid, faceIndex: Int, time: Float) {
        val key = objectId to faceIndex
        mediaImpls[key]?.let { mediaImpls[key] = MediaPlayback.seek(it, time) }
    }
    private fun updateMediaImpl(objectId: Uuid, faceIndex: Int, f: (MediaPlayback.MediaImplState) -> MediaPlayback.MediaImplState) {
        val key = objectId to faceIndex
        mediaImpls[key]?.let { mediaImpls[key] = f(it) }
    }

    /**
     * Navigate one media face to [url] (design §6, Phase 5): the impl loads
     * the URL; the plugin is resolved from [contentType] when the HEAD probe
     * has already run (null while undiscovered). The ObjectMediaNavigate cap
     * is NOT posted here — it is posted when the plugin reports a location
     * change ([onMediaLocationChanged]), which is when the viewer posts it.
     */
    fun navigateObjectMedia(objectId: Uuid, faceIndex: Int, url: String, contentType: String? = null) {
        val key = objectId to faceIndex
        val impl = mediaImpls[key] ?: return
        val plugin = MediaPlayback.resolvePlugin(url, contentType)
        mediaImpls[key] = MediaPlayback.navigateTo(impl, url, plugin)
    }

    /**
     * The plugin reports the media navigated to [newUrl] (design §6, Phase 5;
     * the viewer's `mediaNavigated`, llvovolume.cpp:2835): a blocked navigation
     * (whitelist or perms) bounces back — the result carries the URL to
     * navigate back to, or Failed when there is nothing to bounce to. An
     * allowed navigation posts to the ObjectMediaNavigate cap; the server is
     * expected to reply with the (possibly changed) entry, applied via the
     * normal ObjectMedia path. [isOwner]/[isGroupMember] describe the viewer
     * user's relation to the object; the picking UI supplies them (SimObject
     * carries no owner id yet).
     */
    fun onMediaLocationChanged(objectId: Uuid, faceIndex: Int, newUrl: String, isOwner: Boolean, isGroupMember: Boolean): MediaNavigateResult {
        val key = objectId to faceIndex
        val impl = mediaImpls[key] ?: return MediaNavigateResult.Failed
        val entry = tracker.entries(objectId).getOrNull(faceIndex) ?: return MediaNavigateResult.Failed
        if (!MediaPlayback.isNavigationAllowed(entry, newUrl, isOwner, isGroupMember)) {
            val (next, back) = MediaPlayback.bounceBack(impl)
            mediaImpls[key] = next
            return if (back == null) MediaNavigateResult.Failed else MediaNavigateResult.BounceBack(back)
        }
        mediaImpls[key] = impl.copy(currentUrl = newUrl)
        val cap = navigateCap()
        if (cap != null) scope.launch { postMediaNavigate(cap, objectId, faceIndex, newUrl) }
        return MediaNavigateResult.Allowed
    }

    /** One ObjectMediaNavigate cap POST, applying the returned entry like a fetch. */
    private suspend fun postMediaNavigate(capUrl: String, objectId: Uuid, faceIndex: Int, newUrl: String) {
        try {
            val r = http.post(
                capUrl, Llsd.toXml(MediaPlayback.navigatePayload(objectId, faceIndex, newUrl)).toByteArray(),
                "application/llsd+xml", mapOf("Accept" to "application/llsd+xml"), 30_000,
                PcBoundedHttp.MAX_CAPABILITY_RESPONSE_BYTES,
            )
            if (!r.ok) return
            val root = Llsd.parseXml(r.body).asLlsdMap() ?: return
            val (entries, version) = ObjectMedia.parseResponse(root)
            val versionRaw = tracker.tracked(objectId)?.mediaVersion ?: return
            val fetched = version ?: ObjectMedia.parseMediaVersion(versionRaw) ?: return
            if (!tracker.applyVersionedResponse(objectId, entries, versionRaw, fetched)) return
            startObjectMedia(objectId, entries)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* a failed navigate keeps the current entry */ }
    }

    /**
     * Start the impls for one object's freshly applied entries (design §6,
     * Phase 5; the viewer's `updateMediaImpl` sync): faces with media get or
     * keep an impl and navigate when the arrival rule says so; faces whose
     * entry went empty lose their impl. Impls for objects that left the
     * region are pruned.
     */
    fun startObjectMedia(fullId: Uuid, entries: List<MediaEntry?>) {
        val mediaTextureIds = tracker.mediaTextureIds(fullId)
        entries.forEachIndexed { faceIndex, entry ->
            val key = fullId to faceIndex
            if (entry == null) { mediaImpls.remove(key); return@forEachIndexed }
            val mediaTextureId = mediaTextureIds.getOrNull(faceIndex) ?: return@forEachIndexed
            if (mediaTextureId == ObjectMedia.NULL_ID) return@forEachIndexed
            val previous = mediaImpls[key]
            val base = previous ?: MediaPlayback.newImpl(fullId, faceIndex, mediaTextureId, entry)
            val next = MediaPlayback.onEntryArrived(base, entry, wasLoaded = previous != null, updateFromSelf = false, parcelMediaAutoPlayEnabled(), tentativeAutoPlay())
            if (next == null) mediaImpls.remove(key) else mediaImpls[key] = next
        }
        pruneMediaImpls()
    }

    /**
     * One ObjectMedia cap fetch through the tracker (the trunk's
     * `ViewerSession.fetchObjectMedia` + `startObjectMedia` pairing): the
     * fetch applies the per-face entries, and a successful apply starts
     * the impls. Returns true only when the response was applied.
     */
    suspend fun fetchObjectMedia(capUrl: String, fullId: Uuid, versionRaw: String): Boolean {
        val ok = tracker.fetchObjectMedia(http, capUrl, fullId, versionRaw) { clock() }
        if (ok) startObjectMedia(fullId, tracker.entries(fullId))
        return ok
    }

    /** Drop impls for objects that left the region (the viewer's cleanUpMediaImpls). */
    fun pruneMediaImpls() {
        val known = tracker.trackedIds()
        mediaImpls.keys.removeAll { (id, _) -> id !in known }
    }

    /** Connect / region-switch: the impls and the queued frames die with the region. */
    fun clear() {
        mediaImpls.clear()
        mediaFrameQueue.clear()
    }
}

/** What one drained frame does to its media texture (the viewer's `doMediaTexUpdate`). */
sealed interface MediaTextureUpdate {
    /** The texture is (re)created: [pixels] is the full RGBA8 image, background-filled first. */
    data class Created(val width: Int, val height: Int, val pixels: ByteArray) : MediaTextureUpdate
    /** Only the dirty rect changes: [pixels] is the rect's RGBA8 bytes, top-left origin. */
    data class DirtyRect(val x: Int, val y: Int, val width: Int, val height: Int, val pixels: ByteArray) : MediaTextureUpdate
    /** The frame is invalid — nothing is uploaded. */
    data object Invalid : MediaTextureUpdate
}

/**
 * The media-texture registry — the trunk `GpuTextures` media half
 * (design §6, Phase 5 playback), GL-independent (D-M67-4): it holds the
 * RGBA pixels per viewer-local media id, and the `SceneRenderer` owns
 * the GL handles and uploads [MediaTextureUpdate.Created] /
 * [MediaTextureUpdate.DirtyRect] into them. A media texture is
 * registered on the first frame, filled with the background colour (the
 * viewer's `updateMediaImage` clear), and updated dirty-rect by
 * dirty-rect; it is pruned after 30 s idle (the viewer's
 * `MAX_INACTIVE_TIME`). Media textures are not LRU-evicted with the
 * asset textures — the impl registry bounds them instead — and they
 * carry no mip chain (levels = 1, like the viewer's per-update
 * recreated texture). Unlike the viewer, the bridge does NOT recreate
 * the GL texture on every update (the viewer does so only to dodge a
 * Windows/Nvidia GL blocking quirk).
 *
 * The dirty rect's V orientation is passed through unchanged — whether
 * dirtyY counts from the top is not pinned at cf58687 and a device run
 * must confirm which edge is up.
 */
class MediaTextureRegistry {
    private data class Entry(val width: Int, val height: Int, val pixels: ByteArray, var lastUsedMs: Long)

    private val textures = HashMap<Uuid, Entry>()
    private var bytesUsedBacking = 0L

    /** Media textures currently held, for diagnostics. */
    val count: Int get() = textures.size
    /** Exact bytes currently held by media textures (no mip chains). */
    val bytesUsed: Long get() = bytesUsedBacking

    /** The size of a registered media texture, or null while it has no frame yet — marks the texture used. */
    fun get(id: Uuid, nowMs: Long = System.currentTimeMillis()): Pair<Int, Int>? {
        val entry = textures[id] ?: return null
        entry.lastUsedMs = nowMs
        return entry.width to entry.height
    }

    /**
     * Upload one decoded media frame into its texture (the viewer's
     * `doMediaTexUpdate`, `llviewermedia.cpp:3107`). The texture is
     * (re)created — filled with [backgroundColorArgb], the viewer's
     * `updateMediaImage` clear — when there is none yet, when the
     * frame's size changed, or when [clearFirst] is set (plugin change);
     * otherwise only the frame's dirty rect is written. Returns
     * [MediaTextureUpdate.Invalid] when the frame is invalid.
     */
    fun applyFrame(
        id: Uuid,
        frame: MediaPlayback.MediaFrame,
        backgroundColorArgb: Int,
        clearFirst: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): MediaTextureUpdate {
        if (!frame.isValid) return MediaTextureUpdate.Invalid
        val existing = textures[id]
        if (existing == null || existing.width != frame.textureWidth || existing.height != frame.textureHeight || clearFirst) {
            existing?.let { bytesUsedBacking -= it.pixels.size.toLong() }
            val pixels = fillBackground(frame.textureWidth, frame.textureHeight, backgroundColorArgb)
            copyDirtyRect(pixels, frame.textureWidth, frame)
            textures[id] = Entry(frame.textureWidth, frame.textureHeight, pixels, nowMs)
            bytesUsedBacking += pixels.size.toLong()
            return MediaTextureUpdate.Created(frame.textureWidth, frame.textureHeight, pixels)
        }
        copyDirtyRect(existing.pixels, existing.width, frame)
        existing.lastUsedMs = nowMs
        return MediaTextureUpdate.DirtyRect(frame.dirtyX, frame.dirtyY, frame.dirtyWidth, frame.dirtyHeight, frame.rgba)
    }

    private fun fillBackground(width: Int, height: Int, backgroundColorArgb: Int): ByteArray {
        val r = (backgroundColorArgb shr 16) and 0xFF
        val g = (backgroundColorArgb shr 8) and 0xFF
        val b = backgroundColorArgb and 0xFF
        val a = (backgroundColorArgb ushr 24) and 0xFF
        val pixels = ByteArray(width * height * 4)
        var i = 0
        while (i < pixels.size) {
            pixels[i] = r.toByte(); pixels[i + 1] = g.toByte(); pixels[i + 2] = b.toByte(); pixels[i + 3] = a.toByte()
            i += 4
        }
        return pixels
    }

    private fun copyDirtyRect(pixels: ByteArray, textureWidth: Int, frame: MediaPlayback.MediaFrame) {
        val rowBytes = frame.dirtyWidth * 4
        for (row in 0 until frame.dirtyHeight) {
            val src = row * rowBytes
            val dst = ((frame.dirtyY + row) * textureWidth + frame.dirtyX) * 4
            frame.rgba.copyInto(pixels, dst, src, src + rowBytes)
        }
    }

    /** Drop media textures idle longer than [MediaPlayback.MAX_INACTIVE_MS] (the viewer's 30 s rule). */
    fun prune(nowMs: Long): List<Uuid> {
        val stale = textures.filter { nowMs - it.value.lastUsedMs > MediaPlayback.MAX_INACTIVE_MS }.keys.toList()
        for (id in stale) {
            textures.remove(id)?.let { bytesUsedBacking -= it.pixels.size.toLong() }
        }
        return stale
    }

    /** Drop every media texture (region change / context rebuild). */
    fun clear() {
        textures.clear()
        bytesUsedBacking = 0L
    }
}
