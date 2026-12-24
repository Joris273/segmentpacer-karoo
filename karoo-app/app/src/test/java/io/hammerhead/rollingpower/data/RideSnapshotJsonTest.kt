package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.live.ArrivalEstimator
import io.hammerhead.rollingpower.live.FuelPlanner
import io.hammerhead.rollingpower.live.LiveCoach
import io.hammerhead.rollingpower.pacing.NutritionScheduler
import io.hammerhead.rollingpower.pacing.RideSnapshot
import io.hammerhead.rollingpower.pacing.RouteProgressTracker
import io.hammerhead.rollingpower.pacing.SegmentResolver
import io.hammerhead.rollingpower.pacing.WPrimeAlarm
import io.hammerhead.rollingpower.pacing.WPrimeBalance
import org.json.JSONObject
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
        wPrimeAlarm = WPrimeAlarm.State("s2", 30),
        live = LiveCoach.State(
            fast = 1_234.5,
            slow = 2_345.6,
            oxygen = 245.75,
            fatigue = 0.875,
            fuel = FuelPlanner.State(
                portions = 5,
                gels = 2,
                caffeineGels = 1,
                drinkMl = 120.5,
                gelGrams = 14.25,
                burned = 210.5,
                seconds = 4_321.0,
                eaten = 75.0,
                drunkMl = 562.5,
                lastHour = listOf(1_800.0 to 15.0, 3_600.5 to 30.0)
            ),
            arrival = ArrivalEstimator.State(listOf(900.0, 1_200.5), listOf(910.0, 1_150.0), listOf(880.0, 1_100.0), 31_250.0),
            courseLength = 98_765.4,
            startWatts = 243.2,
            announced = listOf(17_800, 51_800),
            started = true,
            finale = false,
            finished = false,
            reserveLow = true
        )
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
    fun `Live-Stand ohne Verpflegung und ohne Strecke`() {
        val ohne = voll.copy(
            live = voll.live!!.copy(fuel = null, arrival = null, courseLength = null, startWatts = null, announced = emptyList())
        )
        assertEquals(ohne, RideSnapshotJson.fromJson(RideSnapshotJson.toJson(ohne)))
        val ohneGel = voll.copy(live = voll.live!!.copy(fuel = voll.live!!.fuel!!.copy(gelGrams = null, lastHour = emptyList())))
        assertEquals(ohneGel, RideSnapshotJson.fromJson(RideSnapshotJson.toJson(ohneGel)))
    }

    @Test
    fun `Unlesbares gilt als kein Stand`() {
        val json = RideSnapshotJson.toJson(voll)
        assertNull(RideSnapshotJson.fromJson(""))
        assertNull(RideSnapshotJson.fromJson("kein JSON"))
        assertNull("abgeschnitten", RideSnapshotJson.fromJson(json.dropLast(20)))
        val version = JSONObject(json).getInt("v")
        assertNull("andere Version", RideSnapshotJson.fromJson(JSONObject(json).put("v", version + 1).toString()))
        assertNull("unbekannter Eintrag", RideSnapshotJson.fromJson(json.replace("REPORTED", "GEGESSEN")))
    }
}
