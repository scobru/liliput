package com.vibe.retralauncher

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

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

    /** A track's address: FreeTunes tracks are served by SporeFM itself, by path ("/freetunes/<release>/<n>.mp3"). */
    fun url(src: String): String = java.net.URI("$BASE/").resolve(src).toString()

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

/** Repeat-day labels (Focus schedules). [days] is a bitmask, bit 0 = Monday .. bit 6 = Sunday; 0 means once. */
object AlarmMath {
    private val names = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

    fun label(days: Int): String = when (days and 0x7f) {
        0 -> "Once"
        0x7f -> "Every day"
        0x1f -> "Weekdays"
        0x60 -> "Weekends"
        else -> names.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(" ")
    }
}

/** In-app updates: which GitHub release is newer, and its APK for this edition. */
object UpdateMath {
    /** "v6.6.2" to [6, 6, 2]; null for builds without a version ("dev", a branch name). */
    fun parts(v: String): List<Int>? =
        Regex("""v?(\d{1,6}(?:\.\d{1,6})*)""").matchEntire(v.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    /** True when [latest] is a later version than [current]; a build without a version takes any release. */
    fun newer(current: String, latest: String): Boolean {
        val l = parts(latest) ?: return false
        val c = parts(current) ?: return true
        for (i in 0 until maxOf(l.size, c.size)) {
            val d = l.getOrElse(i) { 0 } - c.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** The release asset of this edition, as CI names it: liliput-v6.6.2.apk or liliput-full-v6.6.2.apk. */
    fun assetName(tag: String, full: Boolean) = (if (full) "liliput-full-" else "liliput-") + tag + ".apk"
}

/** Liliput's mini apps that gave way to the phone's own apps, and how Home swaps them out. */
object RetiredMath {
    val KEYS = setOf(
        "liliput.phone", "liliput.contacts", "liliput.clock", "liliput.timer", "liliput.torch",
        "liliput.calculator", "liliput.converter", "liliput.currency", "liliput.music", "liliput.gallery",
    )

    /** Each retired key becomes its [replacement] where it stood, unless that app is already on a page; else it goes. */
    fun swapPages(pages: List<List<String>>, replacement: (String) -> String?): List<List<String>> {
        val seen = pages.flatten().filterNot { it in KEYS }.toMutableSet()
        return pages.map { page ->
            page.mapNotNull { k -> if (k !in KEYS) k else replacement(k)?.takeIf { seen.add(it) } }
        }
    }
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

    /** The key files a gateways.toml names (`public_key = "..."`). */
    fun gatewayKeyPaths(toml: String): List<String> =
        Regex("""public[_-]key\s*=\s*"([^"]+)"""").findAll(toml).map { it.groupValues[1] }.distinct().toList()

    /**
     * gateways.toml for Liliput's node: key paths replaced by [keyFile] (the local copy), and host names by the
     * address [resolve] gives (the musl binary cannot use Android's DNS). A host [resolve] does not know stays as it is.
     */
    fun localGateways(toml: String, keyFile: (String) -> String, resolve: (String) -> String?): String =
        Regex("""(public[_-]key\s*=\s*)"([^"]+)"""").replace(toml) { m -> "${m.groupValues[1]}\"${keyFile(m.groupValues[2])}\"" }
            .let { t ->
                Regex("""hostname\s*=\s*"([^":\[\]]+):(\d+)"""").replace(t) { m ->
                    val ip = resolve(m.groupValues[1])
                    if (ip == null) m.value else "hostname = \"${if (ip.contains(':')) "[$ip]" else ip}:${m.groupValues[2]}\""
                }
            }

    /** A gateways.toml from `host:port` and key-file pairs (used when the index cannot be fetched). */
    fun gatewaysToml(entries: List<Pair<String, String>>): String = entries.joinToString("\n") { (addr, key) ->
        "[[gateways]]\npublic_key = \"$key\"\n\n[gateways.address]\nhostname = \"$addr\"\n"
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

/** Home pages: each page an ordered list of items, an app key or a widget id ("w:..."); every item is on one page at most. */
object PageMath {
    val WIDGETS = listOf("w:strip", "w:today", "w:weather")

    fun isWidget(item: String) = item.startsWith("w:")

    /** Apps on all pages, page by page. */
    fun apps(pages: List<List<String>>): List<String> = pages.flatten().filterNot(::isWidget)

    fun pageOf(pages: List<List<String>>, item: String): Int = pages.indexOfFirst { item in it }

    /** Takes [item] off its page and puts it at the end of page [to]; [to] past the last page makes a new page. */
    fun move(pages: List<List<String>>, item: String, to: Int): List<List<String>> {
        val out = pages.map { it - item }.toMutableList()
        val t = to.coerceIn(0, out.size)
        if (t == out.size) out += listOf(listOf(item)) else out[t] = out[t] + item
        return tidy(out)
    }

    fun remove(pages: List<List<String>>, item: String) = tidy(pages.map { it - item })

    /** Swaps [item] with its neighbour on the same page (-1 up, +1 down). */
    fun shift(pages: List<List<String>>, item: String, delta: Int): List<List<String>> = pages.map { page ->
        val i = page.indexOf(item); val j = i + delta
        if (i < 0 || j !in page.indices) page else page.toMutableList().also { it[i] = it[j]; it[j] = item }
    }

    /** Empty pages go, except the first. */
    fun tidy(pages: List<List<String>>): List<List<String>> =
        pages.filterIndexed { i, p -> i == 0 || p.isNotEmpty() }.ifEmpty { listOf(emptyList()) }
}

/** Viso on this phone: seeds and persona numbers. */
object VisoMath {
    fun validSeed(s: String) = s.matches(Regex("[0-9a-f]{64}"))

    /** The first persona index not in use, so a removed persona's index is made again (same seed, same persona). */
    fun nextIndex(used: List<Int>): Int = generateSequence(0) { it + 1 }.first { it !in used }
}

/** Calendar: the month grid and the day an event falls on. */
object CalendarMath {
    /** Day numbers of [month] (0-11) laid out in weeks starting on [firstDow] (Calendar.SUNDAY..SATURDAY); null pads the edges. */
    fun monthCells(year: Int, month: Int, firstDow: Int): List<Int?> {
        val c = GregorianCalendar(year, month, 1)
        val lead = (c.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7
        val days = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        val cells = List<Int?>(lead) { null } + (1..days).toList()
        return cells + List((7 - cells.size % 7) % 7) { null }
    }

    /** yyyy-mm-dd of an event start. Android stores all-day events at UTC midnight, so those are read in UTC. */
    fun dayKey(ms: Long, allDayUtc: Boolean, tz: TimeZone = TimeZone.getDefault()): String =
        OrtoMath.date(ms, if (allDayUtc) TimeZone.getTimeZone("UTC") else tz)

    fun dayKey(year: Int, month: Int, day: Int): String = "%04d-%02d-%02d".format(year, month + 1, day)

    /** End of an event starting at [start] on [date]: [time] hh:mm, [nights] days later (the next day if that is before the start); one hour when blank, null when malformed. */
    fun end(date: String, time: String, start: Long, nights: Int, tz: TimeZone = TimeZone.getDefault()): Long? {
        if (time.isBlank()) return start + 3_600_000L
        val c = GregorianCalendar(tz).apply { timeInMillis = OrtoMath.start(date, time, tz) ?: return null; add(Calendar.DAY_OF_MONTH, nights) }
        if (c.timeInMillis < start) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** How many midnights an event crosses. */
    fun nights(start: Long, end: Long, tz: TimeZone = TimeZone.getDefault()): Int =
        Math.round((OrtoMath.today(end, tz) - OrtoMath.today(start, tz)) / 86_400_000.0).toInt()

    /** What makes two events the same across the phone and Orto: day, time (none when all day), title. */
    fun sameKey(day: String, allDay: Boolean, start: Long, title: String, tz: TimeZone = TimeZone.getDefault()): String =
        day + "|" + (if (allDay) "" else OrtoMath.time(start, tz)) + "|" + title.trim().lowercase()

    /** Items of [from] whose key is in neither [into] nor earlier in [from]. */
    fun <T> missing(from: List<T>, into: List<T>, key: (T) -> String): List<T> {
        val seen = into.map(key).toMutableSet()
        return from.filter { seen.add(key(it)) }
    }
}

/**
 * An event as Sync compares it. [id] is the event's id on the phone ("id@occurrence" for one date of a repeating event)
 * or its soul in Orto. [fixed]: the phone cannot change it (read-only calendar, or an event with guests).
 */
data class CalItem(val id: String, val day: String, val start: Long, val end: Long, val allDay: Boolean, val title: String,
                   val cal: Long = 0, val row: Long = 0, val fixed: Boolean = false, val trash: Boolean = false) {
    val key get() = CalendarMath.sameKey(day, allDay, start, title)

    /** Changes only when this side is edited: raw times, so a new time zone does not look like an edit. */
    val print get() = "$start|${if (allDay) "" else end}|${title.trim()}"

    /** Same event on the other side, which keeps all-day events at another midnight. */
    fun same(o: CalItem) = allDay == o.allDay && title.trim() == o.title.trim() && if (allDay) day == o.day else start == o.start && end == o.end
}

/** A phone event and its Orto copy, with each side's [CalItem.print] when they last agreed. */
data class CalLink(val phone: String, val soul: String, val phonePrint: String, val ortoPrint: String, val day: String, val cal: Long)

/** What Sync has to do, and the links to keep. In the edit pairs the first item is the one to copy, the second the one to change. */
class CalPlan(val links: List<CalLink>, val newInOrto: List<CalItem>, val newOnPhone: List<CalItem>,
              val editOrto: List<Pair<CalItem, CalItem>>, val editPhone: List<Pair<CalItem, CalItem>>,
              val trashOrto: List<CalItem>, val removePhone: List<CalItem>) {
    val isEmpty get() = listOf(newInOrto, newOnPhone, editOrto, editPhone, trashOrto, removePhone).all { it.isEmpty() }
}

object CalendarSync {
    /**
     * Compares both sides with the [links] of earlier syncs. When both changed, the phone wins; an edit beats a deletion.
     * An event is deleted only on proof: in Orto's trash, or missing from the phone while [gone] says the phone was
     * read fully. An event merely missing from Orto's list proves nothing and is left alone.
     * [keepPhone]: never remove anything from the phone.
     */
    fun plan(phone: List<CalItem>, orto: List<CalItem>, links: List<CalLink>, fromDay: String, keepPhone: Boolean, gone: (CalLink) -> Boolean): CalPlan {
        val onPhone = phone.associateBy { it.id }
        val inOrto = orto.associateBy { it.id }
        val kept = mutableListOf<CalLink>()
        val editOrto = mutableListOf<Pair<CalItem, CalItem>>()
        val editPhone = mutableListOf<Pair<CalItem, CalItem>>()
        val trashOrto = mutableListOf<CalItem>()
        val removePhone = mutableListOf<CalItem>()

        val linked = links.map { it.phone }.toSet()
        val loose = phone.filter { it.id !in linked }.toMutableList()
        for (old in links) {
            if (old.day < fromDay) continue
            // the phone gives an event a new id when it moves calendar or its series is split
            val moved = if (old.phone in onPhone) null else loose.firstOrNull { it.print == old.phonePrint }
            val link = if (moved == null) old else old.copy(phone = moved.id, cal = moved.cal).also { loose.remove(moved) }
            val a = onPhone[link.phone]
            val b = inOrto[link.soul]
            if (b == null || (a == null && !gone(link))) { kept += link; continue }
            if (a == null) {
                if (b.trash || b.print != link.ortoPrint) continue // gone on both sides, or edited in Orto: a new event for the phone
                trashOrto += b
            } else if (!b.trash && a.same(b)) {
                kept += CalLink(a.id, b.id, a.print, b.print, a.day, a.cal); continue
            } else if (a.print != link.phonePrint) {
                if (a.title.isNotBlank()) editOrto += a to b
            } else if (b.trash) {
                if (!keepPhone && !a.fixed) removePhone += a
            } else if (b.print != link.ortoPrint && !a.fixed) editPhone += b to a
            kept += link
        }

        val phoneDone = kept.map { it.phone }.toSet()
        val ortoDone = kept.map { it.soul }.toSet()
        val freePhone = phone.filter { it.id !in phoneDone && it.day >= fromDay && it.title.isNotBlank() }
        val freeOrto = orto.filter { it.id !in ortoDone && it.day >= fromDay && !it.trash }.toMutableList()
        val unmatched = freePhone.filter { a ->
            val b = freeOrto.firstOrNull { it.key == a.key } ?: return@filter true
            freeOrto.remove(b)
            kept += CalLink(a.id, b.id, a.print, b.print, a.day, a.cal)
            false
        }
        return CalPlan(kept, CalendarMath.missing(unmatched, orto.filter { !it.trash || it.id in ortoDone }) { it.key },
            CalendarMath.missing(freeOrto, phone) { it.key }, editOrto, editPhone, trashOrto, removePhone)
    }
}

/** What the phone and Orto both keep of a contact; the phone's photo, addresses, birthday and labels stay on the phone. */
data class ContactCard(val name: String, val phones: List<String> = emptyList(), val emails: List<String> = emptyList(),
                       val org: String = "", val notes: String = "") {
    val phoneKeys get() = phones.map(ContactSync::phoneKey).toSet()
    val emailKeys get() = emails.map(ContactSync::emailKey).toSet()
    val details get() = phoneKeys + emailKeys

    /** Same content; how a number is written does not matter. */
    fun same(o: ContactCard) = ContactSync.clean(name) == ContactSync.clean(o.name) && phoneKeys == o.phoneKeys && emailKeys == o.emailKeys &&
        org.trim() == o.org.trim() && notes.trim() == o.notes.trim()
}

/** A contact as the phone shows it: one or more raw contacts (Google, WhatsApp...) joined. [raw] is the one to change. */
class PhoneContact(val id: Long, val raw: Long, val raws: Set<Long>, val account: String, val card: ContactCard, val fixed: Boolean = false)

class OrtoContact(val soul: String, val card: ContactCard, val trash: Boolean = false)

/** A phone contact and its Orto copy, with what both sides last agreed on. */
data class ContactLink(val raw: Long, val account: String, val soul: String, val base: ContactCard)

/** Both sides become [merged]. */
class ContactEdit(val link: ContactLink, val phone: PhoneContact, val orto: OrtoContact, val merged: ContactCard) {
    val toPhone get() = !phone.fixed && !phone.card.same(merged)
    val toOrto get() = orto.trash || !orto.card.same(merged)
}

class ContactPlan(val links: List<ContactLink>, val edits: List<ContactEdit>, val newInOrto: List<PhoneContact>, val newOnPhone: List<OrtoContact>,
                  val trashOrto: List<OrtoContact>, val removePhone: List<PhoneContact>) {
    val isEmpty get() = listOf(edits, newInOrto, newOnPhone, trashOrto, removePhone).all { it.isEmpty() }
}

object ContactSync {
    fun clean(name: String) = name.trim().replace(Regex("\\s+"), " ")
    fun emailKey(s: String) = s.trim().lowercase()

    /** The last nine digits, so that a number matches itself with and without its country code. */
    fun phoneKey(s: String) = s.filter { it.isDigit() }.takeLast(9).ifEmpty { s.trim().lowercase() }

    /** Changes since [base] from both sides; when both changed the same text field, the phone wins. */
    fun merge(phone: ContactCard, orto: ContactCard, base: ContactCard): ContactCard {
        fun text(a: String, b: String, old: String) = if (a.trim() == old.trim()) b else a
        fun list(a: List<String>, b: List<String>, old: List<String>, key: (String) -> String): List<String> {
            val inA = a.map(key).toSet(); val inB = b.map(key).toSet(); val inOld = old.map(key).toSet()
            return (a.filter { key(it) in inB || key(it) !in inOld } + b.filter { key(it) !in inA && key(it) !in inOld }).distinctBy(key)
        }
        return ContactCard(text(clean(phone.name), clean(orto.name), clean(base.name)).ifBlank { phone.name },
            list(phone.phones, orto.phones, base.phones, ::phoneKey), list(phone.emails, orto.emails, base.emails, ::emailKey),
            text(phone.org, orto.org, base.org), text(phone.notes, orto.notes, base.notes))
    }

    /** The new base: what both sides have now, plus the old base where one side has not followed yet. */
    fun agreed(phone: ContactCard, orto: ContactCard, base: ContactCard): ContactCard {
        fun text(a: String, b: String, old: String) = if (a.trim() == b.trim()) a else old
        fun list(a: List<String>, b: List<String>, old: List<String>, key: (String) -> String): List<String> {
            val inA = a.map(key).toSet(); val inB = b.map(key).toSet(); val inOld = old.map(key).toSet()
            return (a + b).distinctBy(key).filter { (key(it) in inA && key(it) in inB) || key(it) in inOld }
        }
        return ContactCard(text(clean(phone.name), clean(orto.name), base.name), list(phone.phones, orto.phones, base.phones, ::phoneKey),
            list(phone.emails, orto.emails, base.emails, ::emailKey), text(phone.org, orto.org, base.org), text(phone.notes, orto.notes, base.notes))
    }

    private fun nameKey(c: ContactCard) = clean(c.name).lowercase()

    /** Same person, seen for the first time on both sides: same name, and a number or email in common unless one side has none. */
    private fun match(a: ContactCard, b: ContactCard): Boolean {
        val x = a.details; val y = b.details
        return nameKey(a) == nameKey(b) && (x.isEmpty() || y.isEmpty() || x.any { it in y })
    }

    /** [a] adds no number or email to [b]: a duplicate that needs no copy of its own. */
    private fun within(a: ContactCard, b: ContactCard) = nameKey(a) == nameKey(b) && b.details.containsAll(a.details)

    /**
     * Compares both sides with the [links] of earlier syncs. As in [CalendarSync], an edit beats a deletion, and a contact
     * is deleted only on proof: in Orto's trash, or missing from the phone while [gone] says so.
     */
    fun plan(phone: List<PhoneContact>, orto: List<OrtoContact>, links: List<ContactLink>, keepPhone: Boolean, gone: (ContactLink) -> Boolean): ContactPlan {
        val byRaw = phone.flatMap { c -> c.raws.map { it to c } }.toMap()
        val inOrto = orto.associateBy { it.soul }
        val kept = mutableListOf<ContactLink>()
        val edits = mutableListOf<ContactEdit>()
        val trashOrto = mutableListOf<OrtoContact>()
        val removePhone = mutableListOf<PhoneContact>()

        fun compare(link: ContactLink, a: PhoneContact, b: OrtoContact) {
            val now = link.copy(base = agreed(a.card, b.card, link.base))
            kept += now
            val edit = ContactEdit(now, a, b, merge(a.card, b.card, link.base))
            if (b.trash && (a.fixed || a.card.same(link.base))) { if (!keepPhone && !a.fixed) removePhone += a }
            else if (edit.toPhone || edit.toOrto) edits += edit
        }

        val taken = links.mapNotNull { byRaw[it.raw]?.id }.toMutableSet()
        val done = mutableSetOf<Long>()
        for (old in links) {
            // an account that was removed and added again gives its contacts new ids
            val moved = if (old.raw in byRaw) null else phone.firstOrNull { it.id !in taken && it.card.same(old.base) }?.also { taken += it.id }
            val link = if (moved == null) old else old.copy(raw = moved.raw, account = moved.account)
            val a = byRaw[link.raw]
            val b = inOrto[link.soul]
            when {
                b == null || (a == null && !gone(link)) || (a != null && !done.add(a.id)) -> kept += link // the last: two contacts joined on the phone
                a != null -> compare(link, a, b)
                b.trash || !b.card.same(link.base) -> {} // gone on both sides, or edited in Orto: a new contact for the phone
                else -> { kept += link; trashOrto += b }
            }
        }

        val linked = kept.map { it.soul }.toSet()
        val live = orto.filter { !it.trash && it.card.name.isNotBlank() }
        val freeOrto = live.filter { it.soul !in linked }.groupBy { nameKey(it.card) }.mapValues { it.value.toMutableList() }
        val unmatched = phone.filter { it.id !in taken && it.card.name.isNotBlank() }.filter { a ->
            val same = freeOrto[nameKey(a.card)].orEmpty()
            // two people can share a name: the one with a number in common comes first
            val b = same.firstOrNull { o -> o.card.details.any { it in a.card.details } } ?: same.firstOrNull { match(a.card, it.card) } ?: return@filter true
            freeOrto[nameKey(a.card)]!!.remove(b)
            compare(ContactLink(a.raw, a.account, b.soul, ContactCard("")), a, b)
            false
        }
        val ortoNames = live.groupBy { nameKey(it.card) }
        val phoneNames = phone.groupBy { nameKey(it.card) }
        val newInOrto = mutableListOf<PhoneContact>()
        for ((name, list) in unmatched.groupBy { nameKey(it.card) }) for (a in list.sortedByDescending { it.card.details.size })
            if (ortoNames[name].orEmpty().none { within(a.card, it.card) } && newInOrto.none { within(a.card, it.card) }) newInOrto += a
        val newOnPhone = mutableListOf<OrtoContact>()
        for ((name, list) in freeOrto) for (b in list.sortedByDescending { it.card.details.size })
            if (phoneNames[name].orEmpty().none { within(b.card, it.card) } && newOnPhone.none { within(b.card, it.card) }) newOnPhone += b
        return ContactPlan(kept, edits, newInOrto, newOnPhone, trashOrto, removePhone)
    }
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

/** Square-wave sound, like the old keypad phones. */
object ToneMath {
    const val RATE = 22050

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
}

/** Which code-locked app is open: its code lasts until another app comes to the front. */
class FocusGate {
    private var unlocked: String? = null
    private var seen = false // the unlocked app reached the front, so the next app in front means it was left

    fun unlock(pkg: String) { unlocked = pkg; seen = false }

    /** [pkg] came to the front: true when it must ask for the code. */
    fun front(pkg: String, guarded: Boolean): Boolean {
        if (pkg == unlocked) { seen = true; return false }
        if (seen) unlocked = null
        return guarded
    }
}

/** Focus streak: time since a code-locked app was last opened, in levels that take longer each time. */
object FocusMath {
    private const val H = 3_600_000L
    /** Hours to reach each level. */
    val levels = listOf(1L, 3L, 6L, 12L, 24L, 48L, 72L, 168L).map { it * H }

    fun level(ms: Long) = levels.count { ms >= it }

    /** How full the bar is toward the next level, 0..1 (full past the last one). */
    fun progress(ms: Long): Double {
        val lv = level(ms)
        if (lv == levels.size) return 1.0
        val from = if (lv == 0) 0L else levels[lv - 1]
        return (ms - from).toDouble() / (levels[lv] - from)
    }

    fun bar(fraction: Double, width: Int = 10): String {
        val n = (fraction.coerceIn(0.0, 1.0) * width).toInt()
        return "#".repeat(n) + ".".repeat(width - n)
    }

    fun duration(ms: Long): String {
        val h = ms / H
        return when {
            h < 1 -> "${ms / 60_000}m"
            h < 24 -> "${h}h"
            else -> "${h / 24}d ${h % 24}h"
        }
    }
}

/** The Secrets mini app: Orto's password generator (same alphabet, no look-alikes) and search. */
object SecretMath {
    private const val CHARS = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#\$%^&*-_=+?"

    fun generate(length: Int = 24): String = java.security.SecureRandom().let { r -> String(CharArray(length) { CHARS[r.nextInt(CHARS.length)] }) }

    /** Every word of [query] is somewhere in [fields]; the secret value itself is never searched. */
    fun matches(query: String, fields: List<String>): Boolean {
        val hay = fields.joinToString(" ").lowercase()
        return query.lowercase().split(Regex("\\s+")).all { it in hay }
    }
}

/** Pure sync merge helpers for Checklist <-> Orto tasks, Habits <-> Orto habits, and Notes <-> Orto vault. */
object OrtoSyncMath {
    private val DATE_RE = Regex("""\d{4}-\d{2}-\d{2}""")

    data class LocalCheckItem(val text: String, val done: Boolean, val soul: String? = null, val updatedAt: Long = 0L)
    data class RemoteTask(val soul: String, val title: String, val status: String, val trash: Boolean, val updatedAt: Long)
    data class CheckPush(val soul: String?, val title: String, val done: Boolean, val trash: Boolean, val localIndex: Int?)
    data class ChecklistSyncResult(val local: List<LocalCheckItem>, val push: List<CheckPush>, val pulledCount: Int)

    fun mergeChecklist(
        local: List<LocalCheckItem>,
        remote: List<RemoteTask>,
        deletedSouls: Set<String> = emptySet(),
        mirrorDeletes: Boolean = true
    ): ChecklistSyncResult {
        val remoteBySoul = remote.associateBy { it.soul }
        val localSouls = local.mapNotNull { it.soul }.toSet()
        val remoteByTitle = remote.filter { !it.trash && it.soul !in localSouls && it.soul !in deletedSouls }
            .associateBy { it.title.trim().lowercase() }
        val handledRemote = HashSet<String>()
        val push = ArrayList<CheckPush>()
        val merged = ArrayList<LocalCheckItem>()
        var pulled = 0

        for (s in deletedSouls) {
            val r = remoteBySoul[s]
            if (mirrorDeletes && r != null && !r.trash) {
                push += CheckPush(r.soul, r.title, r.status == "done", true, null)
            }
            handledRemote += s
        }

        for (item in local) {
            if (item.soul != null && item.soul in deletedSouls) continue
            val bySoul = item.soul?.let { remoteBySoul[it] }
            val byTitle = if (item.soul == null) remoteByTitle[item.text.trim().lowercase()]?.takeIf { it.soul !in handledRemote } else null
            val r = bySoul ?: byTitle
            if (r == null) {
                val idx = merged.size
                merged += item
                push += CheckPush(item.soul, item.text.trim(), item.done, false, idx)
                continue
            }
            handledRemote += r.soul
            if (mirrorDeletes && r.trash && r.updatedAt >= item.updatedAt) {
                pulled++
                continue
            }
            val remoteDone = r.status == "done"
            val titleDiff = item.text.trim() != r.title.trim()
            val doneDiff = item.done != remoteDone
            val idx = merged.size
            if (!titleDiff && !doneDiff && !r.trash) {
                merged += item.copy(soul = r.soul, updatedAt = maxOf(item.updatedAt, r.updatedAt))
            } else if (r.trash || item.updatedAt > r.updatedAt || (item.soul == null && item.done && !remoteDone && item.updatedAt == 0L)) {
                val next = if (r.trash && !mirrorDeletes) item.copy(soul = r.soul, updatedAt = maxOf(item.updatedAt, r.updatedAt)) else item.copy(soul = r.soul)
                merged += next
                push += CheckPush(r.soul, next.text.trim(), next.done, false, idx)
            } else {
                merged += LocalCheckItem(r.title.trim(), remoteDone, r.soul, r.updatedAt)
                if (titleDiff || doneDiff) pulled++
            }
        }

        for (r in remote) {
            if (r.soul in handledRemote || r.soul in deletedSouls || r.trash) continue
            merged += LocalCheckItem(r.title.trim(), r.status == "done", r.soul, r.updatedAt)
            pulled++
        }
        return ChecklistSyncResult(merged, push, pulled)
    }

    data class LocalHabit(val name: String, val days: List<String>, val soul: String? = null, val updatedAt: Long = 0L)
    data class RemoteHabit(val soul: String, val name: String, val days: List<String>, val trash: Boolean, val updatedAt: Long)
    data class HabitPush(val soul: String?, val name: String, val days: List<String>, val trash: Boolean, val localIndex: Int?)
    data class HabitsSyncResult(val local: List<LocalHabit>, val push: List<HabitPush>, val pulledCount: Int)

    fun normalizeDays(days: List<String>): List<String> =
        days.map { it.trim() }.filter { DATE_RE.matches(it) }.distinct().sorted().takeLast(400)

    fun mergeHabits(
        local: List<LocalHabit>,
        remote: List<RemoteHabit>,
        deletedSouls: Set<String> = emptySet(),
        mirrorDeletes: Boolean = true
    ): HabitsSyncResult {
        val remoteBySoul = remote.associateBy { it.soul }
        val localSouls = local.mapNotNull { it.soul }.toSet()
        val remoteByName = remote.filter { !it.trash && it.soul !in localSouls && it.soul !in deletedSouls }
            .associateBy { it.name.trim().lowercase() }
        val handledRemote = HashSet<String>()
        val push = ArrayList<HabitPush>()
        val merged = ArrayList<LocalHabit>()
        var pulled = 0

        for (s in deletedSouls) {
            val r = remoteBySoul[s]
            if (mirrorDeletes && r != null && !r.trash) {
                push += HabitPush(r.soul, r.name, normalizeDays(r.days), true, null)
            }
            handledRemote += s
        }

        for (item in local) {
            if (item.soul != null && item.soul in deletedSouls) continue
            val localDays = normalizeDays(item.days)
            val bySoul = item.soul?.let { remoteBySoul[it] }
            val byName = if (item.soul == null) remoteByName[item.name.trim().lowercase()]?.takeIf { it.soul !in handledRemote } else null
            val r = bySoul ?: byName
            if (r == null) {
                val idx = merged.size
                merged += item.copy(days = localDays)
                push += HabitPush(item.soul, item.name.trim(), localDays, false, idx)
                continue
            }
            handledRemote += r.soul
            if (mirrorDeletes && r.trash && r.updatedAt >= item.updatedAt) {
                pulled++
                continue
            }
            val remoteDays = normalizeDays(r.days)
            val unionDays = normalizeDays(localDays + remoteDays)
            val mergedName = if (!mirrorDeletes && r.trash) item.name.trim() else if (item.updatedAt > r.updatedAt) item.name.trim() else r.name.trim()
            val mergedTs = maxOf(item.updatedAt, r.updatedAt)
            val idx = merged.size
            merged += LocalHabit(mergedName, unionDays, r.soul, mergedTs)
            if (unionDays != remoteDays || mergedName != r.name.trim() || r.trash) {
                push += HabitPush(r.soul, mergedName, unionDays, false, idx)
            }
            if (unionDays != localDays || mergedName != item.name.trim()) {
                pulled++
            }
        }

        for (r in remote) {
            if (r.soul in handledRemote || r.soul in deletedSouls || r.trash) continue
            merged += LocalHabit(r.name.trim(), normalizeDays(r.days), r.soul, r.updatedAt)
            pulled++
        }
        return HabitsSyncResult(merged, push, pulled)
    }

    fun splitNote(text: String): Pair<String, String> {
        val lines = text.lines()
        val title = lines.firstOrNull()?.trim()?.take(120).orEmpty()
        val body = lines.drop(1).joinToString("\n").trim()
        return if (title.isEmpty() && body.isEmpty()) "(empty)" to "" else title to body
    }

    fun joinNote(title: String, body: String): String {
        val t = title.trim()
        val b = body.trim()
        return when {
            t.isEmpty() -> b
            b.isEmpty() -> t
            else -> "$t\n$b"
        }
    }

    fun noteKey(title: String, body: String): String = "${title.trim().lowercase()}|${body.trim()}"

    /** Local notes not already present in [remote] (matched by title and body, deduplicated). */
    fun missingNotes(localTexts: List<String>, remote: List<Pair<String, String>>): List<Pair<String, String>> {
        val seen = remote.map { (t, b) -> noteKey(t, b) }.toMutableSet()
        return localTexts.map(::splitNote).filter { (t, b) -> seen.add(noteKey(t, b)) }
    }
}

/** Pure call-history helpers for the Calls mini app. */
object CallLogMath {
    const val CAP = 100

    data class CallEntry(val peer: String, val media: String, val dir: String, val ts: Long, val reason: String = "")

    fun add(list: List<CallEntry>, entry: CallEntry): List<CallEntry> = (listOf(entry) + list).take(CAP)

    fun directionLabel(dir: String, media: String): String {
        val kind = if (media == "video") "video" else "voice"
        return when (dir) {
            "out" -> "Outgoing $kind"
            "missed" -> "Missed $kind"
            else -> "Incoming $kind"
        }
    }
}

/** Pure cache TTL and eviction helpers for Radica's local persistent cache. */
object RadicaCacheMath {
    const val FRESH_TTL_MS = 3 * 60_000L
    const val HANDLE_TTL_MS = 15 * 60_000L
    const val MAX_CACHED_FEEDS = 60
    const val MAX_GLOBAL_POSTS = 80

    fun isStale(savedAt: Long, now: Long, ttlMs: Long = FRESH_TTL_MS): Boolean =
        savedAt <= 0L || now - savedAt >= ttlMs

    fun pruneFeedKeys(timestampsByKey: Map<String, Long>, maxEntries: Int = MAX_CACHED_FEEDS): List<String> {
        if (timestampsByKey.size <= maxEntries) return emptyList()
        return timestampsByKey.entries
            .sortedBy { it.value }
            .take(timestampsByKey.size - maxEntries)
            .map { it.key }
    }
}

/** Pure physics, difficulty scaling and collision helpers for the Liliput Run endless runner. */
object RunnerMath {
    const val GRAVITY = -1900f
    const val JUMP_VELOCITY = 800f
    const val DOUBLE_JUMP_VELOCITY = 720f
    const val FAST_FALL_VELOCITY = -900f
    const val BASE_SPEED = 225f
    const val MAX_SPEED = 520f

    enum class ObstacleKind { PIPE, SPIKES, BLOCK, FLYER }

    data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    fun speedForScore(score: Int): Float =
        (BASE_SPEED + score * 0.26f).coerceAtMost(MAX_SPEED)

    /** Advances vertical position/velocity; [y] is height above ground (>= 0). Returns (nextY, nextVy, landed). */
    fun stepJump(y: Float, vy: Float, dt: Float, gravity: Float = GRAVITY): Triple<Float, Float, Boolean> {
        val nextVy = vy + gravity * dt
        val nextY = y + nextVy * dt
        return if (nextY <= 0f) Triple(0f, 0f, true) else Triple(nextY, nextVy, false)
    }

    /** Mario-style variable jump: releasing touch early trims upward velocity. */
    fun cutJump(vy: Float): Float = if (vy > 220f) vy * 0.55f else vy

    fun overlaps(a: Box, b: Box, inset: Float = 0f): Boolean {
        val al = a.x + inset
        val ar = a.x + a.w - inset
        val ab = a.y + inset
        val at = a.y + a.h - inset
        if (al >= ar || ab >= at) return false
        return al < b.x + b.w && ar > b.x && ab < b.y + b.h && at > b.y
    }
}

/** Pure pixel-grid math and procedural wallpaper generators for Paint. Palette slots: 0=bg, 1=ink, 2=accent, 3=dim. */
object PaintMath {
    const val W = 24
    const val H = 42
    val generators = listOf("Waves", "Matrix", "Stars", "Circuit", "Kaleidoscope", "Dither")

    fun blank(): IntArray = IntArray(W * H)

    fun get(pixels: IntArray, x: Int, y: Int): Int =
        if (x in 0 until W && y in 0 until H) pixels[y * W + x].coerceIn(0, 3) else 0

    fun set(pixels: IntArray, x: Int, y: Int, color: Int, mirrorX: Boolean = false, mirrorY: Boolean = false) {
        val c = color.coerceIn(0, 3)
        fun plot(px: Int, py: Int) {
            if (px in 0 until W && py in 0 until H) pixels[py * W + px] = c
        }
        plot(x, y)
        if (mirrorX) plot(W - 1 - x, y)
        if (mirrorY) plot(x, H - 1 - y)
        if (mirrorX && mirrorY) plot(W - 1 - x, H - 1 - y)
    }

    fun floodFill(pixels: IntArray, startX: Int, startY: Int, replacement: Int): IntArray {
        val out = pixels.copyOf()
        if (startX !in 0 until W || startY !in 0 until H) return out
        val target = get(out, startX, startY)
        val rep = replacement.coerceIn(0, 3)
        if (target == rep) return out
        val queue = ArrayDeque<Int>()
        queue.add(startY * W + startX)
        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            if (out[idx] != target) continue
            out[idx] = rep
            val x = idx % W
            val y = idx / W
            if (x > 0 && out[idx - 1] == target) queue.add(idx - 1)
            if (x + 1 < W && out[idx + 1] == target) queue.add(idx + 1)
            if (y > 0 && out[idx - W] == target) queue.add(idx - W)
            if (y + 1 < H && out[idx + W] == target) queue.add(idx + W)
        }
        return out
    }

    fun encode(pixels: IntArray): String =
        CharArray(W * H) { i -> ('0'.code + get(pixels, i % W, i / W)).toChar() }.concatToString()

    fun decode(raw: String?): IntArray {
        val out = blank()
        if (raw == null) return out
        val n = minOf(raw.length, out.size)
        for (i in 0 until n) out[i] = (raw[i] - '0').coerceIn(0, 3)
        return out
    }

    fun generate(kind: String, seed: Int): IntArray {
        val out = blank()
        val rng = kotlin.random.Random(seed)
        when (kind) {
            "Waves" -> {
                val ph = rng.nextDouble() * 6.28
                for (y in 0 until H) for (x in 0 until W) {
                    val v = kotlin.math.sin(x * 0.45 + y * 0.18 + ph) + kotlin.math.cos(y * 0.35 - ph)
                    out[y * W + x] = when {
                        v > 1.05 -> 2
                        v > 0.35 -> 1
                        v > -0.35 -> 3
                        else -> 0
                    }
                }
            }
            "Matrix" -> {
                for (x in 0 until W step 2) {
                    val head = rng.nextInt(H)
                    val len = rng.nextInt(6, 16)
                    for (k in 0 until len) {
                        val y = (head - k + H) % H
                        out[y * W + x] = if (k == 0) 2 else if (k < 5) 1 else 3
                    }
                }
            }
            "Stars" -> {
                for (y in 0 until H) for (x in 0 until W) {
                    val r = rng.nextInt(100)
                    out[y * W + x] = when {
                        r < 3 -> 2
                        r < 8 -> 1
                        r < 14 -> 3
                        else -> 0
                    }
                }
                val mx = rng.nextInt(6, W - 6)
                val my = rng.nextInt(7, 15)
                for (dy in -3..3) for (dx in -3..3) {
                    if (dx * dx + dy * dy <= 9 && (dx - 1) * (dx - 1) + (dy + 1) * (dy + 1) > 5) {
                        set(out, mx + dx, my + dy, 2)
                    }
                }
            }
            "Circuit" -> {
                repeat(12) {
                    var x = rng.nextInt(W)
                    var y = rng.nextInt(H)
                    val color = if (rng.nextInt(4) == 0) 2 else 1
                    val steps = rng.nextInt(10, 26)
                    var dx = if (rng.nextBoolean()) 1 else 0
                    var dy = if (dx == 0) 1 else 0
                    set(out, x, y, 2)
                    repeat(steps) { s ->
                        if (s % 4 == 0 && rng.nextBoolean()) {
                            dx = if (dx == 0) (if (rng.nextBoolean()) 1 else -1) else 0
                            dy = if (dx == 0) (if (rng.nextBoolean()) 1 else -1) else 0
                        }
                        x = (x + dx).coerceIn(0, W - 1)
                        y = (y + dy).coerceIn(0, H - 1)
                        set(out, x, y, if (s == steps - 1) 2 else color)
                    }
                    set(out, (x + 1).coerceIn(0, W - 1), y, 3)
                }
            }
            "Kaleidoscope" -> {
                val halfW = W / 2
                val halfH = H / 2
                for (y in 0 until halfH) for (x in 0 until halfW) {
                    val v = ((x * x + y * y + rng.nextInt(4)) % 7)
                    val col = when (v) {
                        0 -> 2
                        1, 2 -> 1
                        3 -> 3
                        else -> 0
                    }
                    set(out, x, y, col, mirrorX = true, mirrorY = true)
                }
            }
            else -> {
                val bayer = arrayOf(
                    intArrayOf(0, 8, 2, 10),
                    intArrayOf(12, 4, 14, 6),
                    intArrayOf(3, 11, 1, 9),
                    intArrayOf(15, 7, 13, 5)
                )
                val shift = rng.nextInt(4)
                for (y in 0 until H) for (x in 0 until W) {
                    val grad = (y.toDouble() / (H - 1)) * 16.0
                    val t = bayer[(y + shift) % 4][(x + shift) % 4].toDouble()
                    out[y * W + x] = when {
                        grad > t + 5 -> 2
                        grad > t -> 1
                        grad > t - 4 -> 3
                        else -> 0
                    }
                }
            }
        }
        return out
    }
}

/** Polyphonic 44.1 kHz 16-step melody synthesizer with delicate acoustic/ambient voices & pattern generator. */
object MelodyMath {
    const val RATE = 44100
    const val STEPS = 16
    const val ROWS = 8

    data class Scale(val name: String, val hz: DoubleArray)

    val scales = listOf(
        Scale("Pentatonic", doubleArrayOf(261.63, 293.66, 329.63, 392.00, 440.00, 523.25, 587.33, 659.25)),
        Scale("Minor", doubleArrayOf(220.00, 246.94, 261.63, 293.66, 329.63, 349.23, 392.00, 440.00)),
        Scale("Hirajoshi", doubleArrayOf(220.00, 246.94, 261.63, 329.63, 349.23, 440.00, 493.88, 523.25)),
        Scale("Major", doubleArrayOf(261.63, 293.66, 329.63, 349.23, 392.00, 440.00, 493.88, 523.25)),
        Scale("Lullaby", doubleArrayOf(523.25, 587.33, 659.25, 783.99, 880.00, 1046.50, 1174.66, 1318.51)),
        Scale("Dream", doubleArrayOf(261.63, 293.66, 329.63, 369.99, 392.00, 440.00, 493.88, 523.25))
    )
    val waves = listOf("Kalimba", "Music Box", "Bell", "Rhodes", "Harp", "Pad", "Chiptune", "Pulse")
    val styles = listOf("Lullaby", "Chill", "Ambient", "Arp", "Arcade", "Random")

    fun emptySteps(): IntArray = IntArray(STEPS) { -1 }

    fun encodeSteps(steps: IntArray): String =
        IntArray(STEPS) { i -> steps.getOrElse(i) { -1 }.coerceIn(-1, ROWS - 1) }.joinToString(",")

    fun decodeSteps(raw: String?): IntArray {
        val out = emptySteps()
        if (raw.isNullOrBlank()) return out
        val parts = raw.split(",")
        for (i in 0 until minOf(STEPS, parts.size)) {
            out[i] = parts[i].trim().toIntOrNull()?.coerceIn(-1, ROWS - 1) ?: -1
        }
        return out
    }

    fun generate(style: String, seed: Int): IntArray {
        val rng = kotlin.random.Random(seed)
        val out = emptySteps()
        when (style) {
            "Lullaby" -> {
                val roots = intArrayOf(0, 2, 3, 4)
                val base = roots[rng.nextInt(roots.size)]
                val phrase = intArrayOf(
                    base, -1, (base + 2).coerceIn(0, ROWS - 1), -1,
                    (base + 3).coerceIn(0, ROWS - 1), (base + 2).coerceIn(0, ROWS - 1), -1, -1,
                    (base + 1).coerceIn(0, ROWS - 1), -1, (base + 3).coerceIn(0, ROWS - 1), -1,
                    (base + 2).coerceIn(0, ROWS - 1), -1, base, -1
                )
                for (i in 0 until STEPS) {
                    out[i] = phrase[i]
                    if (out[i] == -1 && i % 4 == 3 && rng.nextInt(3) == 0) {
                        out[i] = (base + rng.nextInt(1, 4)).coerceIn(0, ROWS - 1)
                    }
                }
            }
            "Ambient" -> {
                val count = rng.nextInt(5, 9)
                val slots = (0 until STEPS).shuffled(rng).take(count).sorted()
                var note = rng.nextInt(1, ROWS - 1)
                for (idx in slots) {
                    note = (note + rng.nextInt(-2, 3)).coerceIn(0, ROWS - 1)
                    out[idx] = note
                }
            }
            "Arp" -> {
                val root = rng.nextInt(0, 3)
                val motif = intArrayOf(root, root + 2, root + 4, root + 5)
                for (i in 0 until STEPS) {
                    val shift = if ((i / 4) % 2 == 1) 1 else 0
                    out[i] = if (i % 4 == 3 && rng.nextInt(3) == 0) -1 else (motif[i % 4] + shift).coerceIn(0, ROWS - 1)
                }
            }
            "Chill" -> {
                var note = rng.nextInt(2, 6)
                for (i in 0 until STEPS) {
                    out[i] = if (i % 2 == 0 || rng.nextInt(4) == 0) {
                        note = (note + rng.nextInt(-2, 3)).coerceIn(0, ROWS - 1)
                        note
                    } else -1
                }
            }
            "Arcade" -> {
                for (i in 0 until STEPS) {
                    out[i] = when {
                        i % 4 == 0 -> rng.nextInt(0, 3)
                        i % 2 == 1 -> rng.nextInt(3, ROWS)
                        rng.nextBoolean() -> rng.nextInt(2, ROWS - 1)
                        else -> -1
                    }
                }
            }
            else -> {
                for (i in 0 until STEPS) {
                    out[i] = if (rng.nextInt(10) < 3) -1 else rng.nextInt(0, ROWS)
                }
            }
        }
        return out
    }

    fun stepMs(bpm: Int): Int = (60_000 / bpm.coerceIn(70, 200) / 4).coerceAtLeast(60)

    fun notesForSteps(steps: IntArray, scaleIdx: Int, bpm: Int): List<Note> {
        val hz = scales[scaleIdx.coerceIn(0, scales.lastIndex)].hz
        val ms = stepMs(bpm)
        return List(STEPS) { i ->
            val r = steps.getOrElse(i) { -1 }
            Note(if (r in 0 until ROWS) hz[r] else 0.0, ms)
        }
    }

    private fun durationSec(waveIdx: Int): Double = when (waveIdx) {
        0 -> 0.65 // Kalimba
        1 -> 0.85 // Music Box
        2 -> 1.05 // Bell
        3 -> 0.75 // Rhodes
        4 -> 0.80 // Harp
        5 -> 0.95 // Pad
        6 -> 0.24 // Chiptune
        else -> 0.22 // Pulse
    }

    private fun attackSec(waveIdx: Int): Double = when (waveIdx) {
        0 -> 0.004
        1 -> 0.003
        2 -> 0.005
        3 -> 0.008
        4 -> 0.005
        5 -> 0.055
        6 -> 0.004
        else -> 0.004
    }

    /** Polyphonic voice mixer with anti-click envelopes and optional soft echo. */
    class VoiceEngine {
        private class Voice(val hz: Double, val waveIdx: Int, var age: Int, val durSamples: Int)

        private val voices = ArrayList<Voice>(8)
        private val delayBuf = DoubleArray((RATE * 0.185).toInt())
        private var delayPos = 0

        fun reset() {
            voices.clear()
            delayBuf.fill(0.0)
            delayPos = 0
        }

        fun trigger(hz: Double, waveIdx: Int) {
            if (hz <= 0.0) return
            val wIdx = waveIdx.coerceIn(0, waves.lastIndex)
            if (voices.size >= 8) voices.removeAt(0)
            val durSamples = (RATE * durationSec(wIdx)).toInt()
            voices.add(Voice(hz, wIdx, 0, durSamples))
        }

        private fun sampleVoice(v: Voice): Double {
            val t = v.age.toDouble() / RATE
            val w = 2.0 * kotlin.math.PI * v.hz * t
            val atk = minOf(1.0, t / attackSec(v.waveIdx))
            val fadeSamples = RATE * 0.014
            val endFade = ((v.durSamples - v.age) / fadeSamples).coerceIn(0.0, 1.0)
            val raw = when (v.waveIdx) {
                0 -> (kotlin.math.sin(w) * kotlin.math.exp(-5.2 * t) +
                    0.22 * kotlin.math.sin(2.0 * w) * kotlin.math.exp(-9.5 * t) +
                    0.16 * kotlin.math.sin(2.92 * w) * kotlin.math.exp(-34.0 * t)) * 0.78
                1 -> (kotlin.math.sin(w) * kotlin.math.exp(-3.8 * t) +
                    0.28 * kotlin.math.sin(2.0 * w) * kotlin.math.exp(-6.5 * t) +
                    0.14 * kotlin.math.sin(3.0 * w) * kotlin.math.exp(-11.0 * t) +
                    0.08 * kotlin.math.sin(4.02 * w) * kotlin.math.exp(-18.0 * t) +
                    0.06 * kotlin.math.sin(6.2 * w) * kotlin.math.exp(-48.0 * t)) * 0.72
                2 -> {
                    val mod = 0.55 * kotlin.math.exp(-7.5 * t) * kotlin.math.sin(2.0 * w)
                    (kotlin.math.sin(w + mod) * kotlin.math.exp(-2.9 * t) +
                        0.18 * kotlin.math.sin(3.0 * w) * kotlin.math.exp(-7.0 * t)) * 0.75
                }
                3 -> {
                    val trem = 1.0 - 0.10 * (0.5 + 0.5 * kotlin.math.sin(2.0 * kotlin.math.PI * 4.5 * t))
                    ((kotlin.math.sin(w) * kotlin.math.exp(-3.4 * t) +
                        0.26 * kotlin.math.sin(2.0 * w) * kotlin.math.exp(-6.0 * t) +
                        0.09 * kotlin.math.sin(3.0 * w) * kotlin.math.exp(-10.0 * t)) * trem +
                        0.12 * kotlin.math.sin(7.0 * w) * kotlin.math.exp(-38.0 * t)) * 0.74
                }
                4 -> (kotlin.math.sin(w) * kotlin.math.exp(-3.6 * t) +
                    0.36 * kotlin.math.sin(2.0 * w) * kotlin.math.exp(-5.8 * t) +
                    0.18 * kotlin.math.sin(3.0 * w) * kotlin.math.exp(-9.0 * t) +
                    0.08 * kotlin.math.sin(4.0 * w) * kotlin.math.exp(-14.0 * t)) * 0.66
                5 -> (0.55 * kotlin.math.sin(w) +
                    0.32 * kotlin.math.sin(w * 1.004) +
                    0.22 * kotlin.math.sin(w * 0.996) +
                    0.16 * kotlin.math.sin(2.0 * w) * kotlin.math.exp(-3.5 * t)) * kotlin.math.exp(-2.0 * t) * 0.65
                6 -> {
                    val phase = (v.hz * t) % 1.0
                    val tri = 1.0 - 4.0 * kotlin.math.abs((phase + 0.25) % 1.0 - 0.5)
                    val sq = if (phase < 0.5) 1.0 else -1.0
                    (0.65 * tri + 0.35 * sq) * kotlin.math.exp(-6.5 * t) * 0.60
                }
                else -> {
                    val phase = (v.hz * t) % 1.0
                    (if (phase < 0.25) 1.0 else -1.0) * kotlin.math.exp(-7.5 * t) * 0.48
                }
            }
            return raw * atk * endFade
        }

        fun renderSamples(count: Int, volume: Double, echo: Boolean): ShortArray {
            val out = ShortArray(count)
            val amp = Short.MAX_VALUE * volume
            for (i in 0 until count) {
                var dry = 0.0
                var vi = voices.lastIndex
                while (vi >= 0) {
                    val v = voices[vi]
                    dry += sampleVoice(v)
                    v.age++
                    if (v.age >= v.durSamples) voices.removeAt(vi)
                    vi--
                }
                val mixed = if (echo) {
                    val delayed = delayBuf[delayPos]
                    delayBuf[delayPos] = dry + 0.24 * delayed
                    delayPos = (delayPos + 1) % delayBuf.size
                    dry + 0.22 * delayed
                } else {
                    dry
                }
                val limited = kotlin.math.tanh(mixed * 0.95)
                out[i] = (limited * amp).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            return out
        }
    }

    fun synthPcm(
        steps: IntArray,
        scaleIdx: Int,
        waveIdx: Int,
        bpm: Int,
        volume: Double = 0.34,
        echo: Boolean = true
    ): ShortArray {
        val hz = scales[scaleIdx.coerceIn(0, scales.lastIndex)].hz
        val stepSamples = RATE * stepMs(bpm) / 1000
        val engine = VoiceEngine()
        // Pass 1 warms up note ring-out tails & echo buffer for seamless looping.
        for (i in 0 until STEPS) {
            val r = steps.getOrElse(i) { -1 }
            if (r in 0 until ROWS) engine.trigger(hz[r], waveIdx)
            engine.renderSamples(stepSamples, volume, echo)
        }
        val out = ShortArray(STEPS * stepSamples)
        var offset = 0
        for (i in 0 until STEPS) {
            val r = steps.getOrElse(i) { -1 }
            if (r in 0 until ROWS) engine.trigger(hz[r], waveIdx)
            val chunk = engine.renderSamples(stepSamples, volume, echo)
            chunk.copyInto(out, offset)
            offset += stepSamples
        }
        return out
    }

    fun synthSingleNote(hz: Double, waveIdx: Int, echo: Boolean = true, volume: Double = 0.36): ShortArray {
        if (hz <= 0.0) return ShortArray(0)
        val wIdx = waveIdx.coerceIn(0, waves.lastIndex)
        val engine = VoiceEngine()
        engine.trigger(hz, wIdx)
        val total = minOf((RATE * (durationSec(wIdx) + if (echo) 0.18 else 0.0)).toInt(), RATE)
        return engine.renderSamples(total, volume, echo)
    }
}
