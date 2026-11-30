package com.example.platform.render

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.roundToInt

/**
 * Industry-standard hook interface for On-Device AI Super Resolution (e.g., RealCUGAN / ncnn / Vulkan).
 * The export pipeline delegates post-rendered frames through this contract when a native AI engine
 * is attached (`isNativeAiBacked = true`), or uses the zero-copy OpenGL ES 3.0 Unsharp Mask pass
 * on GPU (`isNativeAiBacked = false`) while also supporting `processFrameWithAI(Bitmap)` directly.
 */
interface AiUpscalerHook {
    val engineName: String
    val isNativeAiBacked: Boolean

    /**
     * Enhances a rendered video frame Bitmap using Super Resolution / sharpening.
     * Swap this implementation with RealCUGAN native SDK without changing ExportPipeline.
     */
    suspend fun processFrameWithAI(input: Bitmap): Bitmap
}

/**
 * Default offline implementation pairing zero-copy OpenGL ES 3.0 Unsharp Mask shaders
 * in the render pipeline with a deterministic CPU Unsharp Mask fallback for Bitmap invocations.
 */
class OpenGlShaderUpscalerHook(
    private val strength: Float = 0.65f
) : AiUpscalerHook {

    override val engineName: String = "OpenGL-ES3-UnsharpMask"
    override val isNativeAiBacked: Boolean = false

    override suspend fun processFrameWithAI(input: Bitmap): Bitmap {
        val w = input.width
        val h = input.height
        if (w < 3 || h < 3) return input.copy(input.config ?: Bitmap.Config.ARGB_8888, false)

        val src = IntArray(w * h)
        val dst = IntArray(w * h)
        input.getPixels(src, 0, w, 0, 0, w, h)

        val k = strength.coerceIn(0f, 1.5f)
        for (y in 0 until h) {
            val ym = (y - 1).coerceAtLeast(0)
            val yp = (y + 1).coerceAtMost(h - 1)
            for (x in 0 until w) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(w - 1)
                val idx = y * w + x
                val c = src[idx]
                val n = src[ym * w + x]
                val s = src[yp * w + x]
                val wPx = src[y * w + xm]
                val ePx = src[y * w + xp]

                val blurR = (Color.red(n) + Color.red(s) + Color.red(wPx) + Color.red(ePx)) * 0.25f
                val blurG = (Color.green(n) + Color.green(s) + Color.green(wPx) + Color.green(ePx)) * 0.25f
                val blurB = (Color.blue(n) + Color.blue(s) + Color.blue(wPx) + Color.blue(ePx)) * 0.25f

                val r = (Color.red(c) + (Color.red(c) - blurR) * k).roundToInt().coerceIn(0, 255)
                val g = (Color.green(c) + (Color.green(c) - blurG) * k).roundToInt().coerceIn(0, 255)
                val b = (Color.blue(c) + (Color.blue(c) - blurB) * k).roundToInt().coerceIn(0, 255)
                val a = Color.alpha(c)
                dst[idx] = Color.argb(a, r, g, b)
            }
        }

        val out = Bitmap.createBitmap(w, h, input.config ?: Bitmap.Config.ARGB_8888)
        out.setPixels(dst, 0, w, 0, 0, w, h)
        return out
    }
}
