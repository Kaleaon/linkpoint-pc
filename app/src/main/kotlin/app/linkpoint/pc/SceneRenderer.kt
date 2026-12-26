package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.SkyState
import app.linkpoint.core.env.Water
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.scene.GrassScene
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleScene
import app.linkpoint.core.scene.PrimMesh
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.PrimVolume
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.TerrainComposition
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL21
import org.lwjgl.opengl.GL30
import org.lwjgl.opengl.GL31
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The Milestone-3 OpenGL renderer. Everything here runs on the panel's render
 * thread with the GL context current; nothing here touches Swing or the
 * network. Scene data comes only from the core: [ViewerSession.scene] (the
 * simulator's objects), [ViewerSession.heightmap] (decoded LayerData),
 * [ViewerSession.environment] (EEP/Windlight light) and the core's own asset
 * fetchers, reached through the callbacks the panel wires up.
 *
 * Rendering truth for this slice: prims use the core's [PrimVolume] geometry
 * with per-face colours and textures from each object's TextureEntry; mesh
 * and sculpt objects use the core's decoded geometry once fetched (a plain
 * box stands in until then); avatars and trees are simple markers; terrain
 * is the real heightfield with the viewer's own composition blending of the
 * region's four detail textures.
 */
class SceneRenderer(
    private val textureRequest: (Uuid) -> Unit,
    private val texturePeek: (Uuid) -> TextureData?,
    private val textureUploaded: (Uuid) -> Unit,
    private val meshRequest: (Uuid, String) -> Unit,
    private val meshPeek: (Uuid, String) -> LlMesh.Decoded?,
    private val sculptRequest: (Uuid, Int) -> Unit,
    private val sculptPeek: (Uuid, Int) -> MeshFace?,
    private val onError: (String) -> Unit,
    /**
     * Object-media playback (design §6, Phase 5, mirror cycle 67): the
     * session's impl registry + frame queue, drained once per frame in
     * [frame]. Null in the SelfTest constructions (no GL context there)
     * and in any panel that does not wire media — the renderer then
     * draws every face diffuse-only, exactly as before.
     */
    private val mediaPlayback: MediaPlaybackSession? = null,
    /**
     * Killer Frost water prims (mirror cycle 85): the description fetch
     * the tracker offers — the panel wires it to
     * `session.requestObjectProperties`. Null in the SelfTest
     * constructions (no session there); the tracker then re-offers the
     * fetch every frame instead of dropping it.
     */
    private val waterPrimFetch: ((Uuid) -> Unit)? = null,
    /**
     * Non-fatal transient warnings (e.g. fallback sky sampling) routed
     * separately from fatal GL/shader errors so [View3DPanel] can
     * auto-clear them after consecutive healthy frames without tripping
     * the fatal render circuit breaker.
     */
    private val onWarning: (String) -> Unit = {},
    private val meshUploaded: (Uuid, String) -> Unit = { _, _ -> },
    private val sculptUploaded: (Uuid, Int) -> Unit = { _, _ -> },
    geometryBudgetBytes: Long = GpuGeometryStore.DEFAULT_BUDGET_BYTES,
    maxGeometryUploadsPerFrame: Int = DEFAULT_MAX_GEOMETRY_UPLOADS_PER_FRAME,
    private val environmentOverride: ((Double) -> EnvSample?)? = null,
) {
    // ---- GL resources (render thread only) ----
    private var vaoId = 0
    private var boneUbo = 0
    private var litProg = 0
    private var riggedLitProg = 0
    private var terrainProg = 0
    private var toneMapProg = 0
    private var shadowMaskedProg = 0
    private var shadowRiggedMaskedProg = 0
    private var particleProg = 0
    private var grassProg = 0
    private val litU = HashMap<String, Int>()
    private val riggedLitU = HashMap<String, Int>()
    private val terU = HashMap<String, Int>()
    private val toneMapU = HashMap<String, Int>()
    private val shadowMaskedU = HashMap<String, Int>()
    private val shadowRiggedMaskedU = HashMap<String, Int>()
    private val particleU = HashMap<String, Int>()
    private val grassU = HashMap<String, Int>()
    private var litPos = -1
    private var litNorm = -1
    private var litUv = -1
    private var riggedPos = -1
    private var riggedNorm = -1
    private var riggedUv = -1
    private var riggedJoints = -1
    private var riggedWeights = -1
    private var shadowPos = -1
    private var shadowUv = -1
    private var shadowRiggedPos = -1
    private var shadowRiggedUv = -1
    private var shadowRiggedJoints = -1
    private var shadowRiggedWeights = -1
    private var terPos = -1
    private var terNorm = -1
    private var terComp = -1
    private var whiteTex = 0
    private val geometryBudget: GeometryCacheBudget = PcRenderMemoryBudget.resolveGeometryBudget()
    private val primCache = BoundedGpuGeometryCache<PrimParams, GpuFace>(
        maxEntries = geometryBudget.primMaxEntries,
        maxEstimatedBytes = geometryBudget.primMaxBytes,
        estimateFaceBytes = { it.gpu.gpuBytes },
    )
    private val primDetailCache = HashMap<PrimParams, Int>()
    private val maxGeometryUploadsPerFrame = maxGeometryUploadsPerFrame.coerceAtLeast(1)
    private var geometryUploadsThisFrame = 0
    /**
     * Bounded frame-clock LRU store for uploaded mesh and sculpt VBOs/IBOs
     * (modeled on [GpuTextureStore], default 96 MiB aligned with WinUI
     * `kDefaultMaxGeometryPoolBytes`). Evicted entries delete their GL
     * buffers via [deleteMesh].
     */
    private val geometryStore = GpuGeometryStore<List<GpuFace>>(
        budgetBytes = geometryBudgetBytes,
    ) { faces ->
        for (face in faces) deleteMesh(face.gpu)
    }
    private val frameActiveFaces: MutableSet<GpuFace> =
        Collections.newSetFromMap(IdentityHashMap<GpuFace, Boolean>())
    private var lastRegionName: String? = null
    private val hdrFbo = HdrFramebuffer()
    private val shadowTarget = ShadowMapTarget()
    private val mirrorTarget = PlanarMirrorTarget()
    private val instancedEffects = PcInstancedEffectsGl()
    private val particleScene = ParticleScene()
    private val grassScene = GrassScene()
    private val avatarWorkspace = PcAvatarRigging.PoseWorkspace()
    private val bonePaletteScratch = FloatArray(PcAvatarRigging.MAX_GPU_BONES * 16)
    private val bonePaletteBuf: FloatBuffer = BufferUtils.createFloatBuffer(PcAvatarRigging.MAX_GPU_BONES * 16)
    private var currentLightViewProj: Mat4 = Mat4.identity()
    private var shadowPassActive: Boolean = false
    private var linearOutputActive: Boolean = false
    private var mirrorPassRendering: Boolean = false
    private var mirrorExcludeLocalId: Long = -1L
    private val planarMirrors = ArrayList<ResolvedPlanarMirror>()
    private var lastActiveMirrorLocalId: Long = -1L
    private var effectsFrameCounter: Long = 0L
    private var lastParticlesDrawn: Int = 0
    private var lastGrassBladesDrawn: Int = 0
    private var lastRiggedAvatarsDrawn: Int = 0
    @Volatile var hdrExposure: Float = PcGl33Pipeline.DEFAULT_HDR_EXPOSURE
    @Volatile var effectsPresetLevel: Int = 2
    /**
     * CPU-side sculpt faces for the water-prim feed (mirror cycle 106):
     * the trunk's 64-entry access-ordered `sculptFaceCache`, keyed
     * `"assetId:type"` — one [MeshFace] per sculpt-map asset+type (built
     * off the render thread by [SculptGeometryWorker]). The GL-side
     * [geometryStore] above holds uploaded faces; this one holds the CPU
     * faces the water plan triangulates, so the plan never waits on a GL
     * upload.
     */
    private val waterPrimSculptCacheLock = Any()
    private val waterPrimSculptCache = object : LinkedHashMap<String, List<MeshFace>>(WATER_PRIM_SCULPT_CACHE_MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MeshFace>>): Boolean =
            size > WATER_PRIM_SCULPT_CACHE_MAX_ENTRIES
    }
    /**
     * Synchronized bounded LRU cache of CPU parametric prim faces keyed by [PrimParams]
     * for [cpuFacesForPick], avoiding per-click `PrimVolume.build` rebuilds on the EDT.
     */
    private val cpuPrimFacesCacheLock = Any()
    private val cpuPrimFacesCache = object : LinkedHashMap<PrimParams, List<MeshFace>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PrimParams, List<MeshFace>>): Boolean =
            size > CPU_PRIM_FACES_CACHE_MAX_ENTRIES
    }
    /**
     * Uploaded fetched textures (design §6, mirror cycle 8; upgraded to
     * dynamic host-RAM budget in OpenGL 3.3 Core parity): every upload is
     * accounted by its exact mip-chain bytes and, past the host-resolved
     * budget (`64..1024 MiB`), the least-recently-used textures not used
     * this frame are evicted (GL handle deleted) before the new upload is
     * recorded. White / terrain-composition / layer-fallback textures are
     * renderer-owned and never enter this store.
     */
    private val texStore = GpuTextureStore(budgetBytes = geometryBudget.textureBudgetBytes) { glId ->
        GL11.glDeleteTextures(glId)
    }
    /** Reusable render-thread staging buffer for mip-level GL texture uploads. */
    private var uploadBuf: ByteBuffer? = null
    /**
     * Object-media textures (design §6, Phase 5 playback, mirror cycle
     * 67): the pure pixel registry ([MediaTextureRegistry]) plus the GL
     * handles it uploads into. The registry is the trunk `GpuTextures`
     * media half, split across the GL boundary (D-M67-4) — the pixels
     * live here, the handles live here too, and the face seam
     * ([mediaGlTextureForFace]) is what switches a face to its media
     * texture once a frame has landed.
     */
    private val mediaRegistry = MediaTextureRegistry()
    private val postProcess = PcPostProcessPipeline()

    /** True when the active GL context supports OpenGL 3.0+ post-processing FBOs. */
    val postProcessSupported: Boolean
        get() = postProcess.isSupported

    /** True when post-processing fell back to direct backbuffer rendering. */
    val postProcessFallbackActive: Boolean
        get() = postProcess.isFallbackActive
    private val mediaGlTex = HashMap<Uuid, Int>()
    private var terrainGpu: GpuMesh? = null
    private var terrainCompTex = 0
    private var terrainBuiltVersion = -1
    private var terrainRequestedVersion = -1
    private var terrainBuiltAt = 0L
    private var terrainDetailIds: List<Uuid> = emptyList()
    private val terrainBuilder = AsyncTerrainBuilder()
    private val layerFallbackTex = HashMap<Int, Int>()
    private var waterGpu: GpuMesh? = null
    private var glReady = false
    /** Whether the OpenGL shader programs initialized cleanly in [init]. */
    val isGlReady: Boolean get() = glReady
    private var useVao = false
    private val faceStateCache = FaceGlStateCache()
    private var meshVertexBuf: FloatBuffer? = null
    private var meshIndexBuf: IntBuffer? = null

    // ---- Reusable per-frame off-heap buffers, math scratch, and draw buckets ----
    private val lightPosBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS * 3)
    private val lightColBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS * 3)
    private val lightSizeBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS)
    private val lightFallBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS)
    private val lightSpotBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS)
    private val lightDirBuf: FloatBuffer = BufferUtils.createFloatBuffer(MAX_LOCAL_LIGHTS * 3)
    private val viewFrustum = ViewFrustum()
    private val scratchViewProj = FloatArray(16)
    private val scratchModel = FloatArray(16)
    private val scratchNormal = FloatArray(9)
    private val scratchHudItemModel = FloatArray(16)
    private val scratchHudCombined = FloatArray(16)
    private val scratchSunDirDouble = DoubleArray(3)
    private val scratchSunScreen = FloatArray(3)
    private class FaceTextureLookup(var texId: Int = 0, var hasAlpha: Boolean = false)
    private val scratchFaceTexLookup = FaceTextureLookup()

    // ---- scene snapshot ----
    private class Item(val obj: SimObject, val pos: Vec3, val rot: Quat)
    private var items: List<Item> = emptyList()
    private var itemsVersion = -1L
    private var cachedItemsByLocalId: Map<Long, Item> = emptyMap()
    private var cachedItemsByLocalIdVersion = Long.MIN_VALUE
    private var lastStatsFormattedAtMs = Long.MIN_VALUE

    // ---- Killer Frost water prims (mirror cycle 85) ----
    /**
     * The marker tracker + plan cache. The §4.3 draw step (hide marked
     * faces + draw water on the surface faces) reads the cache — built in
     * mirror cycle 87 ([drawWaterPrims] + the hide in [drawObjectFaces]). The feed runs every frame in
     * [refreshWaterPrimPlans], not inside the version-gated
     * [refreshItems]: a description arriving in `propertiesStore` does
     * not bump the scene version. Plan meshes are built at
     * [WATER_PRIM_PLAN_MESH_DETAIL] (16) — the detail the renderer
     * itself builds prim meshes at — so the plan matches what the
     * renderer draws (D-W5).
     */
    private val waterPrimTracker = WaterPrimTracker()
    private val waterPrimPlans = WaterPrimPlanCache()
    /**
     * Killer Frost water prims, draw half (mirror cycle 87): the footprint
     * geometry per marked prim, built in [refreshWaterPrimPlans] from the
     * same mesh the plan used, keyed by local id and pruned with the plans.
     * The draw ([drawWaterPrims]) uploads each footprint once and re-uploads
     * only when its positions change.
     */
    private val waterPrimFootprints = HashMap<Long, WaterPrimRender.SurfaceGeometry>()
    /** Uploaded footprint meshes, keyed by local id (render thread only). */
    private val waterPrimGpu = HashMap<Long, GpuMesh>()
    /** Last uploaded footprint positions per local id (change detection). */
    private val waterPrimGpuPositions = HashMap<Long, FloatArray>()
    /** Water prims drawn this frame (status line). */
    private var waterPrimDrawnCount = 0
    /**
     * Killer Frost water prims, reflections cubemap bind (mirror cycle
     * 91): the bind state for prim water — the bridge analogue of the
     * trunk `WaterPrimRenderer`'s `appliedEnvironmentMap` +
     * `bindEnvironmentMap()` (see [PcPrimWaterEnvBind]). The GL texture
     * id is the bridge handle; null = the analytic atmosphereColor
     * path. [waterPrimEnvMap] is the per-prim starting state: the
     * cubemap id each prim started bound with when its footprint was
     * uploaded (the create-after-bind rule), or null = analytic — the
     * sampler bind (F91-2, gated on the cubemap itself, F91-1) reads
     * this map at draw time.
     */
    private val primWaterEnvBind = PcPrimWaterEnvBind()
    private val waterPrimEnvMap = HashMap<Long, Int?>()
    /**
     * Reflections cubemap source (mirror cycle 93): the bridge analogue of
     * the trunk `ReflectionsManager` — owns the reflections cubemap GL
     * texture id, regenerated from the resolved sky when the fingerprint
     * moves (see [PcReflectionsManager]). Created once per renderer, like
     * the other sync state; its ids die with the GL context, so [init]
     * resets it on a context rebuild (D93-6).
     */
    private val reflectionsManager = PcReflectionsManager()
    /**
     * Reflections cubemap bind for region water (mirror cycle 93, C91-4):
     * the region-water bind state — the bridge analogue of the trunk
     * `EnvironmentRenderer.bindEnvironmentMap` (`uEnvironmentMap` +
     * `uUseEnvironmentMap` on water.mat). The same holder class as prim
     * water, one instance for the single region surface (not per prim);
     * [regionWaterEnvTextureId] is the recorded bind the status line
     * reads. The GL sampler bind that consumes it is F91-2, gated on the
     * lit program growing a cubemap sampler — until then this records the
     * decision without touching any program state, exactly as cycle 91 did
     * for prim water.
     */
    private val regionWaterEnvBind = PcPrimWaterEnvBind()
    private var regionWaterEnvTextureId: Int? = null
    /**
     * Screen-space refraction texture bind for prim water (mirror
     * cycle 118): the bind state for prim water — the bridge analogue
     * of the trunk `WaterPrimRenderer`'s `appliedRefractionMap` +
     * `bindRefractionMap()` (see [PcPrimWaterRefractionBind]). The GL
     * texture id is the bridge handle; null = the analytic fog-tint
     * path. [waterPrimRefractionMap] is the per-prim starting state:
     * the texture id each prim started bound with when its footprint
     * was uploaded (the create-after-bind rule), or null = analytic —
     * the sampler bind reads this map at draw time, beside the
     * cubemap map above.
     */
    private val primWaterRefractionBind = PcPrimWaterRefractionBind()
    private val waterPrimRefractionMap = HashMap<Long, Int?>()
    /**
     * Screen-space refraction texture bind for region water (mirror
     * cycle 118): the region-water bind state — the bridge analogue of
     * the trunk `EnvironmentRenderer.bindRefractionMap` (`uRefractionMap`
     * + `uUseRefraction` on water.mat). The same holder class shape as
     * prim water, one instance for the single region surface (not per
     * prim); [regionWaterRefractionTextureId] is the recorded bind and
     * [regionWaterRefractionEnabled] the trunk's `refractionMapEnabled`
     * flag. The sampler bind that consumes them is the GL half's job —
     * until it lands this records the decision without touching any
     * program state, exactly as cycle 91 did for the cubemap.
     */
    private val regionWaterRefractionBind = PcRegionWaterRefractionBind()
    private var regionWaterRefractionTextureId: Int? = null
    private var regionWaterRefractionEnabled: Boolean = false
    /**
     * Killer Frost water prims, underwater variant (mirror cycle 92): the
     * plan-time mesh per water prim, built in [refreshWaterPrimPlans] from
     * the same mesh the plan used, keyed by local id and pruned with the
     * plans. The draw ([drawWaterPrims]) evaluates
     * [WaterPrimRender.isEyeInsideVolume] against it every frame — the
     * bridge caches plans indefinitely, so a plan-time flag would go stale
     * as the camera moves (D92-3); the mesh is the plan-time mesh at feed
     * detail 16, so the parity test agrees with the plan by construction.
     * A moving prim still draws a stale mesh (C92-3) — the pre-existing
     * plan-cache limitation — but the flag uses the live item transform.
     */
    private val waterPrimMeshes = HashMap<Long, PrimMesh>()
    /**
     * Killer Frost water prims, underwater variant (mirror cycle 92): the
     * per-prim effective underwater state, updated every frame in the
     * footprint loop of [drawWaterPrims] — the bridge analogue of the
     * trunk `WaterPrimRenderer.Entry.underwater` + `pw.underwater`. The
     * wall loop reads it for the modified fog density, and the status
     * line counts it. Absent = not evaluated this frame (no footprint).
     */
    private val waterPrimUnderwater = HashMap<Long, Boolean>()
    /**
     * Killer Frost water prims, S/W/O renderer keys (mirror cycle 94):
     * the per-prim resolved wind + time scale, updated every frame in
     * the footprint loop of [drawWaterPrims] — the bridge analogue of
     * the trunk `WaterPrimRenderer`'s per-sync `WaterPrimWind.resolve`
     * + `scaledTime` call. The time scale S is applied live (uTime is
     * set from [PcWaterPrimWind.scaledTime] in the same loop); since
     * mirror cycle 95 the resolved wave directions ARE consumed live
     * too — the footprint loop uploads them as the lit program's
     * `uWaveDir1`/`uWaveDir2` uniforms and binds the prim's normal map,
     * so the shader's normal-map scroll moves with W/O (C94-1 CLOSED).
     * Since mirror cycle 96 the same loop uploads the turbulence as
     * `uTurbulence` (`p.turbulence ?: 0f` — T is not a wind key and does
     * not go through [PcWaterPrimWind]; D96-2), so the shader's small-wave
     * weights move with T.
     * Absent = not evaluated this frame (no footprint).
     */
    private val waterPrimWind = HashMap<Long, PcWaterPrimWind.Resolved>()
    /**
     * Killer Frost water prims, side walls (mirror cycle 88): the wall
     * geometry per marked finite-box prim, built in [refreshWaterPrimPlans]
     * from the same mesh the plan used, keyed by local id and pruned with
     * the plans. The draw ([drawWaterPrims], wall loop) uploads each wall set once
     * and re-uploads only when its positions change. Empty unless the plan
     * is a finite box — non-finite plans, pitched boxes and cylinders get
     * no walls.
     */
    private val waterPrimWalls = HashMap<Long, WaterPrimRender.WallGeometry>()
    /** Uploaded wall meshes, keyed by local id (render thread only). */
    private val waterPrimWallGpu = HashMap<Long, GpuMesh>()
    /** Last uploaded wall positions per local id (change detection). */
    private val waterPrimWallGpuPositions = HashMap<Long, FloatArray>()
    /** Finite-box wall sets drawn this frame (status line). */
    private var waterPrimWallsDrawnCount = 0
    /**
     * Refraction screen-sample pass (mirror cycle 117, Android
     * 9ec76b87 — the render-target pass scaffold): the bridge
     * equivalent of the trunk `WorldRenderer.refractionPass` — one
     * [PcRefractionPass] owned by this renderer, resized from [frame]
     * (the bridge's surfaceChanged analogue), rendered before the main
     * view in the mono path. Scaffold only: the pass has no GL target
     * yet ([PcRefractionPass.hasGlTarget] is false), so it renders
     * nothing and no pixel changes from this field alone. The texture
     * is consumed by the lit program since mirror cycle 118 (the
     * refraction block, gated on `uUseRefraction` — see
     * [litShaderHasWaterRefraction]), but the gate stays 0 until the
     * GL half creates a real target.
     */
    private val refractionPass = PcRefractionPass()
    /**
     * Per-eye refraction passes (mirror cycle 119, Android e5839404):
     * the bridge equivalent of the trunk `WorldRenderer`'s
     * `refractionPassLeft` / `refractionPassRight` — one
     * [PcRefractionPass] per eye of the stereoscopic preview, each
     * rendering the behind-water scene from its eye's pose into its
     * own target at half the eye viewport, so the water in each half
     * samples the scene from its own eye instead of the last
     * mono-pass texture. Same class and lifecycle as the mono pass
     * (the trunk shares the mono pass's scene and camera — the pass
     * reads whatever pose the shared camera holds when it renders;
     * the bridge passes are pure models with no scene/camera, so the
     * sharing is vacuous here and the lifecycle is what is mirrored).
     * Resized in [frame] to the eye viewports (width/2 and
     * width-width/2), rendered + bound per eye through the seams
     * below, destroyed with the mono pass when the GL half wires
     * teardown. The cubemap capture has no per-eye pass and keeps
     * sampling the mono texture. No GL target yet
     * ([PcRefractionPass.hasGlTarget] is false), so they render
     * nothing and no pixel changes from these fields alone. The
     * WinUI 3 stereo half is spec-only (see
     * [PcStereoRefractionBind]) — the bridge `frame()` stays mono
     * and no second stereo path is built here.
     */
    private val refractionPassLeft = PcRefractionPass()
    private val refractionPassRight = PcRefractionPass()
    /**
     * Per-eye bind state (mirror cycle 119): the decision half of
     * the stereo-branch binds — which eye (if any) is bound and
     * whether stereo ran since the last mono restore. The renderer
     * applies its decisions through [bindWaterRefractionMap].
     */
    private val stereoRefractionBind = PcStereoRefractionBind()
    /**
     * Killer Frost water prims, displacer cuts (mirror cycle 89): the
     * cut geometry per displacer prim, built in [refreshWaterPrimPlans]
     * from the same mesh the plan used, keyed by local id and pruned
     * with the plans. The draws ([drawWater] for the region, the
     * footprint loop in [drawWaterPrims] per prim) filter it per water
     * level ([WaterPrimRender.cutsForLevel]) and pack it into the
     * shader slots ([applyDisplacerUniforms]). Empty unless the plan is
     * a Displacer — sculpt displacers get no cut (T89-5).
     */
    private val waterPrimDisplacerCuts = HashMap<Long, WaterPrimRender.DisplacerCutGeometry>()

    // ---- HUD attachments (HUD contract §§2–4) ----
    /**
     * The "Show HUD Attachments" master switch (contract §7), applied
     * from AppConfig by the panel at login and on toggle. OFF ⇒
     * [frame] runs no overlay pass and [handleHudPress] never
     * hit-tests — taps pass to the world untouched.
     */
    @Volatile var showHudAttachments: Boolean = true
    /** The one displayed HUD's pan/zoom state (contract §3). */
    val hudDisplay = HudDisplayState()
    /** Own-agent HUD linkset members, split out of the world draw list by [refreshItems] on `renderThread`. */
    private var hudItems: List<Item> = emptyList()
    /** Own-agent HUD linkset root local ids currently worn. */
    private var hudRootIds: Set<Long> = emptySet()
    /** Attach point per HUD root local id — feeds anchor placement and §6 touch conversion on `renderThread`. */
    private var hudPointByRoot: Map<Long, app.linkpoint.core.scene.AttachmentPoint> = emptyMap()
    /** Ordered selectable (non-'#') worn HUD candidates for UI switcher controls. */
    @Volatile private var hudCandidatesSnapshot: List<Hud.HudCandidate> = emptyList()

    /**
     * Immutable compiled HUD layout snapshot built on `renderThread` and
     * published atomically via [hudLayoutSnapshot] for lock-free reads from
     * `drawHudOverlay`, `handleHudPress`, `hudA11yNodes`, and `activateHudA11yPrim`.
     */
    private data class HudLayoutSnapshot(
        val itemsVersion: Long,
        val stateRevision: Long,
        val viewportW: Int,
        val viewportH: Int,
        val showHudAttachments: Boolean,
        val layers: List<HudPicker.HudPickLayer>,
        val itemById: Map<Long, Item>,
    ) {
        companion object {
            val EMPTY = HudLayoutSnapshot(
                itemsVersion = -1L,
                stateRevision = -1L,
                viewportW = 0,
                viewportH = 0,
                showHudAttachments = false,
                layers = emptyList(),
                itemById = emptyMap(),
            )
        }
    }

    @Volatile private var hudLayoutSnapshot: HudLayoutSnapshot = HudLayoutSnapshot.EMPTY
    internal var hudLayoutBuildCount: Int = 0
        private set

    /** Currently worn selectable (non-'#') HUDs in deterministic attachment order. */
    fun wornHudCandidates(): List<Hud.HudCandidate> = hudCandidatesSnapshot
    private var skippedByCap = 0
    private var skippedParticles = 0
    private var skippedGrass = 0
    private var skippedHidden = 0

    /**
     * Punctual lights (design §6, E-3): the shell-side registry — the
     * session's `SimObject` equivalent for lights, since the base core
     * decodes no 0x20/0x40 payloads (see PunctualLights.kt). Empty until
     * the base export lands; [ingestLight] is the entry point that feed
     * will call. The renderer selects from it every frame.
     */
    val lightStore = PunctualLightStore()
    /**
     * Fade hysteresis (E-3, mirror cycle 12): the viewer's
     * `calcNearbyLights` UPDATE/FIND/INSERT + `setupHWLights` fade tick,
     * over the store's candidates. One fader per renderer (a fresh
     * renderer is built per login, so the fade clock never survives a
     * logout). [lastFrameNs] supplies the frame interval
     * (`gFrameIntervalSeconds` analogue); the first frame uses 1/60 s.
     */
    private val lightFader = NearbyLightFader()
    private var lastFrameNs = -1L
    /** Seconds since the first frame (nanoTime clock) — the wake time for the displacer cut (T89-6). */
    private var frameStartNs = -1L
    private var frameTimeSec = 0f
    /**
     * Viewport size of the current frame (mirror cycle 118): the
     * screen-UV denominator for the refraction block
     * (`gl_FragCoord.xy / uViewportSize`), stored in [frame] where
     * `glViewport` runs (the `frameTimeSec` pattern — the water draws
     * are the only consumers, and they read these fields, not a
     * parameter, so the call sites stay unchanged).
     */
    private var lastViewportWidth = 0
    private var lastViewportHeight = 0
    private var currentPunctual: List<FadedNearbyLight> = emptyList()
    /**
     * Analytic amblit bind (design §6, E-6 remainder, mirror cycle 59):
     * the per-frame `Amblit.resolveBind` result for the current environment
     * sample, resolved in [frame] right after the ambient split and bound
     * in [setLitLighting] — the bridge's `Materials.reamblit` equivalent.
     * The trunk resolves on the ~1/s environment cadence
     * (`WorldRenderer.syncEnvironment`, after `materials.relight`); the
     * bridge's environment sync IS per-frame (it samples + binds `uAmbient`
     * every frame), so the bind resolves per frame from the SAME sample
     * that feeds `uAmbient` — one resolver, so the additive and the IBL
     * intensity can never disagree about the mix. Default is the material
     * default (grey 0, weight 0 — the additive vanishes) until the first
     * resolve, exactly as a trunk instance created between syncs. The
     * probe scale is [Amblit.PROBE_AMBIANCE_AUTO_ADJUST] (1.0) until the
     * base lands `Sky.reflectionProbeAmbiance` — never a faked base value.
     */
    private var currentAmblitBind: Amblit.AmblitBind = Amblit.AmblitBind(0.0, 0.0, 1.0)
    private var lightObjects = 0
    /**
     * Filament light-entity sync (E-3 renderer remainder, mirror cycle
     * 19): the [FilamentLightSync] reconcile model, run in spec-only
     * mode here (no backend — the bridge has no Filament engine). The
     * WinUI 3 Filament shell drives the same model with a real backend.
     * Cadence is the scene-version / 500 ms cadence
     * ([syncFilamentLights]); the fade tick stays per-frame in the
     * fader above, and this sync receives the frame's visibility map.
     */
    private val filamentLightSync = FilamentLightSync()
    private var lastFilamentSyncVersion = -1L
    private var lastFilamentSyncNs = 0L

    /** Filament light entities currently held by the sync model (0 in spec-only mode until the base export lands). */
    val filamentLightCount: Int get() = filamentLightSync.lightCount

    /**
     * Feed one object's decoded light blocks into the store (see
     * PunctualLights.kt). [scale] is the prim's scale — the projector
     * uses the object's own scale (the viewer's `setupSpotLight`
     * reading); the base E-3 port passes it at ingest, unit scale
     * until then.
     */
    fun ingestLight(
        localId: Long, position: Vec3, lightPayload: ByteArray?, imagePayload: ByteArray? = null,
        rotation: Quat = Quat.IDENTITY, scale: Vec3 = Vec3(1f, 1f, 1f),
    ) = lightStore.ingest(localId, position, lightPayload, imagePayload, rotation = rotation, scale = scale)

    /**
     * Drop one light entirely — its object was killed, or its update
     * carried no PARAMS_LIGHT block. Forgets the fade entry too (the
     * shell analogue of the viewer's LIGHT-state drop in UPDATE).
     */
    fun removeLight(localId: Long) {
        lightStore.remove(localId)
        lightFader.forget(localId)
        filamentLightSync.forget(localId)
    }

    /** Drop every light and reset the fade clock (logout / region change). */
    fun clearLights() {
        lightStore.clear()
        lightFader.reset()
        filamentLightSync.teardown()
        lastProjectorTextures = emptySet()
        lastBoundProjector = null
        lastBoundProjectorTexture = null
    }

    /**
     * Filament light-entity sync (E-3 renderer remainder, mirror cycle
     * 19; spot shadows, mirror cycle 25): the Android trunk's
     * `syncLights` reconcile, on the scene-version / 500 ms cadence —
     * the same cadence as `syncObjects`, not the per-frame fade tick.
     * Runs only when the scene version moved since the last sync or
     * 500 ms elapsed, so a static scene costs one reconcile per half
     * second, not one per frame. Resolves the frame's faded lights
     * ([currentPunctual], visibility already applied by the fader) to
     * Filament specs, selects the ≤ 2 spot shadow winners by
     * projected pixel area ([selectSpotShadowLights], gated on
     * [shadowDetail] ≥ 2 — the camera forward axis is the lookAt
     * direction, target − eye, the trunk's `camAt`), and reconciles
     * the held entities; spec-only in the bridge (the sync model
     * tracks applied specs, no backend). The winners are published
     * in [lastSpotShadowWinners] for the status line. Projector
     * prefetch (design §6, E-3 material pass, mirror cycle 29): each
     * textured spot's projection texture is looked up in the eviction
     * store ([prefetchProjectorTextures]) — residency only, null
     * while downloading/failed, retried next sync — and the resident
     * set is published in [lastProjectorTextures] for the status
     * line. The bound projector IS resolved here (design §6, E-3
     * material pass, mirror cycle 31): the prim scale now rides the
     * scale-carrying light store ([ingestLight] takes it) and the
     * fetched widths ride [GpuTextureStore] (remembered at upload).
     * The FIRST textured spot in selection order whose texture is
     * resident becomes the bound projector ([selectBoundProjector]);
     * its entity is suppressed (the light IS the material-side
     * `postLighting` term) and it is excluded from the spot shadow
     * slots. The store is empty until the base E-3 port lands, so
     * this is a no-op that still proves the cadence gate.
     */
    private fun syncFilamentLights(camera: OrbitCamera) {
        val nowNs = System.nanoTime()
        if (itemsVersion == lastFilamentSyncVersion && nowNs - lastFilamentSyncNs < 500_000_000L) return
        lastFilamentSyncVersion = itemsVersion
        lastFilamentSyncNs = nowNs
        val specs = resolveFilamentLights(
            currentPunctual.map {
                NearbyLight(it.localId, it.position, it.params, it.distance, it.image, it.rotation, it.scale)
            },
        )
        // Projector prefetch (design §6, E-3 material pass, mirror
        // cycle 29): residency only — a missing texture is absent
        // from the set and retried next sync, never an error.
        lastProjectorTextures = prefetchProjectorTextures(specs) { texStore.get(it) }
        // The bound projector (design §6, E-3 material pass, mirror
        // cycle 31): the FIRST textured spot in selection order
        // (closest-first) whose projection texture is resident — the
        // fetched widths come from the eviction store, which remembers
        // them at upload; a width-less entry counts as not resident.
        // Its Filament entity is suppressed below — the light IS the
        // material-side `postLighting` term — and it is excluded from
        // the spot shadow slots (no shadow map exists for a suppressed
        // entity, and the next spots still win shadows). Published for
        // the status line + the per-frame `setProjector` bind; null
        // when no textured spot is resident.
        val residentWidths = HashMap<Uuid, Int>()
        for (tex in lastProjectorTextures) texStore.width(tex)?.let { residentWidths[tex] = it }
        val fadedById = currentPunctual.associateBy { it.localId }
        val projectorCandidates = specs.mapNotNull { spec ->
            val faded = fadedById[spec.localId] ?: return@mapNotNull null
            val image = faded.image ?: return@mapNotNull null
            if (!spec.isSpot || spec.projectionTexture == null) null
            else ProjectorCandidate(spec, image, faded.rotation, faded.scale)
        }
        val boundProjector = selectBoundProjector(projectorCandidates) { residentWidths[it] }
        lastBoundProjector = boundProjector
        lastBoundProjectorTexture = boundProjector?.texture
        // Spot shadow slots (design §6, E-3 spot shadows): the ≤ 2
        // winning spots by projected pixel area, gated on shadowDetail
        // ≥ 2. The camera forward axis is the lookAt direction
        // (target − eye), the trunk's camAt. The bound projector is
        // excluded — see above.
        val eye = camera.eye()
        val camAt = (camera.target - eye).normalized()
        val shadowWinners = selectSpotShadowLights(
            specs.filter { it.localId != boundProjector?.localId }, eye, camAt, shadowDetail)
        lastSpotShadowWinners = shadowWinners
        // The entity sync excludes the bound projector too — leaving
        // it out of the spec list makes the stale sweep destroy any
        // entity it held, so the term is the light, not an addition.
        filamentLightSync.sync(
            specs.filter { it.localId != boundProjector?.localId },
            currentPunctual.associate { it.localId to it.visibility }, shadowWinners)
    }

    /**
     * Sun shadow-map sync (design §6, E-7 sun shadows, mirror cycle 39):
     * the Android trunk's `WorldRenderer.syncSunShadows`, on the bridge.
     * Resolves the viewer's 4-split CSM for the current camera basis and
     * light direction ([resolveSunShadowOptions], camera planes as the
     * near/far inputs — [SUN_CAMERA_NEAR] / `LIGHT_FAR_CLIP` /
     * [SUN_CAMERA_FAR]) and feeds it to [sunShadowSync], which applies
     * the options only past the [SUN_SPLIT_APPLY_EPSILON] hysteresis
     * gate and flips the caster toggle only on a detail change — the
     * trunk's in-place `setShadowOptions` / `setShadowCaster` model
     * (Filament 1.81), with no entity rebuild. The moon needs nothing
     * extra: [sunTravels] is the direction the E-1 scene light travels,
     * which already follows sun/moon/black, so the same CSM serves the
     * moon at night. Called every frame from [frame] — the resolver is
     * pure math, and the sync holder is what keeps the published values
     * from churning as the camera orbits. Spec-only in the bridge (the
     * sun is a shader uniform here, not a Filament entity); the applied
     * options + caster land in [lastSunShadowOptions] /
     * [lastSunShadowCaster] for the status line, and the WinUI 3 shell
     * applies them to the light instance (see SunShadow.kt).
     */
    private fun syncSunShadows(camera: OrbitCamera, sunTravels: Vec3, width: Int, height: Int) {
        val (up, left) = sunShadowCameraBasis(camera)
        val options = resolveSunShadowOptions(
            width, height, SUN_CAMERA_NEAR, LIGHT_FAR_CLIP, SUN_CAMERA_FAR,
            SHADOW_SPLIT_EXPONENT_DEFAULT, sunTravels, up, left,
        )
        val result = sunShadowSync.sync(options, sunShadowsEnabled(shadowDetail))
        lastSunShadowOptions = result.appliedOptions
        lastSunShadowCaster = result.appliedCaster
    }

    /**
     * Glow / bloom sync (design §6, E-5 glow/bloom, mirror cycle 45,
     * re-resolved by mirror cycle 369): the Android trunk's
     * `WorldRenderer.syncGlow`, on the bridge. Cycle 369 resolves the
     * Filament post-process PLAN first ([PcFilamentRenderPolicy.
     * resolvePostProcess]: bloom × 0.35, cap 0.28, 3 levels, highlight
     * clamp 4.0, LINEAR tone mapping; off → post-processing off) and
     * maps the plan back into the [GlowBloomOptions] [glowSync] gates
     * — the trunk's applied-options gate, with no entity rebuild. The
     * post-processing gate rides with the plan: post-processing is on
     * iff bloom is on (bloom only runs inside the post chain — the
     * viewer's `sRenderGlow` gate, `pipeline.cpp:7370`), and the tone
     * mapping is LINEAR while it is on, so the display-ready in-shader
     * colour is not tone-mapped twice. BEHAVIOUR CHANGE (the Android
     * 853f4c00 change itself, mirrored): the applied bloom is now
     * strength 0.11375 (0.325 × 0.35), resolution 384, 3 levels — not
     * the old 0.325 / 512 / 4 levels. Called every frame from [frame]
     * — the resolver is pure math, and the sync holder is what keeps
     * the published values from churning. Spec-only in the bridge (no
     * Filament backend, no `uGlow` additive — K-M45-1); the applied
     * plan + options + post-processing state land in
     * [lastFilamentPostProcessPlan] / [lastGlowBloomOptions] /
     * [lastGlowPostProcessing] for the status line, and the WinUI 3
     * shell applies them to the view (see Glow.kt).
     */
    private fun syncGlow() {
        val plan = PcFilamentRenderPolicy.resolvePostProcess(
            glowOn = glowOn,
            settingsBloomStrength = GlowSettings().strength,
            auroraFrame = auroraFrameInput,
            filter = renderDebugFilter,
        )
        lastFilamentPostProcessPlan = plan
        val options = GlowBloomOptions(
            enabled = plan.bloomEnabled,
            strength = plan.bloomStrength,
            resolution = plan.bloomResolution,
            levels = plan.bloomLevels,
            threshold = plan.bloomThreshold,
            blendAdditive = plan.bloomAdditive,
        )
        val result = glowSync.sync(options)
        lastGlowBloomOptions = result.appliedOptions
        lastGlowPostProcessing = result.postProcessingOn
    }

    /**
     * Filament view-fog plan sync (mirror cycle 369): the trunk's
     * `WorldRenderer.syncAuroraFog`, on the bridge. Resolves the
     * `View.FogOptions` plan from the aurora frame input (null until
     * the aurora work lands a frame — then the plan is the disabled
     * plan, exactly the trunk's default-OFF behaviour) and publishes
     * it in [lastFilamentViewFogPlan] for the status line. Spec-only
     * in the bridge: the bridge has no `View.FogOptions` equivalent
     * (its fog lives in the Z-up water shaders — see WaterFog.kt), so
     * the plan is published state, never applied to a GL call; the
     * WinUI 3 shell applies it to the Filament view when the
     * diagnostic opt-in is on. Called every frame from [frame],
     * beside [syncGlow].
     */
    private fun syncFilamentViewFog() {
        lastFilamentViewFogPlan = PcFilamentRenderPolicy.resolveViewFog(
            auroraFrame = auroraFrameInput ?: PcAuroraFrameInput(),
            drawDistanceMeters = drawDistance.toFloat(),
            cameraFar = FAR_CLIP,
            filter = renderDebugFilter,
        )
    }

    /** Textures currently held in the eviction store (0 until the first upload). */
    val textureCount: Int get() = texStore.textureCount
    /** Media textures currently held (GL handles), for diagnostics. */
    val mediaTextureCount: Int get() = mediaGlTex.size
    /** Exact GPU bytes currently held (sum of the uploaded mip chains). */
    val textureBytesUsed: Long get() = texStore.textureBytesUsed
    /** Uploaded mesh and sculpt entries currently held in [geometryStore]. */
    val geometryCount: Int get() = geometryStore.entryCount
    /** Exact GPU VBO + IBO bytes currently held in [geometryStore]. */
    val geometryBytesUsed: Long get() = geometryStore.bytesUsed
    /** Tunable GPU geometry pool budget in bytes. */
    var geometryBudgetBytes: Long
        get() = geometryStore.budgetBytes
        set(value) {
            geometryStore.budgetBytes = value
        }

    internal fun tryClaimGeometryUploadSlot(): Boolean {
        if (geometryUploadsThisFrame >= maxGeometryUploadsPerFrame) return false
        geometryUploadsThisFrame++
        return true
    }

    internal fun beginGeometryFrameForTest() {
        geometryStore.beginFrame()
        geometryUploadsThisFrame = 0
    }

    /** Lights currently held in the store (0 until the base export lands). */
    val punctualLightCount: Int get() = lightStore.count()

    /**
     * Selftest hooks: the lit fragment shader declares the E-3 punctual
     * uniforms, and no cutoff uniform (cutoff has no renderer caller).
     * The companion holding the shader strings is private, so the checks
     * live here instead of in SelfTest. The no-cutoff check looks for the
     * uniform NAME `uCutoff`, not the bare word — the shader's own comment
     * names the cutoff to record why it is absent.
     */
    fun litShaderHasPunctualUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform int uLightCount") &&
            LIT_FRAGMENT.contains("uniform vec3 uLightPos[6]") &&
            LIT_FRAGMENT.contains("uniform vec3 uLightColor[6]") &&
            LIT_FRAGMENT.contains("uniform float uLightSize[6]") &&
            LIT_FRAGMENT.contains("uniform float uLightFalloff[6]") &&
            LIT_FRAGMENT.contains("uniform float uLightSpot[6]") &&
            LIT_FRAGMENT.contains("uniform vec3 uLightSpotDir[6]") &&
            LIT_UNIFORMS.contains("uLightCount") &&
            LIT_UNIFORMS.contains("uLightPos[0]") &&
            TERRAIN_FRAGMENT.contains("uniform int uLightCount") &&
            TERRAIN_FRAGMENT.contains("uniform vec3 uLightSpotDir[6]") &&
            TERRAIN_UNIFORMS.contains("uLightCount") &&
            TERRAIN_UNIFORMS.contains("uLightSpotDir[0]")

    fun litShaderHasNoCutoff(): Boolean =
        !LIT_FRAGMENT.contains("uCutoff") && !TERRAIN_FRAGMENT.contains("uCutoff")

    /**
     * Selftest hooks: the lit fragment shader declares the E-3 material-pass
     * projector uniforms, and the uniform map carries them (the bound
     * projector's frustum + texture for the `postLighting` term).
     */
    fun litShaderHasProjectorUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform float uUseProjector") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjOrigin") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjAxis") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjRight") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjUp") &&
            LIT_FRAGMENT.contains("uniform float uProjTanHalfFov") &&
            LIT_FRAGMENT.contains("uniform float uProjAspect") &&
            LIT_FRAGMENT.contains("uniform float uProjNear") &&
            LIT_FRAGMENT.contains("uniform float uProjRange") &&
            LIT_FRAGMENT.contains("uniform float uProjFocus") &&
            LIT_FRAGMENT.contains("uniform float uProjAmbiance") &&
            LIT_FRAGMENT.contains("uniform float uProjLod") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjColor") &&
            LIT_FRAGMENT.contains("uniform float uProjFalloff") &&
            LIT_FRAGMENT.contains("uniform float uProjSize") &&
            LIT_FRAGMENT.contains("uniform vec3 uProjCenter") &&
            LIT_FRAGMENT.contains("uniform float uProjShadow") &&
            LIT_FRAGMENT.contains("uniform sampler2D uProjMap") &&
            LIT_UNIFORMS.contains("uUseProjector") &&
            LIT_UNIFORMS.contains("uProjOrigin") &&
            LIT_UNIFORMS.contains("uProjMap")

    /**
     * Selftest hook: the lit fragment shader carries the E-3 material-pass
     * `postLighting` term (design §6, mirror cycle 31) — the gate, the
     * clip + cone test, the focus ramp, the diffuse edge fade, the x3.25
     * diffuse + ambiance, the 1.0 shadow factor, and the `col +=` add
     * after the lit BRDF. Plus the two deliberate bridge deviations from
     * the Android Filament term: the sample uses the GLSL ES 1.00
     * `texture2D` lod-bias form (no absolute-lod fetch in this shader
     * version) and no sRGB-to-linear decode on the projector samples (the
     * bridge samples every texture raw — no linear pipeline; the E-4 fog
     * colour is the one decoded value, pinned in
     * [litShaderHasWaterFogTerm]). The companion holding the shader
     * strings is private, so the pins live here instead of in SelfTest.
     */
    fun litShaderHasProjectorTerm(): Boolean =
        LIT_FRAGMENT.contains("if (uUseProjector > 0.5) {") &&
            LIT_FRAGMENT.contains("if (projCenterDist < uProjSize && projZ >= uProjNear) {") &&
            LIT_FRAGMENT.contains("if (all(greaterThan(projTc, vec2(0.0))) && all(lessThan(projTc, vec2(1.0)))) {") &&
            LIT_FRAGMENT.contains("float projLdist = dot(projPos - uProjCenter, uProjAxis);") &&
            LIT_FRAGMENT.contains("float projDiff = clamp((projLdist - uProjFocus) / uProjRange, 0.0, 1.0);") &&
            LIT_FRAGMENT.contains("float projLod = projDiff * uProjLod;") &&
            LIT_FRAGMENT.contains("vec4 projPlcol = texture(uProjMap, projTc, projLod);") &&
            LIT_FRAGMENT.contains("float projEdgeFade = projEdge > 0.0 ? clamp(projDmin / projEdge, 0.0, 1.0) : 1.0;") &&
            LIT_FRAGMENT.contains("vec3 projDlit = uProjColor * projPlcol.rgb * projPlcol.a * projEdgeFade;") &&
            LIT_FRAGMENT.contains("vec3 projDiffuse = projDlit * 3.25 * projDistAtten * uProjShadow") &&
            LIT_FRAGMENT.contains("vec4 projAmbTex = texture(uProjMap, projTc, uProjLod);") &&
            LIT_FRAGMENT.contains("vec3 projAmb = projAmbDa * uProjColor * projAmbRgb * 3.25") &&
            LIT_FRAGMENT.contains("col += projDiffuse + projAmb;") &&
            !LIT_FRAGMENT.contains("textureLod") &&
            !LIT_FRAGMENT.contains("srgbToLinear(projPlcol") &&
            !LIT_FRAGMENT.contains("srgbToLinear(projAmbTex")

    /**
     * The analytic amblit uniforms (design §6, E-6 remainder, mirror
     * cycle 59): the three per-frame uniforms the `resolveBind` bind
     * carries — grey (LINEAR), light direction, and the PRECOMPUTED mix
     * weight `1 − s` (0 at the default probe scale). No
     * `uAmblitProbeScale` may exist: the CPU resolver owns the mix, so
     * the shader stays dumb — the same rule the trunk's
     * AmblitMaterialTest pins on `prim_lit.mat` / `prim_lit_mask.mat`.
     */
    fun litShaderHasAmblitUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform float uAmblitGrey") &&
            LIT_FRAGMENT.contains("uniform vec3 uAmblitLightDir") &&
            LIT_FRAGMENT.contains("uniform float uAmblitWeight") &&
            LIT_UNIFORMS.contains("uAmblitGrey") &&
            LIT_UNIFORMS.contains("uAmblitLightDir") &&
            LIT_UNIFORMS.contains("uAmblitWeight") &&
            !LIT_FRAGMENT.contains("uAmblitProbeScale")

    /**
     * The analytic amblit term (design §6, E-6 remainder, mirror cycle
     * 59): the Lambertian forward analogue (`baseColor/π`) with the
     * viewer's `ambientLighting(norm, light_dir)` normal factor,
     * ACCUMULATED into `col` AFTER the projector term
     * (`col += projDiffuse + projAmb;`) and BEFORE the water fog — the
     * pinned bridge order is projector → amblit → water fog → haze. The
     * linear term is added to the linearised `col` and re-encoded (the
     * §4 decision (b) — the waterFog gamma-pair pattern), gated on the
     * weight so the default sky (weight 0) renders bit-identical to
     * before. NOT emissive (the block never mentions `uEmissive`) and
     * NOT `ambientOcclusion` (that already carries the ORM occlusion).
     */
    fun litShaderHasAmblitTerm(): Boolean {
        val projector = LIT_FRAGMENT.indexOf("col += projDiffuse + projAmb;")
        val amblit = LIT_FRAGMENT.indexOf("col = pow(colLin + amblitTerm, vec3(1.0 / 2.2));")
        val fog = LIT_FRAGMENT.indexOf("col = waterFog(col, vWorld);")
        if (projector < 0 || amblit < 0 || fog < 0) return false
        if (!(amblit > projector && amblit < fog)) return false
        val block = LIT_FRAGMENT.substring(projector, amblit)
        // The NOT-emissive / NOT-ambientOcclusion checks run on the CODE
        // only (from the weight gate to the accumulation): the comment
        // above the gate names both slots in prose, so a whole-block
        // contains() would trip on its own words.
        val gate = LIT_FRAGMENT.indexOf("if (uAmblitWeight > 0.0) {")
        if (gate < 0 || gate < projector) return false
        val code = LIT_FRAGMENT.substring(gate, amblit)
        return block.contains("if (uAmblitWeight > 0.0) {") &&
            block.contains("float amblitDot = min(abs(dot(n, uAmblitLightDir)), 1.0) * 0.5;") &&
            block.contains("float amblitFactor = 1.0 - amblitDot * amblitDot;") &&
            block.contains("vec3 amblitBaseLin = pow(base.rgb, vec3(2.2));") &&
            block.contains("vec3 amblitTerm = uAmblitGrey * amblitFactor * uAmblitWeight * (amblitBaseLin / 3.14159265);") &&
            block.contains("vec3 colLin = pow(col, vec3(2.2));") &&
            !code.contains("uEmissive") && !code.contains("ambientOcclusion")
    }

    /**
     * Selftest hooks: the lit fragment shader declares the E-4 water-fog
     * uniforms, and the uniform map carries them (the per-frame refog
     * parameters + the per-pass gate).
     */
    fun litShaderHasWaterFogUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform float uUseWaterFog") &&
            LIT_FRAGMENT.contains("uniform vec3 uWaterFogColor") &&
            LIT_FRAGMENT.contains("uniform float uWaterFogDensity") &&
            LIT_FRAGMENT.contains("uniform float uWaterFogKS") &&
            LIT_FRAGMENT.contains("uniform float uWaterHeight") &&
            LIT_UNIFORMS.contains("uUseWaterFog") &&
            LIT_UNIFORMS.contains("uWaterFogColor") &&
            LIT_UNIFORMS.contains("uWaterFogDensity") &&
            LIT_UNIFORMS.contains("uWaterFogKS") &&
            LIT_UNIFORMS.contains("uWaterHeight")

    /**
     * Selftest hook: the lit fragment shader carries the E-4 water-fog term
     * (design §6, mirror cycle 32) — the gate, the early return above the
     * plane, the ray–plane entry, the D/L fog math, the 2.2 gamma pair, and
     * the `col = waterFog(col, vWorld)` call after the projector term. The
     * sRGB decode discipline (the trunk's UnlitSrgbTest narrowing): exactly
     * one srgbToLinear definition and exactly one call, on uWaterFogColor —
     * the projector samples stay raw. The fog line carries the V
     * volumetric modulation since mirror cycle 111 (Android 09a2beda):
     * `* (1.0 + uVolumetric * volumetric)` — V = 0 is the old line
     * exactly, so the old line must be gone (see
     * [litShaderHasWaterVolumetric] for the full V contract).
     */
    fun litShaderHasWaterFogTerm(): Boolean =
        LIT_FRAGMENT.contains("if (uUseWaterFog > 0.5) {") &&
            LIT_FRAGMENT.contains("col = waterFog(col, vWorld);") &&
            LIT_FRAGMENT.contains("if (fragPos.z > uWaterHeight) return color;") &&
            LIT_FRAGMENT.contains("float t = (uWaterHeight - eyePos.z) / min(view.z, -1e-6);") &&
            LIT_FRAGMENT.contains("float L = pow(min(t1 / t2 * t3, 1.0), 1.0 / 1.7);") &&
            LIT_FRAGMENT.contains("float D = pow(0.98, l * kd);") &&
            LIT_FRAGMENT.contains("vec3 lin = pow(color, vec3(2.2));") &&
            LIT_FRAGMENT.contains("lin = lin * D + srgbToLinear(uWaterFogColor) * L * (1.0 + uVolumetric * volumetric);") &&
            LIT_FRAGMENT.contains("return pow(lin, vec3(1.0 / 2.2));") &&
            countOccurrences(LIT_FRAGMENT, "vec3 srgbToLinear(vec3 c) {") == 1 &&
            countOccurrences(LIT_FRAGMENT, "srgbToLinear(uWaterFogColor)") == 1

    /**
     * Selftest hook: the lit fragment shader declares the E-4 remainder
     * glint / underwater-variant uniforms, in the shader and in the
     * uniform lookup list.
     */
    fun litShaderHasWaterGlintUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform float uUseWaterGlint") &&
            LIT_FRAGMENT.contains("uniform float uGlintRoughness") &&
            LIT_FRAGMENT.contains("uniform vec3 uGlintSpecular") &&
            LIT_FRAGMENT.contains("uniform float uWaterUnderwater") &&
            LIT_UNIFORMS.contains("uUseWaterGlint") &&
            LIT_UNIFORMS.contains("uGlintRoughness") &&
            LIT_UNIFORMS.contains("uGlintSpecular") &&
            LIT_UNIFORMS.contains("uWaterUnderwater")

    /**
     * Selftest hook: the lit fragment shader carries the GGX glint term
     * (one definition, one call gated on uUseWaterGlint, punctual clamped
     * to 10, sun colour as the sunlit_linear role) — the trunk water.mat
     * port, not the old Blinn-Phong pow-220 term (which must be gone).
     */
    fun litShaderHasWaterGlintTerm(): Boolean =
        LIT_FRAGMENT.contains("vec3 waterGlint(vec3 n, vec3 viewDir, float dist, vec3 lightDir, float roughness, vec3 specular) {") &&
            LIT_FRAGMENT.contains("if (uUseWaterGlint > 0.5) {") &&
            LIT_FRAGMENT.contains("col += waterGlint(n, glintViewDir, glintDist, normalize(uSunDir), uGlintRoughness, uGlintSpecular) * uSunColor;") &&
            LIT_FRAGMENT.contains("return clamp(nDotL * specTerm, vec3(0.0), vec3(10.0));") &&
            countOccurrences(LIT_FRAGMENT, "waterGlint(") == 2 &&
            !LIT_FRAGMENT.contains("pow(max(dot(reflect(")

    /**
     * Selftest hook: the lit fragment shader carries the underwater
     * surface variant (gUnderWaterProgram): the refracted fog-colour term,
     * the water-fog call on it, the fog-density opacity, the fragAlpha
     * override, and the distance-haze skip while underwater.
     */
    fun litShaderHasWaterUnderwaterVariant(): Boolean =
        LIT_FRAGMENT.contains("if (uWaterUnderwater > 0.5) {") &&
            LIT_FRAGMENT.contains("vec3 underRefracted = pow(clamp(uColor.rgb * (uAmbient + uSunColor * 0.6) * 1.6, 0.0, 1.0), vec3(1.0 / 2.2));") &&
            LIT_FRAGMENT.contains("col = waterFog(underRefracted, vWorld);") &&
            LIT_FRAGMENT.contains("fragAlpha = clamp(1.0 - exp(-uWaterFogDensity * 0.6 / facing), 0.45, 0.97);") &&
            LIT_FRAGMENT.contains("fragColor = vec4(col, fragAlpha);") &&
            LIT_FRAGMENT.contains("if (uWaterUnderwater < 0.5) {")

    /**
     * Selftest hook: the lit fragment shader declares the displacer-cut
     * uniforms (mirror cycle 89) — the time clock plus the count, the
     * four rects and the four wakes — in the shader and in the uniform
     * lookup list.
     */
    fun litShaderHasDisplacerCutUniforms(): Boolean =
        LIT_FRAGMENT.contains("uniform float uTime") &&
            LIT_FRAGMENT.contains("uniform float uDisplacerCount") &&
            (0..3).all {
                LIT_FRAGMENT.contains("uniform vec4 uDisplacerRect$it") &&
                    LIT_FRAGMENT.contains("uniform float uDisplacerWake$it")
            } &&
            LIT_UNIFORMS.contains("uTime") &&
            LIT_UNIFORMS.contains("uDisplacerCount") &&
            (0..3).all {
                LIT_UNIFORMS.contains("uDisplacerRect$it") &&
                    LIT_UNIFORMS.contains("uDisplacerWake$it")
            }

    /**
     * Selftest hook: the lit fragment shader carries the displacer-cut
     * term (mirror cycle 89) — the helper (inside-true, 1 m wake band,
     * k/10 slope topping at 0.15), the four count-gated discards before
     * the normal is used, the wake perturbing the one bridge normal, and
     * no Z-range test anywhere (the straddle test is CPU-side).
     */
    fun litShaderHasDisplacerCutTerm(): Boolean =
        LIT_FRAGMENT.contains("bool displacerCut(vec2 p, vec4 rect, float wake, float time, inout vec2 wakeSlope) {") &&
            LIT_FRAGMENT.contains("if (sd <= 0.0) return true;") &&
            LIT_FRAGMENT.contains("if (wake > 0.0 && sd < 1.0) {") &&
            LIT_FRAGMENT.contains("wakeSlope += dir * (wake / 10.0) * 0.15 * falloff * sin(sd * 6.0 - time * 3.0);") &&
            LIT_FRAGMENT.contains("if (uDisplacerCount > 0.5 && displacerCut(vWorld.xy, uDisplacerRect0, uDisplacerWake0, uTime, wakeSlope)) discard;") &&
            LIT_FRAGMENT.contains("if (uDisplacerCount > 3.5 && displacerCut(vWorld.xy, uDisplacerRect3, uDisplacerWake3, uTime, wakeSlope)) discard;") &&
            LIT_FRAGMENT.contains("vec3 waveNormal = normalize(vN);") &&
            LIT_FRAGMENT.contains("vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));") &&
            LIT_FRAGMENT.indexOf("uDisplacerCount > 0.5") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal") &&
            countOccurrences(LIT_FRAGMENT, "displacerCut(") == 5 &&
            !LIT_FRAGMENT.contains("uDisplacerZ") &&
            !LIT_FRAGMENT.contains("zMin") && !LIT_FRAGMENT.contains("zMax")

    /**
     * Selftest hook: the lit fragment shader carries the prim-water
     * normal-map scroll (mirror cycle 95, C94-1) — the trunk water.mat
     * normal-map path: the direction + map + gate uniforms in the shader
     * and in the lookup list, the three scrolling coordinate sets with
     * the trunk coefficients, one map sampled three times and combined
     * (wave1 + wave2*0.4 + wave3*0.6)*0.5, gated on the map gate with the
     * flat fallback outside it — and no second map, no blend uniform
     * (the trunk's blend-0 collapse, D95-2). The direction uniforms
     * appear nowhere outside the gated branch (D95-3).
     */
    fun litShaderHasWaterPrimNormalMapScroll(): Boolean =
        LIT_FRAGMENT.contains("uniform sampler2D uNormalMap") &&
            LIT_FRAGMENT.contains("uniform float uUseNormalMap") &&
            LIT_FRAGMENT.contains("uniform vec2 uWaveDir1") &&
            LIT_FRAGMENT.contains("uniform vec2 uWaveDir2") &&
            LIT_UNIFORMS.contains("uWaveDir1") &&
            LIT_UNIFORMS.contains("uWaveDir2") &&
            LIT_UNIFORMS.contains("uNormalMap") &&
            LIT_UNIFORMS.contains("uUseNormalMap") &&
            LIT_FRAGMENT.contains("if (uUseNormalMap > 0.5) {") &&
            LIT_FRAGMENT.contains("float t = uTime * 0.5 * uDynamicWaves;") &&
            !LIT_FRAGMENT.contains("float t = uTime * 0.5;") &&
            LIT_FRAGMENT.contains("vec2 bigWave = vWorld.xy * vec2(0.04, 0.04) + uWaveDir1 * t * 0.055;") &&
            LIT_FRAGMENT.contains("vec2 littleA = vWorld.xy * vec2(0.45, 0.9) + uWaveDir2 * t * 0.13;") &&
            LIT_FRAGMENT.contains("vec2 littleB = vWorld.xy * vec2(0.1, 0.2) + uWaveDir1 * t * 0.1;") &&
            LIT_FRAGMENT.contains("vec3 wave1 = texture(uNormalMap, bigWave).rgb * 2.0 - 1.0;") &&
            LIT_FRAGMENT.contains("vec3 wave2 = texture(uNormalMap, littleA).rgb * 2.0 - 1.0;") &&
            LIT_FRAGMENT.contains("vec3 wave3 = texture(uNormalMap, littleB).rgb * 2.0 - 1.0;") &&
            LIT_FRAGMENT.contains("waveNormal = normalize((wave1 + wave2 * 0.4 * (1.0 + uTurbulence) + wave3 * 0.6 * (1.0 + uTurbulence)) * 0.5);") &&
            LIT_FRAGMENT.contains("vec3 waveNormal = normalize(vN);") &&
            LIT_FRAGMENT.contains("vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));") &&
            !LIT_FRAGMENT.contains("uNormalMap2") &&
            !LIT_FRAGMENT.contains("uWaterBlend") &&
            LIT_FRAGMENT.indexOf("if (uUseNormalMap > 0.5) {") < LIT_FRAGMENT.indexOf("vec2 bigWave = ") &&
            LIT_FRAGMENT.indexOf("vec2 littleB = ") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal") &&
            countOccurrences(LIT_FRAGMENT, "uWaveDir") == 5 &&
            countOccurrences(LIT_FRAGMENT, "texture(uNormalMap") == 3

    /**
     * Selftest hook: the lit fragment shader carries the T turbulence
     * boost (mirror cycle 96, Android 20ed5243 — the trunk
     * `WaterTurbulenceMaterialTest` transliterated, bridge spelling):
     * the float uniform declared in the shader and in the lookup list,
     * the boosted combine line with the (1+T) factor on the 0.4/0.6
     * small-wave weights only, the un-boosted line gone, `uTurbulence`
     * occurring exactly four times in the shader (declaration + two
     * uses in the combine line + the analytic slope scale, mirror
     * cycle 97 — the D96-3 fallback now exists, so the old "no slope
     * scale anywhere" pin is replaced by the analytic-branch pin
     * below) and only inside the water branches — and the fallback
     * boundary (D96-3/D97-5): the wake line byte-identical and
     * unscaled, the flat fallback intact.
     */
    fun litShaderHasWaterTurbulence(): Boolean =
        LIT_FRAGMENT.contains("uniform float uTurbulence") &&
            LIT_UNIFORMS.contains("uTurbulence") &&
            LIT_FRAGMENT.contains("waveNormal = normalize((wave1 + wave2 * 0.4 * (1.0 + uTurbulence) + wave3 * 0.6 * (1.0 + uTurbulence)) * 0.5);") &&
            !LIT_FRAGMENT.contains("waveNormal = normalize((wave1 + wave2 * 0.4 + wave3 * 0.6) * 0.5);") &&
            countOccurrences(LIT_FRAGMENT, "uTurbulence") == 4 &&
            LIT_FRAGMENT.indexOf("if (uUseNormalMap > 0.5) {") < LIT_FRAGMENT.indexOf("waveNormal = normalize((wave1 + wave2 * 0.4 * (1.0 + uTurbulence)") &&
            LIT_FRAGMENT.indexOf("waveNormal = normalize((wave1 + wave2 * 0.4 * (1.0 + uTurbulence)") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal") &&
            LIT_FRAGMENT.contains("slope *= 1.0 + uTurbulence;") &&
            LIT_FRAGMENT.indexOf("} else if (uUseWaterAnalytic > 0.5) {") < LIT_FRAGMENT.indexOf("slope *= 1.0 + uTurbulence;") &&
            LIT_FRAGMENT.indexOf("slope *= 1.0 + uTurbulence;") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal") &&
            !LIT_FRAGMENT.contains("wakeSlope *=") &&
            !LIT_FRAGMENT.contains("wakeSlope * (1.0 + uTurbulence)") &&
            LIT_FRAGMENT.contains("vec3 waveNormal = normalize(vN);") &&
            LIT_FRAGMENT.contains("vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));")

    /**
     * Selftest hook: the lit fragment shader carries the analytic
     * four-wave fallback (mirror cycle 97 — the trunk water.mat
     * :220-254 analytic path, D96-3 follow-up): the wave-table +
     * pixel-angle + normal-scale + gate uniforms declared in the
     * shader and in the lookup list, the else-if branch off the
     * normal-map gate, the trunk-verbatim direction unpack, footprint,
     * four-wave loop and slope scale, the slope-scaled normal — and
     * the ordering (flat initialiser < map gate < analytic branch <
     * wake-perturbed normal) with the wake slope AFTER both branches
     * and unscaled, the flat fallback intact. The fresnel half is
     * deliberately absent from the shader (no bridge consumer yet,
     * D97-8 — it lives in PcWaterAnalytic).
     */
    fun litShaderHasWaterAnalyticFallback(): Boolean =
        LIT_FRAGMENT.contains("uniform vec4 uFrequency") &&
            LIT_FRAGMENT.contains("uniform vec4 uPhase") &&
            LIT_FRAGMENT.contains("uniform vec4 uAmplitude") &&
            LIT_FRAGMENT.contains("uniform vec4 uDirection01") &&
            LIT_FRAGMENT.contains("uniform vec4 uDirection23") &&
            LIT_FRAGMENT.contains("uniform float uPixelAngle") &&
            LIT_FRAGMENT.contains("uniform float uNormalScale") &&
            LIT_FRAGMENT.contains("uniform float uUseWaterAnalytic") &&
            LIT_UNIFORMS.contains("uFrequency") &&
            LIT_UNIFORMS.contains("uPhase") &&
            LIT_UNIFORMS.contains("uAmplitude") &&
            LIT_UNIFORMS.contains("uDirection01") &&
            LIT_UNIFORMS.contains("uDirection23") &&
            LIT_UNIFORMS.contains("uPixelAngle") &&
            LIT_UNIFORMS.contains("uNormalScale") &&
            LIT_UNIFORMS.contains("uUseWaterAnalytic") &&
            LIT_FRAGMENT.contains("} else if (uUseWaterAnalytic > 0.5) {") &&
            LIT_FRAGMENT.contains("direction[0] = uDirection01.xy;") &&
            LIT_FRAGMENT.contains("direction[1] = uDirection01.zw;") &&
            LIT_FRAGMENT.contains("direction[2] = uDirection23.xy;") &&
            LIT_FRAGMENT.contains("direction[3] = uDirection23.zw;") &&
            LIT_FRAGMENT.contains("float footprint = analyticDist * uPixelAngle / max(analyticViewDir.z, 0.1);") &&
            LIT_FRAGMENT.contains("float weight = clamp(1.0 - footprint * frequency[i] / 3.14159, 0.0, 1.0);") &&
            LIT_FRAGMENT.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * uDynamicWaves * phase[i];") &&
            !LIT_FRAGMENT.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * phase[i];") &&
            LIT_FRAGMENT.contains("slope += direction[i] * amplitude[i] * frequency[i] * cos(arg) * weight;") &&
            LIT_FRAGMENT.contains("slope *= 1.0 + uTurbulence;") &&
            LIT_FRAGMENT.contains("waveNormal = normalize(vec3(-slope * uNormalScale, 1.0));") &&
            LIT_FRAGMENT.contains("vec3 waveNormal = normalize(vN);") &&
            LIT_FRAGMENT.contains("vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));") &&
            !LIT_FRAGMENT.contains("uFresnelOffset") &&
            !LIT_FRAGMENT.contains("uFresnelScale") &&
            !LIT_FRAGMENT.contains("reflectance") &&
            LIT_FRAGMENT.indexOf("vec3 waveNormal = normalize(vN);") < LIT_FRAGMENT.indexOf("if (uUseNormalMap > 0.5) {") &&
            LIT_FRAGMENT.indexOf("if (uUseNormalMap > 0.5) {") < LIT_FRAGMENT.indexOf("} else if (uUseWaterAnalytic > 0.5) {") &&
            LIT_FRAGMENT.indexOf("waveNormal = normalize(vec3(-slope * uNormalScale, 1.0));") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal") &&
            countOccurrences(LIT_FRAGMENT, "uFrequency") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uPixelAngle") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uNormalScale") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uUseWaterAnalytic") == 2

    /**
     * Selftest hook: the lit fragment shader carries the Y dynamic-waves
     * gate (mirror cycle 105, Android e32ae6d3 — the trunk
     * `WaterDynamicWavesMaterialTest` transliterated, bridge spelling):
     * the float uniform declared in the shader and in the lookup list,
     * read exactly three times in the shader (declaration + the two
     * application sites — the wave time in the normal-mapped path and
     * the phase term in the analytic path), the un-gated lines gone,
     * and the displacer wake NOT gated — its call sites still pass raw
     * uTime, never the gated value — with the ordering (scroll time <
     * analytic phase < wake-perturbed normal).
     */
    fun litShaderHasWaterDynamicWaves(): Boolean =
        LIT_FRAGMENT.contains("uniform float uDynamicWaves") &&
            LIT_UNIFORMS.contains("uDynamicWaves") &&
            LIT_FRAGMENT.contains("float t = uTime * 0.5 * uDynamicWaves;") &&
            !LIT_FRAGMENT.contains("float t = uTime * 0.5;") &&
            LIT_FRAGMENT.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * uDynamicWaves * phase[i];") &&
            !LIT_FRAGMENT.contains("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * phase[i];") &&
            countOccurrences(LIT_FRAGMENT, "uDynamicWaves") == 3 &&
            LIT_FRAGMENT.contains("displacerCut(vWorld.xy, uDisplacerRect0, uDisplacerWake0, uTime, wakeSlope)") &&
            !LIT_FRAGMENT.contains("uDynamicWaves, wakeSlope") &&
            LIT_FRAGMENT.indexOf("float t = uTime * 0.5 * uDynamicWaves;") < LIT_FRAGMENT.indexOf("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * uDynamicWaves * phase[i];") &&
            LIT_FRAGMENT.indexOf("float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * uDynamicWaves * phase[i];") < LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal")

    /**
     * Selftest hook: the lit fragment shader carries the C caustics
     * shimmer (mirror cycle 109, Android 73c9bdb6 — the trunk
     * `WaterCausticsMaterialTest` transliterated, bridge spelling):
     * the float uniform declared in the shader and in the lookup
     * list, read exactly twice in the shader (declaration + the one
     * application site — the refracted-colour modulation), the
     * trunk-verbatim caustic term from the final surface normal and
     * the modulation line, with the ordering (wave paths < final
     * normal `n` < caustic term < modulation < underwater
     * replacement < glint add) — so both wave paths feed the one
     * site from the post-wake normal, the underwater variant (which
     * replaces `col` wholesale below) is untouched, and the glint
     * added after the modulation is not modulated either — the
     * trunk's "only the refracted colour" rule. D109-1: the bridge
     * has no reflection cubemap / fresnel mix, so the footprint's
     * whole lit surface colour `col` is the refracted analogue and
     * the modulation sits immediately after `col` is defined.
     */
    fun litShaderHasWaterCaustics(): Boolean =
        LIT_FRAGMENT.contains("uniform float uCaustics") &&
            LIT_UNIFORMS.contains("uCaustics") &&
            LIT_FRAGMENT.contains("float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);") &&
            LIT_FRAGMENT.contains("col *= 1.0 + uCaustics * 0.1 * caustic;") &&
            countOccurrences(LIT_FRAGMENT, "uCaustics") == 2 &&
            countOccurrences(LIT_FRAGMENT, "float caustic = ") == 1 &&
            LIT_FRAGMENT.indexOf("vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));") < LIT_FRAGMENT.indexOf("float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);") &&
            LIT_FRAGMENT.indexOf("float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);") < LIT_FRAGMENT.indexOf("col *= 1.0 + uCaustics * 0.1 * caustic;") &&
            LIT_FRAGMENT.indexOf("vec3 col = base.rgb * light + uEmissive;") < LIT_FRAGMENT.indexOf("col *= 1.0 + uCaustics * 0.1 * caustic;") &&
            LIT_FRAGMENT.indexOf("col *= 1.0 + uCaustics * 0.1 * caustic;") < LIT_FRAGMENT.indexOf("if (uWaterUnderwater > 0.5) {") &&
            LIT_FRAGMENT.indexOf("col *= 1.0 + uCaustics * 0.1 * caustic;") < LIT_FRAGMENT.indexOf("col += waterGlint(n, glintViewDir, glintDist, normalize(uSunDir), uGlintRoughness, uGlintSpecular) * uSunColor;") &&
            LIT_FRAGMENT.indexOf("if (uUseNormalMap > 0.5) {") < LIT_FRAGMENT.indexOf("float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);") &&
            LIT_FRAGMENT.indexOf("} else if (uUseWaterAnalytic > 0.5) {") < LIT_FRAGMENT.indexOf("float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);") &&
            !LIT_FRAGMENT.contains("underRefracted *= ")

    /**
     * Selftest hook: the lit fragment shader carries the V volumetric
     * lighting term (mirror cycle 111, Android 09a2beda — the trunk
     * `WaterVolumetricMaterialTest` transliterated, bridge spelling):
     * the float uniform declared in the shader and in the lookup
     * list, read exactly three times in the shader (declaration +
     * the gate + the one application site — the fog modulation inside
     * `waterFog()`), the trunk-verbatim shaft term from the
     * eye-to-fragment ray and the sun direction and the modulation
     * line, with the ordering (fog terms L/D < gate < shaft term <
     * modulation < re-encode) — so the fog is brightened where the eye
     * looks toward the sun and nowhere else, V = 0 is today's fog
     * line exactly, and the refracted surface tint (`lin * D`) is not
     * modulated. D111-2: no new light-direction uniform — the term
     * reads the lit program's existing uSunDir, so no `uLightDir`
     * appears anywhere in the shader. D111-3: the term lives inside
     * `waterFog()`, so the underwater variant (which calls it) is the
     * consumer and the surface path (which never calls it with the
     * gate set) is not.
     */
    fun litShaderHasWaterVolumetric(): Boolean =
        LIT_FRAGMENT.contains("uniform float uVolumetric") &&
            LIT_UNIFORMS.contains("uVolumetric") &&
            LIT_FRAGMENT.contains("if (uVolumetric > 0.5) {") &&
            LIT_FRAGMENT.contains("volumetric = pow(max(dot(view, normalize(uSunDir)), 0.0), 2.0);") &&
            LIT_FRAGMENT.contains("lin = lin * D + srgbToLinear(uWaterFogColor) * L * (1.0 + uVolumetric * volumetric);") &&
            !LIT_FRAGMENT.contains("lin = lin * D + srgbToLinear(uWaterFogColor) * L;") &&
            !LIT_FRAGMENT.contains("uLightDir") &&
            countOccurrences(LIT_FRAGMENT, "uVolumetric") == 3 &&
            countOccurrences(LIT_FRAGMENT, "float volumetric = ") == 1 &&
            LIT_FRAGMENT.indexOf("vec3 waterFog(vec3 color, vec3 fragPos) {") < LIT_FRAGMENT.indexOf("float volumetric = 0.0;") &&
            LIT_FRAGMENT.indexOf("float D = pow(0.98, l * kd);") < LIT_FRAGMENT.indexOf("float volumetric = 0.0;") &&
            LIT_FRAGMENT.indexOf("float volumetric = 0.0;") < LIT_FRAGMENT.indexOf("volumetric = pow(max(dot(view, normalize(uSunDir)), 0.0), 2.0);") &&
            LIT_FRAGMENT.indexOf("volumetric = pow(max(dot(view, normalize(uSunDir)), 0.0), 2.0);") < LIT_FRAGMENT.indexOf("lin = lin * D + srgbToLinear(uWaterFogColor) * L * (1.0 + uVolumetric * volumetric);") &&
            LIT_FRAGMENT.indexOf("lin = lin * D + srgbToLinear(uWaterFogColor) * L * (1.0 + uVolumetric * volumetric);") < LIT_FRAGMENT.indexOf("return pow(lin, vec3(1.0 / 2.2));")

    /**
     * Selftest hook: the lit fragment shader carries the screen-space
     * refraction consumer (mirror cycle 118, Android 11b5e5d2 — the
     * trunk `WaterRefractionMaterialTest` transliterated, bridge
     * spelling): the sampler + gate + four plan uniforms declared in
     * the shader and in the lookup list, the trunk-verbatim sample
     * block (screen UV, SIMPLE wave-normal offset, IOR Snell refract
     * with the TIR fallback, per-channel dispersion, depth fog toward
     * the analytic tint), with the ordering (analytic refracted colour
     * `col` < refraction block < caustics modulation) — so the
     * caustics shimmer still applies to the sampled colour, the
     * underwater variant (which replaces `col` wholesale below) is
     * untouched, and the glint added after the modulation is not
     * modulated either — the trunk's "only the refracted colour"
     * rule. D118-4: the bridge's `col` IS the refracted analogue
     * (D109-1), so the fog mix is `col = mix(sampled, col,
     * refractFog)`; the screen UV is `gl_FragCoord.xy /
     * uViewportSize` (GLSL ES 1.00 has no getNormalizedViewportCoord);
     * the gate is read exactly twice (declaration + the block gate).
     * This hook REPLACES the cycle-112 negative pin
     * (`litShaderHasNoWaterRefractionConsumer`), on that pin's own
     * terms — it "FAILS loudly the day a consumer lands, forcing the
     * R112 vectors to be updated with the real uniform contract".
     */
    fun litShaderHasWaterRefraction(): Boolean =
        LIT_FRAGMENT.contains("uniform sampler2D uRefractionMap") &&
            LIT_FRAGMENT.contains("uniform float uUseRefraction") &&
            LIT_FRAGMENT.contains("uniform float uRefractionOffset") &&
            LIT_FRAGMENT.contains("uniform float uRefractionEta") &&
            LIT_FRAGMENT.contains("uniform float uRefractionDispersion") &&
            LIT_FRAGMENT.contains("uniform float uRefractionDepth") &&
            LIT_FRAGMENT.contains("uniform vec2 uViewportSize") &&
            LIT_UNIFORMS.contains("uRefractionMap") &&
            LIT_UNIFORMS.contains("uUseRefraction") &&
            LIT_UNIFORMS.contains("uRefractionOffset") &&
            LIT_UNIFORMS.contains("uRefractionEta") &&
            LIT_UNIFORMS.contains("uRefractionDispersion") &&
            LIT_UNIFORMS.contains("uRefractionDepth") &&
            LIT_UNIFORMS.contains("uViewportSize") &&
            LIT_FRAGMENT.contains("vec2 refractUv = gl_FragCoord.xy / uViewportSize;") &&
            LIT_FRAGMENT.contains("vec2 offsetDir = n.xy;") &&
            LIT_FRAGMENT.contains("vec3 refractViewDir = normalize(uCamPos - vWorld);") &&
            LIT_FRAGMENT.contains("vec3 refr = refract(-refractViewDir, n, uRefractionEta);") &&
            LIT_FRAGMENT.contains("if (dot(refr, refr) > 0.0001) offsetDir = refr.xy;") &&
            LIT_FRAGMENT.contains("sampled.r = texture(uRefractionMap, refractUv + offsetDir * refractOff * (1.0 + refractDisp)).r;") &&
            LIT_FRAGMENT.contains("sampled.g = texture(uRefractionMap, refractUv + offsetDir * refractOff).g;") &&
            LIT_FRAGMENT.contains("sampled.b = texture(uRefractionMap, refractUv + offsetDir * refractOff * (1.0 - refractDisp)).b;") &&
            LIT_FRAGMENT.contains("float refractFog = 1.0 - exp(-uWaterFogDensity * 0.6 * uRefractionDepth);") &&
            LIT_FRAGMENT.contains("col = mix(sampled, col, refractFog);") &&
            countOccurrences(LIT_FRAGMENT, "uUseRefraction") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uRefractionOffset") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uRefractionEta") == 3 &&
            countOccurrences(LIT_FRAGMENT, "uRefractionDispersion") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uRefractionDepth") == 2 &&
            countOccurrences(LIT_FRAGMENT, "uRefractionMap") == 4 &&
            countOccurrences(LIT_FRAGMENT, "uViewportSize") == 2 &&
            LIT_FRAGMENT.indexOf("vec3 col = base.rgb * light + uEmissive;") < LIT_FRAGMENT.indexOf("if (uUseRefraction > 0.5) {") &&
            LIT_FRAGMENT.indexOf("if (uUseRefraction > 0.5) {") < LIT_FRAGMENT.indexOf("col *= 1.0 + uCaustics * 0.1 * caustic;") &&
            LIT_FRAGMENT.indexOf("col = mix(sampled, col, refractFog);") < LIT_FRAGMENT.indexOf("if (uWaterUnderwater > 0.5) {")

    /**
     * Selftest hook: the lit fragment shader carries exactly one normal
     * map (mirror cycle 95, D95-2 — the trunk's blend-0 collapse): one
     * sampler declaration, no second map, no blend uniform, sampled
     * exactly three times (the three scrolling coordinate sets).
     */
    fun litShaderHasSingleNormalMap(): Boolean =
        LIT_FRAGMENT.contains("uniform sampler2D uNormalMap") &&
            !LIT_FRAGMENT.contains("uNormalMap2") &&
            !LIT_FRAGMENT.contains("uWaterBlend") &&
            countOccurrences(LIT_FRAGMENT, "texture(uNormalMap") == 3

    /** OpenGL 3.3 Core parity selftest hooks. */
    fun litShaderIsGlsl330Core(): Boolean =
        LIT_VERTEX.trimStart().startsWith("#version 330 core") &&
            LIT_FRAGMENT.trimStart().startsWith("#version 330 core") &&
            !LIT_VERTEX.contains("attribute ") &&
            !LIT_VERTEX.contains("varying ") &&
            !LIT_FRAGMENT.contains("varying ") &&
            !LIT_FRAGMENT.contains("texture2D(") &&
            !LIT_FRAGMENT.contains("gl_FragColor") &&
            LIT_FRAGMENT.contains("out vec4 fragColor;")

    fun terrainShaderIsGlsl330CoreAndPbr(): Boolean =
        TERRAIN_VERTEX.trimStart().startsWith("#version 330 core") &&
            TERRAIN_FRAGMENT.trimStart().startsWith("#version 330 core") &&
            !TERRAIN_VERTEX.contains("attribute ") &&
            !TERRAIN_FRAGMENT.contains("texture2D(") &&
            !TERRAIN_FRAGMENT.contains("gl_FragColor") &&
            TERRAIN_FRAGMENT.contains("uniform sampler2D uMrTex0") &&
            TERRAIN_FRAGMENT.contains("uniform float uHasTerrainPbr") &&
            TERRAIN_FRAGMENT.contains("uniform sampler2D uShadowMap") &&
            TERRAIN_FRAGMENT.contains("uniform float uLinearOutput") &&
            TERRAIN_UNIFORMS.contains("uMrTex0") &&
            TERRAIN_UNIFORMS.contains("uShadowMap") &&
            TERRAIN_UNIFORMS.contains("uLinearOutput")

    fun litShaderHasHdrPbrShadowMirror(): Boolean =
        LIT_FRAGMENT.contains("uniform float uLinearOutput") &&
            LIT_FRAGMENT.contains("uniform vec3 uPbrParams") &&
            LIT_FRAGMENT.contains("uniform mat4 uLightViewProj") &&
            LIT_FRAGMENT.contains("uniform sampler2D uShadowMap") &&
            LIT_FRAGMENT.contains("uniform vec4 uShadowParams") &&
            LIT_FRAGMENT.contains("uniform sampler2D uMirrorMap") &&
            LIT_FRAGMENT.contains("uniform float uUseMirror") &&
            LIT_FRAGMENT.contains("uniform mat4 uMirrorViewProj") &&
            LIT_UNIFORMS.contains("uLinearOutput") &&
            LIT_UNIFORMS.contains("uPbrParams") &&
            LIT_UNIFORMS.contains("uShadowMap") &&
            LIT_UNIFORMS.contains("uMirrorMap")

    fun resolvedMemoryBudget(): GeometryCacheBudget = geometryBudget

    /**
     * Selftest hook: the lit fragment shader carries the E-5 remainder
     * glow additive (design §6, mirror cycle 51) — the `uEmissive`
     * uniform, added AFTER the lit BRDF (`vec3 col = base.rgb * light +
     * uEmissive;`), so a glowing opaque face stays lit and the glow only
     * adds (the viewer's both-passes shape, `llvovolume.cpp:6940–6950`;
     * the trunk's `emissive += c.rgb * uGlow` in `prim_lit.mat`). The
     * additive sits outside the `* light` multiplication and outside the
     * fullbright mix — it survives on fullbright faces and in the dark.
     */
    fun litShaderHasGlowAdditive(): Boolean =
        LIT_FRAGMENT.contains("uniform vec3 uEmissive;") &&
            LIT_FRAGMENT.contains("vec3 col = base.rgb * light + uEmissive;")

    private fun countOccurrences(haystack: String, needle: String): Int =
        if (needle.isEmpty()) 0 else haystack.split(needle).size - 1

    var lastStats: String = ""
        private set

    private class GpuMesh(
        val vao: Int,
        val vbo: Int,
        val strideBytes: Int,
        val normOffsetBytes: Int,
        val uvOffsetBytes: Int,
        val compOffsetBytes: Int,
        val ibo: Int,
        val indexCount: Int,
        val jbo: Int = 0,
        val wbo: Int = 0,
        val gpuBytes: Long = 0L,
        val vaoPosLoc: Int = -1,
        val vaoNormLoc: Int = -1,
        val vaoUvLoc: Int = -1,
        val vaoCompLoc: Int = -1,
    )
    private class GpuFace(
        val faceIndex: Int,
        val gpu: GpuMesh,
        val cpuFace: MeshFace? = null,
        val skin: LlMesh.MeshSkin? = null,
    )

    // ------------------------------------------------------------------ setup

    /**
     * Called from initGL whenever a (new) context exists: (re)builds every GPU resource.
     *
     * Context-rebuild guardrail: never call `glDelete*` on handles belonging to a dead
     * OpenGL context. Every cache and offscreen target is reset by clearing Java-side
     * handles only, then fresh OpenGL 3.3 Core resources (VAO, bone UBO, GLSL 330 core
     * programs, instanced effect buffers) are created in the current context.
     */
    fun init() {
        primCache.clearWithoutDelete(); primDetailCache.clear(); geometryStore.clear()
        frameActiveFaces.clear()
        geometryUploadsThisFrame = 0
        texStore.clear(); layerFallbackTex.clear(); uploadBuf = null
        meshVertexBuf = null; meshIndexBuf = null
        faceStateCache.reset()
        lastStatsFormattedAtMs = Long.MIN_VALUE
        // Object-media textures die with the context too (never delete dead handles).
        mediaGlTex.clear(); mediaRegistry.clear()
        // Reflections cubemap (mirror cycle 93, D93-6): forget dead context handle.
        reflectionsManager.onContextRebuilt()
        // Offscreen targets and instanced effect buffers die with the dead context.
        hdrFbo.resetOnContextRebuild()
        shadowTarget.resetOnContextRebuild()
        mirrorTarget.resetOnContextRebuild()
        instancedEffects.resetOnContextRebuild()
        waterPrimGpu.clear(); waterPrimGpuPositions.clear()
        waterPrimWallGpu.clear(); waterPrimWallGpuPositions.clear()
        terrainBuilder.reset()
        terrainGpu = null; terrainCompTex = 0; terrainBuiltVersion = -1; terrainRequestedVersion = -1
        terrainBuiltAt = 0L; waterGpu = null
        vaoId = 0; boneUbo = 0
        useVao = runCatching { GL.getCapabilities().OpenGL30 }.getOrDefault(false)

        // OpenGL 3.3 Core requires a bound VAO for all vertex array state and draw calls.
        vaoId = GL30.glGenVertexArrays()
        GL30.glBindVertexArray(vaoId)
        faceStateCache.onExternalVaoBind(vaoId)

        // Bone matrix-palette UBO for GPU-skinned avatars and Animesh.
        boneUbo = GL15.glGenBuffers()
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, boneUbo)
        GL15.glBufferData(
            GL31.GL_UNIFORM_BUFFER,
            (PcAvatarRigging.MAX_GPU_BONES * 16 * 4).toLong(),
            GL15.GL_DYNAMIC_DRAW,
        )
        GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, PcAvatarRigging.BONE_UBO_BINDING, boneUbo)
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0)
        litProg = linkProgram(LIT_VERTEX, LIT_FRAGMENT)
        riggedLitProg = linkProgram(PcAvatarRigging.RIGGED_LIT_VERTEX, LIT_FRAGMENT)
        terrainProg = linkProgram(TERRAIN_VERTEX, TERRAIN_FRAGMENT)
        toneMapProg = linkProgram(PcGl33Pipeline.TONEMAP_VERTEX, PcGl33Pipeline.TONEMAP_FRAGMENT)
        shadowMaskedProg = linkProgram(PcGl33Pipeline.SHADOW_DEPTH_MASKED_VERTEX, PcGl33Pipeline.SHADOW_DEPTH_MASKED_FRAGMENT)
        shadowRiggedMaskedProg = linkProgram(PcGl33Pipeline.SHADOW_RIGGED_MASKED_VERTEX, PcGl33Pipeline.SHADOW_DEPTH_MASKED_FRAGMENT)
        particleProg = linkProgram(PcInstancedEffectsGl.PARTICLE_VERTEX, PcInstancedEffectsGl.PARTICLE_FRAGMENT)
        grassProg = linkProgram(PcInstancedEffectsGl.GRASS_VERTEX, PcInstancedEffectsGl.GRASS_FRAGMENT)

        bindBoneUboBlock(riggedLitProg)
        bindBoneUboBlock(shadowRiggedMaskedProg)

        collectUniforms(litProg, litU, LIT_UNIFORMS)
        collectUniforms(riggedLitProg, riggedLitU, LIT_UNIFORMS)
        collectUniforms(terrainProg, terU, TERRAIN_UNIFORMS)
        collectUniforms(toneMapProg, toneMapU, TONEMAP_UNIFORMS)
        collectUniforms(shadowMaskedProg, shadowMaskedU, SHADOW_UNIFORMS)
        collectUniforms(shadowRiggedMaskedProg, shadowRiggedMaskedU, SHADOW_UNIFORMS)
        collectUniforms(particleProg, particleU, PARTICLE_UNIFORMS)
        collectUniforms(grassProg, grassU, GRASS_UNIFORMS)

        litPos = GL20.glGetAttribLocation(litProg, "aPos")
        litNorm = GL20.glGetAttribLocation(litProg, "aNormal")
        litUv = GL20.glGetAttribLocation(litProg, "aUv")
        riggedPos = GL20.glGetAttribLocation(riggedLitProg, "aPos")
        riggedNorm = GL20.glGetAttribLocation(riggedLitProg, "aNormal")
        riggedUv = GL20.glGetAttribLocation(riggedLitProg, "aUv")
        riggedJoints = GL20.glGetAttribLocation(riggedLitProg, "aJoints")
        riggedWeights = GL20.glGetAttribLocation(riggedLitProg, "aWeights")
        shadowPos = GL20.glGetAttribLocation(shadowMaskedProg, "aPos")
        shadowUv = GL20.glGetAttribLocation(shadowMaskedProg, "aUv")
        shadowRiggedPos = GL20.glGetAttribLocation(shadowRiggedMaskedProg, "aPos")
        shadowRiggedUv = GL20.glGetAttribLocation(shadowRiggedMaskedProg, "aUv")
        shadowRiggedJoints = GL20.glGetAttribLocation(shadowRiggedMaskedProg, "aJoints")
        shadowRiggedWeights = GL20.glGetAttribLocation(shadowRiggedMaskedProg, "aWeights")
        terPos = GL20.glGetAttribLocation(terrainProg, "aPos")
        terNorm = GL20.glGetAttribLocation(terrainProg, "aNormal")
        terComp = GL20.glGetAttribLocation(terrainProg, "aComp")

        instancedEffects.init()
        whiteTex = uploadRawTexture(1, 1, byteArrayOf(-1, -1, -1, -1))
        GL11.glEnable(GL11.GL_DEPTH_TEST)
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL11.glCullFace(GL11.GL_BACK)
        glReady = litProg != 0 && terrainProg != 0 && toneMapProg != 0
        if (!glReady) onError("3D graphics shaders failed to initialize on this device.")
        postProcess.onContextCreated(::linkProgram)
    }

    /**
     * Release OpenGL post-processing FBO, texture, VBO, and shader resources.
     * Must only be called on a valid current GL context while `glSurfaceCreated` is true.
     */
    fun releasePostProcessResources() {
        postProcess.releaseGlResources()
    }

    /** Clean teardown on the OpenGL render thread while the context is still current. */
    fun destroy() {
        terrainBuilder.shutdown()
        terrainBuiltVersion = -1
        terrainRequestedVersion = -1
        terrainBuiltAt = 0L
        primCache.destroyAll { deleteMesh(it.gpu) }
        primDetailCache.clear()
        geometryStore.destroy()
        frameActiveFaces.clear()
        texStore.clear()
        for (t in layerFallbackTex.values) GL11.glDeleteTextures(t)
        layerFallbackTex.clear()
        for (t in mediaGlTex.values) GL11.glDeleteTextures(t)
        mediaGlTex.clear(); mediaRegistry.clear()
        for (g in waterPrimGpu.values) deleteMesh(g)
        waterPrimGpu.clear(); waterPrimGpuPositions.clear()
        for (g in waterPrimWallGpu.values) deleteMesh(g)
        waterPrimWallGpu.clear(); waterPrimWallGpuPositions.clear()
        terrainGpu?.let { deleteMesh(it); terrainGpu = null }
        if (terrainCompTex != 0) { GL11.glDeleteTextures(terrainCompTex); terrainCompTex = 0 }
        waterGpu?.let { deleteMesh(it); waterGpu = null }
        if (whiteTex != 0) { GL11.glDeleteTextures(whiteTex); whiteTex = 0 }
        hdrFbo.destroy()
        shadowTarget.destroy()
        mirrorTarget.destroy()
        instancedEffects.destroy()
        postProcess.releaseGlResources()
        if (boneUbo != 0) { GL15.glDeleteBuffers(boneUbo); boneUbo = 0 }
        if (vaoId != 0) { GL30.glDeleteVertexArrays(vaoId); vaoId = 0 }
        for (p in intArrayOf(litProg, riggedLitProg, terrainProg, toneMapProg, shadowMaskedProg, shadowRiggedMaskedProg, particleProg, grassProg)) {
            if (p != 0) GL20.glDeleteProgram(p)
        }
        litProg = 0; riggedLitProg = 0; terrainProg = 0; toneMapProg = 0
        shadowMaskedProg = 0; shadowRiggedMaskedProg = 0; particleProg = 0; grassProg = 0
        uploadBuf = null
        meshVertexBuf = null
        meshIndexBuf = null
        faceStateCache.reset()
        cachedItemsByLocalId = emptyMap()
        cachedItemsByLocalIdVersion = Long.MIN_VALUE
        lastStatsFormattedAtMs = Long.MIN_VALUE
        glReady = false
    }

    /** Alias for [destroy] kept for callers expecting render-thread disposal naming. */
    fun dispose() = destroy()

    private fun bindBoneUboBlock(prog: Int) {
        if (prog == 0) return
        val blockIdx = GL31.glGetUniformBlockIndex(prog, "BoneUniforms")
        if (blockIdx != GL31.GL_INVALID_INDEX) {
            GL31.glUniformBlockBinding(prog, blockIdx, PcAvatarRigging.BONE_UBO_BINDING)
        }
    }
    private fun collectUniforms(prog: Int, into: MutableMap<String, Int>, names: List<String>) {
        into.clear()
        for (n in names) into[n] = GL20.glGetUniformLocation(prog, n)
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GL20.glCreateShader(type)
        GL20.glShaderSource(id, src)
        GL20.glCompileShader(id)
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == 0) {
            val infoLog = GL20.glGetShaderInfoLog(id)
            AppLog.error("3D shader compile failed: $infoLog", RuntimeException("GL shader compile failed"))
            onError("3D graphics shaders failed to compile on this device.")
            GL20.glDeleteShader(id)
            return 0
        }
        return id
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GL20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GL20.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GL20.glCreateProgram()
        GL20.glAttachShader(prog, vs)
        GL20.glAttachShader(prog, fs)
        GL20.glLinkProgram(prog)
        GL20.glDeleteShader(vs); GL20.glDeleteShader(fs)
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == 0) {
            val infoLog = GL20.glGetProgramInfoLog(prog)
            AppLog.error("3D shader link failed: $infoLog", RuntimeException("GL shader link failed"))
            onError("3D graphics shaders failed to link on this device.")
            return 0
        }
        return prog
    }

    /** Vertical field of view for the projection, radians. The 1.05 default predates U-61 and differs from a preset's 60° (1.0472) by 0.16° — kept so the view does not shift until a camera preset is applied, at which point [View3DPanel.applyCameraState] drives it from the preset. */
    @Volatile var fovRadians: Float = 1.05f

    /** Read-only snapshot of HUD local IDs excluded from world rendering and CPU 3D picking. */
    @Volatile private var hudLocalIdsSnapshot: Set<Long> = emptySet()

    fun currentHudLocalIds(): Set<Long> = hudLocalIdsSnapshot

    /** Exact projection matrix used by [frame] for [width] x [height] (pure math, no GL calls). */
    fun currentProjectionMatrix(width: Int, height: Int): Mat4 =
        Mat4.perspective(fovRadians, width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1).toFloat(), 0.1f, FAR_CLIP)

    /**
     * `RenderVolumeLODFactor` (design §6, mirror cycle 13): the viewer
     * default 1.0. Prefs wiring landed in mirror cycle 14 — the Settings
     * tab's LOD section writes this field (clamped 0.01–4.00) through
     * `View3DPanel.applyLodSettings`, and it takes effect on the next
     * frame. Drives [meshLodFor] for every mesh object each frame.
     */
    var lodFactor: Float = MeshLod.DEFAULT_LOD_FACTOR

    /**
     * Draw distance in metres (design §6, mirror cycle 14): the trunk's
     * distance cull — [drawObjects] skips objects beyond this distance
     * from the camera eye, every frame. Default 192, the trunk's
     * `MAX_DISTANCE`. This is NOT `lodFactor` (K-LOD-2): `lodFactor`
     * degrades objects, draw distance removes them. No frustum culling
     * yet — the help line says so (G-LOD-6).
     */
    var drawDistance: Int = LodUi.DRAW_DISTANCE_DEFAULT

    /**
     * `RenderShadowDetail` (design §6, E-3 spot shadows, mirror cycle
     * 25; E-7 sun shadows, mirror cycle 39): the viewer's shadow-detail
     * level — 0 None, 1 Sun/Moon, 2 Sun/Moon + Projectors. Default 2
     * (viewer default); spot shadows run iff ≥ 2, sun shadows iff ≥ 1
     * ([sunShadowsEnabled], SunShadow.kt — level 1 was a no-op before
     * mirror cycle 39, when the sun stayed unshadowed). Prefs wiring
     * landed in the cycle-25 chunk — the Settings tab's shadow-detail
     * section writes this field (clamped 0..2) through
     * `View3DPanel.applyShadowDetail`, and it takes effect on the next
     * light sync. Drives [syncFilamentLights] and [syncSunShadows] for
     * every sync.
     */
    @Volatile
    var shadowDetail: Int = SHADOW_DETAIL_DEFAULT

    /**
     * Spot shadow winners (design §6, E-3 spot shadows, mirror cycle
     * 25): the ≤ 2 spot localIds holding a shadow slot after the last
     * light sync, published for the debug overlay / status line to
     * poll (1 Hz). Empty before the first sync — the overlay shows
     * "—", not zeros, until a sync has run. Read on the Swing thread,
     * written on the render thread: `@Volatile` is the whole
     * synchronisation, the same shape as `lastStats`. The bridge has
     * no shadow-map pass — this publishes the SELECTION only, never a
     * rendered shadow; the Filament shadow-map application is the
     * WinUI 3 shell's M3 remainder (see SpotShadow.kt).
     */
    @Volatile
    var lastSpotShadowWinners: Set<Long> = emptySet()
        private set

    /**
     * Sun shadow options + caster state (design §6, E-7 sun shadows,
     * mirror cycle 39): the [SunShadowOptions] the last [syncSunShadows]
     * applied (null before the first sync — the overlay shows "—", not
     * zeros, until a sync has run) and whether the sun currently casts
     * (`shadowDetail` ≥ 1). Published for the debug overlay / status
     * line to poll (1 Hz). Read on the Swing thread, written on the
     * render thread: `@Volatile` is the whole synchronisation, the same
     * shape as `lastStats`. The bridge has no shadow-map pass — this
     * publishes the RESOLVED OPTIONS + the caster toggle only, never a
     * rendered shadow; the Filament shadow-map application is the
     * WinUI 3 shell's M3 remainder (see SunShadow.kt).
     */
    @Volatile
    var lastSunShadowOptions: SunShadowOptions? = null
        private set
    @Volatile
    var lastSunShadowCaster: Boolean = false
        private set

    /** The sun-shadow apply state (see [SunShadowSync]). */
    private val sunShadowSync = SunShadowSync()

    /**
     * `RenderGlow` (design §6, E-5 glow/bloom, mirror cycle 45): the
     * viewer's glow/bloom master switch — on is the viewer default.
     * Drives [syncGlow] for every frame (the applied-options gate in
     * [GlowSync] keeps a static flag free — the options only move when
     * the flag flips, exactly like the trunk's `syncGlow`). The
     * Settings tab's Graphics section writes this field through
     * `View3DPanel.applyGlowOn`, and it takes effect on the next sync.
     * The bridge has no Filament engine — this gates the RESOLVED
     * OPTIONS + post-processing state only (K-M45-1: the bridge's
     * shaders carry no `uGlow` additive, so the 1.0 threshold would
     * select nothing here); the Filament bloom application is the
     * WinUI 3 shell's M3 remainder (see Glow.kt).
     */
    @Volatile
    var glowOn: Boolean = GLOW_DEFAULT

    /**
     * Render settings (design §6, mirror cycle 116 — Android 6bb511b5):
     * the trunk's `WorldRenderer` live `@Volatile var`s, translated to
     * the bridge's LWJGL renderer. Applied from the Settings tab's
     * Graphics section through `View3DPanel.applyRenderSettings` and at
     * login from `AppConfig.toRenderSettings()`.
     *
     * - `maxDrawnObjects` replaces the old hard `MAX_DRAW_OBJECTS =
     *   2500` const (D116-3): the effective cap is now the trunk
     *   default 1000 (300–2500, user-adjustable in Settings). The
     *   status line still reports `skippedByCap`.
     * - `batterySaverEnabled` / `vsyncMode` reset the vsync hysteresis
     *   and the frame clock on change, exactly like the trunk's
     *   setters (the trunk also pushes the flag into its power
     *   monitor; the bridge's telemetry is built per frame from this
     *   flag instead — `PcPowerMonitor.desktopDefault`).
     * - `predictiveTexturePreloadingEnabled` is stored + published
     *   and gates nothing yet: the trunk's `PredictiveTexturePreloader`
     *   has no bridge port this cycle (the bridge's texture fetcher
     *   has no mip-request API), so the flag is the toggle's honest
     *   home until the preloader lands (D116-11). It is never
     *   presented as working preloading.
     * - `hapticFeedbackEnabled` is stored only: no haptics infra
     *   exists on the bridge (D116-12).
     * - `lastVSyncDecision` / `lastRenderResolutionProfile` publish
     *   the resolved values each frame (the glow-options pattern) for
     *   the Settings status line; null before the first frame. The
     *   bridge has no Filament engine, so the profile is published
     *   state only — the Filament `DynamicResolutionOptions` /
     *   `FrameRateOptions` application is the WinUI 3 shell's (spec
     *   §5). The frame gate below IS live.
     */
    @Volatile
    var maxDrawnObjects: Int = PcRenderOptimization.DEFAULT_DRAWN_OBJECTS
        set(value) {
            field = PcRenderOptimization.clampMaxObjects(value)
        }
    @Volatile
    var dynamicResolutionEnabled: Boolean = true
    // Declared BEFORE the setters below use it: Kotlin invokes a
    // custom setter for the property's own initializer, so a setter
    // that touches a later-declared property would NPE at construction
    // (vsyncMode's backing field starts null, so its setter's
    // `field != value` branch runs on the initial assignment).
    private val vsyncController = PcAdaptiveVSyncController()
    @Volatile
    private var lastRenderedFrameNanos = 0L
    @Volatile
    var batterySaverEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                vsyncController.resetLoadState()
                lastRenderedFrameNanos = 0L
            }
        }
    @Volatile
    var vsyncMode: PcVSyncMode = PcVSyncMode.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                vsyncController.resetLoadState()
                lastRenderedFrameNanos = 0L
            }
        }
    @Volatile
    var predictiveTexturePreloadingEnabled: Boolean = true
    @Volatile
    var hapticFeedbackEnabled: Boolean = true
    @Volatile
    var lastVSyncDecision: PcVSyncDecision? = null
        private set
    @Volatile
    var lastRenderResolutionProfile: PcRenderOptimization.PcRenderResolutionProfile? = null
        private set

    /**
     * Apply the Settings tab's Graphics section to the live renderer
     * (design §6, mirror cycle 116): the trunk's `ViewerHost` →
     * `WorldRenderer` `@Volatile var` wiring. Takes effect on the next
     * frame (the frame gate + profile resolve run per frame); a mode /
     * battery-saver change also resets the vsync hysteresis and the
     * frame clock through the field setters. Safe before the first
     * frame: the fields apply whenever the next frame runs.
     */
    fun applyRenderSettings(settings: PcRenderOptimization.PcRenderSettings) {
        val s = settings.clamped()
        maxDrawnObjects = s.maxDrawnObjects
        dynamicResolutionEnabled = s.dynamicResolutionEnabled
        batterySaverEnabled = s.batterySaverEnabled
        vsyncMode = PcVSyncMode.byKey(s.vsyncModeKey)
        predictiveTexturePreloadingEnabled = s.predictiveTexturePreloading
        hapticFeedbackEnabled = s.hapticFeedbackEnabled
    }

    /**
     * Glow/bloom options + post-processing state (design §6, E-5,
     * mirror cycle 45): the [GlowBloomOptions] the last [syncGlow]
     * applied (null before the first sync — the overlay shows "—",
     * not zeros, until a sync has run) and whether post-processing is
     * currently on (on iff glow is on — bloom only runs inside the
     * post chain). Published for the debug overlay / status line to
     * poll (1 Hz). Read on the Swing thread, written on the render
     * thread: `@Volatile` is the whole synchronisation, the same shape
     * as `lastStats`. The bridge has no bloom pass — this publishes the
     * RESOLVED OPTIONS + the post-processing gate only, never a
     * rendered bloom; the Filament bloom application is the WinUI 3
     * shell's M3 remainder (see Glow.kt).
     */
    @Volatile
    var lastGlowBloomOptions: GlowBloomOptions? = null
        private set
    @Volatile
    var lastGlowPostProcessing: Boolean = false
        private set

    /**
     * Render debug filter (mirror cycle 369): the trunk's
     * `RenderDebugFilter` new toggles, in bridge parameters (see
     * [PcRenderDebugFilter]). Set by the WinUI 3 shell / diagnostics
     * overlay; read by [syncGlow], [syncFilamentViewFog], and the
     * dynamic-resolution resolve below. Defaults are all-layers-on
     * except Filament view fog. The bridge has no layer filter in its
     * GL draws, so these toggles gate the RESOLVERS and the published
     * telemetry today — draw gating is the shell's once the sky
     * passes exist.
     */
    @Volatile
    var renderDebugFilter: PcRenderDebugFilter = PcRenderDebugFilter()

    /**
     * Aurora frame input (mirror cycle 369): the bridge-side stand-in
     * for the trunk's `AuroraAtmosphereFrame`. Null until the aurora
     * work lands a frame — the resolvers then fall back to the
     * settings values, exactly the trunk's null-frame behaviour.
     */
    @Volatile
    var auroraFrameInput: PcAuroraFrameInput? = null

    /** The Filament post-process plan the last [syncGlow] resolved (null before the first sync). */
    @Volatile
    var lastFilamentPostProcessPlan: PcFilamentPostProcessPlan? = null
        private set

    /** The Filament view-fog plan the last [syncFilamentViewFog] resolved (null before the first sync). */
    @Volatile
    var lastFilamentViewFogPlan: PcFilamentViewFogPlan? = null
        private set

    /**
     * Render-pipeline telemetry (mirror cycle 369): the trunk's
     * `RenderPipelineTelemetry`, with the GL-side values the bridge
     * can actually report. Backend is the bridge's own GL truth;
     * aurora sky / god rays report false / 0 until the bridge grows
     * those passes (honest zeroes, never Filament values); the
     * refraction pass reports its real texture state. Computed on
     * demand from the last applied plans, so it is never stale past
     * the last frame's sync.
     */
    val renderPipelineTelemetry: PcRenderPipelineTelemetry
        get() {
            val postPlan = lastFilamentPostProcessPlan ?: PcFilamentRenderPolicy.resolvePostProcess(
                glowOn = glowOn,
                settingsBloomStrength = GlowSettings().strength,
                auroraFrame = auroraFrameInput,
                filter = renderDebugFilter,
            )
            val fogPlan = lastFilamentViewFogPlan
            return PcRenderPipelineTelemetry(
                backendLabel = "OpenGL (LWJGL)",
                postProcessingEnabled = postPlan.postProcessingEnabled,
                toneMapping = postPlan.toneMappingLabel,
                bloomEnabled = postPlan.bloomEnabled,
                bloomStrength = postPlan.bloomStrength,
                bloomLevels = postPlan.bloomLevels,
                bloomHighlightClamp = postPlan.bloomHighlightClamp,
                viewFogEnabled = fogPlan?.enabled == true,
                viewFogIblColor = fogPlan?.fogColorFromIbl == true,
                dynamicResolutionEnabled = PcFilamentRenderPolicy.resolveDynamicResolutionEnabled(
                    dynamicResolutionEnabled, renderDebugFilter,
                ),
                maxRenderScalePercent = ((lastRenderResolutionProfile?.maxScale ?: 1f) * 100f).toInt(),
                auroraSkyActive = false,
                godRaysActive = false,
                godRaysStrength = 0f,
                refractionPassActive = refractionPass.textureId != null,
            )
        }

    /** The glow/bloom apply state (see [GlowSync]). */
    private val glowSync = GlowSync()

    /**
     * Projector textures resident this sync (design §6, E-3 material
     * pass, mirror cycle 29): the projection texture ids the last
     * [syncFilamentLights] found held in the eviction store — the
     * [prefetchProjectorTextures] result. Empty before the first sync
     * and after [clearLights]; a textured spot whose texture is still
     * downloading/failed is simply absent until a later sync finds it.
     * Read on the Swing thread, written on the render thread:
     * `@Volatile` is the whole synchronisation, the same shape as
     * `lastStats`. This publishes RESIDENCY only — the bound projector
     * is published separately below.
     */
    @Volatile
    var lastProjectorTextures: Set<Uuid> = emptySet()
        private set

    /**
     * The bound spot-light projector this sync (design §6, E-3 material
     * pass, mirror cycle 31): the [selectBoundProjector] result — the
     * single textured spot whose light is the material-side
     * `postLighting` term, not a Filament entity — plus its projection
     * texture id, for the per-frame `setProjector` bind. Both null when
     * no textured spot is resident. Read on the render thread (the
     * object pass) and the Swing thread (the status line): `@Volatile`
     * is the whole synchronisation, the same shape as `lastStats`.
     */
    @Volatile
    var lastBoundProjector: SpotProjector? = null
        private set
    @Volatile
    var lastBoundProjectorTexture: Uuid? = null
        private set

    /**
     * MESH LOD detail histogram (design §6, mirror cycle 14 — the
     * O-LOD-UI-3 answer): counts of DRAWN mesh objects by the detail
     * the renderer itself resolved this frame, published at the end of
     * each frame for the debug overlay to poll (1 Hz). Null before the
     * first frame — the overlay shows "—", not zeros, until a frame
     * has been counted. Read on the Swing thread (the overlay poll),
     * written on the render thread: `@Volatile` is the whole
     * synchronisation, the same shape as `lastStats`.
     */
    @Volatile
    var lastLodHistogram: LodUi.LodHistogram? = null
        private set
    private val frameLodCounts = IntArray(4)
    private val frameLodSeen = HashSet<Long>()

    /**
     * Record one mesh object's resolved detail for this frame's
     * histogram. Called from [facesFor] on the render thread; an object
     * is counted once per frame (`facesFor` runs in both the opaque and
     * the transparent pass) and only when it is actually drawn — the
     * draw-distance cull in [drawObjects] runs first, so culled objects
     * never reach here. Prim / sculpt / avatar / tree objects carry no
     * LOD and are not counted: the histogram is mesh LOD only (§4.4).
     */
    private fun noteLodDetail(localId: Long, detail: Int) {
        if (frameLodSeen.add(localId)) frameLodCounts[detail.coerceIn(0, 3)]++
    }

    // ------------------------------------------------------------------ frame

    /**
     * Refraction-pass resize seam (mirror cycle 117): (re)resolve the
     * offscreen target at half the viewport size; returns true when
     * the target was (re)created, false when the size is unchanged.
     * Called from [frame] (the bridge's surfaceChanged analogue) and
     * exercised directly by the c117 SelfTest vectors — the renderer
     * owns the pass, the model owns the sizing. The pass renders
     * before the main view in the mono path; today it renders nothing
     * (no GL target yet), so the call below costs a size comparison
     * and no pixel changes.
     */
    fun refractionPassResize(width: Int, height: Int): Boolean =
        refractionPass.resize(width, height)

    /** The refraction pass's current target size, for the status line / SelfTest. */
    fun refractionPassTargetSize(): Pair<Int, Int> =
        refractionPass.targetWidth to refractionPass.targetHeight

    /**
     * The left eye's refraction pass, resized to its eye viewport
     * (mirror cycle 119, Android e5839404): the trunk's
     * `refractionPassLeft.resize(width / 2, height)` in
     * `surfaceChanged` — the pass halves internally, so the target
     * is half the eye viewport, at the stereo aspect (halfW /
     * height) the camera is projected with. No-op once sized.
     */
    fun refractionPassLeftResize(width: Int, height: Int): Boolean =
        refractionPassLeft.resize(width, height)

    /** The left eye pass's current target size, for the status line / SelfTest. */
    fun refractionPassLeftTargetSize(): Pair<Int, Int> =
        refractionPassLeft.targetWidth to refractionPassLeft.targetHeight

    /**
     * The right eye's refraction pass, resized to its eye viewport
     * (mirror cycle 119): the trunk's
     * `refractionPassRight.resize(width - width / 2, height)` — the
     * remainder half, so the two eye viewports always sum to the
     * full width (odd widths give the right eye the extra pixel).
     * No-op once sized.
     */
    fun refractionPassRightResize(width: Int, height: Int): Boolean =
        refractionPassRight.resize(width, height)

    /** The right eye pass's current target size, for the status line / SelfTest. */
    fun refractionPassRightTargetSize(): Pair<Int, Int> =
        refractionPassRight.targetWidth to refractionPassRight.targetHeight

    fun frame(
        session: ViewerSession,
        camera: OrbitCamera,
        width: Int,
        height: Int,
        includeHudOverride: Boolean? = null,
        forceRender: Boolean = false,
    ) {
        if (!glReady || width <= 0 || height <= 0) return
        // Render settings (mirror cycle 116): resolve this frame's
        // V-Sync decision + resolution profile from the live fields and
        // publish them for the Settings status line / debug overlay,
        // then apply the LIVE frame gate — the trunk's
        // `WorldRenderer.doFrame` gate via
        // `AdaptiveVSyncController.shouldRenderFrame`. With the defaults
        // (adaptive, desktop plugged-in, battery saver off) the decision
        // interval is 1, so the gate is a no-op and every frame renders;
        // battery saver (or a constrained/eco decision) skips alternate
        // vsync ticks to hold 30 FPS. The OTHER 30-FPS gate
        // (`WorldRenderOptimization.shouldRenderFrame`) is test-only dead
        // code on the trunk and is never called here (trap T116-6).
        // The gate runs BEFORE any GL work, so a skipped frame costs no
        // eviction clock, media drain, or draw.
        val frameNowNs = System.nanoTime()
        val telemetry = PcPowerMonitor.desktopDefault(batterySaverEnabled)
        val decision = vsyncController.resolve(vsyncMode, telemetry.refreshRateHz, telemetry.powerState)
        lastVSyncDecision = decision
        lastRenderResolutionProfile = PcRenderOptimization.resolveRenderResolutionProfile(
            PcFilamentRenderPolicy.resolveDynamicResolutionEnabled(dynamicResolutionEnabled, renderDebugFilter),
            drawDistance.toFloat(), maxDrawnObjects, batterySaverEnabled,
        )
        if (!forceRender && !PcAdaptiveVSyncController.shouldRenderFrame(frameNowNs, lastRenderedFrameNanos, decision)) return
        lastRenderedFrameNanos = frameNowNs
        if (vaoId != 0) {
            GL30.glBindVertexArray(vaoId)
            faceStateCache.onExternalVaoBind(vaoId)
        }
        frameActiveFaces.clear()
        // Region-change / teleport geometry trim: release inactive cached meshes immediately.
        val currentRegionName = session.region.value?.name
        if (currentRegionName != null && lastRegionName != null && currentRegionName != lastRegionName) {
            primCache.trim(aggressive = true, activeFaces = emptySet())
            geometryStore.destroy()
            sweepRetiredGeometry()
        }
        lastRegionName = currentRegionName
        // Eviction clock (design §6): one frame per render, so a burst
        // of arrivals does not stall one frame and last-used ages.
        texStore.beginFrame()
        geometryStore.beginFrame()
        geometryUploadsThisFrame = 0
        // Object-media frames (design §6, Phase 5 playback, mirror cycle 67):
        // drain the session's decoded frames and upload each dirty rect
        // into its media texture — the trunk's `WorldRenderer` drain.
        drainMediaFrames()
        val env = sampleEnvironment(session)
        val horizon = env.sky.blueHorizon
        GL11.glViewport(0, 0, width, height)
        lastViewportWidth = width
        lastViewportHeight = height
        // Refraction screen-sample pass (mirror cycle 117, Android
        // 9ec76b87 — the render-target pass scaffold): the trunk's
        // `surfaceChanged` resize, on the bridge — `frame()` is the
        // per-frame entry that knows width/height. The pass renders
        // the behind-water scene (layer 0 only) into its half-res
        // target BEFORE the main view, in the mono path only; the main
        // frame below draws layer 0 + water by construction (the water
        // draws are unconditional in the transparent pass — the bridge
        // has no layer filter in its GL draws, so the main View's
        // opt-in to the water layer is implicit). Today the pass
        // renders nothing (no GL target yet — [PcRefractionPass.render]
        // returns false), so this call costs a size comparison and no
        // pixel changes; the texture is consumed by the lit program
        // since mirror cycle 118 (the refraction block, gated on
        // `uUseRefraction`), but the gate stays 0 until the GL half
        // creates a real target.
        refractionPassResize(width, height)
        // Per-eye refraction passes (mirror cycle 119, Android
        // e5839404): the trunk's `surfaceChanged` eye resizes — each
        // eye pass at its eye viewport (width/2 and width-width/2, so
        // the halves sum to the full width and the right eye takes the
        // extra pixel on odd widths). The passes halve internally, so
        // each eye target is half its eye viewport — the same half-res
        // rule as the mono pass, at the stereo aspect the camera is
        // projected with. No-op once sized; the passes are ready
        // whenever the mono pass is, so the stereo branch never binds
        // a null eye texture. Today they render nothing (no GL target
        // yet), so these calls cost size comparisons and no pixels.
        refractionPassLeftResize(width / 2, height)
        refractionPassRightResize(width - width / 2, height)

        val view = camera.viewMatrix()
        val proj = Mat4.perspective(fovRadians, width.toFloat() / height.toFloat(), 0.1f, FAR_CLIP)
        // The one scene light (design §6, E-1): sun / moon / straight down
        // and black — derived from the sampled state, never from
        // EnvSample.lightColor/lightDirection, which fall back to the
        // below-horizon moon when neither body is up. Composes with the
        // 6.0.3 fallback: FALLBACK_ENV is a plain EnvSample, so this
        // derivation runs identically on it and can never throw here.
        val (lightDir, lightDiffuse) = sceneLight(env.state)
        val sunDir = lightDir
        val sunLen = kotlin.math.sqrt(sunDir[0] * sunDir[0] + sunDir[1] * sunDir[1] + sunDir[2] * sunDir[2]).coerceAtLeast(1e-6)
        val sun = floatArrayOf((sunDir[0] / sunLen).toFloat(), (sunDir[1] / sunLen).toFloat(), (sunDir[2] / sunLen).toFloat())
        val sunColor = lightDiffuse
        // E-6 SH ambient (design §6, mirror cycle 54): the scene ambient is the
        // RAW sky ambient by day (ShAmbient.sceneAmbient) — the viewer's AMBIENT
        // uniform is getTotalAmbient() (raw); the cloud-shadow raise is re-applied
        // in-shader for the analytic amblit term only and never reaches the probe
        // scale, so the IBL-intensity path must not carry it. The water draw
        // below takes the RAISED sunAmbient instead (ShAmbient.waterAmbient —
        // the flat analogue of the viewer's raised amblit for water). The
        // base-seed core is still pre-E-6 (its EnvSample.ambientColor is the
        // raised value), so the bridge applies the split itself and never reads
        // env.ambientColor here.
        val ambient = ShAmbient.sceneAmbient(env)
        val waterAmbient = ShAmbient.waterAmbient(env)
        // Analytic amblit term (design §6, E-6 remainder, mirror cycle 59):
        // the per-frame bind for the lit materials, resolved from the same
        // sample that feeds uAmbient above — the trunk's
        // `WorldRenderer.syncEnvironment` order is relight-then-reamblit;
        // the bridge has no relight, so the resolve sits here, after the
        // ambient split and before the draws. The input is the RAW scene
        // ambient (ShAmbient.sceneAmbient — never env.ambientColor, which
        // the pre-E-6 base-seed raises; see the cycle-57 input rule) and
        // the sky's cloud_shadow; the probe scale is 1.0 (auto-adjust)
        // until the base lands Sky.reflectionProbeAmbiance. Unconditional
        // on the dynamic-sky IBL flag: amblit is the analytic ambient the
        // viewer always applies (softenLightF); at the default scale the
        // weight is 0 and the additive vanishes.
        currentAmblitBind = Amblit.resolveBind(
            ambient, env.sky.cloudShadow, Amblit.PROBE_AMBIANCE_AUTO_ADJUST,
        )
        val eye = camera.eye()

        refreshItems(session, camera)
        // Killer Frost water prims (mirror cycle 85): the plan feed runs
        // every frame — a description landing in propertiesStore does not
        // bump the scene version, so the version-gated refreshItems above
        // would never see it.
        refreshWaterPrimPlans(session, env.water, eye)
        // Reflections cubemap source (mirror cycle 93): the trunk's
        // `WorldRenderer.syncEnvironment` order — rebuild first (throttled
        // to 1 Hz inside the manager, D93-7), then the prim-water sync,
        // then the region-water sync (C91-4), all from this frame's sample.
        // The manager returns false when the sky is unchanged, so this is
        // a no-op most frames; when it rebuilds, the fresh GL id flows into
        // both binds in the same sync (the water uses the previous sync's
        // cubemap for one sync after a rebuild, exactly as on the trunk —
        // the same sky either way, no pop). `destroyRetired` runs after
        // the binds: the retired id is only deleted once the new id is
        // recorded in every consumer's state, and the draws read that state.
        val activeReflectionsConsumer = hasActiveReflectionsConsumer(
            hasRegionWater = waterGpu != null || session.heightmap.patchCount > 0,
        )
        reflectionsManager.update(
            env,
            System.nanoTime(),
            LwjglCubemapGl,
            hasActiveConsumer = activeReflectionsConsumer,
        )
        syncWaterPrimEnvironmentMap(reflectionsManager.reflections)
        syncRegionWaterEnvironmentMap(reflectionsManager.reflections)
        // Screen-space refraction (mirror cycle 118): the trunk's
        // `WorldRenderer.syncEnvironment` refraction lines, beside the
        // cubemap bind above — the behind-water texture bound to the
        // region water and every prim-water instance in the same sync.
        // Null until the GL half lands (the pass has no target yet), so
        // both binds resolve no-change and the `uUseRefraction` guard
        // stays 0. Leaving stereo restores the mono texture first
        // (mirror cycle 119 — see [restoreMonoRefractionMap]); the
        // mono sync that follows is then a no-change through the
        // identity gate when the restore already bound it.
        restoreMonoRefractionMap()
        bindWaterRefractionMap(refractionPass.textureId)
        reflectionsManager.destroyRetired(LwjglCubemapGl)
        // Punctual lights (E-3, non-deferred): the bridge renderer is the
        // forward path, so the non-deferred cap (closest 6) and the
        // non-deferred max_dist (min of far clip and 80 m) apply. The
        // fader runs the viewer's UPDATE/FIND/INSERT + fade tick over the
        // store's candidates and returns the frame's lights with their
        // visibility already applied — a new light is invisible on its
        // first frame and fully visible 0.2 s later (LIGHT_FADE_TIME).
        // The store is empty until the base export lands, so this
        // uploads zero lights.
        val nowNs = System.nanoTime()
        val frameInterval = if (lastFrameNs < 0L) 1f / 60f
            else ((nowNs - lastFrameNs).toFloat() / 1_000_000_000f).coerceAtLeast(0f)
        lastFrameNs = nowNs
        // Displacer cuts (mirror cycle 89): the wake clock — seconds
        // since the first frame, from the same nanoTime clock (T89-6).
        if (frameStartNs < 0L) frameStartNs = nowNs
        frameTimeSec = (nowNs - frameStartNs) / 1_000_000_000f
        currentPunctual = lightFader.update(
            lightStore.candidates(), eye, FAR_CLIP, deferred = false, frameInterval = frameInterval,
        )
        // Filament light-entity sync (E-3 renderer remainder, mirror
        // cycle 19; spot shadows, mirror cycle 25): the Android trunk's
        // syncLights reconcile, on the scene-version / 500 ms cadence —
        // the fade tick above is per-frame, the entity reconcile is
        // not. Spec-only in the bridge (no Filament backend); the
        // count lands in the status line so the gap stays visible.
        syncFilamentLights(camera)
        // Sun shadow-map sync (design §6, E-7 sun shadows, mirror
        // cycle 39): the trunk's syncSunShadows, on the bridge — the
        // viewer 4-split CSM for this frame's camera + light direction.
        // The bridge's `sun` is the direction TOWARDS the light (E-1);
        // the split formula takes the direction the light TRAVELS, so
        // it is negated here, exactly as the trunk negates
        // `Lighting.lightDir`. Spec-only (no Filament backend); the
        // resolved options + caster land in the status line.
        syncSunShadows(camera, Vec3(-sun[0], -sun[1], -sun[2]), width, height)
        // Glow / bloom (design §6, E-5, mirror cycle 45): the trunk's
        // syncGlow, on the bridge — the Filament built-in bloom options
        // for the current glow flag, applied-options-gated by GlowSync
        // (the options only move when the flag flips). Spec-only (no
        // Filament backend, no uGlow additive in the bridge shaders —
        // K-M45-1); the resolved options + post-processing state land
        // in the status line.
        syncGlow()
        // Filament view-fog plan (mirror cycle 369): the trunk's
        // syncAuroraFog, on the bridge — resolved + published beside
        // the glow sync; spec-only (see syncFilamentViewFog).
        syncFilamentViewFog()

        // Region water height (design §6, E-4 underwater, mirror cycle 32;
        // the trunk's WorldRenderer reads the same RegionHandshake value,
        // default 20): the water-fog plane for this frame's object passes.
        val waterHeight = session.region.value?.waterHeight ?: 20f

        // 1) Sun shadow depth pass (alpha-masked static & rigged shadow casters).
        renderSunShadowPass(session, eye, sun)

        // 2) Offscreen planar mirror pass with Eric Lengyel oblique near-plane clipping.
        renderPlanarMirrorPass(
            session, camera, width, height, sun, sunColor, ambient, waterAmbient, horizon, env.water, waterHeight,
        )

        val photoSettings = session.photoSettings.value
        // 3) Main linear HDR offscreen pass (RGBA16F) with ACES tone mapping resolve.
        val useHdr = hdrFbo.ensureSize(width, height)
        val usingPostFbo = if (useHdr) false else postProcess.beginSceneIfNeeded(photoSettings, width, height)
        linearOutputActive = useHdr
        if (useHdr) {
            hdrFbo.bind()
        } else if (!usingPostFbo) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
            GL11.glViewport(0, 0, width, height)
        }
        val clearR = if (useHdr) PcGl33Pipeline.srgbToLinear(horizon[0].toFloat()) else horizon[0].toFloat()
        val clearG = if (useHdr) PcGl33Pipeline.srgbToLinear(horizon[1].toFloat()) else horizon[1].toFloat()
        val clearB = if (useHdr) PcGl33Pipeline.srgbToLinear(horizon[2].toFloat()) else horizon[2].toFloat()
        GL11.glClearColor(clearR, clearG, clearB, 1f)
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)

        // Resolve unified per-frame particle / grass / light budgets.
        val effectsBudget = PcEffectsBudgetResolver.resolve(
            presetLevel = effectsPresetLevel,
            drawDistanceMeters = drawDistance.toFloat(),
            throttled = batterySaverEnabled,
        )
        effectsFrameCounter++

        drawTerrain(session, view, proj, sun, sunColor, ambient, horizon, eye)
        // Instanced grass tufts (drawn after terrain, before transparent pass).
        drawInstancedGrass(session, view, proj, sun, sunColor, ambient, horizon, eye, effectsBudget)

        // LOD histogram (mirror cycle 14): reset before the object
        // passes, publish after both of them — the counts cover the
        // whole frame, opaque + transparent, exactly once per object.
        frameLodCounts.fill(0)
        frameLodSeen.clear()
        lastRiggedAvatarsDrawn = 0

        // Opaque objects first, then the transparent pass (water + particles included).
        drawObjects(session, view, proj, sun, sunColor, ambient, horizon, eye, transparent = false, env.water, waterHeight)
        GL11.glEnable(GL11.GL_BLEND)
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
        GL11.glDepthMask(false)
        drawWater(session, view, proj, sun, sunColor, waterAmbient, horizon, eye, env.water)
        drawWaterPrims(view, proj, sun, sunColor, waterAmbient, horizon, eye, height)
        drawObjects(session, view, proj, sun, sunColor, ambient, horizon, eye, transparent = true, env.water, waterHeight)
        drawInstancedParticles(session, camera, view, proj, eye, frameInterval, effectsBudget)
        lastLodHistogram = LodUi.LodHistogram(
            frameLodCounts[0], frameLodCounts[1], frameLodCounts[2], frameLodCounts[3],
        )
        GL11.glDepthMask(true)
        GL11.glDisable(GL11.GL_BLEND)
        // Resolve linear HDR framebuffer via ACES tone mapping (into the post-processing
        // FBO when PhotoTools effects are active, or directly to the sRGB backbuffer).
        val compositePostFbo = if (useHdr) {
            val postActive = postProcess.beginSceneIfNeeded(photoSettings, width, height)
            if (postActive) {
                postProcess.blitDepthFrom(hdrFbo.fbo, width, height)
                hdrFbo.drawToneMapToScreen(
                    toneMapProg,
                    toneMapU,
                    hdrExposure,
                    width,
                    height,
                    targetFbo = postProcess.framebufferId,
                )
            } else {
                hdrFbo.drawToneMapToScreen(toneMapProg, toneMapU, hdrExposure, width, height)
            }
            postActive
        } else {
            usingPostFbo
        }
        linearOutputActive = false

        if (compositePostFbo) {
            val sunScreen = PcPostProcessPipeline.projectSunToScreenInto(eye, sun, view, proj, scratchSunScreen)
            postProcess.endSceneAndComposite(
                settings = photoSettings,
                width = width,
                height = height,
                nearClip = 0.1f,
                farClip = FAR_CLIP,
                sunScreenX = sunScreen[0],
                sunScreenY = sunScreen[1],
                sunVisibility = sunScreen[2],
                sunColor = sunColor,
            )
            if (vaoId != 0) GL30.glBindVertexArray(vaoId)
        }
        // HUD overlay pass (contract §4): after the whole world frame,
        // depth cleared (never colour), orthographic screen space.
        drawHudOverlay(width, height, sun, sunColor, ambient, horizon, includeHudOverride)

        // End-of-frame deferred retirement of evicted LRU geometry buffers on the GL render thread.
        sweepRetiredGeometry()

        val statsNowMs = System.currentTimeMillis()
        if (shouldRefreshStats(statsNowMs)) {
            lastStatsFormattedAtMs = statsNowMs
            lastStats = formatStatsLine(session)
        }
    }

    internal fun shouldRefreshStats(nowMs: Long): Boolean =
        lastStats.isEmpty() || lastStatsFormattedAtMs == Long.MIN_VALUE || nowMs - lastStatsFormattedAtMs >= STATS_REFRESH_MS

    internal fun markStatsRefreshedForTest(nowMs: Long, stats: String) {
        lastStatsFormattedAtMs = nowMs
        lastStats = stats
    }

    private fun formatStatsLine(session: ViewerSession): String {
        val regionName = session.region.value?.name ?: "…"
        return "Region $regionName — ${items.size} objects in view set" +
            (if (skippedByCap > 0) " ($skippedByCap beyond the draw cap)" else "") +
            (if (skippedHidden > 0) " ($skippedHidden hidden: derendered/blacklisted)" else "") +
            (if (lightObjects > 0) ", $lightObjects carry a light block" else "") +
            // Filament lights (E-3 renderer remainder, mirror cycle 19):
            // the entity-sync count, spec-only in the bridge — 0 until
            // the base E-3 port lands the 0x20/0x40 payloads.
            ", filament lights ${filamentLightSync.lightCount} (spec-only)" +
            // Projector textures (E-3 material pass, mirror cycles 29/31):
            // the resident projection textures this sync — 0 until
            // the base E-3 port lands and a textured spot's texture
            // is fetched — plus the bound projector, whose light is the
            // material-side `postLighting` term, not a Filament entity.
            ", projectors ${lastProjectorTextures.size} resident" +
                (lastBoundProjector?.let { " (bound ${it.localId})" } ?: "") +
            // Sun shadows (design §6, E-7, mirror cycle 39): the
            // resolved CSM options + caster toggle, spec-only in the
            // bridge — "—" until the first sync, then on/off + the
            // square map size. No shadow map is rendered here.
            (lastSunShadowOptions?.let { ", sun shadows ${if (lastSunShadowCaster) "on" else "off"} (${it.mapSize}px, 4 splits)" } ?: ", sun shadows —") +
            // Glow / bloom (design §6, E-5, mirror cycle 45): the
            // resolved Filament bloom options + post-processing gate,
            // spec-only in the bridge — "—" until the first sync, then
            // on/off + strength/resolution/levels. No bloom pass is
            // rendered here (K-M45-1).
            (lastGlowBloomOptions?.let { ", glow ${if (it.enabled) "on" else "off"} (bloom ${it.strength}, ${it.resolution}px, ${it.levels} levels)" } ?: ", glow —") +
            (if (waterPrimDrawnCount > 0) ", water prims $waterPrimDrawnCount drawn" else "") +
            // Reflections cubemap bind (mirror cycle 91): how many live
            // prim-water instances start bound to the cubemap — 0 until
            // one lands (F91-1), so this stays silent until then.
            (waterPrimEnvMap.values.count { it != null }.let { if (it > 0) ", prim water env $it bound" else "" }) +
            // Reflections cubemap bind for region water (mirror cycle 93,
            // C91-4): the region-water bind state — silent until the first
            // cubemap lands, then the bound id's presence, beside the
            // prim-water count above.
            (regionWaterEnvTextureId?.let { ", region water env bound" } ?: "") +
            // Underwater variant (mirror cycle 92): how many live
            // prim-water instances the eye is inside right now — 0 is the
            // common case and stays silent.
            (waterPrimUnderwater.values.count { it }.let { if (it > 0) ", prim water underwater $it" else "" }) +
            (if (waterPrimWallsDrawnCount > 0) ", water prim walls $waterPrimWallsDrawnCount drawn" else "") +
            (if (waterPrimDisplacerCuts.isNotEmpty()) ", displacers ${waterPrimDisplacerCuts.size}" else "") +
            ", terrain patches ${session.heightmap.patchCount}/256" +
            // Texture stats (design §6): the session window's status
            // line carries the eviction store's diagnostics, so an
            // unbounded texture map is visible instead of silent.
            ", textures ${texStore.textureCount} (${texStore.textureBytesUsed / 1024 / 1024} MiB)" +
            // HUD attachments (contract §§2–3): worn HUD roots and
            // whether one is displayed — 0 worn is the common case and
            // stays silent.
            (if (hudRootIds.isNotEmpty()) ", HUD ${hudRootIds.size} worn" +
                (if (hudDisplay.visibleHudIds.isNotEmpty()) ", ${hudDisplay.visibleHudIds.size} displayed" else ", none displayed") else "")
    }

    private var sampleFailureReported = false

    /**
     * The environment for this frame. Sampling must never kill the
     * frame (6.0.3): before 6.0.3 the PC jar shipped without the base's
     * bundled Windlight presets, so the fallback environment's
     * sample() threw "missing windlight preset A-12AM" here, frame()
     * died before glClear, and the canvas stayed unpainted gray for
     * the whole session. On ANY sampling failure, report it once and
     * draw with the hard-coded fallback sky instead.
     */
    private fun sampleEnvironment(session: ViewerSession): EnvSample {
        return try {
            val nowSec = System.currentTimeMillis() / 1000.0
            val sample = environmentOverride?.invoke(nowSec)
                ?: session.environment.value.sample(nowSec)
            sampleFailureReported = false
            sample
        } catch (t: Throwable) {
            if (!sampleFailureReported) {
                sampleFailureReported = true
                AppLog.error("3D environment sample failed; using fallback sky", t)
                onWarning("Using fallback sky lighting")
            }
            FALLBACK_ENV
        }
    }

    private fun refreshItems(session: ViewerSession, camera: OrbitCamera) {
        val store = session.scene
        if (store.version == itemsVersion) return
        itemsVersion = store.version
        val snapshot = store.snapshot()
        val all = ArrayList<Item>()
        skippedParticles = 0; skippedGrass = 0; skippedHidden = 0
        for (o in snapshot) {
            // U-51 Pass-1 enforcement: the core's isHidden predicate
            // (session derender OR any candidate asset blacklisted) —
            // the draw list skips the object entirely, HUDs included.
            if (session.isHidden(o)) { skippedHidden++; continue }
            val wt = store.worldTransform(o) ?: continue
            all += Item(o, wt.first, wt.second)
        }
        // HUD separation (contract §2): the own agent's HUD linksets
        // leave the world draw list here, before the cap, and are held
        // for the overlay pass only. Roots come from the base
        // AttachmentStore (only the local agent's HUDs are ever built —
        // contract §1); membership is the pure parent-chain filter in
        // Hud.separate. Other avatars' attachments stay in the world
        // list exactly as before.
        val selfId = session.selfId
        val hudAttachments = if (selfId != null) session.attachments.hudAttachments(selfId) else emptyList()
        val orderedHudRootIds = hudAttachments.mapNotNull { it.objectLocalId.takeIf { id -> id != 0L } }.distinct()
        hudRootIds = orderedHudRootIds.toSet()
        hudPointByRoot = hudAttachments.mapNotNull { a ->
            a.objectLocalId.takeIf { it != 0L }?.let { it to a.point }
        }.toMap()
        val (worldObjs, hudObjs) = Hud.separate(snapshot, hudRootIds)
        val hudIds = hudObjs.mapTo(HashSet()) { it.localId }
        hudLocalIdsSnapshot = hudIds
        hudItems = all.filter { it.obj.localId in hudIds }
        val worldItems = ArrayList(all.filter { it.obj.localId !in hudIds })
        // Multi-HUD reconciliation: auto-display all newly worn non-'#'
        // HUDs (including multiple HUDs at login), preserve manual hide
        // choices for already-worn HUDs, and prune detached HUDs.
        val byLocalId = snapshot.associateBy { it.localId }
        val candidates = orderedHudRootIds.mapNotNull { rootId ->
            val rootObj = byLocalId[rootId] ?: return@mapNotNull null
            val name = rootObj.fullId?.let { session.propertiesStore[it]?.name } ?: ""
            Hud.HudCandidate(rootId, name)
        }
        val selectable = Hud.selectableHuds(candidates)
        hudCandidatesSnapshot = selectable
        hudDisplay.reconcileWornHuds(selectable.map { it.rootLocalId })
        if (worldItems.size > maxDrawnObjects) {
            worldItems.sortBy { distanceSq(it.pos, camera.target) }
            skippedByCap = worldItems.size - maxDrawnObjects
            items = worldItems.subList(0, maxDrawnObjects)
        } else {
            skippedByCap = 0
            items = worldItems
        }
        // Light-carrying objects (E-3): the base reports only presence
        // (SimObject.hasLight) — the parameters are not decoded yet, so
        // this count is the honest live signal, not a light count.
        lightObjects = items.count { it.obj.hasLight }
    }

    /**
     * Killer Frost water prims — the plan feed (mirror cycle 85, spec §5
     * step 6): per drawn object, note the U+2800 marker in `obj.text`
     * (T85: `SimObject.text` IS the hover-text channel), offer the
     * description fetch once per marker appearance through
     * [waterPrimFetch] (the panel's `requestObjectProperties` call), and
     * once the description has landed in `propertiesStore`, parse it and
     * cache the [WaterPrimRender.planFor] result at the item's world
     * transform (the linkset chain is already resolved in [Item.pos] /
     * [Item.rot]). Mesh/sculpt prims plan from the fetched asset supply
     * ([cpuFacesForPick] + [PcWaterPrimMesh.triangulated], mirror cycle
     * 106) — while the asset downloads the prim stays plan-less and is
     * retried on a later frame. Marked prims with no description yet stay plan-less
     * and render normally; a dropped marker clears the cached plan.
     * Avatars and attachments never enter the feed. A later description
     * change does not invalidate the cached plan — the marker must
     * toggle (tracker re-fetch) for a re-plan.
     */
    private fun refreshWaterPrimPlans(session: ViewerSession, eepWater: Water, eye: Vec3) {
        val presentFull = HashSet<Uuid>()
        val presentLocal = HashSet<Long>()
        for (item in items) {
            val o = item.obj
            val fullId = o.fullId ?: continue
            presentFull += fullId
            presentLocal += o.localId
            val isInWorld = !o.isAvatar && !session.scene.isAttachment(o)
            when (val event = waterPrimTracker.note(fullId, WaterPrim.isWaterMarker(o.text), isInWorld)) {
                is WaterPrimTracker.Event.Fetch -> {
                    // The fetch "goes out" when the callback is invoked:
                    // the panel launches requestObjectProperties at once
                    // (no batch bound on this bridge), so mark it fetched
                    // here. With no callback wired (SelfTest), leave it
                    // pending — the tracker re-offers it next frame.
                    val fetch = waterPrimFetch
                    if (fetch != null) {
                        fetch(event.objectId)
                        waterPrimTracker.markFetched(event.objectId)
                    }
                }
                is WaterPrimTracker.Event.Clear -> waterPrimPlans.remove(o.localId)
                is WaterPrimTracker.Event.None -> {}
            }
            if (waterPrimTracker.isMarked(fullId) && waterPrimPlans.planFor(o.localId) == null) {
                val description = session.propertiesStore[fullId]?.description ?: continue
                val settings = WaterPrim.parseDescription(description)
                // Mesh/sculpt supply (mirror cycle 106): the fetched
                // asset's faces, triangulated so the plan's per-face
                // surface test works per triangle. While the asset is
                // still downloading cpuFacesForPick returns null and the
                // prim is planned on a later sync (the fetchers request
                // each asset once) — the `continue` leaves the plan
                // absent, so the next frame retries; never fall back to
                // the parametric volume for a sculpt/mesh prim.
                val mesh = if (o.sculpt != null) {
                    val faces = cpuFacesForPick(o, kotlin.math.sqrt(distanceSq(item.pos, eye))) ?: continue
                    PcWaterPrimMesh.triangulated(PrimMesh(faces))
                } else {
                    PrimVolume.build(o.params, WATER_PRIM_PLAN_MESH_DETAIL)
                }
                val plan = WaterPrimRender.planFor(o, settings, mesh, eepWater, item.pos, item.rot)
                waterPrimPlans.put(o.localId, plan)
                // Draw half (mirror cycle 87): a Water plan carries its
                // footprint with it — built here from the same mesh, so the
                // draw never rebuilds geometry. Non-water plans drop any
                // stale footprint (a prim that stops being water).
                if (plan is WaterPrimRender.Plan.Water) {
                    // Underwater variant (mirror cycle 92): the plan-time
                    // mesh rides with the plan, so the draw can evaluate
                    // the parity test every frame without rebuilding
                    // geometry (D92-3).
                    waterPrimMeshes[o.localId] = mesh
                    waterPrimFootprints[o.localId] =
                        WaterPrimRender.surfaceFootprint(plan, mesh, item.pos, item.rot, o.scale)
                    // Side walls (mirror cycle 88): a Water plan carries its
                    // walls with it — built here from the same mesh, so the
                    // draw never rebuilds geometry. Empty unless the plan is
                    // a finite box. Non-water plans drop any stale walls (a
                    // prim that stops being water).
                    waterPrimWalls[o.localId] =
                        WaterPrimRender.wallGeometry(plan, mesh, item.pos, item.rot, o.scale)
                    waterPrimDisplacerCuts.remove(o.localId)
                } else if (plan is WaterPrimRender.Plan.Displacer) {
                    waterPrimMeshes.remove(o.localId)
                    waterPrimFootprints.remove(o.localId)
                    waterPrimWalls.remove(o.localId)
                    // Displacer cuts (mirror cycle 89, supply lifted in
                    // cycle 106): the world-space footprint + Z range for
                    // this displacer, built here from the same mesh the
                    // plan used — the draw filters it per water level
                    // (cutsForLevel). Sculpt/mesh displacers resolve
                    // through the same supply as sculpt water
                    // (bounds-based), so the sculpt gate that used to
                    // live here (T89-5) is gone.
                    WaterPrimRender.displacerCut(o, settings, mesh, item.pos, item.rot, o.scale)
                        ?.let { waterPrimDisplacerCuts[o.localId] = it }
                        ?: waterPrimDisplacerCuts.remove(o.localId)
                } else {
                    waterPrimMeshes.remove(o.localId)
                    waterPrimFootprints.remove(o.localId)
                    waterPrimWalls.remove(o.localId)
                    waterPrimDisplacerCuts.remove(o.localId)
                }
            }
        }
        waterPrimTracker.prune(presentFull)
        waterPrimPlans.prune(presentLocal)
        waterPrimMeshes.keys.retainAll(presentLocal)
        waterPrimUnderwater.keys.retainAll(presentLocal)
        waterPrimWind.keys.retainAll(presentLocal)
        waterPrimFootprints.keys.retainAll(presentLocal)
        waterPrimWalls.keys.retainAll(presentLocal)
        waterPrimDisplacerCuts.keys.retainAll(presentLocal)
    }

    /**
     * Compile the ordered back-to-front list of visible HUD layers with
     * resolved linkset transforms, bounds, anchor + root-offset fits,
     * model matrices, screen rectangles, and per-prim AABBs on `renderThread`.
     */
    private fun compileHudLayoutSnapshot(
        viewportW: Int,
        viewportH: Int,
        show: Boolean,
        stateRevision: Long,
    ): HudLayoutSnapshot {
        if (!show || viewportW <= 0 || viewportH <= 0) {
            return HudLayoutSnapshot(
                itemsVersion = itemsVersion,
                stateRevision = stateRevision,
                viewportW = viewportW,
                viewportH = viewportH,
                showHudAttachments = show,
                layers = emptyList(),
                itemById = emptyMap(),
            )
        }
        val visibleIds = hudDisplay.visibleHudIds
        if (visibleIds.isEmpty() || hudItems.isEmpty()) {
            return HudLayoutSnapshot(
                itemsVersion = itemsVersion,
                stateRevision = stateRevision,
                viewportW = viewportW,
                viewportH = viewportH,
                showHudAttachments = show,
                layers = emptyList(),
                itemById = emptyMap(),
            )
        }
        val allHudObjs = ArrayList<SimObject>(hudItems.size)
        val itemById = HashMap<Long, Item>(hudItems.size * 2)
        for (item in hudItems) {
            allHudObjs += item.obj
            itemById[item.obj.localId] = item
        }
        val aspect = (viewportW.toFloat() / viewportH.toFloat()).coerceAtLeast(0.1f)
        val out = ArrayList<HudPicker.HudPickLayer>(visibleIds.size)
        for (rootId in visibleIds) {
            val memberObjs = Hud.linksetMembers(allHudObjs, rootId)
            if (memberObjs.isEmpty()) continue
            val transforms = Hud.linksetTransforms(memberObjs)
            val bounds = Hud.linksetBounds(memberObjs, transforms) ?: continue
            val point = hudPointByRoot[rootId] ?: app.linkpoint.core.scene.AttachmentPoint.HudCenter
            val rootOffset = memberObjs.firstOrNull { it.localId == rootId }?.position ?: Vec3.ZERO
            val transform = hudDisplay.transformFor(rootId)
            val fit = Hud.fit(bounds, transform, point, aspect, rootOffset)
            val hudModel = fit.modelMatrix()
            val screenRect = Hud.layerScreenRect(bounds, fit, viewportW, viewportH)
            val primAabbs = Hud.linksetPrimAabbs(memberObjs, transforms)
            out += HudPicker.HudPickLayer(
                rootLocalId = rootId,
                point = point,
                members = memberObjs,
                bounds = bounds,
                fit = fit,
                transforms = transforms,
                hudModel = hudModel,
                screenRect = screenRect,
                primAabbs = primAabbs,
            )
        }
        return HudLayoutSnapshot(
            itemsVersion = itemsVersion,
            stateRevision = stateRevision,
            viewportW = viewportW,
            viewportH = viewportH,
            showHudAttachments = show,
            layers = out,
            itemById = itemById,
        )
    }

    /**
     * Reuse the cached [HudLayoutSnapshot] on `renderThread` whenever
     * `itemsVersion`, `hudDisplay.stateRevision`, viewport dimensions, and
     * `showHudAttachments` are unchanged; otherwise rebuild and atomically
     * publish the new immutable snapshot via [hudLayoutSnapshot].
     */
    private fun ensureHudLayoutSnapshot(viewportW: Int, viewportH: Int): HudLayoutSnapshot {
        val show = showHudAttachments
        val rev = hudDisplay.stateRevision
        val cur = hudLayoutSnapshot
        if (cur.itemsVersion == itemsVersion &&
            cur.stateRevision == rev &&
            cur.viewportW == viewportW &&
            cur.viewportH == viewportH &&
            cur.showHudAttachments == show
        ) {
            return cur
        }
        val next = compileHudLayoutSnapshot(viewportW, viewportH, show, rev)
        hudLayoutBuildCount++
        hudLayoutSnapshot = next
        return next
    }

    /** Test hook: seed render-thread HUD state without an OpenGL context. */
    internal fun seedHudStateForTest(
        version: Long,
        objs: List<SimObject>,
        pointByRoot: Map<Long, app.linkpoint.core.scene.AttachmentPoint>,
    ) {
        itemsVersion = version
        hudItems = objs.map { Item(it, it.position, it.rotation) }
        hudPointByRoot = pointByRoot
    }

    /** Test hook: run the render-thread HUD layout cache check/publish path without GL. */
    internal fun syncHudLayoutForTest(viewportW: Int, viewportH: Int): List<HudPicker.HudPickLayer> =
        ensureHudLayoutSnapshot(viewportW, viewportH).layers

    /**
     * The multi-HUD overlay pass: drawn after the world frame,
     * composited over it. Iterates all visible HUD layers in
     * back-to-front order, positioning each HUD using its attachment-point
     * anchor, linkset root offset, and per-HUD transform, and clears the
     * depth buffer between HUD layers so front HUDs cleanly occlude back
     * HUDs and world geometry never occludes HUDs.
     */
    private fun drawHudOverlay(
        width: Int, height: Int,
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, horizon: DoubleArray,
        includeHudOverride: Boolean? = null,
    ) {
        val snap = when (includeHudOverride) {
            false -> return
            true -> if (showHudAttachments) {
                ensureHudLayoutSnapshot(width, height)
            } else {
                compileHudLayoutSnapshot(width, height, show = true, stateRevision = hudDisplay.stateRevision)
            }
            null -> ensureHudLayoutSnapshot(width, height)
        }
        val layers = snap.layers
        if (layers.isEmpty()) return
        val itemById = snap.itemById
        val aspect = (width.toFloat() / height.toFloat()).coerceAtLeast(0.1f)

        GL20.glUseProgram(litProg)
        faceStateCache.invalidateUniforms()
        setMatrix(litU, "uView", Mat4.identity())
        setMatrix(litU, "uProj", Hud.orthoProjection(aspect))
        setLitLighting(sun, sunColor, ambient, horizon, Vec3.ZERO)
        setProjector(litU)
        // No water fog in screen space.
        GL20.glUniform1f(litU["uUseWaterFog"] ?: -1, 0f)
        GL20.glUniform1i(litU["uTex"] ?: -1, 0)
        for (layer in layers) {
            val transforms = layer.transforms ?: Hud.linksetTransforms(layer.members)
            val hudModel = layer.hudModel ?: layer.fit.modelMatrix()

            // Clear depth before each HUD layer so world geometry never occludes
            // HUDs and front HUDs cleanly occlude back HUDs.
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT)
            var pass = 0
            while (pass < 2) {
                val transparentPass = pass == 1
                if (transparentPass) {
                    GL11.glEnable(GL11.GL_BLEND)
                    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
                    GL11.glDepthMask(false)
                }
                for (o in layer.members) {
                    val item = itemById[o.localId] ?: continue
                    val (pos, rot) = transforms[o.localId] ?: continue
                    Mat4.writeModel(pos, rot, o.scale, scratchHudItemModel)
                    Mat4.writeMultiply(hudModel.m, scratchHudItemModel, scratchHudCombined)
                    drawObjectFaces(item, transparentPass, Vec3.ZERO, modelOverride = scratchHudCombined, lodPos = Vec3.ZERO)
                }
                if (transparentPass) {
                    GL11.glDepthMask(true)
                    GL11.glDisable(GL11.GL_BLEND)
                }
                pass++
            }
        }
        unbindMeshVao()
        GL20.glUseProgram(0)
    }

    /**
     * HUD hit-test-before-drag entry point (contract §6), called on demand
     * by View3DPanel's mousePressed BEFORE any drag bookkeeping. Reads the
     * `@Volatile` immutable [hudLayoutSnapshot] published on `renderThread`
     * and tests all visible HUDs in front-to-back order using CPU ray-triangle
     * picking against [cpuFacesForPick] at distance 0f (parametric, sculpt,
     * and mesh prims). Returns true when the press hit a visible HUD face and
     * dispatches [Hud.sendHudTouch] with real normal/binormal vectors;
     * returns false on miss or while a mesh/sculpt asset is still loading.
     */
    fun handleHudPress(session: ViewerSession, touchX: Int, touchY: Int, viewportW: Int, viewportH: Int): Boolean {
        if (!showHudAttachments || viewportW <= 0 || viewportH <= 0) return false
        val snap = hudLayoutSnapshot
        val layers = snap.layers
        if (layers.isEmpty()) return false
        val useScreenRect = snap.viewportW == viewportW && snap.viewportH == viewportH
        val hit = HudPicker.pickMulti(
            layersBackToFront = layers,
            viewportW = viewportW,
            viewportH = viewportH,
            touchX = touchX,
            touchY = touchY,
            facesFor = { o -> cpuFacesForPick(o, 0f) },
            useScreenRect = useScreenRect,
        ) ?: return false
        Hud.sendHudTouch(session, hudDisplay, hit.pick, hit.point, viewportW, touchX, touchY)
        return true
    }

    /** Project accessibility nodes for all currently visible HUDs from the immutable layout snapshot. */
    fun hudA11yNodes(session: ViewerSession, viewportW: Int, viewportH: Int): List<PcHudA11yNode> {
        if (!showHudAttachments || viewportW <= 0 || viewportH <= 0) return emptyList()
        val layers = hudLayoutSnapshot.layers
        if (layers.isEmpty()) return emptyList()
        return PcWorldSurfaceA11y.hudA11yNodes(
            layersBackToFront = layers,
            viewWidth = viewportW,
            viewHeight = viewportH,
            nameOf = { id -> session.propertiesStore[id]?.name },
        )
    }

    /** Activate a HUD accessibility node by running real CPU ray picking at its centre. */
    fun activateHudA11yPrim(
        session: ViewerSession,
        localId: Long,
        centerX: Int,
        centerY: Int,
        viewportW: Int,
        viewportH: Int,
    ): Boolean {
        if (!showHudAttachments || viewportW <= 0 || viewportH <= 0) return false
        val layers = hudLayoutSnapshot.layers
        if (layers.isEmpty()) return false
        val activation = PcWorldSurfaceA11y.resolveHudActivation(
            localId = localId,
            layersBackToFront = layers,
            centerX = centerX,
            centerY = centerY,
            viewWidth = viewportW,
            viewHeight = viewportH,
            facesFor = { o -> cpuFacesForPick(o, 0f) },
        )
        if (activation !is PcHudActivation.Touch) return false
        val ownerLayer = layers.asReversed().firstOrNull { layer ->
            layer.members.any { it.localId == localId }
        } ?: return false
        return Hud.sendHudTouch(session, hudDisplay, activation.pick, ownerLayer.point, viewportW, centerX, centerY)
    }

    // ------------------------------------------------------------------ terrain

    private fun drawTerrain(
        session: ViewerSession, view: Mat4, proj: Mat4,
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, fog: DoubleArray, eye: Vec3,
    ) {
        val hm = session.heightmap
        if (hm.patchCount == 0) return
        // Upload any completed background terrain build on the OpenGL render thread.
        terrainBuilder.pollCompleted()?.let { built ->
            terrainGpu?.let { deleteMesh(it) }
            terrainGpu = uploadTerrainMesh(built.mesh)
            if (terrainCompTex != 0) { GL11.glDeleteTextures(terrainCompTex); terrainCompTex = 0 }
            if (built.compositionBytes != null) {
                terrainCompTex = uploadRawTexture(
                    HeightmapSize, HeightmapSize,
                    built.compositionBytes, singleChannel = true,
                )
            }
            terrainDetailIds = built.detailTextureIds
            terrainBuiltVersion = built.version
        }
        val now = System.currentTimeMillis()
        if (hm.version != terrainRequestedVersion && now - terrainBuiltAt >= TERRAIN_REBUILD_MS) {
            terrainRequestedVersion = hm.version
            terrainBuiltAt = now
            val heights = synchronized(hm) { hm.heights.copyOf() }
            val terrainInfo = session.region.value?.terrain
            terrainBuilder.submit(
                TerrainBuildRequest(
                    version = hm.version,
                    heights = heights,
                    size = HeightmapSize,
                    stride = TERRAIN_STRIDE,
                    startHeights = terrainInfo?.startHeights?.copyOf(),
                    heightRanges = terrainInfo?.heightRanges?.copyOf(),
                    detailTextureIds = terrainInfo?.detailTextureIds?.toList() ?: emptyList(),
                ),
            )
        }
        val gpu = terrainGpu ?: return
        GL20.glUseProgram(terrainProg)
        setMatrix(terU, "uView", view)
        setMatrix(terU, "uProj", proj)
        GL20.glUniform3f(terU["uSunDir"] ?: -1, sun[0], sun[1], sun[2])
        GL20.glUniform3f(terU["uSunColor"] ?: -1, sunColor[0].toFloat(), sunColor[1].toFloat(), sunColor[2].toFloat())
        GL20.glUniform3f(terU["uAmbient"] ?: -1, ambient[0].toFloat(), ambient[1].toFloat(), ambient[2].toFloat())
        GL20.glUniform3f(terU["uFogColor"] ?: -1, fog[0].toFloat(), fog[1].toFloat(), fog[2].toFloat())
        GL20.glUniform3f(terU["uCamPos"] ?: -1, eye.x, eye.y, eye.z)
        GL20.glUniform1f(terU["uTile"] ?: -1, TerrainComposition.DETAIL_TILE_METRES)
        GL20.glUniform1f(terU["uHasComp"] ?: -1, if (terrainCompTex != 0) 1f else 0f)
        // Punctual lights (E-3, spec §5.5): terrain takes the same array
        // as objects — the viewer's forward lights apply to all lit
        // geometry, and the terrain program is a lit program.
        setPunctualLights(terU, forwardFadedLights(currentPunctual))
        // Linear HDR output, sun shadow map, and PBR metallic-roughness parameters.
        GL20.glUniform1f(terU["uLinearOutput"] ?: -1, if (linearOutputActive) 1f else 0f)
        bindShadowUniforms(terU, unit = 5)
        GL20.glUniform1f(terU["uHasTerrainPbr"] ?: -1, 0f)
        GL20.glUniform2f(
            terU["uTerrainPbrParams"] ?: -1,
            PcGl33Pipeline.TERRAIN_LEGACY_ROUGHNESS,
            PcGl33Pipeline.TERRAIN_LEGACY_METALLIC,
        )
        // Composition texture on unit 4; detail layers on units 0..3; linear MR maps on units 6..9.
        bindTexture(4, terrainCompTex)
        GL20.glUniform1i(terU["uComp"] ?: -1, 4)
        for (layer in 0..3) {
            val id = terrainDetailIds.getOrNull(layer)
            val tex = if (id != null) {
                resolveOrRequestGlTexture(id, srgb = true) ?: layerFallback(layer)
            } else layerFallback(layer)
            bindTexture(layer, tex)
            GL20.glUniform1i(terU["uTex$layer"] ?: -1, layer)
            bindTexture(6 + layer, whiteTex)
            GL20.glUniform1i(terU["uMrTex$layer"] ?: -1, 6 + layer)
        }
        drawMesh(gpu, posLoc = terPos, normLoc = terNorm, uvLoc = -1, compLoc = terComp)
        unbindMeshVao()
        GL20.glUseProgram(0)
    }

    private fun layerFallback(layer: Int): Int = layerFallbackTex.getOrPut(layer) {
        val c = TerrainComposition.FALLBACK_COLORS[layer]
        uploadRawTexture(
            1, 1,
            byteArrayOf(
                (c[0] * 255).toInt().toByte(), (c[1] * 255).toInt().toByte(), (c[2] * 255).toInt().toByte(), -1,
            ),
        )
    }

    // The water draw's `ambient` is the WATER ambient (E-6, mirror cycle 54):
    // the caller passes ShAmbient.waterAmbient (the raised sunAmbient by day),
    // NOT the scene ambient — the water surface rides the one lit program, so
    // this value is its uAmbient (there is no separate uSurfaceAmbient uniform).
    /**
     * Reflections cubemap bind for prim water (mirror cycle 91): the
     * bridge `WorldRenderer.syncEnvironment` prim-water line — called
     * from [frame] once per frame, beside the region-water draw, in
     * both the teardown-null and the rebuild branch on the trunk. The
     * bridge has only the one call site (null today — F91-1), but the
     * shape is the trunk's: resolve against the applied state and, only
     * when the bind changed, update every live prim's starting state
     * to the new texture (the trunk's `for (pw in prims.values)
     * applyEnvironmentMapBind(pw.mi, bind)`). The GL sampler bind that
     * consumes [waterPrimEnvMap] is F91-2; until it lands this records
     * the decision without touching any program state.
     */
    /**
     * True when at least one active shader consumer binds the reflections
     * cubemap sampler (F91-2: `uEnvironmentMap` / `uUseEnvironmentMap`).
     * While F91-2 is not yet wired into [syncWaterPrimEnvironmentMap] or
     * [syncRegionWaterEnvironmentMap], [litU] has no `uEnvironmentMap`
     * uniform, so cubemap rebuilds are skipped until a live sampler binds it.
     */
    internal fun hasActiveReflectionsConsumer(hasRegionWater: Boolean = waterGpu != null): Boolean =
        (litU["uEnvironmentMap"] ?: -1) >= 0 &&
            (waterPrimFootprints.isNotEmpty() || hasRegionWater)

    private fun syncWaterPrimEnvironmentMap(textureId: Int?) {
        val bind = primWaterEnvBind.bind(textureId)
        if (bind.changed) {
            for (localId in waterPrimFootprints.keys) waterPrimEnvMap[localId] = bind.texture
        }
    }

    /**
     * Reflections cubemap bind for region water (mirror cycle 93, C91-4):
     * the bridge `EnvironmentRenderer.bindEnvironmentMap` — called from
     * [frame] once per frame, beside the prim-water sync, in both the
     * teardown-null and the rebuild branch on the trunk. Same shape as
     * [syncWaterPrimEnvironmentMap]: resolve against the applied state and,
     * only when the bind changed, record the new texture. Region water is
     * one surface, so there is no per-prim map and nothing to prune — the
     * single recorded id IS the state. The GL sampler bind that consumes
     * [regionWaterEnvTextureId] is F91-2; until it lands this records the
     * decision without touching any program state.
     */
    private fun syncRegionWaterEnvironmentMap(textureId: Int?) {
        val bind = regionWaterEnvBind.bind(textureId)
        if (bind.changed) regionWaterEnvTextureId = bind.texture
    }

    /**
     * Refraction texture bind for prim water (mirror cycle 118): the
     * bridge `WorldRenderer.syncEnvironment` prim-water line — called
     * from [frame] once per frame, beside the region-water sync, fed
     * by the refraction pass texture (`refractionPass.textureId` —
     * null until the GL half lands). Same shape as
     * [syncWaterPrimEnvironmentMap]: resolve against the applied state
     * and, only when the bind changed, update every live prim's
     * starting state to the new texture (the trunk's `for (pw in
     * prims.values) applyRefractionMapBind(pw.mi, bind)`). The GL
     * sampler bind that consumes [waterPrimRefractionMap] is the GL
     * half's job; until it lands this records the decision without
     * touching any program state.
     */
    /**
     * Bind one refraction texture to the region water and every
     * prim-water instance (mirror cycle 119, Android e5839404 — the
     * trunk's new `bindWaterRefractionMap`): the single call site
     * that owns the pair, so the mono sync in [frame], the per-eye
     * binds below, and the mono restore all go through one place.
     * Both holders identity-gate, so re-binding the texture already
     * applied is a no-op, and binding the left eye then the right eye
     * in one frame applies each in turn. A null texture binds the
     * white placeholder with `uUseRefraction` 0 (the holders' policy)
     * — the eye seams never pass null, but the mono-restore bind may,
     * before the first resize.
     */
    private fun bindWaterRefractionMap(textureId: Int?) {
        syncWaterPrimRefractionMap(textureId)
        syncRegionWaterRefractionMap(textureId)
    }

    /**
     * Bind the left eye's refraction texture before that eye's main
     * render (mirror cycle 119): the trunk `doFrame` stereo branch —
     * the eye pass renders first (from the pose the shared camera
     * holds), then the matching texture is bound to the region water
     * and every prim-water instance. The bind lands after `update()`
     * and before the eye's main render, so it wins over the mono bind
     * the sync applies for this frame. Returns true when a bind was
     * issued; false when the eye texture is null (pass not yet
     * resized / no GL target yet) — the current bind is left alone
     * instead of switching refraction off for that eye (D119-2).
     * The stereo path is recorded either way (D119-3). Called by the
     * stereo caller (the WinUI 3 shell drives the per-eye renders —
     * spec-only here); the bridge `frame()` stays mono.
     */
    fun bindLeftEyeRefractionMap(): Boolean {
        refractionPassLeft.render()
        if (!stereoRefractionBind.bindEye(PcRefractionEye.LEFT, refractionPassLeft.textureId)) return false
        bindWaterRefractionMap(refractionPassLeft.textureId)
        return true
    }

    /**
     * Bind the right eye's refraction texture before that eye's main
     * render (mirror cycle 119): the trunk `doFrame` stereo branch,
     * right half — same shape as [bindLeftEyeRefractionMap], after
     * the left eye's bind in the same frame. Returns true when a bind
     * was issued, false when the eye texture is null (bind left
     * alone).
     */
    fun bindRightEyeRefractionMap(): Boolean {
        refractionPassRight.render()
        if (!stereoRefractionBind.bindEye(PcRefractionEye.RIGHT, refractionPassRight.textureId)) return false
        bindWaterRefractionMap(refractionPassRight.textureId)
        return true
    }

    /**
     * Restore the mono refraction texture on leaving stereo (mirror
     * cycle 119): the trunk `doFrame` mono branch — the water
     * materials still hold the right-eye texture, so the mono texture
     * is restored now instead of waiting for the next sync. Returns
     * true when a restore bind was issued (exactly once per stereo
     * exit), false when stereo never ran or mono was already
     * restored. Called from [frame]'s mono sync; the stereo caller
     * may also call it directly on exiting the preview. In the bridge
     * the mono sync is per-frame (not the trunk's ~1/s), so the
     * restore is immediate by construction — the rule is pinned here
     * and the flag is cleared, and the sync that follows is a
     * no-change through the identity gate.
     */
    fun restoreMonoRefractionMap(): Boolean {
        if (!stereoRefractionBind.restoreMono()) return false
        bindWaterRefractionMap(refractionPass.textureId)
        return true
    }

    /** True once a stereo eye bind seam has run and mono has not been restored (status line / SelfTest). */
    fun stereoRefractionApplied(): Boolean = stereoRefractionBind.lastStereoApplied

    /** Which eye's refraction texture is currently bound, or null when the mono texture (or nothing) is bound. */
    fun stereoRefractionBoundEye(): PcRefractionEye? = stereoRefractionBind.boundEye

    private fun syncWaterPrimRefractionMap(textureId: Int?) {
        val bind = primWaterRefractionBind.bind(textureId)
        if (bind.changed) {
            for (localId in waterPrimFootprints.keys) waterPrimRefractionMap[localId] = bind.texture
        }
    }

    /**
     * Refraction texture bind for region water (mirror cycle 118):
     * the bridge `EnvironmentRenderer.bindRefractionMap` — called from
     * [frame] once per frame, beside the prim-water sync, fed by the
     * refraction pass texture. Same shape as
     * [syncRegionWaterEnvironmentMap]: resolve against the applied state
     * and, only when the bind changed, record the new texture + the
     * enabled flag. Region water is one surface, so there is no
     * per-prim map — the single recorded id IS the state. The GL
     * sampler bind that consumes it is the GL half's job; until it
     * lands this records the decision without touching any program
     * state.
     */
    private fun syncRegionWaterRefractionMap(textureId: Int?) {
        val bind = regionWaterRefractionBind.bind(textureId)
        if (bind.changed) {
            regionWaterRefractionTextureId = bind.texture
            regionWaterRefractionEnabled = bind.useRefraction
        }
    }

    private fun drawWater(
        session: ViewerSession, view: Mat4, proj: Mat4,
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, fog: DoubleArray, eye: Vec3, water: Water,
    ) {
        if (session.heightmap.patchCount == 0) return
        val z = session.region.value?.waterHeight ?: 20f
        val gpu = waterGpu ?: uploadWater().also { waterGpu = it }
        GL20.glUseProgram(litProg)
        setMatrix(litU, "uView", view)
        setMatrix(litU, "uProj", proj)
        setLitLighting(sun, sunColor, ambient, fog, eye)
        // The bound projector never lights the water surface (design §6,
        // E-3 material pass, mirror cycle 31): water is not a prim face —
        // the Android trunk's term lives in prim_lit only. The uniforms
        // are program state, so a previous drawObjects frame would leave
        // uUseProjector set — reset it here, explicitly.
        GL20.glUniform1f(litU["uUseProjector"] ?: -1, 0f)
        // The water fog never fogs the water surface either (design §6,
        // E-4 underwater, mirror cycle 32): the surface variant is still
        // open (gUnderWaterProgram), and the fog term is the alpha-pass
        // term for prim faces. Same program-state reset as the projector.
        GL20.glUniform1f(litU["uUseWaterFog"] ?: -1, 0f)
        // Normal-map scroll (mirror cycle 95, D95-9): region water keeps
        // the flat path — the scroll is prim-water only this cycle.
        GL20.glUniform1f(litU["uUseNormalMap"] ?: -1, 0f)
        // Turbulence (mirror cycle 96, D96-5): region water never sets
        // uTurbulence and stays at the .mat default 0 — the gate is 0
        // here so the uniform is unread, this upload is belt-and-braces.
        GL20.glUniform1f(litU["uTurbulence"] ?: -1, 0f)
        // Dynamic waves (mirror cycle 105, D105-5): region water has no
        // description, so it is always animated — set uDynamicWaves to
        // 1 explicitly, the trunk's EnvironmentRenderer line verbatim.
        // The bridge has no .mat defaults to fall back on, so the
        // explicit set is required here, not belt-and-braces (the gate
        // is 0 here so the uniform is unread either way — the region
        // water keeps the flat path, D97-6).
        GL20.glUniform1f(litU["uDynamicWaves"] ?: -1, 1f)
        // Analytic four-wave fallback (mirror cycle 97, D97-6): region
        // water keeps the flat path — the analytic branch is
        // prim-water only this cycle (the trunk's region water shares
        // water.mat, so this is a follow-up, not a divergence).
        GL20.glUniform1f(litU["uUseWaterAnalytic"] ?: -1, 0f)
        // Caustics (mirror cycle 109, D109-3): region water never sets
        // uCaustics and stays at the .mat default 0 — the gate is 0
        // here so the uniform is unread, this upload is belt-and-braces.
        GL20.glUniform1f(litU["uCaustics"] ?: -1, 0f)
        // Volumetric lighting (mirror cycle 111, D111-4): region water
        // never sets uVolumetric and stays at the .mat default 0 —
        // same belt-and-braces reset, same reason.
        GL20.glUniform1f(litU["uVolumetric"] ?: -1, 0f)
        // Screen-space refraction (mirror cycle 118, D118-3/D118-4):
        // the region water has no description, so the plan is the EEP
        // water's a/b scales with the SIMPLE defaults (mode null, depth
        // null → 1.0 m, dispersion null → 0); the eye side (eye below
        // the region level) picks the active scale. Set unconditionally
        // every sync like the other water uniforms; the shader only
        // reads them while uUseRefraction is 1 (see the bind below).
        // The trunk's EnvironmentRenderer lines verbatim, bridge
        // spelling (glUniform in place of setParameter).
        val regionRefraction = PcWaterRefraction.resolve(
            water.scaleAbove.toFloat(), water.scaleBelow.toFloat(), null, null, null,
            eye.z < z,
        )
        GL20.glUniform1f(litU["uRefractionOffset"] ?: -1, regionRefraction.offsetScale)
        GL20.glUniform1f(litU["uRefractionEta"] ?: -1, regionRefraction.eta ?: 0f)
        GL20.glUniform1f(litU["uRefractionDispersion"] ?: -1, regionRefraction.dispersion)
        GL20.glUniform1f(litU["uRefractionDepth"] ?: -1, regionRefraction.depthMeters)
        // Screen-space refraction, sampler bind (mirror cycle 118,
        // D118-5): the RefractionPass texture on unit 3, gated on the
        // region bind state — 1 while a texture is bound, 0 until the
        // first bind lands (the GL half has no target yet, so this is
        // 0 today and the region water renders exactly as before). The
        // sampler is left alone while unbound (the normal-map
        // precedent): the gate is 0, so the uniform is unread.
        GL20.glUniform2f(litU["uViewportSize"] ?: -1, lastViewportWidth.toFloat(), lastViewportHeight.toFloat())
        val regionRefractionTex = regionWaterRefractionTextureId
        if (regionWaterRefractionEnabled && regionRefractionTex != null) {
            bindTexture(3, regionRefractionTex)
            GL20.glUniform1i(litU["uRefractionMap"] ?: -1, 3)
            GL20.glUniform1f(litU["uUseRefraction"] ?: -1, 1f)
        } else {
            GL20.glUniform1f(litU["uUseRefraction"] ?: -1, 0f)
        }
        // PBR glint + underwater surface variant (design §6, water bullet;
        // mirror cycle 37, E-4 remainder): the trunk's EnvironmentRenderer
        // binds uRoughness / uReflectionLod / uSpecular and swaps the water
        // entity to the underwater material when the eye is below the
        // plane. The bridge has no reflection cubemap, so the probe-mip
        // level (WaterGlint.probeLod) has no sampler to feed — the glint
        // term and the variant switch ride as uniforms on the one lit
        // program instead. The underwater variant reads the fog uniforms
        // directly (its opacity + water-fog call), so they are uploaded
        // here rather than relying on the object passes' values.
        val underwater = WaterFog.cameraUnderWater(eye.z.toDouble(), z.toDouble())
        val rough = WaterGlint.glintRoughness(water.blurMultiplier)
        val spec = WaterGlint.waterSpecular(sunColor, copySunDirDouble(sun))
        GL20.glUniform1f(litU["uUseWaterGlint"] ?: -1, 1f)
        GL20.glUniform1f(litU["uGlintRoughness"] ?: -1, rough.toFloat())
        GL20.glUniform3f(litU["uGlintSpecular"] ?: -1, spec[0].toFloat(), spec[1].toFloat(), spec[2].toFloat())
        GL20.glUniform1f(litU["uWaterUnderwater"] ?: -1, if (underwater) 1f else 0f)
        GL20.glUniform3f(litU["uWaterFogColor"] ?: -1, water.fogColor[0].toFloat(), water.fogColor[1].toFloat(), water.fogColor[2].toFloat())
        GL20.glUniform1f(litU["uWaterFogDensity"] ?: -1, WaterFog.modifiedWaterFogDensity(water.fogDensity, water.fogMod, underwater).toFloat())
        GL20.glUniform1f(litU["uWaterHeight"] ?: -1, z)
        // Displacer cuts (mirror cycle 89): the region-water cuts at
        // this level, largest first, capped at the shader slots — set
        // unconditionally every sync like the other water uniforms, so
        // a displacer that moves or leaves takes effect on the next sync
        // (the selection re-runs per draw; the footprint itself is
        // plan-time, D-W17).
        GL20.glUniform1f(litU["uTime"] ?: -1, frameTimeSec)
        applyDisplacerUniforms(
            WaterPrimRender.cutsForLevel(waterPrimDisplacerCuts.values.toList(), z, DisplacerCut.REGION),
        )
        setMatrix(litU, "uModel", Mat4.translation(Vec3(128f, 128f, z)))
        GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, Mat4.normalMatrix(Mat4.translation(Vec3(128f, 128f, z))))
        GL20.glUniform4f(litU["uColor"] ?: -1, water.fogColor[0].toFloat(), water.fogColor[1].toFloat(), water.fogColor[2].toFloat(), 0.78f)
        drawUntexturedDoubleSidedMesh(gpu)
        unbindMeshVao()
        GL20.glUseProgram(0)
    }

    private fun uploadWater(): GpuMesh {
        val s = 256f
        val positions = floatArrayOf(-s / 2, -s / 2, 0f, s / 2, -s / 2, 0f, s / 2, s / 2, 0f, -s / 2, s / 2, 0f)
        val normals = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)
        val uvs = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val indices = intArrayOf(0, 1, 2, 0, 2, 3)
        return uploadMesh(positions, normals, uvs, null, indices)
    }

    /**
     * Killer Frost water prims, draw half (mirror cycle 87): draw one water
     * surface per marked prim, in the transparent band right after the region
     * water. Each prim's footprint (world XY at z = 0, from
     * [refreshWaterPrimPlans]) is uploaded once and re-uploaded only when its
     * positions change; the lift to the plan's level is the model translation
     * (D-W8 — the lit vertex shader does not lift z, unlike water.mat).
     * Per-prim uniforms are the region-water set: face-0 colour as fog colour,
     * clarity fog density (+ the description's fog modifier), the glint
     * roughness/specular from the plan's blur multiplier, and the underwater
     * variant per prim (ray parity against the mesh plus below the level,
     * evaluated every frame — mirror cycle 92). The wave directions ride
     * the lit program's `uWaveDir1`/`uWaveDir2` uniforms from the per-sync
     * resolved wind (mirror cycle 95, C94-1), and the prim's normal map
     * scrolls on them while resident — fresnel and normal scale still
     * have no uniforms in the lit program. Since mirror cycle 96 the
     * same loop uploads the turbulence as `uTurbulence` from the plan's
     * params (`p.turbulence ?: 0f`), so the shader's small-wave weights
     * carry (1+T); since mirror cycle 105 it uploads the dynamic-waves
     * gate as `uDynamicWaves` from `p.dynamicWaves` (absent = 1), so
     * Y = 0 freezes the wave field in both shader paths while the wake
     * keeps reading raw uTime. Displacers are tracked, not drawn; the
     * region-water cut is the next chunk.
     */
    private fun drawWaterPrims(
        view: Mat4, proj: Mat4,
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, fog: DoubleArray, eye: Vec3,
        viewportHeight: Int,
    ) {
        // Reconcile the uploaded meshes with the current Water plans first:
        // a plan that dropped (marker cleared, prim left, description
        // re-planned to NotWater/Displacer) frees its GL buffers here, on
        // the render thread — never in the feed, which owns no GL handles.
        val stale = waterPrimGpu.keys.filter { localId ->
            waterPrimPlans.planFor(localId) !is WaterPrimRender.Plan.Water ||
                waterPrimFootprints[localId] == null
        }
        for (id in stale) {
            waterPrimGpu.remove(id)?.let { deleteMesh(it) }
            waterPrimGpuPositions.remove(id)
            // Reflections cubemap bind (mirror cycle 91): a dropped plan
            // frees its bind state here, on the render thread — never in
            // the feed, which owns no GL handles.
            waterPrimEnvMap.remove(id)
            // Screen-space refraction bind (mirror cycle 118): a dropped
            // plan frees its refraction bind state here too.
            waterPrimRefractionMap.remove(id)
            // Underwater variant (mirror cycle 92): a dropped plan frees
            // its cached mesh and its underwater state here too.
            waterPrimMeshes.remove(id)
            waterPrimUnderwater.remove(id)
            // S/W/O renderer keys (mirror cycle 94): a dropped plan frees
            // its resolved wind state here too.
            waterPrimWind.remove(id)
        }
        if (waterPrimFootprints.isEmpty()) {
            waterPrimDrawnCount = 0
            waterPrimWallsDrawnCount = 0
            return
        }
        GL20.glUseProgram(litProg)
        setMatrix(litU, "uView", view)
        setMatrix(litU, "uProj", proj)
        setLitLighting(sun, sunColor, ambient, fog, eye)
        // The bound projector never lights the water surface, and the water
        // fog never fogs it either — the same program-state resets
        // [drawWater] makes (prim faces are the fogged surface, not this).
        GL20.glUniform1f(litU["uUseProjector"] ?: -1, 0f)
        GL20.glUniform1f(litU["uUseWaterFog"] ?: -1, 0f)
        // Analytic four-wave fallback (mirror cycle 97, D97-2/D97-3):
        // the wave tables + pixel angle + normal scale are
        // frame-constant — the trunk sets them once per material
        // creation — so they upload once per call here, not per prim.
        // The gate is 1 for every footprint below; the wall loop
        // resets it to 0 afterwards, so a wall never takes the branch.
        GL20.glUniform1f(litU["uUseWaterAnalytic"] ?: -1, 1f)
        GL20.glUniform4f(
            litU["uFrequency"] ?: -1,
            PcWaterAnalytic.FREQUENCY[0], PcWaterAnalytic.FREQUENCY[1],
            PcWaterAnalytic.FREQUENCY[2], PcWaterAnalytic.FREQUENCY[3],
        )
        GL20.glUniform4f(
            litU["uPhase"] ?: -1,
            PcWaterAnalytic.PHASE[0], PcWaterAnalytic.PHASE[1],
            PcWaterAnalytic.PHASE[2], PcWaterAnalytic.PHASE[3],
        )
        GL20.glUniform4f(
            litU["uAmplitude"] ?: -1,
            PcWaterAnalytic.AMPLITUDE[0], PcWaterAnalytic.AMPLITUDE[1],
            PcWaterAnalytic.AMPLITUDE[2], PcWaterAnalytic.AMPLITUDE[3],
        )
        GL20.glUniform4f(
            litU["uDirection01"] ?: -1,
            PcWaterAnalytic.DIRECTION01[0], PcWaterAnalytic.DIRECTION01[1],
            PcWaterAnalytic.DIRECTION01[2], PcWaterAnalytic.DIRECTION01[3],
        )
        GL20.glUniform4f(
            litU["uDirection23"] ?: -1,
            PcWaterAnalytic.DIRECTION23[0], PcWaterAnalytic.DIRECTION23[1],
            PcWaterAnalytic.DIRECTION23[2], PcWaterAnalytic.DIRECTION23[3],
        )
        GL20.glUniform1f(litU["uNormalScale"] ?: -1, PcWaterAnalytic.NORMAL_SCALE)
        GL20.glUniform1f(
            litU["uPixelAngle"] ?: -1,
            PcWaterAnalytic.pixelAngle(fovRadians, viewportHeight),
        )
        var drawn = 0
        // Underwater variant (mirror cycle 92): the live draw-list
        // transform per prim, built once per frame — the parity test
        // needs the current world position/rotation/scale, and the plan
        // cache never re-plans on movement (D92-3).
        val itemsByLocalId = itemsByLocalId()
        val sunDouble = copySunDirDouble(sun)
        for ((localId, geometry) in waterPrimFootprints) {
            val plan = waterPrimPlans.planFor(localId) as? WaterPrimRender.Plan.Water ?: continue
            if (geometry.indexCount == 0) continue
            var gpu = waterPrimGpu[localId]
            val prev = waterPrimGpuPositions[localId]
            if (gpu == null || prev == null || !geometry.positions.contentEquals(prev)) {
                gpu?.let { deleteMesh(it) }
                gpu = uploadWaterPrim(geometry)
                waterPrimGpu[localId] = gpu
                waterPrimGpuPositions[localId] = geometry.positions.copyOf()
                // Reflections cubemap bind (mirror cycle 91): the upload
                // IS the bridge creation point — a prim created after
                // the cubemap landed resolves against the current
                // applied state and starts in the bound state, so it
                // never shows the analytic path until a rebind that may
                // never come (trunk `create()`). Applied only when
                // changed; otherwise the entry stays absent and the
                // analytic defaults stand.
                val initialEnvBind = primWaterEnvBind.bindForNewPrim()
                if (initialEnvBind.changed) waterPrimEnvMap[localId] = initialEnvBind.texture
                // Screen-space refraction bind (mirror cycle 118): the
                // same creation-point rule for the refraction texture
                // (trunk `create()` — `applyRefractionMapBind(mi,
                // appliedRefractionMap)`). A prim uploaded after the
                // pass produced its texture starts bound; before that
                // the entry stays absent and the analytic defaults
                // stand.
                val initialRefractionBind = primWaterRefractionBind.bindForNewPrim()
                if (initialRefractionBind.changed) waterPrimRefractionMap[localId] = initialRefractionBind.texture
            }
            val p = plan.params
            // Underwater variant (mirror cycle 92, D92-1/D92-3): the eye
            // is inside this prim's water when the ray-parity test says
            // so — below the level alone is NOT enough any more (the
            // pre-92 `cameraUnderWater` test it replaces read the eye
            // below a neighbouring prim's level as underwater). The
            // `U0` opt-out rides in [WaterPrimRender.isUnderwaterEffect].
            // A prim missing from the draw list (D92-5) draws the
            // above-water look. The state is recorded per prim for the
            // wall loop and the status line.
            val item = itemsByLocalId[localId]
            val mesh = waterPrimMeshes[localId]
            val eyeInside = mesh != null && item != null &&
                WaterPrimRender.isEyeInsideVolume(mesh, eye, plan.waterLevel, item.pos, item.rot, item.obj.scale)
            val underwater = WaterPrimRender.isUnderwaterEffect(plan, eyeInside)
            waterPrimUnderwater[localId] = underwater
            // S/W/O renderer keys (mirror cycle 94, D94-2/D94-3): resolve
            // the wind per sync with the LIVE item rotation (the D92-3
            // pattern — the plan cache never re-plans on movement), and
            // store it per prim for the lit-program consumer (C94-1). A
            // prim missing from the draw list (D92-5) resolves against
            // the identity rotation — yaw 0, so the directions are just
            // wind-rotated local directions. The time scale S is applied
            // live below, through uTime; with no S key it is exactly
            // today's value.
            val wind = PcWaterPrimWind.resolve(
                p.largeWaveDirection, p.smallWaveDirection,
                item?.rot ?: Quat.IDENTITY,
                p.windSpeed, p.windRotation, p.timeScale,
            )
            waterPrimWind[localId] = wind
            val rough = WaterGlint.glintRoughness(p.blurMultiplier.toDouble())
            val spec = WaterGlint.waterSpecular(sunColor, sunDouble)
            GL20.glUniform1f(litU["uUseWaterGlint"] ?: -1, 1f)
            GL20.glUniform1f(litU["uGlintRoughness"] ?: -1, rough.toFloat())
            GL20.glUniform3f(litU["uGlintSpecular"] ?: -1, spec[0].toFloat(), spec[1].toFloat(), spec[2].toFloat())
            GL20.glUniform1f(litU["uWaterUnderwater"] ?: -1, if (underwater) 1f else 0f)
            GL20.glUniform3f(litU["uWaterFogColor"] ?: -1, p.colour.r, p.colour.g, p.colour.b)
            GL20.glUniform1f(
                litU["uWaterFogDensity"] ?: -1,
                WaterFog.modifiedWaterFogDensity(p.fogDensity.toDouble(), p.fogModifier.toDouble(), underwater).toFloat(),
            )
            GL20.glUniform1f(litU["uWaterHeight"] ?: -1, plan.waterLevel)
            // Displacer cuts (mirror cycle 89): the displacers whose Z
            // range straddles this prim's own water level and whose `x`
            // cuts prims — set unconditionally every sync like the other
            // water uniforms, so a displacer that moves or leaves takes
            // effect on the next sync.
            GL20.glUniform1f(litU["uTime"] ?: -1, PcWaterPrimWind.scaledTime(frameTimeSec, p.timeScale))
            // Normal-map scroll (mirror cycle 95, C94-1 — D95-4/D95-5/
            // D95-6): the per-sync resolved directions drive the lit
            // program's wave-direction uniforms, and the prim's normal
            // map (params.normalMapId — the description's `m`, else the
            // default 822ded49-…) is requested + bound on texture unit 2
            // (unit 0 is the diffuse sampler, unit 1 the projector
            // sampler). Resident ⇒ the shader's scrolling normal-map
            // branch; absent (still fetching) ⇒ the gate stays 0 and the
            // prim draws exactly as before, flat normal + wake ripple.
            GL20.glUniform2f(litU["uWaveDir1"] ?: -1, wind.largeDirection[0], wind.largeDirection[1])
            GL20.glUniform2f(litU["uWaveDir2"] ?: -1, wind.smallDirection[0], wind.smallDirection[1])
            // Turbulence (mirror cycle 96, D96-2/D96-4): the description's
            // `T` (0-1, default 0) rides as uTurbulence from the plan's
            // params — absent = 0 = today's surface exactly. T is not a
            // wind key, so it comes from p.turbulence, not the resolver.
            GL20.glUniform1f(litU["uTurbulence"] ?: -1, p.turbulence ?: 0f)
            // Dynamic waves (mirror cycle 105, D105-3): the description's
            // `Y` (0/1) rides as uDynamicWaves from the plan's params —
            // absent = 1 = today's animated surface; only an explicit
            // `Y0` freezes the wave field. Same per-prim per-sync shape
            // as uTurbulence (the trunk's updateUniforms line verbatim).
            GL20.glUniform1f(litU["uDynamicWaves"] ?: -1, PcWaterDynamicWaves.factor(p.dynamicWaves))
            // Caustics (mirror cycle 109, D109-2): the description's
            // `C` (0-10, default 0) rides as uCaustics from the plan's
            // params — absent = 0 = today's colour exactly. Same
            // per-prim per-sync shape as uTurbulence (the trunk's
            // updateUniforms line verbatim).
            GL20.glUniform1f(litU["uCaustics"] ?: -1, p.caustics ?: 0f)
            // Volumetric lighting (mirror cycle 111, D111-3): the
            // description's `V` (0/1) rides as uVolumetric from the
            // plan's params — absent = 0 = today's fog exactly. Same
            // per-prim per-sync shape as uCaustics (the trunk's
            // underwater-instance sync lines verbatim, minus the new
            // uLightDir — the bridge reads its existing uSunDir).
            GL20.glUniform1f(litU["uVolumetric"] ?: -1, if (p.volumetricLighting == true) 1f else 0f)
            // Screen-space refraction (mirror cycle 118, D118-3): the
            // resolved plan for this prim — the eye side (eye below the
            // prim's level) picks the active a/b scale and inverts the
            // IOR eta under the surface. Set unconditionally every sync
            // like the other water uniforms; the shader only reads them
            // while uUseRefraction is 1 (see the bind below). The
            // underwater variant (underwater.mat) has no surface to
            // refract through and does not consume R/D/P. The trunk's
            // WaterPrimRenderer lines verbatim, bridge spelling
            // (glUniform in place of setParameter; the eye side is the
            // simple plane test, not the ray-parity underwater test).
            val refraction = PcWaterRefraction.resolve(
                p.refractionAbove, p.refractionBelow, p.refractionMode,
                p.refractionDepth, p.dispersion, eye.z < plan.waterLevel,
            )
            GL20.glUniform1f(litU["uRefractionOffset"] ?: -1, refraction.offsetScale)
            GL20.glUniform1f(litU["uRefractionEta"] ?: -1, refraction.eta ?: 0f)
            GL20.glUniform1f(litU["uRefractionDispersion"] ?: -1, refraction.dispersion)
            GL20.glUniform1f(litU["uRefractionDepth"] ?: -1, refraction.depthMeters)
            // Screen-space refraction, sampler bind (mirror cycle 118,
            // D118-5): the RefractionPass texture on unit 3, gated on
            // this prim's bind state — 1 while a texture is bound, 0
            // until the first bind lands (the GL half has no target
            // yet, so this is 0 today and the prim renders exactly as
            // before). The sampler is left alone while unbound (the
            // normal-map precedent): the gate is 0, so the uniform is
            // unread.
            GL20.glUniform2f(litU["uViewportSize"] ?: -1, lastViewportWidth.toFloat(), lastViewportHeight.toFloat())
            val primRefractionTex = waterPrimRefractionMap[localId]
            if (primRefractionTex != null) {
                bindTexture(3, primRefractionTex)
                GL20.glUniform1i(litU["uRefractionMap"] ?: -1, 3)
                GL20.glUniform1f(litU["uUseRefraction"] ?: -1, 1f)
            } else {
                GL20.glUniform1f(litU["uUseRefraction"] ?: -1, 0f)
            }
            val normalTex = resolveOrRequestGlTexture(p.normalMapId)
            if (normalTex != null) {
                bindTexture(2, normalTex)
                GL20.glUniform1i(litU["uNormalMap"] ?: -1, 2)
                GL20.glUniform1f(litU["uUseNormalMap"] ?: -1, 1f)
            } else {
                GL20.glUniform1f(litU["uUseNormalMap"] ?: -1, 0f)
            }
            applyDisplacerUniforms(
                WaterPrimRender.cutsForLevel(waterPrimDisplacerCuts.values.toList(), plan.waterLevel, DisplacerCut.PRIMS),
            )
            // D-W8: the lift — the footprint is world XY at z = 0, and the
            // lit vertex shader does not lift z (unlike water.mat), so the
            // model translation carries the level (T87-3). Never apply the
            // object model here (T87-4) — the positions are already world.
            val lift = Mat4.translation(Vec3(0f, 0f, plan.waterLevel))
            setMatrix(litU, "uModel", lift)
            GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, Mat4.normalMatrix(lift))
            GL20.glUniform4f(litU["uColor"] ?: -1, p.colour.r, p.colour.g, p.colour.b, 0.78f)
            drawUntexturedDoubleSidedMesh(gpu)
            drawn++
        }
        // Side walls (mirror cycle 88): one wall set per finite-box prim,
        // drawn right after the footprints in the same transparent band.
        // Reconcile the uploaded wall meshes with the current Water plans
        // first: a plan that dropped (marker cleared, prim left,
        // description re-planned to NotWater/Displacer, or stopped being
        // a finite box) frees its GL buffers here, on the render thread
        // — never in the feed, which owns no GL handles.
        val staleWalls = waterPrimWallGpu.keys.filter { localId ->
            val planW = waterPrimPlans.planFor(localId) as? WaterPrimRender.Plan.Water
            planW == null || waterPrimWalls[localId] == null || waterPrimWalls[localId]?.indexCount == 0
        }
        for (id in staleWalls) {
            waterPrimWallGpu.remove(id)?.let { deleteMesh(it) }
            waterPrimWallGpuPositions.remove(id)
        }
        // The water fog DOES fog the walls (unlike the footprint): the
        // eye→wall ray passes through this prim's water. The projector
        // never lights them, the glint never glints them, and the
        // underwater surface variant never replaces them — all three gates
        // are reset here (program state persists from the footprint loop
        // above, and from the object passes before it).
        GL20.glUniform1f(litU["uUseProjector"] ?: -1, 0f)
        GL20.glUniform1f(litU["uUseWaterFog"] ?: -1, 1f)
        resetWaterSurfaceUniforms()
        var wallsDrawn = 0
        for ((localId, walls) in waterPrimWalls) {
            val plan = waterPrimPlans.planFor(localId) as? WaterPrimRender.Plan.Water ?: continue
            if (walls.indexCount == 0) continue
            var gpu = waterPrimWallGpu[localId]
            val prev = waterPrimWallGpuPositions[localId]
            if (gpu == null || prev == null || !walls.positions.contentEquals(prev)) {
                gpu?.let { deleteMesh(it) }
                gpu = uploadWaterPrimWall(walls)
                waterPrimWallGpu[localId] = gpu
                waterPrimWallGpuPositions[localId] = walls.positions.copyOf()
            }
            val p = plan.params
            // Bridge equivalent of Android Materials.applyPrimWaterFog
            // (D-W12): the prim's OWN water fogs its walls — face-0
            // colour, clarity density, fogKS from the live light
            // direction, water level. uEyePos rides in setLitLighting's
            // eye. Underwater variant (mirror cycle 92, D-W13
            // superseded): the density is the `u`-modified density while
            // the eye is inside this prim's water — the trunk's
            // updateWallUniforms changed the same way (pre-92 Android
            // passed the raw density verbatim).
            GL20.glUniform3f(litU["uWaterFogColor"] ?: -1, p.colour.r, p.colour.g, p.colour.b)
            GL20.glUniform1f(
                litU["uWaterFogDensity"] ?: -1,
                WaterFog.modifiedWaterFogDensity(
                    p.fogDensity.toDouble(), p.fogModifier.toDouble(),
                    waterPrimUnderwater[localId] == true,
                ).toFloat(),
            )
            GL20.glUniform1f(litU["uWaterFogKS"] ?: -1, WaterFog.waterFogKS(sun[2].toDouble()).toFloat())
            GL20.glUniform1f(litU["uWaterHeight"] ?: -1, plan.waterLevel)
            // T88-5: NO lift — the wall positions already carry absolute
            // world z (bottomZ..topZ); the footprint's model translation
            // would double-lift them. No object model either (T87-4).
            val identity = Mat4.identity()
            setMatrix(litU, "uModel", identity)
            GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, Mat4.normalMatrix(identity))
            // Face-0 colour + alpha as uColor: the walls look like the
            // prim's own side faces (T88-7). fragAlpha = base.a; base.a <
            // 0.02 discards, so a fully transparent face-0 draws nothing.
            GL20.glUniform4f(litU["uColor"] ?: -1, p.colour.r, p.colour.g, p.colour.b, p.wallAlpha)
            drawUntexturedDoubleSidedMesh(gpu)
            wallsDrawn++
        }
        waterPrimWallsDrawnCount = wallsDrawn
        unbindMeshVao()
        GL20.glUseProgram(0)
        waterPrimDrawnCount = drawn
    }

    /**
     * Upload a footprint as a lit-program mesh: world-XY positions (z = 0 —
     * the lift is the model translation), up normals, UVs from world XY
     * (inert today: uUseTex is 0 for prim water, exactly as for the region
     * water; the /16 scale gives a future normal-map scroll a sane base —
     * D-W7), sequential indices. The bridge index buffer is INT, so
     * Android's 65535 USHORT guard does not apply (D-W10).
     */
    private fun uploadWaterPrim(geometry: WaterPrimRender.SurfaceGeometry): GpuMesh {
        val n = geometry.indexCount
        val normals = FloatArray(n * 3) { i -> if (i % 3 == 2) 1f else 0f }
        val uvs = FloatArray(n * 2)
        for (j in 0 until n) {
            uvs[j * 2] = geometry.positions[j * 3] / 16f
            uvs[j * 2 + 1] = geometry.positions[j * 3 + 1] / 16f
        }
        return uploadMesh(geometry.positions, normals, uvs, null, IntArray(n) { it })
    }

    /**
     * Upload a wall set as a lit-program mesh: absolute world positions
     * (bottomZ..topZ — no model lift), the geometry's own outward normals
     * and 0..1 UVs, sequential indices. The bridge index buffer is INT, so
     * Android's 65535 USHORT guard does not apply (D-W10); at most 24
     * vertices exist in any case (T88-2).
     */
    private fun uploadWaterPrimWall(geometry: WaterPrimRender.WallGeometry): GpuMesh =
        uploadMesh(geometry.positions, geometry.normals, geometry.uvs, null, IntArray(geometry.indexCount) { it })

    /**
     * The displacer-cut uniforms for one water draw (mirror cycle 89):
     * the caller passes the cuts already selected for this water's level
     * ([WaterPrimRender.cutsForLevel]) — the Z-range straddle test is
     * CPU-side, so the shader tests XY only. The list is packed into the
     * [WaterPrimRender.MAX_DISPLACERS] slots in order; missing slots are
     * zeroed, and `uDisplacerCount` gates every slot in the shader, so a
     * stale slot is never read. Set unconditionally per water draw, like
     * the other water uniforms — the same contract as
     * [Materials.applyPrimWaterFog] on Android (D-W12: the bridge sets
     * them inline here, there is no Materials class).
     */
    private fun applyDisplacerUniforms(cuts: List<WaterPrimRender.DisplacerCutGeometry>) {
        val n = minOf(cuts.size, WaterPrimRender.MAX_DISPLACERS)
        GL20.glUniform1f(litU["uDisplacerCount"] ?: -1, n.toFloat())
        val rects = arrayOf("uDisplacerRect0", "uDisplacerRect1", "uDisplacerRect2", "uDisplacerRect3")
        val wakes = arrayOf("uDisplacerWake0", "uDisplacerWake1", "uDisplacerWake2", "uDisplacerWake3")
        for (i in 0 until WaterPrimRender.MAX_DISPLACERS) {
            val c = cuts.getOrNull(i)
            if (c != null && i < n) {
                GL20.glUniform4f(litU[rects[i]] ?: -1, c.rect[0], c.rect[1], c.rect[2], c.rect[3])
                GL20.glUniform1f(litU[wakes[i]] ?: -1, c.wakeStrength)
            } else {
                GL20.glUniform4f(litU[rects[i]] ?: -1, 0f, 0f, 0f, 0f)
                GL20.glUniform1f(litU[wakes[i]] ?: -1, 0f)
            }
        }
    }

    /**
     * Reset all water-surface program uniforms back to their non-water
     * defaults so non-water passes (water-prim side walls and object passes)
     * never inherit stale water-surface state from a preceding water draw.
     */
    private fun resetWaterSurfaceUniforms() {
        GL20.glUniform1f(litU["uUseWaterGlint"] ?: -1, 0f)
        GL20.glUniform1f(litU["uWaterUnderwater"] ?: -1, 0f)
        GL20.glUniform1f(litU["uDisplacerCount"] ?: -1, 0f)
        GL20.glUniform1f(litU["uUseNormalMap"] ?: -1, 0f)
        GL20.glUniform1f(litU["uTurbulence"] ?: -1, 0f)
        GL20.glUniform1f(litU["uDynamicWaves"] ?: -1, 0f)
        GL20.glUniform1f(litU["uUseWaterAnalytic"] ?: -1, 0f)
        GL20.glUniform1f(litU["uCaustics"] ?: -1, 0f)
        GL20.glUniform1f(litU["uVolumetric"] ?: -1, 0f)
        GL20.glUniform1f(litU["uUseRefraction"] ?: -1, 0f)
        GL20.glUniform1f(litU["uRefractionOffset"] ?: -1, 0f)
        GL20.glUniform1f(litU["uRefractionEta"] ?: -1, 0f)
        GL20.glUniform1f(litU["uRefractionDispersion"] ?: -1, 0f)
        GL20.glUniform1f(litU["uRefractionDepth"] ?: -1, 1f)
    }

    /**
     * Draw an untextured, non-fullbright, double-sided mesh on the lit
     * program with identity UVs and the fallback white texture bound on unit 0.
     */
    private fun drawUntexturedDoubleSidedMesh(gpu: GpuMesh) {
        GL20.glUniform1f(litU["uUseTex"] ?: -1, 0f)
        GL20.glUniform1f(litU["uFullbright"] ?: -1, 0f)
        GL20.glUniform3f(litU["uEmissive"] ?: -1, 0f, 0f, 0f)
        GL20.glUniform4f(litU["uUvT"] ?: -1, 1f, 1f, 0f, 0f)
        GL20.glUniform2f(litU["uUvRot"] ?: -1, 1f, 0f)
        bindTexture(0, whiteTex)
        GL20.glUniform1i(litU["uTex"] ?: -1, 0)
        GL11.glDisable(GL11.GL_CULL_FACE)
        drawMesh(gpu, posLoc = litPos, normLoc = litNorm, uvLoc = litUv, compLoc = -1)
        GL11.glEnable(GL11.GL_CULL_FACE)
    }

    // ------------------------------------------------------------------ objects

    private fun drawObjects(
        session: ViewerSession, view: Mat4, proj: Mat4,
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, fog: DoubleArray, eye: Vec3,
        transparent: Boolean, water: Water, waterHeight: Float,
    ) {
        GL20.glUseProgram(litProg)
        faceStateCache.invalidateUniforms()
        setMatrix(litU, "uView", view)
        setMatrix(litU, "uProj", proj)
        setLitLighting(sun, sunColor, ambient, fog, eye)
        // The bound spot-light projector (design §6, E-3 material pass,
        // mirror cycle 31): its uniforms + texture ride the lit program
        // for this frame's object pass. Water resets the flag itself.
        setProjector(litU)
        // The water fog (design §6, E-4 underwater, mirror cycle 32):
        // the per-frame refog — the gate is the pass, the density is
        // already modified for the underwater state. Water resets the
        // gate itself.
        setWaterFog(litU, resolveWaterFog(water, waterHeight, sun[2].toDouble(), eye.z.toDouble(), transparent))
        // The water glint + underwater variant (design §6, E-4 remainder,
        // mirror cycle 37): program state persists across the water draw
        // between this pass and the next, so the object passes reset all
        // water-surface gates and refraction uniforms — prim faces never
        // take any water-surface branch.
        resetWaterSurfaceUniforms()
        GL20.glUniform1i(litU["uTex"] ?: -1, 0)
        // Extract six view-frustum planes for this pass (main or planar mirror).
        Mat4.writeMultiply(proj.m, view.m, scratchViewProj)
        viewFrustum.extractFromViewProj(scratchViewProj)
        // U-57: the visibility rank the core's decideRender consumes —
        // self = 1, visible avatars 2, 3, 4… in per-frame draw order
        // (RenderMode.kt's decideRender doc; the camera model is U-61,
        // so the shell owns the rank). Only avatars that pass the
        // distance cull above are counted — the rank is over the
        // visible set, and a culled avatar never reaches the draw.
        var avatarRank = 1
        for (item in items) {
            val o = item.obj
            // Skip the active mirror itself during its own offscreen planar mirror pass.
            if (mirrorPassRendering && o.localId == mirrorExcludeLocalId) continue
            // Particles and grass are rendered via dedicated instanced passes.
            if (o.pcode == PCode.PARTICLE_SYSTEM || o.pcode == PCode.GRASS) continue
            // Distance cull with size-culling exemptions for rigged attachments and world Animesh.
            val dist = kotlin.math.sqrt(distanceSq(item.pos, eye))
            val isAttachment = session.scene.isAttachment(o)
            val attachRoot = if (isAttachment) session.scene.linkRoot(o) ?: o else o
            val exempt = (isAttachment && PcAvatarRigging.isSizeCullExemptAttachment(
                obj = o,
                attachRoot = attachRoot,
                scene = session.scene,
                animeshStore = session.animesh,
            )) || (!isAttachment && PcAvatarRigging.isSizeCullExemptWorldAnimesh(
                obj = o,
                scene = session.scene,
                animeshStore = session.animesh,
            ))
            if (!exempt && !LodUi.withinDrawDistance(dist, drawDistance)) continue
            when {
                o.isAvatar -> if (!transparent) {
                    if (!viewFrustum.intersectsSphere(item.pos.x, item.pos.y, item.pos.z, AVATAR_CULL_RADIUS)) continue
                    avatarRank += 1
                    drawAvatar(session, item, avatarRank, view, proj, sun, sunColor, ambient, fog, eye)
                }
                o.pcode == PCode.TREE || o.pcode == PCode.NEW_TREE -> if (!transparent) {
                    if (!viewFrustum.intersectsSphere(item.pos.x, item.pos.y, item.pos.z + 3.5f, TREE_CULL_RADIUS)) continue
                    drawTreeMarker(item)
                }
                else -> {
                    if (!exempt) {
                        val sc = o.scale
                        val radius = kotlin.math.sqrt(sc.x * sc.x + sc.y * sc.y + sc.z * sc.z) * 0.75f + 0.5f
                        if (!viewFrustum.intersectsSphere(item.pos.x, item.pos.y, item.pos.z, radius)) continue
                    }
                    drawObjectFaces(item, transparent, eye, session = session, view = view, proj = proj, sun = sun, sunColor = sunColor, ambient = ambient, fog = fog)
                }
            }
        }
        unbindMeshVao()
        GL20.glUseProgram(0)
    }

    private fun setLitLighting(
        sun: FloatArray, sunColor: DoubleArray, ambient: DoubleArray, fog: DoubleArray, eye: Vec3,
        u: Map<String, Int> = litU,
    ) {
        GL20.glUniform3f(u["uSunDir"] ?: -1, sun[0], sun[1], sun[2])
        GL20.glUniform3f(u["uSunColor"] ?: -1, sunColor[0].toFloat(), sunColor[1].toFloat(), sunColor[2].toFloat())
        GL20.glUniform3f(u["uAmbient"] ?: -1, ambient[0].toFloat(), ambient[1].toFloat(), ambient[2].toFloat())
        GL20.glUniform3f(u["uFogColor"] ?: -1, fog[0].toFloat(), fog[1].toFloat(), fog[2].toFloat())
        GL20.glUniform3f(u["uCamPos"] ?: -1, eye.x, eye.y, eye.z)
        GL20.glUniform1f(u["uLinearOutput"] ?: -1, if (linearOutputActive) 1f else 0f)
        GL20.glUniform3f(u["uPbrParams"] ?: -1, 0.85f, 0.0f, 1.0f)
        bindShadowUniforms(u, unit = 5)
        GL20.glUniform1f(u["uUseMirror"] ?: -1, 0f)
        // Analytic amblit term (design §6, E-6 remainder, mirror cycle 59):
        GL20.glUniform1f(u["uAmblitGrey"] ?: -1, currentAmblitBind.grey.toFloat())
        GL20.glUniform3f(u["uAmblitLightDir"] ?: -1, sun[0], sun[1], sun[2])
        GL20.glUniform1f(u["uAmblitWeight"] ?: -1, currentAmblitBind.amblitWeight.toFloat())
        setPunctualLights(u, forwardFadedLights(currentPunctual))
    }

    private fun bindShadowUniforms(u: Map<String, Int>, unit: Int) {
        if (shadowPassActive && shadowTarget.isReady) {
            setMatrix(u, "uLightViewProj", currentLightViewProj)
            bindTexture(unit, shadowTarget.depthTex)
            GL20.glUniform1i(u["uShadowMap"] ?: -1, unit)
            GL20.glUniform4f(u["uShadowParams"] ?: -1, 1f, 0.002f, 1f / shadowTarget.size.toFloat(), 0.72f)
        } else {
            setMatrix(u, "uLightViewProj", Mat4.identity())
            GL20.glUniform4f(u["uShadowParams"] ?: -1, 0f, 0.002f, 1f / 1024f, 0f)
        }
    }

    /**
     * Upload the frame's nearby punctual lights (E-3, forward pass) to a
     * lit program: count + position / colour×intensity / size / falloff /
     * spot flag / spot direction arrays, zero-filled past the count so a
     * stale light never lingers. No-op when the program has no punctual
     * uniforms (old shader). [u] is the program's uniform map — the lit
     * program and the terrain program each carry the same array (spec
     * §5.5). The deferred factors (falloff ×0.5, size ×1.5, intensity
     * ×3.0/×3.25) do NOT apply here — this is the forward path; they are
     * specified in [DeferredLightPassSpec] for the WinUI 3 Filament shell.
     */
    /**
     * Populate the six pre-allocated off-heap punctual-light [FloatBuffer]s in
     * place without allocating new buffers. Exposed as `internal` so `--selftest`
     * can verify buffer reuse and zero-padding on the pure JVM.
     */
    internal fun fillPunctualLightBuffers(lights: List<ForwardLight>) {
        lightPosBuf.clear()
        lightColBuf.clear()
        lightSizeBuf.clear()
        lightFallBuf.clear()
        lightSpotBuf.clear()
        lightDirBuf.clear()
        for (i in 0 until MAX_LOCAL_LIGHTS) {
            val l = lights.getOrNull(i)
            lightPosBuf.put(l?.position?.x ?: 0f).put(l?.position?.y ?: 0f).put(l?.position?.z ?: 0f)
            lightColBuf.put(l?.colorR ?: 0f).put(l?.colorG ?: 0f).put(l?.colorB ?: 0f)
            lightSizeBuf.put(l?.size ?: 0f)
            lightFallBuf.put(l?.falloff ?: 0f)
            lightSpotBuf.put(if (l?.isSpot == true) 1f else 0f)
            lightDirBuf.put(l?.spotDir?.x ?: 0f).put(l?.spotDir?.y ?: 0f).put(l?.spotDir?.z ?: -1f)
        }
        lightPosBuf.flip(); lightColBuf.flip(); lightSizeBuf.flip()
        lightFallBuf.flip(); lightSpotBuf.flip(); lightDirBuf.flip()
    }

    /** Selftest hook: returns the six pre-allocated off-heap punctual-light buffers. */
    internal fun punctualLightBuffers(): Array<FloatBuffer> =
        arrayOf(lightPosBuf, lightColBuf, lightSizeBuf, lightFallBuf, lightSpotBuf, lightDirBuf)

    private fun setPunctualLights(u: Map<String, Int>, lights: List<ForwardLight>) {
        val countLoc = u["uLightCount"] ?: -1
        if (countLoc < 0) return
        GL20.glUniform1i(countLoc, lights.size)
        val posLoc = u["uLightPos[0]"] ?: -1
        val colLoc = u["uLightColor[0]"] ?: -1
        val sizeLoc = u["uLightSize[0]"] ?: -1
        val fallLoc = u["uLightFalloff[0]"] ?: -1
        val spotLoc = u["uLightSpot[0]"] ?: -1
        val dirLoc = u["uLightSpotDir[0]"] ?: -1
        if (posLoc < 0 || colLoc < 0 || sizeLoc < 0 || fallLoc < 0 || spotLoc < 0 || dirLoc < 0) return
        fillPunctualLightBuffers(lights)
        GL20.glUniform3fv(posLoc, lightPosBuf)
        GL20.glUniform3fv(colLoc, lightColBuf)
        GL20.glUniform1fv(sizeLoc, lightSizeBuf)
        GL20.glUniform1fv(fallLoc, lightFallBuf)
        GL20.glUniform1fv(spotLoc, lightSpotBuf)
        GL20.glUniform3fv(dirLoc, lightDirBuf)
    }

    /**
     * Upload the bound spot-light projector (design §6, E-3 material pass,
     * mirror cycle 31) into the lit program for this frame's object pass:
     * the frustum + texture for the `postLighting` term in LIT_FRAGMENT.
     * The projection texture rides texture unit 1 (`uTex` is unit 0);
     * the bind marks it used-this-frame, so it can never be evicted
     * under itself. When no projector is bound (or its texture is not
     * held) `uUseProjector` is 0 and the term adds nothing — a frame
     * starts unbound, and the next call rebinds. `uProjShadow` is always
     * 1.0: the bound projector is excluded from the spot shadow slots,
     * so no shadow map exists for it yet. Called from [drawObjects]
     * only — water resets the flag itself, and terrain uses its own
     * program.
     */
    private fun setProjector(u: Map<String, Int>) {
        val projector = lastBoundProjector
        val texId = lastBoundProjectorTexture?.let { glTexture(it) }
        GL20.glUniform1f(u["uUseProjector"] ?: -1, if (projector != null && texId != null) 1f else 0f)
        if (projector == null || texId == null) return
        bindTexture(1, texId)
        GL20.glUniform1i(u["uProjMap"] ?: -1, 1)
        GL20.glUniform3f(u["uProjOrigin"] ?: -1, projector.origin.x, projector.origin.y, projector.origin.z)
        GL20.glUniform3f(u["uProjAxis"] ?: -1, projector.axis.x, projector.axis.y, projector.axis.z)
        GL20.glUniform3f(u["uProjRight"] ?: -1, projector.right.x, projector.right.y, projector.right.z)
        GL20.glUniform3f(u["uProjUp"] ?: -1, projector.up.x, projector.up.y, projector.up.z)
        GL20.glUniform1f(u["uProjTanHalfFov"] ?: -1, projector.tanHalfFov)
        GL20.glUniform1f(u["uProjAspect"] ?: -1, projector.aspect)
        GL20.glUniform1f(u["uProjNear"] ?: -1, projector.near)
        GL20.glUniform1f(u["uProjRange"] ?: -1, projector.range)
        GL20.glUniform1f(u["uProjFocus"] ?: -1, projector.focus)
        GL20.glUniform1f(u["uProjAmbiance"] ?: -1, projector.ambiance)
        GL20.glUniform1f(u["uProjLod"] ?: -1, projector.projLod)
        GL20.glUniform3f(u["uProjColor"] ?: -1, projector.colorR, projector.colorG, projector.colorB)
        GL20.glUniform1f(u["uProjFalloff"] ?: -1, projector.falloff)
        GL20.glUniform1f(u["uProjSize"] ?: -1, projector.size)
        GL20.glUniform3f(u["uProjCenter"] ?: -1, projector.center.x, projector.center.y, projector.center.z)
        GL20.glUniform1f(u["uProjShadow"] ?: -1, 1f)
    }

    /**
     * Upload the frame's water-fog parameters (design §6, E-4 underwater,
     * mirror cycle 32) into the lit program for this frame's object pass:
     * the per-frame `refog` equivalent (the trunk's `Materials.refog`,
     * called every frame from `WorldRenderer.syncLights`). [params] comes
     * from [resolveWaterFog] — the gate is the pass (1 in the transparent
     * pass, 0 in the opaque pass), the density already modified for the
     * underwater state. Called from [drawObjects] only — water resets the
     * gate itself, and terrain uses its own program (no term, viewer-
     * faithfully).
     */
    private fun setWaterFog(u: Map<String, Int>, params: WaterFogParams) {
        GL20.glUniform1f(u["uUseWaterFog"] ?: -1, params.useWaterFog)
        GL20.glUniform3f(u["uWaterFogColor"] ?: -1, params.fogColor[0].toFloat(), params.fogColor[1].toFloat(), params.fogColor[2].toFloat())
        GL20.glUniform1f(u["uWaterFogDensity"] ?: -1, params.density)
        GL20.glUniform1f(u["uWaterFogKS"] ?: -1, params.ks)
        GL20.glUniform1f(u["uWaterHeight"] ?: -1, params.waterHeight)
    }

    private fun drawObjectFaces(
        item: Item, transparent: Boolean, eye: Vec3,
        modelOverride: FloatArray? = null, lodPos: Vec3? = null,
        session: ViewerSession? = null, view: Mat4? = null, proj: Mat4? = null,
        sun: FloatArray? = null, sunColor: DoubleArray? = null, ambient: DoubleArray? = null, fog: DoubleArray? = null,
    ) {
        val o = item.obj
        if (waterPrimPlans.planFor(o.localId) is WaterPrimRender.Plan.Water) return
        val faces = facesFor(o, eye, lodPos ?: item.pos) ?: return
        frameActiveFaces.addAll(faces)
        val modelArr = if (modelOverride != null) {
            modelOverride
        } else {
            Mat4.writeModel(item.pos, item.rot, o.scale, scratchModel)
            scratchModel
        }
        Mat4.writeNormalMatrix(modelArr, scratchNormal)

        // Animesh rigged mesh path: evaluate independent skeleton pose via computeAnimeshPoseInto.
        val isAnimesh = o.isAnimeshRoot || (session != null && session.animesh.isAnimeshPart(o, session.scene))
        val firstSkin = faces.firstNotNullOfOrNull { it.skin }
        val hasRiggedFaces = isAnimesh && faces.any { it.gpu.jbo != 0 && it.gpu.wbo != 0 }
        if (hasRiggedFaces && firstSkin != null && session != null && view != null && proj != null && sun != null && sunColor != null && ambient != null && fog != null) {
            val rootObj = session.scene.linkRoot(o) ?: o
            val rootId = rootObj.fullId
            val animPose = if (rootId != null) session.animeshPose(rootId) else emptyMap()
            val animRots = HashMap<String, Quat>(animPose.size)
            val animPos = HashMap<String, Vec3>()
            for ((jointName, jp) in animPose) {
                animRots[jointName] = jp.rotation
                jp.position?.let { animPos[jointName] = it }
            }
            val pose = PcAvatarRigging.computeAnimeshPoseInto(
                workspace = avatarWorkspace,
                animRotations = animRots,
                animPositions = animPos,
            )
            val allRigged = faces.all { it.gpu.jbo != 0 && it.gpu.wbo != 0 }
            val anyCpuRequired = faces.any { gf ->
                val app = o.textures?.face(gf.faceIndex)
                val col = app?.color ?: DEFAULT_FACE_COLOR
                val texHasAlpha = if (app != null && app.hasTexture) {
                    texStore.hasAlpha(app.textureId) ?: (texturePeek(app.textureId)?.hasAlpha == true)
                } else {
                    false
                }
                PcRenderOptimization.faceRequiresCpuSkinning(
                    fullbright = app?.fullbright == true,
                    alpha = col[3],
                    isInvisible = col[3] <= 0.01f,
                    isBom = false,
                    textureHasAlpha = texHasAlpha,
                    textureFullyTransparent = false,
                )
            }
            val boneCount = PcAvatarRigging.buildSkinPalette(firstSkin, pose, bonePaletteScratch)
            val useGpuSkinning = PcRenderOptimization.canUseOpaqueGpuSkinning(
                gpuSkinningEnabled = riggedLitProg != 0 && boneUbo != 0,
                materialReady = true,
                cpuSkinRequired = false,
                boneCount = boneCount,
                allFacesRigged = allRigged,
                anyFaceRequiresCpu = anyCpuRequired,
            )
            if (useGpuSkinning) {
                uploadBonePalette(boneCount)
                unbindMeshVao()
                GL20.glUseProgram(riggedLitProg)
                faceStateCache.invalidateUniforms()
                setMatrix(riggedLitU, "uView", view)
                setMatrix(riggedLitU, "uProj", proj)
                setLitLighting(sun, sunColor, ambient, fog, eye, u = riggedLitU)
                setProjector(riggedLitU)
                setMatrix(riggedLitU, "uModel", modelArr)
                GL20.glUniformMatrix3fv(riggedLitU["uNormalMat"] ?: -1, false, scratchNormal)
                drawFacesWithProgram(o, faces, transparent, riggedLitU, riggedPos, riggedNorm, riggedUv, riggedJoints, riggedWeights)
                unbindMeshVao()
                GL20.glUseProgram(litProg)
                faceStateCache.invalidateUniforms()
                return
            } else {
                // CPU skinning fallback for alpha/fullbright/partially-rigged Animesh faces.
                setMatrix(litU, "uModel", modelArr)
                GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, scratchNormal)
                for (gf in faces) {
                    val cpu = gf.cpuFace
                    if (cpu != null && cpu.skinJoints != null && cpu.skinWeights != null) {
                        val skinned = PcAvatarRigging.cpuSkinFace(cpu, bonePaletteScratch, boneCount)
                        val tmpGpu = uploadMesh(skinned.positions, skinned.normals, cpu.uvs, null, cpu.indices)
                        drawSingleFace(o, gf.faceIndex, tmpGpu, transparent, litU, litPos, litNorm, litUv, -1, -1)
                        deleteMesh(tmpGpu)
                    } else {
                        drawSingleFace(o, gf.faceIndex, gf.gpu, transparent, litU, litPos, litNorm, litUv, -1, -1)
                    }
                }
                return
            }
        }

        // Bind planar mirror reflection texture ONLY for the active mirror object during main pass.
        val isActiveMirror = !mirrorPassRendering && o.localId == lastActiveMirrorLocalId && mirrorTarget.isReady
        if (isActiveMirror) {
            bindTexture(6, mirrorTarget.colorTex)
            GL20.glUniform1i(litU["uMirrorMap"] ?: -1, 6)
            GL20.glUniform1f(litU["uUseMirror"] ?: -1, 1f)
            setMatrix(litU, "uMirrorViewProj", mirrorTarget.mirrorViewProj)
        } else {
            GL20.glUniform1f(litU["uUseMirror"] ?: -1, 0f)
        }

        setMatrix(litU, "uModel", modelArr)
        GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, scratchNormal)
        drawFacesWithProgram(o, faces, transparent, litU, litPos, litNorm, litUv, -1, -1)
        if (isActiveMirror) {
            GL20.glUniform1f(litU["uUseMirror"] ?: -1, 0f)
        }
    }

    private fun drawFacesWithProgram(
        o: SimObject,
        faces: List<GpuFace>,
        transparent: Boolean,
        u: Map<String, Int>,
        posLoc: Int,
        normLoc: Int,
        uvLoc: Int,
        jointsLoc: Int,
        weightsLoc: Int,
    ) {
        for (gf in faces) {
            drawSingleFace(o, gf.faceIndex, gf.gpu, transparent, u, posLoc, normLoc, uvLoc, jointsLoc, weightsLoc)
        }
    }

    private fun drawSingleFace(
        o: SimObject,
        faceIndex: Int,
        gpu: GpuMesh,
        transparent: Boolean,
        u: Map<String, Int>,
        posLoc: Int,
        normLoc: Int,
        uvLoc: Int,
        jointsLoc: Int,
        weightsLoc: Int,
    ) {
        val appearance = o.textures?.face(faceIndex)
        val rawColor = appearance?.color ?: DEFAULT_FACE_COLOR
        val color = if (linearOutputActive) PcGl33Pipeline.linearizeColorRgba(rawColor) else rawColor
        var texHasAlpha = false
        var texId = 0
        val mediaTexId = mediaGlTextureForFace(o, faceIndex)
        if (mediaTexId != null) {
            texId = mediaTexId
        } else if (appearance != null && appearance.hasTexture) {
            resolveFaceTexture(appearance.textureId, srgb = true, out = scratchFaceTexLookup)
            texId = scratchFaceTexLookup.texId
            texHasAlpha = scratchFaceTexLookup.hasAlpha
        }
        val isTransparent = rawColor[3] < 0.999f || texHasAlpha || mediaTexId != null
        if (isTransparent != transparent) return
        if (faceStateCache.needsColor(color[0], color[1], color[2], color[3])) {
            GL20.glUniform4f(u["uColor"] ?: -1, color[0], color[1], color[2], color[3])
        }
        val fb = if (appearance?.fullbright == true) 1f else 0f
        if (faceStateCache.needsFullbright(fb)) {
            GL20.glUniform1f(u["uFullbright"] ?: -1, fb)
        }
        val pbr = PcGl33Pipeline.resolveLegacyDielectricPbr(appearance)
        if (faceStateCache.needsPbrParams(pbr.roughness, pbr.metallic, pbr.envIntensity)) {
            GL20.glUniform3f(u["uPbrParams"] ?: -1, pbr.roughness, pbr.metallic, pbr.envIntensity)
        }
        val glow = appearance?.glow ?: 0f
        val emissive = glowEmissiveAdditive(color, glow)
        if (faceStateCache.needsEmissive(emissive[0], emissive[1], emissive[2])) {
            GL20.glUniform3f(u["uEmissive"] ?: -1, emissive[0], emissive[1], emissive[2])
        }
        if (texId != 0) {
            if (faceStateCache.needsTexUnit0(texId)) {
                bindTexture(0, texId)
            }
            if (faceStateCache.needsUseTex(1f)) {
                GL20.glUniform1f(u["uUseTex"] ?: -1, 1f)
            }
            if (appearance != null) {
                if (faceStateCache.needsUvT(appearance.repeatU, appearance.repeatV, appearance.offsetU, appearance.offsetV)) {
                    GL20.glUniform4f(
                        u["uUvT"] ?: -1,
                        appearance.repeatU, appearance.repeatV, appearance.offsetU, appearance.offsetV,
                    )
                }
                val rot = appearance.rotation
                val cosRot = kotlin.math.cos(rot)
                val sinRot = kotlin.math.sin(rot)
                if (faceStateCache.needsUvRot(cosRot, sinRot)) {
                    GL20.glUniform2f(u["uUvRot"] ?: -1, cosRot, sinRot)
                }
            } else {
                if (faceStateCache.needsUvT(1f, 1f, 0f, 0f)) {
                    GL20.glUniform4f(u["uUvT"] ?: -1, 1f, 1f, 0f, 0f)
                }
                if (faceStateCache.needsUvRot(1f, 0f)) {
                    GL20.glUniform2f(u["uUvRot"] ?: -1, 1f, 0f)
                }
            }
        } else {
            if (faceStateCache.needsTexUnit0(whiteTex)) {
                bindTexture(0, whiteTex)
            }
            if (faceStateCache.needsUseTex(0f)) {
                GL20.glUniform1f(u["uUseTex"] ?: -1, 0f)
            }
            if (faceStateCache.needsUvT(1f, 1f, 0f, 0f)) {
                GL20.glUniform4f(u["uUvT"] ?: -1, 1f, 1f, 0f, 0f)
            }
            if (faceStateCache.needsUvRot(1f, 0f)) {
                GL20.glUniform2f(u["uUvRot"] ?: -1, 1f, 0f)
            }
        }
        drawMesh(gpu, posLoc = posLoc, normLoc = normLoc, uvLoc = uvLoc, compLoc = -1, jointsLoc = jointsLoc, weightsLoc = weightsLoc)
    }

    /**
     * CPU faces for the water-prim feed (mirror cycle 106 — the trunk's
     * `WorldRenderer.cpuFacesForPick`, 3b0b7c70 :592-610, in bridge
     * spelling): the asset's faces for a mesh/sculpt prim, the
     * parametric faces otherwise. Returns null while the asset is still
     * downloading — the caller plans the prim on a later sync, NEVER on
     * the parametric fallback (the parametric volume is the wrong shape
     * and would false-positive the finite-box rule).
     *
     * LOD pinning (D106-LOD, the cycle-104 open question — answered
     * from the trunk source this cycle): the mesh branch resolves its
     * LOD exactly as [facesFor] does — distance = |world position −
     * eye|, radius = 0.5·|scale| (the trunk's `meshRadius`), factor =
     * this renderer's [lodFactor] (default 1.0, `RenderVolumeLODFactor`),
     * through [meshLodFor] → [MeshLod.selectLodName] (tan/threshold
     * core, thresholds {0.03, 0.06, 0.24, 3.0}; distance ≤ 0 → highest
     * detail). The bridge resolver is the cycle-14 ll_round form
     * (floor(x + 0.5), half away from zero); the trunk still uses
     * kotlin.math.round (half-to-even), so the two can differ by one
     * detail at an exact .xx5 tan boundary — a pre-existing bridge
     * divergence, not this cycle's. The water plan therefore uses the
     * picked LOD's faces, and a far LOD has fewer triangles, so the
     * surface/level results are LOD-dependent (trap T104-7). The
     * sculpt-map branch is LOD-free: one grid face spans the whole
     * shape, cached by `"assetId:type"` (the same asset under a
     * different sculpt type is a different shape).
     *
     * Request-once is a fetcher invariant, not a caller one: the
     * fetchers remember results (including failures) and download once
     * per id, so calling [meshRequest]/[sculptRequest] every frame is
     * cheap once started; [meshPeek]/[sculptPeek] return null while
     * pending. Avatars and non-PRIM pcodes return null (no supply).
     */
    internal fun cpuFacesForPick(o: SimObject, distance: Float): List<MeshFace>? {
        if (o.isAvatar || o.pcode != PCode.PRIM) return null
        val s = o.sculpt
        if (s != null) {
            if (s.kind != app.linkpoint.core.scene.SculptKind.MESH) {
                val key = "${s.assetId}:${s.type}"
                synchronized(waterPrimSculptCacheLock) { waterPrimSculptCache[key] }?.let { return it }
                sculptRequest(s.assetId, s.type)
                val face = sculptPeek(s.assetId, s.type) ?: return null
                val built = listOf(face)
                synchronized(waterPrimSculptCacheLock) { waterPrimSculptCache[key] = built }
                return built
            }
            val detail = meshLodDetailFor(distance, o.scale, lodFactor)
            val lod = MeshLod.lodName(detail)
            meshRequest(s.assetId, lod)
            return meshPeek(s.assetId, lod)?.faces
        }
        val params = o.params
        synchronized(cpuPrimFacesCacheLock) { cpuPrimFacesCache[params] }?.let { return it }
        val built = PrimVolume.build(params, WATER_PRIM_PLAN_MESH_DETAIL).faces
        synchronized(cpuPrimFacesCacheLock) { cpuPrimFacesCache[params] = built }
        return built
    }

    /**
     * Geometry for an object: decoded mesh/sculpt when fetched, prim volume otherwise (box stand-in while fetching).
     *
     * Mesh LOD (design §6, mirror cycle 13 — the Android trunk's
     * `WorldRenderer.facesFor`, session 235): the LOD is selected from the
     * camera distance + the object's bounding-sphere radius and carried in
     * the cache key, so approaching an object rebuilds it at a higher LOD
     * and retreating drops it again — no hysteresis, viewer-faithful.
     * [eye] is the camera eye; [pos] the object's world position.
     */
    private fun facesFor(o: SimObject, eye: Vec3, pos: Vec3): List<GpuFace>? {
        val sculpt = o.sculpt
        if (sculpt != null) {
            when (sculpt.kind) {
                app.linkpoint.core.scene.SculptKind.MESH -> {
                    // The detail is resolved once here and carried both
                    // ways: as the mesh-cache key (cycle 13) and as this
                    // frame's histogram count (cycle 14, O-LOD-UI-3).
                    // The per-object card (§4.2) is still
                    // specified-not-shipped — the detail is not recorded
                    // per object anywhere, only counted per frame.
                    val detail = meshLodDetailFor(kotlin.math.sqrt(distanceSq(pos, eye)), o.scale, lodFactor)
                    noteLodDetail(o.localId, detail)
                    val lod = MeshLod.lodName(detail)
                    val key = GpuGeometryKey.Mesh(sculpt.assetId, lod)
                    geometryStore.get(key)?.let { frameActiveFaces.addAll(it); return it }
                    meshRequest(sculpt.assetId, lod)
                    val decoded = meshPeek(sculpt.assetId, lod)
                    if (decoded != null && tryClaimGeometryUploadSlot()) {
                        val gpuBytes = GpuGeometryStore.facesBytes(decoded.faces)
                        geometryStore.evictFor(gpuBytes)
                        val uploaded = decoded.faces.map {
                            val gpu = uploadMesh(
                                it.positions, it.normals, it.uvs, null, it.indices,
                                jointIndices = it.skinJoints, jointWeights = it.skinWeights,
                            )
                            GpuFace(
                                it.faceIndex,
                                gpu,
                                cpuFace = if (it.skinJoints != null) it else null,
                                skin = decoded.skin,
                            )
                        }
                        geometryStore.record(key, uploaded, gpuBytes)
                        meshUploaded(sculpt.assetId, lod)
                        frameActiveFaces.addAll(uploaded)
                        return uploaded
                    }
                }
                app.linkpoint.core.scene.SculptKind.SCULPT -> {
                    val key = GpuGeometryKey.Sculpt(sculpt.assetId, sculpt.type)
                    geometryStore.get(key)?.let { frameActiveFaces.addAll(it); return it }
                    sculptRequest(sculpt.assetId, sculpt.type)
                    val face = sculptPeek(sculpt.assetId, sculpt.type)
                    if (face != null && tryClaimGeometryUploadSlot()) {
                        val gpuBytes = GpuGeometryStore.faceBytes(face)
                        geometryStore.evictFor(gpuBytes)
                        val uploaded = listOf(
                            GpuFace(0, uploadMesh(face.positions, face.normals, face.uvs, null, face.indices)),
                        )
                        geometryStore.record(key, uploaded, gpuBytes)
                        sculptUploaded(sculpt.assetId, sculpt.type)
                        frameActiveFaces.addAll(uploaded)
                        return uploaded
                    }
                }
                else -> Unit
            }
        }
        return primFaces(o.params)
    }

    private fun primFaces(params: PrimParams): List<GpuFace> {
        val faces = primCache.getOrPut(params) {
            val mesh = PrimVolume.build(params, 16)
            mesh.faces.map { GpuFace(it.faceIndex, uploadMesh(it.positions, it.normals, it.uvs, null, it.indices)) }
        } ?: emptyList()
        frameActiveFaces.addAll(faces)
        return faces
    }

    private fun drawAvatar(
        session: ViewerSession,
        item: Item,
        visibilityRank: Int = 2,
        view: Mat4,
        proj: Mat4,
        sun: FloatArray,
        sunColor: DoubleArray,
        ambient: DoubleArray,
        fog: DoubleArray,
        eye: Vec3,
    ) {
        val o = item.obj
        val avatarId = o.fullId
        val isSelf = avatarId != null && avatarId == session.selfId
        val decision = if (avatarId != null) {
            drawActionForDecision(session.renderDecisionFor(avatarId, visibilityRank))
        } else {
            AvatarMarkerDraw.FULL
        }
        if (decision == AvatarMarkerDraw.HIDDEN) return

        val rawColor = when (decision) {
            AvatarMarkerDraw.JELLY -> {
                val jelly = avatarMarkerJellyColor(session, avatarId!!)
                floatArrayOf(jelly[0], jelly[1], jelly[2], 1f)
            }
            AvatarMarkerDraw.FULL ->
                if (isSelf) floatArrayOf(0.95f, 0.75f, 0.2f, 1f) else floatArrayOf(0.25f, 0.55f, 0.95f, 1f)
            AvatarMarkerDraw.HIDDEN -> return
        }
        val color = if (linearOutputActive) PcGl33Pipeline.linearizeColorRgba(rawColor) else rawColor

        // Evaluate skeletal pose for rigged avatar rendering (with AnimConstraints arbitration).
        val pose = PcAvatarRigging.computeAvatarPoseInto(
            workspace = avatarWorkspace,
            localRotations = emptyMap(),
            localPositionDeltas = emptyMap(),
            constraints = emptyList(),
        )
        lastRiggedAvatarsDrawn++

        // JELLY fallback or avatars without loaded rigged mesh attachments render the
        // articulated capsule/head fallback using the evaluated skeleton root transform.
        val body = primFaces(AVATAR_BODY_PARAMS)
        val head = primFaces(AVATAR_HEAD_PARAMS)
        // Avatar object positions sit near the avatar's centre; the marker is 1.8 m tall overall.
        Mat4.writeModel(item.pos.x, item.pos.y, item.pos.z - 0.15f, item.rot, 0.42f, 0.42f, 1.45f, scratchModel)
        drawMarkerFaces(body, scratchModel, color)
        val headOffset = pose.worldPositions.getOrNull(7) ?: Vec3(0f, 0f, 0.82f)
        Mat4.writeModel(item.pos.x, item.pos.y, item.pos.z + headOffset.z.coerceIn(0.65f, 0.95f), item.rot, 0.26f, 0.26f, 0.26f, scratchModel)
        drawMarkerFaces(head, scratchModel, color)
    }

    private fun uploadBonePalette(boneCount: Int) {
        if (boneUbo == 0 || boneCount <= 0) return
        val count = boneCount.coerceAtMost(PcAvatarRigging.MAX_GPU_BONES)
        bonePaletteBuf.clear()
        bonePaletteBuf.put(bonePaletteScratch, 0, count * 16)
        bonePaletteBuf.flip()
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, boneUbo)
        GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0L, bonePaletteBuf)
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0)
    }

    private fun renderSunShadowPass(session: ViewerSession, eye: Vec3, sun: FloatArray) {
        shadowPassActive = false
        if (!lastSunShadowCaster || shadowDetail < 1 || shadowMaskedProg == 0) return
        val mapSize = lastSunShadowOptions?.mapSize?.coerceIn(512, 2048) ?: PcGl33Pipeline.DEFAULT_SHADOW_MAP_SIZE
        if (!shadowTarget.ensureSize(mapSize)) return

        val lightViewProj = PcGl33Pipeline.buildSunShadowMatrix(
            focusCenter = eye,
            sunDir = Vec3(sun[0], sun[1], sun[2]),
            halfExtent = 48f,
        )
        currentLightViewProj = lightViewProj
        shadowTarget.beginPass()
        GL20.glUseProgram(shadowMaskedProg)
        setMatrix(shadowMaskedU, "uLightViewProj", lightViewProj)
        GL20.glUniform1i(shadowMaskedU["uTex"] ?: -1, 0)
        GL20.glUniform1f(shadowMaskedU["uAlphaCutoff"] ?: -1, PcGl33Pipeline.DEFAULT_SHADOW_ALPHA_CUTOFF)

        var casters = 0
        for (item in items) {
            if (casters >= 256) break
            val o = item.obj
            if (o.isAvatar || o.pcode == PCode.PARTICLE_SYSTEM || o.pcode == PCode.GRASS) continue
            if (waterPrimPlans.planFor(o.localId) is WaterPrimRender.Plan.Water) continue
            val dist = kotlin.math.sqrt(distanceSq(item.pos, eye))
            if (dist > 64f) continue
            val faces = facesFor(o, eye, item.pos) ?: continue
            val model = Mat4.model(item.pos, item.rot, o.scale)
            setMatrix(shadowMaskedU, "uModel", model)
            for (gf in faces) {
                val appearance = o.textures?.face(gf.faceIndex)
                val alpha = appearance?.color?.get(3) ?: 1f
                if (alpha < 0.5f) continue
                val texId = if (appearance != null && appearance.hasTexture) glTexture(appearance.textureId, srgb = true) ?: 0 else 0
                if (texId != 0) {
                    bindTexture(0, texId)
                    GL20.glUniform1f(shadowMaskedU["uUseTex"] ?: -1, 1f)
                    GL20.glUniform4f(shadowMaskedU["uUvT"] ?: -1, appearance!!.repeatU, appearance.repeatV, appearance.offsetU, appearance.offsetV)
                    val rot = appearance.rotation
                    GL20.glUniform2f(shadowMaskedU["uUvRot"] ?: -1, kotlin.math.cos(rot), kotlin.math.sin(rot))
                } else {
                    bindTexture(0, whiteTex)
                    GL20.glUniform1f(shadowMaskedU["uUseTex"] ?: -1, 0f)
                    GL20.glUniform4f(shadowMaskedU["uUvT"] ?: -1, 1f, 1f, 0f, 0f)
                    GL20.glUniform2f(shadowMaskedU["uUvRot"] ?: -1, 1f, 0f)
                }
                GL20.glUniform1f(shadowMaskedU["uColorAlpha"] ?: -1, alpha)
                drawMesh(gf.gpu, posLoc = shadowPos, normLoc = -1, uvLoc = shadowUv, compLoc = -1)
            }
            casters++
        }
        unbindMeshVao()
        GL20.glUseProgram(0)
        shadowTarget.endPass()
        shadowPassActive = true
    }

    private fun renderPlanarMirrorPass(
        session: ViewerSession,
        camera: OrbitCamera,
        width: Int,
        height: Int,
        sun: FloatArray,
        sunColor: DoubleArray,
        ambient: DoubleArray,
        waterAmbient: DoubleArray,
        horizon: DoubleArray,
        water: Water,
        waterHeight: Float,
    ) {
        val eye = camera.eye()
        val activeMirror = PcPlanarMirrorMath.selectNearestMirror(planarMirrors, eye, drawDistance.toFloat())
        if (activeMirror == null) {
            lastActiveMirrorLocalId = -1L
            mirrorTarget.clearActiveMirror()
            return
        }
        if (!mirrorTarget.ensureSize(width, height)) {
            lastActiveMirrorLocalId = -1L
            mirrorTarget.clearActiveMirror()
            return
        }
        val basePose = MirrorCameraPose(eye = eye, center = camera.target, up = Vec3(0f, 0f, 1f))
        val reflectedPose = PcPlanarMirrorMath.reflectCameraPose(basePose, activeMirror.planePoint, activeMirror.planeNormal)
        val mirrorView = Mat4.lookAt(reflectedPose.eye, reflectedPose.center, reflectedPose.up)
        val aspect = mirrorTarget.width.toDouble() / mirrorTarget.height.coerceAtLeast(1).toDouble()
        val baseProjD = PcPlanarMirrorMath.buildPerspectiveProjectionMatrix(
            fovYDegrees = Math.toDegrees(fovRadians.toDouble()),
            aspect = aspect,
            near = 0.1,
            far = FAR_CLIP.toDouble(),
        )
        val obliqueProjD = PcPlanarMirrorMath.buildObliqueProjectionMatrix(
            reflectedPose = reflectedPose,
            planePoint = activeMirror.planePoint,
            planeNormal = activeMirror.planeNormal,
            standardProjection = baseProjD,
        ) ?: baseProjD
        val mirrorProj = PcPlanarMirrorMath.toMat4(obliqueProjD)
        val mirrorViewProj = mirrorProj * mirrorView

        lastActiveMirrorLocalId = activeMirror.localId
        mirrorPassRendering = true
        mirrorExcludeLocalId = activeMirror.localId
        linearOutputActive = true
        mirrorTarget.beginPass(activeMirror.localId, mirrorViewProj, hdrExposure)
        GL11.glClearColor(
            PcGl33Pipeline.srgbToLinear(horizon[0].toFloat()),
            PcGl33Pipeline.srgbToLinear(horizon[1].toFloat()),
            PcGl33Pipeline.srgbToLinear(horizon[2].toFloat()),
            1f,
        )
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT)
        // Reflected view flips handedness: switch front-face winding during mirror pass.
        GL11.glFrontFace(GL11.GL_CW)
        drawTerrain(session, mirrorView, mirrorProj, sun, sunColor, ambient, horizon, reflectedPose.eye)
        drawObjects(session, mirrorView, mirrorProj, sun, sunColor, ambient, horizon, reflectedPose.eye, transparent = false, water, waterHeight)
        GL11.glFrontFace(GL11.GL_CCW)
        mirrorTarget.endPass()
        mirrorPassRendering = false
        mirrorExcludeLocalId = -1L
    }

    private fun drawInstancedGrass(
        session: ViewerSession,
        view: Mat4,
        proj: Mat4,
        sun: FloatArray,
        sunColor: DoubleArray,
        ambient: DoubleArray,
        fog: DoubleArray,
        eye: Vec3,
        budget: ResolvedPcEffectsBudget,
    ) {
        if (grassProg == 0) { lastGrassBladesDrawn = 0; return }
        val grassObjects = items.filter { it.obj.pcode == PCode.GRASS }
        if (grassObjects.isEmpty()) { lastGrassBladesDrawn = 0; return }
        val patches = grassScene.build(session.scene, session.heightmap, eye)
        lastGrassBladesDrawn = instancedEffects.drawGrass(
            prog = grassProg,
            patches = patches,
            maxBlades = budget.maxGrassBlades,
            view = view,
            proj = proj,
            sunDir = sun,
            sunColor = sunColor,
            ambient = ambient,
            fogColor = fog,
            eye = eye,
            linearOutput = if (linearOutputActive) 1f else 0f,
            bindTextureForSpecies = { texId ->
                resolveOrRequestGlTexture(texId, srgb = true) ?: whiteTex
            },
        )
    }

    private fun drawInstancedParticles(
        session: ViewerSession,
        camera: OrbitCamera,
        view: Mat4,
        proj: Mat4,
        eye: Vec3,
        dt: Float,
        budget: ResolvedPcEffectsBudget,
    ) {
        if (particleProg == 0) { lastParticlesDrawn = 0; return }
        val sprites = if (budget.particleStepDivisor <= 1 || (effectsFrameCounter % budget.particleStepDivisor == 0L)) {
            particleScene.step(dt.coerceIn(0f, 0.1f), session.scene)
        } else {
            particleScene.step(0f, session.scene)
        }
        if (sprites.isEmpty()) { lastParticlesDrawn = 0; return }
        val forward = (camera.target - eye).normalized()
        val worldUp = Vec3(0f, 0f, 1f)
        val camRight = Vec3(
            forward.y * worldUp.z - forward.z * worldUp.y,
            forward.z * worldUp.x - forward.x * worldUp.z,
            forward.x * worldUp.y - forward.y * worldUp.x,
        ).normalized()
        val camUp = Vec3(
            camRight.y * forward.z - camRight.z * forward.y,
            camRight.z * forward.x - camRight.x * forward.z,
            camRight.x * forward.y - camRight.y * forward.x,
        ).normalized()
        lastParticlesDrawn = instancedEffects.drawParticles(
            prog = particleProg,
            sprites = sprites,
            maxParticles = budget.maxParticles,
            view = view,
            proj = proj,
            camRight = camRight,
            camUp = camUp,
            linearOutput = if (linearOutputActive) 1f else 0f,
            bindTextureForSprite = { texId ->
                resolveOrRequestGlTexture(texId, srgb = true) ?: whiteTex
            },
        )
    }

    private fun sweepRetiredGeometry() {
        primCache.sweepPending(frameActiveFaces) { deleteMesh(it.gpu) }
    }

    private fun drawTreeMarker(item: Item) {
        val trunk = primFaces(TREE_TRUNK_PARAMS)
        val cone = primFaces(TREE_CONE_PARAMS)
        Mat4.writeModel(item.pos.x, item.pos.y, item.pos.z + 1f, item.rot, 0.35f, 0.35f, 2f, scratchModel)
        drawMarkerFaces(trunk, scratchModel, TREE_TRUNK_COLOR)
        Mat4.writeModel(item.pos.x, item.pos.y, item.pos.z + 4.2f, item.rot, 3.2f, 3.2f, 5.5f, scratchModel)
        drawMarkerFaces(cone, scratchModel, TREE_CONE_COLOR)
    }

    private fun drawMarkerFaces(faces: List<GpuFace>, model: FloatArray, color: FloatArray) {
        setMatrix(litU, "uModel", model)
        Mat4.writeNormalMatrix(model, scratchNormal)
        GL20.glUniformMatrix3fv(litU["uNormalMat"] ?: -1, false, scratchNormal)
        if (faceStateCache.needsColor(color[0], color[1], color[2], color[3])) {
            GL20.glUniform4f(litU["uColor"] ?: -1, color[0], color[1], color[2], color[3])
        }
        if (faceStateCache.needsUseTex(0f)) {
            GL20.glUniform1f(litU["uUseTex"] ?: -1, 0f)
        }
        if (faceStateCache.needsFullbright(0f)) {
            GL20.glUniform1f(litU["uFullbright"] ?: -1, 0f)
        }
        if (faceStateCache.needsEmissive(0f, 0f, 0f)) {
            GL20.glUniform3f(litU["uEmissive"] ?: -1, 0f, 0f, 0f)
        }
        if (faceStateCache.needsUvT(1f, 1f, 0f, 0f)) {
            GL20.glUniform4f(litU["uUvT"] ?: -1, 1f, 1f, 0f, 0f)
        }
        if (faceStateCache.needsUvRot(1f, 0f)) {
            GL20.glUniform2f(litU["uUvRot"] ?: -1, 1f, 0f)
        }
        if (faceStateCache.needsTexUnit0(whiteTex)) {
            bindTexture(0, whiteTex)
        }
        for (gf in faces) drawMesh(gf.gpu, posLoc = litPos, normLoc = litNorm, uvLoc = litUv, compLoc = -1)
    }

    // ------------------------------------------------------------------ GL plumbing

    private fun setMatrix(uniforms: Map<String, Int>, name: String, m: Mat4) {
        GL20.glUniformMatrix4fv(uniforms[name] ?: -1, false, m.m)
    }

    private fun setMatrix(uniforms: Map<String, Int>, name: String, m: FloatArray) {
        GL20.glUniformMatrix4fv(uniforms[name] ?: -1, false, m)
    }

    private fun bindTexture(unit: Int, id: Int) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id)
    }

    /**
     * The uploaded GL handle for a fetched texture, uploading it on
     * first use. Eviction (design §6) runs before the upload: if the
     * new texture's exact mip-chain bytes would push the store past
     * the 256 MiB budget, least-recently-used textures not used this
     * frame are evicted (handles deleted) first. A cache hit marks
     * the texture used this frame, so it can never be evicted under
     * itself.
     */
    /**
     * The GL handle of the registered media texture for this face, or null
     * while no frame has landed (the viewer's setPlaying gate: the face
     * keeps its diffuse texture until the first frame). The impl must exist
     * and the registry must hold the texture — a face whose impl is still
     * loading with no frame keeps its diffuse texture. Marks the texture
     * used, so the 30 s prune never drops a texture mid-draw.
     */
    private fun mediaGlTextureForFace(o: SimObject, faceIndex: Int): Int? {
        val playback = mediaPlayback ?: return null
        val fullId = o.fullId ?: return null
        val impl = playback.mediaImplFor(fullId, faceIndex) ?: return null
        if (mediaRegistry.get(impl.mediaTextureId) == null) return null
        return mediaGlTex[impl.mediaTextureId]
    }

    /**
     * Object-media frames (design §6, Phase 5 playback, mirror cycle 67):
     * drain the session's decoded frames and upload each dirty rect into
     * its media texture; prune textures idle past the viewer's 30 s rule.
     * Runs on the render thread with the GL context current, once per
     * frame — the trunk's `WorldRenderer` drain. A (re)created texture is
     * a full upload through [uploadRawTexture] (CLAMP_TO_EDGE, LINEAR, no
     * mips — the trunk's levels = 1); a steady frame is a dirty-rect
     * `glTexSubImage2D`. The trunk does NOT recreate the GL texture on
     * every update (the viewer does so only to dodge a Windows/Nvidia GL
     * blocking quirk) — neither does this bridge.
     */
    private fun drainMediaFrames() {
        val playback = mediaPlayback ?: return
        val nowMs = System.currentTimeMillis()
        for (id in mediaRegistry.prune(nowMs)) {
            mediaGlTex.remove(id)?.let { GL11.glDeleteTextures(it) }
        }
        for (event in playback.drainMediaFrames()) {
            val impl = playback.mediaImplFor(event.objectId, event.faceIndex) ?: continue
            when (val update = mediaRegistry.applyFrame(impl.mediaTextureId, event.frame, impl.backgroundColorArgb, impl.needsNewTexture, nowMs)) {
                is MediaTextureUpdate.Created -> {
                    mediaGlTex.remove(impl.mediaTextureId)?.let { GL11.glDeleteTextures(it) }
                    mediaGlTex[impl.mediaTextureId] = uploadRawTexture(update.width, update.height, update.pixels)
                }
                is MediaTextureUpdate.DirtyRect -> {
                    val tex = mediaGlTex[impl.mediaTextureId] ?: continue
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex)
                    val buf = BufferUtils.createByteBuffer(update.pixels.size)
                    buf.put(update.pixels); buf.flip()
                    GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, update.x, update.y, update.width, update.height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf)
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
                }
                MediaTextureUpdate.Invalid -> continue
            }
            playback.markMediaTextureCreated(event.objectId, event.faceIndex)
        }
    }

    /**
     * Check resident GPU textures in [texStore] first; only call [textureRequest]
     * and [glTexture] when the texture is not already uploaded.
     */
    internal fun resolveOrRequestGlTexture(id: Uuid, srgb: Boolean = true): Int? {
        texStore.get(id)?.let { return it }
        textureRequest(id)
        return glTexture(id, srgb = srgb)
    }

    private fun resolveFaceTexture(id: Uuid, srgb: Boolean, out: FaceTextureLookup) {
        val resident = texStore.get(id)
        if (resident != null) {
            out.texId = resident
            out.hasAlpha = texStore.hasAlpha(id) == true
            return
        }
        textureRequest(id)
        val texData = texturePeek(id)
        if (texData != null) {
            out.hasAlpha = texData.hasAlpha
            out.texId = glTexture(id, srgb = srgb) ?: 0
        } else {
            out.texId = 0
            out.hasAlpha = false
        }
    }

    /** Selftest hook: seed [texStore] without a GL context to verify GPU-first texture checks. */
    internal fun recordResidentTextureForTest(id: Uuid, glId: Int, dataBytes: Long, width: Int, hasAlpha: Boolean) {
        texStore.record(id, glId, dataBytes, width = width, hasAlpha = hasAlpha)
    }

    /** Selftest hook: run the exact GPU-first face texture lookup path and return `(glId, hasAlpha)`. */
    internal fun resolveFaceTextureForTest(id: Uuid): Pair<Int, Boolean> {
        resolveFaceTexture(id, srgb = true, out = scratchFaceTexLookup)
        return scratchFaceTexLookup.texId to scratchFaceTexLookup.hasAlpha
    }

    internal fun copySunDirDouble(sun: FloatArray): DoubleArray {
        scratchSunDirDouble[0] = sun[0].toDouble()
        scratchSunDirDouble[1] = sun[1].toDouble()
        scratchSunDirDouble[2] = sun[2].toDouble()
        return scratchSunDirDouble
    }

    private fun itemsByLocalId(): Map<Long, Item> {
        if (cachedItemsByLocalIdVersion != itemsVersion) {
            val map = HashMap<Long, Item>(items.size)
            for (item in items) map[item.obj.localId] = item
            cachedItemsByLocalId = map
            cachedItemsByLocalIdVersion = itemsVersion
        }
        return cachedItemsByLocalId
    }

    /** Selftest hook: set scene items + version to verify [itemsByLocalId] caching across frames. */
    internal fun setItemsForTest(version: Long, objs: List<SimObject>) {
        itemsVersion = version
        items = objs.map { Item(it, it.position, it.rotation) }
    }

    /** Selftest hook: expose cached `itemsByLocalId` map reference for identity/reuse assertions. */
    internal fun itemsByLocalIdForTest(): Map<Long, Any> = itemsByLocalId()

    private fun glTexture(id: Uuid, srgb: Boolean = true): Int? {
        texStore.get(id)?.let { return it }
        if (!texStore.canUpload()) return null
        val data = texturePeek(id) ?: return null
        val bytes = TextureEviction.gpuBytes(data)
        texStore.evictFor(bytes)
        val tex = uploadTextureData(data, srgb = srgb)
        // Remember both width (for spot-projector PROJECTOR_LOD) and hasAlpha
        // (for GPU-first transparency checks after textureFetcher releases decoded pixels).
        texStore.record(id, tex, bytes, width = data.levelWidth(0), hasAlpha = data.hasAlpha)
        textureUploaded(id)
        return tex
    }

    private fun uploadTextureData(data: TextureData, srgb: Boolean = true): Int {
        val tex = GL11.glGenTextures()
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR)
        val internalFormat = if (srgb) GL21.GL_SRGB8_ALPHA8 else GL11.GL_RGBA8
        try {
            var buf = uploadBuf
            data.levels.forEachIndexed { level, bytes ->
                if (buf == null || buf.capacity() < bytes.size) {
                    buf = BufferUtils.createByteBuffer(bytes.size)
                    uploadBuf = buf
                }
                val b = buf
                b.clear()
                b.put(bytes)
                b.flip()
                GL11.glTexImage2D(
                    GL11.GL_TEXTURE_2D, level, internalFormat,
                    data.levelWidth(level), data.levelHeight(level), 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b,
                )
            }
        } finally {
            if ((uploadBuf?.capacity() ?: 0) > MAX_REUSABLE_UPLOAD_BUFFER_BYTES) {
                uploadBuf = null
            }
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun uploadRawTexture(w: Int, h: Int, bytes: ByteArray, singleChannel: Boolean = false): Int {
        val tex = GL11.glGenTextures()
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        try {
            var buf = uploadBuf
            if (buf == null || buf.capacity() < bytes.size) {
                buf = BufferUtils.createByteBuffer(bytes.size)
                uploadBuf = buf
            }
            buf.clear()
            buf.put(bytes)
            buf.flip()
            if (singleChannel) {
                // OpenGL 3.3 Core removes GL_LUMINANCE8 / GL_LUMINANCE; use GL_R8 / GL_RED.
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R8, w, h, 0, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE, buf)
            } else {
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf)
            }
        } finally {
            if ((uploadBuf?.capacity() ?: 0) > MAX_REUSABLE_UPLOAD_BUFFER_BYTES) {
                uploadBuf = null
            }
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
        return tex
    }

    internal fun acquireMeshVertexBuffer(minFloats: Int): FloatBuffer {
        val required = minFloats.coerceAtLeast(1)
        var buf = meshVertexBuf
        if (buf == null || buf.capacity() < required) {
            buf = BufferUtils.createFloatBuffer(required)
            meshVertexBuf = buf
        }
        return buf
    }

    internal fun acquireMeshIndexBuffer(minInts: Int): IntBuffer {
        val required = minInts.coerceAtLeast(1)
        var buf = meshIndexBuf
        if (buf == null || buf.capacity() < required) {
            buf = BufferUtils.createIntBuffer(required)
            meshIndexBuf = buf
        }
        return buf
    }

    internal fun releaseOversizedMeshStagingBuffers() {
        if ((meshVertexBuf?.capacity() ?: 0) > MAX_REUSABLE_UPLOAD_BUFFER_FLOATS) {
            meshVertexBuf = null
        }
        if ((meshIndexBuf?.capacity() ?: 0) > MAX_REUSABLE_UPLOAD_BUFFER_INTS) {
            meshIndexBuf = null
        }
    }

    internal fun meshVertexBufferRefForTest(): FloatBuffer? = meshVertexBuf
    internal fun meshIndexBufferRefForTest(): IntBuffer? = meshIndexBuf

    private fun uploadMesh(
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        comps: FloatArray?,
        indices: IntArray,
        jointIndices: IntArray? = null,
        jointWeights: FloatArray? = null,
        posLoc: Int = litPos,
        normLoc: Int = litNorm,
        uvLoc: Int = litUv,
        compLoc: Int = -1,
    ): GpuMesh {
        val vao = if (useVao) {
            val id = GL30.glGenVertexArrays()
            GL30.glBindVertexArray(id)
            id
        } else {
            0
        }
        try {
            val vertexCount = positions.size / 3
            val hasUv = vertexCount > 0 && uvs.size >= vertexCount * 2
            val hasComp = vertexCount > 0 && comps != null && comps.size >= vertexCount
            val expectedLayout = InterleavedVertexLayout.compute(vertexCount, hasUv = hasUv, hasComp = hasComp)
            val vBuf = acquireMeshVertexBuffer(expectedLayout.totalFloats)
            val layout = InterleavedVertexLayout.packInto(positions, normals, uvs, comps, vBuf)

            val vboId = GL15.glGenBuffers()
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId)
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vBuf, GL15.GL_STATIC_DRAW)
            if (useVao) {
                if (posLoc >= 0) {
                    GL20.glEnableVertexAttribArray(posLoc)
                    GL20.glVertexAttribPointer(posLoc, 3, GL11.GL_FLOAT, false, layout.strideBytes, layout.posOffsetBytes.toLong())
                }
                if (normLoc >= 0) {
                    GL20.glEnableVertexAttribArray(normLoc)
                    GL20.glVertexAttribPointer(normLoc, 3, GL11.GL_FLOAT, false, layout.strideBytes, layout.normOffsetBytes.toLong())
                }
                if (uvLoc >= 0 && layout.uvOffsetBytes >= 0) {
                    GL20.glEnableVertexAttribArray(uvLoc)
                    GL20.glVertexAttribPointer(uvLoc, 2, GL11.GL_FLOAT, false, layout.strideBytes, layout.uvOffsetBytes.toLong())
                }
                if (compLoc >= 0 && layout.compOffsetBytes >= 0) {
                    GL20.glEnableVertexAttribArray(compLoc)
                    GL20.glVertexAttribPointer(compLoc, 1, GL11.GL_FLOAT, false, layout.strideBytes, layout.compOffsetBytes.toLong())
                }
            }

            val jbo = if (jointIndices != null && jointIndices.isNotEmpty()) {
                val id = GL15.glGenBuffers()
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, id)
                val jb = acquireMeshVertexBuffer(jointIndices.size)
                jb.clear()
                for (ji in jointIndices) jb.put(ji.toFloat())
                jb.flip()
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, jb, GL15.GL_STATIC_DRAW)
                id
            } else {
                0
            }
            val wbo = if (jointWeights != null && jointWeights.isNotEmpty()) {
                val id = GL15.glGenBuffers()
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, id)
                val wb = acquireMeshVertexBuffer(jointWeights.size)
                wb.clear()
                wb.put(jointWeights)
                wb.flip()
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, wb, GL15.GL_STATIC_DRAW)
                id
            } else {
                0
            }

            val ibo = GL15.glGenBuffers()
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ibo)
            val ib = acquireMeshIndexBuffer(indices.size)
            ib.clear()
            ib.put(indices)
            ib.flip()
            GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, ib, GL15.GL_STATIC_DRAW)

            if (vao != 0) {
                // Restore fallback core VAO BEFORE unbinding GL_ELEMENT_ARRAY_BUFFER so the per-mesh VAO keeps its IBO binding
                // and OpenGL 3.3 Core never has VAO 0 bound.
                GL30.glBindVertexArray(vaoId)
                faceStateCache.onExternalVaoBind(vaoId)
            }
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
            val totalFloats = layout.totalFloats +
                (jointIndices?.size ?: 0) + (jointWeights?.size ?: 0) + indices.size
            val gpuBytes = totalFloats.toLong() * 4L
            return GpuMesh(
                vao = vao,
                vbo = vboId,
                strideBytes = layout.strideBytes,
                normOffsetBytes = layout.normOffsetBytes,
                uvOffsetBytes = layout.uvOffsetBytes,
                compOffsetBytes = layout.compOffsetBytes,
                ibo = ibo,
                indexCount = indices.size,
                jbo = jbo,
                wbo = wbo,
                gpuBytes = gpuBytes,
                vaoPosLoc = posLoc,
                vaoNormLoc = normLoc,
                vaoUvLoc = uvLoc,
                vaoCompLoc = compLoc,
            )
        } finally {
            releaseOversizedMeshStagingBuffers()
        }
    }

    private fun uploadTerrainMesh(mesh: TerrainMeshBuilder.Mesh): GpuMesh =
        uploadMesh(
            mesh.positions, mesh.normals, FloatArray(0), mesh.comps, mesh.indices,
            posLoc = terPos, normLoc = terNorm, uvLoc = -1, compLoc = terComp,
        )

    private fun deleteMesh(g: GpuMesh) {
        if (g.vao != 0) {
            if (faceStateCache.activeVao == g.vao) unbindMeshVao()
            GL30.glDeleteVertexArrays(g.vao)
        }
        GL15.glDeleteBuffers(g.vbo)
        if (g.jbo != 0) GL15.glDeleteBuffers(g.jbo)
        if (g.wbo != 0) GL15.glDeleteBuffers(g.wbo)
        GL15.glDeleteBuffers(g.ibo)
    }

    private fun unbindMeshVao() {
        if (!useVao && vaoId == 0) return
        if (faceStateCache.needsVaoBind(vaoId)) {
            GL30.glBindVertexArray(vaoId)
        }
    }

    private fun drawMesh(
        g: GpuMesh,
        posLoc: Int,
        normLoc: Int,
        uvLoc: Int,
        compLoc: Int,
        jointsLoc: Int = -1,
        weightsLoc: Int = -1,
    ) {
        if (g.vao != 0 && jointsLoc < 0 && weightsLoc < 0 &&
            posLoc == g.vaoPosLoc && normLoc == g.vaoNormLoc &&
            uvLoc == g.vaoUvLoc && compLoc == g.vaoCompLoc
        ) {
            if (faceStateCache.needsVaoBind(g.vao)) {
                GL30.glBindVertexArray(g.vao)
            }
            GL11.glDrawElements(GL11.GL_TRIANGLES, g.indexCount, GL11.GL_UNSIGNED_INT, 0)
            return
        }
        unbindMeshVao()
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, g.vbo)
        if (posLoc >= 0) {
            GL20.glEnableVertexAttribArray(posLoc)
            GL20.glVertexAttribPointer(posLoc, 3, GL11.GL_FLOAT, false, g.strideBytes, 0L)
        }
        if (normLoc >= 0) {
            GL20.glEnableVertexAttribArray(normLoc)
            GL20.glVertexAttribPointer(normLoc, 3, GL11.GL_FLOAT, false, g.strideBytes, g.normOffsetBytes.toLong())
        }
        if (uvLoc >= 0 && g.uvOffsetBytes >= 0) {
            GL20.glEnableVertexAttribArray(uvLoc)
            GL20.glVertexAttribPointer(uvLoc, 2, GL11.GL_FLOAT, false, g.strideBytes, g.uvOffsetBytes.toLong())
        }
        if (compLoc >= 0 && g.compOffsetBytes >= 0) {
            GL20.glEnableVertexAttribArray(compLoc)
            GL20.glVertexAttribPointer(compLoc, 1, GL11.GL_FLOAT, false, g.strideBytes, g.compOffsetBytes.toLong())
        }
        if (jointsLoc >= 0 && g.jbo != 0) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, g.jbo)
            GL20.glEnableVertexAttribArray(jointsLoc)
            GL20.glVertexAttribPointer(jointsLoc, 4, GL11.GL_FLOAT, false, 0, 0L)
        }
        if (weightsLoc >= 0 && g.wbo != 0) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, g.wbo)
            GL20.glEnableVertexAttribArray(weightsLoc)
            GL20.glVertexAttribPointer(weightsLoc, 4, GL11.GL_FLOAT, false, 0, 0L)
        }
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
        GL11.glDrawElements(GL11.GL_TRIANGLES, g.indexCount, GL11.GL_UNSIGNED_INT, 0)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        if (posLoc >= 0) GL20.glDisableVertexAttribArray(posLoc)
        if (normLoc >= 0) GL20.glDisableVertexAttribArray(normLoc)
        if (uvLoc >= 0) GL20.glDisableVertexAttribArray(uvLoc)
        if (compLoc >= 0) GL20.glDisableVertexAttribArray(compLoc)
        if (jointsLoc >= 0) GL20.glDisableVertexAttribArray(jointsLoc)
        if (weightsLoc >= 0) GL20.glDisableVertexAttribArray(weightsLoc)
    }

    private companion object {
        const val AVATAR_CULL_RADIUS = 1.5f
        const val TREE_CULL_RADIUS = 5.0f
        val DEFAULT_FACE_COLOR = floatArrayOf(0.78f, 0.78f, 0.78f, 1f)
        val TREE_TRUNK_COLOR = floatArrayOf(0.4f, 0.28f, 0.16f, 1f)
        val TREE_CONE_COLOR = floatArrayOf(0.16f, 0.4f, 0.18f, 1f)
        /** Far plane of the frame's projection — also the E-3 far clip for nearby-light selection. */
        const val FAR_CLIP = 1200f
        /**
         * Killer Frost water prims (mirror cycle 85, D-W5): the detail
         * the plan feed builds prim meshes at — the detail the renderer
         * itself builds prim meshes at, so the plan matches what the
         * renderer draws. Vectors verify the V5 goldens at 24, 8 and 16.
         */
        const val WATER_PRIM_PLAN_MESH_DETAIL = 16
        const val WATER_PRIM_SCULPT_CACHE_MAX_ENTRIES = 64
        const val CPU_PRIM_FACES_CACHE_MAX_ENTRIES = 256

        /** Hard-coded sky/water/light used when environment sampling fails; see [sampleEnvironment]. */
        val FALLBACK_ENV: EnvSample = EnvSample(Env.DEFAULT_SKY, Env.DEFAULT_WATER, Env.skyState(Env.DEFAULT_SKY), estimated = true)

        const val TERRAIN_STRIDE = 2
        const val TERRAIN_REBUILD_MS = 500L
        const val STATS_REFRESH_MS = 500L
        const val HeightmapSize = 256
        /** Release the reusable direct upload buffer after an upload if an oversized mip exceeds 16 MiB. */
        const val MAX_REUSABLE_UPLOAD_BUFFER_BYTES = 16 * 1024 * 1024
        const val MAX_REUSABLE_UPLOAD_BUFFER_FLOATS = MAX_REUSABLE_UPLOAD_BUFFER_BYTES / 4
        const val MAX_REUSABLE_UPLOAD_BUFFER_INTS = MAX_REUSABLE_UPLOAD_BUFFER_BYTES / 4

        val AVATAR_BODY_PARAMS = PrimParams(pathCurve = 0x10, profileCurve = 0x00)
        val AVATAR_HEAD_PARAMS = PrimParams(pathCurve = 0x30, profileCurve = 0x05)
        val TREE_TRUNK_PARAMS = PrimParams(pathCurve = 0x10, profileCurve = 0x00)
        val TREE_CONE_PARAMS = PrimParams(pathCurve = 0x10, profileCurve = 0x00, taperX = 1f, taperY = 1f)

        val LIT_UNIFORMS = listOf(
            "uModel", "uView", "uProj", "uNormalMat", "uColor", "uTex", "uUseTex", "uUvT", "uUvRot",
            "uSunDir", "uSunColor", "uAmbient", "uFogColor", "uCamPos", "uFullbright", "uEmissive",
            // Punctual lights (E-3): array uniforms are looked up by their
            // "[0]" element name; setPunctualLights uploads them as arrays.
            "uLightCount", "uLightPos[0]", "uLightColor[0]", "uLightSize[0]", "uLightFalloff[0]",
            "uLightSpot[0]", "uLightSpotDir[0]",
            // Spot-light projector (design §6, E-3 material pass, mirror cycle 31).
            "uUseProjector", "uProjOrigin", "uProjAxis", "uProjRight", "uProjUp",
            "uProjTanHalfFov", "uProjAspect", "uProjNear", "uProjRange", "uProjFocus",
            "uProjAmbiance", "uProjLod", "uProjColor", "uProjFalloff", "uProjSize",
            "uProjCenter", "uProjShadow", "uProjMap",
            // Water fog (design §6, E-4 underwater, mirror cycle 32).
            "uUseWaterFog", "uWaterFogColor", "uWaterFogDensity", "uWaterFogKS", "uWaterHeight",
            // PBR water glint + underwater surface variant (design §6, E-4
            // remainder, mirror cycle 37): the trunk's uRoughness /
            // uReflectionLod / uSpecular + the gUnderWaterProgram swap,
            // as uniforms on the one lit program (drawWater sets them,
            // drawObjects resets them).
            "uUseWaterGlint", "uGlintRoughness", "uGlintSpecular", "uWaterUnderwater",
            // Displacer cuts (Killer Frost water prims, spec §3 d/x/k;
            // mirror cycle 89): the trunk's water.mat slots, as uniforms
            // on the one lit program (drawWater sets them, drawObjects
            // resets the count).
            "uTime", "uDisplacerCount",
            "uDisplacerRect0", "uDisplacerRect1", "uDisplacerRect2", "uDisplacerRect3",
            "uDisplacerWake0", "uDisplacerWake1", "uDisplacerWake2", "uDisplacerWake3",
            // Normal-map scroll on prim water (Killer Frost water prims,
            // mirror cycle 95, C94-1): the per-sync resolved wave
            // directions + the prim's normal map, on the one lit program
            // (drawWaterPrims sets them, everything else resets the gate).
            "uWaveDir1", "uWaveDir2", "uNormalMap", "uUseNormalMap",
            // Turbulence on prim water (Killer Frost water prims,
            // mirror cycle 96): the (1+T) small-wave boost, uploaded
            // per prim by drawWaterPrims, reset to 0 everywhere else.
            "uTurbulence",
            // Dynamic waves on prim water (Killer Frost water prims,
            // mirror cycle 105): the wave-time gate, uploaded per prim
            // by drawWaterPrims (absent = 1), set to 1 by drawWater
            // (region water is always animated), reset to 0 everywhere
            // else.
            "uDynamicWaves",
            // Caustics on prim water (Killer Frost water prims, spec
            // §3 `C`, 0-10, default 0; mirror cycle 109): the
            // surface-caustic strength, uploaded per prim by
            // drawWaterPrims (absent = 0), reset to 0 everywhere else.
            "uCaustics",
            // Volumetric lighting on prim water (Killer Frost water
            // prims, spec §3 `V`, 0/1, default 0; mirror cycle 111):
            // the sun-direction brightening of the underwater fog,
            // uploaded per prim by drawWaterPrims (absent = 0), reset
            // to 0 everywhere else. No new light-direction uniform:
            // the term reads the lit program's existing uSunDir.
            "uVolumetric",
            // Screen-space refraction on water (Killer Frost water
            // prims, spec §3 R/D/P; mirror cycle 118): the
            // RefractionPass texture + the resolved plan, uploaded per
            // water draw by drawWater (region) and drawWaterPrims (per
            // prim), reset to the .mat defaults everywhere else. The
            // sampler rides texture unit 3 (0 diffuse, 1 projector, 2
            // normal map); uViewportSize is the frame's viewport, for
            // the screen UV in the shader block below.
            "uRefractionMap", "uUseRefraction", "uRefractionOffset",
            "uRefractionEta", "uRefractionDispersion", "uRefractionDepth",
            "uViewportSize",
            // Analytic four-wave fallback on prim water (Killer Frost
            // water prims, mirror cycle 97, D96-3 follow-up): the trunk
            // water.mat :220-254 wave tables + pixel angle + normal
            // scale, uploaded once per drawWaterPrims call (they are
            // frame-constant — the trunk sets them once per material
            // creation), and the gate that keeps the branch prim-water
            // only (set 1 by drawWaterPrims, reset 0 everywhere else).
            "uFrequency", "uPhase", "uAmplitude", "uDirection01", "uDirection23",
            "uPixelAngle", "uNormalScale", "uUseWaterAnalytic",
            // Analytic amblit term (design §6, E-6 remainder, mirror
            // cycle 59): the per-frame bind from Amblit.resolveBind —
            // grey (LINEAR), light direction, precomputed mix weight 1-s.
            "uAmblitGrey", "uAmblitLightDir", "uAmblitWeight",
            // OpenGL 3.3 Core HDR / PBR / sun shadow / planar mirror uniforms.
            "uLinearOutput", "uPbrParams",
            "uLightViewProj", "uShadowMap", "uShadowParams",
            "uMirrorMap", "uUseMirror", "uMirrorViewProj",
        )
        val TERRAIN_UNIFORMS = listOf(
            "uView", "uProj", "uSunDir", "uSunColor", "uAmbient", "uFogColor", "uCamPos",
            "uTex0", "uTex1", "uTex2", "uTex3", "uComp", "uTile", "uHasComp",
            // Punctual lights (E-3, spec §5.5): terrain takes the same array.
            "uLightCount", "uLightPos[0]", "uLightColor[0]", "uLightSize[0]", "uLightFalloff[0]",
            "uLightSpot[0]", "uLightSpotDir[0]",
            // OpenGL 3.3 Core PBR terrain layers + sun shadow + linear HDR output.
            "uMrTex0", "uMrTex1", "uMrTex2", "uMrTex3", "uHasTerrainPbr", "uTerrainPbrParams",
            "uLightViewProj", "uShadowMap", "uShadowParams", "uLinearOutput",
        )
        val TONEMAP_UNIFORMS = listOf("uHdrTex", "uExposure")
        val SHADOW_UNIFORMS = listOf(
            "uModel", "uLightViewProj", "uTex", "uUseTex", "uUvT", "uUvRot", "uColorAlpha", "uAlphaCutoff",
        )
        val PARTICLE_UNIFORMS = listOf("uView", "uProj", "uCamRight", "uCamUp", "uTex", "uLinearOutput")
        val GRASS_UNIFORMS = listOf(
            "uView", "uProj", "uTime", "uTex", "uSunDir", "uSunColor", "uAmbient", "uFogColor", "uCamPos", "uLinearOutput",
        )

        const val LIT_VERTEX = """#version 330 core
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
uniform mat4 uModel;
uniform mat4 uView;
uniform mat4 uProj;
uniform mat3 uNormalMat;
out vec3 vN;
out vec2 vUv;
out vec3 vWorld;
void main() {
    vec4 w = uModel * vec4(aPos, 1.0);
    vWorld = w.xyz;
    vN = uNormalMat * aNormal;
    vUv = aUv;
    gl_Position = uProj * uView * w;
}
"""

        private const val PUNCTUAL_LIGHT_UNIFORMS = """uniform int uLightCount;
uniform vec3 uLightPos[6];
uniform vec3 uLightColor[6];
uniform float uLightSize[6];
uniform float uLightFalloff[6];
uniform float uLightSpot[6];
uniform vec3 uLightSpotDir[6];"""

        private fun punctualLightLoop(accumulator: String): String = """    for (int i = 0; i < 6; i++) {
        if (i >= uLightCount) break;
        float lsize = uLightSize[i];
        if (lsize <= 0.0) continue;
        vec3 ld = uLightPos[i] - vWorld;
        float ldist = length(ld);
        if (ldist >= lsize) continue;
        vec3 ldir = ld / max(ldist, 0.000001);
        float nld = ldist / lsize;
        float lt = 1.0 - clamp((nld + uLightFalloff[i]) / (1.0 + uLightFalloff[i]), 0.0, 1.0);
        float latten = lt * lt * 2.0;
        float pdiff = max(dot(n, ldir), 0.0);
        float spot = max(dot(-ldir, uLightSpotDir[i]), 1.0 - uLightSpot[i]);
        float spotAtten = spot * spot;
        $accumulator += uLightColor[i] * pdiff * latten * spotAtten;
    }"""

        val LIT_FRAGMENT = """#version 330 core
in vec3 vN;
in vec2 vUv;
in vec3 vWorld;
out vec4 fragColor;
uniform vec4 uColor;
uniform sampler2D uTex;
uniform float uUseTex;
uniform vec4 uUvT;
uniform vec2 uUvRot;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uAmbient;
uniform vec3 uFogColor;
uniform vec3 uCamPos;
uniform float uFullbright;
uniform vec3 uEmissive;
uniform float uLinearOutput;
uniform vec3 uPbrParams;
uniform mat4 uLightViewProj;
uniform sampler2D uShadowMap;
uniform vec4 uShadowParams;
uniform sampler2D uMirrorMap;
uniform float uUseMirror;
uniform mat4 uMirrorViewProj;
// Punctual lights (design §6, E-3 — forward pass, at most 6): position,
// colour premultiplied by intensity, forward size (= radius), falloff,
// spot flag (1 = spot, 0 = point), spot direction ((0,0,−1) rotated by
// the prim quaternion). No cutoff uniform — it has no renderer caller
// in the viewer either.
$PUNCTUAL_LIGHT_UNIFORMS
// Spot-light projector (design §6, E-3 material pass, mirror cycle 31;
// pinned spotLightF.glsl + deferredUtil.glsl at cf58687): the single bound
// textured spot's frustum, resolved by SpotProjector.kt. The Filament spot
// entity for this light is suppressed in syncFilamentLights — the light IS
// this term — so the entity and the term never double-count. uUseProjector 0
// (the default) adds nothing; a frame starts unbound until setProjector runs.
uniform float uUseProjector;
uniform vec3 uProjOrigin;
uniform vec3 uProjAxis;
uniform vec3 uProjRight;
uniform vec3 uProjUp;
uniform float uProjTanHalfFov;
uniform float uProjAspect;
uniform float uProjNear;
uniform float uProjRange;
uniform float uProjFocus;
uniform float uProjAmbiance;
uniform float uProjLod;
uniform vec3 uProjColor;
uniform float uProjFalloff;
uniform float uProjSize;
uniform vec3 uProjCenter;
// Shadow factor for the diffuse term only (spotLightF:319 multiplies the
// diffuse by shadow; :330 leaves the ambiance unshadowed). Always 1.0 in
// this chunk: the bound projector is excluded from the spot shadow slots,
// so no shadow map exists for it yet.
uniform float uProjShadow;
uniform sampler2D uProjMap;
// Water fog (design §6, E-4 underwater, mirror cycle 32; pinned
// waterFogF.glsl at cf58687): the viewer fogs objects in the alpha passes
// only, so the bridge gates this term per pass with uUseWaterFog (1 in the
// transparent pass, 0 in the opaque pass, reset by the water surface). The
// fog colour is the parsed sRGB fog colour (linearised in-shader, as the
// viewer does); the density is already modified for the underwater state by
// the per-frame resolve; KS is 1 / max(lightDir.z, 0.3).
uniform float uUseWaterFog;
uniform vec3 uWaterFogColor;
uniform float uWaterFogDensity;
uniform float uWaterFogKS;
uniform float uWaterHeight;
// PBR water glint + underwater surface variant (design §6, water bullet;
// mirror cycle 37, E-4 remainder): the trunk water.mat / underwater.mat
// port. uUseWaterGlint gates the GGX sun glint on the water surface;
// uGlintRoughness is 2x the blurMultiplier setting (the C++ bind),
// uGlintSpecular the WATER_SPECULAR colour (the scaled light colour, raw —
// linearised in-shader with the trunk's 2.2-gamma pair); uWaterUnderwater
// selects the stripped gUnderWaterProgram surface (refracted fog colour +
// water fog, no glint, no fresnel, no reflection) when the eye is below
// the plane. Only drawWater sets these; drawObjects resets them to 0, so
// prim faces never take either branch. The bridge has no reflection
// cubemap, so the probe-mip level (WaterGlint.probeLod) has no sampler to
// feed yet — the glint term below is the punctual half only.
uniform float uUseWaterGlint;
uniform float uGlintRoughness;
uniform vec3 uGlintSpecular;
uniform float uWaterUnderwater;
// Displacer cuts (Killer Frost water prims, spec §3 d/x/k; mirror cycle 89):
// the trunk water.mat port. uTime is seconds since the first frame (the
// wake ripple's clock — T89-6); uDisplacerCount gates every slot, so an
// unused slot is never read; the rects are world XY AABBs (minX, minY,
// maxX, maxY) and the wakes are k (0..10). Only drawWater sets these;
// drawObjects resets the count to 0, so prim faces never take the cut.
// The Z-range straddle test is CPU-side (cutsForLevel) — the shader
// tests XY only and never sees a Z range.
uniform float uTime;
uniform float uDisplacerCount;
uniform vec4 uDisplacerRect0;
uniform vec4 uDisplacerRect1;
uniform vec4 uDisplacerRect2;
uniform vec4 uDisplacerRect3;
uniform float uDisplacerWake0;
uniform float uDisplacerWake1;
uniform float uDisplacerWake2;
uniform float uDisplacerWake3;
// Normal-map scroll on prim water (Killer Frost water prims, spec §3
// S/W/O; mirror cycle 95, C94-1): the trunk water.mat port. The two
// direction uniforms are the per-sync resolved wave directions
// (prim-local → yaw → wind rotation → ×W); the map sampler is the prim's
// normal map on texture unit 2 (unit 0 is the diffuse sampler, unit 1
// the projector sampler); the gate is 1 while the map is resident, 0
// while it is still fetching — the flat fallback. Only drawWaterPrims
// sets these; drawWater, the wall loop and drawObjects reset the gate.
// Turbulence (spec §3 T, 0-1, default 0; mirror cycle 96): the small-wave
// boost — the 0.4/0.6 weights below carry (1+T), so at T = 0 the combine
// is today's line exactly and at T = 1 the small waves count double.
// Only drawWaterPrims sets it (per prim, from p.turbulence); drawWater,
// the wall loop and drawObjects reset it to 0.
uniform sampler2D uNormalMap;
uniform float uUseNormalMap;
uniform vec2 uWaveDir1;
uniform vec2 uWaveDir2;
uniform float uTurbulence;
uniform float uDynamicWaves;
uniform float uCaustics;
// Caustics (spec §3 `C`, 0-10, default 0; mirror cycle 109): the
// surface-caustic strength — the trunk water.mat surface form
// verbatim (see the term in main() below). Only drawWaterPrims
// sets it (per prim, from p.caustics — absent = 0); drawWater, the
// wall loop and drawObjects reset it to 0. The underwater variant
// and the walls do not consume it.
// Volumetric lighting (spec §3 `V`, 0/1, default 0; mirror cycle
// 111): the sun-direction brightening of the underwater fog — the
// trunk underwater.mat fog modulation verbatim (see the term in
// waterFog() below). Only drawWaterPrims sets it (per prim, from
// p.volumetricLighting — absent = 0); drawWater, the wall loop and
// drawObjects reset it to 0. The surface itself does not consume
// it, and neither do the walls: the footprint loop sets
// uUseWaterFog = 0, so the only waterFog() call during a footprint
// draw is the underwater-variant one. No new light-direction
// uniform: the term reads the lit program's existing uSunDir,
// uploaded every lit draw by setLitLighting.
uniform float uVolumetric;
// Screen-space refraction (Killer Frost water prims, spec §3 R/D/P;
// Phase 5 track, step (c)+(d); mirror cycle 118, Android 11b5e5d2):
// the trunk water.mat port. The RefractionPass texture (the scene
// behind the water, water entities excluded) is sampled with the
// resolved R/D/P offset — see the block in main() below. The sampler
// rides texture unit 3 (0 diffuse, 1 projector, 2 normal map); the
// gate is 1 while a texture is bound, 0 until the first bind lands
// (the pass has no GL target yet, so it is 0 today and the water
// renders exactly as before); the four plan uniforms are the per-sync
// resolved plan (offset scale a/b by eye side, eye-side-aware eta,
// dispersion P, depth D); the viewport size is the frame's viewport,
// for the screen UV. Only drawWater (region) and drawWaterPrims (per
// prim) set these; the wall loop and drawObjects reset the gate +
// the plan uniforms to the .mat defaults. The underwater variant
// and the walls do not consume them.
uniform sampler2D uRefractionMap;
uniform float uUseRefraction;
uniform float uRefractionOffset;
uniform float uRefractionEta;
uniform float uRefractionDispersion;
uniform float uRefractionDepth;
uniform vec2 uViewportSize;
// Dynamic waves (spec §3 Y, 0/1; mirror cycle 105): the wave-time
// gate — the scroll time below carries the gate, and so does the
// analytic phase below, so Y = 0 freezes the wave field at its t = 0
// shape while Y = 1 (or absent) is today's animated surface. Only
// drawWaterPrims sets it (per prim, from p.dynamicWaves — absent =
// 1); drawWater sets it to 1 explicitly (region water has no
// description and is always animated); the wall loop and drawObjects
// reset it to 0. The displacer wake reads raw uTime and is NOT gated.
// Analytic four-wave fallback (Killer Frost water prims, spec §3;
// mirror cycle 97, D96-3 follow-up): the trunk water.mat :220-254
// analytic path — the wave tables from the web renderer's
// WATER_WAVES (sky.ts), the pixel angle from the frame's fov +
// viewport height (PcWaterAnalytic.pixelAngle), the slope-to-normal
// scale. The gate keeps the branch prim-water only: the lit
// program is shared by all prim faces and the trunk's material is
// water-only, so only drawWaterPrims sets it (1 per call);
// drawWater, the wall loop and drawObjects reset it to 0. The
// fresnel pair is NOT declared here: the analytic fresnel has no
// bridge consumer yet (no reflection cubemap, C93-1 open — D97-8),
// so it lives in PcWaterAnalytic with vectors.
uniform vec4 uFrequency;
uniform vec4 uPhase;
uniform vec4 uAmplitude;
uniform vec4 uDirection01;
uniform vec4 uDirection23;
uniform float uPixelAngle;
uniform float uNormalScale;
uniform float uUseWaterAnalytic;
// Analytic amblit term (design §6, E-6 remainder, mirror cycle 59):
// the viewer's diffuse-ambient half of the (1-s)·amblit + s²·probe mix.
// uAmblitGrey is the LINEAR per-frame grey (Amblit.resolveBind, the
// non-classic greyscale luminance); uAmblitLightDir the direction
// towards the light, for the per-fragment normal factor;
// uAmblitWeight the PRECOMPUTED mix weight 1-s (0 at the default probe
// scale — the additive vanishes), NOT the raw probe scale: the CPU
// resolver owns the mix, so the shader stays dumb. The s² probe half is
// the IndirectLight intensity (WinUI shell; ShAmbient.iblIntensity),
// not a uniform here. Bound per frame from one resolveBind call, at the
// same cadence as the environment sync (setLitLighting, from the frame's
// currentAmblitBind). Unlit materials carry no amblit term — the terrain
// program has no such uniforms. The trunk runs its block unconditionally
// (weight 0 adds nothing); the bridge gates the term on the weight
// instead, so the default sky skips the linearise round-trip — same
// result, zero cost at defaults.
uniform float uAmblitGrey;
uniform vec3 uAmblitLightDir;
uniform float uAmblitWeight;
// PBR water glint — GGX pbrPunctual (class1/deferred/deferredUtil.glsl:
// 457-517, called from class3/environment/waterF.glsl:321), the trunk
// water.mat port. Metallic 1.0, so the term is purely specular; the caller
// multiplies by the sun colour (the sunlit_linear role). The normal is the
// distance-flattened wave normal (waterF:321): vdu is 1 overhead (no
// flattening) and 0 at grazing (full flattening, growing with distance).
// The bridge has no normal maps, so the base normal is the flat face
// normal the water quad already carries. Punctual is clamped to 10 like
// the viewer (:323); shadow/atten are 1.0 (no shadows yet, no attenuation).
vec3 waterGlint(vec3 n, vec3 viewDir, float dist, vec3 lightDir, float roughness, vec3 specular) {
    float rough = max(roughness, 8.0 / 255.0);
    float alphaRough = rough * rough;
    vec3 specLinear = pow(specular, vec3(2.2));
    float vdu = clamp(2.0 * viewDir.z, 0.0, 1.0);
    vec3 puncN = normalize(n + vec3(0.0, 0.0, 1.0) * (max(dist, 32.0) / 32.0 * (1.0 - vdu)));
    vec3 h = normalize(lightDir + viewDir);
    float nDotL = clamp(dot(puncN, lightDir), 0.001, 1.0);
    float nDotV = clamp(abs(dot(puncN, viewDir)), 0.001, 1.0);
    float nDotH = clamp(dot(puncN, h), 0.0, 1.0);
    float vDotH = clamp(dot(viewDir, h), 0.0, 1.0);
    float refl90 = clamp(max(max(specLinear.r, specLinear.g), specLinear.b) * 25.0, 0.0, 1.0);
    vec3 fresnel = specLinear + (vec3(refl90) - specLinear) * pow(clamp(1.0 - vDotH, 0.0, 1.0), 5.0);
    float attL = 2.0 * nDotL / (nDotL + sqrt(alphaRough * alphaRough + (1.0 - alphaRough * alphaRough) * (nDotL * nDotL)));
    float attV = 2.0 * nDotV / (nDotV + sqrt(alphaRough * alphaRough + (1.0 - alphaRough * alphaRough) * (nDotV * nDotV)));
    float roughSq = alphaRough * alphaRough;
    float fDen = (nDotH * roughSq - nDotH) * nDotH + 1.0;
    float distr = roughSq / (3.14159265 * fDen * fDen);
    vec3 specTerm = fresnel * (attL * attV) * distr / (4.0 * nDotL * nDotV);
    return clamp(nDotL * specTerm, vec3(0.0), vec3(10.0));
}
// sRGB→linear EOTF (design §6, sRGB bullet; pinned srgbF.glsl:26-42) — the
// fog colour is linearised with it, exactly as the viewer does
// (waterFogF.glsl:73, srgb_to_linear(kc.rgb)). The bridge's only sRGB
// decode: the projector samples stay raw (see the cycle-31 note), and the
// fog colour is the one decoded value — the selftest pins exactly one
// definition and exactly one call, on uWaterFogColor.
// Water fog (design §6, underwater bullet; mirror cycle 32, E-4):
// getWaterFogViewNoClip + applyWaterFogViewLinear (waterFogF.glsl:40-73,
// :103-110), ported to world space — the eye→fragment ray replaces the
// eye-space pos, the plane is z = uWaterHeight. A fragment above the plane
// is returned unchanged (the viewer would run atmosFragLighting there; the
// trunk has no such term — E-2 CLOSED). Below the plane the colour is
// multiplied by D and the linear fog colour × L is added. The colour here is
// display-encoded (the bridge samples every texture raw — no linear
// pipeline), so the fog runs on the 2.2-linearised colour and re-encodes —
// the same gamma pair the trunk's prim_blend.mat uses, not the viewer's
// exact sRGB EOTF (a bridge adaptation, same class as the cycle-31
// projector deviations).
vec3 srgbToLinear(vec3 c) {
    vec3 low = c / vec3(12.92);
    vec3 high = pow((c + vec3(0.055)) / vec3(1.055), vec3(2.4));
    return mix(high, low, lessThanEqual(c, vec3(0.04045)));
}
vec3 waterFog(vec3 color, vec3 fragPos) {
    if (fragPos.z > uWaterHeight) return color;
    vec3 eyePos = uCamPos;
    vec3 view = normalize(fragPos - eyePos);
    float es = -view.z;
    float e0 = max(uWaterHeight - eyePos.z, 0.0);
    // Ray–plane entry: the intersection when the eye is above, the eye
    // itself when below (waterFogF.glsl:91). The denominator is clamped so
    // the below-eye branch — where t is discarded by the mix — can never
    // divide by zero.
    float t = (uWaterHeight - eyePos.z) / min(view.z, -1e-6);
    vec3 int_v = mix(eyePos + view * t, eyePos, step(eyePos.z, uWaterHeight));
    float depth = length(fragPos - int_v);
    float l = max(depth, 0.1);
    float kd = uWaterFogDensity;
    float ks = uWaterFogKS;
    float t1 = -kd * pow(0.98, ks * e0);
    float t2 = kd + ks * es;
    float t3 = pow(0.98, t2 * l) - 1.0;
    float L = pow(min(t1 / t2 * t3, 1.0), 1.0 / 1.7);
    float D = pow(0.98, l * kd);
    vec3 lin = pow(color, vec3(2.2));
    // Volumetric lighting (Killer Frost water prims, spec §3 `V`, 0/1;
    // Phase 5 track, step (c)+(d); mirror cycle 111, Android 09a2beda):
    // a trunk choice — the spec gives the key but no formula, and a
    // true light-shaft pass (a screen-space ray march through the
    // volume) is out of scope for this chunk. This surface form
    // brightens the underwater fog where the eye looks toward the sun:
    // volumetric = max(dot(view, lightDir), 0)^2, so looking straight
    // at the sun doubles the fog contribution at V = 1 and looking
    // away leaves it untouched; V = 0 is today's fog exactly. Only
    // the fog term is modulated — the refracted surface tint
    // (lin * D) is not. The term is gated on the V uniform: the region
    // water never sets the uniform (it resets to 0) and its sun
    // direction stays unset there, so the normalize below only ever
    // runs when the prim renderer has set a real sun direction beside
    // V = 1 — and the bridge reads its existing uSunDir
    // (uploaded every lit draw by setLitLighting) where the trunk's
    // underwater.mat needed a new light-direction uniform. The surface itself does
    // not consume V: the footprint loop sets uUseWaterFog = 0, so the
    // only waterFog() call during a footprint draw is the
    // underwater-variant one; the walls reset V to 0.
    float volumetric = 0.0;
    if (uVolumetric > 0.5) {
        volumetric = pow(max(dot(view, normalize(uSunDir)), 0.0), 2.0);
    }
    lin = lin * D + srgbToLinear(uWaterFogColor) * L * (1.0 + uVolumetric * volumetric);
    return pow(lin, vec3(1.0 / 2.2));
}
// One displacer cut (spec §3 d/x/k): true when the fragment lies inside
// the displacer's world-XY footprint — the water surface is cut there
// (the displacer prim's own faces stay drawn). Outside, within a 1 m
// band of the edge, the wake strength k (0..10) ripples the surface
// normal: the spec gives no wake formula, so the band and the slope
// (up to 0.15 at k = 10, fading to nothing at the band's outer edge)
// are a trunk choice, not a viewer behaviour.
bool displacerCut(vec2 p, vec4 rect, float wake, float time, inout vec2 wakeSlope) {
    vec2 toEdge = p - clamp(p, rect.xy, rect.zw);
    float sd = length(toEdge);
    if (sd <= 0.0) return true;
    if (wake > 0.0 && sd < 1.0) {
        float falloff = 1.0 - sd;
        vec2 dir = toEdge / max(sd, 1e-4);
        wakeSlope += dir * (wake / 10.0) * 0.15 * falloff * sin(sd * 6.0 - time * 3.0);
    }
    return false;
}
float sampleSunShadow(vec3 worldPos, vec3 n) {
    if (uShadowParams.x < 0.5) return 1.0;
    vec4 ls = uLightViewProj * vec4(worldPos, 1.0);
    vec3 projCoords = ls.xyz / max(ls.w, 1e-6) * 0.5 + 0.5;
    if (projCoords.z > 1.0 || projCoords.x < 0.0 || projCoords.x > 1.0 || projCoords.y < 0.0 || projCoords.y > 1.0) {
        return 1.0;
    }
    float bias = max(uShadowParams.y * (1.0 - max(dot(n, normalize(uSunDir)), 0.0)), uShadowParams.y * 0.25);
    float texel = uShadowParams.z;
    float occluded = 0.0;
    for (int x = -1; x <= 1; x++) {
        for (int y = -1; y <= 1; y++) {
            float d = texture(uShadowMap, projCoords.xy + vec2(float(x), float(y)) * texel).r;
            occluded += (projCoords.z - bias > d) ? 1.0 : 0.0;
        }
    }
    return 1.0 - (occluded / 9.0) * uShadowParams.w;
}
vec3 evalDielectricSpecular(vec3 n, vec3 v, vec3 l, float rough, float specScale) {
    float nDotL = max(dot(n, l), 0.0);
    if (nDotL <= 0.0) return vec3(0.0);
    float nDotV = max(dot(n, v), 0.001);
    vec3 h = normalize(l + v);
    float nDotH = max(dot(n, h), 0.0);
    float vDotH = max(dot(v, h), 0.0);
    float a = max(rough * rough, 0.004);
    float a2 = a * a;
    float denom = nDotH * nDotH * (a2 - 1.0) + 1.0;
    float D = a2 / (3.14159265 * denom * denom);
    float k = (rough + 1.0);
    k = (k * k) / 8.0;
    float gV = nDotV / (nDotV * (1.0 - k) + k);
    float gL = nDotL / (nDotL * (1.0 - k) + k);
    float F0 = 0.04 * specScale;
    float F = F0 + (1.0 - F0) * pow(1.0 - vDotH, 5.0);
    float spec = (D * gV * gL * F) / max(4.0 * nDotV * nDotL, 0.001);
    return vec3(min(spec * nDotL, 4.0));
}
void main() {
    vec2 c = (vUv - 0.5) * uUvT.xy;
    vec2 uv = vec2(c.x * uUvRot.x - c.y * uUvRot.y, c.x * uUvRot.y + c.y * uUvRot.x) + 0.5 + uUvT.zw;
    vec4 base = uColor * mix(vec4(1.0), texture(uTex, uv), uUseTex);
    if (base.a < 0.02) discard;
    // Displacer cuts (see displacerCut above): the count gates every
    // slot, so unused slots are never read. The cut discards before the
    // normal is used, so cut fragments skip the lighting work; the wake
    // slope perturbs the one bridge normal (D-W18 — the trunk perturbs
    // both its surface and IBL normals, the bridge has only this one,
    // which feeds diffuse + projector + amblit + glint).
    vec2 wakeSlope = vec2(0.0);
    if (uDisplacerCount > 0.5 && displacerCut(vWorld.xy, uDisplacerRect0, uDisplacerWake0, uTime, wakeSlope)) discard;
    if (uDisplacerCount > 1.5 && displacerCut(vWorld.xy, uDisplacerRect1, uDisplacerWake1, uTime, wakeSlope)) discard;
    if (uDisplacerCount > 2.5 && displacerCut(vWorld.xy, uDisplacerRect2, uDisplacerWake2, uTime, wakeSlope)) discard;
    if (uDisplacerCount > 3.5 && displacerCut(vWorld.xy, uDisplacerRect3, uDisplacerWake3, uTime, wakeSlope)) discard;
    // Normal-map scroll on prim water (mirror cycle 95, C94-1 — the trunk
    // water.mat normal-map path, D95-1/D95-2): three scrolling coordinate
    // sets from world XY plus the resolved wave directions, one map
    // sampled three times (the trunk binds the same map in both slots
    // with a zero blend — the two-map form collapses to this), combined
    // (wave1 + wave2*0.4*(1+T) + wave3*0.6*(1+T))*0.5 (mirror cycle 96,
    // D96-1: the small-wave weights carry the turbulence boost; T = 0 is
    // today's line exactly). The tangent basis is the
    // identity (tangent +X, bitangent +Y, normal +Z), so the sampled
    // field is already world-space. Gate off, waveNormal takes the
    // analytic four-wave fallback below when the prim-water gate is
    // set (mirror cycle 97, D96-3 follow-up — the trunk water.mat
    // :220-254 analytic path); gate off and analytic off, it stays
    // the flat face normal (every non-water face, region water, the
    // walls). The wind keys move nothing in the fallback (D95-3);
    // S still moves it through uTime in the phase below and in the
    // wake ripple above. Y freezes both wave paths through the gate
    // (mirror cycle 105 — the scroll time and the analytic phase are
    // both gated, so Y = 0 holds a static snapshot of the wave
    // pattern) while the wake keeps reading raw uTime.
    // The wake slope still perturbs the one bridge normal afterwards
    // (D-W18 — the trunk perturbs both its surface and IBL normals),
    // and is NEVER scaled by T (D97-5).
    vec3 waveNormal = normalize(vN);
    if (uUseNormalMap > 0.5) {
        float t = uTime * 0.5 * uDynamicWaves;
        vec2 bigWave = vWorld.xy * vec2(0.04, 0.04) + uWaveDir1 * t * 0.055;
        vec2 littleA = vWorld.xy * vec2(0.45, 0.9) + uWaveDir2 * t * 0.13;
        vec2 littleB = vWorld.xy * vec2(0.1, 0.2) + uWaveDir1 * t * 0.1;
        vec3 wave1 = texture(uNormalMap, bigWave).rgb * 2.0 - 1.0;
        vec3 wave2 = texture(uNormalMap, littleA).rgb * 2.0 - 1.0;
        vec3 wave3 = texture(uNormalMap, littleB).rgb * 2.0 - 1.0;
        waveNormal = normalize((wave1 + wave2 * 0.4 * (1.0 + uTurbulence) + wave3 * 0.6 * (1.0 + uTurbulence)) * 0.5);
    } else if (uUseWaterAnalytic > 0.5) {
        // Analytic four-wave fallback (mirror cycle 97 — the trunk
        // water.mat :220-254 analytic path verbatim, bridge spelling):
        // the normal map has not landed yet, so the four-wave slope is
        // the fallback normal instead of the flat face normal. The
        // view direction and distance are computed here, in-branch, so
        // the other paths stay byte-identical. The fresnel half of the
        // trunk branch (:250-253) is NOT computed here — it has no
        // bridge consumer yet (no reflection cubemap, C93-1 — D97-8);
        // it lives in PcWaterAnalytic with vectors.
        vec4 frequency = uFrequency;
        vec4 phase = uPhase;
        vec4 amplitude = uAmplitude;
        vec2 direction[4];
        direction[0] = uDirection01.xy;
        direction[1] = uDirection01.zw;
        direction[2] = uDirection23.xy;
        direction[3] = uDirection23.zw;
        vec3 analyticViewDir = normalize(uCamPos - vWorld);
        float analyticDist = length(uCamPos - vWorld);
        // Ground footprint of one pixel, stretched at grazing angles. A wave whose
        // wavelength is shorter than two footprints would alias into speckle, so
        // each wave fades out once it drops below that limit.
        float footprint = analyticDist * uPixelAngle / max(analyticViewDir.z, 0.1);
        vec2 slope = vec2(0.0);
        for (int i = 0; i < 4; i++) {
            float weight = clamp(1.0 - footprint * frequency[i] / 3.14159, 0.0, 1.0);
            float arg = dot(direction[i], vWorld.xy) * frequency[i] + uTime * uDynamicWaves * phase[i];
            slope += direction[i] * amplitude[i] * frequency[i] * cos(arg) * weight;
        }
        // Turbulence (see the normal-mapped path above): the analytic
        // slope scales by the same (1 + T) factor — scaling the slope
        // changes the normal's direction (slope vs the fixed 1.0 z),
        // so it survives the normalize(), unlike a uniform scale of
        // the final normal. T = 0 leaves today's slope untouched.
        slope *= 1.0 + uTurbulence;
        waveNormal = normalize(vec3(-slope * uNormalScale, 1.0));
    }
    vec3 n = normalize(waveNormal + vec3(wakeSlope, 0.0));
    float shadowFactor = sampleSunShadow(vWorld, n);
    float diff = max(dot(n, uSunDir), 0.0) * shadowFactor;
    vec3 light = mix(uAmbient + uSunColor * diff, vec3(1.0), uFullbright);
    // Punctual lights: the legacy distance attenuation at the normalised
    // distance (mirrors punctualLightFactor in PunctualLights.kt), times
    // the spot-cone factor (mirrors spotAttenuation; SpotCutoff 90 is
    // implicit — a fragment behind the spot gets 0; SpotExponent 2 is
    // the squaring). A light contributes nothing outside its volume,
    // and fullbright faces — whose light was already mixed to 1.0
    // above — are untouched by it. The projection texture is NOT
    // sampled here: a spot lights as an untextured cone (spec §5.3) —
    // the bound projector's texture is sampled in the postLighting
    // term below instead (design §6, E-3 material pass, cycle 31).
${punctualLightLoop("light")}
    vec3 col = base.rgb * light + uEmissive;
    if (uFullbright < 0.5 && uUseWaterGlint < 0.5) {
        vec3 pbrV = normalize(uCamPos - vWorld);
        vec3 pbrSpec = evalDielectricSpecular(n, pbrV, normalize(uSunDir), uPbrParams.x, uPbrParams.z);
        col += pbrSpec * uSunColor * shadowFactor;
    }
    // Screen-space refraction (Killer Frost water prims, spec §3 R/D/P;
    // Phase 5 track, step (c)+(d); mirror cycle 118 — the trunk
    // water.mat block verbatim, bridge spelling): the resolved plan comes
    // from PcWaterRefraction (R = mode, a/b = offset scale by eye side,
    // D = assumed water depth, P = dispersion). The fragment's screen UV
    // is where this water fragment lands on screen
    // (gl_FragCoord.xy over the viewport size — the bridge is GLSL ES
    // 1.00 and has no getNormalizedViewportCoord), so the sample is the
    // behind the surface at that point, offset by the wave normal:
    // SIMPLE mode offsets by normal.xy * the resolved scale; IOR mode
    // refracts the view ray by Snell's law (eta from the plan — 1/1.33
    // above the surface, 1.33 below) and offsets by the refracted ray's
    // xy, falling back to the wave normal on total internal reflection
    // (refract returns the zero vector). Dispersion samples the three
    // channels at the resolver's spread (1 + P, 1, 1 - P), so P = 0
    // samples all channels together and P = 1 spreads red and blue
    // around green. The sample is the scene WITHOUT water fog, so it is
    // fogged toward the analytic tint above by the refracted ray's path
    // through the water column: 1 - exp(-fogDensity * 0.6 * D), the same
    // exponential shape and the same 0.6 fog-path constant as the opacity
    // term, with the resolved depth D in place of the view-path length —
    // murky water (or a deep D) keeps the analytic tint, clear shallow
    // water shows the scene. The caustics modulation below still applies
    // to the sampled colour, and the underwater branch below replaces
    // col wholesale, so underwater fragments are untouched.
    // Known unverified points (no device run yet): the refraction texture
    // is sampled raw — the refraction View runs post-processing OFF
    // (PcRefractionPass, mirror cycle 132 — Android 6d1e7a7f), so the
    // sample carries no ACES_LEGACY grade or FXAA and matches the
    // directly-visible scene, which the main view never tone-maps either; and the
    // transparent blend still composites the live framebuffer behind the
    // surface under the sampled colour, so a faint un-offset ghost remains
    // at low opacity. (The third cycle-118 point — the stereoscopic
    // preview sampling the last mono-pass texture — is CLOSED by mirror
    // cycle 119: the bridge owns one refraction pass per eye, bound
    // before that eye's main render; the cubemap capture still samples
    // the mono texture, by design.)
    if (uUseRefraction > 0.5) {
        vec2 refractUv = gl_FragCoord.xy / uViewportSize;
        vec2 offsetDir = n.xy;
        vec3 refractViewDir = normalize(uCamPos - vWorld);
        if (uRefractionEta > 0.001) {
            vec3 refr = refract(-refractViewDir, n, uRefractionEta);
            if (dot(refr, refr) > 0.0001) offsetDir = refr.xy;
        }
        float refractOff = uRefractionOffset;
        float refractDisp = uRefractionDispersion;
        vec3 sampled;
        sampled.r = texture(uRefractionMap, refractUv + offsetDir * refractOff * (1.0 + refractDisp)).r;
        sampled.g = texture(uRefractionMap, refractUv + offsetDir * refractOff).g;
        sampled.b = texture(uRefractionMap, refractUv + offsetDir * refractOff * (1.0 - refractDisp)).b;
        float refractFog = 1.0 - exp(-uWaterFogDensity * 0.6 * uRefractionDepth);
        col = mix(sampled, col, refractFog);
    }
    // Caustics (Killer Frost water prims, spec §3 `C`, 0-10; mirror
    // cycle 109 — the trunk water.mat surface form verbatim, bridge
    // spelling): the refracted colour is brightened where the wave
    // field tilts the surface normal — caustic =
    // ((1 - normal.z) * 4)^2, clamped to [0, 1] before squaring, so
    // flat water (normal.z = 1) is untouched and the tilted facets
    // shimmer as the waves move. One site, after both wave paths,
    // from the final post-wake normal `n` above (so the wake tilt
    // moves it too, and both the normal-mapped and the analytic
    // paths feed it). The strength scales with C/10, so C = 0 is
    // today's colour exactly and C = 10 doubles the refracted colour
    // at full tilt. D109-1 (bridge adaptation, stated): the bridge
    // has no reflection cubemap and no fresnel mix, so the
    // footprint's whole lit surface colour `col` IS the refracted
    // analogue — the trunk's `refracted` — and this is the only
    // place it is modulated. The term sits here, immediately after
    // `col` is defined, so the later additive terms (projector,
    // amblit, glint) are NOT modulated — the trunk's "only the
    // refracted colour" rule — and the underwater branch below
    // replaces `col` wholesale, so underwater fragments are
    // untouched (underwater.mat does not consume C, trunk test).
    float caustic = pow(clamp((1.0 - n.z) * 4.0, 0.0, 1.0), 2.0);
    col *= 1.0 + uCaustics * 0.1 * caustic;
    // Spot-light projector postLighting term (design §6, E-3 material
    // pass, mirror cycle 31): the viewer runs one deferred pass per spot;
    // this forward renderer adds the single bound projector's contribution
    // here — after the lit BRDF, before fog — the forward analogue of the
    // viewer's additive light-buffer pass. Diffuse + ambiance only: the
    // viewer's pbrPunctual specular lobe has no forward analogue here yet
    // (open gap). Two deliberate deviations from the Android Filament term
    // (prim_lit.mat, session 246): (1) this shader is GLSL ES 1.00, so
    // there is no absolute-lod fetch — the sample uses texture2D with a
    // lod bias, which shifts the computed lod rather than setting it
    // absolutely; the focus ramp still modulates the sample and the edge
    // fade still uses projLod. (2) No sRGB-to-linear decode — the bridge
    // samples every texture raw (no linear pipeline), so the term works
    // in the same gamma space as the rest of this shader. There is no
    // masked sibling here: this single lit program already discards on
    // base.a < 0.02, so one term covers opaque + masked faces.
    if (uUseProjector > 0.5) {
        vec3 projPos = vWorld;
        vec3 projToCenter = projPos - uProjCenter;
        float projCenterDist = length(projToCenter);
        vec3 projRel = projPos - uProjOrigin;
        float projZ = dot(projRel, uProjAxis);
        // clipProjectedLightVars (deferredUtil:254-285): discard beyond
        // the influence size or before the projector near plane. There
        // is deliberately no far clip — the viewer never tests z > 1.
        if (projCenterDist < uProjSize && projZ >= uProjNear) {
            float projX = dot(projRel, uProjRight);
            float projY = dot(projRel, uProjUp);
            vec2 projTc = vec2(0.5) + 0.5 * vec2(
                projX / (projZ * uProjTanHalfFov * uProjAspect),
                projY / (projZ * uProjTanHalfFov));
            // Cone test (spotLightF:295-297): proj_tc.x/y in (0,1), strict.
            if (all(greaterThan(projTc, vec2(0.0))) && all(lessThan(projTc, vec2(1.0)))) {
                // Focus ramp (getProjectedLightDiffuseColor,
                // deferredUtil:454-467): lod 0 while l_dist <= focus,
                // ramping to projLod at focus + range.
                float projLdist = dot(projPos - uProjCenter, uProjAxis);
                float projDiff = clamp((projLdist - uProjFocus) / uProjRange, 0.0, 1.0);
                float projLod = projDiff * uProjLod;
                // Diffuse sample (getTexture2DLodDiffuse, :384-413): the
                // projection texture is uploaded linear and decoded
                // in-shader on Android; here it is sampled raw (see the
                // deviations above).
                vec4 projPlcol = texture(uProjMap, projTc, projLod);
                // Diffuse edge fade (:384-413): det = min(lod/(projLod*0.5), 1),
                // edge = 0.25*det, fade = clamp(d/edge, 0, 1). lod 0 is the
                // sharpest — no fade — so an edge of 0 returns 1.0 (the
                // viewer's d/0 limit); projLod <= 0 likewise.
                float projDet = uProjLod > 0.0 ? min(projLod / (uProjLod * 0.5), 1.0) : 1.0;
                float projEdge = 0.25 * projDet;
                float projDmin = min(0.5 - abs(projTc.x - 0.5), 0.5 - abs(projTc.y - 0.5));
                float projEdgeFade = projEdge > 0.0 ? clamp(projDmin / projEdge, 0.0, 1.0) : 1.0;
                vec3 projDlit = uProjColor * projPlcol.rgb * projPlcol.a * projEdgeFade;
                // Distance attenuation (calcLegacyDistanceAttenuation,
                // deferredUtil:173-189): (1 - clamp((d+falloff)/(1+falloff)))^2 * 2.0.
                float projDistN = projCenterDist / uProjSize;
                float projAtten = 1.0 - clamp((projDistN + uProjFalloff) / (1.0 + uProjFalloff), 0.0, 1.0);
                float projDistAtten = projAtten * projAtten * 2.0;
                // Half-vector light direction uses the ORIGIN (spotLightF:245).
                vec3 projL = normalize(uProjOrigin - projPos);
                float projNl = max(dot(n, projL), 0.0);
                // PBR diffuse (spotLightF:319): intensity = dist_atten *
                // dlit * 3.25 * shadow; the forward BRDF is albedo/pi * NdotL.
                vec3 projDiffuse = projDlit * 3.25 * projDistAtten * uProjShadow
                    * (base.rgb / 3.14159265) * projNl;
                // Ambiance (getProjectedLightAmbiance, :423-442): sampled at
                // full projLod, NO focus ramp; radial falloff
                // (getTexture2DLodAmbient, :355-380); amb_da = ambiance *
                // (1 + nl^2*0.5+0.5), attenuated, capped at 1 - lit — the
                // trunk's lit proxy is projNl, so ambiance adds nothing
                // where the diffuse term already lights the fragment.
                // Noise is 1.0 (no dither texture in the trunk).
                vec4 projAmbTex = texture(uProjMap, projTc, uProjLod);
                vec2 projAmbOff = projTc - vec2(0.5);
                float projRadial = clamp((0.25 - dot(projAmbOff, projAmbOff)) / 0.25, 0.0, 1.0);
                vec3 projAmbRgb = projAmbTex.rgb * projAmbTex.a * projRadial;
                float projAmbDa = uProjAmbiance * (1.0 + (projNl * projNl * 0.5 + 0.5));
                projAmbDa *= projDistAtten;
                projAmbDa = min(projAmbDa, 1.0 - projNl);
                // Ambiance (spotLightF:330): amb_rgb * 3.25, unshadowed.
                vec3 projAmb = projAmbDa * uProjColor * projAmbRgb * 3.25
                    * (base.rgb / 3.14159265);
                col += projDiffuse + projAmb;
            }
        }
    }
    // Analytic amblit term (design §6, E-6 remainder, mirror cycle 59):
    // the viewer's diffuse-ambient half of the (1-s)·amblit + s²·probe mix
    // — the s² probe half is the IndirectLight intensity (WinUI shell;
    // ShAmbient.iblIntensity), this is the amblit half. The grey is the
    // LINEAR per-frame value (uAmblitGrey, from Amblit.resolveBind); the
    // normal factor is the viewer's ambientLighting(norm, light_dir)
    // (atmosphericsFuncs.glsl:137-144: min(|dot|, 1) * 0.5, squared,
    // 1 - that) applied per fragment to the face normal; the term is the
    // Lambertian forward analogue (baseColor/π). It ACCUMULATES into col
    // (+=, via the linearise round-trip below) after the projector term
    // above — it must never overwrite it. At the default probe scale the
    // weight is 0 and this adds nothing. NOT emissive (amblit is dim
    // irradiance, never trips bloom) and NOT ambientOcclusion (that
    // already carries the ORM occlusion). COLOUR-SPACE DECISION (O-M57-1,
    // decided this cycle — option (b)): col is display-encoded here, so
    // the linear term is added to the linearised col and re-encoded — the
    // waterFog gamma-pair pattern — NOT by carrying a display-encoded
    // grey (option (a) over-brightens ~5.5x at the worked values: grey
    // 0.0894, base 0.5, col linear 0.1 — (a) +0.053 display vs (b)
    // +0.0097; see winui/mirror59-windows-followup.md §4). The base is
    // linearised with the same 2.2 pair; the round-trip also linearises
    // the emissive + projector terms already in col — the same
    // approximation waterFog makes. Gated on the weight (the trunk runs
    // its block unconditionally; weight 0 adds nothing either way), so
    // the default sky renders bit-identical to before. There is no masked
    // sibling here: this single lit program already discards on
    // base.a < 0.02, so one term covers opaque + masked faces.
    if (uAmblitWeight > 0.0) {
        float amblitDot = min(abs(dot(n, uAmblitLightDir)), 1.0) * 0.5;
        float amblitFactor = 1.0 - amblitDot * amblitDot;
        vec3 amblitBaseLin = pow(base.rgb, vec3(2.2));
        vec3 amblitTerm = uAmblitGrey * amblitFactor * uAmblitWeight * (amblitBaseLin / 3.14159265);
        vec3 colLin = pow(col, vec3(2.2));
        col = pow(colLin + amblitTerm, vec3(1.0 / 2.2));
    }
    // Water fog (design §6, E-4 underwater, mirror cycle 32): the viewer's
    // alpha-passes-only rule, gated per pass by uUseWaterFog — the opaque
    // pass leaves this at 0, the transparent pass sets it. Order is pinned
    // for the bridge: projector term first, then water fog, then the
    // distance fog — the trunk's postLighting-vs-postLightingColor order
    // inside Filament 1.53.4 is unpinned, so the bridge pins its own.
    if (uUseWaterFog > 0.5) {
        col = waterFog(col, vWorld);
    }
    // PBR water glint + underwater surface variant (design §6, water
    // bullet; mirror cycle 37, E-4 remainder): only the water draw sets
    // these gates — drawObjects resets them to 0, so prim faces never take
    // either branch. The underwater variant comes first: from below the
    // surface shows the stripped gUnderWaterProgram (underWaterF.glsl:
    // 60-87), never the glint.
    float fragAlpha = base.a;
    if (uWaterUnderwater > 0.5) {
        // Refracted colour: the water's fog tint, lit by what reaches the
        // surface — the same term water.mat uses — then the water fog
        // (WaterFog.getWaterFogViewNoClip, the eye-below branch: the ray
        // starts at the eye). No reflection, no glint, no fresnel. The
        // bridge has no screenTex/exclusionTex, so the bump distortion
        // and mask are absent, exactly as in the trunk's underwater.mat.
        vec3 underRefracted = pow(clamp(uColor.rgb * (uAmbient + uSunColor * 0.6) * 1.6, 0.0, 1.0), vec3(1.0 / 2.2));
        col = waterFog(underRefracted, vWorld);
        // Opacity from the fog density along the view path, as in
        // underwater.mat. Viewed from below viewDir.z is negative, so
        // facing clamps to 0.12 and the surface is nearly opaque — the
        // fog colour dominates.
        vec3 underViewDir = normalize(uCamPos - vWorld);
        float facing = max(underViewDir.z, 0.12);
        fragAlpha = clamp(1.0 - exp(-uWaterFogDensity * 0.6 / facing), 0.45, 0.97);
    } else if (uUseWaterGlint > 0.5) {
        vec3 glintViewDir = normalize(uCamPos - vWorld);
        float glintDist = length(vWorld - uCamPos);
        col += waterGlint(n, glintViewDir, glintDist, normalize(uSunDir), uGlintRoughness, uGlintSpecular) * uSunColor;
    }
    float dist = length(vWorld - uCamPos);
    // The distance haze is a surface term: the underwater variant already
    // fogs through the water itself, so it skips this mix.
    if (uWaterUnderwater < 0.5) {
        float f = 1.0 - exp(-dist * 0.0011);
        col = mix(col, uFogColor, clamp(f, 0.0, 1.0));
    }
    if (uUseMirror > 0.5) {
        vec4 mirrorClip = uMirrorViewProj * vec4(vWorld, 1.0);
        if (mirrorClip.w > 0.0001) {
            vec2 mirrorUv = mirrorClip.xy / mirrorClip.w * 0.5 + 0.5;
            if (all(greaterThanEqual(mirrorUv, vec2(0.0))) && all(lessThanEqual(mirrorUv, vec2(1.0)))) {
                vec3 mirrorCol = texture(uMirrorMap, mirrorUv).rgb;
                vec3 mirrorV = normalize(uCamPos - vWorld);
                float fresnelMix = clamp(0.15 + 0.85 * pow(1.0 - max(dot(n, mirrorV), 0.0), 4.0), 0.15, 0.95);
                col = mix(col, mirrorCol, fresnelMix);
            }
        }
    }
    if (uLinearOutput < 0.5) {
        col = clamp(col, 0.0, 1.0);
    }
    fragColor = vec4(col, fragAlpha);
}
"""

        const val TERRAIN_VERTEX = """#version 330 core
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in float aComp;
uniform mat4 uView;
uniform mat4 uProj;
out vec3 vN;
out vec3 vWorld;
out float vComp;
void main() {
    vWorld = aPos;
    vN = aNormal;
    vComp = aComp;
    gl_Position = uProj * uView * vec4(aPos, 1.0);
}
"""

        val TERRAIN_FRAGMENT = """#version 330 core
in vec3 vN;
in vec3 vWorld;
in float vComp;
out vec4 fragColor;
uniform sampler2D uTex0;
uniform sampler2D uTex1;
uniform sampler2D uTex2;
uniform sampler2D uTex3;
uniform sampler2D uMrTex0;
uniform sampler2D uMrTex1;
uniform sampler2D uMrTex2;
uniform sampler2D uMrTex3;
uniform sampler2D uComp;
uniform float uTile;
uniform float uHasComp;
uniform float uHasTerrainPbr;
uniform vec2 uTerrainPbrParams;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uAmbient;
uniform vec3 uFogColor;
uniform vec3 uCamPos;
uniform mat4 uLightViewProj;
uniform sampler2D uShadowMap;
uniform vec4 uShadowParams;
uniform float uLinearOutput;
// Punctual lights (design §6, E-3 — forward pass, at most 6; same array
// as the lit program, spec §5.5): position, colour premultiplied by
// intensity, forward size (= radius), falloff, spot flag, spot
// direction. No cutoff uniform — it has no renderer caller.
$PUNCTUAL_LIGHT_UNIFORMS

float sampleTerrainShadow(vec3 worldPos, vec3 n) {
    if (uShadowParams.x < 0.5) return 1.0;
    vec4 ls = uLightViewProj * vec4(worldPos, 1.0);
    vec3 projCoords = ls.xyz / max(ls.w, 1e-6) * 0.5 + 0.5;
    if (projCoords.z > 1.0 || projCoords.x < 0.0 || projCoords.x > 1.0 || projCoords.y < 0.0 || projCoords.y > 1.0) {
        return 1.0;
    }
    float bias = max(uShadowParams.y * (1.0 - max(dot(n, normalize(uSunDir)), 0.0)), uShadowParams.y * 0.25);
    float texel = uShadowParams.z;
    float occluded = 0.0;
    for (int x = -1; x <= 1; x++) {
        for (int y = -1; y <= 1; y++) {
            float d = texture(uShadowMap, projCoords.xy + vec2(float(x), float(y)) * texel).r;
            occluded += (projCoords.z - bias > d) ? 1.0 : 0.0;
        }
    }
    return 1.0 - (occluded / 9.0) * uShadowParams.w;
}

void main() {
    vec2 tuv = vWorld.xy / uTile;
    vec3 c0 = texture(uTex0, tuv).rgb;
    vec3 c1 = texture(uTex1, tuv).rgb;
    vec3 c2 = texture(uTex2, tuv).rgb;
    vec3 c3 = texture(uTex3, tuv).rgb;
    float comp = vComp;
    if (uHasComp > 0.5) comp = texture(uComp, vWorld.xy / 256.0).r * 3.0;
    float cc = clamp(comp, 0.0, 2.999);
    int layer = int(floor(cc));
    float fr = cc - float(layer);
    vec3 base = layer == 0 ? mix(c0, c1, fr) : (layer == 1 ? mix(c1, c2, fr) : mix(c2, c3, fr));

    // Blend linear metallic-roughness maps across the 4 terrain layers (G = roughness, B = metallic).
    float roughness = uTerrainPbrParams.x;
    float metallic = uTerrainPbrParams.y;
    if (uHasTerrainPbr > 0.5) {
        vec2 mr0 = texture(uMrTex0, tuv).gb;
        vec2 mr1 = texture(uMrTex1, tuv).gb;
        vec2 mr2 = texture(uMrTex2, tuv).gb;
        vec2 mr3 = texture(uMrTex3, tuv).gb;
        vec2 mr = layer == 0 ? mix(mr0, mr1, fr) : (layer == 1 ? mix(mr1, mr2, fr) : mix(mr2, mr3, fr));
        roughness = clamp(mr.x, 0.04, 1.0);
        metallic = clamp(mr.y, 0.0, 1.0);
    }

    vec3 n = normalize(vN);
    vec3 v = normalize(uCamPos - vWorld);
    vec3 l = normalize(uSunDir);
    float shadowFactor = sampleTerrainShadow(vWorld, n);
    float nDotL = max(dot(n, l), 0.0);
    float nDotV = max(dot(n, v), 0.001);
    vec3 h = normalize(l + v);
    float nDotH = max(dot(n, h), 0.0);
    float vDotH = max(dot(v, h), 0.0);
    float a = max(roughness * roughness, 0.004);
    float a2 = a * a;
    float denom = nDotH * nDotH * (a2 - 1.0) + 1.0;
    float D = a2 / (3.14159265 * denom * denom);
    float k = (roughness + 1.0);
    k = (k * k) / 8.0;
    float gV = nDotV / (nDotV * (1.0 - k) + k);
    float gL = nDotL / (nDotL * (1.0 - k) + k);
    vec3 F0 = mix(vec3(0.04), base, metallic);
    vec3 F = F0 + (vec3(1.0) - F0) * pow(1.0 - vDotH, 5.0);
    vec3 spec = (D * gV * gL * F) / max(4.0 * nDotV * nDotL, 0.001);
    vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);

    // Punctual lights (same per-light terms as the lit program).
    vec3 plight = vec3(0.0);
${punctualLightLoop("plight")}
    vec3 direct = (kD * base + min(spec, vec3(4.0))) * uSunColor * nDotL * shadowFactor;
    vec3 col = base * (uAmbient + plight) + direct;
    float dist = length(vWorld - uCamPos);
    float f = 1.0 - exp(-dist * 0.0011);
    col = mix(col, uFogColor, clamp(f, 0.0, 1.0));
    if (uLinearOutput < 0.5) {
        col = clamp(col, 0.0, 1.0);
    }
    fragColor = vec4(col, 1.0);
}
"""
    }
}

/**
 * The one scene light (design §6, all-effects audit E-1; official
 * viewer getLightDirection/getLightDiffuse + setupHWLights): the sun
 * when it is up, the moon when only it is up, straight down
 * (0,0,-1) and black when neither body is up. Returns
 * (direction, diffuse). The base's EnvSample does NOT carry the
 * neither-up branch — its lightColor falls back to a 0.001× moon
 * diffuse and its lightDirection to the below-horizon moon — so the
 * shell derives it here from the state (no base-seed touch this
 * cycle; if the base ever lands E-1 itself, this stays correct —
 * it re-derives the same branch from the same state). The water's
 * light colour is the same diffuse: drawWater feeds uSunColor
 * through setLitLighting, the PC equivalent of the Android water
 * uLightColor. The fixed 3.0f sun intensity is NOT a gap
 * (official viewer non-classic ×3.0, deferredUtil:615): this shell
 * feeds the diffuse as-is into uSunColor and applies no intensity
 * factor — nothing added, nothing "fixed". sceneLightStrength
 * divides only the forward backlight; this shell has no backlight
 * yet, so there is nothing to divide here. E-2 is CLOSED
 * (deferred applies no haze to objects); E-6 is half-wired by
 * design decision, untouched here.
 */
internal fun sceneLight(state: SkyState): Pair<DoubleArray, DoubleArray> {
    val dir = if (state.sunUp) state.sunDirection
        else if (state.moonUp) state.moonDirection
        else doubleArrayOf(0.0, 0.0, -1.0)
    val diffuse = if (state.sunUp) state.sunDiffuse
        else if (state.moonUp) state.moonDiffuse
        else doubleArrayOf(0.0, 0.0, 0.0)
    return dir to diffuse
}

/**
 * The viewer detail (0 = lowest, 3 = highest) for a mesh object
 * [distance] metres from the camera with the given [scale], at
 * [lodFactor] — the [meshLodFor] resolve as a number, so the renderer
 * can both key the mesh cache and count the frame's histogram without
 * resolving twice (mirror cycle 14, O-LOD-UI-3). The bounding-sphere
 * radius is half the length of the scale vector (trunk choice — the
 * viewer's `mLODScaleBias` is unmodelled; 0.5·|scale| is the bounding
 * sphere of the scaled unit prim). Avatars never reach here (they draw
 * as prims).
 */
internal fun meshLodDetailFor(distance: Float, scale: Vec3, lodFactor: Float = MeshLod.DEFAULT_LOD_FACTOR): Int =
    MeshLod.selectDetail(distance, 0.5f * scale.length(), lodFactor)

/**
 * The `LlMesh` header key for a mesh object [distance] metres from the
 * camera with the given [scale], at [lodFactor] (design §6, mirror cycle
 * 13 — the Android trunk's `WorldRenderer.meshRadius` + `MeshLod`,
 * session 235). The bounding-sphere radius is half the length of the
 * scale vector (trunk choice — the viewer's `mLODScaleBias` is
 * unmodelled; 0.5·|scale| is the bounding sphere of the scaled unit
 * prim). Avatars never reach here (they draw as prims). The [SceneRenderer]
 * calls this per mesh object per frame, so the selected LOD rides in the
 * mesh-cache key and approach/retreat rebuilds the object at the new LOD.
 */
internal fun meshLodFor(distance: Float, scale: Vec3, lodFactor: Float = MeshLod.DEFAULT_LOD_FACTOR): String =
    MeshLod.lodName(meshLodDetailFor(distance, scale, lodFactor))
