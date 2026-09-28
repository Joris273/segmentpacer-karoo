package io.hammerhead.rollingpower.pacing

/**
 * Zeitbasis der Rolling-Fenster: läuft mit, solange gefahren wird, und steht in der Pause.
 *
 * Hintergrund: Die Fenster rechneten mit der echten verstrichenen Zeit. Beim ersten Wert nach
 * einer Pause warf `trim()` deshalb alles weg, was älter als das Fenster war — nach einer
 * Kaffeepause bestand der 3-Minuten-Schnitt aus einem einzigen Wert, meist den 0 W beim
 * Einklicken.
 *
 * Sportlich gilt dabei zweierlei:
 *  - **Kurze Pause** (Ampel, Auto-Pause): Der Fahrer ist akut noch „im Rennen“ — die
 *    Sauerstoffaufnahme erholt sich mit einer Zeitkonstante von etwa 30–60 s. Das Fenster läuft
 *    weiter, als hätte es die Pause nicht gegeben.
 *  - **Lange Pause** (ab [restartAfterPauseMillis]): Sauerstoffaufnahme und Kreatinphosphat sind
 *    weitgehend erholt, danach beginnt eine neue Belastung. [restartWindow] meldet dann
 *    einmalig, dass das Fenster neu beginnen soll — alte Werte würden den Schnitt sonst bis zur
 *    Fensterlänge verfälschen.
 *
 * Die physiologische Erholung selbst bildet [WPrimeBalance] ab; der Rolling-Schnitt ist nur das
 * Pacing-Signal.
 *
 * Nicht thread-sicher; gehört wie die übrigen Logikobjekte dem Tick-Thread.
 */
class WindowClock(
    private val restartAfterPauseMillis: Long = DEFAULT_RESTART_AFTER_PAUSE_MS
) {
    private var millis = 0L
    private var lastTickAt = 0L

    /** Beginn der laufenden Pause, 0 = keine Pause. */
    private var pausedSince = 0L

    /** `true` genau in dem Tick, in dem eine lange Pause endet. */
    var restartWindow: Boolean = false
        private set

    /** Dauer der zuletzt beendeten Pause, für das Protokoll. */
    var lastPauseMillis: Long = 0L
        private set

    /**
     * Pro Tick aufrufen.
     *
     * @return der Stand der Fenster-Uhr in Millisekunden, monoton steigend.
     */
    fun advance(nowMillis: Long, paused: Boolean): Long {
        restartWindow = false
        val last = lastTickAt
        lastTickAt = nowMillis
        if (paused) {
            if (pausedSince == 0L) pausedSince = nowMillis
            return millis
        }
        if (pausedSince != 0L) {
            lastPauseMillis = nowMillis - pausedSince
            restartWindow = lastPauseMillis >= restartAfterPauseMillis
            pausedSince = 0L
        }
        if (last != 0L && nowMillis > last) millis += nowMillis - last
        return millis
    }

    fun reset() {
        millis = 0L
        lastTickAt = 0L
        pausedSince = 0L
        restartWindow = false
        lastPauseMillis = 0L
    }

    companion object {
        /** Ab 2 min Pause sind VO2 und PCr weitgehend erholt — danach beginnt eine neue Belastung. */
        const val DEFAULT_RESTART_AFTER_PAUSE_MS = 120_000L
    }
}
