package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.live.ClimbView
import io.hammerhead.rollingpower.live.FreeClimb
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.PacingMode
import java.util.Locale

/**
 * Eine Zeile des Testmodus: alle Rechenwerte eines Ticks.
 *
 * Gedacht zum maschinellen Nachrechnen — deshalb `schlüssel=wert`, durch Leerzeichen getrennt,
 * immer mit Dezimalpunkt ([Locale.ROOT]) und `-` für "kein Wert". Wird nur gebaut, wenn der
 * Testmodus an ist; im Normalbetrieb entsteht davon nichts.
 */
data class TickTrace(
    /** I = keine Fahrt, R = Aufzeichnung, P = Pause, A = Auto-Pause. */
    val ride: Char,
    val rideTimeSeconds: Long?,
    val rideTimeSource: String,
    /** Rohwert von RIDE_TIME (mit Pausen) — zum Vergleich mit der reinen Fahrzeit. */
    val totalTimeRaw: Double? = null,
    val powerRaw: Double?,
    val power3s: Double?,
    /** Der Wert, der in diesem Tick in den Rolling-Puffer ging, oder `null`. */
    val bufferSample: Double?,
    /** Der Leistungsmesser gilt als ausgefallen. */
    val powerMissing: Boolean = false,
    val windowClockMillis: Long,
    val rolling: Double?,
    val rollingCount: Int,
    val segmentRolling: Double?,
    val windowRestart: Boolean,
    val km: Double,
    val source: String,
    val settled: Boolean,
    val offRoute: Boolean,
    val tachoMeters: Double,
    /** Ohne GPS selbst gezählte Meter. */
    val bridgedMeters: Double = 0.0,
    val speed: Double? = null,
    val distanceToDestination: Double?,
    val rejoin: Double?,
    val segmentIndex: Int?,
    val targetWatts: Int?,
    val skipOffset: Int,
    val reference: Double?,
    val candidate: String,
    val color: String,
    val wPrimeInput: Double?,
    val wPrimeDeltaSeconds: Double?,
    val wPrimeJoule: Double?,
    val wPrimePercent: Double?,
    val depleting: Boolean,
    val hydrationIndex: Long?,
    val nutritionFired: Int,
    /** Live-Rechnung, `null` mit festem Plan. */
    val live: LiveOutput? = null,
    val climb: ClimbView? = null,
    /** Derselbe Anstieg laut Karoo, zum Vergleich. */
    val karooClimb: FreeClimb? = null
) {
    fun toLine(): String = StringBuilder(500)
        .kv("ride", ride.toString())
        .kv("rt", rideTimeSeconds?.toString())
        .kv("rtSrc", rideTimeSource)
        .kv("total", num(totalTimeRaw, 0))
        .kv("p", num(powerRaw, 1))
        .kv("p3", num(power3s, 1))
        .kv("buf", num(bufferSample, 1))
        .kv("miss", flag(powerMissing))
        .kv("win", num(windowClockMillis / 1000.0, 1))
        .kv("roll", num(rolling, 1))
        .kv("n", rollingCount.toString())
        .kv("segRoll", num(segmentRolling, 1))
        .kv("restart", flag(windowRestart))
        .kv("km", num(km, 3))
        .kv("src", source)
        .kv("settled", flag(settled))
        .kv("off", flag(offRoute))
        .kv("tacho", num(tachoMeters, 0))
        .kv("brg", num(bridgedMeters, 0))
        .kv("spd", num(speed, 1))
        .kv("dtd", num(distanceToDestination, 0))
        .kv("rejoin", num(rejoin, 0))
        .kv("seg", segmentIndex?.toString())
        .kv("tgt", targetWatts?.toString())
        .kv("skip", skipOffset.toString())
        .kv("ref", num(reference, 1))
        .kv("cand", candidate)
        .kv("color", color)
        .kv("wIn", num(wPrimeInput, 1))
        .kv("dt", num(wPrimeDeltaSeconds, 3))
        .kv("wJ", num(wPrimeJoule, 1))
        .kv("wPct", num(wPrimePercent, 2))
        .kv("dep", flag(depleting))
        .kv("hydIdx", hydrationIndex?.toString())
        .kv("nutFired", nutritionFired.toString())
        .kv("live", live?.status?.name)
        .kv("style", live?.style?.name)
        .kv("sect", live?.section)
        .kv("avg", num(live?.smoothedWatts, 1))
        .kv("ox", num(live?.oxygenWatts, 1))
        .kv("goal", num(live?.goalMeters, 0))
        .kv("goalS", num(live?.goalSeconds, 0))
        .kv("left", num(live?.secondsLeft, 0))
        .kv("fat", num(live?.fatigue, 3))
        .kv("climb", live?.nextClimb?.let { "${num(it.metersAhead, 0)}m@${num(it.watts, 0)}W" })
        .kv("burn", num(live?.carbsBurned, 1))
        .kv("eat", num(live?.carbsEaten, 0))
        .kv("top", climb?.kind?.name)
        .kv("topNo", climb?.number?.let { "$it/${climb.count}" })
        .kv("topS", climb?.seconds?.toString())
        .kv("topE", num(climb?.estimate, 1))
        .kv("topM", num(climb?.meters, 0))
        .kv("topH", num(climb?.gain, 1))
        .kv("topQ", num(climb?.expected, 3))
        .kv("topP", num(climb?.pace, 3))
        .kv("kTop", karooClimb?.let { "${num(it.metersLeft, 0)}m/${num(it.gainLeft, 1)}m" })
        .toString()
        .trimEnd()

    companion object {
        /**
         * Kopfzeile: womit gerechnet wird. Steht vor jedem Abschnitt, damit sich die Sekundenzeilen
         * ohne Blick in die Einstellungen nachrechnen lassen — auch das W′-Modell steht hier.
         */
        fun header(
            version: String,
            athlete: AthleteSettings,
            settings: AppSettings,
            mode: PacingMode = PacingMode.PLAN,
            supply: FuelSupply? = null
        ): String {
            val segments = settings.segments.joinToString(",") { s ->
                "${num(s.startKm, 3)}-${num(s.endKm, 3)}:${s.targetWatts}" +
                    (s.wPrimeFloorPercent?.let { "/w$it" } ?: "")
            }
            val fuel = supply?.let {
                "${it.bottles}x${num(it.bottleMl, 0)}ml/${num(it.bottleCarbs, 0)}g+" +
                    "${it.gels}+${it.caffeineGels}x${num(it.gelCarbs, 0)}g@${num(it.maxCarbsPerHour, 0)}"
            }
            return StringBuilder(320)
                .append("HEAD ")
                .kv("version", version)
                .kv("mode", mode.name)
                .kv("cp", athlete.criticalPowerWatts.toString())
                .kv("w0", athlete.wPrimeJoule.toString())
                .kv("ftp", athlete.ftpWatts.toString())
                .kv("kg", "${num(athlete.riderKg, 1)}+${num(athlete.bikeKg, 1)}")
                .kv("fuel", fuel)
                .kv("model", athlete.model.name)
                .kv("wAlerts", flag(athlete.alertsEnabled))
                .kv("window", settings.rollingWindowSeconds.toString())
                .kv("metric", settings.referenceMetric.name)
                .kv("basis", settings.distanceBasis.name)
                .kv("tolUp", settings.upperToleranceWatts.toString())
                .kv("tolDown", settings.lowerToleranceWatts.toString())
                .kv("debounce", settings.debounceSeconds.toString())
                .kv("hyd", if (settings.hydration.enabled) "${settings.hydration.intervalMinutes}min" else "off")
                .kv("nut", if (settings.nutrition.enabled) "${settings.nutrition.points.size}pts" else "off")
                .kv("segments", segments.ifEmpty { null })
                .toString()
                .trimEnd()
        }

        private fun StringBuilder.kv(key: String, value: String?): StringBuilder =
            append(key).append('=').append(value ?: "-").append(' ')

        private fun flag(value: Boolean): String = if (value) "1" else "0"

        private fun num(value: Double?, decimals: Int): String? =
            value?.let { String.format(Locale.ROOT, "%.${decimals}f", it) }
    }
}
