package app.linkpoint.pc

/**
 * Killer Frost water prims, dynamic waves (mirror cycle 105, Android
 * e32ae6d3 — the Y key, spec §3, 0/1).
 *
 * The pure-Kotlin mirror of the bridge lit program's wave-time gate
 * (SceneRenderer LIT_FRAGMENT), which is the trunk `water.mat` Y gate
 * verbatim (D105-1): Y = 0 freezes the wave field — the normal-mapped
 * scroll time is `uTime * 0.5 * uDynamicWaves` and the analytic phase
 * is `uTime * uDynamicWaves * phase[i]` — so the surface holds a
 * static snapshot of the wave pattern (the spatial terms still vary
 * across the surface, only the phase stops). Y = 1 (or absent) is
 * today's animated surface.
 *
 * GLSL cannot run in SelfTest (no GL context), so the C105 vectors pin
 * this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterDynamicWaves]).
 *
 * The displacer wake is deliberately NOT gated: in the trunk it reads
 * raw uTime, so a wake keeps rippling against a frozen surface — and
 * S still scales uTime itself, so S = 0 freezes everything including
 * the wake while Y = 0 freezes only the waves. The glint/fresnel
 * freeze with the normal for free — they derive from the same normal,
 * so the gate needs no second consumer (the trunk's rejected
 * alternatives, recorded here so nobody re-litigates them: dropping
 * the waves to a flat normal at Y = 0, and gating the glint/fresnel
 * separately).
 *
 * The gate rides in `WaterPrimRender.ResolvedWaterParams.dynamicWaves`
 * (parsed from the description's `Y` key since cycle 85, 0/1) and is
 * uploaded per prim per sync from the footprint loop in
 * [SceneRenderer.drawWaterPrims] (D105-3 — the trunk's
 * `WaterPrimRenderer.updateUniforms` line verbatim: absent = 1).
 * Region water has no description, so it is always animated — the
 * region instance sets it to 1 explicitly in [SceneRenderer.drawWater]
 * (D105-5, the trunk's `EnvironmentRenderer` line verbatim; the bridge
 * has no .mat defaults to fall back on, so the explicit set is
 * required here, not belt-and-braces). The walls do not consume it
 * (D105-6 — reset with the gate, the D96-6/D97-2 pattern).
 */
object PcWaterDynamicWaves {

    /**
     * The wave-time gate factor: `if (dynamicWaves == false) 0f else 1f`
     * — the trunk's `WaterPrimRenderer.updateUniforms` line verbatim.
     * Absent (null) = 1 = today's animated surface; only an explicit
     * `Y0` freezes the field.
     */
    fun factor(dynamicWaves: Boolean?): Float =
        if (dynamicWaves == false) 0f else 1f

    /**
     * The gated normal-mapped scroll time: `uTime * 0.5 * factor` — the
     * trunk's `float t = materialParams.uTime * 0.5 *
     * materialParams.uDynamicWaves`.
     */
    fun gatedScrollTime(uTime: Float, dynamicWaves: Boolean?): Float =
        uTime * 0.5f * factor(dynamicWaves)

    /**
     * The gated analytic phase term: `uTime * factor * phase` — the
     * trunk's `+ materialParams.uTime * materialParams.uDynamicWaves *
     * phase[i]`.
     */
    fun gatedPhaseTerm(uTime: Float, phase: Float, dynamicWaves: Boolean?): Float =
        uTime * factor(dynamicWaves) * phase

    /**
     * The three scrolling coordinate sets for the fragment at world
     * ([worldX], [worldY]), at S-scaled shader time [uTime], with the
     * per-sync resolved directions [waveDir1] (large) and [waveDir2]
     * (small), with the wave field frozen when [dynamicWaves] is false.
     * Delegates to [PcWaterPrimScroll.scrollOffsets] with the gated
     * time — the scroll computes `t = uTime * 0.5` itself, so passing
     * `uTime * factor` lands exactly the trunk's gated `t`.
     */
    fun scrollOffsets(
        worldX: Float,
        worldY: Float,
        uTime: Float,
        waveDir1: FloatArray,
        waveDir2: FloatArray,
        dynamicWaves: Boolean?,
    ): PcWaterPrimScroll.ScrollOffsets =
        PcWaterPrimScroll.scrollOffsets(worldX, worldY, uTime * factor(dynamicWaves), waveDir1, waveDir2)

    /**
     * The analytic four-wave slope for the fragment at world
     * ([worldX], [worldY]), [distanceToCamera] metres from the eye,
     * with the eye→fragment direction's z in [viewDirZ], at S-scaled
     * shader time [uTime], with turbulence [turbulence] (null = key
     * absent = 0), with the wave field frozen when [dynamicWaves] is
     * false. Delegates to [PcWaterAnalytic.analyticSlope] with the
     * gated time — the phase term is `uTime * phase[i]` there, so
     * passing `uTime * factor` lands exactly the trunk's gated phase.
     */
    fun analyticSlope(
        worldX: Float,
        worldY: Float,
        distanceToCamera: Float,
        pixelAngle: Float,
        viewDirZ: Float,
        uTime: Float,
        turbulence: Float?,
        dynamicWaves: Boolean?,
    ): FloatArray = PcWaterAnalytic.analyticSlope(
        worldX, worldY, distanceToCamera, pixelAngle, viewDirZ,
        uTime * factor(dynamicWaves), turbulence,
    )

    /** The analytic fallback normal for one fragment, slope + normal in one call (see [analyticSlope]). */
    fun analyticNormal(
        worldX: Float,
        worldY: Float,
        distanceToCamera: Float,
        pixelAngle: Float,
        viewDirZ: Float,
        uTime: Float,
        turbulence: Float?,
        dynamicWaves: Boolean?,
    ): FloatArray = PcWaterAnalytic.analyticNormal(
        analyticSlope(worldX, worldY, distanceToCamera, pixelAngle, viewDirZ, uTime, turbulence, dynamicWaves),
    )
}
