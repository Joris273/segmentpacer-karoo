package io.hammerhead.rollingpower.live

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Was dabei ist und was vertragen wird. */
data class FuelSupply(
    val bottles: Int,
    val bottleMl: Double,
    val bottleCarbs: Double,
    /** Gels ohne Koffein. */
    val gels: Int,
    val gelCarbs: Double,
    val caffeineGels: Int,
    /** Verträgliche Kohlenhydrate je Stunde. */
    val maxCarbsPerHour: Double
) {
    /** Portionen je Flasche. So gewählt, dass eine Portion rund 200 ml hat und die Flasche aufgeht. */
    val portionsPerBottle: Int = max(1, floor(bottleMl / PORTION_ML + 0.5).toInt())
    val portionMl: Double = bottleMl / portionsPerBottle
    val portionCarbs: Double = bottleCarbs / portionsPerBottle

    /** Große Schlucke je Portion. */
    val sips: Int = max(2, floor(portionMl / SIP_ML + 0.5).toInt())

    val totalCarbs: Double get() = bottles * bottleCarbs + (gels + caffeineGels) * gelCarbs

    companion object {
        const val PORTION_ML = 200.0
        const val SIP_ML = 50.0
    }
}

/** Was jetzt fällig ist. */
data class FuelEvent(
    val gel: Boolean,
    val caffeine: Boolean,
    val drink: Boolean,
    /** Portionen, die danach noch in den Flaschen sind. */
    val portionsLeft: Int
)

/**
 * Wann trinken, wann ein Gel: aus dem laufenden Verbrauch, dem Vorrat und der Zeit bis ins Ziel.
 *
 * Zwei Konten laufen mit, eins für die Flasche und eins für Gels. Wie schnell sie sich füllen, hängt
 * von der Dauer, dem Vorrat und der Verträglichkeit ab und schwankt mit dem Verbrauch: Wer hart
 * fährt, soll früher essen. Ist eine Portion beisammen, wird sie fällig und wartet kurz auf einen
 * günstigen Moment.
 *
 * Angenommen wird, dass Meldungen befolgt werden. Was wirklich getrunken wurde, sieht der Karoo nicht.
 */
class FuelPlanner(private val supply: FuelSupply, private val cp: Double, private val riderKg: Double) {

    /** Stand für die Sicherung der Fahrt. */
    data class State(
        val portions: Int,
        val gels: Int,
        val caffeineGels: Int,
        val drinkMl: Double,
        val gelGrams: Double?,
        val burned: Double,
        val seconds: Double,
        val eaten: Double,
        val drunkMl: Double,
        val lastHour: List<Pair<Double, Double>>
    )

    var portions: Int = supply.bottles * supply.portionsPerBottle
        private set
    var gels: Int = supply.gels
        private set
    var caffeineGels: Int = supply.caffeineGels
        private set

    /** Verbrannte und gegessene Kohlenhydrate in Gramm, getrunkene Milliliter. */
    var burned: Double = 0.0
        private set
    var eaten: Double = 0.0
        private set
    var drunkMl: Double = 0.0
        private set

    // Konten. Mit halber Füllung kommt die erste Meldung nach der halben Zeit.
    var drinkMl: Double = 0.5 * supply.portionMl
        private set
    var gelGrams: Double? = null
        private set

    private var seconds = 0.0
    private var drinkDueAt: Double? = null
    private var gelDueAt: Double? = null
    private val lastHour = ArrayDeque<Pair<Double, Double>>()

    fun state() = State(
        portions, gels, caffeineGels, drinkMl, gelGrams, burned, seconds, eaten, drunkMl, lastHour.toList()
    )

    fun restore(state: State) {
        portions = state.portions
        gels = state.gels
        caffeineGels = state.caffeineGels
        drinkMl = state.drinkMl
        gelGrams = state.gelGrams
        burned = state.burned
        seconds = state.seconds
        eaten = state.eaten
        drunkMl = state.drunkMl
        lastHour.clear()
        lastHour.addAll(state.lastHour)
        drinkDueAt = null
        gelDueAt = null
    }

    /** Mittlerer Verbrauch in g/min; am Anfang zählt ein üblicher Wert mit. */
    private fun meanBurn(): Double =
        (PRIOR_SECONDS / 60 * burnRate(PRIOR_Q * cp, cp, riderKg) + burned) / ((PRIOR_SECONDS + seconds) / 60)

    private fun hours(left: Double?): Double = (seconds + (left ?: UNKNOWN_LEFT)) / 3600

    /** Gramm je Stunde, die über die ganze Fahrt sinnvoll sind. */
    fun need(left: Double?): Double =
        min(min(needByDuration(hours(left)), supply.maxCarbsPerHour), BURN_SHARE * meanBurn() * 60)

    /** @return Milliliter je Stunde aus der Flasche und Gramm je Stunde aus Gels. */
    private fun rates(left: Double?): Pair<Double, Double> {
        val hours = hours(left)
        val density = if (supply.bottleMl > 0) supply.bottleCarbs / supply.bottleMl else 0.0
        var cap = if (hours <= NO_NEED_HOURS) {
            0.0
        } else {
            (ML_MIN + (ML_MAX - ML_MIN) * (hours - 1)).coerceIn(ML_MIN, ML_MAX)
        }
        if (density > 0) cap = min(cap, supply.maxCarbsPerHour / density)
        val ml = when {
            portions <= 0 -> 0.0
            left == null -> min(ML_UNKNOWN, cap)
            else -> min(
                max(portions * supply.portionMl - drinkMl, 0.0) / (max(left - LAST_DRINK, 300.0) / 3600),
                cap
            )
        }
        val stock = (gels + caffeineGels) * supply.gelCarbs
        var g = 0.0
        if (stock > 0 && (left == null || left > LAST_GEL)) {
            g = max(need(left) - ml * density, 0.0)
            if (left != null) g = min(g, stock / (max(left - LAST_GEL, 300.0) / 3600))
        }
        return ml to g
    }

    /**
     * Ein Zeitschritt während der Fahrt; in Pausen nicht aufrufen.
     *
     * @param watts Leistung mit Nachlauf der Sauerstoffaufnahme.
     * @param left Sekunden bis ins Ziel, `null` ohne Route.
     * @param good gerade lässt sich gut essen und trinken.
     * @param danger schnelle oder steile Abfahrt: nie melden.
     * @param climbIn Sekunden bis zum nächsten Anstieg, [climbSeconds] dessen Dauer.
     */
    fun tick(
        dt: Double,
        watts: Double,
        left: Double?,
        good: Boolean,
        danger: Boolean = false,
        climbIn: Double? = null,
        climbSeconds: Double = 0.0
    ): FuelEvent? {
        val burn = burnRate(watts, cp, riderKg)
        val mean = meanBurn()
        burned += burn * dt / 60
        seconds += dt
        val share = (burn / mean).coerceIn(0.5, 1.6)
        val (mlRate, gelRate) = rates(left)
        if (gelGrams == null && gelRate > 0) gelGrams = 0.5 * supply.gelCarbs
        drinkMl += mlRate * share * dt / 3600
        gelGrams = gelGrams?.let { it + gelRate * share * dt / 3600 }
        if (danger) return null

        val near = climbIn != null && climbIn > 20 && climbIn <= 90
        val ahead = if (near) climbIn!! + climbSeconds else 0.0
        val gel = tickGel(left, good, near, ahead, gelRate)
        // Gel und Flasche zusammen melden, nicht kurz nacheinander.
        return gel ?: tickDrink(left, good, near, ahead, mlRate)
    }

    private fun tickGel(left: Double?, good: Boolean, near: Boolean, ahead: Double, rate: Double): FuelEvent? {
        val size = supply.gelCarbs
        if (left != null && left <= LAST_GEL) {
            gelDueAt = null
            return null
        }
        if (gels + caffeineGels <= 0) return null
        val saved = gelGrams
        // Nur das erste Koffein-Gel hat einen spätesten Zeitpunkt, sonst kämen mehrere auf einmal.
        val late = caffeineGels > 0 && caffeineGels == supply.caffeineGels &&
            left != null && left <= CAFFEINE_LATEST && seconds > 1800
        if (((saved != null && saved >= size) || late) && gelDueAt == null) gelDueAt = seconds
        val early = near && saved != null && saved >= 0.6 * size && (size - saved) / max(rate, 1.0) * 3600 < ahead
        val ready = gelDueAt?.let { good || seconds - it >= WAIT_GEL } ?: false
        if (!(early || ready) || !fits(size, late)) return null

        val caffeine = caffeineGels > 0 && (gels == 0 || (left != null && left <= CAFFEINE_FROM))
        if (caffeine) caffeineGels-- else gels--
        gelGrams = (saved ?: 0.0) - size
        gelDueAt = null
        eat(size)
        val drink = portions > 0 && drinkMl >= 0.4 * supply.portionMl && fits(supply.portionCarbs)
        if (drink) drink()
        return FuelEvent(gel = true, caffeine = caffeine, drink = drink, portionsLeft = portions)
    }

    private fun tickDrink(left: Double?, good: Boolean, near: Boolean, ahead: Double, rate: Double): FuelEvent? {
        if (left != null && left <= LAST_DRINK) {
            drinkDueAt = null
            return null
        }
        if (portions <= 0) return null
        val size = supply.portionMl
        // Vorletzte Gelegenheit: Auch eine angefangene Portion soll noch weg.
        val closing = left != null && left <= LAST_DRINK + 300 && drinkMl >= 0.6 * size
        if ((drinkMl >= size || closing) && drinkDueAt == null) drinkDueAt = seconds
        val early = near && drinkMl >= 0.6 * size && (size - drinkMl) / max(rate, 1.0) * 3600 < ahead
        val ready = drinkDueAt?.let { good || seconds - it >= WAIT_DRINK } ?: false
        if (!(early || ready) || !fits(supply.portionCarbs)) return null
        drink()
        return FuelEvent(gel = false, caffeine = false, drink = true, portionsLeft = portions)
    }

    private fun drink() {
        portions--
        drinkMl -= supply.portionMl
        drinkDueAt = null
        drunkMl += supply.portionMl
        eat(supply.portionCarbs)
    }

    private fun eat(grams: Double) {
        eaten += grams
        lastHour.addLast(seconds to grams)
    }

    /**
     * Verträglichkeit über die letzten 60 Minuten. Gels sind groß, deshalb zählt ihre Mitte. Das
     * späte Koffein-Gel geht vor.
     */
    private fun fits(grams: Double, caffeine: Boolean = false): Boolean {
        while (lastHour.isNotEmpty() && seconds - lastHour.first().first >= 3600) lastHour.removeFirst()
        return lastHour.sumOf { it.second } + (if (caffeine) 0.0 else grams / 2) <= STOMACH * supply.maxCarbsPerHour
    }

    companion object {
        /** Sekunden vor dem Ziel, ab denen nichts mehr kommt. */
        const val LAST_DRINK = 600.0
        const val LAST_GEL = 1200.0
        private const val WAIT_DRINK = 180.0
        private const val WAIT_GEL = 300.0
        const val CAFFEINE_FROM = 4500.0
        const val CAFFEINE_LATEST = 2700.0

        /** Übliche Trinkmenge je Stunde. */
        const val ML_MIN = 400.0
        const val ML_MAX = 800.0
        private const val ML_UNKNOWN = 500.0
        private const val BURN_SHARE = 0.60
        private const val STOMACH = 1.15
        private const val PRIOR_SECONDS = 1200.0
        private const val PRIOR_Q = 0.65

        /** Ohne Route gilt: Es geht mindestens noch eine Stunde weiter. */
        private const val UNKNOWN_LEFT = 3600.0

        /** Bis zu dieser Dauer ist nichts nötig. */
        const val NO_NEED_HOURS = 0.75
        private val NEED_HOURS = doubleArrayOf(NO_NEED_HOURS, 1.0, 1.5, 2.0, 2.5, 3.0)
        private val NEED_CARBS = doubleArrayOf(0.0, 30.0, 45.0, 60.0, 75.0, 90.0)

        /** Empfohlene Gramm je Stunde nach Dauer der ganzen Fahrt. */
        fun needByDuration(hours: Double): Double = interpolate(NEED_HOURS, NEED_CARBS, hours)

        /**
         * Kohlenhydratverbrauch in g/min: Sauerstoffaufnahme aus Leistung und Gewicht, daraus Energie,
         * daraus der Anteil der Kohlenhydrate, der mit der Intensität steigt.
         */
        fun burnRate(watts: Double, cp: Double, riderKg: Double): Double {
            val kilojoule = (10.8 * max(watts, 0.0) + 7 * riderKg) / 1000 * 20.9
            return kilojoule * (0.135 + 0.91 * watts / cp).coerceIn(0.3, 1.0) / 16.7
        }
    }
}
