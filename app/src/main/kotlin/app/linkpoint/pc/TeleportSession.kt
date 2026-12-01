package app.linkpoint.pc

import java.util.concurrent.atomic.AtomicLong

/**
 * Teleport-attempt epoch guard, ported from the Android trunk's session 236
 * hardening (Linkpoint-Android remote 37e6d3af, `ViewerSession.kt` +
 * `model/Models.kt`), landed here as mirror cycle 15.
 *
 * The trunk's fix is session-state determinism only: every teleport attempt
 * gets a monotonic id, every `TeleportSessionState` is stamped with the id
 * its attempt started under, and a failure that carries an attempt id applies
 * only while that attempt is still current — so a stale attempt's async
 * failure can neither clobber a newer retry's session nor resurrect a session
 * teardown already cleared. `retryTeleport()` fails synchronously when
 * disconnected instead of launching an async attempt that throws at
 * `requireConnected()` before doing any work and fails the freshly-started
 * INITIATING session before the caller can observe it (the session 203
 * flake, once under ~94% CPU contention).
 *
 * The bridge app has NO live teleport session surface to guard yet: it never
 * reads the core's `teleportSession` (0 hits in pc-seed outside SelfTest —
 * Main.kt only offers teleport invites, TextMode.kt only calls
 * `session.teleportToLandmark`), and the local linkpoint-base clone's
 * `TeleportSessionState` does not even carry `attemptId` yet (the s236 fix
 * landed in the Android repo's core copy, not in linkpoint-base; the base
 * port is the base loop's job, U-62 in flight there). So this file is a
 * pure, self-contained port of the guard rules — its own phase enum and
 * state type (`Pc*`, so it can never be confused with the core types the
 * bridge will consume when the wiring lands) — plus the test vectors, so
 * the shell-side behaviour is pinned before any UI or C-ABI wiring exists.
 * No UI change, no renderer change, no base-seed touch.
 *
 * The one deliberate shape difference from the trunk: the trunk's
 * `retryTeleport()` launches coroutines for the connected path (re-send the
 * last request, or `teleport(dest)` in a `scope.launch` with the guarded
 * catch). This port is synchronous and takes the restart as a callback —
 * the shell owns the async work, and the callback is where a real
 * `teleport(dest)` / `teleportHome()` call goes. The guarded catch is
 * preserved exactly: if the restart throws before starting (e.g. a logout
 * raced the retry), the session fails under the new attempt's id, and that
 * failure is a no-op once a newer attempt exists. The `home` branch is not
 * special-cased here: the callback receives the destination string
 * ("home" included) and decides.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile exists
 * in this sandbox; the WinUI 3 teleport-progress overlay is a follow-up,
 * recorded spec-only (session-window-spec §teleport overlay).
 */
enum class PcTeleportPhase {
    INITIATING,
    CONTACTING,
    PREPARING,
    ARRIVING,
    COMPLETED,
    FAILED,
    CANCELLED;

    val wireName: String get() = name.lowercase()
}

/** Bridge-app teleport session state — the Android `TeleportSessionState` shape, plus the s236 epoch. */
data class PcTeleportSessionState(
    val active: Boolean = true,
    val destination: String,
    val regionName: String? = null,
    val phase: PcTeleportPhase = PcTeleportPhase.INITIATING,
    val stepPercent: Int = 10,
    val statusText: String = "",
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    /**
     * Monotonic id of the teleport attempt this state belongs to, stamped
     * by [TeleportSessionTracker.startTeleportSession] (s236). Async
     * failures carry the attempt id they belong to and only mark the
     * session FAILED when it still matches. 0 = unstamped (legacy).
     */
    val attemptId: Long = 0,
)

/**
 * The teleport session state machine, as a pure synchronous tracker: the
 * trunk's `ViewerSession` teleport-session functions
 * (`startTeleportSession` / `updateTeleportProgress` / `failTeleportSession` /
 * `completeTeleportSession` / `cancelTeleportSession` / `retryTeleport`),
 * with the session 236 epoch guard, minus the network and the coroutines.
 * `clock` is injectable so tests can pin `startedAt` without sleeping.
 */
class TeleportSessionTracker(private val clock: () -> Long = { System.currentTimeMillis() }) {
    /** Monotonic teleport-attempt epoch (s236): one id per started attempt. */
    private val teleportAttemptIds = AtomicLong(0)
    private fun nextTeleportAttemptId() = teleportAttemptIds.incrementAndGet()

    var current: PcTeleportSessionState? = null
        private set

    fun startTeleportSession(destination: String): PcTeleportSessionState {
        val state = PcTeleportSessionState(
            active = true,
            destination = destination,
            phase = PcTeleportPhase.INITIATING,
            stepPercent = 15,
            statusText = "Resolving $destination...",
            startedAt = clock(),
            attemptId = nextTeleportAttemptId(),
        )
        current = state
        return state
    }

    fun updateTeleportProgress(
        phase: PcTeleportPhase,
        stepPercent: Int,
        statusText: String,
        regionName: String? = null,
    ) {
        val cur = current
        val validPercent = stepPercent.coerceIn(0, 100)
        current = if (cur == null) {
            PcTeleportSessionState(
                active = true,
                destination = regionName ?: "Destination",
                regionName = regionName,
                phase = phase,
                stepPercent = validPercent,
                statusText = statusText,
                startedAt = clock(),
                attemptId = nextTeleportAttemptId(),
            )
        } else {
            cur.copy(
                phase = phase,
                stepPercent = validPercent,
                statusText = statusText.ifBlank { cur.statusText },
                regionName = regionName ?: cur.regionName,
            )
        }
    }

    /**
     * Mark the teleport session FAILED. When [attemptId] is given, the
     * failure belongs to that attempt and is applied only while it is still
     * the current one (s236): a stale attempt's async failure must not
     * clobber a newer retry's session, and it must not resurrect a session
     * [cancelTeleportSession] already cleared. Callers without an attempt
     * id (message handlers, timeouts) keep the legacy unguarded behaviour.
     */
    fun failTeleportSession(reason: String, attemptId: Long? = null) {
        val cur = current
        if (attemptId != null && cur?.attemptId != attemptId) return
        current = if (cur == null) {
            PcTeleportSessionState(
                active = true,
                destination = "Destination",
                phase = PcTeleportPhase.FAILED,
                stepPercent = 0,
                statusText = "Teleport failed: $reason",
                error = reason,
                startedAt = clock(),
                attemptId = nextTeleportAttemptId(),
            )
        } else {
            cur.copy(
                phase = PcTeleportPhase.FAILED,
                statusText = "Teleport failed: $reason",
                error = reason,
            )
        }
    }

    fun completeTeleportSession(regionName: String? = null) {
        val cur = current ?: return
        // The trunk clears the completed state after a 500 ms delay via a
        // coroutine; this synchronous port leaves the COMPLETED state
        // observable and lets the caller clear it (cancelTeleportSession) —
        // the delay is a UI affordance, not a guard rule.
        current = cur.copy(
            phase = PcTeleportPhase.COMPLETED,
            stepPercent = 100,
            statusText = "Arrived at destination",
            regionName = regionName ?: cur.regionName,
            completedAt = clock(),
        )
    }

    fun cancelTeleportSession() {
        current = null
    }

    /**
     * The trunk's `teleport(regionName, …)` captures the attempt id from
     * `startTeleportSession` and passes it to the lookup-failure
     * `failTeleportSession` calls, so a lookup failure cannot clobber a
     * newer retry's session if one started while the lookup was in flight.
     * This is that capture step: start the session for a region lookup and
     * hand the caller the attempt id to guard the lookup's failure with.
     */
    fun beginLookup(destination: String): Long = startTeleportSession(destination).attemptId

    /**
     * Retry the current teleport destination (s236). Fails SYNCHRONOUSLY
     * when [connected] is false instead of launching an async attempt that
     * throws at `requireConnected()` before doing any work and fails the
     * freshly-started INITIATING session before the caller can observe it
     * (the session 203 flake). No restart is invoked on that path, so the
     * post-call state is deterministic. On the connected path a new
     * attempt is started and [restart] is invoked with the destination;
     * if it throws before starting (e.g. a logout raced the retry), the
     * session fails under the new attempt's id — and that failure is a
     * no-op once a newer attempt exists. Does nothing when there is no
     * current session to retry.
     */
    fun retryTeleport(connected: Boolean, restart: (String) -> Unit) {
        val dest = current?.destination ?: return
        // s236: fail synchronously when disconnected. No restart is
        // invoked here, so the post-call state is deterministic.
        if (!connected) {
            failTeleportSession("Not connected to Second Life")
            return
        }
        val attempt = startTeleportSession(dest).attemptId
        try {
            restart(dest)
        } catch (e: Exception) {
            // teleport() itself already fails under its own attempt id;
            // this is only reached when it throws before starting — the
            // guard makes it a no-op once a newer attempt exists.
            failTeleportSession(e.message ?: "Teleport failed", attemptId = attempt)
        }
    }
}
