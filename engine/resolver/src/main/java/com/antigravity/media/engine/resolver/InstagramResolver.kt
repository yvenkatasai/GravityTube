package com.antigravity.media.engine.resolver

import com.antigravity.media.domain.contract.MediaResolver
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.StreamFormat
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.regex.Pattern

/**
 * High-performance Instagram Reel & Post extractor.
 * Primary: Instagram Web GraphQL query with doc_id and native X-IG-App-ID headers.
 * Fallback: Mobile user-agent meta scraper.
 */
class InstagramResolver(
    private val httpClient: OkHttpClient
) : MediaResolver {

    override val id: String = "resolver_instagram"
    override val version: Long = 4L
    override val supportedDomains: List<Regex> = listOf(
        Regex(".*(instagram\\.com|instagr\\.am)/.*", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean {
        return url.contains("instagram.com", ignoreCase = true) ||
               url.contains("instagr.am", ignoreCase = true)
    }

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = withContext(Dispatchers.IO) {
        runCatching {
            val shortcode = extractShortcode(url)
                ?: throw IllegalArgumentException("Could not parse Instagram Reel/Post shortcode from URL: $url")

            // Engine 1: Native Instagram GraphQL Query (doc_id = 10015901848480474)
            val graphqlResult = tryGraphqlExtraction(shortcode, url)
            if (graphqlResult != null) return@withContext Result.success(graphqlResult)

            // Engine 2: Mobile Facebook / WhatsApp Bot Scraper
            val metaResult = tryMetaScraping(shortcode, url)
            if (metaResult != null) return@withContext Result.success(metaResult)

            throw IllegalStateException("Could not extract Instagram stream. Ensure the account and reel are public.")
        }
    }

    private fun tryGraphqlExtraction(shortcode: String, originalUrl: String): MediaManifest? {
        val docIds = listOf("10015901848480474", "8845758582119845")
        for (docId in docIds) {
            try {
                val variables = """{"shortcode":"$shortcode"}"""
                val httpUrl = "https://www.instagram.com/graphql/query/".toHttpUrl().newBuilder()
                    .addQueryParameter("doc_id", docId)
                    .addQueryParameter("variables", variables)
                    .build()

                val request = Request.Builder()
                    .url(httpUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
                    .header("X-IG-App-ID", "936619743392459")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Referer", "https://www.instagram.com/reel/$shortcode/")
                    .build()

                val bodyString = httpClient.newCall(request).execute().use { res ->
                    if (!res.isSuccessful) return@use null
                    res.body?.string()
                } ?: continue

                val root = JsonParser.parseString(bodyString).asJsonObject
                val data = root.getAsJsonObject("data") ?: continue
                val media = data.getAsJsonObject("xdt_shortcode_media")
                    ?: data.getAsJsonObject("shortcode_media")
                    ?: continue

                val videoUrl = if (media.has("video_url") && !media.get("video_url").isJsonNull) {
                    media.get("video_url").asString
                } else null ?: continue

                // Extract caption
                val caption = runCatching {
                    media.getAsJsonObject("edge_media_to_caption")
                        ?.getAsJsonArray("edges")
                        ?.get(0)?.asJsonObject
                        ?.getAsJsonObject("node")
                        ?.get("text")?.asString
                }.getOrNull()?.take(200) ?: "Instagram Reel"

                val owner = runCatching {
                    media.getAsJsonObject("owner")?.get("username")?.asString
                }.getOrNull() ?: "Instagram Creator"

                val thumbnail = runCatching {
                    media.get("display_url")?.asString
                }.getOrNull()

                val formats = listOf(
                    StreamFormat(
                        formatId = "ig_hd_mp4",
                        container = "mp4",
                        url = videoUrl,
                        height = 1080,
                        fps = 30,
                        isAudioOnly = false,
                        isVideoOnly = false
                    ),
                    StreamFormat(
                        formatId = "ig_audio_m4a",
                        container = "m4a",
                        url = videoUrl,
                        bitrate = 160000L,
                        isAudioOnly = true,
                        isVideoOnly = false
                    )
                )

                return MediaManifest(
                    originalUrl = originalUrl,
                    platformKey = "instagram",
                    extractorVersion = "instagram_graphql_v4",
                    metadata = MediaMetadata(
                        title = caption.ifBlank { "Instagram Reel by @$owner" },
                        author = "@$owner",
                        description = caption,
                        thumbnailUrl = thumbnail
                    ),
                    availableFormats = formats
                )
            } catch (_: Exception) {
                // Try next doc_id
            }
        }
        return null
    }

    private fun tryMetaScraping(shortcode: String, originalUrl: String): MediaManifest? {
        val uas = listOf(
            "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)",
            "WhatsApp/2.21.12.21 A"
        )
        for (ua in uas) {
            try {
                val req = Request.Builder()
                    .url("https://www.instagram.com/reel/$shortcode/")
                    .header("User-Agent", ua)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build()

                val html = httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use null
                    res.body?.string()
                } ?: continue

                val ogVideoPattern = Pattern.compile("<meta\\s+(?:property|name)=[\"']og:video(?::secure_url)?[\"']\\s+content=[\"'](.*?)[\"']", Pattern.CASE_INSENSITIVE)
                val ogMatcher = ogVideoPattern.matcher(html)
                var videoUrl = if (ogMatcher.find()) ogMatcher.group(1) else null

                if (videoUrl == null) {
                    val reversePattern = Pattern.compile("<meta\\s+content=[\"'](.*?)[\"']\\s+(?:property|name)=[\"']og:video(?::secure_url)?[\"']", Pattern.CASE_INSENSITIVE)
                    val revMatcher = reversePattern.matcher(html)
                    if (revMatcher.find()) videoUrl = revMatcher.group(1)
                }

                if (videoUrl != null && videoUrl.isNotBlank()) {
                    val cleanVideoUrl = videoUrl.replace("&amp;", "&")
                    return MediaManifest(
                        originalUrl = originalUrl,
                        platformKey = "instagram",
                        extractorVersion = "instagram_meta_v2",
                        metadata = MediaMetadata(
                            title = "Instagram Reel ($shortcode)",
                            author = "Instagram User"
                        ),
                        availableFormats = listOf(
                            StreamFormat(
                                formatId = "ig_reel_mp4",
                                container = "mp4",
                                url = cleanVideoUrl,
                                height = 720,
                                isAudioOnly = false
                            ),
                            StreamFormat(
                                formatId = "ig_audio_m4a",
                                container = "m4a",
                                url = cleanVideoUrl,
                                bitrate = 160000L,
                                isAudioOnly = true
                            )
                        )
                    )
                }
            } catch (_: Exception) {
                // Try next
            }
        }
        return null
    }

    private fun extractShortcode(rawUrl: String): String? {
        val clean = rawUrl.trim()
        val regex = Regex("""(?:reel|p|tv|reels)\/([A-Za-z0-9_-]+)""")
        return regex.find(clean)?.groupValues?.get(1)
    }
}
