package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs engine/ (bundled as assets/liliput-engine.js) in a WebView that is never shown. Its base URL is the Freenet
 * node set in the Freenet mini app, so the engine's WebSocket to the node is same-origin; the screens stay native.
 */
class LiliputEngine(private val activity: Activity) {
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashMap<Int, (Result<String>) -> Unit>()
    private val queued = mutableListOf<String>()
    private var nextId = 0
    private var ready = false

    private inner class Bridge {
        @JavascriptInterface
        fun done(id: Int, json: String, err: String) = main.post {
            pending.remove(id)?.invoke(if (err.isEmpty()) Result.success(json) else Result.failure(Exception(err)))
        }
    }

    // The only page this WebView loads is the one below: it exposes the bridge to our own script and nothing else.
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private val web = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.mediaPlaybackRequiresUserGesture = false // a call's audio plays without a tap in this unseen page
        webChromeClient = object : android.webkit.WebChromeClient() {
            // calls.js asks for the microphone (and the camera); only our own page runs here, and only with Android's permission
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                fun has(p: String) = activity.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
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
                    "$DIR/engine.js" -> WebResourceResponse("application/javascript", "utf-8", activity.assets.open("liliput-engine.js"))
                    "$DIR/log.wasm" -> WebResourceResponse("application/wasm", null, activity.assets.open("log.wasm"))
                    "$DIR/feed.wasm" -> WebResourceResponse("application/wasm", null, activity.assets.open("feed.wasm"))
                    "$DIR/orto_vault.wasm" -> WebResourceResponse("application/wasm", null, activity.assets.open("orto_vault.wasm"))
                    else -> null
                }

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                queued.forEach { view.evaluateJavascript(it, null) }
                queued.clear()
            }
        }
        val node = activity.getSharedPreferences("freenet", Activity.MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)
        loadDataWithBaseURL("http://$node/", "<!doctype html><script src=\"$DIR/engine.js\"></script>", "text/html", "utf-8", null)
    }

    /** Calls engine method [method] with [args]; [done] gets its JSON answer on the main thread. */
    fun call(method: String, args: JSONArray, done: (Result<String>) -> Unit) {
        val id = ++nextId
        pending[id] = done
        val js = "LiliputEngine.call($id, ${JSONObject.quote(method)}, ${JSONObject.quote(args.toString())})"
        if (ready) web.evaluateJavascript(js, null) else queued += js
    }

    /** The page itself: during a video call it is the call's picture, which the screen shows. */
    val view: WebView get() = web

    fun destroy() {
        pending.clear()
        web.destroy()
    }

    companion object {
        private const val DIR = "/liliput-engine"
    }
}
