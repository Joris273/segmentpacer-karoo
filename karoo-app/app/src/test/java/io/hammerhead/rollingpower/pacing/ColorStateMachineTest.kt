package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.TargetStatusColor
import org.junit.Assert.assertEquals
import org.junit.Test

class ColorStateMachineTest {

    private val machine = ColorStateMachine()

    private fun evaluate(actual: Double?, target: Int?) = machine.evaluate(
        actualPower = actual,
        targetWatts = target,
        upperToleranceWatts = 10,
        lowerToleranceWatts = 10,
        rideActive = true,
        ridePaused = false
    )

    @Test
    fun `innerhalb der Toleranz ist gruen`() {
        assertEquals(TargetStatusColor.GREEN, evaluate(200.0, 200))
        assertEquals(TargetStatusColor.GREEN, evaluate(210.0, 200))
        assertEquals(TargetStatusColor.GREEN, evaluate(190.0, 200))
    }

    @Test
    fun `Toleranzgrenzen sind exklusiv`() {
        assertEquals(TargetStatusColor.RED, evaluate(210.01, 200))
        assertEquals(TargetStatusColor.YELLOW, evaluate(189.99, 200))
    }

    @Test
    fun `ohne Messwert bleibt es grau`() {
        assertEquals(TargetStatusColor.GRAY, evaluate(null, 200))
    }

    @Test
    fun `ohne Ziel bleibt es grau`() {
        assertEquals(TargetStatusColor.GRAY, evaluate(200.0, null))
    }

    @Test
    fun `Pause ist grau`() {
        assertEquals(
            TargetStatusColor.GRAY,
            machine.evaluate(200.0, 200, 10, 10, rideActive = true, ridePaused = true)
        )
    }

    @Test
    fun `Debounce haelt die Farbe bis die Zeit abgelaufen ist`() {
        assertEquals(TargetStatusColor.GRAY, machine.update(TargetStatusColor.RED, 0L, 3))
        assertEquals(TargetStatusColor.GRAY, machine.update(TargetStatusColor.RED, 1000L, 3))
        assertEquals(TargetStatusColor.GRAY, machine.update(TargetStatusColor.RED, 2999L, 3))
        assertEquals(TargetStatusColor.RED, machine.update(TargetStatusColor.RED, 3000L, 3))
    }

    @Test
    fun `wechselnder Kandidat startet die Entprellung neu`() {
        machine.update(TargetStatusColor.RED, 0L, 3)
        machine.update(TargetStatusColor.RED, 2000L, 3)
        // Kandidat springt um -> Timer startet neu
        machine.update(TargetStatusColor.YELLOW, 2500L, 3)
        assertEquals(TargetStatusColor.GRAY, machine.update(TargetStatusColor.YELLOW, 5000L, 3))
        assertEquals(TargetStatusColor.YELLOW, machine.update(TargetStatusColor.YELLOW, 5500L, 3))
    }

    @Test
    fun `Debounce null uebernimmt sofort`() {
        assertEquals(TargetStatusColor.GREEN, machine.update(TargetStatusColor.GREEN, 0L, 0))
    }

    @Test
    fun `kurze Segmente bekommen eine reduzierte Entprellung`() {
        val short = PacingSegment(startKm = 0.0, endKm = 0.1, targetWatts = 300)
        assertEquals(1, ColorStateMachine.effectiveDebounceSeconds(short, 5))
    }

    @Test
    fun `normale Segmente behalten die konfigurierte Entprellung`() {
        val normal = PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200)
        assertEquals(5, ColorStateMachine.effectiveDebounceSeconds(normal, 5))
    }

    @Test
    fun `ohne Segment bleibt die konfigurierte Entprellung`() {
        assertEquals(3, ColorStateMachine.effectiveDebounceSeconds(null, 3))
    }

    @Test
    fun `reset setzt auf grau zurueck`() {
        machine.update(TargetStatusColor.RED, 0L, 0)
        machine.reset()
        assertEquals(TargetStatusColor.GRAY, machine.color)
    }

    @Test
    fun `forceGray wirkt sofort und beginnt die Entprellung neu`() {
        machine.update(TargetStatusColor.GREEN, 1_000L, debounceSeconds = 0)
        machine.update(TargetStatusColor.RED, 2_000L, debounceSeconds = 3)
        assertEquals(TargetStatusColor.GRAY, machine.forceGray())
        assertEquals(TargetStatusColor.GRAY, machine.update(TargetStatusColor.RED, 5_000L, debounceSeconds = 3))
        assertEquals(TargetStatusColor.RED, machine.update(TargetStatusColor.RED, 8_000L, debounceSeconds = 3))
    }
}
