package app.linkpoint.pc

import java.awt.Color

/**
 * Logo / crystal accessibility pure functions (mirror cycle 81, PR #7 —
 * Android LinkpointLogo / CrystalLoader / LinkpointCrystal /
 * TeleportCrystalHero in the bridge's parameters). The bridge has NO logo
 * or crystal surface — no animated loader anywhere — so these are the
 * WinUI-consumable vectors: the WinUI shell implements the lockup from
 * them (see the Windows goal's hidden_files/mirror81-winui-logo-spec.md),
 * and --selftest pins them here. Both the WinUI lockup and the desktop
 * bridge's TextScale (AccessibilitySettings, up to TextScale.DOUBLE at
 * 2.0× / 200%) support linear 200% text scaling under WCAG 2.2 SC 1.4.4.
 */

/**
 * The WinUI logo lockup's text sizes from its container width, in sp
 * (PR #7 lockupFontSizesSp): title (w × 0.074) clamped to 14–28 sp,
 * subtitle (w × 0.043) clamped to 11–16 sp. Computed from the container
 * width WITHOUT dividing by the font scale, so 100% → 200% scales
 * linearly (see [scaledTextPx]).
 */
fun lockupFontSizesSp(containerWidthDp: Float): Pair<Float, Float> {
    // Degenerate widths fall back to 256 dp, as in the trunk — a zero or
    // negative container must never collapse the lockup to its floor.
    val effectiveWidthDp = if (containerWidthDp.isFinite() && containerWidthDp > 0f) {
        containerWidthDp
    } else {
        256f
    }
    val title = (effectiveWidthDp * 0.074f).coerceIn(14f, 28f)
    val subtitle = (effectiveWidthDp * 0.043f).coerceIn(11f, 16f)
    return title to subtitle
}

/**
 * Scaled text pixels (PR #7 scaledTextPx): sp × density × font scale.
 * Linear by construction — the old Canvas drawLogoLockup divided by the
 * font scale here, which is what broke 200% scaling; no division by
 * fontScale may ever appear in a lockup size computation.
 */
fun scaledTextPx(sp: Float, density: Float, fontScale: Float): Float = sp * density * fontScale

/** Reduced motion (PR #7): Android's ANIMATOR_DURATION_SCALE == 0f. */
fun isReducedMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0f

/**
 * Whether an animated element may animate (PR #7 shouldAnimate): the
 * element wants motion AND motion is allowed. The crystal loader, the
 * crystal logo and the logo share this gate; under reduced motion the
 * loader renders its converged static frame and the teleport hero snaps
 * instead of tweening.
 */
fun shouldAnimate(animated: Boolean, animatorDurationScale: Float): Boolean =
    animated && !isReducedMotion(animatorDurationScale)

/** The crystal / loader / hero image descriptions (PR #7 defaults). */
const val CRYSTAL_LOADER_DESCRIPTION: String = "Loading"
const val CRYSTAL_LOGO_DESCRIPTION: String = "Linkpoint crystal logo"
const val TELEPORT_HERO_DESCRIPTION: String = "Teleport transition progress"
const val LINKPOINT_LOGO_DESCRIPTION: String = "Linkpoint logo"
const val LINKPOINT_LOGO_FULL_DESCRIPTION: String = "Linkpoint, SecondLife Communicator"

/**
 * The logo's content description (PR #7 resolveContentDescription): null
 * stays null (decorative — no duplicate stop); the default upgrades to
 * the Full-variant name; any other description is kept as-is.
 */
fun resolveContentDescription(description: String?, isFullVariant: Boolean): String? = when {
    description == null -> null
    isFullVariant && description == LINKPOINT_LOGO_DESCRIPTION -> LINKPOINT_LOGO_FULL_DESCRIPTION
    else -> description
}

/**
 * The Full lockup's text colours (PR #7 resolveLockupTextColours): title
 * ink / subtitle ink2, each lifted to WCAG AA ≥ 4.5 against BOTH bg and
 * surf — the same ensureMinContrastAgainstBoth rule the theme resolver
 * applies to ink/ink2 (Theme.kt), so the lockup holds on either surface.
 */
fun resolveLockupTextColours(ink: Color, ink2: Color, bg: Color, surf: Color): Pair<Color, Color> =
    PcColorContrast.ensureMinContrastAgainstBoth(ink, bg, surf, PcColorContrast.WCAG_AA_TEXT) to
        PcColorContrast.ensureMinContrastAgainstBoth(ink2, bg, surf, PcColorContrast.WCAG_AA_TEXT)
