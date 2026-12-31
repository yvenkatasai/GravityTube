package com.antigravity.media.engine.resolver

import com.antigravity.media.domain.contract.MediaResolver
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.StreamFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * High-performance, direct YouTube & Shorts resolver using the official Innertube V3 API.
 * Emulates ANDROID_VR, TVHTML5_SIMPLY_EMBEDDED_PLAYER, and IOS client contexts
 * to fetch direct Google Video CDN streams without throttling or PO token blocks.
 */
class InnertubeV3Resolver(private val httpClient: OkHttpClient) : MediaResolver {

    override val id = "resolver_innertube_v3"
    override val version = 6L
    override val supportedDomains = listOf(
        Regex("(youtube\\.com|youtu\\.be)", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean =
        url.contains("youtube.com", ignoreCase = true) ||
        url.contains("youtu.be", ignoreCase = true)

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = withContext(Dispatchers.IO) {
        runCatching {
            val videoId = extractVideoId(url)
                ?: throw IllegalArgumentException("Could not extract a valid YouTube video ID from: $url")

            val manifest = tryAndroidVrClient(videoId, url)
                ?: tryTvEmbeddedClient(videoId, url)
                ?: tryIosClient(videoId, url)
                ?: throw IllegalStateException("Innertube V3 could not resolve video streams for ID: $videoId")

            manifest
        }
    }

    private fun tryAndroidVrClient(videoId: String, originalUrl: String): MediaManifest? {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", "1.56.21")
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("osName", "Android")
                    put("osVersion", "12")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val ua = "com.google.android.apps.youtube.vr.oculus/1.56.21 (Linux; U; Android 12; Quest 3)"
        return callInnertubePlayer(videoId, originalUrl, payload, "ANDROID_VR", ua, "56", "1.56.21")
    }

    private fun tryTvEmbeddedClient(videoId: String, originalUrl: String): MediaManifest? {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                    put("clientVersion", "2.0")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val ua = "Mozilla/5.0 (SmartHub; SMART-TV; U; Linux/SmartTV) AppleWebKit/537.42 SmartTV"
        return callInnertubePlayer(videoId, originalUrl, payload, "TV_EMBEDDED", ua, "85", "2.0")
    }

    private fun tryIosClient(videoId: String, originalUrl: String): MediaManifest? {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "IOS")
                    put("clientVersion", "19.09.3")
                    put("deviceMake", "Apple")
                    put("deviceModel", "iPhone15,2")
                    put("osName", "iOS")
                    put("osVersion", "17.4.1")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("contentCheckOk", true)
            put("racyCheckOk", true)
        }

        val ua = "com.google.ios.youtube/19.09.3 (iPhone15,2; U; CPU iOS 17_4_1 like Mac OS X; en_US)"
        return callInnertubePlayer(videoId, originalUrl, payload, "IOS", ua, "5", "19.09.3")
    }

    private fun callInnertubePlayer(
        videoId: String,
        originalUrl: String,
        payload: JSONObject,
        clientTag: String,
        userAgent: String,
        clientNameHeader: String,
        clientVersionHeader: String
    ): MediaManifest? {
        val requestBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", userAgent)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", clientNameHeader)
            .header("X-YouTube-Client-Version", clientVersionHeader)
            .post(requestBody)
            .build()

        val json = httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string() ?: return null
            JSONObject(body)
        }

        val playabilityStatus = json.optJSONObject("playabilityStatus")
        val status = playabilityStatus?.optString("status")
        if (status != null && status != "OK") {
            return null
        }

        val videoDetails = json.optJSONObject("videoDetails")
        val title = videoDetails?.optString("title") ?: "YouTube Video"
        val author = videoDetails?.optString("author") ?: "YouTube Channel"
        val lengthSeconds = videoDetails?.optString("lengthSeconds")?.toLongOrNull() ?: 0L
        val shortDescription = videoDetails?.optString("shortDescription")

        val thumbnails = videoDetails?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val bestThumbnail = getBestThumbnail(thumbnails)

        val streamingData = json.optJSONObject("streamingData") ?: return null
        val formatsList = mutableListOf<StreamFormat>()

        val headers = mapOf(
            "User-Agent" to userAgent,
            "Accept-Encoding" to "identity"
        )

        // 1. Progressive Formats (Pre-combined Video + Audio MP4)
        val progressiveFormats = streamingData.optJSONArray("formats") ?: JSONArray()
        for (i in 0 until progressiveFormats.length()) {
            val f = progressiveFormats.getJSONObject(i)
            val streamUrl = f.optString("url").ifBlank { null } ?: continue
            val mimeType = f.optString("mimeType")
            val container = if (mimeType.contains("webm")) "webm" else "mp4"
            val qualityLabel = f.optString("qualityLabel", "720p")
            val height = f.optInt("height", 720)
            val fps = f.optInt("fps", 30)
            val bitrate = f.optLong("bitrate", 0L)
            val contentLength = f.optString("contentLength").toLongOrNull() ?: 0L
            val codecString = extractCodecFromMime(mimeType)

            formatsList += StreamFormat(
                formatId = "innertube_prog_${qualityLabel}_$container",
                container = container,
                url = streamUrl,
                width = f.optInt("width", 1280),
                height = height,
                fps = fps,
                bitrate = bitrate,
                sizeEstimateBytes = contentLength,
                isAudioOnly = false,
                isVideoOnly = false,
                httpHeaders = headers,
                vcodec = codecString
            )
        }

        // 2. Adaptive Formats (HD Video 1080p/4K & Pure Audio)
        val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats") ?: JSONArray()
        for (i in 0 until adaptiveFormats.length()) {
            val f = adaptiveFormats.getJSONObject(i)
            val streamUrl = f.optString("url").ifBlank { null } ?: continue
            val mimeType = f.optString("mimeType")
            val isAudio = mimeType.startsWith("audio")
            val isVideo = mimeType.startsWith("video")
            val container = when {
                mimeType.contains("mp4") -> if (isAudio) "m4a" else "mp4"
                mimeType.contains("webm") -> "webm"
                else -> if (isAudio) "m4a" else "mp4"
            }

            val qualityLabel = f.optString("qualityLabel", "")
            val height = f.optInt("height", 0)
            val fps = f.optInt("fps", 0)
            val bitrate = f.optLong("bitrate", 0L)
            val contentLength = f.optString("contentLength").toLongOrNull() ?: 0L
            val codecString = extractCodecFromMime(mimeType)

            formatsList += StreamFormat(
                formatId = "innertube_adapt_${if (isAudio) "audio" else qualityLabel}_${container}_$i",
                container = container,
                url = streamUrl,
                width = f.optInt("width", 0),
                height = height,
                fps = fps,
                bitrate = bitrate,
                sizeEstimateBytes = contentLength,
                isAudioOnly = isAudio,
                isVideoOnly = isVideo,
                httpHeaders = headers,
                acodec = if (isAudio) codecString else null,
                vcodec = if (isVideo) codecString else null
            )
        }

        if (formatsList.isEmpty()) return null

        return MediaManifest(
            originalUrl = originalUrl,
            platformKey = "youtube",
            extractorVersion = version.toString(),
            metadata = MediaMetadata(
                title = title,
                author = author,
                description = shortDescription,
                durationSeconds = lengthSeconds,
                thumbnailUrl = bestThumbnail
            ),
            availableFormats = formatsList
        )
    }

    private fun extractCodecFromMime(mimeType: String): String {
        if (mimeType.contains("codecs=\"")) {
            return mimeType.substringAfter("codecs=\"").substringBefore("\"")
        }
        return mimeType
    }

    private fun getBestThumbnail(thumbnails: JSONArray?): String? {
        if (thumbnails == null || thumbnails.length() == 0) return null
        var maxResUrl: String? = null
        var maxArea = 0

        for (i in 0 until thumbnails.length()) {
            val thumb = thumbnails.getJSONObject(i)
            val w = thumb.optInt("width", 0)
            val h = thumb.optInt("height", 0)
            val url = thumb.optString("url")
            val area = w * h

            if (area > maxArea && url.isNotBlank()) {
                maxArea = area
                maxResUrl = url
            }
        }

        return maxResUrl ?: thumbnails.getJSONObject(0).optString("url")
    }

    private fun extractVideoId(url: String): String? {
        val patterns = listOf(
            Regex("(?:v=|/v/|embed/|shorts/|youtu\\.be/)([a-zA-Z0-9_-]{11})"),
            Regex("^([a-zA-Z0-9_-]{11})$")
        )

        for (pattern in patterns) {
            val match = pattern.find(url)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }
}
