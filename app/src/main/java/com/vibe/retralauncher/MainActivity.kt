package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper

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
        setContentView(R.layout.activity_home_lcd)
        home = LcdHome(this)
    }

    override fun onResume() {
        super.onResume()
        home.applyTheme()
        loadApps()
        handler.post(clockRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(clockRunnable)
    }

    override fun onBackPressed() {
        // Home screen: ignore back so the launcher stays.
    }

    private fun loadApps() {
        Thread {
            val loaded = AppLoader.load(this)
            runOnUiThread { home.showApps(loaded) }
        }.start()
    }
}
