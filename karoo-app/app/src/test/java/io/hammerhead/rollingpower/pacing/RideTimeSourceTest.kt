package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideTimeSourceTest {

    /**
     * Simuliert [seconds] Sekunden bei 1 Hz.
     *
     * @param streamValueAt liefert den Rohwert des Zeit-Streams zur jeweiligen echten Sekunde,
     *   oder `null`, wenn kein Stream anliegt.
     */
    private fun RideTimeSource.run(
        fromSecond: Int,
        seconds: Int,
        recording: Boolean = true,
        streamValueAt: ((Int) -> Double?)? = null
    ): Long {
        var result = 0L
        for (s in fromSecond until fromSecond + seconds) {
            streamValueAt?.invoke(s)?.let { onStreamValue(it) }
            result = tick(s * 1000L, recording)
        }
        return result
    }

    @Test
    fun `eigener Zaehler laeuft ohne Stream`() {
        val source = RideTimeSource()
        val result = source.run(fromSecond = 0, seconds = 31)
        assertEquals(30L, result)
        assertEquals(RideTimeSource.Source.OWN, source.currentSource)
    }

    @Test
    fun `Pause haelt den eigenen Zaehler an`() {
        val source = RideTimeSource()
        source.run(fromSecond = 0, seconds = 11)              // 10 s Fahrt
        source.run(fromSecond = 10, seconds = 21, recording = false)  // 20 s Pause
        val result = source.run(fromSecond = 30, seconds = 11)        // 10 s Fahrt
        assertEquals(20L, result)
    }

    @Test
    fun `Stream in Sekunden wird erkannt und uebernommen`() {
        val source = RideTimeSource(calibrationSeconds = 5L)
        // Die Fahrt laeuft schon 600 s, als die Extension startet.
        val result = source.run(fromSecond = 0, seconds = 20) { s -> 600.0 + s }
        assertEquals(RideTimeSource.Source.STREAM, source.currentSource)
        assertEquals(1.0, source.calibratedDivisor!!, 1e-9)
        // Der Stream kennt den echten Stand, der eigene Zaehler waere bei ~19 s.
        assertEquals(619L, result)
    }

    @Test
    fun `Stream in Millisekunden wird erkannt und umgerechnet`() {
        val source = RideTimeSource(calibrationSeconds = 5L)
        // Genau der Fall, der ohne Messung zu einer 1000-fach falschen Fahrzeit fuehrt.
        val result = source.run(fromSecond = 0, seconds = 20) { s -> 600_000.0 + s * 1000.0 }
        assertEquals(RideTimeSource.Source.STREAM, source.currentSource)
        assertEquals(1000.0, source.calibratedDivisor!!, 1e-9)
        assertEquals(619L, result)
    }

    @Test
    fun `unplausibler Stream wird verworfen und der eigene Zaehler genutzt`() {
        val source = RideTimeSource(calibrationSeconds = 5L)
        // Konstanter Wert: steigt gar nicht, also keine brauchbare Zeitquelle.
        val result = source.run(fromSecond = 0, seconds = 20) { 12345.0 }
        assertEquals(RideTimeSource.Source.OWN, source.currentSource)
        assertNull(source.calibratedDivisor)
        assertEquals(19L, result)
    }

    @Test
    fun `Stream gilt ab dem ersten Wert statt erst nach der Pruefung`() {
        // Neustart mitten in der Fahrt: Frueher lief zehn Sekunden lang der eigene Zaehler ab 0,
        // danach sprang die Fahrzeit auf den echten Stand und der Trink-Takt setzte neu auf.
        val source = RideTimeSource(calibrationSeconds = 30L)
        source.onStreamValue(7_200_000.0)
        assertEquals(7_200L, source.tick(1_000L, recording = true))
        assertEquals(RideTimeSource.Source.STREAM, source.currentSource)
        assertNull("noch nicht nachgemessen", source.calibratedDivisor)
    }

    @Test
    fun `fortgesetzte Fahrt zaehlt ohne Stream vom gesicherten Stand weiter`() {
        val source = RideTimeSource()
        source.restore(3_600L)
        assertEquals(3_600L, source.tick(5_000L, recording = true))
        assertEquals(3_602L, source.tick(7_000L, recording = true))

        // Sobald der Stream da ist, gilt dessen echter Stand.
        source.onStreamValue(3_640_000.0)
        assertEquals(3_640L, source.tick(8_000L, recording = true))
    }

    @Test
    fun `Streamverlust laeuft ohne Ruecksprung weiter`() {
        // Die Extension startete mitten in der Fahrt: Der Stream kennt 619 s, der eigene
        // Zaehler nur 19 s. Frueher fiel die Fahrzeit bei einem Abriss auf 20 s zurueck
        // (und der Trink-Takt verlor seine Grundlage); jetzt laeuft sie nahtlos weiter.
        val source = RideTimeSource(calibrationSeconds = 5L)
        source.run(fromSecond = 0, seconds = 20) { s -> 600.0 + s }
        assertEquals(RideTimeSource.Source.STREAM, source.currentSource)

        source.onStreamLost()
        val result = source.tick(20_000L, recording = true)
        assertEquals(RideTimeSource.Source.OWN, source.currentSource)
        assertEquals(620L, result)
    }

    @Test
    fun `zurueckkehrender Stream gilt sofort ohne Neukalibrierung`() {
        val source = RideTimeSource(calibrationSeconds = 5L)
        source.run(fromSecond = 0, seconds = 20) { s -> (600.0 + s) * 1000.0 }
        assertEquals(1000.0, source.calibratedDivisor!!, 1e-9)

        source.onStreamLost()
        source.tick(20_000L, recording = true)

        // Der Teiler bleibt erhalten — die Einheit aendert sich durch einen Abriss nicht.
        source.onStreamValue(621_000.0)
        assertEquals(RideTimeSource.Source.STREAM, source.currentSource)
        assertEquals(1000.0, source.calibratedDivisor!!, 1e-9)
        assertEquals(621L, source.tick(21_000L, recording = true))
    }

    @Test
    fun `reset stellt den Ausgangszustand her`() {
        val source = RideTimeSource(calibrationSeconds = 5L)
        source.run(fromSecond = 0, seconds = 20) { s -> 600.0 + s }
        source.reset()
        assertEquals(RideTimeSource.Source.OWN, source.currentSource)
        assertNull(source.calibratedDivisor)
        assertEquals(0L, source.tick(0L, recording = true))
    }

    @Test
    fun `grosse Tick-Luecke wird gedeckelt`() {
        val source = RideTimeSource()
        source.tick(0L, recording = true)
        // Loop hat eine Minute ausgesetzt: der Zaehler darf nicht um 60 s springen.
        val result = source.tick(60_000L, recording = true)
        assertEquals(5L, result)
    }
}
