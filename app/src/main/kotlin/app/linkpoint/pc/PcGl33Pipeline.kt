package app.linkpoint.pc

import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.Vec3
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL14
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import java.nio.ByteBuffer
import kotlin.math.pow

/**
 * OpenGL 3.3 Core linear HDR offscreen pipeline, IEC 61966-2-1 sRGB EOTF,
 * dielectric PBR legacy material parameters, PBR terrain defaults, and
 * alpha-masked sun shadow depth pass (modeled on Linkpoint-Android
 * `Materials.kt:588-604`, `Terrain.kt:820-990`, and `GlesShaderLibrary.kt:562-584,1514-1538`).
 */
object PcGl33Pipeline {
    /** Default dielectric roughness for legacy terrain layers without metallic-roughness maps. */
    const val TERRAIN_LEGACY_ROUGHNESS: Float = 0.9f

    /** Default metallic factor for legacy terrain layers without metallic-roughness maps. */
    const val TERRAIN_LEGACY_METALLIC: Float = 0.0f

    /** Default sun shadow map square resolution in texels. */
    const val DEFAULT_SHADOW_MAP_SIZE: Int = 1024

    /** Default alpha-mask cutoff for shadow depth shaders. */
    const val DEFAULT_SHADOW_ALPHA_CUTOFF: Float = 0.5f

    /** Default HDR exposure multiplier synchronized across main and planar mirror passes. */
    const val DEFAULT_HDR_EXPOSURE: Float = 1.0f

    /**
     * IEC 61966-2-1 sRGB EOTF (display sRGB -> linear light), matching Linkpoint-Android
     * `Materials.kt:588-604` (`DynamicSH.srgbToLinear`).
     */
    fun srgbToLinear(c: Float): Float {
        val clamped = c.coerceIn(0f, 1f)
        return if (clamped <= 0.04045f) {
            clamped / 12.92f
        } else {
            ((clamped + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        }
    }

    /** Linear light -> display sRGB OETF (IEC 61966-2-1). */
    fun linearToSrgb(c: Float): Float {
        val clamped = c.coerceIn(0f, 1f)
        return if (clamped <= 0.0031308f) {
            clamped * 12.92f
        } else {
            (1.055 * clamped.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
        }
    }

    /**
     * Linearize a 4-channel RGBA face tint (`FaceAppearance.color`), converting RGB via
     * the IEC 61966-2-1 EOTF while leaving alpha unchanged.
     */
    fun linearizeColorRgba(rgba: FloatArray): FloatArray {
        val r = if (rgba.isNotEmpty()) srgbToLinear(rgba[0]) else 1f
        val g = if (rgba.size > 1) srgbToLinear(rgba[1]) else 1f
        val b = if (rgba.size > 2) srgbToLinear(rgba[2]) else 1f
        val a = if (rgba.size > 3) rgba[3].coerceIn(0f, 1f) else 1f
        return floatArrayOf(r, g, b, a)
    }

    /** Resolved dielectric PBR parameters for a legacy Second Life face. */
    data class DielectricPbrParams(
        val metallic: Float,
        val roughness: Float,
        val occlusionStrength: Float,
        val envIntensity: Float,
    )

    /**
     * Map legacy Second Life `FaceAppearance.shiny` (0=None, 1=Low, 2=Medium, 3=High)
     * into dielectric PBR parameters (`metallic = 0.0f`), matching Linkpoint-Android's
     * dielectric legacy material routing.
     */
    fun resolveLegacyDielectricPbr(appearance: FaceAppearance?): DielectricPbrParams {
        val shiny = appearance?.shiny ?: 0
        val roughness = when (shiny) {
            1 -> 0.55f
            2 -> 0.30f
            3 -> 0.12f
            else -> 0.88f
        }
        val envIntensity = when (shiny) {
            1 -> 0.35f
            2 -> 0.65f
            3 -> 1.0f
            else -> 0.15f
        }
        return DielectricPbrParams(
            metallic = 0.0f,
            roughness = roughness,
            occlusionStrength = 1.0f,
            envIntensity = envIntensity,
        )
    }

    /**
     * Build an orthographic sun shadow view-projection matrix centered on [focusCenter]
     * looking along `-sunDir` (where [sunDir] points TOWARDS the sun).
     */
    fun buildSunShadowMatrix(
        focusCenter: Vec3,
        sunDir: Vec3,
        halfExtent: Float = 48f,
        depthRange: Float = 160f,
    ): Mat4 {
        val dir = sunDir.normalized()
        val eye = focusCenter + dir * (depthRange * 0.5f)
        val up = if (kotlin.math.abs(dir.z) > 0.95f) Vec3(0f, 1f, 0f) else Vec3(0f, 0f, 1f)
        val lightView = Mat4.lookAt(eye, focusCenter, up)
        val lightProj = orthographic(-halfExtent, halfExtent, -halfExtent, halfExtent, 1f, depthRange)
        return lightProj * lightView
    }

    /** Standard OpenGL right-handed column-major orthographic projection (`z_ndc in [-1, 1]`). */
    fun orthographic(
        left: Float,
        right: Float,
        bottom: Float,
        top: Float,
        near: Float,
        far: Float,
    ): Mat4 {
        val m = FloatArray(16)
        val rl = (right - left).takeIf { kotlin.math.abs(it) > 1e-6f } ?: 1f
        val tb = (top - bottom).takeIf { kotlin.math.abs(it) > 1e-6f } ?: 1f
        val fn = (far - near).takeIf { kotlin.math.abs(it) > 1e-6f } ?: 1f
        m[0] = 2f / rl
        m[5] = 2f / tb
        m[10] = -2f / fn
        m[12] = -(right + left) / rl
        m[13] = -(top + bottom) / tb
        m[14] = -(far + near) / fn
        m[15] = 1f
        return Mat4(m)
    }

    // ---- GLSL 330 core shaders: HDR tone-mapping and alpha-masked sun shadows ----

    const val TONEMAP_VERTEX = """#version 330 core
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
out vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val TONEMAP_FRAGMENT = """#version 330 core
in vec2 vUv;
uniform sampler2D uHdrTex;
uniform float uExposure;
out vec4 fragColor;

vec3 acesFilmic(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

vec3 linearToSrgb(vec3 c) {
    vec3 lo = c * 12.92;
    vec3 hi = 1.055 * pow(max(c, vec3(0.0031308)), vec3(1.0 / 2.4)) - 0.055;
    return mix(lo, hi, step(vec3(0.0031308), c));
}

void main() {
    vec4 hdr = texture(uHdrTex, vUv);
    vec3 mapped = acesFilmic(max(hdr.rgb, vec3(0.0)) * max(uExposure, 0.001));
    fragColor = vec4(linearToSrgb(mapped), 1.0);
}
"""

    /**
     * Static alpha-masked sun shadow vertex shader (GLSL 330 core, aligned with
     * Linkpoint-Android `shadowDepthMaskedShader`).
     */
    const val SHADOW_DEPTH_MASKED_VERTEX = """#version 330 core
in vec3 aPos;
in vec2 aUv;
uniform mat4 uLightViewProj;
uniform mat4 uModel;
uniform vec4 uUvT;
uniform vec2 uUvRot;
out vec2 vUv;
void main() {
    vec2 centered = aUv - vec2(0.5);
    vec2 rotated = vec2(
        centered.x * uUvRot.x - centered.y * uUvRot.y,
        centered.x * uUvRot.y + centered.y * uUvRot.x
    );
    vUv = rotated * uUvT.xy + vec2(0.5) + uUvT.zw;
    gl_Position = uLightViewProj * (uModel * vec4(aPos, 1.0));
}
"""

    /**
     * Rigged UBO alpha-masked sun shadow vertex shader (GLSL 330 core, aligned with
     * Linkpoint-Android `shadowRiggedMaskedShader`).
     */
    const val SHADOW_RIGGED_MASKED_VERTEX = """#version 330 core
in vec3 aPos;
in vec2 aUv;
in vec4 aJoints;
in vec4 aWeights;
layout(std140) uniform BoneUniforms {
    mat4 uBones[160];
};
uniform mat4 uLightViewProj;
uniform mat4 uModel;
uniform vec4 uUvT;
uniform vec2 uUvRot;
out vec2 vUv;
void main() {
    ivec4 j = clamp(ivec4(aJoints + 0.5), ivec4(0), ivec4(159));
    vec4 w = aWeights;
    float wSum = w.x + w.y + w.z + w.w;
    vec4 pos4 = vec4(aPos, 1.0);
    vec3 skinnedPos = aPos;
    if (wSum > 0.0001) {
        w /= wSum;
        skinnedPos = (uBones[j.x] * pos4).xyz * w.x
                   + (uBones[j.y] * pos4).xyz * w.y
                   + (uBones[j.z] * pos4).xyz * w.z
                   + (uBones[j.w] * pos4).xyz * w.w;
    }
    vec2 centered = aUv - vec2(0.5);
    vec2 rotated = vec2(
        centered.x * uUvRot.x - centered.y * uUvRot.y,
        centered.x * uUvRot.y + centered.y * uUvRot.x
    );
    vUv = rotated * uUvT.xy + vec2(0.5) + uUvT.zw;
    gl_Position = uLightViewProj * (uModel * vec4(skinnedPos, 1.0));
}
"""

    /**
     * Alpha-masked sun shadow fragment shader (GLSL 330 core, aligned with
     * Linkpoint-Android `shadowMaskedFragmentShader`).
     */
    const val SHADOW_DEPTH_MASKED_FRAGMENT = """#version 330 core
in vec2 vUv;
uniform sampler2D uTex;
uniform vec4 uColor;
uniform float uUseTex;
uniform float uAlphaCutoff;
out vec4 fragColor;
void main() {
    float alpha = uColor.a;
    if (uUseTex > 0.5) {
        alpha *= texture(uTex, vUv).a;
    }
    if (alpha < uAlphaCutoff) discard;
    fragColor = vec4(1.0);
}
"""

    val TONEMAP_UNIFORMS = listOf("uHdrTex", "uExposure")
    val SHADOW_MASKED_UNIFORMS = listOf(
        "uLightViewProj", "uModel", "uUvT", "uUvRot", "uTex", "uColor", "uUseTex", "uAlphaCutoff",
    )
}

/**
 * Linear HDR offscreen framebuffer (`RGBA16F` color texture + `DEPTH_COMPONENT24` renderbuffer)
 * plus fullscreen quad for ACES tone mapping. Render-thread only.
 */
class HdrFramebuffer {
    var fbo: Int = 0
        private set
    var colorTex: Int = 0
        private set
    var depthRbo: Int = 0
        private set
    var width: Int = 0
        private set
    var height: Int = 0
        private set
    var quadVbo: Int = 0
        private set

    val isReady: Boolean get() = fbo != 0 && colorTex != 0 && width > 0 && height > 0

    fun ensureSize(w: Int, h: Int): Boolean {
        val targetW = w.coerceAtLeast(1)
        val targetH = h.coerceAtLeast(1)
        if (fbo != 0 && width == targetW && height == targetH) return true
        destroy()
        val newFbo = GL30.glGenFramebuffers()
        val newTex = GL11.glGenTextures()
        val newRbo = GL30.glGenRenderbuffers()

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, newTex)
        GL11.glTexImage2D(
            GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F,
            targetW, targetH, 0,
            GL11.GL_RGBA, GL30.GL_HALF_FLOAT, null as ByteBuffer?,
        )
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)

        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, newRbo)
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, targetW, targetH)
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0)

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, newFbo)
        GL30.glFramebufferTexture2D(
            GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, newTex, 0,
        )
        GL30.glFramebufferRenderbuffer(
            GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, newRbo,
        )
        val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)

        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(newFbo)
            GL11.glDeleteTextures(newTex)
            GL30.glDeleteRenderbuffers(newRbo)
            return false
        }

        fbo = newFbo
        colorTex = newTex
        depthRbo = newRbo
        width = targetW
        height = targetH
        ensureFullscreenQuad()
        return true
    }

    private fun ensureFullscreenQuad() {
        if (quadVbo != 0) return
        val data = floatArrayOf(
            // x, y, u, v
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            1f, 1f, 1f, 1f,
            -1f, -1f, 0f, 0f,
            1f, 1f, 1f, 1f,
            -1f, 1f, 0f, 1f,
        )
        val vbo = GL15.glGenBuffers()
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo)
        val buf = BufferUtils.createFloatBuffer(data.size)
        buf.put(data); buf.flip()
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        quadVbo = vbo
    }

    fun bind() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo)
        GL11.glViewport(0, 0, width, height)
    }

    fun drawToneMapToScreen(
        prog: Int,
        uniforms: Map<String, Int>,
        exposure: Float,
        screenW: Int,
        screenH: Int,
        targetFbo: Int = 0,
    ) {
        if (!isReady || prog == 0 || quadVbo == 0) return
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, targetFbo)
        GL11.glViewport(0, 0, screenW.coerceAtLeast(1), screenH.coerceAtLeast(1))
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL20.glUseProgram(prog)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTex)
        GL20.glUniform1i(uniforms["uHdrTex"] ?: -1, 0)
        GL20.glUniform1f(uniforms["uExposure"] ?: -1, exposure)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo)
        GL20.glEnableVertexAttribArray(0)
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 16, 0L)
        GL20.glEnableVertexAttribArray(1)
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 16, 8L)
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 6)
        GL20.glDisableVertexAttribArray(0)
        GL20.glDisableVertexAttribArray(1)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL20.glUseProgram(0)
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL11.glEnable(GL11.GL_DEPTH_TEST)
    }

    /** Forget handles without GL delete calls (for context rebuild in `SceneRenderer.init`). */
    fun resetOnContextRebuild() {
        fbo = 0; colorTex = 0; depthRbo = 0; quadVbo = 0; width = 0; height = 0
    }

    /** Delete all GL handles on the active OpenGL render thread. */
    fun destroy() {
        if (fbo != 0) GL30.glDeleteFramebuffers(fbo)
        if (colorTex != 0) GL11.glDeleteTextures(colorTex)
        if (depthRbo != 0) GL30.glDeleteRenderbuffers(depthRbo)
        if (quadVbo != 0) GL15.glDeleteBuffers(quadVbo)
        resetOnContextRebuild()
    }
}

/**
 * Depth-only framebuffer target for the sun shadow pass (`DEPTH_COMPONENT24`).
 * Render-thread only.
 */
class ShadowMapTarget {
    var fbo: Int = 0
        private set
    var depthTex: Int = 0
        private set
    var size: Int = 0
        private set

    val isReady: Boolean get() = fbo != 0 && depthTex != 0 && size > 0

    fun ensureSize(mapSize: Int = PcGl33Pipeline.DEFAULT_SHADOW_MAP_SIZE): Boolean {
        val target = mapSize.coerceIn(256, 2048)
        if (fbo != 0 && size == target) return true
        destroy()
        val newFbo = GL30.glGenFramebuffers()
        val newTex = GL11.glGenTextures()

        GL11.glBindTexture(GL11.GL_TEXTURE_2D, newTex)
        GL11.glTexImage2D(
            GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24,
            target, target, 0,
            GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, null as ByteBuffer?,
        )
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_BORDER)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_BORDER)
        val border = BufferUtils.createFloatBuffer(4).apply { put(1f).put(1f).put(1f).put(1f); flip() }
        GL11.glTexParameterfv(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_BORDER_COLOR, border)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, newFbo)
        GL30.glFramebufferTexture2D(
            GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, newTex, 0,
        )
        GL11.glDrawBuffer(GL11.GL_NONE)
        GL11.glReadBuffer(GL11.GL_NONE)
        val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)

        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(newFbo)
            GL11.glDeleteTextures(newTex)
            return false
        }
        fbo = newFbo
        depthTex = newTex
        size = target
        return true
    }

    fun beginPass() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo)
        GL11.glViewport(0, 0, size, size)
        GL11.glColorMask(false, false, false, false)
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT)
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL)
        GL11.glPolygonOffset(2.0f, 4.0f)
    }

    fun endPass() {
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL)
        GL11.glColorMask(true, true, true, true)
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
    }

    fun resetOnContextRebuild() {
        fbo = 0; depthTex = 0; size = 0
    }

    fun destroy() {
        if (fbo != 0) GL30.glDeleteFramebuffers(fbo)
        if (depthTex != 0) GL11.glDeleteTextures(depthTex)
        resetOnContextRebuild()
    }
}
