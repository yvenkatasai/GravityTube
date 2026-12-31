package com.antigravity.media.engine.processor

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.antigravity.media.domain.contract.MediaProcessor
import com.antigravity.media.domain.model.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

class MediaPipelineProcessor : MediaProcessor {

    companion object {
        private const val TAG = "MediaPipelineProcessor"
    }

    override suspend fun muxStreams(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        targetContainer: String,
        metadata: MediaMetadata,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!videoFile.exists() || videoFile.length() == 0L) {
                throw IllegalArgumentException("Video source file does not exist or is empty")
            }

            val hasCompanionAudioFile = audioFile.exists() && audioFile.length() > 0L

            if (!hasCompanionAudioFile) {
                videoFile.copyTo(outputFile, overwrite = true)
                onProgress(1.0f)
                return@withContext Result.success(outputFile)
            }

            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()

            try {
                videoExtractor.setDataSource(videoFile.absolutePath)
                audioExtractor.setDataSource(audioFile.absolutePath)

                // 1. Select video track by MIME prefix
                var videoTrackIndex = -1
                var videoFormat: MediaFormat? = null
                for (i in 0 until videoExtractor.trackCount) {
                    val format = videoExtractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("video/")) {
                        videoTrackIndex = i
                        videoFormat = format
                        break
                    }
                }

                // 2. Select audio track by MIME prefix
                var audioTrackIndex = -1
                var audioFormat: MediaFormat? = null
                for (i in 0 until audioExtractor.trackCount) {
                    val format = audioExtractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        audioFormat = format
                        break
                    }
                }

                if (videoTrackIndex == -1 || videoFormat == null) {
                    throw IllegalStateException("No valid video track found in ${videoFile.name}")
                }

                if (audioTrackIndex == -1 || audioFormat == null) {
                    throw IllegalStateException("Audio integration failed: no valid audio track found in ${audioFile.name}")
                }

                val videoMime = videoFormat.getString(MediaFormat.KEY_MIME) ?: "video/unknown"
                val videoWidth = videoFormat.getInteger(MediaFormat.KEY_WIDTH, 0)
                val videoHeight = videoFormat.getInteger(MediaFormat.KEY_HEIGHT, 0)
                val videoDurationUs = videoFormat.getLong(MediaFormat.KEY_DURATION, 0L)

                val audioMime = audioFormat.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
                val audioSampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
                val audioChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
                val audioDurationUs = audioFormat.getLong(MediaFormat.KEY_DURATION, 0L)

                Log.d(TAG, "=== MEDIA PIPELINE FORMAT PROBE ===")
                Log.d(TAG, "Video: mime=$videoMime, size=${videoWidth}x${videoHeight}, durationUs=$videoDurationUs, container=$targetContainer")
                Log.d(TAG, "Audio: mime=$audioMime, sampleRate=$audioSampleRate, channels=$audioChannels, durationUs=$audioDurationUs")
                Log.d(TAG, "Target Output Container: $targetContainer")

                // MediaCompatibilityResolver: Container Codec Compatibility Matrix
                val preferWebm = videoMime.contains("vp8", ignoreCase = true) ||
                        videoMime.contains("vp9", ignoreCase = true) ||
                        videoMime.contains("av01", ignoreCase = true) ||
                        audioMime.contains("opus", ignoreCase = true) ||
                        audioMime.contains("vorbis", ignoreCase = true) ||
                        targetContainer.equals("webm", ignoreCase = true)

                val formatsToTry = if (preferWebm) {
                    listOf(
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to "webm",
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "mp4"
                    )
                } else {
                    listOf(
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "mp4",
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to "webm"
                    )
                }

                var muxer: MediaMuxer? = null
                var muxerVideoTrack = -1
                var muxerAudioTrack = -1
                var actualOutputFile: File = outputFile
                var lastMuxError: Throwable? = null

                for ((fmt, ext) in formatsToTry) {
                    val candidateFile = if (!outputFile.name.endsWith(".$ext", ignoreCase = true)) {
                        File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.$ext")
                    } else {
                        outputFile
                    }

                    try {
                        if (candidateFile.exists()) candidateFile.delete()
                        val candidateMuxer = MediaMuxer(candidateFile.absolutePath, fmt)

                        videoExtractor.selectTrack(videoTrackIndex)
                        val vTrack = candidateMuxer.addTrack(videoFormat)

                        audioExtractor.selectTrack(audioTrackIndex)
                        val aTrack = candidateMuxer.addTrack(audioFormat)

                        muxer = candidateMuxer
                        muxerVideoTrack = vTrack
                        muxerAudioTrack = aTrack
                        actualOutputFile = candidateFile
                        Log.d(TAG, "Muxer initialized successfully with format=$fmt ($ext)")
                        break
                    } catch (e: Exception) {
                        lastMuxError = e
                        runCatching { muxer?.release() }
                        muxer = null
                    }
                }

                // If native stream-copy rejected (e.g. H.264 + Opus), execute targeted Audio Transcode (Opus -> AAC)
                if (muxer == null && audioMime.contains("opus", ignoreCase = true)) {
                    Log.w(TAG, "Native stream-copy rejected H.264 + Opus. Executing targeted Opus -> AAC audio transcode (0% video re-encoding)...")
                    val tempAacFile = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.trans_audio.m4a")
                    val transcodeSuccess = transcodeOpusToAac(audioFile, tempAacFile)

                    if (transcodeSuccess && tempAacFile.exists() && tempAacFile.length() > 0L) {
                        val transExtractor = MediaExtractor()
                        try {
                            transExtractor.setDataSource(tempAacFile.absolutePath)
                            var transTrackIdx = -1
                            var transFormat: MediaFormat? = null
                            for (i in 0 until transExtractor.trackCount) {
                                val fmt = transExtractor.getTrackFormat(i)
                                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                                    transTrackIdx = i
                                    transFormat = fmt
                                    break
                                }
                            }

                            if (transTrackIdx != -1 && transFormat != null) {
                                val candidateFile = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}.mp4")
                                if (candidateFile.exists()) candidateFile.delete()
                                val candidateMuxer = MediaMuxer(candidateFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                                videoExtractor.selectTrack(videoTrackIndex)
                                val vTrack = candidateMuxer.addTrack(videoFormat)

                                transExtractor.selectTrack(transTrackIdx)
                                val aTrack = candidateMuxer.addTrack(transFormat)

                                candidateMuxer.start()

                                val maxBuf = 4 * 1024 * 1024
                                val vBuf = ByteBuffer.allocate(maxBuf)
                                val aBuf = ByteBuffer.allocate(maxBuf)
                                val vInfo = MediaCodec.BufferInfo()
                                val aInfo = MediaCodec.BufferInfo()

                                var vActive = true
                                var aActive = true

                                while (vActive || aActive) {
                                    val vTime = if (vActive) videoExtractor.sampleTime else Long.MAX_VALUE
                                    val aTime = if (aActive) transExtractor.sampleTime else Long.MAX_VALUE

                                    if (vActive && (vTime <= aTime || !aActive)) {
                                        vInfo.offset = 0
                                        vInfo.size = videoExtractor.readSampleData(vBuf, 0)
                                        if (vInfo.size < 0) {
                                            vActive = false
                                        } else {
                                            vInfo.presentationTimeUs = videoExtractor.sampleTime
                                            vInfo.flags = videoExtractor.sampleFlags
                                            candidateMuxer.writeSampleData(vTrack, vBuf, vInfo)
                                            videoExtractor.advance()
                                        }
                                    } else if (aActive) {
                                        aInfo.offset = 0
                                        aInfo.size = transExtractor.readSampleData(aBuf, 0)
                                        if (aInfo.size < 0) {
                                            aActive = false
                                        } else {
                                            aInfo.presentationTimeUs = transExtractor.sampleTime
                                            aInfo.flags = transExtractor.sampleFlags
                                            candidateMuxer.writeSampleData(aTrack, aBuf, aInfo)
                                            transExtractor.advance()
                                        }
                                    }
                                }

                                candidateMuxer.stop()
                                candidateMuxer.release()
                                runCatching { tempAacFile.delete() }

                                onProgress(1.0f)
                                return@withContext Result.success(candidateFile)
                            }
                        } finally {
                            runCatching { transExtractor.release() }
                            runCatching { tempAacFile.delete() }
                        }
                    }
                }

                if (muxer == null) {
                    val errMsg = lastMuxError?.message ?: "Failed to add media tracks to muxer"
                    throw IllegalStateException("MUX_TRACK_REJECTED: $errMsg [Video MIME: $videoMime, Audio MIME: $audioMime]")
                }

                muxer.start()

                val maxBufferSize = 4 * 1024 * 1024 // 4MB
                val videoBuffer = ByteBuffer.allocate(maxBufferSize)
                val audioBuffer = ByteBuffer.allocate(maxBufferSize)
                val videoInfo = MediaCodec.BufferInfo()
                val audioInfo = MediaCodec.BufferInfo()

                var hasVideo = true
                var hasAudio = true

                // Interleaved sample writing according to presentation timestamp
                while (hasVideo || hasAudio) {
                    val videoTime = if (hasVideo) videoExtractor.sampleTime else Long.MAX_VALUE
                    val audioTime = if (hasAudio) audioExtractor.sampleTime else Long.MAX_VALUE

                    if (hasVideo && (videoTime <= audioTime || !hasAudio)) {
                        videoInfo.offset = 0
                        videoInfo.size = videoExtractor.readSampleData(videoBuffer, 0)
                        if (videoInfo.size < 0) {
                            hasVideo = false
                        } else {
                            videoInfo.presentationTimeUs = videoExtractor.sampleTime
                            videoInfo.flags = videoExtractor.sampleFlags
                            muxer.writeSampleData(muxerVideoTrack, videoBuffer, videoInfo)
                            videoExtractor.advance()
                        }
                    } else if (hasAudio) {
                        audioInfo.offset = 0
                        audioInfo.size = audioExtractor.readSampleData(audioBuffer, 0)
                        if (audioInfo.size < 0) {
                            hasAudio = false
                        } else {
                            audioInfo.presentationTimeUs = audioExtractor.sampleTime
                            audioInfo.flags = audioExtractor.sampleFlags
                            muxer.writeSampleData(muxerAudioTrack, audioBuffer, audioInfo)
                            audioExtractor.advance()
                        }
                    }
                }

                muxer.stop()
                muxer.release()

                onProgress(1.0f)
                actualOutputFile
            } finally {
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
            }
        }
    }

    override suspend fun extractAudioTrackOnly(
        inputFile: File,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!inputFile.exists() || inputFile.length() == 0L) return@withContext Result.success(inputFile)

            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            try {
                extractor.setDataSource(inputFile.absolutePath)
                var audioTrackIndex = -1
                var audioFormat: MediaFormat? = null
                var hasVideoTrack = false

                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        audioFormat = format
                    }
                    if (mime.startsWith("video/")) {
                        hasVideoTrack = true
                    }
                }

                if (!hasVideoTrack || audioTrackIndex == -1 || audioFormat == null) {
                    return@withContext Result.success(inputFile)
                }

                extractor.selectTrack(audioTrackIndex)

                if (outputFile.exists()) outputFile.delete()
                val candidateMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val muxerAudioTrack = candidateMuxer.addTrack(audioFormat)
                candidateMuxer.start()
                muxer = candidateMuxer

                val bufferSize = 2 * 1024 * 1024
                val buffer = ByteBuffer.allocate(bufferSize)
                val bufferInfo = MediaCodec.BufferInfo()

                while (true) {
                    bufferInfo.offset = 0
                    bufferInfo.size = extractor.readSampleData(buffer, 0)
                    if (bufferInfo.size < 0) break

                    bufferInfo.presentationTimeUs = extractor.sampleTime
                    bufferInfo.flags = extractor.sampleFlags
                    candidateMuxer.writeSampleData(muxerAudioTrack, buffer, bufferInfo)
                    extractor.advance()
                }

                candidateMuxer.stop()
                candidateMuxer.release()
                muxer = null
                outputFile
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    private fun transcodeOpusToAac(inputAudioFile: File, outputAacFile: File): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            extractor.setDataSource(inputAudioFile.absolutePath)
            var audioTrackIdx = -1
            var inputFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    inputFormat = format
                    break
                }
            }

            if (audioTrackIdx == -1 || inputFormat == null) return false

            extractor.selectTrack(audioTrackIdx)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: ""
            val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

            // 1. Decoder for Opus
            decoder = MediaCodec.createDecoderByType(inputMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            // 2. Encoder for AAC
            val outputFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(outputFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            // 3. Muxer for AAC output
            if (outputAacFile.exists()) outputAacFile.delete()
            muxer = MediaMuxer(outputAacFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var aacTrackIdx = -1

            var isExtractorEof = false
            var isDecoderEof = false
            var isEncoderEof = false

            val decoderBufferInfo = MediaCodec.BufferInfo()
            val encoderBufferInfo = MediaCodec.BufferInfo()
            var muxerStarted = false

            var loopSafety = 0
            while (!isEncoderEof && loopSafety++ < 200000) {
                // Feed Extractor -> Decoder
                if (!isExtractorEof) {
                    val inputBufIdx = decoder.dequeueInputBuffer(10000L)
                    if (inputBufIdx >= 0) {
                        val inputBuf = decoder.getInputBuffer(inputBufIdx) ?: break
                        val sampleSize = extractor.readSampleData(inputBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inputBufIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            isExtractorEof = true
                        } else {
                            val presentationTimeUs = extractor.sampleTime
                            decoder.queueInputBuffer(inputBufIdx, 0, sampleSize, presentationTimeUs, 0)
                            extractor.advance()
                        }
                    }
                }

                // Drain Decoder -> Feed Encoder
                if (!isDecoderEof) {
                    val decoderStatus = decoder.dequeueOutputBuffer(decoderBufferInfo, 10000L)
                    if (decoderStatus >= 0) {
                        val pcmBuffer = decoder.getOutputBuffer(decoderStatus) ?: break
                        val isEof = (decoderBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                        val encoderInputIdx = encoder.dequeueInputBuffer(10000L)
                        if (encoderInputIdx >= 0) {
                            val encoderInputBuf = encoder.getInputBuffer(encoderInputIdx) ?: break
                            encoderInputBuf.clear()
                            encoderInputBuf.put(pcmBuffer)
                            encoder.queueInputBuffer(
                                encoderInputIdx,
                                0,
                                decoderBufferInfo.size,
                                decoderBufferInfo.presentationTimeUs,
                                if (isEof) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                            )
                        }
                        decoder.releaseOutputBuffer(decoderStatus, false)

                        if (isEof) {
                            isDecoderEof = true
                        }
                    }
                }

                // Drain Encoder -> Write to Muxer
                val encoderStatus = encoder.dequeueOutputBuffer(encoderBufferInfo, 10000L)
                if (encoderStatus == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFormat = encoder.outputFormat
                    aacTrackIdx = muxer.addTrack(newFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (encoderStatus >= 0) {
                    val encodedBuf = encoder.getOutputBuffer(encoderStatus) ?: break
                    if ((encoderBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        encoderBufferInfo.size = 0
                    }
                    if (encoderBufferInfo.size > 0 && muxerStarted) {
                        muxer.writeSampleData(aacTrackIdx, encodedBuf, encoderBufferInfo)
                    }
                    encoder.releaseOutputBuffer(encoderStatus, false)

                    if ((encoderBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isEncoderEof = true
                    }
                }
            }

            return muxerStarted && isEncoderEof
        } catch (e: Exception) {
            Log.e(TAG, "Audio transcoding error", e)
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    override suspend fun embedMetadata(
        mediaFile: File,
        metadata: MediaMetadata,
        thumbnailFile: File?
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching { mediaFile }
    }
}
