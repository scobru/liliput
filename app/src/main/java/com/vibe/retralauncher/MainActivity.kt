package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private var retroHome: LcdHome? = null
    private var ratioHome: RatioHome? = null
    private var apps: List<AppInfo> = emptyList()
    private var lastAppPkgs: List<String> = emptyList()

    private val clockRunnable = object : Runnable {
        override fun run() {
            ratioHome?.tick() ?: retroHome?.tick()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        WelcomeActivity.once(this)
        CallService.boot(this) // being the launcher, Liliput starts with the phone: calls in the background start here
    }

    override fun onResume() {
        super.onResume()
        if (ThemeManager.modern(this)) {
            retroHome = null
            if (ratioHome == null) ratioHome = RatioHome(this, root)
            ratioHome!!.render(apps)
        } else {
            ratioHome = null
            val pad = Lcd.dp(this, 14)
            root.setPadding(pad, Lcd.dp(this, 18), pad, pad)
            if (retroHome == null) retroHome = LcdHome(this, root)
            retroHome!!.render()
            if (apps.isNotEmpty()) retroHome!!.showApps(apps)
        }
        loadApps()
        Steps.start(this)
        handler.post(clockRunnable)
    }

    override fun onPause() {
        super.onPause()
        Steps.stop(this)
        handler.removeCallbacks(clockRunnable)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LcdHome.REQ_STEPS) Steps.start(this)
        ratioHome?.render() ?: retroHome?.render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // In Ratio Modern mode, Back returns from Tree/Tiles to Root.
        ratioHome?.onBackPressed()
    }

    private fun loadApps() {
        Net.async({ AppLoader.load(this) }) { r ->
            r.getOrNull()?.let { loaded ->
                val pkgs = loaded.map { it.pkg }
                if (pkgs != lastAppPkgs) {
                    apps = loaded
                    lastAppPkgs = pkgs
                    ratioHome?.showApps(loaded) ?: retroHome?.showApps(loaded)
                }
            }
        }
    }
}
