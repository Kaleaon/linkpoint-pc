package app.linkpoint.pc

import java.io.File
import java.util.Locale

/**
 * Bridge-local port of the Android trunk's `core/cache/DiskByteCache` +
 * `AssetCacheManager` (Android 5de41303, mirror cycle 75) — the streaming
 * cache infrastructure, bridge-owned half (C3).
 *
 * The bridge consumes linkpoint-base, and base commonMain has NO cache
 * surface yet (O-C75-BASE), so this is a `Pc*` stopgap in the bridge app,
 * following the cycle-74 Slurl.kt pattern: DELETE these classes when base
 * lands its own `DiskByteCache` / `CachingHttp` in commonMain, and wire
 * the fetcher `diskCache` params + `ViewerSession(assetDiskCache = …)`
 * then. The fetcher hooks are NOT faked here — `SoundFetcher` /
 * `TextureFetcher` / `SculptFetcher` / `MeshLodFetcher` still run without
 * a disk cache (§5 of the cycle-75 spec); only the HTTP layer
 * ([PcCachingHttp]) is wired, because the bridge owns both ends of it.
 *
 * Rules, adopted verbatim from Android 5de41303:
 * - Five buckets under one root (`user.dir/Cache/`): sounds 0.10,
 *   streaming 0.25, textures 0.35, meshes_assets 0.20, downloads 0.10
 *   (weights sum to 1.0; a disabled bucket drops out and the remainder
 *   re-scales). Total default 2048 MiB, min 256 MiB, max 100 GiB.
 * - File names are lowercase-hex SHA-256 of the key + `.dat` (R-06/U-41:
 *   no asset UUIDs or readable names on disk). Writes are atomic
 *   (`.tmp` → rename to `.dat`).
 * - LRU eviction, least-recently-used first; a `put` trims room BEFORE
 *   writing, then trims again after; the global budget trims the
 *   controllable disk buckets largest-used-first.
 * - `streaming/` is EXTERNAL (tracked-only, provider lambdas, never a
 *   `DiskByteCache`) — the bridge has no Media3 SimpleCache; nothing
 *   writes there until the WinUI media pipeline exists
 *   ([PcStreamingCache]).
 * - Asset keys are content-addressed (`sound_/tex_/mesh_/mat_/sculpt_/
 *   gesture_/notecard_ + asset UUID`), so the store is SHARED across
 *   accounts — Android scopes no asset bucket per account, and neither
 *   does this port (O-C75-1).
 * - Credentials NEVER enter any bucket: no password, MFA hash, session
 *   key or capability URL. [PcCachingHttp]'s bypass list enforces this
 *   on the HTTP side.
 *
 * Thread-safety: every public operation on [PcDiskByteCache] takes the
 * one lock, matching Android's `synchronized(lock)`.
 */

/** The five cache buckets, dir names + weights verbatim from Android 5de41303. */
enum class PcCacheBucket(
    val dirName: String,
    val label: String,
    val description: String,
    val weight: Double,
) {
    SOUNDS("sounds", "Sounds", "Fetched sound assets (Ogg bytes)", 0.10),
    STREAMING("streaming", "Streaming media", "Finite streams + HLS segments (external store)", 0.25),
    TEXTURES("textures", "Textures", "Fetched texture assets", 0.35),
    MESHES_ASSETS("meshes_assets", "Meshes & sculpts", "Fetched mesh / sculpt / material assets", 0.20),
    DOWNLOADS("downloads", "Downloads", "Map tiles, playlists, web images (HTTP cache)", 0.10),
}

/** File name for a cache [key]: lowercase-hex SHA-256 + `.dat`. */
fun pcCacheFileName(key: String): String =
    sha256Hex(key.encodeToByteArray()) + ".dat"

/** Per-bucket counters, as [PcAssetCacheManager.overview] reports them. */
data class PcCacheStats(
    val bytesUsed: Long,
    val entryCount: Int,
    val hits: Long,
    val misses: Long,
)

/**
 * One on-disk LRU byte cache: a directory of `<sha256(key)>.dat` files.
 * Pure JVM Kotlin, no new dependencies. Mirrors Android's `DiskByteCache`
 * behaviour (see the file KDoc): init scan deletes stray `.tmp` files and
 * orders surviving `.dat` files oldest-first, so the access-ordered map
 * evicts oldest first.
 */
class PcDiskByteCache(
    initialDir: File,
    maxBytes: Long,
    val enabled: Boolean = true,
) {
    private val lock = Any()
    private var dir: File = initialDir
    private var maxBytes: Long = maxBytes.coerceAtLeast(0)

    /** File names (hash + `.dat`) in access order — eldest first. Values are sizes. */
    private val entries = LinkedHashMap<String, Long>(16, 0.75f, true)
    private var hits: Long = 0
    private var misses: Long = 0

    init {
        dir.mkdirs()
        rescanLocked()
    }

    private fun fileFor(key: String): File = File(dir, pcCacheFileName(key))

    /** Rebuild [entries] from the directory, oldest last-modified first. */
    private fun rescanLocked() {
        entries.clear()
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".dat") }
            ?.sortedBy { it.lastModified() } ?: emptyList()
        for (f in files) entries[f.name] = f.length()
        trimLocked()
    }

    /** Bytes currently stored. */
    val bytesUsed: Long
        get() = synchronized(lock) { entries.values.sum() }

    /** Entries currently stored. */
    val entryCount: Int
        get() = synchronized(lock) { entries.size }

    fun statsSnapshot(): PcCacheStats = synchronized(lock) {
        PcCacheStats(bytesUsed = entries.values.sum(), entryCount = entries.size, hits = hits, misses = misses)
    }

    /** True when [key]'s file exists on disk (does not count as an access). */
    fun contains(key: String): Boolean = synchronized(lock) { fileFor(key).isFile }

    /** Read [key]'s bytes, or null on a miss / unreadable entry (which is dropped). */
    fun get(key: String): ByteArray? = synchronized(lock) {
        val file = fileFor(key)
        if (!file.isFile) {
            misses++
            entries.remove(file.name)
            return null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes == null) {
            misses++
            entries.remove(file.name)
            file.delete()
            return null
        }
        hits++
        // Touch: refresh the access order AND the mtime, so a later
        // init scan (new process) orders by true recency.
        entries.remove(file.name)
        entries[file.name] = bytes.size.toLong()
        file.setLastModified(System.currentTimeMillis())
        bytes
    }

    /**
     * Store [data] under [key]. Refuses empty data, oversize entries
     * (`size > maxBytes`), or a non-positive [maxBytes] — exactly the
     * Android rules. Returns false on a refusal or a write failure.
     */
    fun put(key: String, data: ByteArray): Boolean = synchronized(lock) {
        if (data.isEmpty() || maxBytes <= 0 || data.size > maxBytes) return false
        trimLocked(maxBytes - data.size)
        val file = fileFor(key)
        val tmp = File(dir, file.name + ".tmp")
        val written = runCatching {
            tmp.outputStream().use { it.write(data) }
            if (!tmp.renameTo(file)) {
                // renameTo is not guaranteed across filesystems; copy
                // + delete is the fallback, same bytes either way.
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
        if (!written) {
            tmp.delete()
            return false
        }
        entries.remove(file.name)
        entries[file.name] = data.size.toLong()
        file.setLastModified(System.currentTimeMillis())
        trimLocked()
        true
    }

    /** Drop every entry + counters + dir contents. */
    fun clear() = synchronized(lock) {
        entries.clear()
        hits = 0
        misses = 0
        dir.listFiles()?.forEach { deleteRecursively(it) }
    }

    /** Evict eldest-first until [bytesUsed] <= [limit]. Returns entries evicted. */
    fun trimToSize(limit: Long): Int = synchronized(lock) { trimLocked(limit) }

    private fun trimLocked(limit: Long = maxBytes): Int {
        var evicted = 0
        while (entries.values.sum() > limit && entries.isNotEmpty()) {
            if (!evictEldestLocked()) break
            evicted++
        }
        return evicted
    }

    /** Evict the single eldest entry. False when empty. */
    fun evictEldest(): Boolean = synchronized(lock) { evictEldestLocked() }

    private fun evictEldestLocked(): Boolean {
        val eldest = entries.entries.firstOrNull() ?: return false
        entries.remove(eldest.key)
        File(dir, eldest.key).delete()
        return true
    }

    /** Change the size cap, trimming at once (a 0 cap evicts everything). */
    fun setMaxBytes(newMaxBytes: Long) = synchronized(lock) {
        maxBytes = newMaxBytes.coerceAtLeast(0)
        trimLocked()
    }

    /**
     * Move this bucket to [newDir] (Android's `switchDirectory`). Files
     * that cannot move stay behind; when [clearOld] is true the old
     * directory's remaining contents are deleted.
     */
    fun switchDirectory(newDir: File, clearOld: Boolean = false) = synchronized(lock) {
        if (newDir == dir) return
        newDir.mkdirs()
        dir.listFiles()?.forEach { f ->
            if (f.isFile) runCatching { f.renameTo(File(newDir, f.name)) }
        }
        if (clearOld) dir.listFiles()?.forEach { deleteRecursively(it) }
        dir = newDir
        rescanLocked()
    }

    companion object {
        /** Recursive delete (files + subdirs), mirroring Android's companion. */
        fun deleteRecursively(file: File) {
            if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
            file.delete()
        }
    }
}

/** One bucket's row of [PcAssetCacheManager.overview]. */
data class PcBucketOverview(
    val bucket: PcCacheBucket,
    val bytesUsed: Long,
    val limitBytes: Long,
    val entryCount: Int,
    val hits: Long,
    val misses: Long,
    val enabled: Boolean,
)

/** The manager's whole-store snapshot (Android's `overview()` shape). */
data class PcCacheOverview(
    val buckets: List<PcBucketOverview>,
    val totalBytesUsed: Long,
    val totalLimitBytes: Long,
    val freeDiskBytes: Long,
    val streamingExternal: Boolean,
    val rootPath: String,
)

/**
 * The five-bucket store under one root, mirroring Android's
 * `AssetCacheManager`. The four disk buckets are [PcDiskByteCache]s;
 * `streaming` is EXTERNAL — tracked/cleared only through the injected
 * provider lambdas (default 0 / no-op), never a `DiskByteCache`.
 */
class PcAssetCacheManager(
    rootDir: File,
    // 2048 MiB == DEFAULT_TOTAL_LIMIT_BYTES; a companion const is not
    // visible in a constructor default, so the value is spelled out.
    totalLimitBytes: Long = 2048L * 1024L * 1024L,
    bucketEnabled: Map<PcCacheBucket, Boolean> = PcCacheBucket.entries.associateWith { true },
    private val streamingBytesUsed: () -> Long = { 0L },
    private val clearStreaming: () -> Unit = {},
) {
    private var root: File = rootDir
    private var totalLimit: Long = totalLimitBytes.coerceIn(0, MAX_TOTAL_BYTES)
    private val enabled: MutableMap<PcCacheBucket, Boolean> =
        PcCacheBucket.entries.associateWith { bucketEnabled[it] ?: true }.toMutableMap()

    val sounds = PcDiskByteCache(File(root, PcCacheBucket.SOUNDS.dirName), 0)
    val textures = PcDiskByteCache(File(root, PcCacheBucket.TEXTURES.dirName), 0)
    val meshesAssets = PcDiskByteCache(File(root, PcCacheBucket.MESHES_ASSETS.dirName), 0)
    val downloads = PcDiskByteCache(File(root, PcCacheBucket.DOWNLOADS.dirName), 0)

    init {
        root.mkdirs()
        recomputeLimits()
    }

    /** The disk cache for [bucket], or null for the external STREAMING bucket. */
    fun bucketFor(bucket: PcCacheBucket): PcDiskByteCache? = when (bucket) {
        PcCacheBucket.SOUNDS -> sounds
        PcCacheBucket.TEXTURES -> textures
        PcCacheBucket.MESHES_ASSETS -> meshesAssets
        PcCacheBucket.DOWNLOADS -> downloads
        PcCacheBucket.STREAMING -> null
    }

    fun totalLimitBytes(): Long = totalLimit

    /** This bucket's current byte cap (0 when disabled). */
    fun bucketLimit(bucket: PcCacheBucket): Long {
        if (enabled[bucket] != true) return 0
        val enabledWeight = PcCacheBucket.entries
            .filter { enabled[it] == true }.sumOf { it.weight }
        if (enabledWeight <= 0.0) return 0
        return (totalLimit * bucket.weight / enabledWeight).toLong()
    }

    private fun recomputeLimits() {
        for (bucket in PcCacheBucket.entries) {
            bucketFor(bucket)?.setMaxBytes(bucketLimit(bucket))
        }
    }

    fun setTotalLimitBytes(bytes: Long) {
        totalLimit = bytes.coerceIn(0, MAX_TOTAL_BYTES)
        recomputeLimits()
        enforceGlobalBudget()
    }

    fun setTotalLimitMb(mb: Int) = setTotalLimitBytes(mb.toLong() * 1024L * 1024L)

    fun setBucketEnabled(bucket: PcCacheBucket, isEnabled: Boolean) {
        enabled[bucket] = isEnabled
        recomputeLimits()
    }

    fun isBucketEnabled(bucket: PcCacheBucket): Boolean = enabled[bucket] == true

    /** Move all four disk buckets under [newRoot] (optional old-dir delete). */
    fun configureLocation(newRoot: File, deleteOld: Boolean = false) {
        for (bucket in PcCacheBucket.entries) {
            bucketFor(bucket)?.switchDirectory(File(newRoot, bucket.dirName), deleteOld)
        }
        root = newRoot
    }

    fun clearBucket(bucket: PcCacheBucket) {
        bucketFor(bucket)?.clear() ?: clearStreaming()
    }

    fun clearAll() {
        for (bucket in PcCacheBucket.entries) clearBucket(bucket)
    }

    /** Controllable (disk) bytes only — streaming is external, never trimmed here. */
    fun controllableBytesUsed(): Long =
        listOf(sounds, textures, meshesAssets, downloads).sumOf { it.bytesUsed }

    /**
     * Trim the controllable disk buckets largest-used-first until the
     * global total fits (Android's `enforceGlobalBudget`).
     */
    fun enforceGlobalBudget() {
        while (controllableBytesUsed() > totalLimit) {
            val largest = listOf(sounds, textures, meshesAssets, downloads)
                .maxByOrNull { it.bytesUsed }?.takeIf { it.bytesUsed > 0 } ?: break
            if (!largest.evictEldest()) break
        }
    }

    fun overview(): PcCacheOverview {
        val rows = PcCacheBucket.entries.map { bucket ->
            val disk = bucketFor(bucket)
            if (disk != null) {
                val s = disk.statsSnapshot()
                PcBucketOverview(bucket, s.bytesUsed, bucketLimit(bucket), s.entryCount, s.hits, s.misses, isBucketEnabled(bucket))
            } else {
                PcBucketOverview(bucket, streamingBytesUsed(), bucketLimit(bucket), 0, 0, 0, isBucketEnabled(bucket))
            }
        }
        return PcCacheOverview(
            buckets = rows,
            totalBytesUsed = rows.sumOf { it.bytesUsed },
            totalLimitBytes = totalLimit,
            freeDiskBytes = root.usableSpace,
            streamingExternal = true,
            rootPath = root.absolutePath,
        )
    }

    companion object {
        const val DEFAULT_TOTAL_LIMIT_MB: Int = 2048
        const val MIN_TOTAL_LIMIT_MB: Int = 256
        const val MAX_TOTAL_LIMIT_MB: Int = 102400
        const val MAX_TOTAL_BYTES: Long = 102400L * 1024L * 1024L
        const val MAX_CACHEABLE_ENTRY_BYTES: Int = 32 * 1024 * 1024

        /** B/KB 0dp, MB 1dp, GB 2dp, US locale — Android's `formatBytes` exactly. */
        fun formatBytes(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024L * 1024L -> "${bytes / 1024} KB"
            bytes < 1024L * 1024L * 1024L ->
                String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
        }

        /** "512 MB" / "2 GB" / "100 GB" — Android's `formatMbBudget` exactly. */
        fun formatMbBudget(mb: Int): String = when {
            mb < 1024 -> "$mb MB"
            mb % 1024 == 0 -> "${mb / 1024} GB"
            else -> String.format(Locale.US, "%.1f GB", mb / 1024.0)
        }

        /** Build the manager from [AppConfig]: root `user.dir/Cache/`, stored limits/enables. */
        fun fromConfig(config: AppConfig): PcAssetCacheManager {
            val root = File(System.getProperty("user.dir"), "Cache")
            val enabled = PcCacheBucket.entries.associateWith { bucket ->
                config.cacheBucketEnabled[bucket.dirName] ?: true
            }
            return PcAssetCacheManager(
                rootDir = root,
                totalLimitBytes = config.cacheTotalLimitMb.toLong() * 1024L * 1024L,
                bucketEnabled = enabled,
            )
        }
    }
}
