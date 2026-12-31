package com.antigravity.media.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.antigravity.media.domain.model.DownloadChunk
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.FailureType
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.OtaManifest
import com.antigravity.media.domain.model.StreamFormat

@Entity(
    tableName = "download_tasks",
    indices = [
        Index(value = ["originalUrl"]),
        Index(value = ["status"]),
        Index(value = ["downloadKey"], unique = true)
    ]
)
data class DownloadTaskEntity(
    @PrimaryKey
    val id: String,
    val downloadKey: String = "",
    val originalUrl: String,
    val formatId: String,
    val container: String,
    val streamUrl: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Long,
    val vcodec: String?,
    val acodec: String?,
    val title: String,
    val author: String?,
    val durationSeconds: Long,
    val thumbnailUrl: String?,
    val status: String,
    val failureType: String,
    val retryCount: Int,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val targetDirectory: String,
    val targetFileName: String,
    val isEncryptedVault: Boolean,
    val createdAt: Long,
    val updatedAt: Long
) {
    fun toDomain(chunks: List<DownloadChunk> = emptyList()): DownloadTask {
        return DownloadTask(
            id = id,
            originalUrl = originalUrl,
            selectedFormat = StreamFormat(
                formatId = formatId,
                container = container,
                url = streamUrl,
                width = width,
                height = height,
                fps = fps,
                bitrate = bitrate,
                vcodec = vcodec,
                acodec = acodec
            ),
            metadata = MediaMetadata(
                title = title,
                author = author,
                durationSeconds = durationSeconds,
                thumbnailUrl = thumbnailUrl
            ),
            status = DownloadStatus.valueOf(status),
            failureType = FailureType.valueOf(failureType),
            retryCount = retryCount,
            totalBytes = totalBytes,
            downloadedBytes = downloadedBytes,
            speedBytesPerSec = speedBytesPerSec,
            targetDirectory = targetDirectory,
            targetFileName = targetFileName,
            isEncryptedVault = isEncryptedVault,
            chunks = chunks,
            createdAt = createdAt,
            updatedAt = updatedAt
        )
    }

    companion object {
        fun fromDomain(task: DownloadTask): DownloadTaskEntity {
            val key = "${task.metadata.title.lowercase().trim()}_${task.selectedFormat.container}"
            return DownloadTaskEntity(
                id = task.id,
                downloadKey = key,
                originalUrl = task.originalUrl,
                formatId = task.selectedFormat.formatId,
                container = task.selectedFormat.container,
                streamUrl = task.selectedFormat.url,
                width = task.selectedFormat.width,
                height = task.selectedFormat.height,
                fps = task.selectedFormat.fps,
                bitrate = task.selectedFormat.bitrate,
                vcodec = task.selectedFormat.vcodec,
                acodec = task.selectedFormat.acodec,
                title = task.metadata.title,
                author = task.metadata.author,
                durationSeconds = task.metadata.durationSeconds,
                thumbnailUrl = task.metadata.thumbnailUrl,
                status = task.status.name,
                failureType = task.failureType.name,
                retryCount = task.retryCount,
                totalBytes = task.totalBytes,
                downloadedBytes = task.downloadedBytes,
                speedBytesPerSec = task.speedBytesPerSec,
                targetDirectory = task.targetDirectory,
                targetFileName = task.targetFileName,
                isEncryptedVault = task.isEncryptedVault,
                createdAt = task.createdAt,
                updatedAt = task.updatedAt
            )
        }
    }
}

@Entity(
    tableName = "download_chunks",
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["taskId", "chunkIndex"], unique = true)]
)
data class DownloadChunkEntity(
    @PrimaryKey
    val chunkId: String,
    val taskId: String,
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val isCompleted: Boolean,
    val tempFilePath: String,
    val sha256Checksum: String?
) {
    fun toDomain(): DownloadChunk = DownloadChunk(
        chunkId = chunkId,
        taskId = taskId,
        chunkIndex = chunkIndex,
        startByte = startByte,
        endByte = endByte,
        currentByte = currentByte,
        isCompleted = isCompleted,
        tempFilePath = tempFilePath,
        sha256Checksum = sha256Checksum
    )

    companion object {
        fun fromDomain(chunk: DownloadChunk): DownloadChunkEntity = DownloadChunkEntity(
            chunkId = chunk.chunkId,
            taskId = chunk.taskId,
            chunkIndex = chunk.chunkIndex,
            startByte = chunk.startByte,
            endByte = chunk.endByte,
            currentByte = chunk.currentByte,
            isCompleted = chunk.isCompleted,
            tempFilePath = chunk.tempFilePath,
            sha256Checksum = chunk.sha256Checksum
        )
    }
}

@Entity(tableName = "ota_components")
data class OtaComponentEntity(
    @PrimaryKey
    val componentId: String,
    val name: String,
    val versionCode: Int,
    val minAppVersion: Int,
    val targetDomainRegexes: String,
    val scriptPayload: String,
    val payloadHashSha256: String,
    val signatureEd25519: String,
    val isEnabled: Boolean = true
) {
    fun toDomain(): OtaManifest = OtaManifest(
        componentId = componentId,
        name = name,
        versionCode = versionCode,
        minAppVersion = minAppVersion,
        targetDomainRegexes = targetDomainRegexes.split(",").filter { it.isNotBlank() },
        scriptPayload = scriptPayload,
        payloadHashSha256 = payloadHashSha256,
        signatureEd25519 = signatureEd25519
    )

    companion object {
        fun fromDomain(manifest: OtaManifest): OtaComponentEntity = OtaComponentEntity(
            componentId = manifest.componentId,
            name = manifest.name,
            versionCode = manifest.versionCode,
            minAppVersion = manifest.minAppVersion,
            targetDomainRegexes = manifest.targetDomainRegexes.joinToString(","),
            scriptPayload = manifest.scriptPayload,
            payloadHashSha256 = manifest.payloadHashSha256,
            signatureEd25519 = manifest.signatureEd25519
        )
    }
}
