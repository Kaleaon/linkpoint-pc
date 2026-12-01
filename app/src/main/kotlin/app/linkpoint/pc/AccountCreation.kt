package app.linkpoint.pc

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import java.awt.Desktop
import java.io.ByteArrayOutputStream
import java.net.URI

/**
 * Bridge-app U-64 piece (mirror cycle 20): in-viewer account creation,
 * per hidden_files/u64-account-creation-spec.md (Session 175).
 *
 * What this file is:
 * - The LINKS-row gate (§7): CREATE ACCOUNT is visible only on Linden
 *   system grids. The bridge calls the base's own
 *   [LoginClient.isSecondLifeLoginServer] directly — the same rule the
 *   spec's WinUI shell re-implements in C++ (D-U64-4) because the C-ABI
 *   has no export for it. Calling the base function here means the
 *   bridge can never drift from it (G-U64-12, closed for the bridge);
 *   the selftest pins the T13 vectors against the base function.
 * - The SLapp scheme interceptor (§4): the pure parse of
 *   `secondlife:///app/floaterjoin/{ACTION}` plus the dispatch to an
 *   effect. Split first, then percent-decode each segment (T5/T6), so
 *   a `%2F` can never smuggle an extra segment.
 * - The ToS / T&C / Privacy sheets (§5): the three pinned URLs and
 *   the sheet lookup. In the bridge a sheet opens in the system
 *   browser — the bridge has no WebView2, so the WinUI 3 modal sheet
 *   (WebView2 child Window, 1024×768, 0.8 dim) is spec-only for the
 *   native shell; the bridge records that in [LoginWindow]'s header
 *   note and here, and never fakes a modal.
 * - Credential prefill (§6): the values a valid `join/...` handoff
 *   carries into the login form, and the remember-name decision. The
 *   password lives only in the form field from that moment — it is
 *   never written to [AppConfig] (which has no password field at all),
 *   never written to a profile, never logged (§4.3).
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
 * - Not a forgot-password button. The URL is deliberately UNPINNED
 *   (G-U64-1) — the button is spec-only until the official viewer's
 *   handler pins it, so it is not built here either.
 * - Zero new C-ABI names (spec §9). The login after prefill is the
 *   existing `lp_login_async` path, unchanged.
 *
 * No-log rule (spec §4.3, load-bearing): the `join` handoff carries
 * the plaintext password in the URL. Nothing in this file logs a URL
 * or any segment of one — callers log the action kind only
 * ("close", "tos", "join", …), never the URL, never the username or
 * password from it.
 */

/** The JoinURL (settings.xml default): the one account-creation endpoint. */
const val JOIN_URL = "https://join.secondlife.com/"

/** Terms of Service URL (settings.xml default). */
const val TERMS_OF_SERVICE_URL = "https://lindenlab.com/tos"

/** Terms and Conditions URL (settings.xml default). */
const val TERMS_AND_CONDITIONS_URL = "https://lindenlab.com/legal/second-life-terms-and-conditions"

/** Privacy Policy URL (settings.xml default). */
const val PRIVACY_POLICY_URL = "https://lindenlab.com/privacy"

/** The intercepted SLapp prefix, exactly: three slashes, lowercase scheme and path. */
const val FLOATER_JOIN_PREFIX = "secondlife:///app/floaterjoin/"

/** The line the modal shows when the join page sends a malformed handoff (spec §4.2). */
const val JOIN_REJECTED_LINE = "The account page sent a reply the viewer couldn't use."

/** The line CREATE ACCOUNT shows when this machine cannot open a browser (bridge T19). */
const val CREATE_ACCOUNT_NO_BROWSER_LINE =
    "Account creation needs a web browser, which this PC could not open."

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

    /** Fill the login form's name + password fields (password in the field only), then close the modal. */
    data class Prefill(val username: String, val password: String) : FloaterJoinEffect

    /** Close the modal (or, in the bridge, nothing — there is no modal). Persist nothing. */
    object CloseModal : FloaterJoinEffect

    /** Do nothing: unknown action, or not a floaterjoin URL. */
    object Ignore : FloaterJoinEffect

    /** Show [JOIN_REJECTED_LINE] and stay open. */
    object Reject : FloaterJoinEffect
}

/**
 * The sheet URL for a sheet action, or null for anything that is not a
 * sheet action. Pure; covered by --selftest.
 */
fun sheetUrlFor(action: FloaterJoinAction): String? = when (action) {
    FloaterJoinAction.Tos -> TERMS_OF_SERVICE_URL
    FloaterJoinAction.Tc -> TERMS_AND_CONDITIONS_URL
    FloaterJoinAction.Privacy -> PRIVACY_POLICY_URL
    else -> null
}

/** The shell effect for a parsed floaterjoin action. Pure; covered by --selftest. */
fun effectOf(action: FloaterJoinAction): FloaterJoinEffect = when (action) {
    FloaterJoinAction.Close -> FloaterJoinEffect.CloseModal
    FloaterJoinAction.Tos, FloaterJoinAction.Tc, FloaterJoinAction.Privacy ->
        FloaterJoinEffect.OpenSheet(sheetUrlFor(action) ?: "")
    is FloaterJoinAction.Join -> FloaterJoinEffect.Prefill(action.username, action.password)
    FloaterJoinAction.Ignored, FloaterJoinAction.NotIntercepted -> FloaterJoinEffect.Ignore
    FloaterJoinAction.Rejected -> FloaterJoinEffect.Reject
}

/**
 * Whether the LINKS row (CREATE ACCOUNT) is shown for a grid (spec §7):
 * visible if and only if the grid's login URL is a Linden system grid.
 * The bridge calls the base's own gate directly, so the two can never
 * drift (G-U64-12). Pure; covered by --selftest (T13/T17).
 */
fun isCreateAccountVisible(grid: Grid): Boolean =
    LoginClient.isSecondLifeLoginServer(grid.loginUrl)

/**
 * Percent-decode one path segment (spec §4.2: decode AFTER the split).
 * `%XX` becomes the byte; a stray `%` (or a non-hex pair) stays literal,
 * so a malformed segment can never smuggle a byte it should not. `+`
 * stays a literal plus — this is a path segment, not a query string.
 * Pure; covered by --selftest (T5/T6/T14).
 */
fun percentDecodeSegment(segment: String): String {
    if ('%' !in segment) return segment
    val bytes = ByteArrayOutputStream(segment.length)
    var i = 0
    while (i < segment.length) {
        val c = segment[i]
        if (c == '%' && i + 2 < segment.length) {
            val hi = segment[i + 1].digitToIntOrNull(16)
            val lo = segment[i + 2].digitToIntOrNull(16)
            if (hi != null && lo != null) {
                bytes.write(hi * 16 + lo)
                i += 3
                continue
            }
        }
        // Non-ASCII input bytes ride through as UTF-8; a stray '%' is literal.
        val encoded = c.toString().toByteArray(Charsets.UTF_8)
        bytes.write(encoded)
        i++
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

/**
 * Parse one URL as a floaterjoin bridge message (spec §4.2). Split
 * first, then percent-decode each segment; `join` requires exactly two
 * segments and a non-empty username. Action names match
 * case-sensitively; the prefix must match exactly. Pure; covered by
 * --selftest (T1–T16).
 *
 * One-place decision (unpinned in the official handler): a sheet/close
 * action with extra path segments after it (e.g. `close/x`) is IGNORED
 * rather than acted on — the extra segment makes the shape ambiguous,
 * and ignoring is forward-safe where acting is not.
 */
fun parseFloaterJoinUrl(url: String): FloaterJoinAction {
    if (!url.startsWith(FLOATER_JOIN_PREFIX)) return FloaterJoinAction.NotIntercepted
    val rest = url.removePrefix(FLOATER_JOIN_PREFIX)
    val slash = rest.indexOf('/')
    val action = if (slash < 0) rest else rest.substring(0, slash)
    val tail = if (slash < 0) "" else rest.substring(slash + 1)
    return when (action) {
        "close", "tos", "tc", "privacy" -> {
            if (tail.isNotEmpty()) return FloaterJoinAction.Ignored
            when (action) {
                "close" -> FloaterJoinAction.Close
                "tos" -> FloaterJoinAction.Tos
                "tc" -> FloaterJoinAction.Tc
                else -> FloaterJoinAction.Privacy
            }
        }
        "join" -> {
            if (tail.isEmpty()) return FloaterJoinAction.Rejected
            val segments = tail.split('/')
            if (segments.size != 2) return FloaterJoinAction.Rejected
            val username = percentDecodeSegment(segments[0])
            if (username.isEmpty()) return FloaterJoinAction.Rejected
            FloaterJoinAction.Join(username, percentDecodeSegment(segments[1]))
        }
        else -> FloaterJoinAction.Ignored
    }
}

/**
 * Whether a `join` prefill should persist the name as the remembered
 * name (spec §6.3): save a profile (name + grid + start, no password)
 * IF no profile with that name+grid already exists. The bridge's only
 * profile store is [AppConfig]'s single last-username slot, so "no
 * profile exists" means the stored name+grid differ from the prefill.
 * The password is never part of this decision and never persisted.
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
 * Open a URL in the system browser — the bridge's honest fallback for
 * the join page and the sheets, which have no WebView2 here. Returns
 * false when the desktop cannot browse (headless, unsupported). Never
 * logs the URL (spec §3.2 no-log rule: no URL ever reaches the log).
 */
fun openInBrowser(url: String): Boolean {
    if (!Desktop.isDesktopSupported()) return false
    return try {
        Desktop.getDesktop().browse(URI(url))
        true
    } catch (_: Exception) {
        false
    }
}
