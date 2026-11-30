package com.example.platform.render

import android.opengl.GLES30
import android.util.Log
import com.example.core.engine.RenderFrameInput
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.SceneCatalog
import com.example.core.model.VisualMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class VisualBudget(
    val maxDrawCalls: Int,
    val maxPasses: Int,
    val maxLuminanceJump: Float = 0.45f
)

data class GlMemorySnapshot(
    val vbos: Int = 0,
    val vaos: Int = 0,
    val programs: Int = 0,
    val textures: Int = 0,
    val fbos: Int = 0,
    val rbos: Int = 0
)

data class RenderTelemetrySnapshot(
    val fps: Int = 0,
    val activeUnitId: String = "three-d/gunungan_horizon",
    val visualMode: VisualMode = VisualMode.THREE_D,
    val drawCalls: Int = 0,
    val activeVbos: Int = 0,
    val activeVaos: Int = 0,
    val activePrograms: Int = 0,
    val activeTextures: Int = 0,
    val activeFbos: Int = 0,
    val lastGlError: Int = 0,
    val lastGlErrorHex: String = "NO_ERROR",
    val transitionCount: Int = 0,
    val leakDelta: Int = 0
)

interface GlBackend {
    fun genBuffer(): Int
    fun deleteBuffer(id: Int)
    fun uploadStaticFloatBuffer(vboId: Int, data: FloatArray)
    fun genVertexArray(): Int
    fun bindVertexArray(vaoId: Int)
    fun setupPosNormalVao(vaoId: Int, vboId: Int)
    fun setupPosUvQuadVao(vaoId: Int, vboId: Int)
    fun setupFloat2Vao(vaoId: Int, vboId: Int)
    fun setupTemplateInstancedVao(vaoId: Int, quadVboId: Int, instanceVboId: Int)
    fun deleteVertexArray(id: Int)
    fun createProgram(vsSource: String, fsSource: String, tag: String): Int
    fun deleteProgram(id: Int)
    fun genTexture(): Int
    fun deleteTexture(id: Int)
    fun genFramebuffer(): Int
    fun deleteFramebuffer(id: Int)
    fun genRenderbuffer(): Int
    fun deleteRenderbuffer(id: Int)
    fun getError(): Int
    fun logDebug(tag: String, msg: String)
    fun logError(tag: String, msg: String)
}

object AndroidGlBackend : GlBackend {
    override fun genBuffer(): Int {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        return ids[0]
    }

    override fun deleteBuffer(id: Int) {
        if (id != 0) GLES30.glDeleteBuffers(1, intArrayOf(id), 0)
    }

    override fun uploadStaticFloatBuffer(vboId: Int, data: FloatArray) {
        val fb = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    override fun genVertexArray(): Int {
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        return ids[0]
    }

    override fun bindVertexArray(vaoId: Int) {
        GLES30.glBindVertexArray(vaoId)
    }

    override fun setupPosNormalVao(vaoId: Int, vboId: Int) {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    override fun setupPosUvQuadVao(vaoId: Int, vboId: Int) {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    override fun setupFloat2Vao(vaoId: Int, vboId: Int) {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    override fun setupTemplateInstancedVao(vaoId: Int, quadVboId: Int, instanceVboId: Int) {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVboId)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glVertexAttribDivisor(0, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glVertexAttribDivisor(1, 0)

        // Instance buffer stride = 8 floats = 32 bytes: (rect vec4, meta vec4)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVboId)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 32, 0)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 32, 16)
        GLES30.glVertexAttribDivisor(3, 1)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    override fun deleteVertexArray(id: Int) {
        if (id != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(id), 0)
    }

    override fun createProgram(vsSource: String, fsSource: String, tag: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource, tag)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource, tag)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            logError(tag, "Program link failed: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String, tag: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            logError(tag, "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    override fun deleteProgram(id: Int) {
        if (id != 0) GLES30.glDeleteProgram(id)
    }

    override fun genTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        return ids[0]
    }

    override fun deleteTexture(id: Int) {
        if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
    }

    override fun genFramebuffer(): Int {
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        return ids[0]
    }

    override fun deleteFramebuffer(id: Int) {
        if (id != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(id), 0)
    }

    override fun genRenderbuffer(): Int {
        val ids = IntArray(1)
        GLES30.glGenRenderbuffers(1, ids, 0)
        return ids[0]
    }

    override fun deleteRenderbuffer(id: Int) {
        if (id != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(id), 0)
    }

    override fun getError(): Int = GLES30.glGetError()

    override fun logDebug(tag: String, msg: String) {
        Log.d(tag, msg)
    }

    override fun logError(tag: String, msg: String) {
        Log.e(tag, msg)
    }
}

class GlResourceTracker(
    val backend: GlBackend = AndroidGlBackend
) {
    private val liveVbos = LinkedHashSet<Int>()
    private val liveVaos = LinkedHashSet<Int>()
    private val livePrograms = LinkedHashSet<Int>()
    private val liveTextures = LinkedHashSet<Int>()
    private val liveFbos = LinkedHashSet<Int>()
    private val liveRbos = LinkedHashSet<Int>()

    var drawCallsThisFrame: Int = 0
        private set
    var lastGlError: Int = 0
        private set
    var lastLeakDelta: Int = 0
        private set
    var transitionCount: Int = 0
        private set

    fun beginFrame() {
        drawCallsThisFrame = 0
    }

    fun recordDrawCall(count: Int = 1) {
        drawCallsThisFrame += count
    }

    fun incrementTransitionCount() {
        transitionCount++
    }

    fun recordLeakDelta(delta: Int) {
        lastLeakDelta = delta
    }

    fun genAndUploadBuffer(data: FloatArray): Int {
        val id = backend.genBuffer()
        if (id != 0) {
            liveVbos.add(id)
            backend.uploadStaticFloatBuffer(id, data)
        }
        return id
    }

    fun genDynamicBuffer(): Int {
        val id = backend.genBuffer()
        if (id != 0) liveVbos.add(id)
        return id
    }

    fun deleteBuffer(id: Int) {
        if (id != 0) {
            backend.deleteBuffer(id)
            liveVbos.remove(id)
        }
    }

    fun genVertexArray(): Int {
        val id = backend.genVertexArray()
        if (id != 0) liveVaos.add(id)
        return id
    }

    fun deleteVertexArray(id: Int) {
        if (id != 0) {
            backend.deleteVertexArray(id)
            liveVaos.remove(id)
        }
    }

    fun createProgram(vsSource: String, fsSource: String, tag: String): Int {
        val id = backend.createProgram(vsSource, fsSource, tag)
        if (id != 0) livePrograms.add(id)
        return id
    }

    fun deleteProgram(id: Int) {
        if (id != 0) {
            backend.deleteProgram(id)
            livePrograms.remove(id)
        }
    }

    fun genTexture(): Int {
        val id = backend.genTexture()
        if (id != 0) liveTextures.add(id)
        return id
    }

    fun deleteTexture(id: Int) {
        if (id != 0) {
            backend.deleteTexture(id)
            liveTextures.remove(id)
        }
    }

    fun genFramebuffer(): Int {
        val id = backend.genFramebuffer()
        if (id != 0) liveFbos.add(id)
        return id
    }

    fun deleteFramebuffer(id: Int) {
        if (id != 0) {
            backend.deleteFramebuffer(id)
            liveFbos.remove(id)
        }
    }

    fun genRenderbuffer(): Int {
        val id = backend.genRenderbuffer()
        if (id != 0) liveRbos.add(id)
        return id
    }

    fun deleteRenderbuffer(id: Int) {
        if (id != 0) {
            backend.deleteRenderbuffer(id)
            liveRbos.remove(id)
        }
    }

    fun checkGlError(tag: String, operation: String): Int {
        var firstErr = 0
        while (true) {
            val err = backend.getError()
            if (err == 0) break
            if (firstErr == 0) firstErr = err
            lastGlError = err
            backend.logError(tag, "glGetError during $operation: 0x${Integer.toHexString(err)}")
        }
        return firstErr
    }

    fun memorySnapshot(): GlMemorySnapshot = GlMemorySnapshot(
        vbos = liveVbos.size,
        vaos = liveVaos.size,
        programs = livePrograms.size,
        textures = liveTextures.size,
        fbos = liveFbos.size,
        rbos = liveRbos.size
    )

    fun toTelemetrySnapshot(
        fps: Int,
        activeUnit: VisualUnit?
    ): RenderTelemetrySnapshot {
        val mem = memorySnapshot()
        return RenderTelemetrySnapshot(
            fps = fps,
            activeUnitId = activeUnit?.id ?: "none",
            visualMode = activeUnit?.mode ?: VisualMode.THREE_D,
            drawCalls = drawCallsThisFrame,
            activeVbos = mem.vbos,
            activeVaos = mem.vaos,
            activePrograms = mem.programs,
            activeTextures = mem.textures,
            activeFbos = mem.fbos,
            lastGlError = lastGlError,
            lastGlErrorHex = if (lastGlError == 0) "NO_ERROR" else "0x${Integer.toHexString(lastGlError)}",
            transitionCount = transitionCount,
            leakDelta = lastLeakDelta
        )
    }

    fun resetTracking() {
        liveVbos.clear()
        liveVaos.clear()
        livePrograms.clear()
        liveTextures.clear()
        liveFbos.clear()
        liveRbos.clear()
        drawCallsThisFrame = 0
        lastGlError = 0
        lastLeakDelta = 0
    }
}

/**
 * Computes CPU geometry FloatArrays off the UI/Main thread on Dispatchers.Default so
 * preset switching never stalls Compose UI or causes frame hitches during GL mount().
 */
object AsyncGeometryPrep {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cache = ConcurrentHashMap<String, FloatArray>()

    const val KEY_FULLSCREEN_QUAD = "quad_fullscreen"
    const val KEY_CUBE = "mesh_cube"
    const val KEY_RING = "mesh_ring_48"
    const val KEY_GRID = "mesh_grid_22"
    const val KEY_SPHERE_TRIS = "mesh_sphere_tris_24_36"
    const val KEY_SPHERE_WIRE = "mesh_sphere_wire_18_28"
    const val KEY_GUNUNGAN = "mesh_gunungan"
    const val KEY_BEAM = "mesh_beam_20"
    const val KEY_STRING_ART_240 = "two_d_string_art_240"

    fun preloadForSceneAsync(sceneId: String) {
        scope.launch {
            getKeysForScene(sceneId).forEach { key -> getOrBuild(key) }
        }
    }

    fun getKeysForScene(sceneId: String): List<String> = when (sceneId) {
        "gunungan_horizon" -> listOf(KEY_GUNUNGAN, KEY_RING)
        "harmonic_sphere" -> listOf(KEY_SPHERE_TRIS, KEY_SPHERE_WIRE, KEY_RING)
        "neon_stage" -> listOf(KEY_GRID, KEY_CUBE, KEY_BEAM, KEY_SPHERE_WIRE, KEY_RING)
        "neon_tunnel", "orbital_nebula", "ambient_horizon" -> listOf(KEY_RING)
        "geometric_core", "cyber_prism", "starfield_warp" -> listOf(KEY_CUBE)
        "terrain_grid" -> listOf(KEY_GRID, KEY_RING)
        "two_d_moire_lens" -> listOf(KEY_FULLSCREEN_QUAD)
        "two_d_string_art" -> listOf(KEY_STRING_ART_240)
        "two_d_template_blob",
        "two_d_template_horns",
        "two_d_template_line_discs",
        "two_d_template_square",
        "two_d_template_triangle",
        "two_d_template_none" -> listOf(KEY_FULLSCREEN_QUAD)
        else -> listOf(KEY_GUNUNGAN, KEY_RING)
    }

    fun getOrBuild(key: String): FloatArray = cache.getOrPut(key) {
        when (key) {
            KEY_FULLSCREEN_QUAD -> floatArrayOf(
                -1f, -1f, 0f, 0f,
                 1f, -1f, 1f, 0f,
                -1f,  1f, 0f, 1f,
                 1f,  1f, 1f, 1f
            )
            KEY_CUBE -> buildCubeVertices()
            KEY_RING -> buildRingVertices(48)
            KEY_GRID -> buildGridVertices(22)
            KEY_SPHERE_TRIS -> buildSphereTriangles(24, 36)
            KEY_SPHERE_WIRE -> buildSphereWireframe(18, 28)
            KEY_GUNUNGAN -> buildGununganMesh()
            KEY_BEAM -> buildSpotlightCone(20)
            KEY_STRING_ART_240 -> buildStringArtSeedVertices(240)
            else -> FloatArray(0)
        }
    }

    private fun buildStringArtSeedVertices(segments: Int): FloatArray {
        // Attributes per vertex: (aIndex, aIsEnd) -> 2 floats * 2 vertices per segment = 960 floats
        val out = FloatArray(segments * 4)
        for (i in 0 until segments) {
            val base = i * 4
            out[base] = i.toFloat()
            out[base + 1] = 0f
            out[base + 2] = i.toFloat()
            out[base + 3] = 1f
        }
        return out
    }

    private fun buildCubeVertices(): FloatArray {
        val s = 0.7f
        val p = arrayOf(
            floatArrayOf(-s, -s,  s), floatArrayOf( s, -s,  s), floatArrayOf( s,  s,  s), floatArrayOf(-s,  s,  s),
            floatArrayOf(-s, -s, -s), floatArrayOf( s, -s, -s), floatArrayOf( s,  s, -s), floatArrayOf(-s,  s, -s)
        )
        val faces = arrayOf(
            intArrayOf(0, 1, 2, 0, 2, 3), intArrayOf(5, 4, 7, 5, 7, 6),
            intArrayOf(4, 0, 3, 4, 3, 7), intArrayOf(1, 5, 6, 1, 6, 2),
            intArrayOf(3, 2, 6, 3, 6, 7), intArrayOf(4, 5, 1, 4, 1, 0)
        )
        val normals = arrayOf(
            floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, -1f),
            floatArrayOf(-1f, 0f, 0f), floatArrayOf(1f, 0f, 0f),
            floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, -1f, 0f)
        )
        val out = ArrayList<Float>(36 * 6)
        for (f in faces.indices) {
            val n = normals[f]
            for (vi in faces[f]) {
                out.add(p[vi][0]); out.add(p[vi][1]); out.add(p[vi][2])
                out.add(n[0]); out.add(n[1]); out.add(n[2])
            }
        }
        return out.toFloatArray()
    }

    private fun buildRingVertices(segments: Int): FloatArray {
        val out = ArrayList<Float>(segments * 6)
        for (i in 0 until segments) {
            val a = (i.toFloat() / segments) * 6.283185f
            val x = cos(a); val y = sin(a)
            out.add(x); out.add(y); out.add(0f)
            out.add(x); out.add(y); out.add(0.4f)
        }
        return out.toFloatArray()
    }

    private fun buildGridVertices(n: Int): FloatArray {
        val out = ArrayList<Float>()
        val half = 3.2f
        val step = (half * 2f) / n
        for (i in 0..n) {
            val v = -half + i * step
            out.add(v); out.add(0f); out.add(-half); out.add(0f); out.add(1f); out.add(0f)
            out.add(v); out.add(0f); out.add(half); out.add(0f); out.add(1f); out.add(0f)
            out.add(-half); out.add(0f); out.add(v); out.add(0f); out.add(1f); out.add(0f)
            out.add(half); out.add(0f); out.add(v); out.add(0f); out.add(1f); out.add(0f)
        }
        return out.toFloatArray()
    }

    private fun buildSphereTriangles(stacks: Int, slices: Int): FloatArray {
        val out = ArrayList<Float>(stacks * slices * 6 * 6)
        fun spherePoint(lat: Float, lon: Float): FloatArray {
            val cl = cos(lat)
            return floatArrayOf(cl * cos(lon), sin(lat), cl * sin(lon))
        }
        for (i in 0 until stacks) {
            val lat0 = ((-0.5 + i.toDouble() / stacks) * PI).toFloat()
            val lat1 = ((-0.5 + (i + 1).toDouble() / stacks) * PI).toFloat()
            for (j in 0 until slices) {
                val lon0 = ((j.toDouble() / slices) * 2.0 * PI).toFloat()
                val lon1 = (((j + 1).toDouble() / slices) * 2.0 * PI).toFloat()
                val p00 = spherePoint(lat0, lon0)
                val p10 = spherePoint(lat1, lon0)
                val p11 = spherePoint(lat1, lon1)
                val p01 = spherePoint(lat0, lon1)
                val tris = arrayOf(p00, p10, p11, p00, p11, p01)
                for (p in tris) {
                    out.add(p[0]); out.add(p[1]); out.add(p[2])
                    out.add(p[0]); out.add(p[1]); out.add(p[2])
                }
            }
        }
        return out.toFloatArray()
    }

    private fun buildSphereWireframe(stacks: Int, slices: Int): FloatArray {
        val out = ArrayList<Float>()
        fun addPt(x: Float, y: Float, z: Float) {
            out.add(x); out.add(y); out.add(z)
            out.add(x); out.add(y); out.add(z)
        }
        for (i in 0 until stacks) {
            val lat0 = ((-0.5 + i.toDouble() / stacks) * PI).toFloat()
            val lat1 = ((-0.5 + (i + 1).toDouble() / stacks) * PI).toFloat()
            for (j in 0 until slices) {
                val lon0 = ((j.toDouble() / slices) * 2.0 * PI).toFloat()
                val lon1 = (((j + 1).toDouble() / slices) * 2.0 * PI).toFloat()
                val x0 = cos(lat0) * cos(lon0); val y0 = sin(lat0); val z0 = cos(lat0) * sin(lon0)
                val x1 = cos(lat0) * cos(lon1); val y1 = sin(lat0); val z1 = cos(lat0) * sin(lon1)
                val x2 = cos(lat1) * cos(lon0); val y2 = sin(lat1); val z2 = cos(lat1) * sin(lon0)
                addPt(x0, y0, z0); addPt(x1, y1, z1)
                addPt(x0, y0, z0); addPt(x2, y2, z2)
            }
        }
        return out.toFloatArray()
    }

    private fun buildGununganMesh(): FloatArray {
        val levels = listOf(
            -1.05f to 0.58f,
            -0.78f to 0.92f,
            -0.42f to 0.72f,
            -0.08f to 0.88f,
            0.34f to 0.56f,
            0.78f to 0.28f,
            1.28f to 0.0f
        )
        val out = ArrayList<Float>()
        fun addTri(a: FloatArray, b: FloatArray, c: FloatArray, nx: Float, ny: Float, nz: Float) {
            for (v in arrayOf(a, b, c)) {
                out.add(v[0]); out.add(v[1]); out.add(v[2])
                out.add(nx); out.add(ny); out.add(nz)
            }
        }
        for (idx in 0 until levels.size - 1) {
            val (y0, w0) = levels[idx]
            val (y1, w1) = levels[idx + 1]
            val zSpine0 = 0.24f * (1f - idx.toFloat() / levels.size) + 0.06f
            val zSpine1 = 0.24f * (1f - (idx + 1).toFloat() / levels.size) + 0.04f

            val center0F = floatArrayOf(0f, y0, zSpine0)
            val center1F = floatArrayOf(0f, y1, zSpine1)
            val right0 = floatArrayOf(w0, y0, 0f)
            val right1 = floatArrayOf(w1, y1, 0f)
            val left0 = floatArrayOf(-w0, y0, 0f)
            val left1 = floatArrayOf(-w1, y1, 0f)

            addTri(center0F, right0, right1, 0.45f, 0.25f, 0.85f)
            addTri(center0F, right1, center1F, 0.45f, 0.25f, 0.85f)
            addTri(center0F, left1, left0, -0.45f, 0.25f, 0.85f)
            addTri(center0F, center1F, left1, -0.45f, 0.25f, 0.85f)

            val center0B = floatArrayOf(0f, y0, -zSpine0)
            val center1B = floatArrayOf(0f, y1, -zSpine1)
            addTri(center0B, right1, right0, 0.45f, 0.25f, -0.85f)
            addTri(center0B, center1B, right1, 0.45f, 0.25f, -0.85f)
            addTri(center0B, left0, left1, -0.45f, 0.25f, -0.85f)
            addTri(center0B, left1, center1B, -0.45f, 0.25f, -0.85f)
        }
        return out.toFloatArray()
    }

    private fun buildSpotlightCone(segments: Int): FloatArray {
        val out = ArrayList<Float>(segments * 3 * 6)
        val topR = 0.08f
        val botR = 0.65f
        val height = -1.25f
        for (i in 0 until segments) {
            val a0 = (i.toFloat() / segments) * 6.283185f
            val a1 = ((i + 1).toFloat() / segments) * 6.283185f
            val tx0 = cos(a0) * topR; val tz0 = sin(a0) * topR
            val tx1 = cos(a1) * topR; val tz1 = sin(a1) * topR
            val bx0 = cos(a0) * botR; val bz0 = sin(a0) * botR
            val bx1 = cos(a1) * botR; val bz1 = sin(a1) * botR
            val nx = cos((a0 + a1) * 0.5f); val nz = sin((a0 + a1) * 0.5f)
            fun emit(x: Float, y: Float, z: Float) {
                out.add(x); out.add(y); out.add(z)
                out.add(nx); out.add(0.35f); out.add(nz)
            }
            emit(tx0, 0f, tz0); emit(bx0, height, bz0); emit(bx1, height, bz1)
            emit(tx0, 0f, tz0); emit(bx1, height, bz1); emit(tx1, 0f, tz1)
        }
        return out.toFloatArray()
    }
}

interface VisualUnit {
    val id: String
    val sceneId: String
    val mode: VisualMode
    val budget: VisualBudget
    val isMounted: Boolean

    fun mount(tracker: GlResourceTracker, prep: AsyncGeometryPrep = AsyncGeometryPrep)
    fun render(
        input: RenderFrameInput,
        width: Int,
        height: Int,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        blendMode: ForegroundBlendMode,
        tracker: GlResourceTracker
    )
    fun clearGLResources(tracker: GlResourceTracker)
}

internal interface ContextAwareVisualUnit {
    fun bindRenderContext(context: android.content.Context?)
}

/**
 * Isolated single-unit registry enforcing Master Prompt B's rule:
 * Only ONE VisualUnit can be mounted on the GPU at any time.
 * Switching scenes/modes disposes ALL VBOs/VAOs/Shaders of the previous unit first,
 * verifies memory against baseline, and mounts the new unit on the GL thread.
 */
class VisualModeRegistry(
    private val unitFactory: (String) -> VisualUnit = ::defaultVisualUnitFactory
) {
    var activeUnit: VisualUnit? = null
        private set

    private var preUnitBaseline: GlMemorySnapshot? = null
    private var mountedUnitFootprint: GlMemorySnapshot? = null

    fun ensureMounted(
        sceneId: String,
        tracker: GlResourceTracker,
        prep: AsyncGeometryPrep = AsyncGeometryPrep
    ): VisualUnit {
        val current = activeUnit
        if (current != null && current.sceneId == sceneId && current.isMounted) {
            return current
        }

        if (current != null) {
            tracker.backend.logDebug(TAG, "Transition start: disposing unit=${current.id} (scene=${current.sceneId})")
            val beforeDispose = tracker.memorySnapshot()
            current.clearGLResources(tracker)
            tracker.checkGlError(TAG, "clearGLResources_${current.id}")

            val afterDispose = tracker.memorySnapshot()
            val footprint = mountedUnitFootprint
            if (footprint != null) {
                val freedVbos = beforeDispose.vbos - afterDispose.vbos
                val freedVaos = beforeDispose.vaos - afterDispose.vaos
                val freedPrograms = beforeDispose.programs - afterDispose.programs
                val freedTextures = beforeDispose.textures - afterDispose.textures
                val freedFbos = beforeDispose.fbos - afterDispose.fbos
                val freedRbos = beforeDispose.rbos - afterDispose.rbos
                val delta = (footprint.vbos - freedVbos) +
                    (footprint.vaos - freedVaos) +
                    (footprint.programs - freedPrograms) +
                    (footprint.textures - freedTextures) +
                    (footprint.fbos - freedFbos) +
                    (footprint.rbos - freedRbos)
                tracker.recordLeakDelta(delta)
                if (delta != 0) {
                    tracker.backend.logError(
                        TAG,
                        "GPU resource delta after disposing ${current.id}: delta=$delta mounted=$footprint beforeDispose=$beforeDispose afterDispose=$afterDispose"
                    )
                } else {
                    tracker.backend.logDebug(
                        TAG,
                        "Clean dispose verified for ${current.id}: VBOs=${afterDispose.vbos} VAOs=${afterDispose.vaos} Programs=${afterDispose.programs} Textures=${afterDispose.textures}"
                    )
                }
            }
            activeUnit = null
            preUnitBaseline = null
            mountedUnitFootprint = null
        }

        val beforeMount = tracker.memorySnapshot()
        preUnitBaseline = beforeMount
        val next = unitFactory(sceneId)
        tracker.backend.logDebug(TAG, "Mounting unit=${next.id} (mode=${next.mode})...")
        next.mount(tracker, prep)
        tracker.checkGlError(TAG, "mount_${next.id}")
        val afterMount = tracker.memorySnapshot()
        mountedUnitFootprint = GlMemorySnapshot(
            vbos = afterMount.vbos - beforeMount.vbos,
            vaos = afterMount.vaos - beforeMount.vaos,
            programs = afterMount.programs - beforeMount.programs,
            textures = afterMount.textures - beforeMount.textures,
            fbos = afterMount.fbos - beforeMount.fbos,
            rbos = afterMount.rbos - beforeMount.rbos
        )
        tracker.backend.logDebug(
            TAG,
            "Mounted unit=${next.id}: VBOs=${afterMount.vbos} VAOs=${afterMount.vaos} Programs=${afterMount.programs}"
        )
        activeUnit = next
        tracker.incrementTransitionCount()
        return next
    }

    fun disposeActive(tracker: GlResourceTracker) {
        val current = activeUnit ?: return
        tracker.backend.logDebug(TAG, "Disposing active unit=${current.id}")
        current.clearGLResources(tracker)
        tracker.checkGlError(TAG, "disposeActive_${current.id}")
        activeUnit = null
        preUnitBaseline = null
        mountedUnitFootprint = null
    }

    companion object {
        private const val TAG = "VisualModeRegistry"

        fun defaultVisualUnitFactory(sceneId: String): VisualUnit {
            val descriptor = SceneCatalog.find(sceneId)
            return when {
                SceneCatalog.isTemplateScene(descriptor.id) -> TemplateRendererVisualUnit(descriptor.id)
                descriptor.id == "two_d_moire_lens" -> MoireLensVisualUnit()
                descriptor.id == "two_d_string_art" -> StringArtVisualUnit()
                descriptor.id == "gunungan_horizon" -> GununganHorizonUnit()
                descriptor.id == "harmonic_sphere" -> HarmonicWaveSphereUnit()
                descriptor.id == "neon_stage" -> NeonStageUnit()
                else -> Classic3DSceneUnit(descriptor.id, descriptor.index)
            }
        }
    }
}

internal const val UNINITIALIZED_UNIFORM_LOC = -2

fun hsvToRgbInto(h: Float, s: Float, v: Float, out: FloatArray) {
    val wrapped = ((h % 1f) + 1f) % 1f
    val hh = wrapped * 6f
    val i = hh.toInt()
    val f = hh - i
    val p = v * (1f - s)
    val q = v * (1f - f * s)
    val t = v * (1f - (1f - f) * s)
    when (i % 6) {
        0 -> { out[0] = v; out[1] = t; out[2] = p }
        1 -> { out[0] = q; out[1] = v; out[2] = p }
        2 -> { out[0] = p; out[1] = v; out[2] = t }
        3 -> { out[0] = p; out[1] = q; out[2] = v }
        4 -> { out[0] = t; out[1] = p; out[2] = v }
        else -> { out[0] = v; out[1] = p; out[2] = q }
    }
}

fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
    val out = FloatArray(3)
    hsvToRgbInto(h, s, v, out)
    return out
}
