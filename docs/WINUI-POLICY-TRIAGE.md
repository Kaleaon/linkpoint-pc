# Windows Parity Routing Policy & 37-Header Triage Ledger

## Delivery Policy: `app/` First Until WinUI Reaches Feature Parity

`LinkpointPC.exe` is built from the Kotlin/Swing bridge in `app/` (`.github/workflows/build-release.yml`) on top of `linkpoint-base`. The native WinUI 3 shell in `winui/LinkpointWinUI/` is currently unshipped and renders only a single hello-world window (`MainWindow.xaml.cpp`).

Until the native WinUI 3 shell reaches feature parity and replaces `app/` in `build-release.yml`:

1. **Every user-facing Android mirror cycle MUST land in `app/` or shared `linkpoint-base` `commonMain` first.**
   - Shared protocol, session, codec, and engine logic belongs in `linkpoint-base` `commonMain` — do **not** duplicate core business logic inside `app/`.
   - Windows desktop UI, persistence, and shell-side policies land in `app/src/main/kotlin/app/linkpoint/pc/` with automated checks in `SelfTest.kt` (verified by `.github/workflows/ci.yml` and `app/build-windows.ps1`).
2. **Every `winui/LinkpointWinUI/*Policy.h` header MUST be compiled and self-tested.**
   - `winui/PolicyTests/PolicyTests.cpp` includes all 37 `*Policy.h` headers plus `CinematicLook.h` and executes all 38 vector self-tests under MSVC in `.github/workflows/winui-ci.yml`.
   - `tools/check-winui-policy-headers.py` runs in `.github/workflows/ci.yml` on every push and pull request. It fails CI if any `*Policy.h` header is unincluded by a live `.cpp` or `PolicyTests.cpp`, or if a pull request adds a new `*Policy.h` without a wired `app/` change (unless explicitly classified below as `WinUI/Filament-only`).

---

## Prioritized Triage of All 37 `*Policy.h` Headers

Every `*Policy.h` header registered in `winui/LinkpointWinUI/LinkpointWinUI.vcxproj` is classified into one of three buckets:

- **`app/` bridge port** — User-facing desktop capability that ships in `LinkpointPC.exe`.
- **`linkpoint-base` candidate** — Shared core protocol/session/engine logic that belongs in `linkpoint-base` `commonMain` (so all platforms inherit it without duplication).
- **`WinUI/Filament-only`** — Native WinUI 3 / Filament Vulkan renderer contract with no Swing/LWJGL counterpart; kept compile-safe and vector-tested via `winui/PolicyTests/`.

### Bucket 1: `app/` Bridge Ports (15 headers)

| Priority | Header | Domain | Status | Tracked Delivery Task |
|---|---|---|---|---|
| **P0** | `PortableStoragePolicy.h` | Strict executable-relative portable storage root, canonical subpaths, traversal & OS-global root rejection | **Active contract (G7)** | `docs/WINUI-TRANSITION-CONTRACT.md` + `app/src/main/kotlin/app/linkpoint/pc/AppDataPaths.kt` alignment + `winui/PolicyTests/PolicyTests.cpp` |
| **P0** | `LoginMfaPolicy.h` | MFA token sanitization, failure-reason resolution, rejected-code detection, remember-me hash handling | **Ported (Wave 1)** | `app/src/main/kotlin/app/linkpoint/pc/PcLoginMfa.kt` + `Main.kt` (`LoginWindow`) + `SelfTest.kt` |
| **P0** | `LocalizationCatalogPolicy.h` | Bridge UI localization string wiring, `{0}` positional formatting, CLDR plural selection | **Ported (Wave 1)** | `app/src/main/kotlin/app/linkpoint/pc/PcLocalization.kt` + `Main.kt` (`LoginWindow`, Settings) + `SelfTest.kt` |
| **P0** | `XmlXxePolicy.h` | Consolidated XXE-hardened DOM parsing and XML escaping | **Ported (Mirror 453)** | `app/src/main/kotlin/app/linkpoint/pc/PcXmlSupport.kt` + `SelfTest.kt` |
| **P1** | `MapSearchTeleportPolicy.h` | Interactive grid-aware world map search & teleport | **Ported (Wave 2)** | `app/src/main/kotlin/app/linkpoint/pc/PcWorldMapPolicy.kt` + `PcWorldMapPanel.kt` + `TeleportPanel.kt` + `Main.kt` + `SelfTest.kt` |
| **P1** | `NotificationCenterPolicy.h` | Persistent notification center & dismissal rules | **Ported (Wave 2)** | `app/src/main/kotlin/app/linkpoint/pc/PcNotificationCenter.kt` + `PcNotificationCenterPanel.kt` + `OfferCards.kt` + `Main.kt` + `SelfTest.kt` |
| **P2** | `BackgroundSessionPolicy.h` | Background session keep-alive & desktop tray policy | Queued (Wave 3) | `app/` task: wire background/minimized session lifecycle into `Main.kt` + `SelfTest.kt` |
| **P2** | `SafeListRowPolicy.h` | Safe list-row rendering & truncation guards | Queued (Wave 3) | `app/` task: apply safe row-height/text bounds across Swing list panels + `SelfTest.kt` |
| **P2** | `NarrowRowSurfacePolicy.h` | Compact / narrow window row layout rules | Queued (Wave 3) | `app/` task: adapt narrow-width panel row folding in Swing panels + `SelfTest.kt` |
| **P2** | `PredictivePreloadPolicy.h` | Offloaded & spatially indexed predictive texture preloading | Queued (Wave 3) | `app/` task: align `PcPredictiveTexturePreloader.kt` spatial indexing + `SelfTest.kt` |
| **P3** | `McpRelayPolicy.h` | MCP local relay token verification & auth policy | Queued (Wave 4) | `app/` task: port MCP relay auth verification if MCP bridge ships in `app/` |
| **P3** | `McpAppShellPolicy.h` | MCP app-shell command & test-report bridge | Queued (Wave 4) | `app/` task: port MCP app-shell command dispatch alongside `McpRelayPolicy.h` |
| **P3** | `McpBridgeLifecyclePolicy.h` | MCP bridge start/stop lifecycle scoping | Queued (Wave 4) | `app/` task: port desktop MCP bridge lifecycle alongside `McpRelayPolicy.h` |
| **P3** | `McpUiTeleportPolicy.h` | MCP UI teleport access scopes & permission profiles | Queued (Wave 4) | `app/` task: port MCP teleport permission scopes alongside `McpRelayPolicy.h` |
| **P3** | `TestVectorsEPolicy.h` | MCP & pending-socket verification vectors | Queued (Wave 4) | `app/` task: add MCP/socket vectors to `SelfTest.kt` once MCP bridge lands |

### Bucket 2: Shared `linkpoint-base` Candidates (11 headers)

| Priority | Header | Domain | Status | Tracked Delivery Task |
|---|---|---|---|---|
| **P1** | `RlvaPolicy.h` | RLVa command engine, `#RLV` shared folders, gates, camera limits, vision sphere | **UI gates ported (Wave 1); engine in base** | `linkpoint-base` task (U-67): land `RlvaEngine` in `commonMain` (no duplication in `app/`); desktop UI presentation gates shipped in `app/src/main/kotlin/app/linkpoint/pc/PcRlvaUiGates.kt` + `SelfTest.kt` |
| **P1** | `CapsGonePolicy.h` | Seed/ExtEnvironment 404 capability-gone handling | Queued (Base) | `linkpoint-base` task: land capability-gone 404 state in `commonMain` caps client |
| **P1** | `SeedCapsHandoverPolicy.h` | Avoid re-POSTing consumed seed capabilities on handover | Queued (Base) | `linkpoint-base` task: land seed-cap handover guard in `commonMain` session/caps |
| **P1** | `HttpResponseCapPolicy.h` | Per-request HTTP response byte-cap enforcement | Queued (Base) | `linkpoint-base` task: enforce response byte cap in `commonMain`/`javaMain` HTTP stack |
| **P1** | `InventoryRecordPolicy.h` | Skip ID-less inventory records during parse | Queued (Base) | `linkpoint-base` task: enforce ID-less inventory record skip in `commonMain` inventory parser |
| **P1** | `NetworkRecoveryPolicy.h` | Network handover & ping-check recovery | Queued (Base) | `linkpoint-base` task: land network recovery state machine in `commonMain` transport |
| **P2** | `WearableResolutionPolicy.h` | Wearable asset-type and slot resolution | Queued (Base) | `linkpoint-base` task: unify wearable type/slot resolution in `commonMain` avatar/appearance |
| **P2** | `AgentWearablesFoundationPolicy.h` | AgentWearablesUpdate & COF foundation | Queued (Base) | `linkpoint-base` task: land AgentWearablesUpdate foundation in `commonMain` |
| **P2** | `AgentWearablesCofSyncPolicy.h` | Current Outfit Folder (COF) sync | Queued (Base) | `linkpoint-base` task: land COF sync in `commonMain` |
| **P2** | `VoiceParityPolicy.h` | WebRTC voice parity & moderator-mute state | Partially in base + `app/` | `linkpoint-base` task: align moderator-mute / voice parity state with `app/WebRtcEngine.kt` |
| **P2** | `NotecardCodecPolicy.h` | Canonical BC-1 notecard codec | **In base + `app/`** | Already in `linkpoint-base` (`commonMain`) and `app/PcNotecardEncoder.kt` |

### Bucket 3: `WinUI/Filament-only` Contracts (11 headers)

These headers specify native WinUI 3 / Filament Vulkan rendering contracts that do not apply to the Swing/LWJGL bridge. All 11 are compiled and vector-tested in `winui/PolicyTests/PolicyTests.cpp` via `.github/workflows/winui-ci.yml`.

| Priority | Header | Domain | Verification |
|---|---|---|---|
| **P2** | `FilamentRendererSafetyPolicy.h` | Filament renderer thread/resource safety | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `FilamentUploadGradingPolicy.h` | Filament asset upload grading | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `GpuSkinningPolicy.h` | Filament GPU skinning for alpha/BoM/fullbright | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `PoseRiggedUnifyPolicy.h` | Filament rigged pose override unification | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `RendererCrashSafetyPolicy.h` | Native Filament renderer crash safety | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `RiggedPickMeshPolicy.h` | Filament rigged mesh picking | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `SceneDirtyMotionPolicy.h` | Filament media/water dirty-motion gating | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `SwapChainLifecyclePolicy.h` | WinUI/Filament swap-chain lifecycle | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `UploadedCpuEvictionPolicy.h` | Filament uploaded CPU buffer eviction | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `WaterMaterialDriverPolicy.h` | Filament water material parameter driver | `winui/PolicyTests/` (`winui-ci.yml`) |
| **P2** | `WeatherPrecipMaterialPolicy.h` | Filament weather precipitation material | `winui/PolicyTests/` (`winui-ci.yml`) |
