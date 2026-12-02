package app.linkpoint.pc

import app.linkpoint.core.env.Water
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Water fog — the underwater look for objects seen through water (design §6,
 * underwater bullet; mirror cycle 32, E-4). Pure port of the Android trunk's
 * `WaterFog.kt` (Linkpoint-Android d137723, sessions 247/248), which pins the
 * official viewer cf58687: `indra/newview/app_settings/shaders/class1/environment/waterFogF.glsl`
 * (144 lines), `LLSettingsVOWater::applySpecial`
 * (`indra/newview/llsettingsvo.cpp:1063+`), `getModifiedWaterFogDensity`
 * (`indra/llinventory/llsettingswater.cpp:378-401`), `cameraUnderWater`
 * (`indra/newview/llviewercamera.cpp:700-721`), `DEFAULT_WATER_HEIGHT`
 * (`indra/llcommon/indra_constants.h:158`).
 *
 * The viewer's fog is an eye-space computation (`waterPlane` in eye space,
 * `pos` the eye-space fragment position). This port works in world space
 * (Z up, the bridge's convention): the eye→fragment ray replaces the
 * eye-space `pos`, the plane is `z = waterHeight`, and `waterPlane.w > 0`
 * (eye above) becomes the ray–plane intersection while the eye-below case
 * starts the ray at the eye — the same two branches as the viewer
 * (`waterFogF.glsl:91`).
 *
 * Where the term lands in the bridge: the viewer's `applySkyAndWaterFog` is
 * called ONLY in the alpha/blend passes — never on the opaque lit path, whose
 * objects are fogged through the water surface's framebuffer sample
 * (`waterF.glsl:282-283`). The bridge has one lit program for both passes, so
 * the term lives in `LIT_FRAGMENT` behind the per-pass `uUseWaterFog` gate
 * (1 in the transparent pass, 0 in the opaque pass, reset to 0 by the water
 * surface itself) — the forward-GL analogue of the trunk's `prim_blend.mat` +
 * `prim_lit_mask.mat` terms, driven per frame by `setWaterFog` (the
 * `Materials.refog` analogue). Opaque objects get no term, viewer-faithfully.
 * Above-water fragments are unchanged (the viewer would run
 * `atmosFragLighting` there; the trunk has no such term — E-2 CLOSED).
 * Shoreline/depth fade is CLOSED as a non-gap (`SHORELINE_FADE` never
 * defined, fade = 1). The `gUnderWaterProgram` surface variant + PBR glint
 * are mirrored in cycle 37 (`WaterGlint.kt` + `SceneRenderer`'s
 * `uUseWaterGlint` / `uWaterUnderwater` branches) — the "still open" line
 * from cycle 32 is closed by this chunk.
 */
object WaterFog {
    /** The viewer's F constant (`waterFogF.glsl:111`, `F = 0.98`). */
    const val FOG_F = 0.98

    /** `WATER_FOG_LIGHT_CLAMP` (`llsettingsvo.h:149`, defined `llsettingsvo.cpp:916`). */
    const val WATER_FOG_LIGHT_CLAMP = 0.3

    /** `DEFAULT_WATER_HEIGHT` (`indra_constants.h:158`). */
    const val DEFAULT_WATER_HEIGHT = 20.0

    /**
     * sRGB→linear EOTF (the trunk's `DynamicSH.srgbToLinear`, the
     * `srgbF.glsl:26-42` shape) — the fog colour is linearised with it,
     * exactly as the viewer does (`srgb_to_linear(kc.rgb)` at
     * `waterFogF.glsl:73`). The bridge has no other sRGB helper; this one
     * lives here because the fog was its only linearising consumer —
     * mirror cycle 57 adds the second: `Amblit.amblitGreyPerFrame` decodes
     * the amblit term with it (`calcAtmosphericVarsLinear` `:154-159`).
     * One definition, two consumers — do not duplicate the EOTF.
     */
    fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    /**
     * Camera-below-water detection (`cameraUnderWater`, `llviewercamera.cpp:700-721`):
     * mirror pass or no region → false in the viewer; otherwise
     * `origin.z < region->getWaterHeight()`. The bridge has no mirror pass, so
     * this is just the height comparison.
     */
    fun cameraUnderWater(eyeZ: Double, waterHeight: Double): Boolean = eyeZ < waterHeight

    /**
     * `getModifiedWaterFogDensity` (`llsettingswater.cpp:378-401`): above water
     * the raw density is returned unchanged; only when underwater AND
     * `fogMod > 0` does it modify — the modifier is clamped to [0,10]
     * (:384), the density is set to 1.0 if it is negative and the modifier
     * is non-integer (:394, BUG-233797/233798), then
     * `density = pow(density, fogMod)` (:398).
     */
    fun modifiedWaterFogDensity(density: Double, fogMod: Double, underwater: Boolean): Double {
        if (!underwater || fogMod <= 0.0) return density
        val mod = fogMod.coerceIn(0.0, 10.0)
        var d = density
        if (d < 0.0 && mod % 1.0 != 0.0) d = 1.0
        return d.pow(mod)
    }

    /** `waterFogKS = 1 / max(lightDir.z, 0.3)` (`llsettingsvo.cpp:1123`). */
    fun waterFogKS(lightDirZ: Double): Double = 1.0 / max(lightDirZ, WATER_FOG_LIGHT_CLAMP)

    /** The fog for one fragment: the linear fog colour scaled by L, and the D attenuation. */
    data class Fog(val rgb: DoubleArray, val alpha: Double)

    private fun sub(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] - b[0], a[1] - b[1], a[2] - b[2])
    private fun len(a: DoubleArray) = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
    private fun scale(a: DoubleArray, s: Double) = doubleArrayOf(a[0] * s, a[1] * s, a[2] * s)
    private fun add(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[0] + b[0], a[1] + b[1], a[2] + b[2])

    /**
     * `getWaterFogViewNoClip`, ported to world space (`waterFogF.glsl:40-73`).
     * `fragPos`/`eyePos` are world-space positions (Z up); `density` is the
     * (already modified) fog density; `ks` is `waterFogKS`; `fogColor` is the
     * parsed sRGB fog colour — it is linearised here, exactly as the viewer
     * does (`srgb_to_linear(kc.rgb)` at :73). Returns the linear fog colour
     * times L, and D — the caller multiplies the fragment colour by D and
     * adds the fog rgb (`applyWaterFogViewLinearNoClip` :94-100).
     */
    fun waterFogViewNoClip(
        fragPos: DoubleArray, eyePos: DoubleArray, waterHeight: Double,
        density: Double, ks: Double, fogColor: DoubleArray,
    ): Fog {
        val view = scale(sub(fragPos, eyePos), 1.0 / len(sub(fragPos, eyePos)))
        val es = -view[2]
        val e0 = max(waterHeight - eyePos[2], 0.0)
        val intV = if (eyePos[2] < waterHeight) eyePos.copyOf()
        else add(eyePos, scale(view, (waterHeight - eyePos[2]) / view[2]))
        val depth = len(sub(fragPos, intV))
        val l = max(depth, 0.1)
        val kd = density
        val f = FOG_F
        val t1 = -kd * f.pow(ks * e0)
        val t2 = kd + ks * es
        val t3 = f.pow(t2 * l) - 1.0
        val light = min(t1 / t2 * t3, 1.0).pow(1.0 / 1.7)
        val d = FOG_F.pow(l * kd)
        val linear = doubleArrayOf(
            srgbToLinear(fogColor[0]),
            srgbToLinear(fogColor[1]),
            srgbToLinear(fogColor[2]),
        )
        return Fog(doubleArrayOf(linear[0] * light, linear[1] * light, linear[2] * light), d)
    }

    /**
     * `applyWaterFogViewLinear` (`waterFogF.glsl:103-110`): a fragment above
     * the water plane is returned unchanged; below it the NoClip fog applies
     * (`color.rgb *= D; color.rgb += fogLinear * L`). `color` is the
     * fragment colour in the caller's working space; the fog rgb is linear,
     * as the viewer computes it.
     */
    fun applyWaterFog(
        color: DoubleArray, fragPos: DoubleArray, eyePos: DoubleArray, waterHeight: Double,
        density: Double, ks: Double, fogColor: DoubleArray,
    ): DoubleArray {
        if (fragPos[2] > waterHeight) return color.copyOf()
        val fog = waterFogViewNoClip(fragPos, eyePos, waterHeight, density, ks, fogColor)
        return doubleArrayOf(
            color[0] * fog.alpha + fog.rgb[0],
            color[1] * fog.alpha + fog.rgb[1],
            color[2] * fog.alpha + fog.rgb[2],
        )
    }
}

/**
 * The per-frame fog parameters for the lit program — the trunk's
 * `Materials.refog` input, resolved here so the GL upload in
 * [SceneRenderer.setWaterFog] stays thin (the pure-resolver + thin-upload
 * split, same as `SpotProjector`'s resolve + `setProjector`).
 */
data class WaterFogParams(
    /** 1 in the transparent pass, 0 in the opaque pass — the viewer's alpha-passes-only rule. */
    val useWaterFog: Float,
    /** The parsed sRGB fog colour (the shader linearises it). */
    val fogColor: DoubleArray,
    /** Already modified for the underwater state. */
    val density: Float,
    /** 1 / max(lightDir.z, 0.3). */
    val ks: Float,
    /** The region water height. */
    val waterHeight: Float,
)

/**
 * Resolve the frame's fog parameters from the sampled environment
 * (`EnvironmentRenderer.update` in the trunk: the eye-below test feeds the
 * modified density, the scene light direction feeds KS, the region water
 * height rides through; `WorldRenderer.syncLights` calls `refog` every
 * frame). [lightDirZ] is the scene light direction's z (the bridge's `sun`
 * array, already normalised); [eyeZ] the camera eye's z.
 */
fun resolveWaterFog(
    water: Water, waterHeight: Float, lightDirZ: Double, eyeZ: Double, transparent: Boolean,
): WaterFogParams {
    val underwater = WaterFog.cameraUnderWater(eyeZ, waterHeight.toDouble())
    val density = WaterFog.modifiedWaterFogDensity(water.fogDensity, water.fogMod, underwater)
    val ks = WaterFog.waterFogKS(lightDirZ)
    return WaterFogParams(
        useWaterFog = if (transparent) 1f else 0f,
        fogColor = water.fogColor.copyOf(),
        density = density.toFloat(),
        ks = ks.toFloat(),
        waterHeight = waterHeight,
    )
}
