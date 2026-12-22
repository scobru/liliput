package com.vibe.retralauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeatherTest {
    private val texas = Weather.Place("Milano", "United States", 30.71, -96.86, 421)
    private val italy = Weather.Place("Milano", "Italia", 45.46, 9.19, 1_371_498)
    private val romania = Weather.Place("Romania", "Romania", 46.0, 25.0, 19_020_271)

    @Test
    fun picksTheBiggestPlaceWithTheTypedName() {
        assertEquals(italy, Weather.pickPlace("milano", listOf(romania, texas, italy)))
        assertEquals(italy, Weather.pickPlace("Milano, Italia", listOf(texas, italy)))
    }

    @Test
    fun fallsBackToTheFirstMatch() {
        assertEquals(texas, Weather.pickPlace("Milan", listOf(texas, italy)))
        assertNull(Weather.pickPlace("Milano", emptyList()))
    }

    @Test
    fun labelShowsTheCountry() {
        assertEquals("Milano, Italia", italy.label)
        assertEquals("Romania", romania.label)
    }
}
