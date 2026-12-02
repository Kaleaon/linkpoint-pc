package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.render.JellyReason
import app.linkpoint.core.render.RenderComplexityMode
import app.linkpoint.core.render.RenderDecision
import app.linkpoint.core.render.RenderInfoRegionReport
import app.linkpoint.core.render.RenderOthersMode
import app.linkpoint.core.render.RenderSettings
import app.linkpoint.core.render.VisualMuteSettings
import app.linkpoint.core.render.isTooComplex
import app.linkpoint.core.render.jellyColor
import java.io.File

/**
 * Render-others-as / avatar-complexity management (design §14 U-57,
 * mirror cycle 62) — the Windows bridge side.
 *
 * The core half landed in linkpoint-base remote main `f251ca87`
 * (U-57 landing `484ee96d`, Nov 30, 2026; claim `4e4d1e9d`). The
 * five U-57 core files are byte-identical between that remote ref
 * and the local base-seed checkout the bridge builds against (blob
 * shas verified via the GitHub API: RenderMode.kt `86c1e17d…`,
 * AvatarComplexity.kt `9feb7781…`, AvatarComplexityGatherer.kt
 * `c2561409…`, AvatarRenderInfo.kt `614bb3cd…`, Caps.kt
 * `3087309a…`, ViewerSession.kt `1188ea69…`) — so the pins below
 * are the remote core's, not a local-only chain's. The core owns
 * the ARC calculator, the decision machinery, the cap client +
 * loop, and the session surface (`renderSettings` /
 * `renderExceptions` / `avatarComplexity` / `renderInfoRegion` /
 * `setRenderSettings` / `setAvatarRenderSetting` /
 * `clearAvatarRenderSetting` / `loadRenderExceptions` /
 * `renderDecisionFor` / `renderInfoEntries` /
 * `setAvatarRenderTime`); this file owns
 * only what a shell must own: the per-account files on disk, the
 * Settings controls' labels, the Nearby-tab warning-bar line, the
 * renderer's draw decisions where expressible, and the
 * download-suppression hook.
 *
 * Pins carried from the landing record
 * (`~/workspace/linkpoint-u57/DESIGN.md`, gaps F57.1–F57.10,
 * decisions D57.1–D57.10):
 * - The five Catznip modes, pinned from RenderMode.kt, never
 *   guessed: EVERYONE (default), IMPOSTERS, SILHOUETTES,
 *   SELF_AND_EXCEPTIONS, ONLY_SELF.
 * - Official defaults (official-settings-26.5.xml @ cf586871):
 *   RenderAvatarComplexityMode 0 (LIMIT_BY_COMPLEXITY),
 *   RenderAvatarMaxComplexity 0 = disabled (unlimited),
 *   RenderAvatarMaxNonImpostors 12 (slider max 66 = unlimited),
 *   RenderAvatarMaxArt 4.699 ms, RenderAvatarFriendsOnly off.
 * - D57.1: a per-avatar setting beats the mode switch
 *   (DO_NOT_RENDER still yields a silhouette in IMPOSTERS mode,
 *   ALWAYS_RENDER still yields full in SILHOUETTES mode); the
 *   mute list beats everything (blocked → HIDDEN, never resurrected
 *   as an imposter by a mode switch).
 * - D57.2: ONLY_SELF is absolute for non-self avatars (exceptions
 *   do not render in it), but control avatars are exempt from both
 *   hiding modes — `RenderAvatarFriendsOnly` does not affect
 *   in-world control avatars (animeshes), nor self (the U-58
 *   interaction).
 * - D57.9: there is no settings store in the base — the session
 *   holds `RenderSettings` in a flow, the shell persists it. The
 *   core owns the shape and the official defaults; the bridge owns
 *   the file, in the U-51/U-56 per-account pattern (same slug,
 *   same home as the blacklist / viewer-mode stores).
 * - D57.10: the session stores the latest reporting / over-limit
 *   counts in `renderInfoRegion`; the 300 s pop-up delay and the
 *   "did it change enough" call are shell-side, via the pure
 *   `shouldNotifyRegion` helper — the bridge keeps its own
 *   last-shown values and shows the line, never a pop-up.
 * - The exceptions file format is the core's own
 *   `linkpoint-render-exceptions v1` text
 *   (`RenderExceptions.serialize` / `parse`); the bridge stores
 *   that text verbatim and never invents its own exceptions format.
 * - The render-settings file format below is the bridge's own
 *   (the core defines no settings text format): `key=value` lines,
 *   `#` comments, unknown lines ignored, each bad value falling
 *   back to that field's official default — never fatal, never a
 *   login failure.
 *
 * What the bridge does NOT draw yet (honest limits, not faked):
 * - Imposter billboards: the bridge renderer has no textured-
 *   billboard path — avatars are solid markers. An IMPOSTER
 *   decision therefore draws the full marker for now (see
 *   [AvatarMarkerDraw]); the decision is computed by the core and
 *   reported on the warning-bar line, and the billboard is the
 *   M3 renderer's job.
 * - Visibility rank / camera distance (F57.8): the core's camera
 *   model is U-61's job. The shell supplies the rank: self = 1,
 *   visible avatars 2, 3, 4… in instance order, invisible avatars
 *   `maxNonImpostors × 5` (RenderMode.kt's `decideRender` doc).
 *   The Nearby tab ranks by list order; the 3D view ranks by
 *   per-frame draw order.
 * - The ART render-time feed (F57.9 / O298.4): only the shell's
 *   renderer can supply per-avatar GPU render times, via
 *   `setAvatarRenderTime`. The bridge renderer has no per-avatar
 *   timing yet, so `tooSlow` reads false here until the M3
 *   profiling lands — the too-slow path is therefore untested
 *   live, and the selftest pins it at the pure-function level.
 * - Avatar texture downloads: the bridge fetches no per-avatar
 *   textures today (avatars are markers; `TextureFetcher` serves
 *   prims and sculpts), so there is nothing to suppress yet.
 *   [avatarTexturesSuppressed] is the hook the baked-texture
 *   fetch calls when it lands (Catznip silhouettes prevent avatar
 *   texture downloads).
 * - The region-notification pop-up (300 s delay) and the
 *   own-complexity notice (`showMyComplexityChanges`, default 0
 *   = off) are lines, never pop-ups, in this bridge.
 *
 * WinUI 3 shell position: the native shell's Settings · 4030
 * RENDER section + its warning bar translate this file at M3;
 * the bridge is the parity reference, not a second render shell.
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** The per-account render-settings file name (same slug as the other per-account stores). */
fun renderSettingsFileName(gridKey: String, username: String): String =
    "render-settings-" + languagePreferenceSlug(gridKey, username) + ".txt"

/** The per-account render-exceptions file name (same slug; the core's `linkpoint-render-exceptions v1` text inside). */
fun renderExceptionsFileName(gridKey: String, username: String): String =
    "render-exceptions-" + languagePreferenceSlug(gridKey, username) + ".txt"

/** The bridge's render-settings file format (the core defines no settings text format — see the file header). */
const val RENDER_SETTINGS_FORMAT_HEADER: String = "# linkpoint-render-settings v1"

/** One per-avatar render line: name, complexity, decision, visibility rank — the warning-bar line's unit. */
data class AvatarRenderEntry(
    val name: String,
    val id: Uuid,
    val complexity: Long?,
    val decision: RenderDecision,
    val visibilityRank: Int,
)

/** What the bridge renderer does with one avatar marker for a [RenderDecision]. */
enum class AvatarMarkerDraw {
    /** Draw the marker normally. */
    FULL,

    /** Draw the marker tinted with the jelly colour ([jellyColor]). */
    JELLY,

    /** Do not draw the marker at all. */
    HIDDEN,
}

/**
 * The draw action for a render decision. IMPOSTER maps to FULL:
 * the bridge has no textured-billboard path, so the marker stays
 * the full marker — the decision is computed and reported, never
 * faked as a billboard. SILHOUETTE is the jelly tint (the marker
 * colour uniform already carries it); HIDDEN skips the draw.
 */
fun drawActionForDecision(decision: RenderDecision): AvatarMarkerDraw = when (decision) {
    RenderDecision.FULL, RenderDecision.IMPOSTER -> AvatarMarkerDraw.FULL
    RenderDecision.SILHOUETTE -> AvatarMarkerDraw.JELLY
    RenderDecision.HIDDEN -> AvatarMarkerDraw.HIDDEN
}

/**
 * Whether avatar texture downloads are suppressed for a decision
 * (Catznip: silhouettes prevent avatar texture downloads; a hidden
 * avatar needs none either). An imposter still needs its texture —
 * the billboard IS the texture. The bridge fetches no per-avatar
 * textures today, so this is the hook the baked-texture fetch
 * calls when it lands — not a live gate yet.
 */
fun avatarTexturesSuppressed(decision: RenderDecision): Boolean =
    decision == RenderDecision.SILHOUETTE || decision == RenderDecision.HIDDEN

/** The five Catznip Render-Others-As modes as Settings-combo labels (pinned from RenderMode.kt — never guessed). */
val RENDER_OTHERS_MODE_LABELS: List<String> = listOf(
    "Everyone",
    "Everyone as imposters",
    "Everyone as silhouettes",
    "Only self + exceptions",
    "Only myself",
)

/** The Settings-combo label for a Catznip mode. */
fun renderOthersModeLabel(mode: RenderOthersMode): String = when (mode) {
    RenderOthersMode.EVERYONE -> "Everyone"
    RenderOthersMode.IMPOSTERS -> "Everyone as imposters"
    RenderOthersMode.SILHOUETTES -> "Everyone as silhouettes"
    RenderOthersMode.SELF_AND_EXCEPTIONS -> "Only self + exceptions"
    RenderOthersMode.ONLY_SELF -> "Only myself"
}

/** Parses a Settings-combo label back to a Catznip mode (anything else → EVERYONE, the fail-open rule). */
fun renderOthersModeFromLabel(label: String?): RenderOthersMode = when (label) {
    "Everyone as imposters" -> RenderOthersMode.IMPOSTERS
    "Everyone as silhouettes" -> RenderOthersMode.SILHOUETTES
    "Only self + exceptions" -> RenderOthersMode.SELF_AND_EXCEPTIONS
    "Only myself" -> RenderOthersMode.ONLY_SELF
    else -> RenderOthersMode.EVERYONE
}

/** The official `RenderAvatarComplexityMode` values as Settings-combo labels (llvoavatar.h:509). */
val RENDER_COMPLEXITY_MODE_LABELS: List<String> = listOf(
    "Limit by complexity",
    "Always show friends",
    "Only show friends",
)

/** The Settings-combo label for an official complexity mode. */
fun renderComplexityModeLabel(mode: RenderComplexityMode): String = when (mode) {
    RenderComplexityMode.LIMIT_BY_COMPLEXITY -> "Limit by complexity"
    RenderComplexityMode.ALWAYS_SHOW_FRIENDS -> "Always show friends"
    RenderComplexityMode.ONLY_SHOW_FRIENDS -> "Only show friends"
}

/** Parses a Settings-combo label back to an official complexity mode (anything else → LIMIT_BY_COMPLEXITY). */
fun renderComplexityModeFromLabel(label: String?): RenderComplexityMode = when (label) {
    "Always show friends" -> RenderComplexityMode.ALWAYS_SHOW_FRIENDS
    "Only show friends" -> RenderComplexityMode.ONLY_SHOW_FRIENDS
    else -> RenderComplexityMode.LIMIT_BY_COMPLEXITY
}

/** The display name for a render decision (the warning-bar line's word for it). */
fun formatRenderDecision(decision: RenderDecision): String = when (decision) {
    RenderDecision.FULL -> "rendered fully"
    RenderDecision.IMPOSTER -> "imposter"
    RenderDecision.SILHOUETTE -> "jelly (silhouette)"
    RenderDecision.HIDDEN -> "hidden"
}

/** One per-avatar warning-bar line: name — complexity — decision — visibility rank. */
fun formatAvatarRenderLine(entry: AvatarRenderEntry): String {
    val cost = entry.complexity?.let { "complexity $it" } ?: "complexity not computed yet"
    return "${entry.name} — $cost, ${formatRenderDecision(entry.decision)} (rank ${entry.visibilityRank})"
}

/**
 * The Nearby tab's U-57 warning-bar line (the "Not Everyone Is
 * Rendered Fully" bar, in list form — the bridge has no warning
 * bar yet, and the cycle-2 animesh line is the home, not a
 * duplicate). Empty nearby → the settled line; every avatar full
 * → the all-full line; otherwise the per-avatar lines for the
 * avatars that are NOT rendered fully, plus the region's latest
 * reporting / over-limit counts when the cap has answered
 * (D57.10 — the 300 s pop-up delay is shell-side timing; this
 * line shows, it never pops up).
 */
fun formatRenderWarningLine(
    entries: List<AvatarRenderEntry>,
    region: RenderInfoRegionReport?,
): String {
    if (entries.isEmpty()) return "No avatars nearby yet."
    val muted = entries.filter { it.decision != RenderDecision.FULL }
    val head = if (muted.isEmpty()) {
        "Everyone nearby is rendered fully."
    } else {
        "Not everyone is rendered fully — " + muted.joinToString("; ") { formatAvatarRenderLine(it) } + "."
    }
    val tail = if (region != null) {
        " Region reports ${region.reportingLimit} avatars, ${region.overlimit} over the limit."
    } else {
        ""
    }
    return head + tail
}

/** The Settings tab's one-line summary of the live render settings. */
fun formatRenderSettingsSummary(settings: RenderSettings): String {
    val limit = if (settings.maxComplexity > 0) "max complexity ${settings.maxComplexity}" else "complexity unlimited"
    val nonImpostors = if (settings.maxNonImpostors >= RenderSettings.NON_IMPOSTORS_MAX_SLIDER) {
        "non-impostors unlimited"
    } else {
        "non-impostors ${settings.maxNonImpostors}"
    }
    val friends = if (settings.friendsOnly) "friends only" else "everyone"
    return "Render others as ${renderOthersModeLabel(settings.othersMode)} · ${renderComplexityModeLabel(settings.complexityMode)} · $limit · $nonImpostors · $friends."
}

/**
 * The jelly reason for one avatar, derived from the session's
 * public state in the same order the core's `decideRender`
 * applies it (D57.1: the per-avatar setting beats the mode
 * switch; the mute list beats everything). The reason only
 * changes the colour on the colourised path — every
 * non-colourised jelly is the same 0.3 grey — and the
 * TOO_COMPLEX / TOO_SLOW split never changes the colour at all
 * (both take the spectrum branch when colourised), so the
 * elimination fallback below is exact where it matters: a
 * silhouette that is neither a DO_NOT_RENDER exception, nor
 * muted, nor over the complexity limit is a too-slow (or
 * friends-only / mode-2) silhouette. The bridge has no ART
 * render-time feed yet (F57.9), so the session's own too-slow
 * flag is not re-derived here.
 */
fun jellyReasonFor(session: ViewerSession, id: Uuid): JellyReason {
    val settings = session.renderSettings.value
    if (session.renderExceptions.value.settingFor(id) == VisualMuteSettings.DO_NOT_RENDER) {
        return JellyReason.DO_NOT_RENDER
    }
    if (session.muteStore.isMutedAny(id, null)) return JellyReason.MUTE_LIST
    val inputs = app.linkpoint.core.render.RenderDecisionInputs(
        isSelf = session.selfId != null && id == session.selfId,
        setting = session.renderExceptions.value.settingFor(id),
        isMuted = session.muteStore.isMutedAny(id, null),
        isFriend = session.friends.value.any { it.id == id },
        isException = false,
        isControlAvatar = session.animesh.isAnimesh(id),
        complexity = session.complexityFor(id) ?: 0,
        tooSlow = false,
    )
    if (isTooComplex(inputs, settings)) return JellyReason.TOO_COMPLEX
    return JellyReason.TOO_SLOW
}

/** The jelly tint for one avatar marker: the core's `jellyColor` at the derived reason, honouring `colorizeJellydolls` (D57.8). */
fun avatarMarkerJellyColor(session: ViewerSession, id: Uuid): FloatArray {
    val settings = session.renderSettings.value
    return jellyColor(id, jellyReasonFor(session, id), settings.colorizeJellydolls)
}

/** Serializes render settings to the bridge's `linkpoint-render-settings v1` text form (field order fixed). */
fun serializeRenderSettings(settings: RenderSettings): String {
    val out = StringBuilder(RENDER_SETTINGS_FORMAT_HEADER).append('\n')
    out.append("complexity_mode=").append(settings.complexityMode.value).append('\n')
    out.append("max_complexity=").append(settings.maxComplexity).append('\n')
    out.append("max_non_impostors=").append(settings.maxNonImpostors).append('\n')
    out.append("max_art_ms=").append(settings.maxArtMs).append('\n')
    out.append("friends_only=").append(settings.friendsOnly).append('\n')
    out.append("lod_factor=").append(settings.lodFactor).append('\n')
    out.append("physics_lod_factor=").append(settings.physicsLodFactor).append('\n')
    out.append("auto_tune_impostor_by_dist=").append(settings.autoTuneImpostorByDist).append('\n')
    out.append("auto_tune_far_away=").append(settings.autoTuneImpostorFarAwayDistance).append('\n')
    out.append("allow_self_impostor=").append(settings.allowSelfImpostor).append('\n')
    out.append("max_attachment_complexity=").append(settings.maxAttachmentComplexity).append('\n')
    out.append("auto_mute_surface_area_limit=").append(settings.autoMuteSurfaceAreaLimit).append('\n')
    out.append("show_my_complexity_changes=").append(settings.showMyComplexityChanges).append('\n')
    out.append("complexity_changes_popup_delay=").append(settings.complexityChangesPopUpDelay).append('\n')
    out.append("colorize_jellydolls=").append(settings.colorizeJellydolls).append('\n')
    out.append("friends_always_full=").append(settings.friendsAlwaysFull).append('\n')
    out.append("nearby_exceptions=").append(settings.nearbyExceptions).append('\n')
    out.append("nearby_range_meters=").append(settings.nearbyRangeMeters).append('\n')
    out.append("others_mode=").append(settings.othersMode.name).append('\n')
    return out.toString()
}

/**
 * Fail-open parse of the bridge's render-settings text: a missing
 * file loads the official defaults; each bad or missing value
 * falls back to that field's default, never the whole file;
 * unknown keys and `#` comments are ignored. Parse ≠ default —
 * the fresh-install default is `RenderSettings.DEFAULT` (the
 * official defaults), and a corrupt file never strips features
 * by silently changing the mode.
 */
fun parseRenderSettings(text: String?): RenderSettings {
    if (text.isNullOrBlank()) return RenderSettings.DEFAULT
    val d = RenderSettings.DEFAULT
    val values = HashMap<String, String>()
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val eq = line.indexOf('=')
        if (eq <= 0) continue
        values[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
    }
    fun int(key: String, fallback: Int): Int = values[key]?.toIntOrNull() ?: fallback
    fun float(key: String, fallback: Float): Float = values[key]?.toFloatOrNull() ?: fallback
    fun bool(key: String, fallback: Boolean): Boolean = when (values[key]?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> fallback
    }
    val mode = values["complexity_mode"]?.toIntOrNull()?.let { RenderComplexityMode.fromValue(it) } ?: d.complexityMode
    val others = values["others_mode"]?.let { runCatching { RenderOthersMode.valueOf(it) }.getOrNull() } ?: d.othersMode
    return RenderSettings(
        complexityMode = mode,
        maxComplexity = int("max_complexity", d.maxComplexity).coerceAtLeast(0),
        maxNonImpostors = int("max_non_impostors", d.maxNonImpostors)
            .coerceIn(0, RenderSettings.NON_IMPOSTORS_MAX_SLIDER),
        maxArtMs = float("max_art_ms", d.maxArtMs).coerceAtLeast(0f),
        friendsOnly = bool("friends_only", d.friendsOnly),
        lodFactor = float("lod_factor", d.lodFactor).coerceAtLeast(0f),
        physicsLodFactor = float("physics_lod_factor", d.physicsLodFactor).coerceAtLeast(0f),
        autoTuneImpostorByDist = bool("auto_tune_impostor_by_dist", d.autoTuneImpostorByDist),
        autoTuneImpostorFarAwayDistance = float("auto_tune_far_away", d.autoTuneImpostorFarAwayDistance)
            .coerceAtLeast(0f),
        allowSelfImpostor = bool("allow_self_impostor", d.allowSelfImpostor),
        maxAttachmentComplexity = float("max_attachment_complexity", d.maxAttachmentComplexity)
            .coerceAtLeast(0f),
        autoMuteSurfaceAreaLimit = float("auto_mute_surface_area_limit", d.autoMuteSurfaceAreaLimit)
            .coerceAtLeast(0f),
        showMyComplexityChanges = int("show_my_complexity_changes", d.showMyComplexityChanges).coerceAtLeast(0),
        complexityChangesPopUpDelay = int("complexity_changes_popup_delay", d.complexityChangesPopUpDelay)
            .coerceAtLeast(0),
        colorizeJellydolls = bool("colorize_jellydolls", d.colorizeJellydolls),
        friendsAlwaysFull = bool("friends_always_full", d.friendsAlwaysFull),
        nearbyExceptions = bool("nearby_exceptions", d.nearbyExceptions),
        nearbyRangeMeters = float("nearby_range_meters", d.nearbyRangeMeters).coerceAtLeast(0f),
        othersMode = others,
    )
}

object RenderComplexityStore {
    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun renderSettingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, renderSettingsFileName(gridKey, username))

    fun renderExceptionsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, renderExceptionsFileName(gridKey, username))

    /** The raw settings text (null when missing/unreadable — the normal fresh-install state, official defaults). */
    fun readSettingsText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { renderSettingsFile(gridKey, username, dir).readText() }.getOrNull()

    /** The raw exceptions text (null when missing/unreadable — no exceptions yet). */
    fun readExceptionsText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { renderExceptionsFile(gridKey, username, dir).readText() }.getOrNull()

    /**
     * Loads the per-account files into the session (before connect).
     * A missing settings file loads the official defaults; a stored
     * text parses per [parseRenderSettings] (fail-open per key). A
     * missing exceptions file loads empty; a stored text parses per
     * the core's `RenderExceptions.parse` (fail-open per line).
     * Never a login failure.
     */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        session.setRenderSettings(parseRenderSettings(readSettingsText(gridKey, username, dir)))
        session.loadRenderExceptions(readExceptionsText(gridKey, username, dir))
    }

    /** Saves the session's current render settings + exceptions to the per-account files (whenever they change). */
    fun save(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(renderSettingsFile(gridKey, username, dir), serializeRenderSettings(session.renderSettings.value)) }
        runCatching { AtomicFiles.writeText(renderExceptionsFile(gridKey, username, dir), session.renderExceptionsText()) }
    }
}
