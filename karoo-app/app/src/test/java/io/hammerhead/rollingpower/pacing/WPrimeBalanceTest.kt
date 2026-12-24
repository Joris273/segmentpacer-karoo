package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.WPrimeModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Die Sollwerte sind aus den Formeln in `docs/Rechengrundlagen.md` von Hand gerechnet.
 */
class WPrimeBalanceTest {

    private val cp = 295.0
    private val w0 = 18_500.0
    private val balance = WPrimeBalance()

    /** Fährt [seconds] Sekunden im Sekundentakt mit [watts]. */
    private fun ride(watts: Double?, seconds: Int, model: WPrimeModel = WPrimeModel.SKIBA_ODE) {
        repeat(seconds) { balance.update(watts, 1.0, cp, w0, model) }
    }

    @Test
    fun `ohne Athletenwerte gibt es keinen Wert`() {
        assertNull(balance.update(300.0, 1.0, criticalPowerWatts = 0.0, capacityJoule = w0, model = WPrimeModel.SKIBA_ODE))
        assertNull(balance.percent)
    }

    @Test
    fun `zu Beginn ist die Reserve voll`() {
        balance.update(200.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        assertEquals(100.0, balance.percent!!, 0.5)
    }

    @Test
    fun `Testvektor 1 - linearer Verbrauch ueber CP`() {
        // 345 W, also 50 W über CP, 100 s lang: 5000 J weg.
        ride(345.0, seconds = 100)
        assertEquals(13_500.0, balance.joule!!, 1.0)
        assertEquals(72.97, balance.percent!!, 0.05)
        assertTrue(balance.depleting)
    }

    @Test
    fun `Testvektor 2 - exponentielle Erholung unter CP`() {
        ride(345.0, seconds = 100)
        // 195 W, also 100 W unter CP, 120 s lang. τ = 18500/100 = 185 s.
        ride(195.0, seconds = 120)
        assertEquals(15_886.3, balance.joule!!, 25.0)
        assertEquals(85.87, balance.percent!!, 0.15)
        assertFalse(balance.depleting)
    }

    @Test
    fun `ein grosser Schritt rechnet wie viele kleine`() {
        // Der Tick läuft im Sekundentakt, kann aber aussetzen — beides muss zusammenpassen.
        val stepwise = WPrimeBalance()
        repeat(10) { stepwise.update(345.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE) }
        val once = WPrimeBalance()
        once.update(345.0, 10.0, cp, w0, WPrimeModel.SKIBA_ODE)
        assertEquals(stepwise.joule!!, once.joule!!, 1.0)
    }

    @Test
    fun `eine Luecke im Tick wird gedeckelt`() {
        ride(345.0, seconds = 100)
        val vorher = balance.joule!!
        // Standby von 20 Minuten: Es dürfen höchstens MAX_STEP_SECONDS gelten.
        balance.update(195.0, 1200.0, cp, w0, WPrimeModel.SKIBA_ODE)
        val gedeckelt = WPrimeBalance()
        gedeckelt.restore(WPrimeBalance.State(vorher, w0))
        gedeckelt.update(195.0, WPrimeBalance.MAX_STEP_SECONDS, cp, w0, WPrimeModel.SKIBA_ODE)
        assertEquals(gedeckelt.joule!!, balance.joule!!, 1.0)
    }

    @Test
    fun `ohne Sensorsignal friert der Wert ein`() {
        ride(345.0, seconds = 100)
        val eingefroren = balance.joule!!
        // Wäre das als Erholung gewertet, füllte sich W′ bei jedem Aussetzer geschenkt auf.
        ride(null, seconds = 60)
        assertEquals(eingefroren, balance.joule!!, 0.0001)
    }

    @Test
    fun `Stillstand erholt`() {
        ride(345.0, seconds = 100)
        val vorher = balance.joule!!
        ride(0.0, seconds = 60)
        assertTrue(balance.joule!! > vorher)
    }

    @Test
    fun `genau auf CP passiert nichts`() {
        ride(345.0, seconds = 100)
        val vorher = balance.joule!!
        ride(cp, seconds = 30)
        assertEquals(vorher, balance.joule!!, 0.0001)
    }

    @Test
    fun `die Reserve bleibt zwischen minus voll und voll`() {
        ride(600.0, seconds = 600)
        assertEquals(-w0, balance.joule!!, 0.0001)
        assertEquals(-100.0, balance.percent!!, 0.0001)

        ride(100.0, seconds = 3_600)
        assertEquals(w0, balance.joule!!, 1.0)
        assertEquals(100.0, balance.percent!!, 0.01)
    }

    @Test
    fun `W' faellt unter null weiter und erholt sich von dort`() {
        // 600 W, 305 W über CP, 100 s: 30 500 J Verbrauch bei 18 500 J Kapazität.
        ride(600.0, seconds = 100)
        assertEquals(-12_000.0, balance.joule!!, 1.0)
        assertTrue(balance.percent!! < 0.0)

        // Die Erholung beginnt beim echten Stand, nicht bei geklemmten 0 — sonst wäre der
        // Verbrauch unter 0 einfach vergessen.
        ride(195.0, seconds = 120)
        val geklemmt = WPrimeBalance().apply { restore(WPrimeBalance.State(0.0, w0)) }
        repeat(120) { geklemmt.update(195.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE) }
        assertTrue(balance.joule!! < geklemmt.joule!!)
    }

    @Test
    fun `Skiba 2012 erholt bei konstantem Defizit exakt exponentiell`() {
        // Integralmodell: D = W0 − W′ klingt mit τ(D_CP) ab. Bei durchgehend 195 W ist das
        // mittlere Defizit konstant 100 W, τ also fest — dann ist die Rekursion exakt.
        balance.restore(WPrimeBalance.State(10_000.0, w0))
        ride(195.0, seconds = 300, model = WPrimeModel.SKIBA_2012)
        val tau = 546.0 * Math.exp(-1.0) + 316.0
        val erwartet = w0 - (w0 - 10_000.0) * Math.exp(-300.0 / tau)
        assertEquals(erwartet, balance.joule!!, 0.5)
    }

    @Test
    fun `Integralmodell erholt auch waehrend ueber CP gefahren wird`() {
        // Genau der Unterschied zum Differentialmodell: Früherer Verbrauch klingt immer ab.
        balance.restore(WPrimeBalance.State(10_000.0, w0))
        ride(195.0, seconds = 60, model = WPrimeModel.SKIBA_2012)
        val vorher = balance.joule!!
        ride(345.0, seconds = 60, model = WPrimeModel.SKIBA_2012)
        // Differentialmodell: exakt 60 · 50 J weniger. Integralmodell: weniger Verlust.
        assertTrue(balance.joule!! > vorher - 3_000.0)

        val ode = WPrimeBalance().apply { restore(WPrimeBalance.State(vorher, w0)) }
        repeat(60) { ode.update(345.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE) }
        assertEquals(vorher - 3_000.0, ode.joule!!, 0.001)
    }

    @Test
    fun `Integralmodell erholt ohne Abschnitt unter CP nicht`() {
        // Ohne D_CP gibt es keine Zeitkonstante — dann wird vorsichtshalber nichts erholt.
        ride(345.0, seconds = 100, model = WPrimeModel.BARTRAM)
        assertEquals(13_500.0, balance.joule!!, 0.001)
    }

    @Test
    fun `Integralmodell mittelt das Defizit statt es momentan zu nehmen`() {
        // Erst 200 W (Defizit 95 W), dann Rollen mit 0 W. Das mittlere Defizit steigt dabei
        // nur langsam — τ bleibt länger als beim momentanen Defizit von 295 W.
        balance.restore(WPrimeBalance.State(10_000.0, w0))
        ride(200.0, seconds = 300, model = WPrimeModel.SKIBA_2012)
        val vorher = balance.joule!!
        ride(0.0, seconds = 1, model = WPrimeModel.SKIBA_2012)
        val mittel = cp - (200.0 * 300.0) / 301.0
        val erwartet = w0 - (w0 - vorher) *
            Math.exp(-1.0 / WPrimeBalance.tauSeconds(mittel, w0, WPrimeModel.SKIBA_2012))
        assertEquals(erwartet, balance.joule!!, 0.001)
    }

    @Test
    fun `Zeitkonstanten der drei Modelle`() {
        val deficit = 100.0
        assertEquals(185.0, WPrimeBalance.tauSeconds(deficit, w0, WPrimeModel.SKIBA_ODE), 0.01)
        assertEquals(
            546.0 * Math.exp(-1.0) + 316.0,
            WPrimeBalance.tauSeconds(deficit, w0, WPrimeModel.SKIBA_2012),
            0.01
        )
        assertEquals(
            2287.2 * Math.pow(deficit, -0.688),
            WPrimeBalance.tauSeconds(deficit, w0, WPrimeModel.BARTRAM),
            0.01
        )
    }

    @Test
    fun `Bartram erholt schneller als das ODE-Modell`() {
        // Genau die Aussage der Studie: gut trainierte Fahrer füllen W′ zügiger auf.
        val ode = WPrimeBalance().apply { restore(WPrimeBalance.State(10_000.0, w0)) }
        val bartram = WPrimeBalance().apply { restore(WPrimeBalance.State(10_000.0, w0)) }
        repeat(60) {
            ode.update(195.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
            bartram.update(195.0, 1.0, cp, w0, WPrimeModel.BARTRAM)
        }
        assertTrue(bartram.joule!! > ode.joule!!)
    }

    @Test
    fun `geaenderte Athletenwerte behalten den Anteil`() {
        ride(345.0, seconds = 100) // 72,97 %
        val anteil = balance.percent!!
        balance.update(195.0, 0.0, cp, capacityJoule = 22_000.0, model = WPrimeModel.SKIBA_ODE)
        assertEquals(anteil, balance.percent!!, 0.01)
    }

    @Test
    fun `reset beginnt eine neue Fahrt`() {
        ride(345.0, seconds = 100)
        balance.reset()
        assertNull(balance.joule)
        balance.update(200.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        assertEquals(100.0, balance.percent!!, 0.5)
    }

    @Test
    fun `restore uebernimmt einen gesicherten Stand`() {
        balance.restore(WPrimeBalance.State(9_250.0, w0))
        assertEquals(50.0, balance.percent!!, 0.01)
        // Unsinnige Werte werden geklemmt statt übernommen.
        balance.restore(WPrimeBalance.State(99_999.0, w0))
        assertEquals(100.0, balance.percent!!, 0.01)
        // Ein negativer Stand ist erlaubt, aber höchstens −W0.
        balance.restore(WPrimeBalance.State(-5_000.0, w0))
        assertEquals(-5_000.0, balance.joule!!, 0.001)
        balance.restore(WPrimeBalance.State(-99_999.0, w0))
        assertEquals(-100.0, balance.percent!!, 0.01)
    }

    // ------------------------------------------------------------------
    // Audit C1 & M1: NaN-Schutz, CP-Absenkung, Spike-Abwehr, Pausen-D_CP
    // ------------------------------------------------------------------

    @Test
    fun `CP-Absenkung im Bartram-Modell erzeugt kein NaN`() {
        // Reproduziert Audit C1: erst mit CP 300 W bei 290 W fahren (subCp sammelt 290 W),
        // danach CP auf 270 W senken -> früheres meanDeficit = 270 - 290 = -20 -> (-20)^-0.688 = NaN!
        repeat(60) { balance.update(290.0, 1.0, 300.0, w0, WPrimeModel.BARTRAM) }
        repeat(30) { balance.update(250.0, 1.0, 270.0, w0, WPrimeModel.BARTRAM) }
        assertTrue(balance.joule!!.isFinite())
        assertTrue(balance.percent!!.isFinite())
        assertEquals(w0, balance.joule!!, 5.0)
    }

    @Test
    fun `CP-Absenkung im Skiba-2012-Modell erzeugt kein NaN und keinen negativen Exponent`() {
        balance.restore(WPrimeBalance.State(10_000.0, w0))
        repeat(60) { balance.update(290.0, 1.0, 300.0, w0, WPrimeModel.SKIBA_2012) }
        val afterFirstPhase = balance.joule!!
        repeat(30) { balance.update(280.0, 1.0, 270.0, w0, WPrimeModel.SKIBA_2012) }
        assertTrue(balance.joule!!.isFinite())
        assertTrue(balance.percent!!.isFinite())
        // Nach dem CP-Wechsel ist subCp zurückgesetzt -> reine Abnahme um 30 s * 10 W = 300 J.
        assertEquals(afterFirstPhase - 300.0, balance.joule!!, 0.01)
    }

    @Test
    fun `NaN, Infinity, negative Werte und ANT-Spikes werden verworfen`() {
        ride(345.0, seconds = 20)
        val before = balance.joule!!

        balance.update(Double.NaN, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        balance.update(Double.POSITIVE_INFINITY, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        balance.update(-50.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        balance.update(65_535.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE)
        assertEquals(before, balance.joule!!, 0.0001)
        assertTrue(balance.percent!!.isFinite())
    }

    @Test
    fun `restore mit NaN oder ungueltiger Kapazitaet korrumpiert den Zustand nicht`() {
        balance.restore(WPrimeBalance.State(12_000.0, w0))
        balance.restore(WPrimeBalance.State(Double.NaN, w0))
        balance.restore(WPrimeBalance.State(10_000.0, Double.NaN))
        balance.restore(WPrimeBalance.State(10_000.0, 0.0))
        assertEquals(12_000.0, balance.joule!!, 0.001)
    }

    @Test
    fun `Standpause mit accumulateSubCp=false verfaelscht D_CP im Integralmodell nicht`() {
        // Erst 60 s bei 200 W (D_CP = 95 W), dann 300 s Pause mit 0 W und accumulateSubCp=false.
        // Danach muss D_CP weiterhin 95 W sein — nicht durch 300 s 0 W Richtung 295 W verzerrt.
        val withPauseFlag = WPrimeBalance().apply { restore(WPrimeBalance.State(10_000.0, w0)) }
        val pureSteady = WPrimeBalance().apply { restore(WPrimeBalance.State(10_000.0, w0)) }

        repeat(60) {
            withPauseFlag.update(200.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012, accumulateSubCp = true)
            pureSteady.update(200.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012, accumulateSubCp = true)
        }
        // In der Pause erholt sich withPauseFlag zwar, aber ohne subCp zu verzerren.
        val beforePause = withPauseFlag.joule!!
        repeat(60) {
            withPauseFlag.update(0.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012, accumulateSubCp = false)
        }
        assertTrue(withPauseFlag.joule!! > beforePause)

        // Vergleich: 1 s Erholung ab gleichem Stand nach Pause vs. wenn subCp mit 0 W verschmutzt wäre.
        val polluted = WPrimeBalance().apply { restore(WPrimeBalance.State(10_000.0, w0)) }
        repeat(60) { polluted.update(200.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012, accumulateSubCp = true) }
        repeat(60) { polluted.update(0.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012, accumulateSubCp = true) }
        // Mit verschmutztem subCp ist D_CP größer -> τ kleiner -> erholt schneller als erlaubt.
        assertTrue(polluted.joule!! > withPauseFlag.joule!!)
    }

    @Test
    fun `Modellwechsel setzt subCp-Akkumulator sauber zurueck`() {
        balance.restore(WPrimeBalance.State(10_000.0, w0))
        repeat(60) { balance.update(100.0, 1.0, cp, w0, WPrimeModel.SKIBA_2012) }
        // Wechsel auf BARTRAM und sofort Leistung über CP: ohne subCp darf nicht aus altem
        // Modell-Akkumulator erholt werden.
        val before = balance.joule!!
        balance.update(345.0, 10.0, cp, w0, WPrimeModel.BARTRAM)
        assertEquals(before - 500.0, balance.joule!!, 0.01)
    }

    @Test
    fun `state und restore erhalten auch das mittlere Defizit der Integralmodelle`() {
        fun fahren(balance: WPrimeBalance, sekunden: Int, watt: Double) = repeat(sekunden) {
            balance.update(watt, 1.0, cp, w0, WPrimeModel.BARTRAM)
        }
        val durchgehend = WPrimeBalance()
        fahren(durchgehend, 600, 180.0)
        fahren(durchgehend, 60, 400.0)
        val stand = durchgehend.state()!!
        assertTrue(stand.subCpSeconds > 0.0)

        val fortgesetzt = WPrimeBalance().apply { restore(stand) }
        fahren(durchgehend, 300, 200.0)
        fahren(fortgesetzt, 300, 200.0)

        assertEquals(durchgehend.joule!!, fortgesetzt.joule!!, 1e-6)
    }

    @Test
    fun `ohne gerechneten Stand gibt es nichts zu sichern`() {
        assertNull(WPrimeBalance().state())
    }

    @Test
    fun `lange Unterbrechung erholt wie Stillstand und nie ueber die Kapazitaet hinaus`() {
        val balance = WPrimeBalance().apply { restore(WPrimeBalance.State(5_000.0, w0)) }
        // τ = W0 / CP: nach genau einer Zeitkonstante fehlt noch 1/e des Defizits.
        balance.recoverAtRest(seconds = w0 / cp, criticalPowerWatts = cp, model = WPrimeModel.SKIBA_ODE)
        assertEquals(w0 - (w0 - 5_000.0) / Math.E, balance.joule!!, 1e-6)

        balance.recoverAtRest(seconds = 36_000.0, criticalPowerWatts = cp, model = WPrimeModel.SKIBA_ODE)
        assertTrue(balance.joule!! <= w0)
        assertEquals(w0, balance.joule!!, 1.0)
    }

    @Test
    fun `negative oder unbrauchbare Unterbrechung aendert nichts`() {
        val balance = WPrimeBalance().apply { restore(WPrimeBalance.State(5_000.0, w0)) }
        for (sekunden in listOf(-10.0, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            balance.recoverAtRest(sekunden, cp, WPrimeModel.SKIBA_ODE)
        }
        balance.recoverAtRest(100.0, 0.0, WPrimeModel.SKIBA_ODE)
        assertEquals(5_000.0, balance.joule!!, 0.0)
    }
}
