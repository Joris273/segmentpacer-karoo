package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.TargetStatusColor

/**
 * Vergleicht Ist- gegen Ziel-Leistung und entprellt den Farbwechsel.
 *
 * Unverändert in der Sache gegenüber v1, aber aus dem Service herausgelöst und damit
 * testbar. Neu ist nur [effectiveDebounceSeconds].
 */
class ColorStateMachine {

    private var current: TargetStatusColor = TargetStatusColor.GRAY
    private var pending: TargetStatusColor? = null
    private var pendingSinceMillis: Long = 0L

    val color: TargetStatusColor get() = current

    fun reset() {
        current = TargetStatusColor.GRAY
        pending = null
        pendingSinceMillis = 0L
    }

    /**
     * Sofort grau, ohne Entprellung — für den Ausfall des Leistungsmessers. Eine alte Bewertung
     * („grün, alles gut“) ist dann schlimmer als keine.
     */
    fun forceGray(): TargetStatusColor {
        reset()
        return current
    }

    /** Reiner Toleranzvergleich ohne Entprellung. */
    fun evaluate(
        actualPower: Double?,
        targetWatts: Int?,
        upperToleranceWatts: Int,
        lowerToleranceWatts: Int,
        rideActive: Boolean,
        ridePaused: Boolean
    ): TargetStatusColor = when {
        !rideActive || ridePaused || targetWatts == null || actualPower == null ->
            TargetStatusColor.GRAY
        actualPower > targetWatts + upperToleranceWatts -> TargetStatusColor.RED
        actualPower < targetWatts - lowerToleranceWatts -> TargetStatusColor.YELLOW
        else -> TargetStatusColor.GREEN
    }

    /** Übernimmt [candidate] erst, wenn er [debounceSeconds] lang stabil anliegt. */
    fun update(
        candidate: TargetStatusColor,
        nowMillis: Long,
        debounceSeconds: Int
    ): TargetStatusColor {
        if (candidate == current) {
            pending = null
            pendingSinceMillis = 0L
            return current
        }
        if (pending != candidate) {
            pending = candidate
            pendingSinceMillis = nowMillis
            // Kein vorzeitiges return: bei debounceSeconds = 0 bedeutet "keine
            // Entprellung" auch wirklich sofort. v1 verlor hier immer einen ganzen Tick.
        }
        val elapsedSeconds = (nowMillis - pendingSinceMillis) / 1000L
        if (elapsedSeconds >= debounceSeconds) {
            current = candidate
            pending = null
            pendingSinceMillis = 0L
        }
        return current
    }

    companion object {
        /** Segmente unterhalb dieser Länge gelten als kurz. */
        const val SHORT_SEGMENT_KM = 0.5

        const val SHORT_SEGMENT_DEBOUNCE_SECONDS = 1

        /**
         * Bei sehr kurzen Segmenten frisst die konfigurierte Entprellung einen erheblichen
         * Teil der Segmentdauer — ein 100-m-Segment wäre sonst praktisch nie grün.
         */
        fun effectiveDebounceSeconds(segment: PacingSegment?, configured: Int): Int {
            if (segment == null) return configured
            val lengthKm = segment.endKm - segment.startKm
            return if (lengthKm > 0 && lengthKm < SHORT_SEGMENT_KM) {
                minOf(configured, SHORT_SEGMENT_DEBOUNCE_SECONDS)
            } else {
                configured
            }
        }
    }
}
