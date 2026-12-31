package com.antigravity.media.engine.download

import com.antigravity.media.core.network.AdaptiveBandwidthEstimator
import com.antigravity.media.domain.contract.BandwidthAdvisor
import com.antigravity.media.domain.contract.DownloadEngine
import com.antigravity.media.domain.contract.DownloadProgressUpdate
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.FailureType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class AdaptiveDownloadEngine(
    private val httpClient: OkHttpClient,
    private val bandwidthAdvisor: BandwidthAdvisor = AdaptiveBandwidthEstimator()
) : DownloadEngine {

    private val pausedFlags = ConcurrentHashMap<String, AtomicBoolean>()

    override fun download(task: DownloadTask): Flow<DownloadProgressUpdate> = flow {
        val paused = AtomicBoolean(false)
        pausedFlags[task.id] = paused

        emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.DOWNLOADING))

        val targetDir = File(task.targetDirectory)
        if (!targetDir.exists()) targetDir.mkdirs()

        val destinationFile = File(targetDir, task.targetFileName)
        val tempDestinationFile = File(targetDir, "${task.targetFileName}.downloading")

        var totalBytes = task.selectedFormat.sizeEstimateBytes

        // Step 1: Probe length via HTTP GET only if unknown
        if (totalBytes <= 0) {
            runCatching {
                val probeRequest = buildRequest(task, includeRange = false, startByte = -1, endByte = -1)
                httpClient.newCall(probeRequest).execute().use { response ->
                    if (response.isSuccessful || response.code == 206) {
                        val len = response.body?.contentLength() ?: -1L
                        if (len > 0) totalBytes = len
                    }
                }
            }
        }

        // Step 2: Resumable High-Speed Stream with 128KB Buffering & Rolling Moving Average Speed
        var streamSuccess = false

        val streamResult = runCatching {
            downloadSingleStream(
                task = task,
                tempFile = tempDestinationFile,
                totalBytes = totalBytes,
                paused = paused,
                onProgress = { current, total, speed ->
                    emit(
                        DownloadProgressUpdate.Progress(
                            taskId = task.id,
                            downloadedBytes = current,
                            totalBytes = total,
                            speedBytesPerSec = speed,
                            activeWorkers = 1
                        )
                    )
                }
            )
        }

        if (streamResult.isFailure) {
            val ex = streamResult.exceptionOrNull()
            if (ex is CancellationException) throw ex
        } else {
            streamSuccess = tempDestinationFile.exists() && tempDestinationFile.length() > 0
        }

        if (paused.get()) {
            emit(DownloadProgressUpdate.StateChanged(task.id, DownloadStatus.PAUSED))
            return@flow
        }

        if (streamSuccess) {
            if (destinationFile.exists()) destinationFile.delete()
            tempDestinationFile.renameTo(destinationFile)
            emit(DownloadProgressUpdate.Completed(task.id, destinationFile.absolutePath))
        } else {
            val errorCause = streamResult.exceptionOrNull()
            if (errorCause is CancellationException) throw errorCause
            emit(
                DownloadProgressUpdate.Failed(
                    task.id,
                    FailureType.GENERIC_FATAL,
                    errorCause ?: IllegalStateException("Download file was empty")
                )
            )
        }
    }.catch { throwable ->
        if (throwable is CancellationException) {
            throw throwable
        }
        emit(
            DownloadProgressUpdate.Failed(
                taskId = task.id,
                failureType = FailureType.NETWORK_TIMEOUT,
                error = throwable
            )
        )
    }.flowOn(Dispatchers.IO)

    override suspend fun pause(taskId: String): Boolean {
        pausedFlags[taskId]?.set(true)
        return true
    }

    override suspend fun resume(taskId: String): Boolean {
        pausedFlags[taskId]?.set(false)
        return true
    }

    override suspend fun cancel(taskId: String): Boolean {
        pausedFlags[taskId]?.set(true)
        return true
    }

    private fun buildRequest(task: DownloadTask, includeRange: Boolean, startByte: Long, endByte: Long): Request {
        val userAgent = task.selectedFormat.httpHeaders["User-Agent"]
            ?: "com.google.android.youtube/19.09.37 (Linux; U; Android 14; Mobile)"

        val builder = Request.Builder()
            .url(task.selectedFormat.url)
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")

        task.selectedFormat.httpHeaders.forEach { (k, v) ->
            if (!k.equals("User-Agent", ignoreCase = true) && !k.equals("Accept-Encoding", ignoreCase = true)) {
                builder.header(k, v)
            }
        }

        if (includeRange) {
            if (startByte >= 0 && endByte >= startByte) {
                builder.header("Range", "bytes=$startByte-$endByte")
            } else if (startByte >= 0) {
                builder.header("Range", "bytes=$startByte-")
            }
        }

        return builder.build()
    }

    private suspend fun downloadSingleStream(
        task: DownloadTask,
        tempFile: File,
        totalBytes: Long,
        paused: AtomicBoolean,
        onProgress: suspend (current: Long, total: Long, speed: Long) -> Unit
    ) {
        val maxRetries = 3
        var retryCount = 0
        var success = false
        var lastException: Throwable? = null

        val speedSamples = ArrayDeque<Pair<Long, Long>>()

        while (retryCount <= maxRetries && !success) {
            currentCoroutineContext().ensureActive()
            if (paused.get()) return

            if (retryCount > 0) {
                val backoffMs = (1000L * (1 shl (retryCount - 1))).coerceAtMost(8000L)
                delay(backoffMs)
            }

            val existingLength = if (tempFile.exists()) tempFile.length() else 0L

            var request = buildRequest(task, includeRange = existingLength > 0, startByte = existingLength, endByte = -1)
            var response: Response? = null

            val fetchResult = runCatching {
                response = httpClient.newCall(request).execute()
            }

            if (fetchResult.isFailure) {
                lastException = fetchResult.exceptionOrNull()
                if (lastException is CancellationException) throw lastException
                retryCount++
                continue
            }

            val res = response
            if (res != null && res.code == 416) {
                res.close()
                if (tempFile.exists()) tempFile.delete()
                request = buildRequest(task, includeRange = false, startByte = -1, endByte = -1)
                val retryFetch = runCatching { httpClient.newCall(request).execute() }
                if (retryFetch.isFailure) {
                    lastException = retryFetch.exceptionOrNull()
                    if (lastException is CancellationException) throw lastException
                    retryCount++
                    continue
                }
                response = retryFetch.getOrNull()
            }

            val activeResponse = response
            if (activeResponse == null || (!activeResponse.isSuccessful && activeResponse.code != 206)) {
                val code = activeResponse?.code ?: -1
                activeResponse?.close()
                lastException = IOException("Server returned HTTP $code")
                retryCount++
                continue
            }

            val body = activeResponse.body
            if (body == null) {
                activeResponse.close()
                lastException = IOException("Empty response body")
                retryCount++
                continue
            }

            val isResume = activeResponse.code == 206
            val append = isResume && tempFile.exists() && tempFile.length() > 0
            val streamLen = body.contentLength()
            val realTotal = if (streamLen > 0) {
                if (append) streamLen + tempFile.length() else streamLen
            } else totalBytes

            val buffer = ByteArray(128 * 1024)
            var read: Int
            var lastSampleTime = System.currentTimeMillis()

            val streamResult = runCatching {
                activeResponse.use {
                    body.byteStream().use { inputStream ->
                        BufferedOutputStream(FileOutputStream(tempFile, append), 128 * 1024).use { outputStream ->
                            while (inputStream.read(buffer).also { read = it } != -1) {
                                currentCoroutineContext().ensureActive()
                                if (paused.get()) break

                                outputStream.write(buffer, 0, read)
                                val current = tempFile.length() + read
                                val now = System.currentTimeMillis()

                                speedSamples.addLast(now to read.toLong())
                                while (speedSamples.isNotEmpty() && now - speedSamples.first().first > 2000) {
                                    speedSamples.removeFirst()
                                }

                                if (now - lastSampleTime >= 300) {
                                    val totalBytesWindow = speedSamples.sumOf { it.second }
                                    val windowTimeMs = if (speedSamples.size > 1) {
                                        (now - speedSamples.first().first).coerceAtLeast(500L)
                                    } else 1000L

                                    val speed = (totalBytesWindow * 1000L) / windowTimeMs
                                    onProgress(current, realTotal, speed)
                                    lastSampleTime = now
                                }

                                if (realTotal > 0 && current >= realTotal) {
                                    outputStream.flush()
                                    break
                                }
                            }
                            outputStream.flush()
                        }
                    }
                }
            }

            if (streamResult.isSuccess && !paused.get()) {
                success = true
                val finalCurrent = tempFile.length()
                onProgress(finalCurrent, realTotal, 0L)
            } else {
                lastException = streamResult.exceptionOrNull()
                if (lastException is CancellationException) throw lastException
                retryCount++
            }
        }

        if (!success) {
            val cause = lastException ?: IOException("Failed to download after $maxRetries retries")
            throw cause
        }
    }
}
