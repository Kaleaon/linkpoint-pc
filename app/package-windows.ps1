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
# installs that predate the exe layout. Includes a pre-launch recovery
# check so manual launches can restore update-rollback/ if an unverified
# update failed after a reboot.
$bat = @"
@echo off
setlocal
cd /d "%~dp0"
if /I "%~1"=="--from-updater" goto launch
if not exist "linkpoint-pending-update.txt" goto launch
if not exist "update-rollback" goto launch
set PENDING=
set /p PENDING=<"linkpoint-pending-update.txt"
if not defined PENDING goto launch
if exist "linkpoint-first-run-%PENDING%.marker" goto launch
if /I "%~1"=="--rollback" goto do_rollback
echo Linkpoint %PENDING% has not completed a verified launch.
choice /C YN /M "Restore the previous version from update-rollback before starting"
if errorlevel 2 goto launch
:do_rollback
echo [%DATE% %TIME%] launcher: restoring update-rollback for unverified %PENDING% >> "update-apply.log"
ver >nul
if exist "update-rollback\app" robocopy "update-rollback\app" "app" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> "update-apply.log" 2>&1
if %ERRORLEVEL% GEQ 8 goto rollback_failed
if exist "update-rollback\runtime" robocopy "update-rollback\runtime" "runtime" /MIR /R:2 /W:1 /NFL /NDL /NJH /NJS /NP >> "update-apply.log" 2>&1
if %ERRORLEVEL% GEQ 8 goto rollback_failed
if exist "update-rollback\LinkpointPC.exe" (copy /Y "update-rollback\LinkpointPC.exe" "LinkpointPC.exe" >> "update-apply.log" 2>&1 || goto rollback_failed)
if exist "update-rollback\README.txt" (copy /Y "update-rollback\README.txt" "README.txt" >> "update-apply.log" 2>&1 || goto rollback_failed)
del /F /Q "linkpoint-pending-update.txt" 2>nul
rmdir /S /Q "update-rollback"
echo [%DATE% %TIME%] launcher: rollback complete; launching restored version >> "update-apply.log"
goto launch
:rollback_failed
echo [%DATE% %TIME%] launcher: rollback FAILED; update-rollback kept for inspection >> "update-apply.log"
echo Rollback failed. See update-apply.log for details.
pause
exit /b 1
:launch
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
# alongside the app-image. --win-per-user-install keeps the install
# under %LOCALAPPDATA% so the install root stays writable — the app
# pins -Duser.dir there and keeps its properties/log/updater state in
# it (a Program Files install would break that). The zip remains the
# updater + manual-install artifact; the installer is for first
# installs only. Soft-fail by design: if the installer step ever
# breaks on a future JDK, the release still ships the zip.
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
    --win-shortcut
if ($LASTEXITCODE -ne 0) {
    Write-Warning "jpackage installer step failed ($LASTEXITCODE) - shipping the zip only"
} else {
    $installer = Get-ChildItem $DistDir -Filter "LinkpointPC-*.exe" | Select-Object -First 1
    if ($installer) { Write-Host "INSTALLER=$($installer.FullName)" }
}

$zip = Join-Path $DistDir "linkpoint-pc-app-$Version.zip"
Compress-Archive -Path (Join-Path $ImageDir "*") -DestinationPath $zip -CompressionLevel Optimal
$sha = (Get-FileHash $zip -Algorithm SHA256).Hash.ToLower()
Write-Host "ZIP=$zip"
Write-Host "SHA256=$sha"
