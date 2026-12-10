package app.linkpoint.pc

/**
 * Mirror cycle 416 — compact render-stats HUD toggle contract
 * (Android b3e3f113, per coordinator brief s1008; the local Android
 * tree does not yet carry the chunk, so the contract below is pinned
 * from the brief, not re-read from trunk source — re-verify copy and
 * strip contents against trunk when it lands locally).
 *
 * Trunk contract being mirrored:
 *  - Prefs `show_render_stats`, default false.
 *  - ViewerHost `showRenderStats` / `setShowRenderStats`.
 *  - WorldScreen compact strip gated `else-if (showRenderStats)`
 *    (i.e. the full perf monitor, when shown, takes precedence and
 *    the compact strip is not stacked under it), ids
 *    `world_render_stats_overlay` / `world_stats_toggle_chip`.
 *  - A "Stats" chip in World Tools that toggles the strip and also
 *    clears the perf monitor.
 *  - A DeveloperSettings toggle for the same pref.
 *
 * Windows translation (mouse/keyboard, multi-window desktop — not a
 * copy of the phone layout): the pref is global (one value in
 * [AppConfig], persisted under the trunk key), while strip
 * visibility resolves per viewport window from that pref plus that
 * window's perf-monitor state. The Stats entry belongs in the
 * existing World Tools popup ([PcWorldToolsMenu]) as a checkable
 * mouse target, mirrored by the DeveloperSettings toggle; both
 * drive the same resolver here. No keyboard shortcut is pinned —
 * trunk pins none in the brief, so none is invented.
 *
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC. Contract only:
 * the bridge has no perf-monitor surface and no compact strip yet,
 * so nothing renders from this file this cycle; the WinUI 3 /
 * bridge wiring order is in winui/mirror416-windows-followup.md.
 */

/** Trunk Prefs key, kept verbatim so the pref name matches across shells. */
const val PC_SHOW_RENDER_STATS_PREF_KEY = "show_render_stats"

/** Trunk default: strip off until the user opts in. */
const val PC_SHOW_RENDER_STATS_DEFAULT = false

/** Trunk WorldScreen overlay id for the compact strip. */
const val PC_WORLD_RENDER_STATS_OVERLAY_ID = "world_render_stats_overlay"

/** Trunk World Tools chip id. */
const val PC_WORLD_STATS_TOGGLE_CHIP_ID = "world_stats_toggle_chip"

/** World Tools chip label (trunk: "Stats"). */
const val PC_WORLD_STATS_TOGGLE_CHIP_LABEL = "Stats"

/**
 * DeveloperSettings row label. Exact trunk copy was not in the
 * brief and the local Android tree predates the chunk, so this is
 * the plain label only — description copy is a recorded gap, not
 * invented here (see the follow-up doc).
 */
const val PC_DEVELOPER_SETTINGS_RENDER_STATS_LABEL = "Show render stats"

/** Which stats surface a viewport window shows. */
enum class PcRenderStatsOverlay {
    /** Neither surface. */
    NONE,

    /** The compact strip ([PC_WORLD_RENDER_STATS_OVERLAY_ID]). */
    COMPACT_STRIP,

    /** The full perf monitor; wins over the compact strip (trunk else-if). */
    PERF_MONITOR,
}

/**
 * Resolve one window's stats surface. Trunk gating is
 * `if (perfMonitor) … else if (showRenderStats) compactStrip`, so
 * the perf monitor suppresses the strip rather than stacking.
 */
fun resolvePcRenderStatsOverlay(
    perfMonitorVisible: Boolean,
    showRenderStats: Boolean,
): PcRenderStatsOverlay = when {
    perfMonitorVisible -> PcRenderStatsOverlay.PERF_MONITOR
    showRenderStats -> PcRenderStatsOverlay.COMPACT_STRIP
    else -> PcRenderStatsOverlay.NONE
}

/** State after a Stats-chip (or DeveloperSettings) toggle. */
data class PcRenderStatsToggleResult(
    val showRenderStats: Boolean,
    val perfMonitorVisible: Boolean,
)

/**
 * The Stats chip action: flip [showRenderStats] and clear the perf
 * monitor either way, so turning the strip on never leaves it
 * hidden behind the monitor and turning it off leaves no stats
 * surface up. The caller persists [PcRenderStatsToggleResult
 * .showRenderStats] under [PC_SHOW_RENDER_STATS_PREF_KEY]
 * (ViewerHost setShowRenderStats on trunk; [AppConfig] here).
 */
fun togglePcRenderStats(showRenderStats: Boolean): PcRenderStatsToggleResult =
    PcRenderStatsToggleResult(
        showRenderStats = !showRenderStats,
        perfMonitorVisible = false,
    )
