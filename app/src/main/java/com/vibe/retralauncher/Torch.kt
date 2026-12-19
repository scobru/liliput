package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** Torch, plus shortcuts to the switches Android no longer lets other apps flip. */
class TorchActivity : LcdScreen() {
    override val screenTitle = "Torch"
    private val cameras by lazy { getSystemService(Context.CAMERA_SERVICE) as CameraManager }
    private val flashId by lazy {
        runCatching {
            cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        }.getOrNull()
    }
    private var on = false

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == flashId && enabled != on) { on = enabled; render() }
        }
    }

    override fun onResume() {
        super.onResume()
        cameras.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
    }

    override fun onPause() { cameras.unregisterTorchCallback(callback); super.onPause() }

    override fun build() {
        if (flashId == null) {
            add(Lcd.text(this, t("This phone has no flash"), 16f, p.dim))
        } else {
            add(Lcd.text(this, if (on) t("ON") else t("OFF"), 72f, p.fg).apply { centered = true })
            add(Lcd.keyRow(this, p, listOf(if (on) t("Turn off") else t("Turn on")), 28f) {
                runCatching { cameras.setTorchMode(flashId!!, !on) }
            })
        }

        val quick = Lcd.box(this, p, t("Quick settings"))
        fun link(label: String, value: String, intent: Intent) = quick.addView(Lcd.row(this, p, label, "$value >") { Calls.open(this, intent) })
        link("Wi-Fi", "", Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
        link(t("Mobile data"), "", Intent(
            if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS))
        link("Bluetooth", "", Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        if (Build.VERSION.SDK_INT >= 29) link(t("Volume"), "", Intent(Settings.Panel.ACTION_VOLUME))
        link(t("Brightness"), "", Intent(Settings.ACTION_DISPLAY_SETTINGS))
        if (NotifyService.connected()) {
            quick.addView(Lcd.row(this, p, t("Do not disturb"), if (NotifyService.dndOn()) t("on") else t("off")) {
                NotifyService.setDnd(!NotifyService.dndOn()); root.postDelayed({ render() }, 300)
            })
        } else {
            link(t("Do not disturb"), t("needs notification access"), Intent(this, NotificationsActivity::class.java))
        }
        add(quick)
    }
}
