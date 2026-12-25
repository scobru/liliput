package com.vibe.retralauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniLogicTest {
    @Test fun days() {
        assertEquals(Triple(2028, 2, 29), DaysMath.parse("2028-02-29"))
        assertNull(DaysMath.parse("2028-13-01"))
        assertNull(DaysMath.parse("tomorrow"))
        assertEquals("1990-03-05", DaysMath.day("1990-3-5"))
        assertNull(DaysMath.day("2026-02-30"))
        assertEquals("YEARLY", DaysMath.yearly("1990-03-05"))
        assertEquals("YEARLY;BYMONTH=2;BYMONTHDAY=-1", DaysMath.yearly("1988-02-29"))
    }
}

class UsageMathTest {
    private val h = 3_600_000L

    @Test fun tallySplitsAcrossHours() {
        val ev = listOf(
            UsageMath.Ev("a", UsageMath.RESUMED, h / 2),
            UsageMath.Ev("a", UsageMath.PAUSED, h + h / 2),
            UsageMath.Ev("b", UsageMath.PAUSED, h / 4), // opened before the window
            UsageMath.Ev("c", UsageMath.RESUMED, 3 * h)  // still open at the end
        )
        val t = UsageMath.tally(ev, 0, 4 * h, h, 4)
        assertEquals(h, t.perApp["a"])
        assertEquals(h / 4, t.perApp["b"])
        assertEquals(h, t.perApp["c"])
        assertEquals(listOf(h / 4 + h / 2, h / 2, 0L, h), t.buckets.toList())
        assertEquals(2 * h + h / 4, t.total)
    }

    @Test fun resumeClosesPreviousApp() {
        val ev = listOf(UsageMath.Ev("a", UsageMath.RESUMED, 0), UsageMath.Ev("b", UsageMath.RESUMED, 10))
        val t = UsageMath.tally(ev, 0, 30, 30, 1)
        assertEquals(10L, t.perApp["a"])
        assertEquals(20L, t.perApp["b"])
    }

    @Test fun unmatchedPausesDoNotCountFromMidnight() {
        // One app with two activities: two resumes, two pauses, 3 minutes of use at 10:00.
        val m = 60_000L
        val ev = listOf(
            UsageMath.Ev("a", UsageMath.RESUMED, 10 * h),
            UsageMath.Ev("a", UsageMath.RESUMED, 10 * h + m),
            UsageMath.Ev("a", UsageMath.PAUSED, 10 * h + 2 * m),
            UsageMath.Ev("a", UsageMath.PAUSED, 10 * h + 3 * m),
            UsageMath.Ev("b", UsageMath.PAUSED, 11 * h)
        )
        val t = UsageMath.tally(ev, 0, 24 * h, h, 24)
        assertEquals(2 * m, t.total)
    }

    @Test fun format() {
        assertEquals("1h 13m", UsageMath.format(73 * 60_000L))
        assertEquals("21m", UsageMath.format(21 * 60_000L))
    }
}

class SporeFmTest {
    private fun t(key: String, d: Double = 10.0) = SporeFm.Track(key, key, "", "cc0", d, "")

    // Expected orders come from running sporefm's schedule.js with the same input.
    @Test fun shuffleMatchesWebPlayer() {
        val tracks = "dacbjeifhg".map { t(it.toString()) }
        assertEquals("igejbdfhac", SporeFm.shuffle(tracks, "ambient").joinToString("") { it.key })
        assertEquals("ajifbgehdc", SporeFm.shuffle(tracks, "jazz").joinToString("") { it.key })
        assertEquals("cfdgbjihea", SporeFm.shuffle(tracks, "Lo-Fi \u00e9").joinToString("") { it.key })
    }

    @Test fun onAirFollowsClock() {
        val p = listOf(t("a", 100.0), t("b", 50.0))
        assertEquals(1 to 20.0, SporeFm.onAir(p, 120_000))
        assertEquals(0 to 20.5, SporeFm.onAir(p, (150 * 3 + 20.5).times(1000).toLong()))
        assertEquals(null, SporeFm.onAir(emptyList(), 5))
    }
}

class AlarmMathTest {
    @Test fun labels() {
        assertEquals("Weekdays", AlarmMath.label(0x1f))
        assertEquals("Once", AlarmMath.label(0))
        assertEquals("Mo We", AlarmMath.label(0x05))
    }
}

class FreenetMathTest {
    private val k = "Ex88TLL48HQPA6CuYQuhc2zKFjcEdUeHbreNBrfVL2Sw"

    @Test fun storedKey() {
        assertEquals(k, FreenetMath.storedKey(" $k "))
        assertEquals(k, FreenetMath.storedKey("http://127.0.0.1:7509/v1/contract/web/$k/?app=calendar"))
        assertNull(FreenetMath.storedKey("https://example.com/"))
        assertNull(FreenetMath.storedKey("0OIl" + k.drop(4))) // not base58
    }

    @Test fun siteUrl() {
        assertEquals("http://127.0.0.1:7509/v1/contract/web/$k/", FreenetMath.siteUrl(k, FreenetMath.DEFAULT_NODE))
    }

    @Test fun bundledApps() {
        val json = java.io.File("src/main/assets/apps.json").readText()
        val keys = Regex(""""key":\s*"([^"]*)"""").findAll(json).map { it.groupValues[1] }.toList()
        assertTrue(k in keys)
        keys.forEach { assertEquals(it, FreenetMath.storedKey(it)) }
    }
}


class WebMathTest {
    @Test fun webUrl() {
        assertEquals("https://example.com", WebMath.url(" example.com "))
        assertEquals("http://192.168.1.5:8080/app", WebMath.url("http://192.168.1.5:8080/app"))
        assertEquals("https://m.example.org/a?b=1", WebMath.url("https://m.example.org/a?b=1"))
        assertNull(WebMath.url(""))
        assertNull(WebMath.url("not a site"))
        assertNull(WebMath.url("localhost"))
        assertNull(WebMath.url("javascript:alert(1)"))
        assertNull(WebMath.url("file:///sdcard/x.html"))
        assertEquals("example.com", WebMath.name("https://www.example.com/x"))
    }
}

class RadicaMathTest {
    private val key = "ab12".repeat(16)

    @Test fun ownerKey() {
        assertEquals(key, RadicaMath.ownerKey(key))
        assertEquals(key, RadicaMath.ownerKey("  ${key.uppercase()} "))
        assertEquals(key, RadicaMath.ownerKey("http://127.0.0.1:7509/v1/contract/web/Ex88/#/profile/$key"))
        assertNull(RadicaMath.ownerKey(key.drop(1)))
        assertNull(RadicaMath.ownerKey(key + "0")) // 65 hex digits is not a key
        assertNull(RadicaMath.ownerKey("Ex88TLL48HQPA6CuYQuhc2zKFjcEdUeHbreNBrfVL2Sw"))
    }

    @Test fun date() {
        assertEquals("2026-12-16 14:30", RadicaMath.date(1797431400000, java.util.TimeZone.getTimeZone("UTC")))
        assertEquals("ab12ab12…", RadicaMath.short(key))
    }

    @Test fun radicaAgoIsShort() {
        val now = 1797431400000
        fun ago(min: Long) = RadicaMath.ago(now - min * 60_000, now, "now", "d", java.util.TimeZone.getTimeZone("UTC"))
        assertEquals(listOf("now", "now", "59m", "1h", "23h", "1d", "6d", "2026-12-09"), listOf(-5L, 0L, 59L, 60L, 1439L, 1440L, 10079L, 10080L).map(::ago))
    }

    @Test fun radicaPictures() {
        assertEquals("feed_ab________x_0", RadicaMath.fileName("feed:ab:../../:x:0"))
        assertEquals(1, RadicaMath.sample(1000, 800, 1080))
        assertEquals(2, RadicaMath.sample(2200, 1000, 1080))
        assertEquals(8, RadicaMath.sample(100, 2_000_000, 1080)) // tall and thin: the pixels count too
    }
}

class GatewaysTest {
    private val index = """
        [[gateways]]
        public_key = "/keys/gw1.pub"
        location = 0.25

        [gateways.address]
        hostname = "gw1.freenet.org:31337"

        [[gateways]]
        public-key = "keys/gw2.pub"

        [gateways.address]
        hostname = "gw2.freenet.org:31338"
    """.trimIndent()

    @Test fun keyPaths() = assertEquals(listOf("/keys/gw1.pub", "keys/gw2.pub"), FreenetMath.gatewayKeyPaths(index))

    @Test fun local() {
        val out = FreenetMath.localGateways(index, { "/data/node/keys/" + it.substringAfterLast('/') },
            { mapOf("gw1.freenet.org" to "203.0.113.1", "gw2.freenet.org" to "2001:db8::1")[it] })
        assertTrue(out.contains("public_key = \"/data/node/keys/gw1.pub\""))
        assertTrue(out.contains("public-key = \"/data/node/keys/gw2.pub\""))
        assertTrue(out.contains("hostname = \"203.0.113.1:31337\""))
        assertTrue(out.contains("hostname = \"[2001:db8::1]:31338\""))
        assertTrue(out.contains("location = 0.25"))
        // unknown host: left for the node to try
        assertTrue(FreenetMath.localGateways(index, { it }, { null }).contains("hostname = \"gw1.freenet.org:31337\""))
    }

    @Test fun fallback() {
        val t = FreenetMath.gatewaysToml(listOf("203.0.113.1:31337" to "/k/gw1.pub"))
        assertEquals(listOf("/k/gw1.pub"), FreenetMath.gatewayKeyPaths(t))
        assertTrue(t.contains("[gateways.address]\nhostname = \"203.0.113.1:31337\""))
    }
}

class OrtoMathTest {
    private val rome = java.util.TimeZone.getTimeZone("Europe/Rome")

    @Test fun startAndBack() {
        val ms = OrtoMath.start("2026-12-16", "14:30", rome)!!
        assertEquals(1797427800000L, ms) // 13:30 UTC
        assertEquals("2026-12-16", OrtoMath.date(ms, rome))
        assertEquals("14:30", OrtoMath.time(ms, rome))
        assertEquals("Wed 16 Dec 14:30", OrtoMath.label(ms, false, rome))
        assertEquals("Wed 16 Dec", OrtoMath.label(ms, true, rome))
        assertEquals(OrtoMath.start("2026-12-16", "", rome), OrtoMath.today(ms, rome))
    }

    @Test fun malformed() {
        assertNull(OrtoMath.start("16/12/2026", "", rome))
        assertNull(OrtoMath.start("2026-13-01", "", rome))
        assertNull(OrtoMath.start("2026-12-16", "25:00", rome))
        assertNull(OrtoMath.start("2026-12-16", "noon", rome))
    }
}

class ChatMathTest {
    @Test fun repostsAndEchoesMergeOnce() {
        val a = ChatMsg(1_000, "Ann", "hi")
        val b = ChatMsg(2_000, "Ann", "there?")
        var h = ChatMath.merge(emptyList(), listOf(a))
        h = ChatMath.merge(h, listOf(a, b)) // the app reposts the whole conversation
        assertEquals(listOf(a, b), h)
        h = ChatMath.merge(h, listOf(ChatMsg(3_000, "me", "yes")))
        h = ChatMath.merge(h, listOf(a, b, ChatMsg(3_500, "me", "yes"))) // my reply, echoed back with the app's time
        assertEquals(3, h.size)
        h = ChatMath.merge(h, listOf(ChatMsg(900_000, "Ann", "hi"))) // the same words later are a new message
        assertEquals(4, h.size)
    }

    @Test fun capAndBlank() {
        val many = (1..250).map { ChatMsg(it * 1_000_000L, "Ann", "m$it") }
        val h = ChatMath.merge(emptyList(), many + ChatMsg(1, "Ann", " "))
        assertEquals(ChatMath.CAP, h.size)
        assertEquals("m250", h.last().text)
    }

    @Test fun chats() {
        assertEquals(true, ChatMath.isChat("com.whatsapp", null, false))
        assertEquals(true, ChatMath.isChat("x.y", "msg", false))
        assertEquals(false, ChatMath.isChat("com.google.android.gm", "email", false))
    }
}

class SporeFmUrlTest {
    @Test fun relativeSourcesResolveOnSporeFm() {
        assertEquals("https://sporefm.scobrudot.dev/freetunes/Abc/0.mp3", SporeFm.url("/freetunes/Abc/0.mp3"))
        assertEquals("https://example.org/a.mp3", SporeFm.url("https://example.org/a.mp3"))
    }
}

class FocusGateTest {
    private val grace = FocusGate.GRACE

    @Test fun codeLastsUntilTheAppIsLeft() {
        val gate = FocusGate()
        assertTrue(gate.front("chat", true, 0)) // from the recent apps, no code yet
        gate.unlock("chat")
        assertFalse(gate.front("home", false, 1)) // late event of the screen that was in front
        assertFalse(gate.front("chat", true, 2))
        assertFalse(gate.front("chat", true, 9 * grace)) // another screen of the same app, much later
        assertFalse(gate.front("home", false, 10 * grace))
        assertFalse(gate.front("video", false, 10 * grace + 9)) // does not restart the grace
        assertTrue(gate.front("chat", true, 11 * grace)) // left and reopened
    }

    @Test fun noLoopWithAnotherLocker() {
        val gate = FocusGate()
        gate.unlock("chat")
        assertFalse(gate.front("chat", true, 0))
        gate.front("home", false, 100) // the locker goes through Home, then asks its PIN
        gate.covered(200)
        assertFalse(gate.front("chat", true, 5 * grace))
        gate.front("home", false, 6 * grace)
        gate.covered(7 * grace) // too late: opening the locker does not bring the code back
        assertTrue(gate.front("chat", true, 7 * grace + 1))
    }

    @Test fun recognisesOtherAppLockers() {
        val overlay = "android.permission.SYSTEM_ALERT_WINDOW"
        val usage = "android.permission.PACKAGE_USAGE_STATS"
        val watch = "android.permission.BIND_ACCESSIBILITY_SERVICE"
        assertTrue(FocusGate.isLocker(listOf(overlay, usage), emptyList()))
        assertTrue(FocusGate.isLocker(listOf(overlay), listOf(watch)))
        assertFalse(FocusGate.isLocker(listOf(overlay), emptyList())) // chat bubbles
        assertFalse(FocusGate.isLocker(listOf(usage), listOf(watch)))
    }

    @Test fun codeOpensOnlyItsApp() {
        val gate = FocusGate()
        gate.unlock("chat")
        assertTrue(gate.front("video", true, 0))
    }
}

class FocusMathTest {
    private val h = 3_600_000L

    @Test fun levelsAndProgress() {
        assertEquals(0, FocusMath.level(30 * 60_000L))
        assertEquals(0.5, FocusMath.progress(30 * 60_000L), 1e-9)
        assertEquals(2, FocusMath.level(4 * h))
        assertEquals(1.0 / 3, FocusMath.progress(4 * h), 1e-9) // 3h..6h
        assertEquals(8, FocusMath.level(200 * h))
        assertEquals(1.0, FocusMath.progress(200 * h), 0.0)
    }

    @Test fun barAndDuration() {
        assertEquals("#####.....", FocusMath.bar(0.5))
        assertEquals("##########", FocusMath.bar(2.0))
        assertEquals("45m", FocusMath.duration(45 * 60_000L))
        assertEquals("5h", FocusMath.duration(5 * h))
        assertEquals("2d 3h", FocusMath.duration(51 * h))
    }
}

class CalendarMathTest {
    @Test fun monthGrid() {
        // December 2026 starts on a Tuesday
        val mon = CalendarMath.monthCells(2026, 11, java.util.Calendar.MONDAY)
        assertEquals(listOf(null, 1, 2, 3, 4, 5, 6), mon.take(7))
        assertEquals(35, mon.size)
        assertEquals(31, mon.filterNotNull().last())
        val sun = CalendarMath.monthCells(2026, 11, java.util.Calendar.SUNDAY)
        assertEquals(listOf(null, null, 1), sun.take(3))
        assertEquals(0, sun.size % 7)
        // February 2026 starts on a Sunday and fills exactly 4 weeks
        assertEquals(28, CalendarMath.monthCells(2026, 1, java.util.Calendar.SUNDAY).size)
    }

    @Test fun dayKeys() {
        val rome = java.util.TimeZone.getTimeZone("Europe/Rome")
        val utcMidnight = 1797552000000L // 2026-12-18T00:00Z
        assertEquals("2026-12-18", CalendarMath.dayKey(utcMidnight, true, rome))
        assertEquals("2026-12-18", CalendarMath.dayKey(utcMidnight, false, rome)) // 01:00 in Rome
        assertEquals("2026-12-17", CalendarMath.dayKey(utcMidnight, false, java.util.TimeZone.getTimeZone("America/New_York")))
        assertEquals("2026-01-05", CalendarMath.dayKey(2026, 0, 5))
    }

    @Test fun endTimes() {
        val rome = java.util.TimeZone.getTimeZone("Europe/Rome")
        fun at(d: String, h: String) = OrtoMath.start(d, h, rome)!!
        val start = at("2026-12-22", "22:00")
        assertEquals(at("2026-12-22", "23:30"), CalendarMath.end("2026-12-22", "23:30", start, 0, rome))
        assertEquals(at("2026-12-23", "01:00"), CalendarMath.end("2026-12-22", "01:00", start, 0, rome))
        assertEquals(at("2026-12-22", "23:00"), CalendarMath.end("2026-12-22", " ", start, 0, rome))
        assertNull(CalendarMath.end("2026-12-22", "25 past", start, 0, rome))
        // an event over the change to summer time keeps its two nights
        assertEquals(2, CalendarMath.nights(at("2026-03-28", "20:00"), at("2026-03-30", "10:00"), rome))
        assertEquals(at("2026-03-30", "10:00"), CalendarMath.end("2026-03-28", "10:00", at("2026-03-28", "20:00"), 2, rome))
    }

    @Test fun syncKeys() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val a = CalendarMath.sameKey("2026-12-18", false, 1797602400000L, " Dentist ", utc) // 14:00Z
        assertEquals("2026-12-18|14:00|dentist", a)
        assertEquals("2026-12-18||dentist", CalendarMath.sameKey("2026-12-18", true, 1797602400000L, "Dentist", utc))
        val phone = listOf("a", "b", "b", "c")
        assertEquals(listOf("b", "c"), CalendarMath.missing(phone, listOf("a"), { it }))
    }
}

class ContactSyncTest {
    private fun card(name: String, vararg phones: String, org: String = "") = ContactCard(name, phones.toList(), org = org)
    private fun onPhone(id: Long, c: ContactCard, fixed: Boolean = false, raws: Set<Long> = setOf(id)) = PhoneContact(id, id, raws, "g|me", c, fixed)
    private fun plan(phone: List<PhoneContact>, orto: List<OrtoContact>, links: List<ContactLink> = emptyList(), keep: Boolean = false, gone: Boolean = true) =
        ContactSync.plan(phone, orto, links, keep) { gone }
    private val ada = card("Ada", "+39 333 1234567")
    private val link = listOf(ContactLink(1, "g|me", "a", ada))

    @Test fun firstSyncJoinsTheSamePersonAndCopiesTheRest() {
        val r = plan(listOf(onPhone(1, card("Ada", "333 1234567")), onPhone(2, card("Marco", "111111111")), onPhone(3, card("Marco", "111111111"))),
            listOf(OrtoContact("a", card("ada", "+39 333 1234567", "06 5550100", org = "Lab")), OrtoContact("b", card("Marco", "222222222")), OrtoContact("t", card("Old"), trash = true)))
        assertEquals(card("Ada", "333 1234567", "06 5550100", org = "Lab"), r.edits.single().merged)
        assertEquals(listOf(2L), r.newInOrto.map { it.id }) // another Marco than Orto's; the phone's duplicate gets no copy
        assertEquals(listOf("b"), r.newOnPhone.map { it.soul })
        assertTrue(plan(listOf(onPhone(1, card("Ada", "3331234567"))), listOf(OrtoContact("a", ada)), link).isEmpty)
    }

    @Test fun editsOnBothSidesAreMerged() {
        val e = plan(listOf(onPhone(1, card("Ada L", "3331234567", "100000001"))), listOf(OrtoContact("a", card("Ada", "200000002", org = "Lab"))), link).edits.single()
        assertEquals(card("Ada L", "100000001", "200000002", org = "Lab"), e.merged)
        assertTrue(e.toPhone && e.toOrto)
        // nothing was applied: the next sync wants the same
        assertEquals(e.merged, plan(listOf(e.phone), listOf(e.orto), listOf(e.link)).edits.single().merged)
        val sim = plan(listOf(onPhone(1, ada, fixed = true)), listOf(OrtoContact("a", card("Ada", "+39 333 1234567", "200000002"))), link)
        assertTrue(sim.isEmpty)
    }

    @Test fun deletionsNeedProofAndLoseToEdits() {
        val orto = listOf(OrtoContact("a", ada))
        val trashed = listOf(OrtoContact("a", ada, trash = true))
        assertEquals(listOf("a"), plan(emptyList(), orto, link).trashOrto.map { it.soul })
        assertTrue(plan(emptyList(), orto, link, gone = false).isEmpty)
        assertEquals(listOf("a"), plan(emptyList(), listOf(OrtoContact("a", card("Ada B"))), link).newOnPhone.map { it.soul })
        assertEquals(listOf(1L), plan(listOf(onPhone(1, ada)), trashed, link).removePhone.map { it.id })
        assertTrue(plan(listOf(onPhone(1, ada)), trashed, link, keep = true).isEmpty)
        assertTrue(plan(listOf(onPhone(1, ada, fixed = true)), trashed, link).isEmpty)
        assertTrue(plan(listOf(onPhone(1, card("Ada B"))), trashed, link).edits.single().toOrto)
        assertTrue(plan(listOf(onPhone(1, ada)), emptyList(), link).isEmpty) // missing from Orto proves nothing
        assertTrue(plan(emptyList(), trashed, link).links.isEmpty())
    }

    @Test fun newIdsAndJoinedContactsKeepTheirCopies() {
        val again = plan(listOf(onPhone(9, ada)), listOf(OrtoContact("a", ada)), link)
        assertTrue(again.isEmpty)
        assertEquals(9L, again.links.single().raw)
        val two = link + ContactLink(2, "g|me", "b", card("Ada Work", "100000001"))
        val joined = plan(listOf(onPhone(1, ada, raws = setOf(1, 2))), listOf(OrtoContact("a", ada), OrtoContact("b", card("Ada Work", "100000001"))), two)
        assertTrue(joined.isEmpty)
        assertEquals(2, joined.links.size)
    }
}

class CalendarSyncTest {
    private fun ev(id: String, title: String, start: Long = 1000, cal: Long = 1, trash: Boolean = false, fixed: Boolean = false, day: String = "2026-12-22") =
        CalItem(id, day, start, start + 10, false, title, cal, trash = trash, fixed = fixed)
    private fun plan(phone: List<CalItem>, orto: List<CalItem>, links: List<CalLink>, keep: Boolean = false, gone: Boolean = true) =
        CalendarSync.plan(phone, orto, links, "2026-12-01", keep) { gone }
    private val links = plan(listOf(ev("1", "Dentist")), listOf(ev("a", "Dentist")), emptyList()).links

    @Test fun copiesWhatEachSideLacksOnce() {
        val r = plan(listOf(ev("7@1000", "Lesson"), ev("7@2000", "Lesson", 90_000_000, day = "2026-12-23"), ev("2", "Lesson"), ev("3", " ")), listOf(ev("b", "Home")), emptyList())
        assertEquals(listOf("7@1000", "7@2000"), r.newInOrto.map { it.id })
        assertEquals(listOf("b"), r.newOnPhone.map { it.id })
        assertEquals(1, links.size)
        assertTrue(plan(listOf(ev("1", "Dentist")), listOf(ev("a", "Dentist")), links).isEmpty)
    }

    @Test fun editsFollowWithoutDuplicates() {
        val p = plan(listOf(ev("1", "Dentist", 5000)), listOf(ev("a", "Dentist")), links)
        assertEquals(listOf("1" to "a"), p.editOrto.map { it.first.id to it.second.id })
        assertTrue(p.newInOrto.isEmpty() && p.newOnPhone.isEmpty() && p.editPhone.isEmpty())
        val o = plan(listOf(ev("1", "Dentist")), listOf(ev("a", "Doctor")), links)
        assertEquals(listOf("a" to "1"), o.editPhone.map { it.first.id to it.second.id })
        assertTrue(o.newInOrto.isEmpty() && o.newOnPhone.isEmpty() && o.editOrto.isEmpty())
        // both sides agree again: the link takes the new content
        val moved = plan(listOf(ev("1", "Dentist", 5000)), listOf(ev("a", "Dentist", 5000)), p.links).links
        assertTrue(plan(listOf(ev("1", "Dentist", 5000)), listOf(ev("a", "Dentist", 5000)), moved).isEmpty)
        assertEquals(1, plan(listOf(ev("1", "Dentist")), listOf(ev("a", "Dentist", 5000)), moved).editOrto.size)
    }

    @Test fun deletesOnlyOnProof() {
        val phone = listOf(ev("1", "Dentist")); val orto = listOf(ev("a", "Dentist"))
        assertEquals(listOf("a"), plan(emptyList(), orto, links).trashOrto.map { it.id })
        assertEquals(listOf("1"), plan(phone, listOf(ev("a", "Dentist", trash = true)), links).removePhone.map { it.id })
        assertTrue(plan(emptyList(), orto, links, gone = false).isEmpty) // calendar hidden or not read fully
        assertTrue(plan(phone, emptyList(), links).isEmpty) // Orto's list came back short
        assertTrue(plan(phone, listOf(ev("a", "Dentist", trash = true)), links, keep = true).isEmpty)
        assertTrue(plan(listOf(ev("1", "Dentist", fixed = true)), listOf(ev("a", "Dentist", trash = true)), links).isEmpty)
        assertTrue(plan(emptyList(), listOf(ev("a", "Dentist", trash = true)), links).links.isEmpty())
    }

    @Test fun anEditBeatsADeletion() {
        assertEquals(1, plan(listOf(ev("1", "Doctor")), listOf(ev("a", "Dentist", trash = true)), links).editOrto.size)
        val r = plan(emptyList(), listOf(ev("a", "Doctor")), links)
        assertEquals(listOf("a"), r.newOnPhone.map { it.id })
        assertTrue(r.trashOrto.isEmpty())
    }

    @Test fun aNewPhoneIdIsTheSameEvent() {
        val r = plan(listOf(ev("9", "Dentist", cal = 2)), listOf(ev("a", "Dentist")), links)
        assertTrue(r.isEmpty)
        assertEquals("9" to 2L, r.links.single().let { it.phone to it.cal })
    }

    @Test fun travelIsNotAnEdit() {
        val phone = CalItem("1", "2026-12-25", 100, 200, true, "Natale", 1)
        val rome = CalItem("a", "2026-12-25", 50, 50, true, "Natale")
        val l = plan(listOf(phone), listOf(rome), emptyList()).links
        assertTrue(plan(listOf(phone), listOf(rome.copy(day = "2026-12-24")), l).isEmpty)
    }
}

class HomeMathTest {
    private fun app(k: String) = HomeItem(listOf(k))
    private fun folder(name: String, vararg k: String) = HomeItem(k.toList(), name)
    private val start = listOf(app("a"), folder("F", "b", "c"), app("d"))

    @Test fun newFolderStandsWhereItsFirstAppStood() {
        assertEquals(listOf(folder("G", "a", "d"), folder("F", "b", "c")), HomeMath.setFolder(start, "G", listOf("a", "d")))
        // taken from another folder: right before it, and the rest of that folder stays
        assertEquals(listOf(app("a"), folder("G", "c"), folder("F", "b"), app("d")), HomeMath.setFolder(start, "G", listOf("c")))
        // apps not on Home yet
        assertEquals(start + folder("G", "z"), HomeMath.setFolder(start, "G", listOf("z")))
    }

    @Test fun appsGoInAndOutOfAFolder() {
        assertEquals(listOf(app("a"), folder("F", "b", "c", "d")), HomeMath.setFolder(start, "F", listOf("b", "c", "d")))
        assertEquals(listOf(app("a"), folder("F", "c"), app("b"), app("d")), HomeMath.setFolder(start, "F", listOf("c")))
        // undone: its apps stay on Home
        assertEquals(listOf("a", "b", "c", "d").map(::app), HomeMath.setFolder(start, "F", emptyList()))
        // the last app of a folder takes the folder with it
        assertEquals(listOf(app("a"), app("d")), HomeMath.remove(HomeMath.remove(start, "b"), "c"))
    }

    @Test fun orderNamesAndLookups() {
        assertEquals(listOf(start[1], start[0], start[2]), HomeMath.shift(start, start[1], -1))
        assertEquals(start, HomeMath.shift(start, start[2], 1)) // last: stays
        assertEquals(folder("F", "c", "b"), HomeMath.shiftInFolder(start, "c", -1)[1])
        assertEquals(folder("G", "b", "c"), HomeMath.rename(start, "F", "G")[1])
        val two = start + folder("G", "e")
        assertEquals(two, HomeMath.rename(two, "F", "G")) // taken
        assertEquals(listOf("a", "b", "c", "d"), HomeMath.apps(start))
        assertEquals("F", HomeMath.folderOf(start, "c"))
        assertEquals(null, HomeMath.folderOf(start, "a"))
        assertEquals(start, HomeMath.add(start, "b")) // there already
    }
}

class VisoMathTest {
    @Test fun seedsAndIndexes() {
        assertTrue(VisoMath.validSeed("ab".repeat(32)))
        assertEquals(false, VisoMath.validSeed("AB".repeat(32)))
        assertEquals(false, VisoMath.validSeed("ab".repeat(31)))
        assertEquals(0, VisoMath.nextIndex(emptyList()))
        assertEquals(3, VisoMath.nextIndex(listOf(0, 1, 2)))
        assertEquals(1, VisoMath.nextIndex(listOf(0, 2)))
    }
}

class OrtoSyncMathTest {
    @Test fun checklistMergeMatchesBySoulAndTitleAndNewestWins() {
        val local = listOf(
            OrtoSyncMath.LocalCheckItem("Milk", true, "task-1", 200L),
            OrtoSyncMath.LocalCheckItem("Eggs", false, null, 100L),
            OrtoSyncMath.LocalCheckItem("Local only", false, null, 150L)
        )
        val remote = listOf(
            OrtoSyncMath.RemoteTask("task-1", "Milk", "todo", false, 100L),       // older than local
            OrtoSyncMath.RemoteTask("task-2", "eggs", "done", false, 300L),       // matches "Eggs" by title, newer
            OrtoSyncMath.RemoteTask("task-3", "From Orto", "todo", false, 250L)   // new from Orto
        )
        val res = OrtoSyncMath.mergeChecklist(local, remote)
        assertEquals(4, res.local.size)
        assertEquals(true, res.local[0].done)
        assertEquals("task-2", res.local[1].soul)
        assertEquals(true, res.local[1].done)
        assertEquals("From Orto", res.local[3].text)
        assertEquals(2, res.push.size) // task-1 update + Local only new
        assertEquals("task-1", res.push[0].soul)
        assertEquals(null, res.push[1].soul)
        assertEquals(2, res.pulledCount) // Eggs updated + From Orto added
    }

    @Test fun checklistMergePropagatesTrashBothWays() {
        val local = listOf(
            OrtoSyncMath.LocalCheckItem("Gone in Orto", false, "task-1", 100L),
            OrtoSyncMath.LocalCheckItem("Keep me", false, "task-2", 100L)
        )
        val remote = listOf(
            OrtoSyncMath.RemoteTask("task-1", "Gone in Orto", "todo", true, 200L),
            OrtoSyncMath.RemoteTask("task-2", "Keep me", "todo", false, 100L),
            OrtoSyncMath.RemoteTask("task-3", "Deleted locally", "todo", false, 100L)
        )
        val res = OrtoSyncMath.mergeChecklist(local, remote, setOf("task-3"))
        assertEquals(listOf("Keep me"), res.local.map { it.text })
        assertEquals(1, res.push.size)
        assertEquals("task-3", res.push[0].soul)
        assertTrue(res.push[0].trash)
    }

    @Test fun checklistAndHabitsKeepLocalWithoutMirroringDeletes() {
        val checkLocal = listOf(
            OrtoSyncMath.LocalCheckItem("Kept locally", false, "task-1", 100L),
            OrtoSyncMath.LocalCheckItem("Keep me", false, "task-2", 100L)
        )
        val checkRemote = listOf(
            OrtoSyncMath.RemoteTask("task-1", "Kept locally", "todo", true, 200L),
            OrtoSyncMath.RemoteTask("task-2", "Keep me", "todo", false, 100L),
            OrtoSyncMath.RemoteTask("task-3", "Deleted locally", "todo", false, 100L)
        )
        val checkRes = OrtoSyncMath.mergeChecklist(checkLocal, checkRemote, setOf("task-3"), mirrorDeletes = false)
        assertEquals(listOf("Kept locally", "Keep me"), checkRes.local.map { it.text })
        assertEquals(1, checkRes.push.size)
        assertEquals("task-1", checkRes.push[0].soul)
        assertEquals(false, checkRes.push[0].trash)

        val habLocal = listOf(
            OrtoSyncMath.LocalHabit("Run", listOf("2026-12-16"), "hab-1", 100L)
        )
        val habRemote = listOf(
            OrtoSyncMath.RemoteHabit("hab-1", "Run", listOf("2026-12-17"), true, 300L),
            OrtoSyncMath.RemoteHabit("hab-2", "Deleted locally", listOf("2026-12-17"), false, 100L)
        )
        val habRes = OrtoSyncMath.mergeHabits(habLocal, habRemote, setOf("hab-2"), mirrorDeletes = false)
        assertEquals(listOf("Run"), habRes.local.map { it.name })
        assertEquals(listOf("2026-12-16", "2026-12-17"), habRes.local[0].days)
        assertEquals(1, habRes.push.size)
        assertEquals("hab-1", habRes.push[0].soul)
        assertEquals(false, habRes.push[0].trash)
    }

    @Test fun habitsMergeUnionsDays() {
        val local = listOf(
            OrtoSyncMath.LocalHabit("Run", listOf("2026-12-16", "2026-12-18"), "hab-1", 100L),
            OrtoSyncMath.LocalHabit("Read", listOf("2026-12-17"), null, 100L)
        )
        val remote = listOf(
            OrtoSyncMath.RemoteHabit("hab-1", "Run", listOf("2026-12-17", "2026-12-18"), false, 150L),
            OrtoSyncMath.RemoteHabit("hab-2", "Meditate", listOf("2026-12-18"), false, 120L)
        )
        val res = OrtoSyncMath.mergeHabits(local, remote)
        assertEquals(3, res.local.size)
        assertEquals(listOf("2026-12-16", "2026-12-17", "2026-12-18"), res.local[0].days)
        assertEquals("Meditate", res.local[2].name)
        assertEquals(2, res.push.size) // hab-1 gained 2026-12-16, Read is new
        assertEquals(2, res.pulledCount) // hab-1 gained 2026-12-17 locally + Meditate added
    }

    @Test fun notesSplitJoinAndKey() {
        val (title, body) = OrtoSyncMath.splitNote("Shopping\nMilk\nBread")
        assertEquals("Shopping", title)
        assertEquals("Milk\nBread", body)
        assertEquals("Shopping\nMilk\nBread", OrtoSyncMath.joinNote(title, body))
        assertEquals("shopping|Milk\nBread", OrtoSyncMath.noteKey(" Shopping ", "Milk\nBread "))

        val missing = OrtoSyncMath.missingNotes(
            listOf("Shopping\nMilk\nBread", "New note\nHello", "New note\nHello"),
            listOf("shopping" to "Milk\nBread")
        )
        assertEquals(listOf("New note" to "Hello"), missing)
    }
}

class CallLogMathTest {
    @Test fun prependsAndCapsAt100() {
        var list = emptyList<CallLogMath.CallEntry>()
        for (i in 1..105) {
            list = CallLogMath.add(list, CallLogMath.CallEntry("peer$i", "audio", "out", i.toLong()))
        }
        assertEquals(100, list.size)
        assertEquals("peer105", list.first().peer)
        assertEquals("peer6", list.last().peer)
        assertEquals("Outgoing video", CallLogMath.directionLabel("out", "video"))
        assertEquals("Missed voice", CallLogMath.directionLabel("missed", "audio"))
    }
}

class I18nMathTest {
    @Test fun resolveCodeHandlesSystemAndFallbacks() {
        val avail = setOf("en", "it")
        assertEquals("it", I18nMath.resolveCode("system", "it-IT", avail))
        assertEquals("it", I18nMath.resolveCode("system", "it", avail))
        assertEquals("en", I18nMath.resolveCode("system", "fr", avail))
        assertEquals("it", I18nMath.resolveCode("it", "en", avail))
        assertEquals("en", I18nMath.resolveCode("de", "it", avail))
    }

    @Test fun formatSubstitutesPlaceholdersWithoutDoubleReplacing() {
        assertEquals("Synced: {1} to Orto", I18nMath.format("Synced: {0} to Orto", "{1}"))
        assertEquals("Page 2 of 5", I18nMath.format("Page {0} of {1}", 2, 5))
    }

    @Test fun parseFlatJsonHandlesEscapes() {
        val parsed = I18nMath.parseFlatJson("""{"Hello\n\"World\"": "Ciao\n\"Mondo\"", "A\\B": "C\\D"}""")
        assertEquals("Ciao\n\"Mondo\"", parsed["Hello\n\"World\""])
        assertEquals("C\\D", parsed["A\\B"])
    }
}

class RadicaCacheMathTest {
    @Test fun stalenessAndPruning() {
        assertTrue(RadicaCacheMath.isStale(0L, 10_000L))
        assertTrue(!RadicaCacheMath.isStale(100_000L, 100_000L + 60_000L, 180_000L))
        assertTrue(RadicaCacheMath.isStale(100_000L, 100_000L + 180_000L, 180_000L))

        val times = mapOf("k1" to 10L, "k2" to 40L, "k3" to 20L, "k4" to 30L)
        assertEquals(listOf("k1", "k3"), RadicaCacheMath.pruneFeedKeys(times, maxEntries = 2))
        assertEquals(emptyList<String>(), RadicaCacheMath.pruneFeedKeys(times, maxEntries = 5))
    }
}

class PaintMathTest {
    @Test fun decodesOldDrawingsEvenWhenShortOrDamaged() {
        val pixels = PaintMath.decode("0123x")
        assertEquals(PaintMath.W * PaintMath.H, pixels.size)
        assertEquals(listOf(0, 1, 2, 3, 3, 0), pixels.take(6))
    }
}

class RetiredMathTest {
    private val phone = mapOf("liliput.phone" to "com.dialer", "liliput.clock" to "com.clock", "liliput.timer" to "com.clock")

    @Test fun swapsInPlaceDropsDuplicatesAndAppsWithoutReplacement() {
        val pages = listOf(listOf("w:strip", "liliput.phone", "liliput.notes", "liliput.torch", "liliput.paint", "liliput.melody"), listOf("liliput.clock", "liliput.timer", "com.dialer"))
        assertEquals(
            listOf(listOf("w:strip", "liliput.notes"), listOf("com.clock", "com.dialer")),
            RetiredMath.swap(pages) { phone[it] },
        )
    }

    @Test fun mergedAppsBecomeTheOneThatTookThem() {
        val into = mapOf("liliput.insights" to "liliput.wellbeing", "liliput.days" to "liliput.calendar")
        assertEquals(
            listOf(listOf("liliput.wellbeing", "liliput.calendar")),
            RetiredMath.swap(listOf(listOf("liliput.insights", "liliput.days", "liliput.calendar", "liliput.liliput run", "liliput.notifications"))) { into[it] },
        )
    }
}

class UpdateMathTest {
    @Test fun newerComparesNumbersNotText() {
        assertTrue(UpdateMath.newer("v6.6.2", "v6.10.0"))
        assertTrue(UpdateMath.newer("v6.6", "v6.6.1"))
        assertEquals(false, UpdateMath.newer("v6.6.2", "v6.6.2"))
        assertEquals(false, UpdateMath.newer("v6.7.0", "v6.6.9"))
        assertTrue(UpdateMath.newer("dev", "v6.6.2")) // a build without a version takes any release
        assertEquals(false, UpdateMath.newer("v6.6.2", "nightly"))
    }

    @Test fun assetOfEachEdition() {
        assertEquals("liliput-v6.6.2.apk", UpdateMath.assetName("v6.6.2", full = false))
        assertEquals("liliput-full-v6.6.2.apk", UpdateMath.assetName("v6.6.2", full = true))
    }
}

class SecretMathTest {
    @Test fun generatedPasswordsAreLongAndDiffer() {
        val a = SecretMath.generate()
        assertEquals(24, a.length)
        assertTrue(a != SecretMath.generate())
        assertTrue(a.none { it in "l01OI \\" })
    }

    @Test fun searchNeedsEveryWord() {
        val f = listOf("GitHub", "ada@example.com", "[\"dev\"]")
        assertTrue(SecretMath.matches("", f))
        assertTrue(SecretMath.matches(" git ADA ", f))
        assertEquals(false, SecretMath.matches("git bob", f))
    }
}

class DueTest {
    @Test fun runsWhenTimeHasComeOrTheClockWentBack() {
        assertTrue(UpdateMath.due(0, 1_000, UpdateMath.DAY)) // never done
        assertEquals(false, UpdateMath.due(UpdateMath.DAY, 1_000, UpdateMath.DAY))
        assertTrue(UpdateMath.due(UpdateMath.DAY, UpdateMath.DAY, UpdateMath.DAY))
        assertTrue(UpdateMath.due(30 * UpdateMath.DAY, 1_000, UpdateMath.DAY)) // set by a clock a month ahead
    }
}

class NoteMathTest {
    @Test fun sharedTextKeepsItsTitleOnce() {
        assertEquals("A page\nhttps://a.example", NoteMath.shared("A page", " https://a.example "))
        assertEquals("A page https://a.example", NoteMath.shared("A page", "A page https://a.example"))
        assertEquals("text", NoteMath.shared(null, "text"))
        assertEquals(null, NoteMath.shared("only a title", " "))
        assertEquals(null, NoteMath.shared(null, null))
    }
}

class SearchMathTest {
    private fun ev(day: String, title: String) = SearchMath.Event(day, OrtoMath.start(day, "09:00")!!, false, title)

    @Test fun showsTheLineThatMatches() {
        assertEquals("buy Milk", SearchMath.line("Shopping\n  buy Milk\nmilk again", "milk"))
        assertEquals(null, SearchMath.line("Shopping", "milk"))
    }

    @Test fun repeatingEventsShowOnceWithTheirNextDate() {
        val all = listOf(ev("2026-12-01", "Gym"), ev("2026-12-29", "gym "), ev("2026-12-24", "Gym"), ev("2026-12-10", "Gym intro"), ev("2026-12-23", "New gym"), ev("2026-12-25", "Lunch"))
        assertEquals(listOf("2026-12-23", "2026-12-24", "2026-12-10"), SearchMath.events(all, "gym", "2026-12-23").map { it.day })
    }
}
