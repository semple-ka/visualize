package com.example

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.core.model.ExportSettings
import com.example.core.model.ExportSizeEstimator
import com.example.core.model.FormatPreset
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.ResolutionTier
import com.example.platform.render.OpenGlShaderUpscalerHook
import com.example.ui.screens.ExportBottomSummaryBar
import com.example.ui.screens.ExportSettingsStudioPanel
import com.example.ui.theme.SonicForgeTheme
import com.example.ui.theme.ThemePreference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportSettingsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportSettingsPanel_enforcesHardwareFpsChecksUpdatesSizeAndTogglesProShaders() {
        var latestSettings = ExportSettings(
            resolutionTier = ResolutionTier.P1080,
            fps = 30,
            videoBitrateMbps = 10,
            audioBitrateKbps = 192
        )
        var exportClicked = false

        val restrictedHardware = HardwareFpsSupport(
            width = 1080,
            height = 1920,
            fpsSupport = mapOf(
                24 to true,
                30 to true,
                60 to true,
                90 to false,
                120 to false,
                144 to false
            ),
            maxSupportedFps = 60,
            encoderName = "c2.test.avc.encoder",
            isProbing = false
        )

        composeRule.setContent {
            var preset by remember { mutableStateOf(FormatPreset.CANVAS) }
            var settings by remember { mutableStateOf(latestSettings) }

            SonicForgeTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ExportSettingsStudioPanel(
                        activePreset = preset,
                        exportSettings = settings,
                        hardwareSupport = restrictedHardware,
                        isRunning = false,
                        onSelectPreset = { preset = it },
                        onSelectResolutionTier = { tier ->
                            val dims = tier.computeDimensions(preset.aspectRatio)
                            val rec = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, settings.fps)
                            settings = settings.copy(resolutionTier = tier, videoBitrateMbps = rec)
                            latestSettings = settings
                        },
                        onSelectFps = { fps ->
                            val dims = settings.resolutionTier.computeDimensions(preset.aspectRatio)
                            val rec = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, fps)
                            settings = settings.copy(fps = fps, videoBitrateMbps = rec)
                            latestSettings = settings
                        },
                        onSelectVideoBitrateMbps = { mbps ->
                            settings = settings.copy(videoBitrateMbps = mbps)
                            latestSettings = settings
                        },
                        onSelectAudioBitrateKbps = { kbps ->
                            settings = settings.copy(audioBitrateKbps = kbps)
                            latestSettings = settings
                        },
                        onToggleSuperResolution = { en ->
                            settings = settings.copy(superResolutionEnabled = en)
                            latestSettings = settings
                        },
                        onToggleOpticalFlow = { en ->
                            settings = settings.copy(opticalFlowEnabled = en)
                            latestSettings = settings
                        }
                    )
                    ExportBottomSummaryBar(
                        preset = preset,
                        exportSettings = settings,
                        durationMs = 10_000L,
                        includeAudio = true,
                        showExportButton = true,
                        onStartExport = { exportClicked = true }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Beta/Pro restriction notices & crown badges are removed; 2K/4K options are directly available
        composeRule.onNodeWithTag("beta_pro_free_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("resolution_step_2k").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("resolution_step_4k").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("resolution_crown_2k", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("resolution_crown_4k", useUnmergedTree = true).assertDoesNotExist()

        // 2. Hardware capability probe disables unsupported high FPS & renders tooltip
        composeRule.onNodeWithTag("fps_chip_60").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("fps_chip_90").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("fps_chip_120").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("fps_chip_144").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("fps_unsupported_tooltip").performScrollTo().assertIsDisplayed()

        // 3. Initial estimate @ 10 Mbps + 192 kbps for 10s = ((10000 + 192)*10)/8/1000 = 12.74 MB -> 12.7 MB
        composeRule.onNodeWithTag("estimated_file_size_text").performScrollTo().assertTextContains("12.7", substring = true)

        // 4. Switching to 4K & 60 FPS updates recommended Mbps (100) and size estimate
        composeRule.onNodeWithTag("resolution_step_4k").performScrollTo().performClick()
        composeRule.onNodeWithTag("fps_chip_60").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(ResolutionTier.K4, latestSettings.resolutionTier)
        assertEquals(60, latestSettings.fps)
        composeRule.onNodeWithTag("recommended_bitrate_text").performScrollTo().assertTextContains("100", substring = true)

        // 5. Select 50 Mbps bitrate & 320 kbps audio -> ((50000+320)*10)/8/1000 = 62.9 MB
        composeRule.onNodeWithTag("bitrate_step_50").performScrollTo().performClick()
        composeRule.onNodeWithTag("audio_bitrate_dropdown").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_bitrate_option_320").performClick()
        composeRule.waitForIdle()
        assertEquals(50, latestSettings.videoBitrateMbps)
        assertEquals(320, latestSettings.audioBitrateKbps)
        composeRule.onNodeWithTag("estimated_file_size_text").performScrollTo().assertTextContains("62.9", substring = true)

        // 6. Toggle Super Resolution & Optical Flow, then click Export Video
        composeRule.onNodeWithTag("toggle_super_resolution").performScrollTo().performClick()
        composeRule.onNodeWithTag("toggle_optical_flow").performScrollTo().performClick()
        composeRule.onNodeWithTag("start_export_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(latestSettings.superResolutionEnabled)
        assertTrue(latestSettings.opticalFlowEnabled)
        assertTrue(exportClicked)
    }

    @Test
    fun aiUpscalerHook_processFrameWithAIReturnsEnhancedBitmap() = runBlocking {
        val hook = OpenGlShaderUpscalerHook(strength = 0.7f)
        val input = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        input.eraseColor(Color.rgb(40, 40, 80))
        input.setPixel(8, 8, Color.rgb(180, 200, 255))

        val output = hook.processFrameWithAI(input)
        assertFalse(output.isRecycled)
        assertEquals(16, output.width)
        assertEquals(16, output.height)
        // Center bright pixel should become crisper (brighter than 180)
        assertTrue(Color.red(output.getPixel(8, 8)) >= 180)
        input.recycle()
        output.recycle()
    }
}
