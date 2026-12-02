package app.linkpoint.pc

import app.linkpoint.core.voice.VoiceProcessingSettings
import dev.onvoid.webrtc.media.audio.AudioProcessingConfig

/**
 * The platform-neutral voice APM plan (design §14 U-32, mirror cycle 69)
 * + its Windows engine translation.
 *
 * The plan mirrors the Android trunk's `core/voice/VoiceApmConfig.kt`
 * (session 272, landed on Linkpoint-Android remote main `aee881cb`,
 * blob `4c4ee9b1bdf4f7319281b49e7d582a73340ee919`): what an engine
 * feeds its libwebrtc `webrtc::AudioProcessing::Config`, derived purely
 * from [VoiceProcessingSettings] (U-62) by the viewer mapping. It lives
 * here, in the bridge, because linkpoint-base carries no APM plan yet
 * (its `core/voice/` has the settings model and the engine boundary,
 * but no plan) and base-seed is read-only to this goal; when base lands
 * one, this bridge copy is deleted, not carried forward.
 *
 * Mirror cycle 70 drift check (Dec 2, 2026): the trunk file was
 * re-read fresh at remote `aee881cb` and compared field-for-field
 * against this copy — the data class and `fromSettings` are identical,
 * zero drift. (The trunk also gained a `VoiceEngine.kt` KDoc note
 * about the `BundlePolicy.MAXBUNDLE` default and a `SunShadow.kt`
 * KDoc note about `FloatArray` equality; the first is already the
 * bridge's `VoiceEngineTranslation.configuration`, the second is
 * trunk-only and not a mirror item.)
 *
 * The mapping is the official viewer's `setAudioConfig`
 * (`indra/llwebrtc/llwebrtc.cpp`, pinned from `llwebrtc.cpp:579-612`
 * @ cf586871 and re-captured @ `a0d172be4421666b61356b1694b04ea036d59f91`,
 * Dec 1, 2026 — session 272 spec-capture):
 * - `mEchoCancellation` → `echo_canceller.enabled`
 *   (`mobile_mode` stays false — the viewer never enables it).
 * - `mAGC` → `gain_controller2.enabled`; `gain_controller1` is
 *   ALWAYS false (AGC2 replaces AGC1) and `adaptive_digital` is
 *   ALWAYS true when AGC2 is on.
 * - `mNoiseSuppressionLevel` NONE / LOW / MODERATE / HIGH / VERY_HIGH:
 *   NONE disables `noise_suppression` (no level applies);
 *   1..4 → kLow / kModerate / kHigh / kVeryHigh.
 * - `high_pass_filter` and `transient_suppression` are ALWAYS true.
 * - The pipeline is ALWAYS multi-channel render + capture, and the
 *   ProcessingConfig is ALWAYS 48,000 Hz, 2 channels (input / output /
 *   reverse) — the 48 kHz stereo Opus path.
 *
 * No DSP lives here and no native code runs here: the plan is pure
 * data, and [VoiceApmTranslation.toEngineConfig] builds a plain
 * `AudioProcessingConfig` POJO — constructing it loads no natives, so
 * it is covered by --selftest on this Linux sandbox. The engine
 * applies it through `AudioProcessing.applyConfig` (native) only where
 * the Windows natives load.
 */
data class VoiceApmConfig(
    /** `echo_canceller.enabled` — the viewer's `VoiceEchoCancellation`. */
    val echoCancellerEnabled: Boolean,
    /** `echo_canceller.mobile_mode` — always false (the viewer never enables it). */
    val echoCancellerMobileMode: Boolean,
    /** `gain_controller1.enabled` — always false (AGC2 replaces AGC1). */
    val gainController1Enabled: Boolean,
    /** `gain_controller2.enabled` — the viewer's `VoiceAutomaticGainControl`. */
    val gainController2Enabled: Boolean,
    /** `gain_controller2.adaptive_digital.enabled` — always true. */
    val gainController2AdaptiveDigital: Boolean,
    /** `high_pass_filter.enabled` — always true. */
    val highPassFilterEnabled: Boolean,
    /** `transient_suppression.enabled` — always true. */
    val transientSuppressionEnabled: Boolean,
    /** `noise_suppression.enabled` — false only at level None (0). */
    val noiseSuppressionEnabled: Boolean,
    /**
     * `noise_suppression.level` — kLow / kModerate / kHigh / kVeryHigh
     * for levels 1..4; null at None (0), where no level applies because
     * the component is disabled.
     */
    val noiseSuppressionLevel: NoiseSuppressionLevel?,
    /** `pipeline.multi_channel_render` — always true. */
    val pipelineMultiChannelRender: Boolean,
    /** `pipeline.multi_channel_capture` — always true. */
    val pipelineMultiChannelCapture: Boolean,
    /** ProcessingConfig sample rate — always 48,000 Hz. */
    val sampleRateHz: Int,
    /** ProcessingConfig channels — always 2 (stereo). */
    val channels: Int,
) {
    /** `webrtc::AudioProcessing::Config::NoiseSuppression::Level`. */
    enum class NoiseSuppressionLevel { LOW, MODERATE, HIGH, VERY_HIGH }

    companion object {
        /** The viewer's ProcessingConfig: 48,000 Hz, 2 channels. */
        const val SAMPLE_RATE_HZ: Int = 48000
        /** The viewer's ProcessingConfig channel count. */
        const val CHANNELS: Int = 2

        /**
         * Builds the APM plan from the U-62 settings by the viewer
         * mapping above. Out-of-range noise levels cannot arrive here
         * ([VoiceProcessingSettings.parse] clamps on parse and the
         * constructor default is in range); a defensive coerce keeps
         * the resolver total anyway.
         */
        fun fromSettings(settings: VoiceProcessingSettings): VoiceApmConfig {
            val level = settings.noiseSuppressionLevel.coerceIn(
                VoiceProcessingSettings.NS_NONE, VoiceProcessingSettings.NS_VERY_HIGH)
            return VoiceApmConfig(
                echoCancellerEnabled = settings.echoCancellation,
                echoCancellerMobileMode = false,
                gainController1Enabled = false,
                gainController2Enabled = settings.automaticGainControl,
                gainController2AdaptiveDigital = true,
                highPassFilterEnabled = true,
                transientSuppressionEnabled = true,
                noiseSuppressionEnabled = level != VoiceProcessingSettings.NS_NONE,
                noiseSuppressionLevel = when (level) {
                    VoiceProcessingSettings.NS_LOW -> NoiseSuppressionLevel.LOW
                    VoiceProcessingSettings.NS_MODERATE -> NoiseSuppressionLevel.MODERATE
                    VoiceProcessingSettings.NS_HIGH -> NoiseSuppressionLevel.HIGH
                    VoiceProcessingSettings.NS_VERY_HIGH -> NoiseSuppressionLevel.VERY_HIGH
                    else -> null
                },
                pipelineMultiChannelRender = true,
                pipelineMultiChannelCapture = true,
                sampleRateHz = SAMPLE_RATE_HZ,
                channels = CHANNELS,
            )
        }
    }
}

/**
 * The plan → `dev.onvoid.webrtc` translation (Windows engine half of
 * U-62/U-32): the viewer's APM values as a webrtc-java
 * [AudioProcessingConfig] POJO. Pure construction — no natives.
 *
 * Honest limits of the webrtc-java 1.0.2 binding, recorded here rather
 * than worked around:
 * - `AudioProcessingConfig.Pipeline`'s fields (`multiChannelRender`,
 *   `multiChannelCapture`, `maximumInternalProcessingRate`) are
 *   package-private in the binding — there is no setter and no public
 *   field, so the plan's always-multi-channel pipeline cannot be
 *   expressed through it; the native defaults apply. The plan still
 *   carries the values so a later binding (or base-side plan) can use
 *   them, and --selftest pins the plan, not the un-settable fields.
 * - There is no `transient_suppression` member on
 *   `AudioProcessingConfig` at all, so the plan's always-true value
 *   likewise cannot be applied through this binding.
 * - `EchoCanceller` has no `mobile_mode` member; the viewer never
 *   enables it, so nothing is lost.
 * - At level None the plan carries no level, so the translation leaves
 *   `noiseSuppression.level` at whatever the fresh POJO defaults to
 *   and only disables the component — setting a level on a disabled
 *   component would be inventing behaviour.
 */
object VoiceApmTranslation {
    fun toEngineConfig(plan: VoiceApmConfig): AudioProcessingConfig {
        val config = AudioProcessingConfig()
        config.echoCanceller.enabled = plan.echoCancellerEnabled
        config.gainController.enabled = plan.gainController1Enabled
        config.gainControllerDigital.enabled = plan.gainController2Enabled
        config.gainControllerDigital.adaptiveDigital.enabled = plan.gainController2AdaptiveDigital
        config.highPassFilter.enabled = plan.highPassFilterEnabled
        config.noiseSuppression.enabled = plan.noiseSuppressionEnabled
        when (plan.noiseSuppressionLevel) {
            VoiceApmConfig.NoiseSuppressionLevel.LOW ->
                config.noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.LOW
            VoiceApmConfig.NoiseSuppressionLevel.MODERATE ->
                config.noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.MODERATE
            VoiceApmConfig.NoiseSuppressionLevel.HIGH ->
                config.noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.HIGH
            VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH ->
                config.noiseSuppression.level = AudioProcessingConfig.NoiseSuppression.Level.VERY_HIGH
            null -> Unit // disabled: no level applies; leave the POJO default alone.
        }
        return config
    }
}
