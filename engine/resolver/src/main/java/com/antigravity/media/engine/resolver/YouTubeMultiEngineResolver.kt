package com.antigravity.media.engine.resolver

import com.antigravity.media.domain.contract.MediaResolver
import com.antigravity.media.domain.model.MediaManifest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Modern 2026 High-Speed YouTube & YouTube Shorts Engine.
 * Priority 1: Innertube V3 Engine (ANDROID_VR + TVHTML5 + IOS contexts).
 *             Fetches direct, unthrottled, unencrypted Google Video CDN streams with real contentLength.
 * Priority 2: NewPipe Extractor Engine (Cipher-decrypting fallback).
 * Priority 3: Piped API Stream Cluster.
 */
class YouTubeMultiEngineResolver(
    private val httpClient: OkHttpClient,
    private val newPipeResolver: YouTubeResolver = YouTubeResolver(httpClient)
) : MediaResolver {

    private val innertubeV3 = InnertubeV3Resolver(httpClient)

    override val id: String = "resolver_youtube_multi_engine"
    override val version: Long = 5L
    override val supportedDomains: List<Regex> = listOf(
        Regex("(youtube\\.com|youtu\\.be)", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean =
        url.contains("youtube.com", ignoreCase = true) ||
        url.contains("youtu.be", ignoreCase = true)

    override suspend fun resolve(url: String, customHeaders: Map<String, String>): Result<MediaManifest> =
        withContext(Dispatchers.IO) {
            // Primary Engine: Innertube V3 (ANDROID_VR + TVHTML5 + IOS direct unthrottled streams)
            val innertubeResult = innertubeV3.resolve(url, customHeaders)
            if (innertubeResult.isSuccess) {
                return@withContext innertubeResult
            }

            // Fallback 1: NewPipe Extractor Engine
            val newPipeResult = newPipeResolver.resolve(url, customHeaders)
            if (newPipeResult.isSuccess) {
                return@withContext newPipeResult
            }

            // Fallback 2: Piped API Stream Cluster
            val pipedResult = tryPipedApi(url)
            if (pipedResult != null) {
                return@withContext Result.success(pipedResult)
            }

            Result.failure(
                innertubeResult.exceptionOrNull()
                    ?: newPipeResult.exceptionOrNull()
                    ?: IllegalStateException("All YouTube acquisition engines failed to resolve stream.")
            )
        }

    private fun tryPipedApi(url: String): MediaManifest? {
        val videoId = extractVideoId(url) ?: return null
        val pipedInstances = listOf(
            "https://pipedapi.kavin.rocks/streams/$videoId",
            "https://api.piped.video/streams/$videoId"
        )

        for (endpoint in pipedInstances) {
            try {
                val request = okhttp3.Request.Builder()
                    .url(endpoint)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()

                val json = httpClient.newCall(request).execute().use { res ->
                    if (!res.isSuccessful) return@use null
                    org.json.JSONObject(res.body?.string() ?: "")
                } ?: continue

                val title = json.optString("title", "YouTube Video")
                val uploader = json.optString("uploader", "YouTube Channel")
                val duration = json.optLong("duration", 0L)
                val thumbnail = json.optString("thumbnailUrl")

                val formatsList = mutableListOf<com.antigravity.media.domain.model.StreamFormat>()
                val videoStreams = json.optJSONArray("videoStreams") ?: org.json.JSONArray()
                for (i in 0 until videoStreams.length()) {
                    val stream = videoStreams.getJSONObject(i)
                    val sUrl = stream.optString("url").ifBlank { null } ?: continue
                    val quality = stream.optString("quality", "720p")
                    val format = stream.optString("format", "mp4")
                    val height = stream.optInt("height", 720)
                    val fps = stream.optInt("fps", 30)
                    val isVideoOnly = stream.optBoolean("videoOnly", false)

                    formatsList += com.antigravity.media.domain.model.StreamFormat(
                        formatId = "piped_video_${quality}_$format",
                        container = format.lowercase(),
                        url = sUrl,
                        height = height,
                        fps = fps,
                        isAudioOnly = false,
                        isVideoOnly = isVideoOnly
                    )
                }

                val audioStreams = json.optJSONArray("audioStreams") ?: org.json.JSONArray()
                for (i in 0 until audioStreams.length()) {
                    val stream = audioStreams.getJSONObject(i)
                    val sUrl = stream.optString("url").ifBlank { null } ?: continue
                    val format = stream.optString("format", "m4a")
                    val bitrate = stream.optLong("bitrate", 128000L)

                    formatsList += com.antigravity.media.domain.model.StreamFormat(
                        formatId = "piped_audio_${bitrate}_$format",
                        container = format.lowercase(),
                        url = sUrl,
                        bitrate = bitrate,
                        isAudioOnly = true
                    )
                }

                if (formatsList.isNotEmpty()) {
                    return MediaManifest(
                        originalUrl = url,
                        platformKey = "youtube",
                        extractorVersion = "piped_v1",
                        metadata = com.antigravity.media.domain.model.MediaMetadata(
                            title = title,
                            author = uploader,
                            durationSeconds = duration,
                            thumbnailUrl = thumbnail
                        ),
                        availableFormats = formatsList
                    )
                }
            } catch (_: Exception) {
                // Try next piped instance
            }
        }
        return null
    }

    private fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        val patterns = listOf(
            Regex("""(?:v=|\/v\/|embed\/|shorts\/|youtu\.be\/|\/e\/|watch\?v=|\&v=)([a-zA-Z0-9_-]{11})"""),
            Regex("""^([a-zA-Z0-9_-]{11})$""")
        )
        for (p in patterns) {
            val match = p.find(trimmed)
            if (match != null) return match.groupValues[1]
        }
        return null
    }
}
