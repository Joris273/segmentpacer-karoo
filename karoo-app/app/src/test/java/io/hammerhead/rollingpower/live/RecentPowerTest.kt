package io.hammerhead.rollingpower.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** Die Anzeige muss schon in der ersten Minute stimmen, denn am Start wird am häufigsten überzogen. */
class RecentPowerTest {

    private val cp = 250.0

    private fun RecentPower.fahre(sekunden: Int, watts: Double, jumps: Boolean = true) =
        repeat(sekunden) { add(watts, 1.0, cp, jumps) }

    /** Der genaue Schnitt hinter der Farbe: Gegen 0 W verglichen gilt nichts schon als ausgeglichen. */
    private val RecentPower.schnitt: Double get() = comparedTo(0.0)!!

    /** So bewertet der PacingEngine: 1 = zu viel, -1 = zu wenig. */
    private fun RecentPower.urteil(ziel: Double): Int? = comparedTo(ziel)?.let {
        when {
            it > ziel * (1 + tolerance) -> 1
            it < ziel * (1 - tolerance) -> -1
            else -> 0
        }
    }

    @Test
    fun `Nach dem Start zaehlt sofort, was getreten wird`() {
        val r = RecentPower()
        r.fahre(9, 251.0)
        assertNull("zu früh für ein Urteil", r.watts)
        assertNull(r.urteil(250.0))
        r.fahre(1, 251.0)
        assertEquals("kein Anlauf von null", 251.0, r.watts!!, 1e-9)
        assertEquals(0, r.urteil(250.0))
    }

    @Test
    fun `Zu schneller Start faellt sofort auf`() {
        val r = RecentPower()
        r.fahre(10, 400.0)
        assertEquals(1, r.urteil(250.0))
    }

    @Test
    fun `Nach dem Rollen gilt wieder nur der neue Tritt`() {
        val r = RecentPower()
        r.fahre(300, 250.0)
        r.fahre(60, 0.0)
        assertEquals(-1, r.urteil(250.0))
        r.fahre(6, 250.0)
        assertEquals("nach wenigen Sekunden wieder richtig", 0, r.urteil(250.0))
        r.fahre(10, 250.0)
        assertEquals(250.0, r.watts!!, 5.0)
    }

    @Test
    fun `Wer schon gegensteuert, bekommt kein Rot mehr`() {
        val r = RecentPower()
        r.fahre(300, 250.0)
        r.fahre(40, 280.0)
        assertEquals("zwölf Prozent zu viel", 1, r.urteil(250.0))
        r.fahre(2, 241.0)
        assertTrue("der ruhige Schnitt hängt noch nach: ${r.watts}", r.watts!! > 263)
        assertEquals("im Tritt ist es schon richtig", 0, r.urteil(250.0))
    }

    @Test
    fun `Im Rennen bringt ein kurzer Antritt den Schnitt nicht zum Springen`() {
        fun nachAntritt(jumps: Boolean) = RecentPower().run {
            fahre(200, 200.0, jumps)
            fahre(8, 450.0, jumps)
            watts ?: comparedTo(0.0)!!
        }
        assertTrue(nachAntritt(jumps = false) < 275)
        assertTrue(nachAntritt(jumps = true) > 440)
    }

    @Test
    fun `Neuer Abschnitt vergisst, was davor war`() {
        val r = RecentPower()
        r.fahre(200, 200.0, jumps = false)
        r.fahre(1, 241.0, jumps = false)
        r.restart()
        assertNull("noch keine Zahl für den Spielraum", r.watts)
        assertNotNull("aber schon eine Farbe", r.comparedTo(235.0))
        r.fahre(10, 241.0, jumps = false)
        assertEquals("nichts mehr von vor dem Berg", 241.0, r.watts!!, 1e-9)
    }

    @Test
    fun `Spielraum ist nach einem Wechsel groesser und schrumpft auf fuenf Prozent`() {
        val r = RecentPower()
        r.fahre(1, 250.0)
        assertTrue(r.tolerance > 0.14)
        r.fahre(14, 250.0)
        assertEquals(0.05 + 0.10 / Math.E, r.tolerance, 1e-9)
        r.fahre(100, 250.0)
        assertEquals(0.05, r.tolerance, 1e-3)
    }

    @Test
    fun `Unregelmaessiger Takt aendert das Ergebnis nicht`() {
        val a = RecentPower()
        val b = RecentPower()
        a.fahre(60, 250.0)
        a.fahre(30, 300.0)
        repeat(24) { b.add(250.0, 2.5, cp, true) }
        repeat(12) { b.add(300.0, 2.5, cp, true) }
        assertEquals(a.schnitt, b.schnitt, 0.01)
        b.add(9_999.0, 0.0, cp, true)
        assertEquals("ohne verstrichene Zeit zählt nichts", a.schnitt, b.schnitt, 0.01)
    }

    @Test
    fun `Angezeigter Schnitt springt bei unruhigem Tritt nur alle paar Sekunden um`() {
        val r = RecentPower()
        val tritt = unruhigerTritt(1_800)
        var gezeigt = Double.NaN
        var wechsel = 0
        for (s in tritt.indices) {
            val drei = (max(s - 2, 0)..s).map { 250 * tritt[it] }.average()
            r.add(drei, 1.0, cp, jumps = false)
            val watts = r.watts ?: continue
            if (watts != gezeigt) wechsel++
            gezeigt = watts
            // Ruhig, aber nie weit weg von dem Schnitt, nach dem sich die Farbe richtet.
            assertTrue("$watts statt ${r.schnitt} W", abs(watts - r.schnitt) <= 6.0)
        }
        assertTrue("$wechsel Wechsel in 30 min", wechsel in 30..240)
    }

    @Test
    fun `Neue Fahrt beginnt leer`() {
        val r = RecentPower()
        r.fahre(100, 400.0)
        r.clear()
        assertNull(r.watts)
        assertNull(r.comparedTo(250.0))
        r.fahre(12, 200.0)
        assertEquals(200.0, r.watts!!, 1e-9)
    }
}
