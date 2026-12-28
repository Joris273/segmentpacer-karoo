package io.hammerhead.rollingpower.live

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Was die bisherigen Anstiege dieser Fahrt gelehrt haben. */
data class ClimbMemory(
    /** Leistung (Anteil der CP) mal Sekunden und die Sekunden dazu, beides nur von steilen Stücken. */
    val work: Double = 0.0,
    val seconds: Double = 0.0,
    /** Gefahrene Zeit und die des Vergleichsfahrers, siehe [ClimbTimer]. */
    val real: Double = 0.0,
    val model: Double = 0.0,
    /** Dasselbe von Anstiegen ohne Leistungsmesser. */
    val blindReal: Double = 0.0,
    val blindModel: Double = 0.0
) {
    /** Mittlere Leistung an den Bergen, `null` vor dem ersten. */
    val power: Double? get() = if (seconds > 0) work / seconds else null

    /** Ein Anstieg mehr. Weniger als eine Minute sagt nichts über den nächsten. */
    fun with(work: Double, seconds: Double, timer: ClimbTimer.State?): ClimbMemory {
        val learned = if (seconds < MIN_SECONDS) this else copy(work = this.work + work, seconds = this.seconds + seconds)
        return when {
            timer == null || timer.real < MIN_SECONDS || !timer.isPlausible -> learned
            timer.power == null -> learned.copy(blindReal = blindReal + timer.real, blindModel = blindModel + timer.model)
            // Ab jetzt gilt ein anderer Startwert, dazu passt das ohne Leistungsmesser Gelernte nicht mehr.
            else -> learned.copy(real = real + timer.real, model = model + timer.model, blindReal = 0.0, blindModel = 0.0)
        }
    }

    /**
     * Dasselbe nach einem Wechsel des Profils: Getretene Watt und gefahrene Zeit bleiben, wie sie waren. Ohne
     * Leistungsmesser Gelerntes hängt an der alten Annahme und fällt weg.
     *
     * @param cp alte CP durch neue.
     * @param time so viel mal länger braucht der Vergleichsfahrer jetzt mit derselben Leistung.
     */
    fun forProfile(cp: Double, time: Double) = ClimbMemory(work * cp, seconds, real, model * time)

    private companion object {
        const val MIN_SECONDS = 60.0
    }
}

/**
 * Zeit bis zur Kuppe des Anstiegs, auf dem man gerade fährt.
 *
 * Erwartet wird die Leistung, die bisher auf diesem Anstieg getreten wurde; Älteres zählt immer
 * weniger. Auf den Rest verteilt sie sich nach dessen Steigung. Daneben fährt ein gedachter
 * Vergleichsfahrer mit: gleiches Tempo am Fuß, gleiche Leistung, gleiche Strecke. Wind, Windschatten und
 * ein falsches Gewicht zeigen sich darin, dass die gefahrene Zeit von seiner abweicht. Um dieses
 * Verhältnis wird der Rest gestreckt.
 *
 * Die letzten 30 Sekunden allein taugen dafür nicht: Damit springt die Zeit alle paar Sekunden
 * (Vergleich in `docs/Rechengrundlagen.md`).
 *
 * @param start erwartete Leistung auf den steilen Stücken als Anteil der CP. Sie zählt wie zwei gefahrene Minuten.
 * @param speed Tempo am Fuß in m/s.
 * @param share so verteilt sich die Leistung.
 * @param mean Mittel von [share] auf diesem Anstieg, auf ihn bezieht sich [start].
 * @param before Anstiege vor diesem: Ihre Eichung gilt hier weiter.
 */
class ClimbTimer(
    private val table: SpeedTable,
    start: Double = START_Q,
    speed: Double = 0.0,
    val share: GradeShare = GradeShare.FREE,
    val mean: Double = 1.0,
    private val before: ClimbMemory = ClimbMemory()
) {

    /** Stand für die Sicherung der Fahrt. [share] gehört dazu: Danach ist [weight] gezählt. */
    data class State(
        val share: GradeShare,
        val work: Double,
        val weight: Double,
        val real: Double,
        val model: Double,
        val waiting: Double,
        val speed: Double,
        val power: Double?
    ) {
        /** Sonst war es wohl eine andere Straße als die im Höhenprofil. */
        val isPlausible: Boolean
            get() = real / model in if (power != null) PACE_MIN..PACE_MAX else BLIND_MIN..BLIND_MAX

        /** Siehe [ClimbMemory.forProfile]. */
        fun forProfile(cp: Double, time: Double) = copy(work = work * cp, model = model * time, power = power?.times(cp))
    }

    // Ihr Verhältnis ist die Leistung bei der Steigung, für die [share] 1 ergibt.
    private var work = start * START_SECONDS
    private var weight = mean * START_SECONDS

    /** Gefahrene Zeit und die des Vergleichsfahrers bis hierher. */
    private var real = 0.0
    private var model = 0.0

    /** Zeit, seit die Position stehen geblieben ist. Sie zählt erst mit dem nächsten Meter. */
    private var waiting = 0.0
    private val companion = SpeedTable.Motion(speed)

    /** Leistung des Vergleichsfahrers: die eigene, leicht geglättet. `null`, solange der Leistungsmesser nichts gemeldet hat. */
    private var power: Double? = null

    /** Erwartete Leistung auf den steilen Stücken als Anteil der CP. */
    val expected: Double get() = expectedAt(mean)

    private fun expectedAt(share: Double): Double = max(work / weight, MIN_Q) * share

    /** Tempo des Vergleichsfahrers, Ersatz für ein unbekanntes eigenes. */
    val companionSpeed: Double get() = companion.speed

    /** Gezählte Sekunden auf dem Anstieg. */
    val ridden: Double get() = real

    /** Gefahrene Zeit im Verhältnis zur gerechneten, hier und auf den Anstiegen davor. */
    val pace: Double
        get() {
            if (power != null) {
                return ((before.real + real + PACE_PRIOR) / (before.model + model + PACE_PRIOR)).coerceIn(PACE_MIN, PACE_MAX)
            }
            // Ohne Leistungsmesser ist das von früher mit ihm Gelernte die beste Annahme, auch am ersten Meter.
            val known = (before.real + PACE_PRIOR) / (before.model + PACE_PRIOR)
            return ((before.blindReal + real + BLIND_PRIOR * known) / (before.blindModel + model + BLIND_PRIOR)).coerceIn(BLIND_MIN, BLIND_MAX)
        }

    fun state() = State(share, work, weight, real, model, waiting, companion.speed, power)

    /** Nur für einen Timer mit derselben [share]. */
    fun restore(state: State) {
        work = state.work
        weight = state.weight
        real = state.real
        model = state.model
        waiting = state.waiting
        companion.speed = state.speed
        power = state.power
    }

    /**
     * Gefahrene Strecke seit dem letzten Aufruf, 0 solange die Position kurz feststeht. Im Stand nicht
     * aufrufen: Danach geht es mit der Leistung von vorher weiter.
     *
     * @param q eigene Leistung als Anteil der CP, `null` ohne Leistungsmesser.
     */
    fun advance(meters: Double, seconds: Double, grade: Double, q: Double?) {
        if (q != null) {
            power = steadyPower(power, q, seconds)
            // Rollen im flachen Zwischenstück sagt nichts über die Leistung am Berg.
            if (grade > PaceSolver.CLIMB_GRADE) {
                val keep = exp(-seconds / MEMORY_SECONDS)
                work = work * keep + q * MEMORY_SECONDS * (1 - keep)
                weight = weight * keep + share.at(grade) * MEMORY_SECONDS * (1 - keep)
            }
        }
        waiting += seconds
        if (meters <= 0) return
        model += table.roll(companion, power.takeIf { q != null } ?: expectedAt(share.at(grade)), grade, meters)
        real += waiting
        waiting = 0.0
    }

    /** Die Position gilt neu, der Weg bis dahin zählt nicht. Dann gehört auch die Zeit davor zu keinem Meter. */
    fun dropWaiting() {
        waiting = 0.0
    }

    /** Sekunden von [meters] bis zur Kuppe bei [end], ab dem Tempo [speed]. */
    fun secondsLeft(course: Course, meters: Double, end: Double, speed: Double): Double {
        val motion = SpeedTable.Motion(speed)
        var at = meters
        var i = course.cell(meters)
        var sum = 0.0
        while (at < end && i < course.cells) {
            val edge = min((i + 1) * course.cellLength, end)
            val grade = course.grades[i]
            if (edge > at) sum += table.roll(motion, expectedAt(share.at(grade)), grade, edge - at)
            at = edge
            i++
        }
        return sum * pace
    }

    /** Ohne Höhenprofil genügen Strecke und Höhenmeter bis oben: gerechnet mit der mittleren Steigung. */
    fun secondsLeft(metersLeft: Double, gainLeft: Double, speed: Double): Double {
        val grade = gainLeft / max(metersLeft, 1.0)
        return table.roll(SpeedTable.Motion(speed), expectedAt(share.at(grade)), grade, metersLeft) * pace
    }

    companion object {
        /** Übliche Leistung am Berg, bis eigene Werte da sind. */
        const val START_Q = 0.80
        private const val START_SECONDS = 120.0
        private const val MEMORY_SECONDS = 180.0

        /** Weniger wäre geschoben. */
        private const val MIN_Q = 0.30

        // So viele Sekunden zählt die Annahme „gefahren wie gerechnet“, mit und ohne Leistungsmesser.
        private const val PACE_PRIOR = 900.0
        private const val PACE_MIN = 0.7
        private const val PACE_MAX = 1.4
        private const val BLIND_PRIOR = 120.0
        private const val BLIND_MIN = 0.6
        private const val BLIND_MAX = 1.6
    }
}

/** Ruhige Zahl fürs Ablesen: zählt mit der Uhr herunter und zieht sich sanft auf den gerechneten Wert. */
class Countdown {
    private var value: Double? = null
    private var shown = 0

    /** Die Zahl läuft in Schritten von 5 s, sonst in ganzen Minuten. */
    var fine = false
        private set

    fun reset() {
        value = null
    }

    /**
     * @param seconds gerechneter Wert.
     * @param ridden seit dem letzten Aufruf gefahrene Sekunden, 0 im Stand: Dann bleibt die Zahl stehen.
     * @param fineBelow ab hier abwärts in Schritten von 5 s.
     * @param follow `false`, solange [seconds] veraltet ist: Dann läuft nur die Uhr weiter.
     */
    fun update(seconds: Double, ridden: Double, fineBelow: Double = FINE_ON_CLIMB, follow: Boolean = true): Int {
        val before = value
        val now = if (before == null) {
            seconds
        } else {
            val counted = max(before - ridden, 0.0)
            if (follow) counted + (seconds - counted) * (1 - exp(-ridden / PULL_SECONDS)) else counted
        }
        value = now
        val step = if (now < fineBelow) 5 else 60
        if (before == null || abs(now - shown) > CHANGE * step || (step == 5 && shown > fineBelow)) {
            shown = floor(now / step + 0.5).toInt() * step
            fine = step == 5
        }
        return shown
    }

    companion object {
        const val FINE_ON_CLIMB = 595.0

        /** Bis zum nächsten Anstieg ist die Rechnung ungenauer: Sekunden erst in den letzten Minuten. */
        const val FINE_BETWEEN = 175.0
        private const val PULL_SECONDS = 10.0

        /** Die Zahl wechselt erst, wenn sie um mehr als diesen Teil eines Schritts danebenliegt. */
        private const val CHANGE = 0.6
    }
}
