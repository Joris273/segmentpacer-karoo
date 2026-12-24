package io.hammerhead.rollingpower.live

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Werte des Fahrers für die Live-Rechnung.
 *
 * Alle Klassen in diesem Paket sind reine Rechnung ohne Android. Sie entsprechen Zeile für Zeile der
 * Python-Referenz `referenz/rechenkern.py`; `LiveGoldwerteTest` vergleicht beide. Quellen zu jeder
 * Zahl stehen in `docs/Rechengrundlagen.md`.
 */
data class Rider(
    /** Eingetragene CP in Watt. */
    val cp: Double,
    /** W′ in Joule. */
    val wPrime: Double,
    val riderKg: Double,
    /** Rad mit Ausrüstung. */
    val bikeKg: Double,
    /** Luftwiderstandsfläche. Am Berg unwichtig, im Flachen gleicht das gefahrene Tempo sie ab. */
    val cda: Double = 0.35,
    val crr: Double = 0.005,
    /** 1 = CP sinkt mit der Höhe, 0 = aus (drinnen). */
    val altitude: Double = 1.0
) {
    val mass: Double get() = riderKg + bikeKg

    /** Die eingetragene CP gilt für rund 20 Minuten; ganz frisch ist sie etwas höher. */
    val freshCp: Double get() = cp * (1 + EnergyModel.CP_LOSS * EnergyModel.CP_REFERENCE_HOURS / 2)
}

/** Konstanten des Energiemodells und die Höhenkorrektur. */
object EnergyModel {
    // Zweiphasige Erholung, gemessen bei CP − 250 W (Chorley 2022).
    const val FAST_SHARE = 0.507
    const val TAU_FAST = 21.5
    const val TAU_SLOW = 388.0
    const val RECOVERY_REFERENCE = 250.0

    /** Nachlauf der Sauerstoffaufnahme in Sekunden. */
    const val TAU_OXYGEN = 25.0

    /** Verlust je Stunde an der CP: Anteil der CP und der W′. */
    const val CP_LOSS = 0.07
    const val W_LOSS = 0.20
    const val CP_REFERENCE_HOURS = 1.0 / 3.0
    const val MIN_W_SHARE = 0.3

    /** Restliche CP nach Höhe über dem Meer (Townsend 2017). */
    private val ALTITUDE_METERS = doubleArrayOf(250.0, 1250.0, 2250.0, 3250.0, 4250.0)
    private val ALTITUDE_CP = doubleArrayOf(
        1.0, 1 - 13.0 / 269.9, 1 - 34.9 / 269.9, 1 - 52.3 / 269.9, 1 - 74.0 / 269.9
    )

    fun altitudeFactor(meters: Double, strength: Double = 1.0): Double =
        1 - strength * (1 - interpolate(ALTITUDE_METERS, ALTITUDE_CP, meters))
}

/** Linear zwischen Stützstellen, außerhalb der jeweils letzte Wert. */
internal fun interpolate(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
    if (x <= xs[0]) return ys[0]
    for (i in 1 until xs.size) {
        if (x <= xs[i]) return ys[i - 1] + (ys[i] - ys[i - 1]) * (x - xs[i - 1]) / (xs[i] - xs[i - 1])
    }
    return ys[ys.size - 1]
}

/**
 * Energiezustand des Fahrers: verbrauchte Reserve (W′), Sauerstoffaufnahme und Ermüdung.
 *
 *  - Über der CP sinkt die Reserve um die Differenz zur CP.
 *  - Darunter kommt gut die Hälfte schnell zurück, der Rest langsam.
 *  - Nach einer Spitze deckt die noch hohe Sauerstoffaufnahme einen Teil sofort. Ohne das würde
 *    jedes kleine Schwanken der Leistung doppelt bestraft.
 *  - Harte Stunden senken CP und W′, leichte fast gar nicht (Leistung hoch drei).
 */
class EnergyState(
    /** Verbrauchte Joule, die schnell zurückkommen. */
    var fast: Double = 0.0,
    /** Verbrauchte Joule, die langsam zurückkommen. */
    var slow: Double = 0.0,
    /** Der Leistung nachlaufende Sauerstoffaufnahme, ausgedrückt in Watt. */
    var oxygen: Double = 0.0,
    /** Ermüdung in Stunden an der CP. */
    var fatigue: Double = 0.0
) {
    fun copy() = EnergyState(fast, slow, oxygen, fatigue)

    fun set(other: EnergyState) {
        fast = other.fast
        slow = other.slow
        oxygen = other.oxygen
        fatigue = other.fatigue
    }

    /** CP in diesem Moment. */
    fun cp(rider: Rider, altitudeFactor: Double): Double =
        rider.freshCp * altitudeFactor * (1 - EnergyModel.CP_LOSS * fatigue)

    /** Joule, die voll erholt da wären. */
    fun capacity(rider: Rider): Double =
        rider.wPrime * max(1 - EnergyModel.W_LOSS * fatigue, EnergyModel.MIN_W_SHARE)

    /** Rest als Anteil der frischen W′. */
    fun reserve(rider: Rider): Double = (capacity(rider) - fast - slow) / rider.wPrime

    /**
     * Ein Zeitschritt.
     *
     * @param limit Reserve bei 0 festhalten. In einer Vorausrechnung darf sie darunter fallen.
     * @return Joule, die es laut Rechnung nicht mehr gab. Dann ist die CP zu niedrig eingetragen.
     */
    fun step(rider: Rider, watts: Double, seconds: Double, altitudeFactor: Double, limit: Boolean = true): Double {
        oxygen += (1 - exp(-seconds / EnergyModel.TAU_OXYGEN)) * (watts - oxygen)
        val x = max(oxygen, 0.0) / rider.cp
        fatigue += x * x * x * seconds / 3600
        val cp = cp(rider, altitudeFactor)
        val d = watts - cp
        if (d > 0) {
            fast += EnergyModel.FAST_SHARE * d * seconds
            slow += (1 - EnergyModel.FAST_SHARE) * d * seconds
        } else if (fast + slow > 0) {
            var f = fast * exp(d * seconds / (EnergyModel.RECOVERY_REFERENCE * EnergyModel.TAU_FAST))
            var s = slow * exp(d * seconds / (EnergyModel.RECOVERY_REFERENCE * EnergyModel.TAU_SLOW))
            val extra = (min(oxygen, cp) - watts) * seconds - (fast + slow - f - s)
            if (extra > 0) {
                val g = min(extra, f)
                f -= g
                s = max(s - (extra - g), 0.0)
            }
            fast = f
            slow = s
        }
        if (limit) {
            val over = fast + slow - capacity(rider)
            if (over > 0) {
                val k = capacity(rider) / (fast + slow)
                fast *= k
                slow *= k
                return over
            }
        }
        return 0.0
    }
}

/**
 * Kleinste CP, mit der eine Fahrt überhaupt möglich war. Liegt sie über der eingetragenen, ist diese
 * zu niedrig.
 */
object MinimumCp {
    private const val ITERATIONS = 14

    /** @param watts Leistung und @param altitude Höhenfaktor je Zeitschritt von [seconds]. */
    fun of(rider: Rider, watts: FloatArray, altitude: FloatArray, count: Int, seconds: Double): Double {
        var low = 0.5 * rider.cp
        var high = 1.5 * rider.cp
        repeat(ITERATIONS) {
            val mid = (low + high) / 2
            if (possible(rider.copy(cp = mid), watts, altitude, count, seconds)) high = mid else low = mid
        }
        return high
    }

    private fun possible(
        rider: Rider,
        watts: FloatArray,
        altitude: FloatArray,
        count: Int,
        seconds: Double
    ): Boolean {
        val state = EnergyState()
        for (i in 0 until count) {
            state.step(rider, watts[i].toDouble(), seconds, altitude[i].toDouble(), limit = false)
            if (state.reserve(rider) < 0) return false
        }
        return true
    }
}
