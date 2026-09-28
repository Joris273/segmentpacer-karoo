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
 * Arbeitet auf demselben Kilometerstand wie das Pacing und erbt dadurch dessen Verhalten:
 * Bei Off-Route friert `RouteProgressTracker` den Wert ein, sodass hier nichts ausgelöst
 * wird; nach einem Re-Anchor greift die Nachhol-Regel automatisch.
 */
class NutritionScheduler {

    private val fired = mutableSetOf<String>()
    private var initialized = false

    /** Nur für Tests und Diagnose. */
    val firedCount: Int get() = fired.size

    fun reset() {
        fired.clear()
        initialized = false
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
     */
    fun update(
        km: Double,
        points: List<NutritionPoint>,
        enabled: Boolean,
        progressReliable: Boolean = true
    ): NutritionTrigger? {
        if (!enabled || points.isEmpty()) return null
        if (!progressReliable) return null

        // Läuft im Sekundentakt, deshalb eine einfache Schleife statt filter/sortedBy — ohne
        // neue Listen je Tick und ohne vorausgesetzte Sortierung. Alle fälligen Punkte gelten
        // danach als erledigt; ein Rückwärtssprung nach Rerouting kann deshalb nichts erneut
        // auslösen.
        var latest: NutritionPoint? = null
        var dueCount = 0
        for (point in points) {
            if (point.atKm > km || point.id in fired) continue
            fired += point.id
            dueCount++
            if (latest == null || point.atKm >= latest.atKm) latest = point
        }

        if (!initialized) {
            // Erste Beobachtung: alles bereits Passierte still abhaken. Ohne das gäbe es
            // nach einem Neustart mitten in der Fahrt eine Salve von Meldungen für
            // längst gegessene Gels.
            initialized = true
            return null
        }

        // Mehrere gleichzeitig fällig (Abkürzung oder Vorwärts-Re-Anchor): nur der mit dem
        // größten Kilometer wird gemeldet, damit keine Alarmsalve entsteht. Die übrigen
        // gelten als erledigt und werden in der Meldung mitgezählt.
        return latest?.let { NutritionTrigger(point = it, skippedCount = dueCount - 1) }
    }
}
