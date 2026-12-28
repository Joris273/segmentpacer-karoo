package io.hammerhead.rollingpower.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min

/** Ganze Fahrten mit einem gedachten Fahrer: Kommt er so ins Ziel, wie die Vorgabe es verspricht? */
class LiveCoachTest {

    private val vorrat = FuelSupply(
        bottles = 2, bottleMl = 750.0, bottleCarbs = 60.0, gels = 2, gelCarbs = 40.0, caffeineGels = 1, maxCarbsPerHour = 90.0
    )

    private fun vorgabe(faktor: Double = 1.0): (LiveOutput) -> Double = { faktor * (it.targetWatts ?: 200) }

    // ------------------------------------------------------------------
    // Zeitfahren
    // ------------------------------------------------------------------

    @Test
    fun `Bergzeitfahren nach Vorgabe kommt fast leer und ohne Einbruch an`() {
        val f = Testfahrt(Teststrecken.berg())
        val start = f.out
        assertEquals(LiveOutput.Status.READY, start.status)
        assertEquals("Automatik erkennt das Bergzeitfahren", LiveStyle.TIME_TRIAL, start.style)
        assertEquals("vor dem Start voll", 100.0, start.reservePercent!!, 0.01)

        // Die Vorgabe lässt absichtlich einen kleinen Rest für die letzte Minute, den der Fahrer dort holt.
        f.bis { o -> if (o.allOut) 1.07 * o.targetWatts!! else o.targetWatts!!.toDouble() }
        assertEquals(0, f.einbrueche)
        assertTrue("Rest ${f.reserve} %", f.reserve in 0.2..4.0)
        // Der Startwert ist schon der richtige: Wer ihn hält, braucht unterwegs kaum Korrektur.
        val plan = start.overview!!
        assertTrue("angekündigt ${plan.seconds} s, gefahren ${f.seconds} s", abs(f.seconds - plan.seconds) < 0.01 * plan.seconds)
        assertTrue("Start ${plan.watts} W, Mittel ${f.mittel} W", abs(f.mittel - plan.watts) < 0.05 * plan.watts)
    }

    @Test
    fun `Zeit bis ins Ziel stimmt vom Start aus dem Stand an`() {
        for (tritt in listOf(doubleArrayOf(1.0), unruhigerTritt(4_000))) {
            val f = Testfahrt(Teststrecken.berg())
            val angesagt = mutableListOf<Double>()
            while (f.meters < f.course.length - 45) {
                angesagt += f.out.secondsLeft!!
                f.sekunde(tritt[f.seconds % tritt.size] * f.out.targetWatts!!)
            }
            // Die letzten 45 m dauern noch rund 10 s.
            for (s in 0 until f.seconds - 120) {
                val wirklich = f.seconds + 10 - s
                assertTrue("nach $s s: ${angesagt[s]} statt $wirklich s", abs(angesagt[s] - wirklich) < maxOf(0.015 * wirklich, 5.0))
            }
        }
    }

    @Test
    fun `Ohne Leistungsmesser gilt die Vorgabe als gefahren`() {
        val f = Testfahrt(Teststrecken.berg())
        while (f.seconds < 600) f.sekunde(f.out.targetWatts!!.toDouble(), signal = false)
        val rest = f.out.secondsLeft!!
        val vorgabe = f.out.targetWatts!!
        val davor = f.seconds
        while (f.meters < f.course.length - 45) f.sekunde(vorgabe.toDouble(), signal = false)
        assertEquals((f.seconds + 10 - davor).toDouble(), rest, 0.03 * rest)
    }

    @Test
    fun `Bei gleichmaessiger Fahrt bleibt die Vorgabe ruhig`() {
        val f = Testfahrt(Teststrecken.berg())
        val gezeigt = mutableListOf<Int>()
        f.bis(f.course.length - 1_500) { o -> o.targetWatts!!.also { gezeigt += it }.toDouble() }
        val spruenge = gezeigt.zipWithNext { a, b -> abs(b - a) }
        assertTrue("größter Sprung ${spruenge.max()} W", spruenge.max() <= 8)
        assertTrue("Wechsel je Minute ${spruenge.count { it > 0 } * 60.0 / f.seconds}", spruenge.count { it > 0 } * 60.0 / f.seconds < 3)
        // Die Zahl springt nur, wenn es sich lohnt.
        assertTrue(spruenge.none { it == 1 })
    }

    @Test
    fun `Zu schneller Start wird ausgeglichen statt bestraft`() {
        val starr = Testfahrt(Teststrecken.berg())
        val startwert = starr.out.overview!!.watts
        starr.bis { startwert * if (starr.meters < 2_000) 1.10 else 1.0 }

        val live = Testfahrt(Teststrecken.berg())
        live.bis { o -> o.targetWatts!! * if (live.meters < 2_000) 1.10 else 1.0 }

        assertTrue("stur am Startwert bricht ein", starr.einbrueche > 0)
        assertEquals("live nicht", 0, live.einbrueche)
        // Der Einbruch kostet in diesem Modell wenig Zeit, aber wer sich danach richtet, verliert auch keine.
        assertTrue("live ${live.seconds} s, stur ${starr.seconds} s", live.seconds <= starr.seconds + 5)
    }

    @Test
    fun `Zu langsamer Start gibt die gesparte Reserve wieder frei`() {
        val f = Testfahrt(Teststrecken.berg())
        val vergleich = Testfahrt(Teststrecken.berg())
        f.bis(3_000.0, vorgabe(0.88))
        vergleich.bis(3_000.0, vorgabe())
        // Über ein langes Stück gemittelt: Die Anzeige selbst springt erst ab 2 W.
        val (mit, ohne) = listOf(f, vergleich).map { fahrt ->
            val gezeigt = mutableListOf<Int>()
            fahrt.bis(f.course.length - 1_200) { o -> o.targetWatts!!.also { gezeigt += it }.toDouble() }
            gezeigt.average()
        }
        // Nur ein paar Watt: Über 100 % hinaus lässt sich die Reserve nicht ansparen.
        assertTrue("auf derselben Strecke $mit statt $ohne W ohne Bummelei", mit - ohne in 1.0..20.0)
        f.bis(leistung = vorgabe())
        assertEquals(0, f.einbrueche)
        assertTrue("Rest ${f.reserve} %", f.reserve < 25)
    }

    @Test
    fun `Zu hoch eingetragene CP fuehrt nicht zu Mondzahlen am Ende`() {
        val echt = Rider(cp = 240.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0)
        val f = Testfahrt(Teststrecken.berg(), rider = Rider(250.0, 18_000.0, 72.0, 10.0), wahr = echt)
        val startwert = f.out.targetWatts!!
        var hoechste = 0
        f.bis { o ->
            hoechste = maxOf(hoechste, o.targetWatts!!)
            o.targetWatts!!.toDouble()
        }
        assertTrue("höchste Vorgabe $hoechste W bei Start $startwert W", hoechste <= startwert * 1.22)
    }

    @Test
    fun `Die letzte Minute heisst alles geben`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(8_000.0, vorgabe())
        assertFalse(f.out.allOut)
        f.bis(leistung = vorgabe())
        assertTrue(f.out.allOut)
        assertTrue(f.out.secondsLeft!! < 30)
    }

    // ------------------------------------------------------------------
    // Rennen
    // ------------------------------------------------------------------

    @Test
    fun `Rennen am Berg haelt oben die versprochene Reserve`() {
        val f = Testfahrt(Teststrecken.runde())
        assertEquals(LiveStyle.RACE, f.out.style)
        assertFalse(f.out.toTop)
        val anstieg = f.course.climbs.first()
        f.bis(anstieg.start - 50) { 190.0 }
        val vorschau = f.out.nextClimb!!
        assertEquals(anstieg, vorschau.climb)

        f.bis(anstieg.start + 30, vorgabe())
        assertTrue(f.out.toTop)
        // Die Zahl aus der Vorschau gilt am Fuß weiter.
        assertEquals(vorschau.watts, f.out.targetWatts!!.toDouble(), 3.0)

        f.bis(anstieg.end - 10, vorgabe())
        assertTrue("oben ${f.reserve} %", f.reserve in 27.0..45.0)
        assertEquals(0, f.einbrueche)
        f.bis(anstieg.end + 200, vorgabe())
        assertFalse("nach der Kuppe zählt wieder das Ziel", f.out.toTop)
    }

    @Test
    fun `Kurz vor der Kuppe bleibt die Zahl stehen`() {
        val f = Testfahrt(Teststrecken.runde())
        val anstieg = f.course.climbs.first()
        // Wer sich zurückhält, hätte rechnerisch für die letzten Meter Hunderte Watt übrig.
        f.bis(anstieg.start + 30) { 200.0 }
        val zuletzt = mutableListOf<Int>()
        f.bis(anstieg.end - 10) { o ->
            if (o.toTop && o.goalSeconds!! < 55) zuletzt += o.targetWatts!!
            0.9 * o.targetWatts!!
        }
        assertTrue("${zuletzt.size} s", zuletzt.size > 30)
        assertEquals("$zuletzt", 1, zuletzt.distinct().size)
    }

    @Test
    fun `Am Fuss des Anstiegs gilt sofort die Zahl aus der Vorschau`() {
        var sofort = true
        val f = Testfahrt(Teststrecken.runde(), coach = LiveCoach { if (sofort) it() })
        val anstieg = f.course.climbs.first()
        f.bis(anstieg.start - 30) { 200.0 }
        val vorschau = f.out.nextClimb!!
        // Ab hier kommt keine Rechnung mehr rechtzeitig fertig.
        sofort = false
        f.bis(anstieg.start + 40) { 200.0 }
        assertTrue(f.out.toTop)
        assertEquals(vorschau.watts, f.out.targetWatts!!.toDouble(), 3.0)
        assertEquals(vorschau.seconds, f.out.goalSeconds!!, 30.0)
    }

    @Test
    fun `Vor dem Rennen zaehlt die Ankunft etwas Windschatten mit`() {
        val f = Testfahrt(Teststrecken.runde())
        val allein = ArrivalEstimator(f.course, SpeedTable(f.rider)).secondsLeft(0.0)
        // 5 % im Flachen, am Berg nichts. Wie schnell das Feld wirklich ist, lernt die App unterwegs.
        assertEquals(0.966, f.out.secondsLeft!! / allein, 0.012)
    }

    @Test
    fun `Wer vor dem Berg Koerner laesst, bekommt am Berg weniger`() {
        val anstieg = Teststrecken.runde().climbs.first()
        fun obergrenze(vorher: (Testfahrt) -> Double): Double {
            val f = Testfahrt(Teststrecken.runde())
            f.bis(anstieg.start - 50) { vorher(f) }
            return f.out.nextClimb!!.watts
        }
        val geschont = obergrenze { 180.0 }
        val gefordert = obergrenze { if (it.seconds % 240 < 60) 430.0 else 200.0 }
        assertTrue("geschont $geschont W, gefordert $gefordert W", gefordert < geschont - 5)
    }

    @Test
    fun `Bergankunft rechnet bis ins Ziel`() {
        val f = Testfahrt(Teststrecken.bergankunft())
        assertEquals(LiveStyle.RACE, f.out.style)
        f.bis(41_000.0) { if (f.meters < 40_000) 170.0 else 230.0 }
        assertFalse("kein Zwischenziel an der Kuppe", f.out.toTop)
        f.bis(leistung = vorgabe())
        assertEquals(0, f.einbrueche)
        assertTrue("Rest ${f.reserve} %", f.reserve < 12)
    }

    @Test
    fun `Modus laesst sich erzwingen`() {
        val berg = Testfahrt(Teststrecken.berg(), style = LiveStyle.RACE)
        assertEquals(LiveStyle.RACE, berg.out.style)
        val runde = Testfahrt(Teststrecken.runde(), style = LiveStyle.TIME_TRIAL)
        assertEquals(LiveStyle.TIME_TRIAL, runde.out.style)
        runde.bis(vorgabe = 1.0)
        assertEquals(0, runde.einbrueche)
        assertTrue("Rest ${runde.reserve} %", runde.reserve < 8)
    }

    private fun Testfahrt.bis(vorgabe: Double) = bis(leistung = this@LiveCoachTest.vorgabe(vorgabe))

    // ------------------------------------------------------------------
    // Meldungen
    // ------------------------------------------------------------------

    @Test
    fun `Rennen meldet Start, Anstiege und Finale je einmal`() {
        val f = Testfahrt(Teststrecken.runde(), supply = vorrat, tempo = 1.08)
        f.bis { o -> if (o.toTop) o.targetWatts!! * 0.97 else 185.0 }

        val start = f.meldungen<LiveEvent.Started>().single()
        assertTrue(start.first <= 2)
        assertEquals(LiveStyle.RACE, start.second.style)
        assertEquals(2, start.second.climbs)

        val anstiege = f.meldungen<LiveEvent.ClimbAhead>().map { it.second.preview }
        assertEquals(f.course.climbs, anstiege.map { it.climb })
        for (a in anstiege) assertTrue("${a.metersAhead} m vorher", a.metersAhead in 250.0..700.0)

        val finale = f.meldungen<LiveEvent.Finale>().single().second
        assertEquals(10_000.0, finale.metersLeft, 30.0)
        assertTrue(finale.percent > 40)
        assertTrue(f.meldungen<LiveEvent.ReserveLow>().isEmpty())

        val essen = f.meldungen<LiveEvent.Fuel>()
        // Drei Gels wären mehr, als auf dieser Strecke gebraucht wird.
        assertEquals(2, essen.count { it.second.event.gel })
        assertEquals("beide Flaschen leer", 0, essen.last { it.second.event.drink }.second.event.portionsLeft)
        assertEquals("ein Koffein-Gel, spät", 1, essen.count { it.second.event.caffeine })
        val rest = f.seconds - essen.last { it.second.event.gel }.first
        assertTrue("letztes Gel $rest s vor dem Ziel", rest >= FuelPlanner.LAST_GEL - 120)
    }

    @Test
    fun `Reserve knapp warnt einmal und erst nach Erholung wieder`() {
        val f = Testfahrt(Teststrecken.runde())
        fun hartUndErholt() {
            val ende = f.seconds + 500
            while (f.out.reservePercent!! > 12 && f.seconds < ende) f.sekunde(420.0)
            repeat(20) { f.sekunde(240.0) }
        }
        hartUndErholt()
        assertEquals(1, f.meldungen<LiveEvent.ReserveLow>().size)
        val warnung = f.meldungen<LiveEvent.ReserveLow>().single().second
        assertTrue(warnung.percent < 20)
        assertTrue("erholt sich unter ${warnung.recoverBelowWatts} W", warnung.recoverBelowWatts in 235.0..255.0)

        repeat(900) { f.sekunde(120.0) }
        assertTrue(f.out.reservePercent!! > 40)
        hartUndErholt()
        assertEquals(2, f.meldungen<LiveEvent.ReserveLow>().size)
    }

    @Test
    fun `Finale schweigt, wenn nichts uebrig ist`() {
        val f = Testfahrt(Teststrecken.runde())
        f.bis(61_000.0) { 190.0 }
        while (f.out.reservePercent!! > 25) f.sekunde(420.0)
        f.bis { 255.0 }
        assertTrue(f.meldungen<LiveEvent.Finale>().isEmpty())
    }

    @Test
    fun `Kurzes Bergzeitfahren braucht keine Verpflegung`() {
        val f = Testfahrt(Teststrecken.berg(), supply = vorrat)
        f.bis(leistung = vorgabe())
        assertTrue(f.meldungen<LiveEvent.Fuel>().isEmpty())
        assertEquals(1, f.events.size)
        val start = f.meldungen<LiveEvent.Started>().single().second
        assertTrue(start.hillClimb)
    }

    @Test
    fun `Nach dem Ziel ist Ruhe`() {
        val f = Testfahrt(Teststrecken.runde(), supply = vorrat, tempo = 1.08)
        f.bis(f.course.length) { 200.0 }
        assertEquals(LiveOutput.Status.FINISHED, f.out.status)
        val vorher = f.events.size
        repeat(3_600) { f.melde(watts = 120.0, ort = f.course.length) }
        assertEquals(vorher, f.events.size)
        assertNull(f.out.targetWatts)
        // Auch der Heimweg ohne Route zählt nicht mehr zum Rennen.
        repeat(3_600) { f.melde(watts = 120.0, strecke = null, ort = null) }
        assertEquals(vorher, f.events.size)
    }

    @Test
    fun `Ohne Route laeuft die Verpflegung trotzdem`() {
        val f = Testfahrt(Teststrecken.flach(), supply = vorrat)
        repeat(3 * 3_600) {
            f.melde(watts = 190.0, strecke = null, ort = null, speed = 9.0)
        }
        assertEquals(LiveOutput.Status.NO_ROUTE, f.out.status)
        assertNull(f.out.targetWatts)
        val anzahl = f.meldungen<LiveEvent.Fuel>().size
        assertTrue("$anzahl Meldungen", anzahl >= 6)
        // Ohne Antritte bleibt sie voll. Nach drei Stunden ist voll aber weniger als frisch.
        assertTrue("Reserve ${f.out.reservePercent} %", f.out.reservePercent!! in 70.0..80.0)
    }

    // ------------------------------------------------------------------
    // Störungen unterwegs
    // ------------------------------------------------------------------

    @Test
    fun `Neustart mitten im Anstieg aendert nichts`() {
        fun fahrt() = Testfahrt(Teststrecken.runde(), supply = vorrat, tempo = 1.05).apply { bis(21_000.0) { 235.0 } }
        val ohne = fahrt()
        val mit = fahrt()
        val stand = mit.coach.state()
        mit.coach = LiveCoach()
        // Vor dem Wiederherstellen tickt die App schon, die Strecke ist da noch nicht gebaut.
        mit.melde(watts = null, strecke = null, ort = null, dt = 0.0)
        mit.coach.restore(stand, restSeconds = 0.0, rider = mit.rider)

        ohne.bis(30_000.0) { 230.0 }
        mit.bis(30_000.0) { 230.0 }
        assertEquals(ohne.out.targetWatts!!.toDouble(), mit.out.targetWatts!!.toDouble(), 3.0)
        assertEquals(ohne.out.reservePercent!!, mit.out.reservePercent!!, 1.0)
        assertEquals(ohne.out.secondsLeft!!, mit.out.secondsLeft!!, 30.0)
        assertEquals("nichts doppelt gemeldet", ohne.events.map { it.second::class }, mit.events.map { it.second::class })
    }

    @Test
    fun `Neustart kurz vor dem Anstieg sagt ihn nicht noch einmal an`() {
        val f = Testfahrt(Teststrecken.runde())
        val anstieg = f.course.climbs.first()
        f.bis(anstieg.start - 200) { 200.0 }
        assertEquals(1, f.meldungen<LiveEvent.ClimbAhead>().size)
        val stand = f.coach.state()
        f.coach = LiveCoach().apply { restore(stand, restSeconds = 20.0, rider = f.rider) }
        f.bis(anstieg.start) { 200.0 }
        assertEquals(1, f.meldungen<LiveEvent.ClimbAhead>().size)
    }

    @Test
    fun `Lange Unterbrechung laesst die Reserve wiederkommen`() {
        val f = Testfahrt(Teststrecken.runde())
        repeat(150) { f.sekunde(400.0) }
        val vorher = f.out.reservePercent!!
        val stand = f.coach.state()
        val neu = LiveCoach()
        neu.restore(stand, restSeconds = 900.0, rider = f.rider)
        f.coach = neu
        val nachher = f.melde(watts = 0.0, dt = 0.0).reservePercent!!
        assertTrue("vorher $vorher %, nachher $nachher %", vorher < 40 && nachher > 80)
    }

    @Test
    fun `Andere Route beginnt von vorn, dieselbe nach Neuberechnung nicht`() {
        val f = Testfahrt(Teststrecken.runde())
        f.bis(20_000.0) { 230.0 }
        assertEquals(1, f.meldungen<LiveEvent.ClimbAhead>().size)

        // Dieselbe Route kommt als neues Objekt, etwa nach einer Umleitung.
        val gleiche = Teststrecken.runde()
        repeat(60) { f.melde(watts = 230.0, strecke = gleiche, speed = 6.0) }
        assertEquals(LiveOutput.Status.READY, f.out.status)
        assertEquals("nicht noch einmal angesagt", 1, f.meldungen<LiveEvent.ClimbAhead>().size)

        repeat(5) { f.melde(watts = 230.0, strecke = Teststrecken.berg().also { b -> strecke = strecke ?: b }.let { strecke!! }, ort = 100.0, speed = 6.0) }
        assertEquals(LiveStyle.TIME_TRIAL, f.out.style)
        assertNotNull(f.out.targetWatts)
        assertTrue("die Reserve bleibt, was sie war", f.out.reservePercent!! < 99.9)
    }

    private var strecke: Course? = null

    @Test
    fun `Vor dem Start zaehlt nur die zuletzt geladene Strecke`() {
        // Erst die Bergstrecke ansehen, dann die Rundstrecke laden: Das Tempo vom Berg gilt dort nicht.
        val runde = Testfahrt(Teststrecken.runde())
        val f = Testfahrt(Teststrecken.berg())
        f.melde(watts = null, faehrt = false, strecke = runde.course)
        assertEquals(runde.out.secondsLeft!!, f.out.secondsLeft!!, 1.0)
    }

    @Test
    fun `Neustart mit einer anderen Route beginnt deren Zeiten frisch`() {
        val f = Testfahrt(Teststrecken.flach(), style = LiveStyle.RACE, tempo = 0.8)
        f.bis(8_000.0) { 165.0 }
        val coach = LiveCoach().apply { restore(f.coach.state(), 0.0, f.rider) }
        val andere = Testfahrt(Teststrecken.runde(), style = LiveStyle.RACE, coach = coach)
        assertEquals(Testfahrt(Teststrecken.runde(), style = LiveStyle.RACE).out.secondsLeft!!, andere.out.secondsLeft!!, 1.0)
    }

    private val alt = Rider(cp = 250.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0)
    private val neueProfile = listOf(alt.copy(cp = 300.0), alt.copy(cp = 210.0), alt.copy(riderKg = 60.0))

    @Test
    fun `Mit neuem Profil unterwegs stimmen die Zeiten, als haette es von Anfang an gegolten`() {
        fun Testfahrt.fahre(ziel: Double) = bis(ziel) { if (it.climb!!.kind == ClimbView.Kind.TO_TOP) 215.0 else 165.0 }
        for (neu in neueProfile) {
            val gewechselt = Testfahrt(Teststrecken.runde(), rider = alt, style = LiveStyle.RACE)
            val immer = Testfahrt(Teststrecken.runde(), rider = neu, wahr = alt, style = LiveStyle.RACE)
            gewechselt.fahre(10_000.0)
            gewechselt.rider = neu
            for (f in listOf(gewechselt, immer)) f.fahre(10_100.0)
            val (a, b) = gewechselt.out to immer.out
            val text = "CP ${neu.cp}, ${neu.riderKg} kg"
            assertEquals("ins Ziel, $text", b.secondsLeft!!, a.secondsLeft!!, 0.005 * b.secondsLeft!!)
            assertEquals("zum Berg, $text", b.climb!!.estimate!!, a.climb!!.estimate!!, 0.005 * b.climb!!.estimate!!)
        }
    }

    @Test
    fun `Ankunft uebernimmt mit neuem Profil alles Gelernte`() {
        val tempo = SpeedTable(alt)
        fun gefahren(strecke: Course, rider: Rider, bis: Double) = ArrivalEstimator(strecke, SpeedTable(rider), 0.8).also { ankunft ->
            var ort = 0.0
            while (ort < bis) {
                val steigung = strecke.grades[strecke.cell(ort)]
                val watt = if (steigung > 0.025) 215.0 else 165.0
                ort += 0.95 * min(1 / tempo.secondsPerMeter(watt / alt.cp, steigung), 20.0)
                ankunft.advance(ort, 1.0, watt / rider.cp)
            }
        }
        // Kurz nach dem Start zählen vor allem noch die Annahmen, später fast nur das Gefahrene.
        val faelle = listOf(Teststrecken.runde() to 2_000.0, Teststrecken.runde() to 40_000.0, Teststrecken.flach() to 20_000.0)
        for (neu in neueProfile) for ((strecke, bis) in faelle) {
            val immer = gefahren(strecke, neu, bis)
            val gewechselt = ArrivalEstimator(strecke, SpeedTable(neu), 0.8).apply { continueFrom(gefahren(strecke, alt, bis)) }
            val text = "CP ${neu.cp}, ${neu.riderKg} kg bei $bis von ${strecke.length} m"
            assertEquals(text, immer.state().real, gewechselt.state().real)
            for (art in 0..1) {
                assertEquals("$text, Modell $art", immer.state().model[art], gewechselt.state().model[art], 0.006 * immer.state().model[art])
                assertEquals("$text, Tempo $art", immer.pace(art), gewechselt.pace(art), 0.006)
            }
        }
    }

    @Test
    fun `Weg vor dem Start und in der Pause zaehlt nicht als gefahren`() {
        val f = Testfahrt(Teststrecken.berg(), style = LiveStyle.RACE)
        val frisch = ArrivalEstimator(f.course, SpeedTable(f.rider))
        // Die Startlinie liegt 120 m hinter dem Streckenanfang.
        f.meters = 120.0
        f.melde(watts = 0.0, speed = 0.0)
        assertEquals(frisch.secondsLeft(120.0), f.out.secondsLeft!!, 1.0)
        // Das Rad in der Pause weitergeschoben.
        f.melde(watts = null, pausiert = true)
        f.meters = 240.0
        f.melde(watts = 0.0, speed = 0.0)
        assertEquals(frisch.secondsLeft(240.0), f.out.secondsLeft!!, 1.0)
    }

    @Test
    fun `Ausfall des Leistungsmessers haelt die Reserve an`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(3_000.0) { 280.0 }
        val vorher = f.out.reservePercent!!
        repeat(120) { f.sekunde(280.0, signal = false) }
        assertEquals(vorher, f.out.reservePercent!!, 1e-9)
        assertNotNull("die Vorgabe bleibt stehen", f.out.targetWatts)
        repeat(30) { f.sekunde(280.0) }
        assertTrue(f.out.reservePercent!! < vorher)
    }

    @Test
    fun `Pause erholt und meldet nichts`() {
        val f = Testfahrt(Teststrecken.runde(), supply = vorrat)
        repeat(1_500) { f.sekunde(260.0) }
        val vorher = f.out.reservePercent!!
        val meldungen = f.events.size
        repeat(1_800) { f.melde(watts = null, pausiert = true) }
        assertTrue(f.out.reservePercent!! > vorher + 5)
        assertEquals(meldungen, f.events.size)
    }

    @Test
    fun `Geaenderte CP gilt sofort`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(2_000.0, vorgabe())
        val vorher = f.out.targetWatts!!
        f.rider = f.rider.copy(cp = 275.0)
        repeat(3) { f.sekunde(vorher.toDouble()) }
        assertTrue("vorher $vorher W, jetzt ${f.out.targetWatts} W", f.out.targetWatts!! > vorher + 15)

        // Tippfehler berichtigt, 230 statt 320: Der Deckel aus dem alten Startwert darf nicht bremsen.
        val falsch = Testfahrt(Teststrecken.berg(), rider = f.rider.copy(cp = 230.0))
        falsch.bis(1_000.0) { 230.0 }
        falsch.rider = f.rider.copy(cp = 320.0)
        repeat(3) { falsch.sekunde(230.0) }
        assertTrue("jetzt ${falsch.out.targetWatts} W", falsch.out.targetWatts!! > 305)
    }

    @Test
    fun `Geaenderte CP gilt auch fuer den Verbrauch, gezaehlt bleibt gezaehlt`() {
        val f = Testfahrt(Teststrecken.runde(), supply = vorrat)
        repeat(1_500) { f.sekunde(200.0) }
        val verbrannt = f.out.carbsBurned!!
        val gegessen = f.out.carbsEaten!!
        f.rider = f.rider.copy(cp = 300.0)
        f.sekunde(200.0)
        assertEquals(verbrannt, f.out.carbsBurned!!, 0.2)
        assertEquals(gegessen, f.out.carbsEaten!!, 0.0)
        // Dieselben 200 W sind mit höherer CP leichter und kosten rund ein Siebtel weniger Kohlenhydrate.
        repeat(1_499) { f.sekunde(200.0) }
        val danach = f.out.carbsBurned!! - verbrannt
        assertTrue("erst $verbrannt g, dann $danach g", danach in 0.82 * verbrannt..0.91 * verbrannt)
    }

    @Test
    fun `Abseits der Route laeuft die Zeit weiter und die Rechnung ruht`() {
        val f = Testfahrt(Teststrecken.runde())
        f.bis(10_000.0) { 200.0 }
        val rest = f.out.secondsLeft!!
        repeat(300) { f.melde(watts = 200.0, ort = null, speed = 8.0) }
        assertEquals(rest - 300, f.out.secondsLeft!!, 5.0)
        // Wiedereinstieg 3 km weiter: kein Tempowunder.
        f.meters = 13_000.0
        f.sekunde(200.0)
        assertTrue("noch ${f.out.secondsLeft} s", abs(f.out.secondsLeft!! - (rest - 300)) < 200)
        assertNotNull(f.out.targetWatts)
    }

    @Test
    fun `Abseits der Route wird kein Tempo gelernt`() {
        // 4 km flache Umgehung, während das Profil der Route einen Berg zeigt.
        val f = Testfahrt(Teststrecken.runde())
        val erster = f.course.climbs.first()
        f.bis(erster.start + 500) { 200.0 }
        f.abseits = true
        repeat(500) {
            f.meters += 8
            f.melde(200.0, speed = 8.0)
        }
        f.abseits = false
        // Der Wiedereinstieg liegt ein Stück vor der geschätzten Stelle, auch das ist nicht gefahren.
        f.meters += 100
        f.sekunde(200.0)

        val ohne = Testfahrt(Teststrecken.runde())
        ohne.bis(erster.start + 500) { 200.0 }
        ohne.meters = f.meters
        ohne.sekunde(200.0)
        assertEquals(ohne.out.secondsLeft!!, f.out.secondsLeft!!, 5.0)
        assertEquals("das Bergfeld auch nicht", ohne.out.climb!!.pace!!, f.out.climb!!.pace!!, 0.003)
        assertEquals(ohne.out.climb!!.expected!!, f.out.climb!!.expected!!, 0.003)
    }

    @Test
    fun `Wieder am Start beginnt die Strecke von vorn`() {
        val f = Testfahrt(Teststrecken.runde())
        val frisch = f.also { it.melde(200.0, speed = 0.0) }.out
        val erster = f.course.climbs.first()
        // Gemütlich eingefahren, bis der erste Berg schon angesagt ist.
        f.bis(erster.start + 1_000) { 120.0 }
        assertEquals(1, f.meldungen<LiveEvent.ClimbAhead>().size)

        // Sobald der Karoo die Route wieder kennt, stimmen die Zahlen, auch in der Pause.
        f.meters = 400.0
        f.melde(0.0, pausiert = true, speed = 0.0)
        assertEquals(frisch.secondsLeft!!, f.out.secondsLeft!!, 0.01 * frisch.secondsLeft!!)
        assertNotNull(f.out.targetWatts)

        f.bis(erster.start) { 200.0 }
        assertEquals("der Berg wird wieder angesagt", 2, f.meldungen<LiveEvent.ClimbAhead>().size)

        // Ein Sprung mitten auf der Strecke ist dagegen kein neuer Anfang.
        f.meters = 9_000.0
        f.bis(erster.start) { 200.0 }
        assertEquals(2, f.meldungen<LiveEvent.ClimbAhead>().size)
    }

    @Test
    fun `Wieder am Start gilt im Bergzeitfahren sofort die neue Vorgabe`() {
        fun amStart(eingefahren: Boolean): LiveOutput {
            val f = Testfahrt(Teststrecken.berg())
            if (eingefahren) f.bis(4_000.0) { 130.0 }
            f.meters = 0.0
            f.melde(0.0, pausiert = true, speed = 0.0)
            return f.out
        }
        val frisch = amStart(eingefahren = false)
        val danach = amStart(eingefahren = true)
        assertEquals(frisch.secondsLeft!!, danach.secondsLeft!!, 0.01 * frisch.secondsLeft!!)
        assertEquals(frisch.targetWatts!!.toDouble(), danach.targetWatts!!.toDouble(), 2.0)
    }

    @Test
    fun `Nach dem Ziel gibt es auf der zweiten Runde wieder zu trinken`() {
        val f = Testfahrt(Teststrecken.runde(), supply = vorrat)
        f.bis(f.course.length - 5) { 170.0 }
        assertEquals(LiveOutput.Status.FINISHED, f.out.status)
        val bisher = f.meldungen<LiveEvent.Fuel>().size
        repeat(1_800) { f.melde(170.0, speed = 8.0) }
        assertEquals("im Ziel ist Ruhe", bisher, f.meldungen<LiveEvent.Fuel>().size)
        f.meters = 0.0
        f.bis(40_000.0) { 170.0 }
        assertEquals(LiveOutput.Status.READY, f.out.status)
        assertTrue(f.meldungen<LiveEvent.Fuel>().size > bisher)
    }

    @Test
    fun `Sprung auf der Route zaehlt nicht als gefahren`() {
        val f = Testfahrt(Teststrecken.runde())
        f.bis(10_000.0) { 200.0 }
        val gefahren = Testfahrt(Teststrecken.runde())
        gefahren.bis(13_000.0) { 200.0 }
        // Nach vorn: kein Tempowunder.
        f.meters = 13_000.0
        f.sekunde(200.0)
        assertEquals(gefahren.out.secondsLeft!!, f.out.secondsLeft!!, 60.0)

        // Zurück: Das Tempo zählt sofort weiter, nicht erst ab der alten Stelle. Wer nun trödelt, kommt
        // der geschätzten Ankunft kaum näher.
        f.meters = 9_000.0
        f.sekunde(110.0)
        val nachSprung = f.out.secondsLeft!!
        repeat(400) { f.sekunde(110.0) }
        assertTrue("$nachSprung s, dann ${f.out.secondsLeft} s", nachSprung - f.out.secondsLeft!! < 150)
    }

    @Test
    fun `Ohne Profil keine Zahlen`() {
        val out = LiveCoach().tick(
            LiveInput(1_000L, 0.0, true, false, 200.0, null, vorrat, null, Teststrecken.berg(), 0.0, 5.0)
        )
        assertEquals(LiveOutput.Status.NO_PROFILE, out.status)
        assertNull(out.reservePercent)
    }

    // ------------------------------------------------------------------
    // Rechnen im Hintergrund
    // ------------------------------------------------------------------

    @Test
    fun `Langsame Rechnung laesst die alte Zahl stehen`() {
        val wartend = ArrayDeque<() -> Unit>()
        val f = Testfahrt(Teststrecken.berg(), coach = LiveCoach { wartend += it })
        assertEquals(LiveOutput.Status.COMPUTING, f.out.status)
        fun rechne() {
            while (wartend.isNotEmpty()) wartend.removeFirst()()
        }
        rechne()
        f.melde(watts = null, faehrt = false)
        rechne()
        f.melde(watts = null, faehrt = false)
        val startwert = f.out.targetWatts!!

        repeat(25) { f.sekunde(280.0) }
        assertEquals("solange nichts Neues da ist", startwert, f.out.targetWatts!!, 2)
        assertEquals("nicht mehr als eine Aufgabe je Takt", 2, wartend.size)
        rechne()
        f.sekunde(280.0)
        assertTrue(f.out.targetWatts!! <= startwert)
    }

    private fun assertEquals(text: String, soll: Int, ist: Int, spielraum: Int) =
        assertTrue("$text: erwartet $soll, war $ist", abs(soll - ist) <= spielraum)

    @Test
    fun `Lange Panne im Anstieg friert die Vorgabe nicht ein`() {
        val f = Testfahrt(Teststrecken.runde())
        val anstieg = f.course.climbs.first()
        f.bis(anstieg.start) { 200.0 }
        f.bis(anstieg.end - 1_500) { it.targetWatts!!.toDouble() }
        val vorher = f.out.targetWatts!!
        val rest = f.out.goalSeconds!!
        assertTrue("noch $rest s", rest > 120)

        repeat(1_800) { f.melde(watts = null, pausiert = true) }
        assertEquals("Die Restzeit läuft in der Pause nicht ab", rest, f.out.goalSeconds!!, 1.0)
        repeat(20) { f.sekunde(200.0) }
        assertTrue("erholt, also mehr als $vorher W: ${f.out.targetWatts} W", f.out.targetWatts!! >= vorher + 5)
    }

    @Test
    fun `Lange Pause im Zeitfahren heisst nicht alles geben`() {
        val wartend = ArrayDeque<() -> Unit>()
        var sofort = true
        val f = Testfahrt(Teststrecken.berg(), coach = LiveCoach { if (sofort) it() else wartend += it })
        f.bis(5_000.0, vorgabe())
        val rest = f.out.secondsLeft!!
        repeat(1_800) { f.melde(watts = null, pausiert = true) }
        // Bis die neue Rechnung da ist, gilt die alte.
        sofort = false
        f.sekunde(240.0)
        assertFalse(f.out.allOut)
        assertEquals(rest, f.out.secondsLeft!!, 2.0)
    }

    private fun strecke(meter: Int, hoehe: (Double) -> Double): Course {
        val d = DoubleArray(meter / 30 + 1) { it * 30.0 }
        return Course(d, DoubleArray(d.size) { hoehe(d[it]) })
    }

    @Test
    fun `Sehr kurzer Berg verlangt mehr als die CP und geht auf`() {
        val f = Testfahrt(strecke(1_800) { 300 + 0.08 * it }, supply = vorrat)
        assertEquals(LiveStyle.TIME_TRIAL, f.out.style)
        assertTrue("${f.out.targetWatts} W", f.out.targetWatts!! in 275..330)
        f.bis { o -> if (o.allOut) 1.07 * o.targetWatts!! else o.targetWatts!!.toDouble() }
        assertEquals(0, f.einbrueche)
        assertTrue("Rest ${f.reserve} %", f.reserve in 0.0..12.0)
        assertTrue(f.meldungen<LiveEvent.Fuel>().isEmpty())
    }

    @Test
    fun `Neun Stunden ueber viele Berge bleiben vernuenftig`() {
        // 240 km mit acht Anstiegen zu je 9 km und 500 Hm.
        val f = Testfahrt(
            strecke(240_000) { x -> (x % 30_000).let { if (it < 9_000) it / 18 else maxOf(500 - (it - 9_000) / 20, 0.0) } },
            supply = FuelSupply(8, 750.0, 60.0, 8, 30.0, 2, 90.0)
        )
        assertEquals(LiveStyle.RACE, f.out.style)
        f.bis { o -> if (o.toTop) 0.9 * o.targetWatts!! else 150.0 }
        assertTrue("${f.seconds / 3600.0} h", f.seconds in 25_000..36_000)
        assertEquals(0, f.einbrueche)
        assertEquals("jeder Anstieg einmal angesagt", 7, f.meldungen<LiveEvent.ClimbAhead>().size)
        val mahlzeiten = f.meldungen<LiveEvent.Fuel>()
        // Bei ruhiger Fahrt genügt weniger, als dabei ist.
        val jeStunde = f.out.carbsEaten!! / (f.seconds / 3600.0)
        assertTrue("$jeStunde g/h, ${mahlzeiten.count { it.second.event.gel }} Gels", jeStunde in 50.0..90.0)
        assertTrue("zu dicht: ${mahlzeiten.map { it.first }}", mahlzeiten.zipWithNext { a, b -> b.first - a.first }.min() > 60)
    }

    @Test
    fun `Ohne Vorrat keine Verpflegung, sonst alles wie immer`() {
        val f = Testfahrt(Teststrecken.runde(), supply = FuelSupply(0, 750.0, 60.0, 0, 30.0, 0, 90.0))
        f.bis { 200.0 }
        assertTrue(f.meldungen<LiveEvent.Fuel>().isEmpty())
        assertEquals(2, f.meldungen<LiveEvent.ClimbAhead>().size)
    }

    @Test
    fun `Verlorene Rechnung wird wiederholt`() {
        var verschlucken = true
        var anzahl = 0
        val f = Testfahrt(Teststrecken.berg(), coach = LiveCoach { job ->
            anzahl++
            // Die Vorbereitung klappt, die erste Suche geht verloren.
            if (anzahl != 2 || !verschlucken) job()
        })
        assertEquals(LiveOutput.Status.COMPUTING, f.out.status)
        repeat(10) { f.sekunde(200.0) }
        assertNull(f.out.targetWatts)
        verschlucken = false
        repeat(10) { f.sekunde(200.0) }
        assertNotNull(f.out.targetWatts)
    }

    // ------------------------------------------------------------------
    // Nach der Fahrt
    // ------------------------------------------------------------------

    @Test
    fun `Zu niedrige CP faellt nach der Fahrt auf`() {
        val stark = Rider(cp = 262.0, wPrime = 18_000.0, riderKg = 72.0, bikeKg = 10.0)
        val f = Testfahrt(Teststrecken.berg(), rider = Rider(250.0, 18_000.0, 72.0, 10.0), wahr = stark)
        f.bis { 266.0 }
        var gemeldet: Double? = null
        f.coach.checkProfile(f.rider) { gemeldet = it }
        assertTrue("gemeldet $gemeldet W", gemeldet!! in 253.0..262.5)
    }

    @Test
    fun `Passende CP und Messfehler geben keinen Hinweis`() {
        fun hinweis(leistung: (Testfahrt) -> Double): Double? {
            val f = Testfahrt(Teststrecken.berg())
            repeat(1_500) { f.melde(watts = leistung(f), speed = 5.0) }
            var cp: Double? = null
            f.coach.checkProfile(f.rider) { cp = it }
            return cp
        }
        assertNull("normale Fahrt", hinweis { 240.0 })
        assertNull("völlig unglaubwürdig", hinweis { 700.0 })
        assertNull("nach einem Neustart fehlt der Anfang", Testfahrt(Teststrecken.berg()).run {
            coach.restore(coach.state(), 0.0, rider)
            repeat(1_500) { melde(watts = 285.0, speed = 5.0) }
            var cp: Double? = null
            coach.checkProfile(rider) { cp = it }
            cp
        })
    }

    @Test
    fun `Neue Fahrt beginnt frisch`() {
        val f = Testfahrt(Teststrecken.berg())
        f.bis(5_000.0) { 285.0 }
        f.coach.reset()
        val frisch = Testfahrt(Teststrecken.berg(), coach = f.coach)
        assertEquals(100.0, frisch.out.reservePercent!!, 0.01)
        assertEquals(Testfahrt(Teststrecken.berg()).out.targetWatts, frisch.out.targetWatts)
    }
}
