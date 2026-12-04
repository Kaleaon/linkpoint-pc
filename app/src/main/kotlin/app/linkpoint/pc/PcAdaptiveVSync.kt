package app.linkpoint.pc

import kotlin.math.roundToInt

/**
 * Adaptive V-Sync parity port — mirror cycle 116 (Android trunk
 * `6bb511b5`). Trunk-verbatim port of the pure parts of the trunk's
 * `app/linkpoint/viewer/world/AdaptiveVSyncController.kt` (blob
 * `54076733`, SHA-1-verified), renamed to the bridge's `Pc*`
 * convention. No Android imports: the trunk's `Surface.setFrameRate`
 * hint and `Renderer.FrameRateOptions` application live in the WinUI
 * 3 shell (spec `mirror116-windows-spec.md` §5); the bridge consumes
 * the resolved [PcVSyncDecision] (frame gate + published status) in
 * [SceneRenderer.frame].
 *
 * The trunk's `DevicePowerDisplayMonitor` (blob `dcf4f7cd`) is
 * Android-only (`DisplayManager` / `BatteryManager` / `PowerManager`)
 * and is NOT ported as a class. Its bridge equivalent is
 * [PcPowerMonitor] below: a pure telemetry holder + the honest
 * desktop default (a desktop has no battery — charging, 100%) and a
 * pure constructor for values a Win32 reader supplies later. No live
 * Win32 calls exist in this sandbox (no JNA on the classpath); the
 * WinUI 3 shell reads the real refresh rate / power state.
 *
 * Traps (Android spec §7, T116-4..T116-9):
 * - Unknown/null vsync keys fail to ADAPTIVE, twice: [PcVSyncMode.byKey]
 *   and the `Prefs` setter rewriting the stored key on next write.
 * - Battery saver overrides everything: 30 FPS + 50–72% scale in EVERY
 *   mode, even Low Latency and even with dynamic resolution OFF.
 * - Battery 0% is NOT "low battery": [PcDevicePowerState.isPowerConstrained]
 *   uses 1..20%; an unreadable battery defaults to 100%.
 * - 90 Hz unplugged-healthy: divisor stays 1 (90 FPS rendered) with a
 *   60 Hz surface hint — a VRR/LTPO hint, NOT a 60 FPS cap.
 * - 120/144 Hz unplugged-healthy halves to 60/72 FPS by default —
 *   intentional battery behaviour, not a bug.
 * - Cubemap capture bypasses the frame gate.
 */

/**
 * User-selectable V-Sync and frame-pacing policy for Linkpoint's 3D viewport.
 */
enum class PcVSyncMode(
    val key: String,
    val label: String,
    val shortLabel: String,
    val summary: String,
) {
    ADAPTIVE(
        key = "adaptive",
        label = "Adaptive V-Sync",
        shortLabel = "Adaptive",
        summary = "Dynamically balances frame latency and tearing prevention from live display refresh rate, battery/thermal state, and GPU load",
    ),
    STRICT(
        key = "strict",
        label = "Strict V-Sync",
        shortLabel = "Strict",
        summary = "Locks every frame to display V-Sync with extra GPU headroom to prevent tearing and micro-stutter",
    ),
    LOW_LATENCY(
        key = "low_latency",
        label = "Low Latency",
        shortLabel = "Low Latency",
        summary = "Minimizes frame queuing and presentation headroom for fastest camera and touch response",
    );

    companion object {
        val DEFAULT: PcVSyncMode = ADAPTIVE

        fun byKey(key: String?): PcVSyncMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Snapshot of current device power and thermal conditions used by [PcAdaptiveVSyncController].
 */
data class PcDevicePowerState(
    val isCharging: Boolean = false,
    val batteryPercent: Int = 100,
    val osPowerSaveMode: Boolean = false,
    val thermalThrottling: Boolean = false,
    val appBatterySaver: Boolean = false,
) {
    /** True when OS/app power saving, thermal pressure, or low unplugged battery warrants 30 FPS eco pacing. */
    val isPowerConstrained: Boolean
        get() = appBatterySaver ||
            osPowerSaveMode ||
            thermalThrottling ||
            (!isCharging && batteryPercent in 1..LOW_BATTERY_THRESHOLD_PERCENT)

    /** True when running unplugged on normal battery without thermal or power-save pressure. */
    val isUnpluggedNormal: Boolean
        get() = !isCharging && !isPowerConstrained

    companion object {
        const val LOW_BATTERY_THRESHOLD_PERCENT = 20
        const val MODERATE_BATTERY_THRESHOLD_PERCENT = 40
    }
}

/**
 * Resolved Filament + presentation pacing parameters.
 *
 * `surfaceFrameRateHint` is the trunk's Android
 * `Surface.setFrameRate` hint (0f leaves display refresh unchanged);
 * on the bridge it is carried for the WinUI 3 shell, which applies it
 * through the Windows presentation path instead. `headRoomRatio`,
 * `scaleRate` and `historySize` are Filament
 * `Renderer.FrameRateOptions` fields, likewise WinUI-applied.
 */
data class PcVSyncDecision(
    val mode: PcVSyncMode,
    val displayRefreshHz: Float,
    /** Integer V-Sync divisor (`1` = full refresh, `2` = half refresh, `4` = 30 FPS on 120 Hz). */
    val vsyncInterval: Int,
    /** Effective presentation target in frames per second. */
    val targetFps: Float,
    /** Optional `Surface.setFrameRate` hint (0f leaves display refresh unchanged). */
    val surfaceFrameRateHint: Float,
    /** Filament `Renderer.FrameRateOptions.headRoomRatio`. */
    val headRoomRatio: Float,
    /** Filament `Renderer.FrameRateOptions.scaleRate`. */
    val scaleRate: Float,
    /** Filament `Renderer.FrameRateOptions.history`. */
    val historySize: Int,
    /** True requests `Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` for strict tear-free cadence. */
    val fixedSourceCompatibility: Boolean,
    /** True when adaptive load backpressure stepped the interval down to prevent tearing/judder. */
    val steppedDownForLoad: Boolean,
    /** Compact telemetry tag for Settings and the 3D HUD strip. */
    val statusBadge: String,
)

/**
 * Pure, JVM-testable Adaptive V-Sync controller that balances input latency and tearing
 * prevention using:
 * 1. Live display refresh rate (60 / 90 / 120 / 144 Hz)
 * 2. Device power & thermal state (charging, battery %, OS Battery Saver, thermal status, app Battery Saver)
 * 3. Hysteresis-filtered GPU backpressure (`Renderer.hasGpuFallenBehind()`)
 *
 * Bridge note: the bridge has no `hasGpuFallenBehind` signal (no
 * Filament renderer here), so [recordFrameHealth] is never fed by the
 * bridge yet — the controller stays in its un-stepped state and
 * [isSteppedDownForLoad] stays false until a GL frame-time signal
 * feeds it (spec §5, follow-up). The resolve/gate logic is still live:
 * battery saver, power state and refresh rate drive the decision.
 */
class PcAdaptiveVSyncController(
    private val stepDownBehindFrames: Int = DEFAULT_STEP_DOWN_BEHIND_FRAMES,
    private val stepUpHealthyFrames: Int = DEFAULT_STEP_UP_HEALTHY_FRAMES,
) {
    private var consecutiveBehindFrames = 0
    private var consecutiveHealthyFrames = 0
    var isSteppedDownForLoad: Boolean = false
        private set

    /**
     * Records whether the GPU fell behind the target V-Sync deadline on the latest frame.
     * Returns `true` if the load step-down state transitioned (requiring a renderer update).
     */
    fun recordFrameHealth(gpuFallenBehind: Boolean): Boolean {
        if (gpuFallenBehind) {
            consecutiveBehindFrames++
            consecutiveHealthyFrames = 0
            if (!isSteppedDownForLoad && consecutiveBehindFrames >= stepDownBehindFrames) {
                isSteppedDownForLoad = true
                return true
            }
        } else {
            consecutiveBehindFrames = 0
            if (isSteppedDownForLoad) {
                consecutiveHealthyFrames++
                if (consecutiveHealthyFrames >= stepUpHealthyFrames) {
                    isSteppedDownForLoad = false
                    consecutiveHealthyFrames = 0
                    return true
                }
            }
        }
        return false
    }

    /** Clears adaptive GPU-load hysteresis (e.g., when switching modes or resuming). */
    fun resetLoadState() {
        consecutiveBehindFrames = 0
        consecutiveHealthyFrames = 0
        isSteppedDownForLoad = false
    }

    /**
     * Resolves concrete Filament + Surface frame-pacing parameters for the active [mode],
     * [displayRefreshHz], and [power] snapshot.
     */
    fun resolve(
        mode: PcVSyncMode,
        displayRefreshHz: Float,
        power: PcDevicePowerState,
    ): PcVSyncDecision {
        val refreshHz = sanitizeRefreshHz(displayRefreshHz)

        // Explicit in-app Battery Saver always caps cleanly to 30 FPS regardless of V-Sync mode.
        if (power.appBatterySaver) {
            val ecoDivisor = divisorForTarget(refreshHz, PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            val ecoFps = (refreshHz / ecoDivisor).coerceAtMost(PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            return PcVSyncDecision(
                mode = mode,
                displayRefreshHz = refreshHz,
                vsyncInterval = ecoDivisor,
                targetFps = ecoFps,
                surfaceFrameRateHint = PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat(),
                headRoomRatio = 0.12f,
                scaleRate = 0.15f,
                historySize = 12,
                fixedSourceCompatibility = true,
                steppedDownForLoad = false,
                statusBadge = "Eco ${ecoFps.roundToInt()}Hz",
            )
        }

        return when (mode) {
            PcVSyncMode.STRICT -> PcVSyncDecision(
                mode = mode,
                displayRefreshHz = refreshHz,
                vsyncInterval = 1,
                targetFps = refreshHz,
                surfaceFrameRateHint = refreshHz,
                headRoomRatio = 0.15f,
                scaleRate = 0.125f,
                historySize = 15,
                fixedSourceCompatibility = true,
                steppedDownForLoad = false,
                statusBadge = "Strict ${refreshHz.roundToInt()}Hz",
            )

            PcVSyncMode.LOW_LATENCY -> PcVSyncDecision(
                mode = mode,
                displayRefreshHz = refreshHz,
                vsyncInterval = 1,
                targetFps = refreshHz,
                surfaceFrameRateHint = 0f,
                headRoomRatio = 0.0f,
                scaleRate = 0.20f,
                historySize = 5,
                fixedSourceCompatibility = false,
                steppedDownForLoad = false,
                statusBadge = "Low-Lat ${refreshHz.roundToInt()}Hz",
            )

            PcVSyncMode.ADAPTIVE -> resolveAdaptive(refreshHz, power)
        }
    }

    private fun resolveAdaptive(
        refreshHz: Float,
        power: PcDevicePowerState,
    ): PcVSyncDecision {
        // 1. OS Battery Saver, thermal throttling, or low unplugged battery -> clean 30 FPS divisor.
        if (power.isPowerConstrained) {
            val divisor = divisorForTarget(refreshHz, PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            val fps = (refreshHz / divisor).coerceAtMost(PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat())
            val reason = when {
                power.thermalThrottling -> "thermal"
                power.osPowerSaveMode -> "saver"
                else -> "low-bat"
            }
            return PcVSyncDecision(
                mode = PcVSyncMode.ADAPTIVE,
                displayRefreshHz = refreshHz,
                vsyncInterval = divisor,
                targetFps = fps,
                surfaceFrameRateHint = PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat(),
                headRoomRatio = 0.12f,
                scaleRate = 0.15f,
                historySize = 12,
                fixedSourceCompatibility = true,
                steppedDownForLoad = false,
                statusBadge = "Adapt ${fps.roundToInt()}Hz ($reason)",
            )
        }

        // 2. Unplugged normal battery: balance smoothness & power on high-refresh displays.
        if (power.isUnpluggedNormal) {
            if (refreshHz >= HIGH_REFRESH_120_THRESHOLD_HZ) {
                // 120 Hz / 144 Hz on battery -> clean half-rate (60 / 72 FPS), or quarter-rate if GPU overloaded.
                val baseDivisor = 2
                val effectiveDivisor = if (isSteppedDownForLoad) {
                    divisorForTarget(refreshHz, PcRenderOptimization.BATTERY_SAVER_TARGET_FPS.toFloat()).coerceAtLeast(3)
                } else {
                    baseDivisor
                }
                val fps = refreshHz / effectiveDivisor
                return PcVSyncDecision(
                    mode = PcVSyncMode.ADAPTIVE,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = effectiveDivisor,
                    targetFps = fps,
                    surfaceFrameRateHint = fps,
                    headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.10f,
                    scaleRate = 0.16f,
                    historySize = 10,
                    fixedSourceCompatibility = true,
                    steppedDownForLoad = isSteppedDownForLoad,
                    statusBadge = "Adapt ${fps.roundToInt()}Hz",
                )
            }

            if (refreshHz >= HIGH_REFRESH_90_THRESHOLD_HZ) {
                // 90 Hz on battery: step to tear-free 45 Hz when battery <= 40% or GPU behind;
                // otherwise hint 60 Hz for seamless LTPO/VRR panels while keeping clean native pacing.
                val stepHalf = isSteppedDownForLoad ||
                    power.batteryPercent in 1..PcDevicePowerState.MODERATE_BATTERY_THRESHOLD_PERCENT
                val divisor = if (stepHalf) 2 else 1
                val fps = refreshHz / divisor
                val surfaceHint = if (stepHalf) fps else 60f
                return PcVSyncDecision(
                    mode = PcVSyncMode.ADAPTIVE,
                    displayRefreshHz = refreshHz,
                    vsyncInterval = divisor,
                    targetFps = fps,
                    surfaceFrameRateHint = surfaceHint,
                    headRoomRatio = if (stepHalf) 0.12f else 0.09f,
                    scaleRate = 0.16f,
                    historySize = 10,
                    fixedSourceCompatibility = stepHalf,
                    steppedDownForLoad = isSteppedDownForLoad,
                    statusBadge = "Adapt ${fps.roundToInt()}Hz",
                )
            }

            // 60 Hz on battery: lock 60 FPS with balanced headroom, step to tear-free 30 FPS under GPU load.
            val divisor = if (isSteppedDownForLoad) 2 else 1
            val fps = refreshHz / divisor
            return PcVSyncDecision(
                mode = PcVSyncMode.ADAPTIVE,
                displayRefreshHz = refreshHz,
                vsyncInterval = divisor,
                targetFps = fps,
                surfaceFrameRateHint = fps,
                headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.08f,
                scaleRate = 0.16f,
                historySize = 9,
                fixedSourceCompatibility = isSteppedDownForLoad,
                steppedDownForLoad = isSteppedDownForLoad,
                statusBadge = "Adapt ${fps.roundToInt()}Hz",
            )
        }

        // 3. Plugged in & cool: favor low latency at native refresh rate, stepping cleanly to half-rate only if GPU falls behind.
        val divisor = if (isSteppedDownForLoad) 2 else 1
        val fps = refreshHz / divisor
        return PcVSyncDecision(
            mode = PcVSyncMode.ADAPTIVE,
            displayRefreshHz = refreshHz,
            vsyncInterval = divisor,
            targetFps = fps,
            surfaceFrameRateHint = fps,
            headRoomRatio = if (isSteppedDownForLoad) 0.12f else 0.06f,
            scaleRate = 0.18f,
            historySize = if (isSteppedDownForLoad) 11 else 7,
            fixedSourceCompatibility = isSteppedDownForLoad,
            steppedDownForLoad = isSteppedDownForLoad,
            statusBadge = if (isSteppedDownForLoad) "Adapt ${fps.roundToInt()}Hz (load)" else "Adapt ${fps.roundToInt()}Hz",
        )
    }

    companion object {
        const val DEFAULT_REFRESH_HZ = 60f
        const val MIN_REFRESH_HZ = 24f
        const val MAX_REFRESH_HZ = 240f
        const val HIGH_REFRESH_90_THRESHOLD_HZ = 85f
        const val HIGH_REFRESH_120_THRESHOLD_HZ = 110f
        const val DEFAULT_STEP_DOWN_BEHIND_FRAMES = 6
        const val DEFAULT_STEP_UP_HEALTHY_FRAMES = 90
        const val FRAME_PACING_TOLERANCE_NS = 2_000_000L

        fun sanitizeRefreshHz(rawHz: Float): Float =
            if (rawHz.isNaN() || rawHz.isInfinite() || rawHz <= 0f) DEFAULT_REFRESH_HZ
            else rawHz.coerceIn(MIN_REFRESH_HZ, MAX_REFRESH_HZ)

        fun divisorForTarget(refreshHz: Float, targetFps: Float): Int {
            if (targetFps <= 0f) return 1
            return (refreshHz / targetFps).roundToInt().coerceIn(1, 8)
        }

        /**
         * Pure frame gate honoring [decision.vsyncInterval] and [decision.targetFps]
         * across 60/90/120/144 Hz panels without causing double-skip judder.
         * This IS the live gate (called in [SceneRenderer.frame] and in
         * the trunk's `WorldRenderer.doFrame`); the other 30-FPS gate
         * ([PcRenderOptimization.shouldRenderFrameBatterySaverTestOnly])
         * is test-only dead code.
         */
        fun shouldRenderFrame(
            frameTimeNanos: Long,
            lastRenderedFrameNanos: Long,
            decision: PcVSyncDecision,
            capturingCubemap: Boolean = false,
        ): Boolean {
            if (capturingCubemap || lastRenderedFrameNanos == 0L || decision.vsyncInterval <= 1) {
                return true
            }
            val elapsedNs = frameTimeNanos - lastRenderedFrameNanos
            if (elapsedNs < 0L) return true
            val targetIntervalNs = (1_000_000_000.0 / decision.targetFps.coerceAtLeast(1f)).toLong()
            return elapsedNs >= (targetIntervalNs - FRAME_PACING_TOLERANCE_NS).coerceAtLeast(0L)
        }
    }
}

/**
 * Live hardware snapshot of display refresh timing and power/thermal
 * state — the bridge half of the trunk's `DisplayPowerTelemetry`.
 * `appVsyncOffsetNanos` / `presentationDeadlineNanos` are Android
 * display values with no bridge source yet; they ride as 0 / one
 * frame at the current refresh rate until the WinUI 3 shell supplies
 * real ones (spec §5).
 */
data class PcDisplayPowerTelemetry(
    val refreshRateHz: Float = PcAdaptiveVSyncController.DEFAULT_REFRESH_HZ,
    val appVsyncOffsetNanos: Long = 0L,
    val presentationDeadlineNanos: Long = 16_666_666L,
    val powerState: PcDevicePowerState = PcDevicePowerState(),
)

/**
 * Bridge equivalent of the trunk's `DevicePowerDisplayMonitor` — pure
 * telemetry construction only. The trunk reads live Android hardware
 * (`DisplayManager`, sticky `ACTION_BATTERY_CHANGED`, `PowerManager`
 * saver/thermal); this sandbox has no Win32 reader (no JNA on the
 * classpath), so the bridge uses the honest desktop default and the
 * WinUI 3 shell supplies live values later (spec §5). The default is
 * a desktop: plugged in, battery 100%, no saver, no thermal pressure —
 * so Adaptive resolves to full native refresh until a real reader
 * says otherwise. An unreadable battery defaults to 100% (trunk rule,
 * trap T116-7); battery 0% is NOT low battery (1..20% is).
 */
object PcPowerMonitor {
    /** The desktop default telemetry (optionally with the app Battery Saver flag). */
    fun desktopDefault(appBatterySaver: Boolean = false): PcDisplayPowerTelemetry =
        PcDisplayPowerTelemetry(
            refreshRateHz = PcAdaptiveVSyncController.DEFAULT_REFRESH_HZ,
            appVsyncOffsetNanos = 0L,
            presentationDeadlineNanos = 16_666_666L,
            powerState = PcDevicePowerState(
                isCharging = true,
                batteryPercent = 100,
                osPowerSaveMode = false,
                thermalThrottling = false,
                appBatterySaver = appBatterySaver,
            ),
        )

    /** Telemetry from values a platform reader supplies (refresh sanitised to 24–240 Hz). */
    fun fromDesktop(
        refreshHz: Float,
        isCharging: Boolean,
        batteryPercent: Int,
        osPowerSaveMode: Boolean,
        thermalThrottling: Boolean,
        appBatterySaver: Boolean,
    ): PcDisplayPowerTelemetry {
        val hz = PcAdaptiveVSyncController.sanitizeRefreshHz(refreshHz)
        return PcDisplayPowerTelemetry(
            refreshRateHz = hz,
            appVsyncOffsetNanos = 0L,
            presentationDeadlineNanos = (1_000_000_000.0 / hz).toLong(),
            powerState = PcDevicePowerState(
                isCharging = isCharging,
                batteryPercent = batteryPercent.coerceIn(0, 100),
                osPowerSaveMode = osPowerSaveMode,
                thermalThrottling = thermalThrottling,
                appBatterySaver = appBatterySaver,
            ),
        )
    }
}
