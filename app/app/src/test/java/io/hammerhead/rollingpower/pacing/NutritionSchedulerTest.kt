package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.NutritionPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NutritionSchedulerTest {

    private val plan = listOf(
        NutritionPoint(id = "p10", atKm = 10.0, type = GelType.NORMAL),
        NutritionPoint(id = "p30", atKm = 30.0, type = GelType.CAFFEINE),
        NutritionPoint(id = "p50", atKm = 50.0, type = GelType.NORMAL)
    )

    private val scheduler = NutritionScheduler()

    /** Erste Beobachtung setzt nur den Bezugspunkt. */
    private fun prime(km: Double) {
        scheduler.update(km, plan, enabled = true)
    }

    @Test
    fun `unzuverlaessiger Stand initialisiert nicht und loest nichts aus`() {
        // Neustart mitten im Rennen: Im ersten Tick steht der Kilometerstand noch auf 0.
        assertNull(scheduler.update(0.0, plan, enabled = true, progressReliable = false))
        assertNull(scheduler.update(45.0, plan, enabled = true, progressReliable = false))
        assertEquals(0, scheduler.firedCount)
    }

    @Test
    fun `Neustart mitten im Rennen loest keinen Sammelalarm aus`() {
        // Genau das Szenario aus dem externen Review: erster Tick km 0 (unzuverlaessig),
        // danach der echte Stand km 40. Frueher: Init bei 0, dann Alarm fuer alles bis 40.
        scheduler.update(0.0, plan, enabled = true, progressReliable = false)
        assertNull(scheduler.update(40.0, plan, enabled = true, progressReliable = true))
        // Der naechste echte Punkt kommt normal.
        assertEquals("p50", scheduler.update(50.0, plan, enabled = true)!!.point.id)
    }

    @Test
    fun `Anreise zum Routenstart verschluckt keine Punkte`() {
        // Schlimmer als im Review beschrieben: Bei Routen-Basis laufen die ersten Ticks
        // auf Tacho-Distanz. Nach 12 km Anreise stand der Tacho bei 40, die Route erst bei
        // 25 — der Punkt bei 30 km wurde still abgehakt und nie gemeldet.
        scheduler.update(40.0, plan, enabled = true, progressReliable = false)
        assertNull(scheduler.update(25.0, plan, enabled = true, progressReliable = true))
        val trigger = scheduler.update(30.0, plan, enabled = true, progressReliable = true)
        assertEquals("p30", trigger!!.point.id)
        assertEquals(0, trigger.skippedCount)
    }

    @Test
    fun `Rundkurs-Start hakt den Plan nicht ab`() {
        // 8-km-Rundkurs, Wohnung ist Start und Ziel: Der Karoo meldet dort Restdistanz 0,
        // der Routenfortschritt stünde also auf km 8. Käme dieser Stand als verlässlich an,
        // wäre der gesamte Gel-Plan mit dem ersten Tick still erledigt. Der
        // RouteProgressTracker meldet ihn deshalb als unzuverlässig.
        val loopPlan = listOf(
            NutritionPoint(id = "g3", atKm = 3.0, type = GelType.NORMAL),
            NutritionPoint(id = "g6", atKm = 6.0, type = GelType.CAFFEINE)
        )
        repeat(5) {
            assertNull(scheduler.update(8.0, loopPlan, enabled = true, progressReliable = false))
        }

        // Losgefahren, der Fortschritt gilt wieder.
        assertNull(scheduler.update(0.1, loopPlan, enabled = true))
        assertEquals("g3", scheduler.update(3.0, loopPlan, enabled = true)!!.point.id)
        assertEquals("g6", scheduler.update(6.0, loopPlan, enabled = true)!!.point.id)
    }

    @Test
    fun `waehrend unzuverlaessiger Phase wird nichts ausgeloest`() {
        prime(0.0)
        // Etwa waehrend der Bestaetigung nach einem Routenwechsel.
        assertNull(scheduler.update(12.0, plan, enabled = true, progressReliable = false))
        // Sobald der Stand wieder gilt, kommt der Punkt.
        assertEquals("p10", scheduler.update(12.0, plan, enabled = true)!!.point.id)
    }

    @Test
    fun `meldet einen Punkt beim Erreichen`() {
        prime(0.0)
        assertNull(scheduler.update(9.9, plan, enabled = true))
        val trigger = scheduler.update(10.0, plan, enabled = true)
        assertNotNull(trigger)
        assertEquals("p10", trigger!!.point.id)
        assertEquals(0, trigger.skippedCount)
    }

    @Test
    fun `meldet denselben Punkt nicht zweimal`() {
        prime(0.0)
        assertNotNull(scheduler.update(10.0, plan, enabled = true))
        assertNull(scheduler.update(10.5, plan, enabled = true))
        assertNull(scheduler.update(20.0, plan, enabled = true))
    }

    @Test
    fun `Neustart mitten in der Fahrt loest keine Salve aus`() {
        // Erste Beobachtung bei km 40: p10 und p30 sind laengst passiert.
        assertNull(scheduler.update(40.0, plan, enabled = true))
        // Sie gelten als erledigt und kommen nicht nachtraeglich.
        assertNull(scheduler.update(45.0, plan, enabled = true))
        // Der naechste echte Punkt kommt aber normal.
        val trigger = scheduler.update(50.0, plan, enabled = true)
        assertEquals("p50", trigger!!.point.id)
    }

    @Test
    fun `Vorwaertssprung meldet nur den letzten Punkt`() {
        prime(0.0)
        // Abkuerzung oder Vorwaerts-Re-Anchor: p10 und p30 werden gleichzeitig faellig.
        val trigger = scheduler.update(35.0, plan, enabled = true)
        assertNotNull(trigger)
        assertEquals("p30", trigger!!.point.id)
        assertEquals(1, trigger.skippedCount)
        // Beide sind abgehakt, es folgt keine zweite Meldung.
        assertNull(scheduler.update(36.0, plan, enabled = true))
    }

    @Test
    fun `Vorwaertssprung ueber mehrere Punkte zaehlt korrekt`() {
        prime(0.0)
        val trigger = scheduler.update(55.0, plan, enabled = true)
        assertEquals("p50", trigger!!.point.id)
        assertEquals(2, trigger.skippedCount)
    }

    @Test
    fun `Rueckwaertssprung meldet nichts erneut`() {
        prime(0.0)
        assertNotNull(scheduler.update(10.0, plan, enabled = true))
        assertNotNull(scheduler.update(30.0, plan, enabled = true))

        // Re-Anchor nach Rerouting zurueck auf km 5, dann wieder vorwaerts ueber die
        // bereits gegessenen Gels.
        assertNull(scheduler.update(5.0, plan, enabled = true))
        assertNull(scheduler.update(12.0, plan, enabled = true))
        assertNull(scheduler.update(31.0, plan, enabled = true))

        // Der noch offene Punkt kommt aber weiterhin.
        assertEquals("p50", scheduler.update(50.0, plan, enabled = true)!!.point.id)
    }

    @Test
    fun `eingefrorener Kilometerstand loest nichts aus`() {
        prime(0.0)
        assertNotNull(scheduler.update(10.0, plan, enabled = true))
        // Off-Route: RouteProgressTracker liefert denselben km-Wert weiter.
        repeat(20) { assertNull(scheduler.update(10.0, plan, enabled = true)) }
    }

    @Test
    fun `deaktiviert loest nie aus`() {
        assertNull(scheduler.update(60.0, plan, enabled = false))
        assertNull(scheduler.update(70.0, plan, enabled = false))
    }

    @Test
    fun `leerer Plan loest nichts aus`() {
        assertNull(scheduler.update(50.0, emptyList(), enabled = true))
    }

    @Test
    fun `Gel-Typ wird durchgereicht`() {
        prime(0.0)
        scheduler.update(10.0, plan, enabled = true)
        val trigger = scheduler.update(30.0, plan, enabled = true)
        assertEquals(GelType.CAFFEINE, trigger!!.point.type)
    }

    @Test
    fun `reset erlaubt eine neue Fahrt mit demselben Plan`() {
        prime(0.0)
        assertNotNull(scheduler.update(10.0, plan, enabled = true))
        scheduler.reset()
        assertEquals(0, scheduler.firedCount)

        prime(0.0)
        assertNotNull(scheduler.update(10.0, plan, enabled = true))
    }

    @Test
    fun `neu hinzugefuegter Punkt wird beruecksichtigt`() {
        prime(0.0)
        scheduler.update(10.0, plan, enabled = true)
        val extended = plan + NutritionPoint(id = "p15", atKm = 15.0, type = GelType.NORMAL)
        assertEquals("p15", scheduler.update(15.0, extended, enabled = true)!!.point.id)
    }
}
