package app.linkpoint.pc

import java.awt.Color

/**
 * Login screen — the last unmirrored a60b1d1c remainder piece
 * ("feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106; remote Linkpoint-Android head d7557524), mirror
 * cycle 358.
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * LoginScreen.kt blob re-fetched this cycle (blob 1c75ea8f, 1,219
 * lines, 56,521 bytes — git-blob SHA recomputed locally from the
 * a60b1d1c tree entry AND via gh_fetch.py --blob; byte-identical):
 * ONLY the 87 + 60 + 3 = 150 lines — the pack-aware login header
 * `when (layout.navChrome)` (:275; the 4 new arms :330–:415), the
 * form-container `when` (:819; the 4 new arms :843–:902), and the
 * CRT overlay mount (:1085–1086). The 50-line
 * saved-accounts chip row is cycle 341; the 3 imports + 2 state
 * reads support the above. NOT in scope: login button, MFA flow,
 * checkboxes, footer, error handling — none of them is touched.
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code): the
 * bridge is a Swing desktop app; its login window is the Swing
 * LoginWindow in Main.kt. The header becomes a strip under the
 * LOGIN · 4010 title bar, the container becomes a painted holder
 * around the form panel (rounded fill + border in paintComponent,
 * so a later PcTheme.applyTo cannot clobber the pack colours), and
 * the CRT mount becomes a click-transparent scanline panel on the
 * frame's layered pane. Android dp == px at 96 DPI. This file is
 * the pure half only (no Swing, no AppConfig, no other bridge file)
 * so it compiles standalone.
 *
 * Colour-role mapping (Android Material ColorScheme ->
 * PcThemeColors; per the cycle-348 contract, G348-2): background
 * -> bg, surface -> surf, surfaceContainerLow -> surf (COLLAPSED —
 * the Low-vs-base container step is a one-step tonal difference
 * the bridge's 3-token scheme cannot express; the WinUI 3 shell,
 * which has the full M3 scheme, implements it exactly),
 * onSurface -> ink, primary -> pri, secondary -> sec,
 * primaryContainer -> priC, onPrimaryContainer -> onPriC,
 * outlineVariant -> outv, Color.Black -> Color.BLACK.
 *
 * CRT CORRECTION (brief premise stale): the brief says to drive
 * the mount by CRT_LOCAL_DEFAULT "until the AppConfig key lands
 * (G350-4)". The key HAS landed — cycle 353 closed G350-4
 * (AppConfig.crtEffectsEnabled, property "crt_effects_enabled",
 * default true, fail-open). Main.kt therefore passes the persisted
 * config.crtEffectsEnabled, exactly as Android passes its persisted
 * crtEnabled. [CRT_LOCAL_DEFAULT] stays as the model's fallback
 * constant (same value, same role as PcRadarScreen /
 * PcMoreScreens) for the WinUI shell + SelfTest — it is NOT the
 * login mount's driver any more.
 *
 * GAPS RECORDED HERE, not fixed here:
 * - G358-1: PcTheme.applyTo repaints every JLabel's foreground to
 *   ink when the Appearance dialog applies — the header strip's
 *   pri/sec/onPriC label colours are best-effort until applyTo
 *   learns pack-aware header colours. The container + pill fills
 *   survive (painted in paintComponent); header colours re-apply
 *   on the next login-window open. No behaviour change beyond the
 *   header/container/CRT mount.
 * - G358-2: Swing paints whole pixels at 96 DPI — the 1.5dp
 *   borders/divider paint at 2px and the 1dp borders at 1px.
 *   Radii 3/4/24/28 paint exact; the 1px Stargate chevron corner
 *   radius is sub-pixel and is not painted.
 * - The PC login form's start-location control is NOT part of this
 *   piece and is NOT touched (the bridge already has it — cycle 74
 *   fixed the cycle-1 defect; nothing to copy or fix here).
 *
 * FORWARD/BACK: untouched by this cycle — no movement verb, no
 * pad/joystick state, no dispatch change anywhere in this file.
 * STALE-STICK (cycle 346 §10.5): no joystick state exists in this
 * piece, so no reset is owed; the NEUTRAL reset on style change
 * stands untouched (PcMovementPad.styleChangeResetsJoystick).
 * V-910.1: the LCARS chat-bar geometry is not read or modified.
 *
 * Shell code is UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** Which pack's login header this record describes. */
enum class PcLoginHeaderKind {
    PIP_BOY,
    STARGATE_COMMAND,
    LIQUID_GLASS,
    M3_EXPRESSIVE,
}

/**
 * One pack's login header (Android LoginScreen.kt header `when`,
 * :275; the 4 new arms :330–:415). The 6 legacy bridge chromes (BOTTOM_DOCK,
 * BOTTOM_TERMINAL, LCARS_SPLIT_FRAME, TOP_PIVOT, LEFT_RAIL,
 * BOTTOM_EDITORIAL) have NO record — they keep the existing
 * LOGIN · 4010 title bar, exactly as Android's `else -> Unit`
 * keeps theirs. Android NavChrome has 12 values; PcNavChrome has
 * 10 — ORBITAL_HUD and COMPACT_DOCK are still unported (cycle 337
 * note, gap G348-1); their Android header arms are unreachable
 * from this model.
 */
data class PcLoginHeader(
    val kind: PcLoginHeaderKind,
    /** Primary line, verbatim from Android. */
    val title: String,
    /** Pip-Boy CRT badge ("CRT:ON" / "CRT:OFF"); null otherwise. */
    val badgeText: String?,
    /** Android testTag for the header. */
    val testTag: String,
    /** Pip-Boy divider thickness in dp (Android 1.5.dp); null otherwise. */
    val dividerThicknessDp: Float?,
    /** Pip-Boy divider alpha (Android primary @ 0.72); null otherwise. */
    val dividerAlpha: Float?,
    /** Stargate chevron count (Android repeat(7)); 0 otherwise. */
    val chevronCount: Int,
    /** Stargate centre chevron height in dp (Android 6.dp); 0 otherwise. */
    val chevronCenterHeightDp: Int,
    /** Stargate chevron height in dp (Android 4.dp); 0 otherwise. */
    val chevronHeightDp: Int,
    /** Pill corner radius in dp (Android 999.dp); 0 otherwise. */
    val pillRadiusDp: Int,
    /** Pill horizontal padding in dp (Android 12.dp); 0 otherwise. */
    val pillPaddingHorizontalDp: Int,
    /** Pill vertical padding in dp (Android 4.dp); 0 otherwise. */
    val pillPaddingVerticalDp: Int,
)

object PcLoginScreen {
    /** Fallback CRT boolean (default TRUE) — see the file doc: the login mount reads AppConfig, not this. */
    const val CRT_LOCAL_DEFAULT = true

    /** Pip-Boy header title, verbatim (LoginScreen.kt:343). */
    const val PIP_BOY_HEADER_TITLE = "[ LINKPOINT OS // SIGN IN ]"

    /** Stargate header title, verbatim (LoginScreen.kt:382). */
    const val STARGATE_HEADER_TITLE = "SGC DIALING CONSOLE // GRID LINK"

    /** Liquid Glass header title, verbatim (LoginScreen.kt:396). */
    const val LIQUID_GLASS_HEADER_TITLE = "Liquid Glass · Grid Access"

    /** M3 Expressive header title, verbatim (LoginScreen.kt:410). */
    const val M3_HEADER_TITLE = "EXPRESSIVE VIEWER"

    /** Pip-Boy header testTag (LoginScreen.kt:330). */
    const val PIP_BOY_HEADER_TEST_TAG = "login_header_pipboy"

    /** Stargate header testTag (LoginScreen.kt:356). */
    const val STARGATE_HEADER_TEST_TAG = "login_header_stargate"

    /** Liquid Glass header testTag (LoginScreen.kt:388). */
    const val LIQUID_GLASS_HEADER_TEST_TAG = "login_header_liquid_glass"

    /** M3 Expressive header testTag (LoginScreen.kt:403). */
    const val M3_HEADER_TEST_TAG = "login_header_m3_expressive"

    /** Pip-Boy divider thickness (Android 1.5.dp). */
    const val PIP_BOY_DIVIDER_THICKNESS_DP = 1.5f

    /** Pip-Boy divider alpha (Android primary @ 0.72). */
    const val PIP_BOY_DIVIDER_ALPHA = 0.72f

    /** Stargate chevron count (Android repeat(7)). */
    const val STARGATE_CHEVRON_COUNT = 7

    /** Stargate centre chevron height (Android 6.dp, idx 3). */
    const val STARGATE_CHEVRON_CENTER_HEIGHT_DP = 6

    /** Stargate chevron height (Android 4.dp, all other idx). */
    const val STARGATE_CHEVRON_HEIGHT_DP = 4

    /** Stargate secondary chevron alpha (Android secondary @ 0.55). */
    const val STARGATE_CHEVRON_SECONDARY_ALPHA = 0.55f

    /** Pill corner radius (Android 999.dp, both pill headers). */
    const val PILL_RADIUS_DP = 999

    /** Pill horizontal padding (Android 12.dp, both pill headers). */
    const val PILL_PADDING_HORIZONTAL_DP = 12

    /** Pill vertical padding (Android 4.dp, both pill headers). */
    const val PILL_PADDING_VERTICAL_DP = 4

    /** Liquid Glass pill background alpha (Android primaryContainer @ 0.52). */
    const val LIQUID_GLASS_PILL_BACKGROUND_ALPHA = 0.52f

    /** Liquid Glass pill border alpha (Android onSurface @ 0.18). */
    const val LIQUID_GLASS_PILL_BORDER_ALPHA = 0.18f

    /** Header stack spacing (Android Arrangement.spacedBy(6.dp) in both header Columns). */
    const val HEADER_STACK_SPACING_DP = 6

    /**
     * The pack's login header, or null for the 6 legacy chromes
     * (their header is unchanged — Android `else -> Unit`).
     * [crtEnabled] is the persisted CRT boolean (AppConfig
     * crtEffectsEnabled in Main.kt); it only feeds the Pip-Boy
     * "CRT:ON" / "CRT:OFF" badge.
     */
    fun headerFor(chrome: PcNavChrome, crtEnabled: Boolean): PcLoginHeader? = when (chrome) {
        PcNavChrome.PIP_BOY -> PcLoginHeader(
            kind = PcLoginHeaderKind.PIP_BOY,
            title = PIP_BOY_HEADER_TITLE,
            badgeText = if (crtEnabled) "CRT:ON" else "CRT:OFF",
            testTag = PIP_BOY_HEADER_TEST_TAG,
            dividerThicknessDp = PIP_BOY_DIVIDER_THICKNESS_DP,
            dividerAlpha = PIP_BOY_DIVIDER_ALPHA,
            chevronCount = 0,
            chevronCenterHeightDp = 0,
            chevronHeightDp = 0,
            pillRadiusDp = 0,
            pillPaddingHorizontalDp = 0,
            pillPaddingVerticalDp = 0,
        )
        PcNavChrome.STARGATE_COMMAND -> PcLoginHeader(
            kind = PcLoginHeaderKind.STARGATE_COMMAND,
            title = STARGATE_HEADER_TITLE,
            badgeText = null,
            testTag = STARGATE_HEADER_TEST_TAG,
            dividerThicknessDp = null,
            dividerAlpha = null,
            chevronCount = STARGATE_CHEVRON_COUNT,
            chevronCenterHeightDp = STARGATE_CHEVRON_CENTER_HEIGHT_DP,
            chevronHeightDp = STARGATE_CHEVRON_HEIGHT_DP,
            pillRadiusDp = 0,
            pillPaddingHorizontalDp = 0,
            pillPaddingVerticalDp = 0,
        )
        PcNavChrome.LIQUID_GLASS -> PcLoginHeader(
            kind = PcLoginHeaderKind.LIQUID_GLASS,
            title = LIQUID_GLASS_HEADER_TITLE,
            badgeText = null,
            testTag = LIQUID_GLASS_HEADER_TEST_TAG,
            dividerThicknessDp = null,
            dividerAlpha = null,
            chevronCount = 0,
            chevronCenterHeightDp = 0,
            chevronHeightDp = 0,
            pillRadiusDp = PILL_RADIUS_DP,
            pillPaddingHorizontalDp = PILL_PADDING_HORIZONTAL_DP,
            pillPaddingVerticalDp = PILL_PADDING_VERTICAL_DP,
        )
        PcNavChrome.M3_EXPRESSIVE -> PcLoginHeader(
            kind = PcLoginHeaderKind.M3_EXPRESSIVE,
            title = M3_HEADER_TITLE,
            badgeText = null,
            testTag = M3_HEADER_TEST_TAG,
            dividerThicknessDp = null,
            dividerAlpha = null,
            chevronCount = 0,
            chevronCenterHeightDp = 0,
            chevronHeightDp = 0,
            pillRadiusDp = PILL_RADIUS_DP,
            pillPaddingHorizontalDp = PILL_PADDING_HORIZONTAL_DP,
            pillPaddingVerticalDp = PILL_PADDING_VERTICAL_DP,
        )
        else -> null
    }

    /** Header title colour: primary for Pip-Boy + Stargate, onPrimaryContainer for the two pills. */
    fun headerTitleColor(header: PcLoginHeader, colors: PcThemeColors): Color = when (header.kind) {
        PcLoginHeaderKind.PIP_BOY, PcLoginHeaderKind.STARGATE_COMMAND -> colors.pri
        PcLoginHeaderKind.LIQUID_GLASS, PcLoginHeaderKind.M3_EXPRESSIVE -> colors.onPriC
    }

    /** Pip-Boy CRT badge colour (Android cs.secondary). */
    fun headerBadgeColor(colors: PcThemeColors): Color = colors.sec

    /** Pip-Boy divider colour (Android primary @ 0.72). */
    fun headerDividerColor(colors: PcThemeColors): Color =
        PcNavChromeGeometry.withAlpha(colors.pri, PIP_BOY_DIVIDER_ALPHA)

    /**
     * Stargate chevron colour (Android: primary at idx 0/3/6,
     * secondary @ 0.55 everywhere else). The 7th chevron (idx 6)
     * is primary — it never locks (the shell chevron lock in
     * PcDesignPackShells is a different, tab-scoped rule; G353-1).
     */
    fun loginChevronColor(index: Int, colors: PcThemeColors): Color =
        if (index == 0 || index == 3 || index == 6) colors.pri
        else PcNavChromeGeometry.withAlpha(colors.sec, STARGATE_CHEVRON_SECONDARY_ALPHA)

    /** Pill background: Liquid Glass primaryContainer @ 0.52, M3 primaryContainer, null otherwise. */
    fun pillBackgroundColor(header: PcLoginHeader, colors: PcThemeColors): Color? = when (header.kind) {
        PcLoginHeaderKind.LIQUID_GLASS ->
            PcNavChromeGeometry.withAlpha(colors.priC, LIQUID_GLASS_PILL_BACKGROUND_ALPHA)
        PcLoginHeaderKind.M3_EXPRESSIVE -> colors.priC
        else -> null
    }

    /** Pill border: Liquid Glass 1dp onSurface @ 0.18; M3 has none (Android sets no border). */
    fun pillBorder(header: PcLoginHeader, colors: PcThemeColors): PcChromeBorder? = when (header.kind) {
        PcLoginHeaderKind.LIQUID_GLASS -> PcChromeBorder(
            1f,
            PcNavChromeGeometry.withAlpha(colors.ink, LIQUID_GLASS_PILL_BORDER_ALPHA),
            "onSurface@0.18",
        )
        else -> null
    }

    /**
     * The pack's form container, or null for the 6 legacy chromes
     * (their form stays bare — Android's TOP_PIVOT / LEFT_RAIL /
     * else arms are not part of this piece; the bridge form had no
     * container before, so "bare" is the unchanged state).
     */
    fun containerFor(chrome: PcNavChrome, colors: PcThemeColors): PcLoginContainer? = when (chrome) {
        PcNavChrome.PIP_BOY -> PcLoginContainer(
            cornerRadiusDp = 3,
            border = PcChromeBorder(
                1.5f,
                PcNavChromeGeometry.withAlpha(colors.pri, 0.78f),
                "primary@0.78",
            ),
            background = colors.bg,
            contentColor = colors.ink,
            paddingDp = 20,
        )
        PcNavChrome.STARGATE_COMMAND -> PcLoginContainer(
            cornerRadiusDp = 4,
            border = PcChromeBorder(
                1.5f,
                PcNavChromeGeometry.withAlpha(colors.pri, 0.60f),
                "primary@0.60",
            ),
            // surfaceContainerLow -> surf (G348-2 collapse).
            background = PcNavChromeGeometry.surfaceContainerLow(colors),
            contentColor = colors.ink,
            paddingDp = 20,
        )
        PcNavChrome.LIQUID_GLASS -> PcLoginContainer(
            cornerRadiusDp = 28,
            border = PcChromeBorder(
                1f,
                PcNavChromeGeometry.withAlpha(colors.ink, 0.22f),
                "onSurface@0.22",
            ),
            background = PcNavChromeGeometry.withAlpha(colors.surf, 0.86f),
            contentColor = colors.ink,
            paddingDp = 22,
        )
        PcNavChrome.M3_EXPRESSIVE -> PcLoginContainer(
            cornerRadiusDp = 24,
            border = PcChromeBorder(
                1f,
                PcNavChromeGeometry.withAlpha(colors.outv, 0.75f),
                "outlineVariant@0.75",
            ),
            // surfaceContainerLow -> surf (G348-2 collapse).
            background = PcNavChromeGeometry.surfaceContainerLow(colors),
            contentColor = colors.ink,
            paddingDp = 22,
        )
        else -> null
    }

    /**
     * The CRT overlay mounts iff the pack is PIP_BOY and the host
     * boolean is on — the cycle-353 one-rule reconciliation, the
     * same single rule as [PcDesignPackShells.overlayVisible]
     * (Android LoginScreen.kt:1085–1086:
     * `if (layout.navChrome == PIP_BOY) CrtScanlineOverlay(...)`).
     * The caller passes the persisted AppConfig crtEffectsEnabled.
     */
    fun crtOverlayVisible(chrome: PcNavChrome, crtEnabled: Boolean): Boolean =
        PcDesignPackShells.overlayVisible(chrome, crtEnabled)
}

/**
 * One pack's form container (Android LoginScreen.kt container
 * `when`, :819; the 4 new arms :843–:902). Inner spacing is 12.dp on every arm
 * (Arrangement.spacedBy(12.dp) inside each Surface's Column).
 */
data class PcLoginContainer(
    /** Corner radius in dp (Android RoundedCornerShape). */
    val cornerRadiusDp: Int,
    /** Border: width in dp + the resolved colour. */
    val border: PcChromeBorder,
    /** Container background (Android Surface color). */
    val background: Color,
    /** Content colour (Android contentColor). */
    val contentColor: Color,
    /** Inner padding in dp (Android Modifier.padding). */
    val paddingDp: Int,
    /** Inner spacing in dp (Android Arrangement.spacedBy, always 12). */
    val innerSpacingDp: Int = 12,
)
