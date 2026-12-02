package app.linkpoint.pc

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.mode.CameraOffset
import app.linkpoint.core.mode.ModeDefaults
import app.linkpoint.core.mode.ViewerMode
import app.linkpoint.core.mode.ViewerModeState
import java.io.File

/**
 * Simplified / onboarding mode (design §14 U-56, mirror cycle 61) — the
 * Windows bridge side.
 *
 * The core half landed in linkpoint-base remote main `f251ca87` (U-56
 * landing `116c08f4f`, claim `6490445d`, record `5b37b2754`; suite
 * 1028 → 1043). The three U-56 core files are byte-identical between
 * that remote ref and the local base-seed checkout the bridge builds
 * against (blob shas verified via the GitHub API: ViewerMode.kt
 * `6f3bd2da…`, ViewerSession.kt `1188ea69…`, Login.kt `33c2ad50…`) —
 * so the pins below are the remote core's, not a local-only chain's.
 * The core owns the enum, the defaults bundle, the first-run flag, the
 * `linkpoint-viewer-mode v1` line format, and the one wire behaviour
 * (the mode's draw distance through the `agentUpdate` far value —
 * `ViewerSession.kt:6017` passes `farMeters = drawDistanceMeters()`).
 * This file owns only what a shell must own: the per-account file on
 * disk, the Scenegate menu trim mapped onto the bridge's actual tabs,
 * and the pure label helpers the Settings section and the selftest
 * share.
 *
 * Pins carried from the landing record (`~/workspace/linkpoint-u56/DESIGN.md`):
 * - D56.1 Simplified draw distance = 64 m (chosen, NOT a Scenegate
 *   fact — Scenegate's `RenderFarClip` is 256.0, same as the official
 *   viewer); Extended keeps 128 m (today's `agentUpdate` far default).
 * - D56.2 Mode parse fails OPEN to Extended (a corrupt stored value
 *   must never silently strip features); the FRESH-INSTALL default is
 *   separate — no stored preference at all → Simplified. Parse ≠
 *   default; the selftest asserts both, and asserts they differ.
 * - D56.3 First-run flag mirrors `FirstLoginThisInstall`: `firstRun`
 *   starts true on a fresh store and the session clears it after the
 *   first successful login (`connect()` completing). The mode stays
 *   Simplified until the user flips it — clearing never changes the
 *   mode. The login response's own `first_login` is a DIFFERENT flag
 *   (the grid's "first login ever for this account"); the core reads
 *   it into `LoginResult.firstLogin` (nullable — OpenSim does NOT send
 *   it, so it surfaces as null there) and the bridge shows it on its
 *   own line, never conflated with install first-run.
 * - D56.4 Camera tuning is data, not a model: the defaults bundle
 *   carries Scenegate-faithful values (Simplified: avatar visible in
 *   first person, rear offset (-2.0, 0, -0.4), scale 1.3; Extended:
 *   the official values) for the shell's camera to apply. No camera
 *   model in core; the first-person DEFAULT camera mode itself is
 *   U-61's job, not faked here.
 * - D56.5 Persistence is shell-owned, core holds the format (U-51
 *   blacklist precedent): `mode=simplified`, `first_run=false`, `#`
 *   comments, unknown lines ignored. Parse of a corrupt file fails
 *   open (D56.2); an unparseable `first_run` fails safe to true.
 * - D56.6 Mode change re-sends AgentUpdate immediately (the core's
 *   `applyViewerMode` sends when connected); the shell persists the
 *   new state with [ViewerModeStore.save].
 *
 * Scenegate trim (session 297 survey, F297.2 — measured, not
 * asserted): one `Mode` setting selects a whole alternate XUI tree at
 * startup; the simplified tree drops Communicate and Build entirely
 * (131 vs 208 `menu_item_call`, ~37% fewer) while Advanced / Develop /
 * Admin REMAIN. The bridge has no menu bar — its tabs are the menu
 * equivalents — so the trim maps onto tabs: Communicate =
 * Messages + Friends + Groups; there is NO Build equivalent in this
 * bridge (no build UI exists here at all), recorded, not invented.
 * Advanced / Develop / Admin equivalents (Automation console, Text
 * mode, Settings) stay visible in both modes. Whether a mode change
 * needs a restart: Scenegate says yes, at startup — carried as the
 * default here: a flip re-sends the AgentUpdate at once (far live
 * now) while the menu layout applies at the next login, when the
 * session window is built.
 *
 * WinUI 3 shell position: the native shell's Settings · 4030 MODE
 * section + its own menu trim are the follow-up spec
 * (`winui/mirror61-windows-followup.md`) — this Swing section is
 * their parity reference, not a second mode shell. UNVERIFIED-ON-
 * WINDOWS until Joe runs it on his PC.
 */

/** The Scenegate Communicate equivalents in this bridge — hidden in Simplified mode, shown in Extended. */
val U56_COMMUNICATE_TABS: List<String> = listOf("Messages", "Friends", "Groups")

/** The per-account viewer-mode file name (same slug as the other per-account stores). */
fun viewerModeFileName(gridKey: String, username: String): String =
    "viewer-mode-" + languagePreferenceSlug(gridKey, username) + ".txt"

object ViewerModeStore {
    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun viewerModeFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, viewerModeFileName(gridKey, username))

    /** The raw file text (null when missing/unreadable — the normal first-run state, a fresh store). */
    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { viewerModeFile(gridKey, username, dir).readText() }.getOrNull()

    /**
     * Loads the per-account file into the session (before connect).
     * A missing file loads the fresh default (Simplified, first run
     * pending); a stored text parses per [ViewerModeState.parse]
     * (fail-open to Extended on a corrupt file). Never a login failure.
     */
    fun loadInto(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        session.loadViewerMode(readText(gridKey, username, dir))
    }

    /** Saves the session's current mode state to the per-account file (whenever it changes, and after login clears first-run). */
    fun save(session: ViewerSession, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(viewerModeFile(gridKey, username, dir), session.viewerModeText()) }
    }
}

/** The tabs the mode hides: the Communicate set in Simplified, nothing in Extended. */
fun viewerModeHiddenTabs(mode: ViewerMode): List<String> =
    if (mode == ViewerMode.Simplified) U56_COMMUNICATE_TABS else emptyList()

/** The mode's display name for the Settings combo. */
fun viewerModeLabel(mode: ViewerMode): String = when (mode) {
    ViewerMode.Simplified -> "Simplified"
    ViewerMode.Extended -> "Extended"
}

/** Parses a Settings-combo label back to a mode (anything else → Extended, the fail-open rule). */
fun viewerModeFromLabel(label: String?): ViewerMode = ViewerMode.parse(label)

/** One offset as "x, y, z" (two decimals) — the defaults readout format, shared so the panel and the selftest print the same line. */
fun formatViewerModeOffset(offset: CameraOffset): String =
    "(%.2f, %.2f, %.2f)".format(offset.x, offset.y, offset.z)

/**
 * The active mode's defaults bundle as one human line: draw distance,
 * first-person avatar visibility, rear-view camera offset + scale.
 * The values are the core's — this only renders them.
 */
fun formatViewerModeDefaults(mode: ViewerMode): String {
    val d: ModeDefaults = mode.defaults
    return "Draw distance %.0f m · first-person avatar %s · rear offset %s · scale %.1f".format(
        d.drawDistanceMeters,
        if (d.firstPersonAvatarVisible) "visible" else "hidden",
        formatViewerModeOffset(d.cameraOffsetRearView),
        d.cameraOffsetScale,
    )
}

/** The first-run line: the onboarding note while it is a first run, the settled line after. */
fun formatFirstRunLine(firstRun: Boolean): String = if (firstRun) {
    "First run — welcome. Simplified mode hides Messages, Friends and Groups until you switch to Extended."
} else {
    "First run done — this install has logged in before."
}

/**
 * The grid first-login line: the grid's "first login ever for this
 * account", NOT the install first-run flag above. Null means the grid
 * did not send `first_login` (OpenSim does not) — shown as such, never
 * guessed.
 */
fun formatFirstLoginLine(firstLogin: Boolean?): String = when (firstLogin) {
    true -> "Grid first login: yes — first login ever for this account."
    false -> "Grid first login: no — this account has logged in before."
    null -> "Grid first login: not sent by this grid (OpenSim does not send first_login)."
}
