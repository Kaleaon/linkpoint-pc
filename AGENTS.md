# Agent & Developer Verification Guide (`linkpoint-pc`)

This file documents the exact local commands that mirror `.github/workflows/lint.yml`, `.github/workflows/ci.yml`, and `.github/workflows/winui-ci.yml`. Run the relevant checks locally before pushing changes.

## Repository Formatting & Linter Configs

- `.editorconfig` — baseline whitespace, indentation, line-ending, and `ktlint` rules
- `detekt.yml` — Kotlin static analysis rules (`--build-upon-default-config`)
- `.clang-format` — C/C++ formatting rules (4-space LLVM/Attach, C++20)
- `ruff.toml` — Python lint & format rules (`py312`)
- `PSScriptAnalyzerSettings.psd1` — PowerShell analyzer rules (`Error` + `Warning`)
- `.yamllint.yml` — GitHub Actions workflow YAML lint rules

## 1. Lint Checks (`.github/workflows/lint.yml`)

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
shellcheck app/build.sh
```

### PowerShell (`pwsh` + `PSScriptAnalyzer 1.23.0`)

```powershell
Import-Module PSScriptAnalyzer
$results = @(
  'app/build-windows.ps1',
  'app/package-windows.ps1',
  'tools/verify-windows-bridge.ps1'
) | ForEach-Object { Invoke-ScriptAnalyzer -Path $_ -Settings PSScriptAnalyzerSettings.psd1 }
if ($results.Count -gt 0) {
  $results | Format-Table -AutoSize ScriptName, Line, Severity, RuleName, Message
  exit 1
}
```

### GitHub Actions YAML (`actionlint 1.7.7` + `yamllint 1.37.0`)

```bash
actionlint -shellcheck=shellcheck .github/workflows/*.yml
yamllint -c .yamllint.yml .github/workflows/*.yml
```

## 2. Build & Selftest Checks (`.github/workflows/ci.yml`)

### Linux Bridge Build + Scoped Kotlin Warning Gate + Selftest

`app/build.sh` compiles `linkpoint-base` (`commonMain`, `javaMain`, `jvmMain`) together with `app/src/main/kotlin/` using standalone `kotlinc 2.4.21`, treats any Kotlin compiler warning originating in `app/src/main/kotlin/` as a build error, and runs `--selftest`:

```bash
BASE_SEED=/path/to/linkpoint-base \
KOTLINC=/path/to/kotlinc/bin/kotlinc \
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 \
bash app/build.sh
```

Set `SKIP_SELFTEST=1` to compile and run the warning gate without executing `--selftest`.

### Windows Bridge Build + Scoped Kotlin Warning Gate + Selftest

```powershell
& app\build-windows.ps1 -BaseSeed C:\path\to\linkpoint-base -KotlincHome C:\path\to\kotlinc
```

### Fast Repository Consistency & WinUI Verification Gates

```bash
python3 winui/generate_resw.py --check-only --base-seed /path/to/linkpoint-base
python3 tools/generate-design-tokens.py --check-only
python3 tools/check-swing-localization-coverage.py
python3 tools/check-release-consistency.py
python3 tools/check-module-reachability.py
python3 tools/check-winui-policy-headers.py
python3 tools/audit-unverified-windows.py
python3 winui/verify_winui.py
python3 -m unittest winui/test_verify_winui.py
```

## 3. Native WinUI 3 Build (`.github/workflows/winui-ci.yml`, Windows only)

Both `winui/LinkpointWinUI/LinkpointWinUI.vcxproj` and `winui/PolicyTests/PolicyTests.vcxproj` enforce `/W4` (`<WarningLevel>Level4</WarningLevel>`) with `<TreatWarningAsError>true</TreatWarningAsError>`:

```powershell
msbuild winui\PolicyTests\PolicyTests.vcxproj -m -p:Configuration=Release -p:Platform=x64
& winui\PolicyTests\bin\x64\Release\PolicyTests.exe
msbuild winui\LinkpointWinUI.sln -t:Restore -p:Configuration=Release -p:Platform=x64
msbuild winui\LinkpointWinUI.sln -m -p:Configuration=Release -p:Platform=x64
```
