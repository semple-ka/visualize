package com.example.platform.render

import android.content.Context
import android.opengl.GLES30
import com.example.core.engine.RenderFrameInput
import com.example.core.engine.TemplateEnvelopeMath
import com.example.core.model.CoverFitMode
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.VisualMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PickerCellRect(
    val cellIndex: Int,
    val templateKind: TemplateKind,
    val variant: TemplateVariant,
    val leftFrac: Float,
    val topFrac: Float,
    val rightFrac: Float,
    val bottomFrac: Float
)

object TemplatePickerGridLayout {
    const val MAX_INSTANCES = 24

    fun totalCells(): Int = TemplateKind.fiveTemplates.size * TemplateVariant.entries.size

    fun columnsForAspect(width: Int, height: Int): Int {
        val aspect = width.toFloat() / max(1, height).toFloat()
        return if (aspect <= 1.15f) 4 else 6
    }

    fun visibleRowsForAspect(width: Int, height: Int): Int {
        val cols = columnsForAspect(width, height)
        return if (cols == 4) 5 else ceil(totalCells() / cols.toFloat()).toInt()
    }

    /**
     * Computes deterministic screen-fraction rects ([0..1] top-to-bottom) for all 20 cells
     * (5 template types × 4 variants) so GL instanced draw calls and Compose tap targets align identically.
     */
    fun computeCells(width: Int, height: Int, scrollRows: Float = 0f): List<PickerCellRect> {
        val cols = columnsForAspect(width, height)
        val visibleRows = 5
        val outerPadX = 0.035f
        val outerPadY = 0.045f
        val gapX = 0.016f
        val gapY = 0.016f

        val cellW = ((1f - outerPadX * 2f) - gapX * (cols - 1)) / cols.toFloat()
        val cellH = ((1f - outerPadY * 2f) - gapY * (visibleRows - 1)) / visibleRows.toFloat()
        val stepY = cellH + gapY

        val out = ArrayList<PickerCellRect>(totalCells())
        var idx = 0
        for (rowKind in TemplateKind.fiveTemplates) {
            for (variant in TemplateVariant.entries) {
                val r = idx / cols
                val c = idx % cols
                val left = outerPadX + c * (cellW + gapX)
                val top = outerPadY + (r - scrollRows) * stepY
                val right = left + cellW
                val bottom = top + cellH
                if (bottom > 0f && top < 1f) {
                    out.add(
                        PickerCellRect(
                            cellIndex = idx,
                            templateKind = rowKind,
                            variant = variant,
                            leftFrac = left,
                            topFrac = top,
                            rightFrac = right,
                            bottomFrac = bottom
                        )
                    )
                }
                idx++
            }
        }
        return out
    }

    fun cellAt(index: Int): Pair<TemplateKind, TemplateVariant> {
        val safeIdx = index.coerceIn(0, totalCells() - 1)
        val row = safeIdx / TemplateVariant.entries.size
        val col = safeIdx % TemplateVariant.entries.size
        return TemplateKind.fiveTemplates[row] to TemplateVariant.entries[col]
    }

    fun indexOf(kind: TemplateKind, variant: TemplateVariant): Int {
        val row = TemplateKind.fiveTemplates.indexOf(kind).coerceAtLeast(0)
        return row * TemplateVariant.entries.size + variant.ordinal
    }
}

/**
 * Single unified OpenGL ES 3.0 Instanced 2D Template Renderer (T1 Blob, T2 Horns, T3 Line & Discs,
 * T4 Square & Slivers, T5 Triangle × V1 Fringe, V2 White, V3 Accent, V4 Warm).
 * - Renders 1 instance when editing/exporting, or up to 24 live instances in 1 draw call when picker is open.
 * - Strictly stateless: computes deformation/fringe/glow/tilt/bars purely from RenderFrameInput.
 * - Zero per-frame allocations (reuses FloatBuffer + ByteBuffer).
 * - Zero GPU resource leaks (pre-allocated audioTex & coverTex released cleanly in clearGLResources).
 */
internal class TemplateRendererVisualUnit(
    override val sceneId: String
) : VisualUnit, ContextAwareVisualUnit {

    override val id: String = "two-d/${sceneId}"
    override val mode: VisualMode = VisualMode.TWO_D
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 1, maxPasses = 1, maxLuminanceJump = 0.35f)
    override var isMounted: Boolean = false
        private set

    private var appContext: Context? = null
    private val coverLoader = GlTextureLoader()

    private var program = 0
    private var quadVbo = 0
    private var instanceVbo = 0
    private var vao = 0
    private var audioTexId = 0
    private var coverTexId = 0
    private var audioTexInitialized = false

    // Uniform locations
    private var uResolutionLoc = UNINITIALIZED_UNIFORM_LOC
    private var uTimeLoc = UNINITIALIZED_UNIFORM_LOC
    private var uSeedLoc = UNINITIALIZED_UNIFORM_LOC
    private var uBandsALoc = UNINITIALIZED_UNIFORM_LOC
    private var uBandsBLoc = UNINITIALIZED_UNIFORM_LOC
    private var uEnvelopesLoc = UNINITIALIZED_UNIFORM_LOC
    private var uUserTransformLoc = UNINITIALIZED_UNIFORM_LOC
    private var uTemplateFlagsLoc = UNINITIALIZED_UNIFORM_LOC
    private var uAccentColorLoc = UNINITIALIZED_UNIFORM_LOC
    private var uCoverAspectLoc = UNINITIALIZED_UNIFORM_LOC
    private var uCoverTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var uAudioTexLoc = UNINITIALIZED_UNIFORM_LOC
    private var uPickerModeLoc = UNINITIALIZED_UNIFORM_LOC

    // Pre-allocated zero-GC buffers
    private val waveform256 = FloatArray(TemplateEnvelopeMath.WAVEFORM_SAMPLES)
    private val spectrum12 = FloatArray(TemplateEnvelopeMath.SPECTRUM_BANDS)
    private val audioByteBuf: ByteBuffer = ByteBuffer.allocateDirect(256 * 2 * 4).order(ByteOrder.nativeOrder())
    private val instanceFloats = FloatArray(TemplatePickerGridLayout.MAX_INSTANCES * 8)
    private val instanceBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(TemplatePickerGridLayout.MAX_INSTANCES * 8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    override fun bindRenderContext(context: Context?) {
        appContext = context
    }

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        program = tracker.createProgram(TEMPLATE_VS, TEMPLATE_FS, id)
        val quadData = prep.getOrBuild(AsyncGeometryPrep.KEY_FULLSCREEN_QUAD)
        quadVbo = tracker.genAndUploadBuffer(quadData)
        instanceVbo = tracker.genDynamicBuffer()
        vao = tracker.genVertexArray()
        audioTexId = tracker.genTexture()
        coverTexId = tracker.genTexture()
        audioTexInitialized = false

        if (vao != 0 && quadVbo != 0 && instanceVbo != 0) {
            tracker.backend.setupTemplateInstancedVao(vao, quadVbo, instanceVbo)
        }
        resetUniformCache()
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
        if (program == 0 || vao == 0 || instanceVbo == 0) return

        val snap = input.sceneSnapshot
        val tpl = snap.templateConfig
        val resolvedKind = TemplateKind.fromSceneId(input.sceneId) ?: tpl.templateKind

        if (!input.pickerActive && resolvedKind == TemplateKind.NONE) {
            // None template leaves shared background untouched (0 extra draw calls)
            return
        }

        // 1. Update mipmapped Cover / Initial-letter texture in-place
        val coverAspect = coverLoader.ensureCoverIntoPreallocatedTexture(
            texId = coverTexId,
            snapshot = snap,
            songTitle = input.songTitle,
            context = appContext
        )

        // 2. Compute audio sensitivity/intensity & fill 256x2 RGBA8 audio texture
        val useFrozenPose = input.pickerActive && input.pickerFrozen
        val sens = tpl.sensitivity.coerceIn(0.5f, 2.0f)
        val inten = tpl.intensity.coerceIn(0.5f, 1.5f)
        val effTime = if (useFrozenPose) 0f else input.t
        val bass = if (useFrozenPose) 0.55f else (input.bass * sens).coerceIn(0f, 1f)
        val lowMid = if (useFrozenPose) 0.42f else (input.lowMid * sens).coerceIn(0f, 1f)
        val mid = if (useFrozenPose) 0.48f else (input.mid * sens).coerceIn(0f, 1f)
        val highMid = if (useFrozenPose) 0.36f else (input.highMid * sens).coerceIn(0f, 1f)
        val treble = if (useFrozenPose) 0.44f else (input.treble * sens).coerceIn(0f, 1f)
        val energy = if (useFrozenPose) 0.55f else (input.energy * sens).coerceIn(0f, 1f)
        val rms = if (useFrozenPose) 0.50f else (input.rms * sens).coerceIn(0f, 1f)
        val kickPunch = if (useFrozenPose) 0.45f else (input.kickPunch * inten).coerceIn(0f, 1f)
        val snareAccent = if (useFrozenPose) 0.25f else (input.snareAccent * inten).coerceIn(0f, 1f)
        val kickSign = if ((input.kickIndex and 1) == 0) 1f else -1f

        TemplateEnvelopeMath.fillWaveform256(
            t = effTime,
            rms = rms,
            bass = bass,
            lowMid = lowMid,
            mid = mid,
            highMid = highMid,
            treble = treble,
            seed = input.seed,
            out = waveform256
        )
        TemplateEnvelopeMath.fillSpectrum12(
            bass = bass,
            lowMid = lowMid,
            mid = mid,
            highMid = highMid,
            treble = treble,
            energy = energy,
            t = effTime,
            out = spectrum12
        )
        uploadAudioTexture(inten)

        // 3. Populate instance buffer (1 fullscreen instance OR up to 24 live picker instances)
        val instanceCount = populateInstanceBuffer(input, resolvedKind, tpl.variant, width, height)
        if (instanceCount <= 0) return

        instanceBuffer.clear()
        instanceBuffer.put(instanceFloats, 0, instanceCount * 8)
        instanceBuffer.flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instanceCount * 8 * 4, instanceBuffer, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        // 4. Bind shader, uniforms, textures & issue single instanced draw call
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(program)
        ensureUniformLocations()

        val wF = max(1, width).toFloat()
        val hF = max(1, height).toFloat()
        val viewAspect = wF / hF
        val sizeScale = if (input.pickerActive) 1.0f else tpl.sizeScale.coerceIn(0.5f, 2.0f)
        val clampedOffset = if (input.pickerActive) {
            0f to 0f
        } else {
            TemplateEnvelopeMath.clampSafeOffset(tpl.offsetX, tpl.offsetY, viewAspect, sizeScale)
        }
        val rotRad = if (input.pickerActive) 0f else Math.toRadians(tpl.rotationDeg.coerceIn(-180f, 180f).toDouble()).toFloat()

        if (uResolutionLoc >= 0) GLES30.glUniform2f(uResolutionLoc, wF, hF)
        if (uTimeLoc >= 0) GLES30.glUniform1f(uTimeLoc, effTime)
        if (uSeedLoc >= 0) GLES30.glUniform1f(uSeedLoc, (input.seed and 0xFFFF).toFloat())
        if (uBandsALoc >= 0) GLES30.glUniform4f(uBandsALoc, bass, lowMid, mid, highMid)
        if (uBandsBLoc >= 0) GLES30.glUniform4f(uBandsBLoc, treble, energy, rms, inten)
        if (uEnvelopesLoc >= 0) GLES30.glUniform4f(uEnvelopesLoc, kickPunch, snareAccent, kickSign, if (tpl.plateEnabled) 1f else 0f)
        if (uUserTransformLoc >= 0) GLES30.glUniform4f(uUserTransformLoc, clampedOffset.first, clampedOffset.second, sizeScale, rotRad)
        if (uTemplateFlagsLoc >= 0) GLES30.glUniform4f(
            uTemplateFlagsLoc,
            if (tpl.coverFit == CoverFitMode.CROP) 1f else 0f,
            if (input.pickerActive) 1f else 0f,
            0f,
            0f
        )
        val accentR = ((tpl.accentHex shr 16) and 0xFFL).toFloat() / 255f
        val accentG = ((tpl.accentHex shr 8) and 0xFFL).toFloat() / 255f
        val accentB = (tpl.accentHex and 0xFFL).toFloat() / 255f
        if (uAccentColorLoc >= 0) GLES30.glUniform3f(uAccentColorLoc, accentR, accentG, accentB)
        if (uCoverAspectLoc >= 0) GLES30.glUniform1f(uCoverAspectLoc, coverAspect)
        if (uPickerModeLoc >= 0) GLES30.glUniform1i(uPickerModeLoc, if (input.pickerActive) 1 else 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coverTexId)
        if (uCoverTexLoc >= 0) GLES30.glUniform1i(uCoverTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, audioTexId)
        if (uAudioTexLoc >= 0) GLES30.glUniform1i(uAudioTexLoc, 1)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, instanceCount)
        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        tracker.recordDrawCall(1)
    }

    private fun uploadAudioTexture(intensity: Float) {
        if (audioTexId == 0) return
        audioByteBuf.clear()
        // Row 0: 256 waveform samples mapped [-1..1] -> [0..255]
        for (i in 0 until 256) {
            val w = (waveform256[i] * intensity).coerceIn(-1f, 1f)
            val r = ((w * 0.5f + 0.5f) * 255f).roundToInt().coerceIn(0, 255)
            audioByteBuf.put(r.toByte())
            audioByteBuf.put(0)
            audioByteBuf.put(0)
            audioByteBuf.put(255.toByte())
        }
        // Row 1: 12 spectrum bars mapped [0..1] -> [0..255]
        for (i in 0 until 256) {
            val s = if (i < TemplateEnvelopeMath.SPECTRUM_BANDS) {
                (spectrum12[i] * intensity).coerceIn(0f, 1f)
            } else 0f
            val r = (s * 255f).roundToInt().coerceIn(0, 255)
            audioByteBuf.put(r.toByte())
            audioByteBuf.put(0)
            audioByteBuf.put(0)
            audioByteBuf.put(255.toByte())
        }
        audioByteBuf.flip()

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, audioTexId)
        if (!audioTexInitialized) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 256, 2, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, audioByteBuf)
            audioTexInitialized = true
        } else {
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 256, 2, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, audioByteBuf)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun populateInstanceBuffer(
        input: RenderFrameInput,
        activeKind: TemplateKind,
        activeVariant: TemplateVariant,
        width: Int,
        height: Int
    ): Int {
        if (!input.pickerActive) {
            instanceFloats[0] = 0f
            instanceFloats[1] = 0f
            instanceFloats[2] = 1f
            instanceFloats[3] = 1f
            instanceFloats[4] = activeKind.shaderId.toFloat()
            instanceFloats[5] = activeVariant.shaderId.toFloat()
            instanceFloats[6] = 0f
            instanceFloats[7] = 0f
            return 1
        }

        val cells = TemplatePickerGridLayout.computeCells(width, height, input.pickerScrollRows)
        val count = min(TemplatePickerGridLayout.MAX_INSTANCES, cells.size)
        for (i in 0 until count) {
            val cell = cells[i]
            val base = i * 8
            // Convert top-down screen fractions into OpenGL bottom-up UV rect [0..1]
            instanceFloats[base] = cell.leftFrac
            instanceFloats[base + 1] = 1f - cell.bottomFrac
            instanceFloats[base + 2] = cell.rightFrac
            instanceFloats[base + 3] = 1f - cell.topFrac
            instanceFloats[base + 4] = cell.templateKind.shaderId.toFloat()
            instanceFloats[base + 5] = cell.variant.shaderId.toFloat()
            instanceFloats[base + 6] = if (cell.cellIndex == input.pickerSelectedCellIndex) 1f else 0f
            instanceFloats[base + 7] = cell.cellIndex.toFloat()
        }
        return count
    }

    private fun ensureUniformLocations() {
        if (uResolutionLoc != UNINITIALIZED_UNIFORM_LOC) return
        uResolutionLoc = GLES30.glGetUniformLocation(program, "uResolution")
        uTimeLoc = GLES30.glGetUniformLocation(program, "uTime")
        uSeedLoc = GLES30.glGetUniformLocation(program, "uSeed")
        uBandsALoc = GLES30.glGetUniformLocation(program, "uBandsA")
        uBandsBLoc = GLES30.glGetUniformLocation(program, "uBandsB")
        uEnvelopesLoc = GLES30.glGetUniformLocation(program, "uEnvelopes")
        uUserTransformLoc = GLES30.glGetUniformLocation(program, "uUserTransform")
        uTemplateFlagsLoc = GLES30.glGetUniformLocation(program, "uTemplateFlags")
        uAccentColorLoc = GLES30.glGetUniformLocation(program, "uAccentColor")
        uCoverAspectLoc = GLES30.glGetUniformLocation(program, "uCoverAspect")
        uCoverTexLoc = GLES30.glGetUniformLocation(program, "uCoverTex")
        uAudioTexLoc = GLES30.glGetUniformLocation(program, "uAudioTex")
        uPickerModeLoc = GLES30.glGetUniformLocation(program, "uPickerMode")
    }

    private fun resetUniformCache() {
        uResolutionLoc = UNINITIALIZED_UNIFORM_LOC
        uTimeLoc = UNINITIALIZED_UNIFORM_LOC
        uSeedLoc = UNINITIALIZED_UNIFORM_LOC
        uBandsALoc = UNINITIALIZED_UNIFORM_LOC
        uBandsBLoc = UNINITIALIZED_UNIFORM_LOC
        uEnvelopesLoc = UNINITIALIZED_UNIFORM_LOC
        uUserTransformLoc = UNINITIALIZED_UNIFORM_LOC
        uTemplateFlagsLoc = UNINITIALIZED_UNIFORM_LOC
        uAccentColorLoc = UNINITIALIZED_UNIFORM_LOC
        uCoverAspectLoc = UNINITIALIZED_UNIFORM_LOC
        uCoverTexLoc = UNINITIALIZED_UNIFORM_LOC
        uAudioTexLoc = UNINITIALIZED_UNIFORM_LOC
        uPickerModeLoc = UNINITIALIZED_UNIFORM_LOC
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && program == 0 && quadVbo == 0 && instanceVbo == 0 && vao == 0 && audioTexId == 0 && coverTexId == 0) {
            return
        }
        if (vao != 0) {
            tracker.deleteVertexArray(vao)
            vao = 0
        }
        if (quadVbo != 0) {
            tracker.deleteBuffer(quadVbo)
            quadVbo = 0
        }
        if (instanceVbo != 0) {
            tracker.deleteBuffer(instanceVbo)
            instanceVbo = 0
        }
        if (audioTexId != 0) {
            tracker.deleteTexture(audioTexId)
            audioTexId = 0
        }
        if (coverTexId != 0) {
            tracker.deleteTexture(coverTexId)
            coverTexId = 0
        }
        tracker.deleteProgram(program)
        program = 0
        audioTexInitialized = false
        coverLoader.releaseGl(null)
        appContext = null
        resetUniformCache()
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }

    companion object {
        private const val TEMPLATE_VS = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aInstRect; // (x0, y0, x1, y1) in [0..1] screen UV
            layout(location = 3) in vec4 aInstMeta; // (typeId, variantId, isSelected, cellIndex)

            out vec2 vLocalUv;
            out vec4 vInstRect;
            out vec4 vInstMeta;

            void main() {
                vLocalUv = aUv;
                vInstRect = aInstRect;
                vInstMeta = aInstMeta;
                vec2 uv = mix(aInstRect.xy, aInstRect.zw, aUv);
                vec2 ndc = uv * 2.0 - 1.0;
                gl_Position = vec4(ndc, 0.0, 1.0);
            }
        """

        private const val TEMPLATE_FS = """#version 300 es
            precision highp float;

            in vec2 vLocalUv;
            in vec4 vInstRect;
            in vec4 vInstMeta;

            uniform vec2 uResolution;
            uniform float uTime;
            uniform float uSeed;
            uniform vec4 uBandsA;        // bass, lowMid, mid, highMid
            uniform vec4 uBandsB;        // treble, energy, rms, intensity
            uniform vec4 uEnvelopes;     // kickPunch, snareAccent, kickSign, plateEnabled
            uniform vec4 uUserTransform; // offsetX, offsetY, sizeScale, rotRad
            uniform vec4 uTemplateFlags; // coverCrop, pickerActive, reserved, reserved
            uniform vec3 uAccentColor;   // sRGB
            uniform float uCoverAspect;
            uniform sampler2D uCoverTex;
            uniform sampler2D uAudioTex;
            uniform int uPickerMode;

            out vec4 fragColor;

            const float PI = 3.14159265;
            const float TAU = 6.28318530;

            vec3 srgbToLinear(vec3 c) {
                vec3 lo = c / 12.92;
                vec3 hi = pow((c + 0.055) / 1.055, vec3(2.4));
                return mix(lo, hi, step(vec3(0.04045), c));
            }

            vec3 linearToSrgb(vec3 c) {
                vec3 clamped = max(c, vec3(0.0));
                vec3 lo = clamped * 12.92;
                vec3 hi = 1.055 * pow(clamped, vec3(1.0 / 2.4)) - 0.055;
                return clamp(mix(lo, hi, step(vec3(0.0031308), clamped)), 0.0, 1.0);
            }

            float statelessRand(float seed, float i) {
                return fract(sin(dot(vec2(seed + 13.7, i * 19.31), vec2(12.9898, 78.233))) * 43758.5453);
            }

            float wrapAngle(float a, float b) {
                float d = mod(a - b + PI, TAU) - PI;
                return d;
            }

            // V1 Fringe palette: cyan #00E5FF -> magenta #FF2BD6 -> green #4DFFA6 -> cyan, rotating 0.4 rad/s
            vec3 fringeSpectrumLinear(float theta, float timeSec) {
                float phase = fract((theta + timeSec * 0.4) / TAU);
                vec3 c0 = srgbToLinear(vec3(0.000, 0.898, 1.000)); // #00E5FF
                vec3 c1 = srgbToLinear(vec3(1.000, 0.169, 0.839)); // #FF2BD6
                vec3 c2 = srgbToLinear(vec3(0.302, 1.000, 0.651)); // #4DFFA6
                if (phase < 0.333333) {
                    return mix(c0, c1, phase * 3.0);
                } else if (phase < 0.666666) {
                    return mix(c1, c2, (phase - 0.333333) * 3.0);
                }
                return mix(c2, c0, (phase - 0.666666) * 3.0);
            }

            vec3 variantColorLinear(int variantId, float theta, float timeSec, vec3 accentLin) {
                if (variantId == 0) {
                    return fringeSpectrumLinear(theta, timeSec);
                } else if (variantId == 1) {
                    return vec3(1.0);
                } else if (variantId == 2) {
                    return accentLin;
                }
                // V4 Warm: amber #FFC145 <-> pink #FF5FA2
                vec3 amber = srgbToLinear(vec3(1.000, 0.757, 0.271));
                vec3 pink  = srgbToLinear(vec3(1.000, 0.373, 0.635));
                float w = 0.5 + 0.5 * sin(theta * 2.0 + timeSec * 0.5);
                return mix(amber, pink, w);
            }

            float sdRoundedBox(vec2 p, vec2 halfExt, float r) {
                vec2 q = abs(p) - (halfExt - vec2(r));
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            // Upward-pointing rounded equilateral triangle (outer side ~0.78u, corner r = 0.05u)
            float sdEquilateralTriangle(vec2 p, float halfBase) {
                float k = 1.7320508;
                p.x = abs(p.x) - halfBase;
                p.y = p.y + halfBase / k;
                if (p.x + k * p.y > 0.0) {
                    p = vec2(p.x - k * p.y, -k * p.x - p.y) * 0.5;
                }
                p.x -= clamp(p.x, -2.0 * halfBase, 0.0);
                return -length(p) * sign(p.y);
            }

            float sdSegment(vec2 p, vec2 a, vec2 b) {
                vec2 pa = p - a;
                vec2 ba = b - a;
                float h = clamp(dot(pa, ba) / max(1e-5, dot(ba, ba)), 0.0, 1.0);
                return length(pa - ba * h);
            }

            void main() {
                vec2 cellFracSize = max(vec2(1e-4), vInstRect.zw - vInstRect.xy);
                vec2 cellPx = cellFracSize * uResolution;
                float u = 0.5 * min(cellPx.x, cellPx.y);
                float cellAspect = cellPx.x / max(1.0, cellPx.y);

                vec2 fragLocalPx = (vLocalUv - 0.5) * cellPx;
                vec2 pScreen = fragLocalPx / max(1.0, u);

                // User transform (active when not inside picker grid)
                float sizeScale = uUserTransform.z;
                vec2 p = pScreen;
                if (uPickerMode == 0) {
                    p -= uUserTransform.xy;
                    float cr = cos(-uUserTransform.w);
                    float sr = sin(-uUserTransform.w);
                    p = vec2(p.x * cr - p.y * sr, p.x * sr + p.y * cr);
                    p /= max(0.4, sizeScale);
                } else {
                    // Slight scale-down inside picker cell for comfortable breathing room
                    p /= 0.88;
                }
                float aa = 1.6 / max(1.0, u * (uPickerMode == 0 ? sizeScale : 0.88));

                int typeId = int(vInstMeta.x + 0.5);
                int variantId = int(vInstMeta.y + 0.5);
                bool isSelected = vInstMeta.z > 0.5;

                float bass = uBandsA.x;
                float lowMid = uBandsA.y;
                float mid = uBandsA.z;
                float highMid = uBandsA.w;
                float treble = uBandsB.x;
                float energy = uBandsB.y;
                float rms = uBandsB.z;
                float kickPunch = uEnvelopes.x;
                float snareAccent = uEnvelopes.y;
                float kickSign = uEnvelopes.z;
                bool plateEnabled = uEnvelopes.w > 0.5;
                bool coverCrop = uTemplateFlags.x > 0.5;

                vec3 accentLin = srgbToLinear(uAccentColor);

                // Cover box (contain or crop inside 0.40u x 0.58u)
                float maxBoxW = 0.40;
                float maxBoxH = 0.58;
                float boxAspect = maxBoxW / maxBoxH;
                vec2 coverBox;
                if (coverCrop) {
                    coverBox = vec2(maxBoxW, maxBoxH);
                } else {
                    if (uCoverAspect > boxAspect) {
                        coverBox = vec2(maxBoxW, maxBoxW / max(0.15, uCoverAspect));
                    } else {
                        coverBox = vec2(maxBoxH * uCoverAspect, maxBoxH);
                    }
                }
                float circleR = max(0.30, 0.54 * length(coverBox));

                // Linear accumulation with pre-multiplied/straight alpha compositing
                vec3 accumRgb = vec3(0.0);
                float accumAlpha = 0.0;

                float r = length(p);
                float theta = atan(p.x, p.y); // clockwise from top +Y

                // Background glow / decorations BEHIND plate
                float plateSdf = 1.0;
                float plateScale = 1.0;

                if (typeId == 0) {
                    // T1: BLOB
                    float earAmp = 0.28 * max(kickPunch, 0.30 * bass);
                    float sideAmp = 0.08 * lowMid;
                    float botAmp = 0.06 * mid;

                    float dEar = (exp(-0.5 * pow(wrapAngle(theta, radians(38.0)) / radians(16.0), 2.0)) +
                                  exp(-0.5 * pow(wrapAngle(theta, radians(-38.0)) / radians(16.0), 2.0))) * earAmp;
                    float dSide = (exp(-0.5 * pow(wrapAngle(theta, radians(90.0)) / radians(22.0), 2.0)) +
                                   exp(-0.5 * pow(wrapAngle(theta, radians(-90.0)) / radians(22.0), 2.0))) * sideAmp;
                    float dBot = exp(-0.5 * pow(wrapAngle(theta, PI) / radians(25.0), 2.0)) * botAmp;

                    float breath = 0.0;
                    for (int k = 3; k <= 5; k++) {
                        float phi = TAU * statelessRand(uSeed, float(k));
                        breath += cos(float(k) * theta + phi + 0.2 * uTime);
                    }
                    float dev = clamp(dEar + dSide + dBot + 0.015 * breath, -0.35, 0.35);
                    float contourR = circleR * (1.0 + dev);
                    plateSdf = r - contourR;

                    // Halo glow R .. 1.8R (additive)
                    vec3 varCol = variantColorLinear(variantId, theta, uTime, accentLin);
                    if (variantId != 1) {
                        float haloFalloff = smoothstep(1.8 * contourR, contourR, r) * smoothstep(contourR - 0.02, contourR + 0.02, r);
                        float haloAlpha = min(0.40, 0.10 + 0.30 * energy) * haloFalloff;
                        accumRgb += varCol * haloAlpha;
                        accumAlpha = max(accumAlpha, haloAlpha);
                    }

                    // Fringe / White Rim just outside contour
                    float localDef = clamp((dEar + dSide + dBot) / 0.28, 0.0, 1.0);
                    if (variantId == 1) {
                        // V2 White: white rim 0.008u with subtle dark halo
                        float rimD = abs(r - (contourR + 0.006)) - 0.004;
                        float haloM = (1.0 - smoothstep(-aa, aa, rimD - 0.010)) * 0.35;
                        accumRgb = mix(accumRgb, vec3(0.0), haloM);
                        accumAlpha = clamp(accumAlpha + haloM * (1.0 - accumAlpha), 0.0, 1.0);
                        float rimM = 1.0 - smoothstep(-aa, aa, rimD);
                        accumRgb = mix(accumRgb, vec3(1.0), rimM);
                        accumAlpha = max(accumAlpha, rimM);
                    } else {
                        float fringeCenter = contourR + 0.012 * circleR + 0.015 * circleR;
                        float fringeHalf = max(0.003, 0.015 * circleR);
                        float fringeD = abs(r - fringeCenter) - fringeHalf;
                        float fringeM = 1.0 - smoothstep(-aa, aa, fringeD);
                        float fringeAlpha = clamp(0.25 + 0.65 * localDef + 0.20 * treble, 0.0, 0.90) * fringeM;
                        accumRgb += varCol * fringeAlpha;
                        accumAlpha = max(accumAlpha, fringeAlpha);
                    }
                } else if (typeId == 1) {
                    // T2: HORNS (circle plate + 4 arcs at 1.06R)
                    plateScale = 1.0 + 0.04 * kickPunch;
                    float effR = circleR * plateScale;
                    plateSdf = r - effR;

                    float arcR = 1.06 * effR;
                    float upperHalfThick = max(0.003, 0.5 * (0.04 * effR + 0.16 * effR * treble + 0.05 * effR * snareAccent));
                    float lowerHalfThick = max(0.003, 0.5 * (0.04 * effR + 0.16 * effR * mid + 0.05 * effR * snareAccent));
                    float halfSpan = radians(25.0);

                    float dUpper = 1e4;
                    float dLower = 1e4;
                    for (int s = -1; s <= 1; s += 2) {
                        float cUp = float(s) * radians(45.0);
                        float daUp = abs(wrapAngle(theta, cUp)) - halfSpan;
                        float radialUp = abs(r - arcR);
                        float capUp = daUp > 0.0 ? length(vec2(arcR * daUp, radialUp)) : radialUp;
                        dUpper = min(dUpper, capUp - upperHalfThick);

                        float cLo = float(s) * radians(135.0);
                        float daLo = abs(wrapAngle(theta, cLo)) - halfSpan;
                        float radialLo = abs(r - arcR);
                        float capLo = daLo > 0.0 ? length(vec2(arcR * daLo, radialLo)) : radialLo;
                        dLower = min(dLower, capLo - lowerHalfThick);
                    }
                    float arcD = min(dUpper, dLower);
                    vec3 arcCol = variantId == 1 ? vec3(1.0) : variantColorLinear(variantId, theta, uTime, accentLin);
                    float haloM = (1.0 - smoothstep(-aa, aa, arcD - 0.010)) * 0.35;
                    accumRgb = mix(accumRgb, vec3(0.0), haloM);
                    accumAlpha = clamp(accumAlpha + haloM * (1.0 - accumAlpha), 0.0, 1.0);
                    float arcM = 1.0 - smoothstep(-aa, aa, arcD);
                    accumRgb = mix(accumRgb, arcCol, arcM);
                    accumAlpha = max(accumAlpha, arcM);
                } else if (typeId == 2) {
                    // T3: LINE & DISCS
                    plateSdf = r - circleR;
                    float halfViewU = max(0.7, cellAspect);

                    // Horizontal 256-pt waveform spanning full width behind/beside discs
                    float waveU = clamp((p.x / (2.0 * halfViewU)) + 0.5, 0.0, 1.0);
                    float waveNextU = clamp(((p.x + aa * 2.0) / (2.0 * halfViewU)) + 0.5, 0.0, 1.0);
                    float w0 = (texture(uAudioTex, vec2(waveU, 0.25)).r * 2.0 - 1.0) * 0.12 * rms;
                    float w1 = (texture(uAudioTex, vec2(waveNextU, 0.25)).r * 2.0 - 1.0) * 0.12 * rms;
                    float slope = (w1 - w0) / max(1e-4, aa * 2.0);
                    float waveDist = abs(p.y - w0) / sqrt(1.0 + slope * slope);
                    float waveHalf = max(0.003, 0.003); // 0.006u stroke
                    float endFade = clamp(min(waveU / 0.10, (1.0 - waveU) / 0.10), 0.0, 1.0);

                    float waveHalo = (1.0 - smoothstep(waveHalf + 0.010 - aa, waveHalf + 0.010 + aa, waveDist)) * 0.35 * endFade;
                    accumRgb = mix(accumRgb, vec3(0.0), waveHalo);
                    accumAlpha = clamp(accumAlpha + waveHalo * (1.0 - accumAlpha), 0.0, 1.0);

                    vec3 waveCol = variantId == 1 ? vec3(1.0) : variantColorLinear(variantId, theta, uTime, accentLin);
                    float waveM = (1.0 - smoothstep(waveHalf - aa, waveHalf + aa, waveDist)) * endFade;
                    accumRgb = mix(accumRgb, waveCol, waveM);
                    accumAlpha = max(accumAlpha, waveM);

                    // Two original white disc badges at +-1.45R (r = 0.11u): outer ring + spiral orbit + center dot
                    float badgeX = 1.45 * circleR;
                    vec2 qL = p - vec2(-badgeX, 0.0);
                    vec2 qR = p - vec2(badgeX, 0.0);
                    vec2 qB = length(qL) < length(qR) ? qL : qR;
                    float br = length(qB);
                    float bAng = atan(qB.y, qB.x);
                    float badgeOuterD = abs(br - 0.098) - 0.012; // 0.086..0.110
                    float badgeDotD = br - 0.022;
                    float spiralTargetR = 0.052 + 0.014 * sin(bAng + uTime * 2.2);
                    float badgeSpiralD = abs(br - spiralTargetR) - 0.004;
                    float badgeD = min(badgeOuterD, min(badgeDotD, badgeSpiralD));

                    float bHalo = (1.0 - smoothstep(-aa, aa, badgeD - 0.010)) * 0.35;
                    accumRgb = mix(accumRgb, vec3(0.0), bHalo);
                    accumAlpha = clamp(accumAlpha + bHalo * (1.0 - accumAlpha), 0.0, 1.0);

                    vec3 badgeCol = variantId == 1 ? vec3(1.0) : mix(vec3(1.0), variantColorLinear(variantId, bAng, uTime, accentLin), 0.35);
                    float badgeM = 1.0 - smoothstep(-aa, aa, badgeD);
                    accumRgb = mix(accumRgb, badgeCol, badgeM);
                    accumAlpha = max(accumAlpha, badgeM);
                } else if (typeId == 3) {
                    // T4: SQUARE & SLIVERS (side 0.60u, corner 0.04u, scale <= 1.03, 5 left & 5 right bars)
                    plateScale = 1.0 + 0.03 * kickPunch;
                    float halfSide = 0.30 * plateScale;
                    plateSdf = sdRoundedBox(p, vec2(halfSide), 0.04 * plateScale);

                    float bars[5];
                    bars[0] = bass; bars[1] = lowMid; bars[2] = mid; bars[3] = highMid; bars[4] = treble;

                    float ax = abs(p.x);
                    float ay = abs(p.y);
                    float minBarD = 1e4;
                    float barHueT = 0.0;
                    for (int i = 0; i < 5; i++) {
                        float cx = halfSide + 0.035 + float(i) * 0.020;
                        float bh = 0.04 + 0.28 * bars[i];
                        float bd = sdRoundedBox(vec2(ax - cx, ay), vec2(0.006, bh * 0.5), 0.005);
                        if (bd < minBarD) {
                            minBarD = bd;
                            barHueT = float(i) / 4.0;
                        }
                    }
                    float bHalo = (1.0 - smoothstep(-aa, aa, minBarD - 0.010)) * 0.35;
                    accumRgb = mix(accumRgb, vec3(0.0), bHalo);
                    accumAlpha = clamp(accumAlpha + bHalo * (1.0 - accumAlpha), 0.0, 1.0);

                    vec3 sliverCol = variantId == 1 ? vec3(1.0) : variantColorLinear(variantId, barHueT * TAU * 0.45, uTime, accentLin);
                    float barM = 1.0 - smoothstep(-aa, aa, minBarD);
                    accumRgb = mix(accumRgb, sliverCol, barM);
                    accumAlpha = max(accumAlpha, barM);
                } else {
                    // T5: TRIANGLE (equilateral side 0.78u, corner 0.05u, scale <= 1.05, 12 normal bars per edge)
                    plateScale = 1.0 + 0.05 * kickPunch;
                    float cr = 0.05 * plateScale;
                    float triHalfBase = (0.39 * plateScale) - cr * 1.45;
                    plateSdf = sdEquilateralTriangle(p, triHalfBase) - cr;

                    // Mirror left/right side normals of equilateral triangle
                    float rSide = 0.39 * plateScale;
                    vec2 vBot = vec2(rSide, -rSide / 1.7320508);
                    vec2 vTop = vec2(0.0, 2.0 * rSide / 1.7320508);
                    vec2 vMid = 0.5 * (vBot + vTop);
                    vec2 edgeDir = normalize(vTop - vBot);     // (-0.5, +0.866025)
                    vec2 edgeNorm = vec2(edgeDir.y, -edgeDir.x); // (+0.866025, +0.5) outward

                    vec2 mp = vec2(abs(p.x), p.y) - vMid;
                    float along = dot(mp, edgeDir);
                    float outDist = dot(mp, edgeNorm);

                    float minTriBarD = 1e4;
                    float triBarT = 0.0;
                    for (int i = 0; i < 12; i++) {
                        float frac = (float(i) + 0.5) / 12.0 - 0.5;
                        float centerAlong = frac * (0.62 * plateScale);
                        float spec = texture(uAudioTex, vec2((float(i) + 0.5) / 256.0, 0.75)).r;
                        float barLen = 0.03 + 0.20 * spec;
                        float bd = sdRoundedBox(
                            vec2(along - centerAlong, outDist - (0.012 + barLen * 0.5)),
                            vec2(0.006, barLen * 0.5),
                            0.005
                        );
                        if (bd < minTriBarD) {
                            minTriBarD = bd;
                            triBarT = float(i) / 11.0;
                        }
                    }
                    float tHalo = (1.0 - smoothstep(-aa, aa, minTriBarD - 0.010)) * 0.35;
                    accumRgb = mix(accumRgb, vec3(0.0), tHalo);
                    accumAlpha = clamp(accumAlpha + tHalo * (1.0 - accumAlpha), 0.0, 1.0);

                    vec3 triCol = variantId == 1 ? vec3(1.0) : variantColorLinear(variantId, triBarT * TAU * 0.5, uTime, accentLin);
                    float triBarM = 1.0 - smoothstep(-aa, aa, minTriBarD);
                    accumRgb = mix(accumRgb, triCol, triBarM);
                    accumAlpha = max(accumAlpha, triBarM);
                }

                // Plate backdrop (#000000 alpha 0.92) & Cover Image clipped to plate
                float plateMask = 1.0 - smoothstep(-aa, aa, plateSdf);
                if (plateEnabled) {
                    float pAlpha = 0.92 * plateMask;
                    accumRgb = mix(accumRgb, vec3(0.0), pAlpha);
                    accumAlpha = clamp(accumAlpha + pAlpha * (1.0 - accumAlpha), 0.0, 1.0);
                }

                // Cover sampling (T3 tilts +-8 deg on alternating kicks)
                vec2 coverP = p / plateScale;
                if (typeId == 2) {
                    float tilt = radians(8.0) * kickSign * kickPunch;
                    float ct = cos(-tilt);
                    float st = sin(-tilt);
                    coverP = vec2(coverP.x * ct - coverP.y * st, coverP.x * st + coverP.y * ct);
                }

                vec2 coverHalf = 0.5 * coverBox;
                float coverBoxSdf = sdRoundedBox(coverP, coverHalf, 0.02);
                float clipSdf = max(coverBoxSdf, plateSdf);
                float coverMask = 1.0 - smoothstep(-aa, aa, clipSdf);
                if (coverMask > 0.001) {
                    vec2 texUv = vec2(coverP.x / coverBox.x + 0.5, 0.5 - coverP.y / coverBox.y);
                    if (coverCrop) {
                        float boxRatio = coverBox.x / max(0.01, coverBox.y);
                        float ratio = uCoverAspect / max(0.01, boxRatio);
                        if (ratio > 1.0) {
                            texUv.x = (texUv.x - 0.5) / ratio + 0.5;
                        } else {
                            texUv.y = (texUv.y - 0.5) * ratio + 0.5;
                        }
                    }
                    vec4 texel = texture(uCoverTex, clamp(texUv, 0.002, 0.998));
                    vec3 coverLin = srgbToLinear(texel.rgb);
                    float covA = coverMask * texel.a;
                    accumRgb = mix(accumRgb, coverLin, covA);
                    accumAlpha = clamp(accumAlpha + covA * (1.0 - accumAlpha), 0.0, 1.0);
                }

                // Variant V2 thin white rim on Square/Triangle/Line-Discs plate edge as well
                if (variantId == 1 && typeId >= 2) {
                    float rimD = abs(plateSdf) - 0.004;
                    float rimM = 1.0 - smoothstep(-aa, aa, rimD);
                    accumRgb = mix(accumRgb, vec3(1.0), rimM);
                    accumAlpha = max(accumAlpha, rimM);
                }

                // Picker cell framing & #8B7BFF selection outline (0.006u)
                if (uPickerMode == 1) {
                    vec2 cellHalf = vec2(cellAspect, 1.0);
                    float cellBorderD = sdRoundedBox(pScreen, cellHalf - vec2(0.025), 0.08);
                    float edgeDist = abs(cellBorderD);
                    float borderW = isSelected ? 0.008 : 0.003;
                    float borderM = 1.0 - smoothstep(borderW - aa, borderW + aa, edgeDist);
                    vec3 selColLin = isSelected ? srgbToLinear(vec3(0.545, 0.482, 1.000)) : vec3(0.18);
                    float bAlpha = isSelected ? borderM : borderM * 0.45;
                    accumRgb = mix(accumRgb, selColLin, bAlpha);
                    accumAlpha = max(accumAlpha, bAlpha);
                }

                // Output straight sRGB (tone mapping OFF)
                vec3 outSrgb = linearToSrgb(accumRgb);
                fragColor = vec4(outSrgb, clamp(accumAlpha, 0.0, 1.0));
            }
        """
    }
}
