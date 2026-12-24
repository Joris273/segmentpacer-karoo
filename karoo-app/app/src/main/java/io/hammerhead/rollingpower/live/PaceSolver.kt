package io.hammerhead.rollingpower.live

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Ergebnis einer Suche: Leistung je Steigungsstufe (Anteil der CP), dazu Zeit und mittlere Leistung.
 * Unveränderlich.
 */
class PacePlan(val levels: DoubleArray, val seconds: Double, val watts: Double)

/** Obergrenze an einem Anstieg im Rennen und die Zeit bis oben. */
data class ClimbLimit(val watts: Double, val seconds: Double)

/**
 * Sucht das höchste Leistungsniveau, das von hier bis zum Ziel hält.
 *
 * Für ein Niveau wird die Reststrecke gedanklich gefahren: Zeit je Abschnitt aus [SpeedTable],
 * Reserve aus [EnergyState]. Halbieren führt in 20 Schritten zum gesuchten Niveau.
 */
class PaceSolver(private val course: Course, private val table: SpeedTable, private val rider: Rider) {

    private class Ride(val lowest: Double, val end: Double, val seconds: Double, val watts: Double)

    private fun ride(
        energy: EnergyState,
        from: Double,
        to: Double,
        levels: DoubleArray,
        paceFlat: Double,
        paceClimb: Double
    ): Ride {
        val z = energy.copy()
        var i = course.cell(from)
        var x = from
        var t = 0.0
        var work = 0.0
        var lowest = 1.0
        while (x < to - 0.5 && i < course.cells) {
            val end = min((i + 1) * course.cellLength, to)
            val grade = course.grades[i]
            val altitude = EnergyModel.altitudeFactor(course.middles[i], rider.altitude)
            val q = levels[table.nearestRow(grade)] * altitude
            val watts = q * rider.cp
            val dt = (end - x) * table.secondsPerMeter(q, grade) * if (grade > CLIMB_GRADE) paceClimb else paceFlat
            if (dt > 0) {
                // Lange Schritte teilen, damit der Nachlauf der Sauerstoffaufnahme stimmt.
                val parts = (dt / 20).toInt() + 1
                repeat(parts) { z.step(rider, watts, dt / parts, altitude, limit = false) }
            }
            if (end < to - 0.5) lowest = min(lowest, z.reserve(rider))
            t += dt
            work += watts * dt
            x = end
            i++
        }
        return Ride(lowest, z.reserve(rider), t, work / max(t, 1e-9))
    }

    /**
     * @param goal Reserve, die am Ende noch da sein soll.
     * @param floor Reserve, die unterwegs nie unterschritten wird.
     * @param paceFlat gefahrene Zeit im Verhältnis zur gerechneten, [paceClimb] dasselbe bergauf.
     */
    fun solve(
        energy: EnergyState,
        from: Double,
        to: Double,
        goal: Double = 0.0,
        floor: Double = 0.0,
        paceFlat: Double = 1.0,
        paceClimb: Double = 1.0
    ): PacePlan {
        var a = -14.0
        var b = 14.0
        var best: PacePlan? = null
        // Wer schon tiefer ist, darf die Grenze nicht sofort reißen.
        val limit = min(floor, energy.reserve(rider) - 0.02)
        repeat(ITERATIONS) {
            val m = (a + b) / 2
            val levels = table.levels(exp(m))
            val r = ride(energy, from, to, levels, paceFlat, paceClimb)
            if (r.end >= goal && r.lowest >= limit) {
                b = m
                best = PacePlan(levels, r.seconds, r.watts)
            } else {
                a = m
            }
        }
        return best ?: table.levels(exp(b)).let { levels ->
            val r = ride(energy, from, to, levels, paceFlat, paceClimb)
            PacePlan(levels, r.seconds, r.watts)
        }
    }

    /** Zeitfahren: im Ziel fast leer, unterwegs mit etwas Abstand. */
    fun timeTrial(energy: EnergyState, from: Double, paceFlat: Double, paceClimb: Double): PacePlan =
        solve(energy, from, course.length, TIME_TRIAL_GOAL, TIME_TRIAL_FLOOR, paceFlat, paceClimb)

    /**
     * Rennen: was bis oben dauerhaft geht. Das Kleinere aus 95 % des Möglichen und einer Leistung,
     * nach der oben noch 30 % Reserve übrig sind.
     */
    fun climbLimit(energy: EnergyState, from: Double, to: Double, paceClimb: Double): ClimbLimit {
        val most = solve(energy, from, to, 0.0, 0.0, 1.0, paceClimb)
        val keep = solve(energy, from, to, CLIMB_RESERVE, 0.0, 1.0, paceClimb)
        val watts = min(CLIMB_SHARE * most.watts, keep.watts)
        return ClimbLimit(watts, most.seconds * most.watts / max(watts, 1.0))
    }

    /** Vorgabe an einer Stelle, über die nächsten 300 m gemittelt. */
    fun targetAt(plan: PacePlan, meters: Double): Double {
        val end = min(meters + SMOOTH_METERS, course.length)
        var total = 0.0
        for (k in 0 until SMOOTH_POINTS) {
            val i = course.cell(meters + (k + 0.5) * (end - meters) / SMOOTH_POINTS)
            total += plan.levels[table.nearestRow(course.grades[i])] *
                EnergyModel.altitudeFactor(course.middles[i], rider.altitude) * rider.cp
        }
        return total / SMOOTH_POINTS
    }

    companion object {
        private const val ITERATIONS = 20

        /** Ab dieser Steigung zählt ein Abschnitt als bergauf. */
        const val CLIMB_GRADE = 0.025
        const val TIME_TRIAL_FLOOR = 0.10
        const val TIME_TRIAL_GOAL = 0.02
        const val CLIMB_SHARE = 0.95
        const val CLIMB_RESERVE = 0.30
        private const val SMOOTH_METERS = 300.0
        private const val SMOOTH_POINTS = 6

        /**
         * Faktor auf die Vorgabe im Zeitfahren: höchstens 8 % über dem Startniveau, auf den letzten
         * Minuten bis 20 %. Bei zu hoch eingetragener CP bliebe sonst rechnerisch viel übrig, und
         * die App verlangte kurz vor dem Ziel Unmögliches.
         */
        fun timeTrialCap(startWatts: Double, planWatts: Double, secondsLeft: Double): Double {
            val share = 1.08 + 0.12 * ((360 - secondsLeft) / 300).coerceIn(0.0, 1.0)
            return min(1.0, share * startWatts / max(planWatts, 1.0))
        }
    }
}
