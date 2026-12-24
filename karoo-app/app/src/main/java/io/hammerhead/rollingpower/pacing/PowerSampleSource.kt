package io.hammerhead.rollingpower.pacing

/**
 * Trennt die beiden Fälle, die der alte Code vermischt hat:
 *
 *  - **Rollen (Coasting):** Der Stream lebt und liefert echte 0 W. Diese Null gehört in
 *    den Rolling-Schnitt, sonst wäre ein 3-Minuten-Schnitt nach einer Abfahrt falsch hoch.
 *  - **Signalverlust (Dropout):** Der Powermeter ist weg (Akku leer, ANT+-Abriss). Es gibt
 *    *keinen* Messwert. Der alte Code schob hier dauerhaft 0 W in den Puffer, wodurch der
 *    Schnitt gegen 0 sank und das Pacing-Feld dauerhaft „zu schwach" meldete.
 *
 * Die Unterscheidung kommt primär aus dem SDK: `StreamState.Streaming` heißt gültiger Wert
 * (auch 0), `Searching` / `NotAvailable` / `Idle` heißen kein Signal.
 *
 * Zusätzlich gilt ein Wert als verloren, wenn länger als [staleTimeoutMillis] kein Event
 * kam. Das ist belastbar, weil **am Gerät gemessen**: Karoo liefert den POWER-Stream im
 * Sekundentakt an die Extension, auch wenn sich der Wert nicht ändert (10 Events in 10 s
 * bei konstant 0 W vom Trainer). Bleiben die Events aus, ist der Sensor weg — und dann wird
 * **nichts** eingespeist. Eine frühere Fassung schrieb nach dem Timeout 0 W in den Puffer,
 * in der Annahme, ein stiller Sender bedeute Rollen; damit sank der Rolling-Schnitt bei
 * jedem Sensorausfall doch wieder gegen 0.
 */
class PowerSampleSource(
    private val staleTimeoutMillis: Long = DEFAULT_STALE_TIMEOUT_MILLIS
) {
    enum class State {
        /** Seit dem letzten Reset wurde noch nie ein Wert empfangen. */
        NEVER_SEEN,

        /** Der Stream hat zuletzt einen gültigen Wert geliefert. */
        ONLINE,

        /** Das SDK hat explizit gemeldet, dass kein Signal anliegt. */
        LOST
    }

    private var state = State.NEVER_SEEN
    private var lastValue = 0.0
    private var lastUpdateMillis = 0L

    /** `true`, solange ein Messwert als belastbar gilt. */
    val online: Boolean get() = state == State.ONLINE

    /** Ein Wert, der als echter Messwert angezeigt werden darf, sonst `null`. */
    fun latestValue(nowMillis: Long): Double? =
        if (state == State.ONLINE && !isStale(nowMillis)) lastValue else null

    fun onStreaming(value: Double, nowMillis: Long) {
        val clean = sanitizePower(value) ?: return
        state = State.ONLINE
        lastValue = clean
        lastUpdateMillis = nowMillis
    }

    /** Aufrufen bei `Searching`, `NotAvailable` und `Idle`. */
    fun onSignalLost() {
        state = State.LOST
        lastValue = 0.0
    }

    fun reset() {
        state = State.NEVER_SEEN
        lastValue = 0.0
        lastUpdateMillis = 0L
    }

    /**
     * Der Wert, der in diesem Tick in den Rolling-Puffer gehört — oder `null`, wenn dieser
     * Tick gar kein Sample beitragen darf. Rollen kommt als echte 0 über den Stream; ein
     * ausbleibender Stream ist ein Abriss und trägt nichts bei.
     */
    fun sampleFor(nowMillis: Long): Double? = when (state) {
        State.NEVER_SEEN -> null
        State.LOST -> null
        State.ONLINE -> if (isStale(nowMillis)) {
            state = State.LOST
            null
        } else {
            lastValue
        }
    }

    /**
     * `true`, wenn seit mehr als [graceMillis] kein Messwert mehr kam (oder noch nie einer).
     *
     * Ab dann darf keine Anzeige mehr so tun, als gäbe es eine aktuelle Leistung: Farbe grau, das
     * Zahlenfeld leer. Kürzere Aussetzer überbrückt der Schnitt, damit nicht jedes verlorene
     * Funkpaket die Kachel umschaltet.
     */
    fun isMissing(nowMillis: Long, graceMillis: Long = DEFAULT_MISSING_AFTER_MILLIS): Boolean =
        state == State.NEVER_SEEN || nowMillis - lastUpdateMillis > graceMillis

    private fun isStale(nowMillis: Long): Boolean =
        nowMillis - lastUpdateMillis > staleTimeoutMillis

    companion object {
        /** Fünf ausgebliebene Events bei gemessenem Sekundentakt. */
        const val DEFAULT_STALE_TIMEOUT_MILLIS = 5000L

        /** Ab dieser Lücke gilt der Leistungsmesser für die Anzeige als ausgefallen. */
        const val DEFAULT_MISSING_AFTER_MILLIS = 8_000L

        /** Untergrenze plausibler Leistungswerte (0 W = Rollen). */
        const val MIN_PLAUSIBLE_WATTS = 0.0

        /**
         * Obergrenze plausibler Leistungswerte (Audit C1). Fängt offensichtliche ANT+/BLE-
         * Paketfehler (z. B. 65535 W) ab, die sonst W′ sofort auf 0 % drücken und den
         * Rolling-Schnitt über Minuten verfälschen würden.
         */
        const val MAX_PLAUSIBLE_WATTS = 2_500.0

        /** Gibt nur endliche, plausible Wattwerte zurück — `NaN`, `Infinity`, `< 0` und Spikes ergeben `null`. */
        fun sanitizePower(value: Double?): Double? =
            value?.takeIf { it.isFinite() && it >= MIN_PLAUSIBLE_WATTS && it <= MAX_PLAUSIBLE_WATTS }
    }
}
