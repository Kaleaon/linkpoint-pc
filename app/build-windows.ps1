# Build the bridge app on Windows (CI): the native twin of build.sh.
#
# build.sh is the sandbox/Linux build. Running it under Git Bash on a
# Windows runner is a minefield of path translation (D:\ vs /d/),
# classpath separators (';' vs ':') and .bat invocation, so the
# GitHub Actions workflow uses this script instead. It does exactly
# what build.sh does: fetch the dependency jars, compile base
# commonMain+javaMain+jvmMain plus the app with standalone kotlinc
# (-Xmulti-platform + -Xcommon-sources), stamp the manifest, fold
# the base's commonMain resources into the jar, then run the full
# selftest with a Windows classpath.
param(
    [Parameter(Mandatory = $true)][string]$BaseSeed,
    [Parameter(Mandatory = $true)][string]$KotlincHome,
    [ValidateSet("x64", "arm64")]
    [string]$Arch = "x64",
    [switch]$RunBenchmark,
    [string]$BenchmarkOut = ""
)
$ErrorActionPreference = "Stop"

# Surface any failure as workflow annotations (::error:: lines are
# readable through the check-runs API, unlike the raw step log).
trap {
    Write-Host "::error::build-windows.ps1 failed: $($_.Exception.Message)"
    Write-Host "::error::at: $($_.InvocationInfo.PositionMessage)"
    Write-Host "::error::stack: $($_.ScriptStackTrace -replace "`n", ' | ')"
    exit 1
}

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$DepsDir = Join-Path $AppDir ".deps"
$ArchDepsDir = Join-Path $DepsDir $Arch
$OutDir = Join-Path $AppDir "build"
New-Item -ItemType Directory -Force $DepsDir, $ArchDepsDir, $OutDir | Out-Null

function Get-NativeJarArch {
    param([string]$FileName)
    if ($FileName -like "*-natives-windows-arm64.jar" -or $FileName -like "*-windows-aarch64.jar") {
        return "arm64"
    }
    if ($FileName -like "*-natives-windows.jar" -or $FileName -like "*-windows-x86_64.jar") {
        return "x64"
    }
    if ($FileName -like "*-natives-linux*.jar") {
        return "linux"
    }
    return "common"
}

function Initialize-MsvcEnvironment {
    param([string]$TargetArch = "x64")
    if (Get-Command cl.exe -ErrorAction SilentlyContinue) {
        return
    }
    $vswhereCandidates = @(
        (Join-Path ${env:ProgramFiles(x86)} "Microsoft Visual Studio\Installer\vswhere.exe"),
        (Join-Path $env:ProgramFiles "Microsoft Visual Studio\Installer\vswhere.exe")
    ) | Where-Object { $_ -and (Test-Path $_) }
    $vswhere = $vswhereCandidates | Select-Object -First 1
    if (-not $vswhere) {
        throw "cl.exe not found on PATH and vswhere.exe not found; run from a $TargetArch Visual Studio Developer shell or install MSVC Build Tools"
    }
    $requiredComponent = if ($TargetArch -eq "arm64") {
        "Microsoft.VisualStudio.Component.VC.Tools.ARM64"
    } else {
        "Microsoft.VisualStudio.Component.VC.Tools.x86.x64"
    }
    $vsInstallPath = (& $vswhere -latest -products * -requires $requiredComponent -property installationPath | Select-Object -First 1)
    if ($LASTEXITCODE -ne 0 -or -not $vsInstallPath) {
        throw "vswhere.exe could not locate a Visual Studio installation with MSVC $TargetArch tools ($requiredComponent)"
    }
    $vcvars = Join-Path $vsInstallPath.Trim() "VC\Auxiliary\Build\vcvarsall.bat"
    if (-not (Test-Path $vcvars)) {
        throw "vcvarsall.bat not found at $vcvars"
    }
    $vcvarsArch = if ($TargetArch -eq "arm64") {
        if ($env:PROCESSOR_ARCHITECTURE -eq "ARM64") { "arm64" } else { "amd64_arm64" }
    } else {
        "x64"
    }
    Write-Host "Initializing MSVC $TargetArch environment via $vcvars ($vcvarsArch) ..."
    $cmdLine = "call `"$vcvars`" $vcvarsArch >nul && set"
    $envLines = & cmd.exe /d /c $cmdLine
    if ($LASTEXITCODE -ne 0) {
        throw "vcvarsall.bat $vcvarsArch failed ($LASTEXITCODE)"
    }
    foreach ($line in $envLines) {
        $eq = $line.IndexOf('=')
        if ($eq -gt 0) {
            $varName = $line.Substring(0, $eq)
            $varVal = $line.Substring($eq + 1)
            [System.Environment]::SetEnvironmentVariable($varName, $varVal, "Process")
        }
    }
    if (-not (Get-Command cl.exe -ErrorAction SilentlyContinue)) {
        throw "cl.exe still not found on PATH after running $vcvars $vcvarsArch"
    }
}

# Dependency jars: verified against app/deps.sha256 (both fresh downloads and
# pre-existing cached files in app/.deps and app/.deps/<arch>).
$ManifestPath = Join-Path $AppDir "deps.sha256"
if (-not (Test-Path $ManifestPath)) { throw "Checksum manifest not found: $ManifestPath" }

$deps = @()
foreach ($rawLine in (Get-Content -Path $ManifestPath)) {
    $line = $rawLine.Trim()
    if (-not $line -or $line.StartsWith("#")) { continue }
    $parts = $line -split '\s+'
    if ($parts.Count -ne 3) { throw "Malformed line in deps.sha256: $rawLine" }
    $expectedSha = $parts[0].ToLowerInvariant()
    $name = $parts[1]
    $source = $parts[2]
    if ($expectedSha -notmatch '^[0-9a-f]{64}$') { throw "Invalid SHA-256 digest for ${name} in deps.sha256: $expectedSha" }
    if (-not $name.EndsWith(".jar")) { continue }
    $jarArch = Get-NativeJarArch -FileName $name
    if ($jarArch -eq "common") {
        $destDir = $DepsDir
    } elseif ($jarArch -eq $Arch) {
        $destDir = $ArchDepsDir
    } else {
        continue
    }
    $deps += ,@($name, $source, $expectedSha, $destDir)
}
if ($deps.Count -eq 0) { throw "No JAR dependencies found in $ManifestPath for arch $Arch" }
foreach ($d in $deps) {
    $name = $d[0]
    $mavenPath = $d[1]
    $expectedSha = $d[2]
    $destDir = $d[3]
    $file = Join-Path $destDir $name
    if (-not (Test-Path $file)) {
        Write-Host "fetch $name ($Arch)"
        Invoke-WebRequest "https://repo1.maven.org/maven2/$mavenPath" -OutFile $file
    }
    $actualSha = (Get-FileHash -Path $file -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha -ne $expectedSha) {
        Remove-Item -Force -ErrorAction SilentlyContinue $file
        throw "SHA-256 mismatch for ${name}: expected $expectedSha, got $actualSha"
    }
}
$cp = ($deps | ForEach-Object { Join-Path $_[3] $_[0] }) -join ";"

# Source lists: base commonMain is the -Xcommon-sources set; javaMain
# and jvmMain compile on the platform side, like build.sh.
$common = Get-ChildItem (Join-Path $BaseSeed "src\commonMain\kotlin") -Recurse -Filter *.kt
$sources = @($common) +
    @(Get-ChildItem (Join-Path $BaseSeed "src\javaMain\kotlin") -Recurse -Filter *.kt) +
    @(Get-ChildItem (Join-Path $BaseSeed "src\jvmMain\kotlin") -Recurse -Filter *.kt) +
    @(Get-ChildItem (Join-Path $AppDir "src\main\kotlin") -Recurse -Filter *.kt)
$sourcesFile = Join-Path $OutDir "sources.txt"
$sources | ForEach-Object { $_.FullName } | Set-Content -Path $sourcesFile -Encoding Ascii
$commonArg = ($common | ForEach-Object { $_.FullName }) -join ","

# Invoke the compiler directly with java, NOT through kotlinc.bat:
# PowerShell runs .bat files through cmd.exe, whose command line is
# capped at 8191 characters, and -Xcommon-sources alone is ~20 KB of
# file paths here (that cap is what killed the first CI builds --
# kotlinc exited 1 in seconds). A direct java launch takes the full
# CreateProcess limit instead.
$plugin = Join-Path $KotlincHome "lib\kotlinx-serialization-compiler-plugin.jar"
$jarPath = Join-Path $OutDir "linkpoint-pc.jar"
$compilerCp = (Get-ChildItem (Join-Path $KotlincHome "lib\*.jar") | ForEach-Object { $_.FullName }) -join ";"
$kotlincLog = Join-Path $OutDir "kotlinc.log"
& java -Xmx3g -cp $compilerCp org.jetbrains.kotlin.cli.jvm.K2JVMCompiler "@$sourcesFile" -cp $cp "-Xplugin=$plugin" -Xmulti-platform "-Xcommon-sources=$commonArg" -include-runtime -d $jarPath 2>&1 |
    ForEach-Object { "$_" } |
    Tee-Object -FilePath $kotlincLog
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed ($LASTEXITCODE)" }

# Scoped -Werror gate: fail the build on any Kotlin compiler warning originating
# in app\src\main\kotlin\ while allowing upstream linkpoint-base warnings to be
# reported separately without silencing app warnings.
$appWarnings = @(Get-Content -Path $kotlincLog | Where-Object { $_ -match '(^|[\\/])app[\\/]src[\\/]main[\\/]kotlin[\\/].*: warning:' })
if ($appWarnings.Count -gt 0) {
    foreach ($w in $appWarnings) {
        Write-Host "::error::$w"
    }
    throw "Kotlin compiler emitted $($appWarnings.Count) warning(s) in app\src\main\kotlin\ (treated as errors)"
}
$baseWarningCount = @(Get-Content -Path $kotlincLog | Where-Object { $_ -match ': warning:' }).Count
if ($baseWarningCount -gt 0) {
    Write-Host "Note: $baseWarningCount upstream Kotlin compiler warning(s) from linkpoint-base (0 in app\src\main\kotlin\)."
}

$jarExe = Join-Path $env:JAVA_HOME "bin\jar.exe"
Set-Content -Path (Join-Path $OutDir "manifest.mf") -Value "Main-Class: app.linkpoint.pc.MainKt`n" -Encoding Ascii
& $jarExe ufm $jarPath (Join-Path $OutDir "manifest.mf")
if ($LASTEXITCODE -ne 0) { throw "jar manifest update failed ($LASTEXITCODE)" }
# The base's commonMain resources (Windlight presets etc.) ride
# inside the jar -- see build.sh for the 6.0.3 bug this prevents.
& $jarExe uf $jarPath -C (Join-Path $BaseSeed "src\commonMain\resources") .
if ($LASTEXITCODE -ne 0) { throw "jar resources update failed ($LASTEXITCODE)" }

# Compile the native XInput JNI bridge into $OutDir (app/build) with static CRT
# (/MT) so clean Windows hosts without the VC++ redistributable can load it.
$xinputSrc = Join-Path $AppDir "src\main\native\xinput-bridge.c"
$xinputDll = Join-Path $OutDir "linkpoint-xinput.dll"
$xinputObj = Join-Path $OutDir "xinput-bridge.obj"
$xinputLib = Join-Path $OutDir "linkpoint-xinput.lib"
if (-not (Test-Path $xinputSrc)) { throw "Native XInput bridge source not found: $xinputSrc" }
if (-not $env:JAVA_HOME) { throw "JAVA_HOME is not set; required for JNI headers" }
$jniInclude = Join-Path $env:JAVA_HOME "include"
$jniWin32Include = Join-Path $jniInclude "win32"
if (-not (Test-Path $jniInclude) -or -not (Test-Path $jniWin32Include)) {
    throw "JDK JNI headers not found under JAVA_HOME ($env:JAVA_HOME)"
}
Initialize-MsvcEnvironment -TargetArch $Arch
Write-Host "Building $xinputDll ($Arch) ..."
Push-Location $OutDir
try {
    & cl.exe /nologo /LD /O2 /MT /W4 /I $jniInclude /I $jniWin32Include $xinputSrc "/Fo:$xinputObj" "/Fe:$xinputDll" /link "/IMPLIB:$xinputLib"
    if ($LASTEXITCODE -ne 0) { throw "cl.exe failed compiling xinput-bridge.c ($LASTEXITCODE)" }
} finally {
    Pop-Location
}
if (-not (Test-Path $xinputDll)) { throw "linkpoint-xinput.dll was not produced at $xinputDll" }

Write-Host "Built $jarPath and $xinputDll"
Write-Host "Running selftest (no network)..."
java "-Djava.library.path=$OutDir" -cp "$jarPath;$cp" app.linkpoint.pc.MainKt --selftest
if ($LASTEXITCODE -ne 0) { throw "selftest failed ($LASTEXITCODE)" }
Write-Host "Selftest passed."

if ($RunBenchmark) {
    $benchTarget = if ($BenchmarkOut) { $BenchmarkOut } else { Join-Path $OutDir "jvm-benchmark.json" }
    Write-Host "Running headless JVM benchmark (output: $benchTarget)..."
    java -cp "$jarPath;$cp" app.linkpoint.pc.MainKt --benchmark --json-out $benchTarget
    if ($LASTEXITCODE -ne 0) { throw "benchmark failed ($LASTEXITCODE)" }
    Write-Host "Benchmark passed."
}
