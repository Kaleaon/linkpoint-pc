package app.linkpoint.pc

import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient

/**
 * TPV compliance surface for the Windows bridge (mirror cycle 110 —
 * Android 41e8d244, the TPV 3-gap fix for the Dec 3 Directory
 * application, secondlife/third-party-viewers#29).
 *
 * The bridge mirrors the Android fix's shell-side half only. What lives
 * here:
 *  - [loginViewerVersion]: the real build version the bridge sends at
 *    login — [LINKPOINT_PC_VERSION] (Update.kt), the one version string
 *    for this build. It is NOT wired into the login request yet: base
 *    linkpoint-base (9ab9dd4c) still hardcodes `version =
 *    ViewerIdentity.VERSION` ("2.0.0") and `agree_to_tos` / `read_critical`
 *    = true in `LoginClient.buildParams`, and the base counterpart of the
 *    TPV fix has no landing (base-seed is U-67-in-flight and flag-blocked
 *    — do NOT land it from here). The one-line bridge change once base
 *    exposes the fields is, in `LoginWindow.startLogin`:
 *    `viewerVersion = loginViewerVersion(), tosAccepted = true,
 *    criticalRead = criticalMessageSeenGridKey == grid.key`.
 *    Until then the bridge sends "2.0.0" — pinned by SelfTest T110-8 so
 *    the gap stays visible instead of silently assumed fixed.
 *  - [termsUrlForGrid] + the per-grid persisted acceptance in [AppConfig]:
 *    the login gate itself IS live in the bridge — login is blocked until
 *    the user has read this grid's Terms of Service and explicitly
 *    accepted them, and the wire assertion base still sends can only ever
 *    be sent after that genuine acceptance. The WinUI 3 shell owns the
 *    checkbox's native presentation; the bridge checkbox is the working
 *    gate until then.
 *  - [NOT_AFFILIATED_DISCLOSURE]: the not-Linden-Lab disclosure, worded
 *    exactly as Android's login screen / Settings header (same wording as
 *    the README), shown on the bridge login form and under the session
 *    window header.
 */
object TpvCompliance {
    /**
     * Where the grid's Terms of Service can be read — the Second Life
     * terms, the same URL Android's `Grid.termsUrl` carries for Agni /
     * Aditi. Only Linden system grids get a link; any other grid shows
     * the fallback line (read the ToS on the grid's own website).
     */
    const val LINDEN_TOS_URL = "https://lindenlab.com/legal/second-life-terms-and-conditions"

    /** Word-for-word the Android login / Settings disclosure. */
    const val NOT_AFFILIATED_DISCLOSURE =
        "Linkpoint is an open-source third-party viewer. It is not made by, affiliated with, or endorsed by Linden Lab. " +
            "Second Life is a trademark of Linden Lab."

    /**
     * The actual build version of the running bridge — the real version
     * login must send once base exposes `LoginRequest.viewerVersion`.
     * [LINKPOINT_PC_VERSION] is the one version string for this build
     * (Update.kt: the release tag carries it); it is a constant here, not
     * a hardcoded "2.0.0".
     */
    fun loginViewerVersion(): String = LINKPOINT_PC_VERSION

    /** This grid's Terms of Service URL, or "" when the grid publishes none we know. */
    fun termsUrlForGrid(grid: Grid): String =
        if (LoginClient.isSecondLifeLoginServer(grid.loginUrl)) LINDEN_TOS_URL else ""

    /**
     * Whether [grid] has a Terms of Service link the login form can show.
     * A grid without one still gates on the checkbox — the user accepts
     * the grid's own published terms (fallback line on the form).
     */
    fun hasTermsUrl(grid: Grid): Boolean = termsUrlForGrid(grid).isNotBlank()
}
