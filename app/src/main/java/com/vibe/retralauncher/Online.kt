package com.vibe.retralauncher

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Currency: 160+ currencies, rates refreshed daily and kept for offline use. */
class CurrencyActivity : LcdScreen() {
    override val screenTitle = "Currency"
    private val prefs by lazy { getSharedPreferences("currency", Context.MODE_PRIVATE) }
    private var amount = "1"

    override fun build() {
        refreshIfOld()
        val data = prefs.getString("data", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val rates = data?.optJSONObject("rates")
        if (rates == null) {
            add(Lcd.text(this, t("Downloading rates… needs internet once."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Retry"))) { prefs.edit().remove("at").apply(); render() })
            return
        }
        val codes = rates.keys().asSequence().sorted().toList()
        val from = prefs.getString("from", "EUR")!!
        val to = prefs.getString("to", "USD")!!

        val result = Lcd.text(this, "", 34f, p.fg)
        fun update() {
            val v = amount.replace(',', '.').toDoubleOrNull()
            val a = rates.optDouble(from)
            val b = rates.optDouble(to)
            result.setText(if (v == null || a.isNaN() || b.isNaN()) "--" else String.format(Locale.US, "%,.2f %s", v / a * b, to))
        }
        val box = Lcd.box(this, p, t("Convert"))
        box.addView(Lcd.row(this, p, t("From"), "$from >") { pick(codes) { prefs.edit().putString("from", it).apply(); render() } })
        box.addView(Lcd.row(this, p, t("To"), "$to >") { pick(codes) { prefs.edit().putString("to", it).apply(); render() } })
        box.addView(Lcd.row(this, p, t("Swap"), "<>") { prefs.edit().putString("from", to).putString("to", from).apply(); render() })
        add(box)
        add(Lcd.input(this, p, t("Amount")).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(amount)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { amount = s.toString(); update() }
            })
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Lcd.dp(this@CurrencyActivity, 10) }
        })
        add(result)
        add(Lcd.text(this, t("Rates: {0}", data.optString("time_last_update_utc").take(16)), 13f, p.dim))
        update()
    }

    private fun pick(codes: List<String>, chosen: (String) -> Unit) {
        AlertDialog.Builder(this).setItems(codes.toTypedArray()) { _, i -> chosen(codes[i]) }.show()
    }

    private fun refreshIfOld() {
        if (System.currentTimeMillis() - prefs.getLong("at", 0) < 12 * 3_600_000L) return
        prefs.edit().putLong("at", System.currentTimeMillis()).apply()
        Net.async({ Net.get("https://open.er-api.com/v6/latest/USD").also { JSONObject(it).getJSONObject("rates") } }) { r ->
            r.onSuccess { prefs.edit().putString("data", it).apply(); render() }
                .onFailure { if (!prefs.contains("data")) prefs.edit().remove("at").apply() }
        }
    }
}

/** Radio: internet stations near you or anywhere, six presets and a sleep timer. */
class RadioActivity : LcdScreen() {
    override val screenTitle = "Radio"
    private val prefs by lazy { getSharedPreferences("radio", Context.MODE_PRIVATE) }
    private var results: List<Pair<String, String>> = emptyList()
    private var query = ""
    private var status = ""

    override fun build() {
        val now = Lcd.box(this, p, t("Now playing"))
        now.addView(Lcd.row(this, p, RadioService.playing ?: t("Nothing"), status))
        trackView = Lcd.text(this, RadioService.track ?: "", 14f, p.dim).also { now.addView(it) }
        now.addView(Lcd.keyRow(this, p, listOf(t("Stop"), t("Sleep: {0}", t(RadioService.sleepLabel())))) { key ->
            if (key == t("Stop")) startService(Intent(this, RadioService::class.java).setAction(RadioService.STOP))
            else startService(Intent(this, RadioService::class.java).setAction(RadioService.SLEEP))
            root.postDelayed({ render() }, 300)
        })
        add(now)

        val presets = presets()
        val pre = Lcd.box(this, p, t("Presets ({0}/6)", presets.length()))
        for (i in 0 until presets.length()) {
            val st = presets.getJSONObject(i)
            pre.addView(Lcd.row(this, p, "${i + 1}  " + st.getString("name").take(26), ">") {
                play(st.getString("name"), st.getString("url"))
            }.apply {
                setOnLongClickListener { presets.remove(i); savePresets(presets); render(); true }
            })
        }
        if (presets.length() == 0) pre.addView(Lcd.text(this, t("Long-press a station below to save it"), 14f, p.dim))
        add(pre)

        val spore = Lcd.box(this, p, "SporeFM")
        if (sporeChannels.isEmpty() && sporeNote.isEmpty()) loadSpore()
        sporeChannels.forEach { (id, name) ->
            spore.addView(Lcd.row(this, p, name.take(30), ">") { playSpore(id, "SporeFM $name") })
        }
        spore.addView(Lcd.text(this, if (sporeChannels.isEmpty()) sporeNote else t("Creative Commons music, in sync for every listener"), 14f, p.dim))
        spore.addView(Lcd.text(this, t("Provided by sporefm.scobrudot.dev"), 14f, p.dim))
        add(spore)

        val find = Lcd.box(this, p, t("Find stations"))
        val field = Lcd.input(this, p, t("Name, e.g. jazz")).apply { setText(query) }
        find.addView(field)
        find.addView(Lcd.keyRow(this, p, listOf(t("Search"), t("Near me"))) { key ->
            query = field.text.toString().trim()
            val country = Locale.getDefault().country.ifEmpty { "US" }
            val filter = if (key == t("Near me") || query.isEmpty()) "countrycode=$country" else "name=" + Net.enc(query)
            search(filter)
        })
        results.forEach { (name, url) ->
            find.addView(Lcd.row(this, p, name.take(30), "") { play(name, url) }.apply {
                setOnLongClickListener {
                    if (presets.length() >= 6) Toast.makeText(this@RadioActivity, t("Six presets max"), Toast.LENGTH_SHORT).show()
                    else {
                        presets.put(JSONObject().put("name", name).put("url", url)); savePresets(presets)
                        Toast.makeText(this@RadioActivity, t("Saved"), Toast.LENGTH_SHORT).show(); render()
                    }
                    true
                }
            })
        }
        add(find)
    }

    private fun search(filter: String) {
        status = t("searching…"); render()
        Net.async({
            val arr = JSONArray(Net.get("https://de1.api.radio-browser.info/json/stations/search?hidebroken=true" +
                "&order=clickcount&reverse=true&limit=30&$filter"))
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optString("url_resolved").startsWith("http") }
                .map { it.getString("name").trim() to it.getString("url_resolved") }
        }) { r ->
            results = r.getOrDefault(emptyList())
            status = if (r.isFailure) t("offline?") else ""
            render()
        }
    }

    // Follow SporeFM to the next track in place, so a half-typed search is not lost.
    private var trackView: LcdTextView? = null
    private val tick = object : Runnable {
        override fun run() { trackView?.setText(RadioService.track ?: ""); root.postDelayed(this, 3000) }
    }
    override fun onResume() { super.onResume(); root.postDelayed(tick, 3000) }
    override fun onPause() { root.removeCallbacks(tick); super.onPause() }

    private var sporeNote = ""
    private fun loadSpore() {
        sporeNote = t("Loading channels…")
        Net.async({
            val arr = JSONObject(Net.get("${SporeFm.BASE}/channels.json")).getJSONArray("channels")
            (0 until arr.length()).map { arr.getJSONObject(it) }.map { it.getString("id") to it.optString("name", it.getString("id")) }
        }) { r ->
            r.getOrNull()?.let { sporeChannels = it } ?: run { sporeNote = t("Offline? Reopen Radio to retry") }
            render()
        }
    }

    private fun play(name: String, url: String) =
        start(Intent(this, RadioService::class.java).setAction(RadioService.PLAY).putExtra("name", name).putExtra("url", url))

    private fun playSpore(id: String, name: String) =
        start(Intent(this, RadioService::class.java).setAction(RadioService.PLAY_SPORE).putExtra("name", name).putExtra("channel", id))

    private fun start(i: Intent) {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        status = t("tuning…")
        root.postDelayed({ status = ""; render() }, 1500)
        render()
    }

    companion object {
        /** SporeFM channel id to name, fetched once per process. */
        private var sporeChannels: List<Pair<String, String>> = emptyList()
    }

    private fun presets(): JSONArray = runCatching { JSONArray(prefs.getString("presets", "[]")) }.getOrDefault(JSONArray())
    private fun savePresets(a: JSONArray) = prefs.edit().putString("presets", a.toString()).apply()
}
