package com.example.data.repository

import android.content.Context
import com.example.core.engine.SimulationCheckpoint
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.FormatPreset
import com.example.core.model.PlanConfigs
import com.example.core.model.PlanTier
import com.example.core.model.ProjectState
import com.example.core.model.SyncStatus
import com.example.core.model.UsageQuotaState
import com.example.data.local.ExportCheckpointEntity
import com.example.data.local.JsonCodec
import com.example.data.local.JsonCodec.toDomain
import com.example.data.local.JsonCodec.toEntity
import com.example.data.local.StudioDao
import com.example.data.local.StudioDatabase
import com.example.data.local.TimelineCacheEntity
import com.example.data.local.UsageQuotaEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StudioRepository(
    private val context: Context,
    private val dao: StudioDao = StudioDatabase.getInstance(context).studioDao()
) {
    val activePlan = PlanConfigs.forTier(PlanTier.FREE_BETA)

    fun currentPeriodKey(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    fun observeProjects(ownerId: String): Flow<List<ProjectState>> =
        dao.observeProjects(ownerId).map { list -> list.map { it.toDomain() } }

    fun observeProject(projectId: String): Flow<ProjectState?> =
        dao.observeProject(projectId).map { it?.toDomain() }

    fun observeQuota(ownerId: String): Flow<UsageQuotaState> {
        val period = currentPeriodKey()
        return combine(
            dao.observeProjects(ownerId),
            dao.observeQuota(period, ownerId)
        ) { projects, quota ->
            UsageQuotaState(
                periodKey = period,
                projectsCount = projects.size,
                exportsUsed = quota?.exportsUsed ?: 0,
                canvasExportsUsed = quota?.canvasExportsUsed ?: 0,
                storageBytesUsed = quota?.storageBytesUsed ?: 0L
            )
        }
    }

    suspend fun getProject(projectId: String): ProjectState? =
        dao.getProject(projectId)?.toDomain()

    suspend fun getProjectWithLegacyMigration(projectId: String): Pair<ProjectState, Boolean>? {
        val entity = dao.getProject(projectId) ?: return null
        val (_, migrated) = com.example.core.model.SceneCatalog.migrateRetiredSceneId(entity.activeSceneId)
        val domain = entity.toDomain()
        if (migrated) {
            dao.upsertProject(domain.toEntity(dirty = false))
        }
        return domain to migrated
    }

    suspend fun canCreateProject(ownerId: String): Boolean = true

    suspend fun saveProjectLocal(project: ProjectState, bumpVersion: Boolean = true) {
        val now = System.currentTimeMillis()
        val updated = project.copy(
            version = if (bumpVersion) project.version + 1L else project.version,
            syncStatus = SyncStatus.SYNCED,
            createdAtMs = if (project.createdAtMs == 0L) now else project.createdAtMs,
            updatedAtMs = now
        )
        dao.upsertProject(updated.toEntity(dirty = false))
    }

    suspend fun deleteProject(projectId: String) {
        val existing = dao.getProject(projectId)?.toDomain()
        dao.deleteCheckpoint(projectId)
        dao.hardDeleteProject(projectId)

        // Clean local backdrop, cover & export artifacts associated with the deleted project
        val audioDirPrefix = File(context.filesDir, "audio").absolutePath
        existing?.renderSnapshot?.customBackdropLocalPath
            ?.takeIf { it.isNotBlank() && !it.startsWith(audioDirPrefix) }
            ?.let { path -> runCatching { File(path).delete() } }
        existing?.renderSnapshot?.sourceVideoBackdropLocalPath
            ?.takeIf { it.isNotBlank() && !it.startsWith(audioDirPrefix) }
            ?.let { path -> runCatching { File(path).delete() } }
        existing?.renderSnapshot?.templateConfig?.coverImageLocalPath
            ?.takeIf { it.isNotBlank() && !it.startsWith(audioDirPrefix) }
            ?.let { path -> runCatching { File(path).delete() } }
        val safePrefix = projectId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        File(context.filesDir, "backdrops").listFiles()?.forEach { f ->
            if (f.name.startsWith("${safePrefix}_")) {
                runCatching { f.delete() }
            }
        }
        File(context.filesDir, "covers").listFiles()?.forEach { f ->
            if (f.name.startsWith("${safePrefix}_")) {
                runCatching { f.delete() }
            }
        }
        File(context.filesDir, "exports").listFiles()?.forEach { f ->
            if (f.name.startsWith("${projectId}_") || f.name.startsWith("${safePrefix}_")) {
                runCatching { f.deleteRecursively() }
            }
        }
        val deletedAudioHash = existing?.audioHash
        if (!deletedAudioHash.isNullOrBlank() && dao.countProjectsByAudioHash(deletedAudioHash) == 0) {
            com.example.platform.audio.AudioRecoveryEngine.cleanupAudioArtifactsIfUnreferenced(context, deletedAudioHash)
            runCatching { timelineCacheFile(deletedAudioHash, analysisVersion = 1).delete() }
        }
    }

    suspend fun duplicateProject(project: ProjectState, copySuffix: String): Result<ProjectState> {
        val now = System.currentTimeMillis()
        val copy = project.copy(
            id = "proj_${now}_${(project.seed and 0xFFF)}",
            title = "${project.title} $copySuffix".take(120),
            version = 1L,
            syncStatus = SyncStatus.SYNCED,
            createdAtMs = now,
            updatedAtMs = now
        )
        dao.upsertProject(copy.toEntity(dirty = false))
        return Result.success(copy)
    }

    private fun timelineCacheFile(audioHash: String, analysisVersion: Int = 1): File {
        val dir = File(context.filesDir, "timelines").apply { mkdirs() }
        val safeHash = audioHash.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(dir, "${safeHash}_v${analysisVersion}.json")
    }

    suspend fun getCachedTimeline(audioHash: String): FeatureTimelineV2? {
        if (audioHash.isBlank()) return null
        val diskFile = timelineCacheFile(audioHash, analysisVersion = 1)
        val entity = runCatching { dao.getTimeline(audioHash, analysisVersion = 1) }.getOrNull()
        if (entity != null) {
            val raw = entity.timelineJson
            if (raw.startsWith("{\"fileRef\":")) {
                if (diskFile.exists() && diskFile.length() > 0L) {
                    return runCatching { JsonCodec.timelineFromJson(diskFile.readText()) }.getOrNull()
                }
                return null
            }
            return runCatching { JsonCodec.timelineFromJson(raw) }.getOrNull()
        }
        if (diskFile.exists() && diskFile.length() > 0L) {
            return runCatching { JsonCodec.timelineFromJson(diskFile.readText()) }.getOrNull()
        }
        return null
    }

    suspend fun cacheTimeline(timeline: FeatureTimelineV2) {
        val json = JsonCodec.timelineToJson(timeline)
        val targetFile = timelineCacheFile(timeline.audioHash, analysisVersion = timeline.analysisVersion)
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val storedInFile = runCatching {
            tmpFile.writeText(json)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            true
        }.getOrElse {
            runCatching { tmpFile.delete() }
            false
        }

        val dbPayload = if (storedInFile) {
            "{\"fileRef\":\"${targetFile.name}\",\"durationSeconds\":${timeline.durationSeconds}}"
        } else {
            json
        }

        dao.upsertTimeline(
            TimelineCacheEntity(
                audioHash = timeline.audioHash,
                analysisVersion = timeline.analysisVersion,
                timelineJson = dbPayload,
                cachedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun saveExportCheckpoint(
        projectId: String,
        preset: FormatPreset,
        width: Int,
        height: Int,
        fps: Int,
        frameIndex: Int,
        totalFrames: Int,
        cp: SimulationCheckpoint,
        partialFilePath: String
    ) {
        dao.upsertCheckpoint(
            ExportCheckpointEntity(
                projectId = projectId,
                presetName = preset.name,
                width = width,
                height = height,
                fps = fps,
                frameIndex = frameIndex,
                totalFrames = totalFrames,
                stepIndex = cp.stepIndex,
                simTime = cp.simTime,
                rngState = cp.rngState,
                rotationAngle = cp.rotationAngle,
                cameraPunch = cp.cameraPunch,
                flashPulse = cp.flashPulse,
                flashTimestampsJson = JsonCodec.floatListToJson(cp.flashTimestamps),
                particlesJson = JsonCodec.particlesToJson(cp.particles),
                nextParticleCursor = cp.nextParticleCursor,
                partialFilePath = partialFilePath,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun loadExportCheckpoint(projectId: String): Pair<ExportCheckpointEntity, SimulationCheckpoint>? {
        val entity = dao.getCheckpoint(projectId) ?: return null
        val cp = SimulationCheckpoint(
            stepIndex = entity.stepIndex,
            simTime = entity.simTime,
            rngState = entity.rngState,
            rotationAngle = entity.rotationAngle,
            cameraPunch = entity.cameraPunch,
            flashPulse = entity.flashPulse,
            flashTimestamps = JsonCodec.floatListFromJson(entity.flashTimestampsJson),
            particles = JsonCodec.particlesFromJson(entity.particlesJson),
            nextParticleCursor = entity.nextParticleCursor
        )
        return entity to cp
    }

    suspend fun clearExportCheckpoint(projectId: String) {
        dao.deleteCheckpoint(projectId)
    }

    suspend fun checkExportQuota(ownerId: String, preset: FormatPreset): String? = null

    suspend fun recordCompletedExport(
        ownerId: String,
        projectId: String,
        preset: FormatPreset,
        width: Int,
        height: Int,
        fps: Int,
        durationSeconds: Float,
        sizeBytes: Long
    ) {
        val period = currentPeriodKey()
        val current = dao.getQuota(period, ownerId)
        val updated = UsageQuotaEntity(
            periodKey = period,
            ownerId = ownerId,
            exportsUsed = (current?.exportsUsed ?: 0) + 1,
            canvasExportsUsed = (current?.canvasExportsUsed ?: 0) + if (preset == FormatPreset.CANVAS) 1 else 0,
            storageBytesUsed = (current?.storageBytesUsed ?: 0L) + sizeBytes
        )
        dao.upsertQuota(updated)
    }

    fun calculateLocalCacheBytes(): Long {
        fun dirSize(dir: File?): Long {
            if (dir == null || !dir.exists()) return 0L
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
        val exportDir = File(context.filesDir, "exports")
        return dirSize(context.cacheDir) + dirSize(exportDir)
    }

    suspend fun clearLocalMediaCache(): Long {
        val beforeBytes = calculateLocalCacheBytes()
        dao.clearAllExportCheckpoints()
        context.cacheDir.listFiles()?.forEach { child ->
            child.deleteRecursively()
        }
        val exportDir = File(context.filesDir, "exports")
        if (exportDir.exists()) {
            exportDir.listFiles()?.forEach { child ->
                child.deleteRecursively()
            }
        }
        val afterBytes = calculateLocalCacheBytes()
        return (beforeBytes - afterBytes).coerceAtLeast(0L)
    }
}
