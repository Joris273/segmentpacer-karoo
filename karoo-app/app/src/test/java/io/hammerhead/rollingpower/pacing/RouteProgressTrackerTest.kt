package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Die zentrale Anforderung: Nach einem Rerouting muss das Pacing für den Rest der Route
 * stimmen — auch wenn der Wiedereinstieg an einem anderen Punkt erfolgt als der Ausstieg.
 */
class RouteProgressTrackerTest {

    private val routeMeters = 100_000.0 // 100-km-Route

    private fun onRoute(distanceToDestination: Double) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = routeMeters,
        rejoinDistanceMeters = null,
        distanceToDestinationMeters = distanceToDestination
    )

    private fun offRoute(rejoin: Double, distanceToDestination: Double?) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = routeMeters,
        rejoinDistanceMeters = rejoin,
        distanceToDestinationMeters = distanceToDestination
    )

    /** Bringt den Tracker in einen bestätigten On-Route-Zustand bei [km]. */
    private fun RouteProgressTracker.settleAt(km: Double, ride: Double = 0.0): ProgressResult {
        var last: ProgressResult? = null
        repeat(RouteProgressTracker.DEFAULT_CONFIRM_TICKS) {
            last = update(onRoute(routeMeters - km * 1000.0), ride, preferRoute = true)
        }
        return last!!
    }

    @Test
    fun `ohne Route wird die Tour-Distanz gemeldet`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(
            NavSnapshot(false, null, null, null),
            rideDistanceMeters = 12_345.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.RIDE, result.source)
        assertEquals(12.345, result.km, 1e-9)
        assertFalse(result.offRoute)
    }

    @Test
    fun `Tour-Basis ignoriert die Route auch waehrend der Navigation`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(onRoute(50_000.0), 8_000.0, preferRoute = false)
        assertEquals(ProgressSource.RIDE, result.source)
        assertEquals(8.0, result.km, 1e-9)
    }

    @Test
    fun `ein einzelner Tick anchort noch nicht`() {
        val tracker = RouteProgressTracker()
        val first = tracker.update(onRoute(70_000.0), 1_000.0, preferRoute = true)
        // Noch unbestaetigt -> kein Anchor. Bei 1 km Tacho liegt das noch in der
        // Vorstartzone: gezeigt wird der Streckenbeginn, nicht die Tacho-Distanz.
        assertEquals(ProgressSource.ROUTE_PENDING, first.source)
        assertEquals(0.0, first.km, 1e-9)
        assertFalse(first.settled)
        assertFalse(first.reanchored)
    }

    @Test
    fun `nach drei plausiblen Ticks ist der Routenfortschritt bestaetigt`() {
        val tracker = RouteProgressTracker()
        val result = tracker.settleAt(30.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(30.0, result.km, 1e-6)
        assertTrue(result.reanchored) // erster Anchor ueberhaupt
    }

    @Test
    fun `Off-Route haelt den letzten bestaetigten Kilometer zunaechst`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)

        // Route verlassen, Tacho laeuft weiter
        val frozen = tracker.update(
            offRoute(rejoin = 250.0, distanceToDestination = 68_000.0),
            rideDistanceMeters = 30_250.0,
            preferRoute = true
        )
        assertTrue(frozen.offRoute)
        assertEquals(ProgressSource.ROUTE_FROZEN, frozen.source)
        assertEquals(30.0, frozen.km, 1e-6) // haelt, laeuft auf den ersten Metern NICHT mit
        assertFalse(frozen.settled)
    }

    @Test
    fun `nicht streamende Restdistanz friert ebenfalls ein statt auf Tour zu kippen`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 45_000.0) // 15 km Anreise auf dem Tacho

        // Genau der v1-Fehler: ein einzelner Nicht-Streaming-Tick liess die Segmentwahl
        // fuer eine Sekunde auf die Tour-Distanz springen und wieder zurueck.
        val frozen = tracker.update(
            NavSnapshot(true, routeMeters, null, null),
            rideDistanceMeters = 45_010.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.ROUTE_FROZEN, frozen.source)
        assertEquals(30.0, frozen.km, 1e-6)
        // Der Karoo sagt nur nichts — abgekommen ist der Fahrer deshalb nicht.
        assertFalse(frozen.offRoute)
    }

    @Test
    fun `Rejoin hinter dem Ausstiegspunkt anchort vorwaerts`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)
        tracker.update(offRoute(200.0, null), 31_000.0, preferRoute = true)

        // Abkuerzung: wieder auf der Route bei km 42
        val result = tracker.settleAt(42.0, ride = 36_000.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(42.0, result.km, 1e-6)
        assertTrue(result.reanchored)
        assertFalse(result.offRoute)
    }

    @Test
    fun `Rejoin vor dem Ausstiegspunkt anchort rueckwaerts`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)
        tracker.update(offRoute(400.0, null), 31_000.0, preferRoute = true)

        // Umweg zurueck: der Fahrer setzt bei km 24 wieder auf die Route auf.
        // Eine Vorwaerts-Monotonie wuerde hier falsch bei 30 km stehen bleiben und den
        // Rest der Route mit den falschen Zielwatt fahren.
        val result = tracker.settleAt(24.0, ride = 38_000.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(24.0, result.km, 1e-6)
        assertTrue(result.reanchored)
    }

    @Test
    fun `ein einzelner Ausreisser anchort nicht`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        tracker.update(offRoute(300.0, null), 30_100.0, preferRoute = true)

        // Ein einzelner plausibler Tick bei km 55 darf noch nichts verschieben.
        val single = tracker.update(
            onRoute(routeMeters - 55_000.0),
            rideDistanceMeters = 30_110.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.ROUTE_FROZEN, single.source)
        assertEquals(30.0, single.km, 1e-6)
        assertFalse(single.reanchored)
    }

    @Test
    fun `unplausible Restdistanz wird verworfen`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)

        // dtd groesser als die Routenlaenge ist unmoeglich.
        val result = tracker.update(
            onRoute(routeMeters + 5_000.0),
            rideDistanceMeters = 30_010.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.ROUTE_FROZEN, result.source)
        assertEquals(30.0, result.km, 1e-6)
        assertTrue(result.offRoute)
    }

    @Test
    fun `Routenwechsel erzwingt einen Neuaufsatz`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)

        val newRouteMeters = 85_000.0
        val changedTick = tracker.update(
            NavSnapshot(true, newRouteMeters, null, newRouteMeters - 30_000.0),
            rideDistanceMeters = 31_000.0,
            preferRoute = true
        )
        assertTrue(changedTick.routeChanged)
        // Bis zur Bestaetigung wird der letzte Wert GEHALTEN. Die fruehere Fassung
        // verwarf ihn und zeigte drei Ticks lang die Tacho-Distanz (hier 31 km).
        assertEquals(ProgressSource.ROUTE_FROZEN, changedTick.source)
        assertEquals(30.0, changedTick.km, 1e-6)

        // Nach der Bestaetigung steht der Fortschritt auf der NEUEN Route.
        var last = changedTick
        repeat(RouteProgressTracker.DEFAULT_CONFIRM_TICKS) {
            last = tracker.update(
                NavSnapshot(true, newRouteMeters, null, newRouteMeters - 30_000.0),
                rideDistanceMeters = 31_000.0,
                preferRoute = true
            )
        }
        assertEquals(ProgressSource.ROUTE, last.source)
        assertEquals(30.0, last.km, 1e-6)
    }

    @Test
    fun `kleine Aenderung der Routenlaenge ist kein Routenwechsel`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)
        val result = tracker.update(
            NavSnapshot(true, routeMeters + 20.0, null, routeMeters + 20.0 - 30_010.0),
            rideDistanceMeters = 30_010.0,
            preferRoute = true
        )
        assertFalse(result.routeChanged)
        assertEquals(ProgressSource.ROUTE, result.source)
    }

    @Test
    fun `an der Startlinie mit leicht zu grosser Restdistanz ist man auf der Route`() {
        // GPS-Streuung meldet vor dem ersten Meter eine Restdistanz knapp ueber der
        // Routenlaenge. Frueher galt das als off-route.
        val tracker = RouteProgressTracker()
        var result: ProgressResult? = null
        repeat(RouteProgressTracker.DEFAULT_CONFIRM_TICKS) {
            result = tracker.update(onRoute(routeMeters + 40.0), 0.0, preferRoute = true)
        }
        assertFalse(result!!.offRoute)
        assertEquals(ProgressSource.ROUTE, result!!.source)
        assertEquals(0.0, result!!.km, 1e-9)
    }

    @Test
    fun `Tour-Basis ist sofort settled`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(onRoute(50_000.0), 8_000.0, preferRoute = false)
        assertTrue(result.settled)
    }

    @Test
    fun `Routen-Basis ohne geladene Route faellt auf Tacho und ist settled`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(NavSnapshot(false, null, null, null), 8_000.0, true)
        assertEquals(ProgressSource.RIDE, result.source)
        assertTrue(result.settled)
    }

    @Test
    fun `warten auf die Route ist nicht settled`() {
        // Hier laeuft zwar Tacho-Distanz, sie ist aber nicht die gewollte Quelle —
        // Verpflegungspunkte duerfen darauf nicht abgehakt werden.
        val tracker = RouteProgressTracker()
        val first = tracker.update(onRoute(70_000.0), 40_000.0, preferRoute = true)
        assertEquals(ProgressSource.RIDE, first.source)
        assertFalse(first.settled)
    }

    @Test
    fun `bestaetigte Route ist settled, kurz gehalten nicht`() {
        val tracker = RouteProgressTracker()
        assertTrue(tracker.settleAt(30.0, ride = 30_000.0).settled)
        val frozen = tracker.update(offRoute(200.0, null), 30_200.0, preferRoute = true)
        assertFalse(frozen.settled)
    }

    @Test
    fun `Rueckwaerts-Route wird durchgereicht`() {
        val tracker = RouteProgressTracker()
        var result: ProgressResult? = null
        repeat(RouteProgressTracker.DEFAULT_CONFIRM_TICKS) {
            result = tracker.update(
                onRoute(70_000.0).copy(reversed = true),
                0.0,
                preferRoute = true
            )
        }
        assertTrue(result!!.reversed)
        assertEquals(30.0, result!!.km, 1e-6)
    }

    @Test
    fun `normaler Fortschritt gilt nicht als Re-Anchor`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)
        // 20 m weiter — typischer 1-Hz-Schritt
        val result = tracker.update(
            onRoute(routeMeters - 30_020.0),
            rideDistanceMeters = 30_020.0,
            preferRoute = true
        )
        assertFalse(result.reanchored)
        assertEquals(30.02, result.km, 1e-6)
    }

    @Test
    fun `Fortschritt wird auf die Routenlaenge gedeckelt`() {
        val tracker = RouteProgressTracker()
        val result = tracker.settleAt(0.0).let {
            // dtd = 0 -> exakt am Ziel. Mit gefahrener Strecke — ohne sie wäre das der
            // verworfene Sprung ans Ende (siehe Zeitfahren 26.09.).
            tracker.update(onRoute(0.0), routeMeters, preferRoute = true)
        }
        assertEquals(routeMeters / 1000.0, result.km, 1e-6)
    }

    // ------------------------------------------------------------------
    // Rundkurs: Start und Ziel liegen am selben Ort
    // ------------------------------------------------------------------

    private val loopMeters = 8_000.0

    private fun loop(distanceToDestination: Double) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = loopMeters,
        rejoinDistanceMeters = null,
        distanceToDestinationMeters = distanceToDestination
    )

    private fun RouteProgressTracker.ticks(
        nav: NavSnapshot,
        ride: Double,
        count: Int = RouteProgressTracker.DEFAULT_CONFIRM_TICKS
    ): ProgressResult {
        var last: ProgressResult? = null
        repeat(count) { last = update(nav, ride, preferRoute = true) }
        return last!!
    }

    @Test
    fun `am Start eines Rundkurses wird nicht das Streckenende angekoppelt`() {
        // Am Gerät beobachtet: 8-km-Rundkurs, Fahrer steht am Start — also auch am Ziel.
        // Der Karoo meldet Restdistanz 0, daraus wurde "km 8" und damit die Wattvorgabe des
        // LETZTEN Segments.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(loop(0.0), ride = 0.0, count = 5)

        assertEquals(ProgressSource.ROUTE_PENDING, result.source)
        assertEquals(0.0, result.km, 1e-9)
        assertFalse(result.offRoute)
        // Entscheidend für die Verpflegung: kein Bezugspunkt bei km 8, sonst wäre der
        // komplette Gel-Plan mit dem ersten Tick still abgehakt.
        assertFalse(result.settled)
    }

    @Test
    fun `nach den ersten Metern gilt wieder der echte Routenwert`() {
        val tracker = RouteProgressTracker()
        tracker.ticks(loop(0.0), ride = 0.0, count = 5)

        // Der Karoo rastet ein: 100 m gefahren, Restdistanz 7,9 km.
        val result = tracker.ticks(loop(7_900.0), ride = 100.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(0.1, result.km, 1e-6)
        assertTrue(result.settled)
    }

    @Test
    fun `am tatsaechlichen Ziel wird normal angekoppelt`() {
        // Gleiche Meldung (Restdistanz 0), aber die Runde ist gefahren — das ist eine
        // Aussage und keine Mehrdeutigkeit mehr.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(loop(0.0), ride = 7_980.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(8.0, result.km, 1e-6)
        assertTrue(result.settled)
    }

    @Test
    fun `Punkt-zu-Punkt-Route am Start bleibt unveraendert`() {
        // Hier meldet der Karoo die volle Restdistanz — kein Sonderfall, normaler Anchor.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(loop(loopMeters), ride = 0.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(0.0, result.km, 1e-9)
        assertTrue(result.settled)
    }

    @Test
    fun `auch die ersten Rollmeter gelten noch als Start`() {
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(loop(30.0), ride = 20.0)
        assertEquals(ProgressSource.ROUTE_PENDING, result.source)
        // Vor dem ersten Ansatz gilt der Streckenbeginn, nicht die Tacho-Meter.
        assertEquals(0.0, result.km, 1e-9)
    }

    // ------------------------------------------------------------------
    // Startaufstellung vor dem Routenbeginn (Massenstart, Zeitfahren)
    // ------------------------------------------------------------------

    private val ttMeters = 11_410.0

    private fun tt(distanceToDestination: Double?, rejoin: Double? = null) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = ttMeters,
        rejoinDistanceMeters = rejoin,
        distanceToDestinationMeters = distanceToDestination
    )

    @Test
    fun `Startaufstellung mit 0 m Restdistanz setzt nicht am Ende an`() {
        // Am Gerät gesehen: Abseits der Route meldet der Karoo 0 m Restdistanz. Aus der
        // Aufstellung 800 m vor dem Start wurde früher nach 50 m "am Ziel" — falsches
        // Segment in den ersten Sekunden und der Verpflegungsplan still abgehakt.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(tt(0.0), ride = 800.0, count = 5)
        assertEquals(ProgressSource.ROUTE_PENDING, result.source)
        assertEquals(0.0, result.km, 1e-9)
        assertFalse(result.settled)
        assertFalse(result.offRoute)
    }

    @Test
    fun `Startaufstellung vor der Route zeigt den Streckenbeginn statt Tacho`() {
        // Restdistanz über der Routenlänge: vor dem Start, noch nicht auf der Route. Früher
        // galt die Tacho-Distanz der Aufstellung — 800 m wählten womöglich schon Segment 2.
        val tracker = RouteProgressTracker()
        val waiting = tracker.update(tt(ttMeters + 600.0), 800.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_PENDING, waiting.source)
        assertEquals(0.0, waiting.km, 1e-9)
        assertFalse(waiting.settled)
        assertFalse(waiting.offRoute)

        // Über die Startlinie: jetzt der echte Routenwert.
        val started = tracker.ticks(tt(ttMeters - 10.0), ride = 1_010.0)
        assertEquals(ProgressSource.ROUTE, started.source)
        assertEquals(0.01, started.km, 1e-6)
        assertTrue(started.settled)
    }

    @Test
    fun `ein gemeldeter Wiedereinstieg bleibt auch vor dem Start Off-Route`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(tt(null, rejoin = 300.0), 500.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_PENDING, result.source)
        assertTrue(result.offRoute)
    }

    @Test
    fun `seitlicher Einstieg setzt beim echten Kilometer an`() {
        // Die ersten 120 m der Route fehlen — der Karoo meldet trotzdem den echten Wert.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(tt(ttMeters - 120.0), ride = 900.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(0.12, result.km, 1e-6)
        assertTrue(result.settled)
    }

    @Test
    fun `jenseits der Vorstartzone gilt wieder der Tacho`() {
        // Etwa nach einem Neustart der Extension mitten in der Fahrt, ohne Restdistanz.
        val tracker = RouteProgressTracker()
        val result = tracker.update(tt(null), 5_000.0, preferRoute = true)
        assertEquals(ProgressSource.RIDE, result.source)
        assertEquals(5.0, result.km, 1e-9)
        assertFalse(result.settled)
    }

    // ------------------------------------------------------------------
    // Zeitfahren 26.09.: Karoo meldet nach dem Ansatz plötzlich 0 m Restdistanz
    // ------------------------------------------------------------------

    private val raceMeters = 9_680.0

    private fun race(distanceToDestination: Double) = NavSnapshot(
        navigatingRoute = true,
        routeDistanceMeters = raceMeters,
        rejoinDistanceMeters = null,
        distanceToDestinationMeters = distanceToDestination
    )

    /** Ansatz bei km 0,006 am Start, Tacho 0 — genau wie im Protokoll um 10:02:57. */
    private fun anchoredAtRaceStart(): RouteProgressTracker {
        val tracker = RouteProgressTracker()
        val start = tracker.ticks(race(9_674.0), ride = 0.0)
        assertEquals(ProgressSource.ROUTE, start.source)
        assertEquals(0.006, start.km, 1e-6)
        return tracker
    }

    @Test
    fun `Restdistanz 0 m am Start nach dem Ansatz springt nicht ans Ende`() {
        val tracker = anchoredAtRaceStart()
        val result = tracker.ticks(race(0.0), ride = 0.0, count = 10)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, result.source)
        assertEquals(0.006, result.km, 1e-6)
        assertFalse(result.reanchored)
        assertFalse(result.settled)
        assertTrue(result.endReportRejected)
    }

    @Test
    fun `bleibt die 0-m-Meldung beim Losfahren, rechnet der Tacho weiter`() {
        val tracker = anchoredAtRaceStart()
        tracker.update(race(0.0), 0.0, preferRoute = true)
        assertEquals(0.506, tracker.update(race(0.0), 500.0, true).km, 1e-6)
        val later = tracker.update(race(0.0), 2_000.0, true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, later.source)
        assertEquals(2.006, later.km, 1e-6)
        assertEquals(8.506, tracker.update(race(0.0), 8_500.0, true).km, 1e-6)
        // Hält der Fehlzustand bis ins Ziel, ist die 0-m-Meldung nach 90 % gefahrener
        // Strecke wieder glaubhaft: echte Zielankunft.
        val finish = tracker.update(race(0.0), 9_700.0, true)
        assertEquals(ProgressSource.ROUTE, finish.source)
        assertEquals(9.68, finish.km, 1e-6)
    }

    @Test
    fun `nach verworfener 0-m-Meldung geht es normal weiter`() {
        val tracker = anchoredAtRaceStart()
        tracker.ticks(race(0.0), ride = 0.0, count = 5)
        val result = tracker.update(race(9_600.0), 80.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(0.08, result.km, 1e-6)
        assertTrue(result.settled)
        assertFalse(result.endReportRejected)
    }

    @Test
    fun `normale Ankunft am Ziel bei spaet gestarteter Aufzeichnung`() {
        // Aufzeichnung erst unterwegs gestartet: Tacho weit unter 90 % der Route. Die
        // Annäherung ans Ziel ist aber kein Sprung und muss normal durchlaufen.
        val tracker = RouteProgressTracker()
        tracker.ticks(race(280.0), ride = 5_000.0)
        var ride = 5_000.0
        var last: ProgressResult? = null
        for (dtd in 270 downTo 0 step 10) {
            ride += 10.0
            last = tracker.update(race(dtd.toDouble()), ride, preferRoute = true)
            assertEquals(ProgressSource.ROUTE, last.source)
            assertFalse(last.endReportRejected)
        }
        assertEquals(9.68, last!!.km, 1e-6)
    }

    @Test
    fun `echte Zielankunft nach gefahrener Strecke`() {
        val tracker = RouteProgressTracker()
        tracker.ticks(race(280.0), ride = 9_300.0)
        val result = tracker.update(race(0.0), 9_500.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(9.68, result.km, 1e-6)
        assertFalse(result.endReportRejected)
    }

    @Test
    fun `Neustart kurz vor dem Ziel setzt am Ende an`() {
        // Fast die ganze Strecke gefahren: Restdistanz 100 m ist jetzt eine Aussage.
        val tracker = RouteProgressTracker()
        val result = tracker.ticks(tt(100.0), ride = 11_200.0)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertEquals(11.31, result.km, 1e-6)
        assertTrue(result.settled)
    }

    @Test
    fun `reset verwirft den Routenzustand`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)
        tracker.reset()
        val result = tracker.update(offRoute(100.0, null), 5_000.0, preferRoute = true)
        // Nichts mehr zu halten -> Tour-Distanz.
        assertEquals(ProgressSource.RIDE, result.source)
        assertEquals(5.0, result.km, 1e-9)
    }

    // ------------------------------------------------------------------
    // Audit C3 & H3: On-Route-GPS-Sprünge, Anreise zum Rundkurs, 0-m-Bug
    // ------------------------------------------------------------------

    @Test
    fun `1-Tick-GPS-Sprung im On-Route-Betrieb wird eingefroren und nicht als Re-Anchor uebernommen`() {
        // Out-and-Back-Szenario (Audit C3): Fahrer ist bestätigt bei km 10,0; ein einzelner
        // Map-Matching-Tick springt auf den Rückweg (km 85,0) und danach zurück auf km 10,02.
        val tracker = RouteProgressTracker()
        tracker.settleAt(10.0, ride = 10_000.0)

        val glitch = tracker.update(onRoute(routeMeters - 85_000.0), 10_010.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_FROZEN, glitch.source)
        assertEquals(10.0, glitch.km, 1e-6)
        assertFalse(glitch.settled)
        assertFalse(glitch.reanchored)

        val recovered = tracker.update(onRoute(routeMeters - 10_020.0), 10_020.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, recovered.source)
        assertEquals(10.02, recovered.km, 1e-6)
        assertTrue(recovered.settled)
        assertFalse(recovered.reanchored)
    }

    @Test
    fun `On-Route-Sprung gilt erst nach 500 m im Gleichschritt mit dem Tacho`() {
        // Drei Sekunden (frühere Regel) waren zu wenig: So lange hält sich auch ein falscher
        // Kartenabgleich, und dann war der halbe Verpflegungsplan abgehakt.
        val tracker = RouteProgressTracker()
        tracker.settleAt(10.0, ride = 10_000.0)

        var last: ProgressResult? = null
        for (driven in 10..500 step 10) {
            last = tracker.update(
                onRoute(routeMeters - 45_000.0 - driven), 10_000.0 + driven, preferRoute = true
            )
            assertTrue("bei $driven m noch nicht", last.source != ProgressSource.ROUTE)
        }
        // Bis dahin läuft die Schätzung auf der alten Position weiter.
        assertEquals(10.5, last!!.km, 1e-6)

        val confirmed = tracker.update(onRoute(routeMeters - 45_510.0), 10_510.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, confirmed.source)
        assertEquals(45.51, confirmed.km, 1e-6)
        assertTrue(confirmed.settled)
        assertTrue(confirmed.reanchored)
    }

    @Test
    fun `Anreise ohne Route vor Rundkursstart hebt den Rundkurs-Startschutz nicht auf`() {
        // Audit H3: 10 km Einrollen ohne Route, dann Laden eines 8-km-Rundkurses am Start (dtd = 0).
        val tracker = RouteProgressTracker()
        tracker.update(NavSnapshot(false, null, null, null), 10_000.0, preferRoute = true)

        val atStart = tracker.ticks(loop(0.0), ride = 10_000.0, count = 5)
        assertEquals(ProgressSource.ROUTE_PENDING, atStart.source)
        assertEquals(0.0, atStart.km, 1e-9)
        assertFalse(atStart.settled)
    }

    @Test
    fun `Anreise Off-Route zum Rundkursstart hebt den Rundkurs-Startschutz nicht auf`() {
        // Audit H3: Route schon zu Hause geladen, 10 km Off-Route zum Start eines 8-km-Rundkurses.
        val tracker = RouteProgressTracker()
        for (m in 0..10_000 step 500) {
            tracker.update(
                NavSnapshot(true, loopMeters, rejoinDistanceMeters = 1_000.0, distanceToDestinationMeters = null),
                m.toDouble(),
                preferRoute = true
            )
        }
        val atStart = tracker.ticks(loop(0.0), ride = 10_000.0, count = 5)
        assertEquals(ProgressSource.ROUTE_PENDING, atStart.source)
        assertEquals(0.0, atStart.km, 1e-9)
        assertFalse(atStart.settled)
    }

    @Test
    fun `ROUTE_ESTIMATED wird nach 100 m Fahrt settled und springt bei 90 Prozent nicht vorzeitig ans Ziel`() {
        // Audit H3: Karoo bleibt nach Startanker bei dtd = 0 hängen.
        val tracker = anchoredAtRaceStart()
        val atStandstill = tracker.update(race(0.0), 0.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, atStandstill.source)
        assertFalse(atStandstill.settled)

        // Sobald 100 m wirklich gefahren sind, gelten Verpflegungspunkte entlang der Schätzung.
        val moving = tracker.update(race(0.0), 120.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, moving.source)
        assertTrue(moving.settled)

        // Bei 91 % der Route (8,8 km von 9,68 km) darf NICHT blind auf 9,68 km gesprungen werden!
        val at91Percent = tracker.update(race(0.0), 8_800.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, at91Percent.source)
        assertEquals(8.806, at91Percent.km, 1e-6)
        assertTrue(at91Percent.settled)

        // Erst innerhalb des Zielkorridors (routeDistance - 250 m) wird die Zielankunft anerkannt.
        val atFinish = tracker.update(race(0.0), 9_680.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, atFinish.source)
        assertEquals(9.68, atFinish.km, 1e-6)
    }

    // ------------------------------------------------------------------
    // Audit 23.12.: Umleitung, Tunnel, Navigationsausfall, falsche Runde, Neustart
    // ------------------------------------------------------------------

    @Test
    fun `auf einer langen Umleitung laeuft der Kilometer weiter`() {
        // Früher blieb er für immer stehen — auf 12 km Umleitung kam kein einziges Gel.
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)

        assertFalse(tracker.update(offRoute(200.0, null), 30_300.0, true).settled)
        val estimated = tracker.update(offRoute(900.0, null), 31_200.0, true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, estimated.source)
        assertEquals(31.2, estimated.km, 1e-6)
        assertTrue(estimated.settled)
        assertTrue(estimated.offRoute)

        // Wiedereinstieg bei km 40 nach 12 km Umweg: sofort der echte Wert.
        val back = tracker.settleAt(40.0, ride = 42_000.0)
        assertEquals(ProgressSource.ROUTE, back.source)
        assertEquals(40.0, back.km, 1e-6)
    }

    @Test
    fun `eine neu berechnete Rueckfuehrung wirft den Kilometer nicht zurueck`() {
        // Am Gerät gesehen: 250 m neben der Route meldet der Karoo erst 0 m Rest, dann plant er
        // 4,6 km Rückweg. Der Kilometer fiel damit von 3,8 auf 2,8.
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        val vorher = tracker.update(onRoute(0.0), 30_900.0, true)
        assertEquals(30.9, vorher.km, 1e-6)

        val geplant = tracker.update(offRoute(4_600.0, 73_400.0), 30_915.0, true)
        assertEquals(30.915, geplant.km, 1e-6)
        assertTrue(geplant.offRoute)
        val spaeter = tracker.update(offRoute(6_000.0, 76_000.0), 36_000.0, true)
        assertEquals("der Plan bleibt auf langer Umleitung nicht stehen", 36.0, spaeter.km, 1e-6)
    }

    @Test
    fun `nach einer verworfenen Zielmeldung faellt der Kilometer nicht aufs Halten zurueck`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        assertEquals(30.15, tracker.update(onRoute(0.0), 30_150.0, true).km, 1e-6)
        // Restdistanz weg, erst 200 m seit dem letzten Ansatz: halten, aber beim Stand von eben.
        val held = tracker.update(offRoute(50.0, null), 30_200.0, true)
        assertEquals(ProgressSource.ROUTE_FROZEN, held.source)
        assertEquals(30.15, held.km, 1e-6)
    }

    @Test
    fun `neue Laenge derselben Route behaelt den geschaetzten Kilometer`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        assertEquals(31.0, tracker.update(offRoute(500.0, null), 31_000.0, true).km, 1e-6)
        val neu = offRoute(500.0, null).copy(routeDistanceMeters = routeMeters + 800.0)
        val changed = tracker.update(neu, 31_010.0, true)
        assertTrue(changed.routeChanged)
        assertEquals(31.0, changed.km, 1e-6)
        // Bleibt der neue Ansatz aus, geht es von dort weiter, nicht vom alten Ansatz.
        assertEquals(34.2, tracker.update(neu, 34_210.0, true).km, 1e-6)
    }

    @Test
    fun `ohne GPS zaehlt die selbst gemessene Strecke`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        // Tacho und Restdistanz stehen, nur der Zuschlag wächst.
        var last: ProgressResult? = null
        for (extra in 0..1_200 step 15) {
            last = tracker.update(onRoute(70_000.0), 30_000.0, true, bridgedMeters = extra.toDouble())
        }
        assertEquals(ProgressSource.ROUTE_ESTIMATED, last!!.source)
        assertEquals(31.2, last.km, 1e-6)
        assertTrue(last.settled)

        // Dahinter passt der neue Routenstand zum Weg und gilt nach der üblichen Bestätigung.
        var back: ProgressResult? = null
        repeat(3) { i ->
            back = tracker.update(onRoute(68_790.0 - 10 * i), 30_010.0 + 10 * i, true, bridgedMeters = 1_200.0)
        }
        assertEquals(ProgressSource.ROUTE, back!!.source)
        assertEquals(31.23, back!!.km, 1e-6)
    }

    @Test
    fun `steht der GPS-Ausfall fest, wird nicht erst 300 m gehalten`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        val imTunnel = tracker.update(onRoute(70_000.0), 30_000.0, true, bridgedMeters = 75.0)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, imTunnel.source)
        assertEquals(30.075, imTunnel.km, 1e-6)
        assertTrue(imTunnel.settled)
        // Anhalten im Tunnel: Es wird nichts mehr gezählt, und der Stand bleibt.
        tracker.update(onRoute(70_000.0), 30_000.0, true, bridgedMeters = 90.0)
        val steht = tracker.update(onRoute(70_000.0), 30_000.0, true, bridgedMeters = 90.0)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, steht.source)
        assertEquals(30.09, steht.km, 1e-6)

        // Dahinter läuft die Schätzung weiter, bis der Routenstand bestätigt ist.
        val quellen = (1..3).map { i ->
            tracker.update(onRoute(69_900.0 - 10 * i), 30_000.0 + 10 * i, true, bridgedMeters = 90.0)
        }
        assertEquals(
            listOf(ProgressSource.ROUTE_ESTIMATED, ProgressSource.ROUTE_ESTIMATED, ProgressSource.ROUTE),
            quellen.map { it.source }
        )
        assertEquals(30.13, quellen.last().km, 1e-6)

        // Ab hier gilt wieder das übliche Halten.
        val abseits = tracker.update(offRoute(50.0, null), 30_130.0, true, bridgedMeters = 90.0)
        assertEquals(ProgressSource.ROUTE_FROZEN, abseits.source)
    }

    @Test
    fun `hinter dem Tunnel gilt der echte Stand sofort, auch wenn die Schaetzung danebenlag`() {
        // Am Gerät gesehen: 434 m geschätzt, 650 m gefahren. Der Kilometer hing danach noch 500 m nach.
        fun nachTunnel(wahrerKm: Double): ProgressResult {
            val tracker = RouteProgressTracker()
            tracker.settleAt(30.0, ride = 30_000.0)
            for (extra in 0..434 step 14) {
                tracker.update(onRoute(70_000.0), 30_000.0, true, bridgedMeters = extra.toDouble())
            }
            return (1..3).map {
                tracker.update(onRoute(routeMeters - wahrerKm * 1000.0), 30_000.0, true, bridgedMeters = 434.0)
            }.last()
        }
        assertEquals(30.65, nachTunnel(30.65).km, 1e-6)
        assertEquals("auch wenn zu viel geschätzt war", 30.2, nachTunnel(30.2).km, 1e-6)
        // Eine Runde weiter kann man in der Zeit nicht sein.
        assertEquals(30.434, nachTunnel(45.0).km, 1e-6)
    }

    @Test
    fun `bei Tour-Distanz bleibt es bei der Distanz des Karoo`() {
        val tracker = RouteProgressTracker()
        val result = tracker.update(onRoute(50_000.0), 8_000.0, preferRoute = false, bridgedMeters = 900.0)
        assertEquals(8.0, result.km, 1e-9)
    }

    @Test
    fun `eingefrorene Restdistanz im Tunnel wird mit dem Tacho fortgeschrieben`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        var last: ProgressResult? = null
        for (driven in 10..1_200 step 10) {
            last = tracker.update(onRoute(70_000.0), 30_000.0 + driven, preferRoute = true)
        }
        assertEquals(ProgressSource.ROUTE_ESTIMATED, last!!.source)
        assertEquals(31.2, last.km, 1e-6)
        assertTrue(last.settled)

        // Hinter dem Tunnel passt der neue Wert zum gefahrenen Weg und gilt ohne Umweg.
        var back: ProgressResult? = null
        for (driven in 1_210..1_230 step 10) {
            back = tracker.update(onRoute(70_000.0 - driven), 30_000.0 + driven, preferRoute = true)
        }
        assertEquals(ProgressSource.ROUTE, back!!.source)
        assertEquals(31.23, back.km, 1e-6)
    }

    @Test
    fun `im Stand gilt eine unveraenderte Restdistanz weiter`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 30_000.0)
        val result = tracker.ticks(onRoute(70_000.0), ride = 30_000.0, count = 600)
        assertEquals(ProgressSource.ROUTE, result.source)
        assertTrue(result.settled)
    }

    @Test
    fun `beendete Navigation wirft den Kilometer nicht auf den Tacho`() {
        // 12 km Anreise, dann Rennroute. Früher sprang der Plan bei jedem Aussetzer um 12 km vor
        // und hakte die Gels dazwischen ab.
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0, ride = 42_000.0)
        val gone = NavSnapshot(false, null, null, null)

        val held = tracker.update(gone, 42_010.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_FROZEN, held.source)
        assertEquals(30.0, held.km, 1e-6)

        val estimated = tracker.update(gone, 44_000.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE_ESTIMATED, estimated.source)
        assertEquals(32.0, estimated.km, 1e-6)
        assertTrue(estimated.settled)

        // Navigation wieder da: nach der Bestätigung gilt der Routenwert.
        val back = tracker.settleAt(32.1, ride = 44_100.0)
        assertEquals(ProgressSource.ROUTE, back.source)
        assertEquals(32.1, back.km, 1e-6)
    }

    @Test
    fun `im Ziel neu geladen gilt die Route sofort wieder`() {
        // Mit dem Bus hinunter, der Tacho steht: Die zweite Auffahrt beginnt trotzdem gleich unten.
        val gone = NavSnapshot(false, null, null, null)
        val tracker = RouteProgressTracker()
        tracker.settleAt(100.0, ride = 100_000.0)
        assertEquals(100.0, tracker.update(gone, 100_000.0, preferRoute = true).km, 1e-6)
        val unten = tracker.ticks(onRoute(99_950.0), ride = 100_050.0)
        assertEquals(ProgressSource.ROUTE, unten.source)
        assertEquals(0.05, unten.km, 1e-6)

        // Unterwegs neu geladen, muss sich ein Sprung weiter erst bestätigen.
        val mitten = RouteProgressTracker()
        mitten.settleAt(30.0, ride = 30_000.0)
        mitten.update(gone, 30_000.0, preferRoute = true)
        assertTrue(mitten.ticks(onRoute(40_000.0), ride = 30_050.0).source != ProgressSource.ROUTE)
    }

    @Test
    fun `wieder am Start gilt eine falsche Zielmeldung nicht mehr`() {
        // Am Gerät gesehen: einmal ganz gefahren, zurück zum Start, dort neben der Route gerollt. Der Karoo meldet
        // „0 m bis zum Ziel“, und gefahren ist scheinbar genug.
        val tracker = RouteProgressTracker()
        tracker.settleAt(0.1, ride = 100.0)
        tracker.settleAt(100.0, ride = 100_000.0)
        tracker.ticks(offRoute(30_000.0, 2_000.0), ride = 150_000.0)
        val start = tracker.ticks(onRoute(99_600.0), ride = 200_000.0)
        assertEquals(ProgressSource.ROUTE, start.source)
        assertEquals(0.4, start.km, 1e-6)

        val falsch = tracker.ticks(onRoute(0.0), ride = 200_600.0, count = 10)
        assertTrue(falsch.endReportRejected)
        assertEquals(1.0, falsch.km, 1e-6)
        assertTrue("vielleicht schon abseits", falsch.uncertain)
        assertFalse("hängt nur", tracker.ticks(onRoute(0.0), ride = 201_100.0).uncertain)

        // Nach der zweiten Auffahrt ist die Zielmeldung wieder echt.
        tracker.settleAt(99.9, ride = 299_900.0)
        assertEquals(100.0, tracker.ticks(onRoute(0.0), ride = 300_000.0).km, 1e-6)
    }

    @Test
    fun `nach einer Abkuerzung gilt eine falsche Zielmeldung nicht`() {
        // Von km 20 auf direktem Weg zu km 92: Gefahren sind erst 30 km, das Ziel kann noch nicht erreicht sein.
        val tracker = RouteProgressTracker()
        tracker.settleAt(20.0, ride = 20_000.0)
        tracker.ticks(offRoute(40_000.0, 500.0), ride = 25_000.0)
        assertEquals(92.0, tracker.ticks(onRoute(8_000.0), ride = 30_000.0).km, 1e-6)
        val falsch = tracker.ticks(onRoute(0.0), ride = 30_300.0)
        assertTrue(falsch.endReportRejected)
        assertEquals(92.3, falsch.km, 1e-6)
    }

    @Test
    fun `nach dem Wiedereinstieg am Start zaehlen die ersten Meter als gefahren`() {
        // Kurzer Berg, 3 km. Der Karoo kennt die Route erst 450 m hinter dem Start wieder. Oben fällt die Ortung aus,
        // der nächste Wert ist das Ziel.
        fun rest(meter: Double) = NavSnapshot(true, 3_000.0, null, meter)
        val tracker = RouteProgressTracker()
        tracker.ticks(rest(2_550.0), ride = 10_450.0)
        tracker.ticks(rest(500.0), ride = 12_500.0)
        val ziel = tracker.ticks(rest(0.0), ride = 12_960.0)
        assertEquals(ProgressSource.ROUTE, ziel.source)
        assertEquals(3.0, ziel.km, 1e-6)
    }

    @Test
    fun `die Schaetzung endet am Routenende`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(99.0, ride = 99_000.0)
        val result = tracker.update(NavSnapshot(false, null, null, null), 130_000.0, true)
        assertEquals(100.0, result.km, 1e-6)
    }

    @Test
    fun `Sprung auf den Rueckweg derselben Strasse wird nie bestaetigt`() {
        // Hin und zurück auf einer Straße: Bei km 10 meldet der Karoo den Rückweg (km 90). Beim
        // Weiterfahren zählt dieser Wert rückwärts.
        val tracker = RouteProgressTracker()
        tracker.settleAt(10.0, ride = 10_000.0)
        var last: ProgressResult? = null
        for (driven in 10..5_000 step 10) {
            last = tracker.update(onRoute(10_000.0 + driven), 10_000.0 + driven, preferRoute = true)
            assertTrue(last.source != ProgressSource.ROUTE)
        }
        assertEquals(ProgressSource.ROUTE_ESTIMATED, last!!.source)
        assertEquals(15.0, last.km, 1e-6)
        assertTrue(last.settled)

        // Richtet sich der Karoo wieder aus, gilt der Wert sofort.
        val back = tracker.update(onRoute(84_990.0), 15_010.0, preferRoute = true)
        assertEquals(ProgressSource.ROUTE, back.source)
        assertEquals(15.01, back.km, 1e-6)
    }

    @Test
    fun `andere Route nach der Anreise beginnt bei null`() {
        // Anreise-Route gefahren, am Start die Rennroute geladen (Rundkurs, Restdistanz 0).
        val tracker = RouteProgressTracker()
        repeat(3) {
            tracker.update(onRoute(80_000.0).copy(routeName = "Anreise"), 20_000.0, true)
        }
        val atStart = tracker.ticks(loop(0.0).copy(routeName = "Rennen"), ride = 20_000.0, count = 5)
        assertEquals(ProgressSource.ROUTE_PENDING, atStart.source)
        assertEquals(0.0, atStart.km, 1e-9)

        val started = tracker.ticks(loop(7_900.0).copy(routeName = "Rennen"), ride = 20_100.0)
        assertEquals(0.1, started.km, 1e-6)
    }

    @Test
    fun `Navigation ohne jede Restdistanz folgt nach der Vorstartzone dem Tacho`() {
        val tracker = RouteProgressTracker()
        var last: ProgressResult? = null
        for (ride in 0..3_490 step 10) last = tracker.update(tt(null), ride.toDouble(), true)
        assertFalse("erst abwarten", last!!.settled)
        for (ride in 3_500..3_600 step 10) last = tracker.update(tt(null), ride.toDouble(), true)
        assertEquals(ProgressSource.RIDE, last!!.source)
        assertEquals(3.6, last.km, 1e-6)
        assertTrue("sonst käme im ganzen Rennen kein Gel", last.settled)
    }

    @Test
    fun `lange Anreise abseits der Route bleibt unverbindlich`() {
        val tracker = RouteProgressTracker()
        var last: ProgressResult? = null
        for (ride in 0..12_000 step 10) {
            last = tracker.update(offRoute(5_000.0, 105_000.0), ride.toDouble(), true)
        }
        assertEquals(ProgressSource.ROUTE_PENDING, last!!.source)
        assertFalse(last.settled)
    }

    @Test
    fun `Fortsetzung nach Neustart haelt den Routenstand statt der Tacho-Distanz`() {
        val before = RouteProgressTracker()
        before.settleAt(30.0, ride = 42_000.0)

        val after = RouteProgressTracker()
        after.restore(before.state())
        // Die ersten Ticks nach dem Start kennen die Route noch nicht.
        val first = after.update(NavSnapshot(false, null, null, null), 42_200.0, true)
        assertEquals(30.0, first.km, 1e-6)
        val next = after.settleAt(30.3, ride = 42_300.0)
        assertEquals(ProgressSource.ROUTE, next.source)
        assertEquals(30.3, next.km, 1e-6)
    }

    @Test
    fun `nach einem Neustart darf die Position um die Luecke weiter vorn liegen`() {
        val before = RouteProgressTracker()
        before.settleAt(30.0, ride = 42_000.0)
        fun nachNeustart() =
            RouteProgressTracker().apply { restore(before.state(), uncountedMeters = 1_800.0) }

        // 900 m gerollt, während der Karoo neu startete: Der neue Stand gilt sofort.
        val tracker = nachNeustart()
        val next = tracker.settleAt(30.9, ride = 42_000.0)
        assertEquals(ProgressSource.ROUTE, next.source)
        assertEquals(30.9, next.km, 1e-6)
        // Das gilt nur einmal: Der nächste Sprung muss sich wieder bestätigen.
        assertEquals(30.9, tracker.settleAt(31.8, ride = 42_010.0).km, 1e-6)

        // Weiter, als man in der Lücke kommt, oder rückwärts: erst bestätigen.
        assertEquals(30.0, nachNeustart().settleAt(45.0, ride = 42_000.0).km, 1e-6)
        assertEquals(30.0, nachNeustart().settleAt(29.0, ride = 42_000.0).km, 1e-6)
    }
}
