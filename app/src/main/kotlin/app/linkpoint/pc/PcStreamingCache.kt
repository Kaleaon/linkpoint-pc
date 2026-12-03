package app.linkpoint.pc

/**
 * Bridge-local record of the streaming half of the cycle-75 cache
 * (Android 5de41303, mirror cycle 75) — constants + pure rules only (C3).
 *
 * NO media engine is built here: `MediaPlayback.kt` is a pure state
 * machine and the bridge has no ExoPlayer/Media3, so the live
 * stream-player cache hook lands with the WinUI media pipeline. This
 * file exists so the constants are pinned once, not re-derived per
 * surface — the WinUI pipeline reads these pins (§7 of the cycle-75
 * spec), and the `streaming/` directory under the bridge cache root is
 * a RESERVED NAME ONLY until that pipeline exists.
 *
 * Rules pinned (Android's `StreamingCacheController`, verbatim):
 * - Direct media transport: 12 s connect / 20 s read, retry on failure.
 * - Playlist fetch reads are capped at 65,536 bytes.
 * - Cache writes go in 2 MiB fragments; reads ignore the cache on error
 *   (`FLAG_IGNORE_CACHE_ON_ERROR`).
 * - Media requests carry `Icy-MetaData: 1`.
 * - Infinite SHOUTcast/Icecast streams bypass unbounded writes — only
 *   finite streams + HLS segments are held in the streaming store.
 *   (No `isInfiniteStream` predicate lives here: infiniteness is a
 *   property of the stream, not of the URL, and the pipeline decides it
 *   from the response, not from a guess.)
 */
object PcStreamingCache {
    /** Direct media client connect timeout, ms (Android: 12 s). */
    const val DIRECT_CONNECT_TIMEOUT_MS: Int = 12_000

    /** Direct media client read timeout, ms (Android: 20 s). */
    const val DIRECT_READ_TIMEOUT_MS: Int = 20_000

    /** Playlist fetch body read cap, bytes (Android: 65,536). */
    const val PLAYLIST_READ_CAP_BYTES: Int = 65_536

    /** Cache write fragment size, bytes (Android: 2 MiB). */
    const val FRAGMENT_BYTES: Int = 2 * 1024 * 1024

    /** Media request header name (Android: `Icy-MetaData: 1`). */
    const val ICY_METADATA_HEADER: String = "Icy-MetaData"

    /** Media request header value. */
    const val ICY_METADATA_VALUE: String = "1"

    /** Reserved dir name under the cache root (Android bucket name, verbatim). */
    const val STREAMING_DIR_NAME: String = "streaming"

    /** Minimum streaming store size, bytes (Android SimpleCache minimum: 1 MiB). */
    const val MIN_STREAMING_BYTES: Long = 1024L * 1024L
}
