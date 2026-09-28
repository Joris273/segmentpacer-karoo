package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment

/**
 * Meldet, wenn die anaerobe Reserve die Untergrenze des aktuellen Segments unterschreitet.
 *
 * Gemeldet wird **einmal je Segment**: Eine Warnung, die im Sekundentakt wiederkommt,
 * während man ohnehin am Limit fährt, hilft niemandem. Mit dem Segment beginnt sie von vorn
 * — jedes Segment hat seine eigene Vorgabe.
 *
 * Gleiches Muster wie [NutritionScheduler]: reine Logik, der Aufrufer schickt die Meldung.
 */
class WPrimeAlarm {

    private var firedForSegmentId: String? = null
    private var lastSegmentId: String? = null

    /** Zur Kontrolle in Tests. */
    var firedCount: Int = 0
        private set

    fun reset() {
        firedForSegmentId = null
        lastSegmentId = null
        firedCount = 0
    }

    /**
     * @param percent verbleibende Reserve, oder `null`, wenn sie gerade nicht berechenbar ist
     *   (kein Sensorsignal, keine Athletenwerte).
     * @return die unterschrittene Grenze in Prozent, wenn jetzt zu melden ist, sonst `null`.
     */
    fun update(segment: PacingSegment?, percent: Double?, enabled: Boolean): Int? {
        if (segment?.id != lastSegmentId) {
            lastSegmentId = segment?.id
            firedForSegmentId = null
        }
        if (!enabled || segment == null || percent == null) return null

        val floor = segment.wPrimeFloorPercent ?: return null
        if (percent >= floor) return null
        if (firedForSegmentId == segment.id) return null

        firedForSegmentId = segment.id
        firedCount++
        return floor
    }
}
