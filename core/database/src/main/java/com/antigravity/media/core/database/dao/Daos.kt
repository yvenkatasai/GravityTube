package com.antigravity.media.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.antigravity.media.core.database.entity.DownloadChunkEntity
import com.antigravity.media.core.database.entity.DownloadTaskEntity
import com.antigravity.media.core.database.entity.OtaComponentEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks WHERE id = :id")
    suspend fun getTaskById(id: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC")
    fun getAllTasksFlow(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
    suspend fun getTasksByStatus(status: String): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: DownloadTaskEntity)

    @Update
    suspend fun updateTask(task: DownloadTaskEntity)

    @Query("UPDATE download_tasks SET status = :status, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateStatus(taskId: String, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE download_tasks SET downloadedBytes = :downloaded, speedBytesPerSec = :speed, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateProgress(taskId: String, downloaded: Long, speed: Long, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteTask(taskId: String)

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED' AND id NOT IN (SELECT id FROM download_tasks WHERE status = 'COMPLETED' GROUP BY title)")
    suspend fun deleteDuplicateCompletedTasks()
}

@Dao
interface DownloadChunkDao {
    @Query("SELECT * FROM download_chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    suspend fun getChunksForTask(taskId: String): List<DownloadChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<DownloadChunkEntity>)

    @Query("UPDATE download_chunks SET currentByte = :currentByte, isCompleted = :isCompleted WHERE chunkId = :chunkId")
    suspend fun updateChunkProgress(chunkId: String, currentByte: Long, isCompleted: Boolean)

    @Query("DELETE FROM download_chunks WHERE taskId = :taskId")
    suspend fun deleteChunksForTask(taskId: String)
}

@Dao
interface OtaComponentDao {
    @Query("SELECT * FROM ota_components WHERE isEnabled = 1 ORDER BY versionCode DESC")
    suspend fun getActiveComponents(): List<OtaComponentEntity>

    @Query("SELECT * FROM ota_components WHERE componentId = :componentId")
    suspend fun getComponentById(componentId: String): OtaComponentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertComponent(component: OtaComponentEntity)

    @Query("UPDATE ota_components SET isEnabled = 0 WHERE componentId = :componentId")
    suspend fun disableComponent(componentId: String)

    @Query("DELETE FROM ota_components WHERE componentId = :componentId")
    suspend fun deleteComponent(componentId: String)
}
