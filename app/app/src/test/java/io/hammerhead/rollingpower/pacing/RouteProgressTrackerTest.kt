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
    fun `Off-Route friert den letzten bestaetigten Kilometer ein`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)

        // Route verlassen, Tacho laeuft weiter
        val frozen = tracker.update(
            offRoute(rejoin = 250.0, distanceToDestination = 68_000.0),
            rideDistanceMeters = 35_000.0,
            preferRoute = true
        )
        assertTrue(frozen.offRoute)
        assertEquals(ProgressSource.ROUTE_FROZEN, frozen.source)
        assertEquals(30.0, frozen.km, 1e-6) // haelt, laeuft NICHT mit dem Tacho weiter
    }

    @Test
    fun `nicht streamende Restdistanz friert ebenfalls ein statt auf Tour zu kippen`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)

        // Genau der v1-Fehler: ein einzelner Nicht-Streaming-Tick liess die Segmentwahl
        // fuer eine Sekunde auf die Tour-Distanz springen und wieder zurueck.
        val frozen = tracker.update(
            NavSnapshot(true, routeMeters, null, null),
            rideDistanceMeters = 80_000.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.ROUTE_FROZEN, frozen.source)
        assertEquals(30.0, frozen.km, 1e-6)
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
        tracker.settleAt(30.0)
        tracker.update(offRoute(300.0, null), 31_000.0, preferRoute = true)

        // Ein einzelner plausibler Tick bei km 55 darf noch nichts verschieben.
        val single = tracker.update(
            onRoute(routeMeters - 55_000.0),
            rideDistanceMeters = 32_000.0,
            preferRoute = true
        )
        assertEquals(ProgressSource.ROUTE_FROZEN, single.source)
        assertEquals(30.0, single.km, 1e-6)
        assertFalse(single.reanchored)
    }

    @Test
    fun `unplausible Restdistanz wird verworfen`() {
        val tracker = RouteProgressTracker()
        tracker.settleAt(30.0)

        // dtd groesser als die Routenlaenge ist unmoeglich.
        val result = tracker.update(
            onRoute(routeMeters + 5_000.0),
            rideDistanceMeters = 31_000.0,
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
    fun `bestaetigte Route ist settled, eingefroren nicht`() {
        val tracker = RouteProgressTracker()
        assertTrue(tracker.settleAt(30.0).settled)
        val frozen = tracker.update(offRoute(200.0, null), 31_000.0, preferRoute = true)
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
}
