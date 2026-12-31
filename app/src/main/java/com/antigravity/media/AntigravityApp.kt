package com.antigravity.media

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.antigravity.media.core.database.AppDatabase
import com.antigravity.media.core.media.AndroidMediaStorePublisher
import com.antigravity.media.core.network.HttpClientFactory
import com.antigravity.media.core.security.LocalMediaVaultManager
import com.antigravity.media.domain.contract.ComponentRegistry
import com.antigravity.media.domain.contract.DownloadEngine
import com.antigravity.media.domain.contract.MediaLibraryPublisher
import com.antigravity.media.domain.contract.MediaProcessor
import com.antigravity.media.domain.contract.MediaVaultManager
import com.antigravity.media.domain.contract.MediaVerifier
import com.antigravity.media.domain.usecase.IngestUrlUseCase
import com.antigravity.media.domain.usecase.OrchestrateAcquisitionUseCase
import com.antigravity.media.domain.usecase.SmartFormatSelectionUseCase
import com.antigravity.media.engine.download.AdaptiveDownloadEngine
import com.antigravity.media.engine.processor.MediaPipelineProcessor
import com.antigravity.media.engine.resolver.DefaultComponentRegistry
import com.antigravity.media.engine.resolver.YouTubeResolver
import com.antigravity.media.engine.verifier.IntegrityMediaVerifier
import com.antigravity.media.feature.acquisition.AcquisitionViewModel
import com.antigravity.media.feature.library.LibraryViewModel

class AntigravityApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var componentRegistry: ComponentRegistry
        private set

    lateinit var downloadEngine: DownloadEngine
        private set

    lateinit var mediaProcessor: MediaProcessor
        private set

    lateinit var mediaVerifier: MediaVerifier
        private set

    lateinit var mediaVaultManager: MediaVaultManager
        private set

    lateinit var mediaPublisher: MediaLibraryPublisher
        private set

    lateinit var ingestUrlUseCase: IngestUrlUseCase
        private set

    lateinit var smartFormatSelectionUseCase: SmartFormatSelectionUseCase
        private set

    lateinit var orchestrateAcquisitionUseCase: OrchestrateAcquisitionUseCase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        createNotificationChannels()

        // Core Infrastructure initialization
        database = AppDatabase.create(this)
        val httpClient = HttpClientFactory.createDefault()
        val localVault = LocalMediaVaultManager()
        mediaVaultManager = localVault
        mediaPublisher = AndroidMediaStorePublisher(this)

        // Initialize YouTube extractor (once, before any URL is resolved)
        YouTubeResolver.init(httpClient)

        componentRegistry = DefaultComponentRegistry(httpClient)
        downloadEngine = AdaptiveDownloadEngine(httpClient)
        mediaProcessor = MediaPipelineProcessor()
        mediaVerifier = IntegrityMediaVerifier()

        ingestUrlUseCase = IngestUrlUseCase(componentRegistry)
        smartFormatSelectionUseCase = SmartFormatSelectionUseCase()
        orchestrateAcquisitionUseCase = OrchestrateAcquisitionUseCase(
            downloadEngine = downloadEngine,
            mediaProcessor = mediaProcessor,
            mediaVerifier = mediaVerifier,
            mediaVaultManager = mediaVaultManager,
            mediaLibraryPublisher = mediaPublisher
        )
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_DOWNLOAD_SERVICE,
                "Media Acquisition Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time progress of media downloads"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_DOWNLOAD_SERVICE = "channel_download_service"
        lateinit var instance: AntigravityApp
            private set
    }
}
