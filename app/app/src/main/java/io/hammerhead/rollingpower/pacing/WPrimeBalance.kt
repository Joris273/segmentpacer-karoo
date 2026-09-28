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
 * Nach einem Neustart der Extension beginnt das Mittel D_CP von vorn; der gesicherte W′-Stand
 * selbst bleibt erhalten.
 *
 * Nicht thread-sicher; gehört wie die übrigen Logikobjekte dem Tick-Thread.
 */
class WPrimeBalance {

    /** Verbleibende Kapazität in Joule (kann negativ sein), oder `null`, solange nichts gerechnet wurde. */
    var joule: Double? = null
        private set

    /** Zuletzt gerechnete Gesamtkapazität — für die Prozentanzeige. */
    private var capacity: Double = 0.0

    /** Summe von Leistung · Zeit aller Schritte unter CP — für das mittlere Defizit. */
    private var subCpWattSeconds: Double = 0.0

    /** Dauer aller Schritte unter CP in Sekunden. */
    private var subCpSeconds: Double = 0.0

    /** `true`, wenn im letzten Schritt verbraucht wurde (P über CP). */
    var depleting: Boolean = false
        private set

    /** Stand in Prozent; unter 0 möglich, siehe Klassenbeschreibung. */
    val percent: Double? get() = joule?.let { if (capacity <= 0.0) null else it / capacity * 100.0 }

    fun reset() {
        joule = null
        capacity = 0.0
        depleting = false
        subCpWattSeconds = 0.0
        subCpSeconds = 0.0
    }

    /** Setzt den Zustand, etwa aus dem gesicherten Stand nach einem Neustart. */
    fun restore(joule: Double, capacity: Double) {
        if (capacity <= 0.0) return
        this.capacity = capacity
        this.joule = joule.coerceIn(-capacity, capacity)
        subCpWattSeconds = 0.0
        subCpSeconds = 0.0
    }

    /**
     * Ein Rechenschritt.
     *
     * @param powerWatts geglättete Leistung (3 s), oder `null` bei fehlendem Sensorsignal.
     *   Dann wird **eingefroren**: Ohne Messwert ist keine Aussage möglich, und als
     *   Erholung gewertet füllte sich W′ bei jedem Aussetzer geschenkt auf.
     * @param deltaSeconds vergangene Zeit; wird auf [MAX_STEP_SECONDS] gedeckelt, damit eine
     *   Lücke im Tick (Standby, Systemlast) nicht als lange Erholung durchschlägt.
     */
    fun update(
        powerWatts: Double?,
        deltaSeconds: Double,
        criticalPowerWatts: Double,
        capacityJoule: Double,
        model: WPrimeModel
    ): Double? {
        if (criticalPowerWatts <= 0.0 || capacityJoule <= 0.0) {
            reset()
            return null
        }
        if (capacityJoule != capacity) {
            // Geänderte Athletenwerte: Anteil beibehalten, damit der Balken nicht springt.
            val share = joule?.let { if (capacity > 0.0) it / capacity else 1.0 } ?: 1.0
            capacity = capacityJoule
            joule = capacityJoule * share
        }
        val current = joule ?: capacityJoule.also { joule = it }
        if (powerWatts == null) return current

        val dt = deltaSeconds.coerceIn(0.0, MAX_STEP_SECONDS)
        if (dt <= 0.0) return current

        depleting = powerWatts > criticalPowerWatts
        val next = when (model) {
            WPrimeModel.SKIBA_ODE -> stepDifferential(current, powerWatts, dt, criticalPowerWatts, capacityJoule)
            WPrimeModel.SKIBA_2012,
            WPrimeModel.BARTRAM -> stepIntegral(current, powerWatts, dt, criticalPowerWatts, capacityJoule, model)
        }
        joule = next.coerceIn(-capacityJoule, capacityJoule)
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
        return w0 - (w0 - current) * exp(-dt / tau)
    }

    private fun stepIntegral(
        current: Double,
        powerWatts: Double,
        dt: Double,
        cp: Double,
        w0: Double,
        model: WPrimeModel
    ): Double {
        if (powerWatts < cp) {
            subCpWattSeconds += powerWatts * dt
            subCpSeconds += dt
        }
        // Ohne einen einzigen Abschnitt unter CP gibt es kein D_CP — dann wird auch keine
        // Erholung angenommen. Das ist die vorsichtige Seite.
        val decay = if (subCpSeconds > 0.0) {
            // > 0, weil nur Leistungen unter CP gemittelt werden.
            val meanDeficit = cp - subCpWattSeconds / subCpSeconds
            exp(-dt / tauSeconds(meanDeficit, w0, model))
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
