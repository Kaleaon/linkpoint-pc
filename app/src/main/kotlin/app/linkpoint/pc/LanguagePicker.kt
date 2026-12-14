package app.linkpoint.pc

import app.linkpoint.base.systemLanguage
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.i18n.StringsTable
import java.io.File

/**
 * Bridge-app U-63 piece (mirror cycle 24): i18n — English / French /
 * Japanese UI, on the core surface landed in linkpoint-base (U-63,
 * b72d1104, record 765ee1ff). Design §14 U-63.
 *
 * What U-63 is (core): a hand-rolled core strings table (346 keys,
 * en/fr/ja complete, variable parity asserted by the generator),
 * the language preference (`# linkpoint-language-preference v1`,
 * stored catalogue code, `"default"` = system language), the
 * resolve ladder (exact → parent → same-language region → English;
 * zh-CN → zh-Hans, zh-TW → zh-Hant, pt-PT reads pt-BR, no/nn → nb),
 * the grid code (first subtag), the UpdateAgentLanguage cap POST
 * (`{language, language_is_public}`), and the cache-purge flag
 * (EXT-8308). French and Japanese are hand-written first-pass
 * (D63.5) — shells consume them, never re-translate or "fix" them;
 * native-speaker review is owed, not this cycle's to do.
 *
 * What this file is:
 * - The picker model (spec-equivalent of the Preferences language
 *   picker): one row per shipped catalogue plus the "System default"
 *   row, labels from [LanguageResolver.nativeName] (Aurora's
 *   convention: `日本語 (ja)` — never a display name as the stored
 *   value; the stored value is always the catalogue code).
 * - The shell-owned per-account store (the D56.5/D59.6 pattern):
 *   a dedicated file per account next to the app, carrying the
 *   core's `# linkpoint-language-preference v1` format verbatim —
 *   the core owns the format, the shell owns the path. Missing or
 *   corrupt reads fail safe to the core default (system language,
 *   public, no purge pending); an unknown `language` code is kept
 *   verbatim by the core parse and resolves to English.
 * - The preference-change path, as pure helpers the selftest pins:
 *   the cap POST body shape ([agentLanguagePostBody] — the exact
 *   two keys the core's `updateAgentLanguage()` POSTs, grid code
 *   first subtag), the purge condition
 *   ([languageChangeNeedsPurge] — the core sets the flag only when
 *   the resolved language actually changes), and the public-only
 *   re-POST decision ([languageApplyNeedsRepost] — the core posts
 *   only on a resolved-language change, so after a public-only flip
 *   the shell calls `updateAgentLanguage()` itself, D-U63-C4;
 *   mirror cycle 27 closes the K-LANG-9 / O-U63-C6 bridge gap).
 *   The live call itself is the core's: the bridge calls
 *   `session.updateLanguagePreference(pref)` on Apply and the core
 *   launches the POST; the bridge never POSTs to the cap itself —
 *   except the re-POST, which is a call to the core's
 *   `updateAgentLanguage()`, not a POST of its own.
 * - The WinUI .resw catalogue position: the generated files under
 *   `winui/Strings/<lang>/Resources.resw` (en/fr/ja, one
 *   `Resources.resw` per catalogue code) and the generator
 *   `winui/generate_resw.py`, which reads the core inventory
 *   ([app.linkpoint.core.i18n.StringKeys.ALL] for en,
 *   [StringsTable] FR/JA maps for fr/ja) and emits the .resw XML.
 *   The .resw files are GENERATED, never hand-edited; fr/ja are
 *   consumed verbatim from the core (no re-translation); `{name}`
 *   placeholders pass through untouched; values are XML-escaped.
 *   Regeneration is the rule when the core inventory grows (a
 *   German catalogue joins by being added to the available set,
 *   with no code change in the resolver — same here: add the
 *   folder, regenerate).
 *
 * What this file is NOT — the honest gaps, stated plainly:
 * - NOT a retranslation of the bridge window. The bridge's own
 *   Swing labels stay English: this piece sets the preference the
 *   core and the future WinUI shell use, and the core renders its
 *   own strings through `t()` in the resolved language. Nothing
 *   here claims the bridge chrome is translated (see
 *   [LANGUAGE_HONEST_LINE]).
 * - NOT the WinUI 3 panel. WinUI 3 is M3 spec-only; the .resw
 *   catalogue is the position the WinUI shell generates from, and
 *   the bridge picker is the parity reference the WinUI Settings ·
 *   4030 LANGUAGE section translates later. No MSVC/WinUI compile
 *   exists here — the .resw files are XML-validated by the
 *   generator's checker only (see winui/README.md).
 * - NOT a cache purge. The bridge holds no persistent
 *   inventory-name cache (0 `inventory.*cache` hits in pc-seed —
 *   inventory is fetched fresh each session), so on startup a set
 *   purge flag is cleared via `markLanguageCachePurged()` with
 *   nothing to purge. The WinUI shell performs the real purge when
 *   it lands its own inventory-name cache (EXT-8308); the flag
 *   survives in the per-account file until a shell clears it.
 * - NOT per-shell catalogues beyond the .resw position:
 *   appearance-parameter names, EventQueue error strings and
 *   German are the core's follow-ups, not this cycle's.
 *
 * No open item is decided here: the WinUI .resw folder naming
 * (catalogue codes en/fr/ja, not en-US/fr-FR/ja-JP) is this
 * file's position, recorded so the WinUI shell can confirm or
 * correct it when the project lands — the generator is the only
 * place that knows the mapping.
 */

/** The picker rows, in display order: System default first, then the shipped catalogues. */
fun languagePickerOptions(
    systemLang: String = systemLanguage(),
    uiLang: String = PcLocale.currentLanguage,
): List<LanguagePickerOption> {
    val resolved = LanguageResolver.resolve(LanguagePreference.DEFAULT_CODE, systemLang)
    val rows = ArrayList<LanguagePickerOption>(LanguageResolver.SUPPORTED.size + 1)
    rows += LanguagePickerOption(
        LanguagePreference.DEFAULT_CODE,
        pcFmt("pc.language.system_default", LanguageResolver.nativeName(resolved), lang = uiLang),
    )
    for (code in LanguageResolver.SUPPORTED) {
        rows += LanguagePickerOption(code, LanguageResolver.nativeName(code))
    }
    return rows
}

/** One picker row: the stored catalogue code and its display label. The code is what is stored, never the label. */
data class LanguagePickerOption(val code: String, val label: String)

/** The stored code for the picker's selected row (labels never leak into the store). */
fun languageCodeForPickerLabel(options: List<LanguagePickerOption>, label: String): String =
    options.firstOrNull { it.label == label }?.code ?: LanguagePreference.DEFAULT_CODE

/** The picker row index for a stored preference code (unknown codes fall back to the System default row). */
fun pickerIndexForPreference(options: List<LanguagePickerOption>, preference: LanguagePreference): Int {
    val idx = options.indexOfFirst { it.code == preference.language }
    return if (idx >= 0) idx else 0
}

/**
 * The UpdateAgentLanguage cap POST body (U-63, official viewer's
 * `LLAgentLanguage::update`): `{language, language_is_public}`
 * where `language` is the grid code (first subtag) of the resolved
 * language. Pure — mirrors the body the core's
 * `ViewerSession.updateAgentLanguage()` builds, so the selftest can
 * pin the shape without a live session. The bridge never POSTs this
 * itself; the core does, after login / region change / preference
 * change. Returns false from the core when the region does not
 * offer the cap or the POST fails — the grid keeps the last language
 * either way; a failed POST is silent by design. (The old KDoc line
 * "OpenSim 0.9.3.0 does not" was stale — the U-63 live leg proved
 * OpenSim 0.9.3.0 DOES offer `UpdateAgentLanguage` once requested;
 * K-LANG-3. The same stale sentence still stands in the core's
 * `ViewerSession.kt:2222–2223` KDoc — the base-seed fix, not this
 * file's.)
 */
fun agentLanguagePostBody(resolvedLanguage: String, languageIsPublic: Boolean): Map<String, Any?> =
    mapOf(
        "language" to LanguageResolver.gridCode(resolvedLanguage),
        "language_is_public" to languageIsPublic,
    )

/**
 * Whether a language change sets the cache-purge flag (EXT-8308):
 * only when the RESOLVED language actually changes — picking a
 * different code that resolves to the same catalogue (e.g. `fr`
 * while the system is already `fr-FR`) sets no flag. Pure — mirrors
 * the core's `updateLanguagePreference` condition.
 */
fun languageChangeNeedsPurge(oldResolved: String, newResolved: String): Boolean =
    newResolved != oldResolved

/**
 * Whether the shell must force a re-POST of the agent language after
 * an Apply (D-U63-C4, spec §5 step 4): the core's
 * `updateLanguagePreference` launches the `UpdateAgentLanguage` POST
 * only when the RESOLVED language changes, so a flip of
 * `language_is_public` alone never reaches the grid unless the shell
 * calls `updateAgentLanguage()` itself. True exactly when the
 * resolved language is unchanged but the public flag changed.
 * Pure — mirrors the core's condition; covered by --selftest (T10).
 * Mirror cycle 27 closes the K-LANG-9 / O-U63-C6 bridge gap: before
 * this cycle the bridge never re-POSTed on a public-only flip.
 */
fun languageApplyNeedsRepost(
    oldPreference: LanguagePreference,
    newPreference: LanguagePreference,
    systemLang: String,
): Boolean {
    val oldResolved = LanguageResolver.resolve(oldPreference.language, systemLang)
    val newResolved = LanguageResolver.resolve(newPreference.language, systemLang)
    return newResolved == oldResolved && newPreference.languageIsPublic != oldPreference.languageIsPublic
}

/**
 * The status line's grid half (spec §3, K-LANG-5): with a live
 * session the core launches the POST on a resolved-language change
 * (and the re-POST on a public-only flip), so the grid is told now;
 * pre-login there is no session to tell, so the grid is told when
 * you connect. Pure; covered by --selftest (T11/T12).
 */
fun languageStatusGridLine(inSession: Boolean, lang: String = PcLocale.currentLanguage): String =
    pcStr(if (inSession) "pc.language.grid_now" else "pc.language.grid_on_connect", lang)

/** The purge-pending line (spec §3, D-LANG-6): shown only while the purge flag reads 1, never claiming a purge happened. */
const val LANGUAGE_PURGE_LINE = "Names will re-translate on next start."

/** Localized purge-pending line. */
fun languagePurgeLine(lang: String = PcLocale.currentLanguage): String =
    pcStr("pc.language.purge_line", lang)

/** The Settings section's plain-language description (English default). */
const val LANGUAGE_HONEST_LINE =
    "Choose the display language for Linkpoint. Changes take effect immediately."

/** Localized Settings section description. */
fun languageHonestLine(lang: String = PcLocale.currentLanguage): String =
    pcStr("pc.language.honest_line", lang)

/** The Settings section's plain-language scope line (English default). */
const val LANGUAGE_SCOPE_LINE =
    "Saved for this account and shared with the grid when you connect."

/** Localized Settings section scope line. */
fun languageScopeLine(lang: String = PcLocale.currentLanguage): String =
    pcStr("pc.language.scope_line", lang)

/** The WinUI .resw catalogue home, relative to the repo root. */
const val RESW_DIR = "winui/Strings"

/** The .resw file name in each language folder (the standard WinUI/UWP layout). */
const val RESW_FILE_NAME = "Resources.resw"

/** The generator that produces the .resw files from the core inventory (never hand-edit the outputs). */
const val RESW_GENERATOR = "winui/generate_resw.py"

/**
 * The account slug a per-account file is scoped by: grid key +
 * login name, lowered, with anything outside `[a-z0-9._-]` folded
 * to `-`. A blank name is "unknown" — an identity-bound preference
 * is never silently shared per-machine. The same folding rule the
 * recording-consent and camera-preset stores use. Pure; covered by
 * --selftest.
 */
fun languagePreferenceSlug(gridKey: String, username: String): String {
    val name = username.trim().ifEmpty { "unknown" }
    val raw = "${gridKey.trim()}-$name".lowercase()
    val folded = raw.map { c -> if (c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') c else '-' }
        .joinToString("")
    val collapsed = folded.replace(Regex("-+"), "-").trim('-', '.')
    return collapsed.ifEmpty { "unknown" }
}

/**
 * The shell's per-account language-preference file, next to the app
 * (the same home AppConfig, MacroStore and CameraPresetStore use).
 * The file carries the core's `# linkpoint-language-preference v1`
 * format verbatim — the core owns the format (parse/serialize),
 * the shell owns the path.
 */
object LanguagePreferenceStore {
    const val FILE_PREFIX = "linkpoint-language-preference-"
    const val FILE_SUFFIX = ".txt"

    private fun appDir(): File = File(System.getProperty("user.dir"))

    fun settingsFile(gridKey: String, username: String, dir: File = appDir()): File =
        File(dir, FILE_PREFIX + languagePreferenceSlug(gridKey, username) + FILE_SUFFIX)

    /** The raw file text for `session.loadLanguagePreference` (null when the file is missing/unreadable — the core then loads defaults). */
    fun readText(gridKey: String, username: String, dir: File = appDir()): String? =
        runCatching { settingsFile(gridKey, username, dir).readText() }.getOrNull()

    /** Missing or unreadable settings fail safe to the core default (system language, public, no purge pending). No file is created by a load. */
    fun loadPreference(gridKey: String, username: String, dir: File = appDir()): LanguagePreference {
        val text = readText(gridKey, username, dir) ?: return LanguagePreference.DEFAULT
        return LanguagePreference.parse(text)
    }

    fun savePreference(preference: LanguagePreference, gridKey: String, username: String, dir: File = appDir()) {
        runCatching { AtomicFiles.writeText(settingsFile(gridKey, username, dir), preference.serialize()) }
    }
}
