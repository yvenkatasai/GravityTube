package com.antigravity.media.core.network

import com.antigravity.media.domain.contract.BandwidthAdvisor
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

class AdaptiveBandwidthEstimator : BandwidthAdvisor {
    private val emaBandwidthBytesPerSec = AtomicLong(2_000_000L) // Default 2 MB/s baseline
    private val smoothingFactor = 0.2 // Weight for new samples in exponential moving average

    override fun getCurrentSpeedBytesPerSec(): Long = emaBandwidthBytesPerSec.get()

    override fun getOptimalChunkSize(fileSizeBytes: Long): Long {
        val speed = getCurrentSpeedBytesPerSec()
        return when {
            fileSizeBytes <= 10 * 1024 * 1024L -> fileSizeBytes // small files <=10MB download as 1 chunk
            speed > 10_000_000L -> 16 * 1024 * 1024L // 16 MB chunks for >10MB/s
            speed > 3_000_000L -> 8 * 1024 * 1024L  // 8 MB chunks for 3-10MB/s
            else -> 2 * 1024 * 1024L                // 2 MB chunks for slower connections
        }
    }

    override fun getOptimalConcurrency(): Int {
        val speed = getCurrentSpeedBytesPerSec()
        return when {
            speed > 15_000_000L -> 8
            speed > 5_000_000L -> 6
            speed > 1_500_000L -> 4
            else -> 2
        }
    }

    override fun recordSample(bytesTransferred: Long, elapsedMillis: Long) {
        if (elapsedMillis <= 0 || bytesTransferred <= 0) return
        val instantaneousSpeed = (bytesTransferred * 1000L) / elapsedMillis
        val currentEma = emaBandwidthBytesPerSec.get()
        val newEma = ((1.0 - smoothingFactor) * currentEma + smoothingFactor * instantaneousSpeed).toLong()
        emaBandwidthBytesPerSec.set(max(100_000L, newEma))
    }
}

class InMemoryCookieJar : CookieJar {
    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val host = url.topPrivateDomain() ?: url.host
        val existing = cookieStore.getOrPut(host) { mutableListOf() }
        synchronized(existing) {
            cookies.forEach { newCookie ->
                existing.removeAll { it.name == newCookie.name }
                existing.add(newCookie)
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val host = url.topPrivateDomain() ?: url.host
        val cookies = cookieStore[host] ?: return emptyList()
        val now = System.currentTimeMillis()
        synchronized(cookies) {
            cookies.removeAll { it.expiresAt < now }
            return cookies.toList()
        }
    }
}

object HttpClientFactory {
    fun createDefault(): OkHttpClient {
        return OkHttpClient.Builder()
            .cookieJar(InMemoryCookieJar())
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

object HttpRangeHelper {
    fun buildRangeRequest(url: String, startByte: Long, endByte: Long, headers: Map<String, String> = emptyMap()): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$startByte-$endByte")
            .header("User-Agent", "Mozilla/5.0 (Android; Mobile; rv:120.0) Gecko/120.0 Firefox/120.0")

        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    fun supportsRangeRequests(response: Response): Boolean {
        val acceptRanges = response.header("Accept-Ranges")
        val contentRange = response.header("Content-Range")
        return response.code == 206 || acceptRanges.equals("bytes", ignoreCase = true) || contentRange != null
    }
}
