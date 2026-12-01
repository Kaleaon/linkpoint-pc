package app.linkpoint.pc

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.scene.CameraState
import app.linkpoint.core.scene.DirectorFormat
import app.linkpoint.core.scene.DirectorKeyframe
import app.linkpoint.core.scene.DirectorPersistence
import app.linkpoint.core.scene.DirectorPlaybackMachine
import app.linkpoint.core.scene.DirectorTrack
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import java.io.File
import kotlin.math.exp

/**
 * Bridge-app U-66 piece (mirror cycle 33): Director — the keyframed
 * machinima camera. The pure model, the per-account track store, the
 * editor helpers, and the WinUI 3 position, per
 * hidden_files/u66-director-spec.md (Session 177, §§0–19).
 * Design §14 U-66; core half LANDED in linkpoint-base remote main
 * 63b2ca34 (local de2298c, tree ea642a77; targeted 85/85; full suite
 * 1427 run, 86 failures — all the known scripted-handshake 30 s flake
 * at enterSimulator:1035, zero U-66 failures; konanc linux_x64 clean).
 *
 * What U-66 is (spec §0): Aurora 0.9.10's Director (PR #3815) — a
 * camera track + recorder: keyframed paths (Catmull-Rom / straight),
 * a pace model (per-segment durations, even speed, stop holds), a
 * lock that steers rotation onto an avatar joint / object, picture
 * formats + rule of thirds, isolation + green screen, and a recorder
 * seam the shell encodes through a user-supplied ffmpeg. The core
 * owns the track model, sampler, pace model, playback machine, lock
 * resolver, RLVa gate hook, recorder frame clock, and the
 * `linkpoint-director` v1 LLSD format. This file is the bridge side:
 * the per-account track store (shell owns the file, core owns the
 * format — D66.5, the `linkpoint-pose` precedent), the undo/redo
 * history, the format-bar + playback-clock + lock-smoothing math,
 * the ffmpeg-path validation (never executed), and the editor's
 * pure helpers. The window + timeline strip live in
 * DirectorEditor.kt; the DIRECTOR header button + 3D-view drive
 * live in Main.kt.
 *
 * WinUI 3 position (spec-only — no WinUI 3 is compiled here, as with
 * U-59/U-60): the Director window + timeline strip are a WinUI 3
 * child Window + a strip docked above the session window's bottom
 * bar, opened by a DIRECTOR button in the session window's header
 * action row beside CAMERA and LIGHTS (spec §1; pointer applied to
 * session-window-spec.md §3 by Session 177). M2-live in the bridge:
 * track editing + keyframe capture from the camera state of record +
 * playback driving the state of record + pace/lock editing + undo/redo
 * + DoF/lens fields (stored, `NO RENDERER — VALUE STORED ONLY`) +
 * ffmpeg path field (editable, validated, never executed). M3-gated
 * (disabled with the honest line `NEEDS THE 3D VIEW (M3)`): in-world
 * path drawing, format bars + rule-of-thirds overlay, isolation +
 * green screen, the free camera, and RECORD. The C-ABI §13 names
 * (2 getters + 4 actions, freeze 152 → 158) are PROPOSED-ONLY —
 * the freeze stands at 152 until the Director claim takes them; this
 * piece takes 0 new C-ABI names and drives the session surface
 * directly (`ViewerSession.setDirectorTrack` /
 * `captureDirectorKeyframe` / `playDirectorTrack` /
 * `stopDirectorPlayback` / `scrubDirectorTo` /
 * `resumeDirectorPlayback` / `setDirectorLiveLock`), which is the
 * core's own session API, not a second C-ABI.
 *
 * Scope guards (survey (13), D66.1–D66.24): a local camera tool —
 * never moves the avatar, never sends the track/playback state to
 * the grid, never shows another avatar's name for a lock target
 * (kind + joint only, UUIDs in the file, never rendered). Recording
 * is local capture only; ffmpeg is user-supplied, never shipped,
 * never downloaded by the viewer (spec §10, D-U66-8). U-72 (replay)
 * is separate — do not build it here; the playback clock is reusable
 * by it, not re-implemented there.
 */

// ---- Format bars (spec §7, T6) --------------------------------------------

/** The letterbox/pillarbox geometry for a picture format on a viewport. */
data class FormatBars(
    /** "LETTERBOX" (bars top/bottom) or "PILLARBOX" (bars left/right) or "NONE". */
    val kind: String,
    /** The content width in px (the viewport width for letterbox/none). */
    val contentWidth: Double,
    /** The content height in px (the viewport height for pillarbox/none). */
    val contentHeight: Double,
    /** The bar size in px on each side (0 for NONE). */
    val barPx: Double,
)

/**
 * The bar geometry for [format] on a [viewportWidth] × [viewportHeight]
 * viewport, computed from the sizes at draw time, never hardcoded
 * (spec §7). T6 at 1920×1080: 16:9 no bars; 1.85:1 bars 21.1 px;
 * 2:1 bars 60.0; 2.39:1 bars 138.3; 4:3 pillars 240.0; 1:1 pillars
 * 420.0; 9:16 pillars 656.25 (the spec's T6 "656.2" is 0.05 short —
 * (1920 − 607.5) / 2 = 656.25 — the formula rules, K-U66-9).
 */
fun formatBars(format: DirectorFormat, viewportWidth: Double, viewportHeight: Double): FormatBars {
    val viewportAspect = viewportWidth / viewportHeight
    return if (format.aspect >= viewportAspect) {
        val contentHeight = viewportWidth / format.aspect
        val bar = (viewportHeight - contentHeight) / 2.0
        if (bar <= 0.0) FormatBars("NONE", viewportWidth, viewportHeight, 0.0)
        else FormatBars("LETTERBOX", viewportWidth, contentHeight, bar)
    } else {
        val contentWidth = viewportHeight * format.aspect
        val bar = (viewportWidth - contentWidth) / 2.0
        if (bar <= 0.0) FormatBars("NONE", viewportWidth, viewportHeight, 0.0)
        else FormatBars("PILLARBOX", contentWidth, viewportHeight, bar)
    }
}

/** The computed format label the M2 window shows (spec §7): aspect + bar geometry as text, never a drawn overlay. */
fun formatBarsLabel(format: DirectorFormat, viewportWidth: Int, viewportHeight: Int): String {
    val bars = formatBars(format, viewportWidth.toDouble(), viewportHeight.toDouble())
    return when (bars.kind) {
        "NONE" -> "${format.label} — NO BARS AT ${viewportWidth}×$viewportHeight"
        "LETTERBOX" -> "${format.label} — BARS ${bars.barPx.toInt()} px TOP/BOTTOM AT ${viewportWidth}×$viewportHeight"
        else -> "${format.label} — BARS ${bars.barPx.toInt()} px LEFT/RIGHT AT ${viewportWidth}×$viewportHeight"
    }
}

// ---- Playback clock + lock smoothing (spec §9/§6, T7/T9) ------------------

/** The wall-clock length of a play: start delay + track + end hold (spec §9, T7: a 9 s track plays 2 + 9 + 1 = 12 s). */
fun directorWallClockMs(trackSeconds: Double): Long =
    DirectorPlaybackMachine.DEFAULT_START_DELAY_MS + (trackSeconds * 1000.0).toLong() + DirectorPlaybackMachine.END_HOLD_MS

/**
 * The per-frame exponential lock factor (spec §6.2, T9): 1 − exp(−dt/τ)
 * with τ = 0.15 s — 0.105160683 at 60 fps. 1.0 for dance steps (the
 * lock snaps per step) and with reduce_motion (the U-74 follow-up);
 * the core owns the dancing/reduce-motion branches, this is the
 * arithmetic the editor + selftest pin.
 */
fun lockSmoothingFactor(dtSeconds: Double): Double =
    1.0 - exp(-dtSeconds / DirectorPlaybackMachine.LOCK_SMOOTHING_SECONDS)

/** The roll quaternion about the view-forward axis (spec §3.2, T12): roll 15° about +X is (x, w) = (0.130526192, 0.991444861). */
fun rollQuaternion(rollRadians: Float): Quat = Quat.aroundAxis(Vec3(1f, 0f, 0f), rollRadians)

// ---- Capture (D66.16) -------------------------------------------------------

/**
 * The captured keyframe as a U-65 CmdLine `pos|focus|roll` spec (the
 * capture operation shared with `cpcampos` / `pstcampos`): the focus
 * is the view at [focusDistance] metres, the roll is the keyframe
 * rotation's roll around the view axis. The editor shows this spec
 * string for a capture; the session captures through
 * [DirectorKeyframe.fromCameraState] directly.
 */
fun captureCameraSpec(state: CameraState, focusDistance: Float = 10f): String =
    DirectorKeyframe.fromCameraState(state, 0.0).toCameraSpec(focusDistance)

// ---- Undo/redo (spec §11, T13) --------------------------------------------

/**
 * The track-edit history (spec §11): undo/redo of track changes, 100
 * steps, a whole drag one step. Each step stores the pre-edit track
 * (the track is the undo unit); undo/redo never touches the live
 * camera. After 101 edits the stack holds edits 2..101 (T13).
 */
class DirectorHistory {
    private val undoStack = ArrayDeque<DirectorTrack>()
    private val redoStack = ArrayDeque<DirectorTrack>()

    /** The number of undoable steps. */
    val undoSize: Int get() = undoStack.size

    /** The number of redoable steps. */
    val redoSize: Int get() = redoStack.size

    /** Pushes the pre-edit [track] before an edit (a whole drag pushes once); a new edit clears the redo stack. */
    fun push(track: DirectorTrack) {
        undoStack.addLast(track)
        while (undoStack.size > MAX_STEPS) undoStack.removeFirst()
        redoStack.clear()
    }

    /** Undoes one step: returns the track to restore, or null when there is nothing to undo. */
    fun undo(current: DirectorTrack): DirectorTrack? {
        val prev = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(current)
        return prev
    }

    /** Redoes one step: returns the track to restore, or null when there is nothing to redo. */
    fun redo(current: DirectorTrack): DirectorTrack? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(current)
        return next
    }

    /** Clears both stacks (track switch / load). */
    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    companion object {
        /** The history cap (spec §11, T13). */
        const val MAX_STEPS: Int = 100
    }
}

// ---- Recording seam (spec §10) ---------------------------------------------

/**
 * The proposed recording destination (spec §10, O-U66-1): `<Videos>\
 * Linkpoint Viewer` (Aurora parity) — PROPOSED, not decided; Joe /
 * design can rename. The bridge resolves it under the user's Videos
 * folder; nothing is written there until a recorder exists.
 */
fun directorRecordDestination(): File =
    File(File(System.getProperty("user.home")), "Videos${File.separator}Linkpoint Viewer")

/** The ffmpeg binary name on this OS (the bridge ships on Windows; the sandbox runs on Linux — the name follows the OS, never a guess). */
fun ffmpegBinaryName(): String =
    if (System.getProperty("os.name").lowercase().contains("win")) "ffmpeg.exe" else "ffmpeg"

/**
 * Resolves the ffmpeg to film with (spec §10): the path the user
 * configured in the Recording section first (validated — it must
 * exist and be a file — never executed here), else the first
 * `ffmpeg` on the PATH. Null when none is configured or found —
 * RECORD stays disabled with the honest line `NO FFMPEG — INSTALL
 * OR PICK ONE`. Never shipped, never downloaded by the viewer.
 */
fun resolveFfmpeg(configuredPath: String?): File? {
    val configured = configuredPath?.trim().takeIf { !it.isNullOrEmpty() }
    if (configured != null) {
        val f = File(configured)
        return if (f.isFile) f else null
    }
    val path = System.getenv("PATH") ?: return null
    val name = ffmpegBinaryName()
    for (dir in path.split(File.pathSeparator)) {
        val f = File(dir, name)
        if (f.isFile) return f
    }
    return null
}

// ---- The per-account track store (spec §11, D-U66-7) ------------------------

/**
 * The shell's per-account Director track files (spec §11, D66.5):
 * the core owns the format (`linkpoint-director` v1 LLSD via
 * [DirectorPersistence]), the shell owns the file. One file per
 * track, under `director-<account-slug>/` next to the app (the same
 * home AppConfig, MacroStore and CameraPresetStore use — the
 * `%LOCALAPPDATA%\Linkpoint\director\` home in the spec is the
 * WinUI shape; the bridge's next-to-the-app home is the bridge
 * translation). The track list is the shell's own directory listing
 * (the U-51 blacklist ruling: no C-ABI call lists tracks). Saving is
 * explicit (SAVE in the window) plus save-on-close with the dirty
 * prompt; there is no autosave. A corrupt file fails safe to "no
 * track" and is left alone — never deleted, never repaired (the
 * Omnifilter rule).
 */
object DirectorTrackStore {
    const val DIR_PREFIX = "director-"
    const val FILE_SUFFIX = ".llsd"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun tracksDir(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, DIR_PREFIX + languagePreferenceSlug(gridKey, username))

    /** The file name for a track name (the slug rule is [languagePreferenceSlug]'s folding, without the grid prefix). */
    fun trackSlug(name: String): String {
        val raw = name.trim().lowercase()
        val folded = raw.map { c -> if (c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') c else '-' }
            .joinToString("")
        val collapsed = folded.replace(Regex("-+"), "-").trim('-', '.')
        return collapsed.ifEmpty { "untitled" }
    }

    fun trackFile(trackName: String, gridKey: String, username: String, dir: File = appDir()): File =
        File(tracksDir(gridKey, username, dir), trackSlug(trackName) + FILE_SUFFIX)

    /** Lists the loadable tracks for this account (sorted by name); corrupt files are skipped, never listed. */
    fun listTracks(gridKey: String, username: String, dir: File = appDir()): List<String> {
        val d = tracksDir(gridKey, username, dir)
        if (!d.isDirectory) return emptyList()
        return d.listFiles { f -> f.isFile && f.name.endsWith(FILE_SUFFIX) }
            ?.mapNotNull { loadTrackFile(it) }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
    }

    /** Loads one track file; null when missing, unreadable, or corrupt (the caller keeps its own track). */
    fun loadTrackFile(file: File): DirectorTrack? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val record = runCatching { Llsd.parseXml(text) as? Map<String, Any?> }.getOrNull() ?: return null
        return record?.let { DirectorPersistence.loadTrack(it) }
    }

    /** Loads the named track for this account; null when missing or corrupt. */
    fun loadTrack(trackName: String, gridKey: String, username: String, dir: File = appDir()): DirectorTrack? =
        loadTrackFile(trackFile(trackName, gridKey, username, dir))

    /** Saves the track (refused when the name is blank or the track is invalid — nothing is written). Returns false on refusal / write failure. */
    fun saveTrack(track: DirectorTrack, gridKey: String, username: String, dir: File = appDir()): Boolean {
        if (track.name.isBlank() || !track.isValid()) return false
        val d = tracksDir(gridKey, username, dir)
        if (!d.isDirectory && !d.mkdirs()) return false
        val text = Llsd.toXml(DirectorPersistence.saveTrack(track))
        return runCatching { trackFile(track.name, gridKey, username, dir).writeText(text) }.isSuccess
    }

    /** Deletes the named track's file; false when there was no file. */
    fun deleteTrack(trackName: String, gridKey: String, username: String, dir: File = appDir()): Boolean =
        runCatching { trackFile(trackName, gridKey, username, dir).delete() }.getOrDefault(false)
}
