package com.antigravity.media.engine.resolver

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response

/**
 * Clean bridge from NewPipe Extractor to OkHttpClient.
 * Forwards exact headers and cookies provided by NewPipe without interference.
 */
class OkHttpDownloaderBridge(private val client: OkHttpClient) : Downloader() {

    override fun execute(request: Request): Response {
        val builder = okhttp3.Request.Builder().url(request.url())

        request.headers()?.forEach { (key, values) ->
            values.forEach { value -> builder.addHeader(key, value) }
        }

        when (request.httpMethod()) {
            "POST" -> {
                val body = (request.dataToSend() ?: ByteArray(0)).toRequestBody()
                builder.post(body)
            }
            "HEAD" -> builder.head()
            else   -> builder.get()
        }

        val response = client.newCall(builder.build()).execute()
        val responseBodyString = response.body?.string() ?: ""
        val finalUrl = response.request.url.toString()

        return Response(
            response.code,
            response.message,
            response.headers.toMultimap(),
            responseBodyString,
            finalUrl
        )
    }
}
