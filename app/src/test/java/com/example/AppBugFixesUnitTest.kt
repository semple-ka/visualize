package com.example

import android.content.Context
import android.media.AudioFormat
import android.media.MediaFormat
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.engine.SimulationCheckpoint
import com.example.core.model.CanvasLoopMode
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.FormatPreset
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.KeyframeItem
import com.example.core.model.LimiterConfig
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import com.example.core.model.ProjectState
import com.example.core.model.ResolutionTier
import com.example.core.model.SceneRenderSnapshot
import com.example.core.model.TimelineFrame
import com.example.data.local.JsonCodec
import com.example.data.local.LanguagePreference
import com.example.data.local.StudioDatabase
import com.example.data.local.UserPreferencesStore
import com.example.data.repository.StudioRepository
import com.example.platform.audio.AudioDecoderAnalyzer
import com.example.platform.export.HardwareVideoCapabilityProbe
import com.example.platform.render.VisualizerPreviewSurface
import com.example.ui.screens.MappingTab
import com.example.ui.screens.SafetyTab
import com.example.ui.screens.TimelineTab
import com.example.ui.theme.SonicForgeTheme
import com.example.ui.theme.ThemePreference
import com.example.ui.viewmodel.ExportUiState
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.flow.first
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppBugFixesUnitTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun audioDecoder_decodesAllSupportedPcmEncodingsAccurately() {
        val out = FloatArray(8)

        // 1. 16-bit signed PCM
        val buf16 = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).apply {
            putShort(16384)
            putShort((-16384).toShort())
            flip()
        }
        assertEquals(2, AudioDecoderAnalyzer.estimateSampleCount(4, AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(2, AudioDecoderAnalyzer.decodePcmBufferToNormalizedFloats(buf16, AudioFormat.ENCODING_PCM_16BIT, out))
        assertEquals(0.5f, out[0], 0.001f)
        assertEquals(-0.5f, out[1], 0.001f)

        // 2. 32-bit float PCM (clamping NaN/Inf and >1.0)
        val bufFloat = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder()).apply {
            putFloat(0.25f)
            putFloat(-1.5f)
            putFloat(Float.NaN)
            flip()
        }
        assertEquals(3, AudioDecoderAnalyzer.estimateSampleCount(12, AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals(3, AudioDecoderAnalyzer.decodePcmBufferToNormalizedFloats(bufFloat, AudioFormat.ENCODING_PCM_FLOAT, out))
        assertEquals(0.25f, out[0], 1e-5f)
        assertEquals(-1.0f, out[1], 1e-5f)
        assertEquals(0.0f, out[2], 1e-5f)

        // 3. 32-bit integer PCM
        val buf32 = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).apply {
            putInt(1073741824) // +0.5
            putInt(-1073741824) // -0.5
            flip()
        }
        assertEquals(2, AudioDecoderAnalyzer.estimateSampleCount(8, AudioFormat.ENCODING_PCM_32BIT))
        assertEquals(2, AudioDecoderAnalyzer.decodePcmBufferToNormalizedFloats(buf32, AudioFormat.ENCODING_PCM_32BIT, out))
        assertEquals(0.5f, out[0], 0.001f)
        assertEquals(-0.5f, out[1], 0.001f)

        // 4. 24-bit packed little-endian PCM (0x400000 = +0.5, 0xC00000 = -0.5)
        val buf24 = ByteBuffer.allocate(6).apply {
            put(0x00.toByte()); put(0x00.toByte()); put(0x40.toByte())
            put(0x00.toByte()); put(0x00.toByte()); put(0xC0.toByte())
            flip()
        }
        assertEquals(2, AudioDecoderAnalyzer.estimateSampleCount(6, AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals(2, AudioDecoderAnalyzer.decodePcmBufferToNormalizedFloats(buf24, AudioFormat.ENCODING_PCM_24BIT_PACKED, out))
        assertEquals(0.5f, out[0], 0.001f)
        assertEquals(-0.5f, out[1], 0.001f)

        // 5. 8-bit unsigned PCM (192 -> +0.5, 64 -> -0.5)
        val buf8 = ByteBuffer.allocate(2).apply {
            put(192.toByte())
            put(64.toByte())
            flip()
        }
        assertEquals(2, AudioDecoderAnalyzer.estimateSampleCount(2, AudioFormat.ENCODING_PCM_8BIT))
        assertEquals(2, AudioDecoderAnalyzer.decodePcmBufferToNormalizedFloats(buf8, AudioFormat.ENCODING_PCM_8BIT, out))
        assertEquals(0.5f, out[0], 0.01f)
        assertEquals(-0.5f, out[1], 0.01f)

        // 6. MediaFormat KEY_PCM_ENCODING reader
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_RAW, 48000, 2)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, AudioDecoderAnalyzer.readPcmEncoding(fmt))
        fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, AudioDecoderAnalyzer.readPcmEncoding(fmt))
    }

    @Test
    fun userPreferencesAndOfflineProjectDeleteCleanup_workWithoutBackend() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = UserPreferencesStore(context)
        store.setTheme(ThemePreference.LIGHT)
        store.setLanguage(LanguagePreference.INDONESIAN)
        store.setLatencyOffsetMs(-45)
        store.setDefaultExportPreset(FormatPreset.YOUTUBE)

        val prefs = store.preferences.first()
        assertEquals(ThemePreference.LIGHT, prefs.theme)
        assertEquals(LanguagePreference.INDONESIAN, prefs.language)
        assertEquals(-45, prefs.latencyOffsetMs)
        assertEquals(FormatPreset.YOUTUBE, prefs.defaultExportPreset)

        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = StudioRepository(context = context, dao = db.studioDao())
            val backdropDir = File(context.filesDir, "backdrops").apply { mkdirs() }
            val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
            val backdropFile = File(backdropDir, "proj_del_1_abc.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val exportFile = File(exportDir, "proj_del_1_out.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }

            val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
            val localAudio = File(audioDir, "hash_del.audio").apply { writeBytes(byteArrayOf(7, 8, 9)) }

            val project = ProjectState(
                id = "proj_del_1",
                ownerId = "local_studio",
                title = "Delete Cleanup",
                audioHash = "hash_del",
                audioUri = "",
                durationMs = 4_000L,
                renderSnapshot = SceneRenderSnapshot(customBackdropLocalPath = backdropFile.absolutePath)
            )
            val sharedProject = project.copy(id = "proj_del_2", title = "Shared Audio")
            repo.saveProjectLocal(project, bumpVersion = false)
            repo.saveProjectLocal(sharedProject, bumpVersion = false)
            repo.saveExportCheckpoint(
                projectId = project.id,
                preset = FormatPreset.CANVAS,
                width = 1080,
                height = 1920,
                fps = 30,
                frameIndex = 30,
                totalFrames = 120,
                cp = SimulationCheckpoint(30L, 0.5f, 42, 0f, 0f, 0f, emptyList(), emptyList()),
                partialFilePath = exportFile.absolutePath
            )

            repo.deleteProject(project.id)
            assertNull(repo.getProject(project.id))
            assertNull(repo.loadExportCheckpoint(project.id))
            assertFalse(backdropFile.exists())
            assertFalse(exportFile.exists())
            assertTrue("Shared local audio file should be kept while proj_del_2 references hash_del", localAudio.exists())

            repo.deleteProject(sharedProject.id)
            assertFalse("Local audio file should be deleted after last referencing project is removed", localAudio.exists())
        } finally {
            db.close()
        }
    }

    @Test
    fun jsonCodec_timelineRoundTripPreservesAllFieldsAndFrames() {
        val timeline = FeatureTimelineV2(
            schemaVersion = 2,
            analysisVersion = 1,
            audioHash = "hash\"quote\\test",
            sampleRate = 48000,
            hopSize = 1024,
            hopSeconds = 1024f / 48000f,
            durationSeconds = 1.5f,
            bpmEstimate = 128.5f,
            peakClipCount = 3,
            beatGrid = listOf(0.0f, 0.46875f, 0.9375f),
            frames = listOf(
                TimelineFrame(0.0f, 0.8f, 0.4f, 0.3f, 0.2f, 0.1f, 0.7f, 0.5f, true, true, false, 0.4f, 128.5f, true),
                TimelineFrame(0.5f, 0.2f, 0.5f, 0.6f, 0.7f, 0.8f, 0.5f, 0.2f, false, false, true, 0.3f, 128.5f, false)
            )
        )
        val json = JsonCodec.timelineToJson(timeline)
        val decoded = JsonCodec.timelineFromJson(json)
        assertEquals(timeline.audioHash, decoded.audioHash)
        assertEquals(timeline.bpmEstimate, decoded.bpmEstimate, 1e-4f)
        assertEquals(timeline.beatGrid, decoded.beatGrid)
        assertEquals(timeline.frames.size, decoded.frames.size)
        assertEquals(timeline.frames[0], decoded.frames[0])
        assertEquals(timeline.frames[1], decoded.frames[1])
    }

    @Test
    fun studioEditorViewModel_recalculatesBitrateOnPresetChangeResetsAdaptiveQualityAndResetsTerminalExport() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val viewModelStore = ViewModelStore()
        try {
            val repo = StudioRepository(
                context = context,
                dao = db.studioDao()
            )
            val project = ProjectState(
                id = "proj_test_vm",
                ownerId = "u_vm",
                title = "VM Test",
                audioHash = "hash_vm",
                audioUri = "",
                durationMs = 10_000L,
                formatPreset = FormatPreset.CANVAS,
                resolutionWidth = 1080,
                resolutionHeight = 1920,
                fps = 30
            )
            val timeline = FeatureTimelineV2(
                audioHash = "hash_vm",
                hopSeconds = 1024f / 48000f,
                durationSeconds = 10f,
                bpmEstimate = 120f,
                peakClipCount = 0,
                beatGrid = emptyList(),
                frames = emptyList()
            )
            repo.cacheTimeline(timeline)
            repo.saveProjectLocal(project, bumpVersion = false)

            val fakeProbe = object : HardwareVideoCapabilityProbe {
                override suspend fun queryH264Support(
                    width: Int,
                    height: Int,
                    fpsCandidates: List<Int>
                ): HardwareFpsSupport {
                    return HardwareFpsSupport(
                        width = width,
                        height = height,
                        fpsSupport = mapOf(24 to true, 30 to true, 60 to true, 90 to false, 120 to false, 144 to false),
                        maxSupportedFps = 60,
                        encoderName = "c2.fake.avc",
                        isProbing = false
                    )
                }
            }

            val vm = StudioEditorViewModel(
                appContext = context,
                repository = repo,
                currentUserId = "u_vm",
                hardwareProbe = fakeProbe
            )
            viewModelStore.put("test_vm", vm)

            suspend fun awaitCondition(timeoutMs: Long = 5000L, check: () -> Boolean) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!check() && System.currentTimeMillis() < deadline) {
                    testScheduler.advanceUntilIdle()
                    Thread.sleep(15)
                }
                testScheduler.advanceUntilIdle()
            }

            vm.openProject(project.id, reducedMotionActive = false)
            awaitCondition { vm.project.value != null && vm.timeline.value != null && !vm.hardwareFpsSupport.value.isProbing }

            // Trigger adaptive reduced quality after 6 consecutive low FPS samples
            repeat(6) { vm.reportPreviewFps(20) }
            assertTrue(vm.adaptiveReducedQuality.value)

            // Reopening project resets adaptiveReducedQuality cleanly
            vm.openProject(project.id, reducedMotionActive = false)
            awaitCondition { vm.project.value != null && !vm.adaptiveReducedQuality.value && !vm.hardwareFpsSupport.value.isProbing }
            assertFalse(vm.adaptiveReducedQuality.value)

            // Switching to 4K @ 60fps then updating preset recalculates recommended video bitrate
            vm.setExportResolutionTier(ResolutionTier.K4)
            awaitCondition { !vm.hardwareFpsSupport.value.isProbing }
            vm.setExportFps(60)
            vm.updateFormatPreset(FormatPreset.YOUTUBE)
            awaitCondition { !vm.hardwareFpsSupport.value.isProbing }
            assertEquals(100, vm.exportSettings.value.videoBitrateMbps)
            assertEquals(3840, vm.project.value?.resolutionWidth)
            assertEquals(2160, vm.project.value?.resolutionHeight)

            // Running export in Robolectric without hardware GL/MediaCodec fails gracefully;
            // changing any setting clears Failed back to Idle so Export button works again.
            vm.startExport(resumeFromCheckpoint = false)
            awaitCondition { vm.exportState.value is ExportUiState.Failed || vm.exportState.value is ExportUiState.Succeeded }
            assertTrue("Expected Failed export state, got ${vm.exportState.value}", vm.exportState.value is ExportUiState.Failed)

            vm.setExportVideoBitrateMbps(50)
            assertEquals(ExportUiState.Idle, vm.exportState.value)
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
    fun visualizerPreviewSurface_displaysForLandscapeAndPortraitPresets() {
        val landscapeProject = ProjectState(
            id = "proj_yt",
            ownerId = "u1",
            title = "YouTube Landscape",
            audioHash = "h1",
            audioUri = "",
            durationMs = 5000L,
            formatPreset = FormatPreset.YOUTUBE
        )
        composeRule.setContent {
            SonicForgeTheme(preference = ThemePreference.DARK) {
                Box(modifier = Modifier.size(360.dp, 260.dp)) {
                    VisualizerPreviewSurface(
                        project = landscapeProject,
                        timeline = null,
                        currentTimeSec = 0f,
                        isPlaying = false,
                        showSafeAreaOverlay = false,
                        contentDescriptionText = "Preview Viewport",
                        safeAreaLabel = "Safe Area",
                        onFpsSample = {},
                        adaptiveReducedQuality = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Preview Viewport").assertIsDisplayed()
    }

    @Test
    fun exportPipeline_saveToUriAndSuggestedFileNameWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = java.io.File(context.cacheDir, "sample_export.mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70))
        }
        val dest = java.io.File(context.cacheDir, "saved_export.mp4")
        val suggested = com.example.platform.export.Mp4ExportPipeline.buildSuggestedFileName("My Track: 2026!")
        assertTrue(suggested.startsWith("My_Track__2026_"))
        assertTrue(suggested.endsWith(".mp4"))

        val res = com.example.platform.export.Mp4ExportPipeline.saveToUri(
            context = context,
            sourceFile = source,
            targetUri = android.net.Uri.fromFile(dest)
        )
        assertTrue(res.isSuccess)
        assertEquals(source.readBytes().toList(), dest.readBytes().toList())
        source.delete()
        dest.delete()
    }

    @Test
    fun offlineUnrestrictedMode_allowsUnlimitedProjectsExportsAndOmitsRightsCheckbox() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            try {
                val repo = StudioRepository(context = context, dao = db.studioDao())
                // Create and duplicate well beyond previous 2-project Beta limit
                val baseProject = ProjectState(
                    id = "proj_unlim_0",
                    ownerId = "local_studio",
                    title = "Track 0",
                    audioHash = "hash_0",
                    audioUri = "",
                    durationMs = 30_000L
                )
                repo.saveProjectLocal(baseProject, bumpVersion = false)
                for (i in 1..6) {
                    val extra = baseProject.copy(id = "proj_unlim_$i", title = "Track $i")
                    repo.saveProjectLocal(extra, bumpVersion = false)
                }
                assertTrue(repo.canCreateProject("local_studio"))
                assertTrue(repo.duplicateProject(baseProject, "(Copy)").isSuccess)

                // Record many monthly exports including Canvas, and ensure checkExportQuota never blocks
                repeat(12) { idx ->
                    repo.recordCompletedExport(
                        ownerId = "local_studio",
                        projectId = "proj_unlim_0",
                        preset = if (idx % 2 == 0) FormatPreset.CANVAS else FormatPreset.YOUTUBE,
                        width = 1080,
                        height = 1920,
                        fps = 30,
                        durationSeconds = 8f,
                        sizeBytes = 600L * 1024L * 1024L
                    )
                }
                assertNull(repo.checkExportQuota("local_studio", FormatPreset.CANVAS))
                assertNull(repo.checkExportQuota("local_studio", FormatPreset.YOUTUBE))
            } finally {
                db.close()
            }
        }

        // Verify AudioImportScreen does not render any license/rights checkbox
        composeRule.setContent {
            SonicForgeTheme(preference = ThemePreference.DARK) {
                com.example.ui.screens.AudioImportScreen(
                    importState = com.example.ui.viewmodel.ImportUiState.Idle,
                    onStartImport = { _, _, _ -> },
                    onCancelImport = {},
                    onOpenCreatedProject = {},
                    onReset = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rights_checkbox").assertDoesNotExist()
        composeRule.onNodeWithTag("import_audio_preview_card").assertDoesNotExist()
        composeRule.onNodeWithTag("start_analyze_button").assertIsDisplayed()
    }

    @Test
    fun audioImportScreen_showsAudioPreviewPlayerWhenSongSelected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sampleAudio = File(context.cacheDir, "preview_sample.mp3").apply {
            writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03))
        }
        try {
            composeRule.setContent {
                SonicForgeTheme(preference = ThemePreference.DARK) {
                    com.example.ui.screens.AudioImportScreen(
                        importState = com.example.ui.viewmodel.ImportUiState.Idle,
                        onStartImport = { _, _, _ -> },
                        onCancelImport = {},
                        onOpenCreatedProject = {},
                        onReset = {},
                        initialSelectedUri = android.net.Uri.fromFile(sampleAudio)
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("import_audio_preview_card").assertIsDisplayed()
            composeRule.onNodeWithTag("import_preview_play_pause_button").assertIsDisplayed()
            composeRule.onNodeWithTag("import_preview_time_text").assertIsDisplayed()
            composeRule.onNodeWithTag("import_video_backdrop_card").assertDoesNotExist()
        } finally {
            sampleAudio.delete()
        }
    }

    @Test
    fun audioImportScreen_showsVideoBackdropToggleDefaultOnWhenVideoSelected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sampleVideo = java.io.File(context.cacheDir, "music_clip.mp4").apply {
            writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70))
        }
        var capturedUseVideoBg: Boolean? = null
        try {
            composeRule.setContent {
                SonicForgeTheme(preference = ThemePreference.DARK) {
                    com.example.ui.screens.AudioImportScreen(
                        importState = com.example.ui.viewmodel.ImportUiState.Idle,
                        onStartImport = { _, _, _ -> },
                        onCancelImport = {},
                        onOpenCreatedProject = {},
                        onReset = {},
                        initialSelectedUri = android.net.Uri.fromFile(sampleVideo),
                        onStartImportWithVideoBackdrop = { _, _, _, useVideoBackdrop ->
                            capturedUseVideoBg = useVideoBackdrop
                        }
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("import_video_backdrop_card").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("import_video_backdrop_switch").performScrollTo().assertIsOn()
            composeRule.onNodeWithTag("import_video_backdrop_switch").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("import_video_backdrop_switch").assertIsOff()
            composeRule.onNodeWithTag("start_analyze_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(false, capturedUseVideoBg)
        } finally {
            sampleVideo.delete()
        }
    }

    @Test
    fun unlockedTabs_exposeAllMappingsEditableKeyframesReboundAndFlashLimiterOverride() {
        var latestMappingSource: MappingSource? = null
        var latestKeyframeScene: String? = null
        var latestKeyframeIntensity: Float? = null
        var latestLoopMode: CanvasLoopMode? = null
        var latestFlashLimiterEnabled: Boolean? = null

        composeRule.setContent {
            var project by remember {
                mutableStateOf(
                    ProjectState(
                        id = "proj_unlocked",
                        ownerId = "local_studio",
                        title = "Unlocked Controls",
                        audioHash = "h_unlk",
                        audioUri = "",
                        durationMs = 20_000L,
                        activeSceneId = "gunungan_horizon",
                        mappings = listOf(MappingItem(id = "m1", source = MappingSource.BASS, target = MappingTarget.SCALE)),
                        keyframes = listOf(KeyframeItem(id = "kf1", timestampMs = 3_000L, sceneId = "gunungan_horizon", intensity = 1.0f)),
                        limiterConfig = LimiterConfig(enabled = true, reducedMotionAutoEnabled = true)
                    )
                )
            }

            SonicForgeTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MappingTab(
                        project = project,
                        onUpdateMapping = { updated ->
                            latestMappingSource = updated.source
                            project = project.copy(mappings = project.mappings.map { if (it.id == updated.id) updated else it })
                        },
                        onAddMapping = {},
                        onRemoveMapping = {}
                    )
                    TimelineTab(
                        project = project,
                        timeline = null,
                        playheadMs = 0L,
                        onSeekToMs = {},
                        onUpdateTrim = { _, _ -> },
                        onAddKeyframe = { true },
                        onRemoveKeyframe = {},
                        onUpdateCanvasSegment = { _, _, mode, _ ->
                            if (mode != null) {
                                latestLoopMode = mode
                                project = project.copy(canvasSegment = project.canvasSegment.copy(loopMode = mode))
                            }
                        },
                        onUpdateKeyframe = { id, sceneId, intensity ->
                            project = project.copy(
                                keyframes = project.keyframes.map { kf ->
                                    if (kf.id == id) {
                                        val nextScene = sceneId ?: kf.sceneId
                                        val nextInt = intensity ?: kf.intensity
                                        latestKeyframeScene = nextScene
                                        latestKeyframeIntensity = nextInt
                                        kf.copy(sceneId = nextScene, intensity = nextInt)
                                    } else kf
                                }
                            )
                        }
                    )
                    SafetyTab(
                        project = project,
                        showSafeArea = true,
                        reducedMotionActive = true,
                        onSetFlashLimiter = { enabled ->
                            latestFlashLimiterEnabled = enabled
                            project = project.copy(limiterConfig = project.limiterConfig.copy(enabled = enabled))
                        },
                        onSetLatencyOffset = {},
                        onToggleSafeArea = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. All 10 MappingSource options are unlocked and selectable (including VOCAL, GUITAR, PIANO, OTHER)
        composeRule.onNodeWithTag("mapping_source_vocal").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(MappingSource.VOCAL, latestMappingSource)
        composeRule.onNodeWithTag("mapping_source_guitar").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mapping_source_piano").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mapping_source_other").performScrollTo().assertIsDisplayed()

        // 2. Keyframe scene & intensity are inline editable
        composeRule.onNodeWithTag("keyframe_card_kf1").performScrollTo()
        composeRule.onNodeWithTag("keyframe_scene_kf1_neon_stage").performScrollTo().performClick()
        assertEquals("neon_stage", latestKeyframeScene)
        composeRule.onNodeWithTag("keyframe_intensity_slider_kf1")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1.65f) }
        assertEquals(1.65f, latestKeyframeIntensity ?: 0f, 0.05f)

        // 3. Rebound loop chip is enabled even for reactive gunungan_horizon scene
        composeRule.onNodeWithTag("canvas_include_audio_switch").performScrollTo()
        composeRule.onNodeWithTag("canvas_loop_rebound_chip").performScrollTo().assertIsEnabled().performClick()
        assertEquals(CanvasLoopMode.REBOUND, latestLoopMode)

        // 4. Flash Limiter switch remains enabled under Reduced Motion and opens confirmation dialog
        composeRule.onNodeWithTag("flash_limiter_switch").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_disable_limiter_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(false, latestFlashLimiterEnabled)
    }

    @Test
    fun studioEditorViewModel_persistsExportSettingsAndReducedMotionOverrideOnReopen() = runTest {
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
                id = "proj_persist_unlocked",
                ownerId = "local_studio",
                title = "Persist Unlocked",
                audioHash = "hash_persist",
                audioUri = "",
                durationMs = 12_000L,
                formatPreset = FormatPreset.YOUTUBE,
                resolutionWidth = 1920,
                resolutionHeight = 1080,
                fps = 30
            )
            repo.saveProjectLocal(project, bumpVersion = false)

            val fakeProbe = object : HardwareVideoCapabilityProbe {
                override suspend fun queryH264Support(
                    width: Int,
                    height: Int,
                    fpsCandidates: List<Int>
                ): HardwareFpsSupport {
                    return HardwareFpsSupport(
                        width = width,
                        height = height,
                        fpsSupport = mapOf(24 to true, 30 to true, 60 to true, 90 to false, 120 to false, 144 to false),
                        maxSupportedFps = 60,
                        encoderName = "c2.fake.avc",
                        isProbing = false
                    )
                }
            }

            val vm = StudioEditorViewModel(
                appContext = context,
                repository = repo,
                currentUserId = "local_studio",
                hardwareProbe = fakeProbe
            )
            viewModelStore.put("persist_vm", vm)

            suspend fun awaitCondition(timeoutMs: Long = 5000L, check: () -> Boolean) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!check() && System.currentTimeMillis() < deadline) {
                    testScheduler.advanceUntilIdle()
                    Thread.sleep(15)
                }
                testScheduler.advanceUntilIdle()
            }

            vm.openProject(project.id, reducedMotionActive = true)
            awaitCondition { vm.project.value != null && !vm.hardwareFpsSupport.value.isProbing }
            assertTrue(vm.project.value!!.limiterConfig.enabled)
            assertTrue(vm.project.value!!.limiterConfig.reducedMotionAutoEnabled)

            // User explicitly disables Flash Limiter, picks 2K & 60 FPS, adds a keyframe, and edits it
            vm.setFlashLimiterEnabled(false)
            vm.setExportResolutionTier(ResolutionTier.K2)
            awaitCondition { !vm.hardwareFpsSupport.value.isProbing }
            vm.setExportFps(60)
            assertTrue(vm.addKeyframeAtPlayhead())
            val kfId = vm.project.value!!.keyframes.first().id
            vm.updateKeyframe(kfId, sceneId = "two_d_template_horns", intensity = 1.5f)
            vm.updateCanvasSegment(loopMode = CanvasLoopMode.REBOUND)

            // Allow 1s autosave debounce to flush to Room
            testScheduler.advanceTimeBy(1500L)
            testScheduler.advanceUntilIdle()

            // Reopen project under reducedMotionActive = true; override and export settings must persist
            vm.openProject(project.id, reducedMotionActive = true)
            awaitCondition { vm.project.value != null && !vm.hardwareFpsSupport.value.isProbing }

            val reopened = vm.project.value!!
            assertFalse(reopened.limiterConfig.enabled)
            assertEquals(2560, reopened.resolutionWidth)
            assertEquals(1440, reopened.resolutionHeight)
            assertEquals(60, reopened.fps)
            assertEquals(ResolutionTier.K2, vm.exportSettings.value.resolutionTier)
            assertEquals(60, vm.exportSettings.value.fps)
            assertEquals(CanvasLoopMode.REBOUND, reopened.canvasSegment.loopMode)
            assertEquals("two_d_template_horns", reopened.keyframes.first().sceneId)
            assertEquals(1.5f, reopened.keyframes.first().intensity, 1e-4f)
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
    fun longAudio_streamingFftAndFileBackedCacheSupportFullSixMinutesPlusWithoutTruncation() = runBlocking {
        // 1. Streaming FFT session produces bit-identical frame counts and preserves full 6:09 (369s) duration
        val fft = com.example.core.engine.FftProcessor(sampleRate = 48_000, fftSize = 4096, hopSize = 1024)
        val session = fft.newStreamingSession(expectedDurationSeconds = 369f)
        val chunkFrames = 48_000 // 1 second per chunk
        val rng = java.util.Random(42L)
        val chunk = FloatArray(chunkFrames) { i ->
            val tone = kotlin.math.sin(2.0 * kotlin.math.PI * 110.0 * i / 48_000.0) * 0.4 +
                kotlin.math.sin(2.0 * kotlin.math.PI * 1320.0 * i / 48_000.0) * 0.25 +
                (rng.nextDouble() - 0.5) * 0.2
            tone.toFloat()
        }
        repeat(369) {
            session.pushSamples(chunk, 0, chunk.size)
        }
        val timeline = session.finish(audioHash = "hash_long_369s", peakClipCount = 0, minDurationSeconds = 369f)
        assertEquals(369f, timeline.durationSeconds, 0.05f)
        assertTrue("Expected >17,000 frames for 6:09 track, got ${timeline.frames.size}", timeline.frames.size > 17_000)
        assertTrue("Last frame timestamp should reach ~369s", timeline.frames.last().t > 368.5f)

        // 2. Verify JSON exceeds Android SQLite 2 MB CursorWindow limit yet StudioRepository caches & reloads it cleanly
        val jsonSize = JsonCodec.timelineToJson(timeline).length
        assertTrue("Expected > 2 MB JSON for 6:09 timeline (was $jsonSize bytes)", jsonSize > 2_000_000)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.studioDao()
            val repo = StudioRepository(context = context, dao = dao)
            val proj = ProjectState(
                id = "proj_long_369s",
                ownerId = "local_studio",
                title = "Long 6m09s Track",
                audioHash = "hash_long_369s",
                audioUri = "",
                durationMs = 369_000L
            )
            repo.saveProjectLocal(proj, bumpVersion = false)
            repo.cacheTimeline(timeline)

            val dbRow = dao.getTimeline("hash_long_369s", analysisVersion = 1)
            assertTrue("Expected compact fileRef pointer in Room row", dbRow?.timelineJson?.startsWith("{\"fileRef\":") == true)

            val reloaded = repo.getCachedTimeline("hash_long_369s")
            assertEquals(timeline.frames.size, reloaded?.frames?.size)
            assertEquals(369f, reloaded?.durationSeconds ?: 0f, 0.05f)

            repo.deleteProject(proj.id)
            assertNull(repo.getCachedTimeline("hash_long_369s"))
        } finally {
            db.close()
        }
    }

    @Test
    fun audioDecoderHelpers_resampleFullTrackDurationResolveAuthoritativeLengthAndAcceptLargeBuffers() {
        // 1. StreamingMonoResampler converts 369s @ 44.1 kHz across chunks into 369s @ 48 kHz
        val resampler = AudioDecoderAnalyzer.StreamingMonoResampler(targetSampleRate = 48_000)
        val oneSec44k = FloatArray(44_100) { i -> kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / 44_100.0).toFloat() }
        val outBuf = FloatArray(resampler.maxOutputSamples(oneSec44k.size, 44_100))
        var total48kSamples = 0L
        repeat(369) {
            total48kSamples += resampler.process(oneSec44k, oneSec44k.size, 44_100, outBuf).toLong()
        }
        val resampledDurationMs = (total48kSamples * 1000L) / 48_000L
        assertEquals(369_000L.toFloat(), resampledDurationMs.toFloat(), 50f)

        // 2. Authoritative duration refuses premature 1:55 truncation when container reports 6:09
        assertEquals(369_000L, AudioDecoderAnalyzer.resolveAuthoritativeDurationMs(115_000L, 369_000L))
        assertEquals(370_500L, AudioDecoderAnalyzer.resolveAuthoritativeDurationMs(370_500L, 369_000L))
        assertEquals(115_000L, AudioDecoderAnalyzer.resolveAuthoritativeDurationMs(115_000L, 0L))

        // 3. Large >50ms audio buffers overlapping startUs are not dropped
        assertTrue(
            AudioDecoderAnalyzer.shouldAcceptAudioBuffer(
                presentationTimeUs = 9_850_000L,
                bufferDurationUs = 200_000L,
                startUs = 10_000_000L
            )
        )
        assertFalse(
            AudioDecoderAnalyzer.shouldAcceptAudioBuffer(
                presentationTimeUs = 9_500_000L,
                bufferDurationUs = 40_000L,
                startUs = 10_000_000L
            )
        )
    }

    @Test
    fun studioEditorViewModel_reconcilesTruncatedProjectDurationAndPadsTimelineToFullLength() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val viewModelStore = ViewModelStore()
        try {
            val repo = StudioRepository(context = context, dao = db.studioDao())
            val truncatedProject = ProjectState(
                id = "proj_heal_dur",
                ownerId = "local_studio",
                title = "Truncated Track",
                audioHash = "hash_heal",
                audioUri = "",
                durationMs = 115_000L, // 1:55
                trimStartMs = 0L,
                trimEndMs = 115_000L
            )
            val shortTimeline = FeatureTimelineV2(
                audioHash = "hash_heal",
                hopSeconds = 1024f / 48000f,
                durationSeconds = 115f,
                bpmEstimate = 120f,
                peakClipCount = 0,
                beatGrid = emptyList(),
                frames = listOf(
                    TimelineFrame(0f, 0.5f, 0.4f, 0.3f, 0.2f, 0.1f, 0.6f, 0.2f, true, true, false, 0.4f, 120f, true),
                    TimelineFrame(115f, 0.3f, 0.2f, 0.2f, 0.1f, 0.1f, 0.4f, 0.1f, false, false, false, 0.2f, 120f, false)
                )
            )
            repo.cacheTimeline(shortTimeline)
            repo.saveProjectLocal(truncatedProject, bumpVersion = false)

            val fakeProbe = object : HardwareVideoCapabilityProbe {
                override suspend fun queryH264Support(
                    width: Int,
                    height: Int,
                    fpsCandidates: List<Int>
                ) = HardwareFpsSupport.baselineFallback(width, height, probing = false)
            }
            val vm = StudioEditorViewModel(
                appContext = context,
                repository = repo,
                currentUserId = "local_studio",
                hardwareProbe = fakeProbe
            )
            viewModelStore.put("heal_vm", vm)

            suspend fun awaitCondition(timeoutMs: Long = 5000L, check: () -> Boolean) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!check() && System.currentTimeMillis() < deadline) {
                    testScheduler.advanceUntilIdle()
                    Thread.sleep(15)
                }
                testScheduler.advanceUntilIdle()
            }

            vm.openProject(truncatedProject.id, reducedMotionActive = false)
            awaitCondition { vm.project.value != null && vm.timeline.value != null }

            vm.reconcileProjectDurationIfNeeded(369_000L) // 6:09 observed
            assertEquals(369_000L, vm.project.value?.durationMs)
            assertEquals(369_000L, vm.project.value?.trimEndMs)
            assertEquals(369f, vm.timeline.value?.durationSeconds ?: 0f, 0.1f)
            assertTrue((vm.timeline.value?.frames?.last()?.t ?: 0f) > 368.5f)
        } finally {
            viewModelStore.clear()
            testScheduler.advanceUntilIdle()
            Thread.sleep(100)
            testScheduler.advanceUntilIdle()
            db.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun audioRecoveryEngine_findsMp3AndAdtsSyncPastCorruptGapAndId3Tag() {
        // 1. Build a synthetic corrupted MP3 stream: 100 bytes junk + mid-stream ID3v2 tag (64 bytes) + 3 valid 128kbps 44.1kHz MP3 frames (417 bytes each)
        val mp3FrameSize = 417 // MPEG-1 Layer III, 128kbps (idx=9), 44100Hz (idx=0), no padding => (144*128000)/44100 = 417
        val id3BodySize = 64
        val id3TagOffset = 100
        val mp3SyncOffset = id3TagOffset + 10 + id3BodySize + 12
        val mp3Stream = ByteArray(mp3SyncOffset + mp3FrameSize * 3 + 32) { 0x2A }
        // Mid-file ID3v2.3 header with synchsafe size = 64
        mp3Stream[id3TagOffset] = 'I'.code.toByte()
        mp3Stream[id3TagOffset + 1] = 'D'.code.toByte()
        mp3Stream[id3TagOffset + 2] = '3'.code.toByte()
        mp3Stream[id3TagOffset + 3] = 3
        mp3Stream[id3TagOffset + 4] = 0
        mp3Stream[id3TagOffset + 5] = 0
        mp3Stream[id3TagOffset + 6] = 0
        mp3Stream[id3TagOffset + 7] = 0
        mp3Stream[id3TagOffset + 8] = 0
        mp3Stream[id3TagOffset + 9] = id3BodySize.toByte()
        // Write 3 consecutive valid MPEG-1 Layer III headers: 0xFF 0xFB 0x90 0x00
        for (k in 0 until 3) {
            val pos = mp3SyncOffset + k * mp3FrameSize
            mp3Stream[pos] = 0xFF.toByte()
            mp3Stream[pos + 1] = 0xFB.toByte()
            mp3Stream[pos + 2] = 0x90.toByte()
            mp3Stream[pos + 3] = 0x00.toByte()
        }

        val detectedMp3 = com.example.platform.audio.AudioRecoveryEngine.findNextSyncInByteArray(mp3Stream, 0)
        assertEquals(mp3SyncOffset, detectedMp3)

        // 2. Build a synthetic corrupted AAC-ADTS stream: 80 bytes junk + 3 valid 128-byte ADTS frames at 48kHz (srIdx=3)
        val adtsFrameLen = 128
        val adtsSyncOffset = 80
        val adtsStream = ByteArray(adtsSyncOffset + adtsFrameLen * 3 + 32) { 0x11 }
        for (k in 0 until 3) {
            val pos = adtsSyncOffset + k * adtsFrameLen
            // Sync 0xFFF, MPEG-4 (id=0), layer=00, no CRC (1) => b1 = 0xF1
            // profile=1 (AAC-LC -> 01), srIdx=3 (48kHz -> 0011), ch=2 => b2 = (1 shl 6) or (3 shl 2) = 0x4C
            // frameLength = 128 (0x080) => b3=(0), b4=(128 ushr 3 = 16), b5=((128 and 7) shl 5) = 0
            adtsStream[pos] = 0xFF.toByte()
            adtsStream[pos + 1] = 0xF1.toByte()
            adtsStream[pos + 2] = 0x4C.toByte()
            adtsStream[pos + 3] = 0x80.toByte()
            adtsStream[pos + 4] = (adtsFrameLen ushr 3).toByte()
            adtsStream[pos + 5] = ((adtsFrameLen and 0x07) shl 5).toByte()
            adtsStream[pos + 6] = 0xFC.toByte()
        }

        val detectedAdts = com.example.platform.audio.AudioRecoveryEngine.findNextSyncInByteArray(adtsStream, 0)
        assertEquals(adtsSyncOffset, detectedAdts)
    }

    @Test
    fun audioDecoder_anchoredPtsGuardPreventsPrematureCutoffAtOneMinuteFiftyFive() {
        val totalFrames6m09s = 369L * 48_000L
        val framesAt1m55s = 115L * 48_000L
        val targetDurationUs = 369_000_000L

        // Even if a stream PTS jumps above targetDurationUs at 1:55 during a full-track decode (startMs == 0),
        // decoding MUST NOT terminate while emittedFrames is only at 1:55 out of 6:09!
        assertFalse(
            AudioDecoderAnalyzer.shouldTerminateInputByPts(
                anchoredPtsUs = 400_000_000L,
                targetDurationUs = targetDurationUs,
                startMs = 0L,
                emittedFrames = framesAt1m55s,
                maxTargetFrames = totalFrames6m09s
            )
        )

        // Once emittedFrames reaches >= 98% of target frames and PTS exceeds duration + 500ms, termination is allowed
        assertTrue(
            AudioDecoderAnalyzer.shouldTerminateInputByPts(
                anchoredPtsUs = 370_000_000L,
                targetDurationUs = targetDurationUs,
                startMs = 0L,
                emittedFrames = (totalFrames6m09s * 99L) / 100L,
                maxTargetFrames = totalFrames6m09s
            )
        )

        // Segmented Canvas exports (startMs > 0) terminate cleanly past segment end
        assertTrue(
            AudioDecoderAnalyzer.shouldTerminateInputByPts(
                anchoredPtsUs = 68_600_000L,
                targetDurationUs = 8_000_000L,
                startMs = 60_000L,
                emittedFrames = 384_000L,
                maxTargetFrames = 384_000L
            )
        )
    }

    @Test
    fun audioRecoveryEngine_prefersRepairedM4aAndCleansUpAllArtifacts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hash = "test_audio_repair_hash"
        val rawFile = AudioDecoderAnalyzer.localAudioFile(context, hash).apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val repFile = AudioDecoderAnalyzer.repairedAudioFile(context, hash).apply { writeBytes(byteArrayOf(4, 5, 6)) }
        com.example.platform.audio.AudioRecoveryEngine.saveVerificationMeta(
            context = context,
            audioHash = hash,
            rawDecodedMs = 115_000L,
            recoveredDecodedMs = 369_000L,
            containerDurationMs = 369_000L
        )
        com.example.platform.audio.AudioRecoveryEngine.saveSourceUriHint(
            context = context,
            audioHash = hash,
            uri = android.net.Uri.parse("content://media/external/audio/media/99")
        )

        val resolved = AudioDecoderAnalyzer.resolvePlayableAudioUri(
            context = context,
            uriString = android.net.Uri.fromFile(rawFile).toString(),
            audioHash = hash
        )
        assertTrue("Expected repaired M4A URI to take precedence", resolved.endsWith("${hash}_repaired.m4a"))

        // Verify copyUriVerifiedToLocalAudio copies exact file bytes cleanly
        val sourceTemp = java.io.File(context.cacheDir, "verify_copy_src.bin").apply {
            writeBytes(ByteArray(65536) { (it % 251).toByte() })
        }
        try {
            val copied = com.example.platform.audio.AudioRecoveryEngine.copyUriVerifiedToLocalAudio(
                context = context,
                uri = android.net.Uri.fromFile(sourceTemp),
                onActiveCheck = {}
            )
            org.junit.Assert.assertNotNull(copied)
            assertEquals(sourceTemp.length(), copied!!.byteTotal)
            assertEquals(sourceTemp.length(), copied.localFile.length())
            com.example.platform.audio.AudioRecoveryEngine.cleanupAudioArtifactsIfUnreferenced(context, copied.audioHash)
        } finally {
            sourceTemp.delete()
        }

        com.example.platform.audio.AudioRecoveryEngine.cleanupAudioArtifactsIfUnreferenced(context, hash)
        assertFalse(rawFile.exists())
        assertFalse(repFile.exists())
        assertFalse(com.example.platform.audio.AudioRecoveryEngine.audioMetaFile(context, hash).exists())
        assertFalse(com.example.platform.audio.AudioRecoveryEngine.sourceUriFile(context, hash).exists())
    }
}
