package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.directory.EventHit
import app.linkpoint.core.directory.PlaceHit
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.core.profile.ProfilePickDetail
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A single world destination stored in teleport history or favorites.
 * Coordinates are clamped to the Second Life / OpenSim region bounds
 * (x/y 0..255, z 0..4095) matching [PcSlurlParser].
 */
data class TeleportLocation(
    val region: String,
    val x: Int = PcSlurlParser.DEFAULT_X,
    val y: Int = PcSlurlParser.DEFAULT_Y,
    val z: Int = PcSlurlParser.DEFAULT_Z,
    val label: String = "",
    val timestampMs: Long = 0L,
) {
    val clampedX: Int get() = x.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
    val clampedY: Int get() = y.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
    val clampedZ: Int get() = z.coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z)

    fun normalized(): TeleportLocation = copy(
        region = region.trim(),
        x = clampedX,
        y = clampedY,
        z = clampedZ,
        label = label.trim(),
    )

    fun toCoordinatePath(): String = "${region.trim()}/$clampedX/$clampedY/$clampedZ"

    fun toSlurlTarget(): TeleportPanel.SlurlTeleportTarget =
        TeleportPanel.SlurlTeleportTarget(region.trim(), clampedX, clampedY, clampedZ)

    fun toDisplayLabel(): String {
        val r = region.trim()
        val coords = "$r ($clampedX, $clampedY, $clampedZ)"
        val trimmedLabel = label.trim()
        return if (trimmedLabel.isNotEmpty() && !trimmedLabel.equals(r, ignoreCase = true)) {
            "$trimmedLabel — $coords"
        } else {
            coords
        }
    }

    fun sameDestination(other: TeleportLocation): Boolean =
        region.trim().equals(other.region.trim(), ignoreCase = true) &&
            clampedX == other.clampedX &&
            clampedY == other.clampedY &&
            clampedZ == other.clampedZ
}

/**
 * Bounded teleport history with browser-style Back / Forward cursor navigation.
 *
 * Consecutive arrivals in the same region (such as frequent `session.region`
 * position updates while walking) do not create duplicate history entries.
 * Navigating Back/Forward moves [cursor] without dropping forward entries; a
 * subsequent arrival in a different region truncates forward entries and
 * appends the new destination.
 */
class TeleportHistory(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    initialEntries: List<TeleportLocation> = emptyList(),
    initialCursor: Int = if (initialEntries.isEmpty()) -1 else initialEntries.lastIndex,
) {
    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 50
    }

    private val _entries: MutableList<TeleportLocation> = initialEntries
        .map { it.normalized() }
        .filter { it.region.isNotEmpty() }
        .takeLast(maxEntries.coerceAtLeast(1))
        .toMutableList()

    var cursor: Int = if (_entries.isEmpty()) -1 else initialCursor.coerceIn(0, _entries.lastIndex)
        private set

    val entries: List<TeleportLocation> get() = _entries.toList()
    val current: TeleportLocation? get() = _entries.getOrNull(cursor)
    val canGoBack: Boolean get() = cursor > 0
    val canGoForward: Boolean get() = cursor >= 0 && cursor < _entries.lastIndex

    /** Most-recent-first list for UI display. */
    fun recentEntries(): List<TeleportLocation> = _entries.asReversed()

    /**
     * Record a region arrival. Returns true if the history list changed.
     *
     * If the arrival is in the same region as [current], the entry is not
     * duplicated (and forward history is preserved).
     */
    fun recordArrival(location: TeleportLocation): Boolean {
        val norm = location.normalized()
        if (norm.region.isEmpty()) return false
        val cur = current
        if (cur != null && cur.region.equals(norm.region, ignoreCase = true)) {
            return false
        }
        if (cursor in 0 until _entries.lastIndex) {
            _entries.subList(cursor + 1, _entries.size).clear()
        }
        _entries.add(norm)
        val bound = maxEntries.coerceAtLeast(1)
        if (_entries.size > bound) {
            val overflow = _entries.size - bound
            _entries.subList(0, overflow).clear()
        }
        cursor = _entries.lastIndex
        return true
    }

    /** Move cursor one step back and return the target location, or null if at start. */
    fun stepBack(): TeleportLocation? {
        if (!canGoBack) return null
        cursor -= 1
        return _entries[cursor]
    }

    /** Move cursor one step forward and return the target location, or null if at end. */
    fun stepForward(): TeleportLocation? {
        if (!canGoForward) return null
        cursor += 1
        return _entries[cursor]
    }
}

// ---- Per-account atomic persistence (WaypointStore pattern) --------------------

private fun escapeTeleportField(value: String): String = buildString(value.length) {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(ch)
        }
    }
}

private fun unescapeTeleportField(value: String): String? {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        if (ch == '\\') {
            if (i + 1 >= value.length) return null
            when (value[i + 1]) {
                '\\' -> out.append('\\')
                't' -> out.append('\t')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                else -> return null
            }
            i += 2
        } else {
            out.append(ch)
            i += 1
        }
    }
    return out.toString()
}

private fun serializeTeleportLocationLine(prefix: String, loc: TeleportLocation): String {
    val norm = loc.normalized()
    return "$prefix=${norm.clampedX}\t${norm.clampedY}\t${norm.clampedZ}\t${norm.timestampMs}\t" +
        "${escapeTeleportField(norm.region)}\t${escapeTeleportField(norm.label)}"
}

private fun parseTeleportLocationPayload(payload: String): TeleportLocation? {
    val parts = payload.split('\t')
    if (parts.size != 6) return null
    val x = parts[0].toIntOrNull() ?: return null
    val y = parts[1].toIntOrNull() ?: return null
    val z = parts[2].toIntOrNull() ?: return null
    val ts = parts[3].toLongOrNull() ?: return null
    val region = unescapeTeleportField(parts[4])?.trim() ?: return null
    if (region.isEmpty()) return null
    val label = unescapeTeleportField(parts[5]) ?: return null
    return TeleportLocation(
        region = region,
        x = x.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY),
        y = y.coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY),
        z = z.coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z),
        label = label.trim(),
        timestampMs = ts,
    )
}

/**
 * Per-account persistent teleport history store.
 *
 * Uses [AtomicFiles.writeText] matching [WaypointStore]. Corrupt files fail
 * safe to an empty [TeleportHistory] without deleting the file on disk.
 */
object TeleportHistoryStore {
    const val FILE_HEADER: String = "# linkpoint-teleport-history v1"
    private const val FILE_PREFIX: String = "teleport-history-"
    private const val FILE_SUFFIX: String = ".txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun historyFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    fun serialize(history: TeleportHistory): String = buildString {
        appendLine(FILE_HEADER)
        appendLine("cursor=${history.cursor}")
        for (entry in history.entries) {
            appendLine(serializeTeleportLocationLine("entry", entry))
        }
    }

    /** Fail-safe parse: returns null on missing/wrong header or any malformed line. */
    fun parse(text: String?, maxEntries: Int = TeleportHistory.DEFAULT_MAX_ENTRIES): TeleportHistory? {
        if (text == null) return null
        val nonEmpty = text.lines().map { it.trimEnd('\r') }.filter { it.trim().isNotEmpty() }
        if (nonEmpty.isEmpty() || nonEmpty.first().trim() != FILE_HEADER) return null

        var cursor: Int? = null
        val entries = mutableListOf<TeleportLocation>()
        for (rawLine in nonEmpty.drop(1)) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("#")) continue
            val eq = rawLine.indexOf('=')
            if (eq <= 0) return null
            val key = rawLine.substring(0, eq).trim()
            val value = rawLine.substring(eq + 1)
            when (key) {
                "cursor" -> {
                    cursor = value.trim().toIntOrNull() ?: return null
                }
                "entry" -> {
                    val loc = parseTeleportLocationPayload(value) ?: return null
                    entries.add(loc)
                }
                else -> return null
            }
        }
        val parsedCursor = cursor ?: return null
        if (entries.isEmpty()) {
            if (parsedCursor != -1) return null
            return TeleportHistory(maxEntries = maxEntries)
        }
        if (parsedCursor !in entries.indices) return null
        return TeleportHistory(maxEntries = maxEntries, initialEntries = entries, initialCursor = parsedCursor)
    }

    /** Load per-account history. Corrupt files return empty history and are never deleted on read. */
    fun load(
        gridKey: String,
        username: String,
        dir: File = appDir(),
        maxEntries: Int = TeleportHistory.DEFAULT_MAX_ENTRIES,
    ): TeleportHistory {
        val file = historyFile(gridKey, username, dir)
        if (!file.isFile) return TeleportHistory(maxEntries = maxEntries)
        return runCatching { parse(file.readText(), maxEntries) }.getOrNull()
            ?: TeleportHistory(maxEntries = maxEntries)
    }

    /** Save history atomically via [AtomicFiles.writeText]. */
    fun save(history: TeleportHistory, gridKey: String, username: String, dir: File = appDir()): Boolean {
        val file = historyFile(gridKey, username, dir)
        return runCatching { AtomicFiles.writeText(file, serialize(history)) }.getOrDefault(false)
    }
}

/**
 * Per-account persistent pinned teleport favorites store.
 *
 * Uses [AtomicFiles.writeText] matching [WaypointStore]. Corrupt files fail
 * safe to an empty list without deleting the file on disk.
 */
object TeleportFavoritesStore {
    const val FILE_HEADER: String = "# linkpoint-teleport-favorites v1"
    private const val FILE_PREFIX: String = "teleport-favorites-"
    private const val FILE_SUFFIX: String = ".txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun favoritesFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    fun serialize(favorites: List<TeleportLocation>): String = buildString {
        appendLine(FILE_HEADER)
        for (fav in favorites) {
            appendLine(serializeTeleportLocationLine("favorite", fav))
        }
    }

    /** Fail-safe parse: returns null on missing/wrong header or any malformed line. */
    fun parse(text: String?): List<TeleportLocation>? {
        if (text == null) return null
        val nonEmpty = text.lines().map { it.trimEnd('\r') }.filter { it.trim().isNotEmpty() }
        if (nonEmpty.isEmpty() || nonEmpty.first().trim() != FILE_HEADER) return null

        val out = mutableListOf<TeleportLocation>()
        for (rawLine in nonEmpty.drop(1)) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("#")) continue
            val eq = rawLine.indexOf('=')
            if (eq <= 0) return null
            val key = rawLine.substring(0, eq).trim()
            val value = rawLine.substring(eq + 1)
            if (key != "favorite") return null
            val loc = parseTeleportLocationPayload(value) ?: return null
            out.add(loc)
        }
        return out
    }

    /** Load per-account favorites. Corrupt files return an empty list and are never deleted on read. */
    fun load(gridKey: String, username: String, dir: File = appDir()): List<TeleportLocation> {
        val file = favoritesFile(gridKey, username, dir)
        if (!file.isFile) return emptyList()
        return runCatching { parse(file.readText()) }.getOrNull() ?: emptyList()
    }

    /** Save favorites atomically via [AtomicFiles.writeText]. */
    fun save(favorites: List<TeleportLocation>, gridKey: String, username: String, dir: File = appDir()): Boolean {
        val file = favoritesFile(gridKey, username, dir)
        return runCatching { AtomicFiles.writeText(file, serialize(favorites)) }.getOrDefault(false)
    }
}

// ---- Destination resolution seam ----------------------------------------------

/** Result of resolving a UI hit (Place, Event, Pick, Waypoint, or raw input) to a teleport target. */
sealed class TeleportResolution {
    data class Target(val location: TeleportLocation) : TeleportResolution()
    data class Unavailable(val reason: String) : TeleportResolution()
}

/** Format a [TeleportResolution] into the user-facing status line shown by teleport panels. */
internal fun TeleportResolution.toStatusMessage(): String = when (this) {
    is TeleportResolution.Target -> "Teleporting to ${location.toDisplayLabel()}…"
    is TeleportResolution.Unavailable -> reason
}

/**
 * Seam for resolving directory hits, resident picks, and minimap waypoints into
 * concrete [TeleportLocation] targets. When the core protocol has not exposed a
 * detail lookup (e.g., `PlaceHit` and `EventHit` omit region names and
 * coordinates), resolvers return [TeleportResolution.Unavailable] with an honest
 * explanation rather than inventing coordinates.
 */
interface TeleportDestinationResolver {
    fun resolvePlace(hit: PlaceHit): TeleportResolution
    fun resolveEvent(hit: EventHit): TeleportResolution
    fun resolvePick(detail: ProfilePickDetail): TeleportResolution
    fun resolveWaypoint(waypoint: Waypoint?): TeleportResolution
}

object DefaultTeleportDestinationResolver : TeleportDestinationResolver {
    override fun resolvePlace(hit: PlaceHit): TeleportResolution =
        TeleportResolution.Unavailable(
            "Teleport unavailable for \"${hit.name.ifBlank { hit.parcelId.toString() }}\": " +
                "grid directory place results do not include region coordinates yet.",
        )

    override fun resolveEvent(hit: EventHit): TeleportResolution =
        TeleportResolution.Unavailable(
            "Teleport unavailable for \"${hit.name.ifBlank { "Event ${hit.eventId}" }}\": " +
                "grid directory event results do not include region coordinates yet.",
        )

    override fun resolvePick(detail: ProfilePickDetail): TeleportResolution {
        val sim = detail.simName.trim()
        if (sim.isEmpty()) {
            return TeleportResolution.Unavailable("This pick does not include a region name.")
        }
        val lx = (((detail.posGlobal.x.toDouble() % 256.0) + 256.0) % 256.0).toInt()
            .coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
        val ly = (((detail.posGlobal.y.toDouble() % 256.0) + 256.0) % 256.0).toInt()
            .coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY)
        val lz = detail.posGlobal.z.toInt().coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z)
        return TeleportResolution.Target(
            TeleportLocation(
                region = sim,
                x = lx,
                y = ly,
                z = lz,
                label = detail.name.trim(),
            ),
        )
    }

    override fun resolveWaypoint(waypoint: Waypoint?): TeleportResolution {
        if (waypoint == null) {
            return TeleportResolution.Unavailable(MINIMAP_WAYPOINT_EMPTY_LINE)
        }
        val region = waypoint.regionName?.trim().orEmpty()
        if (region.isEmpty()) {
            return TeleportResolution.Unavailable(MINIMAP_TELEPORT_UNAVAILABLE_LINE)
        }
        return TeleportResolution.Target(
            TeleportLocation(
                region = region,
                x = waypoint.x.toInt().coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY),
                y = waypoint.y.toInt().coerceIn(PcSlurlParser.MIN_XY, PcSlurlParser.MAX_XY),
                z = waypoint.z.toInt().coerceIn(PcSlurlParser.MIN_Z, PcSlurlParser.MAX_Z),
            ),
        )
    }
}

/**
 * Shared teleport navigation coordinator owned by the PC session window.
 *
 * Centralizes:
 * - SLurl / coordinate parsing via [TeleportPanel.slurlTeleportTarget] + [PcSlurlParser.parse]
 * - Epoch-guarded teleport tracking via [TeleportSessionTracker] and [TeleportPanel.Controller]
 * - Bounded history with Back / Forward cursor navigation
 * - Pinned favorites management
 * - Waypoint, Search (Place/Event), and Profile Pick teleport routing
 * - Honest Set Home seam until the core exports a set-home verb
 */
class TeleportNavigationCoordinator(
    private val isConnected: () -> Boolean,
    private val currentLocationProvider: () -> TeleportLocation?,
    private val dispatchTeleport: (region: String, x: Float, y: Float, z: Float, onResult: (Result<Unit>) -> Unit) -> Unit,
    private val dispatchTeleportHome: (onResult: (Result<Unit>) -> Unit) -> Unit,
    private val dispatchTeleportToLandmark: (landmarkId: Uuid, label: String, onResult: (Result<Unit>) -> Unit) -> Unit = { _, _, cb ->
        cb(Result.failure(UnsupportedOperationException("Landmark teleport not wired")))
    },
    private val setHomeHandler: (() -> Unit)? = null,
    initialHistory: TeleportHistory = TeleportHistory(),
    initialFavorites: List<TeleportLocation> = emptyList(),
    val destinationResolver: TeleportDestinationResolver = DefaultTeleportDestinationResolver,
    private val onSaveHistory: (TeleportHistory) -> Unit = {},
    private val onSaveFavorites: (List<TeleportLocation>) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    tracker: TeleportSessionTracker = TeleportSessionTracker(clock),
    controller: TeleportPanel.Controller? = null,
) {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val tracker: TeleportSessionTracker = tracker
    val history: TeleportHistory = initialHistory
    private val _favorites: MutableList<TeleportLocation> = initialFavorites
        .map { it.normalized() }
        .filter { it.region.isNotEmpty() }
        .toMutableList()

    val controller: TeleportPanel.Controller = controller ?: TeleportPanel.Controller(
        tracker = this.tracker,
        isConnected = isConnected,
        onRestart = { dest -> restartTrackedDestination(dest) },
    )

    /** True only when the core exports a set-home verb and the shell wires it. */
    val canSetHome: Boolean get() = setHomeHandler != null

    val favorites: List<TeleportLocation>
        get() = synchronized(lock) { _favorites.toList() }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            listener()
        }
    }

    /** Current UI snapshot of the live teleport progress panel. */
    fun panelView(now: Long = clock()): TeleportPanel.TeleportPanelView? =
        synchronized(lock) { controller.view(now) }

    /**
     * Parse user input (`secondlife://`, `hop://`, `Region/x/y/z`, or plain region)
     * through [TeleportPanel.slurlTeleportTarget] (backed by [PcSlurlParser.parse])
     * and dispatch the teleport with clamped coordinates.
     */
    fun teleportToInput(rawInput: String): TeleportResolution {
        val target = TeleportPanel.slurlTeleportTarget(rawInput)
            ?: return TeleportResolution.Unavailable("Enter a valid region name, Region/x/y/z, or SLurl.")
        val loc = TeleportLocation(target.region, target.x, target.y, target.z, timestampMs = clock())
        if (!teleportTo(loc)) {
            return TeleportResolution.Unavailable("Not connected to Second Life.")
        }
        return TeleportResolution.Target(loc)
    }

    /** Start a tracked teleport to [location] using `(region, x, y, z)`. */
    fun teleportTo(location: TeleportLocation): Boolean {
        val norm = location.normalized()
        if (norm.region.isEmpty()) return false
        val attemptId: Long
        synchronized(lock) {
            if (!isConnected()) {
                tracker.failTeleportSession("Not connected to Second Life")
                notifyListeners()
                return false
            }
            attemptId = tracker.startTeleportSession(norm.toCoordinatePath()).attemptId
        }
        notifyListeners()
        dispatchTeleport(norm.region, norm.clampedX.toFloat(), norm.clampedY.toFloat(), norm.clampedZ.toFloat()) { result ->
            onDispatchResult(attemptId, norm.region, result)
        }
        return true
    }

    /** Start a tracked teleport to Home. */
    fun teleportHome(): Boolean {
        val attemptId: Long
        synchronized(lock) {
            if (!isConnected()) {
                tracker.failTeleportSession("Not connected to Second Life")
                notifyListeners()
                return false
            }
            attemptId = tracker.startTeleportSession("Home").attemptId
        }
        notifyListeners()
        dispatchTeleportHome { result ->
            onDispatchResult(attemptId, "Home", result)
        }
        return true
    }

    /**
     * Trigger a landmark teleport by inventory UUID.
     * Per [TeleportPanel] notes, core landmark teleports are fire-and-forget
     * without a session-tracked retry verb, so this dispatches directly.
     */
    fun teleportToLandmark(landmarkId: Uuid, label: String, onResult: (Result<Unit>) -> Unit = {}): Boolean {
        if (!isConnected()) {
            onResult(Result.failure(IllegalStateException("Not connected to Second Life")))
            return false
        }
        dispatchTeleportToLandmark(landmarkId, label, onResult)
        return true
    }

    /** Navigate one step back in history and teleport to that destination. */
    fun navigateBack(): TeleportLocation? {
        val target = synchronized(lock) {
            val prev = history.stepBack() ?: return null
            onSaveHistory(history)
            prev
        }
        notifyListeners()
        teleportTo(target)
        return target
    }

    /** Navigate one step forward in history and teleport to that destination. */
    fun navigateForward(): TeleportLocation? {
        val target = synchronized(lock) {
            val next = history.stepForward() ?: return null
            onSaveHistory(history)
            next
        }
        notifyListeners()
        teleportTo(target)
        return target
    }

    /**
     * Record a region arrival from `session.region`. Appends to per-account
     * history when entering a new region, persists atomically, and completes
     * any in-flight tracked teleport.
     */
    fun onRegionArrived(
        regionName: String?,
        x: Int = PcSlurlParser.DEFAULT_X,
        y: Int = PcSlurlParser.DEFAULT_Y,
        z: Int = PcSlurlParser.DEFAULT_Z,
    ) {
        val clean = regionName?.trim().orEmpty()
        if (clean.isEmpty()) return
        var changed = false
        synchronized(lock) {
            val recorded = history.recordArrival(
                TeleportLocation(clean, x, y, z, timestampMs = clock()),
            )
            if (recorded) {
                onSaveHistory(history)
                changed = true
            }
            val cur = tracker.current
            if (cur != null && TeleportPanel.isInFlight(cur.phase)) {
                tracker.completeTeleportSession(clean)
                changed = true
            }
        }
        if (changed) notifyListeners()
    }

    /**
     * Sync live core `session.teleportSession` progress updates into [tracker]
     * while preserving local cancel/dismiss and epoch guards.
     */
    fun onCoreTeleportSession(state: TeleportSessionState?) {
        if (state == null) return
        var changed = false
        synchronized(lock) {
            val cur = tracker.current ?: return
            if (!TeleportPanel.isInFlight(cur.phase)) return
            when (state.phase) {
                TeleportPhase.INITIATING,
                TeleportPhase.CONTACTING,
                TeleportPhase.PREPARING,
                TeleportPhase.ARRIVING -> {
                    tracker.updateTeleportProgress(
                        phase = mapCorePhase(state.phase),
                        stepPercent = state.stepPercent,
                        statusText = state.statusText,
                        regionName = state.regionName,
                    )
                    changed = true
                }
                TeleportPhase.COMPLETED -> {
                    tracker.completeTeleportSession(state.regionName)
                    changed = true
                }
                TeleportPhase.FAILED -> {
                    tracker.failTeleportSession(
                        reason = state.error ?: state.statusText.ifBlank { "Teleport failed" },
                        attemptId = cur.attemptId,
                    )
                    changed = true
                }
                TeleportPhase.CANCELLED -> Unit
            }
        }
        if (changed) notifyListeners()
    }

    /** Save the current region/position to favorites. Returns the saved location, or null if unavailable. */
    fun addCurrentLocationToFavorites(customLabel: String? = null): TeleportLocation? {
        val current = currentLocationProvider()?.normalized() ?: return null
        if (current.region.isEmpty()) return null
        val labeled = current.copy(
            label = customLabel?.trim().takeUnless { it.isNullOrEmpty() } ?: current.label,
            timestampMs = clock(),
        )
        return if (addFavorite(labeled)) labeled else null
    }

    /** Add [location] to favorites (deduplicated by region + coords) and persist atomically. */
    fun addFavorite(location: TeleportLocation): Boolean {
        val norm = location.normalized()
        if (norm.region.isEmpty()) return false
        synchronized(lock) {
            if (_favorites.any { it.sameDestination(norm) }) return false
            _favorites.add(norm)
            onSaveFavorites(_favorites.toList())
        }
        notifyListeners()
        return true
    }

    /** Remove the favorite at [index] and persist atomically. */
    fun removeFavorite(index: Int): Boolean {
        synchronized(lock) {
            if (index !in _favorites.indices) return false
            _favorites.removeAt(index)
            onSaveFavorites(_favorites.toList())
        }
        notifyListeners()
        return true
    }

    /** Route a minimap waypoint teleport through [destinationResolver]. */
    fun teleportToWaypoint(waypoint: Waypoint?): TeleportResolution {
        val res = destinationResolver.resolveWaypoint(waypoint)
        if (res is TeleportResolution.Target) {
            if (!teleportTo(res.location)) {
                return TeleportResolution.Unavailable("Not connected to Second Life.")
            }
        }
        return res
    }

    /** Route a directory PlaceHit teleport through [destinationResolver]. */
    fun teleportToPlace(hit: PlaceHit): TeleportResolution {
        val res = destinationResolver.resolvePlace(hit)
        if (res is TeleportResolution.Target) {
            if (!teleportTo(res.location)) {
                return TeleportResolution.Unavailable("Not connected to Second Life.")
            }
        }
        return res
    }

    /** Route a directory EventHit teleport through [destinationResolver]. */
    fun teleportToEvent(hit: EventHit): TeleportResolution {
        val res = destinationResolver.resolveEvent(hit)
        if (res is TeleportResolution.Target) {
            if (!teleportTo(res.location)) {
                return TeleportResolution.Unavailable("Not connected to Second Life.")
            }
        }
        return res
    }

    /** Route a loaded ProfilePickDetail teleport through [destinationResolver]. */
    fun teleportToPick(detail: ProfilePickDetail): TeleportResolution {
        val res = destinationResolver.resolvePick(detail)
        if (res is TeleportResolution.Target) {
            if (!teleportTo(res.location)) {
                return TeleportResolution.Unavailable("Not connected to Second Life.")
            }
        }
        return res
    }

    /**
     * Invoke the Set Home seam if wired. Returns false when the core has not
     * yet exported a set-home verb.
     */
    fun setHome(): Boolean {
        val handler = setHomeHandler ?: return false
        if (!isConnected()) return false
        handler()
        return true
    }

    /** Local-only cancel of the active teleport session. */
    fun cancel() {
        synchronized(lock) { controller.cancel() }
        notifyListeners()
    }

    /** Dismiss a terminal (COMPLETED / FAILED) teleport state. */
    fun dismiss() {
        synchronized(lock) { controller.dismiss() }
        notifyListeners()
    }

    /** Epoch-guarded retry of a FAILED teleport session. */
    fun retry() {
        synchronized(lock) { controller.retry() }
        notifyListeners()
    }

    private fun restartTrackedDestination(dest: String) {
        // tracker.retryTeleport already created a new attemptId before invoking this callback.
        val attemptId = tracker.current?.attemptId ?: return
        if (dest.equals("Home", ignoreCase = true)) {
            dispatchTeleportHome { result -> onDispatchResult(attemptId, "Home", result) }
            return
        }
        val target = TeleportPanel.slurlTeleportTarget(dest)
            ?: throw IllegalArgumentException("Invalid teleport destination: $dest")
        dispatchTeleport(
            target.region,
            target.x.toFloat(),
            target.y.toFloat(),
            target.z.toFloat(),
        ) { result ->
            onDispatchResult(attemptId, target.region, result)
        }
    }

    private fun onDispatchResult(attemptId: Long, regionLabel: String, result: Result<Unit>) {
        var changed = false
        synchronized(lock) {
            if (result.isFailure) {
                val err = result.exceptionOrNull()
                val before = tracker.current
                controller.lookupFailed(err?.message ?: err?.javaClass?.simpleName ?: "Teleport failed", attemptId)
                changed = tracker.current != before
            } else {
                val cur = tracker.current
                if (cur != null && cur.attemptId == attemptId && cur.phase == PcTeleportPhase.INITIATING) {
                    tracker.updateTeleportProgress(
                        phase = PcTeleportPhase.CONTACTING,
                        stepPercent = 40,
                        statusText = "Teleport requested for $regionLabel…",
                        regionName = regionLabel.takeUnless { it.equals("Home", ignoreCase = true) },
                    )
                    changed = true
                }
            }
        }
        if (changed) notifyListeners()
    }

    private fun mapCorePhase(phase: TeleportPhase): PcTeleportPhase = when (phase) {
        TeleportPhase.INITIATING -> PcTeleportPhase.INITIATING
        TeleportPhase.CONTACTING -> PcTeleportPhase.CONTACTING
        TeleportPhase.PREPARING -> PcTeleportPhase.PREPARING
        TeleportPhase.ARRIVING -> PcTeleportPhase.ARRIVING
        TeleportPhase.COMPLETED -> PcTeleportPhase.COMPLETED
        TeleportPhase.FAILED -> PcTeleportPhase.FAILED
        TeleportPhase.CANCELLED -> PcTeleportPhase.CANCELLED
    }
}
