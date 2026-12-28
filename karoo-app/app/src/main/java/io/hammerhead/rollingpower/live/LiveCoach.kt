package io.hammerhead.rollingpower.live

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Wonach sich die Vorgabe richtet. */
enum class LiveStyle {
    /** Gleichmäßig bis ins Ziel, dort ist die Reserve aufgebraucht. */
    TIME_TRIAL,

    /** Obergrenze: was bis oben oder allein bis ins Ziel dauerhaft geht. */
    RACE
}

/** Alles, was ein Tick braucht. */
data class LiveInput(
    val nowMillis: Long,
    /** Sekunden seit dem vorigen Tick. */
    val seconds: Double,
    /** Eine Fahrt läuft, auch wenn sie gerade pausiert. */
    val rideActive: Boolean,
    val paused: Boolean,
    /** Eigene Leistung (3-s-Mittel), `null` = kein Wert. */
    val watts: Double?,
    /** `null`, solange weder CP noch FTP eingetragen sind. */
    val rider: Rider?,
    /** `null` = keine Verpflegungsmeldungen. */
    val supply: FuelSupply?,
    /** Fester Modus oder `null` für „nach Strecke“. */
    val style: LiveStyle?,
    val course: Course?,
    /** Position auf der Route in Metern, `null` solange unbekannt. */
    val meters: Double?,
    /** m/s, `null` = unbekannt. */
    val speed: Double?,
    /** Schon auf die Route angesetzt. Vorher, etwa auf der Anfahrt, steht [meters] auf dem Streckenanfang. */
    val anchored: Boolean = true,
    /** Abseits der Route, auch vermutlich: [meters] ist nur weitergezählt, das Höhenprofil gehört nicht zu dieser Straße. */
    val offRoute: Boolean = false,
    /** Die Vorgabe wird live gerechnet. Mit festem Plan laufen nur Reserve, Ankunft und Bergfeld mit. */
    val pacing: Boolean = true,
    /** Vorgabe des festen Plans in Watt, für das Bergfeld der Startwert am Fuß. */
    val planWatts: Double? = null,
    /** Anstieg laut Karoo, zählt nur, wenn die Strecke fehlt. */
    val freeClimb: FreeClimb? = null
)

/** Vorschau auf den nächsten Anstieg. */
data class ClimbPreview(val metersAhead: Double, val climb: Climb, val watts: Double, val seconds: Double)

/** Meldung an den Fahrer, noch ohne Text. */
sealed class LiveEvent {
    data class Started(
        val style: LiveStyle,
        val hillClimb: Boolean,
        val meters: Double,
        val climbs: Int,
        val watts: Double,
        val seconds: Double
    ) : LiveEvent()

    data class ClimbAhead(val preview: ClimbPreview) : LiveEvent()
    data class Fuel(val event: FuelEvent, val supply: FuelSupply) : LiveEvent()

    /** @param recoverBelowWatts CP in diesem Moment: Darunter erholt sich die Reserve. */
    data class ReserveLow(val percent: Double, val recoverBelowWatts: Double) : LiveEvent()
    data class Finale(val metersLeft: Double, val percent: Double, val watts: Double) : LiveEvent()
}

/** Ergebnis eines Ticks für Felder, Meldungen und Protokoll. */
data class LiveOutput(
    val status: Status,
    val style: LiveStyle? = null,
    val targetWatts: Int? = null,
    /** Die Vorgabe gilt bis zur Kuppe, nicht bis ins Ziel. */
    val toTop: Boolean = false,
    /** Meter und Sekunden bis zur Kuppe bzw. ins Ziel. */
    val goalMeters: Double? = null,
    val goalSeconds: Double? = null,
    /** Letzte Minute im Zeitfahren: Zahl egal, alles geben. */
    val allOut: Boolean = false,
    /** Rest der Reserve in Prozent der frischen W′. */
    val reservePercent: Double? = null,
    /** Eigene Leistung, ruhig genug zum Ablesen ([RecentPower]). */
    val smoothedWatts: Double? = null,
    /** Dieselbe Leistung für die Farbe und der Spielraum dazu als Anteil der Vorgabe. */
    val comparedWatts: Double? = null,
    val tolerance: Double = 0.0,
    /** Der Leistung nachlaufende Sauerstoffaufnahme in Watt, mit ihr rechnet die Reserve. */
    val oxygenWatts: Double? = null,
    val nextClimb: ClimbPreview? = null,
    val secondsLeft: Double? = null,
    /** Ändert sich an jedem Anstieg; Schnitte beginnen dann neu. */
    val section: String? = null,
    /** Was ansteht, solange die Fahrt noch nicht läuft. */
    val overview: LiveEvent.Started? = null,
    val fatigue: Double = 0.0,
    /** Verbrannte und gemeldete Kohlenhydrate in Gramm, `null` ohne Vorrat. */
    val carbsBurned: Double? = null,
    val carbsEaten: Double? = null,
    val events: List<LiveEvent> = emptyList(),
    /** Inhalt des Bergfelds. */
    val climb: ClimbView? = null
) {
    enum class Status { NO_PROFILE, NO_ROUTE, COMPUTING, READY, FINISHED }
}

/**
 * Führt durch die Fahrt: wählt den Modus, hält Reserve und Verpflegung nach, stößt alle paar Sekunden
 * die Suche nach der Vorgabe an, meldet, was der Fahrer wissen muss, und füllt das Bergfeld.
 *
 * ## Threads
 * Diese Klasse gehört dem Tick-Thread. Nur die eigentliche Suche läuft über [worker] woanders; hinein
 * gehen Kopien, heraus kommt ein unveränderliches Ergebnis über ein `@Volatile`-Feld. Im Test führt
 * [worker] alles sofort aus.
 */
class LiveCoach(private val worker: (() -> Unit) -> Unit = { it() }) {

    /** Stand für die Sicherung der Fahrt. */
    data class State(
        val fast: Double,
        val slow: Double,
        val oxygen: Double,
        val fatigue: Double,
        val fuel: FuelPlanner.State?,
        val arrival: ArrivalEstimator.State?,
        /** Länge der Route, zu der [arrival] und [announced] gehören. */
        val courseLength: Double?,
        val startWatts: Double?,
        /** Beginn der schon gemeldeten Anstiege in ganzen Metern. */
        val announced: List<Int>,
        val started: Boolean,
        val finale: Boolean,
        val finished: Boolean,
        /** Vor knapper Reserve ist schon gewarnt. */
        val reserveLow: Boolean,
        val climb: ClimbGuide.State? = null
    )

    /** Was je Profil und Strecke nur einmal gerechnet wird. */
    private class Prepared(val rider: Rider, val course: Course, val table: SpeedTable) {
        val solver = PaceSolver(course, table, rider)

        /** Kurze Wellen sind keine Anstiege, für die sich eine eigene Zahl lohnt. */
        val climbs: List<Climb> = course.climbs.filter { secondsAtCp(it) >= MIN_CLIMB_SECONDS }

        private fun secondsAtCp(climb: Climb): Double {
            var sum = 0.0
            for (i in course.cell(climb.start)..course.cell(climb.end - 1)) {
                sum += table.secondsPerMeter(1.0, course.grades[i]) * course.cellLength
            }
            return sum
        }

        /** Endet ein Anstieg kurz vor dem Ziel, gilt die Rechnung bis ins Ziel. */
        fun endsAtFinish(climb: Climb): Boolean = climb.end > course.length - FINISH_AFTER_CLIMB
    }

    private class Solved(
        val from: Prepared,
        val section: String,
        /** Stand von [ridden], als gerechnet wurde. */
        val atRidden: Double,
        val plan: PacePlan,
        /** Mittlere Vorgabe bis zum Ziel des Abschnitts. */
        val watts: Double,
        val seconds: Double,
        val preview: Pair<Climb, ClimbLimit>?
    ) {
        fun secondsLeft(ridden: Double): Double = max(seconds - (ridden - atRidden), 0.0)
    }

    /** Tempo-Tafel zum Profil. Sie hängt nicht an der Strecke. */
    @Volatile private var table: Pair<Rider, SpeedTable>? = null
    @Volatile private var prepared: Prepared? = null
    @Volatile private var solved: Solved? = null

    /** Für dieses Profil wird die Tafel gerade gerechnet. */
    @Volatile private var tabling: Rider? = null
    private var preparing: Pair<Rider, Course>? = null
    private var requestedAt: Long? = null
    private var requestedSection: String? = null

    private val energy = EnergyState()
    private val recent = RecentPower()
    private var recentSection: String? = null
    private var silentSeconds = 0.0
    private var altitudeFactor = 1.0
    private var fuel: FuelPlanner? = null
    private var fuelSupply: FuelSupply? = null
    private var fuelRider: Rider? = null
    private var restoredFuel: FuelPlanner.State? = null
    private var arrival: ArrivalEstimator? = null
    private var arrivalFor: Prepared? = null
    private var restoredArrival: Pair<Double, ArrivalEstimator.State>? = null

    /** Eigene Leistung für die Ankunftszeit, siehe [steadyPower]. `null`, solange der Leistungsmesser nichts gemeldet hat. */
    private var steadyWatts: Double? = null

    /** War die Sekunde davor schon auf der Strecke gefahren? Nur dann zählt der Weg dazwischen. */
    private var onTheMove = false

    /** Gefahrene Sekunden ohne Pausen. Restzeiten laufen darauf ab, eine Panne frisst sie nicht auf. */
    private var ridden = 0.0

    private var startWatts: Double? = null
    private var shownWatts: Int? = null
    private var shownSection: String? = null
    private var secondsLeft: Double? = null
    private val climbs = ClimbGuide()

    private var started = false
    private var finale = false
    private var finished = false
    private var reserveLow = false
    private val announced = LinkedHashSet<Int>()
    private var announcedFor: Double? = null

    private val history = RideHistory()

    fun reset() {
        solved = null
        requestedAt = null
        requestedSection = null
        energy.set(EnergyState())
        recent.clear()
        recentSection = null
        silentSeconds = 0.0
        altitudeFactor = 1.0
        fuel = null
        fuelSupply = null
        fuelRider = null
        restoredFuel = null
        arrival = null
        arrivalFor = null
        restoredArrival = null
        steadyWatts = null
        onTheMove = false
        ridden = 0.0
        startWatts = null
        shownWatts = null
        shownSection = null
        secondsLeft = null
        climbs.reset()
        started = false
        finale = false
        finished = false
        reserveLow = false
        announced.clear()
        announcedFor = null
        history.clear()
    }

    fun state(): State = State(
        fast = energy.fast,
        slow = energy.slow,
        oxygen = energy.oxygen,
        fatigue = energy.fatigue,
        fuel = fuel?.state() ?: restoredFuel,
        arrival = arrival?.state(),
        courseLength = announcedFor,
        startWatts = startWatts,
        announced = announced.toList(),
        started = started,
        finale = finale,
        finished = finished,
        reserveLow = reserveLow,
        climb = climbs.state()
    )

    /** @param restSeconds Pause zwischen Sicherung und jetzt, in der sich die Reserve erholt hat. */
    fun restore(state: State, restSeconds: Double, rider: Rider?) {
        reset()
        energy.set(EnergyState(state.fast, state.slow, state.oxygen, state.fatigue))
        if (rider != null && restSeconds > 0) {
            // In Schritten, damit Sauerstoffaufnahme und Erholung zusammenpassen.
            repeat(min(restSeconds / 10, 720.0).toInt()) { energy.step(rider, 0.0, 10.0, 1.0) }
        }
        restoredFuel = state.fuel
        if (state.courseLength != null && state.arrival != null) restoredArrival = state.courseLength to state.arrival
        announcedFor = state.courseLength
        announced += state.announced
        startWatts = state.startWatts
        started = state.started
        finale = state.finale
        finished = state.finished
        reserveLow = state.reserveLow
        state.climb?.let { climbs.restore(it) }
        // Der Anfang der Fahrt fehlt, daraus lässt sich keine Mindest-CP mehr ableiten.
        history.invalidate()
    }

    fun tick(input: LiveInput): LiveOutput {
        val rider = input.rider
            ?: return LiveOutput(LiveOutput.Status.NO_PROFILE, climb = climbs.without(ClimbView.Kind.NO_PROFILE))
        val recording = input.rideActive && !input.paused
        if (recording) ridden += input.seconds
        val ready = prepare(rider, input.course)
        // Vor dem Start zählt der Streckenanfang.
        val meters = input.meters ?: if (input.rideActive) null else 0.0

        updateEnergy(input, rider, ready?.course, meters)
        if (ready != null) {
            bindCourse(ready, input.rideActive)
            if (input.rideActive && input.anchored && meters != null) startOverIfBack(ready, meters)
            if (recording && meters != null) updateArrival(input, meters, rider)
        }
        onTheMove = ready != null && recording && meters != null && !input.offRoute

        val out = if (input.pacing) {
            pace(input, rider, ready, meters, recording)
        } else {
            secondsLeft = null
            output(LiveOutput.Status.NO_ROUTE, rider, emptyList())
        }
        return out.copy(climb = climbView(input, rider, ready, meters, recording))
    }

    /** Vorgabe, Restzeit, Verpflegung und Meldungen. */
    private fun pace(input: LiveInput, rider: Rider, ready: Prepared?, meters: Double?, recording: Boolean): LiveOutput {
        val events = mutableListOf<LiveEvent>()
        if (ready == null) {
            secondsLeft = null
            if (recording) tickFuel(input, rider, null, null, null, events)
            return output(if (input.course == null) LiveOutput.Status.NO_ROUTE else LiveOutput.Status.COMPUTING, rider, events)
        }

        val course = ready.course
        val style = styleOf(input, course)
        if (isFinished(input, course, meters)) {
            // Danach geht es nach Hause: keine Verpflegungsmeldungen mehr.
            finished = true
            return output(LiveOutput.Status.FINISHED, rider, events).copy(style = style)
        }

        val climb = if (style == LiveStyle.RACE && meters != null) {
            ready.climbs.firstOrNull { meters >= it.start && meters < it.end }
        } else {
            null
        }
        val toTop = climb != null && !ready.endsAtFinish(climb)
        val section = when {
            style == LiveStyle.TIME_TRIAL -> SECTION_TIME_TRIAL
            climb != null -> "climb-${climb.start.roundToInt()}"
            else -> SECTION_SOLO
        }
        if (recording) updateRecent(input, rider, style, section)
        if (meters != null) requestIfNeeded(input, ready, style, climb, toTop, section, meters, recording)

        val result = solved?.takeIf { it.from === ready && it.section == section }
            ?: fromPreview(ready, climb, section)
        val preview = result?.preview?.let { (next, limit) ->
            meters?.let { ClimbPreview(next.start - it, next, limit.watts, limit.seconds) }
        }?.takeIf { it.metersAhead > 0 }
        updateSecondsLeft(input, style, result, meters, recording)
        val watts = target(ready, style, result, section, meters, input.nowMillis)
        if (recording) {
            tickFuel(input, rider, ready, meters, secondsLeft, events)
            tickEvents(input, ready, style, result, preview, meters, rider, events)
        }

        val goalMeters = meters?.let { (if (toTop) climb!!.end else course.length) - it }
        val goalSeconds = if (toTop) {
            result?.secondsLeft(ridden)
        } else {
            secondsLeft
        }
        return output(if (watts == null) LiveOutput.Status.COMPUTING else LiveOutput.Status.READY, rider, events).copy(
            style = style,
            targetWatts = watts,
            smoothedWatts = recent.watts,
            comparedWatts = watts?.let { recent.comparedTo(it.toDouble()) },
            tolerance = recent.tolerance,
            toTop = toTop,
            goalMeters = goalMeters,
            goalSeconds = goalSeconds,
            allOut = style == LiveStyle.TIME_TRIAL && recording && (secondsLeft ?: 1e9) <= ALL_OUT_SECONDS,
            nextClimb = preview,
            section = section,
            overview = if (input.rideActive || result == null) null else overview(ready, style, result, meters ?: 0.0)
        )
    }

    private fun styleOf(input: LiveInput, course: Course): LiveStyle =
        input.style ?: if (course.isHillClimb) LiveStyle.TIME_TRIAL else LiveStyle.RACE

    private fun isFinished(input: LiveInput, course: Course, meters: Double?): Boolean =
        input.rideActive && meters != null && meters >= course.length - FINISH_METERS

    private fun climbView(
        input: LiveInput,
        rider: Rider,
        ready: Prepared?,
        meters: Double?,
        recording: Boolean
    ): ClimbView {
        val timeTrial = input.pacing && ready != null && styleOf(input, ready.course) == LiveStyle.TIME_TRIAL
        val step = ClimbGuide.Step(
            seconds = input.seconds,
            started = input.rideActive && input.anchored,
            riding = recording,
            offRoute = input.offRoute,
            q = input.watts?.let { it / rider.cp },
            speed = input.speed,
            target = (if (timeTrial) shownWatts?.toDouble() else input.planWatts)?.let { it / rider.cp }
        )
        val arrival = arrival
        val finished = ready != null && isFinished(input, ready.course, meters)
        if (ready != null && meters != null && arrival != null && !finished) {
            return climbs.onCourse(step, ready.course, ready.table, ready.climbs, meters, arrival, secondsLeft)
        }
        // Springt auch ein, solange die Strecke nur kurz fehlt, etwa weil der Karoo sie neu berechnet. Im Ziel
        // nicht: Für ihn geht der Berg dahinter oft noch ein Stück weiter.
        input.freeClimb?.takeIf { !finished }?.let { climb ->
            val table = tableFor(rider) ?: return climbs.without(ClimbView.Kind.COMPUTING)
            return climbs.onFreeClimb(step, table, climb)
        }
        return climbs.without(
            when {
                finished -> ClimbView.Kind.FINISHED
                ready != null -> ClimbView.Kind.NO_POSITION
                input.course != null -> ClimbView.Kind.COMPUTING
                else -> ClimbView.Kind.NO_ROUTE
            }
        )
    }

    private fun output(status: LiveOutput.Status, rider: Rider, events: List<LiveEvent>) = LiveOutput(
        status = status,
        reservePercent = energy.reserve(rider).coerceIn(0.0, 1.0) * 100,
        oxygenWatts = energy.oxygen,
        secondsLeft = secondsLeft,
        fatigue = energy.fatigue,
        carbsBurned = fuel?.burned,
        carbsEaten = fuel?.eaten,
        events = events
    )

    // ------------------------------------------------------------------
    // Vorbereiten
    // ------------------------------------------------------------------

    private fun prepare(rider: Rider, course: Course?): Prepared? {
        if (course == null) return null
        prepared?.let { if (it.rider == rider && it.course === course) return it }
        val wanted = rider to course
        if (preparing?.first != rider || preparing?.second !== course) {
            preparing = wanted
            worker { prepared = Prepared(rider, course, table?.takeIf { it.first == rider }?.second ?: makeTable(rider)) }
        }
        return prepared?.takeIf { it.rider == rider && it.course === course }
    }

    /** Tafel zum Profil, oder `null`, solange sie noch gerechnet wird. */
    private fun tableFor(rider: Rider): SpeedTable? {
        if (table?.first != rider && tabling != rider) {
            tabling = rider
            worker {
                makeTable(rider)
                tabling = null
            }
        }
        return table?.takeIf { it.first == rider }?.second
    }

    private fun makeTable(rider: Rider): SpeedTable = SpeedTable(rider).also { table = rider to it }

    /** Neue Strecke oder neues Profil: Alles, was daran hängt, beginnt neu. */
    private fun bindCourse(ready: Prepared, riding: Boolean) {
        if (arrivalFor === ready) return
        val before = arrivalFor
        val previous = arrival?.takeIf { riding }
        arrivalFor = ready
        arrival = freshArrival(ready).also { fresh ->
            val saved = restoredArrival
            restoredArrival = null
            // Das eigene Tempo gilt unterwegs auch auf einer neu berechneten Route und mit einem neuen Profil weiter.
            when {
                previous != null -> fresh.continueFrom(previous)
                saved != null && sameLength(saved.first, ready.course.length) -> fresh.restore(saved.second)
            }
        }
        // Mit anderer CP gilt auch ein anderes Startniveau.
        if (before != null && before.rider != ready.rider) startWatts = null
        if (announcedFor?.let { sameLength(it, ready.course.length) } != true) forgetProgress()
        announcedFor = ready.course.length
        requestedAt = null
    }

    /**
     * Zurück am Start, etwa nach dem Einfahren oder für die nächste Auffahrt: Die Strecke beginnt von vorn.
     * Das Tempo von vorhin gilt nicht mehr, und was angesagt wurde, liegt wieder vor dem Fahrer.
     */
    private fun startOverIfBack(ready: Prepared, meters: Double) {
        val before = arrival?.position ?: return
        if (meters > START_METERS || before - meters <= JUMP_METERS) return
        arrival = freshArrival(ready).also { it.jumpTo(meters) }
        forgetProgress()
        solved = null
        requestedAt = null
    }

    private fun forgetProgress() {
        announced.clear()
        finale = false
        finished = false
        startWatts = null
    }

    private fun freshArrival(ready: Prepared) =
        ArrivalEstimator(ready.course, ready.table, if (ready.course.isHillClimb) 1.0 else RACE_PACE)

    private fun sameLength(a: Double, b: Double) = abs(a - b) <= SAME_ROUTE_METERS

    // ------------------------------------------------------------------
    // Reserve und Ankunft
    // ------------------------------------------------------------------

    private fun updateEnergy(input: LiveInput, rider: Rider, course: Course?, meters: Double?) {
        if (course != null && meters != null) {
            altitudeFactor = EnergyModel.altitudeFactor(course.middles[course.cell(meters)], rider.altitude)
        }
        if (!input.rideActive || input.seconds <= 0) return
        val watts = input.watts ?: if (input.paused) 0.0 else return
        val over = energy.step(rider, watts, input.seconds, altitudeFactor)
        history.add(watts, altitudeFactor, input.seconds, over)
    }

    private fun updateRecent(input: LiveInput, rider: Rider, style: LiveStyle, section: String) {
        if (section != recentSection) {
            recentSection = section
            recent.restart()
        }
        val watts = input.watts
        if (watts == null) {
            silentSeconds += input.seconds
            return
        }
        if (silentSeconds > SILENT_SECONDS) recent.clear()
        silentSeconds = 0.0
        recent.add(watts, input.seconds, rider.cp, jumps = style == LiveStyle.TIME_TRIAL)
    }

    private fun updateArrival(input: LiveInput, meters: Double, rider: Rider) {
        val arrival = arrival ?: return
        val from = arrival.position
        when {
            // Nach Start, Pause oder Umleitung: Die Zeit dafür zählt nicht, also auch nicht der Weg.
            !onTheMove -> arrival.jumpTo(meters)
            input.seconds <= 0 -> Unit
            // Sprung auf der Route: nicht als gefahrene Strecke zählen.
            meters - from > max(JUMP_METERS, input.seconds * MAX_SPEED) || from - meters > JUMP_METERS -> arrival.jumpTo(meters)
            else -> {
                if (meters > from) input.watts?.let { steadyWatts = steadyPower(steadyWatts, it, input.seconds) }
                arrival.advance(meters, input.seconds, steadyWatts?.let { it / rider.cp })
            }
        }
    }

    private fun updateSecondsLeft(
        input: LiveInput,
        style: LiveStyle,
        result: Solved?,
        meters: Double?,
        recording: Boolean
    ) {
        secondsLeft = when {
            // Abseits der Route läuft die letzte Schätzung einfach weiter.
            meters == null -> secondsLeft?.let { if (recording) max(it - input.seconds, 0.0) else it }
            style == LiveStyle.TIME_TRIAL -> result?.secondsLeft(ridden) ?: arrival?.secondsLeft(meters)
            else -> arrival?.secondsLeft(meters)
        }
    }

    // ------------------------------------------------------------------
    // Vorgabe
    // ------------------------------------------------------------------

    private fun requestIfNeeded(
        input: LiveInput,
        ready: Prepared,
        style: LiveStyle,
        climb: Climb?,
        toTop: Boolean,
        section: String,
        meters: Double,
        recording: Boolean
    ) {
        val current = solved?.takeIf { it.from === ready && it.section == section }
        val waiting = requestedAt
        val age = waiting?.let { input.nowMillis - it }
        val sameRequest = requestedSection == section && waiting != null
        val interval = if (section == SECTION_SOLO) SOLO_INTERVAL_MS else SOLVE_INTERVAL_MS
        when {
            // Läuft noch; nur wenn sie verloren ging, neu anstoßen.
            sameRequest && current == null -> if (age!! < LOST_AFTER_MS) return
            current == null -> Unit
            !recording -> return
            age != null && age < interval -> return
            // Kurz vor der Kuppe wächst die Zahl ins Beliebige: Ab hier bleibt sie stehen.
            toTop && current.secondsLeft(ridden) < FREEZE_BEFORE_TOP -> return
        }
        requestedAt = input.nowMillis
        requestedSection = section

        val state = energy.copy()
        val arrival = arrival
        val paceClimb = arrival?.pace(ArrivalEstimator.CLIMB) ?: 1.0
        // Im Rennen täuscht der Windschatten: Allein gilt im Flachen das reine Modell.
        val paceFlat = if (style == LiveStyle.TIME_TRIAL) arrival?.pace(ArrivalEstimator.REST) ?: 1.0 else 1.0
        val next = if (style == LiveStyle.RACE && climb == null) ready.climbs.firstOrNull { it.start > meters } else null
        val at = ridden
        worker {
            val solver = ready.solver
            solved = if (toTop) {
                val limit = solver.climbLimit(state, meters, climb!!.end, paceClimb)
                Solved(ready, section, at, NO_PLAN, limit.watts, limit.seconds, null)
            } else {
                val plan = solver.timeTrial(state, meters, paceFlat, paceClimb)
                val preview = next?.let {
                    it to if (ready.endsAtFinish(it)) {
                        solver.timeTrial(state, it.start, paceFlat, paceClimb).let { p -> ClimbLimit(p.watts, p.seconds) }
                    } else {
                        solver.climbLimit(state, it.start, it.end, paceClimb)
                    }
                }
                Solved(ready, section, at, plan, plan.watts, plan.seconds, preview)
            }
        }
    }

    /** Am Fuß des Anstiegs gilt die Vorschau, bis die erste eigene Rechnung da ist. */
    private fun fromPreview(ready: Prepared, climb: Climb?, section: String): Solved? {
        val (next, limit) = solved?.takeIf { it.from === ready }?.preview ?: return null
        if (climb == null || next != climb) return null
        return Solved(ready, section, ridden, NO_PLAN, limit.watts, limit.seconds, null)
    }

    /** Vorgabe in ganzen Watt. Sie springt erst bei einem spürbaren Unterschied um. */
    private fun target(
        ready: Prepared,
        style: LiveStyle,
        result: Solved?,
        section: String,
        meters: Double?,
        now: Long
    ): Int? {
        if (result == null) {
            // Wechselt der Abschnitt, dauert die Rechnung einen Moment: so lange die alte Zahl.
            val justAsked = requestedAt?.let { now - it < KEEP_WHILE_SOLVING_MS } ?: false
            return shownWatts.takeIf { shownSection == section || justAsked }
        }
        val exact = if (style == LiveStyle.TIME_TRIAL) {
            val start = startWatts ?: result.watts.also { startWatts = it }
            val at = meters ?: return shownWatts
            ready.solver.targetAt(result.plan, at) * PaceSolver.timeTrialCap(start, result.watts, result.seconds)
        } else {
            result.watts
        }
        val shown = shownWatts
        if (shown == null || shownSection != section || abs(exact - shown) >= MIN_CHANGE_WATTS) {
            shownWatts = exact.roundToInt()
            shownSection = section
        }
        return shownWatts
    }

    // ------------------------------------------------------------------
    // Verpflegung und Meldungen
    // ------------------------------------------------------------------

    private fun tickFuel(
        input: LiveInput,
        rider: Rider,
        ready: Prepared?,
        meters: Double?,
        left: Double?,
        events: MutableList<LiveEvent>
    ) {
        val supply = input.supply
        if (supply == null || finished) return
        val planner = planner(supply, rider)
        val speed = input.speed ?: 0.0
        var steepest = 0.0
        var lowest = 0.0
        var climbIn: Double? = null
        var climbSeconds = 0.0
        if (ready != null && meters != null) {
            val course = ready.course
            for (i in course.cell(meters)..course.cell(meters + LOOK_AHEAD_METERS)) {
                steepest = max(steepest, course.grades[i])
                lowest = min(lowest, course.grades[i])
            }
            ready.climbs.firstOrNull { it.start > meters }?.let {
                climbIn = (it.start - meters) / max(speed, 2.0)
                climbSeconds = it.gain / CLIMB_RATE
            }
        }
        val event = planner.tick(
            dt = input.seconds,
            // Ohne Leistungsmesser zählt eine übliche Dauerleistung.
            watts = if (input.watts != null) energy.oxygen else UNKNOWN_POWER_Q * rider.cp,
            left = left,
            good = energy.oxygen < CALM_SHARE * energy.cp(rider, altitudeFactor) &&
                steepest < 0.05 && lowest > -0.04 && speed < FAST_SPEED,
            danger = speed > FAST_SPEED || lowest < -0.05,
            climbIn = climbIn,
            climbSeconds = climbSeconds
        )
        if (event != null) events += LiveEvent.Fuel(event, supply)
    }

    /** Ändern sich Vorrat oder Profil unterwegs, bleibt gezählt, was schon verbraucht ist. */
    private fun planner(supply: FuelSupply, rider: Rider): FuelPlanner {
        fuel?.let { if (fuelSupply == supply && fuelRider == rider) return it }
        val old = fuel
        val oldSupply = fuelSupply
        val fresh = FuelPlanner(supply, rider.cp, rider.riderKg)
        if (old != null && oldSupply != null) {
            val state = old.state()
            val drunk = (oldSupply.bottles * oldSupply.portionsPerBottle - state.portions) * oldSupply.portionMl
            fresh.restore(
                state.copy(
                    portions = max(supply.bottles * supply.portionsPerBottle - (drunk / supply.portionMl).roundToInt(), 0),
                    gels = max(supply.gels - (oldSupply.gels - state.gels), 0),
                    caffeineGels = max(supply.caffeineGels - (oldSupply.caffeineGels - state.caffeineGels), 0)
                )
            )
        } else {
            restoredFuel?.let { fresh.restore(it) }
            restoredFuel = null
        }
        fuel = fresh
        fuelSupply = supply
        fuelRider = rider
        return fresh
    }

    private fun tickEvents(
        input: LiveInput,
        ready: Prepared,
        style: LiveStyle,
        result: Solved?,
        preview: ClimbPreview?,
        meters: Double?,
        rider: Rider,
        events: MutableList<LiveEvent>
    ) {
        if (meters == null || result == null) return
        val course = ready.course
        val percent = energy.reserve(rider).coerceIn(0.0, 1.0) * 100
        val left = course.length - meters

        if (!started) {
            started = true
            // Nach langer Anfahrt ohne Route wäre „Start“ falsch.
            if (meters < START_WITHIN_METERS || meters < 0.1 * course.length) {
                events += overview(ready, style, result, meters)
            }
        }

        if (style == LiveStyle.RACE && preview != null && preview.climb.gain >= ANNOUNCE_GAIN) {
            val speed = input.speed ?: 0.0
            val key = preview.climb.start.roundToInt()
            if (preview.metersAhead <= max(ANNOUNCE_METERS, speed * ANNOUNCE_SECONDS) && announced.add(key)) {
                events += LiveEvent.ClimbAhead(preview)
            }
        }

        val low = if (style == LiveStyle.RACE) LOW_RACE_PERCENT else LOW_TIME_TRIAL_PERCENT
        if (percent > low + REARM_PERCENT) reserveLow = false
        if (!reserveLow && percent < low && (secondsLeft ?: 0.0) > QUIET_BEFORE_FINISH) {
            reserveLow = true
            events += LiveEvent.ReserveLow(percent, energy.cp(rider, altitudeFactor))
        }

        val finaleAt = if (course.length >= LONG_COURSE) FINALE_METERS else FINALE_METERS / 2
        if (style == LiveStyle.RACE && !finale && left <= finaleAt && course.length > 2 * finaleAt) {
            finale = true
            // Erst kurz vor dem Ziel auf die Route gekommen: Dann ist die Meldung überholt.
            if (left > 0.7 * finaleAt && percent >= FINALE_PERCENT && result.section == SECTION_SOLO) {
                events += LiveEvent.Finale(left, percent, result.watts)
            }
        }
    }

    private fun overview(ready: Prepared, style: LiveStyle, result: Solved, meters: Double) = LiveEvent.Started(
        style = style,
        hillClimb = ready.course.isHillClimb,
        meters = ready.course.length - meters,
        climbs = ready.climbs.count { it.end > meters },
        // Im Zeitfahren zählt, womit es losgeht, nicht der Schnitt über die ganze Strecke.
        watts = shownWatts?.toDouble()?.takeIf { style == LiveStyle.TIME_TRIAL } ?: result.watts,
        seconds = secondsLeft ?: result.seconds
    )

    // ------------------------------------------------------------------
    // Nach der Fahrt
    // ------------------------------------------------------------------

    /**
     * Mindest-CP dieser Fahrt, falls mehr geleistet wurde, als die eingetragenen Werte erlauben.
     * Rechnet im Hintergrund; [done] kommt vom Rechen-Thread und nur, wenn es etwas zu sagen gibt.
     */
    fun checkProfile(rider: Rider, done: (minimumCp: Double) -> Unit) {
        if (!history.valid || history.overdraft < OVERDRAFT_SHARE * rider.wPrime) return
        val watts = history.watts.copyOf()
        val altitude = history.altitude.copyOf()
        val count = history.count
        worker {
            val cp = MinimumCp.of(rider, watts, altitude, count, RideHistory.STEP_SECONDS)
            // Weit darüber war es eher ein Messfehler als die Form.
            if (cp > rider.cp * 1.005 && cp < rider.cp * 1.2) done(cp)
        }
    }

    /** Leistung der ganzen Fahrt in 5-s-Schritten, nur für die Mindest-CP. */
    private class RideHistory {
        var watts = FloatArray(1024)
            private set
        var altitude = FloatArray(1024)
            private set
        var count = 0
            private set
        var valid = true
            private set

        /** Joule, die es laut Rechnung nicht mehr gab. */
        var overdraft = 0.0
            private set

        private var work = 0.0
        private var altitudeSum = 0.0
        private var seconds = 0.0

        fun clear() {
            count = 0
            valid = true
            overdraft = 0.0
            work = 0.0
            altitudeSum = 0.0
            seconds = 0.0
        }

        fun invalidate() {
            valid = false
        }

        fun add(power: Double, altitudeFactor: Double, dt: Double, over: Double) {
            overdraft += over
            if (!valid) return
            work += power * dt
            altitudeSum += altitudeFactor * dt
            seconds += dt
            while (seconds >= STEP_SECONDS) {
                if (count >= MAX_STEPS) {
                    valid = false
                    return
                }
                if (count == watts.size) {
                    watts = watts.copyOf(count * 2)
                    altitude = altitude.copyOf(count * 2)
                }
                val share = STEP_SECONDS / seconds
                watts[count] = (work / seconds).toFloat()
                altitude[count] = (altitudeSum / seconds).toFloat()
                count++
                work *= 1 - share
                altitudeSum *= 1 - share
                seconds -= STEP_SECONDS
            }
        }

        companion object {
            const val STEP_SECONDS = 5.0

            /** 24 Stunden. */
            private const val MAX_STEPS = 17_280
        }
    }

    companion object {
        const val SECTION_TIME_TRIAL = "tt"
        const val SECTION_SOLO = "solo"

        private const val SOLVE_INTERVAL_MS = 10_000L

        /** Allein bis ins Ziel ändert sich nur langsam, die Rechnung ist aber die längste. */
        private const val SOLO_INTERVAL_MS = 20_000L
        private const val LOST_AFTER_MS = 15_000L
        private const val KEEP_WHILE_SOLVING_MS = 3_000L

        private const val MIN_CLIMB_SECONDS = 100.0
        private const val FINISH_AFTER_CLIMB = 2_000.0
        private const val FREEZE_BEFORE_TOP = 60.0
        private const val FINISH_METERS = 30.0
        private const val ALL_OUT_SECONDS = 75.0
        private const val MIN_CHANGE_WATTS = 2.0

        /** So lange ohne Leistungswert, und der alte Schnitt sagt nichts mehr über jetzt. */
        private const val SILENT_SECONDS = 15.0

        private const val RACE_PACE = 0.95
        private const val JUMP_METERS = 150.0
        private const val MAX_SPEED = 25.0

        /** So nah am Start gilt eine Rückkehr als neuer Anfang. Der Karoo erkennt die Route erst nach 15 bis 30 s wieder. */
        private const val START_METERS = 500.0

        /** So weit darf die Länge derselben Route nach einem Neustart abweichen. */
        private const val SAME_ROUTE_METERS = 100.0

        private const val LOOK_AHEAD_METERS = 200.0
        private const val CALM_SHARE = 0.95

        /** 50 km/h: Da gehören beide Hände an den Lenker. */
        private const val FAST_SPEED = 14.0

        /** Höhenmeter je Sekunde, rund 1000 je Stunde: grobe Dauer eines Anstiegs. */
        private const val CLIMB_RATE = 0.28
        private const val UNKNOWN_POWER_Q = 0.65

        private const val START_WITHIN_METERS = 1_500.0
        private const val ANNOUNCE_GAIN = 60.0
        private const val ANNOUNCE_METERS = 300.0
        private const val ANNOUNCE_SECONDS = 45.0
        private const val LOW_RACE_PERCENT = 20.0
        private const val LOW_TIME_TRIAL_PERCENT = 6.0
        private const val REARM_PERCENT = 15.0
        private const val QUIET_BEFORE_FINISH = 180.0
        private const val LONG_COURSE = 30_000.0
        private const val FINALE_METERS = 10_000.0
        private const val FINALE_PERCENT = 40.0
        private const val OVERDRAFT_SHARE = 0.02

        private val NO_PLAN = PacePlan(DoubleArray(0), 0.0, 0.0)
    }
}
