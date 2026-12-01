package app.linkpoint.pc

/**
 * Bridge-app U-68 piece (mirror cycle 23): movement prediction +
 * remote interpolation — the pure model, per
 * hidden_files/u68-motion-interpolation-spec.md (Session 179,
 * §§0–14). Design §14 U-68; survey: Apple goal
 * hidden_files/test-vectors/session340-u68-survey.md.
 *
 * What U-68 is (spec §3, D-U68-1/D-U68-2): forward extrapolation
 * (dead reckoning) from the last update, with a phase-out — NO
 * snapshot buffer, NO render delay, NO client-side prediction of
 * your own movement with server reconciliation. The §14 entry's
 * shooter model is wrong for SL (K-U68-1); the survey passage
 * already corrects it, and this file builds on the correction.
 *
 * The load-bearing correction (D-U68-1): Linden's code assigns the
 * settings CROSSED (`llviewerobjectlist.cpp:841-854` — phase-out
 * gets `InterpolationTime`, max gets `InterpolationPhaseOut`),
 * violating the invariant at `llviewerobject.cpp:129`. Shipped
 * behaviour is full-strength extrapolation for 3 s then a hard
 * stop; the gradual taper is dead code under shipped defaults.
 * Linkpoint implements the INTENDED mapping: full strength 0–1 s,
 * tapering 1–3 s, hard stop > 3 s. The values themselves stay the
 * shipped 3 and 1 — only the mapping differs.
 *
 * What this file is:
 * - The five settings under their viewer names, never renamed
 *   (spec §2), with the shipped defaults (VelocityInterpolate ON,
 *   PingInterpolate OFF, InterpolationTime 3, InterpolationPhaseOut
 *   1, RegionCrossingInterpolationTime 1) and minimal shell-side
 *   validation (any finite, non-negative number — the official
 *   min/max/step are unpinned, G-U68-1).
 * - The intended phase table as pure functions (spec §3): the
 *   predict formula (survey F340.1) with the 1/45 s half-step term,
 *   the PingInterpolate advance formula (F340.4), the
 *   dilation-scaled frame dt, the omega rotation, and the phase
 *   boundaries. The taper CURVE SHAPE between 1 s and 3 s is the
 *   core claim's pin (O-U68-4) — this file asserts the boundaries
 *   only and returns null for the strength inside the taper zone,
 *   never a curve.
 * - The scope guards as pure functions (spec §3): never past the
 *   3 s cap; never through a region crossing longer than
 *   RegionCrossingInterpolationTime (1 s); never move a selected
 *   object; never extrapolate a static object; attachments get
 *   angular velocity only; stop dead when the circuit is dead or
 *   blocked; own-avatar position stays server-echo-only, ever
 *   (D-U68-8).
 * - The M2 ship shape (spec §4, D-U68-4): the five rows are
 *   VISIBLE and DISABLED in the bridge Settings tab, show the
 *   shipped defaults as display values only, NO file is written,
 *   and nothing claims them saved. One capabilities key,
 *   `motion_interpolation`, false in M2 ([motionCapabilitiesJson]).
 * - The M3 frame-contract seam (spec §5, D-U68-7): one
 *   `lp_motion_tick()` per rendered frame, taking NO `now`
 *   argument — the core owns the clock via `animationNow()`
 *   (currently private; the public-accessor follow-up is O-U68-3,
 *   NOT this cycle). Recorded here as the forward position for
 *   the WinUI 3 Filament renderer; the bridge has no Filament
 *   view, so there is NO live tick in this file and none is faked
 *   ([MotionFrameContract.hasLiveTick] is false).
 *
 * What this file is NOT — the honest gaps, stated plainly:
 * - NOT the engine-side prediction. There is no MotionState in
 *   the base yet (SimObject has no velocity / acceleration /
 *   omega / last-update timestamp — `scene/Objects.kt:54`;
 *   ObjectDecoder skips velocity, `ObjectDecoder.kt:111` terse
 *   and `:264-283` motionBlock; SceneStore applies Motion as a
 *   snap, `SceneStore.kt:73-75` — all re-verified read-only this
 *   cycle against local base HEAD 1051e68) and no per-frame tick
 *   exists in commonMain. The predict functions below are the
 *   shell-side pure model the core claim consumes; nothing here
 *   moves a scene object.
 * - NOT the sim-side toggle message send. Flipping
 *   VelocityInterpolate sends a reliable
 *   `VelocityInterpolateOn`/`Off` message to the sim — but only
 *   after packet-capture verification of the sim-side effect
 *   (spec §8, D-U68-7; G-U68-5 open). Until that verification
 *   lands the toggle drives the client-side static only, and this
 *   file says so instead of pretending the message is proven.
 *   There is no send function here at all.
 * - NOT snapshot interpolation and NOT own-movement prediction.
 *   There is no snapshot buffer anywhere in this file, and
 *   [mayPredictOwnAgentPosition] is unconditionally false.
 * - NOT the WinUI 3 panel. The WinUI 3 position is spec-only per
 *   spec §8: the MOTION SMOOTHING sub-section in Settings · 4030
 *   GRAPHICS (below the six renderer rows) + the frame contract
 *   in the native shell, M3. The bridge Settings section is the
 *   parity reference, visible-but-disabled in M2.
 * - NOT a Diagnostics wiring. The TIME DILATION KPI card already
 *   exists in the diagnostics spec and is NOT CONNECTED until the
 *   SimStats chunk lands (spec §7); this file wires nothing to it.
 *   No extrapolation-state readout is specified (D-U68-9) and none
 *   is invented here.
 * - NOT a camera-smoothing control. Camera smoothing is the
 *   companion follow-up (spec §7, O-U68-8 / U-61 G4); this file
 *   adds no smoothing controls.
 *
 * The PunctualLights.kt:354 light-distance stand-in (no render
 * position, so the last decoded object position stands in for it
 * in `lightDistance()`) stays acknowledged in-tree (K-U68-6) —
 * noted here, not silently "fixed": once the core exposes
 * predicted render positions, the light math consumes them; until
 * then the stand-in is what the bridge has. The moving-light
 * `radius·0.25` shave in that same function is why the stand-in
 * matters: a light that moved since its last update is already
 * being rendered a quarter-radius wrong.
 *
 * No open item from spec §12 is decided here (O-U68-1–O-U68-8):
 * the official ranges/steps, the tick-vs-predict-on-read shape,
 * the public clock accessor, the taper curve shape, the On/Off
 * send gate, the omega wire location + terse velocity unpacking,
 * the Z-clamp height source + region-edge clip definition, and
 * the camera-smoothing home all stay open. The Z-clamp primitives
 * below take their heights as caller inputs precisely because the
 * height source is unpinned (G-U68-10/O-U68-7) — the shell never
 * calls them yet.
 */

/** A 3-vector in Double precision, so the §10 goldens hold to 1e-6. The base's Vec3 is Float; the core claim maps to it. */
data class MotionVec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: MotionVec3) = MotionVec3(x + o.x, y + o.y, z + o.z)
    operator fun times(s: Double) = MotionVec3(x * s, y * s, z * s)
    companion object { val ZERO = MotionVec3(0.0, 0.0, 0.0) }
}

/** The physics timestep the velocity in an update is averaged over (survey F340.1): 1/45 s. */
const val MOTION_PHYSICS_TIMESTEP_SECONDS: Double = 1.0 / 45.0

/** Shipped defaults (spec §2, survey F340.2) — the shipped values, not Linkpoint's preference. */
const val MOTION_VELOCITY_INTERPOLATE_DEFAULT: Boolean = true
const val MOTION_PING_INTERPOLATE_DEFAULT: Boolean = false
const val MOTION_INTERPOLATION_TIME_DEFAULT: Double = 3.0
const val MOTION_PHASE_OUT_DEFAULT: Double = 1.0
const val MOTION_REGION_CROSSING_TIME_DEFAULT: Double = 1.0

/** The honest line under the sub-section header in M2 (spec §4, verbatim). */
const val MOTION_HONEST_LINE = "Motion smoothing arrives with the 3D view (M3)."

/** The VelocityInterpolate toggle's help line (spec §2, verbatim — do not soften to "may affect animations"). */
const val MOTION_TOGGLE_HELP_LINE = "Turning this off also stops llTargetOmega wheels and spinners."

/** The one capabilities key for the whole section (spec §4/§8, D-U68-5). The five settings live or die together. */
const val MOTION_CAPABILITIES_KEY = "motion_interpolation"

/**
 * The five settings under their viewer names (spec §2). The core's
 * setting keys keep the full viewer names; the JSON getter below
 * uses the snake_case shell names from spec §8.
 */
data class MotionSettings(
    val velocityInterpolate: Boolean = MOTION_VELOCITY_INTERPOLATE_DEFAULT,
    val pingInterpolate: Boolean = MOTION_PING_INTERPOLATE_DEFAULT,
    val interpolationTime: Double = MOTION_INTERPOLATION_TIME_DEFAULT,
    val phaseOut: Double = MOTION_PHASE_OUT_DEFAULT,
    val regionCrossingTime: Double = MOTION_REGION_CROSSING_TIME_DEFAULT,
) {
    companion object { val SHIPPED_DEFAULTS = MotionSettings() }
}

/** Shell-side validation (spec §2): each NumberBox accepts any finite, non-negative number. No max is invented (G-U68-1). */
fun isValidMotionSeconds(value: Double): Boolean = value.isFinite() && value >= 0.0

/** A settings value is usable only if it passes validation; otherwise the shipped default stands. Pure; covered by --selftest. */
fun sanitisedMotionSeconds(value: Double, default: Double): Double = if (isValidMotionSeconds(value)) value else default

/**
 * The phase table (spec §3) as a phase, not a strength: the taper
 * curve shape between phase-out and stop is the core claim's pin
 * (O-U68-4), so this function never returns a curve value. The
 * taper start is clamped to `min(phaseOut, interpolationTime)`
 * (spec §8): a `phaseOut` larger than `interpolationTime` does not
 * resurrect the swap.
 */
enum class ExtrapolationPhase { FULL, TAPERING, STOPPED }

fun extrapolationPhase(
    secondsSinceUpdate: Double,
    settings: MotionSettings = MotionSettings.SHIPPED_DEFAULTS,
): ExtrapolationPhase {
    val taperStart = minOf(settings.phaseOut, settings.interpolationTime)
    return when {
        secondsSinceUpdate >= settings.interpolationTime -> ExtrapolationPhase.STOPPED
        secondsSinceUpdate <= taperStart -> ExtrapolationPhase.FULL
        else -> ExtrapolationPhase.TAPERING
    }
}

/**
 * Extrapolation strength at the pinned boundaries only (spec §3,
 * T11): 1.0 for `t <= phaseOut`, 0.0 for `t >= interpolationTime`.
 * Inside the taper zone the strength is null — the curve is
 * O-U68-4, unpinned, and this function refuses to invent one.
 * Pure; covered by --selftest.
 */
fun extrapolationStrength(
    secondsSinceUpdate: Double,
    settings: MotionSettings = MotionSettings.SHIPPED_DEFAULTS,
): Double? = when (extrapolationPhase(secondsSinceUpdate, settings)) {
    ExtrapolationPhase.FULL -> 1.0
    ExtrapolationPhase.STOPPED -> 0.0
    ExtrapolationPhase.TAPERING -> null
}

/**
 * The predict formula (survey F340.1): `new_pos = pos + (vel +
 * 0.5·(dt − 1/45)·accel)·dt`, `new_v = vel + accel·dt`. The velocity
 * in an update is the AVERAGE velocity of the last physics
 * timestep, not the final velocity, so the half-step correction
 * matters — a naive `vel·dt + 0.5·accel·dt²` gives 2.5 for T2, not
 * 2.488889. `dt` is the dilation-scaled frame interval
 * ([effectiveFrameDt]); the caller supplies it — this function
 * never assumes a fixed 1/60. Pure; covered by --selftest (T1–T5).
 */
fun predictPosition(
    position: MotionVec3,
    velocity: MotionVec3,
    acceleration: MotionVec3,
    dtSeconds: Double,
): MotionVec3 {
    val halfStep = 0.5 * (dtSeconds - MOTION_PHYSICS_TIMESTEP_SECONDS)
    return position + (velocity + acceleration * halfStep) * dtSeconds
}

/** The velocity half of the predict formula: `new_v = vel + accel·dt`. Pure; covered by --selftest (T1–T5). */
fun predictVelocity(
    velocity: MotionVec3,
    acceleration: MotionVec3,
    dtSeconds: Double,
): MotionVec3 = velocity + acceleration * dtSeconds

/**
 * The dilation-scaled frame dt (survey F340.1, T10): the real frame
 * interval scaled by region time dilation, not a fixed 1/60. Pure;
 * covered by --selftest.
 */
fun effectiveFrameDt(frameSeconds: Double, timeDilation: Double): Double = frameSeconds * timeDilation

/**
 * The PingInterpolate advance (survey F340.4): advances a freshly
 * received position by `velocity × 0.5 × dilation × (ping + one
 * frame)` at apply time. The delay half first, then the advance —
 * T7 shows dilation shrinking the advance even though the ping is
 * longer. Pure; covered by --selftest (T6–T8).
 */
fun pingAdvanceDelaySeconds(pingSeconds: Double, timeDilation: Double, frameSeconds: Double): Double =
    0.5 * timeDilation * (pingSeconds + frameSeconds)

/** The advance distance along one velocity component (m). A stationary object never moves (T8). Pure; covered by --selftest. */
fun pingAdvanceDistance(velocity: Double, pingSeconds: Double, timeDilation: Double, frameSeconds: Double): Double =
    velocity * pingAdvanceDelaySeconds(pingSeconds, timeDilation, frameSeconds)

/**
 * Omega rotation (T9/T16): `llTargetOmega` wheels and spinners
 * rotate by `omega × seconds`. Rotation continues while translation
 * stops — the official code deliberately does not kill angular
 * velocity on phase-out (`llviewerobject.cpp:2598` comment, survey
 * F340.9). The omega wire location itself is unpinned (G-U68-2),
 * so this is the core-test vector shape, not a shell promise.
 * Pure; covered by --selftest.
 */
fun omegaRotationRadians(omegaRadiansPerSecond: Double, seconds: Double): Double =
    omegaRadiansPerSecond * seconds

/**
 * Whether translation extrapolation is allowed for this object
 * (spec §3 scope guards). All of: not selected, not static, the
 * circuit alive (dead or blocked stops dead at once), inside the
 * 3 s cap, and — if it is crossing regions — inside the region
 * crossing window. Attachments are handled by
 * [translationAllowedForAttachment]: they get angular velocity
 * only, so this function says nothing about them. Own-avatar
 * OBJECTS extrapolate like any other object; the AGENT position
 * never predicts — see [mayPredictOwnAgentPosition]. Pure;
 * covered by --selftest (T14, T15, T17, T18, T19).
 */
fun mayExtrapolateObject(
    selected: Boolean,
    isStatic: Boolean,
    circuitAlive: Boolean,
    secondsSinceUpdate: Double,
    regionCrossingSeconds: Double,
    settings: MotionSettings = MotionSettings.SHIPPED_DEFAULTS,
): Boolean {
    if (selected) return false
    if (isStatic) return false
    if (!circuitAlive) return false
    if (secondsSinceUpdate >= settings.interpolationTime) return false
    if (regionCrossingSeconds > settings.regionCrossingTime) return false
    return true
}

/** Attachments get angular velocity only (spec §3): translation is never extrapolated for an attachment. Pure; covered by --selftest. */
fun translationAllowedForAttachment(isAttachment: Boolean): Boolean = !isAttachment

/**
 * Own-avatar prediction (spec §6, D-U68-8): the agent position
 * moves only on the sim echo (`followOwnAvatar`, 0.01 m
 * threshold); no client prediction, ever. This function is
 * unconditionally false by design — it exists so no call site can
 * "forget" the rule by omitting a flag. Pure; covered by
 * --selftest (T20).
 */
fun mayPredictOwnAgentPosition(): Boolean = false

/**
 * Z-clamp primitives (spec §3 scope guard). Z is clamped to land
 * height for avatars and region max height otherwise — but WHICH
 * call supplies the height at tick time is unpinned (G-U68-10 /
 * O-U68-7), so these take the heights as caller inputs and the
 * shell never calls them yet. The floor primitive keeps a position
 * from sinking below the supplied floor; the ceiling primitive
 * keeps it from rising above the supplied ceiling. Pure; covered
 * by --selftest.
 */
fun clampZToFloor(z: Double, floorHeight: Double): Double = maxOf(z, floorHeight)
fun clampZToCeiling(z: Double, ceilingHeight: Double): Double = minOf(z, ceilingHeight)

/**
 * The M3 frame contract (spec §5, D-U68-7) as the recorded seam:
 * one `lp_motion_tick()` per rendered frame, from the Filament
 * render loop, taking NO `now` argument — the core owns the clock.
 * The bridge has no Filament view, so there is no live tick here:
 * [hasLiveTick] is false and no function in this file calls, wraps,
 * or simulates a tick. The WinUI 3 Filament renderer is the call
 * site, at M3; until then this object is the position, not a stub
 * pretending to tick.
 */
object MotionFrameContract {
    /** The proposed C-ABI action name (spec §8, proposed-only — freeze 152 stands until a claim lands it). */
    const val TICK_NAME = "lp_motion_tick"

    /** The call site, spec-only: the WinUI 3 Filament render loop, one tick per rendered frame (spec §5). */
    const val CALL_SITE = "WinUI 3 Filament render loop — one lp_motion_tick() per rendered frame (spec §5; M3)"

    /** False today: the bridge has no Filament view and no core tick to call. Never fake a live tick. */
    fun hasLiveTick(): Boolean = false

    /** The contract in one line, for the Settings section's honest line and the selftest. */
    fun contractLine(): String = "One $TICK_NAME() per rendered frame, no now argument — the core owns the clock."
}

/**
 * The canonical settings JSON shape (spec §8, proposed-only getter
 * `lp_motion_settings_json`): flat JSON with shipped defaults,
 * snake_case of the viewer setting names. `phase_out` abbreviates
 * `InterpolationPhaseOut` in JSON; the core's setting key keeps the
 * full viewer name. Pure; covered by --selftest.
 */
fun motionSettingsJson(settings: MotionSettings = MotionSettings.SHIPPED_DEFAULTS): String =
    "{ \"velocity_interpolate\": ${settings.velocityInterpolate}, " +
        "\"ping_interpolate\": ${settings.pingInterpolate}, " +
        "\"interpolation_time\": ${settings.interpolationTime}, " +
        "\"phase_out\": ${settings.phaseOut}, " +
        "\"region_crossing_time\": ${settings.regionCrossingTime} }"

/**
 * The capabilities JSON (spec §8, proposed-only getter
 * `lp_motion_capabilities_json`, audit C7): one key for the whole
 * section (D-U68-5). False in M2, true at the U-68 milestone with a
 * live session. Pure; covered by --selftest.
 */
fun motionCapabilitiesJson(motionInterpolation: Boolean = false): String =
    "{ \"$MOTION_CAPABILITIES_KEY\": $motionInterpolation }"
