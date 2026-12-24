package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment

/**
 * Prüft einen Segmentplan auf die Fälle, die v1 stillschweigend durchgehen ließ:
 * Überlappungen wurden von `firstOrNull` nach Sortierreihenfolge aufgelöst, Lücken führten
 * unangekündigt zu `---` im Feld.
 */
object SegmentValidator {

    sealed class Issue {
        /** Start >= Ende, negativer Start, negative oder unmöglich hohe Zielwatt. */
        data class Invalid(val segment: PacingSegment) : Issue()

        data class Overlap(val first: PacingSegment, val second: PacingSegment) : Issue()

        data class Gap(val before: PacingSegment, val after: PacingSegment) : Issue()

        /** Sehr kurzes Segment (< 50 m), das im Fahrbetrieb kaum nutzbar ist (Audit M3). */
        data class ShortSegment(val segment: PacingSegment) : Issue()
    }

    fun validate(segments: List<PacingSegment>): List<Issue> {
        val issues = mutableListOf<Issue>()
        val sorted = segments.sortedBy { it.startKm }

        sorted.forEach { segment ->
            val invalid = !segment.startKm.isFinite() ||
                !segment.endKm.isFinite() ||
                segment.startKm < 0.0 ||
                segment.endKm <= segment.startKm ||
                segment.targetWatts < 0 ||
                segment.targetWatts > MAX_TARGET_WATTS
            if (invalid) {
                issues += Issue.Invalid(segment)
            } else if (segment.endKm - segment.startKm < MIN_RECOMMENDED_SEGMENT_KM) {
                issues += Issue.ShortSegment(segment)
            }
        }

        for (i in 0 until sorted.size - 1) {
            val current = sorted[i]
            val next = sorted[i + 1]
            when {
                next.startKm < current.endKm - EPSILON -> issues += Issue.Overlap(current, next)
                next.startKm > current.endKm + EPSILON -> issues += Issue.Gap(current, next)
            }
        }
        return issues
    }

    /**
     * Toleranz gegen reines Rundungsrauschen: 5 m.
     *
     * 1 mm (frühere Fassung) meldete schon Umrechnungsrauschen als Lücke. Bewusst aber nicht
     * die 20 m, die ein externes Review vorschlug — das hätte echte Überlappungen
     * verschwiegen. Die eigentliche Ursache der Scheinlücken, das Zurückschreiben gerundeter
     * Werte beim Bearbeiten, ist in DistanceParser.resolveEdited behoben.
     *
     * Muss mit `EPSILON_KM` in `windows-planer/karoo_plan_tool/validation.py`
     * übereinstimmen, damit Tool und App dasselbe beanstanden.
     */
    const val EPSILON_KM = 0.005
    private const val EPSILON = EPSILON_KM

    /**
     * Mehr ist keine Vorgabe, sondern ein Tippfehler. Muss mit `MAX_TARGET_WATTS` im PC-Planer
     * (`validation.py`) übereinstimmen.
     */
    const val MAX_TARGET_WATTS = 2_000

    /** Empfohlene Mindestlänge eines Segments (50 m); kürzere lösen eine Warnung aus. */
    const val MIN_RECOMMENDED_SEGMENT_KM = 0.05
}
