package app.linkpoint.pc

import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportKind

/**
 * The post-crash login-popup gate (PR #20, mirror cycle 84) — the
 * bridge port of the trunk's `LoginCrashPromptLogic.shouldShowPostCrashPopup`,
 * dependency-free and pure so the SelfTest can drive it headless.
 *
 * Show iff a crash-severity, unreviewed, non-DISMISSED/non-SENT
 * report exists AND login is not working. Android's third gate (no
 * overlay open) has no Windows analogue: the login window has no
 * settings overlay, and the Appearance dialog is a modal that cannot
 * open while the popup is up. The login window evaluates this ONCE
 * per launch, after the frame is visible; there is no re-show after
 * a failed login — the user answered it this launch, and every close
 * path acknowledges (trap T84-9: no second popup for the other
 * pending crashes either).
 */
object PcCrashPromptLogic {
    fun shouldShowPostCrashPopup(
        pendingCrash: BugReport?,
        acknowledgedIds: Set<String>,
        gitHubSentIds: Set<String>,
        isLoginWorking: Boolean = false,
    ): Boolean {
        if (pendingCrash == null) return false
        if (pendingCrash.kind != BugReportKind.CRASH) return false
        if (pendingCrash.id in acknowledgedIds) return false
        if (pendingCrash.id in gitHubSentIds) return false
        if (isLoginWorking) return false
        return true
    }
}
