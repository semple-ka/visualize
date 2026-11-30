package com.example.platform.render

import android.content.Context
import android.opengl.GLES30
import android.opengl.Matrix
import com.example.core.engine.RenderFrameInput
import com.example.core.model.ExportSettings
import com.example.core.model.SceneCatalog
import com.example.core.model.VisualMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin

/**
 * SINGLE UNIFIED OPENGL ES 3.0 RENDERER (Preview AND MP4 Export share this exact class).
 * Enforces Master Prompt B isolation:
 * - Strictly ONE active VisualUnit is mounted in GPU memory at any time via VisualModeRegistry.
 * - Switching scenes/modes disposes previous VBO/VAO/Shaders via clearGLResources() before mounting next.
 * - THREE_D mode runs Environment Skybox + Grounding Shadow + Active 3D Unit + Particles + Bloom/Vignette FBO.
 * - TWO_D mode bypasses 3D/skybox/bloom overhead and runs the isolated 2D Look in 1 draw call / 1 pass.
 * - GlResourceTracker monitors VBOs, VAOs, Shaders, Textures, FBOs, Draw Calls, and glGetError().
 */
class RenderFrameEngine(
    private val environmentManager: EnvironmentManager = EnvironmentManager(),
    private val postProcessor: PostProcessingPipeline = PostProcessingPipeline(),
    private val visualModeRegistry: VisualModeRegistry = VisualModeRegistry(),
    val resourceTracker: GlResourceTracker = GlResourceTracker()
) {
    private var particleProgram = 0
    private var quadProgram = 0
    private var quadVbo = 0
    private var particleVbo = 0

    private var particleVpLoc = UNINITIALIZED_UNIFORM_LOC
    private var particleColorLoc = UNINITIALIZED_UNIFORM_LOC
    private var quadModeLoc = UNINITIALIZED_UNIFORM_LOC

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val particleColorRgb = FloatArray(3)

    // Pre-allocated particle vertex buffer (max 1600 particles * 5 floats: x, y, z, size, lifeRatio)
    private val maxParticleCapacity = 1600
    private val particleFloats = FloatArray(maxParticleCapacity * 5)
    private val particleBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(maxParticleCapacity * 5 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    private var initialized = false

    fun initGl() {
        if (initialized) return
        resourceTracker.resetTracking()

        particleProgram = resourceTracker.createProgram(PARTICLE_VERTEX_SHADER, PARTICLE_FRAGMENT_SHADER, "Particles")
        quadProgram = resourceTracker.createProgram(QUAD_VERTEX_SHADER, QUAD_FRAGMENT_SHADER, "WatermarkQuad")
        particleVpLoc = UNINITIALIZED_UNIFORM_LOC
        particleColorLoc = UNINITIALIZED_UNIFORM_LOC
        quadModeLoc = UNINITIALIZED_UNIFORM_LOC

        environmentManager.initGl(resourceTracker)
        postProcessor.initGl(resourceTracker)

        val quadData = AsyncGeometryPrep.getOrBuild(AsyncGeometryPrep.KEY_FULLSCREEN_QUAD)
        quadVbo = resourceTracker.genAndUploadBuffer(quadData)

        particleVbo = resourceTracker.genDynamicBuffer()
        if (particleVbo != 0) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, maxParticleCapacity * 5 * 4, null, GLES30.GL_DYNAMIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        resourceTracker.checkGlError("RenderFrameEngine", "initGl")
        initialized = true
    }

    fun releaseGl() {
        visualModeRegistry.disposeActive(resourceTracker)
        environmentManager.releaseGl(resourceTracker)
        postProcessor.releaseGl(resourceTracker)
        if (!initialized) return

        resourceTracker.deleteProgram(particleProgram)
        resourceTracker.deleteProgram(quadProgram)
        resourceTracker.deleteBuffer(quadVbo)
        resourceTracker.deleteBuffer(particleVbo)
        particleProgram = 0
        quadProgram = 0
        quadVbo = 0
        particleVbo = 0
        particleVpLoc = UNINITIALIZED_UNIFORM_LOC
        particleColorLoc = UNINITIALIZED_UNIFORM_LOC
        quadModeLoc = UNINITIALIZED_UNIFORM_LOC
        resourceTracker.checkGlError("RenderFrameEngine", "releaseGl")
        initialized = false
    }

    fun renderFrame(
        input: RenderFrameInput,
        width: Int,
        height: Int,
        showWatermark: Boolean,
        context: Context? = null,
        exportSettings: ExportSettings? = null
    ) {
        if (!initialized) initGl()
        resourceTracker.beginFrame()

        val isExport = exportSettings != null
        val superRes = exportSettings?.superResolutionEnabled == true
        val opticalFlow = exportSettings?.opticalFlowEnabled == true

        val activeUnit = visualModeRegistry.ensureMounted(input.sceneId, resourceTracker, AsyncGeometryPrep)
        if (activeUnit is ContextAwareVisualUnit) {
            activeUnit.bindRenderContext(context)
        }
        if (activeUnit.mode == VisualMode.TWO_D) {
            renderIsolatedTwoDFrame(activeUnit, input, width, height, showWatermark, context, isExport, superRes, opticalFlow)
        } else {
            renderIsolatedThreeDFrame(activeUnit, input, width, height, showWatermark, context, isExport, superRes, opticalFlow)
        }
        resourceTracker.checkGlError("RenderFrameEngine", "renderFrame_${activeUnit.id}")
    }

    fun currentTelemetry(fps: Int): RenderTelemetrySnapshot =
        resourceTracker.toTelemetrySnapshot(fps, visualModeRegistry.activeUnit)

    private fun renderIsolatedTwoDFrame(
        activeUnit: VisualUnit,
        input: RenderFrameInput,
        width: Int,
        height: Int,
        showWatermark: Boolean,
        context: Context?,
        exactTimestampSync: Boolean,
        superResolutionEnabled: Boolean,
        opticalFlowEnabled: Boolean
    ) {
        val useProFbo = (superResolutionEnabled || opticalFlowEnabled) &&
            postProcessor.beginScenePass(width, height, resourceTracker)

        if (!useProFbo) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, maxOf(1, width), maxOf(1, height))
        }
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        // 1. Shared BackgroundSource + Dim + Effects pass
        val sceneIdx = SceneCatalog.find(input.sceneId).index
        environmentManager.drawBackdropPass(
            input = input,
            sceneIdx = sceneIdx,
            quadVbo = quadVbo,
            width = width,
            height = height,
            context = context,
            tracker = resourceTracker,
            exactTimestampSync = exactTimestampSync
        )

        // 2. Single active 2D Template / Art pass
        activeUnit.render(
            input = input,
            width = width,
            height = height,
            viewMatrix = viewMatrix,
            projMatrix = projMatrix,
            blendMode = input.sceneSnapshot.foregroundBlendMode,
            tracker = resourceTracker
        )

        if (useProFbo) {
            postProcessor.endSceneAndComposite(
                width = width,
                height = height,
                quadVbo = quadVbo,
                bloomIntensity = 0f,
                vignetteIntensity = 0f,
                energy = input.energy,
                flashPulse = input.flashPulse,
                tracker = resourceTracker,
                superResolutionEnabled = superResolutionEnabled,
                opticalFlowEnabled = opticalFlowEnabled
            )
        }

        if (showWatermark) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            drawBetaWatermarkPass(width, height)
        }
    }

    private fun renderIsolatedThreeDFrame(
        activeUnit: VisualUnit,
        input: RenderFrameInput,
        width: Int,
        height: Int,
        showWatermark: Boolean,
        context: Context?,
        exactTimestampSync: Boolean,
        superResolutionEnabled: Boolean,
        opticalFlowEnabled: Boolean
    ) {
        val usingFbo = postProcessor.beginScenePass(width, height, resourceTracker)
        if (!usingFbo) {
            GLES30.glViewport(0, 0, maxOf(1, width), maxOf(1, height))
            GLES30.glClearColor(0.02f, 0.02f, 0.04f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        }

        val sceneIdx = SceneCatalog.find(input.sceneId).index
        val aspect = width.toFloat() / maxOf(1, height).toFloat()
        val snapshot = input.sceneSnapshot

        // 1. Environment & Skybox Pass
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        environmentManager.drawBackdropPass(
            input = input,
            sceneIdx = sceneIdx,
            quadVbo = quadVbo,
            width = width,
            height = height,
            context = context,
            tracker = resourceTracker,
            exactTimestampSync = exactTimestampSync
        )

        // 2. Camera setup for active 3D VisualUnit + Grounding Shadow
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        val fov = 54f - input.cameraPunch * 6.5f
        Matrix.perspectiveM(projMatrix, 0, fov, aspect, 0.1f, 60f)

        val camJitterX = sin(input.t * 37f) * input.cameraPunch * 0.16f
        val camJitterY = cos(input.t * 43f) * input.cameraPunch * 0.16f + input.positionOffset * 0.4f
        val extraCamHeight = when (sceneIdx) {
            3 -> 1.35f
            9 -> 0.55f
            else -> 0f
        }
        Matrix.setLookAtM(
            viewMatrix, 0,
            camJitterX, camJitterY + extraCamHeight, 5.4f - input.cameraPunch * 0.55f,
            0f, if (sceneIdx == 9) -0.15f else 0f, -1f,
            0f, 1f, 0f
        )

        environmentManager.drawGroundingShadowPass(input, viewMatrix, projMatrix, resourceTracker)

        // 3. Isolated 3D VisualUnit render pass (STRICTLY ONLY the mounted preset)
        environmentManager.applyForegroundBlendMode(snapshot.foregroundBlendMode)
        activeUnit.render(
            input = input,
            width = width,
            height = height,
            viewMatrix = viewMatrix,
            projMatrix = projMatrix,
            blendMode = snapshot.foregroundBlendMode,
            tracker = resourceTracker
        )

        // 4. Deterministic Particles Pass (additive glow)
        GLES30.glDepthMask(false)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        drawParticlesPass(input, sceneIdx)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(true)

        // 5. Post-Processing Composite (Bloom + ACES Filmic Tone-Mapping + Vignette)
        val effectiveBloom = ((snapshot.bloomIntensity * 0.72f) + (input.bloom * 0.28f)).coerceIn(0f, 1f)
        if (usingFbo) {
            postProcessor.endSceneAndComposite(
                width = width,
                height = height,
                quadVbo = quadVbo,
                bloomIntensity = effectiveBloom,
                vignetteIntensity = snapshot.vignetteIntensity,
                energy = input.energy,
                flashPulse = input.flashPulse,
                tracker = resourceTracker,
                superResolutionEnabled = superResolutionEnabled,
                opticalFlowEnabled = opticalFlowEnabled
            )
        }

        // 6. Optional Free Beta Watermark Badge
        if (showWatermark) {
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            drawBetaWatermarkPass(width, height)
        }
    }

    private fun drawBetaWatermarkPass(width: Int, height: Int) {
        if (quadProgram == 0 || quadVbo == 0) return
        GLES30.glUseProgram(quadProgram)
        if (quadModeLoc == UNINITIALIZED_UNIFORM_LOC) {
            quadModeLoc = GLES30.glGetUniformLocation(quadProgram, "uMode")
        }
        if (quadModeLoc >= 0) GLES30.glUniform1i(quadModeLoc, 1)
        val marginX = 36
        val marginY = 36
        val badgeW = (width * 0.18f).toInt().coerceAtLeast(110)
        val badgeH = (height * 0.025f).toInt().coerceAtLeast(22)
        GLES30.glViewport(width - badgeW - marginX, marginY, badgeW, badgeH)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        resourceTracker.recordDrawCall(1)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
    }

    private fun drawParticlesPass(input: RenderFrameInput, sceneIdx: Int) {
        if (input.particles.isEmpty() || particleProgram == 0 || particleVbo == 0) return

        var count = 0
        val sizeScale = 10f * (0.7f + input.treble * 0.8f)
        for (p in input.particles) {
            if (p.life <= 0f) continue
            val idx = count * 5
            particleFloats[idx] = p.x
            particleFloats[idx + 1] = p.y
            particleFloats[idx + 2] = p.z
            particleFloats[idx + 3] = (p.size * sizeScale).coerceIn(2f, 26f)
            particleFloats[idx + 4] = (p.life / p.maxLife).coerceIn(0f, 1f)
            count++
            if (count >= maxParticleCapacity) break
        }
        if (count == 0) return

        particleBuffer.clear()
        particleBuffer.put(particleFloats, 0, count * 5)
        particleBuffer.flip()

        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)
        GLES30.glUseProgram(particleProgram)
        if (particleVpLoc == UNINITIALIZED_UNIFORM_LOC) {
            particleVpLoc = GLES30.glGetUniformLocation(particleProgram, "uVp")
            particleColorLoc = GLES30.glGetUniformLocation(particleProgram, "uColor")
        }
        if (particleVpLoc >= 0) GLES30.glUniformMatrix4fv(particleVpLoc, 1, false, mvpMatrix, 0)
        hsvToRgbInto(((sceneIdx * 0.13f + 0.15f + input.hueShift) % 1f), 0.75f, 1f, particleColorRgb)
        if (particleColorLoc >= 0) {
            GLES30.glUniform3f(particleColorLoc, particleColorRgb[0], particleColorRgb[1], particleColorRgb[2])
        }

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, particleVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * 5 * 4, particleBuffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, 20, 16)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, count)
        resourceTracker.recordDrawCall(1)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    companion object {
        private const val PARTICLE_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in float aSize;
            layout(location = 2) in float aLife;
            uniform mat4 uVp;
            out float vLife;
            void main() {
                vLife = aLife;
                gl_Position = uVp * vec4(aPos, 1.0);
                gl_PointSize = aSize;
            }
        """

        private const val PARTICLE_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            uniform vec3 uColor;
            in float vLife;
            out vec4 fragColor;
            void main() {
                vec2 c = gl_PointCoord - vec2(0.5);
                float d = dot(c, c);
                if (d > 0.25) discard;
                float alpha = (1.0 - d * 4.0) * vLife * 0.85;
                fragColor = vec4(uColor, alpha);
            }
        """

        private const val QUAD_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val QUAD_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform int uMode;
            out vec4 fragColor;
            void main() {
                if (uMode == 1) {
                    vec2 border = step(vec2(0.03, 0.08), vUv) * step(vec2(0.03, 0.08), 1.0 - vUv);
                    float box = border.x * border.y;
                    fragColor = vec4(mix(vec3(0.54, 0.48, 1.0), vec3(0.09, 0.09, 0.14), box), 0.72);
                    return;
                }
                fragColor = vec4(0.0, 0.0, 0.0, 1.0);
            }
        """
    }
}
