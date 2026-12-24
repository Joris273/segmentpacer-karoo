package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.WPrimeModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class TickTraceTest {

    private lateinit var previousLocale: Locale

    @Before
    fun setUp() {
        // Auf dem Gerät gilt Deutsch — das Komma darf trotzdem nicht in die Zeile geraten.
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
    }

    @After
    fun tearDown() {
        Locale.setDefault(previousLocale)
    }

    private fun trace() = TickTrace(
        ride = 'R',
        rideTimeSeconds = 125L,
        rideTimeSource = "STREAM",
        totalTimeRaw = 160_000.0,
        powerRaw = 201.0,
        power3s = 198.25,
        bufferSample = 201.0,
        windowClockMillis = 120_500L,
        rolling = 190.123,
        rollingCount = 120,
        segmentRolling = null,
        windowRestart = false,
        km = 1.23456,
        source = "ROUTE",
        settled = true,
        offRoute = false,
        tachoMeters = 1300.4,
        distanceToDestination = 10_176.0,
        rejoin = null,
        segmentIndex = 0,
        targetWatts = 150,
        skipOffset = 0,
        reference = 190.123,
        candidate = "GREEN",
        color = "GREEN",
        wPrimeInput = 198.25,
        wPrimeDeltaSeconds = 1.0034,
        wPrimeJoule = 17_654.321,
        wPrimePercent = 95.428,
        depleting = true,
        hydrationIndex = null,
        nutritionFired = 2
    )

    private fun parse(line: String): Map<String, String> =
        line.split(' ').associate { part ->
            val (k, v) = part.split('=', limit = 2)
            k to v
        }

    @Test
    fun `alle Schluessel stehen in der Zeile`() {
        val keys = parse(trace().toLine()).keys
        val expected = listOf(
            "ride", "rt", "rtSrc", "total", "p", "p3", "buf", "miss", "win", "roll", "n", "segRoll", "restart",
            "km", "src", "settled", "off", "tacho", "brg", "spd", "dtd", "rejoin", "seg", "tgt", "skip",
            "ref", "cand", "color", "wIn", "dt", "wJ", "wPct", "dep", "hydIdx", "nutFired"
        )
        assertEquals(expected, keys.toList())
    }

    @Test
    fun `Werte mit Dezimalpunkt und Strich fuer null`() {
        val values = parse(trace().toLine())
        assertEquals("198.3", values["p3"])
        assertEquals("120.5", values["win"])
        assertEquals("160000", values["total"])
        assertEquals("0", values["miss"])
        assertEquals("1.235", values["km"])
        assertEquals("1.003", values["dt"])
        assertEquals("17654.3", values["wJ"])
        assertEquals("95.43", values["wPct"])
        assertEquals("-", values["segRoll"])
        assertEquals("-", values["rejoin"])
        assertEquals("-", values["hydIdx"])
        assertEquals("1", values["dep"])
        assertEquals("0", values["restart"])
        assertFalse(trace().toLine().contains(','))
    }

    @Test
    fun `Kopfzeile nennt Modell und Plan`() {
        val header = TickTrace.header(
            version = "3.1",
            athlete = AthleteSettings(
                criticalPowerWatts = 295,
                wPrimeJoule = 18_500,
                model = WPrimeModel.SKIBA_2012
            ),
            settings = AppSettings(
                segments = listOf(
                    PacingSegment(id = "a", startKm = 0.0, endKm = 10.0, targetWatts = 200),
                    PacingSegment(id = "b", startKm = 10.0, endKm = 25.0, targetWatts = 220, wPrimeFloorPercent = 40)
                )
            )
        )
        assertTrue(header.startsWith("HEAD "))
        val values = parse(header.removePrefix("HEAD "))
        assertEquals("295", values["cp"])
        assertEquals("18500", values["w0"])
        assertEquals("SKIBA_2012", values["model"])
        assertEquals("180", values["window"])
        assertEquals("0.000-10.000:200,10.000-25.000:220/w40", values["segments"])
    }
}
