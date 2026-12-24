package io.hammerhead.rollingpower.pacing

/**
 * Gleitender Leistungsschnitt, der an jeder Segmentgrenze neu beginnt.
 *
 * Hintergrund: Ein reiner 3-Minuten-Schnitt enthält nach einem Segmentwechsel noch
 * minutenlang die Watt des vorigen Segments — die Farbe zieht dann träge nach. Der reine
 * 3s-Wert des Karoo reagiert dafür auf jede Bodenwelle. Diese Variante liegt dazwischen:
 * Am Segmentanfang zählt nur das, was seitdem gefahren wurde, in einem langen Segment
 * wächst sie auf das eingestellte Fenster und ist dann der gewohnte Rolling-Schnitt.
 *
 * Nutzt bewusst denselben [RollingPowerBuffer] wie die Rolling Power — ein zweiter
 * Mittelungs-Algorithmus wäre eine zweite Fehlerquelle.
 *
 * Nicht thread-sicher; gehört wie die übrigen Logikobjekte dem Tick-Thread.
 */
class SegmentRollingAverage(
    private val buffer: RollingPowerBuffer = RollingPowerBuffer()
) {
    private var currentSegmentId: String? = null
    private var hasSegment = false

    /** Mittelwert seit Segmentbeginn, höchstens über das eingestellte Fenster. */
    val average: Double? get() = buffer.average

    /** Anzahl der bisher im aktuellen Segment gesammelten Messwerte (Audit M3). */
    val sampleCount: Int get() = buffer.sampleCount

    /**
     * @param value Messwert, oder `null` bei fehlendem Sensorsignal. Dann wird **nicht**
     *   0 W eingespeist, sondern nur das Fenster weitergeschoben — dieselbe Regel wie beim
     *   Rolling-Schnitt.
     * @param segmentId Id des aktuell gültigen Segments; `null`, wenn gerade keines gilt
     *   (Lücke im Plan, Pacing ausgesetzt). Auch das ist ein Wechsel und setzt zurück.
     */
    fun add(value: Double?, nowMillis: Long, windowSeconds: Int, segmentId: String?) {
        if (!hasSegment || segmentId != currentSegmentId) {
            buffer.reset()
            currentSegmentId = segmentId
            hasSegment = true
        }
        if (value != null) {
            buffer.add(value, nowMillis, windowSeconds)
        } else {
            buffer.trim(nowMillis, windowSeconds)
        }
    }

    fun reset() {
        buffer.reset()
        currentSegmentId = null
        hasSegment = false
    }
}
