package com.vibe.retralauncher

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Tiny blocking HTTP GET, run on a background thread with the result posted to the main thread. */
object Net {
    private val main = Handler(Looper.getMainLooper())
    private val pool = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "liliput-io").apply { isDaemon = true }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "Liliput-launcher")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Runs [work] off the main thread, then [done] on it with the result or the error. */
    fun <T> async(work: () -> T, done: (Result<T>) -> Unit) {
        pool.execute {
            val r = runCatching(work)
            main.post { done(r) }
        }
    }
}
