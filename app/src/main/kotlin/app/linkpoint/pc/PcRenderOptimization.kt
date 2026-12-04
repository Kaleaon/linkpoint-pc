package app.linkpoint.pc

import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * Render-settings parity port — mirror cycle 116 (Android trunk
 * `6bb511b5`, "feat: add asset upload workflow and render settings").
 * Trunk-verbatim port of the pure parts of the trunk's
 * `app/linkpoint/viewer/world/WorldRenderOptimization.kt` (blob
 * `6806e6f1`, SHA-1-verified), renamed to the bridge's `Pc*`
 * convention. No Android imports, no Filament calls: the bridge is an
 * LWJGL/OpenGL renderer, so the Filament application points
 * (`DynamicResolutionOptions`, `Renderer.FrameRateOptions`,
 * `Surface.setFrameRate`) live in the WinUI 3 shell (spec
 * `mirror116-windows-spec.md` §5); this file is the resolved values +
 * the pure decisions, and [SceneRenderer] consumes the ones it can
 * (draw cap, frame gate, published resolution/vsync state).
 *
 * CORRECTED CONSTANTS (Android leg SHA-verified, spec
 * `c116-android/C116-ANDROID-RENDER-SETTINGS-SPEC.md`): the mirror
 * brief's Prefs ranges/defaults were wrong. The trunk's single source
 * of truth is `WorldRenderOptimization` — `Prefs` delegates to it —
 * and the real constants are draw 32–512 m default 128, objects
 * 300–2500 default 1000, LOD 0.5–4.0x default 1.25. The defaults equal
 * the MID preset; `RECOMMENDED = MID`. Ultra (512 m / 2500 / 4.0x)
 * sits exactly at the clamp maxima — a shell capping at 256 m / 2.0x
 * LOD cannot represent High-Ultra/Ultra (trap T116-2); the bridge's
 * sliders reach 512 m / 4.00x, so it can.
 *
 * Decisions D116-1..D116-13 live in `mirror116-windows-spec.md`.
 * The trunk's `WorldRenderOptimization.shouldRenderFrame`
 * (Choreographer gate) is TEST-ONLY DEAD CODE in the trunk — called
 * nowhere in production — so it is ported here ONLY as
 * [PcRenderOptimization.shouldRenderFrameBatterySaverTestOnly], marked
 * test-only, and never called by production code. The live gate is
 * [PcAdaptiveVSyncController.shouldRenderFrame].
 */

/**
 * Second Life–standard 7-step Quality & Speed graphics presets (`Low`
 * through `Ultra`), matching the official SL Viewer and Firestorm
 * Preferences → Graphics ladder — trunk values verbatim
 * (`WorldRenderOptimization.kt`, blob `6806e6f1`).
 */
enum class PcGraphicsPreset(
    val level: Int,
    val key: String,
    val label: String,
    val shortLabel: String,
    val summary: String,
    val drawDistanceMeters: Float,
    val maxDrawnObjects: Int,
    val lodFactor: Float,
    val dynamicResolutionEnabled: Boolean,
    val dynamicResolutionMinScale: Float,
    val shadowDetail: Int,
    val shadowResolutionScale: Float,
    val glowOn: Boolean,
    val dynamicSkyIbl: Boolean,
    val gpuSkinningEnabled: Boolean,
    val vramBudgetMb: Int,
    val maxAvatarComplexity: Int,
) {
    LOW(
        level = 0, key = "low", label = "Low", shortLabel = "Low",
        summary = "64m draw · 500 objects · 0.75x LOD · no shadows · max battery",
        drawDistanceMeters = 64f, maxDrawnObjects = 500, lodFactor = 0.75f,
        dynamicResolutionEnabled = true, dynamicResolutionMinScale = 0.60f,
        shadowDetail = 0, shadowResolutionScale = 0.5f, glowOn = false,
        dynamicSkyIbl = false, gpuSkinningEnabled = true, vramBudgetMb = 128,
        maxAvatarComplexity = 50_000,
    ),
    LOW_MID(
        level = 1, key = "low_mid", label = "Low-Mid", shortLabel = "Low-Mid",
        summary = "96m draw · 750 objects · 1.0x LOD · dynamic sky · no shadows",
        drawDistanceMeters = 96f, maxDrawnObjects = 750, lodFactor = 1.0f,
        dynamicResolutionEnabled = true, dynamicResolutionMinScale = 0.65f,
        shadowDetail = 0, shadowResolutionScale = 0.75f, glowOn = false,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 192,
        maxAvatarComplexity = 80_000,
    ),
    MID(
        level = 2, key = "mid", label = "Mid", shortLabel = "Mid",
        summary = "128m draw · 1000 objects · 1.25x LOD · sun shadows · glow on",
        drawDistanceMeters = 128f, maxDrawnObjects = 1000, lodFactor = 1.25f,
        dynamicResolutionEnabled = true, dynamicResolutionMinScale = 0.70f,
        shadowDetail = 1, shadowResolutionScale = 0.75f, glowOn = true,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 256,
        maxAvatarComplexity = 120_000,
    ),
    MID_HIGH(
        level = 3, key = "mid_high", label = "Mid-High", shortLabel = "Mid-High",
        summary = "160m draw · 1300 objects · 1.5x LOD · crisp sun shadows · dynamic res",
        drawDistanceMeters = 160f, maxDrawnObjects = 1300, lodFactor = 1.5f,
        dynamicResolutionEnabled = true, dynamicResolutionMinScale = 0.75f,
        shadowDetail = 1, shadowResolutionScale = 1.0f, glowOn = true,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 320,
        maxAvatarComplexity = 160_000,
    ),
    HIGH(
        level = 4, key = "high", label = "High", shortLabel = "High",
        summary = "224m draw · 1600 objects · 2.0x LOD · sun + projector shadows · native res",
        drawDistanceMeters = 224f, maxDrawnObjects = 1600, lodFactor = 2.0f,
        dynamicResolutionEnabled = false, dynamicResolutionMinScale = 0.85f,
        shadowDetail = 2, shadowResolutionScale = 1.0f, glowOn = true,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 512,
        maxAvatarComplexity = 200_000,
    ),
    HIGH_ULTRA(
        level = 5, key = "high_ultra", label = "High-Ultra", shortLabel = "High+",
        summary = "320m draw · 2000 objects · 2.5x LOD · high-res shadows & projectors",
        drawDistanceMeters = 320f, maxDrawnObjects = 2000, lodFactor = 2.5f,
        dynamicResolutionEnabled = false, dynamicResolutionMinScale = 0.90f,
        shadowDetail = 2, shadowResolutionScale = 1.25f, glowOn = true,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 768,
        maxAvatarComplexity = 260_000,
    ),
    ULTRA(
        level = 6, key = "ultra", label = "Ultra", shortLabel = "Ultra",
        summary = "512m draw · 2500 objects · 4.0x LOD · max shadows, VRAM & avatars",
        drawDistanceMeters = 512f, maxDrawnObjects = 2500, lodFactor = 4.0f,
        dynamicResolutionEnabled = false, dynamicResolutionMinScale = 1.0f,
        shadowDetail = 2, shadowResolutionScale = 1.5f, glowOn = true,
        dynamicSkyIbl = true, gpuSkinningEnabled = true, vramBudgetMb = 1024,
        maxAvatarComplexity = 350_000,
    );

    fun toSnapshot(): PcGraphicsQualitySnapshot = PcGraphicsQualitySnapshot(
        drawDistanceMeters = drawDistanceMeters,
        maxDrawnObjects = maxDrawnObjects,
        lodFactor = lodFactor,
        dynamicResolutionEnabled = dynamicResolutionEnabled,
        shadowDetail = shadowDetail,
        shadowResolutionScale = shadowResolutionScale,
        glowOn = glowOn,
        dynamicSkyIbl = dynamicSkyIbl,
        gpuSkinningEnabled = gpuSkinningEnabled,
        vramBudgetMb = vramBudgetMb,
        maxAvatarComplexity = maxAvatarComplexity,
    )

    companion object {
        val RECOMMENDED: PcGraphicsPreset = MID

        fun byLevel(level: Int): PcGraphicsPreset =
            entries[level.coerceIn(0, entries.lastIndex)]

        fun byKey(key: String?): PcGraphicsPreset = when (key?.lowercase()) {
            "balanced" -> MID
            else -> entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: RECOMMENDED
        }
    }
}

/**
 * Complete snapshot of all Second Life–style 3D graphics settings for
 * preset matching, user-saved custom presets (Firestorm / SL Viewer
 * parity), and live diagnostics — trunk values verbatim.
 */
data class PcGraphicsQualitySnapshot(
    val drawDistanceMeters: Float,
    val maxDrawnObjects: Int,
    val lodFactor: Float,
    val dynamicResolutionEnabled: Boolean,
    val shadowDetail: Int,
    val shadowResolutionScale: Float,
    val glowOn: Boolean,
    val dynamicSkyIbl: Boolean,
    val gpuSkinningEnabled: Boolean,
    val vramBudgetMb: Int,
    val maxAvatarComplexity: Int,
) {
    fun clamped(): PcGraphicsQualitySnapshot = copy(
        drawDistanceMeters = PcRenderOptimization.clampDrawDistance(drawDistanceMeters),
        maxDrawnObjects = PcRenderOptimization.clampMaxObjects(maxDrawnObjects),
        lodFactor = PcRenderOptimization.clampLodFactor(lodFactor),
        shadowDetail = shadowDetail.coerceIn(0, 2),
        shadowResolutionScale = shadowResolutionScale.coerceIn(0.5f, 1.5f),
        vramBudgetMb = vramBudgetMb.coerceIn(64, 1024),
        maxAvatarComplexity = maxAvatarComplexity.coerceIn(20_000, 350_000),
    )

    fun approxEquals(other: PcGraphicsQualitySnapshot): Boolean =
        abs(drawDistanceMeters - other.drawDistanceMeters) < 1f &&
            maxDrawnObjects == other.maxDrawnObjects &&
            abs(lodFactor - other.lodFactor) < 0.05f &&
            dynamicResolutionEnabled == other.dynamicResolutionEnabled &&
            shadowDetail == other.shadowDetail &&
            abs(shadowResolutionScale - other.shadowResolutionScale) < 0.05f &&
            glowOn == other.glowOn &&
            dynamicSkyIbl == other.dynamicSkyIbl &&
            gpuSkinningEnabled == other.gpuSkinningEnabled &&
            vramBudgetMb == other.vramBudgetMb &&
            maxAvatarComplexity == other.maxAvatarComplexity
}

/**
 * A user-saved named graphics preset (e.g., "Clubbing",
 * "Photography", "Sailing"), mirroring Second Life / Firestorm's
 * Save/Load Graphics Preset workflow.
 */
data class PcSavedGraphicsPreset(
    val name: String,
    val snapshot: PcGraphicsQualitySnapshot,
)

/**
 * Pure JSON codec for persisting user-saved graphics presets — trunk
 * `SavedGraphicsPresetCodec` behaviour verbatim, re-implemented on
 * kotlinx.serialization.json because the bridge build carries no
 * org.json (the trunk's `org.json.JSONArray`/`JSONObject`). The wire
 * shape is identical to the trunk's (field names `name, draw, objs,
 * lod, dynRes, shadows, shadowScale, glow, skyIbl, gpuSkin, vram,
 * arc`), so a presets file written by one shell decodes on the other.
 * Fail-open: null/blank/invalid JSON decodes to an empty list, never
 * throws; per-entry failures are skipped. Decode defaults (trunk):
 * draw 128, objs 1000, lod 1.25, dynRes true, shadows **1** (not the
 * 2 `Prefs` defaults to), shadowScale 1.0, glow true, skyIbl true,
 * gpuSkin true, vram 256, arc 120,000.
 */
object PcSavedGraphicsPresetCodec {
    const val MAX_SAVED_PRESETS = 12
    const val MAX_PRESET_NAME_LENGTH = 32

    fun sanitizeName(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(MAX_PRESET_NAME_LENGTH)

    fun encode(presets: List<PcSavedGraphicsPreset>): String {
        val arr = buildJsonArray {
            for (preset in presets.take(MAX_SAVED_PRESETS)) {
                val s = preset.snapshot.clamped()
                add(buildJsonObject {
                    put("name", sanitizeName(preset.name))
                    put("draw", s.drawDistanceMeters.toDouble())
                    put("objs", s.maxDrawnObjects)
                    put("lod", s.lodFactor.toDouble())
                    put("dynRes", s.dynamicResolutionEnabled)
                    put("shadows", s.shadowDetail)
                    put("shadowScale", s.shadowResolutionScale.toDouble())
                    put("glow", s.glowOn)
                    put("skyIbl", s.dynamicSkyIbl)
                    put("gpuSkin", s.gpuSkinningEnabled)
                    put("vram", s.vramBudgetMb)
                    put("arc", s.maxAvatarComplexity)
                })
            }
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<PcSavedGraphicsPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr: JsonArray = Json.parseToJsonElement(raw).jsonArray
            val out = ArrayList<PcSavedGraphicsPreset>(arr.size)
            for (el in arr) {
                val obj: JsonObject = el as? JsonObject ?: continue
                val name = sanitizeName(obj["name"]?.jsonPrimitive?.contentOrNull ?: "")
                if (name.isEmpty()) continue
                val snap = PcGraphicsQualitySnapshot(
                    drawDistanceMeters = obj["draw"]?.jsonPrimitive?.doubleOrNull?.toFloat()
                        ?: PcRenderOptimization.DEFAULT_DRAW_DISTANCE_METERS,
                    maxDrawnObjects = obj["objs"]?.jsonPrimitive?.intOrNull
                        ?: PcRenderOptimization.DEFAULT_DRAWN_OBJECTS,
                    lodFactor = obj["lod"]?.jsonPrimitive?.doubleOrNull?.toFloat()
                        ?: PcRenderOptimization.DEFAULT_LOD_FACTOR,
                    dynamicResolutionEnabled = obj["dynRes"]?.jsonPrimitive?.booleanOrNull ?: true,
                    shadowDetail = obj["shadows"]?.jsonPrimitive?.intOrNull ?: 1,
                    shadowResolutionScale = obj["shadowScale"]?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 1.0f,
                    glowOn = obj["glow"]?.jsonPrimitive?.booleanOrNull ?: true,
                    dynamicSkyIbl = obj["skyIbl"]?.jsonPrimitive?.booleanOrNull ?: true,
                    gpuSkinningEnabled = obj["gpuSkin"]?.jsonPrimitive?.booleanOrNull ?: true,
                    vramBudgetMb = obj["vram"]?.jsonPrimitive?.intOrNull ?: 256,
                    maxAvatarComplexity = obj["arc"]?.jsonPrimitive?.intOrNull ?: 120_000,
                ).clamped()
                out += PcSavedGraphicsPreset(name = name, snapshot = snap)
            }
            out.take(MAX_SAVED_PRESETS)
        }.getOrDefault(emptyList())
    }
}

/**
 * Pure, JVM-testable heuristics for Filament 3D rendering
 * optimization: shadow-caster filtering, SL-standard bounds clamping,
 * preset matching, and dynamic resolution scale — trunk
 * `WorldRenderOptimization` verbatim (blob `6806e6f1`), except
 * [shouldRenderFrameBatterySaverTestOnly], which is the trunk's
 * test-only dead `shouldRenderFrame` (see the file KDoc).
 */
object PcRenderOptimization {

    const val MIN_DRAW_DISTANCE_METERS = 32f
    const val MAX_DRAW_DISTANCE_METERS = 512f
    const val DEFAULT_DRAW_DISTANCE_METERS = 128f

    const val MIN_DRAWN_OBJECTS = 300
    const val MAX_DRAWN_OBJECTS = 2500
    const val DEFAULT_DRAWN_OBJECTS = 1000

    const val MIN_LOD_FACTOR = 0.5f
    const val MAX_LOD_FACTOR = 4.0f
    const val DEFAULT_LOD_FACTOR = 1.25f

    const val DEFAULT_DYNAMIC_RES_MIN_SCALE = 0.70f
    const val BATTERY_SAVER_TARGET_FPS = 30
    const val BATTERY_SAVER_FRAME_INTERVAL_NS = 1_000_000_000L / BATTERY_SAVER_TARGET_FPS
    const val BATTERY_SAVER_FRAME_TOLERANCE_NS = 2_000_000L
    const val BATTERY_SAVER_MIN_RES_SCALE = 0.50f
    const val BATTERY_SAVER_MAX_RES_SCALE = 0.72f
    const val SHADOW_MAX_CASTER_DISTANCE = 96f
    const val SHADOW_TINY_OBJECT_RADIUS = 0.28f
    const val SHADOW_TINY_OBJECT_MAX_DISTANCE = 28f
    const val SHADOW_MIN_OPAQUE_ALPHA = 0.35f
    const val STREAMING_SYNC_INTERVAL_NS = 120_000_000L
    const val IDLE_SYNC_INTERVAL_NS = 500_000_000L
    const val PRIORITY_AVATAR_RANGE_METERS = 32f

    /** Resolved Filament dynamic-resolution scaling profile for the active graphics + power mode. */
    data class PcRenderResolutionProfile(
        val enabled: Boolean,
        val minScale: Float,
        val maxScale: Float,
        val highQualityUpscaling: Boolean,
    )

    /**
     * The render-settings values the Settings tab owns, as one clamped
     * bundle — the bridge half of the trunk's `ViewerHost` per-pref
     * flows. Applied to the live renderer by
     * [View3DPanel.applyRenderSettings]; persisted by [AppConfig].
     * `vsyncModeKey` is stored raw and normalised through
     * [PcVSyncMode.byKey] on read (unknown keys fail to ADAPTIVE).
     */
    data class PcRenderSettings(
        val maxDrawnObjects: Int,
        val dynamicResolutionEnabled: Boolean,
        val batterySaverEnabled: Boolean,
        val vsyncModeKey: String,
        val predictiveTexturePreloading: Boolean,
        val hapticFeedbackEnabled: Boolean,
    ) {
        fun clamped(): PcRenderSettings = copy(
            maxDrawnObjects = clampMaxObjects(maxDrawnObjects),
            vsyncModeKey = PcVSyncMode.byKey(vsyncModeKey).key,
        )
    }

    fun clampDrawDistance(meters: Float): Float =
        meters.coerceIn(MIN_DRAW_DISTANCE_METERS, MAX_DRAW_DISTANCE_METERS)

    fun clampMaxObjects(count: Int): Int =
        count.coerceIn(MIN_DRAWN_OBJECTS, MAX_DRAWN_OBJECTS)

    fun clampLodFactor(factor: Float): Float =
        factor.coerceIn(MIN_LOD_FACTOR, MAX_LOD_FACTOR)

    /**
     * Decide whether an object should cast shadows into the sun/projector shadow maps.
     *
     * Skips shadow casting for:
     * - HUD prims (no lights in the HUD scene)
     * - Distant objects beyond the practical CSM shadow horizon
     * - Tiny props (`radius < 0.28m`) beyond 28m that contribute sub-texel shadow noise
     * - Fully transparent / glass prims where all textured faces have alpha < 0.35
     *
     * Bridge note (D116-9): the bridge's GL renderer has no shadow-map
     * pass and no `castShadows` call site — `shadowDetail` gates the
     * winner SELECTION only (cycle-25 pattern) — so this function has
     * no live consumer here yet. It is ported verbatim + SelfTest-pinned
     * so the WinUI 3 shell applies the same rule, and so a shadow pass
     * landing later uses this resolver instead of inventing one.
     */
    fun shouldCastShadows(
        obj: SimObject,
        hud: Boolean,
        distanceMeters: Float,
        boundingRadiusMeters: Float,
        drawDistanceMeters: Float,
    ): Boolean {
        if (hud) return false
        if (obj.isAvatar) return distanceMeters <= SHADOW_MAX_CASTER_DISTANCE
        val maxShadowDist = minOf(drawDistanceMeters * 0.65f, SHADOW_MAX_CASTER_DISTANCE)
        if (distanceMeters > maxShadowDist) return false
        if (boundingRadiusMeters < SHADOW_TINY_OBJECT_RADIUS && distanceMeters > SHADOW_TINY_OBJECT_MAX_DISTANCE) {
            return false
        }
        val te = obj.textures
        if (te != null && obj.pcode == PCode.PRIM) {
            val defaultAlpha = te.default.color.getOrElse(3) { 1f }
            val explicit = te.explicitFaces
            val hasShadowingFace = if (explicit.isEmpty()) {
                defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA
            } else {
                defaultAlpha >= SHADOW_MIN_OPAQUE_ALPHA || explicit.any { idx ->
                    te.face(idx).color.getOrElse(3) { 1f } >= SHADOW_MIN_OPAQUE_ALPHA
                }
            }
            if (!hasShadowingFace) return false
        }
        return true
    }

    /**
     * Resolve the minimum dynamic-resolution scale factor for Filament's `DynamicResolutionOptions`.
     * Lower draw/object budgets scale slightly more aggressively under GPU load.
     */
    fun dynamicResolutionMinScale(drawDistanceMeters: Float, maxDrawnObjects: Int): Float = when {
        drawDistanceMeters <= 104f || maxDrawnObjects <= 750 -> 0.60f
        drawDistanceMeters >= 220f && maxDrawnObjects >= 1600 -> 0.80f
        else -> DEFAULT_DYNAMIC_RES_MIN_SCALE
    }

    /**
     * Resolve the active 3D render resolution profile for Filament.
     *
     * When [batterySaverEnabled] is active, forces reduced 3D render resolution capped at
     * [BATTERY_SAVER_MAX_RES_SCALE] (72% linear / ~52% fragment fill-rate) with a floor of
     * [BATTERY_SAVER_MIN_RES_SCALE] (50%) and lightweight upscaling to minimize mobile GPU power draw.
     * Battery saver overrides everything: this profile applies even when
     * dynamic resolution is OFF and in every V-Sync mode (trap T116-5).
     */
    fun resolveRenderResolutionProfile(
        dynamicResolutionEnabled: Boolean,
        drawDistanceMeters: Float,
        maxDrawnObjects: Int,
        batterySaverEnabled: Boolean,
    ): PcRenderResolutionProfile = if (batterySaverEnabled) {
        PcRenderResolutionProfile(
            enabled = true,
            minScale = BATTERY_SAVER_MIN_RES_SCALE,
            maxScale = BATTERY_SAVER_MAX_RES_SCALE,
            highQualityUpscaling = false,
        )
    } else {
        PcRenderResolutionProfile(
            enabled = dynamicResolutionEnabled,
            minScale = dynamicResolutionMinScale(drawDistanceMeters, maxDrawnObjects),
            maxScale = 1.0f,
            highQualityUpscaling = true,
        )
    }

    /**
     * TEST-ONLY DEAD CODE — the trunk's `WorldRenderOptimization.
     * shouldRenderFrame` (Choreographer frame gate), ported verbatim so
     * the trunk's V7 test vectors pin the same arithmetic, and for no
     * other purpose. It is called NOWHERE in production code on the
     * trunk (only in its own test); the live 30 FPS cap is enforced
     * solely by the V-Sync decision via
     * [PcAdaptiveVSyncController.shouldRenderFrame] in
     * [SceneRenderer.frame]. Do NOT wire this function into the frame
     * loop: porting both gates as if both run is trap T116-6.
     */
    fun shouldRenderFrameBatterySaverTestOnly(
        frameTimeNanos: Long,
        lastRenderedFrameNanos: Long,
        batterySaverEnabled: Boolean,
        capturingCubemap: Boolean = false,
    ): Boolean {
        if (!batterySaverEnabled || capturingCubemap || lastRenderedFrameNanos == 0L) return true
        val elapsedNs = frameTimeNanos - lastRenderedFrameNanos
        if (elapsedNs < 0L) return true
        return elapsedNs >= (BATTERY_SAVER_FRAME_INTERVAL_NS - BATTERY_SAVER_FRAME_TOLERANCE_NS)
    }

    /**
     * Detect which SL [PcGraphicsPreset] matches the current settings, or `null` if customized.
     * NOTE (trap T116-3): this does NOT compare shadowResolutionScale,
     * vramBudgetMb, or maxAvatarComplexity — a snapshot differing only
     * in those still matches.
     */
    fun matchingPreset(snapshot: PcGraphicsQualitySnapshot): PcGraphicsPreset? =
        PcGraphicsPreset.entries.firstOrNull { preset ->
            abs(preset.drawDistanceMeters - snapshot.drawDistanceMeters) < 1f &&
                preset.maxDrawnObjects == snapshot.maxDrawnObjects &&
                abs(preset.lodFactor - snapshot.lodFactor) < 0.05f &&
                preset.dynamicResolutionEnabled == snapshot.dynamicResolutionEnabled &&
                preset.shadowDetail == snapshot.shadowDetail &&
                preset.glowOn == snapshot.glowOn &&
                preset.dynamicSkyIbl == snapshot.dynamicSkyIbl &&
                preset.gpuSkinningEnabled == snapshot.gpuSkinningEnabled
        }

    /**
     * Bridge preset matching (D116-8): the trunk's [matchingPreset]
     * minus the `gpuSkinningEnabled` and `dynamicSkyIbl` comparisons.
     * The bridge has no GPU-skinned shader path at all (no `skinn`
     * anywhere in the bridge — rigged meshes render on the CPU path),
     * so [AppConfig.toRenderSnapshot] honestly reports
     * `gpuSkinningEnabled = false`; and the bridge's dynamic sky
     * (cycle-31 SH splice) is always on, so the snapshot honestly
     * reports `dynamicSkyIbl = true` — which the trunk matcher would
     * compare against LOW's `false`. Either fixed field would make the
     * trunk matcher return null for every preset forever, so the bridge
     * UI matches on the fields the user controls. No two presets share
     * all of draw/objects/LOD/dynRes/shadow/glow, so dropping the two
     * fixed fields cannot collide two presets. The trunk matcher stays
     * trunk-verbatim for the V2 test vectors. When a GPU-skinned path
     * and a sky-IBL toggle land, delete this function and use
     * [matchingPreset].
     */
    fun matchingPresetForBridge(snapshot: PcGraphicsQualitySnapshot): PcGraphicsPreset? =
        PcGraphicsPreset.entries.firstOrNull { preset ->
            abs(preset.drawDistanceMeters - snapshot.drawDistanceMeters) < 1f &&
                preset.maxDrawnObjects == snapshot.maxDrawnObjects &&
                abs(preset.lodFactor - snapshot.lodFactor) < 0.05f &&
                preset.dynamicResolutionEnabled == snapshot.dynamicResolutionEnabled &&
                preset.shadowDetail == snapshot.shadowDetail &&
                preset.glowOn == snapshot.glowOn
        }

    /**
     * Estimate the nearest SL quality slider step (0..6) for display when settings are customized.
     */
    fun nearestPresetLevel(snapshot: PcGraphicsQualitySnapshot): Int {
        matchingPreset(snapshot)?.let { return it.level }
        var best = PcGraphicsPreset.MID
        var bestScore = Float.MAX_VALUE
        for (p in PcGraphicsPreset.entries) {
            val score =
                abs(p.drawDistanceMeters - snapshot.drawDistanceMeters) / 64f +
                    abs(p.maxDrawnObjects - snapshot.maxDrawnObjects) / 400f +
                    abs(p.lodFactor - snapshot.lodFactor) * 1.2f +
                    abs(p.shadowDetail - snapshot.shadowDetail) * 1.6f +
                    (if (p.dynamicSkyIbl == snapshot.dynamicSkyIbl) 0f else 1.2f) +
                    (if (p.glowOn == snapshot.glowOn) 0f else 0.8f) +
                    (if (p.dynamicResolutionEnabled == snapshot.dynamicResolutionEnabled) 0f else 0.6f)
            if (score < bestScore) {
                bestScore = score
                best = p
            }
        }
        return best.level
    }

    /**
     * Streaming priority tier for 3D scene candidate ordering:
     * - `0`: Own avatar and own body attachments (always stream/build first)
     * - `1`: Nearby other avatars and their body attachments (within [PRIORITY_AVATAR_RANGE_METERS])
     * - `2`: World prims/meshes and distant avatars
     *
     * Bridge note (D116-9): ported verbatim + SelfTest-pinned; the
     * bridge's object pass does not tier candidates yet (its one
     * sort is by distance + the draw cap), so the WinUI 3 shell is
     * the consumer until the bridge's pass is reworked.
     */
    fun avatarStreamingPriorityTier(
        isAvatar: Boolean,
        isSelfAvatar: Boolean,
        isBodyAttachment: Boolean,
        isSelfAttachment: Boolean,
        distSq: Float,
    ): Int {
        if (isSelfAvatar || isSelfAttachment) return 0
        if ((isAvatar || isBodyAttachment) && distSq <= PRIORITY_AVATAR_RANGE_METERS * PRIORITY_AVATAR_RANGE_METERS) {
            return 1
        }
        return 2
    }

    /** Scene-sync polling interval: faster while meshes or textures are still streaming in. */
    fun syncIntervalNanos(hasPendingStreams: Boolean): Long =
        if (hasPendingStreams) STREAMING_SYNC_INTERVAL_NS else IDLE_SYNC_INTERVAL_NS

    /**
     * Whether a single rigged mesh face requires CPU skinning because `prim_lit_skinned.mat`
     * is opaque-only and cannot represent fullbright, alpha-blended/cutout, or `IMG_INVISIBLE` faces.
     *
     * Bridge note (D116-9): ported verbatim + SelfTest-pinned; the
     * bridge has no GPU-skinned path, so every rigged face already
     * runs on the CPU path — this function has no live consumer here
     * yet. The WinUI 3 shell is the consumer.
     */
    fun faceRequiresCpuSkinning(
        fullbright: Boolean,
        alpha: Float,
        isInvisible: Boolean,
        isBom: Boolean,
        textureHasAlpha: Boolean,
        textureFullyTransparent: Boolean,
    ): Boolean =
        fullbright ||
            alpha < 0.99f ||
            isInvisible ||
            (textureHasAlpha && (!isBom || !textureFullyTransparent))

    /** Whether a rigged mesh is safe to draw with the opaque GPU-skinned shader. */
    fun canUseOpaqueGpuSkinning(
        gpuSkinningEnabled: Boolean,
        materialReady: Boolean,
        cpuSkinRequired: Boolean,
        boneCount: Int,
        allFacesRigged: Boolean,
        anyFaceRequiresCpu: Boolean,
    ): Boolean =
        gpuSkinningEnabled &&
            materialReady &&
            !cpuSkinRequired &&
            boneCount in 1..255 &&
            allFacesRigged &&
            !anyFaceRequiresCpu
}

// ---- Adaptive quality (modernization pass 2, DeltaFPS pattern) ---------------
//
// The official viewer's DeltaFPS work and Cool VL's low-VRAM engineering
// share one idea: when the frame rate stays low, quality steps DOWN on
// its own; when headroom returns, it steps back UP — but never above
// the level the user chose. This controller is that decision, pure:
// it consumes FPS samples (View3DPanel already computes them) and the
// user's ceiling preset level, and emits a target level only when the
// evidence is sustained (hysteresis + cooldown, so a single busy frame
// or a teleport spike never flaps the settings).
//
// Texture/VRAM discipline is the preset ladder itself: every step down
// lowers draw distance, object budget and LOD together (the cycle-116
// snapshots), which is what bounds texture working set in the bridge's
// GL renderer. There is no separate VRAM counter in the bridge — none
// is invented here.

/** A decision from [PcAdaptiveQualityController.evaluate]. */
data class PcAdaptiveQualityDecision(
    /** The preset level to apply, or null = keep the current level. */
    val targetLevel: Int?,
    /** Why, for the status line / log ("low fps", "headroom", "cooldown"). */
    val reason: String,
)

class PcAdaptiveQualityController(
    /** The user's chosen preset level: adaptive quality never exceeds it. */
    var ceilingLevel: Int,
    /** The level currently applied. Starts at the ceiling. */
    var currentLevel: Int = ceilingLevel,
) {
    private var lowSamples = 0
    private var highSamples = 0
    private var samplesSinceChange = COOLDOWN_SAMPLES

    /**
     * Feed one FPS sample (~2/sec from View3DPanel). Returns a decision;
     * [PcAdaptiveQualityDecision.targetLevel] is non-null only on the
     * sample that should change the applied level.
     */
    fun evaluate(fps: Int): PcAdaptiveQualityDecision {
        if (fps <= 0) return PcAdaptiveQualityDecision(null, "no sample")
        samplesSinceChange++
        when {
            fps < LOW_FPS -> { lowSamples++; highSamples = 0 }
            fps > HIGH_FPS -> { highSamples++; lowSamples = 0 }
            else -> { lowSamples = 0; highSamples = 0 }
        }
        if (samplesSinceChange < COOLDOWN_SAMPLES) {
            return PcAdaptiveQualityDecision(null, "cooldown")
        }
        if (lowSamples >= LOW_SAMPLES_TO_DROP && currentLevel > MIN_LEVEL) {
            currentLevel--
            lowSamples = 0
            samplesSinceChange = 0
            return PcAdaptiveQualityDecision(currentLevel, "sustained low fps (${fps})")
        }
        if (highSamples >= HIGH_SAMPLES_TO_RESTORE && currentLevel < ceilingLevel) {
            currentLevel++
            highSamples = 0
            samplesSinceChange = 0
            return PcAdaptiveQualityDecision(currentLevel, "sustained headroom (${fps})")
        }
        return PcAdaptiveQualityDecision(null, "holding")
    }

    /** The user picked a new preset by hand: it becomes the ceiling and the applied level. */
    fun onUserPreset(level: Int) {
        ceilingLevel = level
        currentLevel = level
        lowSamples = 0
        highSamples = 0
        samplesSinceChange = COOLDOWN_SAMPLES
    }

    companion object {
        const val LOW_FPS = 24
        const val HIGH_FPS = 55
        const val LOW_SAMPLES_TO_DROP = 6
        const val HIGH_SAMPLES_TO_RESTORE = 20
        const val COOLDOWN_SAMPLES = 10
        const val MIN_LEVEL = 0
    }
}
