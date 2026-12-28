package io.hammerhead.rollingpower.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong
import kotlin.math.sin

class CourseTest {

    /** Gegenstück zum Decoder: so verpackt der Karoo sein Höhenprofil. */
    private fun verpackt(distanzen: DoubleArray, hoehen: DoubleArray): String = buildString {
        var d = 0L
        var h = 0L
        fun zahl(value: Long) {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            while (v >= 0x20) {
                append(((0x20L or (v and 0x1f)) + 63).toInt().toChar())
                v = v shr 5
            }
            append((v + 63).toInt().toChar())
        }
        for (i in distanzen.indices) {
            val nd = (distanzen[i] * 10).roundToLong()
            val nh = (hoehen[i] * 10).roundToLong()
            zahl(nd - d)
            zahl(nh - h)
            d = nd
            h = nh
        }
    }

    private val d = DoubleArray(400) { it * 30.0 }
    private val h = DoubleArray(400) { 200 + 40 * sin(it / 30.0) }

    @Test
    fun `Profil des Karoo kommt auf 10 cm genau an`() {
        val (distanzen, hoehen) = ElevationPolyline.decode(verpackt(d, h))!!
        assertArrayEquals(d, distanzen, 0.051)
        assertArrayEquals(h, hoehen, 0.051)
        // Beispiel aus Googles Beschreibung des Formats; dort mit fünf Nachkommastellen, hier mit einer.
        val (a, b) = ElevationPolyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")!!
        assertArrayEquals(doubleArrayOf(385_000.0, 407_000.0, 432_520.0), a, 1e-6)
        assertArrayEquals(doubleArrayOf(-1_202_000.0, -1_209_500.0, -1_264_530.0), b, 1e-6)
    }

    @Test
    fun `Unter Null geht es auch`() {
        val (_, hoehen) = ElevationPolyline.decode(verpackt(doubleArrayOf(0.0, 100.0), doubleArrayOf(-3.5, 2.0)))!!
        assertArrayEquals(doubleArrayOf(-3.5, 2.0), hoehen, 1e-9)
    }

    @Test
    fun `Unlesbares Profil ergibt keine Strecke`() {
        assertNull("abgeschnitten", ElevationPolyline.decode(verpackt(d, h).dropLast(1) + "~"))
        assertNull("falsche Zeichen", ElevationPolyline.decode("äöü"))
        assertNull("Distanz läuft rückwärts", ElevationPolyline.decode(verpackt(doubleArrayOf(0.0, 500.0, 200.0), DoubleArray(3))))
        assertNull(Course.fromPolyline("", 5_000.0))
        assertNull("zu kurz", Course.fromPolyline(verpackt(doubleArrayOf(0.0, 300.0), doubleArrayOf(1.0, 2.0)), 300.0))
    }

    @Test
    fun `Profil wird auf die Routenlaenge gestreckt, aber nicht verbogen`() {
        val text = verpackt(d, h)
        assertEquals(12_100.0, Course.fromPolyline(text, 12_100.0)!!.length, 0.01)
        assertEquals(d.last(), Course.fromPolyline(text, null)!!.length, 0.05)
        assertNull("gehört zu einer anderen Route", Course.fromPolyline(text, 20_000.0))
    }

    @Test
    fun `Anstiege werden gefunden und richtig vermessen`() {
        val c = Teststrecken.runde()
        assertEquals(2, c.climbs.size)
        val (lang, kurz) = c.climbs
        assertEquals(18_000.0, lang.start, 400.0)
        assertEquals(27_000.0, lang.end, 400.0)
        assertEquals(520.0, lang.gain, 15.0)
        assertEquals(230.0, kurz.gain, 15.0)
        assertFalse(c.isHillClimb)
        assertTrue(Teststrecken.berg().isHillClimb)
        assertTrue(Teststrecken.flach().climbs.isEmpty())
        assertFalse("flache Anfahrt vor dem Berg ist kein Bergzeitfahren", Teststrecken.bergankunft().isHillClimb)
        assertEquals("Ziel oben", 48_000.0, Teststrecken.bergankunft().climbs.single().end, 200.0)
    }

    @Test
    fun `Hoehe zwischen den Raendern eines Abschnitts`() {
        val c = Teststrecken.berg()
        assertEquals(c.edges[0], c.heightAt(0.0), 1e-9)
        assertEquals(c.edges[40], c.heightAt(40 * c.cellLength), 1e-6)
        assertEquals("in der Mitte", c.middles[40], c.heightAt(40.5 * c.cellLength), 1e-6)
        assertEquals(0.25 * c.edges[7] + 0.75 * c.edges[8], c.heightAt(7.75 * c.cellLength), 1e-6)
        assertEquals("über das Ende hinaus", c.edges.last(), c.heightAt(c.length + 50), 1e-9)
        assertEquals("vor dem Anfang", c.edges[0], c.heightAt(-5.0), 1e-9)
    }

    @Test
    fun `Einzelner Messfehler ist kein Anstieg`() {
        val flach = DoubleArray(400) { 200.0 }.also { it[200] = 240.0 }
        val c = Course(d, flach)
        assertTrue(c.climbs.isEmpty())
        assertTrue("steilste Stelle ${c.grades.max()}", c.grades.max() < 0.12)
    }

    @Test
    fun `Strecke mit doppelten Punkten`() {
        val dd = doubleArrayOf(0.0, 500.0, 500.0, 1_000.0)
        assertNotNull(Course(dd, doubleArrayOf(10.0, 20.0, 20.0, 30.0)))
        assertEquals(0, Course(dd, DoubleArray(4) { 5.0 }).cell(-10.0))
        assertEquals(19, Course(dd, DoubleArray(4) { 5.0 }).cell(5_000.0))
    }
}
