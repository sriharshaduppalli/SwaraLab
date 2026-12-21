package com.swaralab.app.net

import com.swaralab.domain.config.NetworkConfig
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** One place for HTTP setup: HTTPS only, gzip, ETag conditional GETs, timeouts, redirects, and non-2xx handling. Callers run on IO. */
object HttpFetch {
    sealed interface ConditionalText {
        data object NotModified : ConditionalText
        data class Updated(val body: String, val etag: String?) : ConditionalText
    }

    fun <T> get(url: String, timeouts: NetworkConfig.Timeouts, read: (InputStream, Long) -> T): T {
        val target = URL(url)
        require(target.protocol == "https") { "Only HTTPS downloads are allowed" }
        val conn = target.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeouts.connectMs
            conn.readTimeout = timeouts.readMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept-Encoding", "gzip")
            conn.connect()
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            check(conn.url.protocol == "https") { "Redirected off HTTPS" }
            val rawStream = conn.inputStream
            val isGzip = "gzip".equals(conn.contentEncoding, ignoreCase = true)
            val stream = if (isGzip) GZIPInputStream(rawStream) else rawStream
            val length = if (isGzip) -1L else conn.contentLengthLong
            return stream.use { read(it, length) }
        } finally {
            conn.disconnect()
        }
    }

    fun text(url: String, timeouts: NetworkConfig.Timeouts): String =
        get(url, timeouts) { input, _ -> input.bufferedReader().readText() }

    fun textIfModified(
        url: String,
        timeouts: NetworkConfig.Timeouts,
        previousEtag: String?,
    ): ConditionalText {
        val target = URL(url)
        require(target.protocol == "https") { "Only HTTPS downloads are allowed" }
        val conn = target.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeouts.connectMs
            conn.readTimeout = timeouts.readMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Accept-Encoding", "gzip")
            if (!previousEtag.isNullOrBlank()) {
                conn.setRequestProperty("If-None-Match", previousEtag)
            }
            conn.connect()
            check(conn.url.protocol == "https") { "Redirected off HTTPS" }
            if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return ConditionalText.NotModified
            }
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val etag = conn.getHeaderField("ETag")
            val rawStream = conn.inputStream
            val stream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) {
                GZIPInputStream(rawStream)
            } else {
                rawStream
            }
            val body = stream.use { it.bufferedReader().readText() }
            return ConditionalText.Updated(body = body, etag = etag)
        } finally {
            conn.disconnect()
        }
    }
}
