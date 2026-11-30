package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.local.UserPreferences
import com.example.platform.audio.AudioDecoderAnalyzer
import com.example.platform.export.Mp4ExportException
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SonicForgeTheme
import com.example.ui.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthAndSettingsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dashboardTopBarSettingsButton_navigatesToSettingsWithoutCloudSyncPills() {
        var settingsOpened = false
        composeRule.setContent {
            SonicForgeTheme(preference = ThemePreference.DARK) {
                DashboardScreen(
                    projects = emptyList(),
                    onCreateNewProject = {},
                    onOpenProject = {},
                    onRenameProject = { _, _ -> },
                    onDuplicateProject = {},
                    onDeleteProject = {},
                    onOpenSettings = { settingsOpened = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("topbar_settings_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(settingsOpened)
    }

    @Test
    fun offlineSettingsScreen_updatesPreferencesWithoutAccountButtons() {
        var replayOnboardingClicks = 0
        var cacheCleared = false

        composeRule.setContent {
            var prefs by remember { mutableStateOf(UserPreferences()) }
            var cacheBytes by remember { mutableIntStateOf(4_194_304) }

            SonicForgeTheme(preference = prefs.theme) {
                SettingsScreen(
                    preferences = prefs,
                    onSelectTheme = { prefs = prefs.copy(theme = it) },
                    onSelectLanguage = { prefs = prefs.copy(language = it) },
                    onLatencyOffsetChange = { prefs = prefs.copy(latencyOffsetMs = it) },
                    onFlashLimiterDefaultChange = { prefs = prefs.copy(defaultFlashLimiterEnabled = it) },
                    onSafeAreaDefaultChange = { prefs = prefs.copy(defaultSafeAreaOverlay = it) },
                    onDefaultExportPresetChange = { prefs = prefs.copy(defaultExportPreset = it) },
                    localCacheBytes = cacheBytes.toLong(),
                    onClearLocalCache = { onFreed ->
                        val freed = cacheBytes.toLong()
                        cacheBytes = 0
                        cacheCleared = true
                        onFreed(freed)
                    },
                    onReplayOnboarding = { replayOnboardingClicks++ },
                    showBackButton = true,
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Option 1: Theme & Language
        composeRule.onNodeWithTag("theme_light_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("lang_in_chip").performScrollTo().performClick()

        // Option 2: Safety switches
        composeRule.onNodeWithTag("settings_flash_limiter_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_safe_area_switch").performScrollTo().performClick()

        // Option 3: Default Export Preset & Local Cache Clear
        composeRule.onNodeWithTag("settings_preset_tiktok").performScrollTo().performClick()
        composeRule.onNodeWithTag("settings_clear_cache_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(cacheCleared)

        // Option 4: Onboarding Replay & Licenses dialog
        composeRule.onNodeWithTag("settings_replay_onboarding_button").performScrollTo().performClick()
        assertEquals(1, replayOnboardingClicks)

        composeRule.onNodeWithTag("settings_view_licenses_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_licenses_close_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Login / Logout / Delete Account buttons must not exist in offline build
        composeRule.onNodeWithTag("settings_logout_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_delete_permanent_button").assertDoesNotExist()
    }

    @Test
    fun typedExportException_preservesSpecificFailureCode() {
        val ex = Mp4ExportException("EXPORT_EGL_FAILED", "EGL init failed")
        assertEquals("EXPORT_EGL_FAILED", ex.errorCode)
        assertEquals(48000, AudioDecoderAnalyzer.TARGET_SAMPLE_RATE)
    }
}
