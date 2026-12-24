package io.hammerhead.rollingpower.pacing

import kotlin.math.abs

/**
 * Entscheidet nach einem Neustart der App oder des Karoo, ob die laufende Fahrt **dieselbe** ist
 * wie die zuletzt gesicherte.
 *
 * Das SDK kennt keine Fahrt-Kennung, und nach einem Geräteneustart meldet der Karoo zuerst „keine
 * Fahrt“, bevor er die unterbrochene fortsetzt. Verglichen werden deshalb Aufzeichnungszeit,
 * Tacho und Fahrtbeginn. Beides wäre schlimm: eine fortgesetzte Fahrt zu vergessen (alle Gels
 * weg, W′ wieder voll) wie eine neue mit altem Stand zu beginnen.
 *
 * Die Entscheidung fällt erst nach einigen Ticks mit echten Werten — unmittelbar nach dem Start
 * können noch Nachzügler der vorigen Fahrt eintreffen. Bis dahin ruhen alle Meldungen.
 */
class RideResume(
    private val confirmTicks: Int = DEFAULT_CONFIRM_TICKS,
    private val maxWaitMillis: Long = DEFAULT_MAX_WAIT_MS
) {
    enum class Decision {
        /** Es gibt nichts (mehr) zu entscheiden. */
        NONE,
        WAIT,
        /** Dieselbe Fahrt: Stand übernehmen. */
        RESUME,
        /** Eine andere Fahrt: Stand verwerfen. */
        NEW
    }

    private var candidate: RideSnapshot? = null
    private var startedAtMillis = 0L
    private var ticksWithTime = 0

    /** Solange `true`, darf nichts gemeldet, abgehakt oder überschrieben werden. */
    val pending: Boolean get() = candidate != null

    /** Der zu prüfende Stand; nach [Decision.RESUME] zu übernehmen. */
    val snapshot: RideSnapshot? get() = candidate

    fun reset() {
        candidate = null
        ticksWithTime = 0
    }

    /** Eine Fahrt beginnt oder läuft bereits. Offensichtlich alte Stände scheiden sofort aus. */
    fun begin(saved: RideSnapshot?, nowMillis: Long, wallMillis: Long) {
        reset()
        startedAtMillis = nowMillis
        if (saved == null) return
        val age = wallMillis - saved.savedAtWallMillis
        val maxAge = if (saved.ended) MAX_AGE_ENDED_MS else MAX_AGE_MS
        if (age <= maxAge && age >= -CLOCK_TOLERANCE_MS) candidate = saved
    }

    /**
     * Pro Tick einer aktiven Fahrt aufrufen. Nach [Decision.RESUME] oder [Decision.NEW] ist die
     * Frage beantwortet; der Aufrufer schließt mit [reset] ab.
     *
     * @param rideTimeSeconds Aufzeichnungszeit laut Karoo, `null` solange sie fehlt.
     * @param rideMeters Tacho laut Karoo, `null` solange er fehlt.
     * @param totalSeconds Zeit seit Fahrtbeginn einschließlich Pausen, falls bekannt.
     */
    fun update(
        nowMillis: Long,
        wallMillis: Long,
        rideTimeSeconds: Long?,
        rideMeters: Double?,
        totalSeconds: Long?
    ): Decision {
        val saved = candidate ?: return Decision.NONE
        if (rideTimeSeconds != null) {
            ticksWithTime++
            if (ticksWithTime < confirmTicks) return Decision.WAIT
            return if (isSameRide(saved, wallMillis, rideTimeSeconds, rideMeters, totalSeconds)) {
                Decision.RESUME
            } else {
                Decision.NEW
            }
        }
        if (nowMillis - startedAtMillis < maxWaitMillis) return Decision.WAIT
        // Keine Zeit vom Karoo: Nur ein frischer Abbruch spricht dann noch für dieselbe Fahrt.
        val fresh = !saved.ended && wallMillis - saved.savedAtWallMillis <= BLIND_RESUME_MAX_AGE_MS
        val metersFit = rideMeters == null || rideMeters >= saved.rideMeters - LOST_METERS
        return if (fresh && metersFit) Decision.RESUME else Decision.NEW
    }

    private fun isSameRide(
        saved: RideSnapshot,
        wallMillis: Long,
        rideTimeSeconds: Long,
        rideMeters: Double?,
        totalSeconds: Long?
    ): Boolean {
        // Der Karoo sichert seine Aufzeichnung nur einmal je Minute; so viel fehlt ihr nach einem
        // Neustart des Geräts. Eine ordentlich beendete Fahrt hat nichts verloren.
        val lostSeconds = if (saved.ended) TOLERANCE_SECONDS else LOST_SECONDS
        val lostMeters = if (saved.ended) TOLERANCE_METERS else LOST_METERS
        if (rideTimeSeconds < saved.rideTimeSeconds - lostSeconds) return false
        if (rideMeters != null && rideMeters < saved.rideMeters - lostMeters) return false

        val savedStart = saved.rideStartWallMillis
        if (totalSeconds != null && savedStart != null) {
            return abs(wallMillis - totalSeconds * 1000L - savedStart) <= CLOCK_TOLERANCE_MS
        }
        // Ohne Fahrtbeginn: Die Aufzeichnung kann nicht schneller gewachsen sein als die Uhr.
        val grownMillis = (rideTimeSeconds - saved.rideTimeSeconds) * 1000L
        return grownMillis <= wallMillis - saved.savedAtWallMillis + CLOCK_TOLERANCE_MS
    }

    companion object {
        const val DEFAULT_CONFIRM_TICKS = 3
        const val DEFAULT_MAX_WAIT_MS = 10_000L

        /** Älter gehört ein Stand sicher zu einer anderen Fahrt. */
        const val MAX_AGE_MS = 12 * 3_600_000L

        /** Nach ordentlichem Ende lohnt die Prüfung nur noch kurz — sonst wartet jeder Start. */
        const val MAX_AGE_ENDED_MS = 10 * 60_000L

        private const val BLIND_RESUME_MAX_AGE_MS = 5 * 60_000L

        /** Spielraum für Uhrkorrekturen durch GPS oder Netz. */
        private const val CLOCK_TOLERANCE_MS = 10 * 60_000L

        private const val TOLERANCE_SECONDS = 15L
        private const val TOLERANCE_METERS = 100.0
        private const val LOST_SECONDS = 120L

        /** Reicht auch für eine Minute schnelle Abfahrt. */
        private const val LOST_METERS = 3_000.0
    }
}
