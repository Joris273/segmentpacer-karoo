package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.data.RideSnapshotJson
import io.hammerhead.rollingpower.live.Course
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.live.SpeedTable
import io.hammerhead.rollingpower.live.Teststrecken
import io.hammerhead.rollingpower.live.unruhigerTritt
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.FuelSettings
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingMode
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.TargetStatusColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Automatikmodus in der Engine: Zielfeld, Farbe, W′-Feld und Meldungen kommen aus der Live-Rechnung. */
class PacingEngineLiveTest {

    /** Ein Plan, der stören würde: Im Automatikmodus darf nichts davon durchkommen. */
    private val plan = AppSettings(
        distanceBasis = DistanceBasis.RIDE_DISTANCE,
        upperToleranceWatts = 1,
        lowerToleranceWatts = 1,
        segments = listOf(PacingSegment(id = "s1", startKm = 0.0, endKm = 72.0, targetWatts = 111, wPrimeFloorPercent = 99)),
        hydration = HydrationSettings(enabled = true, intervalMinutes = 1),
        nutrition = NutritionSettings(enabled = true, points = listOf(NutritionPoint("g1", 0.5, GelType.NORMAL)))
    )

    private val athlet = AthleteSettings(criticalPowerWatts = 250, wPrimeJoule = 18_000, riderKg = 72.0)
    private val vorrat = FuelSettings(bottles = 2, bottleMl = 750, bottleCarbs = 60, gels = 3, gelCarbs = 40).supply()

    private inner class Fahrt(
        val strecke: Course,
        var modus: PacingMode = PacingMode.AUTO,
        var engine: PacingEngine = PacingEngine(),
        var athlet: AthleteSettings = this@PacingEngineLiveTest.athlet
    ) {
        var millis = 10_000L
        var meter = 0.0
        val meldungen = mutableListOf<PacingEngine.AlertEvent>()
        lateinit var out: PacingEngine.TickOutput

        fun tick(
            watts: Double?,
            tempo: Double = 8.0,
            aktiv: Boolean = true,
            pause: Boolean = false,
            umweg: Double? = null,
            rueckwaerts: Boolean = false,
            route: Boolean = true,
            schnitt3s: Double? = watts
        ): PacingEngine.TickOutput {
            millis += 1_000
            if (aktiv && !pause) meter += tempo
            if (watts != null) {
                engine.onPowerSample(watts, alive = true, atMillis = millis)
                engine.onSmoothed3sSample(schnitt3s ?: watts, alive = true, atMillis = millis)
            }
            out = engine.tick(
                PacingEngine.TickInput(
                    nowMillis = millis,
                    settings = plan,
                    athlete = athlet,
                    rideActive = aktiv,
                    ridePaused = pause,
                    autoPaused = false,
                    nav = NavSnapshot(
                        navigatingRoute = route,
                        routeDistanceMeters = strecke.length.takeIf { route },
                        rejoinDistanceMeters = umweg,
                        distanceToDestinationMeters = (strecke.length - meter).takeIf { route && umweg == null },
                        reversed = rueckwaerts
                    ),
                    rideDistanceMeters = meter,
                    distanceReceived = aktiv,
                    wallMillis = WANDUHR + millis,
                    speedMetersPerSecond = tempo,
                    mode = modus,
                    rider = athlet.liveRider(null, indoor = false),
                    supply = vorrat,
                    course = if (modus == PacingMode.PLAN || !route) null else strecke
                )
            )
            out.dueAlert?.let { meldungen += it }
            return out
        }

        fun fahre(sekunden: Int, watts: Double, tempo: Double = 8.0) = repeat(sekunden) { tick(watts, tempo) }

        fun sichere(): RideSnapshot = engine.snapshot(
            PacingEngine.TickInput(
                nowMillis = millis, settings = plan, athlete = athlet, rideActive = true, ridePaused = false, autoPaused = false,
                nav = NavSnapshot(true, strecke.length, null, strecke.length - meter), rideDistanceMeters = meter,
                distanceReceived = true, wallMillis = WANDUHR + millis, mode = modus
            ),
            out.rideTimeSeconds
        )!!
    }

    @Test
    fun `Vor dem Start stehen Vorgabe und Reserve schon da`() {
        val f = Fahrt(Teststrecken.berg())
        f.tick(null, aktiv = false)
        assertEquals(LiveStyle.TIME_TRIAL, f.out.live!!.style)
        assertTrue("${f.out.targetWatts} W", f.out.targetWatts!! in 235..260)
        assertEquals(100.0, f.out.wPrimePercent!!, 1e-6)
        assertEquals(18_000.0, f.out.wPrimeJoule!!, 1e-6)
        assertEquals(TargetStatusColor.GRAY, f.out.color)
        assertTrue(f.meldungen.isEmpty())
    }

    /** Bergzeitfahren genau nach Anzeige. @return gefahrene Sekunden bis kurz vor dem Ziel. */
    private fun nachAnzeige(f: Fahrt, tritt: DoubleArray, jeSekunde: (vorher: Int) -> Unit = {}): Int {
        val tafel = SpeedTable(athlet.liveRider(null, indoor = false)!!)
        f.tick(null, aktiv = false)
        f.engine.prepareForRideStart()
        val letzte = ArrayDeque<Double>()
        var s = 0
        while (f.meter < f.strecke.length - 40) {
            val soll = f.out.targetWatts!!
            letzte.addLast(soll * tritt[s % tritt.size])
            if (letzte.size > 3) letzte.removeFirst()
            val tempo = 1 / tafel.secondsPerMeter(soll / 250.0, f.strecke.grades[f.strecke.cell(f.meter)])
            f.tick(letzte.last(), tempo, schnitt3s = letzte.average())
            jeSekunde(soll)
            s++
        }
        return s
    }

    @Test
    fun `Springende Einzelwerte bringen Vorgabe und Farbe nicht durcheinander`() {
        val glatt = Fahrt(Teststrecken.berg())
        val zeitGlatt = nachAnzeige(glatt, doubleArrayOf(1.0))

        val f = Fahrt(Teststrecken.berg())
        var gruen = 0
        var gewertet = 0
        var wechsel = 0
        var farbe = TargetStatusColor.GREEN
        val zeit = nachAnzeige(f, unruhigerTritt(4_000)) { vorher ->
            assertTrue("Reserve leer bei ${f.meter} m", f.out.wPrimePercent!! > 0.5)
            if (f.out.live!!.allOut || f.out.color == TargetStatusColor.GRAY) return@nachAnzeige
            assertTrue("$vorher -> ${f.out.targetWatts} W bei ${f.meter} m", abs(f.out.targetWatts!! - vorher) <= 8)
            gewertet++
            if (f.out.color == TargetStatusColor.GREEN) gruen++
            if (f.out.color != farbe) wechsel++
            farbe = f.out.color
        }
        // Unruhe kostet ein wenig Reserve, deshalb sinkt die Vorgabe um ein, zwei Watt.
        assertTrue("$zeit s statt $zeitGlatt s", zeit - zeitGlatt in 0..zeitGlatt / 50)
        assertTrue("im Ziel ${f.out.wPrimePercent} %", f.out.wPrimePercent!! in 1.0..12.0)
        assertTrue("$gruen von $gewertet Sekunden grün", gruen > 0.8 * gewertet)
        assertTrue("$wechsel Farbwechsel in ${gewertet / 60} min", wechsel < 2.2 * gewertet / 60)
    }

    @Test
    fun `Der feste Plan mischt sich nicht ein`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(400, 200.0)
        assertNull(f.out.activeSegment)
        assertTrue("nicht die 111 W aus dem Plan", f.out.targetWatts!! > 180)
        assertTrue(f.meldungen.all { it is PacingEngine.AlertEvent.Live })
        assertEquals("nur die Meldung zum Start", 1, f.meldungen.size)
        assertEquals("Routen-km trotz Tacho-Einstellung im Plan", ProgressSource.ROUTE, f.out.progress.source)
    }

    @Test
    fun `Mit festem Plan bleibt die Live-Rechnung unsichtbar`() {
        val f = Fahrt(Teststrecken.runde(), modus = PacingMode.PLAN)
        f.engine.prepareForRideStart()
        f.fahre(90, 200.0)
        assertNull(f.out.live)
        assertEquals(111, f.out.targetWatts)
        assertTrue(f.meldungen.none { it is PacingEngine.AlertEvent.Live })
    }

    @Test
    fun `Farbe im Zeitfahren mit fuenf Prozent Spielraum in beide Richtungen`() {
        val f = Fahrt(Teststrecken.berg())
        f.engine.prepareForRideStart()
        fun farbeBei(faktor: Double): TargetStatusColor {
            repeat(120) { f.tick(faktor * (f.engineTarget() ?: 245), tempo = 4.3) }
            return f.out.color
        }
        assertEquals(TargetStatusColor.GREEN, farbeBei(1.03))
        assertEquals(TargetStatusColor.RED, farbeBei(1.09))
        assertEquals(TargetStatusColor.GREEN, farbeBei(0.97))
        assertEquals(TargetStatusColor.YELLOW, farbeBei(0.88))
    }

    @Test
    fun `Vom Start an gruen, wer nach Vorgabe faehrt`() {
        val f = Fahrt(Teststrecken.berg())
        f.engine.prepareForRideStart()
        val farben = (1..90).map { f.tick(f.engineTarget()?.toDouble() ?: 245.0, tempo = 4.3).color }
        assertTrue("nie zu wenig, nie zu viel: $farben", farben.all { it == TargetStatusColor.GRAY || it == TargetStatusColor.GREEN })
        assertTrue("nach einer Viertelminute steht die Farbe", farben.drop(15).all { it == TargetStatusColor.GREEN })
    }

    @Test
    fun `Zu schneller Start ist nach einer Viertelminute rot`() {
        val f = Fahrt(Teststrecken.berg())
        f.engine.prepareForRideStart()
        f.fahre(15, 340.0, tempo = 4.3)
        assertEquals(TargetStatusColor.RED, f.out.color)
        f.fahre(12, 235.0, tempo = 4.3)
        assertEquals("nach dem Rausnehmen ist gleich wieder grün", TargetStatusColor.GREEN, f.out.color)
    }

    @Test
    fun `Am Fuss des Anstiegs stimmt der Spielraum nach wenigen Sekunden`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        val fuss = f.strecke.climbs.first().start
        while (f.meter < fuss) f.tick(150.0, tempo = 10.0)
        f.fahre(20, 230.0, tempo = 5.0)
        assertTrue(f.out.live!!.toTop)
        assertEquals("von den 150 W davor ist kaum noch etwas drin", 230.0, f.out.live!!.smoothedWatts!!, 5.0)
    }

    @Test
    fun `Ein kurzer Antritt im Flachen wird nicht rot`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(120, 190.0)
        val farben = (1..8).map { f.tick(420.0).color } + (1..20).map { f.tick(190.0).color }
        assertTrue("$farben", farben.all { it == TargetStatusColor.GREEN })
    }

    @Test
    fun `Nach langem Ausfall des Leistungsmessers zaehlt der alte Schnitt nicht mehr`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(120, 320.0)
        repeat(40) { f.tick(null) }
        f.fahre(14, 180.0)
        assertEquals(180.0, f.out.live!!.smoothedWatts!!, 1.0)
    }

    private fun Fahrt.engineTarget(): Int? = if (runCatching { out }.isSuccess) out.targetWatts else null

    @Test
    fun `Im Rennen ist weniger nie falsch`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(120, 90.0)
        assertEquals(LiveStyle.RACE, f.out.live!!.style)
        assertEquals(TargetStatusColor.GREEN, f.out.color)
        f.fahre(90, 330.0)
        assertEquals(TargetStatusColor.RED, f.out.color)
    }

    @Test
    fun `In der letzten Minute wird es nicht mehr rot`() {
        val f = Fahrt(Teststrecken.berg())
        f.engine.prepareForRideStart()
        while (f.meter < 9_300) f.tick(243.0, tempo = 4.2)
        assertTrue(f.out.live!!.allOut)
        f.fahre(45, 330.0, tempo = 5.0)
        assertEquals(TargetStatusColor.GREEN, f.out.color)
    }

    @Test
    fun `Ausfall des Leistungsmessers wird grau, die Vorgabe bleibt`() {
        val f = Fahrt(Teststrecken.berg())
        f.engine.prepareForRideStart()
        f.fahre(120, 245.0, tempo = 4.3)
        val vorher = f.out.wPrimePercent!!
        repeat(60) { f.tick(null, tempo = 4.3) }
        assertEquals(TargetStatusColor.GRAY, f.out.color)
        assertNotNull(f.out.targetWatts)
        assertTrue(f.out.wPrimeSignalMissing)
        assertEquals("ohne Wert wird nicht geraten", vorher, f.out.wPrimePercent!!, 1.5)
    }

    @Test
    fun `Umleitung und Wiedereinstieg`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(600, 200.0)
        repeat(240) { f.tick(200.0, umweg = 250.0) }
        assertEquals(LiveOutput.Status.READY, f.out.live!!.status)
        assertNotNull(f.out.targetWatts)
        f.fahre(120, 200.0)
        assertNotNull(f.out.targetWatts)
        assertTrue(f.out.progress.source == ProgressSource.ROUTE)
    }

    @Test
    fun `Route rueckwaerts oder ohne Route gibt keine Vorgabe`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        repeat(60) { f.tick(200.0, rueckwaerts = true) }
        assertEquals(LiveOutput.Status.NO_ROUTE, f.out.live!!.status)
        assertNull(f.out.targetWatts)
        assertEquals(TargetStatusColor.GRAY, f.out.color)
        assertNotNull("die Reserve läuft weiter", f.out.wPrimePercent)

        val ohne = Fahrt(Teststrecken.runde())
        ohne.engine.prepareForRideStart()
        repeat(60) { ohne.tick(200.0, route = false) }
        assertEquals(LiveOutput.Status.NO_ROUTE, ohne.out.live!!.status)
    }

    @Test
    fun `Wechsel des Modus unterwegs`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(120, 200.0)
        val automatisch = f.out.targetWatts!!
        f.modus = PacingMode.PLAN
        f.fahre(5, 200.0)
        assertEquals(111, f.out.targetWatts)
        f.modus = PacingMode.TIME_TRIAL
        f.fahre(5, 200.0)
        assertEquals(LiveStyle.TIME_TRIAL, f.out.live!!.style)
        assertTrue("${f.out.targetWatts} W nach $automatisch W", f.out.targetWatts!! > 180)
    }

    /** Einrollen, 150 s über CP, erholen, dazwischen in einem anderen Modus. */
    private fun reserveNachAbstecher(modus: PacingMode, abstecher: PacingMode, absturz: Boolean = false): Double {
        val f = Fahrt(Teststrecken.runde(), modus = modus)
        f.engine.prepareForRideStart()
        f.fahre(60, 200.0)
        f.modus = abstecher
        f.fahre(150, 330.0)
        if (absturz) {
            val stand = RideSnapshotJson.fromJson(RideSnapshotJson.toJson(f.sichere()))!!
            f.engine = PacingEngine()
            f.engine.prepareForRideStart(stand, f.millis, WANDUHR + f.millis)
        }
        f.fahre(200, 120.0)
        f.modus = modus
        f.fahre(5, 200.0)
        return f.out.wPrimePercent!!
    }

    @Test
    fun `Reserve stimmt auch nach einem Abstecher in den anderen Modus`() {
        for ((modus, anderer) in listOf(PacingMode.AUTO to PacingMode.PLAN, PacingMode.PLAN to PacingMode.AUTO)) {
            val ohne = reserveNachAbstecher(modus, modus)
            assertTrue("$modus: $ohne %", ohne in 40.0..97.0)
            assertEquals("$modus nach $anderer", ohne, reserveNachAbstecher(modus, anderer), 1.0)
            assertEquals("$modus nach Absturz in $anderer", ohne, reserveNachAbstecher(modus, anderer, absturz = true), 2.5)
        }
    }

    @Test
    fun `Im festen Plan ruehrt die Live-Rechnung den Vorrat nicht an`() {
        val f = Fahrt(Teststrecken.runde(), modus = PacingMode.PLAN)
        f.engine.prepareForRideStart()
        f.fahre(2_000, 200.0)
        assertNull(f.sichere().live!!.fuel)
        assertNull(f.out.live)
        assertTrue(f.meldungen.none { it is PacingEngine.AlertEvent.Live })
    }

    @Test
    fun `Wer von 1_1 nur einen Plan mitbringt, behaelt ihn`() {
        assertEquals(PacingMode.PLAN, PacingMode.initial(hasPower = false, hasPlan = true))
        assertEquals(PacingMode.AUTO, PacingMode.initial(hasPower = true, hasPlan = true))
        assertEquals(PacingMode.AUTO, PacingMode.initial(hasPower = true, hasPlan = false))
        assertEquals(PacingMode.AUTO, PacingMode.initial(hasPower = false, hasPlan = false))
    }

    @Test
    fun `Neustart des Karoo setzt Reserve und Meldungen fort`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        f.fahre(1_500, 215.0)
        f.fahre(120, 380.0)
        val reserve = f.out.wPrimePercent!!
        val vorgabe = f.out.targetWatts!!
        val gemeldet = f.meldungen.size
        val gesichert = RideSnapshotJson.fromJson(RideSnapshotJson.toJson(f.sichere()))!!

        f.engine = PacingEngine()
        f.engine.prepareForRideStart(gesichert, f.millis, WANDUHR + f.millis)
        f.fahre(30, 215.0)
        assertTrue("vorher $reserve %, nachher ${f.out.wPrimePercent} %", f.out.wPrimePercent!! in reserve - 3..reserve + 12)
        assertEquals(vorgabe.toDouble(), f.out.targetWatts!!.toDouble(), 6.0)
        assertEquals("nichts doppelt: ${f.meldungen.drop(gemeldet)}", gemeldet, f.meldungen.size)
    }

    @Test
    fun `Meldungen kommen nacheinander und Gels ein zweites Mal`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        val zeiten = mutableListOf<Long>()
        while (f.meter < 40_000) {
            val anstieg = f.strecke.climbs.any { f.meter in it.start..it.end }
            f.tick(if (anstieg) 235.0 else 200.0, tempo = if (anstieg) 5.0 else 10.0)
            if (f.out.dueAlert != null) zeiten += f.millis
        }
        assertTrue(zeiten.zipWithNext { a, b -> b - a }.all { it >= PacingEngine.LIVE_ALERT_SECONDS * 1_000L })

        val live = f.meldungen.filterIsInstance<PacingEngine.AlertEvent.Live>()
        val gels = live.filter { (it.event as? LiveEvent.Fuel)?.event?.gel == true }
        assertEquals("jedes Gel zweimal", gels.count { !it.repeat }, gels.count { it.repeat })
        assertTrue(gels.isNotEmpty())
        assertEquals(1, live.count { it.event is LiveEvent.ClimbAhead })
        assertTrue(live.count { (it.event as? LiveEvent.Fuel)?.event?.drink == true } >= 2)
    }

    @Test
    fun `Faelliges Gel steht auch im Zielfeld`() {
        val f = Fahrt(Teststrecken.runde())
        f.engine.prepareForRideStart()
        var offen: PacingEngine.OpenReminder? = null
        while (offen?.gel == null && f.meter < 60_000) offen = f.tick(205.0, tempo = 9.0).openReminder
        assertEquals(GelType.NORMAL, offen!!.gel)
        f.fahre(200, 205.0, tempo = 9.0)
        assertNull(f.out.openReminder?.gel)
    }

    @Test
    fun `Reservewarnung laesst sich abschalten`() {
        fun warnungen(an: Boolean): Int {
            val f = Fahrt(Teststrecken.runde(), athlet = athlet.copy(alertsEnabled = an))
            f.engine.prepareForRideStart()
            f.fahre(150, 400.0)
            f.fahre(60, 240.0)
            return f.meldungen.count { (it as? PacingEngine.AlertEvent.Live)?.event is LiveEvent.ReserveLow }
        }
        assertEquals(1, warnungen(an = true))
        assertEquals(0, warnungen(an = false))
    }

    companion object {
        private const val WANDUHR = 1_790_000_000_000L
    }
}
