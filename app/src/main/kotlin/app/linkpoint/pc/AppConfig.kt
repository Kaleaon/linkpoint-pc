package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.scene.AnimeshSettings
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/**
 * Local settings for the bridge app, kept in a plain properties file next to the
 * app (the launcher runs from the app folder). Holds the last grid, the last
 * user name, and this install's random device id. The account password is NEVER
 * stored here or anywhere else; it exists only in memory while a login is
 * running. MFA bypass tokens are stored separately in [PcMfaTokenStore],
 * scoped per `(gridKey, loginUrl, username)` and protected at rest.
 */
/**
 * One saved login profile (O3 login screen spec §6): avatar name +
 * grid + start location. NEVER a password — the schema has no
 * credential field by construction (the M1 spec §6 rule).
 * Mirror cycle 341 (SavedAccountProfiles, a60b1d1c): `lastLoginMs`
 * is the epoch ms of the profile's last successful login (0 =
 * never / pre-341 profile); the stored list loads most-recent-first
 * (Android's SavedAccountCodec.decode sorts by lastLoginMs desc),
 * so the dropdown lists the most recently used account first.
 */
data class PcLoginProfile(
    val name: String,
    val gridKey: String,
    val customUrl: String = "",
    val start: String = "last",
    val lastLoginMs: Long = 0L,
) {
    /** The dropdown label: `avatarName (gridKey)` (O3 spec §3). */
    val label: String get() = "$name ($gridKey)"

    companion object {
        /** Grid keys a profile may name (O3 spec §6); anything else
         *  loads as Agni (fail-open, V-O3-5). */
        val KNOWN_GRID_KEYS = setOf("agni", "aditi", "osgrid", "kitely", "custom", "local")

        fun sanitized(name: String, gridKey: String, customUrl: String, start: String): PcLoginProfile =
            PcLoginProfile(
                name = name.trim(),
                gridKey = gridKey.takeIf { it in KNOWN_GRID_KEYS } ?: "agni",
                customUrl = customUrl.trim(),
                start = runCatching { LoginClient.normalizeStart(start) }.getOrDefault("last"),
            )
    }
}

data class AppConfig(
    val gridKey: String = "agni",
    val customUrl: String = "",
    val username: String = "",
    // Start location (mirror cycle 74 — the cycle-1 defect, fixed):
    // the login form's start-location choice, as the `start` string a
    // LoginRequest carries: "last" (default), "home", or
    // "uri:Region&x&y&z". The bridge previously had no start-location
    // control at all and always sent the "last" default. An invalid
    // stored value falls back to "last" on load, never throws.
    val startLocation: String = "last",
    val deviceId: String = Uuid.random().toString(),
    val soundEnabled: Boolean = true,
    val soundVolume: Int = 80,
    // In-app alert engine toggles (default ON for social alert parity).
    val alertImEnabled: Boolean = true,
    val alertGroupEnabled: Boolean = true,
    val alertOfferEnabled: Boolean = true,
    val alertFriendOnlineEnabled: Boolean = true,
    val alertToastsEnabled: Boolean = true,
    val alertSoundsEnabled: Boolean = true,
    val alertTaskbarFlashEnabled: Boolean = true,
    val autoReplaceEnabled: Boolean = true,
    val translationEnabled: Boolean = false,
    val translationEndpointUrl: String = "",
    val translationTargetLanguage: String = "en",
    val translationAutoLocal: Boolean = false,
    val musicVolume: Int = AudioMixerState.DEFAULT_CHANNEL_VOLUME,
    val musicMuted: Boolean = false,
    val mediaVolume: Int = AudioMixerState.DEFAULT_CHANNEL_VOLUME,
    val mediaMuted: Boolean = false,
    val voiceVolume: Int = AudioMixerState.DEFAULT_VOICE_VOLUME,
    val voiceMuted: Boolean = false,
    val soundsVolume: Int = AudioMixerState.DEFAULT_CHANNEL_VOLUME,
    val soundsMuted: Boolean = false,
    val ambientVolume: Int = AudioMixerState.DEFAULT_CHANNEL_VOLUME,
    val ambientMuted: Boolean = false,
    val uiVolume: Int = AudioMixerState.DEFAULT_CHANNEL_VOLUME,
    val uiMuted: Boolean = false,
    // Chat logs (mirror cycle 340): Android's `chat_logs_enabled`
    // pref (Prefs.kt, default true) — persist incoming/outgoing local
    // chat, IMs, and group messages to the per-account transcript
    // file (PcChatLogStore). Off still advances the host's watermark,
    // so re-enabling never backfills.
    val chatLogsEnabled: Boolean = true,
    // Presence messages (mirror cycle 343): Android's Prefs
    // `presence_away_message` / `presence_busy_message` (take(500))
    // / `presence_busy_auto_decline_tp` (default true) — GLOBAL
    // prefs on Android, not per-account, so global fields here too.
    // The status itself is session-local and never persisted (it
    // always starts ONLINE on login, as on Android).
    val presenceAwayMessage: String = PcPresenceConfig.DEFAULT_AWAY_MESSAGE,
    val presenceBusyMessage: String = PcPresenceConfig.DEFAULT_BUSY_MESSAGE,
    val presenceBusyAutoDeclineTp: Boolean = true,
    // Session exit guard: prompt before closing the window or logging
    // out while connected so accidental clicks do not drop a live session.
    // Defaults to true when absent from older config files.
    val confirmSessionExit: Boolean = true,
    val inputDevice: String = "",
    val outputDevice: String = "",
    // Animesh (U-58): the official viewer's AnimatedObjects* settings.
    // The core owns the shape and the defaults; this file is the shell's
    // per-account store for them (the D57.9 pattern). Defaults are the
    // viewer defaults: left-click off, max offset 3.0 m, max size 64.0 m.
    val animeshAllowLeftClick: Boolean = false,
    val animeshMaxLegalOffset: Float = 3.0f,
    val animeshMaxLegalSize: Float = 64.0f,
    val animeshDebug: Boolean = false,
    // Text-only client mode (U-60): run the session window as a text
    // client (no 3D view). Default OFF; applies at the next login.
    // The no-asset-fetch gate lives in the TextModeStore file, not
    // here (text-mode-ui-spec.md §3/§17) — this flag is only the
    // window shape.
    val textMode: Boolean = false,
    // Mesh LOD (design §6, mirror cycle 14): RenderVolumeLODFactor +
    // draw distance + the debug-overlay toggle, persisted in the shell
    // settings store (lod-ui-spec.md §7). The avatar LOD factor is NOT
    // persisted here (§3.2/§7) — persisting a value for a control that
    // cannot take effect would be a stale pref waiting to surprise a
    // user later. Pref scope (per-machine vs per-account) is UNDECIDED
    // (O-LOD-UI-4); this file follows the animesh pattern and does not
    // decide it.
    val renderVolumeLodFactor: Float = 1.0f,
    val drawDistance: Int = 192,
    val showLodDebug: Boolean = false,
    // GPU geometry VBO pool budget in MiB (default 96 MiB, aligned with
    // WinUI UploadedCpuEvictionPolicy::kDefaultMaxGeometryPoolBytes).
    val geometryBudgetMb: Int = GEOMETRY_BUDGET_MB_DEFAULT,
    // Compact render-stats HUD (mirror cycle 416, Android b3e3f113):
    // trunk Prefs `show_render_stats`, default false; persisted under
    // that exact key. See PcRenderStatsHud.kt for the contract.
    val showRenderStats: Boolean = PC_SHOW_RENDER_STATS_DEFAULT,
    // Shadow detail (design §6, E-3 spot shadows, mirror cycle 25):
    // the viewer's RenderShadowDetail — 0 None, 1 Sun/Moon, 2
    // Sun/Moon + Projectors. Default 2 (viewer default); spot shadows
    // run iff >= 2. Level 1 is currently a no-op (sun shadows are a
    // later gap). Persisted in the shell settings store; applied to
    // the live renderer on Apply and at login. Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this
    // file follows the animesh pattern and does not decide it.
    val shadowDetail: Int = SHADOW_DETAIL_DEFAULT,
    // HUD attachments (HUD contract §7): the viewer's
    // "Show HUD Attachments" master switch. Default ON (viewer
    // default). When OFF the 3D view runs no HUD overlay pass and no
    // HUD hit-testing — taps pass to the world untouched. Persisted in
    // the shell settings store; applied to the live renderer on toggle
    // and at login. This file follows the animesh pattern and does not
    // decide pref scope.
    val showHudAttachments: Boolean = true,
    // Glow / bloom (design §6, E-5 glow/bloom, mirror cycle 45): the
    // viewer's RenderGlow — the Filament built-in bloom gate (the
    // post-processing gate + LINEAR tone mapping ride with it, see
    // Glow.kt). Default ON (viewer default). Persisted in the shell
    // settings store; applied to the live renderer on toggle and at
    // login. Pref scope (per-machine vs per-account) is UNDECIDED
    // (O-LOD-UI-4); this file follows the animesh pattern and does not
    // decide it. The other eleven RenderGlow* values are NOT persisted
    // — they are the viewer defaults, carried in GlowSettings.
    val glowOn: Boolean = GLOW_DEFAULT,
    // Game controller (design §14 U-55, mirror cycle 56): the XInput
    // gamepad adapter's settings, persisted in the shell settings store
    // (the animesh pattern). Sensitivity is the bridge's pre-feed scale
    // (0.5..2.0, default 1.0); dead zones are the core's per-axis values
    // as one comma list in canonical-axis order (default 2048 on all
    // six); the invert mask carries one bit per canonical axis;
    // sendToServer is the engine's "Send GameControlData to Server"
    // preference (default true); mode is the shell-set start mode;
    // the rumble toggles are per action. Pref scope (per-machine vs
    // per-account) is UNDECIDED (O-LOD-UI-4); this file follows the
    // animesh pattern and does not decide it.
    val gameControlOn: Boolean = true,
    val gameControlSensitivity: Float = 1.0f,
    val gameControlDeadZones: String = "2048,2048,2048,2048,2048,2048",
    val gameControlInvertMask: Int = 0,
    val gameControlSendToServer: Boolean = true,
    val gameControlMode: String = "AVATAR",
    val gameControlRumbleTeleport: Boolean = true,
    val gameControlRumbleIm: Boolean = true,
    val gameControlRumbleCollision: Boolean = true,
    // Gamepad mapping (design §14 U-55, mirror cycle 126 — the
    // cycle-123 visual mapper's follow-up): the `v=2` text of the
    // active [PcGamepadMappingConfig] (canonical GameControlButton
    // names + LEFT_TRIGGER / RIGHT_TRIGGER, never Android key
    // codes — see GamepadMapping.kt). Empty string reads as
    // PcGamepadMappingConfig.DEFAULT (the SL_STANDARD preset).
    // Stored per account like the other gamepad settings above;
    // the mirror-78 `g.` table is NOT reused for this (that table
    // carries Android KeyEvent codes verbatim for file-format
    // parity and is stored, never actuated). Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this
    // file follows the animesh pattern and does not decide it.
    val gamepadMapping: String = "",
    // Bug reporting (mirror cycle 64, Joe's order Dec 1, 2026):
    // "Send bug reports to Tinker automatically" — default ON (Joe's
    // order). OFF still captures + queues reports on-device; it only
    // stops the automatic send (a MANUAL "Send bug report now" still
    // sends). bugReportEndpoint overrides the core default
    // (https://linkpoint-reports.vercel.app/report) when non-blank —
    // the endpoint is a bare URL, never a secret. Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this
    // file follows the animesh pattern and does not decide it.
    val bugReportsOn: Boolean = true,
    val bugReportEndpoint: String = "",
    // Post-crash popup state (PR #20, mirror cycle 84): the crash
    // ids the user has acknowledged ("Not now" / any close path) and
    // the ids already sent to GitHub. Side-state only — the base
    // schema v1 has no reviewed/status fields (cycle-73 precedent),
    // so the popup reads these sets instead of the report JSON.
    // Persisted comma-separated, newest 50 kept on save; dismissal is
    // popup state only — it never deletes the report file and never
    // stops the collector flush for that report (trap T84-3).
    val bugPromptAcknowledgedIds: Set<String> = emptySet(),
    val bugGitHubSentIds: Set<String> = emptySet(),
    // Object-media auto-play (design §6, Phase 5 playback, mirror
    // cycle 67): the viewer's ParcelMediaAutoPlayEnable (S32, default
    // 1 — 0 no autoplay, 1 autoplay, 2 ask; the bridge reads it as a
    // boolean, on for 1 and 2) and MediaTentativeAutoPlay (Boolean,
    // default 1). Playback starts only when the entry's auto_play AND
    // both of these are on (MediaPlayback.isAutoPlayable). Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this
    // file follows the animesh pattern and does not decide it.
    val mediaAutoPlayEnable: Boolean = true,
    val mediaTentativeAutoPlay: Boolean = true,
    // Parcel audio & Shared Media (MOAP) preferences (libvlc + WebView2 sheet).
    val parcelMusicEnabled: Boolean = true,
    val parcelMusicVolume: Int = 80,
    val parcelMediaEnabled: Boolean = true,
    val parcelMediaVolume: Int = 80,
    val customMusicUrl: String = "",
    val sharedMediaEnabled: Boolean = true,
    val allowPortableHostMediaFallback: Boolean = false,
    // Appearance (design §7, Android parity): the Ktheme colour pack +
    // layout pack keys, persisted under the same property names
    // Android's Prefs uses ("palette" / "layout"). Defaults match
    // Android's: palette "ink", layout "polished". Geometry ⊥ colour —
    // either changes independently of the other (Theme.kt).
    val paletteKey: String = "ink",
    val layoutKey: String = "polished",
    // Custom Theme Studio (schema v1 JSON + active flag, Android Prefs parity):
    // persisted fail-open so corrupt or oversized JSON never blocks startup.
    val customThemeJson: String = "",
    val customThemeActive: Boolean = false,
    // CRT scanline & phosphor vignette overlay (Android Prefs
    // "crt_effects_enabled", default true — mirror cycle 353, R5):
    // the host boolean behind the Pip-Boy overlay gate. Closes
    // gap G350-4 (no AppConfig key until this leg).
    val crtEffectsEnabled: Boolean = true,
    // Refractive glass & specular blur (Android Prefs
    // "glass_effects_enabled", default true — mirror cycle 370):
    // the host boolean behind the glass treatment gate
    // (PcTheme.glassEffectsActive). AGSL shaders are Android-only;
    // on Windows the toggle gates the WinUI translucent-chrome
    // treatment and never fakes an AGSL shader. An explicitly
    // stored "false" is honoured forever; only a missing key
    // defaults to glass on.
    val glassEffectsEnabled: Boolean = true,
    // Docked layout (desktop overhaul O2, scope §4 item 2): the
    // session window's docked (docked-panels) shape vs the tabbed
    // shape. Default ON since the 2026-12-04 modernization programme
    // (Joe's order: "fix and modernize all of linkpoint-pc") — the
    // world-first docked window is the default experience, and the
    // tabbed window stays reachable by unchecking the Settings toggle
    // (an explicitly stored "false" is honoured forever; only a
    // missing key defaults to docked). Read once, at session-window
    // build time; toggling takes effect at the next login, never
    // mid-session (O2 D-O2-1/D-O2-2). The Settings tab owns the only
    // in-app checkbox for it; there is no command-line override.
    val dockedLayoutEnabled: Boolean = true,
    // Saved login profiles (O3 login screen spec §6): additive over
    // the single-value last-used username/grid/start above — selecting
    // a profile fills the login form, it never replaces the last-used
    // values until a login actually happens. No password is ever
    // stored with a profile (see PcLoginProfile). Mirror cycle 341
    // (SavedAccountProfiles, a60b1d1c): every successful login
    // auto-upserts its account with lastLoginMs = now (Main
    // .onLoggedIn), and the list loads most-recent-first.
    val loginProfiles: List<PcLoginProfile> = emptyList(),
    // Streaming cache (mirror cycle 75, C3): the disk cache's total limit
    // + per-bucket enables. `cacheTotalLimitMb` clamps 256..102400 on load
    // (Android's `coerceIn`); `cacheLocationExternal` is stored and
    // IGNORED on Windows — the bridge has no external dir (spec §4.4,
    // O-C75-4), it is never a second root. `cacheBucketEnabled` persists
    // as `cache_bucket_<dirName>` booleans (default true). Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this file
    // follows the animesh pattern and does not decide it.
    val cacheTotalLimitMb: Int = PcAssetCacheManager.DEFAULT_TOTAL_LIMIT_MB,
    val cacheLocationExternal: Boolean = false,
    val cacheBucketEnabled: Map<String, Boolean> =
        PcCacheBucket.entries.associate { it.dirName to true },
    // Self-update (mirror cycle 76, C4): the automatic check's throttle
    // + skip-tag. `updateLastCheckMs` is the epoch ms of the last
    // automatic check (0 = never); `updateSkippedTag` is the release
    // tag the user asked to skip ("" = none). A newer tag is never
    // hidden by a skip. Pref scope (per-machine vs per-account) is
    // UNDECIDED (O-LOD-UI-4); this file follows the animesh pattern
    // and does not decide it.
    val updateLastCheckMs: Long = 0,
    val updateSkippedTag: String = "",
    // O6 (pass 2): the pending-update attempt counter — which version
    // is mid-verification and how many launches it has had without
    // writing its first-run marker. Stamped early in main() (before
    // any window), read at login show by the rollback evaluation.
    val updatePendingVersion: String = "",
    val updateAttempts: Int = 0,
    // TPV compliance (mirror cycle 110 — Android 41e8d244): the grid
    // keys whose Terms of Service the user has actually been shown on
    // the login screen and explicitly accepted. Login may proceed for a
    // grid only while its key is in this set (the gate lives in
    // LoginWindow.startLogin); the set is the bridge's per-grid
    // persisted acceptance, the same semantics as Android's
    // `tos_accepted_<gridKey>` Prefs keys. A blank key is never stored.
    // The wire assertion itself still comes from base (buildParams
    // hardcodes agree_to_tos = true) — the gate guarantees it is only
    // ever sent after genuine acceptance. Pref scope (per-machine vs
    // per-account) is UNDECIDED (O-LOD-UI-4); this file follows the
    // animesh pattern and does not decide it.
    val tosAcceptedGrids: Set<String> = emptySet(),
    // Render settings (design §6, mirror cycle 116 — Android 6bb511b5):
    // the trunk's `Prefs` render keys, same property names as Android's
    // (`max_drawn_objects`, `dynamic_resolution_enabled`,
    // `battery_saver_enabled`, `vsync_mode`,
    // `predictive_texture_preloading`, `saved_graphics_presets_v1`,
    // `haptic_feedback_enabled`). Defaults are the trunk's
    // (WorldRenderOptimization — the corrected constants, NOT the
    // brief's wrong 64–256/160, 300–2000/1200, 0.5–2.0/1.0): max
    // objects 1000 (300–2500), dyn-res on, battery saver off, vsync
    // adaptive, predictive preloading on, haptics on.
    //
    // D116-1 — draw distance + LOD factor are NOT new fields here: the
    // bridge already persists them as `drawDistance` (Int, default 192,
    // LodUi range 16–512) and `renderVolumeLodFactor` (Float, default
    // 1.0, LodUi range 0.01–4.00). The trunk's defaults (128 m / 1.25x,
    // == MID preset) differ from the bridge's pre-existing stored
    // defaults, and silently changing a returning user's stored values
    // would be a behaviour change disguised as parity — so the existing
    // fields and defaults stay, and [toRenderSnapshot] clamps them
    // into the trunk's ranges (32–512 m / 0.5–4.0x) when building the
    // snapshot. A fresh bridge install therefore reads as "Custom
    // (~Mid)" via nearestPresetLevel (192 m is not a preset step) —
    // honest, not a preset claim. The new keys below take the trunk
    // defaults verbatim.
    //
    // D116-13 — four snapshot fields have NO bridge pref yet and are
    // fixed in [toRenderSnapshot]: shadowResolutionScale 1.0,
    // dynamicSkyIbl true (the cycle-31 dynamic-sky SH splice is always
    // on; no toggle exists), gpuSkinningEnabled false (the bridge has
    // no GPU-skinned path), vramBudgetMb 256. (Mirror cycle 344:
    // maxAvatarComplexity is modelled now — AppConfig
    // `max_avatar_complexity`, Android's key — so it leaves this
    // fixed list.) Preset apply writes the seven modelled fields
    // only; the codec still round-trips all eleven fields, so a
    // preset saved here preserves them.
    val maxDrawnObjects: Int = PcRenderOptimization.DEFAULT_DRAWN_OBJECTS,
    val dynamicResolutionEnabled: Boolean = true,
    val batterySaverEnabled: Boolean = false,
    // Disable camera constraints (Android PR #1718 parity): unlock orbit
    // distance, pitch, target bounds, and simulator collide plane while
    // continuing to enforce active RLVa camera distance limits.
    val disableCameraConstraints: Boolean = false,
    // Max avatar complexity (mirror cycle 344 — Android a60b1d1c
    // QuickPrefsDrawer slider): the ARC cap before JellyDoll
    // fallback (20k..350k, 5k step, default 120_000), persisted
    // under Android's exact key "max_avatar_complexity". The bridge
    // previously fixed this at 120_000 with no pref (D116-13); the
    // snapshot + preset-apply paths now use this field. Pref scope
    // (per-machine vs per-account) is UNDECIDED (O-LOD-UI-4); this
    // file follows the animesh pattern and does not decide it. The
    // cap is stored and feeds preset matching / the snapshot; no
    // live ARC resolver exists in the bridge renderer yet, so it
    // does not change live avatar rendering (see PcQuickPrefs.kt).
    val maxAvatarComplexity: Int = QUICK_MAX_COMPLEXITY_DEFAULT,
    /** Modernization pass 2: DeltaFPS-style adaptive quality — auto-lower the applied preset under sustained low FPS, restore toward the user's ceiling under sustained headroom. Off by default: the user's preset is never changed silently until they opt in. */
    val adaptiveQualityEnabled: Boolean = false,
    val vsyncModeKey: String = PcVSyncMode.DEFAULT.key,
    val predictiveTexturePreloading: Boolean = true,
    val savedGraphicsPresets: List<PcSavedGraphicsPreset> = emptyList(),
    val hapticFeedbackEnabled: Boolean = true,
    // Movement preferences (mirror cycle 338 — Android a60b1d1c):
    // the on-screen World movement pad mode + the joystick's
    // horizontal-axis mapping, persisted under Android's exact
    // property names ("movement_control_style" /
    // "joystick_horizontal_mode"). Defaults match Android's
    // (DPAD / TURN); an unknown stored key reads as the default
    // (the fromKey rule), never a throw. Pref scope (per-machine
    // vs per-account) is UNDECIDED (O-LOD-UI-4); this file follows
    // the animesh pattern and does not decide it. The D-pad half
    // has no on-screen UI in the bridge this cycle (see
    // PcTouchJoystick.kt) — DPAD is the honest default, and the
    // joystick panel shows only while JOYSTICK is stored.
    val movementControlStyleKey: String = PcMovementControlStyle.DPAD.name,
    val joystickHorizontalModeKey: String = PcJoystickHorizontalMode.TURN.name,
    // Client-side Animation Overrider (mirror cycle 339 — D261 as
    // landed on Android in a60b1d1c): the per-account AO profiles,
    // as [PcAoCodec] line-record text (byte-identical to Android's
    // AoCodec — a profile written here decodes on Android and vice
    // versa). One entry per account slug, under Android's exact key
    // stem `ao_profile_<slug>` (Android Prefs: `ao_profile_<safeKey>`
    // in SharedPreferences). A missing entry reads as the default
    // profile (enabled OFF, "Default AO", empty slots); a corrupt
    // entry decodes fail-open to the default profile (the codec
    // never throws). Pref scope follows the animesh pattern.
    val aoProfiles: Map<String, String> = emptyMap(),
    // RLVa (opt-in, default OFF for new and existing installs).
    val rlvaEnabled: Boolean = false,
    // Per-user Windows HKCU protocol registration: tracks whether first-run
    // automatic unclaimed-scheme registration has already run so an explicit
    // user Unregister is respected on subsequent launches.
    val protocolAutoRegisterDone: Boolean = false,
) {
    /**
     * True only after the user has been shown this grid's Terms of
     * Service on the login screen and explicitly accepted it. Blank keys
     * are never accepted.
     */
    fun tosAccepted(gridKey: String): Boolean =
        gridKey.isNotBlank() && gridKey in tosAcceptedGrids

    /** This config with [gridKey]'s acceptance set (or cleared). Blank keys are ignored. */
    fun withTosAccepted(gridKey: String, accepted: Boolean): AppConfig {
        if (gridKey.isBlank()) return this
        return copy(
            tosAcceptedGrids = if (accepted) tosAcceptedGrids + gridKey else tosAcceptedGrids - gridKey,
        )
    }

    /** CRT toggle (mirror cycle 353, R5): the Appearance-panel switch
     * row writes through here (copy + save), mirroring Android
     * ViewerHost.setCrtEffectsEnabled (prefs write + StateFlow update). */
    fun withCrtEffectsEnabled(enabled: Boolean): AppConfig =
        copy(crtEffectsEnabled = enabled)

    fun withRlvaEnabled(enabled: Boolean): AppConfig =
        copy(rlvaEnabled = enabled)

    /** Glass toggle (mirror cycle 370): the Appearance-panel switch
     * row writes through here (copy + save), mirroring Android
     * ViewerHost.setGlassEffectsEnabled (prefs write + StateFlow update). */
    fun withGlassEffectsEnabled(enabled: Boolean): AppConfig =
        copy(glassEffectsEnabled = enabled)

    /** Builds the 7-channel [AudioMixerState] from this config (`soundEnabled`/`soundVolume` map to Master). */
    fun toAudioMixerState(): AudioMixerState = AudioMixerState(
        masterVolume = soundVolume,
        masterMuted = !soundEnabled,
        musicVolume = musicVolume,
        musicMuted = musicMuted,
        mediaVolume = mediaVolume,
        mediaMuted = mediaMuted,
        voiceVolume = voiceVolume,
        voiceMuted = voiceMuted,
        soundsVolume = soundsVolume,
        soundsMuted = soundsMuted,
        ambientVolume = ambientVolume,
        ambientMuted = ambientMuted,
        uiVolume = uiVolume,
        uiMuted = uiMuted,
    ).clamped()

    /** Returns a copy of this config with all 7 channels updated from [mixer]. */
    fun withAudioMixerState(mixer: AudioMixerState): AppConfig {
        val m = mixer.clamped()
        return copy(
            soundEnabled = !m.masterMuted,
            soundVolume = m.masterVolume,
            musicVolume = m.musicVolume,
            musicMuted = m.musicMuted,
            mediaVolume = m.mediaVolume,
            mediaMuted = m.mediaMuted,
            voiceVolume = m.voiceVolume,
            voiceMuted = m.voiceMuted,
            soundsVolume = m.soundsVolume,
            soundsMuted = m.soundsMuted,
            ambientVolume = m.ambientVolume,
            ambientMuted = m.ambientMuted,
            uiVolume = m.uiVolume,
            uiMuted = m.uiMuted,
        )
    }

    /** The core's [AnimeshSettings] for this account's stored values. */
    fun toAnimeshSettings(): AnimeshSettings = AnimeshSettings(
        allowLeftClick = animeshAllowLeftClick,
        maxLegalOffset = animeshMaxLegalOffset,
        maxLegalSize = animeshMaxLegalSize,
        debug = animeshDebug,
    )

    /** The bridge app's [LodUi.LodSettings] for this account's stored LOD values (clamped). */
    fun toLodSettings(): LodUi.LodSettings = LodUi.LodSettings(
        lodFactor = LodUi.clampLodFactor(renderVolumeLodFactor),
        drawDistance = LodUi.clampDrawDistance(drawDistance),
        showLodDebug = showLodDebug,
    )

    /**
     * The bridge app's [PcRenderOptimization.PcRenderSettings] for this
     * account's stored render values (clamped; vsync key normalised —
     * unknown keys fail to ADAPTIVE, trap T116-4).
     */
    fun toRenderSettings(): PcRenderOptimization.PcRenderSettings =
        PcRenderOptimization.PcRenderSettings(
            maxDrawnObjects = PcRenderOptimization.clampMaxObjects(maxDrawnObjects),
            dynamicResolutionEnabled = dynamicResolutionEnabled,
            batterySaverEnabled = batterySaverEnabled,
            vsyncModeKey = PcVSyncMode.byKey(vsyncModeKey).key,
            predictiveTexturePreloading = predictiveTexturePreloading,
            hapticFeedbackEnabled = hapticFeedbackEnabled,
        ).clamped()

    /**
     * The full graphics snapshot for this account's stored values —
     * the trunk's `GraphicsQualitySnapshot` shape, built from the
     * bridge's prefs. Draw distance / LOD factor come from the
     * pre-existing `drawDistance` / `renderVolumeLodFactor` fields,
     * clamped into the trunk's ranges (D116-1); the four unmodelled
     * fields are the fixed values documented on the fields above
     * (D116-13). Used for preset matching (via
     * [PcRenderOptimization.matchingPresetForBridge] — the trunk
     * matcher would never match, because the bridge honestly reports
     * `gpuSkinningEnabled = false`, D116-8) and for the Settings
     * status line.
     */
    fun toRenderSnapshot(): PcGraphicsQualitySnapshot = PcGraphicsQualitySnapshot(
        drawDistanceMeters = PcRenderOptimization.clampDrawDistance(drawDistance.toFloat()),
        maxDrawnObjects = PcRenderOptimization.clampMaxObjects(maxDrawnObjects),
        lodFactor = PcRenderOptimization.clampLodFactor(renderVolumeLodFactor),
        dynamicResolutionEnabled = dynamicResolutionEnabled,
        shadowDetail = clampShadowDetail(shadowDetail),
        shadowResolutionScale = 1.0f,
        glowOn = glowOn,
        dynamicSkyIbl = true,
        gpuSkinningEnabled = false,
        vramBudgetMb = 256,
        maxAvatarComplexity = pcClampMaxComplexity(maxAvatarComplexity),
    )

    /**
     * This config with a graphics preset's snapshot applied — the
     * trunk's `applyGraphicsSnapshot`, complete, no partial-apply trap:
     * all seven modelled fields are written (draw, objects, LOD, dyn-res,
     * shadow detail, glow, max avatar complexity). The four unmodelled snapshot fields are
     * NOT written anywhere — the bridge has no pref for them (D116-13)
     * — so applying a preset never invents a stored value for them.
     * The snapshot is clamped first, exactly like the trunk.
     */
    fun withGraphicsSnapshot(snapshot: PcGraphicsQualitySnapshot): AppConfig {
        val s = snapshot.clamped()
        return copy(
            drawDistance = LodUi.clampDrawDistance(s.drawDistanceMeters.roundToInt()),
            renderVolumeLodFactor = LodUi.clampLodFactor(s.lodFactor),
            maxDrawnObjects = PcRenderOptimization.clampMaxObjects(s.maxDrawnObjects),
            dynamicResolutionEnabled = s.dynamicResolutionEnabled,
            shadowDetail = clampShadowDetail(s.shadowDetail),
            glowOn = s.glowOn,
            maxAvatarComplexity = s.maxAvatarComplexity,
        )
    }

    /** The bridge app's [GameControlSettings] for this account's stored gamepad values (clamped). */
    fun toGameControlSettings(): GameControlSettings = GameControlSettings(
        enabled = gameControlOn,
        sensitivity = gameControlSensitivity.coerceIn(0.5f, 2.0f),
        deadZones = parseGameControlDeadZones(gameControlDeadZones),
        invertMask = gameControlInvertMask,
        sendToServer = gameControlSendToServer,
        mode = gameControlModeFromName(gameControlMode),
        rumbleTeleport = gameControlRumbleTeleport,
        rumbleIm = gameControlRumbleIm,
        rumbleCollision = gameControlRumbleCollision,
    )

    /** The stored gamepad mapping for this account (blank reads as the SL_STANDARD default). */
    fun toGamepadMappingConfig(): PcGamepadMappingConfig =
        PcGamepadMappingConfig.parse(gamepadMapping)

    /** The stored movement control style (unknown keys read as DPAD — the Android fromKey rule). */
    fun toMovementControlStyle(): PcMovementControlStyle =
        PcMovementControlStyle.fromKey(movementControlStyleKey)

    /** The stored joystick horizontal mode (unknown keys read as TURN — the Android fromKey rule). */
    fun toJoystickHorizontalMode(): PcJoystickHorizontalMode =
        PcJoystickHorizontalMode.fromKey(joystickHorizontalModeKey)

    /** The stored client-side AO profile text for [accountKey] ("" = none stored — the codec default applies). */
    fun aoProfileText(accountKey: String): String =
        aoProfiles[aoProfilePropertyKey(accountKey)] ?: ""

    /** This config with [accountKey]'s AO profile text replaced (blank text drops the entry). */
    fun withAoProfile(accountKey: String, text: String): AppConfig {
        val key = aoProfilePropertyKey(accountKey)
        val next = aoProfiles.toMutableMap()
        if (text.isBlank()) next -= key else next[key] = text
        return copy(aoProfiles = next)
    }

    fun toProperties(): Properties {
        val p = Properties()
        p.setProperty("grid", gridKey)
        p.setProperty("customUrl", customUrl)
        p.setProperty("username", username)
        p.setProperty("startLocation", startLocation)
        p.setProperty("deviceId", deviceId)
        p.setProperty("soundEnabled", soundEnabled.toString())
        p.setProperty("soundVolume", soundVolume.toString())
        p.setProperty("alert_im_enabled", alertImEnabled.toString())
        p.setProperty("alert_group_enabled", alertGroupEnabled.toString())
        p.setProperty("alert_offer_enabled", alertOfferEnabled.toString())
        p.setProperty("alert_friend_online_enabled", alertFriendOnlineEnabled.toString())
        p.setProperty("alert_toasts_enabled", alertToastsEnabled.toString())
        p.setProperty("alert_sounds_enabled", alertSoundsEnabled.toString())
        p.setProperty("alert_taskbar_flash_enabled", alertTaskbarFlashEnabled.toString())
        p.setProperty("auto_replace_enabled", autoReplaceEnabled.toString())
        p.setProperty("translation_enabled", translationEnabled.toString())
        p.setProperty("translation_endpoint_url", translationEndpointUrl)
        p.setProperty("translation_target_language", translationTargetLanguage)
        p.setProperty("translation_auto_local", translationAutoLocal.toString())
        p.setProperty("audio.music.volume", musicVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.music.muted", musicMuted.toString())
        p.setProperty("audio.media.volume", mediaVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.media.muted", mediaMuted.toString())
        p.setProperty("audio.voice.volume", voiceVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.voice.muted", voiceMuted.toString())
        p.setProperty("audio.sounds.volume", soundsVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.sounds.muted", soundsMuted.toString())
        p.setProperty("audio.ambient.volume", ambientVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.ambient.muted", ambientMuted.toString())
        p.setProperty("audio.ui.volume", uiVolume.coerceIn(0, 100).toString())
        p.setProperty("audio.ui.muted", uiMuted.toString())
        p.setProperty("chatLogsEnabled", chatLogsEnabled.toString())
        p.setProperty("presence_away_message", presenceAwayMessage)
        p.setProperty("presence_busy_message", presenceBusyMessage)
        p.setProperty("presence_busy_auto_decline_tp", presenceBusyAutoDeclineTp.toString())
        p.setProperty("confirmSessionExit", confirmSessionExit.toString())
        p.setProperty("inputDevice", inputDevice)
        p.setProperty("outputDevice", outputDevice)
        p.setProperty("animeshAllowLeftClick", animeshAllowLeftClick.toString())
        p.setProperty("animeshMaxLegalOffset", animeshMaxLegalOffset.toString())
        p.setProperty("animeshMaxLegalSize", animeshMaxLegalSize.toString())
        p.setProperty("animeshDebug", animeshDebug.toString())
        p.setProperty("textMode", textMode.toString())
        p.setProperty("renderVolumeLodFactor", renderVolumeLodFactor.toString())
        p.setProperty("drawDistance", drawDistance.toString())
        p.setProperty("showLodDebug", showLodDebug.toString())
        p.setProperty("geometryBudgetMb", clampGeometryBudgetMb(geometryBudgetMb).toString())
        p.setProperty(PC_SHOW_RENDER_STATS_PREF_KEY, showRenderStats.toString())
        p.setProperty("shadowDetail", shadowDetail.toString())
        p.setProperty("showHudAttachments", showHudAttachments.toString())
        p.setProperty("glowOn", glowOn.toString())
        p.setProperty("gameControlOn", gameControlOn.toString())
        p.setProperty("gameControlSensitivity", gameControlSensitivity.toString())
        p.setProperty("gameControlDeadZones", gameControlDeadZones)
        p.setProperty("gameControlInvertMask", gameControlInvertMask.toString())
        p.setProperty("gameControlSendToServer", gameControlSendToServer.toString())
        p.setProperty("gameControlMode", gameControlMode)
        p.setProperty("gameControlRumbleTeleport", gameControlRumbleTeleport.toString())
        p.setProperty("gameControlRumbleIm", gameControlRumbleIm.toString())
        p.setProperty("gameControlRumbleCollision", gameControlRumbleCollision.toString())
        p.setProperty("gamepadMapping", gamepadMapping)
        p.setProperty("bugReportsOn", bugReportsOn.toString())
        p.setProperty("bugReportEndpoint", bugReportEndpoint)
        p.setProperty("bugPromptAcknowledgedIds", bugPromptAcknowledgedIds.toList().takeLast(50).joinToString(","))
        p.setProperty("bugGitHubSentIds", bugGitHubSentIds.toList().takeLast(50).joinToString(","))
        p.setProperty("mediaAutoPlayEnable", mediaAutoPlayEnable.toString())
        p.setProperty("mediaTentativeAutoPlay", mediaTentativeAutoPlay.toString())
        p.setProperty("parcelMusicEnabled", parcelMusicEnabled.toString())
        p.setProperty("parcelMusicVolume", parcelMusicVolume.coerceIn(0, 100).toString())
        p.setProperty("parcelMediaEnabled", parcelMediaEnabled.toString())
        p.setProperty("parcelMediaVolume", parcelMediaVolume.coerceIn(0, 100).toString())
        p.setProperty("customMusicUrl", customMusicUrl.trim())
        p.setProperty("sharedMediaEnabled", sharedMediaEnabled.toString())
        p.setProperty("allowPortableHostMediaFallback", allowPortableHostMediaFallback.toString())
        p.setProperty("palette", paletteKey)
        p.setProperty("layout", layoutKey)
        p.setProperty("custom_theme_json", customThemeJson)
        p.setProperty("custom_theme_active", customThemeActive.toString())
        p.setProperty("crt_effects_enabled", crtEffectsEnabled.toString())
        p.setProperty("glass_effects_enabled", glassEffectsEnabled.toString())
        p.setProperty("layout.docked.enabled", dockedLayoutEnabled.toString())
        // Saved login profiles (O3 spec §6): flat indexed keys.
        p.setProperty("layout.login.profiles", loginProfiles.size.toString())
        loginProfiles.forEachIndexed { i, profile ->
            p.setProperty("layout.login.profile.$i.name", profile.name)
            p.setProperty("layout.login.profile.$i.gridKey", profile.gridKey)
            p.setProperty("layout.login.profile.$i.customUrl", profile.customUrl)
            p.setProperty("layout.login.profile.$i.start", profile.start)
            // Mirror cycle 341: last successful login, epoch ms (0 = never / pre-341).
            p.setProperty("layout.login.profile.$i.lastLoginMs", profile.lastLoginMs.toString())
        }
        p.setProperty("cacheTotalLimitMb", cacheTotalLimitMb.toString())
        p.setProperty("cacheLocationExternal", cacheLocationExternal.toString())
        p.setProperty("updateLastCheckMs", updateLastCheckMs.toString())
        p.setProperty("updateSkippedTag", updateSkippedTag)
        p.setProperty("updatePendingVersion", updatePendingVersion)
        p.setProperty("updateAttempts", updateAttempts.toString())
        p.setProperty("tosAcceptedGrids", tosAcceptedGrids.filter { it.isNotBlank() }.joinToString(","))
        p.setProperty("max_drawn_objects", PcRenderOptimization.clampMaxObjects(maxDrawnObjects).toString())
        p.setProperty("dynamic_resolution_enabled", dynamicResolutionEnabled.toString())
        p.setProperty("battery_saver_enabled", batterySaverEnabled.toString())
        p.setProperty("disable_camera_constraints", disableCameraConstraints.toString())
        p.setProperty("max_avatar_complexity", pcClampMaxComplexity(maxAvatarComplexity).toString())
        p.setProperty("adaptive_quality_enabled", adaptiveQualityEnabled.toString())
        p.setProperty("vsync_mode", PcVSyncMode.byKey(vsyncModeKey).key)
        p.setProperty("predictive_texture_preloading", predictiveTexturePreloading.toString())
        p.setProperty("saved_graphics_presets_v1", PcSavedGraphicsPresetCodec.encode(savedGraphicsPresets))
        p.setProperty("haptic_feedback_enabled", hapticFeedbackEnabled.toString())
        p.setProperty("movement_control_style", PcMovementControlStyle.fromKey(movementControlStyleKey).name)
        p.setProperty("joystick_horizontal_mode", PcJoystickHorizontalMode.fromKey(joystickHorizontalModeKey).name)
        p.setProperty("rlva_enabled", rlvaEnabled.toString())
        // Client-side AO (mirror cycle 339): one `ao_profile_<slug>`
        // property per account, holding the PcAoCodec line-record
        // text (Android's `ao_profile_<safeKey>` key stem).
        for ((key, text) in aoProfiles) {
            if (text.isNotBlank()) p.setProperty(key, text)
        }
        for (bucket in PcCacheBucket.entries) {
            p.setProperty(
                "cache_bucket_${bucket.dirName}",
                (cacheBucketEnabled[bucket.dirName] ?: true).toString(),
            )
        }
        p.setProperty("protocol_auto_register_done", protocolAutoRegisterDone.toString())
        return p
    }

    /** GPU geometry VBO pool budget in bytes, clamped to the supported MiB range. */
    fun geometryBudgetBytes(): Long = clampGeometryBudgetMb(geometryBudgetMb).toLong() * 1024L * 1024L

    /**
     * Returns the parsed active [PcCustomTheme] if [customThemeActive] is true and
     * [customThemeJson] is valid, or null otherwise (fail-open).
     */
    fun activeCustomTheme(): PcCustomTheme? =
        if (customThemeActive) PcCustomThemeCodec.parsePersistedOrNull(customThemeJson) else null

    companion object {
        const val GEOMETRY_BUDGET_MB_DEFAULT: Int = 96
        const val GEOMETRY_BUDGET_MB_MIN: Int = 16
        const val GEOMETRY_BUDGET_MB_MAX: Int = 2048

        fun clampGeometryBudgetMb(mb: Int): Int = mb.coerceIn(GEOMETRY_BUDGET_MB_MIN, GEOMETRY_BUDGET_MB_MAX)

        val FILE: File
            get() = AppDataPaths.file("linkpoint-pc.properties")

        /**
         * The properties key holding [accountKey]'s client-side AO
         * profile text (mirror cycle 339 — Android's
         * `ao_profile_<safeKey>` stem). The slug is reduced to
         * properties-safe characters so a hand-edited account name
         * can never smuggle a newline or `=` into the file.
         */
        fun aoProfilePropertyKey(accountKey: String): String =
            "ao_profile_" + accountKey.map { c ->
                if (c.isLetterOrDigit() || c == '_' || c == '-' || c == '.') c else '_'
            }.joinToString("").ifBlank { "default" }

        fun fromProperties(p: Properties): AppConfig {
            val rawCustomThemeJson = p.getProperty("custom_theme_json", "") ?: ""
            val parsedCustomTheme = PcCustomThemeCodec.parsePersistedOrNull(rawCustomThemeJson)
            val safeCustomThemeJson = if (parsedCustomTheme != null) rawCustomThemeJson else ""
            val safeCustomThemeActive =
                parsedCustomTheme != null && p.getProperty("custom_theme_active", "false") == "true"
            return AppConfig(
            gridKey = p.getProperty("grid", "agni"),
            customUrl = p.getProperty("customUrl", ""),
            username = p.getProperty("username", ""),
            startLocation = runCatching {
                LoginClient.normalizeStart(p.getProperty("startLocation", "last"))
            }.getOrDefault("last"),
            deviceId = p.getProperty("deviceId")?.takeIf { it.isNotBlank() } ?: Uuid.random().toString(),
            // Legacy plaintext `mfaHash` properties are intentionally ignored
            // here and omitted by toProperties() so they are scrubbed on the
            // next save; MFA bypass tokens live in PcMfaTokenStore instead.
            soundEnabled = p.getProperty("soundEnabled", "true") != "false",
            soundVolume = p.getProperty("soundVolume", "80")?.toIntOrNull()?.coerceIn(0, 100) ?: 80,
            alertImEnabled = p.getProperty("alert_im_enabled", "true") != "false",
            alertGroupEnabled = p.getProperty("alert_group_enabled", "true") != "false",
            alertOfferEnabled = p.getProperty("alert_offer_enabled", "true") != "false",
            alertFriendOnlineEnabled = p.getProperty("alert_friend_online_enabled", "true") != "false",
            alertToastsEnabled = p.getProperty("alert_toasts_enabled", "true") != "false",
            alertSoundsEnabled = p.getProperty("alert_sounds_enabled", "true") != "false",
            alertTaskbarFlashEnabled = p.getProperty("alert_taskbar_flash_enabled", "true") != "false",
            autoReplaceEnabled = p.getProperty("auto_replace_enabled", "true") != "false",
            translationEnabled = p.getProperty("translation_enabled", "false") == "true",
            translationEndpointUrl = p.getProperty("translation_endpoint_url", "") ?: "",
            translationTargetLanguage = p.getProperty("translation_target_language", "en")
                ?.takeIf { it.isNotBlank() } ?: "en",
            translationAutoLocal = p.getProperty("translation_auto_local", "false") == "true",
            musicVolume = p.getProperty("audio.music.volume", AudioMixerState.DEFAULT_CHANNEL_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_CHANNEL_VOLUME,
            musicMuted = p.getProperty("audio.music.muted", "false") == "true",
            mediaVolume = p.getProperty("audio.media.volume", AudioMixerState.DEFAULT_CHANNEL_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_CHANNEL_VOLUME,
            mediaMuted = p.getProperty("audio.media.muted", "false") == "true",
            voiceVolume = p.getProperty("audio.voice.volume", AudioMixerState.DEFAULT_VOICE_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_VOICE_VOLUME,
            voiceMuted = p.getProperty("audio.voice.muted", "false") == "true",
            soundsVolume = p.getProperty("audio.sounds.volume", AudioMixerState.DEFAULT_CHANNEL_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_CHANNEL_VOLUME,
            soundsMuted = p.getProperty("audio.sounds.muted", "false") == "true",
            ambientVolume = p.getProperty("audio.ambient.volume", AudioMixerState.DEFAULT_CHANNEL_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_CHANNEL_VOLUME,
            ambientMuted = p.getProperty("audio.ambient.muted", "false") == "true",
            uiVolume = p.getProperty("audio.ui.volume", AudioMixerState.DEFAULT_CHANNEL_VOLUME.toString())
                ?.toIntOrNull()?.coerceIn(0, 100) ?: AudioMixerState.DEFAULT_CHANNEL_VOLUME,
            uiMuted = p.getProperty("audio.ui.muted", "false") == "true",
            chatLogsEnabled = p.getProperty("chatLogsEnabled", "true") != "false",
            presenceAwayMessage = p.getProperty(
                "presence_away_message",
                PcPresenceConfig.DEFAULT_AWAY_MESSAGE,
            )?.takeIf { it.isNotBlank() } ?: PcPresenceConfig.DEFAULT_AWAY_MESSAGE,
            presenceBusyMessage = p.getProperty(
                "presence_busy_message",
                PcPresenceConfig.DEFAULT_BUSY_MESSAGE,
            )?.takeIf { it.isNotBlank() } ?: PcPresenceConfig.DEFAULT_BUSY_MESSAGE,
            presenceBusyAutoDeclineTp = p.getProperty("presence_busy_auto_decline_tp", "true") != "false",
            confirmSessionExit = p.getProperty("confirmSessionExit", "true") != "false",
            inputDevice = p.getProperty("inputDevice", ""),
            outputDevice = p.getProperty("outputDevice", ""),
            animeshAllowLeftClick = p.getProperty("animeshAllowLeftClick", "false") == "true",
            animeshMaxLegalOffset = p.getProperty("animeshMaxLegalOffset", "3.0")?.toFloatOrNull()?.coerceIn(0.5f, 30.0f) ?: 3.0f,
            animeshMaxLegalSize = p.getProperty("animeshMaxLegalSize", "64.0")?.toFloatOrNull()?.coerceIn(1.0f, 512.0f) ?: 64.0f,
            animeshDebug = p.getProperty("animeshDebug", "false") == "true",
            textMode = p.getProperty("textMode", "false") == "true",
            renderVolumeLodFactor = LodUi.clampLodFactor(
                p.getProperty("renderVolumeLodFactor", "1.0")?.toFloatOrNull() ?: 1.0f,
            ),
            drawDistance = LodUi.clampDrawDistance(
                p.getProperty("drawDistance", "192")?.toIntOrNull() ?: 192,
            ),
            showLodDebug = p.getProperty("showLodDebug", "false") == "true",
            geometryBudgetMb = clampGeometryBudgetMb(
                p.getProperty("geometryBudgetMb", GEOMETRY_BUDGET_MB_DEFAULT.toString())?.toIntOrNull()
                    ?: GEOMETRY_BUDGET_MB_DEFAULT,
            ),
            showRenderStats = p.getProperty(PC_SHOW_RENDER_STATS_PREF_KEY, "false") == "true",
            shadowDetail = clampShadowDetail(
                p.getProperty("shadowDetail", SHADOW_DETAIL_DEFAULT.toString())?.toIntOrNull()
                    ?: SHADOW_DETAIL_DEFAULT,
            ),
            showHudAttachments = p.getProperty("showHudAttachments", "true") != "false",
            glowOn = p.getProperty("glowOn", GLOW_DEFAULT.toString()) != "false",
            gameControlOn = p.getProperty("gameControlOn", "true") != "false",
            gameControlSensitivity = p.getProperty("gameControlSensitivity", "1.0")?.toFloatOrNull()
                ?.coerceIn(0.5f, 2.0f) ?: 1.0f,
            gameControlDeadZones = p.getProperty("gameControlDeadZones", "2048,2048,2048,2048,2048,2048"),
            gameControlInvertMask = p.getProperty("gameControlInvertMask", "0")?.toIntOrNull() ?: 0,
            gameControlSendToServer = p.getProperty("gameControlSendToServer", "true") != "false",
            gameControlMode = p.getProperty("gameControlMode", "AVATAR"),
            gameControlRumbleTeleport = p.getProperty("gameControlRumbleTeleport", "true") != "false",
            gameControlRumbleIm = p.getProperty("gameControlRumbleIm", "true") != "false",
            gameControlRumbleCollision = p.getProperty("gameControlRumbleCollision", "true") != "false",
            gamepadMapping = p.getProperty("gamepadMapping", ""),
            bugReportsOn = p.getProperty("bugReportsOn", "true") != "false",
            bugReportEndpoint = p.getProperty("bugReportEndpoint", ""),
            bugPromptAcknowledgedIds = p.getProperty("bugPromptAcknowledgedIds", "")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }.takeLast(50).toSet(),
            bugGitHubSentIds = p.getProperty("bugGitHubSentIds", "")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }.takeLast(50).toSet(),
            mediaAutoPlayEnable = p.getProperty("mediaAutoPlayEnable", "true") != "false",
            mediaTentativeAutoPlay = p.getProperty("mediaTentativeAutoPlay", "true") != "false",
            parcelMusicEnabled = p.getProperty("parcelMusicEnabled", "true") != "false",
            parcelMusicVolume = (p.getProperty("parcelMusicVolume", "80")?.toIntOrNull() ?: 80).coerceIn(0, 100),
            parcelMediaEnabled = p.getProperty("parcelMediaEnabled", "true") != "false",
            parcelMediaVolume = (p.getProperty("parcelMediaVolume", "80")?.toIntOrNull() ?: 80).coerceIn(0, 100),
            customMusicUrl = p.getProperty("customMusicUrl", "")?.trim() ?: "",
            sharedMediaEnabled = p.getProperty("sharedMediaEnabled", "true") != "false",
            allowPortableHostMediaFallback = p.getProperty("allowPortableHostMediaFallback", "false") == "true",
            paletteKey = PcPalettes.byKey(p.getProperty("palette", "ink")).key,
            layoutKey = PcLayoutPacks.byKey(p.getProperty("layout", "polished")).key,
            customThemeJson = safeCustomThemeJson,
            customThemeActive = safeCustomThemeActive,
            crtEffectsEnabled = p.getProperty("crt_effects_enabled", "true") != "false",
            glassEffectsEnabled = p.getProperty("glass_effects_enabled", "true") != "false",
            dockedLayoutEnabled = p.getProperty("layout.docked.enabled", "true") != "false",
            // Saved login profiles (O3 spec §6, fail-open V-O3-5):
            // a blank name drops the entry, an unknown grid key loads
            // as Agni, an unparsable start loads as "last", and a
            // corrupt count loads as no profiles — never a throw.
            // Mirror cycle 341: an unparsable lastLoginMs loads as 0,
            // and the list loads most-recent-first (Android's decode
            // sorts by lastLoginMs desc; the sort is stable, so equal
            // timestamps keep file order).
            loginProfiles = runCatching {
                val count = p.getProperty("layout.login.profiles", "0")?.toIntOrNull()?.coerceIn(0, 64) ?: 0
                (0 until count).mapNotNull { i ->
                    val name = p.getProperty("layout.login.profile.$i.name", "") ?: ""
                    if (name.isBlank()) null else PcLoginProfile.sanitized(
                        name,
                        p.getProperty("layout.login.profile.$i.gridKey", "agni") ?: "agni",
                        p.getProperty("layout.login.profile.$i.customUrl", "") ?: "",
                        p.getProperty("layout.login.profile.$i.start", "last") ?: "last",
                    ).copy(
                        lastLoginMs = (p.getProperty("layout.login.profile.$i.lastLoginMs", "0")?.toLongOrNull() ?: 0L)
                            .coerceAtLeast(0L),
                    )
                }.sortedByDescending { it.lastLoginMs }
            }.getOrDefault(emptyList()),
            cacheTotalLimitMb = p.getProperty("cacheTotalLimitMb", "2048")?.toIntOrNull()?.coerceIn(
                PcAssetCacheManager.MIN_TOTAL_LIMIT_MB,
                PcAssetCacheManager.MAX_TOTAL_LIMIT_MB,
            ) ?: PcAssetCacheManager.DEFAULT_TOTAL_LIMIT_MB,
            cacheLocationExternal = p.getProperty("cacheLocationExternal", "false") == "true",
            updateLastCheckMs = (p.getProperty("updateLastCheckMs", "0")?.toLongOrNull() ?: 0).coerceAtLeast(0),
            updateSkippedTag = p.getProperty("updateSkippedTag", ""),
            updatePendingVersion = p.getProperty("updatePendingVersion", ""),
            updateAttempts = p.getProperty("updateAttempts", "0").toIntOrNull() ?: 0,
            tosAcceptedGrids = p.getProperty("tosAcceptedGrids", "")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            maxDrawnObjects = PcRenderOptimization.clampMaxObjects(
                p.getProperty("max_drawn_objects", "1000")?.toIntOrNull()
                    ?: PcRenderOptimization.DEFAULT_DRAWN_OBJECTS,
            ),
            dynamicResolutionEnabled = p.getProperty("dynamic_resolution_enabled", "true") != "false",
            batterySaverEnabled = p.getProperty("battery_saver_enabled", "false") == "true",
            disableCameraConstraints = p.getProperty("disable_camera_constraints", "false") == "true",
            maxAvatarComplexity = pcClampMaxComplexity(
                p.getProperty("max_avatar_complexity", QUICK_MAX_COMPLEXITY_DEFAULT.toString())?.toIntOrNull()
                    ?: QUICK_MAX_COMPLEXITY_DEFAULT,
            ),
            adaptiveQualityEnabled = p.getProperty("adaptive_quality_enabled", "false") == "true",
            // Unknown vsync keys fail to ADAPTIVE on read (trap T116-4);
            // the normalised key is what gets written back on save.
            vsyncModeKey = PcVSyncMode.byKey(p.getProperty("vsync_mode", "adaptive")).key,
            predictiveTexturePreloading = p.getProperty("predictive_texture_preloading", "true") != "false",
            // Fail-open: corrupt preset JSON decodes to an empty list —
            // the codec never throws (trap T116-10).
            savedGraphicsPresets = PcSavedGraphicsPresetCodec.decode(
                p.getProperty("saved_graphics_presets_v1", ""),
            ),
            // Pref key only this cycle: no haptics infra exists on the
            // bridge yet, so the flag is stored and published to the
            // renderer, and nothing consumes it (D116-12).
            hapticFeedbackEnabled = p.getProperty("haptic_feedback_enabled", "true") != "false",
            // Movement preferences (mirror cycle 338): the stored key
            // is written back normalised on save (see toProperties),
            // so a hand-edited unknown value self-heals to the
            // default instead of persisting as a bogus key.
            movementControlStyleKey = PcMovementControlStyle.fromKey(
                p.getProperty("movement_control_style", "DPAD"),
            ).name,
            joystickHorizontalModeKey = PcJoystickHorizontalMode.fromKey(
                p.getProperty("joystick_horizontal_mode", "TURN"),
            ).name,
            rlvaEnabled = p.getProperty("rlva_enabled", "false") == "true",
            // Client-side AO (mirror cycle 339): every `ao_profile_*`
            // property is one account's PcAoCodec text; the slug in
            // the key is already properties-safe (see
            // aoProfilePropertyKey). A blank value reads as no entry.
            aoProfiles = p.stringPropertyNames()
                .filter { it.startsWith("ao_profile_") }
                .associateWith { p.getProperty(it, "") }
                .filterValues { it.isNotBlank() },
            cacheBucketEnabled = PcCacheBucket.entries.associate { bucket ->
                bucket.dirName to (p.getProperty("cache_bucket_${bucket.dirName}", "true") != "false")
            },
            protocolAutoRegisterDone = p.getProperty("protocol_auto_register_done", "false") == "true",
        )
        }

        private data class CachedConfig(
            val config: AppConfig,
            val lastModifiedTime: FileTime?,
            val size: Long,
            val fileKey: Any?,
            val sequence: Long = 0L,
            val pendingAsyncWrite: Boolean = false,
        ) {
            fun matches(attrs: BasicFileAttributes): Boolean =
                lastModifiedTime == attrs.lastModifiedTime() &&
                    size == attrs.size() &&
                    fileKey == attrs.fileKey()
        }

        private data class PendingWrite(
            val path: Path,
            val file: File,
            val properties: Properties,
            val normalized: AppConfig,
            val sequence: Long,
        )

        private const val STORE_COMMENT = "Linkpoint PC (bridge app) settings — no password is ever stored"

        private val cache = ConcurrentHashMap<Path, CachedConfig>()
        private val loadLock = Any()
        private val writerLock = ReentrantLock()
        private val writerCondition = writerLock.newCondition()
        private val pendingWrites = LinkedHashMap<Path, PendingWrite>()
        private var inFlightPath: Path? = null
        private var inFlightSequence: Long = 0L
        private val writeSequence = AtomicLong(0L)
        private val diskWriteCount = AtomicLong(0L)
        private val writerStarted = AtomicBoolean(false)
        private val shutdownHookRegistered = AtomicBoolean(false)

        @Volatile
        private var cachedDefaultFile: Pair<File, Path>? = null

        private fun canonicalPath(file: File): Path =
            runCatching { file.canonicalFile.toPath() }
                .getOrElse { file.absoluteFile.toPath().normalize() }

        private fun defaultCanonicalPath(currentDefault: File = FILE): Path {
            val cached = cachedDefaultFile
            if (cached != null && cached.first == currentDefault) {
                return cached.second
            }
            val resolved = canonicalPath(currentDefault)
            cachedDefaultFile = currentDefault to resolved
            return resolved
        }

        private fun isDefaultPath(file: File): Boolean {
            val currentDefault = FILE
            return file == currentDefault || canonicalPath(file) == defaultCanonicalPath(currentDefault)
        }

        private fun readRegularFileAttributes(path: Path): BasicFileAttributes? =
            try {
                Files.readAttributes(path, BasicFileAttributes::class.java)
                    .takeIf { it.isRegularFile }
            } catch (_: Exception) {
                null
            }

        private fun ensureWriterStarted() {
            if (shutdownHookRegistered.compareAndSet(false, true)) {
                runCatching {
                    Runtime.getRuntime().addShutdownHook(
                        Thread({ flush(timeoutMs = 5_000L) }, "AppConfig-shutdown-flush"),
                    )
                }
            }
            if (writerStarted.compareAndSet(false, true)) {
                val t = Thread({ runWriterLoop() }, "AppConfig-writer")
                t.isDaemon = true
                t.start()
            }
        }

        private fun runWriterLoop() {
            while (true) {
                val job: PendingWrite = writerLock.withLock {
                    while (pendingWrites.isEmpty()) {
                        try {
                            writerCondition.await()
                        } catch (_: InterruptedException) {
                            // Keep draining until process exit.
                        }
                    }
                    val iter = pendingWrites.entries.iterator()
                    val entry = iter.next()
                    iter.remove()
                    inFlightPath = entry.key
                    inFlightSequence = entry.value.sequence
                    entry.value
                }
                val ok = writePropertiesAtomically(job.file, job.properties)
                val attrs = if (ok) readRegularFileAttributes(job.path) else null
                writerLock.withLock {
                    if (inFlightPath == job.path && inFlightSequence == job.sequence) {
                        inFlightPath = null
                        inFlightSequence = 0L
                    }
                    val current = cache[job.path]
                    if (current != null && current.sequence == job.sequence && !pendingWrites.containsKey(job.path)) {
                        cache[job.path] = current.copy(
                            lastModifiedTime = attrs?.lastModifiedTime(),
                            size = attrs?.size() ?: -1L,
                            fileKey = attrs?.fileKey(),
                            pendingAsyncWrite = false,
                        )
                    }
                    writerCondition.signalAll()
                }
            }
        }

        private fun writePropertiesAtomically(file: File, properties: Properties): Boolean {
            diskWriteCount.incrementAndGet()
            return AtomicFiles.write(file) { out ->
                properties.store(out, STORE_COMMENT)
            }
        }

        /** Remove cached snapshot for [file] so the next [load] reads from disk. */
        fun invalidateCache(file: File = FILE) {
            val currentDefault = FILE
            val path = if (file == currentDefault) defaultCanonicalPath(currentDefault) else canonicalPath(file)
            writerLock.withLock {
                cache.remove(path)
            }
        }

        /**
         * Wait synchronously until all queued and in-flight asynchronous
         * [AppConfig.save] writes have completed [AtomicFiles.write].
         * Returns true if the queue drained before [timeoutMs] elapsed.
         */
        fun flush(timeoutMs: Long = 5_000L): Boolean {
            var remainingNs = timeoutMs.coerceAtLeast(0L) * 1_000_000L
            writerLock.withLock {
                while (pendingWrites.isNotEmpty() || inFlightPath != null) {
                    if (remainingNs <= 0L) return false
                    try {
                        remainingNs = writerCondition.awaitNanos(remainingNs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return pendingWrites.isEmpty() && inFlightPath == null
                    }
                }
                return true
            }
        }

        /** Test-only counter of atomic disk writes performed by [AppConfig]. */
        internal fun diskWriteCountForTest(): Long = diskWriteCount.get()

        private fun loadAndCacheFromDisk(
            path: Path,
            attrs: BasicFileAttributes,
            removeOnFailure: Boolean,
        ): AppConfig {
            val p = Properties()
            val loaded = runCatching {
                Files.newInputStream(path).use { p.load(it) }
            }.isSuccess
            val parsed = fromProperties(p)
            if (loaded) {
                cache[path] = CachedConfig(
                    config = parsed,
                    lastModifiedTime = attrs.lastModifiedTime(),
                    size = attrs.size(),
                    fileKey = attrs.fileKey(),
                )
            } else if (removeOnFailure) {
                cache.remove(path)
            }
            return parsed
        }

        fun load(file: File = FILE): AppConfig {
            val currentDefault = FILE
            val defaultPath = defaultCanonicalPath(currentDefault)
            val path = if (file == currentDefault) defaultPath else canonicalPath(file)
            val isDefault = path == defaultPath
            val cachedEntry = cache[path]
            if (cachedEntry != null && (isDefault || cachedEntry.pendingAsyncWrite)) {
                return cachedEntry.config
            }
            if (isDefault) {
                synchronized(loadLock) {
                    val again = cache[path]
                    if (again != null) return again.config
                    val attrs = readRegularFileAttributes(path)
                    if (attrs == null) {
                        val defaults = AppConfig()
                        cache[path] = CachedConfig(
                            config = defaults,
                            lastModifiedTime = null,
                            size = -1L,
                            fileKey = null,
                        )
                        return defaults
                    }
                    return loadAndCacheFromDisk(path, attrs, removeOnFailure = false)
                }
            }
            // Custom file path (e.g. SelfTest temp files): isolate per canonical
            // path and check file attributes so direct external writeText/delete
            // invalidates deterministically.
            val attrs = readRegularFileAttributes(path)
            if (attrs == null) {
                cache.remove(path)
                return AppConfig()
            }
            if (cachedEntry != null && cachedEntry.matches(attrs)) {
                return cachedEntry.config
            }
            synchronized(loadLock) {
                val entry = cache[path]
                if (entry != null && entry.pendingAsyncWrite) {
                    return entry.config
                }
                val currentAttrs = readRegularFileAttributes(path)
                if (currentAttrs == null) {
                    cache.remove(path)
                    return AppConfig()
                }
                if (entry != null && entry.matches(currentAttrs)) {
                    return entry.config
                }
                return loadAndCacheFromDisk(path, currentAttrs, removeOnFailure = true)
            }
        }
    }

    /**
     * Persist to [file]. Written through [AtomicFiles]: the settings file
     * carries this install's device id and stored preferences, so a
     * truncate-then-crash here would lose preferences and reset the device id.
     *
     * For the default config file (`async = true` by default), updates the
     * in-memory snapshot cache immediately and enqueues a coalesced write on
     * the dedicated single-thread writer so the Swing EDT never blocks on
     * `out.fd.sync()`. Custom file paths default to synchronous writes for
     * deterministic tests, and callers may pass `async = true` explicitly
     * (paired with [AppConfig.flush]) or `async = false` for synchronous persistence.
     * Returns false instead of throwing.
     */
    @JvmOverloads
    fun save(file: File = FILE, async: Boolean = isDefaultPath(file)): Boolean {
        val currentDefault = FILE
        val path = if (file == currentDefault) defaultCanonicalPath(currentDefault) else canonicalPath(file)
        val props = toProperties()
        val normalized = fromProperties(props)
        val seq = writeSequence.incrementAndGet()
        if (async) {
            ensureWriterStarted()
            writerLock.withLock {
                cache[path] = CachedConfig(
                    config = normalized,
                    lastModifiedTime = null,
                    size = -1L,
                    fileKey = null,
                    sequence = seq,
                    pendingAsyncWrite = true,
                )
                pendingWrites[path] = PendingWrite(
                    path = path,
                    file = file,
                    properties = props,
                    normalized = normalized,
                    sequence = seq,
                )
                writerCondition.signalAll()
            }
            return true
        }
        // Synchronous write: cancel any older queued async write for this path
        // and wait for any in-flight write on this path to finish so an older
        // async write cannot overwrite this synchronous save.
        writerLock.withLock {
            pendingWrites.remove(path)
            while (inFlightPath == path) {
                try {
                    writerCondition.awaitNanos(50_000_000L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            val ok = writePropertiesAtomically(file, props)
            if (ok) {
                val attrs = readRegularFileAttributes(path)
                cache[path] = CachedConfig(
                    config = normalized,
                    lastModifiedTime = attrs?.lastModifiedTime(),
                    size = attrs?.size() ?: -1L,
                    fileKey = attrs?.fileKey(),
                    sequence = seq,
                    pendingAsyncWrite = false,
                )
            } else {
                cache.remove(path)
            }
            return ok
        }
    }
}
