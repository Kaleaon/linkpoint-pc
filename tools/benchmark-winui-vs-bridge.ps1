<#
.SYNOPSIS
    Reproducible benchmark comparing LinkpointWinUI.exe (native WinUI 3 shell)
    against LinkpointPC.exe (Kotlin/Swing JVM bridge) on Windows x64.

.DESCRIPTION
    Measures cold startup latency (time to main window ready), idle resident
    memory (Working Set and Private Memory in MiB), and optional 3D sample
    duration memory footprint across N iterations. Emits machine-readable JSON
    and a Markdown summary table for Stage 3 parity cutover gating
    (docs/WINUI-TRANSITION-CONTRACT.md).
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$WinUiExe,

    [Parameter(Mandatory = $true)]
    [string]$BridgeExe,

    [int]$Iterations = 3,
    [int]$SampleSeconds = 5,
    [string]$OutputDir = "benchmark-results"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

foreach ($p in @($WinUiExe, $BridgeExe)) {
    if (-not (Test-Path $p)) {
        throw "Executable not found: $p"
    }
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

function Measure-ClientRun {
    param(
        [string]$Label,
        [string]$ExePath,
        [int]$RunIndex,
        [int]$HoldSeconds
    )

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $proc = Start-Process -FilePath $ExePath -WorkingDirectory (Split-Path -Parent $ExePath) -PassThru
    $windowReadyMs = $null

    while ($sw.Elapsed.TotalSeconds -lt 30) {
        if ($proc.HasExited) {
            throw "$Label exited prematurely during startup (exit code $($proc.ExitCode))"
        }
        $proc.Refresh()
        if ($proc.MainWindowHandle -ne [IntPtr]::Zero) {
            $windowReadyMs = [Math]::Round($sw.Elapsed.TotalMilliseconds, 2)
            break
        }
        Start-Sleep -Milliseconds 25
    }

    if ($null -eq $windowReadyMs) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        throw "$Label did not present a main window within 30s"
    }

    Start-Sleep -Seconds $HoldSeconds
    $proc.Refresh()
    $workingSetMb = [Math]::Round($proc.WorkingSet64 / 1MB, 2)
    $privateMb = [Math]::Round($proc.PrivateMemorySize64 / 1MB, 2)

    $proc.CloseMainWindow() | Out-Null
    if (-not $proc.WaitForExit(5000)) {
        Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
    }

    return [ordered]@{
        client         = $Label
        iteration      = $RunIndex
        coldStartupMs  = $windowReadyMs
        workingSetMiB  = $workingSetMb
        privateMemMiB  = $privateMb
    }
}

function Summarize-Runs {
    param([array]$Runs)
    $startup = ($Runs | Measure-Object -Property coldStartupMs -Average).Average
    $ws = ($Runs | Measure-Object -Property workingSetMiB -Average).Average
    $priv = ($Runs | Measure-Object -Property privateMemMiB -Average).Average
    return [ordered]@{
        avgColdStartupMs = [Math]::Round($startup, 2)
        avgWorkingSetMiB = [Math]::Round($ws, 2)
        avgPrivateMemMiB = [Math]::Round($priv, 2)
    }
}

$winuiRuns = @()
$bridgeRuns = @()

for ($i = 1; $i -le $Iterations; $i++) {
    Write-Host "Iteration $i/$Iterations — LinkpointWinUI.exe"
    $winuiRuns += Measure-ClientRun -Label "LinkpointWinUI" -ExePath $WinUiExe -RunIndex $i -HoldSeconds $SampleSeconds
    Write-Host "Iteration $i/$Iterations — LinkpointPC.exe"
    $bridgeRuns += Measure-ClientRun -Label "LinkpointPC" -ExePath $BridgeExe -RunIndex $i -HoldSeconds $SampleSeconds
}

$winuiSummary = Summarize-Runs -Runs $winuiRuns
$bridgeSummary = Summarize-Runs -Runs $bridgeRuns

$gatePassed = (
    $winuiSummary.avgColdStartupMs -le $bridgeSummary.avgColdStartupMs -and
    $winuiSummary.avgWorkingSetMiB -le $bridgeSummary.avgWorkingSetMiB
)

$report = [ordered]@{
    timestampUtc   = (Get-Date).ToUniversalTime().ToString("o")
    iterations     = $Iterations
    sampleSeconds  = $SampleSeconds
    winui          = $winuiSummary
    bridge         = $bridgeSummary
    stage3GatePass = $gatePassed
    runs           = $winuiRuns + $bridgeRuns
}

$jsonPath = Join-Path $OutputDir "winui-vs-bridge.json"
$mdPath = Join-Path $OutputDir "winui-vs-bridge.md"

$report | ConvertTo-Json -Depth 5 | Set-Content -Path $jsonPath -Encoding UTF8

$md = @"
# WinUI 3 vs Swing Bridge Benchmark Report

- Timestamp (UTC): $($report.timestampUtc)
- Iterations: $Iterations (sample hold: ${SampleSeconds}s)
- Stage 3 Startup & Memory Gate: **$($gatePassed ? "PASS" : "FAIL")**

| Metric | LinkpointWinUI.exe (Native) | LinkpointPC.exe (Swing/JVM) |
|---|---:|---:|
| Cold Startup (ms) | $($winuiSummary.avgColdStartupMs) | $($bridgeSummary.avgColdStartupMs) |
| Working Set (MiB) | $($winuiSummary.avgWorkingSetMiB) | $($bridgeSummary.avgWorkingSetMiB) |
| Private Memory (MiB) | $($winuiSummary.avgPrivateMemMiB) | $($bridgeSummary.avgPrivateMemMiB) |
"@

$md | Set-Content -Path $mdPath -Encoding UTF8
Write-Host "Wrote benchmark reports: $jsonPath and $mdPath"
