package app.linkpoint.pc

import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Killer Frost water prims, analytic four-wave fallback (mirror cycle
 * 97, Android 20ed5243 — the trunk `water.mat` :220–254 analytic path,
 * the D96-3 follow-up).
 *
 * The pure-Kotlin mirror of the bridge lit program's analytic branch
 * (SceneRenderer LIT_FRAGMENT), which is the trunk analytic fallback
 * verbatim in bridge spelling: four waves from the web renderer's
 * WATER_WAVES tables (sky.ts — the same constants
 * EnvironmentRenderer sets on the region water), a ground-footprint
 * fade per wave so sub-pixel ripples never alias into speckle, the
 * slope scaled by the same (1+T) factor as the normal-map path
 * ([PcWaterTurbulence.turbulenceFactor] — never duplicated here), and
 * the analytic fresnel.
 *
 * GLSL cannot run in SelfTest (no GL context), so the C97 vectors pin
 * this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterAnalyticFallback]).
 *
 * The branch runs only when the normal map has NOT landed yet (the
 * `uUseWaterAnalytic` gate, D97-2): the lit program is shared by all
 * prim faces, and the trunk's material is water-only, so the bridge
 * needs the explicit gate or every non-water face would take the
 * four-wave normal. T = 0 leaves the slope untouched — the (1+T)
 * identity is about the turbulence factor, not the fallback itself:
 * before this cycle the no-map fallback was the flat face normal;
 * now it is this four-wave slope (that change IS the cycle).
 *
 * The wake slope is deliberately NOT scaled: in the trunk the wake
 * perturbs the normal AFTER both branches with no T factor, and the
 * bridge keeps that order (D97-5). The analytic fresnel has no GLSL
 * consumer yet — no reflection cubemap on the bridge (C93-1 open,
 * same class as D96-8) — so it lives here with vectors and lands in
 * the shader with the cubemap. The dynamic-waves key Y freezes the
 * analytic phase too (mirror cycle 105): [PcWaterDynamicWaves] gates
 * `uTime` by `uDynamicWaves` before it reaches the phase term, so
 * Y = 0 holds the four-wave slope at its t = 0 shape.
 */
object PcWaterAnalytic {

    /** Wave frequencies, rad/m (trunk `uFrequency`, WATER_WAVES). */
    val FREQUENCY = floatArrayOf(17.951958f, 12.566371f, 8.975979f, 15.707963f)

    /** Wave phase speeds, rad/s (trunk `uPhase`, WATER_WAVES). */
    val PHASE = floatArrayOf(1.73f, 0.64f, 1.27f, 0.9f)

    /** Wave amplitudes (trunk `uAmplitude`, WATER_WAVES). */
    val AMPLITUDE = floatArrayOf(0.5f, 0.5f, 0.3f, 0.4f)

    /** Wave 0/1 directions packed (trunk `uDirection01`, WATER_WAVES). */
    val DIRECTION01 = floatArrayOf(1f, 0.3f, 0.4f, 0.75f)

    /** Wave 2/3 directions packed (trunk `uDirection23`, WATER_WAVES). */
    val DIRECTION23 = floatArrayOf(-0.5f, 0.7f, 0.63f, -0.3f)

    /** Slope-to-normal scale (trunk `uNormalScale`, WATER_NORMAL_SCALE). */
    const val NORMAL_SCALE = 0.06f

    /** The trunk's pi literal in the footprint-fade divisor (:236). */
    const val PI_4WAVE = 3.14159f

    /** Viewport height the web renderer falls back to (`|| 720`). */
    const val DEFAULT_VIEWPORT_HEIGHT = 720

    /**
     * The (x, y) travel direction of wave [index] 0..3, unpacked the
     * trunk's way: 0/1 from [DIRECTION01] (.xy/.zw), 2/3 from
     * [DIRECTION23] (.xy/.zw).
     */
    fun direction(index: Int): FloatArray = when (index) {
        0 -> floatArrayOf(DIRECTION01[0], DIRECTION01[1])
        1 -> floatArrayOf(DIRECTION01[2], DIRECTION01[3])
        2 -> floatArrayOf(DIRECTION23[0], DIRECTION23[1])
        else -> floatArrayOf(DIRECTION23[2], DIRECTION23[3])
    }

    /**
     * The angle subtended by one screen pixel, in radians — the trunk
     * `uPixelAngle`, from the web renderer (`scene-3d.ts` pixelAngle(),
     * verified against the local react-linkpoint tree):
     * `2 * tan(fov / 2) / canvasHeight`. [fovRadians] is the bridge's
     * vertical field of view (SceneRenderer.fovRadians, 1.05); a
     * viewport height <= 0 falls back to 720, the web default.
     * The trunk receives this per frame from its EnvironmentRenderer
     * (not among this cycle's trunk sources — cross-check owed, D97-4).
     */
    fun pixelAngle(fovRadians: Float, viewportHeight: Int): Float {
        val height = if (viewportHeight > 0) viewportHeight else DEFAULT_VIEWPORT_HEIGHT
        return (2f * tan(fovRadians * 0.5f) / height.toFloat())
    }

    /**
     * One wave's footprint-fade weight: a wave whose wavelength is
     * shorter than two footprints would alias into speckle, so it
     * fades out once it drops below that limit (trunk :236).
     */
    fun footprintWeight(footprint: Float, frequency: Float): Float =
        (1.0f - footprint * frequency / PI_4WAVE).coerceIn(0f, 1f)

    /**
     * The analytic four-wave slope for the fragment at world
     * ([worldX], [worldY]), [distanceToCamera] metres from the eye,
     * with the eye→fragment direction's z in [viewDirZ] (surface→camera,
     * clamped to 0.1 at grazing angles exactly as the trunk), at
     * S-scaled shader time [uTime], with turbulence [turbulence]
     * (null = key absent = 0). The (1+T) scale comes from
     * [PcWaterTurbulence.turbulenceFactor] and is applied AFTER the
     * four-wave loop, before the normal — the trunk's `:246` line.
     */
    fun analyticSlope(
        worldX: Float,
        worldY: Float,
        distanceToCamera: Float,
        pixelAngle: Float,
        viewDirZ: Float,
        uTime: Float,
        turbulence: Float?,
    ): FloatArray {
        val footprint = distanceToCamera * pixelAngle / maxOf(viewDirZ, 0.1f)
        var slopeX = 0f
        var slopeY = 0f
        for (i in 0..3) {
            val weight = footprintWeight(footprint, FREQUENCY[i])
            val dir = direction(i)
            val arg = (dir[0] * worldX + dir[1] * worldY) * FREQUENCY[i] + uTime * PHASE[i]
            val c = cos(arg)
            slopeX += dir[0] * AMPLITUDE[i] * FREQUENCY[i] * c * weight
            slopeY += dir[1] * AMPLITUDE[i] * FREQUENCY[i] * c * weight
        }
        val factor = PcWaterTurbulence.turbulenceFactor(turbulence)
        return floatArrayOf(slopeX * factor, slopeY * factor)
    }

    /**
     * The surface normal from an analytic [slope]:
     * `normalize(vec3(-slope * uNormalScale, 1.0))` (trunk :247).
     */
    fun analyticNormal(slope: FloatArray): FloatArray {
        val nx = -slope[0] * NORMAL_SCALE
        val ny = -slope[1] * NORMAL_SCALE
        val len = sqrt(nx * nx + ny * ny + 1f)
        return floatArrayOf(nx / len, ny / len, 1f / len)
    }

    /**
     * The analytic fallback normal for one fragment, slope + normal
     * in one call (the trunk :234–247 path end to end).
     */
    fun analyticNormal(
        worldX: Float,
        worldY: Float,
        distanceToCamera: Float,
        pixelAngle: Float,
        viewDirZ: Float,
        uTime: Float,
        turbulence: Float?,
    ): FloatArray = analyticNormal(
        analyticSlope(worldX, worldY, distanceToCamera, pixelAngle, viewDirZ, uTime, turbulence),
    )

    /**
     * The analytic fresnel (trunk :250–253): more reflective at
     * grazing angles. [normal] is the analytic normal, [viewDir] the
     * normalised surface→camera direction, [fresnelOffset]/
     * [fresnelScale] the prim's resolved water settings
     * (`ResolvedWaterParams.fresnelOffset/fresnelScale`). Returns the
     * reflection mix weight (0..1); `radianceScale` is 1.0 in the
     * analytic branch by construction (trunk :253).
     */
    fun analyticFresnel(
        normal: FloatArray,
        viewDir: FloatArray,
        fresnelOffset: Float,
        fresnelScale: Float,
    ): Float {
        val cosV = maxOf(
            normal[0] * viewDir[0] + normal[1] * viewDir[1] + normal[2] * viewDir[2],
            0f,
        )
        val f1 = (fresnelOffset - fresnelScale * cosV).coerceIn(0f, 1f)
        return (f1 * f1 * 4f).coerceIn(0f, 1f)
    }
}
