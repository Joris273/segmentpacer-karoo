package io.hammerhead.rollingpower.pacing

import kotlin.math.abs
import kotlin.math.max

/** Woher der gemeldete Kilometerstand stammt. */
enum class ProgressSource {
    /** Tacho-Distanz der Fahrt. */
    RIDE,

    /** Bestätigter Fortschritt entlang der Route. */
    ROUTE,

    /** Letzter bestätigter Routenfortschritt wird kurz gehalten (Off-Route oder unbestätigt). */
    ROUTE_FROZEN,

    /**
     * Route geladen, aber noch nie darauf angesetzt — etwa in der Startaufstellung vor dem
     * Routenbeginn oder am Start eines Rundkurses, wo die Restdistanz nichts aussagt.
     * Gezeigt wird der Streckenanfang (km 0).
     */
    ROUTE_PENDING,

    /**
     * Der Karoo liefert gerade keinen brauchbaren Routenstand — abseits der Route, GPS- oder
     * Navigationsausfall, unmögliche Zielmeldung. Ab dem letzten bestätigten Routen-km wird mit
     * der Tacho-Strecke weitergerechnet.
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
     * Der Kilometerstand taugt zum Auslösen von Meldungen: bestätigter Routenfortschritt, dessen
     * Fortschreibung über den Tacho, oder die Tacho-Distanz selbst, wenn sie die gewollte Quelle
     * ist. `false` heißt: Es wird noch auf die Route gewartet, oder der Wert wird nur kurz gehalten.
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
     * nicht erreicht haben kann.
     */
    val endReportRejected: Boolean = false,
    /**
     * Unklar, ob das Rad noch auf der Route ist: Der Karoo meldet plötzlich das Ziel. So beginnt es, wenn man
     * umdreht oder abbiegt, der Rückweg kommt erst Sekunden später. Hängt die Meldung, geht es auf der Route
     * weiter, und nach [RouteProgressTracker.DOUBT_METERS] ist `uncertain` wieder `false`.
     */
    val uncertain: Boolean = false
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
    val reversed: Boolean = false,
    /** `NavigatingRoute.name` — unterscheidet eine andere Route von einer neu berechneten. */
    val routeName: String? = null
)

/**
 * Bestimmt den Pacing-Kilometerstand und behandelt Off-Route, Signalausfall und Wiedereinstieg.
 *
 * Kernanforderung: Nach einem Rerouting muss das Pacing für den **Rest der Route** stimmen,
 * auch wenn der Wiedereinstieg an einer anderen Stelle erfolgt als der Ausstieg. Deshalb
 * darf der Fortschritt beim Re-Anchor ausdrücklich **auch rückwärts** springen — eine
 * Vorwärts-Monotonie wäre hier falsch.
 *
 * `routeDistance - distanceToDestination` ist genau die richtige Quelle dafür: der Wert ist
 * ein *absoluter* Fortschritt entlang der Route und damit unabhängig davon, wo der Fahrer
 * wieder aufgesetzt hat.
 *
 * ## Wenn der Karoo nichts Brauchbares meldet
 *
 * Kurze Aussetzer (bis [holdMeters]) werden gehalten, damit eine Unterführung nicht das Segment
 * wechselt. Danach zählt der Tacho weiter. Früher blieb der Kilometer beliebig lange stehen: Auf
 * einer Umleitung, im Tunnel oder nach beendeter Navigation kam dann **kein einziges Gel** mehr.
 *
 * Steht ein GPS-Ausfall fest, entfällt das Halten: Dann zählt sofort die Strecke, die der
 * [DistanceBridge] misst.
 *
 * Bis zum nächsten bestätigten Routenstand läuft der Kilometer dabei nie zurück.
 *
 * Springt der gemeldete Fortschritt ohne vorheriges Off-Route weiter, als der Tacho hergibt
 * (falsche Runde, Gegenrichtung auf derselben Straße), gilt der neue Stand erst, wenn er
 * [jumpConfirmMeters] lang im Gleichschritt mit dem Tacho mitläuft. Nach Tunnel und Neustart ist
 * der Spielraum größer, siehe [uncountedMeters].
 */
class RouteProgressTracker(
    private val confirmTicks: Int = DEFAULT_CONFIRM_TICKS,
    private val routeChangeToleranceMeters: Double = DEFAULT_ROUTE_CHANGE_TOLERANCE_METERS,
    private val reanchorJumpKm: Double = DEFAULT_REANCHOR_JUMP_KM,
    private val startToleranceMeters: Double = DEFAULT_START_TOLERANCE_METERS,
    private val endAmbiguityMeters: Double = DEFAULT_END_AMBIGUITY_METERS,
    private val preStartMaxMeters: Double = DEFAULT_PRE_START_MAX_METERS,
    private val endRequiresRiddenShare: Double = DEFAULT_END_REQUIRES_RIDDEN_SHARE,
    private val holdMeters: Double = DEFAULT_HOLD_METERS,
    private val jumpConfirmMeters: Double = DEFAULT_JUMP_CONFIRM_METERS
) {
    /** Was eine Fortsetzung der Fahrt nach einem Neustart wissen muss. */
    data class State(
        val routeKm: Double?,
        val atRideMeters: Double,
        val routeDistanceMeters: Double?,
        val routeName: String?,
        val routeStartRideMeters: Double,
        val offRouteRideMeters: Double
    )

    /** Rahmendaten eines Ticks mit geladener (oder eben noch geladener) Route. */
    private class Tick(
        val rideMeters: Double,
        val routeDistanceMeters: Double,
        /** Brauchbare Restdistanz, `null` wenn sie fehlt oder eingefroren ist. */
        val dtdMeters: Double?,
        val rejoining: Boolean,
        val offRoute: Boolean,
        val routeChanged: Boolean,
        val reversed: Boolean
    )

    // Letzter bestätigter Routenfortschritt und der Tacho-Stand dazu — Basis jeder Schätzung.
    private var lastRouteKm: Double? = null
    private var lastConfirmedRideMeters: Double = 0.0

    /**
     * So viel weiter vorn darf der nächste Routenstand liegen, weil seit dem letzten Ansatz nicht
     * alles gezählt wurde: Ohne GPS ist die Strecke nur geschätzt, während eines Neustarts lief
     * gar nichts mit.
     */
    private var uncountedMeters: Double = 0.0
    private var lastBridgedMeters: Double? = null

    /** Zuletzt gemeldeter Kilometer auf der Route, bestätigt oder geschätzt. */
    private var shownKm: Double = 0.0

    private var knownRouteDistanceMeters: Double? = null
    private var knownRouteName: String? = null
    private var knownReversed: Boolean = false
    private var onRouteStreak = 0

    /**
     * Steht auf `true`, solange ein bestätigter Neuaufsatz aussteht — gesetzt bei
     * Off-Route und bei Routenwechsel, gelöscht erst beim erfolgreichen Anchor. Muss über
     * das Bestätigungsfenster hinweg erhalten bleiben, damit der Tick, der tatsächlich
     * anchort, auch als `reanchored` gemeldet wird.
     */
    private var reanchorPending = false

    /** Länge der Route geändert, seitdem noch nicht wieder angesetzt. */
    private var routeChangeUnconfirmed = false

    // Verdächtiger Sprung im laufenden Betrieb: Ausgangspunkt für den Vergleich mit dem Tacho.
    private var pendingJumpKm: Double? = null
    private var pendingJumpRideMeters: Double = 0.0
    private var pendingJumpStreak: Int = 0

    /**
     * Audit H3: Ausgangspunkt für die auf *dieser* Route gefahrene Strecke. Wird gesetzt,
     * sobald eine Route nach einer routenlosen Phase oder nach einem Routenwechsel startet;
     * zusätzlich werden Off-Route-Anreisemeter abgezogen, damit eine Anfahrt zum Start eines
     * Rundkurses den Rundkurs-Startschutz nicht aushebelt.
     */
    private var hasSeenNoRoute: Boolean = false
    private var routeStartRideMeters: Double = 0.0
    private var offRouteRideMeters: Double = 0.0
    private var lastOffRouteRideMeters: Double? = null

    /** Eine unmögliche Zielmeldung wird gerade verworfen. */
    private var endReportActive: Boolean = false

    /** Seit dem letzten Ansatz ist das GPS ausgefallen; gilt, bis die Route wieder bestätigt ist. */
    private var gpsLostSinceAnchor: Boolean = false

    // Letzte Restdistanz und der Tacho-Stand, seit dem sie sich nicht mehr geändert hat.
    private var lastDtdMeters: Double? = null
    private var lastDtdSinceRideMeters: Double = 0.0

    /** Tacho-Stand, seit dem der Karoo vor dem ersten Ansatz gar nichts mehr sagt. */
    private var silentSinceRideMeters: Double? = null

    fun reset() {
        lastRouteKm = null
        lastConfirmedRideMeters = 0.0
        uncountedMeters = 0.0
        lastBridgedMeters = null
        shownKm = 0.0
        knownRouteDistanceMeters = null
        knownRouteName = null
        knownReversed = false
        onRouteStreak = 0
        reanchorPending = false
        routeChangeUnconfirmed = false
        clearPendingJump()
        hasSeenNoRoute = false
        startRouteAt(0.0)
        endReportActive = false
        gpsLostSinceAnchor = false
        lastDtdMeters = null
        lastDtdSinceRideMeters = 0.0
        silentSinceRideMeters = null
    }

    fun state(): State = State(
        routeKm = lastRouteKm,
        atRideMeters = lastConfirmedRideMeters,
        routeDistanceMeters = knownRouteDistanceMeters,
        routeName = knownRouteName,
        routeStartRideMeters = routeStartRideMeters,
        offRouteRideMeters = offRouteRideMeters
    )

    /** @param uncountedMeters höchstens gefahrene Strecke zwischen [state] und jetzt. */
    fun restore(state: State, uncountedMeters: Double = 0.0) {
        reset()
        this.uncountedMeters = uncountedMeters
        lastRouteKm = state.routeKm
        shownKm = state.routeKm ?: 0.0
        lastConfirmedRideMeters = state.atRideMeters
        knownRouteDistanceMeters = state.routeDistanceMeters
        knownRouteName = state.routeName
        routeStartRideMeters = state.routeStartRideMeters
        offRouteRideMeters = state.offRouteRideMeters
    }

    /**
     * @param preferRoute ob der Nutzer Routen-Distanz als Pacing-Basis gewählt hat.
     * @param rideDistanceMeters Tacho-Distanz des Karoo — zugleich der Kilometer, wenn keine Route gilt.
     * @param bridgedMeters ohne GPS selbst gezählte Strecke, siehe [DistanceBridge]. Sie zählt nur
     *   auf der Route mit: Bei Tour-Distanz soll der Plan zur Anzeige des Karoo passen. Wächst
     *   sie, ist das GPS weg, und auch die Restdistanz des Karoo steht still.
     */
    fun update(
        nav: NavSnapshot,
        rideDistanceMeters: Double,
        preferRoute: Boolean,
        bridgedMeters: Double = 0.0
    ): ProgressResult {
        val tacho = if (rideDistanceMeters.isFinite()) rideDistanceMeters.coerceAtLeast(0.0) else 0.0
        if (!preferRoute) return onRideDistance(tacho)
        val ride = tacho + bridgedMeters
        val newlyBridged = bridgedMeters - (lastBridgedMeters ?: bridgedMeters)
        lastBridgedMeters = bridgedMeters
        if (newlyBridged > 0.0) {
            gpsLostSinceAnchor = true
            uncountedMeters += newlyBridged
        }

        val routeDistance = nav.routeDistanceMeters
            ?.takeIf { nav.navigatingRoute && it.isFinite() && it > 0.0 }
            ?: return withoutNavigation(ride, tacho)

        val routeChanged = detectRouteChange(nav, routeDistance, ride)
        val dtd = freshDistanceToDestination(nav.distanceToDestinationMeters, ride)
        val rejoining = nav.rejoinDistanceMeters != null
        // Etwas Spielraum über die Routenlänge hinaus: Wer an der Startlinie steht, bekommt
        // durch GPS-Streuung leicht eine Restdistanz knapp über der Routenlänge gemeldet
        // und galt sonst bis zum ersten gefahrenen Meter als off-route.
        val beyondStart = dtd != null && dtd > routeDistance + startToleranceMeters
        val tick = Tick(
            rideMeters = ride,
            routeDistanceMeters = routeDistance,
            dtdMeters = dtd,
            rejoining = rejoining,
            offRoute = rejoining || beyondStart,
            routeChanged = routeChanged,
            reversed = nav.reversed
        )

        if (dtd == null || tick.offRoute) {
            countApproach(tick)
            onRouteStreak = 0
            clearPendingJump()
            endReportActive = false
            // Nur nach echtem Off-Route darf der Wiedereinstieg überall liegen. Fehlte bloß die
            // Restdistanz, muss der nächste Wert zum gefahrenen Weg passen.
            if (tick.offRoute) reanchorPending = true
            return holdOrEstimate(tick)
        }
        lastOffRouteRideMeters = null

        val candidateKm = (routeDistance - dtd).coerceIn(0.0, routeDistance) / 1000.0
        val previous = lastRouteKm
        if (dtd <= endAmbiguityMeters) {
            val routeNotRidden = riddenOnRouteMeters(ride) < routeDistance * endRequiresRiddenShare
            if (previous == null) {
                if (routeNotRidden) {
                    onRouteStreak = 0
                    clearPendingJump()
                    return beforeFirstAnchor(tick)
                }
            } else if (isImpossibleEnd(candidateKm, previous, routeNotRidden, tick)) {
                // Bestätigungszähler bleibt stehen: Der Karoo meldet "auf der Route", nur der
                // Wert ist unmöglich. Kommt wieder ein echter Wert, gilt er sofort — sonst fiele
                // die Anzeige zwei Ticks lang von der Schätzung auf den alten Stand zurück.
                endReportActive = true
                return estimateAfterEndReport(tick)
            }
        }
        endReportActive = false

        onRouteStreak++
        if (onRouteStreak < confirmTicks) {
            // Wieder auf der Route, aber noch nicht bestätigt: ein einzelner Ausreißer darf
            // nicht anchoren. Bis dahin weiter halten.
            return holdOrEstimate(tick)
        }

        if (previous != null && !reanchorPending) {
            val routeDeltaMeters = abs(candidateKm - previous) * 1000.0
            val uncounted = if (candidateKm > previous) uncountedMeters else 0.0
            val explained = drivenSinceAnchor(ride) + uncounted + reanchorJumpKm * 1000.0
            if (routeDeltaMeters > explained && !isJumpConfirmed(candidateKm, ride)) {
                return holdOrEstimate(tick)
            }
        }
        clearPendingJump()

        val reanchored = reanchorPending || previous == null ||
            abs(candidateKm - previous) > reanchorJumpKm
        // Wieder am Start, etwa für die zweite Auffahrt: Gefahren sind damit nur die ersten Meter. Sonst gälte schon
        // die nächste falsche Zielmeldung.
        if (reanchored && candidateKm * 1000.0 <= START_ZONE_METERS) startRouteAt(ride - candidateKm * 1000.0)
        lastRouteKm = candidateKm
        shownKm = candidateKm
        // Der Tacho-Stand, zu dem dieser Wert ankam: Friert die Restdistanz ein, darf die Basis
        // nicht mit jedem Tick weiterwandern — die Strecke seither ginge der Schätzung verloren.
        lastConfirmedRideMeters = lastDtdSinceRideMeters
        uncountedMeters = 0.0
        reanchorPending = false
        routeChangeUnconfirmed = false
        gpsLostSinceAnchor = false
        silentSinceRideMeters = null

        return ProgressResult(
            km = candidateKm,
            source = ProgressSource.ROUTE,
            offRoute = false,
            reanchored = reanchored,
            routeChanged = routeChanged,
            settled = true,
            reversed = tick.reversed
        )
    }

    // ------------------------------------------------------------------
    // Route und Restdistanz einordnen
    // ------------------------------------------------------------------

    /** Hier IST die Tacho-Distanz die gewollte Quelle, also `settled`. */
    private fun onRideDistance(tacho: Double): ProgressResult {
        reset()
        hasSeenNoRoute = true
        return ProgressResult(
            km = tacho / 1000.0,
            source = ProgressSource.RIDE,
            offRoute = false,
            reanchored = false,
            routeChanged = false,
            settled = true
        )
    }

    /**
     * Gerade wird keine Route navigiert. War die Fahrt noch nie auf einer, zählt der Tacho. Sonst
     * bleibt der Routenbezug des Plans bestehen: Ein kurzer Aussetzer oder ein versehentlicher
     * Tipp auf „Navigation beenden“ warf den Kilometer früher auf die Tacho-Distanz — samt
     * falschem Segment und fälschlich abgehakter Gels.
     */
    private fun withoutNavigation(ride: Double, tacho: Double): ProgressResult {
        val routeDistance = knownRouteDistanceMeters
        if (lastRouteKm == null || routeDistance == null) return onRideDistance(tacho)
        onRouteStreak = 0
        clearPendingJump()
        endReportActive = false
        lastDtdMeters = null
        // Im Ziel ist die Route für den Karoo zu Ende. Neu geladen beginnt sie dort, wo man gerade steht.
        if (lastRouteKm!! * 1000.0 >= routeDistance - startToleranceMeters) reanchorPending = true
        return holdOrEstimate(
            Tick(
                rideMeters = ride,
                routeDistanceMeters = routeDistance,
                dtdMeters = null,
                rejoining = false,
                offRoute = false,
                routeChanged = false,
                reversed = knownReversed
            )
        )
    }

    private fun detectRouteChange(nav: NavSnapshot, routeDistance: Double, ride: Double): Boolean {
        val previousDistance = knownRouteDistanceMeters
        val previousName = knownRouteName
        val otherRoute = previousDistance != null && previousName != null &&
            nav.routeName != null && nav.routeName != previousName
        val changed = otherRoute || (
            previousDistance != null &&
                abs(previousDistance - routeDistance) > routeChangeToleranceMeters
            )
        if (previousDistance == null && hasSeenNoRoute) {
            // Route wurde während laufender Fahrt (z. B. nach Anreise) neu geladen.
            startRouteAt(ride)
            hasSeenNoRoute = false
        }
        if (changed) {
            onRouteStreak = 0
            reanchorPending = true
            clearPendingJump()
            endReportActive = false
            lastDtdMeters = null
            startRouteAt(ride)
            // Gleiche Route mit neuer Länge: den letzten Wert halten, bis der neue bestätigt ist —
            // gerechnet ab hier. Eine andere Route (anderer Name) hat mit dem alten Kilometer
            // nichts zu tun: Nach der Anreise auf Route A beginnt Route B bei null.
            lastConfirmedRideMeters = ride
            lastRouteKm = if (otherRoute || lastRouteKm == null) null else shownKm
            routeChangeUnconfirmed = lastRouteKm != null
        }
        knownRouteDistanceMeters = routeDistance
        nav.routeName?.let { knownRouteName = it }
        knownReversed = nav.reversed
        return changed
    }

    /**
     * Restdistanz, sofern sie lebt. Bleibt sie über [holdMeters] gefahrener Strecke unverändert —
     * ohne GPS schon beim ersten Meter —, ist sie eingefroren und zählt wie nicht vorhanden. Nahe
     * null gilt das nicht: Diesen Fall behandelt die Zielprüfung.
     */
    private fun freshDistanceToDestination(raw: Double?, ride: Double): Double? {
        val dtd = raw?.takeIf { it.isFinite() && it >= 0.0 }
        val last = lastDtdMeters
        if (dtd == null || last == null || abs(dtd - last) >= DTD_CHANGE_METERS) {
            lastDtdMeters = dtd
            lastDtdSinceRideMeters = ride
            return dtd
        }
        if (dtd <= endAmbiguityMeters) return dtd
        val limit = if (gpsLostSinceAnchor) 0.0 else holdMeters
        return dtd.takeIf { ride - lastDtdSinceRideMeters <= limit }
    }

    /** Anreisemeter abseits der Route vor dem ersten Ansatz zählen nicht als gefahrene Route. */
    private fun countApproach(tick: Tick) {
        if (lastRouteKm != null) return
        if (!tick.offRoute) {
            lastOffRouteRideMeters = null
            return
        }
        lastOffRouteRideMeters?.let {
            if (tick.rideMeters > it) offRouteRideMeters += tick.rideMeters - it
        }
        lastOffRouteRideMeters = tick.rideMeters
    }

    private fun startRouteAt(ride: Double) {
        routeStartRideMeters = ride
        offRouteRideMeters = 0.0
        lastOffRouteRideMeters = null
    }

    private fun riddenOnRouteMeters(ride: Double): Double =
        (ride - routeStartRideMeters - offRouteRideMeters).coerceAtLeast(0.0)

    private fun drivenSinceAnchor(ride: Double): Double =
        (ride - lastConfirmedRideMeters).coerceAtLeast(0.0)

    // ------------------------------------------------------------------
    // Sprünge und Zielmeldungen prüfen
    // ------------------------------------------------------------------

    /**
     * Läuft der neue Stand lange genug im Gleichschritt mit dem Tacho? Ein auf den Rückweg
     * gesprungener Abgleich zählt beim Weiterfahren rückwärts, eine hängende Zielmeldung gar
     * nicht — beides wird nie bestätigt.
     */
    private fun isJumpConfirmed(candidateKm: Double, ride: Double): Boolean {
        val startKm = pendingJumpKm
        if (startKm != null) {
            val routeAdvance = (candidateKm - startKm) * 1000.0
            val tachoAdvance = ride - pendingJumpRideMeters
            if (abs(routeAdvance - tachoAdvance) <= reanchorJumpKm * 1000.0) {
                pendingJumpStreak++
                return pendingJumpStreak >= confirmTicks && tachoAdvance >= jumpConfirmMeters
            }
        }
        pendingJumpKm = candidateKm
        pendingJumpRideMeters = ride
        pendingJumpStreak = 1
        return false
    }

    private fun clearPendingJump() {
        pendingJumpKm = null
        pendingJumpStreak = 0
    }

    /**
     * Der Karoo meldet „am Ziel“, obwohl die Strecke nicht gefahren sein kann (am Gerät gesehen:
     * 0 m Restdistanz kurz nach dem Start, danach über die ganze Fahrt).
     *
     * Audit H3: Hängt die Meldung einmal, darf nach 90 % der Strecke nicht blind ans Ende
     * gesprungen werden — erst wenn die Tacho-Schätzung selbst das Ziel erreicht.
     */
    private fun isImpossibleEnd(
        candidateKm: Double,
        previousKm: Double,
        routeNotRidden: Boolean,
        tick: Tick
    ): Boolean {
        val byTachoMeters = previousKm * 1000.0 + drivenSinceAnchor(tick.rideMeters)
        if (endReportActive && byTachoMeters < tick.routeDistanceMeters - endAmbiguityMeters) return true
        return routeNotRidden && abs(candidateKm - previousKm) > reanchorJumpKm
    }

    // ------------------------------------------------------------------
    // Halten und schätzen
    // ------------------------------------------------------------------

    /**
     * Hält den letzten Kilometer ein kurzes Stück und schreibt ihn dann über den Tacho fort.
     *
     * Die Restdistanz des Karoo hilft abseits der Route nicht: Sie enthält den Weg zurück, den er
     * gerade vorschlägt. Wer der ausgeschilderten Umleitung folgt statt diesem Vorschlag, bekäme
     * mit jeder Neuberechnung einen Sprung. Am Gerät gesehen: 4,6 km Rückweg, während die Strecke
     * 250 m daneben parallel lief — der Kilometer fiel um einen ganzen zurück.
     */
    private fun holdOrEstimate(tick: Tick): ProgressResult {
        if (lastRouteKm == null) return beforeFirstAnchor(tick)
        // Nach einer Längenänderung ist unsicher, wie gut der alte Kilometer noch passt: Dann wird
        // erst nach der Strecke fortgeschrieben, in der sonst längst neu angesetzt wäre.
        val holdLimit = when {
            routeChangeUnconfirmed -> preStartMaxMeters
            gpsLostSinceAnchor -> 0.0
            else -> holdMeters
        }
        val estimate = drivenSinceAnchor(tick.rideMeters) > holdLimit
        if (estimate) advanceByTacho(tick)
        return ProgressResult(
            km = shownKm,
            source = if (estimate) ProgressSource.ROUTE_ESTIMATED else ProgressSource.ROUTE_FROZEN,
            offRoute = tick.offRoute,
            reanchored = false,
            routeChanged = tick.routeChanged,
            settled = estimate,
            reversed = tick.reversed
        )
    }

    /** Letzter bestätigter Kilometer plus gefahrene Strecke, höchstens bis zum Routenende. */
    private fun advanceByTacho(tick: Tick) {
        val meters = (lastRouteKm ?: 0.0) * 1000.0 + drivenSinceAnchor(tick.rideMeters)
        shownKm = max(shownKm, meters.coerceAtMost(tick.routeDistanceMeters) / 1000.0)
    }

    /**
     * Schätzung während einer verworfenen Zielmeldung. Im Stand am Start bleibt sie unverbindlich
     * (`settled = false`), damit dort nichts abgehakt wird.
     */
    private fun estimateAfterEndReport(tick: Tick): ProgressResult {
        advanceByTacho(tick)
        return ProgressResult(
            km = shownKm,
            source = ProgressSource.ROUTE_ESTIMATED,
            offRoute = false,
            reanchored = false,
            routeChanged = tick.routeChanged,
            settled = drivenSinceAnchor(tick.rideMeters) >= ESTIMATE_SETTLE_METERS,
            reversed = tick.reversed,
            endReportRejected = true,
            uncertain = drivenSinceAnchor(tick.rideMeters) < DOUBT_METERS
        )
    }

    /**
     * Stand vor dem ersten Ansatz auf der Route.
     *
     * **Vorstartzone** (bis [preStartMaxMeters] auf der Route): gezeigt wird der Beginn der Route,
     * also die Vorgabe des ersten Segments. Grund ist die Startaufstellung: Bei einem Massenstart
     * steht man oft einige hundert Meter bis über einen Kilometer vor dem Routenbeginn, und wie
     * weit, weiß niemand vorher. Die Tacho-Distanz zählt diese Meter mit und wählte damit schon
     * vor dem Start ein späteres Segment. Wer seitlich auf die Route kommt, ist davon nicht
     * betroffen — dann meldet der Karoo einen echten Wert, und der Ansatz erfolgt dort.
     * "Off-Route" heißt es dort nur, wenn der Karoo ausdrücklich einen Wiedereinstieg meldet: In
     * der Aufstellung vor dem Start ist man nicht abgekommen.
     *
     * **Darüber** gilt die seit Routenbeginn gefahrene Tacho-Strecke — zunächst unverbindlich. Sagt
     * der Karoo auch danach weder „abseits“ noch eine Restdistanz (Navigation ohne Abbiegehinweise,
     * hängende 0-m-Meldung), kommt nichts Besseres mehr, und der Verpflegungsplan darf ihr folgen.
     */
    private fun beforeFirstAnchor(tick: Tick): ProgressResult {
        val ridden = riddenOnRouteMeters(tick.rideMeters)
        val waiting = ridden <= preStartMaxMeters
        return ProgressResult(
            km = if (waiting) 0.0 else ridden / 1000.0,
            source = if (waiting) ProgressSource.ROUTE_PENDING else ProgressSource.RIDE,
            offRoute = if (waiting) tick.rejoining else tick.offRoute,
            reanchored = false,
            routeChanged = tick.routeChanged,
            settled = !waiting && isRouteSilent(tick),
            reversed = tick.reversed
        )
    }

    private fun isRouteSilent(tick: Tick): Boolean {
        if (tick.offRoute || onRouteStreak > 0) {
            silentSinceRideMeters = null
            return false
        }
        val since = silentSinceRideMeters
        if (since == null) {
            silentSinceRideMeters = tick.rideMeters
            return false
        }
        return tick.rideMeters - since >= jumpConfirmMeters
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
         * So weit hinter dem Start gilt eine Rückkehr noch als neuer Anfang. Am Gerät erkennt der Karoo die Route
         * erst nach 15 bis 30 Sekunden Fahrt wieder.
         */
        const val START_ZONE_METERS = 500.0

        /** So weit ist nach einer unmöglichen Zielmeldung offen, ob man noch auf der Route fährt. */
        const val DOUBT_METERS = 1_000.0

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

        /** So weit wird der letzte Kilometer ohne brauchbare Meldung gehalten, bevor der Tacho zählt. */
        const val DEFAULT_HOLD_METERS = 300.0

        /** So lange muss ein verdächtiger Sprung im Gleichschritt mit dem Tacho laufen. */
        const val DEFAULT_JUMP_CONFIRM_METERS = 500.0

        /**
         * Ab dieser gefahrenen Strecke seit dem letzten Anker gilt die Schätzung bei hängender
         * Zielmeldung als verbindlich, damit der 0-m-Fehler nicht den gesamten Verpflegungsplan
         * stumm schaltet (Audit H3).
         */
        const val ESTIMATE_SETTLE_METERS = 100.0

        /** Kleinere Änderungen der Restdistanz sind Rauschen. */
        private const val DTD_CHANGE_METERS = 1.0
    }
}
