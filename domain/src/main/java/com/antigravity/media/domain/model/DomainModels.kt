package com.antigravity.media.domain.model

enum class DownloadStatus {
    IDLE,
    QUEUED,
    RESOLVING,
    FORMAT_SELECTED,
    DOWNLOADING_VIDEO,
    DOWNLOADING_AUDIO,
    DOWNLOADING,
    VERIFYING,
    MERGING,
    POST_PROCESSING,
    SAVING,
    HEALING,
    RETRY_WAIT,
    RESUME,
    COMPLETED,
    PAUSED,
    CANCELLED,
    FAILED
}

enum class FailureType {
    NONE,
    NETWORK_TIMEOUT,
    NETWORK_DISCONNECTED,
    HTTP_FORBIDDEN_403,
    HTTP_NOT_FOUND_404,
    HTTP_GONE_410,
    HTTP_RATE_LIMITED_429,
    HTTP_SERVER_ERROR_5XX,
    EXTRACTOR_OUTDATED,
    EXTRACTOR_CRASHED,
    CHECKSUM_MISMATCH,
    CONTAINER_CORRUPT,
    DECODER_UNSUPPORTED,
    STORAGE_EXHAUSTED,
    PERMISSION_DENIED,
    GENERIC_FATAL
}

data class DownloadChunk(
    val chunkId: String,
    val taskId: String,
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val currentByte: Long,
    val isCompleted: Boolean = false,
    val tempFilePath: String,
    val sha256Checksum: String? = null
) {
    val progress: Float
        get() {
            val total = endByte - startByte + 1
            if (total <= 0) return 0f
            val downloaded = currentByte - startByte
            return (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }

    val remainingBytes: Long
        get() = (endByte - currentByte + 1).coerceAtLeast(0L)
}

data class StreamFormat(
    val formatId: String,
    val container: String,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrate: Long = 0L,
    val vcodec: String? = null,
    val acodec: String? = null,
    val sizeEstimateBytes: Long = 0L,
    val isAudioOnly: Boolean = false,
    val isVideoOnly: Boolean = false,
    val isHdr: Boolean = false,
    val httpHeaders: Map<String, String> = emptyMap()
)

data class MediaMetadata(
    val title: String,
    val author: String? = null,
    val description: String? = null,
    val durationSeconds: Long = 0L,
    val thumbnailUrl: String? = null,
    val uploadDate: String? = null,
    val tags: List<String> = emptyList()
)

data class MediaManifest(
    val originalUrl: String,
    val platformKey: String,
    val extractorVersion: String,
    val metadata: MediaMetadata,
    val availableFormats: List<StreamFormat>,
    val requiresMuxing: Boolean = false,
    val separateAudioStream: StreamFormat? = null,
    val expiresAtTimestamp: Long? = null
)

data class DownloadTask(
    val id: String,
    val originalUrl: String,
    val selectedFormat: StreamFormat,
    val companionAudioFormat: StreamFormat? = null,
    val metadata: MediaMetadata,
    val status: DownloadStatus = DownloadStatus.IDLE,
    val failureType: FailureType = FailureType.NONE,
    val retryCount: Int = 0,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val targetDirectory: String,
    val targetFileName: String,
    val isEncryptedVault: Boolean = false,
    val chunks: List<DownloadChunk> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val overallProgress: Float
        get() {
            if (totalBytes <= 0) return 0f
            return (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        }
}

sealed interface VerificationResult {
    data object Success : VerificationResult
    data class FileSizeMismatch(val expected: Long, val actual: Long) : VerificationResult
    data class ContainerCorrupt(val reason: String) : VerificationResult
    data class CorruptChunkDetected(val chunkIndex: Int, val expectedHash: String, val actualHash: String) : VerificationResult
    data class StreamDecodabilityFailed(val codec: String, val error: String) : VerificationResult
}

data class OtaManifest(
    val componentId: String,
    val name: String,
    val versionCode: Int,
    val minAppVersion: Int,
    val targetDomainRegexes: List<String>,
    val scriptPayload: String,
    val payloadHashSha256: String,
    val signatureEd25519: String
)
