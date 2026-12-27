# Verify Windows bridge persistence (NTFS AtomicFiles) and local
# apply-update.bat staging + rollback swaps on windows-latest CI.
#
# Expects app/build/linkpoint-pc.jar and app/.deps/*.jar to exist
# (produced by app/build-windows.ps1).
param(
    [ValidateSet("x64", "arm64")]
    [string]$Arch = "x64"
)
$ErrorActionPreference = "Stop"

trap {
    Write-Host "::error::verify-windows-bridge.ps1 failed: $($_.Exception.Message)"
    Write-Host "::error::at: $($_.InvocationInfo.PositionMessage)"
    exit 1
}

$ToolsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoDir = Split-Path -Parent $ToolsDir
$AppDir = Join-Path $RepoDir "app"
$JarPath = Join-Path $AppDir "build\linkpoint-pc.jar"
$DepsDir = Join-Path $AppDir ".deps"
$ArchDepsDir = Join-Path $DepsDir $Arch
$HelperJava = Join-Path $ToolsDir "VerifyWindowsNtfs.java"

if (-not (Test-Path $JarPath)) {
    throw "Built jar not found at $JarPath - run app/build-windows.ps1 first"
}

$commonJars = Get-ChildItem (Join-Path $DepsDir "*.jar") |
    Where-Object { $_.Name -notlike "*-natives-windows*.jar" -and $_.Name -notlike "*-windows-*.jar" } |
    ForEach-Object { $_.FullName }
$archJars = if (Test-Path $ArchDepsDir) {
    Get-ChildItem (Join-Path $ArchDepsDir "*.jar") | ForEach-Object { $_.FullName }
} else {
    @()
}
$depJars = @($commonJars) + @($archJars)
$cp = (@($JarPath) + $depJars) -join ";"

Write-Host "=== 1/2: NTFS AtomicFiles and AppConfig persistence checks ==="
& java -cp $cp $HelperJava --ntfs
if ($LASTEXITCODE -ne 0) { throw "VerifyWindowsNtfs --ntfs failed ($LASTEXITCODE)" }

Write-Host "=== 2/2: Local apply-update.bat staging and rollback checks ==="
$sandbox = Join-Path ([System.IO.Path]::GetTempPath()) ("lp-updater-test-" + [System.Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force $sandbox | Out-Null

try {
    # Create a realistic per-user install layout (without LinkpointPC.exe so the
    # batch script exercises the LinkpointPC.bat relaunch stub headlessly).
    New-Item -ItemType Directory -Force (Join-Path $sandbox "app"), (Join-Path $sandbox "runtime") | Out-Null

    $oldBat = @"
@echo off
echo relaunched-old >> "%~dp0relaunch-marker.txt"
exit 0
"@
    Set-Content -Path (Join-Path $sandbox "LinkpointPC.bat") -Value $oldBat -Encoding Ascii
    Set-Content -Path (Join-Path $sandbox "README.txt") -Value "version-old-6.0.6" -Encoding Ascii
    Set-Content -Path (Join-Path $sandbox "app\linkpoint-pc.jar") -Value "old-jar-payload" -Encoding Ascii
    Set-Content -Path (Join-Path $sandbox "runtime\marker.txt") -Value "old-runtime-payload" -Encoding Ascii
    Set-Content -Path (Join-Path $sandbox "linkpoint-pc.properties") -Value "deviceId=keep-across-update`nmfaHash=keep-mfa-hash`n" -Encoding Ascii

    # Stage a synthetic newer update + dummy zip.
    $stagingDir = Join-Path $sandbox "update-staging"
    New-Item -ItemType Directory -Force (Join-Path $stagingDir "app"), (Join-Path $stagingDir "runtime") | Out-Null
    $newBat = @"
@echo off
echo relaunched-new >> "%~dp0relaunch-marker.txt"
echo 9.9.9> "%~dp0linkpoint-first-run-9.9.9.marker"
exit 0
"@
    Set-Content -Path (Join-Path $stagingDir "LinkpointPC.bat") -Value $newBat -Encoding Ascii
    Set-Content -Path (Join-Path $stagingDir "README.txt") -Value "version-new-9.9.9" -Encoding Ascii
    Set-Content -Path (Join-Path $stagingDir "app\linkpoint-pc.jar") -Value "new-jar-payload" -Encoding Ascii
    Set-Content -Path (Join-Path $stagingDir "runtime\marker.txt") -Value "new-runtime-payload" -Encoding Ascii

    $zipName = "linkpoint-update-9.9.9.zip"
    Set-Content -Path (Join-Path $sandbox $zipName) -Value "synthetic-zip-bytes" -Encoding Ascii

    # Spawn a short-lived dummy process so apply-update.bat exercises its PID wait loop.
    $dummyProc = Start-Process -FilePath "cmd.exe" -ArgumentList "/c ping -n 2 127.0.0.1 >nul" -PassThru -WindowStyle Hidden
    $dummyPid = $dummyProc.Id

    & java -cp $cp $HelperJava --emit-update-scripts $sandbox $dummyPid "update-staging" $zipName "9.9.9" "update-rollback"
    if ($LASTEXITCODE -ne 0) { throw "VerifyWindowsNtfs --emit-update-scripts failed ($LASTEXITCODE)" }

    $applyBat = Join-Path $sandbox "apply-update.bat"
    if (-not (Test-Path $applyBat)) { throw "apply-update.bat was not emitted" }

    # Execute the real generated apply-update.bat.
    Push-Location $sandbox
    try {
        & cmd.exe /c "apply-update.bat"
    } finally {
        Pop-Location
    }

    # Allow the detached relaunch stub a moment to write its marker.
    Start-Sleep -Seconds 2

    # Assert staging swap succeeded and preserved user state.
    if ((Get-Content (Join-Path $sandbox "README.txt") -Raw).Trim() -ne "version-new-9.9.9") {
        throw "apply-update.bat did not update README.txt"
    }
    if ((Get-Content (Join-Path $sandbox "app\linkpoint-pc.jar") -Raw).Trim() -ne "new-jar-payload") {
        throw "apply-update.bat did not update app/linkpoint-pc.jar"
    }
    if ((Get-Content (Join-Path $sandbox "update-rollback\README.txt") -Raw).Trim() -ne "version-old-6.0.6") {
        throw "apply-update.bat did not back up old README.txt into update-rollback/"
    }
    if ((Get-Content (Join-Path $sandbox "update-rollback\app\linkpoint-pc.jar") -Raw).Trim() -ne "old-jar-payload") {
        throw "apply-update.bat did not back up old app/linkpoint-pc.jar into update-rollback/"
    }
    if (Test-Path $stagingDir) {
        throw "apply-update.bat did not clean up update-staging/"
    }
    if (-not (Test-Path (Join-Path $sandbox "linkpoint-previous-update.zip"))) {
        throw "apply-update.bat did not retain linkpoint-previous-update.zip"
    }
    $pendingText = (Get-Content (Join-Path $sandbox "linkpoint-pending-update.txt") -Raw).Trim()
    if ($pendingText -ne "9.9.9") {
        throw "apply-update.bat did not write linkpoint-pending-update.txt (got '$pendingText')"
    }
    $propsText = Get-Content (Join-Path $sandbox "linkpoint-pc.properties") -Raw
    if ($propsText -notmatch "deviceId=keep-across-update" -or $propsText -notmatch "mfaHash=keep-mfa-hash") {
        throw "apply-update.bat corrupted linkpoint-pc.properties"
    }
    $applyLog = Get-Content (Join-Path $sandbox "update-apply.log") -Raw
    if ($applyLog -notmatch "update applied and relaunched") {
        throw "update-apply.log missing completion line: $applyLog"
    }
    if ($applyLog -notmatch "watchdog saw linkpoint-first-run-9\.9\.9\.marker") {
        throw "update-apply.log missing watchdog verification line: $applyLog"
    }
    if (Test-Path $applyBat) {
        throw "apply-update.bat did not self-delete after completion"
    }
    Write-Host "PASS: apply-update.bat staging, backup, and user-state preservation verified."

    # Now execute the real generated rollback-update.bat to prove rollback restores the old install.
    $rollbackBat = Join-Path $sandbox "rollback-update.bat"
    if (-not (Test-Path $rollbackBat)) { throw "rollback-update.bat was not emitted" }

    Push-Location $sandbox
    try {
        & cmd.exe /c "rollback-update.bat"
    } finally {
        Pop-Location
    }

    Start-Sleep -Seconds 2

    if ((Get-Content (Join-Path $sandbox "README.txt") -Raw).Trim() -ne "version-old-6.0.6") {
        throw "rollback-update.bat did not restore old README.txt"
    }
    if ((Get-Content (Join-Path $sandbox "app\linkpoint-pc.jar") -Raw).Trim() -ne "old-jar-payload") {
        throw "rollback-update.bat did not restore old app/linkpoint-pc.jar"
    }
    if (Test-Path (Join-Path $sandbox "update-rollback")) {
        throw "rollback-update.bat did not remove update-rollback/ after restore"
    }
    if (Test-Path (Join-Path $sandbox "linkpoint-pending-update.txt")) {
        throw "rollback-update.bat did not clear linkpoint-pending-update.txt"
    }
    $propsAfterRollback = Get-Content (Join-Path $sandbox "linkpoint-pc.properties") -Raw
    if ($propsAfterRollback -notmatch "deviceId=keep-across-update" -or $propsAfterRollback -notmatch "mfaHash=keep-mfa-hash") {
        throw "rollback-update.bat corrupted linkpoint-pc.properties"
    }
    $rollbackLog = Get-Content (Join-Path $sandbox "update-apply.log") -Raw
    if ($rollbackLog -notmatch "previous version restored and relaunched") {
        throw "update-apply.log missing rollback completion line: $rollbackLog"
    }
    if (Test-Path $rollbackBat) {
        throw "rollback-update.bat did not self-delete after completion"
    }
    Write-Host "PASS: rollback-update.bat restore and cleanup verified."
} finally {
    if (Test-Path $sandbox) {
        Remove-Item -Recurse -Force $sandbox -ErrorAction SilentlyContinue
    }
}

Write-Host "=== 3/3: Windows DPAPI (.NET ProtectedData <-> JNA Crypt32Util) interop check ==="
Add-Type -AssemblyName System.Security
$scopeKey = "4:agni|46:https://login.agni.lindenlab.com/cgi-bin/login.cgi|19:windows ci resident"
$plainToken = "mfa-dotnet-to-jna-interop-token-2026"
$entropyBytes = [System.Text.Encoding]::UTF8.GetBytes($scopeKey)
$plainBytes = [System.Text.Encoding]::UTF8.GetBytes($plainToken)
$dotNetProtected = [System.Security.Cryptography.ProtectedData]::Protect(
    $plainBytes,
    $entropyBytes,
    [System.Security.Cryptography.DataProtectionScope]::CurrentUser
)
$dotNetB64 = [Convert]::ToBase64String($dotNetProtected)
$interopOutput = & java -cp $cp $HelperJava --dpapi-interop $scopeKey $plainToken $dotNetB64
if ($LASTEXITCODE -ne 0) { throw "VerifyWindowsNtfs --dpapi-interop failed ($LASTEXITCODE)" }
$interopOutput | ForEach-Object { Write-Host $_ }
$jnaLine = $interopOutput | Where-Object { $_ -like "JNA_DPAPI_B64=*" } | Select-Object -First 1
if (-not $jnaLine) { throw "VerifyWindowsNtfs --dpapi-interop did not emit JNA_DPAPI_B64" }
$jnaBytes = [Convert]::FromBase64String($jnaLine.Substring("JNA_DPAPI_B64=".Length).Trim())
$dotNetRecoveredBytes = [System.Security.Cryptography.ProtectedData]::Unprotect(
    $jnaBytes,
    $entropyBytes,
    [System.Security.Cryptography.DataProtectionScope]::CurrentUser
)
$dotNetRecovered = [System.Text.Encoding]::UTF8.GetString($dotNetRecoveredBytes)
if ($dotNetRecovered -ne $plainToken) {
    throw "DPAPI JNA -> .NET round-trip mismatch: expected '$plainToken', got '$dotNetRecovered'"
}
Write-Host "PASS: Bidirectional .NET ProtectedData <-> JNA Crypt32Util DPAPI interop verified."
