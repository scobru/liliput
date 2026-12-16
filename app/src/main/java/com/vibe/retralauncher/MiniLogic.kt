package com.vibe.retralauncher

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** Pocket-calculator logic: left-to-right, no operator precedence, like a real one. */
class Calc {
    var display = "0"
        private set
    var history = ""
        private set
    private var acc: Double? = null
    private var op: String? = null
    private var fresh = true

    fun press(key: String) {
        when {
            key.length == 1 && key[0].isDigit() -> {
                display = if (fresh || display == "0") key else display + key
                fresh = false
            }
            key == "." -> if (fresh) { display = "0."; fresh = false } else if ('.' !in display) display += "."
            key == "C" -> { display = "0"; history = ""; acc = null; op = null; fresh = true }
            key == "<" -> if (!fresh) display = display.dropLast(1).let { if (it.isEmpty() || it == "-") "0" else it }
            key == "+/-" -> if (display != "0") display = if (display.startsWith("-")) display.drop(1) else "-$display"
            key == "%" -> { display = fmt(value() / 100); fresh = true }
            key in OPS -> {
                val a = acc
                val o = op
                if (a != null && o != null && !fresh) display = fmt(apply(a, o, value()))
                acc = value()
                op = key
                fresh = true
                history = "${display} $key"
            }
            key == "=" -> {
                val a = acc ?: return
                val o = op ?: return
                val b = value()
                history = "${fmt(a)} $o ${fmt(b)} ="
                display = fmt(apply(a, o, b))
                acc = null; op = null; fresh = true
            }
        }
    }

    private fun value(): Double = display.toDoubleOrNull() ?: 0.0

    private fun apply(a: Double, o: String, b: Double): Double = when (o) {
        "+" -> a + b
        "-" -> a - b
        "×" -> a * b
        else -> if (b == 0.0) Double.NaN else a / b
    }

    companion object {
        val OPS = setOf("+", "-", "×", "÷")

        fun fmt(d: Double): String = when {
            d.isNaN() || d.isInfinite() -> "Error"
            d == Math.rint(d) && Math.abs(d) < 1e15 -> d.toLong().toString()
            else -> String.format(Locale.US, "%.10g", d).let { s ->
                if ('e' in s || 'E' in s) s else s.trimEnd('0').trimEnd('.')
            }
        }
    }
}

/** Unit conversion: every unit is a factor to its category's base unit, temperature aside. */
object Units {
    val categories: List<Pair<String, List<Pair<String, Double>>>> = listOf(
        "Length" to listOf("m" to 1.0, "km" to 1000.0, "cm" to 0.01, "mm" to 0.001,
            "mi" to 1609.344, "yd" to 0.9144, "ft" to 0.3048, "in" to 0.0254),
        "Weight" to listOf("kg" to 1.0, "g" to 0.001, "lb" to 0.45359237, "oz" to 0.028349523125, "st" to 6.35029318),
        "Volume" to listOf("l" to 1.0, "ml" to 0.001, "gal" to 3.785411784, "qt" to 0.946352946,
            "cup" to 0.2365882365, "fl oz" to 0.0295735295625),
        "Speed" to listOf("km/h" to 1.0, "m/s" to 3.6, "mph" to 1.609344, "kn" to 1.852),
        "Temperature" to listOf("C" to 0.0, "F" to 0.0, "K" to 0.0)
    )

    fun convert(category: Int, value: Double, from: Int, to: Int): Double {
        val (name, units) = categories[category]
        if (name == "Temperature") {
            val c = when (units[from].first) { "F" -> (value - 32) * 5 / 9; "K" -> value - 273.15; else -> value }
            return when (units[to].first) { "F" -> c * 9 / 5 + 32; "K" -> c + 273.15; else -> c }
        }
        return value * units[from].second / units[to].second
    }
}

/** Day counting for the Days app, in whole calendar days (UTC, so no DST drift). */
object DaysMath {
    /** Parses yyyy-mm-dd into (year, month, day), or null. */
    fun parse(s: String): Triple<Int, Int, Int>? {
        val m = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""").matchEntire(s.trim()) ?: return null
        val (y, mo, d) = m.destructured
        if (mo.toInt() !in 1..12 || d.toInt() !in 1..31) return null
        return Triple(y.toInt(), mo.toInt(), d.toInt())
    }

    fun today(): Triple<Int, Int, Int> {
        val c = Calendar.getInstance()
        return Triple(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /** Positive: days until target. Negative: days since. Yearly targets roll to the next occurrence. */
    fun daysFrom(today: Triple<Int, Int, Int>, target: Triple<Int, Int, Int>, yearly: Boolean): Long {
        val t = epochDay(today)
        if (!yearly) return epochDay(target) - t
        val thisYear = epochDay(Triple(today.first, target.second, target.third))
        return if (thisYear >= t) thisYear - t else epochDay(Triple(today.first + 1, target.second, target.third)) - t
    }

    private fun epochDay(d: Triple<Int, Int, Int>): Long {
        val c = GregorianCalendar(TimeZone.getTimeZone("UTC"))
        c.clear()
        c.set(d.first, d.second - 1, d.third)
        return Math.floorDiv(c.timeInMillis, 86_400_000L)
    }
}

/** Screen-time tally from usage events (resume = 1, pause = 2), split into equal buckets. */
object UsageMath {
    const val RESUMED = 1
    const val PAUSED = 2

    data class Ev(val pkg: String, val type: Int, val time: Long)

    class Tally(val perApp: Map<String, Long>, val buckets: LongArray) {
        val total: Long get() = buckets.sum()
    }

    fun tally(events: List<Ev>, start: Long, end: Long, bucketMs: Long, count: Int): Tally {
        val perApp = HashMap<String, Long>()
        val buckets = LongArray(count)
        val open = HashMap<String, Long>()
        fun add(pkg: String, from: Long, to: Long) {
            var a = maxOf(from, start)
            val b = minOf(to, end)
            if (b <= a) return
            perApp[pkg] = (perApp[pkg] ?: 0L) + (b - a)
            while (a < b) {
                val i = ((a - start) / bucketMs).toInt()
                val edge = minOf(b, start + (i + 1) * bucketMs)
                if (i in 0 until count) buckets[i] += edge - a
                a = edge
            }
        }
        var first = true
        for (e in events.sortedBy { it.time }) {
            when (e.type) {
                RESUMED -> {
                    // Another app coming to the front closes whatever was open.
                    open.keys.toList().forEach { pkg -> add(pkg, open.remove(pkg)!!, e.time) }
                    open[e.pkg] = e.time
                }
                PAUSED -> {
                    val from = open.remove(e.pkg)
                    // A pause with no resume counts from the window start only if it is the very first
                    // event (the app was already on screen). Later ones are leftovers of apps with several
                    // activities and must not count, or each one adds hours since midnight.
                    if (from != null) add(e.pkg, from, e.time) else if (first) add(e.pkg, start, e.time)
                }
            }
            first = false
        }
        open.forEach { (pkg, t) -> add(pkg, t, end) }
        return Tally(perApp, buckets)
    }

    fun format(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }
}

/** SporeFM schedule, ported from sporefm's schedule.js so every listener hears the same song at the same second. */
object SporeFm {
    const val BASE = "https://sporefm.scobrudot.dev"

    data class Track(val key: String, val title: String, val artist: String, val license: String, val duration: Double, val src: String)

    /** Same order as schedule.js `shuffle`: mulberry32 seeded from the channel id; Int overflow matches Math.imul. */
    fun shuffle(tracks: List<Track>, seedText: String): List<Track> {
        var seed = 0
        for (c in seedText) seed = seed * 31 + c.code
        fun rand(): Double {
            seed += 0x6d2b79f5
            var x = (seed xor (seed ushr 15)) * (1 or seed)
            x = x xor (x + (x xor (x ushr 7)) * (61 or x))
            return ((x xor (x ushr 14)).toLong() and 0xffffffffL) / 4294967296.0
        }
        val a = tracks.sortedBy { it.key }.toMutableList()
        for (i in a.size - 1 downTo 1) {
            val j = (rand() * (i + 1)).toInt()
            val t = a[i]; a[i] = a[j]; a[j] = t
        }
        return a
    }

    /** Index of the track on air at [nowMs] and seconds into it, or null for an empty playlist. */
    fun onAir(playlist: List<Track>, nowMs: Long): Pair<Int, Double>? {
        val total = playlist.sumOf { it.duration }
        if (total <= 0) return null
        var pos = (nowMs / 1000.0) % total
        playlist.forEachIndexed { i, t -> if (pos < t.duration) return i to pos; pos -= t.duration }
        return 0 to 0.0
    }
}

/** Two-tone ordered dithering for the Gallery's pixel-art photos. */
object Dither {
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    /** True where a pixel of [lum] (0..255, row-major, [w] wide) gets dark ink. Levels are stretched to the picture's range. */
    fun ink(lum: IntArray, w: Int, h: Int): BooleanArray {
        require(lum.size == w * h)
        val lo = lum.minOrNull() ?: 0
        val hi = lum.maxOrNull() ?: 255
        // Stretch only real pictures: a flat gray stays gray instead of turning black.
        val stretch = hi - lo >= 32
        return BooleanArray(lum.size) { i ->
            val v = if (stretch) (lum[i] - lo) * 255 / (hi - lo) else lum[i]
            v < bayer[(i / w % 4) * 4 + i % w % 4] * 16 + 8
        }
    }
}

/** Clock helpers: typed alarm times and world-clock cities. */
object ClockMath {
    /** "730" or "0730" to 7:30; null unless it is a real time of day. */
    fun parseAlarm(digits: String): Pair<Int, Int>? {
        if (digits.length !in 3..4 || !digits.all { it.isDigit() }) return null
        val h = digits.dropLast(2).toInt()
        val m = digits.takeLast(2).toInt()
        return if (h in 0..23 && m in 0..59) h to m else null
    }

    /** Time zone whose city is [query] ("new york" to America/New_York), else the first that contains it. */
    fun findZone(query: String, ids: Array<String>): String? {
        val q = query.trim().replace(' ', '_')
        if (q.length < 2) return null
        val cities = ids.filter { '/' in it && !it.startsWith("Etc/") && !it.startsWith("SystemV/") }
        return cities.firstOrNull { it.substringAfterLast('/').equals(q, true) } ?: cities.firstOrNull { it.contains(q, true) }
    }
}

/** When an alarm rings next. [days] is a bitmask, bit 0 = Monday .. bit 6 = Sunday; 0 rings once. */
object AlarmMath {
    private val names = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

    fun next(h: Int, m: Int, days: Int, now: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val c = java.util.Calendar.getInstance(tz).apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        repeat(8) {
            val day = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 // Calendar: Sunday = 1, Monday = 2
            if (c.timeInMillis > now && (days == 0 || days and (1 shl day) != 0)) return c.timeInMillis
            c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        error("no day in mask $days")
    }

    fun label(days: Int): String = when (days and 0x7f) {
        0 -> "Once"
        0x7f -> "Every day"
        0x1f -> "Weekdays"
        0x60 -> "Weekends"
        else -> names.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(" ")
    }

    fun dayName(i: Int) = names[i]
}

/** Freenet dApp addresses: a contract key, served by a node as /v1/contract/web/<key>/. */
object FreenetMath {
    const val DEFAULT_NODE = "127.0.0.1:7509"
    private const val BASE58 = "[1-9A-HJ-NP-Za-km-z]{32,50}"
    private val bare = Regex(BASE58)
    private val link = Regex("/v1/contract/web/($BASE58)")

    /** The contract key in a bare key or any link to a dApp; null for anything else. */
    fun storedKey(input: String): String? {
        val t = input.trim()
        link.find(t)?.let { return it.groupValues[1] }
        return if (bare.matches(t)) t else null
    }

    fun siteUrl(key: String, node: String) = "http://$node/v1/contract/web/$key/"

    /** Which release asset to install: an APK for this phone's first ABI, else a universal one, else any APK. */
    fun pickApk(names: List<String>, abis: List<String>): Int? {
        val apks = names.indices.filter { names[it].endsWith(".apk", ignoreCase = true) }
        val abiTags = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "arm64", "armv7", "aarch64")
        val forAbi = abis.firstOrNull()?.let { abi ->
            val aliases = when (abi) { "arm64-v8a" -> listOf("arm64-v8a", "arm64", "aarch64"); "armeabi-v7a" -> listOf("armeabi-v7a", "armv7"); else -> listOf(abi) }
            apks.firstOrNull { i -> aliases.any { names[i].contains(it, ignoreCase = true) } && !(abi == "x86" && names[i].contains("x86_64")) }
        }
        return forAbi ?: apks.firstOrNull { i -> names[i].contains("universal", ignoreCase = true) }
            ?: apks.firstOrNull { i -> abiTags.none { names[i].contains(it, ignoreCase = true) } }
            ?: apks.firstOrNull()
    }
}

/** Web apps: turn what the user typed into a URL Liliput can open. */
object WebMath {
    private val ok = Regex("^https?://[^\\s/?#]+\\.[^\\s/?#]+(\\S*)$", RegexOption.IGNORE_CASE)

    /** "example.com" becomes "https://example.com"; anything that is not an http(s) site is null. */
    fun url(input: String): String? {
        val t = input.trim()
        if (t.isEmpty() || t.contains(' ')) return null
        val u = if (Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
        return if (ok.matches(u)) u else null
    }

    /** A name from the address when the user gave none: "www.example.com/x" becomes "example.com". */
    fun name(url: String): String = url.substringAfter("://").substringBefore('/').removePrefix("www.")
}

/** Music helpers: search, play order, times. */
object MusicMath {
    /** Songs whose title, artist or album contains every word of [query]. */
    fun filter(songs: List<Song>, query: String): List<Song> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return songs
        return songs.filter { s -> val hay = "${s.title} ${s.artist} ${s.album}".lowercase(); words.all { it in hay } }
    }

    /** Play order over [size] songs starting at [start]; shuffled ones still begin with the chosen song. */
    fun order(size: Int, start: Int, shuffle: Boolean, random: kotlin.random.Random = kotlin.random.Random): List<Int> {
        if (size == 0) return emptyList()
        val s = start.coerceIn(0, size - 1)
        return if (shuffle) listOf(s) + (0 until size).filter { it != s }.shuffled(random)
        else (s until size).toList() + (0 until s).toList()
    }

    fun time(ms: Long): String { val t = ms / 1000; return "%d:%02d".format(t / 60, t % 60) }
}

/** Radica reader: persona keys and post dates. */
object RadicaMath {
    private val hex64 = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])")

    /** The persona's public key in a bare key or any text holding one (a profile link); null otherwise. */
    fun ownerKey(input: String): String? = hex64.find(input)?.value?.lowercase()

    fun short(key: String) = key.take(8) + "…"

    /** Radica timestamps are milliseconds. */
    fun date(ms: Long, zone: TimeZone = TimeZone.getDefault()): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = zone }.format(java.util.Date(ms))
}

/** Orto calendar dates: what the event editor types (yyyy-mm-dd, hh:mm) to and from Orto's milliseconds. */
object OrtoMath {
    private fun fmt(p: String, tz: TimeZone) = java.text.SimpleDateFormat(p, Locale.US).apply { timeZone = tz; isLenient = false }

    /** Start of an event: [date] yyyy-mm-dd and [time] hh:mm, or midnight when [time] is blank; null when malformed. */
    fun start(date: String, time: String, tz: TimeZone = TimeZone.getDefault()): Long? {
        val d = date.trim(); val t = time.trim()
        if (!d.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) || (t.isNotEmpty() && !t.matches(Regex("\\d{1,2}:\\d{2}")))) return null
        return runCatching { fmt("yyyy-MM-dd HH:mm", tz).parse("$d ${t.ifEmpty { "00:00" }}")!!.time }.getOrNull()
    }

    fun date(ms: Long, tz: TimeZone = TimeZone.getDefault()): String = fmt("yyyy-MM-dd", tz).format(java.util.Date(ms))
    fun time(ms: Long, tz: TimeZone = TimeZone.getDefault()): String = fmt("HH:mm", tz).format(java.util.Date(ms))

    /** "Tue 16 Dec 14:00", or without the time for an all-day event. */
    fun label(ms: Long, allDay: Boolean, tz: TimeZone = TimeZone.getDefault()): String =
        fmt(if (allDay) "EEE d MMM" else "EEE d MMM HH:mm", tz).format(java.util.Date(ms))

    /** Midnight today, where the calendar list starts. */
    fun today(now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): Long =
        GregorianCalendar(tz).apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
}

/** One message of a chat, as a messaging app's notification shows it. [from] is "me" for my own. */
data class ChatMsg(val t: Long, val from: String, val text: String)

/** Chats: merging what a messaging app's notifications show into the history Liliput keeps. */
object ChatMath {
    const val CAP = 200 // messages kept per chat
    private const val SAME_MS = 120_000L // a repost (or my reply echoed back by the app) within this is the same message

    /** [old] plus what [new] adds, oldest first, the newest [CAP] kept. Apps repost the whole conversation each time. */
    fun merge(old: List<ChatMsg>, new: List<ChatMsg>): List<ChatMsg> {
        val out = old.toMutableList()
        for (m in new) if (m.text.isNotBlank() && out.none { it.from == m.from && it.text == m.text && kotlin.math.abs(it.t - m.t) < SAME_MS }) out += m
        return out.sortedBy { it.t }.takeLast(CAP)
    }

    /** Whether a notification is a chat message: its category, a conversation in it, or a known messaging app. */
    fun isChat(pkg: String, category: String?, hasMessages: Boolean): Boolean =
        category == "msg" || hasMessages || APPS.any { pkg.contains(it) }

    private val APPS = listOf("whatsapp", "telegram", "org.thoughtcrime.securesms", "signal", "messaging", "mms", "threema",
        "viber", "messenger", "discord", "element", "im.vector", "session", "simplex", "molly", "wire", "line")
}

/** One note of a monophonic tune: [hz] 0 is a rest. */
data class Note(val hz: Double, val ms: Int)

/**
 * Monophonic phone tunes in RTTTL ("name:d=4,o=5,b=120:8c6,8e6,4g6"), rendered as a square wave like the old
 * keypad phones. The tunes are written for Liliput.
 */
object ToneMath {
    const val RATE = 22050

    /** Liliput's own tunes (original melodies). */
    val tunes = listOf(
        "Pixel:d=8,o=5,b=160:e6,g6,c7,g6,e6,4p,d6,f6,b6,f6,d6,4p,e6,g6,c7,e7,4d7,4c7",
        "Tram:d=8,o=5,b=140:c6,c6,p,g5,a5,p,c6,p,e6,d6,c6,4a5,p,g5,a5,c6,d6,4c6",
        "Lime:d=16,o=6,b=125:c,e,g,c7,8p,b,g,e,c,8p,d,f,a,d7,8p,c7,a,f,d,4c",
        "Ticket:d=8,o=5,b=180:a5,p,a5,c6,e6,p,d6,c6,a5,p,4g5,p,f5,g5,a5,c6,4d6,4p,e6,d6,c6,4a5",
        "Ping:d=16,o=7,b=200:c,p,g6,p,c,8p,c,p,g6,p,e,4p",
        "Wake:d=8,o=6,b=150:c,e,c,e,c,e,4g,4p,c,e,c,e,c,e,4a,4p,g,a,b,c7,4p",
    )

    private val semis = mapOf('c' to 0, 'd' to 2, 'e' to 4, 'f' to 5, 'g' to 7, 'a' to 9, 'b' to 11)

    fun name(tune: String) = tune.substringBefore(':')

    /** Parses RTTTL; bad notes are skipped. */
    fun parse(tune: String): List<Note> {
        val parts = tune.split(':')
        if (parts.size != 3) return emptyList()
        val defs = parts[1].split(',').mapNotNull { kv -> kv.split('=').takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        val d = defs["d"]?.toIntOrNull() ?: 4
        val o = defs["o"]?.toIntOrNull() ?: 5
        val whole = 240_000.0 / (defs["b"]?.toIntOrNull() ?: 63)
        val re = Regex("""^(\d*)([a-gp])(#?)(\.?)(\d?)(\.?)$""")
        return parts[2].split(',').mapNotNull { raw ->
            val m = re.find(raw.trim().lowercase()) ?: return@mapNotNull null
            val (len, n, sharp, dot1, oct, dot2) = m.destructured
            var ms = whole / (len.toIntOrNull() ?: d)
            if (dot1.isNotEmpty() || dot2.isNotEmpty()) ms *= 1.5
            val hz = if (n == "p") 0.0 else {
                val key = (oct.toIntOrNull() ?: o) * 12 + semis.getValue(n[0]) + (if (sharp.isEmpty()) 0 else 1)
                440.0 * Math.pow(2.0, (key - 57) / 12.0) // a4 = key 57
            }
            Note(hz, ms.toInt())
        }
    }

    /** Square wave, with a short gap after each note so repeats are heard. */
    fun pcm(notes: List<Note>, volume: Double = 0.3): ShortArray {
        val out = ArrayList<Short>()
        val amp = (Short.MAX_VALUE * volume).toInt()
        for (n in notes) {
            val total = RATE * n.ms / 1000
            val gap = if (n.hz == 0.0) total else minOf(total, RATE * 12 / 1000)
            for (i in 0 until total) {
                val on = i < total - gap
                out.add(if (!on) 0 else if ((i * n.hz / RATE) % 1.0 < 0.5) amp.toShort() else (-amp).toShort())
            }
        }
        return out.toShortArray()
    }

    /** 16-bit mono PCM WAV file. */
    fun wav(pcm: ShortArray): ByteArray {
        val data = pcm.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }
}
