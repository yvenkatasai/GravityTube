package com.antigravity.media.domain.usecase

import com.antigravity.media.domain.contract.ComponentRegistry
import com.antigravity.media.domain.contract.DownloadEngine
import com.antigravity.media.domain.contract.DownloadProgressUpdate
import com.antigravity.media.domain.contract.MediaLibraryPublisher
import com.antigravity.media.domain.contract.MediaProcessor
import com.antigravity.media.domain.contract.MediaVaultManager
import com.antigravity.media.domain.contract.MediaVerifier
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.FailureType
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.StreamFormat
import com.antigravity.media.domain.model.VerificationResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.io.File

class IngestUrlUseCase(
    private val componentRegistry: ComponentRegistry
) {
    suspend operator fun invoke(url: String): Result<MediaManifest> {
        val cleanUrl = url.trim()
        val resolver = componentRegistry.getResolverForUrl(cleanUrl)
            ?: return Result.failure(IllegalStateException("No registered extractor capable of resolving: $cleanUrl"))

        return resolver.resolve(cleanUrl)
    }
}

class SmartFormatSelectionUseCase {
    operator fun invoke(manifest: MediaManifest, preferAudioOnly: Boolean = false): StreamFormat? {
        val formats = manifest.availableFormats
        if (formats.isEmpty()) return null

        if (preferAudioOnly) {
            return formats.filter { it.isAudioOnly || it.acodec != null }
                .maxByOrNull { it.bitrate }
        }

        val videoFormats = formats.filter { !it.isAudioOnly && it.height > 0 }
        if (videoFormats.isEmpty()) return formats.firstOrNull()

        return videoFormats.maxByOrNull { format ->
            var score = format.height * 1000L + format.fps * 10L
            if (format.container.contains("mp4", ignoreCase = true)) score += 500
            if (format.vcodec?.contains("avc", ignoreCase = true) == true || format.vcodec?.contains("h264", ignoreCase = true) == true) {
                score += 300
            }
            if (format.isHdr) score += 200
            score
        }
    }
}

class OrchestrateAcquisitionUseCase(
    private val downloadEngine: DownloadEngine,
    private val mediaProcessor: MediaProcessor,
    private val mediaVerifier: MediaVerifier,
    private val mediaVaultManager: MediaVaultManager,
    private val mediaLibraryPublisher: MediaLibraryPublisher
) {
    fun execute(task: DownloadTask): Flow<DownloadProgressUpdate> = flow {
        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.QUEUED))
        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.FORMAT_SELECTED))

        val companionAudio = task.companionAudioFormat
        val isVideoWithCompanionAudio = companionAudio != null && task.selectedFormat.isVideoOnly

        if (isVideoWithCompanionAudio) {
            val videoTask = task.copy(
                targetFileName = "${task.targetFileName}.video_temp"
            )
            val audioTask = task.copy(
                id = "${task.id}_audio",
                selectedFormat = companionAudio!!,
                companionAudioFormat = null,
                targetFileName = "${task.targetFileName}.audio_temp"
            )

            var videoDownloadedFile: File? = null
            var audioDownloadedFile: File? = null
            var videoError: Throwable? = null
            var audioError: Throwable? = null

            // State: DOWNLOADING_VIDEO & DOWNLOADING_AUDIO (Parallel Execution with Channel & Flow Safety)
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.DOWNLOADING_VIDEO))

            var videoDownloadedBytes = 0L
            var videoTotalBytes = task.selectedFormat.sizeEstimateBytes.coerceAtLeast(1L)
            var videoSpeed = 0L

            var audioDownloadedBytes = 0L
            var audioTotalEstimate = companionAudio.sizeEstimateBytes.takeIf { it > 0 } ?: (5 * 1024 * 1024L)
            var audioSpeed = 0L

            coroutineScope {
                val channel = Channel<Pair<Boolean, DownloadProgressUpdate>>(Channel.UNLIMITED)

                val videoJob = launch {
                    downloadEngine.download(videoTask).collect { update ->
                        channel.send(true to update)
                    }
                }

                val audioJob = launch {
                    downloadEngine.download(audioTask).collect { update ->
                        channel.send(false to update)
                    }
                }

                val monitorJob = launch {
                    videoJob.join()
                    audioJob.join()
                    channel.close()
                }

                for ((isVideo, update) in channel) {
                    when (update) {
                        is DownloadProgressUpdate.Progress -> {
                            if (isVideo) {
                                videoDownloadedBytes = update.downloadedBytes
                                if (update.totalBytes > 0) videoTotalBytes = update.totalBytes
                                videoSpeed = update.speedBytesPerSec
                            } else {
                                audioDownloadedBytes = update.downloadedBytes
                                if (update.totalBytes > 0) audioTotalEstimate = update.totalBytes
                                audioSpeed = update.speedBytesPerSec
                            }

                            val combinedDownloaded = videoDownloadedBytes + audioDownloadedBytes
                            val combinedTotal = videoTotalBytes + audioTotalEstimate
                            val combinedSpeed = videoSpeed + audioSpeed

                            emit(
                                DownloadProgressUpdate.Progress(
                                    taskId = task.id,
                                    downloadedBytes = combinedDownloaded,
                                    totalBytes = combinedTotal,
                                    speedBytesPerSec = combinedSpeed,
                                    activeWorkers = update.activeWorkers + 1
                                )
                            )
                        }
                        is DownloadProgressUpdate.Completed -> {
                            if (isVideo) {
                                videoDownloadedFile = File(update.outputFilePath)
                            } else {
                                audioDownloadedFile = File(update.outputFilePath)
                            }
                        }
                        is DownloadProgressUpdate.Failed -> {
                            if (isVideo) {
                                videoError = update.error
                            } else {
                                audioError = update.error
                            }
                        }
                        else -> {}
                    }
                }

                monitorJob.join()
            }

            if (videoDownloadedFile == null || !videoDownloadedFile!!.exists()) {
                val errMessage = videoError?.message ?: "Video stream download failed. Try selecting standard quality (720p/480p)."
                emit(DownloadProgressUpdate.Failed(task.id, FailureType.GENERIC_FATAL, IllegalStateException(errMessage)))
                return@flow
            }

            // State: VERIFYING
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.VERIFYING))
            val videoVerify = mediaVerifier.verifyIntegrity(videoDownloadedFile!!, 0L, task.selectedFormat.container)
            if (videoVerify !is VerificationResult.Success) {
                emit(DownloadProgressUpdate.Failed(task.id, FailureType.CONTAINER_CORRUPT, IllegalStateException("Video integrity check failed: $videoVerify")))
                return@flow
            }

            // State: MERGING (Write to private .mux_temp file, NOT directly to public storage)
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.MERGING))
            val tempMuxFile = File(task.targetDirectory, "${task.targetFileName}.mux_temp")

            val muxResult = if (audioDownloadedFile != null && audioDownloadedFile!!.exists()) {
                mediaProcessor.muxStreams(
                    videoFile = videoDownloadedFile!!,
                    audioFile = audioDownloadedFile!!,
                    outputFile = tempMuxFile,
                    targetContainer = task.selectedFormat.container,
                    metadata = task.metadata,
                    onProgress = {}
                )
            } else {
                videoDownloadedFile!!.copyTo(tempMuxFile, overwrite = true)
                Result.success(tempMuxFile)
            }

            if (muxResult.isFailure) {
                val muxErr = muxResult.exceptionOrNull() ?: IllegalStateException("Muxing failed")
                emit(DownloadProgressUpdate.Failed(task.id, FailureType.CONTAINER_CORRUPT, muxErr))
                return@flow
            }

            val finalizedTempFile = muxResult.getOrThrow()
            val actualExt = finalizedTempFile.extension.ifBlank { task.selectedFormat.container }

            // Verify final combined video container contains video track
            val finalVerify = mediaVerifier.verifyIntegrity(finalizedTempFile, 0L, actualExt)
            if (finalVerify !is VerificationResult.Success) {
                emit(DownloadProgressUpdate.Failed(task.id, FailureType.CONTAINER_CORRUPT, IllegalStateException("Final video track verification failed: $finalVerify")))
                return@flow
            }

            // State: POST_PROCESSING
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.POST_PROCESSING))

            // State: SAVING (MediaStore Publication of tempMuxFile)
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.SAVING))

            val publishMime = "video/$actualExt"
            val publishResult = if (!task.isEncryptedVault) {
                mediaLibraryPublisher.publishToPublicMediaStore(
                    sourceFile = finalizedTempFile,
                    metadata = task.metadata,
                    mimeType = publishMime
                )
            } else {
                val finalVaultFile = File(task.targetDirectory, task.targetFileName)
                finalizedTempFile.copyTo(finalVaultFile, overwrite = true)
                Result.success(finalVaultFile.absolutePath)
            }

            if (publishResult.isSuccess) {
                // Delete PRIVATE temporary segment & mux files ONLY after publication succeeds
                runCatching { videoDownloadedFile?.delete() }
                runCatching { audioDownloadedFile?.delete() }
                runCatching { finalizedTempFile.delete() }

                val publishedUriOrPath = publishResult.getOrThrow()
                emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.COMPLETED))
                emit(DownloadProgressUpdate.Completed(task.id, publishedUriOrPath))
            } else {
                val pubError = publishResult.exceptionOrNull() ?: IllegalStateException("MediaStore publishing failed")
                emit(DownloadProgressUpdate.Failed(task.id, FailureType.PERMISSION_DENIED, pubError))
            }

        } else {
            // Single Stream (Video or Audio)
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.DOWNLOADING))

            downloadEngine.download(task).collect { update ->
                when (update) {
                    is DownloadProgressUpdate.StateChanged -> {
                        emit(update)
                    }
                    is DownloadProgressUpdate.Progress -> {
                        emit(update)
                    }
                    is DownloadProgressUpdate.Failed -> {
                        emit(update)
                    }
                    is DownloadProgressUpdate.Completed -> {
                        var downloadedFile = File(update.outputFilePath)

                        // If audio-only download contains video track (e.g. Instagram Reels MP4 stream), demux pure audio track
                        if (task.selectedFormat.isAudioOnly) {
                            val pureAudioTempFile = File(downloadedFile.parentFile, "${downloadedFile.nameWithoutExtension}_pure.m4a")
                            val extractResult = mediaProcessor.extractAudioTrackOnly(downloadedFile, pureAudioTempFile)
                            if (extractResult.isSuccess) {
                                val pureFile = extractResult.getOrThrow()
                                if (pureFile.exists() && pureFile.length() > 0L && pureFile != downloadedFile) {
                                    downloadedFile.delete()
                                    pureFile.renameTo(downloadedFile)
                                }
                            }
                        }

                        val expectedMime = if (task.selectedFormat.isAudioOnly) {
                            "audio/${task.selectedFormat.container}"
                        } else {
                            "video/${task.selectedFormat.container}"
                        }

                        // State: VERIFYING
                        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.VERIFYING))
                        val verification = mediaVerifier.verifyIntegrity(
                            file = downloadedFile,
                            expectedBytes = 0L,
                            expectedMimeType = expectedMime
                        )

                        if (verification !is VerificationResult.Success) {
                            emit(
                                DownloadProgressUpdate.Failed(
                                    task.id,
                                    FailureType.CONTAINER_CORRUPT,
                                    IllegalStateException("Integrity verification failed: $verification")
                                )
                            )
                            return@collect
                        }

                        // State: POST_PROCESSING
                        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.POST_PROCESSING))
                        val metadataResult = mediaProcessor.embedMetadata(
                            mediaFile = downloadedFile,
                            metadata = task.metadata
                        )
                        val finalizedFile = metadataResult.getOrDefault(downloadedFile)

                        // State: SAVING (MediaStore Publication)
                        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.SAVING))

                        val publishResult = if (!task.isEncryptedVault) {
                            mediaLibraryPublisher.publishToPublicMediaStore(
                                sourceFile = finalizedFile,
                                metadata = task.metadata,
                                mimeType = expectedMime
                            )
                        } else {
                            Result.success(finalizedFile.absolutePath)
                        }

                        if (publishResult.isSuccess) {
                            // Clean up temporary downloaded file after public MediaStore publication succeeds
                            runCatching { downloadedFile.delete() }
                            if (finalizedFile != downloadedFile) runCatching { finalizedFile.delete() }

                            val publishedUriOrPath = publishResult.getOrThrow()
                            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.COMPLETED))
                            emit(DownloadProgressUpdate.Completed(task.id, publishedUriOrPath))
                        } else {
                            val pubError = publishResult.exceptionOrNull() ?: IllegalStateException("MediaStore publishing failed")
                            emit(DownloadProgressUpdate.Failed(task.id, FailureType.PERMISSION_DENIED, pubError))
                        }
                    }
                }
            }
        }
    }
}
