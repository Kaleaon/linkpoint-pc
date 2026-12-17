# Package the bridge app as a real Windows .exe (6.0.4+).
#
# Runs on a Windows machine with JDK 21 (in CI: the windows-latest
# GitHub Actions runner). Expects app/build/linkpoint-pc.jar to exist
# (app/build.sh) and the dependency jars in app/.deps (build.sh fetches
# them). Produces, next to this script's repo root:
#
#   dist/LinkpointPC/            jpackage app-image (LinkpointPC.exe,
#                                app/, runtime/)
#   dist/linkpoint-pc-app-<version>-<arch>.zip
#                                the app-image contents at the zip root
#                                + LinkpointPC.bat + README.txt — the
#                                exact layout the in-app updater already
#                                knows how to install over an old copy.
#   dist/LinkpointPC-<version>-<arch>.exe
#                                per-user installer for first installs.
#
# The exe pins -Duser.dir to the install root (the app-image's parent
# of app/), so linkpoint-pc.properties / linkpoint-pc.log / the updater
# keep living exactly where the .bat layout put them.
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version,
    [ValidateSet("x64", "arm64")]
    [string]$Arch = "x64",
    [string]$SignCertPfxPath = $env:WINDOWS_SIGN_CERT_PFX_PATH,
    [string]$SignCertPassword = $env:WINDOWS_SIGN_CERT_PASSWORD,
    [string]$TimestampUrl = $(if ($env:WINDOWS_SIGN_TIMESTAMP_URL) { $env:WINDOWS_SIGN_TIMESTAMP_URL } else { "http://timestamp.digicert.com" }),
    [switch]$RequireSigning,
    [switch]$AllowUntrustedRoot
)
$ErrorActionPreference = "Stop"

function Find-SignTool {
    $cmd = Get-Command signtool.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $kitsRoot = "C:\Program Files (x86)\Windows Kits\10\bin"
    if (Test-Path $kitsRoot) {
        $all = Get-ChildItem $kitsRoot -Recurse -Filter "signtool.exe" -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending
        $found = $all | Where-Object { $_.FullName -match "\\$Arch\\signtool\.exe$" } | Select-Object -First 1
        if (-not $found) {
            $found = $all | Where-Object { $_.FullName -match "\\x64\\signtool\.exe$" } | Select-Object -First 1
        }
        if (-not $found) {
            $found = $all | Select-Object -First 1
        }
        if ($found) { return $found.FullName }
    }
    throw "signtool.exe not found in PATH or Windows Kits 10"
}

function Invoke-AuthenticodeSign {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath
    )
    if (-not $SignCertPfxPath) {
        if ($RequireSigning) {
            throw "Authenticode signing is required (-RequireSigning) but no SignCertPfxPath was provided"
        }
        Write-Host "SKIP signing $FilePath (no certificate configured)"
        return
    }
    if (-not (Test-Path $SignCertPfxPath)) {
        throw "Signing certificate file not found: $SignCertPfxPath"
    }
    $signtool = Find-SignTool
    $signArgs = @("sign", "/fd", "SHA256", "/td", "SHA256", "/tr", $TimestampUrl, "/f", $SignCertPfxPath)
    if ($SignCertPassword) {
        $signArgs += @("/p", $SignCertPassword)
    }
    $signArgs += $FilePath

    Write-Host "Signing $FilePath with timestamp server $TimestampUrl ..."
    & $signtool @signArgs
    if ($LASTEXITCODE -ne 0) {
        throw "signtool.exe failed ($LASTEXITCODE) while signing $FilePath"
    }

    $sig = Get-AuthenticodeSignature -FilePath $FilePath
    if (-not $sig.SignerCertificate) {
        throw "Authenticode verification failed for ${FilePath}: missing SignerCertificate"
    }
    if (-not $sig.TimeStamperCertificate) {
        throw "Authenticode verification failed for ${FilePath}: missing TimeStamperCertificate"
    }
    if ($sig.Status -ne "Valid") {
        if ($AllowUntrustedRoot -and $sig.Status -eq "UnknownError") {
            Write-Warning "Signed $FilePath with untrusted root allowed (-AllowUntrustedRoot): $($sig.StatusMessage)"
        } else {
            throw "Authenticode signature for $FilePath is not Valid (Status=$($sig.Status): $($sig.StatusMessage))"
        }
    }
    Write-Host "SIGNED OK: $FilePath (Subject=$($sig.SignerCertificate.Subject), Timestamp=$($sig.TimeStamperCertificate.Subject))"
}

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoDir = Split-Path -Parent $AppDir
$DistDir = Join-Path $RepoDir "dist"
$ImageDir = Join-Path $DistDir "LinkpointPC"
$InputDir = Join-Path $DistDir "jpackage-input"

if (Test-Path $DistDir) { Remove-Item -Recurse -Force $DistDir }
New-Item -ItemType Directory -Force $InputDir | Out-Null

# jpackage input: the app jar, common dependency jars, and the target
# architecture's isolated native jars from app/.deps/<arch>.
Copy-Item (Join-Path $AppDir "build\linkpoint-pc.jar") $InputDir
$DepsDir = Join-Path $AppDir ".deps"
$ArchDepsDir = Join-Path $DepsDir $Arch
if (-not (Test-Path $ArchDepsDir)) {
    throw "Architecture native dependency directory not found: $ArchDepsDir (run build-windows.ps1 -Arch $Arch first)"
}
Get-ChildItem (Join-Path $DepsDir "*.jar") |
    Where-Object { $_.Name -notlike "*-natives-windows*.jar" -and $_.Name -notlike "*-windows-*.jar" -and $_.Name -notlike "*-natives-linux*.jar" } |
    Copy-Item -Destination $InputDir
$archJars = @(Get-ChildItem (Join-Path $ArchDepsDir "*.jar"))
if ($archJars.Count -eq 0) {
    throw "No native JARs found in $ArchDepsDir"
}
$archJars | Copy-Item -Destination $InputDir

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
$appExe = Join-Path $ImageDir "LinkpointPC.exe"
if (-not (Test-Path $appExe)) { throw "LinkpointPC.exe was not produced" }

# Sign LinkpointPC.exe before packaging the zip and per-user installer so
# both distribution channels carry the signed application binary.
Invoke-AuthenticodeSign -FilePath $appExe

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
# alongside the app-image. --app-image reuses the already-signed
# LinkpointPC.exe above, --win-per-user-install installs under
# %LOCALAPPDATA% without elevation, and a fixed --win-upgrade-uuid
# ensures Windows Installer upgrades the prior per-user installation in
# place across releases while user state stays safe in
# %LOCALAPPDATA%\Linkpoint. The zip remains the updater + manual-install
# artifact; the installer is for first installs only. Soft-fail by
# design: if the installer step ever breaks on a future JDK, the release
# still ships the zip.
$WinUpgradeUuid = "8e4c9f72-6a1d-4b5e-9c3a-7f2e1d0b8a45"
& jpackage `
    --type exe `
    --name LinkpointPC `
    --dest $DistDir `
    --app-image $ImageDir `
    --vendor "Linkpoint" `
    --description "Linkpoint Viewer for Windows" `
    --app-version $Version `
    --win-per-user-install `
    --win-upgrade-uuid $WinUpgradeUuid `
    --win-shortcut
if ($LASTEXITCODE -ne 0) {
    Write-Warning "jpackage installer step failed ($LASTEXITCODE) - shipping the zip only"
} else {
    $rawInstaller = Get-ChildItem $DistDir -Filter "LinkpointPC-*.exe" | Select-Object -First 1
    if ($rawInstaller) {
        $taggedInstaller = Join-Path $DistDir "LinkpointPC-$Version-$Arch.exe"
        if ($rawInstaller.FullName -ne $taggedInstaller) {
            Move-Item -Path $rawInstaller.FullName -Destination $taggedInstaller -Force
        }
        Invoke-AuthenticodeSign -FilePath $taggedInstaller
        Write-Host "INSTALLER=$taggedInstaller"
    }
}

$zip = Join-Path $DistDir "linkpoint-pc-app-$Version-$Arch.zip"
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
