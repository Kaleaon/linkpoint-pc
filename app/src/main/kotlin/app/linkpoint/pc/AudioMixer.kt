package app.linkpoint.pc

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JSlider
import javax.swing.SwingConstants
import kotlin.math.roundToInt

/**
 * The seven independent audio channels exposed by the desktop audio mixer
 * (matching Firestorm and the official Second Life Viewer).
 */
enum class AudioChannel(val label: String) {
    MASTER("Master"),
    MUSIC("Music"),
    MEDIA("Media"),
    VOICE("Voice"),
    SOUNDS("Sounds"),
    AMBIENT("Ambient"),
    UI("UI"),
}

/**
 * Pure multi-channel audio mixer state with 0..100 integer levels and
 * independent mute flags for all seven channels.
 *
 * Effective gain for any non-Master channel is `masterGain * channelGain`,
 * silenced (`0f`) whenever either Master or that channel is muted.
 */
data class AudioMixerState(
    val masterVolume: Int = DEFAULT_MASTER_VOLUME,
    val masterMuted: Boolean = false,
    val musicVolume: Int = DEFAULT_CHANNEL_VOLUME,
    val musicMuted: Boolean = false,
    val mediaVolume: Int = DEFAULT_CHANNEL_VOLUME,
    val mediaMuted: Boolean = false,
    val voiceVolume: Int = DEFAULT_VOICE_VOLUME,
    val voiceMuted: Boolean = false,
    val soundsVolume: Int = DEFAULT_CHANNEL_VOLUME,
    val soundsMuted: Boolean = false,
    val ambientVolume: Int = DEFAULT_CHANNEL_VOLUME,
    val ambientMuted: Boolean = false,
    val uiVolume: Int = DEFAULT_CHANNEL_VOLUME,
    val uiMuted: Boolean = false,
) {
    fun clamped(): AudioMixerState = copy(
        masterVolume = masterVolume.coerceIn(0, 100),
        musicVolume = musicVolume.coerceIn(0, 100),
        mediaVolume = mediaVolume.coerceIn(0, 100),
        voiceVolume = voiceVolume.coerceIn(0, 100),
        soundsVolume = soundsVolume.coerceIn(0, 100),
        ambientVolume = ambientVolume.coerceIn(0, 100),
        uiVolume = uiVolume.coerceIn(0, 100),
    )

    fun volume(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MASTER -> masterVolume.coerceIn(0, 100)
        AudioChannel.MUSIC -> musicVolume.coerceIn(0, 100)
        AudioChannel.MEDIA -> mediaVolume.coerceIn(0, 100)
        AudioChannel.VOICE -> voiceVolume.coerceIn(0, 100)
        AudioChannel.SOUNDS -> soundsVolume.coerceIn(0, 100)
        AudioChannel.AMBIENT -> ambientVolume.coerceIn(0, 100)
        AudioChannel.UI -> uiVolume.coerceIn(0, 100)
    }

    fun isMuted(channel: AudioChannel): Boolean = when (channel) {
        AudioChannel.MASTER -> masterMuted
        AudioChannel.MUSIC -> musicMuted
        AudioChannel.MEDIA -> mediaMuted
        AudioChannel.VOICE -> voiceMuted
        AudioChannel.SOUNDS -> soundsMuted
        AudioChannel.AMBIENT -> ambientMuted
        AudioChannel.UI -> uiMuted
    }

    fun isEffectivelyMuted(channel: AudioChannel): Boolean =
        masterMuted || isMuted(channel) || effectiveGain(channel) <= 0f

    /** Effective linear gain in `0f..1f`, incorporating Master volume and mute. */
    fun effectiveGain(channel: AudioChannel): Float {
        if (masterMuted) return 0f
        val master = masterVolume.coerceIn(0, 100) / 100f
        if (channel == AudioChannel.MASTER) return master
        if (isMuted(channel)) return 0f
        return (master * (volume(channel) / 100f)).coerceIn(0f, 1f)
    }

    /**
     * Per-category multiplier in `0f..1f` for backends whose upstream mixer
     * (such as [app.linkpoint.core.audio.SoundScene]) already applies Master gain.
     * Returns `0f` immediately whenever Master or [channel] is muted.
     */
    fun categoryRelativeGain(channel: AudioChannel): Float {
        if (masterMuted || isMuted(channel)) return 0f
        return (volume(channel) / 100f).coerceIn(0f, 1f)
    }

    fun withVolume(channel: AudioChannel, level: Int): AudioMixerState {
        val v = level.coerceIn(0, 100)
        return when (channel) {
            AudioChannel.MASTER -> copy(masterVolume = v)
            AudioChannel.MUSIC -> copy(musicVolume = v)
            AudioChannel.MEDIA -> copy(mediaVolume = v)
            AudioChannel.VOICE -> copy(voiceVolume = v)
            AudioChannel.SOUNDS -> copy(soundsVolume = v)
            AudioChannel.AMBIENT -> copy(ambientVolume = v)
            AudioChannel.UI -> copy(uiVolume = v)
        }
    }

    fun withMuted(channel: AudioChannel, muted: Boolean): AudioMixerState = when (channel) {
        AudioChannel.MASTER -> copy(masterMuted = muted)
        AudioChannel.MUSIC -> copy(musicMuted = muted)
        AudioChannel.MEDIA -> copy(mediaMuted = muted)
        AudioChannel.VOICE -> copy(voiceMuted = muted)
        AudioChannel.SOUNDS -> copy(soundsMuted = muted)
        AudioChannel.AMBIENT -> copy(ambientMuted = muted)
        AudioChannel.UI -> copy(uiMuted = muted)
    }

    companion object {
        const val DEFAULT_MASTER_VOLUME = 80
        const val DEFAULT_CHANNEL_VOLUME = 80
        const val DEFAULT_VOICE_VOLUME = 100
    }
}

/** Pure helper math shared by [WebRtcVoiceEngine], [AudioMixerState], and `--selftest`. */
object AudioMixerMath {
    /**
     * Maps a normalized `0f..1f` gain into a native WebRTC speaker volume range
     * `[minVol, maxVol]`. Safely returns [minVol] if the native range is degenerate.
     */
    fun scalePlayoutVolume(gain: Float, minVol: Int, maxVol: Int): Int {
        if (maxVol <= minVol) return minVol
        val clamped = gain.coerceIn(0f, 1f)
        return (minVol + (maxVol - minVol) * clamped).roundToInt().coerceIn(minVol, maxVol)
    }
}

/**
 * Top-bar mixer popover (`JPopupMenu`) exposing all seven [AudioChannel]
 * sliders and mute toggles with live updates and persisted saves on release.
 */
class AudioMixerPopover(
    initialState: AudioMixerState,
    private val onStateChanged: (state: AudioMixerState, commitPersist: Boolean) -> Unit,
) : JPopupMenu() {

    private var state: AudioMixerState = initialState.clamped()
    private var syncing = false

    private val muteBoxes = LinkedHashMap<AudioChannel, JCheckBox>()
    private val sliders = LinkedHashMap<AudioChannel, JSlider>()
    private val valueLabels = LinkedHashMap<AudioChannel, JLabel>()

    init {
        val panel = JPanel(GridBagLayout())
        panel.border = BorderFactory.createEmptyBorder(8, 10, 8, 10)

        val header = JLabel(PcStrings.desktop("Audio Mixer"))
        header.font = header.font.deriveFont(java.awt.Font.BOLD)
        val headerGbc = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            gridwidth = 4
            anchor = GridBagConstraints.WEST
            insets = Insets(0, 0, 6, 0)
        }
        panel.add(header, headerGbc)

        AudioChannel.entries.forEachIndexed { index, channel ->
            val row = index + 1
            val nameLabel = JLabel(PcStrings.desktop(channel.label)).apply {
                preferredSize = Dimension(64, 22)
            }
            val muteBox = JCheckBox(PcStrings.desktop("Mute"), state.isMuted(channel)).apply {
                toolTipText = PcStrings.desktop("Mute ${channel.label}")
                accessibleContext.accessibleName = PcStrings.desktop("Mute ${channel.label}")
            }
            val slider = JSlider(0, 100, state.volume(channel)).apply {
                preferredSize = Dimension(150, 24)
                toolTipText = PcStrings.desktop("${channel.label} volume")
            }
            PcAccessibleControls.updateSliderAnnouncement(
                slider,
                "${channel.label} volume",
                slider.value / 100f,
                PcSliderValueUnit.PERCENT,
            )
            val pctLabel = JLabel("${state.volume(channel)}%", SwingConstants.RIGHT).apply {
                preferredSize = Dimension(38, 22)
            }

            muteBox.addActionListener {
                if (syncing) return@addActionListener
                state = state.withMuted(channel, muteBox.isSelected)
                onStateChanged(state, true)
            }
            slider.addChangeListener {
                pctLabel.text = "${slider.value}%"
                PcAccessibleControls.updateSliderAnnouncement(
                    slider,
                    "${channel.label} volume",
                    slider.value / 100f,
                    PcSliderValueUnit.PERCENT,
                )
                if (syncing) return@addChangeListener
                state = state.withVolume(channel, slider.value)
                onStateChanged(state, !slider.valueIsAdjusting)
            }

            muteBoxes[channel] = muteBox
            sliders[channel] = slider
            valueLabels[channel] = pctLabel

            panel.add(
                nameLabel,
                GridBagConstraints().apply {
                    gridx = 0
                    gridy = row
                    anchor = GridBagConstraints.WEST
                    insets = Insets(2, 0, 2, 6)
                },
            )
            panel.add(
                muteBox,
                GridBagConstraints().apply {
                    gridx = 1
                    gridy = row
                    anchor = GridBagConstraints.WEST
                    insets = Insets(2, 0, 2, 6)
                },
            )
            panel.add(
                slider,
                GridBagConstraints().apply {
                    gridx = 2
                    gridy = row
                    fill = GridBagConstraints.HORIZONTAL
                    weightx = 1.0
                    insets = Insets(2, 0, 2, 6)
                },
            )
            panel.add(
                pctLabel,
                GridBagConstraints().apply {
                    gridx = 3
                    gridy = row
                    anchor = GridBagConstraints.EAST
                    insets = Insets(2, 0, 2, 0)
                },
            )
        }

        layout = BorderLayout()
        add(panel, BorderLayout.CENTER)
    }

    /** Updates all slider/mute controls from [next] without firing change callbacks. */
    fun syncFromState(next: AudioMixerState) {
        syncing = true
        try {
            state = next.clamped()
            for (channel in AudioChannel.entries) {
                muteBoxes[channel]?.let { box ->
                    val muted = state.isMuted(channel)
                    if (box.isSelected != muted) box.isSelected = muted
                }
                sliders[channel]?.let { slider ->
                    val vol = state.volume(channel)
                    if (slider.value != vol) slider.value = vol
                    valueLabels[channel]?.text = "$vol%"
                    PcAccessibleControls.updateSliderAnnouncement(
                        slider,
                        "${channel.label} volume",
                        vol / 100f,
                        PcSliderValueUnit.PERCENT,
                    )
                }
            }
        } finally {
            syncing = false
        }
    }

    /** Exposed for headless selftest verification of slider/mute wiring. */
    fun sliderFor(channel: AudioChannel): JSlider? = sliders[channel]

    /** Exposed for headless selftest verification of slider/mute wiring. */
    fun muteBoxFor(channel: AudioChannel): JCheckBox? = muteBoxes[channel]
}
