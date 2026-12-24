package io.hammerhead.rollingpower.live

/**
 * Zeit bis ins Ziel aus Streckenprofil und eigenem Tempo, getrennt nach bergauf und Rest.
 *
 * Eine feste Schnittgeschwindigkeit taugt dafür nicht: Vor einem langen Anstieg wäre sie viel zu
 * schnell, danach viel zu langsam. Hier zählt, um wie viel schneller oder langsamer als das Modell bisher
 * gefahren wurde, auch im Windschatten einer Gruppe.
 */
class ArrivalEstimator(private val course: Course, private val table: SpeedTable, prior: Double = 1.0) {

    /** Stand für die Sicherung der Fahrt. */
    data class State(val real: List<Double>, val model: List<Double>, val byPower: List<Double>, val at: Double)

    private val uphill = BooleanArray(course.cells) { course.grades[it] > PaceSolver.CLIMB_GRADE }
    private val cellSeconds = DoubleArray(course.cells) {
        table.secondsPerMeter(if (uphill[it]) Q_CLIMB else Q_REST, course.grades[it]) * course.cellLength
    }
    private val left = Array(2) { kind ->
        DoubleArray(course.cells + 1).also { sum ->
            for (i in course.cells - 1 downTo 0) {
                sum[i] = sum[i + 1] + if (uphill[i] == (kind == CLIMB)) cellSeconds[i] else 0.0
            }
        }
    }

    // Gefahrene Zeit, Modellzeit und Zeit nach eigener Leistung, jeweils für Rest und bergauf.
    private var real = doubleArrayOf(PRIOR_SECONDS * prior, PRIOR_SECONDS)
    private var model = doubleArrayOf(PRIOR_SECONDS, PRIOR_SECONDS)
    private var byPower = doubleArrayOf(PRIOR_SECONDS * prior, PRIOR_SECONDS)
    private var at = 0.0

    /** Zuletzt gemeldete Position in Metern. */
    val position: Double get() = at

    fun state() = State(real.toList(), model.toList(), byPower.toList(), at)

    fun restore(state: State) {
        if (state.real.size != 2 || state.model.size != 2 || state.byPower.size != 2) return
        real = state.real.toDoubleArray()
        model = state.model.toDoubleArray()
        byPower = state.byPower.toDoubleArray()
        at = state.at
    }

    /** Position ohne gefahrene Zeit setzen, etwa nach einem Sprung auf der Route. */
    fun jumpTo(meters: Double) {
        at = meters
    }

    /** @param q eigene Leistung als Anteil der CP. */
    fun advance(meters: Double, seconds: Double, q: Double) {
        val d = meters - at
        if (d <= 0) return
        val i = course.cell(meters)
        val k = if (uphill[i]) CLIMB else REST
        val keep = 1 - seconds / MEMORY_SECONDS
        real[k] = real[k] * keep + seconds
        model[k] = model[k] * keep + d / course.cellLength * cellSeconds[i]
        byPower[k] = byPower[k] * keep + d * table.secondsPerMeter(q, course.grades[i])
        at = meters
    }

    fun secondsLeft(meters: Double): Double {
        val i = course.cell(meters)
        val u = ((meters - i * course.cellLength) / course.cellLength).coerceIn(0.0, 1.0)
        var sum = 0.0
        for (k in 0..1) sum += real[k] / model[k] * (left[k][i] + (left[k][i + 1] - left[k][i]) * u)
        return sum
    }

    /** Gefahrene Zeit im Verhältnis zu der, die bei dieser Leistung zu erwarten war. */
    fun pace(kind: Int): Double = (real[kind] / byPower[kind]).coerceIn(0.7, 1.3)

    companion object {
        const val REST = 0
        const val CLIMB = 1
        private const val Q_REST = 0.62
        private const val Q_CLIMB = 0.80
        private const val MEMORY_SECONDS = 2400.0
        private const val PRIOR_SECONDS = 600.0
    }
}
