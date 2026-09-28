package io.hammerhead.rollingpower.model

import java.util.UUID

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
 * Quellen in `wprime-karoo-extension-spec.md`: Skiba 2015 (Differentialmodell, Standard für
 * Echtzeitgeräte), Skiba 2012 (empirische Zeitkonstante), Bartram 2018 (schnellere Erholung
 * gut trainierter Fahrer).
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
    val model: WPrimeModel = WPrimeModel.SKIBA_ODE,
    val alertsEnabled: Boolean = true,
    val soundEnabled: Boolean = true
) {
    /** `true`, sobald beide Werte gesetzt sind — vorher lässt sich W′ nicht rechnen. */
    val isConfigured: Boolean get() = criticalPowerWatts > 0 && wPrimeJoule > 0

    companion object {
        const val MIN_CRITICAL_POWER = 50
        const val MAX_CRITICAL_POWER = 600
        const val MIN_W_PRIME_JOULE = 1_000
        const val MAX_W_PRIME_JOULE = 50_000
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
     * Fällt W′ hier darunter, meldet sich die App einmal — gedacht für Rennpläne wie
     * „am Ende des ersten Anstiegs nicht unter 35 %".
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
    // Feste Ids: Die Standardsegmente werden bei jedem Laden neu gebaut. Mit zufälligen Ids
    // hatte das Segment nach jedem Neuladen der Einstellungen eine neue Identität — Segmentschnitt
    // geleert, Hysterese verloren, W′-Warnung neu scharf.
    val segments: List<PacingSegment> = listOf(
        PacingSegment(id = "default-1", startKm = 0.0, endKm = 10.0, targetWatts = 200),
        PacingSegment(id = "default-2", startKm = 10.0, endKm = 25.0, targetWatts = 220),
        PacingSegment(id = "default-3", startKm = 25.0, endKm = 40.0, targetWatts = 240)
    ),
    val hydration: HydrationSettings = HydrationSettings(),
    val nutrition: NutritionSettings = NutritionSettings()
)
