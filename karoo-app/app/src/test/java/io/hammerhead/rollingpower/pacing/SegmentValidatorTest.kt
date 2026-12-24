package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.PacingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentValidatorTest {

    @Test
    fun `lueckenloser Plan ist sauber`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 10.0, endKm = 25.0, targetWatts = 220)
        )
        assertTrue(SegmentValidator.validate(plan).isEmpty())
    }

    @Test
    fun `Ueberlappung wird gemeldet`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 20.0, targetWatts = 200),
            PacingSegment(startKm = 10.0, endKm = 30.0, targetWatts = 220)
        )
        val issues = SegmentValidator.validate(plan)
        assertEquals(1, issues.size)
        assertTrue(issues.first() is SegmentValidator.Issue.Overlap)
    }

    @Test
    fun `Luecke wird gemeldet`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 20.0, endKm = 30.0, targetWatts = 220)
        )
        val issues = SegmentValidator.validate(plan)
        assertEquals(1, issues.size)
        assertTrue(issues.first() is SegmentValidator.Issue.Gap)
    }

    @Test
    fun `umgedrehtes Segment wird gemeldet`() {
        val plan = listOf(PacingSegment(startKm = 10.0, endKm = 5.0, targetWatts = 200))
        assertTrue(SegmentValidator.validate(plan).any { it is SegmentValidator.Issue.Invalid })
    }

    @Test
    fun `unsortierte Eingabe wird korrekt geprueft`() {
        val plan = listOf(
            PacingSegment(startKm = 10.0, endKm = 25.0, targetWatts = 220),
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200)
        )
        assertTrue(SegmentValidator.validate(plan).isEmpty())
    }

    @Test
    fun `leerer Plan ist sauber`() {
        assertTrue(SegmentValidator.validate(emptyList()).isEmpty())
    }

    // Die Toleranz muss identisch zu tests/test_validation.py des PC-Tools sein.

    @Test
    fun `3 m Abweichung ist Rundungsrauschen und keine Luecke`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 10.003, endKm = 20.0, targetWatts = 220)
        )
        assertTrue(SegmentValidator.validate(plan).isEmpty())
    }

    @Test
    fun `3 m Ueberlappung ist Rundungsrauschen`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 9.997, endKm = 20.0, targetWatts = 220)
        )
        assertTrue(SegmentValidator.validate(plan).isEmpty())
    }

    @Test
    fun `10 m Luecke wird gemeldet`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 10.01, endKm = 20.0, targetWatts = 220)
        )
        assertTrue(SegmentValidator.validate(plan).single() is SegmentValidator.Issue.Gap)
    }

    @Test
    fun `20 m Ueberlappung wird weiterhin gemeldet`() {
        // Bewusst nicht die 20-m-Toleranz aus dem externen Review: Die haette genau
        // solche echten Ueberlappungen verschwiegen.
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 10.0, targetWatts = 200),
            PacingSegment(startKm = 9.98, endKm = 20.0, targetWatts = 220)
        )
        assertTrue(SegmentValidator.validate(plan).single() is SegmentValidator.Issue.Overlap)
    }

    @Test
    fun `sehr kurzes Segment unter 50 m erzeugt Warnung`() {
        val plan = listOf(
            PacingSegment(startKm = 0.0, endKm = 0.03, targetWatts = 350)
        )
        assertTrue(SegmentValidator.validate(plan).single() is SegmentValidator.Issue.ShortSegment)
    }

    @Test
    fun `negativer Start oder negative Zielwatt sind ungueltig`() {
        val negStart = listOf(PacingSegment(startKm = -1.0, endKm = 5.0, targetWatts = 200))
        val negWatts = listOf(PacingSegment(startKm = 0.0, endKm = 5.0, targetWatts = -10))
        assertTrue(SegmentValidator.validate(negStart).single() is SegmentValidator.Issue.Invalid)
        assertTrue(SegmentValidator.validate(negWatts).single() is SegmentValidator.Issue.Invalid)
    }

    @Test
    fun `Zielwatt ueber der Obergrenze sind ungueltig`() {
        fun plan(watts: Int) = listOf(PacingSegment(startKm = 0.0, endKm = 5.0, targetWatts = watts))
        assertTrue(SegmentValidator.validate(plan(SegmentValidator.MAX_TARGET_WATTS)).isEmpty())
        val zuHoch = SegmentValidator.validate(plan(SegmentValidator.MAX_TARGET_WATTS + 1))
        assertTrue(zuHoch.single() is SegmentValidator.Issue.Invalid)
    }
}
