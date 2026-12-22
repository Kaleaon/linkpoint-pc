package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.Http
import app.linkpoint.core.scene.SimObject
import kotlinx.coroutines.CancellationException

/**
 * Per-face media (MoaP) — the ObjectMedia capability (design §6, Phase 5),
 * mirror cycle 63. Bridge-side port of the trunk producer that landed on
 * Kaleaon/Linkpoint-Android remote main `c36b5ac6` (local `a7c818b`,
 * sessions 265/266; `ObjectMediaTest` 13/13 there).
 *
 * The shared half has NOT landed in linkpoint-base yet (local base-seed
 * `9ab9dd4`: no `ObjectMedia` in `Caps.WANTED`, no `mediaVersion` /
 * `mediaTextureIds` on `SimObject` / `SceneStore`) — so this file is the
 * bridge's own copy of the decode + the per-face media tracking, written
 * against the base's `Llsd` / `Http` / `Uuid` only. When base lands the
 * ObjectMedia core, this file's decode half is deleted and the tracker
 * below re-roots onto the core types; until then the bridge must not
 * import a core `ObjectMedia` that does not exist.
 *
 * Spec fact (pinned `cf58687`, design §6): NO ObjectMedia UDP message
 * exists. It is an HTTP cap (`LLObjectMediaDataClient`), pulled after the
 * ObjectUpdate `MediaURL` field carries the `x-mv:<version>/<update uuid>`
 * version string; the response is a per-face `LLMediaEntry` array, and the
 * media texture ids are viewer-generated (stable per object+face across
 * re-fetches). OpenSim's MoapModule serves the same cap.
 *
 * Honest gap (O-M63-1): the bridge cannot see the `x-mv:` trigger yet —
 * base `SimObject` carries no `mediaVersion`, so nothing in the live
 * session feeds [ObjectMediaTracker.noteObject] today. The decode, the
 * tracker (including the pending cache), the fetch planner and the cap
 * fetch itself are all real and selftest-pinned; the live trigger wires
 * up when base lands `SimObject.mediaVersion` + the session fetch loop.
 * Playback (video frame updates into the texture) is mirrored in
 * `MediaPlayback.kt` (cycle 67) — the resolver + session controls +
 * media-texture registry live there; the decoder itself is still owed.
 *
 * Divergences from the trunk (all safe, all pinned in SelfTest):
 * D-M63-1: `Uuid.parse` is strict-canonical (base `UUID-DECISION.md`),
 * where the trunk's `UUID.fromString` is lenient — the sim's update id
 * is canonical, so no live value is affected.
 * D-M63-2: the trunk's `SceneStore.applyObjectMedia` applies to a live
 * `SimObject`; the bridge tracker keys the same state by full id in its
 * own map because base `SimObject` has no media fields yet.
 * D-M63-3: the trunk's fetch loop lives in `ViewerSession` and iterates
 * `scene.snapshot()`; the bridge planner iterates the tracker's known
 * objects (insertion order — deterministic, unlike the trunk's
 * `ConcurrentHashMap` order) and takes the in-flight set as a parameter
 * instead of owning the jobs.
 */
data class MediaEntry(
    /** The URL the script/UI set (the media's home page). */
    val homeUrl: String = "",
    /** The URL the media has navigated to. */
    val currentUrl: String = "",
    val autoLoop: Boolean = false,
    val autoPlay: Boolean = false,
    val autoScale: Boolean = false,
    val autoZoom: Boolean = false,
    /** LLMediaEntry controls: 0 STANDARD, 1 MINI. */
    val controls: Int = 0,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val altImageEnable: Boolean = false,
    val firstClickInteract: Boolean = false,
    val whitelistEnable: Boolean = false,
    val whitelist: List<String> = emptyList(),
    /**
     * Interact/control permissions as a PERM_* bitmask (`llmediaentry.h:326–336`).
     * Default PERM_ALL (0x07): the viewer's `LLMediaEntry` ctor sets
     * mPermsInteract/mPermsControl to PERM_ALL — a fresh entry allows
     * everyone until the sim says otherwise (trunk session 267).
     */
    val permsInteract: Int = MediaPlayback.PERM_ALL,
    val permsControl: Int = MediaPlayback.PERM_ALL,
)

/** A parsed media-version string: the `x-mv:` version plus the update id. */
data class MediaVersion(val version: Long, val updateId: Uuid)

object ObjectMedia {
    const val VERSION_PREFIX = "x-mv:"
    val NULL_ID: Uuid = Uuid.ZERO
    /** Capabilities required for live MOAP tracking and navigation. */
    val WANTED_CAP_NAMES: List<String> = listOf("ObjectMedia", "ObjectMediaNavigate")

    /**
     * Reads `SimObject.mediaVersion` when the shared core provides it (via reflection so the
     * bridge compiles cleanly against both pinned and newer `linkpoint-base` snapshots).
     */
    fun readSimObjectMediaVersion(obj: SimObject): String? = runCatching {
        val getter = obj.javaClass.methods.firstOrNull { it.name == "getMediaVersion" && it.parameterCount == 0 }
            ?: return null
        (getter.invoke(obj) as? String)?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Parse `x-mv:<10-digit version>/<update uuid>`; garbage or empty is null. */
    fun parseMediaVersion(raw: String?): MediaVersion? {
        if (raw.isNullOrEmpty() || !raw.startsWith(VERSION_PREFIX)) return null
        val rest = raw.removePrefix(VERSION_PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val version = rest.substring(0, slash).toLongOrNull() ?: return null
        val updateId = Uuid.parse(rest.substring(slash + 1)) ?: return null
        return MediaVersion(version, updateId)
    }

    /**
     * The viewer's application rule (`LLVOVolume::updateObjectMediaData`):
     * apply a fetched version only when it is strictly newer than the last one
     * fetched. An equal version is a re-delivery, not an update.
     */
    fun isNewerVersion(fetched: MediaVersion?, lastFetched: MediaVersion?): Boolean =
        fetched != null && (lastFetched == null || fetched.version > lastFetched.version)

    private fun bool(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v == "1" || v.equals("true", ignoreCase = true)
        else -> false
    }

    private fun int(v: Any?): Int = when (v) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: 0
        else -> 0
    }

    /** An int field, defaulting to [default] when the key is absent (the viewer's ctor default, not 0). */
    private fun intOr(v: Any?, default: Int): Int = when (v) {
        null -> default
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }

    private fun str(v: Any?): String = v as? String ?: ""

    /** Parse one LLMediaEntry map from the cap response (keys per llmediaentry.cpp). */
    fun parseEntry(map: Map<String, Any?>): MediaEntry = MediaEntry(
        homeUrl = str(map["home_url"]),
        currentUrl = str(map["current_url"]),
        autoLoop = bool(map["auto_loop"]),
        autoPlay = bool(map["auto_play"]),
        autoScale = bool(map["auto_scale"]),
        autoZoom = bool(map["auto_zoom"]),
        controls = int(map["controls"]),
        widthPx = int(map["width_pixels"]),
        heightPx = int(map["height_pixels"]),
        altImageEnable = bool(map["alt_image_enable"]),
        firstClickInteract = bool(map["first_click_interact"]),
        whitelistEnable = bool(map["whitelist_enable"]),
        whitelist = map["whitelist"].asLlsdList().orEmpty().mapNotNull { it as? String },
        permsInteract = intOr(map["perms_interact"], MediaPlayback.PERM_ALL),
        permsControl = intOr(map["perms_control"], MediaPlayback.PERM_ALL),
    )

    /**
     * Parse the ObjectMedia cap response: the `object_media_data` array (one
     * entry per face, null where the face has no media) plus `media_version`.
     * An entry that is not a map is treated as no media for that face.
     */
    fun parseResponse(root: Map<String, Any?>): Pair<List<MediaEntry?>, MediaVersion?> {
        val entries = root["object_media_data"].asLlsdList()?.map { item ->
            item.asLlsdMap()?.let { parseEntry(it) }
        } ?: emptyList()
        return entries to parseMediaVersion(root["media_version"] as? String)
    }

    /**
     * Build the per-face media texture id list. A face with media keeps the
     * id it already had (the viewer's lazily generated id, stable across
     * re-fetches); a face gaining media for the first time gets a fresh
     * random id; a face with no media gets the null id. The ids are
     * viewer-local — no asset fetch ever runs for them.
     */
    fun mediaTextureIdsFor(entries: List<MediaEntry?>, previous: List<Uuid>): List<Uuid> =
        entries.mapIndexed { i, entry ->
            if (entry == null) NULL_ID
            else previous.getOrNull(i)?.takeUnless { it == NULL_ID } ?: Uuid.random()
        }

    /** The RequestGet payload for the ObjectMedia cap: `{object_id, media_version}`. */
    fun requestPayload(objectId: Uuid, version: String): Map<String, Any?> =
        mapOf("object_id" to objectId, "media_version" to version)
}

/** One planned cap fetch: the object plus the raw version string to send. */
data class FetchRequest(val fullId: Uuid, val versionRaw: String)

/** The bridge's per-object media state: the entries, ids and versions. */
data class TrackedMedia(
    val fullId: Uuid,
    /** The `x-mv:` version string the last Full update carried, or null. */
    val mediaVersion: String?,
    val entries: List<MediaEntry?> = emptyList(),
    val mediaTextureIds: List<Uuid> = emptyList(),
    /** The last version a cap fetch applied for this object, or null. */
    val lastFetched: MediaVersion? = null,
)

/**
 * Per-face media tracking for the bridge (the `SceneStore.applyObjectMedia`
 * + pending-cache half, keyed by full id — D-M63-2). The session window
 * feeds it with [noteObject] whenever a Full update arrives carrying a
 * media version, and with [applyResponse] whenever the ObjectMedia cap
 * answers; the renderer reads per-face state through [entries] /
 * [mediaTextureIds] / [mediaUrl] / [hasMedia].
 *
 * Pending rule (the trunk's `SceneStore` rule, verbatim): a cap response
 * for an object not yet known is cached, and applied only when the Full
 * update arrives carrying the SAME version string — a newer version, or
 * no version at all, drops it (a newer fetch will come for a newer
 * version). [clearOnRegionChange] drops everything on region change, the
 * trunk's `ViewerSession` rule.
 */
class ObjectMediaTracker {
    companion object {
        /** The trunk's `MAX_MEDIA_FETCHES_PER_SYNC`: at most 8 fetches per sync. */
        const val MAX_FETCHES_PER_SYNC = 8
        /** The trunk's `MEDIA_FETCH_COOLDOWN_MS`: 30 s after a failed fetch. */
        const val FETCH_COOLDOWN_MS = 30_000L
    }

    private val tracked = LinkedHashMap<Uuid, TrackedMedia>()
    private val pending = HashMap<Uuid, PendingMedia>()
    private val cooldownUntil = HashMap<Uuid, Long>()
    /**
     * The last version a cap fetch applied per object — its own map, not
     * just a [TrackedMedia] field, so a fetch that lands while the object
     * is still unknown (pending) is not forgotten and re-offered later.
     */
    private val lastFetched = HashMap<Uuid, MediaVersion>()

    private data class PendingMedia(val entries: List<MediaEntry?>, val version: String)

    /** The object a Full update just described, with the version it carried (or null). */
    fun noteObject(fullId: Uuid, mediaVersion: String?) {
        val pendingEntry = pending.remove(fullId)
        if (pendingEntry != null && mediaVersion != null && pendingEntry.version == mediaVersion) {
            val prev = tracked[fullId]
            tracked[fullId] = TrackedMedia(
                fullId, mediaVersion, pendingEntry.entries,
                ObjectMedia.mediaTextureIdsFor(pendingEntry.entries, prev?.mediaTextureIds.orEmpty()),
                lastFetched[fullId],
            )
            return
        }
        val prev = tracked[fullId]
        tracked[fullId] = TrackedMedia(
            fullId, mediaVersion, prev?.entries.orEmpty(),
            prev?.mediaTextureIds.orEmpty(), lastFetched[fullId],
        )
    }

    /**
     * Apply one ObjectMedia cap response: the object's per-face media
     * texture ids are rebuilt from [entries] and its media version is set
     * to [versionString]. When the object is not yet known the response is
     * cached in [pending] and applied when its Full update arrives.
     */
    fun applyResponse(fullId: Uuid, entries: List<MediaEntry?>, versionString: String) {
        val known = tracked[fullId]
        if (known == null) {
            pending[fullId] = PendingMedia(entries, versionString)
            return
        }
        tracked[fullId] = known.copy(
            entries = entries,
            mediaTextureIds = ObjectMedia.mediaTextureIdsFor(entries, known.mediaTextureIds),
            mediaVersion = versionString,
        )
    }

    /** Region change: the trunk clears the fetch state, so the bridge clears all of it. */
    fun clearOnRegionChange() {
        tracked.clear()
        pending.clear()
        cooldownUntil.clear()
        lastFetched.clear()
    }

    fun tracked(fullId: Uuid): TrackedMedia? = tracked[fullId]
    fun trackedCount(): Int = tracked.size
    /** The full ids of every tracked object — the playback session prunes its impls against this set. */
    fun trackedIds(): Set<Uuid> = tracked.keys.toSet()
    fun hasPending(fullId: Uuid): Boolean = pending.containsKey(fullId)
    fun entries(fullId: Uuid): List<MediaEntry?> = tracked[fullId]?.entries.orEmpty()
    fun mediaTextureIds(fullId: Uuid): List<Uuid> = tracked[fullId]?.mediaTextureIds.orEmpty()

    /** True when this face of this object has media (a non-null entry). */
    fun hasMedia(fullId: Uuid, face: Int): Boolean = entries(fullId).getOrNull(face) != null

    /** The URL the media on this face has navigated to, or null when there is none. */
    fun mediaUrl(fullId: Uuid, face: Int): String? =
        entries(fullId).getOrNull(face)?.currentUrl?.ifEmpty { null }

    /** The home URL the script/UI set for this face, or null when there is none. */
    fun homeUrl(fullId: Uuid, face: Int): String? =
        entries(fullId).getOrNull(face)?.homeUrl?.ifEmpty { null }

    /**
     * The trunk's `checkObjectMedia` planner: the fetches to launch this
     * sync — every known object whose parsed version is strictly newer than
     * the last one fetched, not already in flight, and past its failure
     * cooldown. Bounded to [MAX_FETCHES_PER_SYNC]; the next sync picks up
     * the rest. An absent cap URL plans nothing.
     */
    fun planFetches(capUrl: String?, nowMs: Long, inFlight: Set<Uuid> = emptySet()): List<FetchRequest> {
        if (capUrl == null) return emptyList()
        val out = ArrayList<FetchRequest>()
        for (obj in tracked.values) {
            if (out.size >= MAX_FETCHES_PER_SYNC) break
            val versionRaw = obj.mediaVersion ?: continue
            val version = ObjectMedia.parseMediaVersion(versionRaw) ?: continue
            if (!ObjectMedia.isNewerVersion(version, lastFetched[obj.fullId])) continue
            if (inFlight.contains(obj.fullId)) continue
            if (nowMs < (cooldownUntil[obj.fullId] ?: 0L)) continue
            out += FetchRequest(obj.fullId, versionRaw)
        }
        return out
    }

    /**
     * Apply one ObjectMediaNavigate cap response (the trunk's
     * `ViewerSession.postMediaNavigate`): the response version must be
     * strictly newer than the last fetched, like a fetch — an equal or
     * older version applies nothing and returns false. A transport
     * failure never reaches this function (the caller catches it), so
     * no cooldown is set here either way.
     */
    fun applyVersionedResponse(fullId: Uuid, entries: List<MediaEntry?>, versionString: String, fetched: MediaVersion): Boolean {
        if (!ObjectMedia.isNewerVersion(fetched, lastFetched[fullId])) return false
        lastFetched[fullId] = fetched
        val known = tracked[fullId]
        if (known != null) tracked[fullId] = known.copy(lastFetched = fetched)
        applyResponse(fullId, entries, versionString)
        return true
    }

    /** Sync every object from a scene snapshot carrying a `mediaVersion` into this tracker. */
    fun syncFromScene(objects: List<SimObject>): Int {
        var noted = 0
        for (obj in objects) {
            val fullId = obj.fullId ?: continue
            val version = ObjectMedia.readSimObjectMediaVersion(obj) ?: continue
            val prev = tracked[fullId]
            if (prev == null || prev.mediaVersion != version) {
                noteObject(fullId, version)
                noted++
            }
        }
        return noted
    }

    /** Record a failed fetch: this object cools down for [FETCH_COOLDOWN_MS]. */
    fun markFetchFailed(fullId: Uuid, nowMs: Long) {
        cooldownUntil[fullId] = nowMs + FETCH_COOLDOWN_MS
    }

    /**
     * One ObjectMedia cap fetch (the trunk's `ViewerSession.fetchObjectMedia`):
     * POST `{object_id, media_version}`, apply the per-face entries when the
     * response version is strictly newer than the last fetched. Returns true
     * only when the response was applied. A transport/HTTP failure cools the
     * object down; a soft failure (unparseable body, no newer version) does
     * not — the trunk's rule, verbatim.
     */
    suspend fun fetchObjectMedia(
        http: Http,
        capUrl: String,
        fullId: Uuid,
        versionRaw: String,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): Boolean {
        try {
            val r = http.post(
                capUrl, Llsd.toXml(ObjectMedia.requestPayload(fullId, versionRaw)).toByteArray(),
                "application/llsd+xml", mapOf("Accept" to "application/llsd+xml"), 30_000,
                PcBoundedHttp.MAX_CAPABILITY_RESPONSE_BYTES,
            )
            if (!r.ok) throw java.io.IOException("ObjectMedia cap answered HTTP ${r.status}")
            val root = Llsd.parseXml(r.body).asLlsdMap() ?: return false
            val (entries, version) = ObjectMedia.parseResponse(root)
            val fetched = version ?: ObjectMedia.parseMediaVersion(versionRaw) ?: return false
            if (!ObjectMedia.isNewerVersion(fetched, lastFetched[fullId])) return false
            lastFetched[fullId] = fetched
            val known = tracked[fullId]
            if (known != null) tracked[fullId] = known.copy(lastFetched = fetched)
            applyResponse(fullId, entries, versionRaw)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            markFetchFailed(fullId, nowMs())
            return false
        }
    }
}
