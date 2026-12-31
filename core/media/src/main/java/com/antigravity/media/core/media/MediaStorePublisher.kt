package com.antigravity.media.core.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.antigravity.media.domain.contract.MediaLibraryPublisher
import com.antigravity.media.domain.model.MediaMetadata
import java.io.File
import java.io.FileInputStream

class AndroidMediaStorePublisher(
    private val context: Context
) : MediaLibraryPublisher {

    override suspend fun publishToPublicMediaStore(
        sourceFile: File,
        metadata: MediaMetadata,
        mimeType: String
    ): Result<String> = runCatching {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            error("Source media file does not exist or is 0 bytes: ${sourceFile.absolutePath}")
        }

        val ext = sourceFile.extension.lowercase()
        val isAudioExplicit = mimeType.startsWith("audio", ignoreCase = true) || ext in setOf("m4a", "mp3", "flac", "wav", "ogg", "opus")
        val isVideo = !isAudioExplicit && (ext in setOf("mp4", "webm", "mkv", "mov", "avi", "3gp") || mimeType.startsWith("video", ignoreCase = true))

        val resolvedMime = when (ext) {
            "mp4" -> if (isVideo) "video/mp4" else "audio/mp4"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "webm" -> if (isVideo) "video/webm" else "audio/webm"
            "mkv" -> "video/x-matroska"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            else -> if (isVideo) "video/mp4" else "audio/mpeg"
        }

        val collection: Uri = if (isVideo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
        }

        val relativeSubDir = if (isVideo) "${Environment.DIRECTORY_MOVIES}/GravityTube" else "${Environment.DIRECTORY_MUSIC}/GravityTube"

        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.MediaColumns.TITLE, metadata.title)
            put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeSubDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val itemUri = context.contentResolver.insert(collection, contentValues)
            ?: error("Failed to insert MediaStore record for ${sourceFile.name}")

        try {
            context.contentResolver.openOutputStream(itemUri, "w")?.use { outputStream ->
                FileInputStream(sourceFile).use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
                outputStream.flush()
            } ?: error("Failed to open MediaStore output stream for $itemUri")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updateValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                context.contentResolver.update(itemUri, updateValues, null, null)
            }

            MediaScannerConnection.scanFile(
                context,
                arrayOf(sourceFile.absolutePath),
                arrayOf(resolvedMime)
            ) { _, _ -> }

            itemUri.toString()

        } catch (e: Exception) {
            // Transactional Cleanup: Delete incomplete MediaStore entry if writing failed
            runCatching { context.contentResolver.delete(itemUri, null, null) }
            throw e
        }
    }
}
