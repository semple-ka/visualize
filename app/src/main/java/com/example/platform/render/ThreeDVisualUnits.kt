package com.example.platform.render

import android.opengl.GLES30
import android.opengl.Matrix
import com.example.core.engine.RenderFrameInput
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.VisualMode
import kotlin.math.cos
import kotlin.math.sin

internal data class VaoMeshHandle(
    var vbo: Int = 0,
    var vao: Int = 0,
    var vertexCount: Int = 0
) {
    fun mountPosNormal(key: String, tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        val data = prep.getOrBuild(key)
        vertexCount = data.size / 6
        vbo = tracker.genAndUploadBuffer(data)
        vao = tracker.genVertexArray()
        if (vbo != 0 && vao != 0) {
            tracker.backend.setupPosNormalVao(vao, vbo)
        }
    }

    fun dispose(tracker: GlResourceTracker) {
        if (vao != 0) {
            tracker.deleteVertexArray(vao)
            vao = 0
        }
        if (vbo != 0) {
            tracker.deleteBuffer(vbo)
            vbo = 0
        }
        vertexCount = 0
    }
}

internal abstract class BaseThreeDUnit : VisualUnit {
    override val mode: VisualMode = VisualMode.THREE_D
    override var isMounted: Boolean = false
        protected set

    protected var mainProgram: Int = 0
    protected val modelMatrix = FloatArray(16)
    protected val tempMatrix = FloatArray(16)
    protected val mvpMatrix = FloatArray(16)

    private val scratchRgb = FloatArray(3)
    private val scratchRimRgb = FloatArray(3)

    private var cachedMainProgramId = 0
    private var mainMvpLoc = UNINITIALIZED_UNIFORM_LOC
    private var mainColorLoc = UNINITIALIZED_UNIFORM_LOC

    private var cachedWaveProgramId = 0
    private var waveMvpLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveTimeLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveBassLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveMidLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveTrebleLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveColorLoc = UNINITIALIZED_UNIFORM_LOC
    private var waveRimColorLoc = UNINITIALIZED_UNIFORM_LOC

    protected fun resetUniformCaches() {
        cachedMainProgramId = 0
        mainMvpLoc = UNINITIALIZED_UNIFORM_LOC
        mainColorLoc = UNINITIALIZED_UNIFORM_LOC
        cachedWaveProgramId = 0
        waveMvpLoc = UNINITIALIZED_UNIFORM_LOC
        waveTimeLoc = UNINITIALIZED_UNIFORM_LOC
        waveBassLoc = UNINITIALIZED_UNIFORM_LOC
        waveMidLoc = UNINITIALIZED_UNIFORM_LOC
        waveTrebleLoc = UNINITIALIZED_UNIFORM_LOC
        waveColorLoc = UNINITIALIZED_UNIFORM_LOC
        waveRimColorLoc = UNINITIALIZED_UNIFORM_LOC
    }

    protected fun drawMainMesh(
        mesh: VaoMeshHandle,
        drawMode: Int,
        hue: Float,
        sat: Float,
        alpha: Float,
        input: RenderFrameInput,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        tracker: GlResourceTracker
    ) {
        if (mainProgram == 0 || mesh.vao == 0 || mesh.vertexCount == 0) return
        Matrix.multiplyMM(tempMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUseProgram(mainProgram)
        if (mainMvpLoc == UNINITIALIZED_UNIFORM_LOC || cachedMainProgramId != mainProgram) {
            cachedMainProgramId = mainProgram
            mainMvpLoc = GLES30.glGetUniformLocation(mainProgram, "uMvp")
            mainColorLoc = GLES30.glGetUniformLocation(mainProgram, "uColor")
        }
        if (mainMvpLoc >= 0) GLES30.glUniformMatrix4fv(mainMvpLoc, 1, false, mvpMatrix, 0)
        hsvToRgbInto(hue, sat, (0.78f + input.bloom * 0.22f + input.flashPulse * 0.32f).coerceIn(0f, 1f), scratchRgb)
        if (mainColorLoc >= 0) GLES30.glUniform4f(mainColorLoc, scratchRgb[0], scratchRgb[1], scratchRgb[2], alpha * input.opacity)

        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawArrays(drawMode, 0, mesh.vertexCount)
        GLES30.glBindVertexArray(0)
        tracker.recordDrawCall(1)
    }

    protected fun drawWaveSphereMesh(
        waveProgram: Int,
        mesh: VaoMeshHandle,
        drawMode: Int,
        hue: Float,
        alpha: Float,
        input: RenderFrameInput,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        tracker: GlResourceTracker
    ) {
        if (waveProgram == 0 || mesh.vao == 0 || mesh.vertexCount == 0) return
        Matrix.multiplyMM(tempMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

        GLES30.glUseProgram(waveProgram)
        if (waveMvpLoc == UNINITIALIZED_UNIFORM_LOC || cachedWaveProgramId != waveProgram) {
            cachedWaveProgramId = waveProgram
            waveMvpLoc = GLES30.glGetUniformLocation(waveProgram, "uMvp")
            waveTimeLoc = GLES30.glGetUniformLocation(waveProgram, "uTime")
            waveBassLoc = GLES30.glGetUniformLocation(waveProgram, "uBass")
            waveMidLoc = GLES30.glGetUniformLocation(waveProgram, "uMid")
            waveTrebleLoc = GLES30.glGetUniformLocation(waveProgram, "uTreble")
            waveColorLoc = GLES30.glGetUniformLocation(waveProgram, "uColor")
            waveRimColorLoc = GLES30.glGetUniformLocation(waveProgram, "uRimColor")
        }
        if (waveMvpLoc >= 0) GLES30.glUniformMatrix4fv(waveMvpLoc, 1, false, mvpMatrix, 0)
        if (waveTimeLoc >= 0) GLES30.glUniform1f(waveTimeLoc, input.t)
        if (waveBassLoc >= 0) GLES30.glUniform1f(waveBassLoc, input.bass)
        if (waveMidLoc >= 0) GLES30.glUniform1f(waveMidLoc, input.mid)
        if (waveTrebleLoc >= 0) GLES30.glUniform1f(waveTrebleLoc, input.treble)

        val valBright = (0.78f + input.bloom * 0.22f + input.flashPulse * 0.30f).coerceIn(0f, 1f)
        hsvToRgbInto(hue, 0.82f, valBright, scratchRgb)
        hsvToRgbInto(hue + 0.16f, 0.90f, 1f, scratchRimRgb)
        if (waveColorLoc >= 0) GLES30.glUniform4f(waveColorLoc, scratchRgb[0], scratchRgb[1], scratchRgb[2], alpha * input.opacity)
        if (waveRimColorLoc >= 0) GLES30.glUniform3f(waveRimColorLoc, scratchRimRgb[0], scratchRimRgb[1], scratchRimRgb[2])

        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glDrawArrays(drawMode, 0, mesh.vertexCount)
        GLES30.glBindVertexArray(0)
        tracker.recordDrawCall(1)
    }

    companion object {
        const val MAIN_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            uniform mat4 uMvp;
            out float vLight;
            void main() {
                vec3 n = normalize(aNormal);
                vLight = 0.55 + 0.45 * max(dot(n, normalize(vec3(0.4, 0.8, 0.6))), 0.0);
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """

        const val MAIN_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            uniform vec4 uColor;
            in float vLight;
            out vec4 fragColor;
            void main() {
                fragColor = vec4(uColor.rgb * vLight, uColor.a);
            }
        """

        const val WAVE_SPHERE_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            uniform mat4 uMvp;
            uniform float uTime;
            uniform float uBass;
            uniform float uMid;
            uniform float uTreble;
            out float vWaveDisp;
            out float vFresnel;
            void main() {
                vec3 n = normalize(aNormal);
                float h1 = sin(aPos.x * 4.5 + uTime * 3.0) * cos(aPos.z * 4.0 - uTime * 2.4) * uBass * 0.30;
                float h2 = sin(aPos.y * 7.5 - uTime * 4.2) * uMid * 0.16;
                float h3 = cos((aPos.x + aPos.y + aPos.z) * 11.0 + uTime * 6.5) * uTreble * 0.09;
                float disp = h1 + h2 + h3;
                vWaveDisp = clamp(abs(disp) * 2.8, 0.0, 1.0);
                vFresnel = clamp(1.0 - abs(n.z), 0.15, 1.0);
                vec3 displaced = aPos + n * disp;
                gl_Position = uMvp * vec4(displaced, 1.0);
            }
        """

        const val WAVE_SPHERE_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            uniform vec4 uColor;
            uniform vec3 uRimColor;
            in float vWaveDisp;
            in float vFresnel;
            out vec4 fragColor;
            void main() {
                vec3 col = mix(uColor.rgb, uRimColor * 1.25, clamp(vFresnel * 0.65 + vWaveDisp * 0.55, 0.0, 1.0));
                fragColor = vec4(col, uColor.a);
            }
        """
    }
}

internal class GununganHorizonUnit : BaseThreeDUnit() {
    override val id: String = "three-d/gunungan_horizon"
    override val sceneId: String = "gunungan_horizon"
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 10, maxPasses = 2)

    private val gununganMesh = VaoMeshHandle()
    private val ringMesh = VaoMeshHandle()

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        mainProgram = tracker.createProgram(MAIN_VERTEX_SHADER, MAIN_FRAGMENT_SHADER, id)
        gununganMesh.mountPosNormal(AsyncGeometryPrep.KEY_GUNUNGAN, tracker, prep)
        ringMesh.mountPosNormal(AsyncGeometryPrep.KEY_RING, tracker, prep)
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
        val goldHue = (0.09f + input.hueShift * 0.25f) % 1f
        val emeraldHue = (0.44f + input.hueShift * 0.3f) % 1f

        for (i in 0 until 4) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, 0.08f, -1.6f - i * 0.35f)
            val dir = if (i % 2 == 0) 1f else -1f
            Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 14f * dir + i * 24f, 0f, 0f, 1f)
            val rScale = (1.35f + i * 0.36f + input.bass * 0.28f) * input.scale
            Matrix.scaleM(modelMatrix, 0, rScale, rScale, 0.5f)
            drawMainMesh(
                ringMesh, GLES30.GL_LINE_LOOP,
                if (i % 2 == 0) goldHue else emeraldHue, 0.85f, 0.65f - i * 0.1f,
                input, viewMatrix, projMatrix, tracker
            )
        }

        Matrix.setIdentityM(modelMatrix, 0)
        val breatheY = (1.15f + input.bass * 0.24f) * input.scale
        val breatheX = (1.05f + input.mid * 0.12f) * input.scale
        Matrix.translateM(modelMatrix, 0, 0f, -0.15f + input.bass * 0.08f, -0.35f)
        Matrix.rotateM(modelMatrix, 0, sin(input.t * 0.85f) * 14f, 0f, 1f, 0f)
        Matrix.scaleM(modelMatrix, 0, breatheX, breatheY, 0.75f * input.scale)
        drawMainMesh(gununganMesh, GLES30.GL_TRIANGLES, goldHue, 0.82f, 0.90f, input, viewMatrix, projMatrix, tracker)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, -0.15f + input.bass * 0.08f, -0.32f)
        Matrix.rotateM(modelMatrix, 0, sin(input.t * 0.85f) * 14f, 0f, 1f, 0f)
        Matrix.scaleM(modelMatrix, 0, breatheX * 1.07f, breatheY * 1.05f, 0.78f * input.scale)
        drawMainMesh(gununganMesh, GLES30.GL_LINES, goldHue + 0.04f, 0.95f, 0.92f, input, viewMatrix, projMatrix, tracker)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, -1.24f, -0.45f)
        Matrix.rotateM(modelMatrix, 0, 78f, 1f, 0f, 0f)
        val pedestal = (1.45f + input.bass * 0.45f) * input.scale
        Matrix.scaleM(modelMatrix, 0, pedestal, pedestal, 0.4f)
        drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, emeraldHue, 0.80f, 0.78f, input, viewMatrix, projMatrix, tracker)
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && mainProgram == 0) return
        gununganMesh.dispose(tracker)
        ringMesh.dispose(tracker)
        tracker.deleteProgram(mainProgram)
        mainProgram = 0
        resetUniformCaches()
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }
}

internal class HarmonicWaveSphereUnit : BaseThreeDUnit() {
    override val id: String = "three-d/harmonic_sphere"
    override val sceneId: String = "harmonic_sphere"
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 8, maxPasses = 2)

    private var waveSphereProgram = 0
    private val sphereTriMesh = VaoMeshHandle()
    private val sphereWireMesh = VaoMeshHandle()
    private val ringMesh = VaoMeshHandle()

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        mainProgram = tracker.createProgram(MAIN_VERTEX_SHADER, MAIN_FRAGMENT_SHADER, id)
        waveSphereProgram = tracker.createProgram(WAVE_SPHERE_VERTEX_SHADER, WAVE_SPHERE_FRAGMENT_SHADER, id)
        sphereTriMesh.mountPosNormal(AsyncGeometryPrep.KEY_SPHERE_TRIS, tracker, prep)
        sphereWireMesh.mountPosNormal(AsyncGeometryPrep.KEY_SPHERE_WIRE, tracker, prep)
        ringMesh.mountPosNormal(AsyncGeometryPrep.KEY_RING, tracker, prep)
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
        val coreHue = (0.76f + input.hueShift) % 1f
        val rimHue = (0.52f + input.hueShift) % 1f

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 0.05f, -0.4f)
        Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 22f, 0.3f, 1f, 0.2f)
        val s = (1.15f + input.bass * 0.22f) * input.scale
        Matrix.scaleM(modelMatrix, 0, s, s, s)
        drawWaveSphereMesh(waveSphereProgram, sphereTriMesh, GLES30.GL_TRIANGLES, coreHue, 0.62f, input, viewMatrix, projMatrix, tracker)

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 0.05f, -0.4f)
        Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 22f, 0.3f, 1f, 0.2f)
        Matrix.scaleM(modelMatrix, 0, s * 1.03f, s * 1.03f, s * 1.03f)
        drawWaveSphereMesh(waveSphereProgram, sphereWireMesh, GLES30.GL_LINES, rimHue, 0.92f, input, viewMatrix, projMatrix, tracker)

        for (i in 0 until 3) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, 0.05f, -0.4f)
            Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 28f * (if (i % 2 == 0) 1f else -1f) + i * 52f, 0.8f, 0.4f, 0.6f)
            Matrix.rotateM(modelMatrix, 0, 62f + i * 24f, 1f, 0f, 0f)
            val rs = (1.58f + i * 0.22f + input.treble * 0.25f) * input.scale
            Matrix.scaleM(modelMatrix, 0, rs, rs, rs)
            drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, rimHue + i * 0.08f, 0.88f, 0.82f, input, viewMatrix, projMatrix, tracker)
        }
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && mainProgram == 0 && waveSphereProgram == 0) return
        sphereTriMesh.dispose(tracker)
        sphereWireMesh.dispose(tracker)
        ringMesh.dispose(tracker)
        tracker.deleteProgram(mainProgram)
        tracker.deleteProgram(waveSphereProgram)
        mainProgram = 0
        waveSphereProgram = 0
        resetUniformCaches()
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }
}

internal class NeonStageUnit : BaseThreeDUnit() {
    override val id: String = "three-d/neon_stage"
    override val sceneId: String = "neon_stage"
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 18, maxPasses = 2)

    private var waveSphereProgram = 0
    private val gridMesh = VaoMeshHandle()
    private val boxMesh = VaoMeshHandle()
    private val beamMesh = VaoMeshHandle()
    private val sphereWireMesh = VaoMeshHandle()
    private val ringMesh = VaoMeshHandle()

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        mainProgram = tracker.createProgram(MAIN_VERTEX_SHADER, MAIN_FRAGMENT_SHADER, id)
        waveSphereProgram = tracker.createProgram(WAVE_SPHERE_VERTEX_SHADER, WAVE_SPHERE_FRAGMENT_SHADER, id)
        gridMesh.mountPosNormal(AsyncGeometryPrep.KEY_GRID, tracker, prep)
        boxMesh.mountPosNormal(AsyncGeometryPrep.KEY_CUBE, tracker, prep)
        beamMesh.mountPosNormal(AsyncGeometryPrep.KEY_BEAM, tracker, prep)
        sphereWireMesh.mountPosNormal(AsyncGeometryPrep.KEY_SPHERE_WIRE, tracker, prep)
        ringMesh.mountPosNormal(AsyncGeometryPrep.KEY_RING, tracker, prep)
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
        val primaryHue = (0.54f + input.hueShift) % 1f
        val magentaHue = (0.86f + input.hueShift) % 1f

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, -1.25f, -3.2f + ((input.t * 1.8f) % 0.64f))
        Matrix.scaleM(modelMatrix, 0, 1.55f, 1f, 2.2f)
        drawMainMesh(gridMesh, GLES30.GL_LINES, primaryHue, 0.85f, 0.78f, input, viewMatrix, projMatrix, tracker)

        for (sideIdx in 0..1) {
            val side = if (sideIdx == 0) -1f else 1f
            for (tier in 0 until 3) {
                Matrix.setIdentityM(modelMatrix, 0)
                Matrix.translateM(modelMatrix, 0, side * (2.1f + tier * 0.12f), -0.45f + tier * 0.75f, -2.4f - tier * 0.55f)
                Matrix.rotateM(modelMatrix, 0, side * -12f, 0f, 0f, 1f)
                Matrix.scaleM(modelMatrix, 0, 0.14f, 0.58f + input.bass * 0.15f, 0.14f)
                drawMainMesh(boxMesh, GLES30.GL_TRIANGLES, magentaHue + tier * 0.05f, 0.90f, 0.88f, input, viewMatrix, projMatrix, tracker)
            }
        }

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 1.65f, -2.6f)
        Matrix.scaleM(modelMatrix, 0, 3.6f, 0.09f, 0.14f)
        drawMainMesh(boxMesh, GLES30.GL_TRIANGLES, primaryHue, 0.92f, 0.90f, input, viewMatrix, projMatrix, tracker)

        GLES30.glDepthMask(false)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
        for (b in 0 until 4) {
            val xPos = -1.65f + b * 1.1f
            val sweepAngle = sin(input.t * (1.8f + b * 0.3f) + b * 1.4f) * (24f + input.mid * 18f)
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, xPos, 1.60f, -2.5f)
            Matrix.rotateM(modelMatrix, 0, sweepAngle, 0f, 0f, 1f)
            Matrix.rotateM(modelMatrix, 0, 12f, 1f, 0f, 0f)
            val beamScale = 0.9f + input.bass * 0.45f
            Matrix.scaleM(modelMatrix, 0, beamScale, 2.8f, beamScale)
            drawMainMesh(
                beamMesh, GLES30.GL_TRIANGLES,
                if (b % 2 == 0) primaryHue else magentaHue, 0.85f,
                (0.18f + input.energy * 0.22f).coerceAtMost(0.45f),
                input, viewMatrix, projMatrix, tracker
            )
        }
        GLES30.glDepthMask(true)
        when (blendMode) {
            ForegroundBlendMode.ADDITIVE_GLOW -> GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
            else -> GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        }

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 0.12f, -1.0f)
        Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 34f, 0.25f, 1f, 0.1f)
        val coreScale = (0.72f + input.bass * 0.26f) * input.scale
        Matrix.scaleM(modelMatrix, 0, coreScale, coreScale, coreScale)
        drawWaveSphereMesh(waveSphereProgram, sphereWireMesh, GLES30.GL_LINES, primaryHue, 0.95f, input, viewMatrix, projMatrix, tracker)

        for (r in 0 until 2) {
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, 0f, -1.18f + r * 0.14f, -1.0f)
            Matrix.rotateM(modelMatrix, 0, 82f, 1f, 0f, 0f)
            val ringScale = (1.25f + r * 0.55f + input.bass * 0.42f) * input.scale
            Matrix.scaleM(modelMatrix, 0, ringScale, ringScale, 0.4f)
            drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, magentaHue + r * 0.12f, 0.92f, 0.85f, input, viewMatrix, projMatrix, tracker)
        }
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && mainProgram == 0 && waveSphereProgram == 0) return
        gridMesh.dispose(tracker)
        boxMesh.dispose(tracker)
        beamMesh.dispose(tracker)
        sphereWireMesh.dispose(tracker)
        ringMesh.dispose(tracker)
        tracker.deleteProgram(mainProgram)
        tracker.deleteProgram(waveSphereProgram)
        mainProgram = 0
        waveSphereProgram = 0
        resetUniformCaches()
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }
}

internal class Classic3DSceneUnit(
    override val sceneId: String,
    private val sceneIndex: Int
) : BaseThreeDUnit() {
    override val id: String = "three-d/$sceneId"
    override val budget: VisualBudget = VisualBudget(maxDrawCalls = 20, maxPasses = 2)

    private val ringMesh = VaoMeshHandle()
    private val boxMesh = VaoMeshHandle()
    private val gridMesh = VaoMeshHandle()

    override fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep) {
        if (isMounted) return
        mainProgram = tracker.createProgram(MAIN_VERTEX_SHADER, MAIN_FRAGMENT_SHADER, id)
        val keys = AsyncGeometryPrep.getKeysForScene(sceneId)
        if (AsyncGeometryPrep.KEY_RING in keys) ringMesh.mountPosNormal(AsyncGeometryPrep.KEY_RING, tracker, prep)
        if (AsyncGeometryPrep.KEY_CUBE in keys) boxMesh.mountPosNormal(AsyncGeometryPrep.KEY_CUBE, tracker, prep)
        if (AsyncGeometryPrep.KEY_GRID in keys) gridMesh.mountPosNormal(AsyncGeometryPrep.KEY_GRID, tracker, prep)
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
        when (sceneIndex) {
            0 -> {
                val hue = (0.72f + input.hueShift) % 1f
                for (i in 0 until 12) {
                    val zCycle = ((input.t * 4.5f + i * 1.1f) % 13.2f) - 10.5f
                    val s = (1.1f + input.bass * 0.5f) * input.scale * (1f + i * 0.04f)
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.translateM(modelMatrix, 0, sin(input.t + i * 0.35f) * 0.25f, cos(input.t * 0.8f + i * 0.3f) * 0.2f, zCycle)
                    Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 25f + i * 18f, 0f, 0f, 1f)
                    Matrix.scaleM(modelMatrix, 0, s, s, 0.22f)
                    drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, hue + i * 0.03f, 0.9f, 0.9f, input, viewMatrix, projMatrix, tracker)
                }
            }
            1 -> {
                val hue = (0.42f + input.hueShift) % 1f
                for (layer in 0 until 3) {
                    Matrix.setIdentityM(modelMatrix, 0)
                    val dir = if (layer % 2 == 0) 1f else -1f
                    Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 42f * dir + layer * 30f, 0.4f, 1f, 0.25f)
                    val s = (1.15f - layer * 0.26f) * input.scale
                    Matrix.scaleM(modelMatrix, 0, s, s, s)
                    drawMainMesh(boxMesh, GLES30.GL_TRIANGLES, hue + layer * 0.11f, 0.85f, 0.8f, input, viewMatrix, projMatrix, tracker)
                }
            }
            2 -> {
                val hue = (0.55f + input.hueShift) % 1f
                for (i in 0 until 6) {
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.rotateM(modelMatrix, 0, input.rotationAngle * 22f + i * 30f, 1f, 0.5f, 0.2f)
                    Matrix.rotateM(modelMatrix, 0, i * 28f, 0f, 1f, 0f)
                    val s = (0.85f + i * 0.22f) * input.scale
                    Matrix.scaleM(modelMatrix, 0, s, s, s)
                    drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, hue + i * 0.06f, 0.85f, 0.85f, input, viewMatrix, projMatrix, tracker)
                }
            }
            3 -> {
                val hue = (0.88f + input.hueShift) % 1f
                Matrix.setIdentityM(modelMatrix, 0)
                Matrix.translateM(modelMatrix, 0, 0f, -0.85f, -3.5f + ((input.t * 2f) % 1.0f))
                Matrix.rotateM(modelMatrix, 0, 10f * sin(input.t * 0.5f), 0f, 0f, 1f)
                val s = 1.6f * (0.9f + input.bass * 0.25f)
                Matrix.scaleM(modelMatrix, 0, s, 0.45f + input.mid * 0.8f, 2.2f)
                drawMainMesh(gridMesh, GLES30.GL_LINES, hue, 0.8f, 0.9f, input, viewMatrix, projMatrix, tracker)

                Matrix.setIdentityM(modelMatrix, 0)
                Matrix.translateM(modelMatrix, 0, 0f, 0.8f, -9f)
                Matrix.scaleM(modelMatrix, 0, 2.4f * input.scale, 2.4f * input.scale, 1f)
                drawMainMesh(ringMesh, GLES30.GL_TRIANGLE_FAN, hue + 0.1f, 0.9f, 0.7f, input, viewMatrix, projMatrix, tracker)
            }
            4 -> {
                val hue = (0.10f + input.hueShift) % 1f
                val count = 12
                for (i in 0 until count) {
                    val angle = (i.toFloat() / count) * 6.283185f + input.rotationAngle * 0.35f
                    val radius = 1.9f + input.bass * 0.35f
                    val h = 0.45f + ((if (i % 2 == 0) input.bass else input.mid) * 1.8f + input.treble * 0.6f) * input.scale
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.translateM(modelMatrix, 0, cos(angle) * radius, 0f, sin(angle) * radius - 1.5f)
                    Matrix.rotateM(modelMatrix, 0, -angle * 57.3f, 0f, 1f, 0f)
                    Matrix.scaleM(modelMatrix, 0, 0.24f, h, 0.24f)
                    drawMainMesh(boxMesh, GLES30.GL_TRIANGLES, hue + i * 0.04f, 0.9f, 0.88f, input, viewMatrix, projMatrix, tracker)
                }
            }
            6 -> {
                val hue = (0.50f + input.hueShift) % 1f
                for (i in 0 until 18) {
                    val angle = i * 2.39996f
                    val r = 0.6f + (i % 5) * 0.48f
                    val z = ((input.t * (6f + input.energy * 6f) + i * 0.8f) % 14f) - 11f
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.translateM(modelMatrix, 0, cos(angle) * r, sin(angle) * r, z)
                    Matrix.scaleM(modelMatrix, 0, 0.08f, 0.08f, 0.9f + input.energy * 1.8f)
                    drawMainMesh(boxMesh, GLES30.GL_TRIANGLES, hue + i * 0.02f, 0.9f, 0.95f, input, viewMatrix, projMatrix, tracker)
                }
            }
            else -> {
                val hue = (0.68f + input.t * 0.015f + input.hueShift) % 1f
                for (i in 0 until 4) {
                    Matrix.setIdentityM(modelMatrix, 0)
                    Matrix.translateM(modelMatrix, 0, 0f, -0.35f + i * 0.25f, -3.5f - i * 1.2f)
                    Matrix.rotateM(modelMatrix, 0, 72f, 1f, 0f, 0f)
                    val s = (1.9f + i * 0.45f) * input.scale
                    Matrix.scaleM(modelMatrix, 0, s, s, 0.4f)
                    drawMainMesh(ringMesh, GLES30.GL_LINE_LOOP, hue + i * 0.04f, 0.55f, 0.65f, input, viewMatrix, projMatrix, tracker)
                }
            }
        }
    }

    override fun clearGLResources(tracker: GlResourceTracker) {
        if (!isMounted && mainProgram == 0) return
        ringMesh.dispose(tracker)
        boxMesh.dispose(tracker)
        gridMesh.dispose(tracker)
        tracker.deleteProgram(mainProgram)
        mainProgram = 0
        resetUniformCaches()
        isMounted = false
        tracker.backend.logDebug(id, "clearGLResources completed")
    }
}
