package app.linkpoint.pc

/**
 * Killer Frost water prims, normal-map scroll (mirror cycle 95, Android
 * 1e424b26 — the C94-1 consumer of the cycle-94 S/W/O keys).
 *
 * The pure-Kotlin mirror of the bridge lit program's normal-map branch
 * (SceneRenderer LIT_FRAGMENT), which is the trunk `water.mat`
 * normal-map path verbatim (D95-1): `t = uTime * 0.5`, then three
 * scrolling coordinate sets from world XY plus the resolved wave
 * directions — bigWave on `uWaveDir1` at 0.055, littleA on `uWaveDir2`
 * at 0.13, littleB on `uWaveDir1` at 0.1 — combined
 * `(wave1 + wave2 * 0.4 + wave3 * 0.6) * 0.5` in the shader.
 *
 * GLSL cannot run in SelfTest (no GL context), so the C95 vectors pin
 * this mirror numerically and pin the shader text separately
 * ([SceneRenderer.litShaderHasWaterPrimNormalMapScroll]).
 *
 * The scroll offset is `uWaveDir * t * coeff`, so the wind speed W
 * scales the scroll rate directly (W = 2 scrolls twice as fast), the
 * wind rotation O turns the scroll direction, and the time scale S
 * freezes it at 0 through `uTime` — all three keys arrive here via
 * [PcWaterPrimWind]: the directions are the per-sync resolved ones
 * (prim-local → yaw → wind rotation → ×W, D95-4) and `uTime` is the
 * S-scaled frame time. The dynamic-waves key Y freezes the scroll too
 * (mirror cycle 105): [PcWaterDynamicWaves] gates `t` by
 * `uDynamicWaves`, so Y = 0 holds the scroll at its t = 0 shape while
 * the displacer wake keeps reading raw uTime.
 *
 * The analytic fallback has no scroll: W/O feed ONLY the normal-map
 * branch (D95-3). When the map has not landed yet the shader takes the
 * flat path (`waveNormal = normalize(vN)` + wake slope), and this
 * object is never consulted for it.
 */
object PcWaterPrimScroll {

    /** The three scrolling normal-map coordinate sets for one fragment. */
    data class ScrollOffsets(
        /** `worldXY * (0.04, 0.04) + uWaveDir1 * t * 0.055` (trunk wave1). */
        val bigWave: FloatArray,
        /** `worldXY * (0.45, 0.9) + uWaveDir2 * t * 0.13` (trunk wave2). */
        val littleA: FloatArray,
        /** `worldXY * (0.1, 0.2) + uWaveDir1 * t * 0.1` (trunk wave3). */
        val littleB: FloatArray,
    )

    /**
     * The three scrolling coordinate sets for the fragment at world
     * [worldX]/[worldY], at S-scaled shader time [uTime], with the
     * per-sync resolved directions [waveDir1] (large) and [waveDir2]
     * (small). `t = uTime * 0.5` — the trunk's draw-pool phase time.
     */
    fun scrollOffsets(
        worldX: Float,
        worldY: Float,
        uTime: Float,
        waveDir1: FloatArray,
        waveDir2: FloatArray,
    ): ScrollOffsets {
        val t = uTime * 0.5f
        return ScrollOffsets(
            bigWave = floatArrayOf(
                worldX * 0.04f + waveDir1[0] * t * 0.055f,
                worldY * 0.04f + waveDir1[1] * t * 0.055f,
            ),
            littleA = floatArrayOf(
                worldX * 0.45f + waveDir2[0] * t * 0.13f,
                worldY * 0.9f + waveDir2[1] * t * 0.13f,
            ),
            littleB = floatArrayOf(
                worldX * 0.1f + waveDir1[0] * t * 0.1f,
                worldY * 0.2f + waveDir1[1] * t * 0.1f,
            ),
        )
    }
}
