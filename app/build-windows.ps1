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
    [Parameter(Mandatory = $true)][string]$KotlincHome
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
$OutDir = Join-Path $AppDir "build"
New-Item -ItemType Directory -Force $DepsDir, $OutDir | Out-Null

# Dependency jars: the exact versions linkpoint-base declares
# (keep in step with build.sh).
$deps = @(
    @("kotlinx-coroutines-core-jvm-1.10.2.jar", "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2.jar"),
    @("kotlinx-serialization-core-jvm-1.8.1.jar", "org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.8.1/kotlinx-serialization-core-jvm-1.8.1.jar"),
    @("kotlinx-serialization-json-jvm-1.8.1.jar", "org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.8.1/kotlinx-serialization-json-jvm-1.8.1.jar"),
    @("atomicfu-jvm-0.29.0.jar", "org/jetbrains/kotlinx/atomicfu-jvm/0.29.0/atomicfu-jvm-0.29.0.jar"),
    @("kotlinx-datetime-jvm-0.6.2.jar", "org/jetbrains/kotlinx/kotlinx-datetime-jvm/0.6.2/kotlinx-datetime-jvm-0.6.2.jar"),
    @("lwjgl-3.3.6.jar", "org/lwjgl/lwjgl/3.3.6/lwjgl-3.3.6.jar"),
    @("lwjgl-3.3.6-natives-windows.jar", "org/lwjgl/lwjgl/3.3.6/lwjgl-3.3.6-natives-windows.jar"),
    @("lwjgl-opengl-3.3.6.jar", "org/lwjgl/lwjgl-opengl/3.3.6/lwjgl-opengl-3.3.6.jar"),
    @("lwjgl-opengl-3.3.6-natives-windows.jar", "org/lwjgl/lwjgl-opengl/3.3.6/lwjgl-opengl-3.3.6-natives-windows.jar"),
    @("lwjgl-jawt-3.3.6.jar", "org/lwjgl/lwjgl-jawt/3.3.6/lwjgl-jawt-3.3.6.jar"),
    @("lwjgl3-awt-0.2.1.jar", "org/lwjglx/lwjgl3-awt/0.2.1/lwjgl3-awt-0.2.1.jar"),
    @("jorbis-0.0.17.4.jar", "com/googlecode/soundlibs/jorbis/0.0.17.4/jorbis-0.0.17.4.jar"),
    @("webrtc-java-1.0.2.jar", "dev/onvoid/webrtc/webrtc-java/1.0.2/webrtc-java-1.0.2.jar"),
    @("webrtc-java-1.0.2-windows-x86_64.jar", "dev/onvoid/webrtc/webrtc-java/1.0.2/webrtc-java-1.0.2-windows-x86_64.jar"),
    @("jna-5.15.0.jar", "net/java/dev/jna/jna/5.15.0/jna-5.15.0.jar"),
    @("jna-platform-5.15.0.jar", "net/java/dev/jna/jna-platform/5.15.0/jna-platform-5.15.0.jar")
)
foreach ($d in $deps) {
    $file = Join-Path $DepsDir $d[0]
    if (-not (Test-Path $file)) {
        Write-Host "fetch $($d[0])"
        Invoke-WebRequest "https://repo1.maven.org/maven2/$($d[1])" -OutFile $file
    }
}
$cp = ($deps | ForEach-Object { Join-Path $DepsDir $_[0] }) -join ";"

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
# file paths here (that cap is what killed the first CI builds —
# kotlinc exited 1 in seconds). A direct java launch takes the full
# CreateProcess limit instead.
$plugin = Join-Path $KotlincHome "lib\kotlinx-serialization-compiler-plugin.jar"
$jarPath = Join-Path $OutDir "linkpoint-pc.jar"
$compilerCp = (Get-ChildItem (Join-Path $KotlincHome "lib\*.jar") | ForEach-Object { $_.FullName }) -join ";"
java -Xmx3g -cp $compilerCp org.jetbrains.kotlin.cli.jvm.K2JVMCompiler "@$sourcesFile" -cp $cp "-Xplugin=$plugin" -Xmulti-platform "-Xcommon-sources=$commonArg" -include-runtime -d $jarPath
if ($LASTEXITCODE -ne 0) { throw "kotlinc failed ($LASTEXITCODE)" }

$jarExe = Join-Path $env:JAVA_HOME "bin\jar.exe"
Set-Content -Path (Join-Path $OutDir "manifest.mf") -Value "Main-Class: app.linkpoint.pc.MainKt`n" -Encoding Ascii
& $jarExe ufm $jarPath (Join-Path $OutDir "manifest.mf")
if ($LASTEXITCODE -ne 0) { throw "jar manifest update failed ($LASTEXITCODE)" }
# The base's commonMain resources (Windlight presets etc.) ride
# inside the jar — see build.sh for the 6.0.3 bug this prevents.
& $jarExe uf $jarPath -C (Join-Path $BaseSeed "src\commonMain\resources") .
if ($LASTEXITCODE -ne 0) { throw "jar resources update failed ($LASTEXITCODE)" }

Write-Host "Built $jarPath"
Write-Host "Running selftest (no network)..."
java -cp "$jarPath;$cp" app.linkpoint.pc.MainKt --selftest
if ($LASTEXITCODE -ne 0) { throw "selftest failed ($LASTEXITCODE)" }
Write-Host "Selftest passed."
