package com.antigravity.media.core.security

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalMediaVaultManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val vaultManager = LocalMediaVaultManager()

    @Test
    fun `encrypts and decrypts media files with AES-GCM preserving contents`() = runBlocking {
        val originalFile = tempFolder.newFile("plain_video.mp4")
        val testPayload = "Confidential media content 1234567890".toByteArray()
        originalFile.writeBytes(testPayload)

        val encryptedVaultFile = tempFolder.newFile("video.vault")
        val decryptedFile = tempFolder.newFile("restored_video.mp4")

        // Encrypt
        val encryptResult = vaultManager.encryptFile(originalFile, encryptedVaultFile)
        assertThat(encryptResult.isSuccess).isTrue()
        assertThat(encryptedVaultFile.length()).isGreaterThan(0L)
        assertThat(encryptedVaultFile.readBytes()).isNotEqualTo(testPayload)

        // Decrypt
        val decryptResult = vaultManager.decryptFile(encryptedVaultFile, decryptedFile)
        assertThat(decryptResult.isSuccess).isTrue()
        assertThat(decryptedFile.readBytes()).isEqualTo(testPayload)
    }
}
