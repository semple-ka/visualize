package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface StudioDao {

    @Query("SELECT * FROM projects WHERE ownerId = :ownerId AND deleted = 0 ORDER BY updatedAtMs DESC")
    fun observeProjects(ownerId: String): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    fun observeProject(projectId: String): Flow<ProjectEntity?>

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    suspend fun getProject(projectId: String): ProjectEntity?

    @Query("SELECT COUNT(*) FROM projects WHERE ownerId = :ownerId AND deleted = 0")
    suspend fun countActiveProjects(ownerId: String): Int

    @Query("SELECT COUNT(*) FROM projects WHERE audioHash = :audioHash AND deleted = 0")
    suspend fun countProjectsByAudioHash(audioHash: String): Int

    @Query("SELECT * FROM projects WHERE ownerId = :ownerId AND dirty = 1")
    suspend fun getDirtyProjects(ownerId: String): List<ProjectEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(entity: ProjectEntity)

    @Query("UPDATE projects SET deleted = 1, dirty = 1, updatedAtMs = :nowMs WHERE id = :projectId")
    suspend fun markDeleted(projectId: String, nowMs: Long)

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun hardDeleteProject(projectId: String)

    @Query("SELECT * FROM timeline_cache WHERE audioHash = :audioHash AND analysisVersion = :analysisVersion LIMIT 1")
    suspend fun getTimeline(audioHash: String, analysisVersion: Int): TimelineCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimeline(entity: TimelineCacheEntity)

    @Query("SELECT * FROM export_checkpoints WHERE projectId = :projectId LIMIT 1")
    suspend fun getCheckpoint(projectId: String): ExportCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(entity: ExportCheckpointEntity)

    @Query("DELETE FROM export_checkpoints WHERE projectId = :projectId")
    suspend fun deleteCheckpoint(projectId: String)

    @Query("SELECT * FROM usage_quota WHERE periodKey = :periodKey AND ownerId = :ownerId LIMIT 1")
    fun observeQuota(periodKey: String, ownerId: String): Flow<UsageQuotaEntity?>

    @Query("SELECT * FROM usage_quota WHERE periodKey = :periodKey AND ownerId = :ownerId LIMIT 1")
    suspend fun getQuota(periodKey: String, ownerId: String): UsageQuotaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuota(entity: UsageQuotaEntity)

    @Query("DELETE FROM projects WHERE ownerId = :ownerId")
    suspend fun clearProjectsForOwner(ownerId: String)

    @Query("DELETE FROM usage_quota WHERE ownerId = :ownerId")
    suspend fun clearQuotasForOwner(ownerId: String)

    @Query("DELETE FROM export_checkpoints")
    suspend fun clearAllExportCheckpoints()
}
