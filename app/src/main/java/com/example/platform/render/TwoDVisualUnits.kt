package com.example.platform.render

import android.opengl.GLES30
import com.example.core.engine.RenderFrameInput
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.VisualMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure deterministic phase & parameter slew-rate clamp for 2D Art visuals:
 * Caps per-second phase/parameter velocity at <= 0.45 / sec to prevent hazardous strobing.
 */
object MoireMotionMath {
    const val MAX_CYCLES_PER_SECOND = 0.45f

    fun stepClampedCycles(
        prevPhaseCycles: Float,
        targetPhaseCycles: Float,
        dtSec: Float
    ): Float = stepClampedRate(prevPhaseCycles, targetPhaseCycles, dtSec, MAX_CYCLES_PER_SECOND)

    fun stepClampedRate(
        prevValue: Float,
        targetValue: Float,
        dtSec: Float,
        maxRatePerSec: Float = MAX_CYCLES_PER_SECOND
    ): Float {
        if (dtSec <= 0f) return prevValue
        val maxStep = maxRatePerSec * dtSec
        val delta = (targetValue - prevValue).coerceIn(-maxStep, maxStep)
        return prevValue + delta
    }
}

/**
 * Art Look #2: Moire Lens (`two_d_moire_lens`) — Circular transparent optical interference lens
 * centered over the shared background (radius 0.55u, period 0.09u, slew-limited <= 0.45/s).
 * Composites seamlessly over Default Ocean / Image / GIF / Video without covering the whole frame.
 */
internal class MoireLensVisualUnit : VisualUnit {
    override val id: String = "two-d/moire_lens"
    override val sceneId: String = "two_d_moire_lens"
    override val mode: VisualMode = VisualMode.TWO_D
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 1, maxPasses = 1, maxLuminanceJump = 0.28f)
    override var isMounted: Boolean = false
        private set

    private var program = 0
    private var quadVbo = 0
    private var quadVao = 0
    private var uResolutionLoc = UNINITIALIZED_UNIFORM_LOC
    private var uPeriodALoc = UNINITIALIZED_UNIFORM_LOC
    private var uPeriodBLoc = UNINITIALIZED_UNIFORM_LOC
    private var uAngleLoc = UNINITIALIZED_UNIFORM_LOC
    private var uPhaseShiftLoc = UNINITIALIZED_UNIFORM_LOC
    private var uCenterOffsetLoc = UNINITIALIZED_UNIFORM_LOC
    private var uOpacityLoc = UNINITIALIZED_UNIFORM_LOC
    private var uTintRgbLoc = UNINITIALIZED_UNIFORM_LOC
    private var uColorPulseLoc = UNINITIALIZED_UNIFORM_LOC
    private val tintRgb = FloatArray(3)
    private var lastSampleT = Float.NaN
    private var clampedAnglePhase = 0f
    private var clampedShiftCycles = 0f

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        program = tracker.createProgram(MOIRE_LENS_VS, MOIRE_LENS_FS, id)
        val quadData = prep.getOrBuild(AsyncGeometryPrep.KEY_FULLSCREEN_QUAD)
        quadVbo = tracker.genAndUploadBuffer(quadData)
        quadVao = tracker.genVertexArray()
        if (quadVbo != 0 && quadVao != 0) {
            tracker.backend.setupPosUvQuadVao(quadVao, quadVbo)
        }
        lastSampleT = Float.NaN
        clampedAnglePhase = 0f
        clampedShiftCycles = 0f
        isMounted = true
    }

    override fun render(
        input: RenderFrameInput,
        width: Int,
        height: Int,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        blendMode: ForegroundBlendMode,
        tracker: GlResourceTracker
    ) {
        if (program == 0 || quadVao == 0) return

        val dt = if (lastSampleT.isNaN() || input.t < lastSampleT) {
            1f / 60f
        } else {
            (input.t - lastSampleT).coerceIn(0f, 0.1f)
        }
        lastSampleT = input.t

        // Slow slew-limited motion (<= 0.45 / s)
        val targetShift = input.bass * 0.45f + input.mid * 0.35f
        clampedShiftCycles = MoireMotionMath.stepClampedCycles(clampedShiftCycles, targetShift, dt)
        val targetAngleRad = 0.25f + 0.35f * input.bass + (input.rotationAngle * 0.01f)
        clampedAnglePhase = MoireMotionMath.stepClampedCycles(clampedAnglePhase, targetAngleRad, dt)

        val kickPulse = if (input.lastKickAgeSec in 0f..0.14f) {
            0.03f * exp(-input.lastKickAgeSec * 20f)
        } else 0f
        val safeScale = input.sceneSnapshot.templateConfig.sizeScale.coerceIn(0.5f, 2.0f)
        val periodA = 0.09f * (1.0f + kickPulse)
        val periodB = 0.09f * (1.03f + input.mid.coerceIn(0f, 1f) * 0.06f)

        val orbitR = 0.06f * input.highMid.coerceIn(0f, 1f)
        val centerX = cos(input.t * 0.65f) * orbitR + input.sceneSnapshot.templateConfig.offsetX
        val centerY = sin(input.t * 0.65f) * orbitR + input.sceneSnapshot.templateConfig.offsetY
        hsvToRgbInto((0.485f + input.hueShift) % 1f, 0.82f, 0.92f, tintRgb)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(program)
        if (uResolutionLoc == UNINITIALIZED_UNIFORM_LOC) {
            uResolutionLoc = GLES30.glGetUniformLocation(program, "uResolution")
            uPeriodALoc = GLES30.glGetUniformLocation(program, "uPeriodA")
            uPeriodBLoc = GLES30.glGetUniformLocation(program, "uPeriodB")
            uAngleLoc = GLES30.glGetUniformLocation(program, "uAngle")
            uPhaseShiftLoc = GLES30.glGetUniformLocation(program, "uPhaseShift")
            uCenterOffsetLoc = GLES30.glGetUniformLocation(program, "uCenterOffset")
            uOpacityLoc = GLES30.glGetUniformLocation(program, "uOpacity")
            uTintRgbLoc = GLES30.glGetUniformLocation(program, "uTintRgb")
            uColorPulseLoc = GLES30.glGetUniformLocation(program, "uColorPulse")
        }
        if (uResolutionLoc >= 0) GLES30.glUniform2f(uResolutionLoc, width.toFloat(), max(1, height).toFloat())
        if (uPeriodALoc >= 0) GLES30.glUniform1f(uPeriodALoc, periodA)
        if (uPeriodBLoc >= 0) GLES30.glUniform1f(uPeriodBLoc, periodB)
        if (uAngleLoc >= 0) GLES30.glUniform1f(uAngleLoc, clampedAnglePhase)
        if (uPhaseShiftLoc >= 0) GLES30.glUniform1f(uPhaseShiftLoc, clampedShiftCycles)
        if (uCenterOffsetLoc >= 0) GLES30.glUniform2f(uCenterOffsetLoc, centerX, centerY)
        if (uOpacityLoc >= 0) GLES30.glUniform1f(uOpacityLoc, (input.opacity * safeScale.coerceIn(0.6f, 1.2f)).coerceIn(0.3f, 1f))
        if (uTintRgbLoc >= 0) GLES30.glUniform3f(uTintRgbLoc, tintRgb[0], tintRgb[1], tintRgb[2])
        if (uColorPulseLoc >= 0) GLES30.glUniform1f(uColorPulseLoc, (input.colorPulse * 0.25f + input.flashPulse * 0.15f).coerceIn(0f, 0.35f))

        GLES30.glBindVertexArray(quadVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        tracker.recordDrawCall(1)
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && program == 0 && quadVbo == 0 && quadVao == 0) return
        if (quadVao != 0) {
            tracker.deleteVertexArray(quadVao)
            quadVao = 0
        }
        if (quadVbo != 0) {
            tracker.deleteBuffer(quadVbo)
            quadVbo = 0
        }
        tracker.deleteProgram(program)
        program = 0
        uResolutionLoc = UNINITIALIZED_UNIFORM_LOC
        uPeriodALoc = UNINITIALIZED_UNIFORM_LOC
        uPeriodBLoc = UNINITIALIZED_UNIFORM_LOC
        uAngleLoc = UNINITIALIZED_UNIFORM_LOC
        uPhaseShiftLoc = UNINITIALIZED_UNIFORM_LOC
        uCenterOffsetLoc = UNINITIALIZED_UNIFORM_LOC
        uOpacityLoc = UNINITIALIZED_UNIFORM_LOC
        uTintRgbLoc = UNINITIALIZED_UNIFORM_LOC
        uColorPulseLoc = UNINITIALIZED_UNIFORM_LOC
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }

    companion object {
        private const val MOIRE_LENS_VS = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val MOIRE_LENS_FS = """#version 300 es
            precision highp float;
            in vec2 vUv;
            uniform vec2 uResolution;
            uniform float uPeriodA;
            uniform float uPeriodB;
            uniform float uAngle;
            uniform float uPhaseShift;
            uniform vec2 uCenterOffset;
            uniform float uOpacity;
            uniform vec3 uTintRgb;
            uniform float uColorPulse;
            out vec4 fragColor;

            float lineMask(float coordU, float periodU, float strokeU) {
                float coord = abs(fract(coordU / periodU) - 0.5) * periodU;
                float fw = max(fwidth(coordU), 0.004);
                return 1.0 - smoothstep(strokeU * 0.5 - fw * 0.6, strokeU * 0.5 + fw * 0.6, coord);
            }

            void main() {
                float shortSide = min(uResolution.x, uResolution.y);
                float u = 0.5 * max(shortSide, 1.0);
                vec2 p = ((vUv - 0.5) * uResolution) / u;
                vec2 delta = p - uCenterOffset;
                float dist = length(delta);
                float lensRadius = 0.55;
                float lensMask = 1.0 - smoothstep(lensRadius - 0.02, lensRadius + 0.01, dist);
                if (lensMask <= 0.001) discard;

                float c = cos(uAngle);
                float s = sin(uAngle);
                float rotX = delta.x * c - delta.y * s;
                float layerA = lineMask(rotX + uPhaseShift * uPeriodA, uPeriodA, 0.014);
                float layerB = lineMask(dist, uPeriodB, 0.014);

                float ringRim = 1.0 - smoothstep(0.005, 0.012, abs(dist - lensRadius));
                float intersection = layerA * layerB;
                float patternAlpha = max(layerA * 0.72, layerB * 0.68);
                vec3 col = mix(vec3(0.95), uTintRgb, clamp(intersection * 0.85 + uColorPulse, 0.0, 1.0));
                col = mix(col, uTintRgb, ringRim * 0.65);

                // Subtle dark backing disc inside lens for contrast against bright ocean/video
                float backAlpha = 0.42 * lensMask;
                float totalAlpha = clamp(max(backAlpha, max(patternAlpha, ringRim) * 0.90) * uOpacity, 0.0, 0.92);
                vec3 outCol = mix(vec3(0.02, 0.03, 0.05), col, max(patternAlpha, ringRim));
                fragColor = vec4(outCol, totalAlpha);
            }
        """
    }
}

/**
 * Art Look #1: Tali Benang — String Art Cardioid / Nephroid
 * Composites transparently over shared background, with slew-limited k (<= 0.45 / sec).
 */
internal class StringArtVisualUnit : VisualUnit {
    override val id: String = "two-d/string_art"
    override val sceneId: String = "two_d_string_art"
    override val mode: VisualMode = VisualMode.TWO_D
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 1, maxPasses = 1, maxLuminanceJump = 0.28f)
    override var isMounted: Boolean = false
        private set

    private var program = 0
    private var lineVbo = 0
    private var lineVao = 0
    private var uKLoc = UNINITIALIZED_UNIFORM_LOC
    private var uRotLoc = UNINITIALIZED_UNIFORM_LOC
    private var uAspectLoc = UNINITIALIZED_UNIFORM_LOC
    private var uAlphaLoc = UNINITIALIZED_UNIFORM_LOC
    private var uScaleLoc = UNINITIALIZED_UNIFORM_LOC
    private var uPosOffsetLoc = UNINITIALIZED_UNIFORM_LOC
    private var uStartColorLoc = UNINITIALIZED_UNIFORM_LOC
    private var uEndColorLoc = UNINITIALIZED_UNIFORM_LOC
    private val startRgb = FloatArray(3)
    private val endRgb = FloatArray(3)
    private var lastSampleT = Float.NaN
    private var clampedK = 2.0f

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        program = tracker.createProgram(STRING_VS, STRING_FS, id)
        val seedData = prep.getOrBuild(AsyncGeometryPrep.KEY_STRING_ART_240)
        lineVbo = tracker.genAndUploadBuffer(seedData)
        lineVao = tracker.genVertexArray()
        if (lineVbo != 0 && lineVao != 0) {
            tracker.backend.setupFloat2Vao(lineVao, lineVbo)
        }
        lastSampleT = Float.NaN
        clampedK = 2.0f
        isMounted = true
    }

    override fun render(
        input: RenderFrameInput,
        width: Int,
        height: Int,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        blendMode: ForegroundBlendMode,
        tracker: GlResourceTracker
    ) {
        if (program == 0 || lineVao == 0) return

        val dt = if (lastSampleT.isNaN() || input.t < lastSampleT) {
            1f / 60f
        } else {
            (input.t - lastSampleT).coerceIn(0f, 0.1f)
        }
        lastSampleT = input.t

        val slowCycle = 0.5f - 0.5f * cos((2.0 * PI * input.t / 48.0).toFloat())
        val targetK = 2.0f + 10.0f * slowCycle + 3.0f * input.energy.coerceIn(0f, 1f)
        clampedK = if (lastSampleT == input.t && dt == 1f / 60f && input.t < 0.05f) {
            targetK
        } else {
            MoireMotionMath.stepClampedRate(clampedK, targetK, dt, MoireMotionMath.MAX_CYCLES_PER_SECOND)
        }

        val rotRad = input.t * 0.02f + input.rotationAngle * 0.008f
        val kickActive = input.lastKickAgeSec in 0f..0.15f
        val lineWidth = if (kickActive) 2.2f else 1.3f
        val alpha = ((0.35f + input.treble.coerceIn(0f, 1f) * 0.35f + input.colorPulse * 0.12f) *
            input.opacity.coerceIn(0.3f, 1f)).coerceIn(0.20f, 0.85f)
        val aspect = width.toFloat() / max(1, height).toFloat()
        val safeScale = input.scale.coerceIn(0.55f, 1.35f)
        val posOffset = input.positionOffset.coerceIn(-0.35f, 0.35f)
        hsvToRgbInto((0.649f + input.hueShift) % 1f, 0.64f, 1f, startRgb)
        hsvToRgbInto((0.081f + input.hueShift) % 1f, 0.76f, 1f, endRgb)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        GLES30.glLineWidth(lineWidth)

        GLES30.glUseProgram(program)
        if (uKLoc == UNINITIALIZED_UNIFORM_LOC) {
            uKLoc = GLES30.glGetUniformLocation(program, "uK")
            uRotLoc = GLES30.glGetUniformLocation(program, "uRot")
            uAspectLoc = GLES30.glGetUniformLocation(program, "uAspect")
            uAlphaLoc = GLES30.glGetUniformLocation(program, "uAlpha")
            uScaleLoc = GLES30.glGetUniformLocation(program, "uScale")
            uPosOffsetLoc = GLES30.glGetUniformLocation(program, "uPosOffset")
            uStartColorLoc = GLES30.glGetUniformLocation(program, "uStartColor")
            uEndColorLoc = GLES30.glGetUniformLocation(program, "uEndColor")
        }
        if (uKLoc >= 0) GLES30.glUniform1f(uKLoc, clampedK)
        if (uRotLoc >= 0) GLES30.glUniform1f(uRotLoc, rotRad)
        if (uAspectLoc >= 0) GLES30.glUniform1f(uAspectLoc, aspect)
        if (uAlphaLoc >= 0) GLES30.glUniform1f(uAlphaLoc, alpha)
        if (uScaleLoc >= 0) GLES30.glUniform1f(uScaleLoc, safeScale)
        if (uPosOffsetLoc >= 0) GLES30.glUniform1f(uPosOffsetLoc, posOffset)
        if (uStartColorLoc >= 0) GLES30.glUniform3f(uStartColorLoc, startRgb[0], startRgb[1], startRgb[2])
        if (uEndColorLoc >= 0) GLES30.glUniform3f(uEndColorLoc, endRgb[0], endRgb[1], endRgb[2])

        GLES30.glBindVertexArray(lineVao)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, 240 * 2)
        GLES30.glBindVertexArray(0)
        GLES30.glLineWidth(1.0f)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        tracker.recordDrawCall(1)
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && program == 0 && lineVbo == 0 && lineVao == 0) return
        if (lineVao != 0) {
            tracker.deleteVertexArray(lineVao)
            lineVao = 0
        }
        if (lineVbo != 0) {
            tracker.deleteBuffer(lineVbo)
            lineVbo = 0
        }
        tracker.deleteProgram(program)
        program = 0
        uKLoc = UNINITIALIZED_UNIFORM_LOC
        uRotLoc = UNINITIALIZED_UNIFORM_LOC
        uAspectLoc = UNINITIALIZED_UNIFORM_LOC
        uAlphaLoc = UNINITIALIZED_UNIFORM_LOC
        uScaleLoc = UNINITIALIZED_UNIFORM_LOC
        uPosOffsetLoc = UNINITIALIZED_UNIFORM_LOC
        uStartColorLoc = UNINITIALIZED_UNIFORM_LOC
        uEndColorLoc = UNINITIALIZED_UNIFORM_LOC
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }

    companion object {
        private const val STRING_VS = """#version 300 es
            layout(location = 0) in vec2 aSeg;
            uniform float uK;
            uniform float uRot;
            uniform float uAspect;
            uniform float uScale;
            uniform float uPosOffset;
            out float vIndexNorm;

            vec2 circlePoint(float idx) {
                float theta = (idx / 240.0) * 6.2831853 + uRot;
                vec2 p = vec2(cos(theta), sin(theta)) * (0.82 * uScale);
                if (uAspect >= 1.0) {
                    p.x /= uAspect;
                } else {
                    p.y *= uAspect;
                }
                p.y += uPosOffset;
                return p;
            }

            void main() {
                float idx = aSeg.x;
                float isEnd = aSeg.y;
                vIndexNorm = clamp(idx / 240.0, 0.0, 1.0);
                float targetIdx = mod(idx * uK, 240.0);
                vec2 pos = (isEnd < 0.5) ? circlePoint(idx) : circlePoint(targetIdx);
                gl_Position = vec4(pos, 0.0, 1.0);
            }
        """

        private const val STRING_FS = """#version 300 es
            precision mediump float;
            in float vIndexNorm;
            uniform float uAlpha;
            uniform vec3 uStartColor;
            uniform vec3 uEndColor;
            out vec4 fragColor;
            void main() {
                vec3 col = mix(uStartColor, uEndColor, vIndexNorm);
                fragColor = vec4(col, uAlpha);
            }
        """
    }
}
