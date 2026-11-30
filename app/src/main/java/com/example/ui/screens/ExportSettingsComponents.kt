package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.ExportSettings
import com.example.core.model.ExportSizeEstimator
import com.example.core.model.FormatPreset
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.ResolutionTier
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ExportSettingsStudioPanel(
    activePreset: FormatPreset,
    exportSettings: ExportSettings,
    hardwareSupport: HardwareFpsSupport,
    isRunning: Boolean,
    onSelectPreset: (FormatPreset) -> Unit,
    onSelectResolutionTier: (ResolutionTier) -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectVideoBitrateMbps: (Int) -> Unit,
    onSelectAudioBitrateKbps: (Int) -> Unit,
    onToggleSuperResolution: (Boolean) -> Unit,
    onToggleOpticalFlow: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val (evenW, evenH) = exportSettings.resolutionTier.computeDimensions(activePreset.aspectRatio)
    val recommendedMbps = ExportSizeEstimator.recommendedVideoBitrateMbps(evenW, evenH, exportSettings.fps)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {

        // 1. Format Preset (Aspect Ratio source)
        ExportSectionCard(
            icon = Icons.Filled.AspectRatio,
            title = stringResource(R.string.export_preset_label),
            trailingBadge = "${evenW}×${evenH} px"
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FormatPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = activePreset == preset,
                        enabled = !isRunning,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.name) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("export_preset_${preset.name.lowercase()}")
                    )
                }
            }
        }

        // 2. Resolution Slider & Stepper (480p, 720p, 1080p, 2K Crown, 4K Crown)
        ExportSectionCard(
            icon = Icons.Filled.HighQuality,
            title = stringResource(R.string.export_resolution_title),
            trailingBadge = exportSettings.resolutionTier.label
        ) {
            val tierIndex = ResolutionTier.entries.indexOf(exportSettings.resolutionTier).coerceAtLeast(0)
            Slider(
                value = tierIndex.toFloat(),
                onValueChange = { raw ->
                    val nextTier = ResolutionTier.fromIndex(raw.roundToInt())
                    if (nextTier != exportSettings.resolutionTier) {
                        onSelectResolutionTier(nextTier)
                    }
                },
                valueRange = 0f..(ResolutionTier.entries.size - 1).toFloat(),
                steps = ResolutionTier.entries.size - 2,
                enabled = !isRunning,
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("resolution_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ResolutionTier.entries.forEach { tier ->
                    val isSelected = exportSettings.resolutionTier == tier
                    val pillColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        Color.Transparent
                    }
                    val contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(pillColor)
                            .clickable(enabled = !isRunning, role = Role.Button) {
                                onSelectResolutionTier(tier)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("resolution_step_${tier.id}")
                    ) {
                        Text(
                            text = tier.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = contentColor
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.export_resolution_desc, evenW, evenH),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 3. Hardware-validated High FPS Selector (24..144 FPS)
        ExportSectionCard(
            icon = Icons.Filled.Speed,
            title = stringResource(R.string.export_fps_title),
            trailingBadge = "${exportSettings.fps} FPS"
        ) {
            var inspectedUnsupportedFps by remember { mutableStateOf<Int?>(null) }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportSettings.SUPPORTED_FPS_OPTIONS.forEach { fpsOption ->
                    val supported = hardwareSupport.isSupported(fpsOption)
                    val selected = exportSettings.fps == fpsOption
                    Box(
                        modifier = Modifier
                            .then(
                                if (!supported) {
                                    Modifier.clickable { inspectedUnsupportedFps = fpsOption }
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        FilterChip(
                            selected = selected,
                            enabled = supported && !isRunning,
                            onClick = {
                                inspectedUnsupportedFps = null
                                onSelectFps(fpsOption)
                            },
                            leadingIcon = if (!supported) {
                                {
                                    Icon(
                                        imageVector = Icons.Filled.Block,
                                        contentDescription = stringResource(R.string.export_fps_unsupported_tooltip),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            label = {
                                Text(
                                    text = "$fpsOption FPS",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("fps_chip_$fpsOption")
                        )
                    }
                }
            }

            val unsupportedList = ExportSettings.SUPPORTED_FPS_OPTIONS.filter { !hardwareSupport.isSupported(it) }
            AnimatedVisibility(visible = hardwareSupport.isProbing || unsupportedList.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fps_unsupported_tooltip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = if (hardwareSupport.isProbing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        val msg = if (hardwareSupport.isProbing) {
                            stringResource(R.string.export_fps_probing)
                        } else {
                            val targetFps = inspectedUnsupportedFps?.let { "${it} FPS: " } ?: "${unsupportedList.joinToString("/") { "${it}" }} FPS: "
                            targetFps + stringResource(R.string.export_fps_unsupported_tooltip)
                        }
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.export_fps_desc, evenW, evenH),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 4. Video Bitrate Slider (with dynamic recommended Mbps above) + Audio Bitrate Dropdown
        ExportSectionCard(
            icon = Icons.Filled.Tune,
            title = stringResource(R.string.export_bitrate_title),
            trailingBadge = "${exportSettings.videoBitrateMbps} Mbps"
        ) {
            Text(
                text = stringResource(R.string.export_bitrate_recommended, recommendedMbps),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("recommended_bitrate_text")
            )

            val bitrateIdx = ExportSettings.VIDEO_BITRATE_STEPS_MBPS
                .indexOf(exportSettings.videoBitrateMbps)
                .coerceAtLeast(0)

            Slider(
                value = bitrateIdx.toFloat(),
                onValueChange = { raw ->
                    val idx = raw.roundToInt().coerceIn(0, ExportSettings.VIDEO_BITRATE_STEPS_MBPS.lastIndex)
                    val nextMbps = ExportSettings.VIDEO_BITRATE_STEPS_MBPS[idx]
                    if (nextMbps != exportSettings.videoBitrateMbps) {
                        onSelectVideoBitrateMbps(nextMbps)
                    }
                },
                valueRange = 0f..(ExportSettings.VIDEO_BITRATE_STEPS_MBPS.size - 1).toFloat(),
                steps = ExportSettings.VIDEO_BITRATE_STEPS_MBPS.size - 2,
                enabled = !isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("video_bitrate_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ExportSettings.VIDEO_BITRATE_STEPS_MBPS.forEach { mbps ->
                    val isSelected = exportSettings.videoBitrateMbps == mbps
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                            )
                            .clickable(enabled = !isRunning, role = Role.Button) {
                                onSelectVideoBitrateMbps(mbps)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("bitrate_step_$mbps")
                    ) {
                        Text(
                            text = "${mbps}M",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.export_bitrate_desc, exportSettings.videoBitrateMbps),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            // Hidden/expandable dropdown for AAC Audio Bitrate (128, 192, 320 kbps)
            var audioMenuExpanded by remember { mutableStateOf(false) }
            ExposedDropdownMenuBox(
                expanded = audioMenuExpanded,
                onExpandedChange = { if (!isRunning) audioMenuExpanded = it }
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !isRunning)
                        .testTag("audio_bitrate_dropdown")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.export_audio_bitrate_title),
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(
                                    text = stringResource(R.string.export_audio_bitrate_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.export_audio_bitrate_option, exportSettings.audioBitrateKbps),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Icon(
                                imageVector = Icons.Filled.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                ExposedDropdownMenu(
                    expanded = audioMenuExpanded,
                    onDismissRequest = { audioMenuExpanded = false }
                ) {
                    ExportSettings.AUDIO_BITRATE_OPTIONS_KBPS.forEach { kbps ->
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(R.string.export_audio_bitrate_option, kbps))
                            },
                            onClick = {
                                onSelectAudioBitrateKbps(kbps)
                                audioMenuExpanded = false
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("audio_bitrate_option_$kbps")
                        )
                    }
                }
            }
        }

        // 5. Pro Toggle Switches (OpenGL Shaders + RealCUGAN hook)
        ExportSectionCard(
            icon = Icons.Filled.AutoAwesome,
            title = stringResource(R.string.export_pro_section_title)
        ) {
            ProShaderToggleRow(
                icon = Icons.Filled.AutoAwesome,
                title = stringResource(R.string.export_super_res_title),
                subtitle = stringResource(R.string.export_super_res_desc),
                checked = exportSettings.superResolutionEnabled,
                enabled = !isRunning,
                switchTag = "toggle_super_resolution",
                onCheckedChange = onToggleSuperResolution
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            ProShaderToggleRow(
                icon = Icons.Filled.MotionPhotosOn,
                title = stringResource(R.string.export_optical_flow_title),
                subtitle = stringResource(R.string.export_optical_flow_desc),
                checked = exportSettings.opticalFlowEnabled,
                enabled = !isRunning,
                switchTag = "toggle_optical_flow",
                onCheckedChange = onToggleOpticalFlow
            )
        }
    }
}

@Composable
private fun ExportSectionCard(
    icon: ImageVector,
    title: String,
    trailingBadge: String? = null,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                if (trailingBadge != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = trailingBadge,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun ProShaderToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    switchTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTag)
        )
    }
}

@Composable
fun ExportBottomSummaryBar(
    preset: FormatPreset,
    exportSettings: ExportSettings,
    durationMs: Long,
    includeAudio: Boolean,
    showExportButton: Boolean,
    onStartExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val estMb = ExportSizeEstimator.estimatedFileSizeMb(
        videoBitrateMbps = exportSettings.videoBitrateMbps,
        audioBitrateKbps = exportSettings.audioBitrateKbps,
        durationMs = durationMs,
        includeAudio = includeAudio
    )
    val estMbFormatted = "%.1f".format(estMb)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier.widthIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VideoFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.export_estimated_file_size, estMbFormatted),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("estimated_file_size_text")
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.export_duration_chip,
                            StudioEditorViewModel.formatDurationMs(durationMs),
                            exportSettings.fps
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (showExportButton) {
                    Button(
                        onClick = onStartExport,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("start_export_button")
                    ) {
                        Text(
                            text = stringResource(R.string.export_cta_button),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
