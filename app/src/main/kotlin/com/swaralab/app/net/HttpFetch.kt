package com.swaralab.app.net

import com.swaralab.domain.config.NetworkConfig
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** One place for HTTP setup: timeouts, redirects, and non-2xx handling. Callers run on IO. */
object HttpFetch {
    fun <T> get(url: String, timeouts: NetworkConfig.Timeouts, read: (InputStream, Long) -> T): T {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeouts.connectMs
            conn.readTimeout = timeouts.readMs
            conn.instanceFollowRedirects = true
            conn.connect()
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.use { read(it, conn.contentLengthLong) }
        } finally {
            conn.disconnect()
        }
    }

    fun text(url: String, timeouts: NetworkConfig.Timeouts): String =
        get(url, timeouts) { input, _ -> input.bufferedReader().readText() }
}
