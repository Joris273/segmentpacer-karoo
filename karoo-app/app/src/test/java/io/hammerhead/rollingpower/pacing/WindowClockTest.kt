package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowClockTest {

    private val clock = WindowClock()

    /** Tickt im Sekundentakt von [fromMillis] aus [seconds] Sekunden lang. */
    private fun tick(fromMillis: Long, seconds: Int, paused: Boolean): Long {
        var now = fromMillis
        repeat(seconds) {
            now += 1000L
            clock.advance(now, paused)
        }
        return now
    }

    @Test
    fun `ohne Pause laeuft die Uhr mit der echten Zeit`() {
        clock.advance(10_000L, paused = false)
        val now = tick(10_000L, seconds = 30, paused = false)
        assertEquals(30_000L, clock.advance(now, paused = false))
    }

    @Test
    fun `in der Pause steht die Uhr`() {
        clock.advance(10_000L, paused = false)
        var now = tick(10_000L, seconds = 10, paused = false)
        val vorPause = clock.advance(now, paused = false)
        now = tick(now, seconds = 60, paused = true)
        assertEquals(vorPause, clock.advance(now, paused = true))
        // Erster Tick nach der Pause: nur die eine Sekunde seit dem letzten Tick zählt.
        assertEquals(vorPause + 1000L, clock.advance(now + 1000L, paused = false))
    }

    @Test
    fun `kurze Pause startet das Fenster nicht neu`() {
        clock.advance(0L, paused = false)
        var now = tick(0L, seconds = 10, paused = false)
        now = tick(now, seconds = 60, paused = true)
        clock.advance(now + 1000L, paused = false)
        assertFalse(clock.restartWindow)
    }

    @Test
    fun `lange Pause startet das Fenster genau einmal neu`() {
        clock.advance(0L, paused = false)
        var now = tick(0L, seconds = 10, paused = false)
        now = tick(now, seconds = 120, paused = true)
        clock.advance(now + 1000L, paused = false)
        assertTrue(clock.restartWindow)
        assertTrue(clock.lastPauseMillis >= WindowClock.DEFAULT_RESTART_AFTER_PAUSE_MS)
        clock.advance(now + 2000L, paused = false)
        assertFalse(clock.restartWindow)
    }

    @Test
    fun `reset beginnt bei null`() {
        clock.advance(0L, paused = false)
        tick(0L, seconds = 10, paused = false)
        clock.reset()
        assertEquals(0L, clock.advance(50_000L, paused = false))
        assertEquals(1000L, clock.advance(51_000L, paused = false))
    }

    @Test
    fun `der Rolling-Schnitt ueberlebt eine kurze Pause`() {
        // Genau der Fehler, den die Uhr behebt: Mit echter Zeit warf trim() nach der Pause
        // alles weg, und der Schnitt bestand aus dem einen Wert nach dem Anfahren.
        val buffer = RollingPowerBuffer()
        var now = 0L
        repeat(180) {
            now += 1000L
            buffer.add(250.0, clock.advance(now, paused = false), windowSeconds = 180)
        }
        now = tick(now, seconds = 90, paused = true)
        now += 1000L
        buffer.add(0.0, clock.advance(now, paused = false), windowSeconds = 180)

        assertFalse(clock.restartWindow)
        assertTrue(buffer.sampleCount >= 179)
        assertEquals(250.0, buffer.average!!, 2.0)
    }

    @Test
    fun `Tiefschlaf-Luecke im laufenden Betrieb wird auf MAX_STEP_MILLIS gedeckelt`() {
        clock.advance(10_000L, paused = false)
        // 60 s Suspend ohne Tick — darf das Fenster nicht um 60 s vorspringen lassen.
        val afterGap = clock.advance(70_000L, paused = false)
        assertEquals(WindowClock.MAX_STEP_MILLIS, afterGap)
    }

    @Test
    fun `Suspend-Luecke waehrend einer kurzen Pause zaehlt beim Fortsetzen nur als ein Tick`() {
        clock.advance(10_000L, paused = false)
        val vorPause = clock.advance(20_000L, paused = false)
        clock.advance(21_000L, paused = true)
        // Während der Pause schläft der Loop 90 s (unter 120 s Restart-Grenze) und wacht erst
        // beim Fortsetzen wieder auf.
        val nachPause = clock.advance(111_000L, paused = false)
        assertFalse(clock.restartWindow)
        assertEquals(vorPause + WindowClock.MAX_RESUME_STEP_MILLIS, nachPause)
    }
}
