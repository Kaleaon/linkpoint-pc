# WinUI 3 Transition & State-Migration Contract

Status: **Contract v1 (active)** — governs the compatibility bridge between
the shipped Kotlin/Swing desktop app (`app/`) and the future native C++/WinRT
WinUI 3 shell (`winui/LinkpointWinUI`).

Full WinUI 3 feature implementation and Filament 3D rendering remain out of
scope for this milestone; this contract pins the on-disk state schema,
identity preservation guarantees, updater continuity rules, and measurable
parity gates required before cutover.

---

## 1. Versioned State Directory & Layout

### 1.1 Executable-relative portable state root

- **Current Swing bridge (`app/`)**: portable and next-to-app layouts pin
  `-Duser.dir=$APPDIR\..` so persisted files live beside `LinkpointPC.exe`.
- **Target WinUI 3 shell (`winui/`)**: uses **strictly executable-relative
  storage**. The sole WinUI 3 state root is the parent directory of
  `LinkpointWinUI.exe`, resolved at runtime via `GetModuleFileNameW` (see
  `winui/LinkpointWinUI/PortableStoragePolicy.h`). Keeping application binaries
  and all persisted user state together in one user-writable directory ensures
  the folder can be copied or moved across drives without losing settings,
  caches, or MFA sessions, and requires no admin elevation for in-place
  `update.json` / `apply-update.bat` upgrades.
- **Prohibited storage roots**: WinUI 3 MUST NOT resolve or write persistent
  state, logs, or `Cache/` to hard-coded absolute paths, OS-global user profile
  directories (AppData / LocalAppData / Roaming), system temp folders, or WinRT
  packaged `ApplicationData` local folders.

### 1.2 Schema version marker

`linkpoint-pc.properties` carries an additive schema key when written by
schema-aware builds:

```properties
state_schema_version=1
```

- Missing `state_schema_version` is treated as `1` (the Swing bridge 6.0.x
  layout) with zero breaking migrations.
- Forward compatibility rule: both shells MUST preserve unknown property keys
  when rewriting `linkpoint-pc.properties` (or avoid stripping keys owned by
  the other shell) so a user who rolls back from WinUI 3 to the Swing bridge
  loses no settings.

### 1.3 Canonical persisted file inventory

All files below live directly inside the executable directory (parent directory
of `LinkpointWinUI.exe`, resolved via `GetModuleFileNameW` and validated
through `PortableStoragePolicy.h`) and MUST be written atomically (temp file in
the same directory -> flush/fsync -> atomic replace via
`Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` in JVM or
`MoveFileExW(..., MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)` in
WinUI C++):

| Path (relative to executable directory) | Format | Owner / Purpose | Cutover Requirement |
|---|---|---|---|
| `linkpoint-pc.properties` | UTF-8 Java `.properties` (`key=value`) | `AppConfig`: `deviceId`, `mfaHash`, login profiles, grid/start, appearance (`palette`, `layout`, `crt_effects_enabled`, `glass_effects_enabled`), audio/voice devices, render/LOD/shadow/glow/preset settings, gamepad/movement, AO profiles, cache limits, update throttle/skip/pending state, ToS acceptance | **Mandatory verbatim preservation** |
| `camera-presets*` / `CameraPresets` store | UTF-8 text | Saved camera presets | **Mandatory preservation** |
| `chat_logs/` & chat history archive files | UTF-8 text / XML | Local chat, IM, and group chat archives & watermarks | **Mandatory preservation** |
| `minimap*` waypoints | UTF-8 text | Per-account minimap waypoints | Preserve |
| `poser*` / `ao*` / `director/` / `director*` / `macros*` | UTF-8 text / XML / LLSD | Poser presets, Animation Overrider sets, Director tracks, Macros | Preserve |
| `Controls/` / `Accessibility/` / `omnifilter*` / `blacklist*` / `language*` / `photo-tools*` / `inventory-favorites*` | UTF-8 text / `.properties` | Per-feature preferences, keybinds, accessibility settings, and filters | Preserve |
| `Cache/` | Binary buckets | Streaming asset disk cache (`PcDiskByteCache`) | Reusable or safely rebuildable inside executable directory |
| `bug-reports/` | JSON files | Crash/bug report queue | Preserve queued reports |
| `linkpoint-pc.log`, `linkpoint-pc.log.1` | UTF-8 text (1 MiB rotation) | Bounded diagnostic log | Preserve rotation cap (1 MiB + `.1`) |
| `update-apply.log`, `linkpoint-pending-update.txt`, `update-rollback/`, `linkpoint-previous-update.zip` | Updater state | Self-update receipt, pending verification version, rollback backup | **Mandatory updater continuity** |

---

## 2. Device-ID & MFA Preservation Contract

Loss of `deviceId` or `mfaHash` forces Second Life / OpenSim to challenge the
user with a fresh MFA prompt on next login. The following invariants are
non-negotiable:

1. **Never store account passwords**: neither the Swing bridge nor the WinUI 3
   shell may persist account passwords on disk (`AppConfig` and
   `PcLoginProfile` exclude credentials by construction).
2. **Preserve `deviceId` verbatim in place**:
   - Key name: `deviceId` (UUIDv4 string in `linkpoint-pc.properties`).
   - On WinUI 3 launch, the shell MUST read `linkpoint-pc.properties` directly
     from the executable directory (parent of `LinkpointWinUI.exe`) in place.
     It MUST NOT migrate files out of a portable or upgraded directory into any
     OS-global user profile folder.
   - A new UUID may be generated ONLY when no `linkpoint-pc.properties` exists
     in the executable directory or `deviceId` is blank.
3. **Preserve `mfaHash` verbatim**:
   - Key name: `mfaHash` (grid-issued MFA device token).
   - Must round-trip byte-for-byte without trimming, case-folding, or
     re-encoding.
4. **Crash-safe atomic replacement**:
   - Every write to `linkpoint-pc.properties` and per-feature stores MUST go
     through atomic temp-file + flush/fsync + atomic rename in the same
     directory.
   - Mid-write failures MUST leave the previous file intact and leave zero
     `.tmp` files behind.
5. **In-place upgrade and rollback safety**:
   - Because WinUI 3 reads and updates `linkpoint-pc.properties` and all
     companion stores in place inside the executable directory via atomic
     same-directory replacement (preserving unknown keys), replacing the Swing
     bridge binaries in place or rolling back to the Swing bridge preserves
     `deviceId`, `mfaHash`, and user settings without out-of-directory
     migration.

---

## 3. Updater & Per-User Install Continuity

- **No forced mid-session restarts**: downloading and verifying updates
  happens in the background; installation occurs only after the user confirms
  and the app exits cleanly.
- **Writable user-owned application directory**: the application folder MUST
  live in a user-writable directory (never `Program Files`) so non-admin users
  can run in-place updates and persist executable-relative state beside
  `LinkpointWinUI.exe`.
- **Updater protocol compatibility**:
  - Primary check: GitHub Releases API (`https://api.github.com/repos/Kaleaon/linkpoint-pc/releases/latest`)
    with strict `sha256:<64 hex>` digest and byte-length verification.
  - Fallback check: `update.json` on `main`.
  - Swap and rollback: `apply-update.bat` waits on exact PID exit, backs up
    the previous version into `update-rollback/`, copies the staged tree with
    retries, writes `linkpoint-pending-update.txt`, logs to `update-apply.log`, and
    supports one-click restoration via `rollback-update.bat`.
- **Authenticode signing**: every shipped `LinkpointPC.exe`, per-user
  installer executable, and future `LinkpointWinUI.exe` MUST be
  Authenticode-signed with SHA-256 and a valid RFC 3161 timestamp, passing
  `Get-AuthenticodeSignature` with `Status == Valid`.

---

## 4. Required Parity Gates Before WinUI 3 Cutover

The default Windows release channel (`build-release.yml` and `update.json`)
MUST NOT switch from the Swing bridge (`app/`) to WinUI 3 (`winui/`) until
**all seven** gates below are green and approved by stakeholders:

| Gate | Requirement | Verification Evidence |
|---|---|---|
| **G1 — Toolchain & Policy Headers** | `LinkpointWinUI.sln` builds `Release|x64` self-contained on `windows-latest` with `/W4`, `/std:c++20`, and `NOMINMAX`; every `*Policy.h` header compiles cleanly in `PolicyHeaderCheck.cpp`; `.resw` catalogues (`en`, `fr`, `ja`) index cleanly into `LinkpointWinUI.pri`. | `.github/workflows/winui-ci.yml` + `tools/check-winui-policy-headers.py` + `winui/generate_resw.py --check-only` |
| **G2 — Core C ABI & Session Parity** | WinUI 3 links `linkpoint-base` native Windows DLL (`mingwX64`) through its C ABI and passes live grid login, MFA device-hash reuse, SLurl activation, local chat, IM, group chat, friends presence, teleport offers, inventory, and L$ balance refresh. | Automated C ABI smoke suite + live grid sign-off |
| **G3 — 3D Rendering & Media Parity** | Filament on Vulkan renders terrain, prims/meshes/sculpts, textures, avatars, and Windlight sky without frame-rate regressions; spatial audio and WebRTC voice channels connect and switch devices reliably. | Windows GPU/audio/voice verification run |
| **G4 — State Continuity & Crash Safety** | WinUI 3 reads existing Swing `linkpoint-pc.properties` in place inside the executable directory, preserves `deviceId`, `mfaHash`, login profiles, camera presets, and chat archives without re-authentication; atomic NTFS writes and 1 MiB log rotation pass automated Windows CI tests; downgrade rollback preserves state. | Automated Windows in-place continuity & NTFS persistence test suite |
| **G5 — Signed Packaging & Self-Update** | WinUI 3 ships as a signed per-user installer and portable zip passing `Get-AuthenticodeSignature` (valid chain + RFC 3161 timestamp) and completes an end-to-end `apply-update.bat` upgrade and `rollback-update.bat` restore on `windows-latest`. | `.github/workflows/build-release.yml` + `tools/verify-windows-bridge.ps1` equivalent |
| **G6 — Marker Burn-Down** | `tools/audit-unverified-windows.py` reports zero `UNVERIFIED-ON-WINDOWS` markers on cutover-critical persistence, updater, packaging, and WinUI shell paths. | `.github/workflows/ci.yml` marker audit |
| **G7 — Portable Self-Contained Storage** | WinUI 3 resolves all state and `Cache/` strictly inside the parent directory of `LinkpointWinUI.exe` (`GetModuleFileNameW`), performs zero writes outside the executable directory, preserves `deviceId`, `mfaHash`, and `Cache/` when the application folder is moved to another drive or directory, and passes all `PortableStoragePolicy.h` CI tests. | `winui/LinkpointWinUI/PortableStoragePolicy.h` + `winui/PolicyTests/PolicyTests.cpp` + `.github/workflows/winui-ci.yml` |
