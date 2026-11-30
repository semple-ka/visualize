package com.example.platform.render

import android.opengl.GLES30
import kotlin.math.max

/**
 * Offscreen Framebuffer (FBO) Post-Processing Pipeline:
 * 1. Multi-tap dual-radius Bloom on bright emissive highlights
 * 2. Filmic highlight roll-off to avoid harsh clipping
 * 3. Smooth radial Vignette controlled by SceneRenderSnapshot.vignetteIntensity
 * 4. Pro Export Toggle: Super Resolution / Ultra HD (5-tap Unsharp Mask + micro-contrast)
 * 5. Pro Export Toggle: Optical Flow / Aliran Optik (motion-aware temporal frame blending FBO)
 *
 * All GPU allocations go exclusively through GlResourceTracker for zero-leak cleanup.
 */
class PostProcessingPipeline {

    private var postProgram = 0
    private var sceneFbo = 0
    private var sceneColorTex = 0
    private var sceneDepthRbo = 0
    private var fboWidth = 0
    private var fboHeight = 0

    // Optical Flow temporal blending resources (lazily allocated only when enabled)
    private var opticalFlowProgram = 0
    private var compositeTempFbo = 0
    private var compositeTempTex = 0
    private var prevHistoryTex = 0
    private var opticalW = 0
    private var opticalH = 0
    private var hasPrevHistory = false

    private var initialized = false

    private var postSceneTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var postTexelSizeLoc = UNINITIALIZED_UNIFORM_LOC
    private var postBloomLoc = UNINITIALIZED_UNIFORM_LOC
    private var postVignetteLoc = UNINITIALIZED_UNIFORM_LOC
    private var postEnergyLoc = UNINITIALIZED_UNIFORM_LOC
    private var postFlashLoc = UNINITIALIZED_UNIFORM_LOC
    private var postSuperResLoc = UNINITIALIZED_UNIFORM_LOC

    private var optCurrTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var optPrevTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var optTexelSizeLoc = UNINITIALIZED_UNIFORM_LOC
    private var optBlendEnabledLoc = UNINITIALIZED_UNIFORM_LOC

    fun initGl(tracker: GlResourceTracker) {
        if (initialized) return
        postProgram = tracker.createProgram(POST_VERTEX_SHADER, POST_FRAGMENT_SHADER, "PostProcess")
        resetPostUniforms()
        resetOpticalFlowUniforms()
        initialized = true
    }

    private fun resetPostUniforms() {
        postSceneTexLoc = UNINITIALIZED_UNIFORM_LOC
        postTexelSizeLoc = UNINITIALIZED_UNIFORM_LOC
        postBloomLoc = UNINITIALIZED_UNIFORM_LOC
        postVignetteLoc = UNINITIALIZED_UNIFORM_LOC
        postEnergyLoc = UNINITIALIZED_UNIFORM_LOC
        postFlashLoc = UNINITIALIZED_UNIFORM_LOC
        postSuperResLoc = UNINITIALIZED_UNIFORM_LOC
    }

    private fun resetOpticalFlowUniforms() {
        optCurrTexLoc = UNINITIALIZED_UNIFORM_LOC
        optPrevTexLoc = UNINITIALIZED_UNIFORM_LOC
        optTexelSizeLoc = UNINITIALIZED_UNIFORM_LOC
        optBlendEnabledLoc = UNINITIALIZED_UNIFORM_LOC
    }

    fun resetTemporalHistory() {
        hasPrevHistory = false
    }

    fun beginScenePass(width: Int, height: Int, tracker: GlResourceTracker): Boolean {
        if (!initialized || postProgram == 0) return false
        val safeW = max(1, width)
        val safeH = max(1, height)
        if (!ensureFramebuffer(safeW, safeH, tracker)) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return false
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
        GLES30.glViewport(0, 0, safeW, safeH)
        GLES30.glClearColor(0.02f, 0.02f, 0.04f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        return true
    }

    fun endSceneAndComposite(
        width: Int,
        height: Int,
        quadVbo: Int,
        bloomIntensity: Float,
        vignetteIntensity: Float,
        energy: Float,
        flashPulse: Float,
        tracker: GlResourceTracker? = null,
        superResolutionEnabled: Boolean = false,
        opticalFlowEnabled: Boolean = false
    ) {
        val safeW = max(1, width)
        val safeH = max(1, height)
        if (!initialized || postProgram == 0 || sceneColorTex == 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return
        }

        val useOptical = opticalFlowEnabled && tracker != null && ensureOpticalFlowBuffers(safeW, safeH, tracker)
        if (!opticalFlowEnabled && tracker != null && (compositeTempFbo != 0 || opticalFlowProgram != 0)) {
            deleteOpticalFlowBuffers(tracker)
        }

        val compositeTargetFbo = if (useOptical) compositeTempFbo else 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, compositeTargetFbo)
        GLES30.glViewport(0, 0, safeW, safeH)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        GLES30.glUseProgram(postProgram)
        if (postSceneTexLoc == UNINITIALIZED_UNIFORM_LOC) {
            postSceneTexLoc = GLES30.glGetUniformLocation(postProgram, "uSceneTex")
            postTexelSizeLoc = GLES30.glGetUniformLocation(postProgram, "uTexelSize")
            postBloomLoc = GLES30.glGetUniformLocation(postProgram, "uBloomIntensity")
            postVignetteLoc = GLES30.glGetUniformLocation(postProgram, "uVignetteIntensity")
            postEnergyLoc = GLES30.glGetUniformLocation(postProgram, "uEnergy")
            postFlashLoc = GLES30.glGetUniformLocation(postProgram, "uFlash")
            postSuperResLoc = GLES30.glGetUniformLocation(postProgram, "uSuperResStrength")
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex)
        if (postSceneTexLoc >= 0) GLES30.glUniform1i(postSceneTexLoc, 0)
        if (postTexelSizeLoc >= 0) GLES30.glUniform2f(postTexelSizeLoc, 1f / safeW.toFloat(), 1f / safeH.toFloat())
        if (postBloomLoc >= 0) GLES30.glUniform1f(postBloomLoc, bloomIntensity.coerceIn(0f, 1f))
        if (postVignetteLoc >= 0) GLES30.glUniform1f(postVignetteLoc, vignetteIntensity.coerceIn(0f, 1f))
        if (postEnergyLoc >= 0) GLES30.glUniform1f(postEnergyLoc, energy.coerceIn(0f, 1f))
        if (postFlashLoc >= 0) GLES30.glUniform1f(postFlashLoc, flashPulse.coerceIn(0f, 1f))
        if (postSuperResLoc >= 0) {
            GLES30.glUniform1f(postSuperResLoc, if (superResolutionEnabled) 0.72f else 0.0f)
        }

        drawQuad(quadVbo, tracker)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (useOptical) {
            runOpticalFlowBlendToScreen(safeW, safeH, quadVbo, requireNotNull(tracker))
        }

        GLES30.glEnable(GLES30.GL_BLEND)
    }

    private fun runOpticalFlowBlendToScreen(
        width: Int,
        height: Int,
        quadVbo: Int,
        tracker: GlResourceTracker
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)

        GLES30.glUseProgram(opticalFlowProgram)
        if (optCurrTexLoc == UNINITIALIZED_UNIFORM_LOC) {
            optCurrTexLoc = GLES30.glGetUniformLocation(opticalFlowProgram, "uCurrentTex")
            optPrevTexLoc = GLES30.glGetUniformLocation(opticalFlowProgram, "uPrevTex")
            optTexelSizeLoc = GLES30.glGetUniformLocation(opticalFlowProgram, "uTexelSize")
            optBlendEnabledLoc = GLES30.glGetUniformLocation(opticalFlowProgram, "uBlendEnabled")
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, compositeTempTex)
        if (optCurrTexLoc >= 0) GLES30.glUniform1i(optCurrTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (hasPrevHistory) prevHistoryTex else compositeTempTex)
        if (optPrevTexLoc >= 0) GLES30.glUniform1i(optPrevTexLoc, 1)
        if (optTexelSizeLoc >= 0) GLES30.glUniform2f(optTexelSizeLoc, 1f / width.toFloat(), 1f / height.toFloat())
        if (optBlendEnabledLoc >= 0) GLES30.glUniform1f(optBlendEnabledLoc, if (hasPrevHistory) 1.0f else 0.0f)

        drawQuad(quadVbo, tracker)

        // Update previous-frame history texture cleanly from compositeTempFbo via glCopyTexSubImage2D
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, compositeTempFbo)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prevHistoryTex)
        GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        hasPrevHistory = true
    }

    private fun drawQuad(quadVbo: Int, tracker: GlResourceTracker?) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        tracker?.recordDrawCall(1)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun releaseGl(tracker: GlResourceTracker) {
        deleteFramebuffer(tracker)
        deleteOpticalFlowBuffers(tracker)
        if (postProgram != 0) {
            tracker.deleteProgram(postProgram)
            postProgram = 0
        }
        resetPostUniforms()
        initialized = false
    }

    private fun ensureFramebuffer(width: Int, height: Int, tracker: GlResourceTracker): Boolean {
        if (sceneFbo != 0 && fboWidth == width && fboHeight == height) {
            return true
        }
        deleteFramebuffer(tracker)

        sceneFbo = tracker.genFramebuffer()
        sceneColorTex = allocateRgbaTexture(width, height, tracker)

        sceneDepthRbo = tracker.genRenderbuffer()
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, sceneDepthRbo)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, width, height)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            sceneColorTex,
            0
        )
        GLES30.glFramebufferRenderbuffer(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_DEPTH_ATTACHMENT,
            GLES30.GL_RENDERBUFFER,
            sceneDepthRbo
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        return if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            fboWidth = width
            fboHeight = height
            true
        } else {
            android.util.Log.w("PostProcessingPipeline", "FBO incomplete status=$status, falling back to direct pass")
            deleteFramebuffer(tracker)
            false
        }
    }

    private fun ensureOpticalFlowBuffers(width: Int, height: Int, tracker: GlResourceTracker): Boolean {
        if (opticalFlowProgram == 0) {
            opticalFlowProgram = tracker.createProgram(
                POST_VERTEX_SHADER,
                OPTICAL_FLOW_FRAGMENT_SHADER,
                "OpticalFlowBlend"
            )
            if (opticalFlowProgram == 0) return false
        }
        if (compositeTempFbo != 0 && opticalW == width && opticalH == height) {
            return true
        }
        deleteOpticalFlowTexturesAndFbo(tracker)

        compositeTempFbo = tracker.genFramebuffer()
        compositeTempTex = allocateRgbaTexture(width, height, tracker)
        prevHistoryTex = allocateRgbaTexture(width, height, tracker)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, compositeTempFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            compositeTempTex,
            0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        return if (status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            opticalW = width
            opticalH = height
            hasPrevHistory = false
            true
        } else {
            deleteOpticalFlowBuffers(tracker)
            false
        }
    }

    private fun allocateRgbaTexture(width: Int, height: Int, tracker: GlResourceTracker): Int {
        val tex = tracker.genTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun deleteFramebuffer(tracker: GlResourceTracker) {
        if (sceneFbo != 0) {
            tracker.deleteFramebuffer(sceneFbo)
            sceneFbo = 0
        }
        if (sceneColorTex != 0) {
            tracker.deleteTexture(sceneColorTex)
            sceneColorTex = 0
        }
        if (sceneDepthRbo != 0) {
            tracker.deleteRenderbuffer(sceneDepthRbo)
            sceneDepthRbo = 0
        }
        fboWidth = 0
        fboHeight = 0
    }

    private fun deleteOpticalFlowTexturesAndFbo(tracker: GlResourceTracker) {
        if (compositeTempFbo != 0) {
            tracker.deleteFramebuffer(compositeTempFbo)
            compositeTempFbo = 0
        }
        if (compositeTempTex != 0) {
            tracker.deleteTexture(compositeTempTex)
            compositeTempTex = 0
        }
        if (prevHistoryTex != 0) {
            tracker.deleteTexture(prevHistoryTex)
            prevHistoryTex = 0
        }
        opticalW = 0
        opticalH = 0
        hasPrevHistory = false
    }

    private fun deleteOpticalFlowBuffers(tracker: GlResourceTracker) {
        deleteOpticalFlowTexturesAndFbo(tracker)
        if (opticalFlowProgram != 0) {
            tracker.deleteProgram(opticalFlowProgram)
            opticalFlowProgram = 0
        }
        resetOpticalFlowUniforms()
    }

    companion object {
        private const val POST_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val POST_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vUv;
            uniform sampler2D uSceneTex;
            uniform vec2 uTexelSize;
            uniform float uBloomIntensity;
            uniform float uVignetteIntensity;
            uniform float uEnergy;
            uniform float uFlash;
            uniform float uSuperResStrength;
            out vec4 fragColor;

            vec3 extractBright(vec3 c, float threshold) {
                float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                float factor = smoothstep(threshold, threshold + 0.32, luma);
                return c * factor;
            }

            vec3 acesFilmicToneMap(vec3 x) {
                float a = 2.51;
                float b = 0.03;
                float c = 2.43;
                float d = 0.59;
                float e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            void main() {
                vec3 base = texture(uSceneTex, vUv).rgb;

                // Super Resolution / Ultra HD pass (edge-aware 5-tap Unsharp Mask + micro-contrast)
                if (uSuperResStrength > 0.01) {
                    vec3 n = texture(uSceneTex, clamp(vUv + vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
                    vec3 s = texture(uSceneTex, clamp(vUv - vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
                    vec3 e = texture(uSceneTex, clamp(vUv + vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
                    vec3 w = texture(uSceneTex, clamp(vUv - vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
                    vec3 localAvg = (n + s + e + w) * 0.25;
                    vec3 detail = clamp(base - localAvg, vec3(-0.22), vec3(0.22));
                    base = clamp(base + detail * uSuperResStrength, 0.0, 1.0);
                    // Gentle S-curve micro-contrast boost
                    base = mix(base, smoothstep(0.0, 1.0, base), 0.14 * uSuperResStrength);
                }

                vec3 bloomAccum = vec3(0.0);
                if (uBloomIntensity > 0.01) {
                    float threshold = mix(0.68, 0.36, uBloomIntensity);
                    vec2 r1 = uTexelSize * 3.5;
                    vec2 r2 = uTexelSize * 8.5;

                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2( r1.x,  0.0), 0.0, 1.0)).rgb, threshold) * 0.14;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2(-r1.x,  0.0), 0.0, 1.0)).rgb, threshold) * 0.14;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2( 0.0,  r1.y), 0.0, 1.0)).rgb, threshold) * 0.14;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2( 0.0, -r1.y), 0.0, 1.0)).rgb, threshold) * 0.14;

                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2( r2.x,  r2.y), 0.0, 1.0)).rgb, threshold) * 0.11;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2(-r2.x,  r2.y), 0.0, 1.0)).rgb, threshold) * 0.11;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2( r2.x, -r2.y), 0.0, 1.0)).rgb, threshold) * 0.11;
                    bloomAccum += extractBright(texture(uSceneTex, clamp(vUv + vec2(-r2.x, -r2.y), 0.0, 1.0)).rgb, threshold) * 0.11;

                    float bloomGain = uBloomIntensity * (0.78 + uEnergy * 0.45 + uFlash * 0.20);
                    base += bloomAccum * bloomGain;
                }

                vec3 graded = mix(base, acesFilmicToneMap(base * 1.12), 0.52);

                vec2 centered = (vUv - vec2(0.5)) * vec2(1.05, 1.0);
                float dist = length(centered) * 1.4142;
                float vigMask = smoothstep(0.38, 1.05, dist);
                float vigFactor = 1.0 - vigMask * (uVignetteIntensity * 0.78);
                graded *= clamp(vigFactor, 0.18, 1.0);

                fragColor = vec4(graded, 1.0);
            }
        """

        private const val OPTICAL_FLOW_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vUv;
            uniform sampler2D uCurrentTex;
            uniform sampler2D uPrevTex;
            uniform vec2 uTexelSize;
            uniform float uBlendEnabled;
            out vec4 fragColor;

            void main() {
                vec3 curr = texture(uCurrentTex, vUv).rgb;
                if (uBlendEnabled < 0.5) {
                    fragColor = vec4(curr, 1.0);
                    return;
                }
                // Neighborhood motion-weighted temporal blend to smooth low-FPS jumps without heavy ghosting
                vec3 prevCenter = texture(uPrevTex, vUv).rgb;
                vec3 prevX = texture(uPrevTex, clamp(vUv + vec2(uTexelSize.x * 1.5, 0.0), 0.0, 1.0)).rgb;
                vec3 prevY = texture(uPrevTex, clamp(vUv + vec2(0.0, uTexelSize.y * 1.5), 0.0, 1.0)).rgb;
                vec3 prevSmooth = prevCenter * 0.5 + (prevX + prevY) * 0.25;

                float diff = length(curr - prevCenter);
                // Mild blend across moderate motion, preserves crispness on static areas & hard cuts
                float blendWeight = smoothstep(0.03, 0.25, diff) * (1.0 - smoothstep(0.55, 0.90, diff)) * 0.36;
                vec3 outColor = mix(curr, prevSmooth, blendWeight);
                fragColor = vec4(outColor, 1.0);
            }
        """
    }
}
