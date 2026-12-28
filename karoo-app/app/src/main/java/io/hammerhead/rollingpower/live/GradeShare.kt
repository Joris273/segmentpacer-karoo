package io.hammerhead.rollingpower.live

/**
 * Wie sich die Leistung am Berg nach der Steigung verteilt: Flach tritt man leichter, steil fester. Die Werte
 * gelten im Verhältnis zum Schnitt der steilen Stücke und sind an echten Fahrten gemessen
 * (`docs/Rechengrundlagen.md`).
 *
 * @param spread so viel von diesem Unterschied gilt.
 */
enum class GradeShare(private val spread: Double) {
    /** Nach Gefühl gefahren. */
    FREE(1.0),

    /** Nach einer Vorgabe: Da tritt man gleichmäßiger. Gemessen in einem Bergzeitfahren. */
    GUIDED(0.35);

    fun at(grade: Double): Double = 1 + spread * (interpolate(GRADES, SHARES, grade) - 1)

    /** Mittel über die steilen Stücke von [climb], nach der Zeit darauf bei der Leistung [q] (Anteil der CP). */
    fun meanOn(climb: Climb, course: Course, table: SpeedTable, q: Double): Double {
        var sum = 0.0
        var seconds = 0.0
        for (i in course.cell(climb.start)..course.cell(climb.end - 1)) {
            val grade = course.grades[i]
            if (grade <= PaceSolver.CLIMB_GRADE) continue
            val there = table.secondsPerMeter(q, grade)
            sum += there * at(grade)
            seconds += there
        }
        return if (seconds > 0) sum / seconds else 1.0
    }

    private companion object {
        val GRADES = doubleArrayOf(-0.03, 0.0075, 0.02, 0.0325, 0.05, 0.07, 0.09, 0.12)
        val SHARES = doubleArrayOf(0.35, 0.65, 0.77, 0.90, 0.96, 1.00, 1.06, 1.10)
    }
}
