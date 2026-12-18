package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var home: LcdHome

    private val clockRunnable = object : Runnable {
        override fun run() {
            home.tick()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Lcd.dp(this@MainActivity, 14)
            setPadding(pad, Lcd.dp(this@MainActivity, 18), pad, pad)
        }
        setContentView(root)
        home = LcdHome(this, root)
        WelcomeActivity.once(this)
        CallService.boot(this) // being the launcher, Liliput starts with the phone: calls in the background start here
    }

    override fun onResume() {
        super.onResume()
        home.render()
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
        home.render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Home screen: ignore back so the launcher stays.
    }

    private fun loadApps() {
        Net.async({ AppLoader.load(this) }) { r -> r.getOrNull()?.let { home.showApps(it) } }
    }
}
