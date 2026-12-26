package app.linkpoint.pc

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Quick-Prefs drawer (mirror cycle 344 — QuickPrefsDrawer as landed
 * on Android in a60b1d1c, blob ace465e8, 396 lines; Firestorm Quick
 * Preferences in spirit, reachable from the World HUD without leaving
 * the 3D scene or burying daily-driver adjustments inside Settings).
 *
 * This file is the drawer's PURE half: every value Android hard-codes
 * in the drawer, ported verbatim, plus the orbit-camera application
 * over the bridge's [OrbitCamera]. It has no session, no UI and no
 * I/O, so the selftest pins it without a login. The Swing half is
 * [PcQuickPrefsPanel]; Main wires the two together at login.
 *
 * WINUI 3 POSITION: the native shell has no Quick-Prefs home yet —
 * this panel is the parity reference for it. No second UI is built
 * here. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 *
 * What is LIVE vs HONESTLY DISABLED (Android's drawer re-surfaced
 * here, section by section):
 * - Presence chips — LIVE via [PcPresenceHost.setPresenceStatus]
 *   (cycle 343; ONLINE / AWAY / BUSY, same labels + short labels).
 * - Movement chips — LIVE via the cycle-338 AppConfig keys
 *   (`movement_control_style` / `joystick_horizontal_mode`) +
 *   [View3DPanel.applyMovementSettings]; the axis row shows only
 *   while JOYSTICK is stored, exactly as Android does.
 * - Always Run — DISABLED: the base has no always-run verb
 *   (base-seed has no `setAlwaysRun` anywhere in ViewerSession —
 *   the Android session's `_alwaysRun` + AgentUpdate flag never
 *   landed in linkpoint-base). The toggle is shown greyed with the
 *   reason, never a fake switch. Base follow-up: land
 *   `setAlwaysRun` in base, then enable this row.
 * - Flight Mode — DISABLED: no bridge fly surface (View3DPanel:
 *   "TOGGLE_FLY has no bridge movement surface"; the joystick
 *   passes fly=false). Base follow-up: a fly verb in base.
 * - Hover Height — DISABLED: the base has no `setLocalHoverHeight`
 *   (no hover verb anywhere in base-seed ViewerSession). The slider
 *   + Reset are shown greyed; the snap/format helpers below are
 *   ported verbatim so the row enables with one wiring change once
 *   the verb exists.
 * - Camera presets — LIVE over [OrbitCamera] (Rear / Front / Side /
 *   Overhead verbatim; Mouselook DISABLED — the bridge has no
 *   mouselook camera mode, same as the Camera tab's disabled
 *   Mouselook button).
 * - Sky presets — DISABLED: the base has no `setFixedEnvironment` /
 *   `clearFixedEnvironment` (no fixed-environment verb anywhere in
 *   base-seed ViewerSession). The five presets' numbers are ported
 *   verbatim as [PcQuickSkyPreset] data so the row enables with one
 *   wiring change once the verb exists.
 * - Graphics sliders/toggles — LIVE: draw distance via AppConfig
 *   `drawDistance` (Android's slider range 64–256 m, inside the
 *   bridge's 16–512 clamp); max avatar complexity via the new
 *   AppConfig `max_avatar_complexity` key (Android's exact key,
 *   default 120_000, 5k step — the bridge previously fixed it at
 *   120_000 with no pref, D116-13); glow via AppConfig `glowOn`;
 *   battery saver via AppConfig `battery_saver_enabled` +
 *   [View3DPanel.applyRenderSettings]. The complexity cap is stored
 *   and feeds preset matching / the snapshot; no live ARC resolver
 *   exists in the bridge renderer yet, so the slider does not
 *   change live avatar rendering (noted on the panel).
 */

// ---- Camera presets (Android QuickPrefsDrawer.applyQuickCameraPreset) ----

/** The five camera presets on the drawer's Camera Presets row. */
enum class PcQuickCameraPreset(val label: String) {
    REAR("Rear"),
    FRONT("Front"),
    SIDE("Side"),
    OVERHEAD("Overhead"),
    MOUSELOOK("Mouselook"),
}

/** The orbit-camera state a preset resolves to: yaw/pitch in radians, distance in metres. */
data class PcQuickCameraState(val yaw: Float, val pitch: Float, val distance: Float)

/** Android CameraRig.resetToDefault(): ORBIT, pitch 0.32, distance 7.5, yaw unchanged. */
const val QUICK_CAMERA_RESET_PITCH = 0.32f
const val QUICK_CAMERA_RESET_DISTANCE = 7.5f

/**
 * Apply [preset] to [current] — Android's applyQuickCameraPreset,
 * verbatim values: Rear (pitch 0.28, 6.5 m), Front (yaw +π, pitch
 * 0.14, 3.8 m), Side (yaw +π/2, pitch 0.18, 4.6 m), Overhead (pitch
 * 1.15, 12.0 m). Returns null for MOUSELOOK: Android toggles
 * CameraRig into MOUSELOOK mode, and the bridge has no mouselook
 * camera mode — the caller disables that chip (see
 * [PcQuickPrefsAvailability]).
 */
fun pcQuickCameraPresetState(current: PcQuickCameraState, preset: PcQuickCameraPreset): PcQuickCameraState? =
    when (preset) {
        PcQuickCameraPreset.REAR -> current.copy(pitch = 0.28f, distance = 6.5f)
        PcQuickCameraPreset.FRONT -> current.copy(
            yaw = current.yaw + PI.toFloat(),
            pitch = 0.14f,
            distance = 3.8f,
        )
        PcQuickCameraPreset.SIDE -> current.copy(
            yaw = current.yaw + (PI / 2.0).toFloat(),
            pitch = 0.18f,
            distance = 4.6f,
        )
        PcQuickCameraPreset.OVERHEAD -> current.copy(pitch = 1.15f, distance = 12.0f)
        PcQuickCameraPreset.MOUSELOOK -> null
    }

/** Android CameraRig.resetToDefault() with no avatar yaw: pitch/distance to default, yaw kept. */
fun pcQuickCameraResetState(current: PcQuickCameraState): PcQuickCameraState =
    current.copy(pitch = QUICK_CAMERA_RESET_PITCH, distance = QUICK_CAMERA_RESET_DISTANCE)

/**
 * Drive the bridge orbit camera to [state], clamped into
 * [OrbitCamera]'s own ranges (pitch [0.02, 1.52] rad, distance
 * [1.5, 500] m — every Android preset value is already inside).
 * Note the reset default here (pitch 0.32, distance 7.5) is Android's,
 * not the 3D view reset button's (0.45 / 35 m): the drawer's Reset is
 * the Android reset, the toolbar reset stays the bridge's.
 */
fun OrbitCamera.applyQuickCameraState(state: PcQuickCameraState) {
    yaw = state.yaw
    pitch = state.pitch.coerceIn(0.02f, 1.52f)
    distance = state.distance.coerceIn(1.5f, 500f)
}

// ---- Hover height (Android ViewerHost.setLocalHoverHeight + drawer slider) ----

/** The hover slider range (Android: valueRange -0.50f..0.50f). */
const val QUICK_HOVER_MIN_METERS = -0.50f
const val QUICK_HOVER_MAX_METERS = 0.50f

/** The slider snap-to-zero band (Android: |next| < 0.015f snaps to 0). */
const val QUICK_HOVER_SNAP_METERS = 0.015f

/** The Reset button enables only past this (Android: |hoverHeight| > 0.004f). */
const val QUICK_HOVER_RESET_THRESHOLD_METERS = 0.004f

/**
 * The drawer's hover-height snap: clamp to ±0.50 m, then snap to
 * exactly 0 inside the 0.015 m band (Android's onValueChange; the
 * host's setLocalHoverHeight applies the same clamp + a 0.004 m
 * deadzone on the stored value).
 */
fun pcSnapHoverHeight(next: Float): Float {
    val clamped = next.coerceIn(QUICK_HOVER_MIN_METERS, QUICK_HOVER_MAX_METERS)
    return if (abs(clamped) < QUICK_HOVER_SNAP_METERS) 0f else clamped
}

/** Android's Reset-button rule: enabled only when |hover| > 0.004 m. */
fun pcHoverResetEnabled(hoverHeight: Float): Boolean =
    abs(hoverHeight) > QUICK_HOVER_RESET_THRESHOLD_METERS

/** Android's hover label format: "%+.2f m" (Locale.US). */
fun pcFormatHoverHeight(hoverHeight: Float): String =
    String.format(java.util.Locale.US, "%+.2f m", hoverHeight)

// ---- Draw distance (desktop slider aligned with LodUi 16–512 m) ----

/** The draw-distance slider range, aligned with [LodUi.DRAW_DISTANCE_MIN]..[LodUi.DRAW_DISTANCE_MAX] (16–512 m). */
const val QUICK_DRAW_DISTANCE_MIN_METERS = LodUi.DRAW_DISTANCE_MIN.toFloat()
const val QUICK_DRAW_DISTANCE_MAX_METERS = LodUi.DRAW_DISTANCE_MAX.toFloat()

/** Quick-Prefs draw-distance slider: whole metres, clamped to [LodUi.DRAW_DISTANCE_MIN]–[LodUi.DRAW_DISTANCE_MAX] (16–512 m). */
fun pcQuickDrawDistanceMeters(meters: Float): Int =
    LodUi.clampDrawDistance(meters.roundToInt())

// ---- Max avatar complexity (Android drawer slider) ----

/** The complexity slider range + step (Android: 20_000f..350_000f, 5_000 steps). */
const val QUICK_MAX_COMPLEXITY_MIN = 20_000
const val QUICK_MAX_COMPLEXITY_MAX = 350_000
const val QUICK_MAX_COMPLEXITY_STEP = 5_000

/** Android's default max avatar complexity (also the bridge's pre-344 fixed value). */
const val QUICK_MAX_COMPLEXITY_DEFAULT = 120_000

/** Clamp a stored/loaded complexity into Android's 20k–350k range. */
fun pcClampMaxComplexity(arc: Int): Int =
    arc.coerceIn(QUICK_MAX_COMPLEXITY_MIN, QUICK_MAX_COMPLEXITY_MAX)

/**
 * Android's complexity snap: round the raw slider value to the
 * nearest 5_000, then clamp to 20k–350k.
 */
fun pcSnapMaxComplexity(raw: Float): Int =
    pcClampMaxComplexity((raw / QUICK_MAX_COMPLEXITY_STEP.toFloat()).roundToInt() * QUICK_MAX_COMPLEXITY_STEP)

/** Android's complexity label format: "120k ARC". */
fun pcFormatMaxComplexity(arc: Int): String =
    "${(arc / 1_000f).roundToInt()}k ARC"

// ---- Sky presets (Android QuickPrefsDrawer.applyQuickSkyPreset) ----

/**
 * One sky preset's fixed-environment parameters, verbatim from
 * Android's applyQuickSkyPreset / buildPhototoolsSky calls
 * (base = Env.DEFAULT_SKY, water = Env.DEFAULT_WATER in every case).
 * REGION carries no parameters: it clears the fixed environment
 * (Android: host.session.clearFixedEnvironment()).
 *
 * BLOCKED ON BASE: the base has no setFixedEnvironment /
 * clearFixedEnvironment, so these are data only until that verb
 * lands — the panel shows the chips disabled with the reason.
 */
enum class PcQuickSkyPreset(
    val label: String,
    val azimuthDeg: Double?,
    val elevationDeg: Double?,
    val sunlight: DoubleArray?,
    val ambient: DoubleArray?,
    val blueHorizon: DoubleArray?,
    val blueDensity: DoubleArray?,
    val hazeHorizon: Double?,
    val starBrightness: Double?,
) {
    REGION("Region", null, null, null, null, null, null, null, null),
    MIDDAY(
        "Midday", 20.0, 76.0,
        sunlight = doubleArrayOf(0.95, 0.96, 1.0),
        ambient = doubleArrayOf(0.32, 0.34, 0.38),
        blueHorizon = doubleArrayOf(0.45, 0.56, 0.78),
        blueDensity = doubleArrayOf(0.22, 0.48, 0.84),
        hazeHorizon = 0.14,
        starBrightness = 0.0,
    ),
    GOLDEN_HOUR(
        "Golden Hour", 245.0, 18.0,
        sunlight = doubleArrayOf(1.0, 0.72, 0.42),
        ambient = doubleArrayOf(0.28, 0.22, 0.20),
        blueHorizon = doubleArrayOf(0.88, 0.55, 0.34),
        blueDensity = doubleArrayOf(0.32, 0.42, 0.64),
        hazeHorizon = 0.34,
        starBrightness = 20.0,
    ),
    PORTRAIT(
        "Portrait", 42.0, 52.0,
        sunlight = doubleArrayOf(0.92, 0.91, 0.90),
        ambient = doubleArrayOf(0.56, 0.56, 0.58),
        blueHorizon = doubleArrayOf(0.62, 0.72, 0.86),
        blueDensity = doubleArrayOf(0.28, 0.46, 0.72),
        hazeHorizon = 0.12,
        starBrightness = 0.0,
    ),
    SUNSET(
        "Sunset", 265.0, 6.0,
        sunlight = doubleArrayOf(0.98, 0.44, 0.24),
        ambient = doubleArrayOf(0.22, 0.16, 0.22),
        blueHorizon = doubleArrayOf(0.84, 0.34, 0.28),
        blueDensity = doubleArrayOf(0.22, 0.24, 0.48),
        hazeHorizon = 0.46,
        starBrightness = 120.0,
    ),
    MIDNIGHT(
        "Midnight", 180.0, -28.0,
        sunlight = doubleArrayOf(0.08, 0.10, 0.16),
        ambient = doubleArrayOf(0.08, 0.10, 0.16),
        blueHorizon = doubleArrayOf(0.06, 0.09, 0.18),
        blueDensity = doubleArrayOf(0.04, 0.07, 0.16),
        hazeHorizon = 0.20,
        starBrightness = 500.0,
    ),
    ;

    /** True only for REGION — the "clear the fixed environment" preset. */
    val clearsFixedEnvironment: Boolean get() = this == REGION
}

/**
 * Which drawer rows are live on the bridge and which are honestly
 * disabled, with the reason each disabled row carries on the panel.
 * The reasons name the missing base verb so a base follow-up can
 * enable the row without re-deriving anything.
 */
object PcQuickPrefsAvailability {
    const val PRESENCE_LIVE = true
    const val MOVEMENT_LIVE = true
    const val CAMERA_ORBIT_LIVE = true
    const val GRAPHICS_LIVE = true

    const val ALWAYS_RUN_LIVE = false
    const val ALWAYS_RUN_BLOCKED_REASON =
        "Needs base setAlwaysRun — no always-run verb in linkpoint-base yet."
    const val FLY_LIVE = false
    const val FLY_BLOCKED_REASON =
        "Needs a base fly verb — TOGGLE_FLY has no bridge movement surface."
    const val HOVER_LIVE = false
    const val HOVER_BLOCKED_REASON =
        "Needs base setLocalHoverHeight — no hover verb in linkpoint-base yet."
    const val MOUSELOOK_LIVE = false
    const val MOUSELOOK_BLOCKED_REASON =
        "No mouselook camera mode in the bridge 3D view."
    const val SKY_LIVE = true
    const val SKY_BLOCKED_REASON =
        "Environment changes are restricted by RLVa"
}
