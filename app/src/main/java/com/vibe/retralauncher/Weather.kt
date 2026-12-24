package com.vibe.retralauncher

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Open-Meteo forecast for a city chosen in Settings, cached so Home works offline. */
object Weather {
    private const val PREFS = "weather"
    private const val MAX_AGE_MS = 30 * 60_000L

    data class Day(val label: String, val text: String, val max: Int, val min: Int)

    data class Place(val name: String, val country: String, val lat: Double, val lon: Double, val population: Long) {
        /** Country included, so a wrong namesake is easy to spot. */
        val label get() = if (country.isEmpty() || country == name) name else "$name, $country"
    }

    fun city(context: Context): String? = prefs(context).getString("city", null)
    fun fahrenheit(context: Context): Boolean = prefs(context).getBoolean("fahrenheit", false)
    fun unit(context: Context) = if (fahrenheit(context)) "F" else "C"

    fun setFahrenheit(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("fahrenheit", on).remove("data").apply()
    }

    /** Looks the city up, saves it and fetches the forecast. */
    fun setCity(context: Context, name: String, done: (Result<String>) -> Unit) {
        val app = context.applicationContext
        Net.async({
            // City names only match in the requested language: in English "Milano" is a village in Texas.
            val langs = listOf(I18n.activeCode(app), Locale.getDefault().language, "en").distinct()
            val hit = pickPlace(name, langs.flatMap { search(name, it) }) ?: error("City not found")
            prefs(app).edit()
                .putString("city", hit.label)
                .putString("lat", hit.lat.toString())
                .putString("lon", hit.lon.toString())
                .remove("data").apply()
            fetch(app)
            hit.label
        }, done)
    }

    private fun search(name: String, lang: String): List<Place> {
        val res = JSONObject(Net.get("https://geocoding-api.open-meteo.com/v1/search?count=10&language=$lang&name=" + Net.enc(name)))
        val hits = res.optJSONArray("results") ?: return emptyList()
        return (0 until hits.length()).map { hits.getJSONObject(it) }.map {
            Place(it.getString("name"), it.optString("country"), it.getDouble("latitude"), it.getDouble("longitude"), it.optLong("population"))
        }
    }

    /** The biggest place called exactly what was typed (before any ", Country"), else the best match. */
    fun pickPlace(query: String, places: List<Place>): Place? {
        val name = query.substringBefore(',').trim()
        return places.filter { it.name.equals(name, ignoreCase = true) }.maxByOrNull { it.population } ?: places.firstOrNull()
    }

    fun clearCity(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun fetch(context: Context) {
        val p = prefs(context)
        val lat = p.getString("lat", null) ?: return
        val lon = p.getString("lon", null) ?: return
        val unit = if (fahrenheit(context)) "&temperature_unit=fahrenheit" else ""
        val body = Net.get(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code,relative_humidity_2m,wind_speed_10m" +
                "&hourly=temperature_2m" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset" +
                "&timezone=auto&forecast_days=4$unit"
        )
        JSONObject(body) // validate before caching
        p.edit().putString("data", body).putLong("at", System.currentTimeMillis()).apply()
    }

    /** Refreshes in the background when the cache is old; [changed] runs if new data arrived. */
    fun refreshIfStale(context: Context, changed: () -> Unit) {
        val p = prefs(context)
        if (p.getString("lat", null) == null) return
        if (System.currentTimeMillis() - p.getLong("at", 0) < MAX_AGE_MS) return
        p.edit().putLong("at", System.currentTimeMillis()).apply() // no retry storm while offline
        val app = context.applicationContext
        Net.async({ fetch(app) }) { if (it.isSuccess) changed() }
    }

    private fun data(context: Context): JSONObject? =
        prefs(context).getString("data", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun currentTemp(context: Context): Int? =
        data(context)?.optJSONObject("current")?.optDouble("temperature_2m")?.takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }

    fun currentCondition(context: Context): String? =
        currentCode(context)?.let { context.t(describe(it)) }

    fun currentCode(context: Context): Int? =
        data(context)?.optJSONObject("current")?.optInt("weather_code", -1)?.takeIf { it >= 0 }

    fun hourlyTemps(context: Context): List<Float> {
        val arr = data(context)?.optJSONObject("hourly")?.optJSONArray("temperature_2m") ?: return emptyList()
        val count = minOf(24, arr.length())
        return (0 until count).mapNotNull { i ->
            val v = arr.optDouble(i, Double.NaN)
            if (v.isNaN()) null else v.toFloat()
        }
    }

    fun humidity(context: Context): Int? =
        data(context)?.optJSONObject("current")?.optDouble("relative_humidity_2m")?.takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }

    fun windKmh(context: Context): Int? =
        data(context)?.optJSONObject("current")?.optDouble("wind_speed_10m")?.takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }

    fun rainChance(context: Context): Int? =
        data(context)?.optJSONObject("daily")?.optJSONArray("precipitation_probability_max")?.optInt(0, -1)?.takeIf { it >= 0 }

    fun days(context: Context): List<Day> {
        val daily = data(context)?.optJSONObject("daily") ?: return emptyList()
        val dates = daily.getJSONArray("time")
        val parse = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val name = SimpleDateFormat("EEE", I18n.locale(context))
        return (0 until dates.length()).map { i ->
            val label = if (i == 0) context.t("Today") else name.format(parse.parse(dates.getString(i))!!)
            Day(
                label,
                context.t(describe(daily.getJSONArray("weather_code").getInt(i))),
                Math.round(daily.getJSONArray("temperature_2m_max").getDouble(i)).toInt(),
                Math.round(daily.getJSONArray("temperature_2m_min").getDouble(i)).toInt()
            )
        }
    }

    /** Night between today's sunset and sunrise from the forecast, else 19:00-07:00. */
    fun isNight(context: Context): Boolean {
        val now = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val daily = data(context)?.optJSONObject("daily")
        val rise = daily?.optJSONArray("sunrise")?.optString(0)?.substringAfter('T') ?: "07:00"
        val set = daily?.optJSONArray("sunset")?.optString(0)?.substringAfter('T') ?: "19:00"
        return now < rise || now >= set
    }

    /** WMO weather codes, see open-meteo.com/en/docs. */
    fun describe(code: Int): String = when (code) {
        0 -> "Clear sky"
        1, 2 -> "Partly cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67 -> "Rain"
        in 71..77 -> "Snow"
        in 80..82 -> "Showers"
        85, 86 -> "Snow showers"
        in 95..99 -> "Storm"
        else -> "--"
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
