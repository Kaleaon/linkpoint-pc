package app.linkpoint.pc

import java.awt.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Radar screen — the R3 piece of Android a60b1d1c
 * ("feat(viewer): add new UI layout packs and movement preferences",
 * v2.0.0.106; remote Linkpoint-Android head d7557524), mirror
 * cycle 351.
 *
 * SCOPE, pinned from the a60b1d1c diff (parent cea65f1a) and the
 * d7557524 blobs (verified this cycle via local git: blob SHAs
 * recomputed with git rev-parse — PeopleScreens.kt 4f540701
 * (1,182 lines) vs parent 324d91b7 (987 lines); the diff is
 * +208/-13 exactly, 6 hunks, ALL inside RadarScreen — nothing
 * else in the file changes):
 * 1. The scope Surface gains per-chrome shape / surface colour /
 *    border (radarShape: LIQUID_GLASS + M3_EXPRESSIVE take
 *    shapes.medium = the pack's cornerMedium, everything else
 *    shapes.small = cornerSmall; radarSurfaceColor: PIP_BOY +
 *    BOTTOM_TERMINAL take background, LIQUID_GLASS takes
 *    surfaceContainerLow @ 0.78, M3_EXPRESSIVE takes
 *    surfaceContainer, everything else surfaceContainerLow;
 *    radarBorder: PIP_BOY 1.5dp primary @ 0.78, STARGATE_COMMAND
 *    1.5dp primary @ 0.58, LIQUID_GLASS 1dp onSurface @ 0.22,
 *    M3_EXPRESSIVE 1.25dp primary @ 0.45, everything else 1dp
 *    outline) + the "radar_scope_frame" test tag.
 * 2. The black dim behind the canvas deepens for PIP_BOY
 *    (0.54 vs 0.42 everywhere else).
 * 3. The Canvas gains a scope centre + radius (min(w, h) * 0.46),
 *    a per-chrome frame colour + stroke (M3_EXPRESSIVE 2.5px,
 *    everything else 2px) and per-chrome crosshair colours, then
 *    the four NEW design-pack scope reticles (below).
 * 4. The 96m Shout ring + 20m Say ring gain per-chrome alphas /
 *    strokes, LIQUID_GLASS gains a say-ring halo (primary @ 0.16,
 *    6px stroke) and M3_EXPRESSIVE a say-ring tonal disc
 *    (primaryContainer @ 0.18, filled).
 * 5. The 50-degree heading cone gains a per-chrome fill alpha,
 *    and PIP_BOY + STARGATE_COMMAND gain a crisp arc rim
 *    (primary @ 0.82, 1.75px) + a leading vector ray (primary @
 *    0.90, 1.75px) from the self position along the yaw.
 *
 * The four reticles, verbatim from the a60b1d1c Canvas block:
 * - PIP_BOY: phosphor perimeter ring (primary @ crt ? 0.32 :
 *   0.22, 1.4px) + 16 tick marks at 22.5-degree steps (cardinal
 *   ticks 9px long / 2px / primary @ 0.72, the rest 4.5px / 1.2px
 *   / primary @ 0.38) + axis tick marks at 7 steps of w/8 and
 *   h/8 (step 4 skipped — the centre crosshair already passes
 *   there), each +/- 4px, 1.2px, primary @ 0.45.
 * - STARGATE_COMMAND: dial perimeter ring (primary @ 0.36,
 *   1.75px) + 7 chevrons from -90 degrees in 360/7-degree steps
 *   (chevron 0 primary, 3.2px; the rest secondary @ 0.85, 2.2px;
 *   each spans scopeRadius - 8 to scopeRadius + 4) + 4 angular
 *   corner brackets (14px legs, primary @ 0.85, 2.5px).
 * - LIQUID_GLASS: luminous halo ring (primary @ 0.14, 5px) +
 *   rim ring (onSurface @ 0.24, 1.2px).
 * - M3_EXPRESSIVE: tonal filled disc (primaryContainer @ 0.14)
 *   + rim ring (primary @ 0.34, 2px).
 * Every other chrome draws no reticle (the Android `else -> Unit`).
 *
 * DEPENDS ON R1 (cycle 349) + R2 (cycle 350): the pack corner
 * tables ([PcLayoutPack.cornerSmall]/cornerMedium) and the
 * [PcNavChrome] values; the CRT local (see below).
 *
 * WINDOWS TRANSLATION (never a copy of the Compose code):
 * - The scope becomes data: [PcRadarScopeOp] elements (circle /
 *   line, resolved java.awt.Color + px) in canvas px at a given
 *   size, plus resolved style records for the frame, the rings
 *   and the cone. The WinUI 3 shell draws them; the bridge's
 *   Minimap paints the same elements with Graphics2D when the
 *   radar scope lands there (follow-up, G348-3 family — gap
 *   G351-2). Geometry is evaluated at the requested size, so
 *   the checks pin exact coordinates at 400x300 (and the
 *   256-wide radius identities).
 * - Colour-role mapping (Android Material ColorScheme ->
 *   PcThemeColors): background -> bg, surface -> surf,
 *   surfaceContainer -> surf, surfaceContainerLow -> surf
 *   (G348-2 — the bridge has no low-container token),
 *   primary -> pri, secondary -> sec, tertiary -> sec2 (the
 *   same tertiary substitution PcPresetGroupStyle.accent uses —
 *   the bridge has no tertiary token), primaryContainer -> priC,
 *   onSurface -> ink, outline -> outv, outlineVariant -> outv
 *   (gap G351-4 — the frame/crosshair `else` branches read
 *   Android `outline`, not outlineVariant; both collapse to
 *   outv here), Color.Black -> Color.BLACK.
 * - Android `NavChrome` has 12 values; [PcNavChrome] has 10 —
 *   ORBITAL_HUD and COMPACT_DOCK are still unported (gap
 *   G348-1 carried into this file: their reticle branches are
 *   the Android `else -> Unit` fall-through, i.e. no reticle;
 *   each function gains the two branches when the packs land).
 * - The CRT scanline OVERLAY rendering itself is NOT modelled
 *   here — only the CRT-dependent alphas (crosshair, PIP_BOY
 *   ring, cone fill), which take [crtEnabled] as a parameter.
 *   The overlay composable rides with R5 (DesignPackShells +
 *   CRT riders, cycle 349 decision D348-18).
 * - The CRT toggle STATE (Android: host.crtEffectsEnabled /
 *   setCrtEffectsEnabled) has no Windows home yet: no AppConfig
 *   key, no PcTheme field (gap G350-4). This file takes
 *   crtEnabled as a parameter and pins [CRT_LOCAL_DEFAULT] =
 *   true — the local the Android code defaults to — so the
 *   model can land now and be fully wired in R5.
 * - FORWARD/BACK: untouched by this cycle — the diff touches
 *   only RadarScreen visuals; the tap-to-teleport / autopilot
 *   pointer block and the bodyYawRadians read (cone direction
 *   only) are unchanged context, and no key path, no dispatch
 *   path and no input state exists in this leg. W/S + arrows
 *   still move only the orbit camera; avatar forward/back stays
 *   joystick-only. The keyboard->avatar mount is still the open
 *   product decision from cycle 346, NOT made here.
 * - STALE-STICK: this leg adds NO style-change call site — a
 *   pure model with no movement state, so it cannot go stale
 *   itself. Gap G350-5 stands unchanged: no bridge call site
 *   invokes PcMovementPad.resetState() on any appearance apply
 *   today (verified by grep this cycle; Main.kt's
 *   appearance-apply path calls PcTheme.apply with no reset).
 *   When the shell applies a radar-scope style change it must
 *   reset the pad to NEUTRAL first, per the cycle-346 rule.
 *
 * This file is the pure half only (no Swing, no AppConfig, no
 * other bridge file) so it compiles standalone. Shell code is
 * UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */

/** One draw operation on the radar scope canvas (Android drawCircle / drawLine). */
sealed interface PcRadarScopeOp {
    /** The resolved colour (alpha already applied). */
    val color: Color
}

/** A stroked circle, or a filled disc when [strokeWidthPx] is null (Android drawCircle without a Stroke style). */
data class PcRadarScopeCircle(
    val centerX: Float,
    val centerY: Float,
    val radiusPx: Float,
    override val color: Color,
    val strokeWidthPx: Float?,
) : PcRadarScopeOp

/** A stroked line (Android drawLine). */
data class PcRadarScopeLine(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    override val color: Color,
    val strokeWidthPx: Float,
) : PcRadarScopeOp

/** The resolved scope frame (Android RadarScreen's Surface: shape / colour / border + dim + test tag). */
data class PcRadarScopeFrame(
    /** Corner radius in px (Android shapes.medium/small = the pack's cornerMedium/cornerSmall). */
    val cornerRadiusPx: Int,
    /** The Surface colour (alpha already applied). */
    val surfaceColor: Color,
    /** The Surface border. */
    val border: PcChromeBorder,
    /** The black dim alpha behind the canvas (PIP_BOY 0.54, everything else 0.42). */
    val dimAlpha: Float,
    /** The Android test tag, carried for the WinUI 3 shell's automation id. */
    val testTag: String,
)

/** The resolved style of one chat-range ring (Android drawCircle with a Stroke + optional dash). */
data class PcRadarRingStyle(
    /** The ring colour (alpha already applied). */
    val color: Color,
    /** Stroke width in px. */
    val strokeWidthPx: Float,
    /** Dash "on" length in px, or null when the ring is solid. */
    val dashOnPx: Float?,
    /** Dash "off" length in px, or null when the ring is solid. */
    val dashOffPx: Float?,
)

/**
 * The RadarScreen contract, mirroring Android PeopleScreens.kt
 * at d7557524. Every function is a pure `when` over
 * [PcNavChrome]; the 4 new packs are the branches a60b1d1c added.
 */
object PcRadarScreen {
    /** Android RadarAccessibility.SAY_RANGE_METERS (verbatim). */
    const val SAY_RANGE_METERS = 20f

    /** Android RadarAccessibility.SHOUT_RANGE_METERS (verbatim — the 96m Lumiya-parity ring). */
    const val SHOUT_RANGE_METERS = 96f

    /** Android RadarAccessibility.REGION_SIZE_METERS (verbatim). */
    const val REGION_SIZE_METERS = 256f

    /** The heading cone's sweep (Android: 50-degree FOV wedge, +/- 25 degrees around the yaw). */
    const val CONE_SWEEP_DEGREES = 50f

    /** Half of [CONE_SWEEP_DEGREES] (Android: yawDeg - 25f). */
    const val CONE_HALF_ANGLE_DEGREES = 25f

    /** The cone radius floor (Android: (sayRadius * 1.45f).coerceAtLeast(24f)). */
    const val CONE_RADIUS_MIN_PX = 24f

    /** The scope radius fraction of the smaller canvas side (Android: min(w, h) * 0.46f). */
    const val SCOPE_RADIUS_FRACTION = 0.46f

    /**
     * The CRT local default: Android's LocalCrtEffectsEnabled
     * defaults to true, and R3 lands with the local defaulted
     * (brief) — the CRT toggle has no AppConfig key yet (gap
     * G350-4), so this constant is the single place holding the
     * default until R5 wires it.
     */
    const val CRT_LOCAL_DEFAULT = true

    /** The scope Surface test tag (Android testTag("radar_scope_frame")). */
    const val SCOPE_FRAME_TEST_TAG = "radar_scope_frame"

    /** Alpha helper: Android `Color.copy(alpha = …)`. */
    fun withAlpha(color: Color, alpha: Float): Color =
        Color(color.red, color.green, color.blue, (alpha * 255f).roundToInt().coerceIn(0, 255))

    // ---- Scope frame (Surface) ----

    /**
     * Android RadarScreen's scope Surface: shape (LIQUID_GLASS +
     * M3_EXPRESSIVE take shapes.medium = cornerMedium, everything
     * else shapes.small = cornerSmall), surface colour, border,
     * dim alpha, test tag.
     */
    fun scopeFrame(
        navChrome: PcNavChrome,
        pack: PcLayoutPack,
        colors: PcThemeColors,
    ): PcRadarScopeFrame {
        val cornerRadiusPx = when (navChrome) {
            PcNavChrome.LIQUID_GLASS, PcNavChrome.M3_EXPRESSIVE -> pack.cornerMedium
            else -> pack.cornerSmall
        }
        val surfaceColor = when (navChrome) {
            PcNavChrome.PIP_BOY, PcNavChrome.BOTTOM_TERMINAL -> colors.bg
            PcNavChrome.LIQUID_GLASS -> withAlpha(PcNavChromeGeometry.surfaceContainerLow(colors), 0.78f)
            PcNavChrome.M3_EXPRESSIVE -> colors.surf
            else -> PcNavChromeGeometry.surfaceContainerLow(colors)
        }
        val border = when (navChrome) {
            PcNavChrome.PIP_BOY ->
                PcChromeBorder(1.5f, withAlpha(colors.pri, 0.78f), "primary@0.78")
            PcNavChrome.STARGATE_COMMAND ->
                PcChromeBorder(1.5f, withAlpha(colors.pri, 0.58f), "primary@0.58")
            PcNavChrome.LIQUID_GLASS ->
                PcChromeBorder(1f, withAlpha(colors.ink, 0.22f), "onSurface@0.22")
            PcNavChrome.M3_EXPRESSIVE ->
                PcChromeBorder(1.25f, withAlpha(colors.pri, 0.45f), "primary@0.45")
            else ->
                PcChromeBorder(1f, colors.outv, "outlineVariant")
        }
        val dimAlpha = if (navChrome == PcNavChrome.PIP_BOY) 0.54f else 0.42f
        return PcRadarScopeFrame(cornerRadiusPx, surfaceColor, border, dimAlpha, SCOPE_FRAME_TEST_TAG)
    }

    // ---- Scope geometry (Canvas) ----

    /** The scope centre (Android: Offset(size.width / 2f, size.height / 2f)). */
    fun scopeCenter(widthPx: Float, heightPx: Float): Pair<Float, Float> =
        (widthPx / 2f) to (heightPx / 2f)

    /** The scope radius (Android: min(size.width, size.height) * 0.46f). */
    fun scopeRadiusPx(widthPx: Float, heightPx: Float): Float =
        min(widthPx, heightPx) * SCOPE_RADIUS_FRACTION

    /** The canvas frame colour (Android drawRect frameColor). */
    fun frameColor(navChrome: PcNavChrome, colors: PcThemeColors): Color = when (navChrome) {
        PcNavChrome.PIP_BOY -> withAlpha(colors.pri, 0.72f)
        PcNavChrome.STARGATE_COMMAND -> withAlpha(colors.pri, 0.52f)
        PcNavChrome.LIQUID_GLASS -> withAlpha(colors.ink, 0.24f)
        PcNavChrome.M3_EXPRESSIVE -> withAlpha(colors.pri, 0.42f)
        else -> colors.outv
    }

    /** The canvas frame stroke width in px (Android: 2.5f for M3_EXPRESSIVE, 2f otherwise). */
    fun frameStrokeWidthPx(navChrome: PcNavChrome): Float =
        if (navChrome == PcNavChrome.M3_EXPRESSIVE) 2.5f else 2f

    /** The quadrant crosshair colour (Android drawLine crosshairColor; the 128m crosshairs). */
    fun crosshairColor(navChrome: PcNavChrome, colors: PcThemeColors, crtEnabled: Boolean): Color =
        when (navChrome) {
            PcNavChrome.PIP_BOY -> withAlpha(colors.pri, if (crtEnabled) 0.42f else 0.30f)
            PcNavChrome.STARGATE_COMMAND -> withAlpha(colors.pri, 0.34f)
            PcNavChrome.LIQUID_GLASS -> withAlpha(colors.ink, 0.20f)
            else -> withAlpha(colors.outv, 0.35f)
        }

    // ---- Scope reticles (per-pack draw block) ----

    /**
     * The design-pack scope reticle ops for a canvas of
     * [widthPx] x [heightPx], in draw order. PIP_BOY: ring + 16
     * ticks + 12 axis ticks (29 ops). STARGATE_COMMAND: ring + 7
     * chevrons + 8 bracket lines (16 ops). LIQUID_GLASS: halo +
     * rim (2 ops). M3_EXPRESSIVE: tonal disc + rim (2 ops).
     * Every other chrome: no ops (Android `else -> Unit`).
     */
    fun scopeReticleOps(
        navChrome: PcNavChrome,
        widthPx: Float,
        heightPx: Float,
        colors: PcThemeColors,
        crtEnabled: Boolean,
    ): List<PcRadarScopeOp> = when (navChrome) {
        PcNavChrome.PIP_BOY -> pipBoyReticleOps(widthPx, heightPx, colors, crtEnabled)
        PcNavChrome.STARGATE_COMMAND -> stargateReticleOps(widthPx, heightPx, colors)
        PcNavChrome.LIQUID_GLASS -> liquidReticleOps(widthPx, heightPx, colors)
        PcNavChrome.M3_EXPRESSIVE -> m3ReticleOps(widthPx, heightPx, colors)
        else -> emptyList()
    }

    /** PIP_BOY: phosphor ring + 16 ticks + 12 axis ticks (step 4 skipped). */
    fun pipBoyReticleOps(
        widthPx: Float,
        heightPx: Float,
        colors: PcThemeColors,
        crtEnabled: Boolean,
    ): List<PcRadarScopeOp> {
        val (cx, cy) = scopeCenter(widthPx, heightPx)
        val r = scopeRadiusPx(widthPx, heightPx)
        val ops = mutableListOf<PcRadarScopeOp>()
        ops += PcRadarScopeCircle(
            cx, cy, r,
            withAlpha(colors.pri, if (crtEnabled) 0.32f else 0.22f),
            strokeWidthPx = 1.4f,
        )
        for (i in 0 until 16) {
            val angleRad = (i * 22.5) * PI / 180.0
            val tickLen = if (i % 4 == 0) 9f else 4.5f
            val innerR = r - tickLen
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            ops += PcRadarScopeLine(
                cx + cosA * innerR, cy + sinA * innerR,
                cx + cosA * r, cy + sinA * r,
                withAlpha(colors.pri, if (i % 4 == 0) 0.72f else 0.38f),
                strokeWidthPx = if (i % 4 == 0) 2f else 1.2f,
            )
        }
        for (step in 1..7) {
            if (step == 4) continue
            val tx = widthPx * (step / 8f)
            val ty = heightPx * (step / 8f)
            val tickColor = withAlpha(colors.pri, 0.45f)
            ops += PcRadarScopeLine(tx, cy - 4f, tx, cy + 4f, tickColor, strokeWidthPx = 1.2f)
            ops += PcRadarScopeLine(cx - 4f, ty, cx + 4f, ty, tickColor, strokeWidthPx = 1.2f)
        }
        return ops
    }

    /** STARGATE_COMMAND: dial ring + 7 chevrons + 4 corner brackets (8 lines). */
    fun stargateReticleOps(
        widthPx: Float,
        heightPx: Float,
        colors: PcThemeColors,
    ): List<PcRadarScopeOp> {
        val (cx, cy) = scopeCenter(widthPx, heightPx)
        val r = scopeRadiusPx(widthPx, heightPx)
        val ops = mutableListOf<PcRadarScopeOp>()
        ops += PcRadarScopeCircle(cx, cy, r, withAlpha(colors.pri, 0.36f), strokeWidthPx = 1.75f)
        for (i in 0 until 7) {
            val angleRad = (-90.0 + i * (360.0 / 7.0)) * PI / 180.0
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            val outer = r + 4f
            val inner = r - 8f
            ops += PcRadarScopeLine(
                cx + cosA * inner, cy + sinA * inner,
                cx + cosA * outer, cy + sinA * outer,
                if (i == 0) colors.pri else withAlpha(colors.sec, 0.85f),
                strokeWidthPx = if (i == 0) 3.2f else 2.2f,
            )
        }
        val b = 14f
        val corners = listOf(
            Triple(0f, 0f, Pair(b to 0f, 0f to b)),
            Triple(widthPx, 0f, Pair(widthPx - b to 0f, widthPx to b)),
            Triple(0f, heightPx, Pair(b to heightPx, 0f to heightPx - b)),
            Triple(widthPx, heightPx, Pair(widthPx - b to heightPx, widthPx to heightPx - b)),
        )
        val bracketColor = withAlpha(colors.pri, 0.85f)
        for ((cornerX, cornerY, legs) in corners) {
            ops += PcRadarScopeLine(cornerX, cornerY, legs.first.first, legs.first.second, bracketColor, 2.5f)
            ops += PcRadarScopeLine(cornerX, cornerY, legs.second.first, legs.second.second, bracketColor, 2.5f)
        }
        return ops
    }

    /** LIQUID_GLASS: luminous halo ring + rim ring. */
    fun liquidReticleOps(
        widthPx: Float,
        heightPx: Float,
        colors: PcThemeColors,
    ): List<PcRadarScopeOp> {
        val (cx, cy) = scopeCenter(widthPx, heightPx)
        val r = scopeRadiusPx(widthPx, heightPx)
        return listOf(
            PcRadarScopeCircle(cx, cy, r, withAlpha(colors.pri, 0.14f), strokeWidthPx = 5f),
            PcRadarScopeCircle(cx, cy, r, withAlpha(colors.ink, 0.24f), strokeWidthPx = 1.2f),
        )
    }

    /** M3_EXPRESSIVE: tonal filled disc + rim ring. */
    fun m3ReticleOps(
        widthPx: Float,
        heightPx: Float,
        colors: PcThemeColors,
    ): List<PcRadarScopeOp> {
        val (cx, cy) = scopeCenter(widthPx, heightPx)
        val r = scopeRadiusPx(widthPx, heightPx)
        return listOf(
            PcRadarScopeCircle(cx, cy, r, withAlpha(colors.priC, 0.14f), strokeWidthPx = null),
            PcRadarScopeCircle(cx, cy, r, withAlpha(colors.pri, 0.34f), strokeWidthPx = 2f),
        )
    }

    // ---- Chat-range rings (Shout 96m / Say 20m) ----

    /** The Say ring radius in canvas px (Android: SAY / REGION * size.width). */
    fun sayRadiusPx(canvasWidthPx: Float): Float =
        (SAY_RANGE_METERS / REGION_SIZE_METERS) * canvasWidthPx

    /** The Shout ring radius in canvas px (Android: SHOUT / REGION * size.width). */
    fun shoutRadiusPx(canvasWidthPx: Float): Float =
        (SHOUT_RANGE_METERS / REGION_SIZE_METERS) * canvasWidthPx

    /**
     * The Shout ring style: tertiary (bridge sec2) @ PIP_BOY 0.52
     * else 0.42, stroke M3_EXPRESSIVE 2px else 1.5px, dashed 8/6
     * (Android PathEffect.dashPathEffect(floatArrayOf(8f, 6f))).
     */
    fun shoutRingStyle(navChrome: PcNavChrome, colors: PcThemeColors): PcRadarRingStyle {
        val alpha = if (navChrome == PcNavChrome.PIP_BOY) 0.52f else 0.42f
        val stroke = if (navChrome == PcNavChrome.M3_EXPRESSIVE) 2f else 1.5f
        return PcRadarRingStyle(withAlpha(colors.sec2, alpha), stroke, dashOnPx = 8f, dashOffPx = 6f)
    }

    /**
     * The Say ring style: primary @ PIP_BOY 0.85 else 0.65, stroke
     * M3_EXPRESSIVE 2.4px else 1.75px, solid.
     */
    fun sayRingStyle(navChrome: PcNavChrome, colors: PcThemeColors): PcRadarRingStyle {
        val alpha = if (navChrome == PcNavChrome.PIP_BOY) 0.85f else 0.65f
        val stroke = if (navChrome == PcNavChrome.M3_EXPRESSIVE) 2.4f else 1.75f
        return PcRadarRingStyle(withAlpha(colors.pri, alpha), stroke, dashOnPx = null, dashOffPx = null)
    }

    /**
     * The extra Say-ring op for this chrome, centred on the self
     * position at [sayRadiusPx]: LIQUID_GLASS draws a halo
     * (primary @ 0.16, 6px stroke); M3_EXPRESSIVE draws a tonal
     * filled disc (primaryContainer @ 0.18); every other chrome
     * draws nothing extra.
     */
    fun sayRingExtraOps(
        navChrome: PcNavChrome,
        centerX: Float,
        centerY: Float,
        sayRadiusPx: Float,
        colors: PcThemeColors,
    ): List<PcRadarScopeOp> = when (navChrome) {
        PcNavChrome.LIQUID_GLASS -> listOf(
            PcRadarScopeCircle(centerX, centerY, sayRadiusPx, withAlpha(colors.pri, 0.16f), strokeWidthPx = 6f),
        )
        PcNavChrome.M3_EXPRESSIVE -> listOf(
            PcRadarScopeCircle(centerX, centerY, sayRadiusPx, withAlpha(colors.priC, 0.18f), strokeWidthPx = null),
        )
        else -> emptyList()
    }

    // ---- Heading cone (50-degree FOV wedge) ----

    /** The cone radius in canvas px (Android: (sayRadius * 1.45f).coerceAtLeast(24f)). */
    fun coneRadiusPx(sayRadiusPx: Float): Float =
        max(sayRadiusPx * 1.45f, CONE_RADIUS_MIN_PX)

    /**
     * The yaw in degrees (Android: -Math.toDegrees(bodyYawRadians)).
     * The cone sweeps [CONE_HALF_ANGLE_DEGREES] either side of it.
     */
    fun yawDegrees(bodyYawRadians: Double): Float =
        -Math.toDegrees(bodyYawRadians).toFloat()

    /** The cone fill alpha (Android coneAlpha). */
    fun coneAlpha(navChrome: PcNavChrome, crtEnabled: Boolean): Float = when (navChrome) {
        PcNavChrome.PIP_BOY -> if (crtEnabled) 0.34f else 0.26f
        PcNavChrome.STARGATE_COMMAND -> 0.30f
        PcNavChrome.LIQUID_GLASS -> 0.22f
        PcNavChrome.M3_EXPRESSIVE -> 0.32f
        else -> 0.26f
    }

    /**
     * Whether this chrome draws the crisp arc rim + leading vector
     * ray (Android: PIP_BOY || STARGATE_COMMAND only). Rim:
     * primary @ 0.82, 1.75px, useCenter = false. Ray: primary @
     * 0.90, 1.75px, from the self position along the yaw.
     */
    fun coneRimAndRay(navChrome: PcNavChrome): Boolean =
        navChrome == PcNavChrome.PIP_BOY || navChrome == PcNavChrome.STARGATE_COMMAND

    /** The rim colour (primary @ 0.82) for [coneRimAndRay] chromes. */
    fun coneRimColor(colors: PcThemeColors): Color = withAlpha(colors.pri, 0.82f)

    /** The ray colour (primary @ 0.90) for [coneRimAndRay] chromes. */
    fun coneRayColor(colors: PcThemeColors): Color = withAlpha(colors.pri, 0.90f)

    /** The ray stroke width in px (Android: 1.75f, same as the rim). */
    const val CONE_RIM_STROKE_PX = 1.75f

    /**
     * The leading vector ray's end point: self centre +
     * (cos(yaw), sin(yaw)) * coneRadius (Android drawLine from
     * center to center + cos(yawRad) * coneRadius).
     */
    fun coneRayEnd(
        centerX: Float,
        centerY: Float,
        coneRadiusPx: Float,
        yawDeg: Float,
    ): Pair<Float, Float> {
        val yawRad = yawDeg * PI / 180.0
        return (centerX + cos(yawRad).toFloat() * coneRadiusPx) to
            (centerY + sin(yawRad).toFloat() * coneRadiusPx)
    }
}
