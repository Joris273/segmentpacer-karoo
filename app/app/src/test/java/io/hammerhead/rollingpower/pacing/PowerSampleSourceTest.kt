package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deckt den zentralen v1-Bug ab: dort wurde ein Sensorausfall als „0 Watt" in den
 * Rolling-Schnitt geschrieben, wodurch das Pacing-Feld dauerhaft „zu schwach" meldete.
 */
class PowerSampleSourceTest {

    @Test
    fun `ohne je empfangenen Wert gibt es kein Sample`() {
        val source = PowerSampleSource()
        assertNull(source.sampleFor(1000L))
        assertNull(source.latestValue(1000L))
        assertFalse(source.online)
    }

    @Test
    fun `Rollen mit echten 0 Watt zaehlt als Messwert`() {
        // Karoo liefert beim Rollen echte 0-W-Events im Sekundentakt — die gehoeren in
        // den Schnitt.
        val source = PowerSampleSource()
        source.onStreaming(0.0, 1000L)
        assertEquals(0.0, source.sampleFor(1500L))
        assertTrue(source.online)
    }

    @Test
    fun `konstanter Wert im Sekundentakt bleibt gueltig`() {
        // Am Geraet gemessen: Karoo sendet auch bei unveraendertem Wert jede Sekunde. Ein
        // ERG-Trainer mit konstanter Leistung darf daher nie als Abriss gelten.
        val source = PowerSampleSource(staleTimeoutMillis = 5000L)
        for (second in 0..60) {
            source.onStreaming(200.0, second * 1000L)
            assertEquals(200.0, source.sampleFor(second * 1000L + 500L))
        }
    }

    @Test
    fun `Signalverlust liefert kein Sample statt einer Null`() {
        val source = PowerSampleSource()
        source.onStreaming(240.0, 1000L)
        source.onSignalLost()

        assertNull(source.sampleFor(1500L))
        assertNull(source.latestValue(1500L))
        assertFalse(source.online)
    }

    @Test
    fun `eingefrorener Altwert wird nach Signalverlust nicht mehr angezeigt`() {
        val source = PowerSampleSource()
        source.onStreaming(300.0, 1000L)
        assertEquals(300.0, source.latestValue(1200L))

        source.onSignalLost()
        // Das war der 3s-Power-Bug: v1 zeigte hier minutenlang die alte 300 weiter.
        assertNull(source.latestValue(1200L))
    }

    @Test
    fun `ausbleibende Events sind ein Abriss und speisen keine Null ein`() {
        // Genau der Fehler aus dem externen Review: Die fruehere Fassung schrieb nach dem
        // Timeout 0 W in den Puffer und zog damit den Rolling-Schnitt doch wieder gegen 0.
        val source = PowerSampleSource(staleTimeoutMillis = 5000L)
        source.onStreaming(250.0, 1000L)
        assertNull(source.sampleFor(7000L))
        assertFalse(source.online)
        // Auch danach bleibt es still, bis wieder ein Event kommt.
        assertNull(source.sampleFor(8000L))
    }

    @Test
    fun `kurze Luecke unterhalb des Timeouts haelt den letzten Wert`() {
        val source = PowerSampleSource(staleTimeoutMillis = 5000L)
        source.onStreaming(250.0, 1000L)
        assertEquals(250.0, source.sampleFor(5500L))
    }

    @Test
    fun `Recovery nach Dropout liefert wieder Werte`() {
        val source = PowerSampleSource()
        source.onStreaming(200.0, 1000L)
        source.onSignalLost()
        assertNull(source.sampleFor(2000L))

        source.onStreaming(210.0, 3000L)
        assertEquals(210.0, source.sampleFor(3100L))
        assertTrue(source.online)
    }

    @Test
    fun `Recovery nach Timeout liefert wieder Werte`() {
        val source = PowerSampleSource(staleTimeoutMillis = 5000L)
        source.onStreaming(200.0, 1000L)
        assertNull(source.sampleFor(10_000L))

        source.onStreaming(215.0, 11_000L)
        assertEquals(215.0, source.sampleFor(11_200L))
    }

    @Test
    fun `reset stellt den Ausgangszustand her`() {
        val source = PowerSampleSource()
        source.onStreaming(200.0, 1000L)
        source.reset()
        assertNull(source.sampleFor(1100L))
        assertFalse(source.online)
    }
}
