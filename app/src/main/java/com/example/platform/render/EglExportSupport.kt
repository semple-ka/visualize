package com.example.platform.render

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.GLES30
import android.util.Log
import android.view.Surface
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val TAG_EGL = "SonicForgeEGL"

/**
 * Decodes numeric EGL14 error codes into Khronos symbolic names (e.g., EGL_BAD_SURFACE)
 * for actionable Logcat diagnostics and typed Mp4ExportException reporting.
 */
object EglErrorHelper {
    fun decodeEglError(code: Int): String = when (code) {
        EGL14.EGL_SUCCESS -> "EGL_SUCCESS"
        EGL14.EGL_NOT_INITIALIZED -> "EGL_NOT_INITIALIZED"
        EGL14.EGL_BAD_ACCESS -> "EGL_BAD_ACCESS"
        EGL14.EGL_BAD_ALLOC -> "EGL_BAD_ALLOC"
        EGL14.EGL_BAD_ATTRIBUTE -> "EGL_BAD_ATTRIBUTE"
        EGL14.EGL_BAD_CONFIG -> "EGL_BAD_CONFIG"
        EGL14.EGL_BAD_CONTEXT -> "EGL_BAD_CONTEXT"
        EGL14.EGL_BAD_CURRENT_SURFACE -> "EGL_BAD_CURRENT_SURFACE"
        EGL14.EGL_BAD_DISPLAY -> "EGL_BAD_DISPLAY"
        EGL14.EGL_BAD_MATCH -> "EGL_BAD_MATCH"
        EGL14.EGL_BAD_NATIVE_PIXMAP -> "EGL_BAD_NATIVE_PIXMAP"
        EGL14.EGL_BAD_NATIVE_WINDOW -> "EGL_BAD_NATIVE_WINDOW"
        EGL14.EGL_BAD_PARAMETER -> "EGL_BAD_PARAMETER"
        EGL14.EGL_BAD_SURFACE -> "EGL_BAD_SURFACE"
        EGL14.EGL_CONTEXT_LOST -> "EGL_CONTEXT_LOST"
        else -> "EGL_UNKNOWN_0x${Integer.toHexString(code).uppercase()}"
    }

    fun formatEglFailure(operation: String, errorCode: Int, detail: String = ""): String {
        val sym = decodeEglError(errorCode)
        val hex = "0x${Integer.toHexString(errorCode).uppercase()}"
        return buildString {
            append("$operation failed [$sym ($hex)]")
            if (detail.isNotBlank()) {
                append(": ")
                append(detail)
            }
        }
    }
}

/**
 * Coordinates EGL14.eglGetCurrentContext() sharing between the Preview GL render thread
 * and the Export GL thread, enforcing a glFinish() barrier before context handoff so
 * GPU textures and buffers stay synchronized without flicker or corruption.
 */
object SharedEglContextBridge {
    private val lock = ReentrantLock()

    @Volatile
    private var previewRenderContext: EGLContext? = null

    @Volatile
    private var previewContextAlive: Boolean = false

    @Volatile
    private var gpuFlushPending: Boolean = false

    fun hasCapturedContext(): Boolean = lock.withLock {
        previewContextAlive && previewRenderContext != null
    }

    fun captureFromCurrentGlThread() {
        val current = try {
            EGL14.eglGetCurrentContext()
        } catch (_: Throwable) {
            null
        }
        val isNoContext = current == null || try {
            current == EGL14.EGL_NO_CONTEXT
        } catch (_: Throwable) {
            false
        }
        if (!isNoContext) {
            lock.withLock {
                previewRenderContext = current
                previewContextAlive = true
                gpuFlushPending = true
            }
        }
    }

    fun flushBarrierOnCurrentGlThread() {
        try {
            val current = EGL14.eglGetCurrentContext()
            if (current != null && current != EGL14.EGL_NO_CONTEXT) {
                GLES30.glFinish()
            }
        } catch (_: Throwable) {
            // No active EGL14 native runtime / context on this thread
        }
        lock.withLock {
            gpuFlushPending = false
        }
    }

    fun clearIfCurrent() {
        val current = try {
            EGL14.eglGetCurrentContext()
        } catch (_: Throwable) {
            null
        }
        flushBarrierOnCurrentGlThread()
        lock.withLock {
            val noCtx = try {
                current == null || current == EGL14.EGL_NO_CONTEXT
            } catch (_: Throwable) {
                true
            }
            if (noCtx || current == previewRenderContext) {
                previewRenderContext = null
                previewContextAlive = false
            }
        }
    }

    fun resolveShareContextOrNull(threadCurrentContext: EGLContext?): EGLContext? {
        if (threadCurrentContext != null) {
            val isNoCtx = try {
                threadCurrentContext == EGL14.EGL_NO_CONTEXT
            } catch (_: Throwable) {
                false
            }
            if (!isNoCtx) return threadCurrentContext
        }
        return lock.withLock {
            if (previewContextAlive) previewRenderContext else null
        }
    }

    fun resolveShareContext(threadCurrentContext: EGLContext = EGL14.eglGetCurrentContext()): EGLContext {
        return resolveShareContextOrNull(threadCurrentContext) ?: EGL14.EGL_NO_CONTEXT
    }

    fun invalidateCapturedContext() {
        lock.withLock {
            previewRenderContext = null
            previewContextAlive = false
            gpuFlushPending = false
        }
    }
}

data class EglConfigTier(
    val name: String,
    val attributes: IntArray
)

data class EglConfigSelectionResult(
    val config: EGLConfig,
    val tierName: String
)

/**
 * Pure Kotlin EGLConfig attribute tiers prioritizing OpenGL ES 3.0 KHR recordable window surfaces
 * with quality-preserving depth/compat fallbacks if a device driver omits strict combinations.
 */
object EglRecordableConfigSpec {
    // Numeric constants mirror android.opengl.EGLExt so unit tests run cleanly on JVM too
    const val EGL_OPENGL_ES3_BIT_KHR_VALUE = 0x0040
    const val EGL_RECORDABLE_ANDROID_VALUE = 0x3142

    fun buildAttributeTiers(): List<EglConfigTier> = listOf(
        EglConfigTier(
            name = "Tier1_ES3_KHR_RGBA8_Depth16_Recordable",
            attributes = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR_VALUE,
                EGL_RECORDABLE_ANDROID_VALUE, 1,
                EGL14.EGL_NONE
            )
        ),
        EglConfigTier(
            name = "Tier2_ES3_KHR_RGBA8_Depth0_Recordable",
            attributes = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR_VALUE,
                EGL_RECORDABLE_ANDROID_VALUE, 1,
                EGL14.EGL_NONE
            )
        ),
        EglConfigTier(
            name = "Tier3_ES2_BIT_RGBA8_Depth16_Recordable",
            attributes = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID_VALUE, 1,
                EGL14.EGL_NONE
            )
        ),
        EglConfigTier(
            name = "Tier4_ES2_BIT_RGBA8_Minimal_Recordable",
            attributes = intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID_VALUE, 1,
                EGL14.EGL_NONE
            )
        )
    )

    fun chooseRecordableConfig(eglDisplay: EGLDisplay): EglConfigSelectionResult? {
        val tiers = buildAttributeTiers()
        // Touch EGLExt constants to ensure alignment with platform SDK
        check(EGLExt.EGL_RECORDABLE_ANDROID == EGL_RECORDABLE_ANDROID_VALUE)
        check(EGLExt.EGL_OPENGL_ES3_BIT_KHR == EGL_OPENGL_ES3_BIT_KHR_VALUE)

        for (tier in tiers) {
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            val matched = try {
                EGL14.eglChooseConfig(eglDisplay, tier.attributes, 0, configs, 0, 1, numConfigs, 0)
            } catch (e: Exception) {
                Log.w(TAG_EGL, "${tier.name} threw exception: ${e.message}", e)
                false
            }
            if (matched && numConfigs[0] > 0 && configs[0] != null) {
                Log.d(TAG_EGL, "Selected recordable EGLConfig: ${tier.name}")
                return EglConfigSelectionResult(configs[0]!!, tier.name)
            } else {
                val err = runCatching { EGL14.eglGetError() }.getOrDefault(EGL14.EGL_SUCCESS)
                Log.w(
                    TAG_EGL,
                    "Config ${tier.name} unavailable (matched=$matched count=${numConfigs[0]} ${EglErrorHelper.decodeEglError(err)})"
                )
            }
        }
        return null
    }
}

object MediaCodecSurfaceValidator {
    fun isSurfaceUsable(surface: Surface?): Boolean {
        if (surface == null) return false
        return runCatching { surface.isValid }.getOrDefault(false)
    }
}
