package com.example

import com.example.core.model.ExportSettings
import com.example.core.model.ExportSizeEstimator
import com.example.core.model.FormatPreset
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.ResolutionTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSettingsUnitTest {

    @Test
    fun resolutionTiers_produceEvenDimensionsForAllAspectRatiosAndCrownFlags() {
        assertFalse(ResolutionTier.P480.isProCrown)
        assertFalse(ResolutionTier.P720.isProCrown)
        assertFalse(ResolutionTier.P1080.isProCrown)
        assertTrue(ResolutionTier.K2.isProCrown)
        assertTrue(ResolutionTier.K4.isProCrown)

        for (tier in ResolutionTier.entries) {
            for (preset in FormatPreset.entries) {
                val (w, h) = tier.computeDimensions(preset.aspectRatio)
                assertTrue("Width must be even for $tier / $preset, got $w", w % 2 == 0)
                assertTrue("Height must be even for $tier / $preset, got $h", h % 2 == 0)
                assertTrue("Dimensions must be positive", w >= 480 && h >= 480)
            }
        }

        // Spot check canonical 9:16 and 16:9 pairs
        assertEquals(1080 to 1920, ResolutionTier.P1080.computeDimensions(9f / 16f))
        assertEquals(2160 to 3840, ResolutionTier.K4.computeDimensions(9f / 16f))
        assertEquals(3840 to 2160, ResolutionTier.K4.computeDimensions(16f / 9f))
        assertEquals(1440 to 1440, ResolutionTier.K2.computeDimensions(1f))
    }

    @Test
    fun recommendedBitrateScalesWithResolutionAndFps() {
        val sd30 = ExportSizeEstimator.recommendedVideoBitrateMbps(480, 854, 30)
        val hd60 = ExportSizeEstimator.recommendedVideoBitrateMbps(1080, 1920, 60)
        val uhd60 = ExportSizeEstimator.recommendedVideoBitrateMbps(2160, 3840, 60)

        assertEquals(5, sd30)
        assertEquals(20, hd60)
        assertEquals(100, uhd60)
        assertTrue(uhd60 > hd60 && hd60 > sd30)
    }

    @Test
    fun fileSizeEstimatorMatchesExactBitrateDurationFormula() {
        // Formula: ((Video_kbps + Audio_kbps) * Duration_sec) / 8 / 1000
        // 20 Mbps = 20_000 kbps; Audio = 320 kbps; Duration = 10_000 ms (10s)
        // ((20_000 + 320) * 10) / 8 / 1000 = 25.4 MB
        val mbWithAudio = ExportSizeEstimator.estimatedFileSizeMb(
            videoBitrateMbps = 20,
            audioBitrateKbps = 320,
            durationMs = 10_000L,
            includeAudio = true
        )
        assertEquals(25.4, mbWithAudio, 0.001)

        // Without audio: (20_000 * 10) / 8 / 1000 = 25.0 MB
        val mbVideoOnly = ExportSizeEstimator.estimatedFileSizeMb(
            videoBitrateMbps = 20,
            audioBitrateKbps = 320,
            durationMs = 10_000L,
            includeAudio = false
        )
        assertEquals(25.0, mbVideoOnly, 0.001)
    }

    @Test
    fun hardwareFpsSupportIdentifiesHighestSupportedFallback() {
        val hw = HardwareFpsSupport(
            width = 2160,
            height = 3840,
            fpsSupport = mapOf(24 to true, 30 to true, 60 to true, 90 to false, 120 to false, 144 to false),
            maxSupportedFps = 60,
            encoderName = "OMX.qcom.video.encoder.avc"
        )
        assertTrue(hw.isSupported(60))
        assertFalse(hw.isSupported(120))
        assertFalse(hw.isSupported(144))
        assertEquals(60, hw.highestSupportedFps())
        assertEquals(listOf(24, 30, 60, 90, 120, 144), ExportSettings.SUPPORTED_FPS_OPTIONS)
    }

    @Test
    fun defaultForPresetUsesFullHd1080ForAllPresets() {
        for (preset in FormatPreset.entries) {
            val defaults = ExportSettings.defaultForPreset(preset)
            assertEquals("Expected P1080 default for $preset", ResolutionTier.P1080, defaults.resolutionTier)
            assertEquals(preset.defaultFps, defaults.fps)
        }
    }
}
