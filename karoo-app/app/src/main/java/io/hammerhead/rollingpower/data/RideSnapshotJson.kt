package io.hammerhead.rollingpower.data

import io.hammerhead.rollingpower.live.ArrivalEstimator
import io.hammerhead.rollingpower.live.ClimbGuide
import io.hammerhead.rollingpower.live.ClimbMemory
import io.hammerhead.rollingpower.live.ClimbTimer
import io.hammerhead.rollingpower.live.FuelPlanner
import io.hammerhead.rollingpower.live.GradeShare
import io.hammerhead.rollingpower.live.LiveCoach
import io.hammerhead.rollingpower.pacing.NutritionScheduler
import io.hammerhead.rollingpower.pacing.RideSnapshot
import io.hammerhead.rollingpower.pacing.RouteProgressTracker
import io.hammerhead.rollingpower.pacing.SegmentResolver
import io.hammerhead.rollingpower.pacing.WPrimeAlarm
import io.hammerhead.rollingpower.pacing.WPrimeBalance
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fahrt-Sicherung als JSON. Rein gerätelokal — anders als beim Planformat liest das niemand sonst,
 * und ein unlesbarer Stand gilt einfach als keiner.
 */
object RideSnapshotJson {

    /** Bei jeder Änderung erhöhen: Ein Stand mit unbekannter Nummer wird verworfen. */
    private const val VERSION = 3

    /** So alt darf ein Stand sein. Seit 2 (App 2.0) kam nur das Bergfeld dazu, und das darf fehlen. */
    private const val OLDEST = 2

    fun toJson(s: RideSnapshot): String = JSONObject().apply {
        put("v", VERSION)
        put("savedAt", s.savedAtWallMillis)
        put("rideTime", s.rideTimeSeconds)
        put("rideMeters", s.rideMeters)
        put("bridged", s.bridgedMeters)
        putOpt("rideStart", s.rideStartWallMillis)
        put("ended", s.ended)
        s.wPrime?.let { w ->
            put(
                "wPrime",
                JSONObject()
                    .put("joule", w.joule)
                    .put("capacity", w.capacityJoule)
                    .put("subCpWs", w.subCpWattSeconds)
                    .put("subCpS", w.subCpSeconds)
            )
        }
        put(
            "route",
            JSONObject()
                .putOpt("km", s.route.routeKm)
                .put("atRide", s.route.atRideMeters)
                .putOpt("length", s.route.routeDistanceMeters)
                .putOpt("name", s.route.routeName)
                .put("startRide", s.route.routeStartRideMeters)
                .put("offRoute", s.route.offRouteRideMeters)
        )
        put(
            "nutrition",
            JSONObject()
                .put(
                    "records",
                    JSONArray().apply {
                        s.nutrition.records.forEach { (id, r) ->
                            put(
                                JSONObject()
                                    .put("id", id)
                                    .put("outcome", r.outcome.name)
                                    .putOpt("atRide", r.atRideMeters)
                                    .put("reopened", r.reopened)
                            )
                        }
                    }
                )
                .put("known", JSONArray().apply { s.nutrition.knownIds.forEach { put(it) } })
                .putOpt("lastKm", s.nutrition.lastKm)
        )
        putOpt("hydrationIndex", s.hydrationIndex)
        put("hydrationInterval", s.hydrationIntervalMinutes)
        s.segmentPin?.let { put("pin", JSONObject().put("id", it.pinnedId).put("km", it.pinKm)) }
        put(
            "wPrimeAlarm",
            JSONObject()
                .putOpt("segment", s.wPrimeAlarm.segmentId)
                .putOpt("nextLevel", s.wPrimeAlarm.nextLevelPercent)
        )
        s.live?.let { put("live", liveToJson(it)) }
    }.toString()

    private fun liveToJson(s: LiveCoach.State): JSONObject = JSONObject().apply {
        put("fast", s.fast)
        put("slow", s.slow)
        put("oxygen", s.oxygen)
        put("fatigue", s.fatigue)
        s.fuel?.let { f ->
            put(
                "fuel",
                JSONObject()
                    .put("portions", f.portions)
                    .put("gels", f.gels)
                    .put("caffeine", f.caffeineGels)
                    .put("drinkMl", f.drinkMl)
                    .putOpt("gelGrams", f.gelGrams)
                    .put("burned", f.burned)
                    .put("seconds", f.seconds)
                    .put("eaten", f.eaten)
                    .put("drunkMl", f.drunkMl)
                    .put("hour", JSONArray().apply { f.lastHour.forEach { (t, g) -> put(JSONArray().put(t).put(g)) } })
            )
        }
        s.arrival?.let { a ->
            put(
                "arrival",
                JSONObject()
                    .put("real", JSONArray(a.real))
                    .put("model", JSONArray(a.model))
                    .put("power", JSONArray(a.byPower))
                    .put("at", a.at)
            )
        }
        putOpt("course", s.courseLength)
        putOpt("startWatts", s.startWatts)
        put("announced", JSONArray(s.announced))
        put("started", s.started)
        put("finale", s.finale)
        put("finished", s.finished)
        put("reserveLow", s.reserveLow)
        s.climb?.let { put("climb", climbToJson(it)) }
    }

    private fun climbToJson(s: ClimbGuide.State): JSONObject = JSONObject().apply {
        putOpt("start", s.climbStart)
        s.timer?.let { t ->
            put(
                "timer",
                JSONObject()
                    .put("share", t.share.name)
                    .put("work", t.work)
                    .put("weight", t.weight)
                    .put("real", t.real)
                    .put("model", t.model)
                    .put("waiting", t.waiting)
                    .put("speed", t.speed)
                    .putOpt("power", t.power)
            )
        }
        put("work", s.work)
        put("seconds", s.seconds)
        put(
            "memory",
            JSONObject()
                .put("work", s.memory.work)
                .put("seconds", s.memory.seconds)
                .put("real", s.memory.real)
                .put("model", s.memory.model)
                .put("blindReal", s.memory.blindReal)
                .put("blindModel", s.memory.blindModel)
        )
    }

    private fun climbFromJson(o: JSONObject) = ClimbGuide.State(
        climbStart = o.doubleOrNull("start"),
        timer = o.optJSONObject("timer")?.let { t ->
            ClimbTimer.State(
                share = GradeShare.valueOf(t.getString("share")),
                work = t.getDouble("work"),
                weight = t.getDouble("weight"),
                real = t.getDouble("real"),
                model = t.getDouble("model"),
                waiting = t.getDouble("waiting"),
                speed = t.getDouble("speed"),
                power = t.doubleOrNull("power")
            )
        },
        work = o.getDouble("work"),
        seconds = o.getDouble("seconds"),
        memory = o.getJSONObject("memory").let { m ->
            ClimbMemory(
                work = m.getDouble("work"),
                seconds = m.getDouble("seconds"),
                real = m.getDouble("real"),
                model = m.getDouble("model"),
                blindReal = m.getDouble("blindReal"),
                blindModel = m.getDouble("blindModel")
            )
        }
    )

    private fun liveFromJson(o: JSONObject) = LiveCoach.State(
        fast = o.getDouble("fast"),
        slow = o.getDouble("slow"),
        oxygen = o.getDouble("oxygen"),
        fatigue = o.getDouble("fatigue"),
        fuel = o.optJSONObject("fuel")?.let { f ->
            FuelPlanner.State(
                portions = f.getInt("portions"),
                gels = f.getInt("gels"),
                caffeineGels = f.getInt("caffeine"),
                drinkMl = f.getDouble("drinkMl"),
                gelGrams = f.doubleOrNull("gelGrams"),
                burned = f.getDouble("burned"),
                seconds = f.getDouble("seconds"),
                eaten = f.getDouble("eaten"),
                drunkMl = f.getDouble("drunkMl"),
                lastHour = f.getJSONArray("hour").let { hour ->
                    (0 until hour.length()).map { hour.getJSONArray(it) }.map { it.getDouble(0) to it.getDouble(1) }
                }
            )
        },
        arrival = o.optJSONObject("arrival")?.let { a ->
            ArrivalEstimator.State(
                real = a.getJSONArray("real").doubles(),
                model = a.getJSONArray("model").doubles(),
                byPower = a.getJSONArray("power").doubles(),
                at = a.getDouble("at")
            )
        },
        courseLength = o.doubleOrNull("course"),
        startWatts = o.doubleOrNull("startWatts"),
        announced = o.getJSONArray("announced").let { a -> (0 until a.length()).map { a.getInt(it) } },
        started = o.getBoolean("started"),
        finale = o.getBoolean("finale"),
        finished = o.getBoolean("finished"),
        reserveLow = o.getBoolean("reserveLow"),
        climb = o.optJSONObject("climb")?.let { climbFromJson(it) }
    )

    /** `null`, wenn der Text kein vollständiger Stand ist, den diese App versteht. */
    fun fromJson(text: String): RideSnapshot? = runCatching {
        val o = JSONObject(text)
        if (o.optInt("v", 0) !in OLDEST..VERSION) return null
        val route = o.getJSONObject("route")
        val nutrition = o.getJSONObject("nutrition")
        val alarm = o.getJSONObject("wPrimeAlarm")
        RideSnapshot(
            savedAtWallMillis = o.getLong("savedAt"),
            rideTimeSeconds = o.getLong("rideTime"),
            rideMeters = o.getDouble("rideMeters"),
            bridgedMeters = o.getDouble("bridged"),
            rideStartWallMillis = o.longOrNull("rideStart"),
            ended = o.optBoolean("ended", false),
            wPrime = o.optJSONObject("wPrime")?.let { w ->
                WPrimeBalance.State(
                    joule = w.getDouble("joule"),
                    capacityJoule = w.getDouble("capacity"),
                    subCpWattSeconds = w.optDouble("subCpWs", 0.0),
                    subCpSeconds = w.optDouble("subCpS", 0.0)
                )
            },
            route = RouteProgressTracker.State(
                routeKm = route.doubleOrNull("km"),
                atRideMeters = route.getDouble("atRide"),
                routeDistanceMeters = route.doubleOrNull("length"),
                routeName = route.stringOrNull("name"),
                routeStartRideMeters = route.getDouble("startRide"),
                offRouteRideMeters = route.getDouble("offRoute")
            ),
            nutrition = NutritionScheduler.State(
                records = nutrition.getJSONArray("records").objects().associate { r ->
                    r.getString("id") to NutritionScheduler.Record(
                        outcome = NutritionScheduler.Outcome.valueOf(r.getString("outcome")),
                        atRideMeters = r.doubleOrNull("atRide"),
                        reopened = r.optBoolean("reopened", false)
                    )
                },
                knownIds = nutrition.getJSONArray("known").let { known ->
                    (0 until known.length()).mapTo(HashSet()) { known.getString(it) }
                },
                lastKm = nutrition.doubleOrNull("lastKm")
            ),
            hydrationIndex = o.longOrNull("hydrationIndex"),
            hydrationIntervalMinutes = o.getInt("hydrationInterval"),
            segmentPin = o.optJSONObject("pin")?.let {
                SegmentResolver.State(pinnedId = it.getString("id"), pinKm = it.getDouble("km"))
            },
            wPrimeAlarm = WPrimeAlarm.State(
                segmentId = alarm.stringOrNull("segment"),
                nextLevelPercent = if (alarm.isNull("nextLevel")) null else alarm.getInt("nextLevel")
            ),
            live = o.optJSONObject("live")?.let { liveFromJson(it) }
        )
    }.getOrNull()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.doubles(): List<Double> = (0 until length()).map { getDouble(it) }

    private fun JSONObject.doubleOrNull(key: String): Double? = if (isNull(key)) null else getDouble(key)
    private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)
    private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
}
