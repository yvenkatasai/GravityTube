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
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Resolves Spotify track and episode links by:
 * 1. Querying Spotify's public oEmbed service for true track & artist name.
 * 2. Searching YouTube with NewPipe's native query engine for the audio stream.
 * 3. Extracting and delivering high-quality audio / video streams with Spotify metadata.
 */
class SpotifyResolver(
    private val httpClient: OkHttpClient,
    private val youtubeMultiEngineResolver: YouTubeMultiEngineResolver
) : MediaResolver {

    override val id: String = "resolver_spotify"
    override val version: Long = 4L
    override val supportedDomains: List<Regex> = listOf(
        Regex(".*(open\\.spotify\\.com|spotify\\.link)/.*", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean {
        return url.contains("spotify.com", ignoreCase = true) ||
               url.contains("spotify.link", ignoreCase = true)
    }

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Fetch metadata from Spotify's public oEmbed service
            val cleanUrl = url.substringBefore("?")
            val oembedHttpUrl = "https://open.spotify.com/oembed".toHttpUrl().newBuilder()
                .addQueryParameter("url", cleanUrl)
                .build()

            val oembedRequest = Request.Builder()
                .url(oembedHttpUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build()

            val bodyString = httpClient.newCall(oembedRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Failed to query Spotify metadata (HTTP ${response.code})")
                }
                response.body?.string() ?: throw IllegalStateException("Empty Spotify metadata")
            }

            val oembedJson = JsonParser.parseString(bodyString).asJsonObject

            val rawTitle = if (oembedJson.has("title") && !oembedJson.get("title").isJsonNull) {
                oembedJson.get("title").asString
            } else "Spotify Track"

            val thumbnailUrl = if (oembedJson.has("thumbnail_url") && !oembedJson.get("thumbnail_url").isJsonNull) {
                oembedJson.get("thumbnail_url").asString
            } else null

            val author = if (oembedJson.has("author_name") && !oembedJson.get("author_name").isJsonNull) {
                oembedJson.get("author_name").asString
            } else ""

            // 2. Formulate clean search queries (exact title and artist)
            val cleanTrackTitle = rawTitle
                .replace(Regex("\\(.*?\\)"), "") // Remove parentheses descriptions
                .replace(Regex("\\[.*?\\]"), "")
                .trim()

            val searchQueries = mutableListOf<String>()
            if (author.isNotBlank() && !author.equals("Spotify Artist", ignoreCase = true)) {
                searchQueries += "$cleanTrackTitle $author Official Audio"
                searchQueries += "$cleanTrackTitle $author Audio"
                searchQueries += "$cleanTrackTitle $author"
            }
            searchQueries += "$cleanTrackTitle Audio"
            searchQueries += cleanTrackTitle

            // 3. Search via NewPipe's YouTube service
            val matchedVideoUrl = searchViaNewPipe(searchQueries)
                ?: throw IllegalStateException("Could not match audio stream for Spotify track: $rawTitle")

            // 4. Resolve stream via YouTube Multi-Engine
            val matchedManifest = youtubeMultiEngineResolver.resolve(matchedVideoUrl, customHeaders).getOrThrow()

            // 5. Prioritize pure audio formats
            val audioFormats = matchedManifest.availableFormats.filter { it.isAudioOnly }
            val videoFormats = matchedManifest.availableFormats.filter { !it.isAudioOnly }
            val combinedFormats = audioFormats + videoFormats

            MediaManifest(
                originalUrl = url,
                platformKey = "spotify",
                extractorVersion = "spotify_v4",
                metadata = MediaMetadata(
                    title = rawTitle,
                    author = author.ifBlank { matchedManifest.metadata.author },
                    description = "Spotify: $rawTitle by $author",
                    thumbnailUrl = thumbnailUrl ?: matchedManifest.metadata.thumbnailUrl,
                    durationSeconds = matchedManifest.metadata.durationSeconds
                ),
                availableFormats = combinedFormats.ifEmpty { matchedManifest.availableFormats }
            )
        }
    }

    private fun searchViaNewPipe(queries: List<String>): String? {
        YouTubeResolver.init(httpClient)
        val service = runCatching { NewPipe.getService(ServiceList.YouTube.serviceId) }.getOrNull()
            ?: return null

        for (query in queries) {
            try {
                val search = SearchInfo.getInfo(service, service.searchQHFactory.fromQuery(query))
                val items = search.relatedItems.filterIsInstance<StreamInfoItem>()
                    .filter { !it.name.contains("cover", ignoreCase = true) && !it.name.contains("remix", ignoreCase = true) && !it.name.contains("instrumental", ignoreCase = true) }
                if (items.isNotEmpty()) {
                    val topResult = items.first()
                    return topResult.url
                }
            } catch (_: Exception) {
                // Try next query
            }
        }
        return null
    }
}
