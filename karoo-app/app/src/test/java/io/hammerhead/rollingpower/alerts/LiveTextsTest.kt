package io.hammerhead.rollingpower.alerts

import io.hammerhead.rollingpower.R
import io.hammerhead.rollingpower.live.Climb
import io.hammerhead.rollingpower.live.ClimbPreview
import io.hammerhead.rollingpower.live.FuelEvent
import io.hammerhead.rollingpower.live.FuelSupply
import io.hammerhead.rollingpower.live.LiveEvent
import io.hammerhead.rollingpower.live.LiveOutput
import io.hammerhead.rollingpower.live.LiveStyle
import io.hammerhead.rollingpower.model.AthleteSettings
import io.hammerhead.rollingpower.model.FuelSettings
import io.hammerhead.rollingpower.pacing.DistanceUnit
import io.hammerhead.rollingpower.pacing.UnitFormatter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Prüft die Texte so, wie sie auf dem Karoo stehen: mit den echten Vorlagen aus `strings.xml`. */
class LiveTextsTest {

    private val vorlagen: Map<Int, String> = run {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
        val nodes = xml.getElementsByTagName("string")
        val texte = (0 until nodes.length).associate { i ->
            nodes.item(i).attributes.getNamedItem("name").nodeValue to nodes.item(i).textContent
        }
        R.string::class.java.fields.filter { it.name in texte }.associate { it.getInt(null) to texte.getValue(it.name) }
    }

    private fun texte(unit: DistanceUnit = DistanceUnit.METRIC) = LiveTexts(UnitFormatter(unit)) { id, args ->
        val vorlage = vorlagen.getValue(id)
        if (args.isEmpty()) vorlage else String.format(Locale.GERMANY, vorlage, *args)
    }

    private lateinit var vorherige: Locale

    @Before
    fun deutsch() {
        vorherige = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
    }

    @After
    fun zurueck() = Locale.setDefault(vorherige)

    private val fahrt = LiveOutput(LiveOutput.Status.READY, style = LiveStyle.RACE, targetWatts = 231)

    private val anstieg = ClimbPreview(3_240.0, Climb(20_000.0, 28_100.0, 541.0), 230.6, 2_160.0)

    // ------------------------------------------------------------------
    // Zielfeld
    // ------------------------------------------------------------------

    @Test
    fun `Unterzeile am Anstieg nennt den Spielraum in ganzen Fuenfern`() {
        val t = texte()
        val oben = fahrt.copy(toTop = true, goalMeters = 4_230.0, goalSeconds = 900.0)
        assertEquals("noch 4,2 km · 20 W frei", t.targetSubText(oben.copy(smoothedWatts = 210.0), true))
        assertEquals("noch 4,2 km · 15 W zu viel", t.targetSubText(oben.copy(smoothedWatts = 246.0), true))
        assertEquals("noch 4,2 km", t.targetSubText(oben.copy(smoothedWatts = 232.0), true))
        assertEquals("noch 4,2 km", t.targetSubText(oben, true))
        assertEquals("noch 350 m · 20 W frei", t.targetSubText(oben.copy(goalMeters = 361.0, smoothedWatts = 210.0), true))
    }

    @Test
    fun `Unterzeile sonst nennt den naechsten Berg oder das Ziel`() {
        val t = texte()
        val solo = fahrt.copy(goalMeters = 45_000.0, goalSeconds = 4_320.0)
        assertEquals("noch 45,0 km · 1:12 h", t.targetSubText(solo, true))
        assertEquals("Berg in 3,2 km: 231 W", t.targetSubText(solo.copy(nextClimb = anstieg), true))
        assertEquals("noch 45,0 km · 1:12 h", t.targetSubText(solo.copy(nextClimb = anstieg.copy(metersAhead = 16_000.0)), true))
        assertEquals("noch 45,0 km", t.targetSubText(solo.copy(goalSeconds = null), true))
    }

    @Test
    fun `Unterzeile in besonderen Lagen`() {
        val t = texte()
        fun mit(status: LiveOutput.Status) = t.targetSubText(LiveOutput(status), true)
        assertEquals("CP fehlt • Setup ⚙", mit(LiveOutput.Status.NO_PROFILE))
        assertEquals("Keine Route geladen", mit(LiveOutput.Status.NO_ROUTE))
        assertEquals("Rechne …", mit(LiveOutput.Status.COMPUTING))
        assertEquals("Im Ziel", mit(LiveOutput.Status.FINISHED))
        assertEquals("", t.targetSubText(null, true))
        assertEquals("Zum Start · etwa 30 min", t.targetSubText(fahrt.copy(secondsLeft = 1_785.0), false))
        assertEquals("Alles geben!", t.targetSubText(fahrt.copy(style = LiveStyle.TIME_TRIAL, allOut = true, goalMeters = 200.0), true))
    }

    @Test
    fun `Unterzeilen passen auf ein halbes Feld`() {
        val t = texte()
        val lang = listOf(
            t.targetSubText(fahrt.copy(toTop = true, goalMeters = 12_480.0, smoothedWatts = 398.0), true),
            t.targetSubText(fahrt.copy(goalMeters = 145_600.0, goalSeconds = 21_600.0), true),
            t.targetSubText(fahrt.copy(goalMeters = 60_000.0, nextClimb = anstieg.copy(metersAhead = 14_900.0)), true),
            t.targetSubText(fahrt.copy(secondsLeft = 25_000.0), false)
        )
        for (zeile in lang) assertTrue("${zeile.length} Zeichen: $zeile", zeile.length <= 28)
    }

    @Test
    fun `Zeiten in der noetigen Genauigkeit`() {
        val t = texte()
        assertEquals("4:35 min", t.duration(273.0))
        assertEquals("9:55 min", t.duration(594.0))
        assertEquals("10 min", t.duration(596.0))
        assertEquals("59 min", t.duration(3_560.0))
        assertEquals("1:00 h", t.duration(3_575.0))
        assertEquals("2:50 h", t.duration(10_210.0))
        assertEquals("0:00 min", t.duration(-5.0))
    }

    @Test
    fun `Meilen statt Kilometer`() {
        val t = texte(DistanceUnit.IMPERIAL)
        assertEquals("0,5 mi", t.distance(800.0))
        assertEquals("noch 28,0 mi", t.targetSubText(fahrt.copy(goalMeters = 45_000.0), true))
    }

    // ------------------------------------------------------------------
    // Meldungen
    // ------------------------------------------------------------------

    @Test
    fun `Meldungen zu Strecke und Reserve`() {
        val t = texte()
        assertEquals("Start mit 286 W" to "Bergzeitfahren, etwa 30 min", t.alert(zeitfahren))
        assertEquals("Zeitfahren, etwa 30 min", t.alert(zeitfahren.copy(hillClimb = false)).second)
        assertEquals("Rennen, 98,0 km" to "3 Anstiege, etwa 2:50 h", t.alert(rennen))
        assertEquals("1 Anstieg, etwa 2:50 h", t.alert(rennen.copy(climbs = 1)).second)
        assertEquals("ohne lange Berge, etwa 2:50 h", t.alert(rennen.copy(climbs = 0)).second)
        // Ein bergiges Rennen kann auch oben enden; das ist trotzdem kein Bergzeitfahren.
        assertEquals("Rennen, 98,0 km", t.alert(rennen.copy(hillClimb = true)).first)

        assertEquals(
            "Berg: bis 231 W" to "8,1 km, 541 Hm, etwa 36 min",
            t.alert(LiveEvent.ClimbAhead(anstieg.copy(metersAhead = 310.0)))
        )
        assertEquals("Noch 18 % Reserve" to "Unter 284 W erholt sie sich", t.alert(LiveEvent.ReserveLow(18.4, 283.9)))
        assertEquals("Noch 10,0 km" to "76 % Reserve, allein bis 287 W", t.alert(LiveEvent.Finale(9_996.0, 76.2, 286.8)))
    }

    private val zeitfahren = LiveEvent.Started(LiveStyle.TIME_TRIAL, true, 9_710.0, 1, 286.4, 1_794.0)
    private val rennen = LiveEvent.Started(LiveStyle.RACE, false, 98_000.0, 3, 262.0, 10_200.0)

    /** Breite einer Überschrift in Pixeln. An Fotos vom Karoo 3 geeicht, auf 2 % genau. */
    private fun titelBreite(titel: String): Double = 19.8 * titel.uppercase(Locale.GERMANY).sumOf {
        when (it) {
            'M', 'W', '%' -> 1.4
            'I', 'J', '1', ' ', ',', '.', ':', '-' -> 0.6
            else -> 1.0
        }
    }

    /** So bricht der Karoo den Text um. Mehr als zwei Zeilen zeigt er nicht. */
    private fun zeilen(text: String): List<String> =
        text.split(" ").fold(mutableListOf<String>()) { zeilen, wort ->
            if (zeilen.isNotEmpty() && zeilen.last().length + 1 + wort.length <= TEXT_ZEICHEN) {
                zeilen[zeilen.lastIndex] = zeilen.last() + " " + wort
            } else {
                zeilen += wort
            }
            zeilen
        }

    @Test
    fun `Meldungen passen auf den Karoo`() {
        val t = texte()
        val langerBerg = ClimbPreview(300.0, Climb(20_000.0, 38_400.0, 1_240.0), 230.6, 4_160.0)
        fun trinken(uebrig: Int, supply: FuelSupply) =
            LiveEvent.Fuel(FuelEvent(gel = false, caffeine = false, drink = true, portionsLeft = uebrig), supply)

        fun gel(koffein: Boolean, dazu: Boolean) =
            LiveEvent.Fuel(FuelEvent(gel = true, caffeine = koffein, drink = dazu, portionsLeft = 5), vorrat(2, 750.0))
        val alle = listOf(
            zeitfahren, zeitfahren.copy(hillClimb = false, seconds = 4_000.0),
            rennen.copy(meters = 187_400.0, climbs = 12, seconds = 21_000.0), rennen.copy(climbs = 1), rennen.copy(climbs = 0),
            LiveEvent.ClimbAhead(anstieg), LiveEvent.ClimbAhead(langerBerg),
            LiveEvent.ReserveLow(19.6, 283.9), LiveEvent.Finale(9_996.0, 100.0, 286.8),
            trinken(7, vorrat(2, 750.0)), trinken(14, vorrat(4, 750.0)), trinken(1, vorrat(1, 500.0)),
            trinken(22, vorrat(20, 750.0)),
            gel(koffein = false, dazu = true), gel(koffein = true, dazu = false)
        ).map { t.alert(it) } + t.alert(gel(koffein = true, dazu = false), repeat = true)
        for ((titel, text) in alle) {
            assertTrue("${titelBreite(titel)} Pixel: $titel", titelBreite(titel) <= TITEL_PIXEL)
            val umbrochen = zeilen(text)
            assertTrue("$umbrochen", umbrochen.size <= 2 && umbrochen.all { it.length <= TEXT_ZEICHEN })
        }
        assertTrue("das schnitt der Karoo ab", titelBreite("Koffein-Gel nehmen") > TITEL_PIXEL)
    }

    private fun vorrat(flaschen: Int, ml: Double) = FuelSupply(flaschen, ml, 60.0, 2, 40.0, 1, 90.0)

    @Test
    fun `Trinkmeldung sagt, wie voll die Flasche danach ist`() {
        val t = texte()
        fun nach(uebrig: Int, supply: FuelSupply) =
            t.alert(LiveEvent.Fuel(FuelEvent(gel = false, caffeine = false, drink = true, portionsLeft = uebrig), supply))

        // 750 ml sind vier Portionen zu vier Schlucken.
        val zwei = vorrat(2, 750.0)
        assertEquals("Trinken, Flasche 1" to "4 große Schlucke, danach 3/4 voll", nach(7, zwei))
        assertEquals("Trinken, Flasche 1" to "4 große Schlucke, danach halb voll", nach(6, zwei))
        assertEquals("Trinken, Flasche 1" to "4 große Schlucke, danach 1/4 voll", nach(5, zwei))
        assertEquals("Trinken, Flasche 1" to "4 große Schlucke, danach leer", nach(4, zwei))
        assertEquals("Trinken, Flasche 2" to "4 große Schlucke, danach 3/4 voll", nach(3, zwei))
        assertEquals("Trinken, Flasche 2" to "4 große Schlucke, danach leer", nach(0, zwei))
        assertEquals("Trinken" to "4 große Schlucke, danach halb voll", nach(2, vorrat(1, 750.0)))

        // 500 ml sind drei Portionen, 200 ml eine.
        assertEquals("3 große Schlucke, danach 2/3 voll", nach(2, vorrat(1, 500.0)).second)
        assertEquals("4 große Schlucke, danach leer", nach(0, vorrat(1, 200.0)).second)
        assertEquals("4 große Schlucke, danach 1/3 voll", nach(2, vorrat(1, 1_200.0)).second)
    }

    @Test
    fun `Gelmeldungen`() {
        val t = texte()
        val s = vorrat(2, 750.0)
        fun gel(koffein: Boolean, dazu: Boolean, wieder: Boolean = false) =
            t.alert(LiveEvent.Fuel(FuelEvent(gel = true, caffeine = koffein, drink = dazu, portionsLeft = 5), s), wieder)
        assertEquals("Gel nehmen" to "dazu 4 große Schlucke trinken", gel(koffein = false, dazu = true))
        assertEquals("Gel nehmen" to "40 g Kohlenhydrate", gel(koffein = false, dazu = false))
        assertEquals("Koffein-Gel", gel(koffein = true, dazu = true).first)
        assertEquals("Erinnerung: eben war es fällig", gel(koffein = true, dazu = true, wieder = true).second)
    }

    // ------------------------------------------------------------------
    // Menüs
    // ------------------------------------------------------------------

    @Test
    fun `Karte zur geladenen Strecke`() {
        val t = texte()
        val vorher = fahrt.copy(
            overview = LiveEvent.Started(LiveStyle.RACE, false, 98_000.0, 3, 262.0, 10_200.0),
            nextClimb = anstieg
        )
        assertEquals("Rennen, 98,0 km\n3 Anstiege, etwa 2:50 h\nErster Berg nach 3,2 km: bis 231 W", t.course(vorher))
        assertEquals("Bergzeitfahren, 9,7 km\nStart mit 286 W, etwa 30 min", t.course(fahrt.copy(overview = zeitfahren)))
        assertTrue(t.course(LiveOutput(LiveOutput.Status.NO_ROUTE)).startsWith("Keine Route geladen"))
        assertTrue(t.course(LiveOutput(LiveOutput.Status.NO_PROFILE)).contains("CP oder FTP"))
        assertEquals("Rechne …", t.course(LiveOutput(LiveOutput.Status.COMPUTING)))
    }

    @Test
    fun `Profil in Worten`() {
        val t = texte()
        val voll = AthleteSettings(criticalPowerWatts = 250, wPrimeJoule = 17_500, ftpWatts = 245, riderKg = 72.5)
        assertEquals("CP 250 W · W′ 17,5 kJ · 72,5 kg", t.athleteSummary(voll))
        assertEquals("FTP 245 W", t.athleteSummary(AthleteSettings(ftpWatts = 245)))
        assertEquals("Bitte ausfüllen", t.athleteSummary(AthleteSettings()))

        assertEquals(listOf("Damit hältst du 300 W rechnerisch 5:50 min durch."), t.athleteHints(voll))
        assertEquals(listOf("Ohne CP oder FTP gibt es keine Vorgabe."), t.athleteHints(AthleteSettings(wPrimeJoule = 15_000)))
        val nurFtp = t.athleteHints(AthleteSettings(ftpWatts = 245))
        assertEquals("Ohne CP rechnet die App mit der FTP, also 245 W.", nurFtp[0])
        assertEquals("Ohne W′ rechnet sie mit vorsichtigen 15 kJ.", nurFtp[1])
        assertEquals("Damit hältst du 295 W rechnerisch 5:00 min durch.", nurFtp[2])
        assertTrue(t.athleteHints(voll.copy(ftpWatts = 205)).last().startsWith("CP und FTP liegen weit auseinander"))
    }

    @Test
    fun `W′ im Eingabefeld wird nicht gerundet`() {
        for ((joule, text) in listOf(17_500 to "17,5", 17_550 to "17,55", 18_000 to "18", 20_341 to "20,341", 50_000 to "50")) {
            assertEquals(text, LiveTexts.exactKilojoule(joule))
        }
    }

    @Test
    fun `Vorrat in Worten`() {
        val t = texte()
        val f = FuelSettings(bottles = 2, bottleMl = 750, bottleCarbs = 60, gels = 2, caffeineGels = 1, gelCarbs = 30)
        assertEquals("2 × 750 ml mit 60 g · 3 Gels mit 30 g", t.fuelSummary(f))
        assertEquals("1 Gel mit 30 g", t.fuelSummary(f.copy(bottles = 0, gels = 0)))
        assertEquals("Meldungen aus · 2 × 750 ml mit 60 g", t.fuelSummary(f.copy(gels = 0, caffeineGels = 0, enabled = false)))
        assertEquals("Noch nichts eingetragen", t.fuelSummary(FuelSettings()))

        // 210 g reichen rund 2:40 h (75 bis 90 g je Stunde, die letzten zehn Minuten nichts).
        assertEquals("Dabei: 210 g Kohlenhydrate und 1,5 l. Das reicht für etwa 2:40 h.", t.fuelCheck(f, null))
        assertEquals(
            "Dabei: 210 g Kohlenhydrate und 1,5 l.\n" +
                "Geladene Strecke, etwa 2:50 h: Sinnvoll sind rund 225 g und 1,1 bis 2,3 l. Es fehlen rund 15 g.",
            t.fuelCheck(f, 10_200.0)
        )
        assertTrue(t.fuelCheck(f, 9_000.0).endsWith("Das passt."))
        assertTrue(t.fuelCheck(f, 1_800.0).endsWith("So kurz brauchst du unterwegs nichts."))
        assertTrue(t.fuelCheck(f.copy(bottles = 0, gels = 7), 9_000.0).endsWith("Zu trinken ist wenig dabei."))
        assertEquals("Noch nichts eingetragen, deshalb kommen keine Meldungen.", t.fuelCheck(FuelSettings(), 9_000.0))
    }

    @Test
    fun `Jede Textvorlage laesst sich ausfuellen`() {
        val platzhalter = Regex("%(\\d)\\$0?\\d*([ds])")
        var geprueft = 0
        for (vorlage in vorlagen.values) {
            val stellen = platzhalter.findAll(vorlage).toList()
            if (stellen.isEmpty()) continue
            val args = Array<Any>(stellen.maxOf { it.groupValues[1].toInt() }) { "x" }
            for (s in stellen) if (s.groupValues[2] == "d") args[s.groupValues[1].toInt() - 1] = 1
            val text = String.format(Locale.GERMANY, vorlage, *args)
            assertTrue(text, !text.contains("%1") && !text.contains("%%"))
            geprueft++
        }
        assertTrue("$geprueft Vorlagen", geprueft > 60)
    }

    private companion object {
        /** Am Karoo 3 gemessen: „TRINKEN, FLASCHE 2“ passt mit 327 Pixeln gerade noch. */
        const val TITEL_PIXEL = 330.0
        const val TEXT_ZEICHEN = 17
    }
}
