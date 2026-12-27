package app.linkpoint.pc

import java.awt.Desktop
import java.net.URI
import javax.swing.JButton
import javax.swing.JLabel

/**
 * Launches [uri] in the system browser on a background daemon thread so
 * Swing's Event Dispatch Thread is never blocked.
 */
internal fun openExternalBrowserAsync(uri: URI, logContext: String) {
    Thread({
        runCatching {
            if (Desktop.isDesktopSupported()) {
                val desktop = Desktop.getDesktop()
                if (desktop.isSupported(Desktop.Action.BROWSE)) {
                    desktop.browse(uri)
                }
            }
        }.onFailure { e ->
            AppLog.error("$logContext: failed to open media URL in browser", e)
        }
    }, "linkpoint-open-media-browser").apply { isDaemon = true }.start()
}

/**
 * Shared Swing controller for parcel music playback and parcel media URL
 * controls, used by both [PcParcelPanel] and [PcParcelAdminPanel].
 */
internal class ParcelMusicMediaController(
    private val musicPlayStopButton: JButton,
    private val copyMusicUrlButton: JButton,
    private val openMediaButton: JButton,
    private val copyMediaUrlButton: JButton,
    private val streamStatusLabel: JLabel,
    private val musicUrlProvider: () -> String,
    private val mediaUrlProvider: () -> String,
    private val musicSnapshotProvider: () -> ParcelMusicSnapshot,
    private val onPlayMusic: (String) -> Unit,
    private val onStopMusic: () -> Unit,
    private val onOpenMediaUrl: (URI) -> Unit,
    private val onCopyText: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onAfterMusicToggle: () -> Unit,
) {
    fun bind() {
        musicPlayStopButton.addActionListener {
            val snap = musicSnapshotProvider()
            if (snap.state.isActive) {
                onStopMusic()
            } else {
                val url = musicUrlProvider()
                if (StreamUrlValidator.isValid(url)) {
                    onPlayMusic(url)
                } else {
                    onStatus(PcStrings.desktop("Parcel music URL is missing or not an HTTP/HTTPS stream."))
                }
            }
            onAfterMusicToggle()
        }

        copyMusicUrlButton.addActionListener {
            val url = musicUrlProvider()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus(PcStrings.desktop("Copied parcel music URL to clipboard."))
            }
        }

        openMediaButton.addActionListener {
            val url = mediaUrlProvider()
            val validated = StreamUrlValidator.validate(url)
            if (validated.isSuccess) {
                onOpenMediaUrl(validated.getOrThrow())
                onStatus(PcStrings.desktop("Opening parcel media URL in browser…"))
            } else {
                onStatus(
                    PcStrings.desktopFmt(
                        "Blocked parcel media URL: {0}",
                        validated.exceptionOrNull()?.message ?: "invalid URL",
                    ),
                )
            }
        }

        copyMediaUrlButton.addActionListener {
            val url = mediaUrlProvider()
            if (url.isNotEmpty()) {
                onCopyText(url)
                onStatus(PcStrings.desktop("Copied parcel media URL to clipboard."))
            }
        }
    }

    fun refresh() {
        val snap = musicSnapshotProvider()
        val musicUrl = musicUrlProvider()
        val validMusic = StreamUrlValidator.isValid(musicUrl)
        val active = snap.state.isActive
        musicPlayStopButton.text = if (active) PcStrings.desktop("Stop Music") else PcStrings.desktop("Play Music")
        musicPlayStopButton.isEnabled = active || validMusic
        musicPlayStopButton.toolTipText = when {
            active -> PcStrings.desktop("Stop parcel music stream")
            validMusic -> PcStrings.desktopFmt("Play parcel music stream: {0}", musicUrl)
            musicUrl.isBlank() -> PcStrings.desktop("This parcel has no music stream URL")
            else -> PcStrings.desktop("Blocked non-HTTP(S) music URL")
        }
        copyMusicUrlButton.isEnabled = musicUrl.isNotEmpty()

        val mediaUrl = mediaUrlProvider()
        val validMedia = StreamUrlValidator.isValid(mediaUrl)
        openMediaButton.isEnabled = validMedia
        openMediaButton.toolTipText = when {
            validMedia -> PcStrings.desktop("Open parcel media URL in your system browser")
            mediaUrl.isBlank() -> PcStrings.desktop("This parcel has no media URL")
            else -> PcStrings.desktop("Blocked non-HTTP(S) media URL")
        }
        copyMediaUrlButton.isEnabled = mediaUrl.isNotEmpty()

        streamStatusLabel.text = PcParcelPanel.formatStreamStatus(snap)
        streamStatusLabel.toolTipText =
            snap.displayTitle.takeIf { it.isNotBlank() } ?: snap.errorMessage.takeIf { it.isNotBlank() }
    }
}
