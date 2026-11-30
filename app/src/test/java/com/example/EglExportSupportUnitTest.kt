package com.example

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.view.Surface
import com.example.platform.render.EglErrorHelper
import com.example.platform.render.EglRecordableConfigSpec
import com.example.platform.render.MediaCodecSurfaceValidator
import com.example.platform.render.SharedEglContextBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EglExportSupportUnitTest {

    @Test
    fun decodeEglError_mapsAllStandardKhronosCodesAndUnknownHex() {
        assertEquals("EGL_SUCCESS", EglErrorHelper.decodeEglError(EGL14.EGL_SUCCESS))
        assertEquals("EGL_NOT_INITIALIZED", EglErrorHelper.decodeEglError(EGL14.EGL_NOT_INITIALIZED))
        assertEquals("EGL_BAD_ACCESS", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_ACCESS))
        assertEquals("EGL_BAD_ALLOC", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_ALLOC))
        assertEquals("EGL_BAD_ATTRIBUTE", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_ATTRIBUTE))
        assertEquals("EGL_BAD_CONFIG", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_CONFIG))
        assertEquals("EGL_BAD_CONTEXT", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_CONTEXT))
        assertEquals("EGL_BAD_CURRENT_SURFACE", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_CURRENT_SURFACE))
        assertEquals("EGL_BAD_DISPLAY", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_DISPLAY))
        assertEquals("EGL_BAD_MATCH", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_MATCH))
        assertEquals("EGL_BAD_NATIVE_PIXMAP", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_NATIVE_PIXMAP))
        assertEquals("EGL_BAD_NATIVE_WINDOW", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_NATIVE_WINDOW))
        assertEquals("EGL_BAD_PARAMETER", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_PARAMETER))
        assertEquals("EGL_BAD_SURFACE", EglErrorHelper.decodeEglError(EGL14.EGL_BAD_SURFACE))
        assertEquals("EGL_CONTEXT_LOST", EglErrorHelper.decodeEglError(EGL14.EGL_CONTEXT_LOST))
        assertEquals("EGL_UNKNOWN_0x3FFF", EglErrorHelper.decodeEglError(0x3FFF))
    }

    @Test
    fun formatEglFailure_includesOperationSymbolHexAndDetail() {
        val msg = EglErrorHelper.formatEglFailure("eglSwapBuffers", EGL14.EGL_BAD_SURFACE, "frame=42")
        assertTrue(msg.contains("eglSwapBuffers failed"))
        assertTrue(msg.contains("EGL_BAD_SURFACE"))
        assertTrue(msg.contains("0x300D"))
        assertTrue(msg.contains("frame=42"))
    }

    @Test
    fun recordableConfigTiers_prioritizeEs3BitKhrAndRecordableAndroidWithSafeFallbacks() {
        val tiers = EglRecordableConfigSpec.buildAttributeTiers()
        assertEquals(4, tiers.size)

        // Verify constants align with Android platform EGLExt
        assertEquals(EGLExt.EGL_RECORDABLE_ANDROID, EglRecordableConfigSpec.EGL_RECORDABLE_ANDROID_VALUE)
        assertEquals(EGLExt.EGL_OPENGL_ES3_BIT_KHR, EglRecordableConfigSpec.EGL_OPENGL_ES3_BIT_KHR_VALUE)

        val tier1Pairs = toAttribPairs(tiers[0].attributes)
        assertEquals(8, tier1Pairs[EGL14.EGL_RED_SIZE])
        assertEquals(8, tier1Pairs[EGL14.EGL_GREEN_SIZE])
        assertEquals(8, tier1Pairs[EGL14.EGL_BLUE_SIZE])
        assertEquals(8, tier1Pairs[EGL14.EGL_ALPHA_SIZE])
        assertEquals(16, tier1Pairs[EGL14.EGL_DEPTH_SIZE])
        assertEquals(EGLExt.EGL_OPENGL_ES3_BIT_KHR, tier1Pairs[EGL14.EGL_RENDERABLE_TYPE])
        assertEquals(1, tier1Pairs[EGLExt.EGL_RECORDABLE_ANDROID])

        // All fallback tiers must keep EGL_WINDOW_BIT, RGBA8888, EGL_RECORDABLE_ANDROID=1, and EGL_NONE sentinel
        for (tier in tiers) {
            assertEquals("Missing EGL_NONE terminator in ${tier.name}", EGL14.EGL_NONE, tier.attributes.last())
            val pairs = toAttribPairs(tier.attributes)
            assertEquals(EGL14.EGL_WINDOW_BIT, pairs[EGL14.EGL_SURFACE_TYPE])
            assertEquals(8, pairs[EGL14.EGL_RED_SIZE])
            assertEquals(8, pairs[EGL14.EGL_ALPHA_SIZE])
            assertEquals(1, pairs[EGLExt.EGL_RECORDABLE_ANDROID])
        }

        val tier2Pairs = toAttribPairs(tiers[1].attributes)
        assertEquals(EGLExt.EGL_OPENGL_ES3_BIT_KHR, tier2Pairs[EGL14.EGL_RENDERABLE_TYPE])
        assertFalse(tier2Pairs.containsKey(EGL14.EGL_DEPTH_SIZE))

        val tier3Pairs = toAttribPairs(tiers[2].attributes)
        assertEquals(EGL14.EGL_OPENGL_ES2_BIT, tier3Pairs[EGL14.EGL_RENDERABLE_TYPE])
        assertEquals(16, tier3Pairs[EGL14.EGL_DEPTH_SIZE])
    }

    @Test
    fun surfaceValidator_rejectsNullAndReleasedSurfaces_andAcceptsActiveSurface() {
        assertFalse(MediaCodecSurfaceValidator.isSurfaceUsable(null))

        val tex = SurfaceTexture(0)
        val surface = Surface(tex)
        assertTrue(MediaCodecSurfaceValidator.isSurfaceUsable(surface))

        surface.release()
        tex.release()
        assertFalse(MediaCodecSurfaceValidator.isSurfaceUsable(surface))
    }

    @Test
    fun sharedEglContextBridge_resolvesAndInvalidatesSafely() {
        SharedEglContextBridge.invalidateCapturedContext()
        assertFalse(SharedEglContextBridge.hasCapturedContext())
        val fallback = SharedEglContextBridge.resolveShareContextOrNull(null)
        org.junit.Assert.assertNull(fallback)
    }

    private fun toAttribPairs(attribs: IntArray): Map<Int, Int> {
        val map = linkedMapOf<Int, Int>()
        var i = 0
        while (i + 1 < attribs.size && attribs[i] != EGL14.EGL_NONE) {
            map[attribs[i]] = attribs[i + 1]
            i += 2
        }
        return map
    }
}
