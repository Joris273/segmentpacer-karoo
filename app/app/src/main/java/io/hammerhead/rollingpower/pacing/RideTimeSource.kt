package io.hammerhead.rollingpower.pacing

import timber.log.Timber

/**
 * Liefert die reine Fahrzeit in Sekunden — Pausen und Auto-Pause zählen nicht mit.
 *
 * Zwei Quellen:
 *  - **Eigener Zähler:** läuft nur bei aktiver Aufzeichnung hoch. Immer verfügbar, beginnt
 *    aber bei 0, wenn die Extension mitten in einer laufenden Fahrt startet.
 *  - **`RIDE_TIME`-Stream:** kennt den echten Stand auch nach einem Neustart.
 *
 * Die Skalierung des Streams (Sekunden oder Millisekunden) geht aus dem SDK nicht hervor.
 * Statt zu raten, wird sie **gemessen**: Verglichen wird nicht der Absolutwert — der wäre
 * nach einem Neustart mitten in der Fahrt nutzlos — sondern die Änderungsrate gegenüber dem
 * eigenen Zähler. Ein Stream in Sekunden steigt um ~1 pro Sekunde, einer in Millisekunden
 * um ~1000. Das ist eindeutig und unabhängig vom Startzeitpunkt.
 */
class RideTimeSource(
    private val calibrationSeconds: Long = DEFAULT_CALIBRATION_SECONDS
) {
    enum class Source {
        /** Eigener Tick-Zähler. */
        OWN,

        /** Kalibrierter RIDE_TIME-Stream. */
        STREAM
    }

    private var ownMillis: Long = 0L
    private var lastTickMillis: Long? = null

    private var rawValue: Double? = null
    private var streamAlive: Boolean = false

    private var calibrationStartRaw: Double? = null
    private var calibrationStartOwnMillis: Long = 0L

    /** Teiler, der den Rohwert in Sekunden umrechnet. `null` = noch nicht kalibriert. */
    private var divisor: Double? = null
    private var source: Source = Source.OWN

    val currentSource: Source get() = source

    /** Ermittelter Teiler, nur für Diagnose und Tests. */
    val calibratedDivisor: Double? get() = divisor

    fun reset() {
        ownMillis = 0L
        lastTickMillis = null
        rawValue = null
        streamAlive = false
        calibrationStartRaw = null
        calibrationStartOwnMillis = 0L
        divisor = null
        source = Source.OWN
    }

    fun onStreamValue(raw: Double) {
        rawValue = raw
        streamAlive = true
        // Kehrt der Stream nach einem Abriss zurück, gilt der bekannte Teiler sofort
        // wieder — ohne zehn Sekunden erneuter Kalibrierung.
        if (divisor != null) source = Source.STREAM
    }

    /**
     * Der Teiler bleibt ausdrücklich erhalten: Die Einheit des Streams ändert sich durch
     * einen Abriss nicht (am Gerät gemessen: Millisekunden). Eine frühere Fassung verwarf
     * ihn und kalibrierte nach jeder Unterbrechung zehn Sekunden lang neu.
     */
    fun onStreamLost() {
        streamAlive = false
        source = Source.OWN
    }

    /**
     * Pro Tick aufrufen.
     *
     * @return Fahrzeit in Sekunden.
     */
    fun tick(nowMillis: Long, recording: Boolean): Long {
        advanceOwnCounter(nowMillis, recording)
        if (recording) calibrate()

        val raw = rawValue
        val currentDivisor = divisor
        return if (source == Source.STREAM && streamAlive && raw != null && currentDivisor != null) {
            val seconds = (raw / currentDivisor).toLong().coerceAtLeast(0L)
            // Den eigenen Zähler laufend mitziehen. Er startet bei 0, wenn die Extension
            // mitten in der Fahrt neu startet; ohne Abgleich stürzte die Fahrzeit bei einem
            // kurzen Streamabriss von Stunden auf wenige Minuten ab und sprang danach
            // wieder zurück. So läuft sie nahtlos weiter.
            ownMillis = seconds * 1000L
            seconds
        } else {
            ownMillis / 1000L
        }
    }

    private fun advanceOwnCounter(nowMillis: Long, recording: Boolean) {
        val last = lastTickMillis
        lastTickMillis = nowMillis
        if (!recording || last == null) return
        val delta = nowMillis - last
        // Negative Deltas kann es mit der monotonen Uhr nicht geben; eine ungewöhnlich
        // große Lücke (Loop pausiert, Gerät im Tiefschlaf) wird gedeckelt, damit der
        // Zähler nicht springt.
        if (delta > 0) ownMillis += delta.coerceAtMost(MAX_TICK_GAP_MILLIS)
    }

    private fun calibrate() {
        if (divisor != null) return
        val raw = rawValue ?: return
        if (!streamAlive) return

        val start = calibrationStartRaw
        if (start == null) {
            calibrationStartRaw = raw
            calibrationStartOwnMillis = ownMillis
            return
        }

        val ownDeltaMillis = ownMillis - calibrationStartOwnMillis
        if (ownDeltaMillis < calibrationSeconds * 1000L) return

        val rate = (raw - start) / (ownDeltaMillis / 1000.0)
        divisor = when {
            rate >= SECONDS_RATE_MIN && rate <= SECONDS_RATE_MAX -> 1.0
            rate >= MILLIS_RATE_MIN && rate <= MILLIS_RATE_MAX -> 1000.0
            else -> null
        }
        if (divisor != null) {
            source = Source.STREAM
            Timber.i(
                "RIDE_TIME kalibriert: Rate %.3f/s -> Teiler %.0f (Rohwert %.1f)",
                rate,
                divisor,
                raw
            )
        } else {
            source = Source.OWN
            Timber.w(
                "RIDE_TIME unplausibel (Rate %.3f/s, Rohwert %.1f) — eigener Zähler wird genutzt",
                rate,
                raw
            )
            // Nicht erneut kalibrieren, sonst flackert die Quelle.
            divisor = null
            calibrationStartRaw = raw
            calibrationStartOwnMillis = ownMillis
        }
    }

    companion object {
        const val DEFAULT_CALIBRATION_SECONDS = 10L

        private const val MAX_TICK_GAP_MILLIS = 5_000L

        private const val SECONDS_RATE_MIN = 0.5
        private const val SECONDS_RATE_MAX = 2.0
        private const val MILLIS_RATE_MIN = 500.0
        private const val MILLIS_RATE_MAX = 2_000.0
    }
}
