package io.hammerhead.rollingpower.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verpflegung an ausgedachten Fahrten: Kommt genug, nicht zu viel und im richtigen Moment? */
class FuelPlannerTest {

    private val cp = 270.0
    private val kg = 70.0

    private fun vorrat(
        flaschen: Int = 2,
        ml: Double = 750.0,
        gramm: Double = 60.0,
        gels: Int = 2,
        gelGramm: Double = 30.0,
        koffein: Int = 1,
        hoechstens: Double = 90.0
    ) = FuelSupply(flaschen, ml, gramm, gels, gelGramm, koffein, hoechstens)

    private class Ergebnis(val planer: FuelPlanner, val meldungen: List<Pair<Int, FuelEvent>>)

    /** @param q Leistung als Anteil der CP. */
    private fun fahre(
        stunden: Double,
        vorrat: FuelSupply,
        bekannt: Boolean = true,
        q: (Int) -> Double = { 0.75 },
        guenstig: (Int) -> Boolean = { true },
        gefahr: (Int) -> Boolean = { false }
    ): Ergebnis {
        val planer = FuelPlanner(vorrat, cp, kg)
        val n = (stunden * 3600).toInt()
        val meldungen = mutableListOf<Pair<Int, FuelEvent>>()
        for (t in 0 until n) {
            planer.tick(1.0, q(t) * cp, if (bekannt) (n - t - 1).toDouble() else null, guenstig(t), gefahr(t))
                ?.let { meldungen += t to it }
        }
        return Ergebnis(planer, meldungen)
    }

    @Test
    fun `Bis 45 Minuten kommt nichts`() {
        assertTrue(fahre(0.75, vorrat()).meldungen.isEmpty())
        assertTrue(fahre(0.5, vorrat()).meldungen.isEmpty())
    }

    @Test
    fun `Lange Fahrt trifft die empfohlene Menge`() {
        for (stunden in listOf(2.0, 3.0, 4.0, 5.0)) {
            val gels = ((FuelCheck.carbs(stunden, 90.0) - 120) / 30).toInt().coerceAtLeast(0)
            val e = fahre(stunden, vorrat(gels = gels, koffein = 0))
            assertEquals("$stunden h", FuelCheck.carbs(stunden, 90.0), e.planer.eaten, 40.0)
            assertEquals("Flaschen leer nach $stunden h", 0, e.planer.portions)
        }
    }

    @Test
    fun `Nie mehr, als vertragen wird`() {
        fun hoechsteStunde(koffein: Int): Double {
            val e = fahre(4.0, vorrat(flaschen = 8, gramm = 90.0, gels = 20, koffein = koffein, hoechstens = 60.0), q = { 0.8 })
            val gramm = DoubleArray(4 * 3600)
            for ((t, m) in e.meldungen) gramm[t] += (if (m.gel) 30.0 else 0.0) + (if (m.drink) 90.0 / 4 else 0.0)
            // Der Verbrauch verschiebt Portionen nur, im Mittel bleibt es bei der Grenze.
            assertTrue("im Mittel ${e.planer.eaten / 4} g/h", e.planer.eaten / 4 <= 60 * 1.08)
            return gramm.indices.maxOf { t -> (maxOf(0, t - 3599)..t).sumOf { gramm[it] } }
        }
        assertTrue("${hoechsteStunde(0)} g", hoechsteStunde(0) <= 60 * 1.15 + 15)
        // Das eine späte Koffein-Gel darf ausnahmsweise obendrauf kommen.
        assertTrue("${hoechsteStunde(4)} g", hoechsteStunde(4) <= 60 * 1.15 + 30)
    }

    @Test
    fun `Wer haerter faehrt, isst frueher`() {
        fun erstesGel(q: Double) = fahre(3.0, vorrat(gels = 4), q = { q }).meldungen.first { it.second.gel }.first
        assertTrue(erstesGel(0.9) < erstesGel(0.6))
    }

    @Test
    fun `Meldung wartet auf einen guenstigen Moment, aber nicht ewig`() {
        val frei = fahre(3.0, vorrat(gels = 0, koffein = 0)).meldungen.first().first
        val gewartet = fahre(3.0, vorrat(gels = 0, koffein = 0), guenstig = { it > frei + 60 }).meldungen.first().first
        assertEquals(frei + 61, gewartet)
        val nie = fahre(3.0, vorrat(gels = 0, koffein = 0), guenstig = { false }).meldungen.first().first
        assertEquals((frei + 180).toDouble(), nie.toDouble(), 1.0)
    }

    @Test
    fun `In der Abfahrt schweigt sie`() {
        val abfahrt = 3_000..5_400
        val e = fahre(3.0, vorrat(gels = 4), gefahr = { it in abfahrt })
        assertTrue(e.meldungen.none { it.first in abfahrt })
        assertTrue(e.meldungen.any { it.first > 5_400 })
        // Danach nicht alles auf einmal.
        val danach = e.meldungen.map { it.first }.filter { it > 5_400 }
        assertTrue(danach.zipWithNext { a, b -> b - a }.all { it >= 60 })
    }

    @Test
    fun `Vor dem Anstieg wird vorgezogen`() {
        val s = vorrat(gels = 0, koffein = 0)
        val ohne = fahre(3.0, s).meldungen.first().first
        val planer = FuelPlanner(s, cp, kg)
        var mit = -1
        val fuss = ohne + 40
        for (t in 0 until ohne) {
            val e = planer.tick(1.0, .75 * cp, (3 * 3600 - t).toDouble(), true, climbIn = (fuss - t).toDouble(), climbSeconds = 1_200.0)
            if (e != null) {
                mit = t
                break
            }
        }
        assertTrue("sonst nach $ohne s, mit Anstieg nach $mit s", mit in fuss - 90..fuss - 20)
    }

    @Test
    fun `Koffein spaet und mehrere nie auf einmal`() {
        for (anzahl in 1..3) for (stunden in listOf(1.0, 1.5, 2.0, 3.0)) {
            val n = stunden * 3600
            val koffein = fahre(stunden, vorrat(gels = 1, koffein = anzahl)).meldungen.filter { it.second.caffeine }.map { it.first }
            assertTrue("$anzahl Gels, $stunden h: keins", koffein.isNotEmpty())
            assertTrue("$anzahl Gels, $stunden h: ${koffein.map { n - it }}", koffein.zipWithNext { a, b -> b - a }.all { it >= 600 })
            assertTrue("spätestens 45 min vor dem Ziel", n - koffein.first() >= FuelPlanner.CAFFEINE_LATEST - 330 || stunden <= 1.25)
        }
        val lang = fahre(3.0, vorrat(gels = 2, koffein = 1)).meldungen.single { it.second.caffeine }.first
        assertTrue("nicht früher als 75 min vor dem Ziel", 3 * 3600 - lang <= FuelPlanner.CAFFEINE_FROM)
    }

    @Test
    fun `Kurz vor dem Ziel kommt nichts mehr`() {
        val e = fahre(3.0, vorrat(flaschen = 5, gels = 10, koffein = 2))
        val n = 3 * 3600
        assertTrue(e.meldungen.filter { it.second.drink }.all { n - it.first >= FuelPlanner.LAST_DRINK })
        assertTrue(e.meldungen.filter { it.second.gel }.all { n - it.first >= FuelPlanner.LAST_GEL })
    }

    @Test
    fun `Wasser ohne Kohlenhydrate`() {
        val e = fahre(3.0, vorrat(gramm = 0.0, gels = 6))
        assertEquals(0, e.planer.portions)
        assertEquals(1_500.0, e.planer.drunkMl, 1e-9)
        assertTrue("${e.planer.eaten} g", e.planer.eaten >= 180)
    }

    @Test
    fun `Nur Gels, nichts zu trinken`() {
        val e = fahre(3.0, vorrat(flaschen = 0, gels = 6))
        assertTrue(e.meldungen.isNotEmpty())
        assertTrue(e.meldungen.none { it.second.drink })
    }

    @Test
    fun `Ohne bekanntes Ziel kommt trotzdem etwas`() {
        val e = fahre(3.0, vorrat(), bekannt = false)
        assertEquals(0, e.planer.portions)
        assertTrue(e.meldungen.count { it.second.gel } >= 1)
    }

    @Test
    fun `Stand ueberlebt einen Neustart`() {
        val a = FuelPlanner(vorrat(), cp, kg)
        val b = FuelPlanner(vorrat(), cp, kg)
        for (t in 0 until 4_000) a.tick(1.0, 200.0, 10_800.0 - t, true)
        b.restore(a.state())
        for (t in 4_000 until 10_800) {
            assertEquals("Sekunde $t", a.tick(1.0, 200.0, 10_800.0 - t, true), b.tick(1.0, 200.0, 10_800.0 - t, true))
        }
        assertEquals(a.state(), b.state())
    }

    @Test
    fun `Portionen gehen in der Flasche auf`() {
        assertEquals(4, vorrat(ml = 750.0).portionsPerBottle)
        assertEquals(3, vorrat(ml = 500.0).portionsPerBottle)
        assertEquals(3, vorrat(ml = 600.0).portionsPerBottle)
        assertEquals(5, vorrat(ml = 950.0).portionsPerBottle)
        assertEquals(187.5, vorrat(ml = 750.0).portionMl, 1e-9)
        assertEquals(15.0, vorrat(ml = 750.0).portionCarbs, 1e-9)
        assertEquals(4, vorrat(ml = 750.0).sips)
    }

    @Test
    fun `Vorratspruefung`() {
        assertEquals(0.0, FuelCheck.carbs(0.7, 90.0), 1e-9)
        assertEquals(75 * (2.5 - 1.0 / 6), FuelCheck.carbs(2.5, 90.0), 1e-9)
        assertEquals("nicht mehr als verträglich", 60 * (4 - 1.0 / 6), FuelCheck.carbs(4.0, 60.0), 1e-9)
        for (stunden in listOf(1.0, 2.0, 3.5, 6.0)) {
            assertEquals(stunden, FuelCheck.hours(FuelCheck.carbs(stunden, 90.0), 90.0), 1e-3)
        }
        assertEquals("ohne Vorrat gilt die Grenze ohne Bedarf", 0.75, FuelCheck.hours(0.0, 90.0), 1e-3)
        assertTrue(FuelCheck.fluid(0.5).endInclusive == 0.0)
        assertFalse(1_100.0 in FuelCheck.fluid(3.0))
        assertTrue(1_500.0 in FuelCheck.fluid(3.0))
    }
}
