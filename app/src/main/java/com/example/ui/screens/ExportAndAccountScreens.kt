package com.example.ui.screens

import android.content.Intent
import android.os.Build
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.model.FormatPreset
import com.example.data.local.LanguagePreference
import com.example.data.local.UserPreferences
import com.example.platform.export.Mp4ExportPipeline
import com.example.ui.theme.ThemePreference
import com.example.ui.viewmodel.ExportUiState
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExportScreen(
    viewModel: StudioEditorViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val project by viewModel.project.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val exportSettings by viewModel.exportSettings.collectAsStateWithLifecycle()
    val hardwareSupport by viewModel.hardwareFpsSupport.collectAsStateWithLifecycle()

    val isRunning = exportState is ExportUiState.Running
    DisposableEffect(isRunning) {
        val window = context.findActivityOrNull()?.window
        if (isRunning) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler {
        onBack()
    }

    val currentProject = project ?: return
    val preset = currentProject.formatPreset
    LaunchedEffect(currentProject.id, preset) {
        viewModel.refreshExportHardwareCapabilities()
    }

    val durationMs = if (preset == FormatPreset.CANVAS) {
        currentProject.canvasSegment.durationMs
    } else {
        max(1000L, currentProject.trimEndMs - currentProject.trimStartMs)
    }
    val includeAudio = if (preset == FormatPreset.CANVAS) {
        currentProject.canvasSegment.includeAudio
    } else {
        true
    } && currentProject.audioUri.isNotBlank()

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("export_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = { Text(stringResource(R.string.export_title)) }
            )
        },
        bottomBar = {
            ExportBottomSummaryBar(
                preset = preset,
                exportSettings = exportSettings,
                durationMs = durationMs,
                includeAudio = includeAudio,
                showExportButton = exportState is ExportUiState.Idle || exportState is ExportUiState.Succeeded,
                onStartExport = { viewModel.startExport(resumeFromCheckpoint = false) }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier.widthIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ExportSettingsStudioPanel(
                    activePreset = preset,
                    exportSettings = exportSettings,
                    hardwareSupport = hardwareSupport,
                    isRunning = isRunning,
                    onSelectPreset = viewModel::updateFormatPreset,
                    onSelectResolutionTier = viewModel::setExportResolutionTier,
                    onSelectFps = viewModel::setExportFps,
                    onSelectVideoBitrateMbps = viewModel::setExportVideoBitrateMbps,
                    onSelectAudioBitrateKbps = viewModel::setExportAudioBitrateKbps,
                    onToggleSuperResolution = viewModel::setExportSuperResolution,
                    onToggleOpticalFlow = viewModel::setExportOpticalFlow
                )

                when (val state = exportState) {
                    ExportUiState.Idle -> Unit

                    is ExportUiState.CheckpointAvailable -> {
                        Text(
                            text = stringResource(R.string.error_export_interrupted, state.percent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        Button(
                            onClick = { viewModel.startExport(resumeFromCheckpoint = true) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("resume_export_button")
                        ) {
                            Text(stringResource(R.string.export_resume, state.percent))
                        }
                        OutlinedButton(
                            onClick = { viewModel.startExport(resumeFromCheckpoint = false) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(stringResource(R.string.export_start))
                        }
                    }

                    is ExportUiState.Running -> {
                        val stageText = if (state.stageLabel == "WARMUP") {
                            stringResource(R.string.export_stage_warmup)
                        } else {
                            stringResource(R.string.export_stage_encoding)
                        }
                        val pct = ((state.frameIndex.toFloat() / max(1, state.totalFrames).toFloat()) * 100f)
                            .toInt()
                            .coerceIn(0, 100)

                        Text(stageText, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = stringResource(
                                R.string.export_progress_frame,
                                state.frameIndex,
                                state.totalFrames,
                                pct
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        LinearProgressIndicator(
                            progress = { (pct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = viewModel::cancelExport,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("cancel_export_button")
                        ) {
                            Text(stringResource(R.string.export_cancel))
                        }
                    }

                    is ExportUiState.Failed -> {
                        val errMsg = when (state.code) {
                            "STORAGE_LOW" -> stringResource(R.string.export_error_storage)
                            "EXPORT_EGL_FAILED" -> stringResource(R.string.export_error_egl)
                            "EXPORT_CODEC_FAILED" -> stringResource(R.string.export_error_codec)
                            "EXPORT_AUDIO_FAILED" -> stringResource(R.string.export_error_audio)
                            "EXPORT_MUXER_FAILED" -> stringResource(R.string.export_error_muxer)
                            "EXPORT_IO_FAILED" -> stringResource(R.string.export_error_io)
                            else -> stringResource(R.string.export_error_generic)
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_error_card")
                        ) {
                            Text(
                                text = "$errMsg (${state.code})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                        Button(
                            onClick = { viewModel.startExport(resumeFromCheckpoint = false) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("retry_export_button")
                        ) {
                            Text(stringResource(R.string.export_start))
                        }
                    }

                    is ExportUiState.Succeeded -> {
                        val result = state.result
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null)
                                    Text(
                                        text = stringResource(R.string.export_success_title),
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                }
                                Text(
                                    text = "${result.width}×${result.height} • ${result.fps} FPS • ${"%.1f".format(result.sizeBytes / (1024f * 1024f))} MB",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.export_flashes_badge, result.measuredMaxFlashesPerSec),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }

                        val savedMsg = stringResource(R.string.export_saved_toast)
                        val saveErrorMsg = stringResource(R.string.export_error_io)
                        val coroutineScope = rememberCoroutineScope()
                        var isSavingToMovies by remember(result.outputFile.absolutePath) { mutableStateOf(false) }
                        val createDocumentLauncher = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.CreateDocument("video/mp4")
                        ) { targetUri ->
                            if (targetUri == null) {
                                isSavingToMovies = false
                                return@rememberLauncherForActivityResult
                            }
                            isSavingToMovies = true
                            coroutineScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    Mp4ExportPipeline.saveToUri(context, result.outputFile, targetUri)
                                }
                                isSavingToMovies = false
                                res.onSuccess {
                                    Toast.makeText(context, savedMsg, Toast.LENGTH_SHORT).show()
                                }.onFailure {
                                    Toast.makeText(context, saveErrorMsg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        Button(
                            onClick = {
                                if (isSavingToMovies) return@Button
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                    isSavingToMovies = true
                                    createDocumentLauncher.launch(
                                        Mp4ExportPipeline.buildSuggestedFileName(currentProject.title)
                                    )
                                    return@Button
                                }
                                isSavingToMovies = true
                                coroutineScope.launch {
                                    val saveRes = withContext(Dispatchers.IO) {
                                        Mp4ExportPipeline.saveToDeviceMovies(
                                            context = context,
                                            sourceFile = result.outputFile,
                                            title = currentProject.title
                                        )
                                    }
                                    isSavingToMovies = false
                                    saveRes.onSuccess {
                                        Toast.makeText(context, savedMsg, Toast.LENGTH_SHORT).show()
                                    }.onFailure {
                                        Toast.makeText(context, saveErrorMsg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            enabled = !isSavingToMovies,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("save_to_movies_button")
                        ) {
                            if (isSavingToMovies) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Filled.FileDownload, contentDescription = null)
                            }
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.export_save_gallery))
                        }

                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    val shareUri = Mp4ExportPipeline.getShareUri(context, result.outputFile)
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, shareUri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, currentProject.title))
                                }.onFailure {
                                    Toast.makeText(context, saveErrorMsg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("share_mp4_button")
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.export_share))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: UserPreferences,
    onSelectTheme: (ThemePreference) -> Unit,
    onSelectLanguage: (LanguagePreference) -> Unit,
    onLatencyOffsetChange: (Int) -> Unit = {},
    onFlashLimiterDefaultChange: (Boolean) -> Unit = {},
    onSafeAreaDefaultChange: (Boolean) -> Unit = {},
    onDefaultExportPresetChange: (FormatPreset) -> Unit = {},
    localCacheBytes: Long = 0L,
    onClearLocalCache: (onFreed: (Long) -> Unit) -> Unit = { _ -> },
    onReplayOnboarding: () -> Unit = {},
    showBackButton: Boolean = false,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showLicensesDialog by remember { mutableStateOf(false) }
    var cacheClearedBanner by remember { mutableStateOf<String?>(null) }
    var latencySliderValue by remember(preferences.latencyOffsetMs) {
        mutableFloatStateOf(preferences.latencyOffsetMs.toFloat())
    }

    BackHandler(enabled = showBackButton) {
        onBack()
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("settings_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back)
                            )
                        }
                    }
                },
                title = { Text(stringResource(R.string.settings_title)) }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier.widthIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Option 1: Theme, Language & Bluetooth Audio Offset
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_section_audio_appearance),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Text(stringResource(R.string.account_theme_label), style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = preferences.theme == ThemePreference.DARK,
                                onClick = { onSelectTheme(ThemePreference.DARK) },
                                label = { Text(stringResource(R.string.theme_dark)) },
                                modifier = Modifier.testTag("theme_dark_chip")
                            )
                            FilterChip(
                                selected = preferences.theme == ThemePreference.LIGHT,
                                onClick = { onSelectTheme(ThemePreference.LIGHT) },
                                label = { Text(stringResource(R.string.theme_light)) },
                                modifier = Modifier.testTag("theme_light_chip")
                            )
                            FilterChip(
                                selected = preferences.theme == ThemePreference.SYSTEM,
                                onClick = { onSelectTheme(ThemePreference.SYSTEM) },
                                label = { Text(stringResource(R.string.theme_system)) },
                                modifier = Modifier.testTag("theme_system_chip")
                            )
                        }

                        HorizontalDivider()

                        Text(stringResource(R.string.account_language_label), style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = preferences.language == LanguagePreference.SYSTEM,
                                onClick = { onSelectLanguage(LanguagePreference.SYSTEM) },
                                label = { Text(stringResource(R.string.lang_system)) },
                                modifier = Modifier.testTag("lang_system_chip")
                            )
                            FilterChip(
                                selected = preferences.language == LanguagePreference.ENGLISH,
                                onClick = { onSelectLanguage(LanguagePreference.ENGLISH) },
                                label = { Text(stringResource(R.string.lang_english)) },
                                modifier = Modifier.testTag("lang_en_chip")
                            )
                            FilterChip(
                                selected = preferences.language == LanguagePreference.INDONESIAN,
                                onClick = { onSelectLanguage(LanguagePreference.INDONESIAN) },
                                label = { Text(stringResource(R.string.lang_indonesian)) },
                                modifier = Modifier.testTag("lang_in_chip")
                            )
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.BluetoothAudio,
                                    contentDescription = stringResource(
                                        R.string.settings_bluetooth_offset_label,
                                        latencySliderValue.roundToInt()
                                    ),
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Text(
                                    text = stringResource(
                                        R.string.settings_bluetooth_offset_label,
                                        latencySliderValue.roundToInt()
                                    ),
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            if (latencySliderValue.roundToInt() != 0) {
                                TextButton(
                                    onClick = {
                                        latencySliderValue = 0f
                                        onLatencyOffsetChange(0)
                                    },
                                    modifier = Modifier.testTag("settings_reset_latency_button")
                                ) {
                                    Text(stringResource(R.string.settings_reset_offset))
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.settings_bluetooth_offset_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = latencySliderValue,
                            onValueChange = { latencySliderValue = it },
                            onValueChangeFinished = {
                                onLatencyOffsetChange(latencySliderValue.roundToInt().coerceIn(-200, 200))
                            },
                            valueRange = -200f..200f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_bluetooth_offset_slider")
                        )
                    }
                }

                // Option 2: Flash Limiter & Safe Area Overlay defaults
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_section_safety),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Shield,
                                    contentDescription = stringResource(R.string.settings_flash_limiter_default),
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.settings_flash_limiter_default),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_flash_limiter_default_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = preferences.defaultFlashLimiterEnabled,
                                onCheckedChange = onFlashLimiterDefaultChange,
                                modifier = Modifier.testTag("settings_flash_limiter_switch")
                            )
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CropFree,
                                    contentDescription = stringResource(R.string.settings_safe_area_default),
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.settings_safe_area_default),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_safe_area_default_desc),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = preferences.defaultSafeAreaOverlay,
                                onCheckedChange = onSafeAreaDefaultChange,
                                modifier = Modifier.testTag("settings_safe_area_switch")
                            )
                        }
                    }
                }

                // Option 3: Default Export Preset & Local Cache Clear
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_section_export_cache),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Text(
                            text = stringResource(R.string.settings_default_preset_label),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.settings_default_preset_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FormatPreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = preferences.defaultExportPreset == preset,
                                    onClick = { onDefaultExportPresetChange(preset) },
                                    label = { Text(preset.name) },
                                    modifier = Modifier.testTag("settings_preset_${preset.name.lowercase()}")
                                )
                            }
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteSweep,
                                    contentDescription = stringResource(R.string.settings_cache_label),
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.settings_cache_label),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.settings_cache_size,
                                            formatCacheMb(localCacheBytes)
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    onClearLocalCache { freedBytes ->
                                        val msg = context.getString(
                                            R.string.settings_cache_cleared,
                                            formatCacheMb(freedBytes)
                                        )
                                        cacheClearedBanner = msg
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("settings_clear_cache_button")
                            ) {
                                Text(stringResource(R.string.settings_clear_cache_button))
                            }
                        }

                        if (cacheClearedBanner != null) {
                            Text(
                                text = cacheClearedBanner!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }

                // Option 4: Onboarding Guide Replay & Open-Source Licenses
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_section_guide_licenses),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        OutlinedButton(
                            onClick = onReplayOnboarding,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("settings_replay_onboarding_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.settings_replay_onboarding))
                        }
                        Text(
                            text = stringResource(R.string.settings_replay_onboarding_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider()

                        OutlinedButton(
                            onClick = { showLicensesDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("settings_view_licenses_button")
                        ) {
                            Icon(Icons.Filled.Gavel, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.settings_view_licenses))
                        }
                        Text(
                            text = stringResource(R.string.settings_view_licenses_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text(stringResource(R.string.settings_licenses_dialog_title)) },
            text = { Text(stringResource(R.string.settings_licenses_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = { showLicensesDialog = false },
                    modifier = Modifier.testTag("settings_licenses_close_button")
                ) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

private fun formatCacheMb(bytes: Long): String {
    val mb = bytes / (1024f * 1024f)
    return "%.2f MB".format(mb)
}
