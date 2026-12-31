package com.antigravity.media.domain.contract

import com.antigravity.media.domain.model.DownloadChunk
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.FailureType
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.OtaManifest
import com.antigravity.media.domain.model.StreamFormat
import com.antigravity.media.domain.model.VerificationResult
import kotlinx.coroutines.flow.Flow
import java.io.File

sealed interface DownloadProgressUpdate {
    data class Progress(
        val taskId: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val activeWorkers: Int
    ) : DownloadProgressUpdate
    data class StateChanged(val taskId: String, val newStatus: DownloadStatus) : DownloadProgressUpdate
    data class Failed(val taskId: String, val failureType: FailureType, val error: Throwable?) : DownloadProgressUpdate
    data class Completed(val taskId: String, val outputFilePath: String) : DownloadProgressUpdate
}

interface MediaResolver {
    val id: String
    val version: Long
    val supportedDomains: List<Regex>
    suspend fun canHandle(url: String): Boolean
    suspend fun resolve(url: String, customHeaders: Map<String, String> = emptyMap()): Result<MediaManifest>
}

interface DownloadEngine {
    fun download(task: DownloadTask): Flow<DownloadProgressUpdate>
    suspend fun pause(taskId: String): Boolean
    suspend fun cancel(taskId: String): Boolean
    suspend fun resume(taskId: String): Boolean
}

interface MediaProcessor {
    suspend fun muxStreams(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        targetContainer: String,
        metadata: MediaMetadata,
        onProgress: (Float) -> Unit
    ): Result<File>

    suspend fun embedMetadata(
        mediaFile: File,
        metadata: MediaMetadata,
        thumbnailFile: File? = null
    ): Result<File>

    suspend fun extractAudioTrackOnly(
        inputFile: File,
        outputFile: File
    ): Result<File>
}

interface MediaVerifier {
    suspend fun verifyIntegrity(
        file: File,
        expectedBytes: Long = 0L,
        expectedMimeType: String = "",
        expectedSha256: String? = null
    ): VerificationResult

    suspend fun verifyChunk(chunk: DownloadChunk): Boolean
}

interface MediaLibraryPublisher {
    suspend fun publishToPublicMediaStore(
        sourceFile: File,
        metadata: MediaMetadata,
        mimeType: String
    ): Result<String>
}

interface MediaVaultManager {
    suspend fun encryptFile(source: File, targetVaultFile: File): Result<File>
    suspend fun decryptFile(vaultFile: File, targetPlainFile: File): Result<File>
    suspend fun isVaultLocked(): Boolean
    suspend fun unlockVault(passphraseOrBiometric: ByteArray): Boolean
}

interface ComponentRegistry {
    suspend fun getResolverForUrl(url: String): MediaResolver?
    suspend fun registerExtractor(manifest: OtaManifest): Result<Boolean>
    suspend fun rollbackExtractor(componentId: String): Boolean
    suspend fun getInstalledComponents(): List<OtaManifest>
}

interface BandwidthAdvisor {
    fun getCurrentSpeedBytesPerSec(): Long
    fun getOptimalChunkSize(fileSizeBytes: Long): Long
    fun getOptimalConcurrency(): Int
    fun recordSample(bytesTransferred: Long, elapsedMillis: Long)
}
