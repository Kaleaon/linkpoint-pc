# Package the bridge app as a real Windows .exe (6.0.4+).
#
# Runs on a Windows machine with JDK 21 (in CI: the windows-latest
# GitHub Actions runner). Expects app/build/linkpoint-pc.jar to exist
# (app/build.sh) and the dependency jars in app/.deps (build.sh fetches
# them). Produces, next to this script's repo root:
#
#   dist/LinkpointPC/            jpackage app-image (LinkpointPC.exe,
#                                app/, runtime/)
#   dist/linkpoint-pc-portable-<version>-<arch>.zip
#                                primary first-install portable archive:
#                                app-image contents + LinkpointPC.bat +
#                                README.txt + portable.txt at the root
#                                so all state stays inside the extracted
#                                folder.
#   dist/linkpoint-pc-app-<version>-<arch>.zip
#                                allowlisted in-app updater archive:
#                                app-image contents + LinkpointPC.bat +
#                                README.txt (no portable.txt) so older
#                                clients pass runtime payload checks and
#                                keep their current data directory.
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

function Confirm-UpstreamOrSignBinary {
    [Diagnostics.CodeAnalysis.SuppressMessageAttribute(
        'PSAvoidUsingPlainTextForPassword',
        '',
        Justification = 'Signing certificate password is supplied via CI secret env var and passed to Invoke-AuthenticodeSign.'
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
    if (-not (Test-Path $FilePath)) {
        throw "Bundled native binary not found for signature verification: $FilePath"
    }
    $sig = Get-AuthenticodeSignature -FilePath $FilePath
    if ($sig.Status -eq "Valid" -and $sig.SignerCertificate) {
        Write-Host "UPSTREAM SIGNED OK: $FilePath (Subject=$($sig.SignerCertificate.Subject))"
        return
    }
    if ($CertPfxPath -or $MustSign) {
        Invoke-AuthenticodeSign -FilePath $FilePath `
            -CertPfxPath $CertPfxPath `
            -CertPassword $CertPassword `
            -TimestampServerUrl $TimestampServerUrl `
            -TargetArch $TargetArch `
            -MustSign $MustSign `
            -AllowUntrusted $AllowUntrusted
        return
    }
    Write-Host "SKIP signing $FilePath (upstream signature status=$($sig.Status), no certificate configured)"
}

function Get-VerifiedManifestAsset {
    param(
        [Parameter(Mandatory = $true)][string]$ManifestPath,
        [Parameter(Mandatory = $true)][string]$AssetName,
        [Parameter(Mandatory = $true)][string]$CacheDir
    )
    if (-not (Test-Path $ManifestPath)) {
        throw "Checksum manifest not found: $ManifestPath"
    }
    $entry = Get-Content -Path $ManifestPath |
        Where-Object { $_ -match "^\s*[0-9a-fA-F]{64}\s+$([regex]::Escape($AssetName))\s+https://" } |
        Select-Object -First 1
    if (-not $entry) {
        throw "Asset '$AssetName' not found in $ManifestPath"
    }
    $parts = $entry.Trim() -split '\s+'
    $expectedSha = $parts[0].ToLowerInvariant()
    $url = $parts[2]
    New-Item -ItemType Directory -Force $CacheDir | Out-Null
    $destFile = Join-Path $CacheDir $AssetName
    if (-not (Test-Path $destFile)) {
        Write-Host "Fetching $AssetName from $url ..."
        Invoke-WebRequest -Uri $url -OutFile $destFile
    }
    $actualSha = (Get-FileHash -Path $destFile -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSha -ne $expectedSha) {
        Remove-Item -Path $destFile -Force -ErrorAction SilentlyContinue
        throw "SHA-256 mismatch for ${AssetName}: expected $expectedSha, got $actualSha"
    }
    return $destFile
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

$DepsDir = Join-Path $AppDir ".deps"
$DepsManifest = Join-Path $AppDir "deps.sha256"

# Stage WebView2Loader.dll ($Arch) + license notice from the pinned NuGet package
# into jpackage input so it lands at app\WebView2Loader.dll.
$webView2Nupkg = Get-VerifiedManifestAsset `
    -ManifestPath $DepsManifest `
    -AssetName "microsoft.web.webview2.1.0.2903.40.nupkg" `
    -CacheDir $DepsDir
Add-Type -AssemblyName System.IO.Compression.FileSystem
$wv2Archive = [System.IO.Compression.ZipFile]::OpenRead($webView2Nupkg)
try {
    $loaderEntryPath = "build/native/$Arch/WebView2Loader.dll"
    $loaderEntry = $wv2Archive.GetEntry($loaderEntryPath)
    if (-not $loaderEntry) { throw "WebView2Loader.dll ($Arch) not found at $loaderEntryPath in $webView2Nupkg" }
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($loaderEntry, (Join-Path $InputDir "WebView2Loader.dll"), $true)
    $wv2License = $wv2Archive.GetEntry("LICENSE.txt")
    if ($wv2License) {
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($wv2License, (Join-Path $InputDir "WebView2-LICENSE.txt"), $true)
    }
} finally {
    $wv2Archive.Dispose()
}

# jpackage input: the app jar, native XInput bridge DLL, WebView2Loader.dll,
# common dependency jars, and the target architecture's isolated native jars
# from app/.deps/<arch>.
$xinputDll = Join-Path $AppDir "build\linkpoint-xinput.dll"
if (-not (Test-Path $xinputDll)) {
    throw "Native XInput bridge DLL not found: $xinputDll (run app/build-windows.ps1 -Arch $Arch first)"
}
Copy-Item (Join-Path $AppDir "build\linkpoint-pc.jar") $InputDir
Copy-Item $xinputDll $InputDir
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
    --java-options "-Djava.io.tmpdir=`$APPDIR\..\tmp\natives" `
    --java-options "-Dorg.lwjgl.librarypath=`$APPDIR\natives" `
    --java-options "-Dorg.lwjgl.system.SharedLibraryExtractPath=`$APPDIR\..\tmp\natives" `
    --java-options "-Djna.boot.library.path=`$APPDIR\natives" `
    --java-options "-Djna.tmpdir=`$APPDIR\..\tmp\natives" `
    --java-options "-Djava.library.path=`$APPDIR\natives;`$APPDIR;`$APPDIR\.." `
    --java-options "-Xshare:auto" `
    --java-options "-XX:SharedArchiveFile=`$APPDIR\linkpoint-pc.jsa" `
    --vendor "Linkpoint" `
    --description "Linkpoint Viewer for Windows"
if ($LASTEXITCODE -ne 0) { throw "jpackage failed ($LASTEXITCODE)" }
$appExe = Join-Path $ImageDir "LinkpointPC.exe"
if (-not (Test-Path $appExe)) { throw "LinkpointPC.exe was not produced" }
$packagedXinputDll = Join-Path $ImageDir "app\linkpoint-xinput.dll"
if (-not (Test-Path $packagedXinputDll)) { throw "Packaged app\linkpoint-xinput.dll was not produced" }

# Pre-extract Windows native DLLs from LWJGL 3.3.6 and JNA 5.15.0 JARs for
# $Arch into app\natives\ so runtime launches load signed binaries directly
# without extracting unsigned DLLs into OS %TEMP%.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$packagedAppDir = Join-Path $ImageDir "app"
$packagedNativesDir = Join-Path $packagedAppDir "natives"
New-Item -ItemType Directory -Force $packagedNativesDir | Out-Null

$lwjglJarSuffix = if ($Arch -eq "arm64") { "-arm64" } else { "" }
$lwjglEntryArch = if ($Arch -eq "arm64") { "arm64" } else { "x64" }
$jnaEntryArch = if ($Arch -eq "arm64") { "win32-aarch64" } else { "win32-x86-64" }
$nativeExtractions = @(
    @{ Jar = "lwjgl-3.3.6-natives-windows$lwjglJarSuffix.jar"; Entry = "windows/$lwjglEntryArch/org/lwjgl/lwjgl.dll"; Target = "lwjgl.dll" },
    @{ Jar = "lwjgl-opengl-3.3.6-natives-windows$lwjglJarSuffix.jar"; Entry = "windows/$lwjglEntryArch/org/lwjgl/opengl/lwjgl_opengl.dll"; Target = "lwjgl_opengl.dll" },
    @{ Jar = "lwjgl-openal-3.3.6-natives-windows$lwjglJarSuffix.jar"; Entry = "windows/$lwjglEntryArch/org/lwjgl/openal/OpenAL.dll"; Target = "OpenAL.dll" },
    @{ Jar = "lwjgl-stb-3.3.6-natives-windows$lwjglJarSuffix.jar"; Entry = "windows/$lwjglEntryArch/org/lwjgl/stb/lwjgl_stb.dll"; Target = "lwjgl_stb.dll" },
    @{ Jar = "jna-5.15.0.jar"; Entry = "com/sun/jna/$jnaEntryArch/jnidispatch.dll"; Target = "jnidispatch.dll" }
)
foreach ($spec in $nativeExtractions) {
    $jarPath = Join-Path $packagedAppDir $spec.Jar
    if (-not (Test-Path $jarPath)) {
        throw "Expected native dependency JAR not found in packaged app dir: $jarPath"
    }
    $destPath = Join-Path $packagedNativesDir $spec.Target
    $jarArchive = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        $entry = $jarArchive.GetEntry($spec.Entry)
        if ($null -eq $entry) {
            throw "Expected native DLL entry '$($spec.Entry)' not found in $($spec.Jar)"
        }
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destPath, $true)
    } finally {
        $jarArchive.Dispose()
    }
    if (-not (Test-Path $destPath) -or (Get-Item $destPath).Length -le 0) {
        throw "Extracted native DLL is missing or empty: $destPath"
    }
    Write-Host "Extracted native DLL: app\natives\$($spec.Target) from $($spec.Jar)"
}

# Generate a deterministic, install-path-portable static AppCDS archive
# (app\linkpoint-pc.jsa) using the packaged trimmed runtime so cold launches
# map pre-verified JDK/Swing/XML/TLS classes regardless of install directory.
$packagedJava = Join-Path $ImageDir "runtime\bin\java.exe"
if (-not (Test-Path $packagedJava)) { throw "Packaged runtime\bin\java.exe not found" }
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

# Stage trimmed 64-bit libvlc (libvlc.dll, libvlccore.dll, and required audio/video
# plugins without Qt GUI, skins, or streaming-server/transcode modules) into app\vlc\
# on x64 so parcel audio, video, and HLS playback work on clean Windows hosts without
# host VLC. VideoLAN.LibVLC.Windows 3.0.21 ships x64/x86 only (no native ARM64 build).
$packagedWebView2LoaderDll = Join-Path $packagedAppDir "WebView2Loader.dll"
if (-not (Test-Path $packagedWebView2LoaderDll)) {
    throw "Packaged app\WebView2Loader.dll was not produced"
}
$packagedLibVlcDll = $null
$packagedLibVlcCoreDll = $null
if ($Arch -eq "x64") {
    $libVlcNupkg = Get-VerifiedManifestAsset `
        -ManifestPath $DepsManifest `
        -AssetName "videolan.libvlc.windows.3.0.21.nupkg" `
        -CacheDir $DepsDir
    $vlcDestDir = Join-Path $packagedAppDir "vlc"
    New-Item -ItemType Directory -Force $vlcDestDir | Out-Null
    $vlcRequiredPluginDirs = @(
        "access",
        "audio_filter",
        "audio_mixer",
        "audio_output",
        "codec",
        "d3d11",
        "d3d9",
        "demux",
        "logger",
        "meta_engine",
        "misc",
        "packetizer",
        "stream_filter",
        "video_chroma",
        "video_output"
    )
    $vlcStagedCount = 0
    $vlcArchive = [System.IO.Compression.ZipFile]::OpenRead($libVlcNupkg)
    try {
        foreach ($entry in $vlcArchive.Entries) {
            $norm = $entry.FullName -replace '\\', '/'
            if ($norm.EndsWith("/")) { continue }
            $relTarget = $null
            if ($norm -eq "build/x64/libvlc.dll") {
                $relTarget = "libvlc.dll"
            } elseif ($norm -eq "build/x64/libvlccore.dll") {
                $relTarget = "libvlccore.dll"
            } elseif ($norm.StartsWith("build/x64/plugins/") -and $norm.EndsWith(".dll")) {
                $pluginRel = $norm.Substring("build/x64/plugins/".Length)
                $category = $pluginRel.Split('/')[0]
                if ($vlcRequiredPluginDirs -contains $category) {
                    $relTarget = "plugins/" + $pluginRel
                }
            }
            if ($relTarget) {
                $destPath = Join-Path $vlcDestDir ($relTarget -replace '/', '\')
                $destParent = Split-Path -Parent $destPath
                if (-not (Test-Path $destParent)) {
                    New-Item -ItemType Directory -Force $destParent | Out-Null
                }
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destPath, $true)
                $vlcStagedCount++
            }
        }
    } finally {
        $vlcArchive.Dispose()
    }
    $packagedLibVlcDll = Join-Path $vlcDestDir "libvlc.dll"
    $packagedLibVlcCoreDll = Join-Path $vlcDestDir "libvlccore.dll"
    if (-not (Test-Path $packagedLibVlcDll) -or -not (Test-Path $packagedLibVlcCoreDll)) {
        throw "Staged app\vlc is missing libvlc.dll or libvlccore.dll"
    }
    $lgplNotice = @"
VideoLAN libvlc 3.0.21 (64-bit Windows)
Copyright (C) 1998-2024 VideoLAN and VLC authors.

This distribution includes unmodified binary libraries from VideoLAN.LibVLC.Windows 3.0.21
(libvlc.dll, libvlccore.dll, and audio/video playback plugins) licensed under the GNU Lesser
General Public License version 2.1 (LGPL-2.1) or later.

Source code and full license text:
  https://www.videolan.org/vlc/download-sources.html
  https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt

Users may replace the libvlc dynamic libraries in app\vlc\ with a compatible LGPL-2.1 build.
"@
    Set-Content -Path (Join-Path $vlcDestDir "LICENSE-LGPL-2.1.txt") -Value $lgplNotice -Encoding UTF8
    Write-Host "Staged trimmed libvlc into $vlcDestDir ($vlcStagedCount DLLs) and WebView2Loader.dll into $packagedAppDir"
} else {
    Write-Host "SKIP bundling libvlc for $Arch (VideoLAN.LibVLC.Windows 3.0.21 provides x64/x86 only); staged WebView2Loader.dll ($Arch) into $packagedAppDir"
}

# Sign LinkpointPC.exe, linkpoint-xinput.dll, and every extracted native DLL
# in app\natives\, and verify upstream Authenticode signatures (or sign if unsigned)
# on WebView2Loader.dll (and libvlc.dll / libvlccore.dll when bundled) before
# packaging the portable and updater zips so both distribution archives carry signed binaries.
Invoke-AuthenticodeSign -FilePath $appExe @SignParams
Invoke-AuthenticodeSign -FilePath $packagedXinputDll @SignParams
foreach ($nativeDll in (Get-ChildItem -Path $packagedNativesDir -Filter "*.dll" | Sort-Object Name)) {
    Invoke-AuthenticodeSign -FilePath $nativeDll.FullName @SignParams
}
Confirm-UpstreamOrSignBinary -FilePath $packagedWebView2LoaderDll @SignParams
if ($packagedLibVlcDll -and $packagedLibVlcCoreDll) {
    Confirm-UpstreamOrSignBinary -FilePath $packagedLibVlcDll @SignParams
    Confirm-UpstreamOrSignBinary -FilePath $packagedLibVlcCoreDll @SignParams
}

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
  if not exist "tmp\natives" mkdir "tmp\natives"
  start "" "jre\bin\javaw.exe" "-Djava.io.tmpdir=%~dp0tmp\natives" "-Dorg.lwjgl.librarypath=%~dp0app\natives" "-Dorg.lwjgl.system.SharedLibraryExtractPath=%~dp0tmp\natives" "-Djna.boot.library.path=%~dp0app\natives" "-Djna.tmpdir=%~dp0tmp\natives" "-Djava.library.path=%~dp0app\natives;%~dp0app;%~dp0." -cp "app\linkpoint-pc.jar;app\lib\*" app.linkpoint.pc.MainKt %*
  exit /b 0
)
echo LinkpointPC.exe not found next to this file.
pause
"@
Set-Content -Path (Join-Path $ImageDir "LinkpointPC.bat") -Value $bat -Encoding Ascii
Copy-Item (Join-Path $AppDir "README.md") (Join-Path $ImageDir "README.txt")

# Build the allowlisted updater zip first (without portable.txt) so older
# clients pass runtime payload checks and preserve their current data directory.
$zip = Join-Path $DistDir "linkpoint-pc-app-$Version-$Arch.zip"
Compress-Archive -Path (Join-Path $ImageDir "*") -DestinationPath $zip -CompressionLevel Optimal

# Build the primary first-install portable zip by cloning the updater zip and
# inserting a root portable.txt marker so extracted copies keep all settings,
# caches, and logs inside the extracted directory.
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$portableZip = Join-Path $DistDir "linkpoint-pc-portable-$Version-$Arch.zip"
Copy-Item -Path $zip -Destination $portableZip -Force
$portableArchive = [System.IO.Compression.ZipFile]::Open($portableZip, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    $markerEntry = $portableArchive.CreateEntry("portable.txt", [System.IO.Compression.CompressionLevel]::Optimal)
    $writer = New-Object System.IO.StreamWriter($markerEntry.Open(), [System.Text.Encoding]::ASCII)
    try {
        $writer.WriteLine("# Portable mode marker for Linkpoint PC.")
        $writer.WriteLine("# Keeping this file next to LinkpointPC.exe stores all settings, caches, and logs in this folder.")
    } finally {
        $writer.Dispose()
    }
} finally {
    $portableArchive.Dispose()
}

# Audit both release zips against their allowlists so no user-state store,
# log file, or updater artifact can ever ship in a release.
function Test-ReleaseZipPayload {
    param(
        [Parameter(Mandatory = $true)][string]$ZipPath,
        [switch]$Portable
    )
    $allowedRootFiles = if ($Portable) {
        @("linkpointpc.exe", "linkpointpc.bat", "readme.txt", "portable.txt")
    } else {
        @("linkpointpc.exe", "linkpointpc.bat", "readme.txt")
    }
    $allowedRootDirs = @("app", "runtime")
    $violations = New-Object System.Collections.Generic.List[string]
    $hasPortableMarker = $false
    $archive = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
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
                    if ($isDir) {
                        $ok = $allowedRootDirs -contains $root
                    } else {
                        $ok = $allowedRootFiles -contains $root
                        if ($root -eq "portable.txt") {
                            $hasPortableMarker = $true
                        }
                    }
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
    if ($Portable -and -not $hasPortableMarker) {
        $violations.Add("<missing-portable-marker: portable.txt>")
    }
    if ($violations.Count -gt 0) {
        $kind = if ($Portable) { "Portable zip" } else { "Release zip" }
        throw "$kind payload audit failed for $ZipPath ($($violations.Count) disallowed or missing entries): $($violations -join ', ')"
    }
}

Test-ReleaseZipPayload -ZipPath $zip
Test-ReleaseZipPayload -ZipPath $portableZip -Portable

$sha = (Get-FileHash $zip -Algorithm SHA256).Hash.ToLowerInvariant()
$portableSha = (Get-FileHash $portableZip -Algorithm SHA256).Hash.ToLowerInvariant()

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
    $maxJitter = if ($null -ne $rule.max_jitter_ms) { [double]$rule.max_jitter_ms } else { 0.0 }
    $limit = $baseline * (1.0 + ($tolPct / 100.0)) + $maxJitter
    if ($measured -gt $limit) {
        $sizeViolations.Add("${metric}: measured ${measured} MB exceeds budget $([Math]::Round($limit, 3)) MB (baseline ${baseline} MB, +${tolPct}%)")
    } else {
        Write-Host "SIZE OK: ${metric} = ${measured} MB (limit $([Math]::Round($limit, 3)) MB)"
    }
}
if ($sizeViolations.Count -gt 0) {
    throw "Package size budget gate failed: $($sizeViolations -join '; ')"
}

$checksumLines = New-Object System.Collections.Generic.List[string]
$checksumLines.Add("$sha  $(Split-Path -Leaf $zip)")
$checksumLines.Add("$portableSha  $(Split-Path -Leaf $portableZip)")
$checksumsPath = Join-Path $DistDir "SHA256SUMS.txt"
Set-Content -Path $checksumsPath -Value $checksumLines -Encoding Ascii

Write-Host "PORTABLE_ZIP=$portableZip"
Write-Host "PORTABLE_SHA256=$portableSha"
Write-Host "ZIP=$zip"
Write-Host "SHA256=$sha"
Write-Host "SHA256SUMS=$checksumsPath"
