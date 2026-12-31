package com.antigravity.media.domain.usecase

import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.StreamFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SmartFormatSelectionUseCaseTest {

    private val useCase = SmartFormatSelectionUseCase()

    @Test
    fun `recommends highest quality compatible mp4 format`() {
        val formats = listOf(
            StreamFormat(formatId = "1", container = "webm", url = "http://test.com/1", height = 1080, fps = 30, vcodec = "vp9"),
            StreamFormat(formatId = "2", container = "mp4", url = "http://test.com/2", height = 1080, fps = 60, vcodec = "avc1"),
            StreamFormat(formatId = "3", container = "mp4", url = "http://test.com/3", height = 720, fps = 30, vcodec = "avc1")
        )
        val manifest = MediaManifest(
            originalUrl = "http://test.com",
            platformKey = "test",
            extractorVersion = "1.0",
            metadata = MediaMetadata(title = "Test Video"),
            availableFormats = formats
        )

        val selected = useCase(manifest)
        assertThat(selected).isNotNull()
        assertThat(selected?.formatId).isEqualTo("2")
        assertThat(selected?.height).isEqualTo(1080)
        assertThat(selected?.fps).isEqualTo(60)
    }

    @Test
    fun `selects highest bitrate audio when preferAudioOnly is true`() {
        val formats = listOf(
            StreamFormat(formatId = "a1", container = "m4a", url = "http://test.com/a1", bitrate = 128000, isAudioOnly = true),
            StreamFormat(formatId = "a2", container = "m4a", url = "http://test.com/a2", bitrate = 320000, isAudioOnly = true),
            StreamFormat(formatId = "v1", container = "mp4", url = "http://test.com/v1", height = 1080, bitrate = 2500000)
        )
        val manifest = MediaManifest(
            originalUrl = "http://test.com",
            platformKey = "test",
            extractorVersion = "1.0",
            metadata = MediaMetadata(title = "Test Song"),
            availableFormats = formats
        )

        val selected = useCase(manifest, preferAudioOnly = true)
        assertThat(selected).isNotNull()
        assertThat(selected?.formatId).isEqualTo("a2")
        assertThat(selected?.bitrate).isEqualTo(320000L)
    }
}
