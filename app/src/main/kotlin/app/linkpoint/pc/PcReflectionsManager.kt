package app.linkpoint.pc

import app.linkpoint.core.env.EnvSample
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL30

/**
 * Reflections cubemap source — Windows bridge port (mirror cycle 93,
 * Android tree 993924d9, design §6 W-3).
 *
 * Port of Linkpoint-Android `app/.../world/ReflectionsManager.kt` (blob
 * d0709bbf, 9,275 B): owns the scene's reflections cubemap, regenerated
 * from the resolved sky — but only when the sky actually moved, gated on
 * the fingerprint, so the reflections and the irradiance change on the
 * same sync.
 *
 * Bridge translation (see mirror93-windows-spec.md §2):
 * - The trunk owns a Filament `Texture` + `Skybox` (`Engine`, `Scene`).
 *   The bridge owns a GL texture id (`Int?`; null = no cubemap) — the
 *   handle the cycle-91 bind seam already speaks (D91-1).
 * - D93-1 (T91-2, the identity gate): the trunk rebuilds as a FRESH
 *   `Texture` object on fingerprint change because the gate is referential
 *   identity (`===`) — a re-upload in place would silently never rebind.
 *   The bridge gate is value equality (`==`) over GL ids, so the same
 *   rule applies in the bridge's form: [PcCubemapGl.createCubemap] ALWAYS
 *   mints a fresh id (`glGenTextures`) and NEVER re-uploads into the old
 *   id. Pinned by C93-23.
 * - D93-3 (fingerprint domain): the trunk gates on
 *   `DynamicSH.fingerprint(shIrradiance, iblIntensity(...))`. The bridge
 *   has NO DynamicSH and no `Sky.reflectionProbeAmbiance` yet, so
 *   [fingerprint] is FNV-1a over the `EnvSample`'s sky + state numeric
 *   fields — the fields that determine the radiance — same contract (moves
 *   exactly when the sky moves), different domain. `Water` is NOT in it
 *   (water does not move the sky radiance, same as the trunk's fingerprint
 *   which is over SH + intensity only).
 * - D93-4 (format cache): the trunk checks
 *   `Texture.isTextureFormatSupported(R11F_G11F_B10F)` once and caches the
 *   result — once unsupported, always unsupported for the manager's life.
 *   The bridge keeps the rule verbatim, over
 *   [PcCubemapGl.supportsR11F_G11F_B10F].
 * - D93-5 (no Skybox): the bridge has NO Skybox object — the flat sky is
 *   `SceneRenderer.frame()`'s existing `glClearColor(horizon)`. `uninstall`
 *   therefore returns `Unit`, not a skybox; the flat colour needs no object
 *   to return. The WinUI 3 shell takes the real Skybox half (C93-2).
 * - D93-6 (context rebuild): the trunk never rebuilds its engine
 *   mid-session; the bridge's AWTGLCanvas CAN get a new context
 *   (`SceneRenderer.init()` is the "new context" hook). [onContextRebuilt]
 *   forgets the ids + fingerprint WITHOUT GL calls — deleting old-context
 *   ids on the new context would be wrong (ids may be reused).
 * - D93-7 (throttle placement): the trunk throttles the whole environment
 *   sync (`syncEnvironment` runs at most once per second); the bridge
 *   samples the environment per frame, so the throttle lives INSIDE
 *   [update] ([SYNC_INTERVAL_NS], checked against the `nowNs` the caller
 *   passes). The first call always attempts; a failed attempt still records
 *   the attempt time so retries are throttled too.
 * - Retired textures: the trunk defers destroying the old texture until
 *   after consumers have rebound (`destroyRetired`), and destroys the
 *   PREVIOUSLY retired texture at install time. The bridge keeps that
 *   shape: [update] deletes the previously retired id at install, and the
 *   just-replaced id becomes the new retired one until the caller runs
 *   [destroyRetired] after the frame's binds. The delete is safe there
 *   because the binds record the NEW id in every consumer's state before
 *   the call, and the draws read that state (never the old id).
 *
 * Never throws from [update]: an unsupported format or a failed upload
 * leaves the previous cubemap (or no cubemap) in place and returns false,
 * so a context that cannot do R11F_G11F_B10F cubemaps still renders.
 * The GL upload path ([LwjglCubemapGl]) is compiled but never executed in
 * this sandbox (no GL context in SelfTest) — the decision logic is verified
 * through a fake [PcCubemapGl] instead (C93-19..C93-29).
 *
 * WinUI 3 position: the native shell takes the real Filament
 * `ReflectionsManager` verbatim (C93-2, spec-only); this class is its
 * parity reference. UNVERIFIED-ON-WINDOWS until Joe runs it.
 */

/**
 * The GL backend a reflections cubemap needs — injected so the decision
 * logic is testable without a GL context (SelfTest runs headless). The
 * caller ([SceneRenderer.frame]) runs every call on the GL thread with a
 * current context; the fake in SelfTest never touches GL.
 */
interface PcCubemapGl {
    /** Whether the context supports R11F_G11F_B10F cubemaps. */
    fun supportsR11F_G11F_B10F(): Boolean

    /**
     * Creates a FRESH GL cubemap texture id from [cubemap] (T91-2: never
     * re-upload into an existing id) or null on failure; never throws.
     */
    fun createCubemap(cubemap: PcDynamicCubemap.Cubemap): Int?

    /** Deletes one GL texture id; never throws. */
    fun deleteTexture(id: Int)
}

/**
 * The LWJGL backend (bridge parameters): `GL_TEXTURE_CUBE_MAP` + one
 * `glTexImage2D` per face per level. No JNI double-shift bug class here
 * (LWJGL passes the buffer directly); the per-face path is the only path,
 * as on Filament 1.81, which removed the face-offsets overload.
 */
object LwjglCubemapGl : PcCubemapGl {
    override fun supportsR11F_G11F_B10F(): Boolean {
        return try {
            // R11F_G11F_B10F is core since GL 3.0; the bridge's shaders
            // already need 3.3-class GL, so this is a belt-and-braces gate
            // mirroring the trunk's Texture.isTextureFormatSupported.
            val version = GL11.glGetString(GL11.GL_VERSION) ?: return false
            val m = Regex("""(\d+)\.(\d+)""").find(version) ?: return false
            val major = m.groupValues[1].toInt()
            val minor = m.groupValues[2].toInt()
            major > 3 || (major == 3 && minor >= 0)
        } catch (t: Throwable) {
            false
        }
    }

    override fun createCubemap(cubemap: PcDynamicCubemap.Cubemap): Int? {
        var tex = 0
        return try {
            tex = GL11.glGenTextures()
            GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, tex)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL13.GL_TEXTURE_CUBE_MAP, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE)
            for (level in 0 until cubemap.levels) {
                val size = cubemap.levelSize(level)
                for (face in 0 until PcDynamicCubemap.FACE_COUNT) {
                    GL11.glTexImage2D(
                        GL13.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face, level,
                        GL30.GL_R11F_G11F_B10F, size, size, 0,
                        GL11.GL_RGB, GL30.GL_UNSIGNED_INT_10F_11F_11F_REV,
                        cubemap.faceBuffer(level, face),
                    )
                }
            }
            GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, 0)
            tex
        } catch (t: Throwable) {
            // A half-built texture must not leak its id: delete the minted
            // id (tracked locally — the binding query would be wrong if
            // glGenTextures itself threw), then report the failure.
            if (tex != 0) {
                try {
                    GL11.glDeleteTextures(tex)
                } catch (ignored: Throwable) {
                    // Best effort only — the failure return below is the signal.
                }
            }
            try {
                GL11.glBindTexture(GL13.GL_TEXTURE_CUBE_MAP, 0)
            } catch (ignored: Throwable) {
            }
            null
        }
    }

    override fun deleteTexture(id: Int) {
        try {
            GL11.glDeleteTextures(id)
        } catch (t: Throwable) {
            // Deleting a dead id is harmless; never throw from teardown.
        }
    }
}

/**
 * Owns the scene's reflections cubemap GL texture id, regenerated from the
 * resolved sky — the bridge analogue of the trunk's `ReflectionsManager`
 * (Filament `Texture` + `Skybox`), over GL texture ids.
 */
class PcReflectionsManager {
    companion object {
        /** The trunk's environment-sync cadence (~1/s), applied inside [update] (D93-7). */
        const val SYNC_INTERVAL_NS = 1_000_000_000L

        /**
         * The sky fingerprint (D93-3): FNV-1a over the `EnvSample`'s sky +
         * state numeric fields — every field that determines the radiance.
         * Moves exactly when the sky moves; `Water` is not in it.
         */
        fun fingerprint(env: EnvSample): Long {
            var h = -3750763034362895579L // FNV-1a 64 offset basis, as signed Long
            fun mix(v: Long) {
                h = h xor v
                h *= 1099511628211L // FNV-1a 64 prime
            }
            fun mixD(d: Double) = mix(d.toRawBits())
            fun mixA(a: DoubleArray) = a.forEach(::mixD)
            val sky = env.sky
            mixA(sky.sunlightColor)
            mixA(sky.ambient)
            mixA(sky.blueHorizon)
            mixA(sky.blueDensity)
            mixD(sky.hazeHorizon)
            mixD(sky.hazeDensity)
            mixD(sky.densityMultiplier)
            mixD(sky.distanceMultiplier)
            mixD(sky.maxY)
            mixA(sky.glow)
            mixD(sky.cloudShadow)
            mixD(sky.gamma)
            mixA(sky.sunRotation)
            mixA(sky.moonRotation)
            mixD(sky.moonBrightness)
            mixD(sky.starBrightness)
            mixD(sky.sunScale)
            mixD(sky.moonScale)
            mixA(sky.cloudColor)
            val state = env.state
            mixA(state.sunDirection)
            mixA(state.moonDirection)
            mix(if (state.sunUp) 1L else 0L)
            mix(if (state.moonUp) 1L else 0L)
            mixA(state.lightDirection)
            mixD(state.sunMoonGlowFactor)
            mixA(state.sunDiffuse)
            mixA(state.sunAmbient)
            mixA(state.moonDiffuse)
            mixA(state.moonAmbient)
            return h
        }
    }

    /** The cubemap GL texture id feeding the water binds, or null while unavailable. */
    var reflections: Int? = null
        private set

    /** True once a cubemap is installed (the trunk's `installed`). */
    val installed: Boolean get() = reflections != null

    /** Cubemap rebuilds since creation (the trunk's `WorldStats.reflectionsRebuilds`). */
    var rebuilds: Int = 0
        private set

    /** The replaced cubemap id, awaiting [destroyRetired] once consumers rebound. */
    private var retiredTextureId: Int? = null

    private var lastFingerprint: Long? = null
    private var formatChecked = false
    private var formatSupported = false
    private var lastAttemptNs = -1L

    /**
     * Applies one environment sample's reflections. Returns true when the cubemap
     * was rebuilt; false when the sky was unchanged, the format is unsupported,
     * the build failed, or the 1 s sync throttle has not elapsed. [nowNs] is the
     * caller's nanoTime clock (the frame's, in `SceneRenderer.frame`).
     */
    fun update(env: EnvSample, nowNs: Long, gl: PcCubemapGl): Boolean {
        if (lastAttemptNs >= 0 && nowNs - lastAttemptNs < SYNC_INTERVAL_NS) return false
        lastAttemptNs = nowNs
        val fp = fingerprint(env)
        if (fp == lastFingerprint) return false
        if (!formatChecked) {
            formatSupported = gl.supportsR11F_G11F_B10F()
            formatChecked = true
        }
        if (!formatSupported) return false
        val cubemap = PcDynamicCubemap.generate(env.sky, env.state)
        val newId = gl.createCubemap(cubemap) ?: return false
        // Install: point consumers at the new id first (the SceneRenderer
        // syncs run next, in the same frame), then retire the old id —
        // never delete it before the consumers have rebound. The previously
        // retired id is now safe to free (consumers had a whole sync).
        val oldId = reflections
        reflections = newId
        retiredTextureId?.let { gl.deleteTexture(it) }
        retiredTextureId = oldId
        lastFingerprint = fp
        rebuilds++
        return true
    }

    /** Destroys a replaced reflections cubemap once all consumers have rebound. */
    fun destroyRetired(gl: PcCubemapGl) {
        retiredTextureId?.let { gl.deleteTexture(it) }
        retiredTextureId = null
    }

    /**
     * Flag-off path (design §6 "Dynamic sky lighting"): tears the cubemap
     * and its retired predecessor down and resets the fingerprint, so the
     * next [update] after the flag comes back on rebuilds from scratch.
     * The flat colour needs no object on the bridge (D93-5) — `frame()`'s
     * `glClearColor(horizon)` IS the flat skybox.
     */
    fun uninstall(gl: PcCubemapGl) {
        reflections?.let { gl.deleteTexture(it) }
        reflections = null
        destroyRetired(gl)
        lastFingerprint = null
    }

    /**
     * Teardown: destroys the cubemap and its retired predecessor and resets
     * the fingerprint. No renderer destroy hook calls this today (C93-3 —
     * `disposeCanvas` is guarded post-6.0.1); GL textures die with their
     * context on window close.
     */
    fun destroy(gl: PcCubemapGl) {
        reflections?.let { gl.deleteTexture(it) }
        reflections = null
        destroyRetired(gl)
        lastFingerprint = null
    }

    /**
     * The GL context was rebuilt (`SceneRenderer.init()`): the old texture
     * ids belong to the dead context, so forget them WITHOUT GL calls (D93-6)
     * and reset the fingerprint so the next [update] rebuilds from scratch.
     */
    fun onContextRebuilt() {
        reflections = null
        retiredTextureId = null
        lastFingerprint = null
    }
}
