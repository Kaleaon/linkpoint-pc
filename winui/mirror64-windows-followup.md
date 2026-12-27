# Mirror cycle 64 — Automated bug / log reporting: WinUI 3 follow-up

Translation spec only — no native code. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 64); this document is the WinUI 3
shell's build order for the same diagnostics surface, in the shell's
own parameters (mouse + keyboard, multi-window resizable desktop UI,
menu bar, Windows entitlements/sandbox and file-access conventions).
UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.

Core pins (Kaleaon/linkpoint-base remote main `f251ca87`):
`app.linkpoint.core.diagnostics` — `LogBuffer` (300-line ring) +
`LpLog`, `BugReport` schema v1, `ReportRedactor`, `DiagnosticsReporter`
(capture synchronous, flush on 2xx only, `pendingJson()` /
`restorePending(json)`). Default endpoint
`https://linkpoint-reports.vercel.app/report` — NOT YET DEPLOYED
(Vercel team-scope blocked, awaiting Joe). Design truth:
bug-reporting-spec.md in the Android goal's hidden_files.

## §0 — What the bridge landed (the parity reference)

- `app/src/main/kotlin/app/linkpoint/pc/BugReports.kt` (new): the
  bridge object — `install()` (uncaught handler chaining to
  AppLog's, queue reload, background flush), `capture` /
  `captureError` / `manualReport`, `persistPending` /
  `restorePendingFromDisk` / `pruneSent`, `attachLogFileTail`,
  `flushAsync` / `flushNow`, `endpointFor`, `setSessionContext`.
  One `<id>.json` per report in `bug-reports/` beside the app.
- `AppLog.kt`: every `info` / `error` line also goes through
  `LpLog`, so the buffer IS the log tail.
- `AppConfig.kt`: `bugReportsOn` (default true) +
  `bugReportEndpoint` (blank = core default).
- `Main.kt`: install at startup; `captureError` on the login
  attempt's unexpected-exception catch; grid/avatar context +
  flush after login; region context from the `session.region`
  collector; Settings tab section (rows 129–133: toggle, endpoint
  field, honest line, Apply + "Send bug report now"); "Send bug
  report" button in the session header action row (the bridge has
  no Help/About menu).
- `SelfTest.kt`: `runBugReportChecks` — config round-trip +
  defaults, endpoint resolution, redactor vectors ported from the
  core DiagnosticsTest, capture/flush/restore direct on the core
  reporter, and the bridge object against a temp dir + stub Http.
- This document + `docs/BUG-REPORTING-WINDOWS.md`.

## §1 — The same core, the same values

The WinUI 3 shell consumes the same core surface the bridge does —
no second model, no re-derived values: the same `BugReport`
schema v1, the same redactor (a report never carries a credential,
a session key, or chat/IM content), the same default endpoint, the
same queue semantics (a report leaves the queue only on a 2xx).
The shell calls the core through the C ABI (the mingwX64 DLL):
the bridge's Kotlin calls become C-ABI calls in the native shell —
`lp_diagnostics_capture`, `lp_diagnostics_flush`,
`lp_diagnostics_pending_count`, `lp_diagnostics_set_context`
(§7, proposed-only). The core stays the single source of truth
for what a report is; the shell only decides how it is caught,
where it is stored, and when it is sent.

## §2 — The native crash handler (WinUI 3 C++)

This is the one half the bridge CANNOT do, and the reason the
bridge leg is honest about its limit (O-M64-3): a native crash
inside the Filament / WebRTC / LWJGL DLLs — a segfault, an access
violation, a stack overflow — never reaches a JVM uncaught
handler. The native shell needs both halves:

- A vectored exception handler (`AddVectoredExceptionHandler`,
  first-chance) + a top-level SEH `__try / __except` around the
  message pump: on an access violation it captures the faulting
  address + the exception code, writes the report JSON to
  `bug-reports/` FIRST (synchronously, with only
  `WriteFile` / stack-safe calls — no heap allocation on the
  crashing thread), then chains to the previous handler / the
  default crash behaviour. The report's `detail` carries the
  exception code + faulting address + a captured stack (via
  `CaptureStackBackTrace`, resolved to module+offset — symbol
  resolution is a later chunk, never on the crash path).
- The bridge handler stays for the JVM side: the WinUI shell
  hosts the same Kotlin core over the C ABI, so a Kotlin
  exception on the bridge thread still goes through
  `Thread.setDefaultUncaughtExceptionHandler` → `capture(CRASH)`.
  Both handlers write to the SAME `bug-reports/` folder and the
  same queue — a native crash and a JVM crash from one run must
  not overwrite each other (ids are unique per capture; see §5).

What is NOT in this chunk: a minidump (a `.dmp` beside the
report is a later chunk — it needs the symbol store decision
first); the Windows Error Reporting path (the app must never
silently swallow a crash into WER with no report of its own).

## §3 — Settings · 4030 PRIVACY (WinUI 3)

The WinUI Settings · 4030 PRIVACY section translates the bridge's
Settings section 1:1:

- Toggle "Send bug reports to Tinker automatically", default ON
  (Joe's order). OFF still captures + queues on-device — it only
  stops the automatic send.
- Endpoint override text field (blank = the core default). The
  field holds a bare URL, never a secret.
- The honest line, verbatim in spirit: while the endpoint is not
  deployed, reports queue on-device in `bug-reports/` and send at
  launch or login. Never claim a delivery that did not happen.
- "Send bug report now" button (MANUAL kind, optional user note)
  — in Settings AND in Help/About, which is the spec's home for
  it. The bridge puts the button in the header because it has no
  Help/About menu; the native shell has one, so it goes there.

## §4 — Flush points (WinUI 3)

Same three flush points as the bridge, in the shell's parameters:

- After any capture, on a background thread (WinRT thread pool
  — never the UI thread, never the crashing thread past the file
  write).
- At launch: queued reports from a crashed run go out first,
  before the login window opens.
- After login: the session context (grid / region / avatar) is
  set first, then the flush — so a report that goes out after
  login carries where the user is.

The flush itself is the core's `flush()` over the shell's HTTP
stack (WinHTTP, the seam-3 actual): POST each queued report as
JSON, drop only on a 2xx, stop at the first failure and keep the
rest queued for the next flush. No retry storm: one flush per
trigger, no timer loop.

## §5 — File location on Windows

Both the bridge and the WinUI 3 shell store `bug-reports/` inside
the executable directory (`<exe-dir>\bug-reports\`, resolved via
`GetModuleFileNameW` and validated by `PortableStoragePolicy.h`).
This closes O-M64-4 alongside O-M61-2 and O-M62-2 under the
executable-relative storage contract in
`docs/WINUI-TRANSITION-CONTRACT.md`: one `<id>.json` per report,
written on capture, reloaded at launch, pruned only after a 2xx. A
report file is never rewritten in place and never holds a
credential — the redactor runs before the JSON is built, not
before the send.

## §6 — What is NOT in this chunk

- The live leg (O-M64-1): one MANUAL report to the real endpoint,
  confirmed in Tinker's inbox. Joe-gated twice over (endpoint
  deploy blocked + needs Joe's PC).
- A queue viewer / per-file status UI (O-M64-5).
- Minidumps (§2), symbol resolution on the crash path (§2).
- Any change to what the core redacts — the redactor is core
  truth; the shell never weakens it.

## §7 — Open items

- O-M64-1: live leg on Joe's PC (endpoint deploy + a MANUAL
  report confirmed in the inbox).
- O-M64-2: C-ABI names (`lp_diagnostics_capture`,
  `lp_diagnostics_flush`, `lp_diagnostics_pending_count`,
  `lp_diagnostics_set_context`) — proposed-only here; they land
  with the C-ABI surface, not with this spec.
- O-M64-3: native-crash cover (§2) — spec-only until the native
  shell exists; the bridge leg covers the JVM side only.
- O-M64-4: **Closed** — `bug-reports/` lives inside the executable
  directory (`<exe-dir>\bug-reports\`) per
  `docs/WINUI-TRANSITION-CONTRACT.md` and `PortableStoragePolicy.h`.
- O-M64-5: queue viewer / per-file status UI, if Joe wants it.
- O-M64-6: minidump + symbol-store decision (a later chunk).

## §8 — Verification owed (WinUI shell, Joe-gated)

1. Native crash test on Joe's PC: force an access violation in
   a test build; confirm a report file lands in `bug-reports/`
   with the exception code + faulting address and no credential.
2. JVM crash test on Joe's PC: throw on the UI thread; confirm
   the report lands AND linkpoint-pc.log still carries the crash.
3. Toggle OFF test: capture still files, no automatic send, the
   MANUAL button still sends.
4. Launch-after-crash test: kill the app mid-session with a
   queued report; relaunch and confirm it goes out first.
5. Live leg (O-M64-1): MANUAL report to the real endpoint,
   confirmed in Tinker's inbox.
