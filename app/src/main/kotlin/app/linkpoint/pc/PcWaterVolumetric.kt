package app.linkpoint.pc

import kotlin.math.max
import kotlin.math.pow

/**
 * Killer Frost water prims, volumetric lighting (mirror cycle 111,
 * Android 09a2beda — the V key, spec §3, 0/1, default 0).
 *
 * The pure-Kotlin mirror of the bridge lit program's volumetric term
 * (`SceneRenderer` LIT_FRAGMENT `waterFog()`), which is the trunk
 * `underwater.mat` fog modulation verbatim (D111-1): the fog term is
 * brightened where the eye-to-fragment ray aligns with the sun
 * direction, `volumetric = max(dot(view, lightDir), 0)^2`, so looking
 * straight at the sun doubles the fog contribution at V = 1 and
 * looking away leaves it untouched; V = 0 is today's fog exactly.
 *
 * GLSL cannot run in SelfTest (no GL context), so the V111 vectors
 * pin this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterVolumetric]).
 *
 * Only the fog term is modulated: the refracted surface tint
 * (`color * fogD`) is not, and the distance haze after the fog is
 * not. The term is gated on uVolumetric: the region water never sets
 * the uniform (it resets to 0) and the walls reset it too, so the
 * normalize only ever runs when the prim renderer has set a real sun
 * direction beside uVolumetric = 1 — and the bridge needs no new
 * light-direction uniform for it (D111-2): the lit program already
 * carries `uSunDir`, uploaded every lit draw by `setLitLighting`
 * (the one funnel: drawObjects, drawWater, drawHudOverlay;
 * drawWaterPrims calls it at its top), where the trunk's
 * underwater.mat had no sun uniform and needed a new `uLightDir`.
 *
 * The volumetric rides in `WaterPrimRender.ResolvedWaterParams.
 * volumetricLighting` (parsed from the description's `V` key since
 * cycle 85, 0/1) and is uploaded per prim per sync from the
 * footprint loop in [SceneRenderer.drawWaterPrims] (D111-3). The
 * surface itself does not consume V: the footprint loop sets
 * uUseWaterFog = 0, so the only `waterFog()` call during a footprint
 * draw is the underwater-variant one (eye inside this prim's water),
 * exactly the trunk's underwater.mat consumption. Region water never
 * sets it and stays at 0 (D111-4); the underwater branch replaces
 * the modulated colour wholesale and the walls reset the uniform
 * (D111-5), so neither consumes V.
 */
object PcWaterVolumetric {

    /**
     * The shaft term for a fragment whose eye-to-fragment ray is
     * [view] and whose sun direction is [lightDir] (both need not be
     * unit — the sun direction is normalised here): 1 looking straight
     * at the sun, 0 at 90° and beyond, squared for a soft falloff. A
     * zero sun direction (never uploaded — see the header) yields 0
     * rather than a NaN, so the pure function is safe on raw floats.
     */
    fun volumetric(view: FloatArray, lightDir: FloatArray): Float {
        val ll = lightDir[0] * lightDir[0] + lightDir[1] * lightDir[1] + lightDir[2] * lightDir[2]
        if (ll <= 0f) return 0f
        val inv = 1f / kotlin.math.sqrt(ll)
        val vl = view[0] * view[0] + view[1] * view[1] + view[2] * view[2]
        if (vl <= 0f) return 0f
        val vinv = 1f / kotlin.math.sqrt(vl)
        val dot = (view[0] * lightDir[0] + view[1] * lightDir[1] + view[2] * lightDir[2]) * vinv * inv
        return max(dot, 0f).pow(2f)
    }

    /**
     * The fog-term multiplier: `1 + V * volumetric`.
     * Null (key absent) or false = 0 = today's fog exactly.
     */
    fun volumetricFactor(volumetricLighting: Boolean?, volumetric: Float): Float =
        1f + (if (volumetricLighting == true) 1f else 0f) * volumetric

    /**
     * The trunk `underwater.mat` modulation applied to a fog colour:
     * `fog *= 1 + V * volumetric`. Each channel scales by the same
     * factor — the fog brightens toward the sun, never re-tints.
     */
    fun applyVolumetric(fogRgb: FloatArray, volumetricLighting: Boolean?, volumetric: Float): FloatArray {
        val f = volumetricFactor(volumetricLighting, volumetric)
        return floatArrayOf(fogRgb[0] * f, fogRgb[1] * f, fogRgb[2] * f)
    }
}
