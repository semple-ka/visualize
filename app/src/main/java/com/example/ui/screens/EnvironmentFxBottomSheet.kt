package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Gradient
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Water
import androidx.compose.material3.Switch
import com.example.core.model.CoverFitMode
import com.example.core.model.BackdropMode
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import com.example.core.model.VisualMode
import com.example.ui.viewmodel.BackdropImportState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnvironmentFxBottomSheet(
    project: ProjectState,
    backdropImportState: BackdropImportState,
    onDismiss: () -> Unit,
    onSelectScene: (String) -> Unit,
    onSetBackdropMode: (BackdropMode) -> Unit,
    onImportCustomBackdrop: (String) -> Unit,
    onClearCustomBackdrop: () -> Unit,
    onDismissBackdropError: () -> Unit,
    onSetBackdropOpacity: (Float) -> Unit,
    onSetForegroundBlendMode: (ForegroundBlendMode) -> Unit,
    onSetDropShadowStrength: (Float) -> Unit,
    onSetBloomIntensity: (Float) -> Unit,
    onSetFogDensity: (Float) -> Unit,
    onSetVignetteIntensity: (Float) -> Unit,
    onSelectVisualMode: (VisualMode) -> Unit = { mode ->
        val target = if (mode == VisualMode.TWO_D) SceneCatalog.DEFAULT_2D_LOOK_ID else SceneCatalog.DEFAULT_SCENE_ID
        onSelectScene(target)
    },
    onToggleBackdropVideoMuted: () -> Unit = {},
    onSetBackdropDim: (Float) -> Unit = {},
    onSetBackdropBlackAndWhite: (Boolean) -> Unit = {},
    onSetBackdropNegative: (Boolean) -> Unit = {},
    onSetBackdropBrightness: (Float) -> Unit = {},
    onSetBackdropContrast: (Float) -> Unit = {},
    onSetBackdropSaturation: (Float) -> Unit = {},
    onSetBackdropBlurPx: (Float) -> Unit = {},
    onSetCustomMediaFit: (CoverFitMode) -> Unit = {},
    onSetUseInputVideoBackdrop: ((Boolean) -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("environment_fx_bottom_sheet")
    ) {
        EnvironmentFxStudioContent(
            project = project,
            backdropImportState = backdropImportState,
            onClose = onDismiss,
            onSelectScene = onSelectScene,
            onSetBackdropMode = onSetBackdropMode,
            onImportCustomBackdrop = onImportCustomBackdrop,
            onClearCustomBackdrop = onClearCustomBackdrop,
            onDismissBackdropError = onDismissBackdropError,
            onSetBackdropOpacity = onSetBackdropOpacity,
            onSetForegroundBlendMode = onSetForegroundBlendMode,
            onSetDropShadowStrength = onSetDropShadowStrength,
            onSetBloomIntensity = onSetBloomIntensity,
            onSetFogDensity = onSetFogDensity,
            onSetVignetteIntensity = onSetVignetteIntensity,
            onSelectVisualMode = onSelectVisualMode,
            onToggleBackdropVideoMuted = onToggleBackdropVideoMuted,
            onSetBackdropDim = onSetBackdropDim,
            onSetBackdropBlackAndWhite = onSetBackdropBlackAndWhite,
            onSetBackdropNegative = onSetBackdropNegative,
            onSetBackdropBrightness = onSetBackdropBrightness,
            onSetBackdropContrast = onSetBackdropContrast,
            onSetBackdropSaturation = onSetBackdropSaturation,
            onSetBackdropBlurPx = onSetBackdropBlurPx,
            onSetCustomMediaFit = onSetCustomMediaFit,
            onSetUseInputVideoBackdrop = onSetUseInputVideoBackdrop
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EnvironmentFxStudioContent(
    project: ProjectState,
    backdropImportState: BackdropImportState,
    onClose: (() -> Unit)? = null,
    onSelectScene: (String) -> Unit,
    onSetBackdropMode: (BackdropMode) -> Unit,
    onImportCustomBackdrop: (String) -> Unit,
    onClearCustomBackdrop: () -> Unit,
    onDismissBackdropError: () -> Unit,
    onSetBackdropOpacity: (Float) -> Unit,
    onSetForegroundBlendMode: (ForegroundBlendMode) -> Unit,
    onSetDropShadowStrength: (Float) -> Unit,
    onSetBloomIntensity: (Float) -> Unit,
    onSetFogDensity: (Float) -> Unit,
    onSetVignetteIntensity: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onSelectVisualMode: (VisualMode) -> Unit = { mode ->
        val target = if (mode == VisualMode.TWO_D) SceneCatalog.DEFAULT_2D_LOOK_ID else SceneCatalog.DEFAULT_SCENE_ID
        onSelectScene(target)
    },
    onToggleBackdropVideoMuted: () -> Unit = {},
    onSetBackdropDim: (Float) -> Unit = {},
    onSetBackdropBlackAndWhite: (Boolean) -> Unit = {},
    onSetBackdropNegative: (Boolean) -> Unit = {},
    onSetBackdropBrightness: (Float) -> Unit = {},
    onSetBackdropContrast: (Float) -> Unit = {},
    onSetBackdropSaturation: (Float) -> Unit = {},
    onSetBackdropBlurPx: (Float) -> Unit = {},
    onSetCustomMediaFit: (CoverFitMode) -> Unit = {},
    onSetUseInputVideoBackdrop: ((Boolean) -> Unit)? = null
) {
    val snapshot = project.renderSnapshot
    val fx = snapshot.backdropEffects
    val activeMode = SceneCatalog.find(project.activeSceneId).mode

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onDismissBackdropError()
            onImportCustomBackdrop(uri.toString())
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = stringResource(R.string.fx_studio_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = stringResource(R.string.fx_studio_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onClose != null) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("close_environment_fx_sheet_button")
                ) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
                }
            }
        }

        // Mode Selector (3D Scenes vs Isolated 2D Looks)
        Text(
            text = stringResource(R.string.fx_mode_label),
            style = MaterialTheme.typography.titleMedium
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = activeMode == VisualMode.THREE_D,
                onClick = { onSelectVisualMode(VisualMode.THREE_D) },
                label = { Text(stringResource(R.string.fx_mode_3d)) },
                modifier = Modifier.testTag("fx_sheet_mode_3d")
            )
            FilterChip(
                selected = activeMode == VisualMode.TWO_D,
                onClick = { onSelectVisualMode(VisualMode.TWO_D) },
                label = { Text(stringResource(R.string.fx_mode_2d)) },
                modifier = Modifier.testTag("fx_sheet_mode_2d")
            )
        }

        val displayedFeatured = if (activeMode == VisualMode.TWO_D) {
            SceneCatalog.twoDLooks
        } else {
            SceneCatalog.flagshipScenes
        }

        // 1. Featured Scenes (3D: Gunungan Horizon, Wave Sphere, Neon Stage; 2D: Moiré, Tali Benang)
        Text(
            text = if (activeMode == VisualMode.TWO_D) {
                stringResource(R.string.fx_2d_isolated_title)
            } else {
                stringResource(R.string.fx_featured_scenes)
            },
            style = MaterialTheme.typography.titleMedium
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            displayedFeatured.forEach { scene ->
                val isSelected = project.activeSceneId == scene.id
                Card(
                    onClick = { onSelectScene(scene.id) },
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                        }
                    ),
                    modifier = Modifier
                        .width(156.dp)
                        .then(
                            if (isSelected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                            else Modifier
                        )
                        .testTag("fx_scene_${scene.id}")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color(scene.accentHex))
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(
                            text = sceneDisplayTitle(scene.id),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (activeMode == VisualMode.THREE_D) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SceneCatalog.scenesForMode(VisualMode.THREE_D).filterNot { it.isFeatured }.forEach { scene ->
                    FilterChip(
                        selected = project.activeSceneId == scene.id,
                        onClick = { onSelectScene(scene.id) },
                        label = { Text(sceneDisplayTitle(scene.id)) },
                        modifier = Modifier.testTag("fx_scene_chip_${scene.id}")
                    )
                }
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.fx_2d_isolated_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        HorizontalDivider()

        // 2. Shared Multi-Media Background (2D & 3D: Ocean, Gradient, Solid, Gunungan, Image, GIF, Video)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Filled.Terrain, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
            Text(
                text = stringResource(R.string.fx_environment_title),
                style = MaterialTheme.typography.titleMedium
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = snapshot.backdropMode == BackdropMode.DEFAULT_OCEAN,
                onClick = { onSetBackdropMode(BackdropMode.DEFAULT_OCEAN) },
                leadingIcon = { Icon(Icons.Filled.Water, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = { Text(stringResource(R.string.fx_backdrop_ocean)) },
                modifier = Modifier.testTag("backdrop_mode_ocean")
            )
            FilterChip(
                selected = snapshot.backdropMode == BackdropMode.DEFAULT_GRADIENT,
                onClick = { onSetBackdropMode(BackdropMode.DEFAULT_GRADIENT) },
                leadingIcon = { Icon(Icons.Filled.Gradient, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = { Text(stringResource(R.string.fx_backdrop_gradient)) },
                modifier = Modifier.testTag("backdrop_mode_gradient")
            )
            FilterChip(
                selected = snapshot.backdropMode == BackdropMode.DEFAULT_SOLID,
                onClick = { onSetBackdropMode(BackdropMode.DEFAULT_SOLID) },
                label = { Text(stringResource(R.string.fx_backdrop_solid)) },
                modifier = Modifier.testTag("backdrop_mode_solid")
            )
            FilterChip(
                selected = snapshot.backdropMode == BackdropMode.PROCEDURAL_GUNUNGAN,
                onClick = { onSetBackdropMode(BackdropMode.PROCEDURAL_GUNUNGAN) },
                leadingIcon = { Icon(Icons.Filled.Terrain, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = { Text(stringResource(R.string.fx_backdrop_procedural)) },
                modifier = Modifier.testTag("backdrop_mode_procedural")
            )
            FilterChip(
                selected = snapshot.backdropMode.isCustomMedia,
                onClick = {
                    val targetCustom = if (snapshot.backdropMode.isCustomMedia) snapshot.backdropMode else BackdropMode.CUSTOM_IMAGE
                    onSetBackdropMode(targetCustom)
                },
                leadingIcon = { Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = { Text(stringResource(R.string.fx_backdrop_custom)) },
                modifier = Modifier.testTag("backdrop_mode_custom")
            )
        }

        if (snapshot.hasInputVideoBackdrop) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fx_use_input_video_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                            text = stringResource(R.string.fx_use_input_video_bg_title),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.fx_use_input_video_bg_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = snapshot.isUsingInputVideoBackdrop,
                        onCheckedChange = { enabled ->
                            if (onSetUseInputVideoBackdrop != null) {
                                onSetUseInputVideoBackdrop(enabled)
                            } else if (enabled) {
                                onSetBackdropMode(BackdropMode.CUSTOM_VIDEO)
                            } else {
                                onSetBackdropMode(SceneCatalog.defaultBackdropModeFor(project.activeSceneId))
                            }
                        },
                        modifier = Modifier.testTag("fx_use_input_video_switch")
                    )
                }
            }
        }

        OutlinedButton(
            onClick = {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            enabled = backdropImportState !is BackdropImportState.Loading,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("upload_backdrop_gallery_button")
        ) {
            Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.fx_upload_media), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (backdropImportState is BackdropImportState.Loading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.fx_backdrop_loading),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        } else if (backdropImportState is BackdropImportState.Error) {
            Text(
                text = backdropImportState.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("backdrop_import_error")
            )
        }

        if (snapshot.customBackdropLocalPath.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.fx_custom_active),
                                style = MaterialTheme.typography.labelLarge
                            )
                            if (snapshot.customBackdropUri.isNotBlank()) {
                                Text(
                                    text = snapshot.customBackdropUri,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        TextButton(
                            onClick = onClearCustomBackdrop,
                            modifier = Modifier.testTag("clear_backdrop_button")
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.fx_clear_backdrop))
                        }
                    }

                    if (snapshot.backdropMode == BackdropMode.CUSTOM_VIDEO) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    if (fx.backdropVideoMuted) R.string.fx_video_audio_muted else R.string.fx_video_audio_active
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = onToggleBackdropVideoMuted,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("fx_video_mute_toggle")
                            ) {
                                Icon(
                                    imageVector = if (fx.backdropVideoMuted) {
                                        Icons.AutoMirrored.Filled.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(
                                        if (fx.backdropVideoMuted) R.string.fx_video_unmute_toggle else R.string.fx_video_mute_toggle
                                    )
                                )
                            }
                        }
                    }

                    if (snapshot.backdropMode.isCustomMedia) {
                        Text(
                            text = stringResource(R.string.fx_media_fit_label),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = fx.customMediaFit == CoverFitMode.CROP,
                                onClick = { onSetCustomMediaFit(CoverFitMode.CROP) },
                                label = { Text(stringResource(R.string.fx_media_fit_crop)) },
                                modifier = Modifier.testTag("media_fit_crop_chip")
                            )
                            FilterChip(
                                selected = fx.customMediaFit == CoverFitMode.CONTAIN,
                                onClick = { onSetCustomMediaFit(CoverFitMode.CONTAIN) },
                                label = { Text(stringResource(R.string.fx_media_fit_contain)) },
                                modifier = Modifier.testTag("media_fit_contain_chip")
                            )
                        }
                    }
                }
            }

            if (snapshot.backdropMode.isCustomMedia) {
                Text(
                    text = stringResource(R.string.fx_backdrop_opacity, (snapshot.backdropOpacity * 100f).roundToInt()),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = snapshot.backdropOpacity,
                    onValueChange = onSetBackdropOpacity,
                    valueRange = 0.1f..1f,
                    modifier = Modifier.testTag("backdrop_opacity_slider")
                )
            }
        } else if (snapshot.backdropMode.isCustomMedia) {
            Text(
                text = stringResource(R.string.fx_custom_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Fused Background FX (Shared across 2D & 3D)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.fx_dim_label, (fx.dimFraction * 100f).roundToInt()),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = fx.dimFraction,
                onValueChange = onSetBackdropDim,
                valueRange = 0f..0.80f,
                modifier = Modifier.testTag("fx_dim_slider")
            )

            Text(
                text = stringResource(R.string.fx_blur_label, fx.blurPx),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = fx.blurPx,
                onValueChange = onSetBackdropBlurPx,
                valueRange = 0f..8f,
                modifier = Modifier.testTag("fx_blur_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = fx.blackAndWhite,
                    onClick = { onSetBackdropBlackAndWhite(!fx.blackAndWhite) },
                    label = { Text(stringResource(R.string.fx_bw_label)) },
                    modifier = Modifier.testTag("fx_bw_chip")
                )
                FilterChip(
                    selected = fx.negative,
                    onClick = { onSetBackdropNegative(!fx.negative) },
                    leadingIcon = { Icon(Icons.Filled.InvertColors, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.fx_negative_label)) },
                    modifier = Modifier.testTag("fx_negative_chip")
                )
            }

            Text(
                text = stringResource(R.string.fx_brightness_label, fx.brightness),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = fx.brightness,
                onValueChange = onSetBackdropBrightness,
                valueRange = -0.4f..0.4f,
                modifier = Modifier.testTag("fx_brightness_slider")
            )

            Text(
                text = stringResource(R.string.fx_contrast_label, fx.contrast),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = fx.contrast,
                onValueChange = onSetBackdropContrast,
                valueRange = 0.5f..1.8f,
                modifier = Modifier.testTag("fx_contrast_slider")
            )

            Text(
                text = stringResource(R.string.fx_saturation_label, fx.saturation),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = fx.saturation,
                onValueChange = onSetBackdropSaturation,
                valueRange = 0.0f..2.0f,
                modifier = Modifier.testTag("fx_saturation_slider")
            )
        }

        if (activeMode == VisualMode.THREE_D) {

        HorizontalDivider()

        // 3. 3D & 2D Integration (Blending & Drop Shadow)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Filled.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                text = stringResource(R.string.fx_blending_title),
                style = MaterialTheme.typography.titleMedium
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = snapshot.foregroundBlendMode == ForegroundBlendMode.GROUNDED_SHADOW,
                onClick = { onSetForegroundBlendMode(ForegroundBlendMode.GROUNDED_SHADOW) },
                label = { Text(stringResource(R.string.fx_blend_grounded)) },
                modifier = Modifier.testTag("blend_mode_grounded")
            )
            FilterChip(
                selected = snapshot.foregroundBlendMode == ForegroundBlendMode.ALPHA_BLEND,
                onClick = { onSetForegroundBlendMode(ForegroundBlendMode.ALPHA_BLEND) },
                label = { Text(stringResource(R.string.fx_blend_alpha)) },
                modifier = Modifier.testTag("blend_mode_alpha")
            )
            FilterChip(
                selected = snapshot.foregroundBlendMode == ForegroundBlendMode.ADDITIVE_GLOW,
                onClick = { onSetForegroundBlendMode(ForegroundBlendMode.ADDITIVE_GLOW) },
                label = { Text(stringResource(R.string.fx_blend_additive)) },
                modifier = Modifier.testTag("blend_mode_additive")
            )
        }

        if (snapshot.foregroundBlendMode != ForegroundBlendMode.ADDITIVE_GLOW) {
            Text(
                text = stringResource(R.string.fx_drop_shadow, (snapshot.dropShadowStrength * 100f).roundToInt()),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = snapshot.dropShadowStrength,
                onValueChange = onSetDropShadowStrength,
                valueRange = 0f..1f,
                modifier = Modifier.testTag("drop_shadow_slider")
            )
        }

        HorizontalDivider()

        // 4. Post-Processing Shaders (Bloom, Fog, Vignette)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
            Text(
                text = stringResource(R.string.fx_post_title),
                style = MaterialTheme.typography.titleMedium
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.BlurOn, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.fx_bloom_intensity, (snapshot.bloomIntensity * 100f).roundToInt()),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Slider(
                value = snapshot.bloomIntensity,
                onValueChange = onSetBloomIntensity,
                valueRange = 0f..1f,
                modifier = Modifier.testTag("bloom_intensity_slider")
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.fx_fog_density, (snapshot.fogDensity * 100f).roundToInt()),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Slider(
                value = snapshot.fogDensity,
                onValueChange = onSetFogDensity,
                valueRange = 0f..1f,
                modifier = Modifier.testTag("fog_density_slider")
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Tonality, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.fx_vignette_intensity, (snapshot.vignetteIntensity * 100f).roundToInt()),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Slider(
                value = snapshot.vignetteIntensity,
                onValueChange = onSetVignetteIntensity,
                valueRange = 0f..1f,
                modifier = Modifier.testTag("vignette_intensity_slider")
            )
        }

        }

        AssistChip(
            onClick = {},
            leadingIcon = { Icon(Icons.Filled.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = { Text(stringResource(R.string.fx_parity_badge), style = MaterialTheme.typography.labelSmall) }
        )

        Spacer(Modifier.height(12.dp))
    }
}
