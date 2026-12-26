package app.linkpoint.pc

import app.linkpoint.core.scene.GrassPatch
import app.linkpoint.core.scene.ParticleSprite
import app.linkpoint.core.scene.Vec3
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL31
import org.lwjgl.opengl.GL33
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Resolved per-frame particle, grass, and local-light budgets (modeled on
 * Linkpoint-Android `ResolvedEffectsBudget` in `SharedEffectsBudgetResolver.kt:18-33`).
 */
data class ResolvedPcEffectsBudget(
    val maxParticles: Int,
    val particleStepDivisor: Int,
    val maxGrassBlades: Int,
    val maxLocalLights: Int,
    val maxLightRangeMeters: Float,
)

/**
 * Unified per-frame effects budget resolver for desktop graphics presets, draw distance,
 * and throttle states (modeled on Linkpoint-Android `SharedEffectsBudgetResolver.kt:34-160`).
 */
object PcEffectsBudgetResolver {
    const val DEFAULT_LIGHT_FAR_CLIP_METERS: Float = 256f
    const val MIN_LOCAL_LIGHTS: Int = 1
    const val MAX_LOCAL_LIGHTS: Int = 6
    const val CONSERVE_MAX_PARTICLES: Int = 384
    const val CONSERVE_PARTICLE_STEP_DIVISOR: Int = 3
    const val CONSERVE_MAX_GRASS_BLADES: Int = 1024

    /**
     * Resolve per-frame particle, grass, and local-light limits from [presetLevel]
     * (`0` = Low .. `3` = Ultra), [drawDistanceMeters], and optional [throttled] flag.
     */
    fun resolve(
        presetLevel: Int = 2,
        drawDistanceMeters: Float = 128f,
        throttled: Boolean = false,
        lightFarClipMeters: Float = DEFAULT_LIGHT_FAR_CLIP_METERS,
    ): ResolvedPcEffectsBudget {
        val level = presetLevel.coerceIn(0, 3)
        val baseParticles = when (level) {
            0 -> 512
            1 -> 1536
            2 -> 4096
            else -> 8192
        }
        val baseGrassBlades = when (level) {
            0 -> 1024
            1 -> 2048
            2 -> 4096
            else -> 8192
        }
        val baseLocalLights = when (level) {
            0 -> 2
            1 -> 4
            else -> MAX_LOCAL_LIGHTS
        }
        val maxParticles = if (throttled) minOf(baseParticles, CONSERVE_MAX_PARTICLES) else baseParticles
        val stepDivisor = if (throttled) CONSERVE_PARTICLE_STEP_DIVISOR else 1
        val maxGrass = if (throttled) minOf(baseGrassBlades, CONSERVE_MAX_GRASS_BLADES) else baseGrassBlades
        val maxLights = if (throttled) {
            (baseLocalLights * 0.5f).roundToInt().coerceIn(MIN_LOCAL_LIGHTS, MAX_LOCAL_LIGHTS)
        } else {
            baseLocalLights
        }
        val clampedDraw = drawDistanceMeters.coerceIn(32f, 512f)
        val maxLightRange = clampedDraw.coerceAtMost(lightFarClipMeters.coerceAtLeast(1f))
        return ResolvedPcEffectsBudget(
            maxParticles = maxParticles,
            particleStepDivisor = stepDivisor,
            maxGrassBlades = maxGrass,
            maxLocalLights = maxLights,
            maxLightRangeMeters = maxLightRange,
        )
    }
}

/**
 * Hardware-instanced OpenGL 3.3 Core particle billboard and grass tuft renderer.
 * Uses `GL31.glDrawElementsInstanced` + `GL33.glVertexAttribDivisor`. Render-thread only.
 */
class PcInstancedEffectsGl {
    private var quadVbo: Int = 0
    private var quadIbo: Int = 0
    private var grassVbo: Int = 0
    private var grassIbo: Int = 0
    private var instanceVbo: Int = 0
    private var instanceCapacityFloats: Int = 0

    fun init() {
        // Unit camera-facing quad: (x, y, u, v)
        val quadVerts = floatArrayOf(
            -0.5f, -0.5f, 0f, 0f,
            0.5f, -0.5f, 1f, 0f,
            0.5f, 0.5f, 1f, 1f,
            -0.5f, 0.5f, 0f, 1f,
        )
        val quadIdx = intArrayOf(0, 1, 2, 0, 2, 3)
        quadVbo = uploadFloatVbo(quadVerts)
        quadIbo = uploadIntIbo(quadIdx)

        // Crossed two-quad grass tuft in local XY/Z space: (x, y, z, u, v)
        val grassVerts = floatArrayOf(
            // Quad A (along X)
            -0.5f, 0f, 0f, 0f, 0f,
            0.5f, 0f, 0f, 1f, 0f,
            0.5f, 0f, 1f, 1f, 1f,
            -0.5f, 0f, 1f, 0f, 1f,
            // Quad B (along Y)
            0f, -0.5f, 0f, 0f, 0f,
            0f, 0.5f, 0f, 1f, 0f,
            0f, 0.5f, 1f, 1f, 1f,
            0f, -0.5f, 1f, 0f, 1f,
        )
        val grassIdx = intArrayOf(
            0, 1, 2, 0, 2, 3,
            4, 5, 6, 4, 6, 7,
        )
        grassVbo = uploadFloatVbo(grassVerts)
        grassIbo = uploadIntIbo(grassIdx)

        instanceVbo = GL15.glGenBuffers()
        instanceCapacityFloats = 0
    }

    /**
     * Draw instanced camera-facing particle quads capped at [maxParticles].
     * Instance layout (12 floats = 48 bytes per particle):
     * - loc 2: `vec4(pos.x, pos.y, pos.z, scaleX)`
     * - loc 3: `vec4(r, g, b, a)` (linear RGB)
     * - loc 4: `vec4(scaleY, fullbright, emissive, 0)`
     */
    fun drawParticles(
        prog: Int,
        sprites: List<ParticleSprite>,
        maxParticles: Int,
        view: Mat4,
        proj: Mat4,
        camRight: Vec3,
        camUp: Vec3,
        linearOutput: Float,
        bindTextureForSprite: (app.linkpoint.base.Uuid) -> Int,
    ): Int {
        if (prog == 0 || quadVbo == 0 || sprites.isEmpty() || maxParticles <= 0) return 0
        val count = minOf(sprites.size, maxParticles)
        val floatsNeeded = count * 12
        val buf = ensureInstanceBuffer(floatsNeeded)
        // Batch by texture ID to minimize state switches.
        val grouped = LinkedHashMap<app.linkpoint.base.Uuid, ArrayList<ParticleSprite>>()
        for (i in 0 until count) {
            val s = sprites[i]
            grouped.getOrPut(s.textureId) { ArrayList() }.add(s)
        }

        GL20.glUseProgram(prog)
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(prog, "uView"), false, view.m)
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(prog, "uProj"), false, proj.m)
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uCamRight"), camRight.x, camRight.y, camRight.z)
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uCamUp"), camUp.x, camUp.y, camUp.z)
        GL20.glUniform1f(GL20.glGetUniformLocation(prog, "uLinearOutput"), linearOutput)
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTex"), 0)

        GL11.glDisable(GL11.GL_CULL_FACE)
        var drawnTotal = 0
        for ((texUuid, batch) in grouped) {
            val texId = bindTextureForSprite(texUuid)
            GL20.glUniform1f(GL20.glGetUniformLocation(prog, "uUseTex"), if (texId != 0) 1f else 0f)
            buf.clear()
            for (s in batch) {
                val linR = PcGl33Pipeline.srgbToLinear(s.r)
                val linG = PcGl33Pipeline.srgbToLinear(s.g)
                val linB = PcGl33Pipeline.srgbToLinear(s.b)
                buf.put(s.x).put(s.y).put(s.z).put(s.sizeX.coerceAtLeast(0.01f))
                buf.put(linR).put(linG).put(linB).put(s.a.coerceIn(0f, 1f))
                val emissiveBoost = if (s.emissive) maxOf(0.5f, s.glow) else s.glow
                buf.put(s.sizeY.coerceAtLeast(0.01f)).put(if (s.emissive) 1f else 0f).put(emissiveBoost).put(0f)
            }
            buf.flip()
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo)
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, buf)

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo)
            GL20.glEnableVertexAttribArray(0)
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 16, 0L)
            GL33.glVertexAttribDivisor(0, 0)
            GL20.glEnableVertexAttribArray(1)
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 16, 8L)
            GL33.glVertexAttribDivisor(1, 0)

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo)
            GL20.glEnableVertexAttribArray(2)
            GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, 48, 0L)
            GL33.glVertexAttribDivisor(2, 1)
            GL20.glEnableVertexAttribArray(3)
            GL20.glVertexAttribPointer(3, 4, GL11.GL_FLOAT, false, 48, 16L)
            GL33.glVertexAttribDivisor(3, 1)
            GL20.glEnableVertexAttribArray(4)
            GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, 48, 32L)
            GL33.glVertexAttribDivisor(4, 1)

            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadIbo)
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, 6, GL11.GL_UNSIGNED_INT, 0L, batch.size)
            drawnTotal += batch.size
        }

        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        for (loc in 0..4) {
            GL33.glVertexAttribDivisor(loc, 0)
            GL20.glDisableVertexAttribArray(loc)
        }
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL20.glUseProgram(0)
        return drawnTotal
    }

    /**
     * Draw instanced crossed-quad grass tufts capped at [maxBlades].
     * Instance layout (8 floats = 32 bytes per tuft):
     * - loc 2: `vec4(base.x, base.y, base.z, width)`
     * - loc 3: `vec4(height, yawRadians, 0, 0)`
     */
    fun drawGrass(
        prog: Int,
        patches: List<GrassPatch>,
        maxBlades: Int,
        view: Mat4,
        proj: Mat4,
        sunDir: FloatArray,
        sunColor: DoubleArray,
        ambient: DoubleArray,
        fogColor: DoubleArray,
        eye: Vec3,
        linearOutput: Float,
        bindTextureForSpecies: (app.linkpoint.base.Uuid) -> Int,
    ): Int {
        if (prog == 0 || grassVbo == 0 || patches.isEmpty() || maxBlades <= 0) return 0
        var totalBlades = 0
        for (p in patches) totalBlades += p.blades.size
        val cappedTotal = minOf(totalBlades, maxBlades)
        if (cappedTotal <= 0) return 0

        val buf = ensureInstanceBuffer(cappedTotal * 8)
        GL20.glUseProgram(prog)
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(prog, "uView"), false, view.m)
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(prog, "uProj"), false, proj.m)
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uSunDir"), sunDir[0], sunDir[1], sunDir[2])
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uSunColor"), sunColor[0].toFloat(), sunColor[1].toFloat(), sunColor[2].toFloat())
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uAmbient"), ambient[0].toFloat(), ambient[1].toFloat(), ambient[2].toFloat())
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uFogColor"), fogColor[0].toFloat(), fogColor[1].toFloat(), fogColor[2].toFloat())
        GL20.glUniform3f(GL20.glGetUniformLocation(prog, "uCamPos"), eye.x, eye.y, eye.z)
        GL20.glUniform1f(GL20.glGetUniformLocation(prog, "uLinearOutput"), linearOutput)
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTex"), 0)

        GL11.glDisable(GL11.GL_CULL_FACE)
        var drawnTotal = 0
        for (patch in patches) {
            val remaining = cappedTotal - drawnTotal
            if (remaining <= 0) break
            val take = minOf(patch.blades.size, remaining)
            if (take <= 0) continue
            val texId = bindTextureForSpecies(patch.textureId)
            GL20.glUniform1f(GL20.glGetUniformLocation(prog, "uUseTex"), if (texId != 0) 1f else 0f)
            buf.clear()
            for (i in 0 until take) {
                val b = patch.blades[i]
                val baseX = (b.bottomPlus.x + b.bottomMinus.x) * 0.5f
                val baseY = (b.bottomPlus.y + b.bottomMinus.y) * 0.5f
                val baseZ = (b.bottomPlus.z + b.bottomMinus.z) * 0.5f
                val dx = b.bottomPlus.x - b.bottomMinus.x
                val dy = b.bottomPlus.y - b.bottomMinus.y
                val width = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.05f)
                val height = (b.topPlus - b.bottomPlus).length().coerceAtLeast(0.05f)
                val yaw = kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
                buf.put(baseX).put(baseY).put(baseZ).put(width)
                buf.put(height).put(yaw).put(0f).put(0f)
            }
            buf.flip()
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo)
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, buf)

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, grassVbo)
            GL20.glEnableVertexAttribArray(0)
            GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 20, 0L)
            GL33.glVertexAttribDivisor(0, 0)
            GL20.glEnableVertexAttribArray(1)
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, 20, 12L)
            GL33.glVertexAttribDivisor(1, 0)

            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo)
            GL20.glEnableVertexAttribArray(2)
            GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, 32, 0L)
            GL33.glVertexAttribDivisor(2, 1)
            GL20.glEnableVertexAttribArray(3)
            GL20.glVertexAttribPointer(3, 4, GL11.GL_FLOAT, false, 32, 16L)
            GL33.glVertexAttribDivisor(3, 1)

            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, grassIbo)
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, 12, GL11.GL_UNSIGNED_INT, 0L, take)
            drawnTotal += take
        }

        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        for (loc in 0..3) {
            GL33.glVertexAttribDivisor(loc, 0)
            GL20.glDisableVertexAttribArray(loc)
        }
        GL11.glEnable(GL11.GL_CULL_FACE)
        GL20.glUseProgram(0)
        return drawnTotal
    }

    private fun ensureInstanceBuffer(floatsNeeded: Int): FloatBuffer {
        if (floatsNeeded > instanceCapacityFloats) {
            val newCap = maxOf(floatsNeeded, instanceCapacityFloats * 2, 1024)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo)
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, newCap.toLong() * 4L, GL15.GL_DYNAMIC_DRAW)
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
            instanceCapacityFloats = newCap
        }
        return BufferUtils.createFloatBuffer(floatsNeeded)
    }

    private fun uploadFloatVbo(data: FloatArray): Int {
        val id = GL15.glGenBuffers()
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, id)
        val buf = BufferUtils.createFloatBuffer(data.size)
        buf.put(data); buf.flip()
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        return id
    }

    private fun uploadIntIbo(data: IntArray): Int {
        val id = GL15.glGenBuffers()
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, id)
        val buf = BufferUtils.createIntBuffer(data.size)
        buf.put(data); buf.flip()
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)
        return id
    }

    fun resetOnContextRebuild() {
        quadVbo = 0; quadIbo = 0; grassVbo = 0; grassIbo = 0; instanceVbo = 0; instanceCapacityFloats = 0
    }

    fun destroy() {
        if (quadVbo != 0) GL15.glDeleteBuffers(quadVbo)
        if (quadIbo != 0) GL15.glDeleteBuffers(quadIbo)
        if (grassVbo != 0) GL15.glDeleteBuffers(grassVbo)
        if (grassIbo != 0) GL15.glDeleteBuffers(grassIbo)
        if (instanceVbo != 0) GL15.glDeleteBuffers(instanceVbo)
        resetOnContextRebuild()
    }

    companion object {
        const val PARTICLE_VERTEX = """#version 330 core
layout(location = 0) in vec2 aQuadPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec4 aInstPosScale;
layout(location = 3) in vec4 aInstColor;
layout(location = 4) in vec4 aInstExtra;
uniform mat4 uView;
uniform mat4 uProj;
uniform vec3 uCamRight;
uniform vec3 uCamUp;
out vec2 vUv;
out vec4 vColor;
out float vEmissive;
void main() {
    vec3 worldPos = aInstPosScale.xyz
        + uCamRight * (aQuadPos.x * aInstPosScale.w)
        + uCamUp * (aQuadPos.y * aInstExtra.x);
    vUv = aUv;
    vColor = aInstColor;
    vEmissive = aInstExtra.z;
    gl_Position = uProj * uView * vec4(worldPos, 1.0);
}
"""

        const val PARTICLE_FRAGMENT = """#version 330 core
in vec2 vUv;
in vec4 vColor;
in float vEmissive;
uniform sampler2D uTex;
uniform float uUseTex;
uniform float uLinearOutput;
out vec4 fragColor;
void main() {
    vec4 base = vColor;
    if (uUseTex > 0.5) {
        base *= texture(uTex, vUv);
    } else {
        float d = length(vUv - vec2(0.5)) * 2.0;
        base.a *= clamp(1.0 - d * d, 0.0, 1.0);
    }
    if (base.a < 0.01) discard;
    vec3 col = base.rgb * (1.0 + vEmissive);
    if (uLinearOutput < 0.5) {
        col = pow(max(col, vec3(0.0)), vec3(1.0 / 2.2));
    }
    fragColor = vec4(col, base.a);
}
"""

        const val GRASS_VERTEX = """#version 330 core
layout(location = 0) in vec3 aTuftPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec4 aInstPosWidth;
layout(location = 3) in vec4 aInstHeightYaw;
uniform mat4 uView;
uniform mat4 uProj;
out vec2 vUv;
out vec3 vWorld;
void main() {
    float c = cos(aInstHeightYaw.y);
    float s = sin(aInstHeightYaw.y);
    vec2 scaledXY = aTuftPos.xy * aInstPosWidth.w;
    vec2 rotXY = vec2(scaledXY.x * c - scaledXY.y * s, scaledXY.x * s + scaledXY.y * c);
    vec3 worldPos = aInstPosWidth.xyz + vec3(rotXY, aTuftPos.z * aInstHeightYaw.x);
    vUv = aUv;
    vWorld = worldPos;
    gl_Position = uProj * uView * vec4(worldPos, 1.0);
}
"""

        const val GRASS_FRAGMENT = """#version 330 core
in vec2 vUv;
in vec3 vWorld;
uniform sampler2D uTex;
uniform float uUseTex;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uAmbient;
uniform vec3 uFogColor;
uniform vec3 uCamPos;
uniform float uLinearOutput;
out vec4 fragColor;
void main() {
    vec4 tex = uUseTex > 0.5 ? texture(uTex, vUv) : vec4(0.18, 0.42, 0.14, 1.0);
    if (tex.a < 0.35) discard;
    float diff = max(dot(vec3(0.0, 0.0, 1.0), normalize(uSunDir)), 0.0);
    vec3 col = tex.rgb * (uAmbient + uSunColor * diff);
    float dist = length(vWorld - uCamPos);
    float f = 1.0 - exp(-dist * 0.0011);
    col = mix(col, uFogColor, clamp(f, 0.0, 1.0));
    if (uLinearOutput < 0.5) {
        col = pow(max(col, vec3(0.0)), vec3(1.0 / 2.2));
    }
    fragColor = vec4(col, 1.0);
}
"""
    }
}
