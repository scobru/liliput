package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private var ratioHome: RatioHome? = null
    private var apps: List<AppInfo> = emptyList()
    private var lastAppPkgs: List<String> = emptyList()

    private val badgeListener: () -> Unit = {
        if (!isDestroyed && !isFinishing) ratioHome?.onBadgesChanged()
    }

    private val mediaListener: () -> Unit = {
        if (!isDestroyed && !isFinishing) ratioHome?.onMediaChanged()
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            ratioHome?.tick()
            val delay = if (RatioClockPrefs.showSeconds(this@MainActivity) || Pomodoro.isRunning(this@MainActivity)) {
                1_000L
            } else {
                (60_000L - (System.currentTimeMillis() % 60_000L)).coerceIn(500L, 60_000L)
            }
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemApps.migrate(this) // Phone, Clock, Music… mini apps gave way to the phone's own apps
        AppLoader.peek(this)?.let {
            apps = it
            lastAppPkgs = it.map { a -> a.pkg }
        }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        WelcomeActivity.once(this)
        CallService.boot(this) // being the launcher, Liliput starts with the phone: calls in the background start here
    }

    override fun onResume() {
        super.onResume()
        if (ratioHome == null) {
            ratioHome = RatioHome(this, root).apply {
                onClockRateChanged = {
                    handler.removeCallbacks(clockRunnable)
                    handler.post(clockRunnable)
                }
            }
        }
        BadgeCounts.addListener(badgeListener)
        RatioMedia.addListener(mediaListener)
        ratioHome!!.render(apps)
        loadApps()
        handler.post(clockRunnable)
        Updater.checkDaily(applicationContext) { if (!isDestroyed) ratioHome?.render() }
        WeeklyBackup.runIfDue(this)
    }

    override fun onPause() {
        super.onPause()
        BadgeCounts.removeListener(badgeListener)
        RatioMedia.removeListener(mediaListener)
        handler.removeCallbacks(clockRunnable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        ratioHome?.render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Back returns from Tree/Tiles to Root.
        ratioHome?.onBackPressed()
    }

    private fun loadApps() {
        Net.async({ AppLoader.load(this) }) { r ->
            r.getOrNull()?.let { loaded ->
                val pkgs = loaded.map { it.pkg }
                if (pkgs != lastAppPkgs) {
                    apps = loaded
                    lastAppPkgs = pkgs
                    ratioHome?.showApps(loaded)
                }
            }
        }
    }
}
