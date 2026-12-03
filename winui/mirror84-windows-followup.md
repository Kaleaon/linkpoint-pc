# Mirror cycle 84 — Post-crash GitHub "Send bug report" popup (PR #20): WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (session 290, PR #20 port); this document is the
WinUI 3 shell's build order for the same popup surface, in the shell's
own parameters (mouse + keyboard, multi-window resizable desktop UI,
menu bar, Windows entitlements/sandbox and file-access conventions).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Core pins: PR #20 Android merge `474f28cf8bf8b2d7f3ad2e35f20d81b4ebbe272a`
(merged 2026-12-03T02:29:01Z). Base (linkpoint-base seed `9ab9dd4`,
read-only here): `app.linkpoint.core.diagnostics` — `BugReport` schema
v1, `ReportRedactor`, `DiagnosticsReporter` (capture synchronous,
flush on 2xx only). Default collector endpoint
`https://linkpoint-reports.vercel.app/report` — NOT YET DEPLOYED
(Vercel team-scope blocked, awaiting Joe). Design truth:
bug-reporting-spec.md in the Android goal's hidden_files; bridge
record: `docs/BUG-REPORTING-WINDOWS.md` ("Post-crash popup (PR #20,
cycle 84)").

## §0 — What the bridge landed (the parity reference)

- `PcGitHubBugReportBuilder.kt` (new): `PcGitHubIssuePayload`,
  `PcGitHubSanitizer` (trunk regexes/order/replacements verbatim),
  `PcCapUrlScrub` (M8 stopgap over bridge-passed strings),
  `PcGitHubBugReportBuilder` (trunk truncation ladder verbatim,
  6,500-char encoded budget, surrogate-aware `safeSlice()`).
  Fingerprint rule: first 12 hex of SHA-256 over
  `kind|title|detail` — NOT the trunk fingerprint.
- `PcCrashPromptLogic.kt` (new): pure `shouldShowPostCrashPopup` —
  show iff a non-null CRASH-kind report, id in neither the
  acknowledged nor the GitHub-sent set, login not working.
- `PcCrashPromptDialog.kt` (new): modal JDialog — header
  "<Fatal Crash> · <date/time>", redaction line, notes field
  (2,000-char cap), "Inspect Sanitized Stack Trace" toggle,
  truncation notice, buttons Send bug report / Share / Upload /
  Copy Markdown / "Not now"; every close path acknowledges the
  crash. "Share" shows the issue URL (no share sheet on Windows).
  44 px minimum button size (PR #7 floor). M7 minimal manual
  dialog (title + notes, NOT the C5 panel).
- `AppConfig.kt`: `bugPromptAcknowledgedIds` + `bugGitHubSentIds`
  (comma-separated, newest-50 cap on save).
- `BugReports.kt`: M1 marker `bug-reports/unacknowledged-crash-id.txt`
  (one line, `AtomicFiles.writeText` — fsync before rename —
  written synchronously in the uncaught handler after `capture()`,
  before chaining); `pendingCrashReport()` (marker id preferred,
  else newest unacknowledged CRASH by epochMs);
  `dismissCrashPrompt(id?)` (null = acknowledge ALL pending
  crashes); `reopenCrashPrompt(id)` (wired for C5, uncalled until
  C5); `sendCrashReportToGitHub` (clipboard full Markdown → browser
  launch → on launch mark SENT in both sets + acknowledge other
  pending crash ids, clear marker; on failed launch mark nothing);
  `createAndSendManualBugReportToGitHub` (blank summary →
  "Bug report from Linkpoint PC v<version>"); prompt state via
  injectable `PromptConfigStore`, always loaded fresh before
  mutation.
- `Main.kt` LoginWindow: M5 "Send bug report (N saved)" button in
  the `west` row; M4 popup evaluation once per launch in `show()`,
  after the frame is visible + `checkAuto`, never while a login is
  in flight. The session window's "Send bug report" button stays
  the collector MANUAL report.
- `SelfTest.kt`: `runMirrorCycle84CrashPopupChecks()` — 59 `c84:`
  checks (V2–V20; V1 is the landing-time API record).

## §1 — Login-window popup (LOGIN · 1010)

The login window gains the post-crash popup as a modal
`ContentDialog`: title "Previous Crash Detected", severity +
timestamp header, redaction line, notes field, expandable
sanitized stack trace, truncation notice when the payload is
truncated, primary "Send bug report" button + Share / Upload /
Copy Markdown / "Not now". Same gate as the bridge: show once at
login-window show, only for an unacknowledged crash, never while a
login is in flight, never re-shown after a failed login. Every
close path acknowledges the crash (no re-prompt next launch).

The login window also gains the "Send bug report (N saved)" button
(N = saved crash reports); click opens the popup when a crash is
pending, else the manual title+notes dialog.

## §2 — GitHub Send on WinUI

The native shell builds the same payload (same 6,500-char encoded
budget, same truncation ladder, same repo `Kaleaon/linkpoint-pc`)
and opens it with the system browser; the full Markdown goes to
the clipboard first. The native crash path (SEH / vectored
handler, `winui/mirror64-windows-followup.md`) is the only cover
for DLL segfaults — a native crash writes its own marker the login
window reads, same one-line file shape as the bridge's M1 marker,
so the popup logic is shared.

Redaction honesty (same split as the bridge): full sanitization is
claimed ONLY for the GitHub payload. The copy kept on-device for
Tinker's collector is base-redactor-only, and the base redactor
does NOT strip bare capability URLs from stack traces or log lines
(B84-2) — the dialog copy must say so, exactly as the bridge's
`REDACTION_LINE` does. Do not claim the collector copy is fully
sanitized.

## §3 — Theming and touch targets

Popup + buttons use the Ktheme tokens of the current palette pack
(same surface/error tokens as the login screen); no new colours
invented. Touch targets: 44 px minimum (PR #7 floor), not
Android's 48 dp.

## §4 — C-ABI (deferred names, recorded so the claim doesn't lose them)

No new surface this cycle — the popup reads the bridge's queue
files + marker file, which the native shell can already see on
disk. Recorded here:

- `lp_bug_report_pending_crash` (M2 surface)
- `lp_bug_report_send_github` (M6 surface)

## §5 — What is NOT this shell's work

- The base follow-ups B84-1…B84-8 (GitHub builder in base, cap-URL
  scrub in the core, rich-model convergence, unacknowledged-id
  persistence shape, previous-run native-exit source, formatter
  sanitize-first + 64k cap, JVM-crash dedup window, TITLE/DETAIL
  pin convergence) belong to the base sessions, not this shell.
- The C5 diagnostics panel stays gated (G-D2: 0 SimStats hits in
  base-seed commonMain). `reopenCrashPrompt` is wired for it.
- No native-crash coverage beyond the SEH marker: a DLL segfault
  never reaches the JVM uncaught handler (T84-8).
- No live leg is claimed: the collector endpoint is not deployed,
  and the GitHub leg needs Joe's PC (O-C84-1).
