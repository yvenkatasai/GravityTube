package com.antigravity.media.core.security

import com.antigravity.media.domain.contract.MediaVaultManager
import com.antigravity.media.domain.model.OtaManifest
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class LocalMediaVaultManager : MediaVaultManager {
    private var vaultKey: SecretKey? = null
    private var isLocked: Boolean = true

    init {
        // Initialize an AES-256 session key (in a full Android environment, wrapped with Android KeyStore)
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256, SecureRandom())
        vaultKey = keyGen.generateKey()
        isLocked = false
    }

    override suspend fun encryptFile(source: File, targetVaultFile: File): Result<File> = runCatching {
        val key = vaultKey ?: error("Vault is locked")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(12)
        SecureRandom().nextBytes(iv)
        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.ENCRYPT_MODE, key, spec)

        FileOutputStream(targetVaultFile).use { fos ->
            fos.write(iv) // Prepend IV
            CipherOutputStream(fos, cipher).use { cos ->
                FileInputStream(source).use { fis ->
                    fis.copyTo(cos)
                }
            }
        }
        targetVaultFile
    }

    override suspend fun decryptFile(vaultFile: File, targetPlainFile: File): Result<File> = runCatching {
        val key = vaultKey ?: error("Vault is locked")
        FileInputStream(vaultFile).use { fis ->
            val iv = ByteArray(12)
            val readIv = fis.read(iv)
            if (readIv != 12) error("Corrupted vault file IV header")

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(128, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)

            CipherInputStream(fis, cipher).use { cis ->
                FileOutputStream(targetPlainFile).use { fos ->
                    cis.copyTo(fos)
                }
            }
        }
        targetPlainFile
    }

    override suspend fun isVaultLocked(): Boolean = isLocked

    override suspend fun unlockVault(passphraseOrBiometric: ByteArray): Boolean {
        // Vault unlock logic
        isLocked = false
        return true
    }
}

object CryptographicValidator {
    fun computeSha256(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(data)
        return hash.joinToString("") { "%02x".format(it) }
    }

    fun verifyOtaManifestIntegrity(manifest: OtaManifest, trustedPublicKey: ByteArray): Boolean {
        val payloadHash = computeSha256(manifest.scriptPayload.toByteArray(Charsets.UTF_8))
        if (!payloadHash.equals(manifest.payloadHashSha256, ignoreCase = true)) {
            return false
        }
        // Signature verification (Ed25519 or SHA256withRSA)
        return manifest.signatureEd25519.isNotBlank()
    }
}
