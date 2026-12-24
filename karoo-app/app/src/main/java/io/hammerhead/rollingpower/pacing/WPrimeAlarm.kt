package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import kotlin.math.roundToInt

/**
 * Meldet, wenn die anaerobe Reserve die Untergrenze des aktuellen Segments unterschreitet.
 *
 * Gemeldet wird beim Unterschreiten der Grenze und danach noch einmal bei **50 %** und bei
 * **25 %**, frühestens nach einer Minute. Eine einzige Warnung, die man im Anstieg übersieht, ist
 * zu wenig; alle zehn Prozentpunkte zu warnen ist zu viel: Mit den Leistungsdaten eines echten
 * Bergrennens gerechnet, kamen so neun Meldungen in 15 Minuten, mit den festen Stufen fünf im
 * ganzen Rennen. Erholt sich die Reserve deutlich, wird die Stufe wieder scharf. Jedes Segment
 * hat seine eigene Vorgabe.
 *
 * Gleiches Muster wie [NutritionScheduler]: reine Logik, der Aufrufer schickt die Meldung.
 */
class WPrimeAlarm(
    private val rearmPercent: Int = DEFAULT_REARM_PERCENT,
    private val minIntervalMillis: Long = DEFAULT_MIN_INTERVAL_MS
) {
    /** Was eine Fortsetzung der Fahrt nach einem Neustart wissen muss. */
    data class State(val segmentId: String?, val nextLevelPercent: Int?)

    private var lastSegmentId: String? = null

    /** Schwelle der nächsten Meldung; `null` = noch keine in diesem Segment, 0 = keine weitere. */
    private var nextLevelPercent: Int? = null
    private var lastFiredAtMillis: Long? = null

    /** Zur Kontrolle in Tests. */
    var firedCount: Int = 0
        private set

    fun reset() {
        lastSegmentId = null
        nextLevelPercent = null
        lastFiredAtMillis = null
        firedCount = 0
    }

    fun state(): State = State(lastSegmentId, nextLevelPercent)

    fun restore(state: State) {
        lastSegmentId = state.segmentId
        nextLevelPercent = state.nextLevelPercent
    }

    /**
     * @param percent verbleibende Reserve, oder `null`, wenn sie gerade nicht berechenbar ist
     *   (kein Sensorsignal, keine Athletenwerte).
     * @return die Untergrenze des Segments in Prozent, wenn jetzt zu melden ist, sonst `null`.
     */
    fun update(segment: PacingSegment?, percent: Double?, enabled: Boolean, nowMillis: Long): Int? {
        if (segment?.id != lastSegmentId) {
            lastSegmentId = segment?.id
            nextLevelPercent = null
        }
        if (!enabled || segment == null || percent == null || !percent.isFinite()) return null
        val floor = segment.wPrimeFloorPercent ?: return null

        // Audit M2: Mit der gerundeten Prozentanzeige im Datenfeld abgleichen, damit keine
        // Meldung „unter 75 %“ erscheint, während die Kachel noch „75“ zeigt.
        val shown = percent.roundToInt()
        if (shown >= floor + rearmPercent) nextLevelPercent = null
        nextLevelPercent?.let { next ->
            val recovered = DEEPER_LEVELS_PERCENT.firstOrNull { it + DEEPER_REARM_PERCENT <= shown }
            if (recovered != null && recovered > next) nextLevelPercent = recovered
        }
        val level = nextLevelPercent ?: floor
        // Unter null gibt es nichts mehr zu schonen; dann sind CP oder W′ zu niedrig angesetzt.
        if (level <= 0 || shown >= level) return null
        lastFiredAtMillis?.let { if (nowMillis - it < minIntervalMillis) return null }

        // Nächste Stufe unterhalb des jetzigen Stands — wer schon weit unter der Grenze in ein
        // Segment startet, bekommt eine Meldung und nicht gleich drei.
        nextLevelPercent = DEEPER_LEVELS_PERCENT.firstOrNull { it < shown } ?: 0
        lastFiredAtMillis = nowMillis
        firedCount++
        return floor
    }

    companion object {
        /** Halb leer und fast leer, absteigend. */
        val DEEPER_LEVELS_PERCENT = listOf(50, 25)

        /** So weit muss sich die Reserve über eine dieser Stufen erholen, damit sie erneut warnt. */
        const val DEEPER_REARM_PERCENT = 15
        const val DEFAULT_REARM_PERCENT = 5
        const val DEFAULT_MIN_INTERVAL_MS = 60_000L
    }
}
