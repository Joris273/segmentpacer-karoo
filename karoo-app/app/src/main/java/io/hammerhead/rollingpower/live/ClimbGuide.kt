package io.hammerhead.rollingpower.live

import kotlin.math.abs
import kotlin.math.max

/** Anstieg, den der Karoo selbst erkannt hat. Er zählt, wenn keine Route mit Höhenprofil geladen ist. */
data class FreeClimb(val metersLeft: Double, val gainLeft: Double)

/** Inhalt des Bergfelds, noch ohne Text. */
data class ClimbView(
    val kind: Kind,
    /** Sekunden für die Anzeige, schon ruhig und gerundet. */
    val seconds: Int? = null,
    /** [seconds] ist auf 5 s genau, sonst auf ganze Minuten. */
    val fine: Boolean = false,
    /** Nummer des Anstiegs auf der Strecke, ab 1, und ihre Zahl. `null` und 0 ohne Strecke. */
    val number: Int? = null,
    val count: Int = 0,
    /** Meter bis zur Kuppe, zum Fuß des nächsten Anstiegs oder ins Ziel. */
    val meters: Double? = null,
    /** Höhenmeter bis zur Kuppe. */
    val gain: Double? = null,
    /** Länge des nächsten Anstiegs. */
    val length: Double? = null,
    /** Mittlere Steigung: am Berg bis zur Kuppe, sonst die des nächsten Anstiegs. */
    val grade: Double? = null,
    /** Nur fürs Protokoll: gerechnete Sekunden, erwartete Leistung (Anteil der CP) und Eichung. */
    val estimate: Double? = null,
    val expected: Double? = null,
    val pace: Double? = null
) {
    enum class Kind {
        TO_TOP, TO_CLIMB, TO_FINISH,

        /** Ab hier gibt es keine Zahl. */
        NO_PROFILE, COMPUTING, NO_POSITION, FINISHED, NO_ROUTE
    }
}

/**
 * Das Bergfeld: Welcher Anstieg gilt, wie lange dauert es noch bis oben, und sonst bis zum nächsten.
 *
 * Es gibt nichts vor und bewertet nichts. Gezählt wird nur, was wirklich hinauf gefahren wird: Im Stand, in
 * der Pause, beim Zurückrollen, abseits der Route und bei einem Sprung auf ihr bleibt alles stehen. Was ein
 * Anstieg lehrt, gilt auf den nächsten weiter ([ClimbMemory]).
 *
 * Gehört wie [LiveCoach] dem Tick-Thread.
 */
class ClimbGuide {

    /** Ein Takt. Leistungen als Anteil der CP. */
    class Step(
        /** Sekunden seit dem vorigen Takt. */
        val seconds: Double,
        /** Die Fahrt hat begonnen, vorher ist alles Vorschau. */
        val started: Boolean,
        /** Sie läuft und ist nicht pausiert. */
        val riding: Boolean,
        /** Abseits der Route, siehe [LiveInput.offRoute]. */
        val offRoute: Boolean,
        /** Eigene Leistung, `null` ohne Wert. */
        val q: Double?,
        /** m/s, `null` = unbekannt. */
        val speed: Double?,
        /** Vorgabe im Zeitfahren und im festen Plan: Sie ist am Fuß die beste Annahme. */
        val target: Double?
    )

    /** Stand für die Sicherung der Fahrt. */
    data class State(
        /** Beginn des Anstiegs auf der Strecke, `null` dazwischen und ohne Strecke. */
        val climbStart: Double?,
        val timer: ClimbTimer.State?,
        /** Leistung mal Zeit und Zeit auf den steilen Stücken dieses Anstiegs. */
        val work: Double,
        val seconds: Double,
        /** Was die Anstiege davor gelehrt haben. */
        val memory: ClimbMemory
    ) {
        /** Siehe [ClimbMemory.forProfile]. */
        fun forProfile(cp: Double, time: Double) =
            copy(timer = timer?.forProfile(cp, time), work = work * cp, memory = memory.forProfile(cp, time))
    }

    /** Tafel zum Profil, mit dem hier alles gerechnet ist. */
    private var table: SpeedTable? = null

    private var timer: ClimbTimer? = null

    /** Startwert von [timer]. */
    private var timerStart = 0.0

    /** Anstieg der Strecke, zu dem [timer] gehört. */
    private var active: Climb? = null

    /** [timer] gehört zu einem Anstieg, den der Karoo erkannt hat. */
    private var free = false

    /** Bis hierher ist der Weg gezählt: Meter auf der Strecke, ohne Strecke minus Meter bis oben. */
    private var at = 0.0

    /** Der vorige Takt lief auf demselben Anstieg. Nur dann gehört der Weg zur Zeit dazwischen. */
    private var counting = false

    /** Nach einem Neustart steht die Position noch auf dem gesicherten Stand, bis der Karoo sie bestätigt. */
    private var resuming = false

    /** Sekunden, seit sich [at] nicht mehr bewegt, obwohl gefahren wird. */
    private var waited = 0.0

    /** Umgedreht: Es geht von der Kuppe weg, [at] ist der tiefste Punkt. */
    private var returning = false

    /** Der vorige Takt lief abseits der Route. */
    private var wasOffRoute = false

    // Leistung mal Zeit und Zeit auf den steilen Stücken dieses Anstiegs.
    private var work = 0.0
    private var seconds = 0.0

    /** Was die Anstiege vor diesem gelehrt haben. */
    private var memory = ClimbMemory()

    // Steigung ohne Höhenprofil, gemessen über das letzte Stück.
    private var mark: FreeClimb? = null
    private var markGrade = 0.0

    private val countdown = Countdown()
    private var counted: Any? = null

    /** Stand, der noch auf seinen Anstieg wartet, siehe [begin]. */
    private var restored: State? = null

    fun reset() {
        leave()
        memory = ClimbMemory()
        table = null
        restored = null
        counted = null
    }

    fun state(): State = restored ?: State(active?.start, timer?.state()?.takeIf { active != null }, work, seconds, memory)

    fun restore(state: State) {
        reset()
        // Geht derselbe Anstieg weiter, übernimmt ihn [begin]. Sonst ist er vorbei, und der nächste lernt von ihm.
        memory = state.memory.with(state.work, state.seconds, state.timer)
        restored = state
    }

    /**
     * Auf der Strecke bei [meters].
     *
     * @param finishSeconds Zeit bis ins Ziel, falls das Zielfeld eine eigene zeigt.
     */
    fun onCourse(
        step: Step,
        course: Course,
        table: SpeedTable,
        climbs: List<Climb>,
        meters: Double,
        arrival: ArrivalEstimator,
        finishSeconds: Double?
    ): ClimbView {
        adopt(table)
        // Am Fuß springt die Position um ein paar Meter: Wer einmal am Berg ist, bleibt dort.
        val climb = active?.takeIf { it in climbs && meters > it.start - HOLD_METERS && meters < it.end }
            ?: climbs.firstOrNull { meters >= it.start && meters < it.end }
        if (climb == null) {
            leave()
            return between(step, course, climbs, meters, arrival, finishSeconds)
        }
        val grade = course.grades[course.cell(meters)]
        // Zurück am Fuß: Das war nur Einfahren und sagt nichts über die Auffahrt, die jetzt kommt.
        if (isReturning(meters) && meters < climb.start + FOOT_METERS) leave(learn = false)
        if (climb != active || isStale(step, meters)) begin(climb, course, table, step, meters, grade)
        ride(step, meters, grade)
        val timer = timer!!
        return view(
            step,
            estimate = timer.secondsLeft(course, meters, climb.end, step.speed ?: timer.companionSpeed),
            metersLeft = climb.end - meters,
            gainLeft = max(course.heightAt(climb.end) - course.heightAt(meters), 0.0)
        ).copy(number = climbs.indexOf(climb) + 1, count = climbs.size)
    }

    /** Ohne Strecke: Der Karoo hat selbst einen Anstieg erkannt. */
    fun onFreeClimb(step: Step, table: SpeedTable, climb: FreeClimb): ClimbView {
        adopt(table)
        val position = -climb.metersLeft
        // Liegt die Kuppe plötzlich weiter weg, ist es der nächste Anstieg.
        if (!free || position < at - JUMP_METERS || isStale(step, position)) {
            mark = climb
            markGrade = climb.gainLeft / max(climb.metersLeft, 1.0)
            begin(null, null, table, step, position, markGrade)
        }
        updateMark(climb)
        ride(step, position, markGrade)
        val timer = timer!!
        val estimate = timer.secondsLeft(climb.metersLeft, climb.gainLeft, step.speed ?: timer.companionSpeed)
        return view(step, estimate, climb.metersLeft, climb.gainLeft)
    }

    /** Gerade gibt es nichts zu zählen. Ein begonnener Anstieg der Strecke geht danach weiter, im Ziel ist er vorbei. */
    fun without(kind: ClimbView.Kind): ClimbView {
        if (free || kind == ClimbView.Kind.FINISHED) leave()
        counting = false
        counted = null
        return ClimbView(kind)
    }

    private fun between(
        step: Step,
        course: Course,
        climbs: List<Climb>,
        meters: Double,
        arrival: ArrivalEstimator,
        finishSeconds: Double?
    ): ClimbView {
        move(step, meters, continues = counted != null)
        val next = climbs.indexOfFirst { it.start > meters }
        if (next < 0) {
            val estimate = finishSeconds ?: arrival.secondsLeft(meters)
            return ClimbView(
                ClimbView.Kind.TO_FINISH,
                seconds = calm(course.length, estimate, step, Countdown.FINE_BETWEEN),
                fine = countdown.fine,
                meters = course.length - meters,
                estimate = estimate
            )
        }
        val climb = climbs[next]
        val estimate = arrival.secondsBetween(meters, climb.start)
        return ClimbView(
            ClimbView.Kind.TO_CLIMB,
            seconds = calm(climb.start, estimate, step, Countdown.FINE_BETWEEN),
            fine = countdown.fine,
            number = next + 1,
            count = climbs.size,
            meters = climb.start - meters,
            length = climb.length,
            grade = climb.gain / climb.length,
            estimate = estimate
        )
    }

    private fun view(step: Step, estimate: Double, metersLeft: Double, gainLeft: Double): ClimbView {
        val timer = timer!!
        return ClimbView(
            ClimbView.Kind.TO_TOP,
            seconds = calm(ClimbView.Kind.TO_TOP, estimate, step, Countdown.FINE_ON_CLIMB),
            fine = countdown.fine,
            meters = metersLeft,
            gain = gainLeft,
            grade = gainLeft / max(metersLeft, 1.0),
            estimate = estimate,
            expected = timer.expected,
            pace = timer.pace
        )
    }

    /** @param target worauf gezählt wird. Ein neues Ziel beginnt frisch, statt sich vom alten her zu nähern. */
    private fun calm(target: Any, estimate: Double, step: Step, fineBelow: Double): Int {
        if (!step.started || target != counted) countdown.reset()
        counted = target
        val ridden = if (isMoving(step)) step.seconds else 0.0
        // Steht die Position fest, ist auch die Rechnung von vorhin: Dann läuft nur die Uhr.
        return countdown.update(estimate, ridden, fineBelow, follow = waited == 0.0)
    }

    // ------------------------------------------------------------------
    // Zählen auf dem Anstieg
    // ------------------------------------------------------------------

    /**
     * Mit einem neuen Profil geht es weiter, als hätte es von Anfang an gegolten: Umgerechnet wird nur, was an ihm
     * hängt, der Anteil der CP und die Zeit des Vergleichsfahrers.
     */
    private fun adopt(table: SpeedTable) {
        val old = this.table
        this.table = table
        if (old == null || old.rider == table.rider) return
        val watts = (timer?.expected ?: memory.power ?: ClimbTimer.START_Q) * old.rider.cp
        val cp = old.rider.cp / table.rider.cp
        val time = old.speed(watts, TYPICAL_GRADE) / table.speed(watts, TYPICAL_GRADE)
        restored = restored?.forProfile(cp, time)
        memory = memory.forProfile(cp, time)
        work *= cp
        timerStart *= cp
        timer = timer?.let { before ->
            ClimbTimer(table, share = before.share, mean = before.mean, before = memory).apply { restore(before.state().forProfile(cp, time)) }
        }
        counted = null
    }

    /** Es ist noch kaum etwas gefahren: Dann gilt der jeweils neueste Startwert. */
    private fun isStale(step: Step, position: Double): Boolean {
        val timer = timer ?: return true
        return when {
            timer.ridden == 0.0 -> !counting || position <= at
            // Beginnt die Strecke von vorn, ist die Vorgabe erst nach dem ersten Meter fertig.
            else -> timer.ridden < FRESH_SECONDS && step.target != null &&
                (timer.share != GradeShare.GUIDED || abs(startValue(step) - timerStart) > FRESH_CHANGE)
        }
    }

    /** Erwartete Leistung am Fuß. */
    private fun startValue(step: Step): Double =
        (step.target ?: memory.power ?: ClimbTimer.START_Q).coerceIn(START_MIN, START_MAX)

    /** @param climb Anstieg auf [course], beides `null` ohne Strecke: Dann zählt nur die mittlere Steigung [grade]. */
    private fun begin(climb: Climb?, course: Course?, table: SpeedTable, step: Step, position: Double, grade: Double) {
        // Fehlt die Strecke, wartet ihr Anstieg: Nach einer neuen Route oder einem Neustart ist sie gleich wieder da.
        if (climb == null && active != null) restored = state()
        // Rollt das Rad vor dem ersten Meter noch, wird nur der Startwert erneuert, und die Zahl bleibt ruhig.
        val onlyRefreshed = counting && climb == active && timer?.ridden == 0.0
        if (!onlyRefreshed) counted = null
        leave()
        val saved = restored
        if (climb != null || saved?.climbStart == null) restored = null
        val resumed = saved?.takeIf { climb != null && it.climbStart != null && abs(it.climbStart - climb.start) < 1 }
        // Der Anstieg ist noch nicht vorbei: Was er lehrt, zählt erst an seinem Ende.
        if (resumed != null) memory = resumed.memory

        active = climb
        free = climb == null
        at = position
        val start = startValue(step)
        timerStart = start
        val share = resumed?.timer?.share ?: if (step.target != null) GradeShare.GUIDED else GradeShare.FREE
        val mean = if (climb != null && course != null) share.meanOn(climb, course, table, start) else share.at(grade)
        val fresh = ClimbTimer(table, start, step.speed ?: (1 / table.secondsPerMeter(start, grade)), share, mean, memory)
        resumed?.timer?.let {
            fresh.restore(it)
            work = resumed.work
            seconds = resumed.seconds
            resuming = true
        }
        timer = fresh
    }

    private fun leave(learn: Boolean = true) {
        if (learn) memory = memory.with(work, seconds, timer?.state())
        active = null
        free = false
        timer = null
        counting = false
        resuming = false
        waited = 0.0
        returning = false
        work = 0.0
        seconds = 0.0
    }

    private fun isMoving(step: Step): Boolean = step.riding && (step.speed == null || step.speed >= MIN_SPEED)

    /** Ein paar Meter zurück sind nur die Ortung. Einmal umgedreht, bleibt es dabei, bis es wieder vorwärts geht. */
    private fun isReturning(position: Double): Boolean =
        if (returning) position <= at else position < at - HOLD_METERS

    /**
     * Schreibt die Position fort. Hält die App sie bei einem Aussetzer kurz fest, vergeht Zeit ohne Weg;
     * danach darf der nächste Schritt entsprechend größer sein.
     *
     * @param continues der vorige Takt gehört dazu.
     * @return gefahrene Meter, `null` wenn Weg und Zeit nicht zusammengehören.
     */
    private fun move(step: Step, position: Double, continues: Boolean): Double? {
        val meters = position - at
        val jump = meters > max(JUMP_METERS, (waited + step.seconds) * MAX_SPEED) || meters < -JUMP_METERS
        if (jump) countdown.reset()
        val turned = returning
        returning = isReturning(position)
        if (jump || turned || returning || !continues) {
            at = position
            waited = 0.0
            timer?.dropWaiting()
            return null
        }
        if (!isMoving(step)) return null
        if (meters <= 0) {
            waited += step.seconds
            return 0.0
        }
        at = position
        waited = 0.0
        return meters
    }

    /** Zählt Weg, Zeit und Leistung seit dem vorigen Takt. */
    private fun ride(step: Step, position: Double, grade: Double) {
        // Nach Fuß, Pause, Umleitung oder Neustart: Die Zeit dafür zählt nicht, also auch nicht der Weg.
        if (resuming && position == at) return
        // Hinter dem weitesten Punkt wird vielleicht gerade umgedreht: Rollen sagt nichts über die Leistung am Berg.
        val q = step.q.takeIf { position >= at }
        val meters = move(step, position, continues = counting && !resuming)
        resuming = false
        val learning = !step.offRoute && !wasOffRoute
        wasOffRoute = step.offRoute
        if (!learning) {
            // Die Zahl läuft weiter, aber das Höhenprofil gehört nicht zu dieser Straße.
            timer!!.dropWaiting()
        } else if (meters != null) {
            timer!!.advance(meters, step.seconds, grade, q)
            if (q != null && grade > PaceSolver.CLIMB_GRADE) {
                work += q * step.seconds
                seconds += step.seconds
            }
        }
        counting = step.riding
    }

    private fun updateMark(climb: FreeClimb) {
        val from = mark ?: return
        val meters = from.metersLeft - climb.metersLeft
        if (abs(meters) < MARK_METERS) return
        // Verlegt der Karoo die Kuppe, sagt der Unterschied nichts über die Steigung.
        if (meters in MARK_METERS..JUMP_METERS) markGrade = (from.gainLeft - climb.gainLeft) / meters
        mark = climb
    }

    companion object {
        private const val HOLD_METERS = 50.0

        /** Nach dem Wenden erkennt der Karoo die Route erst wieder, wenn man schon ein Stück im Berg ist. */
        private const val FOOT_METERS = 500.0
        private const val JUMP_METERS = 150.0
        private const val MAX_SPEED = 25.0

        /** m/s. Darunter steht man. */
        private const val MIN_SPEED = 0.5
        private const val MARK_METERS = 50.0

        /** Für den Vergleich zweier Profile: Am Berg macht die Steigung dabei kaum etwas aus. */
        private const val TYPICAL_GRADE = 0.06

        private const val START_MIN = 0.4
        private const val START_MAX = 1.3

        /** So lange darf eine deutlich andere Vorgabe den Startwert noch ersetzen. */
        private const val FRESH_SECONDS = 20.0
        private const val FRESH_CHANGE = 0.03
    }
}
