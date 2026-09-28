package io.hammerhead.rollingpower.pacing

import kotlin.math.abs

/** Woher der gemeldete Kilometerstand stammt. */
enum class ProgressSource {
    /** Tacho-Distanz der Fahrt. */
    RIDE,

    /** Bestätigter Fortschritt entlang der Route. */
    ROUTE,

    /** Letzter bestätigter Routenfortschritt wird gehalten (Off-Route oder unbestätigt). */
    ROUTE_FROZEN,

    /**
     * Route geladen, aber noch nie darauf angesetzt — etwa in der Startaufstellung vor dem
     * Routenbeginn oder am Start eines Rundkurses, wo die Restdistanz nichts aussagt.
     * Gezeigt wird der Streckenanfang (km 0).
     */
    ROUTE_PENDING,

    /**
     * Der Karoo meldet "am Ziel", obwohl die Strecke nicht gefahren sein kann — der Wert wird
     * verworfen und ab dem letzten bestätigten Routen-km mit der Tacho-Strecke weitergerechnet.
     */
    ROUTE_ESTIMATED
}

data class ProgressResult(
    val km: Double,
    val source: ProgressSource,
    val offRoute: Boolean,
    /** Der Fortschritt ist in diesem Tick neu auf die Route aufgesetzt worden. */
    val reanchored: Boolean,
    /** Der Karoo hat die Route gewechselt; der km-Bezug des Plans ist unsicher. */
    val routeChanged: Boolean,
    /**
     * Der Kilometerstand stammt aus der Quelle, die für diese Fahrt tatsächlich gilt —
     * bestätigter Routenfortschritt, oder Tacho-Distanz, wenn Tour-Basis gewählt bzw. keine
     * Route geladen ist. `false` heißt: Es wird noch auf die Route gewartet, oder der Wert
     * ist eingefroren.
     *
     * Wer auf Kilometermarken reagiert (Verpflegung), darf nur dann auslösen oder sich
     * initialisieren. Sonst werden bei Routen-Basis in den ersten Ticks Punkte anhand der
     * Tacho-Distanz abgehakt — nach einer Anreise zum Start weit vor dem Routenfortschritt.
     * Ob der Tacho selbst schon einen Wert geliefert hat, weiß nur der Aufrufer und muss
     * dort zusätzlich geprüft werden.
     */
    val settled: Boolean = false,
    /** Die Route wird in Gegenrichtung gefahren (`NavigatingRoute.reversed`). */
    val reversed: Boolean = false,
    /**
     * In diesem Tick wurde eine Restdistanz nahe null verworfen, weil der Fahrer das Ziel noch
     * nicht erreicht haben kann (siehe [ProgressSource.ROUTE_ESTIMATED]).
     */
    val endReportRejected: Boolean = false
)

/** Ein Tick an Navigationsdaten, bereits aus den SDK-Events extrahiert. */
data class NavSnapshot(
    val navigatingRoute: Boolean,
    val routeDistanceMeters: Double?,
    /** `NavigatingRoute.rejoinDistance` — nicht-null bedeutet: der Fahrer ist off-route. */
    val rejoinDistanceMeters: Double?,
    /** `null`, wenn der DISTANCE_TO_DESTINATION-Stream nicht `Streaming` ist. */
    val distanceToDestinationMeters: Double?,
    /** `NavigatingRoute.reversed`. */
    val reversed: Boolean = false
)

/**
 * Bestimmt den Pacing-Kilometerstand und behandelt Off-Route sowie den Wiedereinstieg.
 *
 * Kernanforderung: Nach einem Rerouting muss das Pacing für den **Rest der Route** stimmen,
 * auch wenn der Wiedereinstieg an einer anderen Stelle erfolgt als der Ausstieg. Deshalb
 * darf der Fortschritt beim Re-Anchor ausdrücklich **auch rückwärts** springen — eine
 * Vorwärts-Monotonie wäre hier falsch.
 *
 * `routeDistance - distanceToDestination` ist genau die richtige Quelle dafür: der Wert ist
 * ein *absoluter* Fortschritt entlang der Route und damit unabhängig davon, wo der Fahrer
 * wieder aufgesetzt hat.
 */
class RouteProgressTracker(
    private val confirmTicks: Int = DEFAULT_CONFIRM_TICKS,
    private val routeChangeToleranceMeters: Double = DEFAULT_ROUTE_CHANGE_TOLERANCE_METERS,
    private val reanchorJumpKm: Double = DEFAULT_REANCHOR_JUMP_KM,
    private val startToleranceMeters: Double = DEFAULT_START_TOLERANCE_METERS,
    private val endAmbiguityMeters: Double = DEFAULT_END_AMBIGUITY_METERS,
    private val preStartMaxMeters: Double = DEFAULT_PRE_START_MAX_METERS,
    private val endRequiresRiddenShare: Double = DEFAULT_END_REQUIRES_RIDDEN_SHARE
) {
    private var lastRouteKm: Double? = null
    private var knownRouteDistanceMeters: Double? = null
    private var onRouteStreak = 0

    /**
     * Steht auf `true`, solange ein bestätigter Neuaufsatz aussteht — gesetzt bei
     * Off-Route und bei Routenwechsel, gelöscht erst beim erfolgreichen Anchor. Muss über
     * das Bestätigungsfenster hinweg erhalten bleiben, damit der Tick, der tatsächlich
     * anchort, auch als `reanchored` gemeldet wird.
     */
    private var reanchorPending = false

    /**
     * Ausgangspunkt der Tacho-Schätzung, solange eine unmögliche Zielmeldung verworfen wird:
     * letzter bestätigter Routen-km und Tacho-Stand beim ersten verworfenen Tick.
     */
    private var estimateBaseKm: Double? = null
    private var estimateBaseRideMeters: Double = 0.0

    fun reset() {
        lastRouteKm = null
        knownRouteDistanceMeters = null
        onRouteStreak = 0
        reanchorPending = false
        estimateBaseKm = null
    }

    /**
     * @param preferRoute ob der Nutzer Routen-Distanz als Pacing-Basis gewählt hat.
     * @param rideDistanceMeters Tacho-Distanz als Fallback.
     */
    fun update(
        nav: NavSnapshot,
        rideDistanceMeters: Double,
        preferRoute: Boolean
    ): ProgressResult {
        val routeDistance = nav.routeDistanceMeters

        if (!preferRoute || !nav.navigatingRoute || routeDistance == null || routeDistance <= 0.0) {
            // Keine Route im Spiel: sauber auf Tour-Distanz zurückfallen und den
            // Routen-Zustand verwerfen, damit ein späteres Anlegen neu bestätigt wird.
            // Hier IST die Tacho-Distanz die gewollte Quelle, also settled.
            reset()
            return ProgressResult(
                km = rideDistanceMeters / 1000.0,
                source = ProgressSource.RIDE,
                offRoute = false,
                reanchored = false,
                routeChanged = false,
                settled = true
            )
        }

        val reversed = nav.reversed
        val previousRouteDistance = knownRouteDistanceMeters
        val routeChanged = previousRouteDistance != null &&
            abs(previousRouteDistance - routeDistance) > routeChangeToleranceMeters
        if (routeChanged) {
            // Neue Route -> neu aufsetzen, aber den letzten Wert HALTEN, bis die neue
            // Route bestätigt ist. Eine frühere Fassung verwarf ihn hier; dann blieb bis
            // zur Bestätigung nur die Tacho-Distanz — nach einer Anreise zum Start etwa
            // 12 km zu viel, samt falschem Segment, drei Sekunden lang.
            onRouteStreak = 0
            reanchorPending = true
        }
        knownRouteDistanceMeters = routeDistance

        val dtd = nav.distanceToDestinationMeters
        // Etwas Spielraum über die Routenlänge hinaus: Wer an der Startlinie steht, bekommt
        // durch GPS-Streuung leicht eine Restdistanz knapp über der Routenlänge gemeldet
        // und galt sonst bis zum ersten gefahrenen Meter als off-route.
        val plausible = dtd != null && dtd >= 0.0 &&
            dtd <= routeDistance + startToleranceMeters
        val onRoute = nav.rejoinDistanceMeters == null && plausible

        val rejoining = nav.rejoinDistanceMeters != null
        if (!onRoute) {
            onRouteStreak = 0
            reanchorPending = true
            estimateBaseKm = null
            return holdOrFallback(rideDistanceMeters, offRoute = true, rejoining, routeChanged, reversed)
        }

        // Eine Restdistanz nahe null ohne vorherigen Ansatz ist mehrdeutig. Zwei Fälle, beide
        // am Gerät gesehen:
        //  - Rundkurs: Start und Ziel liegen am selben Ort. Am Start meldet der Karoo fast
        //    null — daraus wurde "am Ende der Route" und damit die Vorgabe des LETZTEN
        //    Segments (8-km-Rundkurs, Anzeige zeigte die Endwatt).
        //  - Abseits der Route meldet der Karoo 0 m, etwa aus einer Startaufstellung vor dem
        //    Routenbeginn (11,4-km-Zeitfahren, 50 km entfernt: Restdistanz 0, kein rejoin).
        //
        // Am Ziel kann nur sein, wer die Strecke auch gefahren ist. Solange weniger als
        // [endRequiresRiddenShare] der Routenlänge gefahren ist, gilt der Wert deshalb nicht
        // als Aussage: gezeigt wird der Streckenanfang, und weil der Stand ausdrücklich nicht
        // `settled` ist, legt der Verpflegungsplan seinen Bezugspunkt noch nicht fest (sonst
        // wären mit dem ersten Tick alle Gel-Punkte still abgehakt). Eine frühere Fassung
        // erlaubte den Ansatz am Ende schon nach 50 m — zu wenig für eine Startaufstellung.
        //
        // Dasselbe gilt NACH einem Ansatz, dann aber nur für einen Sprung: Am 26.09. stand der
        // Fahrer nach korrektem Ansatz bei km 0 etwas neben dem Start, der Karoo meldete
        // plötzlich 0 m Restdistanz (kein rejoin), und ein einziger Tick setzte bei 9,68 km an
        // — letztes Segment, bei 0 m Tacho. Der Zustand hing im Karoo bis zu einem Neustart.
        // Deshalb wird die Meldung verworfen und mit dem Tacho weitergerechnet, statt nur zu
        // halten: Bliebe sie bis ins Rennen, folgen die Segmente so der gefahrenen Strecke.
        // Eine normale Annäherung ans Ziel ist kein Sprung und bleibt unberührt.
        val atRouteEnd = dtd!! <= endAmbiguityMeters
        val routeNotRidden = rideDistanceMeters < routeDistance * endRequiresRiddenShare
        if (atRouteEnd && routeNotRidden) {
            val previous = lastRouteKm
            if (previous == null) {
                onRouteStreak = 0
                return beforeFirstAnchor(rideDistanceMeters, rejoining, offRoute = false, routeChanged, reversed)
            }
            val candidate = (routeDistance - dtd).coerceIn(0.0, routeDistance) / 1000.0
            if (abs(candidate - previous) > reanchorJumpKm) {
                // Bestätigungszähler bleibt stehen: Der Karoo meldet "auf der Route", nur der
                // Wert ist unmöglich. Kommt wieder ein echter Wert, gilt er sofort — sonst fiele
                // die Anzeige zwei Ticks lang von der Schätzung auf den alten Stand zurück.
                return estimateFromTacho(previous, rideDistanceMeters, routeDistance, routeChanged, reversed)
            }
        }
        estimateBaseKm = null

        onRouteStreak++
        if (onRouteStreak < confirmTicks) {
            // Wieder auf der Route, aber noch nicht bestätigt: ein einzelner Ausreißer darf
            // nicht anchoren. Bis dahin weiter halten.
            return holdOrFallback(rideDistanceMeters, offRoute = false, rejoining, routeChanged, reversed)
        }

        val candidateKm = (routeDistance - dtd).coerceIn(0.0, routeDistance) / 1000.0
        val previous = lastRouteKm
        val jumped = previous == null || abs(candidateKm - previous) > reanchorJumpKm
        val reanchored = reanchorPending || jumped

        lastRouteKm = candidateKm
        reanchorPending = false

        return ProgressResult(
            km = candidateKm,
            source = ProgressSource.ROUTE,
            offRoute = false,
            reanchored = reanchored,
            routeChanged = routeChanged,
            settled = true,
            reversed = reversed
        )
    }

    /**
     * Schätzung während einer verworfenen Zielmeldung: letzter bestätigter Routen-km plus die
     * seitdem gefahrene Tacho-Strecke, höchstens bis zum Routenende. Nicht `settled` — die
     * Verpflegung löst darauf nichts aus. [lastRouteKm] bleibt der bestätigte Wert.
     */
    private fun estimateFromTacho(
        confirmedKm: Double,
        rideDistanceMeters: Double,
        routeDistanceMeters: Double,
        routeChanged: Boolean,
        reversed: Boolean
    ): ProgressResult {
        if (estimateBaseKm == null) {
            estimateBaseKm = confirmedKm
            estimateBaseRideMeters = rideDistanceMeters
        }
        val ridden = (rideDistanceMeters - estimateBaseRideMeters).coerceAtLeast(0.0)
        val km = (estimateBaseKm!! + ridden / 1000.0).coerceAtMost(routeDistanceMeters / 1000.0)
        return ProgressResult(
            km = km,
            source = ProgressSource.ROUTE_ESTIMATED,
            offRoute = false,
            reanchored = false,
            routeChanged = routeChanged,
            settled = false,
            reversed = reversed,
            endReportRejected = true
        )
    }

    /**
     * Hält den letzten bestätigten Routen-km. Wurde noch nie angekoppelt, entscheidet
     * [beforeFirstAnchor].
     */
    private fun holdOrFallback(
        rideDistanceMeters: Double,
        offRoute: Boolean,
        rejoining: Boolean,
        routeChanged: Boolean,
        reversed: Boolean
    ): ProgressResult {
        val held = lastRouteKm
            ?: return beforeFirstAnchor(rideDistanceMeters, rejoining, offRoute, routeChanged, reversed)
        return ProgressResult(
            km = held,
            source = ProgressSource.ROUTE_FROZEN,
            offRoute = offRoute,
            reanchored = false,
            routeChanged = routeChanged,
            settled = false,
            reversed = reversed
        )
    }

    /**
     * Stand vor dem ersten Ansatz auf der Route — immer ausdrücklich nicht `settled`, weil
     * eigentlich auf die Route gewartet wird.
     *
     * **Vorstartzone** (bis [preStartMaxMeters] Tacho): gezeigt wird der Beginn der Route, also
     * die Vorgabe des ersten Segments. Grund ist die Startaufstellung: Bei einem Massenstart
     * steht man oft einige hundert Meter bis über einen Kilometer vor dem Routenbeginn, und wie
     * weit, weiß niemand vorher. Die Tacho-Distanz zählt diese Meter mit und wählte damit schon
     * vor dem Start ein späteres Segment. Wer seitlich auf die Route kommt, ist davon nicht
     * betroffen — dann meldet der Karoo einen echten Wert, und der Ansatz erfolgt dort.
     *
     * **Darüber** gilt wie bisher die Tacho-Distanz: nach einem Neustart der Extension mitten in
     * der Fahrt abseits der Route, oder wenn der Karoo gar keine Restdistanz liefert.
     *
     * @param rejoining der Karoo meldet einen Wiedereinstieg — nur dann heißt es in der
     *   Vorstartzone "Off-Route". In der Aufstellung vor dem Start ist man nicht abgekommen.
     * @param offRoute Kennzeichen für den Tacho-Rückfall jenseits der Vorstartzone.
     */
    private fun beforeFirstAnchor(
        rideDistanceMeters: Double,
        rejoining: Boolean,
        offRoute: Boolean,
        routeChanged: Boolean,
        reversed: Boolean
    ): ProgressResult = if (rideDistanceMeters <= preStartMaxMeters) {
        ProgressResult(
            km = 0.0,
            source = ProgressSource.ROUTE_PENDING,
            offRoute = rejoining,
            reanchored = false,
            routeChanged = routeChanged,
            settled = false,
            reversed = reversed
        )
    } else {
        ProgressResult(
            km = rideDistanceMeters / 1000.0,
            source = ProgressSource.RIDE,
            offRoute = offRoute,
            reanchored = false,
            routeChanged = routeChanged,
            settled = false,
            reversed = reversed
        )
    }

    companion object {
        /** Anzahl aufeinanderfolgender plausibler On-Route-Ticks vor dem Neuaufsatz. */
        const val DEFAULT_CONFIRM_TICKS = 3

        /**
         * Ab dieser Änderung der Routenlänge gilt die Route als gewechselt. 1 m (frühere
         * Fassung) war so knapp, dass schon Rundungsrauschen einen Neuaufsatz auslösen
         * konnte — und der hat zudem einen manuellen Segment-Skip verworfen.
         */
        const val DEFAULT_ROUTE_CHANGE_TOLERANCE_METERS = 50.0

        /** Spielraum der Restdistanz über die Routenlänge hinaus, siehe Startlinie. */
        const val DEFAULT_START_TOLERANCE_METERS = 50.0

        /**
         * So nah am Ziel gilt die Restdistanz am Anfang einer Fahrt als mehrdeutig: Bei
         * einem Rundkurs ist das schlicht der Startpunkt. Großzügig gewählt, weil der Karoo
         * vor dem Losfahren ohne Fahrtrichtung nur grob einrastet.
         */
        const val DEFAULT_END_AMBIGUITY_METERS = 250.0

        /**
         * Bis zu dieser Tacho-Strecke gilt vor dem ersten Ansatz der Beginn der Route (siehe
         * `beforeFirstAnchor`). Deckt jede realistische Startaufstellung ab; im schlimmsten Fall
         * gilt 3 km lang die Vorgabe des ersten Segments.
         */
        const val DEFAULT_PRE_START_MAX_METERS = 3_000.0

        /**
         * Anteil der Routenlänge, der gefahren sein muss, bevor eine Restdistanz nahe null ohne
         * vorherigen Ansatz als "am Ziel" gilt. 10 % Spielraum decken die Abweichung zwischen
         * Tacho und Routengeometrie — etwa beim Zieleinlauf eines Rundkurses oder nach einem
         * Neustart kurz vor dem Ziel.
         */
        const val DEFAULT_END_REQUIRES_RIDDEN_SHARE = 0.9

        /**
         * Ab dieser Differenz gilt ein Fortschrittswechsel als Sprung und nicht als
         * normaler Fahrfortschritt. 150 m sind bei 1 Hz auch bei 90 km/h (25 m/Tick) nie
         * regulär erreichbar.
         */
        const val DEFAULT_REANCHOR_JUMP_KM = 0.15
    }
}
