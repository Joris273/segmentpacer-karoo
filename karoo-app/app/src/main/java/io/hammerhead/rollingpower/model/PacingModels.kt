package io.hammerhead.rollingpower.model

import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.Rider
import java.util.UUID

/** Woher die Vorgabe kommt. */
enum class PacingMode {
    /** Nach der Strecke: Bergzeitfahren oder Rennen, laufend neu gerechnet. */
    AUTO,

    /** Immer gleichmäßig bis ins Ziel. */
    TIME_TRIAL,

    /** Immer als Obergrenze: was bis oben oder allein bis ins Ziel geht. */
    RACE,

    /** Feste Zielwatt aus dem Plan, wie bis Version 1.1. */
    PLAN;

    companion object {
        /**
         * Der Modus beim ersten Start. Wer von Version 1.1 einen Plan, aber weder CP noch FTP mitbringt,
         * behält den Plan, denn live gäbe es dann keine Zahl.
         */
        fun initial(hasPower: Boolean, hasPlan: Boolean): PacingMode = if (hasPlan && !hasPower) PLAN else AUTO
    }
}

enum class ReferenceMetric {
    ROLLING_POWER,
    SMOOTHED_3S,

    /**
     * Gleitender Schnitt, der an jeder Segmentgrenze neu beginnt — ruhig wie die Rolling
     * Power, aber ohne die Watt des vorigen Segments nachzuziehen.
     */
    SEGMENT_ROLLING
}

/**
 * Modell für die Erholung von W′ oberhalb der kritischen Leistung.
 *
 * Skiba 2015 ist das Differentialmodell und der Standard hier. Skiba 2012 und Bartram 2018 sind
 * Integralmodelle für Intervalle: Sie rechnen auch über CP mit Erholung und zeigen deshalb in
 * langen, gleichmäßigen Anstiegen zu viel Reserve. Quellen und Vergleichsrechnung:
 * `docs/Rechengrundlagen.md`.
 */
enum class WPrimeModel {
    SKIBA_ODE,
    SKIBA_2012,
    BARTRAM
}

/** Farbzonen der verbleibenden anaeroben Reserve. */
enum class WPrimeZone {
    GREEN,
    YELLOW,
    RED,
    CRITICAL;

    companion object {
        const val GREEN_FROM_PERCENT = 60.0
        const val YELLOW_FROM_PERCENT = 30.0
        const val RED_FROM_PERCENT = 10.0

        /**
         * Die Spezifikation nennt unter 10 % ein Blinken. Stattdessen eine eigene, dunkle
         * Stufe: Das SDK verwirft Feld-Updates unter 900 ms Abstand, ein Blinken wäre also
         * weder verlässlich noch im Fahren angenehm zu lesen.
         */
        fun of(percent: Double): WPrimeZone = when {
            percent >= GREEN_FROM_PERCENT -> GREEN
            percent >= YELLOW_FROM_PERCENT -> YELLOW
            percent >= RED_FROM_PERCENT -> RED
            else -> CRITICAL
        }
    }
}

/**
 * Persönliche Leistungswerte des Fahrers.
 *
 * Bewusst **nicht** Teil von [AppSettings] und damit nicht Teil eines Plans: CP und W′
 * hängen an der Form des Fahrers, nicht am Rennen. Ein Planwechsel darf sie nicht
 * überschreiben.
 */
data class AthleteSettings(
    val criticalPowerWatts: Int = 0,
    val wPrimeJoule: Int = 0,
    /** W′-Modell für feste Pläne. Die Live-Rechnung hat ihr eigenes, siehe `EnergyState`. */
    val model: WPrimeModel = WPrimeModel.SKIBA_ODE,
    val alertsEnabled: Boolean = true,
    val soundEnabled: Boolean = true,
    /** 0 = nicht eingetragen. */
    val ftpWatts: Int = 0,
    /** Körpergewicht, 0 = nicht eingetragen (dann gilt das Gewicht aus dem Karoo-Profil). */
    val riderKg: Double = 0.0,
    /** Rad mit Flaschen, Kleidung und allem, was mitfährt. */
    val bikeKg: Double = DEFAULT_BIKE_KG
) {
    /** `true`, sobald beide Werte gesetzt sind — vorher lässt sich W′ nicht rechnen. */
    val isConfigured: Boolean get() = criticalPowerWatts > 0 && wPrimeJoule > 0

    /**
     * Die CP, mit der die Live-Rechnung arbeitet, 0 = keine. Ohne CP zählt die FTP: Im Mittel
     * liegen beide gleichauf, im Einzelfall aber rund 30 W auseinander.
     */
    val usedCpWatts: Int get() = if (criticalPowerWatts > 0) criticalPowerWatts else ftpWatts

    /**
     * Werte für die Live-Rechnung, oder `null` ohne CP und FTP. Ohne W′ gilt ein vorsichtiger
     * üblicher Wert.
     *
     * @param karooKg Gewicht aus dem Karoo-Profil.
     * @param indoor drinnen senkt die Höhe der Strecke die CP nicht.
     */
    fun liveRider(karooKg: Double?, indoor: Boolean): Rider? {
        val cp = usedCpWatts.takeIf { it > 0 } ?: return null
        return Rider(
            cp = cp.toDouble(),
            wPrime = (wPrimeJoule.takeIf { it > 0 } ?: DEFAULT_W_PRIME_JOULE).toDouble(),
            riderKg = riderKg.takeIf { it > 0 }
                ?: karooKg?.takeIf { it in MIN_RIDER_KG..MAX_RIDER_KG }
                ?: DEFAULT_RIDER_KG,
            bikeKg = bikeKg,
            altitude = if (indoor) 0.0 else 1.0
        )
    }

    companion object {
        const val MIN_CRITICAL_POWER = 50
        const val MAX_CRITICAL_POWER = 600
        const val MIN_W_PRIME_JOULE = 1_000
        const val MAX_W_PRIME_JOULE = 50_000
        const val DEFAULT_W_PRIME_JOULE = 15_000
        const val MIN_RIDER_KG = 30.0
        const val MAX_RIDER_KG = 200.0
        const val DEFAULT_RIDER_KG = 75.0
        const val MIN_BIKE_KG = 4.0
        const val MAX_BIKE_KG = 60.0
        const val DEFAULT_BIKE_KG = 10.0
    }
}

/**
 * Vorrat und Verträglichkeit für die Live-Verpflegung.
 *
 * Wie [AthleteSettings] gehört das zur Person und nicht zum Plan.
 */
data class FuelSettings(
    /** Meldungen unterwegs. */
    val enabled: Boolean = true,
    val soundEnabled: Boolean = true,
    /** Alle Flaschen für die Fahrt, auch die, die unterwegs angereicht werden. */
    val bottles: Int = 0,
    val bottleMl: Int = 750,
    val bottleCarbs: Int = 0,
    /** Gels ohne Koffein. */
    val gels: Int = 0,
    val caffeineGels: Int = 0,
    val gelCarbs: Int = 30,
    /** Verträgliche Kohlenhydrate je Stunde. */
    val maxCarbsPerHour: Int = 90
) {
    val hasSupply: Boolean get() = bottles > 0 || gels + caffeineGels > 0
    val totalCarbs: Int get() = bottles * bottleCarbs + (gels + caffeineGels) * gelCarbs

    /** `null`, wenn unterwegs nichts gemeldet werden soll oder nichts dabei ist. */
    fun supply(): FuelSupply? = if (!enabled || !hasSupply) {
        null
    } else {
        FuelSupply(
            bottles = bottles,
            bottleMl = bottleMl.toDouble(),
            bottleCarbs = bottleCarbs.toDouble(),
            gels = gels,
            gelCarbs = gelCarbs.toDouble(),
            caffeineGels = caffeineGels,
            maxCarbsPerHour = maxCarbsPerHour.toDouble()
        )
    }

    companion object {
        const val MAX_BOTTLES = 20
        const val MIN_BOTTLE_ML = 200
        const val MAX_BOTTLE_ML = 3_000
        const val MAX_BOTTLE_CARBS = 400
        const val MAX_GELS = 40
        const val MIN_GEL_CARBS = 5
        const val MAX_GEL_CARBS = 120
        const val MIN_CARBS_PER_HOUR = 20
        const val MAX_CARBS_PER_HOUR = 150
    }
}

enum class DistanceBasis {
    RIDE_DISTANCE,
    ROUTE_DISTANCE
}

enum class TargetStatusColor {
    GRAY,
    GREEN,
    RED,
    YELLOW
}

data class PacingSegment(
    val id: String = UUID.randomUUID().toString(),
    val startKm: Double,
    val endKm: Double,
    val targetWatts: Int,
    /**
     * Untergrenze der anaeroben Reserve in diesem Segment, oder `null` ohne Vorgabe.
     *
     * Fällt W′ hier darunter, meldet sich die App, danach noch einmal bei 50 % und bei 25 % —
     * gedacht für Rennpläne wie „am Ende des ersten Anstiegs nicht unter 35 %".
     */
    val wPrimeFloorPercent: Int? = null
)

/**
 * Zeitbasierte Trink-Erinnerung.
 *
 * Bezugsgröße ist die reine Fahrzeit: Pausen und Auto-Pause zählen nicht mit, damit eine
 * lange Ampel oder eine Kaffeepause den Takt nicht verschiebt.
 */
data class HydrationSettings(
    val enabled: Boolean = false,
    val intervalMinutes: Int = 15,
    val alertSeconds: Int = 10,
    val soundEnabled: Boolean = true
) {
    companion object {
        const val MIN_INTERVAL_MINUTES = 1
        const val MAX_INTERVAL_MINUTES = 240
        const val MIN_ALERT_SECONDS = 3
        const val MAX_ALERT_SECONDS = 60
    }
}

enum class GelType { NORMAL, CAFFEINE }

/**
 * Ein Verpflegungspunkt auf der Strecke. [atKm] ist wie bei [PacingSegment] intern immer
 * ein Kilometerwert und bezieht sich auf dieselbe Distanzbasis wie das Pacing
 * (Routen- oder Tour-Distanz, je nach [AppSettings.distanceBasis]).
 */
data class NutritionPoint(
    val id: String = UUID.randomUUID().toString(),
    val atKm: Double,
    val type: GelType
)

data class NutritionSettings(
    val enabled: Boolean = false,
    val alertSeconds: Int = 15,
    val soundEnabled: Boolean = true,
    val points: List<NutritionPoint> = emptyList()
)

data class AppSettings(
    val rollingWindowSeconds: Int = 180,
    val referenceMetric: ReferenceMetric = ReferenceMetric.ROLLING_POWER,
    val distanceBasis: DistanceBasis = DistanceBasis.RIDE_DISTANCE,
    val upperToleranceWatts: Int = 10,
    val lowerToleranceWatts: Int = 10,
    val debounceSeconds: Int = 3,
    // Ohne Plan keine Vorgabe. Früher standen hier drei Beispielsegmente (200/220/240 W) — nach
    // einer Neuinstallation fuhr man damit nach Zielwerten, die niemand festgelegt hatte.
    val segments: List<PacingSegment> = emptyList(),
    val hydration: HydrationSettings = HydrationSettings(),
    val nutrition: NutritionSettings = NutritionSettings()
)
