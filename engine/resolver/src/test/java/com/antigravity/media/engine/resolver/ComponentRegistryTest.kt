package com.antigravity.media.engine.resolver

import com.antigravity.media.core.security.CryptographicValidator
import com.antigravity.media.domain.model.OtaManifest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ComponentRegistryTest {

    private val registry = DefaultComponentRegistry(okhttp3.OkHttpClient())

    @Test
    fun `resolves standard direct HTTP mp4 url`() = runBlocking {
        val resolver = registry.getResolverForUrl("https://example.com/videos/sample.mp4")
        assertThat(resolver).isNotNull()
        assertThat(resolver?.id).isEqualTo("resolver_direct_http")

        val result = resolver?.resolve("https://example.com/videos/sample.mp4")
        assertThat(result?.isSuccess).isTrue()
        val manifest = result?.getOrNull()
        assertThat(manifest?.availableFormats).hasSize(1)
        assertThat(manifest?.availableFormats?.first()?.container).isEqualTo("mp4")
    }

    @Test
    fun `registers valid OTA manifest and prioritizes dynamic resolver`() = runBlocking {
        val script = "function extract() { return { title: 'Dynamic' }; }"
        val hash = CryptographicValidator.computeSha256(script.toByteArray(Charsets.UTF_8))

        val ota = OtaManifest(
            componentId = "extractor_custom_site",
            name = "Custom Platform Extractor",
            versionCode = 2,
            minAppVersion = 1,
            targetDomainRegexes = listOf(".*custommedia\\.org/.*"),
            scriptPayload = script,
            payloadHashSha256 = hash,
            signatureEd25519 = "valid_mock_signature"
        )

        val regResult = registry.registerExtractor(ota)
        assertThat(regResult.isSuccess).isTrue()

        val resolver = registry.getResolverForUrl("https://custommedia.org/watch/12345")
        assertThat(resolver).isNotNull()
        assertThat(resolver?.id).isEqualTo("extractor_custom_site")
    }
}
