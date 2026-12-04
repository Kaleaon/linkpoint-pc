package app.linkpoint.pc

/**
 * Filament layer assignment for the water render-target pass (mirror
 * cycle 117, Android 9ec76b87 — the render-target pass scaffold,
 * studio-plan water prims Phase 5 track step (c)+(d)).
 *
 * This is the trunk `:core` object `WaterRenderLayers` verbatim
 * (D117-1): same constants, same three functions — no bridge
 * adaptation was needed, the layer bits are Filament-wide, not
 * Android-specific. Filament layers are an 8-bit mask. A renderable
 * defaults to layer 0 only (mask 0x01 — RenderableManager.h: "By
 * default, this is 0x1") and a View shows only layer 0 by default
 * (View.h: "By default, only layer 0 (bitmask 0x01) is visible"). So
 * water entities live on their own layer bit and both Views opt
 * in/out explicitly:
 *
 * - the main View shows layer 0 + the water layer ([MAIN_VIEW_LAYERS]);
 * - the refraction View shows layer 0 only ([REFRACTION_VIEW_LAYERS]),
 *   so the offscreen target holds the scene behind the water.
 *
 * Bit 1 is the trunk choice for water; no other layer is assigned yet,
 * so bit 1 is free for the whole water set (region water, prim-water
 * surfaces and finite-box walls). The underwater variant swaps material
 * instances on the same surface entity, so it needs no separate layer.
 *
 * Bridge mapping (D117-2): the bridge has no Filament View or
 * RenderableManager — its GL draws are unconditional calls from
 * `SceneRenderer.frame()` — so the layer assignment is a pure
 * function over the bridge's draw sites ([DrawSite]), not a builder
 * call. The three water draws in `frame()`'s transparent pass are
 * the water-layer draws: [DrawSite.REGION_WATER] (`drawWater`),
 * [DrawSite.PRIM_WATER_SURFACE] (the footprint loop in
 * `drawWaterPrims`), [DrawSite.FINITE_BOX_WALL] (the wall loop in
 * `drawWaterPrims`). Everything else — terrain, objects opaque and
 * transparent (avatar/tree markers ride inside `drawObjects`),
 * HUD overlay — is layer 0. The refraction pass ([PcRefractionPass])
 * renders every site except the three water ones.
 *
 * This object is pure (no GL, no Filament dependency) so the
 * assignment is pinned by SelfTest vectors ([runMirrorCycle117RenderTargetChecks]
 * in SelfTest — the trunk's `WaterRenderLayersTest` transliterated
 * 1:1 as c117-1..c117-10, plus the draw-site mapping as c117-11 and
 * the pass contract as c117-12..c117-18); the renderer only passes
 * these constants to the pass model.
 *
 * WinUI 3 position: the native shell has no water rendering home yet —
 * this bridge piece is the parity reference. No second implementation
 * built. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC; no
 * Filament entity exists for a water prim yet, so nothing on screen
 * changes from this file alone.
 */
object PcWaterRenderLayers {
    /** Bit index of the water layer. */
    const val WATER_LAYER = 1

    /** Mask with only the water bit set. */
    const val WATER_LAYER_MASK = 0x02

    /** Mask with only the default layer (layer 0) set. */
    const val DEFAULT_LAYER_MASK = 0x01

    /** Layers the main View shows: default + water. */
    const val MAIN_VIEW_LAYERS = DEFAULT_LAYER_MASK or WATER_LAYER_MASK // 0x03

    /** Layers the refraction View shows: default only — water excluded. */
    const val REFRACTION_VIEW_LAYERS = DEFAULT_LAYER_MASK // 0x01

    /**
     * The `select` argument for `RenderableManager.Builder.layerMask` when
     * moving an entity onto the water layer: bits 0 and 1 are the ones this
     * pass owns, everything above bit 1 is left alone.
     */
    const val WATER_LAYER_SELECT = DEFAULT_LAYER_MASK or WATER_LAYER_MASK // 0x03

    /**
     * The `values` argument paired with [WATER_LAYER_SELECT]: bit 1 set,
     * bit 0 clear — the entity ends up on the water layer only.
     */
    const val WATER_LAYER_VALUES = WATER_LAYER_MASK // 0x02

    /**
     * The renderable mask that results from moving [mask] onto the water
     * layer only: bits 0–1 are replaced by [WATER_LAYER_VALUES], all higher
     * bits are kept. A default renderable (0x01) becomes 0x02.
     */
    fun waterOnlyLayerMask(mask: Int): Int =
        (mask and WATER_LAYER_SELECT.inv()) or WATER_LAYER_VALUES

    /** True when [mask] has the water bit set. */
    fun isOnWaterLayer(mask: Int): Boolean = mask and WATER_LAYER_MASK != 0

    /** True when a View showing [visibleLayers] renders the water layer. */
    fun waterVisible(visibleLayers: Int): Boolean =
        visibleLayers and WATER_LAYER_MASK != 0

    /** One draw site in `SceneRenderer.frame()`, for the layer mapping. */
    enum class DrawSite {
        /** Region water (`drawWater`) — the trunk's `EnvironmentRenderer` water entity. */
        REGION_WATER,
        /** Prim-water surface (the footprint loop in `drawWaterPrims`). */
        PRIM_WATER_SURFACE,
        /** Finite-box side walls (the wall loop in `drawWaterPrims`). */
        FINITE_BOX_WALL,
        /** Objects, opaque + transparent (`drawObjects`; avatar/tree markers ride inside it). */
        OBJECTS,
        /** Terrain (`drawTerrain`). */
        TERRAIN,
        /** HUD overlay (`drawHudOverlay`). */
        HUD,
    }

    /** The three water draws — the sites that move onto the water layer. */
    val WATER_DRAW_SITES: Set<DrawSite> = setOf(
        DrawSite.REGION_WATER,
        DrawSite.PRIM_WATER_SURFACE,
        DrawSite.FINITE_BOX_WALL,
    )

    /** True when [site] is one of the three water draws. */
    fun isWaterDrawSite(site: DrawSite): Boolean = site in WATER_DRAW_SITES

    /**
     * The layer mask for [site]: the water mask for the three water
     * draws, the default mask for everything else. The trunk's
     * `.layerMask(WATER_LAYER_SELECT, WATER_LAYER_VALUES)` calls on
     * the region water, the prim-water surface and the finite-box
     * walls are this function, in bridge terms.
     */
    fun layerMaskForDrawSite(site: DrawSite): Int =
        if (isWaterDrawSite(site)) WATER_LAYER_MASK else DEFAULT_LAYER_MASK
}
