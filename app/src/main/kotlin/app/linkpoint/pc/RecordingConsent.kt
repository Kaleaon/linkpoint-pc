package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.render.RenderDecision
import java.io.File

/**
 * Bridge-app U-67 piece (mirror cycle 22): the recording-consent
 * privacy flag, per hidden_files/u67-recording-consent-spec.md
 * (Session 178, §§0–14).
 *
 * What U-67 is (spec §0): WolfViewer's "Don't include me in other
 * people's recordings" — a privacy preference; viewers that honour
 * it show a grey shape instead of the resident, the recorder is told
 * how many nearby people opted out (a count, never names), and your
 * own screen still shows everyone.
 *
 * What this file is:
 * - The polarity mapping (spec §2.1 D-U67-4): the toggle is framed
 *   as the opt-out ("Don't include me"), the action and the stored
 *   key as consent (`recording_consent`). The mapping lives in
 *   exactly these two functions — never an inline `!` at a call
 *   site. Default OFF in toggle terms = consent TRUE (K-U67-3: the
 *   inverted reading would grey every Linkpoint user out of every
 *   other Linkpoint user's recordings on first run).
 * - The shell-owned per-account store (spec §2.1 D-U67-5): a
 *   dedicated file per account next to the app, carrying the key
 *   `recording_consent`. Missing or corrupt reads fail safe to the
 *   default TRUE — a corrupt file must never silently opt the user
 *   out of other people's recordings.
 * - The bridge-side session flag ([RecordingConsentSession]): the
 *   in-memory flag the shell sets at login from the stored value,
 *   once, always, even when it is the default true (spec §2.2),
 *   and clears on logout (T17). The `transcriptConsent` shape —
 *   a plain var the shell sets, the core enforces at the point of
 *   use — with one honest difference spelled out below.
 * - The nearby ride-home (spec §3): the per-avatar consent map
 *   over the nearby snapshot — the self row only on SL/OpenSim
 *   (D-U67-9), every other row unknown (absent, never fabricated,
 *   D-U67-8).
 * - The recorder count pill + the verbatim honest-limit sentence
 *   (spec §4): a count over known flags only, never names (T15).
 * - The grey-shape rule (spec §5): the capture-mode override on
 *   the render decision — mute-list HIDDEN first, never self, name
 *   tag suppressed in the capture frame only, chat bubbles stay.
 *
 * What this file is NOT — the honest gaps, stated plainly:
 * - NOT the core push. The base has NO U-67 half yet: 0
 *   `recordingConsent` / `recording_consent` hits anywhere in
 *   base-seed src (verified this cycle), `lp_set_recording_consent`
 *   does not exist, `NearbyAvatar` carries no consent field
 *   (K-U67-8), and `JellyReason` has no `RECORDING_OPT_OUT` yet
 *   (spec §5). So there is no core session flag to push to and no
 *   C-ABI action to call — the once-per-login push lands in the
 *   bridge's own session flag, and the core push is pending the
 *   B8.17 claim, NOT faked. Freeze 152 stands; 0 new C-ABI names
 *   from this piece (spec §7).
 * - NOT a live recording leg. The bridge has no recorder and no
 *   capture mode (U-73 does not exist yet), so the count pill is
 *   implemented and gated on [isCountPillVisible] — it shows
 *   nothing until a recorder arms (spec §4 D-U67-10) — and the
 *   capture-mode override is the pure decision function below;
 *   the bridge calls no `renderDecisionFor` today (0 usages in
 *   pc-seed), so the Filament-view application is the U-73
 *   capture piece's, not this file's. No live recording leg is
 *   claimed (T19 is scripted vectors only).
 * - NOT the WinUI 3 panel. WinUI 3 is M3 spec-only per spec §8 —
 *   its M2 position is visible-but-disabled with the honest line
 *   "Recording consent arrives with the U-67 core." and no file
 *   written (D-U67-6). The bridge is the parity reference, not a
 *   second panel: one Settings PRIVACY section lives in
 *   SessionWindow, and the WinUI shell translates it at the voice
 *   milestone.
 * - NOT a distribution channel. The flag never travels to the grid
 *   in v1 (D-U67-7): no outbound send on toggle, login, or region
 *   crossing. On SL/OpenSim there is no account service that
 *   accepts it, and v1 records that honestly instead of faking a
 *   sync. The count on SL today can only ever be 0 or 1 (the self
 *   row — D-U67-11); the UI must not imply it counts the room.
 * - NOT a voice control (T9): the flag never mutes voice, never
 *   gates the voice engine, never appears in the voice UI. NOT a
 *   chat-history control (K-U67-9): `transcriptConsent` is a
 *   different consent with a different store — never merged.
 * - NOT a person-row surface (D-U67-1): the flag is never shown
 *   against a named avatar — no RADAR badge, no Friends column,
 *   no chat header, no profile row. Only the recorder's aggregate
 *   count, which names no one, and nothing about the flag is
 *   logged with identity beyond what the nearby snapshot already
 *   carries (spec §6.7).
 *
 * No open item from spec §12 is decided here (O-U67-1–O-U67-8):
 * the carrier standard, the nearby field name + polarity, the
 * settings key name, and the grey4 exact value are the B8.17
 * claim's to pin. This file RECOMMENDS `recording_consent` for
 * both the field and the key, matching the frozen action name
 * (spec §2.1), and the claim governs if it pins otherwise.
 */

/** The stored key (spec §2.1; claim pins per O-U67-3 — this is the recommendation). */
const val RECORDING_CONSENT_KEY = "recording_consent"

/** The stored value's default: consent to be recorded is GIVEN by default (K-U67-3). */
const val RECORDING_CONSENT_DEFAULT = true

/** The Settings scope line (spec §2): always visible under the toggle. */
const val RECORDING_CONSENT_SCOPE_LINE =
    "Other Linkpoint viewers that honour this show a grey shape instead of you in their recordings. " +
        "Screen-recording programs outside the viewer can't be stopped."

/** The recorder UI's honest-limit sentence (spec §4, T20): verbatim, byte-identical to the WolfViewer release-notes sentence. */
const val RECORDING_HONEST_LIMIT_SENTENCE = "Other screen-recording programs can't be stopped."

/**
 * The toggle → stored consent mapping (spec §2.1 D-U67-4): the toggle
 * is the opt-out, the stored value is the consent. ON (opted out) ⇔
 * `false`; OFF (default) ⇔ `true`. Pure; covered by --selftest.
 */
fun consentFromToggle(optedOut: Boolean): Boolean = !optedOut

/** The stored consent → toggle mapping: consent `false` (opted out) ⇔ toggle ON. Pure; covered by --selftest. */
fun toggleFromConsent(consent: Boolean): Boolean = !consent

/**
 * The account slug a per-account file is scoped by (spec §2.1
 * D-U67-5): grid key + login name, lowered, with anything outside
 * `[a-z0-9._-]` folded to `-`. A blank name is "unknown" — an
 * identity-bound preference is never silently shared per-machine.
 * Pure; covered by --selftest.
 */
fun recordingConsentSlug(gridKey: String, username: String): String {
    val name = username.trim().ifEmpty { "unknown" }
    val raw = "${gridKey.trim()}-$name".lowercase()
    val folded = raw.map { c -> if (c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') c else '-' }
        .joinToString("")
    val collapsed = folded.replace(Regex("-+"), "-").trim('-', '.')
    return collapsed.ifEmpty { "unknown" }
}

/**
 * Parse one settings-file text into the stored consent. The key is
 * looked up by name; a missing key, an unreadable value, or a file
 * with no key at all reads as the default TRUE — the fail-safe
 * direction (a corrupt file must never silently opt the user out).
 * Pure; covered by --selftest.
 */
fun parseRecordingConsent(text: String): Boolean {
    for (line in text.lines()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
        val eq = trimmed.indexOf('=')
        if (eq < 0) continue
        if (trimmed.substring(0, eq).trim() != RECORDING_CONSENT_KEY) continue
        return when (trimmed.substring(eq + 1).trim().lowercase()) {
            "false" -> false
            "true" -> true
            else -> RECORDING_CONSENT_DEFAULT
        }
    }
    return RECORDING_CONSENT_DEFAULT
}

/**
 * The shell's per-account recording-consent file, next to the app
 * (the same home AppConfig, MacroStore and CameraPresetStore use).
 * The file carries the key `recording_consent` under a
 * `# linkpoint-recording-consent v1` header — the shell owns the
 * format until the B8.17 claim pins the core's (O-U67-3); the shape
 * mirrors the core's `# linkpoint-*-settings v1` files so the core
 * can adopt it verbatim.
 */
object RecordingConsentStore {
    const val FILE_PREFIX = "linkpoint-recording-consent-"
    const val FILE_SUFFIX = ".txt"
    const val FORMAT_HEADER = "# linkpoint-recording-consent v1"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + recordingConsentSlug(gridKey, username) + FILE_SUFFIX)

    /** Missing or unreadable settings fail safe to the default (consent TRUE). No file is created by a load (T1). */
    fun loadConsent(gridKey: String, username: String, dir: File = appDir()): Boolean {
        val text = runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()
            ?: return RECORDING_CONSENT_DEFAULT
        return parseRecordingConsent(text)
    }

    fun saveConsent(consent: Boolean, gridKey: String, username: String, dir: File = appDir()) {
        runCatching {
            AtomicFiles.writeText(settingsFile(gridKey, username, dir),
                "$FORMAT_HEADER\n$RECORDING_CONSENT_KEY=$consent\n",
            )
        }
    }
}

/**
 * The bridge-side session flag (spec §2.2): the in-memory consent
 * the shell pushes once at login from the stored value and clears
 * on logout (T17). The store key persists — the next login re-pushes
 * it (T5). This is the `transcriptConsent` shape with the core half
 * pending: until B8.17 lands there is no core flag for this holder
 * to hand to, so the holder IS the session flag for now — the count
 * pill and the capture decision read it, and the core push is added
 * at the claim, not faked here.
 */
class RecordingConsentSession {
    /** The session's consent; the default TRUE until the login push applies the stored value. */
    var consent: Boolean = RECORDING_CONSENT_DEFAULT
        private set

    /** The once-per-login push (spec §2.2): always applied, even when the stored value is the default TRUE. */
    fun apply(value: Boolean) {
        consent = value
    }

    /** Logout / disconnect: the session flag is cleared with the session (T17). The store key persists. */
    fun clear() {
        consent = RECORDING_CONSENT_DEFAULT
    }
}

/**
 * The nearby ride-home (spec §3): each nearby avatar's known
 * consent, keyed by id. On SL/OpenSim the self row carries the
 * session flag and every other row is null — unknown, never
 * fabricated (D-U67-8/9). The map is rebuilt from each nearby
 * snapshot; no new event kind, no poll beyond the existing
 * snapshot cadence. Pure; covered by --selftest.
 */
fun nearbyRecordingConsents(
    nearby: List<NearbyAvatar>,
    selfId: Uuid?,
    selfConsent: Boolean,
): Map<Uuid, Boolean?> {
    val out = HashMap<Uuid, Boolean?>()
    for (avatar in nearby) {
        out[avatar.id] = if (avatar.id == selfId) selfConsent else null
    }
    return out
}

/** The opted-out count over known flags only (spec §4): rows with `recording_consent == false`. Absent rows never count; `true` rows never count. Pure; covered by --selftest. */
fun countOptedOut(consents: Map<Uuid, Boolean?>): Int = consents.values.count { it == false }

/** The count pill's text (spec §4): a count, never names (T15). Pure; covered by --selftest. */
fun optedOutCountLabel(count: Int): String = "$count opted out nearby"

/**
 * Whether the count pill is shown (spec §4 D-U67-10): only while a
 * recorder is armed or running. The bridge has no recorder yet
 * (U-73), so this is false today and the pill stays hidden — the
 * wiring exists so the U-73 capture piece only flips the armed
 * flag. Pure; covered by --selftest.
 */
fun isCountPillVisible(recordingArmed: Boolean): Boolean = recordingArmed

/**
 * The capture-mode override on the render decision (spec §5
 * D-U67-12): while a recording is running, the shell asks for each
 * nearby avatar's decision with a capture-mode flag. Ordered:
 * mute-list HIDDEN first (a blocked avatar is invisible, never a
 * jelly — `decideRender` D57.1), then the capture-mode opt-out →
 * SILHOUETTE, then the live decision. It does NOT beat HIDDEN and
 * it does NOT apply to self (D-U67-13). Unknown renders normally
 * (D-U67-8). The `isMuted` input is the caller's mute-list lookup
 * (`session.muteStore`); the live view never calls this function —
 * your own screen still shows everyone. Pure; covered by --selftest.
 *
 * The `JellyReason.RECORDING_OPT_OUT` reason (spec §5) is the base
 * half's to add — the base has no such reason yet, and this
 * function returns the existing [RenderDecision.SILHOUETTE]
 * outcome, which needs no new render outcome.
 */
fun captureRenderDecision(
    live: RenderDecision,
    isSelf: Boolean,
    isMuted: Boolean,
    consent: Boolean?,
): RenderDecision {
    if (isMuted) return RenderDecision.HIDDEN
    if (isSelf) return live
    if (consent == false) return RenderDecision.SILHOUETTE
    return live
}

/**
 * Whether an avatar's name tag is visible in the captured frame
 * (spec §5 D-U67-15): suppressed in the capture frame only, for an
 * opted-out avatar that is not self. The live view's name tags are
 * ALWAYS visible — this function is never consulted for the live
 * view (abuse-report visibility). Chat bubbles are NOT suppressed
 * — they are chat content, not identity — so there is no bubble
 * function here at all: nothing in this file can hide one (T11).
 * Pure; covered by --selftest.
 */
fun captureNameTagVisible(isSelf: Boolean, consent: Boolean?): Boolean = isSelf || consent != false
