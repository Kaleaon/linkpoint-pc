package app.linkpoint.pc

import app.linkpoint.core.scene.PhotoSettings
import app.linkpoint.core.scene.Vec3
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import java.nio.ByteBuffer

/**
 * Pure resolved uniform parameters for the bridge's OpenGL 3.0+ post-processing pass.
 * Kept data-only so [SelfTest] and unit tests can verify effect gating and parameter
 * mapping without a live OpenGL context.
 */
data class PcPostProcessUniforms(
    val dofEnabled: Boolean,
    val dofFocusDistance: Float,
    val dofCocScale: Float,
    val dofMaxCocPixels: Float,
    val dofRingCount: Int,
    val flareEnabled: Boolean,
    val flareStarburst: Boolean,
    val flareGhostCount: Int,
    val flareGhostSpacing: Float,
    val flareHaloThickness: Float,
    val flareHaloRadius: Float,
    val flareHaloThreshold: Float,
    val flareChromaticAberration: Float,
    val vignetteEnabled: Boolean,
    val vignetteMidPoint: Float,
    val vignetteRoundness: Float,
    val vignetteFeather: Float,
    val vignetteColorR: Float,
    val vignetteColorG: Float,
    val vignetteColorB: Float,
    val bwEnabled: Boolean,
)

/**
 * OpenGL 3.0+ offscreen framebuffer and fullscreen-quad post-processing pipeline
 * for [SceneRenderer].
 *
 * Implements the four live bridge-supported [PhotoSettings] effects:
 * - Depth-based Depth of Field (via FBO depth texture linearization + multi-ring CoC blur)
 * - Screen-space Lens Flare (projected sun position + ghosts/halo/starburst/chromatic aberration)
 * - Vignette (radial falloff with mid-point, roundness, feather, and tint color)
 * - Black & White (Rec.709 luminance desaturation)
 *
 * Motion Blur and cascaded shadow maps remain stored-only in [PhotoSettings] because
 * the bridge renderer has no temporal velocity buffer or shadow map pass.
 *
 * When the active OpenGL context lacks OpenGL 3.0 framebuffer support (or FBO creation
 * fails completeness checks), the pipeline logs a single warning via [OnceOnly] and
 * falls back cleanly to direct backbuffer rendering without crashing.
 */
class PcPostProcessPipeline(
    private val logWarn: (String) -> Unit = { AppLog.info("WARN: $it") },
    private val logError: (String, Throwable) -> Unit = { msg, err -> AppLog.error(msg, err) },
) {
    private var fboId: Int = 0
    private var colorTexId: Int = 0
    private var depthTexId: Int = 0
    private var fboWidth: Int = 0
    private var fboHeight: Int = 0

    private var quadVboId: Int = 0
    private var postProg: Int = 0
    private var attrPos: Int = -1
    private val uniforms = HashMap<String, Int>()

    private var gl30Supported: Boolean = false
    private var fallbackActive: Boolean = false
    private val unsupportedWarnOnce = OnceOnly()

    /** Active offscreen FBO handle (0 until allocated). */
    val framebufferId: Int
        get() = fboId

    /**
     * Blit depth from [sourceFbo] (e.g., [HdrFramebuffer]) into this pipeline's depth
     * texture so Depth of Field reads the exact 3D scene depth after HDR tone mapping.
     */
    fun blitDepthFrom(sourceFbo: Int, width: Int, height: Int) {
        if (sourceFbo == 0 || fboId == 0 || width <= 0 || height <= 0) return
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sourceFbo)
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboId)
        GL30.glBlitFramebuffer(
            0, 0, width, height,
            0, 0, width, height,
            GL11.GL_DEPTH_BUFFER_BIT,
            GL11.GL_NEAREST,
        )
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId)
    }

    /** True when the active GL context supports OpenGL 3.0 framebuffers and shader init succeeded. */
    val isSupported: Boolean
        get() = gl30Supported && !fallbackActive && postProg != 0 && quadVboId != 0

    /** True when the pipeline fell back to direct backbuffer rendering. */
    val isFallbackActive: Boolean
        get() = fallbackActive

    /**
     * Called from [SceneRenderer.init] when a new GL context has been created.
     * Resets handles without deleting old-context GL names, checks OpenGL 3.0
     * capability, and compiles the post-process shader + fullscreen quad VBO.
     */
    fun onContextCreated(
        compileAndLink: (String, String) -> Int,
        openGl30Available: Boolean = runCatching { GL.getCapabilities().OpenGL30 }.getOrDefault(false),
    ) {
        // Forget stale handles from any previous context without calling glDelete*.
        fboId = 0
        colorTexId = 0
        depthTexId = 0
        fboWidth = 0
        fboHeight = 0
        quadVboId = 0
        postProg = 0
        attrPos = -1
        uniforms.clear()
        fallbackActive = false
        gl30Supported = openGl30Available

        if (!gl30Supported) {
            enterFallback("OpenGL 3.0 framebuffer objects are not supported by this GPU/driver — rendering directly to backbuffer without post-processing.")
            return
        }

        postProg = compileAndLink(POST_VERTEX, POST_FRAGMENT)
        if (postProg == 0) {
            enterFallback("Post-processing shader failed to compile/link — falling back to direct backbuffer rendering.")
            return
        }
        for (name in POST_UNIFORMS) {
            uniforms[name] = GL20.glGetUniformLocation(postProg, name)
        }
        attrPos = GL20.glGetAttribLocation(postProg, "aPos")

        // Fullscreen quad covering NDC [-1, 1] x [-1, 1].
        val verts = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            -1f, 1f,
            1f, -1f,
            1f, 1f,
        )
        val buf = BufferUtils.createFloatBuffer(verts.size).apply {
            put(verts)
            flip()
        }
        quadVboId = GL15.glGenBuffers()
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVboId)
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
    }

    /**
     * Trigger fallback state and emit at most one warning log.
     * Callable from tests to verify single-warning fallback behavior without GL.
     */
    internal fun enterFallback(reason: String) {
        fallbackActive = true
        unsupportedWarnOnce.run {
            logWarn("Post-processing fallback: $reason")
        }
    }

    /**
     * Prepare and bind the offscreen FBO for [width] x [height] if [settings] has any
     * active bridge-supported effect and FBO rendering is available.
     *
     * Returns true if the scene should render into the bound offscreen FBO (and the
     * caller must invoke [endSceneAndComposite] after drawing the 3D scene). Returns
     * false when rendering directly to the default backbuffer.
     */
    fun beginSceneIfNeeded(settings: PhotoSettings, width: Int, height: Int): Boolean {
        if (!hasActivePostEffects(settings) || width <= 0 || height <= 0) {
            return false
        }
        if (!gl30Supported) {
            enterFallback("OpenGL 3.0 framebuffer objects are not supported — post-processing skipped.")
            return false
        }
        if (fallbackActive || postProg == 0 || quadVboId == 0) {
            return false
        }
        if (!ensureFramebuffer(width, height)) {
            return false
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId)
        GL11.glViewport(0, 0, width, height)
        return true
    }

    /**
     * Unbind the offscreen FBO and draw the fullscreen post-processing quad into the
     * default backbuffer (framebuffer 0).
     */
    fun endSceneAndComposite(
        settings: PhotoSettings,
        width: Int,
        height: Int,
        nearClip: Float,
        farClip: Float,
        sunScreenX: Float,
        sunScreenY: Float,
        sunVisibility: Float,
        sunColor: DoubleArray,
    ) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
        GL11.glViewport(0, 0, width, height)

        val u = resolveUniforms(settings)

        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDepthMask(false)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_BLEND)

        GL20.glUseProgram(postProg)

        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexId)
        setInt("uSceneTex", 0)

        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexId)
        setInt("uDepthTex", 1)

        setVec2("uTexelSize", 1f / width.coerceAtLeast(1).toFloat(), 1f / height.coerceAtLeast(1).toFloat())
        setFloat("uNear", nearClip)
        setFloat("uFar", farClip)

        // Depth of Field
        setFloat("uDofEnabled", if (u.dofEnabled) 1f else 0f)
        setFloat("uDofFocus", u.dofFocusDistance)
        setFloat("uDofCocScale", u.dofCocScale)
        setFloat("uDofMaxCoc", u.dofMaxCocPixels)
        setInt("uDofRings", u.dofRingCount)

        // Screen-space Lens Flare
        setFloat("uFlareEnabled", if (u.flareEnabled) 1f else 0f)
        setFloat("uFlareStarburst", if (u.flareStarburst) 1f else 0f)
        setInt("uFlareGhostCount", u.flareGhostCount)
        setFloat("uFlareGhostSpacing", u.flareGhostSpacing)
        setFloat("uFlareHaloThickness", u.flareHaloThickness)
        setFloat("uFlareHaloRadius", u.flareHaloRadius)
        setFloat("uFlareHaloThreshold", u.flareHaloThreshold)
        setFloat("uFlareChromatic", u.flareChromaticAberration)
        setVec3("uSunScreenPos", sunScreenX, sunScreenY, sunVisibility)
        setVec3(
            "uSunFlareColor",
            sunColor.getOrElse(0) { 1.0 }.toFloat().coerceIn(0f, 2f),
            sunColor.getOrElse(1) { 0.95 }.toFloat().coerceIn(0f, 2f),
            sunColor.getOrElse(2) { 0.85 }.toFloat().coerceIn(0f, 2f),
        )

        // Vignette
        setFloat("uVignetteEnabled", if (u.vignetteEnabled) 1f else 0f)
        setFloat("uVignetteMidPoint", u.vignetteMidPoint)
        setFloat("uVignetteRoundness", u.vignetteRoundness)
        setFloat("uVignetteFeather", u.vignetteFeather)
        setVec3("uVignetteColor", u.vignetteColorR, u.vignetteColorG, u.vignetteColorB)

        // Black & White
        setFloat("uBwEnabled", if (u.bwEnabled) 1f else 0f)

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVboId)
        if (attrPos >= 0) {
            GL20.glEnableVertexAttribArray(attrPos)
            GL20.glVertexAttribPointer(attrPos, 2, GL11.GL_FLOAT, false, 0, 0L)
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6)
            GL20.glDisableVertexAttribArray(attrPos)
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL20.glUseProgram(0)

        GL13.glActiveTexture(GL13.GL_TEXTURE1)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)

        GL11.glDepthMask(true)
        GL11.glEnable(GL11.GL_DEPTH_TEST)
        GL11.glEnable(GL11.GL_CULL_FACE)
    }

    /**
     * Release all OpenGL framebuffer, texture, VBO, and shader resources.
     * MUST only be called while the GL context is current and `glSurfaceCreated` is true.
     */
    fun releaseGlResources() {
        if (fboId != 0) {
            runCatching { GL30.glDeleteFramebuffers(fboId) }
            fboId = 0
        }
        if (colorTexId != 0) {
            runCatching { GL11.glDeleteTextures(colorTexId) }
            colorTexId = 0
        }
        if (depthTexId != 0) {
            runCatching { GL11.glDeleteTextures(depthTexId) }
            depthTexId = 0
        }
        if (quadVboId != 0) {
            runCatching { GL15.glDeleteBuffers(quadVboId) }
            quadVboId = 0
        }
        if (postProg != 0) {
            runCatching { GL20.glDeleteProgram(postProg) }
            postProg = 0
        }
        fboWidth = 0
        fboHeight = 0
        attrPos = -1
        uniforms.clear()
    }

    private fun ensureFramebuffer(width: Int, height: Int): Boolean {
        if (fboId != 0 && fboWidth == width && fboHeight == height) {
            return true
        }
        deleteFramebufferOnly()
        return try {
            val fbo = GL30.glGenFramebuffers()
            val colorTex = GL11.glGenTextures()
            val depthTex = GL11.glGenTextures()

            GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTex)
            GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8,
                width, height, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, null as ByteBuffer?,
            )
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)

            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex)
            GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24,
                width, height, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, null as ByteBuffer?,
            )
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo)
            GL30.glFramebufferTexture2D(
                GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0,
            )
            GL30.glFramebufferTexture2D(
                GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTex, 0,
            )

            val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)

            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                GL30.glDeleteFramebuffers(fbo)
                GL11.glDeleteTextures(colorTex)
                GL11.glDeleteTextures(depthTex)
                enterFallback("Offscreen FBO incomplete (status=0x${status.toString(16)}) — falling back to direct backbuffer rendering.")
                false
            } else {
                fboId = fbo
                colorTexId = colorTex
                depthTexId = depthTex
                fboWidth = width
                fboHeight = height
                true
            }
        } catch (t: Throwable) {
            logError("Offscreen FBO allocation failed: ${t.message ?: t.javaClass.simpleName}", t)
            deleteFramebufferOnly()
            enterFallback("Offscreen FBO allocation threw ${t.javaClass.simpleName} — falling back to direct backbuffer rendering.")
            false
        }
    }

    private fun deleteFramebufferOnly() {
        if (fboId != 0) {
            runCatching { GL30.glDeleteFramebuffers(fboId) }
            fboId = 0
        }
        if (colorTexId != 0) {
            runCatching { GL11.glDeleteTextures(colorTexId) }
            colorTexId = 0
        }
        if (depthTexId != 0) {
            runCatching { GL11.glDeleteTextures(depthTexId) }
            depthTexId = 0
        }
        fboWidth = 0
        fboHeight = 0
    }

    private fun setInt(name: String, v: Int) {
        val loc = uniforms[name] ?: -1
        if (loc >= 0) GL20.glUniform1i(loc, v)
    }

    private fun setFloat(name: String, v: Float) {
        val loc = uniforms[name] ?: -1
        if (loc >= 0) GL20.glUniform1f(loc, v)
    }

    private fun setVec2(name: String, x: Float, y: Float) {
        val loc = uniforms[name] ?: -1
        if (loc >= 0) GL20.glUniform2f(loc, x, y)
    }

    private fun setVec3(name: String, x: Float, y: Float, z: Float) {
        val loc = uniforms[name] ?: -1
        if (loc >= 0) GL20.glUniform3f(loc, x, y, z)
    }

    companion object {
        /** True when at least one bridge-supported live post-processing effect is enabled. */
        fun hasActivePostEffects(settings: PhotoSettings): Boolean =
            settings.depthOfField.enabled ||
                settings.lensFlare.enabled ||
                settings.vignette.enabled ||
                settings.blackAndWhite.enabled

        /** Resolve nullable [PhotoSettings] fields to concrete shader uniform values with sane desktop defaults. */
        fun resolveUniforms(settings: PhotoSettings): PcPostProcessUniforms {
            val dof = settings.depthOfField
            val flare = settings.lensFlare
            val vig = settings.vignette
            val apertureBoost = ((dof.maxApertureDiameter ?: 0.02f) / 0.02f).coerceIn(0.25f, 4.0f)
            val maxCocPx = ((dof.maxCoc ?: 8f) * apertureBoost).coerceIn(0f, 24f)
            return PcPostProcessUniforms(
                dofEnabled = dof.enabled,
                dofFocusDistance = (dof.focusDistance ?: 10f).coerceAtLeast(0.5f),
                dofCocScale = (dof.cocScale ?: 1f).coerceIn(0f, 10f),
                dofMaxCocPixels = maxCocPx,
                dofRingCount = (dof.ringCount ?: 2).coerceIn(1, 3),
                flareEnabled = flare.enabled,
                flareStarburst = flare.starburst ?: true,
                flareGhostCount = (flare.ghostCount ?: 4).coerceIn(0, 8),
                flareGhostSpacing = (flare.ghostSpacing ?: 0.35f).coerceIn(0.05f, 1.5f),
                flareHaloThickness = (flare.haloThickness ?: 0.06f).coerceIn(0.01f, 0.4f),
                flareHaloRadius = (flare.haloRadius ?: 0.38f).coerceIn(0.05f, 1.0f),
                flareHaloThreshold = (flare.haloThreshold ?: 0.6f).coerceIn(0f, 1f),
                flareChromaticAberration = (flare.chromaticAberration ?: 0.012f).coerceIn(0f, 0.1f),
                vignetteEnabled = vig.enabled,
                vignetteMidPoint = (vig.midPoint ?: 0.5f).coerceIn(0f, 1f),
                vignetteRoundness = (vig.roundness ?: 0f).coerceIn(-1f, 1f),
                vignetteFeather = (vig.feather ?: 0.5f).coerceIn(0.01f, 1f),
                vignetteColorR = (vig.color?.x ?: 0f).coerceIn(0f, 1f),
                vignetteColorG = (vig.color?.y ?: 0f).coerceIn(0f, 1f),
                vignetteColorB = (vig.color?.z ?: 0f).coerceIn(0f, 1f),
                bwEnabled = settings.blackAndWhite.enabled,
            )
        }

        /**
         * Project a world-space sun direction from [eye] into normalized screen UV `[0, 1]`
         * plus a visibility factor `[0, 1]` (0 when the sun is behind the camera or below horizon).
         */
        fun projectSunToScreen(
            eye: Vec3,
            sunDir: FloatArray,
            view: Mat4,
            proj: Mat4,
        ): FloatArray {
            if (sunDir.size < 3 || sunDir[2] <= -0.05f) {
                return floatArrayOf(0.5f, 0.5f, 0f)
            }
            val wx = eye.x + sunDir[0] * 500f
            val wy = eye.y + sunDir[1] * 500f
            val wz = eye.z + sunDir[2] * 500f
            val vm = view.m
            val vx = vm[0] * wx + vm[4] * wy + vm[8] * wz + vm[12]
            val vy = vm[1] * wx + vm[5] * wy + vm[9] * wz + vm[13]
            val vz = vm[2] * wx + vm[6] * wy + vm[10] * wz + vm[14]
            val vw = vm[3] * wx + vm[7] * wy + vm[11] * wz + vm[15]
            val pm = proj.m
            val cx = pm[0] * vx + pm[4] * vy + pm[8] * vz + pm[12] * vw
            val cy = pm[1] * vx + pm[5] * vy + pm[9] * vz + pm[13] * vw
            val cw = pm[3] * vx + pm[7] * vy + pm[11] * vz + pm[15] * vw
            if (cw <= 0.0001f) {
                return floatArrayOf(0.5f, 0.5f, 0f)
            }
            val ndcX = cx / cw
            val ndcY = cy / cw
            val uvX = ndcX * 0.5f + 0.5f
            val uvY = ndcY * 0.5f + 0.5f
            val edgeDist = kotlin.math.max(kotlin.math.abs(ndcX), kotlin.math.abs(ndcY))
            val vis = (1f - ((edgeDist - 0.8f) / 0.8f).coerceIn(0f, 1f)) *
                ((sunDir[2] + 0.05f) / 0.25f).coerceIn(0f, 1f)
            return floatArrayOf(uvX, uvY, vis)
        }

        val POST_UNIFORMS: List<String> = listOf(
            "uSceneTex", "uDepthTex", "uTexelSize", "uNear", "uFar",
            "uDofEnabled", "uDofFocus", "uDofCocScale", "uDofMaxCoc", "uDofRings",
            "uFlareEnabled", "uFlareStarburst", "uFlareGhostCount", "uFlareGhostSpacing",
            "uFlareHaloThickness", "uFlareHaloRadius", "uFlareHaloThreshold", "uFlareChromatic",
            "uSunScreenPos", "uSunFlareColor",
            "uVignetteEnabled", "uVignetteMidPoint", "uVignetteRoundness", "uVignetteFeather", "uVignetteColor",
            "uBwEnabled",
        )

        const val POST_VERTEX = """#version 330 core
in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        const val POST_FRAGMENT = """#version 330 core
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uSceneTex;
uniform sampler2D uDepthTex;
uniform vec2 uTexelSize;
uniform float uNear;
uniform float uFar;

uniform float uDofEnabled;
uniform float uDofFocus;
uniform float uDofCocScale;
uniform float uDofMaxCoc;
uniform int uDofRings;

uniform float uFlareEnabled;
uniform float uFlareStarburst;
uniform int uFlareGhostCount;
uniform float uFlareGhostSpacing;
uniform float uFlareHaloThickness;
uniform float uFlareHaloRadius;
uniform float uFlareHaloThreshold;
uniform float uFlareChromatic;
uniform vec3 uSunScreenPos;
uniform vec3 uSunFlareColor;

uniform float uVignetteEnabled;
uniform float uVignetteMidPoint;
uniform float uVignetteRoundness;
uniform float uVignetteFeather;
uniform vec3 uVignetteColor;

uniform float uBwEnabled;

float linearizeDepth(float depthSample) {
    float zNdc = depthSample * 2.0 - 1.0;
    return (2.0 * uNear * uFar) / max(uFar + uNear - zNdc * (uFar - uNear), 0.0001);
}

vec3 applyDepthOfField(vec3 baseCol) {
    float depthVal = texture(uDepthTex, vUv).r;
    float linearD = linearizeDepth(depthVal);
    float coc = clamp(abs(linearD - uDofFocus) / max(uDofFocus, 0.5) * uDofCocScale * uDofMaxCoc, 0.0, uDofMaxCoc);
    if (coc < 0.35) {
        return baseCol;
    }
    vec3 acc = baseCol;
    float weightSum = 1.0;
    float angleStep = 0.78539816; // pi/4 (8 taps per ring)
    for (int ring = 1; ring <= 3; ring++) {
        if (ring > uDofRings) break;
        float frac = float(ring) / float(uDofRings);
        float radius = coc * frac;
        for (int tap = 0; tap < 8; tap++) {
            float ang = float(tap) * angleStep + float(ring) * 0.39;
            vec2 offset = vec2(cos(ang), sin(ang)) * radius * uTexelSize;
            vec2 sampleUv = clamp(vUv + offset, vec2(0.001), vec2(0.999));
            acc += texture(uSceneTex, sampleUv).rgb;
            weightSum += 1.0;
        }
    }
    return acc / weightSum;
}

vec3 sampleChromatic(vec2 uv, vec2 dir) {
    vec2 shift = dir * uFlareChromatic;
    float r = texture(uSceneTex, clamp(uv + shift, vec2(0.001), vec2(0.999))).r;
    float g = texture(uSceneTex, clamp(uv, vec2(0.001), vec2(0.999))).g;
    float b = texture(uSceneTex, clamp(uv - shift, vec2(0.001), vec2(0.999))).b;
    return max(vec3(r, g, b) - vec3(uFlareHaloThreshold), vec3(0.0));
}

vec3 applyLensFlare(vec3 col) {
    float vis = uSunScreenPos.z;
    if (vis <= 0.001) return col;
    vec2 sunUv = uSunScreenPos.xy;
    vec2 center = vec2(0.5, 0.5);
    vec2 ghostVec = (center - sunUv) * uFlareGhostSpacing;
    vec2 normDir = normalize(ghostVec + vec2(0.0001));
    vec3 flare = vec3(0.0);

    // Direct sun glow + optional starburst rays
    vec2 toSun = vUv - sunUv;
    float sunDist = length(toSun);
    float glow = exp(-sunDist * 7.0) * 0.45;
    flare += uSunFlareColor * glow;
    if (uFlareStarburst > 0.5) {
        float angle = atan(toSun.y, toSun.x);
        float rays = pow(abs(cos(angle * 3.0)), 14.0) + pow(abs(sin(angle * 3.0)), 14.0);
        flare += uSunFlareColor * rays * exp(-sunDist * 4.5) * 0.25;
    }

    // Screen-space ghosts along the sun-to-center axis
    for (int i = 1; i <= 8; i++) {
        if (i > uFlareGhostCount) break;
        vec2 ghostPos = sunUv + ghostVec * float(i);
        float d = length(vUv - ghostPos);
        float disk = smoothstep(0.16, 0.0, d);
        float edgeWeight = clamp(1.0 - length(ghostPos - center) * 1.4, 0.0, 1.0);
        vec3 tinted = mix(uSunFlareColor, vec3(0.75, 0.88, 1.0), mod(float(i), 2.0) * 0.5);
        flare += (tinted * 0.18 + sampleChromatic(vec2(1.0) - vUv + ghostVec * float(i) * 0.25, normDir) * 0.22) * disk * edgeWeight;
    }

    // Halo ring around center opposite the sun
    vec2 haloVec = normalize(center - sunUv + vec2(0.0001)) * uFlareHaloRadius;
    float haloDist = abs(length(vUv - (center + haloVec * 0.35)) - uFlareHaloRadius);
    float haloWeight = smoothstep(uFlareHaloThickness, 0.0, haloDist);
    flare += uSunFlareColor * haloWeight * 0.22;

    return col + flare * vis;
}

vec3 applyVignette(vec3 col) {
    vec2 delta = (vUv - vec2(0.5, 0.5)) * 2.0;
    float roundFactor = 1.0 - uVignetteRoundness * 0.4;
    delta.x *= mix(1.0, roundFactor, 0.5);
    float dist = length(delta);
    float inner = clamp(uVignetteMidPoint, 0.0, 1.2);
    float outer = inner + max(uVignetteFeather, 0.02);
    float factor = smoothstep(inner, outer, dist);
    return mix(col, uVignetteColor, clamp(factor, 0.0, 1.0));
}

void main() {
    vec3 col = texture(uSceneTex, vUv).rgb;
    if (uDofEnabled > 0.5) {
        col = applyDepthOfField(col);
    }
    if (uFlareEnabled > 0.5) {
        col = applyLensFlare(col);
    }
    if (uVignetteEnabled > 0.5) {
        col = applyVignette(col);
    }
    if (uBwEnabled > 0.5) {
        float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));
        col = vec3(lum);
    }
    fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
