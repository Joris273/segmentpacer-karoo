package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import io.hammerhead.rollingpower.model.TargetStatusColor
import io.hammerhead.rollingpower.model.WPrimeModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-End-Szenariotests für [PacingEngine] über vollständige Fahrten, Pausen,
 * Off-Route/GPS-Sprünge, Athleten-Änderungen und Fahrtgrenzen hinweg.
 */
class PacingEngineTest {

    private val segments = listOf(
        PacingSegment(id = "s1", startKm = 0.0, endKm = 10.0, targetWatts = 250, wPrimeFloorPercent = 50),
        PacingSegment(id = "s2", startKm = 10.0, endKm = 20.0, targetWatts = 300, wPrimeFloorPercent = 30)
    )

    private val baseSettings = AppSettings(
        rollingWindowSeconds = 60,
        referenceMetric = ReferenceMetric.ROLLING_POWER,
        distanceBasis = DistanceBasis.ROUTE_DISTANCE,
        upperToleranceWatts = 10,
        lowerToleranceWatts = 10,
        debounceSeconds = 2,
        segments = segments,
        hydration = HydrationSettings(enabled = true, intervalMinutes = 15, alertSeconds = 10, soundEnabled = true),
        nutrition = NutritionSettings(
            enabled = true,
            alertSeconds = 15,
            soundEnabled = true,
            points = listOf(
                NutritionPoint(id = "g1", atKm = 5.0, type = GelType.NORMAL),
                NutritionPoint(id = "g2", atKm = 15.0, type = GelType.CAFFEINE)
            )
        )
    )

    private val athlete = AthleteSettings(
        criticalPowerWatts = 280,
        wPrimeJoule = 20_000,
        model = WPrimeModel.BARTRAM,
        alertsEnabled = true,
        soundEnabled = true
    )

    private val routeMeters = 20_000.0

    private fun navAt(km: Double, rejoin: Double? = null, reversed: Boolean = false) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = routeMeters,
        rejoinDistanceMeters = rejoin,
        distanceToDestinationMeters = if (rejoin == null) routeMeters - km * 1000.0 else null,
        reversed = reversed
    )

    private fun step(
        engine: PacingEngine,
        nowMillis: Long,
        power: Double?,
        km: Double,
        rideMeters: Double = km * 1000.0,
        rideActive: Boolean = true,
        ridePaused: Boolean = false,
        rejoin: Double? = null,
        settings: AppSettings = baseSettings,
        ath: AthleteSettings = athlete,
        reversed: Boolean = false,
        rideTimeRaw: Double? = null,
        totalSeconds: Long? = null,
        gelRepeat: Boolean = true
    ): PacingEngine.TickOutput {
        if (power != null) {
            engine.onPowerSample(power, alive = true, atMillis = nowMillis)
            engine.onSmoothed3sSample(power, alive = true, atMillis = nowMillis)
        }
        if (rideTimeRaw != null) engine.onRideTimeSample(rideTimeRaw, alive = true)
        return engine.tick(
            PacingEngine.TickInput(
                nowMillis = nowMillis,
                settings = settings,
                athlete = ath,
                rideActive = rideActive,
                ridePaused = ridePaused,
                autoPaused = false,
                nav = navAt(km, rejoin, reversed),
                rideDistanceMeters = rideMeters,
                distanceReceived = rideActive,
                wallMillis = WALL_OFFSET + nowMillis,
                totalTimeSeconds = totalSeconds,
                gelRepeatEnabled = gelRepeat
            )
        )
    }

    @Test
    fun `Idle mit 0 W vergiftet weder Rolling-Schnitt noch W-Prime-Bilanz der folgenden Fahrt`() {
        val engine = PacingEngine()
        var now = 1_000L

        // 2 Minuten im Idle am Start mit 0 W (Powermeter wach)
        repeat(120) {
            val out = step(engine, now, power = 0.0, km = 0.0, rideActive = false)
            assertNull(out.rollingAverage)
            assertEquals(100.0, out.wPrimePercent!!, 1e-6)
            assertEquals(TargetStatusColor.GRAY, out.color)
            now += 1_000L
        }

        // Fahrt beginnt mit konstanten 255 W -> sofort sauberer Schnitt von 255 W (keine 0-W-Altlast)
        engine.prepareForRideStart()
        var last: PacingEngine.TickOutput? = null
        repeat(20) { i ->
            last = step(engine, now, power = 255.0, km = i * 0.01, rideActive = true)
            now += 1_000L
        }
        assertEquals(255.0, last!!.rollingAverage!!, 1e-6)
        assertEquals(TargetStatusColor.GREEN, last!!.color)
        assertEquals(100.0, last!!.wPrimePercent!!, 1e-6)
    }

    @Test
    fun `Vollstaendiges Rennszenario mit 1-Tick-GPS-Sprung, CP-Absenkung, Pause und zweiter Fahrt`() {
        val engine = PacingEngine()
        var now = 10_000L
        var km = 0.0
        var rideMeters = 0.0

        // 1) Einrollen und Bestätigen auf der Route bei 250 W (grün)
        repeat(20) {
            km += 0.01
            rideMeters += 10.0
            step(engine, now, power = 250.0, km = km, rideMeters = rideMeters)
            now += 1_000L
        }
        assertEquals(0, engine.nutritionScheduler.firedCount)

        // 2) 1-Tick-GPS-Sprung auf km 18 (Out-and-Back-Fehlmapping) -> darf KEIN Gel bei km 5/15 auslösen!
        val glitch = step(engine, now, power = 250.0, km = 18.0, rideMeters = rideMeters + 10.0)
        assertEquals(ProgressSource.ROUTE_FROZEN, glitch.progress.source)
        assertFalse(glitch.progress.settled)
        assertNull(glitch.dueAlert)
        assertEquals(0, engine.nutritionScheduler.firedCount)
        now += 1_000L

        // Zurück auf echtem Kurs: läuft ungestört weiter
        km += 0.02
        rideMeters += 20.0
        val back = step(engine, now, power = 250.0, km = km, rideMeters = rideMeters)
        assertEquals(ProgressSource.ROUTE, back.progress.source)
        assertTrue(back.progress.settled)
        now += 1_000L

        // 3) CP mitten in der Fahrt im BARTRAM-Modell absenken (Audit C1) -> kein NaN!
        val loweredCp = athlete.copy(criticalPowerWatts = 230)
        var afterDrop: PacingEngine.TickOutput? = null
        repeat(30) {
            km += 0.01
            rideMeters += 10.0
            afterDrop = step(
                engine, now, power = 250.0, km = km, rideMeters = rideMeters, ath = loweredCp
            )
            now += 1_000L
        }
        assertTrue(afterDrop!!.wPrimePercent!!.isFinite())
        assertTrue(afterDrop!!.wPrimeJoule!!.isFinite())
        assertTrue(afterDrop!!.wPrimePercent!! < 100.0)

        // 4) Kurze Pause (60 s): Rolling-Fenster überlebt, kein Restart
        var lastPaused: PacingEngine.TickOutput? = null
        repeat(60) {
            val pausedOut = step(
                engine, now, power = null, km = km, rideMeters = rideMeters, ridePaused = true
            )
            assertEquals(TargetStatusColor.GRAY, pausedOut.candidateColor)
            lastPaused = pausedOut
            now += 1_000L
        }
        assertEquals(TargetStatusColor.GRAY, lastPaused!!.color)
        val resumedShort = step(engine, now, power = 250.0, km = km, rideMeters = rideMeters)
        assertFalse(resumedShort.windowRestarted)
        assertTrue(resumedShort.rollingSampleCount > 10)
        now += 1_000L

        // 5) Lange Pause (130 s): Rolling-Fenster startet neu
        repeat(130) {
            step(engine, now, power = null, km = km, rideMeters = rideMeters, ridePaused = true)
            now += 1_000L
        }
        val resumedLong = step(engine, now, power = 250.0, km = km, rideMeters = rideMeters)
        assertTrue(resumedLong.windowRestarted)
        assertEquals(1, resumedLong.rollingSampleCount)
        now += 1_000L

        // 6) Fahrt endet -> Reset -> Zweite Fahrt startet komplett sauber bei 0
        engine.reset()
        engine.prepareForRideStart()
        val ride2 = step(engine, now, power = 240.0, km = 0.0, rideMeters = 0.0)
        assertEquals(0L, ride2.rideTimeSeconds)
        assertEquals(0, ride2.nutritionFired)
        assertEquals(100.0, ride2.wPrimePercent!!, 1e-6)
    }

    @Test
    fun `gleichzeitige W-Prime-, Trink- und Gel-Meldungen werden priorisiert und zeitlich entzerrt`() {
        val engine = PacingEngine()
        // W′ kurz über der 50 %-Grenze vorladen, damit beim Überschreiten der Grenze + km 5 + 15 min
        // alle drei Alarme im selben Tick fällig werden.
        engine.wPrime.restore(WPrimeBalance.State(10_010.0, 20_000.0))
        // Route bei km 4,99 verankern (Tick 1 initialisiert lastTickMillis -> ownMillis = 0)
        var now = 1_000L
        repeat(3) {
            step(engine, now, power = 280.0, km = 4.99, rideMeters = 4_990.0)
            now += 1_000L
        }
        // 897 weitere Ticks bei 280 W (genau CP -> W′ bleibt 10 010 J) -> ownMillis = 899 s.
        repeat(897) {
            step(engine, now, power = 280.0, km = 4.99, rideMeters = 4_990.0)
            now += 1_000L
        }

        // Kritischer Tick bei exakt 900 s (15 min), km 5,02 (Gel g1), 500 W -> W′ fällt unter 50 %!
        val t0 = step(engine, now, power = 500.0, km = 5.02, rideMeters = 5_020.0)
        assertEquals(900L, t0.rideTimeSeconds)
        assertTrue("W′ hat höchste Priorität", t0.dueAlert is PacingEngine.AlertEvent.WPrimeLow)
        assertEquals(2, engine.alertQueue.pendingCount)

        // Der Karoo verwirft, was während einer sichtbaren Meldung eintrifft: Die nächste kommt
        // erst, wenn die W′-Warnung (10 s) samt 1,5 s Reserve weg ist — das Gel vor dem Trinken.
        fun naechsteMeldung(): Pair<Int, PacingEngine.AlertEvent?> {
            for (sekunde in 1..60) {
                now += 1_000L
                step(engine, now, power = 250.0, km = 5.03).dueAlert?.let { return sekunde to it }
            }
            return 0 to null
        }
        val (nachWPrime, gel) = naechsteMeldung()
        assertEquals(12, nachWPrime)
        assertTrue(gel is PacingEngine.AlertEvent.Nutrition)
        val (nachGel, trinken) = naechsteMeldung()
        assertEquals("15 s Gel-Anzeige + Reserve", 17, nachGel)
        assertTrue(trinken is PacingEngine.AlertEvent.Hydration)
        assertEquals(0, engine.alertQueue.pendingCount)
    }

    @Test
    fun `SEGMENT_ROLLING braucht 5 s Anlaufphase fuer Farbe und liefert Segment Power sofort`() {
        val engine = PacingEngine()
        val segSettings = baseSettings.copy(
            referenceMetric = ReferenceMetric.SEGMENT_ROLLING,
            debounceSeconds = 0
        )
        var now = 1_000L

        // 4 Ticks bei 250 W: segmentAverage ist schon da (für Segment Power Feld), Farbe wartet noch.
        repeat(4) { i ->
            val out = step(engine, now, power = 250.0, km = i * 0.01, settings = segSettings)
            assertEquals(250.0, out.segmentAverage!!, 1e-6)
            assertNull(out.referencePower)
            assertEquals(TargetStatusColor.GRAY, out.color)
            now += 1_000L
        }

        // 5. Tick: Anlaufphase erreicht -> Farbe wird grün!
        val fifth = step(engine, now, power = 250.0, km = 0.05, settings = segSettings)
        assertEquals(250.0, fifth.referencePower!!, 1e-6)
        assertEquals(TargetStatusColor.GREEN, fifth.color)
    }

    // ------------------------------------------------------------------
    // Sensorausfall
    // ------------------------------------------------------------------

    @Test
    fun `Leistungsmesser faellt aus - grau und ohne Wert statt minutenlang gruen`() {
        val engine = PacingEngine()
        var now = 1_000L
        repeat(60) {
            step(engine, now, power = 250.0, km = 0.5)
            now += 1_000L
        }
        assertEquals(TargetStatusColor.GREEN, engine.colorMachine.color)

        // Der Karoo meldet „Searching“. Die ersten Sekunden überbrückt der Schnitt.
        engine.onPowerSample(null, alive = false, atMillis = now)
        engine.onSmoothed3sSample(null, alive = false, atMillis = now)
        val kurz = step(engine, now, power = null, km = 0.5)
        assertFalse(kurz.powerMissing)
        assertEquals(TargetStatusColor.GREEN, kurz.color)

        now += 9_000L
        val ausgefallen = step(engine, now, power = null, km = 0.5)
        assertTrue(ausgefallen.powerMissing)
        assertTrue(ausgefallen.wPrimeSignalMissing)
        assertNull(ausgefallen.referencePower)
        assertEquals(TargetStatusColor.GRAY, ausgefallen.color)
        assertEquals("Zielwatt bleiben stehen", 250, ausgefallen.targetWatts)

        now += 1_000L
        val zurueck = step(engine, now, power = 250.0, km = 0.5)
        assertFalse(zurueck.powerMissing)
        assertNotNull(zurueck.referencePower)
    }

    @Test
    fun `in der Pause gilt der Leistungsmesser nicht als ausgefallen`() {
        val engine = PacingEngine()
        var now = 1_000L
        repeat(20) {
            step(engine, now, power = 250.0, km = 0.5)
            now += 1_000L
        }
        now += 60_000L
        assertFalse(step(engine, now, power = null, km = 0.5, ridePaused = true).powerMissing)
    }

    // ------------------------------------------------------------------
    // Gel-Erinnerungen
    // ------------------------------------------------------------------

    private val nurGels = baseSettings.copy(hydration = HydrationSettings(enabled = false))

    /** Fährt mit 10 m/s bis [bisKm] und sammelt, was an Meldungen kommt. */
    private fun fahre(
        engine: PacingEngine,
        ab: Long,
        vonKm: Double,
        bisKm: Double,
        gelRepeat: Boolean = true,
        reversed: Boolean = false
    ): List<Pair<Long, PacingEngine.AlertEvent>> {
        val meldungen = mutableListOf<Pair<Long, PacingEngine.AlertEvent>>()
        var now = ab
        var km = vonKm
        while (km < bisKm) {
            step(
                engine, now, power = 200.0, km = km, settings = nurGels,
                gelRepeat = gelRepeat, reversed = reversed
            ).dueAlert?.let { meldungen += now to it }
            now += 1_000L
            km += 0.01
        }
        return meldungen
    }

    @Test
    fun `an ein Gel wird genau einmal erneut erinnert`() {
        val meldungen = fahre(PacingEngine(), ab = 1_000L, vonKm = 4.9, bisKm = 8.0)
        val gels = meldungen.map { it.second as PacingEngine.AlertEvent.Nutrition }
        assertEquals(listOf(false, true), gels.map { it.repeat })
        assertEquals(setOf("g1"), gels.map { it.trigger.point.id }.toSet())
        assertEquals(PacingEngine.GEL_REPEAT_AFTER_MS, meldungen[1].first - meldungen[0].first)
    }

    @Test
    fun `die zweite Erinnerung laesst sich abschalten`() {
        val meldungen = fahre(PacingEngine(), ab = 1_000L, vonKm = 4.9, bisKm = 8.0, gelRepeat = false)
        assertEquals(1, meldungen.size)
    }

    @Test
    fun `nach einer langen Pause kommt keine ueberholte Wiederholung`() {
        val engine = PacingEngine()
        assertEquals(1, fahre(engine, ab = 1_000L, vonKm = 4.9, bisKm = 5.1).size)
        assertTrue(fahre(engine, ab = 1_000_000L, vonKm = 5.1, bisKm = 6.5).isEmpty())
    }

    @Test
    fun `faelliges Gel steht zwei Minuten lang in der Zielkachel`() {
        val engine = PacingEngine()
        fahre(engine, ab = 1_000L, vonKm = 4.9, bisKm = 4.99)
        var now = 20_000L
        val faellig = step(engine, now, power = 200.0, km = 5.01, settings = nurGels)
        assertEquals(PacingEngine.OpenReminder(GelType.NORMAL, drink = false), faellig.openReminder)

        now += PacingEngine.GEL_OPEN_MS - 1_000L
        assertNotNull(step(engine, now, power = 200.0, km = 5.02, settings = nurGels).openReminder)
        now += 1_000L
        assertNull(step(engine, now, power = 200.0, km = 5.03, settings = nurGels).openReminder)
    }

    @Test
    fun `nicht zugestellte Meldung kommt im naechsten Tick erneut`() {
        val engine = PacingEngine()
        fahre(engine, ab = 1_000L, vonKm = 4.9, bisKm = 4.99)
        val erste = step(engine, 20_000L, power = 200.0, km = 5.01, settings = nurGels).dueAlert
        assertNotNull(erste)
        engine.onAlertDispatchFailed()
        assertEquals(erste, step(engine, 21_000L, power = 200.0, km = 5.02, settings = nurGels).dueAlert)
        assertNull(step(engine, 22_000L, power = 200.0, km = 5.03, settings = nurGels).dueAlert)
    }

    @Test
    fun `auf der rueckwaerts gefahrenen Route kommt kein Gel`() {
        val meldungen = fahre(PacingEngine(), ab = 1_000L, vonKm = 4.9, bisKm = 16.0, reversed = true)
        assertTrue(meldungen.isEmpty())
    }

    // ------------------------------------------------------------------
    // Neustart mitten in der Fahrt
    // ------------------------------------------------------------------

    /** Zwei Stunden gefahren, zwei von zwei Gels weg, W′ bei 60 %: So stand es vor dem Absturz. */
    private fun standVorAbsturz(ended: Boolean = false) = RideSnapshot(
        savedAtWallMillis = WALL_OFFSET + 7_200_000L,
        rideTimeSeconds = 7_200L,
        rideMeters = 16_000.0,
        rideStartWallMillis = WALL_OFFSET - 300_000L,
        ended = ended,
        wPrime = WPrimeBalance.State(12_000.0, 20_000.0),
        route = RouteProgressTracker.State(16.0, 16_000.0, routeMeters, null, 0.0, 0.0),
        nutrition = NutritionScheduler.State(
            records = mapOf(
                "g1" to NutritionScheduler.Record(NutritionScheduler.Outcome.REPORTED, 5_000.0),
                "g2" to NutritionScheduler.Record(NutritionScheduler.Outcome.REPORTED, 15_000.0)
            ),
            knownIds = setOf("g1", "g2"),
            lastKm = 16.0
        ),
        hydrationIndex = 8L,
        hydrationIntervalMinutes = 15,
        segmentPin = null,
        wPrimeAlarm = WPrimeAlarm.State("s2", null)
    )

    @Test
    fun `nach einem Neustart geht dieselbe Fahrt mit altem Stand weiter`() {
        val engine = PacingEngine()
        var now = 7_260_000L
        engine.prepareForRideStart(standVorAbsturz(), nowMillis = now, wallMillis = WALL_OFFSET + now)

        fun tick(sekunde: Int) = step(
            engine, now, power = 280.0, km = 16.2 + sekunde * 0.01,
            rideTimeRaw = (7_260 + sekunde) * 1000.0, totalSeconds = 7_560L + sekunde
        ).also { now += 1_000L }

        // Solange nicht feststeht, welche Fahrt läuft: keine Meldung, keine Zahl, nichts sichern.
        val warten = tick(0)
        assertEquals(RideResume.Decision.WAIT, warten.resume)
        assertNull(warten.wPrimePercent)
        assertNull(warten.dueAlert)
        tick(1)

        val weiter = tick(2)
        assertEquals(RideResume.Decision.RESUME, weiter.resume)
        assertEquals("W′ steht wie vor dem Absturz", 60.0, weiter.wPrimePercent!!, 0.01)
        assertEquals(2, weiter.nutritionFired)
        assertEquals(7_262L, weiter.rideTimeSeconds)
        assertEquals("bis zur Bestätigung gilt der gesicherte km", 16.0, weiter.progress.km, 1e-9)
        assertEquals("s2", weiter.activeSegment?.id)

        val danach = (3..122).map { tick(it) }
        assertTrue(danach.all { it.dueAlert == null })
        assertEquals(ProgressSource.ROUTE, danach.last().progress.source)
        assertEquals(17.42, danach.last().progress.km, 0.001)
    }

    @Test
    fun `beim Neustart ueberrolltes Gel kommt gleich nach der Fortsetzung`() {
        // Stand bei km 4,8. Eine Minute später ist der Karoo wieder da und der Fahrer bei km 5,4,
        // hinter dem Gel. Der Tacho hat die Lücke nicht gezählt.
        val engine = PacingEngine()
        val stand = standVorAbsturz().copy(
            rideMeters = 4_800.0,
            route = RouteProgressTracker.State(4.8, 4_800.0, routeMeters, null, 0.0, 0.0),
            nutrition = NutritionScheduler.State(emptyMap(), setOf("g1", "g2"), 4.8)
        )
        var now = 7_260_000L
        engine.prepareForRideStart(stand, nowMillis = now, wallMillis = WALL_OFFSET + now)
        val meldungen = (0..60).mapNotNull { i ->
            val out = step(
                engine, now, power = 200.0, km = 5.4 + i * 0.01, rideMeters = 4_800.0 + i * 10,
                settings = nurGels, rideTimeRaw = (7_200 + i) * 1000.0, totalSeconds = 7_560L + i
            )
            now += 1_000L
            out.dueAlert?.let { i to (it as PacingEngine.AlertEvent.Nutrition).trigger.point.id }
        }
        assertEquals("nur einmal", listOf("g1"), meldungen.map { it.second })
        assertTrue("nach wenigen Sekunden, war ${meldungen[0].first}", meldungen[0].first <= 5)
    }

    @Test
    fun `verliert der Karoo beim Neustart eine Minute, bleiben Kilometer und Trink-Takt stehen`() {
        // Gesichert bei 7200 s und 16,0 km, davon 400 m seit dem letzten Ansatz. Eben kam die
        // achte Trink-Erinnerung. Der Karoo setzt 55 s und 600 m früher wieder auf.
        val engine = PacingEngine()
        val stand = standVorAbsturz().copy(
            route = RouteProgressTracker.State(15.6, 15_600.0, routeMeters, null, 0.0, 0.0)
        )
        var now = 7_260_000L
        engine.prepareForRideStart(stand, nowMillis = now, wallMillis = WALL_OFFSET + now)
        val ticks = (0..90).map { i ->
            step(
                engine, now, power = 200.0, km = 0.0, rideMeters = 15_400.0 + i, rejoin = 500.0,
                rideTimeRaw = (7_145 + i) * 1000.0, totalSeconds = 7_560L + i
            ).also { now += 1_000L }
        }
        assertEquals("der Stand von vor dem Neustart", 16.0, ticks[2].progress.km, 0.01)
        assertEquals(16.09, ticks.last().progress.km, 0.01)
        assertTrue("7200 s kommen ein zweites Mal", ticks.any { it.rideTimeSeconds == 7_200L })
        assertTrue("keine Meldung doppelt", ticks.all { it.dueAlert == null })
    }

    @Test
    fun `nach Tunnel und Neustart zaehlt die selbst gemessene Strecke weiter`() {
        val engine = PacingEngine()
        var now = 7_260_000L
        // 780 m Tunnel, danach bei km 16,78 wieder angesetzt. Der Karoo kennt den Tunnel nicht.
        val stand = standVorAbsturz().copy(
            bridgedMeters = 780.0,
            route = RouteProgressTracker.State(16.78, 16_780.0, routeMeters, null, 0.0, 0.0)
        )
        engine.prepareForRideStart(stand, nowMillis = now, wallMillis = WALL_OFFSET + now)

        var last: PacingEngine.TickOutput? = null
        repeat(5) { i ->
            last = step(
                engine, now, power = 200.0, km = 0.0, rideMeters = 16_500.0, rejoin = 500.0,
                rideTimeRaw = (7_260 + i) * 1000.0, totalSeconds = 7_560L + i
            )
            now += 1_000L
        }
        assertEquals(780.0, last!!.bridgedMeters, 1e-9)
        assertEquals("500 m seit dem letzten Ansatz", 17.28, last!!.progress.km, 1e-6)
    }

    @Test
    fun `eine neue Fahrt beginnt trotz gesichertem Stand bei null`() {
        val engine = PacingEngine()
        var now = 9_000_000L
        engine.prepareForRideStart(standVorAbsturz(), nowMillis = now, wallMillis = WALL_OFFSET + now)
        var letzter: PacingEngine.TickOutput? = null
        repeat(3) { i ->
            letzter = step(engine, now, power = 100.0, km = 0.01, rideTimeRaw = i * 1000.0, totalSeconds = i.toLong())
            now += 1_000L
        }
        assertEquals(RideResume.Decision.NEW, letzter!!.resume)
        assertEquals(0, letzter!!.nutritionFired)
        assertEquals(100.0, letzter!!.wPrimePercent!!, 0.01)
    }

    @Test
    fun `solange die Fahrt nicht feststeht wird der alte Stand nicht ueberschrieben`() {
        val engine = PacingEngine()
        val now = 7_260_000L
        engine.prepareForRideStart(standVorAbsturz(), nowMillis = now, wallMillis = WALL_OFFSET + now)
        val input = PacingEngine.TickInput(
            nowMillis = now, settings = baseSettings, athlete = athlete,
            rideActive = true, ridePaused = false, autoPaused = false,
            nav = navAt(16.2), rideDistanceMeters = 16_200.0, distanceReceived = true,
            wallMillis = WALL_OFFSET + now
        )
        assertNull(engine.snapshot(input, 0L))

        engine.prepareForRideStart()
        val neu = engine.snapshot(input.copy(totalTimeSeconds = 60L), 55L)!!
        assertEquals(55L, neu.rideTimeSeconds)
        assertEquals(WALL_OFFSET + now - 60_000L, neu.rideStartWallMillis)
    }

    @Test
    fun `ein waehrend der Pruefung faelliges Gel kommt danach und nur einmal`() {
        val engine = PacingEngine()
        val settings = nurGels.copy(distanceBasis = DistanceBasis.RIDE_DISTANCE)
        val saved = standVorAbsturz().copy(
            rideMeters = 4_980.0,
            route = RouteProgressTracker.State(null, 0.0, null, null, 0.0, 0.0),
            nutrition = NutritionScheduler.State(emptyMap(), setOf("g1", "g2"), 4.98)
        )
        var now = 7_203_000L
        engine.prepareForRideStart(saved, nowMillis = now, wallMillis = WALL_OFFSET + now)
        val meldungen = (0..20).mapNotNull { i ->
            val out = step(
                engine, now, power = 200.0, km = 4.99 + i * 0.015, settings = settings,
                rideTimeRaw = (7_203 + i) * 1000.0, totalSeconds = 7_503L + i
            )
            now += 1_000L
            out.dueAlert?.let { i to out.resume }
        }
        assertEquals(listOf(2 to RideResume.Decision.RESUME), meldungen)
    }

    @Test
    fun `Fortsetzung ohne Fahrzeit vom Karoo loest keine falsche Trinkmeldung aus`() {
        val engine = PacingEngine()
        var now = 7_260_000L
        val saved = standVorAbsturz().copy(rideTimeSeconds = 950L, hydrationIndex = 1L)
        engine.prepareForRideStart(saved, nowMillis = now, wallMillis = WALL_OFFSET + now)
        repeat(60) {
            val out = step(engine, now, power = 200.0, km = 16.2)
            assertFalse("bei ${out.rideTimeSeconds} s", out.dueAlert is PacingEngine.AlertEvent.Hydration)
            if (out.resume == RideResume.Decision.RESUME) assertEquals(950L, out.rideTimeSeconds)
            now += 1_000L
        }
        // Der eigene Zähler läuft ab dem gesicherten Stand weiter.
        assertTrue(engine.rideTime.tick(now, true) in 990L..1_020L)
    }

    @Test
    fun `waehrend einer langen Unterbrechung hat sich W-Prime erholt`() {
        val engine = PacingEngine()
        val now = 7_200_000L + 1_800_000L
        engine.prepareForRideStart(standVorAbsturz(), nowMillis = now, wallMillis = WALL_OFFSET + now)
        var letzter: PacingEngine.TickOutput? = null
        repeat(3) { i ->
            letzter = step(
                engine, now + i * 1_000L, power = 280.0, km = 16.2,
                rideTimeRaw = (7_205 + i) * 1000.0, totalSeconds = 9_300L + i
            )
        }
        assertEquals(RideResume.Decision.RESUME, letzter!!.resume)
        assertTrue(letzter!!.wPrimePercent!! > 95.0)
    }

    private companion object {
        /** Wanduhr beim Nullpunkt der monotonen Testzeit. */
        const val WALL_OFFSET = 1_790_000_000_000L
    }
}
