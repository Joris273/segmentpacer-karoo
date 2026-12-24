package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.pacing.RideResume.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideResumeTest {

    private val resume = RideResume()

    /** Fahrtbeginn um T0, gesichert nach 90 min Fahrt und 10 min Pause bei km 45. */
    private fun saved(ended: Boolean = false, start: Long? = T0) = RideSnapshot(
        savedAtWallMillis = T0 + 100 * MINUTE,
        rideTimeSeconds = 90 * 60L,
        rideMeters = 45_000.0,
        rideStartWallMillis = start,
        ended = ended,
        wPrime = null,
        route = RouteProgressTracker.State(null, 0.0, null, null, 0.0, 0.0),
        nutrition = NutritionScheduler.State(emptyMap(), emptySet(), null),
        hydrationIndex = null,
        hydrationIntervalMinutes = 15,
        segmentPin = null,
        wPrimeAlarm = WPrimeAlarm.State(null, null)
    )

    /**
     * Startet [nachMinuten] nach der Sicherung und tickt bis zur Entscheidung.
     *
     * @param rideTime Fahrzeit laut Karoo in Sekunden, @param total Zeit seit Fahrtbeginn.
     */
    private fun entscheide(
        saved: RideSnapshot,
        nachMinuten: Double,
        rideTime: Long?,
        meters: Double?,
        total: Long?
    ): Decision {
        val wall = saved.savedAtWallMillis + (nachMinuten * MINUTE).toLong()
        resume.begin(saved, nowMillis = 0L, wallMillis = wall)
        for (tick in 0..30) {
            val decision = resume.update(
                nowMillis = tick * 1_000L,
                wallMillis = wall + tick * 1_000L,
                rideTimeSeconds = rideTime?.plus(tick),
                rideMeters = meters,
                totalSeconds = total?.plus(tick)
            )
            if (decision != Decision.WAIT) return decision
        }
        throw AssertionError("keine Entscheidung nach 30 Ticks")
    }

    @Test
    fun `App-Absturz mitten in der Fahrt - weiter`() {
        assertEquals(Decision.RESUME, entscheide(saved(), 0.2, 90 * 60L + 12, 45_080.0, 100 * 60L + 12))
    }

    @Test
    fun `Karoo startet neu und verliert dabei die letzte Minute - weiter`() {
        assertEquals(Decision.RESUME, entscheide(saved(), 3.0, 89 * 60L, 44_600.0, 103 * 60L))
    }

    @Test
    fun `auch in einer schnellen Abfahrt bleibt es nach dem Verlust einer Minute dieselbe Fahrt`() {
        assertEquals(Decision.RESUME, entscheide(saved(), 1.5, 89 * 60L, 45_000.0 - 60 * 22, 101 * 60L + 30))
    }

    @Test
    fun `Neustart waehrend einer langen Rast - weiter`() {
        assertEquals(Decision.RESUME, entscheide(saved(), 60.0, 90 * 60L, 45_000.0, 160 * 60L))
    }

    @Test
    fun `neue Fahrt kurz nach dem Absturz - verwerfen`() {
        assertEquals(Decision.NEW, entscheide(saved(), 5.0, 3L, 10.0, 3L))
    }

    @Test
    fun `lange neue Fahrt nach Stunden - am Fahrtbeginn erkannt`() {
        // Die neue Fahrt ist schon weiter als die alte: Nur der Beginn verrät sie.
        assertEquals(Decision.NEW, entscheide(saved(), 300.0, 100 * 60L, 50_000.0, 100 * 60L))
    }

    @Test
    fun `ohne Fahrtbeginn entscheidet, ob die Fahrzeit ueberhaupt so wachsen konnte`() {
        assertEquals(Decision.RESUME, entscheide(saved(start = null), 5.0, 94 * 60L, 47_000.0, null))
        assertEquals(Decision.NEW, entscheide(saved(start = null), 5.0, 140 * 60L, 60_000.0, null))
    }

    @Test
    fun `Tacho weit unter dem gesicherten Stand - andere Fahrt`() {
        assertEquals(Decision.NEW, entscheide(saved(), 1.0, 90 * 60L + 60, 20_000.0, 101 * 60L))
    }

    @Test
    fun `ordentlich beendete Fahrt gilt nur mit unveraendertem Stand als dieselbe`() {
        assertEquals(Decision.RESUME, entscheide(saved(ended = true), 1.0, 90 * 60L, 45_000.0, 101 * 60L))
        assertEquals(Decision.NEW, entscheide(saved(ended = true), 1.0, 89 * 60L, 45_000.0, 101 * 60L))
    }

    @Test
    fun `alte Staende scheiden sofort aus`() {
        fun pending(ended: Boolean, minuten: Long): Boolean {
            val stand = saved(ended)
            resume.begin(stand, 0L, stand.savedAtWallMillis + minuten * MINUTE)
            return resume.pending
        }
        assertTrue(pending(ended = false, minuten = 11 * 60))
        assertFalse(pending(ended = false, minuten = 13 * 60))
        assertTrue(pending(ended = true, minuten = 9))
        assertFalse(pending(ended = true, minuten = 11))
        assertFalse("Sicherung aus der Zukunft", pending(ended = false, minuten = -30))
        resume.begin(null, 0L, T0)
        assertFalse(resume.pending)
    }

    @Test
    fun `bleibt der Karoo die Fahrzeit schuldig, zaehlt nur ein frischer Abbruch`() {
        assertEquals(Decision.RESUME, entscheide(saved(), 1.0, null, 45_100.0, null))
        assertEquals(Decision.NEW, entscheide(saved(), 20.0, null, 45_100.0, null))
        assertEquals(Decision.NEW, entscheide(saved(), 1.0, null, 100.0, null))
    }

    @Test
    fun `entschieden wird erst nach mehreren Ticks mit Fahrzeit`() {
        val stand = saved()
        resume.begin(stand, 0L, stand.savedAtWallMillis)
        fun tick(rideTime: Long?) =
            resume.update(1_000L, stand.savedAtWallMillis, rideTime, 45_000.0, 100 * 60L)
        assertEquals(Decision.WAIT, tick(null))
        assertEquals(Decision.WAIT, tick(90 * 60L))
        assertEquals(Decision.WAIT, tick(90 * 60L))
        assertEquals(Decision.RESUME, tick(90 * 60L))
    }

    @Test
    fun `nach reset gibt es nichts mehr zu entscheiden`() {
        val stand = saved()
        resume.begin(stand, 0L, stand.savedAtWallMillis)
        resume.reset()
        assertFalse(resume.pending)
        assertEquals(Decision.NONE, resume.update(0L, stand.savedAtWallMillis, 5_400L, 45_000.0, 6_000L))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val T0 = 1_790_000_000_000L
    }
}
