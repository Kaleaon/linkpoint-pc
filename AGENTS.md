# Local Verification Guide (`AGENTS.md`)

This guide documents the local pre-commit hooks, fast verification scripts, full bridge build/selftest commands, and Windows WinUI 3 shell verification steps so contributors and coding agents can achieve full parity with `.github/workflows/ci.yml` and `.github/workflows/winui-ci.yml` before pushing.

---

## 1. Activate Tracked Git Hooks

Run once per clone (works on Linux, macOS, and Windows Git Bash with no extra package managers):

```bash
git config core.hooksPath .githooks
```

`.githooks/pre-commit` uses only `bash`, `git`, and standard-library `python3`. On every commit it:

1. Runs `python3 tools/check-release-consistency.py` to verify that `LINKPOINT_PC_VERSION` in `Update.kt`, `update.json`, `README.md`, `SelfTest.kt`, and `winui/LinkpointWinUI/app.manifest` all agree.
2. Validates every staged `*.json` file (such as `update.json`) with `python3 -m json.tool`.
3. Detects staged changes under `winui/Strings/`, `winui/app-shell-catalog-manifest.json`, or `winui/generate_resw.py` and runs:
   ```bash
   python3 winui/generate_resw.py --check-only --base-seed "$BASE_SEED"
   ```
   When `BASE_SEED` is unset, the hook defaults to the sibling `../base-seed` directory (matching `winui/generate_resw.py`). If localization files are staged and neither path contains a valid `linkpoint-base` checkout, the hook aborts with instructions to set `BASE_SEED`.

> **Note:** `app/build.sh` is intentionally **not** run in `.githooks/pre-commit` because Kotlin compilation and selftests take minutes and require JDK 21 and standalone `kotlinc`.

---

## 2. Fast Local Verification Checks (Linux CI Parity)

These standalone Python checks match the verification steps in `.github/workflows/ci.yml` (`build-and-selftest` job) and can be run directly from the repository root without building the Kotlin JAR:

```bash
# 1. Release version consistency (Update.kt, update.json, README.md, SelfTest.kt, app.manifest)
python3 tools/check-release-consistency.py

# 2. Swing UI localization coverage (>= 95%)
python3 tools/check-swing-localization-coverage.py

# 3. Bridge module reachability from Main.kt
python3 tools/check-module-reachability.py

# 4. WinUI policy headers included, triaged, and gated
#    On pull requests, pass --base-ref <base-sha> (e.g. origin/main):
python3 tools/check-winui-policy-headers.py
python3 tools/check-winui-policy-headers.py --base-ref origin/main

# 5. Unverified-on-Windows marker count audit
python3 tools/audit-unverified-windows.py

# 6. WinUI C++ policy tests, manifest audit, and localization scan
python3 winui/verify_winui.py

# 7. Generated .resw catalogue check against linkpoint-base core inventory
python3 winui/generate_resw.py --check-only --base-seed ../base-seed

# 8. Generated canonical design tokens check against canonical-tokens.json
python3 tools/generate-design-tokens.py --check-only
```

---

## 3. Full Bridge Build & Selftest (Linux / macOS)

`.github/workflows/ci.yml` compiles `app/` against `Kaleaon/linkpoint-base` (pinned at `env.LINKPOINT_BASE_SHA` in `.github/workflows/ci.yml`, currently `f9daa79233e24170bab1e42f5ded162a552152f5`) using JDK 21 and standalone Kotlin compiler `2.4.21` (SHA-256 and URL in `app/deps.sha256`), then runs the non-network selftest:

```bash
BASE_SEED=/path/to/linkpoint-base \
KOTLINC=/path/to/kotlinc/bin/kotlinc \
JAVA_HOME=/path/to/jdk-21 \
bash app/build.sh
```

### Environment Variables (`app/build.sh`)

| Variable | Default in `app/build.sh` | Purpose |
|---|---|---|
| `BASE_SEED` | `../../linkpoint-repos-work/base-seed` (`$REPOS_WORK/base-seed`) | Path to the `Kaleaon/linkpoint-base` checkout (`src/commonMain/kotlin`, `src/javaMain/kotlin`, `src/jvmMain/kotlin`, and `src/commonMain/resources`). |
| `KOTLINC` | `$HOME/workspace/tools/kotlin/v2.4.21/kotlinc/bin/kotlinc` | Path to the standalone `kotlinc` executable (version `2.4.21`). The script resolves `lib/kotlinx-serialization-compiler-plugin.jar` relative to this executable, so it must point to the `bin/kotlinc` binary rather than a directory. |
| `JAVA_HOME` | `$HOME/workspace/tools/jdk21/jdk-21.0.13.1+2` | JDK 21 home directory; `$JAVA_HOME/bin` is prepended to `PATH`. |
| `JAVA_OPTS` | `-Xmx3g` | JVM heap flags passed to `kotlinc` (prevents `OutOfMemoryError` / exit code 137 during multi-platform body resolution). |
| `DEPS_DIR` | `app/.deps` | Cache directory for dependency JARs verified against `app/deps.sha256` (missing JARs are downloaded from Maven Central). |
| `SKIP_SELFTEST` | `0` | Set to `1` to build `app/build/linkpoint-pc.jar` without running `java -cp "$OUT_DIR/linkpoint-pc.jar:$CP" app.linkpoint.pc.MainKt --selftest`. |

---

## 4. Full Bridge Build & Selftest (Windows PowerShell)

Matches the `build-and-selftest-windows` job in `.github/workflows/ci.yml`:

```powershell
# Build and run the full selftest on Windows (JDK 21 + kotlinc 2.4.21)
& app\build-windows.ps1 -BaseSeed "<path>\linkpoint-base" -KotlincHome "<path>\kotlinc"

# Verify NTFS AtomicFiles and apply-update.bat staging/rollback on Windows
& tools\verify-windows-bridge.ps1
```

---

## 5. WinUI 3 Native Shell Verification (Windows)

Matches `.github/workflows/winui-ci.yml` (`windows-latest`, requires Visual Studio / MSBuild with C++20 and Windows App SDK support):

```powershell
# 1. Verify all 36 WinUI policy headers are registered and included
python tools/check-winui-policy-headers.py

# 2. Build and run WinUI policy header self-tests (Release, x64)
msbuild winui\PolicyTests\PolicyTests.vcxproj -m -p:Configuration=Release -p:Platform=x64
& winui\PolicyTests\bin\x64\Release\PolicyTests.exe

# 3. Restore NuGet packages (Windows App SDK + C++/WinRT)
msbuild winui\LinkpointWinUI.sln -t:Restore -p:Configuration=Release -p:Platform=x64

# 4. Build LinkpointWinUI and policy header check (Release, x64, /W4, NOMINMAX)
msbuild winui\LinkpointWinUI.sln -m -p:Configuration=Release -p:Platform=x64

# 5. Confirm PolicyHeaderCheck.obj and self-contained outputs were produced
Test-Path "winui\LinkpointWinUI\obj\x64\Release\PolicyHeaderCheck.obj"
foreach ($f in @("LinkpointWinUI.exe", "LinkpointWinUI.pri", "Microsoft.UI.Xaml.dll")) {
  Test-Path (Join-Path "winui\LinkpointWinUI\bin\x64\Release" $f)
}
```
