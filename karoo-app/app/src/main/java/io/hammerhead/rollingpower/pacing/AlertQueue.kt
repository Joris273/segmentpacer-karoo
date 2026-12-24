package io.hammerhead.rollingpower.pacing

/**
 * Reiht fällige In-Ride-Meldungen (Trinken, Gel, W′-Warnung) so auf, dass jede auch wirklich
 * zu sehen ist.
 *
 * Am Karoo 3 gemessen: Trifft eine Meldung ein, während noch eine andere angezeigt wird,
 * **verwirft der Karoo sie ersatzlos** — sie erscheint auch später nicht mehr. Der frühere
 * feste Abstand von 3 s hat bei 10 bis 15 s Anzeigedauer deshalb jede zweite Meldung
 * verschluckt. Die nächste Meldung wartet jetzt, bis die Anzeigedauer der vorigen samt einer
 * kleinen Reserve vorbei ist.
 *
 *  - **Reihenfolge:** höhere Priorität zuerst, bei gleicher Priorität nach Eintreffen.
 *  - **Ersetzen:** Mit gleichem `replaceKey` wartet immer nur die neueste Meldung. Zwei
 *    Trink-Erinnerungen hintereinander helfen niemandem.
 *  - **Voll:** Verdrängt wird die unwichtigste wartende Meldung, nie die wichtigere neue.
 *  - **Nicht zugestellt:** [dispatchFailed] stellt die letzte Meldung wieder an.
 *
 * Reine, Android-freie Logik; gehört wie die übrigen Zustandsobjekte dem Tick-Thread.
 */
class AlertQueue<T>(
    private val gapMillis: Long = DEFAULT_GAP_MS,
    private val maxPending: Int = DEFAULT_MAX_PENDING
) {
    private class Entry<T>(
        val item: T,
        val priority: Int,
        val displayMillis: Long,
        val replaceKey: String?,
        val sequence: Long
    )

    private val pending = ArrayList<Entry<T>>()
    private var nextSequence = 0L

    /** Ab hier ist auf dem Display wieder Platz. `null` = es lief noch keine Meldung. */
    private var freeAtMillis: Long? = null
    private var lastDispatched: Entry<T>? = null

    val pendingCount: Int get() = pending.size

    /**
     * @param priority je höher, desto früher.
     * @param displayMillis wie lange der Karoo die Meldung zeigt — so lange ist er belegt.
     * @param replaceKey gleichartige wartende Meldung ersetzen statt anhängen.
     */
    fun enqueue(
        item: T,
        priority: Int = 0,
        displayMillis: Long = 0L,
        replaceKey: String? = null
    ) {
        val replaced = replaceKey?.let { key -> pending.indexOfFirst { it.replaceKey == key } } ?: -1
        // Die neuere Meldung übernimmt den Platz der alten, sonst rutschte sie ans Ende.
        val sequence = if (replaced >= 0) pending.removeAt(replaced).sequence else nextSequence++

        if (pending.size >= maxPending) {
            val weakest = pending.minWith(compareBy<Entry<T>> { it.priority }.thenByDescending { it.sequence })
            if (weakest.priority >= priority) return
            pending.remove(weakest)
        }
        pending += Entry(item, priority, displayMillis.coerceAtLeast(0L), replaceKey, sequence)
    }

    /** Liefert die nächste Meldung, sobald die vorige vom Display verschwunden ist, sonst `null`. */
    fun pollDue(nowMillis: Long): T? {
        if (pending.isEmpty()) return null
        freeAtMillis?.let { if (nowMillis < it) return null }

        val next = pending.maxWith(compareBy<Entry<T>> { it.priority }.thenByDescending { it.sequence })
        pending.remove(next)
        freeAtMillis = nowMillis + next.displayMillis + gapMillis
        lastDispatched = next
        return next.item
    }

    /**
     * Die zuletzt gelieferte Meldung kam nicht beim Karoo an (Verbindung gerade getrennt): sie
     * stellt sich wieder an, und das Display gilt als frei. Wartet inzwischen eine neuere
     * gleichartige, ist die alte überholt.
     */
    fun dispatchFailed() {
        val failed = lastDispatched ?: return
        lastDispatched = null
        freeAtMillis = null
        if (failed.replaceKey != null && pending.any { it.replaceKey == failed.replaceKey }) return
        pending += failed
    }

    fun reset() {
        pending.clear()
        freeAtMillis = null
        lastDispatched = null
    }

    companion object {
        /** Reserve nach dem Ausblenden, bevor die nächste Meldung kommt. */
        const val DEFAULT_GAP_MS = 1_500L
        const val DEFAULT_MAX_PENDING = 8
    }
}
