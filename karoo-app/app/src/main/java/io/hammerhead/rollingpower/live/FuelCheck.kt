package io.hammerhead.rollingpower.live

import kotlin.math.max
import kotlin.math.min

/**
 * Passt der Vorrat zur Dauer der Fahrt? Für die Hinweise im Menü. Der Windows-Planer rechnet genauso,
 * gemeinsame Prüffälle stehen in `planformat/profilfaelle.json`.
 */
object FuelCheck {

    /** In den letzten zehn Minuten kommt nichts mehr. */
    private const val UNFED_HOURS = FuelPlanner.LAST_DRINK / 3600

    /** Sinnvolle Kohlenhydrate in Gramm für eine Fahrt dieser Dauer. */
    fun carbs(hours: Double, maxCarbsPerHour: Double): Double =
        min(FuelPlanner.needByDuration(hours), maxCarbsPerHour) * max(hours - UNFED_HOURS, 0.0)

    /** Übliche Spanne zu trinken, in Millilitern. Bis 45 Minuten ist nichts nötig. */
    fun fluid(hours: Double): ClosedFloatingPointRange<Double> =
        if (hours <= FuelPlanner.NO_NEED_HOURS) 0.0..0.0 else FuelPlanner.ML_MIN * hours..FuelPlanner.ML_MAX * hours

    /** So viele Stunden reichen [carbs] Gramm. */
    fun hours(carbs: Double, maxCarbsPerHour: Double): Double {
        var a = FuelPlanner.NO_NEED_HOURS
        var b = MAX_HOURS
        repeat(30) {
            val m = (a + b) / 2
            if (carbs(m, maxCarbsPerHour) <= carbs) a = m else b = m
        }
        return a
    }

    private const val MAX_HOURS = 48.0
}
