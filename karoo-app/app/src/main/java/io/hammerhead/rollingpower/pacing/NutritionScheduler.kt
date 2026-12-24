package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.NutritionPoint

/**
 * Der ausgelöste Verpflegungspunkt.
 *
 * @param skippedCount wie viele frühere Punkte gleichzeitig fällig wurden und in dieser
 *   einen Meldung mit abgehandelt sind.
 */
data class NutritionTrigger(
    val point: NutritionPoint,
    val skippedCount: Int
)

/**
 * Entscheidet, wann ein Verpflegungspunkt gemeldet wird.
 *
 * Arbeitet auf demselben Kilometerstand wie das Pacing. Springt der — falsches Map-Matching,
 * Rerouting, Neustart —, darf kein Gel verloren gehen und keines doppelt kommen. Deshalb merkt
 * sich der Plan je Punkt, **wie** er erledigt wurde und bei welchem Tacho-Stand:
 *
 *  - **gemeldet:** Liegt der Punkt nach einem Rücksprung wieder voraus, zählt er beim Erreichen
 *    erst dann neu, wenn seit der Meldung mindestens [repeatAfterMeters] gefahren wurden. Wer nur
 *    ein Stück zurückgefahren ist, hat sein Gel schon gegessen.
 *  - **übersprungen** (in einer Sammelmeldung mitgezählt): wieder offen, sobald er nach einem
 *    Rücksprung deutlich voraus liegt — der Sprung nach vorn war dann ein Irrtum.
 *  - **still abgehakt** (vor der ersten Beobachtung oder vor der jetzigen Position eingefügt):
 *    wieder offen, sobald er voraus liegt. Er wurde ja nie gemeldet.
 */
class NutritionScheduler(
    private val repeatAfterMeters: Double = DEFAULT_REPEAT_AFTER_METERS,
    private val backJumpKm: Double = DEFAULT_BACK_JUMP_KM,
    private val clearlyAheadKm: Double = DEFAULT_CLEARLY_AHEAD_KM
) {
    enum class Outcome { REPORTED, SKIPPED, SILENT }

    /** Wie ein Punkt erledigt wurde. [reopened]: Er liegt nach einem Rücksprung wieder voraus. */
    data class Record(
        val outcome: Outcome,
        val atRideMeters: Double?,
        val reopened: Boolean = false
    )

    /** Was eine Fortsetzung der Fahrt nach einem Neustart wissen muss. */
    data class State(
        val records: Map<String, Record>,
        val knownIds: Set<String>,
        val lastKm: Double?
    )

    private val records = HashMap<String, Record>()
    private val knownIds = HashSet<String>()

    /** Letzter verlässlicher Kilometerstand, `null` vor der ersten Beobachtung. */
    private var lastKm: Double? = null

    /** Anzahl erledigter Punkte — nur für Tests und Diagnose. */
    val firedCount: Int get() = records.size

    fun reset() {
        records.clear()
        knownIds.clear()
        lastKm = null
    }

    fun state(): State = State(HashMap(records), HashSet(knownIds), lastKm)

    fun restore(state: State) {
        reset()
        records.putAll(state.records)
        knownIds.addAll(state.knownIds)
        lastKm = state.lastKm
    }

    /**
     * @param progressReliable ob [km] aus der Quelle stammt, die für diese Fahrt gilt.
     *   Solange das nicht zutrifft, wird weder initialisiert noch ausgelöst. Grund: Nach
     *   einem Neustart der Extension mitten im Rennen steht der Kilometerstand im ersten
     *   Tick oft noch auf 0 und springt erst danach auf den echten Wert — die erste
     *   Beobachtung hätte dann nichts abgehakt und der Sprung eine Alarmsalve ausgelöst.
     *   Bei Routen-Basis kommt hinzu, dass die ersten Ticks auf Tacho-Distanz laufen; nach
     *   einer Anreise zum Start wurden so Punkte vor dem echten Routenfortschritt still
     *   abgehakt und nie gemeldet.
     * @param rideMeters Tacho-Stand. Fehlt er, wird Gemeldetes nie wiederholt.
     */
    fun update(
        km: Double,
        points: List<NutritionPoint>,
        enabled: Boolean,
        progressReliable: Boolean = true,
        rideMeters: Double? = null
    ): NutritionTrigger? {
        if (!enabled || points.isEmpty()) {
            // Beim späteren Einschalten gilt wieder die erste Beobachtung: Was dann schon hinter
            // einem liegt, wird nicht als Salve nachgeholt.
            lastKm = null
            return null
        }
        if (!progressReliable) return null

        val previousKm = lastKm
        if (previousKm != null && km < previousKm - backJumpKm) reopenPointsAhead(km, points)

        // Läuft im Sekundentakt, deshalb eine einfache Schleife statt filter/sortedBy — ohne
        // neue Listen je Tick und ohne vorausgesetzte Sortierung.
        var latest: NutritionPoint? = null
        var dueCount = 0
        for (point in points) {
            val isNew = knownIds.add(point.id)
            if (point.atKm > km || !isDue(point, rideMeters)) continue
            if (previousKm == null || (isNew && point.atKm <= previousKm)) {
                // Erste Beobachtung oder nachträglich hinter die jetzige Position gesetzt: still
                // abhaken. Ohne das gäbe es nach einem Neustart oder Planwechsel mitten in der
                // Fahrt eine Salve von Meldungen für längst gegessene Gels.
                records[point.id] = Record(Outcome.SILENT, rideMeters)
                continue
            }
            records[point.id] = Record(Outcome.SKIPPED, rideMeters)
            dueCount++
            if (latest == null || point.atKm >= latest.atKm) latest = point
        }
        lastKm = km

        // Mehrere gleichzeitig fällig (Abkürzung oder Vorwärts-Re-Anchor): nur der mit dem
        // größten Kilometer wird gemeldet, damit keine Alarmsalve entsteht. Die übrigen
        // gelten als erledigt und werden in der Meldung mitgezählt.
        return latest?.let { point ->
            records[point.id] = Record(Outcome.REPORTED, rideMeters)
            NutritionTrigger(point = point, skippedCount = dueCount - 1)
        }
    }

    private fun isDue(point: NutritionPoint, rideMeters: Double?): Boolean {
        val record = records[point.id] ?: return true
        if (!record.reopened) return false
        val since = record.atRideMeters
        if (rideMeters != null && since != null && rideMeters - since >= repeatAfterMeters) return true
        // Kurz nach der Meldung schon wieder hier: erledigt, auch wenn man stehen bleibt.
        records[point.id] = record.copy(reopened = false)
        return false
    }

    private fun reopenPointsAhead(km: Double, points: List<NutritionPoint>) {
        for (point in points) {
            if (point.atKm <= km) continue
            val record = records[point.id] ?: continue
            val neverReported = record.outcome == Outcome.SILENT ||
                (record.outcome == Outcome.SKIPPED && point.atKm - km > clearlyAheadKm)
            if (neverReported) {
                records.remove(point.id)
            } else {
                records[point.id] = record.copy(reopened = true)
            }
        }
    }

    companion object {
        /**
         * So weit muss seit der Meldung gefahren worden sein, bevor derselbe Punkt nach einem
         * Rücksprung erneut zählt.
         */
        const val DEFAULT_REPEAT_AFTER_METERS = 5_000.0

        /** Kleinere Rücksprünge sind Streuung und öffnen nichts. */
        const val DEFAULT_BACK_JUMP_KM = 0.5

        /** Ab diesem Abstand voraus war ein übersprungener Punkt sicher noch nicht dran. */
        const val DEFAULT_CLEARLY_AHEAD_KM = 2.0
    }
}
