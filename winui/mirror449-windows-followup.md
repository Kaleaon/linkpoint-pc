# Mirror cycle 449 — Windows follow-up (Android 5959400e, sub-chunk E tests)

Target: Android commit `5959400e1f409846bf418f3b11eb1c38b9743f84`,
sub-chunk E, tests only: 11 files +1076/-0
(OutfitWearablesAndAttachmentTest +606, McpServerAndPolicyTest
+155, McpInternetAndBridgeTest +117,
FilamentAtmosphereMaterialsTest +52, InventoryActionLogicTest
+49, TeleportCrystalHeroTest +47, TeleportSessionLifecycleTest
+25, MobileDailyDriverTest +17, SocialTest +5, SessionTest +2,
DeclutterUiContractTest +1). Sub-chunks A-D (cycles 445-448)
not re-mirrored; McpServerAndPolicyTest residual only.

Landed locally as `winui/LinkpointWinUI/TestVectorsEPolicy.h`
(pure C++ contract, no WinRT/XAML/sockets/Filament; shell owns
the WinUI surface, Credential Manager storage, base C ABI).
Registered in vcxproj + filters. Contract-only: no live
Windows surface claimed. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI
compile). Not pushed: Shout-fix re-chain onto pc head
`9637acf8` + signer gate pending (Windows loop owns it).

Covered, pinned against the 445-448 headers where they exist:
wear-outfit replace plan (detach COF attachment by unwrapped
target, rez outfit attachment target + 0x80, AgentIsNowWearing
= Shape/Skin preserved + Tattoo, Undershirt dropped; bodypart
take-off blocked, tattoo take-off leaves Shape/Skin; save
outfit links unwrapped targets); mesh corrupt-triangle drop
(0,99,2 / 0,1,2 -> 0,1,2), u16 normal unit-normalize, broken
alt_inverse_bind dropped with skin retained; HUD zero-scale +
malformed-index pick hits valid prim; SceneStore multi-hop
descendant cleanup (10->11->12, spatial 3->0), posed rigid
attachment and rigged-mesh pick, mouselook ignore; Prefs legacy
`mcp_lan_enabled` migration + endpoint URL trim, catalog 13
tools + 3 resources; MCP residual gate decisions (allowlisted
tunnel host 200, unlisted 403, 5x401 then 429, +65 s unlock,
relay/public URL validation, ping/pong, envelope reject/accept
with correlation wrap, FULL_APP_TEST profile with world-build
ASK floor, image content block); RecentTeleportCodec escape/
dedupe/newest-first; teleport filter merge/query vectors;
inventory link labels/wearability/tap; teleport banner
show/reduced-motion/tags; declutter world-tools history tags;
.mat scans (8 fragment-only helpers banned in vertex, 47 GLSL
ES reserved keywords banned both stages, comment-stripped) and
weather_precip pins (depthCulling, no depthWrite, no flipUV,
material.uv0/uv1, dropActive, premultiplied baseColor).

Flagged divergence: Android audit source emits
`password=***` while its new test asserts
`password=<redacted>`; source governs (carried from cycle 445).

Excluded, encoded pending/OpenSim-only, never run:
SessionTest/SocialTest real-socket FakeSim vectors, plus the
live-socket/session execution behind the MCP and outfit
decision vectors.

Catch-up: live WinUI/Filament wiring over base C ABI (U-67),
.mat scan in the Windows build/test path, OpenSim socket
vectors, MSVC compile, push re-chain/signer.
