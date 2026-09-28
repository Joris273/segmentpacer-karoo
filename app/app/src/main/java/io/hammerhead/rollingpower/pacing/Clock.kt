package io.hammerhead.rollingpower.pacing

/**
 * Zeitquelle für alle Fenster- und Debounce-Berechnungen.
 *
 * In Produktion immer [android.os.SystemClock.elapsedRealtime] — NICHT
 * `System.currentTimeMillis()`: die Wall-Clock springt, sobald der Karoo seine Zeit per
 * GPS/NTP nachzieht. Ein Rückwärtssprung würde Timeout-Vergleiche negativ machen, ein
 * Vorwärtssprung den kompletten Rolling-Puffer über den Zeit-Cutoff leeren.
 *
 * In Tests durch eine steuerbare Implementierung ersetzbar, damit kein `Thread.sleep`
 * nötig ist.
 */
fun interface Clock {
    /** Monoton steigende Millisekunden seit Boot. */
    fun elapsedMillis(): Long
}

/** Testbare Uhr, die nur auf explizites Vorrücken reagiert. */
class MutableClock(private var now: Long = 0L) : Clock {
    override fun elapsedMillis(): Long = now

    fun advance(millis: Long) {
        now += millis
    }

    fun set(millis: Long) {
        now = millis
    }
}
