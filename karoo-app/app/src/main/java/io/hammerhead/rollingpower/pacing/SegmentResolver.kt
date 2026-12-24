package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment

/**
 * Wählt das aktive Pacing-Segment zum aktuellen Kilometerstand.
 *
 * Zwei Dinge, die der alte Code nicht hatte:
 *
 *  1. **Grenz-Hysterese.** Ohne sie lässt Odometer-/GPS-Jitter an einer Segmentgrenze die
 *     Zielwatt sekündlich hin- und herspringen — also genau die Zahl, auf die der Fahrer
 *     tritt.
 *  2. **Genau eine Auflösungsregel.** Vorher gab es zwei widersprüchliche Fallbacks auf
 *     `segments.first()`, einer davon ganz ohne Distanzprüfung. Beides ist ersatzlos
 *     entfallen: außerhalb aller Segmente gibt es kein Ziel.
 *
 * Die Hysterese ist bewusst **lokal** um das gehaltene Segment und keine globale
 * Vorwärts-Monotonie — sonst könnte der Re-Anchor nach einem Rerouting nicht rückwärts
 * springen.
 *
 * ## Manueller Segmentwechsel (Bonus-Action „Segment vor/zurück")
 *
 * Ein Wechsel **pinnt ein bestimmtes Segment**, statt einen relativen Versatz zu merken.
 * Eine frühere Fassung führte einen Offset: Wer in Segment 0 vorzeitig auf Segment 1 sprang,
 * bekam bei Erreichen von km 10 plötzlich Segment 2 angezeigt — der Rest des Rennplans lief
 * dauerhaft um ein Segment versetzt, und im letzten Segment zeigte „vor" nur noch `---`.
 *
 * Aufgehoben wird der Pin, sobald das geometrische Segment den Index
 * `max(gepinnter Index, Ausgangsindex + 1)` erreicht. Das deckt beide Richtungen ab:
 *  - **vorwärts** endet der Pin, wenn man das gewählte Segment tatsächlich erreicht,
 *  - **rückwärts** endet er beim nächsten Segmentwechsel. Ein Pin, der erst beim
 *    Erreichen des gewählten Segments endete, bliebe hier für immer bestehen — das frühere
 *    Segment erreicht man ja nie wieder.
 */
class SegmentResolver(
    private val hysteresisKm: Double = DEFAULT_HYSTERESIS_KM
) {
    /** Manueller Segmentwechsel, wie ihn eine Fortsetzung der Fahrt nach einem Neustart braucht. */
    data class State(val pinnedId: String, val pinKm: Double)

    private var heldId: String? = null

    private var pinnedId: String? = null

    /** Kilometerstand beim Setzen des Pins — daraus ergibt sich der Ausgangsindex. */
    private var pinKm: Double = 0.0

    private var displayOffset: Int = 0

    /** Aktuell wirksame manuelle Verschiebung gegenüber dem geometrischen Segment. */
    val currentSkipOffset: Int get() = displayOffset

    /**
     * Löst nur die Hysterese. Ein manueller Pin bleibt bestehen: Er zeigt auf ein
     * bestimmtes Segment und behält bei einem Sprung des Kilometerstands seine Bedeutung.
     * Eine frühere Fassung verwarf ihn hier — schon ein kurzer Off-Route-Moment in einer
     * Unterführung löschte dann den bewusst gewählten Wechsel.
     */
    fun reanchor() {
        heldId = null
    }

    /** Hebt den manuellen Wechsel auf — bei neuer Route oder auf ausdrücklichen Wunsch. */
    fun clearPin() {
        pinnedId = null
        displayOffset = 0
    }

    fun reset() {
        heldId = null
        clearPin()
    }

    fun state(): State? = pinnedId?.let { State(it, pinKm) }

    fun restore(state: State?) {
        reset()
        if (state == null) return
        pinnedId = state.pinnedId
        pinKm = state.pinKm
    }

    /**
     * Wechselt ausgehend vom gerade angezeigten Segment um [delta] Segmente, begrenzt auf den
     * Plan. Landet der Wechsel wieder auf dem geometrischen Segment, ist er aufgehoben.
     */
    fun shift(delta: Int, km: Double, segments: List<PacingSegment>) {
        if (segments.isEmpty() || delta == 0) return
        val geometric = resolveGeometric(km, segments)
        val shown = pinnedSegment(segments) ?: geometric
        val baseIndex = shown?.let { s -> segments.indexOfFirst { it.id == s.id } }
            ?: lastStartedIndex(km, segments)
        val target = segments[(baseIndex + delta).coerceIn(0, segments.lastIndex)]

        if (target.id == geometric?.id) {
            clearPin()
            return
        }
        // Beim Weiterschalten eines bestehenden Pins bleibt der ursprüngliche Ausgangspunkt
        // maßgeblich, sonst verschöbe sich die Aufhebungsregel mit jedem Tastendruck.
        if (pinnedId == null) pinKm = km
        pinnedId = target.id
    }

    /**
     * @param segments muss nach `startKm` sortiert sein (das leistet `SettingsManager`).
     *   Bei Überlappungen gewinnt dadurch deterministisch das Segment mit dem kleineren
     *   Startkilometer.
     */
    fun resolve(km: Double, segments: List<PacingSegment>): PacingSegment? {
        if (segments.isEmpty()) {
            reset()
            return null
        }
        val geometric = resolveGeometric(km, segments)
        val pinned = pinnedSegment(segments)
        if (pinned == null) {
            // Kein Pin, oder das gepinnte Segment gibt es nach einer Planänderung nicht mehr.
            clearPin()
            return geometric
        }

        val pinnedIndex = segments.indexOfFirst { it.id == pinned.id }
        val baseIndex = lastStartedIndex(pinKm, segments)

        if (geometric == null) {
            // Hinter dem Planende gibt es kein Ziel mehr — auch kein gepinntes. In einer
            // Lücke oder vor dem Plan bleibt die bewusste Wahl dagegen bestehen.
            if (km >= segments.last().endKm) {
                clearPin()
                return null
            }
            displayOffset = pinnedIndex - baseIndex
            return pinned
        }

        val geometricIndex = segments.indexOfFirst { it.id == geometric.id }
        if (geometricIndex >= maxOf(pinnedIndex, baseIndex + 1)) {
            clearPin()
            return geometric
        }
        displayOffset = pinnedIndex - geometricIndex
        return pinned
    }

    private fun pinnedSegment(segments: List<PacingSegment>): PacingSegment? =
        pinnedId?.let { id -> segments.firstOrNull { it.id == id } }

    /** Index des letzten Segments, das bei [km] schon begonnen hat; -1 vor dem Plan. */
    private fun lastStartedIndex(km: Double, segments: List<PacingSegment>): Int =
        segments.indexOfLast { it.startKm <= km }

    private fun resolveGeometric(km: Double, segments: List<PacingSegment>): PacingSegment? {
        val next = segments.firstOrNull { km >= it.startKm && km < it.endKm }
        val held = heldId?.let { id -> segments.firstOrNull { it.id == id } }
        if (held != null) {
            if (next?.id == held.id) return held
            // Audit M3: Hysterese proportional auf höchstens 25 % der jeweiligen Segmentlänge
            // deckeln, damit kurze Segmente (< 120 m) weder übersprungen noch halb aufgefressen
            // werden. Für Segmente ab 120 m bleibt der volle Wert (30 m) unverändert.
            val effectiveHysteresis = effectiveHysteresisKm(held, next)
            if (km >= held.startKm - effectiveHysteresis &&
                km < held.endKm + effectiveHysteresis
            ) {
                return held
            }
        }
        heldId = next?.id
        return next
    }

    private fun effectiveHysteresisKm(held: PacingSegment, next: PacingSegment?): Double {
        val heldCap = (held.endKm - held.startKm).coerceAtLeast(0.0) * MAX_HYSTERESIS_SHARE
        val nextCap = next?.let { (it.endKm - it.startKm).coerceAtLeast(0.0) * MAX_HYSTERESIS_SHARE }
            ?: Double.POSITIVE_INFINITY
        return minOf(hysteresisKm, heldCap, nextCap)
    }

    companion object {
        /** 30 m Übersteuerung, bevor ein Segment verlassen wird. */
        const val DEFAULT_HYSTERESIS_KM = 0.03

        /** Höchstanteil der Segmentlänge, den die Hysterese einnehmen darf (Audit M3). */
        const val MAX_HYSTERESIS_SHARE = 0.25
    }
}
