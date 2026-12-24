package io.hammerhead.rollingpower.pacing

import timber.log.Timber

/**
 * Liefert die reine Fahrzeit in Sekunden — Pausen und Auto-Pause zählen nicht mit.
 *
 * Zwei Quellen:
 *  - **Karoo-Stream `ELAPSED_TIME`** (Aufzeichnungszeit ohne Pausen): kennt den echten Stand
 *    auch, wenn die Extension mitten in der Fahrt neu startet, und gilt deshalb ab dem ersten
 *    Wert. Frühere Fassungen lasen `RIDE_TIME`; der zählt Pausen mit, und der Trink-Takt lief
 *    bei jeder Rast weiter.
 *  - **Eigener Zähler:** läuft bei aktiver Aufzeichnung mit und überbrückt, wenn der Stream
 *    ausbleibt oder Unsinn liefert.
 *
 * Die Einheit des Streams steht nicht im SDK. Am Gerät gemessen sind es Millisekunden; damit
 * wird sofort gerechnet. Zur Absicherung wird nach zehn Sekunden Fahrt nachgemessen, wie schnell
 * der Rohwert gegenüber dem eigenen Zähler steigt: etwa 1000 je Sekunde heißt Millisekunden,
 * etwa 1 heißt Sekunden, alles andere ist keine brauchbare Zeit.
 */
class RideTimeSource(
    private val calibrationSeconds: Long = DEFAULT_CALIBRATION_SECONDS,
    private val assumedDivisor: Double = DEFAULT_DIVISOR
) {
    enum class Source {
        /** Eigener Tick-Zähler. */
        OWN,

        /** Stream des Karoo. */
        STREAM
    }

    /** Selbst gezählte Aufzeichnungszeit seit [reset]. */
    private var countedMillis: Long = 0L

    /**
     * Abstand der wahren Fahrzeit zum eigenen Zähler, laufend aus dem Stream nachgeführt. Er gilt
     * weiter, wenn der Stream abreißt: Ohne ihn stürzte die Fahrzeit nach einem Neustart mitten in
     * der Fahrt von Stunden auf Minuten ab.
     */
    private var offsetMillis: Long = 0L
    private var lastTickMillis: Long? = null

    private var rawValue: Double? = null
    private var streamAlive: Boolean = false

    /** Teiler vom Rohwert auf Sekunden. `null` = Stream als unbrauchbar erkannt. */
    private var divisor: Double? = assumedDivisor
    private var verified: Boolean = false
    private var checkStartRaw: Double? = null
    private var checkStartCountedMillis: Long = 0L

    val currentSource: Source
        get() = if (streamAlive && rawValue != null && divisor != null) Source.STREAM else Source.OWN

    /** Durch Messung bestätigter Teiler, nur für Diagnose und Tests. */
    val calibratedDivisor: Double? get() = divisor.takeIf { verified }

    fun reset() {
        countedMillis = 0L
        offsetMillis = 0L
        lastTickMillis = null
        rawValue = null
        streamAlive = false
        divisor = assumedDivisor
        verified = false
        checkStartRaw = null
        checkStartCountedMillis = 0L
    }

    /** Fahrzeit einer fortgesetzten Fahrt; gilt, bis der Stream den echten Stand liefert. */
    fun restore(rideTimeSeconds: Long) {
        offsetMillis = rideTimeSeconds.coerceAtLeast(0L) * 1000L - countedMillis
    }

    fun onStreamValue(raw: Double) {
        rawValue = raw
        streamAlive = true
    }

    /** Der Teiler bleibt erhalten: Die Einheit ändert sich durch einen Abriss nicht. */
    fun onStreamLost() {
        streamAlive = false
    }

    /**
     * Pro Tick aufrufen.
     *
     * @return Fahrzeit in Sekunden.
     */
    fun tick(nowMillis: Long, recording: Boolean): Long {
        advanceOwnCounter(nowMillis, recording)
        if (recording) verifyUnit()

        val raw = rawValue
        val currentDivisor = divisor
        if (streamAlive && raw != null && currentDivisor != null) {
            val streamMillis = (raw / currentDivisor * 1000.0).toLong().coerceAtLeast(0L)
            offsetMillis = streamMillis - countedMillis
            return streamMillis / 1000L
        }
        return (countedMillis + offsetMillis).coerceAtLeast(0L) / 1000L
    }

    private fun advanceOwnCounter(nowMillis: Long, recording: Boolean) {
        val last = lastTickMillis
        lastTickMillis = nowMillis
        if (!recording || last == null) return
        val delta = nowMillis - last
        // Negative Deltas kann es mit der monotonen Uhr nicht geben; eine ungewöhnlich große Lücke
        // (Loop pausiert, Gerät im Tiefschlaf) wird gedeckelt, damit der Zähler nicht springt.
        if (delta > 0) countedMillis += delta.coerceAtMost(MAX_TICK_GAP_MILLIS)
    }

    private fun verifyUnit() {
        if (verified || !streamAlive) return
        val raw = rawValue ?: return

        val start = checkStartRaw
        if (start == null) {
            checkStartRaw = raw
            checkStartCountedMillis = countedMillis
            return
        }
        val countedDelta = countedMillis - checkStartCountedMillis
        if (countedDelta < calibrationSeconds * 1000L) return

        val rate = (raw - start) / (countedDelta / 1000.0)
        val measured = when {
            rate >= SECONDS_RATE_MIN && rate <= SECONDS_RATE_MAX -> 1.0
            rate >= MILLIS_RATE_MIN && rate <= MILLIS_RATE_MAX -> 1000.0
            else -> null
        }
        if (measured != null) {
            verified = true
            divisor = measured
            Timber.i("Fahrzeit geprüft: Rate %.3f/s -> Teiler %.0f (Rohwert %.1f)", rate, measured, raw)
        } else {
            Timber.w(
                "Fahrzeit-Stream unplausibel (Rate %.3f/s, Rohwert %.1f) — eigener Zähler wird genutzt",
                rate,
                raw
            )
            // Was der Stream bis hierher vorgab, war Unsinn. Neue Prüfung ab hier, falls er sich fängt.
            divisor = null
            offsetMillis = 0L
            checkStartRaw = raw
            checkStartCountedMillis = countedMillis
        }
    }

    companion object {
        const val DEFAULT_CALIBRATION_SECONDS = 10L

        /** Am Karoo 3 gemessen: Die Zeit-Streams liefern Millisekunden. */
        const val DEFAULT_DIVISOR = 1000.0

        private const val MAX_TICK_GAP_MILLIS = 5_000L

        private const val SECONDS_RATE_MIN = 0.5
        private const val SECONDS_RATE_MAX = 2.0
        private const val MILLIS_RATE_MIN = 500.0
        private const val MILLIS_RATE_MAX = 2_000.0
    }
}
