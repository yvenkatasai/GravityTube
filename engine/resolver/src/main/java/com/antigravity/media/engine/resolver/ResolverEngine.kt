package com.antigravity.media.engine.resolver

import com.antigravity.media.core.security.CryptographicValidator
import com.antigravity.media.domain.contract.ComponentRegistry
import com.antigravity.media.domain.contract.MediaResolver
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.MediaMetadata
import com.antigravity.media.domain.model.OtaManifest
import com.antigravity.media.domain.model.StreamFormat
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

private val DIRECT_MEDIA_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "mov", "avi", "flv",
    "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus",
    "m3u8", "mpd", "ts"
)

// Platforms that need dedicated extractors (unsupported ones)
private val KNOWN_PLATFORM_HOSTS = mapOf(
    "twitter.com"     to "Twitter/X",
    "x.com"           to "Twitter/X",
    "tiktok.com"      to "TikTok",
    "facebook.com"    to "Facebook",
    "fb.watch"        to "Facebook",
    "reddit.com"      to "Reddit",
    "twitch.tv"       to "Twitch",
    "vimeo.com"       to "Vimeo",
    "soundcloud.com"  to "SoundCloud",
    "dailymotion.com" to "Dailymotion"
)

// ─────────────────────────────────────────────────────────────────────────────
// Direct HTTP resolver — handles plain media file URLs
// ─────────────────────────────────────────────────────────────────────────────

class DirectHttpResolver : MediaResolver {
    override val id: String = "resolver_direct_http"
    override val version: Long = 1L
    override val supportedDomains: List<Regex> = listOf(
        Regex(".*\\.(mp4|mkv|webm|mp3|m4a|aac|flac|wav|mov|ts|m3u8|mpd)(\\?.*)?$", RegexOption.IGNORE_CASE),
        Regex("^https?://.*", RegexOption.IGNORE_CASE)
    )

    override suspend fun canHandle(url: String): Boolean =
        supportedDomains.any { it.matches(url) }

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = runCatching {
        val host = runCatching { java.net.URL(url).host.removePrefix("www.") }.getOrDefault("")

        // Reject known platform pages — they require dedicated extractors
        val knownPlatform = KNOWN_PLATFORM_HOSTS.entries
            .firstOrNull { (domain, _) -> host.endsWith(domain) }
        if (knownPlatform != null) {
            error(
                "${knownPlatform.value} links require a dedicated extractor. " +
                "Copy the direct media file URL (ending in .mp4, .mp3, etc.) instead."
            )
        }

        val pathWithoutQuery = url.substringBefore("?").substringBefore("#")
        val rawExt = pathWithoutQuery.substringAfterLast("/").substringAfterLast(".", "").lowercase()
        val extension = if (rawExt in DIRECT_MEDIA_EXTENSIONS) rawExt else "mp4"
        val isAudio = extension in setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
        val fileName = pathWithoutQuery.substringAfterLast("/").ifBlank { "media.$extension" }

        MediaManifest(
            originalUrl = url,
            platformKey = "direct_http",
            extractorVersion = "1.1.0",
            metadata = MediaMetadata(
                title = fileName.substringBeforeLast(".").replace(Regex("[_+]"), " "),
                author = host.ifBlank { "Web Source" }
            ),
            availableFormats = listOf(
                StreamFormat(
                    formatId = "direct_$extension",
                    container = extension,
                    url = url,
                    isAudioOnly = isAudio,
                    httpHeaders = customHeaders
                )
            )
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Component registry — resolvers checked in priority order
// ─────────────────────────────────────────────────────────────────────────────

class DefaultComponentRegistry(
    private val httpClient: OkHttpClient,
    private val trustedPublicKey: ByteArray = ByteArray(32)
) : ComponentRegistry {

    private val legacyNewPipeResolver = YouTubeResolver(httpClient)
    private val youTubeResolver = YouTubeMultiEngineResolver(httpClient, legacyNewPipeResolver)
    private val instagramResolver = InstagramResolver(httpClient)
    private val spotifyResolver = SpotifyResolver(httpClient, youTubeResolver)
    private val directHttpResolver = DirectHttpResolver()

    // Specific platform resolvers first, generic fallback last
    private val staticResolvers = mutableListOf<MediaResolver>(
        youTubeResolver,
        instagramResolver,
        spotifyResolver,
        directHttpResolver
    )
    private val dynamicComponents = ConcurrentHashMap<String, OtaManifest>()

    override suspend fun getResolverForUrl(url: String): MediaResolver? {
        // 1. Check dynamic OTA-installed extractors
        for (ota in dynamicComponents.values) {
            if (ota.targetDomainRegexes.any { Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(url) }) {
                return DynamicJsResolver(ota)
            }
        }
        // 2. Walk static resolvers in priority order
        for (resolver in staticResolvers) {
            if (resolver.canHandle(url)) return resolver
        }
        return null
    }

    override suspend fun registerExtractor(manifest: OtaManifest): Result<Boolean> = runCatching {
        if (!CryptographicValidator.verifyOtaManifestIntegrity(manifest, trustedPublicKey)) {
            error("OTA signature validation failed for ${manifest.componentId}")
        }
        dynamicComponents[manifest.componentId] = manifest
        true
    }

    override suspend fun rollbackExtractor(componentId: String): Boolean =
        dynamicComponents.remove(componentId) != null

    override suspend fun getInstalledComponents(): List<OtaManifest> =
        dynamicComponents.values.toList()
}

// ─────────────────────────────────────────────────────────────────────────────
// Dynamic JS resolver — OTA-installed extractors (future use)
// ─────────────────────────────────────────────────────────────────────────────

class DynamicJsResolver(private val manifest: OtaManifest) : MediaResolver {
    override val id: String = manifest.componentId
    override val version: Long = manifest.versionCode.toLong()
    override val supportedDomains: List<Regex> =
        manifest.targetDomainRegexes.map { Regex(it, RegexOption.IGNORE_CASE) }

    override suspend fun canHandle(url: String): Boolean =
        supportedDomains.any { it.containsMatchIn(url) }

    override suspend fun resolve(
        url: String,
        customHeaders: Map<String, String>
    ): Result<MediaManifest> = runCatching {
        // Placeholder — real OTA scripts would be sandboxed here
        MediaManifest(
            originalUrl = url,
            platformKey = manifest.componentId,
            extractorVersion = "${manifest.versionCode}",
            metadata = MediaMetadata(title = "Resolved Stream"),
            availableFormats = listOf(
                StreamFormat(formatId = "ota_best", container = "mp4", url = url,
                    width = 1920, height = 1080, fps = 60)
            )
        )
    }
}
