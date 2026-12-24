package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.model.ReferenceMetric
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Das Planformat wird von der App **und** vom Windows-Tool gelesen und geschrieben.
 * Änderungen hier betreffen immer beide Seiten — diese Tests halten das Format fest.
 */
class PlanFileTest {

    private val fullSettings = AppSettings(
        rollingWindowSeconds = 240,
        referenceMetric = ReferenceMetric.SMOOTHED_3S,
        distanceBasis = DistanceBasis.ROUTE_DISTANCE,
        upperToleranceWatts = 15,
        lowerToleranceWatts = 25,
        debounceSeconds = 4,
        segments = listOf(
            PacingSegment(id = "s1", startKm = 0.0, endKm = 12.5, targetWatts = 210),
            PacingSegment(id = "s2", startKm = 12.5, endKm = 30.0, targetWatts = 245)
        ),
        hydration = HydrationSettings(
            enabled = true,
            intervalMinutes = 12,
            alertSeconds = 8,
            soundEnabled = false
        ),
        nutrition = NutritionSettings(
            enabled = true,
            alertSeconds = 20,
            soundEnabled = true,
            points = listOf(
                NutritionPoint(id = "p1", atKm = 10.0, type = GelType.NORMAL),
                NutritionPoint(id = "p2", atKm = 30.0, type = GelType.CAFFEINE)
            )
        )
    )

    private fun plan(settings: AppSettings = fullSettings) = Plan(
        id = "plan-1",
        name = "Radmarathon Mai",
        savedAtMillis = 1_700_000_000_000L,
        settings = settings
    )

    @Test
    fun `Round-Trip ist verlustfrei`() {
        val restored = PlanFile.fromJson(PlanFile.toJson(plan()))
        assertEquals("plan-1", restored.id)
        assertEquals("Radmarathon Mai", restored.name)
        assertEquals(1_700_000_000_000L, restored.savedAtMillis)
        assertEquals(fullSettings, restored.settings)
    }

    @Test
    fun `W-Untergrenzen ueberstehen den Round-Trip`() {
        val settings = fullSettings.copy(
            segments = listOf(
                PacingSegment(id = "a", startKm = 0.0, endKm = 3.1, targetWatts = 260, wPrimeFloorPercent = 90),
                PacingSegment(id = "b", startKm = 3.1, endKm = 7.7, targetWatts = 300, wPrimeFloorPercent = 35),
                PacingSegment(id = "c", startKm = 7.7, endKm = 11.1, targetWatts = 320)
            )
        )
        val restored = PlanFile.fromJson(PlanFile.toJson(plan(settings)))
        assertEquals(listOf(90, 35, null), restored.settings.segments.map { it.wPrimeFloorPercent })
    }

    @Test
    fun `ein Plan im alten Format bleibt lesbar`() {
        // Pläne aus v2 der App tragen formatVersion 1 und kennen keine W′-Grenzen. Sie
        // müssen weiter laufen — der Nutzer hat welche auf dem Gerät.
        val json = PlanFile.toJson(plan())
            .replace("\"formatVersion\": ${PlanFile.FORMAT_VERSION}", "\"formatVersion\": 1")
        val restored = PlanFile.fromJson(json)
        assertEquals(fullSettings.segments.size, restored.settings.segments.size)
        assertTrue(restored.settings.segments.all { it.wPrimeFloorPercent == null })
    }

    @Test
    fun `unsinnige Untergrenzen gelten als keine Vorgabe`() {
        val json = PlanFile.toJson(
            plan(
                fullSettings.copy(
                    segments = listOf(
                        PacingSegment(id = "a", startKm = 0.0, endKm = 5.0, targetWatts = 200)
                    )
                )
            )
        ).replace("\"targetWatts\": 200", "\"targetWatts\": 200,\n\"wPrimeFloorPercent\": 250")
        assertNull(PlanFile.fromJson(json).settings.segments.single().wPrimeFloorPercent)
    }

    @Test
    fun `Schnitt ab Segmentbeginn uebersteht den Round-Trip`() {
        // Das Format teilt sich die App mit dem Windows-Tool: Ein neuer Enum-Wert muss auf
        // beiden Seiten ankommen (Gegenstueck in tests/test_plan.py).
        val settings = fullSettings.copy(referenceMetric = ReferenceMetric.SEGMENT_ROLLING)
        val restored = PlanFile.fromJson(PlanFile.toJson(plan(settings)))
        assertEquals(ReferenceMetric.SEGMENT_ROLLING, restored.settings.referenceMetric)
    }

    @Test
    fun `leere Listen ueberstehen den Round-Trip`() {
        val empty = AppSettings(
            segments = emptyList(),
            nutrition = NutritionSettings(points = emptyList())
        )
        val restored = PlanFile.fromJson(PlanFile.toJson(plan(empty)))
        assertTrue(restored.settings.segments.isEmpty())
        assertTrue(restored.settings.nutrition.points.isEmpty())
    }

    @Test
    fun `Segmente kommen sortiert zurueck`() {
        val unsorted = fullSettings.copy(
            segments = listOf(
                PacingSegment(id = "b", startKm = 20.0, endKm = 30.0, targetWatts = 200),
                PacingSegment(id = "a", startKm = 0.0, endKm = 20.0, targetWatts = 190)
            )
        )
        val restored = PlanFile.fromJson(PlanFile.toJson(plan(unsorted)))
        assertEquals(listOf("a", "b"), restored.settings.segments.map { it.id })
    }

    @Test
    fun `defektes JSON wird abgelehnt`() {
        try {
            PlanFile.fromJson("das ist kein json")
            fail("Erwartet: PlanFormatException")
        } catch (e: PlanFile.PlanFormatException) {
            assertTrue(e.message!!.contains("JSON"))
        }
    }

    @Test
    fun `unbekannte Formatversion wird abgelehnt`() {
        val json = PlanFile.toJson(plan()).replace(
            "\"formatVersion\": ${PlanFile.FORMAT_VERSION}",
            "\"formatVersion\": 99"
        )
        try {
            PlanFile.fromJson(json)
            fail("Erwartet: PlanFormatException")
        } catch (e: PlanFile.PlanFormatException) {
            assertTrue(e.message!!.contains("99"))
        }
    }

    @Test
    fun `Plan ohne Namen wird abgelehnt`() {
        val json = """{"formatVersion":${PlanFile.FORMAT_VERSION},"settings":{}}"""
        try {
            PlanFile.fromJson(json)
            fail("Erwartet: PlanFormatException")
        } catch (e: PlanFile.PlanFormatException) {
            assertTrue(e.message!!.contains("Namen"))
        }
    }

    @Test
    fun `Plan ohne Einstellungen wird abgelehnt`() {
        val json = """{"formatVersion":${PlanFile.FORMAT_VERSION},"name":"X"}"""
        try {
            PlanFile.fromJson(json)
            fail("Erwartet: PlanFormatException")
        } catch (e: PlanFile.PlanFormatException) {
            assertTrue(e.message!!.contains("Einstellungen"))
        }
    }

    @Test
    fun `fehlende optionale Abschnitte fallen auf Defaults`() {
        val json = """
            {"formatVersion":${PlanFile.FORMAT_VERSION},"name":"Minimal","settings":{}}
        """.trimIndent()
        val restored = PlanFile.fromJson(json)
        val defaults = AppSettings()
        assertEquals(defaults.rollingWindowSeconds, restored.settings.rollingWindowSeconds)
        assertEquals(defaults.referenceMetric, restored.settings.referenceMetric)
        assertEquals(HydrationSettings(), restored.settings.hydration)
        assertEquals(NutritionSettings(), restored.settings.nutrition)
        // Ein fehlender Segmentabschnitt ergibt eine LEERE Liste, nicht den Beispielplan:
        // erfundene Zielwatt sehen echt aus und waeren gefaehrlich.
        assertTrue(restored.settings.segments.isEmpty())
    }

    @Test
    fun `unbekannter Enum-Wert faellt auf den Default`() {
        val json = PlanFile.toJson(plan()).replace("\"SMOOTHED_3S\"", "\"QUATSCH\"")
        val restored = PlanFile.fromJson(json)
        assertEquals(ReferenceMetric.ROLLING_POWER, restored.settings.referenceMetric)
    }

    @Test
    fun `Werte ausserhalb der Grenzen werden geklemmt`() {
        val json = PlanFile.toJson(plan()).replace(
            "\"intervalMinutes\": 12",
            "\"intervalMinutes\": 99999"
        )
        val restored = PlanFile.fromJson(json)
        assertEquals(
            HydrationSettings.MAX_INTERVAL_MINUTES,
            restored.settings.hydration.intervalMinutes
        )
    }

    @Test
    fun `Plan ohne id bekommt eine neue`() {
        val json = """
            {"formatVersion":${PlanFile.FORMAT_VERSION},"name":"Ohne Id","settings":{}}
        """.trimIndent()
        assertTrue(PlanFile.fromJson(json).id.isNotBlank())
    }
}
