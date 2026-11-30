package com.example.core.model

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Resolution tiers supported by the CapCut-inspired Export Settings sheet.
 * 2K and 4K carry the Pro Crown indicator (unlocked temporarily for free during Beta).
 */
enum class ResolutionTier(
    val id: String,
    val label: String,
    val shortEdgePx: Int,
    val isProCrown: Boolean
) {
    P480("480p", "480p", 480, false),
    P720("720p", "720p", 720, false),
    P1080("1080p", "1080p", 1080, false),
    K2("2k", "2K", 1440, true),
    K4("4k", "4K", 2160, true);

    /**
     * Scales width & height from the active FormatPreset aspect ratio and enforces
     * even pixel counts (% 2 == 0) required by H.264 MediaCodec surfaces.
     */
    fun computeDimensions(aspectRatio: Float): Pair<Int, Int> {
        val safeAspect = aspectRatio.coerceIn(0.25f, 4.0f)
        return if (safeAspect <= 1.0f) {
            val w = ensureEven(shortEdgePx)
            val h = ensureEven((shortEdgePx / safeAspect).roundToInt())
            w to h
        } else {
            val h = ensureEven(shortEdgePx)
            val w = ensureEven((shortEdgePx * safeAspect).roundToInt())
            w to h
        }
    }

    companion object {
        fun ensureEven(px: Int): Int {
            val coerced = px.coerceAtLeast(2)
            return if (coerced % 2 == 0) coerced else coerced + 1
        }

        fun fromIndex(index: Int): ResolutionTier =
            entries[index.coerceIn(0, entries.lastIndex)]
    }
}

/**
 * Single source of truth for user-configured export parameters passed into
 * HardwareFpsProbe, FileSizeEstimator, OpenGL shaders, and MediaCodec.
 */
data class ExportSettings(
    val resolutionTier: ResolutionTier = ResolutionTier.P1080,
    val fps: Int = 60,
    val videoBitrateMbps: Int = 20,
    val audioBitrateKbps: Int = 192,
    val superResolutionEnabled: Boolean = false,
    val opticalFlowEnabled: Boolean = false
) {
    companion object {
        val SUPPORTED_FPS_OPTIONS: List<Int> = listOf(24, 30, 60, 90, 120, 144)
        val VIDEO_BITRATE_STEPS_MBPS: List<Int> = listOf(5, 10, 20, 50, 100)
        val AUDIO_BITRATE_OPTIONS_KBPS: List<Int> = listOf(128, 192, 320)

        fun defaultForPreset(preset: FormatPreset): ExportSettings {
            val tier = ResolutionTier.P1080
            val fps = preset.defaultFps.coerceIn(24, 60)
            val dims = tier.computeDimensions(preset.aspectRatio)
            val recMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, fps)
            return ExportSettings(
                resolutionTier = tier,
                fps = fps,
                videoBitrateMbps = recMbps,
                audioBitrateKbps = 192,
                superResolutionEnabled = false,
                opticalFlowEnabled = false
            )
        }
    }
}

data class HardwareFpsSupport(
    val width: Int,
    val height: Int,
    val fpsSupport: Map<Int, Boolean>,
    val maxSupportedFps: Int,
    val encoderName: String = "",
    val isProbing: Boolean = false
) {
    fun isSupported(fps: Int): Boolean = fpsSupport[fps] ?: (fps <= 30)

    fun highestSupportedFps(): Int =
        fpsSupport.entries.filter { it.value }.maxOfOrNull { it.key } ?: 30

    companion object {
        fun baselineFallback(width: Int, height: Int, probing: Boolean = false): HardwareFpsSupport {
            val map = ExportSettings.SUPPORTED_FPS_OPTIONS.associateWith { it <= 60 }
            return HardwareFpsSupport(
                width = width,
                height = height,
                fpsSupport = map,
                maxSupportedFps = 60,
                encoderName = "AVC Baseline",
                isProbing = probing
            )
        }
    }
}

/**
 * Deterministic math for bitrate recommendations and real-time file size estimates.
 */
object ExportSizeEstimator {

    /**
     * Recommends one of [5, 10, 20, 50, 100] Mbps from (Resolution x FPS) throughput.
     */
    fun recommendedVideoBitrateMbps(width: Int, height: Int, fps: Int): Int {
        val pixelsPerSec = max(2, width).toDouble() * max(2, height).toDouble() * max(1, fps).toDouble()
        // Calibrated around ~0.16 bits per pixel for crisp H.264 visualizer motion
        val rawMbps = (pixelsPerSec * 0.16) / 1_000_000.0
        return when {
            rawMbps < 7.5 -> 5
            rawMbps < 15.0 -> 10
            rawMbps < 35.0 -> 20
            rawMbps < 75.0 -> 50
            else -> 100
        }
    }

    /**
     * Exact specification formula:
     * ((Bitrate_Video_kbps + Bitrate_Audio_kbps) * Duration_Seconds) / 8 / 1000 -> MB
     */
    fun estimatedFileSizeMb(
        videoBitrateMbps: Int,
        audioBitrateKbps: Int,
        durationMs: Long,
        includeAudio: Boolean = true
    ): Double {
        val videoKbps = max(1, videoBitrateMbps).toDouble() * 1000.0
        val audioKbps = if (includeAudio) max(0, audioBitrateKbps).toDouble() else 0.0
        val durationSec = max(1L, durationMs).toDouble() / 1000.0
        return ((videoKbps + audioKbps) * durationSec) / 8.0 / 1000.0
    }
}
