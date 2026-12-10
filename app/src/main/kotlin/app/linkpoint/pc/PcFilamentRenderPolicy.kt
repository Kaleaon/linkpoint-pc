package app.linkpoint.pc

/**
 * Filament render policy (design §6, mirror cycle 369 — Android 2.0.5
 * landing 853f4c00 'feat(materials): enable depth culling and correct
 * sky dome clipping', MATERIALS/RENDERER half only; the UI-shell half
 * is cycle 370 and is not touched here). The Windows bridge-side port
 * of the trunk's `core/scene/FilamentRenderPolicy.kt` +
 * `core/diagnostics/SceneDiagnostics.kt` additions (RenderDebugFilter
 * toggles, RenderPipelineTelemetry), following the Glow.kt port
 * pattern: this file ports the trunk's vectors, it does not import
 * them, and it cites no trunk test result — the trunk's
 * `FilamentRenderPolicyTest` verification is re-checked by this repo's
 * own `runMirrorCycle369MaterialsChecks()` in SelfTest.kt.
 *
 * Bridge parameter differences (translation, never a copy):
 * - The trunk's resolvers take `AuroraAtmosphereFrame` /
 *   `AuroraRenderSettings` / `RenderDebugFilter` from its core module.
 *   None of those types exists in linkpoint-base at f251ca87 (the base
 *   is pre-aurora-frame; its `Sky` carries no fogDensity / bloom /
 *   god-ray / aurora fields), and this cycle does NOT touch base-seed
 *   (U-67 in flight there; the Session 2 flag still blocks base-seed
 *   ops). So the resolvers take bridge-side stand-ins:
 *   [PcAuroraFrameInput] (nullable — null means "no aurora frame
 *   yet", exactly the trunk's `auroraFrame: AuroraAtmosphereFrame?`)
 *   and [PcRenderDebugFilter] (the new-toggles subset only — the
 *   bridge has no layer filter in its GL draws, so the trunk's
 *   showTerrain / showWater / showSelfAvatar / hiddenLocalIds fields
 *   are NOT carried; adding them would be dead surface).
 * - The trunk passes `cameraFar = CAMERA_FAR` (1100 m) to
 *   [PcFilamentRenderPolicy.resolveViewFog]. The bridge's GL far is
 *   [SceneRenderer.FAR_CLIP] (1200 m); callers pass the bridge far.
 *   The 1050 m dome sits inside both (1050 < 1100 and 1050 < 1200).
 * - The trunk's `.mat` changes (depthCulling, the 1050 m dome, the
 *   discard rules, premultiplied-alpha cloud output) have NO bridge
 *   equivalent: the bridge has no `.mat` files and no sky-dome /
 *   aurora / cloud / star / god-ray draw pass at all — the sky is a
 *   `glClearColor` of the sampled horizon. The dome distance, the
 *   reversed-Z far-plane constant, and the discard thresholds are
 *   pinned here as constants for the WinUI 3 Filament-on-Vulkan shell
 *   (see winui/mirror369-windows-followup.md), and the sky-layer depth
 *   rule is recorded there as a spec gap, never faked as a bridge
 *   behaviour. The bridge's GL path also has no reversed-Z equivalent
 *   (standard depth, near 0.1 / far [SceneRenderer.FAR_CLIP]); the
 *   reversed-Z constant is Filament-side only.
 * - `resolvePostProcess` reads the bloom strength from
 *   [GlowSettings] (the viewer defaults, strength 0.325) when no
 *   aurora frame is present, exactly the trunk's
 *   `auroraFrame?.bloomStrength ?: auroraSettings.bloomStrength`.
 *   Applying the policy CHANGES the applied bloom vs the old
 *   `resolveGlowBloom(glowOn)` path: strength 0.325 → 0.325 × 0.35 =
 *   0.11375, levels 4 → 3, resolution 512 → 384. That is the Android
 *   behaviour change itself (bloom × 0.35, cap 0.28, 3 levels), mirrored
 *   faithfully — see [SceneRenderer.syncGlow].
 * - No forward/back dispatch is touched here; no movement state is
 *   read or written. UNVERIFIED-ON-WINDOWS, as always: the WinUI 3
 *   shell application of these plans is Joe-verified or pending.
 */

/** Filament 1.81 reversed-Z far-plane depth (`1.0` = near, `0.0` = far). */
const val PC_REVERSED_Z_FAR_PLANE_NDC: Float = 0.0f

/** Sky-dome follow distance (m): the dome sits inside the far plane. */
const val PC_SKY_DOME_DISTANCE_METERS: Float = 1050f

/** The trunk's `CAMERA_FAR` (m), for the dome-vs-far comparison. */
const val PC_ANDROID_CAMERA_FAR_METERS: Float = 1100f

/** Discard threshold for the aurora sky layer (`uAuroraStrength`). */
const val PC_AURORA_DISCARD_STRENGTH: Float = 0.005f

/** Discard threshold for the cloud layer (`alpha1`). */
const val PC_CLOUD_DISCARD_ALPHA: Float = 0.001f

/** Discard threshold for the god-ray layer (`uRayStrength`). */
const val PC_GOD_RAYS_DISCARD_STRENGTH: Float = 0.005f

/** Discard threshold for the god-ray layer (computed intensity). */
const val PC_GOD_RAYS_DISCARD_INTENSITY: Float = 0.002f

/** Discard threshold for the star layer (computed alpha). */
const val PC_STAR_DISCARD_ALPHA: Float = 0.001f

/**
 * Mirror cycle 414 — Android 96331384 'refactor(materials): switch
 * sky elements to world vertex domain' (parent fe51689d). SUPERSEDES
 * the cycle-369 device-vertex-domain pin for the sky elements: the
 * aurora / clouds / god-rays / stars materials now declare
 * `vertexDomain : world` and their domes are camera-centered
 * world-space geometry (the vertex is placed at
 * camera + direction * [PC_SKY_DOME_DISTANCE_METERS] in world space,
 * then projected normally) instead of device-space pins. Depth
 * culling / discard / premultiplied-alpha rules from cycle 369 are
 * unchanged. The trunk also adds sky.mat / underwater.mat /
 * water.mat and touches renderer/environment/terrain/particles/
 * water/materials plus core CameraRig + FilamentRenderPolicy; the
 * per-file terrain/particle/water deltas are NOT pinned here (no
 * trunk diff readback this cycle — gh.py/gh_fetch flag; see
 * winui/mirror414-windows-followup.md), never invented.
 *
 * Bridge translation: the bridge GL path still has no sky-dome draw
 * pass, so this is the contract the WinUI 3 Filament-on-Vulkan shell
 * applies; [resolvePcSkyDomeVertex] is the pure math both sides
 * share. Camera position comes from the shell's camera rig each
 * frame (mouse+keyboard orbit/fly on Windows), never a fixed origin.
 * UNVERIFIED-ON-WINDOWS.
 */
const val PC_SKY_VERTEX_DOMAIN: String = "world"

/** Sky-element materials switched device -> world vertex domain (c414). */
val PC_SKY_WORLD_DOMAIN_MATERIALS: List<String> =
    listOf("aurora_sky.mat", "clouds.mat", "god_rays.mat", "stars.mat")

/** Materials added by the trunk in the same landing (c414). */
val PC_SKY_NEW_MATERIALS: List<String> =
    listOf("sky.mat", "underwater.mat", "water.mat")

/** Camera-centered dome centre: exactly the camera position. */
fun resolvePcSkyDomeCenter(cameraX: Float, cameraY: Float, cameraZ: Float): FloatArray =
    floatArrayOf(cameraX, cameraY, cameraZ)

/**
 * World-space dome vertex for a unit [direction] from the camera:
 * camera + direction * [PC_SKY_DOME_DISTANCE_METERS]. Non-finite
 * input resolves to the camera position (degenerate, never NaN out).
 */
fun resolvePcSkyDomeVertex(
    cameraX: Float, cameraY: Float, cameraZ: Float,
    dirX: Float, dirY: Float, dirZ: Float,
): FloatArray {
    if (!cameraX.isFinite() || !cameraY.isFinite() || !cameraZ.isFinite() ||
        !dirX.isFinite() || !dirY.isFinite() || !dirZ.isFinite()
    ) {
        return floatArrayOf(
            if (cameraX.isFinite()) cameraX else 0f,
            if (cameraY.isFinite()) cameraY else 0f,
            if (cameraZ.isFinite()) cameraZ else 0f,
        )
    }
    return floatArrayOf(
        cameraX + dirX * PC_SKY_DOME_DISTANCE_METERS,
        cameraY + dirY * PC_SKY_DOME_DISTANCE_METERS,
        cameraZ + dirZ * PC_SKY_DOME_DISTANCE_METERS,
    )
}

/**
 * Bridge-side aurora frame input — the stand-in for the trunk's
 * `AuroraAtmosphereFrame`, which does not exist in linkpoint-base.
 * Defaults are "no atmosphere": zero fog, zero bloom, zero god rays,
 * zero aurora, not underwater. A null frame (the [SceneRenderer]
 * default) means the aurora work has not landed a frame yet, and the
 * resolvers fall back to the settings values exactly as the trunk
 * does for a null frame.
 */
data class PcAuroraFrameInput(
    val fogDensity: Float = 0f,
    val underwater: Boolean = false,
    val fogHorizonColor: FloatArray = floatArrayOf(0.6f, 0.7f, 0.85f),
    val fogHeightFalloff: Float = 0f,
    val bloomStrength: Float = 0f,
    val godRaysStrength: Float = 0f,
    val auroraStrength: Float = 0f,
)

/**
 * Bridge-side render debug filter — the trunk's `RenderDebugFilter`
 * new toggles (cycle 369) plus the two fields the resolvers read
 * (`showSky`, `isolatedLocalId`). Defaults match the trunk: every
 * atmospheric layer on except Filament view fog (off by default —
 * Z-up world vs Y-up fog), dynamic resolution on. The bridge has no
 * layer filter in its GL draws, so these toggles gate the RESOLVERS
 * and the published telemetry today; draw gating is the WinUI 3
 * shell's once the sky passes exist (see the followup note).
 */
data class PcRenderDebugFilter(
    val showSky: Boolean = true,
    val showCloudsAndStars: Boolean = true,
    val showSkyAurora: Boolean = true,
    val showGodRays: Boolean = true,
    val showFilamentBloom: Boolean = true,
    /** Filament built-in Y-up View.FogOptions (off by default for Z-up world space). */
    val showFilamentViewFog: Boolean = false,
    val enableDynamicResolution: Boolean = true,
    val isolatedLocalId: Long? = null,
) {
    val hasActiveOverrides: Boolean
        get() = !showSky ||
            !showCloudsAndStars ||
            !showSkyAurora ||
            !showGodRays ||
            !showFilamentBloom ||
            showFilamentViewFog ||
            !enableDynamicResolution ||
            isolatedLocalId != null
}

/** Resolved Filament 1.81 post-processing & bloom configuration. */
data class PcFilamentPostProcessPlan(
    val postProcessingEnabled: Boolean,
    val bloomEnabled: Boolean,
    val bloomStrength: Float,
    val bloomResolution: Int,
    val bloomLevels: Int,
    val bloomThreshold: Boolean,
    val bloomHighlightClamp: Float,
    val bloomAnamorphism: Float,
    val bloomLensFlare: Boolean,
    val bloomAdditive: Boolean,
    val toneMappingLabel: String,
)

/** Resolved Filament 1.81 `View.FogOptions` configuration. */
data class PcFilamentViewFogPlan(
    val enabled: Boolean,
    val distance: Float,
    val cutOffDistance: Float,
    val maximumOpacity: Float,
    val density: Float,
    val height: Float,
    val heightFalloff: Float,
    val inScatteringStart: Float,
    val inScatteringSize: Float,
    val fogColorFromIbl: Boolean,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
)

/**
 * Render-pipeline telemetry — the trunk's `RenderPipelineTelemetry`,
 * with the GLES/GL-side values the bridge can actually report. The
 * bridge reports its own GL truth: backend "OpenGL (LWJGL)", the
 * applied post-process plan, the resolved dynamic-resolution gate,
 * and the refraction pass's real texture state. Aurora sky / god rays
 * report false / 0 until the bridge grows those passes — the fields
 * are honest zeroes, not Filament values.
 */
data class PcRenderPipelineTelemetry(
    val backendLabel: String,
    val postProcessingEnabled: Boolean,
    val toneMapping: String,
    val bloomEnabled: Boolean,
    val bloomStrength: Float,
    val bloomLevels: Int,
    val bloomHighlightClamp: Float,
    val viewFogEnabled: Boolean,
    val viewFogIblColor: Boolean,
    val dynamicResolutionEnabled: Boolean,
    val maxRenderScalePercent: Int,
    val auroraSkyActive: Boolean,
    val godRaysActive: Boolean,
    val godRaysStrength: Float,
    val refractionPassActive: Boolean,
) {
    /**
     * The diagnostics section, line-for-line the trunk's
     * `SceneDiagnosticsFormatter` telemetry section shape (same
     * headings, same field order), so the WinUI 3 shell / debug
     * overlay renders one section for both shells.
     */
    fun toMarkdownSection(): String {
        fun f2(v: Float) = String.format(java.util.Locale.US, "%.2f", v)
        fun f3(v: Float) = String.format(java.util.Locale.US, "%.3f", v)
        return buildString {
            appendLine("## Render Pipeline & Post-Processing Telemetry")
            appendLine("- **Backend:** `$backendLabel` · **Post-Processing:** `$postProcessingEnabled` · **Tone Mapping:** `$toneMapping`")
            appendLine("- **Bloom:** enabled=`$bloomEnabled`, strength=`${f3(bloomStrength)}`, levels=`$bloomLevels`, highlightClamp=`${f2(bloomHighlightClamp)}`")
            appendLine("- **Filament View Fog:** enabled=`$viewFogEnabled`, iblColor=`$viewFogIblColor`")
            appendLine("- **Dynamic Resolution:** enabled=`$dynamicResolutionEnabled`, maxScale=`$maxRenderScalePercent%`")
            appendLine("- **Atmosphere & Offscreen Passes:** auroraSky=`$auroraSkyActive`, godRays=`$godRaysActive` (strength=`${f3(godRaysStrength)}`), refractionPass=`$refractionPassActive`")
        }
    }
}

/**
 * Pure policy resolvers for Filament-specific post-processing,
 * atmospheric view fog, and reversed-Z sky-dome clipping invariants —
 * the trunk's `FilamentRenderPolicy`, in bridge parameters.
 */
object PcFilamentRenderPolicy {
    /**
     * Filament 1.81 uses a reversed-Z depth buffer (`1.0` = near plane,
     * `0.0` = far plane). Sky-dome, cloud, star, and aurora shaders must
     * pin clip-space Z to `0.0` (far plane), NEVER `clip.w`
     * (`z/w = 1.0`, near plane).
     */
    const val REVERSED_Z_FAR_PLANE_NDC: Float = 0.0f

    /** Maximum highlight radiance fed into Filament's bloom mip chain. */
    const val MAX_BLOOM_HIGHLIGHT_CLAMP: Float = 4.0f

    /** Upper bound on Filament additive bloom strength. */
    const val MAX_FILAMENT_BLOOM_STRENGTH: Float = 0.28f

    /** Tighter 3-level Gaussian pyramid keeps glow localized. */
    const val SAFE_FILAMENT_BLOOM_LEVELS: Int = GLOW_FILAMENT_LEVELS_MIN

    /** Conservative cap on additive crepuscular god-ray intensity. */
    const val MAX_FILAMENT_GOD_RAYS_STRENGTH: Float = 0.45f

    /**
     * Resolve safe Filament post-processing and bloom options from the
     * viewer glow settings, the aurora frame (when one exists), and the
     * live debug filter. `settingsBloomStrength` is the [GlowSettings]
     * strength (viewer default 0.325); `auroraFrame` is null until the
     * aurora work lands a frame, and then its bloom strength wins,
     * exactly the trunk's `auroraFrame?.bloomStrength ?:
     * auroraSettings.bloomStrength`.
     */
    fun resolvePostProcess(
        glowOn: Boolean,
        settingsBloomStrength: Float,
        auroraFrame: PcAuroraFrameInput? = null,
        filter: PcRenderDebugFilter = PcRenderDebugFilter(),
    ): PcFilamentPostProcessPlan {
        val requestedStrength = auroraFrame?.bloomStrength ?: settingsBloomStrength
        val bloomActive = glowOn &&
            filter.showFilamentBloom &&
            settingsBloomStrength > 0.01f &&
            requestedStrength > 0.01f
        if (!bloomActive) {
            return PcFilamentPostProcessPlan(
                postProcessingEnabled = false,
                bloomEnabled = false,
                bloomStrength = 0f,
                bloomResolution = glowBufferResolution(GLOW_RESOLUTION_POW_DEFAULT),
                bloomLevels = SAFE_FILAMENT_BLOOM_LEVELS,
                bloomThreshold = true,
                bloomHighlightClamp = MAX_BLOOM_HIGHLIGHT_CLAMP,
                bloomAnamorphism = 1.0f,
                bloomLensFlare = false,
                bloomAdditive = true,
                toneMappingLabel = "OFF",
            )
        }
        val safeStrength = (requestedStrength * 0.35f).coerceIn(0.02f, MAX_FILAMENT_BLOOM_STRENGTH)
        val base = resolveGlowBloom(enabled = true, settings = GlowSettings(strength = safeStrength))
        return PcFilamentPostProcessPlan(
            postProcessingEnabled = true,
            bloomEnabled = true,
            bloomStrength = base.strength.coerceAtMost(MAX_FILAMENT_BLOOM_STRENGTH),
            bloomResolution = base.resolution.coerceAtMost(384),
            bloomLevels = SAFE_FILAMENT_BLOOM_LEVELS,
            bloomThreshold = true,
            bloomHighlightClamp = MAX_BLOOM_HIGHLIGHT_CLAMP,
            bloomAnamorphism = 1.0f,
            bloomLensFlare = false,
            bloomAdditive = base.blendAdditive,
            toneMappingLabel = "LINEAR",
        )
    }

    /**
     * Resolve Filament `View.FogOptions`. Disabled by default for
     * Z-up worlds (`filter.showFilamentViewFog == false`) and always
     * disabled underwater (where dedicated Z-up water-fog shaders
     * handle attenuation). When explicitly enabled via Diagnostics,
     * enforces Z-up-safe parameters: `heightFalloff = 0f`,
     * `fogColorFromIbl = false`, and `inScatteringSize = -1f`.
     * `cameraFar` is the bridge far ([SceneRenderer.FAR_CLIP], 1200 m)
     * here; the trunk passes its own CAMERA_FAR (1100 m).
     */
    fun resolveViewFog(
        auroraFrame: PcAuroraFrameInput,
        drawDistanceMeters: Float,
        cameraFar: Float,
        filter: PcRenderDebugFilter = PcRenderDebugFilter(),
    ): PcFilamentViewFogPlan {
        val enabled = filter.showFilamentViewFog && !auroraFrame.underwater && auroraFrame.fogDensity > 0.0005f
        if (!enabled) {
            return PcFilamentViewFogPlan(
                enabled = false,
                distance = 0f,
                cutOffDistance = Float.POSITIVE_INFINITY,
                maximumOpacity = 0f,
                density = 0f,
                height = 0f,
                heightFalloff = 0f,
                inScatteringStart = 0f,
                inScatteringSize = -1f,
                fogColorFromIbl = false,
                colorR = 0f,
                colorG = 0f,
                colorB = 0f,
            )
        }
        return PcFilamentViewFogPlan(
            enabled = true,
            distance = 36f,
            cutOffDistance = (drawDistanceMeters * 1.10f).coerceIn(64f, (cameraFar - 40f).coerceAtLeast(64f)),
            maximumOpacity = (auroraFrame.fogDensity * 14f).coerceIn(0.04f, 0.45f),
            density = (auroraFrame.fogDensity * 0.25f).coerceIn(0.0005f, 0.012f),
            // Filament View.FogOptions treats `height` as world Y; disable height falloff so
            // Z-up region movement along Y never saturates fog density.
            height = 0f,
            heightFalloff = 0f,
            inScatteringStart = 0f,
            inScatteringSize = -1f,
            // Never inject bright HDR IBL cubemap radiance into fog color.
            fogColorFromIbl = false,
            colorR = auroraFrame.fogHorizonColor.getOrElse(0) { 0.6f }.coerceIn(0f, 1f),
            colorG = auroraFrame.fogHorizonColor.getOrElse(1) { 0.7f }.coerceIn(0f, 1f),
            colorB = auroraFrame.fogHorizonColor.getOrElse(2) { 0.85f }.coerceIn(0f, 1f),
        )
    }

    /** Effective dynamic resolution enablement combining user graphics setting and diagnostic filter. */
    fun resolveDynamicResolutionEnabled(
        userEnabled: Boolean,
        filter: PcRenderDebugFilter = PcRenderDebugFilter(),
    ): Boolean = userEnabled && filter.enableDynamicResolution

    /** Bounded Filament god-ray strength that respects diagnostic isolation and avoids white-oval washout. */
    fun resolveGodRaysStrength(
        rawStrength: Float,
        showSky: Boolean,
        filter: PcRenderDebugFilter = PcRenderDebugFilter(),
    ): Float {
        if (!showSky || !filter.showSky || !filter.showGodRays || filter.isolatedLocalId != null) return 0f
        if (!rawStrength.isFinite() || rawStrength <= 0.005f) return 0f
        return (rawStrength * 0.65f).coerceIn(0f, MAX_FILAMENT_GOD_RAYS_STRENGTH)
    }

    /** Bounded Filament sky-aurora strength respecting live diagnostic toggles. */
    fun resolveSkyAuroraStrength(
        rawStrength: Float,
        showSky: Boolean,
        filter: PcRenderDebugFilter = PcRenderDebugFilter(),
    ): Float {
        if (!showSky || !filter.showSky || !filter.showSkyAurora || filter.isolatedLocalId != null) return 0f
        if (!rawStrength.isFinite() || rawStrength <= 0.005f) return 0f
        return rawStrength.coerceIn(0f, 1f)
    }
}
