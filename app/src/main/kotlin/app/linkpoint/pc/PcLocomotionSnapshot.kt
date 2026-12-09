package app.linkpoint.pc

/**
 * Locomotion snapshot feed for the client-side AO — the D261
 * follow-up as LANDED on Android in a60b1d1c (v2.0.0.106), mirror
 * cycle 354. This closes the cycle-339 locomotion-feed gap at
 * contract level: FLY/HOVER/SIT/GROUND_SIT/RUN slots could not
 * trigger on the shells because the feed never supplied them.
 *
 * Android sources, pinned-rev verified this cycle (git show at
 * a60b1d1c):
 * - `core/.../tools/PresenceAndAo.kt` blob 983ef37b:
 *   `AoLocomotionState` (:171–197, already mirrored verbatim as
 *   [PcAoLocomotionState] in PcAo.kt, cycle 339 — NOT redone here)
 *   + `detectSlot()` when-chain + `ClientAoController.evaluate`
 *   (:229, already mirrored as [PcAoController]).
 * - `core/.../ViewerSession.kt` blob f43ea556 (287,671 bytes):
 *   `locomotion` StateFlow (:245–247, public); movement publish
 *   (~:5940–5955); `followOwnAvatar` (:5972–5990); sit/stand-up
 *   request sites (:2997–3005 RLVa, :3026–3050 `sitOn`, :3042–3055
 *   `standUp`); `SIT_TRANSITION_GRACE_MS = 3_000L` /
 *   `STAND_UP_LATCH_MS = 600L` (companion, ~:6000).
 *
 * FEED RULES (Android movement publish, verbatim):
 * - `isRunning = (fast || _alwaysRun) && (forward || strafe) != 0`
 *   — run is a MOVING state: the run detent alone, with no axis,
 *   does not run. (The cycle-339 bridge feed passed
 *   `isRunning = dispatch.fast` unconditionally — wrong per this
 *   rule; fixed by routing the dispatch through
 *   [buildLocomotionSnapshot] this cycle.)
 * - `isGroundSitting = SIT_ON_GROUND flag` of the AgentUpdate just
 *   sent. The bridge's dispatch never sets that flag (the one-pulse
 *   `sitOnGround()` lives in GameControl, not in the joystick
 *   dispatch), so the bridge passes `false` until a GameControl
 *   feed lands — recorded as gap G354-3, not faked.
 * - `isSeated` from scene parenting (`parentId != 0`) with a
 *   pending-sit latch ([PcSeatedTracker], mirroring
 *   `followOwnAvatar` + the sit/stand-up request sites). The bridge
 *   HAS the source the cycle-339 leg said it lacked: the base
 *   exposes `ViewerSession.scene` (public, :676) +
 *   `SceneStore.findByFullId` + `ViewerSession.selfId` — the 1 s AO
 *   tick in View3DPanel now reads parenting through it.
 * - `alwaysRun`: the base has NO `setAlwaysRun` verb (PcQuickPrefs
 *   blocked row, standing base gap B346-era) — the bridge passes
 *   `false` until the base verb lands; the parameter is plumbed
 *   here so enabling it later is one call site.
 * - `isFlying` / `up`: the bridge still has no fly actuation
 *   (TOGGLE_FLY has no bridge movement surface; the joystick
 *   passes fly=false, up=0) — FLY/HOVER/FLY_UP/FLY_DOWN/JUMP/CROUCH
 *   still cannot fire from the joystick. The model carries them;
 *   the feed supplies what the bridge can honestly supply.
 *
 * Pure Kotlin (stdlib only) so it compiles standalone with
 * kotlinc, like PcAo.kt. Shell code is UNVERIFIED-ON-WINDOWS
 * until Joe runs it on his PC.
 */

/**
 * Builds the AO locomotion snapshot from one movement dispatch,
 * applying Android's publish rules (see file header). [fast] is the
 * run detent of this dispatch; [alwaysRun] is the stored
 * always-run preference (false on the bridge until the base
 * `setAlwaysRun` verb lands); [isSeated] comes from
 * [PcSeatedTracker]; [isGroundSitting] is the SIT_ON_GROUND flag
 * of the AgentUpdate just sent (false on the bridge — see G354-3).
 */
fun buildLocomotionSnapshot(
    forward: Int,
    strafe: Int,
    up: Int,
    turn: Int,
    isFlying: Boolean,
    fast: Boolean,
    alwaysRun: Boolean = false,
    isSeated: Boolean = false,
    isGroundSitting: Boolean = false,
): PcAoLocomotionState = PcAoLocomotionState(
    forward = forward,
    strafe = strafe,
    up = up,
    turn = turn,
    isFlying = isFlying,
    isRunning = (fast || alwaysRun) && (forward != 0 || strafe != 0),
    isSeated = isSeated,
    isGroundSitting = isGroundSitting,
)

/**
 * Seated-state tracker mirroring Android `ViewerSession`'s
 * pending-sit latch (`followOwnAvatar` + the sit/stand-up request
 * sites). The sim confirms a sit/stand-up through ordinary object
 * updates (scene parenting), which lags the request — the latch
 * holds the requested state for [SIT_TRANSITION_GRACE_MS] and only
 * then believes the scene when they still disagree.
 *
 * Faithful details: [requestSit]/[requestStandUp] set [isSeated]
 * optimistically at once (Android sets `_isSeated` immediately in
 * `sitOn`/`standUp`); a confirmed transition clears the pending
 * state, and a confirmed stand-up also clears the stand-up latch;
 * [standUpLatchActive] mirrors the `AgentUpdate` STAND_UP flag
 * window (`clock() < standUpLatchUntilMs`) for the next chunk's
 * AgentUpdate wiring.
 */
class PcSeatedTracker {
    companion object {
        const val SIT_TRANSITION_GRACE_MS = 3_000L
        const val STAND_UP_LATCH_MS = 600L
    }

    private var pendingSitState: Boolean? = null
    private var pendingSitUntilMs: Long = 0L
    private var standUpLatchUntilMs: Long = 0L

    var isSeated: Boolean = false
        private set

    /** A sit was requested at [nowMs] (Android `sitOn` / RLVa ForceSit): seated at once, pending confirmation. */
    fun requestSit(nowMs: Long) {
        pendingSitState = true
        pendingSitUntilMs = nowMs + SIT_TRANSITION_GRACE_MS
        standUpLatchUntilMs = 0L
        isSeated = true
    }

    /** A stand-up was requested at [nowMs] (Android `standUp` / RLVa ForceUnsit): unseated at once, pending confirmation. */
    fun requestStandUp(nowMs: Long) {
        pendingSitState = false
        pendingSitUntilMs = nowMs + SIT_TRANSITION_GRACE_MS
        standUpLatchUntilMs = nowMs + STAND_UP_LATCH_MS
        isSeated = false
    }

    /** True while the stand-up latch window is open (AgentUpdate carries STAND_UP). */
    fun standUpLatchActive(nowMs: Long): Boolean = nowMs < standUpLatchUntilMs

    /** Clears all latch state (e.g. on disconnect / reconnect). */
    fun reset() {
        pendingSitState = null
        pendingSitUntilMs = 0L
        standUpLatchUntilMs = 0L
        isSeated = false
    }

    /**
     * Reconciles [isSeated] with the scene's parenting truth
     * ([parented] = own avatar's `parentId != 0`) at [nowMs];
     * returns the resolved [isSeated]. Mirror of Android
     * `followOwnAvatar`'s latch block, verbatim.
     */
    fun onSceneParented(parented: Boolean, nowMs: Long): Boolean {
        val pending = pendingSitState
        if (pending != null) {
            if (parented == pending) {
                pendingSitState = null
                if (!parented) standUpLatchUntilMs = 0L
                isSeated = parented
            } else if (nowMs >= pendingSitUntilMs) {
                pendingSitState = null
                isSeated = parented
            }
        } else {
            isSeated = parented
        }
        return isSeated
    }
}
