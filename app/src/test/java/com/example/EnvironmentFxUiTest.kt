package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.model.BackdropEffectsConfig
import com.example.core.model.BackdropMode
import com.example.core.model.CoverFitMode
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.ProjectState
import com.example.core.model.SceneRenderSnapshot
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.TwoDTemplateConfig
import com.example.core.model.VisualMode
import com.example.data.local.JsonCodec
import com.example.data.local.JsonCodec.toDomain
import com.example.data.local.JsonCodec.toEntity
import com.example.data.local.StudioDatabase
import com.example.data.repository.StudioRepository
import com.example.platform.export.HardwareVideoCapabilityProbe
import com.example.platform.render.RenderDiagnosticsHudOverlay
import com.example.platform.render.RenderTelemetrySnapshot
import com.example.platform.render.VisualizerPreviewSurface
import com.example.ui.screens.EnvironmentFxStudioContent
import com.example.ui.screens.FiveToolEditorBar
import com.example.ui.screens.MiniPlayerBar
import com.example.ui.screens.ScenesTab
import com.example.ui.screens.TemplatePickerControlPanel
import com.example.ui.theme.SonicForgeTheme
import com.example.ui.theme.ThemePreference
import com.example.ui.viewmodel.BackdropImportState
import com.example.ui.viewmodel.StudioEditorViewModel
import com.example.ui.viewmodel.TemplatePickerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
class EnvironmentFxUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun scenesTab_rendersFxStudioLauncherAndFeaturedScenes() {
        var openedSheet = false
        var selectedScene = "gunungan_horizon"

        composeRule.setContent {
            var project by remember {
                mutableStateOf(
                    ProjectState(
                        id = "proj_fx",
                        ownerId = "u1",
                        title = "Demo",
                        audioHash = "h1",
                        audioUri = "",
                        durationMs = 10_000L
                    )
                )
            }
            SonicForgeTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ScenesTab(
                        project = project,
                        onSelectScene = { id ->
                            selectedScene = id
                            project = project.copy(
                                activeSceneId = id,
                                renderSnapshot = project.renderSnapshot.copy(sceneId = id)
                            )
                        },
                        onSelectPreset = {},
                        onOpenEnvironmentSheet = { openedSheet = true }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scenes_tab_open_fx_sheet_button").performScrollTo().performClick()
        assertTrue(openedSheet)

        composeRule.onNodeWithTag("scene_card_gunungan_horizon").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("scene_card_harmonic_sphere").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("harmonic_sphere", selectedScene)

        composeRule.onNodeWithTag("scene_card_neon_stage").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("neon_stage", selectedScene)
    }

    @Test
    fun scenesTab_switchesBetweenThreeDAndTwoDLooks() {
        var selectedScene = "gunungan_horizon"

        composeRule.setContent {
            var project by remember {
                mutableStateOf(
                    ProjectState(
                        id = "proj_2d",
                        ownerId = "u1",
                        title = "Mode Switch",
                        audioHash = "h2d",
                        audioUri = "",
                        durationMs = 10_000L
                    )
                )
            }
            SonicForgeTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ScenesTab(
                        project = project,
                        onSelectScene = { id ->
                            selectedScene = id
                            project = project.copy(
                                activeSceneId = id,
                                renderSnapshot = project.renderSnapshot.copy(sceneId = id)
                            )
                        },
                        onSelectPreset = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mode_chip_2d").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("two_d_template_blob", selectedScene)

        composeRule.onNodeWithTag("scene_card_two_d_string_art").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("two_d_string_art", selectedScene)

        composeRule.onNodeWithTag("mode_chip_3d").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("gunungan_horizon", selectedScene)
    }

    @Test
    fun renderDiagnosticsHud_displaysGlMetrics() {
        composeRule.setContent {
            SonicForgeTheme(preference = ThemePreference.DARK) {
                RenderDiagnosticsHudOverlay(
                    telemetry = RenderTelemetrySnapshot(
                        fps = 60,
                        activeUnitId = "two-d/moire",
                        visualMode = VisualMode.TWO_D,
                        drawCalls = 1,
                        activeVbos = 1,
                        activeVaos = 1,
                        activePrograms = 1,
                        activeTextures = 0,
                        activeFbos = 0,
                        lastGlError = 0,
                        lastGlErrorHex = "NO_ERROR",
                        transitionCount = 4
                    )
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("render_diagnostics_hud").assertIsDisplayed()
    }

    @Test
    fun sceneRenderSnapshot_jsonRoundTripPreservesAllEnvironmentAndPostFxFields() {
        val snap = SceneRenderSnapshot(
            sceneId = "two_d_template_blob",
            visualMode = VisualMode.TWO_D,
            backdropMode = BackdropMode.CUSTOM_IMAGE,
            customBackdropUri = "https://example.com/stage.jpg",
            customBackdropLocalPath = "/data/user/0/com.example/files/backdrops/p_abc.jpg",
            customBackdropHash = "abcdef123456",
            backdropOpacity = 0.72f,
            foregroundBlendMode = ForegroundBlendMode.ALPHA_BLEND,
            dropShadowStrength = 0.48f,
            fogDensity = 0.81f,
            bloomIntensity = 0.90f,
            vignetteIntensity = 0.35f,
            templateConfig = TwoDTemplateConfig(
                templateKind = TemplateKind.HORNS,
                variant = TemplateVariant.V3_ACCENT,
                sizeScale = 1.35f,
                sensitivity = 1.25f,
                intensity = 1.15f,
                offsetX = 0.12f,
                offsetY = -0.18f,
                rotationDeg = 18f,
                coverFit = CoverFitMode.CROP,
                plateEnabled = false
            ),
                backdropEffects = BackdropEffectsConfig(
                dimFraction = 0.45f,
                blackAndWhite = true,
                negative = false,
                brightness = 0.12f,
                contrast = 1.25f,
                saturation = 1.4f,
                blurPx = 3.5f,
                customMediaFit = CoverFitMode.CONTAIN,
                backdropVideoMuted = false
            ),
            sourceVideoBackdropUri = "content://media/external/video/media/42",
            sourceVideoBackdropLocalPath = "/tmp/proj_src_hash.mp4",
            sourceVideoBackdropHash = "hash42"
        )
        val json = JsonCodec.sceneSnapshotToJson(snap)
        val decoded = JsonCodec.sceneSnapshotFromJson(json)
        assertEquals(snap, decoded)
        assertTrue(decoded.hasInputVideoBackdrop)
        assertFalse(decoded.isUsingInputVideoBackdrop)
    }

    @Test
    fun legacyTwoDMoire_autoMigratesToTemplateBlobOnLoad() {
        val base = ProjectState(
            id = "legacy_moire_1",
            ownerId = "local_studio",
            title = "Old Moire Track",
            audioHash = "h_old",
            audioUri = "",
            durationMs = 10_000L
        ).toEntity(dirty = false)
        val legacyEntity = base.copy(
            activeSceneId = "two_d_moire",
            sceneSnapshotJson = """{"sceneId":"two_d_moire","visualMode":"TWO_D"}"""
        )
        val domain = legacyEntity.toDomain()
        assertEquals("two_d_template_blob", domain.activeSceneId)
        assertEquals("two_d_template_blob", domain.renderSnapshot.sceneId)
        assertEquals(TemplateKind.BLOB, domain.renderSnapshot.templateConfig.templateKind)
    }

    @Test
    fun environmentFxStudio_updatesSceneBackdropBlendingAndPostFxSliders() {
        var clearedBackdrop = false
        var latestSnapshot = SceneRenderSnapshot()

        composeRule.setContent {
            var project by remember {
                mutableStateOf(
                    ProjectState(
                        id = "proj_fx_studio",
                        ownerId = "u1",
                        title = "Stage Track",
                        audioHash = "h2",
                        audioUri = "",
                        durationMs = 15_000L,
                        renderSnapshot = SceneRenderSnapshot(
                            customBackdropUri = "https://cdn.example.com/bg.jpg",
                            customBackdropLocalPath = "/tmp/bg.jpg",
                            customBackdropHash = "abc123"
                        )
                    )
                )
            }

            fun mutate(transform: (SceneRenderSnapshot) -> SceneRenderSnapshot) {
                val updated = transform(project.renderSnapshot)
                latestSnapshot = updated
                project = project.copy(
                    activeSceneId = updated.sceneId,
                    renderSnapshot = updated
                )
            }

            SonicForgeTheme(preference = ThemePreference.DARK) {
                EnvironmentFxStudioContent(
                    project = project,
                    backdropImportState = BackdropImportState.Idle,
                    onClose = {},
                    onSelectScene = { id -> mutate { it.copy(sceneId = id) } },
                    onSetBackdropMode = { mode -> mutate { it.copy(backdropMode = mode) } },
                    onImportCustomBackdrop = { uri ->
                        mutate {
                            it.copy(
                                backdropMode = BackdropMode.CUSTOM_IMAGE,
                                customBackdropUri = uri,
                                customBackdropLocalPath = "/tmp/imported.jpg"
                            )
                        }
                    },
                    onClearCustomBackdrop = {
                        clearedBackdrop = true
                        mutate {
                            it.copy(
                                backdropMode = BackdropMode.PROCEDURAL_GUNUNGAN,
                                customBackdropUri = "",
                                customBackdropLocalPath = ""
                            )
                        }
                    },
                    onDismissBackdropError = {},
                    onSetBackdropOpacity = { v -> mutate { it.copy(backdropOpacity = v) } },
                    onSetForegroundBlendMode = { m -> mutate { it.copy(foregroundBlendMode = m) } },
                    onSetDropShadowStrength = { v -> mutate { it.copy(dropShadowStrength = v) } },
                    onSetBloomIntensity = { v -> mutate { it.copy(bloomIntensity = v) } },
                    onSetFogDensity = { v -> mutate { it.copy(fogDensity = v) } },
                    onSetVignetteIntensity = { v -> mutate { it.copy(vignetteIntensity = v) } }
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Featured scene switching
        composeRule.onNodeWithTag("fx_scene_harmonic_sphere").performScrollTo().performClick()
        assertEquals("harmonic_sphere", latestSnapshot.sceneId)
        composeRule.onNodeWithTag("fx_scene_neon_stage").performScrollTo().performClick()
        assertEquals("neon_stage", latestSnapshot.sceneId)

        // 2. Local Gallery Backdrop button + opacity slider (URL input removed offline)
        composeRule.onNodeWithTag("upload_backdrop_gallery_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("paste_backdrop_url_button").assertDoesNotExist()
        composeRule.onNodeWithTag("backdrop_mode_custom").performScrollTo().performClick()
        assertEquals(BackdropMode.CUSTOM_IMAGE, latestSnapshot.backdropMode)
        composeRule.onNodeWithTag("backdrop_opacity_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.65f) }
        assertEquals(0.65f, latestSnapshot.backdropOpacity, 0.02f)

        // 3. Blending mode selection toggles Grounded Shadow slider
        composeRule.onNodeWithTag("blend_mode_alpha").performScrollTo().performClick()
        assertEquals(ForegroundBlendMode.ALPHA_BLEND, latestSnapshot.foregroundBlendMode)
        composeRule.onNodeWithTag("drop_shadow_slider").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("blend_mode_additive").performScrollTo().performClick()
        assertEquals(ForegroundBlendMode.ADDITIVE_GLOW, latestSnapshot.foregroundBlendMode)
        composeRule.onNodeWithTag("drop_shadow_slider").assertDoesNotExist()

        composeRule.onNodeWithTag("blend_mode_grounded").performScrollTo().performClick()
        assertEquals(ForegroundBlendMode.GROUNDED_SHADOW, latestSnapshot.foregroundBlendMode)

        // 4. Post-processing sliders (Bloom, Fog, Vignette)
        composeRule.onNodeWithTag("bloom_intensity_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.85f) }
        composeRule.onNodeWithTag("fog_density_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
        composeRule.onNodeWithTag("vignette_intensity_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.60f) }
        composeRule.waitForIdle()

        assertEquals(0.85f, latestSnapshot.bloomIntensity, 0.02f)
        assertEquals(0.25f, latestSnapshot.fogDensity, 0.02f)
        assertEquals(0.60f, latestSnapshot.vignetteIntensity, 0.02f)

        // 5. Clear custom backdrop restores procedural mode
        composeRule.onNodeWithTag("clear_backdrop_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(clearedBackdrop)
        assertEquals(BackdropMode.PROCEDURAL_GUNUNGAN, latestSnapshot.backdropMode)
    }

    @Test
    fun environmentFxStudio_in2DModeExposesSharedMediaBackdropsEffectsAndVideoMuteToggle() {
        var toggledMute = false
        var selectedDim = 0f
        var selectedBw = false
        var selectedNeg = false

        composeRule.setContent {
            val project = remember {
                ProjectState(
                    id = "proj_2d_fx",
                    ownerId = "u1",
                    title = "Ocean Track",
                    audioHash = "h2dfx",
                    audioUri = "",
                    durationMs = 20_000L,
                    activeSceneId = "two_d_template_blob",
                    renderSnapshot = SceneRenderSnapshot(
                        sceneId = "two_d_template_blob",
                        visualMode = VisualMode.TWO_D,
                        backdropMode = BackdropMode.CUSTOM_VIDEO,
                        customBackdropUri = "content://media/video/1",
                        customBackdropLocalPath = "/tmp/ocean.mp4",
                        backdropEffects = BackdropEffectsConfig(backdropVideoMuted = true)
                    )
                )
            }
            SonicForgeTheme(preference = ThemePreference.DARK) {
                EnvironmentFxStudioContent(
                    project = project,
                    backdropImportState = BackdropImportState.Idle,
                    onClose = {},
                    onSelectScene = {},
                    onSetBackdropMode = {},
                    onImportCustomBackdrop = {},
                    onClearCustomBackdrop = {},
                    onDismissBackdropError = {},
                    onSetBackdropOpacity = {},
                    onSetForegroundBlendMode = {},
                    onSetDropShadowStrength = {},
                    onSetBloomIntensity = {},
                    onSetFogDensity = {},
                    onSetVignetteIntensity = {},
                    onToggleBackdropVideoMuted = { toggledMute = true },
                    onSetBackdropDim = { selectedDim = it },
                    onSetBackdropBlackAndWhite = { selectedBw = it },
                    onSetBackdropNegative = { selectedNeg = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backdrop_mode_ocean").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("backdrop_mode_gradient").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("backdrop_mode_solid").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("fx_video_mute_toggle").performScrollTo().performClick()
        assertTrue(toggledMute)

        composeRule.onNodeWithTag("fx_bw_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("fx_negative_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("fx_dim_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.45f) }
        composeRule.waitForIdle()

        assertTrue(selectedBw)
        assertTrue(selectedNeg)
        assertEquals(0.45f, selectedDim, 0.03f)
    }

    @Test
    fun pickerControlsAndFiveToolBarRenderAndTriggerCallbacks() {
        var openedPicker = false
        var cancelled = false
        var noneApplied = false
        var applied = false

        composeRule.setContent {
            SonicForgeTheme(preference = ThemePreference.DARK) {
                Column {
                    MiniPlayerBar(
                        isPlaying = false,
                        playheadMs = 15_000L,
                        durationMs = 120_000L,
                        onTogglePlay = {},
                        onSeekToMs = {}
                    )
                    FiveToolEditorBar(
                        selectedTab = 0,
                        onOpenTemplatePicker = { openedPicker = true },
                        onSelectAudioTool = {},
                        onSelectSpectrumTool = {},
                        onOpenEffects = {},
                        onDone = {}
                    )
                    TemplatePickerControlPanel(
                        pickerState = TemplatePickerState(isOpen = true, categoryTab = 0, selectedCellIndex = 0),
                        activeSceneId = "two_d_template_blob",
                        onSelectCategory = {},
                        onSelectArtLook = {},
                        onCancel = { cancelled = true },
                        onNone = { noneApplied = true },
                        onApply = { applied = true }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mini_player_play_pause").assertIsDisplayed()
        composeRule.onNodeWithTag("mini_player_scrubber").assertIsDisplayed()
        composeRule.onNodeWithTag("tool_template_button").performClick()
        composeRule.onNodeWithTag("picker_cancel_button").performClick()
        composeRule.onNodeWithTag("picker_none_button").performClick()
        composeRule.onNodeWithTag("picker_apply_button").performClick()
        assertTrue(openedPicker)
        assertTrue(cancelled)
        assertTrue(noneApplied)
        assertTrue(applied)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun templatePickerViewModel_cancelZeroUndoApplySingleUndoAndDefaultVideoMuted() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val viewModelStore = ViewModelStore()
        try {
            val repo = StudioRepository(context = context, dao = db.studioDao())
            val project = ProjectState(
                id = "proj_picker_vm",
                ownerId = "local_studio",
                title = "Picker Flow",
                audioHash = "h_picker",
                audioUri = "",
                durationMs = 30_000L,
                activeSceneId = "two_d_template_blob"
            )
            repo.saveProjectLocal(project, bumpVersion = false)

            val fakeProbe = object : HardwareVideoCapabilityProbe {
                override suspend fun queryH264Support(width: Int, height: Int, fpsCandidates: List<Int>) =
                    HardwareFpsSupport.baselineFallback(width, height, probing = false)
            }
            val vm = StudioEditorViewModel(
                appContext = context,
                repository = repo,
                currentUserId = "local_studio",
                hardwareProbe = fakeProbe
            )
            viewModelStore.put("picker_vm", vm)

            vm.openProject(project.id, reducedMotionActive = false)
            val deadline = System.currentTimeMillis() + 5000L
            while (vm.project.value == null && System.currentTimeMillis() < deadline) {
                testScheduler.advanceUntilIdle()
                Thread.sleep(15)
            }
            testScheduler.advanceUntilIdle()

            // Default video mute is true
            assertTrue(vm.project.value!!.renderSnapshot.backdropEffects.backdropVideoMuted)

            // Open picker -> preview cells -> Cancel => reverts baseline with 0 undo steps
            assertFalse(vm.canUndo.value)
            vm.openTemplatePicker()
            vm.selectPickerTemplateCell(TemplateKind.TRIANGLE, TemplateVariant.V3_ACCENT)
            assertEquals("two_d_template_triangle", vm.project.value!!.activeSceneId)
            vm.cancelTemplatePicker()
            assertEquals("two_d_template_blob", vm.project.value!!.activeSceneId)
            assertFalse("Cancel should push 0 Undo steps", vm.canUndo.value)

            // Open picker -> select Horns V2 White -> Apply => commits exactly 1 Undo step
            vm.openTemplatePicker()
            vm.selectPickerTemplateCell(TemplateKind.HORNS, TemplateVariant.V2_WHITE)
            vm.applyTemplatePicker()
            assertEquals("two_d_template_horns", vm.project.value!!.activeSceneId)
            assertEquals(TemplateVariant.V2_WHITE, vm.project.value!!.renderSnapshot.templateConfig.variant)
            assertTrue("Apply should push 1 Undo step", vm.canUndo.value)

            // Single undo reverts back to baseline directly
            vm.undo()
            assertEquals("two_d_template_blob", vm.project.value!!.activeSceneId)
            assertFalse(vm.canUndo.value)

            // Apply None pushes 1 Undo step
            vm.openTemplatePicker()
            vm.applyNoneTemplate()
            assertEquals("two_d_template_none", vm.project.value!!.activeSceneId)
            assertTrue(vm.canUndo.value)
        } finally {
            viewModelStore.clear()
            testScheduler.advanceUntilIdle()
            Thread.sleep(60)
            testScheduler.advanceUntilIdle()
            db.close()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun studioEditorViewModel_inputVideoBackdropToggleReturnsToDefaultAndRestores() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val viewModelStore = ViewModelStore()
        try {
            val repo = StudioRepository(context = context, dao = db.studioDao())
            val srcVideoPath = "/tmp/test_input_video.mp4"
            val project = ProjectState(
                id = "proj_vid_bg_vm",
                ownerId = "local_studio",
                title = "Video Song",
                audioHash = "h_vid_bg",
                audioUri = "",
                durationMs = 20_000L,
                activeSceneId = "gunungan_horizon",
                renderSnapshot = SceneRenderSnapshot(
                    sceneId = "gunungan_horizon",
                    visualMode = VisualMode.THREE_D,
                    backdropMode = BackdropMode.CUSTOM_VIDEO,
                    customBackdropUri = "content://video/99",
                    customBackdropLocalPath = srcVideoPath,
                    customBackdropHash = "h_vid_bg",
                    sourceVideoBackdropUri = "content://video/99",
                    sourceVideoBackdropLocalPath = srcVideoPath,
                    sourceVideoBackdropHash = "h_vid_bg"
                )
            )
            repo.saveProjectLocal(project, bumpVersion = false)

            val fakeProbe = object : HardwareVideoCapabilityProbe {
                override suspend fun queryH264Support(width: Int, height: Int, fpsCandidates: List<Int>) =
                    HardwareFpsSupport.baselineFallback(width, height, probing = false)
            }
            val vm = StudioEditorViewModel(
                appContext = context,
                repository = repo,
                currentUserId = "local_studio",
                hardwareProbe = fakeProbe
            )
            viewModelStore.put("vid_bg_vm", vm)

            vm.openProject(project.id, reducedMotionActive = false)
            val deadline = System.currentTimeMillis() + 5000L
            while (vm.project.value == null && System.currentTimeMillis() < deadline) {
                testScheduler.advanceUntilIdle()
                Thread.sleep(15)
            }
            testScheduler.advanceUntilIdle()

            // Initially active as CUSTOM_VIDEO
            assertTrue(vm.project.value!!.renderSnapshot.isUsingInputVideoBackdrop)

            // Turning off manually returns 3D scene to PROCEDURAL_GUNUNGAN while keeping sourceVideoBackdrop available
            vm.setUseInputVideoBackdrop(false)
            assertEquals(BackdropMode.PROCEDURAL_GUNUNGAN, vm.project.value!!.renderSnapshot.backdropMode)
            assertTrue(vm.project.value!!.renderSnapshot.hasInputVideoBackdrop)
            assertFalse(vm.project.value!!.renderSnapshot.isUsingInputVideoBackdrop)

            // Toggling back on restores sent video backdrop
            vm.toggleInputVideoBackdrop()
            assertEquals(BackdropMode.CUSTOM_VIDEO, vm.project.value!!.renderSnapshot.backdropMode)
            assertTrue(vm.project.value!!.renderSnapshot.isUsingInputVideoBackdrop)

            // Switching to 2D and turning off returns to DEFAULT_OCEAN
            vm.setVisualMode(VisualMode.TWO_D)
            vm.toggleInputVideoBackdrop()
            assertEquals(BackdropMode.DEFAULT_OCEAN, vm.project.value!!.renderSnapshot.backdropMode)
        } finally {
            viewModelStore.clear()
            testScheduler.advanceUntilIdle()
            Thread.sleep(60)
            testScheduler.advanceUntilIdle()
            db.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun environmentFxStudio_togglesSentVideoBackgroundSwitch() {
        var latestUseVideoBg: Boolean? = null
        composeRule.setContent {
            var project by remember {
                mutableStateOf(
                    ProjectState(
                        id = "proj_fx_vid",
                        ownerId = "local_studio",
                        title = "Video Input",
                        audioHash = "h_vid",
                        audioUri = "",
                        durationMs = 15_000L,
                        renderSnapshot = SceneRenderSnapshot(
                            backdropMode = BackdropMode.CUSTOM_VIDEO,
                            customBackdropUri = "content://video/10",
                            customBackdropLocalPath = "/tmp/vid_src.mp4",
                            customBackdropHash = "h10",
                            sourceVideoBackdropUri = "content://video/10",
                            sourceVideoBackdropLocalPath = "/tmp/vid_src.mp4",
                            sourceVideoBackdropHash = "h10"
                        )
                    )
                )
            }
            SonicForgeTheme(preference = ThemePreference.DARK) {
                EnvironmentFxStudioContent(
                    project = project,
                    backdropImportState = BackdropImportState.Idle,
                    onClose = {},
                    onSelectScene = {},
                    onSetBackdropMode = {},
                    onImportCustomBackdrop = {},
                    onClearCustomBackdrop = {},
                    onDismissBackdropError = {},
                    onSetBackdropOpacity = {},
                    onSetForegroundBlendMode = {},
                    onSetDropShadowStrength = {},
                    onSetBloomIntensity = {},
                    onSetFogDensity = {},
                    onSetVignetteIntensity = {},
                    onSetUseInputVideoBackdrop = { enabled ->
                        latestUseVideoBg = enabled
                        project = project.copy(
                            renderSnapshot = project.renderSnapshot.copy(
                                backdropMode = if (enabled) BackdropMode.CUSTOM_VIDEO else BackdropMode.PROCEDURAL_GUNUNGAN
                            )
                        )
                    }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("fx_use_input_video_switch").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("fx_use_input_video_switch").performClick()
        composeRule.waitForIdle()
        assertEquals(false, latestUseVideoBg)
        composeRule.onNodeWithTag("fx_use_input_video_switch").assertIsOff()
    }

    @Test
    fun visualizerPreviewSurface_showsVideoBackdropToggleAndCallsCallback() {
        var toggleCount = 0
        composeRule.setContent {
            var useVideo by remember { mutableStateOf(true) }
            val project = ProjectState(
                id = "proj_preview_toggle",
                ownerId = "local_studio",
                title = "Preview Video Bg",
                audioHash = "h_pv",
                audioUri = "",
                durationMs = 15_000L,
                renderSnapshot = SceneRenderSnapshot(
                    backdropMode = if (useVideo) BackdropMode.CUSTOM_VIDEO else BackdropMode.PROCEDURAL_GUNUNGAN,
                    customBackdropUri = "content://video/5",
                    customBackdropLocalPath = "/tmp/pv_src.mp4",
                    customBackdropHash = "h_pv",
                    sourceVideoBackdropUri = "content://video/5",
                    sourceVideoBackdropLocalPath = "/tmp/pv_src.mp4",
                    sourceVideoBackdropHash = "h_pv"
                )
            )
            SonicForgeTheme(preference = ThemePreference.DARK) {
                Box(modifier = Modifier.size(360.dp, 640.dp)) {
                    VisualizerPreviewSurface(
                        project = project,
                        timeline = null,
                        currentTimeSec = 0f,
                        isPlaying = false,
                        showSafeAreaOverlay = false,
                        contentDescriptionText = "Preview",
                        safeAreaLabel = "Safe Area",
                        onFpsSample = {},
                        onToggleVideoMute = {},
                        onToggleVideoBackdrop = {
                            toggleCount++
                            useVideo = !useVideo
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preview_video_backdrop_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_video_mute_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_video_backdrop_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCount)
        composeRule.onNodeWithTag("preview_video_backdrop_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_video_mute_toggle").assertDoesNotExist()
    }
}
