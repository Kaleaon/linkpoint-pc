package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import kotlin.math.max
import kotlin.math.min

/**
 * Punctual (local) lights, E-3 (design §6; all-effects audit).
 *
 * This is the Windows shell-side mirror of the Android trunk's
 * `LightParams.kt` (Linkpoint-Android remote main e6774594, session 228):
 * the same decode, the same clamping, the same nearby-selection rule.
 * Pinned official viewer cf58687 (`llprimitive.h` / `llprimitive.cpp` /
 * `pipeline.cpp`, 1-indexed raw lines — read directly, not from the
 * browser capture, whose pack/unpack order and size claims were wrong).
 *
 * A light is an ExtraParams entry in ObjectUpdate, not a separate field:
 * `PARAMS_LIGHT = 0x20` (16 bytes) and `PARAMS_LIGHT_IMAGE = 0x40`
 * (28 bytes) — `llprimitive.h:194,198`; `isValid` requires exactly those
 * sizes (`llprimitive.cpp:3180-3223`).
 *
 * Wire layout of PARAMS_LIGHT (`LLLightParams::pack`,
 * `llprimitive.cpp:3248-3263`): colour as 4×U8 (LLColor4U — linear colour,
 * alpha = intensity; there is NO separate intensity field), then radius,
 * CUTOFF, falloff as little-endian F32 — note the order is radius, cutoff,
 * falloff, not radius, falloff, cutoff. `unpack` (`:3267-3300`) reads the
 * same order and routes every scalar through its setter, so wire values
 * ARE clamped to the MIN/MAX bounds on receipt (radius 0/20, falloff 0/2,
 * cutoff 0/180); this parser mirrors that clamping.
 *
 * Two default layers, do not conflate: the `LLLightParams` constructor
 * defaults (white, intensity 1, radius 10, falloff 0.75, cutoff 0 —
 * `llprimitive.cpp:3230-3245`) and the `LIGHT_DEFAULT_*` constants
 * (radius 5, falloff 1, cutoff 0 — `llprimitive.cpp:138-154`), which are
 * the Build-floater initial values.
 *
 * PARAMS_LIGHT_IMAGE (`LLLightImageParams::pack/unpack`,
 * `llprimitive.cpp:4119-4144`): projection-texture UUID (most-significant
 * byte first) followed by (fov, focus, ambiance) as little-endian F32.
 * Constructor default mParams = (π/2, 0, 0) (`:4108-4116`). A light is a
 * spot iff it has a projection texture (`isLightSpotlight` =
 * `mLightTexture.notNull()`).
 *
 * SHELL-SIDE STAND-IN (read this before wiring a live feed): the base
 * core's `SimObject` carries only `hasLight: Boolean` — its
 * `ObjectDecoder.parseExtra` drops the 0x20/0x40 payloads (only the
 * presence, which is what the render-cost path needs). There is no live
 * feed of light parameters into this shell today, and no base-seed change
 * is in scope for this chunk (base-seed ops are blocked pending Joe's
 * plain-words go; U-60 is landing there). So the shell keeps its own
 * [PunctualLightStore] keyed by local id — the session's `SimObject`
 * equivalent for lights — and [SceneRenderer] selects from it each frame.
 * The store is empty until the base lands the 0x20/0x40 payloads on
 * `SimObject` (the Android parity: `SimObject.light` / `lightImage`) and
 * the shell feeds them in through [SceneRenderer.ingestLight]; the
 * renderer counts light-carrying objects in its status line so the gap is
 * visible instead of silent. Nothing here fakes a light: with an empty
 * store the shader's punctual loop uploads zero lights.
 *
 * Traps NOT copied (from the Android landing record): the 6-cap is
 * non-deferred-only; radius ≤ 0 does NOT exclude a light; `mCutoff` has
 * no renderer caller (the forward path hard-codes SpotCutoff 90) — it is
 * decoded and stored, never fed to a shader (pinned by a selftest check).
 *
 * SPEC CONFORMANCE (session 152, `hidden_files/e3-windows-parity-spec.md`
 * §5–§6, read after the first green build): the bridge change follows
 * the spec's forward rules — §5.2 accumulation (diff × legacy
 * attenuation at lightDist/size, size = radius × 1.0, NO ×3.0/×3.25),
 * §5.3 spot cone (SpotDirection (0,0,−1) rotated by the prim
 * quaternion, SpotCutoff 90 hard-coded, SpotExponent 2, untextured in
 * M2), §5.5 (water + terrain take the same array via `setLitLighting`
 * / the terrain program), §6 selection (eye, farClip 1200, deferred
 * false, localLightCount 256, isMoving/isSelected false in M2).
 * Two recorded deviations: (a) uniform packing differs from §5.1's
 * `uLightParams[6]` vec4 (radius, cutoff, falloff, spotFlag) — this
 * shell uploads size + falloff + spot flag + spot direction as separate
 * arrays and does NOT upload cutoff at all (K5: it has no renderer
 * caller; uploading it unread would invite exactly the misuse K5
 * forbids); (b) landing order inverts spec §11.1 (E-1 patch first) —
 * this cycle's brief orders E-3 without folding E-1 in, and the
 * punctual loop adds onto the `light` variable whatever the sun
 * derivation is, so when the E-1 patch lands no punctual change is
 * needed; the S4 composition check stays open until then.
 *
 * NOT in this chunk (later chunks): spot projection texture binding,
 * spot shadow maps, fullscreen multi-light batching. Filament light
 * entities ARE in this repo now — the resolver + sync model live in
 * `FilamentLights.kt` (mirror cycle 19); the WinUI 3 Filament shell
 * supplies the backend, and the deferred passes below stay
 * specified, not implemented. Fade hysteresis (`LIGHT_FADE_TIME`,
 * mirror cycle 12) IS in this file now — [NearbyLightFader], a
 * line-for-line Kotlin mirror of the iOS `LightFade.swift`
 * (`NearbyLightFader`), wired into the per-frame path by
 * [SceneRenderer].
 */
const val PARAMS_LIGHT = 0x20
const val PARAMS_LIGHT_IMAGE = 0x40

const val LIGHT_MIN_RADIUS = 0f
const val LIGHT_DEFAULT_RADIUS = 5f
const val LIGHT_MAX_RADIUS = 20f
const val LIGHT_MIN_FALLOFF = 0f
const val LIGHT_DEFAULT_FALLOFF = 1f
const val LIGHT_MAX_FALLOFF = 2f
const val LIGHT_MIN_CUTOFF = 0f
const val LIGHT_DEFAULT_CUTOFF = 0f
const val LIGHT_MAX_CUTOFF = 180f

/** Closest-lights cap, non-deferred mode only (`pipeline.cpp:10356`). */
const val MAX_LOCAL_LIGHTS = 6
/** Candidate gate (`pipeline.cpp:10345`, `RenderLocalLightCount` default). */
const val LOCAL_LIGHT_COUNT_DEFAULT = 256
/** Falloff multiplier passed to the shaders in deferred mode (pipeline.cpp const). */
const val DEFERRED_LIGHT_FALLOFF = 0.5f
/** Deferred light-size scale: size = radius × 1.5 (forward path: × 1.0). */
const val DEFERRED_LIGHT_SIZE_SCALE = 1.5f
/** Intensity below which `calc_light_dist` excludes the light (`pipeline.cpp:10286`). */
const val LIGHT_MIN_INTENSITY = 0.001f
/**
 * PBR punctual intensity factor in `pbrCalcPointLightOrSpotLight`
 * (`class1/deferred/deferredUtil.glsl:1016`): intensity = spot_atten ×
 * dist_atten × lightColour × 3.0. Deferred-pass constant only — the
 * forward-GL bridge pass does NOT apply it (its shader is not PBR; it
 * uses the legacy attenuation below with colour × intensity).
 */
const val PBR_PUNCTUAL_INTENSITY = 3.0f
/**
 * PBR punctual intensity factor in the per-light deferred programs
 * (`class3/deferred/pointLightF.glsl:197`): intensity = dist_atten ×
 * colour × 3.25. The `spotLightF` / `multiPointLightF` ×3.25 lines are
 * capture-reported, not raw-read — treat them as the same factor, not
 * as independently pinned lines.
 */
const val DEFERRED_POINT_LIGHT_INTENSITY = 3.25f
/** Fullscreen multi-light batch size (`LL_DEFERRED_MULTI_LIGHT_COUNT`). */
const val DEFERRED_MULTI_LIGHT_COUNT = 16
/**
 * Fade time for punctual lights, seconds (`lllightconstants.h:32`):
 * a light takes this long to fade fully in or out. Pinned from the
 * official viewer via the iOS fade landing (`LightFade.swift`,
 * `472f8baf`); the Windows parity spec §7 / O11 carries the same pin —
 * do NOT re-derive it. `fade` is a TIME in seconds, not 0...1: >= 0
 * fading IN (visibility 0 -> 1 as fade goes 0 -> 0.2), < 0 fading OUT
 * (visibility 1 -> 0 as fade goes -0 -> -0.2). New lights enter at
 * fade 0: invisible on their first frame, fully visible 0.2 s later.
 */
const val LIGHT_FADE_TIME = 0.2f

private fun readF32Le(data: ByteArray, p: Int): Float {
    val bits = (data[p].toLong() and 0xFF) or
        ((data[p + 1].toLong() and 0xFF) shl 8) or
        ((data[p + 2].toLong() and 0xFF) shl 16) or
        ((data[p + 3].toLong() and 0xFF) shl 24)
    return java.lang.Float.intBitsToFloat(bits.toInt())
}

private fun writeF32Le(out: ByteArray, p: Int, v: Float) {
    val bits = java.lang.Float.floatToRawIntBits(v)
    out[p] = (bits and 0xFF).toByte()
    out[p + 1] = ((bits ushr 8) and 0xFF).toByte()
    out[p + 2] = ((bits ushr 16) and 0xFF).toByte()
    out[p + 3] = ((bits ushr 24) and 0xFF).toByte()
}

private fun readUuid(data: ByteArray, p: Int): Uuid {
    var msb = 0L
    var lsb = 0L
    for (i in 0 until 8) msb = (msb shl 8) or (data[p + i].toLong() and 0xFF)
    for (i in 8 until 16) lsb = (lsb shl 8) or (data[p + i].toLong() and 0xFF)
    return Uuid(msb, lsb)
}

private fun writeUuid(out: ByteArray, p: Int, id: Uuid) {
    var msb = id.mostSignificantBits
    var lsb = id.leastSignificantBits
    for (i in 7 downTo 0) { out[p + i] = (msb and 0xFF).toByte(); msb = msb ushr 8 }
    for (i in 15 downTo 8) { out[p + i] = (lsb and 0xFF).toByte(); lsb = lsb ushr 8 }
}

data class LightParams(
    /** Linear colour, 0..1 (wire: U8 channel / 255). */
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Colour alpha = intensity (viewer: no separate intensity field). */
    val intensity: Float,
    val radius: Float,
    val falloff: Float,
    val cutoff: Float,
) {
    companion object {
        /** `LLLightParams` constructor defaults (white, 1, 10, 0.75, 0). */
        val DEFAULT = LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f)

        /**
         * Parse a PARAMS_LIGHT (0x20) payload: 4×U8 colour, then radius,
         * cutoff, falloff as little-endian F32. Null when fewer than 16
         * bytes (the viewer's `isValid` requires size 16; a malformed
         * block is dropped, never fatal to the object update). Scalars are
         * clamped to the viewer's MIN/MAX bounds, as `unpack` does through
         * the setters.
         */
        fun parse(data: ByteArray): LightParams? {
            if (data.size < 16) return null
            return LightParams(
                colorR = (data[0].toInt() and 0xFF) / 255f,
                colorG = (data[1].toInt() and 0xFF) / 255f,
                colorB = (data[2].toInt() and 0xFF) / 255f,
                intensity = (data[3].toInt() and 0xFF) / 255f,
                radius = readF32Le(data, 4).coerceIn(LIGHT_MIN_RADIUS, LIGHT_MAX_RADIUS),
                cutoff = readF32Le(data, 8).coerceIn(LIGHT_MIN_CUTOFF, LIGHT_MAX_CUTOFF),
                falloff = readF32Le(data, 12).coerceIn(LIGHT_MIN_FALLOFF, LIGHT_MAX_FALLOFF),
            )
        }
    }

    /** Encode the 16-byte PARAMS_LIGHT payload (inverse of [parse]). */
    fun encode(): ByteArray {
        val out = ByteArray(16)
        out[0] = ((colorR.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[1] = ((colorG.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[2] = ((colorB.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        out[3] = ((intensity.coerceIn(0f, 1f) * 255f) + 0.5f).toInt().coerceIn(0, 255).toByte()
        writeF32Le(out, 4, radius)
        writeF32Le(out, 8, cutoff)
        writeF32Le(out, 12, falloff)
        return out
    }
}

data class LightImageParams(
    val texture: Uuid,
    /** Projection field of view (radians; constructor default π/2). */
    val fov: Float,
    val focus: Float,
    val ambiance: Float,
) {
    /** A light is a spot iff it has a projection texture (non-null UUID). */
    val isSpotlight: Boolean get() = texture.mostSignificantBits != 0L || texture.leastSignificantBits != 0L

    companion object {
        val DEFAULT = LightImageParams(Uuid.ZERO, Math.PI.toFloat() / 2f, 0f, 0f)

        /**
         * Parse a PARAMS_LIGHT_IMAGE (0x40) payload: texture UUID, then
         * fov, focus, ambiance as little-endian F32. Null when fewer than
         * 28 bytes (the viewer's `isValid` requires size 28).
         */
        fun parse(data: ByteArray): LightImageParams? {
            if (data.size < 28) return null
            return LightImageParams(
                texture = readUuid(data, 0),
                fov = readF32Le(data, 16),
                focus = readF32Le(data, 20),
                ambiance = readF32Le(data, 24),
            )
        }
    }

    /** Encode the 28-byte PARAMS_LIGHT_IMAGE payload (inverse of [parse]). */
    fun encode(): ByteArray {
        val out = ByteArray(28)
        writeUuid(out, 0, texture)
        writeF32Le(out, 16, fov)
        writeF32Le(out, 20, focus)
        writeF32Le(out, 24, ambiance)
        return out
    }
}

/**
 * `calcLegacyDistanceAttenuation` (`class1/deferred/deferredUtil.glsl:173`,
 * 1-indexed raw): dist_atten = 1 − clamp((distance+falloff)/(1+falloff), 0, 1),
 * squared, ×2.0. [distance] is the NORMALISED distance (lightDist / size).
 */
fun legacyDistanceAttenuation(distance: Float, falloff: Float): Float {
    val t = 1f - ((distance + falloff) / (1f + falloff)).coerceIn(0f, 1f)
    return t * t * 2f
}

/** Deferred light size = radius × 1.5; forward path size = radius. */
fun lightSize(radius: Float, deferred: Boolean): Float =
    radius * if (deferred) DEFERRED_LIGHT_SIZE_SCALE else 1f

/**
 * The forward-GL bridge pass's per-light attenuation, in the same terms as
 * the fragment shader: 0 outside the light's volume (lightDist ≥ size —
 * the `pointLightF` discard), otherwise the legacy attenuation at the
 * normalised distance. The shader mirrors this function line for line;
 * the selftest pins both.
 */
fun punctualLightFactor(lightDist: Float, size: Float, falloff: Float): Float {
    if (size <= 0f || lightDist >= size) return 0f
    return legacyDistanceAttenuation(lightDist / size, falloff)
}

/** One light the scene knows about, as [selectNearbyLights] sees it. */
data class LightCandidate(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    /** Drawable ACTIVE in the viewer: the light is moving. */
    val isMoving: Boolean = false,
    /** The light's object is selected in the build floater. */
    val isSelected: Boolean = false,
    /** Projection block, when the object carries one (a spot iff present and non-null). */
    val image: LightImageParams? = null,
    /** The object's rotation — the spot direction is (0,0,−1) rotated by this. */
    val rotation: Quat = Quat.IDENTITY,
    /**
     * The prim's scale — the projector uses the object's own scale (the
     * viewer's `setupSpotLight` reading); the base E-3 port passes it at
     * ingest, unit scale until then.
     */
    val scale: Vec3 = Vec3(1f, 1f, 1f),
)

data class NearbyLight(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    /** Viewer distance: 0 when the camera is inside the volume or the light is selected. */
    val distance: Float,
    val image: LightImageParams? = null,
    val rotation: Quat = Quat.IDENTITY,
    /**
     * The prim's scale — the projector uses the object's own scale (the
     * viewer's `setupSpotLight` reading); the base E-3 port passes it at
     * ingest, unit scale until then.
     */
    val scale: Vec3 = Vec3(1f, 1f, 1f),
) {
    /** True when the light has a projection texture (design §6, E-3). */
    val isSpotlight get() = image?.isSpotlight == true

    /**
     * Spot direction (spec §5.3): (0,0,−1) rotated by the prim quaternion.
     * Only meaningful when [isSpotlight]; points ignore it.
     */
    val spotDirection: Vec3 get() = rotation.rotate(Vec3(0f, 0f, -1f))
}

/**
 * The spot-cone factor (spec §5.3, the `pbrCalc` shape without the PBR
 * factor): `spot = max(dot(−ld, lv), is_pointlight)`, `spot_atten =
 * spot²`. [lightToFrag] is the fragment minus the light position (the
 * light→fragment direction); SpotCutoff 90 is implicit — a fragment
 * behind the spot (dot < 0) gets 0. The shader mirrors this function
 * line for line; the selftest pins both.
 */
fun spotAttenuation(lightToFrag: Vec3, spotDir: Vec3, isSpot: Boolean): Float {
    if (!isSpot) return 1f
    val d = lightToFrag.length()
    if (d <= 0f) return 1f
    val s = max((lightToFrag * (1f / d)).dot(spotDir), 0f)
    return s * s
}

/**
 * `calc_light_dist` (`pipeline.cpp:10280`, 1-indexed raw): intensity below
 * 0.001 → [maxDist] (excluded); selected → 0 (highest priority); otherwise
 * `max(|renderPos − cam| − radius, 0)`, with a moving light getting a
 * further `radius*0.25` shaved off that surface distance. The shell has no
 * render position (interpolated between updates), so the last decoded
 * object position stands in for it.
 */
fun lightDistance(
    params: LightParams,
    position: Vec3,
    cameraPos: Vec3,
    isMoving: Boolean,
    isSelected: Boolean,
    maxDist: Float,
): Float {
    if (params.intensity < LIGHT_MIN_INTENSITY) return maxDist
    if (isSelected) return 0f
    var dist = max((position - cameraPos).length() - params.radius, 0f)
    if (isMoving) dist = max(dist - params.radius * 0.25f, 0f)
    return dist
}

/**
 * `calcNearbyLights` (`pipeline.cpp:10327`, 1-indexed raw), pure candidate
 * selection without the viewer's frame state: `RenderLocalLightCount`
 * below 1 → no lights; maxDist = `RenderFarClip` when deferred, else
 * `min(RenderFarClip, LIGHT_MAX_RADIUS*4)`; candidates are the lights
 * with distance < maxDist, closest first. The 6-cap (`MAX_LOCAL_LIGHTS`)
 * applies ONLY in non-deferred mode — in deferred mode the viewer inserts
 * every in-range light into `mNearbyLights` and additionally batches the rest
 * of `mLightSet` through the fullscreen multi-light passes. NOT modelled
 * here (needs frame state): the `LIGHT_FADE_TIME` fade in/out, the
 * already-nearby preference, attachment/HUD/complex-avatar exclusions —
 * that state lives in [NearbyLightFader], which wraps this resolver.
 *
 * Design-doc discrepancy, recorded not resolved: NEW-VERSION-DESIGN.md §6
 * line 464 says non-deferred max_dist = 64.0, while the raw-read rule in
 * the same section (line 469) and the landed Android resolver both use
 * `min(RenderFarClip, LIGHT_MAX_RADIUS*4)` = 80. This mirror follows the
 * raw-read rule and the Android code.
 */
fun selectNearbyLights(
    candidates: List<LightCandidate>,
    cameraPos: Vec3,
    farClip: Float,
    deferred: Boolean,
    localLightCount: Int = LOCAL_LIGHT_COUNT_DEFAULT,
): List<NearbyLight> {
    if (localLightCount < 1) return emptyList()
    val maxDist = if (deferred) farClip else min(farClip, LIGHT_MAX_RADIUS * 4f)
    val scored = candidates.mapNotNull { c ->
        val d = lightDistance(c.params, c.position, cameraPos, c.isMoving, c.isSelected, maxDist)
        if (d < maxDist) NearbyLight(c.localId, c.position, c.params, d, c.image, c.rotation, c.scale) else null
    }.sortedBy { it.distance }
    return if (deferred) scored else scored.take(MAX_LOCAL_LIGHTS)
}

/** One forward-GL uniform set for a nearby light, as [SceneRenderer] uploads it. */
data class ForwardLight(
    val position: Vec3,
    /** Colour premultiplied by intensity (the forward pass carries no ×3.0 — that factor is deferred-PBR only). */
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    /** Forward size = radius (deferred would be radius × 1.5). */
    val size: Float,
    val falloff: Float,
    /** True when the light is a spot (has a projection texture). */
    val isSpot: Boolean,
    /** Spot direction: (0,0,−1) rotated by the prim quaternion (spec §5.3). Ignored for points. */
    val spotDir: Vec3,
)

/**
 * The bridge renderer's forward pass takes at most [MAX_LOCAL_LIGHTS]
 * nearby lights — the same non-deferred cap the viewer applies to its
 * fixed-function lights 2–7 (`setupHWLights`: local lights fill GL lights
 * 2–7, break at >= 8). Colour is premultiplied by intensity; `cutoff` is
 * deliberately NOT carried — it has no renderer caller.
 */
fun forwardLights(nearby: List<NearbyLight>): List<ForwardLight> =
    nearby.take(MAX_LOCAL_LIGHTS).map { n ->
        ForwardLight(
            n.position,
            n.params.colorR * n.params.intensity,
            n.params.colorG * n.params.intensity,
            n.params.colorB * n.params.intensity,
            lightSize(n.params.radius, deferred = false),
            n.params.falloff,
            n.isSpotlight,
            n.spotDirection,
        )
    }

/**
 * One light the renderer shows this frame, with the viewer's per-frame
 * visibility applied (design §6, E-3; `setupHWLights` fade application,
 * `pipeline.cpp:5876-5892`). Mirror of the iOS `FadedNearbyLight`
 * (`LightFade.swift`).
 */
data class FadedNearbyLight(
    val localId: Long,
    val position: Vec3,
    val params: LightParams,
    val image: LightImageParams? = null,
    /** Viewer distance: 0 when the camera is inside the volume or the light is selected. */
    val distance: Float,
    /** 0...1: the `setupHWLights` visibility multiplier for this frame. */
    val visibility: Float,
    val rotation: Quat = Quat.IDENTITY,
    /**
     * The prim's scale — the projector uses the object's own scale (the
     * viewer's `setupSpotLight` reading); the base E-3 port passes it at
     * ingest, unit scale until then.
     */
    val scale: Vec3 = Vec3(1f, 1f, 1f),
) {
    /** Colour already multiplied by visibility — what the renderer uploads. */
    val fadedColorR: Float get() = params.colorR * visibility
    val fadedColorG: Float get() = params.colorG * visibility
    val fadedColorB: Float get() = params.colorB * visibility
    /** Intensity already multiplied by visibility. */
    val fadedIntensity: Float get() = params.intensity * visibility
    /** True when the light has a projection texture (a spot). */
    val isSpotlight get() = image?.isSpotlight == true
    /** Spot direction (spec §5.3): (0,0,−1) rotated by the prim quaternion. */
    val spotDirection: Vec3 get() = rotation.rotate(Vec3(0f, 0f, -1f))
}

/**
 * Stateful fade hysteresis for the nearby-light set (design §6, E-3):
 * the viewer's `calcNearbyLights` UPDATE/FIND/INSERT phases plus the
 * `setupHWLights` per-frame fade tick, over the pure [selectNearbyLights]
 * distance rule. A line-for-line Kotlin mirror of the iOS
 * `NearbyLightFader` (`Linkpoint/LightFade.swift`, cycle 6) — same
 * constants, same phases, same numbers; the iOS fade vectors V1–V6
 * (its `E3-PUNCTUAL-LIGHTS-IOS.md` fade section) are ported as
 * SelfTest checks. One [update] call per rendered frame; the returned
 * lights are closest first, each with the frame's visibility. Lights
 * with visibility 0 (new lights on their first frame) are kept in state
 * but omitted from the return — the viewer uploads nothing for them
 * that frame either.
 *
 * THE MODEL (verbatim from `pipeline.cpp` blob `686638a0` /
 * `pipeline.h` blob `c0513063` / `lllightconstants.h:32` — do NOT
 * "simplify" it):
 * - UPDATE (per frame, before FIND/INSERT): drop a light whose fade is
 *   <= -[LIGHT_FADE_TIME] (fully faded out); a light still in range
 *   (dist < maxDistance) with fade < 0 reverses direction — fade +=
 *   [LIGHT_FADE_TIME], so a 0.75-visible light stays 0.75 visible but
 *   fades back in; a light out of range with fade >= [LIGHT_FADE_TIME]
 *   (was fully visible) flips to -0.0001, else if fade >= 0 it flips by
 *   fade -= [LIGHT_FADE_TIME].
 * - FIND: new in-range lights enter at fade 0; non-deferred keeps the 6
 *   closest new lights (tightening maxDistance to the 6th).
 * - INSERT: deferred inserts every new light; non-deferred inserts
 *   while the set has < 6, else a new light closer than the farthest
 *   marks the farthest to fade out with the same reverse rule — and is
 *   NOT inserted that frame. It joins once the farthest has fully faded
 *   out and dropped, so a swap takes ~0.4 s end to end (0.2 out + 0.2
 *   in). This deferred swap is the hysteresis; do not "fix" it into an
 *   instant replacement.
 * - TICK (per frame, `setupHWLights`, after selection): fade <
 *   [LIGHT_FADE_TIME] advances by the frame interval — fade += dt when
 *   fading in, fade -= dt when fading out — and visibility is
 *   fade / [LIGHT_FADE_TIME] (in) or 1 + fade / [LIGHT_FADE_TIME] (out),
 *   clamped 0...1; fade >= [LIGHT_FADE_TIME] is fully visible with no
 *   tick. The rendered colour is multiplied by visibility (colour alpha
 *   = intensity, so intensity fades too).
 *
 * WHAT IS NOT MODELLED HERE (the viewer drops these in UPDATE, the
 * shell cannot — no such data reaches the registry yet):
 * - Avatar too complex / muted / too slow (no avatar data in the shell
 *   registry; the renderer remainder owns the avatar feed).
 * - Attachments when `sRenderAttachedLights` is false, and HUD
 *   attachments (no attachment flag on [LightCandidate] yet).
 * - A drawable losing its LIGHT state: the shell analogue is
 *   [forget] (object killed, or its update carried no PARAMS_LIGHT
 *   block) — that forgets the fade entry outright, which is the same
 *   observable outcome one frame earlier than the viewer's fade-out.
 *   A light that merely leaves range still fades out here, as in the
 *   viewer. Note the UPDATE phase also drops an entry outright when its
 *   candidate is gone from the candidate list (same shape).
 * - `localLightCount` below 1: the viewer returns early from
 *   `calcNearbyLights` and leaves a STALE set behind (its `setupHWLights`
 *   would still light them). The shell clears instead — turning lights
 *   off must turn them off, not freeze them. Deliberate deviation,
 *   recorded here and in `LightFade.swift`; [update] clears the entries
 *   and returns empty.
 *
 * The stored fade may overshoot 0.2 by one frame interval in floating
 * point — no visible effect, since visibility is 1 once fade >= 0.2;
 * the viewer (F32) has the same artifact.
 */
class NearbyLightFader {
    /** Per-light fade state: `fade` is a TIME in seconds (>= 0 fading in, < 0 fading out); `distance` is the last computed viewer distance, the set's sort key. */
    private data class Entry(var fade: Float, var distance: Float)

    private val entries = HashMap<Long, Entry>()

    /** The stored fade time for a light (seconds; >= 0 fading in, < 0 fading out, null when the light is not in the set). Exposed for inspection and the SelfTest fade vectors. */
    fun fade(localId: Long): Float? = entries[localId]?.fade

    /** Forget one light's fade state (its object was killed, or its update carried no PARAMS_LIGHT block — the shell analogue of the viewer's LIGHT-state drop). */
    fun forget(localId: Long) {
        entries.remove(localId)
    }

    /** Clear all fade state (logout / region change). */
    fun reset() {
        entries.clear()
    }

    /**
     * One frame of fade hysteresis. [frameInterval] is seconds since the
     * last frame (the `gFrameIntervalSeconds` analogue); the caller
     * supplies it — there is no default, because a guessed clock would
     * silently mistime every fade. [cameraPos] / [farClip] / [deferred] /
     * [localLightCount] are the [selectNearbyLights] inputs.
     */
    fun update(
        candidates: List<LightCandidate>,
        cameraPos: Vec3,
        farClip: Float,
        deferred: Boolean,
        frameInterval: Float,
        localLightCount: Int = LOCAL_LIGHT_COUNT_DEFAULT,
    ): List<FadedNearbyLight> {
        if (localLightCount < 1) {
            entries.clear()
            return emptyList()
        }
        val maxDistance = if (deferred) farClip else min(farClip, LIGHT_MAX_RADIUS * 4f)
        val byId = candidates.associateBy { it.localId }

        // UPDATE the existing nearby set (`calcNearbyLights`).
        val kept = HashMap<Long, Entry>()
        for ((localId, entry) in entries.entries.sortedBy { it.value.distance }) {
            val candidate = byId[localId] ?: continue // object gone / light block gone: dropped.
            var fade = entry.fade
            if (fade <= -LIGHT_FADE_TIME) continue // fully faded out: dropped.
            val dist = lightDistance(
                candidate.params, candidate.position, cameraPos,
                candidate.isMoving, candidate.isSelected, maxDistance,
            )
            if (dist < maxDistance) {
                if (fade < 0f) fade += LIGHT_FADE_TIME // reverse: keep visibility, fade back in.
            } else {
                if (fade >= LIGHT_FADE_TIME) fade = -0.0001f // was fully visible: start fading out.
                else if (fade >= 0f) fade -= LIGHT_FADE_TIME // reverse: keep visibility, fade out.
            }
            kept[localId] = Entry(fade, dist)
        }
        entries.clear()
        entries.putAll(kept)

        // FIND new in-range lights (`calcNearbyLights`).
        var fresh = candidates.filter { it.localId !in entries }.mapNotNull { c ->
            val d = lightDistance(c.params, c.position, cameraPos, c.isMoving, c.isSelected, maxDistance)
            if (d < maxDistance) NearbyLight(c.localId, c.position, c.params, d, c.image, c.rotation, c.scale) else null
        }.sortedBy { it.distance }
        if (!deferred && fresh.size > MAX_LOCAL_LIGHTS) fresh = fresh.take(MAX_LOCAL_LIGHTS)

        // INSERT (`calcNearbyLights`): deferred takes every new light;
        // non-deferred takes them while the set has room, else a closer
        // newcomer marks the farthest to fade out — and waits for it to
        // drop before joining (see the class header).
        for (light in fresh) {
            if (deferred || entries.size < MAX_LOCAL_LIGHTS) {
                entries[light.localId] = Entry(0f, light.distance)
                continue
            }
            val farthest = entries.maxByOrNull { it.value.distance } ?: continue
            if (light.distance < farthest.value.distance) {
                var fade = farthest.value.fade
                if (fade >= LIGHT_FADE_TIME) fade = -0.0001f
                else if (fade >= 0f) fade -= LIGHT_FADE_TIME
                entries[farthest.key] = Entry(fade, farthest.value.distance)
            } else {
                break // sorted closest first: none of the rest can displace.
            }
        }

        // TICK + visibility (`setupHWLights` `:5876-5892`).
        val shown = ArrayList<FadedNearbyLight>()
        for ((localId, entry) in entries.entries.sortedBy { it.value.distance }) {
            val candidate = byId[localId] ?: continue
            var fade = entry.fade
            val visibility: Float
            if (fade < LIGHT_FADE_TIME) {
                if (fade >= 0f) {
                    visibility = fade / LIGHT_FADE_TIME
                    fade += frameInterval
                } else {
                    visibility = 1f + fade / LIGHT_FADE_TIME
                    fade -= frameInterval
                }
            } else {
                visibility = 1f
            }
            entries[localId] = Entry(fade, entry.distance)
            val clamped = visibility.coerceIn(0f, 1f)
            if (clamped <= 0f) continue // new light, first frame: nothing uploaded.
            shown.add(
                FadedNearbyLight(
                    localId, candidate.position, candidate.params, candidate.image,
                    entry.distance, clamped, candidate.rotation, candidate.scale,
                ),
            )
        }
        return shown
    }
}

/**
 * The forward-GL uniform set for [FadedNearbyLight]s: the same upload as
 * [forwardLights] for [NearbyLight]s, with the colour premultiplied by
 * intensity AND by the frame's fade visibility (`setupHWLights` sends
 * `light_color * fade` to the shader; colour alpha is the intensity, so
 * intensity fades too). A light at visibility 0 is never passed here —
 * the fader omits it from its return. (A separate name, not an overload
 * of [forwardLights]: both erase to `forwardLights(List)` on the JVM.)
 */
fun forwardFadedLights(faded: List<FadedNearbyLight>): List<ForwardLight> =
    faded.take(MAX_LOCAL_LIGHTS).map { n ->
        ForwardLight(
            n.position,
            n.params.colorR * n.params.intensity * n.visibility,
            n.params.colorG * n.params.intensity * n.visibility,
            n.params.colorB * n.params.intensity * n.visibility,
            lightSize(n.params.radius, deferred = false),
            n.params.falloff,
            n.isSpotlight,
            n.spotDirection,
        )
    }

/**
 * The shell-side light registry: the session's `SimObject` equivalent for
 * lights, keyed by local id. The base core decodes no light payloads, so
 * entries arrive through [ingest] — the entry point the future base
 * export (0x20/0x40 payloads on `SimObject`, Android parity) will call
 * via [SceneRenderer.ingestLight]. Until then the store is empty and
 * [nearby] returns nothing; nothing here invents a light.
 *
 * `isMoving` / `isSelected` are carried per entry because the resolver
 * needs them; both default false — the shell tracks neither the drawable
 * ACTIVE state nor the build-floater selection yet, and a later chunk
 * must feed them before the moving bonus or selected priority can fire
 * on live objects.
 */
class PunctualLightStore {
    private data class Stored(
        val localId: Long,
        val position: Vec3,
        val params: LightParams,
        val image: LightImageParams?,
        val isMoving: Boolean,
        val isSelected: Boolean,
        val rotation: Quat,
        /**
         * The prim's scale — the projector uses the object's own scale
         * (the viewer's `setupSpotLight` reading); the base E-3 port
         * passes it at ingest, unit scale until then.
         */
        val scale: Vec3 = Vec3(1f, 1f, 1f),
    )

    private val lights = HashMap<Long, Stored>()

    /**
     * Ingest one object's light blocks. A null [lightPayload] leaves the
     * stored params untouched (a terse/motion update carries no ExtraParams);
     * a present-but-malformed one drops the entry — a bad block never
     * poisons the object update, mirroring the viewer's `isValid` drop.
     * Same for [imagePayload]: present-and-valid replaces the stored
     * projection, present-but-malformed clears it.
     *
     * [scale] is the prim's scale — the projector uses the object's own
     * scale (the viewer's `setupSpotLight` reading); the base E-3 port
     * passes it at ingest, unit scale until then.
     */
    fun ingest(
        localId: Long,
        position: Vec3,
        lightPayload: ByteArray?,
        imagePayload: ByteArray? = null,
        isMoving: Boolean = false,
        isSelected: Boolean = false,
        rotation: Quat = Quat.IDENTITY,
        scale: Vec3 = Vec3(1f, 1f, 1f),
    ) {
        val existing = lights[localId]
        if (lightPayload != null) {
            val params = LightParams.parse(lightPayload) ?: run { lights.remove(localId); return }
            val image = if (imagePayload != null) LightImageParams.parse(imagePayload) else existing?.image
            lights[localId] = Stored(localId, position, params, image, isMoving, isSelected, rotation, scale)
        } else if (existing != null) {
            val image = if (imagePayload != null) LightImageParams.parse(imagePayload) else existing.image
            lights[localId] = existing.copy(position = position, image = image, isMoving = isMoving, isSelected = isSelected, rotation = rotation, scale = scale)
        }
    }

    fun remove(localId: Long) {
        lights.remove(localId)
    }

    fun clear() {
        lights.clear()
    }

    fun count(): Int = lights.size

    fun hasLight(localId: Long): Boolean = lights.containsKey(localId)

    fun isSpotlight(localId: Long): Boolean = lights[localId]?.image?.isSpotlight == true

    fun nearby(
        cameraPos: Vec3,
        farClip: Float,
        deferred: Boolean,
        localLightCount: Int = LOCAL_LIGHT_COUNT_DEFAULT,
    ): List<NearbyLight> = selectNearbyLights(
        candidates(), cameraPos, farClip, deferred, localLightCount,
    )

    /**
     * Every stored light as a [LightCandidate] — the fader's input
     * ([NearbyLightFader.update] runs its own UPDATE/FIND/INSERT over the
     * whole candidate set, not over the already-selected nearby list).
     */
    fun candidates(): List<LightCandidate> =
        lights.values.map { LightCandidate(it.localId, it.position, it.params, it.isMoving, it.isSelected, it.image, it.rotation, it.scale) }
}

/**
 * Deferred-pass specification for the WinUI 3 Filament shell (design §6,
 * E-3) — specified here, NOT implemented in the forward-GL bridge
 * renderer. Do not read this block as code that runs:
 *
 * - Per nearby light, bind `gDeferredSpotLightProgram` if the light is a
 *   spot else `gDeferredLightProgram`; uniforms are colour (linear, alpha
 *   = intensity), falloff = `getLightFalloff(0.5)` (i.e. falloff ×
 *   [DEFERRED_LIGHT_FALLOFF]), size = radius × [DEFERRED_LIGHT_SIZE_SCALE].
 * - `pointLightF`: discard when lightDist ≥ size; dist = lightDist/size;
 *   dist_atten = `calcLegacyDistanceAttenuation(dist, falloff)`; PBR
 *   intensity = dist_atten × colour × [DEFERRED_POINT_LIGHT_INTENSITY]
 *   (3.25), then `pbrPunctual`. `spotLightF` / `multiPointLightF` carry
 *   the same ×3.25 (capture-reported lines, not raw-read).
 * - `pbrCalcPointLightOrSpotLight` (`deferredUtil.glsl:964`): dist =
 *   lightDist/lightSize, guard dist ≤ 1.0, spot = max(dot(−ld, lv),
 *   is_pointlight), spot_atten = spot², intensity = spot_atten ×
 *   dist_atten × lightColour × [PBR_PUNCTUAL_INTENSITY] (3.0).
 * - Selection is uncapped in deferred mode: every in-range light joins
 *   `mNearbyLights`, and the fullscreen multi-light passes batch the rest
 *   of `mLightSet` [DEFERRED_MULTI_LIGHT_COUNT] (16) per draw.
 * - FADE (mirror cycle 12 — specified, shares the forward fader): the
 *   deferred passes apply the same per-frame visibility as the forward
 *   pass — each light's colour (linear, alpha = intensity) is
 *   multiplied by its [NearbyLightFader] visibility before the program
 *   binds, exactly as `setupHWLights` sends `light_color * fade`; a
 *   light at visibility 0 uploads nothing that frame. The fader is one
 *   per renderer and shared between the forward and deferred paths —
 *   only the `deferred` flag differs per call, so a light keeps one
 *   fade clock across the two views. The deferred program's own
 *   constants (falloff × [DEFERRED_LIGHT_FALLOFF], size ×
 *   [DEFERRED_LIGHT_SIZE_SCALE], intensity ×3.0/×3.25) apply on top of
 *   the faded colour, never instead of it.
 * - Open (later chunks): spot projection texture binding, spot shadow
 *   maps (2 maps, gated by `RenderShadowDetail > 1`). Filament light
 *   entities are no longer open — the resolver + sync model live in
 *   `FilamentLights.kt` (mirror cycle 19); only the WinUI 3 backend
 *   (and the deferred passes themselves) remain to be built.
 */
object DeferredLightPassSpec
