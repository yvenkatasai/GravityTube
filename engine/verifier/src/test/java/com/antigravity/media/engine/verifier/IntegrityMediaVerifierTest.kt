package com.antigravity.media.engine.verifier

import com.antigravity.media.core.security.CryptographicValidator
import com.antigravity.media.domain.model.DownloadChunk
import com.antigravity.media.domain.model.VerificationResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class IntegrityMediaVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val verifier = IntegrityMediaVerifier()

    @Test
    fun `detects empty or truncated files`() = runBlocking {
        val emptyFile = tempFolder.newFile("empty.mp4")
        val result = verifier.verifyIntegrity(emptyFile, expectedBytes = 1000L, expectedMimeType = "video/mp4")
        assertThat(result).isInstanceOf(VerificationResult.FileSizeMismatch::class.java)
    }

    @Test
    fun `verifies valid MP4 container ftyp header`() = runBlocking {
        val validMp4 = tempFolder.newFile("valid.mp4")
        FileOutputStream(validMp4).use { fos ->
            // Write standard MP4 box header: size (4 bytes) + "ftyp" (4 bytes) + major brand (4 bytes) + padding
            val header = byteArrayOf(0, 0, 0, 20, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)
            fos.write(header)
            fos.write(ByteArray(100))
        }

        val result = verifier.verifyIntegrity(validMp4, expectedBytes = 112L, expectedMimeType = "video/mp4")
        assertThat(result).isEqualTo(VerificationResult.Success)
    }

    @Test
    fun `verifies chunk checksum integrity`() = runBlocking {
        val chunkFile = tempFolder.newFile("chunk.tmp")
        val content = "media_chunk_payload_stream".toByteArray()
        chunkFile.writeBytes(content)
        val expectedHash = CryptographicValidator.computeSha256(content)

        val chunk = DownloadChunk(
            chunkId = "c1",
            taskId = "t1",
            chunkIndex = 0,
            startByte = 0,
            endByte = content.size.toLong() - 1,
            currentByte = content.size.toLong(),
            tempFilePath = chunkFile.absolutePath,
            sha256Checksum = expectedHash
        )

        val valid = verifier.verifyChunk(chunk)
        assertThat(valid).isTrue()
    }
}
