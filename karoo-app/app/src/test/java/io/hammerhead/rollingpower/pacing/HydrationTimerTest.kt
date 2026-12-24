package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HydrationTimerTest {

    private val timer = HydrationTimer()

    @Test
    fun `erste Beobachtung loest nie aus`() {
        // Sonst kaeme direkt nach einem Neustart der Extension mitten in der Fahrt
        // sofort eine Erinnerung.
        assertFalse(timer.update(0L, 15, enabled = true))
    }

    @Test
    fun `Neustart mitten in der Fahrt loest nicht sofort aus`() {
        assertFalse(timer.update(2400L, 15, enabled = true)) // 40 min bereits gefahren
    }

    @Test
    fun `loest bei jedem Intervall aus`() {
        assertFalse(timer.update(0L, 15, enabled = true))
        assertFalse(timer.update(600L, 15, enabled = true))   // 10 min
        assertTrue(timer.update(900L, 15, enabled = true))    // 15 min
        assertFalse(timer.update(1200L, 15, enabled = true))  // 20 min
        assertTrue(timer.update(1800L, 15, enabled = true))   // 30 min
        assertTrue(timer.update(2700L, 15, enabled = true))   // 45 min
    }

    @Test
    fun `loest innerhalb eines Intervalls nur einmal aus`() {
        timer.update(0L, 15, enabled = true)
        assertTrue(timer.update(900L, 15, enabled = true))
        assertFalse(timer.update(901L, 15, enabled = true))
        assertFalse(timer.update(1000L, 15, enabled = true))
    }

    @Test
    fun `Sprung ueber mehrere Intervalle holt nicht nach`() {
        timer.update(0L, 15, enabled = true)
        // Zeitbasis springt (Quellenwechsel im RideTimeSource oder langer Tick-Ausfall):
        // still neu aufsetzen statt drei Alarme hintereinander.
        assertFalse(timer.update(2700L, 15, enabled = true))
        // Danach laeuft der Takt normal weiter.
        assertTrue(timer.update(3600L, 15, enabled = true))
    }

    @Test
    fun `Ruecksprung setzt still neu auf`() {
        timer.update(1800L, 15, enabled = true)
        assertFalse(timer.update(0L, 15, enabled = true))
        assertTrue(timer.update(900L, 15, enabled = true))
    }

    @Test
    fun `deaktiviert loest nie aus`() {
        assertFalse(timer.update(900L, 15, enabled = false))
        assertFalse(timer.update(1800L, 15, enabled = false))
    }

    @Test
    fun `Einschalten mitten in der Fahrt loest nicht sofort aus`() {
        timer.update(900L, 15, enabled = false)
        // Erste Beobachtung im aktivierten Zustand -> nur Bezugspunkt setzen.
        assertFalse(timer.update(1000L, 15, enabled = true))
        assertTrue(timer.update(1800L, 15, enabled = true))
    }

    @Test
    fun `Intervallaenderung loest nicht faelschlich aus`() {
        timer.update(0L, 15, enabled = true)
        timer.update(600L, 15, enabled = true)
        // Nutzer stellt auf 5 min um -> Index springt von 0 auf 2, kein Alarm.
        assertFalse(timer.update(600L, 5, enabled = true))
        assertTrue(timer.update(900L, 5, enabled = true))
    }

    @Test
    fun `ungueltiges Intervall loest nicht aus`() {
        assertFalse(timer.update(900L, 0, enabled = true))
        assertFalse(timer.update(900L, -5, enabled = true))
    }

    @Test
    fun `Fortsetzung nach Neustart holt das verpasste Intervall einmal nach`() {
        // Bei 14 min gesichert, App weg, bei 16 min wieder da: Die Erinnerung der 15. Minute
        // fiel sonst ersatzlos aus.
        timer.restore(0L)
        assertTrue(timer.update(960L, 15, enabled = true))
        assertFalse(timer.update(961L, 15, enabled = true))
    }

    @Test
    fun `verliert der Karoo beim Neustart eine Minute, kommt die Erinnerung nicht doppelt`() {
        timer.update(0L, 15, enabled = true)
        assertTrue(timer.update(900L, 15, enabled = true))
        assertFalse(timer.update(860L, 15, enabled = true))
        assertFalse(timer.update(900L, 15, enabled = true))
        assertTrue("die nächste kommt normal", timer.update(1800L, 15, enabled = true))
    }

    @Test
    fun `reset setzt den Bezugspunkt zurueck`() {
        timer.update(0L, 15, enabled = true)
        timer.reset()
        // Nach reset gilt wieder: erste Beobachtung loest nicht aus.
        assertFalse(timer.update(900L, 15, enabled = true))
    }
}
