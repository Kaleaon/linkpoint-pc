package app.linkpoint.pc

/**
 * Killer Frost water prims, turbulence (mirror cycle 96, Android
 * 20ed5243 — the T key, spec §3, 0–1, default 0).
 *
 * The pure-Kotlin mirror of the bridge lit program's turbulence boost
 * (SceneRenderer LIT_FRAGMENT), which is the trunk `water.mat`
 * turbulence verbatim (D96-1): at T = 0 the small-wave weights are
 * today's 0.4/0.6 exactly; at T = 1 the small waves count double. A
 * uniform scale of the wave field would be normalised away by the
 * normalize() below, so T boosts the small-wave layers (littleA/littleB,
 * the high-frequency chop) RELATIVE to the big wave — the trunk's choice
 * (the spec gives the key and range but no formula).
 *
 * GLSL cannot run in SelfTest (no GL context), so the C96 vectors pin
 * this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterTurbulence]).
 *
 * The same (1+T) factor is the trunk's analytic-fallback scale
 * (`slope *= 1.0 + uTurbulence` in water.mat) — the bridge has no
 * analytic four-wave path (D96-3: the flat fallback IS the bridge's
 * fallback), so the factor has no slope to scale here; it is exposed as
 * [turbulenceFactor] so the fallback can take it verbatim if the
 * four-wave path ever lands. The displacer wake slope is deliberately
 * NOT scaled: in the trunk the wake perturbs the normal after both
 * branches with no T factor.
 *
 * The turbulence rides in `WaterPrimRender.ResolvedWaterParams.turbulence`
 * (parsed from the description's `T` key since cycle 85, clamped 0–1)
 * and is uploaded per prim per sync from the footprint loop in
 * [SceneRenderer.drawWaterPrims] (D96-2/D96-4). Region water never sets
 * it and stays at 0 (D96-5); the underwater branch and the walls do not
 * consume it (D96-6). The glint moves with T automatically — it takes
 * `n`, the one bridge normal, which is built from the boosted field.
 */
object PcWaterTurbulence {

    /** The (1+T) boost factor: null (key absent) = 0 = today's surface exactly. */
    fun turbulenceFactor(turbulence: Float?): Float =
        1f + (turbulence?.coerceIn(0f, 1f) ?: 0f)

    /**
     * The trunk water.mat wave-field combine with the turbulence boost:
     * `(wave1 + wave2 * 0.4 * (1+T) + wave3 * 0.6 * (1+T)) * 0.5`.
     * [wave1] is the big wave, [wave2]/[wave3] the small-wave layers
     * (littleA/littleB); each is an (x, y, z) normal-sample triple.
     */
    fun combineWaves(
        wave1: FloatArray,
        wave2: FloatArray,
        wave3: FloatArray,
        turbulence: Float?,
    ): FloatArray {
        val f = turbulenceFactor(turbulence)
        return floatArrayOf(
            (wave1[0] + wave2[0] * 0.4f * f + wave3[0] * 0.6f * f) * 0.5f,
            (wave1[1] + wave2[1] * 0.4f * f + wave3[1] * 0.6f * f) * 0.5f,
            (wave1[2] + wave2[2] * 0.4f * f + wave3[2] * 0.6f * f) * 0.5f,
        )
    }
}
