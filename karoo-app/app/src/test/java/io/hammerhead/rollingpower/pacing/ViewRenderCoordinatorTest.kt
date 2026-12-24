package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewRenderCoordinatorTest {

    private val waiting = TargetViewState(0xFF37474F.toInt(), "---", "Warte", "")
    private val greenA = TargetViewState(0xFF1B5E20.toInt(), "260 W", "", "0-5 km · Route")
    private val greenB = TargetViewState(0xFF1B5E20.toInt(), "260 W", "", "0-5 km · Route (HOLD)")
    private val red = TargetViewState(0xFFB71C1C.toInt(), "260 W", "", "0-5 km · Route")

    /** Beliebiger, aber realistischer Abstand der Wanduhr zur monotonen Uhr. */
    private val wallOffset = 1_766_000_000_000L

    private fun <C> ViewRenderCoordinator<String, C>.register(
        emitter: String,
        config: C,
        state: TargetViewState?,
        at: Long
    ) = registerAfterInitialRender(emitter, config, state, at, wallOffset + at)

    private fun <C> ViewRenderCoordinator<String, C>.tick(
        state: TargetViewState,
        now: Long,
        wall: Long = wallOffset + now,
        onRender: (String, TargetViewState) -> Boolean = { _, _ -> true }
    ): Int = renderIfDue(state, now, wall) { e, _, s -> onRender(e, s) }

    @Test
    fun `respektiert die SDK-900-ms-Sperre nach Initial-Render und zieht im Folgetick nach`() {
        val coordinator = ViewRenderCoordinator<String, Int>(
            minIntervalMillis = 1_000L,
            supportsInfo = { it >= TargetViewLayout.MIN_HEIGHT_FOR_INFO }
        )
        coordinator.register("tile1", 200, waiting, at = 1_000L)

        val rendered = mutableListOf<Pair<String, TargetViewState>>()
        val record = { e: String, s: TargetViewState -> rendered.add(e to s) }
        // 50 ms später: noch in der Sperrzeit -> darf NICHT rendern und Zustand nicht als gezeichnet verbuchen!
        assertEquals(0, coordinator.tick(greenA, 1_050L, onRender = record))
        assertEquals(0, rendered.size)

        // 1000 ms später: muss jetzt zuverlässig nachziehen (kein Hängenbleiben auf "Warte").
        assertEquals(1, coordinator.tick(greenA, 2_000L, onRender = record))
        assertEquals(listOf("tile1" to greenA), rendered)

        // Identischer Zustand im nächsten Tick -> kein erneutes Render.
        assertEquals(0, coordinator.tick(greenA, 3_000L, onRender = record))
    }

    @Test
    fun `mehrere Kacheln auf verschiedenen Seiten haben unabhaengige Sperrzeiten und Diffs`() {
        val coordinator = ViewRenderCoordinator<String, Int>(minIntervalMillis = 1_000L)
        coordinator.register("page1", 200, greenA, at = 1_000L)
        // Zweite Kachel öffnet kurz danach bei t=1800 ms mit altem Stand.
        coordinator.register("page2", 200, waiting, at = 1_800L)

        val rendered = mutableListOf<String>()
        val record = { e: String, _: TargetViewState -> rendered.add(e) }
        // Bei t=2000 ms ist page1 fällig für Rot, page2 aber noch in seiner eigenen 1000-ms-Sperre.
        coordinator.tick(red, 2_000L, onRender = record)
        assertEquals(listOf("page1"), rendered)

        // Bei t=2800 ms ist page2 fällig; page1 hat Rot bereits und rendert nicht doppelt.
        coordinator.tick(red, 2_800L, onRender = record)
        assertEquals(listOf("page1", "page2"), rendered)
    }

    @Test
    fun `halbe Kacheln ignorieren Aenderungen an unsichtbarem infoText`() {
        val coordinator = ViewRenderCoordinator<String, Int>(
            minIntervalMillis = 1_000L,
            supportsInfo = { heightPx -> heightPx >= TargetViewLayout.MIN_HEIGHT_FOR_INFO }
        )
        coordinator.register("half", 126, greenA, at = 1_000L)
        coordinator.register("tall", 220, greenA, at = 1_000L)

        val rendered = mutableListOf<String>()
        // Nur infoText ändert sich -> nur die große Kachel darf neu gerendert werden.
        coordinator.tick(greenB, 2_500L) { e, _ -> rendered.add(e) }
        assertEquals(listOf("tall"), rendered)
    }

    @Test
    fun `fehlgeschlagenes Initial-Render wird sofort im naechsten Tick nachgeholt`() {
        val coordinator = ViewRenderCoordinator<String, Int>(minIntervalMillis = 1_000L)
        coordinator.register("tile1", 200, null, at = 1_000L)
        assertEquals(1, coordinator.tick(greenA, 1_050L))
    }

    @Test
    fun `leicht zitternder Sekundentakt laesst kein Update aus`() {
        // Mit 1000 ms Sperre fiel ein Tick nach 990 ms aus und die Kachel hing eine Sekunde nach.
        val coordinator = ViewRenderCoordinator<String, Int>()
        coordinator.register("tile1", 200, greenA, at = 0L)
        assertEquals(1, coordinator.tick(red, 990L))
        assertEquals(1, coordinator.tick(greenA, 1_945L))
    }

    @Test
    fun `unveraenderte Kachel wird alle zehn Sekunden aufgefrischt`() {
        val coordinator = ViewRenderCoordinator<String, Int>()
        coordinator.register("tile1", 200, greenA, at = 0L)
        val renderedAt = (1L..25L).map { it * 1_000L }.filter { coordinator.tick(greenA, it) == 1 }
        assertEquals(listOf(10_000L, 20_000L), renderedAt)
    }

    @Test
    fun `was das SDK verwerfen wuerde, gilt nicht als gezeichnet`() {
        // Uhr um 0,6 s zurückgestellt: Für das SDK sind seit dem letzten Update erst 400 ms
        // vergangen, es verwirft still. Früher galt Rot als gezeichnet und die Kachel blieb grün.
        val coordinator = ViewRenderCoordinator<String, Int>()
        coordinator.register("tile1", 200, greenA, at = 0L)
        assertEquals(0, coordinator.tick(red, 1_000L, wall = wallOffset + 400L))
        assertEquals(1, coordinator.tick(red, 2_000L, wall = wallOffset + 1_400L))
    }

    @Test
    fun `weit zurueckgestellte Uhr friert die Kachel nicht ein`() {
        var resets = 0
        val coordinator = ViewRenderCoordinator<String, Int>(resetSdkLock = { resets++; true })
        coordinator.register("tile1", 200, greenA, at = 0L)

        val anHourBack = wallOffset - 3_600_000L
        assertEquals(1, coordinator.tick(red, 1_000L, wall = anHourBack))
        assertEquals(1, resets)
        // Danach zählt die neue Zeit, ohne weiteren Eingriff.
        assertEquals(1, coordinator.tick(greenA, 2_000L, wall = anHourBack + 1_000L))
        assertEquals(1, resets)
    }

    @Test
    fun `laesst sich die SDK-Sperre nicht loesen, bleibt das Update vorgemerkt`() {
        val coordinator = ViewRenderCoordinator<String, Int>(resetSdkLock = { false })
        coordinator.register("tile1", 200, greenA, at = 0L)
        assertEquals(0, coordinator.tick(red, 1_000L, wall = wallOffset - 5_000L))
        // Sobald die Uhr den alten Stand überschritten hat, kommt es.
        assertEquals(1, coordinator.tick(red, 8_000L, wall = wallOffset + 2_000L))
    }
}
