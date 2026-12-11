# Mirror cycle 447 — Windows follow-up (Android 5959400e, sub-chunk C)

Target: Android commit `5959400e1f409846bf418f3b11eb1c38b9743f84`
(parent `e3118ece`), sub-chunk C UI/data:
`McpControlCenterScreen` (+270/-36), `TeleportHistoryDropdown`
(new, +408), `TeleportModalSheet` (+209/-27), `Root` (+107/-52,
mostly re-indent), `Prefs` (+46), `SavedAccountProfiles` (+58),
`InventoryActionLogic` (+35/-3), `LoginScreen` (+32/-3),
`WorldScreen` (+38/-1), `OutfitBomDialogs` (+28/-19),
`MoreScreens` (+18), `AutoBugReporter` (+4). PLUS the pulled-forward
sub-chunk D contract credited here so cycle 448 does not re-mirror
it: `Models.kt` TeleportHistoryEntry/Filter (DEFAULT_MAX_RECENT 32,
SAME_SPOT 2 m merge/filter) and InventoryState
resolveItem/linkTargetId/effectiveAssetType link-chain (implementation
already landed cycle 420 in `WearableResolutionPolicy.h`; this leg
pins the 5959400e vectors against it). Sub-chunk A was cycle 445
(`McpRelayPolicy.h`, scope labels/summaries + URL validation reused),
B was cycle 446 (`McpAppShellPolicy.h`).

Landed locally as `winui/LinkpointWinUI/McpUiTeleportPolicy.h` (pure
C++ contract, no WinRT/XAML/sockets; shell owns controls, storage,
clipboard). Registered in vcxproj + filters. Contract-only: no live
MCP control-center / teleport-history surface on Windows yet, no
wiring claimed. UNVERIFIED-ON-WINDOWS (no MSVC/WinUI compile). Not
pushed: Shout-fix re-chain onto pc head `9637acf8` + signer gate
pending (Windows loop owns it).

Covered: control center (4-scope picker order/icons/tags, per-scope
display URL with stored/example fallbacks, public/relay URL fields
validated via cycle-445 McpRelayProtocol incl. supporting text,
error/apply gates and applied notices, status summary, endpoint
label, local-loopback secondary line, client-config snippet relay
vs http shapes, Quick Permission Profiles card); teleport history
(entry labels/query matching, same-spot/merge/filter exact incl.
maxEntries<=0 quirk, pipe codec esc/unesc/encode/decode skip rules,
per-grid pref key + sanitizeKey, dropdown age format/trigger/panel/
empty/no-match/item strings, sizes, alphas, animation timings,
select effects); banner (200/260 ms fades, reduced-motion scale<=0,
shouldShow silent-local rule, 220 ms progress, logo/history wiring
tags); Root (pending-approval overlay suppression in own MCP card,
460 dp cap, tab/zen navigation consume-always rules, split cockpit
>=840 dp 0.64/0.36, banner visibility); Prefs (mcp scope/public/relay
persistence keys, legacy LAN-flag fallback + setter rule, 512-char
URL cap); inventory (asset types 24/25/49/56/57, link-aware labels,
wearable-or-attachable, primary-tap decisions); Login MCP_AGENT
overlay + button; World tools subtitle/dropdown wiring; More
navigation; Outfit BoM entry derivation + summary; AutoBugReporter
recentBreadcrumbs (default 30, clamp 1..60).

Windows translation notes: Compose dp map 1:1 to WinUI effective
pixels (48 dp targets stay 48 epx); dropdowns become mouse/keyboard
flyout/list surfaces; Keystore wording becomes Credential Manager;
animator-duration-scale reduced-motion maps to the Windows
animations setting at scale 0.

Catch-up: live WinUI control-center/teleport-history wiring over base
C ABI (U-67), Credential Manager token storage, MSVC compile, push
re-chain/signer.
