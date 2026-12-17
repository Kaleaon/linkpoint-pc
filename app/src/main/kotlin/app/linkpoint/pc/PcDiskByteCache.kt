package app.linkpoint.pc

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/**
 * Bridge-local port of the Android trunk's `core/cache/DiskByteCache` +
 * `AssetCacheManager` (Android 5de41303, mirror cycle 75; upload hunks from
 * Android 6bb511b5, mirror cycle 121) — the streaming cache infrastructure,
 * bridge-owned half (C3).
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
 * Rules, adopted verbatim from Android 5de41303, rebalanced by 6bb511b5:
 * - Six buckets under one root (`user.dir/Cache/`): sounds 0.08,
 *   streaming 0.20, textures 0.30, meshes_assets 0.20, gltf_assets 0.15,
 *   downloads 0.07 (weights sum to 1.0; a disabled bucket drops out and
 *   the remainder re-scales). Total default 2048 MiB, min 256 MiB, max 100 GiB.
 * - File names are lowercase-hex SHA-256 of the key + `.dat` (R-06/U-41:
 *   no asset UUIDs or readable names on disk). Writes are atomic
 *   (`.tmp` → rename to `.dat`).
 * - LRU eviction, least-recently-used first; a `put` trims room BEFORE
 *   writing, then trims again after; the global budget trims the
 *   controllable disk buckets in purge-priority order (6bb511b5: was
 *   largest-used-first). `purgePriority` lower = purged first, so avatar
 *   glTF/textures survive longest.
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
 * Thread-safety: [PcDiskByteCache] uses [lock] strictly for in-memory
 * metadata (`dir`, `maxBytes`, `entries`, `totalBytes`, `hits`, `misses`)
 * and performs all disk reads, writes, renames, mtime touches, and deletes
 * outside the lock so concurrent callers do not serialize on I/O.
 */

/** The six cache buckets, dir names + weights verbatim from Android 6bb511b5. */
enum class PcCacheBucket(
    val dirName: String,
    val label: String,
    val description: String,
    val weight: Double,
    /** Lower numbers are purged first when disk space is tight, so avatar glTF/meshes/textures survive longer. */
    val purgePriority: Int,
) {
    SOUNDS("sounds", "Sounds", "Fetched sound assets (Ogg bytes)", 0.08, 1),
    STREAMING("streaming", "Streaming media", "Finite streams + HLS segments (external store)", 0.20, 2),
    TEXTURES("textures", "Textures", "Fetched texture assets", 0.30, 4),
    MESHES_ASSETS("meshes_assets", "Meshes & sculpts", "Fetched mesh / sculpt / material assets", 0.20, 3),
    GLTF_ASSETS("gltf_assets", "glTF & PBR Assets", "glTF 2.0 PBR materials, converted .glb/.gltf models & avatar PBR data", 0.15, 5),
    DOWNLOADS("downloads", "Downloads", "Map tiles, playlists, web images (HTTP cache)", 0.07, 0),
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

/** Result of a purge/eviction sweep (additive `+`). */
data class PcPurgeResult(
    val filesRemoved: Int = 0,
    val bytesFreed: Long = 0L,
) {
    operator fun plus(other: PcPurgeResult): PcPurgeResult =
        PcPurgeResult(filesRemoved + other.filesRemoved, bytesFreed + other.bytesFreed)
}

/** Threshold policy controlling automatic background eviction of older cached assets. */
data class PcDiskSpacePolicy(
    /** Minimum free disk headroom to preserve; dropping below triggers automatic oldest-first purging. */
    val minFreeDiskBytes: Long = DEFAULT_MIN_FREE_DISK_MB.toLong() * 1024L * 1024L,
    /** Cache utilization ratio (0..1) that triggers proactive trimming down to [lowWaterRatio]. */
    val highWaterRatio: Float = 0.90f,
    /** Target utilization ratio (0..1) after a high-water purge sweep. */
    val lowWaterRatio: Float = 0.75f,
    /** Maximum untouched age before an asset becomes eligible for periodic stale eviction (0 disables). */
    val maxAssetAgeMs: Long = DEFAULT_MAX_ASSET_AGE_MS,
    /** Master switch for automatic threshold-based purging. */
    val autoPurgeEnabled: Boolean = true,
) {
    companion object {
        const val MIN_FREE_DISK_MB: Int = 128
        const val DEFAULT_MIN_FREE_DISK_MB: Int = 512
        const val MAX_FREE_DISK_MB: Int = 4096
        const val DEFAULT_MAX_ASSET_AGE_MS: Long = 14L * 24L * 60L * 60L * 1000L // 14 days
    }
}

enum class PcPurgeReason {
    NONE,
    LOW_DISK_SPACE,
    CACHE_HIGH_WATER,
    STALE_AGE,
    MANUAL_MAINTENANCE,
}

data class PcAutoPurgeSummary(
    val filesRemoved: Int = 0,
    val bytesFreed: Long = 0L,
    val reason: PcPurgeReason = PcPurgeReason.NONE,
    val timestampMs: Long = 0L,
    val diskPressureActive: Boolean = false,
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

    /** Optional hook invoked after a new entry is persisted so background monitors can schedule threshold checks. */
    @Volatile var onBytesWritten: ((bytesWritten: Long) -> Unit)? = null

    /** Optional read-through hook for in-flight background writes not yet flushed to disk. */
    @Volatile var pendingReader: ((key: String) -> ByteArray?)? = null

    /** Optional async write-behind hook; returns true when the write was accepted for background persistence. */
    @Volatile var backgroundWriter: ((key: String, data: ByteArray, timestampMs: Long) -> Boolean)? = null

    /** File names (hash + `.dat`) in access order — eldest first. Values are sizes. */
    private val entries = LinkedHashMap<String, Long>(16, 0.75f, true)
    private var totalBytes: Long = 0L
    private var hits: Long = 0
    private var misses: Long = 0

    init {
        dir.mkdirs()
        val scanned = scanDirectory(dir)
        val victims = synchronized(lock) {
            rescanLocked(scanned)
        }
        deleteVictims(victims)
    }

    private fun fileFor(key: String): File = File(dir, pcCacheFileName(key))

    private fun putEntryLocked(name: String, size: Long) {
        entries.remove(name)?.let { oldSize -> totalBytes -= oldSize }
        entries[name] = size
        totalBytes += size
    }

    private fun removeEntryLocked(name: String): Long? {
        val oldSize = entries.remove(name) ?: return null
        totalBytes -= oldSize
        return oldSize
    }

    /** Scan [targetDir] outside [lock]: delete stray `.tmp` files and return `.dat` entries oldest-first. */
    private fun scanDirectory(targetDir: File): List<Pair<String, Long>> {
        val allFiles = targetDir.listFiles() ?: return emptyList()
        val datFiles = mutableListOf<File>()
        for (f in allFiles) {
            if (!f.isFile) continue
            if (f.name.endsWith(".tmp")) {
                runCatching { f.delete() }
            } else if (f.name.endsWith(".dat")) {
                datFiles += f
            }
        }
        datFiles.sortBy { it.lastModified() }
        return datFiles.map { it.name to it.length() }
    }

    /** Rebuild [entries] and [totalBytes] from a directory scan and return trim victims. Caller must hold [lock]. */
    private fun rescanLocked(scanned: List<Pair<String, Long>>): List<Pair<File, Long>> {
        entries.clear()
        totalBytes = 0L
        for ((name, size) in scanned) {
            entries[name] = size
            totalBytes += size
        }
        return collectTrimVictimsLocked(maxBytes)
    }

    /** Bytes currently stored. */
    val bytesUsed: Long
        get() = synchronized(lock) { totalBytes }

    /** Entries currently stored. */
    val entryCount: Int
        get() = synchronized(lock) { entries.size }

    fun statsSnapshot(): PcCacheStats = synchronized(lock) {
        PcCacheStats(bytesUsed = totalBytes, entryCount = entries.size, hits = hits, misses = misses)
    }

    /** Current byte cap (0 when the bucket is effectively disabled). */
    fun maxBytes(): Long = synchronized(lock) { maxBytes }

    /** True when [key]'s file exists on disk (does not count as an access). */
    fun contains(key: String): Boolean {
        if (pendingReader?.invoke(key) != null) return true
        val file = synchronized(lock) { fileFor(key) }
        return file.isFile
    }

    /** Read [key]'s bytes, or null on a miss / unreadable entry (which is dropped). */
    fun get(key: String): ByteArray? {
        pendingReader?.invoke(key)?.let { pending ->
            synchronized(lock) { hits++ }
            return pending
        }
        val fileName = pcCacheFileName(key)
        val (snapshotDir, file) = synchronized(lock) { dir to File(dir, fileName) }
        if (!file.isFile) {
            synchronized(lock) {
                misses++
                if (dir == snapshotDir) removeEntryLocked(fileName)
            }
            return null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes == null) {
            synchronized(lock) {
                misses++
                if (dir == snapshotDir) removeEntryLocked(fileName)
            }
            runCatching { file.delete() }
            return null
        }
        synchronized(lock) {
            hits++
            // Touch: refresh the access order only if still tracked in the same dir
            // (avoids reviving an entry concurrently removed by evict/clear).
            if (dir == snapshotDir && entries.containsKey(fileName)) {
                putEntryLocked(fileName, bytes.size.toLong())
            }
        }
        // Refresh mtime outside lock so a later init scan orders by true recency.
        runCatching { file.setLastModified(System.currentTimeMillis()) }
        return bytes
    }

    /**
     * Store [data] under [key]. Refuses empty data, oversize entries
     * (`size > maxBytes`), or a non-positive [maxBytes] — exactly the
     * Android rules. Returns false on a refusal or a write failure.
     * When a [backgroundWriter] accepts the write, the bytes are persisted
     * asynchronously and reads are served from [pendingReader] until the
     * flush lands; [timestampMs] becomes the entry's last-modified time.
     */
    fun put(key: String, data: ByteArray, timestampMs: Long = System.currentTimeMillis()): Boolean {
        val allowed = synchronized(lock) {
            !(data.isEmpty() || maxBytes <= 0 || data.size > maxBytes)
        }
        if (!allowed) return false
        val writer = backgroundWriter
        if (writer != null && writer(key, data, timestampMs)) return true
        return putImmediate(key, data, timestampMs)
    }

    /** Synchronous disk write used directly or by [PcBackgroundAssetCacheEngine]'s IO worker. */
    fun putImmediate(key: String, data: ByteArray, timestampMs: Long = System.currentTimeMillis()): Boolean {
        val (snapshotDir, preTrimVictims) = synchronized(lock) {
            if (data.isEmpty() || maxBytes <= 0 || data.size > maxBytes) return false
            dir to collectTrimVictimsLocked(maxBytes - data.size)
        }
        deleteVictims(preTrimVictims)

        val hash = sha256Hex(key.encodeToByteArray())
        val fileName = "$hash.dat"
        val file = File(snapshotDir, fileName)
        val tmp = File(snapshotDir, "$hash.${UUID.randomUUID()}.tmp")
        val written = runCatching {
            tmp.outputStream().use { it.write(data) }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                if (!tmp.renameTo(file)) {
                    // renameTo is not guaranteed across filesystems; copy
                    // + delete is the fallback, same bytes either way.
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
            true
        }.getOrDefault(false)
        if (!written) {
            runCatching { tmp.delete() }
            return false
        }
        runCatching { file.setLastModified(timestampMs) }

        var shouldDeleteOrphan = false
        val postTrimVictims = synchronized(lock) {
            if (dir != snapshotDir) {
                return false
            }
            if (maxBytes <= 0 || data.size > maxBytes) {
                shouldDeleteOrphan = true
                emptyList()
            } else {
                putEntryLocked(fileName, data.size.toLong())
                collectTrimVictimsLocked(maxBytes)
            }
        }
        if (shouldDeleteOrphan) {
            runCatching { file.delete() }
            return false
        }
        deleteVictims(postTrimVictims)
        onBytesWritten?.invoke(data.size.toLong())
        return true
    }

    /** Drop every entry + counters + dir contents. */
    fun clear() {
        val snapshotDir = synchronized(lock) {
            entries.clear()
            totalBytes = 0L
            hits = 0
            misses = 0
            dir
        }
        snapshotDir.listFiles()?.forEach { deleteRecursively(it) }
    }

    /** Delete [key]'s entry if present. */
    fun evict(key: String): Boolean {
        val fileName = pcCacheFileName(key)
        val (file, wasInEntries) = synchronized(lock) {
            File(dir, fileName) to (removeEntryLocked(fileName) != null)
        }
        val deleted = file.delete()
        return wasInEntries || deleted
    }

    /** Remove the least-recently-used entries until [bytesToFree] is freed; returns how much was removed. */
    fun evictOldest(bytesToFree: Long): PcPurgeResult {
        val victims = synchronized(lock) {
            var remaining = bytesToFree
            val collected = mutableListOf<Pair<File, Long>>()
            while (remaining > 0) {
                val oldest = entries.entries.firstOrNull() ?: break
                entries.remove(oldest.key)
                totalBytes -= oldest.value
                collected += File(dir, oldest.key) to oldest.value
                remaining -= oldest.value
            }
            collected
        }
        return deleteVictims(victims)
    }

    /** Remove entries whose last access is older than [cutoffMs]; returns how much was removed. */
    fun purgeOlderThan(cutoffMs: Long): PcPurgeResult {
        val (snapshotDir, candidates) = synchronized(lock) {
            dir to entries.entries.map { it.key to it.value }
        }
        val expired = mutableListOf<Pair<String, File>>()
        for ((name, _) in candidates) {
            val file = File(snapshotDir, name)
            val lastAccess = if (file.isFile) file.lastModified() else Long.MAX_VALUE
            if (lastAccess < cutoffMs) {
                expired += name to file
            }
        }
        if (expired.isEmpty()) return PcPurgeResult()
        val victims = synchronized(lock) {
            if (dir != snapshotDir) return PcPurgeResult()
            val collected = mutableListOf<Pair<File, Long>>()
            for ((name, file) in expired) {
                val size = removeEntryLocked(name) ?: continue
                collected += file to size
            }
            collected
        }
        return deleteVictims(victims)
    }

    /** Evict eldest-first until [bytesUsed] <= [limit]. Returns entries evicted. */
    fun trimToSize(limit: Long): Int {
        val victims = synchronized(lock) { collectTrimVictimsLocked(limit) }
        return deleteVictims(victims).filesRemoved
    }

    /** Collect and remove least-recently-used entries until [totalBytes] <= [limit]. Caller must hold [lock]. */
    private fun collectTrimVictimsLocked(limit: Long = maxBytes): List<Pair<File, Long>> {
        if (totalBytes <= limit || entries.isEmpty()) return emptyList()
        val victims = mutableListOf<Pair<File, Long>>()
        while (totalBytes > limit && entries.isNotEmpty()) {
            val oldest = entries.entries.firstOrNull() ?: break
            entries.remove(oldest.key)
            totalBytes -= oldest.value
            victims += File(dir, oldest.key) to oldest.value
        }
        return victims
    }

    private fun deleteVictims(victims: List<Pair<File, Long>>): PcPurgeResult {
        if (victims.isEmpty()) return PcPurgeResult()
        var removed = 0
        var freed = 0L
        for ((file, size) in victims) {
            if (file.delete()) {
                removed++
                freed += size
            }
        }
        return PcPurgeResult(removed, freed)
    }

    /** Evict the single eldest entry. False when empty. */
    fun evictEldest(): Boolean {
        val victim = synchronized(lock) {
            val eldest = entries.entries.firstOrNull() ?: return false
            entries.remove(eldest.key)
            totalBytes -= eldest.value
            File(dir, eldest.key)
        }
        victim.delete()
        return true
    }

    /** Change the size cap, trimming at once (a 0 cap evicts everything). */
    fun setMaxBytes(newMaxBytes: Long) {
        val victims = synchronized(lock) {
            maxBytes = newMaxBytes.coerceAtLeast(0)
            collectTrimVictimsLocked(maxBytes)
        }
        deleteVictims(victims)
    }

    /**
     * Move this bucket to [newDir] (Android's `switchDirectory`). Files
     * that cannot move stay behind; when [clearOld] is true the old
     * directory's remaining contents are deleted.
     */
    fun switchDirectory(newDir: File, clearOld: Boolean = false) {
        val oldDir = synchronized(lock) {
            if (newDir == dir) return
            dir
        }
        newDir.mkdirs()
        oldDir.listFiles()?.forEach { f ->
            if (f.isFile) runCatching { f.renameTo(File(newDir, f.name)) }
        }
        if (clearOld) oldDir.listFiles()?.forEach { deleteRecursively(it) }
        val scanned = scanDirectory(newDir)
        val victims = synchronized(lock) {
            dir = newDir
            rescanLocked(scanned)
        }
        deleteVictims(victims)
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
    val totalAutoPurgedFiles: Long = 0L,
    val totalAutoPurgedBytes: Long = 0L,
    val lastAutoPurgeMs: Long = 0L,
    val lastPurgeReason: PcPurgeReason = PcPurgeReason.NONE,
    val diskSpacePolicy: PcDiskSpacePolicy = PcDiskSpacePolicy(),
    val diskPressureActive: Boolean = false,
)

/**
 * The six-bucket store under one root, mirroring Android's
 * `AssetCacheManager`. The five disk buckets are [PcDiskByteCache]s;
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
    initialPolicy: PcDiskSpacePolicy = PcDiskSpacePolicy(),
    private val freeSpaceProvider: (File) -> Long = { file -> file.usableSpace },
) {
    private var root: File = rootDir

    /** The active cache root directory. */
    fun rootDir(): File = root
    private var totalLimit: Long = totalLimitBytes.coerceIn(0, MAX_TOTAL_BYTES)
    private val enabled: MutableMap<PcCacheBucket, Boolean> =
        PcCacheBucket.entries.associateWith { bucketEnabled[it] ?: true }.toMutableMap()

    var policy: PcDiskSpacePolicy = initialPolicy
        private set

    var totalAutoPurgedFiles: Long = 0L
        private set
    var totalAutoPurgedBytes: Long = 0L
        private set
    var lastAutoPurgeMs: Long = 0L
        private set
    var lastPurgeReason: PcPurgeReason = PcPurgeReason.NONE
        private set

    val sounds = PcDiskByteCache(File(root, PcCacheBucket.SOUNDS.dirName), 0)
    val textures = PcDiskByteCache(File(root, PcCacheBucket.TEXTURES.dirName), 0)
    val meshesAssets = PcDiskByteCache(File(root, PcCacheBucket.MESHES_ASSETS.dirName), 0)
    val gltfAssets = PcDiskByteCache(File(root, PcCacheBucket.GLTF_ASSETS.dirName), 0)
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
        PcCacheBucket.GLTF_ASSETS -> gltfAssets
        PcCacheBucket.DOWNLOADS -> downloads
        PcCacheBucket.STREAMING -> null
    }

    /** The five disk caches in purge-priority order (DOWNLOADS first, GLTF_ASSETS last). */
    fun allDiskCaches(): List<Pair<PcCacheBucket, PcDiskByteCache>> =
        PcCacheBucket.entries.filter { it != PcCacheBucket.STREAMING }
            .sortedBy { it.purgePriority }
            .mapNotNull { bucket -> bucketFor(bucket)?.let { bucket to it } }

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

    /** Move all five disk buckets under [newRoot] (optional old-dir delete). */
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
        listOf(sounds, textures, meshesAssets, gltfAssets, downloads).sumOf { it.bytesUsed }

    /** Bytes used across every bucket, including the external streaming store. */
    private fun totalBytesUsedLocked(): Long =
        controllableBytesUsed() + streamingBytesUsed()

    /** Free disk space under the store root (provider-injected for testability). */
    fun queryFreeDiskBytesLocked(): Long = freeSpaceProvider(root)

    /**
     * Trim the controllable disk buckets in purge-priority order
     * (DOWNLOADS first, GLTF_ASSETS last) until the global total fits.
     */
    fun enforceGlobalBudget() {
        val overflow = controllableBytesUsed() - totalLimit
        if (overflow > 0) purgeOldestAcrossBucketsLocked(overflow)
    }

    /**
     * Evict oldest-first across buckets in purge-priority order until
     * [bytesToFree] is freed; returns how much was removed.
     */
    fun purgeOldestAcrossBucketsLocked(bytesToFree: Long): PcPurgeResult {
        var remaining = bytesToFree
        var result = PcPurgeResult()
        for ((_, cache) in allDiskCaches()) {
            if (remaining <= 0) break
            val reclaimed = cache.evictOldest(remaining)
            result += reclaimed
            remaining -= reclaimed.bytesFreed
        }
        return result
    }

    /**
     * Run one background maintenance sweep: stale-age eviction, low-disk
     * eviction, and high-water trimming, in that order. Returns the
     * sweep's totals with the reason for the most aggressive stage that
     * ran (NONE when nothing was removed). A caller-supplied [nowMs]
     * keeps the sweep deterministic in tests; [forceSweep] re-runs the
     * stale sweep even when the periodic throttle (45 s) has not elapsed.
     */
    fun autoPurgeIfNeeded(nowMs: Long, forceSweep: Boolean = false): PcAutoPurgeSummary {
        var total = PcPurgeResult()
        var reason = PcPurgeReason.NONE
        // Free space at sweep start; reclaimed bytes are added to it (the
        // provider is a point-in-time reading, so a fixed test provider
        // would otherwise report pressure forever).
        val freeDiskAtStart = queryFreeDiskBytesLocked()

        // 1) Stale-age sweep (throttled to once per 45 s unless forced).
        if (forceSweep || nowMs - lastAutoPurgeMs >= STALE_SWEEP_THROTTLE_MS) {
            if (policy.maxAssetAgeMs > 0) {
                val cutoff = nowMs - policy.maxAssetAgeMs
                for ((_, cache) in allDiskCaches()) total += cache.purgeOlderThan(cutoff)
            }
            if (total.filesRemoved > 0) reason = PcPurgeReason.STALE_AGE
        }

        // 2) Low-disk eviction: preserve minFree, plus a minFree/6 headroom capped at 128 MiB.
        if (policy.autoPurgeEnabled) {
            val liveFreeDisk = maxOf(freeDiskAtStart, freeDiskAtStart + total.bytesFreed)
            if (liveFreeDisk < policy.minFreeDiskBytes) {
                val headroom = minOf(policy.minFreeDiskBytes / 6L, 128L * 1024L * 1024L)
                val target = policy.minFreeDiskBytes + headroom
                val reclaimed = purgeOldestAcrossBucketsLocked(target - liveFreeDisk)
                total += reclaimed
                if (total.filesRemoved > 0) reason = PcPurgeReason.LOW_DISK_SPACE
            }
        }

        // 3) High-water trimming down to lowWaterRatio of the total limit.
        if (policy.autoPurgeEnabled) {
            val used = totalBytesUsedLocked()
            val highWaterBytes = (totalLimit * policy.highWaterRatio).toLong()
            if (used > highWaterBytes) {
                val targetBytes = (totalLimit * policy.lowWaterRatio).toLong()
                val reclaimed = purgeOldestAcrossBucketsLocked(used - targetBytes)
                total += reclaimed
                if (total.filesRemoved > 0 && reason == PcPurgeReason.NONE) reason = PcPurgeReason.CACHE_HIGH_WATER
            }
        }

        val finalFree = maxOf(queryFreeDiskBytesLocked(), freeDiskAtStart + total.bytesFreed)
        val diskPressureActive = policy.minFreeDiskBytes > 0 &&
            finalFree < policy.minFreeDiskBytes
        totalAutoPurgedFiles += total.filesRemoved
        totalAutoPurgedBytes += total.bytesFreed
        if (total.filesRemoved > 0) {
            lastAutoPurgeMs = nowMs
            lastPurgeReason = reason
        }
        return PcAutoPurgeSummary(total.filesRemoved, total.bytesFreed, reason, nowMs, diskPressureActive)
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
            freeDiskBytes = queryFreeDiskBytesLocked(),
            streamingExternal = true,
            rootPath = root.absolutePath,
            totalAutoPurgedFiles = totalAutoPurgedFiles,
            totalAutoPurgedBytes = totalAutoPurgedBytes,
            lastAutoPurgeMs = lastAutoPurgeMs,
            lastPurgeReason = lastPurgeReason,
            diskSpacePolicy = policy,
            diskPressureActive = policy.minFreeDiskBytes > 0 && queryFreeDiskBytesLocked() < policy.minFreeDiskBytes,
        )
    }

    /** Replace the threshold policy (coercions per Android's `setDiskSpacePolicy`). */
    fun setDiskSpacePolicy(newPolicy: PcDiskSpacePolicy) {
        policy = newPolicy.copy(
            minFreeDiskBytes = newPolicy.minFreeDiskBytes.coerceIn(
                PcDiskSpacePolicy.MIN_FREE_DISK_MB.toLong() * 1024L * 1024L,
                PcDiskSpacePolicy.MAX_FREE_DISK_MB.toLong() * 1024L * 1024L,
            ),
            highWaterRatio = newPolicy.highWaterRatio.coerceIn(0.50f, 0.99f),
            lowWaterRatio = newPolicy.lowWaterRatio.coerceIn(0.25f, newPolicy.highWaterRatio.coerceIn(0.50f, 0.99f)),
            maxAssetAgeMs = newPolicy.maxAssetAgeMs.coerceAtLeast(0),
        )
    }

    fun diskSpacePolicy(): PcDiskSpacePolicy = policy

    companion object {
        const val DEFAULT_TOTAL_LIMIT_MB: Int = 2048
        const val MIN_TOTAL_LIMIT_MB: Int = 256
        const val MAX_TOTAL_LIMIT_MB: Int = 102400
        const val MAX_TOTAL_BYTES: Long = 102400L * 1024L * 1024L
        const val MAX_CACHEABLE_ENTRY_BYTES: Int = 32 * 1024 * 1024
        const val STALE_SWEEP_THROTTLE_MS: Long = 45_000L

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

        /** Build the manager from [AppConfig]: root `[AppDataPaths.dataDir]/Cache/`, stored limits/enables. */
        fun fromConfig(config: AppConfig): PcAssetCacheManager {
            val root = AppDataPaths.file("Cache")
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
