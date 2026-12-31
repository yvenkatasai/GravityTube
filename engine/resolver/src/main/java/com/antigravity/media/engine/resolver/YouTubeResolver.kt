package com.antigravity.media.engine.resolver

import com.antigravity.media.domain.contract.MediaResolver
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.StreamFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.concurrent.atomic.AtomicBoolean

class YouTubeResolver(
    private val httpClient: OkHttpClient
) : MediaResolver {

    override val id: String = "resolver_youtube"
    override val version: Long = 4L
    override val supportedDomains: List<Regex> = listOf(
        Regex(".*(youtube\\.com|youtu\\.be)/.*", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean {
        return url.contains("youtube.com", ignoreCase = true) ||
               url.contains("youtu.be", ignoreCase = true)
    }

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()

            val normalizedUrl = normalizeYouTubeUrl(url)
            val service = NewPipe.getService(ServiceList.YouTube.serviceId)

            val info = try {
                StreamInfo.getInfo(service, normalizedUrl)
            } catch (e: Exception) {
                StreamInfo.getInfo(service, normalizedUrl)
            }

            val durationSeconds = info.duration.takeIf { it > 0 } ?: 180L
            val formats = mutableListOf<StreamFormat>()

            // ── Progressive streams: video + audio combined (up to 720p) ──────
            info.videoStreams
                .filter { it.isUrl && it.url != null }
                .forEach { formats += it.toFormat(videoOnly = false, durationSeconds = durationSeconds) }

            // ── Audio-only streams ─────────────────────────────────────────────
            info.audioStreams
                .filter { it.isUrl && it.url != null }
                .forEach { formats += it.toFormat(durationSeconds = durationSeconds) }

            // ── Video-only adaptive streams (HD, listed last) ──────────────────
            info.videoOnlyStreams
                .filter { it.isUrl && it.url != null }
                .forEach { formats += it.toFormat(videoOnly = true, durationSeconds = durationSeconds) }

            if (formats.isEmpty()) {
                error("No downloadable streams found. The video may be age-restricted, private, or geo-blocked.")
            }

            val thumbUrl = runCatching {
                info.thumbnails.maxByOrNull { it.height }?.url
                    ?: info.thumbnails.firstOrNull()?.url
            }.getOrNull()

            val uploadDate = runCatching {
                info.uploadDate?.offsetDateTime()?.toLocalDate()?.toString()
                    ?: info.textualUploadDate
            }.getOrNull()

            MediaManifest(
                originalUrl = url,
                platformKey = "youtube",
                extractorVersion = "newpipe_v0.24.2",
                metadata = MediaMetadata(
                    title          = info.name ?: "YouTube Video",
                    author         = info.uploaderName,
                    description    = runCatching { info.description?.content?.take(500) }.getOrNull(),
                    durationSeconds = info.duration,
                    thumbnailUrl   = thumbUrl,
                    uploadDate     = uploadDate
                ),
                availableFormats = formats
            )
        }
    }

    private fun VideoStream.toFormat(videoOnly: Boolean, durationSeconds: Long): StreamFormat {
        val height = resolution
            .replace(Regex("p\\d*$"), "")
            .replace("k", "000")
            .toIntOrNull() ?: 0
        val fps    = runCatching { fps }.getOrDefault(0)
        val codec  = runCatching { codec }.getOrNull()
        val ext    = format?.suffix ?: if (videoOnly) "webm" else "mp4"

        val estimatedBitrate = when {
            height >= 2160 -> 16_000_000L
            height >= 1440 -> 8_000_000L
            height >= 1080 -> 4_500_000L
            height >= 720  -> 2_200_000L
            height >= 480  -> 1_000_000L
            else           -> 600_000L
        }
        val sizeEstimate = if (durationSeconds > 0) (durationSeconds * estimatedBitrate) / 8 else 0L

        return StreamFormat(
            formatId   = "yt_${if (videoOnly) "vo" else "video"}_${resolution}_$ext",
            container  = ext,
            url        = url!!,
            height     = height,
            fps        = fps,
            vcodec     = codec,
            sizeEstimateBytes = sizeEstimate,
            isAudioOnly = false,
            isVideoOnly = videoOnly
        )
    }

    private fun AudioStream.toFormat(durationSeconds: Long): StreamFormat {
        val bitrateKbps = runCatching { averageBitrate }.getOrDefault(0)
        val codec       = runCatching { codec }.getOrNull()
        val ext         = format?.suffix ?: "m4a"

        val audioBitrate = if (bitrateKbps > 0) bitrateKbps.toLong() * 1000 else 160_000L
        val sizeEstimate = if (durationSeconds > 0) (durationSeconds * audioBitrate) / 8 else 0L

        return StreamFormat(
            formatId    = "yt_audio_${bitrateKbps}kbps_$ext",
            container   = ext,
            url         = url!!,
            bitrate     = audioBitrate,
            acodec      = codec,
            sizeEstimateBytes = sizeEstimate,
            isAudioOnly = true
        )
    }

    private fun normalizeYouTubeUrl(rawUrl: String): String {
        var clean = rawUrl.trim()
        if (clean.contains("/shorts/")) {
            val videoId = clean.substringAfter("/shorts/").substringBefore("?").substringBefore("/")
            return "https://www.youtube.com/watch?v=$videoId"
        }
        if (clean.contains("youtu.be/")) {
            val videoId = clean.substringAfter("youtu.be/").substringBefore("?").substringBefore("/")
            return "https://www.youtube.com/watch?v=$videoId"
        }
        return clean
    }

    companion object {
        private val initialized = AtomicBoolean(false)

        fun init(client: OkHttpClient) {
            if (initialized.compareAndSet(false, true)) {
                NewPipe.init(OkHttpDownloaderBridge(client))
            }
        }
    }

    private fun ensureInitialized() {
        if (!initialized.get()) init(httpClient)
    }
}
