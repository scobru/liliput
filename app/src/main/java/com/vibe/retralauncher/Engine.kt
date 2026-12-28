package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/** Common RPC contract implemented by dedicated [LiliputEngine] and pooled [LiliputEngine.Session]. */
interface RpcCaller {
    fun call(method: String, args: JSONArray, done: (Result<String>) -> Unit)
}

/**
 * Runs engine/ (bundled as assets/liliput-engine.js) in a WebView that is never shown. Its base URL is the Freenet
 * node set in the Freenet mini app, so the engine's WebSocket to the node is same-origin; the screens stay native.
 */
class LiliputEngine(private val context: Context) : RpcCaller {
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashMap<Int, (Result<String>) -> Unit>()
    private val queued = mutableListOf<String>()
    private var nextId = 0
    private var ready = false
    private val nodeAddr = FreenetNode.address(context)

    private inner class Bridge {
        @JavascriptInterface
        fun done(id: Int, json: String, err: String) = main.post {
            pending.remove(id)?.invoke(if (err.isEmpty()) Result.success(json) else Result.failure(Exception(err)))
        }

        /** The next bytes of a download, for the file open as [path] (see [openOutput]). */
        @JavascriptInterface
        fun write(path: String, b64: String): Boolean {
            val out = outputs[path] ?: return false
            return runCatching { out.write(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)) }.isSuccess
        }
    }

    // The only page this WebView loads is the one below: it exposes the bridge to our own script and nothing else.
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private val web = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.mediaPlaybackRequiresUserGesture = false // a call's audio plays without a tap in this unseen page
        webChromeClient = object : android.webkit.WebChromeClient() {
            // calls.js asks for the microphone (and the camera); only our own page runs here, and only with Android's permission
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                fun has(p: String) = context.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val ok = request.resources.filter {
                    (it == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE && has(android.Manifest.permission.RECORD_AUDIO)) ||
                        (it == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE && has(android.Manifest.permission.CAMERA))
                }
                if (ok.size == request.resources.size) request.grant(ok.toTypedArray()) else request.deny()
            }
        }
        addJavascriptInterface(Bridge(), "LiliputBridge")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                when (request.url.path) {
                    "$DIR/engine.js" -> WebResourceResponse("application/javascript", "utf-8", context.assets.open("liliput-engine.js"))
                    "$DIR/log.wasm" -> WebResourceResponse("application/wasm", null, context.assets.open("log.wasm"))
                    "$DIR/feed.wasm" -> WebResourceResponse("application/wasm", null, context.assets.open("feed.wasm"))
                    "$DIR/legacy.json" -> WebResourceResponse("application/json", "utf-8", context.assets.open("legacy.json"))
                    "$DIR/orto_vault.wasm" -> WebResourceResponse("application/wasm", null, context.assets.open("orto_vault.wasm"))
                    "$DIR/chunk.wasm" -> WebResourceResponse("application/wasm", null, context.assets.open("chunk.wasm"))
                    else -> shared(request.url.path.orEmpty())
                }

            /** A file the user picked, for the engine to read piece by piece (see [shareFile]). An exception here would end the app. */
            private fun shared(path: String): WebResourceResponse? {
                val uri = files[path] ?: return null
                val data = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    ?: return WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), "".byteInputStream())
                // WebView takes available() for the length, but for a pipe it is only what is in the buffer: 0 means unknown
                return WebResourceResponse("application/octet-stream", null, object : java.io.FilterInputStream(data) { override fun available() = 0 })
            }

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                queued.forEach { view.evaluateJavascript(it, null) }
                queued.clear()
            }
        }
        loadDataWithBaseURL("http://$nodeAddr/", "<!doctype html><script src=\"$DIR/engine.js\"></script>", "text/html", "utf-8", null)
    }

    /** Calls engine method [method] with [args]; [done] gets its JSON answer on the main thread. */
    override fun call(method: String, args: JSONArray, done: (Result<String>) -> Unit) {
        callTracked(method, args, done)
    }

    private fun callTracked(method: String, args: JSONArray, done: (Result<String>) -> Unit): Int {
        val id = ++nextId
        pending[id] = done
        val js = "LiliputEngine.call($id, ${JSONObject.quote(method)}, ${JSONObject.quote(args.toString())})"
        if (ready) web.evaluateJavascript(js, null) else queued += js
        return id
    }

    private fun cancel(id: Int) {
        pending.remove(id)
    }

    /** The page itself: during a video call it is the call's picture, which the screen shows. */
    val view: WebView get() = web

    fun destroy() {
        pending.clear()
        web.destroy()
    }

    /** Lightweight handle to the shared warm RPC engine; removes pending callbacks when released. */
    class Session internal constructor(private val engine: LiliputEngine) : RpcCaller {
        private val inflight = HashSet<Int>()
        private var released = false

        override fun call(method: String, args: JSONArray, done: (Result<String>) -> Unit) {
            if (released) return
            var reqId = 0
            reqId = engine.callTracked(method, args) { res ->
                inflight.remove(reqId)
                if (!released) done(res)
            }
            inflight.add(reqId)
        }

        fun release() {
            if (released) return
            released = true
            inflight.forEach { engine.cancel(it) }
            inflight.clear()
            releaseShared(engine)
        }
    }

    companion object {
        private const val DIR = "/liliput-engine"
        private val files = java.util.concurrent.ConcurrentHashMap<String, android.net.Uri>()
        private var nextFile = 0

        /** Lets the engine fetch [uri] at the returned path, until [unshareFile]. */
        fun shareFile(uri: android.net.Uri): String = "$DIR/file/${++nextFile}".also { files[it] = uri }
        fun unshareFile(path: String) { files.remove(path) }

        private val outputs = java.util.concurrent.ConcurrentHashMap<String, java.io.OutputStream>()

        /** Lets the engine write to [out] under the returned path, until [closeOutput]. */
        fun openOutput(out: java.io.OutputStream): String = "out/${++nextFile}".also { outputs[it] = out }
        fun closeOutput(path: String) = runCatching { outputs.remove(path)?.close() }.isSuccess

        private const val IDLE_DESTROY_MS = 5 * 60_000L
        private val mainHandler = Handler(Looper.getMainLooper())
        private var shared: LiliputEngine? = null
        private var sharedSessions = 0
        private val idleDestroy = Runnable {
            if (sharedSessions == 0) {
                shared?.destroy()
                shared = null
            }
        }

        /** Acquires a session on a shared warm WebView engine (recreated if the node address changed). */
        fun acquire(context: Context): Session {
            mainHandler.removeCallbacks(idleDestroy)
            val app = context.applicationContext
            val addr = FreenetNode.address(app)
            val cur = shared
            val target = if (cur != null && cur.nodeAddr == addr) {
                cur
            } else {
                cur?.destroy()
                LiliputEngine(app).also { shared = it }
            }
            sharedSessions++
            return Session(target)
        }

        private fun releaseShared(engine: LiliputEngine) {
            if (shared === engine) {
                sharedSessions = maxOf(0, sharedSessions - 1)
                if (sharedSessions == 0) {
                    mainHandler.removeCallbacks(idleDestroy)
                    mainHandler.postDelayed(idleDestroy, IDLE_DESTROY_MS)
                }
            }
        }
    }
}
