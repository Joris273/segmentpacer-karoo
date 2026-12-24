package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Strecke ohne GPS: Der Karoo zählt dann nicht weiter und holt auch nichts nach. */
class DistanceBridgeTest {

    /** Kleine Fahrt im Sekundentakt. Mit GPS wächst die Distanz des Karoo, ohne steht sie. */
    private class Fahrt(val bridge: DistanceBridge = DistanceBridge(), start: Double = 5_000.0) {
        var now = 100_000L
        var tacho = start
        var wahr = start

        fun fahre(
            sekunden: Int,
            tempo: Double,
            gps: Boolean = true,
            sensor: Boolean = true,
            watt: Double? = 220.0,
            aufzeichnung: Boolean = true,
            anzeigeTempo: Double? = if (gps || sensor) tempo else null
        ) = repeat(sekunden) {
            now += 1_000L
            wahr += tempo
            if (gps) tacho += tempo
            bridge.update(now, tacho, aufzeichnung, anzeigeTempo, watt)
        }

        val fehler: Double get() = tacho + bridge.meters - wahr
    }

    @Test
    fun `mit GPS kommt nichts dazu`() {
        val f = Fahrt()
        f.fahre(3_600, tempo = 9.0)
        assertEquals(0.0, f.bridge.meters, 1e-9)
        assertFalse(f.bridge.active)
    }

    @Test
    fun `im Tunnel zaehlt der Tempo-Sensor die Strecke`() {
        val f = Fahrt()
        f.fahre(60, tempo = 10.0)
        f.fahre(90, tempo = 15.0, gps = false, sensor = true)
        assertTrue(f.bridge.active)
        assertEquals(1_350.0, f.bridge.meters, 1.0)

        // Hinter dem Tunnel zählt der Karoo ab dem alten Stand weiter; der Zuschlag bleibt.
        f.fahre(60, tempo = 10.0)
        assertFalse(f.bridge.active)
        assertEquals(0.0, f.fehler, 1.0)
    }

    @Test
    fun `ohne Sensor gilt die letzte Geschwindigkeit, solange getreten wird`() {
        val f = Fahrt()
        f.fahre(60, tempo = 9.0)
        f.fahre(120, tempo = 9.0, gps = false, sensor = false)
        assertEquals("hoechstens 5 % daneben", 0.0, f.fehler, 0.05 * 120 * 9.0)
    }

    @Test
    fun `die letzten Sekunden bestimmen die angenommene Geschwindigkeit`() {
        // 40 Minuten bergauf, dann schnell durch die Ebene in den Tunnel.
        val f = Fahrt()
        f.fahre(2_400, tempo = 4.0)
        f.fahre(60, tempo = 12.0)
        f.fahre(60, tempo = 12.0, gps = false, sensor = false)
        assertEquals(720.0, f.bridge.meters, 40.0)
    }

    @Test
    fun `kurz nach dem Anfahren stimmt die angenommene Geschwindigkeit schon`() {
        // Am Gerät gesehen: 20 s nach dem Stand in den Tunnel, gerechnet wurde mit 10 statt 15 m/s.
        val f = Fahrt()
        f.fahre(60, tempo = 0.0)
        f.fahre(20, tempo = 15.0)
        f.fahre(40, tempo = 15.0, gps = false, sensor = false)
        assertEquals(600.0, f.bridge.meters, 40.0)
    }

    @Test
    fun `ohne Sensor und ohne Treten endet die Schaetzung nach einer halben Minute`() {
        val f = Fahrt()
        f.fahre(60, tempo = 10.0)
        f.fahre(300, tempo = 0.0, gps = false, sensor = false, watt = 0.0)
        assertEquals(300.0, f.bridge.meters, 25.0)
    }

    @Test
    fun `im Stehen zaehlt nichts, auch nicht beim Warmfahren auf der Rolle`() {
        val f = Fahrt()
        f.fahre(60, tempo = 8.0)
        f.fahre(900, tempo = 0.0, watt = 180.0)
        assertEquals(0.0, f.bridge.meters, 1e-9)
        // Beim Anfahren zeigt das Tempo die Fahrt etwas früher als die Distanz.
        f.fahre(3, tempo = 8.0, gps = false, sensor = true)
        f.fahre(60, tempo = 8.0)
        assertEquals("auch beim Anfahren nicht", 0.0, f.bridge.meters, 1e-9)
    }

    @Test
    fun `eine Pause zaehlt nicht als gefahrene Strecke`() {
        val f = Fahrt()
        f.fahre(60, tempo = 8.0)
        f.fahre(600, tempo = 0.0, gps = false, sensor = false, watt = 0.0, aufzeichnung = false)
        f.fahre(4, tempo = 8.0, gps = false, sensor = true)
        assertEquals(0.0, f.bridge.meters, 1e-9)
    }

    @Test
    fun `kurze Aussetzer der Distanz bleiben unberuehrt`() {
        val f = Fahrt()
        f.fahre(60, tempo = 15.0)
        repeat(20) {
            f.fahre(4, tempo = 15.0, gps = false, sensor = true)
            f.tacho = f.wahr // der Karoo holt es nach
            f.fahre(3, tempo = 15.0)
        }
        assertEquals(0.0, f.bridge.meters, 1e-9)
    }

    @Test
    fun `holt der Karoo die Strecke nach, zaehlt sie nicht doppelt`() {
        val f = Fahrt()
        f.fahre(60, tempo = 10.0)
        f.fahre(100, tempo = 10.0, gps = false, sensor = true)
        assertEquals(1_000.0, f.bridge.meters, 1.0)
        f.tacho = f.wahr
        f.fahre(10, tempo = 10.0)
        assertEquals(0.0, f.fehler, 1.0)
        assertEquals(0.0, f.bridge.meters, 1.0)
    }

    @Test
    fun `die Summe aus Karoo und Zuschlag laeuft nie zurueck`() {
        val zufall = java.util.Random(7)
        val f = Fahrt()
        var vorher = 0.0
        repeat(400) {
            f.fahre(
                sekunden = 1 + zufall.nextInt(40),
                tempo = zufall.nextInt(18).toDouble(),
                gps = zufall.nextInt(3) > 0,
                sensor = zufall.nextBoolean(),
                watt = if (zufall.nextInt(4) == 0) null else zufall.nextInt(400).toDouble(),
                aufzeichnung = zufall.nextInt(6) > 0
            )
            if (zufall.nextInt(10) == 0) f.tacho += zufall.nextInt(800)
            f.fahre(1, tempo = 5.0)
            val summe = f.tacho + f.bridge.meters
            assertTrue("$summe nach $vorher", summe >= vorher)
            vorher = summe
        }
    }

    @Test
    fun `ohne Sensor ist nach zehn Minuten Schluss`() {
        val f = Fahrt()
        f.fahre(60, tempo = 10.0)
        f.fahre(3_600, tempo = 10.0, gps = false, sensor = false)
        assertEquals(6_000.0, f.bridge.meters, 150.0)
    }

    @Test
    fun `mit Sensor gibt es keine Grenze`() {
        val f = Fahrt()
        f.fahre(60, tempo = 10.0)
        f.fahre(3_600, tempo = 10.0, gps = false, sensor = true)
        assertEquals(36_000.0, f.bridge.meters, 1.0)
    }

    @Test
    fun `nach einem Neustart zaehlt der alte Zuschlag weiter`() {
        val bridge = DistanceBridge()
        bridge.restore(780.0)
        val f = Fahrt(bridge)
        f.fahre(30, tempo = 10.0)
        assertEquals(780.0, bridge.meters, 1e-9)
        bridge.restore(Double.NaN)
        assertEquals(0.0, bridge.meters, 1e-9)
    }
}