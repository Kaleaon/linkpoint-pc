# Mirror cycle 416 — compact render-stats HUD toggle: WinUI 3 follow-up

Translation spec + bridge contract. The bridge piece landed in
Kaleaon/linkpoint-pc (mirror cycle 416, local commit on top of
00572ee cycle 415 + 6cdb62c cycle 414, unlanded stack — push waits
on the Shout-fix re-chain onto remote 9637acf8, Windows loop owns
it; signer gate fail-closed). UNVERIFIED-ON-WINDOWS until Joe runs
it on his PC.

Trunk pin: Kaleaon/Linkpoint-Android b3e3f113, compact render-stats
HUD toggle chunk only, per coordinator brief s1008. The local
Android tree does not yet carry the chunk (grep for
show_render_stats / world_render_stats_overlay: no hits), so the
contract is pinned from the brief, not re-read from trunk source.

## What the trunk changed (per brief)

- Prefs `show_render_stats`, default false.
- ViewerHost `showRenderStats` / `setShowRenderStats`.
- WorldScreen compact strip gated `else-if (showRenderStats)` —
  the full perf monitor takes precedence, strip not stacked —
  ids `world_render_stats_overlay` / `world_stats_toggle_chip`.
- "Stats" chip in World Tools; toggling also clears perf monitor.
- DeveloperSettings toggle for the same pref (exact copy not in
  the brief — recorded gap below, not invented).

## Bridge contract landed this cycle

New `PcRenderStatsHud.kt`: pref key/default, overlay + chip ids,
Stats label, `PcRenderStatsOverlay` (NONE / COMPACT_STRIP /
PERF_MONITOR), `resolvePcRenderStatsOverlay` (else-if gating),
`togglePcRenderStats` (flip pref, clear perf monitor either way).
`AppConfig.showRenderStats` persists under the trunk key
`show_render_stats` (default false, load `== "true"` like
showLodDebug). Vectors in SelfTest
`runMirrorCycle416RenderStatsChecks()` (4 checks).

## WinUI 3 / bridge build order (Windows parameters)

1. World Tools popup gains a checkable "Stats" entry
   (`world_stats_toggle_chip`) reflecting `AppConfig
   .showRenderStats`; mouse click drives `togglePcRenderStats`,
   persists the pref, and clears that window's perf monitor.
   Not added this cycle: the bridge has no perf-monitor surface
   and no strip renderer, so a live entry today would be a dead
   click — land entry + strip together.
2. Compact strip (`world_render_stats_overlay`) renders per
   viewport window (multi-window: pref is global, visibility
   resolves per window via `resolvePcRenderStatsOverlay` with
   that window's perf-monitor state). Strip contents (which
   counters, format) are NOT in the brief — take them from trunk
   source when it lands locally; do not invent counters.
3. DeveloperSettings row ("Show render stats" label pinned;
   description copy pending trunk) binds the same pref/resolver.
4. No keyboard shortcut pinned — trunk pins none in the brief.

## Gaps (recorded — never faked)

- Contract only: no strip rendering, no perf monitor, no Tools
  entry, no DeveloperSettings row wired this cycle.
- Trunk source not re-read (local Android tree predates b3e3f113):
  strip contents + DeveloperSettings description copy unverified.
- SelfTest authored, not executed: build.sh needs ~4.5 GB
  (kotlinc -Xmx4g), memory available ~2.0 GB at leg time; disk
  55 GB, at the floor, no downloads. No MSVC/WinUI compile here.
- No base change; base-seed untouched. Nothing pushed.
