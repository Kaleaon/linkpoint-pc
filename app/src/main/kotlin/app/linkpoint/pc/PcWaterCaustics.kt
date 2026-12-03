package app.linkpoint.pc

/**
 * Killer Frost water prims, caustics (mirror cycle 109, Android
 * 73c9bdb6 — the C key, spec §3, 0–10, default 0).
 *
 * The pure-Kotlin mirror of the bridge lit program's caustics term
 * (SceneRenderer LIT_FRAGMENT), which is the trunk `water.mat`
 * surface form verbatim (D109-1): the refracted colour is brightened
 * where the wave field tilts the surface normal, `caustic = ((1 -
 * normal.z) * 4)^2`, clamped to [0, 1] before squaring — flat water
 * (normal.z = 1) is untouched, tilted facets shimmer as the waves
 * move. The strength scales with C/10, so C = 0 is today's colour
 * exactly and C = 10 doubles the refracted colour at full tilt.
 *
 * GLSL cannot run in SelfTest (no GL context), so the C109 vectors
 * pin this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterCaustics]).
 *
 * The caustic is computed once, after both wave paths, from the
 * final post-wake normal — the bridge's one `n` — so both the
 * normal-mapped path and the analytic four-wave fallback feed the
 * same site, and the displacer wake tilt moves it too. Only the
 * refracted colour is modulated: the sky reflection and the glint
 * are not (the bridge has no reflection cubemap, so the footprint's
 * whole lit surface colour is the refracted analogue — D109-1).
 *
 * The caustics ride in `WaterPrimRender.ResolvedWaterParams.caustics`
 * (parsed from the description's `C` key since cycle 85, clamped
 * 0–10) and are uploaded per prim per sync from the footprint loop
 * in [SceneRenderer.drawWaterPrims] (D109-2). Region water never
 * sets them and stays at 0 (D109-3); the underwater branch replaces
 * the modulated colour wholesale and the walls reset the uniform
 * (D109-4/D109-5), so neither consumes C.
 */
object PcWaterCaustics {

    /** The surface-caustic shimmer for a fragment whose final normal has this z: 0 flat, 1 at full tilt. */
    fun caustic(normalZ: Float): Float {
        val t = ((1f - normalZ) * 4f).coerceIn(0f, 1f)
        return t * t
    }

    /**
     * The refracted-colour multiplier: `1 + C/10 * caustic`.
     * Null (key absent) = 0 = today's colour exactly; out-of-range
     * values clamp (the parser coerces too; the factor is safe on
     * raw floats).
     */
    fun causticsFactor(normalZ: Float, caustics: Float?): Float =
        1f + (caustics?.coerceIn(0f, 10f) ?: 0f) * 0.1f * caustic(normalZ)

    /**
     * The trunk `water.mat` modulation applied to a refracted colour:
     * `refracted *= 1 + C/10 * caustic`. Each channel scales by the
     * same factor — the shimmer brightens, never re-tints.
     */
    fun applyCaustics(refracted: FloatArray, normalZ: Float, caustics: Float?): FloatArray {
        val f = causticsFactor(normalZ, caustics)
        return floatArrayOf(refracted[0] * f, refracted[1] * f, refracted[2] * f)
    }
}
