package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import com.example.core.model.SceneCatalog
import com.example.core.model.VisualMode
import com.example.R
import com.example.platform.render.VisualizerPreviewSurface
import com.example.ui.viewmodel.StudioEditorViewModel
import com.example.ui.viewmodel.TemplatePickerState
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioEditorScreen(
    viewModel: StudioEditorViewModel,
    onBack: () -> Unit,
    onOpenExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val project by viewModel.project.collectAsStateWithLifecycle()
    val timeline by viewModel.timeline.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val playheadMs by viewModel.playheadMs.collectAsStateWithLifecycle()
    val previewFps by viewModel.previewFps.collectAsStateWithLifecycle()
    val adaptiveReducedQuality by viewModel.adaptiveReducedQuality.collectAsStateWithLifecycle()
    val showSafeArea by viewModel.showSafeArea.collectAsStateWithLifecycle()
    val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
    val canRedo by viewModel.canRedo.collectAsStateWithLifecycle()
    val backdropImportState by viewModel.backdropImportState.collectAsStateWithLifecycle()
    val showDiagnosticsHud by viewModel.showDiagnosticsHud.collectAsStateWithLifecycle()
    val renderTelemetry by viewModel.renderTelemetry.collectAsStateWithLifecycle()
    val pickerState by viewModel.templatePickerState.collectAsStateWithLifecycle()
    val migratedLookNotice by viewModel.migratedLookNotice.collectAsStateWithLifecycle()
    var showEnvironmentSheet by remember { mutableStateOf(false) }

    val reducedMotionActive = remember {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    // Keep screen awake during live playback
    DisposableEffect(isPlaying) {
        val window = context.findActivityOrNull()?.window
        if (isPlaying) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler {
        if (pickerState.isOpen) {
            viewModel.cancelTemplatePicker()
        } else {
            viewModel.pausePlayback()
            onBack()
        }
    }

    val currentProject = project
    if (currentProject == null) {
        Scaffold(modifier = modifier) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        }
        return
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabLabels = listOf(
        stringResource(R.string.editor_tab_scenes),
        stringResource(R.string.editor_tab_mapping),
        stringResource(R.string.editor_tab_timeline),
        stringResource(R.string.editor_tab_settings)
    )

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (pickerState.isOpen) {
                                viewModel.cancelTemplatePicker()
                            } else {
                                viewModel.pausePlayback()
                                onBack()
                            }
                        },
                        modifier = Modifier.testTag("editor_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                title = {
                    Text(
                        text = if (pickerState.isOpen) {
                            stringResource(R.string.picker_category_templates)
                        } else {
                            currentProject.title
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    AssistChip(
                        onClick = viewModel::toggleDiagnosticsHud,
                        label = {
                            Text(
                                text = stringResource(R.string.editor_fps_badge, previewFps),
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        modifier = Modifier.testTag("topbar_fps_hud_chip")
                    )
                    Spacer(Modifier.size(6.dp))
                    if (pickerState.isOpen) {
                        FilledIconButton(
                            onClick = viewModel::applyTemplatePicker,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .size(48.dp)
                                .testTag("picker_top_apply_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = stringResource(R.string.picker_apply)
                            )
                        }
                    } else {
                        Button(
                            onClick = {
                                viewModel.pausePlayback()
                                onOpenExport()
                            },
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .height(48.dp)
                                .testTag("editor_export_button")
                        ) {
                            Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(4.dp))
                            Text(stringResource(R.string.editor_export_cta))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        val effectiveTimeSec = ((playheadMs + currentProject.latencyOffsetMs).coerceAtLeast(0L)) / 1000f

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isWide = maxWidth >= 840.dp
            val maxPreviewH = if (pickerState.isOpen) {
                (maxHeight * 0.56f).coerceAtLeast(220.dp)
            } else {
                (maxHeight * 0.40f).coerceAtLeast(180.dp)
            }

            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.5f)
                            .fillMaxHeight()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VisualizerPreviewSurface(
                            project = currentProject,
                            timeline = timeline,
                            currentTimeSec = effectiveTimeSec,
                            isPlaying = isPlaying,
                            showSafeAreaOverlay = showSafeArea,
                            contentDescriptionText = stringResource(R.string.editor_preview_cd),
                            safeAreaLabel = stringResource(R.string.safety_safe_area_toggle),
                            onFpsSample = viewModel::reportPreviewFps,
                            adaptiveReducedQuality = adaptiveReducedQuality,
                            showDiagnosticsHud = showDiagnosticsHud,
                            telemetryOverride = renderTelemetry,
                            onTelemetrySample = viewModel::reportRenderTelemetry,
                            pickerActive = pickerState.isOpen && pickerState.categoryTab == 0,
                            pickerSelectedCellIndex = pickerState.selectedCellIndex,
                            pickerFrozen = pickerState.isFrozen,
                            pickerScrollRows = pickerState.scrollRows,
                            onPickerCellSelected = viewModel::selectPickerTemplateCell,
                            onTemplateGesture = viewModel::applyTemplateGestureDelta,
                            onToggleVideoMute = viewModel::toggleBackdropVideoMuted,
                            onToggleVideoBackdrop = viewModel::toggleInputVideoBackdrop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                        MiniPlayerBar(
                            isPlaying = isPlaying,
                            playheadMs = playheadMs,
                            durationMs = currentProject.durationMs,
                            onTogglePlay = viewModel::togglePlayPause,
                            onSeekToMs = viewModel::seekToMs
                        )
                        if (pickerState.isOpen && pickerState.isFrozen) {
                            Text(
                                text = stringResource(R.string.picker_frozen_notice),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        } else if (adaptiveReducedQuality) {
                            Text(
                                text = stringResource(R.string.editor_adaptive_quality_notice),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (!pickerState.isOpen) {
                            TransportControlsRow(
                                isPlaying = isPlaying,
                                playheadMs = playheadMs,
                                durationMs = currentProject.durationMs,
                                canUndo = canUndo,
                                canRedo = canRedo,
                                showDiagnosticsHud = showDiagnosticsHud,
                                onSeekStart = { viewModel.seekToMs(0L) },
                                onSeekBack = { viewModel.seekRelativeMs(-1000L) },
                                onTogglePlay = viewModel::togglePlayPause,
                                onSeekForward = { viewModel.seekRelativeMs(1000L) },
                                onSeekEnd = { viewModel.seekToMs(currentProject.durationMs) },
                                onUndo = viewModel::undo,
                                onRedo = viewModel::redo,
                                onToggleHud = viewModel::toggleDiagnosticsHud,
                                onOpenEnvironmentSheet = { showEnvironmentSheet = true }
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.5f)
                            .fillMaxHeight()
                    ) {
                        if (pickerState.isOpen) {
                            TemplatePickerControlPanel(
                                pickerState = pickerState,
                                activeSceneId = currentProject.activeSceneId,
                                onSelectCategory = viewModel::setPickerCategoryTab,
                                onSelectArtLook = viewModel::selectPickerArtLook,
                                onCancel = viewModel::cancelTemplatePicker,
                                onNone = viewModel::applyNoneTemplate,
                                onApply = viewModel::applyTemplatePicker,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            if (migratedLookNotice) {
                                LegacyMigrationBanner(onDismiss = viewModel::dismissMigratedLookNotice)
                            }
                            FiveToolEditorBar(
                                selectedTab = selectedTab,
                                onOpenTemplatePicker = viewModel::openTemplatePicker,
                                onSelectAudioTool = { selectedTab = 1 },
                                onSelectSpectrumTool = {
                                    viewModel.setVisualMode(VisualMode.TWO_D)
                                    selectedTab = 0
                                },
                                onOpenEffects = { showEnvironmentSheet = true },
                                onDone = {
                                    viewModel.pausePlayback()
                                    onBack()
                                }
                            )
                            PrimaryTabRow(selectedTabIndex = selectedTab) {
                                tabLabels.forEachIndexed { index, label ->
                                    Tab(
                                        selected = selectedTab == index,
                                        onClick = { selectedTab = index },
                                        text = { Text(label, maxLines = 1) },
                                        modifier = Modifier.testTag("editor_tab_$index")
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp)
                            ) {
                                EditorTabContent(
                                    selectedTab = selectedTab,
                                    viewModel = viewModel,
                                    project = currentProject,
                                    timeline = timeline,
                                    playheadMs = playheadMs,
                                    showSafeArea = showSafeArea,
                                    reducedMotionActive = reducedMotionActive,
                                    onOpenEnvironmentSheet = { showEnvironmentSheet = true }
                                )
                            }
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (migratedLookNotice && !pickerState.isOpen) {
                        LegacyMigrationBanner(onDismiss = viewModel::dismissMigratedLookNotice)
                    }

                    VisualizerPreviewSurface(
                        project = currentProject,
                        timeline = timeline,
                        currentTimeSec = effectiveTimeSec,
                        isPlaying = isPlaying,
                        showSafeAreaOverlay = showSafeArea,
                        contentDescriptionText = stringResource(R.string.editor_preview_cd),
                        safeAreaLabel = stringResource(R.string.safety_safe_area_toggle),
                        onFpsSample = viewModel::reportPreviewFps,
                        adaptiveReducedQuality = adaptiveReducedQuality,
                        showDiagnosticsHud = showDiagnosticsHud,
                        telemetryOverride = renderTelemetry,
                        onTelemetrySample = viewModel::reportRenderTelemetry,
                        pickerActive = pickerState.isOpen && pickerState.categoryTab == 0,
                        pickerSelectedCellIndex = pickerState.selectedCellIndex,
                        pickerFrozen = pickerState.isFrozen,
                        pickerScrollRows = pickerState.scrollRows,
                        onPickerCellSelected = viewModel::selectPickerTemplateCell,
                        onTemplateGesture = viewModel::applyTemplateGestureDelta,
                        onToggleVideoMute = viewModel::toggleBackdropVideoMuted,
                        onToggleVideoBackdrop = viewModel::toggleInputVideoBackdrop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = maxPreviewH)
                    )

                    MiniPlayerBar(
                        isPlaying = isPlaying,
                        playheadMs = playheadMs,
                        durationMs = currentProject.durationMs,
                        onTogglePlay = viewModel::togglePlayPause,
                        onSeekToMs = viewModel::seekToMs,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )

                    if (pickerState.isOpen && pickerState.isFrozen) {
                        Text(
                            text = stringResource(R.string.picker_frozen_notice),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                    } else if (adaptiveReducedQuality) {
                        Text(
                            text = stringResource(R.string.editor_adaptive_quality_notice),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }

                    if (pickerState.isOpen) {
                        TemplatePickerControlPanel(
                            pickerState = pickerState,
                            activeSceneId = currentProject.activeSceneId,
                            onSelectCategory = viewModel::setPickerCategoryTab,
                            onSelectArtLook = viewModel::selectPickerArtLook,
                            onCancel = viewModel::cancelTemplatePicker,
                            onNone = viewModel::applyNoneTemplate,
                            onApply = viewModel::applyTemplatePicker,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else {
                        TransportControlsRow(
                            isPlaying = isPlaying,
                            playheadMs = playheadMs,
                            durationMs = currentProject.durationMs,
                            canUndo = canUndo,
                            canRedo = canRedo,
                            showDiagnosticsHud = showDiagnosticsHud,
                            onSeekStart = { viewModel.seekToMs(0L) },
                            onSeekBack = { viewModel.seekRelativeMs(-1000L) },
                            onTogglePlay = viewModel::togglePlayPause,
                            onSeekForward = { viewModel.seekRelativeMs(1000L) },
                            onSeekEnd = { viewModel.seekToMs(currentProject.durationMs) },
                            onUndo = viewModel::undo,
                            onRedo = viewModel::redo,
                            onToggleHud = viewModel::toggleDiagnosticsHud,
                            onOpenEnvironmentSheet = { showEnvironmentSheet = true },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )

                        FiveToolEditorBar(
                            selectedTab = selectedTab,
                            onOpenTemplatePicker = viewModel::openTemplatePicker,
                            onSelectAudioTool = { selectedTab = 1 },
                            onSelectSpectrumTool = {
                                viewModel.setVisualMode(VisualMode.TWO_D)
                                selectedTab = 0
                            },
                            onOpenEffects = { showEnvironmentSheet = true },
                            onDone = {
                                viewModel.pausePlayback()
                                onBack()
                            }
                        )

                        PrimaryTabRow(selectedTabIndex = selectedTab) {
                            tabLabels.forEachIndexed { index, label ->
                                Tab(
                                    selected = selectedTab == index,
                                    onClick = { selectedTab = index },
                                    text = { Text(label, maxLines = 1) },
                                    modifier = Modifier.testTag("editor_tab_$index")
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp)
                        ) {
                            EditorTabContent(
                                selectedTab = selectedTab,
                                viewModel = viewModel,
                                project = currentProject,
                                timeline = timeline,
                                playheadMs = playheadMs,
                                showSafeArea = showSafeArea,
                                reducedMotionActive = reducedMotionActive,
                                onOpenEnvironmentSheet = { showEnvironmentSheet = true }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEnvironmentSheet) {
        EnvironmentFxBottomSheet(
            project = currentProject,
            backdropImportState = backdropImportState,
            onDismiss = { showEnvironmentSheet = false },
            onSelectScene = viewModel::updateScene,
            onSetBackdropMode = viewModel::setBackdropMode,
            onImportCustomBackdrop = viewModel::importCustomBackdrop,
            onClearCustomBackdrop = viewModel::clearCustomBackdrop,
            onDismissBackdropError = viewModel::clearBackdropImportError,
            onSetBackdropOpacity = viewModel::setBackdropOpacity,
            onSetForegroundBlendMode = viewModel::setForegroundBlendMode,
            onSetDropShadowStrength = viewModel::setDropShadowStrength,
            onSetBloomIntensity = viewModel::setBloomIntensity,
            onSetFogDensity = viewModel::setFogDensity,
            onSetVignetteIntensity = viewModel::setVignetteIntensity,
            onSelectVisualMode = viewModel::setVisualMode,
            onToggleBackdropVideoMuted = viewModel::toggleBackdropVideoMuted,
            onSetBackdropDim = viewModel::setBackdropDim,
            onSetBackdropBlackAndWhite = viewModel::setBackdropBlackAndWhite,
            onSetBackdropNegative = viewModel::setBackdropNegative,
            onSetBackdropBrightness = viewModel::setBackdropBrightness,
            onSetBackdropContrast = viewModel::setBackdropContrast,
            onSetBackdropSaturation = viewModel::setBackdropSaturation,
            onSetBackdropBlurPx = viewModel::setBackdropBlurPx,
            onSetCustomMediaFit = viewModel::setCustomMediaFit,
            onSetUseInputVideoBackdrop = viewModel::setUseInputVideoBackdrop
        )
    }
}

@Composable
private fun EditorTabContent(
    selectedTab: Int,
    viewModel: StudioEditorViewModel,
    project: com.example.core.model.ProjectState,
    timeline: com.example.core.model.FeatureTimelineV2?,
    playheadMs: Long,
    showSafeArea: Boolean,
    reducedMotionActive: Boolean,
    onOpenEnvironmentSheet: () -> Unit
) {
    when (selectedTab) {
        0 -> ScenesTab(
            project = project,
            onSelectScene = viewModel::updateScene,
            onSelectPreset = viewModel::updateFormatPreset,
            onOpenEnvironmentSheet = onOpenEnvironmentSheet,
            onSelectVisualMode = viewModel::setVisualMode,
            onOpenTemplatePicker = viewModel::openTemplatePicker,
            onImportCoverImage = viewModel::importCoverImage,
            onClearCoverImage = viewModel::clearCoverImage,
            onSetTemplateVariant = viewModel::setTemplateVariant,
            onSetTemplateCoverFit = viewModel::setTemplateCoverFit,
            onSetTemplatePlateEnabled = viewModel::setTemplatePlateEnabled,
            onSetTemplateSizeScale = viewModel::setTemplateSizeScale,
            onSetTemplateSensitivity = viewModel::setTemplateSensitivity,
            onSetTemplateIntensity = viewModel::setTemplateIntensity,
            onSetTemplateRotationDeg = viewModel::setTemplateRotationDeg,
            onResetTemplateTransform = viewModel::resetTemplateTransform
        )
        1 -> MappingTab(
            project = project,
            onUpdateMapping = viewModel::updateMapping,
            onAddMapping = viewModel::addDefaultMapping,
            onRemoveMapping = viewModel::removeMapping
        )
        2 -> TimelineTab(
            project = project,
            timeline = timeline,
            playheadMs = playheadMs,
            onSeekToMs = viewModel::seekToMs,
            onUpdateTrim = viewModel::updateTrimRange,
            onAddKeyframe = viewModel::addKeyframeAtPlayhead,
            onUpdateKeyframe = viewModel::updateKeyframe,
            onRemoveKeyframe = viewModel::removeKeyframe,
            onUpdateCanvasSegment = viewModel::updateCanvasSegment
        )
        else -> SafetyTab(
            project = project,
            showSafeArea = showSafeArea,
            reducedMotionActive = reducedMotionActive,
            onSetFlashLimiter = viewModel::setFlashLimiterEnabled,
            onSetLatencyOffset = viewModel::setLatencyOffsetMs,
            onToggleSafeArea = viewModel::toggleSafeAreaOverlay
        )
    }
}

@Composable
private fun TransportControlsRow(
    isPlaying: Boolean,
    playheadMs: Long,
    durationMs: Long,
    canUndo: Boolean,
    canRedo: Boolean,
    showDiagnosticsHud: Boolean,
    onSeekStart: () -> Unit,
    onSeekBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekForward: () -> Unit,
    onSeekEnd: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleHud: () -> Unit,
    onOpenEnvironmentSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.testTag("undo_button")) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.editor_undo))
                }
                IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.testTag("redo_button")) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.editor_redo))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onSeekStart) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = stringResource(R.string.editor_seek_start))
                }
                IconButton(onClick = onSeekBack) {
                    Icon(Icons.Filled.FastRewind, contentDescription = stringResource(R.string.editor_seek_back))
                }
                FilledIconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("play_pause_button")
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (isPlaying) R.string.editor_pause else R.string.editor_play)
                    )
                }
                IconButton(onClick = onSeekForward) {
                    Icon(Icons.Filled.FastForward, contentDescription = stringResource(R.string.editor_seek_forward))
                }
                IconButton(onClick = onSeekEnd) {
                    Icon(Icons.Filled.SkipNext, contentDescription = stringResource(R.string.editor_seek_end))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${StudioEditorViewModel.formatDurationMs(playheadMs)} / ${StudioEditorViewModel.formatDurationMs(durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = showDiagnosticsHud,
                    onClick = onToggleHud,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Speed,
                            contentDescription = stringResource(R.string.hud_toggle_cd),
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.hud_toggle_label),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("toggle_render_hud_button")
                )
                FilledTonalButton(
                    onClick = onOpenEnvironmentSheet,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("open_environment_fx_sheet_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = stringResource(R.string.fx_open_studio),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}

@Composable
fun MiniPlayerBar(
    isPlaying: Boolean,
    playheadMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val safeDuration = max(1000L, durationMs)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(
            onClick = onTogglePlay,
            modifier = Modifier
                .size(48.dp)
                .testTag("mini_player_play_pause")
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.editor_pause else R.string.editor_play)
            )
        }
        Text(
            text = StudioEditorViewModel.formatDurationMs(playheadMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Slider(
            value = playheadMs.toFloat().coerceIn(0f, safeDuration.toFloat()),
            onValueChange = { onSeekToMs(it.toLong()) },
            valueRange = 0f..safeDuration.toFloat(),
            modifier = Modifier
                .weight(1f)
                .testTag("mini_player_scrubber")
        )
        Text(
            text = StudioEditorViewModel.formatDurationMs(durationMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun FiveToolEditorBar(
    selectedTab: Int,
    onOpenTemplatePicker: () -> Unit,
    onSelectAudioTool: () -> Unit,
    onSelectSpectrumTool: () -> Unit,
    onOpenEffects: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolBarActionItem(
                icon = Icons.Filled.GridView,
                label = stringResource(R.string.tool_template),
                selected = false,
                onClick = onOpenTemplatePicker,
                testTag = "tool_template_button"
            )
            ToolBarActionItem(
                icon = Icons.Filled.GraphicEq,
                label = stringResource(R.string.tool_audio),
                selected = selectedTab == 1,
                onClick = onSelectAudioTool,
                testTag = "tool_audio_button"
            )
            ToolBarActionItem(
                icon = Icons.Filled.Equalizer,
                label = stringResource(R.string.tool_spectrum),
                selected = selectedTab == 0,
                onClick = onSelectSpectrumTool,
                testTag = "tool_spectrum_button"
            )
            ToolBarActionItem(
                icon = Icons.Filled.AutoFixHigh,
                label = stringResource(R.string.tool_effects),
                selected = false,
                onClick = onOpenEffects,
                testTag = "tool_effects_button"
            )
            ToolBarActionItem(
                icon = Icons.Filled.Check,
                label = stringResource(R.string.tool_done),
                selected = false,
                onClick = onDone,
                testTag = "tool_done_button"
            )
        }
    }
}

@Composable
private fun ToolBarActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .width(64.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .testTag(testTag)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TemplatePickerControlPanel(
    pickerState: TemplatePickerState,
    activeSceneId: String,
    onSelectCategory: (Int) -> Unit,
    onSelectArtLook: (String) -> Unit,
    onCancel: () -> Unit,
    onNone: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = pickerState.categoryTab == 0,
                    onClick = { onSelectCategory(0) },
                    label = { Text(stringResource(R.string.picker_category_templates)) },
                    modifier = Modifier.testTag("picker_category_templates")
                )
                FilterChip(
                    selected = pickerState.categoryTab == 1,
                    onClick = { onSelectCategory(1) },
                    label = { Text(stringResource(R.string.picker_category_art)) },
                    modifier = Modifier.testTag("picker_category_art")
                )
            }

            if (pickerState.categoryTab == 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SceneCatalog.twoDArtLooks.forEach { artScene ->
                        val selected = activeSceneId == artScene.id
                        Card(
                            onClick = { onSelectArtLook(artScene.id) },
                            border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag("picker_art_card_${artScene.id}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = sceneDisplayTitle(artScene.id),
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom Picker Control Bar: Cancel (X), None (circle-slash), Apply (arrow)
        Surface(
            tonalElevation = 3.dp,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("picker_cancel_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.picker_cancel)
                    )
                }

                TextButton(
                    onClick = onNone,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("picker_none_button")
                ) {
                    Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.picker_none))
                }

                FilledIconButton(
                    onClick = onApply,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("picker_apply_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = stringResource(R.string.picker_apply)
                    )
                }
            }
        }
    }
}

@Composable
private fun LegacyMigrationBanner(onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("legacy_moire_migrated_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.legacy_moire_migrated_notice),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("dismiss_migrated_notice_button")
            ) {
                Text(stringResource(R.string.dismiss))
            }
        }
    }
}
