package com.example.platform.render

import android.content.Context
import android.opengl.GLES30
import android.opengl.Matrix
import com.example.core.engine.RenderFrameInput
import com.example.core.model.BackdropMode
import com.example.core.model.CoverFitMode
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.VisualMode

/**
 * Manages the shared Environment & Backdrop pass for BOTH 2D and 3D scenes:
 * - Procedural Wayang Gunungan Silhouettes + Atmospheric Fog
 * - Curated Defaults: Vivid Aerial Ocean Waves, Two-Stop Gradient, Solid Color
 * - User-uploaded Custom GL_TEXTURE_2D Media (Image, Animated GIF, Video)
 * - Fused Single-Pass Shader FX: Blur (0-8px), Brightness, Contrast, Saturation, B&W, Negative, Dim (0-80% & 45% Picker Dim)
 * - 3D-to-2D Grounding Drop Shadows & Foreground Blending modes.
 */
class EnvironmentManager(
    private val textureLoader: GlTextureLoader = GlTextureLoader()
) {
    private var envProgram = 0
    private var shadowProgram = 0
    private var shadowVbo = 0
    private val shadowModel = FloatArray(16)
    private val shadowTemp = FloatArray(16)
    private val shadowMvp = FloatArray(16)
    private var initialized = false

    private var envTimeLoc = UNINITIALIZED_UNIFORM_LOC
    private var envHueLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBassLoc = UNINITIALIZED_UNIFORM_LOC
    private var envEnergyLoc = UNINITIALIZED_UNIFORM_LOC
    private var envFlashLoc = UNINITIALIZED_UNIFORM_LOC
    private var envFogDensityLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBackdropOpacityLoc = UNINITIALIZED_UNIFORM_LOC
    private var envViewAspectLoc = UNINITIALIZED_UNIFORM_LOC
    private var envTexAspectLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBackdropModeLoc = UNINITIALIZED_UNIFORM_LOC
    private var envIsGununganSceneLoc = UNINITIALIZED_UNIFORM_LOC
    private var envIsTwoDLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBackdropTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var envTexSizeLoc = UNINITIALIZED_UNIFORM_LOC
    private var envMediaContainLoc = UNINITIALIZED_UNIFORM_LOC
    private var envDimLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBwLoc = UNINITIALIZED_UNIFORM_LOC
    private var envNegLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBrightnessLoc = UNINITIALIZED_UNIFORM_LOC
    private var envContrastLoc = UNINITIALIZED_UNIFORM_LOC
    private var envSaturationLoc = UNINITIALIZED_UNIFORM_LOC
    private var envBlurPxLoc = UNINITIALIZED_UNIFORM_LOC
    private var envSolidColorLoc = UNINITIALIZED_UNIFORM_LOC
    private var envGradTopLoc = UNINITIALIZED_UNIFORM_LOC
    private var envGradBotLoc = UNINITIALIZED_UNIFORM_LOC

    private var shadowMvpLoc = UNINITIALIZED_UNIFORM_LOC
    private var shadowStrengthLoc = UNINITIALIZED_UNIFORM_LOC
    private var shadowBassLoc = UNINITIALIZED_UNIFORM_LOC

    fun initGl(tracker: GlResourceTracker) {
        if (initialized) return
        envProgram = tracker.createProgram(ENV_VERTEX_SHADER, ENV_FRAGMENT_SHADER, "EnvironmentEnv")
        shadowProgram = tracker.createProgram(SHADOW_VERTEX_SHADER, SHADOW_FRAGMENT_SHADER, "EnvironmentShadow")

        val shadowQuad = floatArrayOf(
            -1f, 0f, -1f, 0f, 0f,
             1f, 0f, -1f, 1f, 0f,
            -1f, 0f,  1f, 0f, 1f,
             1f, 0f,  1f, 1f, 1f
        )
        shadowVbo = tracker.genAndUploadBuffer(shadowQuad)
        resetUniformCaches()
        initialized = true
    }

    fun releaseGl(tracker: GlResourceTracker) {
        textureLoader.releaseGl(tracker)
        if (!initialized) return
        tracker.deleteProgram(envProgram)
        tracker.deleteProgram(shadowProgram)
        tracker.deleteBuffer(shadowVbo)
        envProgram = 0
        shadowProgram = 0
        shadowVbo = 0
        resetUniformCaches()
        initialized = false
    }

    private fun resetUniformCaches() {
        envTimeLoc = UNINITIALIZED_UNIFORM_LOC
        envHueLoc = UNINITIALIZED_UNIFORM_LOC
        envBassLoc = UNINITIALIZED_UNIFORM_LOC
        envEnergyLoc = UNINITIALIZED_UNIFORM_LOC
        envFlashLoc = UNINITIALIZED_UNIFORM_LOC
        envFogDensityLoc = UNINITIALIZED_UNIFORM_LOC
        envBackdropOpacityLoc = UNINITIALIZED_UNIFORM_LOC
        envViewAspectLoc = UNINITIALIZED_UNIFORM_LOC
        envTexAspectLoc = UNINITIALIZED_UNIFORM_LOC
        envBackdropModeLoc = UNINITIALIZED_UNIFORM_LOC
        envIsGununganSceneLoc = UNINITIALIZED_UNIFORM_LOC
        envIsTwoDLoc = UNINITIALIZED_UNIFORM_LOC
        envBackdropTexLoc = UNINITIALIZED_UNIFORM_LOC
        envTexSizeLoc = UNINITIALIZED_UNIFORM_LOC
        envMediaContainLoc = UNINITIALIZED_UNIFORM_LOC
        envDimLoc = UNINITIALIZED_UNIFORM_LOC
        envBwLoc = UNINITIALIZED_UNIFORM_LOC
        envNegLoc = UNINITIALIZED_UNIFORM_LOC
        envBrightnessLoc = UNINITIALIZED_UNIFORM_LOC
        envContrastLoc = UNINITIALIZED_UNIFORM_LOC
        envSaturationLoc = UNINITIALIZED_UNIFORM_LOC
        envBlurPxLoc = UNINITIALIZED_UNIFORM_LOC
        envSolidColorLoc = UNINITIALIZED_UNIFORM_LOC
        envGradTopLoc = UNINITIALIZED_UNIFORM_LOC
        envGradBotLoc = UNINITIALIZED_UNIFORM_LOC
        shadowMvpLoc = UNINITIALIZED_UNIFORM_LOC
        shadowStrengthLoc = UNINITIALIZED_UNIFORM_LOC
        shadowBassLoc = UNINITIALIZED_UNIFORM_LOC
    }

    fun drawBackdropPass(
        input: RenderFrameInput,
        sceneIdx: Int,
        quadVbo: Int,
        width: Int,
        height: Int,
        context: Context?,
        tracker: GlResourceTracker? = null,
        exactTimestampSync: Boolean = false
    ) {
        if (!initialized || envProgram == 0) return

        val snapshot = input.sceneSnapshot
        val fx = snapshot.backdropEffects
        val isTwoD = snapshot.visualMode == VisualMode.TWO_D

        val boundTex = if (snapshot.backdropMode.isCustomMedia) {
            textureLoader.ensureBackdropTexture(
                snapshot = snapshot,
                context = context,
                tracker = tracker,
                timeSec = input.t,
                exactTimestampSync = exactTimestampSync
            )
        } else {
            null
        }

        val effectiveModeInt = when {
            boundTex != null -> 4 // Custom texture (Image / GIF / Video)
            snapshot.backdropMode == BackdropMode.DEFAULT_OCEAN -> 1
            snapshot.backdropMode == BackdropMode.DEFAULT_GRADIENT -> 2
            snapshot.backdropMode == BackdropMode.DEFAULT_SOLID -> 3
            snapshot.backdropMode == BackdropMode.PROCEDURAL_GUNUNGAN -> if (isTwoD) 1 else 0
            else -> if (isTwoD) 1 else 0
        }

        val viewAspect = width.toFloat() / maxOf(1, height).toFloat()

        GLES30.glUseProgram(envProgram)
        if (envTimeLoc == UNINITIALIZED_UNIFORM_LOC) {
            envTimeLoc = GLES30.glGetUniformLocation(envProgram, "uTime")
            envHueLoc = GLES30.glGetUniformLocation(envProgram, "uHue")
            envBassLoc = GLES30.glGetUniformLocation(envProgram, "uBass")
            envEnergyLoc = GLES30.glGetUniformLocation(envProgram, "uEnergy")
            envFlashLoc = GLES30.glGetUniformLocation(envProgram, "uFlash")
            envFogDensityLoc = GLES30.glGetUniformLocation(envProgram, "uFogDensity")
            envBackdropOpacityLoc = GLES30.glGetUniformLocation(envProgram, "uBackdropOpacity")
            envViewAspectLoc = GLES30.glGetUniformLocation(envProgram, "uViewAspect")
            envTexAspectLoc = GLES30.glGetUniformLocation(envProgram, "uTexAspect")
            envBackdropModeLoc = GLES30.glGetUniformLocation(envProgram, "uBackdropMode")
            envIsGununganSceneLoc = GLES30.glGetUniformLocation(envProgram, "uIsGununganScene")
            envIsTwoDLoc = GLES30.glGetUniformLocation(envProgram, "uIsTwoD")
            envBackdropTexLoc = GLES30.glGetUniformLocation(envProgram, "uBackdropTex")
            envTexSizeLoc = GLES30.glGetUniformLocation(envProgram, "uResolution")
            envMediaContainLoc = GLES30.glGetUniformLocation(envProgram, "uMediaContain")
            envDimLoc = GLES30.glGetUniformLocation(envProgram, "uDimFraction")
            envBwLoc = GLES30.glGetUniformLocation(envProgram, "uBlackAndWhite")
            envNegLoc = GLES30.glGetUniformLocation(envProgram, "uNegative")
            envBrightnessLoc = GLES30.glGetUniformLocation(envProgram, "uBrightness")
            envContrastLoc = GLES30.glGetUniformLocation(envProgram, "uContrast")
            envSaturationLoc = GLES30.glGetUniformLocation(envProgram, "uSaturation")
            envBlurPxLoc = GLES30.glGetUniformLocation(envProgram, "uBlurPx")
            envSolidColorLoc = GLES30.glGetUniformLocation(envProgram, "uSolidColor")
            envGradTopLoc = GLES30.glGetUniformLocation(envProgram, "uGradTop")
            envGradBotLoc = GLES30.glGetUniformLocation(envProgram, "uGradBot")
        }

        val baseHue = (sceneIdx * 0.13f + input.hueShift) % 1f
        val effectiveDim = if (input.pickerActive) {
            maxOf(fx.dimFraction.coerceIn(0f, 0.80f), 0.45f)
        } else {
            fx.dimFraction.coerceIn(0f, 0.80f)
        }

        if (envTimeLoc >= 0) GLES30.glUniform1f(envTimeLoc, input.t)
        if (envHueLoc >= 0) GLES30.glUniform1f(envHueLoc, baseHue)
        if (envBassLoc >= 0) GLES30.glUniform1f(envBassLoc, input.bass)
        if (envEnergyLoc >= 0) GLES30.glUniform1f(envEnergyLoc, input.energy)
        if (envFlashLoc >= 0) GLES30.glUniform1f(envFlashLoc, if (isTwoD) 0f else input.flashPulse)
        if (envFogDensityLoc >= 0) GLES30.glUniform1f(envFogDensityLoc, if (isTwoD) 0f else snapshot.fogDensity.coerceIn(0f, 1f))
        if (envBackdropOpacityLoc >= 0) GLES30.glUniform1f(envBackdropOpacityLoc, snapshot.backdropOpacity.coerceIn(0f, 1f))
        if (envViewAspectLoc >= 0) GLES30.glUniform1f(envViewAspectLoc, viewAspect)
        if (envTexAspectLoc >= 0) GLES30.glUniform1f(envTexAspectLoc, boundTex?.aspectRatio ?: viewAspect)
        if (envBackdropModeLoc >= 0) GLES30.glUniform1i(envBackdropModeLoc, effectiveModeInt)
        if (envIsGununganSceneLoc >= 0) GLES30.glUniform1i(envIsGununganSceneLoc, if (input.sceneId == "gunungan_horizon") 1 else 0)
        if (envIsTwoDLoc >= 0) GLES30.glUniform1i(envIsTwoDLoc, if (isTwoD) 1 else 0)
        if (envTexSizeLoc >= 0) GLES30.glUniform2f(envTexSizeLoc, maxOf(1, width).toFloat(), maxOf(1, height).toFloat())
        if (envMediaContainLoc >= 0) GLES30.glUniform1i(envMediaContainLoc, if (fx.customMediaFit == CoverFitMode.CONTAIN) 1 else 0)
        if (envDimLoc >= 0) GLES30.glUniform1f(envDimLoc, effectiveDim)
        if (envBwLoc >= 0) GLES30.glUniform1i(envBwLoc, if (fx.blackAndWhite) 1 else 0)
        if (envNegLoc >= 0) GLES30.glUniform1i(envNegLoc, if (fx.negative) 1 else 0)
        if (envBrightnessLoc >= 0) GLES30.glUniform1f(envBrightnessLoc, fx.brightness.coerceIn(-0.5f, 0.5f))
        if (envContrastLoc >= 0) GLES30.glUniform1f(envContrastLoc, fx.contrast.coerceIn(0.4f, 2.0f))
        if (envSaturationLoc >= 0) GLES30.glUniform1f(envSaturationLoc, fx.saturation.coerceIn(0f, 2.0f))
        if (envBlurPxLoc >= 0) GLES30.glUniform1f(envBlurPxLoc, fx.blurPx.coerceIn(0f, 8f))

        if (envSolidColorLoc >= 0) setRgbUniformFromHex(envSolidColorLoc, fx.solidColorHex)
        if (envGradTopLoc >= 0) setRgbUniformFromHex(envGradTopLoc, fx.gradientTopHex)
        if (envGradBotLoc >= 0) setRgbUniformFromHex(envGradBotLoc, fx.gradientBottomHex)

        if (boundTex != null) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boundTex.textureId)
            if (envBackdropTexLoc >= 0) GLES30.glUniform1i(envBackdropTexLoc, 0)
        }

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
        if (boundTex != null) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private fun setRgbUniformFromHex(loc: Int, hex: Long) {
        val r = ((hex shr 16) and 0xFFL).toFloat() / 255f
        val g = ((hex shr 8) and 0xFFL).toFloat() / 255f
        val b = (hex and 0xFFL).toFloat() / 255f
        GLES30.glUniform3f(loc, r, g, b)
    }

    /**
     * Renders a soft grounding contact shadow + subtle radial horizon halo underneath 3D objects
     * so 3D geometry anchors naturally onto 2D custom backdrops and procedural terrain.
     */
    fun drawGroundingShadowPass(
        input: RenderFrameInput,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        tracker: GlResourceTracker? = null
    ) {
        if (!initialized || shadowProgram == 0) return
        val snapshot = input.sceneSnapshot
        val strength = when (snapshot.foregroundBlendMode) {
            ForegroundBlendMode.GROUNDED_SHADOW -> snapshot.dropShadowStrength.coerceIn(0f, 1f)
            ForegroundBlendMode.ALPHA_BLEND -> (snapshot.dropShadowStrength * 0.35f).coerceIn(0f, 1f)
            ForegroundBlendMode.ADDITIVE_GLOW -> 0f
        }
        if (strength <= 0.02f) return

        Matrix.setIdentityM(shadowModel, 0)
        val radius = (1.65f + input.bass * 0.45f) * input.scale.coerceIn(0.6f, 2.0f)
        Matrix.translateM(shadowModel, 0, 0f, -1.32f, -0.45f)
        Matrix.scaleM(shadowModel, 0, radius, 1f, radius * 0.65f)

        Matrix.multiplyMM(shadowTemp, 0, viewMatrix, 0, shadowModel, 0)
        Matrix.multiplyMM(shadowMvp, 0, projMatrix, 0, shadowTemp, 0)

        GLES30.glDepthMask(false)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(shadowProgram)
        if (shadowMvpLoc == UNINITIALIZED_UNIFORM_LOC) {
            shadowMvpLoc = GLES30.glGetUniformLocation(shadowProgram, "uMvp")
            shadowStrengthLoc = GLES30.glGetUniformLocation(shadowProgram, "uStrength")
            shadowBassLoc = GLES30.glGetUniformLocation(shadowProgram, "uBass")
        }
        if (shadowMvpLoc >= 0) GLES30.glUniformMatrix4fv(shadowMvpLoc, 1, false, shadowMvp, 0)
        if (shadowStrengthLoc >= 0) GLES30.glUniform1f(shadowStrengthLoc, strength)
        if (shadowBassLoc >= 0) GLES30.glUniform1f(shadowBassLoc, input.bass)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, shadowVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        tracker?.recordDrawCall(1)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glDepthMask(true)
    }

    fun applyForegroundBlendMode(mode: ForegroundBlendMode) {
        when (mode) {
            ForegroundBlendMode.GROUNDED_SHADOW,
            ForegroundBlendMode.ALPHA_BLEND -> GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            ForegroundBlendMode.ADDITIVE_GLOW -> GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        }
    }

    companion object {
        private const val ENV_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val ENV_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            in vec2 vUv;
            uniform sampler2D uBackdropTex;
            uniform float uTime;
            uniform float uHue;
            uniform float uBass;
            uniform float uEnergy;
            uniform float uFlash;
            uniform float uFogDensity;
            uniform float uBackdropOpacity;
            uniform float uViewAspect;
            uniform float uTexAspect;
            uniform int uBackdropMode;
            uniform int uIsGununganScene;
            uniform int uIsTwoD;
            uniform vec2 uResolution;
            uniform int uMediaContain;
            uniform float uDimFraction;
            uniform int uBlackAndWhite;
            uniform int uNegative;
            uniform float uBrightness;
            uniform float uContrast;
            uniform float uSaturation;
            uniform float uBlurPx;
            uniform vec3 uSolidColor;
            uniform vec3 uGradTop;
            uniform vec3 uGradBot;
            out vec4 fragColor;

            vec3 hsv2rgb(vec3 c) {
                vec4 K = vec4(1.0, 2.0/3.0, 1.0/3.0, 3.0);
                vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
                return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
            }

            float mountainHeight(float x, float seed, float freq, float amp) {
                float n1 = sin(x * freq + seed);
                float n2 = 0.5 * sin(x * freq * 2.17 + seed * 1.7);
                float n3 = 0.25 * cos(x * freq * 4.31 - seed * 0.9);
                return (n1 + n2 + n3) * amp;
            }

            float gununganMask(vec2 uv, float bassLift) {
                float dx = abs(uv.x - 0.5) * 2.4;
                float baseY = 0.20;
                float peakY = 0.62 + bassLift * 0.05;
                if (uv.y < baseY || uv.y > peakY) return 0.0;
                float normY = (uv.y - baseY) / (peakY - baseY);
                float widthProfile = (1.0 - pow(normY, 1.35)) * (0.42 + 0.08 * sin(normY * 14.0));
                return smoothstep(widthProfile + 0.015, widthProfile - 0.015, dx);
            }

            vec3 renderProceduralGunungan(vec2 uv) {
                vec3 zenith = mix(vec3(0.03, 0.04, 0.10), hsv2rgb(vec3(fract(uHue + 0.65), 0.58, 0.14)), 0.55);
                vec3 horizonGlow = mix(vec3(0.88, 0.42, 0.14), hsv2rgb(vec3(fract(uHue + 0.08), 0.78, 0.45)), 0.45);
                horizonGlow *= (0.45 + uBass * 0.55 + uEnergy * 0.25);

                float skyMix = pow(clamp(1.0 - uv.y, 0.0, 1.0), 1.85);
                vec3 col = mix(zenith, horizonGlow, skyMix);

                vec2 auraCenter = vec2(0.5, 0.42 + uBass * 0.02);
                vec2 auraDelta = vec2((uv.x - auraCenter.x) * uViewAspect, uv.y - auraCenter.y);
                float auraDist = length(auraDelta);
                float sunAura = exp(-auraDist * (3.8 - uBass * 1.1));
                col += vec3(1.0, 0.66, 0.24) * sunAura * (0.42 + uBass * 0.50);

                float starCell = fract(sin(dot(floor(uv * vec2(120.0, 180.0)), vec2(12.9898, 78.233))) * 43758.5453);
                float starFade = smoothstep(0.55, 0.92, uv.y);
                if (starCell > 0.994) {
                    float twinkle = 0.5 + 0.5 * sin(uTime * 3.0 + starCell * 60.0);
                    col += vec3(0.85, 0.90, 1.0) * twinkle * starFade * 0.55;
                }

                float drift = uTime * 0.04;
                float r1 = 0.43 + mountainHeight(uv.x * 3.2 + drift * 0.3, 1.1, 2.2, 0.075);
                float r2 = 0.34 + mountainHeight(uv.x * 4.5 - drift * 0.5, 4.7, 2.6, 0.065) + uBass * 0.015;
                float r3 = 0.24 + mountainHeight(uv.x * 6.0 + drift * 0.8, 8.3, 3.1, 0.055) + uBass * 0.02;

                vec3 fogColor = mix(vec3(0.10, 0.11, 0.19), horizonGlow * 0.85, 0.40 + uBass * 0.25);

                float mask1 = smoothstep(r1 + 0.008, r1 - 0.004, uv.y);
                vec3 ridge1Col = mix(vec3(0.08, 0.09, 0.16), fogColor, 0.45 * uFogDensity);
                col = mix(col, ridge1Col, mask1);

                if (uIsGununganScene == 1) {
                    float gMask = gununganMask(uv, uBass);
                    float rim = smoothstep(0.0, 0.18, gMask) * (1.0 - smoothstep(0.65, 1.0, gMask));
                    vec3 gununganBody = mix(vec3(0.04, 0.03, 0.06), fogColor, 0.22 * uFogDensity);
                    col = mix(col, gununganBody, gMask * 0.92);
                    col += vec3(1.0, 0.72, 0.28) * rim * (0.45 + uBass * 0.55);
                }

                float mask2 = smoothstep(r2 + 0.006, r2 - 0.004, uv.y);
                vec3 ridge2Col = mix(vec3(0.05, 0.055, 0.11), fogColor, 0.28 * uFogDensity);
                col = mix(col, ridge2Col, mask2);

                float mask3 = smoothstep(r3 + 0.005, r3 - 0.003, uv.y);
                vec3 ridge3Col = vec3(0.025, 0.025, 0.045);
                col = mix(col, ridge3Col, mask3);

                float mistWave = 0.5 + 0.5 * sin(uv.x * 7.0 + uTime * 0.65) * cos(uv.x * 3.5 - uTime * 0.35);
                float fogHeight = exp(-max(0.0, uv.y - 0.12) * (4.2 - uFogDensity * 2.1));
                float fogAlpha = clamp(fogHeight * uFogDensity * (0.55 + mistWave * 0.35), 0.0, 0.92);
                col = mix(col, fogColor * (0.75 + uBass * 0.35), fogAlpha);
                return col;
            }

            // Curated aerial vivid ocean horizon + layered gentle animated wave caustics
            vec3 renderAerialOcean(vec2 uv) {
                vec2 aspectUv = vec2((uv.x - 0.5) * uViewAspect + 0.5, uv.y);
                float t = uTime * 0.45;
                float w1 = sin(aspectUv.x * 8.5 + t + cos(aspectUv.y * 5.2 - t * 0.7) * 1.4);
                float w2 = cos(aspectUv.x * 14.0 - t * 0.8 + sin(aspectUv.y * 9.0 + t * 0.5) * 1.1);
                float wave = 0.5 + 0.5 * (w1 * 0.6 + w2 * 0.4);
                float caustic = pow(clamp(wave, 0.0, 1.0), 3.0);

                vec3 deepCobalt = vec3(0.015, 0.12, 0.28);
                vec3 reefTeal = vec3(0.00, 0.55, 0.74);
                vec3 sunlitAqua = vec3(0.18, 0.84, 0.92);
                vec3 foamWhite = vec3(0.82, 0.96, 1.00);

                float depthGrad = smoothstep(0.0, 1.0, uv.y * 0.8 + wave * 0.25);
                vec3 col = mix(deepCobalt, reefTeal, depthGrad);
                col = mix(col, sunlitAqua, caustic * (0.45 + 0.18 * uEnergy));

                float crest = smoothstep(0.76, 0.96, wave + sin(uv.y * 18.0 - t * 1.3) * 0.14);
                col = mix(col, foamWhite, crest * 0.38);

                // Subtle sunlit horizon sheen
                float sunGlow = exp(-length(vec2((uv.x - 0.5) * uViewAspect, uv.y - 0.78)) * 2.4);
                col += vec3(0.14, 0.32, 0.40) * sunGlow;
                return col;
            }

            vec3 sampleBackdropBlurred(vec2 texUv) {
                if (uBlurPx <= 0.2) {
                    return texture(uBackdropTex, texUv).rgb;
                }
                vec2 stepUv = (uBlurPx / max(vec2(64.0), uResolution));
                vec3 acc = texture(uBackdropTex, texUv).rgb * 0.22;
                acc += texture(uBackdropTex, clamp(texUv + vec2(stepUv.x, 0.0), 0.0, 1.0)).rgb * 0.12;
                acc += texture(uBackdropTex, clamp(texUv - vec2(stepUv.x, 0.0), 0.0, 1.0)).rgb * 0.12;
                acc += texture(uBackdropTex, clamp(texUv + vec2(0.0, stepUv.y), 0.0, 1.0)).rgb * 0.12;
                acc += texture(uBackdropTex, clamp(texUv - vec2(0.0, stepUv.y), 0.0, 1.0)).rgb * 0.12;
                acc += texture(uBackdropTex, clamp(texUv + stepUv * 0.85, 0.0, 1.0)).rgb * 0.075;
                acc += texture(uBackdropTex, clamp(texUv - stepUv * 0.85, 0.0, 1.0)).rgb * 0.075;
                acc += texture(uBackdropTex, clamp(texUv + vec2(stepUv.x, -stepUv.y) * 0.85, 0.0, 1.0)).rgb * 0.075;
                acc += texture(uBackdropTex, clamp(texUv + vec2(-stepUv.x, stepUv.y) * 0.85, 0.0, 1.0)).rgb * 0.075;
                return acc;
            }

            vec3 applyColorEffects(vec3 col) {
                col = clamp(col + vec3(uBrightness), 0.0, 1.5);
                col = (col - 0.5) * uContrast + 0.5;
                float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                col = mix(vec3(luma), col, uSaturation);
                if (uBlackAndWhite == 1) {
                    float bw = dot(clamp(col, 0.0, 1.0), vec3(0.2126, 0.7152, 0.0722));
                    col = vec3(bw);
                }
                if (uNegative == 1) {
                    col = 1.0 - clamp(col, 0.0, 1.0);
                }
                col *= (1.0 - clamp(uDimFraction, 0.0, 0.85));
                return clamp(col, 0.0, 1.0);
            }

            void main() {
                vec3 baseColor;
                if (uBackdropMode == 4) {
                    vec2 texUv = vec2(vUv.x, 1.0 - vUv.y);
                    float ratio = uTexAspect / max(0.01, uViewAspect);
                    if (uMediaContain == 1) {
                        if (ratio > 1.0) {
                            texUv.y = (texUv.y - 0.5) * ratio + 0.5;
                        } else {
                            texUv.x = (texUv.x - 0.5) / ratio + 0.5;
                        }
                        bool outOfBounds = texUv.x < 0.0 || texUv.x > 1.0 || texUv.y < 0.0 || texUv.y > 1.0;
                        vec3 img = outOfBounds ? vec3(0.02, 0.025, 0.04) : sampleBackdropBlurred(clamp(texUv, 0.0, 1.0));
                        baseColor = mix(vec3(0.03, 0.035, 0.055), img, uBackdropOpacity);
                    } else {
                        if (ratio > 1.0) {
                            texUv.x = (texUv.x - 0.5) / ratio + 0.5;
                        } else {
                            texUv.y = (texUv.y - 0.5) * ratio + 0.5;
                        }
                        texUv = clamp(texUv, vec2(0.0), vec2(1.0));
                        vec3 img = sampleBackdropBlurred(texUv);
                        vec3 darkMood = vec3(0.03, 0.035, 0.055);
                        baseColor = mix(darkMood, img, uBackdropOpacity);
                    }
                    if (uIsTwoD == 0 && uFogDensity > 0.01) {
                        float fogLayer = exp(-max(0.0, vUv.y - 0.05) * (4.5 - uFogDensity * 2.5)) * uFogDensity * 0.72;
                        vec3 fogTint = mix(vec3(0.06, 0.07, 0.12), hsv2rgb(vec3(uHue, 0.55, 0.25)), 0.35 + uBass * 0.25);
                        baseColor = mix(baseColor, fogTint, clamp(fogLayer, 0.0, 0.85));
                        baseColor *= (0.94 + uBass * 0.12);
                    }
                } else if (uBackdropMode == 1) {
                    baseColor = renderAerialOcean(vUv);
                } else if (uBackdropMode == 2) {
                    baseColor = mix(uGradBot, uGradTop, clamp(vUv.y, 0.0, 1.0));
                } else if (uBackdropMode == 3) {
                    baseColor = uSolidColor;
                } else {
                    baseColor = renderProceduralGunungan(vUv);
                }

                if (uIsTwoD == 0) {
                    baseColor += vec3(uFlash * 0.32);
                }
                baseColor = applyColorEffects(baseColor);
                fragColor = vec4(baseColor, 1.0);
            }
        """

        private const val SHADOW_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec2 aUv;
            uniform mat4 uMvp;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        private const val SHADOW_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            in vec2 vUv;
            uniform float uStrength;
            uniform float uBass;
            out vec4 fragColor;
            void main() {
                vec2 centered = (vUv - vec2(0.5)) * 2.0;
                float r = length(centered);
                if (r > 1.0) discard;
                float falloff = exp(-r * r * 3.4);
                float alpha = falloff * uStrength * (0.58 + uBass * 0.16);
                fragColor = vec4(0.01, 0.01, 0.02, clamp(alpha, 0.0, 0.85));
            }
        """
    }
}
