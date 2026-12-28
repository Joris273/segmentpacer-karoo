package io.hammerhead.rollingpower.live

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Vergleicht die Rechnung mit der unabhängigen Python-Referenz (`referenz/rechenkern.py`).
 *
 * Die Goldwerte erzeugt `referenz/goldwerte.py`. Strecken und Leistungen sind ausgedacht. Weicht hier
 * etwas ab, ist eine der beiden Fassungen geändert worden, ohne die andere nachzuziehen.
 */
class LiveGoldwerteTest {

    private val gold = JSONObject(
        javaClass.getResource("/goldwerte_live.json")!!.readText(Charsets.UTF_8)
    )
    private val rider = gold.getJSONObject("rider").let {
        Rider(it.getDouble("cp"), it.getDouble("wPrime"), it.getDouble("riderKg"), it.getDouble("bikeKg"))
    }
    private val table = SpeedTable(rider)

    private fun JSONArray.rows(): List<JSONArray> = (0 until length()).map { getJSONArray(it) }
    private fun JSONArray.numbers(): DoubleArray = DoubleArray(length()) { getDouble(it) }

    /** Dieselbe ausgedachte Rennleistung wie in `goldwerte.py`. */
    private fun power(t: Int): Double {
        var p = 205 + 45 * sin(2 * PI * t / 1900) + 25 * sin(2 * PI * t / 140)
        if (t % 610 < 12) p += 380
        if (t % 1500 > 1430) p = 0.0
        return max(p, 0.0)
    }

    private fun course(name: String): Course = gold.getJSONObject("courses").getJSONObject(name).let {
        Course(it.getJSONArray("distance").numbers(), it.getJSONArray("elevation").numbers())
    }

    @Test
    fun `Hoehe senkt die CP wie in der Referenz`() {
        gold.getJSONArray("altitude").rows().forEach {
            assertEquals(it.getDouble(1), EnergyModel.altitudeFactor(it.getDouble(0)), 1e-8)
        }
    }

    @Test
    fun `Kohlenhydratverbrauch stimmt`() {
        gold.getJSONArray("burn").rows().forEach {
            assertEquals(it.getDouble(1), FuelPlanner.burnRate(it.getDouble(0), rider.cp, rider.riderKg), 1e-8)
        }
    }

    @Test
    fun `Tempo je Steigung und Leistung stimmt`() {
        gold.getJSONArray("speed").rows().forEach {
            assertEquals(it.getDouble(2), table.secondsPerMeter(it.getDouble(0), it.getDouble(1)), 1e-8)
        }
    }

    @Test
    fun `Ankunft vom Start weg stimmt mit und ohne Leistungsmesser`() {
        val c = course("berg")
        val arrival = ArrivalEstimator(c, table)
        val expected = gold.getJSONArray("arrivalStart").rows().associateBy { it.getInt(0) }
        var steady: Double? = null
        var x = 0.0
        for (t in 0 until 900) {
            val q = power(t) / rider.cp
            x += 0.95 / table.secondsPerMeter(q, c.grades[c.cell(x)])
            if (t >= 120) steady = steadyPower(steady, q, 1.0)
            arrival.advance(x, 1.0, steady)
            expected[t]?.let {
                assertEquals(it.getDouble(1), x, 0.01)
                assertEquals("nach $t s", it.getDouble(2), arrival.secondsLeft(x), 0.01)
                assertEquals("nach $t s", it.getDouble(3), arrival.pace(ArrivalEstimator.CLIMB), 1e-6)
            }
        }
        assertEquals(15, expected.size)
    }

    @Test
    fun `Schwung am Fuss und an der Kuppe stimmt`() {
        gold.getJSONArray("roll").rows().forEach {
            val motion = SpeedTable.Motion(it.getDouble(0))
            assertEquals(it.getDouble(4), table.roll(motion, it.getDouble(1), it.getDouble(2), it.getDouble(3)), 1e-5)
            assertEquals(it.getDouble(5), motion.speed, 1e-5)
        }
    }

    @Test
    fun `Anzeige zaehlt so ruhig herunter wie die Referenz`() {
        gold.getJSONArray("countdown").rows().forEach { run ->
            val fineBelow = run.getDouble(0)
            val from = run.getDouble(1)
            val countdown = Countdown()
            val shown = (0 until from.toInt()).map { t ->
                val seconds = max(from - 0.96 * t + 12 * sin(t / 7.0), 0.0)
                countdown.update(seconds, if (t in 100 until 130) 0.0 else 1.0, fineBelow)
            }
            val expected = run.getJSONArray(2).numbers().map { it.toInt() }
            assertEquals("ab $from s", expected, shown.filterIndexed { t, _ -> t % 3 == 0 })
        }
    }

    @Test
    fun `Zeit bis oben stimmt mit und ohne Leistungsmesser und ohne Strecke`() {
        for (name in listOf("berg", "rund")) {
            val c = course(name)
            val runs = gold.getJSONObject("courses").getJSONObject(name).getJSONArray("topTimes")
            // Der zweite Anstieg lernt vom ersten, für jede Art getrennt.
            val memories = mutableMapOf<String, ClimbMemory>()
            for (i in 0 until runs.length()) {
                val run = runs.getJSONObject(i)
                val kind = run.getString("kind")
                memories[kind] = checkTopTimes(c, run, memories[kind] ?: ClimbMemory())
            }
        }
    }

    @Test
    fun `Leistung nach Steigung verteilt sich wie in der Referenz`() {
        gold.getJSONArray("gradeShare").rows().forEach {
            assertEquals(it.getDouble(1), GradeShare.FREE.at(it.getDouble(0)), 1e-8)
            assertEquals(it.getDouble(2), GradeShare.GUIDED.at(it.getDouble(0)), 1e-8)
        }
    }

    /** Dieselbe Bergfahrt wie `bergzeit` in `goldwerte.py`: Gegenwind, ein kurzer Halt, ein GPS-Aussetzer. */
    private fun checkTopTimes(c: Course, g: JSONObject, before: ClimbMemory): ClimbMemory {
        val (foot, top) = g.getJSONArray("climb").numbers().let { it[0] to it[1] }
        val kind = g.getString("kind")
        val expected = g.getJSONArray("rows").rows().associateBy { it.getInt(0) }
        val energy = EnergyState()
        val share = if (g.getBoolean("guided")) GradeShare.GUIDED else GradeShare.FREE
        val start = before.power ?: g.getDouble("start")
        assertEquals("Startwert", g.getDouble("start"), start, 1e-9)
        val climb = c.climbs.single { abs(it.start - foot) < 1 }
        val mean = if (kind == "frei") share.at(climb.gain / climb.length) else share.meanOn(climb, c, table, start)
        assertEquals("Mittel", g.getDouble("mean"), mean, 1e-7)
        val timer = ClimbTimer(table, start, 10.0, share, mean, before)
        var work = 0.0
        var steep = 0.0
        val countdown = Countdown()
        var x = foot
        var at = foot
        var v = 10.0
        var t = 0
        var checked = 0
        while (x < top - 1) {
            val watts = power(t)
            energy.step(rider, watts, 1.0, 1.0)
            val q = energy.oxygen / rider.cp
            val grade = c.grades[c.cell(x)]
            val stands = t in 300 until 320
            val stuck = t in 400 until 425
            v = if (stands) 0.0 else v + 0.1 * (0.94 / table.secondsPerMeter(q, grade) - v)
            x += v
            t++
            val moved = if (stuck) 0.0 else x - at
            if (!stuck) at = x
            if (!stands) timer.advance(moved, 1.0, grade, if (kind == "blind") null else watts / rider.cp)
            if (!stands && kind != "blind" && grade > PaceSolver.CLIMB_GRADE) {
                work += watts / rider.cp
                steep++
            }
            val gain = c.edges[(top / c.cellLength + 0.5).toInt()] - c.edges[c.cell(at)]
            val left = if (kind == "frei") timer.secondsLeft(top - at, gain, v) else timer.secondsLeft(c, at, top, v)
            val shown = countdown.update(left, if (stands) 0.0 else 1.0, follow = !stuck)
            expected[t]?.let {
                val label = "$kind ab $foot nach $t s"
                assertEquals(label, it.getDouble(1), x, 0.01)
                assertEquals(label, it.getDouble(2), timer.expected, 1e-5)
                assertEquals(label, it.getDouble(3), timer.state().real, 1e-3)
                assertEquals(label, it.getDouble(4), timer.state().model, 0.01)
                assertEquals(label, it.getDouble(5), timer.pace, 1e-5)
                assertEquals(label, it.getDouble(6), left, 0.05)
                assertEquals(label, it.getInt(7), shown)
                checked++
            }
        }
        assertEquals(expected.size, checked)
        val after = before.with(work, steep, timer.state())
        val learned = listOf(after.work, after.seconds, after.real, after.model, after.blindReal, after.blindModel)
        g.getJSONArray("after").numbers().zip(learned).forEach { (gold, own) -> assertEquals("$kind ab $foot, gelernt", gold, own, 0.01) }
        return after
    }

    @Test
    fun `Reserve und Ermuedung ueber zweieinhalb Stunden stimmen`() {
        val expected = gold.getJSONArray("energy").rows().associateBy { it.getInt(0) }
        val state = EnergyState()
        for (t in 0 until 9000) {
            val over = state.step(rider, power(t), 1.0, EnergyModel.altitudeFactor(200 + t / 6.0))
            expected[t]?.let {
                assertEquals("schnell bei $t", it.getDouble(1), state.fast, 0.01)
                assertEquals("langsam bei $t", it.getDouble(2), state.slow, 0.01)
                assertEquals("Sauerstoff bei $t", it.getDouble(3), state.oxygen, 0.001)
                assertEquals("Ermuedung bei $t", it.getDouble(4), state.fatigue, 1e-6)
                assertEquals("Reserve bei $t", it.getDouble(5), state.reserve(rider), 1e-6)
                assertEquals("Ueberzug bei $t", it.getDouble(6), over, 0.01)
            }
        }
    }

    @Test
    fun `Leere Reserve wird gemeldet statt negativ`() {
        val state = EnergyState()
        gold.getJSONArray("overdraft").numbers().forEach { expected ->
            assertEquals(expected, state.step(rider, 420.0, 5.0, 1.0), 0.01)
        }
        assertEquals(0.0, state.reserve(rider), 1e-9)
    }

    @Test
    fun `Raster, Steigung, Anstiege und Streckentyp stimmen`() {
        for (name in listOf("berg", "rund")) {
            val g = gold.getJSONObject("courses").getJSONObject(name)
            val c = course(name)
            assertEquals(g.getInt("cells"), c.cells)
            assertEquals(g.getDouble("cellLength"), c.cellLength, 1e-6)
            assertEquals(g.getBoolean("hillClimb"), c.isHillClimb)
            val every = max(1, c.cells / 12)
            g.getJSONArray("edges").numbers().forEachIndexed { i, h -> assertEquals(h, c.edges[i * every], 1e-4) }
            g.getJSONArray("grades").numbers().forEachIndexed { i, s -> assertEquals(s, c.grades[i * every], 1e-7) }
            val climbs = g.getJSONArray("climbs").rows()
            assertEquals(climbs.size, c.climbs.size)
            climbs.zip(c.climbs).forEach { (e, a) ->
                assertEquals(e.getDouble(0), a.start, 0.01)
                assertEquals(e.getDouble(1), a.end, 0.01)
                assertEquals(e.getDouble(2), a.gain, 0.001)
            }
        }
    }

    @Test
    fun `Vorgabe im Zeitfahren stimmt auf ein Zehntel Watt`() {
        for (name in listOf("berg", "rund")) {
            val c = course(name)
            val solver = PaceSolver(c, table, rider)
            val plans = gold.getJSONObject("courses").getJSONObject(name).getJSONArray("plans")
            for (i in 0 until plans.length()) {
                val g = plans.getJSONObject(i)
                val s = g.getJSONArray("state").numbers()
                val pace = g.getJSONArray("pace").numbers()
                val x = g.getDouble("x")
                val plan = solver.timeTrial(EnergyState(s[0], s[1], s[2], s[3]), x, pace[0], pace[1])
                val label = "$name bei $x"
                assertEquals(label, g.getDouble("watts"), plan.watts, 0.05)
                assertEquals(label, g.getDouble("seconds"), plan.seconds, 0.5)
                assertEquals(label, g.getDouble("target"), solver.targetAt(plan, x), 0.1)
                assertEquals(label, g.getDouble("target2"), solver.targetAt(plan, x + 700), 0.1)
                assertEquals(label, g.getDouble("cap"), PaceSolver.timeTrialCap(240.0, plan.watts, plan.seconds), 1e-3)
                g.getJSONArray("levels").numbers().forEachIndexed { k, q ->
                    assertEquals("$label, Stufe $k", q, plan.levels[20 + 5 * k], 1e-3)
                }
            }
        }
    }

    @Test
    fun `Obergrenze am Anstieg stimmt`() {
        for (name in listOf("berg", "rund")) {
            val c = course(name)
            val solver = PaceSolver(c, table, rider)
            val limits = gold.getJSONObject("courses").getJSONObject(name).getJSONArray("limits").rows()
            limits.zip(c.climbs).forEach { (g, climb) ->
                val limit = solver.climbLimit(EnergyState(1500.0, 3000.0, 200.0, 0.5), climb.start, climb.end, 0.93)
                assertEquals(g.getDouble(0), limit.watts, 0.05)
                assertEquals(g.getDouble(1), limit.seconds, 0.5)
            }
        }
    }

    @Test
    fun `Ankunft und alle Verpflegungsmeldungen stimmen auf die Sekunde`() {
        val c = course("rund")
        val runs = gold.getJSONArray("fuel")
        for (run in 0 until runs.length()) {
            val g = runs.getJSONObject(run)
            val s = g.getJSONArray("supply")
            val supply = FuelSupply(
                bottles = s.getInt(0), bottleMl = s.getDouble(1), bottleCarbs = s.getDouble(2),
                gels = s.getInt(3), gelCarbs = s.getDouble(4), caffeineGels = s.getInt(5), maxCarbsPerHour = s.getDouble(6)
            )
            assertEquals(g.getInt("sips"), supply.sips)
            assertEquals(g.getInt("perBottle"), supply.portionsPerBottle)
            val known = g.getBoolean("known")
            val arrival = ArrivalEstimator(c, table, 0.95)
            val fuel = FuelPlanner(supply, rider.cp, rider.riderKg)
            val energy = EnergyState()
            val states = g.getJSONArray("state").rows().associateBy { it.getInt(0) }
            val events = mutableListOf<Pair<Int, String>>()
            var x = 0.0
            var t = 0
            while (x < c.length - 5 && t < 20_000) {
                val i = c.cell(x)
                val altitude = EnergyModel.altitudeFactor(c.middles[i])
                energy.step(rider, power(t), 1.0, altitude)
                val v = min(0.93 / table.secondsPerMeter(energy.oxygen / rider.cp, c.grades[i]), 20.0)
                x += v
                t++
                arrival.advance(x, 1.0, energy.oxygen / rider.cp)
                val next = c.climbs.firstOrNull { it.start > x }
                val ahead = (c.cell(x)..c.cell(x + 200)).map { c.grades[it] }
                fuel.tick(
                    dt = 1.0,
                    watts = energy.oxygen,
                    left = if (known) arrival.secondsLeft(x) else null,
                    good = energy.oxygen < 0.95 * energy.cp(rider, altitude) &&
                        ahead.max() < 0.05 && ahead.min() > -0.04 && v < 14,
                    danger = v > 14 || ahead.min() < -0.05,
                    climbIn = next?.let { (it.start - x) / v },
                    climbSeconds = next?.let { it.gain / 0.28 } ?: 0.0
                )?.let { e ->
                    val name = if (e.gel) (if (e.caffeine) "CAFFEINE" else "GEL") + (if (e.drink) "+DRINK" else "") else "DRINK"
                    events += t to name
                }
                states[t]?.let {
                    assertEquals("Lauf $run, Ort bei $t", it.getDouble(1), x, 0.05)
                    assertEquals("Lauf $run, Restzeit bei $t", it.getDouble(2), arrival.secondsLeft(x), 0.05)
                    assertEquals(it.getDouble(3), arrival.pace(ArrivalEstimator.REST), 1e-4)
                    assertEquals(it.getDouble(4), arrival.pace(ArrivalEstimator.CLIMB), 1e-4)
                    assertEquals("Lauf $run, Trinkkonto bei $t", it.getDouble(5), fuel.drinkMl, 0.01)
                    if (it.isNull(6)) assertNull(fuel.gelGrams) else assertEquals(it.getDouble(6), fuel.gelGrams!!, 0.01)
                    assertEquals("Lauf $run, Verbrauch bei $t", it.getDouble(7), fuel.burned, 0.01)
                }
            }
            val expected = g.getJSONArray("events").rows().map { it.getInt(0) to it.getString(1) }
            assertEquals("Lauf $run", expected, events)
            val end = g.getJSONArray("end")
            assertEquals(end.getInt(0), t)
            assertEquals(end.getDouble(1), fuel.eaten, 0.01)
            assertEquals(end.getDouble(2), fuel.drunkMl, 0.01)
            assertEquals(end.getInt(3), fuel.portions)
            assertEquals(end.getInt(4), fuel.gels)
            assertEquals(end.getInt(5), fuel.caffeineGels)
        }
    }

    @Test
    fun `Mindest-CP einer Fahrt stimmt`() {
        val watts = FloatArray(1440) { (power(it * 5) * 1.12).toFloat() }
        val altitude = FloatArray(1440) { 1f }
        assertEquals(gold.getDouble("minimumCp"), MinimumCp.of(rider, watts, altitude, watts.size, 5.0), 0.05)
    }
}
