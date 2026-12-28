package io.hammerhead.rollingpower.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** Das Bergfeld auf ganzen Fahrten: Gilt der richtige Berg, und stimmt die Zeit? */
class ClimbGuideTest {

    /** Merkt sich je Sekunde Ort und Anzeige. Nach der Fahrt steht fest, wie lange es wirklich gedauert hat. */
    private class Mitschrift(val f: Testfahrt) {
        val orte = mutableListOf<Double>()
        val sicht = mutableListOf<ClimbView>()

        fun bis(ziel: Double, leistung: (LiveOutput) -> Double) = f.bis(ziel) { o ->
            orte += f.meters
            sicht += o.climb!!
            leistung(o)
        }

        fun sekunde(ort: Double): Int = orte.indexOfFirst { it >= ort }

        /** Angesagte und wirkliche Sekunden bis [ziel], abgelesen bei [ort]. */
        fun zeiten(ort: Double, ziel: Double): Pair<Int, Int> = sekunde(ort).let { sicht[it].seconds!! to sekunde(ziel) - it }
    }

    private fun assertZeit(wo: String, zeiten: Pair<Int, Int>, anteil: Double) {
        val (angesagt, wirklich) = zeiten
        assertTrue("$wo: $angesagt statt $wirklich s", abs(angesagt - wirklich) <= max(anteil * wirklich, 8.0) + if (angesagt > 595) 36 else 0)
    }

    private fun amBerg(berg: Double, sonst: Double): (LiveOutput) -> Double =
        { if (it.climb!!.kind == ClimbView.Kind.TO_TOP) berg else sonst }

    /** Rennen über zwei Berge bis ins Ziel. */
    private val rennen by lazy {
        Mitschrift(Testfahrt(Teststrecken.runde())).also { m ->
            m.bis(m.f.course.length - 5, amBerg(berg = 215.0, sonst = 170.0))
        }
    }

    @Test
    fun `Erst bis zum Berg, dann bis oben, nach dem letzten bis ins Ziel`() {
        val folge = rennen.sicht.map { Triple(it.kind, it.number, it.count) }.zipWithNext().filter { (a, b) -> a != b }.map { it.second }
        assertEquals(Triple(ClimbView.Kind.TO_CLIMB, 1, 2), rennen.sicht.first().let { Triple(it.kind, it.number, it.count) })
        assertEquals(
            listOf(
                Triple(ClimbView.Kind.TO_TOP, 1, 2),
                Triple(ClimbView.Kind.TO_CLIMB, 2, 2),
                Triple(ClimbView.Kind.TO_TOP, 2, 2),
                Triple(ClimbView.Kind.TO_FINISH, null, 0),
                Triple(ClimbView.Kind.FINISHED, null, 0)
            ),
            folge
        )
        assertNull(rennen.sicht.last().seconds)
    }

    @Test
    fun `Die angesagten Zeiten treffen ein`() {
        val (erster, zweiter) = rennen.f.course.climbs
        assertZeit("5 km vor dem ersten Berg", rennen.zeiten(erster.start - 5_000, erster.start), 0.10)
        assertZeit("1 km vor dem ersten Berg", rennen.zeiten(erster.start - 1_000, erster.start), 0.08)
        assertZeit("am Fuß", rennen.zeiten(erster.start + 5, erster.end), 0.08)
        assertZeit("halbe Höhe", rennen.zeiten((erster.start + erster.end) / 2, erster.end), 0.03)
        assertZeit("500 m vor oben", rennen.zeiten(erster.end - 500, erster.end), 0.04)
        assertZeit("zwischen den Bergen", rennen.zeiten(zweiter.start - 10_000, zweiter.start), 0.10)
        assertZeit("Fuß des zweiten", rennen.zeiten(zweiter.start + 5, zweiter.end), 0.04)
        assertZeit("10 km vor dem Ziel", rennen.zeiten(62_000.0, 71_990.0), 0.10)
    }

    @Test
    fun `Strecke, Hoehenmeter und Steigung passen zum Berg`() {
        val erster = rennen.f.course.climbs.first()
        val davor = rennen.sicht[rennen.sekunde(erster.start - 2_000)]
        assertEquals(2_000.0, davor.meters!!, 15.0)
        assertEquals(erster.length, davor.length!!, 1e-6)
        assertEquals(erster.gain / erster.length, davor.grade!!, 1e-9)
        assertNull("die Höhenmeter zählen erst am Berg", davor.gain)

        val i = rennen.sekunde(erster.start + 3_000)
        val oben = rennen.sicht[i]
        assertEquals(erster.end - rennen.orte[i], oben.meters!!, 1e-6)
        assertEquals(rennen.f.course.heightAt(erster.end) - rennen.f.course.heightAt(rennen.orte[i]), oben.gain!!, 1e-6)
        assertEquals(oben.gain!! / oben.meters!!, oben.grade!!, 1e-9)
        assertTrue(rennen.sicht.filter { it.kind == ClimbView.Kind.TO_TOP }.all { it.gain!! >= 0 && it.meters!! > 0 })
    }

    @Test
    fun `Der Schnitt am ersten Berg ist der Startwert am zweiten`() {
        val f = Mitschrift(Testfahrt(Teststrecken.runde())).also { it.f.festerPlan = true }
        val (erster, zweiter) = f.f.course.climbs
        f.bis(zweiter.start + 100, amBerg(berg = 175.0, sonst = 150.0))
        assertEquals("beim ersten Berg gilt die Annahme", ClimbTimer.START_Q, f.sicht[f.sekunde(erster.start + 5)].expected!!, 0.005)
        assertEquals(175 / 250.0, f.sicht[f.sekunde(zweiter.start + 5)].expected!!, 0.005)
    }

    @Test
    fun `Fuer den naechsten Berg zaehlen nur die steilen Stuecke`() {
        val f = Testfahrt(Teststrecken.mitFlachstueck())
        f.festerPlan = true
        val berg = f.course.climbs.single()
        f.bis(berg.end - 5) { if (f.course.grades[f.course.cell(f.meters)] > 0.025) 220.0 else 90.0 }
        assertEquals(ClimbView.Kind.TO_TOP, f.out.climb!!.kind)
        assertEquals(220 / 250.0, f.coach.state().climb!!.let { it.work / it.seconds }, 0.005)
    }

    @Test
    fun `Die Eichung vom ersten Berg gilt am zweiten weiter`() {
        // Einmal mit Leistungsmesser, einmal fällt er zwischen den Bergen aus, einmal war nie einer da.
        for ((erst, dann) in listOf(true to true, true to false, false to false)) {
            val f = Testfahrt(Teststrecken.runde(), tempo = 0.85)
            f.festerPlan = true
            val (erster, zweiter) = f.course.climbs
            while (f.meters < erster.end - 10) f.sekunde(if (f.out.climb!!.kind == ClimbView.Kind.TO_TOP) 215.0 else 170.0, signal = erst)
            val oben = f.out.climb!!
            assertTrue("sonst sagt der Test nichts: ${oben.pace}", oben.pace!! > 1.09)
            while (f.meters < zweiter.start) f.sekunde(170.0, signal = dann)
            val fuss = f.out.climb!!
            assertEquals(2, fuss.number)
            assertEquals("Messer $erst, dann $dann", oben.pace!!, fuss.pace!!, 0.005)
            assertEquals(if (erst) 215 / 250.0 else ClimbTimer.START_Q, fuss.expected!!, 0.005)
            repeat(20) { f.sekunde(215.0, signal = dann) }
            // Ohne Leistungsmesser lernt sie schneller um, auch am flachen Fuß.
            assertEquals("springt danach nicht", oben.pace!!, f.out.climb!!.pace!!, if (dann) 0.01 else 0.03)
        }
    }

    @Test
    fun `Von einer anderen Strasse lernt die Eichung nichts`() {
        // Doppelt so schnell, wie es mit dieser Leistung hier hinaufginge.
        val f = Testfahrt(Teststrecken.runde(), tempo = 2.2)
        f.festerPlan = true
        val (erster, zweiter) = f.course.climbs
        f.bis(erster.end - 10) { 215.0 }
        assertTrue("${f.out.climb!!.pace}", f.out.climb!!.pace!! < 0.75)
        f.bis(zweiter.start) { 170.0 }
        assertEquals(2 to 1.0, f.out.climb!!.let { it.number to it.pace!! })
        assertEquals("die Leistung schon", 215 / 250.0, f.out.climb!!.expected!!, 0.005)
    }

    @Test
    fun `Eine neue Fahrt lernt nichts von der alten`() {
        val f = Testfahrt(Teststrecken.runde(), tempo = 0.85)
        f.festerPlan = true
        val zweiter = f.course.climbs[1]
        f.bis(zweiter.start + 1_500) { 215.0 }
        assertTrue("sonst sagt der Test nichts: ${f.out.climb}", f.out.climb!!.pace!! > 1.09 && f.out.climb!!.expected!! > 0.85)
        f.coach.reset()
        assertEquals(ClimbMemory(), f.coach.state().climb!!.memory)
        f.meters = zweiter.start + 600
        f.sekunde(ClimbTimer.START_Q * f.rider.cp)
        assertEquals(ClimbTimer.START_Q, f.out.climb!!.expected!!, 0.002)
        assertEquals(1.0, f.out.climb!!.pace!!, 0.002)
    }

    @Test
    fun `Nach Vorgabe verteilt sich die Leistung gleichmaessiger`() {
        fun Testfahrt.art() = coach.state().climb!!.timer!!.share
        val f = Testfahrt(Teststrecken.berg())
        f.festerPlan = true
        f.bis(200.0) { 220.0 }
        assertEquals("ohne Vorgabe nach Gefühl", GradeShare.FREE, f.art())
        f.planWatts = 200.0
        f.sekunde(220.0)
        assertEquals("mitten im Berg bleibt es dabei", GradeShare.FREE, f.art())

        // Am Gerät ist die Vorgabe manchmal erst einen Moment nach dem Start da, und sie kann genau 80 % der CP sein.
        val g = Testfahrt(Teststrecken.berg())
        g.festerPlan = true
        repeat(5) { g.sekunde(200.0) }
        g.planWatts = 200.0
        g.sekunde(200.0)
        assertEquals(GradeShare.GUIDED, g.art())
        g.bis(3_000.0) { 200.0 }
        val vorher = g.out.climb!!
        val stand = g.coach.state()
        g.coach = LiveCoach().apply { restore(stand, 40.0, g.rider) }
        g.planWatts = null
        g.sekunde(200.0)
        assertEquals("nach dem Neustart fehlt sie noch, die Verteilung bleibt", GradeShare.GUIDED, g.art())
        assertEquals(vorher.estimate!!, g.out.climb!!.estimate!!, 10.0)
    }

    @Test
    fun `Im Bergzeitfahren beginnt die Zeit bei der Vorgabe`() {
        val m = Mitschrift(Testfahrt(Teststrecken.berg()))
        val davor = m.f.out.climb!!
        assertEquals(ClimbView.Kind.TO_TOP, davor.kind)
        assertEquals(1 to 1, davor.number to davor.count)
        assertEquals(m.f.out.targetWatts!! / 250.0, davor.expected!!, 1e-9)

        // Wer die Vorgabe hält, sieht in beiden Feldern dieselbe Zeit.
        m.bis(5_000.0) { it.targetWatts!!.toDouble() }
        val oben = m.f.course.climbs.single().end
        assertEquals(m.f.out.secondsLeft!!, m.f.out.climb!!.estimate!! + (m.f.course.length - oben) / 4.5, 0.03 * m.f.out.secondsLeft!!)

        // Wer darunter bleibt, liest im Bergfeld die längere ab.
        m.bis(7_000.0) { 0.80 * it.targetWatts!! }
        assertTrue("${m.f.out.climb!!.estimate} gegen ${m.f.out.secondsLeft} s", m.f.out.climb!!.estimate!! > 1.06 * m.f.out.secondsLeft!!)
    }

    @Test
    fun `Mit festem Plan laeuft nur das Bergfeld mit`() {
        val f = Testfahrt(Teststrecken.runde())
        f.festerPlan = true
        f.planWatts = 205.0
        val m = Mitschrift(f)
        m.bis(24_000.0, amBerg(berg = 205.0, sonst = 170.0))
        assertEquals(LiveOutput.Status.NO_ROUTE, f.out.status)
        assertNull(f.out.targetWatts)
        assertNull(f.out.secondsLeft)
        assertTrue(f.events.isEmpty())
        val erster = f.course.climbs.first()
        assertEquals("Startwert ist die Vorgabe des Plans", 205 / 250.0, m.sicht[m.sekunde(erster.start + 5)].expected!!, 0.002)
        assertEquals(ClimbView.Kind.TO_TOP, f.out.climb!!.kind)
        assertNotNull("die Reserve läuft weiter", f.out.reservePercent)
    }

    @Test
    fun `In Pause und Stand bleibt die Zahl stehen`() {
        // Von Hand pausiert, kann das Rad auch weiterrollen.
        for ((pausiert, tempo) in listOf(true to 0.0, true to 6.0, false to 0.0)) {
            val f = Testfahrt(Teststrecken.berg())
            f.bis(4_000.0) { 230.0 }
            val vorher = f.out.climb!!
            repeat(600) { f.melde(0.0, pausiert = pausiert, speed = tempo) }
            assertEquals("pausiert: $pausiert, Tempo $tempo", vorher.seconds, f.out.climb!!.seconds)
            assertEquals(vorher.pace!!, f.out.climb!!.pace!!, 1e-9)
            if (pausiert) assertEquals(vorher.expected!!, f.out.climb!!.expected!!, 1e-9)
            f.bis(4_500.0) { 230.0 }
            assertEquals("der Halt zählt nicht mit", vorher.pace!!, f.out.climb!!.pace!!, 0.01)
        }
    }

    @Test
    fun `Neustart mitten im Berg zeigt gleich wieder dieselbe Zeit`() {
        val f = Testfahrt(Teststrecken.runde())
        val erster = f.course.climbs.first()
        f.bis(erster.start + 4_000, amBerg(berg = 235.0, sonst = 170.0))
        val vorher = f.out.climb!!
        val stand = f.coach.state()

        f.coach = LiveCoach().apply { restore(stand, 40.0, f.rider) }
        f.sekunde(235.0)
        assertEquals(vorher.number, f.out.climb!!.number)
        assertEquals(vorher.seconds!!.toDouble(), f.out.climb!!.seconds!!.toDouble(), 5.0 + if (vorher.fine) 0 else 60)
        assertEquals(vorher.expected!!, f.out.climb!!.expected!!, 0.002)
        assertEquals(vorher.pace!!, f.out.climb!!.pace!!, 0.002)

        // Auch was der Berg lehrt, geht nicht verloren, und es zählt nur einmal.
        val zweiter = f.course.climbs[1]
        assertEquals("erst am Ende", ClimbMemory(), f.coach.state().climb!!.memory)
        val bisher = stand.climb!!.seconds
        var danach = 0
        f.bis(erster.end + 100) { o ->
            if (f.course.grades[f.course.cell(f.meters)] > 0.025 && f.meters < erster.end) danach++
            if (o.climb!!.kind == ClimbView.Kind.TO_TOP) 235.0 else 170.0
        }
        val oben = f.coach.state()
        assertEquals(bisher + danach, oben.climb!!.memory.seconds, 5.0)
        f.coach = LiveCoach().apply { restore(oben, 40.0, f.rider) }
        assertEquals("solange kein Berg kommt, bleibt der Stand", oben.climb, f.coach.state().climb)
        f.festerPlan = true
        f.bis(zweiter.start + 20) { 170.0 }
        assertEquals(235 / 250.0, f.out.climb!!.expected!!, 0.02)
    }

    @Test
    fun `Neustart zwischen Sicherung am Berg und naechstem Berg`() {
        val f = Testfahrt(Teststrecken.runde(), tempo = 0.9)
        f.festerPlan = true
        val (erster, zweiter) = f.course.climbs
        f.bis(erster.start + 4_000) { if (it.climb!!.kind == ClimbView.Kind.TO_TOP) 225.0 else 170.0 }
        val vorher = f.out.climb!!
        assertTrue("sonst sagt der Test nichts: ${vorher.pace}", vorher.pace!! > 1.04)
        val stand = f.coach.state()
        // Der Karoo war aus, bis der nächste Berg schon begonnen hat.
        f.meters = zweiter.start + 50
        f.coach = LiveCoach().apply { restore(stand, 3_000.0, f.rider) }
        f.sekunde(170.0)
        assertEquals(2, f.out.climb!!.number)
        assertEquals("der Schnitt vom ersten zählt noch", 225 / 250.0, f.out.climb!!.expected!!, 0.02)
        assertEquals("die Eichung auch", vorher.pace!!, f.out.climb!!.pace!!, 0.005)
    }

    @Test
    fun `Sprung auf der Route gilt sofort, ohne die Eichung zu verfaelschen`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(3_000.0) { 230.0 }
        val vorher = f.out.climb!!
        f.meters = 4_500.0
        f.sekunde(230.0)
        val nachher = f.out.climb!!
        assertEquals(nachher.estimate!!, nachher.seconds!!.toDouble(), if (nachher.fine) 5.0 else 36.0)
        assertTrue("${vorher.seconds} -> ${nachher.seconds} s", nachher.seconds!! < vorher.seconds!! - 240)
        repeat(5) { f.sekunde(230.0) }
        assertEquals(vorher.pace!!, f.out.climb!!.pace!!, 0.005)
    }

    @Test
    fun `Kurzer GPS-Aussetzer laesst die Uhr weiterlaufen`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(8_000.0) { 230.0 }
        val vorher = f.out.climb!!
        assertTrue("nur in Schritten von 5 s sieht man es genau: ${vorher.seconds} s", vorher.fine)
        val ort = f.meters
        repeat(25) { f.melde(230.0, ort = ort, speed = 4.2) }
        assertEquals("zählt mit der Uhr", vorher.seconds!! - 25.0, f.out.climb!!.seconds!!.toDouble(), 5.0)
        f.meters = ort + 25 * 4.2
        repeat(10) { f.sekunde(230.0) }
        assertEquals("die Eichung bleibt", vorher.pace!!, f.out.climb!!.pace!!, 0.01)
        assertEquals(f.out.climb!!.estimate!!, f.out.climb!!.seconds!!.toDouble(), 8.0)
    }

    @Test
    fun `Fehlt die Position eine Weile, geht der Berg danach weiter`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(4_000.0) { 200.0 }
        val vorher = f.out.climb!!
        repeat(20) { f.melde(200.0, ort = null, speed = 4.0) }
        assertEquals(ClimbView.Kind.NO_POSITION, f.out.climb!!.kind)
        f.meters += 80
        repeat(3) { f.sekunde(200.0) }
        assertEquals("die eigene Leistung zählt weiter", vorher.expected!!, f.out.climb!!.expected!!, 0.003)
        assertEquals("die Eichung auch", vorher.pace!!, f.out.climb!!.pace!!, 0.003)
    }

    @Test
    fun `Die zweite Auffahrt beginnt bei der Vorgabe und mit der Eichung der ersten`() {
        for (wo in listOf(0.0, 3_000.0)) {
            val f = Testfahrt(Teststrecken.berg(), tempo = 0.9)
            f.festerPlan = true
            f.planWatts = 225.0
            f.bis(f.course.climbs.single().end - 60) { 180.0 }
            val oben = f.out.climb!!.pace!!
            assertTrue("sonst sagt der Test nichts: $oben", oben > 1.06)
            f.bis(f.course.length - 5) { 180.0 }
            assertEquals(ClimbView.Kind.FINISHED, f.out.climb!!.kind)
            f.meters = wo
            f.sekunde(225.0)
            assertEquals("ab $wo m", 225 / 250.0, f.out.climb!!.expected!!, 0.005)
            assertEquals("ab $wo m", oben, f.out.climb!!.pace!!, 0.005)
        }
    }

    @Test
    fun `Kommt die neue Vorgabe erst nach dem Losfahren, gilt sie trotzdem als Startwert`() {
        // Am Gerät rechnet ein eigener Thread, das Ergebnis ist einen Takt später da.
        val wartet = ArrayDeque<() -> Unit>()
        val f = Testfahrt(Teststrecken.berg(), coach = LiveCoach { wartet += it })
        fun sekunde(watts: Double) {
            while (wartet.isNotEmpty()) wartet.removeFirst()()
            f.sekunde(watts)
        }
        while (f.meters < f.course.length - 60) sekunde(f.out.targetWatts?.toDouble() ?: 240.0)
        val amEnde = f.out.targetWatts!!
        while (f.meters < f.course.length - 5) sekunde(300.0)
        assertEquals(ClimbView.Kind.FINISHED, f.out.climb!!.kind)

        f.meters = 0.0
        repeat(4) { sekunde(200.0) }
        val jetzt = f.out.targetWatts!!
        assertTrue("oben $amEnde W, unten $jetzt W", amEnde > jetzt + 15)
        assertEquals(jetzt / 250.0, f.out.climb!!.expected!!, 0.02)
        assertEquals(f.out.climb!!.estimate!!, f.out.climb!!.seconds!!.toDouble(), 36.0)
    }

    /** Rollt mit 36 km/h die Strecke zurück, ohne zu treten. Die Ortung zittert dabei ab und zu. */
    private fun Testfahrt.rolleZurueck(ziel: Double) {
        var s = 0
        while (meters > ziel) {
            meters = max(meters - 10, ziel)
            val zittern = if (++s % 7 == 0) 12.0 else 0.0
            melde(0.0, ort = meters + zittern, speed = 10.0)
        }
    }

    @Test
    fun `Zurueckrollen zaehlt nicht, danach geht der Berg mit demselben Schnitt weiter`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(5_000.0) { 215.0 }
        val vorher = f.out.climb!!
        f.rolleZurueck(3_000.0)
        val unten = f.out.climb!!
        assertEquals("die Zahl gilt für den Weg ab hier", unten.estimate!!, unten.seconds!!.toDouble(), 0.06 * unten.estimate!!)
        assertTrue("${vorher.seconds} -> ${unten.seconds} s", unten.seconds!! > vorher.seconds!! + 300)
        val ab = f.seconds
        f.bis(3_100.0) { 215.0 }
        assertEquals(vorher.expected!!, f.out.climb!!.expected!!, 0.005)
        assertEquals(vorher.pace!!, f.out.climb!!.pace!!, 0.004)
        assertTrue("${f.seconds - ab} s", f.seconds - ab in 20..60)
    }

    @Test
    fun `Wieder am Fuss beginnt eine neue Auffahrt`() {
        // Eingefahren auf der Strecke, dann zurückgerollt oder neu eingerastet. Am Gerät erkennt der Karoo die Route
        // nach dem Start erst ein Stück weiter oben wieder.
        for ((gerollt, wo) in listOf(true to 0.0, false to 0.0, true to 400.0, false to 400.0)) {
            val f = Testfahrt(Teststrecken.berg(), tempo = 0.85)
            f.festerPlan = true
            f.planWatts = 225.0
            f.bis(1_500.0) { 130.0 }
            assertTrue(f.out.climb!!.expected!! < 0.7)
            assertTrue("sonst sagt der Test nichts: ${f.out.climb!!.pace}", f.out.climb!!.pace!! > 1.05)
            if (gerollt) f.rolleZurueck(wo) else f.meters = wo
            repeat(3) { f.sekunde(225.0) }
            assertEquals("gerollt: $gerollt, ab $wo m", 225 / 250.0, f.out.climb!!.expected!!, 0.01)
            assertEquals("gerollt: $gerollt, ab $wo m", 1.0, f.out.climb!!.pace!!, 0.01)
            assertEquals("Einfahren lehrt nichts", ClimbMemory(), f.coach.state().climb!!.memory)
        }
    }

    @Test
    fun `Oben umgekehrt und die Strecke hinunter gerollt, gilt unten die Vorgabe von jetzt`() {
        val f = Testfahrt(Teststrecken.berg())
        f.festerPlan = true
        f.planWatts = 225.0
        // Die Route ist oben neu geladen: Die Position läuft auf ihr rückwärts.
        f.meters = 9_500.0
        f.melde(0.0, speed = 10.0)
        f.rolleZurueck(0.0)
        f.planWatts = 240.0
        // Vor der Startlinie steht die Position fest, auch wenn das Rad rollt.
        repeat(90) { f.melde(120.0, ort = 0.0, speed = 6.0) }
        repeat(3) { f.sekunde(240.0) }
        assertEquals(240 / 250.0, f.out.climb!!.expected!!, 0.005)
        assertEquals(1.0, f.out.climb!!.pace!!, 0.01)
    }

    @Test
    fun `Vor dem ersten Meter bleibt die Zahl ruhig`() {
        val f = Testfahrt(Teststrecken.runde(), rider = Rider(cp = 500.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0))
        f.festerPlan = true
        f.planWatts = 500.0
        f.meters = f.course.climbs[1].start + 1
        // Die Position steht am Fuß fest, während das Tempo springt. Mit Schwung wäre es jedes Mal eine andere Zeit.
        val zahlen = (1..30).map { s -> f.melde(500.0, speed = if (s % 2 == 0) 3.0 else 9.0).climb!!.also { assertTrue(it.fine) }.seconds!! }
        assertTrue("$zahlen", zahlen.zipWithNext().count { (a, b) -> a != b } <= 2)
        // Der neue Startwert kommt trotzdem an.
        f.planWatts = 460.0
        repeat(30) { f.melde(460.0, speed = 6.0) }
        assertEquals(460 / 500.0, f.out.climb!!.expected!!, 0.002)
        // Die Uhr läuft weiter und zieht die Zahl rund 10 s unter die Rechnung.
        assertEquals(f.out.climb!!.estimate!!, f.out.climb!!.seconds!!.toDouble(), 13.0)
    }

    private val alt = Rider(cp = 250.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0)
    private val neueProfile = listOf(alt.copy(cp = 300.0), alt.copy(cp = 200.0), alt.copy(riderKg = 90.0), alt.copy(cp = 320.0, riderKg = 62.0))

    /** Dieselbe Fahrt zweimal: Einmal wechselt das Profil unterwegs, einmal gilt das neue von Anfang an. */
    private fun assertAlsHaetteEsImmerGegolten(wo: String, neu: Rider, fahrt: (anfangs: Rider, wechsel: Testfahrt.() -> Unit) -> Testfahrt) {
        val fahrten = listOf(fahrt(alt) { rider = neu }, fahrt(neu) {})
        val (gewechselt, immer) = fahrten.map { it.out.climb!! }
        val text = "$wo, CP ${neu.cp}, ${neu.riderKg} kg: $gewechselt statt $immer"
        assertEquals(text, ClimbView.Kind.TO_TOP, gewechselt.kind)
        assertEquals("Watt $text", immer.expected!! * neu.cp, gewechselt.expected!! * neu.cp, 2.0)
        assertEquals("Eichung $text", immer.pace!!, gewechselt.pace!!, 0.01)
        assertEquals("Rechnung $text", immer.estimate!!, gewechselt.estimate!!, 0.012 * immer.estimate!!)
        assertEquals("Anzeige $text", gewechselt.estimate!!, gewechselt.seconds!!.toDouble(), 36.0)
        val (a, b) = fahrten.map { it.coach.state().climb!! }
        assertEquals("Verteilung $text", b.timer?.share, a.timer?.share)
        assertEquals("Schnitt an diesem Berg $text", b.work / b.seconds * neu.cp, a.work / a.seconds * neu.cp, 2.0)
        assertEquals("Schnitt der Berge davor $text", (b.memory.power ?: 0.0) * neu.cp, (a.memory.power ?: 0.0) * neu.cp, 2.0)
    }

    @Test
    fun `Ein neues Profil mitten im Berg rechnet weiter, als haette es von Anfang an gegolten`() {
        val strecke = Teststrecken.berg()
        val oben = strecke.climbs.single().end
        for (neu in neueProfile) {
            for (art in listOf("fester Plan", "Zeitfahren", "ohne Route", "Route fehlt gerade")) {
                assertAlsHaetteEsImmerGegolten(art, neu) { anfangs, wechsel ->
                    val f = Testfahrt(strecke, rider = anfangs, wahr = alt, tempo = 0.9)
                    f.festerPlan = art != "Zeitfahren"
                    fun fahre(sekunden: Int) = repeat(sekunden) {
                        f.karooBerg = FreeClimb(oben - f.meters, strecke.heightAt(oben) - strecke.heightAt(f.meters))
                        f.sekunde(215.0)
                    }
                    f.ohneRoute = art == "ohne Route"
                    fahre(1_200)
                    if (art == "Route fehlt gerade") f.ohneRoute = true
                    fahre(3)
                    f.wechsel()
                    fahre(3)
                    if (art == "Route fehlt gerade") f.ohneRoute = false
                    fahre(1)
                    f
                }
            }
        }
    }

    @Test
    fun `Ein neues Profil aendert nichts an dem, was ein Berg fuer den naechsten lehrt`() {
        val strecke = Teststrecken.runde()
        val (erster, zweiter) = strecke.climbs
        for (neu in neueProfile) {
            for (wo in listOf(erster.start + 4_000, erster.end + 2_000, zweiter.start + 1_000)) {
                assertAlsHaetteEsImmerGegolten("Wechsel bei $wo m", neu) { anfangs, wechsel ->
                    val f = Testfahrt(strecke, rider = anfangs, wahr = alt, tempo = 0.9)
                    f.festerPlan = true
                    f.planWatts = 215.0
                    f.bis(wo, amBerg(berg = 215.0, sonst = 170.0))
                    f.wechsel()
                    f.bis(zweiter.start + 1_050, amBerg(berg = 215.0, sonst = 170.0))
                    f
                }
            }
        }
    }

    @Test
    fun `Neue CP auf den ersten Metern, dann gilt die neue Vorgabe`() {
        val f = Testfahrt(Teststrecken.berg())
        f.festerPlan = true
        f.planWatts = 225.0
        repeat(10) { f.sekunde(225.0) }
        f.rider = f.rider.copy(cp = 300.0)
        f.planWatts = 270.0
        repeat(2) { f.sekunde(225.0) }
        assertEquals(270.0, f.out.climb!!.expected!! * 300, 3.0)
    }

    @Test
    fun `Vorschau zeigt immer die neueste Rechnung`() {
        val f = Testfahrt(Teststrecken.berg())
        f.festerPlan = true
        val zeiten = listOf(200.0, 260.0).map { watt ->
            f.planWatts = watt
            f.melde(null, faehrt = false)
            assertEquals("Vorgabe $watt W", watt / 250, f.out.climb!!.expected!!, 1e-9)
            f.out.climb!!.seconds!!
        }
        assertTrue("$zeiten", zeiten[1] < 0.85 * zeiten[0])

        // Auch auf der Anfahrt: Bis zum ersten Berg dauert es mit weniger CP länger.
        val rennen = Testfahrt(Teststrecken.runde())
        rennen.angesetzt = false
        repeat(60) { rennen.melde(150.0, ort = 0.0, speed = 8.0) }
        rennen.rider = rennen.rider.copy(cp = 170.0)
        rennen.melde(150.0, ort = 0.0, speed = 8.0)
        val neu = rennen.out.climb!!
        assertEquals(ClimbView.Kind.TO_CLIMB, neu.kind)
        assertEquals(neu.estimate!!, neu.seconds!!.toDouble(), 36.0)
    }

    @Test
    fun `Springt die Position am Fuss, bleibt es ein Anstieg`() {
        val f = Testfahrt(Teststrecken.runde())
        f.festerPlan = true
        val fuss = f.course.climbs.first().start
        f.bis(fuss + 3) { 170.0 }
        assertEquals(ClimbView.Kind.TO_TOP, f.out.climb!!.kind)
        var ort = f.meters
        val arten = (1..60).map { s ->
            ort += 1.5
            f.melde(215.0, ort = ort + if (s % 2 == 0) -25.0 else 0.0, speed = 5.0).climb!!.kind
        }
        assertEquals(setOf(ClimbView.Kind.TO_TOP), arten.toSet())
        // Wer wirklich umkehrt, steht wieder davor.
        assertEquals(ClimbView.Kind.TO_CLIMB, f.melde(100.0, ort = fuss - 60, speed = 5.0).climb!!.kind)
    }

    @Test
    fun `Auf der Anfahrt zur Strecke zaehlt noch nichts`() {
        val f = Testfahrt(Teststrecken.berg())
        f.angesetzt = false
        val vorschau = f.out.climb!!
        repeat(900) { f.melde(150.0, ort = 0.0, speed = 8.0) }
        assertEquals("die Vorschau bleibt", vorschau.seconds!!.toDouble(), f.out.climb!!.seconds!!.toDouble(), 60.0)
        assertEquals(1.0, f.out.climb!!.pace!!, 1e-9)
        f.angesetzt = true
        f.bis(600.0) { 235.0 }
        assertTrue("${f.out.climb}", f.out.climb!!.pace!! in 0.97..1.03)
    }

    // ------------------------------------------------------------------
    // Ohne Route
    // ------------------------------------------------------------------

    /** Der Karoo erkennt die Anstiege von [Testfahrt.course] selbst, die App kennt die Strecke nicht. */
    private fun ohneRoute(strecke: Course, bis: Double, leistung: (LiveOutput) -> Double): Mitschrift {
        val f = Testfahrt(strecke)
        f.ohneRoute = true
        f.melde(null, faehrt = false)
        return Mitschrift(f).also { m ->
            m.bis(bis) { o ->
                val berg = strecke.climbs.firstOrNull { f.meters >= it.start && f.meters < it.end - 5 }
                f.karooBerg = berg?.let { FreeClimb(it.end - f.meters, strecke.heightAt(it.end) - strecke.heightAt(f.meters)) }
                leistung(o)
            }
        }
    }

    @Test
    fun `Ohne Route genuegen Strecke und Hoehenmeter des Karoo`() {
        val strecke = Teststrecken.runde()
        val m = ohneRoute(strecke, strecke.length - 100, amBerg(berg = 210.0, sonst = 160.0))
        val (erster, zweiter) = strecke.climbs
        val arten = m.sicht.map { it.kind }.zipWithNext().filter { (a, b) -> a != b }.map { it.second }
        assertEquals(listOf(ClimbView.Kind.TO_TOP, ClimbView.Kind.NO_ROUTE, ClimbView.Kind.TO_TOP, ClimbView.Kind.NO_ROUTE), arten)
        assertZeit("frei, am Fuß", m.zeiten(erster.start + 20, erster.end), 0.08)
        assertZeit("frei, halbe Höhe", m.zeiten((erster.start + erster.end) / 2, erster.end), 0.03)
        assertZeit("frei, Fuß des zweiten", m.zeiten(zweiter.start + 20, zweiter.end), 0.04)
        val oben = m.sicht[m.sekunde(erster.start + 2_000)]
        assertNull(oben.number)
        assertEquals(0, oben.count)
        assertEquals("der Schnitt vom ersten Berg", 210 / 250.0, m.sicht[m.sekunde(zweiter.start + 20)].expected!!, 0.01)
    }

    @Test
    fun `Ohne Route meint der Startwert den Schnitt auf genau diesem Berg`() {
        for (steigung in listOf(0.035, 0.07, 0.12)) {
            val f = Testfahrt(Teststrecken.flach())
            f.ohneRoute = true
            val zeit = 2_000 * SpeedTable(f.rider).secondsPerMeter(ClimbTimer.START_Q, steigung)
            f.karooBerg = FreeClimb(2_000.0, 2_000 * steigung)
            f.melde(null, speed = 2_000 / zeit)
            assertEquals("Steigung $steigung", zeit, f.out.climb!!.estimate!!, 0.005 * zeit)
        }
    }

    @Test
    fun `Rollen im Flachstueck zaehlt auch ohne Route nicht als Leistung am Berg`() {
        val strecke = Teststrecken.mitFlachstueck()
        val m = ohneRoute(strecke, 5_800.0) { if (strecke.grades[strecke.cell(it.climb!!.meters?.let { r -> strecke.climbs.single().end - r } ?: 0.0)] > 0.025) 220.0 else 90.0 }
        val vor = m.sicht[m.sekunde(4_900.0)]
        val nach = m.sicht[m.sekunde(5_690.0)]
        assertEquals(ClimbView.Kind.TO_TOP, nach.kind)
        assertEquals(vor.expected!!, nach.expected!!, 0.06)
    }

    @Test
    fun `Folgt ohne Pause der naechste Anstieg, gilt sofort dessen Zeit`() {
        val f = Testfahrt(Teststrecken.flach())
        f.ohneRoute = true
        f.karooBerg = FreeClimb(1_000.0, 70.0)
        f.melde(225.0, speed = 4.0)
        repeat(240) { s ->
            f.karooBerg = FreeClimb(1_000.0 - 4 * (s + 1), 70.0 - 0.28 * (s + 1))
            f.melde(225.0, speed = 4.0)
        }
        val erster = f.out.climb!!
        assertTrue("${erster.seconds} s", erster.seconds!! in 5..20)
        assertTrue("sonst sagt der Test nichts: ${erster.pace}", erster.pace!! < 0.98)
        f.karooBerg = FreeClimb(2_000.0, 160.0)
        f.melde(225.0, speed = 4.0)
        val zweiter = f.out.climb!!
        assertTrue("sofort die neue Zeit: ${zweiter.seconds} s", zweiter.seconds!! > 420)
        assertEquals("ab dem Schnitt des ersten", 0.9, zweiter.expected!!, 0.005)
        assertEquals("und mit dessen Eichung", erster.pace!!, zweiter.pace!!, 0.005)
    }

    @Test
    fun `Eine geladene Strecke geht dem Anstieg des Karoo vor`() {
        val f = Testfahrt(Teststrecken.runde())
        f.karooBerg = FreeClimb(700.0, 40.0)
        f.sekunde(200.0)
        assertEquals(ClimbView.Kind.TO_CLIMB, f.out.climb!!.kind)
        assertEquals(f.course.climbs.first().start - f.meters, f.out.climb!!.meters!!, 1e-6)
        // Hinter der Ziellinie geht der Berg für den Karoo oft noch ein Stück weiter.
        assertEquals(ClimbView.Kind.FINISHED, f.melde(200.0, ort = f.course.length - 1).climb!!.kind)
    }

    @Test
    fun `Meldet der Karoo die Route mitten im Berg neu, gehen Schnitt und Eichung weiter`() {
        val offen = mutableListOf<() -> Unit>()
        var sofort = true
        val f = Testfahrt(Teststrecken.berg(), coach = LiveCoach(worker = { if (sofort) it() else offen += it }), tempo = 0.9)
        f.bis(4_000.0) { 200.0 }
        val vorher = f.out.climb!!
        assertTrue("sonst sagt der Test nichts: ${vorher.pace}", vorher.pace!! > 1.04)

        // Zuerst fehlt die Strecke ganz, dann ist sie noch nicht gerechnet. So lange gilt der Anstieg des Karoo.
        val neu = Teststrecken.berg()
        val oben = neu.climbs.single().end
        sofort = false
        for (strecke in listOf(null, null, neu, neu)) {
            f.meters += 3.5
            f.karooBerg = FreeClimb(oben - f.meters, neu.heightAt(oben) - neu.heightAt(f.meters))
            val sicht = f.melde(200.0, strecke = strecke, speed = 3.5).climb!!
            assertEquals(ClimbView.Kind.TO_TOP to null, sicht.kind to sicht.number)
        }
        sofort = true
        offen.forEach { it() }
        f.melde(200.0, strecke = neu, speed = 3.5)
        assertEquals(1, f.out.climb!!.number)
        assertEquals(vorher.expected!!, f.out.climb!!.expected!!, 0.003)
        assertEquals(vorher.pace, f.out.climb!!.pace!!, 0.003)
        assertEquals("der Schnitt für den nächsten Berg auch", 0.8, f.coach.state().climb!!.let { it.work / it.seconds }, 0.003)
    }

    @Test
    fun `Kommt nach dem Neustart der Anstieg des Karoo vor der Route, geht der Berg trotzdem weiter`() {
        val f = Testfahrt(Teststrecken.runde(), tempo = 0.9)
        f.festerPlan = true
        val erster = f.course.climbs.first()
        f.bis(erster.start + 4_000, amBerg(berg = 225.0, sonst = 170.0))
        val vorher = f.out.climb!!
        assertTrue("sonst sagt der Test nichts: ${vorher.pace}", vorher.pace!! > 1.04)
        val stand = f.coach.state()

        f.coach = LiveCoach().apply { restore(stand, 40.0, f.rider) }
        f.ohneRoute = true
        repeat(90) { s ->
            f.karooBerg = FreeClimb(erster.end - f.meters, f.course.heightAt(erster.end) - f.course.heightAt(f.meters))
            f.sekunde(180.0)
            if (s == 0) assertEquals("bis dahin gilt der eigene Schnitt", 225 / 250.0, f.out.climb!!.expected!!, 0.02)
        }
        assertNull("gerechnet wird mit dem Karoo", f.out.climb!!.number)
        assertEquals("gesichert bleibt der Berg der Route", stand.climb, f.coach.state().climb)

        f.ohneRoute = false
        f.sekunde(225.0)
        assertEquals(1, f.out.climb!!.number)
        assertEquals(vorher.expected!!, f.out.climb!!.expected!!, 0.003)
        assertEquals(vorher.pace, f.out.climb!!.pace!!, 0.003)
    }

    @Test
    fun `Neustart ohne Route beginnt beim eigenen Schnitt`() {
        val f = Testfahrt(Teststrecken.flach())
        f.ohneRoute = true
        fun berg(sekunden: Int, watts: Double) = repeat(sekunden) { s ->
            f.karooBerg = FreeClimb(3_000.0 - 4 * s, 210.0 - 0.28 * s)
            f.melde(watts, speed = 4.0)
        }
        fun neustart() {
            val stand = f.coach.state()
            f.coach = LiveCoach().apply { restore(stand, 40.0, f.rider) }
        }
        berg(300, 230.0)
        neustart()
        berg(1, 230.0)
        assertEquals("der Schnitt von vorhin", 0.92, f.out.climb!!.expected!!, 0.005)
        berg(100, 180.0)
        assertEquals("gesichert wird der neue Anstieg", 100.0, f.coach.state().climb!!.seconds, 2.0)

        // Eine halbe Minute am nächsten Berg sagt noch nichts: Dann zählen die davor, jeder nach seiner Dauer.
        berg(30, 100.0)
        neustart()
        berg(1, 100.0)
        assertEquals((300 * 0.92 + 100 * 0.72) / 400, f.out.climb!!.expected!!, 0.005)
    }

    @Test
    fun `Profil hin und zurueck, ohne Route kommt die Zahl wieder`() {
        val f = Testfahrt(Teststrecken.flach())
        f.coach = LiveCoach()
        f.karooBerg = FreeClimb(900.0, 60.0)
        fun ohneRoute() = f.melde(200.0, strecke = null, ort = null, speed = 4.0).climb!!.kind
        assertEquals(ClimbView.Kind.TO_TOP, ohneRoute())
        val leicht = f.rider
        f.rider = leicht.copy(riderKg = 90.0)
        f.melde(200.0)
        f.rider = leicht
        assertEquals(ClimbView.Kind.TO_TOP, ohneRoute())
    }

    // ------------------------------------------------------------------
    // Ohne Zahl
    // ------------------------------------------------------------------

    @Test
    fun `Ohne Zahl steht der Grund da`() {
        val f = Testfahrt(Teststrecken.runde())
        assertEquals(ClimbView.Kind.NO_ROUTE, f.melde(200.0, strecke = null, ort = null).climb!!.kind)
        assertEquals(ClimbView.Kind.NO_POSITION, f.melde(200.0, ort = null).climb!!.kind)
        assertEquals(ClimbView.Kind.FINISHED, f.melde(200.0, ort = f.course.length - 1).climb!!.kind)

        val rechnet = LiveCoach(worker = { })
        fun eingabe(rider: Rider?, strecke: Course?, berg: FreeClimb?) = LiveInput(
            nowMillis = 1_000L, seconds = 1.0, rideActive = true, paused = false, watts = 200.0, rider = rider,
            supply = null, style = null, course = strecke, meters = 0.0, speed = 5.0, freeClimb = berg
        )
        assertEquals(ClimbView.Kind.COMPUTING, rechnet.tick(eingabe(f.rider, f.course, null)).climb!!.kind)
        assertEquals(ClimbView.Kind.COMPUTING, rechnet.tick(eingabe(f.rider, null, FreeClimb(900.0, 50.0))).climb!!.kind)
        assertEquals(ClimbView.Kind.NO_PROFILE, rechnet.tick(eingabe(null, f.course, null)).climb!!.kind)
    }

    @Test
    fun `Flache Strecke zaehlt bis ins Ziel`() {
        val f = Testfahrt(Teststrecken.flach())
        assertEquals(ClimbView.Kind.TO_FINISH, f.out.climb!!.kind)
        assertEquals(30_000.0, f.out.climb!!.meters!!, 1.0)
        f.bis(10_000.0) { 200.0 }
        assertFalse(f.out.climb!!.fine)
        assertEquals(f.out.secondsLeft!!, f.out.climb!!.seconds!!.toDouble(), 40.0)
    }
}
