# Self-update — GitHub-release auto-check (C4)

Landed 2026-12-02 (Session 285, JOE DIRECTIVE item 2 gap closure C4).
Mirrors Android 93fcd098 ("Self-update: GitHub-release update popup
with download + installer hand-off") per
`~/workspace/goals/linkpoint-viewer-for-windows-continual-development/hidden_files/mirror76-windows-spec.md`
§5–§6. The cache piece (C3) landed first, in Session 284.

## What the bridge has now

- **Releases-API check, manifest fallback** (`Update.kt`,
  `PcReleaseInfo.kt`): the primary source is
  `GET https://api.github.com/repos/Kaleaon/linkpoint-pc/releases/latest`
  (public repo, no auth); when the API is unreachable, unparsable, or
  the release carries no verifiable zip, the committed `update.json`
  manifest is tried before reporting failure. When both name different
  versions the API wins and the disagreement is logged via AppLog, so
  a stale manifest is visible instead of silent (O-C76-2).
- **Auto-check** (`PcUpdateController.checkAuto`): once per launch, at
  login-window show, on a daemon thread — never blocks login. At most
  once every six hours (`AUTO_CHECK_INTERVAL_MS` = 21,600,000 ms,
  keyed on `AppConfig.updateLastCheckMs`); fully silent on failure.
  The check time is stamped when the check starts, so a failed check
  still counts as checked for the next six hours. The manual button
  always works.
- **Gate dialog** (Update now / Skip this version / Later) with the
  trunk's copy shape; a skipped tag never hides a newer release.
- **Download + install**: the release zip is downloaded with progress,
  refused when the byte count differs from the API-reported size, SHA-256
  verified, extracted with `Path.normalize()` + `startsWith(rootPath)`
  zip-slip protection and `payloadStateViolations` state-row auditing
  (refusing any entry that escapes `update-staging/` or touches user
  state files), and handed to the hardened `apply-update.bat`. Failed
  states show a plain-language dialog with Retry / Dismiss.
- **Scoped mirror swap + copy-failure restore** (`Update.kt`):
  `apply-update.bat` waits on the exact PID, backs up the current
  shipped files into `update-rollback/`, and swaps `app/` and `runtime/`
  using `robocopy /MIR` (treating exit codes `>= 8` as errors, up to 5
  retries) plus explicit verified `copy /Y` calls for `LinkpointPC.exe`,
  `LinkpointPC.bat`, and `README.txt`. `robocopy /MIR` is never run on
  the install root directory, so user state files
  (`linkpoint-pc.properties`, `linkpoint-layout.properties`,
  `linkpoint-pc.log`, `update-apply.log`, `chat-history-*`) remain
  untouched. If all 5 swap attempts fail, `:copyfailed` automatically
  restores `update-rollback/`, clears `linkpoint-pending-update.txt`,
  logs the recovery to `update-apply.log`, and relaunches the prior
  version. `rollbackScriptText` uses the same scoped `robocopy /MIR`
  strategy so stale files added by a failed release do not survive
  rollback.
- **Detached startup watchdog + layered recovery**:
  - After relaunching the new version, `apply-update.bat` captures the
    relaunched PID via `tasklist` and polls up to 60 seconds for
    `linkpoint-first-run-<version>.marker`. If the new process exits
    without writing the marker, the watchdog automatically restores
    `update-rollback/`, clears `linkpoint-pending-update.txt`, logs the
    recovery, and relaunches the prior version (never interrupting an
    already running session).
  - If `LoginWindow` throws before opening on a later launch while
    `linkpoint-pending-update.txt` and `update-rollback/` exist,
    `Main.kt` offers immediate rollback via `rollbackScriptText`.
  - `LinkpointPC.bat` checks for an unverified pending update with
    `update-rollback/` on manual launches (or `--rollback`) so users can
    recover even after a reboot when `LinkpointPC.exe` cannot start.
- **Inline status line** in the session-window header beside the
  Check for Updates button (Checking… / "You're on the latest version
  — v…" / Failed + click-to-retry), mirroring the trunk's
  `UpdateSettingsRow` placement by the version line. The login window
  keeps its `v…` label as its version line; no second label is added.
- **No `NeedsInstallPermission` state**: Windows has no per-app install
  grant. The bridge's equivalent is the apply-script launch-failure
  path, which already keeps the app running with an error dialog.

## Windows verification checklist

1. **Copy-failure recovery**: hold a file lock on `app/linkpoint-pc.jar`
   during `apply-update.bat`; verify 5 retry attempts in
   `update-apply.log`, automatic restore from `update-rollback/`,
   removal of `linkpoint-pending-update.txt`, and relaunch of the prior
   version.
2. **Pre-login crash watchdog**: stage a build that exits before
   `LoginWindow.show()` writes `linkpoint-first-run-<version>.marker`;
   verify `apply-update.bat` restores `update-rollback/` and relaunches
   the prior version within 65 seconds.
3. **Post-reboot / `LoginWindow` crash recovery**: trigger an exception
   in `LoginWindow` while `linkpoint-pending-update.txt` and
   `update-rollback/` exist and verify the rollback prompt in `Main.kt`;
   also run `LinkpointPC.bat` manually and confirm the pre-launch
   recovery prompt restores the prior version.
4. **User state preservation**: hash `linkpoint-pc.properties`,
   `linkpoint-layout.properties`, `linkpoint-pc.log`, and
   `chat-history-*` before and after swap, failed swap, and rollback to
   confirm byte-for-byte preservation.

## What is NOT ported (decisions, not oversights)

- `runFromVersion` / `installedRun` (Android's `2.0.0.<run>` /
  versionCode−1000 rule): the bridge has no versionCode; availability
  compares the release tag against `LINKPOINT_PC_VERSION` with the
  existing dotted-numeric `isNewerVersion` (O-C76-1).
- Android's org.json test dependency: the bridge parses with
  kotlinx.serialization.json, the same parser the manifest uses.
- The digest rule is strict, like the trunk: `sha256:<64 hex>` with a
  lowercase prefix; an uppercase prefix, another algorithm, a short
  hex, or a missing digest yields no sha — and a release with no sha
  is never applied.

## Honest limits

- Local staging & rollback swaps (`apply-update.bat` and `rollback-update.bat`,
  including PID wait, `robocopy` backup into `update-rollback/`, `xcopy` swap,
  `linkpoint-pending-update.txt`, `linkpoint-pc.properties` preservation, and restore)
  are verified on `windows-latest` in `.github/workflows/ci.yml` via
  `tools/verify-windows-bridge.ps1`. End-to-end downloads of a live GitHub
  Release zip remain operator-verified on a real PC.
- WinUI 3 policy headers compile on `windows-latest` in
  `.github/workflows/winui-ci.yml`, while the full WinUI 3 runtime shell
  remains unshipped pending the parity gates in
  `docs/WINUI-TRANSITION-CONTRACT.md`. The WinUI 3 shell re-expresses the
  same updater surface (same states, same 6 h throttle, same skip-tag rule,
  same per-platform releases URL); the bridge's `apply-update.bat` constants
  (PID wait, copy retries, `update-apply.log` receipt) are the behavioural pin
  the WinUI path must match. The release artifacts remain the signed per-user
  installer `.exe` and portable `.zip`.
- If the apply script fails on Joe's machine, the only record is the
  local `update-apply.log` — nothing comes back to Tinker (the
  bug-reporting core could carry it; follow-up, not this landing).

## Verification

Scratch kotlinc build against base snapshot 9ab9dd4 (fixed
`hidden_files/build.sh`, zero downloads): SELFTEST 1852 PASS, 0 FAIL
(1809 → 1852, all 43 new c76 checks green). See
`hidden_files/session285-build.log`.

## Files

- NEW `PcReleaseInfo.kt` — pure release-JSON parsing + zip select +
  availability + progress math (delete if base commonMain ever lands
  a release-info parser, O-C76-3).
- `Update.kt` — `PC_LATEST_RELEASE_URL`, `AUTO_CHECK_INTERVAL_MS`,
  `Updater.fetchLatestRelease` / `fetchBestRelease`, `PcUpdateState`,
  `pcUpdateStatusText`, `PcUpdateController`, gate + Failed dialogs;
  `downloadAndApply` gains the size check + Retry. The old
  manifest-only `checkForUpdatesInteractive` is removed; both buttons
  now call the controller's manual check.
- `AppConfig.kt` — `updateLastCheckMs` (clamped ≥ 0 on load) +
  `updateSkippedTag`, round-tripped in `toProperties` /
  `fromProperties`.
- `Main.kt` — controller owned by `LoginWindow` (shared with its
  `SessionWindow`); auto-check at login-window show; both buttons
  rewired; session-header status label + click-to-retry.
- `SelfTest.kt` — `runMirrorCycle76UpdateChecks`, c76-1..c76-10.
- `README.md` — the M6 paragraph now describes the releases-API
  check + auto-check (Android README parity).

## Release sequence (O6 pass 2, audit L3c)

1. **Release-prep commit** (one commit, all surfaces): bump
   `LINKPOINT_PC_VERSION` in `Update.kt` (the canonical source), the
   shipped-one literal in `SelfTest.kt` ("the running version is the
   shipped one"), the README current-release line, and the WinUI
   `app.manifest` assemblyIdentity (four-part form, e.g. `6.0.6.0`).
   Verify the four source surfaces locally before tagging with
   `python3 tools/check-release-consistency.py --pre-release --expected-version <version>`
   (this checks all four source surfaces even while `update.json` still
   holds the previous release). Do NOT hand-edit `update.json`.
2. Expect a **red window** in `ci.yml` between the prep commit and
   the release: its consistency check runs `tools/check-release-consistency.py`
   with no flags, compares `update.json` against the new constant, and
   fails until step 4 rewrites the manifest. That window is known and
   accepted (audit §5).
3. **Tag `v<version>`** on the prep commit (or run the workflow
   manually with that version). Immediately after checkout (before JDK
   and Kotlin setup), `build-release.yml` runs two fail-fast gates:
   - `tools/check-release-consistency.py --pre-release --expected-version <version>`
     to verify `Update.kt`, `SelfTest.kt`, `README.md`, and
     `winui/LinkpointWinUI/app.manifest` all match `<version>`, and
   - `winui/generate_resw.py --check-only --base-seed linkpoint-base`
     to verify the generated `.resw` localization catalogs and JVM shell
     bundle have not drifted from `linkpoint-base` or
     `winui/app-shell-catalog-manifest.json`.
   If both gates pass, the workflow builds and selftests on Windows
   (`x64` and `arm64`), packages the portable zip
   (`linkpoint-pc-portable-<version>-<arch>.zip`) and updater zip
   (`linkpoint-pc-app-<version>-<arch>.zip`), writes per-arch
   `dist/SHA256SUMS.txt` (lowercase SHA-256 digests in GNU coreutils
   format), audits both zip payloads, and hands the signed archives to
   the `publish` job. The `publish` job generates a combined
   `SHA256SUMS.txt` covering all `x64` and `arm64` zips, signs SLSA
   build provenance attestations for all four packaged zips via
   `actions/attest-build-provenance`, and publishes the archives
   together with `SHA256SUMS.txt` on GitHub Releases (verifiable with
   `Get-FileHash` and `gh attestation verify <file> --repo Kaleaon/linkpoint-pc`).
4. After publishing, `build-release.yml` rewrites `update.json` with
   the real SHA-256, runs the full `tools/check-release-consistency.py`
   check (with no flags, verifying `update.json` and all four source
   surfaces together), and only then commits and pushes `update.json`
   to `main` — CI goes green again and installed copies start offering
   the update.
