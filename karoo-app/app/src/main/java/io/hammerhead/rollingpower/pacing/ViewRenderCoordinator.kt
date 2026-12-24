package io.hammerhead.rollingpower.pacing

import java.util.concurrent.ConcurrentHashMap

/**
 * Verwaltet je View-Emitter seinen eigenen Render-Zustand und die Sperrzeit des SDK.
 *
 * Behebt zwei Fehler der früheren globalen State-Verwaltung (Audit H1):
 *  1. **Race zwischen `startView` (Binder-Thread) und Tick-Thread:** Der neue Emitter wird
 *     erst nach seinem Initial-Render samt aktuellem Zeitstempel registriert. Der Tick-Thread
 *     kann ihn daher nicht mehr 10 ms nach `startView` erneut rendern (und so ein vom SDK
 *     verworfenes Update als „gezeichnet“ verbuchen).
 *  2. **Mehrere Kacheln auf verschiedenen Datenseiten:** Jeder Emitter hat seinen eigenen
 *     Diff und eigenen Zeitstempel; ein Seitenwechsel stört bestehende Kacheln nicht mehr.
 *
 * ## Die Sperre des SDK läuft auf der Wanduhr
 *
 * `ViewEmitter.updateView` verwirft jedes Update, das weniger als 900 ms nach dem letzten kommt
 * — **stillschweigend** und gemessen mit `System.currentTimeMillis()`. Stellt GPS oder Netz die
 * Uhr zurück, verwirft das SDK so lange alles, bis die Uhr den alten Stand wieder erreicht hat.
 * Der Koordinator führt deshalb dieselbe Uhr mit: Was das SDK verwerfen würde, gilt nicht als
 * gezeichnet. Geht die Uhr rückwärts, setzt er über [resetSdkLock] den Zeitstempel des SDK zurück.
 *
 * Zusätzlich wird jede Kachel nach [refreshIntervalMillis] auch ohne Änderung neu gezeichnet —
 * die Rückversicherung, falls der Karoo eine Ansicht verloren hat.
 *
 * Auf halben Kacheln (`heightPx < MIN_HEIGHT_FOR_INFO`) ist `infoText` unsichtbar und löst dort
 * kein unnötiges `RemoteViews`-Neuzeichnen aus (Audit Phase 2).
 */
class ViewRenderCoordinator<E : Any, C>(
    private val minIntervalMillis: Long = DEFAULT_MIN_INTERVAL_MS,
    private val refreshIntervalMillis: Long = DEFAULT_REFRESH_INTERVAL_MS,
    private val supportsInfo: (C) -> Boolean = { true },
    /** Löscht den Zeitstempel im SDK; `false`, wenn das nicht ging. */
    private val resetSdkLock: (E) -> Boolean = { false }
) {
    private class Slot<C>(
        val config: C,
        @Volatile var lastRendered: TargetViewState?,
        @Volatile var lastUpdateAt: Long,
        /** Wanduhr beim letzten Update, das das SDK angenommen hat; `null` = noch keines. */
        @Volatile var lastWallAt: Long?
    )

    private val slots = ConcurrentHashMap<E, Slot<C>>()

    @Volatile
    private var latestState: TargetViewState? = null

    val isEmpty: Boolean get() = slots.isEmpty()

    val emitterCount: Int get() = slots.size

    /** Zuletzt bekannter Zustand, für das Initial-Render eines frisch angemeldeten Feldes. */
    fun currentOr(fallback: TargetViewState): TargetViewState = latestState ?: fallback

    /**
     * Registriert einen Emitter **nach** dem initialen Render, sodass der Tick-Thread die
     * SDK-Sperrzeit von Anfang an respektiert. Bei fehlgeschlagenem Initial-Render
     * (`renderedState == null`) wird sofort beim nächsten Tick erneut gezeichnet.
     */
    fun registerAfterInitialRender(
        emitter: E,
        config: C,
        renderedState: TargetViewState?,
        renderedAtMillis: Long,
        renderedWallMillis: Long
    ) {
        val normalized = renderedState?.let { normalizeForConfig(it, config) }
        slots[emitter] = Slot(
            config = config,
            lastRendered = normalized,
            lastUpdateAt = if (normalized != null) renderedAtMillis else NEVER,
            lastWallAt = if (normalized != null) renderedWallMillis else null
        )
    }

    fun unregister(emitter: E) {
        slots.remove(emitter)
    }

    /** Merkt den aktuellen Stand, ohne zu rendern (z. B. wenn keine Kachel sichtbar ist). */
    fun recordState(state: TargetViewState) {
        latestState = state
    }

    fun clearCachedState() {
        latestState = null
    }

    fun clearAll() {
        slots.clear()
        latestState = null
    }

    /**
     * Prüft alle angemeldeten Emitter gegen [state] und ruft [render] nur dort auf, wo sich
     * der sichtbare Inhalt geändert hat (oder die Auffrischung ansteht) **und** das SDK das
     * Update auch annimmt.
     *
     * Ein Emitter, dessen Sperrzeit noch läuft, behält sein altes `lastRendered` und wird im
     * nächsten Tick automatisch nachgezogen — er friert nicht auf dem Platzhalter ein.
     *
     * @param nowMillis monotone Uhr, @param wallMillis Wanduhr wie im SDK.
     * @return Anzahl tatsächlich ausgeführter Render-Aufrufe.
     */
    fun renderIfDue(
        state: TargetViewState,
        nowMillis: Long,
        wallMillis: Long,
        render: (E, C, TargetViewState) -> Boolean
    ): Int {
        latestState = state
        if (slots.isEmpty()) return 0

        var rendered = 0
        for ((emitter, slot) in slots) {
            val effective = normalizeForConfig(state, slot.config)
            val sinceUpdate = nowMillis - slot.lastUpdateAt
            if (effective == slot.lastRendered && sinceUpdate < refreshIntervalMillis) continue
            if (sinceUpdate < minIntervalMillis) continue
            if (!isSdkReady(emitter, slot, wallMillis)) continue
            if (render(emitter, slot.config, effective)) {
                slot.lastRendered = effective
                slot.lastUpdateAt = nowMillis
                slot.lastWallAt = wallMillis
                rendered++
            }
        }
        return rendered
    }

    private fun isSdkReady(emitter: E, slot: Slot<C>, wallMillis: Long): Boolean {
        val lastWall = slot.lastWallAt ?: return true
        val sinceWall = wallMillis - lastWall
        if (sinceWall >= minIntervalMillis) return true
        // Uhr zurückgestellt: Ohne Eingriff bliebe die Kachel stehen, bis die Zeit wieder da ist.
        return sinceWall < 0 && resetSdkLock(emitter)
    }

    private fun normalizeForConfig(state: TargetViewState, config: C): TargetViewState =
        if (supportsInfo(config) || state.infoText.isEmpty()) {
            state
        } else {
            state.copy(infoText = "")
        }

    companion object {
        /**
         * Knapp über den 900 ms des SDK. Volle 1000 ms (frühere Fassung) ließen bei jedem
         * Zittern des Sekundentakts ein Update aus — die Kachel hing dann eine Sekunde nach.
         */
        const val DEFAULT_MIN_INTERVAL_MS = 950L

        const val DEFAULT_REFRESH_INTERVAL_MS = 10_000L

        private const val NEVER = Long.MIN_VALUE / 2
    }
}
