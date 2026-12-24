package io.hammerhead.rollingpower.pacing

import kotlin.math.exp
import kotlin.math.max

/**
 * Zählt die Strecke mit, die dem Karoo ohne GPS entgeht.
 *
 * Am Karoo 3 gemessen (Dezember 2026): Ohne GPS bleibt die Distanz sofort stehen, sogar mit
 * laufendem Tempo-Sensor, und wird danach nicht nachgeholt. Die Fahrt pausiert dabei nicht. Tacho
 * und Restdistanz stehen im Tunnel also gemeinsam still, und mit ihnen stünde der Kilometer des
 * Plans samt Zielwatt und Gels.
 *
 * Gezählt wird nach dem Tempo-Sensor. Ohne ihn verstummt auch die Geschwindigkeit; dann gilt die
 * letzte, solange getreten wird und höchstens [blindMillis] lang. Genau ist das nicht, aber es hält
 * den Plan am Laufen, bis hinter dem Tunnel der Routenstand wieder stimmt.
 */
class DistanceBridge(
    private val detectMillis: Long = DEFAULT_DETECT_MILLIS,
    private val blindMillis: Long = DEFAULT_BLIND_MILLIS
) {
    /** Bisher zusätzlich zur Distanz des Karoo gezählte Meter. */
    var meters: Double = 0.0
        private set

    /** Gerade läuft eine Lücke, in der schon Strecke dazugekommen ist. */
    val active: Boolean get() = metersBeforeGap?.let { meters > it } ?: false

    private var lastRideMeters: Double? = null

    /** Seit wann die Distanz stillsteht, obwohl sie sich ändern müsste. */
    private var stalledSinceMillis = 0L
    private var lastTickMillis = 0L
    private var lastPedalMillis: Long? = null

    /** Geglättete Geschwindigkeit der letzten Sekunden mit Distanz, in m/s. */
    private var cruiseSpeed = 0.0

    /** Stand von [meters] zu Beginn der laufenden Lücke, `null` außerhalb. */
    private var metersBeforeGap: Double? = null

    fun reset() {
        meters = 0.0
        lastRideMeters = null
        stalledSinceMillis = 0L
        lastTickMillis = 0L
        lastPedalMillis = null
        cruiseSpeed = 0.0
        metersBeforeGap = null
    }

    fun restore(savedMeters: Double) {
        reset()
        meters = if (savedMeters.isFinite()) max(0.0, savedMeters) else 0.0
    }

    /**
     * @param rideMeters Distanz des Karoo, `null` solange noch keine kam.
     * @param recording die Fahrt läuft und pausiert nicht.
     * @param speed aktuelle Geschwindigkeit in m/s, `null` wenn der Karoo gerade keine kennt.
     * @param watts aktuelle Leistung, `null` ohne Leistungsmesser.
     * @return [meters]
     */
    fun update(
        nowMillis: Long,
        rideMeters: Double?,
        recording: Boolean,
        speed: Double?,
        watts: Double?
    ): Double {
        val sinceTickMillis = nowMillis - lastTickMillis
        lastTickMillis = nowMillis
        if (watts != null && watts >= MIN_PEDAL_WATTS) lastPedalMillis = nowMillis

        val last = lastRideMeters
        val standing = speed != null && speed < MIN_SPEED
        if (rideMeters == null || last == null || rideMeters < last || !recording || standing) {
            lastRideMeters = rideMeters
            endGap(nowMillis)
            return meters
        }

        val stalledMillis = nowMillis - stalledSinceMillis
        val advance = rideMeters - last
        if (advance >= MIN_ADVANCE_METERS) {
            val before = metersBeforeGap
            if (before != null) {
                // Holt der Karoo die Lücke doch noch nach, darf sie nicht doppelt zählen.
                val ordinary = (speed ?: cruiseSpeed) * sinceTickMillis / 1000.0
                meters = max(before, meters - max(0.0, advance - ordinary))
            } else if (stalledMillis > 0) {
                val seconds = stalledMillis / 1000.0
                val weight = 1.0 - exp(-seconds / CRUISE_SECONDS)
                cruiseSpeed += (advance / seconds - cruiseSpeed) * weight
            }
            lastRideMeters = rideMeters
            endGap(nowMillis)
            return meters
        }
        if (stalledMillis < detectMillis) return meters

        val assumed = when {
            speed != null -> speed
            stalledMillis <= blindMillis && isPedalling(nowMillis) -> cruiseSpeed
            else -> 0.0
        }
        // Beim ersten Mal zählt die ganze Zeit seit der letzten Distanz, danach Tick für Tick.
        val countedMillis = if (metersBeforeGap == null) stalledMillis else sinceTickMillis
        if (metersBeforeGap == null) metersBeforeGap = meters
        meters += assumed * countedMillis / 1000.0
        return meters
    }

    private fun endGap(nowMillis: Long) {
        stalledSinceMillis = nowMillis
        metersBeforeGap = null
    }

    private fun isPedalling(nowMillis: Long): Boolean =
        lastPedalMillis?.let { nowMillis - it <= COAST_MILLIS } ?: false

    companion object {
        /** So lange darf die Distanz stillstehen, bevor die Strecke selbst gezählt wird. */
        const val DEFAULT_DETECT_MILLIS = 5_000L

        /** Länger wird ohne Tempo-Sensor nicht geschätzt, der Fehler wüchse mit jeder Minute. */
        const val DEFAULT_BLIND_MILLIS = 600_000L

        /** Darunter (m/s) gilt es als Stehen: Dann steht die Distanz zu Recht. */
        private const val MIN_SPEED = 0.5

        /** Kleinere Änderungen der Distanz sind keine Fahrt. */
        private const val MIN_ADVANCE_METERS = 0.5

        private const val MIN_PEDAL_WATTS = 20.0

        /** So lange zählt Rollen noch als Fahren. */
        private const val COAST_MILLIS = 30_000L

        /** Zeitkonstante der letzten Geschwindigkeit, kurz genug für einen Tunnel nach einer Ampel. */
        private const val CRUISE_SECONDS = 6.0
    }
}
