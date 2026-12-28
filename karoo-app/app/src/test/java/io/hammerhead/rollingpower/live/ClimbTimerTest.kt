package io.hammerhead.rollingpower.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** Zeit bis oben gegen eine Fahrt, die ohne die Tempo-Tafel der App gerechnet ist. */
class ClimbTimerTest {

    private val rider = Rider(cp = 250.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0)
    private val table = SpeedTable(rider)

    /**
     * Fährt den Anstieg ganz hinauf und merkt sich je Sekunde, was angesagt wird. Getreten wird [q] im Schnitt der
     * steilen Stücke, nach der Steigung verteilt wie [tritt] (`null` = überall gleich).
     */
    private inner class Auffahrt(
        val course: Course,
        start: Double = ClimbTimer.START_Q,
        echt: Rider = rider,
        gegenwind: Double = 0.0,
        anfahrt: Double = 9.0,
        share: GradeShare = GradeShare.FREE,
        tritt: GradeShare? = share,
        before: ClimbMemory = ClimbMemory(),
        signal: (Int) -> Boolean = { true },
        q: (sekunde: Int, steigung: Double) -> Double
    ) {
        val climb = course.climbs.single()
        val timer = ClimbTimer(table, start, anfahrt, share, share.meanOn(climb, course, table, start), before)
        val ansage = mutableListOf<Double>()
        val anzeige = mutableListOf<Int>()
        val erwartet = mutableListOf<Double>()
        val eichung = mutableListOf<Double>()
        val orte = mutableListOf<Double>()

        init {
            val radler = Radler(echt, anfahrt, gegenwind)
            val mittel = tritt?.meanOn(climb, course, table, start) ?: 1.0
            val countdown = Countdown()
            var ort = climb.start
            while (true) {
                val sekunde = ansage.size
                val steigung = course.grades[course.cell(ort)]
                val anteil = q(sekunde, steigung) * (tritt?.at(steigung) ?: 1.0) / mittel
                val weg = radler.fahre(anteil * rider.cp, steigung)
                if (ort + weg >= climb.end) break
                ort += weg
                timer.advance(weg, 1.0, steigung, anteil.takeIf { signal(sekunde) })
                val rest = timer.secondsLeft(course, ort, climb.end, radler.tempo)
                ansage += rest
                anzeige += countdown.update(rest, 1.0)
                erwartet += timer.expected
                eichung += timer.pace
                orte += ort
            }
        }

        val dauer = ansage.size

        /** Abweichung in Sekunden, plus = zu lang angesagt. */
        fun fehler(sekunde: Int): Double = ansage[sekunde] - (dauer - sekunde - 1)

        /** Größte Abweichung als Anteil der Restzeit, solange noch mindestens zwei Minuten fehlen. */
        fun schlimmster(ab: Int = 0): Double =
            (ab until dauer - 120).maxOf { abs(fehler(it)) / (dauer - it - 1) }

        fun spruengeNachOben(): Int = anzeige.zipWithNext { a, b -> b > a }.count { it }
    }

    @Test
    fun `Schwung stimmt mit einer Rechnung in Hundertstelsekunden ueberein`() {
        for (tempo in listOf(2.0, 5.0, 10.0, 15.0)) for (q in listOf(0.0, 0.1, 0.4, 0.8, 1.2)) {
            for (steigung in listOf(-0.01, 0.02, 0.05, 0.09, 0.14)) for (meter in listOf(40.0, 150.0, 600.0)) {
                val radler = Radler(rider, tempo)
                var weg = 0.0
                var sekunden = 0.0
                while (true) {
                    val stueck = radler.fahre(q * rider.cp, steigung, 0.01)
                    if (weg + stueck >= meter) {
                        sekunden += 0.01 * (meter - weg) / stueck
                        break
                    }
                    weg += stueck
                    sekunden += 0.01
                }
                val motion = SpeedTable.Motion(tempo)
                val gerechnet = table.roll(motion, q, steigung, meter)
                val fall = "$meter m mit $steigung ab $tempo m/s bei $q: $gerechnet statt $sekunden s"
                assertTrue(fall, abs(gerechnet - sekunden) < max(0.012 * sekunden, 0.12))
                assertEquals(fall, radler.tempo, motion.speed, 0.02 * radler.tempo)
            }
        }
    }

    @Test
    fun `Gleichmaessiger Tritt stimmt vom ersten Meter an`() {
        val f = Auffahrt(Teststrecken.berg(), start = 0.85) { _, _ -> 0.85 }
        assertTrue("${f.schlimmster()}", f.schlimmster() < 0.01)
        assertTrue((f.dauer - 120 until f.dauer).all { abs(f.fehler(it)) < 3 })
        assertEquals("nichts nachzueichen", 1.0, f.eichung.last(), 0.01)
        assertEquals("der Startwert meint den Schnitt der steilen Stücke", 0.85, f.erwartet.last(), 0.005)
        assertEquals(0, f.spruengeNachOben())
    }

    @Test
    fun `Flach leichter und steil fester, damit rechnet die Zeit`() {
        for (share in GradeShare.entries) {
            val f = Auffahrt(Teststrecken.berg(), start = 0.85, share = share) { _, _ -> 0.85 }
            assertTrue("$share: ${f.schlimmster()}", f.schlimmster() < 0.01)
            // Auch ohne Leistungsmesser: Der Vergleichsfahrer verteilt genauso.
            val blind = Auffahrt(Teststrecken.berg(), start = 0.85, share = share, signal = { false }) { _, _ -> 0.85 }
            assertTrue("$share blind: ${blind.schlimmster()}", blind.schlimmster() < 0.015)
            assertTrue("$share blind: ${blind.eichung.min()} bis ${blind.eichung.max()}", blind.eichung.all { abs(it - 1) < 0.015 })
        }
        // Wer nach Gefühl tritt, passt schlecht zur Verteilung nach Vorgabe.
        val falsch = Auffahrt(Teststrecken.berg(), start = 0.85, share = GradeShare.GUIDED, tritt = GradeShare.FREE) { _, _ -> 0.85 }
        assertTrue("${falsch.schlimmster()}", falsch.schlimmster() > 0.03)
    }

    @Test
    fun `Das Mittel zaehlt nur die steilen Stuecke`() {
        fun mittel(share: GradeShare, hoehe: (Double) -> Double): Double {
            val d = DoubleArray(301) { it * 30.0 }
            val course = Course(d, DoubleArray(d.size) { hoehe(d[it]) })
            return share.meanOn(course.climbs.single(), course, table, 0.8)
        }
        assertEquals("überall 7 %", 1.0, mittel(GradeShare.FREE) { 0.07 * it }, 0.002)
        assertEquals("überall 3,25 %", 0.9, mittel(GradeShare.FREE) { 0.0325 * it }, 0.002)
        assertEquals("nach Vorgabe nur 35 % davon", 0.965, mittel(GradeShare.GUIDED) { 0.0325 * it }, 0.001)
        // Zwei Rampen mit 9 %, dazwischen ein Kilometer eben: Mitgezählt läge das Mittel unter 1.
        val rampen = mittel(GradeShare.FREE) { x -> 0.09 * (x.coerceAtMost(1_500.0) + (x - 2_500).coerceIn(0.0, 1_500.0)) }
        assertTrue("$rampen", rampen in 1.03..1.06)
    }

    @Test
    fun `Leistung gilt nach der Dauer, auf steilen Stuecken mehr`() {
        val timer = ClimbTimer(table, 0.8, 4.0)
        repeat(3_000) { timer.advance(3.0, 1.0, 0.09, 0.9) }
        // Mit 0,9 auf 9 % sind auf 7 % noch 0,85 zu erwarten.
        assertEquals(0.9 / 1.06, timer.expected, 1e-3)
        val flacher = 500.0 * table.secondsPerMeter(0.9 / 1.06, 0.07)
        assertEquals(flacher, timer.secondsLeft(500.0, 35.0, 500 / flacher) / timer.pace, 0.5)
    }

    @Test
    fun `Start aus dem Stand verfaelscht die Eichung nicht`() {
        val f = Auffahrt(Teststrecken.berg(), start = 0.95, anfahrt = 0.0) { _, _ -> 0.95 }
        assertTrue("${f.schlimmster()}", f.schlimmster() < 0.01)
        assertTrue("${f.eichung.min()} bis ${f.eichung.max()}", f.eichung.all { abs(it - 1) < 0.01 })
    }

    @Test
    fun `Unruhiger Tritt laesst die Zeit nicht springen`() {
        val tritt = unruhigerTritt(4_000)
        val f = Auffahrt(Teststrecken.berg(), start = 0.85) { s, _ -> 0.85 * tritt[s] }
        assertTrue("${f.schlimmster()}", f.schlimmster() < 0.03)
        assertTrue("${f.spruengeNachOben()} mal hoch", f.spruengeNachOben() <= 1)
        // Zum Vergleich der naheliegende Weg: die Watt der letzten 30 Sekunden.
        val nur30 = (30 until f.dauer).map { s ->
            val q = 0.85 * (s - 30 until s).map { tritt[it] }.average()
            var rest = 0.0
            var ort = f.orte[s]
            while (ort < f.climb.end) {
                val kante = minOf((f.course.cell(ort) + 1) * f.course.cellLength + 1e-6, f.climb.end)
                rest += (kante - ort) * table.secondsPerMeter(q, f.course.grades[f.course.cell(ort)])
                ort = kante
            }
            5 * Math.round(rest / 5)
        }
        assertTrue(nur30.zipWithNext { a, b -> b > a }.count { it } > 20 * max(f.spruengeNachOben(), 1))
    }

    @Test
    fun `Anfangs falsch erwartet, nach wenigen Minuten richtig`() {
        for (echt in listOf(0.65, 0.95)) {
            val f = Auffahrt(Teststrecken.berg()) { _, _ -> echt }
            assertTrue("Der Startwert liegt weit daneben", abs(f.fehler(0)) > 0.12 * f.dauer)
            assertTrue("nach 3 min", abs(f.fehler(180)) < 0.4 * abs(f.fehler(0)))
            assertTrue("nach 10 min", abs(f.fehler(600)) < 0.03 * f.dauer)
        }
    }

    @Test
    fun `Rollen im Flachstueck sagt nichts ueber die Leistung am Berg`() {
        val f = Auffahrt(Teststrecken.mitFlachstueck(), start = 0.9, tritt = null) { _, steigung -> if (steigung > 0.025) 0.9 else 0.2 }
        val danach = f.orte.indexOfFirst { it > 5_800 }
        assertTrue("${f.erwartet.min()}", f.erwartet.min() > 0.85)
        assertTrue("${f.fehler(danach)} s", abs(f.fehler(danach)) < 0.03 * (f.dauer - danach))
        // Das Bummeln selbst kann keine Rechnung ahnen, mehr als seine Verspätung darf es aber nicht kosten.
        assertTrue("${f.fehler(300)} s", f.fehler(300) in -120.0..0.0)
    }

    @Test
    fun `Gegenwind und falsches Gewicht fangen sich`() {
        val faelle = mapOf(
            "4 m/s Gegenwind" to Auffahrt(Teststrecken.berg(), start = 0.85, gegenwind = 4.0) { _, _ -> 0.85 },
            "8 kg mehr" to Auffahrt(Teststrecken.berg(), start = 0.85, echt = rider.copy(riderKg = 80.0)) { _, _ -> 0.85 },
            "8 kg weniger" to Auffahrt(Teststrecken.berg(), start = 0.85, echt = rider.copy(riderKg = 64.0)) { _, _ -> 0.85 }
        )
        for ((name, f) in faelle) {
            val mitte = f.dauer / 2
            val ohne = f.ansage[mitte] / f.eichung[mitte] - (f.dauer - mitte - 1)
            assertTrue("$name: ohne Eichung ${ohne} s", abs(ohne) > 0.06 * (f.dauer - mitte))
            assertTrue("$name: ${f.fehler(mitte)} s", abs(f.fehler(mitte)) < 0.5 * abs(ohne))
        }
    }

    @Test
    fun `Gegenwind vom ersten Berg ist am zweiten schon eingerechnet`() {
        for (messer in listOf(true, false)) {
            fun hinauf(before: ClimbMemory) =
                Auffahrt(Teststrecken.berg(), start = 0.85, gegenwind = 4.0, before = before, signal = { messer }) { _, _ -> 0.85 }
            val erster = hinauf(ClimbMemory())
            val zweiter = hinauf(ClimbMemory().with(0.0, 0.0, erster.timer.state()))
            assertTrue("mit Messer $messer: erst ${erster.fehler(0)} s", abs(erster.fehler(0)) > 0.1 * erster.dauer)
            assertTrue("dann ${zweiter.fehler(0)} s", abs(zweiter.fehler(0)) < 0.35 * abs(erster.fehler(0)))
            assertTrue("und oben ${zweiter.fehler(zweiter.dauer - 300)} s", abs(zweiter.fehler(zweiter.dauer - 300)) < 0.03 * 300)
        }
    }

    @Test
    fun `Frueher Gelerntes gilt vom ersten Meter an`() {
        val mitMesser = ClimbTimer(table, 0.8, 4.0, before = ClimbMemory(real = 1_100.0, model = 1_000.0))
        assertEquals("noch ohne Wert vom Leistungsmesser", 2_000 / 1_900.0, mitMesser.pace, 1e-9)
        mitMesser.advance(4.0, 1.0, 0.06, 0.8)
        assertEquals("und danach springt nichts", 2_000 / 1_900.0, mitMesser.pace, 1e-3)

        val ohne = ClimbTimer(table, 0.8, 4.0, before = ClimbMemory(blindReal = 660.0, blindModel = 600.0))
        assertEquals(780 / 720.0, ohne.pace, 1e-9)
        ohne.advance(4.0, 1.0, 0.06, 0.8)
        assertEquals("mit Leistungsmesser ist es eine andere Eichung", 1.0, ohne.pace, 1e-3)

        val gemischt = ClimbTimer(table, 0.8, 4.0, before = ClimbMemory(real = 1_100.0, model = 1_000.0, blindReal = 660.0, blindModel = 600.0))
        assertEquals((660 + 120 * 2_000 / 1_900.0) / 720, gemischt.pace, 1e-9)
    }

    @Test
    fun `Was ein Anstieg lehrt`() {
        fun stand(real: Double, model: Double, power: Double? = 0.8) = ClimbTimer.State(GradeShare.FREE, 90.0, 110.0, real, model, 0.0, 4.0, power)
        val neu = ClimbMemory()
        assertEquals("vor dem ersten nichts", null, neu.power)
        assertEquals("unter einer Minute auch nicht", neu, neu.with(45.0, 59.0, stand(59.0, 50.0)))

        val zwei = neu.with(0.9 * 300, 300.0, stand(320.0, 300.0)).with(0.7 * 100, 100.0, stand(110.0, 105.0))
        assertEquals("der längere zählt mehr", 0.85, zwei.power!!, 1e-9)
        assertEquals(430.0 to 405.0, zwei.real to zwei.model)
        assertEquals(0.0 to 0.0, zwei.blindReal to zwei.blindModel)

        val blind = neu.with(0.0, 0.0, stand(300.0, 200.0, power = null))
        assertEquals(300.0 to 200.0, blind.blindReal to blind.blindModel)
        assertEquals("ohne Leistungsmesser kein Startwert", null, blind.power)
        val danach = blind.with(0.8 * 200, 200.0, stand(210.0, 200.0))
        assertEquals("ein neuer Startwert, und das blind Gelernte passt nicht mehr", 0.0 to 0.0, danach.blindReal to danach.blindModel)
        assertEquals(210.0 to 200.0, danach.real to danach.model)

        for ((real, model) in listOf(500.0 to 1_000.0, 1_000.0 to 700.0)) {
            val anders = zwei.with(0.8 * 500, 500.0, stand(real, model))
            assertEquals("andere Straße: $real statt $model s", zwei.real to zwei.model, anders.real to anders.model)
        }
        val langsam = neu.with(0.0, 0.0, stand(1_500.0, 1_000.0, power = null))
        assertEquals("ohne Leistungsmesser darf es weiter danebenliegen", 1_500.0, langsam.blindReal, 1e-9)
    }

    @Test
    fun `Mit neuem Profil bleiben Watt und gefahrene Zeit`() {
        // Doppelte CP, und mit derselben Leistung geht es ein Viertel langsamer.
        val vorher = ClimbMemory(work = 340.0, seconds = 400.0, real = 430.0, model = 404.0, blindReal = 50.0, blindModel = 40.0)
        assertEquals(ClimbMemory(work = 170.0, seconds = 400.0, real = 430.0, model = 505.0), vorher.forProfile(cp = 0.5, time = 1.25))
        val stand = ClimbTimer.State(GradeShare.GUIDED, 90.0, 110.0, 430.0, 404.0, 1.0, 4.0, 0.8)
        assertEquals(stand.copy(work = 45.0, model = 505.0, power = 0.4), stand.forProfile(cp = 0.5, time = 1.25))
        assertEquals(null, stand.copy(power = null).forProfile(cp = 0.5, time = 1.25).power)
    }

    @Test
    fun `Ohne Leistungsmesser lernt die Zeit aus dem Tempo`() {
        for (echt in listOf(0.65, 0.95)) {
            val f = Auffahrt(Teststrecken.berg(), signal = { false }) { _, _ -> echt }
            assertTrue(f.erwartet.all { abs(it - ClimbTimer.START_Q) < 1e-9 })
            assertTrue("5 min: ${f.fehler(300)} s", abs(f.fehler(300)) < 0.4 * abs(f.fehler(5)))
            assertTrue("Mitte: ${f.fehler(f.dauer / 2)} s", abs(f.fehler(f.dauer / 2)) < 0.04 * f.dauer / 2)
        }
    }

    @Test
    fun `Faellt der Leistungsmesser am Berg aus, gilt das bisher Gefahrene weiter`() {
        val f = Auffahrt(Teststrecken.berg(), signal = { it < 400 }) { _, _ -> 0.95 }
        assertEquals(f.erwartet[399], f.erwartet.last(), 1e-9)
        assertTrue("${f.schlimmster(ab = 400)}", f.schlimmster(ab = 400) < 0.04)
    }

    @Test
    fun `Zeit ohne Weg zaehlt erst mit dem naechsten Meter`() {
        val stetig = ClimbTimer(table, 0.8, 4.0)
        val aussetzer = ClimbTimer(table, 0.8, 4.0)
        repeat(300) { s ->
            stetig.advance(4.0, 1.0, 0.06, 0.8)
            // 20 s lang steht die Position fest, dann holt sie den Weg in einem Schritt auf.
            aussetzer.advance(if (s in 100 until 120) 0.0 else if (s == 120) 84.0 else 4.0, 1.0, 0.06, 0.8)
            if (s == 119) {
                assertEquals("die Eichung wartet mit", 100.0, aussetzer.state().real, 1e-9)
                assertEquals(20.0, aussetzer.state().waiting, 1e-9)
            }
        }
        assertEquals(stetig.state().real, aussetzer.state().real, 1e-9)
        assertEquals(stetig.pace, aussetzer.pace, 1e-3)
        assertEquals(stetig.expected, aussetzer.expected, 1e-9)
    }

    @Test
    fun `Nach dem Laden geht es genauso weiter`() {
        val f = Teststrecken.berg()
        val ohnePause = ClimbTimer(table, 0.9, 6.0)
        var gesichert = ClimbTimer(table, 0.9, 6.0)
        repeat(600) { s ->
            if (s == 300) gesichert = ClimbTimer(table).apply { restore(gesichert.state()) }
            for (timer in listOf(ohnePause, gesichert)) timer.advance(if (s in 290..305) 0.0 else 4.0, 1.0, 0.06, 0.85 + 0.1 * (s % 3))
        }
        assertEquals(ohnePause.state(), gesichert.state())
        assertEquals(ohnePause.secondsLeft(f, 3_000.0, 9_000.0, 4.0), gesichert.secondsLeft(f, 3_000.0, 9_000.0, 4.0), 1e-9)
        assertTrue(gesichert.ridden > 0)
    }

    @Test
    fun `Rollen und Schieben ergeben keine endlose Zeit`() {
        val timer = ClimbTimer(table, 0.8, 4.0)
        repeat(1_200) { timer.advance(1.0, 1.0, 0.06, 0.0) }
        assertEquals("30 Prozent der CP bleiben angenommen", 0.30, timer.expected, 1e-9)
        val rest = timer.secondsLeft(1_000.0, 60.0, 1.0)
        assertTrue("$rest s", rest in 300.0..1_200.0)
    }

    // ------------------------------------------------------------------
    // Anzeige
    // ------------------------------------------------------------------

    @Test
    fun `Zahl zaehlt mit der Uhr in Schritten von fuenf Sekunden`() {
        val countdown = Countdown()
        val zahlen = (0..60).map { countdown.update(300.0 - it, 1.0) }
        assertTrue(countdown.fine)
        assertEquals(300, zahlen.first())
        assertEquals(240, zahlen.last())
        assertTrue(zahlen.all { it % 5 == 0 })
        assertEquals("alle fünf Sekunden ein Schritt", (60 downTo 0 step 5).map { 240 + it }, zahlen.distinct())
    }

    @Test
    fun `Im Stand bleibt die Zahl stehen, auch wenn sich die Rechnung aendert`() {
        val countdown = Countdown()
        repeat(10) { countdown.update(300.0 - it, 1.0) }
        val vorher = countdown.update(290.0, 1.0)
        repeat(120) { assertEquals(vorher, countdown.update(500.0, 0.0)) }
    }

    @Test
    fun `Unruhe in der Rechnung kommt nicht bis zur Zahl`() {
        val zufall = java.util.Random(5)
        for (von in listOf(500, 3_000)) {
            val countdown = Countdown()
            val zahlen = (0 until von - 30).map { countdown.update(von - it + 6 * zufall.nextGaussian(), 1.0) }
            assertTrue("ab $von s", zahlen.zipWithNext { a, b -> b <= a }.all { it })
            // Ganze Minuten wechseln erst, wenn sie um 36 s danebenliegen.
            val daneben = zahlen.withIndex().maxOf { (s, zahl) -> abs(zahl - (von - s)) - if (zahl > 595) 36 else 0 }
            assertTrue("ab $von s höchstens $daneben s daneben", daneben <= 9)
        }
    }

    @Test
    fun `Neue Rechnung ist nach einer halben Minute uebernommen`() {
        val countdown = Countdown()
        repeat(5) { countdown.update(300.0 - it, 1.0) }
        val zahlen = (0..60).map { countdown.update(400.0 - it, 1.0) }
        assertTrue("springt nicht: ${zahlen.first()}", zahlen.first() < 320)
        assertEquals("nach 30 s", 370.0, zahlen[30].toDouble(), 8.0)
    }

    @Test
    fun `Lange Zeiten in ganzen Minuten, darunter in Sekunden`() {
        val countdown = Countdown()
        val zahlen = (0..300).map { countdown.update(800.0 - it, 1.0) to countdown.fine }
        assertEquals(listOf(780, 720, 660, 600), zahlen.filter { !it.second }.map { it.first }.distinct())
        val fein = zahlen.filter { it.second }
        assertEquals("595 s bei ${zahlen.indexOf(fein.first())} s", 595, fein.first().first)
        assertEquals("und danach wieder jede fünfte Sekunde", 500, fein.last().first)

        val dazwischen = Countdown()
        dazwischen.update(300.0, 1.0, Countdown.FINE_BETWEEN)
        assertFalse("bis zum nächsten Berg länger in ganzen Minuten", dazwischen.fine)
        assertEquals(175, (1..130).map { dazwischen.update(300.0 - it, 1.0, Countdown.FINE_BETWEEN) }.first { dazwischen.fine && it < 180 })
    }

    @Test
    fun `Veraltete Rechnung laesst nur die Uhr laufen`() {
        val countdown = Countdown()
        countdown.update(300.0, 1.0)
        repeat(20) { countdown.update(300.0, 1.0, follow = false) }
        assertEquals(280, countdown.update(300.0, 0.0, follow = false))
        repeat(400) { countdown.update(300.0, 1.0, follow = false) }
        assertEquals("nie unter null", 0, countdown.update(300.0, 1.0, follow = false))
    }
}
