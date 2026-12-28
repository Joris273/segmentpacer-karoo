package io.hammerhead.rollingpower.live

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Eigene Leistung, gerade so weit geglättet, dass sie zum Tempo passt. Einzelwerte springen zu stark, und
 * der Nachlauf der Sauerstoffaufnahme ist zu lang: Beim Start aus dem Stand sähe es minutenlang so aus,
 * als ginge es mit wenig Leistung erstaunlich schnell bergauf.
 *
 * Nur beim Fahren fortschreiben. Nach einem Halt geht es mit der Leistung von davor weiter.
 */
internal fun steadyPower(before: Double?, now: Double, seconds: Double): Double =
    if (before == null) now else before + (now - before) * (1 - exp(-seconds / STEADY_SECONDS))

private const val STEADY_SECONDS = 10.0

/**
 * Sekunden je Meter nach Steigung und Leistung, aus Gewicht, Roll- und Luftwiderstand.
 *
 * Einmal je Profil gerechnet, danach nur noch nachgeschlagen: Die Suche nach der Vorgabe braucht
 * diese Werte viele tausend Mal.
 */
class SpeedTable(val rider: Rider, altitudeMeters: Double = DEFAULT_ALTITUDE) {

    /** Tempo in m/s, das [roll] fortschreibt. */
    class Motion(var speed: Double)

    val levelCount: Int = floor(Q_MAX / Q_STEP + 0.5).toInt() + 1
    val gradeCount: Int = floor((GRADE_MAX - GRADE_MIN) / GRADE_STEP + 0.5).toInt() + 1

    private val times: Array<DoubleArray>
    private val air = airDensity(altitudeMeters)

    /** Gewicht der Anstrengung: Je höher die Potenz, desto gleichmäßiger wird verteilt. */
    private val effort = DoubleArray(levelCount) { (it * Q_STEP).pow(SPREAD_EXPONENT) }

    init {
        times = Array(gradeCount) { j ->
            DoubleArray(levelCount) { i -> 1 / speed(i * Q_STEP * rider.cp, GRADE_MIN + j * GRADE_STEP, air, rider) }
        }
    }

    private fun row(grade: Double): Double = ((grade - GRADE_MIN) / GRADE_STEP).coerceIn(0.0, gradeCount - 1.0)

    /** Tempo in m/s mit [watts], genau gerechnet und ohne die Grenzen der Tafel. */
    fun speed(watts: Double, grade: Double): Double = speed(watts, grade, air, rider)

    /** Nächstgelegene Steigungsstufe. */
    fun nearestRow(grade: Double): Int = (row(grade) + 0.5).toInt()

    /** @param q Leistung als Anteil der eingetragenen CP. */
    fun secondsPerMeter(q: Double, grade: Double): Double {
        val x = (q / Q_STEP).coerceIn(0.0, levelCount - 1.001)
        val i = x.toInt()
        val u = x - i
        val y = min(row(grade), gradeCount - 1.001)
        val j = y.toInt()
        val w = y - j
        val a = times[j]
        val b = times[j + 1]
        return (1 - w) * (a[i] * (1 - u) + a[i + 1] * u) + w * (b[i] * (1 - u) + b[i + 1] * u)
    }

    /**
     * Fährt [meters] weit mit gleicher Leistung, ab dem Tempo in [motion]: Wer schnell in den Berg
     * fährt, ist die ersten Meter schneller, als Leistung und Steigung hergeben.
     *
     * Antrieb minus Widerstand ändert die Bewegungsenergie. Ein Schritt ändert sie um höchstens ein
     * Viertel und ist nie länger als die Strecke, auf der sich der Unterschied zum Endtempo auf ein
     * Drittel verringert. Über das Endtempo der Tafel geht es nicht hinaus.
     *
     * @return Sekunden; das Tempo am Ende steht in [motion].
     */
    fun roll(motion: Motion, q: Double, grade: Double, meters: Double): Double {
        val end = 1 / secondsPerMeter(q, grade)
        val power = DRIVETRAIN * q * rider.cp
        val drag = 0.5 * air * rider.cda
        // Hangabtrieb und Rollwiderstand.
        val force = rider.mass * GRAVITY * (rider.crr + grade)
        var v = max(motion.speed, 1.0)
        var rest = meters
        var seconds = 0.0
        while (rest > 0) {
            if (abs(v - end) < 0.01 * end) {
                v = end
                seconds += rest / end
                break
            }
            // Änderung von v² je Meter und die Strecke, auf der sie abklingt.
            val slope = 2 / rider.mass * (power / v - force - drag * v * v)
            val reach = rider.mass / (power / (v * v * v) + 2 * drag)
            val step = min(min(rest, reach), 0.25 * v * v / max(abs(slope), 1e-9))
            val next = sqrt(v * v + slope * reach * (1 - exp(-step / reach)))
            val after = if (v > end) max(next, end) else min(next, end)
            seconds += 2 * step / (v + after)
            v = after
            rest -= step
        }
        motion.speed = v
        return seconds
    }

    /**
     * Leistung je Steigungsstufe, die Zeit und Anstrengung im Verhältnis [weight] abwägt: steil etwas
     * mehr, bergab weniger. Mit kleinerem [weight] steigt das ganze Niveau.
     */
    fun levels(weight: Double): DoubleArray = DoubleArray(gradeCount) { j ->
        val t = times[j]
        var best = 0
        var bestCost = 1e18
        for (i in 0 until levelCount) {
            val cost = t[i] * (1 + weight * effort[i])
            if (cost < bestCost) {
                best = i
                bestCost = cost
            }
        }
        var shift = 0.0
        if (best in 1 until levelCount - 1) {
            val a = t[best - 1] * (1 + weight * effort[best - 1])
            val c = t[best + 1] * (1 + weight * effort[best + 1])
            val d = a - 2 * bestCost + c
            if (d > 1e-12) shift = (0.5 * (a - c) / d).coerceIn(-0.5, 0.5)
        }
        (best + shift) * Q_STEP
    }

    companion object {
        const val Q_MAX = 1.6
        const val Q_STEP = 0.025
        const val GRADE_MIN = -0.20
        const val GRADE_MAX = 0.25
        const val GRADE_STEP = 0.005
        const val SPREAD_EXPONENT = 12
        const val DEFAULT_ALTITUDE = 400.0

        private const val GRAVITY = 9.81
        private const val DRIVETRAIN = 0.975
        private const val MIN_SPEED = 0.8
        private const val MAX_SPEED = 20.0

        fun airDensity(altitudeMeters: Double): Double = 1.225 * exp(-altitudeMeters / 8500)

        /** Tempo in m/s, bei dem Leistung und Widerstände im Gleichgewicht sind. */
        fun speed(watts: Double, grade: Double, air: Double, rider: Rider): Double {
            val a = 0.5 * air * rider.cda
            val b = rider.mass * GRAVITY * (rider.crr + grade)
            val c = DRIVETRAIN * max(watts, 0.0)
            var v = if (grade > 0.02) 5.0 else if (grade < -0.02) 14.0 else 9.0
            repeat(30) {
                val next = (v - (a * v * v * v + b * v - c) / max(3 * a * v * v + b, 2.0)).coerceIn(MIN_SPEED, MAX_SPEED)
                if (abs(next - v) < 1e-4) return next
                v = next
            }
            return v
        }
    }
}
