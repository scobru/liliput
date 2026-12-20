package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray

/**
 * A Liliput call (CallService holds it): ringing, answering, the call itself and, in a video call, its picture.
 * Shown over the lock screen for an incoming call. Started with [PEER] (and [MEDIA]) it places the call.
 */
class CallActivity : LcdScreen() {
    companion object {
        const val PEER = "peer"
        const val MEDIA = "media"
        private const val PERMISSIONS = 8

        /** Call [peer]; [media] "video" for a video call. */
        fun start(c: Context, peer: String, media: String) =
            c.startActivity(Intent(c, CallActivity::class.java).putExtra(PEER, peer).putExtra(MEDIA, media))

        fun endedText(c: Context, name: String, reason: String) = when (reason) {
            "declined" -> c.t("{0} declined", name)
            "busy" -> c.t("{0} is in another call", name)
            "timeout" -> c.t("No answer")
            "unsupported" -> c.t("{0} cannot take this call (in Radica: Settings, calls over libp2p)", name)
            "failed" -> c.t("The call could not connect")
            "answered elsewhere" -> c.t("Answered on another device")
            else -> c.t("Call ended")
        }
    }

    override val screenTitle = "Call"
    private val tick = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() { check(); tick.postDelayed(this, 500) }
    }
    private var shown = ""
    private var waiting = false // placing or answering: no state to show yet
    private var holding = false
    private var afterPermissions: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val peer = intent.getStringExtra(PEER) ?: return
        val media = intent.getStringExtra(MEDIA) ?: "audio"
        if (CallService.engine == null && CallService.possible(this)) {
            holding = true
            CallService.hold(this)
        }
        waiting = true
        withPermissions(media) { act("callStart", JSONArray().put(peer).put(media)) }
    }

    override fun onResume() {
        super.onResume()
        tick.post(poll)
    }

    override fun onPause() {
        tick.removeCallbacks(poll)
        super.onPause()
    }

    private fun check() {
        CallService.ended?.let { e ->
            CallService.ended = null
            if (!waiting) { toast(endedText(this, CallLog.personName(this, e.optString("peer")), e.optString("reason"))); return finish() }
        }
        val s = CallService.state
        val key = "${s.optString("state")}|${s.optString("peer")}|${s.optString("media")}|${s.optBoolean("muted")}|${s.optBoolean("cameraOff")}|${s.optString("facing")}|${s.optBoolean("peerSetup")}|${CallService.speakerOn}"
        if (key == shown) return
        shown = key
        if (s.optString("state") != "idle") waiting = false
        if (s.optString("state") == "idle" && !waiting) return finish()
        render()
    }

    override fun build() {
        val s = CallService.state
        val state = s.optString("state")
        val name = CallLog.personName(this, s.optString("peer"))
        val video = s.optString("media") == "video"
        val muted = s.optBoolean("muted")
        val cameraOff = s.optBoolean("cameraOff")
        val peerSetup = s.optBoolean("peerSetup")
        val box = Lcd.box(this, p, if (video) t("Video call") else t("Call"))
        if (state == "idle") {
            box.addView(Lcd.wrapped(this, if (waiting) t("Starting the call…") else t("No call."), p.fg))
            return add(box)
        }
        box.addView(Lcd.wrapped(this, when (state) {
            "ringing" -> if (peerSetup) t("Calling {0}… (starting calls)", name) else t("Calling {0}…", name)
            "incoming" -> if (video) t("{0} is calling (video)", name) else t("{0} is calling", name)
            "connecting" -> t("Connecting to {0}…", name)
            else -> t("In a call with {0}", name)
        }, p.fg))
        val engine = CallService.engine
        if (video && state != "incoming" && engine != null) {
            // the engine's page draws the call (their video, ours in a corner): shown here while the call lasts
            val picture = engine.view
            (picture.parent as? ViewGroup)?.removeView(picture)
            box.addView(picture, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                resources.displayMetrics.heightPixels * 11 / 20).apply { topMargin = Lcd.dp(this@CallActivity, 6) })
        }
        if (state == "ringing" || state == "connecting" || state == "connected") {
            val muteLbl = if (muted) t("Unmute") else t("Mute")
            val spkLbl = if (CallService.speakerOn) t("Speaker") else t("Earpiece")
            box.addView(Lcd.keyRow(this, p, listOf(muteLbl, spkLbl), 15f) { key ->
                if (key == muteLbl) act("callSetMuted", JSONArray().put(!muted))
                else {
                    CallService.setSpeaker(this, !CallService.speakerOn)
                    render()
                }
            })
            if (video) {
                val camLbl = if (cameraOff) t("Camera on") else t("Camera off")
                val flipLbl = t("Flip camera")
                box.addView(Lcd.keyRow(this, p, listOf(camLbl, flipLbl), 15f) { key ->
                    if (key == camLbl) act("callSetCameraOff", JSONArray().put(!cameraOff))
                    else act("callSwitchCamera", JSONArray())
                })
            }
        }
        val keys = when {
            state != "incoming" -> listOf(t("Hang up"))
            video -> listOf(t("Video"), t("Voice"), t("Decline"))
            else -> listOf(t("Answer"), t("Decline"))
        }
        box.addView(Lcd.keyRow(this, p, keys, 18f) { key ->
            if (key == t("Decline") || key == t("Hang up")) return@keyRow act("callHangup", JSONArray())
            val media = if (key == t("Video")) "video" else "audio"
            withPermissions(media) { waiting = true; act("callAnswer", JSONArray().put(media)) }
        })
        add(box)
    }

    private fun act(method: String, args: JSONArray, retries: Int = 25) {
        val engine = CallService.engine
        if (engine == null) {
            if (holding && retries > 0) {
                tick.postDelayed({ if (!isDestroyed) act(method, args, retries - 1) }, 200)
                return
            }
            toast(t("Calls are off: open Calls"))
            return finish()
        }
        engine.call(method, args) { r ->
            r.onFailure { e -> toast(t("Call failed: {0}", e.message)); if (!isDestroyed) finish() }
        }
    }

    /** The microphone, and the camera for a video call, then [go]. */
    private fun withPermissions(media: String, go: () -> Unit) {
        val needed = listOfNotNull(android.Manifest.permission.RECORD_AUDIO, if (media == "video") android.Manifest.permission.CAMERA else null)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) return go()
        afterPermissions = go
        requestPermissions(needed.toTypedArray(), PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSIONS) return
        val go = afterPermissions
        afterPermissions = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) go?.invoke()
        else {
            toast(t("Calls need the microphone (and the camera for video)"))
            if (CallService.state.optString("state") == "idle") finish() else waiting = false
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        tick.removeCallbacks(poll)
        if (holding) CallService.release(this)
        // the picture goes back to the unseen engine, off this screen
        CallService.engine?.view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        super.onDestroy()
    }
}
