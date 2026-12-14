package com.vibe.retralauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniLogicTest {
    private fun calc(vararg keys: String) = Calc().apply { keys.forEach { press(it) } }

    @Test fun calcBasics() {
        assertEquals("5", calc("2", "+", "3", "=").display)
        assertEquals("20", calc("2", "+", "3", "×", "4", "=").display) // left to right
        assertEquals("Error", calc("7", "÷", "0", "=").display)
        assertEquals("2.75", calc("1", ".", "5", "+", "1", ".", "2", "5", "=").display)
        assertEquals("0.3", calc(".", "1", "+", ".", "2", "=").display)
        assertEquals("12", calc("1", "2", "3", "<").display)
        assertEquals("-4", calc("4", "+/-").display)
        assertEquals("2 + 3 =", calc("2", "+", "3", "=").history)
    }

    @Test fun units() {
        assertEquals(1.609344, Units.convert(0, 1.0, 4, 1), 1e-9) // mi -> km
        assertEquals(212.0, Units.convert(4, 100.0, 0, 1), 1e-9)  // C -> F
        assertEquals(-273.15, Units.convert(4, 0.0, 2, 0), 1e-9)  // K -> C
        assertEquals(453.59237, Units.convert(1, 1.0, 2, 1), 1e-9) // lb -> g
    }

    @Test fun days() {
        val today = Triple(2026, 12, 14)
        assertEquals(11L, DaysMath.daysFrom(today, Triple(2026, 12, 25), false))
        assertEquals(-347L, DaysMath.daysFrom(today, Triple(2026, 1, 1), false))
        assertEquals(81L, DaysMath.daysFrom(today, Triple(1990, 3, 5), true))
        assertEquals(0L, DaysMath.daysFrom(today, Triple(1990, 12, 14), true))
        assertEquals(Triple(2028, 2, 29), DaysMath.parse("2028-02-29"))
        assertNull(DaysMath.parse("2028-13-01"))
        assertNull(DaysMath.parse("tomorrow"))
    }
}
