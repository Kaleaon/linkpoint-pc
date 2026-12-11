# Mirror cycle 450 — Windows leg: build-manifest integrity audit

Origin: the macOS pbxproj duplicate-ID defect (one fileRef ID shared
by two Swift files, so one file was effectively not in the build).
This leg is the Windows equivalent: audit the build manifests for
duplicate GUIDs/IDs, dangling file references, on-disk files missing
from the project, and .filters mismatches. There is no CMake,
Directory.Build.props/targets, .props/.targets, or nuget.config
anywhere in the repo; the whole manifest surface is three files:

- `winui/LinkpointWinUI.sln`
- `winui/LinkpointWinUI/LinkpointWinUI.vcxproj`
- `winui/LinkpointWinUI/LinkpointWinUI.vcxproj.filters`

## Findings

Clean:

- GUIDs: exactly one `ProjectGuid`
  `{A7E4C1D9-3B2F-4E8A-9D5C-6F1B2A3E4C5D}`, equal to the .sln
  project-instance GUID and distinct from the C++ project-type
  GUID `{8BC9CEB8-8B4A-11D0-8D11-00A0C91BC942}`. The three filter
  `UniqueIdentifier`s (Source/Header/Resource Files) are unique and
  none reuses the project GUID. (Cosmetic only: the Resource Files
  UID has one lowercase hex segment, `4c08`; GUID comparison is
  case-insensitive, left as-is.)
- No duplicate `(kind, Include)` item in either manifest, and no
  Include registered under two item kinds.
- No dangling references: all 44 non-generated file items exist on
  disk, including `app.manifest` and
  `..\Strings\en\Resources.resw`. The one macro item,
  `$(GeneratedFilesDir)module.g.cpp`, is the CppWinRT generated
  module file and is correctly not on disk. In-directory Includes
  match disk filenames byte-for-byte (no case typos for Windows'
  case-insensitive filesystem to mask).
- Every real file in `winui/LinkpointWinUI/` (43 files besides the
  two manifests) is registered in the vcxproj: 35 ClInclude
  (pch.h, App/MainWindow.xaml.h, 32 policy headers), 3 ClCompile,
  ApplicationDefinition, Page, 2 Midl, Manifest — plus the
  out-of-directory PRIResource.
- Filter assignments all reference defined filters, and all three
  defined filters are used (Source 5, Header 35, Resource 4 after
  the fix below). `DependentUpon` targets (App.xaml,
  MainWindow.xaml) are registered items.
- Configuration parity: vcxproj `Debug|x64` + `Release|x64` match
  the .sln solution and project configuration platforms.
  PackageReferences (Microsoft.WindowsAppSDK 2.7.0,
  Microsoft.Windows.CppWinRT 2.0.250303.1) are unique. No duplicate
  unconditional property definitions (the second `PlatformToolset`
  is the conditioned VS17 v143 fallback, intentional).

Defect found and fixed:

- `PRIResource ..\Strings\en\Resources.resw` was in the vcxproj but
  missing from `.vcxproj.filters`, so it would show unfiltered at
  the project root in Solution Explorer while every other file sits
  in Source/Header/Resource Files. Added to .filters under
  Resource Files. This was the only vcxproj↔.filters divergence
  besides the sanctioned generated-item omission.

Known, deliberate, not defects:

- `winui/Strings/fr/Resources.resw` and `.../ja/Resources.resw`
  exist on disk but are not registered; the vcxproj comment pins
  this deferral (fr/ja join once the en PRI path is proven on
  Windows). The sweep now pins the unregistered set to exactly
  {fr, ja} so the deferral cannot silently grow or shrink.
- `app/src/main/native/xinput-bridge.c` is not in the WinUI
  solution by design: it is the JNI xinput DLL built by a direct
  `cl.exe /LD` command (mirror56 followup), a separate artifact
  from the WinUI shell.

## Pin

The fixed `sweep.py` (Windows goal hidden_files) gained a
manifest-integrity section that parses both XML manifests and the
.sln and asserts all of the above on every run: GUID uniqueness
and .sln agreement, duplicate-item scans, dangling/case checks,
vcxproj↔.filters set equality modulo the generated item,
disk↔registered completeness, filter definition/use equality,
DependentUpon validity, configuration parity, PackageReference
uniqueness, the fr/ja pin, and absence of stray CMake/props
manifests under `winui/`.

UNVERIFIED-ON-WINDOWS: no MSVC/WinUI compile here; manifest
integrity is proven by parse, not by a Visual Studio build. The
push still waits on the Shout-fix re-chain onto pc remote
`9637acf8` plus the signer gate (Joe-gated, not re-asked); this
lands locally on the unpushed stack like prior cycles.
