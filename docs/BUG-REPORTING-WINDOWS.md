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
