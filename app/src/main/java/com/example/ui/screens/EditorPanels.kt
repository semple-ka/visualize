package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.model.BackdropMode
import com.example.core.model.CanvasLoopMode
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.FormatPreset
import com.example.core.model.MappingCurve
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import com.example.core.model.SceneDescriptor
import com.example.core.model.VisualMode
import com.example.ui.viewmodel.StudioEditorViewModel
import kotlin.math.max
import kotlin.math.roundToInt

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RestartAlt
import com.example.core.model.CoverFitMode
import com.example.core.model.TemplateVariant

@Composable
fun sceneDisplayTitle(sceneId: String): String = when (sceneId) {
    "gunungan_horizon" -> stringResource(R.string.scene_gunungan_horizon)
    "neon_stage" -> stringResource(R.string.scene_neon_stage)
    "neon_tunnel" -> stringResource(R.string.scene_neon_tunnel)
    "geometric_core" -> stringResource(R.string.scene_geometric_core)
    "orbital_nebula" -> stringResource(R.string.scene_orbital_nebula)
    "terrain_grid" -> stringResource(R.string.scene_terrain_grid)
    "cyber_prism" -> stringResource(R.string.scene_cyber_prism)
    "harmonic_sphere" -> stringResource(R.string.scene_harmonic_sphere)
    "starfield_warp" -> stringResource(R.string.scene_starfield_warp)
    "ambient_horizon" -> stringResource(R.string.scene_ambient_horizon)
    "two_d_template_blob" -> stringResource(R.string.scene_two_d_template_blob)
    "two_d_template_horns" -> stringResource(R.string.scene_two_d_template_horns)
    "two_d_template_line_discs" -> stringResource(R.string.scene_two_d_template_line_discs)
    "two_d_template_square" -> stringResource(R.string.scene_two_d_template_square)
    "two_d_template_triangle" -> stringResource(R.string.scene_two_d_template_triangle)
    "two_d_template_none" -> stringResource(R.string.scene_two_d_template_none)
    "two_d_moire_lens" -> stringResource(R.string.scene_two_d_moire_lens)
    "two_d_moire" -> stringResource(R.string.scene_two_d_moire)
    "two_d_string_art" -> stringResource(R.string.scene_two_d_string_art)
    else -> sceneId
}

@Composable
fun templateVariantTitle(variant: TemplateVariant): String = when (variant) {
    TemplateVariant.V1_FRINGE -> stringResource(R.string.variant_v1_fringe)
    TemplateVariant.V2_WHITE -> stringResource(R.string.variant_v2_white)
    TemplateVariant.V3_ACCENT -> stringResource(R.string.variant_v3_accent)
    TemplateVariant.V4_WARM -> stringResource(R.string.variant_v4_warm)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScenesTab(
    project: ProjectState,
    onSelectScene: (String) -> Unit,
    onSelectPreset: (FormatPreset) -> Unit,
    onOpenEnvironmentSheet: () -> Unit = {},
    onSelectVisualMode: (VisualMode) -> Unit = { mode ->
        val target = if (mode == VisualMode.TWO_D) SceneCatalog.DEFAULT_2D_LOOK_ID else SceneCatalog.DEFAULT_SCENE_ID
        onSelectScene(target)
    },
    onOpenTemplatePicker: () -> Unit = {},
    onImportCoverImage: (String) -> Unit = {},
    onClearCoverImage: () -> Unit = {},
    onSetTemplateVariant: (TemplateVariant) -> Unit = {},
    onSetTemplateCoverFit: (CoverFitMode) -> Unit = {},
    onSetTemplatePlateEnabled: (Boolean) -> Unit = {},
    onSetTemplateSizeScale: (Float) -> Unit = {},
    onSetTemplateSensitivity: (Float) -> Unit = {},
    onSetTemplateIntensity: (Float) -> Unit = {},
    onSetTemplateRotationDeg: (Float) -> Unit = {},
    onResetTemplateTransform: () -> Unit = {}
) {
    val snapshot = project.renderSnapshot
    val activeMode = SceneCatalog.find(project.activeSceneId).mode
    val backdropLabel = when {
        snapshot.backdropMode.isCustomMedia && snapshot.customBackdropLocalPath.isNotBlank() ->
            stringResource(R.string.fx_backdrop_custom)
        snapshot.backdropMode == BackdropMode.DEFAULT_OCEAN ->
            stringResource(R.string.fx_backdrop_ocean)
        snapshot.backdropMode == BackdropMode.DEFAULT_GRADIENT ->
            stringResource(R.string.fx_backdrop_gradient)
        snapshot.backdropMode == BackdropMode.DEFAULT_SOLID ->
            stringResource(R.string.fx_backdrop_solid)
        else -> stringResource(R.string.fx_backdrop_procedural)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            onClick = onOpenEnvironmentSheet,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scenes_tab_open_fx_sheet_button")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.fx_studio_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "$backdropLabel • Bloom ${(snapshot.bloomIntensity * 100f).roundToInt()}% • Fog ${(snapshot.fogDensity * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = onOpenEnvironmentSheet,
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.fx_open_studio))
                }
            }
        }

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
                modifier = Modifier.testTag("mode_chip_3d")
            )
            FilterChip(
                selected = activeMode == VisualMode.TWO_D,
                onClick = { onSelectVisualMode(VisualMode.TWO_D) },
                label = { Text(stringResource(R.string.fx_mode_2d)) },
                modifier = Modifier.testTag("mode_chip_2d")
            )
        }

        Text(
            text = stringResource(R.string.export_preset_label),
            style = MaterialTheme.typography.titleMedium
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FormatPreset.entries.forEach { preset ->
                FilterChip(
                    selected = project.formatPreset == preset,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(preset.name) },
                    modifier = Modifier.testTag("preset_chip_${preset.name.lowercase()}")
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        if (activeMode == VisualMode.TWO_D) {
            TemplateCustomizationCard(
                project = project,
                onOpenTemplatePicker = onOpenTemplatePicker,
                onImportCoverImage = onImportCoverImage,
                onClearCoverImage = onClearCoverImage,
                onSetTemplateVariant = onSetTemplateVariant,
                onSetTemplateCoverFit = onSetTemplateCoverFit,
                onSetTemplatePlateEnabled = onSetTemplatePlateEnabled,
                onSetTemplateSizeScale = onSetTemplateSizeScale,
                onSetTemplateSensitivity = onSetTemplateSensitivity,
                onSetTemplateIntensity = onSetTemplateIntensity,
                onSetTemplateRotationDeg = onSetTemplateRotationDeg,
                onResetTemplateTransform = onResetTemplateTransform
            )

            Text(
                text = stringResource(R.string.fx_2d_isolated_title),
                style = MaterialTheme.typography.titleMedium
            )
            SceneCatalog.twoDLooks.forEach { scene ->
                SceneCardItem(
                    scene = scene,
                    selected = project.activeSceneId == scene.id,
                    onClick = { onSelectScene(scene.id) }
                )
            }
        } else {
            Text(
                text = stringResource(R.string.fx_featured_scenes),
                style = MaterialTheme.typography.titleMedium
            )
            SceneCatalog.flagshipScenes.forEach { scene ->
                SceneCardItem(
                    scene = scene,
                    selected = project.activeSceneId == scene.id,
                    onClick = { onSelectScene(scene.id) }
                )
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.fx_all_scenes),
                style = MaterialTheme.typography.titleMedium
            )
            SceneCatalog.scenesForMode(VisualMode.THREE_D).filterNot { it.isFeatured }.forEach { scene ->
                SceneCardItem(
                    scene = scene,
                    selected = project.activeSceneId == scene.id,
                    onClick = { onSelectScene(scene.id) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemplateCustomizationCard(
    project: ProjectState,
    onOpenTemplatePicker: () -> Unit,
    onImportCoverImage: (String) -> Unit,
    onClearCoverImage: () -> Unit,
    onSetTemplateVariant: (TemplateVariant) -> Unit,
    onSetTemplateCoverFit: (CoverFitMode) -> Unit,
    onSetTemplatePlateEnabled: (Boolean) -> Unit,
    onSetTemplateSizeScale: (Float) -> Unit,
    onSetTemplateSensitivity: (Float) -> Unit,
    onSetTemplateIntensity: (Float) -> Unit,
    onSetTemplateRotationDeg: (Float) -> Unit,
    onResetTemplateTransform: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tpl = project.renderSnapshot.templateConfig
    val coverPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onImportCoverImage(uri.toString())
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = modifier.fillMaxWidth()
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
                Text(
                    text = stringResource(R.string.tpl_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = onOpenTemplatePicker,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("open_template_picker_button")
                ) {
                    Icon(Icons.Filled.GridView, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.picker_open_cta))
                }
            }

            Text(
                text = if (tpl.coverImageLocalPath.isNotBlank()) {
                    stringResource(R.string.tpl_cover_active)
                } else {
                    stringResource(R.string.tpl_cover_default_disc)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        coverPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("pick_cover_image_button")
                ) {
                    Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.tpl_cover_pick))
                }
                if (tpl.coverImageLocalPath.isNotBlank()) {
                    OutlinedButton(
                        onClick = onClearCoverImage,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("clear_cover_image_button")
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text(stringResource(R.string.tpl_cover_clear))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = tpl.coverFit == CoverFitMode.CONTAIN,
                        onClick = { onSetTemplateCoverFit(CoverFitMode.CONTAIN) },
                        label = { Text(stringResource(R.string.tpl_cover_fit_contain)) },
                        modifier = Modifier.testTag("cover_fit_contain_chip")
                    )
                    FilterChip(
                        selected = tpl.coverFit == CoverFitMode.CROP,
                        onClick = { onSetTemplateCoverFit(CoverFitMode.CROP) },
                        label = { Text(stringResource(R.string.tpl_cover_fit_crop)) },
                        modifier = Modifier.testTag("cover_fit_crop_chip")
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.tpl_plate_toggle),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(Modifier.size(6.dp))
                    Switch(
                        checked = tpl.plateEnabled,
                        onCheckedChange = onSetTemplatePlateEnabled,
                        modifier = Modifier.testTag("tpl_plate_switch")
                    )
                }
            }

            Text(
                text = stringResource(R.string.tpl_variant_label),
                style = MaterialTheme.typography.labelMedium
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TemplateVariant.entries.forEach { v ->
                    FilterChip(
                        selected = tpl.variant == v,
                        onClick = { onSetTemplateVariant(v) },
                        label = { Text(templateVariantTitle(v)) },
                        modifier = Modifier.testTag("tpl_variant_${v.name.lowercase()}")
                    )
                }
            }

            Text(
                text = stringResource(R.string.tpl_size_label, tpl.sizeScale),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = tpl.sizeScale,
                onValueChange = onSetTemplateSizeScale,
                valueRange = 0.5f..2.0f,
                modifier = Modifier.testTag("tpl_size_slider")
            )

            Text(
                text = stringResource(R.string.tpl_sensitivity_label, tpl.sensitivity),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = tpl.sensitivity,
                onValueChange = onSetTemplateSensitivity,
                valueRange = 0.5f..2.0f,
                modifier = Modifier.testTag("tpl_sensitivity_slider")
            )

            Text(
                text = stringResource(R.string.tpl_intensity_label, tpl.intensity),
                style = MaterialTheme.typography.labelMedium
            )
            Slider(
                value = tpl.intensity,
                onValueChange = onSetTemplateIntensity,
                valueRange = 0.5f..1.5f,
                modifier = Modifier.testTag("tpl_intensity_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.tpl_rotation_label, tpl.rotationDeg.roundToInt()),
                    style = MaterialTheme.typography.labelMedium
                )
                TextButton(
                    onClick = onResetTemplateTransform,
                    modifier = Modifier.testTag("tpl_reset_transform_button")
                ) {
                    Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text(stringResource(R.string.tpl_reset_transform))
                }
            }
            Slider(
                value = tpl.rotationDeg,
                onValueChange = onSetTemplateRotationDeg,
                valueRange = -180f..180f,
                modifier = Modifier.testTag("tpl_rotation_slider")
            )

            Text(
                text = stringResource(R.string.tpl_gesture_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SceneCardItem(
    scene: SceneDescriptor,
    selected: Boolean,
    onClick: () -> Unit
) {
    val accent = Color(scene.accentHex)
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium)
                else Modifier
            )
            .testTag("scene_card_${scene.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sceneDisplayTitle(scene.id),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = if (scene.mode == VisualMode.TWO_D) {
                        stringResource(R.string.scene_badge_2d)
                    } else {
                        stringResource(R.string.scene_badge_3d, scene.maxParticles)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = sceneDisplayTitle(scene.id),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MappingTab(
    project: ProjectState,
    onUpdateMapping: (MappingItem) -> Unit,
    onAddMapping: () -> Unit,
    onRemoveMapping: (String) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.mapping_no_tau_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(12.dp)
            )
        }

        project.mappings.forEach { item ->
            MappingCard(
                item = item,
                onUpdate = onUpdateMapping,
                onRemove = { onRemoveMapping(item.id) }
            )
        }

        OutlinedButton(
            onClick = onAddMapping,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("add_mapping_button")
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.mapping_add))
        }
    }
}

@Composable
private fun MappingCard(
    item: MappingItem,
    onUpdate: (MappingItem) -> Unit,
    onRemove: () -> Unit
) {
    val activeSources = remember { MappingSource.entries }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mapping_card_${item.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Switch(
                        checked = item.enabled,
                        onCheckedChange = { onUpdate(item.copy(enabled = it)) }
                    )
                    Text(
                        text = "${item.source.name} → ${item.target.name}",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }

            Text(stringResource(R.string.mapping_source), style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                activeSources.forEach { src ->
                    FilterChip(
                        selected = item.source == src,
                        onClick = { onUpdate(item.copy(source = src)) },
                        label = { Text(src.name) },
                        modifier = Modifier.testTag("mapping_source_${src.name.lowercase()}")
                    )
                }
            }

            Text(stringResource(R.string.mapping_target), style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MappingTarget.entries.forEach { tgt ->
                    FilterChip(
                        selected = item.target == tgt,
                        onClick = { onUpdate(item.copy(target = tgt)) },
                        label = { Text(tgt.name) }
                    )
                }
            }

            Text(stringResource(R.string.mapping_curve), style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MappingCurve.entries.forEach { curve ->
                    FilterChip(
                        selected = item.curve == curve,
                        onClick = { onUpdate(item.copy(curve = curve)) },
                        label = { Text(curve.name) }
                    )
                }
            }

            Text(
                text = "${stringResource(R.string.mapping_min)}: ${"%.2f".format(item.min)}   ${stringResource(R.string.mapping_max)}: ${"%.2f".format(item.max)}",
                style = MaterialTheme.typography.labelSmall
            )
            Slider(
                value = item.min,
                onValueChange = { v -> onUpdate(item.copy(min = v.coerceAtMost(item.max))) },
                valueRange = 0f..1.5f
            )
            Slider(
                value = item.max,
                onValueChange = { v -> onUpdate(item.copy(max = v.coerceAtLeast(item.min))) },
                valueRange = 0.1f..2.5f
            )
            Text(
                text = "${stringResource(R.string.mapping_threshold)}: ${"%.2f".format(item.threshold)}",
                style = MaterialTheme.typography.labelSmall
            )
            Slider(
                value = item.threshold,
                onValueChange = { v -> onUpdate(item.copy(threshold = v)) },
                valueRange = 0f..0.8f
            )
        }
    }
}

@Composable
fun TimelineTab(
    project: ProjectState,
    timeline: FeatureTimelineV2?,
    playheadMs: Long,
    onSeekToMs: (Long) -> Unit,
    onUpdateTrim: (Long, Long) -> Unit,
    onAddKeyframe: () -> Boolean,
    onRemoveKeyframe: (String) -> Unit,
    onUpdateCanvasSegment: (Long?, Long?, CanvasLoopMode?, Boolean?) -> Unit,
    onUpdateKeyframe: (String, String?, Float?) -> Unit = { _, _, _ -> }
) {
    val durationMs = max(1000L, project.durationMs)
    var keyframeError by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        WaveformAndEnergyView(
            timeline = timeline,
            durationMs = durationMs,
            playheadMs = playheadMs,
            trimStartMs = project.trimStartMs,
            trimEndMs = project.trimEndMs,
            keyframeTimesMs = project.keyframes.map { it.timestampMs },
            onSeekToMs = onSeekToMs
        )

        Text(
            text = stringResource(
                R.string.timeline_trim_range,
                StudioEditorViewModel.formatDurationMs(project.trimStartMs),
                StudioEditorViewModel.formatDurationMs(project.trimEndMs)
            ),
            style = MaterialTheme.typography.labelMedium
        )

        Slider(
            value = project.trimStartMs.toFloat(),
            onValueChange = { s -> onUpdateTrim(s.toLong(), project.trimEndMs) },
            valueRange = 0f..max(0f, (durationMs - 1000L).toFloat()),
            modifier = Modifier.testTag("trim_start_slider")
        )
        Slider(
            value = project.trimEndMs.toFloat(),
            onValueChange = { e -> onUpdateTrim(project.trimStartMs, e.toLong()) },
            valueRange = 1000f..durationMs.toFloat(),
            modifier = Modifier.testTag("trim_end_slider")
        )

        OutlinedButton(
            onClick = {
                keyframeError = !onAddKeyframe()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("add_keyframe_button")
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.timeline_add_keyframe))
        }

        if (keyframeError) {
            Text(
                text = stringResource(R.string.timeline_keyframe_invalid),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        project.keyframes.forEach { kf ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("keyframe_card_${kf.id}")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSeekToMs(kf.timestampMs) },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = StudioEditorViewModel.formatDurationMs(kf.timestampMs),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = sceneDisplayTitle(kf.sceneId),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onRemoveKeyframe(kf.id) },
                            modifier = Modifier.testTag("keyframe_delete_${kf.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.timeline_keyframe_scene),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SceneCatalog.mvpScenes.forEach { descriptor ->
                            FilterChip(
                                selected = kf.sceneId == descriptor.id,
                                onClick = { onUpdateKeyframe(kf.id, descriptor.id, null) },
                                label = { Text(sceneDisplayTitle(descriptor.id)) },
                                modifier = Modifier.testTag("keyframe_scene_${kf.id}_${descriptor.id}")
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.timeline_keyframe_intensity, kf.intensity),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = kf.intensity.coerceIn(0.25f, 2.0f),
                        onValueChange = { v -> onUpdateKeyframe(kf.id, null, v) },
                        valueRange = 0.25f..2.0f,
                        modifier = Modifier.testTag("keyframe_intensity_slider_${kf.id}")
                    )
                }
            }
        }

        // Spotify Canvas segment controls
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.canvas_section_title),
                    style = MaterialTheme.typography.titleMedium
                )
                val maxStartMs = max(0L, durationMs - project.canvasSegment.durationMs)
                Text(
                    text = stringResource(
                        R.string.canvas_start_sec,
                        StudioEditorViewModel.formatDurationMs(project.canvasSegment.startMs)
                    ),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = project.canvasSegment.startMs.toFloat(),
                    onValueChange = { v -> onUpdateCanvasSegment(v.toLong(), null, null, null) },
                    valueRange = 0f..max(1f, maxStartMs.toFloat()),
                    enabled = maxStartMs > 0L,
                    modifier = Modifier.testTag("canvas_start_slider")
                )

                val loopSec = (project.canvasSegment.durationMs / 1000L).toInt().coerceIn(3, 8)
                Text(
                    text = stringResource(R.string.canvas_duration_sec, loopSec),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = loopSec.toFloat(),
                    onValueChange = { v -> onUpdateCanvasSegment(null, v.roundToInt() * 1000L, null, null) },
                    valueRange = 3f..8f,
                    steps = 4,
                    modifier = Modifier.testTag("canvas_duration_slider")
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = project.canvasSegment.loopMode == CanvasLoopMode.CONTINUOUS_LOOP,
                        onClick = { onUpdateCanvasSegment(null, null, CanvasLoopMode.CONTINUOUS_LOOP, null) },
                        label = { Text(stringResource(R.string.canvas_loop_continuous)) },
                        modifier = Modifier.testTag("canvas_loop_continuous_chip")
                    )
                    FilterChip(
                        selected = project.canvasSegment.loopMode == CanvasLoopMode.HARD_CUT,
                        onClick = { onUpdateCanvasSegment(null, null, CanvasLoopMode.HARD_CUT, null) },
                        label = { Text(stringResource(R.string.canvas_loop_hard_cut)) },
                        modifier = Modifier.testTag("canvas_loop_hardcut_chip")
                    )
                    FilterChip(
                        selected = project.canvasSegment.loopMode == CanvasLoopMode.REBOUND,
                        enabled = CanvasLoopMode.REBOUND.isAllowed(true),
                        onClick = { onUpdateCanvasSegment(null, null, CanvasLoopMode.REBOUND, null) },
                        label = { Text(stringResource(R.string.canvas_loop_rebound)) },
                        modifier = Modifier.testTag("canvas_loop_rebound_chip")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.canvas_include_audio),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = project.canvasSegment.includeAudio,
                        onCheckedChange = { onUpdateCanvasSegment(null, null, null, it) },
                        modifier = Modifier.testTag("canvas_include_audio_switch")
                    )
                }
            }
        }
    }
}

@Composable
private fun WaveformAndEnergyView(
    timeline: FeatureTimelineV2?,
    durationMs: Long,
    playheadMs: Long,
    trimStartMs: Long,
    trimEndMs: Long,
    keyframeTimesMs: List<Long>,
    onSeekToMs: (Long) -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val surfaceColor = MaterialTheme.colorScheme.surface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(surfaceColor)
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekToMs((frac * durationMs).toLong())
                }
            }
            .testTag("timeline_energy_canvas")
    ) {
        val w = size.width
        val h = size.height

        // Trim region highlight
        val trimLeft = (trimStartMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) * w
        val trimRight = (trimEndMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) * w
        drawRect(
            color = primary.copy(alpha = 0.14f),
            topLeft = Offset(trimLeft, 0f),
            size = Size(max(2f, trimRight - trimLeft), h)
        )

        val frames = timeline?.frames.orEmpty()
        if (frames.isNotEmpty()) {
            val energyPath = Path()
            val bassPath = Path()
            val sampleStep = max(1, frames.size / 140)
            var started = false
            for (idx in frames.indices step sampleStep) {
                val f = frames[idx]
                val x = (f.t / (durationMs / 1000f)).coerceIn(0f, 1f) * w
                val ey = h - (f.energy.coerceIn(0f, 1f) * h * 0.85f) - 4f
                val by = h - (f.bass.coerceIn(0f, 1f) * h * 0.65f) - 4f
                if (!started) {
                    energyPath.moveTo(x, ey)
                    bassPath.moveTo(x, by)
                    started = true
                } else {
                    energyPath.lineTo(x, ey)
                    bassPath.lineTo(x, by)
                }
                if (f.beat) {
                    drawLine(
                        color = mutedColor.copy(alpha = 0.25f),
                        start = Offset(x, h - 14f),
                        end = Offset(x, h),
                        strokeWidth = 1.5f
                    )
                }
            }
            drawPath(energyPath, color = primary, style = Stroke(width = 2.dp.toPx()))
            drawPath(bassPath, color = secondary, style = Stroke(width = 1.5.dp.toPx()))
        }

        // Keyframe diamonds
        keyframeTimesMs.forEach { kfMs ->
            val kx = (kfMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) * w
            drawCircle(color = tertiary, radius = 4.dp.toPx(), center = Offset(kx, 10.dp.toPx()))
        }

        // Playhead line
        val px = (playheadMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) * w
        drawLine(
            color = Color.White,
            start = Offset(px, 0f),
            end = Offset(px, h),
            strokeWidth = 2.dp.toPx()
        )
    }
}

@Composable
fun SafetyTab(
    project: ProjectState,
    showSafeArea: Boolean,
    reducedMotionActive: Boolean,
    onSetFlashLimiter: (Boolean) -> Unit,
    onSetLatencyOffset: (Int) -> Unit,
    onToggleSafeArea: () -> Unit
) {
    var showDisableWarning by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = stringResource(R.string.safety_flash_limiter),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Switch(
                        checked = project.limiterConfig.enabled,
                        enabled = true,
                        onCheckedChange = { next ->
                            if (!next) {
                                showDisableWarning = true
                            } else {
                                onSetFlashLimiter(true)
                            }
                        },
                        modifier = Modifier.testTag("flash_limiter_switch")
                    )
                }

                Text(
                    text = stringResource(R.string.safety_flash_limiter_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (reducedMotionActive) {
                    Text(
                        text = stringResource(R.string.safety_reduced_motion_active),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.safety_latency_offset, project.latencyOffsetMs),
                    style = MaterialTheme.typography.titleMedium
                )
                Slider(
                    value = project.latencyOffsetMs.toFloat(),
                    onValueChange = { v -> onSetLatencyOffset(v.roundToInt()) },
                    valueRange = -200f..200f,
                    modifier = Modifier.testTag("latency_offset_slider")
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.safety_safe_area_toggle),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = showSafeArea,
                        onCheckedChange = { onToggleSafeArea() },
                        modifier = Modifier.testTag("safe_area_switch")
                    )
                }
                Text(
                    text = stringResource(R.string.safety_safe_area_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showDisableWarning) {
        AlertDialog(
            onDismissRequest = { showDisableWarning = false },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.safety_disable_warning_title)) },
            text = { Text(stringResource(R.string.safety_disable_warning_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        onSetFlashLimiter(false)
                        showDisableWarning = false
                    },
                    modifier = Modifier.testTag("confirm_disable_limiter_button")
                ) {
                    Text(stringResource(R.string.safety_disable_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisableWarning = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
