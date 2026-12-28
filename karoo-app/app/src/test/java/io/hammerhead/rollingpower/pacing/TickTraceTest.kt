package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.live.Climb
import io.hammerhead.rollingpower.live.ClimbPreview
import io.hammerhead.rollingpower.live.ClimbView
import io.hammerhead.rollingpower.live.FreeClimb
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.PacingMode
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
            "ref", "cand", "color", "wIn", "dt", "wJ", "wPct", "dep", "hydIdx", "nutFired",
            "live", "style", "sect", "avg", "ox", "goal", "goalS", "left", "fat", "climb", "burn", "eat",
            "top", "topNo", "topS", "topE", "topM", "topH", "topQ", "topP", "kTop"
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
    fun `Live-Rechnung steht mit in der Zeile`() {
        val live = LiveOutput(
            status = LiveOutput.Status.READY,
            style = LiveStyle.RACE,
            targetWatts = 243,
            goalMeters = 4_230.4,
            goalSeconds = 911.7,
            smoothedWatts = 236.04,
            oxygenWatts = 231.96,
            nextClimb = ClimbPreview(3_100.0, Climb(20_000.0, 25_000.0, 300.0), 251.6, 1_300.0),
            secondsLeft = 5_400.2,
            section = "climb-17800",
            fatigue = 0.4567,
            carbsBurned = 150.26,
            carbsEaten = 55.0
        )
        val values = parse(trace().copy(live = live).toLine())
        assertEquals("READY", values["live"])
        assertEquals("RACE", values["style"])
        assertEquals("climb-17800", values["sect"])
        assertEquals("236.0", values["avg"])
        assertEquals("232.0", values["ox"])
        assertEquals("4230", values["goal"])
        assertEquals("912", values["goalS"])
        assertEquals("5400", values["left"])
        assertEquals("0.457", values["fat"])
        assertEquals("3100m@252W", values["climb"])
        assertEquals("150.3", values["burn"])
        assertEquals("55", values["eat"])
        assertEquals("ohne Live-Rechnung leer", "-", parse(trace().toLine())["style"])
    }

    @Test
    fun `Bergfeld und Angabe des Karoo stehen nebeneinander`() {
        val climb = ClimbView(
            ClimbView.Kind.TO_TOP, seconds = 275, fine = true, number = 3, count = 4, meters = 1_234.4, gain = 84.06, grade = 0.068,
            estimate = 273.44, expected = 0.8741, pace = 1.0318
        )
        val values = parse(trace().copy(climb = climb, karooClimb = FreeClimb(1_241.6, 85.0)).toLine())
        assertEquals("TO_TOP", values["top"])
        assertEquals("3/4", values["topNo"])
        assertEquals("275", values["topS"])
        assertEquals("273.4", values["topE"])
        assertEquals("1234", values["topM"])
        assertEquals("84.1", values["topH"])
        assertEquals("0.874", values["topQ"])
        assertEquals("1.032", values["topP"])
        assertEquals("1242m/85.0m", values["kTop"])
        assertEquals("NO_ROUTE", parse(trace().copy(climb = ClimbView(ClimbView.Kind.NO_ROUTE)).toLine())["top"])
        assertEquals("-", parse(trace().toLine())["kTop"])
    }

    @Test
    fun `Kopfzeile nennt Profil und Vorrat`() {
        val header = TickTrace.header(
            "2.0", AthleteSettings(criticalPowerWatts = 250, ftpWatts = 245, riderKg = 72.5), AppSettings(),
            PacingMode.AUTO, FuelSupply(2, 750.0, 60.0, 2, 30.0, 1, 90.0)
        )
        val values = parse(header.removePrefix("HEAD "))
        assertEquals("AUTO", values["mode"])
        assertEquals("245", values["ftp"])
        assertEquals("72.5+10.0", values["kg"])
        assertEquals("2x750ml/60g+2+1x30g@90", values["fuel"])
        assertFalse(header.contains(','))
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
