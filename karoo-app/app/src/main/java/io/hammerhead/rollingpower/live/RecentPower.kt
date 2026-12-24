package io.hammerhead.rollingpower.live

import kotlin.math.abs
import kotlin.math.exp

/**
 * Was gerade getreten wird, ruhig genug zum Ablesen: für die Farbe und den Spielraum im Zielfeld.
 *
 * Die Sauerstoffaufnahme ([EnergyState.oxygen]) taugt dafür nicht. Sie braucht nach dem Start und nach
 * jedem Rollen über eine Minute bis zur getretenen Leistung. So lange sähe „genau richtig“ wie „zu
 * wenig“ aus und verleitete zum Überziehen.
 *
 * Hier zählt Älteres immer weniger, und nach einem deutlichen Wechsel beginnt der Schnitt neu. Die
 * Konstanten sind mit der echten Trittunruhe eines Rennens geprüft: Wer im Mittel genau nach Vorgabe
 * fährt, sieht über 80 % der Zeit Grün, auch in der ersten Minute.
 */
class RecentPower {

    /** Gewichteter Schnitt nur aus vorhandenen Werten, also von der ersten Sekunde an unverfälscht. */
    private class Average(private val tau: Double) {
        private var sum = 0.0
        private var weight = 0.0
        val value: Double get() = if (weight > 0) sum / weight else 0.0

        fun add(watts: Double, seconds: Double) {
            val keep = exp(-seconds / tau)
            sum = sum * keep + watts * (1 - keep)
            weight = weight * keep + (1 - keep)
        }

        fun clear() {
            sum = 0.0
            weight = 0.0
        }
    }

    private val calm = Average(CALM_TAU)

    /** Nur um Wechsel zu bemerken. */
    private val quick = Average(QUICK_TAU)

    /** Die letzten Sekunden, mit denen ein neuer Schnitt beginnt. */
    private val last = ArrayDeque<Pair<Double, Double>>()

    /** Sekunden, seit denen beide Schnitte weit auseinander liegen. */
    private var apart = 0.0

    /** Sekunden im laufenden Schnitt und insgesamt. */
    private var age = 0.0
    private var total = 0.0

    private var shown = 0.0

    /**
     * Ruhiger Schnitt zum Anzeigen, `null` in den ersten Sekunden. Nach einem Wechsel folgt er erst genau,
     * nach einer Minute springt er nur noch ab [SHOWN_STEP_WATTS] um: Ein Leistungsmesser schwankt jede
     * Sekunde, „15 W frei“ wechselte sonst alle vier Sekunden.
     */
    val watts: Double? get() = shown.takeIf { age >= READABLE_SECONDS }

    /** Spielraum um die Vorgabe als Anteil. Kurz nach einem Wechsel größer, weil der Schnitt dann unruhig ist. */
    val tolerance: Double get() = TOLERANCE + EXTRA_TOLERANCE * exp(-age / EXTRA_TAU)

    /**
     * Wert für die Farbe. Wer eine Abweichung gerade ausgleicht, macht nichts mehr falsch: Dann gilt die
     * Vorgabe schon als getroffen, auch wenn der ruhige Schnitt noch nachhängt.
     */
    fun comparedTo(target: Double): Double? {
        val now = last.lastOrNull()?.first
        return when {
            now == null || total < READABLE_SECONDS -> null
            (calm.value - target) * (now - target) <= 0 -> target
            else -> calm.value
        }
    }

    /**
     * @param watts 3-s-Leistung.
     * @param jumps bei einem deutlichen Wechsel neu beginnen; im Rennen aus, sonst blitzt jeder Antritt rot auf.
     */
    fun add(watts: Double, seconds: Double, cp: Double, jumps: Boolean) {
        if (seconds <= 0) return
        calm.add(watts, seconds)
        quick.add(watts, seconds)
        age += seconds
        total += seconds
        last.addLast(watts to seconds)
        while (last.sumOf { it.second } - last.first().second >= JUMP_SECONDS) last.removeFirst()
        apart = if (jumps && abs(quick.value - calm.value) > JUMP_SHARE * cp) apart + seconds else 0.0
        if (apart >= JUMP_SECONDS) beginWith(last)
        val step = SHOWN_STEP_WATTS * ((age - SHOWN_EXACT_SECONDS) / SHOWN_FADE_SECONDS).coerceIn(0.0, 1.0)
        if (abs(calm.value - shown) >= step) shown = calm.value
    }

    /** Neuer Abschnitt: Was davor getreten wurde, zählt nicht mehr. */
    fun restart() {
        beginWith(last.takeLast(1))
    }

    private fun beginWith(values: List<Pair<Double, Double>>) {
        calm.clear()
        quick.clear()
        apart = 0.0
        age = 0.0
        for ((watts, seconds) in values) {
            calm.add(watts, seconds)
            quick.add(watts, seconds)
            age += seconds
        }
    }

    /** Neue Fahrt oder langer Ausfall des Leistungsmessers. */
    fun clear() {
        last.clear()
        beginWith(last)
        total = 0.0
    }

    private companion object {
        const val CALM_TAU = 25.0
        const val QUICK_TAU = 5.0

        /** Abweichung beider Schnitte als Anteil der CP und deren Dauer, ab der neu begonnen wird. */
        const val JUMP_SHARE = 0.20
        const val JUMP_SECONDS = 4.0

        const val READABLE_SECONDS = 10.0
        const val SHOWN_STEP_WATTS = 6.0
        const val SHOWN_EXACT_SECONDS = 20.0
        const val SHOWN_FADE_SECONDS = 40.0

        /** Auch wer gleichmäßig fährt, schwankt im Schnitt noch um 3 bis 4 %; enger flackerte die Farbe nur. */
        const val TOLERANCE = 0.05
        const val EXTRA_TOLERANCE = 0.10
        const val EXTRA_TAU = 15.0
    }
}
