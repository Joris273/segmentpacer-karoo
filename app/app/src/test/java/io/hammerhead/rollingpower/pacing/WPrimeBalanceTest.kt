package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.WPrimeModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Die Sollwerte stammen aus den Testvektoren der Spezifikation
 * (`wprime-karoo-extension-spec.md`, Abschnitt 5).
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
        gedeckelt.restore(vorher, w0)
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
        val geklemmt = WPrimeBalance().apply { restore(0.0, w0) }
        repeat(120) { geklemmt.update(195.0, 1.0, cp, w0, WPrimeModel.SKIBA_ODE) }
        assertTrue(balance.joule!! < geklemmt.joule!!)
    }

    @Test
    fun `Skiba 2012 erholt bei konstantem Defizit exakt exponentiell`() {
        // Integralmodell: D = W0 − W′ klingt mit τ(D_CP) ab. Bei durchgehend 195 W ist das
        // mittlere Defizit konstant 100 W, τ also fest — dann ist die Rekursion exakt.
        balance.restore(10_000.0, w0)
        ride(195.0, seconds = 300, model = WPrimeModel.SKIBA_2012)
        val tau = 546.0 * Math.exp(-1.0) + 316.0
        val erwartet = w0 - (w0 - 10_000.0) * Math.exp(-300.0 / tau)
        assertEquals(erwartet, balance.joule!!, 0.5)
    }

    @Test
    fun `Integralmodell erholt auch waehrend ueber CP gefahren wird`() {
        // Genau der Unterschied zum Differentialmodell: Früherer Verbrauch klingt immer ab.
        balance.restore(10_000.0, w0)
        ride(195.0, seconds = 60, model = WPrimeModel.SKIBA_2012)
        val vorher = balance.joule!!
        ride(345.0, seconds = 60, model = WPrimeModel.SKIBA_2012)
        // Differentialmodell: exakt 60 · 50 J weniger. Integralmodell: weniger Verlust.
        assertTrue(balance.joule!! > vorher - 3_000.0)

        val ode = WPrimeBalance().apply { restore(vorher, w0) }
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
        balance.restore(10_000.0, w0)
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
        val ode = WPrimeBalance().apply { restore(10_000.0, w0) }
        val bartram = WPrimeBalance().apply { restore(10_000.0, w0) }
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
        balance.restore(9_250.0, w0)
        assertEquals(50.0, balance.percent!!, 0.01)
        // Unsinnige Werte werden geklemmt statt übernommen.
        balance.restore(99_999.0, w0)
        assertEquals(100.0, balance.percent!!, 0.01)
        // Ein negativer Stand ist erlaubt, aber höchstens −W0.
        balance.restore(-5_000.0, w0)
        assertEquals(-5_000.0, balance.joule!!, 0.001)
        balance.restore(-99_999.0, w0)
        assertEquals(-100.0, balance.percent!!, 0.01)
    }
}
