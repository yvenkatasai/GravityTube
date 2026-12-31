package com.antigravity.media.feature.acquisition

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.antigravity.media.core.database.dao.DownloadTaskDao
import com.antigravity.media.core.database.entity.DownloadTaskEntity
import com.antigravity.media.domain.contract.DownloadEngine
import com.antigravity.media.domain.contract.DownloadProgressUpdate
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.FailureType
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.StreamFormat
import com.antigravity.media.domain.usecase.IngestUrlUseCase
import com.antigravity.media.domain.usecase.OrchestrateAcquisitionUseCase
import com.antigravity.media.domain.usecase.SmartFormatSelectionUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

sealed interface DownloadEvent {
    data class Started(val title: String) : DownloadEvent
    data class Progress(val title: String, val subtitle: String, val progressPercent: Int) : DownloadEvent
    data class Finished(val title: String) : DownloadEvent
}

data class ActiveDownloadItem(
    val taskId: String,
    val title: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED
)

sealed interface AcquisitionUiState {
    data object Idle : AcquisitionUiState
    data class Resolving(val url: String) : AcquisitionUiState
    data class Resolved(
        val manifest: MediaManifest,
        val videoFormats: List<StreamFormat>,
        val audioFormats: List<StreamFormat>,
        val recommendedFormat: StreamFormat?
    ) : AcquisitionUiState
    data class Completed(val taskId: String, val filePath: String) : AcquisitionUiState
    data class Error(val message: String, val failureType: FailureType) : AcquisitionUiState
}

class AcquisitionViewModel(
    private val ingestUrlUseCase: IngestUrlUseCase,
    private val smartFormatSelectionUseCase: SmartFormatSelectionUseCase,
    private val orchestrateAcquisitionUseCase: OrchestrateAcquisitionUseCase,
    private val downloadEngine: DownloadEngine,
    private val downloadDirectory: String,
    private val taskDao: DownloadTaskDao? = null,
    private val onDownloadEvent: ((DownloadEvent) -> Unit)? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<AcquisitionUiState>(AcquisitionUiState.Idle)
    val uiState: StateFlow<AcquisitionUiState> = _uiState.asStateFlow()

    private val _activeDownloads = MutableStateFlow<Map<String, ActiveDownloadItem>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, ActiveDownloadItem>> = _activeDownloads.asStateFlow()

    fun onUrlSubmitted(url: String) {
        if (url.isBlank()) return

        _uiState.value = AcquisitionUiState.Resolving(url)
        viewModelScope.launch {
            runCatching {
                ingestUrlUseCase(url).fold(
                    onSuccess = { manifest ->
                        val videoFormats = manifest.availableFormats
                            .filter { !it.isAudioOnly }
                            .sortedWith(
                                compareByDescending<StreamFormat> { !it.isVideoOnly }
                                    .thenByDescending { it.height }
                                    .thenByDescending { it.fps }
                            )

                        val audioFormats = manifest.availableFormats
                            .filter { it.isAudioOnly }
                            .sortedByDescending { it.bitrate }

                        val recommended = smartFormatSelectionUseCase(manifest)
                            ?: videoFormats.firstOrNull()
                            ?: audioFormats.firstOrNull()

                        _uiState.value = AcquisitionUiState.Resolved(
                            manifest = manifest,
                            videoFormats = videoFormats,
                            audioFormats = audioFormats,
                            recommendedFormat = recommended
                        )
                    },
                    onFailure = { err ->
                        _uiState.value = AcquisitionUiState.Error(
                            message = err.message ?: "Failed to resolve URL",
                            failureType = FailureType.EXTRACTOR_OUTDATED
                        )
                    }
                )
            }.onFailure { err ->
                _uiState.value = AcquisitionUiState.Error(
                    message = err.message ?: "Failed to extract link",
                    failureType = FailureType.EXTRACTOR_OUTDATED
                )
            }
        }
    }

    fun startDownload(manifest: MediaManifest, format: StreamFormat, isVault: Boolean = false) {
        // 1. Strict Idempotency Check: Prevent duplicate jobs for the same media while an active task is running
        val isAlreadyDownloading = _activeDownloads.value.values.any { item ->
            item.title.equals(manifest.metadata.title, ignoreCase = true) &&
                item.status in setOf(
                    DownloadStatus.QUEUED,
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.DOWNLOADING_VIDEO,
                    DownloadStatus.DOWNLOADING_AUDIO,
                    DownloadStatus.VERIFYING,
                    DownloadStatus.MERGING,
                    DownloadStatus.POST_PROCESSING,
                    DownloadStatus.SAVING
                )
        }

        if (isAlreadyDownloading) {
            _uiState.value = AcquisitionUiState.Idle
            return
        }

        // Reset UI state to Idle so sheets close cleanly without double-triggering
        _uiState.value = AcquisitionUiState.Idle

        val taskId = UUID.randomUUID().toString()
        val sanitizedTitle = manifest.metadata.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val ext = if (format.isAudioOnly) {
            if (format.container.contains("mp3", ignoreCase = true)) "mp3" else "m4a"
        } else {
            if (format.container.contains("webm", ignoreCase = true)) "webm" else "mp4"
        }
        val fileName = "$sanitizedTitle.$ext"

        // Match companion audio codec/container family to video format before downloading
        val companionAudio = if (format.isVideoOnly) {
            val isMp4Video = format.container.equals("mp4", ignoreCase = true) || format.vcodec?.contains("avc", ignoreCase = true) == true
            manifest.availableFormats
                .filter { it.isAudioOnly }
                .minByOrNull { audio ->
                    val isMp4Audio = audio.container.equals("m4a", ignoreCase = true) || audio.container.equals("mp4", ignoreCase = true) || audio.acodec?.contains("mp4a", ignoreCase = true) == true
                    val sameFamily = if (isMp4Video) isMp4Audio else !isMp4Audio
                    val score = if (sameFamily) 0 else 10000
                    score - audio.bitrate.toInt()
                }
        } else null

        val task = DownloadTask(
            id = taskId,
            originalUrl = manifest.originalUrl,
            selectedFormat = format,
            companionAudioFormat = companionAudio,
            metadata = manifest.metadata,
            targetDirectory = downloadDirectory,
            targetFileName = fileName,
            isEncryptedVault = isVault
        )

        val initialItem = ActiveDownloadItem(
            taskId = taskId,
            title = manifest.metadata.title,
            downloadedBytes = 0L,
            totalBytes = format.sizeEstimateBytes,
            speedBytesPerSec = 0L,
            status = DownloadStatus.QUEUED
        )
        _activeDownloads.update { current -> current + (taskId to initialItem) }

        runCatching { onDownloadEvent?.invoke(DownloadEvent.Started(manifest.metadata.title)) }

        viewModelScope.launch {
            runCatching {
                orchestrateAcquisitionUseCase.execute(task).collect { update ->
                    when (update) {
                        is DownloadProgressUpdate.StateChanged -> {
                            _activeDownloads.update { current ->
                                val item = current[taskId] ?: return@update current
                                current + (taskId to item.copy(status = update.newStatus))
                            }
                        }
                        is DownloadProgressUpdate.Progress -> {
                            _activeDownloads.update { current ->
                                val item = current[taskId] ?: return@update current
                                current + (taskId to item.copy(
                                    downloadedBytes = update.downloadedBytes,
                                    totalBytes = update.totalBytes,
                                    speedBytesPerSec = update.speedBytesPerSec
                                ))
                            }

                            val percent = if (update.totalBytes > 0) {
                                ((update.downloadedBytes * 100) / update.totalBytes).toInt().coerceIn(0, 100)
                            } else -1
                            val mbDownloaded = update.downloadedBytes / (1024 * 1024f)
                            val mbTotal = update.totalBytes / (1024 * 1024f)
                            val speedMb = (update.speedBytesPerSec * 8) / (1000 * 1000f)
                            val subtitle = if (mbTotal > 0f) {
                                "%.1f / %.1f MB • %.1f Mbps (%d%%)".format(mbDownloaded, mbTotal, speedMb, percent)
                            } else {
                                "%.1f MB • %.1f Mbps".format(mbDownloaded, speedMb)
                            }
                            runCatching { onDownloadEvent?.invoke(DownloadEvent.Progress(manifest.metadata.title, subtitle, percent)) }
                        }
                        is DownloadProgressUpdate.Completed -> {
                            val publishedUriOrPath = update.outputFilePath
                            val isContentUri = publishedUriOrPath.startsWith("content://")
                            val file = if (!isContentUri) File(publishedUriOrPath) else null

                            val completedTask = task.copy(
                                status = DownloadStatus.COMPLETED,
                                totalBytes = file?.length() ?: format.sizeEstimateBytes,
                                downloadedBytes = file?.length() ?: format.sizeEstimateBytes,
                                targetFileName = if (isContentUri) publishedUriOrPath else (file?.name ?: fileName),
                                targetDirectory = if (isContentUri) publishedUriOrPath else (file?.parent ?: downloadDirectory)
                            )

                            viewModelScope.launch(Dispatchers.IO) {
                                runCatching {
                                    taskDao?.insertTask(DownloadTaskEntity.fromDomain(completedTask))
                                }
                            }

                            _activeDownloads.update { current -> current - taskId }
                            _uiState.value = AcquisitionUiState.Completed(update.taskId, publishedUriOrPath)
                            runCatching { onDownloadEvent?.invoke(DownloadEvent.Finished(manifest.metadata.title)) }
                        }
                        is DownloadProgressUpdate.Failed -> {
                            _activeDownloads.update { current -> current - taskId }
                            _uiState.value = AcquisitionUiState.Error(
                                message = update.error?.message ?: "Acquisition failed",
                                failureType = update.failureType
                            )
                            runCatching { onDownloadEvent?.invoke(DownloadEvent.Finished(manifest.metadata.title)) }
                        }
                    }
                }
            }.onFailure { err ->
                _activeDownloads.update { current -> current - taskId }
                _uiState.value = AcquisitionUiState.Error(
                    message = err.message ?: "Acquisition encountered an error",
                    failureType = FailureType.GENERIC_FATAL
                )
                runCatching { onDownloadEvent?.invoke(DownloadEvent.Finished(manifest.metadata.title)) }
            }
        }
    }

    fun pauseDownload(taskId: String) {
        viewModelScope.launch {
            runCatching { downloadEngine.pause(taskId) }
            _activeDownloads.update { current ->
                val item = current[taskId] ?: return@update current
                current + (taskId to item.copy(status = DownloadStatus.PAUSED))
            }
        }
    }

    fun resumeDownload(taskId: String) {
        viewModelScope.launch {
            runCatching { downloadEngine.resume(taskId) }
            _activeDownloads.update { current ->
                val item = current[taskId] ?: return@update current
                current + (taskId to item.copy(status = DownloadStatus.DOWNLOADING))
            }
        }
    }

    fun reset() {
        _uiState.value = AcquisitionUiState.Idle
    }
}
