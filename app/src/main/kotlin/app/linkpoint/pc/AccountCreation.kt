package app.linkpoint.pc

import app.linkpoint.core.login.CredentialPrefill
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.JoinFlow
import java.awt.Desktop

/**
 * Bridge-app U-64 piece (mirror cycles 20 + 26): in-viewer account creation,
 * per hidden_files/u64-account-creation-spec.md (Session 175).
 *
 * Cycle 26 rewires this file to the CORE surface (linkpoint-base remote main
 * 0f915818, tree 002f389d, 2026-12-01T11:19:43Z — JoinFlow.kt +237,
 * JoinFlowTest.kt +169, suite 1291→1306, LIVE-LEG-OK vs local OpenSim).
 * The bridge no longer owns its own copy of the URL constants, the
 * system-grid gate, the SLapp parser, or the percent-decoder: every one of
 * those calls core [JoinFlow] directly, so the bridge can never drift from
 * it (G-U64-12, closed for the bridge the same way cycle 20 closed it for
 * the gate alone). What stays bridge-side is only what is genuinely shell
 * state: the [FloaterJoinAction]/[FloaterJoinEffect] mapping (the bridge's
 * own three-way null distinction — see [parseFloaterJoinUrl]), the
 * remember-name profile-store decision ([shouldRememberName]), the honest
 * no-browser lines, and the system-browser open ([openInBrowser]).
 *
 * Divergences the cycle-20 transliteration carried vs core, all corrected
 * here (each pinned by a --selftest check):
 * - D1 scheme case: core matches the `secondlife` scheme
 *   case-insensitively (URI schemes are); the bridge required exact
 *   lowercase. `SECONDlife:///app/floaterjoin/close` now parses.
 * - D2 extra segments: core ignores segments past the action word and
 *   past the join password (the official handler reads only params[1]
 *   and params[2]); the bridge rejected `join/a/b/c` and ignored
 *   `close/x`. Both now act on the action.
 * - D3 query/fragment: core strips `?...` / `#...` before matching;
 *   the bridge treated `close?x=1` as an unknown action. It now parses.
 * - D4 malformed escapes: core fails the whole parse (null) on a bad
 *   `%` escape; the bridge kept a stray `%` literal and accepted the
 *   join. A malformed join is now Rejected.
 * - D5 blank/empty credentials (core D64.3): core refuses a blank
 *   username or an empty password; the bridge checked only for an
 *   empty username, so `join/jane/` (empty password) and
 *   `join/%20/pass` (blank username) were accepted. Both are now
 *   Rejected.
 * - D6 the bridge's percent-decoder is deleted: core's `unescape`
 *   (LLURI::unescape) is the only decoder, and it is private to core
 *   — the bridge never decodes a segment itself any more.
 *
 * Forgot password (G-U64-1 CLOSED by the core landing): the URL is now
 * pinned, `http://secondlife.com/account/request.php` — `http` as
 * shipped in the official viewer's `panel_login.xml`. The bridge
 * carries the core value verbatim and does NOT upgrade it to https:
 * core carries it verbatim and a shell that prefers https owns that
 * decision; this shell takes no such decision here. FORGOT PASSWORD?
 * opens in the EXTERNAL browser (same as CREATE ACCOUNT), never in a
 * floater, behind the same system-grid gate
 * ([JoinFlow.isForgotPasswordAvailable]).
 *
 * What this file is:
 * - The LINKS-row gate (§7): CREATE ACCOUNT and FORGOT PASSWORD? are
 *   visible only on Linden system grids, via core's gate.
 * - The SLapp scheme interceptor (§4): core parses
 *   `secondlife:///app/floaterjoin/{ACTION}`; the bridge maps the
 *   result onto its own action/effect types.
 * - The ToS / T&C / Privacy sheets (§5): the three pinned URLs from
 *   core. In the bridge a sheet opens in the system browser — the
 *   bridge has no WebView2, so the WinUI 3 modal sheet (WebView2
 *   child Window, 1024×768, 0.8 dim) is spec-only for the native
 *   shell; the bridge records that in [LoginWindow]'s header note
 *   and here, and never fakes a modal.
 * - Credential prefill (§6): core's [CredentialPrefill] — the values
 *   a valid `join/...` handoff carries into the login form, and the
 *   remember-name/remember-password flags from
 *   `LLPanelLogin::setCredentialFields`. The password lives only in
 *   the form field from that moment — it is never written to
 *   [AppConfig] (which has no password field at all), never written
 *   to a profile, never logged (§4.3). Remember-password has no M2
 *   effect (K-U64-4): the flag is acknowledged and dropped.
 *
 * What this file is NOT:
 * - Not a Registration API client. There is ONE endpoint, the JoinURL
 *   web page; the legacy Registration API (`check_name` / `create_user`
 *   / `get_last_names`) is NOT the viewer path and is never built
 *   against (spec §0/§1).
 * - Not a live join leg. The bridge opens the join page in the system
 *   browser (the honest fallback — the bridge has no embedded web
 *   view), and an external browser cannot call the `secondlife://`
 *   bridge back into this app, so the `join/...` handoff has no live
 *   caller in the bridge: the user creates the account in the browser
 *   and logs in with the new credentials. The interceptor, the sheets
 *   and the prefill are implemented and selftested as the contract the
 *   WinUI WebView2 navigation handler will call; [LoginWindow] wires
 *   them to the same fields the button path uses. No agent ever
 *   attempts a live join against join.secondlife.com (spec §11.6).
 * - Zero new C-ABI names (spec §9). The login after prefill is the
 *   existing `lp_login_async` path, unchanged.
 *
 * No-log rule (spec §4.3, load-bearing): the `join` handoff carries
 * the plaintext password in the URL. Nothing in this file logs a URL
 * or any segment of one — callers log the action kind only
 * ("close", "tos", "join", …), never the URL, never the username or
 * password from it. Core's `Join.toString` and
 * `CredentialPrefill.toString` redact the password for the same
 * reason (D64.4, structural no-log).
 */

/** The line the modal shows when the join page sends a malformed handoff (spec §4.2). */
const val JOIN_REJECTED_LINE = "The account page sent a reply the viewer couldn't use."

/** The line CREATE ACCOUNT shows when this machine cannot open a browser (bridge T19). */
const val CREATE_ACCOUNT_NO_BROWSER_LINE =
    "Account creation needs a web browser, which this PC could not open."

/** The line FORGOT PASSWORD? shows when this machine cannot open a browser. */
const val FORGOT_PASSWORD_NO_BROWSER_LINE =
    "Password reset needs a web browser, which this PC could not open."

/** The result of parsing one `secondlife:///app/floaterjoin/…` URL. Pure; covered by --selftest. */
sealed interface FloaterJoinAction {
    /** `…/close` — close the modal, persist nothing. */
    object Close : FloaterJoinAction

    /** `…/tos` — open the Terms of Service sheet. */
    object Tos : FloaterJoinAction

    /** `…/tc` — open the Terms and Conditions sheet. */
    object Tc : FloaterJoinAction

    /** `…/privacy` — open the Privacy Policy sheet. */
    object Privacy : FloaterJoinAction

    /** `…/join/<username>/<password>` — prefill the login form, then close the modal. */
    data class Join(val username: String, val password: String) : FloaterJoinAction

    /** An unknown action — ignored; the modal stays open, no error line (T9). */
    object Ignored : FloaterJoinAction

    /** A malformed `join` — the honest line, modal stays open (T7/T8/T15/T16). */
    object Rejected : FloaterJoinAction

    /** Not a floaterjoin URL at all — never intercepted (T10/T11/T12). */
    object NotIntercepted : FloaterJoinAction
}

/** What the shell does with a parsed floaterjoin action. Pure; covered by --selftest. */
sealed interface FloaterJoinEffect {
    /** Open a sheet URL (ToS / T&C / Privacy) — a modal in WinUI, the system browser in the bridge. */
    data class OpenSheet(val url: String) : FloaterJoinEffect

    /**
     * Fill the login form from core's [CredentialPrefill] (password in
     * the field only), then close the modal.
     */
    data class Prefill(val prefill: CredentialPrefill) : FloaterJoinEffect

    /** Close the modal (or, in the bridge, nothing — there is no modal). Persist nothing. */
    object CloseModal : FloaterJoinEffect

    /** Do nothing: unknown action, or not a floaterjoin URL. */
    object Ignore : FloaterJoinEffect

    /** Show [JOIN_REJECTED_LINE] and stay open. */
    object Reject : FloaterJoinEffect
}

/**
 * The sheet URL for a sheet action, or null for anything that is not a
 * sheet action. The URLs are core's ([JoinFlow]); the bridge holds no
 * copy of them. Pure; covered by --selftest.
 */
fun sheetUrlFor(action: FloaterJoinAction): String? = when (action) {
    FloaterJoinAction.Tos -> JoinFlow.TERMS_OF_SERVICE_URL
    FloaterJoinAction.Tc -> JoinFlow.TERMS_AND_CONDITIONS_URL
    FloaterJoinAction.Privacy -> JoinFlow.PRIVACY_POLICY_URL
    else -> null
}

/** The shell effect for a parsed floaterjoin action. Pure; covered by --selftest. */
fun effectOf(action: FloaterJoinAction): FloaterJoinEffect = when (action) {
    FloaterJoinAction.Close -> FloaterJoinEffect.CloseModal
    FloaterJoinAction.Tos, FloaterJoinAction.Tc, FloaterJoinAction.Privacy ->
        FloaterJoinEffect.OpenSheet(sheetUrlFor(action) ?: "")
    is FloaterJoinAction.Join -> FloaterJoinEffect.Prefill(CredentialPrefill(action.username, action.password))
    FloaterJoinAction.Ignored, FloaterJoinAction.NotIntercepted -> FloaterJoinEffect.Ignore
    FloaterJoinAction.Rejected -> FloaterJoinEffect.Reject
}

/**
 * Whether the LINKS row (CREATE ACCOUNT) is shown for a grid (spec §7):
 * visible if and only if the grid's login URL is a Linden system grid.
 * This is core's gate ([JoinFlow.isAccountCreationAvailable]) called
 * directly — the bridge holds no copy of the rule, so the two can never
 * drift (G-U64-12). Pure; covered by --selftest (T13/T17).
 */
fun isCreateAccountVisible(grid: Grid): Boolean =
    JoinFlow.isAccountCreationAvailable(grid)

/**
 * Whether FORGOT PASSWORD? is shown for a grid: the same system-grid
 * gate as CREATE ACCOUNT ([JoinFlow.isForgotPasswordAvailable] —
 * `forgot_password_text` rides the same `isSystemGrid()` check in the
 * official viewer). Pure; covered by --selftest.
 */
fun isForgotPasswordVisible(grid: Grid): Boolean =
    JoinFlow.isForgotPasswordAvailable(grid)

/**
 * Parse one URL as a floaterjoin bridge message. Core ([JoinFlow.parse])
 * does the parse; the bridge only maps the result onto its own three-way
 * null distinction, which core deliberately does not make (core returns
 * null for all three):
 * - not a floaterjoin URL at all → [FloaterJoinAction.NotIntercepted]
 *   (the URL is left alone — it may load as a page);
 * - a floaterjoin URL whose action word is `join` but which core
 *   refused → [FloaterJoinAction.Rejected] (missing/blank credentials
 *   or a malformed `%` escape — the honest line, modal stays open);
 * - anything else core refused (unknown action word, or no action
 *   word) → [FloaterJoinAction.Ignored] (forward-safe, modal stays
 *   open, no error line).
 *
 * The shape check below is a classifier, not a second parser: it
 * re-derives only the action word, from the query/fragment-stripped
 * path, and only runs when core already said null. It never decodes a
 * segment and never decides validity — validity is core's alone.
 * Pure; covered by --selftest (T1–T16 + the cycle-26 divergence pins).
 */
fun parseFloaterJoinUrl(url: String): FloaterJoinAction {
    when (val action = JoinFlow.parse(url)) {
        JoinFlow.JoinAction.Close -> return FloaterJoinAction.Close
        JoinFlow.JoinAction.TermsOfService -> return FloaterJoinAction.Tos
        JoinFlow.JoinAction.TermsAndConditions -> return FloaterJoinAction.Tc
        JoinFlow.JoinAction.Privacy -> return FloaterJoinAction.Privacy
        is JoinFlow.JoinAction.Join -> {
            // Core's prefill contract: the values pass through
            // CredentialPrefill (remember-name + remember-password true,
            // password redacted in toString) on their way to the form.
            val prefill = action.prefill()
            return FloaterJoinAction.Join(prefill.username, prefill.password)
        }
        null -> { /* Classify below. */ }
    }
    val path = url.substringBefore('?').substringBefore('#')
    if (path.length < 14) return FloaterJoinAction.NotIntercepted
    if (!path.regionMatches(0, "secondlife://", 0, 13, ignoreCase = true)) {
        return FloaterJoinAction.NotIntercepted
    }
    if (path[13] != '/') return FloaterJoinAction.NotIntercepted
    val segments = path.substring(14).split('/').filter { it.isNotEmpty() }
    if (segments.size < 2 || segments[0] != "app" || segments[1] != "floaterjoin") {
        return FloaterJoinAction.NotIntercepted
    }
    if (segments.size < 3) return FloaterJoinAction.Ignored
    return if (segments[2] == "join") FloaterJoinAction.Rejected else FloaterJoinAction.Ignored
}

/**
 * Whether a `join` prefill should persist the name as the remembered
 * name (spec §6.3): save a profile (name + grid + start, no password)
 * IF no profile with that name+grid already exists. The bridge's only
 * profile store is [AppConfig]'s single last-username slot, so "no
 * profile exists" means the stored name+grid differ from the prefill.
 * Core's [CredentialPrefill.rememberName] is always true
 * (`setCredentialFields` sets it); this function is the bridge's
 * store-side reading of that flag, not a second copy of it. The
 * password is never part of this decision and never persisted.
 * Pure; covered by --selftest (T18).
 */
fun shouldRememberName(username: String, gridKey: String, config: AppConfig): Boolean =
    config.username != username || config.gridKey != gridKey

/**
 * The status line CREATE ACCOUNT shows when the system browser cannot
 * be opened, or null when a browser open is available (bridge T19 —
 * the WinUI form of this gap is the WebView2-missing line, spec §3.2).
 * Pure; covered by --selftest.
 */
fun createAccountUnavailableLine(desktopBrowseSupported: Boolean): String? =
    if (desktopBrowseSupported) null else CREATE_ACCOUNT_NO_BROWSER_LINE

/**
 * The status line FORGOT PASSWORD? shows when the system browser
 * cannot be opened, or null when a browser open is available. Pure;
 * covered by --selftest.
 */
fun forgotPasswordUnavailableLine(desktopBrowseSupported: Boolean): String? =
    if (desktopBrowseSupported) null else FORGOT_PASSWORD_NO_BROWSER_LINE

/**
 * Open a URL in the system browser — the bridge's honest fallback for
 * the join page, the sheets, and the password-reset page, which have
 * no WebView2 here. Returns false when the desktop cannot browse
 * (headless, unsupported). Never logs the URL (spec §3.2 no-log rule:
 * no URL ever reaches the log).
 */
fun openInBrowser(url: String): Boolean = openValidatedUrl(url) { uri ->
    if (!Desktop.isDesktopSupported()) return@openValidatedUrl false
    val desktop = Desktop.getDesktop()
    if (!desktop.isSupported(Desktop.Action.BROWSE)) return@openValidatedUrl false
    desktop.browse(uri)
    true
}
