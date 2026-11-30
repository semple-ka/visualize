package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val title: String,
    val audioHash: String,
    val audioUri: String,
    val durationMs: Long,
    val formatPreset: String,
    val seed: Int,
    val resolutionWidth: Int,
    val resolutionHeight: Int,
    val fps: Int,
    val activeSceneId: String,
    val sceneSnapshotJson: String = "{}",
    val trimStartMs: Long,
    val trimEndMs: Long,
    val canvasStartMs: Long,
    val canvasDurationMs: Long,
    val canvasLoopMode: String,
    val canvasIncludeAudio: Boolean,
    val limiterEnabled: Boolean,
    val reducedMotionAutoEnabled: Boolean,
    val latencyOffsetMs: Int,
    val rightsDeclared: Boolean,
    val mappingsJson: String,
    val keyframesJson: String,
    val licensesJson: String,
    val version: Long,
    val syncStatus: String,
    val dirty: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val deleted: Boolean = false
)

@Entity(tableName = "timeline_cache")
data class TimelineCacheEntity(
    @PrimaryKey val audioHash: String,
    val analysisVersion: Int,
    val timelineJson: String,
    val cachedAtMs: Long
)

@Entity(tableName = "export_checkpoints")
data class ExportCheckpointEntity(
    @PrimaryKey val projectId: String,
    val presetName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val frameIndex: Int,
    val totalFrames: Int,
    val stepIndex: Long,
    val simTime: Float,
    val rngState: Int,
    val rotationAngle: Float,
    val cameraPunch: Float,
    val flashPulse: Float,
    val flashTimestampsJson: String,
    val particlesJson: String,
    val nextParticleCursor: Int = 0,
    val partialFilePath: String,
    val updatedAtMs: Long
)

@Entity(tableName = "usage_quota")
data class UsageQuotaEntity(
    @PrimaryKey val periodKey: String,
    val ownerId: String,
    val exportsUsed: Int,
    val canvasExportsUsed: Int,
    val storageBytesUsed: Long
)
