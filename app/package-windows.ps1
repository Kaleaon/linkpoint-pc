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
#                                + LinkpointPC.bat + README.txt -- the
#                                exact layout the in-app updater already
#                                knows how to install over an old copy.
#   dist/LinkpointPC-<version>-<arch>.exe
#                                per-user installer for first installs.
#
# The exe pins -Duser.dir to the install root (the app-image's parent
# of app/), so linkpoint-pc.properties / linkpoint-pc.log / the updater
# keep living exactly where the .bat layout put them.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute(
    'PSAvoidUsingPlainTextForPassword',
    '',
    Justification = 'Signing certificate password is supplied via CI secret env var and passed to signtool.exe /p.'
)]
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
    [switch]$AllowUntrustedRoot,
    [switch]$SkipInstaller,
    [string]$BudgetsPath = "",
    [string]$SizeReportOut = ""
)
$ErrorActionPreference = "Stop"

function Find-SignTool {
    param([string]$TargetArch = "x64")
    $cmd = Get-Command signtool.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $kitsRoot = "C:\Program Files (x86)\Windows Kits\10\bin"
    if (Test-Path $kitsRoot) {
        $all = Get-ChildItem $kitsRoot -Recurse -Filter "signtool.exe" -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending
        $found = $all | Where-Object { $_.FullName -match "\\$TargetArch\\signtool\.exe$" } | Select-Object -First 1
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
    [Diagnostics.CodeAnalysis.SuppressMessageAttribute(
        'PSAvoidUsingPlainTextForPassword',
        '',
        Justification = 'Signing certificate password is supplied via CI secret env var and passed to signtool.exe /p.'
    )]
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string]$CertPfxPath,
        [string]$CertPassword,
        [string]$TimestampServerUrl,
        [string]$TargetArch = "x64",
        [bool]$MustSign = $false,
        [bool]$AllowUntrusted = $false
    )
    if (-not $CertPfxPath) {
        if ($MustSign) {
            throw "Authenticode signing is required (-RequireSigning) but no SignCertPfxPath was provided"
        }
        Write-Host "SKIP signing $FilePath (no certificate configured)"
        return
    }
    if (-not (Test-Path $CertPfxPath)) {
        throw "Signing certificate file not found: $CertPfxPath"
    }
    $signtool = Find-SignTool -TargetArch $TargetArch
    $signArgs = @("sign", "/fd", "SHA256", "/td", "SHA256", "/tr", $TimestampServerUrl, "/f", $CertPfxPath)
    if ($CertPassword) {
        $signArgs += @("/p", $CertPassword)
    }
    $signArgs += $FilePath

    Write-Host "Signing $FilePath with timestamp server $TimestampServerUrl ..."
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
        if ($AllowUntrusted -and $sig.Status -eq "UnknownError") {
            Write-Warning "Signed $FilePath with untrusted root allowed (-AllowUntrustedRoot): $($sig.StatusMessage)"
        } else {
            throw "Authenticode signature for $FilePath is not Valid (Status=$($sig.Status): $($sig.StatusMessage))"
        }
    }
    Write-Host "SIGNED OK: $FilePath (Subject=$($sig.SignerCertificate.Subject), Timestamp=$($sig.TimeStamperCertificate.Subject))"
}

$SignParams = @{
    CertPfxPath        = $SignCertPfxPath
    CertPassword       = $SignCertPassword
    TimestampServerUrl = $TimestampUrl
    TargetArch         = $Arch
    MustSign           = $RequireSigning.IsPresent
    AllowUntrusted     = $AllowUntrustedRoot.IsPresent
}

$AppDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoDir = Split-Path -Parent $AppDir
$DistDir = Join-Path $RepoDir "dist"
$ImageDir = Join-Path $DistDir "LinkpointPC"
$InputDir = Join-Path $DistDir "jpackage-input"
$RuntimeDir = Join-Path $DistDir "jlink-runtime"
$CdsWorkDir = Join-Path $DistDir "appcds-work"

if (Test-Path $DistDir) { Remove-Item -Recurse -Force $DistDir }
New-Item -ItemType Directory -Force $InputDir, $CdsWorkDir | Out-Null

# jpackage input: the app jar, native XInput bridge DLL, common dependency jars,
# and the target architecture's isolated native jars from app/.deps/<arch>.
$xinputDll = Join-Path $AppDir "build\linkpoint-xinput.dll"
if (-not (Test-Path $xinputDll)) {
    throw "Native XInput bridge DLL not found: $xinputDll (run app/build-windows.ps1 -Arch $Arch first)"
}
Copy-Item (Join-Path $AppDir "build\linkpoint-pc.jar") $InputDir
Copy-Item $xinputDll $InputDir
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

# Build a minimal JDK 21 runtime image via jlink containing only the modules
# needed by Swing/AWT (jawt.dll), LWJGL (jdk.unsupported), webrtc-java
# (java.net.http), JNA (java.logging), Windlight/LLSD XML (java.xml),
# HTTPS/TLS (jdk.crypto.ec + jdk.crypto.mscapi), charsets, and zipfs.
$JlinkModules = [System.Collections.Generic.List[string]]@(
    "java.base",
    "java.desktop",
    "java.instrument",
    "java.logging",
    "java.net.http",
    "java.xml",
    "jdk.charsets",
    "jdk.crypto.ec",
    "jdk.unsupported",
    "jdk.zipfs"
)
$availableModules = & java --list-modules 2>$null
if ($LASTEXITCODE -eq 0 -and ($availableModules -match '^jdk\.crypto\.mscapi(@|$)')) {
    $JlinkModules.Add("jdk.crypto.mscapi")
}
$jlinkModuleList = $JlinkModules -join ","
Write-Host "Building trimmed JDK 21 runtime via jlink ($jlinkModuleList)..."
& jlink `
    --add-modules $jlinkModuleList `
    --strip-debug `
    --no-header-files `
    --no-man-pages `
    --compress=zip-6 `
    --output $RuntimeDir
if ($LASTEXITCODE -ne 0) { throw "jlink failed ($LASTEXITCODE)" }

# Verify critical native library and modules are present in the trimmed runtime.
$jawtDll = Join-Path $RuntimeDir "bin\jawt.dll"
if (-not (Test-Path $jawtDll)) {
    throw "Trimmed jlink runtime is missing bin\jawt.dll required for 3D OpenGL rendering"
}
$releaseFile = Join-Path $RuntimeDir "release"
if (-not (Test-Path $releaseFile)) {
    throw "Trimmed jlink runtime is missing release metadata file"
}
$releaseContent = Get-Content -Path $releaseFile -Raw
foreach ($requiredMod in @("java.desktop", "jdk.crypto.ec", "java.xml", "java.net.http", "jdk.unsupported")) {
    if ($releaseContent -notmatch [regex]::Escape($requiredMod)) {
        throw "Trimmed jlink runtime release metadata is missing required module: $requiredMod"
    }
}

& jpackage `
    --type app-image `
    --name LinkpointPC `
    --dest $DistDir `
    --input $InputDir `
    --runtime-image $RuntimeDir `
    --main-jar linkpoint-pc.jar `
    --main-class app.linkpoint.pc.MainKt `
    --java-options "-Duser.dir=`$APPDIR\.." `
    --java-options "-Djava.library.path=`$APPDIR;`$APPDIR\.." `
    --java-options "-Xshare:auto" `
    --java-options "-XX:SharedArchiveFile=`$APPDIR\linkpoint-pc.jsa" `
    --vendor "Linkpoint" `
    --description "Linkpoint Viewer for Windows"
if ($LASTEXITCODE -ne 0) { throw "jpackage failed ($LASTEXITCODE)" }
$appExe = Join-Path $ImageDir "LinkpointPC.exe"
if (-not (Test-Path $appExe)) { throw "LinkpointPC.exe was not produced" }
$packagedXinputDll = Join-Path $ImageDir "app\linkpoint-xinput.dll"
if (-not (Test-Path $packagedXinputDll)) { throw "Packaged app\linkpoint-xinput.dll was not produced" }

# Generate a deterministic, install-path-portable static AppCDS archive
# (app\linkpoint-pc.jsa) using the packaged trimmed runtime so cold launches
# map pre-verified JDK/Swing/XML/TLS classes regardless of install directory.
$packagedJava = Join-Path $ImageDir "runtime\bin\java.exe"
if (-not (Test-Path $packagedJava)) { throw "Packaged runtime\bin\java.exe not found" }
$packagedAppDir = Join-Path $ImageDir "app"
$cdsClasspath = (Get-ChildItem $packagedAppDir -Filter "*.jar" | Sort-Object Name | ForEach-Object { $_.FullName }) -join ";"
$rawClassList = Join-Path $CdsWorkDir "classes-raw.lst"
$filteredClassList = Join-Path $CdsWorkDir "classes.lst"
$cdsArchivePath = Join-Path $packagedAppDir "linkpoint-pc.jsa"

Write-Host "Generating deterministic AppCDS archive ($cdsArchivePath)..."
Push-Location $CdsWorkDir
try {
    & $packagedJava `
        "-Xshare:off" `
        "-XX:DumpLoadedClassList=$rawClassList" `
        "-Djava.awt.headless=true" `
        -cp $cdsClasspath `
        app.linkpoint.pc.MainKt --appcds-warmup
    if ($LASTEXITCODE -ne 0) {
        throw "AppCDS warmup class-list generation failed ($LASTEXITCODE)"
    }
} finally {
    Pop-Location
}
if (-not (Test-Path $rawClassList)) {
    throw "AppCDS warmup did not produce class list: $rawClassList"
}

# Keep only portable JDK/platform classes sorted deterministically so the
# resulting archive maps cleanly at any user install path and working directory.
$portableClasses = Get-Content -Path $rawClassList |
    Where-Object { $_ -match '^(java|javax|jdk|sun|com/sun|org/w3c|org/xml)/' } |
    Sort-Object -Unique
if (-not $portableClasses -or $portableClasses.Count -eq 0) {
    throw "AppCDS filtered class list is empty"
}
[System.IO.File]::WriteAllLines($filteredClassList, [string[]]$portableClasses, [System.Text.Encoding]::ASCII)

& $packagedJava `
    "-Xshare:dump" `
    "-XX:SharedClassListFile=$filteredClassList" `
    "-XX:SharedArchiveFile=$cdsArchivePath"
if ($LASTEXITCODE -ne 0) {
    throw "AppCDS archive dump failed ($LASTEXITCODE)"
}
if (-not (Test-Path $cdsArchivePath) -or (Get-Item $cdsArchivePath).Length -le 0) {
    throw "AppCDS archive was not created or is empty: $cdsArchivePath"
}
& $packagedJava "-Xshare:on" "-XX:SharedArchiveFile=$cdsArchivePath" -version
if ($LASTEXITCODE -ne 0) {
    throw "AppCDS archive verification failed ($LASTEXITCODE)"
}
Write-Host "AppCDS archive ready: $cdsArchivePath ($([math]::Round((Get-Item $cdsArchivePath).Length / 1MB, 2)) MB, $($portableClasses.Count) classes)"

# Sign LinkpointPC.exe and linkpoint-xinput.dll before packaging the zip and
# per-user installer so both distribution channels carry signed binaries.
Invoke-AuthenticodeSign -FilePath $appExe @SignParams
Invoke-AuthenticodeSign -FilePath $packagedXinputDll @SignParams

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
if exist "LinkpointPC.exe" (start "" "LinkpointPC.exe" %* & exit /b 0)
if exist "jre\bin\javaw.exe" (
  start "" "jre\bin\javaw.exe" "-Djava.library.path=app;." -cp "app\linkpoint-pc.jar;app\lib\*" app.linkpoint.pc.MainKt %*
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
if ($SkipInstaller) {
    Write-Host "SKIP per-user installer (-SkipInstaller)"
} else {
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
            Invoke-AuthenticodeSign -FilePath $taggedInstaller @SignParams
            Write-Host "INSTALLER=$taggedInstaller"
        }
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

# Measure JAR, jpackage app-image, and release zip sizes and enforce the
# versioned package_sizes_mb budgets before publication.
function Get-PathSizeMb {
    param([Parameter(Mandatory = $true)][string]$TargetPath)
    if (-not (Test-Path $TargetPath)) { throw "Size check target not found: $TargetPath" }
    $item = Get-Item $TargetPath
    if ($item.PSIsContainer) {
        $bytes = (Get-ChildItem -Path $TargetPath -Recurse -File | Measure-Object -Property Length -Sum).Sum
    } else {
        $bytes = $item.Length
    }
    if (-not $bytes) { $bytes = 0 }
    return [Math]::Round($bytes / 1MB, 3)
}

$jarFile = Join-Path $AppDir "build\linkpoint-pc.jar"
$jarSizeMb = Get-PathSizeMb -TargetPath $jarFile
$imageSizeMb = Get-PathSizeMb -TargetPath $ImageDir
$zipSizeMb = Get-PathSizeMb -TargetPath $zip

$sizeReport = [ordered]@{
    schema_version = 1
    suite          = "package_sizes_mb"
    metrics        = [ordered]@{
        app_jar_mb            = $jarSizeMb
        jpackage_app_image_mb = $imageSizeMb
        release_zip_mb        = $zipSizeMb
    }
}
$reportPath = if ($SizeReportOut) { $SizeReportOut } else { Join-Path $DistDir "package-sizes.json" }
$sizeReport | ConvertTo-Json -Depth 4 | Set-Content -Path $reportPath -Encoding UTF8
Write-Host "SIZE_REPORT=$reportPath (jar=${jarSizeMb}MB, app_image=${imageSizeMb}MB, zip=${zipSizeMb}MB)"

$effectiveBudgetsPath = if ($BudgetsPath) { $BudgetsPath } else { Join-Path $RepoDir "benchmarks\budgets.json" }
if (-not (Test-Path $effectiveBudgetsPath)) {
    throw "Package size budgets file not found: $effectiveBudgetsPath"
}
$budgetsJson = Get-Content -Path $effectiveBudgetsPath -Raw | ConvertFrom-Json
$sizeBudgets = $budgetsJson.suites.package_sizes_mb
$sizeViolations = New-Object System.Collections.Generic.List[string]
foreach ($kv in $sizeReport.metrics.GetEnumerator()) {
    $metric = $kv.Key
    $measured = [double]$kv.Value
    $rule = $sizeBudgets.$metric
    if ($null -eq $rule) { continue }
    $baseline = [double]$rule.baseline
    $tolPct = [double]$rule.tolerance_pct
    $minBudget = if ($null -ne $rule.min_budget) { [double]$rule.min_budget } else { 0.0 }
    $limit = [Math]::Max($baseline * (1.0 + ($tolPct / 100.0)), $minBudget)
    if ($measured -gt $limit) {
        $sizeViolations.Add("${metric}: measured ${measured} MB exceeds budget $([Math]::Round($limit, 3)) MB (baseline ${baseline} MB, +${tolPct}%)")
    } else {
        Write-Host "SIZE OK: ${metric} = ${measured} MB (limit $([Math]::Round($limit, 3)) MB)"
    }
}
if ($sizeViolations.Count -gt 0) {
    throw "Package size budget gate failed: $($sizeViolations -join '; ')"
}

Write-Host "ZIP=$zip"
Write-Host "SHA256=$sha"
