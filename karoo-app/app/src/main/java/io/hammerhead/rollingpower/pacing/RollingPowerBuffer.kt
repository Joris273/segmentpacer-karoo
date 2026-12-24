package io.hammerhead.rollingpower.pacing

/**
 * Zeitfenster-Mittelwert über Leistungswerte mit O(1)-Aufwand pro Sample.
 *
 * Ersetzt die frühere `ArrayDeque<PowerSample>` + `sumOf`-Lösung, die bei einem
 * 300-s-Fenster sekündlich 300 Iterationen über geboxte Objekte lief.
 *
 * Das Fenster ist bewusst **zeit**basiert und nicht sample-basiert: der Tick-Loop wird im
 * Leerlauf pausiert, Samples kommen also nicht garantiert im Sekundentakt.
 */
class RollingPowerBuffer(
    private val capacity: Int = MAX_WINDOW_SECONDS + 1
) {
    private val watts = DoubleArray(capacity)
    private val stamps = LongArray(capacity)

    private var head = 0
    private var size = 0
    private var sum = 0.0

    /**
     * Zähler bis zur nächsten Neuberechnung der Summe. Inkrementelles Addieren und
     * Subtrahieren von Doubles akkumuliert Rundungsfehler; über eine mehrstündige Fahrt
     * summiert sich das auf. Alle [RESUM_INTERVAL] Operationen wird exakt neu summiert.
     */
    private var opsUntilResum = RESUM_INTERVAL

    val sampleCount: Int get() = size

    /** Mittelwert über das Fenster, oder `null` wenn keine Samples vorliegen. */
    val average: Double? get() = if (size == 0) null else sum / size

    /**
     * Nimmt ein Sample auf und entfernt anschließend alles, was aus dem Fenster gefallen ist.
     *
     * @param windowSeconds aktuelle Fensterlänge; darf sich zur Laufzeit ändern.
     */
    fun add(value: Double, nowMillis: Long, windowSeconds: Int) {
        // Audit C1: Nicht-finite Werte oder Sensor-Ausreißer dürfen niemals in die laufende
        // Summe gelangen — ein einzelnes NaN würde den gesamten Puffer vergiften.
        val clean = PowerSampleSource.sanitizePower(value)
        if (clean == null) {
            trim(nowMillis, windowSeconds)
            return
        }
        if (size == capacity) dropOldest()
        val index = (head + size) % capacity
        watts[index] = clean
        stamps[index] = nowMillis
        sum += clean
        size++
        trim(nowMillis, windowSeconds)
    }

    /**
     * Entfernt Samples, die älter als das Fenster sind. Auch ohne neues Sample aufrufbar,
     * damit der Schnitt bei Signalverlust nicht auf veralteten Werten stehen bleibt.
     */
    fun trim(nowMillis: Long, windowSeconds: Int) {
        // Defensive: Stempel in der Zukunft bedeuten, dass die Uhr gesprungen ist.
        // Dann ist keine Aussage über das Fenster mehr möglich -> verwerfen.
        if (size > 0 && stamps[head] > nowMillis) {
            reset()
            return
        }
        // Ein Wert steht für die Sekunde vor seinem Stempel: Genau windowSeconds alte gehören nicht
        // mehr dazu. Mit „<“ mittelte ein 180-s-Fenster über 181 Werte.
        val cutoff = nowMillis - windowSeconds.coerceAtLeast(1) * 1000L
        while (size > 0 && stamps[head] <= cutoff) {
            dropOldest()
        }
        maybeResum()
    }

    fun reset() {
        head = 0
        size = 0
        sum = 0.0
        opsUntilResum = RESUM_INTERVAL
    }

    private fun dropOldest() {
        sum -= watts[head]
        head = (head + 1) % capacity
        size--
        if (size == 0) sum = 0.0
    }

    private fun maybeResum() {
        if (--opsUntilResum > 0) return
        opsUntilResum = RESUM_INTERVAL
        var exact = 0.0
        for (i in 0 until size) {
            exact += watts[(head + i) % capacity]
        }
        sum = exact
    }

    companion object {
        /** Obergrenze des konfigurierbaren Fensters (1 h). */
        const val MAX_WINDOW_SECONDS = 3600

        private const val RESUM_INTERVAL = 4096
    }
}
