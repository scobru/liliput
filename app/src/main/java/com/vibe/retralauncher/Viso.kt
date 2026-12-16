package com.vibe.retralauncher

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Sign in with Viso": opens Viso on the Freenet node in a full-screen WebView; Viso sends the user back to the app's
 * address with the persona, its signature and the app key it derives (key=v1), which the engine checks and opens.
 */
object VisoSignIn {
    const val VISO = "GzHy3jnEtj26EoGqMsBpoawcY378hK9kp91rTcNYiAac"

    /** [appKey]: the app's web contract key (Orto), or null for Radica. [status] shows progress; null clears it. */
    fun start(a: Activity, engine: LiliputEngine, appKey: String?, status: (String?) -> Unit, done: (Result<JSONObject>) -> Unit) {
        val node = a.getSharedPreferences("freenet", Activity.MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)
        status("Opening Viso…")
        val args = JSONArray().put(node).put(VISO).apply { if (appKey != null) put(appKey) }
        engine.call("visoStart", args) { r ->
            status(null)
            r.onSuccess { s -> show(a, engine, JSONObject(s), status, done) }.onFailure { done(Result.failure(it)) }
        }
    }

    private fun show(a: Activity, engine: LiliputEngine, start: JSONObject, status: (String?) -> Unit, done: (Result<JSONObject>) -> Unit) {
        val back = start.getString("returnUrl")
        val pending = start.getJSONObject("pending")
        val dialog = Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar)
        val web = WebView(a)
        var caught = false
        fun catch(url: String): Boolean {
            if (caught || !url.startsWith(back) || !url.contains("viso=")) return false
            caught = true
            dialog.dismiss()
            status("Checking Viso's answer…")
            engine.call("visoFinish", JSONArray().put(url).put(pending)) { r ->
                status(null)
                done(r.map { JSONObject(it) })
            }
            return true
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = catch(request.url.toString())
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { if (catch(url)) view.stopLoading() }
        }
        dialog.setContentView(web)
        dialog.setOnDismissListener { web.destroy() }
        web.loadUrl(start.getString("url"))
        dialog.show()
    }
}
