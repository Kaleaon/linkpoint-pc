package app.linkpoint.pc

import java.awt.Color

/**
 * Design-pack shells + Root 4-shell dispatch + CRT riders — the R5
 * piece of Android a60b1d1c ("feat(viewer): add new UI layout packs
 * and movement preferences", v2.0.0.106; remote Linkpoint-Android
 * head d7557524), mirror cycle 353. The FIFTH and LAST bounded
 * piece of the §1c remainder (D348-18; R1 cycle 349, R2 cycle 350,
 * R3 cycle 351, R4 cycle 352).
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (verified this cycle via local git, pinned-rev
 * `git show` / `git grep` — the local working-tree HEAD 3616dcf is
 * NOT on the a60b1d1c line, so no working-tree grep was used):
 * - DesignPackShells.kt NEW file, +991/-0, 991 lines, blob
 *   81229d7db40b39538e3f6b672070401302a99d48 (git hash-object
 *   recomputed == tree entry at a60b1d1c).
 * - Root.kt +340/-41, 2,102 -> 2,401 lines, blob 18fa1635
 *   (parent 11a3bd14), 10 hunks.
 * DesignPackShells.kt holds 7 composables: the public
 * [CrtScanlineOverlay] + 4 internal shells ([PipBoyConsoleShell],
 * [StargateCommandShell], [LiquidGlassShell], [M3ExpressiveShell])
 * + 2 private helpers ([PipBoyTelemetryCell],
 * [StargateChevronStrip]). Root.kt gains the 4-shell dispatch (4
 * new `NavChrome -> Shell` branches in Main), the CRT host wiring
 * (LinkpointApp collects host.crtEffectsEnabled into
 * LinkpointTheme), and the HeaderActionIcons rewrite (private ->
 * internal, teleport buttons moved into a new Unified Account Hub
 * sheet, presence quick-switch strip, alt switcher, safe Log Out
 * footer) + rememberImeVisible / keyboardSafeScaffoldBody private
 * -> internal so DesignPackShells.kt (same package) can use them.
 *
 * CONSUMES R1 (cycle 349) only, and only through Root.kt:
 * `layout.uppercaseHeaders` (Root.kt:185, formattedTitle) and
 * `layout.borderWidth` (Root.kt:841, Account Hub alt-switcher
 * border) — both R1 SettingsThemeStyle fields, both already
 * modelled on Windows ([PcSettingsThemeStyle] /
 * [PcLayoutPack.uppercaseHeaders] / [PcLayoutPack.borderWidth]).
 * R2 (AppearancePicker), R3 (PeopleScreens / RadarScreen) and R4
 * (MoreScreens) are NOT referenced by either R5 file — verified by
 * pinned-rev grep, never assumed. The pre-existing
 * `Tab.RADAR -> RadarScreen(host)` / `Tab.MORE -> MoreScreen(host)`
 * arms in Root.kt's activeContent dispatch are OUTSIDE the R5
 * hunks (untouched). Presence: DesignPackShells.kt:117 (Pip-Boy
 * telemetry STAT cell) and Root.kt:652 (Account Hub presence dot)
 * read host.session.presenceConfig — the standing base gap (base
 * has no presenceConfig/setPresence); Android consumes its
 * trunk-local presenceConfig, Windows takes [PcPresenceStatus].
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The shells become data: enums + resolved geometry records
 *   (dp as Float, colours as resolved java.awt.Color + px). The
 *   WinUI 3 shell draws them; the bridge renders the same records
 *   with Swing when the shells land there (follow-up, gap G353-2).
 * - Colour-role mapping (Android Material ColorScheme ->
 *   PcThemeColors), as established in R4: background -> bg,
 *   surfaceContainer -> surf, surfaceContainerLow -> surf
 *   (G348-2 — the bridge has no low-container token; R5 does NOT
 *   change this collapse, it consumes surfaceContainerLow in the
 *   Stargate rail/topBar/dock, the M3 Scaffold container and the
 *   Account Hub sheet), surfaceContainerHigh -> surf2,
 *   primary -> pri, primaryContainer -> priC,
 *   onPrimaryContainer -> onPriC, secondary -> sec, tertiary ->
 *   sec2 (the same tertiary substitution PcPresetGroupStyle.accent
 *   uses), onSurface -> ink, onSurfaceVariant -> ink2,
 *   outlineVariant -> outv, error -> err.
 * - Android `NavChrome` has 17 values; [PcNavChrome] has 15 —
 *   ORBITAL_HUD and COMPACT_DOCK are still unported (gap G348-1
 *   carried). The 4 new shells map 1:1 onto the 4 new PcNavChrome
 *   values; the other 11 PcNavChrome values resolve to null here —
 *   their shells were modelled in earlier cycles (PcNavChromeGeometry
 *   / PcWorldChrome), not in this file. The 5 cycle-370 chromes
 *   (WINAMP_CLASSIC, WIN95_CLASSIC, FRUTIGER_AERO, PSP_XMB,
 *   MAC_AQUA) also resolve to null — their shells are the
 *   design-gated ClassicAppShells, not modelled here.
 * - Android `Tab` has 6 entries (CHAT / PEOPLE / RADAR / MAP /
 *   WORLD / MORE); the bridge session window has its own tab set
 *   (Swing JTabbedPane, string tabs), so [PcDesignPackTab] is the
 *   Android tab inventory translated to a Windows model for the
 *   dispatch + chevron math — not a claim the bridge has these tabs.
 * - The CRT overlay is modelled as data ([PcCrtScanlineOverlay]):
 *   line/glow/vignette alphas, 3dp step / 1dp stroke, radial
 *   gradient stops + centre + radius factor, testTag. The
 *   CompositionLocal chain (Prefs -> ViewerHost flow ->
 *   LinkpointTheme param -> LocalCrtEffectsEnabled) is modelled as
 *   the one CRT rule below; there is no Compose here to provide it.
 * - HeaderActionIcons private -> internal has no Windows analogue
 *   to do: the Pc model functions are already public in the
 *   package (gap G353-4 records this, nothing to change).
 *
 * CRT — THE ONE RULE (reconciles the cycle-352 divergence):
 * default TRUE at every level on Android (Prefs
 * `crt_effects_enabled` default true, ViewerHost flow initialised
 * from Prefs, LinkpointTheme param default true,
 * LocalCrtEffectsEnabled default true) and now on Windows too:
 * [AppConfig.crtEffectsEnabled] default true, persisted under the
 * same key `crt_effects_enabled` (gap G350-4 CLOSED this leg —
 * the key + [AppConfig.withCrtEffectsEnabled] land here), the
 * Appearance-panel switch row is PIP_BOY-only (R2), the
 * SettingsScreen wiring passes the live state + toggle (R4), and
 * the overlay renders iff `pack == PIP_BOY && crtEnabled`
 * ([PcCrtScanlineOverlay.overlayVisible]). The other shells'
 * stances are theirs to state in their R5 legs (macOS overlay
 * default true, iOS statics true but view false, Linux UNSET -1);
 * the Windows rule is complete and stated here.
 *
 * FORWARD/BACK: movement forward/back is UNTOUCHED by R5 — zero
 * setMovement / move / joystick hits in either R5 file
 * (pinned-rev grep). The Root.kt HeaderActionIcons rewrite DOES
 * relocate the TELEPORT-history back/forward buttons (same verbs
 * host.session.teleportBack()/teleportForward(), same testTags,
 * now OutlinedButtons inside the Account Hub sheet, shown only
 * when canGoBack || canGoForward) — teleport history, not
 * movement. If Joe's symptom persists on 2.0.4, the cause is
 * outside W1-W9, NavChrome, R1, R2, R3, R4, and now also R5.
 * W/S + arrows still move only the orbit camera on Windows; the
 * keyboard->avatar mount is still the open product decision.
 *
 * STALE-STICK: R5 adds NO style-change call site — the dispatch
 * branches call onSelectTab (tab only) and the Hub calls
 * setPresenceStatus (presence, not style); no layout/palette
 * change is reachable from this chunk. Gap G350-5 stands: no
 * bridge call site invokes PcMovementPad.resetState() on any
 * appearance apply (Main.kt:3245 applies PcTheme with no reset).
 *
 * V-910.1: HELD — zero ChatBar / chat-input hits in either R5
 * file (pinned-rev grep); no chat-bar geometry is defined or
 * touched here. The LCARS chat-bar input 20/10/20/10, feed
 * 16/8/8/8 pins from cycle 352 stand.
 *
 * SURFACE SLOTS (G348-2): R5 consumes surfaceContainerLow
 * (Stargate rail/topBar/dock, M3 Scaffold container, Account Hub
 * sheet containerColor) and surfaceContainerHigh (Liquid Glass
 * rail/canopy/dock, Hub alt-switcher surface). Both collapse as
 * before — surfaceContainerLow -> surf, surfaceContainerHigh ->
 * surf2 — R5 changes neither mapping.
 */

/** The Android Tab inventory (Root.kt:62-69), 6 entries, labels verbatim. */
enum class PcDesignPackTab(val label: String) {
    CHAT("Chat"),
    PEOPLE("People"),
    RADAR("Radar"),
    MAP("Map"),
    WORLD("World"),
    MORE("More"),
    ;
}

/**
 * The 4 new design-pack shells (DesignPackShells.kt). The Android
 * shell order in Root.kt's dispatch is PIP_BOY, STARGATE_COMMAND,
 * LIQUID_GLASS, M3_EXPRESSIVE — preserved here.
 */
enum class PcDesignPackShell(val testTagRoot: String) {
    PIP_BOY("shell_pipboy_root"),
    STARGATE_COMMAND("shell_stargate_root"),
    LIQUID_GLASS("shell_liquid_glass_root"),
    M3_EXPRESSIVE("shell_m3_expressive_root"),
    ;
}

/** The 12-argument call site every Root.kt dispatch branch passes to its shell. */
data class PcShellCallSite(
    /** Android: title = formattedTitle (R1 uppercaseHeaders applied). */
    val title: String,
    /** Android: subtitle = residentSubtitle. */
    val subtitle: String,
    /** Android: balance = balanceText. */
    val balance: String,
    /** Android: selectedTab = tab. */
    val selectedTab: PcDesignPackTab,
    /** Android: isWide. */
    val isWide: Boolean,
    /** Android: snack = snack (SnackbarHostState). */
    val snackHost: String,
    /** Android: host = host (ViewerHost). */
    val host: String,
    /** Android: onSelectTab = { tab = it } — tab only, never a style change. */
    val onSelectTab: String,
    /** Android: onOpenBalance = onOpenBalancePill. */
    val onOpenBalance: String,
    /** Android: onOpenMyProfile = host::openOwnProfile. */
    val onOpenMyProfile: String,
    /** Android: onOpenAppearance = { showAppearanceSheet = true }. */
    val onOpenAppearance: String,
    /** Android: onLogout = host::logout. */
    val onLogout: String,
    /** Android content lambda: activeContent(tab, false) { zenMode = !zenMode }. */
    val content: String,
)

/** One resolved dispatch mount: which shell a chrome resolves to, with its call site. */
data class PcShellMount(
    val chrome: PcNavChrome,
    val shell: PcDesignPackShell,
    val callSite: PcShellCallSite,
)

object PcDesignPackShells {

    /** Android testTag for the CRT overlay (CrtScanlineOverlay Canvas). */
    const val CRT_OVERLAY_TEST_TAG = "pipboy_crt_scanline_overlay"

    /** The AppConfig / Android Prefs key for the CRT host boolean. */
    const val CRT_APP_CONFIG_KEY = "crt_effects_enabled"

    // NOTE: the CRT host boolean itself lives in AppConfig
    // (AppConfig.crtEffectsEnabled, default true, persisted under
    // CRT_APP_CONFIG_KEY — G350-4, closed this leg). This model
    // takes the boolean as a parameter (overlayVisible) so it stays
    // in the standalone-compilable pure-model subset; AppConfig
    // cannot compile standalone (it imports base classes).

    /**
     * The Root.kt 4-shell dispatch (Main, after the 8 pre-existing
     * shell branches): the 4 new packs resolve to their shells, the
     * other 11 PcNavChrome values resolve to null (their shells were
     * modelled in earlier cycles, or — for the 5 cycle-370 chromes —
     * are the design-gated ClassicAppShells). Android NavChrome has
     * 17 values; ORBITAL_HUD + COMPACT_DOCK have no PcNavChrome
     * value (G348-1).
     */
    fun shellFor(chrome: PcNavChrome): PcDesignPackShell? = when (chrome) {
        PcNavChrome.PIP_BOY -> PcDesignPackShell.PIP_BOY
        PcNavChrome.STARGATE_COMMAND -> PcDesignPackShell.STARGATE_COMMAND
        PcNavChrome.LIQUID_GLASS -> PcDesignPackShell.LIQUID_GLASS
        PcNavChrome.M3_EXPRESSIVE -> PcDesignPackShell.M3_EXPRESSIVE
        PcNavChrome.BOTTOM_DOCK,
        PcNavChrome.BOTTOM_TERMINAL,
        PcNavChrome.LCARS_SPLIT_FRAME,
        PcNavChrome.TOP_PIVOT,
        PcNavChrome.LEFT_RAIL,
        PcNavChrome.BOTTOM_EDITORIAL,
        PcNavChrome.ORBITAL_HUD,
        PcNavChrome.COMPACT_DOCK,
        // Cycle 370: the 5 classic-app chromes resolve to null — their
        // shells are the design-gated ClassicAppShells (no design
        // contract yet), not modelled here.
        PcNavChrome.WINAMP_CLASSIC,
        PcNavChrome.WIN95_CLASSIC,
        PcNavChrome.FRUTIGER_AERO,
        PcNavChrome.PSP_XMB,
        PcNavChrome.MAC_AQUA,
        PcNavChrome.SWISS_GRID,
        PcNavChrome.BRUTALIST,
        PcNavChrome.SKEUOMORPH,
        PcNavChrome.CYBERPUNK -> null
    }

    /** The full dispatch mount for a chrome, or null when it is not a design-pack shell. */
    fun mountFor(
        chrome: PcNavChrome,
        title: String,
        subtitle: String,
        balance: String,
        selectedTab: PcDesignPackTab,
        isWide: Boolean,
    ): PcShellMount? {
        val shell = shellFor(chrome) ?: return null
        return PcShellMount(
            chrome = chrome,
            shell = shell,
            callSite = PcShellCallSite(
                title = title,
                subtitle = subtitle,
                balance = balance,
                selectedTab = selectedTab,
                isWide = isWide,
                snackHost = "snack",
                host = "host",
                onSelectTab = "{ tab = it }",
                onOpenBalance = "onOpenBalancePill",
                onOpenMyProfile = "host::openOwnProfile",
                onOpenAppearance = "{ showAppearanceSheet = true }",
                onLogout = "host::logout",
                content = "activeContent(tab, false) { zenMode = !zenMode }",
            ),
        )
    }

    /**
     * R1 consumption (Root.kt:185): the dispatch title is
     * formattedTitle = regionTitle.uppercase() iff the pack sets
     * uppercaseHeaders, else the raw region title.
     */
    fun formattedTitle(regionTitle: String, layout: PcLayoutPack): String =
        if (layout.uppercaseHeaders) regionTitle.uppercase() else regionTitle

    /** Surface slot: surfaceContainerLow collapses to surf (G348-2, unchanged by R5). */
    fun shellSurfaceLow(colors: PcThemeColors): Color = colors.surf

    /** Surface slot: surfaceContainerHigh collapses to surf2 (G348-2, unchanged by R5). */
    fun shellSurfaceHigh(colors: PcThemeColors): Color = colors.surf2

    // ---- Pip-Boy console shell (DesignPackShells.kt §9) ----

    /** Wide-layout side rail width (Android 118.dp). */
    const val PIP_BOY_RAIL_WIDTH_DP = 118f

    /** Rail / bezel divider thickness (Android 1.5.dp). */
    const val PIP_BOY_DIVIDER_DP = 1.5f

    /** Tab row minimum height (Android defaultMinSize(minHeight = 48.dp)). */
    const val PIP_BOY_TAB_MIN_HEIGHT_DP = 48f

    /** Tab row corner radius (Android RoundedCornerShape(2.dp)). */
    const val PIP_BOY_TAB_CORNER_DP = 2f

    /** Tab row border width when active (Android 1.5.dp). */
    const val PIP_BOY_TAB_BORDER_ACTIVE_DP = 1.5f

    /** Tab row border width when idle (Android 0.75.dp). */
    const val PIP_BOY_TAB_BORDER_IDLE_DP = 0.75f

    /** Tab icon size (Android 16.dp). */
    const val PIP_BOY_TAB_ICON_DP = 16f

    /** Top phosphor bezel hairline (Android HorizontalDivider 1.5.dp, primary). */
    const val PIP_BOY_BEZEL_DP = 1.5f

    /** Mobile top-tab minimum width (Android defaultMinSize(minWidth = 56.dp)). */
    const val PIP_BOY_TOP_TAB_MIN_WIDTH_DP = 56f

    /** Mobile top-tab minimum height (Android defaultMinSize(minHeight = 48.dp)). */
    const val PIP_BOY_TOP_TAB_MIN_HEIGHT_DP = 48f

    /** Notched top-tab rise (Android drawBehind topY = 4.dp). */
    const val PIP_BOY_TOP_TAB_NOTCH_DP = 4f

    /** Mobile top-tab letter spacing (Android 1.1.sp). */
    const val PIP_BOY_TOP_TAB_LETTER_SPACING = 1.1f

    /** Telemetry cell horizontal padding (Android 8.dp). */
    const val PIP_BOY_CELL_PADDING_H_DP = 8f

    /** Telemetry cell vertical padding (Android 5.dp). */
    const val PIP_BOY_CELL_PADDING_V_DP = 5f

    /** Telemetry cell corner radius (Android RoundedCornerShape(2.dp)). */
    const val PIP_BOY_CELL_CORNER_DP = 2f

    /** Telemetry cell border width (Android 1.dp, primary @ 0.45). */
    const val PIP_BOY_CELL_BORDER_DP = 1f

    /** Active tab background alpha (Android primaryContainer @ 0.65). */
    const val PIP_BOY_TAB_ACTIVE_BG_ALPHA = 0.65f

    /** Rail divider alpha (Android primary @ 0.70). */
    const val PIP_BOY_DIVIDER_ALPHA = 0.70f

    /** Telemetry cell background alpha (Android primaryContainer @ 0.28). */
    const val PIP_BOY_CELL_BG_ALPHA = 0.28f

    /** Telemetry cell border alpha (Android primary @ 0.45). */
    const val PIP_BOY_CELL_BORDER_ALPHA = 0.45f

    /** Rail header text (Android "[ PIP-OS ]"). */
    const val PIP_BOY_RAIL_HEADER = "[ PIP-OS ]"

    /** The Pip-Boy title is bracketed: "[ $title ]". */
    fun pipBoyTitle(title: String): String = "[ $title ]"

    /** The Pip-Boy subtitle is uppercased. */
    fun pipBoySubtitle(subtitle: String): String = subtitle.uppercase()

    /** Telemetry STAT cell: the presence status label, uppercased. */
    fun pipBoyTelemetryStat(status: PcPresenceStatus): String = status.label.uppercase()

    /** Telemetry bar testTag. */
    const val PIP_BOY_TELEMETRY_BAR_TEST_TAG = "shell_pipboy_telemetry_bar"

    /** Wide rail testTag. */
    const val PIP_BOY_RAIL_TEST_TAG = "shell_pipboy_rail"

    /** Mobile top-tabs testTag. */
    const val PIP_BOY_TOP_TABS_TEST_TAG = "shell_pipboy_top_tabs"

    // ---- Stargate Command shell (DesignPackShells.kt §10) ----

    /** Wide-layout side rail width (Android 96.dp). */
    const val STARGATE_RAIL_WIDTH_DP = 96f

    /** Chevron strip height (Android 10.dp). */
    const val STARGATE_CHEVRON_STRIP_HEIGHT_DP = 10f

    /** Chevron count (Android 7). */
    const val STARGATE_CHEVRON_COUNT = 7

    /** Chevron gap (Android 6.dp). */
    const val STARGATE_CHEVRON_GAP_DP = 6f

    /** Chevron tip inset (Android 4.dp). */
    const val STARGATE_CHEVRON_TIP_DP = 4f

    /** Divider thickness (Android 1.25.dp). */
    const val STARGATE_DIVIDER_DP = 1.25f

    /** Dock tab minimum height (Android defaultMinSize(minHeight = 52.dp)). */
    const val STARGATE_DOCK_TAB_MIN_HEIGHT_DP = 52f

    /** Dock / rail tab corner radius (Android RoundedCornerShape(4.dp)). */
    const val STARGATE_TAB_CORNER_DP = 4f

    /** Dock tab border width when active (Android 1.25.dp). */
    const val STARGATE_TAB_BORDER_ACTIVE_DP = 1.25f

    /** Dock tab border width when idle (Android 0.75.dp). */
    const val STARGATE_TAB_BORDER_IDLE_DP = 0.75f

    /** Active dock indicator bar width (Android 18.dp). */
    const val STARGATE_ACTIVE_BAR_WIDTH_DP = 18f

    /** Idle dock indicator bar width (Android 8.dp). */
    const val STARGATE_IDLE_BAR_WIDTH_DP = 8f

    /** Dock indicator bar height (Android 2.5.dp). */
    const val STARGATE_BAR_HEIGHT_DP = 2.5f

    /** Dock tab label size (Android 9.sp). */
    const val STARGATE_DOCK_LABEL_SP = 9f

    /** Tab icon size (Android 18.dp). */
    const val STARGATE_TAB_ICON_DP = 18f

    /** Rail header text (Android "SGC"). */
    const val STARGATE_RAIL_HEADER = "SGC"

    /** Rail header letter spacing (Android 2.sp). */
    const val STARGATE_RAIL_LETTER_SPACING = 2f

    /** Active tab background alpha (Android primaryContainer @ 0.72 rail / 0.65 dock). */
    const val STARGATE_RAIL_ACTIVE_BG_ALPHA = 0.72f
    const val STARGATE_DOCK_ACTIVE_BG_ALPHA = 0.65f

    /** Engaged (passed) chevron colour alpha (Android secondary @ 0.70). */
    const val STARGATE_CHEVRON_ENGAGED_ALPHA = 0.70f

    /** Idle chevron colour alpha (Android outlineVariant @ 0.45). */
    const val STARGATE_CHEVRON_IDLE_ALPHA = 0.45f

    /** Wide rail testTag. */
    const val STARGATE_RAIL_TEST_TAG = "shell_stargate_rail"

    /** Bottom dock testTag. */
    const val STARGATE_DOCK_TEST_TAG = "shell_stargate_dock"

    /**
     * Chevron lock index: selectedTab.ordinal coerced to 0..6.
     * There are 6 tabs, so the index is 0..5 — the 7th chevron
     * (index 6) can NEVER lock or engage (gap G353-1).
     */
    fun stargateActiveChevronIndex(tab: PcDesignPackTab): Int =
        tab.ordinal.coerceIn(0, STARGATE_CHEVRON_COUNT - 1)

    /** Chevron colour role for one strip segment. */
    fun stargateChevronColor(
        index: Int,
        activeIndex: Int,
        colors: PcThemeColors,
    ): Color = when {
        index == activeIndex -> colors.pri
        index < activeIndex -> PcNavChromeGeometry.withAlpha(colors.sec, STARGATE_CHEVRON_ENGAGED_ALPHA)
        else -> PcNavChromeGeometry.withAlpha(colors.outv, STARGATE_CHEVRON_IDLE_ALPHA)
    }

    /** Stargate subtitle: "CHEVRON ${n+1} · ${subtitle.uppercase()}". */
    fun stargateSubtitle(tab: PcDesignPackTab, subtitle: String): String =
        "CHEVRON ${stargateActiveChevronIndex(tab) + 1} · ${subtitle.uppercase()}"

    // ---- Liquid Glass shell (DesignPackShells.kt §11) ----

    /** Wide-layout floating rail width (Android 84.dp). */
    const val LIQUID_RAIL_WIDTH_DP = 84f

    /** Rail capsule corner radius (Android RoundedCornerShape(28.dp)). */
    const val LIQUID_RAIL_CORNER_DP = 28f

    /** Rail capsule surface alpha (Android surfaceContainerHigh @ 0.84). */
    const val LIQUID_RAIL_ALPHA = 0.84f

    /** Top canopy capsule corner radius (Android RoundedCornerShape(24.dp)). */
    const val LIQUID_CANOPY_CORNER_DP = 24f

    /** Top canopy surface alpha (Android surfaceContainerHigh @ 0.86). */
    const val LIQUID_CANOPY_ALPHA = 0.86f

    /** Bottom dock capsule corner radius (Android RoundedCornerShape(28.dp)). */
    const val LIQUID_DOCK_CORNER_DP = 28f

    /** Bottom dock surface alpha (Android surfaceContainerHigh @ 0.88). */
    const val LIQUID_DOCK_ALPHA = 0.88f

    /** Rail / dock tonal + shadow elevation (Android 6.dp). */
    const val LIQUID_RAIL_ELEVATION_DP = 6f

    /** Top canopy elevation (Android 4.dp). */
    const val LIQUID_CANOPY_ELEVATION_DP = 4f

    /** Bottom dock elevation (Android 6.dp). */
    const val LIQUID_DOCK_ELEVATION_DP = 6f

    /** Rail pill corner radius (Android RoundedCornerShape(20.dp)). */
    const val LIQUID_RAIL_PILL_CORNER_DP = 20f

    /** Dock pill corner radius (Android RoundedCornerShape(22.dp)). */
    const val LIQUID_DOCK_PILL_CORNER_DP = 22f

    /** Rail pill icon size (Android 20.dp). */
    const val LIQUID_RAIL_ICON_DP = 20f

    /** Dock pill icon size (Android 19.dp). */
    const val LIQUID_DOCK_ICON_DP = 19f

    /** Dock pill label size (Android 10.sp). */
    const val LIQUID_DOCK_LABEL_SP = 10f

    /** Glass rim gradient top alpha (Android onSurface @ 0.26). */
    const val LIQUID_RIM_TOP_ALPHA = 0.26f

    /** Glass rim gradient bottom alpha (Android primary @ 0.18). */
    const val LIQUID_RIM_BOTTOM_ALPHA = 0.18f

    /** Active pill background alpha (Android primaryContainer @ 0.85). */
    const val LIQUID_PILL_ACTIVE_BG_ALPHA = 0.85f

    /** Liquid Glass labels are NOT uppercased (unlike Pip-Boy / Stargate). */
    fun liquidGlassLabel(label: String): String = label

    /** Wide rail testTag. */
    const val LIQUID_RAIL_TEST_TAG = "shell_liquid_glass_rail"

    /** Bottom dock testTag. */
    const val LIQUID_DOCK_TEST_TAG = "shell_liquid_glass_dock"

    // ---- Material 3 Expressive shell (DesignPackShells.kt §12) ----

    /** Content surface top corner radius (Android RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)). */
    const val M3_CONTENT_TOP_CORNER_DP = 24f

    /** Bottom dock (NavigationBar) tonal elevation (Android 4.dp). */
    const val M3_DOCK_ELEVATION_DP = 4f

    /** Wide rail testTag (NavigationRail). */
    const val M3_RAIL_TEST_TAG = "shell_m3_expressive_rail"

    /** Bottom dock testTag (NavigationBar). */
    const val M3_DOCK_TEST_TAG = "shell_m3_expressive_dock"

    /** M3 subtitle is NOT uppercased (labelSmall, primary, SemiBold). */
    fun m3Subtitle(subtitle: String): String = subtitle

    // ---- CRT scanline overlay (DesignPackShells.kt: CrtScanlineOverlay) ----

    /** Scanline step (Android 3.dp, coerced to at least 3px). */
    const val CRT_STEP_DP = 3f

    /** Scanline stroke width (Android 1.dp, coerced to at least 1px). */
    const val CRT_STROKE_DP = 1f

    /** Scanline colour alpha on a light scheme (Android primary @ 0.045). */
    const val CRT_LINE_ALPHA_LIGHT = 0.045f

    /** Scanline colour alpha on a dark scheme (Android black @ 0.14). */
    const val CRT_LINE_ALPHA_DARK = 0.14f

    /** Phosphor glow alpha on a light scheme (Android primary @ 0.03). */
    const val CRT_GLOW_ALPHA_LIGHT = 0.03f

    /** Phosphor glow alpha on a dark scheme (Android primary @ 0.045). */
    const val CRT_GLOW_ALPHA_DARK = 0.045f

    /** Vignette edge alpha on a light scheme (Android onSurface @ 0.06). */
    const val CRT_VIGNETTE_ALPHA_LIGHT = 0.06f

    /** Vignette edge alpha on a dark scheme (Android black @ 0.22). */
    const val CRT_VIGNETTE_ALPHA_DARK = 0.22f

    /** Radial gradient stops: glow at 0.0, transparent at 0.68, vignette at 1.0. */
    val CRT_GRADIENT_STOPS: List<Float> = listOf(0.0f, 0.68f, 1.0f)

    /** Radial gradient centre (Android Offset(0.5w, 0.45h)). */
    const val CRT_GRADIENT_CENTER_X = 0.5f
    const val CRT_GRADIENT_CENTER_Y = 0.45f

    /** Radial gradient radius factor (Android 0.78 * max(width, height)). */
    const val CRT_GRADIENT_RADIUS_FACTOR = 0.78f

    /** The overlay renders iff the pack is PIP_BOY and the host boolean is on. */
    fun overlayVisible(chrome: PcNavChrome, crtEnabled: Boolean): Boolean =
        chrome == PcNavChrome.PIP_BOY && crtEnabled

    /** Scanline colour: primary @ 0.045 (light) or black @ 0.14 (dark). */
    fun crtLineColor(colors: PcThemeColors): Color =
        if (colors.isLight) PcNavChromeGeometry.withAlpha(colors.pri, CRT_LINE_ALPHA_LIGHT)
        else PcNavChromeGeometry.withAlpha(Color.BLACK, CRT_LINE_ALPHA_DARK)

    /** Phosphor glow colour: primary @ 0.03 (light) or @ 0.045 (dark). */
    fun crtGlowColor(colors: PcThemeColors): Color =
        if (colors.isLight) PcNavChromeGeometry.withAlpha(colors.pri, CRT_GLOW_ALPHA_LIGHT)
        else PcNavChromeGeometry.withAlpha(colors.pri, CRT_GLOW_ALPHA_DARK)

    /** Vignette edge colour: onSurface @ 0.06 (light) or black @ 0.22 (dark). */
    fun crtVignetteColor(colors: PcThemeColors): Color =
        if (colors.isLight) PcNavChromeGeometry.withAlpha(colors.ink, CRT_VIGNETTE_ALPHA_LIGHT)
        else PcNavChromeGeometry.withAlpha(Color.BLACK, CRT_VIGNETTE_ALPHA_DARK)

    // ---- Unified Account Hub (Root.kt: HeaderActionIcons rewrite) ----

    /** Account Hub sheet testTag. */
    const val HUB_SHEET_TEST_TAG = "account_hub_sheet"

    /** Account Hub button testTag (top bar). */
    const val HUB_BUTTON_TEST_TAG = "topbar_account_hub_button"

    /** Presence quick-switch chip testTag stem (suffix: online / away / busy). */
    const val HUB_PRESENCE_TEST_TAG_PREFIX = "account_hub_presence_"

    /** Auto-Reply button testTag inside the Hub. */
    const val HUB_AUTOREPLY_TEST_TAG = "account_hub_autoreply_button"

    /** Alt-switcher button testTag inside the Hub. */
    const val HUB_ALT_SWITCHER_TEST_TAG = "topbar_alt_switcher_button"

    /** My Profile button testTag (moved into the Hub as a FilledTonalButton). */
    const val HUB_MY_PROFILE_TEST_TAG = "topbar_my_profile_button"

    /** Appearance button testTag — STAYS in the top bar (not moved into the Hub). */
    const val HUB_APPEARANCE_TEST_TAG = "topbar_appearance_button"

    /** Log Out button testTag (moved into the Hub footer as a full-width OutlinedButton). */
    const val HUB_LOGOUT_TEST_TAG = "topbar_logout_button"

    /** Teleport Back button testTag (moved from the top bar into the Hub's TP History section). */
    const val HUB_TP_BACK_TEST_TAG = "topbar_teleport_back_button"

    /** Teleport Forward button testTag (moved from the top bar into the Hub's TP History section). */
    const val HUB_TP_FORWARD_TEST_TAG = "topbar_teleport_forward_button"

    /** Presence dot size on the top-bar icon (Android 9.dp). */
    const val HUB_DOT_ICON_DP = 9f

    /** Presence dot size in the Hub sheet header (Android 11.dp). */
    const val HUB_DOT_SHEET_DP = 11f

    /** Presence dot border width (Android 1.5.dp, surface / surfaceContainerLow). */
    const val HUB_DOT_BORDER_DP = 1.5f

    /** Hub header avatar icon size (Android 38.dp). */
    const val HUB_HEADER_ICON_DP = 38f

    /** Hub action minimum height (Android defaultMinSize(minHeight = 48.dp)). */
    const val HUB_ACTION_MIN_HEIGHT_DP = 48f

    /** Hub alt-switcher surface alpha (Android surfaceContainerHigh @ 0.65). */
    const val HUB_ALT_SURFACE_ALPHA = 0.65f

    /** Hub alt-switcher border alpha (Android outlineVariant @ 0.50). */
    const val HUB_ALT_BORDER_ALPHA = 0.50f

    /** Hub Log Out footer border alpha (Android error @ 0.65). */
    const val HUB_LOGOUT_BORDER_ALPHA = 0.65f

    /** Hub divider alpha (Android outlineVariant @ 0.50). */
    const val HUB_DIVIDER_ALPHA = 0.50f

    /**
     * Presence dot colour: ONLINE -> primary, AWAY -> tertiary
     * (sec2 per the established tertiary substitution), BUSY ->
     * error (Root.kt: presenceDotColor).
     */
    fun hubPresenceDotColor(status: PcPresenceStatus, colors: PcThemeColors): Color = when (status) {
        PcPresenceStatus.ONLINE -> colors.pri
        PcPresenceStatus.AWAY -> colors.sec2
        PcPresenceStatus.BUSY -> colors.err
    }

    /** Presence quick-switch chip testTag for one status. */
    fun hubPresenceTestTag(status: PcPresenceStatus): String =
        HUB_PRESENCE_TEST_TAG_PREFIX + status.name.lowercase()

    /**
     * The Teleport History section shows iff Back or Forward is
     * available (Root.kt: `if (teleportHistory.canGoBack ||
     * teleportHistory.canGoForward)`). The buttons keep the same
     * testTags and the same session verbs — only their home moves.
     */
    fun tpHistoryVisible(canGoBack: Boolean, canGoForward: Boolean): Boolean =
        canGoBack || canGoForward

    /** The Hub's alt-switcher surface: surfaceContainerHigh @ 0.65 -> surf2 @ 0.65. */
    fun hubAltSurfaceColor(colors: PcThemeColors): Color =
        PcNavChromeGeometry.withAlpha(colors.surf2, HUB_ALT_SURFACE_ALPHA)

    /** The Hub's alt-switcher border: layout.borderWidth (R1), outlineVariant @ 0.50. */
    fun hubAltBorder(colors: PcThemeColors, layout: PcLayoutPack): PcChromeBorder =
        PcChromeBorder(
            layout.borderWidth,
            PcNavChromeGeometry.withAlpha(colors.outv, HUB_ALT_BORDER_ALPHA),
            "outlineVariant@0.50",
        )

    /**
     * Verbs reachable from this chunk, for the forward/back +
     * stale-stick audits: tab-select (not a style change), presence
     * set (not a style change), teleport-history back/forward
     * (teleport, not movement), logout. NO movement verb, NO
     * layout/palette change verb exists in R5.
     */
    val R5_REACHABLE_VERBS: List<String> = listOf(
        "onSelectTab",
        "setPresenceStatus",
        "teleportBack",
        "teleportForward",
        "logout",
    )
}
