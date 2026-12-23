package com.vibe.retralauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar

class RatioLogicTest {
    private fun cal(dow: Int, h: Int, m: Int, s: Int = 0): Calendar = GregorianCalendar(2026, Calendar.DECEMBER, 14).apply {
        // Adjust day-of-month so DAY_OF_WEEK matches dow cleanly (Dec 14 2026 is Monday = 2)
        val shift = (dow - get(Calendar.DAY_OF_WEEK) + 7) % 7
        add(Calendar.DAY_OF_MONTH, shift)
        set(Calendar.HOUR_OF_DAY, h)
        set(Calendar.MINUTE, m)
        set(Calendar.SECOND, s)
    }

    @Test fun clockStylesFormatCleanly() {
        val c = cal(Calendar.MONDAY, 14, 30, 5)
        assertEquals("14:30", ClockStyle.MINIMAL.format(c, use24h = true, showSeconds = false))
        assertEquals("2:30:05 PM", ClockStyle.BOLD.format(c, use24h = false, showSeconds = true))
        assertEquals("02  30\nPM", ClockStyle.FLIP.format(c, use24h = false, showSeconds = false))
        assertEquals("half past\ntwo", ClockStyle.WORD.format(c, use24h = false))
        assertEquals("01110\n011110", ClockStyle.BINARY.format(c, use24h = true))
        val bar = ClockStyle.BAR.format(cal(Calendar.MONDAY, 12, 0), use24h = true)
        assertTrue(bar.endsWith("50% of day"))
    }

    @Test fun wordClockQuarterToRollover() {
        assertEquals("quarter to\none", ClockStyle.WORD.format(cal(Calendar.MONDAY, 12, 45), use24h = false))
        assertEquals("quarter to\nzero", ClockStyle.WORD.format(cal(Calendar.MONDAY, 23, 45), use24h = true))
    }

    @Test fun categorizerMapsLiliputAndSystemApps() {
        assertEquals("Liliput", AppCategorizer.categorize(-1, "Notes", "liliput.notes"))
        assertEquals("Shortcuts", AppCategorizer.categorize(-1, "Blog", "web.1"))
        assertEquals("Games", AppCategorizer.categorize(AppCategorizer.CAT_GAME, "Chess", "com.chess"))
        assertEquals("Communication", AppCategorizer.categorize(-1, "WhatsApp", "com.whatsapp"))
        assertEquals("Other", AppCategorizer.categorize(-1, "Mystery", "com.example.mystery"))
    }

    @Test fun categorySortKeepsOtherLastUnlessCustomOrdered() {
        val sorted = AppCategorizer.sortCategories(listOf("Other", "Media", "Liliput", "Custom"))
        assertEquals(listOf("Liliput", "Media", "Custom", "Other"), sorted)

        val custom = AppCategorizer.sortCategories(listOf("Other", "Media", "Liliput"), listOf("Other", "Media"))
        assertEquals(listOf("Other", "Media", "Liliput"), custom)
    }

    @Test fun focusScheduleSameDayAndOvernight() {
        // Monday only (bit 0 = 1)
        val daytime = FocusScheduleMath.FocusWindow(1L, 9, 0, 17, 0, daysMask = 1)
        assertTrue(FocusScheduleMath.isActive(daytime, cal(Calendar.MONDAY, 12, 0)))
        assertFalse(FocusScheduleMath.isActive(daytime, cal(Calendar.MONDAY, 17, 0)))
        assertFalse(FocusScheduleMath.isActive(daytime, cal(Calendar.TUESDAY, 12, 0)))

        // Overnight 22:00 - 07:00 starting Monday -> active Tuesday 06:30, inactive Monday 21:00
        val overnight = FocusScheduleMath.FocusWindow(2L, 22, 0, 7, 0, daysMask = 1)
        assertTrue(FocusScheduleMath.isActive(overnight, cal(Calendar.MONDAY, 23, 0)))
        assertTrue(FocusScheduleMath.isActive(overnight, cal(Calendar.TUESDAY, 6, 30)))
        assertFalse(FocusScheduleMath.isActive(overnight, cal(Calendar.TUESDAY, 23, 0)))
    }

    @Test fun pomodoroAndDockMath() {
        assertEquals("25:00", PomodoroMath.formatRemaining(PomodoroMath.WORK_MS))
        assertEquals("00:05", PomodoroMath.formatRemaining(4500L))
        var dock = emptyList<String>()
        listOf("a", "b", "c", "d", "e", "f").forEach { dock = DockMath.add(dock, it) }
        assertEquals(listOf("a", "b", "c", "d", "e"), dock)
        dock = DockMath.toggle(dock, "c")
        assertEquals(listOf("a", "b", "d", "e"), dock)
    }

    @Test fun badgeMathFormatsAndResolves() {
        assertEquals("", BadgeMath.formatCount(0))
        assertEquals("5", BadgeMath.formatCount(5))
        assertEquals("99", BadgeMath.formatCount(99))
        assertEquals("99+", BadgeMath.formatCount(120))

        val resolved = BadgeMath.resolve(
            activeNotifsByPkg = mapOf(
                "com.whatsapp" to 2,
                "com.android.dialer" to 3,
                "com.example.mail" to 1,
                "liliput.ignore" to 9
            ),
            unreadChatsByPkg = mapOf(
                "com.whatsapp" to 5, // muted app: unread chats > active notifs
                "org.telegram.messenger" to 1
            ),
            totalUnreadChats = 6,
            unreadFreenetMessages = 2,
            missedFreenetCalls = 1
        )
        assertEquals(5, resolved["com.whatsapp"])
        assertEquals(1, resolved["org.telegram.messenger"])
        assertEquals(1, resolved["com.example.mail"])
        assertEquals(6, resolved["liliput.chats"])
        assertEquals(2, resolved["liliput.messages"])
        assertEquals(1, resolved["liliput.calls"])
        assertEquals(3, resolved["com.google.android.dialer"]) // telecom and dialer notifications show on every dialer
        assertFalse("liliput.phone" in resolved)
        assertFalse("liliput.ignore" in resolved)
    }

    @Test fun iconFitFillsTheSquareWithTheVisiblePart() {
        val n = IconFit.PROBE
        fun icon(xs: IntRange, ys: IntRange, argb: Int = 0xFF000000.toInt()) =
            IntArray(n * n) { if (it % n in xs && it / n in ys) argb else 0 }
        // Already edge to edge: unchanged.
        assertEquals(IconFit.Bounds(0, 0, 72), IconFit.fit(icon(0 until n, 0 until n), 72))
        // Visible part in the middle half: drawn twice as big, still centered.
        assertEquals(IconFit.Bounds(-36, -36, 144), IconFit.fit(icon(24 until 72, 24 until 72), 72))
        // Tall and off center (a handset): height fills the square, width is centered.
        assertEquals(IconFit.Bounds(0, -36, 144), IconFit.fit(icon(12 until 36, 24 until 72), 72))
        // Tiny, empty or shadow-only icons are not blown up without limit.
        assertEquals(288, IconFit.fit(icon(47..48, 47..48), 72).side)
        assertEquals(IconFit.Bounds(0, 0, 72), IconFit.fit(icon(0 until n, 0 until n, 0x10000000), 72))
    }
}
