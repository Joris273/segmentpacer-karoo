package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RollingPowerBufferTest {

    @Test
    fun `leerer Puffer liefert keinen Schnitt`() {
        assertNull(RollingPowerBuffer().average)
    }

    @Test
    fun `mittelt ueber die aufgenommenen Samples`() {
        val buffer = RollingPowerBuffer()
        buffer.add(100.0, 1000L, 10)
        buffer.add(200.0, 2000L, 10)
        buffer.add(300.0, 3000L, 10)
        assertEquals(200.0, buffer.average!!, 1e-9)
    }

    @Test
    fun `Samples ausserhalb des Zeitfensters fallen heraus`() {
        val buffer = RollingPowerBuffer()
        // 10-s-Fenster
        buffer.add(100.0, 1_000L, 10)
        buffer.add(100.0, 2_000L, 10)
        // 20 s spaeter: beide alten Samples sind aus dem Fenster
        buffer.add(400.0, 22_000L, 10)
        assertEquals(1, buffer.sampleCount)
        assertEquals(400.0, buffer.average!!, 1e-9)
    }

    @Test
    fun `verkuerztes Fenster wirkt sofort`() {
        val buffer = RollingPowerBuffer()
        for (second in 0 until 60) {
            buffer.add(200.0, second * 1000L, 60)
        }
        assertEquals(60, buffer.sampleCount)

        // Nutzer stellt das Fenster zur Laufzeit auf 5 s
        buffer.trim(59_000L, 5)
        assertEquals(5, buffer.sampleCount)
        assertEquals(200.0, buffer.average!!, 1e-9)
    }

    @Test
    fun `ein Fenster mittelt genau so viele Sekundenwerte wie eingestellt`() {
        for (window in listOf(5, 30, 180)) {
            val buffer = RollingPowerBuffer()
            // Eine einzelne Sekunde mit 1000 W, danach Rollen.
            buffer.add(1000.0, 0L, window)
            for (second in 1 until window) buffer.add(0.0, second * 1000L, window)
            assertEquals(window, buffer.sampleCount)
            assertEquals(1000.0 / window, buffer.average!!, 1e-9)
            // Eine Sekunde später ist sie genau so alt wie das Fenster lang und damit draußen.
            buffer.add(0.0, window * 1000L, window)
            assertEquals(window, buffer.sampleCount)
            assertEquals(0.0, buffer.average!!, 1e-9)
        }
    }

    @Test
    fun `laufende Summe driftet ueber viele Operationen nicht`() {
        val buffer = RollingPowerBuffer()
        // Deutlich mehr Operationen als das Resum-Intervall, mit krummen Werten.
        var now = 0L
        repeat(20_000) { i ->
            now += 1000L
            buffer.add(137.37 + (i % 7) * 0.11, now, 60)
        }
        val expected = (0 until buffer.sampleCount).map { offset ->
            val i = 20_000 - buffer.sampleCount + offset
            137.37 + (i % 7) * 0.11
        }.average()
        assertEquals(expected, buffer.average!!, 1e-9)
    }

    @Test
    fun `Uhrensprung rueckwaerts verwirft den Puffer statt falsch zu mitteln`() {
        val buffer = RollingPowerBuffer()
        buffer.add(200.0, 100_000L, 60)
        buffer.add(200.0, 101_000L, 60)
        buffer.trim(50_000L, 60)
        assertEquals(0, buffer.sampleCount)
        assertNull(buffer.average)
    }

    @Test
    fun `Ring verdraengt das aelteste Sample bei voller Kapazitaet`() {
        val buffer = RollingPowerBuffer(capacity = 3)
        // Fenster gross genug, damit nur die Kapazitaet begrenzt.
        buffer.add(1.0, 1000L, 3600)
        buffer.add(2.0, 2000L, 3600)
        buffer.add(3.0, 3000L, 3600)
        buffer.add(4.0, 4000L, 3600)
        assertEquals(3, buffer.sampleCount)
        assertEquals(3.0, buffer.average!!, 1e-9)
    }

    @Test
    fun `reset leert den Puffer vollstaendig`() {
        val buffer = RollingPowerBuffer()
        buffer.add(250.0, 1000L, 60)
        buffer.reset()
        assertNull(buffer.average)
        assertEquals(0, buffer.sampleCount)
    }

    @Test
    fun `NaN, negative Werte und Watt-Spikes vergiften die laufende Summe nicht`() {
        val buffer = RollingPowerBuffer()
        buffer.add(200.0, 1000L, 60)
        buffer.add(220.0, 2000L, 60)
        buffer.add(Double.NaN, 3000L, 60)
        buffer.add(Double.POSITIVE_INFINITY, 4000L, 60)
        buffer.add(-5.0, 5000L, 60)
        buffer.add(65_535.0, 6000L, 60)

        assertEquals(2, buffer.sampleCount)
        assertEquals(210.0, buffer.average!!, 1e-9)
    }
}
