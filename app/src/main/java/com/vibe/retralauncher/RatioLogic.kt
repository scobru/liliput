package com.vibe.retralauncher

import java.util.Calendar
import java.util.Locale

/** Clock face styles inspired by Blloc Ratio. */
enum class ClockStyle(val displayName: String) {
    MINIMAL("Minimal"),
    BOLD("Bold"),
    FLIP("Flip Clock"),
    WORD("Word Clock"),
    BINARY("Binary"),
    BAR("Day Progress"),
    ANALOG("Analog");

    fun format(cal: Calendar, use24h: Boolean, showSeconds: Boolean = false): String {
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)
        val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12
        val displayHour = if (use24h) hour24 else hour12
        val ampm = if (!use24h) (if (hour24 < 12) "AM" else "PM") else ""

        return when (this) {
            MINIMAL, BOLD -> {
                val base = if (use24h) "%02d:%02d".format(Locale.US, displayHour, minute)
                else "%d:%02d".format(Locale.US, displayHour, minute)
                val sec = if (showSeconds) ":%02d".format(Locale.US, second) else ""
                val suffix = if (ampm.isNotEmpty()) " $ampm" else ""
                "$base$sec$suffix"
            }
            FLIP -> {
                val base = "%02d  %02d".format(Locale.US, displayHour, minute) +
                    if (showSeconds) "  %02d".format(Locale.US, second) else ""
                if (ampm.isNotEmpty()) "$base\n$ampm" else base
            }
            WORD -> {
                val base = when (minute) {
                    0 -> "${numberToWord(displayHour)}\no'clock"
                    15 -> "quarter past\n${numberToWord(displayHour)}"
                    30 -> "half past\n${numberToWord(displayHour)}"
                    45 -> {
                        val nextHour = if (use24h) (displayHour + 1) % 24 else if (displayHour == 12) 1 else displayHour + 1
                        "quarter to\n${numberToWord(nextHour)}"
                    }
                    else -> "${numberToWord(displayHour)}\n${numberToWord(minute)}"
                }
                if (showSeconds) "$base\n${numberToWord(second)}" else base
            }
            BINARY -> {
                val hBin = Integer.toBinaryString(displayHour).padStart(5, '0')
                val mBin = Integer.toBinaryString(minute).padStart(6, '0')
                if (showSeconds) "$hBin\n$mBin\n${Integer.toBinaryString(second).padStart(6, '0')}"
                else "$hBin\n$mBin"
            }
            BAR -> {
                val progress = dayProgressPercent(hour24, minute)
                val filled = progress / 5
                val empty = 20 - filled
                "${"▓".repeat(filled)}${"░".repeat(empty)}\n${progress}% of day"
            }
            ANALOG -> {
                if (showSeconds) "%02d:%02d:%02d".format(Locale.US, displayHour, minute, second)
                else "%02d:%02d".format(Locale.US, displayHour, minute)
            }
        }
    }

    companion object {
        fun dayProgressPercent(hour24: Int, minute: Int): Int =
            ((hour24 * 60 + minute) * 100 / 1440).coerceIn(0, 100)

        fun fromKey(key: String?): ClockStyle =
            entries.firstOrNull { it.name == key } ?: MINIMAL

        private fun numberToWord(n: Int): String {
            val ones = arrayOf(
                "zero", "one", "two", "three", "four", "five",
                "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
                "eighteen", "nineteen"
            )
            val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty")
            return when {
                n < 0 -> ones[0]
                n < 20 -> ones[n]
                n % 10 == 0 -> tens.getOrElse(n / 10) { n.toString() }
                else -> "${tens.getOrElse(n / 10) { "" }}\n${ones[n % 10]}"
            }
        }
    }
}

/** Auto-categorization and ordering for the Ratio Tiles app drawer. */
object AppCategorizer {
    // Matches Android ApplicationInfo.CATEGORY_* values (API 26+) so unit tests run on JVM without Android SDK constants.
    const val CAT_GAME = 0
    const val CAT_AUDIO = 1
    const val CAT_VIDEO = 2
    const val CAT_IMAGE = 3
    const val CAT_SOCIAL = 4
    const val CAT_NEWS = 5
    const val CAT_MAPS = 6
    const val CAT_PRODUCTIVITY = 7

    val DEFAULT_ORDER = listOf(
        "Liliput", "Communication", "Media", "Productivity", "Social",
        "Tools", "Travel", "Finance", "News", "Shopping", "Health", "Games", "System", "Other"
    )

    fun categorize(systemCategory: Int, label: String, pkg: String): String {
        if (pkg.startsWith("liliput.")) return "Liliput"
        if (pkg.startsWith("web.") || pkg.startsWith("shortcut.")) return "Shortcuts"

        when (systemCategory) {
            CAT_GAME -> return "Games"
            CAT_AUDIO, CAT_VIDEO, CAT_IMAGE -> return "Media"
            CAT_SOCIAL -> return "Social"
            CAT_NEWS -> return "News"
            CAT_MAPS -> return "Travel"
            CAT_PRODUCTIVITY -> return "Productivity"
        }

        val name = label.lowercase()
        val p = pkg.lowercase()
        return when {
            name.contains("mail") || name.contains("chat") || name.contains("message") ||
                name.contains("phone") || name.contains("dial") || name.contains("call") ||
                p.contains("whatsapp") || p.contains("telegram") || p.contains("signal") ||
                p.contains("discord") || p.contains("slack") -> "Communication"
            name.contains("camera") || name.contains("photo") || name.contains("gallery") ||
                name.contains("music") || name.contains("spotify") || name.contains("podcast") ||
                name.contains("video") || p.contains("youtube") || p.contains("vlc") -> "Media"
            name.contains("map") || name.contains("uber") || name.contains("transit") ||
                name.contains("flight") || name.contains("train") -> "Travel"
            name.contains("bank") || name.contains("pay") || name.contains("wallet") ||
                name.contains("finance") -> "Finance"
            name.contains("shop") || name.contains("store") || name.contains("amazon") ||
                name.contains("ebay") -> "Shopping"
            name.contains("fit") || name.contains("health") || name.contains("sport") -> "Health"
            name.contains("note") || name.contains("calendar") || name.contains("docs") ||
                name.contains("drive") || name.contains("task") -> "Productivity"
            name.contains("calc") || name.contains("clock") || name.contains("file") ||
                name.contains("browser") || p.contains("chrome") || p.contains("firefox") ||
                p.contains("brave") -> "Tools"
            name.contains("setting") || name.contains("system") -> "System"
            else -> "Other"
        }
    }

    fun sortCategories(categories: Collection<String>, customOrder: List<String> = emptyList()): List<String> {
        val rank = HashMap<String, Int>()
        customOrder.forEachIndexed { i, c -> if (c !in rank) rank[c] = i }
        val offset = rank.size
        DEFAULT_ORDER.forEachIndexed { i, c -> if (c !in rank) rank[c] = offset + i }
        return categories.distinct().sortedWith(
            compareBy<String>(
                { if (it == "Other" && it !in customOrder) Int.MAX_VALUE else rank[it] ?: (Int.MAX_VALUE - 1) },
                { it.lowercase() }
            )
        )
    }
}

/** Pure schedule window matching for Focus Hours (supports overnight windows and minSdk 24 Calendar). */
object FocusScheduleMath {
    data class FocusWindow(
        val id: Long,
        val startHour: Int,
        val startMinute: Int,
        val endHour: Int,
        val endMinute: Int,
        val daysMask: Int, // bit 0 = Mon .. bit 6 = Sun
        val enabled: Boolean = true
    )

    fun dayBit(calendarDayOfWeek: Int): Int = (calendarDayOfWeek + 5) % 7

    fun isActive(w: FocusWindow, now: Calendar): Boolean {
        if (!w.enabled || w.daysMask == 0) return false
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val startMin = w.startHour * 60 + w.startMinute
        val endMin = w.endHour * 60 + w.endMinute
        val todayBit = dayBit(now.get(Calendar.DAY_OF_WEEK))
        val yesterdayBit = (todayBit + 6) % 7

        return when {
            startMin < endMin -> (w.daysMask and (1 shl todayBit)) != 0 && nowMin in startMin until endMin
            startMin > endMin -> {
                val afterStartToday = nowMin >= startMin && (w.daysMask and (1 shl todayBit)) != 0
                val beforeEndFromYesterday = nowMin < endMin && (w.daysMask and (1 shl yesterdayBit)) != 0
                afterStartToday || beforeEndFromYesterday
            }
            else -> false
        }
    }

    fun formatWindow(w: FocusWindow): String =
        "%02d:%02d–%02d:%02d".format(Locale.US, w.startHour, w.startMinute, w.endHour, w.endMinute)
}

/** Pure Pomodoro & Dock helpers. */
object PomodoroMath {
    const val WORK_MS = 25 * 60_000L
    const val BREAK_MS = 5 * 60_000L

    fun formatRemaining(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val totalSec = (clamped + 999L) / 1000L
        val m = totalSec / 60L
        val s = totalSec % 60L
        return "%02d:%02d".format(Locale.US, m, s)
    }
}

object DockMath {
    const val MAX_DOCK = 5

    fun add(list: List<String>, pkg: String): List<String> =
        if (pkg in list || list.size >= MAX_DOCK) list else list + pkg

    fun remove(list: List<String>, pkg: String): List<String> =
        list.filterNot { it == pkg }

    fun toggle(list: List<String>, pkg: String): List<String> =
        if (pkg in list) remove(list, pkg) else add(list, pkg)
}

/** Where to draw an icon so that its visible part, not its transparent margin, fills a square. */
object IconFit {
    /** Side of the square test drawing that [fit] reads. */
    const val PROBE = 96
    private const val MIN_ALPHA = 32 // ignores soft shadows

    data class Bounds(val left: Int, val top: Int, val side: Int)

    /** [pixels] is the whole icon drawn at [PROBE] x [PROBE], as ARGB. */
    fun fit(pixels: IntArray, sizePx: Int): Bounds {
        val visible = pixels.indices.filter { pixels[it] ushr 24 >= MIN_ALPHA }
        if (visible.isEmpty()) return Bounds(0, 0, sizePx)
        val left = visible.minOf { it % PROBE }
        val right = visible.maxOf { it % PROBE } + 1
        val top = visible.first() / PROBE
        val bottom = visible.last() / PROBE + 1
        // A nearly empty icon is not blown up more than 4 times.
        val scale = sizePx.toFloat() / maxOf(right - left, bottom - top, PROBE / 4)
        return Bounds(
            Math.round((sizePx - (left + right) * scale) / 2f),
            Math.round((sizePx - (top + bottom) * scale) / 2f),
            Math.round(PROBE * scale)
        )
    }
}

/** Pure badge count aggregation for launcher icons, dock, mini apps, and collapsed categories. */
object BadgeMath {
    private val DIALER_PACKAGES = setOf(
        "com.android.server.telecom", "com.android.dialer", "com.google.android.dialer",
        "com.samsung.android.dialer", "com.samsung.android.incallui"
    )

    fun formatCount(count: Int): String = when {
        count <= 0 -> ""
        count > 99 -> "99+"
        else -> count.toString()
    }

    fun resolve(
        activeNotifsByPkg: Map<String, Int>,
        unreadChatsByPkg: Map<String, Int>,
        totalUnreadChats: Int,
        unreadFreenetMessages: Int,
        missedFreenetCalls: Int
    ): Map<String, Int> {
        val out = HashMap<String, Int>()
        val allPkgs = HashSet<String>(activeNotifsByPkg.keys).apply { addAll(unreadChatsByPkg.keys) }
        for (pkg in allPkgs) {
            if (pkg.startsWith("liliput.")) continue
            val n = maxOf(activeNotifsByPkg[pkg] ?: 0, unreadChatsByPkg[pkg] ?: 0)
            if (n > 0) out[pkg] = n
        }
        if (totalUnreadChats > 0) out["liliput.chats"] = totalUnreadChats
        if (unreadFreenetMessages > 0) out["liliput.messages"] = unreadFreenetMessages
        if (missedFreenetCalls > 0) out["liliput.calls"] = missedFreenetCalls
        // missed calls notify from telecom, not the dialer: show them on whichever dialer is installed
        val phoneCount = DIALER_PACKAGES.sumOf { activeNotifsByPkg[it] ?: 0 }
        if (phoneCount > 0) DIALER_PACKAGES.forEach { out[it] = phoneCount }
        return out
    }
}
