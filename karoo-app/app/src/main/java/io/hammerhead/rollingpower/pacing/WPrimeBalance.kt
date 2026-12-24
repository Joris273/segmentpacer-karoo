package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.WPrimeModel
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/**
 * Verbleibende anaerobe Arbeitskapazität W′ nach dem Critical-Power-Modell.
 *
 * Zwei Rechenwege, je nach [WPrimeModel]:
 *
 * **Differentialmodell** ([WPrimeModel.SKIBA_ODE], Skiba/Froncioni/Clarke 2015) — über der
 * kritischen Leistung linear verbraucht, darunter kurvilinear aufgefüllt, über CP keine Erholung:
 * ```
 * P > CP :  W′ -= (P − CP) · dt
 * P ≤ CP :  W′  = W0 − (W0 − W′) · e^(−dt/τ),   τ = W0 / (CP − P)
 * ```
 *
 * **Integralmodell** ([WPrimeModel.SKIBA_2012], [WPrimeModel.BARTRAM]) — jeder Verbrauch klingt
 * ab dem Moment, in dem er entsteht, exponentiell ab, **auch während** über CP gefahren wird:
 * `W′bal(t) = W0 − Σ W′exp(u) · e^(−(t−u)/τ)`. τ hängt dort vom **mittleren** Defizit
 * `D_CP = CP − mittlere Leistung aller Abschnitte unter CP` ab, nicht vom momentanen. Gerechnet
 * wird mit der gleichwertigen Rekursion in O(1), mit D = W0 − W′bal:
 * ```
 * D ← D · e^(−dt/τ(D_CP)) + max(0, P − CP) · dt
 * ```
 * Für konstantes τ ist das exakt; weil D_CP als laufendes Mittel wächst, ist es die übliche
 * Näherung. Eine frühere Fassung rechnete beide Modelle als Differentialgleichung mit dem
 * momentanen Defizit — damit erholte sich W′ beim Rollen zu schnell, knapp unter CP zu langsam
 * und über CP gar nicht.
 *
 * W′ darf rechnerisch **unter 0** fallen (bis −W0): Das ist ein Hinweis, dass CP oder W′ zu
 * niedrig angesetzt sind. Bei 0 festzuhalten hieße, den Verbrauch darunter zu vergessen und sich
 * danach zu schnell zu „erholen“. Begrenzt wird nur die Anzeige.
 *
 * Nach einem Neustart der Extension mitten in der Fahrt gehen Stand und Mittel D_CP mit
 * [state] und [restore] weiter.
 *
 * Nicht thread-sicher; gehört wie die übrigen Logikobjekte dem Tick-Thread.
 */
class WPrimeBalance {

    /** Was eine Fortsetzung der Fahrt nach einem Neustart wissen muss. */
    data class State(
        val joule: Double,
        val capacityJoule: Double,
        val subCpWattSeconds: Double = 0.0,
        val subCpSeconds: Double = 0.0
    )

    /** Verbleibende Kapazität in Joule (kann negativ sein), oder `null`, solange nichts gerechnet wurde. */
    var joule: Double? = null
        private set

    /** Zuletzt gerechnete Gesamtkapazität — für die Prozentanzeige. */
    private var capacity: Double = 0.0

    /** Zuletzt genutzte CP und Modell — ein Wechsel setzt den Sub-CP-Akkumulator zurück. */
    private var lastCriticalPower: Double = 0.0
    private var lastModel: WPrimeModel? = null

    /** Summe von Leistung · Zeit aller Schritte unter CP — für das mittlere Defizit. */
    private var subCpWattSeconds: Double = 0.0

    /** Dauer aller Schritte unter CP in Sekunden. */
    private var subCpSeconds: Double = 0.0

    /** `true`, wenn im letzten Schritt verbraucht wurde (P über CP). */
    var depleting: Boolean = false
        private set

    /** Stand in Prozent; unter 0 möglich, siehe Klassenbeschreibung. */
    val percent: Double? get() = joule?.let {
        if (!it.isFinite() || !capacity.isFinite() || capacity <= 0.0) null else it / capacity * 100.0
    }

    fun reset() {
        joule = null
        capacity = 0.0
        lastCriticalPower = 0.0
        lastModel = null
        depleting = false
        subCpWattSeconds = 0.0
        subCpSeconds = 0.0
    }

    /** Leert nur den Sub-CP-Akkumulator der Integralmodelle (z. B. bei geänderter CP). */
    fun resetSubCpAccumulator() {
        subCpWattSeconds = 0.0
        subCpSeconds = 0.0
    }

    fun state(): State? {
        val current = joule?.takeIf { it.isFinite() } ?: return null
        if (capacity <= 0.0) return null
        return State(current, capacity, subCpWattSeconds, subCpSeconds)
    }

    /**
     * Setzt den gesicherten Stand. Hat sich die Kapazität inzwischen geändert, behält der nächste
     * [update] den Anteil bei.
     */
    fun restore(state: State) {
        if (!state.joule.isFinite() || !state.capacityJoule.isFinite() || state.capacityJoule <= 0.0) return
        reset()
        capacity = state.capacityJoule
        joule = state.joule.coerceIn(-capacity, capacity)
        if (state.subCpWattSeconds.isFinite() && state.subCpSeconds.isFinite() && state.subCpSeconds > 0.0) {
            subCpWattSeconds = state.subCpWattSeconds
            subCpSeconds = state.subCpSeconds
        }
    }

    /**
     * Erholung über eine lange Unterbrechung ohne Messwerte, gerechnet wie Stillstand (0 W).
     * [update] deckelt einen Schritt auf wenige Sekunden und kann das nicht leisten.
     */
    fun recoverAtRest(seconds: Double, criticalPowerWatts: Double, model: WPrimeModel) {
        val current = joule ?: return
        if (!seconds.isFinite() || seconds <= 0.0) return
        if (!criticalPowerWatts.isFinite() || criticalPowerWatts <= 0.0 || capacity <= 0.0) return
        val tau = tauSeconds(criticalPowerWatts, capacity, model)
        if (!tau.isFinite() || tau <= 0.0) return
        joule = capacity - (capacity - current) * exp(-seconds / tau)
    }

    /**
     * Ein Rechenschritt.
     *
     * @param powerWatts geglättete Leistung (3 s), oder `null` bei fehlendem Sensorsignal.
     *   Dann wird **eingefroren**: Ohne Messwert ist keine Aussage möglich, und als
     *   Erholung gewertet füllte sich W′ bei jedem Aussetzer geschenkt auf.
     * @param deltaSeconds vergangene Zeit; wird auf [MAX_STEP_SECONDS] gedeckelt, damit eine
     *   Lücke im Tick (Standby, Systemlast) nicht als lange Erholung durchschlägt.
     * @param accumulateSubCp ob Leistungen unter CP in das mittlere Defizit `D_CP` der
     *   Integralmodelle einfließen. In einer Pause (`false`) erholt sich W′ weiter, ohne dass
     *   lange Standzeiten mit 0 W den Sub-CP-Schnitt der gesamten Fahrt verzerren (Audit M1).
     */
    fun update(
        powerWatts: Double?,
        deltaSeconds: Double,
        criticalPowerWatts: Double,
        capacityJoule: Double,
        model: WPrimeModel,
        accumulateSubCp: Boolean = true
    ): Double? {
        if (!criticalPowerWatts.isFinite() || !capacityJoule.isFinite() ||
            criticalPowerWatts <= 0.0 || capacityJoule <= 0.0
        ) {
            reset()
            return null
        }
        if (capacityJoule != capacity) {
            // Geänderte Athletenwerte: Anteil beibehalten, damit der Balken nicht springt.
            val share = joule?.let {
                if (it.isFinite() && capacity > 0.0) it / capacity else 1.0
            } ?: 1.0
            capacity = capacityJoule
            joule = (capacityJoule * share).coerceIn(-capacityJoule, capacityJoule)
        }
        // Audit C1: Wird CP oder das Modell während der Fahrt geändert, gehört das bisherige
        // Sub-CP-Mittel zur alten CP — bliebe es stehen, würde ein Absenken der CP unter den
        // bisherigen Schnitt ein negatives meanDeficit und im Bartram-Modell NaN erzeugen.
        if ((lastCriticalPower > 0.0 && criticalPowerWatts != lastCriticalPower) ||
            (lastModel != null && model != lastModel)
        ) {
            resetSubCpAccumulator()
        }
        lastCriticalPower = criticalPowerWatts
        lastModel = model

        val current = joule?.takeIf { it.isFinite() } ?: capacityJoule.also { joule = it }
        val cleanPower = PowerSampleSource.sanitizePower(powerWatts) ?: return current
        if (!deltaSeconds.isFinite()) return current

        val dt = deltaSeconds.coerceIn(0.0, MAX_STEP_SECONDS)
        if (dt <= 0.0) return current

        depleting = cleanPower > criticalPowerWatts
        val next = when (model) {
            WPrimeModel.SKIBA_ODE -> stepDifferential(
                current, cleanPower, dt, criticalPowerWatts, capacityJoule
            )
            WPrimeModel.SKIBA_2012,
            WPrimeModel.BARTRAM -> stepIntegral(
                current, cleanPower, dt, criticalPowerWatts, capacityJoule, model, accumulateSubCp
            )
        }
        if (next.isFinite()) {
            joule = next.coerceIn(-capacityJoule, capacityJoule)
        }
        return joule
    }

    private fun stepDifferential(
        current: Double,
        powerWatts: Double,
        dt: Double,
        cp: Double,
        w0: Double
    ): Double {
        if (powerWatts > cp) return current - (powerWatts - cp) * dt
        val deficit = cp - powerWatts
        if (deficit <= 0.0) return current // genau auf CP: weder Verbrauch noch Erholung
        val tau = tauSeconds(deficit, w0, WPrimeModel.SKIBA_ODE)
        if (!tau.isFinite() || tau <= 0.0) return current
        return w0 - (w0 - current) * exp(-dt / tau)
    }

    private fun stepIntegral(
        current: Double,
        powerWatts: Double,
        dt: Double,
        cp: Double,
        w0: Double,
        model: WPrimeModel,
        accumulateSubCp: Boolean
    ): Double {
        if (accumulateSubCp && powerWatts < cp) {
            subCpWattSeconds += powerWatts * dt
            subCpSeconds += dt
        }
        // Audit C1/M1: meanDeficit strikt > 0 prüfen (schützt Bartram vor negativer Basis bei
        // .pow(-0.688) -> NaN). In einer Pause ohne vorherige Sub-CP-Phase darf Erholung bei
        // reduziertem W′ anhand des momentanen Defizits stattfinden, ohne 0 W zu akkumulieren.
        val meanDeficit = when {
            subCpSeconds > 0.0 -> cp - subCpWattSeconds / subCpSeconds
            !accumulateSubCp && powerWatts < cp && current < w0 -> cp - powerWatts
            else -> 0.0
        }
        val decay = if (meanDeficit > 0.0) {
            val tau = tauSeconds(meanDeficit, w0, model)
            if (tau.isFinite() && tau > 0.0) exp(-dt / tau) else 1.0
        } else {
            1.0
        }
        val expended = max(0.0, powerWatts - cp) * dt
        val deficit = (w0 - current) * decay + expended
        return w0 - deficit
    }

    companion object {
        /**
         * Obergrenze eines Rechenschritts. Der Tick läuft im Sekundentakt, kann aber
         * aussetzen; ein 20-Minuten-Sprung dürfte nicht als durchgehende Erholung gelten.
         */
        const val MAX_STEP_SECONDS = 10.0

        /**
         * Zeitkonstante der Erholung in Sekunden.
         *
         * @param deficit `CP − P`, immer größer als null. Beim Differentialmodell das momentane
         *   Defizit, bei den Integralmodellen das mittlere `D_CP`.
         */
        fun tauSeconds(deficit: Double, capacityJoule: Double, model: WPrimeModel): Double =
            when (model) {
                // Skiba/Froncioni-Clarke 2015: τ = W0 / (CP − P)
                WPrimeModel.SKIBA_ODE -> capacityJoule / deficit
                // Skiba 2012: empirisch gefittet, unabhängig von W0
                WPrimeModel.SKIBA_2012 -> 546.0 * exp(-0.01 * deficit) + 316.0
                // Bartram 2018: schnellere Erholung gut trainierter Fahrer
                WPrimeModel.BARTRAM -> 2287.2 * deficit.pow(-0.688)
            }
    }
}
