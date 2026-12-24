package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.pacing.NutritionScheduler
import io.hammerhead.rollingpower.pacing.RideSnapshot
import io.hammerhead.rollingpower.pacing.RouteProgressTracker
import io.hammerhead.rollingpower.pacing.SegmentResolver
import io.hammerhead.rollingpower.pacing.WPrimeAlarm
import io.hammerhead.rollingpower.pacing.WPrimeBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RideSnapshotJsonTest {

    private val voll = RideSnapshot(
        savedAtWallMillis = 1_790_000_123_456L,
        rideTimeSeconds = 14_321L,
        rideMeters = 123_456.7,
        bridgedMeters = 780.5,
        rideStartWallMillis = 1_789_985_000_000L,
        ended = true,
        wPrime = WPrimeBalance.State(-1_234.5, 20_000.0, 987_654.3, 4_321.0),
        route = RouteProgressTracker.State(
            routeKm = 98.765,
            atRideMeters = 100_000.0,
            routeDistanceMeters = 143_210.0,
            routeName = "Ötztaler „quer“ \"x\"",
            routeStartRideMeters = 1_200.0,
            offRouteRideMeters = 34.5
        ),
        nutrition = NutritionScheduler.State(
            records = mapOf(
                "g1" to NutritionScheduler.Record(NutritionScheduler.Outcome.REPORTED, 20_000.0),
                "g2" to NutritionScheduler.Record(NutritionScheduler.Outcome.SKIPPED, null, reopened = true),
                "g3" to NutritionScheduler.Record(NutritionScheduler.Outcome.SILENT, 0.0)
            ),
            knownIds = setOf("g1", "g2", "g3", "g4"),
            lastKm = 98.7
        ),
        hydrationIndex = 15L,
        hydrationIntervalMinutes = 15,
        segmentPin = SegmentResolver.State("s3", 45.6),
        wPrimeAlarm = WPrimeAlarm.State("s2", 30)
    )

    private val leer = RideSnapshot(
        savedAtWallMillis = 1L,
        rideTimeSeconds = 0L,
        rideMeters = 0.0,
        rideStartWallMillis = null,
        wPrime = null,
        route = RouteProgressTracker.State(null, 0.0, null, null, 0.0, 0.0),
        nutrition = NutritionScheduler.State(emptyMap(), emptySet(), null),
        hydrationIndex = null,
        hydrationIntervalMinutes = 15,
        segmentPin = null,
        wPrimeAlarm = WPrimeAlarm.State(null, null)
    )

    @Test
    fun `alle Werte ueberstehen Sichern und Laden`() {
        assertEquals(voll, RideSnapshotJson.fromJson(RideSnapshotJson.toJson(voll)))
    }

    @Test
    fun `fehlende Werte bleiben fehlend`() {
        assertEquals(leer, RideSnapshotJson.fromJson(RideSnapshotJson.toJson(leer)))
    }

    @Test
    fun `Unlesbares gilt als kein Stand`() {
        val json = RideSnapshotJson.toJson(voll)
        assertNull(RideSnapshotJson.fromJson(""))
        assertNull(RideSnapshotJson.fromJson("kein JSON"))
        assertNull("abgeschnitten", RideSnapshotJson.fromJson(json.dropLast(20)))
        assertNull("andere Version", RideSnapshotJson.fromJson(json.replace("\"v\":1", "\"v\":2")))
        assertNull("unbekannter Eintrag", RideSnapshotJson.fromJson(json.replace("REPORTED", "GEGESSEN")))
    }
}
