package app.linkpoint.pc

import app.linkpoint.core.voice.TrustRank
import app.linkpoint.core.voice.VoiceModeration
import app.linkpoint.core.voice.VoiceProcessingSettings
import java.io.File

/**
 * Bridge-app U-62 piece (mirror cycle 18): the Conversations-floater
 * moderation menu's pure model, the voice-processing settings store,
 * and the status lines the menu and the self-mute event report.
 *
 * The WinUI 3 shell's menu is specified in
 * hidden_files/voice-moderation-menu-spec.md (Session 172); this file
 * is the bridge-app parity piece the spec's §12 names: a right-click
 * menu on [VoicePanel]'s participants list. The bridge has no
 * CHAT · 2010 LOCAL-mode participant list — its only voice-participant
 * list is the Voice tab's — so the menu lands there, and the WinUI
 * shell follows the spec's CHAT · 2010 host when the voice milestone
 * ships. The decisions are the spec's, carried verbatim:
 *
 * - D-VMM-3 — the submenu is HIDDEN when the local user is not a
 *   moderator right now, never disabled. [buildModerationMenuItems]
 *   returns an empty list for a non-moderator, and the panel shows no
 *   menu at all.
 * - D-VMM-4 — no toggle: all four verbs are always offered when the
 *   menu is shown. The row's "muted" tag cannot pick a toggle label
 *   (`VoiceParticipant.muted` conflates moderator mute with the
 *   personal-mute echo, K3) and sticky mute-all has no readback
 *   (O-B8.12-3).
 * - D-VMM-5 — moderator actions ONLY in the submenu. Personal mute
 *   stays the row's own control (`peerMuteBox`, "Mute for me only").
 * - D-VMM-6 — enablement is evaluated fresh at every menu open from
 *   `moderationContext()` + [VoiceModeration.isNearbyChatModerator];
 *   the panel rebuilds the menu on each right-click and never probes
 *   a verb (a verb returning false cannot distinguish "not a
 *   moderator" from "cap not granted").
 * - D-VMM-7 — every action reports a status line, never silently
 *   ([moderationStatusLine]).
 * - D-VMM-8 — same-region only: the menu takes the row's id, and
 *   rows exist only for current-region voice participants.
 *
 * Trust rank ([TrustRank]) is a display badge in the menu header
 * only — never moderation power, never a gate. The bridge fetches no
 * profile for an arbitrary participant, so ageDays is null (the
 * spec's §7 null rule: VISITOR base, never guessed); friend /
 * shared-group / locally-muted inputs come from the session inside
 * `trustRankFor`.
 *
 * No new C-ABI names: the menu consumes the B8.12 four actions + one
 * event the core already carries. No engine APM is built here — the
 * settings below hand values to the engine (U-32's half).
 */

/** One row of the moderation menu, in display order. */
data class ModerationMenuItem(val kind: ModerationMenuKind, val label: String)

/** The menu's rows: a display-only header, then the four verbs. */
enum class ModerationMenuKind {
    HEADER,
    MUTE_ONE,
    UNMUTE_ONE,
    MUTE_ALL,
    UNMUTE_ALL,
}

/**
 * The moderation menu's rows for one participant row, or an empty list
 * when the local user is not a moderator right now (D-VMM-3 — the
 * panel then shows no menu at all). Exactly the header + four verbs,
 * never a personal-mute item, never a gain item, never a settings
 * item (spec T9). Pure; covered by --selftest.
 */
fun buildModerationMenuItems(
    displayName: String,
    rank: TrustRank,
    isModerator: Boolean,
): List<ModerationMenuItem> {
    if (!isModerator) return emptyList()
    return listOf(
        ModerationMenuItem(ModerationMenuKind.HEADER, "$displayName — ${rank.label}"),
        ModerationMenuItem(ModerationMenuKind.MUTE_ONE, "Mute voice"),
        ModerationMenuItem(ModerationMenuKind.UNMUTE_ONE, "Unmute voice"),
        ModerationMenuItem(ModerationMenuKind.MUTE_ALL, "Mute all voices"),
        ModerationMenuItem(ModerationMenuKind.UNMUTE_ALL, "Unmute all voices"),
    )
}

/**
 * The status line for one invoked moderation verb (spec §5.3,
 * D-VMM-7). Success is the verb's own line. Failure cannot be told
 * apart by the verb's Boolean alone — the caller passes whether the
 * region granted `SpatialVoiceModerationRequest`: no cap means the
 * region offers no moderation at all (the honest OpenSim case);
 * a granted cap with a false verb means the POST itself failed.
 * Pure; covered by --selftest.
 */
fun moderationStatusLine(
    kind: ModerationMenuKind,
    displayName: String,
    ok: Boolean,
    capGranted: Boolean,
): String {
    if (ok) return when (kind) {
        ModerationMenuKind.MUTE_ONE -> "Muted $displayName's voice."
        ModerationMenuKind.UNMUTE_ONE -> "Unmuted $displayName's voice."
        ModerationMenuKind.MUTE_ALL -> "Muted all voices on this parcel."
        ModerationMenuKind.UNMUTE_ALL -> "Unmuted all voices on this parcel."
        ModerationMenuKind.HEADER -> ""
    }
    return if (capGranted) "Voice moderation request failed."
    else "Voice moderation is not available in this region."
}

/** The noise-suppression level's name (viewer scale: None 0 … VeryHigh 4). Pure; covered by --selftest. */
fun noiseSuppressionLabel(level: Int): String = when (level.coerceIn(
    VoiceProcessingSettings.NS_NONE, VoiceProcessingSettings.NS_VERY_HIGH,
)) {
    VoiceProcessingSettings.NS_NONE -> "None (0)"
    VoiceProcessingSettings.NS_LOW -> "Low (1)"
    VoiceProcessingSettings.NS_MODERATE -> "Moderate (2)"
    VoiceProcessingSettings.NS_HIGH -> "High (3)"
    else -> "VeryHigh (4)"
}

/**
 * The settings the voice-processing controls describe, with the noise
 * level clamped into 0..4 (a slider cannot produce anything else, but
 * the clamp keeps the constructor honest). Pure; covered by --selftest.
 */
fun voiceProcessingFromUi(
    echoCancellation: Boolean,
    automaticGainControl: Boolean,
    noiseSuppressionLevel: Int,
): VoiceProcessingSettings = VoiceProcessingSettings(
    echoCancellation = echoCancellation,
    automaticGainControl = automaticGainControl,
    noiseSuppressionLevel = noiseSuppressionLevel.coerceIn(
        VoiceProcessingSettings.NS_NONE, VoiceProcessingSettings.NS_VERY_HIGH,
    ),
)

/**
 * The status line for the self-mute event
 * (`VoiceEvent.SelfModeratorMuted`, spec §6). A moderator muted the
 * local user: the core already cut the microphone, and the panel shows
 * the mic control as muted. The unmute half never re-enables the
 * microphone — the user presses push-to-talk (or unmutes) again,
 * exactly as the viewer behaves. Pure; covered by --selftest.
 */
fun selfModeratorMutedLine(muted: Boolean): String = if (muted) {
    "A moderator muted your voice. Your microphone is muted — press push-to-talk (or unmute your microphone) to speak again."
} else {
    "A moderator unmuted your voice. Your microphone stays muted until you unmute it."
}

/**
 * The shell's per-account voice-processing settings file, next to the
 * app (the same home AppConfig, MacroStore and CameraPresetStore use).
 * The file carries the core's `# linkpoint-voice-processing-settings
 * v1` format verbatim — the core owns the format, the shell owns the
 * path. The core's parse is tolerant (bad values fail safe to the
 * viewer defaults: echo on, AGC on, noise suppression VeryHigh 4),
 * so a corrupt file can never silently disable processing.
 */
object VoiceProcessingStore {
    const val SETTINGS_FILE_NAME = "linkpoint-voice-processing-settings.txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(dir: File = appDir()): File = File(dir, SETTINGS_FILE_NAME)

    /** Missing or unreadable settings fail safe to the core defaults (echo on, AGC on, noise suppression VeryHigh). */
    fun loadSettings(dir: File = appDir()): VoiceProcessingSettings {
        val text = runCatching { settingsFile(dir).readText() }.getOrNull()
            ?: return VoiceProcessingSettings.DEFAULT
        return VoiceProcessingSettings.parse(text)
    }

    fun saveSettings(settings: VoiceProcessingSettings, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(dir), settings.serialize()) }
    }
}
