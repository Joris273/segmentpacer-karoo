package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Hintergrund: Der 3-Minuten-Schnitt enthält nach einem Segmentwechsel noch minutenlang die
 * Watt des vorigen Segments — die Farbe zieht träge nach. Dieser Schnitt beginnt an jeder
 * Segmentgrenze neu.
 */
class SegmentRollingAverageTest {

    private val average = SegmentRollingAverage()
    private val window = 180

    /** Speist [count] Werte im Sekundentakt ab [startMillis] ein. */
    private fun feed(value: Double, count: Int, startMillis: Long, segmentId: String?): Long {
        var now = startMillis
        repeat(count) {
            average.add(value, now, window, segmentId)
            now += 1000L
        }
        return now
    }

    @Test
    fun `ohne Werte gibt es keinen Schnitt`() {
        assertNull(average.average)
    }

    @Test
    fun `innerhalb eines Segments wird ganz normal gemittelt`() {
        average.add(200.0, 1_000L, window, "s1")
        average.add(300.0, 2_000L, window, "s1")
        assertEquals(250.0, average.average!!, 1e-9)
    }

    @Test
    fun `der Segmentwechsel wirft die alten Watt weg`() {
        // Genau der gemeldete Fall: 3 Minuten bei 150 W, dann verlangt das neue Segment
        // 200 W. Ein durchlaufender Schnitt stünde jetzt noch lange bei etwa 150 W.
        val next = feed(150.0, count = 180, startMillis = 1_000L, segmentId = "s1")
        assertEquals(150.0, average.average!!, 1e-9)

        average.add(200.0, next, window, "s2")
        assertEquals(200.0, average.average!!, 1e-9)
    }

    @Test
    fun `im langen Segment waechst der Schnitt bis zur Fensterlaenge`() {
        // Erst 100 s bei 100 W, dann 100 s bei 300 W: Das 180-s-Fenster deckelt, es zaehlen
        // also 80 s mit 100 W und 100 s mit 300 W.
        val next = feed(100.0, count = 100, startMillis = 1_000L, segmentId = "s1")
        feed(300.0, count = 100, startMillis = next, segmentId = "s1")
        val expected = (80 * 100.0 + 100 * 300.0) / 180
        assertEquals(expected, average.average!!, 1.0)
    }

    @Test
    fun `fehlendes Signal speist keine 0 W ein`() {
        average.add(200.0, 1_000L, window, "s1")
        average.add(null, 2_000L, window, "s1")
        assertEquals(200.0, average.average!!, 1e-9)
    }

    @Test
    fun `nach Fensterlaenge ohne Signal gibt es keinen Schnitt mehr`() {
        average.add(200.0, 1_000L, window, "s1")
        average.add(null, 1_000L + window * 1000L + 1_000L, window, "s1")
        assertNull(average.average)
    }

    @Test
    fun `eine Luecke im Plan zaehlt als eigener Abschnitt`() {
        feed(150.0, count = 60, startMillis = 1_000L, segmentId = "s1")
        // Kein Segment (Lücke oder ausgesetztes Pacing) …
        average.add(400.0, 100_000L, window, null)
        assertEquals(400.0, average.average!!, 1e-9)
        // … und zurück im Plan beginnt es erneut.
        average.add(210.0, 101_000L, window, "s2")
        assertEquals(210.0, average.average!!, 1e-9)
    }

    @Test
    fun `dasselbe Segment nach einem Umweg laeuft weiter`() {
        // Der SegmentResolver liefert dieselbe Id wieder — es ist dasselbe Segment, also
        // gibt es keinen Grund, den Schnitt zu verwerfen.
        average.add(200.0, 1_000L, window, "s1")
        average.add(300.0, 2_000L, window, "s1")
        average.add(400.0, 3_000L, window, "s1")
        assertEquals(300.0, average.average!!, 1e-9)
    }

    @Test
    fun `reset leert alles`() {
        feed(200.0, count = 10, startMillis = 1_000L, segmentId = "s1")
        average.reset()
        assertNull(average.average)

        // Nach dem Reset zaehlt das naechste Segment wieder von vorn.
        average.add(250.0, 20_000L, window, "s1")
        assertEquals(250.0, average.average!!, 1e-9)
    }
}
