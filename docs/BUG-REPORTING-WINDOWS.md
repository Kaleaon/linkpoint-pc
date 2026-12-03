# Automated bug / log reporting — Windows bridge parity spec (mirror cycle 64)

Joe's order, Dec 1, 2026: every Linkpoint shell captures crashes,
errors and logs and sends them to Tinker immediately. Full spec:
bug-reporting-spec.md in the Android goal's hidden_files. This
document is the Windows bridge's parity record: what the core
provides, how the bridge expresses it, what was verified here, and
what is still owed. UNVERIFIED-ON-WINDOWS until Joe runs it.

## Core surface (linkpoint-base remote main f251ca87 — landed, read-only here)

Package `app.linkpoint.core.diagnostics` (all four files
diff-identical to the staged copy in the Android goal's
hidden_files/bug-reporting-core/, re-verified in cycle 65):

- `LogBuffer` — thread-safe 300-line ring (atomicfu lock, the
  core's seam-#8 pattern). `LpLog.i/w/e(tag, msg)` writes to it.
- `BugReport` (schema v1) — `id`, `epochMs`, `platform`
  ("windows"), `appVersion`, `kind` (CRASH / ERROR / MANUAL),
  `title`, `detail` (message + stack trace), `logTail` (last 200
  lines), `context` (grid / region / avatar — NEVER credentials).
- `ReportRedactor` — strips password/token/secret assignments
  (incl. the quoted form `api_key "..."`), `Authorization:`
  headers, SL session-id / secure-session-id; applied to EVERY
  text field at capture. No report ever carries a credential, a
  session key, or chat/IM content.
- `DiagnosticsReporter` — built over the core `Http` seam
  (`createHttp()`); `capture(kind, title, throwable?)` is
  SYNCHRONOUS and non-suspending (safe on a crash path), returns
  the report id, appends JSON to the in-memory pending queue;
  `suspend flush()` POSTs JSON and drops a report only on a 2xx;
  `pendingJson()` / `restorePending(json)` are the persistence
  seam. Default endpoint
  `https://linkpoint-reports.vercel.app/report` — NOT YET DEPLOYED
  (Vercel team-scope blocked, awaiting Joe). Until live, shells
  queue on-device and flush retries at launch/login. No secrets in
  the app — bare URL only.

Core verified Dec 1 by the mirror parent: full commonMain compile
clean, 9/9 DiagnosticsTest tests pass.

## Windows bridge mapping

| Spec duty | Bridge expression |
|---|---|
| Uncaught handler at startup | `BugReports.install()` from `main()`, right after `AppLog.install()` — chains to AppLog's handler, so the crash is still written to linkpoint-pc.log too. `capture(CRASH, ...)` synchronously, persist queue, then chain. |
| Persist queue to files | `bug-reports/<id>.json` beside the app (user.dir). Written on capture; reloaded at launch; pruned only once a report is sent (2xx). A failed flush never loses a report. |
| Flush immediately | Background thread after any capture, at launch (`install`), and after login (`onLoggedIn`) — never blocking the crash path past the file write. |
| Feed the buffer | `AppLog.info/error` route every line through `LpLog` too; `BugReports.attachLogFileTail()` folds the last 100 lines of linkpoint-pc.log into the buffer at capture (skipping lines whose message is already buffered) — the file tail covers lines older than the buffer's 300-line window. |
| Context | Grid + avatar set at login (`setSessionContext`); region set when the session window learns it (`session.region` collector). |
| Settings toggle (default ON) | `AppConfig.bugReportsOn` + `bugReportEndpoint` (blank = core default). Settings tab section (rows 129–133) with Apply; OFF still captures + queues, it only stops the automatic send. |
| "Send bug report now" | MANUAL kind, optional user note, in the session window header ("Send bug report" button — the bridge has no Help/About menu) and the Settings tab. Sends even with the toggle OFF. |
| Error evidence | The login attempt's unexpected-exception catch now also calls `BugReports.captureError` — the Nov 28 silent login crash is exactly this shape. |
| WinUI 3 C++ SEH / vectored handler | Translation spec only: `winui/mirror64-windows-followup.md` — NOT built here. |

## Verification

Isolated scratch build (point-in-time base snapshot via a file
copy + working tree, own output dir, all 12 .deps jars already
present, ZERO downloads, JAVA_OPTS=-Xmx3g) — run in mirror cycle
65, which landed this piece after cycle 64 timed out before its
push: full-tree kotlinc compile clean; selftest ALL CHECKS PASSED
(1434 PASS lines, 0 failures — log
`hidden_files/mirror65-bugrep-build.log` in the Windows goal).
The 31 `br:` checks are new: config round-trip + defaults,
endpoint resolution, redactor vectors ported from DiagnosticsTest,
capture/flush/restore direct on the core reporter, and the bridge
object against a temp dir + stub Http: capture lands a file, flush
prunes it, a 500 keeps it queued, restore reloads it, the toggle
gates the send but never the capture, MANUAL sends with the toggle
off, the handler installs. No live-socket tests; local OpenSim
answers HTTP 404 on http://127.0.0.1:9000/ (grid listening). No
MSVC/WinUI compile here — label UNVERIFIED-ON-WINDOWS until Joe
runs it. No live delivery leg is claimed: the endpoint is not
deployed, so every real flush fails and reports stay queued.

## Remainder — NOT landed

- O-M64-1: the live leg — one MANUAL report to the real endpoint,
  confirmed in Tinker's inbox. Joe-gated twice over: the endpoint
  deploy is blocked (Vercel team scope) AND the run needs Joe's PC.
- O-M64-2: C-ABI names for the native shell (`lp_bug_report_*`) —
  proposed-only; the WinUI spec (§§ in the follow-up) lists them.
- O-M64-3: the bridge captures the JVM side only. A native crash
  inside the Filament / WebRTC / LWJGL DLLs (a segfault, not a JVM
  exception) never reaches `Thread.setDefaultUncaughtExceptionHandler`
  — the WinUI SEH handler (§2 of the follow-up) is the only cover,
  and it is spec-only until the native shell exists.
- O-M64-4: `bug-reports/` home — beside the app today (the
  AppConfig pattern), NOT %LOCALAPPDATA% yet. The spec names
  beside-the-app OR %LOCALAPPDATA%; the choice is recorded here so
  the WinUI shell can settle it once (shared with O-M61-2 /
  O-M62-2).
- O-M64-5: no per-report "send now" retry UI beyond the MANUAL
  button (no queue viewer, no per-file status) — a later chunk if
  Joe wants it.

## Post-crash popup (PR #20, cycle 84) — landed session 290

PR #20 (Android merge `474f28cf8bf8b2d7f3ad2e35f20d81b4ebbe272a`,
merged 2026-12-03T02:29:01Z; first parent `d24b2cb3`, second parent
`9e4790be`) added the post-crash GitHub "Send bug report" popup on
the Android login screen. The Windows bridge ports it to the login
window. V1 verified live at landing time (compare endpoint: ahead
7 / behind 0, merge_base == first parent, all 9 file + blob SHAs
match the spec §1 pins).

### Trunk pins (§1 — the 9 files)

- `Prefs.kt` +26/−5 `11387a27cc38aca3637b32092992cc18d548cc93`
- `AutoBugReporter.kt` +332/−106 `f9d600b714675fa73b3fe34f0d311f2c1a768329`
- `BugReportUi.kt` +175/−102 `14459c8e8fd2e95cdac8ba6a0c0ada1ee24d899c`
- `LoginScreen.kt` +93/−5 `65c26f0989eee4ebb9d265548677c69ccc1a7a1a`
- `Root.kt` +3/−0 `fa7e44d3c645a0514504872f66c8fc9ba0ca6636`
- `ThemedToolChrome.kt` +8/−8 `32e40b5ba9213f0655a8584739b0abc17b3c23ad`
- `CrashCaptureAndLoginPopupTest.kt` (added +442) `f468291fdd5e87a504a2aa86a09a44afcd6725cf`
- `BugReportModels.kt` +374/−72 `a10346c79ac64d4b02c74e42499d45bfa306652b`
- `BugReportAndMatParserTest.kt` +129 `eb8cdd34d1a4eb4b59309755735a4559d3399107`

### Base-vs-trunk inventory (§3 — base-seed head 9ab9dd4, read-only)

Base already has the capture/queue/flush core; the bridge wires
against it and re-does none of it. Base `BugReport` schema v1 has
`id`, `epochMs`, `platform`, `appVersion`, `kind` (CRASH / ERROR /
MANUAL), `title`, `detail`, `logTail`, `context` — NO severity,
fingerprint, status, reviewed, breadcrumbs, materialStatuses,
userNotes, lastUploadError. Base `ReportRedactor` strips
password/token/secret assignments (quoted or bare) + `Authorization:`
headers + SL session ids — NO capability-URL, query-param, XML/LLSD,
JSON-secret, Bearer/Basic-in-text, email, or IPv4 redaction.
`DiagnosticsReporter` captures synchronously, flushes oldest-first,
drops a report only on 2xx; `TITLE_MAX = 300`, `DETAIL_MAX = 24_000`
(the trunk's are 160 / 1,200 — drift recorded as B84-8).
Trunk-only (base follow-ups, §8): the GitHub builder (B84-1), the
hardened sanitizer (B84-2), the rich model (B84-3), the
unacknowledged-id persistence shape (B84-4), previous-run native-exit
ingestion (B84-5), formatter sanitize-first + 64k cap (B84-6), the
JVM-crash dedup window (B84-7), TITLE/DETAIL pin convergence (B84-8).

### Conflicts — base governs, trunk shape NOT ported

- C1. Trunk `BugReport` is a different, richer schema from base
  schema v1. The bridge speaks schema v1 only; never write
  trunk-shaped JSON into `bug-reports/`.
- C2. Trunk GitHub target is `Kaleaon/Linkpoint-Android`,
  hardcoded. The bridge port parameterises owner/repo and defaults
  to `Kaleaon/linkpoint-pc` — a Windows crash filed against the
  Android repo is a wrong-repo report.
- C3. Trunk `toGitHubIssueBody` (maxChars 3600) is superseded
  in-trunk by `GitHubBugReportBuilder.build` — the builder is the
  port, not the old formatter.

### Bridge delta (§4 — what landed)

- `PcGitHubBugReportBuilder.kt` (new): `PcGitHubIssuePayload`,
  `PcGitHubSanitizer` (trunk regexes, order and replacements
  verbatim, incl. the trunk's `2.0.0.*` IPv4 carve-out), `PcCapUrlScrub`
  (the M8 stopgap — the full sanitizer over strings the bridge itself
  passes), `PcGitHubBugReportBuilder` with the trunk truncation ladder
  verbatim, surrogate-aware `safeSlice()`, and a bridge fingerprint
  rule (first 12 hex of SHA-256 over `kind|title|detail` — NOT the
  trunk fingerprint). Field mapping: message = detail's first 600
  chars; stack trace = full detail; breadcrumbs = report `logTail`
  last 10 lines labelled "Recent Log Tail"; environment = app version
  + Filament version + device `os.name os.version (os.arch)` +
  `java.version` + session line (grid / region / avatar + theme
  label). `fullMarkdown` = "# Linkpoint Bug Report (Windows)" with
  full unsliced detail + last 10 log-tail lines.
- `PcCrashPromptLogic.kt` (new): pure `shouldShowPostCrashPopup`
  — show iff a non-null CRASH-kind report, id in neither the
  acknowledged nor the GitHub-sent set, login not working. No
  overlay gate (no Windows analogue).
- `PcCrashPromptDialog.kt` (new): modal JDialog — header
  "<Fatal Crash> · <date/time>", redaction line, notes field
  (2,000-char cap), "Inspect Sanitized Stack Trace" toggle with
  sanitized detail, truncation notice rebuilt on notes change,
  buttons Send bug report / Share / Upload / Copy Markdown /
  "Not now"; every close path incl. window X acknowledges the crash.
  "Share" has no share sheet on Windows, so it shows the issue URL
  instead of inventing a target. 44 px minimum button size (the PR
  #7 floor). M7 minimal manual dialog (title + notes, NOT the C5
  panel).
- `AppConfig.kt`: `bugPromptAcknowledgedIds` + `bugGitHubSentIds`
  (comma-separated, newest-50 cap on save).
- `BugReports.kt`: M1 marker `bug-reports/unacknowledged-crash-id.txt`
  (one line, written via `AtomicFiles.writeText` — fsync before
  rename — synchronously in the uncaught handler AFTER `capture()`
  returns, BEFORE chaining to the previous handler, `runCatching`-
  wrapped); `pendingCrashReport()` (marker id preferred, else newest
  unacknowledged CRASH by epochMs); `dismissCrashPrompt(id?)`
  (null = acknowledge ALL pending crashes, trunk behaviour);
  `reopenCrashPrompt(id)` (wired for the C5 panel, uncalled until
  C5); `sendCrashReportToGitHub(report, notes, themeLabel)` (clipboard
  full Markdown → browser launch → on launch mark SENT in both sets
  + acknowledge other pending crash ids, clear marker; on failed
  launch mark nothing and the dialog shows the URL with a Copy
  button); `createAndSendManualBugReportToGitHub(summary, notes,
  themeLabel)` (blank summary → "Bug report from Linkpoint PC
  v<version>"); bridge-passed strings scrubbed via `PcCapUrlScrub`
  in `capture()`, `manualReport()`, `setContext()`; prompt state via
  an injectable `PromptConfigStore` (file-backed default; tests inject
  an in-memory fake) always loaded fresh before mutation, so a
  dismiss cannot clobber a concurrent save (e.g. the C4 self-update
  throttle stamp). `urlOpener` / `clipboardWriter` injectable for
  tests.
- `Main.kt` LoginWindow: M5 "Send bug report (N saved)" button in
  the `west` row (crash dialog for the pending crash, manual dialog
  when none); M4 popup evaluation once per launch in `show()`, after
  the frame is visible + `checkAuto`, never while a login is in
  flight. The session window's "Send bug report" button stays the
  collector MANUAL report — no in-session GitHub entry point in this
  landing.

### Redaction honesty split (T84-7 — read this before trusting a popup)

The dialog's redaction line claims full sanitization ONLY for the
GitHub payload. The copy kept on-device for Tinker's collector is
redacted by the base redactor only — and the base redactor does NOT
strip bare capability URLs from stack traces or log lines, so a crash
report queued for the collector can carry a live cap URL today
(B84-2, the highest-value base follow-up). The bridge scrub covers
only strings the bridge itself passes (`capture()` title/detail,
`manualReport()` note, `setContext()` value); the throwable's stack
trace is built by the core and stays base-owned. The SelfTest asserts
the cap-URL gap is NOT hidden: it does not assert a cap URL absent
from on-disk JSON.

### Traps honoured (T84-1…T84-10)

T84-1 repo defaults to `Kaleaon/linkpoint-pc`. T84-2 never write
trunk-shaped JSON into `bug-reports/`. T84-3 dismiss ≠ delete (file
stays, collector flush continues). T84-4 no in-session popup on
Windows (a Windows crash kills the JVM). T84-5 the marker is a
dedicated atomic file, NOT a whole-AppConfig rewrite from the
crashing thread. T84-6 48 dp ≠ 44 px (Windows floor is 44 px).
T84-7 popup copy honesty (above). T84-8 no native-crash coverage
(JVM crashes only). T84-9 send acknowledges other pending crashes
(not sent). T84-10 Upload flush sends 0 while the collector endpoint
is undeployed — the dialog reports the real outcome.

### WinUI 3 notes (§6 — spec-only, UNVERIFIED-ON-WINDOWS)

Login-window ContentDialog popup, "Send bug report (N saved)"
button, GitHub Send with the same 6,500-char budget + ladder +
repo, native SEH handler writes its own one-line marker file,
Ktheme tokens, 44 px floor, C-ABI deferred names
`lp_bug_report_pending_crash` + `lp_bug_report_send_github`. Full
notes: `winui/mirror84-windows-followup.md`.

### Verification (session 290)

Scratch build (base snapshot `9ab9dd4`, zero downloads) — see
`hidden_files/session290-build.log` in the Windows goal. Selftest
1897 → 1956 PASS, 0 FAIL (59 new `c84:` checks: V2 gate ×7, V3
crash path ×5, V4 marker ×1, V5 dismiss ×5, V6 dismiss-all ×2, V7
reopen ×3, V8 send ×6, V9 copy ×2, V10 builder ×5, V11 truncation
×3, V12 ladder ×2, V13 title ×2, V14 sanitizer ×3, V15 fingerprint
×3, V16 manual ×3, V17 upload ×2, V18 no-wrong-repo ×2, V19
schema-v1 ×2, V20 trunk mapping ×1). V1 is the landing-time API
record above, not a runnable check. No live-socket tests; no live
OpenSim login leg; no live GitHub leg (Joe-gated). The six trunk
@Test names map to the c84 checks (V20) — see the spec §7.

### Remainder — NOT landed

- O-C84-1: the live leg — one crash popup → GitHub issue on Joe's
  PC, confirmed in the linkpoint-pc repo. Joe-gated (needs his PC).
- O-C84-2: C5 diagnostics panel (gated — G-D2: 0 SimStats hits in
  base-seed commonMain). `reopenCrashPrompt` is wired for it.
- O-C84-3: B84-1…B84-8 are base sessions' work, not this repo's —
  B84-2 (cap-URL scrub in the core) is the highest value.
