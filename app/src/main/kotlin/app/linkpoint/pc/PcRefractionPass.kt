package app.linkpoint.pc

import app.linkpoint.pc.PcWaterRenderLayers.DrawSite

/**
 * The refraction screen-sample pass (mirror cycle 117, Android
 * 9ec76b87 — the render-target pass scaffold, studio-plan water
 * prims Phase 5 track step (c)+(d)): the bridge equivalent of the
 * trunk's `RefractionPass` — a second View rendering the same Scene
 * from the same Camera into an offscreen colour target, with the
 * water layer deselected, so the target holds the scene behind the
 * water, which water.mat will sample with the resolved R/D/P offset
 * (see [PcWaterRefraction]).
 *
 * The bridge has no Filament backend and no framebuffer object
 * anywhere (grep-verified: no `glGenFramebuffer` / `GL_FRAMEBUFFER`
 * in the bridge), so this is a PURE MODEL (D117-3): the target shape,
 * the layer selection, the draw set, the ordering contract and the
 * lifecycle — the GL half (FBO + RGBA8/DEPTH24 textures + the second
 * draw) is the next chunk, and until it lands the pass renders
 * nothing and no pixel changes. [hasGlTarget] is false and [render]
 * returns false until then; the day the GL half lands both flip and
 * the c117 vectors get updated with the real target contract, exactly
 * the way the cycle-118 consumer retired the cycle-112 negative pin
 * (`litShaderHasNoWaterRefractionConsumer` →
 * `litShaderHasWaterRefraction`).
 *
 * Target shape (the trunk's, verbatim): half the viewport size (same
 * aspect, so the main Camera's projection stays valid), one mip level,
 * RGBA8 colour ([COLOR_FORMAT]) that is both a colour attachment and
 * sampleable, plus a DEPTH24 depth texture ([DEPTH_FORMAT]) — the pass
 * renders a full 3D scene, so it needs depth testing, not just a
 * colour attachment. The texture IS consumed by the lit program since
 * mirror cycle 118 ([SceneRenderer]'s refraction block, gated on
 * `uUseRefraction`) — but the GL half has not landed, so the gate
 * stays 0 and no pixel changes until it does.
 *
 * Post-processing OFF (mirror cycle 132, Android 6d1e7a7f —
 * "fix(water): disable post-processing on the refraction pass"): the
 * pass renders into a half-res offscreen target that water.mat samples
 * raw. Filament's default is post ON (View.h: "Enabled by default"),
 * and the default tone-mapping operator is ACES_LEGACY
 * (ColorGrading.h) — leaving it on would grade the sample (+ FXAA on
 * the half-res target) while the directly-visible scene never gets
 * that grade (the main View runs post OFF, LINEAR = no tone mapping
 * when glow is on), so the refracted scene and the direct scene would
 * disagree. View.h sanctions disabling it "when using custom render
 * targets (see RenderTarget)". Setting LINEAR instead would be the
 * wrong fix: it leaves FXAA/dithering/gamma-encoding running on the
 * target. Same trunk convention as the main View and the HUD view:
 * materials already output display-ready colour. In bridge terms this
 * is a MODEL pin ([isPostProcessingEnabled] false, [toneMapping]
 * [TONE_MAPPING_NONE]) — the bridge has no Filament View yet, so the
 * GL half must set `isPostProcessingEnabled = false` on the View when
 * it lands; until then the pass renders nothing and no pixel changes.
 * The per-eye passes (cycle 119) are instances of this class, so they
 * inherit the contract.
 *
 * Ordering (D117-4): the pass renders in the mono path before the
 * main view — `SceneRenderer` owns one [PcRefractionPass] and calls
 * the resize seam from `frame()` (the bridge's surfaceChanged
 * analogue: the bridge has no surfaceChanged, `frame()` is the
 * per-frame entry that knows width/height). Since mirror cycle 119
 * the renderer owns two more instances of this class, one per eye of
 * the stereoscopic preview (each resized to its eye viewport, bound
 * before that eye's main render — see [PcStereoRefractionBind]);
 * the 360° cubemap capture has no per-eye pass and keeps sampling
 * the mono texture, by design. The underwater variant needs no
 * separate layer (it swaps material instances on the same surface
 * entity).
 *
 * Teardown (D117-5): the bridge has no renderer destroy
 * (`SceneRenderer` has none; `View3DPanel.disposeCanvas` owns GL
 * teardown), so [destroy] is the lifecycle contract, exercised in
 * SelfTest; the GL half wires teardown when it lands.
 *
 * WinUI 3 position: the native shell has no water rendering home yet —
 * this bridge piece is the parity reference. No second implementation
 * built. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 */
class PcRefractionPass {

    /** Colour target format: half-res RGBA8, colour attachment + sampleable. */
    val colorFormat: String = COLOR_FORMAT

    /** Depth target format: half-res DEPTH24, depth attachment. */
    val depthFormat: String = DEPTH_FORMAT

    /** Layers the refraction View shows: layer 0 only — water excluded. */
    val visibleLayers: Int = PcWaterRenderLayers.REFRACTION_VIEW_LAYERS

    /**
     * Post-processing is OFF on the refraction View (mirror cycle 132,
     * Android 6d1e7a7f: `view.isPostProcessingEnabled = false`).
     * Filament defaults to post ON with the ACES_LEGACY tone-mapping
     * operator; the pass's half-res target is sampled raw by the water
     * material, so any grade (+ FXAA on the half-res target) would make
     * the refracted scene disagree with the directly-visible scene,
     * which the main View never tone-maps. A `val`, not a `var`: the
     * contract is construction-time — the GL half applies it when it
     * creates the View, it never flips per frame.
     */
    val isPostProcessingEnabled: Boolean = false

    /**
     * Tone-mapping operator on the refraction View: NONE. Post is off,
     * so no tone-mapping operator runs on the pass at all — the sample
     * carries no ACES_LEGACY grade. LINEAR would be the wrong value
     * here: it leaves FXAA/dithering/gamma-encoding running on the
     * target (see the class KDoc). The main View's counterpart is
     * [GlowSyncResult.toneMappingLinear] — LINEAR while its post chain
     * is on, off otherwise — so neither view ever ACES-grades.
     */
    val toneMapping: String = TONE_MAPPING_NONE

    /** True once a target size has been resolved (i.e. after the first [resize]). */
    val isReady: Boolean get() = targetWidth > 0 && targetHeight > 0

    /**
     * True once the GL half exists (FBO + textures created). False for
     * the whole scaffold chunk — the model tracks sizes only, no GL
     * handle exists yet. The next chunk flips this and updates c117-15.
     */
    val hasGlTarget: Boolean get() = false

    /**
     * The GL texture id of the pass's colour target — the scene behind
     * the water, water entities excluded — for the water binds
     * (`SceneRenderer.syncWaterPrimRefractionMap` /
     * `syncRegionWaterRefractionMap`). Null until the GL half lands:
     * the trunk's `RefractionPass.texture` is null before the first
     * resize, and the bridge's is null until the FBO exists — the binds
     * resolve a null feed as no-change, so the `uUseRefraction` guard
     * stays 0 and the water keeps the analytic refracted colour until
     * then. The GL half sets this when it creates the target.
     */
    val textureId: Int? get() = null

    /** Current target width (0 before the first [resize]). */
    var targetWidth: Int = 0
        private set

    /** Current target height (0 before the first [resize]). */
    var targetHeight: Int = 0
        private set

    /**
     * The draw sites the refraction pass renders: every `frame()` draw
     * except the three water ones — the behind-water scene. The main
     * frame draws all sites (layer 0 + water, no layer filter in the
     * bridge's GL draws, so the water draws are unconditional there).
     */
    fun includesDraw(site: DrawSite): Boolean =
        !PcWaterRenderLayers.isWaterDrawSite(site)

    /**
     * (Re)resolve the offscreen target at half the viewport size.
     * Returns true when the target was (re)created, false when the
     * size is unchanged and a target already exists (the trunk's
     * no-op). Safe to call before the first frame (the pass simply
     * renders nothing until then). Sizes are floored at 1×1, so a
     * degenerate viewport still yields a valid target shape.
     */
    fun resize(viewportWidth: Int, viewportHeight: Int): Boolean {
        val w = (viewportWidth / 2).coerceAtLeast(1)
        val h = (viewportHeight / 2).coerceAtLeast(1)
        if (w == targetWidth && h == targetHeight && isReady) return false
        targetWidth = w
        targetHeight = h
        return true
    }

    /**
     * Render the behind-water scene into the target. Must be called
     * between begin/end frame, before the main view; no-op before the
     * first [resize]. Returns true when the pass rendered, false when
     * it rendered nothing — false for the whole scaffold chunk, since
     * there is no GL target yet (D117-3). The caller owns the camera
     * pose — the pass shares the main Camera, so it renders whatever
     * the main view is about to render.
     */
    fun render(): Boolean = isReady && hasGlTarget

    /** Destroy the target and the View — resets the model to unready. */
    fun destroy() {
        targetWidth = 0
        targetHeight = 0
    }

    companion object {
        /** Colour target internal format (trunk: `Texture.InternalFormat.RGBA8`). */
        const val COLOR_FORMAT = "RGBA8"

        /** Depth target internal format (trunk: `Texture.InternalFormat.DEPTH24`). */
        const val DEPTH_FORMAT = "DEPTH24"

        /**
         * Tone-mapping mode for [PcRefractionPass.toneMapping]: no
         * tone-mapping operator runs on the refraction View (mirror
         * cycle 132 — post-processing is off on the pass, so the
         * sampled scene carries no ACES_LEGACY grade).
         */
        const val TONE_MAPPING_NONE = "NONE"
    }
}
