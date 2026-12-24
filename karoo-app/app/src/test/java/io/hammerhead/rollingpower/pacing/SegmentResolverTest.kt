package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SegmentResolverTest {

    private val plan = listOf(
        PacingSegment(id = "a", startKm = 0.0, endKm = 10.0, targetWatts = 200),
        PacingSegment(id = "b", startKm = 10.0, endKm = 25.0, targetWatts = 220),
        PacingSegment(id = "c", startKm = 25.0, endKm = 40.0, targetWatts = 240)
    )

    @Test
    fun `waehlt das geometrisch passende Segment`() {
        val resolver = SegmentResolver()
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
        assertEquals("b", resolver.resolve(15.0, plan)?.id)
        assertEquals("c", resolver.resolve(39.9, plan)?.id)
    }

    @Test
    fun `ausserhalb aller Segmente gibt es kein Ziel`() {
        val resolver = SegmentResolver()
        // v1 fiel hier still auf das erste Segment zurueck und gab eine falsche Vorgabe.
        assertNull(resolver.resolve(80.0, plan))
    }

    @Test
    fun `vor dem ersten Segment gibt es kein Ziel`() {
        val resolver = SegmentResolver()
        val laterPlan = listOf(
            PacingSegment(id = "x", startKm = 5.0, endKm = 15.0, targetWatts = 210)
        )
        // v1 zeigte auf der gesamten Strecke 0-5,1 km bereits das Ziel von Segment x.
        assertNull(resolver.resolve(2.0, laterPlan))
        assertEquals("x", resolver.resolve(5.0, laterPlan)?.id)
    }

    @Test
    fun `leerer Plan liefert kein Ziel`() {
        assertEquals(null, SegmentResolver().resolve(5.0, emptyList()))
    }

    @Test
    fun `Jitter an der Segmentgrenze wechselt das Segment nicht`() {
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        assertEquals("a", resolver.resolve(9.99, plan)?.id)

        // Odometer-Jitter um die 10-km-Grenze: ohne Hysterese wuerde die Zielwatt hier
        // sekuendlich zwischen 200 und 220 springen.
        assertEquals("a", resolver.resolve(10.01, plan)?.id)
        assertEquals("a", resolver.resolve(9.98, plan)?.id)
        assertEquals("a", resolver.resolve(10.02, plan)?.id)
    }

    @Test
    fun `nach klarem Ueberschreiten wird gewechselt`() {
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        resolver.resolve(9.99, plan)
        assertEquals("b", resolver.resolve(10.05, plan)?.id)
    }

    @Test
    fun `Luecke im Plan liefert kein Ziel`() {
        val resolver = SegmentResolver()
        val gapped = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(id = "b", startKm = 20.0, endKm = 30.0, targetWatts = 220)
        )
        resolver.resolve(5.0, gapped)
        assertNull(resolver.resolve(15.0, gapped))
    }

    @Test
    fun `Ueberlappung wird deterministisch zugunsten des frueheren Starts aufgeloest`() {
        val resolver = SegmentResolver()
        val overlapping = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 20.0, targetWatts = 200),
            PacingSegment(id = "b", startKm = 10.0, endKm = 30.0, targetWatts = 220)
        )
        assertEquals("a", resolver.resolve(15.0, overlapping)?.id)
    }

    // ------------------------------------------------------------------
    // Manueller Segmentwechsel (Pin)
    // ------------------------------------------------------------------

    @Test
    fun `Skip wechselt auf das naechste Segment`() {
        val resolver = SegmentResolver()
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
        resolver.shift(1, 5.0, plan)
        assertEquals("b", resolver.resolve(5.0, plan)?.id)
        resolver.shift(1, 5.0, plan)
        assertEquals("c", resolver.resolve(5.0, plan)?.id)
    }

    @Test
    fun `Vorwaerts-Skip erzeugt keinen dauerhaften Versatz`() {
        // Der Fehler der Offset-Loesung: vorzeitig auf b gewechselt, bei Erreichen von
        // km 10 zeigte sie c — und blieb fuer den Rest des Plans um ein Segment versetzt.
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        assertEquals("b", resolver.resolve(8.0, plan)?.id)

        assertEquals("b", resolver.resolve(12.0, plan)?.id)
        assertEquals("c", resolver.resolve(30.0, plan)?.id)
        assertEquals(0, resolver.currentSkipOffset)
    }

    @Test
    fun `Doppel-Skip endet erst beim gewaehlten Segment`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        resolver.shift(1, 5.0, plan)
        // Durch b hindurch bleibt das bewusst gewaehlte c aktiv.
        assertEquals("c", resolver.resolve(15.0, plan)?.id)
        assertEquals("c", resolver.resolve(30.0, plan)?.id)
        assertEquals(0, resolver.currentSkipOffset)
    }

    @Test
    fun `Rueckwaerts-Skip endet beim naechsten Segmentwechsel`() {
        // Der Fehler im Vorschlag des externen Reviews: Ein Pin, der erst beim Erreichen
        // des gewaehlten Segments endet, bliebe rueckwaerts fuer immer bestehen — das
        // fruehere Segment erreicht man nie wieder.
        val resolver = SegmentResolver()
        assertEquals("b", resolver.resolve(15.0, plan)?.id)
        resolver.shift(-1, 15.0, plan)
        assertEquals("a", resolver.resolve(15.0, plan)?.id)
        assertEquals("a", resolver.resolve(20.0, plan)?.id)

        assertEquals("c", resolver.resolve(30.0, plan)?.id)
        assertEquals(0, resolver.currentSkipOffset)
    }

    @Test
    fun `Skip im letzten Segment bleibt dort statt leer zu werden`() {
        // Frueher ergab "vor" im letzten Segment kein Ziel mehr — das Feld zeigte mitten
        // im Rennen "---".
        val resolver = SegmentResolver()
        assertEquals("c", resolver.resolve(30.0, plan)?.id)
        resolver.shift(1, 30.0, plan)
        assertEquals("c", resolver.resolve(30.0, plan)?.id)
        resolver.shift(5, 30.0, plan)
        assertEquals("c", resolver.resolve(30.0, plan)?.id)
    }

    @Test
    fun `Skip vor dem ersten Segment bleibt dort`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(-3, 5.0, plan)
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
    }

    @Test
    fun `zurueck auf das geometrische Segment hebt den Wechsel auf`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        resolver.shift(-1, 5.0, plan)
        assertEquals(0, resolver.currentSkipOffset)
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
    }

    @Test
    fun `clearPin hebt den Wechsel auf`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(2, 5.0, plan)
        resolver.clearPin()
        assertEquals(0, resolver.currentSkipOffset)
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
    }

    @Test
    fun `Anzeige-Offset nennt den Abstand zum geometrischen Segment`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(2, 5.0, plan)
        resolver.resolve(5.0, plan)
        assertEquals(2, resolver.currentSkipOffset)
        resolver.resolve(15.0, plan)
        assertEquals(1, resolver.currentSkipOffset)
    }

    @Test
    fun `reanchor loest die Hysterese und behaelt den Wechsel`() {
        // Kurzer Off-Route-Moment in einer Unterfuehrung: Der Neuaufsatz darf den bewusst
        // gewaehlten Wechsel nicht verwerfen.
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        resolver.reanchor()
        assertEquals("b", resolver.resolve(6.0, plan)?.id)
        assertEquals(1, resolver.currentSkipOffset)
    }

    @Test
    fun `reanchor loest weiterhin die Hysterese`() {
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        assertEquals("a", resolver.resolve(9.99, plan)?.id)
        assertEquals("a", resolver.resolve(10.01, plan)?.id)
        resolver.reanchor()
        assertEquals("b", resolver.resolve(10.01, plan)?.id)
    }

    @Test
    fun `Wechsel bleibt in einer Luecke und endet hinter dem Planende`() {
        val gapped = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(id = "b", startKm = 20.0, endKm = 30.0, targetWatts = 220)
        )
        val resolver = SegmentResolver()
        resolver.resolve(5.0, gapped)
        resolver.shift(1, 5.0, gapped)
        // In der Luecke gilt die bewusste Wahl weiter.
        assertEquals("b", resolver.resolve(15.0, gapped)?.id)
        // Hinter dem Planende gibt es kein Ziel mehr.
        assertNull(resolver.resolve(35.0, gapped))
        assertEquals(0, resolver.currentSkipOffset)
    }

    @Test
    fun `Planaenderung ohne das gepinnte Segment verwirft den Wechsel`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        val withoutB = plan.filter { it.id != "b" }
        assertEquals("a", resolver.resolve(5.0, withoutB)?.id)
        assertEquals(0, resolver.currentSkipOffset)
    }

    @Test
    fun `reset verwirft Hysterese und Wechsel`() {
        val resolver = SegmentResolver()
        resolver.resolve(5.0, plan)
        resolver.shift(1, 5.0, plan)
        resolver.reset()
        assertEquals("a", resolver.resolve(5.0, plan)?.id)
    }

    @Test
    fun `kurzes Segment unter 30 m wird durch proportionale Hysterese nicht uebersprungen`() {
        // Audit M3: 20-m-Stich — mit starrer 30-m-Hysterese blieb man komplett im Vorgänger
        // und sprang direkt ins Nachfolge-Segment.
        val withShort = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(id = "short", startKm = 10.0, endKm = 10.02, targetWatts = 400),
            PacingSegment(id = "c", startKm = 10.02, endKm = 20.0, targetWatts = 210)
        )
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        assertEquals("a", resolver.resolve(9.99, withShort)?.id)
        // 25 % von 20 m = 5 m -> bei 10,002 km noch a, bei 10,010 km sauber im kurzen Segment.
        assertEquals("a", resolver.resolve(10.002, withShort)?.id)
        assertEquals("short", resolver.resolve(10.010, withShort)?.id)
        assertEquals("c", resolver.resolve(10.026, withShort)?.id)
    }

    @Test
    fun `80-m-Segment behaelt mindestens 75 Prozent seiner Laenge`() {
        val with80m = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 5.0, targetWatts = 200),
            PacingSegment(id = "ramp", startKm = 5.0, endKm = 5.08, targetWatts = 360),
            PacingSegment(id = "c", startKm = 5.08, endKm = 10.0, targetWatts = 220)
        )
        val resolver = SegmentResolver(hysteresisKm = 0.03)
        assertEquals("a", resolver.resolve(4.99, with80m)?.id)
        // 25 % von 80 m = 20 m -> bei 5,021 km ist ramp bereits aktiv (nicht erst ab 5,03 km).
        assertEquals("ramp", resolver.resolve(5.021, with80m)?.id)
    }

    @Test
    fun `ein manueller Wechsel uebersteht Sichern und Laden`() {
        val vorher = SegmentResolver()
        vorher.resolve(5.0, plan)
        assertNull(vorher.state())
        vorher.shift(2, 5.0, plan)

        val nachher = SegmentResolver().apply { restore(vorher.state()) }
        assertEquals("c", nachher.resolve(6.0, plan)?.id)
        assertEquals(2, nachher.currentSkipOffset)
        assertEquals("c", nachher.resolve(12.0, plan)?.id)

        nachher.restore(null)
        assertEquals("b", nachher.resolve(12.0, plan)?.id)
    }
}
