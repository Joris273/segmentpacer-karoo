package io.hammerhead.rollingpower.pacing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertQueueTest {

    @Test
    fun `leere Warteschlange liefert null`() {
        val queue = AlertQueue<String>()
        assertNull(queue.pollDue(1_000L))
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `naechste Meldung wartet auf das Ende der Anzeige`() {
        // Der Karoo verwirft eine Meldung, solange noch eine andere sichtbar ist. Der frühere
        // feste Abstand von 3 s verlor so bei 15 s Anzeigedauer die zweite Meldung.
        val queue = AlertQueue<String>(gapMillis = 1_500L)
        queue.enqueue("gel", displayMillis = 15_000L)
        queue.enqueue("trinken", displayMillis = 10_000L)

        assertEquals("gel", queue.pollDue(10_000L))
        assertNull(queue.pollDue(13_000L))
        assertNull(queue.pollDue(26_499L))
        assertEquals("trinken", queue.pollDue(26_500L))
        assertEquals(0, queue.pendingCount)
    }

    @Test
    fun `hoehere Prioritaet zuerst, sonst in der Reihenfolge des Eintreffens`() {
        val queue = AlertQueue<String>(gapMillis = 0L)
        queue.enqueue("trinken", priority = 0)
        queue.enqueue("gel 1", priority = 2)
        queue.enqueue("gel 2", priority = 2)
        queue.enqueue("wprime", priority = 3)

        val order = (0 until 4).map { queue.pollDue(it * 1_000L) }
        assertEquals(listOf("wprime", "gel 1", "gel 2", "trinken"), order)
    }

    @Test
    fun `gleichartige Meldung ersetzt die wartende und behaelt deren Platz`() {
        val queue = AlertQueue<String>(gapMillis = 0L)
        queue.enqueue("trinken 15", replaceKey = "drink")
        queue.enqueue("gel")
        queue.enqueue("trinken 30", replaceKey = "drink")

        assertEquals(2, queue.pendingCount)
        assertEquals("trinken 30", queue.pollDue(0L))
        assertEquals("gel", queue.pollDue(1_000L))
        assertNull(queue.pollDue(2_000L))
    }

    @Test
    fun `volle Warteschlange verdraengt die unwichtigste statt der neuen wichtigen`() {
        val queue = AlertQueue<String>(gapMillis = 0L, maxPending = 2)
        queue.enqueue("trinken 1", priority = 0)
        queue.enqueue("trinken 2", priority = 0)
        queue.enqueue("wprime", priority = 3)

        assertEquals(2, queue.pendingCount)
        assertEquals("wprime", queue.pollDue(0L))
        assertEquals("trinken 1", queue.pollDue(1_000L))
        assertNull(queue.pollDue(2_000L))
    }

    @Test
    fun `volle Warteschlange nimmt gleich wichtige nicht mehr an`() {
        val queue = AlertQueue<Int>(gapMillis = 0L, maxPending = 3)
        repeat(10) { queue.enqueue(it) }
        assertEquals(3, queue.pendingCount)
        assertEquals(listOf(0, 1, 2), (0 until 3).map { queue.pollDue(it * 1_000L) })
        assertNull(queue.pollDue(9_000L))
    }

    @Test
    fun `nicht zugestellte Meldung wird sofort erneut versucht`() {
        val queue = AlertQueue<String>(gapMillis = 1_500L)
        queue.enqueue("gel 1", priority = 2, displayMillis = 15_000L)
        queue.enqueue("gel 2", priority = 2, displayMillis = 15_000L)
        assertEquals("gel 1", queue.pollDue(10_000L))

        queue.dispatchFailed()
        assertEquals(2, queue.pendingCount)
        // Kein Warten auf eine Anzeige, die es nie gab — und die alte Reihenfolge bleibt.
        assertEquals("gel 1", queue.pollDue(11_000L))
        assertNull(queue.pollDue(12_000L))
    }

    @Test
    fun `nicht zugestellte Meldung weicht einer neueren gleichartigen`() {
        val queue = AlertQueue<String>(gapMillis = 0L)
        queue.enqueue("trinken 15", replaceKey = "drink")
        assertEquals("trinken 15", queue.pollDue(0L))
        queue.enqueue("trinken 30", replaceKey = "drink")
        queue.dispatchFailed()

        assertEquals(1, queue.pendingCount)
        assertEquals("trinken 30", queue.pollDue(1_000L))
    }

    @Test
    fun `reset leert Warteschlange und Sperrzeit`() {
        val queue = AlertQueue<String>()
        queue.enqueue("a", displayMillis = 60_000L)
        queue.enqueue("b")
        assertEquals("a", queue.pollDue(10_000L))

        queue.reset()
        assertEquals(0, queue.pendingCount)
        queue.enqueue("neu")
        // Nach Reset darf sofort wieder versendet werden, auch bei kleinem Zeitstempel.
        assertEquals("neu", queue.pollDue(1_000L))
    }
}
