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

    /** Jeder Aufruf rückt die Uhr um [seconds] vor; ohne Angabe weit genug für jede Sperrzeit. */
    private var now = 0L
    private fun check(
        segment: PacingSegment?,
        percent: Double?,
        enabled: Boolean = true,
        seconds: Long = 120L
    ): Int? {
        now += seconds * 1_000L
        return alarm.update(segment, percent, enabled, now)
    }

    @Test
    fun `meldet beim Unterschreiten der Grenze`() {
        assertNull(check(anstieg, 40.0))
        // Audit M2: 34.9 % wird als "35 %" angezeigt und darf nicht vorzeitig ausloesen.
        assertNull(check(anstieg, 34.9))
        assertEquals(35, check(anstieg, 34.4))
    }

    @Test
    fun `NaN und Infinity loesen keinen Alarm aus`() {
        assertNull(check(anstieg, Double.NaN))
        assertNull(check(anstieg, Double.NEGATIVE_INFINITY))
        assertNull(check(anstieg, Double.POSITIVE_INFINITY))
        assertEquals(0, alarm.firedCount)
    }

    @Test
    fun `bleibt die Reserve auf gleicher Hoehe, kommt keine zweite Meldung`() {
        assertEquals(35, check(anstieg, 30.0))
        repeat(20) { assertNull(check(anstieg, 28.0)) }
        assertEquals(1, alarm.firedCount)
    }

    @Test
    fun `nach der Grenze wird nur noch bei 50 und bei 25 Prozent gewarnt`() {
        assertEquals(90, check(flach, 89.0))
        for (p in listOf(80.0, 70.0, 60.0, 50.0)) assertNull(check(flach, p))
        assertEquals(90, check(flach, 49.0))
        for (p in listOf(40.0, 30.0, 25.0)) assertNull(check(flach, p))
        assertEquals(90, check(flach, 24.0))
        for (p in listOf(20.0, 10.0, 2.0, -10.0, -30.0)) assertNull(check(flach, p))
        assertEquals(3, alarm.firedCount)
    }

    @Test
    fun `eine niedrige Grenze bekommt keine Stufe oberhalb`() {
        assertEquals(35, check(anstieg, 34.0))
        assertNull(check(anstieg, 26.0))
        assertEquals(35, check(anstieg, 24.0))
        val tief = anstieg.copy(id = "tief", wPrimeFloorPercent = 20)
        assertEquals(20, check(tief, 19.0))
        for (p in listOf(15.0, 8.0, 1.0)) assertNull(check(tief, p))
    }

    @Test
    fun `nach deutlicher Erholung warnt eine tiefe Stufe erneut`() {
        assertEquals(90, check(flach, 48.0))
        assertEquals(90, check(flach, 24.0))
        // Pendeln um die Stufe herum reicht nicht.
        assertNull(check(flach, 38.0))
        assertNull(check(flach, 24.0))
        // 15 Punkte darüber ist sie wieder scharf, die obere (50) noch nicht.
        assertNull(check(flach, 41.0))
        assertEquals(90, check(flach, 24.0))
        assertNull(check(flach, 66.0))
        assertEquals(90, check(flach, 49.0))
    }

    @Test
    fun `zwischen zwei Meldungen liegt mindestens eine Minute`() {
        assertEquals(35, check(anstieg, 34.0))
        assertNull(check(anstieg, 24.0, seconds = 20))
        assertNull(check(anstieg, 23.0, seconds = 39))
        // Danach kommt sie, solange die Reserve noch so tief steht.
        assertEquals(35, check(anstieg, 22.0, seconds = 1))
    }

    @Test
    fun `nach deutlicher Erholung ist die Warnung wieder scharf`() {
        assertEquals(35, check(anstieg, 30.0))
        // 38 % ist noch keine Erholung, sonst meldete jedes Pendeln um die Grenze.
        assertNull(check(anstieg, 38.0))
        assertNull(check(anstieg, 33.0))
        assertNull(check(anstieg, 40.0))
        assertEquals(35, check(anstieg, 33.0))
    }

    @Test
    fun `wer schon tief ins Segment startet, bekommt eine Meldung statt mehrerer`() {
        assertEquals(90, check(flach, 41.0))
        repeat(5) { assertNull(check(flach, 40.0)) }
        assertEquals(90, check(flach, 24.0))
        assertEquals(35, check(anstieg, 12.0))
        repeat(5) { assertNull(check(anstieg, 4.0)) }
    }

    @Test
    fun `jedes Segment hat seine eigene Vorgabe`() {
        assertEquals(90, check(flach, 88.0))
        // Im Anstieg sind 88 % völlig in Ordnung.
        assertNull(check(anstieg, 88.0))
        assertEquals(35, check(anstieg, 30.0))
        assertEquals(2, alarm.firedCount)
    }

    @Test
    fun `ein Segment ohne Vorgabe meldet nie`() {
        repeat(10) { assertNull(check(finale, 5.0)) }
    }

    @Test
    fun `ohne Segment oder ohne Wert passiert nichts`() {
        assertNull(check(null, 10.0))
        assertNull(check(anstieg, null))
    }

    @Test
    fun `abgeschaltet meldet nichts`() {
        assertNull(check(anstieg, 10.0, enabled = false))
        assertEquals(0, alarm.firedCount)
    }

    @Test
    fun `mit einem neuen Segment gilt die Grenze neu`() {
        // Etwa nach einem Re-Anchor über die Segmentgrenze hinweg und wieder zurück.
        assertEquals(35, check(anstieg, 30.0))
        check(finale, 30.0)
        assertEquals(35, check(anstieg, 30.0))
    }

    @Test
    fun `reset beginnt eine neue Fahrt`() {
        check(anstieg, 30.0)
        alarm.reset()
        assertEquals(0, alarm.firedCount)
        assertEquals(35, check(anstieg, 30.0, seconds = 1))
    }

    @Test
    fun `Fortsetzung nach Neustart wiederholt die letzte Meldung nicht`() {
        check(anstieg, 30.0)
        val saved = alarm.state()

        val afterRestart = WPrimeAlarm()
        afterRestart.restore(saved)
        assertNull(afterRestart.update(anstieg, 29.0, enabled = true, nowMillis = 1_000L))
        assertEquals(35, afterRestart.update(anstieg, 24.0, enabled = true, nowMillis = 2_000L))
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
