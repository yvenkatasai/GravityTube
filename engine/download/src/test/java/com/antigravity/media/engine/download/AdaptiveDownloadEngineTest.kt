package com.antigravity.media.engine.download

import com.antigravity.media.domain.contract.DownloadProgressUpdate
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.StreamFormat
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AdaptiveDownloadEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var engine: AdaptiveDownloadEngine

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        engine = AdaptiveDownloadEngine(OkHttpClient())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `downloads direct stream and emits progress states`() = runBlocking {
        val payload = "Simulated media stream bytes content for verification"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Length", payload.length.toString())
                .setBody(payload)
        )

        val targetDir = tempFolder.newFolder("downloads")
        val streamUrl = server.url("/video.mp4").toString()

        val task = DownloadTask(
            id = "test-task-1",
            originalUrl = streamUrl,
            selectedFormat = StreamFormat(
                formatId = "f1",
                container = "mp4",
                url = streamUrl,
                sizeEstimateBytes = payload.length.toLong()
            ),
            metadata = MediaMetadata(title = "Test Video"),
            targetDirectory = targetDir.absolutePath,
            targetFileName = "output.mp4"
        )

        val updates = engine.download(task).toList()

        assertThat(updates).isNotEmpty()
        val completed = updates.filterIsInstance<DownloadProgressUpdate.Completed>().firstOrNull()
        assertThat(completed).isNotNull()
        assertThat(completed?.taskId).isEqualTo("test-task-1")

        val resultFile = File(targetDir, "output.mp4")
        assertThat(resultFile.exists()).isTrue()
        assertThat(resultFile.readText()).isEqualTo(payload)
    }
}
