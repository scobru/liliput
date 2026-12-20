package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Sites saved as apps: listed with your apps, pinnable to Home, opened inside Liliput. */
object WebApps {
    const val PREFIX = "web:"

    private fun prefs(c: Context) = c.getSharedPreferences("webapps", Context.MODE_PRIVATE)

    fun list(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString("list", "[]")) }.getOrDefault(JSONArray())

    private fun save(c: Context, a: JSONArray) {
        prefs(c).edit().putString("list", a.toString()).apply()
        AppLoader.invalidate()
    }

    fun intent(c: Context, name: String, url: String): Intent =
        Intent(c, FreenetWebActivity::class.java).putExtra("name", name).putExtra("url", url)

    fun infos(c: Context): List<AppInfo> {
        val a = list(c)
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val name = o.getString("name"); val url = o.getString("url")
            AppInfo(name, intent(c, name, url), PREFIX + url)
        }
    }

    /** Saves the site (replacing one with the same address) and pins it to Home when there is room. */
    fun add(c: Context, name: String, url: String): Boolean {
        remove(c, PREFIX + url)
        save(c, list(c).put(JSONObject().put("name", name).put("url", url)))
        return ThemeManager.togglePin(c, PREFIX + url)
    }

    fun remove(c: Context, key: String) {
        val a = list(c)
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (PREFIX + it.getString("url") != key) out.put(it) }
        save(c, out)
        if (key in ThemeManager.pins(c)) ThemeManager.togglePin(c, key)
    }
}

/** Web mini app: add a site by name and address; each one becomes an app. */
class WebActivity : LcdScreen() {
    override val screenTitle = "Web"

    override fun build() {
        val sites = WebApps.list(this)
        val box = Lcd.box(this, p, t("Web apps"))
        for (i in 0 until sites.length()) {
            val s = sites.getJSONObject(i)
            val name = s.getString("name"); val url = s.getString("url")
            box.addView(Lcd.row(this, p, name.take(26), ">") { startActivity(WebApps.intent(this, name, url)) }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@WebActivity, t("Remove {0}?", name)) { WebApps.remove(this@WebActivity, WebApps.PREFIX + url); render() }
                    true
                }
            })
        }
        box.addView(Lcd.text(this, if (sites.length() == 0) t("No sites yet. Add one below.") else t("Long-press a site to remove it"), 13f, p.dim))
        add(box)

        val addBox = Lcd.box(this, p, t("Add a site"))
        val name = Lcd.input(this, p, t("Name"))
        val address = Lcd.input(this, p, t("Address, e.g. example.com"))
        addBox.addView(name)
        addBox.addView(address, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@WebActivity, 6) })
        addBox.addView(Lcd.keyRow(this, p, listOf(t("Add")), 15f) {
            val url = WebMath.url(address.text.toString())
            if (url == null) { Toast.makeText(this, t("Type a web address, e.g. example.com"), Toast.LENGTH_SHORT).show(); return@keyRow }
            val label = name.text.toString().trim().ifEmpty { WebMath.name(url) }
            val pinned = WebApps.add(this, label, url)
            Toast.makeText(this, if (pinned) t("{0} added to Home", label) else t("{0} added to Apps (Home is full)", label), Toast.LENGTH_SHORT).show()
            render()
        })
        addBox.addView(Lcd.text(this, t("Sites open inside Liliput; links to other sites open in your browser."), 13f, p.dim))
        add(addBox)
    }
}
