package io.hammerhead.rollingpower.pacing

import io.hammerhead.rollingpower.model.AppSettings
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.DistanceBasis
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.HydrationSettings
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.model.NutritionSettings
import io.hammerhead.rollingpower.model.PacingSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Spielt ab, was ein Karoo 3 auf einer Umleitung und in einem Tunnel tatsächlich gemeldet hat.
 *
 * Gedacht als Gegengewicht zu den ausgedachten Fällen: Dort kam weder die Neuberechnung mit 4,6 km
 * Rückweg vor noch ein Tacho, der ohne GPS stehen bleibt.
 */
class KarooAufzeichnungTest {

    private class Zeile(
        val millis: Long,
        val tacho: Double,
        val rest: Double?,
        val rueckweg: Double?,
        val gps: Boolean,
        val wahrKm: Double
    )

    private class Tick(val wahrKm: Double, val gps: Boolean, val out: PacingEngine.TickOutput)

    private val zeilen: List<Zeile> =
        javaClass.getResourceAsStream("/karoo_umleitung_tunnel.csv")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { text ->
                val f = text.split(";")
                Zeile(
                    millis = 1_000_000L + (f[0].toDouble() * 1000).toLong(),
                    tacho = f[1].toDouble(),
                    rest = f[2].toDoubleOrNull(),
                    rueckweg = f[3].toDoubleOrNull(),
                    gps = f[4] == "1",
                    wahrKm = f[5].toDouble() / 1000.0
                )
            }

    private val settings = AppSettings(
        rollingWindowSeconds = 30,
        distanceBasis = DistanceBasis.ROUTE_DISTANCE,
        segments = listOf(
            PacingSegment(id = "a", startKm = 0.0, endKm = 4.0, targetWatts = 250),
            PacingSegment(id = "b", startKm = 4.0, endKm = 8.6, targetWatts = 220)
        ),
        hydration = HydrationSettings(enabled = false),
        nutrition = NutritionSettings(
            enabled = true,
            alertSeconds = 8,
            soundEnabled = false,
            points = listOf(
                NutritionPoint(id = "umleitung", atKm = 3.0, type = GelType.CAFFEINE),
                NutritionPoint(id = "tunnel", atKm = 5.3, type = GelType.NORMAL)
            )
        )
    )

    /** @param sensor ob ein Tempo-Sensor da ist — ohne ihn kennt der Karoo im Tunnel kein Tempo. */
    private fun spieleAb(sensor: Boolean): List<Tick> {
        val engine = PacingEngine()
        engine.prepareForRideStart()
        return zeilen.map { z ->
            engine.onPowerSample(230.0, alive = true, atMillis = z.millis)
            engine.onSmoothed3sSample(230.0, alive = true, atMillis = z.millis)
            val out = engine.tick(
                PacingEngine.TickInput(
                    nowMillis = z.millis,
                    settings = settings,
                    athlete = AthleteSettings(),
                    rideActive = true,
                    ridePaused = false,
                    autoPaused = false,
                    nav = NavSnapshot(
                        navigatingRoute = true,
                        routeDistanceMeters = 8_601.15,
                        rejoinDistanceMeters = z.rueckweg,
                        distanceToDestinationMeters = z.rest
                    ),
                    rideDistanceMeters = z.tacho,
                    distanceReceived = true,
                    speedMetersPerSecond = if (z.gps || sensor) 15.0 else null
                )
            )
            Tick(z.wahrKm, z.gps, out)
        }
    }

    @Test
    fun `der Kilometer laeuft auf Umleitung und im Tunnel nie zurueck`() {
        for (sensor in listOf(true, false)) {
            var vorher = 0.0
            for (tick in spieleAb(sensor)) {
                val p = tick.out.progress
                if (p.source != ProgressSource.ROUTE) {
                    assertTrue("bei ${tick.wahrKm} km: ${p.km} nach $vorher", p.km >= vorher)
                }
                vorher = p.km
            }
        }
    }

    @Test
    fun `der Kilometer bleibt immer in der Naehe der wirklichen Position`() {
        for (sensor in listOf(true, false)) {
            for (tick in spieleAb(sensor).drop(3)) {
                val abweichung = abs(tick.out.progress.km - tick.wahrKm)
                // Bis 300 m wird bewusst gehalten, dazu kommen Verzug und Geometrie.
                assertTrue(
                    "Sensor=$sensor, bei ${tick.wahrKm} km: ${tick.out.progress.km} km",
                    abweichung <= 0.36
                )
            }
        }
    }

    @Test
    fun `im Tunnel laeuft der Kilometer ohne Halten mit`() {
        for (sensor in listOf(true, false)) {
            val imTunnel = spieleAb(sensor).filter { !it.gps }
            assertTrue(imTunnel.size > 30)
            for (tick in imTunnel) {
                // Fünf Sekunden bis zur Erkennung sind bei 54 km/h 75 m, dazu die Geometrie.
                assertEquals("Sensor=$sensor", tick.wahrKm, tick.out.progress.km, 0.12)
            }
        }
    }

    @Test
    fun `Gels auf der Umleitung und mitten im Tunnel kommen an der richtigen Stelle`() {
        for (sensor in listOf(true, false)) {
            val gels = spieleAb(sensor).mapNotNull { tick ->
                (tick.out.dueAlert as? PacingEngine.AlertEvent.Nutrition)
                    ?.takeIf { !it.repeat }
                    ?.let { Triple(it.trigger.point.id, tick.wahrKm, tick.gps) }
            }
            assertEquals("Sensor=$sensor", listOf("umleitung", "tunnel"), gels.map { it.first })
            assertEquals(3.0, gels[0].second, 0.05)
            assertEquals(5.3, gels[1].second, 0.10)
            assertTrue("mitten im Tunnel, nicht erst dahinter", !gels[1].third)
        }
    }

    @Test
    fun `nach Umleitung und Tunnel gilt wieder die Route`() {
        val ende = spieleAb(sensor = false).last()
        assertEquals(ProgressSource.ROUTE, ende.out.progress.source)
        assertEquals(ende.wahrKm, ende.out.progress.km, 0.05)
    }
}