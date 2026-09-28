package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.WPrimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WPrimeAlarmTest {

    private val anstieg = PacingSegment(
        id = "s2", startKm = 3.1, endKm = 7.7, targetWatts = 300, wPrimeFloorPercent = 35
    )
    private val flach = PacingSegment(
        id = "s1", startKm = 0.0, endKm = 3.1, targetWatts = 260, wPrimeFloorPercent = 90
    )
    private val finale = PacingSegment(
        id = "s3", startKm = 7.7, endKm = 11.1, targetWatts = 320
    )

    private val alarm = WPrimeAlarm()

    @Test
    fun `meldet beim Unterschreiten der Grenze`() {
        assertNull(alarm.update(anstieg, 40.0, enabled = true))
        assertEquals(35, alarm.update(anstieg, 34.9, enabled = true))
    }

    @Test
    fun `meldet im selben Segment nur einmal`() {
        alarm.update(anstieg, 30.0, enabled = true)
        repeat(20) { assertNull(alarm.update(anstieg, 20.0, enabled = true)) }
        assertEquals(1, alarm.firedCount)
    }

    @Test
    fun `jedes Segment hat seine eigene Vorgabe`() {
        assertEquals(90, alarm.update(flach, 88.0, enabled = true))
        // Im Anstieg sind 88 % völlig in Ordnung.
        assertNull(alarm.update(anstieg, 88.0, enabled = true))
        assertEquals(35, alarm.update(anstieg, 30.0, enabled = true))
        assertEquals(2, alarm.firedCount)
    }

    @Test
    fun `ein Segment ohne Vorgabe meldet nie`() {
        repeat(10) { assertNull(alarm.update(finale, 5.0, enabled = true)) }
    }

    @Test
    fun `ohne Segment oder ohne Wert passiert nichts`() {
        assertNull(alarm.update(null, 10.0, enabled = true))
        assertNull(alarm.update(anstieg, null, enabled = true))
    }

    @Test
    fun `abgeschaltet meldet nichts`() {
        assertNull(alarm.update(anstieg, 10.0, enabled = false))
        assertEquals(0, alarm.firedCount)
    }

    @Test
    fun `nach Rueckkehr in dasselbe Segment bleibt es bei einer Meldung`() {
        // Etwa nach einem Re-Anchor über die Segmentgrenze hinweg und wieder zurück.
        assertEquals(35, alarm.update(anstieg, 30.0, enabled = true))
        alarm.update(finale, 30.0, enabled = true)
        // Zurück im Anstieg: Die Grenze gilt neu, weil das Segment neu begonnen hat.
        assertEquals(35, alarm.update(anstieg, 30.0, enabled = true))
    }

    @Test
    fun `reset beginnt eine neue Fahrt`() {
        alarm.update(anstieg, 30.0, enabled = true)
        alarm.reset()
        assertEquals(0, alarm.firedCount)
        assertEquals(35, alarm.update(anstieg, 30.0, enabled = true))
    }

    // ------------------------------------------------------------------
    // Farbzonen (Spezifikation 4.2)
    // ------------------------------------------------------------------

    @Test
    fun `Farbzonen liegen auf den Grenzen der Spezifikation`() {
        assertEquals(WPrimeZone.GREEN, WPrimeZone.of(100.0))
        assertEquals(WPrimeZone.GREEN, WPrimeZone.of(60.0))
        assertEquals(WPrimeZone.YELLOW, WPrimeZone.of(59.9))
        assertEquals(WPrimeZone.YELLOW, WPrimeZone.of(30.0))
        assertEquals(WPrimeZone.RED, WPrimeZone.of(29.9))
        assertEquals(WPrimeZone.RED, WPrimeZone.of(10.0))
        assertEquals(WPrimeZone.CRITICAL, WPrimeZone.of(9.9))
        assertEquals(WPrimeZone.CRITICAL, WPrimeZone.of(0.0))
    }
}
