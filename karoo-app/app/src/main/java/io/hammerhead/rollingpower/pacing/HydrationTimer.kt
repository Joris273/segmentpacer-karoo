package io.hammerhead.rollingpower.pacing

/**
 * Entscheidet, wann eine Trink-Erinnerung fällig ist.
 *
 * Gerechnet wird über den Intervall-Index (`Fahrzeit / Intervall`) statt über einen
 * mitlaufenden Countdown. Dadurch driftet der Takt nicht, auch wenn einzelne Ticks
 * ausfallen: Nach 45 Minuten ist der Index 3, egal wie oft zwischendurch gemessen wurde.
 */
class HydrationTimer {

    private var lastIndex: Long? = null

    /** Zuletzt gesehenes Intervall — für Diagnose und die Fortsetzung nach einem Neustart. */
    val currentIndex: Long? get() = lastIndex

    fun reset() {
        lastIndex = null
    }

    /**
     * Bezugspunkt einer fortgesetzten Fahrt. Lief während des Neustarts ein Intervall ab, kommt
     * die Erinnerung dadurch gleich danach statt gar nicht.
     */
    fun restore(index: Long?) {
        lastIndex = index
    }

    /**
     * @param rideTimeSeconds reine Fahrzeit seit Start.
     * @return `true`, wenn jetzt eine Erinnerung ausgelöst werden soll.
     */
    fun update(rideTimeSeconds: Long, intervalMinutes: Int, enabled: Boolean): Boolean {
        if (!enabled || intervalMinutes <= 0) {
            // Beim späteren Einschalten soll nicht sofort gefeuert werden, also den
            // Bezugspunkt fallen lassen.
            lastIndex = null
            return false
        }

        val index = rideTimeSeconds.coerceAtLeast(0L) / (intervalMinutes * 60L)
        val previous = lastIndex
        // Nach einem Neustart des Geräts fehlt dem Karoo bis zu eine Minute Fahrzeit. Das eben
        // gemeldete Intervall kommt dann noch einmal, die Erinnerung nicht.
        if (previous != null && index == previous - 1) return false
        lastIndex = index

        // Erste Beobachtung: nur den Bezugspunkt setzen. Ohne das käme direkt nach einem
        // Neustart der Extension mitten in der Fahrt sofort eine Erinnerung.
        if (previous == null) return false

        // Rückwärts (neue Fahrt, Zeitbasis neu gesetzt) oder ein Sprung über mehrere
        // Intervalle (Quellenwechsel des RideTimeSource, langer Tick-Ausfall): still neu
        // aufsetzen. Verpasste Intervalle werden bewusst nicht nachgeholt — bei Trinken
        // ist nur die aktuelle Erinnerung sinnvoll.
        return index == previous + 1
    }
}
