package app.linkpoint.pc

import java.util.Locale

/**
 * Teleport progress panel — the bridge-app UI layer on top of the
 * cycle-15 epoch-guard port (`TeleportSession.kt`: `PcTeleportPhase`,
 * `PcTeleportSessionState` with `attemptId`, `TeleportSessionTracker`).
 * Mirror cycle 17. Everything in this file is pure and covered by
 * `--selftest`; the Swing controls mount in `Main.kt` when a live
 * teleport-session consumer exists — today there is none (the bridge
 * never reads the core's `teleportSession`; cycle-15 note), so the
 * panel is the parity reference and the mounting point is recorded,
 * not faked, below.
 *
 * PHASE ENUM — CORRECTION (Android spec, cycle 17): the brief's phase
 * list (LOOKING_UP / REQUESTED / IN_PROGRESS) does NOT exist. The
 * trunk enum (`Models.kt:105-113`, read directly) — and the cycle-15
 * `PcTeleportPhase` that already mirrors it — is INITIATING,
 * CONTACTING, PREPARING, ARRIVING, COMPLETED, FAILED, CANCELLED.
 * There is no LOOKING_UP phase: the map-name lookup runs inside
 * `teleport()` while phase is INITIATING (`ViewerSession.kt:4678`,
 * lookup before any progress update). There is no REQUESTED phase:
 * `sendTeleportRequest` is instant; the nearest observable is
 * CONTACTING. There is no IN_PROGRESS phase: PREPARING then
 * ARRIVING. The panel renders the trunk enum and nothing else; the
 * cycle-15 port needed no correction.
 *
 * Phase text comes from the state's `statusText`, never invented by
 * the shell (session-window-spec §5.7); the panel only adds a short
 * phase heading per enum member. Percent comes from `stepPercent`
 * (clamped 0–100 by the tracker). On FAILED the panel shows the
 * state's `error` text.
 *
 * AUTO-CLEAR — CORRECTION (Android spec, cycle 17): COMPLETED
 * already auto-clears in the trunk after a literal `delay(500)`
 * (`ViewerSession.kt:371-376` in the trunk; the same shape lives in
 * the local base-seed at `:793`/`:803`) — that 500 ms is DECIDED, not
 * open, and this panel does not change it. The OPEN decision is ONLY
 * whether FAILED/CANCELLED should also auto-clear, and at what
 * value; it is recorded as the single seam
 * [FAILED_AUTO_CLEAR_MS] (null = stay until dismissed). Terminal
 * states stay visible until dismissed; the panel invents no timer.
 *
 * RETRY — gated to FAILED (Android cycle-17 hardening gap: RETRY
 * HOME rendered always, including mid-flight). Retry is offered only
 * when the session is FAILED, the bridge is connected, a restart
 * handler is wired, and the destination is non-blank. The retry
 * routes through the tracker's epoch guard
 * (`retryTeleport` sync-disconnected rule; a stale-attempt failure
 * never clobbers a newer session). A FAILED session while
 * disconnected shows retry disabled — a retry launched while
 * disconnected can only fail synchronously, so the panel never
 * offers it. RETRY HOME is the same gate: "Home" is just a
 * destination string (`teleportHome()` starts the session with
 * destination "Home", `ViewerSession.kt:4700`); home retry is
 * offered only on FAILED, never mid-flight.
 *
 * LANDMARK RETRY — PENDING the core export, never faked: there is
 * no session-level landmark teleport verb in the trunk (the wire
 * message exists, no `ViewerSession.teleportToLandmark` that goes
 * through the teleport-session state machine). The local base-seed
 * does carry `teleportToLandmark` (`ViewerSession.kt:2405`, U-60)
 * but it is fire-and-forget — `circuit?.send(...)` with no
 * `startTeleportSession`, no attempt id, no session state — so a
 * panel retry of a landmark attempt cannot route through the
 * guarded `retryTeleport` and would be an unguarded re-send. The
 * controller's restart callback receives the destination string
 * only; until the core exports a session-tracked landmark teleport,
 * landmark retry stays unwired and the panel records it here.
 *
 * NAMED-REGION RETRY LAUNCH: the bridge has no named-region launch
 * verb wired (only `TextMode.kt:295` `teleportToLandmark` by
 * inventory id). The restart callback is the shell's seam: when the
 * shell wires `session.teleport(regionName)` / `teleportHome()` into
 * it, retry launches; until then `retryEnabled` is false and the
 * panel says why. Nothing here calls a verb that does not exist.
 *
 * SLURL TELEPORT TARGETS (mirror cycle 74): a SLurl (or a region
 * name, or `Region/x/y/z`) resolves to a [SlurlTeleportTarget]
 * through [slurlTeleportTarget] — region + clamped coordinates,
 * never a guessed name. The live call is
 * `session.teleport(region, x.toFloat(), y.toFloat(), z.toFloat())`
 * (base `ViewerSession.kt:5058` — a real named-region verb, unlike
 * the landmark case above); the bridge session window does not call
 * it yet, so the target is the parity reference and the call site is
 * the wiring point, recorded not faked. A retry restart for a SLurl
 * target carries the target's coordinate path
 * (`Region/x/y/z`, via [SlurlTeleportTarget.toRestartString]) and the
 * shell re-parses it through [slurlTeleportTarget] before calling
 * `session.teleport` — the restart string is never trusted blind.
 * The Map/GridSplash equivalent of a SLurl destination is the
 * destination line ([slurlDestinationLabel]): the bridge has no
 * GridSplash web panel (no WebView — the WinUI 3 WebView2
 * equivalent is spec-only in winui/mirror74-windows-followup.md),
 * and the live minimap shows the region once arrived
 * (`LP_EVENT_REGION`), not a pre-teleport SLurl pin.
 *
 * LOOKUP FAILURES: routed through `lookupFailed(reason, attemptId)`
 * into the guarded `failTeleportSession` — a stale-attempt lookup
 * failure is a silent no-op, never a visible error for the current
 * session; a current-attempt failure surfaces the error text.
 *
 * CANCEL is local-only: it dismisses the panel and drops the local
 * session state; it does not abort the grid-side teleport
 * (`cancelTeleportSession()` never sends `TeleportCancel`, Low 72 —
 * no builder exists; session-window-spec §5.7 / map spec §5.4).
 * DISMISS clears a terminal state (COMPLETED / FAILED). CANCELLED
 * never renders as a state: cancelling clears the session, so the
 * panel hides.
 *
 * WinUI 3 position (SPEC-ONLY, session-window-spec §5.7 — as prior
 * cycles recorded): the native shell shows a modal progress overlay
 * (`ContentDialog` or an overlay panel over the viewport region)
 * with destination text, phase text, percent from `stepPercent`,
 * and CANCEL (`lp_teleport_cancel`); on FAILED the overlay shows
 * the base's `error` and offers RETRY (`lp_teleport_retry`) and
 * CLOSE; on COMPLETED / arrival the overlay closes itself and the
 * header region updates via `LP_EVENT_REGION`. This bridge panel is
 * the parity reference, not a second panel; the WinUI 3 shell
 * translates this panel, never a second teleport-progress surface.
 * No orbit / teleport-target controls here (U-66 territory).
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it — no MSVC/WinUI compile
 * exists in this sandbox; the WinUI 3 teleport-progress overlay is
 * the spec-only follow-up above.
 */
object TeleportPanel {

    /**
     * OPEN — auto-clear for FAILED / CANCELLED terminal states only.
     * Null = never auto-clear: terminal states stay until the user
     * dismisses them. COMPLETED is NOT covered by this seam: it
     * already auto-clears in the trunk after a literal 500 ms delay
     * (decided, see the file header). Joe's call: whether FAILED /
     * CANCELLED should also auto-clear, and at what value.
     */
    val FAILED_AUTO_CLEAR_MS: Long? = null

    /** The phases in which a teleport is still in flight. */
    fun isInFlight(phase: PcTeleportPhase): Boolean = when (phase) {
        PcTeleportPhase.INITIATING,
        PcTeleportPhase.CONTACTING,
        PcTeleportPhase.PREPARING,
        PcTeleportPhase.ARRIVING -> true
        PcTeleportPhase.COMPLETED,
        PcTeleportPhase.FAILED,
        PcTeleportPhase.CANCELLED -> false
    }

    /** The phases that stay visible until the user dismisses them. */
    fun isTerminal(phase: PcTeleportPhase): Boolean = when (phase) {
        PcTeleportPhase.COMPLETED,
        PcTeleportPhase.FAILED -> true
        PcTeleportPhase.INITIATING,
        PcTeleportPhase.CONTACTING,
        PcTeleportPhase.PREPARING,
        PcTeleportPhase.ARRIVING,
        PcTeleportPhase.CANCELLED -> false
    }

    /** Short phase heading per trunk enum member — never a status invention. */
    fun phaseLabel(phase: PcTeleportPhase): String = when (phase) {
        PcTeleportPhase.INITIATING -> "Initiating…"
        PcTeleportPhase.CONTACTING -> "Contacting region…"
        PcTeleportPhase.PREPARING -> "Preparing transfer…"
        PcTeleportPhase.ARRIVING -> "Arriving…"
        PcTeleportPhase.COMPLETED -> "Arrived"
        PcTeleportPhase.FAILED -> "Teleport failed"
        PcTeleportPhase.CANCELLED -> "Cancelled"
    }

    /**
     * Destination display: the region name when the session resolved
     * one, else the destination the attempt started with. "Home" is
     * the destination string `teleportHome()` starts with. A blank
     * destination is corrupt input and renders as "Unknown
     * destination" — never a blank line, never a guessed name.
     */
    fun destinationText(state: PcTeleportSessionState): String {
        val region = state.regionName?.trim().orEmpty()
        if (region.isNotEmpty()) return region
        val dest = state.destination.trim()
        if (dest.isEmpty()) return "Unknown destination"
        if (dest.equals("home", ignoreCase = true)) return "Home"
        return dest
    }

    /**
     * Mirror cycle 74 — a teleport target resolved from a SLurl (or a
     * region name, or `Region/x/y/z`): region + clamped coordinates.
     * The live call is `session.teleport(region, x.toFloat(),
     * y.toFloat(), z.toFloat())` (base `ViewerSession.kt:5058`); the
     * bridge session window does not call it yet, so this is the
     * parity reference and the call site is the wiring point.
     */
    data class SlurlTeleportTarget(
        val region: String,
        val x: Int,
        val y: Int,
        val z: Int,
    ) {
        fun toDisplayLabel(): String = "$region ($x, $y, $z)"

        /**
         * The destination string a retry restart receives for this
         * target — the coordinate path `Region/x/y/z`, re-parsed
         * through [slurlTeleportTarget] by the shell before any
         * `session.teleport` call. Never trusted blind.
         */
        fun toRestartString(): String = "$region/$x/$y/$z"
    }

    /**
     * Mirror cycle 74 — teleport target from a SLurl (region + coords).
     * Parses a SLurl, a `Region/x/y/z` string, or a plain region name
     * through [PcSlurlParser.parse]; null when the input is not a
     * valid destination (the caller shows the honest line and starts
     * no teleport). Coordinates are the parser's clamped values
     * (x/y 0–255, z 0–4095, defaults 128/128/30).
     */
    fun slurlTeleportTarget(input: String): SlurlTeleportTarget? =
        PcSlurlParser.parse(input)?.let { SlurlTeleportTarget(it.region, it.x, it.y, it.z) }

    /**
     * Mirror cycle 74 — the Map/GridSplash-equivalent destination line
     * for a parsed SLurl: "Region (x, y, z)". The bridge has no
     * GridSplash web panel; this is the label the teleport panel, the
     * minimap's destination line, and the WinUI 3 map surface show.
     */
    fun slurlDestinationLabel(dest: PcSlurlDestination): String = dest.toDisplayLabel()

    /**
     * Wave 2 world-map search & safe slash teleport bridge delegating to
     * [PcWorldMapPolicy], matching `MapSearchTeleportPolicy.h`.
     */
    fun safeSlashTeleportAction(
        connected: Boolean,
        hasScope: Boolean,
        currentRegion: String?,
        destination: String,
    ): PcSlashTeleportAction =
        PcWorldMapPolicy.slashTeleportAction(connected, hasScope, currentRegion, destination)

    fun safeSlashTeleportFailure(regionName: String, reason: String?): String =
        PcWorldMapPolicy.slashTeleportFailureLine(regionName, reason)

    fun safeSlashTeleportCouldNotStart(regionName: String): String =
        PcWorldMapPolicy.slashTeleportCouldNotStartLine(regionName)

    /**
     * Elapsed time from `startedAt` to `now` (in flight) or to
     * `completedAt` (COMPLETED). "12s" under a minute, "1m 05s"
     * above. A clock that runs backwards clamps to zero — never a
     * negative elapsed.
     */
    fun elapsedText(state: PcTeleportSessionState, now: Long): String {
        val end = state.completedAt ?: now
        val seconds = ((end - state.startedAt).coerceAtLeast(0L)) / 1000L
        return if (seconds < 60) {
            "${seconds}s"
        } else {
            String.format(Locale.US, "%dm %02ds", seconds / 60, seconds % 60)
        }
    }

    /**
     * Attempt id, debug display only: "Attempt #N" when the state is
     * stamped (s236 epoch), null when unstamped (legacy `attemptId`
     * 0) — the panel shows nothing rather than a meaningless zero.
     */
    fun attemptText(state: PcTeleportSessionState): String? =
        if (state.attemptId > 0L) "Attempt #${state.attemptId}" else null

    /**
     * Everything the panel renders for one session state, plus the
     * button enablement the shell wires to. Null state = no session:
     * the panel hides. `connected` is the bridge's live connection
     * state; `restartAvailable` is whether the shell wired a retry
     * launch (named-region / home verb) into the controller.
     */
    data class TeleportPanelView(
        val phase: PcTeleportPhase,
        val phaseLabel: String,
        /** Phase detail line — the state's own `statusText`, never invented. */
        val statusText: String,
        val destinationText: String,
        val errorText: String?,
        val stepPercent: Int,
        /**
         * Per-milestone screen-reader states ("Completed" / "In progress" /
         * "Pending" / "Failed") for Initiating / Contacting / Preparing /
         * Arriving — mirror cycle 90 (PR #12 TeleportModalSheet).
         * Resolved from [stepPercent] + the FAILED phase via
         * [PcAccessibleControlsDefaults.resolveTeleportMilestoneState].
         */
        val milestoneStates: List<String>,
        val elapsedText: String,
        val attemptText: String?,
        val retryEnabled: Boolean,
        /** Why retry is unavailable when FAILED but disabled; null when offered. */
        val retryUnavailableReason: String?,
        val cancelEnabled: Boolean,
        val dismissEnabled: Boolean,
    )

    fun viewFor(
        state: PcTeleportSessionState?,
        connected: Boolean,
        restartAvailable: Boolean,
        now: Long,
    ): TeleportPanelView? {
        if (state == null) return null
        val failed = state.phase == PcTeleportPhase.FAILED
        val retryReason = when {
            !failed -> null
            !connected -> "Not connected"
            !restartAvailable -> "Retry launch not wired yet"
            state.destination.isBlank() -> "Unknown destination"
            else -> null
        }
        return TeleportPanelView(
            phase = state.phase,
            phaseLabel = phaseLabel(state.phase),
            statusText = state.statusText,
            destinationText = destinationText(state),
            errorText = if (failed) state.error else null,
            stepPercent = state.stepPercent.coerceIn(0, 100),
            milestoneStates = PcAccessibleControlsDefaults.TELEPORT_MILESTONE_LABELS.indices.map { idx ->
                PcAccessibleControlsDefaults.resolveTeleportMilestoneState(
                    idx,
                    PcAccessibleControlsDefaults.TELEPORT_MILESTONE_THRESHOLDS,
                    state.stepPercent,
                    failed,
                )
            },
            elapsedText = elapsedText(state, now),
            attemptText = attemptText(state),
            retryEnabled = failed && retryReason == null,
            retryUnavailableReason = retryReason,
            cancelEnabled = isInFlight(state.phase),
            dismissEnabled = isTerminal(state.phase),
        )
    }

    /**
     * The panel's actions, routed through the cycle-15 tracker so
     * every rule the tracker pins holds in the UI: retry goes through
     * the epoch guard, cancel/dismiss clear local state only, lookup
     * failures are guarded by attempt id.
     *
     * `onRestart` receives the destination string the retry restarts
     * with ("Home" included) and is where the real
     * `teleport(dest)` / `teleportHome()` call goes; null until the
     * shell wires it, in which case retry is never offered.
     * Landmark attempts have no session-tracked launch to wire (see
     * the file header) — a landmark retry stays pending the core
     * export even with a restart handler present.
     */
    class Controller(
        private val tracker: TeleportSessionTracker,
        private val isConnected: () -> Boolean,
        private val onRestart: ((String) -> Unit)?,
    ) {
        fun view(now: Long = System.currentTimeMillis()): TeleportPanelView? =
            viewFor(tracker.current, isConnected(), onRestart != null, now)

        /**
         * Retry the current session, gated to FAILED by the view
         * (RETRY HOME included — never mid-flight). Routes through
         * `retryTeleport`: disconnected fails synchronously with no
         * restart launched; a restart that throws before starting
         * fails under the new attempt's id. No-op with no session.
         */
        fun retry() {
            val restart = onRestart ?: return
            tracker.retryTeleport(isConnected()) { destination -> restart(destination) }
        }

        /** Cancel the in-flight attempt: local-only, clears the session. */
        fun cancel() = tracker.cancelTeleportSession()

        /** Dismiss a terminal state (COMPLETED / FAILED). */
        fun dismiss() = tracker.cancelTeleportSession()

        /**
         * Surface a region-lookup failure for one attempt. Guarded:
         * a stale attempt's failure is a silent no-op, never a
         * visible error for the current session.
         */
        fun lookupFailed(reason: String, attemptId: Long) =
            tracker.failTeleportSession(reason, attemptId)
    }
}
