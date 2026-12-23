package com.vibe.retralauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Liliput's calls, outside any screen: the engine (calls.js) in its own unseen page, the call node (RtcService) and
 * the inbox watch. It runs while Messages is open, while a call lasts, and always with "Calls in background" on; it
 * rings for an incoming call and opens [CallActivity]. Main process only: the screens use [engine] directly.
 */
class CallService : Service() {
    companion object {
        private const val ID = 7
        private const val RELEASE = "release"
        const val DECLINE = "decline"
        const val HANGUP = "hangup"

        /** The engine that holds the call, while this service runs (main thread). */
        var engine: LiliputEngine? = null
            private set
        /** The latest callState: { state, peer, media, since }. */
        var state: JSONObject = JSONObject().put("state", "idle")
            private set
        /** How the last call ended, { peer, reason }, until a screen shows it. */
        var ended: JSONObject? = null
        @Volatile var speakerOn: Boolean = true
            private set
        private var screens = 0 // open Messages screens

        @Suppress("DEPRECATION")
        fun setSpeaker(c: Context, on: Boolean) {
            speakerOn = on
            runCatching {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.mode = if (on) AudioManager.MODE_NORMAL else AudioManager.MODE_IN_COMMUNICATION
                am.isSpeakerphoneOn = on
            }
        }

        @Suppress("DEPRECATION")
        fun resetAudioMode(c: Context) {
            speakerOn = true
            runCatching {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.isSpeakerphoneOn = false
                am.mode = AudioManager.MODE_NORMAL
            }
        }

        private fun prefs(c: Context) = c.getSharedPreferences("calls", Context.MODE_PRIVATE)
        fun background(c: Context) = prefs(c).getBoolean("background", false)
        fun relay(c: Context) = prefs(c).getBoolean("relay", true)
        fun setBackground(c: Context, on: Boolean) { prefs(c).edit().putBoolean("background", on).apply(); send(c, RELEASE) }
        fun setRelay(c: Context, on: Boolean) = prefs(c).edit().putBoolean("relay", on).commit()

        /** Calls can run: the call node is in this APK and there is a Messages number. */
        fun possible(c: Context) = RtcService.available(c) && MessagesKey.who(c) != null

        /** Messages opened: calls on until [release]. */
        fun hold(c: Context) { screens++; send(c, null) }
        fun release(c: Context) { screens = maxOf(0, screens - 1); send(c, RELEASE) }

        /** At Liliput's start (the launcher): calls on if they run in the background. */
        fun boot(c: Context) { if (background(c)) send(c, null) }

        fun send(c: Context, action: String?) {
            if (!possible(c)) return
            if (engine == null && action == RELEASE && !background(c) && screens == 0) return
            val i = Intent(c, CallService::class.java).setAction(action)
            runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
        }
    }

    private val tick = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() { pollState(); tick.postDelayed(this, 1000) }
    }
    private var watched = "" // the identity the engine listens for
    private var shown = ""
    private var ringtone: Ringtone? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var activePeer = ""
    private var activeMedia = "audio"
    private var activeDir = ""
    private var wasConnected = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground()
        val who = MessagesKey.who(this)
        if (who == null || !RtcService.available(this)) { shutdown(); return START_NOT_STICKY }
        if (engine == null) {
            engine = LiliputEngine(applicationContext)
            RtcService.start(this)
            // calls arrive through the inbox on Freenet: in the background Liliput's own node has to run too
            if (background(this) && FreenetNode.address(this) == FreenetMath.DEFAULT_NODE && NodeService.available(this) && !NodeService.running)
                runCatching { NodeService.start(this) }
            tick.post(poll)
        }
        if (who.toString() != watched) { // first start, or a new number in Identity
            watched = who.toString()
            engine!!.call("callWatch", JSONArray().put(who).put(RtcService.URL).put(RtcService.token(this))) {}
        }
        when (intent?.action) {
            DECLINE, HANGUP -> engine!!.call("callHangup", JSONArray()) {}
            RELEASE -> stopIfUnwanted()
        }
        return START_STICKY
    }

    private fun idle() = state.optString("state") !in listOf("ringing", "incoming", "connecting", "connected")

    private fun stopIfUnwanted() { if (idle() && screens == 0 && !background(this)) shutdown() }

    private fun pollState() = engine?.call("callState", JSONArray()) { r ->
        val s = r.getOrNull()?.let { JSONObject(it) } ?: return@call
        s.optJSONObject("inboxPeers")?.let { MessageNotice.show(this, MessagesCache.onInboxPeers(this, MessagesKey.number(this), it)) }
        val nextSt = s.optString("state")
        when (nextSt) {
            "ringing" -> {
                if (activeDir != "out") { activeDir = "out"; wasConnected = false }
                s.optString("peer").takeIf { it.isNotEmpty() }?.let { activePeer = it }
                s.optString("media").takeIf { it.isNotEmpty() }?.let { activeMedia = it }
            }
            "incoming" -> {
                if (activeDir != "in") { activeDir = "in"; wasConnected = false }
                s.optString("peer").takeIf { it.isNotEmpty() }?.let { activePeer = it }
                s.optString("media").takeIf { it.isNotEmpty() }?.let { activeMedia = it }
            }
            "connecting" -> {
                if (activeDir.isEmpty()) activeDir = "out"
                s.optString("peer").takeIf { it.isNotEmpty() }?.let { activePeer = it }
                s.optString("media").takeIf { it.isNotEmpty() }?.let { activeMedia = it }
            }
            "connected" -> {
                wasConnected = true
                s.optString("peer").takeIf { it.isNotEmpty() }?.let { activePeer = it }
                s.optString("media").takeIf { it.isNotEmpty() }?.let { activeMedia = it }
            }
        }
        if (nextSt == "ended") {
            val peer = s.optString("peer").ifEmpty { activePeer }
            val reason = s.optString("reason")
            if (peer.isNotEmpty()) {
                val dir = if (activeDir == "in" && !wasConnected && reason in listOf("timeout", "ended")) "missed"
                    else activeDir.ifEmpty { "out" }
                CallLog.record(this, peer, activeMedia, dir, reason)
            }
            activeDir = ""; activePeer = ""; activeMedia = "audio"; wasConnected = false
            ended = s
            state = JSONObject().put("state", "idle")
        } else {
            if (nextSt == "idle") { activeDir = ""; activePeer = ""; activeMedia = "audio"; wasConnected = false }
            state = s
        }
        val key = state.optString("state") + state.optString("peer")
        if (key == shown) return@call
        shown = key
        val st = state.optString("state")
        ring(st == "incoming")
        if (idle()) {
            releaseCallLocks()
            resetAudioMode(this)
        } else {
            acquireCallLocks()
        }
        foreground()
        // a screen to answer on: shown at once while Liliput is on screen, else the notification's full-screen intent
        if (st == "incoming") runCatching { startActivity(Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (idle()) stopIfUnwanted()
    }

    @Suppress("DEPRECATION")
    private fun acquireCallLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Liliput:call").apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(4 * 3600_000L)
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "Liliput:callWifi").apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) wifiLock?.acquire()
        }
    }

    private fun releaseCallLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun ring(on: Boolean) {
        if (on && ringtone == null) ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        if (!on) { ringtone?.stop(); ringtone = null }
    }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        val st = state.optString("state")
        val name = CallLog.personName(this, state.optString("peer"))
        val incoming = st == "incoming"
        val screen = PendingIntent.getActivity(this, 0, Intent(this, if (idle()) CallsActivity::class.java else CallActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val channel = if (incoming) "ring" else "calls"
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("calls", t("Calls"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel("ring", t("Incoming calls"), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // the service rings itself, until the call is answered or ends
            })
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this).setPriority(if (incoming) Notification.PRIORITY_MAX else Notification.PRIORITY_LOW)
        }
        fun action(label: String, act: String) = Notification.Action.Builder(null, label,
            PendingIntent.getService(this, act.length, Intent(this, CallService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE)).build()
        builder.setSmallIcon(R.drawable.ic_launcher).setContentIntent(screen).setOngoing(true)
        when {
            incoming -> builder.setContentTitle(if (state.optString("media") == "video") t("{0} is calling (video)", name) else t("{0} is calling", name))
                .setContentText(t("Tap to answer")).setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(screen, true).addAction(action(t("Decline"), DECLINE))
            !idle() -> builder.setContentTitle(if (st == "ringing") t("Calling {0}…", name) else t("Call with {0}", name))
                .setContentText(t("Tap to open the call")).setCategory(Notification.CATEGORY_CALL).addAction(action(t("Hang up"), HANGUP))
            else -> builder.setContentTitle(t("Liliput calls on"))
                .setContentText(if (background(this)) t("Ready for calls") + (if (relay(this)) t(", relaying for others when reachable") else "") else t("While Calls or Messages is open"))
        }
        val n = builder.build()
        if (Build.VERSION.SDK_INT < 29) return startForeground(ID, n)
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // in a call, the microphone (and camera) keep working with Liliput off screen; Android allows asking for that
        // only while Liliput is on screen (answering on CallActivity), so off screen it stays a plain service
        val media = when {
            st != "connecting" && st != "connected" && st != "ringing" -> 0
            state.optString("media") == "video" -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (media == 0 || runCatching { startForeground(ID, n, special or media) }.isFailure) {
            if (special != 0) startForeground(ID, n, special) else startForeground(ID, n)
        }
    }

    private fun shutdown() {
        tick.removeCallbacks(poll)
        ring(false)
        releaseCallLocks()
        resetAudioMode(this)
        engine?.let { it.call("callUnwatch", JSONArray()) {}; it.destroy() }
        engine = null
        watched = ""
        state = JSONObject().put("state", "idle")
        RtcService.stop(this)
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        if (engine != null) shutdown()
        super.onDestroy()
    }
}
