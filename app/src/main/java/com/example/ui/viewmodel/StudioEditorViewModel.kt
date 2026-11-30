package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.engine.SimulationCheckpoint
import com.example.core.engine.TemplateEnvelopeMath
import com.example.core.model.BackdropMode
import com.example.core.model.CanvasLoopMode
import com.example.core.model.CoverFitMode
import com.example.core.model.ExportSettings
import com.example.core.model.ExportSizeEstimator
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.FormatPreset
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.KeyframeItem
import com.example.core.model.MappingCurve
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import com.example.core.model.PlanConfigs
import com.example.core.model.PlanTier
import com.example.core.model.ProjectState
import com.example.core.model.ResolutionTier
import com.example.core.model.SceneCatalog
import com.example.core.model.SceneRenderSnapshot
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.TwoDTemplateConfig
import com.example.core.model.VisualMode
import com.example.data.local.ExportCheckpointEntity
import com.example.data.local.UserPreferences
import com.example.data.repository.StudioRepository
import com.example.platform.audio.AudioDecoderAnalyzer
import com.example.platform.audio.AudioImportError
import com.example.platform.audio.AudioImportException
import com.example.platform.audio.BackdropVideoAudioController
import com.example.platform.audio.ImportStage
import com.example.platform.audio.PreviewAudioPlayer
import com.example.platform.export.AndroidMediaCodecCapabilityProbe
import com.example.platform.export.ExportProgressEvent
import com.example.platform.export.ExportResult
import com.example.platform.export.HardwareVideoCapabilityProbe
import com.example.platform.export.Mp4ExportException
import com.example.platform.export.Mp4ExportPipeline
import com.example.platform.render.BackdropMediaKind
import com.example.platform.render.GlTextureLoader
import com.example.platform.render.RenderTelemetrySnapshot
import com.example.platform.render.TemplatePickerGridLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

sealed interface ImportUiState {
    data object Idle : ImportUiState
    data class Processing(val stage: ImportStage, val progress: Float) : ImportUiState
    data class Error(val code: String, val detail: String = "") : ImportUiState
    data class Ready(val projectId: String, val peakClipCount: Int, val bpmEstimate: Int) : ImportUiState
}

sealed interface ExportUiState {
    data object Idle : ExportUiState
    data class CheckpointAvailable(val frameIndex: Int, val totalFrames: Int, val percent: Int) : ExportUiState
    data class Running(val stageLabel: String, val frameIndex: Int, val totalFrames: Int, val etaSeconds: Int) : ExportUiState
    data class Failed(val code: String) : ExportUiState
    data class Succeeded(val result: ExportResult) : ExportUiState
}

sealed interface BackdropImportState {
    data object Idle : BackdropImportState
    data object Loading : BackdropImportState
    data class Error(val message: String) : BackdropImportState
}

data class TemplatePickerState(
    val isOpen: Boolean = false,
    val categoryTab: Int = 0, // 0 = Templates, 1 = Art
    val selectedCellIndex: Int = 0,
    val isFrozen: Boolean = false,
    val scrollRows: Float = 0f
)

class StudioEditorViewModel(
    private val appContext: Context,
    private val repository: StudioRepository,
    private val currentUserId: String,
    private val hardwareProbe: HardwareVideoCapabilityProbe = AndroidMediaCodecCapabilityProbe
) : ViewModel() {

    private val activePlan = PlanConfigs.forTier(PlanTier.FREE_BETA)
    private val audioPlayer = PreviewAudioPlayer(appContext)
    private val videoAudioController = BackdropVideoAudioController(appContext)

    private val _importState = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    private val _project = MutableStateFlow<ProjectState?>(null)
    val project: StateFlow<ProjectState?> = _project.asStateFlow()

    private val _timeline = MutableStateFlow<FeatureTimelineV2?>(null)
    val timeline: StateFlow<FeatureTimelineV2?> = _timeline.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _playheadMs = MutableStateFlow(0L)
    val playheadMs: StateFlow<Long> = _playheadMs.asStateFlow()

    private val _previewFps = MutableStateFlow(60)
    val previewFps: StateFlow<Int> = _previewFps.asStateFlow()

    private val _adaptiveReducedQuality = MutableStateFlow(false)
    val adaptiveReducedQuality: StateFlow<Boolean> = _adaptiveReducedQuality.asStateFlow()

    private val _showSafeArea = MutableStateFlow(true)
    val showSafeArea: StateFlow<Boolean> = _showSafeArea.asStateFlow()

    private val _exportState = MutableStateFlow<ExportUiState>(ExportUiState.Idle)
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _backdropImportState = MutableStateFlow<BackdropImportState>(BackdropImportState.Idle)
    val backdropImportState: StateFlow<BackdropImportState> = _backdropImportState.asStateFlow()

    private val _showDiagnosticsHud = MutableStateFlow(false)
    val showDiagnosticsHud: StateFlow<Boolean> = _showDiagnosticsHud.asStateFlow()

    private val _renderTelemetry = MutableStateFlow(RenderTelemetrySnapshot())
    val renderTelemetry: StateFlow<RenderTelemetrySnapshot> = _renderTelemetry.asStateFlow()

    private val _exportSettings = MutableStateFlow(ExportSettings())
    val exportSettings: StateFlow<ExportSettings> = _exportSettings.asStateFlow()

    private val _hardwareFpsSupport = MutableStateFlow(
        HardwareFpsSupport.baselineFallback(1080, 1920, probing = false)
    )
    val hardwareFpsSupport: StateFlow<HardwareFpsSupport> = _hardwareFpsSupport.asStateFlow()

    private val _templatePickerState = MutableStateFlow(TemplatePickerState())
    val templatePickerState: StateFlow<TemplatePickerState> = _templatePickerState.asStateFlow()

    private val _migratedLookNotice = MutableStateFlow(false)
    val migratedLookNotice: StateFlow<Boolean> = _migratedLookNotice.asStateFlow()

    // 50-step Undo/Redo stack
    private val undoStack = ArrayDeque<ProjectState>()
    private val redoStack = ArrayDeque<ProjectState>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private var importJob: Job? = null
    private var openProjectJob: Job? = null
    private var backdropImportJob: Job? = null
    private var coverImportJob: Job? = null
    private var exportJob: Job? = null
    private var hardwareProbeJob: Job? = null
    private var autosaveJob: Job? = null
    private var playbackTickerJob: Job? = null
    private var cachedCheckpoint: Pair<ExportCheckpointEntity, SimulationCheckpoint>? = null
    private var prePickerProjectBaseline: ProjectState? = null
    private var lowFpsConsecutiveCount = 0

    fun resetImportState() {
        _importState.value = ImportUiState.Idle
    }

    fun startAudioImport(
        uri: Uri,
        customTitle: String,
        reducedMotionActive: Boolean,
        preferences: UserPreferences = UserPreferences(),
        useVideoAsBackdrop: Boolean = true
    ) {
        importJob?.cancel()
        importJob = viewModelScope.launch {

            // Persist read permission when granted by SAF
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            val result = AudioDecoderAnalyzer.decodeAndAnalyze(
                context = appContext,
                uri = uri,
                cachedTimelineLookup = { hash -> repository.getCachedTimeline(hash) },
                onStage = { stage, prog ->
                    _importState.value = ImportUiState.Processing(stage, prog)
                }
            )

            result.onSuccess { analyzed ->
                repository.cacheTimeline(analyzed.timeline)
                val now = System.currentTimeMillis()
                val projectId = "proj_${now}"
                val title = customTitle.trim().ifBlank { analyzed.title }.take(120)
                val seed = (analyzed.audioHash.take(8).toLongOrNull(16) ?: now).toInt()
                val preset = preferences.defaultExportPreset
                val limiterEnabled = if (reducedMotionActive) true else preferences.defaultFlashLimiterEnabled
                val persistedAudioUri = analyzed.localAudioUri.ifBlank { uri.toString() }

                var renderSnapshot = SceneRenderSnapshot(sceneId = SceneCatalog.DEFAULT_SCENE_ID)
                if (analyzed.hasVideoTrack && analyzed.sourceVideoPath.isNotBlank()) {
                    val videoRes = GlTextureLoader.prepareBackdropFromLocalVideo(
                        context = appContext,
                        projectId = projectId,
                        sourceVideoPath = analyzed.sourceVideoPath,
                        sourceUri = uri.toString(),
                        sha256Hash = analyzed.audioHash,
                        extension = analyzed.videoExtension
                    )
                    videoRes.onSuccess { imported ->
                        renderSnapshot = renderSnapshot.copy(
                            sourceVideoBackdropUri = imported.sourceUri,
                            sourceVideoBackdropLocalPath = imported.localPath,
                            sourceVideoBackdropHash = imported.sha256Hash,
                            backdropMode = if (useVideoAsBackdrop) BackdropMode.CUSTOM_VIDEO else renderSnapshot.backdropMode,
                            customBackdropUri = if (useVideoAsBackdrop) imported.sourceUri else "",
                            customBackdropLocalPath = if (useVideoAsBackdrop) imported.localPath else "",
                            customBackdropHash = if (useVideoAsBackdrop) imported.sha256Hash else "",
                            backdropEffects = renderSnapshot.backdropEffects.copy(
                                backdropVideoMuted = true
                            )
                        )
                    }
                }

                val newProject = ProjectState(
                    id = projectId,
                    ownerId = currentUserId,
                    title = title,
                    audioHash = analyzed.audioHash,
                    audioUri = persistedAudioUri,
                    durationMs = analyzed.durationMs,
                    formatPreset = preset,
                    seed = seed,
                    resolutionWidth = preset.effectiveWidth(activePlan),
                    resolutionHeight = preset.effectiveHeight(activePlan),
                    fps = preset.defaultFps,
                    activeSceneId = SceneCatalog.DEFAULT_SCENE_ID,
                    renderSnapshot = renderSnapshot,
                    trimStartMs = 0L,
                    trimEndMs = analyzed.durationMs,
                    limiterConfig = com.example.core.model.LimiterConfig(
                        enabled = limiterEnabled,
                        maxFlashesPerSecond = 2,
                        reducedMotionAutoEnabled = reducedMotionActive
                    ),
                    latencyOffsetMs = preferences.latencyOffsetMs.coerceIn(-200, 200),
                    rightsDeclared = true,
                    createdAtMs = now,
                    updatedAtMs = now
                )
                repository.saveProjectLocal(newProject, bumpVersion = false)
                _importState.value = ImportUiState.Ready(
                    projectId = newProject.id,
                    peakClipCount = analyzed.timeline.peakClipCount,
                    bpmEstimate = analyzed.timeline.bpmEstimate.toInt()
                )
            }.onFailure { err ->
                val importErr = (err as? AudioImportException)?.error
                _importState.value = when (importErr) {
                    is AudioImportError.TooLong -> ImportUiState.Error("AUDIO_TOO_LONG", formatDurationMs(importErr.durationMs))
                    AudioImportError.TooLarge -> ImportUiState.Error("AUDIO_TOO_LARGE")
                    else -> ImportUiState.Error("AUDIO_DECODE_FAILED")
                }
            }
        }
    }

    fun cancelAudioImport() {
        importJob?.cancel()
        _importState.value = ImportUiState.Idle
    }

    fun openProject(
        projectId: String,
        reducedMotionActive: Boolean,
        defaultSafeAreaOverlay: Boolean = true
    ) {
        openProjectJob?.cancel()
        _project.value = null
        openProjectJob = viewModelScope.launch {
            _isPlaying.value = false
            _playheadMs.value = 0L
            _showSafeArea.value = defaultSafeAreaOverlay
            lowFpsConsecutiveCount = 0
            _adaptiveReducedQuality.value = false
            undoStack.clear()
            redoStack.clear()
            _canUndo.value = false
            _canRedo.value = false

            val (loaded, migratedFromRetired) = repository.getProjectWithLegacyMigration(projectId) ?: return@launch
            _migratedLookNotice.value = migratedFromRetired
            prePickerProjectBaseline = null
            _templatePickerState.value = TemplatePickerState()
            val resolvedAudioUri = AudioDecoderAnalyzer.resolvePlayableAudioUri(
                appContext,
                loaded.audioUri,
                loaded.audioHash
            )
            val loadedWithLocalAudio = if (resolvedAudioUri != loaded.audioUri) {
                loaded.copy(audioUri = resolvedAudioUri)
            } else loaded

            val adjusted = if (
                reducedMotionActive &&
                !loadedWithLocalAudio.limiterConfig.reducedMotionAutoEnabled
            ) {
                loadedWithLocalAudio.copy(
                    limiterConfig = loadedWithLocalAudio.limiterConfig.copy(
                        enabled = true,
                        reducedMotionAutoEnabled = true
                    )
                )
            } else loadedWithLocalAudio

            _project.value = adjusted
            videoAudioController.syncState(adjusted, isPlaying = false, playheadMs = 0L)
            val defaultSettings = ExportSettings.defaultForPreset(adjusted.formatPreset)
            val matchedTier = ResolutionTier.entries.firstOrNull { tier ->
                tier.computeDimensions(adjusted.formatPreset.aspectRatio) ==
                    (adjusted.resolutionWidth to adjusted.resolutionHeight)
            } ?: defaultSettings.resolutionTier
            val safeFps = adjusted.fps.takeIf { it in ExportSettings.SUPPORTED_FPS_OPTIONS }
                ?: defaultSettings.fps
            val resolvedDims = matchedTier.computeDimensions(adjusted.formatPreset.aspectRatio)
            _exportSettings.value = defaultSettings.copy(
                resolutionTier = matchedTier,
                fps = safeFps,
                videoBitrateMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(
                    resolvedDims.first,
                    resolvedDims.second,
                    safeFps
                )
            )
            refreshExportHardwareCapabilities()

            val cachedTimeline = repository.getCachedTimeline(adjusted.audioHash)
            _timeline.value = cachedTimeline

            if (adjusted.audioUri.isNotBlank()) {
                val parsedUri = Uri.parse(adjusted.audioUri)
                val containerDurMs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    AudioDecoderAnalyzer.readContainerDurationMs(appContext, parsedUri, adjusted.audioHash)
                }
                val expectedTotalMs = max(adjusted.durationMs, containerDurMs)
                if (containerDurMs > adjusted.durationMs + 1500L) {
                    reconcileProjectDurationIfNeeded(containerDurMs)
                }
                val needsTimelineRecovery = cachedTimeline == null ||
                    cachedTimeline.durationSeconds * 1000f < expectedTotalMs - 1500L
                val needsAudioRepair = AudioDecoderAnalyzer.needsAudioVerificationOrRepair(
                    appContext,
                    adjusted.audioHash,
                    expectedTotalMs
                )
                if (needsTimelineRecovery || needsAudioRepair) {
                    recoverTimelineForOpenProject(adjusted.id, parsedUri, adjusted.audioHash, expectedTotalMs)
                }
                audioPlayer.load(
                    uriString = adjusted.audioUri,
                    expectedDurationMs = expectedTotalMs,
                    audioHash = adjusted.audioHash,
                    onPrepared = {
                        val playerDurMs = audioPlayer.durationMs()
                        if (playerDurMs > 1000L) {
                            reconcileProjectDurationIfNeeded(playerDurMs)
                        }
                    },
                    onCompleted = {
                        _playheadMs.value = 0L
                        audioPlayer.seekToMs(0L)
                        pausePlayback()
                    }
                )
            }

            cachedCheckpoint = repository.loadExportCheckpoint(projectId)
            val cp = cachedCheckpoint?.first
            _exportState.value = if (cp != null && cp.totalFrames > 0) {
                val pct = ((cp.frameIndex.toFloat() / cp.totalFrames.toFloat()) * 100f).toInt().coerceIn(1, 99)
                ExportUiState.CheckpointAvailable(cp.frameIndex, cp.totalFrames, pct)
            } else {
                ExportUiState.Idle
            }
        }
    }

    internal fun reconcileProjectDurationIfNeeded(observedDurationMs: Long) {
        val cur = _project.value ?: return
        if (observedDurationMs <= 1000L || observedDurationMs <= cur.durationMs + 1500L) return
        val wasTrimmedToEnd = cur.trimEndMs >= cur.durationMs - 1500L
        val nextTrimEnd = if (wasTrimmedToEnd) observedDurationMs else cur.trimEndMs.coerceAtMost(observedDurationMs)
        val updated = cur.copy(
            durationMs = observedDurationMs,
            trimEndMs = nextTrimEnd
        )
        _project.value = updated
        _timeline.value = _timeline.value?.let { tl ->
            if (tl.durationSeconds * 1000f < observedDurationMs - 250L) {
                com.example.core.engine.FftProcessor.padTimelineToDuration(tl, observedDurationMs / 1000f)
            } else tl
        }
        scheduleAutosave(updated)
    }

    private fun recoverTimelineForOpenProject(
        projectId: String,
        audioUri: Uri,
        audioHash: String,
        expectedDurationMs: Long
    ) {
        viewModelScope.launch {
            val verifiedUriStr = AudioDecoderAnalyzer.ensurePlayableOrRepairExistingAudio(
                context = appContext,
                uriString = audioUri.toString(),
                audioHash = audioHash,
                expectedDurationMs = expectedDurationMs
            )
            val effectiveUri = Uri.parse(verifiedUriStr.ifBlank { audioUri.toString() })
            val res = AudioDecoderAnalyzer.decodeAndAnalyze(
                context = appContext,
                uri = effectiveUri,
                cachedTimelineLookup = { hash -> repository.getCachedTimeline(hash) },
                onStage = { _, _ -> }
            )
            res.onSuccess { analyzed ->
                repository.cacheTimeline(analyzed.timeline)
                val active = _project.value
                if (active != null && active.id == projectId) {
                    _timeline.value = analyzed.timeline
                    val nextUri = analyzed.localAudioUri.ifBlank { effectiveUri.toString() }
                    if (nextUri != active.audioUri) {
                        val updated = active.copy(audioUri = nextUri)
                        _project.value = updated
                        scheduleAutosave(updated)
                        if (!_isPlaying.value) {
                            audioPlayer.load(
                                uriString = nextUri,
                                expectedDurationMs = max(expectedDurationMs, analyzed.durationMs),
                                audioHash = analyzed.audioHash,
                                onPrepared = {
                                    val playerDurMs = audioPlayer.durationMs()
                                    if (playerDurMs > 1000L) {
                                        reconcileProjectDurationIfNeeded(playerDurMs)
                                    }
                                },
                                onCompleted = {
                                    _playheadMs.value = 0L
                                    audioPlayer.seekToMs(0L)
                                    pausePlayback()
                                }
                            )
                        }
                    }
                    if (analyzed.durationMs > active.durationMs + 1500L) {
                        reconcileProjectDurationIfNeeded(analyzed.durationMs)
                    }
                }
            }
        }
    }

    fun togglePlayPause() {
        val current = _project.value ?: return
        if (_isPlaying.value) {
            pausePlayback()
        } else {
            val rawPos = _playheadMs.value
            val startPos = if (current.durationMs > 0L && rawPos >= current.durationMs - 50L) {
                _playheadMs.value = 0L
                0L
            } else {
                rawPos.coerceIn(0L, max(1L, current.durationMs))
            }
            audioPlayer.seekToMs(startPos)
            audioPlayer.play()
            _isPlaying.value = true
            videoAudioController.syncState(current, isPlaying = true, playheadMs = startPos)
            startPlaybackTicker()
        }
    }

    fun pausePlayback() {
        _isPlaying.value = false
        audioPlayer.pause()
        videoAudioController.pause()
        playbackTickerJob?.cancel()
    }

    fun seekToMs(ms: Long) {
        val current = _project.value ?: return
        val clamped = ms.coerceIn(0L, max(0L, current.durationMs))
        _playheadMs.value = clamped
        audioPlayer.seekToMs(clamped)
        videoAudioController.seekToMs(clamped)
    }

    fun seekRelativeMs(deltaMs: Long) {
        seekToMs(_playheadMs.value + deltaMs)
    }

    private fun startPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = viewModelScope.launch {
            while (isActive && _isPlaying.value) {
                val proj = _project.value ?: break
                val playerDur = audioPlayer.durationMs()
                if (playerDur > proj.durationMs + 1500L) {
                    reconcileProjectDurationIfNeeded(playerDur)
                }
                val activeDurationMs = max(proj.durationMs, playerDur)
                val pos = audioPlayer.currentPositionMs()
                if (pos >= activeDurationMs && activeDurationMs > 0L) {
                    _playheadMs.value = 0L
                    audioPlayer.seekToMs(0L)
                    videoAudioController.seekToMs(0L)
                    pausePlayback()
                    break
                }
                _playheadMs.value = pos
                videoAudioController.syncState(proj, isPlaying = true, playheadMs = pos)
                delay(16L)
            }
        }
    }

    fun dismissMigratedLookNotice() {
        _migratedLookNotice.value = false
    }

    fun updateScene(sceneId: String) {
        val cur = _project.value ?: return
        val scene = SceneCatalog.find(sceneId)
        val maybeKind = TemplateKind.fromSceneId(scene.id)
        val nextTpl = if (maybeKind != null) {
            cur.renderSnapshot.templateConfig.copy(templateKind = maybeKind)
        } else {
            cur.renderSnapshot.templateConfig
        }
        applyProjectMutation(
            cur.copy(
                activeSceneId = scene.id,
                renderSnapshot = cur.renderSnapshot.copy(
                    sceneId = scene.id,
                    visualMode = scene.mode,
                    templateConfig = nextTpl
                )
            )
        )
    }

    fun setVisualMode(mode: VisualMode) {
        val cur = _project.value ?: return
        val currentScene = SceneCatalog.find(cur.activeSceneId)
        if (currentScene.mode == mode) return
        val nextSceneId = if (mode == VisualMode.TWO_D) {
            SceneCatalog.DEFAULT_2D_LOOK_ID
        } else {
            SceneCatalog.DEFAULT_SCENE_ID
        }
        updateScene(nextSceneId)
    }

    fun openTemplatePicker() {
        val cur = _project.value ?: return
        if (_templatePickerState.value.isOpen) return
        prePickerProjectBaseline = cur
        val isArtActive = SceneCatalog.twoDArtLooks.any { it.id == cur.activeSceneId }
        val tpl = cur.renderSnapshot.templateConfig
        val activeKind = TemplateKind.fromSceneId(cur.activeSceneId) ?: tpl.templateKind
        val selectedIdx = if (activeKind in TemplateKind.fiveTemplates) {
            TemplatePickerGridLayout.indexOf(activeKind, tpl.variant)
        } else {
            TemplatePickerGridLayout.indexOf(TemplateKind.BLOB, tpl.variant)
        }
        _templatePickerState.value = TemplatePickerState(
            isOpen = true,
            categoryTab = if (isArtActive) 1 else 0,
            selectedCellIndex = selectedIdx,
            isFrozen = false,
            scrollRows = 0f
        )
        // Enter 2D live preview without adding any Undo entry until Apply/None is tapped
        if (SceneCatalog.find(cur.activeSceneId).mode != VisualMode.TWO_D || isArtActive) {
            val previewKind = if (activeKind in TemplateKind.fiveTemplates) activeKind else TemplateKind.BLOB
            _project.value = cur.copy(
                activeSceneId = previewKind.sceneId,
                renderSnapshot = cur.renderSnapshot.copy(
                    sceneId = previewKind.sceneId,
                    visualMode = VisualMode.TWO_D,
                    templateConfig = tpl.copy(templateKind = previewKind)
                )
            )
        }
    }

    fun setPickerCategoryTab(tab: Int) {
        val cur = _project.value
        val clamped = tab.coerceIn(0, 1)
        _templatePickerState.value = _templatePickerState.value.copy(categoryTab = clamped)
        if (cur != null && _templatePickerState.value.isOpen) {
            if (clamped == 0) {
                val (kind, variant) = TemplatePickerGridLayout.cellAt(_templatePickerState.value.selectedCellIndex)
                selectPickerTemplateCell(kind, variant)
            } else {
                val artId = SceneCatalog.twoDArtLooks.firstOrNull { it.id == cur.activeSceneId }?.id
                    ?: SceneCatalog.twoDArtLooks.first().id
                selectPickerArtLook(artId)
            }
        }
    }

    fun setPickerScrollRows(scrollRows: Float) {
        _templatePickerState.value = _templatePickerState.value.copy(
            scrollRows = scrollRows.coerceIn(0f, 3f)
        )
    }

    fun selectPickerTemplateCell(kind: TemplateKind, variant: TemplateVariant) {
        val cur = _project.value ?: return
        val safeKind = if (kind in TemplateKind.fiveTemplates) kind else TemplateKind.BLOB
        val cellIdx = TemplatePickerGridLayout.indexOf(safeKind, variant)
        _templatePickerState.value = _templatePickerState.value.copy(
            categoryTab = 0,
            selectedCellIndex = cellIdx
        )
        // Live preview mutation (0 Undo steps until Apply)
        _project.value = cur.copy(
            activeSceneId = safeKind.sceneId,
            renderSnapshot = cur.renderSnapshot.copy(
                sceneId = safeKind.sceneId,
                visualMode = VisualMode.TWO_D,
                templateConfig = cur.renderSnapshot.templateConfig.copy(
                    templateKind = safeKind,
                    variant = variant
                )
            )
        )
    }

    fun selectPickerArtLook(sceneId: String) {
        val cur = _project.value ?: return
        val scene = SceneCatalog.find(sceneId)
        _templatePickerState.value = _templatePickerState.value.copy(categoryTab = 1)
        _project.value = cur.copy(
            activeSceneId = scene.id,
            renderSnapshot = cur.renderSnapshot.copy(
                sceneId = scene.id,
                visualMode = VisualMode.TWO_D
            )
        )
    }

    fun applyTemplatePicker() {
        val cur = _project.value
        val baseline = prePickerProjectBaseline
        prePickerProjectBaseline = null
        _templatePickerState.value = TemplatePickerState()
        if (cur != null && baseline != null && baseline != cur) {
            undoStack.addLast(baseline)
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
            syncUndoRedoFlags()
            scheduleAutosave(cur)
            videoAudioController.syncState(cur, _isPlaying.value, _playheadMs.value)
        }
    }

    fun applyNoneTemplate() {
        val cur = _project.value ?: return
        val baseline = prePickerProjectBaseline ?: cur
        prePickerProjectBaseline = null
        _templatePickerState.value = TemplatePickerState()
        val noneSceneId = TemplateKind.NONE.sceneId
        val next = cur.copy(
            activeSceneId = noneSceneId,
            renderSnapshot = cur.renderSnapshot.copy(
                sceneId = noneSceneId,
                visualMode = VisualMode.TWO_D,
                templateConfig = cur.renderSnapshot.templateConfig.copy(templateKind = TemplateKind.NONE)
            )
        )
        if (baseline != next) {
            undoStack.addLast(baseline)
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
            syncUndoRedoFlags()
        }
        _project.value = next
        scheduleAutosave(next)
        videoAudioController.syncState(next, _isPlaying.value, _playheadMs.value)
    }

    fun cancelTemplatePicker() {
        val baseline = prePickerProjectBaseline
        prePickerProjectBaseline = null
        _templatePickerState.value = TemplatePickerState()
        if (baseline != null) {
            _project.value = baseline
            videoAudioController.syncState(baseline, _isPlaying.value, _playheadMs.value)
        }
    }

    fun toggleDiagnosticsHud() {
        _showDiagnosticsHud.value = !_showDiagnosticsHud.value
    }

    fun reportRenderTelemetry(snapshot: RenderTelemetrySnapshot) {
        _renderTelemetry.value = snapshot
    }

    fun updateRenderSnapshot(transform: (SceneRenderSnapshot) -> SceneRenderSnapshot) {
        val cur = _project.value ?: return
        val nextSnap = transform(cur.renderSnapshot.copy(sceneId = cur.activeSceneId))
        val resolvedScene = SceneCatalog.find(nextSnap.sceneId)
        val maybeKind = TemplateKind.fromSceneId(resolvedScene.id)
        val syncedTemplate = if (maybeKind != null) {
            nextSnap.templateConfig.copy(templateKind = maybeKind)
        } else {
            nextSnap.templateConfig
        }
        applyProjectMutation(
            cur.copy(
                activeSceneId = resolvedScene.id,
                renderSnapshot = nextSnap.copy(
                    sceneId = resolvedScene.id,
                    visualMode = resolvedScene.mode,
                    templateConfig = syncedTemplate
                )
            )
        )
    }

    fun updateTemplateConfig(transform: (TwoDTemplateConfig) -> TwoDTemplateConfig) {
        updateRenderSnapshot { snap ->
            snap.copy(templateConfig = transform(snap.templateConfig))
        }
    }

    fun applyTemplateGestureDelta(dxNorm: Float, dyNorm: Float, zoomFactor: Float) {
        val cur = _project.value ?: return
        val tpl = cur.renderSnapshot.templateConfig
        val nextScale = (tpl.sizeScale * zoomFactor).coerceIn(0.5f, 2.0f)
        val aspect = cur.formatPreset.aspectRatio
        val clamped = TemplateEnvelopeMath.clampSafeOffset(
            offsetX = tpl.offsetX + dxNorm,
            offsetY = tpl.offsetY + dyNorm,
            aspectRatio = aspect,
            sizeScale = nextScale
        )
        val next = cur.copy(
            renderSnapshot = cur.renderSnapshot.copy(
                templateConfig = tpl.copy(
                    offsetX = clamped.first,
                    offsetY = clamped.second,
                    sizeScale = nextScale
                )
            )
        )
        _project.value = next
        scheduleAutosave(next)
    }

    fun setTemplateVariant(variant: TemplateVariant) {
        updateTemplateConfig { it.copy(variant = variant) }
    }

    fun setTemplateSizeScale(sizeScale: Float) {
        updateTemplateConfig { it.copy(sizeScale = sizeScale.coerceIn(0.5f, 2.0f)) }
    }

    fun setTemplateSensitivity(sensitivity: Float) {
        updateTemplateConfig { it.copy(sensitivity = sensitivity.coerceIn(0.5f, 2.0f)) }
    }

    fun setTemplateIntensity(intensity: Float) {
        updateTemplateConfig { it.copy(intensity = intensity.coerceIn(0.5f, 1.5f)) }
    }

    fun setTemplateRotationDeg(deg: Float) {
        updateTemplateConfig { it.copy(rotationDeg = deg.coerceIn(-180f, 180f)) }
    }

    fun setTemplateCoverFit(coverFit: CoverFitMode) {
        updateTemplateConfig { it.copy(coverFit = coverFit) }
    }

    fun setTemplatePlateEnabled(enabled: Boolean) {
        updateTemplateConfig { it.copy(plateEnabled = enabled) }
    }

    fun setTemplateAccentHex(hex: Long) {
        updateTemplateConfig { it.copy(accentHex = hex) }
    }

    fun resetTemplateTransform() {
        updateTemplateConfig {
            it.copy(offsetX = 0f, offsetY = 0f, sizeScale = 1.0f, rotationDeg = 0f)
        }
    }

    fun importCoverImage(sourceUri: String) {
        val cur = _project.value ?: return
        val trimmed = sourceUri.trim()
        if (trimmed.isBlank()) return
        coverImportJob?.cancel()
        coverImportJob = viewModelScope.launch {
            val res = GlTextureLoader.importCoverImage(appContext, cur.id, trimmed)
            res.onSuccess { imported ->
                updateTemplateConfig {
                    it.copy(
                        coverImageUri = imported.sourceUri,
                        coverImageLocalPath = imported.localPath,
                        coverImageHash = imported.sha256Hash
                    )
                }
            }.onFailure { err ->
                _backdropImportState.value = BackdropImportState.Error(
                    err.localizedMessage ?: "Failed to load cover artwork"
                )
            }
        }
    }

    fun clearCoverImage() {
        val cur = _project.value ?: return
        val oldPath = cur.renderSnapshot.templateConfig.coverImageLocalPath
        if (oldPath.isNotBlank()) {
            runCatching { java.io.File(oldPath).delete() }
        }
        updateTemplateConfig {
            it.copy(coverImageUri = "", coverImageLocalPath = "", coverImageHash = "")
        }
    }

    fun setBackdropMode(mode: BackdropMode) {
        updateRenderSnapshot { it.copy(backdropMode = mode) }
    }

    fun setBackdropOpacity(opacity: Float) {
        updateRenderSnapshot { it.copy(backdropOpacity = opacity.coerceIn(0f, 1f)) }
    }

    fun toggleBackdropVideoMuted() {
        val cur = _project.value ?: return
        val currentMuted = cur.renderSnapshot.backdropEffects.backdropVideoMuted
        setBackdropVideoMuted(!currentMuted)
    }

    fun setBackdropVideoMuted(muted: Boolean) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(backdropVideoMuted = muted)
            )
        }
    }

    fun setBackdropDim(dimFraction: Float) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(dimFraction = dimFraction.coerceIn(0f, 0.80f))
            )
        }
    }

    fun setBackdropBlackAndWhite(enabled: Boolean) {
        updateRenderSnapshot { snap ->
            snap.copy(backdropEffects = snap.backdropEffects.copy(blackAndWhite = enabled))
        }
    }

    fun setBackdropNegative(enabled: Boolean) {
        updateRenderSnapshot { snap ->
            snap.copy(backdropEffects = snap.backdropEffects.copy(negative = enabled))
        }
    }

    fun setBackdropBrightness(brightness: Float) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(brightness = brightness.coerceIn(-0.4f, 0.4f))
            )
        }
    }

    fun setBackdropContrast(contrast: Float) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(contrast = contrast.coerceIn(0.5f, 1.8f))
            )
        }
    }

    fun setBackdropSaturation(saturation: Float) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(saturation = saturation.coerceIn(0.0f, 2.0f))
            )
        }
    }

    fun setBackdropBlurPx(blurPx: Float) {
        updateRenderSnapshot { snap ->
            snap.copy(
                backdropEffects = snap.backdropEffects.copy(blurPx = blurPx.coerceIn(0.0f, 8.0f))
            )
        }
    }

    fun setCustomMediaFit(fit: CoverFitMode) {
        updateRenderSnapshot { snap ->
            snap.copy(backdropEffects = snap.backdropEffects.copy(customMediaFit = fit))
        }
    }

    fun setForegroundBlendMode(mode: ForegroundBlendMode) {
        updateRenderSnapshot { it.copy(foregroundBlendMode = mode) }
    }

    fun setDropShadowStrength(strength: Float) {
        updateRenderSnapshot { it.copy(dropShadowStrength = strength.coerceIn(0f, 1f)) }
    }

    fun setBloomIntensity(intensity: Float) {
        updateRenderSnapshot { it.copy(bloomIntensity = intensity.coerceIn(0f, 1f)) }
    }

    fun setFogDensity(density: Float) {
        updateRenderSnapshot { it.copy(fogDensity = density.coerceIn(0f, 1f)) }
    }

    fun setVignetteIntensity(intensity: Float) {
        updateRenderSnapshot { it.copy(vignetteIntensity = intensity.coerceIn(0f, 1f)) }
    }

    fun clearBackdropImportError() {
        if (_backdropImportState.value is BackdropImportState.Error) {
            _backdropImportState.value = BackdropImportState.Idle
        }
    }

    fun importCustomBackdrop(sourceUriOrUrl: String) {
        val cur = _project.value ?: return
        val trimmed = sourceUriOrUrl.trim()
        if (trimmed.isBlank()) {
            _backdropImportState.value = BackdropImportState.Error("Pilih media lokal yang valid terlebih dahulu")
            return
        }
        backdropImportJob?.cancel()
        backdropImportJob = viewModelScope.launch {
            _backdropImportState.value = BackdropImportState.Loading
            val res = GlTextureLoader.importBackdropMedia(appContext, cur.id, trimmed)
            res.onSuccess { imported ->
                _backdropImportState.value = BackdropImportState.Idle
                val targetMode = when (imported.mediaKind) {
                    BackdropMediaKind.IMAGE -> BackdropMode.CUSTOM_IMAGE
                    BackdropMediaKind.GIF -> BackdropMode.CUSTOM_GIF
                    BackdropMediaKind.VIDEO -> BackdropMode.CUSTOM_VIDEO
                }
                updateRenderSnapshot {
                    it.copy(
                        backdropMode = targetMode,
                        customBackdropUri = imported.sourceUri,
                        customBackdropLocalPath = imported.localPath,
                        customBackdropHash = imported.sha256Hash,
                        backdropEffects = it.backdropEffects.copy(
                            backdropVideoMuted = if (targetMode == BackdropMode.CUSTOM_VIDEO) true else it.backdropEffects.backdropVideoMuted
                        )
                    )
                }
            }.onFailure { err ->
                _backdropImportState.value = BackdropImportState.Error(
                    err.localizedMessage ?: "Gagal memuat media latar belakang"
                )
            }
        }
    }

    fun setUseInputVideoBackdrop(enabled: Boolean) {
        val cur = _project.value ?: return
        val snap = cur.renderSnapshot
        val defaultMode = SceneCatalog.defaultBackdropModeFor(cur.activeSceneId)
        if (enabled) {
            if (!snap.hasInputVideoBackdrop) return
            updateRenderSnapshot {
                it.copy(
                    backdropMode = BackdropMode.CUSTOM_VIDEO,
                    customBackdropUri = it.sourceVideoBackdropUri,
                    customBackdropLocalPath = it.sourceVideoBackdropLocalPath,
                    customBackdropHash = it.sourceVideoBackdropHash,
                    backdropEffects = it.backdropEffects.copy(backdropVideoMuted = true)
                )
            }
        } else {
            if (snap.isUsingInputVideoBackdrop || snap.backdropMode == BackdropMode.CUSTOM_VIDEO) {
                updateRenderSnapshot {
                    it.copy(backdropMode = defaultMode)
                }
            }
        }
    }

    fun toggleInputVideoBackdrop() {
        val cur = _project.value ?: return
        val snap = cur.renderSnapshot
        if (snap.backdropMode == BackdropMode.CUSTOM_VIDEO) {
            setUseInputVideoBackdrop(false)
        } else if (snap.hasInputVideoBackdrop) {
            setUseInputVideoBackdrop(true)
        }
    }

    fun clearCustomBackdrop() {
        val cur = _project.value ?: return
        val snap = cur.renderSnapshot
        val oldPath = snap.customBackdropLocalPath
        val audioDirPrefix = java.io.File(appContext.filesDir, "audio").absolutePath
        if (oldPath.isNotBlank() &&
            oldPath != snap.sourceVideoBackdropLocalPath &&
            !oldPath.startsWith(audioDirPrefix)
        ) {
            runCatching { java.io.File(oldPath).delete() }
        }
        _backdropImportState.value = BackdropImportState.Idle
        val fallbackMode = SceneCatalog.defaultBackdropModeFor(cur.activeSceneId)
        updateRenderSnapshot {
            it.copy(
                backdropMode = fallbackMode,
                customBackdropUri = "",
                customBackdropLocalPath = "",
                customBackdropHash = ""
            )
        }
    }

    fun updateFormatPreset(preset: FormatPreset) {
        val cur = _project.value ?: return
        val settings = _exportSettings.value
        val dims = settings.resolutionTier.computeDimensions(preset.aspectRatio)
        val recMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, settings.fps)
        _exportSettings.value = settings.copy(videoBitrateMbps = recMbps)
        resetTerminalExportStateForNewSettings()
        applyProjectMutation(
            cur.copy(
                formatPreset = preset,
                resolutionWidth = dims.first,
                resolutionHeight = dims.second,
                fps = settings.fps
            )
        )
        refreshExportHardwareCapabilities()
    }

    fun setExportResolutionTier(tier: ResolutionTier) {
        val cur = _project.value
        val aspect = cur?.formatPreset?.aspectRatio ?: FormatPreset.CANVAS.aspectRatio
        val dims = tier.computeDimensions(aspect)
        val settings = _exportSettings.value
        val recMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, settings.fps)
        _exportSettings.value = settings.copy(
            resolutionTier = tier,
            videoBitrateMbps = recMbps
        )
        if (cur != null) {
            val updated = cur.copy(
                resolutionWidth = dims.first,
                resolutionHeight = dims.second
            )
            _project.value = updated
            scheduleAutosave(updated)
        }
        resetTerminalExportStateForNewSettings()
        refreshExportHardwareCapabilities()
    }

    fun setExportFps(fps: Int) {
        if (fps !in ExportSettings.SUPPORTED_FPS_OPTIONS) return
        val hw = _hardwareFpsSupport.value
        if (!hw.isSupported(fps)) return
        val cur = _project.value
        val aspect = cur?.formatPreset?.aspectRatio ?: FormatPreset.CANVAS.aspectRatio
        val settings = _exportSettings.value
        val dims = settings.resolutionTier.computeDimensions(aspect)
        val recMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(dims.first, dims.second, fps)
        _exportSettings.value = settings.copy(
            fps = fps,
            videoBitrateMbps = recMbps
        )
        if (cur != null) {
            val updated = cur.copy(fps = fps)
            _project.value = updated
            scheduleAutosave(updated)
        }
        resetTerminalExportStateForNewSettings()
    }

    fun setExportVideoBitrateMbps(mbps: Int) {
        val snapped = ExportSettings.VIDEO_BITRATE_STEPS_MBPS.minByOrNull { kotlin.math.abs(it - mbps) } ?: 20
        _exportSettings.value = _exportSettings.value.copy(videoBitrateMbps = snapped)
        resetTerminalExportStateForNewSettings()
    }

    fun setExportAudioBitrateKbps(kbps: Int) {
        if (kbps !in ExportSettings.AUDIO_BITRATE_OPTIONS_KBPS) return
        _exportSettings.value = _exportSettings.value.copy(audioBitrateKbps = kbps)
        resetTerminalExportStateForNewSettings()
    }

    fun setExportSuperResolution(enabled: Boolean) {
        _exportSettings.value = _exportSettings.value.copy(superResolutionEnabled = enabled)
        resetTerminalExportStateForNewSettings()
    }

    fun setExportOpticalFlow(enabled: Boolean) {
        _exportSettings.value = _exportSettings.value.copy(opticalFlowEnabled = enabled)
        resetTerminalExportStateForNewSettings()
    }

    private fun resetTerminalExportStateForNewSettings() {
        val current = _exportState.value
        if (current is ExportUiState.Succeeded || current is ExportUiState.Failed) {
            val cp = cachedCheckpoint?.first
            _exportState.value = if (cp != null && cp.totalFrames > 0) {
                val pct = ((cp.frameIndex.toFloat() / cp.totalFrames.toFloat()) * 100f).toInt().coerceIn(1, 99)
                ExportUiState.CheckpointAvailable(cp.frameIndex, cp.totalFrames, pct)
            } else {
                ExportUiState.Idle
            }
        }
    }

    fun refreshExportHardwareCapabilities() {
        val aspect = _project.value?.formatPreset?.aspectRatio ?: FormatPreset.CANVAS.aspectRatio
        val settings = _exportSettings.value
        val (w, h) = settings.resolutionTier.computeDimensions(aspect)
        _hardwareFpsSupport.value = _hardwareFpsSupport.value.copy(
            width = w,
            height = h,
            isProbing = true
        )
        hardwareProbeJob?.cancel()
        hardwareProbeJob = viewModelScope.launch {
            val result = hardwareProbe.queryH264Support(w, h)
            _hardwareFpsSupport.value = result
            val latest = _exportSettings.value
            if (!result.isSupported(latest.fps)) {
                val safeFps = result.highestSupportedFps()
                val recMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(w, h, safeFps)
                _exportSettings.value = latest.copy(fps = safeFps, videoBitrateMbps = recMbps)
                _project.value?.let { cur ->
                    if (cur.fps != safeFps) {
                        val updated = cur.copy(fps = safeFps)
                        _project.value = updated
                        scheduleAutosave(updated)
                    }
                }
            }
        }
    }

    fun updateMapping(item: MappingItem) {
        val cur = _project.value ?: return
        val updatedList = cur.mappings.map { if (it.id == item.id) item else it }
        applyProjectMutation(cur.copy(mappings = updatedList))
    }

    fun addDefaultMapping() {
        val cur = _project.value ?: return
        val newItem = MappingItem(
            id = "m_${System.currentTimeMillis()}",
            source = MappingSource.ENERGY,
            target = MappingTarget.SCALE,
            min = 0.8f,
            max = 1.3f,
            curve = MappingCurve.EASE_OUT,
            threshold = 0.1f,
            enabled = true
        )
        applyProjectMutation(cur.copy(mappings = cur.mappings + newItem))
    }

    fun removeMapping(id: String) {
        val cur = _project.value ?: return
        applyProjectMutation(cur.copy(mappings = cur.mappings.filterNot { it.id == id }))
    }

    fun updateTrimRange(startMs: Long, endMs: Long) {
        val cur = _project.value ?: return
        val s = startMs.coerceIn(0L, max(0L, cur.durationMs - 1000L))
        val e = endMs.coerceIn(s + 1000L, max(s + 1000L, cur.durationMs))
        applyProjectMutation(cur.copy(trimStartMs = s, trimEndMs = e))
    }

    fun addKeyframeAtPlayhead(): Boolean {
        val cur = _project.value ?: return false
        val t = _playheadMs.value
        if (t < 0L || t > cur.durationMs) return false
        val kf = KeyframeItem(
            id = "kf_${System.currentTimeMillis()}",
            timestampMs = t,
            sceneId = cur.activeSceneId,
            intensity = 1.0f
        )
        val sorted = (cur.keyframes + kf).sortedBy { it.timestampMs }
        applyProjectMutation(cur.copy(keyframes = sorted))
        return true
    }

    fun updateKeyframe(
        id: String,
        sceneId: String? = null,
        intensity: Float? = null
    ) {
        val cur = _project.value ?: return
        var changed = false
        val updated = cur.keyframes.map { kf ->
            if (kf.id == id) {
                changed = true
                val nextScene = sceneId?.let { SceneCatalog.find(it).id } ?: kf.sceneId
                val nextIntensity = intensity?.coerceIn(0.25f, 2.0f) ?: kf.intensity
                kf.copy(sceneId = nextScene, intensity = nextIntensity)
            } else {
                kf
            }
        }
        if (changed) {
            applyProjectMutation(cur.copy(keyframes = updated))
        }
    }

    fun removeKeyframe(id: String) {
        val cur = _project.value ?: return
        applyProjectMutation(cur.copy(keyframes = cur.keyframes.filterNot { it.id == id }))
    }

    fun updateCanvasSegment(
        startMs: Long? = null,
        durationMs: Long? = null,
        loopMode: CanvasLoopMode? = null,
        includeAudio: Boolean? = null
    ) {
        val cur = _project.value ?: return
        val dur = (durationMs ?: cur.canvasSegment.durationMs).coerceIn(3000L, 8000L)
        val maxStart = max(0L, cur.durationMs - dur)
        val start = (startMs ?: cur.canvasSegment.startMs).coerceIn(0L, maxStart)
        val nextLoop = loopMode ?: cur.canvasSegment.loopMode

        applyProjectMutation(
            cur.copy(
                canvasSegment = cur.canvasSegment.copy(
                    startMs = start,
                    durationMs = dur,
                    loopMode = nextLoop,
                    includeAudio = includeAudio ?: cur.canvasSegment.includeAudio
                )
            )
        )
    }

    fun setFlashLimiterEnabled(enabled: Boolean) {
        val cur = _project.value ?: return
        applyProjectMutation(
            cur.copy(limiterConfig = cur.limiterConfig.copy(enabled = enabled))
        )
    }

    fun setLatencyOffsetMs(offsetMs: Int) {
        val cur = _project.value ?: return
        applyProjectMutation(cur.copy(latencyOffsetMs = offsetMs.coerceIn(-200, 200)))
    }

    fun toggleSafeAreaOverlay() {
        _showSafeArea.value = !_showSafeArea.value
    }

    fun reportPreviewFps(fps: Int) {
        _previewFps.value = fps
        if (fps < 28) {
            lowFpsConsecutiveCount++
            if (lowFpsConsecutiveCount >= 6) {
                _adaptiveReducedQuality.value = true
            }
            if (_templatePickerState.value.isOpen && !_templatePickerState.value.isFrozen && lowFpsConsecutiveCount >= 4) {
                _templatePickerState.value = _templatePickerState.value.copy(isFrozen = true)
            }
        } else {
            lowFpsConsecutiveCount = 0
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val current = _project.value ?: return
        redoStack.addLast(current)
        val prev = undoStack.removeLast()
        _project.value = prev
        syncUndoRedoFlags()
        scheduleAutosave(prev)
        videoAudioController.syncState(prev, _isPlaying.value, _playheadMs.value)
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val current = _project.value ?: return
        undoStack.addLast(current)
        val next = redoStack.removeLast()
        _project.value = next
        syncUndoRedoFlags()
        scheduleAutosave(next)
        videoAudioController.syncState(next, _isPlaying.value, _playheadMs.value)
    }

    private fun applyProjectMutation(next: ProjectState) {
        val prev = _project.value
        if (prev != null) {
            undoStack.addLast(prev)
            if (undoStack.size > 50) undoStack.removeFirst()
            redoStack.clear()
            syncUndoRedoFlags()
        }
        _project.value = next
        scheduleAutosave(next)
        videoAudioController.syncState(next, _isPlaying.value, _playheadMs.value)
    }

    private fun syncUndoRedoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    private fun scheduleAutosave(updated: ProjectState) {
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(1000L)
            repository.saveProjectLocal(updated)
        }
    }

    fun startExport(resumeFromCheckpoint: Boolean = false) {
        val cur = _project.value ?: return
        val tl = _timeline.value ?: return
        pausePlayback()

        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            val currentSettings = _exportSettings.value
            val cpToUse = if (resumeFromCheckpoint) cachedCheckpoint else null
            val activeFps = currentSettings.fps.coerceIn(24, 144)
            val totalEstFrames = if (cur.formatPreset == FormatPreset.CANVAS) {
                ((cur.canvasSegment.durationMs / 1000f) * activeFps).toInt()
            } else {
                (((cur.trimEndMs - cur.trimStartMs) / 1000f) * activeFps).toInt()
            }

            _exportState.value = ExportUiState.Running("WARMUP", 0, max(1, totalEstFrames), 0)

            val res = Mp4ExportPipeline.exportMp4(
                context = appContext,
                project = cur,
                timeline = tl,
                preset = cur.formatPreset,
                plan = activePlan,
                repository = repository,
                exportSettings = currentSettings,
                resumeCheckpoint = cpToUse,
                onProgress = { ev ->
                    when (ev) {
                        ExportProgressEvent.WarmingUp ->
                            _exportState.value = ExportUiState.Running("WARMUP", 0, max(1, totalEstFrames), 0)
                        is ExportProgressEvent.Encoding ->
                            _exportState.value = ExportUiState.Running("ENCODING", ev.frameIndex, ev.totalFrames, ev.etaSeconds)
                    }
                }
            )

            res.onSuccess { exportResult ->
                cachedCheckpoint = null
                repository.recordCompletedExport(
                    ownerId = currentUserId,
                    projectId = cur.id,
                    preset = cur.formatPreset,
                    width = exportResult.width,
                    height = exportResult.height,
                    fps = exportResult.fps,
                    durationSeconds = exportResult.durationSeconds,
                    sizeBytes = exportResult.sizeBytes
                )
                _exportState.value = ExportUiState.Succeeded(exportResult)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) return@onFailure
                val code = (err as? Mp4ExportException)?.errorCode ?: "EXPORT_FAILED"
                _exportState.value = ExportUiState.Failed(code)
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        val cur = _project.value ?: return
        viewModelScope.launch {
            cachedCheckpoint = repository.loadExportCheckpoint(cur.id)
            val cp = cachedCheckpoint?.first
            _exportState.value = if (cp != null && cp.totalFrames > 0) {
                val pct = ((cp.frameIndex.toFloat() / cp.totalFrames.toFloat()) * 100f).toInt().coerceIn(1, 99)
                ExportUiState.CheckpointAvailable(cp.frameIndex, cp.totalFrames, pct)
            } else {
                ExportUiState.Idle
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        importJob?.cancel()
        openProjectJob?.cancel()
        backdropImportJob?.cancel()
        coverImportJob?.cancel()
        exportJob?.cancel()
        hardwareProbeJob?.cancel()
        autosaveJob?.cancel()
        playbackTickerJob?.cancel()
        audioPlayer.release()
        videoAudioController.release()
    }

    companion object {
        fun formatDurationMs(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val min = totalSec / 60L
            val sec = totalSec % 60L
            return "%d:%02d".format(min, sec)
        }
    }
}
