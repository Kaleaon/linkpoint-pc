# Package the bridge app as a real Windows .exe (6.0.4+).
#
# Runs on a Windows machine with JDK 21 (in CI: the windows-latest
# GitHub Actions runner). Expects app/build/linkpoint-pc.jar to exist
# (app/build.sh) and the dependency jars in app/.deps (build.sh fetches
# them). Produces, next to this script's repo root:
#
#   dist/LinkpointPC/            jpackage app-image (LinkpointPC.exe,
#                                app/, runtime/)
#   dist/linkpoint-pc-app-<version>.zip
#                                the app-image contents at the zip root
#                                + LinkpointPC.bat + README.txt — the
#                                exact layout the in-app updater already
#                                knows how to install over an old copy.
#
# The exe pins -Duser.dir to the install root (the app-image's parent
# of app/), so linkpoint-pc.properties / linkpoint-pc.log / the updater
# keep living exactly where the .bat layout put them.
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version
)
$ErrorActionPreference = "Stop"

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoDir = Split-Path -Parent $AppDir
$DistDir = Join-Path $RepoDir "dist"
$ImageDir = Join-Path $DistDir "LinkpointPC"
$InputDir = Join-Path $DistDir "jpackage-input"

if (Test-Path $DistDir) { Remove-Item -Recurse -Force $DistDir }
New-Item -ItemType Directory -Force $InputDir | Out-Null

# jpackage input: the app jar plus every dependency jar, flat.
Copy-Item (Join-Path $AppDir "build\linkpoint-pc.jar") $InputDir
Get-ChildItem (Join-Path $AppDir ".deps\*.jar") | Copy-Item -Destination $InputDir

& jpackage `
    --type app-image `
    --name LinkpointPC `
    --dest $DistDir `
    --input $InputDir `
    --main-jar linkpoint-pc.jar `
    --main-class app.linkpoint.pc.MainKt `
    --java-options "-Duser.dir=`$APPDIR\.." `
    --vendor "Linkpoint" `
    --description "Linkpoint Viewer for Windows"
if ($LASTEXITCODE -ne 0) { throw "jpackage failed ($LASTEXITCODE)" }
if (-not (Test-Path (Join-Path $ImageDir "LinkpointPC.exe"))) { throw "LinkpointPC.exe was not produced" }

# Fallback launcher: prefer the exe; the old jre path stays for
# installs that predate the exe layout.
$bat = @"
@echo off
cd /d "%~dp0"
if exist "LinkpointPC.exe" (start "" "LinkpointPC.exe" & exit /b 0)
if exist "jre\bin\javaw.exe" (
  start "" "jre\bin\javaw.exe" -cp "app\linkpoint-pc.jar;app\lib\*" app.linkpoint.pc.MainKt
  exit /b 0
)
echo LinkpointPC.exe not found next to this file.
pause
"@
Set-Content -Path (Join-Path $ImageDir "LinkpointPC.bat") -Value $bat -Encoding Ascii
Copy-Item (Join-Path $AppDir "README.md") (Join-Path $ImageDir "README.txt")

# First-install path (O6 P1, pass 2): a jpackage installer .exe
# alongside the app-image. --win-per-user-install installs under
# %LOCALAPPDATA% without elevation, and a fixed --win-upgrade-uuid
# ensures Windows Installer upgrades the prior per-user installation in
# place across releases while user state stays safe in
# %LOCALAPPDATA%\Linkpoint. Soft-fail by design: if the installer step
# ever breaks on a future JDK, the release still ships the zip.
$WinUpgradeUuid = "8e4c9f72-6a1d-4b5e-9c3a-7f2e1d0b8a45"
& jpackage `
    --type exe `
    --name LinkpointPC `
    --dest $DistDir `
    --input $InputDir `
    --main-jar linkpoint-pc.jar `
    --main-class app.linkpoint.pc.MainKt `
    --java-options "-Duser.dir=`$APPDIR\.." `
    --vendor "Linkpoint" `
    --description "Linkpoint Viewer for Windows" `
    --app-version $Version `
    --win-per-user-install `
    --win-upgrade-uuid $WinUpgradeUuid `
    --win-shortcut
if ($LASTEXITCODE -ne 0) {
    Write-Warning "jpackage installer step failed ($LASTEXITCODE) - shipping the zip only"
} else {
    $installer = Get-ChildItem $DistDir -Filter "LinkpointPC-*.exe" | Select-Object -First 1
    if ($installer) { Write-Host "INSTALLER=$($installer.FullName)" }
}

$zip = Join-Path $DistDir "linkpoint-pc-app-$Version.zip"
Compress-Archive -Path (Join-Path $ImageDir "*") -DestinationPath $zip -CompressionLevel Optimal

# Audit the real release zip against the shipped-binary allowlist so no
# user-state store, log file, or updater artifact can ever ship in a release.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$allowedRootFiles = @("linkpointpc.exe", "linkpointpc.bat", "readme.txt")
$allowedRootDirs = @("app", "runtime")
$violations = New-Object System.Collections.Generic.List[string]
$archive = [System.IO.Compression.ZipFile]::OpenRead($zip)
try {
    if ($archive.Entries.Count -eq 0) {
        $violations.Add("<empty-zip>")
    }
    foreach ($entry in $archive.Entries) {
        $norm = $entry.FullName -replace '\\', '/'
        while ($norm.StartsWith("/")) { $norm = $norm.Substring(1) }
        while ($norm.StartsWith("./")) { $norm = $norm.Substring(2) }
        $isDir = $norm.EndsWith("/")
        $segments = @($norm.Split('/') | Where-Object { $_ -ne "" })
        $ok = $false
        if ($segments.Count -gt 0 -and -not ($segments -contains "." -or $segments -contains "..")) {
            $root = $segments[0].ToLowerInvariant()
            if ($segments.Count -eq 1) {
                $ok = if ($isDir) { $allowedRootDirs -contains $root } else { $allowedRootFiles -contains $root }
            } else {
                $ok = $allowedRootDirs -contains $root
            }
        }
        if (-not $ok) {
            $violations.Add($entry.FullName)
        }
    }
} finally {
    $archive.Dispose()
}
if ($violations.Count -gt 0) {
    throw "Release zip payload audit failed ($($violations.Count) disallowed entries): $($violations -join ', ')"
}

$sha = (Get-FileHash $zip -Algorithm SHA256).Hash.ToLower()
Write-Host "ZIP=$zip"
Write-Host "SHA256=$sha"
