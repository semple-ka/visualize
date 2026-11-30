package com.example.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.platform.audio.ImportStage
import com.example.platform.audio.PreviewAudioPlayer
import com.example.ui.viewmodel.ImportUiState
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlinx.coroutines.delay
import kotlin.math.max

@Composable
fun AudioImportScreen(
    importState: ImportUiState,
    onStartImport: (Uri, String, Boolean) -> Unit,
    onCancelImport: () -> Unit,
    onOpenCreatedProject: (String) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    initialSelectedUri: Uri? = null,
    onStartImportWithVideoBackdrop: ((Uri, String, Boolean, Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    var selectedUri by remember { mutableStateOf(initialSelectedUri) }
    var selectedFileName by remember { mutableStateOf(initialSelectedUri?.let { resolveAudioDisplayName(context, it) }) }
    var projectTitle by remember {
        mutableStateOf(
            selectedFileName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: ""
        )
    }

    val previewPlayer = remember(context) { PreviewAudioPlayer(context.applicationContext) }
    var previewPrepared by remember { mutableStateOf(false) }
    var previewPlaying by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf(false) }
    var previewPositionMs by remember { mutableLongStateOf(0L) }
    var previewDurationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var selectedHasVideo by remember { mutableStateOf(false) }
    var selectedVideoMissingAudio by remember { mutableStateOf(false) }
    var useVideoAsBackdrop by remember { mutableStateOf(true) }

    LaunchedEffect(selectedUri) {
        val uri = selectedUri
        previewPrepared = false
        previewPlaying = false
        previewError = false
        previewPositionMs = 0L
        previewDurationMs = 0L
        selectedHasVideo = false
        selectedVideoMissingAudio = false
        useVideoAsBackdrop = true
        if (uri == null) {
            previewPlayer.release()
            return@LaunchedEffect
        }
        val probe = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.example.platform.audio.AudioDecoderAnalyzer.probeMediaTracks(context, uri)
        }
        val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
        val pathHint = (selectedFileName ?: uri.toString()).lowercase()
        val looksLikeVideoByHint = mimeType.startsWith("video/") ||
            pathHint.endsWith(".mp4") || pathHint.endsWith(".mov") ||
            pathHint.endsWith(".mkv") || pathHint.endsWith(".webm")
        val isVideo = probe.hasVideo || looksLikeVideoByHint
        selectedHasVideo = isVideo
        val missingAudio = probe.hasVideo && !probe.hasAudio
        selectedVideoMissingAudio = missingAudio

        val containerDurMs = max(
            probe.durationMs,
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.example.platform.audio.AudioDecoderAnalyzer.readContainerDurationMs(context, uri)
            }
        )
        if (containerDurMs > 0L) {
            previewDurationMs = containerDurMs
        }
        if (missingAudio) {
            previewError = true
            previewPlayer.release()
            return@LaunchedEffect
        }
        previewPlayer.load(
            uriString = uri.toString(),
            expectedDurationMs = containerDurMs,
            onPrepared = {
                previewPrepared = true
                previewError = false
                previewDurationMs = max(previewPlayer.durationMs(), containerDurMs)
            },
            onError = {
                previewPrepared = false
                previewPlaying = false
                previewError = true
            },
            onCompleted = {
                previewPlaying = false
                previewPlayer.seekToMs(0L)
                previewPositionMs = 0L
            }
        )
    }

    LaunchedEffect(previewPlaying, previewPrepared, isScrubbing) {
        while (previewPlaying && previewPrepared) {
            if (!isScrubbing) {
                previewPositionMs = previewPlayer.currentPositionMs()
                val total = previewPlayer.durationMs()
                if (total > 0L) previewDurationMs = total
                if (!previewPlayer.isPlaying() && previewPositionMs > 0L && previewDurationMs > 0L &&
                    previewPositionMs >= previewDurationMs - 150L
                ) {
                    previewPlaying = false
                }
            }
            delay(100L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            previewPlayer.release()
        }
    }

    val reducedMotionActive = remember {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val resolvedName = resolveAudioDisplayName(context, uri)
                selectedUri = uri
                selectedFileName = resolvedName
                if (projectTitle.isBlank()) {
                    projectTitle = resolvedName.substringBeforeLast('.').ifBlank { "My Track" }
                }
            }
        }
    )

    Scaffold(modifier = modifier) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = stringResource(R.string.import_title),
                    style = MaterialTheme.typography.headlineMedium
                )

                Text(
                    text = stringResource(R.string.import_limits_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                audioPickerLauncher.launch(arrayOf("audio/*", "video/*"))
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .testTag("pick_audio_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AudioFile,
                                contentDescription = stringResource(R.string.import_pick_audio)
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(
                                text = selectedFileName ?: stringResource(R.string.import_pick_audio),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        AnimatedVisibility(visible = selectedUri != null && !selectedVideoMissingAudio) {
                            AudioPreviewCard(
                                trackLabel = projectTitle.ifBlank {
                                    selectedFileName ?: stringResource(R.string.import_preview_title)
                                },
                                isPrepared = previewPrepared,
                                isPlaying = previewPlaying,
                                hasError = previewError,
                                positionMs = previewPositionMs,
                                durationMs = previewDurationMs,
                                onTogglePlayPause = {
                                    if (!previewPrepared) return@AudioPreviewCard
                                    if (previewPlaying) {
                                        previewPlayer.pause()
                                        previewPlaying = false
                                    } else {
                                        previewPlayer.play()
                                        previewPlaying = true
                                    }
                                },
                                onSeekChange = { targetMs ->
                                    isScrubbing = true
                                    previewPositionMs = targetMs
                                },
                                onSeekFinished = {
                                    previewPlayer.seekToMs(previewPositionMs)
                                    isScrubbing = false
                                }
                            )
                        }

                        AnimatedVisibility(visible = selectedVideoMissingAudio) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("import_video_no_audio_error")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = stringResource(R.string.error_video_no_audio),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = selectedHasVideo && !selectedVideoMissingAudio) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("import_video_backdrop_card")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Videocam,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.import_video_backdrop_title),
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = stringResource(R.string.import_video_backdrop_desc),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = useVideoAsBackdrop,
                                        onCheckedChange = { useVideoAsBackdrop = it },
                                        modifier = Modifier.testTag("import_video_backdrop_switch")
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = projectTitle,
                            onValueChange = { projectTitle = it },
                            label = { Text(stringResource(R.string.import_project_title_label)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_title_input")
                        )

                        when (importState) {
                            ImportUiState.Idle -> {
                                Button(
                                    onClick = {
                                        val uri = selectedUri ?: return@Button
                                        if (onStartImportWithVideoBackdrop != null) {
                                            onStartImportWithVideoBackdrop(
                                                uri,
                                                projectTitle,
                                                reducedMotionActive,
                                                useVideoAsBackdrop
                                            )
                                        } else {
                                            onStartImport(uri, projectTitle, reducedMotionActive)
                                        }
                                    },
                                    enabled = selectedUri != null && !selectedVideoMissingAudio,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .testTag("start_analyze_button")
                                ) {
                                    Text(stringResource(R.string.import_title))
                                }
                            }

                            is ImportUiState.Processing -> {
                                val stageLabel = when (importState.stage) {
                                    ImportStage.READING -> stringResource(R.string.import_stage_reading)
                                    ImportStage.DECODING -> stringResource(R.string.import_stage_decoding)
                                    ImportStage.ANALYZING -> stringResource(R.string.import_stage_analyzing)
                                    ImportStage.SAVING -> stringResource(R.string.import_stage_saving)
                                }
                                Text(stageLabel, style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(
                                    progress = { importState.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedButton(
                                    onClick = onCancelImport,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("cancel_import_button")
                                ) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }

                            is ImportUiState.Error -> {
                                val errMsg = when (importState.code) {
                                    "AUDIO_TOO_LARGE" -> stringResource(R.string.error_audio_too_large)
                                    else -> stringResource(R.string.error_audio_decode_failed)
                                }
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(errMsg, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = importState.code,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = onReset,
                                    modifier = Modifier.fillMaxWidth().height(48.dp)
                                ) {
                                    Text(stringResource(R.string.import_pick_audio))
                                }
                            }

                            is ImportUiState.Ready -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                    Text(
                                        text = stringResource(R.string.import_bpm_estimate, importState.bpmEstimate),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }

                                if (importState.peakClipCount > 0) {
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Warning,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.tertiary
                                            )
                                            Text(
                                                text = stringResource(R.string.import_clipping_warning, importState.peakClipCount),
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                }

                                Button(
                                    onClick = {
                                        previewPlayer.release()
                                        previewPlaying = false
                                        onOpenCreatedProject(importState.projectId)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .testTag("open_analyzed_project_button")
                                ) {
                                    Text(stringResource(R.string.action_open))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioPreviewCard(
    trackLabel: String,
    isPrepared: Boolean,
    isPlaying: Boolean,
    hasError: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlayPause: () -> Unit,
    onSeekChange: (Long) -> Unit,
    onSeekFinished: () -> Unit
) {
    val seekLabel = stringResource(R.string.import_preview_seek)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("import_audio_preview_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    enabled = isPrepared && !hasError,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("import_preview_play_pause_button")
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.import_preview_pause else R.string.import_preview_play
                        )
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.import_preview_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    Text(
                        text = trackLabel,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val statusText = when {
                        hasError -> stringResource(R.string.import_preview_error)
                        !isPrepared -> stringResource(R.string.import_preview_loading)
                        else -> "${StudioEditorViewModel.formatDurationMs(positionMs)} / ${StudioEditorViewModel.formatDurationMs(durationMs)}"
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("import_preview_time_text")
                    )
                }
            }

            if (!hasError) {
                val sliderMax = max(1L, durationMs).toFloat()
                Slider(
                    value = positionMs.coerceIn(0L, max(1L, durationMs)).toFloat(),
                    onValueChange = { raw -> onSeekChange(raw.toLong()) },
                    onValueChangeFinished = onSeekFinished,
                    valueRange = 0f..sliderMax,
                    enabled = isPrepared && durationMs > 0L,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = seekLabel }
                        .testTag("import_preview_slider")
                )
            }
        }
    }
}

private fun resolveAudioDisplayName(context: Context, uri: Uri): String {
    if (uri.scheme == "content") {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "My Track"
}
