package com.antigravity.media.engine.verifier

import android.media.MediaExtractor
import android.media.MediaFormat
import com.antigravity.media.core.security.CryptographicValidator
import com.antigravity.media.domain.contract.MediaVerifier
import com.antigravity.media.domain.model.DownloadChunk
import com.antigravity.media.domain.model.VerificationResult
import java.io.File
import java.io.FileInputStream

private enum class DetectedContainer {
    MP4, MKV_WEBM, MP3, M4A_AAC, FLAC, OGG, WAV, MPEG_TS, UNKNOWN
}

class IntegrityMediaVerifier : MediaVerifier {

    override suspend fun verifyIntegrity(
        file: File,
        expectedBytes: Long,
        expectedMimeType: String,
        expectedSha256: String?
    ): VerificationResult {
        // 1. Existence & size guard
        if (!file.exists() || file.length() == 0L) {
            return VerificationResult.FileSizeMismatch(expected = expectedBytes, actual = 0L)
        }
        if (expectedBytes > 0 && file.length() < expectedBytes) {
            return VerificationResult.FileSizeMismatch(expected = expectedBytes, actual = file.length())
        }

        // 2. Read first 12 bytes for magic detection
        val header = ByteArray(12)
        val readBytes = FileInputStream(file).use { it.read(header) }
        if (readBytes < 4) {
            return VerificationResult.ContainerCorrupt("File header is truncated or empty (${file.length()} bytes)")
        }

        val detected = detectContainer(header)

        // 3. Reject HTML/JSON error responses
        if (detected == DetectedContainer.UNKNOWN) {
            val headerText = header.decodeToString()
            if (headerText.startsWith("<!") || headerText.startsWith("<h") ||
                headerText.startsWith("HTTP") || headerText.startsWith("{\"")
            ) {
                return VerificationResult.ContainerCorrupt(
                    "Downloaded content is not a valid media file (looks like HTML/JSON)."
                )
            }
        }

        // 4. Track inspection via MediaExtractor for Video Containers
        if (detected == DetectedContainer.MP4 || detected == DetectedContainer.MKV_WEBM) {
            runCatching {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    var hasVideoTrack = false
                    var hasAudioTrack = false

                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                        if (mime.startsWith("video/")) hasVideoTrack = true
                        if (mime.startsWith("audio/")) hasAudioTrack = true
                    }

                    val isExplicitAudio = expectedMimeType.contains("audio", ignoreCase = true) ||
                            expectedMimeType.equals("m4a", ignoreCase = true) ||
                            expectedMimeType.equals("mp3", ignoreCase = true) ||
                            expectedMimeType.equals("opus", ignoreCase = true) ||
                            expectedMimeType.equals("ogg", ignoreCase = true) ||
                            expectedMimeType.equals("flac", ignoreCase = true) ||
                            expectedMimeType.equals("wav", ignoreCase = true)

                    val isVideoExpected = expectedMimeType.contains("video", ignoreCase = true) ||
                            (!isExplicitAudio && (detected == DetectedContainer.MP4 || detected == DetectedContainer.MKV_WEBM))

                    if (isVideoExpected && !hasVideoTrack) {
                        if (hasAudioTrack && isExplicitAudio) {
                            // Valid audio-only stream in MP4/WEBM container
                        } else {
                            return VerificationResult.ContainerCorrupt("Final video container does not contain a valid video track")
                        }
                    }

                    if (isVideoExpected && expectedMimeType.contains("combined", ignoreCase = true) && !hasAudioTrack) {
                        return VerificationResult.ContainerCorrupt("Final video container does not contain a valid audio track")
                    }
                } finally {
                    extractor.release()
                }
            }
        }

        // 5. Optional SHA-256 checksum
        if (expectedSha256 != null) {
            val actualHash = CryptographicValidator.computeSha256(file.readBytes())
            if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
                return VerificationResult.ContainerCorrupt(
                    "Checksum mismatch — expected: $expectedSha256, actual: $actualHash"
                )
            }
        }

        return VerificationResult.Success
    }

    override suspend fun verifyChunk(chunk: DownloadChunk): Boolean {
        val chunkFile = File(chunk.tempFilePath)
        if (!chunkFile.exists()) return false

        val expectedSize = chunk.endByte - chunk.startByte + 1
        if (chunkFile.length() != expectedSize) return false

        if (chunk.sha256Checksum != null) {
            val actualHash = CryptographicValidator.computeSha256(chunkFile.readBytes())
            return actualHash.equals(chunk.sha256Checksum, ignoreCase = true)
        }

        return true
    }

    private fun detectContainer(header: ByteArray): DetectedContainer {
        if (header.size < 4) return DetectedContainer.UNKNOWN

        // MP4 magic: ftyp at bytes 4..7
        if (header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) {
            val subType = header.sliceArray(8..11).decodeToString()
            if (subType.startsWith("M4A") || subType.startsWith("m4a")) {
                return DetectedContainer.M4A_AAC
            }
            return DetectedContainer.MP4
        }

        // MKV / WebM magic: 0x1A 0x45 0xDF 0xA3
        if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
        ) {
            return DetectedContainer.MKV_WEBM
        }

        // MP3 magic: ID3 tag or 0xFF 0xFB / 0xFF 0xF3 / 0xFF 0xF2
        if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
            return DetectedContainer.MP3
        }
        if (header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0) {
            return DetectedContainer.MP3
        }

        // FLAC magic: fLaC
        if (header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        ) {
            return DetectedContainer.FLAC
        }

        // OGG magic: OggS
        if (header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
        ) {
            return DetectedContainer.OGG
        }

        // WAV magic: RIFF ... WAVE
        if (header.size >= 12 && header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() && header[11] == 'E'.code.toByte()
        ) {
            return DetectedContainer.WAV
        }

        return DetectedContainer.UNKNOWN
    }
}
