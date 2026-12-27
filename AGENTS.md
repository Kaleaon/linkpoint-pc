# Local Verification Guide (`AGENTS.md`)

This guide documents the local pre-commit hooks, multi-language lint checks, fast verification scripts, full bridge build/selftest commands, Linkpoint Diagnostics checks, and Windows WinUI 3 shell verification steps so contributors and coding agents can achieve full parity with `.github/workflows/lint.yml`, `.github/workflows/ci.yml`, `.github/workflows/build-diagnostics.yml`, and `.github/workflows/winui-ci.yml` before pushing.

---

## 1. Activate Tracked Git Hooks

Run once per clone (works on Linux, macOS, and Windows Git Bash with no extra package managers):

```bash
git config core.hooksPath .githooks
```

`.githooks/pre-commit` uses only `bash`, `git`, and standard-library `python3`. On every commit it:

1. Runs `python3 tools/check-release-consistency.py` to verify that `LINKPOINT_PC_VERSION` in `Update.kt`, `update.json`, `README.md`, `SelfTest.kt`, and `winui/LinkpointWinUI/app.manifest` all agree.
2. Runs `python3 tools/generate-design-tokens.py --check-only` to verify generated canonical design tokens match `canonical-tokens.json`.
3. Runs `python3 tools/check-swing-localization-coverage.py` to enforce Swing UI localization coverage (`>= 95%`).
4. Runs `python3 tools/check-module-reachability.py` to verify bridge module reachability from `Main.kt`.
5. Runs `python3 tools/check-winui-policy-headers.py` (without `--base-ref`) to verify WinUI policy headers are included, triaged, and gated without requiring a fetched remote base SHA.
6. Runs `python3 tools/audit-unverified-windows.py` to audit unverified-on-Windows marker counts.
7. Validates every staged `*.json` file (such as `update.json`) with `python3 -m json.tool`.
8. Detects staged changes under `winui/Strings/`, `winui/app-shell-catalog-manifest.json`, or `winui/generate_resw.py` and runs:
   ```bash
   python3 winui/generate_resw.py --check-only --base-seed "$BASE_SEED"
   ```
   When `BASE_SEED` is unset, the hook defaults to the sibling `../base-seed` directory (matching `winui/generate_resw.py`). If localization files are staged and neither path contains a valid `linkpoint-base` checkout, the hook aborts with instructions to set `BASE_SEED`.

> **Note:** `app/build.sh` and `winui/test_verify_winui.py` are intentionally **not** run in `.githooks/pre-commit` because Kotlin compilation/selftests take minutes (requiring JDK 21 and standalone `kotlinc`) and the WinUI verifier tests require a local C++ compiler (`g++` or `clang++`).

---

## 2. Multi-Language Lint & Format Checks (`.github/workflows/lint.yml`)

### Repository Formatting & Linter Configs

- `.editorconfig` — baseline whitespace, indentation, line-ending, and `ktlint` rules
- `detekt.yml` — Kotlin static analysis rules (`--build-upon-default-config`)
- `.clang-format` — C/C++ formatting rules (4-space LLVM/Attach, C++20)
- `ruff.toml` — Python lint & format rules (`py312`)
- `PSScriptAnalyzerSettings.psd1` — PowerShell analyzer rules (`Error` + `Warning`)
- `.yamllint.yml` — YAML lint rules for GitHub Actions workflows and root YAML configs

### Kotlin (`ktlint 1.5.0` + `detekt 1.23.8`)

```bash
ktlint "app/src/main/kotlin/**/*.kt"
# Auto-fix formatting issues:
ktlint --format "app/src/main/kotlin/**/*.kt"

detekt-cli --build-upon-default-config --config detekt.yml --input app/src/main/kotlin
```

### C and C++ (`clang-format` + strict `clang++` warning sweep)

```bash
# Check formatting across all .h, .cpp, and .c files:
find app/src/main/native winui -type f \( -name '*.h' -o -name '*.cpp' -o -name '*.c' \) -print0 \
  | xargs -0 clang-format --dry-run --Werror

# Auto-format all C/C++ files:
find app/src/main/native winui -type f \( -name '*.h' -o -name '*.cpp' -o -name '*.c' \) -print0 \
  | xargs -0 clang-format -i

# Strict C++20 syntax & warning sweep over standalone WinUI policy headers:
for header in winui/LinkpointWinUI/*Policy.h winui/LinkpointWinUI/AsciiStringUtils.h winui/LinkpointWinUI/CinematicLook.h; do
  printf '#include "%s"\n' "$(basename "$header")" \
    | clang++ -std=c++20 -Wall -Wextra -Wconversion -Wsign-conversion -Wshadow -Wold-style-cast -Werror \
        -fsyntax-only -I winui/LinkpointWinUI -x c++ -
done
```

### Python (`ruff`)

```bash
ruff check --config ruff.toml tools/ winui/
ruff format --check --config ruff.toml tools/ winui/

# Auto-format Python files:
ruff format --config ruff.toml tools/ winui/
```

### Shell (`shellcheck`)

```bash
shellcheck app/build.sh .githooks/pre-commit
```

### PowerShell (`pwsh` + `PSScriptAnalyzer 1.23.0`)

```powershell
Import-Module PSScriptAnalyzer
$scripts = @(git ls-files '*.ps1' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
if ($LASTEXITCODE -ne 0) { throw "git ls-files '*.ps1' failed ($LASTEXITCODE)." }
if ($scripts.Count -eq 0) { throw "No tracked PowerShell scripts (*.ps1) found." }
$results = $scripts | ForEach-Object { Invoke-ScriptAnalyzer -Path $_ -Settings PSScriptAnalyzerSettings.psd1 }
if ($results.Count -gt 0) {
  $results | Format-Table -AutoSize ScriptName, Line, Severity, RuleName, Message
  exit 1
}
```

### GitHub Actions & Root YAML (`actionlint 1.7.7` + `yamllint 1.37.0`)

```bash
actionlint -shellcheck=shellcheck .github/workflows/*.yml
yamllint -c .yamllint.yml .github/workflows/*.yml detekt.yml .yamllint.yml
```

### Java (`javac -Xlint:all -Werror`, JDK 21)

```bash
# LinkpointDiagnostics.java (requires the 4 pinned LWJGL API JARs from app/deps.sha256,
# e.g. already downloaded into app/.deps by app/build.sh):
javac -Xlint:all -Werror \
  -cp "app/.deps/lwjgl-3.3.6.jar:app/.deps/lwjgl-opengl-3.3.6.jar:app/.deps/lwjgl-jawt-3.3.6.jar:app/.deps/lwjgl3-awt-0.2.1.jar" \
  -d "$(mktemp -d)" \
  diagnostics/src/main/java/app/linkpoint/diag/LinkpointDiagnostics.java

# tools/VerifyWindowsNtfs.java (run after app/build.sh produces app/build/linkpoint-pc.jar and app/.deps/*;
# checked in .github/workflows/ci.yml):
javac -Xlint:all -Werror \
  -cp "app/build/linkpoint-pc.jar:app/.deps/*" \
  -d "$(mktemp -d)" \
  tools/VerifyWindowsNtfs.java
```

---

## 3. Fast Local Verification Checks (Linux CI Parity)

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

# 6. WinUI C++ policy tests, manifest audit, and localization scan (+ unit tests)
python3 winui/verify_winui.py
python3 -m unittest winui/test_verify_winui.py

# 7. Generated .resw catalogue check against linkpoint-base core inventory
python3 winui/generate_resw.py --check-only --base-seed ../base-seed

# 8. Generated canonical design tokens check against canonical-tokens.json
python3 tools/generate-design-tokens.py --check-only

# 9. Benchmark budget evaluator unit tests
python3 -m unittest tools/test_evaluate_benchmarks.py

# 10. GitHub Actions SHA pinning and checkout credential hardening (+ unit tests)
python3 tools/check-workflow-pinning.py
python3 -m unittest tools/test_check_workflow_pinning.py
```

---

## 4. Full Bridge Build & Selftest (Linux / macOS)

`.github/workflows/ci.yml` compiles `app/` against `Kaleaon/linkpoint-base` (pinned at `env.LINKPOINT_BASE_SHA` in `.github/workflows/ci.yml`, currently `f9daa79233e24170bab1e42f5ded162a552152f5`) using JDK 21 and standalone Kotlin compiler `2.4.21` (SHA-256 and URL in `app/deps.sha256`), treats any Kotlin compiler warning originating in `app/src/main/kotlin/` as a build error, and runs the non-network selftest:

```bash
BASE_SEED=/path/to/linkpoint-base \
KOTLINC=/path/to/kotlinc/bin/kotlinc \
JAVA_HOME=/path/to/jdk-21 \
bash app/build.sh

# Build, run selftest, collect median-of-N JVM benchmarks, and enforce budgets:
BASE_SEED=/path/to/linkpoint-base \
KOTLINC=/path/to/kotlinc/bin/kotlinc \
JAVA_HOME=/path/to/jdk-21 \
bash app/build.sh --benchmark --benchmark-out /tmp/jvm-benchmark.json
python3 tools/evaluate-benchmarks.py \
  --budgets benchmarks/budgets.json \
  --report /tmp/jvm-benchmark.json \
  --measure-size app_jar_mb=app/build/linkpoint-pc.jar
```

### Environment Variables (`app/build.sh`)

| Variable | Default in `app/build.sh` | Purpose |
|---|---|---|
| `BASE_SEED` | `../../linkpoint-repos-work/base-seed` (`$REPOS_WORK/base-seed`) | Path to the `Kaleaon/linkpoint-base` checkout (`src/commonMain/kotlin`, `src/javaMain/kotlin`, `src/jvmMain/kotlin`, and `src/commonMain/resources`). |
| `KOTLINC` | `$HOME/workspace/tools/kotlin/v2.4.21/kotlinc/bin/kotlinc` | Path to the standalone `kotlinc` executable (version `2.4.21`). The script resolves `lib/kotlinx-serialization-compiler-plugin.jar` relative to this executable, so it must point to the `bin/kotlinc` binary rather than a directory. |
| `JAVA_HOME` | `$HOME/workspace/tools/jdk21/jdk-21.0.13.1+2` | JDK 21 home directory; `$JAVA_HOME/bin` is prepended to `PATH`. |
| `JAVA_OPTS` | `-Xmx3g` | JVM heap flags passed to `kotlinc` (prevents `OutOfMemoryError` / exit code 137 during multi-platform body resolution). |
| `DEPS_DIR` | `app/.deps` | Cache directory for dependency JARs verified against `app/deps.sha256` (missing JARs are downloaded from Maven Central). |
| `SKIP_SELFTEST` | `0` | Set to `1` to build `app/build/linkpoint-pc.jar` and run the scoped Kotlin warning gate without executing `java -cp "$OUT_DIR/linkpoint-pc.jar:$CP" app.linkpoint.pc.MainKt --selftest`. |

---

## 5. Full Bridge Build & Selftest (Windows PowerShell)

Matches the `build-and-selftest-windows` job in `.github/workflows/ci.yml` (including the scoped Kotlin warning-as-error gate for `app/src/main/kotlin/`).

**Prerequisites:** JDK 21 (with `JAVA_HOME` set for JNI headers), standalone `kotlinc 2.4.21`, and the **x64 MSVC toolchain** (`cl.exe` on `PATH` via a Visual Studio x64 Developer PowerShell or `vcvars64.bat`, matching `ilammy/msvc-dev-cmd@v1` in `.github/workflows/ci.yml`; if `cl.exe` is not already on `PATH`, `app/build-windows.ps1` attempts to locate Visual Studio / MSVC x64 Build Tools via `vswhere.exe` and `vcvars64.bat`) to compile `app/src/main/native/xinput-bridge.c` into `linkpoint-xinput.dll`:

```powershell
# Build, run the full selftest, and collect JVM benchmarks on Windows (JDK 21 + kotlinc 2.4.21)
& app\build-windows.ps1 -BaseSeed "<path>\linkpoint-base" -KotlincHome "<path>\kotlinc" `
  -RunBenchmark -BenchmarkOut "benchmark-reports-windows\jvm-benchmark-windows.json"

# Verify NTFS AtomicFiles and apply-update.bat staging/rollback on Windows
& tools\verify-windows-bridge.ps1

# Enforce Windows JVM benchmark and JAR size budgets
python tools\evaluate-benchmarks.py `
  --budgets benchmarks\budgets.json `
  --report "benchmark-reports-windows\jvm-benchmark-windows.json" `
  --measure-size "app_jar_mb=app\build\linkpoint-pc.jar"
```

---

## 6. WinUI 3 Native Shell Verification (Windows)

Matches `.github/workflows/winui-ci.yml` (`windows-latest`, requires Visual Studio / MSBuild with C++20 and Windows App SDK support). Both `winui/LinkpointWinUI/LinkpointWinUI.vcxproj` and `winui/PolicyTests/PolicyTests.vcxproj` enforce `/W4` (`<WarningLevel>Level4</WarningLevel>`) with `<TreatWarningAsError>true</TreatWarningAsError>`:

```powershell
# 1. Verify all 36 WinUI policy headers are registered and included
python tools/check-winui-policy-headers.py

# 2. Build and run WinUI policy header self-tests (Release, x64)
msbuild winui\PolicyTests\PolicyTests.vcxproj -m -p:Configuration=Release -p:Platform=x64
& winui\PolicyTests\bin\x64\Release\PolicyTests.exe

# 3. Restore NuGet packages (Windows App SDK + C++/WinRT)
msbuild winui\LinkpointWinUI.sln -t:Restore -p:Configuration=Release -p:Platform=x64

# 4. Build LinkpointWinUI and policy header check (Release, x64, /W4 /WX, NOMINMAX)
msbuild winui\LinkpointWinUI.sln -m -p:Configuration=Release -p:Platform=x64

# 5. Confirm PolicyHeaderCheck.obj and self-contained outputs were produced
Test-Path "winui\LinkpointWinUI\obj\x64\Release\PolicyHeaderCheck.obj"
foreach ($f in @("LinkpointWinUI.exe", "LinkpointWinUI.pri", "Microsoft.UI.Xaml.dll")) {
  Test-Path (Join-Path "winui\LinkpointWinUI\bin\x64\Release" $f)
}
```

---

## 7. Linkpoint Diagnostics Verification (`.github/workflows/ci.yml` & `.github/workflows/build-diagnostics.yml`)

The Linux `build-and-selftest` job in `.github/workflows/ci.yml` (and the manual Windows installer workflow in `.github/workflows/build-diagnostics.yml`) resolves the pinned LWJGL JARs dynamically from `app/deps.sha256`, verifies their SHA-256 checksums, compiles `diagnostics/src/main/java/app/linkpoint/diag/LinkpointDiagnostics.java` with `javac -Xlint:all -Werror`, and executes `--selftest` headlessly.

Run the exact same check locally from the repository root (reuses `app/.deps` populated by `app/build.sh`, downloading and verifying any missing LWJGL JARs from Maven Central):

```bash
set -euo pipefail
mkdir -p app/.deps /tmp/diagnostics-out
cp_entries=()
while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line="${raw_line%$'\r'}"
  line="${line#"${line%%[![:space:]]*}"}"
  case "$line" in ""|\#*) continue ;; esac
  read -r expected_sha name maven_path <<< "$line"
  if [[ "$name" =~ ^(lwjgl|lwjgl-opengl|lwjgl-jawt|lwjgl3-awt)-[0-9].*\.jar$ ]] && [[ "$name" != *-natives-* ]]; then
    jar_path="app/.deps/${name}"
    if [ ! -f "$jar_path" ]; then
      curl -fsSL -o "$jar_path" "https://repo1.maven.org/maven2/${maven_path}"
    fi
    actual_sha="$(sha256sum "$jar_path" | awk '{print tolower($1)}')"
    expected_sha="$(printf '%s' "$expected_sha" | tr '[:upper:]' '[:lower:]')"
    if [ "$actual_sha" != "$expected_sha" ]; then
      rm -f "$jar_path"
      echo "ERROR: SHA-256 mismatch for $name" >&2
      exit 1
    fi
    cp_entries+=("$jar_path")
  fi
done < app/deps.sha256
[ "${#cp_entries[@]}" -eq 4 ]
diag_cp="$(IFS=:; printf '%s' "${cp_entries[*]}")"
javac -Xlint:all -Werror -cp "$diag_cp" -d /tmp/diagnostics-out \
  diagnostics/src/main/java/app/linkpoint/diag/LinkpointDiagnostics.java
java -cp "/tmp/diagnostics-out:${diag_cp}" app.linkpoint.diag.LinkpointDiagnostics --selftest
```

---

## 8. Automated Dependency Updates (`.github/dependabot.yml`)

`.github/dependabot.yml` configures Dependabot (`package-ecosystem: "github-actions"`, `directory: "/"`) to open weekly pull requests updating both tagged and SHA-pinned actions across all workflows in `.github/workflows/`. Routine `minor` and `patch` bumps are grouped into a single PR, while `major` updates open separate PRs for review (capped at 5 open PRs to avoid saturating `windows-latest` runners).

- **Release workflow note:** `.github/workflows/build-release.yml` triggers only on `v*` tags and `workflow_dispatch`, so Dependabot PRs touching `build-release.yml` do not run release jobs automatically and require manual review or a `workflow_dispatch` test run.
- **Manually maintained dependencies:**
  - `winui/LinkpointWinUI/LinkpointWinUI.vcxproj` NuGet `PackageReference` items (`Microsoft.WindowsAppSDK`, `Microsoft.Windows.CppWinRT`, `Microsoft.Web.WebView2`) are manually maintained because Dependabot NuGet does not support `.vcxproj` files (`dependabot/dependabot-core#9711`).
  - `app/deps.sha256` is manually maintained because it is a custom SHA-256 checksum manifest for the standalone Kotlin compiler and Maven Central JARs.
